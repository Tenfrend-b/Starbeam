package dev.starbeam.fabric;

import java.io.IOException;
import java.io.Reader;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Properties;
import java.util.Set;

/**
 * Configuration for the Fabric adapter. Values are read from (in increasing precedence):
 * defaults, an optional {@code config/starbeam-fabric.properties} file (path overridable with the
 * system property {@code starbeam.fabric.config}), then JVM system properties ({@code -D...}).
 *
 * <p><b>Multi-region.</b> {@code starbeam.fabric.regions} is a comma-separated list of region ids
 * (default: {@code overworld}). Each region gets its own {@code RegionSpec}:
 * <pre>
 * starbeam.fabric.region.&lt;id&gt;.world=minecraft:overworld   # dimension id (overworld|the_nether|the_end|namespaced)
 * starbeam.fabric.region.&lt;id&gt;.origin.x=0
 * starbeam.fabric.region.&lt;id&gt;.origin.y=0
 * starbeam.fabric.region.&lt;id&gt;.origin.z=0
 * starbeam.fabric.region.&lt;id&gt;.size=128                 # or .size.x/.size.y/.size.z
 * starbeam.fabric.region.&lt;id&gt;.owner=                   # optional owner name
 * starbeam.fabric.region.&lt;id&gt;.island=                  # optional island id
 * starbeam.fabric.region.&lt;id&gt;.testCenter.x=            # optional build/selftest centre (world coords)
 * starbeam.fabric.region.&lt;id&gt;.enabled=true
 * </pre>
 * When a region-specific key is absent the global {@code starbeam.fabric.size*},
 * {@code starbeam.fabric.origin.*} and {@code starbeam.fabric.world} values are used as defaults
 * (the single-region legacy keys keep working). Region extents are rounded up to multiples of 16
 * by {@code RegionSpec}.
 *
 * <p><b>Barrier classification.</b> {@code starbeam.fabric.policy.mode} is either
 * {@code passable-list} (default: air plus {@code policy.extra-passable} are PASSABLE, everything
 * else is a barrier) or {@code barrier-list} (only {@code policy.barrier-list} blocks are
 * barriers; everything else is PASSABLE). The two block lists are comma-separated registry ids
 * (namespaced or bare paths such as {@code GLASS}). The policy applies to every region, and
 * registered {@code BlockStateOracle}s still override it in takeover mode.
 *
 * <p>All region coordinates are <b>host world coordinates</b>; region-local coordinates are
 * {@code world - origin}. The first enabled region is the primary/default region.
 */
public final class FabricAdapterConfig {
    public static final int MAX_EXTENT = 1024;

    public final boolean enabled;

    /** Global defaults / primary-region fallbacks (kept for single-region compatibility). */
    public final String world;
    public final int originX;
    public final int originY;
    public final int originZ;
    public final int sizeX;
    public final int sizeY;
    public final int sizeZ;

    /** Configured regions (enabled only), in declaration order; never empty when enabled. */
    public final List<RegionConfig> regions;

    /** Global world-default passability policy (barrier-list / passable-list), shared by all regions. */
    final FabricBlockPolicy policy;

    /** Chunks re-checked per server tick per region by the fallback watcher; 0 disables it. */
    public final int chunkScanPerTick;
    /** Force-load every chunk intersecting a region at start (may be slow). */
    public final boolean loadChunksAtStart;
    /** Loopback bridge port; -1 disables, 0 picks an ephemeral port. */
    public final int bridgePort;
    /** Extra dirty-neighbourhood radius around a player block break. */
    public final int breakDirtyRadius;
    /** Extra dirty-neighbourhood radius around a block use/placement attempt. */
    public final int useDirtyRadius;

    /** Shared {@code PlatformService} settings. */
    public final String language;
    public final String dataDirectory;
    public final int queueCapacity;
    public final int coalesceWindowMs;
    public final boolean archiveEnabled;
    public final boolean sbmDeflate;
    public final boolean autoAudit;
    public final boolean logBatches;

    /** Source path that was read (for diagnostics); null when only defaults/system props were used. */
    public final String configFile;
    /** True when a config file existed and was loaded. */
    public final boolean configFileLoaded;

    private FabricAdapterConfig(Properties file, boolean loaded, String path) {
        this.configFile = path;
        this.configFileLoaded = loaded;
        this.enabled = bool("starbeam.fabric.enabled", file, true);

        String defaultWorld = normalizeWorld(value("starbeam.fabric.world", file, "minecraft:overworld"));
        int cube = intValue("starbeam.fabric.size", file, 128, 16, MAX_EXTENT);
        int gx = intValue("starbeam.fabric.size.x", file, cube, 16, MAX_EXTENT);
        int gy = intValue("starbeam.fabric.size.y", file, cube, 16, MAX_EXTENT);
        int gz = intValue("starbeam.fabric.size.z", file, cube, 16, MAX_EXTENT);
        int ox = intValue("starbeam.fabric.origin.x", file, 0, Integer.MIN_VALUE, Integer.MAX_VALUE);
        int oy = intValue("starbeam.fabric.origin.y", file, 0, Integer.MIN_VALUE, Integer.MAX_VALUE);
        int oz = intValue("starbeam.fabric.origin.z", file, 0, Integer.MIN_VALUE, Integer.MAX_VALUE);

        // Region list: "regions" key, or legacy single region implied by the global keys.
        String rawRegions = value("starbeam.fabric.regions", file, null);
        Set<String> ids = new LinkedHashSet<>();
        if (rawRegions != null) {
            for (String s : rawRegions.split(",")) {
                String id = s.trim();
                if (!id.isEmpty()) {
                    ids.add(id);
                }
            }
        }
        if (ids.isEmpty()) {
            ids.add("overworld");
        }

        List<RegionConfig> list = new ArrayList<>();
        for (String id : ids) {
            String p = "starbeam.fabric.region." + id + ".";
            if (!bool(p + "enabled", file, true)) {
                continue;
            }
            String world = normalizeWorld(value(p + "world", file, defaultWorld));
            int rcube = intValue(p + "size", file, cube, 16, MAX_EXTENT);
            int sx = intValue(p + "size.x", file, intValue("starbeam.fabric.size.x", file, rcube, 16, MAX_EXTENT), 16, MAX_EXTENT);
            int sy = intValue(p + "size.y", file, intValue("starbeam.fabric.size.y", file, rcube, 16, MAX_EXTENT), 16, MAX_EXTENT);
            int sz = intValue(p + "size.z", file, intValue("starbeam.fabric.size.z", file, rcube, 16, MAX_EXTENT), 16, MAX_EXTENT);
            int rox = intValue(p + "origin.x", file, ox, Integer.MIN_VALUE, Integer.MAX_VALUE);
            int roy = intValue(p + "origin.y", file, oy, Integer.MIN_VALUE, Integer.MAX_VALUE);
            int roz = intValue(p + "origin.z", file, oz, Integer.MIN_VALUE, Integer.MAX_VALUE);
            String owner = value(p + "owner", file, "");
            String island = value(p + "island", file, "");
            boolean hasCenter = value(p + "testCenter.x", file, null) != null;
            int tcx = intValue(p + "testCenter.x", file, rox + sx / 2, Integer.MIN_VALUE, Integer.MAX_VALUE);
            int tcy = intValue(p + "testCenter.y", file, roy + sy / 2, Integer.MIN_VALUE, Integer.MAX_VALUE);
            int tcz = intValue(p + "testCenter.z", file, roz + sz / 2, Integer.MIN_VALUE, Integer.MAX_VALUE);
            list.add(new RegionConfig(id, world, rox, roy, roz, sx, sy, sz, owner, island, hasCenter, tcx, tcy, tcz));
        }
        if (list.isEmpty()) {
            // everything disabled -> keep an empty list; start() treats this as "nothing to host"
        }
        this.regions = List.copyOf(list);

        if (!list.isEmpty()) {
            RegionConfig primary = list.get(0);
            this.world = primary.world;
            this.originX = primary.originX;
            this.originY = primary.originY;
            this.originZ = primary.originZ;
            this.sizeX = primary.sizeX;
            this.sizeY = primary.sizeY;
            this.sizeZ = primary.sizeZ;
        } else {
            this.world = defaultWorld;
            this.originX = ox;
            this.originY = oy;
            this.originZ = oz;
            this.sizeX = gx;
            this.sizeY = gy;
            this.sizeZ = gz;
        }

        String policyMode = value("starbeam.fabric.policy.mode", file, FabricBlockPolicy.MODE_PASSABLE_LIST);
        List<String> extraPassable = list("starbeam.fabric.policy.extra-passable", file);
        List<String> barrierList = list("starbeam.fabric.policy.barrier-list", file);
        FabricBlockPolicy parsedPolicy;
        try {
            parsedPolicy = FabricBlockPolicy.fromConfig(policyMode, extraPassable, barrierList);
        } catch (IllegalArgumentException e) {
            // A typo must not silently change classification: report it and keep the safe air-only
            // default, so every non-air block stays a barrier until the config is corrected.
            System.err.println("[starbeam] " + e.getMessage() + "; using passable-list (air-only)");
            parsedPolicy = FabricBlockPolicy.fromConfig(FabricBlockPolicy.MODE_PASSABLE_LIST, extraPassable, barrierList);
        }
        this.policy = parsedPolicy;

        this.chunkScanPerTick = intValue("starbeam.fabric.chunkScanPerTick", file, 1, 0, 64);
        this.loadChunksAtStart = bool("starbeam.fabric.loadChunksAtStart", file, false);
        this.bridgePort = intValue("starbeam.fabric.bridgePort", file, -1, -1, 65535);
        this.breakDirtyRadius = intValue("starbeam.fabric.breakDirtyRadius", file, 2, 0, 8);
        this.useDirtyRadius = intValue("starbeam.fabric.useDirtyRadius", file, 2, 0, 8);

        this.language = value("starbeam.fabric.language", file, "zh-CN");
        this.dataDirectory = value("starbeam.fabric.dataDirectory", file, "starbeam-data");
        this.queueCapacity = intValue("starbeam.fabric.queueCapacity", file, 1024, 1, 1_000_000);
        this.coalesceWindowMs = intValue("starbeam.fabric.coalesceWindowMs", file, 250, 0, 600_000);
        this.archiveEnabled = bool("starbeam.fabric.archiveEnabled", file, true);
        this.sbmDeflate = bool("starbeam.fabric.sbmDeflate", file, true);
        this.autoAudit = bool("starbeam.fabric.autoAudit", file, true);
        this.logBatches = bool("starbeam.fabric.logBatches", file, false);
    }

    /** Defaults overlaid with an optional file and JVM system properties. Never throws. */
    public static FabricAdapterConfig load() {
        String path = System.getProperty("starbeam.fabric.config", "config/starbeam-fabric.properties");
        Properties p = new Properties();
        boolean loaded = false;
        try {
            Path f = Path.of(path);
            if (Files.isRegularFile(f)) {
                try (Reader r = Files.newBufferedReader(f, StandardCharsets.UTF_8)) {
                    p.load(r);
                }
                loaded = true;
            }
        } catch (IOException | RuntimeException e) {
            System.err.println("[starbeam] could not read config file " + path + ": " + e);
        }
        return new FabricAdapterConfig(p, loaded, path);
    }

    /** Normalises a dimension name: {@code overworld} / {@code the_nether} / {@code the_end} / namespaced. */
    static String normalizeWorld(String raw) {
        String s = raw == null ? "" : raw.trim().toLowerCase(Locale.ROOT);
        if (s.isEmpty()) {
            return "minecraft:overworld";
        }
        if (s.equals("overworld") || s.equals("world")) {
            return "minecraft:overworld";
        }
        if (s.equals("nether") || s.equals("the_nether")) {
            return "minecraft:the_nether";
        }
        if (s.equals("end") || s.equals("the_end")) {
            return "minecraft:the_end";
        }
        return s.indexOf(':') >= 0 ? s : "minecraft:" + s;
    }

    private static String value(String key, Properties file, String def) {
        String sys = System.getProperty(key);
        if (sys != null && !sys.isBlank()) {
            return sys.trim();
        }
        String f = file.getProperty(key);
        if (f != null && !f.isBlank()) {
            return f.trim();
        }
        return def;
    }

    private static int intValue(String key, Properties file, int def, int min, int max) {
        String raw = value(key, file, null);
        if (raw == null) {
            return def;
        }
        try {
            long v = Long.parseLong(raw);
            if (v < min) {
                return min;
            }
            if (v > max) {
                return max;
            }
            return (int) v;
        } catch (NumberFormatException e) {
            System.err.println("[starbeam] invalid integer for " + key + ": " + raw + " (using " + def + ")");
            return def;
        }
    }

    /** Comma- or whitespace-separated list value (system property overrides the whole file value). */
    private static List<String> list(String key, Properties file) {
        String raw = value(key, file, null);
        if (raw == null) {
            return List.of();
        }
        List<String> out = new ArrayList<>();
        for (String s : raw.split("[,\\s]+")) {
            if (!s.isBlank()) {
                out.add(s.trim());
            }
        }
        return out;
    }

    private static boolean bool(String key, Properties file, boolean def) {
        String raw = value(key, file, null);
        if (raw == null) {
            return def;
        }
        return raw.equalsIgnoreCase("true") || raw.equalsIgnoreCase("yes") || raw.equalsIgnoreCase("on") || raw.equals("1");
    }

    /** One configured region: id, dimension and world-coordinate box (plus optional metadata). */
    public static final class RegionConfig {
        public final String id;
        public final String world;
        public final int originX;
        public final int originY;
        public final int originZ;
        public final int sizeX;
        public final int sizeY;
        public final int sizeZ;
        public final String owner;
        public final String island;
        public final boolean hasTestCenter;
        public final int testCenterX;
        public final int testCenterY;
        public final int testCenterZ;

        RegionConfig(String id, String world, int originX, int originY, int originZ, int sizeX, int sizeY, int sizeZ,
                     String owner, String island, boolean hasTestCenter, int testCenterX, int testCenterY, int testCenterZ) {
            this.id = id;
            this.world = world;
            this.originX = originX;
            this.originY = originY;
            this.originZ = originZ;
            this.sizeX = sizeX;
            this.sizeY = sizeY;
            this.sizeZ = sizeZ;
            this.owner = owner == null || owner.isBlank() ? null : owner;
            this.island = island == null || island.isBlank() ? null : island;
            this.hasTestCenter = hasTestCenter;
            this.testCenterX = testCenterX;
            this.testCenterY = testCenterY;
            this.testCenterZ = testCenterZ;
        }
    }

    public String describe() {
        StringBuilder r = new StringBuilder();
        for (RegionConfig rc : regions) {
            if (r.length() > 0) {
                r.append(", ");
            }
            r.append(rc.id).append('[').append(rc.world).append(" (").append(rc.originX).append(',').append(rc.originY).append(',').append(rc.originZ)
                    .append(")+").append(rc.sizeX).append('x').append(rc.sizeY).append('x').append(rc.sizeZ).append(']');
        }
        return "enabled=" + enabled
                + " regions=" + regions.size() + "{" + r + "}"
                + " chunkScanPerTick=" + chunkScanPerTick
                + " loadChunksAtStart=" + loadChunksAtStart
                + " bridgePort=" + bridgePort
                + " language=" + language
                + " dataDirectory=" + dataDirectory
                + " queueCapacity=" + queueCapacity
                + " coalesceWindowMs=" + coalesceWindowMs
                + " archiveEnabled=" + archiveEnabled
                + " sbmDeflate=" + sbmDeflate
                + " autoAudit=" + autoAudit
                + " policy=" + policy.describe()
                + " configFile=" + configFile + (configFileLoaded ? " (loaded)" : " (absent)");
    }
}
