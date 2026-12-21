package dev.starbeam.neoforge;

import dev.starbeam.platform.RegionSpec;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.io.IOException;
import java.io.InputStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.util.ArrayList;
import java.util.List;
import java.util.Properties;

/**
 * NeoForge adapter configuration (dev-neutral naming: "regions"/"defaultRegion" are shared with the
 * other adapters). Multi-region aware; the legacy single-region properties remain supported.
 *
 * <p>File: {@code config/starbeam-neoforge.properties} (override with {@code -Dstarbeam.config=}),
 * then JVM system properties {@code -Dstarbeam.*} override individual keys.</p>
 *
 * <pre>
 * # one or more overworld regions, semicolon separated: id:originX,originY,originZ,sizeX,sizeY,sizeZ
 * regions=spawn:0,64,0,128,128,128;dome:512,64,512,64,64,64
 * defaultRegion=spawn
 * language=en               # en | zh-CN | zh-TW (shared PlatformMessages; env STARBEAM_LANG overrides)
 * dataDirectory=config/starbeam
 * pollIntervalTicks=0       # tick polling fallback: every N ticks diff block-type snapshot -> notify; 0=off (default; O(volume) scan)
 * events=true               # false = ignore Forge block/tick events for notifications (poll-only test mode)
 * autosave=true             # save regions on server stop
 * preload=true              # load all configured regions at server start
 * queueCapacity=1024
 * coalesceWindowMs=250
 * </pre>
 *
 * Legacy single-region keys still work when {@code regions=} is absent: {@code originX}, {@code originY},
 * {@code originZ}, {@code sizeX}/{@code sizeY}/{@code sizeZ}/{@code size}, {@code regionId}, or the
 * system properties {@code -Dstarbeam.origin.x}, {@code -Dstarbeam.size}, ...
 */
public final class NeoForgeConfig {
    private static final Logger LOG = LoggerFactory.getLogger("starbeam");
    public static final String DEFAULT_WORLD = "minecraft:overworld";

    public final List<RegionSpec> regions;
    public final String defaultRegionId;
    public final String language;
    public final String dataDirectory;
    public final int pollIntervalTicks;
    public final boolean events;
    public final boolean autosave;
    public final boolean preload;
    public final int queueCapacity;
    public final int coalesceWindowMs;
    public final boolean selfTest;

    private NeoForgeConfig(List<RegionSpec> regions, String defaultRegionId, String language, String dataDirectory,
                           int pollIntervalTicks, boolean events, boolean autosave, boolean preload,
                           int queueCapacity, int coalesceWindowMs, boolean selfTest) {
        this.regions = regions;
        this.defaultRegionId = defaultRegionId;
        this.language = language;
        this.dataDirectory = dataDirectory;
        this.pollIntervalTicks = pollIntervalTicks;
        this.events = events;
        this.autosave = autosave;
        this.preload = preload;
        this.queueCapacity = queueCapacity;
        this.coalesceWindowMs = coalesceWindowMs;
        this.selfTest = selfTest;
    }

    public static NeoForgeConfig load() {
        Properties p = new Properties();
        String cfgPath = System.getProperty("starbeam.config", "config/starbeam-neoforge.properties");
        Path path = Paths.get(cfgPath);
        if (Files.isRegularFile(path)) {
            try (InputStream in = Files.newInputStream(path)) {
                p.load(in);
            } catch (IOException e) {
                LOG.warn("[starbeam] could not read config {}: {}", path.toAbsolutePath(), e.toString());
            }
        }
        String[] keys = {"regions", "defaultRegion", "language", "lang", "dataDirectory", "pollIntervalTicks",
                "events", "autosave", "preload", "queueCapacity", "coalesceWindowMs", "originX", "originY", "originZ",
                "sizeX", "sizeY", "sizeZ", "size", "regionId", "selfTest"};
        for (String key : keys) {
            String v = System.getProperty("starbeam." + key);
            if (v != null) {
                p.setProperty(key, v);
            }
        }
        List<RegionSpec> regions = new ArrayList<>();
        String rawRegions = p.getProperty("regions", "").trim();
        if (!rawRegions.isEmpty()) {
            for (String part : rawRegions.split(";")) {
                String s = part.trim();
                if (s.isEmpty()) {
                    continue;
                }
                try {
                    regions.add(parseRegion(s));
                } catch (RuntimeException e) {
                    LOG.warn("[starbeam] ignoring invalid region spec '{}': {}", s, e.toString());
                }
            }
        }
        if (regions.isEmpty()) {
            int ox = intProp(p, "originX", 0);
            int oy = intProp(p, "originY", 64);
            int oz = intProp(p, "originZ", 0);
            int size = intProp(p, "size", 128);
            int sx = clampSize(intProp(p, "sizeX", size));
            int sy = clampSize(intProp(p, "sizeY", size));
            int sz = clampSize(intProp(p, "sizeZ", size));
            String id = p.getProperty("regionId", "overworld-origin").trim();
            if (id.isEmpty()) {
                id = "overworld-origin";
            }
            regions.add(RegionSpec.builder().id(id).world(DEFAULT_WORLD).origin(ox, oy, oz).size(sx, sy, sz)
                    .owner("").island("-").build());
        }
        String def = p.getProperty("defaultRegion", "").trim();
        if (def.isEmpty() || find(regions, def) == null) {
            def = regions.get(0).id();
        }
        String language = p.getProperty("language", p.getProperty("lang", "en")).trim();
        if (language.isEmpty()) {
            language = "en";
        }
        String dataDir = p.getProperty("dataDirectory", "config/starbeam").trim();
        if (dataDir.isEmpty()) {
            dataDir = "config/starbeam";
        }
        // Polling fallback is opt-in: a full-region world scan is O(volume) on the server thread
        // (64^3 ~ 0.5 s, 128^3 ~ several seconds), so it is disabled by default and enabled with
        // pollIntervalTicks=N (e.g. 20-100 for small regions; use events=false for a poll-only run).
        int poll = Math.max(0, intProp(p, "pollIntervalTicks", 0));
        boolean events = !"false".equalsIgnoreCase(p.getProperty("events", "true").trim());
        boolean autosave = !"false".equalsIgnoreCase(p.getProperty("autosave", "true").trim());
        boolean preload = !"false".equalsIgnoreCase(p.getProperty("preload", "true").trim());
        int queue = Math.max(1, intProp(p, "queueCapacity", 1024));
        int coalesce = Math.max(0, intProp(p, "coalesceWindowMs", 250));
        boolean selfTest = Boolean.parseBoolean(p.getProperty("selfTest",
                System.getProperty("starbeam.selfTest", "false")));
        return new NeoForgeConfig(regions, def, language, dataDir, poll, events, autosave, preload, queue, coalesce, selfTest);
    }

    private static RegionSpec parseRegion(String s) {
        int colon = s.indexOf(':');
        if (colon <= 0) {
            throw new IllegalArgumentException("expected id:ox,oy,oz,sx,sy,sz");
        }
        String id = s.substring(0, colon).trim();
        String[] nums = s.substring(colon + 1).split(",");
        if (nums.length != 6) {
            throw new IllegalArgumentException("expected 6 numbers after ':'");
        }
        int[] n = new int[6];
        for (int i = 0; i < 6; i++) {
            n[i] = Integer.parseInt(nums[i].trim());
        }
        return RegionSpec.builder().id(id).world(DEFAULT_WORLD).origin(n[0], n[1], n[2])
                .size(clampSize(n[3]), clampSize(n[4]), clampSize(n[5])).owner("").island("-").build();
    }

    private static RegionSpec find(List<RegionSpec> regions, String id) {
        for (RegionSpec r : regions) {
            if (r.id().equals(id)) {
                return r;
            }
        }
        return null;
    }

    private static int clampSize(int v) {
        if (v < 1 || v > 1024) {
            LOG.warn("[starbeam] size {} outside 1..1024, using 128", v);
            return 128;
        }
        return v;
    }

    private static int intProp(Properties p, String key, int def) {
        String v = p.getProperty(key);
        if (v == null) {
            return def;
        }
        try {
            return Integer.parseInt(v.trim());
        } catch (NumberFormatException e) {
            return def;
        }
    }
}
