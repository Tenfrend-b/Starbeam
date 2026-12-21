package dev.starbeam.fabric;

import dev.starbeam.platform.PlatformRegion;
import dev.starbeam.platform.PlatformService;
import dev.starbeam.platform.PlatformServiceConfig;
import dev.starbeam.platform.PlatformWorldFactory;
import dev.starbeam.platform.RegionSpec;
import dev.starbeam.platform.api.PlatformWorld;
import dev.starbeam.platform.api.StarbeamPlatformAPI;
import dev.starbeam.platform.bridge.BridgeServer;
import net.minecraft.core.BlockPos;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.block.state.BlockState;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.io.IOException;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Collection;
import java.util.IdentityHashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;

/**
 * Static facade and lifecycle owner of the Starbeam Fabric adapter.
 *
 * <p>The adapter hosts the shared {@link PlatformService} (multi-region, archives, audits,
 * commands, perf, i18n, takeover oracles) over Fabric worlds. Every configured region gets a
 * {@link FabricPlatformWorld} (air-only passability, read/write block access, optional shadow
 * snapshot for the fallback chunk watcher) and a {@code RegionSpec} in <b>host world</b>
 * coordinates. {@link PlatformWorldFactory} lazily creates worlds for regions loaded/created at
 * runtime ({@code /starbeam region load|create}).
 *
 * <p>Queries and notifications on {@link #api()} use <b>host-world coordinates</b> (the shared
 * service routes them to the owning region); {@link #regionApi(String)} returns the region-local
 * {@code StarbeamPlatformAPI} of one region, and {@link #regionHost(String)} its {@code PlatformHost}.
 *
 * <p>Other mods: {@code StarbeamFabric.api().query(worldX, worldY, worldZ)},
 * {@code StarbeamFabric.notifyWorldBlockChanged(x,y,z)}, or register takeover oracles with
 * {@code StarbeamFabric.service().registerBlockStateOracle(oracle, priority)} — those apply to
 * every region and trigger a rescan on the next tick.
 *
 * <p>Block writes: a Mixin on {@code LevelChunk.setBlockState} reports every server-side block
 * write (player actions, pistons, explosions, fluids, commands, worldgen, other mods) to
 * {@code service.notifyBlockChanged(worldName, x, y, z)}; player break/use callbacks add extra
 * dirty neighbourhoods immediately, and the optional {@link FabricChunkWatcher} re-checks a few
 * chunks per tick as an event-independent fallback.
 */
public final class StarbeamFabric {
    private static final Logger LOG = LoggerFactory.getLogger("starbeam-fabric");

    private static volatile Session session;
    private static volatile String lastFailure;
    private static volatile String lastStartReport = "not started";

    private StarbeamFabric() {
    }

    // ------------------------------------------------------------------ public API

    /**
     * World-coordinate {@link StarbeamPlatformAPI} of the primary (first configured) world. The
     * shared service routes each coordinate to its owning region. Queries are thread-safe.
     *
     * @throws IllegalStateException when the adapter is disabled, failed to start, or stopped.
     */
    public static StarbeamPlatformAPI api() {
        Session s = require();
        return s.service.api(s.primaryWorld);
    }

    /** World-coordinate API for an explicit world name (as configured, e.g. {@code minecraft:overworld}). */
    public static StarbeamPlatformAPI api(String worldName) {
        return require().service.api(worldName);
    }

    /**
     * Region-local API of one region ({@code RegionSpec.id()}), or {@code null} when no such region
     * is registered. Coordinates are local ({@code 0..size-1}), exactly as the engine sees them.
     */
    public static StarbeamPlatformAPI regionApi(String regionId) {
        PlatformRegion r = require().service.region(regionId);
        return r == null ? null : r.api();
    }

    /** Region-local {@code PlatformHost} of one region (diagnostics/tests), or {@code null}. */
    public static dev.starbeam.platform.PlatformHost regionHost(String regionId) {
        PlatformRegion r = require().service.region(regionId);
        return r == null ? null : r.host();
    }

    /** The live shared service (regions, archives, audits, commands, oracles, perf). */
    public static PlatformService service() {
        return require().service;
    }

    /** Like {@link #service()} but {@code null} instead of throwing when not running. */
    public static PlatformService serviceOrNull() {
        Session s = session;
        return s == null ? null : s.service;
    }

    public static boolean isRunning() {
        return session != null;
    }

    /** Human-readable lifecycle state (includes the shared region summary line). */
    public static String state() {
        Session s = session;
        if (s != null) {
            return "RUNNING " + s.brief();
        }
        return lastFailure != null ? "FAILED: " + lastFailure : "NOT_RUNNING";
    }

    /** One-line diagnostics: session counters + region summary + oracle + perf. */
    public static String stats() {
        Session s = session;
        if (s == null) {
            return state();
        }
        return s.stats();
    }

    /** Result of the most recent {@code start()} (timings, regions, chunk loading) or failure text. */
    public static String lastStartReport() {
        return lastStartReport;
    }

    public static String lastFailure() {
        return lastFailure;
    }

    /** Ids of the regions registered at start, in configuration order. */
    public static List<String> regionIds() {
        Session s = session;
        return s == null ? List.of() : List.copyOf(s.specs.keySet());
    }

    /** World names that have a configured region. */
    public static List<String> worlds() {
        Session s = session;
        return s == null ? List.of() : List.copyOf(s.levelByWorld.keySet());
    }

    /** Primary world name ({@code RegionSpec.world()} of the first region), or {@code null}. */
    public static String primaryWorld() {
        Session s = session;
        return s == null ? null : s.primaryWorld;
    }

    /** Origin of the primary region in host-world coordinates ({@code {x,y,z}}), or {@code null}. */
    public static int[] origin() {
        Session s = session;
        if (s == null) {
            return null;
        }
        RegionSpec spec = s.specs.get(s.primaryRegionId);
        return spec == null ? null : new int[]{spec.originX(), spec.originY(), spec.originZ()};
    }

    /** Extents of the primary region ({@code {sizeX,sizeY,sizeZ}}), or {@code null}. */
    public static int[] size() {
        Session s = session;
        if (s == null) {
            return null;
        }
        RegionSpec spec = s.specs.get(s.primaryRegionId);
        return spec == null ? null : new int[]{spec.sizeX(), spec.sizeY(), spec.sizeZ()};
    }

    /** Notify a changed block (host-world coordinates in the given world). Thread-safe. */
    public static void notifyBlockChanged(String worldName, int worldX, int worldY, int worldZ) {
        require().service.notifyBlockChanged(worldName, worldX, worldY, worldZ);
    }

    /** Notify several changed blocks ({@code {x,y,z}} host-world coordinates) in one world. */
    public static void notifyBlocksChanged(String worldName, Collection<int[]> worldPositions) {
        require().service.notifyBlocksChanged(worldName, worldPositions);
    }

    /** Notify a changed block in the primary world (host-world coordinates). No-op when not running. */
    public static void notifyWorldBlockChanged(int worldX, int worldY, int worldZ) {
        Session s = session;
        if (s != null) {
            s.service.notifyBlockChanged(s.primaryWorld, worldX, worldY, worldZ);
        }
    }

    /** Notify a changed block in the given level (host-world coordinates). No-op outside hosted worlds. */
    public static void notifyWorldBlockChanged(Level level, int worldX, int worldY, int worldZ) {
        Session s = session;
        if (s == null) {
            return;
        }
        String world = s.worldOf(level);
        if (world != null) {
            s.service.notifyBlockChanged(world, worldX, worldY, worldZ);
        }
    }

    /** Ask every loaded region to rebuild its baseline on the next tick (missed changes). */
    public static void requestResync() {
        Session s = require();
        for (String id : s.specs.keySet()) {
            PlatformRegion r = s.service.region(id);
            if (r != null && r.host() != null) {
                r.host().requestResync();
            }
        }
    }

    // ------------------------------------------------------------------ internal hooks

    /** Mixin path: block state written in {@code level}; route host-world coords to the service. */
    static void onWorldBlockChanged(Level level, int worldX, int worldY, int worldZ) {
        Session s = session;
        if (s == null) {
            return;
        }
        String world = s.worldOf(level);
        if (world != null) {
            s.service.notifyBlockChanged(world, worldX, worldY, worldZ);
        }
    }

    /** Player-break event: notify the broken cell and a small neighbourhood (host-world coords). */
    static void onPlayerBreak(Level level, BlockPos pos, int radius) {
        Session s = session;
        if (s != null) {
            s.notifyArea(level, pos.getX(), pos.getY(), pos.getZ(), radius);
        }
    }

    /** Block-use event (fires before placement): notify clicked + adjacent cells + a neighbourhood. */
    static void onUseBlock(Level level, BlockPos clicked, BlockPos adjacent, int radius) {
        Session s = session;
        if (s != null) {
            s.notifyArea(level, clicked.getX(), clicked.getY(), clicked.getZ(), radius);
            s.notifyArea(level, adjacent.getX(), adjacent.getY(), adjacent.getZ(), radius);
        }
    }

    /** Server level hosting {@code worldName} (as configured), or null. */
    static ServerLevel levelFor(String worldName) {
        Session s = session;
        return s == null ? null : s.levelByWorld.get(worldName);
    }

    /** Newest start diagnostics line for commands/logs. */
    static String diagnostics() {
        return lastStartReport;
    }

    private static Session require() {
        Session s = session;
        if (s == null) {
            String why = lastFailure != null ? " (last failure: " + lastFailure + ")" : "";
            throw new IllegalStateException("Starbeam Fabric adapter is not running" + why);
        }
        return s;
    }

    // ------------------------------------------------------------------ lifecycle (server thread)

    /** Package-private hook for {@link StarbeamFabricMod}'s tick handler. */
    static Session currentSession() {
        return session;
    }

    static synchronized void start(MinecraftServer server) {
        if (session != null) {
            LOG.info("[starbeam] start ignored: already running");
            return;
        }
        lastFailure = null;
        FabricAdapterConfig cfg;
        try {
            cfg = FabricAdapterConfig.load();
        } catch (Throwable t) {
            fail("config load failed: " + t, t);
            return;
        }
        LOG.info("[starbeam] Fabric adapter starting: {}", cfg.describe());
        if (!cfg.enabled) {
            lastStartReport = "disabled by configuration";
            LOG.info("[starbeam] disabled by configuration; no region is hosted");
            return;
        }
        if (cfg.regions.isEmpty()) {
            lastStartReport = "no enabled regions in configuration";
            LOG.warn("[starbeam] no enabled regions configured; adapter idle");
            return;
        }
        long t0 = System.nanoTime();
        PlatformService service = null;
        BridgeServer bridge = null;
        try {
            Map<String, ServerLevel> levelByWorld = new LinkedHashMap<>();
            for (ServerLevel level : server.getAllLevels()) {
                levelByWorld.put(FabricCompat.dimensionId(level), level);
            }
            Session s = new Session(server, cfg, levelByWorld);
            PlatformServiceConfig sc = PlatformServiceConfig.builder()
                    .language(cfg.language)
                    .dataDirectory(Path.of(cfg.dataDirectory))
                    .defaultWorld(cfg.world)
                    .queueCapacity(cfg.queueCapacity)
                    .coalesceWindowMs(cfg.coalesceWindowMs)
                    .archiveEnabled(cfg.archiveEnabled)
                    .sbmDeflate(cfg.sbmDeflate)
                    .autoAudit(cfg.autoAudit)
                    .logBatches(cfg.logBatches)
                    // Preload: PlatformService.init() loads every registered region (runs the
                    // baseline scan for each region's host on this server thread). Without it
                    // init() only registers bindings and regions stay UNLOADED until an explicit
                    // /starbeam region load.
                    .preload(true)
                    .logger(msg -> LOG.info("[starbeam] {}", msg))
                    .build();
            service = new PlatformService(sc);
            s.service = service;
            service.setWorldFactory(s.factory());
            for (FabricAdapterConfig.RegionConfig rc : cfg.regions) {
                RegionSpec spec = s.toSpec(rc);
                s.specs.put(spec.id(), spec);
                ServerLevel level = levelByWorld.get(rc.world);
                if (level == null) {
                    LOG.warn("[starbeam] region {}: world {} is not loaded on this server; binding registered without a world",
                            spec.id(), rc.world);
                    service.addRegion(spec);
                } else {
                    FabricPlatformWorld world = s.createWorld(spec, level);
                    service.addRegion(spec, world);
                }
            }
            long ti = System.nanoTime();
            service.init();
            long initMs = (System.nanoTime() - ti) / 1_000_000L;

            FabricVisualizationSink sink = new FabricVisualizationSink(s);
            service.setVisualizationSink(sink);
            s.vizSink = sink;

            if (cfg.bridgePort >= 0 && s.primaryWorld != null) {
                try {
                    bridge = new BridgeServer(service.api(s.primaryWorld), cfg.bridgePort);
                    bridge.start();
                    s.bridge = bridge;
                    LOG.info("[starbeam] loopback bridge listening on 127.0.0.1:{}", bridge.port());
                } catch (IOException | RuntimeException e) {
                    LOG.warn("[starbeam] loopback bridge could not start on port {}: {}", cfg.bridgePort, e.toString());
                    if (bridge != null) {
                        try {
                            bridge.close();
                        } catch (RuntimeException ignored) {
                            // best effort
                        }
                    }
                    bridge = null;
                }
            }

            long totalMs = (System.nanoTime() - t0) / 1_000_000L;
            lastStartReport = "regions=" + s.specs.size() + " loaded=" + service.loadedCount()
                    + " initMs=" + initMs + " totalMs=" + totalMs
                    + " primaryWorld=" + s.primaryWorld
                    + " watcherChunksPerRegion=" + cfg.chunkScanPerTick
                    + " bridgePort=" + (bridge == null ? -1 : bridge.port())
                    + " | " + s.brief();
            session = s;
            LOG.info("[starbeam] Fabric adapter started: {}", lastStartReport);
            LOG.info("[starbeam] regions: {}", s.regionLines());
        } catch (Throwable t) {
            if (bridge != null) {
                try {
                    bridge.close();
                } catch (Throwable ignored) {
                    // best effort
                }
            }
            if (service != null) {
                try {
                    service.close();
                } catch (Throwable ignored) {
                    // best effort
                }
            }
            fail("start failed: " + t, t);
        }
    }

    static synchronized void stop() {
        Session s = session;
        session = null;
        if (s == null) {
            return;
        }
        LOG.info("[starbeam] stopping: {}", s.brief());
        try {
            s.close();
        } catch (Throwable t) {
            LOG.warn("[starbeam] error while closing service: {}", t.toString());
        }
        LOG.info("[starbeam] stopped: {}", s.stats());
    }

    private static void fail(String message, Throwable t) {
        lastFailure = message;
        lastStartReport = "FAILED: " + message;
        LOG.error("[starbeam] {}", message, t);
    }

    // ------------------------------------------------------------------ session

    /** One running adapter: shared service + region<->world/level routing + watchers + counters. */
    static final class Session {
        final MinecraftServer server;
        final FabricAdapterConfig cfg;
        final Map<String, ServerLevel> levelByWorld = new LinkedHashMap<>();
        final Map<Level, String> worldByLevel = new IdentityHashMap<>();
        final Map<String, RegionSpec> specs = new LinkedHashMap<>();
        final Map<String, FabricChunkWatcher> watchers = new LinkedHashMap<>();
        final Map<String, FabricPlatformWorld> worlds = new LinkedHashMap<>();
        PlatformService service;
        String primaryRegionId;
        String primaryWorld;
        BridgeServer bridge;
        FabricVisualizationSink vizSink;

        private long ticks;
        private long tickErrors;
        private long lastTickNanos;
        private long maxTickNanos;
        private long watcherNanos;
        private String lastTickError;

        Session(MinecraftServer server, FabricAdapterConfig cfg, Map<String, ServerLevel> levelByWorld) {
            this.server = server;
            this.cfg = cfg;
            this.levelByWorld.putAll(levelByWorld);
            this.worldByLevel.clear();
            for (Map.Entry<String, ServerLevel> e : levelByWorld.entrySet()) {
                this.worldByLevel.put(e.getValue(), e.getKey());
            }
            if (!cfg.regions.isEmpty()) {
                this.primaryRegionId = RegionSpec.sanitizeId(cfg.regions.get(0).id);
                this.primaryWorld = cfg.regions.get(0).world;
            }
        }

        /** Refreshes world-name -> ServerLevel from the live server (runtime dimension loads). */
        synchronized void refreshLevels() {
            for (ServerLevel level : server.getAllLevels()) {
                String id = FabricCompat.dimensionId(level);
                levelByWorld.put(id, level);
                worldByLevel.put(level, id);
            }
        }

        RegionSpec toSpec(FabricAdapterConfig.RegionConfig rc) {
            RegionSpec.Builder b = RegionSpec.builder(rc.id)
                    .world(rc.world)
                    .origin(rc.originX, rc.originY, rc.originZ)
                    .size(rc.sizeX, rc.sizeY, rc.sizeZ);
            if (rc.owner != null) {
                b.owner(rc.owner);
            }
            if (rc.island != null) {
                b.island(rc.island);
            }
            if (rc.hasTestCenter) {
                b.testCenter(rc.testCenterX, rc.testCenterY, rc.testCenterZ);
            }
            return b.build();
        }

        /** Called on the server thread (factory SPI) for start-registered and runtime regions. */
        FabricPlatformWorld createWorld(RegionSpec spec, ServerLevel level) {
            FabricPlatformWorld world = new FabricPlatformWorld(level, spec.world(), spec.id(),
                    spec.originX(), spec.originY(), spec.originZ(), spec.sizeX(), spec.sizeY(), spec.sizeZ(),
                    cfg.policy);
            if (cfg.chunkScanPerTick > 0) {
                long cells = (long) spec.sizeX() * spec.sizeY() * spec.sizeZ();
                if (cells <= 8_000_000L) {
                    world.attachShadow(new BlockState[(int) cells]);
                    watchers.put(spec.id(), new FabricChunkWatcher(world, spec.world(), cfg.chunkScanPerTick));
                } else {
                    LOG.warn("[starbeam] region {}: {} cells is too large for the fallback shadow; watcher disabled (Mixin coverage remains)",
                            spec.id(), cells);
                }
            }
            if (cfg.loadChunksAtStart) {
                long tc = System.nanoTime();
                int n = world.loadRegionChunks();
                LOG.info("[starbeam] region {}: loadChunksAtStart touched {} chunk(s) in {} ms",
                        spec.id(), n, (System.nanoTime() - tc) / 1_000_000L);
            }
            worlds.put(spec.id(), world);
            return world;
        }

        PlatformWorldFactory factory() {
            return new PlatformWorldFactory() {
                @Override
                public PlatformWorld create(RegionSpec spec) {
                    refreshLevels();
                    ServerLevel level = levelByWorld.get(spec.world());
                    if (level == null) {
                        return null;
                    }
                    return createWorld(spec, level);
                }

                @Override
                public void release(PlatformWorld world) {
                    if (world instanceof FabricPlatformWorld fw) {
                        watchers.remove(fw.regionId());
                        worlds.remove(fw.regionId());
                    }
                }
            };
        }

        synchronized String worldOf(Level level) {
            if (level == null) {
                return null;
            }
            String w = worldByLevel.get(level);
            if (w == null) {
                // A dynamically loaded dimension may not be in the map yet.
                for (ServerLevel l : server.getAllLevels()) {
                    if (l == level) {
                        w = FabricCompat.dimensionId(l);
                        levelByWorld.put(w, l);
                        worldByLevel.put(l, w);
                        break;
                    }
                }
            }
            return w;
        }

        /** Enqueue the neighbourhood of a host-world position for diffing on the next tick. */
        void notifyArea(Level level, int worldX, int worldY, int worldZ, int radius) {
            String world = worldOf(level);
            if (world == null || service == null) {
                return;
            }
            int r = Math.max(0, radius);
            List<int[]> list = new ArrayList<>((2 * r + 1) * (2 * r + 1) * (2 * r + 1));
            for (int dy = -r; dy <= r; dy++) {
                for (int dz = -r; dz <= r; dz++) {
                    for (int dx = -r; dx <= r; dx++) {
                        list.add(new int[]{worldX + dx, worldY + dy, worldZ + dz});
                    }
                }
            }
            service.notifyBlocksChanged(world, list);
        }

        /** Server-thread tick driver: fallback watchers, then the shared service tick. */
        void tick() {
            long t0 = System.nanoTime();
            ticks++;
            try {
                if (!watchers.isEmpty()) {
                    long tw = System.nanoTime();
                    for (FabricChunkWatcher w : new ArrayList<>(watchers.values())) {
                        w.scan(service);
                    }
                    watcherNanos += System.nanoTime() - tw;
                }
                service.tick();
                if (vizSink != null) {
                    vizSink.tick();
                }
            } catch (Throwable t) {
                tickErrors++;
                lastTickError = t.toString();
                if (tickErrors <= 5 || tickErrors % 200 == 0) {
                    LOG.warn("[starbeam] tick error #{} (host state preserved; will retry next tick): {}", tickErrors, t.toString(), t);
                }
            } finally {
                long dt = System.nanoTime() - t0;
                lastTickNanos = dt;
                if (dt > maxTickNanos) {
                    maxTickNanos = dt;
                }
            }
        }

        void close() {
            if (vizSink != null) {
                try {
                    vizSink.stop(null);
                } catch (Throwable ignored) {
                    // best effort
                }
            }
            if (bridge != null) {
                try {
                    bridge.close();
                } catch (Throwable t) {
                    LOG.warn("[starbeam] bridge close: {}", t.toString());
                }
            }
            if (service != null) {
                service.close();
            }
        }

        String brief() {
            return "regions=" + specs.size() + " primary=" + primaryRegionId + "@" + primaryWorld;
        }

        String regionLines() {
            try {
                List<String> lines = service.regionLines();
                return lines == null ? "" : String.join(" | ", lines);
            } catch (Throwable t) {
                return "(regionLines unavailable: " + t + ")";
            }
        }

        String stats() {
            StringBuilder sb = new StringBuilder(320);
            sb.append("state=").append(service != null ? "RUNNING" : "STOPPED")
                    .append(" ticks=").append(ticks).append(" tickErrors=").append(tickErrors)
                    .append(" lastTickMs=").append(String.format(Locale.ROOT, "%.3f", lastTickNanos / 1_000_000.0))
                    .append(" maxTickMs=").append(String.format(Locale.ROOT, "%.3f", maxTickNanos / 1_000_000.0))
                    .append(" watcherMs=").append(String.format(Locale.ROOT, "%.3f", watcherNanos / 1_000_000.0))
                    .append(' ').append(brief());
            try {
                String summary = service.regionSummaryLine();
                if (summary != null && !summary.isBlank()) {
                    sb.append(" | ").append(summary);
                }
            } catch (Throwable t) {
                sb.append(" | regionSummaryLine failed: ").append(t);
            }
            try {
                String oracle = service.oracleStatsLine();
                if (oracle != null && !oracle.isBlank()) {
                    sb.append(" | oracle: ").append(oracle);
                }
            } catch (Throwable ignored) {
                // optional diagnostics
            }
            try {
                if (service.perf() != null) {
                    String perf = service.perf().summaryLine();
                    if (perf != null && !perf.isBlank()) {
                        sb.append(" | perf: ").append(perf);
                    }
                }
            } catch (Throwable ignored) {
                // optional diagnostics
            }
            if (bridge != null) {
                sb.append(" | bridgePort=").append(bridge.port());
            }
            if (tickErrors > 0) {
                sb.append(" | lastTickError=").append(lastTickError);
            }
            return sb.toString();
        }
    }
}
