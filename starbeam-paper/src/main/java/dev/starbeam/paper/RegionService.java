package dev.starbeam.paper;

import dev.starbeam.engine.BinaryStarMap;
import dev.starbeam.engine.FastSnapshot;
import dev.starbeam.engine.GroupArchive;
import dev.starbeam.engine.SealEngine;
import dev.starbeam.engine.SealEngine.EngineChange;
import dev.starbeam.engine.archive.ArchiveMetadata;
import dev.starbeam.engine.archive.ArchiveWriteResult;
import dev.starbeam.engine.archive.LoadedSector;
import dev.starbeam.engine.archive.LoadOptions;
import dev.starbeam.engine.archive.PolicyFingerprint;
import dev.starbeam.engine.archive.SaveOptions;
import dev.starbeam.engine.archive.SbmV2Reader;
import dev.starbeam.engine.archive.SbmV2Writer;
import dev.starbeam.engine.runtime.SealQueryResult;
import dev.starbeam.engine.runtime.StarbeamRuntime;
import dev.starbeam.paper.api.BlockClassification;
import dev.starbeam.paper.compat.SchedulerCompat;
import org.bukkit.Bukkit;
import org.bukkit.ChunkSnapshot;
import org.bukkit.Location;
import org.bukkit.Material;
import org.bukkit.World;
import org.bukkit.block.Block;
import org.bukkit.plugin.java.JavaPlugin;

import java.io.File;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.AtomicMoveNotSupportedException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.security.MessageDigest;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Comparator;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;
import java.util.concurrent.CompletableFuture;

/**
 * Owns the domain engine and translates between the Paper world (world coordinates, Materials)
 * and the binary, fully resident StarMap (local coordinates, PASSABLE/BARRIER).
 */
public final class RegionService {
    public record WorldEdit(int x, int y, int z, Material material) {
    }

    /**
     * Result of a non-destructive fast-snapshot save. {@code millis} is the wall time of the whole
     * save call, {@code bytes} the size of the atomically written file ({@code -1} when not
     * available). A failed save never unloads or mutates the engine/runtime; {@code saved == false}
     * and {@code error} describes the failure.
     */
    public record FastSaveResult(boolean saved, long millis, long bytes, long revision, long epoch,
                                 String file, String error) {
        public static FastSaveResult failure(Path file, long millis, String error) {
            return new FastSaveResult(false, millis, -1L, -1L, -1L,
                    file == null ? "-" : file.toString(), error == null ? "unknown" : error);
        }

        /** One-line human readable description for logs/commands/tests. */
        public String describe() {
            if (saved) {
                return "fast snapshot saved: bytes=" + bytes + " ms=" + millis + " rev=" + revision
                        + " epoch=" + epoch + " file=" + file;
            }
            return "fast snapshot save FAILED (region remains loaded; worker queue resumed): " + error;
        }
    }

    /**
     * Result of a non-destructive <b>dual</b> fast-snapshot save: the hot raw {@code .sbsnap} plus
     * the gzip-compressed archive {@code .sbsnap.gz}. Both files contain the same snapshot
     * (raw == gunzip(archive)). {@code millis} is the whole call; {@code rawMillis} the hot export
     * and {@code archiveMillis} the gzip compression; {@code rawBytes}/{@code archiveBytes} are the
     * two file sizes. On any failure both previous files are left in place, the runtime worker is
     * resumed and the region remains loaded; {@code saved == false} and {@code error} explains why.
     */
    public record DualSaveResult(boolean saved, long millis, long rawMillis, long archiveMillis,
                                 long rawBytes, long archiveBytes, long revision, long epoch,
                                 String rawFile, String archiveFile, String error) {
        public static DualSaveResult failure(Path raw, Path archive, long millis, String error) {
            return new DualSaveResult(false, millis, 0L, 0L, -1L, -1L, -1L, -1L,
                    raw == null ? "-" : raw.toString(), archive == null ? "-" : archive.toString(),
                    error == null ? "unknown" : error);
        }

        /** Alias for the hot raw snapshot bytes/file (mirrors {@link FastSaveResult#bytes()}). */
        public long bytes() {
            return rawBytes;
        }

        public String file() {
            return rawFile;
        }

        public long hotBytes() {
            return rawBytes;
        }

        public long hotMillis() {
            return rawMillis;
        }

        public long gzipBytes() {
            return archiveBytes;
        }

        public long gzipMillis() {
            return archiveMillis;
        }

        /** One-line human readable description for logs/commands/tests. */
        public String describe() {
            if (saved) {
                return "dual fast snapshot saved: rawBytes=" + rawBytes + " archiveBytes=" + archiveBytes
                        + " ms=" + millis + " (rawMs=" + rawMillis + ", gzipMs=" + archiveMillis + ")"
                        + " rev=" + revision + " epoch=" + epoch
                        + " raw=" + rawFile + " archive=" + archiveFile;
            }
            return "dual fast snapshot save FAILED (old files kept; region remains loaded; worker queue resumed): "
                    + error;
        }
    }

    /**
     * Outcome of one event-bridge sync call for this region. {@link #deferred} and {@link #rejected}
     * are positions the caller must keep/retry; the rest have been handled (or were already in the
     * desired state).
     */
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

    private final JavaPlugin plugin;
    private final DomainConfig cfg;
    private final BentoBoxHook bento;
    private final BlockStateOracleRegistry oracles;
    private final PlacementPerfTracker perfTracker;
    private final SchedulerCompat scheduler;
    /** Safety timeout for one region-thread round trip (chunk load + world read/write). */
    private static final long REGION_CALL_TIMEOUT_MS = 120_000L;
    private World world;
    private BinaryStarMap map;
    private SealEngine engine;
    private StarbeamRuntime runtime;
    private long epoch;
    private int originX, originY, originZ;
    private BentoBoxHook.IslandInfo island;
    private long scanMillis;
    private long fastLoadMillis = -1L;
    private long lastLoadMillis = -1L;
    private long lastSaveMillis = -1L;
    private long lastSaveBytes = -1L;
    private long lastArchiveMillis = -1L;
    private long lastArchiveBytes = -1L;
    private String fastLoadSource = "-";
    /**
     * Package-private test seam, invoked after the internal pause is held and before the published
     * state is captured. Allows tests to deterministically submit/queue an edit "during" a save.
     * Production code never sets it.
     */
    private volatile Runnable fastSnapshotPauseHook;
    private long lastBatchAtMillis;
    private String lastBuild = "-";
    private SealEngine.BatchResult lastResult;
    /** Last completed batch's A/group counts; read by status while the worker owns the engine lock. */
    private volatile int lastASnapshot = -1;
    private volatile int lastGroupsSnapshot = -1;
    /** Non-zero while a synchronous verify/oracle audit owns the engine monitor. */
    private volatile int auditsInProgress;
    private long syncEvents;
    private long syncLocations;
    private long syncSameClassIgnored;
    private long syncToggles;
    private long syncBatches;
    private long syncDeferredLocs;
    private long syncRejectedBatches;

    public RegionService(JavaPlugin plugin, DomainConfig cfg, BentoBoxHook bento) {
        this(plugin, cfg, bento, null);
    }

    public RegionService(JavaPlugin plugin, DomainConfig cfg, BentoBoxHook bento,
                         BlockStateOracleRegistry oracles) {
        this(plugin, cfg, bento, oracles, null);
    }

    public RegionService(JavaPlugin plugin, DomainConfig cfg, BentoBoxHook bento,
                         BlockStateOracleRegistry oracles, PlacementPerfTracker perfTracker) {
        this.plugin = plugin;
        this.cfg = cfg;
        this.bento = bento;
        this.oracles = oracles;
        this.perfTracker = perfTracker;
        SchedulerCompat shared = plugin instanceof StarbeamPlugin sp ? sp.scheduler() : null;
        this.scheduler = shared != null ? shared : SchedulerCompat.create(plugin);
        this.world = Bukkit.getWorld(cfg.world);
        this.originX = cfg.originX;
        this.originY = cfg.originY;
        this.originZ = cfg.originZ;
    }

    // Folia region-thread world access helpers -------------------------------------------------

    private static long chunkKey(int chunkX, int chunkZ) {
        return (((long) chunkX) << 32) ^ (chunkZ & 0xFFFFFFFFL);
    }

    /** Result of scanning one chunk on its Folia region thread (or inline on Paper). */
    private static final class ChunkScan {
        final long[] barriers;
        final long localCount;

        ChunkScan(long[] barriers, long localCount) {
            this.barriers = barriers;
            this.localCount = localCount;
        }
    }

    /** Result of applying all block edits that belong to one chunk on its region thread. */
    private static final class ChunkEditResult {
        final Map<Long, Material> oldTypes;
        final Map<Long, Material> finalTypes;
        /** Oracle-resolved final classification, only when takeover mode was active. */
        final Map<Long, Boolean> desiredBarrier;
        final int changedBlocks;

        ChunkEditResult(Map<Long, Material> oldTypes, Map<Long, Material> finalTypes,
                        Map<Long, Boolean> desiredBarrier, int changedBlocks) {
            this.oldTypes = oldTypes;
            this.finalTypes = finalTypes;
            this.desiredBarrier = desiredBarrier;
            this.changedBlocks = changedBlocks;
        }
    }

    /** Material + desired classification read for one position on its region thread. */
    private static final class BlockReadState {
        final Material actual;
        final boolean desiredBarrier;

        BlockReadState(Material actual, boolean desiredBarrier) {
            this.actual = actual;
            this.desiredBarrier = desiredBarrier;
        }
    }

    public boolean ready() {
        return engine != null && runtime != null && runtime.status() == StarbeamRuntime.Status.RUNNING;
    }

    /**
     * True when it is safe to diff the real world against this region's StarMap: the runtime is
     * {@code RUNNING} and every accepted revision has been applied ({@code accepted == applied}).
     * A backlogged worker or an in-progress resync leaves the map behind the world; diffing then
     * could drop a compensating edit (ABA), so the event bridge never does it.
     *
     * <p>{@code accepted != applied} is the authoritative backlog signal: the worker dequeues a
     * command before applying it, so {@code queueSize()} can be 0 while a batch is in flight or
     * held behind a paused worker. The empty-queue check is only an extra safety net.</p>
     */
    public boolean quiescent() {
        StarbeamRuntime rt = runtime;
        if (engine == null || rt == null || rt.status() != StarbeamRuntime.Status.RUNNING
                || rt.acceptedRevision() != rt.appliedRevision() || rt.queueSize() != 0) {
            return false;
        }
        // Same publication freshness check as runtime.tryCurrent: the published state must point
        // at this exact engine and at the applied revision.
        StarbeamRuntime.PublishedState pub = rt.published();
        return pub != null && pub.engine() == engine && pub.revision() == rt.appliedRevision();
    }

    /**
     * True when this region can never become quiescent without an explicit reload/resync: no
     * runtime yet, or the runtime is FAILED/CLOSED. Positions pending for such a region are
     * dropped by the bridge because recovery rescans the world from scratch.
     */
    public boolean terminalFailure() {
        StarbeamRuntime rt = runtime;
        return rt == null || rt.status() == StarbeamRuntime.Status.FAILED
                || rt.status() == StarbeamRuntime.Status.CLOSED;
    }

    public World world() {
        return world;
    }

    public SealEngine engine() {
        return engine;
    }

    public StarbeamRuntime runtime() {
        return runtime;
    }

    /** Waits until all accepted batches have been applied (diagnostics/tests; not for main thread). */
    public boolean awaitQuiescent(long timeoutMs) {
        if (runtime == null) {
            return false;
        }
        long deadline = System.nanoTime() + Math.max(1, timeoutMs) * 1_000_000L;
        while (runtime.acceptedRevision() != runtime.appliedRevision()
                || runtime.status() == StarbeamRuntime.Status.RESYNCING) {
            if (System.nanoTime() >= deadline) {
                return false;
            }
            try {
                Thread.sleep(2L);
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                return false;
            }
        }
        return runtime.status() == StarbeamRuntime.Status.RUNNING;
    }

    public DomainConfig config() {
        return cfg;
    }

    public BentoBoxHook.IslandInfo island() {
        return island;
    }

    public int originX() {
        return originX;
    }

    public int originY() {
        return originY;
    }

    public int originZ() {
        return originZ;
    }

    public long scanMillis() {
        return scanMillis;
    }

    /** Wall time of the last successful fast-snapshot cold load; {@code -1} when not used. */
    public long fastLoadMillis() {
        return fastLoadMillis;
    }

    /**
     * Source of the last successful fast cold load: {@code "raw"} for the hot {@code .sbsnap},
     * {@code "gzip"} for the compressed {@code .sbsnap.gz} archive, or {@code "-"} when no fast
     * snapshot was loaded.
     */
    public String fastLoadSource() {
        return fastLoadSource;
    }

    /** Wall time of the last init load path (fast snapshot, sbm warm load or baseline scan). */
    public long lastLoadMillis() {
        return lastLoadMillis;
    }

    /** Wall time of the last fast-snapshot save attempt (success or failure). */
    public long lastSaveMillis() {
        return lastSaveMillis;
    }

    /** Bytes of the last successful fast-snapshot save, or {@code -1}. */
    public long lastSaveBytes() {
        return lastSaveBytes;
    }

    /** Gzip-compression wall time of the last dual save (or its attempt), or {@code -1}. */
    public long lastArchiveMillis() {
        return lastArchiveMillis;
    }

    /** Bytes of the compressed archive written by the last successful dual save, or {@code -1}. */
    public long lastArchiveBytes() {
        return lastArchiveBytes;
    }

    void setFastSnapshotPauseHook(Runnable hook) {
        this.fastSnapshotPauseHook = hook;
    }

    public long lastBatchAtMillis() {
        return lastBatchAtMillis;
    }

    public SealEngine.BatchResult lastResult() {
        return lastResult;
    }

    public String lastBuild() {
        return lastBuild;
    }

    public int lastASnapshot() {
        return lastASnapshot;
    }

    public int lastGroupsSnapshot() {
        return lastGroupsSnapshot;
    }

    /**
     * Engine statistics for CLI status. While the worker is replaying a batch it holds the
     * engine monitor; calling engine.statsLine() from the server main thread would block for the
     * whole batch (and trip the Paper watchdog on large edits). In that case show the last
     * completed snapshot and defer full engine stats until the region is quiescent again.
     */
    public String engineStatsForDisplay() {
        if (quiescent() && auditsInProgress == 0 && engine != null) {
            try {
                return engine.statsLine();
            } catch (Throwable t) {
                return "engine: unavailable (" + t + ")";
            }
        }
        return "engine: busy (stats deferred until quiescent; last completed A=" + lastASnapshot
                + " groups=" + lastGroupsSnapshot + ")";
    }

    public boolean auditInProgress() {
        return auditsInProgress != 0;
    }

    public void setLastBuild(String s) {
        this.lastBuild = s;
    }

    public boolean bentoAvailable() {
        return bento.available();
    }

    public String bentoReason() {
        return bento.unavailableReason();
    }

    public boolean init() {
        if (world == null) {
            world = Bukkit.getWorld(cfg.world);
        }
        if (world == null) {
            plugin.getLogger().severe("Starbeam: world not found: " + cfg.world);
            return false;
        }
        if (cfg.autoOrigin && bento.available()) {
            island = bento.islandAt(world, cfg.scanCenterX, cfg.scanCenterY, cfg.scanCenterZ);
            if (island != null) {
                originX = island.centerX - 512;
                originY = -64;
                originZ = island.centerZ - 512;
                plugin.getLogger().info("BentoBox island resolved: " + island + " -> origin (" + originX + ","
                        + originY + "," + originZ + ")");
            } else {
                plugin.getLogger().warning("BentoBox available but no island at scan center; using configured origin");
            }
        }
        // Fast snapshot is the primary cold-load path: self-contained map + complete A/group/block
        // layout, no index rebuild and no world scan. Any mismatch/corruption falls through to the
        // legacy .sbm warm-load (when enabled) and finally to a full baseline scan.
        if (tryFastSnapshotLoad()) {
            return runtime != null;
        }
        if (cfg.sbmWarmLoad && trySbmWarmLoad()) {
            return runtime != null;
        }
        rebuildBaseline();
        return runtime != null;
    }

    /**
     * Host-side validation of a fast snapshot header against this region binding. Returns a
     * mismatch description, or {@code null} when the snapshot may be installed.
     */
    private String fastSnapshotMismatch(FastSnapshot.Meta m) {
        if (m == null) {
            return "missing metadata";
        }
        if (m.world == null || !m.world.equals(cfg.world)) {
            return "world " + m.world + " != " + cfg.world;
        }
        if (m.originX != originX || m.originY != originY || m.originZ != originZ) {
            return "origin (" + m.originX + "," + m.originY + "," + m.originZ + ") != ("
                    + originX + "," + originY + "," + originZ + ")";
        }
        if (m.sizeX != cfg.domainSizeX || m.sizeY != cfg.domainSizeY || m.sizeZ != cfg.domainSizeZ) {
            return "domain " + m.sizeX + "x" + m.sizeY + "x" + m.sizeZ + " != "
                    + cfg.domainSizeX + "x" + cfg.domainSizeY + "x" + cfg.domainSizeZ;
        }
        String policy = effectivePolicy();
        if (m.policy == null || !m.policy.equals(policy)) {
            return "policy " + m.policy + " != " + policy;
        }
        if (m.revision < 0 || m.epoch < 0) {
            return "negative revision/epoch (rev=" + m.revision + ", epoch=" + m.epoch + ")";
        }
        if (epoch > 0 && m.epoch < epoch) {
            return "epoch regressed: snapshot " + m.epoch + " < current " + epoch;
        }
        return null;
    }

    /**
     * Cold-loads the region from {@link #fastSnapshotFile()} (hot raw) when present and matching,
     * otherwise from {@link #fastSnapshotArchiveFile()} (gzip archive, read directly by the
     * engine's magic-detecting reader). The engine is installed as-is (topology/adjacency are
     * derived lazily by the engine; no {@code rebuildIndexFromMap}), the runtime starts at the
     * snapshot revision and the persisted epoch is adopted without ever moving the region epoch
     * backwards. A successful gzip load materialises the hot {@code .sbsnap} again (via
     * {@link FastSnapshot#gunzipFile(Path, Path)}) so the next cold load skips decompression.
     * If neither file is usable the caller falls back to .sbm warm-load / baseline scan.
     */
    private boolean tryFastSnapshotLoad() {
        if (takeoverActive()) {
            plugin.getLogger().info("fast-snapshot load skipped: takeover oracle active, scanning world through oracle");
            return false;
        }
        Path raw = fastSnapshotFile();
        Path archive = fastSnapshotArchiveFile();
        boolean rawExists = Files.isRegularFile(raw);
        boolean archiveExists = Files.isRegularFile(archive);
        if (!rawExists && !archiveExists) {
            plugin.getLogger().info("fast-snapshot load: snapshot not found at " + raw + " or " + archive
                    + ", trying fallback");
            return false;
        }
        long t0 = System.nanoTime();
        String lastFailure = null;
        if (rawExists) {
            lastFailure = tryFastSnapshotCandidate(raw, "raw", t0);
            if (lastFailure == null) {
                return runtime != null;
            }
            plugin.getLogger().warning("fast-snapshot raw rejected (" + lastFailure + "): " + raw);
        }
        if (archiveExists) {
            lastFailure = tryFastSnapshotCandidate(archive, "gzip", t0);
            if (lastFailure == null) {
                return runtime != null;
            }
            plugin.getLogger().warning("fast-snapshot gzip archive rejected (" + lastFailure + "): " + archive);
        }
        plugin.getLogger().warning("no usable fast snapshot (last failure: " + lastFailure
                + "); trying legacy warm-load/baseline");
        return false;
    }

    /**
     * Tries one fast-snapshot file (raw or gzip). Returns {@code null} after a successful install,
     * or a failure description without changing engine/runtime state. On a gzip load the hot raw
     * file is materialised best-effort after the engine/runtime are installed.
     */
    private String tryFastSnapshotCandidate(Path source, String sourceKind, long t0) {
        try {
            FastSnapshot.Meta header = SealEngine.readFastSnapshotMeta(source);
            String mismatch = fastSnapshotMismatch(header);
            if (mismatch != null) {
                return mismatch;
            }
            FastSnapshot.Loaded loaded = SealEngine.readFastSnapshot(source);
            mismatch = fastSnapshotMismatch(loaded.meta());
            if (mismatch != null) {
                return "post-read " + mismatch;
            }
            SealEngine fresh = loaded.engine();
            long newEpoch = Math.max(epoch, loaded.meta().epoch);
            StarbeamRuntime newRuntime = new StarbeamRuntime(fresh, newEpoch, effectivePolicy(),
                    cfg.runtimeQueueCapacity, loaded.meta().revision);
            map = fresh.map();
            engine = fresh;
            epoch = newEpoch;
            runtime = newRuntime;
            lastASnapshot = fresh.aCount();
            lastGroupsSnapshot = fresh.activeGroups();
            long readMs = (System.nanoTime() - t0) / 1_000_000L;
            long materializeMs = 0L;
            boolean materialized = false;
            if ("gzip".equals(sourceKind)) {
                long m0 = System.nanoTime();
                try {
                    FastSnapshot.gunzipFile(source, fastSnapshotFile());
                    materialized = true;
                } catch (Throwable t) {
                    plugin.getLogger().warning("fast-snapshot gzip loaded but hot .sbsnap materialization failed: " + t);
                }
                materializeMs = (System.nanoTime() - m0) / 1_000_000L;
            }
            long ms = (System.nanoTime() - t0) / 1_000_000L;
            fastLoadMillis = ms;
            lastLoadMillis = ms;
            fastLoadSource = sourceKind;
            lastBuild = "fast-snapshot";
            plugin.getLogger().info("fast-snapshot load OK (source=" + sourceKind + "): revision="
                    + loaded.meta().revision + " epoch=" + newEpoch + " A=" + fresh.aCount()
                    + " groups=" + fresh.activeGroups() + " readMs=" + readMs
                    + " materializeMs=" + materializeMs + " materialized=" + materialized
                    + " loadMs=" + ms + " file=" + source + " " + runtime.statsLine());
            return null;
        } catch (Throwable t) {
            return t.toString();
        }
    }

    /** Optional warm-load: validated .sbm only; any mismatch/corruption falls back to a world scan. */
    private boolean trySbmWarmLoad() {
        if (takeoverActive()) {
            plugin.getLogger().info("sbm warm-load skipped: takeover oracle active, scanning world through oracle");
            return false;
        }
        Path target = sbmFile();
        if (!Files.isRegularFile(target)) {
            plugin.getLogger().info("sbm warm-load: archive not found, using world scan");
            return false;
        }
        long t0 = System.nanoTime();
        try {
            LoadedSector sector = SbmV2Reader.read(target, fingerprint(), LoadOptions.defaults());
            ArchiveMetadata m = sector.metadata();
            if (!java.util.Arrays.equals(m.worldKey(), shortHash("world:" + cfg.world, 16))
                    || m.worldOriginX() != originX || m.worldOriginY() != originY || m.worldOriginZ() != originZ
                    || m.sizeX() != cfg.domainSizeX || m.sizeY() != cfg.domainSizeY || m.sizeZ() != cfg.domainSizeZ) {
                plugin.getLogger().warning("sbm warm-load: world/origin mismatch, using world scan");
                return false;
            }
            SealEngine loaded = new SealEngine(sector.map());
            loaded.rebuildIndexFromMap();
            map = sector.map();
            engine = loaded;
            epoch = m.generation();
            runtime = new StarbeamRuntime(loaded, epoch, effectivePolicy(), cfg.runtimeQueueCapacity,
                    m.revision());
            lastBuild = "sbm-warm-load";
            fastLoadSource = "-";
            fastLoadMillis = -1L;
            lastLoadMillis = (System.nanoTime() - t0) / 1_000_000L;
            plugin.getLogger().info("sbm warm-load OK: revision=" + m.revision() + " generation=" + m.generation()
                    + " A=" + loaded.aCount() + " groups=" + loaded.activeGroups() + " " + runtime.statsLine());
            // Migrate a legacy .sbm-only installation: persist the equivalent dual fast snapshot
            // (hot + gzip archive) so the next cold load skips the index rebuild. Best effort; the
            // warm load already succeeded.
            try {
                DualSaveResult migrated = saveFastSnapshotDual();
                if (!migrated.saved()) {
                    plugin.getLogger().warning("sbm warm-load OK but dual fast snapshot write failed: "
                            + migrated.describe());
                }
            } catch (Throwable t) {
                plugin.getLogger().warning("sbm warm-load OK but dual fast snapshot write failed: " + t);
            }
            return true;
        } catch (Throwable t) {
            plugin.getLogger().warning("sbm warm-load rejected (falling back to world scan): " + t);
            return false;
        }
    }

    public long localOf(int wx, int wy, int wz) {
        int lx = wx - originX;
        int ly = wy - originY;
        int lz = wz - originZ;
        if ((lx | ly | lz) < 0 || lx >= cfg.domainSizeX || ly >= cfg.domainSizeY || lz >= cfg.domainSizeZ) {
            return -1L;
        }
        return BinaryStarMap.pack(lx, ly, lz);
    }

    public int[] worldOf(long local) {
        return new int[]{BinaryStarMap.px(local) + originX, BinaryStarMap.py(local) + originY,
                BinaryStarMap.pz(local) + originZ};
    }

    public long localOfWorld(int wx, int wy, int wz) {
        return localOf(wx, wy, wz);
    }

    public boolean isPassable(Material m) {
        return cfg.isPassable(m);
    }

    /** True while an external takeover oracle owns classification (Starbeam no longer self-judges). */
    public boolean takeoverActive() {
        return oracles != null && oracles.active();
    }

    /**
     * Effective policy identity. Takeover mode appends "+takeover" so archives built under local
     * material policy cannot be silently reused as oracle-classified state (and vice versa).
     */
    public String policyVersion() {
        return effectivePolicy();
    }

    private String effectivePolicy() {
        return cfg.policyVersion() + (takeoverActive() ? "+takeover" : "");
    }

    /**
     * Classifies one world coordinate: takeover oracle when registered, otherwise the configured
     * local passable-list / barrier-list policy. Called on the main thread from baseline scan,
     * event sync and API edits; the oracle result is compared with the map by callers so
     * same-class replacements produce no engine update.
     */
    private boolean desiredBarrierAt(int wx, int wy, int wz, Material material) {
        if (takeoverActive()) {
            BlockClassification c = oracles.classify(world, wx, wy, wz, material);
            if (c != null) {
                return c == BlockClassification.BARRIER;
            }
        }
        return !cfg.isPassable(material);
    }

    // ------------------------------------------------------------------
    // baseline scan
    // ------------------------------------------------------------------
    public synchronized void rebuildBaseline() {
        long t0 = System.nanoTime();
        map = new BinaryStarMap(cfg.domainSizeX, cfg.domainSizeY, cfg.domainSizeZ);
        map.resetAllPassable();
        int minX = cfg.scanCenterX - cfg.scanRadius;
        int maxX = cfg.scanCenterX + cfg.scanRadius;
        int minZ = cfg.scanCenterZ - cfg.scanRadius;
        int maxZ = cfg.scanCenterZ + cfg.scanRadius;
        int minY = Math.max(world.getMinHeight(), cfg.scanMinY);
        int maxY = Math.min(world.getMaxHeight() - 1, cfg.scanMaxY);
        long localCount = 0;
        long barrierCells = 0;
        if (!scheduler.isFolia()) {
            for (int cx = (minX >> 4); cx <= (maxX >> 4); cx++) {
                for (int cz = (minZ >> 4); cz <= (maxZ >> 4); cz++) {
                    world.getChunkAt(cx, cz);
                    ChunkSnapshot snap = world.getChunkAt(cx, cz).getChunkSnapshot(false, false, false);
                    int wx0 = cx << 4;
                    int wz0 = cz << 4;
                    for (int wx = Math.max(minX, wx0); wx <= Math.min(maxX, wx0 + 15); wx++) {
                        int lx = wx - originX;
                        if (lx < 0 || lx >= cfg.domainSizeX) {
                            continue;
                        }
                        int lxLocal = wx & 15;
                        for (int wz = Math.max(minZ, wz0); wz <= Math.min(maxZ, wz0 + 15); wz++) {
                            int lz = wz - originZ;
                            if (lz < 0 || lz >= cfg.domainSizeZ) {
                                continue;
                            }
                            int lzLocal = wz & 15;
                            for (int wy = minY; wy <= maxY; wy++) {
                                int ly = wy - originY;
                                if (ly < 0 || ly >= cfg.domainSizeY) {
                                    continue;
                                }
                                Material type = snap.getBlockType(lxLocal, wy, lzLocal);
                                if (desiredBarrierAt(wx, wy, wz, type)) {
                                    map.setBarrier(lx, ly, lz, true);
                                    barrierCells++;
                                }
                                localCount++;
                            }
                        }
                    }
                }
            }
        } else {
            // Folia: chunk load + snapshot + classification for EVERY chunk runs on the region
            // thread that owns that chunk. The global thread only aggregates the immutable
            // barrier-coordinate arrays into the StarMap (no world access here).
            final int fMinX = minX, fMaxX = maxX, fMinY = minY, fMaxY = maxY, fMinZ = minZ, fMaxZ = maxZ;
            List<CompletableFuture<ChunkScan>> scans = new ArrayList<>();
            for (int cx = (minX >> 4); cx <= (maxX >> 4); cx++) {
                for (int cz = (minZ >> 4); cz <= (maxZ >> 4); cz++) {
                    final int fcx = cx, fcz = cz;
                    scans.add(scheduler.callAtRegionAsync(world, fcx << 4, fcz << 4,
                            () -> scanChunkBaseline(fcx, fcz, fMinX, fMaxX, fMinY, fMaxY, fMinZ, fMaxZ)));
                }
            }
            for (CompletableFuture<ChunkScan> scan : scans) {
                ChunkScan cs = SchedulerCompat.await(scan, REGION_CALL_TIMEOUT_MS, "baseline chunk scan");
                for (long local : cs.barriers) {
                    map.setBarrier(BinaryStarMap.px(local), BinaryStarMap.py(local), BinaryStarMap.pz(local), true);
                }
                barrierCells += cs.barriers.length;
                localCount += cs.localCount;
            }
        }
        long t1 = System.nanoTime();
        SealEngine fresh = new SealEngine(map);
        fresh.rebuildIndexFromMap();
        engine = fresh;
        scanMillis = (System.nanoTime() - t0) / 1_000_000L;
        long indexMillis = (System.nanoTime() - t1) / 1_000_000L;
        plugin.getLogger().info("Baseline ready: scannedBlocks=" + localCount + " barrierCells=" + barrierCells
                + " scanMs=" + scanMillis + " indexMs=" + indexMillis + " " + fresh.statsLine());
        epoch++;
        String policy = effectivePolicy();
        if (runtime == null) {
            runtime = new StarbeamRuntime(fresh, epoch, policy, cfg.runtimeQueueCapacity);
            plugin.getLogger().info("Runtime started: " + runtime.statsLine());
        } else {
            long rev = runtime.resync(fresh, epoch, policy, 10000);
            plugin.getLogger().info("Runtime baseline resync -> rev=" + rev + " " + runtime.statsLine());
        }
        lastBuild = "baseline";
        fastLoadSource = "-";
        fastLoadMillis = -1L;
        lastLoadMillis = (System.nanoTime() - t0) / 1_000_000L;
        // The baseline was rebuilt from the live world, so any older fast snapshot is stale.
        invalidateFastSnapshot("baseline rebuilt");
    }

    /**
     * Folia baseline helper: runs on the region thread owning (cx, cz). Loads the chunk (now legal
     * on its owning region thread), takes an immutable snapshot and classifies every in-domain
     * block, returning packed local coordinates of barrier cells. No shared mutable state is
     * touched here; the caller aggregates the result on the global thread.
     */
    private ChunkScan scanChunkBaseline(int cx, int cz, int minX, int maxX, int minY, int maxY,
                                        int minZ, int maxZ) {
        ChunkSnapshot snap = world.getChunkAt(cx, cz).getChunkSnapshot(false, false, false);
        int wx0 = cx << 4;
        int wz0 = cz << 4;
        long[] found = new long[256];
        int n = 0;
        long localCount = 0;
        for (int wx = Math.max(minX, wx0); wx <= Math.min(maxX, wx0 + 15); wx++) {
            int lx = wx - originX;
            if (lx < 0 || lx >= cfg.domainSizeX) {
                continue;
            }
            int lxLocal = wx & 15;
            for (int wz = Math.max(minZ, wz0); wz <= Math.min(maxZ, wz0 + 15); wz++) {
                int lz = wz - originZ;
                if (lz < 0 || lz >= cfg.domainSizeZ) {
                    continue;
                }
                int lzLocal = wz & 15;
                for (int wy = minY; wy <= maxY; wy++) {
                    int ly = wy - originY;
                    if (ly < 0 || ly >= cfg.domainSizeY) {
                        continue;
                    }
                    Material type = snap.getBlockType(lxLocal, wy, lzLocal);
                    if (desiredBarrierAt(wx, wy, wz, type)) {
                        if (n == found.length) {
                            found = Arrays.copyOf(found, found.length * 2);
                        }
                        found[n++] = BinaryStarMap.pack(lx, ly, lz);
                    }
                    localCount++;
                }
            }
        }
        return new ChunkScan(Arrays.copyOf(found, n), localCount);
    }

    // ------------------------------------------------------------------
    // mutation from world changes
    // ------------------------------------------------------------------
    /**
     * Applies a batch of world edits: reads old types, sets the new block data, then feeds the
     * engine one batch. Bukkit does not fire normal block events for API edits, so commands use
     * this path explicitly.
     */
    public synchronized SealEngine.BatchResult applyWorldEdits(List<WorldEdit> edits) {
        if (!ready()) {
            return null;
        }
        if (!quiescent()) {
            // Command/API world edits derive transitions from the live world and (in takeover
            // mode) from the StarMap. A map that lags queued worker batches would make that old
            // state wrong (ABA), so wait (bounded) for the backlog to drain first. This path is
            // already synchronous for its own batch; it is used only by admin test commands.
            if (!awaitQuiescent(10000)) {
                throw new IllegalStateException("runtime is not quiescent; refusing to edit against a "
                        + "stale map: " + runtime.statsLine());
            }
        }
        List<EngineChange> changes = new ArrayList<>();
        int changedBlocks = 0;
        Map<Long, Boolean> desiredBarriers = null;
        // A batch may edit the same coordinate several times (e.g. clear then build). The engine
        // accepts at most one target state per coordinate per batch, so compute the net old->final
        // transition from the actual world block before and after all edits.
        Map<Long, Material> oldTypes = new LinkedHashMap<>();
        Map<Long, Material> finalTypes = new LinkedHashMap<>();
        Map<Long, int[]> coords = new LinkedHashMap<>();
        if (!scheduler.isFolia()) {
            for (WorldEdit e : edits) {
                long local = localOf(e.x, e.y, e.z);
                if (local < 0) {
                    continue;
                }
                Block b = world.getBlockAt(e.x, e.y, e.z);
                if (!oldTypes.containsKey(local)) {
                    oldTypes.put(local, b.getType());
                    coords.put(local, new int[]{e.x, e.y, e.z});
                }
                if (b.getType() != e.material) {
                    b.setBlockData(e.material.createBlockData(), false);
                    changedBlocks++;
                }
                finalTypes.put(local, e.material);
            }
        } else {
            // Folia: ALL block reads and writes are executed on the region thread owning each
            // edited chunk. Chunks in different regions are processed concurrently; the global
            // thread only merges the per-chunk old/final material maps and submits the batch.
            Map<Long, List<WorldEdit>> byChunk = new LinkedHashMap<>();
            for (WorldEdit e : edits) {
                if (localOf(e.x, e.y, e.z) < 0) {
                    continue;
                }
                byChunk.computeIfAbsent(chunkKey(e.x >> 4, e.z >> 4), k -> new ArrayList<>()).add(e);
            }
            Map<Long, CompletableFuture<ChunkEditResult>> tasks = new LinkedHashMap<>();
            for (Map.Entry<Long, List<WorldEdit>> en : byChunk.entrySet()) {
                long ck = en.getKey();
                int cx = (int) (ck >> 32), cz = (int) ck;
                final List<WorldEdit> chunkEdits = en.getValue();
                tasks.put(ck, scheduler.callAtRegionAsync(world, cx << 4, cz << 4,
                        () -> applyChunkEdits(chunkEdits)));
            }
            Map<Long, ChunkEditResult> results = new HashMap<>();
            for (Map.Entry<Long, CompletableFuture<ChunkEditResult>> en : tasks.entrySet()) {
                ChunkEditResult r = SchedulerCompat.await(en.getValue(), REGION_CALL_TIMEOUT_MS, "world edit");
                results.put(en.getKey(), r);
                changedBlocks += r.changedBlocks;
                if (r.desiredBarrier != null) {
                    if (desiredBarriers == null) {
                        desiredBarriers = new LinkedHashMap<>();
                    }
                    desiredBarriers.putAll(r.desiredBarrier);
                }
            }
            // Merge in original edit order so oldTypes/coords/finalTypes iterate deterministically
            // exactly like the single-threaded Paper path.
            for (WorldEdit e : edits) {
                long local = localOf(e.x, e.y, e.z);
                if (local < 0) {
                    continue;
                }
                ChunkEditResult r = results.get(chunkKey(e.x >> 4, e.z >> 4));
                if (!oldTypes.containsKey(local)) {
                    oldTypes.put(local, r.oldTypes.get(local));
                    coords.put(local, new int[]{e.x, e.y, e.z});
                }
                finalTypes.put(local, r.finalTypes.get(local));
            }
        }
        for (Map.Entry<Long, Material> en : finalTypes.entrySet()) {
            long local = en.getKey();
            Material old = oldTypes.get(local);
            Material material = en.getValue();
            if (old == material) {
                continue;
            }
            if (takeoverActive()) {
                // Takeover mode: old state comes from the map, the new state comes from the oracle
                // at the final world block. A decoration swap that stays PASSABLE (or a barrier
                // material swap that stays BARRIER) is a strict no-op for the engine.
                int[] w = coords.get(local);
                boolean oldBarrier = map.isBarrier(local);
                boolean desiredBarrier = desiredBarriers != null && desiredBarriers.containsKey(local)
                        ? desiredBarriers.get(local)
                        : desiredBarrierAt(w[0], w[1], w[2], material);
                if (oldBarrier != desiredBarrier) {
                    changes.add(desiredBarrier
                            ? EngineChange.barrier(w[0] - originX, w[1] - originY, w[2] - originZ)
                            : EngineChange.passable(w[0] - originX, w[1] - originY, w[2] - originZ));
                }
                continue;
            }
            boolean oldP = cfg.isPassable(old);
            boolean newP = cfg.isPassable(material);
            if (oldP != newP) {
                int[] w = coords.get(local);
                changes.add(newP ? EngineChange.passable(w[0] - originX, w[1] - originY, w[2] - originZ)
                        : EngineChange.barrier(w[0] - originX, w[1] - originY, w[2] - originZ));
            }
        }
        if (changes.isEmpty()) {
            SealEngine.BatchResult empty = new SealEngine.BatchResult();
            empty.actualToggles = 0;
            empty.groupsAfter = engine.activeGroups();
            empty.aAfter = engine.aCount();
            onBatchApplied(0, empty, changedBlocks);
            return empty;
        }
        StarbeamRuntime.SubmitResult sr = runtime.submitChangesAndWait(changes, 20000);
        if (sr.status != StarbeamRuntime.SubmitStatus.ACCEPTED) {
            throw new IllegalStateException("batch not accepted: " + sr.status + " " + sr.cause
                    + " (rev=" + sr.revision + " runtime " + runtime.statsLine() + ")");
        }
        SealEngine.BatchResult r = sr.future == null ? null : sr.future.getNow(null);
        if (r == null) {
            throw new IllegalStateException("batch wait timed out: " + runtime.statsLine());
        }
        onBatchApplied(changes.size(), r, changedBlocks);
        return r;
    }

    /**
     * Folia helper: runs on the region thread owning this chunk. Applies all edits in order,
     * capturing the old material at first touch and the final material per position; when takeover
     * mode is active the oracle's desired classification is also resolved on this region thread
     * (so an oracle that reads the world is on the owning thread too).
     */
    private ChunkEditResult applyChunkEdits(List<WorldEdit> edits) {
        Map<Long, Material> olds = new LinkedHashMap<>();
        Map<Long, Material> finals = new LinkedHashMap<>();
        Map<Long, int[]> coords = new LinkedHashMap<>();
        int changed = 0;
        for (WorldEdit e : edits) {
            long local = localOf(e.x, e.y, e.z);
            Block b = world.getBlockAt(e.x, e.y, e.z);
            if (!olds.containsKey(local)) {
                olds.put(local, b.getType());
                coords.put(local, new int[]{e.x, e.y, e.z});
            }
            if (b.getType() != e.material) {
                b.setBlockData(e.material.createBlockData(), false);
                changed++;
            }
            finals.put(local, e.material);
        }
        Map<Long, Boolean> desired = null;
        if (takeoverActive()) {
            desired = new LinkedHashMap<>();
            for (Map.Entry<Long, Material> en : finals.entrySet()) {
                int[] w = coords.get(en.getKey());
                desired.put(en.getKey(), desiredBarrierAt(w[0], w[1], w[2], en.getValue()));
            }
        }
        return new ChunkEditResult(olds, finals, desired, changed);
    }

    /**
     * Feeds a world change reported by an event. oldMaterial may be null when only the target state
     * is known (CoreProtect pre-log event); in that case the current StarMap classification is old.
     */
    public synchronized SealEngine.BatchResult notifyWorldChange(int wx, int wy, int wz,
                                                                  Material oldMaterial, Material newMaterial) {
        if (!ready()) {
            return null;
        }
        if (!quiescent()) {
            // Legacy single-position path: it compares against the live StarMap, which is only
            // authoritative when the runtime is quiescent. Event callers should use
            // StarbeamService.queueWorldSync so positions are kept and retried by the bridge.
            return null;
        }
        long local = localOf(wx, wy, wz);
        if (local < 0) {
            return null;
        }
        if (takeoverActive()) {
            // Folia: the live block read + oracle classification happen on the owning region
            // thread; Paper keeps the call inline on the main thread.
            BlockReadState state = readBlockState(wx, wy, wz);
            boolean desiredBarrier = state.desiredBarrier;
            if (map.isBarrier(local) == desiredBarrier) {
                return null; // same classification (decoration/barrier swap): no engine work
            }
            List<EngineChange> cs = List.of(desiredBarrier
                    ? EngineChange.barrier(wx - originX, wy - originY, wz - originZ)
                    : EngineChange.passable(wx - originX, wy - originY, wz - originZ));
            if (runtime.submitChanges(cs).status != StarbeamRuntime.SubmitStatus.ACCEPTED) {
                return null;
            }
            lastBatchAtMillis = System.currentTimeMillis();
            return null;
        }
        boolean oldP;
        if (oldMaterial == null) {
            oldP = map.isPassable(local);
        } else {
            oldP = cfg.isPassable(oldMaterial);
        }
        boolean newP = cfg.isPassable(newMaterial);
        if (oldP == newP) {
            return null;
        }
        boolean currentlyBarrier = map.isBarrier(local);
        boolean desiredBarrier = !newP;
        if (currentlyBarrier == desiredBarrier) {
            return null; // duplicate event / already applied
        }
        List<EngineChange> cs = List.of(desiredBarrier
                ? EngineChange.barrier(wx - originX, wy - originY, wz - originZ)
                : EngineChange.passable(wx - originX, wy - originY, wz - originZ));
        if (runtime.submitChanges(cs).status != StarbeamRuntime.SubmitStatus.ACCEPTED) {
            return null;
        }
        lastBatchAtMillis = System.currentTimeMillis();
        return null;
    }

    /** Reads one block and resolves its desired classification on the owning region thread (Folia). */
    private BlockReadState readBlockState(int wx, int wy, int wz) {
        if (!scheduler.isFolia()) {
            Material actual = world.getBlockAt(wx, wy, wz).getType();
            return new BlockReadState(actual, desiredBarrierAt(wx, wy, wz, actual));
        }
        return scheduler.callAtRegion(world, wx, wz, () -> {
            Material actual = world.getBlockAt(wx, wy, wz).getType();
            return new BlockReadState(actual, desiredBarrierAt(wx, wy, wz, actual));
        });
    }

    /** Material at a world coordinate; the world read is routed to the owning region on Folia. */
    public Material materialAt(int wx, int wy, int wz) {
        if (!scheduler.isFolia()) {
            return world.getBlockAt(wx, wy, wz).getType();
        }
        return scheduler.callAtRegion(world, wx, wz, () -> world.getBlockAt(wx, wy, wz).getType());
    }

    private void onBatchApplied(int requested, SealEngine.BatchResult r, int changedBlocks) {
        lastBatchAtMillis = System.currentTimeMillis();
        lastResult = r;
        if (r != null) {
            lastASnapshot = r.aAfter;
            lastGroupsSnapshot = r.groupsAfter;
        }
        if (r == null || (r.nanos == 0 && r.actualToggles == 0 && changedBlocks == 0)) {
            return;
        }
        if (cfg.logBatches) {
            plugin.getLogger().info("Batch: blocks=" + changedBlocks + " toggles=" + r.actualToggles
                    + " A+" + r.addedA + " A-" + r.removedA + " merges=" + r.merges
                    + " splitAttempts=" + r.splitAttempts + " splits=" + r.splits
                    + " floodRuns=" + r.floodRuns + " floodCells=" + r.floodVisitedCells
                    + " floodPages=" + r.floodVisitedPages + " bulkComps=" + r.floodBulkComponents
                    + " bulkPages=" + r.floodBulkPages + " complexPages=" + r.floodComplexPages
                    + " pagesRebuilt=" + r.pagesRebuilt + " bDirtyGroups=" + r.bDirtyGroups
                    + " fallbackFloods=" + r.fallbackFloods
                    + " groups=" + r.groupsAfter + " A=" + r.aAfter
                    + " ms=" + String.format(java.util.Locale.ROOT, "%.3f", r.nanos / 1_000_000.0)
                    + (r.fallbackReason != null ? " fallback=" + r.fallbackReason : ""));
        }
        if (cfg.autoAudit) {
            SealEngine.Verification v = engine.verify();
            if (!v.ok) {
                plugin.getLogger().severe("POST-BATCH VERIFY FAILED: " + v);
            }
        }
    }

    // ------------------------------------------------------------------
    // test structures
    // ------------------------------------------------------------------
    public int testX() {
        return cfg.testX;
    }

    public int testY() {
        return cfg.testY;
    }

    public int testZ() {
        return cfg.testZ;
    }

    /** Clears a cube of air around the given world point. */
    public SealEngine.BatchResult clearArea(int cx, int cy, int cz, int radius) {
        List<WorldEdit> edits = new ArrayList<>();
        for (int x = cx - radius; x <= cx + radius; x++) {
            for (int y = cy - radius; y <= cy + radius; y++) {
                for (int z = cz - radius; z <= cz + radius; z++) {
                    edits.add(new WorldEdit(x, y, z, Material.AIR));
                }
            }
        }
        return applyWorldEdits(edits);
    }

    /** 5x5x5 stone shell around (cx,cy,cz); interior air. A=27, one group. */
    public SealEngine.BatchResult buildRoom5(int cx, int cy, int cz) {
        List<WorldEdit> edits = boxEdits(cx, cy, cz, 4, Material.AIR);
        edits.addAll(shellEdits(cx, cy, cz, 5, Material.STONE));
        return applyWorldEdits(edits);
    }

    /** 9x9x9 stone shell; A=343. */
    public SealEngine.BatchResult buildRoom9(int cx, int cy, int cz) {
        List<WorldEdit> edits = boxEdits(cx, cy, cz, 6, Material.AIR);
        edits.addAll(shellEdits(cx, cy, cz, 9, Material.STONE));
        return applyWorldEdits(edits);
    }

    /** 5x5x5 shell split by a full inner wall at x=cx; two rooms, A=18, two groups. */
    public SealEngine.BatchResult buildTwoRooms(int cx, int cy, int cz) {
        List<WorldEdit> edits = boxEdits(cx, cy, cz, 5, Material.AIR);
        for (int x = cx - 2; x <= cx + 2; x++) {
            for (int y = cy - 2; y <= cy + 2; y++) {
                for (int z = cz - 2; z <= cz + 2; z++) {
                    boolean shell = x == cx - 2 || x == cx + 2 || y == cy - 2 || y == cy + 2
                            || z == cz - 2 || z == cz + 2;
                    if (shell || x == cx) {
                        edits.add(new WorldEdit(x, y, z, Material.STONE));
                    }
                }
            }
        }
        return applyWorldEdits(edits);
    }

    /** S1: six barriers at distance 2 along the axes around the centre; A={centre}, OPEN. */
    public SealEngine.BatchResult buildS1(int cx, int cy, int cz) {
        List<WorldEdit> edits = boxEdits(cx, cy, cz, 4, Material.AIR);
        edits.add(new WorldEdit(cx + 2, cy, cz, Material.STONE));
        edits.add(new WorldEdit(cx - 2, cy, cz, Material.STONE));
        edits.add(new WorldEdit(cx, cy + 2, cz, Material.STONE));
        edits.add(new WorldEdit(cx, cy - 2, cz, Material.STONE));
        edits.add(new WorldEdit(cx, cy, cz + 2, Material.STONE));
        edits.add(new WorldEdit(cx, cy, cz - 2, Material.STONE));
        return applyWorldEdits(edits);
    }

    private static List<WorldEdit> boxEdits(int cx, int cy, int cz, int half, Material m) {
        List<WorldEdit> edits = new ArrayList<>();
        for (int x = cx - half; x <= cx + half; x++) {
            for (int y = cy - half; y <= cy + half; y++) {
                for (int z = cz - half; z <= cz + half; z++) {
                    edits.add(new WorldEdit(x, y, z, m));
                }
            }
        }
        return edits;
    }

    private static List<WorldEdit> shellEdits(int cx, int cy, int cz, int side, Material m) {
        List<WorldEdit> edits = new ArrayList<>();
        int half = side / 2;
        for (int x = cx - half; x <= cx + half; x++) {
            for (int y = cy - half; y <= cy + half; y++) {
                for (int z = cz - half; z <= cz + half; z++) {
                    boolean shell = x == cx - half || x == cx + half || y == cy - half || y == cy + half
                            || z == cz - half || z == cz + half;
                    if (shell) {
                        edits.add(new WorldEdit(x, y, z, m));
                    }
                }
            }
        }
        return edits;
    }

    public SealEngine.BatchResult setSingleBlock(int wx, int wy, int wz, Material m) {
        return applyWorldEdits(List.of(new WorldEdit(wx, wy, wz, m)));
    }

    /**
     * Compares the current world blocks at the given positions with the StarMap and applies all
     * differences as one engine batch. This is the generic bridge used by the event listener after
     * place/break/explosion/piston/fade/... events; it is idempotent and order-tolerant.
     *
     * <p><b>1.1 quiescence guard.</b> The diff is only taken while this region is quiescent
     * ({@code RUNNING}, {@code accepted == applied}, empty queue). If a worker batch is still queued
     * or a resync is running, the StarMap lags the world: a final-world-vs-stale-map diff could see
     * "no change" for a place-then-break pair and silently lose the compensating edit. In that case
     * nothing is read or submitted and every position is returned in
     * {@link SyncOutcome#deferred} for the caller to keep pending. A submission the runtime rejects
     * (queue full fence / not ready) returns the toggled positions in
     * {@link SyncOutcome#rejected} for retry.</p>
     *
     * @return outcome listing accepted/no-change/deferred/rejected positions (never null)
     */
    public synchronized SyncOutcome syncWorldLocations(List<int[]> locations) {
        SyncOutcome out = new SyncOutcome();
        if (locations == null || locations.isEmpty()) {
            return out;
        }
        if (!quiescent()) {
            // Do not read world blocks, do not diff against a map that may lag queued work.
            out.deferred.addAll(locations);
            syncDeferredLocs += locations.size();
            return out;
        }
        java.util.LinkedHashSet<Long> seen = new java.util.LinkedHashSet<>();
        List<int[]> unique = new ArrayList<>();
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
            unique.add(loc);
        }
        Map<Long, BlockReadState> reads;
        if (!scheduler.isFolia()) {
            reads = new HashMap<>();
            for (int[] loc : unique) {
                long local = localOf(loc[0], loc[1], loc[2]);
                Material actual = world.getBlockAt(loc[0], loc[1], loc[2]).getType();
                reads.put(local, new BlockReadState(actual, desiredBarrierAt(loc[0], loc[1], loc[2], actual)));
            }
        } else {
            // Folia: every world read + desired classification runs on the region thread owning
            // that chunk (chunks in different regions are read concurrently). The map diff and
            // runtime submission stay on the global thread, exactly like the Paper path.
            Map<Long, List<int[]>> byChunk = new LinkedHashMap<>();
            for (int[] loc : unique) {
                byChunk.computeIfAbsent(chunkKey(loc[0] >> 4, loc[2] >> 4), k -> new ArrayList<>()).add(loc);
            }
            Map<Long, CompletableFuture<Map<Long, BlockReadState>>> tasks = new LinkedHashMap<>();
            for (Map.Entry<Long, List<int[]>> en : byChunk.entrySet()) {
                long ck = en.getKey();
                int cx = (int) (ck >> 32), cz = (int) ck;
                final List<int[]> chunkLocs = en.getValue();
                tasks.put(ck, scheduler.callAtRegionAsync(world, cx << 4, cz << 4,
                        () -> readChunkBlockStates(chunkLocs)));
            }
            reads = new HashMap<>();
            for (Map.Entry<Long, CompletableFuture<Map<Long, BlockReadState>>> en : tasks.entrySet()) {
                reads.putAll(SchedulerCompat.await(en.getValue(), REGION_CALL_TIMEOUT_MS, "event sync world read"));
            }
        }
        for (int[] loc : unique) {
            long local = localOf(loc[0], loc[1], loc[2]);
            BlockReadState state = reads.get(local);
            if (state == null) {
                throw new IllegalStateException("missing region read result for " + loc[0] + "," + loc[1] + "," + loc[2]);
            }
            if (map.isBarrier(local) == state.desiredBarrier) {
                // Same classification (e.g. PASSABLE -> another PASSABLE decoration, or a
                // BARRIER material swap): no engine change, no group update, no runtime batch.
                syncSameClassIgnored++;
                out.noChanges++;
            } else {
                syncToggles++;
                cs.add(state.desiredBarrier
                        ? EngineChange.barrier(loc[0] - originX, loc[1] - originY, loc[2] - originZ)
                        : EngineChange.passable(loc[0] - originX, loc[1] - originY, loc[2] - originZ));
                toggledLocs.add(loc);
            }
        }
        if (cs.isEmpty()) {
            if (perfTracker != null) {
                perfTracker.onRegionNoChanges(locations);
            }
            return out;
        }
        java.util.Set<Long> toggledWorldKeys = null;
        if (perfTracker != null) {
            toggledWorldKeys = new java.util.HashSet<>();
            for (EngineChange c : cs) {
                toggledWorldKeys.add(PlacementPerfTracker.key(c.x + originX, c.y + originY, c.z + originZ));
            }
        }
        StarbeamRuntime.SubmitResult sr = (perfTracker != null && perfTracker.enabled())
                ? runtime.submitChangesWithFuture(cs) : runtime.submitChanges(cs);
        if (perfTracker != null) {
            perfTracker.onRegionSync(locations, toggledWorldKeys, sr);
        }
        if (sr.status == StarbeamRuntime.SubmitStatus.ACCEPTED) {
            syncBatches++;
            out.accepted = 1;
            out.toggles = cs.size();
            if (cfg.logBatches) {
                plugin.getLogger().info("Queued event batch: locations=" + locations.size() + " toggles=" + cs.size()
                        + " acceptedRev=" + sr.revision + " " + runtime.statsLine());
            }
        } else {
            syncRejectedBatches++;
            // Only positions with an actual difference need retry; same-class positions already
            // match the map. The bridge keeps these pending until the region is quiescent and the
            // submission is accepted.
            out.rejected.addAll(toggledLocs);
            plugin.getLogger().warning("Event batch not accepted (positions kept for retry): "
                    + sr.status + " " + sr.cause + " " + runtime.statsLine()
                    + (sr.status == StarbeamRuntime.SubmitStatus.OVERLOADED
                    ? " | region fenced: run /starbeam reload or /starbeam region reload <id> to rescan the world; pending positions are kept until then"
                    : ""));
        }
        return out;
    }

    /** Folia helper: reads and classifies the given positions on the region thread owning their chunk. */
    private Map<Long, BlockReadState> readChunkBlockStates(List<int[]> chunkLocs) {
        Map<Long, BlockReadState> out = new LinkedHashMap<>();
        for (int[] loc : chunkLocs) {
            Material actual = world.getBlockAt(loc[0], loc[1], loc[2]).getType();
            out.put(localOf(loc[0], loc[1], loc[2]),
                    new BlockReadState(actual, desiredBarrierAt(loc[0], loc[1], loc[2], actual)));
        }
        return out;
    }

    // ------------------------------------------------------------------
    // queries / reports
    // ------------------------------------------------------------------
    public String statusLine() {
        if (world == null || engine == null) {
            return "Starbeam not ready (world missing or baseline failed)";
        }
        return "world=" + world.getName() + " origin=(" + originX + "," + originY + "," + originZ + ") "
                + "domain=" + cfg.domainSizeX + "x" + cfg.domainSizeY + "x" + cfg.domainSizeZ + " epoch=" + epoch + " " + (runtime == null ? "runtime=null" : runtime.statsLine())
                + " | engine: " + engineStatsForDisplay() + " scanMs=" + scanMillis
                + " lastBatchAt=" + Instant.ofEpochMilli(lastBatchAtMillis)
                + " | sync: events=" + syncEvents + " locations=" + syncLocations
                + " sameClassIgnored=" + syncSameClassIgnored + " toggles=" + syncToggles
                + " batches=" + syncBatches + " deferredLocs=" + syncDeferredLocs
                + " rejectedBatches=" + syncRejectedBatches
                + " quiescent=" + quiescent()
                + " | " + (oracles == null ? "oracle=off" : oracles.statsLine())
                + (island != null ? " " + island : "");
    }

    public List<String> groupLines(int limit) {
        List<String> out = new ArrayList<>();
        if (!ready()) {
            out.add("not running: " + (runtime == null ? "runtime=null" : runtime.statsLine()));
            return out;
        }
        if (runtime != null) runtime.pauseWorker();
        try {
        List<Integer> ids = new ArrayList<>(engine.groupIds());
        ids.sort((a, b) -> Integer.compare(engine.sizeOf(b), engine.sizeOf(a)));
        out.add("groups=" + ids.size() + " A=" + engine.aCount());
        int n = 0;
        for (int g : ids) {
            if (n++ >= limit) {
                out.add("... (" + (ids.size() - limit) + " more)");
                break;
            }
            // 1.1 is tree-free: a group is identified by its id and member list. The diagnostic
            // "sampleWorld" is simply the first member cell (not a root/anchor).
            int size = engine.sizeOf(g);
            long[] first = {-1L};
            engine.forEachMember(g, p -> {
                first[0] = p;
                return false;
            });
            String sample = "";
            if (first[0] >= 0) {
                int[] w = worldOf(first[0]);
                sample = " sampleWorld=(" + w[0] + "," + w[1] + "," + w[2] + ")";
            }
            out.add("g" + g + " " + (engine.isOpen(g) ? "OPEN" : "SEALED") + " size=" + size + sample);
        }
        return out;
        } finally {
            if (runtime != null) runtime.resumeWorker();
        }
    }

    public List<String> describePoint(int wx, int wy, int wz) {
        List<String> out = new ArrayList<>();
        if (runtime == null) {
            out.add("not ready (runtime not started)");
            return out;
        }
        long local = localOf(wx, wy, wz);
        if (local < 0) {
            out.add("(" + wx + "," + wy + "," + wz + ") is outside the " + cfg.domainSizeX + "x"
                    + cfg.domainSizeY + "x" + cfg.domainSizeZ + " domain");
            return out;
        }
        SealQueryResult q = runtime.tryCurrent(local);
        if (q instanceof SealQueryResult.Pending p) {
            out.add("query=Pending(" + p.reason() + ") observed=" + p.observedRevision() + " required="
                    + p.requiredRevision() + " epoch=" + p.epoch() + " runtime[" + runtime.statsLine() + "]");
            return out;
        }
        if (q instanceof SealQueryResult.Unavailable u) {
            out.add("query=Unavailable(" + u.reason() + ") observed=" + u.observedRevision() + " required="
                    + u.requiredRevision() + " epoch=" + u.epoch());
            return out;
        }
        SealQueryResult.Current c = (SealQueryResult.Current) q;
        out.add("query=Current(" + c.verdict() + (c.reason() == null ? "" : ",reason=" + c.reason()) + ") rev="
                + c.revision() + " epoch=" + c.epoch());
        out.add("world(" + wx + "," + wy + "," + wz + ") local=(" + BinaryStarMap.px(local) + ","
                + BinaryStarMap.py(local) + "," + BinaryStarMap.pz(local) + ") class="
                + (c.barrier() ? "BARRIER" : "PASSABLE") + " A=" + c.a() + " columnHitMask=" + c.columnMask()
                + " direc=" + maskString(c.columnMask()) + " allSixHit=" + c.allSixHit());
        if (c.a()) {
            // 1.1 is tree-free: no root/anchor to report. The point itself identifies the group.
            out.add("group=g" + c.groupId() + " " + c.verdict() + " size=" + c.groupSize());
        } else {
            int[] gs = c.groupsTouching();
            if (gs.length == 0) {
                out.add("groupsTouching=none (not adjacent to any A group)");
            } else {
                for (int g : gs) {
                    int size;
                    boolean open;
                    synchronized (engine) {
                        size = engine.sizeOf(g);
                        open = engine.isOpen(g);
                    }
                    out.add("groupsTouching g" + g + " " + (open ? "OPEN" : "SEALED") + " size=" + size);
                }
            }
        }
        return out;
    }

    private static String maskString(int hit) {
        String[] names = {"+X", "-X", "+Y", "-Y", "+Z", "-Z"};
        StringBuilder sb = new StringBuilder();
        for (int i = 0; i < 6; i++) {
            if ((hit & (1 << i)) != 0) {
                if (sb.length() > 0) sb.append(',');
                sb.append(names[i]);
            }
        }
        return sb.length() == 0 ? "-" : sb.toString();
    }

    public SealEngine.Verification audit() {
        if (!ready() || runtime == null) {
            SealEngine.Verification v = new SealEngine.Verification();
            v.fail("not ready: " + (runtime == null ? "runtime=null" : runtime.statsLine()));
            return v;
        }
        auditsInProgress++;
        runtime.pauseWorker();
        try {
            return engine.verify();
        } finally {
            runtime.resumeWorker();
            auditsInProgress--;
        }
    }

    public boolean auditDeep() {
        if (!ready() || runtime == null) return false;
        auditsInProgress++;
        runtime.pauseWorker();
        try {
            SealEngine.Verification v = engine.verify();
            if (!v.ok) {
                return false;
            }
            long[] cur = engine.currentPartition();
            long[] oracle = engine.oraclePartition();
            return java.util.Arrays.equals(cur, oracle);
        } finally {
            runtime.resumeWorker();
            auditsInProgress--;
        }
    }

    // ------------------------------------------------------------------
    // independent group archive
    // ------------------------------------------------------------------
    public File archiveFile() {
        return new File(new File(plugin.getDataFolder(), cfg.archiveDirectory), "latest.tsv");
    }

    // ------------------------------------------------------------------
    // binary StarMap archive (.sbm v2) - independent from the group archive
    // ------------------------------------------------------------------
    public static final String MAPPING_LABEL = "material-name-v1";

    public Path sbmFile() {
        return new File(plugin.getDataFolder(), cfg.sbmFile).toPath().toAbsolutePath().normalize();
    }

    /**
     * Stable fast-snapshot path: same directory as the region's .sbm file and the same base name
     * with a {@code .sbsnap} suffix. Single mode: {@code starmap/domain.sbm -> starmap/domain.sbsnap};
     * region mode: {@code starmap/regions/<regionId>/domain.sbm -> .../domain.sbsnap}. The region
     * id is already part of the directory, so the file is unique per region.
     */
    public static Path resolveFastSnapshotFile(JavaPlugin plugin, DomainConfig cfg) {
        Path sbm = new File(plugin.getDataFolder(), cfg.sbmFile).toPath().toAbsolutePath().normalize();
        String name = sbm.getFileName().toString();
        String snapName = name.endsWith(".sbm")
                ? name.substring(0, name.length() - ".sbm".length()) + ".sbsnap"
                : name + ".sbsnap";
        return sbm.resolveSibling(snapName);
    }

    public Path fastSnapshotFile() {
        return resolveFastSnapshotFile(plugin, cfg);
    }

    /**
     * Compressed archive path of the dual fast snapshot: same directory and base name as the hot
     * file plus {@code .gz} (for example {@code domain.sbsnap.gz}). It is read directly by
     * {@code SealEngine.readFastSnapshot} (gzip is detected by magic) when the hot file is missing
     * or unusable.
     */
    private static Path fastSnapshotArchiveSibling(Path raw) {
        return raw.resolveSibling(raw.getFileName().toString() + FastSnapshot.COMPRESSED_SUFFIX);
    }

    public static Path resolveFastSnapshotArchiveFile(JavaPlugin plugin, DomainConfig cfg) {
        return fastSnapshotArchiveSibling(resolveFastSnapshotFile(plugin, cfg));
    }

    public Path fastSnapshotArchiveFile() {
        return resolveFastSnapshotArchiveFile(plugin, cfg);
    }

    /** Every file the dual-save / atomic-write protocol may create for this region. */
    private static List<Path> fastSnapshotArtifacts(Path raw, Path archive) {
        String rn = raw.getFileName().toString();
        String an = archive.getFileName().toString();
        List<Path> out = new ArrayList<>();
        out.add(raw);
        out.add(raw.resolveSibling(rn + ".tmp"));
        out.add(raw.resolveSibling(rn + ".dual.tmp"));
        out.add(raw.resolveSibling(rn + ".dual.tmp.tmp"));
        out.add(archive);
        out.add(archive.resolveSibling(an + ".tmp"));
        out.add(archive.resolveSibling(an + ".dual.tmp"));
        out.add(archive.resolveSibling(an + ".dual.tmp.tmp"));
        out.add(archive.resolveSibling(an + ".bak"));
        return out;
    }

    /**
     * Best-effort removal of this region's hot fast snapshot, its compressed archive and every
     * atomic-write stage/backup file. Used by baseline rebuild invalidation and binding removal.
     */
    public static boolean deleteFastSnapshot(JavaPlugin plugin, DomainConfig cfg) {
        Path raw = resolveFastSnapshotFile(plugin, cfg);
        Path archive = fastSnapshotArchiveSibling(raw);
        boolean deleted = false;
        for (Path artifact : fastSnapshotArtifacts(raw, archive)) {
            try {
                deleted |= Files.deleteIfExists(artifact);
            } catch (IOException e) {
                plugin.getLogger().warning("could not delete fast snapshot artifact " + artifact + ": " + e);
            }
        }
        return deleted;
    }

    public boolean deleteFastSnapshot() {
        return deleteFastSnapshot(plugin, cfg);
    }

    private void invalidateFastSnapshot(String reason) {
        Path raw = fastSnapshotFile();
        Path archive = fastSnapshotArchiveFile();
        boolean any = false;
        for (Path artifact : fastSnapshotArtifacts(raw, archive)) {
            if (Files.exists(artifact)) {
                any = true;
                break;
            }
        }
        if (!any) {
            return;
        }
        boolean deleted = deleteFastSnapshot();
        if (deleted) {
            plugin.getLogger().info("fast snapshot invalidated (" + reason + "): " + raw + " + " + archive);
        }
    }

    private static byte[] sha256(String text) {
        try {
            MessageDigest md = MessageDigest.getInstance("SHA-256");
            return md.digest(text.getBytes(StandardCharsets.UTF_8));
        } catch (Exception e) {
            throw new IllegalStateException(e);
        }
    }

    private static byte[] shortHash(String text, int bytes) {
        byte[] full = sha256(text);
        return java.util.Arrays.copyOf(full, bytes);
    }

    private PolicyFingerprint fingerprint() {
        return new PolicyFingerprint(sha256(effectivePolicy()), sha256(MAPPING_LABEL));
    }

    private ArchiveMetadata sbmMetadata() {
        return ArchiveMetadata.builder()
                .sector(0, 0, 0)
                .revision(runtime.appliedRevision())
                .generation(epoch)
                .policyHash(sha256(effectivePolicy()))
                .mappingHash(sha256(MAPPING_LABEL))
                .worldOrigin(originX, originY, originZ)
                .worldKey(shortHash("world:" + cfg.world, 16))
                .writerSessionId(ProcessHandle.current().pid())
                .worldDurableToken(shortHash("world-token:" + cfg.world, 16))
                .worldDurableSequence(epoch)
                .writerBuildHash(sha256("starbeam-0.1.0"))
                .build();
    }

    /**
     * Pause the runtime worker for a snapshot capture and return the published state that is
     * consistent with the current engine contents.
     *
     * <p>{@code pauseWorker()} prevents new apply commands from starting, but a batch that was
     * already taken by the worker may still be applying. Phase 1 waits for such an in-flight apply
     * to release the engine monitor; phase 2 gives the worker a moment to publish its new applied
     * revision if an apply was in flight. When nothing is accepted-but-unapplied the published
     * state is returned immediately. Queued commands stay queued (the worker remains paused).</p>
     */
    private static StarbeamRuntime.PublishedState waitForPublishedAfterPause(StarbeamRuntime rt) {
        SealEngine eng = rt.engine();
        StarbeamRuntime.PublishedState pub = rt.published();
        if (pub != null && pub.engine() == eng && rt.acceptedRevision() == rt.appliedRevision()) {
            return pub;
        }
        long appliedBefore = rt.appliedRevision();
        synchronized (eng) {
            // Waits for an in-flight apply (which holds the engine monitor) to finish mutating.
        }
        StarbeamRuntime.PublishedState last = rt.published();
        for (int i = 0; i < 100; i++) {
            last = rt.published();
            boolean consistent = last != null && last.engine() == eng
                    && last.revision() == rt.appliedRevision()
                    && rt.status() == StarbeamRuntime.Status.RUNNING;
            if (consistent && rt.appliedRevision() != appliedBefore) {
                return last; // an in-flight apply finished and published its revision
            }
            if (consistent && i >= 2) {
                return last; // no in-flight apply: the outstanding work is queued behind the pause
            }
            try {
                Thread.sleep(1L);
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                break;
            }
        }
        return last != null ? last : rt.published();
    }

    /**
     * Non-destructive fast-snapshot save (save-only lifecycle path; does not unload or mutate the
     * engine). Pauses the runtime with the reference-counted internal pause so a user pause is
     * never cleared, captures a consistent engine/revision/epoch from
     * {@link StarbeamRuntime#published()}, writes the self-contained {@code .sbsnap} atomically and
     * resumes the worker in {@code finally}. While paused, new edits accepted by the runtime queue
     * are not applied; they run after the pause is released. On failure the worker is still
     * resumed, the region stays loaded and any previous snapshot file is left untouched (the engine
     * writes temp+rename). Returns the save duration, bytes and captured revision/epoch.
     *
     * <p><b>Hot-only primitive.</b> This writes only the raw {@code .sbsnap}; it does not touch an
     * existing {@code .sbsnap.gz}. For the default dual checkpoint (hot + compressed archive in the
     * same pause window) use {@link #saveFastSnapshotDual()}.</p>
     */
    public synchronized FastSaveResult saveFastSnapshot() {
        Path target = fastSnapshotFile();
        long t0 = System.nanoTime();
        StarbeamRuntime rt = runtime;
        if (rt == null || engine == null || !ready()) {
            long ms = (System.nanoTime() - t0) / 1_000_000L;
            lastSaveMillis = ms;
            String reason = "not running: " + (rt == null ? "runtime=null" : rt.statsLine());
            lastSaveBytes = -1L;
            return FastSaveResult.failure(target, ms, reason);
        }
        boolean paused = false;
        try {
            rt.pauseWorker();
            paused = true;
            Runnable pauseHook = fastSnapshotPauseHook;
            if (pauseHook != null) {
                pauseHook.run();
            }
            StarbeamRuntime.PublishedState pub = waitForPublishedAfterPause(rt);
            if (pub == null || pub.engine() == null) {
                throw new IOException("no published engine state to snapshot");
            }
            if (pub.engine() != rt.engine() || rt.status() != StarbeamRuntime.Status.RUNNING) {
                throw new IOException("runtime state changed during snapshot pause (" + rt.statsLine() + ")");
            }
            SealEngine snapEngine = pub.engine();
            long revision = pub.revision();
            long snapEpoch = Math.max(epoch, pub.epoch());
            if (snapEpoch > epoch) {
                epoch = snapEpoch;
            }
            FastSnapshot.Meta meta = new FastSnapshot.Meta();
            meta.world = cfg.world;
            meta.originX = originX;
            meta.originY = originY;
            meta.originZ = originZ;
            meta.sizeX = cfg.domainSizeX;
            meta.sizeY = cfg.domainSizeY;
            meta.sizeZ = cfg.domainSizeZ;
            meta.revision = revision;
            meta.epoch = snapEpoch;
            meta.policy = pub.policyVersion() == null ? effectivePolicy() : pub.policyVersion();
            meta.island = island == null ? "-" : island.toString();
            snapEngine.exportFastSnapshot(target, meta);
            long bytes = Files.isRegularFile(target) ? Files.size(target) : -1L;
            long ms = (System.nanoTime() - t0) / 1_000_000L;
            lastSaveMillis = ms;
            lastSaveBytes = bytes;
            return new FastSaveResult(true, ms, bytes, revision, snapEpoch, target.toString(), null);
        } catch (Throwable t) {
            // Atomic export leaves the previous snapshot intact on failure; clean the temp sibling.
            try {
                Files.deleteIfExists(target.resolveSibling(target.getFileName().toString() + ".tmp"));
            } catch (Throwable ignored) {
            }
            long ms = (System.nanoTime() - t0) / 1_000_000L;
            lastSaveMillis = ms;
            lastSaveBytes = -1L;
            plugin.getLogger().warning("fast snapshot save failed (" + target + "): " + t);
            return FastSaveResult.failure(target, ms, t.getClass().getSimpleName() + ": " + t.getMessage());
        } finally {
            if (paused) {
                rt.resumeWorker();
            }
        }
    }

    /**
     * Non-destructive <b>dual</b> fast-snapshot save: in one runtime pause window it exports the
     * hot raw {@code .sbsnap} and gzip-compresses it to {@code .sbsnap.gz}, then resumes the worker
     * in {@code finally}. The engine/map are not mutated and the region stays loaded; a user pause
     * is preserved (reference-counted internal pause). New edits accepted by the runtime stay
     * queued while paused and run after resume. The captured engine/revision/epoch come from
     * {@link StarbeamRuntime#published()} exactly like {@link #saveFastSnapshot()}.
     *
     * <p>Both files are staged and promoted transactionally: hot export and gzip run on staging
     * files, the previous archive is moved aside as a backup and restored if publication fails, so
     * a failed dual save leaves both previous files in place. Stage/temp/backup files are cleaned
     * up on every path. Returns raw/archive sizes and timings via {@link DualSaveResult}.</p>
     */
    public synchronized DualSaveResult saveFastSnapshotDual() {
        Path raw = fastSnapshotFile();
        Path archive = fastSnapshotArchiveFile();
        long t0 = System.nanoTime();
        StarbeamRuntime rt = runtime;
        if (rt == null || engine == null || !ready()) {
            long ms = (System.nanoTime() - t0) / 1_000_000L;
            lastSaveMillis = ms;
            lastSaveBytes = -1L;
            lastArchiveBytes = -1L;
            lastArchiveMillis = -1L;
            String reason = "not running: " + (rt == null ? "runtime=null" : rt.statsLine());
            return DualSaveResult.failure(raw, archive, ms, reason);
        }
        String rawName = raw.getFileName().toString();
        String archiveName = archive.getFileName().toString();
        Path rawStage = raw.resolveSibling(rawName + ".dual.tmp");
        Path rawStageTmp = raw.resolveSibling(rawName + ".dual.tmp.tmp");
        Path archiveStage = archive.resolveSibling(archiveName + ".dual.tmp");
        Path archiveStageTmp = archive.resolveSibling(archiveName + ".dual.tmp.tmp");
        Path archiveBackup = archive.resolveSibling(archiveName + ".bak");
        long rawMillis = 0L;
        long archiveMillis = 0L;
        long rawBytes = -1L;
        long archiveBytes = -1L;
        boolean paused = false;
        try {
            // Fail before touching anything when a target is not a regular file (for example a
            // directory injected to simulate an I/O failure): old raw/archive stay intact.
            if (Files.exists(raw) && !Files.isRegularFile(raw)) {
                throw new IOException("fast snapshot target is not a regular file: " + raw);
            }
            if (Files.exists(archive) && !Files.isRegularFile(archive)) {
                throw new IOException("fast snapshot archive target is not a regular file: " + archive);
            }
            deleteQuietly(rawStage);
            deleteQuietly(rawStageTmp);
            deleteQuietly(archiveStage);
            deleteQuietly(archiveStageTmp);
            if (Files.exists(archiveBackup)) {
                // Recover a backup left by an interrupted earlier save, or drop it if the archive
                // was published successfully before the interruption.
                if (!Files.exists(archive)) {
                    Files.move(archiveBackup, archive, StandardCopyOption.REPLACE_EXISTING);
                } else {
                    Files.delete(archiveBackup);
                }
            }

            rt.pauseWorker();
            paused = true;
            Runnable pauseHook = fastSnapshotPauseHook;
            if (pauseHook != null) {
                pauseHook.run();
            }
            StarbeamRuntime.PublishedState pub = waitForPublishedAfterPause(rt);
            if (pub == null || pub.engine() == null) {
                throw new IOException("no published engine state to snapshot");
            }
            if (pub.engine() != rt.engine() || rt.status() != StarbeamRuntime.Status.RUNNING) {
                throw new IOException("runtime state changed during snapshot pause (" + rt.statsLine() + ")");
            }
            SealEngine snapEngine = pub.engine();
            long revision = pub.revision();
            long snapEpoch = Math.max(epoch, pub.epoch());
            if (snapEpoch > epoch) {
                epoch = snapEpoch;
            }
            FastSnapshot.Meta meta = new FastSnapshot.Meta();
            meta.world = cfg.world;
            meta.originX = originX;
            meta.originY = originY;
            meta.originZ = originZ;
            meta.sizeX = cfg.domainSizeX;
            meta.sizeY = cfg.domainSizeY;
            meta.sizeZ = cfg.domainSizeZ;
            meta.revision = revision;
            meta.epoch = snapEpoch;
            meta.policy = pub.policyVersion() == null ? effectivePolicy() : pub.policyVersion();
            meta.island = island == null ? "-" : island.toString();

            long tRaw0 = System.nanoTime();
            snapEngine.exportFastSnapshot(rawStage, meta);
            rawMillis = (System.nanoTime() - tRaw0) / 1_000_000L;
            rawBytes = Files.size(rawStage);

            long tGz0 = System.nanoTime();
            FastSnapshot.gzipFile(rawStage, archiveStage);
            archiveMillis = (System.nanoTime() - tGz0) / 1_000_000L;
            archiveBytes = Files.size(archiveStage);

            // Publish: old archive -> backup, staged archive -> archive, staged raw -> raw.
            // Any failure restores the old archive and removes a partially published new archive;
            // the old raw is not touched until the last step.
            boolean hadArchive = Files.exists(archive);
            if (hadArchive) {
                Files.move(archive, archiveBackup, StandardCopyOption.REPLACE_EXISTING);
            }
            try {
                moveReplace(archiveStage, archive);
                moveReplace(rawStage, raw);
            } catch (Throwable promoteError) {
                deleteQuietly(archiveStage);
                try {
                    if (Files.exists(archive)) {
                        Files.deleteIfExists(archive);
                    }
                } catch (Throwable ignored) {
                }
                if (hadArchive) {
                    try {
                        Files.move(archiveBackup, archive, StandardCopyOption.REPLACE_EXISTING);
                    } catch (Throwable restoreError) {
                        promoteError.addSuppressed(restoreError);
                    }
                }
                throw promoteError;
            }
            if (hadArchive) {
                deleteQuietly(archiveBackup);
            }
            rawBytes = Files.size(raw);
            archiveBytes = Files.size(archive);
            long ms = (System.nanoTime() - t0) / 1_000_000L;
            lastSaveMillis = ms;
            lastSaveBytes = rawBytes;
            lastArchiveMillis = archiveMillis;
            lastArchiveBytes = archiveBytes;
            return new DualSaveResult(true, ms, rawMillis, archiveMillis, rawBytes, archiveBytes,
                    revision, snapEpoch, raw.toString(), archive.toString(), null);
        } catch (Throwable t) {
            deleteQuietly(rawStage);
            deleteQuietly(rawStageTmp);
            deleteQuietly(archiveStage);
            deleteQuietly(archiveStageTmp);
            // Safety net: restore a backup left behind if promotion/rollback was interrupted.
            try {
                if (Files.exists(archiveBackup)) {
                    if (!Files.exists(archive)) {
                        Files.move(archiveBackup, archive, StandardCopyOption.REPLACE_EXISTING);
                    } else {
                        Files.deleteIfExists(archiveBackup);
                    }
                }
            } catch (Throwable ignored) {
            }
            long ms = (System.nanoTime() - t0) / 1_000_000L;
            lastSaveMillis = ms;
            lastSaveBytes = -1L;
            lastArchiveBytes = -1L;
            lastArchiveMillis = archiveMillis > 0L ? archiveMillis : -1L;
            plugin.getLogger().warning("dual fast snapshot save failed (" + raw + " / " + archive + "): " + t);
            return DualSaveResult.failure(raw, archive, ms,
                    t.getClass().getSimpleName() + ": " + t.getMessage());
        } finally {
            if (paused) {
                rt.resumeWorker();
            }
        }
    }

    private static void deleteQuietly(Path path) {
        try {
            if (path != null) {
                Files.deleteIfExists(path);
            }
        } catch (Throwable ignored) {
        }
    }

    private static void moveReplace(Path from, Path to) throws IOException {
        try {
            Files.move(from, to, StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE);
        } catch (AtomicMoveNotSupportedException e) {
            Files.move(from, to, StandardCopyOption.REPLACE_EXISTING);
        }
    }

    public synchronized String saveSbm() throws IOException {
        if (runtime == null || !ready()) {
            return "not running: " + (runtime == null ? "runtime=null" : runtime.statsLine());
        }
        runtime.pauseWorker();
        try {
            Path target = sbmFile();
            if (target.getParent() != null) {
                Files.createDirectories(target.getParent());
            }
            ArchiveMetadata meta = sbmMetadata();
            SaveOptions opts = cfg.sbmDeflate ? SaveOptions.deflate() : SaveOptions.rawOnly();
            ArchiveWriteResult res = SbmV2Writer.write(target, engine.map(), meta, opts);
            ArchiveMetadata written = res.metadata();
            return "sbm v2 saved: bytes=" + res.bytesWritten() + " revision=" + written.revision()
                    + " generation=" + written.generation() + " mixedPages=" + written.mixedPageCount()
                    + " file=" + res.target();
        } finally {
            runtime.resumeWorker();
        }
    }

    public synchronized String verifySbm() throws IOException {
        Path target = sbmFile();
        if (!Files.isRegularFile(target)) {
            return "no .sbm archive at " + target;
        }
        LoadedSector sector;
        try {
            sector = SbmV2Reader.read(target, fingerprint(), LoadOptions.defaults());
        } catch (Throwable t) {
            return "sbm load rejected: " + t;
        }
        if (runtime == null || engine == null) {
            return "runtime not started; archive parsed OK (revision=" + sector.metadata().revision() + ")";
        }
        ArchiveMetadata m = sector.metadata();
        if (m.generation() != epoch) {
            return "archive generation " + m.generation() + " != current epoch " + epoch;
        }
        if (m.worldOriginX() != originX || m.worldOriginY() != originY || m.worldOriginZ() != originZ) {
            return "archive world origin mismatch";
        }
        if (m.revision() != runtime.appliedRevision()) {
            return "archive revision " + m.revision() + " != applied revision " + runtime.appliedRevision();
        }
        if (!sameMap(sector.map(), engine.map())) {
            return "archive content differs from current StarMap (stale archive)";
        }
        return "sbm archive matches current engine: revision=" + m.revision() + " generation=" + m.generation()
                + " mixedPages=" + m.mixedPageCount();
    }

    private static boolean sameMap(BinaryStarMap a, BinaryStarMap b) {
        byte[] sa = a.copyPageStates();
        byte[] sb = b.copyPageStates();
        if (!java.util.Arrays.equals(sa, sb)) {
            return false;
        }
        for (int i = 0; i < sa.length; i++) {
            if (sa[i] == BinaryStarMap.MIXED) {
                long[] wa = a.mixedWordsReadOnly(i);
                long[] wb = b.mixedWordsReadOnly(i);
                if (wa == null || wb == null || !java.util.Arrays.equals(wa, wb)) {
                    return false;
                }
            }
        }
        return true;
    }

    public synchronized String loadSbm() throws IOException {
        if (takeoverActive()) {
            return "sbm load disabled while takeover oracle active; request a fresh world scan with /starbeam reload or unload/load the region";
        }
        Path target = sbmFile();
        if (!Files.isRegularFile(target)) {
            return "no .sbm archive at " + target;
        }
        LoadedSector sector;
        try {
            sector = SbmV2Reader.read(target, fingerprint(), LoadOptions.defaults());
        } catch (Throwable t) {
            return "sbm load rejected (fail-closed, current baseline untouched): " + t;
        }
        ArchiveMetadata m = sector.metadata();
        if (!java.util.Arrays.equals(m.worldKey(), shortHash("world:" + cfg.world, 16))) {
            return "sbm world key mismatch";
        }
        if (m.worldOriginX() != originX || m.worldOriginY() != originY || m.worldOriginZ() != originZ) {
            return "sbm world origin mismatch";
        }
        if (m.sizeX() != cfg.domainSizeX || m.sizeY() != cfg.domainSizeY || m.sizeZ() != cfg.domainSizeZ) {
            return "sbm domain size mismatch: archive " + m.sizeX() + "x" + m.sizeY() + "x" + m.sizeZ()
                    + " vs config " + cfg.domainSizeX + "x" + cfg.domainSizeY + "x" + cfg.domainSizeZ;
        }
        if (runtime == null) {
            return "runtime not started";
        }
        // Install exactly like a full baseline resync: new epoch/policy state, PENDING during switch.
        SealEngine loaded = new SealEngine(sector.map());
        loaded.rebuildIndexFromMap();
        long newEpoch = Math.max(epoch + 1, m.generation() + 1);
        long rev = runtime.resync(loaded, newEpoch, effectivePolicy(), 10000);
        if (rev < 0) {
            return "sbm load resync failed; current runtime " + runtime.statsLine();
        }
        synchronized (engine) {
            engine = loaded;
            map = sector.map();
            epoch = newEpoch;
        }
        // Re-stamp the archive with the new epoch/runtime revision so a following sbm-verify matches.
        String restamped;
        try {
            restamped = saveSbm();
        } catch (Throwable t) {
            restamped = "warning: could not restamp .sbm: " + t;
        }
        // Keep the dual fast snapshot aligned with the state just installed from .sbm.
        try {
            DualSaveResult snapped = saveFastSnapshotDual();
            if (!snapped.saved()) {
                plugin.getLogger().warning("sbm loaded but dual fast snapshot refresh failed: " + snapped.describe());
                // Do not leave an older fast snapshot that would shadow the state just loaded.
                deleteFastSnapshot();
            }
        } catch (Throwable t) {
            plugin.getLogger().warning("sbm loaded but dual fast snapshot refresh failed: " + t);
        }
        return "sbm loaded: revision=" + m.revision() + " generation=" + m.generation() + " A=" + loaded.aCount()
                + " groups=" + loaded.activeGroups() + " runtimeRev=" + rev + " epoch=" + newEpoch
                + " | " + restamped;
    }

    public synchronized String sbmInfo() {
        Path target = sbmFile();
        if (!Files.isRegularFile(target)) {
            return "no .sbm archive at " + target;
        }
        try {
            LoadedSector sector = SbmV2Reader.read(target, fingerprint(), LoadOptions.defaults());
            ArchiveMetadata m = sector.metadata();
            return "sbm: bytes=" + m.totalFileBytes() + " revision=" + m.revision() + " generation=" + m.generation()
                    + " mixedPages=" + m.mixedPageCount() + " requiredFeatures=" + m.requiredFeatures();
        } catch (Throwable t) {
            return "sbm unreadable: " + t;
        }
    }

    public synchronized String saveArchive() throws IOException {
        if (runtime == null || !ready()) {
            return "not running: " + (runtime == null ? "runtime=null" : runtime.statsLine());
        }
        runtime.pauseWorker();
        try {
            // B-boundary material lookup: inline on Paper; preloaded via region-thread reads on Folia.
            return writeArchive(GroupArchive.export(engine, archiveMaterialLookup()));
        } finally {
            runtime.resumeWorker();
        }
    }

    /**
     * World-read-free group archive for Folia's shutdown path. Folia halts its region scheduler and
     * clears regionized world data before calling {@code onDisable}, so no world access is possible
     * there. This writes the full groups/pages/edges archive without the optional B material names;
     * normally the pre-shutdown hook has already saved the full archive while the plugin was enabled.
     */
    public synchronized String saveArchiveWithoutWorld() throws IOException {
        if (runtime == null || !ready()) {
            return "not running: " + (runtime == null ? "runtime=null" : runtime.statsLine());
        }
        runtime.pauseWorker();
        try {
            return writeArchive(GroupArchive.export(engine, null));
        } finally {
            runtime.resumeWorker();
        }
    }

    private String writeArchive(GroupArchive.Archive ar) throws IOException {
        ar.world = cfg.world;
        ar.originX = originX;
        ar.originY = originY;
        ar.originZ = originZ;
        // 1.1 archive v2 records the domain extents so load/verify can reject a mismatched baseline.
        ar.sizeX = cfg.domainSizeX;
        ar.sizeY = cfg.domainSizeY;
        ar.sizeZ = cfg.domainSizeZ;
        long pubRev = runtime.appliedRevision();
        ar.revision = pubRev;
        ar.epoch = epoch;
        ar.policyVersion = effectivePolicy();
        ar.island = island == null ? "-" : island.toString();
        String text = GroupArchive.format(ar);
        File dir = archiveFile().getParentFile();
        if (!dir.isDirectory() && !dir.mkdirs()) {
            throw new IOException("cannot create archive directory " + dir);
        }
        Files.writeString(archiveFile().toPath(), text, StandardCharsets.UTF_8);
        File versioned = new File(dir, "groups-rev" + pubRev + ".tsv");
        Files.writeString(versioned.toPath(), text, StandardCharsets.UTF_8);
        return "group archive saved: groups=" + ar.groups.size() + " revision=" + pubRev
                + " file=" + archiveFile().getPath();
    }

    /** True once the pre-shutdown hook saved this region's archives while the plugin was enabled. */
    private volatile boolean archivedForShutdown;

    public boolean archivedForShutdown() {
        return archivedForShutdown;
    }

    public void setArchivedForShutdown(boolean value) {
        this.archivedForShutdown = value;
    }

    /**
     * B-boundary material lookup for {@link GroupArchive#export}. On Paper the lookup reads inline
     * on the main thread (unchanged). On Folia boundary cells are collected first, their material
     * names are read on the region thread owning each chunk, and the engine export only consults
     * the preloaded immutable map - no world access from the global thread.
     */
    private GroupArchive.BTypeLookup archiveMaterialLookup() {
        if (!scheduler.isFolia()) {
            return local -> {
                int[] w = worldOf(local);
                if (!world.isChunkLoaded(w[0] >> 4, w[2] >> 4)) {
                    world.getChunkAt(w[0] >> 4, w[2] >> 4);
                }
                return world.getBlockAt(w[0], w[1], w[2]).getType().name();
            };
        }
        LinkedHashSet<Long> locals = new LinkedHashSet<>();
        synchronized (engine) {
            for (int g : engine.groupIds()) {
                SealEngine.Boundary b = engine.boundaryOf(g);
                if (b != null && b.cells != null) {
                    for (long p : b.cells) {
                        locals.add(p);
                    }
                }
            }
        }
        // RegionScheduler.run is plugin-gated on Folia, so during onDisable (plugin already marked
        // disabled) it throws IllegalPluginAccessException. The chunk-load callback path is not
        // plugin-gated and completes on the region thread that loads the chunk, which keeps
        // shutdown archive saving functional with the same B-boundary material data as Paper.
        Map<Long, String> names = plugin.isEnabled()
                ? readMaterialNames(new ArrayList<>(locals))
                : readMaterialNamesViaChunkLoad(new ArrayList<>(locals));
        return local -> names.getOrDefault(local, "-");
    }

    /** Folia helper: reads material names for local positions on their owning region threads. */
    private Map<Long, String> readMaterialNames(List<Long> locals) {
        Map<Long, String> out = new HashMap<>();
        Map<Long, List<Long>> byChunk = new LinkedHashMap<>();
        for (long local : locals) {
            int[] w = worldOf(local);
            byChunk.computeIfAbsent(chunkKey(w[0] >> 4, w[2] >> 4), k -> new ArrayList<>()).add(local);
        }
        Map<Long, CompletableFuture<Map<Long, String>>> tasks = new LinkedHashMap<>();
        for (Map.Entry<Long, List<Long>> en : byChunk.entrySet()) {
            long ck = en.getKey();
            int cx = (int) (ck >> 32), cz = (int) ck;
            final List<Long> chunkLocals = en.getValue();
            tasks.put(ck, scheduler.callAtRegionAsync(world, cx << 4, cz << 4, () -> {
                Map<Long, String> names = new HashMap<>();
                for (long local : chunkLocals) {
                    int[] w = worldOf(local);
                    names.put(local, world.getBlockAt(w[0], w[1], w[2]).getType().name());
                }
                return names;
            }));
        }
        for (Map.Entry<Long, CompletableFuture<Map<Long, String>>> en : tasks.entrySet()) {
            out.putAll(SchedulerCompat.await(en.getValue(), REGION_CALL_TIMEOUT_MS, "archive material read"));
        }
        return out;
    }

    /**
     * Shutdown-safe Folia variant of {@link #readMaterialNames}: awaits async chunk loads and reads
     * the boundary materials inside the chunk-load completion callback (region thread), without
     * scheduling through the plugin-gated {@code RegionScheduler}.
     */
    private Map<Long, String> readMaterialNamesViaChunkLoad(List<Long> locals) {
        Map<Long, String> out = new HashMap<>();
        Map<Long, List<Long>> byChunk = new LinkedHashMap<>();
        for (long local : locals) {
            int[] w = worldOf(local);
            byChunk.computeIfAbsent(chunkKey(w[0] >> 4, w[2] >> 4), k -> new ArrayList<>()).add(local);
        }
        Map<Long, CompletableFuture<Map<Long, String>>> tasks = new LinkedHashMap<>();
        for (Map.Entry<Long, List<Long>> en : byChunk.entrySet()) {
            long ck = en.getKey();
            int cx = (int) (ck >> 32), cz = (int) ck;
            final List<Long> chunkLocals = en.getValue();
            tasks.put(ck, scheduler.callAfterChunkLoadAsync(world, cx << 4, cz << 4, chunk -> {
                Map<Long, String> names = new HashMap<>();
                for (long local : chunkLocals) {
                    int[] w = worldOf(local);
                    names.put(local, chunk.getBlock(w[0] & 15, w[1], w[2] & 15).getType().name());
                }
                return names;
            }));
        }
        for (Map.Entry<Long, CompletableFuture<Map<Long, String>>> en : tasks.entrySet()) {
            out.putAll(SchedulerCompat.await(en.getValue(), REGION_CALL_TIMEOUT_MS, "shutdown archive material read"));
        }
        return out;
    }

    public synchronized String checkArchive() throws IOException {
        File f = archiveFile();
        if (!f.isFile()) {
            return "no group archive at " + f;
        }
        GroupArchive.Archive ar;
        try {
            ar = GroupArchive.parse(Files.readString(f.toPath(), StandardCharsets.UTF_8));
        } catch (IllegalArgumentException e) {
            // 1.0 group archives are v1 tree archives (armDir/root/anchor); 1.1 reads only v2.
            // Fail closed with an actionable message instead of letting the parse error escape.
            return "archive rejected (1.1 reads only v2 group archives; a 1.0 v1 tree archive must be "
                    + "rebuilt/saved fresh): " + e.getMessage();
        }
        if (!ar.world.equals(cfg.world)) {
            return "archive world " + ar.world + " != " + cfg.world;
        }
        if (ar.sizeX > 0 && (ar.sizeX != cfg.domainSizeX || ar.sizeY != cfg.domainSizeY || ar.sizeZ != cfg.domainSizeZ)) {
            return "archive domain " + ar.sizeX + "x" + ar.sizeY + "x" + ar.sizeZ
                    + " != config " + cfg.domainSizeX + "x" + cfg.domainSizeY + "x" + cfg.domainSizeZ;
        }
        if (ar.epoch > 0 && ar.epoch != epoch) {
            return "archive epoch " + ar.epoch + " != current epoch " + epoch;
        }
        if (ar.policyVersion != null && !ar.policyVersion.equals("-")
                && !ar.policyVersion.equals(effectivePolicy())) {
            return "archive policy " + ar.policyVersion + " != " + effectivePolicy();
        }
        if (runtime == null) {
            return "runtime not started";
        }
        runtime.pauseWorker();
        try {
            GroupArchive.verifyAgainst(engine, ar);
            return "archive matches current engine: groups=" + ar.groups.size() + " revision=" + ar.revision;
        } catch (IllegalArgumentException e) {
            return "archive mismatch: " + e.getMessage();
        } finally {
            runtime.resumeWorker();
        }
    }

    public synchronized String loadArchive() throws IOException {
        if (takeoverActive()) {
            return "group archive load disabled while takeover oracle active; request a fresh world scan with /starbeam reload or unload/load the region";
        }
        File f = archiveFile();
        if (!f.isFile()) {
            return "no group archive at " + f;
        }
        GroupArchive.Archive ar;
        try {
            ar = GroupArchive.parse(Files.readString(f.toPath(), StandardCharsets.UTF_8));
        } catch (IllegalArgumentException e) {
            // Fail closed: never partially load a 1.0 v1 tree archive; keep the current baseline.
            return "archive load rejected (1.1 reads only v2 group archives; a 1.0 v1 tree archive must "
                    + "be rebuilt/saved fresh): " + e.getMessage();
        }
        if (!ar.world.equals(cfg.world)) {
            return "archive world " + ar.world + " != " + cfg.world;
        }
        if (ar.sizeX > 0 && (ar.sizeX != cfg.domainSizeX || ar.sizeY != cfg.domainSizeY || ar.sizeZ != cfg.domainSizeZ)) {
            return "archive domain " + ar.sizeX + "x" + ar.sizeY + "x" + ar.sizeZ
                    + " != config " + cfg.domainSizeX + "x" + cfg.domainSizeY + "x" + cfg.domainSizeZ;
        }
        if (runtime == null) {
            return "runtime not started";
        }
        if (runtime.status() != StarbeamRuntime.Status.RUNNING) {
            return "runtime not running: " + runtime.statsLine();
        }
            runtime.pauseWorker();
            try {
                GroupArchive.loadInto(engine, ar);
                // Explicit resync is processed by the worker even while paused; keep the internal
                // pause held until the archive state is installed, then resume exactly once in
                // finally (reference-counted: a user pause is never cleared).
                long rev = runtime.resync(engine, epoch, effectivePolicy(), 5000);
                // Keep the dual fast snapshot aligned with the archive state just installed.
                try {
                    DualSaveResult snapped = saveFastSnapshotDual();
                    if (!snapped.saved()) {
                        plugin.getLogger().warning("archive loaded but dual fast snapshot refresh failed: " + snapped.describe());
                        // Do not leave an older fast snapshot that would shadow the loaded archive.
                        deleteFastSnapshot();
                    }
                } catch (Throwable t) {
                    plugin.getLogger().warning("archive loaded but dual fast snapshot refresh failed: " + t);
                }
                return "archive loaded: groups=" + ar.groups.size() + " revision=" + ar.revision
                        + " runtimeRev=" + rev + " engine " + engine.statsLine();
            } catch (IllegalArgumentException e) {
                return "archive load rejected (baseline mismatch?): " + e.getMessage();
            } finally {
                runtime.resumeWorker();
            }
    }

    // ------------------------------------------------------------------
    // Glass-house interior audit (independent flood fill vs A groups)
    // ------------------------------------------------------------------
    public static final class GlassAudit {
        public boolean foundGlass;
        public boolean fullyEnclosed;
        public int glassBlocks;
        public int[] glassMin = new int[]{0, 0, 0};
        public int[] glassMax = new int[]{0, 0, 0};
        public int enclosedPassable;
        public int enclosedAir;
        public int enclosedOther;
        public int enclosedA;
        public int enclosedGhostAir;
        public int enclosedGhostOther;
        public int bboxPassable;
        public int bboxA;
        public int bboxNonA;
        public int bboxNonAAir;
        public int bboxNonAOther;
        public int aInBbox;
        public int aNotEnclosed;
        public final List<int[]> ghostAir = new ArrayList<>();
        public final List<int[]> nonAAirInBbox = new ArrayList<>();
        public final List<int[]> aNotEnclosedSamples = new ArrayList<>();
        public final List<String> groupSummary = new ArrayList<>();
        public final List<String> lines = new ArrayList<>();
    }

    /**
     * Verifies a glass structure around a world point. Two independent views are compared:
     *  (1) flood fill from the boundary of an expanded glass bounding box through PASSABLE cells
     *      (barrier = configured barrier material, e.g. GLASS in barrier-list mode) -> cells not
     *      reached are "geometrically enclosed" air;
     *  (2) the engine's star-closed A set (per group).
     * Any enclosed PASSABLE cell that is not A is reported as ghost air (usually a semantics bug,
     * because a fully enclosed cell should be star-closed); any non-A air inside the glass
     * bounding box is listed as a gap/open-structure candidate. A cells inside the box that are
     * not flood-enclosed are also listed (line-of-sight star closure vs full physical enclosure).
     */
    public synchronized GlassAudit auditGlassEnclosure(int cx, int cy, int cz, int radius) {
        GlassAudit out = new GlassAudit();
        if (!ready()) {
            out.lines.add("not ready: " + (runtime == null ? "runtime=null" : "status=" + runtime.status()));
            return out;
        }
        int r = Math.max(4, Math.min(64, radius));
        int x0 = Math.max(originX, cx - r), x1 = Math.min(originX + cfg.domainSizeX - 1, cx + r);
        int y0 = Math.max(originY, cy - r), y1 = Math.min(originY + cfg.domainSizeY - 1, cy + r);
        int z0 = Math.max(originZ, cz - r), z1 = Math.min(originZ + cfg.domainSizeZ - 1, cz + r);
        int dx = x1 - x0 + 1, dy = y1 - y0 + 1, dz = z1 - z0 + 1;
        Material[] mats = new Material[dx * dy * dz];
        Map<Long, ChunkSnapshot> snapshots = loadChunkSnapshots(x0 >> 4, x1 >> 4, z0 >> 4, z1 >> 4);
        for (int chunkX = (x0 >> 4); chunkX <= (x1 >> 4); chunkX++) {
            for (int chunkZ = (z0 >> 4); chunkZ <= (z1 >> 4); chunkZ++) {
                ChunkSnapshot snap = snapshots.get(chunkKey(chunkX, chunkZ));
                if (snap == null) {
                    throw new IllegalStateException("missing chunk snapshot for glass audit chunk "
                            + chunkX + "," + chunkZ);
                }
                for (int x = Math.max(x0, chunkX << 4); x <= Math.min(x1, (chunkX << 4) + 15); x++) {
                    for (int z = Math.max(z0, chunkZ << 4); z <= Math.min(z1, (chunkZ << 4) + 15); z++) {
                        int base = (((z - z0) * dy) * dx) + (x - x0);
                        for (int y = y0; y <= y1; y++) {
                            mats[base + (y - y0) * dx] = snap.getBlockType(x & 15, y, z & 15);
                        }
                    }
                }
            }
        }
        final int gx0 = x0, gy0 = y0, gz0 = z0;
        int gMinX = Integer.MAX_VALUE, gMinY = Integer.MAX_VALUE, gMinZ = Integer.MAX_VALUE;
        int gMaxX = Integer.MIN_VALUE, gMaxY = Integer.MIN_VALUE, gMaxZ = Integer.MIN_VALUE;
        int glass = 0;
        for (int y = y0; y <= y1; y++) for (int z = z0; z <= z1; z++) for (int x = x0; x <= x1; x++) {
            if (mats[(((z - gz0) * dy) + (y - gy0)) * dx + (x - gx0)] == Material.GLASS) {
                glass++;
                gMinX = Math.min(gMinX, x); gMinY = Math.min(gMinY, y); gMinZ = Math.min(gMinZ, z);
                gMaxX = Math.max(gMaxX, x); gMaxY = Math.max(gMaxY, y); gMaxZ = Math.max(gMaxZ, z);
            }
        }
        out.glassBlocks = glass;
        if (glass == 0) {
            out.lines.add("glass audit: no GLASS blocks in [" + x0 + ".." + x1 + ", " + y0 + ".." + y1 + ", " + z0 + ".." + z1 + "]");
            return out;
        }
        out.foundGlass = true;
        out.glassMin = new int[]{gMinX, gMinY, gMinZ};
        out.glassMax = new int[]{gMaxX, gMaxY, gMaxZ};
        int pad = 3;
        int bx0 = Math.max(x0, gMinX - pad), bx1 = Math.min(x1, gMaxX + pad);
        int by0 = Math.max(y0, gMinY - pad), by1 = Math.min(y1, gMaxY + pad);
        int bz0 = Math.max(z0, gMinZ - pad), bz1 = Math.min(z1, gMaxZ + pad);
        int bx = bx1 - bx0 + 1, by = by1 - by0 + 1, bz = bz1 - bz0 + 1;
        boolean[] barrier = new boolean[bx * by * bz];
        for (int y = by0; y <= by1; y++) for (int z = bz0; z <= bz1; z++) for (int x = bx0; x <= bx1; x++) {
            Material m = mats[(((z - gz0) * dy) + (y - gy0)) * dx + (x - gx0)];
            barrier[(((z - bz0) * by) + (y - by0)) * bx + (x - bx0)] = !cfg.isPassable(m);
        }
        boolean[] outside = new boolean[bx * by * bz];
        int[] q = new int[bx * by * bz];
        int head = 0, tail = 0;
        for (int y = by0; y <= by1; y++) for (int z = bz0; z <= bz1; z++) for (int x = bx0; x <= bx1; x++) {
            if (x != bx0 && x != bx1 && y != by0 && y != by1 && z != bz0 && z != bz1) {
                continue;
            }
            int bi = (((z - bz0) * by) + (y - by0)) * bx + (x - bx0);
            if (!barrier[bi] && !outside[bi]) {
                outside[bi] = true;
                q[tail++] = bi;
            }
        }
        final int[] bdx = {1, -1, 0, 0, 0, 0};
        final int[] bdy = {0, 0, 1, -1, 0, 0};
        final int[] bdz = {0, 0, 0, 0, 1, -1};
        while (head < tail) {
            int bi = q[head++];
            int lx = bi % bx;
            int t = bi / bx;
            int ly = t % by;
            int lz = t / by;
            for (int d = 0; d < 6; d++) {
                int nx = lx + bdx[d], ny = ly + bdy[d], nz = lz + bdz[d];
                if (nx < 0 || ny < 0 || nz < 0 || nx >= bx || ny >= by || nz >= bz) {
                    continue;
                }
                int ni = ((nz * by) + ny) * bx + nx;
                if (!barrier[ni] && !outside[ni]) {
                    outside[ni] = true;
                    q[tail++] = ni;
                }
            }
        }
        out.lines.add("glass audit: center=(" + cx + "," + cy + "," + cz + ") radius=" + r
                + " glassBlocks=" + glass + " glassBBox=[" + gMinX + ".." + gMaxX + ", " + gMinY + ".." + gMaxY
                + ", " + gMinZ + ".." + gMaxZ + "]");
        // A cells inside the glass bounding box and inside the flood box
        java.util.HashSet<Long> aInBox = new java.util.HashSet<>();
        final int fMinX = gMinX, fMaxX = gMaxX, fMinY = gMinY, fMaxY = gMaxY, fMinZ = gMinZ, fMaxZ = gMaxZ;
        for (int g : engine.groupIds()) {
            final int[] cnt = new int[]{0};
            engine.forEachMember(g, p -> {
                int wx = BinaryStarMap.px(p) + originX, wy = BinaryStarMap.py(p) + originY, wz = BinaryStarMap.pz(p) + originZ;
                if (wx >= fMinX && wx <= fMaxX && wy >= fMinY && wy <= fMaxY && wz >= fMinZ && wz <= fMaxZ) {
                    cnt[0]++;
                    aInBox.add(p);
                }
                return true;
            });
            if (cnt[0] > 0) {
                out.groupSummary.add("g" + g + " " + (engine.isOpen(g) ? "OPEN" : "SEALED") + " size=" + engine.sizeOf(g)
                        + " A-in-glass-bbox=" + cnt[0]);
            }
        }
        out.aInBbox = aInBox.size();
        // Flood-enclosed passable cells and glass-bbox interior passable cells
        for (int y = gMinY; y <= gMaxY; y++) for (int z = gMinZ; z <= gMaxZ; z++) for (int x = gMinX; x <= gMaxX; x++) {
            Material m = mats[(((z - gz0) * dy) + (y - gy0)) * dx + (x - gx0)];
            if (!cfg.isPassable(m)) {
                continue;
            }
            out.bboxPassable++;
            if (m == Material.AIR) {
                out.bboxNonAAir++;
            } else {
                out.bboxNonAOther++;
            }
            long local = BinaryStarMap.pack(x - originX, y - originY, z - originZ);
            boolean isA = engine.isA(local);
            if (isA) {
                out.bboxA++;
            } else {
                out.bboxNonA++;
                if (m == Material.AIR && out.nonAAirInBbox.size() < 200) {
                    out.nonAAirInBbox.add(new int[]{x, y, z});
                }
            }
            int bi = (((z - bz0) * by) + (y - by0)) * bx + (x - bx0);
            if (!outside[bi]) {
                out.enclosedPassable++;
                if (m == Material.AIR) out.enclosedAir++; else out.enclosedOther++;
                if (isA) {
                    out.enclosedA++;
                } else {
                    if (m == Material.AIR) {
                        out.enclosedGhostAir++;
                        if (out.ghostAir.size() < 200) out.ghostAir.add(new int[]{x, y, z});
                    } else {
                        out.enclosedGhostOther++;
                    }
                }
            }
        }
        out.fullyEnclosed = out.enclosedPassable > 0;
        for (long p : aInBox) {
            int wx = BinaryStarMap.px(p) + originX, wy = BinaryStarMap.py(p) + originY, wz = BinaryStarMap.pz(p) + originZ;
            int bi = (((wz - bz0) * by) + (wy - by0)) * bx + (wx - bx0);
            if (bi >= 0 && bi < outside.length && outside[bi]) {
                out.aNotEnclosed++;
                if (out.aNotEnclosedSamples.size() < 30) out.aNotEnclosedSamples.add(new int[]{wx, wy, wz});
            }
        }
        out.lines.add("groups with A inside glass bbox: " + (out.groupSummary.isEmpty() ? "none" : String.join("; ", out.groupSummary)));
        out.lines.add("flood fill: physical interior (flood-enclosed passable)=" + out.enclosedPassable
                + " (AIR=" + out.enclosedAir + ", other passable=" + out.enclosedOther + ")"
                + " | enclosedA=" + out.enclosedA + " enclosedGhostAir=" + out.enclosedGhostAir
                + " enclosedGhostOther=" + out.enclosedGhostOther);
        out.lines.add("glass-bbox totals (include exterior void inside the rectangular bbox; informational): passable="
                + out.bboxPassable + " (AIR=" + out.bboxNonAAir + ", other=" + out.bboxNonAOther
                + ") A=" + out.bboxA + " nonA=" + out.bboxNonA
                + " | A-in-glass-bbox=" + out.aInBbox + " ANotFloodEnclosed=" + out.aNotEnclosed
                + (out.fullyEnclosed ? "" : " | NOTE: no fully enclosed passable cells found: shell has an opening, or the glass region is not a closed volume; groups may still be star-closed by line of sight"));
        if (!out.ghostAir.isEmpty()) {
            out.lines.add("GHOST enclosed AIR samples (not in A): " + sample(out.ghostAir, 12));
        }
        if (!out.aNotEnclosedSamples.isEmpty()) {
            out.lines.add("A cells not flood-enclosed samples: " + sample(out.aNotEnclosedSamples, 12));
        }
        return out;
    }

    /**
     * Loads immutable chunk snapshots. Paper/Spigot/Purpur/Bukkit load them inline on the caller
     * thread; on Folia each {@code getChunkAt + getChunkSnapshot} runs on the region thread owning
     * that chunk (with an async chunk load first because region scheduler tasks require the chunk
     * to be loaded).
     */
    private Map<Long, ChunkSnapshot> loadChunkSnapshots(int chunkX0, int chunkX1, int chunkZ0, int chunkZ1) {
        Map<Long, ChunkSnapshot> out = new HashMap<>();
        if (!scheduler.isFolia()) {
            for (int cx = chunkX0; cx <= chunkX1; cx++) {
                for (int cz = chunkZ0; cz <= chunkZ1; cz++) {
                    out.put(chunkKey(cx, cz), world.getChunkAt(cx, cz).getChunkSnapshot(false, false, false));
                }
            }
            return out;
        }
        Map<Long, CompletableFuture<ChunkSnapshot>> tasks = new LinkedHashMap<>();
        for (int cx = chunkX0; cx <= chunkX1; cx++) {
            for (int cz = chunkZ0; cz <= chunkZ1; cz++) {
                final int fcx = cx, fcz = cz;
                tasks.put(chunkKey(cx, cz), scheduler.callAtRegionAsync(world, cx << 4, cz << 4,
                        () -> world.getChunkAt(fcx, fcz).getChunkSnapshot(false, false, false)));
            }
        }
        for (Map.Entry<Long, CompletableFuture<ChunkSnapshot>> en : tasks.entrySet()) {
            out.put(en.getKey(), SchedulerCompat.await(en.getValue(), REGION_CALL_TIMEOUT_MS, "glass audit chunk snapshot"));
        }
        return out;
    }

    private static String sample(List<int[]> pts, int n) {
        StringBuilder sb = new StringBuilder();
        for (int i = 0; i < Math.min(n, pts.size()); i++) {
            if (i > 0) sb.append(" ");
            int[] p = pts.get(i);
            sb.append('(').append(p[0]).append(',').append(p[1]).append(',').append(p[2]).append(')');
        }
        if (pts.size() > n) sb.append(" ...");
        return sb.toString();
    }
}
