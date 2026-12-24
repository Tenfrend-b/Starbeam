package dev.starbeam.standalone;

import dev.starbeam.engine.runtime.SealQueryResult;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;

/**
 * Minecraft-free multi-region facade: owns a {@link VirtualWorld}, any number of
 * {@link StandaloneRegion}s (each with its own BinaryStarMap, SealEngine, StarbeamRuntime worker,
 * epoch and archive state), and the single {@link HeadlessBridge} that routes event-style edits.
 *
 * <p>This is the standalone counterpart of the Paper plugin's {@code StarbeamService}: the same
 * region routing, quiescence split, sync reports and direct/event edit split, without Bukkit.
 * After every direct edit it calls {@link HeadlessBridge#wake()} like the plugin does after
 * {@code setSingleBlock}/commands.</p>
 */
public final class StandaloneService implements AutoCloseable {
    /** Region binding: world-coordinate origin and extents (multiples of 16, engine page granularity). */
    public record RegionSpec(String id, int originX, int originY, int originZ, int sizeX, int sizeY, int sizeZ) {
    }

    /** Result of one event-bridge sync call across regions (mirror of StarbeamService.SyncReport). */
    public static final class SyncReport {
        /** Positions in loaded regions that are not quiescent; not diffed, keep pending. */
        public final List<int[]> deferred = new ArrayList<>();
        /** Positions whose batch the runtime rejected (OVERLOADED/not ready); keep pending. */
        public final List<int[]> rejected = new ArrayList<>();
        public int batchesAccepted;
        public int noChanges;
        /** Positions in unloaded/unknown regions: safe to drop (the next load rescans the world). */
        public int dropped;
        public int positions;

        public boolean retryNeeded() {
            return !deferred.isEmpty() || !rejected.isEmpty();
        }

        public int retryCount() {
            return deferred.size() + rejected.size();
        }
    }

    /** Per-position classification before a bridge flush (mirror of StarbeamService.QuiescenceSplit). */
    public static final class QuiescenceSplit {
        /** Positions in loaded, quiescent regions: safe to diff against the map now. */
        public final List<int[]> runnable = new ArrayList<>();
        /** Positions in loaded regions that are busy/rebuilding/not ready: keep pending. */
        public final List<int[]> deferred = new ArrayList<>();
        /** Positions in unloaded, unknown or terminally failed regions: safe to drop. */
        public int unloaded;
    }

    /** Aggregate result of one direct-edit call across regions. */
    public static final class DirectReport {
        public int edits;
        public int covered;
        public int skipped;
        public int changedBlocks;
        public int toggles;
        public int batches;
        public int failed;
        public long nanos;
        /** Sum of engine BatchResult.nanos across accepted region batches. */
        public long engineNanos;
        public final List<StandaloneRegion.DirectResult> regions = new ArrayList<>();

        public boolean accepted() {
            return failed == 0;
        }

        public double ms() {
            return nanos / 1_000_000.0;
        }
    }

    private final VirtualWorld world;
    private final LinkedHashMap<String, StandaloneRegion> regions = new LinkedHashMap<>();
    private final List<RegionSpec> specs;
    private final HeadlessBridge bridge;
    private final int queueCapacity;
    private final long opTimeoutMs;

    public StandaloneService(VirtualWorld world, List<RegionSpec> specs, int queueCapacity,
                             long opTimeoutMs, long coalesceWindowMs) {
        if (world == null) {
            throw new IllegalArgumentException("world");
        }
        if (specs == null || specs.isEmpty()) {
            throw new IllegalArgumentException("at least one region required");
        }
        this.world = world;
        this.specs = List.copyOf(specs);
        this.queueCapacity = Math.max(1, queueCapacity);
        this.opTimeoutMs = Math.max(1L, opTimeoutMs);
        for (RegionSpec spec : specs) {
            StandaloneRegion existing = regions.get(spec.id());
            if (existing != null) {
                throw new IllegalArgumentException("duplicate region id " + spec.id());
            }
            StandaloneRegion r = new StandaloneRegion(spec.id(), world, spec.originX(), spec.originY(),
                    spec.originZ(), spec.sizeX(), spec.sizeY(), spec.sizeZ(), this.queueCapacity, this.opTimeoutMs);
            for (StandaloneRegion other : regions.values()) {
                if (r.originX() < other.originX() + other.sizeX() && other.originX() < r.originX() + r.sizeX()
                        && r.originY() < other.originY() + other.sizeY() && other.originY() < r.originY() + r.sizeY()
                        && r.originZ() < other.originZ() + other.sizeZ() && other.originZ() < r.originZ() + r.sizeZ()) {
                    throw new IllegalArgumentException("regions " + other.id() + " and " + r.id() + " overlap");
                }
            }
            regions.put(r.id(), r);
        }
        this.bridge = new HeadlessBridge(this, coalesceWindowMs);
    }

    /** One region covering the whole world. */
    public static StandaloneService singleRegion(VirtualWorld world, int queueCapacity, long opTimeoutMs,
                                                 long coalesceWindowMs) {
        return new StandaloneService(world, List.of(new RegionSpec("r0", 0, 0, 0,
                world.sizeX(), world.sizeY(), world.sizeZ())), queueCapacity, opTimeoutMs, coalesceWindowMs);
    }

    /** Splits the world into {@code nx x ny x nz} non-overlapping regions (each extent multiple of 16). */
    public static List<RegionSpec> gridSpecs(VirtualWorld world, int nx, int ny, int nz) {
        if (nx < 1 || ny < 1 || nz < 1) {
            throw new IllegalArgumentException("region grid counts must be >= 1");
        }
        int[] xs = split(world.sizeX(), nx);
        int[] ys = split(world.sizeY(), ny);
        int[] zs = split(world.sizeZ(), nz);
        List<RegionSpec> out = new ArrayList<>();
        int ox = 0;
        for (int ix = 0; ix < nx; ix++) {
            int oy = 0;
            for (int iy = 0; iy < ny; iy++) {
                int oz = 0;
                for (int iz = 0; iz < nz; iz++) {
                    String rid = (nx * ny * nz == 1) ? "r0" : "r" + ix + "_" + iy + "_" + iz;
                    out.add(new RegionSpec(rid, ox, oy, oz, xs[ix], ys[iy], zs[iz]));
                    oz += zs[iz];
                }
                oy += ys[iy];
            }
            ox += xs[ix];
        }
        return out;
    }

    /**
     * Splits an extent (multiple of 16) into {@code n} extents (multiples of 16, each >= 16); the
     * last slice absorbs the remaining 16-blocks.
     */
    private static int[] split(int extent, int n) {
        int units = extent / 16;
        if (n > units) {
            throw new IllegalArgumentException("cannot split extent " + extent + " into " + n
                    + " regions of at least 16 cells");
        }
        int per = units / n;
        int[] out = new int[n];
        int used = 0;
        for (int i = 0; i < n - 1; i++) {
            out[i] = per * 16;
            used += out[i];
        }
        out[n - 1] = extent - used;
        return out;
    }

    public static StandaloneService grid(VirtualWorld world, int nx, int ny, int nz, int queueCapacity,
                                         long opTimeoutMs, long coalesceWindowMs) {
        return new StandaloneService(world, gridSpecs(world, nx, ny, nz), queueCapacity, opTimeoutMs, coalesceWindowMs);
    }

    public VirtualWorld world() {
        return world;
    }

    public List<StandaloneRegion> regions() {
        return Collections.unmodifiableList(new ArrayList<>(regions.values()));
    }

    public List<RegionSpec> regionSpecs() {
        return specs;
    }

    public HeadlessBridge bridge() {
        return bridge;
    }

    public int queueCapacity() {
        return queueCapacity;
    }

    public long opTimeoutMs() {
        return opTimeoutMs;
    }

    public StandaloneRegion region(String id) {
        return regions.get(id);
    }

    /** Region containing the world position, or null. */
    public StandaloneRegion regionAt(int wx, int wy, int wz) {
        for (StandaloneRegion r : regions.values()) {
            if (r.contains(wx, wy, wz)) {
                return r;
            }
        }
        return null;
    }

    public boolean covered(int wx, int wy, int wz) {
        return regionAt(wx, wy, wz) != null;
    }

    // ------------------------------------------------------------------
    // quiescence / sync (mirror of StarbeamService)
    // ------------------------------------------------------------------

    public QuiescenceSplit splitByQuiescence(List<int[]> locations) {
        QuiescenceSplit split = new QuiescenceSplit();
        if (locations == null) {
            return split;
        }
        for (int[] loc : locations) {
            StandaloneRegion r = regionAt(loc[0], loc[1], loc[2]);
            if (r == null || r.terminalFailure()) {
                split.unloaded++;
            } else if (r.quiescent()) {
                split.runnable.add(loc);
            } else {
                split.deferred.add(loc);
            }
        }
        return split;
    }

    public SyncReport syncWorldLocations(List<int[]> locations) {
        SyncReport report = new SyncReport();
        if (locations == null || locations.isEmpty()) {
            return report;
        }
        report.positions = locations.size();
        Map<StandaloneRegion, List<int[]>> byRegion = new LinkedHashMap<>();
        for (int[] loc : locations) {
            StandaloneRegion r = regionAt(loc[0], loc[1], loc[2]);
            if (r == null) {
                report.dropped++;
                continue;
            }
            byRegion.computeIfAbsent(r, k -> new ArrayList<>()).add(loc);
        }
        for (Map.Entry<StandaloneRegion, List<int[]>> en : byRegion.entrySet()) {
            StandaloneRegion.SyncOutcome out = en.getKey().syncWorldLocations(en.getValue());
            report.deferred.addAll(out.deferred);
            report.rejected.addAll(out.rejected);
            report.noChanges += out.noChanges;
            report.batchesAccepted += out.accepted;
        }
        return report;
    }

    /** Cheap backlog summary over loaded regions: {@code {loaded, quiescent, terminal}}. */
    public int[] syncRegionCounts() {
        int loaded = 0, quiescent = 0, terminal = 0;
        for (StandaloneRegion r : regions.values()) {
            loaded++;
            if (r.quiescent()) {
                quiescent++;
            } else if (r.terminalFailure()) {
                terminal++;
            }
        }
        return new int[]{loaded, quiescent, terminal};
    }

    public boolean syncBacklog() {
        for (StandaloneRegion r : regions.values()) {
            if (!r.quiescent()) {
                return true;
            }
        }
        return false;
    }

    public String syncBacklogLine() {
        StringBuilder sb = new StringBuilder();
        int busy = 0;
        for (StandaloneRegion r : regions.values()) {
            boolean quiet = r.quiescent();
            if (!quiet) {
                busy++;
            }
            if (sb.length() > 0) {
                sb.append("; ");
            }
            var rt = r.runtime();
            sb.append(r.id()).append(quiet ? "=quiescent" : "=busy");
            if (rt != null) {
                sb.append("[status=").append(rt.status()).append(",accepted=").append(rt.acceptedRevision())
                        .append(",applied=").append(rt.appliedRevision()).append(",queue=").append(rt.queueSize())
                        .append('/').append(rt.queueCapacity()).append(']');
            } else {
                sb.append("[runtime=null]");
            }
        }
        return "busyRegions=" + busy + " " + sb;
    }

    // ------------------------------------------------------------------
    // direct edits (command / API path)
    // ------------------------------------------------------------------

    /** Applies edits as direct batches, one per covered region, then wakes the event bridge. */
    public DirectReport applyDirect(List<BlockEdit> edits) {
        DirectReport report = new DirectReport();
        if (edits == null || edits.isEmpty()) {
            report.edits = 0;
            report.nanos = 0L;
            return report;
        }
        report.edits = edits.size();
        Map<StandaloneRegion, List<BlockEdit>> byRegion = new LinkedHashMap<>();
        for (BlockEdit e : edits) {
            StandaloneRegion r = regionAt(e.x(), e.y(), e.z());
            if (r == null) {
                report.skipped++;
                continue;
            }
            report.covered++;
            byRegion.computeIfAbsent(r, k -> new ArrayList<>()).add(e);
        }
        long t0 = System.nanoTime();
        for (Map.Entry<StandaloneRegion, List<BlockEdit>> en : byRegion.entrySet()) {
            StandaloneRegion.DirectResult dr = en.getKey().applyDirect(en.getValue());
            report.regions.add(dr);
            report.changedBlocks += dr.changedWorldBlocks;
            report.toggles += dr.toggles;
            if (dr.accepted) {
                if (dr.toggles > 0) {
                    report.batches++;
                }
                if (dr.batch != null) {
                    report.engineNanos += dr.batch.nanos;
                }
            } else {
                report.failed++;
            }
            report.skipped += dr.skipped;
        }
        report.nanos = System.nanoTime() - t0;
        bridge.wake();
        return report;
    }

    public DirectReport setBlock(int x, int y, int z, boolean barrier) {
        return applyDirect(List.of(new BlockEdit(x, y, z, barrier)));
    }

    /** Validates that a room (shell + 2-cell air buffer) lies inside the virtual world. */
    private static void validateRoomCenter(VirtualWorld world, int cx, int cy, int cz, int side) {
        if (side < 3 || (side & 1) == 0) {
            throw new IllegalArgumentException("room side must be odd and >= 3, got " + side);
        }
        int buffer = side / 2 + 2;
        if (cx - buffer < 0 || cy - buffer < 0 || cz - buffer < 0
                || cx + buffer >= world.sizeX() || cy + buffer >= world.sizeY() || cz + buffer >= world.sizeZ()) {
            throw new IllegalArgumentException("room side=" + side + " centre=(" + cx + "," + cy + "," + cz
                    + ") needs a " + buffer + "-cell buffer and exceeds world " + world.sizeX() + "x"
                    + world.sizeY() + "x" + world.sizeZ());
        }
    }

    /** 5x5 style room: stone shell of outer side {@code side} (odd, >= 3), clear air buffer around it. */
    public DirectReport buildRoom(int cx, int cy, int cz, int side) {
        validateRoomCenter(world, cx, cy, cz, side);
        return applyDirect(roomEdits(cx, cy, cz, side));
    }

    /** Removes a room built by {@link #buildRoom} (whole shell + interior + air buffer -> passable). */
    public DirectReport destroyRoom(int cx, int cy, int cz, int side) {
        validateRoomCenter(world, cx, cy, cz, side);
        return applyDirect(destroyEdits(cx, cy, cz, side));
    }

    public DirectReport clearArea(int cx, int cy, int cz, int radius) {
        if (radius < 0) {
            throw new IllegalArgumentException("radius must be >= 0");
        }
        if (cx - radius < 0 || cy - radius < 0 || cz - radius < 0
                || cx + radius >= world.sizeX() || cy + radius >= world.sizeY() || cz + radius >= world.sizeZ()) {
            throw new IllegalArgumentException("clear area centre=(" + cx + "," + cy + "," + cz + ") radius=" + radius
                    + " exceeds world " + world.sizeX() + "x" + world.sizeY() + "x" + world.sizeZ());
        }
        return applyDirect(clearEdits(cx, cy, cz, radius));
    }

    /**
     * Stepwise (per-block) build: applies each room edit that actually changes the world as its
     * own direct batch and records the wall time of every operation (no-op edits are skipped).
     */
    public Timing stepBuildRoom(int cx, int cy, int cz, int side) {
        validateRoomCenter(world, cx, cy, cz, side);
        return stepApply(roomEdits(cx, cy, cz, side));
    }

    /** Stepwise (per-block) destroy of a room: each shell block becomes passable in its own batch. */
    public Timing stepDestroyRoom(int cx, int cy, int cz, int side) {
        validateRoomCenter(world, cx, cy, cz, side);
        return stepApply(destroyEdits(cx, cy, cz, side));
    }

    /**
     * Applies each edit that actually changes the virtual world as its own direct batch (awaiting
     * quiescence each time) and records per-operation wall time. Edit order is preserved.
     */
    public Timing stepApply(List<BlockEdit> edits) {
        List<Long> samples = new ArrayList<>();
        long total = 0L;
        long engineNanos = 0L;
        int batches = 0;
        int toggles = 0;
        long tAll = System.nanoTime();
        for (BlockEdit e : edits) {
            StandaloneRegion r = regionAt(e.x(), e.y(), e.z());
            if (r == null || world.isBarrier(e.x(), e.y(), e.z()) == e.barrier()) {
                continue;
            }
            long t0 = System.nanoTime();
            StandaloneRegion.DirectResult dr = r.applyDirect(List.of(e));
            long dt = System.nanoTime() - t0;
            samples.add(dt);
            total += dt;
            if (dr.accepted) {
                if (dr.toggles > 0) {
                    batches++;
                }
                toggles += dr.toggles;
                if (dr.batch != null) {
                    engineNanos += dr.batch.nanos;
                }
            }
        }
        bridge.wake();
        long[] arr = new long[samples.size()];
        for (int i = 0; i < arr.length; i++) {
            arr[i] = samples.get(i);
        }
        return new Timing(arr, total, batches, engineNanos, toggles);
    }

    /**
     * Event-style edit: mutate the virtual world, then notify the bridge (a block event). The map
     * is changed later, when the bridge flushes the pending position (next tick, or once the
     * region is quiescent). This is the path that exercises coalescing/deferral.
     */
    public boolean eventEdit(int x, int y, int z, boolean barrier) {
        StandaloneRegion r = regionAt(x, y, z);
        if (r == null) {
            return false;
        }
        world.setBarrier(x, y, z, barrier);
        bridge.enqueuePosition(x, y, z);
        return true;
    }

    /** Event-style notify without mutating the world (API notify / external pre-log trigger). */
    public boolean notifyBlock(int x, int y, int z) {
        if (!covered(x, y, z)) {
            return false;
        }
        bridge.enqueuePosition(x, y, z);
        return true;
    }

    /** Pauses/resumes the runtime worker of a region (regionId null = all regions). */
    public void pause(String regionId) {
        for (StandaloneRegion r : selected(regionId)) {
            r.pauseWorker();
        }
    }

    public void resume(String regionId) {
        for (StandaloneRegion r : selected(regionId)) {
            r.resumeWorker();
        }
        bridge.wake();
    }

    /** Rebuilds a region's baseline from the current virtual world and resyncs (recovers fenced regions). */
    public void recover(String regionId) {
        for (StandaloneRegion r : selected(regionId)) {
            r.resyncBaseline();
        }
        bridge.wake();
    }

    // ------------------------------------------------------------------
    // fast snapshots: save (non-destructive) / load / unload (pure release)
    // ------------------------------------------------------------------

    /** File name used inside a snapshot directory for a region: {@code <regionId>.sbsnap}. */
    public static String snapshotFileName(String regionId) {
        return regionId + ".sbsnap";
    }

    /** Gzip archive file name for a region: {@code <regionId>.sbsnap.gz} (dual mode). */
    public static String snapshotArchiveFileName(String regionId) {
        return regionId + ".sbsnap.gz";
    }

    /**
     * Saves one fast snapshot per selected region into {@code dir} as
     * {@code <regionId>.sbsnap}. Saving is non-destructive: each region stays loaded at the same
     * engine/revision/epoch, queued and pending bridge edits are not drained, and a user pause is
     * preserved. The bridge is deliberately not woken here.
     */
    public List<StandaloneRegion.FastSaveResult> saveSnapshot(String regionId, Path dir) throws IOException {
        if (dir == null) {
            throw new IllegalArgumentException("snapshot directory required");
        }
        List<StandaloneRegion> targets = selected(regionId);
        Path base = dir.toAbsolutePath().normalize();
        Files.createDirectories(base);
        List<StandaloneRegion.FastSaveResult> out = new ArrayList<>();
        for (StandaloneRegion r : targets) {
            out.add(r.saveFastSnapshot(base.resolve(snapshotFileName(r.id()))));
        }
        return out;
    }

    /**
     * Loads the fast snapshot for each selected region from {@code dir}: the hot raw
     * {@code <regionId>.sbsnap} if present, otherwise the compact archive
     * {@code <regionId>.sbsnap.gz}. The engine auto-detects gzip, so both forms are cold-loadable
     * directly. All selected sources must exist before the first region is touched. Each region
     * load is individually atomic (see {@link StandaloneRegion#loadFastSnapshot(Path)}); the event
     * bridge is woken afterwards so pending positions in loaded regions can be diffed.
     */
    public List<StandaloneRegion.FastLoadResult> loadSnapshot(String regionId, Path dir) throws IOException {
        if (dir == null) {
            throw new IllegalArgumentException("snapshot directory required");
        }
        List<StandaloneRegion> targets = selected(regionId);
        Path base = dir.toAbsolutePath().normalize();
        List<Path> sources = new ArrayList<>();
        for (StandaloneRegion r : targets) {
            Path raw = base.resolve(snapshotFileName(r.id()));
            Path gz = base.resolve(snapshotArchiveFileName(r.id()));
            if (Files.isRegularFile(raw)) {
                sources.add(raw);
            } else if (Files.isRegularFile(gz)) {
                sources.add(gz);
            } else {
                throw new IOException("no fast snapshot for region " + r.id() + " at " + raw + " or " + gz);
            }
        }
        List<StandaloneRegion.FastLoadResult> out = new ArrayList<>();
        for (int i = 0; i < targets.size(); i++) {
            out.add(targets.get(i).loadFastSnapshot(sources.get(i)));
        }
        bridge.wake();
        return out;
    }

    /**
     * Dual-archive save: for each selected region writes the hot {@code <regionId>.sbsnap} AND the
     * gzip archive {@code <regionId>.sbsnap.gz} in the same worker-freeze window. The raw snapshot
     * is the immediate cold-load artifact; the gz archive is the compact archive form (it can be
     * read directly by {@link #loadSnapshot(String, Path)} or expanded byte-identically with
     * {@code FastSnapshot.gunzipFile}). Non-destructive: regions stay loaded at the same
     * engine/revision/epoch; a user pause and queued/pending edits are preserved; the bridge is
     * not woken.
     */
    public List<StandaloneRegion.FastDualSaveResult> saveDual(String regionId, Path dir) throws IOException {
        if (dir == null) {
            throw new IllegalArgumentException("snapshot directory required");
        }
        List<StandaloneRegion> targets = selected(regionId);
        Path base = dir.toAbsolutePath().normalize();
        Files.createDirectories(base);
        List<StandaloneRegion.FastDualSaveResult> out = new ArrayList<>();
        for (StandaloneRegion r : targets) {
            out.add(r.saveFastSnapshotDual(base.resolve(snapshotFileName(r.id()))));
        }
        return out;
    }

    /** Alias of {@link #saveDual(String, Path)}: dual hot + gzip save for the selected regions. */
    public List<StandaloneRegion.FastDualSaveResult> saveSnapshotDual(String regionId, Path dir) throws IOException {
        return saveDual(regionId, dir);
    }

    /**
     * Pure unload: closes the runtime and releases the engine/map for each selected region. Writes
     * nothing to disk, saves nothing and leaves the virtual world classification untouched. The
     * event bridge is not woken; pending positions for unloaded regions are handled by the normal
     * tick/drain policy on the next flush.
     */
    public List<StandaloneRegion.UnloadResult> unload(String regionId) {
        List<StandaloneRegion.UnloadResult> out = new ArrayList<>();
        for (StandaloneRegion r : selected(regionId)) {
            out.add(r.unload());
        }
        return out;
    }

    /**
     * Convenience only: saves all selected regions first (so a save failure leaves every region
     * loaded), then performs the separate pure {@link #unload(String)}. The returned results
     * describe the saves; unloading is pure release.
     */
    public List<StandaloneRegion.FastSaveResult> saveSnapshotAndUnload(String regionId, Path dir) throws IOException {
        List<StandaloneRegion.FastSaveResult> saved = saveSnapshot(regionId, dir);
        for (StandaloneRegion r : selected(regionId)) {
            r.unload();
        }
        return saved;
    }

    /**
     * Convenience dual variant: saves all selected regions in dual form first (a failure leaves
     * every region loaded), then performs the separate pure {@link #unload(String)}. The returned
     * results describe the dual saves; unloading is pure release.
     */
    public List<StandaloneRegion.FastDualSaveResult> saveSnapshotAndUnloadDual(String regionId, Path dir)
            throws IOException {
        List<StandaloneRegion.FastDualSaveResult> saved = saveDual(regionId, dir);
        for (StandaloneRegion r : selected(regionId)) {
            r.unload();
        }
        return saved;
    }

    /** Alias of {@link #saveSnapshotAndUnloadDual(String, Path)}. */
    public List<StandaloneRegion.FastDualSaveResult> saveDualAndUnload(String regionId, Path dir) throws IOException {
        return saveSnapshotAndUnloadDual(regionId, dir);
    }

    /** Region ids that currently have a loaded runtime, in configuration order. */
    public List<String> loadedRegionIds() {
        List<String> out = new ArrayList<>();
        for (StandaloneRegion r : regions.values()) {
            if (r.loaded()) {
                out.add(r.id());
            }
        }
        return out;
    }

    /**
     * Region ids whose runtime is currently rebuilding its baseline ({@code RESYNCING}), in
     * configuration order. A queue-full fence recovers automatically from the virtual world; this
     * lets upper layers route diagnostics/queries to the affected StarMaps without polling each
     * region. During a user pause the automatic rebuild is deferred (still reported here) until
     * {@link #resume(String)}.
     */
    public List<String> resyncingRegionIds() {
        List<String> out = new ArrayList<>();
        for (StandaloneRegion r : regions.values()) {
            if (r.isResyncing()) {
                out.add(r.id());
            }
        }
        return out;
    }

    /** Region ids whose worker is paused (user pause and/or internal save pause), in configuration order. */
    public List<String> pausedRegionIds() {
        List<String> out = new ArrayList<>();
        for (StandaloneRegion r : regions.values()) {
            if (r.isWorkerPaused()) {
                out.add(r.id());
            }
        }
        return out;
    }

    /** Recovery warnings (e.g. deep-copy fallback) currently attached to regions, in configuration order. */
    public List<String> recoveryWarnings() {
        List<String> out = new ArrayList<>();
        for (StandaloneRegion r : regions.values()) {
            String w = r.recoveryWarning();
            if (w != null) {
                out.add(r.id() + ": " + w);
            }
        }
        return out;
    }

    /** One recovery/state line per region (region id, status, autoResyncs, warning, lastFailure). */
    public List<String> recoveryLines() {
        List<String> out = new ArrayList<>();
        for (StandaloneRegion r : regions.values()) {
            out.add(r.recoveryLine());
        }
        return out;
    }

    private List<StandaloneRegion> selected(String regionId) {
        if (regionId == null || regionId.isBlank() || "all".equalsIgnoreCase(regionId)) {
            return new ArrayList<>(regions.values());
        }
        StandaloneRegion r = regions.get(regionId);
        if (r == null) {
            throw new IllegalArgumentException("unknown region '" + regionId + "' (known: " + regions.keySet() + ")");
        }
        return List.of(r);
    }

    // ------------------------------------------------------------------
    // queries / diagnostics
    // ------------------------------------------------------------------

    public SealQueryResult queryAt(int x, int y, int z) {
        StandaloneRegion r = regionAt(x, y, z);
        if (r == null) {
            return new SealQueryResult.Unavailable("OUT_OF_REGION", -1, -1, 0);
        }
        return r.query(x, y, z);
    }

    public List<String> groupLines(String regionId, int limit) {
        List<String> out = new ArrayList<>();
        for (StandaloneRegion r : selected(regionId)) {
            out.addAll(r.groupLines(limit));
        }
        if (out.isEmpty()) {
            out.add("(no active groups)");
        }
        return out;
    }

    public List<String> verifyLines(String regionId) {
        List<String> out = new ArrayList<>();
        for (StandaloneRegion r : selected(regionId)) {
            StandaloneRegion.VerifyResult v = r.verify();
            out.add("region=" + r.id() + " verify=" + (v.ok() ? "OK" : "FAIL") + " oraclePartition="
                    + (v.oraclePartitionEqual() ? "equal" : "MISMATCH") + " ms=" + v.ms()
                    + (v.problems().isEmpty() ? "" : " problems=" + v.problems()));
        }
        return out;
    }

    public boolean verifyAllOk(String regionId) {
        for (StandaloneRegion r : selected(regionId)) {
            if (!r.verify().ok()) {
                return false;
            }
        }
        return true;
    }

    public List<String> statusLines() {
        List<String> out = new ArrayList<>();
        out.add(String.format(Locale.ROOT, "world=%s grid=%dx%dx%d regions=%d queue=%d coalesceWindowMs=%.0f",
                world.name(), world.sizeX(), world.sizeY(), world.sizeZ(), regions.size(), queueCapacity,
                bridge.coalescer().windowNanos() / 1_000_000.0));
        for (StandaloneRegion r : regions.values()) {
            out.add(r.statusLine());
        }
        out.add("recovery: resyncing=" + resyncingRegionIds() + " paused=" + pausedRegionIds()
                + " warnings=" + recoveryWarnings());
        out.add("bridge: " + bridge.statsLine());
        out.add("backlog: " + syncBacklogLine());
        return out;
    }

    @Override
    public void close() {
        for (StandaloneRegion r : regions.values()) {
            try {
                r.unload();
            } catch (Throwable ignored) {
            }
        }
    }

    // ------------------------------------------------------------------
    // structure edit generators (world coordinates, deterministic)
    // ------------------------------------------------------------------

    /**
     * Room shape: a stone shell of outer side {@code side} (odd, >= 3) around the centre, with the
     * interior passable, plus a passable air buffer of 2 cells around the shell so the room never
     * touches the world/region boundary. Mirrors the plugin's buildRoom5/buildRoom9 intent
     * (side 5 -> A=27, side 9 -> A=343), with an explicit air buffer.
     */
    public static List<BlockEdit> roomEdits(int cx, int cy, int cz, int side) {
        if (side < 3 || (side & 1) == 0) {
            throw new IllegalArgumentException("room side must be odd and >= 3, got " + side);
        }
        int half = side / 2;
        int buffer = half + 2;
        List<BlockEdit> edits = new ArrayList<>();
        for (int x = cx - buffer; x <= cx + buffer; x++) {
            for (int y = cy - buffer; y <= cy + buffer; y++) {
                for (int z = cz - buffer; z <= cz + buffer; z++) {
                    int ax = Math.abs(x - cx), ay = Math.abs(y - cy), az = Math.abs(z - cz);
                    if (ax <= half && ay <= half && az <= half) {
                        boolean shell = ax == half || ay == half || az == half;
                        edits.add(new BlockEdit(x, y, z, shell));
                    } else {
                        edits.add(new BlockEdit(x, y, z, false));
                    }
                }
            }
        }
        return edits;
    }

    /** Inverse of {@link #roomEdits}: every cell of the shell, interior and air buffer becomes passable. */
    public static List<BlockEdit> destroyEdits(int cx, int cy, int cz, int side) {
        if (side < 3 || (side & 1) == 0) {
            throw new IllegalArgumentException("room side must be odd and >= 3, got " + side);
        }
        int buffer = side / 2 + 2;
        return clearEdits(cx, cy, cz, buffer);
    }

    public static List<BlockEdit> clearEdits(int cx, int cy, int cz, int radius) {
        if (radius < 0) {
            throw new IllegalArgumentException("radius must be >= 0");
        }
        List<BlockEdit> edits = new ArrayList<>();
        for (int x = cx - radius; x <= cx + radius; x++) {
            for (int y = cy - radius; y <= cy + radius; y++) {
                for (int z = cz - radius; z <= cz + radius; z++) {
                    edits.add(new BlockEdit(x, y, z, false));
                }
            }
        }
        return edits;
    }
}
