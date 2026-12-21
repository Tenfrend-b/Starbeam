package dev.starbeam.paper;

import org.bukkit.Material;
import org.bukkit.configuration.file.FileConfiguration;

import java.util.EnumSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;

/** Immutable snapshot of config.yml used by the service. */
public final class DomainConfig {
    public String world;
    /** Language preset: zh-CN | zh-TW | en (env STARBEAM_LANG and -Dstarbeam.lang override this). */
    public String language = "zh-CN";
    public int originX, originY, originZ;
    public boolean autoOrigin;
    public int scanCenterX, scanCenterY, scanCenterZ;
    public int scanRadius;
    public int scanMinY, scanMaxY;
    public int testX, testY, testZ;
    public final Set<Material> extraPassable = EnumSet.noneOf(Material.class);
    /** passable-list (legacy: air + extra-passable are PASSABLE) or barrier-list (only listed are BARRIER). */
    public String policyMode = "passable-list";
    /** barrier-list mode: complete set of materials treated as BARRIER; every other material is PASSABLE. */
    public final Set<Material> barrierList = EnumSet.noneOf(Material.class);
    public boolean archiveEnabled;
    public String archiveDirectory;
    public String sbmFile;
    public boolean sbmDeflate;
    public boolean sbmWarmLoad;
    public boolean autoAudit;
    public boolean logBatches;
    public int runtimeQueueCapacity;
    /**
     * Soft coalescing window (ms) for the event bridge while a region's worker is backlogged.
     * Positions are always merged and kept until the region is quiescent (a world-vs-map diff is
     * never taken against a stale map); exceeding the window only logs a warning once per episode
     * and bumps the slowEpisodes metric. 0 disables the warning/metric.
     */
    public int coalesceWindowMs = 250;
    /** Per-star-map extents (16..1024, rounded up to 16-cell page granularity). */
    public int domainSizeX = 1024, domainSizeY = 1024, domainSizeZ = 1024;
    /** single | islands | multi */
    public String regionMode = "single";
    public int regionSizeX = 256, regionSizeY = 256, regionSizeZ = 256;
    public int regionYOrigin = -64;
    public int regionMargin = 16;
    public boolean regionAutoSize = false;
    public boolean regionPreload = false;
    /** Owner UUIDs whose island regions are loaded at startup even when regions.preload=false. */
    public final java.util.List<String> preloadOwners = new java.util.ArrayList<>();
    /** Per-placement performance tracking target player name (empty = tracking off). */
    public String trackPlayer = "";
    public int trackLogEvery = 25;
    public double trackSlowSyncMs = 5.0;
    public double trackSlowEngineMs = 25.0;

    public static final class RegionDef {
        public String id;
        public String world;
        public int originX, originY, originZ;
        public int sizeX = 256, sizeY = 256, sizeZ = 256;
        public String owner;
        public String islandId;
    }

    public final java.util.List<RegionDef> regionList = new java.util.ArrayList<>();

    public static DomainConfig load(FileConfiguration c) {
        DomainConfig d = new DomainConfig();
        d.language = c.getString("language", "zh-CN");
        d.world = c.getString("domain.world", "bskyblock_world");
        d.originX = c.getInt("domain.origin-x", -512);
        d.originY = c.getInt("domain.origin-y", -64);
        d.originZ = c.getInt("domain.origin-z", 288);
        d.autoOrigin = c.getBoolean("domain.auto-origin-from-island", true);
        d.scanCenterX = c.getInt("scan.center-x", 0);
        d.scanCenterY = c.getInt("scan.center-y", 80);
        d.scanCenterZ = c.getInt("scan.center-z", 800);
        d.scanRadius = Math.max(8, c.getInt("scan.radius", 96));
        d.scanMinY = c.getInt("scan.min-y", 32);
        d.scanMaxY = c.getInt("scan.max-y", 192);
        d.testX = c.getInt("test.center-x", d.scanCenterX);
        d.testY = c.getInt("test.center-y", d.scanCenterY + 80);
        d.testZ = c.getInt("test.center-z", d.scanCenterZ);
        List<String> extras = c.getStringList("policy.extra-passable");
        for (String s : extras) {
            Material m = Material.matchMaterial(s);
            if (m != null && m.isBlock()) {
                d.extraPassable.add(m);
            }
        }
        d.policyMode = c.getString("policy.mode", "passable-list").trim().toLowerCase(Locale.ROOT);
        if (d.policyMode.equals("barriers") || d.policyMode.equals("barrier") || d.policyMode.equals("barrier_whitelist")) {
            d.policyMode = "barrier-list";
        } else if (d.policyMode.equals("passable") || d.policyMode.equals("passable_whitelist") || d.policyMode.equals("air-only")) {
            d.policyMode = "passable-list";
        }
        for (String s : c.getStringList("policy.barrier-list")) {
            Material m = Material.matchMaterial(s);
            if (m != null && m.isBlock()) {
                d.barrierList.add(m);
            }
        }
        d.archiveEnabled = c.getBoolean("archive.enabled", true);
        d.archiveDirectory = c.getString("archive.directory", "group-archive");
        d.sbmFile = c.getString("archive.sbm-file", "starmap/domain.sbm");
        d.sbmDeflate = c.getBoolean("archive.sbm-deflate", true);
        d.sbmWarmLoad = c.getBoolean("archive.sbm-warm-load", false);
        d.autoAudit = c.getBoolean("debug.auto-audit", true);
        d.logBatches = c.getBoolean("debug.log-batches", true);
        d.runtimeQueueCapacity = Math.max(1, c.getInt("runtime.queue-capacity", 1024));
        d.coalesceWindowMs = Math.max(0, Math.min(10_000, c.getInt("runtime.coalesce-window-ms", 250)));
        d.domainSizeX = pageRound(c.getInt("domain.size-x", 1024));
        d.domainSizeY = pageRound(c.getInt("domain.size-y", 1024));
        d.domainSizeZ = pageRound(c.getInt("domain.size-z", 1024));
        d.regionMode = c.getString("regions.mode", "single").toLowerCase(Locale.ROOT);
        d.regionSizeX = pageRound(c.getInt("regions.size-x", 256));
        d.regionSizeY = pageRound(c.getInt("regions.size-y", 256));
        d.regionSizeZ = pageRound(c.getInt("regions.size-z", 256));
        d.regionYOrigin = c.getInt("regions.y-origin", -64);
        d.regionMargin = Math.max(0, c.getInt("regions.margin", 16));
        d.regionAutoSize = c.getBoolean("regions.auto-size", false);
        d.regionPreload = c.getBoolean("regions.preload", false);
        d.preloadOwners.addAll(c.getStringList("regions.preload-owners"));
        d.trackPlayer = c.getString("diagnostics.track-player", "").trim();
        d.trackLogEvery = Math.max(1, c.getInt("diagnostics.track-log-every", 25));
        d.trackSlowSyncMs = Math.max(0.1, c.getDouble("diagnostics.track-slow-sync-ms", 5.0));
        d.trackSlowEngineMs = Math.max(0.1, c.getDouble("diagnostics.track-slow-engine-ms", 25.0));
        for (Object rawMap : c.getMapList("regions.list")) {
            if (!(rawMap instanceof java.util.Map<?, ?> mm)) {
                continue;
            }
            @SuppressWarnings("unchecked")
            java.util.Map<Object, Object> m = (java.util.Map<Object, Object>) mm;
            RegionDef r = new RegionDef();
            r.id = String.valueOf(m.getOrDefault("id", "region-" + (d.regionList.size() + 1)));
            r.world = String.valueOf(m.getOrDefault("world", d.world));
            r.originX = ((Number) m.getOrDefault("origin-x", 0)).intValue();
            r.originY = ((Number) m.getOrDefault("origin-y", -64)).intValue();
            r.originZ = ((Number) m.getOrDefault("origin-z", 0)).intValue();
            r.sizeX = pageRound(((Number) m.getOrDefault("size-x", d.regionSizeX)).intValue());
            r.sizeY = pageRound(((Number) m.getOrDefault("size-y", d.regionSizeY)).intValue());
            r.sizeZ = pageRound(((Number) m.getOrDefault("size-z", d.regionSizeZ)).intValue());
            Object owner = m.get("owner");
            r.owner = owner == null ? null : owner.toString();
            Object island = m.get("island");
            r.islandId = island == null ? null : island.toString();
            d.regionList.add(r);
        }
        return d;
    }

    public static int pageRound(int value) {
        int v = ((value + 15) >>> 4) << 4;
        return Math.max(16, Math.min(1024, v));
    }

    /** Copy used for the legacy single-domain mode (all paths/origin/auto-origin preserved). */
    public DomainConfig copyForSingle() {
        DomainConfig d = new DomainConfig();
        d.language = language;
        d.world = world;
        d.originX = originX; d.originY = originY; d.originZ = originZ;
        d.autoOrigin = autoOrigin;
        d.scanCenterX = scanCenterX; d.scanCenterY = scanCenterY; d.scanCenterZ = scanCenterZ;
        d.scanRadius = scanRadius; d.scanMinY = scanMinY; d.scanMaxY = scanMaxY;
        d.testX = testX; d.testY = testY; d.testZ = testZ;
        d.extraPassable.addAll(extraPassable);
        d.policyMode = policyMode;
        d.barrierList.addAll(barrierList);
        d.archiveEnabled = archiveEnabled; d.archiveDirectory = archiveDirectory;
        d.sbmFile = sbmFile; d.sbmDeflate = sbmDeflate; d.sbmWarmLoad = sbmWarmLoad;
        d.autoAudit = autoAudit; d.logBatches = logBatches; d.runtimeQueueCapacity = runtimeQueueCapacity;
        d.coalesceWindowMs = coalesceWindowMs;
        d.domainSizeX = domainSizeX; d.domainSizeY = domainSizeY; d.domainSizeZ = domainSizeZ;
        d.regionMode = regionMode; d.regionSizeX = regionSizeX; d.regionSizeY = regionSizeY;
        d.regionSizeZ = regionSizeZ; d.regionYOrigin = regionYOrigin; d.regionMargin = regionMargin;
        d.regionAutoSize = regionAutoSize; d.regionPreload = regionPreload;
        d.preloadOwners.addAll(preloadOwners);
        d.trackPlayer = trackPlayer; d.trackLogEvery = trackLogEvery;
        d.trackSlowSyncMs = trackSlowSyncMs; d.trackSlowEngineMs = trackSlowEngineMs;
        d.regionList.addAll(regionList);
        return d;
    }

    /** Copy used for one independent star map inside a region. */
    public DomainConfig copyForRegion(String regionId, int ox, int oy, int oz, int sx, int sy, int sz,
                                      int testCenterX, int testCenterY, int testCenterZ) {
        DomainConfig d = copyForSingle();
        d.autoOrigin = false;
        d.originX = ox; d.originY = oy; d.originZ = oz;
        d.domainSizeX = sx; d.domainSizeY = sy; d.domainSizeZ = sz;
        d.scanCenterX = ox + sx / 2;
        d.scanCenterY = oy + sy / 2;
        d.scanCenterZ = oz + sz / 2;
        d.scanRadius = Math.max(8, Math.max(sx, sz) / 2 + 1);
        d.scanMinY = oy;
        d.scanMaxY = oy + sy - 1;
        d.testX = testCenterX; d.testY = testCenterY; d.testZ = testCenterZ;
        d.archiveDirectory = archiveDirectory + "/regions/" + regionId;
        d.sbmFile = "starmap/regions/" + regionId + "/domain.sbm";
        d.sbmWarmLoad = sbmWarmLoad;
        return d;
    }

    /** Policy identity bound to published state and archives; changes require a new epoch/resync. */
    public String policyVersion() {
        if ("barrier-list".equals(policyMode)) {
            // Part of the archive/group policy identity: changing this set invalidates .sbm warm-load
            // and group archives so the next load/resync scans the world under the new policy.
            StringBuilder sb = new StringBuilder("barrier-list-v1");
            if (!barrierList.isEmpty()) {
                sb.append('[');
                barrierList.stream().map(Enum::name).sorted().forEach(n -> sb.append(n).append(','));
                sb.append(']');
            }
            return sb.toString();
        }
        StringBuilder sb = new StringBuilder("air-only-v1");
        if (!extraPassable.isEmpty()) {
            sb.append('+');
            extraPassable.stream().map(Enum::name).sorted().forEach(n -> sb.append(n).append(','));
        }
        return sb.toString();
    }

    public boolean isPassable(Material m) {
        if (m == null) {
            return false;
        }
        if ("barrier-list".equals(policyMode)) {
            // Only configured barrier materials are dense; every unlisted block (air, decoration,
            // unlisted solids) is PASSABLE.
            return !barrierList.contains(m);
        }
        return m.isAir() || extraPassable.contains(m);
    }

    public String describe() {
        return "language=" + language + " world=" + world + " origin=(" + originX + "," + originY + "," + originZ + ")"
                + " scan=(" + scanCenterX + "," + scanCenterY + "," + scanCenterZ + ") r=" + scanRadius
                + " y=[" + scanMinY + "," + scanMaxY + "] test=(" + testX + "," + testY + "," + testZ + ")"
                + " policy.mode=" + policyMode + " extraPassable=" + extraPassable
                + " barrierList=" + barrierList
                + " runtime.queueCapacity=" + runtimeQueueCapacity
                + " runtime.coalesceWindowMs=" + coalesceWindowMs;
    }
}
