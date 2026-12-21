package dev.starbeam.neoforge;

import dev.starbeam.platform.PlatformRegion;
import dev.starbeam.platform.PlatformService;
import dev.starbeam.platform.PlatformServiceConfig;
import dev.starbeam.platform.RegionSpec;
import dev.starbeam.platform.api.BlockStateOracle;
import dev.starbeam.platform.api.PlatformGroupInfo;
import dev.starbeam.platform.api.PlatformQueryResult;
import dev.starbeam.platform.api.PlatformVerdict;
import dev.starbeam.platform.api.PlatformWorld;
import dev.starbeam.platform.api.StarbeamPlatformAPI;
import dev.starbeam.platform.command.PlatformCommandSource;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerLevel;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.nio.file.Paths;
import java.util.ArrayList;
import java.util.Collection;
import java.util.Comparator;
import java.util.List;

/**
 * NeoForge glue around the shared {@link PlatformService} (the loader-neutral multi-region
 * service layer from {@code starbeam-platform}). The adapter owns only:
 *
 * <ul>
 *   <li>building the {@link PlatformService} from {@link NeoForgeConfig} at server start and
 *       supplying a {@link NeoForgeWorldFactory} that maps {@code minecraft:overworld} regions to
 *       live {@code ServerLevel} views;</li>
 *   <li>forwarding NeoForge lifecycle / tick / block events to the service
 *       ({@code notifyBlockChanged}, {@code tick});</li>
 *   <li>the tick <b>polling fallback</b>: every {@code pollIntervalTicks} it diffs each loaded
 *       region's block-type snapshot against the live world and notifies changed positions (covers
 *       edits that fire no event / no neighbour update, and is the only notification path when
 *       {@code events=false});</li>
 *   <li>translating Brigadier senders to {@link PlatformCommandSource} (done in each flavor's
 *       {@code StarbeamNeoForge});</li>
 *   <li>a stable pre-start API view and the static facade ({@link StarbeamNeoForgeApi}).</li>
 * </ul>
 *
 * Everything else (regions, hosts, archive v2 / .sbm, commands, oracle registry, i18n, perf, glass
 * audit, visualization data, selftest) lives in the shared service layer.
 */
public final class NeoForgeService {
    private static final Logger LOG = LoggerFactory.getLogger("starbeam");
    private static final NeoForgeService INSTANCE = new NeoForgeService();
    public static final String WORLD = NeoForgeConfig.DEFAULT_WORLD;

    private final Object lock = new Object();
    private final List<OracleEntry> pendingOracles = new ArrayList<>();
    private final List<PollState> polls = new ArrayList<>();
    private final NotStartedApi notStartedApi = new NotStartedApi();
    private final NeoForgeVisualizationSink visualizationSink = new NeoForgeVisualizationSink(this);

    private volatile PlatformService platform;
    private volatile NeoForgeConfig config;
    private volatile ServerLevel levelRef;
    private volatile boolean selfTest;
    private volatile int selfTestTicks;
    private volatile long tickCount;
    private volatile long pollCount;
    private volatile long pollCells;
    private volatile long pollChanges;
    private volatile long lastPollNanos;

    private NeoForgeService() {
    }

    public static NeoForgeService get() {
        return INSTANCE;
    }

    // ------------------------------------------------------------------
    // Lifecycle (server thread)
    // ------------------------------------------------------------------

    /** Creates the shared PlatformService, registers world factory + configured regions + oracles, init(). */
    public void start(MinecraftServer server, ServerLevel level) {
        synchronized (lock) {
            if (platform != null) {
                return;
            }
            if (level == null) {
                LOG.warn("[starbeam] overworld is not available yet; will retry on ServerStartedEvent");
                return;
            }
            NeoForgeConfig cfg = NeoForgeConfig.load();
            PlatformService svc = null;
            try {
                // FML's mod class loader does not expose mod-jar /lang/*.yml to the shared
                // PlatformMessages classpath lookup; write the embedded presets into
                // <dataDirectory>/lang/ first (PlatformMessages' documented override location).
                NeoForgeBundledLang.install(Paths.get(cfg.dataDirectory));
                PlatformServiceConfig.Builder b = PlatformServiceConfig.builder()
                        .language(dev.starbeam.platform.i18n.PlatformMessages.resolveLanguage(cfg.language))
                        .dataDirectory(Paths.get(cfg.dataDirectory))
                        .defaultWorld(WORLD)
                        .queueCapacity(cfg.queueCapacity)
                        .coalesceWindowMs(cfg.coalesceWindowMs)
                        .archiveEnabled(true)
                        .sbmDeflate(true)
                        .preload(cfg.preload)
                        .logger(line -> LOG.info("[starbeam] {}", line));
                svc = new PlatformService(b.build());
                svc.setWorldFactory(new NeoForgeWorldFactory(level));
                for (RegionSpec spec : cfg.regions) {
                    svc.addRegion(spec);
                }
                for (OracleEntry e : pendingOracles) {
                    svc.registerBlockStateOracle(e.oracle, e.priority);
                }
                svc.setVisualizationSink(visualizationSink);
                long t0 = System.nanoTime();
                svc.init();
                long ms = (System.nanoTime() - t0) / 1_000_000L;
                synchronized (lock) {
                    this.config = cfg;
                    this.levelRef = level;
                    this.platform = svc;
                    this.selfTest = cfg.selfTest;
                    this.selfTestTicks = 0;
                    this.tickCount = 0;
                    this.polls.clear();
                }
                LOG.info("[starbeam] NeoForge adapter started via shared PlatformService: regions={}, language={}, "
                                + "dataDir={}, pollIntervalTicks={}, events={}, init={} ms",
                        cfg.regions.size(), cfg.language, cfg.dataDirectory, cfg.pollIntervalTicks, cfg.events, ms);
                for (String line : svc.regionLines()) {
                    LOG.info("[starbeam] {}", line);
                }
                LOG.info("[starbeam] status: {}", svc.regionSummaryLine());
                if (cfg.selfTest) {
                    logSelfTest("after start", svc);
                }
            } catch (Throwable t) {
                LOG.error("[starbeam] failed to start PlatformService", t);
                if (svc != null) {
                    try {
                        svc.close();
                    } catch (Throwable ignored) {
                        // best effort
                    }
                }
                this.platform = null;
                this.config = null;
                this.levelRef = null;
            }
        }
    }

    /** Autosaves (+ .sbm) then closes the shared service. Idempotent. */
    public void stop() {
        PlatformService svc;
        NeoForgeConfig cfg;
        synchronized (lock) {
            svc = platform;
            cfg = config;
            platform = null;
            config = null;
            levelRef = null;
            polls.clear();
        }
        if (svc == null) {
            return;
        }
        try {
            if (cfg != null && cfg.autosave) {
                String saved = svc.saveArchive(null);
                LOG.info("[starbeam] autosave group archive on stop: {}", saved == null ? "-" : saved.replace('\n', ' '));
                String sbm = svc.saveSbm(null);
                LOG.info("[starbeam] autosave sbm on stop: {}", sbm == null ? "-" : sbm.replace('\n', ' '));
            }
        } catch (Throwable t) {
            LOG.warn("[starbeam] autosave on stop failed: {}", t.toString());
        }
        try {
            svc.close();
        } catch (Throwable t) {
            LOG.warn("[starbeam] error while closing PlatformService: {}", t.toString());
        }
        LOG.info("[starbeam] NeoForge adapter stopped; shared PlatformService closed");
    }

    /** One server tick (END phase): polling fallback -> service.tick() (which flushes bridge + ticks all hosts). */
    public void tick() {
        PlatformService svc = platform;
        if (svc == null) {
            return;
        }
        try {
            tickCount++;
            poll(svc);
            svc.tick();
            if (selfTest && ++selfTestTicks == 20) {
                logSelfTest("after 20 server ticks", svc);
            }
        } catch (Throwable t) {
            LOG.error("[starbeam] tick failed (hosts stay pending and retry next tick)", t);
        }
    }

    // ------------------------------------------------------------------
    // Tick polling fallback (adapter-owned)
    // ------------------------------------------------------------------

    private void poll(PlatformService svc) {
        NeoForgeConfig cfg = config;
        if (cfg == null || cfg.pollIntervalTicks <= 0) {
            return;
        }
        if (tickCount % cfg.pollIntervalTicks != 0) {
            return;
        }
        long t0 = System.nanoTime();
        long scanned = 0;
        long changed = 0;
        for (PlatformRegion region : svc.regions()) {
            if (region == null || !region.isLoaded()) {
                continue;
            }
            RegionSpec spec = region.spec();
            PlatformWorld w = region.world();
            if (spec == null || w == null) {
                continue;
            }
            int sx = spec.sizeX();
            int sy = spec.sizeY();
            int sz = spec.sizeZ();
            int n = sx * sy * sz;
            PollState ps = pollStateFor(region);
            int[] snap = ps.snapshot;
            boolean init = false;
            if (snap == null || snap.length != n) {
                snap = new int[n];
                ps.snapshot = snap;
                init = true;
            }
            int idx = 0;
            for (int ly = 0; ly < sy; ly++) {
                for (int lz = 0; lz < sz; lz++) {
                    for (int lx = 0; lx < sx; lx++) {
                        int code = blockCode(w, lx, ly, lz);
                        scanned++;
                        if (init) {
                            snap[idx] = code;
                        } else if (snap[idx] != code) {
                            snap[idx] = code;
                            changed++;
                            try {
                                svc.notifyBlockChanged(WORLD, spec.originX() + lx, spec.originY() + ly, spec.originZ() + lz);
                            } catch (Throwable t) {
                                LOG.warn("[starbeam] poll notify failed at ({},{},{}): {}", spec.originX() + lx,
                                        spec.originY() + ly, spec.originZ() + lz, t.toString());
                            }
                        }
                        idx++;
                    }
                }
            }
            ps.lastPollTick = tickCount;
        }
        long ns = System.nanoTime() - t0;
        pollCount++;
        pollCells += scanned;
        pollChanges += changed;
        lastPollNanos = ns;
        if (changed > 0 || pollCount <= 2) {
            LOG.info("[starbeam] poll #{}: scanned={} changedNotified={} in {} ms (intervalTicks={})",
                    pollCount, scanned, changed, ns / 1_000_000L, cfg.pollIntervalTicks);
        }
    }

    private PollState pollStateFor(PlatformRegion region) {
        String id = region.spec().id();
        for (PollState ps : polls) {
            if (ps.id.equals(id)) {
                return ps;
            }
        }
        PollState ps = new PollState(id);
        polls.add(ps);
        return ps;
    }

    /** Coarse block code used by the poll snapshot: 0 air, 1 glass, 2 stone, 3 other (incl. fluids/unknown). */
    private static int blockCode(PlatformWorld w, int lx, int ly, int lz) {
        String t;
        try {
            t = w.blockType(lx, ly, lz);
        } catch (Throwable e) {
            return w.isPassable(lx, ly, lz) ? 0 : 3;
        }
        if (t == null) {
            return w.isPassable(lx, ly, lz) ? 0 : 3;
        }
        String u = t.toUpperCase(java.util.Locale.ROOT);
        if (u.equals("AIR") || u.endsWith(":AIR") || u.contains("CAVE_AIR") || u.contains("VOID_AIR")) {
            return 0;
        }
        if (u.contains("GLASS")) {
            return 1;
        }
        if (u.equals("STONE") || u.endsWith(":STONE")) {
            return 2;
        }
        return 3;
    }

    private static final class PollState {
        final String id;
        int[] snapshot;
        long lastPollTick;

        PollState(String id) {
            this.id = id;
        }
    }

    // ------------------------------------------------------------------
    // Notifications (NeoForge events / other mods; overworld world coordinates)
    // ------------------------------------------------------------------

    /** True when event listeners should feed notifications (false = poll-only test mode, -Dstarbeam.events=false). */
    public boolean eventSyncEnabled() {
        NeoForgeConfig c = config;
        return c == null || c.events;
    }

    /** Event entry point: filters to the scanned overworld ServerLevel instance. */
    public boolean notifyWorldBlock(Object level, int wx, int wy, int wz) {
        if (level != levelRef) {
            return false;
        }
        return notifyWorldBlock(wx, wy, wz);
    }

    /** Overworld world-coordinate notification (events and other mods). Thread-safe. */
    public boolean notifyWorldBlock(int wx, int wy, int wz) {
        PlatformService svc = platform;
        if (svc == null) {
            return false;
        }
        boolean covered = false;
        try {
            covered = svc.covers(WORLD, wx, wy, wz);
            svc.notifyBlockChanged(WORLD, wx, wy, wz);
        } catch (Throwable t) {
            LOG.warn("[starbeam] notify failed at ({},{},{}): {}", wx, wy, wz, t.toString());
        }
        return covered;
    }

    public int notifyWorldBlocks(Object level, Collection<int[]> positions) {
        if (level != levelRef) {
            return 0;
        }
        return notifyWorldBlocks(positions);
    }

    /** Batch overworld notification; returns the number of positions covered by a region. */
    public int notifyWorldBlocks(Collection<int[]> positions) {
        PlatformService svc = platform;
        if (svc == null || positions == null || positions.isEmpty()) {
            return 0;
        }
        int covered = 0;
        List<int[]> in = new ArrayList<>(positions.size());
        for (int[] p : positions) {
            if (p == null || p.length < 3) {
                continue;
            }
            if (svc.covers(WORLD, p[0], p[1], p[2])) {
                covered++;
                in.add(p);
            }
        }
        if (!in.isEmpty()) {
            try {
                svc.notifyBlocksChanged(WORLD, in);
            } catch (Throwable t) {
                LOG.warn("[starbeam] batch notify failed: {}", t.toString());
            }
        }
        return covered;
    }

    public int notifyWorldBlocks(int[][] positions) {
        if (positions == null) {
            return 0;
        }
        return notifyWorldBlocks(java.util.Arrays.asList(positions));
    }

    // ------------------------------------------------------------------
    // Oracle takeover (service-level, applies to all loaded / future regions)
    // ------------------------------------------------------------------

    public void registerOracle(BlockStateOracle oracle, boolean explicitPriority, int priority) {
        if (oracle == null) {
            return;
        }
        int effective = explicitPriority ? priority : oracle.priority();
        synchronized (lock) {
            boolean replaced = false;
            for (OracleEntry e : pendingOracles) {
                if (e.oracle == oracle) {
                    e.priority = effective;
                    replaced = true;
                    break;
                }
            }
            if (!replaced) {
                pendingOracles.add(new OracleEntry(oracle, effective));
            }
            PlatformService svc = platform;
            if (svc != null) {
                svc.registerBlockStateOracle(oracle, effective);
            }
        }
    }

    public boolean unregisterOracle(BlockStateOracle oracle) {
        if (oracle == null) {
            return false;
        }
        synchronized (lock) {
            boolean removed = pendingOracles.removeIf(e -> e.oracle == oracle);
            PlatformService svc = platform;
            if (svc != null) {
                removed |= svc.unregisterBlockStateOracle(oracle);
            }
            return removed;
        }
    }

    public void clearOracles() {
        synchronized (lock) {
            pendingOracles.clear();
            PlatformService svc = platform;
            if (svc != null) {
                svc.clearBlockStateOracles();
            }
        }
    }

    public List<BlockStateOracle> oraclesInOrder() {
        PlatformService svc = platform;
        if (svc != null) {
            try {
                return svc.blockStateOracles();
            } catch (Throwable ignored) {
                // fall through to pending
            }
        }
        synchronized (lock) {
            List<OracleEntry> sorted = new ArrayList<>(pendingOracles);
            sorted.sort(Comparator.comparingInt((OracleEntry e) -> e.priority).reversed());
            List<BlockStateOracle> out = new ArrayList<>(sorted.size());
            for (OracleEntry e : sorted) {
                out.add(e.oracle);
            }
            return out;
        }
    }

    public boolean isTakeoverMode() {
        PlatformService svc = platform;
        if (svc != null) {
            try {
                return svc.isTakeoverMode();
            } catch (Throwable ignored) {
                // fall through
            }
        }
        synchronized (lock) {
            return !pendingOracles.isEmpty();
        }
    }

    public String oracleStatsLine() {
        PlatformService svc = platform;
        return svc == null ? "oracle=off" : svc.oracleStatsLine();
    }

    /** Rebuilds every loaded region from the live world (+ oracles) on the next tick. */
    public void requestResync() {
        PlatformService svc = platform;
        if (svc == null) {
            return;
        }
        for (PlatformRegion r : svc.regions()) {
            try {
                if (r.isLoaded()) {
                    svc.reloadRegion(r.spec().id());
                }
            } catch (Throwable t) {
                LOG.warn("[starbeam] resync of region {} failed: {}", r.spec().id(), t.toString());
            }
        }
    }

    // ------------------------------------------------------------------
    // Accessors used by the static facade / commands
    // ------------------------------------------------------------------

    public PlatformService platform() {
        return platform;
    }

    public boolean isRunning() {
        return platform != null;
    }

    /** Public, stable API view: world-coordinate, multi-region routed (shared PlatformService view). */
    public StarbeamPlatformAPI api() {
        PlatformService svc = platform;
        return svc != null ? svc.api(WORLD) : notStartedApi;
    }

    /** Region-local API view for one region id (shared PlatformRegion.api()); falls back to not-started view. */
    public StarbeamPlatformAPI apiRegion(String regionId) {
        PlatformService svc = platform;
        if (svc != null && regionId != null) {
            try {
                PlatformRegion r = svc.region(regionId);
                if (r != null) {
                    return r.api();
                }
            } catch (Throwable ignored) {
                // fall through
            }
        }
        return notStartedApi;
    }

    public List<String> regionIds() {
        PlatformService svc = platform;
        if (svc != null) {
            List<String> ids = new ArrayList<>();
            for (PlatformRegion r : svc.regions()) {
                if (r != null && r.spec() != null) {
                    ids.add(r.spec().id());
                }
            }
            return ids;
        }
        List<String> ids = new ArrayList<>();
        for (RegionSpec s : fallbackConfig().regions) {
            ids.add(s.id());
        }
        return ids;
    }

    public String defaultRegionId() {
        NeoForgeConfig c = config;
        if (c != null) {
            return c.defaultRegionId;
        }
        return fallbackConfig().defaultRegionId;
    }

    public RegionSpec defaultSpec() {
        NeoForgeConfig c = config;
        if (c == null) {
            c = fallbackConfig();
        }
        for (RegionSpec s : c.regions) {
            if (s.id().equals(c.defaultRegionId)) {
                return s;
            }
        }
        return c.regions.isEmpty() ? null : c.regions.get(0);
    }

    private static NeoForgeConfig fallbackConfig() {
        try {
            return NeoForgeConfig.load();
        } catch (Throwable t) {
            return null;
        }
    }

    // ------------------------------------------------------------------
    // Performance tracking hooks (shared PlatformPerfTracker; only active for the tracked target)
    // ------------------------------------------------------------------

    /** Current default-world passability at a world position, or false when no region covers it. */
    public boolean worldPassable(int wx, int wy, int wz) {
        PlatformService svc = platform;
        if (svc == null) {
            return false;
        }
        try {
            for (PlatformRegion r : svc.regions()) {
                if (r != null && r.isLoaded() && r.spec() != null && r.spec().containsWorld(wx, wy, wz)) {
                    PlatformWorld w = r.world();
                    if (w != null) {
                        return w.isPassable(wx - r.spec().originX(), wy - r.spec().originY(), wz - r.spec().originZ());
                    }
                }
            }
        } catch (Throwable ignored) {
            // best effort
        }
        return false;
    }

    /**
     * Called for a player break event (BlockEvent.BreakEvent / BreakBlockEvent): the player is known
     * and the world still holds the old block, so old/new passability are both known. Feeds the
     * shared PlatformPerfTracker ("perf track &lt;player&gt; &amp;&amp; perf on").
     */
    public void trackBreakEvent(String player, int wx, int wy, int wz) {
        PlatformService svc = platform;
        if (svc == null || player == null || player.isEmpty()) {
            return;
        }
        try {
            boolean oldPassable = worldPassable(wx, wy, wz);
            svc.trackBreak(player, WORLD, wx, wy, wz, oldPassable, true);
        } catch (Throwable ignored) {
            // perf must never affect gameplay
        }
    }

    /**
     * Called for an entity/player place event (BlockEvent.EntityPlaceEvent). The new block may
     * already be in the world; the replaced classification is not available at this point and is
     * approximated as the opposite of the placed one for the tracker's from/to display.
     */
    public void trackPlaceEvent(String player, int wx, int wy, int wz) {
        PlatformService svc = platform;
        if (svc == null || player == null || player.isEmpty()) {
            return;
        }
        try {
            boolean nowPassable = worldPassable(wx, wy, wz);
            svc.trackPlace(player, WORLD, wx, wy, wz, nowPassable, !nowPassable);
        } catch (Throwable ignored) {
            // perf must never affect gameplay
        }
    }

    /**
     * Headless/diagnostic hook: NeighborNotifyEvent has no acting player. When an admin explicitly
     * tracks the pseudo-player {@code server} ({@code /starbeam perf track server; /starbeam perf on}),
     * console/command-driven edits are recorded as generic NOTIFY edits so performance can be
     * measured without a player online. It is a no-op for every other target (the default).
     */
    public void trackServerNotify(int wx, int wy, int wz) {
        PlatformService svc = platform;
        if (svc == null) {
            return;
        }
        try {
            var pt = svc.perf();
            if (pt == null || !pt.enabled() || !"server".equalsIgnoreCase(pt.target())) {
                return;
            }
            boolean passable = worldPassable(wx, wy, wz);
            svc.trackEdit("NOTIFY", "server", WORLD, wx, wy, wz, passable, passable);
        } catch (Throwable ignored) {
            // perf must never affect gameplay
        }
    }

    /** Renders one marker particle through the world view covering (wx,wy,wz), if the version supports it. */
    public boolean particle(int wx, int wy, int wz, boolean ghost) {
        PlatformService svc = platform;
        if (svc == null) {
            return false;
        }
        try {
            for (PlatformRegion r : svc.regions()) {
                if (r != null && r.isLoaded() && r.spec() != null && r.spec().containsWorld(wx, wy, wz)) {
                    PlatformWorld w = r.world();
                    if (w instanceof NeoForgeParticles p) {
                        p.particleWorld(wx, wy, wz, ghost);
                        return true;
                    }
                    return false;
                }
            }
        } catch (Throwable t) {
            LOG.debug("[starbeam] particle failed: {}", t.toString());
        }
        return false;
    }

    public String pollingSummary() {
        return "polls=" + pollCount + " pollCells=" + pollCells + " pollChanges=" + pollChanges
                + " lastPollMs=" + (lastPollNanos / 1_000_000.0) + " pollIntervalTicks="
                + (config == null ? 0 : config.pollIntervalTicks);
    }

    // ------------------------------------------------------------------
    // Diagnostics used by -Dstarbeam.selfTest=true
    // ------------------------------------------------------------------

    private static void logSelfTest(String when, PlatformService svc) {
        try {
            List<PlatformRegion> regions = svc.regions();
            int loaded = 0;
            for (PlatformRegion r : regions) {
                if (r != null && r.isLoaded()) {
                    loaded++;
                }
            }
            LOG.info("[starbeam] selfTest {}: regions={} loaded={} takeover={} summary={}",
                    when, regions.size(), loaded, svc.isTakeoverMode(), svc.regionSummaryLine());
            RegionSpec target = null;
            for (PlatformRegion r : regions) {
                if (r != null && r.spec() != null && (target == null || r.isLoaded())) {
                    target = r.spec();
                    if (r.isLoaded()) {
                        break;
                    }
                }
            }
            if (target == null) {
                LOG.warn("[starbeam] selfTest {}: no region configured", when);
                return;
            }
            int cx = target.originX() + target.sizeX() / 2;
            int cy = target.originY() + target.sizeY() / 2;
            int cz = target.originZ() + target.sizeZ() / 2;
            PlatformQueryResult r = svc.query(WORLD, cx, cy, cz);
            List<PlatformGroupInfo> groups = svc.groups();
            LOG.info("[starbeam] selfTest {}: region={} center(world)=({},{},{}) verdict={} reason={} a={} barrier={} "
                            + "allSixHit={} groupId={} groupSize={} groups={}",
                    when, target.id(), cx, cy, cz, r.verdict(), r.reason(), r.a(), r.barrier(), r.allSixHit(),
                    r.groupId(), r.groupSize(), groups.size());
        } catch (Throwable t) {
            LOG.warn("[starbeam] selfTest failed ({}): {}", when, t.toString());
        }
    }

    // ------------------------------------------------------------------
    // Pre-start API view: stable, never-null, UNAVAILABLE(NOT_STARTED)
    // ------------------------------------------------------------------

    private final class NotStartedApi implements StarbeamPlatformAPI {
        private RegionSpec spec() {
            try {
                return defaultSpec();
            } catch (Throwable t) {
                return null;
            }
        }

        @Override
        public PlatformQueryResult query(int x, int y, int z) {
            return unavailable();
        }

        @Override
        public PlatformQueryResult awaitCurrent(int x, int y, int z, long timeoutMs) {
            return unavailable();
        }

        @Override
        public List<PlatformGroupInfo> groups() {
            return List.of();
        }

        @Override
        public void notifyBlockChanged(int x, int y, int z) {
            // before start there is no world-coordinate mapping to apply; no-op
        }

        @Override
        public void notifyBlocksChanged(Collection<int[]> positions) {
            // no-op before start
        }

        @Override
        public void registerBlockStateOracle(BlockStateOracle oracle) {
            INSTANCE.registerOracle(oracle, false, 0);
        }

        @Override
        public void registerBlockStateOracle(BlockStateOracle oracle, int priority) {
            INSTANCE.registerOracle(oracle, true, priority);
        }

        @Override
        public boolean unregisterBlockStateOracle(BlockStateOracle oracle) {
            return INSTANCE.unregisterOracle(oracle);
        }

        @Override
        public List<BlockStateOracle> blockStateOracles() {
            return INSTANCE.oraclesInOrder();
        }

        @Override
        public boolean isTakeoverMode() {
            return INSTANCE.isTakeoverMode();
        }

        @Override
        public void requestResync() {
            // no-op before start
        }

        @Override
        public long revision() {
            return -1L;
        }

        @Override
        public long epoch() {
            return 0L;
        }

        @Override
        public String status() {
            return "NOT_STARTED";
        }

        @Override
        public String stats() {
            RegionSpec s = spec();
            return "NOT_STARTED region=" + (s == null ? "-" : s.id());
        }

        @Override
        public boolean isQuiescent() {
            return false;
        }

        @Override
        public String regionId() {
            RegionSpec s = spec();
            return s == null ? "-" : s.id();
        }

        @Override
        public String worldName() {
            return WORLD;
        }

        @Override
        public int sizeX() {
            RegionSpec s = spec();
            return s == null ? 0 : s.sizeX();
        }

        @Override
        public int sizeY() {
            RegionSpec s = spec();
            return s == null ? 0 : s.sizeY();
        }

        @Override
        public int sizeZ() {
            RegionSpec s = spec();
            return s == null ? 0 : s.sizeZ();
        }

        @Override
        public int pendingCount() {
            return 0;
        }

        private PlatformQueryResult unavailable() {
            return new PlatformQueryResult(PlatformVerdict.UNAVAILABLE, "NOT_STARTED",
                    -1L, 0L, -1L, 0L, -1, 0, false, false, 0, false, new int[0]);
        }
    }

    /** Oracle registration entry kept before the PlatformService exists. */
    private static final class OracleEntry {
        final BlockStateOracle oracle;
        int priority;

        OracleEntry(BlockStateOracle oracle, int priority) {
            this.oracle = oracle;
            this.priority = priority;
        }
    }
}
