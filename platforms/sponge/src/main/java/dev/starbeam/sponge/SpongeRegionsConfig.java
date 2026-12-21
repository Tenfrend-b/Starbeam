package dev.starbeam.sponge;

import dev.starbeam.platform.PlatformServiceConfig;
import dev.starbeam.platform.RegionSpec;
import org.yaml.snakeyaml.Yaml;

import java.io.IOException;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.io.Reader;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.nio.file.StandardCopyOption;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Properties;
import java.util.function.Consumer;

/**
 * Parses the Paper-compatible {@code config.yml} schema for the Sponge adapter: language, domain,
 * multi-region list, policy, archive/.sbm, runtime, diagnostics and test center. Pure Java (SnakeYAML
 * only) so it is unit-testable without Sponge.
 *
 * <p>This is the Sponge counterpart of Paper's {@code DomainConfig}; {@code SpongeRuntimeBootstrap}
 * turns it into platform-core's {@code PlatformServiceConfig} + {@code RegionSpec}s and
 * {@link SpongePlatformWorld} policies.</p>
 *
 * <p>Backward compatibility: a legacy single-region {@code starbeam.conf} (the first Sponge
 * adapter iteration) is converted when {@code config.yml} is absent. {@code -Dstarbeam.config}
 * selects another YAML file; {@code -Dstarbeam.world}, {@code -Dstarbeam.origin=x,y,z},
 * {@code -Dstarbeam.size=n|x,y,z} and {@code -Dstarbeam.tickInterval} override the single/default
 * region.</p>
 */
public final class SpongeRegionsConfig {
    public static final String DEFAULT_WORLD = "minecraft:overworld";

    /** One explicitly configured region ({@code regions.list[]}). */
    public static final class RegionDef {
        public String id;
        public String world;
        public int originX;
        public int originY = -64;
        public int originZ;
        public int sizeX = 256;
        public int sizeY = 256;
        public int sizeZ = 256;
        public String owner;
        public String islandId;
        public Integer testX;
        public Integer testY;
        public Integer testZ;
        public boolean fromExplicitList;
    }

    // language / domain
    public String language = "zh-CN";
    public String defaultWorld = DEFAULT_WORLD;
    public int domainOriginX = 0;
    public int domainOriginY = 64;
    public int domainOriginZ = 0;
    public boolean autoOriginFromIsland = false;
    public int domainSizeX = 128;
    public int domainSizeY = 128;
    public int domainSizeZ = 128;

    // baseline scan box (Paper config compatibility; the shared host scans whole regions)
    public int scanCenterX = 0;
    public int scanCenterY = 64;
    public int scanCenterZ = 0;
    public int scanRadius = 64;
    public int scanMinY = 64;
    public int scanMaxY = 191;

    // test build center (world coords) for single mode
    public int testCenterX = 48;
    public int testCenterY = 96;
    public int testCenterZ = 48;

    // policy
    public String policyMode = SpongeBlockPolicy.MODE_PASSABLE_LIST;
    public final List<String> extraPassable = new ArrayList<>();
    public final List<String> barrierList = new ArrayList<>();

    // archive / sbm
    public boolean archiveEnabled = true;
    public String archiveDirectory = "group-archive";
    public String sbmFile = "starmap/domain.sbm";
    public boolean sbmDeflate = true;
    public boolean sbmWarmLoad = false;
    public boolean autoAudit = true;
    public boolean logBatches = true;

    // runtime / diagnostics
    public int queueCapacity = 1024;
    public int coalesceWindowMs = 250;
    public int tickInterval = 1;
    public String trackPlayer = "";
    public int trackLogEvery = 25;
    public double trackSlowSyncMs = 5.0;
    public double trackSlowEngineMs = 25.0;

    // regions
    public String regionMode = "single";
    public int regionSizeX = 256;
    public int regionSizeY = 256;
    public int regionSizeZ = 256;
    public int regionYOrigin = -64;
    public int regionMargin = 16;
    public boolean regionAutoSize = false;
    public boolean regionPreload = false;
    public final List<String> preloadOwners = new ArrayList<>();
    public final List<RegionDef> regionList = new ArrayList<>();

    public Path configFile;
    public boolean legacyConverted = false;

    private SpongeRegionsConfig() {
    }

    // ------------------------------------------------------------------ loading

    /**
     * Loads {@code <configDir>/config.yml}, creating it from the bundled template on first start.
     * Falls back to a legacy {@code starbeam.conf} when no YAML config exists.
     */
    public static SpongeRegionsConfig load(Path configDir, Properties systemProperties) {
        Path dir = configDir != null ? configDir : Paths.get("config", "starbeam");
        Properties sys = systemProperties == null ? new Properties() : systemProperties;
        String custom = trimmed(sys.getProperty("starbeam.config"));
        Path file = custom != null ? Paths.get(custom) : dir.resolve("config.yml");
        try {
            if (!Files.exists(file)) {
                Path legacy = dir.resolve("starbeam.conf");
                if (custom == null && Files.isRegularFile(legacy)) {
                    SpongeRegionsConfig c = fromLegacy(legacy, sys);
                    c.configFile = legacy;
                    c.legacyConverted = true;
                    return c;
                }
                Path parent = file.toAbsolutePath().getParent();
                if (parent != null) {
                    Files.createDirectories(parent);
                }
                try (InputStream in = SpongeRegionsConfig.class.getResourceAsStream("/config.yml")) {
                    if (in == null) {
                        throw new IllegalStateException("bundled /config.yml template is missing from the Starbeam jar");
                    }
                    Files.copy(in, file, StandardCopyOption.REPLACE_EXISTING);
                }
            }
            Map<String, Object> root = readYaml(file);
            SpongeRegionsConfig c = fromMap(root, file);
            applySystemOverrides(c, sys);
            return c;
        } catch (IOException e) {
            throw new IllegalStateException("Starbeam cannot read or create its config file " + file
                    + ": " + e.getMessage(), e);
        }
    }

    @SuppressWarnings("unchecked")
    private static Map<String, Object> readYaml(Path file) throws IOException {
        try (Reader reader = Files.newBufferedReader(file, StandardCharsets.UTF_8)) {
            Object loaded = new Yaml().load(reader);
            if (loaded == null) {
                return new LinkedHashMap<>();
            }
            if (!(loaded instanceof Map<?, ?> map)) {
                throw new IllegalArgumentException("config root must be a YAML mapping: " + file);
            }
            return (Map<String, Object>) map;
        } catch (RuntimeException e) {
            throw new IllegalArgumentException("Starbeam: invalid YAML in " + file + ": " + e.getMessage(), e);
        }
    }

    /** Builds a config from a parsed YAML map (exposed for tests). */
    @SuppressWarnings("unchecked")
    public static SpongeRegionsConfig fromMap(Map<String, Object> root, Path configFile) {
        SpongeRegionsConfig c = new SpongeRegionsConfig();
        c.configFile = configFile;
        if (root == null) {
            root = Map.of();
        }

        c.language = str(root, "language", c.language);
        c.defaultWorld = str(root, "domain.world", c.defaultWorld);
        c.domainOriginX = integer(root, "domain.origin-x", 0);
        c.domainOriginY = integer(root, "domain.origin-y", 0);
        c.domainOriginZ = integer(root, "domain.origin-z", 0);
        c.autoOriginFromIsland = bool(root, "domain.auto-origin-from-island", false);
        c.domainSizeX = pageRound(integer(root, "domain.size-x", 128));
        c.domainSizeY = pageRound(integer(root, "domain.size-y", 128));
        c.domainSizeZ = pageRound(integer(root, "domain.size-z", 128));

        c.scanCenterX = integer(root, "scan.center-x", c.domainOriginX + c.domainSizeX / 2);
        c.scanCenterY = integer(root, "scan.center-y", c.domainOriginY + c.domainSizeY / 2);
        c.scanCenterZ = integer(root, "scan.center-z", c.domainOriginZ + c.domainSizeZ / 2);
        c.scanRadius = Math.max(1, integer(root, "scan.radius", Math.max(8, Math.max(c.domainSizeX, c.domainSizeZ) / 2)));
        c.scanMinY = integer(root, "scan.min-y", c.domainOriginY);
        c.scanMaxY = integer(root, "scan.max-y", c.domainOriginY + c.domainSizeY - 1);

        c.testCenterX = integer(root, "test.center-x", c.scanCenterX);
        c.testCenterY = integer(root, "test.center-y", c.scanCenterY + 32);
        c.testCenterZ = integer(root, "test.center-z", c.scanCenterZ);

        c.policyMode = str(root, "policy.mode", SpongeBlockPolicy.MODE_PASSABLE_LIST).trim().toLowerCase(Locale.ROOT);
        if (c.policyMode.equals("barriers") || c.policyMode.equals("barrier") || c.policyMode.equals("barrier_whitelist")) {
            c.policyMode = SpongeBlockPolicy.MODE_BARRIER_LIST;
        } else if (c.policyMode.equals("passable") || c.policyMode.equals("passable_whitelist")
                || c.policyMode.equals("air-only") || c.policyMode.isEmpty()) {
            c.policyMode = SpongeBlockPolicy.MODE_PASSABLE_LIST;
        } else if (!c.policyMode.equals(SpongeBlockPolicy.MODE_PASSABLE_LIST)
                && !c.policyMode.equals(SpongeBlockPolicy.MODE_BARRIER_LIST)) {
            throw new IllegalArgumentException("Starbeam config: policy.mode must be passable-list or barrier-list, got '"
                    + c.policyMode + "'");
        }
        c.extraPassable.addAll(strList(root, "policy.extra-passable"));
        c.barrierList.addAll(strList(root, "policy.barrier-list"));

        c.archiveEnabled = bool(root, "archive.enabled", true);
        c.archiveDirectory = str(root, "archive.directory", "group-archive");
        c.sbmFile = str(root, "archive.sbm-file", "starmap/domain.sbm");
        c.sbmDeflate = bool(root, "archive.sbm-deflate", true);
        c.sbmWarmLoad = bool(root, "archive.sbm-warm-load", false);
        c.autoAudit = bool(root, "debug.auto-audit", true);
        c.logBatches = bool(root, "debug.log-batches", true);

        c.queueCapacity = Math.max(1, integer(root, "runtime.queue-capacity", 1024));
        c.coalesceWindowMs = clamp(integer(root, "runtime.coalesce-window-ms", 250), 0, 10_000);
        // Sponge-specific optional key (Paper derives tick cadence differently).
        c.tickInterval = clamp(integer(root, "runtime.tick-interval", 1), 1, 72000);

        c.trackPlayer = str(root, "diagnostics.track-player", "").trim();
        c.trackLogEvery = Math.max(1, integer(root, "diagnostics.track-log-every", 25));
        c.trackSlowSyncMs = Math.max(0.1, decimal(root, "diagnostics.track-slow-sync-ms", 5.0));
        c.trackSlowEngineMs = Math.max(0.1, decimal(root, "diagnostics.track-slow-engine-ms", 25.0));

        c.regionMode = str(root, "regions.mode", "single").trim().toLowerCase(Locale.ROOT);
        if (!c.regionMode.equals("single") && !c.regionMode.equals("islands") && !c.regionMode.equals("multi")) {
            throw new IllegalArgumentException("Starbeam config: regions.mode must be single, islands or multi, got '"
                    + c.regionMode + "'");
        }
        c.regionSizeX = pageRound(integer(root, "regions.size-x", 256));
        c.regionSizeY = pageRound(integer(root, "regions.size-y", 256));
        c.regionSizeZ = pageRound(integer(root, "regions.size-z", 256));
        c.regionYOrigin = integer(root, "regions.y-origin", -64);
        c.regionMargin = Math.max(0, integer(root, "regions.margin", 16));
        c.regionAutoSize = bool(root, "regions.auto-size", false);
        c.regionPreload = bool(root, "regions.preload", false);
        c.preloadOwners.addAll(strList(root, "regions.preload-owners"));

        List<Map<String, Object>> list = mapList(root, "regions.list");
        int idx = 0;
        for (Map<String, Object> m : list) {
            idx++;
            RegionDef r = new RegionDef();
            r.fromExplicitList = true;
            r.id = m.get("id") == null ? "region-" + idx : String.valueOf(m.get("id")).trim();
            r.world = m.get("world") == null ? c.defaultWorld : String.valueOf(m.get("world")).trim();
            r.originX = num(m.get("origin-x"), 0);
            r.originY = num(m.get("origin-y"), c.regionYOrigin);
            r.originZ = num(m.get("origin-z"), 0);
            r.sizeX = pageRound(num(m.get("size-x"), c.regionSizeX));
            r.sizeY = pageRound(num(m.get("size-y"), c.regionSizeY));
            r.sizeZ = pageRound(num(m.get("size-z"), c.regionSizeZ));
            r.owner = m.get("owner") == null ? null : String.valueOf(m.get("owner")).trim();
            r.islandId = m.get("island") == null ? null : String.valueOf(m.get("island")).trim();
            if (m.get("test-x") != null || m.get("test-y") != null || m.get("test-z") != null) {
                r.testX = num(m.get("test-x"), r.originX + r.sizeX / 2);
                r.testY = num(m.get("test-y"), r.originY + r.sizeY / 2);
                r.testZ = num(m.get("test-z"), r.originZ + r.sizeZ / 2);
            }
            c.regionList.add(r);
        }
        return c;
    }

    private static void applySystemOverrides(SpongeRegionsConfig c, Properties sys) {
        String tick = trimmed(sys.getProperty("starbeam.tickInterval"));
        if (tick != null) {
            c.tickInterval = clamp(parseInt("starbeam.tickInterval", tick), 1, 72000);
        }
        // Legacy convenience overrides apply to single mode / the primary explicit region only.
        String world = trimmed(sys.getProperty("starbeam.world"));
        String origin = trimmed(sys.getProperty("starbeam.origin"));
        String size = trimmed(sys.getProperty("starbeam.size"));
        if (world == null && origin == null && size == null) {
            return;
        }
        if ("single".equals(c.regionMode) || c.regionList.isEmpty()) {
            if (world != null) {
                c.defaultWorld = world;
            }
            if (origin != null) {
                int[] v = parseTriple("starbeam.origin", origin);
                c.domainOriginX = v[0];
                c.domainOriginY = v[1];
                c.domainOriginZ = v[2];
            }
            if (size != null) {
                int[] v = parseSize("starbeam.size", size);
                c.domainSizeX = pageRound(v[0]);
                c.domainSizeY = pageRound(v[1]);
                c.domainSizeZ = pageRound(v[2]);
            }
        } else {
            RegionDef r = c.regionList.get(0);
            if (world != null) {
                r.world = world;
            }
            if (origin != null) {
                int[] v = parseTriple("starbeam.origin", origin);
                r.originX = v[0];
                r.originY = v[1];
                r.originZ = v[2];
            }
            if (size != null) {
                int[] v = parseSize("starbeam.size", size);
                r.sizeX = pageRound(v[0]);
                r.sizeY = pageRound(v[1]);
                r.sizeZ = pageRound(v[2]);
            }
        }
    }

    /** Converts the first-iteration Sponge {@code starbeam.conf} to the full config model. */
    private static SpongeRegionsConfig fromLegacy(Path legacy, Properties sys) throws IOException {
        Properties p = new Properties();
        try (Reader r = Files.newBufferedReader(legacy, StandardCharsets.UTF_8)) {
            p.load(r);
        }
        SpongeRegionsConfig c = new SpongeRegionsConfig();
        String world = prop(p, sys, "world", DEFAULT_WORLD);
        String originOverride = trimmed(sys.getProperty("starbeam.origin"));
        int[] origin = originOverride != null ? parseTriple("starbeam.origin", originOverride)
                : new int[]{
                parseInt("originX", prop(p, sys, "originX", "0")),
                parseInt("originY", prop(p, sys, "originY", "64")),
                parseInt("originZ", prop(p, sys, "originZ", "0"))};
        String sizeOverride = trimmed(sys.getProperty("starbeam.size"));
        int[] size = sizeOverride != null ? parseSize("starbeam.size", sizeOverride)
                : new int[]{
                parseInt("sizeX", prop(p, sys, "sizeX", "128")),
                parseInt("sizeY", prop(p, sys, "sizeY", "128")),
                parseInt("sizeZ", prop(p, sys, "sizeZ", "128"))};
        c.defaultWorld = world;
        c.domainOriginX = origin[0];
        c.domainOriginY = origin[1];
        c.domainOriginZ = origin[2];
        c.domainSizeX = pageRound(size[0]);
        c.domainSizeY = pageRound(size[1]);
        c.domainSizeZ = pageRound(size[2]);
        c.testCenterX = c.domainOriginX + c.domainSizeX / 2;
        c.testCenterY = c.domainOriginY + c.domainSizeY / 2;
        c.testCenterZ = c.domainOriginZ + c.domainSizeZ / 2;
        c.scanCenterX = c.testCenterX;
        c.scanCenterY = c.testCenterY;
        c.scanCenterZ = c.testCenterZ;
        c.scanMinY = c.domainOriginY;
        c.scanMaxY = c.domainOriginY + c.domainSizeY - 1;
        c.queueCapacity = Math.max(1, parseInt("queueCapacity", prop(p, sys, "queueCapacity", "64")));
        c.tickInterval = Math.max(1, parseInt("tickInterval", prop(p, sys, "tickInterval", "1")));
        c.coalesceWindowMs = clamp(parseInt("starbeam.coalesceWindowMs", prop(p, sys, "coalesceWindowMs", "250")), 0, 10_000);
        // The first iteration treated water/lava as passable; preserve that for old configs.
        c.extraPassable.add("WATER");
        c.extraPassable.add("LAVA");
        return c;
    }

    private static String prop(Properties file, Properties sys, String key, String def) {
        String v = sys.getProperty("starbeam." + key);
        if (v != null && !v.isBlank()) {
            return v.trim();
        }
        v = file.getProperty(key);
        return v != null && !v.isBlank() ? v.trim() : def;
    }

    // ------------------------------------------------------------------ derived / helpers

    public SpongeBlockPolicy policy() {
        return SpongeBlockPolicy.fromConfig(policyMode, extraPassable, barrierList);
    }

    public boolean multiRegion() {
        return !"single".equalsIgnoreCase(regionMode);
    }

    /**
     * Effective region bindings. Single mode -> one region {@code default} using the domain
     * settings. Multi/islands mode -> the explicit {@code regions.list} (Sponge has no BentoBox
     * islands; {@code islands} therefore behaves like {@code multi}).
     */
    public List<RegionDef> effectiveRegions() {
        List<RegionDef> out = new ArrayList<>();
        if (!multiRegion()) {
            RegionDef r = new RegionDef();
            r.id = "default";
            r.world = defaultWorld;
            r.originX = domainOriginX;
            r.originY = domainOriginY;
            r.originZ = domainOriginZ;
            r.sizeX = domainSizeX;
            r.sizeY = domainSizeY;
            r.sizeZ = domainSizeZ;
            r.testX = testCenterX;
            r.testY = testCenterY;
            r.testZ = testCenterZ;
            r.fromExplicitList = false;
            out.add(r);
            return out;
        }
        out.addAll(regionList);
        return out;
    }

    /** Effective test center for a region: explicit, else global if inside, else region center. */
    public int[] testCenterFor(RegionDef r) {
        if (r.testX != null && r.testY != null && r.testZ != null) {
            return new int[]{r.testX, r.testY, r.testZ};
        }
        boolean inside = testCenterX >= r.originX && testCenterX < r.originX + r.sizeX
                && testCenterY >= r.originY && testCenterY < r.originY + r.sizeY
                && testCenterZ >= r.originZ && testCenterZ < r.originZ + r.sizeZ;
        if (inside) {
            return new int[]{testCenterX, testCenterY, testCenterZ};
        }
        return new int[]{r.originX + r.sizeX / 2, r.originY + r.sizeY / 2, r.originZ + r.sizeZ / 2};
    }

    /**
     * Maps this config to platform-core's {@link PlatformServiceConfig}. The shared runtime
     * stores archives/SBM under {@code dataDirectory/regions/<id>/...}.
     */
    public PlatformServiceConfig toServiceConfig(Path dataDirectory, Consumer<String> logger) {
        return PlatformServiceConfig.builder()
                .language(language)
                .dataDirectory(dataDirectory)
                .defaultWorld(defaultWorld)
                .queueCapacity(queueCapacity)
                .coalesceWindowMs(coalesceWindowMs)
                .archiveEnabled(archiveEnabled)
                .sbmDeflate(sbmDeflate)
                .autoAudit(autoAudit)
                .logBatches(logBatches)
                .preload(regionPreload)
                .preloadOwners(preloadOwners)
                .trackPlayer(trackPlayer)
                .trackLogEvery(trackLogEvery)
                .trackSlowSyncMs(trackSlowSyncMs)
                .trackSlowEngineMs(trackSlowEngineMs)
                .logger(logger == null ? m -> { } : logger)
                .build();
    }

    /**
     * Maps effective region bindings to platform-core {@link RegionSpec}s. Single mode -> one
     * {@code default} region; multi/islands -> explicit {@code regions.list} (Sponge has no
     * BentoBox, so {@code islands} == {@code multi} with explicit entries). Duplicate ids and
     * invalid extents are rejected before the service starts.
     */
    public List<RegionSpec> toRegionSpecs() {
        List<RegionSpec> out = new ArrayList<>();
        java.util.Set<String> ids = new java.util.HashSet<>();
        for (RegionDef r : effectiveRegions()) {
            if (r.id == null || r.id.isBlank()) {
                throw new IllegalArgumentException("Starbeam config: region id must not be blank");
            }
            String id = RegionSpec.sanitizeId(r.id);
            if (!ids.add(id)) {
                throw new IllegalArgumentException("Starbeam config: duplicate region id '" + id + "'");
            }
            if (r.world == null || r.world.isBlank()) {
                throw new IllegalArgumentException("Starbeam config: region '" + id + "' has no world");
            }
            int[] test = testCenterFor(r);
            RegionSpec.Builder b = RegionSpec.builder(id)
                    .world(r.world.trim())
                    .origin(r.originX, r.originY, r.originZ)
                    .size(r.sizeX, r.sizeY, r.sizeZ)
                    .testCenter(test[0], test[1], test[2]);
            if (r.owner != null && !r.owner.isBlank()) {
                b.owner(r.owner.trim());
            }
            if (r.islandId != null && !r.islandId.isBlank()) {
                b.island(r.islandId.trim());
            }
            out.add(b.build());
        }
        if (out.isEmpty()) {
            throw new IllegalArgumentException("Starbeam config: no regions are configured (regions.mode="
                    + regionMode + ", regions.list is empty)");
        }
        return out;
    }

    public static int pageRound(int value) {
        int v = ((value + 15) >>> 4) << 4;
        return Math.max(16, Math.min(1024, v));
    }

    public String describe() {
        StringBuilder sb = new StringBuilder();
        sb.append("language=").append(language).append(" mode=").append(regionMode)
                .append(" policy=").append(policyMode).append(" queueCapacity=").append(queueCapacity)
                .append(" coalesceWindowMs=").append(coalesceWindowMs).append(" tickInterval=").append(tickInterval)
                .append(" archive=").append(archiveEnabled).append(" sbmDeflate=").append(sbmDeflate);
        for (RegionDef r : effectiveRegions()) {
            sb.append(" [").append(r.id).append(" world=").append(r.world)
                    .append(" origin=(").append(r.originX).append(',').append(r.originY).append(',').append(r.originZ)
                    .append(") size=").append(r.sizeX).append('x').append(r.sizeY).append('x').append(r.sizeZ).append(']');
        }
        return sb.toString();
    }

    // ------------------------------------------------------------------ YAML helpers

    @SuppressWarnings("unchecked")
    private static Object get(Map<String, Object> root, String path) {
        Object cur = root;
        for (String part : path.split("\\.")) {
            if (!(cur instanceof Map<?, ?> m)) {
                return null;
            }
            cur = m.get(part);
        }
        return cur;
    }

    private static String str(Map<String, Object> root, String path, String def) {
        Object v = get(root, path);
        return v == null ? def : String.valueOf(v).trim();
    }

    private static int integer(Map<String, Object> root, String path, int def) {
        Object v = get(root, path);
        if (v == null) {
            return def;
        }
        if (v instanceof Number n) {
            return n.intValue();
        }
        try {
            return Integer.parseInt(String.valueOf(v).trim());
        } catch (NumberFormatException e) {
            throw new IllegalArgumentException("Starbeam config: '" + path + "' must be an integer, got '" + v + "'");
        }
    }

    private static double decimal(Map<String, Object> root, String path, double def) {
        Object v = get(root, path);
        if (v == null) {
            return def;
        }
        if (v instanceof Number n) {
            return n.doubleValue();
        }
        try {
            return Double.parseDouble(String.valueOf(v).trim());
        } catch (NumberFormatException e) {
            throw new IllegalArgumentException("Starbeam config: '" + path + "' must be a number, got '" + v + "'");
        }
    }

    private static boolean bool(Map<String, Object> root, String path, boolean def) {
        Object v = get(root, path);
        if (v == null) {
            return def;
        }
        if (v instanceof Boolean b) {
            return b;
        }
        String s = String.valueOf(v).trim().toLowerCase(Locale.ROOT);
        if (s.equals("true")) {
            return true;
        }
        if (s.equals("false")) {
            return false;
        }
        throw new IllegalArgumentException("Starbeam config: '" + path + "' must be true or false, got '" + v + "'");
    }

    private static List<String> strList(Map<String, Object> root, String path) {
        Object v = get(root, path);
        List<String> out = new ArrayList<>();
        if (v == null) {
            return out;
        }
        if (v instanceof List<?> list) {
            for (Object o : list) {
                if (o != null && !String.valueOf(o).isBlank()) {
                    out.add(String.valueOf(o).trim());
                }
            }
            return out;
        }
        // tolerate a single scalar (e.g. "extra-passable: WATER")
        String s = String.valueOf(v).trim();
        if (!s.isEmpty()) {
            for (String part : s.split(",")) {
                if (!part.isBlank()) {
                    out.add(part.trim());
                }
            }
        }
        return out;
    }

    @SuppressWarnings("unchecked")
    private static List<Map<String, Object>> mapList(Map<String, Object> root, String path) {
        Object v = get(root, path);
        List<Map<String, Object>> out = new ArrayList<>();
        if (v instanceof List<?> list) {
            for (Object o : list) {
                if (o instanceof Map<?, ?> m) {
                    out.add((Map<String, Object>) m);
                }
            }
        }
        return out;
    }

    private static int num(Object v, int def) {
        if (v == null) {
            return def;
        }
        if (v instanceof Number n) {
            return n.intValue();
        }
        try {
            return Integer.parseInt(String.valueOf(v).trim());
        } catch (NumberFormatException e) {
            throw new IllegalArgumentException("Starbeam config: expected an integer, got '" + v + "'");
        }
    }

    private static String trimmed(String s) {
        if (s == null) {
            return null;
        }
        String t = s.trim();
        return t.isEmpty() ? null : t;
    }

    private static int parseInt(String key, String raw) {
        try {
            return Integer.parseInt(raw.trim());
        } catch (NumberFormatException e) {
            throw new IllegalArgumentException("Starbeam config: '" + key + "' must be an integer, got '" + raw + "'");
        }
    }

    private static int[] parseTriple(String key, String raw) {
        String[] parts = raw.split(",", -1);
        if (parts.length != 3) {
            throw new IllegalArgumentException("Starbeam config: '" + key + "' must be x,y,z, got '" + raw + "'");
        }
        return new int[]{parseInt(key, parts[0]), parseInt(key, parts[1]), parseInt(key, parts[2])};
    }

    private static int[] parseSize(String key, String raw) {
        if (raw.indexOf(',') < 0) {
            int n = parseInt(key, raw);
            return new int[]{n, n, n};
        }
        return parseTriple(key, raw);
    }

    private static int clamp(int v, int min, int max) {
        return Math.max(min, Math.min(max, v));
    }
}
