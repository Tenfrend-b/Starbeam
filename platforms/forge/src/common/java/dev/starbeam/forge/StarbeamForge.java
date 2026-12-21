package dev.starbeam.forge;

import dev.starbeam.platform.PlatformRegion;
import dev.starbeam.platform.PlatformService;
import dev.starbeam.platform.PlatformServiceConfig;
import dev.starbeam.platform.RegionSpec;
import dev.starbeam.platform.api.BlockStateOracle;
import dev.starbeam.platform.api.PlatformGroupInfo;
import dev.starbeam.platform.api.PlatformQueryResult;
import dev.starbeam.platform.api.PlatformWorld;
import dev.starbeam.platform.api.StarbeamPlatformAPI;
import dev.starbeam.platform.perf.PlatformPerfTracker;
import net.minecraft.core.BlockPos;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.level.LevelAccessor;
import net.minecraft.world.level.block.state.BlockState;
import org.apache.logging.log4j.LogManager;
import org.apache.logging.log4j.Logger;

import java.nio.file.Paths;
import java.util.ArrayList;
import java.util.Collection;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

/**
 * Public facade and Forge binding of the Starbeam 1.1 shared runtime ({@code PlatformService}).
 *
 * <p>The shared service owns everything loader-neutral: multi-region routing, the coalescing event
 * bridge, per-region {@code PlatformHost}s, group archive v2 + SBM v2, the full {@code /starbeam}
 * command backend, takeover oracles, audit / glass-house / visualization data, i18n and the
 * placement performance tracker. This adapter only supplies the Forge world view, server events,
 * the Brigadier command bridge and the particle visualization sink.</p>
 *
 * <h2>Coordinates</h2>
 * <ul>
 *   <li>The shared service, {@link #api()}, {@link #query(int,int,int)} and
 *       {@link #notifyBlockChanged(int,int,int)} all use <b>host-world coordinates</b>; the service
 *       routes to the region whose box contains the position (one region per box, any world).</li>
 *   <li>{@link #api()}, {@link #apiOrNull()}, {@link #query(int,int,int)} target the configured
 *       {@code defaultWorld} (default {@code minecraft:overworld}). Use {@link #api(String)} /
 *       {@link #query(String,int,int,int)} for other worlds.</li>
 *   <li>For direct control of one region: {@code service().region(id).api()} is that region's
 *       local-coordinate {@code StarbeamPlatformAPI} ({@code world = origin + local}).</li>
 * </ul>
 *
 * <h2>Use from another Forge mod</h2>
 * <pre>{@code
 * if (StarbeamForge.isAvailable()) {
 *     StarbeamPlatformAPI sb = StarbeamForge.api();           // world coords, default world, multi-region
 *     PlatformQueryResult r = sb.query(worldX, worldY, worldZ);
 *     if (r.isSealed()) { ... }                                // fresh SEALED only
 *     else if (r.isPending() || r.isUnavailable()) { ... defer / deny ... }
 * }
 * StarbeamForge.notifyWorldBlockChanged(worldX, worldY, worldZ); // after your own block edit
 * StarbeamForge.registerBlockStateOracle((x, y, z, passableByDefault) ->
 *         myModWantsBarrier(x, y, z) ? BlockClassification.BARRIER : null);
 * }</pre>
 */
public final class StarbeamForge {

    public static final String MODID = "starbeam";
    public static final String VERSION = "1.1.0";
    private static final Logger LOGGER = LogManager.getLogger(MODID);
    private static final int POLL_MASS_CHANGE_LIMIT = 4096;

    private static final Object LOCK = new Object();
    private static volatile State state;

    private StarbeamForge() {
    }

    /** Everything owned by one running service; replaced/cleared atomically on start/stop. */
    private static final class State {
        final MinecraftServer server;
        final ForgeConfig cfg;
        final PlatformService service;
        final ForgeVisualizationSink viz;
        /** Per-region passability snapshot for the poll fallback (keyed by region id). */
        final Map<String, byte[]> snapshots = new HashMap<>();
        long ticks;
        long lastPollTick;
        long lastPollNanos;
        int lastPollChanges;
        String lastProbeLine;

        State(MinecraftServer server, ForgeConfig cfg, PlatformService service, ForgeVisualizationSink viz) {
            this.server = server;
            this.cfg = cfg;
            this.service = service;
            this.viz = viz;
        }
    }

    // ------------------------------------------------------------------ lifecycle

    /**
     * Builds the shared {@link PlatformService}, registers the configured regions, runs the initial
     * scans on the calling (server) thread and publishes the API. Idempotent while running.
     * Fail-closed: on any failure the service is closed, the adapter stays unavailable and the
     * failure is logged, never rethrown into Forge's event loop.
     */
    public static void start(MinecraftServer server) {
        synchronized (LOCK) {
            if (state != null) {
                return;
            }
            ForgeConfig cfg;
            try {
                cfg = ForgeConfig.load();
            } catch (RuntimeException e) {
                LOGGER.error("Starbeam Forge adapter: could not load configuration; adapter disabled", e);
                return;
            }
            LOGGER.info("Starbeam Forge adapter {} configuring: {}", VERSION, cfg);
            if (!cfg.enabled) {
                LOGGER.info("Starbeam Forge adapter disabled (enabled=false); no host created");
                return;
            }
            PlatformService service = null;
            try {
                PlatformServiceConfig pcfg = PlatformServiceConfig.builder()
                        .language(cfg.language)
                        .dataDirectory(Paths.get(cfg.dataDir))
                        .defaultWorld(cfg.defaultWorld)
                        .queueCapacity(cfg.queueCapacity)
                        .coalesceWindowMs(cfg.coalesceWindowMs)
                        .archiveEnabled(cfg.archiveEnabled)
                        .sbmDeflate(cfg.sbmDeflate)
                        .autoAudit(cfg.autoAudit)
                        .logBatches(cfg.logBatches)
                        .preload(cfg.preload)
                        .preloadOwners(cfg.preloadOwners)
                        .trackPlayer(cfg.trackPlayer.isEmpty() ? null : cfg.trackPlayer)
                        .trackLogEvery(cfg.trackLogEvery)
                        .trackSlowSyncMs(cfg.trackSlowSyncMs)
                        .trackSlowEngineMs(cfg.trackSlowEngineMs)
                        .logger(msg -> LOGGER.info("[service] {}", msg))
                        .build();
                service = new PlatformService(pcfg);
                final MinecraftServer srv = server;
                final ForgeConfig fc = cfg;
                service.setWorldFactory(spec -> createWorld(srv, fc, spec));
                List<RegionSpec> specs = toRegionSpecs(cfg);
                for (RegionSpec spec : specs) {
                    service.addRegion(spec);
                }
                ForgeVisualizationSink viz = new ForgeVisualizationSink(server);
                service.setVisualizationSink(viz);
                long t0 = System.nanoTime();
                service.init();
                long initMs = (System.nanoTime() - t0) / 1_000_000L;
                State s = new State(server, cfg, service, viz);
                state = s;
                StringBuilder regionStatus = new StringBuilder();
                for (PlatformRegion r : service.regions()) {
                    if (regionStatus.length() > 0) regionStatus.append(" | ");
                    regionStatus.append(r.id()).append(": ").append(r.isLoaded() ? r.statusLine() : "NOT_LOADED(" + r.lastError() + ")");
                }
                LOGGER.info("STARBEAM_STARTED regions={} initMs={} defaultWorld={} pollTicks={} status={} regions=[{}]",
                        specs.size(), initMs, cfg.defaultWorld, cfg.pollTicks, service.regionSummaryLine(), regionStatus);
                if (cfg.probeEnabled()) {
                    logProbe(s, true);
                }
            } catch (Throwable t) {
                LOGGER.error("Starbeam Forge adapter: startup failed; adapter stays unavailable (fail-closed)", t);
                if (service != null) {
                    try {
                        service.close();
                    } catch (Throwable ignored) {
                        // best effort
                    }
                }
            }
        }
    }

    private static List<RegionSpec> toRegionSpecs(ForgeConfig cfg) {
        List<RegionSpec> specs = new ArrayList<>();
        for (ForgeConfig.RegionDef d : cfg.regions) {
            RegionSpec.Builder b = RegionSpec.builder(d.id)
                    .world(d.world)
                    .origin(d.originX, d.originY, d.originZ)
                    .size(d.sizeX, d.sizeY, d.sizeZ);
            if (d.owner != null) b.owner(d.owner);
            if (d.island != null) b.island(d.island);
            if (d.hasTestCenter) b.testCenter(d.testX, d.testY, d.testZ);
            specs.add(b.build());
        }
        return specs;
    }

    private static PlatformWorld createWorld(MinecraftServer server, ForgeConfig cfg, RegionSpec spec) {
        ServerLevel level = resolveLevel(server, spec.world(), cfg.defaultWorld);
        if (level == null) {
            LOGGER.warn("Starbeam Forge adapter: world '{}' for region '{}' is not loaded; region stays unloaded",
                    spec.world(), spec.id());
            return null;
        }
        return new ForgePlatformWorld(level, spec.world(), spec.originX(), spec.originY(), spec.originZ(),
                spec.sizeX(), spec.sizeY(), spec.sizeZ(), cfg.fluidsPassable);
    }

    private static ServerLevel resolveLevel(MinecraftServer server, String world, String defaultWorld) {
        String w = ForgeConfig.normalizeWorld(world);
        ServerLevel overworld = Compat.overworld(server);
        if (w.equals(ForgeConfig.normalizeWorld(defaultWorld)) || w.equals("minecraft:overworld")) {
            return overworld;
        }
        if (overworld != null && w.equals(Compat.dimensionId(overworld))) {
            return overworld;
        }
        try {
            for (ServerLevel level : Compat.levels(server)) {
                if (level != null && w.equals(Compat.dimensionId(level))) {
                    return level;
                }
            }
        } catch (Throwable t) {
            LOGGER.warn("Starbeam Forge adapter: could not enumerate levels: {}", t.toString());
        }
        return null;
    }

    /**
     * Called from the server tick event (END phase, LOWEST priority) on the server thread: runs
     * the poll fallback when due, then {@link PlatformService#tick()}.
     */
    public static void tick() {
        State s = state;
        if (s == null) {
            return;
        }
        try {
            s.ticks++;
            if (s.cfg.pollTicks > 0 && (s.ticks - s.lastPollTick) >= s.cfg.pollTicks) {
                s.lastPollTick = s.ticks;
                long p0 = System.nanoTime();
                int changed = pollOnce(s);
                s.lastPollNanos = System.nanoTime() - p0;
                s.lastPollChanges = changed;
                if (changed > 0) {
                    LOGGER.info("Starbeam Forge poll fallback: {} changed block(s) not covered (or not yet covered) by BlockEvents; pollMs={}",
                            changed, s.lastPollNanos / 1_000_000L);
                }
            }
            s.service.tick();
            s.viz.tick();
            if (s.cfg.probeEnabled() && s.cfg.probeLogTicks > 0 && (s.ticks % s.cfg.probeLogTicks) == 0) {
                logProbe(s, false);
            }
        } catch (Throwable t) {
            // Never let adapter failures escape into the server tick loop; the service stays alive
            // and is retried on the next tick.
            LOGGER.error("Starbeam Forge adapter: tick failed; service kept for retry", t);
        }
    }

    /** Closes the service; idempotent. Called from ServerStoppingEvent / ServerStoppedEvent. */
    public static void stop() {
        State s;
        synchronized (LOCK) {
            s = state;
            state = null;
        }
        if (s == null) {
            return;
        }
        try {
            LOGGER.info("STARBEAM_STOPPING ticks={} pollChanges={} probe=[{}] regions=[{}]",
                    s.ticks, s.lastPollChanges, s.lastProbeLine, s.service.regionSummaryLine());
        } catch (Throwable ignored) {
            // logging must never block shutdown
        }
        try {
            s.viz.stop(null);
        } catch (Throwable ignored) {
            // best effort
        }
        try {
            s.service.close();
            LOGGER.info("STARBEAM_STOPPED service closed");
        } catch (Throwable t) {
            LOGGER.error("Starbeam Forge adapter: service close failed", t);
        }
    }

    // ------------------------------------------------------------------ API access

    /** True between a successful {@link #start(MinecraftServer)} and {@link #stop()}. */
    public static boolean isAvailable() {
        return state != null;
    }

    /**
     * World-coordinate multi-region {@link StarbeamPlatformAPI} for the configured default world.
     *
     * @throws IllegalStateException before the server has started (or after it stopped, or when the
     *                               adapter is disabled / startup failed).
     */
    public static StarbeamPlatformAPI api() {
        State s = state;
        if (s == null) {
            throw new IllegalStateException("Starbeam Forge service is not running; check StarbeamForge.isAvailable()"
                    + " and call after ServerStartedEvent");
        }
        StarbeamPlatformAPI api = s.service.api(s.cfg.defaultWorld);
        if (api == null) {
            throw new IllegalStateException("Starbeam Forge service has no API for world " + s.cfg.defaultWorld);
        }
        return api;
    }

    /** World-coordinate multi-region API for an explicit world (e.g. {@code minecraft:the_nether}). */
    public static StarbeamPlatformAPI api(String world) {
        State s = state;
        if (s == null) {
            throw new IllegalStateException("Starbeam Forge service is not running");
        }
        return s.service.api(ForgeConfig.normalizeWorld(world));
    }

    /** Null-returning variant of {@link #api()} for mods that load before/after the server. */
    public static StarbeamPlatformAPI apiOrNull() {
        State s = state;
        return s == null ? null : s.service.api(s.cfg.defaultWorld);
    }

    /** The shared service facade (full commands, archives, audit, perf, regions); null when not running. */
    public static PlatformService service() {
        State s = state;
        if (s == null) {
            throw new IllegalStateException("Starbeam Forge service is not running");
        }
        return s.service;
    }

    public static PlatformService serviceOrNull() {
        State s = state;
        return s == null ? null : s.service;
    }

    /** One-line diagnostics; {@code NOT_STARTED} before start. */
    public static String status() {
        State s = state;
        if (s == null) {
            return "NOT_STARTED";
        }
        try {
            return s.service.regionSummaryLine();
        } catch (Throwable t) {
            return "RUNNING";
        }
    }

    /** Effective configuration description, or {@code null} when not running. */
    public static String configSummary() {
        State s = state;
        return s == null ? null : s.cfg.toString();
    }

    /** The configured default world name (world-coordinate API target). */
    public static String defaultWorldName() {
        State s = state;
        return s == null ? "minecraft:overworld" : s.cfg.defaultWorld;
    }

    // ------------------------------------------------------------------ notifications

    /**
     * Records a block change at <b>host-world</b> coordinates in the default world; the shared
     * event bridge routes it to the containing region and the host diffs the live block on the next
     * server tick. Thread-safe; positions outside every region are ignored.
     *
     * @return true if the position was inside a configured region
     */
    public static boolean notifyBlockChanged(int worldX, int worldY, int worldZ) {
        State s = state;
        return s != null && notifyWorldBlockChanged(s.cfg.defaultWorld, worldX, worldY, worldZ);
    }

    /** Alias of {@link #notifyBlockChanged(int,int,int)} (world coordinates, default world). */
    public static boolean notifyWorldBlockChanged(int worldX, int worldY, int worldZ) {
        State s = state;
        return s != null && notifyWorldBlockChanged(s.cfg.defaultWorld, worldX, worldY, worldZ);
    }

    /**
     * Records a block change at host-world coordinates in an explicit world.
     *
     * @return true if the position lies inside a configured region of that world
     */
    public static boolean notifyWorldBlockChanged(String world, int worldX, int worldY, int worldZ) {
        State s = state;
        if (s == null) {
            return false;
        }
        String w = ForgeConfig.normalizeWorld(world);
        try {
            if (s.service.regionAt(w, worldX, worldY, worldZ) == null) {
                return false;
            }
            s.service.notifyBlockChanged(w, worldX, worldY, worldZ);
            return true;
        } catch (Throwable t) {
            LOGGER.debug("Starbeam Forge notify failed: {}", t.toString());
            return false;
        }
    }

    /**
     * Batch variant: each entry is {@code {worldX, worldY, worldZ}} in the default world. Null /
     * short / out-of-region entries are ignored. Thread-safe.
     *
     * @return number of positions forwarded
     */
    public static int notifyBlocksChanged(Collection<int[]> worldPositions) {
        State s = state;
        return s == null ? 0 : notifyBlocksChanged(s.cfg.defaultWorld, worldPositions);
    }

    /** Batch variant for an explicit world; each entry is {@code {worldX, worldY, worldZ}}. */
    public static int notifyBlocksChanged(String world, Collection<int[]> worldPositions) {
        State s = state;
        if (s == null || worldPositions == null) {
            return 0;
        }
        String w = ForgeConfig.normalizeWorld(world);
        int forwarded = 0;
        for (int[] p : worldPositions) {
            if (p == null || p.length < 3) {
                continue;
            }
            if (notifyWorldBlockChanged(w, p[0], p[1], p[2])) {
                forwarded++;
            }
        }
        return forwarded;
    }

    /** Convenience: asks every loaded region to rescan on the next server tick (thread-safe). */
    public static void requestResync() {
        State s = state;
        if (s == null) {
            return;
        }
        try {
            for (PlatformRegion r : s.service.regions()) {
                if (r.isLoaded()) {
                    r.requestResync();
                }
            }
        } catch (Throwable t) {
            LOGGER.warn("Starbeam Forge requestResync failed: {}", t.toString());
        }
    }

    /** Mapping from a Forge level to the world name used in region specs / the shared service. */
    public static String worldNameFor(LevelAccessor level) {
        State s = state;
        String fallback = s == null ? "minecraft:overworld" : s.cfg.defaultWorld;
        if (!(level instanceof ServerLevel sl)) {
            return fallback;
        }
        try {
            if (s != null) {
                ServerLevel overworld = Compat.overworld(s.server);
                String dim = Compat.dimensionId(sl);
                if (overworld != null && dim.equals(Compat.dimensionId(overworld))) {
                    return s.cfg.defaultWorld;
                }
                return dim;
            }
            return Compat.dimensionId(sl);
        } catch (Throwable t) {
            return fallback;
        }
    }

    /**
     * Forge event helper: marks {@code pos} and its six face neighbours as possibly changed (world
     * coordinates). Called from the adapter's block-event listeners; also usable by other mods that
     * change blocks outside the normal events.
     */
    public static void notifyAround(LevelAccessor level, BlockPos pos) {
        if (!(level instanceof ServerLevel) || pos == null || state == null) {
            return;
        }
        String world = worldNameFor(level);
        int x = Compat.x(pos);
        int y = Compat.y(pos);
        int z = Compat.z(pos);
        notifyWorldBlockChanged(world, x, y, z);
        notifyWorldBlockChanged(world, x + 1, y, z);
        notifyWorldBlockChanged(world, x - 1, y, z);
        notifyWorldBlockChanged(world, x, y + 1, z);
        notifyWorldBlockChanged(world, x, y - 1, z);
        notifyWorldBlockChanged(world, x, y, z + 1);
        notifyWorldBlockChanged(world, x, y, z - 1);
    }

    /** Forge event helper: marks every block in an explosion's affected list (and their neighbours). */
    public static void notifyExplosion(LevelAccessor level, List<BlockPos> affected) {
        if (!(level instanceof ServerLevel) || affected == null || state == null) {
            return;
        }
        for (BlockPos pos : affected) {
            if (pos != null) {
                notifyAround(level, pos);
            }
        }
    }

    /**
     * Forge event helper for a player break (called before the block is removed, which is fine:
     * notifications only record positions and the live state is read on the next server tick).
     */
    public static void onBlockBreak(LevelAccessor level, BlockPos pos, BlockState oldState, Entity player) {
        if (!(level instanceof ServerLevel) || pos == null) {
            return;
        }
        State s = state;
        if (s != null && oldState != null) {
            try {
                PlatformPerfTracker perf = s.service.perf();
                if (perf != null && perf.enabled()) {
                    String world = worldNameFor(level);
                    boolean oldPassable = ForgePlatformWorld.isPassableState(oldState, s.cfg.fluidsPassable);
                    perf.onBreak(Compat.playerName(player), world, Compat.x(pos), Compat.y(pos), Compat.z(pos), oldPassable, true);
                }
            } catch (Throwable t) {
                LOGGER.debug("Starbeam Forge perf hook (break) failed: {}", t.toString());
            }
        }
        notifyAround(level, pos);
    }

    /** Forge event helper for an entity/player placing a block (pre-change event). */
    public static void onBlockPlace(LevelAccessor level, BlockPos pos, BlockState placedState, Entity entity) {
        if (!(level instanceof ServerLevel sl) || pos == null) {
            return;
        }
        State s = state;
        if (s != null && placedState != null) {
            try {
                PlatformPerfTracker perf = s.service.perf();
                if (perf != null && perf.enabled()) {
                    String world = worldNameFor(level);
                    BlockState oldState = Compat.getBlockState(sl, pos);
                    boolean oldPassable = oldState != null && ForgePlatformWorld.isPassableState(oldState, s.cfg.fluidsPassable);
                    boolean newPassable = ForgePlatformWorld.isPassableState(placedState, s.cfg.fluidsPassable);
                    perf.onPlace(Compat.playerName(entity), world, Compat.x(pos), Compat.y(pos), Compat.z(pos), newPassable, oldPassable);
                }
            } catch (Throwable t) {
                LOGGER.debug("Starbeam Forge perf hook (place) failed: {}", t.toString());
            }
        }
        notifyAround(level, pos);
    }

    // ------------------------------------------------------------------ takeover / oracle helpers

    /** Registers a takeover oracle (priority 0) for all regions; loaded regions rescan next tick. */
    public static void registerBlockStateOracle(BlockStateOracle oracle) {
        service().registerBlockStateOracle(oracle);
    }

    /** Registers a takeover oracle with an explicit priority (higher runs first). */
    public static void registerBlockStateOracle(BlockStateOracle oracle, int priority) {
        service().registerBlockStateOracle(oracle, priority);
    }

    /** Removes a takeover oracle; loaded regions rescan back to the world default for its cells. */
    public static boolean unregisterBlockStateOracle(BlockStateOracle oracle) {
        return service().unregisterBlockStateOracle(oracle);
    }

    /** Removes every takeover oracle. */
    public static void clearBlockStateOracles() {
        service().clearBlockStateOracles();
    }

    /** Oracles in consultation order (priority descending, then registration order). */
    public static List<BlockStateOracle> blockStateOracles() {
        return service().blockStateOracles();
    }

    /** True while at least one takeover oracle is registered. */
    public static boolean isTakeoverMode() {
        return service().isTakeoverMode();
    }

    /** Oracle diagnostics line (calls, deferrals, errors, active count). */
    public static String oracleStatsLine() {
        return service().oracleStatsLine();
    }

    // ------------------------------------------------------------------ queries

    /** Fresh-answer query at host-world coordinates in the configured default world. */
    public static PlatformQueryResult query(int worldX, int worldY, int worldZ) {
        State s = state;
        if (s == null) {
            throw new IllegalStateException("Starbeam Forge service is not running");
        }
        return s.service.query(s.cfg.defaultWorld, worldX, worldY, worldZ);
    }

    /** Fresh-answer query at host-world coordinates in an explicit world. */
    public static PlatformQueryResult query(String world, int worldX, int worldY, int worldZ) {
        State s = state;
        if (s == null) {
            throw new IllegalStateException("Starbeam Forge service is not running");
        }
        return s.service.query(ForgeConfig.normalizeWorld(world), worldX, worldY, worldZ);
    }

    /** Alias of {@link #query(int,int,int)} (world coordinates). */
    public static PlatformQueryResult queryWorld(int worldX, int worldY, int worldZ) {
        return query(worldX, worldY, worldZ);
    }

    // ------------------------------------------------------------------ poll fallback / probe

    /**
     * One poll sweep over every loaded region: compares live passability against a per-region
     * snapshot, updates the snapshot and notifies the shared event bridge for every changed cell.
     * Catches block changes that never raised a Forge BlockEvent (or were applied after this tick's
     * listeners ran). Runs on the server thread in {@link #tick()}.
     */
    private static int pollOnce(State s) {
        int totalChanged = 0;
        for (PlatformRegion region : s.service.regions()) {
            if (!region.isLoaded()) {
                continue;
            }
            PlatformWorld w = region.world();
            if (w == null) {
                continue;
            }
            RegionSpec spec = region.spec();
            int sx = w.sizeX();
            int sy = w.sizeY();
            int sz = w.sizeZ();
            byte[] snap = s.snapshots.get(spec.id());
            if (snap == null || snap.length != sx * sy * sz) {
                snap = new byte[sx * sy * sz];
                int idx = 0;
                for (int y = 0; y < sy; y++) {
                    for (int z = 0; z < sz; z++) {
                        for (int x = 0; x < sx; x++, idx++) {
                            snap[idx] = (byte) (w.isPassable(x, y, z) ? 1 : 0);
                        }
                    }
                }
                s.snapshots.put(spec.id(), snap);
                continue;
            }
            int changed = 0;
            boolean mass = false;
            int idx = 0;
            for (int y = 0; y < sy; y++) {
                for (int z = 0; z < sz; z++) {
                    for (int x = 0; x < sx; x++, idx++) {
                        byte now = (byte) (w.isPassable(x, y, z) ? 1 : 0);
                        if (snap[idx] != now) {
                            snap[idx] = now;
                            changed++;
                            if (changed <= POLL_MASS_CHANGE_LIMIT) {
                                s.service.notifyBlockChanged(spec.world(),
                                        spec.originX() + x, spec.originY() + y, spec.originZ() + z);
                            } else if (!mass) {
                                // Extreme mass change (e.g. a world edit): rescan the region instead
                                // of flooding the pending set.
                                mass = true;
                                region.api().requestResync();
                            }
                        }
                    }
                }
            }
            totalChanged += changed;
        }
        return totalChanged;
    }

    private static void logProbe(State s, boolean force) {
        if (!s.cfg.probeEnabled()) {
            return;
        }
        PlatformQueryResult r = s.service.query(s.cfg.probeWorld, s.cfg.probeX, s.cfg.probeY, s.cfg.probeZ);
        String line = "verdict=" + r.verdict()
                + " fresh=" + r.isFresh()
                + " reason=" + r.reason()
                + " revision=" + r.revision()
                + " epoch=" + r.epoch()
                + " observedRevision=" + r.observedRevision()
                + " requiredRevision=" + r.requiredRevision()
                + " groupId=" + r.groupId()
                + " groupSize=" + r.groupSize()
                + " a=" + r.a()
                + " barrier=" + r.barrier();
        if (force || !line.equals(s.lastProbeLine)) {
            s.lastProbeLine = line;
            LOGGER.info("STARBEAM_PROBE ticks={} world={} pos=({},{},{}) {}", s.ticks, s.cfg.probeWorld,
                    s.cfg.probeX, s.cfg.probeY, s.cfg.probeZ, line);
        }
    }
}
