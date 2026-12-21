package dev.starbeam.sponge;

import dev.starbeam.platform.PlatformService;
import dev.starbeam.platform.api.StarbeamPlatformAPI;

import java.util.Optional;

/**
 * Static in-process accessor for the full Starbeam Sponge runtime.
 *
 * <p>Other Sponge plugins/mods use this to reach the shared {@link PlatformService}:</p>
 *
 * <pre>{@code
 * // World-coordinate, multi-region-routed API view for the configured default world
 * // (equivalent to Sponge.server().serviceProvider().provide(StarbeamPlatformAPI.class), which
 * //  SpongeVanilla 11 does not support for custom services):
 * StarbeamPlatformAPI api = StarbeamSponge.requireApi();
 * PlatformQueryResult r = api.query(worldX, worldY, worldZ);
 *
 * // Manager-level access for region management, takeover oracles, archives, perf, commands:
 * PlatformService service = StarbeamSponge.service().orElseThrow();
 * service.addRegion(...); service.loadRegion("spawn"); service.registerBlockStateOracle(oracle);
 * service.saveSbm("spawn"); service.api("minecraft:overworld");
 * }</pre>
 *
 * <p>The API view returned by {@link #requireApi()} takes <b>world coordinates</b> and routes to
 * the region containing them (same identifier strings as the config: e.g.
 * {@code minecraft:overworld}). Region-local coordinates remain available through
 * {@code service.region(id).api()}. This accessor is available once the Sponge plugin has been
 * constructed; before {@code StartedEngineEvent} (or after a start failure) {@link #api()}/{@link
 * #service()} are empty and {@link #requireApi()} throws a clear {@link IllegalStateException}.</p>
 */
public final class StarbeamSponge {
    private static volatile StarbeamSpongePlugin plugin;

    private StarbeamSponge() {
    }

    static void attach(StarbeamSpongePlugin p) {
        plugin = p;
    }

    /** The live shared service, or empty before the server start event / after a failed start. */
    public static Optional<PlatformService> service() {
        StarbeamSpongePlugin p = plugin;
        return p == null ? Optional.empty() : Optional.ofNullable(p.service());
    }

    /** The configured default world identifier (e.g. {@code minecraft:overworld}). */
    public static String defaultWorld() {
        StarbeamSpongePlugin p = plugin;
        return p == null ? SpongeRegionsConfig.DEFAULT_WORLD : p.defaultWorldName();
    }

    /** World-coordinate, multi-region-routed API view for the default world. */
    public static Optional<StarbeamPlatformAPI> api() {
        StarbeamSpongePlugin p = plugin;
        PlatformService s = p == null ? null : p.service();
        return s == null ? Optional.empty() : Optional.of(s.api(p.defaultWorldName()));
    }

    /** World-coordinate, multi-region-routed API view for one Sponge world identifier. */
    public static Optional<StarbeamPlatformAPI> api(String worldName) {
        StarbeamSpongePlugin p = plugin;
        PlatformService s = p == null ? null : p.service();
        return s == null || worldName == null ? Optional.empty() : Optional.of(s.api(worldName));
    }

    /** Like {@link #api()} but throws when the adapter has not started. */
    public static StarbeamPlatformAPI requireApi() {
        return api().orElseThrow(() -> new IllegalStateException(
                "Starbeam Sponge adapter is not running yet (server not started or startup failed; see the server log)"));
    }

    public static StarbeamPlatformAPI requireApi(String worldName) {
        return api(worldName).orElseThrow(() -> new IllegalStateException(
                "Starbeam Sponge adapter is not running yet (server not started or startup failed; see the server log)"));
    }

    /** True once the service has been created and initialised. */
    public static boolean isAvailable() {
        return service().isPresent();
    }
}
