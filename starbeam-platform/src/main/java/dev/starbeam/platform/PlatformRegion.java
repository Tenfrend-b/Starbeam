package dev.starbeam.platform;

import dev.starbeam.engine.BinaryStarMap;
import dev.starbeam.engine.GroupArchive;
import dev.starbeam.engine.SealEngine;
import dev.starbeam.engine.archive.ArchiveMetadata;
import dev.starbeam.engine.archive.ArchiveWriteResult;
import dev.starbeam.engine.archive.LoadOptions;
import dev.starbeam.engine.archive.LoadedSector;
import dev.starbeam.engine.archive.PolicyFingerprint;
import dev.starbeam.engine.archive.SaveOptions;
import dev.starbeam.engine.archive.SbmV2Reader;
import dev.starbeam.engine.archive.SbmV2Writer;
import dev.starbeam.platform.api.BlockClassification;
import dev.starbeam.platform.api.BlockKinds;
import dev.starbeam.platform.api.BlockStateOracle;
import dev.starbeam.platform.api.PlatformGroupInfo;
import dev.starbeam.platform.api.PlatformQueryResult;
import dev.starbeam.platform.api.PlatformVerdict;
import dev.starbeam.platform.api.PlatformWorld;
import dev.starbeam.platform.api.PlatformWorldEditor;
import dev.starbeam.platform.api.StarbeamPlatformAPI;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;

/**
 * One region of a {@link PlatformService}: the binding ({@link RegionSpec}), the adapter's
 * {@link PlatformWorld}, and the embedded {@link PlatformHost} while loaded. This is the loader-neutral
 * equivalent of Paper's {@code RegionService} plus the per-region part of {@code StarbeamService}:
 *
 * <ul>
 *   <li>implements {@link StarbeamPlatformAPI} in <b>region-local coordinates</b> (delegating to the
 *       host) so it can be published per region with {@link #api()};</li>
 *   <li>non-destructive fast snapshot saves ({@link #saveFastSnapshot()} hot-only /
 *       {@link #saveFastSnapshotDual()} hot + gzip {@code .sbsnap.gz}; {@link #fastSnapshotFile()},
 *       {@link #fastSnapshotArchiveFile()}; the hot file then the gzip archive are tried first by
 *       {@link #loadInternal()}) and legacy archive/SBM persistence
 *       ({@link #saveArchive()}, {@link #checkArchive()}, {@link #loadArchive()}, {@link #saveSbm()},
 *       {@link #verifySbm()}, {@link #loadSbm()}, {@link #sbmInfo()}) under the service data directory;</li>
 *   <li>verify/audit ({@link #audit()}, {@link #auditDeep()}), glass-house audit and visualization
 *       data ({@link #auditGlass(int, int, int, int)}, {@link #visualization(int, int, int, int, boolean)});</li>
 *   <li>command/test edits ({@link #applyWorldEdits(List)}, {@link #setSingleBlock(int, int, int, String)},
 *       {@link #clearArea(int, int, int, int)}, {@link #buildRoom5(int, int, int)} etc.) through the
 *       adapter's {@link PlatformWorldEditor} and the host's notify/tick/flush path.</li>
 * </ul>
 *
 * <p>Lifecycle ({@link #load()}/{@link #unload(boolean)}) is driven by {@link PlatformService} while
 * holding the service state lock; everything else is called on the server thread (or any thread for
 * the thread-safe query/notify methods).</p>
 */
public final class PlatformRegion implements StarbeamPlatformAPI {
    private static final String MAPPING_LABEL = "platform-blocktype-v1";
    private final PlatformService service;
    private final RegionSpec spec;
    private PlatformWorld world;
    private boolean worldFromFactory;
    private PlatformHost host;
    private boolean loaded;
    private long lastLoadMillis;
    private String lastError;
    private String lastBuild = "-";
    private SealEngine.BatchResult lastResult;
    private long lastBatchAtMillis;
    private boolean loadedFromFastSnapshot;
    private boolean loadedFromFastSnapshotArchive;
    private long lastFastSnapshotSaveMillis = -1L;
    private long lastFastSnapshotSaveBytes = -1L;
    private long lastFastSnapshotArchiveBytes = -1L;
    private long lastFastSnapshotArchiveMillis = -1L;
    private boolean lastFastSnapshotDual;
    private long lastFastSnapshotSaveRevision = -1L;
    private long lastFastSnapshotSaveEpoch = -1L;

    PlatformRegion(PlatformService service, RegionSpec spec, PlatformWorld world, boolean worldFromFactory) {
        this.service = service;
        this.spec = spec;
        this.world = world;
        this.worldFromFactory = worldFromFactory;
    }

    // ------------------------------------------------------------------
    // accessors
    // ------------------------------------------------------------------

    public PlatformService service() {
        return service;
    }

    public RegionSpec spec() {
        return spec;
    }

    public String id() {
        return spec.id();
    }

    public String worldName() {
        return spec.world();
    }

    public PlatformWorld world() {
        return world;
    }

    /** The embedded single-region host while loaded, else null. */
    public PlatformHost host() {
        return host;
    }

    /** Local-coordinate {@link StarbeamPlatformAPI} view (this region facade). */
    public StarbeamPlatformAPI api() {
        return this;
    }

    public boolean isLoaded() {
        return loaded && host != null;
    }

    public long lastLoadMillis() {
        return lastLoadMillis;
    }

    public String lastError() {
        return lastError;
    }

    void markLastError(String message) {
        this.lastError = message;
    }

    public String lastBuild() {
        return lastBuild;
    }

    public void setLastBuild(String lastBuild) {
        this.lastBuild = lastBuild == null ? "-" : lastBuild;
    }

    /** True when the last load installed the baseline from the region's fast snapshot. */
    public boolean loadedFromFastSnapshot() {
        return loadedFromFastSnapshot;
    }

    /** True when the last load came from the gzip {@code .sbsnap.gz} archive (hot missing/failed). */
    public boolean loadedFromFastSnapshotArchive() {
        return loadedFromFastSnapshotArchive;
    }

    /** True when the most recent fast snapshot save wrote the hot + gzip pair. */
    public boolean lastFastSnapshotDual() {
        return lastFastSnapshotDual;
    }

    /** Elapsed milliseconds of the last successful {@link #saveFastSnapshot()}, or -1. */
    public long lastFastSnapshotSaveMillis() {
        return lastFastSnapshotSaveMillis;
    }

    /** Bytes written by the last successful {@link #saveFastSnapshot()}, or -1. */
    public long lastFastSnapshotSaveBytes() {
        return lastFastSnapshotSaveBytes;
    }

    /** Bytes of the gzip archive written by the last dual save, or -1. */
    public long lastFastSnapshotArchiveBytes() {
        return lastFastSnapshotArchiveBytes;
    }

    /** Gzip compression milliseconds of the last dual save, or -1. */
    public long lastFastSnapshotArchiveMillis() {
        return lastFastSnapshotArchiveMillis;
    }

    /** Published revision captured by the last successful {@link #saveFastSnapshot()}, or -1. */
    public long lastFastSnapshotSaveRevision() {
        return lastFastSnapshotSaveRevision;
    }

    /** Published epoch captured by the last successful {@link #saveFastSnapshot()}, or -1. */
    public long lastFastSnapshotSaveEpoch() {
        return lastFastSnapshotSaveEpoch;
    }

    public SealEngine.BatchResult lastResult() {
        return lastResult;
    }

    public SealEngine engine() {
        PlatformHost h = host;
        return h == null ? null : h.engine();
    }

    /** Applied map while loaded (diagnostics/audit); may be mutated by the worker when a batch applies. */
    public BinaryStarMap appliedMap() {
        PlatformHost h = host;
        return h == null ? null : h.appliedMap();
    }

    /** The adapter's write SPI, or null when this world is read-only. */
    public PlatformWorldEditor editor() {
        return world instanceof PlatformWorldEditor e ? e : null;
    }

    public boolean isWritable() {
        PlatformWorldEditor e = editor();
        return e != null && e.isWritable();
    }

    // ------------------------------------------------------------------
    // lifecycle (called by PlatformService under its state lock)
    // ------------------------------------------------------------------

    /**
     * Loads the host with the supplied world view (the binding's prebuilt world or one created by
     * the service's {@link PlatformWorldFactory}). Called by {@link PlatformService} on the server thread.
     */
    boolean loadWith(PlatformWorld w, boolean fromFactory) {
        if (loaded && host != null) {
            return true;
        }
        this.world = w;
        this.worldFromFactory = fromFactory;
        return loadInternal();
    }

    boolean loadInternal() {
        if (loaded && host != null) {
            return true;
        }
        long t0 = System.nanoTime();
        PlatformHost candidate = null;
        try {
            PlatformConfig pc = PlatformConfig.builder()
                    .regionId(spec.id())
                    .worldName(spec.world())
                    .origin(spec.originX(), spec.originY(), spec.originZ())
                    .queueCapacity(service.config().queueCapacity())
                    .flushTimeoutMillis(5000L)
                    .policyVersion("platform-v1")
                    .autoResyncOnOverload(true)
                    .fastSnapshotFile(fastSnapshotFile())
                    .islandId(spec.islandId())
                    .build();
            candidate = new PlatformHost(world, pc);
            for (PlatformService.OracleEntry e : service.oracleEntries()) {
                candidate.registerBlockStateOracle(e.oracle, e.priority);
            }
            if (service.demoOracleRequested()) {
                candidate.registerBlockStateOracle(new dev.starbeam.platform.oracle.DemoBarrierOracle(world), 0);
            }
            // Registering before start() makes the initial scan use the manager-level oracle set.
            candidate.start();
            this.host = candidate;
            this.loaded = true;
            this.lastError = null;
            this.lastLoadMillis = (System.nanoTime() - t0) / 1_000_000L;
            this.loadedFromFastSnapshot = candidate.loadedFromFastSnapshot();
            this.loadedFromFastSnapshotArchive = candidate.loadedFromFastSnapshotArchive();
            this.lastBuild = candidate.lastBuild();
            return true;
        } catch (Throwable t) {
            lastError = "load failed: " + t;
            if (candidate != null) {
                try {
                    candidate.close();
                } catch (Throwable ignored) {
                }
            }
            this.host = null;
            this.loaded = false;
            return false;
        }
    }

    /**
     * Saves (when requested and enabled) then closes the host. Does not remove the binding or release
     * a factory-owned world; {@link PlatformService} handles that after this returns.
     */
    boolean unloadInternal(boolean save) {
        if (!loaded || host == null) {
            return false;
        }
        String saved = "";
        if (save && service.config().archiveEnabled()) {
            try {
                saveSbm();
                saveArchive();
                saved = " (archived)";
            } catch (Throwable t) {
                lastError = "archive save failed on unload: " + t;
                service.log("Region " + spec.id() + " unload archive-save warning: " + t);
            }
        }
        try {
            host.close();
        } catch (Throwable t) {
            service.log("Region " + spec.id() + " close warning: " + t);
        }
        host = null;
        loaded = false;
        lastBuild = "-";
        loadedFromFastSnapshot = false;
        loadedFromFastSnapshotArchive = false;
        if (worldFromFactory) {
            world = null;
        }
        return true;
    }

    boolean hasFactoryWorld() {
        return worldFromFactory;
    }

    // ------------------------------------------------------------------
    // StarbeamPlatformAPI: region-local coordinates
    // ------------------------------------------------------------------

    @Override
    public PlatformQueryResult query(int x, int y, int z) {
        PlatformHost h = host;
        if (h == null) {
            return unavailable("REGION_NOT_LOADED");
        }
        return h.query(x, y, z);
    }

    @Override
    public PlatformQueryResult awaitCurrent(int x, int y, int z, long timeoutMs) {
        PlatformHost h = host;
        if (h == null) {
            return unavailable("REGION_NOT_LOADED");
        }
        return h.awaitCurrent(x, y, z, timeoutMs);
    }

    @Override
    public List<PlatformGroupInfo> groups() {
        PlatformHost h = host;
        return h == null ? List.of() : h.groups();
    }

    @Override
    public void notifyBlockChanged(int x, int y, int z) {
        PlatformHost h = host;
        if (h != null) {
            h.notifyBlockChanged(x, y, z);
        }
    }

    @Override
    public void notifyBlocksChanged(java.util.Collection<int[]> positions) {
        PlatformHost h = host;
        if (h != null) {
            h.notifyBlocksChanged(positions);
        }
    }

    @Override
    public void registerBlockStateOracle(BlockStateOracle oracle) {
        service.registerBlockStateOracle(oracle);
    }

    @Override
    public void registerBlockStateOracle(BlockStateOracle oracle, int priority) {
        service.registerBlockStateOracle(oracle, priority);
    }

    @Override
    public boolean unregisterBlockStateOracle(BlockStateOracle oracle) {
        return service.unregisterBlockStateOracle(oracle);
    }

    @Override
    public List<BlockStateOracle> blockStateOracles() {
        return service.blockStateOracles();
    }

    @Override
    public boolean isTakeoverMode() {
        return service.isTakeoverMode();
    }

    @Override
    public void requestResync() {
        PlatformHost h = host;
        if (h != null) {
            h.requestResync();
        }
    }

    @Override
    public long revision() {
        PlatformHost h = host;
        return h == null ? -1L : h.revision();
    }

    @Override
    public long epoch() {
        PlatformHost h = host;
        return h == null ? 0L : h.epoch();
    }

    @Override
    public String status() {
        PlatformHost h = host;
        return h == null ? "UNLOADED" : h.status();
    }

    @Override
    public String stats() {
        PlatformHost h = host;
        if (h == null) {
            return "region=" + spec.id() + " world=" + spec.world() + " status=UNLOADED bounds=" + spec.boundsString();
        }
        return h.stats();
    }

    @Override
    public boolean isQuiescent() {
        PlatformHost h = host;
        return h != null && h.isQuiescent();
    }

    /** Paper-compatible alias of {@link #isQuiescent()}. */
    public boolean quiescent() {
        return isQuiescent();
    }

    /** RUNNING and fully caught up (Paper's RegionService.quiescent semantics on the host). */
    public boolean ready() {
        PlatformHost h = host;
        return h != null && "RUNNING".equals(h.status());
    }

    /** True when the region runtime can never become quiescent without a reload/rescan. */
    public boolean terminalFailure() {
        PlatformHost h = host;
        return h == null || "FAILED".equals(h.status()) || "CLOSED".equals(h.status());
    }

    @Override
    public String regionId() {
        return spec.id();
    }

    @Override
    public int sizeX() {
        return spec.sizeX();
    }

    @Override
    public int sizeY() {
        return spec.sizeY();
    }

    @Override
    public int sizeZ() {
        return spec.sizeZ();
    }

    @Override
    public int pendingCount() {
        PlatformHost h = host;
        return h == null ? 0 : h.pendingCount();
    }

    private PlatformQueryResult unavailable(String reason) {
        return new PlatformQueryResult(PlatformVerdict.UNAVAILABLE, reason, -1L, 0L, -1L, 0L, -1, 0,
                false, false, 0, false, new int[0]);
    }

    // ------------------------------------------------------------------
    // world-coordinate helpers
    // ------------------------------------------------------------------

    public boolean containsWorld(int wx, int wy, int wz) {
        return spec.containsWorld(wx, wy, wz);
    }

    /** Local index for a world position, or -1 when outside this region. */
    public long localOf(int wx, int wy, int wz) {
        if (!spec.containsWorld(wx, wy, wz)) {
            return -1L;
        }
        return BinaryStarMap.pack(wx - spec.originX(), wy - spec.originY(), wz - spec.originZ());
    }

    /** World coordinates of a packed local position. */
    public int[] worldOf(long local) {
        return new int[]{BinaryStarMap.px(local) + spec.originX(), BinaryStarMap.py(local) + spec.originY(),
                BinaryStarMap.pz(local) + spec.originZ()};
    }

    /** Freshness-gated query using world coordinates (returns UNAVAILABLE OUT_OF_DOMAIN outside the region). */
    public PlatformQueryResult queryWorld(int wx, int wy, int wz) {
        if (!spec.containsWorld(wx, wy, wz)) {
            return new PlatformQueryResult(PlatformVerdict.UNAVAILABLE, "OUT_OF_DOMAIN", revision(), epoch(),
                    revision(), revision(), -1, 0, false, false, 0, false, new int[0]);
        }
        return query(wx - spec.originX(), wy - spec.originY(), wz - spec.originZ());
    }

    /** World-coordinate notification; returns true when the position is in this region (loaded or not). */
    public boolean notifyWorldBlockChanged(int wx, int wy, int wz) {
        if (!spec.containsWorld(wx, wy, wz)) {
            return false;
        }
        PlatformHost h = host;
        if (h != null) {
            h.notifyBlockChanged(wx - spec.originX(), wy - spec.originY(), wz - spec.originZ());
        }
        return true;
    }

    /** Calls the takeover oracle chain (or the world default) for a local position; diagnostics/tests. */
    public boolean desiredBarrierAt(int lx, int ly, int lz) {
        return service.classify(world, lx, ly, lz);
    }

    // ------------------------------------------------------------------
    // diagnostics / reports (Text lines mirror Paper)
    // ------------------------------------------------------------------

    public String statusLine() {
        PlatformHost h = host;
        if (h == null) {
            return "region=" + spec.id() + " " + spec.boundsString() + " UNLOADED";
        }
        return h.stats();
    }

    public String regionLine() {
        PlatformHost h = host;
        String state;
        String detail = "";
        if (h == null) {
            state = "UNLOADED";
        } else {
            state = h.isQuiescent() ? "LOADED" : h.status();
            String q = h.isQuiescent() ? "true" : "false";
            int a = -1;
            int groups = -1;
            SealEngine e = h.engine();
            if (e != null && h.isQuiescent()) {
                a = e.aCount();
                groups = e.activeGroups();
            }
            detail = " rev=" + h.revision() + " accepted=" + (h.runtime() == null ? 0 : h.runtime().acceptedRevision())
                    + " queue=" + (h.runtime() == null ? 0 : h.runtime().queueSize()) + "/"
                    + (h.runtime() == null ? 0 : h.runtime().queueCapacity())
                    + " quiescent=" + q + " epoch=" + h.epoch() + " A=" + a + " groups=" + groups
                    + " status=" + h.status();
        }
        return spec.id() + " " + state + " bounds=" + spec.boundsString() + detail
                + (spec.owner() != null ? " owner=" + spec.owner() : "")
                + (spec.islandId() != null ? " island=" + spec.islandId() : "");
    }

    /** Lines for {@code /starbeam groups [limit]} on this region. */
    public List<String> groupLines(int limit) {
        List<String> out = new ArrayList<>();
        PlatformHost h = host;
        if (h == null) {
            out.add("region " + spec.id() + " is not loaded");
            return out;
        }
        if (!h.isQuiescent()) {
            out.add("region " + spec.id() + " is busy (" + h.status() + "); groups are only reported when quiescent "
                    + h.stats());
            return out;
        }
        SealEngine e = h.engine();
        synchronized (e) {
            List<Integer> ids = new ArrayList<>(e.groupIds());
            ids.sort((a, b) -> Integer.compare(e.sizeOf(b), e.sizeOf(a)));
            out.add("region=" + spec.id() + " groups=" + ids.size() + " A=" + e.aCount());
            int n = 0;
            for (int g : ids) {
                if (n++ >= Math.max(0, limit)) {
                    out.add("... (" + (ids.size() - limit) + " more)");
                    break;
                }
                out.add("g" + g + " " + (e.isOpen(g) ? "OPEN" : "SEALED") + " size=" + e.sizeOf(g)
                        + " firstCell=" + e.firstCellOf(g));
            }
        }
        return out;
    }

    /** Lines for {@code /starbeam at <worldX> <worldY> <worldZ>} on this region. */
    public List<String> describePoint(int wx, int wy, int wz) {
        List<String> out = new ArrayList<>();
        if (!spec.containsWorld(wx, wy, wz)) {
            out.add("point (" + wx + "," + wy + "," + wz + ") is outside region " + spec.id());
            return out;
        }
        PlatformHost h = host;
        if (h == null) {
            out.add("region " + spec.id() + " is not loaded");
            return out;
        }
        int lx = wx - spec.originX();
        int ly = wy - spec.originY();
        int lz = wz - spec.originZ();
        PlatformQueryResult q = h.query(lx, ly, lz);
        out.add("at world=(" + wx + "," + wy + "," + wz + ") local=(" + lx + "," + ly + "," + lz + ") region="
                + spec.id() + " verdict=" + q.verdict() + " reason=" + q.reason() + " rev=" + q.revision()
                + " epoch=" + q.epoch());
        out.add("  a=" + q.a() + " barrier=" + q.barrier() + " allSixHit=" + q.allSixHit()
                + " columnHitMask=" + q.columnHitMask() + " (" + maskString(q.columnHitMask()) + ")"
                + " group=" + q.groupId() + " groupSize=" + q.groupSize());
        if (q.isFresh()) {
            if (q.a()) {
                out.add("  cell is an A (star-closed air) member; group verdict=" + q.verdict());
            } else if (q.barrier()) {
                out.add("  cell is a BARRIER block" + touchingString(q.groupsTouching()));
            } else {
                out.add("  cell is passable but not star-closed" + touchingString(q.groupsTouching()));
            }
        } else {
            out.add("  no fresh answer yet (PENDING/UNAVAILABLE is not a safety verdict)");
        }
        return out;
    }

    private static String touchingString(int[] touching) {
        if (touching == null || touching.length == 0) {
            return "; touches no A group";
        }
        StringBuilder sb = new StringBuilder("; touches groups ");
        for (int i = 0; i < touching.length; i++) {
            if (i > 0) {
                sb.append(',');
            }
            sb.append('g').append(touching[i]);
        }
        return sb.toString();
    }

    private static String maskString(int hit) {
        String[] names = {"+X", "-X", "+Y", "-Y", "+Z", "-Z"};
        StringBuilder sb = new StringBuilder();
        for (int i = 0; i < 6; i++) {
            if ((hit & (1 << i)) != 0) {
                if (sb.length() > 0) {
                    sb.append(',');
                }
                sb.append(names[i]);
            }
        }
        return sb.length() == 0 ? "-" : sb.toString();
    }

    // ------------------------------------------------------------------
    // verify / audit
    // ------------------------------------------------------------------

    /** Structural verification with the worker paused (Paper's RegionService.audit). */
    public SealEngine.Verification audit() {
        PlatformHost h = host;
        if (h == null || h.engine() == null || h.runtime() == null) {
            SealEngine.Verification v = new SealEngine.Verification();
            v.fail("not ready: region " + spec.id() + " is not loaded");
            return v;
        }
        h.pauseWorker();
        try {
            return h.engine().verify();
        } finally {
            h.resumeWorker();
        }
    }

    /** verify() plus currentPartition == pure-BFS oraclePartition (Paper's RegionService.auditDeep). */
    public boolean auditDeep() {
        PlatformHost h = host;
        if (h == null || h.engine() == null || h.runtime() == null) {
            return false;
        }
        h.pauseWorker();
        try {
            SealEngine e = h.engine();
            SealEngine.Verification v = e.verify();
            if (!v.ok) {
                return false;
            }
            return Arrays.equals(e.currentPartition(), e.oraclePartition());
        } finally {
            h.resumeWorker();
        }
    }

    /** Glass-house audit around world point {@code (cx,cy,cz)}; null when the region is not loaded. */
    public dev.starbeam.platform.audit.GlassHouseAudit.Result auditGlass(int cx, int cy, int cz, int radius) {
        PlatformHost h = host;
        if (h == null) {
            return null;
        }
        return dev.starbeam.platform.audit.GlassHouseAudit.audit(this, cx, cy, cz, radius);
    }

    /** Visualization data around world point {@code (cx,cy,cz)} (A cells, optional ghost air). */
    public dev.starbeam.platform.audit.VisualizationData visualization(int cx, int cy, int cz, int radius,
                                                                       int seconds, boolean ghosts) {
        return service.buildVisualization(this, cx, cy, cz, radius, seconds, ghosts);
    }

    /** Blocking helper: waits until this region is quiescent or the timeout expires. */
    public boolean awaitQuiescent(long timeoutMs) {
        PlatformHost h = host;
        if (h == null) {
            return false;
        }
        long deadline = System.nanoTime() + Math.max(1L, timeoutMs) * 1_000_000L;
        while (!h.isQuiescent()) {
            if (System.nanoTime() >= deadline) {
                return false;
            }
            if ("FAILED".equals(h.status()) || "CLOSED".equals(h.status())) {
                return false;
            }
            try {
                Thread.sleep(1L);
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                return false;
            }
        }
        return true;
    }

    // ------------------------------------------------------------------
    // group archive v2 / .sbm v2 persistence (paths under <dataDirectory>/regions/<id>/)
    // ------------------------------------------------------------------

    public Path archiveFile() {
        return service.archiveFile(spec.id());
    }

    public Path sbmFile() {
        return service.sbmFile(spec.id());
    }

    /**
     * Path of this region's fast cold-load snapshot ({@code
     * <dataDir>/regions/<id>/starmap/domain.sbsnap}), next to the {@code .sbm} archive.
     */
    public Path fastSnapshotFile() {
        return service.fastSnapshotFile(spec.id());
    }

    /**
     * Path of this region's gzip fast snapshot archive ({@code
     * <dataDir>/regions/<id>/starmap/domain.sbsnap.gz}), same directory/name as
     * {@link #fastSnapshotFile()} plus {@code .gz}.
     */
    public Path fastSnapshotArchiveFile() {
        return service.fastSnapshotArchiveFile(spec.id());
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
        return Arrays.copyOf(sha256(text), bytes);
    }

    private String effectivePolicy() {
        return currentPolicy();
    }

    private String currentPolicy() {
        PlatformHost h = host;
        String rtPolicy = h != null && h.runtime() != null ? h.runtime().policyVersion() : null;
        if (rtPolicy != null) {
            return rtPolicy;
        }
        return "platform-v1" + (service.isTakeoverMode() ? "+takeover" : "");
    }

    private PolicyFingerprint fingerprint() {
        return new PolicyFingerprint(sha256(effectivePolicy()), sha256(MAPPING_LABEL));
    }

    private ArchiveMetadata sbmMetadata() {
        PlatformHost h = host;
        return ArchiveMetadata.builder()
                .sector(0, 0, 0)
                .revision(h.runtime().appliedRevision())
                .generation(h.epoch())
                .policyHash(sha256(effectivePolicy()))
                .mappingHash(sha256(MAPPING_LABEL))
                .worldOrigin(spec.originX(), spec.originY(), spec.originZ())
                .worldKey(shortHash("world:" + spec.world(), 16))
                .writerSessionId(ProcessHandle.current().pid())
                .worldDurableToken(shortHash("world-token:" + spec.world(), 16))
                .worldDurableSequence(h.epoch())
                .writerBuildHash(sha256("starbeam-platform-1.1"))
                .build();
    }

    /** Saves the binary StarMap archive (.sbm v2) for this region. */
    public synchronized String saveSbm() throws IOException {
        PlatformHost h = host;
        if (h == null || !ready() || h.runtime() == null) {
            return "not running: region " + spec.id() + " is not loaded";
        }
        h.pauseWorker();
        try {
            Path target = sbmFile();
            if (target.getParent() != null) {
                Files.createDirectories(target.getParent());
            }
            ArchiveMetadata meta = sbmMetadata();
            SaveOptions opts = service.config().sbmDeflate() ? SaveOptions.deflate() : SaveOptions.rawOnly();
            ArchiveWriteResult res = SbmV2Writer.write(target, h.engine().map(), meta, opts);
            ArchiveMetadata written = res.metadata();
            return "sbm v2 saved: bytes=" + res.bytesWritten() + " revision=" + written.revision()
                    + " generation=" + written.generation() + " mixedPages=" + written.mixedPageCount()
                    + " file=" + res.target();
        } finally {
            h.resumeWorker();
        }
    }

    /**
     * Non-destructive save: writes the region's self-contained fast snapshot ({@code .sbsnap}) from
     * the last published/applied engine. The worker is paused only for the duration of the write
     * (with the reference-counted runtime pause, so a user pause is preserved); the region stays
     * loaded, the map/A/group/block layout, revision, epoch and pending queue are not modified, and
     * edits notified while the save runs stay queued and apply after the worker resumes. Any
     * previously saved snapshot is replaced atomically only on success; on failure it is left
     * intact, the worker is resumed and the region remains usable.
     *
     * @return a diagnostic line with bytes, elapsed ms, published revision/epoch and counts
     */
    public synchronized String saveFastSnapshot() throws IOException {
        PlatformHost h = host;
        if (h == null || !loaded || !h.isStarted() || h.runtime() == null) {
            return "not running: region " + spec.id() + " is not loaded";
        }
        try {
            PlatformHost.SnapshotWrite w = h.exportFastSnapshot(fastSnapshotFile());
            this.lastFastSnapshotSaveMillis = w.millis();
            this.lastFastSnapshotSaveBytes = w.bytes();
            this.lastFastSnapshotArchiveBytes = -1L;
            this.lastFastSnapshotArchiveMillis = -1L;
            this.lastFastSnapshotDual = false;
            this.lastFastSnapshotSaveRevision = w.revision();
            this.lastFastSnapshotSaveEpoch = w.epoch();
            return "fast snapshot saved: bytes=" + w.bytes() + " ms=" + w.millis()
                    + " revision=" + w.revision() + " epoch=" + w.epoch()
                    + " groups=" + w.groups() + " blocks=" + w.blocks() + " A=" + w.aCount()
                    + " file=" + w.file();
        } catch (IOException e) {
            lastError = "fast snapshot save failed: " + e;
            throw e;
        }
    }

    /**
     * Dual save: writes the hot {@code .sbsnap} and its gzip archive {@code .sbsnap.gz} from the same
     * published engine/meta under a single reference-counted worker pause window. Non-destructive
     * like {@link #saveFastSnapshot()}: the region stays loaded, user pause is preserved, edits
     * during the save stay queued, and both previous files are kept/restored if anything fails.
     *
     * @return a diagnostic line with hot/archive bytes, total and gzip milliseconds, revision and
     *         counts
     */
    public synchronized String saveFastSnapshotDual() throws IOException {
        PlatformHost h = host;
        if (h == null || !loaded || !h.isStarted() || h.runtime() == null) {
            return "not running: region " + spec.id() + " is not loaded";
        }
        try {
            PlatformHost.DualSnapshotWrite w = h.exportFastSnapshot(fastSnapshotFile(), fastSnapshotArchiveFile());
            this.lastFastSnapshotSaveMillis = w.millis();
            this.lastFastSnapshotSaveBytes = w.hotBytes();
            this.lastFastSnapshotArchiveBytes = w.archiveBytes();
            this.lastFastSnapshotArchiveMillis = w.gzipMillis();
            this.lastFastSnapshotDual = true;
            this.lastFastSnapshotSaveRevision = w.revision();
            this.lastFastSnapshotSaveEpoch = w.epoch();
            return "fast snapshot saved (dual): bytes=" + w.hotBytes() + " archiveBytes=" + w.archiveBytes()
                    + " ms=" + w.millis() + " gzipMs=" + w.gzipMillis()
                    + " revision=" + w.revision() + " epoch=" + w.epoch()
                    + " groups=" + w.groups() + " blocks=" + w.blocks() + " A=" + w.aCount()
                    + " file=" + w.hotFile() + " archive=" + w.archiveFile();
        } catch (IOException e) {
            lastError = "fast snapshot dual save failed: " + e;
            throw e;
        }
    }

    /** Verifies the .sbm archive against the mode, origin, epoch/revision and current applied map. */
    public synchronized String verifySbm() throws IOException {
        PlatformHost h = host;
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
        if (h == null || h.engine() == null || h.runtime() == null) {
            return "runtime not started; archive parsed OK (revision=" + sector.metadata().revision() + ")";
        }
        ArchiveMetadata m = sector.metadata();
        if (m.generation() != h.epoch()) {
            return "archive generation " + m.generation() + " != current epoch " + h.epoch();
        }
        if (m.worldOriginX() != spec.originX() || m.worldOriginY() != spec.originY()
                || m.worldOriginZ() != spec.originZ()) {
            return "archive world origin mismatch";
        }
        if (m.revision() != h.runtime().appliedRevision()) {
            return "archive revision " + m.revision() + " != applied revision " + h.runtime().appliedRevision();
        }
        if (!sameMap(sector.map(), h.engine().map())) {
            return "archive content differs from current StarMap (stale archive)";
        }
        return "sbm archive matches current engine: revision=" + m.revision() + " generation=" + m.generation()
                + " mixedPages=" + m.mixedPageCount();
    }

    private static boolean sameMap(BinaryStarMap a, BinaryStarMap b) {
        byte[] sa = a.copyPageStates();
        byte[] sb = b.copyPageStates();
        if (!Arrays.equals(sa, sb)) {
            return false;
        }
        for (int i = 0; i < sa.length; i++) {
            if (sa[i] == BinaryStarMap.MIXED) {
                long[] wa = a.mixedWordsReadOnly(i);
                long[] wb = b.mixedWordsReadOnly(i);
                if (wa == null || wb == null || !Arrays.equals(wa, wb)) {
                    return false;
                }
            }
        }
        return true;
    }

    /**
     * Loads a .sbm v2 archive as the new baseline (fail-closed: current baseline untouched on any
     * rejection). Disabled while a takeover oracle is active (the oracle must own classification).
     */
    public synchronized String loadSbm() throws IOException {
        PlatformHost h = host;
        if (service.isTakeoverMode()) {
            return "sbm load disabled while takeover oracle active; request a fresh world scan with reload or unload/load the region";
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
        if (!Arrays.equals(m.worldKey(), shortHash("world:" + spec.world(), 16))) {
            return "sbm world key mismatch";
        }
        if (m.worldOriginX() != spec.originX() || m.worldOriginY() != spec.originY()
                || m.worldOriginZ() != spec.originZ()) {
            return "sbm world origin mismatch";
        }
        if (m.sizeX() != spec.sizeX() || m.sizeY() != spec.sizeY() || m.sizeZ() != spec.sizeZ()) {
            return "sbm domain size mismatch: archive " + m.sizeX() + "x" + m.sizeY() + "x" + m.sizeZ()
                    + " vs region " + spec.sizeX() + "x" + spec.sizeY() + "x" + spec.sizeZ();
        }
        if (h == null || h.runtime() == null) {
            return "runtime not started";
        }
        SealEngine loaded = new SealEngine(sector.map());
        loaded.rebuildIndexFromMap();
        long newEpoch = Math.max(h.epoch() + 1L, m.generation() + 1L);
        boolean ok = h.installEngineFromArchive(loaded, newEpoch, 10000L);
        if (!ok) {
            return "sbm load resync failed; current runtime " + h.stats();
        }
        String restamped;
        try {
            restamped = saveSbm();
        } catch (Throwable t) {
            restamped = "warning: could not restamp .sbm: " + t;
        }
        return "sbm loaded: revision=" + m.revision() + " generation=" + m.generation() + " A=" + loaded.aCount()
                + " groups=" + loaded.activeGroups() + " runtimeRev=" + h.revision() + " epoch=" + newEpoch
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
            return "sbm: bytes=" + m.totalFileBytes() + " revision=" + m.revision() + " generation="
                    + m.generation() + " mixedPages=" + m.mixedPageCount() + " requiredFeatures="
                    + m.requiredFeatures();
        } catch (Throwable t) {
            return "sbm unreadable: " + t;
        }
    }

    /** Saves the independent v2 group archive (latest.tsv + groups-rev<rev>.tsv) for this region. */
    public synchronized String saveArchive() throws IOException {
        PlatformHost h = host;
        if (h == null || !ready() || h.runtime() == null) {
            return "not running: region " + spec.id() + " is not loaded";
        }
        h.pauseWorker();
        try {
            GroupArchive.Archive ar = GroupArchive.export(h.engine(), local -> {
                int[] w = worldOf(local);
                return world.blockType(w[0] - spec.originX(), w[1] - spec.originY(), w[2] - spec.originZ());
            });
            ar.world = spec.world();
            ar.originX = spec.originX();
            ar.originY = spec.originY();
            ar.originZ = spec.originZ();
            ar.sizeX = spec.sizeX();
            ar.sizeY = spec.sizeY();
            ar.sizeZ = spec.sizeZ();
            long pubRev = h.runtime().appliedRevision();
            ar.revision = pubRev;
            ar.epoch = h.epoch();
            ar.policyVersion = effectivePolicy();
            ar.island = spec.islandId() == null ? "-" : spec.islandId();
            String text = GroupArchive.format(ar);
            Path file = archiveFile();
            Path dir = file.getParent();
            if (dir != null) {
                Files.createDirectories(dir);
            }
            Files.writeString(file, text, StandardCharsets.UTF_8);
            if (dir != null) {
                Files.writeString(dir.resolve("groups-rev" + pubRev + ".tsv"), text, StandardCharsets.UTF_8);
            }
            return "group archive saved: groups=" + ar.groups.size() + " revision=" + pubRev + " epoch="
                    + h.epoch() + " file=" + file;
        } finally {
            h.resumeWorker();
        }
    }

    /** Verifies the latest v2 group archive against world/size/epoch/policy and the current engine. */
    public synchronized String checkArchive() throws IOException {
        PlatformHost h = host;
        Path file = archiveFile();
        if (!Files.isRegularFile(file)) {
            return "no group archive at " + file;
        }
        GroupArchive.Archive ar;
        try {
            ar = GroupArchive.parse(Files.readString(file, StandardCharsets.UTF_8));
        } catch (IllegalArgumentException e) {
            return "archive rejected (1.1 reads only v2 group archives; a 1.0 v1 tree archive must be "
                    + "rebuilt/saved fresh): " + e.getMessage();
        }
        if (!ar.world.equals(spec.world())) {
            return "archive world " + ar.world + " != " + spec.world();
        }
        if (ar.sizeX > 0 && (ar.sizeX != spec.sizeX() || ar.sizeY != spec.sizeY() || ar.sizeZ != spec.sizeZ())) {
            return "archive domain " + ar.sizeX + "x" + ar.sizeY + "x" + ar.sizeZ + " != region "
                    + spec.sizeX() + "x" + spec.sizeY() + "x" + spec.sizeZ();
        }
        if (h == null) {
            return "runtime not started";
        }
        if (ar.epoch > 0 && ar.epoch != h.epoch()) {
            return "archive epoch " + ar.epoch + " != current epoch " + h.epoch();
        }
        if (ar.policyVersion != null && !ar.policyVersion.equals("-")
                && !ar.policyVersion.equals(effectivePolicy())) {
            return "archive policy " + ar.policyVersion + " != " + effectivePolicy();
        }
        h.pauseWorker();
        try {
            GroupArchive.verifyAgainst(h.engine(), ar);
            return "archive matches current engine: groups=" + ar.groups.size() + " revision=" + ar.revision;
        } catch (IllegalArgumentException e) {
            return "archive mismatch: " + e.getMessage();
        } finally {
            h.resumeWorker();
        }
    }

    /** Loads the latest v2 group archive into this region's engine and resyncs the runtime. */
    public synchronized String loadArchive() throws IOException {
        PlatformHost h = host;
        if (service.isTakeoverMode()) {
            return "group archive load disabled while takeover oracle active; request a fresh world scan with reload or unload/load the region";
        }
        Path file = archiveFile();
        if (!Files.isRegularFile(file)) {
            return "no group archive at " + file;
        }
        GroupArchive.Archive ar;
        try {
            ar = GroupArchive.parse(Files.readString(file, StandardCharsets.UTF_8));
        } catch (IllegalArgumentException e) {
            return "archive load rejected (1.1 reads only v2 group archives; a 1.0 v1 tree archive must "
                    + "be rebuilt/saved fresh): " + e.getMessage();
        }
        if (!ar.world.equals(spec.world())) {
            return "archive world " + ar.world + " != " + spec.world();
        }
        if (ar.sizeX > 0 && (ar.sizeX != spec.sizeX() || ar.sizeY != spec.sizeY() || ar.sizeZ != spec.sizeZ())) {
            return "archive domain " + ar.sizeX + "x" + ar.sizeY + "x" + ar.sizeZ + " != region "
                    + spec.sizeX() + "x" + spec.sizeY() + "x" + spec.sizeZ();
        }
        if (h == null || h.runtime() == null) {
            return "runtime not started";
        }
        if (!"RUNNING".equals(h.status()) || !h.isQuiescent()) {
            if (!h.flushNow(5000L)) {
                return "runtime not quiescent: " + h.stats();
            }
        }
        try {
            GroupArchive.loadInto(h.engine(), ar);
            boolean ok = h.installEngineFromArchive(h.engine(), h.epoch(), 5000L);
            if (!ok) {
                return "archive load resync failed; current runtime " + h.stats();
            }
            return "archive loaded: groups=" + ar.groups.size() + " revision=" + ar.revision + " runtimeRev="
                    + h.revision() + " engine " + h.stats();
        } catch (IllegalArgumentException e) {
            return "archive load rejected (baseline mismatch?): " + e.getMessage();
        }
    }

    // ------------------------------------------------------------------
    // admin/test edits (through adapter editor + host notify/tick/flush; engine writes via runtime)
    // ------------------------------------------------------------------

    /**
     * Applies world edits through the adapter's {@link PlatformWorldEditor}, notifies the host for
     * every touched local position and flushes the runtime. Classification (including takeover
     * oracles) is done by the host's normal diff path, so an oracle override stays authoritative.
     * The region must be quiescent first (bounded wait, like Paper's applyWorldEdits).
     *
     * @return the applied engine batch result (possibly an empty result when nothing changed)
     * @throws IllegalStateException when the world is not writable or the runtime does not settle
     */
    public synchronized SealEngine.BatchResult applyWorldEdits(List<PlatformEdit> edits) {
        PlatformHost h = host;
        if (h == null) {
            return null;
        }
        PlatformWorldEditor ed = editor();
        if (ed == null || !ed.isWritable()) {
            throw new IllegalStateException("world is not writable: region " + spec.id()
                    + " does not implement PlatformWorldEditor/isWritable");
        }
        if (edits == null || edits.isEmpty()) {
            return emptyResult(h);
        }
        if (!h.isQuiescent() && !h.flushNow(10000L)) {
            throw new IllegalStateException("runtime is not quiescent; refusing to edit against a stale map: "
                    + h.stats());
        }
        List<int[]> local = new ArrayList<>();
        LinkedHashSet<Long> touched = new LinkedHashSet<>();
        for (PlatformEdit e : edits) {
            if (e == null) {
                continue;
            }
            int lx = e.x() - spec.originX();
            int ly = e.y() - spec.originY();
            int lz = e.z() - spec.originZ();
            if (lx < 0 || ly < 0 || lz < 0 || lx >= spec.sizeX() || ly >= spec.sizeY() || lz >= spec.sizeZ()) {
                continue;
            }
            ed.setBlock(lx, ly, lz, e.blockType());
            long packed = BinaryStarMap.pack(lx, ly, lz);
            if (touched.add(packed)) {
                local.add(new int[]{lx, ly, lz});
            }
        }
        long revBefore = h.revision();
        if (local.isEmpty()) {
            return emptyResult(h);
        }
        h.notifyBlocksChanged(local);
        boolean ok = h.flushNow(20000L);
        if (!ok) {
            throw new IllegalStateException("batch wait timed out or was not accepted: " + h.stats());
        }
        SealEngine.BatchResult r;
        if (h.revision() > revBefore && h.lastBatchResult() != null) {
            r = h.lastBatchResult();
        } else {
            r = emptyResult(h);
        }
        this.lastResult = r;
        this.lastBatchAtMillis = System.currentTimeMillis();
        service.afterEdit(this, r);
        return r;
    }

    private static SealEngine.BatchResult emptyResult(PlatformHost h) {
        SealEngine.BatchResult empty = new SealEngine.BatchResult();
        empty.actualToggles = 0;
        SealEngine e = h == null ? null : h.engine();
        if (e != null) {
            empty.groupsAfter = e.activeGroups();
            empty.aAfter = e.aCount();
        }
        return empty;
    }

    public SealEngine.BatchResult setSingleBlock(int wx, int wy, int wz, String blockType) {
        return applyWorldEdits(List.of(new PlatformEdit(wx, wy, wz, blockType)));
    }

    /** Clears a cube of air around the given world point. */
    public SealEngine.BatchResult clearArea(int cx, int cy, int cz, int radius) {
        List<PlatformEdit> edits = new ArrayList<>();
        for (int x = cx - radius; x <= cx + radius; x++) {
            for (int y = cy - radius; y <= cy + radius; y++) {
                for (int z = cz - radius; z <= cz + radius; z++) {
                    edits.add(new PlatformEdit(x, y, z, BlockKinds.AIR));
                }
            }
        }
        return applyWorldEdits(edits);
    }

    /** 5x5x5 stone shell around (cx,cy,cz); interior air. A=27, one group. */
    public SealEngine.BatchResult buildRoom5(int cx, int cy, int cz) {
        List<PlatformEdit> edits = boxEdits(cx, cy, cz, 4, BlockKinds.AIR);
        edits.addAll(shellEdits(cx, cy, cz, 5, BlockKinds.STONE));
        return applyWorldEdits(edits);
    }

    /** 9x9x9 stone shell; A=343. */
    public SealEngine.BatchResult buildRoom9(int cx, int cy, int cz) {
        List<PlatformEdit> edits = boxEdits(cx, cy, cz, 6, BlockKinds.AIR);
        edits.addAll(shellEdits(cx, cy, cz, 9, BlockKinds.STONE));
        return applyWorldEdits(edits);
    }

    /** 5x5x5 shell split by a full inner wall at x=cx; two rooms, A=18, two groups. */
    public SealEngine.BatchResult buildTwoRooms(int cx, int cy, int cz) {
        List<PlatformEdit> edits = boxEdits(cx, cy, cz, 5, BlockKinds.AIR);
        for (int x = cx - 2; x <= cx + 2; x++) {
            for (int y = cy - 2; y <= cy + 2; y++) {
                for (int z = cz - 2; z <= cz + 2; z++) {
                    boolean shell = x == cx - 2 || x == cx + 2 || y == cy - 2 || y == cy + 2
                            || z == cz - 2 || z == cz + 2;
                    if (shell || x == cx) {
                        edits.add(new PlatformEdit(x, y, z, BlockKinds.STONE));
                    }
                }
            }
        }
        return applyWorldEdits(edits);
    }

    /** S1: six barriers at distance 2 along the axes around the centre; A={centre}, OPEN. */
    public SealEngine.BatchResult buildS1(int cx, int cy, int cz) {
        List<PlatformEdit> edits = boxEdits(cx, cy, cz, 4, BlockKinds.AIR);
        edits.add(new PlatformEdit(cx + 2, cy, cz, BlockKinds.STONE));
        edits.add(new PlatformEdit(cx - 2, cy, cz, BlockKinds.STONE));
        edits.add(new PlatformEdit(cx, cy + 2, cz, BlockKinds.STONE));
        edits.add(new PlatformEdit(cx, cy - 2, cz, BlockKinds.STONE));
        edits.add(new PlatformEdit(cx, cy, cz + 2, BlockKinds.STONE));
        edits.add(new PlatformEdit(cx, cy, cz - 2, BlockKinds.STONE));
        return applyWorldEdits(edits);
    }

    private static List<PlatformEdit> boxEdits(int cx, int cy, int cz, int half, String block) {
        List<PlatformEdit> edits = new ArrayList<>();
        for (int x = cx - half; x <= cx + half; x++) {
            for (int y = cy - half; y <= cy + half; y++) {
                for (int z = cz - half; z <= cz + half; z++) {
                    edits.add(new PlatformEdit(x, y, z, block));
                }
            }
        }
        return edits;
    }

    private static List<PlatformEdit> shellEdits(int cx, int cy, int cz, int side, String block) {
        List<PlatformEdit> edits = new ArrayList<>();
        int half = side / 2;
        for (int x = cx - half; x <= cx + half; x++) {
            for (int y = cy - half; y <= cy + half; y++) {
                for (int z = cz - half; z <= cz + half; z++) {
                    boolean shell = x == cx - half || x == cx + half || y == cy - half || y == cy + half
                            || z == cz - half || z == cz + half;
                    if (shell) {
                        edits.add(new PlatformEdit(x, y, z, block));
                    }
                }
            }
        }
        return edits;
    }
}
