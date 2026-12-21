package dev.starbeam.sponge;

import java.io.IOException;
import java.io.Reader;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Properties;

/**
 * Plain-Java configuration for the Sponge adapter. No Sponge types are used here so the parser is
 * unit-testable without a server.
 *
 * <p>Resolution order (highest first): JVM system properties ({@code -Dstarbeam.*}), the config
 * file ({@code <plugin config dir>/starbeam.conf}, plain {@code key = value}), hard-coded defaults.
 * The file is created with commented defaults on first start.</p>
 */
public final class SpongeConfig {
    public static final String DEFAULT_WORLD = "minecraft:overworld";
    public static final String DEFAULT_REGION_ID = "sponge-overworld";
    public static final int DEFAULT_ORIGIN_X = 0;
    public static final int DEFAULT_ORIGIN_Y = 64;
    public static final int DEFAULT_ORIGIN_Z = 0;
    /** 128^3 = 2,097,152 cells. Chosen as the default so a spawn-area dome works out of the box. */
    public static final int DEFAULT_SIZE = 128;
    public static final int MAX_SIZE = 1024;
    public static final int DEFAULT_QUEUE_CAPACITY = 64;
    public static final long DEFAULT_FLUSH_TIMEOUT_MILLIS = 5000L;
    public static final int DEFAULT_TICK_INTERVAL = 1;
    public static final String DEFAULT_POLICY_VERSION = "sponge-v1";
    public static final boolean DEFAULT_AUTO_RESYNC_ON_OVERLOAD = true;

    public static final String TEMPLATE = String.join("\n",
            "# Starbeam 1.1 - Sponge adapter configuration",
            "#",
            "# The host world below is a region of the Sponge world; local coordinates are",
            "#   local = world - origin,  x in [0, sizeX), y in [0, sizeY), z in [0, sizeZ).",
            "# The region must have its chunks loaded (e.g. a spawn/force-loaded area): the initial",
            "# baseline scan is synchronous on the server thread and reads sizeX*sizeY*sizeZ blocks.",
            "# A 128^3 region is 2,097,152 cells; use 64^3 or smaller on slow/spinning disks.",
            "#",
            "# Every key can be overridden with a JVM system property: -Dstarbeam.<key>=<value>",
            "# Convenience forms: -Dstarbeam.origin=x,y,z  -Dstarbeam.size=n  or  -Dstarbeam.size=x,y,z",
            "# Full config path override: -Dstarbeam.config=/path/to/starbeam.conf",
            "",
            "# Sponge world key (namespace:path). Default is the overworld.",
            "world = " + DEFAULT_WORLD,
            "# Label used in PlatformGroupInfo.regionId and stats; any non-blank string.",
            "regionId = " + DEFAULT_REGION_ID,
            "",
            "# Host-world position of local (0,0,0) and the region extents (each axis 1..1024).",
            "originX = " + DEFAULT_ORIGIN_X,
            "originY = " + DEFAULT_ORIGIN_Y,
            "originZ = " + DEFAULT_ORIGIN_Z,
            "sizeX = " + DEFAULT_SIZE,
            "sizeY = " + DEFAULT_SIZE,
            "sizeZ = " + DEFAULT_SIZE,
            "",
            "# Embedded PlatformHost settings (see starbeam-platform/README.md).",
            "queueCapacity = " + DEFAULT_QUEUE_CAPACITY,
            "flushTimeoutMillis = " + DEFAULT_FLUSH_TIMEOUT_MILLIS,
            "policyVersion = " + DEFAULT_POLICY_VERSION,
            "autoResyncOnOverload = " + DEFAULT_AUTO_RESYNC_ON_OVERLOAD,
            "",
            "# Server ticks between host.tick() calls (1 = every tick). Larger values batch up",
            "# notifications for longer; queries stay PENDING until the next tick applies them.",
            "tickInterval = " + DEFAULT_TICK_INTERVAL,
            "");

    private final String world;
    private final String regionId;
    private final int originX;
    private final int originY;
    private final int originZ;
    private final int sizeX;
    private final int sizeY;
    private final int sizeZ;
    private final int queueCapacity;
    private final long flushTimeoutMillis;
    private final int tickInterval;
    private final String policyVersion;
    private final boolean autoResyncOnOverload;
    private final Path configFile;

    private SpongeConfig(String world, String regionId,
                         int originX, int originY, int originZ,
                         int sizeX, int sizeY, int sizeZ,
                         int queueCapacity, long flushTimeoutMillis, int tickInterval,
                         String policyVersion, boolean autoResyncOnOverload, Path configFile) {
        this.world = world;
        this.regionId = regionId;
        this.originX = originX;
        this.originY = originY;
        this.originZ = originZ;
        this.sizeX = sizeX;
        this.sizeY = sizeY;
        this.sizeZ = sizeZ;
        this.queueCapacity = queueCapacity;
        this.flushTimeoutMillis = flushTimeoutMillis;
        this.tickInterval = tickInterval;
        this.policyVersion = policyVersion;
        this.autoResyncOnOverload = autoResyncOnOverload;
        this.configFile = configFile;
    }

    /**
     * Loads (and on first use writes) the config file. {@code configDir} may be {@code null} for
     * tests/defaults, in which case {@code config/starbeam} is used unless {@code -Dstarbeam.config}
     * points somewhere else.
     */
    public static SpongeConfig load(Path configDir, Properties systemProperties) {
        Path dir = configDir != null ? configDir : Paths.get("config", "starbeam");
        String custom = systemProperties == null ? null : trimmed(systemProperties.getProperty("starbeam.config"));
        Path file = custom != null ? Paths.get(custom) : dir.resolve("starbeam.conf");

        Map<String, String> fileValues = new LinkedHashMap<>();
        try {
            if (!Files.exists(file)) {
                Path parent = file.toAbsolutePath().getParent();
                if (parent != null) {
                    Files.createDirectories(parent);
                }
                Files.writeString(file, TEMPLATE, StandardCharsets.UTF_8);
            }
            Properties p = new Properties();
            try (Reader reader = Files.newBufferedReader(file, StandardCharsets.UTF_8)) {
                p.load(reader);
            }
            for (String name : p.stringPropertyNames()) {
                fileValues.put(name.trim(), p.getProperty(name).trim());
            }
        } catch (IOException e) {
            throw new IllegalStateException("Starbeam cannot read or create its config file " + file
                    + ": " + e.getMessage(), e);
        }
        return from(fileValues, systemProperties, file);
    }

    static SpongeConfig from(Map<String, String> fileValues, Properties systemProperties, Path configFile) {
        Properties sys = systemProperties == null ? new Properties() : systemProperties;

        String world = value("world", DEFAULT_WORLD, fileValues, sys);
        String regionId = value("regionId", DEFAULT_REGION_ID, fileValues, sys);
        int ox = intValue("originX", DEFAULT_ORIGIN_X, fileValues, sys);
        int oy = intValue("originY", DEFAULT_ORIGIN_Y, fileValues, sys);
        int oz = intValue("originZ", DEFAULT_ORIGIN_Z, fileValues, sys);
        int sx = intValue("sizeX", DEFAULT_SIZE, fileValues, sys);
        int sy = intValue("sizeY", DEFAULT_SIZE, fileValues, sys);
        int sz = intValue("sizeZ", DEFAULT_SIZE, fileValues, sys);

        String origin = trimmed(sys.getProperty("starbeam.origin"));
        if (origin != null) {
            int[] v = parseTriple("starbeam.origin", origin);
            ox = v[0];
            oy = v[1];
            oz = v[2];
        }
        // Individual -Dstarbeam.originX/Y/Z override the convenience triple.
        ox = axisOverride("originX", ox, sys);
        oy = axisOverride("originY", oy, sys);
        oz = axisOverride("originZ", oz, sys);
        String size = trimmed(sys.getProperty("starbeam.size"));
        if (size != null) {
            int[] v = parseSize("starbeam.size", size);
            sx = v[0];
            sy = v[1];
            sz = v[2];
        }
        // Individual -Dstarbeam.sizeX/Y/Z override the convenience uniform/triple size.
        sx = axisOverride("sizeX", sx, sys);
        sy = axisOverride("sizeY", sy, sys);
        sz = axisOverride("sizeZ", sz, sys);

        int queueCapacity = intValue("queueCapacity", DEFAULT_QUEUE_CAPACITY, fileValues, sys);
        long flushTimeoutMillis = longValue("flushTimeoutMillis", DEFAULT_FLUSH_TIMEOUT_MILLIS, fileValues, sys);
        int tickInterval = intValue("tickInterval", DEFAULT_TICK_INTERVAL, fileValues, sys);
        String policyVersion = value("policyVersion", DEFAULT_POLICY_VERSION, fileValues, sys);
        boolean autoResync = boolValue("autoResyncOnOverload", DEFAULT_AUTO_RESYNC_ON_OVERLOAD, fileValues, sys);

        if (world.isEmpty()) {
            throw new IllegalArgumentException("starbeam config: 'world' must not be blank");
        }
        if (regionId.isEmpty()) {
            throw new IllegalArgumentException("starbeam config: 'regionId' must not be blank");
        }
        requireRange("sizeX", sx, 1, MAX_SIZE);
        requireRange("sizeY", sy, 1, MAX_SIZE);
        requireRange("sizeZ", sz, 1, MAX_SIZE);
        requireRange("queueCapacity", queueCapacity, 1, 65536);
        requireRange("flushTimeoutMillis", flushTimeoutMillis, 1L, 600_000L);
        requireRange("tickInterval", tickInterval, 1, 72000);
        if (policyVersion.isEmpty()) {
            throw new IllegalArgumentException("starbeam config: 'policyVersion' must not be blank");
        }

        return new SpongeConfig(world, regionId, ox, oy, oz, sx, sy, sz, queueCapacity,
                flushTimeoutMillis, tickInterval, policyVersion, autoResync, configFile);
    }

    private static String value(String key, String def, Map<String, String> file, Properties sys) {
        String v = file.getOrDefault(key, def);
        String o = trimmed(sys.getProperty("starbeam." + key));
        return o != null ? o : v;
    }

    private static int intValue(String key, int def, Map<String, String> file, Properties sys) {
        return (int) longValue(key, def, file, sys);
    }

    private static int axisOverride(String key, int current, Properties sys) {
        String raw = trimmed(sys.getProperty("starbeam." + key));
        if (raw == null) {
            return current;
        }
        try {
            return Integer.parseInt(raw);
        } catch (NumberFormatException e) {
            throw new IllegalArgumentException("starbeam config: 'starbeam." + key
                    + "' must be an integer, got '" + raw + "'");
        }
    }

    private static long longValue(String key, long def, Map<String, String> file, Properties sys) {
        String raw = value(key, Long.toString(def), file, sys);
        try {
            return Long.parseLong(raw);
        } catch (NumberFormatException e) {
            throw new IllegalArgumentException("starbeam config: '" + key + "' must be an integer, got '"
                    + raw + "'");
        }
    }

    private static boolean boolValue(String key, boolean def, Map<String, String> file, Properties sys) {
        String raw = value(key, Boolean.toString(def), file, sys).toLowerCase(java.util.Locale.ROOT);
        if ("true".equals(raw)) {
            return true;
        }
        if ("false".equals(raw)) {
            return false;
        }
        throw new IllegalArgumentException("starbeam config: '" + key + "' must be true or false, got '"
                + raw + "'");
    }

    private static int[] parseTriple(String key, String raw) {
        String[] parts = raw.split(",", -1);
        if (parts.length != 3) {
            throw new IllegalArgumentException("starbeam config: '" + key + "' must be x,y,z, got '" + raw + "'");
        }
        int[] out = new int[3];
        for (int i = 0; i < 3; i++) {
            try {
                out[i] = Integer.parseInt(parts[i].trim());
            } catch (NumberFormatException e) {
                throw new IllegalArgumentException("starbeam config: '" + key + "' has a non-integer component: '"
                        + raw + "'");
            }
        }
        return out;
    }

    private static int[] parseSize(String key, String raw) {
        if (raw.indexOf(',') < 0) {
            String n = raw.trim();
            int v;
            try {
                v = Integer.parseInt(n);
            } catch (NumberFormatException e) {
                throw new IllegalArgumentException("starbeam config: '" + key + "' must be n or x,y,z, got '"
                        + raw + "'");
            }
            return new int[]{v, v, v};
        }
        return parseTriple(key, raw);
    }

    private static void requireRange(String key, long v, long min, long max) {
        if (v < min || v > max) {
            throw new IllegalArgumentException("starbeam config: '" + key + "' must be in [" + min + ", " + max
                    + "], got " + v);
        }
    }

    private static String trimmed(String s) {
        if (s == null) {
            return null;
        }
        String t = s.trim();
        return t.isEmpty() ? null : t;
    }

    public String world() {
        return world;
    }

    public String regionId() {
        return regionId;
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

    public int sizeX() {
        return sizeX;
    }

    public int sizeY() {
        return sizeY;
    }

    public int sizeZ() {
        return sizeZ;
    }

    public long cellCount() {
        return (long) sizeX * (long) sizeY * (long) sizeZ;
    }

    public int queueCapacity() {
        return queueCapacity;
    }

    public long flushTimeoutMillis() {
        return flushTimeoutMillis;
    }

    public int tickInterval() {
        return tickInterval;
    }

    public String policyVersion() {
        return policyVersion;
    }

    public boolean autoResyncOnOverload() {
        return autoResyncOnOverload;
    }

    public Path configFile() {
        return configFile;
    }

    public String describeRegion() {
        return "region=" + regionId + " world=" + world + " origin=(" + originX + "," + originY + "," + originZ
                + ") size=" + sizeX + "x" + sizeY + "x" + sizeZ + " (" + cellCount() + " cells)";
    }
}
