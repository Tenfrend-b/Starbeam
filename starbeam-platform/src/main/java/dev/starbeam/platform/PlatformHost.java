package dev.starbeam.platform;

import dev.starbeam.engine.BinaryStarMap;
import dev.starbeam.engine.FastSnapshot;
import dev.starbeam.engine.SealEngine;
import dev.starbeam.engine.SealEngine.EngineChange;
import dev.starbeam.engine.runtime.SealQueryResult;
import dev.starbeam.engine.runtime.StarbeamRuntime;
import dev.starbeam.platform.api.BlockClassification;
import dev.starbeam.platform.api.BlockStateOracle;
import dev.starbeam.platform.api.PlatformGroupInfo;
import dev.starbeam.platform.api.PlatformQueryResult;
import dev.starbeam.platform.api.PlatformVerdict;
import dev.starbeam.platform.api.PlatformWorld;
import dev.starbeam.platform.api.StarbeamPlatformAPI;

import java.io.IOException;
import java.nio.file.AtomicMoveNotSupportedException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.util.ArrayList;
import java.util.Collection;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.locks.ReentrantLock;

/**
 * Tick-driven, host-neutral embeddable Starbeam 1.1 platform runtime for one region
 * ({@code PlatformWorld}). Platform adapters (Sponge, Fabric, Forge, NeoForge, ...) wrap it with a
 * thin {@link PlatformWorld}, call {@link #tick()} on the server tick and forward block-change
 * notifications; all engine writes go through the shared {@link StarbeamRuntime} worker.
 *
 * <h2>Data flow</h2>
 * <ul>
 *   <li>{@link #start()} first tries the configured hot {@code .sbsnap} fast snapshot (when its
 *       world/origin/domain/policy/island metadata matches and no takeover oracle is active): it
 *       installs the snapshot's already-indexed engine and starts the {@link StarbeamRuntime} worker
 *       at the snapshot's epoch/revision. If the hot file is missing/unreadable/mismatched it tries
 *       the gzip archive {@code .sbsnap.gz} next to it, and a gzip cold load best-effort materializes
 *       the hot file. If neither is usable (or takeover mode is active) it scans the whole world
 *       through the takeover oracles or {@link PlatformWorld#isPassable} into a fresh
 *       {@link BinaryStarMap}, builds a {@link SealEngine} and {@code rebuildIndexFromMap()}, and
 *       starts the worker. Explicit {@link #resyncNow()}/{@link #tick()} rescans always use the live
 *       world/oracle, never a snapshot. {@link #exportFastSnapshot(Path)} (hot only) and
 *       {@link #exportFastSnapshot(Path, Path)} (dual hot + gzip under one pause window) write
 *       snapshots non-destructively from the published engine without releasing the host.</li>
 *   <li>{@link #notifyBlockChanged}/{@link #notifyBlocksChanged} only record region-local positions in
 *       a coalescing pending set (position -&gt; notification sequence). No world read and no engine
 *       write happens in a notification.</li>
 *   <li>On a queue-full fence the {@link StarbeamRuntime} fails every discarded Apply future
 *       explicitly, enters {@code RESYNCING}, and automatically rebuilds a fresh baseline from the
 *       CURRENT world through the current oracle snapshot (via the recovery source injected below),
 *       publishing epoch+1. That rebuild runs on the runtime's recovery thread, takes no host lock,
 *       and is deferred while a user pause is active. Pending notifications are kept across the
 *       rebuild; once the runtime is RUNNING again, tick() diffs them against the recovered baseline.
 *       tick()'s RESYNCING branch remains an explicit fallback (e.g. while paused, or when
 *       {@code autoResyncOnOverload} is enabled) for oracle registration / {@link #requestResync()}
 *       / {@link #resyncNow()}.</li>
 *   <li>{@link #tick()} runs on the server thread and is non-blocking with respect to the worker.
 *       It first performs a baseline rescan when one is due (oracle registration/unregistration,
 *       explicit rescan, or a RESYNCING runtime as the tick fallback), then finalizes an applied
 *       in-flight batch, and only when the runtime is quiescent reads the world/oracle for every
 *       pending position, diffs against the <b>applied</b> map, and submits the actual
 *       barrier&lt;-&gt;passable transitions as one runtime batch. Positions are removed from pending
 *       only when they are verified to match the applied map (no-op) or when the batch that
 *       reflects their latest notification sequence has been applied.</li>
 * </ul>
 *
 * <h2>Why this is safe against stale SEALED</h2>
 * <ul>
 *   <li>The applied {@code SealEngine.map()} is the barrier mirror. It is never edited directly by
 *       the host and never assumed to reflect a submitted-but-unapplied batch.</li>
 *   <li>While an accepted batch is unapplied, {@code accepted != applied}, the pending entry keeps
 *       its original notification sequence, and the host's runtime is not quiescent. A query
 *       returns PENDING; {@link #groups()} returns an empty list.</li>
 *   <li>If the same position is notified again while the batch is in flight, its sequence is bumped.
 *       When the batch applies, the pending entry is kept (sequence mismatch) and re-diffed against
 *       the now-applied map once the runtime is quiescent. A place-then-break pair therefore cannot
 *       lose its compensating edit (no ABA/stale SEALED).</li>
 *   <li>World/oracle reads and diffs happen only while the runtime is RUNNING and
 *       accepted==applied==published with an empty queue.</li>
 * </ul>
 *
 * <h2>Threading</h2>
 * One {@link ReentrantLock} guards pending/in-flight/oracle/runtime state. {@code notify*},
 * {@code query}, {@code groups}, {@code status}, {@code stats}, {@code awaitCurrent} may be called
 * from any thread (short lock; they may wait while a tick/flush/start is scanning or resyncing).
 * {@code start}, {@code tick}, {@code flushNow}, {@code resyncNow}, {@code requestResync} and oracle
 * (un)registration are expected on the platform server/tick thread, in the same order as the
 * adapter's world edits. Oracle callbacks run on that thread. {@link #close()} is idempotent and
 * closes the runtime worker.
 *
 * <p>Not thread-safe for multiple concurrent tick/flush drivers; adapters must serialize those
 * (the internal lock does serialize them, but tick order relative to world edits is the adapter's
 * responsibility).</p>
 */
public final class PlatformHost implements StarbeamPlatformAPI, AutoCloseable {
    /** {@link #lastBuild()} value after a cold load from a {@code .sbsnap} fast snapshot. */
    public static final String BUILD_FAST_SNAPSHOT = "fast-snapshot";
    /** {@link #lastBuild()} value after a full world/oracle baseline scan. */
    public static final String BUILD_BASELINE = "baseline";
    private static final int MAX_DIM = 1024;
    private static final int[] NO_GROUPS = new int[0];

    private static final class OracleEntry {
        final BlockStateOracle oracle;
        final int priority;
        final long sequence;

        OracleEntry(BlockStateOracle oracle, int priority, long sequence) {
            this.oracle = oracle;
            this.priority = priority;
            this.sequence = sequence;
        }
    }

    /** One accepted batch that has not yet been observed as applied. */
    private static final class Inflight {
        final long revision;
        /** local packed position -> notification sequence that the submitted toggle was based on. */
        final Map<Long, Long> submitted;
        final CompletableFuture<SealEngine.BatchResult> future;

        Inflight(long revision, Map<Long, Long> submitted, CompletableFuture<SealEngine.BatchResult> future) {
            this.revision = revision;
            this.submitted = submitted;
            this.future = future;
        }
    }

    private final PlatformWorld world;
    private final PlatformConfig config;
    private final String regionId;
    private final String worldName;
    private final int sx;
    private final int sy;
    private final int sz;
    private final ReentrantLock lock = new ReentrantLock();

    /** local packed position -> latest notification sequence; insertion-ordered, coalescing. */
    private final LinkedHashMap<Long, Long> pending = new LinkedHashMap<>();
    private final List<OracleEntry> oracleEntries = new ArrayList<>();
    private volatile List<BlockStateOracle> orderedOracles = List.of();
    private volatile boolean takeoverActive;

    private StarbeamRuntime runtime;
    private long epoch;
    private long notificationSeq;
    private long oracleSeq;
    private boolean started;
    private boolean closed;
    private boolean rescanRequested;
    private String lastFailure;
    private Inflight inflight;
    private SealEngine.BatchResult lastBatchResult;
    private long lastBatchRevision = -1L;

    // diagnostics counters (guarded by lock)
    private long ticks;
    private long notifications;
    private long duplicateNotifications;
    private long ignoredNotifications;
    private long rescanRequests;
    private long rescans;
    private long rescanFailures;
    private long autoResyncs;
    private long batchesSubmitted;
    private long batchesApplied;
    private long togglesSubmitted;
    private long sameClassNoOps;
    private long rejectedSubmits;
    private long overloads;
    private long syncFailures;
    private long lastScanMillis;
    private long oracleCalls;
    private long oracleDeferred;
    private long oracleErrors;
    private long oracleNanos;
    private String lastOracleError;

    // cold-load / non-destructive fast-snapshot diagnostics (guarded by lock unless volatile)
    private String lastBuild = "-";
    private long lastLoadMillis = -1L;
    private boolean loadedFromFastSnapshot;
    private boolean loadedFromFastSnapshotArchive;
    private String lastSnapshotNote = "-";
    private long lastSnapshotSaveMillis = -1L;
    private long lastSnapshotSaveBytes = -1L;
    private long lastSnapshotSaveRevision = -1L;
    private long lastSnapshotSaveEpoch = -1L;
    private long lastSnapshotLoadBytes = -1L;
    private long lastSnapshotArchiveBytes = -1L;
    private long lastSnapshotArchiveMillis = -1L;
    private boolean lastSnapshotDual;
    private final Object snapshotSaveLock = new Object();
    /** Test hook invoked after the worker is paused and the host lock released, before the write. */
    private volatile Runnable snapshotSaveHook;
    /** True while a fast snapshot export is in progress: tick() must not rescan/submit against it. */
    private boolean snapshotExporting;

    /**
     * Outcome of a non-destructive fast snapshot export: the file replaced atomically, bytes written
     * (including the header/trailer), elapsed time and the published revision/epoch captured.
     */
    public record SnapshotWrite(Path file, long bytes, long millis, long revision, long epoch,
                                int groups, int blocks, long aCount) {
    }

    /**
     * Outcome of a dual fast snapshot export: the hot raw file plus its gzip archive, written under
     * the same worker pause and the same published revision/epoch.
     */
    public record DualSnapshotWrite(Path hotFile, long hotBytes, Path archiveFile, long archiveBytes,
                                    long millis, long gzipMillis, long revision, long epoch,
                                    int groups, int blocks, long aCount) {
    }

    /** Internal outcome shared by the hot-only and dual exports ({@code archiveFile == null} for hot-only). */
    private record ExportOutcome(Path hotFile, long hotBytes, Path archiveFile, long archiveBytes,
                                 long millis, long gzipMillis, long revision, long epoch,
                                 int groups, int blocks, long aCount) {
    }

    /**
     * Creates a host for one region. Does not scan or start any thread until {@link #start()}.
     *
     * @throws IllegalArgumentException for null world/config, extents outside 1..1024, or not-yet-valid config
     */
    public PlatformHost(PlatformWorld world, PlatformConfig config) {
        if (world == null) {
            throw new IllegalArgumentException("world");
        }
        if (config == null) {
            throw new IllegalArgumentException("config");
        }
        int wx = world.sizeX();
        int wy = world.sizeY();
        int wz = world.sizeZ();
        if (wx < 1 || wx > MAX_DIM || wy < 1 || wy > MAX_DIM || wz < 1 || wz > MAX_DIM) {
            throw new IllegalArgumentException("world extents must be in 1.." + MAX_DIM + ": "
                    + wx + "x" + wy + "x" + wz);
        }
        String wn = world.name();
        if (wn == null || wn.isBlank()) {
            wn = "world";
        }
        this.world = world;
        this.config = config;
        this.sx = wx;
        this.sy = wy;
        this.sz = wz;
        this.worldName = config.worldName() != null ? config.worldName() : wn;
        this.regionId = config.regionId() != null ? config.regionId() : wn;
    }

    /** Convenience: {@code new PlatformHost(world, PlatformConfig.defaults())}. */
    public PlatformHost(PlatformWorld world) {
        this(world, PlatformConfig.defaults());
    }

    public PlatformWorld world() {
        return world;
    }

    public PlatformConfig config() {
        return config;
    }

    @Override
    public String regionId() {
        return regionId;
    }

    @Override
    public String worldName() {
        return worldName;
    }

    @Override
    public int sizeX() {
        return sx;
    }

    @Override
    public int sizeY() {
        return sy;
    }

    @Override
    public int sizeZ() {
        return sz;
    }

    /** The public API view; this host itself implements {@link StarbeamPlatformAPI}. */
    public StarbeamPlatformAPI api() {
        return this;
    }

    // ------------------------------------------------------------------
    // lifecycle
    // ------------------------------------------------------------------

    /**
     * Starts the host: first tries the configured fast snapshot (hot {@code .sbsnap}, then gzip
     * {@code .sbsnap.gz}) and, only when neither is usable (or a takeover oracle is active), performs
     * the initial full world scan (through registered takeover oracles, else the world default) into
     * a fresh {@link BinaryStarMap}, builds the {@link SealEngine} ({@code rebuildIndexFromMap}) and
     * starts the {@link StarbeamRuntime} worker at epoch 1. Synchronous: the fallback is the
     * expensive O(sizeX*sizeY*sizeZ) baseline scan. Idempotent once started. If the scan or runtime
     * start fails, the host stays not-started, queries remain UNAVAILABLE, and the failure is
     * recorded in {@code stats()} / {@link #lastFailure()}.
     *
     * @throws IllegalStateException if the host is closed, or the baseline could not be installed
     * @throws RuntimeException          if the world/oracle read throws during the scan (the host stays
     *                                   not-started and fail-closed)
     */
    public void start() {
        lock.lock();
        try {
            if (closed) {
                throw new IllegalStateException("PlatformHost is closed");
            }
            if (started) {
                return;
            }
            long t0 = System.nanoTime();
            boolean ok;
            boolean fromSnapshot = false;
            if (takeoverActive) {
                // A snapshot only records the "+takeover" policy bit, not which oracle set produced it:
                // takeover mode must always re-classify through the live oracle chain.
                lastSnapshotNote = "skipped: takeover oracle active";
                ok = false;
            } else {
                try {
                    ok = tryStartFromFastSnapshotLocked();
                    fromSnapshot = ok;
                } catch (Throwable t) {
                    lastSnapshotNote = "failed: " + t;
                    ok = false;
                }
            }
            if (!ok) {
                try {
                    ok = rebuildBaselineLocked();
                } catch (RuntimeException | Error e) {
                    lastFailure = "BASELINE_FAILED: " + e;
                    rescanRequested = false;
                    throw e;
                }
                if (!ok) {
                    throw new IllegalStateException("baseline resync could not be installed: " + lastFailure);
                }
            }
            loadedFromFastSnapshot = fromSnapshot;
            if (!fromSnapshot) {
                loadedFromFastSnapshotArchive = false;
            }
            lastLoadMillis = (System.nanoTime() - t0) / 1_000_000L;
            lastFailure = null;
        } finally {
            lock.unlock();
        }
    }

    /**
     * Cold-load attempt used by {@link #start()} before the world/oracle baseline scan. It first
     * tries the hot {@code .sbsnap} and, when that is missing/unreadable/mismatched, the gzip archive
     * next to it ({@code .sbsnap.gz}; read via the same gzip-aware engine API). Each candidate is
     * read and validated against this host's world, origin, domain, policy and island metadata; a
     * missing file, mismatch, or any read/CRC/structure error simply falls through. A successful
     * gzip load best-effort materializes the hot file for the next load. Nothing is installed on
     * failure, so the caller falls back to {@link #rebuildBaselineLocked()}.
     */
    private boolean tryStartFromFastSnapshotLocked() {
        Path hot = config.fastSnapshotFile();
        if (hot == null) {
            lastSnapshotNote = "disabled (no fast snapshot path)";
            return false;
        }
        String hotFailure = tryLoadFastSnapshotCandidateLocked(hot, false);
        if (hotFailure == null) {
            return true;
        }
        Path archive = compressedSibling(hot);
        String archiveFailure = tryLoadFastSnapshotCandidateLocked(archive, true);
        if (archiveFailure == null) {
            lastSnapshotNote = lastSnapshotNote + " [hot " + hotFailure + "]";
            return true;
        }
        lastSnapshotNote = hotFailure + "; archive " + archiveFailure;
        return false;
    }

    /**
     * Loads one fast snapshot candidate ({@code hot} or gzip archive). Returns null on success (host
     * state installed and {@link #lastSnapshotNote} set), or a short failure description when
     * nothing was installed.
     */
    private String tryLoadFastSnapshotCandidateLocked(Path file, boolean archive) {
        if (!Files.isRegularFile(file)) {
            return "missing: " + file;
        }
        long t0 = System.nanoTime();
        try {
            FastSnapshot.Meta header = SealEngine.readFastSnapshotMeta(file);
            String mismatch = validateFastSnapshotMeta(header);
            if (mismatch != null) {
                return "mismatch: " + mismatch + " (" + file + ")";
            }
            long bytes = Files.size(file);
            FastSnapshot.Loaded loaded = SealEngine.readFastSnapshot(file);
            FastSnapshot.Meta meta = loaded.meta();
            mismatch = validateFastSnapshotMeta(meta);
            if (mismatch != null) {
                return "mismatch after read: " + mismatch + " (" + file + ")";
            }
            long epoch0 = Math.max(1L, meta.epoch);
            long rev0 = Math.max(0L, meta.revision);
            StarbeamRuntime rt = new StarbeamRuntime(loaded.engine(), epoch0, meta.policy,
                    config.queueCapacity(), rev0, recoverySource());
            runtime = rt;
            epoch = epoch0;
            rescanRequested = false;
            inflight = null;
            started = true;
            lastFailure = null;
            lastBuild = BUILD_FAST_SNAPSHOT;
            lastSnapshotLoadBytes = bytes;
            loadedFromFastSnapshotArchive = archive;
            if (archive) {
                String materializeNote;
                Path hot = config.fastSnapshotFile();
                try {
                    if (hot == null) {
                        materializeNote = "; hot not materialized (no hot path)";
                    } else {
                        FastSnapshot.gunzipFile(file, hot);
                        materializeNote = "; hot materialized: " + hot;
                    }
                } catch (Throwable t) {
                    try {
                        if (hot != null) {
                            Files.deleteIfExists(hot.resolveSibling(hot.getFileName().toString() + ".tmp"));
                        }
                    } catch (Throwable ignored) {
                    }
                    materializeNote = "; hot materialize failed: " + t;
                }
                lastSnapshotNote = "loaded: " + file + " (gzip)" + materializeNote;
            } else {
                lastSnapshotNote = "loaded: " + file;
            }
            lastLoadMillis = (System.nanoTime() - t0) / 1_000_000L;
            return null;
        } catch (Throwable t) {
            return "failed: " + t + " (" + file + ")";
        }
    }

    /** The hot snapshot's sibling gzip archive ({@code <name>.sbsnap.gz}). */
    private static Path compressedSibling(Path hot) {
        return hot.resolveSibling(hot.getFileName().toString() + FastSnapshot.COMPRESSED_SUFFIX);
    }

    /** Configured gzip fast snapshot archive next to {@link PlatformConfig#fastSnapshotFile()}, or null. */
    public Path fastSnapshotArchiveFile() {
        Path hot = config.fastSnapshotFile();
        return hot == null ? null : compressedSibling(hot);
    }

    /** Null when the snapshot metadata matches this host; otherwise a short mismatch description. */
    private String validateFastSnapshotMeta(FastSnapshot.Meta m) {
        if (m == null) {
            return "null metadata";
        }
        if (!worldName.equals(m.world)) {
            return "world " + m.world + " != " + worldName;
        }
        if (m.originX != config.originX() || m.originY != config.originY() || m.originZ != config.originZ()) {
            return "origin (" + m.originX + "," + m.originY + "," + m.originZ + ") != ("
                    + config.originX() + "," + config.originY() + "," + config.originZ() + ")";
        }
        if (m.sizeX != sx || m.sizeY != sy || m.sizeZ != sz) {
            return "domain " + m.sizeX + "x" + m.sizeY + "x" + m.sizeZ + " != " + sx + "x" + sy + "x" + sz;
        }
        String expectedPolicy = expectedPolicy();
        if (m.policy == null || !expectedPolicy.equals(m.policy)) {
            return "policy " + m.policy + " != " + expectedPolicy;
        }
        String expectedIsland = config.islandId() == null || config.islandId().isBlank()
                ? "-" : config.islandId();
        String gotIsland = m.island == null || m.island.isBlank() ? "-" : m.island;
        if (!expectedIsland.equals(gotIsland)) {
            return "island " + gotIsland + " != " + expectedIsland;
        }
        if (m.revision < 0L) {
            return "negative revision " + m.revision;
        }
        if (m.epoch < 0L) {
            return "negative epoch " + m.epoch;
        }
        return null;
    }

    private String expectedPolicy() {
        return config.policyVersion() + (takeoverActive ? "+takeover" : "");
    }

    /** True after a successful {@link #start()} (still true when the runtime later fails). */
    public boolean isStarted() {
        lock.lock();
        try {
            return started;
        } finally {
            lock.unlock();
        }
    }

    /**
     * One server tick. Non-blocking with respect to the runtime worker's batch apply: it never waits
     * for a submitted batch to complete.
     *
     * <ol>
     *   <li>If an explicit baseline rescan is due (oracle registration/unregistration,
     *       {@link #requestResync()}), or a RESYNCING runtime is observed and tick fallback is enabled
     *       ({@link PlatformConfig#autoResyncOnOverload()}), scan the world/oracle and resync the
     *       runtime (new epoch). This is the only potentially heavy in-tick work; it happens at most
     *       once per tick. A queue-full fence normally recovers automatically inside the runtime
     *       WITHOUT any tick (from the injected world/oracle recovery source), so this branch is a
     *       fallback for e.g. a user-paused worker or a runtime whose automatic rebuild was deferred.</li>
     *   <li>If a previously accepted batch has been applied, finalize it: pending entries whose
     *       notification sequence is unchanged are removed; newer re-notifications stay pending.</li>
     *   <li>If the runtime is quiescent and positions are pending, read the world/oracle, diff
     *       against the applied map, submit one batch if there are actual toggles, and keep the
     *       pending entries until that batch is observed as applied on a later tick. Same-class
     *       positions are removed without submitting.</li>
     * </ol>
     *
     * @return true if this call changed host state (installed a baseline, submitted a batch,
     *         finalized an applied batch, or cleared same-class pending positions)
     */
    public boolean tick() {
        lock.lock();
        try {
            if (closed) {
                return false;
            }
            if (snapshotExporting) {
                // Edits notified during a save wait in pending/bridge and are diffed after the save ends.
                return false;
            }
            ticks++;
            boolean did = false;
            if (!started) {
                if (!rescanRequested) {
                    return false;
                }
                return runRescanLocked();
            }
            StarbeamRuntime rt = runtime;
            if (rt == null) {
                return false;
            }
            // 1. Baseline rescan: explicit request, oracle change, or recovery from a queue-full fence.
            if (rescanRequested || rt.status() == StarbeamRuntime.Status.RESYNCING) {
                if (rescanRequested || config.autoResyncOnOverload()) {
                    if (!rescanRequested && rt.status() == StarbeamRuntime.Status.RESYNCING) {
                        autoResyncs++;
                    }
                    boolean ok = runRescanLocked();
                    if (ok) {
                        did = true;
                    }
                    rt = runtime;
                    if (rt == null || rt.status() != StarbeamRuntime.Status.RUNNING) {
                        return did;
                    }
                } else {
                    // Recovery disabled: stay PENDING/RESYNCING until an explicit resync is requested.
                    return false;
                }
            }
            if (rt.status() != StarbeamRuntime.Status.RUNNING) {
                return did;
            }
            // 2. Finalize an applied in-flight batch (only then touch the pending set).
            if (inflight != null) {
                if (rt.appliedRevision() >= inflight.revision) {
                    did |= finalizeInflightLocked(rt);
                } else {
                    // Accepted but not yet applied: never drop pending entries or diff against the map.
                    return did;
                }
            }
            // 3. Diff + submit only when the applied map is a fresh, complete baseline.
            if (!runtimeQuiescentLocked() || pending.isEmpty()) {
                return did;
            }
            return drainPendingLocked(rt) || did;
        } catch (Throwable t) {
            syncFailures++;
            lastFailure = "TICK_FAILED: " + t;
            return false;
        } finally {
            lock.unlock();
        }
    }

    /**
     * Blocking helper for tests/adapters: drives {@link #tick()} and waits until the host is fully
     * quiescent (pending empty, nothing in flight, no rescan due, runtime RUNNING and caught up), or
     * until the timeout expires. Never call from the server/tick thread with pending work (it would
     * stall the tick loop); intended for command threads, shutdown, and tests.
     *
     * @return true if the host was fully quiescent before the timeout
     */
    public boolean flushNow() {
        return flushNow(config.flushTimeoutMillis());
    }

    /** {@link #flushNow()} with an explicit timeout in milliseconds. */
    public boolean flushNow(long timeoutMs) {
        long deadline = System.nanoTime() + Math.max(1L, timeoutMs) * 1_000_000L;
        boolean recoveryTried = false;
        int spins = 0;
        while (true) {
            tick();
            lock.lock();
            try {
                if (isFullyQuiescentLocked()) {
                    return true;
                }
                if (closed) {
                    return false;
                }
                if (!started && !rescanRequested) {
                    return false;
                }
                if (started && !rescanRequested && runtime != null
                        && runtime.status() == StarbeamRuntime.Status.FAILED
                        && !recoveryTried) {
                    // One explicit recovery attempt: next tick rescans the world and resyncs.
                    recoveryTried = true;
                    rescanRequested = true;
                    continue;
                }
            } finally {
                lock.unlock();
            }
            long remaining = deadline - System.nanoTime();
            if (remaining <= 0L) {
                return false;
            }
            if (spins++ < 64) {
                Thread.onSpinWait();
            } else {
                try {
                    Thread.sleep(0L, (int) Math.min(500_000L, Math.max(1L, remaining)));
                } catch (InterruptedException e) {
                    Thread.currentThread().interrupt();
                    return false;
                }
            }
        }
    }

    /**
     * Blocking explicit rescan: rebuilds the baseline through the current oracles/world defaults,
     * installs it in the runtime under a new epoch, and leaves pending notifications pending so a
     * following {@link #tick()}/{@link #flushNow()} diffs them against the fresh map. If the host has
     * not been started yet (for example after a failed {@link #start()}), this performs the initial
     * baseline scan and starts the runtime.
     *
     * @return true when the new baseline was installed; false when closed, not installed, or the
     *         world/oracle read threw (see {@link #lastFailure()})
     */
    public boolean resyncNow() {
        lock.lock();
        try {
            if (closed) {
                return false;
            }
            rescanRequested = true;
            rescanRequests++;
            boolean ok = runRescanLocked();
            if (ok) {
                lastFailure = null;
            }
            return ok;
        } finally {
            lock.unlock();
        }
    }

    /**
     * Archive/recovery hook used by the shared service layer to install a caller-supplied engine as
     * the new baseline (group-archive v2 load mutates the current engine via
     * {@code GroupArchive.loadInto}; {@code .sbm} load supplies a freshly decoded map). The engine is
     * installed through {@code runtime.resync} under a new epoch, which fences any queued work and
     * publishes the engine atomically; pending notifications are kept and diffed afterwards.
     *
     * <p>Not a general write path: ordinary edits must go through {@code notify*}/{@code tick}/{@code flushNow}.
     * The caller is responsible for having applied any in-place mutation while the runtime was
     * quiescent (commands run on the server thread).</p>
     *
     * @return true when the engine was installed and the runtime is RUNNING again
     */
    public boolean installEngineFromArchive(SealEngine engine, long newEpoch, long timeoutMs) {
        if (engine == null) {
            throw new IllegalArgumentException("engine");
        }
        lock.lock();
        try {
            if (closed) {
                return false;
            }
            StarbeamRuntime rt = runtime;
            if (rt == null || rt.status() == StarbeamRuntime.Status.CLOSED) {
                return false;
            }
            String policy = config.policyVersion() + (takeoverActive ? "+takeover" : "");
            long rev = rt.resync(engine, newEpoch, policy, Math.max(1L, timeoutMs));
            if (rev < 0L) {
                lastFailure = "ARCHIVE_ENGINE_RESYNC_FAILED: rev=" + rev + " " + rt.statsLine();
                return false;
            }
            epoch = newEpoch;
            rescanRequested = false;
            inflight = null;
            started = true;
            lastFailure = null;
            return true;
        } finally {
            lock.unlock();
        }
    }

    @Override
    public void requestResync() {
        lock.lock();
        try {
            // Before start there is no baseline to rescan: start() will scan the world fresh.
            if (closed || !started) {
                return;
            }
            rescanRequested = true;
            rescanRequests++;
        } finally {
            lock.unlock();
        }
    }

    /**
     * Closes the runtime worker and rejects further ticks/notifications. Idempotent. Queries after
     * close return UNAVAILABLE({@code ENGINE_CLOSED}).
     */
    @Override
    public void close() {
        StarbeamRuntime rt;
        lock.lock();
        try {
            if (closed) {
                return;
            }
            closed = true;
            pending.clear();
            inflight = null;
            rescanRequested = false;
            rt = runtime;
        } finally {
            lock.unlock();
        }
        if (rt != null) {
            rt.close();
        }
    }

    /**
     * Non-destructively writes a self-contained fast snapshot of this host's current published
     * (applied) engine. The runtime worker is paused with the reference-counted
     * {@link StarbeamRuntime#pauseWorker()} for the duration of the write, so a user/test pause
     * already in effect stays in effect after the call; a concurrent {@link #tick()} is deferred and
     * notifications collected during the save stay pending until the save ends. The engine, map,
     * pending set, revision and epoch are not modified and the region stays loaded.
     *
     * <p>If accepted-but-unapplied work exists (e.g. a user-paused worker), the snapshot contains
     * the last <b>published/applied</b> state and its matching revision; the queued batch remains in
     * memory and applies after the pause is released. The file is written to a sibling staging file
     * and atomically moved over {@code target} only after the exported revision is verified to still
     * be the published one, so a failure leaves any previous snapshot intact and the worker resumed.
     * Because the worker is paused, no new apply can start; an apply already in flight when the pause
     * begins either finishes first (detected and retried) or is serialized behind the engine monitor.</p>
     *
     * @param target snapshot file to replace (parent directories are created)
     * @return the bytes, elapsed milliseconds and published revision/epoch captured
     * @throws IOException when the host is not running, the runtime is not RUNNING, or the write fails
     */
    public SnapshotWrite exportFastSnapshot(Path target) throws IOException {
        if (target == null) {
            throw new IllegalArgumentException("target");
        }
        ExportOutcome o = exportFastSnapshotInternal(target, null);
        return new SnapshotWrite(o.hotFile, o.hotBytes, o.millis, o.revision, o.epoch,
                o.groups, o.blocks, o.aCount);
    }

    /**
     * Dual snapshot export: writes the hot {@code .sbsnap} and its gzip archive
     * ({@code .sbsnap.gz}) from the same published engine/meta under a single worker pause window.
     * Non-destructive exactly like {@link #exportFastSnapshot(Path)}; both files are staged before
     * either target is replaced, so a failure (validation, gzip, or commit) restores/keeps the
     * previous pair intact and never leaves a hot/archive pair from different revisions.
     *
     * @param hotTarget raw snapshot target (e.g. {@code domain.sbsnap})
     * @param archiveTarget gzip archive target (e.g. {@code domain.sbsnap.gz})
     */
    public DualSnapshotWrite exportFastSnapshot(Path hotTarget, Path archiveTarget) throws IOException {
        if (hotTarget == null) {
            throw new IllegalArgumentException("hotTarget");
        }
        if (archiveTarget == null) {
            throw new IllegalArgumentException("archiveTarget");
        }
        if (hotTarget.toAbsolutePath().normalize().equals(archiveTarget.toAbsolutePath().normalize())) {
            throw new IllegalArgumentException("hot and archive targets must differ");
        }
        ExportOutcome o = exportFastSnapshotInternal(hotTarget, archiveTarget);
        return new DualSnapshotWrite(o.hotFile, o.hotBytes, o.archiveFile, o.archiveBytes,
                o.millis, o.gzipMillis, o.revision, o.epoch, o.groups, o.blocks, o.aCount);
    }

    /** Alias of the dual {@link #exportFastSnapshot(Path, Path)}. */
    public DualSnapshotWrite exportFastSnapshotDual(Path hotTarget, Path archiveTarget) throws IOException {
        return exportFastSnapshot(hotTarget, archiveTarget);
    }

    private ExportOutcome exportFastSnapshotInternal(Path hotTarget, Path archiveTarget) throws IOException {
        synchronized (snapshotSaveLock) {
            long t0 = System.nanoTime();
            StarbeamRuntime rt;
            boolean paused = false;
            lock.lock();
            try {
                if (closed) {
                    throw new IOException("host is closed");
                }
                if (!started || runtime == null) {
                    throw new IOException("host is not started");
                }
                rt = runtime;
                if (rt.status() != StarbeamRuntime.Status.RUNNING) {
                    throw new IOException("runtime is not RUNNING: " + rt.status());
                }
                if (rescanRequested) {
                    throw new IOException("baseline rescan pending; save after the resync completes");
                }
                // Reference-counted pause: a user pause already in effect is preserved.
                rt.pauseWorker();
                paused = true;
                snapshotExporting = true;
            } catch (IOException e) {
                if (paused) {
                    runtime.resumeWorker();
                    snapshotExporting = false;
                }
                throw e;
            } catch (Throwable t) {
                if (paused) {
                    runtime.resumeWorker();
                    snapshotExporting = false;
                }
                throw new IOException("fast snapshot pause failed: " + t, t);
            } finally {
                lock.unlock();
            }

            Path abs = hotTarget.toAbsolutePath();
            Path archiveAbs = archiveTarget == null ? null : archiveTarget.toAbsolutePath();
            Path dir = abs.getParent();
            Path staging = abs.resolveSibling(abs.getFileName().toString() + ".pending");
            Path archiveStaging = archiveAbs == null ? null
                    : archiveAbs.resolveSibling(archiveAbs.getFileName().toString() + ".pending");
            try {
                if (dir != null) {
                    Files.createDirectories(dir);
                }
                if (archiveAbs != null && archiveAbs.getParent() != null) {
                    Files.createDirectories(archiveAbs.getParent());
                }
                Files.deleteIfExists(staging);
                Files.deleteIfExists(staging.resolveSibling(staging.getFileName().toString() + ".tmp"));
                if (archiveStaging != null) {
                    Files.deleteIfExists(archiveStaging);
                    Files.deleteIfExists(archiveStaging.resolveSibling(
                            archiveStaging.getFileName().toString() + ".tmp"));
                }
                IOException last = null;
                Runnable hook = snapshotSaveHook;
                boolean hookRan = false;
                int attempts = 0;
                while (attempts < 4) {
                    attempts++;
                    StarbeamRuntime.PublishedState pub = rt.published();
                    if (pub == null || pub.engine() != rt.engine() || pub.revision() != rt.appliedRevision()) {
                        last = new IOException("no consistent published state: " + rt.statsLine());
                        sleepBriefly(attempts);
                        continue;
                    }
                    FastSnapshot.Meta meta = snapshotMeta(pub);
                    if (hook != null && !hookRan) {
                        hookRan = true;
                        hook.run();
                    }
                    SealEngine eng = pub.engine();
                    synchronized (eng) {
                        eng.exportFastSnapshot(staging, meta);
                    }
                    long gzipStart = System.nanoTime();
                    if (archiveStaging != null) {
                        FastSnapshot.gzipFile(staging, archiveStaging);
                    }
                    long gzipMs = archiveStaging == null ? 0L : (System.nanoTime() - gzipStart) / 1_000_000L;
                    if (rt.acceptedRevision() > rt.appliedRevision()) {
                        // An apply that was already past the pause gate may have mutated the engine and
                        // still be about to publish: give its commit a moment before comparing revisions.
                        sleepBriefly(2);
                    }
                    // The engine we serialized must still be the published state. If an apply that
                    // was already in flight committed during the write, retry with the new state.
                    StarbeamRuntime.PublishedState after = rt.published();
                    if (after != null && after.engine() == pub.engine() && after.revision() == pub.revision()
                            && rt.appliedRevision() == pub.revision()) {
                        if (archiveAbs == null) {
                            moveAtomically(staging, abs);
                        } else {
                            commitDual(staging, abs, archiveStaging, archiveAbs);
                        }
                        long bytes = Files.size(abs);
                        long archiveBytes = archiveAbs == null ? -1L : Files.size(archiveAbs);
                        long ms = (System.nanoTime() - t0) / 1_000_000L;
                        lock.lock();
                        try {
                            lastSnapshotSaveMillis = ms;
                            lastSnapshotSaveBytes = bytes;
                            lastSnapshotArchiveBytes = archiveBytes;
                            lastSnapshotArchiveMillis = gzipMs;
                            lastSnapshotDual = archiveAbs != null;
                            lastSnapshotSaveRevision = meta.revision;
                            lastSnapshotSaveEpoch = meta.epoch;
                            lastSnapshotNote = archiveAbs == null ? "saved: " + abs
                                    : "saved dual: " + abs + " + " + archiveAbs;
                        } finally {
                            lock.unlock();
                        }
                        return new ExportOutcome(abs, bytes, archiveAbs, archiveBytes, ms, gzipMs,
                                meta.revision, meta.epoch, meta.groupCount, meta.blockCount, meta.aCount);
                    }
                    last = new IOException("runtime advanced during snapshot export (captured rev="
                            + pub.revision() + ", applied=" + rt.appliedRevision() + ")");
                    sleepBriefly(attempts);
                }
                throw last != null ? last : new IOException("fast snapshot export did not converge");
            } catch (IOException e) {
                lock.lock();
                try {
                    lastSnapshotNote = "save failed: " + e;
                } finally {
                    lock.unlock();
                }
                throw e;
            } catch (Throwable t) {
                IOException e = new IOException("fast snapshot save failed: " + t, t);
                lock.lock();
                try {
                    lastSnapshotNote = "save failed: " + e;
                } finally {
                    lock.unlock();
                }
                throw e;
            } finally {
                try {
                    Files.deleteIfExists(staging);
                    Files.deleteIfExists(staging.resolveSibling(staging.getFileName().toString() + ".tmp"));
                    if (archiveStaging != null) {
                        Files.deleteIfExists(archiveStaging);
                        Files.deleteIfExists(archiveStaging.resolveSibling(
                                archiveStaging.getFileName().toString() + ".tmp"));
                    }
                } catch (Throwable ignored) {
                }
                lock.lock();
                try {
                    if (paused) {
                        rt.resumeWorker();
                    }
                    snapshotExporting = false;
                } finally {
                    lock.unlock();
                }
            }
        }
    }

    /** Alias of {@link #exportFastSnapshot(Path)} for callers using the platform save naming. */
    public SnapshotWrite saveFastSnapshot(Path target) throws IOException {
        return exportFastSnapshot(target);
    }

    /**
     * Non-destructively saves to {@link PlatformConfig#fastSnapshotFile()}.
     *
     * @throws IOException when no snapshot path is configured or the export fails
     */
    public SnapshotWrite saveFastSnapshot() throws IOException {
        Path target = config.fastSnapshotFile();
        if (target == null) {
            throw new IOException("no fast snapshot file configured for this host");
        }
        return exportFastSnapshot(target);
    }

    /**
     * Dual save ({@code hotTarget} + gzip archive) under one pause window; see
     * {@link #exportFastSnapshot(Path, Path)}.
     */
    public DualSnapshotWrite saveFastSnapshotDual(Path hotTarget, Path archiveTarget) throws IOException {
        return exportFastSnapshot(hotTarget, archiveTarget);
    }

    /**
     * Non-destructively saves both configured fast snapshot files ({@link PlatformConfig#fastSnapshotFile()}
     * and its {@code .gz} sibling) under one pause window.
     */
    public DualSnapshotWrite saveFastSnapshotDual() throws IOException {
        Path hot = config.fastSnapshotFile();
        if (hot == null) {
            throw new IOException("no fast snapshot file configured for this host");
        }
        return exportFastSnapshot(hot, compressedSibling(hot));
    }

    /**
     * Stages hot + gzip files, then commits both. The previous pair is kept via same-directory backup
     * links/copies until both replacements succeed; if the second move fails the first target is
     * restored and the backups are retained when restoration itself fails.
     */
    private static void commitDual(Path hotStaging, Path hotTarget, Path gzStaging, Path gzTarget)
            throws IOException {
        Path hotBackup = hotTarget.resolveSibling(hotTarget.getFileName().toString() + ".bak");
        Path gzBackup = gzTarget.resolveSibling(gzTarget.getFileName().toString() + ".bak");
        boolean hotExisted = Files.exists(hotTarget);
        boolean gzExisted = Files.exists(gzTarget);
        boolean keepBackups = false;
        try {
            if (hotExisted) {
                backupFile(hotTarget, hotBackup);
            }
            if (gzExisted) {
                backupFile(gzTarget, gzBackup);
            }
            moveAtomically(hotStaging, hotTarget);
            try {
                moveAtomically(gzStaging, gzTarget);
            } catch (IOException e) {
                try {
                    if (hotExisted) {
                        moveAtomically(hotBackup, hotTarget);
                    } else {
                        Files.deleteIfExists(hotTarget);
                    }
                } catch (Throwable rollbackFailure) {
                    keepBackups = true;
                    e.addSuppressed(rollbackFailure);
                }
                throw e;
            }
        } finally {
            if (!keepBackups) {
                try {
                    Files.deleteIfExists(hotBackup);
                } catch (Throwable ignored) {
                }
                try {
                    Files.deleteIfExists(gzBackup);
                } catch (Throwable ignored) {
                }
            }
        }
    }

    private static void backupFile(Path target, Path backup) throws IOException {
        Files.deleteIfExists(backup);
        try {
            Files.createLink(backup, target);
        } catch (Throwable linkUnsupported) {
            Files.copy(target, backup, StandardCopyOption.REPLACE_EXISTING);
        }
    }

    /** Builds the fast snapshot metadata for a published state from this host's config/domain. */
    private FastSnapshot.Meta snapshotMeta(StarbeamRuntime.PublishedState pub) {
        FastSnapshot.Meta meta = new FastSnapshot.Meta();
        meta.world = worldName;
        meta.originX = config.originX();
        meta.originY = config.originY();
        meta.originZ = config.originZ();
        meta.sizeX = sx;
        meta.sizeY = sy;
        meta.sizeZ = sz;
        meta.revision = pub.revision();
        meta.epoch = pub.epoch();
        meta.policy = pub.policyVersion();
        meta.island = config.islandId() == null || config.islandId().isBlank() ? "-" : config.islandId();
        return meta;
    }

    private static void moveAtomically(Path from, Path to) throws IOException {
        try {
            Files.move(from, to, StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE);
        } catch (AtomicMoveNotSupportedException e) {
            Files.move(from, to, StandardCopyOption.REPLACE_EXISTING);
        }
    }

    private static void sleepBriefly(int attempt) {
        try {
            Thread.sleep(Math.min(20L, 1L + attempt));
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        }
    }

    // ------------------------------------------------------------------
    // notifications
    // ------------------------------------------------------------------

    @Override
    public void notifyBlockChanged(int x, int y, int z) {
        lock.lock();
        try {
            notifyLocked(x, y, z);
        } finally {
            lock.unlock();
        }
    }

    @Override
    public void notifyBlocksChanged(Collection<int[]> positions) {
        if (positions == null || positions.isEmpty()) {
            return;
        }
        lock.lock();
        try {
            for (int[] p : positions) {
                if (p == null || p.length < 3) {
                    ignoredNotifications++;
                    continue;
                }
                notifyLocked(p[0], p[1], p[2]);
            }
        } finally {
            lock.unlock();
        }
    }

    private void notifyLocked(int x, int y, int z) {
        if (closed || x < 0 || y < 0 || z < 0 || x >= sx || y >= sy || z >= sz) {
            ignoredNotifications++;
            return;
        }
        long local = BinaryStarMap.pack(x, y, z);
        long s = ++notificationSeq;
        Long prev = pending.put(local, s);
        notifications++;
        if (prev != null) {
            duplicateNotifications++;
        }
    }

    // ------------------------------------------------------------------
    // queries
    // ------------------------------------------------------------------

    @Override
    public PlatformQueryResult query(int x, int y, int z) {
        lock.lock();
        try {
            StarbeamRuntime rt = runtime;
            if (closed) {
                return unavailable(rt, "ENGINE_CLOSED");
            }
            if (x < 0 || y < 0 || z < 0 || x >= sx || y >= sy || z >= sz) {
                return unavailable(rt, "OUT_OF_DOMAIN");
            }
            if (!started || rt == null) {
                return unavailable(rt, "NOT_STARTED");
            }
            if (rescanRequested) {
                return pending("RESCAN_PENDING", rt);
            }
            StarbeamRuntime.Status st = rt.status();
            if (st == StarbeamRuntime.Status.FAILED) {
                return unavailable(rt, "ENGINE_FAILED");
            }
            if (st == StarbeamRuntime.Status.CLOSED) {
                return unavailable(rt, "ENGINE_CLOSED");
            }
            if (st != StarbeamRuntime.Status.RUNNING) {
                return pending(st == StarbeamRuntime.Status.RESYNCING ? "RESYNC_REQUIRED" : "BASELINE_NOT_READY", rt);
            }
            // Host-level freshness: notified positions or an accepted, unapplied batch mean the
            // published map may lag the world. Never answer SEALED/OPEN from it.
            if (inflight != null || !pending.isEmpty()) {
                return pending("PENDING_BLOCK_CHANGES", rt);
            }
            long local = BinaryStarMap.pack(x, y, z);
            SealQueryResult q = rt.tryCurrent(local);
            return convert(rt, q);
        } finally {
            lock.unlock();
        }
    }

    @Override
    public PlatformQueryResult awaitCurrent(int x, int y, int z, long timeoutMs) {
        long deadline = System.nanoTime() + Math.max(1L, timeoutMs) * 1_000_000L;
        int spins = 0;
        while (true) {
            PlatformQueryResult q = query(x, y, z);
            if (q.verdict() != PlatformVerdict.PENDING) {
                return q;
            }
            long remaining = deadline - System.nanoTime();
            if (remaining <= 0L) {
                return new PlatformQueryResult(PlatformVerdict.PENDING, "TIMEOUT", q.revision(), q.epoch(),
                        q.observedRevision(), q.requiredRevision(), -1, 0, false, false, 0, false, NO_GROUPS);
            }
            if (spins++ < 64) {
                Thread.onSpinWait();
            } else {
                try {
                    Thread.sleep(0L, (int) Math.min(500_000L, Math.max(1L, remaining)));
                } catch (InterruptedException e) {
                    Thread.currentThread().interrupt();
                    return new PlatformQueryResult(PlatformVerdict.PENDING, "INTERRUPTED", q.revision(), q.epoch(),
                            q.observedRevision(), q.requiredRevision(), -1, 0, false, false, 0, false, NO_GROUPS);
                }
            }
        }
    }

    private PlatformQueryResult convert(StarbeamRuntime rt, SealQueryResult q) {
        if (q instanceof SealQueryResult.Current c) {
            PlatformVerdict v = "SEALED".equals(c.verdict()) ? PlatformVerdict.SEALED : PlatformVerdict.OPEN;
            return new PlatformQueryResult(v, c.reason(), c.revision(), c.epoch(), c.observedRevision(),
                    c.requiredRevision(), c.groupId(), c.groupSize(), c.a(), c.barrier(), c.columnMask(),
                    c.allSixHit(), c.groupsTouching());
        }
        if (q instanceof SealQueryResult.Pending p) {
            return new PlatformQueryResult(PlatformVerdict.PENDING, p.reason(), rt.appliedRevision(), p.epoch(),
                    p.observedRevision(), p.requiredRevision(), -1, 0, false, false, 0, false, NO_GROUPS);
        }
        if (q instanceof SealQueryResult.Unavailable u) {
            return new PlatformQueryResult(PlatformVerdict.UNAVAILABLE, u.reason(), rt.appliedRevision(), u.epoch(),
                    u.observedRevision(), u.requiredRevision(), -1, 0, false, false, 0, false, NO_GROUPS);
        }
        return unavailable(rt, "INCONSISTENT_SNAPSHOT");
    }

    private PlatformQueryResult pending(String reason, StarbeamRuntime rt) {
        long applied = rt.appliedRevision();
        long accepted = rt.acceptedRevision();
        long required;
        if (accepted > applied) {
            // A batch is accepted but not applied yet: the fresh answer needs that revision.
            required = accepted;
        } else if (inflight != null && applied >= inflight.revision) {
            // The batch has applied; only this host's pending-set finalization is still due.
            required = applied;
        } else {
            // Notified positions / a due rescan need at least the next revision.
            required = applied + 1L;
        }
        return new PlatformQueryResult(PlatformVerdict.PENDING, reason, applied, rt.epoch(), applied, required,
                -1, 0, false, false, 0, false, NO_GROUPS);
    }

    private PlatformQueryResult unavailable(StarbeamRuntime rt, String reason) {
        long rev = rt == null ? -1L : rt.appliedRevision();
        long acc = rt == null ? 0L : rt.acceptedRevision();
        long ep = rt == null ? 0L : rt.epoch();
        return new PlatformQueryResult(PlatformVerdict.UNAVAILABLE, reason, rev, ep, rev, acc,
                -1, 0, false, false, 0, false, NO_GROUPS);
    }

    @Override
    public List<PlatformGroupInfo> groups() {
        lock.lock();
        try {
            if (!isFullyQuiescentLocked()) {
                return List.of();
            }
            StarbeamRuntime rt = runtime;
            SealEngine eng = rt.engine();
            long rev = rt.appliedRevision();
            List<PlatformGroupInfo> out = new ArrayList<>();
            synchronized (eng) {
                for (int g : eng.groupIds()) {
                    int size = eng.sizeOf(g);
                    if (size <= 0) {
                        continue;
                    }
                    out.add(new PlatformGroupInfo(regionId, g,
                            eng.isOpen(g) ? PlatformVerdict.OPEN : PlatformVerdict.SEALED, size));
                }
            }
            // A batch could only be accepted by this host (which holds the state lock) or applied by
            // the worker; discard the snapshot unless the host is still fully fresh at the same revision.
            if (runtime == null || !isFullyQuiescentLocked() || runtime.appliedRevision() != rev) {
                return List.of();
            }
            return List.copyOf(out);
        } finally {
            lock.unlock();
        }
    }

    // ------------------------------------------------------------------
    // takeover-mode oracles
    // ------------------------------------------------------------------

    @Override
    public void registerBlockStateOracle(BlockStateOracle oracle) {
        if (oracle == null) {
            return;
        }
        registerBlockStateOracle(oracle, oracle.priority());
    }

    @Override
    public void registerBlockStateOracle(BlockStateOracle oracle, int priority) {
        if (oracle == null) {
            return;
        }
        lock.lock();
        try {
            if (closed) {
                throw new IllegalStateException("PlatformHost is closed");
            }
            oracleEntries.removeIf(e -> e.oracle == oracle);
            oracleEntries.add(new OracleEntry(oracle, priority, ++oracleSeq));
            publishOraclesLocked();
            // Fail-closed: from this instant queries are PENDING; the baseline is rebuilt through the
            // new oracle set on the next tick / flushNow / resyncNow. Before start() the oracle set is
            // simply used by the initial scan instead.
            if (started) {
                rescanRequested = true;
                rescanRequests++;
            }
        } finally {
            lock.unlock();
        }
    }

    @Override
    public boolean unregisterBlockStateOracle(BlockStateOracle oracle) {
        if (oracle == null) {
            return false;
        }
        lock.lock();
        try {
            boolean removed = oracleEntries.removeIf(e -> e.oracle == oracle);
            if (removed) {
                publishOraclesLocked();
                if (started && !closed) {
                    rescanRequested = true;
                    rescanRequests++;
                }
            }
            return removed;
        } finally {
            lock.unlock();
        }
    }

    @Override
    public List<BlockStateOracle> blockStateOracles() {
        return orderedOracles;
    }

    @Override
    public boolean isTakeoverMode() {
        return takeoverActive;
    }

    private void publishOraclesLocked() {
        List<OracleEntry> sorted = new ArrayList<>(oracleEntries);
        sorted.sort((a, b) -> {
            int c = Integer.compare(b.priority, a.priority);
            return c != 0 ? c : Long.compare(a.sequence, b.sequence);
        });
        List<BlockStateOracle> list = new ArrayList<>(sorted.size());
        for (OracleEntry e : sorted) {
            list.add(e.oracle);
        }
        orderedOracles = List.copyOf(list);
        takeoverActive = !list.isEmpty();
    }

    // ------------------------------------------------------------------
    // baseline scan / runtime install
    // ------------------------------------------------------------------

    /**
     * Scans the whole world into a fresh map/engine and installs it (first runtime construction or
     * {@code runtime.resync}). On success clears rescanRequested and any stale in-flight token; on
     * failure keeps rescanRequested and records lastFailure. May throw if the world/oracle read throws
     * during the scan (nothing is installed then; the previous runtime, if any, is left untouched).
     */
    private boolean rebuildBaselineLocked() {
        long t0 = System.nanoTime();
        List<BlockStateOracle> oracles = orderedOracles;
        boolean takeover = !oracles.isEmpty();
        SealEngine freshEngine = scanBaselineEngine(oracles, takeover, true);
        long t1 = System.nanoTime();
        StarbeamRuntime rt = runtime;
        // The runtime may have auto-recovered after an overflow fence since our cached epoch was
        // last updated; always continue from the runtime's published epoch.
        long nextEpoch = Math.max(epoch, rt == null ? epoch : rt.epoch()) + 1L;
        String policy = config.policyVersion() + (takeover ? "+takeover" : "");

        boolean installed;
        if (rt == null || rt.status() == StarbeamRuntime.Status.CLOSED) {
            runtime = new StarbeamRuntime(freshEngine, nextEpoch, policy, config.queueCapacity(),
                    0L, recoverySource());
            installed = true;
        } else {
            long rev = rt.resync(freshEngine, nextEpoch, policy, resyncWaitMillis());
            installed = rev >= 0L;
        }
        long t2 = System.nanoTime();
        lastScanMillis = (t1 - t0) / 1_000_000L;
        if (installed) {
            epoch = nextEpoch;
            rescanRequested = false;
            inflight = null;
            started = true;
            lastFailure = null;
            lastBuild = BUILD_BASELINE;
            rescans++;
            return true;
        }
        // Resync timed out/failed: the old in-flight token no longer describes the runtime state;
        // pending positions stay pending and are re-diffed after a retry succeeds.
        rescanFailures++;
        inflight = null;
        rescanRequested = true;
        lastFailure = "BASELINE_RESYNC_FAILED (" + ((t2 - t0) / 1_000_000L) + "ms): "
                + (runtime == null ? "runtime=null" : runtime.statsLine());
        return false;
    }

    /**
     * Scans the world (and a snapshot oracle list, if any) into a fresh indexed engine. Called
     * under the host lock by an explicit scan ({@code recordOracleStats=true}) and on the runtime's
     * automatic overflow-recovery thread ({@code false}, no host lock held).
     */
    private SealEngine scanBaselineEngine(List<BlockStateOracle> oracles, boolean takeover,
                                          boolean recordOracleStats) {
        BinaryStarMap freshMap = new BinaryStarMap(sx, sy, sz);
        // The fresh map starts ALL_BARRIER, so 16-aligned padding outside the declared world extents
        // stays BARRIER (fail-closed outside boundary). Carve only passable world cells.
        long calls = 0L, deferred = 0L, errors = 0L, nanos = 0L;
        String lastError = null;
        for (int y = 0; y < sy; y++) {
            for (int z = 0; z < sz; z++) {
                for (int x = 0; x < sx; x++) {
                    boolean passableByDefault = world.isPassable(x, y, z);
                    boolean barrier;
                    if (!takeover) {
                        barrier = !passableByDefault;
                    } else {
                        if (recordOracleStats) {
                            calls++;
                        }
                        long ot0 = recordOracleStats ? System.nanoTime() : 0L;
                        BlockClassification result = null;
                        for (BlockStateOracle oracle : oracles) {
                            try {
                                result = oracle.classify(x, y, z, passableByDefault);
                            } catch (Throwable t) {
                                result = null;
                                if (recordOracleStats) {
                                    errors++;
                                    lastError = oracle.getClass().getName() + "@" + x + "," + y + "," + z + ": " + t;
                                }
                            }
                            if (result != null) {
                                break;
                            }
                        }
                        if (recordOracleStats) {
                            nanos += System.nanoTime() - ot0;
                        }
                        if (result == null) {
                            if (recordOracleStats) {
                                deferred++;
                            }
                            barrier = !passableByDefault;
                        } else {
                            barrier = result == BlockClassification.BARRIER;
                        }
                    }
                    if (!barrier) {
                        freshMap.setBarrier(x, y, z, false);
                    }
                }
            }
        }
        // Bulk carving from the ALL_BARRIER default does not update line extrema; recompute once.
        freshMap.rebuildSummariesFromPages();
        SealEngine freshEngine = new SealEngine(freshMap);
        freshEngine.rebuildIndexFromMap();
        if (recordOracleStats) {
            oracleCalls += calls;
            oracleDeferred += deferred;
            oracleErrors += errors;
            oracleNanos += nanos;
            if (lastError != null) {
                lastOracleError = lastError;
            }
        }
        return freshEngine;
    }

    /**
     * Recovery baseline source injected into the runtime: after a queue-full fence the runtime
     * rebuilds the baseline from the CURRENT world through the current oracle snapshot on its own
     * recovery thread, then publishes it as epoch+1. It deliberately takes no host lock (a tick or
     * flush holding that lock may be waiting on an explicit {@code runtime.resync}), and it does
     * not mutate host counters; oracle registration changes set {@code rescanRequested} and are
     * applied by the next explicit tick rescan.
     */
    private StarbeamRuntime.RecoveryBaselineSource recoverySource() {
        return request -> {
            List<BlockStateOracle> oracles = orderedOracles;
            boolean takeover = !oracles.isEmpty();
            SealEngine fresh = scanBaselineEngine(oracles, takeover, false);
            String policy = config.policyVersion() + (takeover ? "+takeover" : "");
            return new StarbeamRuntime.RecoveryBaseline(fresh, request.epoch() + 1L, policy, null);
        };
    }

    private long resyncWaitMillis() {
        return Math.max(1000L, config.flushTimeoutMillis());
    }

    private boolean runRescanLocked() {
        rescanRequested = true;
        try {
            return rebuildBaselineLocked();
        } catch (Throwable t) {
            rescanFailures++;
            rescanRequested = true;
            lastFailure = "RESCAN_FAILED: " + t;
            return false;
        }
    }

    /**
     * Desired classification for one in-bounds local coordinate: the world default, unless takeover
     * mode is active, in which case oracles are consulted in priority/registration order and the
     * first non-null answer wins; deferred/throwing oracles fall through to the world default.
     */
    private boolean desiredBarrierLocked(int x, int y, int z) {
        boolean passableByDefault = world.isPassable(x, y, z);
        if (!takeoverActive) {
            return !passableByDefault;
        }
        List<BlockStateOracle> current = orderedOracles;
        long t0 = System.nanoTime();
        oracleCalls++;
        BlockClassification result = null;
        for (BlockStateOracle oracle : current) {
            try {
                result = oracle.classify(x, y, z, passableByDefault);
            } catch (Throwable t) {
                oracleErrors++;
                lastOracleError = oracle.getClass().getName() + "@" + x + "," + y + "," + z + ": " + t;
                result = null;
            }
            if (result != null) {
                break;
            }
        }
        oracleNanos += System.nanoTime() - t0;
        if (result == null) {
            oracleDeferred++;
            return !passableByDefault;
        }
        return result == BlockClassification.BARRIER;
    }

    // ------------------------------------------------------------------
    // tick steps
    // ------------------------------------------------------------------

    /**
     * Reflects an applied batch: drops only pending entries not re-notified since submission. A
     * batch whose future failed (overflow fence / apply failure) was NOT applied: keep every pending
     * entry so it is re-diffed against the recovered baseline. With D-04 auto recovery the runtime
     * publishes a new baseline at the fence revision, which can be &gt;= inflight.revision even
     * though the inflight batch itself was discarded; the failed future is the authoritative signal.
     */
    private boolean finalizeInflightLocked(StarbeamRuntime rt) {
        Inflight inf = inflight;
        inflight = null;
        boolean failed = inf.future != null && inf.future.isCompletedExceptionally();
        if (failed) {
            // Pending entries stay pending; the next tick (once RUNNING) re-diffs the world against
            // the new baseline and resubmits only the actual differences.
            return true;
        }
        for (Map.Entry<Long, Long> e : inf.submitted.entrySet()) {
            Long cur = pending.get(e.getKey());
            if (cur != null && cur.longValue() == e.getValue().longValue()) {
                pending.remove(e.getKey());
            }
        }
        batchesApplied++;
        if (inf.future != null && inf.future.isDone() && !inf.future.isCompletedExceptionally()) {
            SealEngine.BatchResult br = inf.future.getNow(null);
            if (br != null) {
                lastBatchResult = br;
                lastBatchRevision = inf.revision;
            }
        }
        return true;
    }

    /**
     * Reads world/oracle for every pending position, diffs against the applied map and submits one
     * batch of actual toggles. Precondition: runtime quiescent, inflight == null, pending non-empty.
     * Same-class positions are removed immediately; toggled positions stay pending until the batch
     * is applied. If the runtime rejects the submit, every pending position stays pending.
     */
    private boolean drainPendingLocked(StarbeamRuntime rt) {
        BinaryStarMap appliedMap = rt.engine().map();
        List<EngineChange> changes = new ArrayList<>();
        Map<Long, Long> submitted = new LinkedHashMap<>();
        List<Long> noOps = new ArrayList<>();
        for (Map.Entry<Long, Long> e : pending.entrySet()) {
            long local = e.getKey();
            long seq = e.getValue();
            int x = BinaryStarMap.px(local);
            int y = BinaryStarMap.py(local);
            int z = BinaryStarMap.pz(local);
            boolean desiredBarrier = desiredBarrierLocked(x, y, z);
            if (appliedMap.isBarrier(local) == desiredBarrier) {
                noOps.add(local);
            } else {
                changes.add(desiredBarrier ? EngineChange.barrier(x, y, z) : EngineChange.passable(x, y, z));
                submitted.put(local, seq);
            }
        }
        boolean did = false;
        if (!noOps.isEmpty()) {
            for (Long p : noOps) {
                // Same-class verified against the applied map under the state lock: no re-notification
                // can interleave here, so the pending entry can be dropped without submitting.
                pending.remove(p);
            }
            sameClassNoOps += noOps.size();
            did = true;
        }
        if (changes.isEmpty()) {
            return did;
        }
        StarbeamRuntime.SubmitResult sr;
        try {
            // submitChangesWithFuture only allocates the completion future so the batch result can be
            // captured after apply; tick never waits on it.
            sr = rt.submitChangesWithFuture(changes);
        } catch (Throwable t) {
            rejectedSubmits++;
            lastFailure = "SUBMIT_FAILED: " + t;
            return did;
        }
        if (sr.status == StarbeamRuntime.SubmitStatus.ACCEPTED) {
            inflight = new Inflight(sr.revision, submitted, sr.future);
            batchesSubmitted++;
            togglesSubmitted += changes.size();
            return true;
        }
        rejectedSubmits++;
        if (sr.status == StarbeamRuntime.SubmitStatus.OVERLOADED) {
            overloads++;
        }
        lastFailure = "SUBMIT_REJECTED: " + sr.status + " " + sr.cause;
        // Pending entries are untouched; next tick recovers a RESYNCING runtime (auto rescan) and retries.
        return did;
    }

    private boolean runtimeQuiescentLocked() {
        StarbeamRuntime rt = runtime;
        if (rt == null || rt.status() != StarbeamRuntime.Status.RUNNING) {
            return false;
        }
        if (rt.acceptedRevision() != rt.appliedRevision() || rt.queueSize() != 0) {
            return false;
        }
        StarbeamRuntime.PublishedState pub = rt.published();
        return pub != null && pub.engine() == rt.engine() && pub.revision() == rt.appliedRevision();
    }

    private boolean isFullyQuiescentLocked() {
        return !closed && started && !rescanRequested && inflight == null && pending.isEmpty()
                && runtimeQuiescentLocked();
    }

    // ------------------------------------------------------------------
    // status / stats / diagnostics
    // ------------------------------------------------------------------

    @Override
    public boolean isQuiescent() {
        lock.lock();
        try {
            return isFullyQuiescentLocked();
        } finally {
            lock.unlock();
        }
    }

    @Override
    public String status() {
        lock.lock();
        try {
            return statusLocked();
        } finally {
            lock.unlock();
        }
    }

    private String statusLocked() {
        if (closed) {
            return "CLOSED";
        }
        if (!started) {
            if (runtime != null && runtime.status() == StarbeamRuntime.Status.FAILED) {
                return "FAILED";
            }
            return "NOT_STARTED";
        }
        if (rescanRequested) {
            return "RESYNCING";
        }
        StarbeamRuntime rt = runtime;
        if (rt == null) {
            return "RESYNCING";
        }
        StarbeamRuntime.Status st = rt.status();
        if (st == StarbeamRuntime.Status.FAILED) {
            return "FAILED";
        }
        if (st == StarbeamRuntime.Status.CLOSED) {
            return "CLOSED";
        }
        if (st != StarbeamRuntime.Status.RUNNING) {
            return "RESYNCING";
        }
        if (inflight != null || !pending.isEmpty()) {
            return "PENDING";
        }
        return runtimeQuiescentLocked() ? "RUNNING" : "PENDING";
    }

    @Override
    public String stats() {
        lock.lock();
        try {
            StarbeamRuntime rt = runtime;
            String rtStats = rt == null ? "runtime=null" : rt.statsLine();
            return "region=" + regionId + " world=" + worldName + " origin=(" + config.originX() + ","
                    + config.originY() + "," + config.originZ() + ") domain=" + sx + "x" + sy + "x" + sz
                    + " status=" + statusLocked() + " quiescent=" + isFullyQuiescentLocked()
                    + " epoch=" + (rt != null ? rt.epoch() : epoch) + " " + rtStats
                    + " pending=" + pending.size()
                    + " inflight=" + (inflight == null ? 0 : inflight.submitted.size())
                    + " inflightRev=" + (inflight == null ? -1L : inflight.revision)
                    + " ticks=" + ticks + " notifications=" + notifications
                    + " duplicateNotifications=" + duplicateNotifications
                    + " ignoredNotifications=" + ignoredNotifications
                    + " rescans=" + rescans + " rescanRequests=" + rescanRequests
                    + " rescanFailures=" + rescanFailures + " autoResyncs=" + autoResyncs
                    + " batchesSubmitted=" + batchesSubmitted + " batchesApplied=" + batchesApplied
                    + " togglesSubmitted=" + togglesSubmitted + " sameClassNoOps=" + sameClassNoOps
                    + " rejectedSubmits=" + rejectedSubmits + " overloads=" + overloads
                    + " syncFailures=" + syncFailures + " lastScanMs=" + lastScanMillis
                    + " lastBatchRev=" + lastBatchRevision
                    + " lastBuild=" + lastBuild + " lastLoadMs=" + lastLoadMillis
                    + " snapshotSaveMs=" + lastSnapshotSaveMillis + " snapshotBytes=" + lastSnapshotSaveBytes
                    + " snapshotArchiveBytes=" + lastSnapshotArchiveBytes
                    + " snapshotGzipMs=" + lastSnapshotArchiveMillis + " snapshotDual=" + lastSnapshotDual
                    + " snapshotLoadedFromArchive=" + loadedFromFastSnapshotArchive
                    + " snapshotRev=" + lastSnapshotSaveRevision + " snapshotNote=" + lastSnapshotNote
                    + " lastFailure=" + (lastFailure == null ? "-" : lastFailure)
                    + " | " + oracleStatsLocked();
        } finally {
            lock.unlock();
        }
    }

    private String oracleStatsLocked() {
        boolean active = takeoverActive;
        return "oracle=" + (active ? "ACTIVE(" + orderedOracles.size() + ")" : "off")
                + " oracleCalls=" + oracleCalls + " oracleDeferred=" + oracleDeferred
                + " oracleErrors=" + oracleErrors
                + " oracleMs=" + String.format(Locale.ROOT, "%.3f", oracleNanos / 1_000_000.0)
                + " oracleClasses=" + oracleEntries.size()
                + (lastOracleError == null ? "" : " lastOracleError=" + lastOracleError);
    }

    @Override
    public long revision() {
        lock.lock();
        try {
            return runtime == null ? -1L : runtime.appliedRevision();
        } finally {
            lock.unlock();
        }
    }

    @Override
    public long epoch() {
        lock.lock();
        try {
            StarbeamRuntime rt = runtime;
            return rt != null ? rt.epoch() : epoch;
        } finally {
            lock.unlock();
        }
    }

    @Override
    public int pendingCount() {
        lock.lock();
        try {
            return pending.size();
        } finally {
            lock.unlock();
        }
    }

    // ------------------------------------------------------------------
    // advanced / diagnostics hooks (tests, status commands, ops tooling)
    // ------------------------------------------------------------------

    /** Last recorded failure (scan, resync, submit or tick), or null. */
    public String lastFailure() {
        lock.lock();
        try {
            return lastFailure;
        } finally {
            lock.unlock();
        }
    }

    /** How the current baseline was built: {@link #BUILD_FAST_SNAPSHOT}, {@link #BUILD_BASELINE} or {@code -}. */
    public String lastBuild() {
        lock.lock();
        try {
            return lastBuild;
        } finally {
            lock.unlock();
        }
    }

    /** Duration of the last {@link #start()} (fast snapshot read/install + runtime start, or baseline scan). */
    public long lastLoadMillis() {
        lock.lock();
        try {
            return lastLoadMillis;
        } finally {
            lock.unlock();
        }
    }

    /** True when the last successful {@link #start()} installed the baseline from a fast snapshot. */
    public boolean loadedFromFastSnapshot() {
        lock.lock();
        try {
            return loadedFromFastSnapshot;
        } finally {
            lock.unlock();
        }
    }

    /** True when the last fast snapshot cold load came from the gzip {@code .sbsnap.gz} archive. */
    public boolean loadedFromFastSnapshotArchive() {
        lock.lock();
        try {
            return loadedFromFastSnapshotArchive;
        } finally {
            lock.unlock();
        }
    }

    /** Outcome of the most recent fast snapshot cold-load attempt (loaded/missing/mismatch/failed/skipped). */
    public String lastSnapshotNote() {
        lock.lock();
        try {
            return lastSnapshotNote;
        } finally {
            lock.unlock();
        }
    }

    /** Bytes read by the last successful fast snapshot cold load, or -1. */
    public long lastSnapshotLoadBytes() {
        lock.lock();
        try {
            return lastSnapshotLoadBytes;
        } finally {
            lock.unlock();
        }
    }

    /** Elapsed milliseconds of the last successful {@link #exportFastSnapshot(Path)}, or -1. */
    public long lastSnapshotSaveMillis() {
        lock.lock();
        try {
            return lastSnapshotSaveMillis;
        } finally {
            lock.unlock();
        }
    }

    /** Bytes written by the last successful {@link #exportFastSnapshot(Path)}, or -1. */
    public long lastSnapshotSaveBytes() {
        lock.lock();
        try {
            return lastSnapshotSaveBytes;
        } finally {
            lock.unlock();
        }
    }

    /** Bytes of the gzip archive written by the last dual save, or -1 for a hot-only save. */
    public long lastSnapshotArchiveBytes() {
        lock.lock();
        try {
            return lastSnapshotArchiveBytes;
        } finally {
            lock.unlock();
        }
    }

    /** Gzip compression milliseconds of the last dual save, or -1. */
    public long lastSnapshotArchiveMillis() {
        lock.lock();
        try {
            return lastSnapshotArchiveMillis;
        } finally {
            lock.unlock();
        }
    }

    /** True when the last successful save wrote both the hot snapshot and its gzip archive. */
    public boolean lastSnapshotDual() {
        lock.lock();
        try {
            return lastSnapshotDual;
        } finally {
            lock.unlock();
        }
    }

    /** Published revision captured by the last successful {@link #exportFastSnapshot(Path)}, or -1. */
    public long lastSnapshotSaveRevision() {
        lock.lock();
        try {
            return lastSnapshotSaveRevision;
        } finally {
            lock.unlock();
        }
    }

    /** Published epoch captured by the last successful {@link #exportFastSnapshot(Path)}, or -1. */
    public long lastSnapshotSaveEpoch() {
        lock.lock();
        try {
            return lastSnapshotSaveEpoch;
        } finally {
            lock.unlock();
        }
    }

    /**
     * Test hook: runs once inside {@link #exportFastSnapshot(Path)} after the worker pause is in
     * effect and the host lock has been released, before the snapshot is serialized. Used to hold a
     * save open while another thread notifies edits; production callers leave it null.
     */
    void setSnapshotSaveHook(Runnable hook) {
        this.snapshotSaveHook = hook;
    }

    /** Alias of {@link #stats()} for status-command style callers. */
    public String statsLine() {
        return stats();
    }

    /** Raw runtime status name (or {@code NOT_STARTED}), for diagnostics; does not include pending work. */
    public String runtimeStatus() {
        lock.lock();
        try {
            return runtime == null ? "NOT_STARTED" : runtime.status().name();
        } finally {
            lock.unlock();
        }
    }

    /** Applied {@link SealEngine.BatchResult} of the most recently finalized batch, or null. */
    public SealEngine.BatchResult lastBatchResult() {
        lock.lock();
        try {
            return lastBatchResult;
        } finally {
            lock.unlock();
        }
    }

    /** Revision of {@link #lastBatchResult()}, or -1. */
    public long lastBatchRevision() {
        lock.lock();
        try {
            return lastBatchRevision;
        } finally {
            lock.unlock();
        }
    }

    /**
     * Applied barrier map (the mirror). Diagnostics/tests only: read it while the host is quiescent;
     * it is mutated in place by the runtime worker when a batch applies.
     */
    public BinaryStarMap appliedMap() {
        lock.lock();
        try {
            return runtime == null ? null : runtime.engine().map();
        } finally {
            lock.unlock();
        }
    }

    /** Applied engine. Diagnostics/tests only; do not call mutating methods or bypass the runtime. */
    public SealEngine engine() {
        lock.lock();
        try {
            return runtime == null ? null : runtime.engine();
        } finally {
            lock.unlock();
        }
    }

    /** Underlying runtime. Advanced/test hook (e.g. pauseWorker in tests); do not bypass the host. */
    public StarbeamRuntime runtime() {
        lock.lock();
        try {
            return runtime;
        } finally {
            lock.unlock();
        }
    }

    /** Test/ops hook: pause the runtime worker so accepted batches stay unapplied (queries go PENDING). */
    public void pauseWorker() {
        lock.lock();
        try {
            if (runtime != null) {
                runtime.pauseWorker();
            }
        } finally {
            lock.unlock();
        }
    }

    /** Test/ops hook: resume the runtime worker after {@link #pauseWorker()}. */
    public void resumeWorker() {
        lock.lock();
        try {
            if (runtime != null) {
                runtime.resumeWorker();
            }
        } finally {
            lock.unlock();
        }
    }
}
