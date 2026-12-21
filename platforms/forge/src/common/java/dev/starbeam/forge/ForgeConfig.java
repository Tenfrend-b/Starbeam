package dev.starbeam.forge;

import java.io.IOException;
import java.io.InputStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Properties;
import java.util.Set;

/**
 * Configuration for the Starbeam Forge adapter: service-level settings plus one or more regions.
 *
 * <p>Values are read, in increasing precedence, from:</p>
 * <ol>
 *   <li>built-in defaults (below),</li>
 *   <li>{@code config/starbeam-forge.properties} in the server's working directory,</li>
 *   <li>JVM system properties named {@code starbeam.forge.<key>} (e.g. {@code -Dstarbeam.forge.size.x=64}).</li>
 * </ol>
 *
 * <h2>Regions</h2>
 * <p>The primary/legacy region is described by the top-level keys {@code regionId}, {@code origin.x/y/z},
 * {@code size.x/y/z}, {@code owner}, {@code island}, {@code test.x/y/z}. Its world is
 * {@code defaultWorld} (default {@code minecraft:overworld}).</p>
 *
 * <p>Additional regions are declared as {@code region.<id>.*} blocks and listed in {@code regions}
 * (comma separated); if {@code regions} is omitted every {@code region.<id>.world} key is discovered:</p>
 * <pre>
 * regions = spawn, base
 * region.spawn.world = minecraft:overworld
 * region.spawn.origin.x = 0
 * region.spawn.origin.y = 64
 * region.spawn.origin.z = 0
 * region.spawn.size.x = 128
 * region.spawn.size.y = 128
 * region.spawn.size.z = 128
 * region.spawn.owner = alice          # optional; enables owner-scoped preload/regionsOwnedBy
 * region.spawn.island = island-1      # optional
 * region.spawn.test.x = 10            # optional test/build centre (default: region centre)
 * region.spawn.test.y = 70
 * region.spawn.test.z = 10
 * </pre>
 *
 * <p>Sizes are rounded up to the next multiple of 16 (16..1024) by the shared {@code RegionSpec}
 * (the engine's page size). To disable the legacy region, set {@code regions} to {@code none}
 * and define only {@code region.<id>.*} blocks.</p>
 */
public final class ForgeConfig {

    /** One region definition, host-world coordinates; converted to a shared RegionSpec by the adapter. */
    public static final class RegionDef {
        public final String id;
        public final String world;
        public final int originX, originY, originZ;
        public final int sizeX, sizeY, sizeZ;
        public final String owner;
        public final String island;
        public final boolean hasTestCenter;
        public final int testX, testY, testZ;

        RegionDef(String id, String world, int originX, int originY, int originZ,
                  int sizeX, int sizeY, int sizeZ, String owner, String island,
                  boolean hasTestCenter, int testX, int testY, int testZ) {
            this.id = id;
            this.world = world;
            this.originX = originX;
            this.originY = originY;
            this.originZ = originZ;
            this.sizeX = sizeX;
            this.sizeY = sizeY;
            this.sizeZ = sizeZ;
            this.owner = owner == null || owner.isBlank() ? null : owner.trim();
            this.island = island == null || island.isBlank() ? null : island.trim();
            this.hasTestCenter = hasTestCenter;
            this.testX = testX;
            this.testY = testY;
            this.testZ = testZ;
        }

        public String boundsString() {
            return "(" + originX + "," + originY + "," + originZ + ") " + sizeX + "x" + sizeY + "x" + sizeZ;
        }

        @Override
        public String toString() {
            return id + "[" + world + " " + boundsString()
                    + (owner != null ? " owner=" + owner : "")
                    + (island != null ? " island=" + island : "") + "]";
        }
    }

    public final boolean enabled;
    public final String language;
    public final String dataDir;
    public final String defaultWorld;
    public final int queueCapacity;
    public final int coalesceWindowMs;
    public final boolean archiveEnabled;
    public final boolean sbmDeflate;
    public final boolean autoAudit;
    public final boolean logBatches;
    public final boolean preload;
    public final List<String> preloadOwners;
    public final String trackPlayer;
    public final int trackLogEvery;
    public final double trackSlowSyncMs;
    public final double trackSlowEngineMs;

    /** 0 disables the periodic poll fallback; otherwise sweep every region every N server ticks. */
    public final int pollTicks;
    /** World of the probe cell (default: defaultWorld); probe coordinates are host-world coordinates. */
    public final String probeWorld;
    public final int probeX, probeY, probeZ;
    /** Log the probe verdict every N ticks (also logged when the answer changes). 0 disables periodic logging. */
    public final int probeLogTicks;
    /** Treat non-empty fluid states as passable in addition to air. */
    public final boolean fluidsPassable;

    public final List<RegionDef> regions;
    public final String source;

    private ForgeConfig(Properties p, String source) {
        this.source = source;
        this.enabled = bool(p, "enabled", true);
        this.language = str(p, "language", "auto");
        this.dataDir = str(p, "dataDir", "config/starbeam");
        this.defaultWorld = normalizeWorld(str(p, "defaultWorld", "minecraft:overworld"));
        this.queueCapacity = intInRange(p, "queueCapacity", 1024, 1, 1_000_000);
        this.coalesceWindowMs = intInRange(p, "coalesceWindowMs", 250, 0, 60_000);
        this.archiveEnabled = bool(p, "archiveEnabled", true);
        this.sbmDeflate = bool(p, "sbmDeflate", true);
        this.autoAudit = bool(p, "autoAudit", false);
        this.logBatches = bool(p, "logBatches", false);
        this.preload = bool(p, "preload", true);
        List<String> owners = new ArrayList<>();
        for (String s : str(p, "preloadOwners", "").split("[,;\\s]+")) {
            if (!s.isBlank()) owners.add(s.trim());
        }
        this.preloadOwners = List.copyOf(owners);
        this.trackPlayer = str(p, "trackPlayer", "");
        this.trackLogEvery = intInRange(p, "trackLogEvery", 200, 1, 1_000_000);
        this.trackSlowSyncMs = doubleInRange(p, "trackSlowSyncMs", 50.0, 0.0, 600_000.0);
        this.trackSlowEngineMs = doubleInRange(p, "trackSlowEngineMs", 50.0, 0.0, 600_000.0);
        this.pollTicks = intInRange(p, "pollTicks", 600, 0, 72_000);
        this.probeWorld = normalizeWorld(str(p, "probe.world", this.defaultWorld));
        this.probeX = intInRange(p, "probe.x", -1, -30_000_000, 30_000_000);
        this.probeY = intInRange(p, "probe.y", -1, -2048, 2048);
        this.probeZ = intInRange(p, "probe.z", -1, -30_000_000, 30_000_000);
        this.probeLogTicks = intInRange(p, "probeLogTicks", 20, 0, 72_000);
        this.fluidsPassable = bool(p, "fluidsPassable", true);
        this.regions = parseRegions(p);
    }

    // ---------------------------------------------------------------- region parsing

    private static List<RegionDef> parseRegions(Properties p) {
        String legacyId = str(p, "regionId", "forge-overworld").trim();
        if (legacyId.isEmpty()) legacyId = "forge-overworld";
        // Explicit region.<id>.* blocks.
        Set<String> explicitIds = new LinkedHashSet<>();
        String declared = str(p, "regions", "").trim();
        if (!declared.isEmpty() && !declared.equalsIgnoreCase("none")) {
            for (String s : declared.split("[,;\\s]+")) {
                if (!s.isBlank()) explicitIds.add(s.trim());
            }
        }
        if (declared.isEmpty() || (!declared.equalsIgnoreCase("none") && explicitIds.isEmpty())) {
            // Discover region.<id>.world keys.
            for (String key : p.stringPropertyNames()) {
                if (key.startsWith("region.") && key.endsWith(".world")) {
                    String id = key.substring("region.".length(), key.length() - ".world".length());
                    if (!id.isEmpty() && !id.contains(".")) explicitIds.add(id);
                }
            }
        }
        List<RegionDef> out = new ArrayList<>();
        Set<String> safeIds = new LinkedHashSet<>();
        // Legacy primary region (top-level keys) unless explicitly overridden by a region.<id> block.
        if (!explicitIds.contains(legacyId)) {
            int ox = intInRange(p, "origin.x", 0, -30_000_000, 30_000_000);
            int oy = intInRange(p, "origin.y", 64, -2048, 2048);
            int oz = intInRange(p, "origin.z", 0, -30_000_000, 30_000_000);
            int sx = intInRange(p, "size.x", 128, 1, 1024);
            int sy = intInRange(p, "size.y", 128, 1, 1024);
            int sz = intInRange(p, "size.z", 128, 1, 1024);
            boolean hasTest = hasAll(p, "test.x", "test.y", "test.z");
            out.add(new RegionDef(legacyId, str(p, "region.world", defaultWorldOf(p)),
                    ox, oy, oz, sx, sy, sz,
                    p.getProperty("owner"), p.getProperty("island"),
                    hasTest, intInRange(p, "test.x", 0, -30_000_000, 30_000_000),
                    intInRange(p, "test.y", 0, -2048, 2048), intInRange(p, "test.z", 0, -30_000_000, 30_000_000)));
            safeIds.add(legacyId);
        }
        for (String id : explicitIds) {
            if (!safeIds.add(id)) continue;
            String pre = "region." + id + ".";
            String world = normalizeWorld(str(p, pre + "world", defaultWorldOf(p)));
            int ox = intInRange(p, pre + "origin.x", 0, -30_000_000, 30_000_000);
            int oy = intInRange(p, pre + "origin.y", 64, -2048, 2048);
            int oz = intInRange(p, pre + "origin.z", 0, -30_000_000, 30_000_000);
            int sx = intInRange(p, pre + "size.x", 128, 1, 1024);
            int sy = intInRange(p, pre + "size.y", 128, 1, 1024);
            int sz = intInRange(p, pre + "size.z", 128, 1, 1024);
            boolean hasTest = hasAll(p, pre + "test.x", pre + "test.y", pre + "test.z");
            out.add(new RegionDef(id, world, ox, oy, oz, sx, sy, sz,
                    p.getProperty(pre + "owner"), p.getProperty(pre + "island"),
                    hasTest,
                    intInRange(p, pre + "test.x", 0, -30_000_000, 30_000_000),
                    intInRange(p, pre + "test.y", 0, -2048, 2048),
                    intInRange(p, pre + "test.z", 0, -30_000_000, 30_000_000)));
        }
        return List.copyOf(out);
    }

    private static String defaultWorldOf(Properties p) {
        return normalizeWorld(str(p, "defaultWorld", "minecraft:overworld"));
    }

    public static String normalizeWorld(String w) {
        if (w == null) return "minecraft:overworld";
        w = w.trim();
        if (w.isEmpty()) return "minecraft:overworld";
        if (w.equals("overworld")) return "minecraft:overworld";
        if (w.equals("the_nether") || w.equals("nether")) return "minecraft:the_nether";
        if (w.equals("the_end") || w.equals("end")) return "minecraft:the_end";
        return w.contains(":") ? w : "minecraft:" + w;
    }

    public static ForgeConfig load() {
        Properties p = new Properties();
        Path path = Paths.get("config", "starbeam-forge.properties");
        String source = "built-in defaults";
        if (Files.isRegularFile(path)) {
            try (InputStream in = Files.newInputStream(path)) {
                p.load(in);
                source = path.toAbsolutePath().toString();
            } catch (IOException e) {
                source = "defaults (" + path + " unreadable: " + e.getMessage() + ")";
            }
        }
        // System-property overrides: starbeam.forge.<key>. Any key is accepted, including region.<id>.*.
        boolean overridden = false;
        for (String name : System.getProperties().stringPropertyNames()) {
            if (name.startsWith("starbeam.forge.")) {
                String key = name.substring("starbeam.forge.".length());
                if (!key.isEmpty()) {
                    p.setProperty(key, System.getProperty(name));
                    overridden = true;
                }
            }
        }
        if (overridden) source = source + " + system properties";
        return new ForgeConfig(p, source);
    }

    /** Probe is enabled when all three coordinates are set (they are host-world coordinates). */
    public boolean probeEnabled() {
        return probeX != -1 && probeY != -1 && probeZ != -1;
    }

    public boolean probeConfigured() {
        return probeEnabled();
    }

    // ---------------------------------------------------------------- helpers

    private static boolean hasAll(Properties p, String... keys) {
        for (String k : keys) if (!p.containsKey(k)) return false;
        return true;
    }

    private static String str(Properties p, String key, String def) {
        String v = p.getProperty(key);
        return v == null ? def : v.trim();
    }

    private static boolean bool(Properties p, String key, boolean def) {
        String v = p.getProperty(key);
        if (v == null) return def;
        v = v.trim();
        if (v.equalsIgnoreCase("true") || v.equals("1") || v.equalsIgnoreCase("yes") || v.equalsIgnoreCase("on")) return true;
        if (v.equalsIgnoreCase("false") || v.equals("0") || v.equalsIgnoreCase("no") || v.equalsIgnoreCase("off")) return false;
        return def;
    }

    private static int intInRange(Properties p, String key, int def, int min, int max) {
        String v = p.getProperty(key);
        if (v == null) return def;
        try {
            int n = Integer.parseInt(v.trim());
            return (n < min || n > max) ? def : n;
        } catch (NumberFormatException e) {
            return def;
        }
    }

    private static double doubleInRange(Properties p, String key, double def, double min, double max) {
        String v = p.getProperty(key);
        if (v == null) return def;
        try {
            double n = Double.parseDouble(v.trim());
            return (n < min || n > max) ? def : n;
        } catch (NumberFormatException e) {
            return def;
        }
    }

    @Override
    public String toString() {
        return "enabled=" + enabled + " regions=" + regions + " lang=" + language + " dataDir=" + dataDir
                + " defaultWorld=" + defaultWorld + " queueCapacity=" + queueCapacity
                + " coalesceWindowMs=" + coalesceWindowMs + " archiveEnabled=" + archiveEnabled
                + " sbmDeflate=" + sbmDeflate + " autoAudit=" + autoAudit + " logBatches=" + logBatches
                + " preload=" + preload + " preloadOwners=" + preloadOwners + " trackPlayer=" + trackPlayer
                + " pollTicks=" + pollTicks + " probe=" + (probeX + "," + probeY + "," + probeZ + "@" + probeWorld)
                + " probeLogTicks=" + probeLogTicks + " fluidsPassable=" + fluidsPassable
                + " source=[" + source + "]";
    }
}
