package dev.starbeam.standalone;

import dev.starbeam.engine.BinaryStarMap;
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

    private BinaryStarMap map;
    private SealEngine engine;
    private StarbeamRuntime runtime;
    private long epoch;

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

    /**
     * Scans the world slice into a fresh map/engine/runtime. Only the world's exception cells are
     * visited: barriers for a normal passable-default world, passable cells for a barrier-default
     * world (e.g. the R512 torus: ~2.5M A cells rather than all ~1.07B domain cells).
     */
    private void buildBaseline() {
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
        this.map = freshMap;
        this.engine = freshEngine;
        this.epoch = Math.max(1L, epoch + 1);
        if (this.runtime == null || this.runtime.status() == StarbeamRuntime.Status.CLOSED) {
            this.runtime = new StarbeamRuntime(freshEngine, epoch, POLICY_VERSION, queueCapacity);
        } else {
            long rev = this.runtime.resync(freshEngine, epoch, POLICY_VERSION, opTimeoutMs);
            if (rev < 0) {
                this.runtime.close();
                this.runtime = new StarbeamRuntime(freshEngine, epoch, POLICY_VERSION, queueCapacity);
            }
        }
        long t4 = System.nanoTime();
        this.lastBuildMapNanos = t1 - t0;
        this.lastBuildSummariesNanos = t2 - t1;
        this.lastBuildIndexNanos = t3 - t2;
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
     * Explicit recover/reload: rescans this region's slice of the world and resyncs the runtime.
     * Required after a queue-full fence put the runtime into {@code RESYNCING}, and useful after a
     * load/unload-like recovery. Pending bridge positions for the region are then re-diffed (wake).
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
        return epoch;
    }

    public int queueCapacity() {
        return queueCapacity;
    }

    public synchronized BinaryStarMap map() {
        return map;
    }

    public synchronized SealEngine engine() {
        return engine;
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
        SealEngine eng = engine;
        if (eng == null || rt == null || rt.status() != StarbeamRuntime.Status.RUNNING
                || rt.acceptedRevision() != rt.appliedRevision() || rt.queueSize() != 0) {
            return false;
        }
        StarbeamRuntime.PublishedState pub = rt.published();
        return pub != null && pub.engine() == eng && pub.revision() == rt.appliedRevision();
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

    public void pauseWorker() {
        StarbeamRuntime rt = runtime;
        if (rt != null) {
            rt.pauseWorker();
        }
    }

    public void resumeWorker() {
        StarbeamRuntime rt = runtime;
        if (rt != null) {
            rt.resumeWorker();
        }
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
            if (map.isBarrier(local) == want) {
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
        StarbeamRuntime.SubmitResult sr = runtime.submitChangesAndWait(cs, opTimeoutMs);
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
            if (map.isBarrier(local) == desiredBarrier) {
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
        StarbeamRuntime.SubmitResult sr = runtime.submitChanges(cs);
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
            return new SealQueryResult.Unavailable("OUT_OF_REGION", -1, -1, epoch);
        }
        if (rt == null) {
            return new SealQueryResult.Unavailable("NO_RUNTIME", -1, -1, epoch);
        }
        return rt.tryCurrent(local);
    }

    /** Direct (lock-protected) engine read; callers should ensure quiescent for a consistent view. */
    public int groupOf(int wx, int wy, int wz) {
        long local = localOf(wx, wy, wz);
        if (local < 0) {
            return -1;
        }
        synchronized (engine) {
            return engine.groupOf(local);
        }
    }

    public boolean isOpen(int group) {
        synchronized (engine) {
            return engine.isOpen(group);
        }
    }

    /** One line per active group: id, size, verdict, first cell (world coordinates). */
    public List<String> groupLines(int limit) {
        List<String> lines = new ArrayList<>();
        synchronized (engine) {
            List<Integer> ids = engine.groupIds();
            int n = 0;
            for (int g : ids) {
                if (limit > 0 && n >= limit) {
                    lines.add("... (" + (ids.size() - n) + " more groups)");
                    break;
                }
                long first = engine.firstCellOf(g);
                int[] w = worldOf(first);
                boolean open = engine.isOpen(g);
                lines.add("region=" + id + " group=" + g + " size=" + engine.sizeOf(g)
                        + " verdict=" + (open ? "OPEN" : "SEALED")
                        + " first=(" + w[0] + "," + w[1] + "," + w[2] + ")"
                        + " a=" + engine.isA(first));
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
        String runtimeLine = rt == null ? "runtime=null" : rt.statsLine();
        return "region=" + id + " origin=(" + originX + "," + originY + "," + originZ + ") domain="
                + sizeX + "x" + sizeY + "x" + sizeZ + " epoch=" + epoch
                + " quiescent=" + quiescent() + " terminal=" + terminalFailure()
                + " | " + runtimeLine
                + " | engine: " + engine.statsLine()
                + " | sync: " + syncCountersLine();
    }

    /** Engine self-verification plus the independent oracle partition comparison. */
    public synchronized VerifyResult verify() {
        long t0 = System.nanoTime();
        SealEngine.Verification v = engine.verify();
        boolean oracleEqual = Arrays.equals(engine.currentPartition(), engine.oraclePartition());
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

    private ArchiveMetadata sbmMetadata() {
        return ArchiveMetadata.builder()
                .sector(0, 0, 0)
                .revision(runtime.appliedRevision())
                .generation(epoch)
                .policyHash(sha256(POLICY_VERSION))
                .mappingHash(sha256(MAPPING_LABEL))
                .worldOrigin(originX, originY, originZ)
                .worldKey(shortHash("world:" + worldName, 16))
                .writerSessionId(ProcessHandle.current().pid())
                .worldDurableToken(shortHash("world-token:" + worldName, 16))
                .worldDurableSequence(epoch)
                .writerBuildHash(sha256("starbeam-standalone-1.1"))
                .build();
    }

    /** Writes the v2 group archive (groups + topology + B metadata) and returns a summary line. */
    public synchronized String saveGroupArchive(Path target) throws IOException {
        // Like the Paper RegionService, freeze the worker while the engine is exported so the
        // archive is a consistent snapshot (the next accepted batch waits until resume).
        runtime.pauseWorker();
        try {
            GroupArchive.Archive ar = GroupArchive.export(engine, local -> {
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
            ar.revision = runtime.appliedRevision();
            ar.epoch = epoch;
            ar.policyVersion = POLICY_VERSION;
            ar.island = "-";
            if (target.getParent() != null) {
                Files.createDirectories(target.getParent());
            }
            Files.writeString(target, GroupArchive.format(ar), StandardCharsets.UTF_8);
            return "group archive saved: groups=" + ar.groups.size() + " revision=" + ar.revision
                    + " bytes=" + Files.size(target) + " file=" + target;
        } finally {
            runtime.resumeWorker();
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
        awaitQuiescent(opTimeoutMs);
        runtime.pauseWorker();
        long rev;
        try {
            GroupArchive.loadInto(engine, ar);
        } finally {
            runtime.resumeWorker();
        }
        rev = runtime.resync(engine, epoch, POLICY_VERSION, opTimeoutMs);
        if (rev < 0) {
            throw new IOException("runtime resync failed after group archive load: " + runtime.statsLine());
        }
        syncWorldFromMap();
        return "group archive loaded: groups=" + ar.groups.size() + " archiveRevision=" + ar.revision
                + " runtimeRevision=" + rev + " engine " + engine.statsLine();
    }

    /** Writes a v2 .sbm snapshot of this region's map. */
    public synchronized String saveSbm(Path target) throws IOException {
        runtime.pauseWorker();
        try {
            if (target.getParent() != null) {
                Files.createDirectories(target.getParent());
            }
            ArchiveMetadata meta = sbmMetadata();
            ArchiveWriteResult res = SbmV2Writer.write(target, engine.map(), meta, SaveOptions.rawOnly());
            ArchiveMetadata written = res.metadata();
            return "sbm v2 saved: bytes=" + res.bytesWritten() + " revision=" + written.revision()
                    + " generation=" + written.generation() + " mixedPages=" + written.mixedPageCount()
                    + " file=" + res.target();
        } finally {
            runtime.resumeWorker();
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
        if (old != null) {
            old.close();
        }
        this.map = sector.map();
        SealEngine fresh = new SealEngine(map);
        fresh.rebuildIndexFromMap();
        this.engine = fresh;
        this.epoch = m.generation();
        this.runtime = new StarbeamRuntime(fresh, epoch, POLICY_VERSION, queueCapacity, m.revision());
        syncWorldFromMap();
        return "sbm v2 loaded: revision=" + m.revision() + " generation=" + m.generation()
                + " A=" + engine.aCount() + " groups=" + engine.activeGroups() + " " + runtime.statsLine();
    }

    /** Makes the virtual world's classification in this region equal to the current map. */
    public synchronized void syncWorldFromMap() {
        for (int ly = 0; ly < sizeY; ly++) {
            int wy = originY + ly;
            for (int lz = 0; lz < sizeZ; lz++) {
                int wz = originZ + lz;
                for (int lx = 0; lx < sizeX; lx++) {
                    boolean want = map.isBarrier(lx, ly, lz);
                    int wx = originX + lx;
                    if (world.isBarrier(wx, wy, wz) != want) {
                        world.setBarrier(wx, wy, wz, want);
                    }
                }
            }
        }
    }

    /** Set of local positions currently classified as barrier in the map (diagnostics/tests). */
    public synchronized Set<Long> mapBarrierCells() {
        Set<Long> out = new HashSet<>();
        for (int ly = 0; ly < sizeY; ly++) {
            for (int lz = 0; lz < sizeZ; lz++) {
                for (int lx = 0; lx < sizeX; lx++) {
                    long local = BinaryStarMap.pack(lx, ly, lz);
                    if (map.isBarrier(local)) {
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
