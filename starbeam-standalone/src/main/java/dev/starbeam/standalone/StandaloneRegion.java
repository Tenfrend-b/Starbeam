package dev.starbeam.standalone;

import dev.starbeam.engine.BinaryStarMap;
import dev.starbeam.engine.FastSnapshot;
import dev.starbeam.engine.GroupArchive;
import dev.starbeam.engine.SealEngine;
import dev.starbeam.engine.SealEngine.EngineChange;
import dev.starbeam.engine.archive.ArchiveMetadata;
import dev.starbeam.engine.archive.ArchiveWriteResult;
import dev.starbeam.engine.archive.LoadOptions;
import dev.starbeam.engine.archive.LoadedSector;
import dev.starbeam.engine.archive.PolicyFingerprint;
import dev.starbeam.engine.archive.SaveOptions;
import dev.starbeam.engine.archive.SbmV2Reader;
import dev.starbeam.engine.archive.SbmV2Writer;
import dev.starbeam.engine.runtime.SealQueryResult;
import dev.starbeam.engine.runtime.StarbeamRuntime;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;

/**
 * One virtual region: a {@link VirtualWorld} slice bound to a {@link BinaryStarMap} /
 * {@link SealEngine} / {@link StarbeamRuntime}, with the same semantics as the Paper plugin's
 * {@code RegionService} minus Bukkit world access.
 *
 * <p>Two edit paths are exposed, mirroring the plugin:</p>
 * <ul>
 *   <li><b>direct edits</b> ({@link #applyDirect}): a command/API-style batch. The world cells are
 *       mutated, the classification diff is submitted to the runtime, and the call waits for the
 *       batch to be applied (the region must be quiescent first).</li>
 *   <li><b>event-style sync</b> ({@link #syncWorldLocations}): used by {@link HeadlessBridge}.
 *       Only while {@link #quiescent()} (RUNNING, accepted == applied, empty queue, published state
 *       pointing at this engine) is the world diffed against the map. Otherwise every position is
 *       returned as deferred and nothing is read or submitted (1.1 ABA guard). Rejected submissions
 *       are returned for retry. Same-class positions produce no engine call.</li>
 * </ul>
 */
public final class StandaloneRegion {
    /** Semantic policy identity stored in archives; binary classification: stone=barrier, air=passable. */
    public static final String POLICY_VERSION = "starbeam-standalone-1.1";
    /** Label hashed into the .sbm mapping hash. */
    public static final String MAPPING_LABEL = "starbeam-standalone-1.1:barrier/passable";
    /** Staging suffix used while a dual save builds both archives in the same pause window. */
    private static final String DUAL_TMP_SUFFIX = ".dual.tmp";
    /** Backup suffix used to roll back a failed dual commit over pre-existing archives. */
    private static final String DUAL_BAK_SUFFIX = ".dual.bak";

    /** Outcome of one event-bridge sync call for this region (mirror of Paper RegionService.SyncOutcome). */
    public static final class SyncOutcome {
        /** Region is loaded but not quiescent (backlog/resync/not ready): nothing was read or diffed. */
        public final List<int[]> deferred = new ArrayList<>();
        /** Region was quiescent and diffed, but the runtime rejected the submission; retry later. */
        public final List<int[]> rejected = new ArrayList<>();
        /** 1 when a batch was accepted by the runtime, else 0. */
        public int accepted;
        /** Positions whose world classification already matched the map. */
        public int noChanges;
        /** Positions outside this region or duplicate in the same call. */
        public int skipped;
        /** Number of toggles in the accepted batch (0 when nothing was submitted). */
        public int toggles;
    }

    /** Result of one direct-edit call. */
    public static final class DirectResult {
        public int edits;
        public int changedWorldBlocks;
        public int toggles;
        public int skipped;
        public boolean accepted;
        public String status = "-";
        public String cause;
        public long revision = -1;
        public long nanos;
        public SealEngine.BatchResult batch;
    }

    /** Result of {@link #verify()}. */
    public record VerifyResult(boolean ok, boolean oraclePartitionEqual, long ms, String problems) {
    }

    /** Result of {@link #saveFastSnapshot(Path)}: file size and end-to-end save time (worker frozen). */
    public record FastSaveResult(String regionId, Path target, long bytes, long nanos, FastSnapshot.Meta meta) {
        public double ms() {
            return nanos / 1_000_000.0;
        }

        public String summary() {
            return String.format(Locale.ROOT,
                    "fast snapshot saved: region=%s bytes=%d saveMs=%.2f revision=%d epoch=%d A=%d groups=%d blocks=%d world=%s file=%s",
                    regionId, bytes, ms(), meta.revision, meta.epoch, meta.aCount, meta.groupCount,
                    meta.blockCount, meta.world, target);
        }
    }

    /**
     * Result of {@link #saveFastSnapshotDual(Path)}: the hot raw {@code .sbsnap} and its gzip archive
     * {@code .sbsnap.gz}, both written in one worker-freeze window. {@code rawNanos} is the raw
     * export, {@code gzipNanos} the GZIP compression and {@code commitNanos} the transactional
     * publish of both files; {@code nanos} is the whole frozen save including pause/consistency.
     */
    public record FastDualSaveResult(String regionId, Path rawTarget, Path archiveTarget, long rawBytes,
                                     long archiveBytes, long nanos, long rawNanos, long gzipNanos,
                                     long commitNanos, FastSnapshot.Meta meta) {
        public double ms() {
            return nanos / 1_000_000.0;
        }

        public double rawMs() {
            return rawNanos / 1_000_000.0;
        }

        public double gzipMs() {
            return gzipNanos / 1_000_000.0;
        }

        /** Convenience alias: the gzip archive path ({@code <rawTarget>.gz}). */
        public Path gzTarget() {
            return archiveTarget;
        }

        /** Convenience alias: the gzip archive size in bytes. */
        public long gzBytes() {
            return archiveBytes;
        }

        public double archiveRatio() {
            return rawBytes <= 0 ? 0.0 : archiveBytes / (double) rawBytes;
        }

        public String summary() {
            return String.format(Locale.ROOT,
                    "fast snapshot dual saved: region=%s rawBytes=%d archiveBytes=%d ratio=%.3f dualMs=%.2f (export=%.2f gzip=%.2f commit=%.2f) revision=%d epoch=%d A=%d groups=%d blocks=%d world=%s raw=%s archive=%s",
                    regionId, rawBytes, archiveBytes, archiveRatio(), ms(), rawMs(), gzipMs(),
                    commitNanos / 1_000_000.0, meta.revision, meta.epoch, meta.aCount, meta.groupCount,
                    meta.blockCount, meta.world, rawTarget, archiveTarget);
        }
    }

    /**
     * Result of {@link #loadFastSnapshot(Path)}: wall time split into metadata validation, engine
     * read/rebuild-free install, runtime construction, world classification sync and old-runtime
     * close, plus the restored A/group/revision/epoch.
     */
    public record FastLoadResult(String regionId, Path source, long nanos, long metaNanos, long engineNanos,
                                 long runtimeNanos, long worldSyncNanos, long closeOldNanos, long revision,
                                 long epoch, long snapshotEpoch, long aCount, int groups, int blocks) {
        public double ms() {
            return nanos / 1_000_000.0;
        }

        public String summary() {
            return String.format(Locale.ROOT,
                    "fast snapshot loaded: region=%s loadMs=%.2f (meta=%.2f engine=%.2f runtime=%.2f worldSync=%.2f closeOld=%.2f) A=%d groups=%d blocks=%d revision=%d epoch=%d snapshotEpoch=%d file=%s",
                    regionId, ms(), metaNanos / 1_000_000.0, engineNanos / 1_000_000.0,
                    runtimeNanos / 1_000_000.0, worldSyncNanos / 1_000_000.0,
                    closeOldNanos / 1_000_000.0, aCount, groups, blocks, revision, epoch,
                    snapshotEpoch, source);
        }
    }

    /**
     * Result of {@link #unload()}: pure runtime/engine/map release. No file is written, loaded
     * state is not saved, and the shared {@link VirtualWorld} keeps its classification.
     */
    public record UnloadResult(String regionId, long nanos, boolean wasLoaded, int preservedPauseDepth) {
        public double ms() {
            return nanos / 1_000_000.0;
        }

        public String summary() {
            return String.format(Locale.ROOT,
                    "region unloaded: region=%s unloadMs=%.2f wasLoaded=%s preservedPauseDepth=%d worldKept=true saved=false",
                    regionId, ms(), wasLoaded, preservedPauseDepth);
        }
    }

    private final String id;
    private final VirtualWorld world;
    private final String worldName;
    private final int originX;
    private final int originY;
    private final int originZ;
    private final int sizeX;
    private final int sizeY;
    private final int sizeZ;
    private final int queueCapacity;
    private final long opTimeoutMs;

    /**
     * The runtime is the single source of truth for the installed baseline: {@link #engine()} /
     * {@link #map()} / {@link #epoch()} read the runtime's published state, so an automatic
     * overflow recovery (which installs a fresh engine on the worker thread) becomes visible here
     * without a second, racy copy of the fields. {@code epoch} is only a fallback for the brief
     * construction window before a runtime exists.
     */
    private volatile StarbeamRuntime runtime;
    private long epoch;
    /**
     * User pause depth captured by {@link #unload()} when the runtime (and with it the runtime's
     * reference-counted pause) is released. Replayed onto the next loaded runtime, so pausing a
     * region, unloading it and loading it again does not silently resume the worker.
     */
    private int detachedPauseDepth;

    // event-bridge sync counters (mirror RegionService)
    private long syncEvents;
    private long syncLocations;
    private long syncSameClassIgnored;
    private long syncToggles;
    private long syncBatches;
    private long syncDeferredLocs;
    private long syncRejectedBatches;

    // timing breakdown of the most recent buildBaseline()/resyncBaseline() (nanos; for benchmarks)
    private long lastBuildMapNanos;
    private long lastBuildSummariesNanos;
    private long lastBuildIndexNanos;
    private long lastBuildRuntimeNanos;

    public StandaloneRegion(String id, VirtualWorld world, int originX, int originY, int originZ,
                            int sizeX, int sizeY, int sizeZ, int queueCapacity, long opTimeoutMs) {
        if (id == null || id.isBlank()) {
            throw new IllegalArgumentException("region id required");
        }
        if (sizeX < 16 || sizeY < 16 || sizeZ < 16 || (sizeX & 15) != 0 || (sizeY & 15) != 0 || (sizeZ & 15) != 0) {
            throw new IllegalArgumentException("region extents must be multiples of 16 and >= 16: "
                    + sizeX + "x" + sizeY + "x" + sizeZ);
        }
        if (sizeX > 1024 || sizeY > 1024 || sizeZ > 1024) {
            throw new IllegalArgumentException("region extents exceed 1024: " + sizeX + "x" + sizeY + "x" + sizeZ);
        }
        if (originX < 0 || originY < 0 || originZ < 0
                || originX + sizeX > world.sizeX() || originY + sizeY > world.sizeY() || originZ + sizeZ > world.sizeZ()) {
            throw new IllegalArgumentException("region " + id + " bounds exceed world");
        }
        this.id = id;
        this.world = world;
        this.worldName = world.name();
        this.originX = originX;
        this.originY = originY;
        this.originZ = originZ;
        this.sizeX = sizeX;
        this.sizeY = sizeY;
        this.sizeZ = sizeZ;
        this.queueCapacity = Math.max(1, queueCapacity);
        this.opTimeoutMs = Math.max(1L, opTimeoutMs);
        buildBaseline();
    }

    // ------------------------------------------------------------------
    // baseline / lifecycle
    // ------------------------------------------------------------------

    /** Result of scanning the world slice into a fresh map + indexed engine (with phase timings). */
    private record ScannedBaseline(SealEngine engine, long mapNanos, long summariesNanos, long indexNanos) {
    }

    /**
     * Scans the world slice into a fresh map/engine. Only the world's exception cells are visited:
     * barriers for a normal passable-default world, passable cells for a barrier-default world
     * (e.g. the R512 torus: ~2.5M A cells rather than all ~1.07B domain cells). Pure read of the
     * world: safe to call without the region monitor from the runtime's recovery thread.
     */
    private ScannedBaseline scanWorldTimed() {
        long t0 = System.nanoTime();
        BinaryStarMap freshMap = new BinaryStarMap(sizeX, sizeY, sizeZ);
        boolean defaultBarrier = world.defaultBarrier();
        if (!defaultBarrier) {
            freshMap.resetAllPassable();
        }
        // A fresh BinaryStarMap is ALL_BARRIER by default; exception cells take the non-default value.
        boolean exceptionValue = !defaultBarrier;
        world.forEachException((wx, wy, wz) -> {
            if (contains(wx, wy, wz)) {
                freshMap.setBarrier(wx - originX, wy - originY, wz - originZ, exceptionValue);
            }
        });
        long t1 = System.nanoTime();
        if (defaultBarrier) {
            // A fresh map starts as ALL_BARRIER pages whose per-line barrier min/max summaries are
            // (min=1024, max=-1). Carving passable cells with setBarrier(false) does not shrink those
            // sentinel summaries, so rebuildIndexFromMap (which enumerates candidate star-closed
            // cells from the X-line min/max intervals) would see no candidates and report A=0.
            // Recompute the summaries from the page bitmaps once after the bulk carve.
            freshMap.rebuildSummariesFromPages();
        }
        long t2 = System.nanoTime();
        SealEngine freshEngine = new SealEngine(freshMap);
        freshEngine.rebuildIndexFromMap();
        long t3 = System.nanoTime();
        return new ScannedBaseline(freshEngine, t1 - t0, t2 - t1, t3 - t2);
    }

    private SealEngine scanWorldEngine() {
        return scanWorldTimed().engine();
    }

    /**
     * Recovery baseline source injected into the runtime: after a queue-full fence the runtime
     * rebuilds this region's map + engine from the CURRENT virtual world on its recovery thread
     * (off the runtime lock), then publishes it as the new baseline with epoch+1.
     */
    private StarbeamRuntime.RecoveryBaselineSource recoverySource() {
        return request -> new StarbeamRuntime.RecoveryBaseline(
                scanWorldEngine(), request.epoch() + 1L, POLICY_VERSION);
    }

    /**
     * Scans the world slice into a fresh map/engine/runtime. When a runtime already exists this is
     * an explicit resync (manual recover/reload, or runtime recreation after a failed resync); the
     * user pause depth is preserved across a runtime replacement.
     */
    private void buildBaseline() {
        ScannedBaseline scanned = scanWorldTimed();
        SealEngine freshEngine = scanned.engine();
        long t3 = System.nanoTime();
        StarbeamRuntime old = runtime;
        long nextEpoch = Math.max(1L, (old != null ? old.epoch() : epoch) + 1L);
        int pauseDepth = old == null ? detachedPauseDepth : old.workerPauseDepth();
        if (old == null || old.status() == StarbeamRuntime.Status.CLOSED) {
            StarbeamRuntime rt = new StarbeamRuntime(freshEngine, nextEpoch, POLICY_VERSION, queueCapacity,
                    0L, recoverySource());
            for (int i = 0; i < pauseDepth; i++) {
                rt.pauseWorker();
            }
            this.runtime = rt;
        } else {
            long rev = old.resync(freshEngine, nextEpoch, POLICY_VERSION, opTimeoutMs);
            if (rev < 0) {
                old.close();
                StarbeamRuntime rt = new StarbeamRuntime(freshEngine, nextEpoch, POLICY_VERSION, queueCapacity,
                        0L, recoverySource());
                for (int i = 0; i < pauseDepth; i++) {
                    rt.pauseWorker();
                }
                this.runtime = rt;
            }
        }
        this.epoch = nextEpoch;
        this.detachedPauseDepth = 0;
        long t4 = System.nanoTime();
        this.lastBuildMapNanos = scanned.mapNanos();
        this.lastBuildSummariesNanos = scanned.summariesNanos();
        this.lastBuildIndexNanos = scanned.indexNanos();
        this.lastBuildRuntimeNanos = t4 - t3;
    }

    /** Nanos for the most recent baseline build: map creation + world exception scan. */
    public long lastBuildMapNanos() { return lastBuildMapNanos; }
    /** Nanos for the most recent baseline build: summary rebuild after a barrier-default carve. */
    public long lastBuildSummariesNanos() { return lastBuildSummariesNanos; }
    /** Nanos for the most recent baseline build: SealEngine creation + rebuildIndexFromMap. */
    public long lastBuildIndexNanos() { return lastBuildIndexNanos; }
    /** Nanos for the most recent baseline build: runtime start or resync. */
    public long lastBuildRuntimeNanos() { return lastBuildRuntimeNanos; }

    /** One-line breakdown of the most recent baseline build (for reports). */
    public String lastBuildBreakdownLine() {
        return "mapCarveMs=" + ms(lastBuildMapNanos) + " summariesMs=" + ms(lastBuildSummariesNanos)
                + " engineRebuildIndexMs=" + ms(lastBuildIndexNanos) + " runtimeStartOrResyncMs="
                + ms(lastBuildRuntimeNanos);
    }

    private static String ms(long ns) {
        return String.format(Locale.ROOT, "%.2f", ns / 1_000_000.0);
    }

    /**
     * Explicit recover/reload (manual fallback): rescans this region's slice of the world and
     * resyncs the runtime even if the worker is paused or the runtime is FAILED. A queue-full fence
     * normally recovers automatically from the world via the injected recovery source; this method
     * remains for operators after a failed/timed-out automatic rebuild or a load/unload-like
     * recovery. Pending bridge positions for the region are then re-diffed (wake).
     */
    public synchronized void resyncBaseline() {
        buildBaseline();
    }

    public String id() {
        return id;
    }

    public VirtualWorld world() {
        return world;
    }

    public String worldName() {
        return worldName;
    }

    public int originX() { return originX; }
    public int originY() { return originY; }
    public int originZ() { return originZ; }
    public int sizeX() { return sizeX; }
    public int sizeY() { return sizeY; }
    public int sizeZ() { return sizeZ; }

    public String policyVersion() {
        return POLICY_VERSION;
    }

    public long epoch() {
        StarbeamRuntime rt = runtime;
        return rt != null ? rt.epoch() : epoch;
    }

    public int queueCapacity() {
        return queueCapacity;
    }

    /** The currently published engine (old baseline while RESYNCING, rebuilt engine afterwards). */
    public synchronized SealEngine engine() {
        return currentEngine();
    }

    /** True while this region has a runtime/engine/map loaded ({@link #unload()} clears it). */
    public synchronized boolean loaded() {
        return runtime != null;
    }

    /** The map of the currently published engine (kept in lock-step with {@link #engine()}). */
    public synchronized BinaryStarMap map() {
        SealEngine eng = currentEngine();
        return eng == null ? null : eng.map();
    }

    private SealEngine currentEngine() {
        StarbeamRuntime rt = runtime;
        if (rt == null) {
            return null;
        }
        StarbeamRuntime.PublishedState pub = rt.published();
        return pub != null ? pub.engine() : rt.engine();
    }

    public synchronized StarbeamRuntime runtime() {
        return runtime;
    }

    public boolean contains(int wx, int wy, int wz) {
        return wx >= originX && wx < originX + sizeX
                && wy >= originY && wy < originY + sizeY
                && wz >= originZ && wz < originZ + sizeZ;
    }

    /** Packed local coordinate for a world position, or -1 outside this region. */
    public long localOf(int wx, int wy, int wz) {
        if (!contains(wx, wy, wz)) {
            return -1L;
        }
        return BinaryStarMap.pack(wx - originX, wy - originY, wz - originZ);
    }

    /** World coordinates of a packed local position. */
    public int[] worldOf(long local) {
        return new int[]{BinaryStarMap.px(local) + originX, BinaryStarMap.py(local) + originY,
                BinaryStarMap.pz(local) + originZ};
    }

    /** RUNNING and fully caught up (mirror of RegionService.quiescent). */
    public boolean quiescent() {
        StarbeamRuntime rt = runtime;
        if (rt == null || rt.status() != StarbeamRuntime.Status.RUNNING
                || rt.acceptedRevision() != rt.appliedRevision() || rt.queueSize() != 0) {
            return false;
        }
        StarbeamRuntime.PublishedState pub = rt.published();
        return pub != null && pub.engine() == rt.engine() && pub.revision() == rt.appliedRevision();
    }

    /** No runtime yet or FAILED/CLOSED: only an explicit reload/resync recovers it. */
    public boolean terminalFailure() {
        StarbeamRuntime rt = runtime;
        return rt == null || rt.status() == StarbeamRuntime.Status.FAILED
                || rt.status() == StarbeamRuntime.Status.CLOSED;
    }

    public boolean awaitQuiescent(long timeoutMs) {
        StarbeamRuntime rt = runtime;
        if (rt == null) {
            return false;
        }
        long deadline = System.nanoTime() + Math.max(1L, timeoutMs) * 1_000_000L;
        int spins = 0;
        while (rt.acceptedRevision() != rt.appliedRevision()
                || rt.status() == StarbeamRuntime.Status.RESYNCING) {
            if (System.nanoTime() >= deadline) {
                return false;
            }
            // Short spin first (the worker applies small batches in microseconds), then a sub-ms
            // sleep so a paused/long batch does not burn a core.
            if (spins++ < 256) {
                Thread.onSpinWait();
            } else {
                try {
                    Thread.sleep(0L, 100_000);
                } catch (InterruptedException e) {
                    Thread.currentThread().interrupt();
                    return false;
                }
            }
        }
        return rt.status() == StarbeamRuntime.Status.RUNNING;
    }

    public synchronized void pauseWorker() {
        StarbeamRuntime rt = runtime;
        if (rt != null) {
            rt.pauseWorker();
        } else {
            // Pausing an unloaded region is remembered and replayed on the next load (D-08).
            detachedPauseDepth++;
        }
    }

    public synchronized void resumeWorker() {
        StarbeamRuntime rt = runtime;
        if (rt != null) {
            rt.resumeWorker();
        } else if (detachedPauseDepth > 0) {
            detachedPauseDepth--;
        }
    }

    /** True while this region's runtime is rebuilding its baseline (automatic overflow recovery or
     * an explicit resync/archive load in progress, or deferred until a user pause is resumed). */
    public boolean isResyncing() {
        StarbeamRuntime rt = runtime;
        return rt != null && rt.status() == StarbeamRuntime.Status.RESYNCING;
    }

    /** True while the worker is paused (user pause and/or an internal archive-save pause is active). */
    public synchronized boolean isWorkerPaused() {
        StarbeamRuntime rt = runtime;
        return rt != null ? rt.isWorkerPaused() : detachedPauseDepth > 0;
    }

    /** Outstanding pause depth (see {@link StarbeamRuntime#workerPauseDepth()}). */
    public synchronized int workerPauseDepth() {
        StarbeamRuntime rt = runtime;
        return rt != null ? rt.workerPauseDepth() : detachedPauseDepth;
    }

    /** Explicit warning from the last successful automatic recovery (e.g. deep-copy fallback), or null. */
    public String recoveryWarning() {
        StarbeamRuntime rt = runtime;
        return rt == null ? null : rt.recoveryWarning();
    }

    /** Number of successful automatic baseline rebuilds after overflow fences. */
    public long autoResyncs() {
        StarbeamRuntime rt = runtime;
        return rt == null ? 0L : rt.totalAutoResyncs();
    }

    /** Number of automatic rebuilds that ended in FAILED (exception or timeout). */
    public long recoveryFailures() {
        StarbeamRuntime rt = runtime;
        return rt == null ? 0L : rt.totalRecoveryFailures();
    }

    /**
     * One-line recovery state identifying this region: whether it is rebuilding, how many automatic
     * recoveries/overloads/failures happened, the fallback warning (if any) and lastFailure.
     */
    public String recoveryLine() {
        StarbeamRuntime rt = runtime;
        if (rt == null) {
            return "region=" + id + " runtime=null";
        }
        return "region=" + id + " status=" + rt.status() + " rebuilding=" + isResyncing()
                + " autoResyncs=" + rt.totalAutoResyncs() + " overloads=" + rt.totalOverloads()
                + " recoveryFailures=" + rt.totalRecoveryFailures()
                + " warning=" + (rt.recoveryWarning() == null ? "-" : rt.recoveryWarning())
                + " lastFailure=" + (rt.lastFailure() == null ? "-" : rt.lastFailure());
    }

    // ------------------------------------------------------------------
    // direct edits (command / API path)
    // ------------------------------------------------------------------

    /**
     * Applies world edits as one direct batch: mutates the virtual world, then submits the
     * classification diff (world vs current map) as one runtime batch and waits for it to be
     * applied. The region must be quiescent before the diff is taken; if a paused worker prevents
     * that, an {@link IllegalStateException} is thrown (use event-style {@code place}/{@code break}
     * while a region is held busy).
     */
    public synchronized DirectResult applyDirect(List<BlockEdit> edits) {
        DirectResult r = new DirectResult();
        if (edits == null || edits.isEmpty()) {
            r.accepted = true;
            r.status = "NO_EDITS";
            return r;
        }
        r.edits = edits.size();
        if (!awaitQuiescent(opTimeoutMs)) {
            throw new IllegalStateException("region " + id + " is not quiescent (worker paused or backlogged); "
                    + "use place/break event edits while busy");
        }
        StarbeamRuntime rt = runtime;
        StarbeamRuntime.PublishedState pub = rt == null ? null : rt.published();
        BinaryStarMap m = pub == null ? null : pub.engine().map();
        if (m == null) {
            throw new IllegalStateException("region " + id + " has no published baseline");
        }
        // Last edit per position wins; mutate world first, then diff the final classification.
        Map<Long, Boolean> desired = new LinkedHashMap<>();
        for (BlockEdit e : edits) {
            if (!contains(e.x(), e.y(), e.z())) {
                r.skipped++;
                continue;
            }
            long local = BinaryStarMap.pack(e.x() - originX, e.y() - originY, e.z() - originZ);
            desired.put(local, e.barrier());
        }
        for (Map.Entry<Long, Boolean> en : desired.entrySet()) {
            int[] w = worldOf(en.getKey());
            boolean want = en.getValue();
            // setBarrier returns the PREVIOUS classification; count only real changes.
            if (world.setBarrier(w[0], w[1], w[2], want) != want) {
                r.changedWorldBlocks++;
            }
        }
        List<EngineChange> cs = new ArrayList<>();
        for (Map.Entry<Long, Boolean> en : desired.entrySet()) {
            long local = en.getKey();
            boolean want = en.getValue();
            if (m.isBarrier(local) == want) {
                continue;
            }
            int lx = BinaryStarMap.px(local);
            int ly = BinaryStarMap.py(local);
            int lz = BinaryStarMap.pz(local);
            cs.add(want ? EngineChange.barrier(lx, ly, lz) : EngineChange.passable(lx, ly, lz));
        }
        r.toggles = cs.size();
        if (cs.isEmpty()) {
            r.accepted = true;
            r.status = "NO_CHANGES";
            return r;
        }
        long t0 = System.nanoTime();
        StarbeamRuntime.SubmitResult sr = rt.submitChangesAndWait(cs, opTimeoutMs);
        r.nanos = System.nanoTime() - t0;
        r.status = sr.status.name();
        r.cause = sr.cause;
        r.revision = sr.revision;
        r.accepted = sr.status == StarbeamRuntime.SubmitStatus.ACCEPTED;
        if (r.accepted && sr.future != null && sr.future.isDone()) {
            try {
                r.batch = sr.future.getNow(null);
            } catch (RuntimeException ignored) {
                r.batch = null;
            }
        }
        return r;
    }

    // ------------------------------------------------------------------
    // event-bridge sync (mirror of RegionService.syncWorldLocations)
    // ------------------------------------------------------------------

    /**
     * Compares the virtual world cells at these world positions with this region's StarMap and
     * submits all classification differences as one engine batch. Only safe while quiescent; see
     * the class javadoc and the 1.1 bridge contract.
     */
    public synchronized SyncOutcome syncWorldLocations(List<int[]> locations) {
        SyncOutcome out = new SyncOutcome();
        if (locations == null || locations.isEmpty()) {
            return out;
        }
        if (!quiescent()) {
            out.deferred.addAll(locations);
            syncDeferredLocs += locations.size();
            return out;
        }
        StarbeamRuntime rt = runtime;
        StarbeamRuntime.PublishedState pub = rt == null ? null : rt.published();
        BinaryStarMap m = pub == null ? null : pub.engine().map();
        if (m == null) {
            out.deferred.addAll(locations);
            syncDeferredLocs += locations.size();
            return out;
        }
        LinkedHashSet<Long> seen = new LinkedHashSet<>();
        List<EngineChange> cs = new ArrayList<>();
        List<int[]> toggledLocs = new ArrayList<>();
        syncEvents++;
        syncLocations += locations.size();
        for (int[] loc : locations) {
            long local = localOf(loc[0], loc[1], loc[2]);
            if (local < 0 || !seen.add(local)) {
                out.skipped++;
                continue;
            }
            boolean desiredBarrier = world.isBarrier(loc[0], loc[1], loc[2]);
            if (m.isBarrier(local) == desiredBarrier) {
                syncSameClassIgnored++;
                out.noChanges++;
            } else {
                syncToggles++;
                cs.add(desiredBarrier
                        ? EngineChange.barrier(loc[0] - originX, loc[1] - originY, loc[2] - originZ)
                        : EngineChange.passable(loc[0] - originX, loc[1] - originY, loc[2] - originZ));
                toggledLocs.add(loc);
            }
        }
        if (cs.isEmpty()) {
            return out;
        }
        StarbeamRuntime.SubmitResult sr = rt.submitChanges(cs);
        if (sr.status == StarbeamRuntime.SubmitStatus.ACCEPTED) {
            syncBatches++;
            out.accepted = 1;
            out.toggles = cs.size();
        } else {
            syncRejectedBatches++;
            // Only positions with an actual difference need retry; same-class positions match.
            out.rejected.addAll(toggledLocs);
        }
        return out;
    }

    // ------------------------------------------------------------------
    // queries / diagnostics
    // ------------------------------------------------------------------

    /** Freshness-gated point query: same contract as the plugin API (Current/Pending/Unavailable). */
    public SealQueryResult query(int wx, int wy, int wz) {
        long local = localOf(wx, wy, wz);
        StarbeamRuntime rt = runtime;
        if (local < 0) {
            return new SealQueryResult.Unavailable("OUT_OF_REGION", -1, -1, epoch());
        }
        if (rt == null) {
            return new SealQueryResult.Unavailable("NO_RUNTIME", -1, -1, epoch());
        }
        return rt.tryCurrent(local);
    }

    /** Direct (lock-protected) engine read; callers should ensure quiescent for a consistent view. */
    public int groupOf(int wx, int wy, int wz) {
        long local = localOf(wx, wy, wz);
        if (local < 0) {
            return -1;
        }
        SealEngine eng = currentEngine();
        if (eng == null) {
            return -1;
        }
        synchronized (eng) {
            return eng.groupOf(local);
        }
    }

    public boolean isOpen(int group) {
        SealEngine eng = currentEngine();
        if (eng == null) {
            return false;
        }
        synchronized (eng) {
            return eng.isOpen(group);
        }
    }

    /** One line per active group: id, size, verdict, first cell (world coordinates). */
    public List<String> groupLines(int limit) {
        List<String> lines = new ArrayList<>();
        SealEngine eng = currentEngine();
        if (eng == null) {
            return lines;
        }
        synchronized (eng) {
            List<Integer> ids = eng.groupIds();
            int n = 0;
            for (int g : ids) {
                if (limit > 0 && n >= limit) {
                    lines.add("... (" + (ids.size() - n) + " more groups)");
                    break;
                }
                long first = eng.firstCellOf(g);
                int[] w = worldOf(first);
                boolean open = eng.isOpen(g);
                lines.add("region=" + id + " group=" + g + " size=" + eng.sizeOf(g)
                        + " verdict=" + (open ? "OPEN" : "SEALED")
                        + " first=(" + w[0] + "," + w[1] + "," + w[2] + ")"
                        + " a=" + eng.isA(first));
                n++;
            }
        }
        return lines;
    }

    /** Number of event-bridge batches accepted so far (monotonic counter; for benchmarks). */
    public long syncBatchesSnapshot() {
        return syncBatches;
    }

    public String syncCountersLine() {
        return "events=" + syncEvents + " locations=" + syncLocations + " sameClassIgnored=" + syncSameClassIgnored
                + " toggles=" + syncToggles + " batches=" + syncBatches + " deferredLocs=" + syncDeferredLocs
                + " rejectedBatches=" + syncRejectedBatches;
    }

    public String statusLine() {
        StarbeamRuntime rt = runtime;
        SealEngine eng = currentEngine();
        String runtimeLine = rt == null ? "runtime=null" : rt.statsLine();
        return "region=" + id + " origin=(" + originX + "," + originY + "," + originZ + ") domain="
                + sizeX + "x" + sizeY + "x" + sizeZ + " epoch=" + epoch()
                + " quiescent=" + quiescent() + " terminal=" + terminalFailure()
                + " resyncing=" + isResyncing() + " workerPaused=" + isWorkerPaused()
                + (rt != null && rt.recoveryWarning() != null ? " recoveryWarning=" + rt.recoveryWarning() : "")
                + " | " + runtimeLine
                + " | engine: " + (eng == null ? "null" : eng.statsLine())
                + " | sync: " + syncCountersLine();
    }

    /** Engine self-verification plus the independent oracle partition comparison. */
    public synchronized VerifyResult verify() {
        long t0 = System.nanoTime();
        SealEngine eng = currentEngine();
        if (eng == null) {
            return new VerifyResult(false, false, 0L, "no published engine");
        }
        SealEngine.Verification v;
        boolean oracleEqual;
        synchronized (eng) {
            v = eng.verify();
            oracleEqual = Arrays.equals(eng.currentPartition(), eng.oraclePartition());
        }
        long ms = (System.nanoTime() - t0) / 1_000_000L;
        String problems = v.problems.isEmpty() ? "" : String.join("; ", v.problems);
        return new VerifyResult(v.ok && oracleEqual, oracleEqual, ms, problems);
    }

    // ------------------------------------------------------------------
    // archives: group archive (.tsv, v2) + .sbm snapshot
    // ------------------------------------------------------------------

    private static byte[] sha256(String text) {
        try {
            MessageDigest md = MessageDigest.getInstance("SHA-256");
            return md.digest(text.getBytes(StandardCharsets.UTF_8));
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException(e);
        }
    }

    private static byte[] shortHash(String text, int bytes) {
        return Arrays.copyOf(sha256(text), bytes);
    }

    private PolicyFingerprint fingerprint() {
        return new PolicyFingerprint(sha256(POLICY_VERSION), sha256(MAPPING_LABEL));
    }

    private ArchiveMetadata sbmMetadata(long revision, long generation) {
        return ArchiveMetadata.builder()
                .sector(0, 0, 0)
                .revision(revision)
                .generation(generation)
                .policyHash(sha256(POLICY_VERSION))
                .mappingHash(sha256(MAPPING_LABEL))
                .worldOrigin(originX, originY, originZ)
                .worldKey(shortHash("world:" + worldName, 16))
                .writerSessionId(ProcessHandle.current().pid())
                .worldDurableToken(shortHash("world-token:" + worldName, 16))
                .worldDurableSequence(generation)
                .writerBuildHash(sha256("starbeam-standalone-1.1"))
                .build();
    }

    /** Writes the v2 group archive (groups + topology + B metadata) and returns a summary line. */
    public synchronized String saveGroupArchive(Path target) throws IOException {
        // Like the Paper RegionService, freeze the worker while the engine is exported so the
        // archive is a consistent snapshot (the next accepted batch waits until resume). Pause is
        // reference counted: this internal pause must not clear a user pause (D-08).
        StarbeamRuntime rt = runtime;
        if (rt == null) {
            throw new IllegalStateException("region " + id + " is unloaded (no runtime/map to save)");
        }
        rt.pauseWorker();
        try {
            // Use the published snapshot (engine, revision, epoch are mutually consistent), not
            // separately-read fields: an automatic recovery may install a new baseline while the
            // internal pause is held (it is a control-plane operation, like explicit resync).
            StarbeamRuntime.PublishedState pub = rt.published();
            SealEngine eng = pub != null ? pub.engine() : currentEngine();
            long rev = pub != null ? pub.revision() : rt.appliedRevision();
            long gen = pub != null ? pub.epoch() : rt.epoch();
            GroupArchive.Archive ar = GroupArchive.export(eng, local -> {
                int[] w = worldOf(local);
                return world.blockName(w[0], w[1], w[2]);
            });
            ar.world = worldName;
            ar.originX = originX;
            ar.originY = originY;
            ar.originZ = originZ;
            ar.sizeX = sizeX;
            ar.sizeY = sizeY;
            ar.sizeZ = sizeZ;
            ar.revision = rev;
            ar.epoch = gen;
            ar.policyVersion = POLICY_VERSION;
            ar.island = "-";
            if (target.getParent() != null) {
                Files.createDirectories(target.getParent());
            }
            Files.writeString(target, GroupArchive.format(ar), StandardCharsets.UTF_8);
            return "group archive saved: groups=" + ar.groups.size() + " revision=" + ar.revision
                    + " bytes=" + Files.size(target) + " file=" + target;
        } finally {
            rt.resumeWorker();
        }
    }

    /**
     * Loads a v2 group archive into the engine, resyncs the runtime and re-derives the virtual
     * world classification from the restored map (the standalone world is map-derived, so a load
     * is a coherent restore of both). Archive world/domain/policy must match this region.
     */
    public synchronized String loadGroupArchive(Path source) throws IOException {
        GroupArchive.Archive ar = GroupArchive.parse(Files.readString(source, StandardCharsets.UTF_8));
        if (!worldName.equals(ar.world)) {
            throw new IllegalArgumentException("archive world '" + ar.world + "' != '" + worldName + "'");
        }
        if (ar.sizeX > 0 && (ar.sizeX != sizeX || ar.sizeY != sizeY || ar.sizeZ != sizeZ)) {
            throw new IllegalArgumentException("archive domain " + ar.sizeX + "x" + ar.sizeY + "x" + ar.sizeZ
                    + " != region domain " + sizeX + "x" + sizeY + "x" + sizeZ);
        }
        if (ar.originX != originX || ar.originY != originY || ar.originZ != originZ) {
            throw new IllegalArgumentException("archive origin does not match region origin");
        }
        if (ar.policyVersion != null && !"-".equals(ar.policyVersion) && !POLICY_VERSION.equals(ar.policyVersion)) {
            throw new IllegalArgumentException("archive policy '" + ar.policyVersion + "' != " + POLICY_VERSION);
        }
        StarbeamRuntime rt = runtime;
        if (rt == null) {
            throw new IllegalStateException("region " + id + " is unloaded (no runtime/map to load into)");
        }
        // A paused region with a backlog cannot become quiescent; an explicit load fences the
        // queue anyway, so don't burn opTimeoutMs waiting on the user pause.
        if (!rt.isWorkerPaused()) {
            awaitQuiescent(opTimeoutMs);
        }
        rt.pauseWorker();
        long rev;
        SealEngine eng;
        try {
            eng = currentEngine();
            GroupArchive.loadInto(eng, ar);
        } finally {
            rt.resumeWorker();
        }
        // Explicit resync is processed even while the worker is (still) user-paused.
        rev = rt.resync(eng, rt.epoch(), POLICY_VERSION, opTimeoutMs);
        if (rev < 0) {
            throw new IOException("runtime resync failed after group archive load: " + rt.statsLine());
        }
        syncWorldFromMap();
        return "group archive loaded: groups=" + ar.groups.size() + " archiveRevision=" + ar.revision
                + " runtimeRevision=" + rev + " engine " + eng.statsLine();
    }

    /** Writes a v2 .sbm snapshot of this region's map. */
    public synchronized String saveSbm(Path target) throws IOException {
        StarbeamRuntime rt = runtime;
        if (rt == null) {
            throw new IllegalStateException("region " + id + " is unloaded (no runtime/map to save)");
        }
        // Reference-counted internal pause; a user pause stays active after this returns (D-08).
        rt.pauseWorker();
        try {
            if (target.getParent() != null) {
                Files.createDirectories(target.getParent());
            }
            StarbeamRuntime.PublishedState pub = rt.published();
            SealEngine eng = pub != null ? pub.engine() : currentEngine();
            long rev = pub != null ? pub.revision() : rt.appliedRevision();
            long gen = pub != null ? pub.epoch() : rt.epoch();
            ArchiveMetadata meta = sbmMetadata(rev, gen);
            ArchiveWriteResult res = SbmV2Writer.write(target, eng.map(), meta, SaveOptions.rawOnly());
            ArchiveMetadata written = res.metadata();
            return "sbm v2 saved: bytes=" + res.bytesWritten() + " revision=" + written.revision()
                    + " generation=" + written.generation() + " mixedPages=" + written.mixedPageCount()
                    + " file=" + res.target();
        } finally {
            rt.resumeWorker();
        }
    }

    /**
     * Replaces this region's baseline from a v2 .sbm snapshot: reads/validates the file against
     * this policy, swaps map/engine/runtime (initial revision = archive revision) and re-derives
     * the virtual world classification from the loaded map.
     */
    public synchronized String loadSbm(Path source) throws IOException {
        LoadedSector sector = SbmV2Reader.read(source, fingerprint(), LoadOptions.defaults());
        ArchiveMetadata m = sector.metadata();
        if (!Arrays.equals(m.worldKey(), shortHash("world:" + worldName, 16))
                || m.worldOriginX() != originX || m.worldOriginY() != originY || m.worldOriginZ() != originZ
                || m.sizeX() != sizeX || m.sizeY() != sizeY || m.sizeZ() != sizeZ) {
            throw new IllegalArgumentException("sbm world/origin/domain mismatch for region " + id);
        }
        StarbeamRuntime old = runtime;
        int pauseDepth = old == null ? 0 : old.workerPauseDepth();
        if (old != null) {
            old.close();
        }
        BinaryStarMap freshMap = sector.map();
        SealEngine fresh = new SealEngine(freshMap);
        fresh.rebuildIndexFromMap();
        this.epoch = m.generation();
        // A fresh runtime starts unpaused by default: replay the user's pause depth so loading a
        // .sbm snapshot never resumes a user-paused worker (D-08).
        StarbeamRuntime rt = new StarbeamRuntime(fresh, m.generation(), POLICY_VERSION, queueCapacity,
                m.revision(), recoverySource());
        for (int i = 0; i < pauseDepth; i++) {
            rt.pauseWorker();
        }
        this.runtime = rt;
        this.detachedPauseDepth = 0;
        syncWorldFromMap();
        return "sbm v2 loaded: revision=" + m.revision() + " generation=" + m.generation()
                + " A=" + fresh.aCount() + " groups=" + fresh.activeGroups() + " " + rt.statsLine();
    }

    // ------------------------------------------------------------------
    // fast snapshots: self-contained cold load + separated save / unload
    // ------------------------------------------------------------------

    /**
     * Writes a self-contained fast snapshot (raw map pages + complete A/group/block layout) without
     * touching the in-memory engine/map or the virtual world. The worker is frozen for the duration
     * (reference-counted internal pause: a user pause is preserved and its depth restored), so the
     * exported engine/revision/epoch triple is one consistent published state. Queued edits stay
     * queued and are applied after resume; pending bridge edits survive untouched.
     *
     * <p>On failure the internal pause is always released, the current engine remains published and
     * the region stays fully usable. The engine writes atomically (temp + rename), so a failed write
     * never leaves a half snapshot at {@code target}.</p>
     */
    public synchronized FastSaveResult saveFastSnapshot(Path target) throws IOException {
        if (target == null) {
            throw new IllegalArgumentException("target required");
        }
        StarbeamRuntime rt = runtime;
        if (rt == null) {
            throw new IllegalStateException("region " + id + " is unloaded (no runtime/map to snapshot)");
        }
        long t0 = System.nanoTime();
        rt.pauseWorker();
        try {
            // Pausing stops the worker from STARTING new applies. One batch may already have passed
            // the pause gate: wait for its mutation + publish so the (engine, revision, epoch) triple
            // read below is consistent and never lags the map.
            StarbeamRuntime.PublishedState pub = stablePublishedState(rt);
            SealEngine eng = pub != null ? pub.engine() : currentEngine();
            if (eng == null) {
                throw new IllegalStateException("region " + id + " has no published engine to snapshot");
            }
            long rev = pub != null ? pub.revision() : rt.appliedRevision();
            long ep = pub != null ? pub.epoch() : rt.epoch();
            FastSnapshot.Meta meta = new FastSnapshot.Meta();
            meta.world = worldName;
            meta.originX = originX;
            meta.originY = originY;
            meta.originZ = originZ;
            meta.sizeX = sizeX;
            meta.sizeY = sizeY;
            meta.sizeZ = sizeZ;
            meta.revision = rev;
            meta.epoch = ep;
            meta.policy = POLICY_VERSION;
            meta.island = "-";
            // Exports the published map exactly as it is; never mutates the engine or the world.
            eng.exportFastSnapshot(target, meta);
            Path abs = target.toAbsolutePath();
            long bytes = Files.size(abs);
            long nanos = System.nanoTime() - t0;
            return new FastSaveResult(id, abs, bytes, nanos, meta);
        } finally {
            rt.resumeWorker();
        }
    }

    /** The gzip archive path paired with a raw hot snapshot path: {@code <rawTarget>.gz}. */
    public static Path archivePathFor(Path rawTarget) {
        return dualPaths(rawTarget).archive;
    }

    private record DualPaths(Path raw, Path archive) {
    }

    /**
     * Resolves the raw hot path and its gzip archive sibling. The argument is normally the raw
     * {@code .sbsnap} path; passing the {@code .sbsnap.gz} archive path is also accepted and maps
     * back to its raw sibling.
     */
    private static DualPaths dualPaths(Path target) {
        if (target == null) {
            throw new IllegalArgumentException("target required");
        }
        Path abs = target.toAbsolutePath().normalize();
        String name = abs.getFileName().toString();
        String suffix = FastSnapshot.COMPRESSED_SUFFIX;
        if (name.endsWith(suffix)) {
            String rawName = name.substring(0, name.length() - suffix.length());
            if (rawName.isEmpty()) {
                throw new IllegalArgumentException("invalid dual snapshot target: " + target);
            }
            return new DualPaths(abs.resolveSibling(rawName), abs);
        }
        return new DualPaths(abs, abs.resolveSibling(name + suffix));
    }

    /**
     * Dual-archive save: in ONE worker-freeze window writes both the hot raw {@code .sbsnap} and
     * its gzip archive {@code .sbsnap.gz} ({@code rawTarget} is the hot path; the archive is
     * {@code <rawTarget>.gz}, e.g. {@code region.sbsnap} + {@code region.sbsnap.gz}).
     *
     * <p>The raw snapshot is exported from the same consistent PublishedState as
     * {@link #saveFastSnapshot(Path)}; the archive is produced from that raw file with
     * {@link FastSnapshot#gzipFile(Path, Path)}, so both forms hold byte-identical snapshot
     * content. Both are staged under {@code .dual.tmp} siblings and published together by
     * {@link #commitDual}: on any failure the temporary files are removed, pre-existing targets are
     * restored, the internal pause is released and the live engine/revision/epoch/world are
     * untouched. The region stays loaded and quiescent; queued/pending edits and a user pause are
     * preserved exactly as for the hot-only save.</p>
     */
    public synchronized FastDualSaveResult saveFastSnapshotDual(Path target) throws IOException {
        DualPaths paths = dualPaths(target);
        Path raw = paths.raw;
        Path archive = paths.archive;
        StarbeamRuntime rt = runtime;
        if (rt == null) {
            throw new IllegalStateException("region " + id + " is unloaded (no runtime/map to snapshot)");
        }
        Path tmpRaw = raw.resolveSibling(raw.getFileName().toString() + DUAL_TMP_SUFFIX);
        Path tmpArchive = archive.resolveSibling(archive.getFileName().toString() + DUAL_TMP_SUFFIX);
        long t0 = System.nanoTime();
        rt.pauseWorker();
        try {
            if (Files.isDirectory(raw) || Files.isDirectory(archive)) {
                throw new IOException("dual snapshot target is a directory: " + (Files.isDirectory(raw) ? raw : archive));
            }
            if (raw.getParent() != null) {
                Files.createDirectories(raw.getParent());
            }
            if (archive.getParent() != null) {
                Files.createDirectories(archive.getParent());
            }
            // Same consistent published state as the hot-only save (pause + wait for in-flight apply).
            StarbeamRuntime.PublishedState pub = stablePublishedState(rt);
            SealEngine eng = pub != null ? pub.engine() : currentEngine();
            if (eng == null) {
                throw new IllegalStateException("region " + id + " has no published engine to snapshot");
            }
            long rev = pub != null ? pub.revision() : rt.appliedRevision();
            long ep = pub != null ? pub.epoch() : rt.epoch();
            FastSnapshot.Meta meta = new FastSnapshot.Meta();
            meta.world = worldName;
            meta.originX = originX;
            meta.originY = originY;
            meta.originZ = originZ;
            meta.sizeX = sizeX;
            meta.sizeY = sizeY;
            meta.sizeZ = sizeZ;
            meta.revision = rev;
            meta.epoch = ep;
            meta.policy = POLICY_VERSION;
            meta.island = "-";
            // Stage both files first; only a fully built pair is committed to the final paths.
            Files.deleteIfExists(tmpRaw);
            Files.deleteIfExists(tmpArchive);
            long r0 = System.nanoTime();
            eng.exportFastSnapshot(tmpRaw, meta);
            long r1 = System.nanoTime();
            FastSnapshot.gzipFile(tmpRaw, tmpArchive);
            long r2 = System.nanoTime();
            commitDual(tmpRaw, raw, tmpArchive, archive);
            long r3 = System.nanoTime();
            long rawBytes = Files.size(raw);
            long archiveBytes = Files.size(archive);
            return new FastDualSaveResult(id, raw, archive, rawBytes, archiveBytes, r3 - t0, r1 - r0,
                    r2 - r1, r3 - r2, meta);
        } finally {
            try {
                Files.deleteIfExists(tmpRaw);
            } catch (IOException | RuntimeException ignored) {
            }
            try {
                Files.deleteIfExists(tmpArchive);
            } catch (IOException | RuntimeException ignored) {
            }
            rt.resumeWorker();
        }
    }

    /**
     * Publishes a fully staged raw+archive pair. Existing targets are moved to {@code .dual.bak}
     * siblings first; on any failure the new files are removed and the backups restored, so a
     * failed commit never leaves a mixed old/new pair. Backups are removed only after both moves
     * succeeded.
     */
    private static void commitDual(Path tmpRaw, Path rawTarget, Path tmpArchive, Path archiveTarget)
            throws IOException {
        Path bakRaw = rawTarget.resolveSibling(rawTarget.getFileName().toString() + DUAL_BAK_SUFFIX);
        Path bakArchive = archiveTarget.resolveSibling(archiveTarget.getFileName().toString() + DUAL_BAK_SUFFIX);
        boolean rawBacked = false;
        boolean archiveBacked = false;
        boolean rawInstalled = false;
        boolean archiveInstalled = false;
        try {
            Files.deleteIfExists(bakRaw);
            Files.deleteIfExists(bakArchive);
            if (Files.exists(rawTarget)) {
                Files.move(rawTarget, bakRaw, StandardCopyOption.REPLACE_EXISTING);
                rawBacked = true;
            }
            if (Files.exists(archiveTarget)) {
                Files.move(archiveTarget, bakArchive, StandardCopyOption.REPLACE_EXISTING);
                archiveBacked = true;
            }
            moveReplace(tmpRaw, rawTarget);
            rawInstalled = true;
            moveReplace(tmpArchive, archiveTarget);
            archiveInstalled = true;
        } catch (IOException | RuntimeException ex) {
            if (rawInstalled) {
                tryDelete(rawTarget);
            }
            if (archiveInstalled) {
                tryDelete(archiveTarget);
            }
            if (rawBacked) {
                tryMove(bakRaw, rawTarget);
            }
            if (archiveBacked) {
                tryMove(bakArchive, archiveTarget);
            }
            throw ex;
        }
        tryDelete(bakRaw);
        tryDelete(bakArchive);
    }

    private static void moveReplace(Path source, Path target) throws IOException {
        try {
            Files.move(source, target, StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE);
        } catch (java.nio.file.AtomicMoveNotSupportedException ex) {
            Files.move(source, target, StandardCopyOption.REPLACE_EXISTING);
        }
    }

    private static void tryDelete(Path path) {
        try {
            Files.deleteIfExists(path);
        } catch (IOException | RuntimeException ignored) {
        }
    }

    private static void tryMove(Path source, Path target) {
        try {
            Files.move(source, target, StandardCopyOption.REPLACE_EXISTING);
        } catch (IOException | RuntimeException ignored) {
        }
    }

    /**
     * Public visibility for callers that want a pause+read of a consistent published state; used
     * only by {@link #saveFastSnapshot(Path)}. Holding the engine monitor waits out an in-flight
     * apply; the short grace lets its publish land before comparing the immutable published record.
     */
    private static StarbeamRuntime.PublishedState stablePublishedState(StarbeamRuntime rt) throws IOException {
        StarbeamRuntime.PublishedState pub = rt.published();
        for (int attempt = 0; attempt < 32; attempt++) {
            SealEngine eng = pub != null ? pub.engine() : rt.engine();
            if (eng != null) {
                synchronized (eng) {
                    // Wait for an apply that was already in flight when we paused the worker.
                }
            }
            try {
                Thread.sleep(1L);
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                throw new IOException("interrupted while freezing the worker for a fast snapshot");
            }
            StarbeamRuntime.PublishedState again = rt.published();
            if (again != null && again == pub && again.revision() == rt.appliedRevision()) {
                return again;
            }
            pub = again;
        }
        StarbeamRuntime.PublishedState last = rt.published();
        if (last == null) {
            throw new IOException("runtime published state unavailable while freezing it for a snapshot");
        }
        return last;
    }

    /**
     * Cold-loads a fast snapshot: validates its metadata against this region, reads/verifies the
     * self-contained engine without rebuilding the A index, syncs the virtual world from the loaded
     * map (page-batched, not per-cell), then installs a fresh runtime with an epoch that never
     * regresses and with this region's pause depth replayed.
     *
     * <p>Failure atomicity: metadata validation, the full read/CRC/structural validation and the
     * world bitmap build all happen before the current runtime is replaced. If any of them fails,
     * the previously published engine/revision/epoch, the world and all files stay untouched.</p>
     *
     * <p>The restored revision is the snapshot's saved revision. The runtime epoch becomes
     * {@code max(snapshotEpoch, previousEpoch + 1)} so a reload can never move the region's epoch
     * backwards (even after an automatic recovery incremented it). The old runtime's queued work is
     * fenced by the replacement, like an archive load.</p>
     */
    public synchronized FastLoadResult loadFastSnapshot(Path source) throws IOException {
        if (source == null) {
            throw new IllegalArgumentException("source required");
        }
        long t0 = System.nanoTime();
        // Header-only validation first: reject a wrong world/domain/policy before reading the body.
        FastSnapshot.Meta header = SealEngine.readFastSnapshotMeta(source);
        validateFastSnapshotMeta(header, source);
        long t1 = System.nanoTime();
        // Full read: CRC32C + structure validated; the returned engine is detached and usable-ready.
        FastSnapshot.Loaded loaded = SealEngine.readFastSnapshot(source);
        SealEngine fresh = loaded.engine();
        FastSnapshot.Meta meta = loaded.meta();
        validateFastSnapshotMeta(meta, source);
        long t2 = System.nanoTime();

        StarbeamRuntime old = runtime;
        long priorEpoch = old != null ? old.epoch() : epoch;
        long newEpoch = Math.max(meta.epoch, priorEpoch + 1L);
        int pauseDepth = old != null ? old.workerPauseDepth() : detachedPauseDepth;
        StarbeamRuntime freshRt = null;
        try {
            freshRt = new StarbeamRuntime(fresh, newEpoch, POLICY_VERSION, queueCapacity,
                    Math.max(0L, meta.revision), recoverySource());
            for (int i = 0; i < pauseDepth; i++) {
                freshRt.pauseWorker();
            }
        } catch (RuntimeException e) {
            if (freshRt != null) {
                try {
                    freshRt.close();
                } catch (RuntimeException ignored) {
                }
            }
            throw new IOException("could not start runtime for fast snapshot: " + e, e);
        }
        long t3 = System.nanoTime();
        // Sync BEFORE installing: replaceRegionFromMap leaves the old world intact if its bitmap
        // build fails, so a failed load cannot leave a half-restored world behind.
        try {
            world.replaceRegionFromMap(fresh.map(), originX, originY, originZ);
        } catch (RuntimeException | OutOfMemoryError e) {
            try {
                freshRt.close();
            } catch (RuntimeException ignored) {
            }
            throw new IOException("could not sync virtual world from fast snapshot: " + e, e);
        }
        long t4 = System.nanoTime();
        this.runtime = freshRt;
        this.epoch = newEpoch;
        this.detachedPauseDepth = 0;
        try {
            if (old != null && old != freshRt) {
                old.close();
            }
        } catch (RuntimeException ignored) {
            // The new runtime is already installed and usable; failing to close the old one must
            // not turn a successful load into an error.
        }
        long t5 = System.nanoTime();
        return new FastLoadResult(id, source.toAbsolutePath(), t5 - t0, t1 - t0, t2 - t1, t3 - t2,
                t4 - t3, t5 - t4, Math.max(0L, meta.revision), newEpoch, meta.epoch, fresh.aCount(),
                fresh.activeGroups(), meta.blockCount);
    }

    /** Validates a fast snapshot header against this region's world/origin/domain/policy. */
    private void validateFastSnapshotMeta(FastSnapshot.Meta meta, Path source) throws IOException {
        if (meta == null) {
            throw new IOException("fast snapshot has no metadata: " + source);
        }
        if (!worldName.equals(meta.world)) {
            throw new IllegalArgumentException("fast snapshot world '" + meta.world + "' != '" + worldName + "'");
        }
        if (meta.sizeX != sizeX || meta.sizeY != sizeY || meta.sizeZ != sizeZ) {
            throw new IllegalArgumentException("fast snapshot domain " + meta.sizeX + "x" + meta.sizeY + "x"
                    + meta.sizeZ + " != region domain " + sizeX + "x" + sizeY + "x" + sizeZ);
        }
        if (meta.originX != originX || meta.originY != originY || meta.originZ != originZ) {
            throw new IllegalArgumentException("fast snapshot origin (" + meta.originX + "," + meta.originY + ","
                    + meta.originZ + ") != region origin (" + originX + "," + originY + "," + originZ + ")");
        }
        if (!POLICY_VERSION.equals(meta.policy)) {
            throw new IllegalArgumentException("fast snapshot policy '" + meta.policy + "' != " + POLICY_VERSION);
        }
        if (meta.revision < 0 || meta.epoch < 0 || meta.aCount < 0 || meta.groupCount < 0 || meta.blockCount < 0) {
            throw new IllegalArgumentException("fast snapshot has negative revision/epoch/counts");
        }
    }

    /**
     * Pure unload: closes this region's runtime and releases all references to the runtime, engine
     * and map. Does not save, does not touch files, and keeps the shared {@link VirtualWorld} (and
     * this region's identity/epoch) intact so a later {@link #loadFastSnapshot(Path)} can restore it.
     * The runtime's pause depth is preserved and replayed on the next load. Idempotent.
     */
    public synchronized UnloadResult unload() {
        long t0 = System.nanoTime();
        StarbeamRuntime old = runtime;
        int depth = old != null ? old.workerPauseDepth() : detachedPauseDepth;
        if (old != null) {
            this.epoch = old.epoch();
        }
        this.runtime = null;
        this.detachedPauseDepth = depth;
        if (old != null) {
            old.close();
        }
        long t1 = System.nanoTime();
        return new UnloadResult(id, t1 - t0, old != null, depth);
    }

    /**
     * Convenience for callers that want one call, kept separate from the two primitive operations:
     * saves a fast snapshot (non-destructive, still loaded) and only then performs the pure
     * {@link #unload()}. The returned result describes the save; the unload is pure release.
     */
    public synchronized FastSaveResult saveFastSnapshotAndUnload(Path target) throws IOException {
        FastSaveResult saved = saveFastSnapshot(target);
        unload();
        return saved;
    }

    /** Convenience dual variant: dual save (hot + gzip) first, then the separate pure {@link #unload()}. */
    public synchronized FastDualSaveResult saveFastSnapshotDualAndUnload(Path target) throws IOException {
        FastDualSaveResult saved = saveFastSnapshotDual(target);
        unload();
        return saved;
    }

    /** Makes the virtual world's classification in this region equal to the current map. */
    public synchronized void syncWorldFromMap() {
        SealEngine eng = currentEngine();
        if (eng == null) {
            return;
        }
        // Page-batched bulk replace: O(pages + exception bits) instead of O(sizeX*sizeY*sizeZ)
        // isBarrier calls, which matters for the 1024^3 domain (1.07B cells).
        world.replaceRegionFromMap(eng.map(), originX, originY, originZ);
    }

    /** Set of local positions currently classified as barrier in the map (diagnostics/tests). */
    public synchronized Set<Long> mapBarrierCells() {
        Set<Long> out = new HashSet<>();
        SealEngine eng = currentEngine();
        if (eng == null) {
            return out;
        }
        BinaryStarMap m = eng.map();
        for (int ly = 0; ly < sizeY; ly++) {
            for (int lz = 0; lz < sizeZ; lz++) {
                for (int lx = 0; lx < sizeX; lx++) {
                    long local = BinaryStarMap.pack(lx, ly, lz);
                    if (m.isBarrier(local)) {
                        out.add(local);
                    }
                }
            }
        }
        return out;
    }

    @Override
    public String toString() {
        return "StandaloneRegion[" + id + " " + sizeX + "x" + sizeY + "x" + sizeZ + " @" + originX + ","
                + originY + "," + originZ + "]";
    }
}
