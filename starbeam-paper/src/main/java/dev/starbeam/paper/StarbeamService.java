package dev.starbeam.paper;

import dev.starbeam.engine.BinaryStarMap;
import dev.starbeam.engine.SealEngine;
import dev.starbeam.engine.runtime.StarbeamRuntime;
import static dev.starbeam.paper.Messages.tr;
import dev.starbeam.paper.api.BlockStateOracle;
import dev.starbeam.paper.compat.SchedulerCompat;
import org.bukkit.Bukkit;
import org.bukkit.Location;
import org.bukkit.World;
import org.bukkit.block.Block;
import org.bukkit.plugin.java.JavaPlugin;

import java.io.File;
import java.io.IOException;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.UUID;

/**
 * Multi-domain facade: owns any number of independent star maps bound to world-coordinate regions
 * (BentoBox islands, explicit config regions, or the legacy single-domain mode). Every region has
 * its own BinaryStarMap dimensions, SealEngine, StarbeamRuntime worker, .sbm/group archive and
 * admin load/unload state. Block events are routed purely by world coordinates to the containing
 * region; ownership/island binding is metadata for discovery, load/unload policy and API only.
 *
 * <p><b>Save/unload lifecycle (v1.1 fast cold load).</b> {@link #loadRegion(String)} cold-loads
 * the region's hot fast snapshot first, then its gzip archive if the hot file is missing/unusable
 * (falling back to .sbm warm-load / world baseline).
 * {@link #saveRegion(String)} / {@link #saveAllRegions()} / {@link #saveRegionsOwnedBy(String)}
 * are the save-only paths: by default they persist the <b>dual</b> fast snapshot (hot
 * {@code .sbsnap} + gzip {@code .sbsnap.gz} archive) and keep the region loaded. They are the
 * "save terminal" alternative to unloading for player-logout and idle/unload-threshold callers;
 * {@link #saveRegionHotOnly(String)} remains available for the raw-only primitive.
 * {@link #unloadRegion(String)} / {@link #unloadAllRegions()} are pure unloads: they release
 * memory and never write any snapshot or archive. {@link #saveAndUnloadRegion(String)} /
 * {@link #saveAndUnloadAllRegions()} keep the old combined save-then-unload behavior.</p>
 */
public final class StarbeamService {
    /** Raised when island/protection settings make valid, non-overlapping star-map regions impossible. */
    public static final class RegionLayoutException extends IllegalStateException {
        public RegionLayoutException(String message) {
            super(message);
        }
    }

    public record WorldEdit(int x, int y, int z, org.bukkit.Material material) {
    }

    /**
     * Outcome of a save-only lifecycle operation for one region. A successful save writes the
     * region's <b>dual</b> fast snapshot (hot {@code .sbsnap} + gzip {@code .sbsnap.gz} archive) and
     * leaves the service loaded, queryable and editable; no memory is released. The legacy
     * {@link #bytes()} / {@link #file()} accessors denote the hot raw file; {@link #archiveBytes()} /
     * {@link #archiveFile()} denote the compressed archive and {@link #archiveSaved()} says whether
     * the dual save wrote both. Use {@link #line()} for a one-line command/log summary.
     */
    public record RegionSaveResult(String regionId, boolean saved, long millis, long bytes,
                                   long revision, long epoch, String file, String error,
                                   String archiveFile, long archiveBytes, long archiveMillis,
                                   boolean archiveSaved) {
        /** Backward-compatible constructor for hot-only results and failures. */
        public RegionSaveResult(String regionId, boolean saved, long millis, long bytes,
                                long revision, long epoch, String file, String error) {
            this(regionId, saved, millis, bytes, revision, epoch, file, error, "-", -1L, 0L, false);
        }

        /** Alias for the hot raw snapshot bytes. */
        public long rawBytes() {
            return bytes;
        }

        public String rawFile() {
            return file;
        }

        public long hotBytes() {
            return bytes;
        }

        public String hotFile() {
            return file;
        }

        public String line() {
            if (saved) {
                if (archiveSaved) {
                    return "region " + regionId + " saved (dual fast snapshot: hot .sbsnap + gzip archive; "
                            + "still loaded, memory retained): bytes=" + bytes + " archiveBytes=" + archiveBytes
                            + " ms=" + millis + " archiveMs=" + archiveMillis + " rev=" + revision
                            + " epoch=" + epoch + " file=" + file + " archive=" + archiveFile;
                }
                return "region " + regionId + " saved (hot fast snapshot only; still loaded, memory retained): "
                        + "bytes=" + bytes + " ms=" + millis + " rev=" + revision + " epoch=" + epoch
                        + " file=" + file;
            }
            return "region " + regionId + " save FAILED (still loaded; previous files kept): " + error;
        }

        static RegionSaveResult failure(String regionId, String error) {
            return new RegionSaveResult(regionId, false, 0L, -1L, -1L, -1L, "-",
                    error == null ? "unknown" : error);
        }

        static RegionSaveResult fromDual(String regionId, RegionService.DualSaveResult r) {
            return new RegionSaveResult(regionId, r.saved(), r.millis(), r.rawBytes(), r.revision(),
                    r.epoch(), r.rawFile(), r.error(), r.archiveFile(), r.archiveBytes(),
                    r.archiveMillis(), r.saved());
        }

        static RegionSaveResult fromHot(String regionId, RegionService.FastSaveResult r) {
            return new RegionSaveResult(regionId, r.saved(), r.millis(), r.bytes(), r.revision(),
                    r.epoch(), r.file(), r.error());
        }
    }

    /** One region binding. {@code service == null} means unloaded (no map/engine/runtime memory). */
    public static final class Region {
        public final String id;
        public final String worldName;
        public int originX, originY, originZ;
        public final int sizeX, sizeY, sizeZ;
        public final String owner;
        public final String islandId;
        public final boolean explicit;
        /** True for a BentoBox island binding (must cover its protection range). */
        public boolean island;
        public int protectionRange;
        public int islandCenterX, islandCenterY, islandCenterZ;
        public DomainConfig cfg;
        public volatile RegionService service;

        Region(String id, String worldName, int ox, int oy, int oz, int sx, int sy, int sz,
               String owner, String islandId, boolean explicit) {
            this.id = id;
            this.worldName = worldName;
            this.originX = ox;
            this.originY = oy;
            this.originZ = oz;
            this.sizeX = sx;
            this.sizeY = sy;
            this.sizeZ = sz;
            this.owner = owner;
            this.islandId = islandId;
            this.explicit = explicit;
        }

        public boolean loaded() {
            return service != null;
        }

        public boolean ready() {
            RegionService s = service;
            return s != null && s.ready();
        }

        public boolean contains(int x, int y, int z) {
            return x >= originX && x < originX + sizeX
                    && y >= originY && y < originY + sizeY
                    && z >= originZ && z < originZ + sizeZ;
        }

        public String boundsString() {
            return "[" + originX + ".." + (originX + sizeX - 1) + ", "
                    + originY + ".." + (originY + sizeY - 1) + ", "
                    + originZ + ".." + (originZ + sizeZ - 1) + "] " + sizeX + "x" + sizeY + "x" + sizeZ;
        }
    }

    private final JavaPlugin plugin;
    private final SchedulerCompat scheduler;
    private final DomainConfig cfg;
    private final BentoBoxHook bento;
    private final BlockStateOracleRegistry oracles;
    private final PlacementPerfTracker perfTracker;
    private World world;
    private final LinkedHashMap<String, Region> regions = new LinkedHashMap<>();
    private Region primary;
    private boolean initialized;
    private long scanMillis;
    private long lastBatchAtMillis;
    private String lastBuild = "-";
    private SealEngine.BatchResult lastResult;
    private volatile SyncBridge syncBridge;

    /**
     * Event-bridge hook implemented by {@link StarbeamListener}: queues event-style world syncs
     * into the coalescing pending set and reports its metrics. {@code null} before the listener is
     * registered (fallback: direct, non-retried sync).
     */
    public interface SyncBridge {
        /** Main-thread only: add world positions to the coalescing pending set. */
        void enqueueWorldLocations(List<int[]> locations);

        /** One-line metrics for {@code /starbeam status}. */
        String statsLine();

        /**
         * Expedite pending work (reset retry backoff, schedule next-tick flush) after the runtime
         * was resumed or a region was loaded/reloaded/resynced. No-op when nothing is pending.
         */
        void wake();
    }

    /** Result of one event-bridge sync call: positions that could not be confirmed and must be retried. */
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

    /** Per-position classification used by the listener before it enters the perf tracker / sync. */
    public static final class QuiescenceSplit {
        /** Positions in loaded, quiescent regions: safe to diff against the map now. */
        public final List<int[]> runnable = new ArrayList<>();
        /** Positions in loaded regions that are busy/rebuilding/not ready: keep pending. */
        public final List<int[]> deferred = new ArrayList<>();
        /** Positions in unloaded, unknown or terminally failed regions: safe to drop. */
        public int unloaded;
    }

    public StarbeamService(JavaPlugin plugin, DomainConfig cfg, BentoBoxHook bento) {
        this.plugin = plugin;
        SchedulerCompat shared = plugin instanceof StarbeamPlugin sp ? sp.scheduler() : null;
        this.scheduler = shared != null ? shared : SchedulerCompat.create(plugin);
        this.cfg = cfg;
        this.bento = bento;
        this.oracles = new BlockStateOracleRegistry(plugin);
        this.perfTracker = new PlacementPerfTracker(plugin, cfg);
        this.world = Bukkit.getWorld(cfg.world);
    }

    // ------------------------------------------------------------------
    // mode / binding setup
    // ------------------------------------------------------------------
    private boolean isMulti() {
        return !"single".equalsIgnoreCase(cfg.regionMode);
    }

    public String mode() {
        return isMulti() ? cfg.regionMode : "single";
    }

    public boolean ready() {
        if (!initialized || world == null) {
            return false;
        }
        if (!isMulti()) {
            return primary != null && primary.ready();
        }
        return true; // bindings exist; individual regions may be lazily loaded/unloaded
    }

    /** Initialises bindings (single region or BentoBox/explicit regions). Retries are driven by plugin. */
    public boolean init() {
        if (world == null) {
            world = Bukkit.getWorld(cfg.world);
        }
        if (world == null) {
            plugin.getLogger().severe("Starbeam: world not found: " + cfg.world);
            return false;
        }
        if (initialized) {
            return true;
        }
        if (!isMulti()) {
            Region r = new Region("default", cfg.world, cfg.originX, cfg.originY, cfg.originZ,
                    cfg.domainSizeX, cfg.domainSizeY, cfg.domainSizeZ, null, null, true);
            r.cfg = cfg.copyForSingle();
            DomainConfig rc = r.cfg;
            RegionService rs = new RegionService(plugin, rc, bento, oracles, perfTracker);
            boolean ok = rs.init();
            if (!ok) {
                return false;
            }
            r.service = rs;
            r.originX = rs.originX();
            r.originY = rs.originY();
            r.originZ = rs.originZ();
            lastBuild = rs.lastBuild();
            scanMillis = Math.max(scanMillis, rs.scanMillis());
            lastBatchAtMillis = Math.max(lastBatchAtMillis, rs.lastBatchAtMillis());
            regions.put(r.id, r);
            primary = r;
            initialized = true;
            return true;
        }
        // explicit config regions first (they win routing on overlap), then BentoBox islands.
        for (DomainConfig.RegionDef def : cfg.regionList) {
            String wid = def.world == null ? cfg.world : def.world;
            int sx = DomainConfig.pageRound(def.sizeX);
            int sy = DomainConfig.pageRound(def.sizeY);
            int sz = DomainConfig.pageRound(def.sizeZ);
            addRegionBinding(def.id, wid, def.originX, def.originY, def.originZ, sx, sy, sz,
                    def.owner, def.islandId, true);
        }
        if (bento.available() && ("islands".equalsIgnoreCase(cfg.regionMode) || "multi".equalsIgnoreCase(cfg.regionMode))) {
            for (BentoBoxHook.IslandInfo isl : bento.islands(world)) {
                if (isl == null || isl.world == null || !isl.world.equals(world.getName())) {
                    continue;
                }
                if (isl.deleted) {
                    plugin.getLogger().info("Skipping deleted BentoBox island record: " + isl.uniqueId);
                    continue;
                }
                addIslandBinding(isl);
            }
        }
        validateRegionLayoutOrCrash();
        primary = regions.isEmpty() ? null : regions.values().iterator().next();
        initialized = true;
        plugin.getLogger().info("Multi-region mode=" + mode() + ": bindings=" + regions.size()
                + " preload=" + cfg.regionPreload + " preloadOwners=" + cfg.preloadOwners
                + " " + regionSummaryLine());
        for (Region r : new ArrayList<>(regions.values())) {
            boolean ownerPreload = r.owner != null && cfg.preloadOwners.stream()
                    .anyMatch(u -> u.equalsIgnoreCase(r.owner));
            if (cfg.regionPreload || ownerPreload) {
                loadRegion(r.id);
            }
        }
        return true;
    }

    /**
     * Builds one island binding. The map must fully contain the island's BentoBox protection
     * box (center +/- protectionRange in X/Z). auto-size grows X/Z only to satisfy that minimum
     * (plus margin), never beyond 1024. Overlap with other maps is rejected by validateRegionLayout.
     */
    private Region addIslandBinding(BentoBoxHook.IslandInfo isl) {
        String rid = sanitizeId("island-" + (isl.uniqueId == null || isl.uniqueId.isBlank()
                ? (isl.owner == null ? "unknown" : isl.owner) : isl.uniqueId));
        if (regionById(rid) != null) {
            return regionById(rid);
        }
        int prot = Math.max(0, isl.protectionRange);
        int sx = cfg.regionSizeX, sy = cfg.regionSizeY, sz = cfg.regionSizeZ;
        // Origin = center - size/2 and size is even: to contain [center-prot, center+prot]
        // inclusively we need size/2 >= prot+1 on each horizontal axis.
        int minSx = DomainConfig.pageRound(2 * (prot + 1 + cfg.regionMargin));
        int minSz = DomainConfig.pageRound(2 * (prot + 1 + cfg.regionMargin));
        if (cfg.regionAutoSize) {
            sx = Math.max(sx, minSx);
            sz = Math.max(sz, minSz);
        }
        if (sx > 1024 || sz > 1024 || minSx > 1024 || minSz > 1024) {
            fatalRegionLayout(tr("fatal.too_large", rid, prot, cfg.regionMargin, minSx, minSz));
        }
        int ox = isl.centerX - sx / 2;
        int oy = isl.centerY - sy / 2;
        int oz = isl.centerZ - sz / 2;
        Region r = addRegionBinding(rid, cfg.world, ox, oy, oz, sx, sy, sz,
                isl.owner == null || "-".equals(isl.owner) ? null : isl.owner, isl.uniqueId, false);
        r.island = true;
        r.protectionRange = prot;
        r.islandCenterX = isl.centerX;
        r.islandCenterY = isl.centerY;
        r.islandCenterZ = isl.centerZ;
        return r;
    }

    /**
     * Product invariant for the managed world: every island map fully contains its island's
     * protection range, and all region boxes (islands + explicit bindings) are pairwise disjoint.
     * A violation is a server-owner configuration error and stops the server with a clear reason.
     */
    private void validateRegionLayoutOrCrash() {
        List<Region> list = new ArrayList<>(regions.values());
        for (Region r : list) {
            if (!r.island) {
                continue;
            }
            int p = r.protectionRange;
            int cx = r.islandCenterX, cz = r.islandCenterZ;
            boolean covers = r.contains(cx, r.islandCenterY, cz)
                    && r.contains(cx - p, r.islandCenterY, cz - p)
                    && r.contains(cx + p, r.islandCenterY, cz + p)
                    && r.contains(cx + p, r.islandCenterY, cz - p);
            if (!covers) {
                fatalRegionLayout(tr("fatal.coverage", r.id, r.boundsString(), cx, r.islandCenterY, cz, p,
                        DomainConfig.pageRound(2 * (p + 1 + cfg.regionMargin)),
                        DomainConfig.pageRound(2 * (p + 1 + cfg.regionMargin))));
            }
        }
        for (int i = 0; i < list.size(); i++) {
            Region a = list.get(i);
            for (int j = i + 1; j < list.size(); j++) {
                Region b = list.get(j);
                if (overlaps3D(a, b)) {
                    fatalRegionLayout(tr("fatal.overlap", a.id, a.boundsString(), b.id, b.boundsString()));
                }
            }
        }
    }

    private static boolean overlaps3D(Region a, Region b) {
        return a.originX < b.originX + b.sizeX && b.originX < a.originX + a.sizeX
                && a.originY < b.originY + b.sizeY && b.originY < a.originY + a.sizeY
                && a.originZ < b.originZ + b.sizeZ && b.originZ < a.originZ + a.sizeZ;
    }

    private void fatalRegionLayout(String reason) {
        String msg = tr("fatal.layout", reason);
        plugin.getLogger().severe("======================================================================");
        plugin.getLogger().severe("Starbeam FATAL: " + msg);
        plugin.getLogger().severe("======================================================================");
        try {
            plugin.getServer().shutdown();
        } catch (Throwable t) {
            plugin.getLogger().severe("Server shutdown request failed: " + t);
        }
        throw new RegionLayoutException(msg);
    }

    private Region addRegionBinding(String requestedId, String worldName, int ox, int oy, int oz,
                                    int sx, int sy, int sz, String owner, String islandId, boolean explicit) {
        String id = sanitizeId(requestedId);
        if (id.isEmpty()) {
            id = "region";
        }
        if (regionById(id) != null) {
            int n = 2;
            while (regionById(id + "-" + n) != null) {
                n++;
            }
            id = id + "-" + n;
        }
        // Clamp size and keep the region inside the 10-bit world-coordinate packing limits.
        sx = DomainConfig.pageRound(sx);
        sy = DomainConfig.pageRound(sy);
        sz = DomainConfig.pageRound(sz);
        DomainConfig rc = cfg.copyForRegion(id, ox, oy, oz, sx, sy, sz, cfg.testX, cfg.testY, cfg.testZ);
        // If the global test center is not in this region, use the region centre for test commands.
        if (!(cfg.testX >= ox && cfg.testX < ox + sx && cfg.testZ >= oz && cfg.testZ < oz + sz)) {
            rc.testX = ox + sx / 2;
            rc.testY = oy + sy / 2;
            rc.testZ = oz + sz / 2;
        }
        Region r = new Region(id, worldName, ox, oy, oz, sx, sy, sz, owner, islandId, explicit);
        r.cfg = rc;
        regions.put(id, r);
        return r;
    }

    private static String sanitizeId(String raw) {
        if (raw == null) {
            return "region";
        }
        StringBuilder sb = new StringBuilder();
        for (char ch : raw.toLowerCase(Locale.ROOT).toCharArray()) {
            if ((ch >= 'a' && ch <= 'z') || (ch >= '0' && ch <= '9') || ch == '_' || ch == '-' || ch == '.') {
                sb.append(ch);
            } else {
                sb.append('-');
            }
        }
        return sb.toString();
    }

    // ------------------------------------------------------------------
    // region lookup / routing
    // ------------------------------------------------------------------
    public World world() {
        return world;
    }

    public DomainConfig config() {
        return cfg;
    }

    public PlacementPerfTracker perfTracker() {
        return perfTracker;
    }

    public List<Region> regions() {
        return new ArrayList<>(regions.values());
    }

    public Region regionById(String id) {
        return id == null ? null : regions.get(id);
    }

    public Region primaryRegion() {
        if (primary != null && regionById(primary.id) != null) {
            return primary;
        }
        return regions.isEmpty() ? null : regions.values().iterator().next();
    }

    public Region regionAt(World w, int x, int y, int z) {
        if (w == null || !w.getName().equals(cfg.world)) {
            return null;
        }
        for (Region r : regions.values()) {
            if (r.contains(x, y, z)) {
                return r;
            }
        }
        return null;
    }

    public Region regionAt(Location l) {
        return l == null ? null : regionAt(l.getWorld(), l.getBlockX(), l.getBlockY(), l.getBlockZ());
    }

    /** Region covering the configured test area; in single mode this is the default region. */
    public Region testRegion() {
        if (world == null) {
            return null;
        }
        Region r = regionAt(world, cfg.testX, cfg.testY, cfg.testZ);
        if (r != null) {
            return r;
        }
        return isMulti() ? null : primary;
    }

    /** Region used by legacy commands (groups/audit/runtime) and self-test. */
    private Region activeRegion() {
        Region t = testRegion();
        if (t != null) {
            ensureLoaded(t);
            return t;
        }
        for (Region r : regions.values()) {
            if (r.loaded()) {
                return r;
            }
        }
        Region p = primaryRegion();
        if (p != null) {
            ensureLoaded(p);
        }
        return p;
    }

    private RegionService ensureLoaded(Region r) {
        if (r == null) {
            return null;
        }
        if (r.service == null) {
            loadRegionInternal(r);
        }
        return r.service;
    }

    /** True when the coordinate is inside some configured region (loaded or not). */
    public boolean covers(World w, int x, int y, int z) {
        return regionAt(w, x, y, z) != null;
    }

    public long localOf(int wx, int wy, int wz) {
        Region r = regionAt(world, wx, wy, wz);
        if (r == null) {
            return -1L;
        }
        int lx = wx - r.originX, ly = wy - r.originY, lz = wz - r.originZ;
        if (lx < 0 || ly < 0 || lz < 0 || lx >= r.sizeX || ly >= r.sizeY || lz >= r.sizeZ) {
            return -1L;
        }
        return BinaryStarMap.pack(lx, ly, lz);
    }

    /** World coordinates of a local position from the active (test/primary) region. */
    public int[] worldOf(long local) {
        RegionService s = activeService();
        if (s != null) {
            return s.worldOf(local);
        }
        Region r = primaryRegion();
        int[] out = new int[3];
        if (r != null) {
            out[0] = BinaryStarMap.px(local) + r.originX;
            out[1] = BinaryStarMap.py(local) + r.originY;
            out[2] = BinaryStarMap.pz(local) + r.originZ;
        }
        return out;
    }

    // ------------------------------------------------------------------
    // load / unload / lifecycle (admin + external API)
    // ------------------------------------------------------------------
    public synchronized String loadRegion(String id) {
        Region r = regionById(id);
        if (r == null) {
            return tr("region.load.no_such", id);
        }
        if (r.service != null) {
            return tr("region.load.already", id, r.service.statusLine());
        }
        long t = System.nanoTime();
        boolean ok = loadRegionInternal(r);
        long ms = (System.nanoTime() - t) / 1_000_000L;
        if (!ok) {
            return tr("region.load.failed", id);
        }
        return tr("region.load.done", id, ms, r.service.statusLine());
    }

    private boolean loadRegionInternal(Region r) {
        if (r.service != null) {
            return true;
        }
        if (world == null || !world.getName().equals(r.worldName)) {
            return false;
        }
        try {
            RegionService rs = new RegionService(plugin, r.cfg, bento, oracles, perfTracker);
            long t = System.nanoTime();
            boolean ok = rs.init();
            if (!ok) {
                return false;
            }
            r.service = rs;
            scanMillis = Math.max(scanMillis, rs.scanMillis());
            lastBatchAtMillis = Math.max(lastBatchAtMillis, rs.lastBatchAtMillis());
            lastBuild = rs.lastBuild();
            plugin.getLogger().info("Region " + r.id + " loaded: " + r.boundsString() + " rev="
                    + rs.engine().revision() + " A=" + rs.engine().aCount() + " groups="
                    + rs.engine().activeGroups() + " build=" + rs.lastBuild()
                    + " initMs=" + ((System.nanoTime() - t) / 1_000_000L));
            wakeSyncBridge(); // a newly loaded region is quiescent: flush pending positions now
            return true;
        } catch (Throwable t) {
            plugin.getLogger().warning("Region " + r.id + " load failed: " + t);
            return false;
        }
    }

    /**
     * Pure unload (save/unload separation): closes the region runtime and releases the
     * map/engine/runtime from memory. It does <b>not</b> write any fast snapshot, .sbm, group
     * archive or other file to disk.
     *
     * <p>This is intentionally different from the old auto-saving unload: callers that need the
     * region's state to survive a later {@link #loadRegion(String)} must first call
     * {@link #saveRegion(String)} (the save-only path). For the legacy combined behavior use
     * {@link #saveAndUnloadRegion(String)}. A pure unload followed by a load restores the last
     * saved checkpoint if one exists, otherwise it rebuilds from the world baseline.</p>
     */
    public synchronized String unloadRegion(String id) {
        Region r = regionById(id);
        if (r == null) {
            return tr("region.remove.no_such", id);
        }
        if (r.service == null) {
            return tr("region.unload.not_loaded", id);
        }
        RegionService rs = r.service;
        try {
            if (rs.runtime() != null) {
                rs.runtime().close();
            }
        } catch (Throwable ignored) {
        }
        r.service = null;
        plugin.getLogger().info("Region " + id + " unloaded (pure unload: no disk write; map/engine/runtime released)");
        wakeSyncBridge(); // drop pending positions of the unloaded region without waiting for backoff
        return tr("region.unload.done", id, "");
    }

    public synchronized String unloadAllRegions() {
        List<String> ids = new ArrayList<>(regions.keySet());
        int n = 0;
        for (String id : ids) {
            Region r = regionById(id);
            if (r != null && r.service != null) {
                unloadRegion(id);
                n++;
            }
        }
        return tr("region.unloadall.done", n);
    }

    /**
     * Save-only lifecycle path for one region: writes its <b>dual</b> fast snapshot (hot
     * {@code .sbsnap} + gzip {@code .sbsnap.gz} archive in one pause window) and leaves it loaded,
     * queryable and editable (map/engine/runtime memory is retained). This is the "save terminal"
     * alternative to unloading for player logout, idle/unload-threshold or other retirement paths:
     * persist the checkpoint here, and call {@link #unloadRegion(String)} separately if/when the
     * memory should actually be released.
     *
     * <p>Never loads an unloaded region: a missing or unloaded region returns a failed
     * {@link RegionSaveResult} without changing state. A {@code null} id targets the active/test
     * region when it is loaded, otherwise the first loaded region (never an implicit load).</p>
     */
    public synchronized RegionSaveResult saveRegion(String id) {
        return saveRegionInternal(id, true);
    }

    /**
     * Explicit alias of {@link #saveRegion(String)}: dual fast snapshot (hot raw + gzip archive),
     * save-only, region stays loaded.
     */
    public synchronized RegionSaveResult saveRegionDual(String id) {
        return saveRegionInternal(id, true);
    }

    /**
     * Low-level save-only path that writes only the hot raw {@code .sbsnap} (no gzip archive
     * update). Prefer {@link #saveRegion(String)} / {@link #saveRegionDual(String)}; this exists
     * for diagnostics and callers that specifically want the hot-only primitive.
     */
    public synchronized RegionSaveResult saveRegionHotOnly(String id) {
        return saveRegionInternal(id, false);
    }

    private RegionSaveResult saveRegionInternal(String id, boolean dual) {
        Region r;
        String rid;
        if (id == null) {
            Region test = testRegion();
            if (test != null && test.service != null) {
                r = test;
            } else {
                r = null;
                for (Region candidate : regions.values()) {
                    if (candidate.service != null) {
                        r = candidate;
                        break;
                    }
                }
                if (r == null) {
                    r = test != null ? test : primaryRegion();
                }
            }
            rid = r == null ? "?" : r.id;
        } else {
            rid = id;
            r = regionById(id);
        }
        if (r == null) {
            return RegionSaveResult.failure(rid, tr("region.unload.no_such", rid));
        }
        RegionService rs = r.service;
        if (rs == null) {
            return RegionSaveResult.failure(rid, tr("region.unload.not_loaded", rid));
        }
        if (!rs.ready()) {
            return RegionSaveResult.failure(rid, "not ready: "
                    + (rs.runtime() == null ? "runtime=null" : rs.runtime().statsLine()));
        }
        RegionSaveResult result;
        if (dual) {
            RegionService.DualSaveResult dr = rs.saveFastSnapshotDual();
            if (dr.saved()) {
                plugin.getLogger().info("Region " + rid + " " + dr.describe());
            } else {
                plugin.getLogger().warning("Region " + rid + " " + dr.describe());
            }
            result = RegionSaveResult.fromDual(rid, dr);
        } else {
            RegionService.FastSaveResult fr = rs.saveFastSnapshot();
            if (fr.saved()) {
                plugin.getLogger().info("Region " + rid + " " + fr.describe());
            } else {
                plugin.getLogger().warning("Region " + rid + " " + fr.describe());
            }
            result = RegionSaveResult.fromHot(rid, fr);
        }
        wakeSyncBridge(); // the save pause is over: pending positions may flush now
        return result;
    }

    /**
     * Save-only path for all currently loaded regions (see {@link #saveRegion(String)}): each
     * region is snapshotted and stays loaded. Unloaded regions are skipped and are not loaded.
     */
    public synchronized List<RegionSaveResult> saveAllRegions() {
        List<RegionSaveResult> out = new ArrayList<>();
        for (Region r : regions.values()) {
            if (r.service != null) {
                out.add(saveRegion(r.id));
            }
        }
        return out;
    }

    /**
     * Save-only path for all loaded regions owned by a player (player-logout / owner-offline
     * paths). Keeps every region loaded; pair with {@link #unloadRegion(String)} later to release
     * memory. Accepts the owner UUID string stored on island bindings.
     */
    public synchronized List<RegionSaveResult> saveRegionsOwnedBy(String owner) {
        List<RegionSaveResult> out = new ArrayList<>();
        if (owner == null || owner.isBlank()) {
            return out;
        }
        for (Region r : regions.values()) {
            if (r.owner != null && r.owner.equalsIgnoreCase(owner) && r.service != null) {
                out.add(saveRegion(r.id));
            }
        }
        return out;
    }

    public synchronized List<RegionSaveResult> saveRegionsOwnedBy(UUID ownerId) {
        return ownerId == null ? List.of() : saveRegionsOwnedBy(ownerId.toString());
    }

    /**
     * Legacy combined save+unload behavior: saves the dual fast snapshot (hot + gzip archive; the
     * primary checkpoint), then when {@code archive.enabled} also writes the legacy .sbm and group
     * archive, and finally releases the runtime. Prefer explicit {@link #saveRegion(String)} +
     * {@link #unloadRegion(String)} so the save and the memory release can be scheduled and
     * retried independently.
     */
    public synchronized String saveAndUnloadRegion(String id) {
        Region r = regionById(id);
        if (r == null) {
            return tr("region.remove.no_such", id);
        }
        if (r.service == null) {
            return tr("region.unload.not_loaded", id);
        }
        RegionService rs = r.service;
        StringBuilder saved = new StringBuilder();
        if (rs.ready()) {
            RegionService.DualSaveResult dr = rs.saveFastSnapshotDual();
            boolean fastOk = dr.saved();
            boolean legacyOk = false;
            if (dr.saved()) {
                saved.append(" fast-snapshot=").append(dr.describe());
            } else {
                saved.append(" fast-snapshot-warning=").append(dr.error());
            }
            if (cfg.archiveEnabled) {
                try {
                    saved.append(" archive=").append(rs.saveSbm()).append("; ").append(rs.saveArchive());
                    legacyOk = true;
                } catch (Throwable t) {
                    saved.append(" archive-save-warning=").append(t);
                }
            }
            if (!fastOk && legacyOk) {
                // Legacy archives hold the newer state; an older hot/gzip pair must not shadow them.
                rs.deleteFastSnapshot();
                saved.append(" stale-fast-snapshot-removed");
            }
            rs.setArchivedForShutdown(true);
        }
        try {
            if (rs.runtime() != null) {
                rs.runtime().close();
            }
        } catch (Throwable ignored) {
        }
        r.service = null;
        plugin.getLogger().info("Region " + id + " saved and unloaded (map/engine/runtime released)" + saved);
        wakeSyncBridge();
        return tr("region.unload.done", id, saved);
    }

    /** Legacy combined save+unload for every loaded region. */
    public synchronized String saveAndUnloadAllRegions() {
        List<String> ids = new ArrayList<>(regions.keySet());
        int n = 0;
        for (String id : ids) {
            Region r = regionById(id);
            if (r != null && r.service != null) {
                saveAndUnloadRegion(id);
                n++;
            }
        }
        return tr("region.unloadall.done", n);
    }

    /** Adds an explicit in-memory region binding (admin command / dynamic plugin API). */
    public synchronized String createRegion(String id, int ox, int oy, int oz, int sx, int sy, int sz, String owner) {
        if (regionById(sanitizeId(id)) != null) {
            return tr("region.create.exists", id);
        }
        Region r = addRegionBinding(id, cfg.world, ox, oy, oz, sx, sy, sz, owner, null, true);
        try {
            validateRegionLayoutOrCrash();
        } catch (RegionLayoutException e) {
            regions.remove(r.id);
            throw e;
        }
        plugin.getLogger().info("Region binding created: " + r.id + " " + r.boundsString());
        return tr("region.create.done", r.id, r.boundsString(), r.id);
    }

    public synchronized String removeRegion(String id) {
        Region r = regionById(id);
        if (r == null) {
            return "no such region: " + id;
        }
        if (r.service != null) {
            // Preserve the historical save-before-remove behavior for direct admin removes.
            // (BentoBox DELETED first pure-unloads, so r.service is already null there.)
            saveAndUnloadRegion(id);
        }
        regions.remove(id);
        if (primary != null && primary.id.equals(id)) {
            primary = primaryRegion();
        }
        return tr("region.remove.done", id);
    }

    /** BentoBox lifecycle hook: create/update/remove bindings from the authoritative event. */
    public synchronized String onBentoIslandEvent(String reason, String worldName, String islandUniqueId) {
        if (!isMulti() || worldName == null || !worldName.equals(cfg.world)) {
            return "ignored";
        }
        if (reason.equals("DELETED") || reason.equals("UNREGISTERED")) {
            String rid = sanitizeId("island-" + (islandUniqueId == null ? "unknown" : islandUniqueId));
            Region r = regionById(rid);
            if (r != null) {
                // Island deletion is not a save point: pure unload (no disk write) and drop any
                // stale fast snapshot so a later island recreated with the same id cannot load it.
                String unloaded = r.service == null ? "" : unloadRegion(rid) + "; ";
                RegionService.deleteFastSnapshot(plugin, r.cfg);
                return unloaded + removeRegion(rid);
            }
            return "no binding for " + rid;
        }
        if (reason.equals("CREATED") || reason.equals("RESETTED") || reason.equals("RANGE_CHANGE")) {
            BentoBoxHook.IslandInfo isl = null;
            for (BentoBoxHook.IslandInfo candidate : bento.islands(world)) {
                if (candidate != null && (islandUniqueId == null ? candidate.world != null
                        : islandUniqueId.equals(candidate.uniqueId))) {
                    isl = candidate;
                    break;
                }
            }
            if (isl == null) {
                return "island not found: " + islandUniqueId;
            }
            if (isl.deleted) {
                return "deleted island ignored: " + islandUniqueId;
            }
            String rid = sanitizeId("island-" + (isl.uniqueId == null || isl.uniqueId.isBlank()
                    ? (isl.owner == null ? "unknown" : isl.owner) : isl.uniqueId));
            Region existing = regionById(rid);
            boolean wasLoaded = existing != null && existing.service != null;
            String saved = "";
            if (existing != null) {
                // Recompute geometry from the authoritative island record (range/protection may
                // have changed); a loaded region is saved first, then reopened with new bounds.
                if (wasLoaded) {
                    // Preserve the historical save-before-reopen behavior with the new save-only
                    // path (fast snapshot + legacy archives), then release memory.
                    saved = saveAndUnloadRegion(rid) + "; ";
                }
                regions.remove(rid);
                if (primary != null && primary.id.equals(rid)) {
                    primary = null;
                }
            }
            Region r = addIslandBinding(isl);
            validateRegionLayoutOrCrash(); // stops the server with a clear message when invalid
            if (primary == null) {
                primary = regionById(r.id);
            }
            boolean ownerPreload = r.owner != null && cfg.preloadOwners.stream()
                    .anyMatch(u -> u.equalsIgnoreCase(r.owner));
            if (wasLoaded || cfg.regionPreload || ownerPreload) {
                return saved + loadRegion(r.id);
            }
            return saved + "region " + r.id + " binding ready " + r.boundsString();
        }
        return "ignored";
    }

    // ------------------------------------------------------------------
    // event sync / edits (routed by world coordinates)
    // ------------------------------------------------------------------
    /**
     * Registers the event bridge (the listener) as the sink for event-style notifications. Called
     * once from the {@link StarbeamListener} constructor; before that, {@link #queueWorldSync} falls
     * back to a direct best-effort sync.
     */
    public void attachSyncBridge(SyncBridge bridge) {
        this.syncBridge = bridge;
    }

    public SyncBridge syncBridge() {
        return syncBridge;
    }

    /** Wake the event bridge after resume/reload/load so pending positions are flushed promptly. */
    public void wakeSyncBridge() {
        SyncBridge bridge = syncBridge;
        if (bridge != null) {
            bridge.wake();
        }
    }

    /**
     * Event-style notification (CoreProtect pre-log, {@code StarbeamAPI.notifyBlockChanged},
     * diagnostic {@code /starbeam notify}). Must run on the server main thread. When the listener
     * bridge is attached the positions join the coalescing pending set (so they are never lost to a
     * backlog and merge with later events); otherwise this falls back to a direct sync.
     * Deferred/rejected positions are retried on the next tick in that fallback as well.
     */
    public void queueWorldSync(List<int[]> locations) {
        if (locations == null || locations.isEmpty() || world == null) {
            return;
        }
        SyncBridge bridge = syncBridge;
        if (bridge != null) {
            bridge.enqueueWorldLocations(locations);
            return;
        }
        SyncReport report = syncWorldLocations(locations);
        if (report.retryNeeded()) {
            // No listener bridge (unusual: only before registration / in standalone tests). Keep the
            // positions ourselves and retry on the next tick rather than dropping them.
            List<int[]> retry = new ArrayList<>(report.deferred.size() + report.rejected.size());
            retry.addAll(report.deferred);
            retry.addAll(report.rejected);
            plugin.getLogger().warning("Event-style sync deferred without a registered bridge; retrying "
                    + retry.size() + " position(s) next tick");
            try {
                scheduler.runLater(() -> queueWorldSync(retry), 1L);
            } catch (Throwable t) {
                plugin.getLogger().warning("Could not schedule event-sync retry: " + t);
            }
        }
    }

    /**
     * Routes world positions to their regions and diffs the real world against each quiescent
     * region's map. Positions in a loaded region that is backlogged, rebuilding or not ready are
     * returned in {@link SyncReport#deferred} and are NOT diffed (1.1 ABA guard); positions whose
     * batch is rejected are returned in {@link SyncReport#rejected}. Event callers should use
     * {@link #queueWorldSync} so these positions are retried; a caller that ignores the report must
     * be prepared to lose deferred work.
     */
    public SyncReport syncWorldLocations(List<int[]> locations) {
        SyncReport report = new SyncReport();
        if (locations == null || locations.isEmpty() || world == null) {
            return report;
        }
        report.positions = locations.size();
        Map<Region, List<int[]>> byRegion = new LinkedHashMap<>();
        for (int[] loc : locations) {
            Region r = regionAt(world, loc[0], loc[1], loc[2]);
            if (r == null || r.service == null) {
                // Unloaded region: the next load rebuilds its baseline from the real world.
                report.dropped++;
                continue;
            }
            byRegion.computeIfAbsent(r, k -> new ArrayList<>()).add(loc);
        }
        for (Map.Entry<Region, List<int[]>> en : byRegion.entrySet()) {
            RegionService.SyncOutcome out = en.getKey().service.syncWorldLocations(en.getValue());
            report.deferred.addAll(out.deferred);
            report.rejected.addAll(out.rejected);
            report.noChanges += out.noChanges;
            report.batchesAccepted += out.accepted;
        }
        return report;
    }

    /**
     * Classifies positions by region sync state without reading the world: quiescent regions are
     * runnable now, busy/rebuilding regions are deferred (keep pending), unloaded or terminally
     * failed regions are dropped (their recovery rescans the world).
     */
    public QuiescenceSplit splitByQuiescence(List<int[]> locations) {
        QuiescenceSplit split = new QuiescenceSplit();
        if (locations == null || locations.isEmpty() || world == null) {
            return split;
        }
        for (int[] loc : locations) {
            Region r = regionAt(world, loc[0], loc[1], loc[2]);
            if (r == null || r.service == null || r.service.terminalFailure()) {
                split.unloaded++;
                continue;
            }
            if (r.service.quiescent()) {
                split.runnable.add(loc);
            } else {
                split.deferred.add(loc);
            }
        }
        return split;
    }

    /**
     * Cheap backlog summary over loaded regions: {@code {loaded, quiescent, terminal}}. Loaded
     * regions that are neither quiescent nor terminally failed are backlogged (worker queue
     * non-empty, resyncing, or still starting).
     */
    public int[] syncRegionCounts() {
        int loaded = 0, quiescent = 0, terminal = 0;
        for (Region r : regions.values()) {
            RegionService s = r.service;
            if (s == null) {
                continue;
            }
            loaded++;
            if (s.quiescent()) {
                quiescent++;
            } else if (s.terminalFailure()) {
                terminal++;
            }
        }
        return new int[]{loaded, quiescent, terminal};
    }

    /** True when any loaded region's runtime cannot safely diff the world right now. */
    public boolean syncBacklog() {
        for (Region r : regions.values()) {
            RegionService s = r.service;
            if (s != null && !s.quiescent()) {
                return true;
            }
        }
        return false;
    }

    /** Per-region backlog detail for {@code /starbeam status} and coalescing warnings. */
    public String syncBacklogLine() {
        StringBuilder sb = new StringBuilder();
        int busy = 0;
        for (Region r : regions.values()) {
            RegionService s = r.service;
            if (s == null) {
                continue;
            }
            StarbeamRuntime rt = s.runtime();
            boolean quiet = s.quiescent();
            if (!quiet) {
                busy++;
            }
            if (sb.length() > 0) {
                sb.append("; ");
            }
            sb.append(r.id).append(quiet ? "=quiescent" : "=busy");
            if (rt != null) {
                sb.append("[status=").append(rt.status())
                        .append(",accepted=").append(rt.acceptedRevision())
                        .append(",applied=").append(rt.appliedRevision())
                        .append(",queue=").append(rt.queueSize()).append('/').append(rt.queueCapacity())
                        .append(']');
            } else {
                sb.append("[runtime=null]");
            }
        }
        if (sb.length() == 0) {
            return "regions=none";
        }
        return "busyRegions=" + busy + " " + sb;
    }

    public SealEngine.BatchResult setSingleBlock(int wx, int wy, int wz, org.bukkit.Material m) {
        Region r = regionAt(world, wx, wy, wz);
        if (r == null) {
            plugin.getLogger().warning("No star map region covers " + wx + "," + wy + "," + wz);
            return null;
        }
        RegionService s = ensureLoaded(r);
        if (s == null) {
            return null;
        }
        SealEngine.BatchResult res = s.setSingleBlock(wx, wy, wz, m);
        lastResult = res;
        lastBatchAtMillis = System.currentTimeMillis();
        wakeSyncBridge(); // synchronous edit finished quiescent: flush any pending events promptly
        return res;
    }

    /**
     * Material at a world coordinate, read on the owning region thread on Folia. Returns null when
     * the coordinate is not covered by a loaded region (or the world is unavailable).
     */
    public org.bukkit.Material materialAt(int wx, int wy, int wz) {
        Region r = regionAt(world, wx, wy, wz);
        if (r == null || r.service == null) {
            return null;
        }
        return r.service.materialAt(wx, wy, wz);
    }

    public SealEngine.BatchResult clearArea(int cx, int cy, int cz, int radius) {
        Region r = regionAt(world, cx, cy, cz);
        RegionService s = r == null ? activeService() : ensureLoaded(r);
        if (s == null) {
            return null;
        }
        SealEngine.BatchResult res = s.clearArea(cx, cy, cz, radius);
        lastResult = res;
        lastBatchAtMillis = System.currentTimeMillis();
        wakeSyncBridge();
        return res;
    }

    public SealEngine.BatchResult buildRoom5(int cx, int cy, int cz) {
        return runTestBuild(s -> s.buildRoom5(cx, cy, cz));
    }

    public SealEngine.BatchResult buildRoom9(int cx, int cy, int cz) {
        return runTestBuild(s -> s.buildRoom9(cx, cy, cz));
    }

    public SealEngine.BatchResult buildTwoRooms(int cx, int cy, int cz) {
        return runTestBuild(s -> s.buildTwoRooms(cx, cy, cz));
    }

    public SealEngine.BatchResult buildS1(int cx, int cy, int cz) {
        return runTestBuild(s -> s.buildS1(cx, cy, cz));
    }

    private interface BuildCall {
        SealEngine.BatchResult run(RegionService s);
    }

    private SealEngine.BatchResult runTestBuild(BuildCall call) {
        Region r = testRegion();
        RegionService s = r == null ? activeService() : ensureLoaded(r);
        if (s == null) {
            return null;
        }
        SealEngine.BatchResult res = call.run(s);
        lastResult = res;
        lastBatchAtMillis = System.currentTimeMillis();
        wakeSyncBridge();
        return res;
    }

    public int testX() { return cfg.testX; }
    public int testY() { return cfg.testY; }
    public int testZ() { return cfg.testZ; }

    public boolean awaitQuiescent(long timeoutMs) {
        RegionService s = activeService();
        boolean ok = true;
        for (Region r : regions.values()) {
            if (r.service != null) {
                ok &= r.service.awaitQuiescent(timeoutMs);
            }
        }
        return ok;
    }

    public SealEngine engine() {
        RegionService s = activeService();
        return s == null ? null : s.engine();
    }

    public StarbeamRuntime runtime() {
        RegionService s = activeService();
        return s == null ? null : s.runtime();
    }

    // ------------------------------------------------------------------
    // reports (active region unless noted)
    // ------------------------------------------------------------------
    public String statusLine() {
        RegionService s = activeService();
        StringBuilder sb = new StringBuilder();
        if (isMulti()) {
            sb.append("mode=").append(mode()).append(" regions=").append(regions.size())
                    .append(" loaded=").append(regions.values().stream().filter(Region::loaded).count()).append(" | ");
        }
        if (s == null) {
            sb.append(tr("region.no_loaded_status", regionSummaryLine()));
            return sb.toString();
        }
        sb.append("region=").append(activeRegion() == null ? "?" : activeRegion().id).append(" ")
                .append(s.statusLine());
        SyncBridge bridge = syncBridge;
        if (bridge != null) {
            sb.append(" | coalesce: ").append(bridge.statsLine());
        }
        return sb.toString();
    }

    public String regionSummaryLine() {
        StringBuilder sb = new StringBuilder();
        for (Region r : regions.values()) {
            if (sb.length() > 0) sb.append("; ");
            sb.append(r.id).append(r.loaded() ? "[loaded]" : "[unloaded]");
        }
        return sb.toString();
    }

    public List<String> regionLines() {
        List<String> out = new ArrayList<>();
        out.add("mode=" + mode() + " regions=" + regions.size() + " preload=" + cfg.regionPreload
                + " | " + oracles.statsLine());
        for (Region r : regions.values()) {
            RegionService s = r.service;
            String state = "UNLOADED";
            String detail = "";
            if (s != null) {
                state = s.ready() ? "LOADED" : s.runtime().status().name();
                boolean q = s.quiescent() && !s.auditInProgress();
                detail = " rev=" + s.runtime().appliedRevision() + " accepted=" + s.runtime().acceptedRevision()
                        + " queue=" + s.runtime().queueSize() + "/" + s.runtime().queueCapacity()
                        + (q ? " quiescent=true" : " quiescent=false")
                        + " epoch=" + s.runtime().epoch()
                        + " A=" + (q ? s.engine().aCount() : s.lastASnapshot())
                        + " groups=" + (q ? s.engine().activeGroups() : s.lastGroupsSnapshot())
                        + " status=" + s.runtime().status();
            }
            out.add(r.id + " " + state + " bounds=" + r.boundsString() + detail
                    + (r.owner != null ? " owner=" + r.owner : "")
                    + (r.islandId != null ? " island=" + r.islandId : ""));
        }
        return out;
    }

    public List<String> groupLines(int limit) {
        RegionService s = activeService();
        if (s == null) {
            List<String> out = new ArrayList<>();
            out.add(tr("region.no_loaded_status", regionSummaryLine()));
            return out;
        }
        List<String> out = new ArrayList<>(s.groupLines(limit));
        Region a = activeRegion();
        out.add(0, "region=" + (a == null ? "?" : a.id));
        return out;
    }

    public List<String> describePoint(int wx, int wy, int wz) {
        List<String> out = new ArrayList<>();
        Region r = regionAt(world, wx, wy, wz);
        if (r == null) {
            out.add("(" + wx + "," + wy + "," + wz + ") is not covered by any Starbeam region; "
                    + regionSummaryLine());
            return out;
        }
        if (r.service == null) {
            out.add("region=" + r.id + " state=UNLOADED (use /starbeam region load " + r.id + ")");
            return out;
        }
        out.addAll(r.service.describePoint(wx, wy, wz));
        return out;
    }

    /** Independent glass-enclosure audit for the region containing (cx,cy,cz); null when no loaded region covers it. */
    public RegionService.GlassAudit auditGlass(int cx, int cy, int cz, int radius) {
        Region r = regionAt(world, cx, cy, cz);
        if (r == null || r.service == null) {
            return null;
        }
        return r.service.auditGlassEnclosure(cx, cy, cz, radius);
    }

    public SealEngine.Verification audit() {
        RegionService s = activeService();
        if (s == null) {
            SealEngine.Verification v = new SealEngine.Verification();
            v.fail("no loaded region");
            return v;
        }
        return s.audit();
    }

    public boolean auditDeep() {
        RegionService s = activeService();
        return s != null && s.auditDeep();
    }

    public long scanMillis() {
        return scanMillis;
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

    public void setLastBuild(String s) {
        this.lastBuild = s;
    }

    public boolean bentoAvailable() {
        return bento.available();
    }

    public String bentoReason() {
        return bento.unavailableReason();
    }

    public BentoBoxHook.IslandInfo island() {
        Region r = activeRegion();
        if (r != null && r.service != null && r.service.island() != null) {
            return r.service.island();
        }
        if (world != null && bento.available()) {
            return bento.islandAt(world, cfg.scanCenterX, cfg.scanCenterY, cfg.scanCenterZ);
        }
        return null;
    }

    // ------------------------------------------------------------------
    // takeover-mode block state oracle (external classification API)
    // ------------------------------------------------------------------
    public boolean takeoverActive() {
        return oracles.active();
    }

    public void registerBlockStateOracle(BlockStateOracle oracle) {
        registerBlockStateOracle(oracle, oracle == null ? 0 : oracle.priority());
    }

    public void registerBlockStateOracle(BlockStateOracle oracle, int priority) {
        if (oracle == null) {
            return;
        }
        oracles.register(oracle, priority);
        plugin.getLogger().info("BlockStateOracle registered: " + oracle.getClass().getName()
                + " priority=" + priority + " -> takeover mode ACTIVE (" + oracles.list().size()
                + " oracle(s)); loaded regions will rescan through it");
        scheduleOracleRescan();
    }

    public boolean unregisterBlockStateOracle(BlockStateOracle oracle) {
        boolean removed = oracles.unregister(oracle);
        if (removed) {
            plugin.getLogger().info("BlockStateOracle unregistered: " + oracle.getClass().getName()
                    + " -> takeover " + (oracles.active() ? "still ACTIVE" : "off; loaded regions will rescan with local policy"));
            scheduleOracleRescan();
        }
        return removed;
    }

    public void clearBlockStateOracles() {
        if (!oracles.active()) {
            return;
        }
        for (BlockStateOracle o : oracles.list()) {
            oracles.unregister(o);
        }
        plugin.getLogger().info("All BlockStateOracles cleared -> local material policy restored; loaded regions will rescan");
        scheduleOracleRescan();
    }

    public List<BlockStateOracle> blockStateOracles() {
        return oracles.list();
    }

    public String oracleStatsLine() {
        return oracles.statsLine();
    }

    private void scheduleOracleRescan() {
        if (!plugin.isEnabled()) {
            return;
        }
        scheduler.run(() -> {
            if (!initialized || world == null) {
                return;
            }
            int n = 0;
            for (Region r : regions.values()) {
                if (r.service != null) {
                    r.service.rebuildBaseline();
                    n++;
                }
            }
            plugin.getLogger().info("Takeover oracle change applied: rescanned loaded regions=" + n
                    + " " + oracles.statsLine());
            wakeSyncBridge(); // rescan left every region quiescent: flush pending positions promptly
        });
    }

    // ------------------------------------------------------------------
    // archive / sbm (per region; no id = all loaded / active)
    // ------------------------------------------------------------------
    private RegionService activeService() {
        Region r = activeRegion();
        return r == null ? null : r.service;
    }

    private RegionService serviceFor(String idOrNull, boolean loadIfNeeded) {
        if (idOrNull != null) {
            Region r = regionById(idOrNull);
            if (r == null) {
                return null;
            }
            return loadIfNeeded ? ensureLoaded(r) : r.service;
        }
        Region r = activeRegion();
        return r == null ? null : r.service;
    }

    private List<RegionService> loadedServices() {
        List<RegionService> out = new ArrayList<>();
        for (Region r : regions.values()) {
            if (r.service != null && r.service.ready()) {
                out.add(r.service);
            }
        }
        return out;
    }

    public String saveArchive() throws IOException {
        return saveArchive(null);
    }

    public String saveArchive(String regionId) throws IOException {
        if (regionId != null) {
            RegionService s = serviceFor(regionId, false);
            if (s == null) return tr("region.not_loaded_id", regionId);
            return "[" + regionId + "] " + s.saveArchive();
        }
        List<RegionService> ls = loadedServices();
        if (ls.isEmpty()) {
            RegionService s = activeService();
            if (s == null) return tr("region.save.no_loaded");
            ls = List.of(s);
        }
        StringBuilder sb = new StringBuilder();
        for (RegionService s : ls) {
            if (sb.length() > 0) sb.append('\n');
            sb.append('[').append(regionIdOf(s)).append("] ").append(s.saveArchive());
        }
        return sb.toString();
    }

    public String checkArchive() throws IOException {
        return checkArchive(null);
    }

    public String checkArchive(String regionId) throws IOException {
        List<RegionService> ls = regionId != null ? singleService(regionId, false) : loadedServices();
        if (ls.isEmpty()) return tr("region.save.no_loaded");
        StringBuilder sb = new StringBuilder();
        for (RegionService s : ls) {
            if (sb.length() > 0) sb.append('\n');
            sb.append('[').append(regionIdOf(s)).append("] ").append(s.checkArchive());
        }
        return sb.toString();
    }

    public String loadArchive() throws IOException {
        return loadArchive(null);
    }

    public String loadArchive(String regionId) throws IOException {
        RegionService s = serviceFor(regionId, true);
        if (s == null) return tr("region.load_archive.missing", regionId == null ? "" : ": " + regionId);
        String result = "[" + regionIdOf(s) + "] " + s.loadArchive();
        wakeSyncBridge(); // resync finished: diff pending positions on the next tick
        return result;
    }

    public String saveSbm() throws IOException {
        return saveSbm(null);
    }

    public String saveSbm(String regionId) throws IOException {
        List<RegionService> ls = regionId != null ? singleService(regionId, false) : loadedServices();
        if (ls.isEmpty()) return tr("region.save.no_loaded");
        StringBuilder sb = new StringBuilder();
        for (RegionService s : ls) {
            if (sb.length() > 0) sb.append('\n');
            sb.append('[').append(regionIdOf(s)).append("] ").append(s.saveSbm());
        }
        return sb.toString();
    }

    public String verifySbm() throws IOException {
        return verifySbm(null);
    }

    public String verifySbm(String regionId) throws IOException {
        List<RegionService> ls = regionId != null ? singleService(regionId, false) : loadedServices();
        if (ls.isEmpty()) return tr("region.save.no_loaded");
        StringBuilder sb = new StringBuilder();
        for (RegionService s : ls) {
            if (sb.length() > 0) sb.append('\n');
            sb.append('[').append(regionIdOf(s)).append("] ").append(s.verifySbm());
        }
        return sb.toString();
    }

    public String loadSbm() throws IOException {
        return loadSbm(null);
    }

    public String loadSbm(String regionId) throws IOException {
        RegionService s = serviceFor(regionId, true);
        if (s == null) return "no loaded region" + (regionId == null ? "" : ": " + regionId);
        String result = "[" + regionIdOf(s) + "] " + s.loadSbm();
        wakeSyncBridge();
        return result;
    }

    public String sbmInfo() {
        return sbmInfo(null);
    }

    public String sbmInfo(String regionId) {
        List<RegionService> ls = regionId != null ? singleService(regionId, false) : loadedServices();
        if (ls.isEmpty()) return tr("region.save.no_loaded");
        StringBuilder sb = new StringBuilder();
        for (RegionService s : ls) {
            if (sb.length() > 0) sb.append('\n');
            sb.append('[').append(regionIdOf(s)).append("] ").append(s.sbmInfo());
        }
        return sb.toString();
    }

    private List<RegionService> singleService(String id, boolean loadIfNeeded) {
        RegionService s = serviceFor(id, loadIfNeeded);
        return s == null ? List.of() : List.of(s);
    }

    private String regionIdOf(RegionService s) {
        for (Region r : regions.values()) {
            if (r.service == s) return r.id;
        }
        return "?";
    }

    public String rebuildBaseline() {
        // Reload every currently loaded region; if none, ensure the active/test region is loaded.
        List<Region> loaded = new ArrayList<>();
        for (Region r : regions.values()) {
            if (r.service != null) loaded.add(r);
        }
        if (loaded.isEmpty()) {
            Region a = activeRegion();
            if (a != null) {
                ensureLoaded(a);
                wakeSyncBridge();
                return "loaded region " + a.id + ": " + statusLine();
            }
            return tr("region.save.no_loaded");
        }
        StringBuilder sb = new StringBuilder("reloaded regions=" + loaded.size());
        for (Region r : loaded) {
            r.service.rebuildBaseline();
            lastBuild = r.service.lastBuild();
            sb.append(" [").append(r.id).append(" rev=").append(r.service.engine().revision())
                    .append("]");
        }
        lastBatchAtMillis = System.currentTimeMillis();
        wakeSyncBridge(); // baseline resync is quiescent: flush pending positions promptly
        return sb.append("; ").append(statusLine()).toString();
    }

    public String rebuildRegion(String id) {
        Region r = regionById(id);
        if (r == null) return tr("region.reload.no_such", id);
        RegionService s = ensureLoaded(r);
        if (s == null) return tr("region.could_not_load", id);
        s.rebuildBaseline();
        lastBuild = s.lastBuild();
        wakeSyncBridge();
        return tr("region.reload.done", id, s.statusLine());
    }

    // ------------------------------------------------------------------
    // active region archive paths for legacy callers
    // ------------------------------------------------------------------
    public File archiveFile() {
        Region r = activeRegion();
        if (r != null && r.service != null) return r.service.archiveFile();
        return new File(new File(plugin.getDataFolder(), cfg.archiveDirectory), "latest.tsv");
    }

    /**
     * Folia pre-shutdown hook, invoked from the console {@code stop}/{@code restart} command while
     * the plugin is still enabled and region threads are still ticking. Saves the dual fast snapshot
     * (hot + gzip archive; the primary cold-load checkpoint, world-access-free) plus .sbm + group archives with the same
     * B-boundary material data as Paper's shutdown save. (Paper does not need this because its main
     * thread keeps world access during onDisable.)
     */
    public synchronized void saveArchivesBeforeShutdown(String reason) {
        for (Region r : new ArrayList<>(regions.values())) {
            RegionService s = r.service;
            if (s == null || !s.ready()) {
                continue;
            }
            saveFastSnapshotOnShutdown(s, r.id, reason);
            try {
                String sbm = s.saveSbm();
                String archive = s.saveArchive();
                s.setArchivedForShutdown(true);
                plugin.getLogger().info("Pre-shutdown archive save for " + r.id + " (" + reason + "): "
                        + archive + "; " + sbm);
            } catch (Throwable t) {
                plugin.getLogger().warning("Pre-shutdown archive save failed for " + r.id
                        + " (" + reason + "): " + t);
            }
        }
    }

    private void saveFastSnapshotOnShutdown(RegionService s, String regionId, String reason) {
        try {
            RegionService.DualSaveResult dr = s.saveFastSnapshotDual();
            if (dr.saved()) {
                plugin.getLogger().info("Shutdown dual fast snapshot save for " + regionId + " (" + reason + "): "
                        + dr.describe());
            } else {
                plugin.getLogger().warning("Shutdown dual fast snapshot save failed for " + regionId
                        + " (" + reason + "): " + dr.error());
            }
        } catch (Throwable t) {
            plugin.getLogger().warning("Shutdown dual fast snapshot save failed for " + regionId
                    + " (" + reason + "): " + t);
        }
    }

    /** Called on plugin disable: save every loaded region, then release runtimes/maps. */
    public void shutdown() {
        boolean foliaShutdown = scheduler.isFolia() && !plugin.isEnabled();
        for (Region r : new ArrayList<>(regions.values())) {
            if (r.service != null) {
                if (foliaShutdown && r.service.archivedForShutdown()) {
                    // Already saved by saveArchivesBeforeShutdown while region threads were alive.
                } else if (foliaShutdown) {
                    // No pre-shutdown hook fired (e.g. Bukkit.shutdown()/signal): Folia has already
                    // halted region threads, so only a world-read-free archive is possible here.
                    saveFastSnapshotOnShutdown(r.service, r.id, "shutdown without pre-shutdown hook");
                    try {
                        r.service.saveSbm();
                    } catch (Throwable t) {
                        plugin.getLogger().warning("Shutdown sbm save failed for " + r.id + ": " + t);
                    }
                    try {
                        plugin.getLogger().info("Shutdown archive save for " + r.id
                                + " (region threads already halted; world-read-free archive): "
                                + r.service.saveArchiveWithoutWorld());
                    } catch (Throwable t) {
                        plugin.getLogger().warning("Shutdown archive save failed for " + r.id + ": " + t);
                    }
                } else {
                    saveFastSnapshotOnShutdown(r.service, r.id, "shutdown");
                    try {
                        r.service.saveSbm();
                        r.service.saveArchive();
                    } catch (Throwable t) {
                        plugin.getLogger().warning("Shutdown archive save failed for " + r.id + ": " + t);
                    }
                }
                try {
                    if (r.service.runtime() != null) {
                        r.service.runtime().close();
                    }
                } catch (Throwable ignored) {
                }
                r.service = null;
            }
        }
        perfTracker.shutdown();
    }
}
