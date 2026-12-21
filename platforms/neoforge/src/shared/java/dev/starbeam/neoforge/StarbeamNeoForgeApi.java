package dev.starbeam.neoforge;

import dev.starbeam.platform.api.BlockStateOracle;
import dev.starbeam.platform.api.StarbeamPlatformAPI;

import java.util.Collection;
import java.util.List;

/**
 * Static public facade of the Starbeam NeoForge adapter (inherited by the {@code @Mod} entrypoint
 * class {@link StarbeamNeoForge}). Full service layer: multi-region overworld hosting, commands
 * ({@code /starbeam ...}), group archive v2 / {@code .sbm} persistence, takeover oracles, tick
 * polling fallback, perf, i18n, glass-house audit and visualization live in the shared
 * {@code starbeam-platform} service behind this facade.
 *
 * <h2>API views and coordinates</h2>
 * <ul>
 *   <li>{@link #api()} returns the shared multi-region, <b>world-coordinate</b> API view
 *       ({@code service.api("minecraft:overworld")}): {@code query(x,y,z)} routes by world
 *       coordinates to the covering region; positions outside every region return
 *       {@code UNAVAILABLE(OUT_OF_DOMAIN)}. This is the public API for other mods.</li>
 *   <li>{@link #apiForRegion(String)} returns the <b>region-local</b> API view for one region id
 *       ({@code service.region(id).api()}, coordinates {@code 0..size-1}) — the same contract as
 *       {@code starbeam-platform/README.md} for a single host.</li>
 *   <li>{@link #notifyBlockChanged(int, int, int)} / {@link #notifyBlocksChanged} take
 *       <b>overworld world coordinates</b>; positions outside every configured region are ignored.</li>
 *   <li>Oracle registration is service-level and applies to every loaded region (and future ones).</li>
 * </ul>
 *
 * <h2>Typical use from another mod</h2>
 * <pre>{@code
 * StarbeamPlatformAPI starbeam = StarbeamNeoForge.api();   // world coords, multi-region
 * PlatformQueryResult r = starbeam.query(worldX, worldY, worldZ);
 * if (r.isSealed()) { ... }               // fresh SEALED only
 * StarbeamNeoForge.notifyBlockChanged(worldX, worldY, worldZ);   // after your own block edits
 *
 * BlockStateOracle myOracle = (localX, localY, localZ, passableByDefault) -> {
 *     return null;                        // region-local coords; null defers
 * };
 * StarbeamNeoForge.registerBlockStateOracle(myOracle, 100);
 * StarbeamNeoForge.unregisterBlockStateOracle(myOracle);
 * }</pre>
 *
 * <p>Before the server has started, {@link #api()} is a stable non-null view whose queries return
 * {@code UNAVAILABLE(NOT_STARTED)}. Queries/notifications/oracle registration are thread-safe;
 * oracle callbacks, edits and archive operations run on the server thread.</p>
 */
public abstract class StarbeamNeoForgeApi {
    protected StarbeamNeoForgeApi() {
    }

    /**
     * Multi-region, world-coordinate API view for the overworld (never null). Positions outside
     * every region are {@code UNAVAILABLE(OUT_OF_DOMAIN)}; before start, {@code NOT_STARTED}.
     */
    public static StarbeamPlatformAPI api() {
        return NeoForgeService.get().api();
    }

    /** Region-local API view for one region id (or the not-started view if unknown/not running). */
    public static StarbeamPlatformAPI apiForRegion(String regionId) {
        return NeoForgeService.get().apiRegion(regionId);
    }

    /** True while the shared service is started and owns at least one region host. */
    public static boolean isHostRunning() {
        return NeoForgeService.get().isRunning();
    }

    /** Configured/loaded region ids (region-local views via {@link #apiForRegion(String)}). */
    public static List<String> regionIds() {
        return NeoForgeService.get().regionIds();
    }

    /** Id of the default region used when a command/API call omits the region. */
    public static String defaultRegionId() {
        return NeoForgeService.get().defaultRegionId();
    }

    // ------------------------------------------------------------------
    // Takeover oracles: service-level, apply to every region (loaded now and loaded later)
    // ------------------------------------------------------------------

    /** Registers a takeover oracle using {@link BlockStateOracle#priority()}. */
    public static void registerBlockStateOracle(BlockStateOracle oracle) {
        NeoForgeService.get().registerOracle(oracle, false, 0);
    }

    /** Registers a takeover oracle with an explicit priority (higher consulted first). */
    public static void registerBlockStateOracle(BlockStateOracle oracle, int priority) {
        NeoForgeService.get().registerOracle(oracle, true, priority);
    }

    /** Removes a takeover oracle; every loaded region rescans on the next tick. */
    public static boolean unregisterBlockStateOracle(BlockStateOracle oracle) {
        return NeoForgeService.get().unregisterOracle(oracle);
    }

    /** Removes every registered oracle (built-in demo oracle included); loaded regions rescan. */
    public static void clearBlockStateOracles() {
        NeoForgeService.get().clearOracles();
    }

    /** True while at least one oracle owns passable/barrier classification (takeover mode). */
    public static boolean isTakeoverMode() {
        return NeoForgeService.get().isTakeoverMode();
    }

    /** Diagnostic line with oracle call counts / takeover status from the shared service. */
    public static String oracleStats() {
        return NeoForgeService.get().oracleStatsLine();
    }

    // ------------------------------------------------------------------
    // Notifications: overworld world coordinates
    // ------------------------------------------------------------------

    /**
     * Records a block change at overworld world coordinates. The shared event bridge coalesces it
     * and the next service tick diffs/applies it; no world read happens here. Returns true when
     * the position is covered by a region and the service is running. Thread-safe.
     */
    public static boolean notifyBlockChanged(int worldX, int worldY, int worldZ) {
        return NeoForgeService.get().notifyWorldBlock(worldX, worldY, worldZ);
    }

    /**
     * Batched {@link #notifyBlockChanged(int, int, int)}: entries are {@code {worldX, worldY,
     * worldZ}} in overworld coordinates. Returns the number of covered positions accepted.
     */
    public static int notifyBlocksChanged(Collection<int[]> worldPositions) {
        return NeoForgeService.get().notifyWorldBlocks(worldPositions);
    }

    /** Array form of {@link #notifyBlocksChanged(Collection)}. */
    public static int notifyBlocksChanged(int[][] worldPositions) {
        if (worldPositions == null) {
            return 0;
        }
        return NeoForgeService.get().notifyWorldBlocks(java.util.Arrays.asList(worldPositions));
    }

    /** Tick-polling fallback diagnostics: polls, scanned cells, changed notifications, last poll ms. */
    public static String pollingStats() {
        return NeoForgeService.get().pollingSummary();
    }
}
