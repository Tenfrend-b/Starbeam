package dev.starbeam.sponge;

import com.google.inject.Inject;
import dev.starbeam.platform.PlatformService;
import dev.starbeam.platform.PlatformServiceConfig;
import dev.starbeam.platform.PlatformWorldFactory;
import dev.starbeam.platform.RegionSpec;
import dev.starbeam.platform.api.PlatformWorld;
import dev.starbeam.platform.api.StarbeamPlatformAPI;
import org.apache.logging.log4j.LogManager;
import org.apache.logging.log4j.Logger;
import org.spongepowered.api.ResourceKey;
import org.spongepowered.api.Server;
import org.spongepowered.api.Sponge;
import org.spongepowered.api.block.transaction.BlockTransactionReceipt;
import org.spongepowered.api.command.Command;
import org.spongepowered.api.config.ConfigDir;
import org.spongepowered.api.event.Listener;
import org.spongepowered.api.event.block.ChangeBlockEvent;
import org.spongepowered.api.event.lifecycle.ProvideServiceEvent;
import org.spongepowered.api.event.lifecycle.RegisterCommandEvent;
import org.spongepowered.api.event.lifecycle.StartedEngineEvent;
import org.spongepowered.api.event.lifecycle.StoppingEngineEvent;
import org.spongepowered.api.scheduler.ScheduledTask;
import org.spongepowered.api.scheduler.Task;
import org.spongepowered.api.util.Ticks;
import org.spongepowered.api.world.server.ServerWorld;
import org.spongepowered.math.vector.Vector3i;
import org.spongepowered.plugin.PluginContainer;
import org.spongepowered.plugin.builtin.jvm.Plugin;

import java.nio.file.Path;
import java.util.List;

/**
 * Starbeam 1.1 Sponge adapter entrypoint. It is a thin loader glue over platform-core's shared
 * runtime ({@link PlatformService}), providing the full Paper-equivalent feature set on Sponge:
 *
 * <ul>
 *   <li><b>Configuration:</b> Paper-compatible {@code config.yml} (domain, multi-region list,
 *       policy, archive/.sbm, runtime, diagnostics, test centre); see {@link SpongeRegionsConfig}.</li>
 *   <li><b>World SPI:</b> {@link SpongePlatformWorld} implements {@code PlatformWorld} +
 *       {@code PlatformWorldEditor} (live Sponge block reads, policy-based passability, block
 *       writes for {@code set}/{@code break}/{@code build}/{@code selftest}, glass detection).</li>
 *   <li><b>Lifecycle:</b> {@code StartedEngineEvent<Server>} builds the {@link PlatformService},
 *       registers every configured {@link RegionSpec}, installs the Sponge
 *       {@link PlatformWorldFactory}, the full command surface and the particle {@code viz} sink,
 *       then initialises (preloading regions) and submits the tick task. {@code
 *       StoppingEngineEvent<Server>} cancels the task and closes the service (which saves archives
 *       / {@code .sbm} for loaded regions).</li>
 *   <li><b>Block events:</b> {@code ChangeBlockEvent.Post} - every {@code BlockTransactionReceipt}
 *       of every cause (player, mod, explosion, piston, fluid, command, ...) is forwarded as a
 *       world position to {@code service.notifyBlockChanged(world, wx, wy, wz)}; the shared event
 *       bridge coalesces, routes to the covering region, defers while a region is backlogged and
 *       diffs against the live world on the next tick (ABA-safe).</li>
 *   <li><b>Tick:</b> SpongeAPI 11+ has no public server-tick event; a synchronous repeating
 *       Sponge scheduler task owned by this plugin calls {@code service.tick()} on the server
 *       thread every {@code runtime.tick-interval} ticks (default 1).</li>
 *   <li><b>Commands:</b> {@code /starbeam} (+ aliases {@code /sb}, {@code /star}) forwards to
 *       {@code service.commands()}; permission {@code starbeam.admin}.</li>
 *   <li><b>API:</b> {@link StarbeamSponge#requireApi()} (world-coordinate, multi-region-routed view)
 *       and {@link StarbeamSponge#service()} (manager: regions, oracles, archives, perf).
 *       {@code ProvideServiceEvent<StarbeamPlatformAPI>} is also offered, but SpongeVanilla 11 only
 *       publishes built-in services, so the static accessor is the supported route.</li>
 *   <li><b>Visualization:</b> {@link SpongeVisualizationSink} draws A-cell / ghost particles via
 *       Sponge's particle API (API 11 and API 21 signatures are bridged reflectively); if drawing is
 *       unavailable the shared command data/coordinates are sent instead.</li>
 * </ul>
 */
@Plugin(StarbeamSpongePlugin.ID)
public final class StarbeamSpongePlugin {
    public static final String ID = "starbeam";
    public static final String VERSION = "1.1";

    @Inject
    private Logger logger;
    @Inject
    private PluginContainer container;
    @Inject
    @ConfigDir(sharedRoot = false)
    private Path configDir;

    private final Object lifecycleLock = new Object();
    private final PlatformWorldFactory worldFactory = new SpongeWorldFactory();

    private volatile SpongeRegionsConfig config;
    private volatile PlatformService service;
    private volatile Server server;
    private volatile ScheduledTask tickTask;
    private volatile boolean stopping;
    private volatile String lastFailure;
    private long tickErrors;
    private long lastTickErrorLogNanos;

    public StarbeamSpongePlugin() {
        StarbeamSponge.attach(this);
    }

    // ------------------------------------------------------------------ event listeners

    @Listener
    public void onServerStarted(StartedEngineEvent<Server> event) {
        start(event.engine());
    }

    @Listener
    public void onServerStopping(StoppingEngineEvent<Server> event) {
        stop();
    }

    /**
     * Best-effort Sponge service registration. SpongeVanilla 11's service provider only fires
     * {@code ProvideServiceEvent} for built-in services, so listeners for a custom type are not
     * called there; {@link StarbeamSponge#requireApi()} is the supported in-process accessor.
     */
    @Listener
    public void onProvideService(ProvideServiceEvent<StarbeamPlatformAPI> event) {
        event.suggest(this::defaultApi);
    }

    @Listener
    public void onRegisterCommands(RegisterCommandEvent<Command.Raw> event) {
        PluginContainer pc = container();
        if (pc == null) {
            log().warn("Starbeam: plugin container unavailable; /starbeam command was not registered");
            return;
        }
        try {
            event.register(pc, new StarbeamCommand(this), ID, "sb", "star");
        } catch (Exception e) {
            log().warn("Starbeam: /starbeam command could not be registered: {}", e.toString());
        }
    }

    /**
     * All block transactions go through Sponge's {@code ChangeBlockEvent.Post}: player break/place,
     * explosions, pistons, fluid updates, falling blocks, command/API/mods edits. Receipts carry the
     * final states after Sponge applied the batch. Each affected world position is handed to the
     * shared event bridge, which routes it to the covering region (multi-region) and coalesces
     * notifications; the host diffs the live world on the next tick.
     */
    @Listener
    public void onBlockChangePost(ChangeBlockEvent.Post event) {
        PlatformService s = service;
        if (s == null || stopping) {
            return;
        }
        try {
            String world = event.world().key().asString();
            for (BlockTransactionReceipt receipt : event.receipts()) {
                Vector3i pos = receipt.finalBlock().position();
                s.notifyBlockChanged(world, pos.x(), pos.y(), pos.z());
            }
        } catch (Throwable t) {
            log().debug("Starbeam: ignored block-change notification error: {}", t.toString());
        }
    }

    // ------------------------------------------------------------------ lifecycle

    private void start(Server srv) {
        synchronized (lifecycleLock) {
            if (service != null) {
                return;
            }
            stopping = false;
            lastFailure = null;
            this.server = srv;
            Logger l = log();
            PlatformService svc = null;
            try {
                Path dir = configDir;
                if (dir == null) {
                    dir = srv.game().gameDirectory().resolve("config").resolve(ID);
                }
                SpongeRegionsConfig cfg = SpongeRegionsConfig.load(dir, System.getProperties());
                this.config = cfg;
                // Validate the region layout before creating the service so config errors are clear.
                List<RegionSpec> specs = cfg.toRegionSpecs();
                PlatformServiceConfig serviceConfig = cfg.toServiceConfig(dir, line -> l.info("Starbeam: {}", line));
                SpongeBlockPolicy policy = cfg.policy();

                svc = new PlatformService(serviceConfig);
                svc.setWorldFactory(worldFactory);
                for (RegionSpec spec : specs) {
                    svc.addRegion(spec);
                }
                PluginContainer pc = container();
                if (pc != null) {
                    svc.setVisualizationSink(new SpongeVisualizationSink(svc, pc, () -> server));
                }
                boolean initOk = svc.init();
                if (!initOk) {
                    throw new IllegalStateException("PlatformService.init() returned false");
                }
                // Legacy/Paper single-mode behaviour: the primary map is active at startup.
                // Multi-region mode honours regions.preload / preload-owners (handled by init()).
                if (!cfg.multiRegion()) {
                    var primary = svc.primaryRegion();
                    if (primary != null && !primary.isLoaded()) {
                        String res = svc.loadRegion(primary.id());
                        if (!primary.isLoaded()) {
                            throw new IllegalStateException("could not load region '" + primary.id() + "': " + res);
                        }
                    }
                }
                this.service = svc;
                scheduleTick(srv, cfg);
                l.info("Starbeam {} (Sponge adapter, full runtime) ready: {}; {}; loaded={}/{}; dataDir={}; tickInterval={} tick(s)",
                        VERSION, cfg.describe(), policy.describe(), svc.loadedCount(), svc.regions().size(),
                        dir, cfg.tickInterval);
                for (String line : svc.regionLines()) {
                    l.info("Starbeam: {}", line);
                }
            } catch (Throwable t) {
                lastFailure = String.valueOf(t);
                if (svc != null) {
                    try {
                        svc.close();
                    } catch (Throwable ignored) {
                        // best effort; startup already failed
                    }
                }
                this.service = null;
                l.error("Starbeam: failed to start the full platform service; commands and API stay unavailable. "
                        + "Fix config.yml (or the missing world) and restart the server.", t);
            }
        }
    }

    private void scheduleTick(Server srv, SpongeRegionsConfig cfg) {
        PluginContainer pc = container();
        if (pc == null) {
            log().warn("Starbeam: no PluginContainer available; the server tick task was NOT scheduled. "
                    + "The event bridge/hosts cannot drain notifications without ticks.");
            return;
        }
        int interval = Math.max(1, cfg.tickInterval);
        ScheduledTask task = srv.scheduler().submit(Task.builder()
                .plugin(pc)
                .interval(Ticks.of(interval))
                .execute((ScheduledTask ignored) -> tick())
                .build());
        this.tickTask = task;
    }

    private void tick() {
        PlatformService s = service;
        if (s == null || stopping) {
            return;
        }
        try {
            s.tick();
            tickErrors = 0;
        } catch (Throwable t) {
            tickErrors++;
            long now = System.nanoTime();
            if (tickErrors <= 3 || now - lastTickErrorLogNanos > 10_000_000_000L) {
                lastTickErrorLogNanos = now;
                log().warn("Starbeam: service.tick() failed ({} failure(s) so far): {}", tickErrors, t.toString());
            }
        }
    }

    private void stop() {
        synchronized (lifecycleLock) {
            stopping = true;
            ScheduledTask task = tickTask;
            tickTask = null;
            if (task != null) {
                try {
                    task.cancel();
                } catch (Throwable ignored) {
                    // server is stopping
                }
            }
            PlatformService s = service;
            service = null;
            if (s != null) {
                try {
                    s.close(); // archives + .sbm for loaded regions are saved when archiveEnabled
                    log().info("Starbeam stopped: regions={} (archives saved when enabled)", s.regions().size());
                } catch (Throwable t) {
                    log().warn("Starbeam: error while closing PlatformService: {}", t.toString());
                }
            }
        }
    }

    // ------------------------------------------------------------------ world factory

    /** Creates Sponge-backed region worlds on demand (loadRegion / preload / createRegion). */
    private final class SpongeWorldFactory implements PlatformWorldFactory {
        @Override
        public PlatformWorld create(RegionSpec spec) {
            Server srv = server;
            if (srv == null) {
                throw new IllegalStateException("Sponge server is not available");
            }
            ResourceKey key = worldKey(spec.world());
            ServerWorld world = srv.worldManager().world(key)
                    .orElseThrow(() -> new IllegalStateException("world '" + spec.world() + "' is not loaded"));
            SpongeRegionsConfig cfg = config;
            SpongeBlockPolicy policy = cfg != null ? cfg.policy() : SpongeBlockPolicy.defaults();
            return new SpongePlatformWorld(world, key, spec.id(),
                    spec.originX(), spec.originY(), spec.originZ(),
                    spec.sizeX(), spec.sizeY(), spec.sizeZ(), policy);
        }
    }

    // ------------------------------------------------------------------ helpers / accessors

    /**
     * Splits {@code namespace:path} (or a bare path, assumed {@code minecraft:}) into
     * {@code [namespace, path]}. Pure Java so it is unit-testable without an initialized Sponge.
     */
    static String[] splitWorldKey(String world) {
        String s = world == null ? "" : world.trim();
        int colon = s.indexOf(':');
        if (colon <= 0 || colon == s.length() - 1) {
            return new String[]{"minecraft", s.isEmpty() ? "overworld" : s};
        }
        return new String[]{s.substring(0, colon), s.substring(colon + 1)};
    }

    /** Builds a Sponge {@link ResourceKey} from {@code namespace:path} (requires a running Sponge). */
    static ResourceKey worldKey(String world) {
        String[] parts = splitWorldKey(world);
        return ResourceKey.of(parts[0], parts[1]);
    }

    Logger log() {
        Logger l = logger;
        if (l == null) {
            l = LogManager.getLogger("starbeam");
            logger = l;
        }
        return l;
    }

    private PluginContainer container() {
        PluginContainer pc = container;
        if (pc == null) {
            pc = Sponge.pluginManager().fromInstance(this).orElse(null);
            container = pc;
        }
        return pc;
    }

    private StarbeamPlatformAPI defaultApi() {
        PlatformService s = service;
        if (s == null) {
            throw new IllegalStateException("Starbeam is not started");
        }
        return s.api(defaultWorldName());
    }

    public PlatformService service() {
        return service;
    }

    public SpongeRegionsConfig config() {
        return config;
    }

    public String defaultWorldName() {
        SpongeRegionsConfig c = config;
        return c != null ? c.defaultWorld : SpongeRegionsConfig.DEFAULT_WORLD;
    }

    public String lastFailure() {
        return lastFailure;
    }

    public Server server() {
        return server;
    }
}
