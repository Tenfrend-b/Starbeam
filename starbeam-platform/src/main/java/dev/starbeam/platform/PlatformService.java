package dev.starbeam.platform;

import dev.starbeam.engine.BinaryStarMap;
import dev.starbeam.engine.SealEngine;
import dev.starbeam.platform.api.BlockClassification;
import dev.starbeam.platform.api.BlockKinds;
import dev.starbeam.platform.api.BlockStateOracle;
import dev.starbeam.platform.api.PlatformGroupInfo;
import dev.starbeam.platform.api.PlatformQueryResult;
import dev.starbeam.platform.api.PlatformVerdict;
import dev.starbeam.platform.api.PlatformWorld;
import dev.starbeam.platform.api.StarbeamPlatformAPI;
import dev.starbeam.platform.audit.GlassHouseAudit;
import dev.starbeam.platform.audit.VisualizationData;
import dev.starbeam.platform.audit.VisualizationSink;
import dev.starbeam.platform.command.PlatformCommandService;
import dev.starbeam.platform.command.PlatformCommandSource;
import dev.starbeam.platform.event.PlatformEventBridge;
import dev.starbeam.platform.i18n.PlatformMessages;
import dev.starbeam.platform.oracle.DemoBarrierOracle;
import dev.starbeam.platform.perf.PlatformPerfTracker;

import java.io.IOException;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Collection;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.ConcurrentHashMap;
import java.util.function.Consumer;

/**
 * Loader-neutral, multi-region Starbeam 1.1 service layer: the shared equivalent of Paper's
 * {@code StarbeamService} + {@code StarbeamListener} + archive/audit/perf/command/i18n business
 * logic. Platform adapters keep only the platform-specific parts: world access/writes
 * ({@link PlatformWorld}/{@link dev.starbeam.platform.api.PlatformWorldEditor}), event forwarding,
 * the server tick, command sender glue, particles ({@link VisualizationSink}) and config parsing.
 *
 * <h2>Model</h2>
 * <ul>
 *   <li>A <b>region</b> ({@link PlatformRegion}) is one {@link RegionSpec} binding (host world + box).
 *       Bindings exist while unloaded; loading creates the embedded {@link PlatformHost} (fast
 *       snapshot cold load, else world/oracle scan + engine + runtime worker). Saving and unloading
 *       are separate: {@link #saveRegion(String)}/{@link #saveAllRegions()} dual-write the fast
 *       snapshot pair ({@code .sbsnap} + gzip {@code .sbsnap.gz}) without releasing the region;
 *       {@link #unloadRegion(String)} is a pure unload that writes nothing;
 *       {@link #saveAndUnloadRegion(String)} keeps the old save-then-unload behaviour. All
 *       bindings of a world must be disjoint; {@link #addRegion}/{@link #createRegion} reject overlaps.</li>
 *   <li>All public service coordinates are <b>host world coordinates plus a world name</b>
 *       ({@link #query(String, int, int, int)}, {@link #notifyBlockChanged(String, int, int, int)}, ...).
 *       The service routes to the covering region and converts to region-local coordinates.
 *       {@link #api(String)} returns a {@link dev.starbeam.platform.api.StarbeamPlatformAPI} view that
 *       accepts world coordinates and routes across regions; {@link PlatformRegion#api()} is the
 *       region-local view.</li>
 *   <li>World event notifications enter a per-world {@link PlatformEventBridge} (coalescing,
 *       quiescence split, retry/backoff, slow-window warning — the shared {@code starbeam-bridge}
 *       primitives Paper uses). A flush only hands runnable (quiescent-region) positions to host
 *       pending sets; hosts keep them until their batch applies and reject stale diffs. Backlogged
 *       regions leave positions pending; unloaded/terminally failed regions drop them (their next
 *       load rescans the world).</li>
 *   <li>Takeover oracles are manager-level: {@link #registerBlockStateOracle} applies to every loaded
 *       region (each rescans on its next tick; queries PENDING until then) and to future regions at
 *       load time. Unregister/clear re-scans with the remaining oracles/world defaults.</li>
 *   <li>Persistence lives under {@code <dataDirectory>/regions/<id>/}: the fast cold-load snapshot
 *       pair {@code starmap/domain.sbsnap} (hot, map + A/group/block layout) and
 *       {@code starmap/domain.sbsnap.gz} (gzip archive), written non-destructively under one pause
 *       window by {@code saveRegion}/{@code saveFastSnapshotDual} and tried in that order by every
 *       load (gzip load materializes the hot file); the group archive v2 ({@code latest.tsv} +
 *       {@code groups-rev<rev>.tsv}) and {@code starmap/domain.sbm} (.sbm v2) remain compatible.</li>
 *   <li>{@link #commands()} is the shared admin command model ({@code status/groups/at/set/break/build/
 *       selftest/audit/auditdeep/save/archivecheck/archiveload/sbm-save/sbm-verify/sbm-load/sbm-info/
 *       regions/region/oracle/perf/glass/viz/api/runtime/bench/reload/help}); adapters
 *       only register the root command and forward to it.</li>
 * </ul>
 *
 * <h2>Threading</h2>
 * {@link #tick()}, {@link #flushNow(long)}, commands, region load/unload and archive/audit/edit
 * operations are meant to run on the server/tick thread. {@link #notifyBlockChanged} and
 * {@link #notifyBlocksChanged} are thread-safe (they only enqueue into the bridge and never read the
 * world). {@link #query}, {@link #groups}, {@link #api(String)} views and oracle registration are
 * thread-safe. {@link #close()} is idempotent.
 */
public final class PlatformService implements AutoCloseable {
    /** One manager-level takeover oracle registration. */
    public static final class OracleEntry {
        public final BlockStateOracle oracle;
        public final int priority;

        OracleEntry(BlockStateOracle oracle, int priority) {
            this.oracle = oracle;
            this.priority = priority;
        }
    }

    private final PlatformServiceConfig cfg;
    private final Consumer<String> log;
    private final PlatformPerfTracker perf;
    private final PlatformCommandService commands;
    private final Map<String, PlatformRegion> regions = new LinkedHashMap<>();
    private final ConcurrentHashMap<String, PlatformEventBridge> bridges = new ConcurrentHashMap<>();
    private final List<OracleEntry> oracleEntries = new ArrayList<>();
    private volatile List<BlockStateOracle> orderedOracles = List.of();
    private volatile boolean takeoverActive;
    private long oracleSeq;
    private PlatformWorldFactory worldFactory;
    private String primaryId;
    private boolean initialized;
    private boolean closed;
    private volatile VisualizationSink visualizationSink;
    private volatile boolean demoOracleActive;
    private volatile SealEngine.BatchResult lastResult;
    private volatile String lastBuild = "-";
    private volatile long lastBatchAtMillis;
    private final Object bridgeTiming = new Object();

    public PlatformService(PlatformServiceConfig config) {
        if (config == null) {
            throw new IllegalArgumentException("config");
        }
        this.cfg = config;
        this.log = config.logger();
        PlatformMessages.init(config.language(), config.dataDirectory(), config.logger());
        this.perf = new PlatformPerfTracker(config);
        this.commands = new PlatformCommandService(this);
    }

    public PlatformService(PlatformServiceConfig config, PlatformWorldFactory factory) {
        this(config);
        this.worldFactory = factory;
    }

    public PlatformServiceConfig config() {
        return cfg;
    }

    public PlatformPerfTracker perf() {
        return perf;
    }

    public PlatformCommandService commands() {
        return commands;
    }

    public void setVisualizationSink(VisualizationSink sink) {
        this.visualizationSink = sink;
    }

    public VisualizationSink visualizationSink() {
        return visualizationSink;
    }

    public void setWorldFactory(PlatformWorldFactory factory) {
        synchronized (this) {
            this.worldFactory = factory;
        }
    }

    public PlatformWorldFactory worldFactory() {
        synchronized (this) {
            return worldFactory;
        }
    }

    public void log(String line) {
        try {
            log.accept(line);
        } catch (Throwable ignored) {
        }
    }

    // ------------------------------------------------------------------
    // bindings: add / init / load / unload / create / remove
    // ------------------------------------------------------------------

    /**
     * Registers a region binding whose world view will be obtained from the
     * {@link PlatformWorldFactory} on load. The id is sanitised; duplicate ids and overlapping boxes
     * in the same world are rejected with {@link IllegalArgumentException}.
     */
    public PlatformRegion addRegion(RegionSpec spec) {
        return addRegionInternal(spec, null);
    }

    /**
     * Registers a region binding with a prebuilt world view (for fixed single-region adapters). The
     * world is used on every load; it is not released to a factory.
     */
    public PlatformRegion addRegion(RegionSpec spec, PlatformWorld world) {
        if (world == null) {
            throw new IllegalArgumentException("world");
        }
        if (world.sizeX() != spec.sizeX() || world.sizeY() != spec.sizeY() || world.sizeZ() != spec.sizeZ()) {
            throw new IllegalArgumentException("world extents " + world.sizeX() + "x" + world.sizeY() + "x"
                    + world.sizeZ() + " do not match region " + spec.id() + " " + spec.sizeX() + "x"
                    + spec.sizeY() + "x" + spec.sizeZ());
        }
        return addRegionInternal(spec, world);
    }

    private synchronized PlatformRegion addRegionInternal(RegionSpec spec, PlatformWorld prebuilt) {
        if (spec == null) {
            throw new IllegalArgumentException("spec");
        }
        if (closed) {
            throw new IllegalStateException("PlatformService is closed");
        }
        String id = RegionSpec.sanitizeId(spec.id());
        if (regions.containsKey(id)) {
            throw new IllegalArgumentException("region already exists: " + id);
        }
        for (PlatformRegion other : regions.values()) {
            if (other.spec().overlaps(spec)) {
                throw new IllegalArgumentException("region " + id + " overlaps " + other.id() + ": "
                        + spec.boundsString() + " vs " + other.spec().boundsString());
            }
        }
        PlatformRegion r = new PlatformRegion(this, spec, prebuilt, false);
        regions.put(id, r);
        if (primaryId == null) {
            primaryId = id;
        }
        return r;
    }

    /**
     * Initialises the service: validates that bindings are ready and loads every region selected by
     * {@code preload} or {@code preloadOwners}. Idempotent. Returns true (bindings are consistent);
     * individual region load failures are logged and the region stays registered/unloaded.
     */
    public synchronized boolean init() {
        if (closed) {
            throw new IllegalStateException("PlatformService is closed");
        }
        if (initialized) {
            return true;
        }
        initialized = true;
        int preloaded = 0;
        for (PlatformRegion r : new ArrayList<>(regions.values())) {
            boolean ownerPreload = r.spec().owner() != null && cfg.preloadOwners().stream()
                    .anyMatch(u -> u.equalsIgnoreCase(r.spec().owner()));
            if (cfg.preload() || ownerPreload) {
                if (loadInternal(r)) {
                    preloaded++;
                }
            }
        }
        log.accept("Starbeam platform service initialised: mode=" + mode() + " regions=" + regions.size()
                + " loaded=" + loadedCount() + " preload=" + cfg.preload() + " data=" + cfg.dataDirectory());
        return true;
    }

    private boolean loadInternal(PlatformRegion r) {
        if (r.isLoaded()) {
            return true;
        }
        PlatformWorld w = r.world();
        boolean fromFactory = false;
        if (w == null) {
            PlatformWorldFactory f = worldFactory;
            if (f == null) {
                r.markLastError("no PlatformWorldFactory registered; cannot load " + r.id());
                return false;
            }
            try {
                w = f.create(r.spec());
            } catch (Throwable t) {
                r.markLastError("world factory threw: " + t);
                w = null;
            }
            if (w == null) {
                return false;
            }
            fromFactory = true;
            if (w.sizeX() != r.spec().sizeX() || w.sizeY() != r.spec().sizeY() || w.sizeZ() != r.spec().sizeZ()) {
                r.markLastError("factory world extents do not match region " + r.id());
                try {
                    f.release(w);
                } catch (Throwable ignored) {
                }
                return false;
            }
        }
        long t0 = System.nanoTime();
        boolean ok = r.loadWith(w, fromFactory);
        if (!ok) {
            if (fromFactory && worldFactory != null) {
                try {
                    worldFactory.release(w);
                } catch (Throwable ignored) {
                }
            }
            log.accept("Region " + r.id() + " load failed: " + r.lastError());
            return false;
        }
        long ms = (System.nanoTime() - t0) / 1_000_000L;
        log.accept("Region " + r.id() + " loaded: " + r.spec().boundsString() + " initMs=" + ms + " "
                + r.statusLine());
        wakeSyncBridge();
        return true;
    }

    /** Loads a region binding (scan through oracles/world default, start runtime). Server thread. */
    public String loadRegion(String id) {
        PlatformRegion r;
        synchronized (this) {
            r = regionByIdLocked(id);
        }
        if (r == null) {
            return PlatformMessages.tr("region.load.no_such", id);
        }
        if (r.isLoaded()) {
            return PlatformMessages.tr("region.load.already", r.id(), r.statusLine());
        }
        long t0 = System.nanoTime();
        boolean ok;
        synchronized (this) {
            if (r.isLoaded()) {
                return PlatformMessages.tr("region.load.already", r.id(), r.statusLine());
            }
            ok = loadInternal(r);
        }
        if (!ok) {
            return PlatformMessages.tr("region.load.failed", r.id()) + (r.lastError() == null ? "" : ": " + r.lastError());
        }
        long ms = (System.nanoTime() - t0) / 1_000_000L;
        return PlatformMessages.tr("region.load.done", r.id(), ms, r.statusLine());
    }

    /**
     * Pure unload: closes the runtime and releases the engine/map/worker and a factory-owned world
     * <b>without</b> saving archives or a fast snapshot. Use {@link #saveRegion(String)} (which keeps
     * the region loaded) before this call if the current state should be persisted, or
     * {@link #saveAndUnloadRegion(String)} for the old save-then-unload behaviour.
     */
    public String unloadRegion(String id) {
        PlatformRegion r;
        PlatformWorld oldWorld = null;
        boolean fromFactory;
        synchronized (this) {
            r = regionByIdLocked(id);
            if (r == null) {
                return PlatformMessages.tr("region.remove.no_such", id);
            }
            if (!r.isLoaded()) {
                return PlatformMessages.tr("region.unload.not_loaded", r.id());
            }
            oldWorld = r.world();
            fromFactory = r.hasFactoryWorld();
            r.unloadInternal(false);
        }
        if (fromFactory && oldWorld != null) {
            PlatformWorldFactory f = worldFactory;
            if (f != null) {
                try {
                    f.release(oldWorld);
                } catch (Throwable t) {
                    log("World factory release warning for region " + r.id() + ": " + t);
                }
            }
        }
        wakeSyncBridge();
        log.accept("Region " + r.id() + " unloaded (pure unload, no archive/snapshot written; map/engine/runtime released)");
        return PlatformMessages.tr("region.unload.done", r.id(), "");
    }

    /**
     * Save-only API (player logout / graceful handoff): dual-saves the region's fast snapshot pair
     * ({@code starmap/domain.sbsnap} + gzip {@code starmap/domain.sbsnap.gz}) from the current
     * published engine under one pause window, without unloading it. The runtime is paused only
     * while the snapshot is written; the region stays loaded and queries/edits continue afterwards.
     * Nothing is flushed implicitly: call {@link #flushNow(long)} first when pending notifications
     * should be included.
     *
     * @return the dual fast snapshot diagnostic line, or a message when the region is unknown/not loaded
     * @throws IOException when the snapshot write fails (both old files stay intact; region remains loaded)
     */
    public String saveRegion(String id) throws IOException {
        PlatformRegion r = region(id);
        if (r == null) {
            return PlatformMessages.tr("region.load.no_such", id);
        }
        if (!r.isLoaded()) {
            return PlatformMessages.tr("region.not_loaded_id", r.id());
        }
        return "[" + r.id() + "] " + r.saveFastSnapshotDual();
    }

    /** Explicit alias of {@link #saveRegion(String)} (dual hot + gzip fast snapshot save). */
    public String saveRegionDual(String id) throws IOException {
        return saveRegion(id);
    }

    /**
     * Dual-saves every loaded region's fast snapshot pair without unloading any of them. Each
     * region is attempted; failures are collected and rethrown as one {@link IOException} after all
     * regions have been tried (the regions stay loaded and their previously saved pairs stay intact).
     */
    public String saveAllRegions() throws IOException {
        List<PlatformRegion> all = regionsSnapshot();
        List<PlatformRegion> targets = new ArrayList<>();
        for (PlatformRegion r : all) {
            if (r.isLoaded()) {
                targets.add(r);
            }
        }
        if (targets.isEmpty()) {
            return PlatformMessages.tr("region.save.no_loaded");
        }
        StringBuilder sb = new StringBuilder();
        IOException first = null;
        for (PlatformRegion r : targets) {
            if (sb.length() > 0) {
                sb.append('\n');
            }
            try {
                sb.append('[').append(r.id()).append("] ").append(r.saveFastSnapshotDual());
            } catch (IOException e) {
                if (first == null) {
                    first = e;
                }
                sb.append('[').append(r.id()).append("] FAILED: ").append(e);
                log("Region " + r.id() + " fast snapshot save failed: " + e);
            }
        }
        if (first != null) {
            throw new IOException(sb.toString(), first);
        }
        return sb.toString();
    }

    /** Explicit alias of {@link #saveAllRegions()} (dual hot + gzip fast snapshot save). */
    public String saveAllRegionsDual() throws IOException {
        return saveAllRegions();
    }

    /**
     * Legacy-compatible save+unload: first dual-writes the fast snapshots (best effort), then saves the
     * {@code .sbm} and group archive when {@code archiveEnabled}, closes the runtime and releases a
     * factory-owned world. Prefer {@link #saveRegion(String)} followed by a pure
     * {@link #unloadRegion(String)} when the caller wants explicit control of each phase.
     */
    public String saveAndUnloadRegion(String id) {
        PlatformRegion r;
        PlatformWorld oldWorld = null;
        boolean fromFactory;
        String fastNote;
        synchronized (this) {
            r = regionByIdLocked(id);
            if (r == null) {
                return PlatformMessages.tr("region.remove.no_such", id);
            }
            if (!r.isLoaded()) {
                return PlatformMessages.tr("region.unload.not_loaded", r.id());
            }
        }
        try {
            fastNote = r.saveFastSnapshotDual();
        } catch (Throwable t) {
            fastNote = "fast snapshot save warning: " + t;
            r.markLastError(fastNote);
            log("Region " + r.id() + " " + fastNote);
        }
        synchronized (this) {
            oldWorld = r.world();
            fromFactory = r.hasFactoryWorld();
            r.unloadInternal(cfg.archiveEnabled());
        }
        if (fromFactory && oldWorld != null) {
            PlatformWorldFactory f = worldFactory;
            if (f != null) {
                try {
                    f.release(oldWorld);
                } catch (Throwable t) {
                    log("World factory release warning for region " + r.id() + ": " + t);
                }
            }
        }
        wakeSyncBridge();
        log.accept("Region " + r.id() + " saved and unloaded (" + fastNote + ")");
        return PlatformMessages.tr("region.unload.done", r.id(), " (saved)");
    }

    /**
     * Rebuilds a region baseline: loaded regions rescan the world synchronously under a new epoch
     * (pending notifications are kept and diffed afterwards); unloaded regions are loaded.
     */
    public String reloadRegion(String id) {
        PlatformRegion r;
        synchronized (this) {
            r = regionByIdLocked(id);
        }
        if (r == null) {
            return PlatformMessages.tr("region.reload.no_such", id);
        }
        if (!r.isLoaded()) {
            return loadRegion(r.id());
        }
        boolean ok = r.host().resyncNow();
        if (ok) {
            r.setLastBuild(r.host().lastBuild());
            wakeSyncBridge();
            return PlatformMessages.tr("region.reload.done", r.id(), r.statusLine());
        }
        return PlatformMessages.tr("region.could_not_load", r.id()) + ": " + r.host().lastFailure();
    }

    /** Rescans every loaded region's baseline (the {@code /starbeam reload} action). */
    public String rebuildBaseline() {
        int ok = 0;
        int failed = 0;
        List<PlatformRegion> snapshot = regionsSnapshot();
        for (PlatformRegion r : snapshot) {
            if (!r.isLoaded()) {
                continue;
            }
            if (r.host().resyncNow()) {
                r.setLastBuild(r.host().lastBuild());
                ok++;
            } else {
                failed++;
            }
        }
        wakeSyncBridge();
        return "reloaded regions=" + ok + (failed > 0 ? " failed=" + failed : "") + " | " + statusLine();
    }

    public String unloadAllRegions() {
        List<String> ids = new ArrayList<>();
        synchronized (this) {
            ids.addAll(regions.keySet());
        }
        int n = 0;
        for (String id : ids) {
            PlatformRegion r = region(id);
            if (r != null && r.isLoaded()) {
                unloadRegion(id);
                n++;
            }
        }
        return PlatformMessages.tr("region.unloadall.done", n);
    }

    /**
     * Adds an explicit in-memory region binding (admin command / dynamic API). The binding is not
     * loaded; use {@code region load <id>}. The world is taken from {@code worldName} (or the
     * configured default world). Overlaps are rejected with a message (no server shutdown).
     */
    public String createRegion(String worldName, String id, int ox, int oy, int oz, int sx, int sy, int sz,
                               String owner) {
        String rid = RegionSpec.sanitizeId(id);
        synchronized (this) {
            if (regions.containsKey(rid)) {
                return PlatformMessages.tr("region.create.exists", id);
            }
            try {
                RegionSpec spec = RegionSpec.builder(rid)
                        .world(worldName == null || worldName.isBlank() ? cfg.defaultWorld() : worldName)
                        .origin(ox, oy, oz).size(sx, sy, sz).owner(owner).build();
                addRegionInternal(spec, null);
                log.accept("Region binding created: " + spec.id() + " " + spec.boundsString());
                return PlatformMessages.tr("region.create.done", spec.id(), spec.boundsString(), spec.id());
            } catch (IllegalArgumentException e) {
                return PlatformMessages.tr("region.create.failed", rid, e.getMessage());
            }
        }
    }

    public String removeRegion(String id) {
        PlatformRegion r;
        synchronized (this) {
            r = regionByIdLocked(id);
        }
        if (r == null) {
            return PlatformMessages.tr("region.remove.no_such", id);
        }
        if (r.isLoaded()) {
            unloadRegion(r.id());
        }
        synchronized (this) {
            regions.remove(r.id());
            if (r.id().equals(primaryId)) {
                primaryId = regions.isEmpty() ? null : regions.keySet().iterator().next();
            }
        }
        return PlatformMessages.tr("region.remove.done", r.id());
    }

    // ------------------------------------------------------------------
    // lookups / routing (world coordinates)
    // ------------------------------------------------------------------

    public synchronized List<PlatformRegion> regions() {
        return new ArrayList<>(regions.values());
    }

    private List<PlatformRegion> regionsSnapshot() {
        synchronized (this) {
            return new ArrayList<>(regions.values());
        }
    }

    public synchronized PlatformRegion region(String id) {
        return regionByIdLocked(id);
    }

    private PlatformRegion regionByIdLocked(String id) {
        if (id == null) {
            return null;
        }
        PlatformRegion r = regions.get(id);
        if (r != null) {
            return r;
        }
        return regions.get(RegionSpec.sanitizeId(id));
    }

    public synchronized PlatformRegion primaryRegion() {
        if (primaryId != null) {
            PlatformRegion r = regions.get(primaryId);
            if (r != null) {
                return r;
            }
        }
        return regions.isEmpty() ? null : regions.values().iterator().next();
    }

    /** Region whose box covers a world position, or null. */
    public PlatformRegion regionAt(String world, int wx, int wy, int wz) {
        if (world == null) {
            return null;
        }
        synchronized (this) {
            for (PlatformRegion r : regions.values()) {
                if (r.spec().world().equals(world) && r.spec().containsWorld(wx, wy, wz)) {
                    return r;
                }
            }
        }
        return null;
    }

    public boolean covers(String world, int wx, int wy, int wz) {
        return regionAt(world, wx, wy, wz) != null;
    }

    /** Regions of one world in binding order. */
    public synchronized List<PlatformRegion> regionsInWorld(String world) {
        List<PlatformRegion> out = new ArrayList<>();
        for (PlatformRegion r : regions.values()) {
            if (world == null || r.spec().world().equals(world)) {
                out.add(r);
            }
        }
        return out;
    }

    public synchronized List<PlatformRegion> regionsOwnedBy(String owner) {
        List<PlatformRegion> out = new ArrayList<>();
        if (owner == null) {
            return out;
        }
        for (PlatformRegion r : regions.values()) {
            if (r.spec().owner() != null && r.spec().owner().equalsIgnoreCase(owner)) {
                out.add(r);
            }
        }
        return out;
    }

    /** "single" when at most one binding, else "multi". */
    public synchronized String mode() {
        return regions.size() <= 1 ? "single" : "multi";
    }

    public synchronized int loadedCount() {
        int n = 0;
        for (PlatformRegion r : regions.values()) {
            if (r.isLoaded()) {
                n++;
            }
        }
        return n;
    }

    /** The region covering the source position, else the source world's first loaded/primary region. */
    public PlatformRegion regionForSource(PlatformCommandSource source) {
        if (source != null) {
            PlatformRegion r = regionAt(source.worldName(), source.x(), source.y(), source.z());
            if (r != null) {
                return r;
            }
        }
        return primaryRegion();
    }

    /** Region whose test centre is used for {@code build}/{@code selftest} in a world. */
    public PlatformRegion testRegion(String world) {
        List<PlatformRegion> inWorld = regionsInWorld(world);
        if (inWorld.isEmpty()) {
            return primaryRegion();
        }
        for (PlatformRegion r : inWorld) {
            if (r.spec().containsWorld(r.spec().testX(), r.spec().testY(), r.spec().testZ())) {
                return r;
            }
        }
        return inWorld.get(0);
    }

    public PlatformRegion activeRegion() {
        PlatformRegion p = primaryRegion();
        if (p != null && p.isLoaded()) {
            return p;
        }
        for (PlatformRegion r : regionsSnapshot()) {
            if (r.isLoaded()) {
                return r;
            }
        }
        return p;
    }

    // ------------------------------------------------------------------
    // event bridge: notifications, tick, flush, coalescing diagnostics
    // ------------------------------------------------------------------

    private PlatformEventBridge bridgeFor(String world) {
        PlatformEventBridge b = bridges.get(world);
        if (b != null) {
            return b;
        }
        synchronized (bridges) {
            b = bridges.get(world);
            if (b == null) {
                b = new PlatformEventBridge(world, new BridgeSink(world), cfg.coalesceWindowMs());
                bridges.put(world, b);
            }
        }
        return b;
    }

    public Collection<PlatformEventBridge> bridges() {
        return bridges.values();
    }

    /**
     * Event-style notification in world coordinates. Records the position in the per-world
     * coalescing bridge when a region binding covers it; never reads the world. Thread-safe; may be
     * called before {@link #init()} or while a region is unloaded (the position is kept until the
     * next flush, where unloaded positions are dropped because loading rescans the world).
     *
     * @return true when a configured region covers the position (it was enqueued)
     */
    public boolean notifyBlockChanged(String world, int wx, int wy, int wz) {
        if (world == null || regionAt(world, wx, wy, wz) == null) {
            return false;
        }
        bridgeFor(world).enqueueWorldLocations(List.of(new int[]{wx, wy, wz}));
        return true;
    }

    /** Batch form of {@link #notifyBlockChanged}; each entry is {@code {worldX, worldY, worldZ}}. */
    public int notifyBlocksChanged(String world, Collection<int[]> worldPositions) {
        if (world == null || worldPositions == null || worldPositions.isEmpty()) {
            return 0;
        }
        List<int[]> covered = new ArrayList<>(worldPositions.size());
        for (int[] p : worldPositions) {
            if (p == null || p.length < 3) {
                continue;
            }
            if (regionAt(world, p[0], p[1], p[2]) != null) {
                covered.add(new int[]{p[0], p[1], p[2]});
            }
        }
        if (covered.isEmpty()) {
            return 0;
        }
        bridgeFor(world).enqueueWorldLocations(covered);
        return covered.size();
    }

    /** Alias of {@link #notifyBlocksChanged} (Paper's queueWorldSync naming). */
    public int queueWorldSync(String world, List<int[]> worldPositions) {
        return notifyBlocksChanged(world, worldPositions);
    }

    /**
     * One service tick (server thread): (1) runs at most one due event-bridge flush per world,
     * (2) ticks every loaded region host (rescan/submit/finalize), (3) completes performance records
     * for worlds that are quiescent again. Non-blocking with respect to runtime batch application.
     */
    public void tick() {
        if (closed) {
            return;
        }
        for (PlatformEventBridge b : bridges.values()) {
            long t0 = System.nanoTime();
            boolean ran;
            try {
                ran = b.tick();
            } catch (Throwable t) {
                log("Event bridge tick failed for world " + b.worldName() + ": " + t);
                ran = false;
            }
            if (ran) {
                perf.endSync(b.worldName(), System.nanoTime() - t0);
            }
        }
        List<PlatformRegion> snapshot = regionsSnapshot();
        for (PlatformRegion r : snapshot) {
            PlatformHost h = r.host();
            if (h == null) {
                continue;
            }
            try {
                h.tick();
            } catch (Throwable t) {
                log("Region " + r.id() + " tick failed (stays pending, retried next tick): " + t);
            }
        }
        completePerf(snapshot);
    }

    private void completePerf(List<PlatformRegion> snapshot) {
        if (!perf.enabled()) {
            perf.completeApply(null, 0, 0, 0, 0, false); // still reaps stale diagnostics records
            return;
        }
        Map<String, List<PlatformRegion>> byWorld = new LinkedHashMap<>();
        for (PlatformRegion r : snapshot) {
            if (r.isLoaded()) {
                byWorld.computeIfAbsent(r.spec().world(), k -> new ArrayList<>()).add(r);
            }
        }
        for (Map.Entry<String, List<PlatformRegion>> e : byWorld.entrySet()) {
            boolean allQuiet = true;
            long engineNanos = 0L;
            int toggles = 0;
            int a = 0;
            int groups = 0;
            boolean fallback = false;
            for (PlatformRegion r : e.getValue()) {
                if (!r.isQuiescent()) {
                    allQuiet = false;
                }
                SealEngine.BatchResult br = r.host() == null ? null : r.host().lastBatchResult();
                if (br != null) {
                    engineNanos += Math.max(0L, br.nanos);
                    toggles += br.actualToggles;
                    a += br.aAfter;
                    groups += br.groupsAfter;
                    fallback |= br.fallbackReason != null;
                }
            }
            if (allQuiet) {
                perf.completeApply(e.getKey(), engineNanos, toggles, a, groups, fallback);
            }
        }
    }

    /**
     * Blocking helper for tests/commands: drives {@link #tick()} until every loaded region is
     * quiescent and every event bridge is empty (or no loaded region remains and pending positions
     * were dropped), or the timeout expires. Do not call from the server tick thread with pending work.
     */
    public boolean flushNow() {
        return flushNow(5000L);
    }

    public boolean flushNow(long timeoutMs) {
        long deadline = System.nanoTime() + Math.max(1L, timeoutMs) * 1_000_000L;
        int spins = 0;
        while (true) {
            tick();
            if (isAllIdle()) {
                return true;
            }
            long remaining = deadline - System.nanoTime();
            if (remaining <= 0L) {
                return false;
            }
            if (spins++ < 64) {
                Thread.onSpinWait();
            } else {
                try {
                    Thread.sleep(0L, (int) Math.min(500_000L, Math.max(1L, remaining)));
                } catch (InterruptedException e) {
                    Thread.currentThread().interrupt();
                    return false;
                }
            }
        }
    }

    private boolean isAllIdle() {
        for (PlatformEventBridge b : bridges.values()) {
            if (!b.isEmpty()) {
                return false;
            }
        }
        for (PlatformRegion r : regionsSnapshot()) {
            if (r.isLoaded() && !r.isQuiescent()) {
                return false;
            }
        }
        return true;
    }

    /** Waits (without ticking) until all loaded regions are quiescent or the timeout expires. */
    public boolean awaitQuiescent(long timeoutMs) {
        long deadline = System.nanoTime() + Math.max(1L, timeoutMs) * 1_000_000L;
        while (true) {
            boolean ok = true;
            for (PlatformRegion r : regionsSnapshot()) {
                if (r.isLoaded() && !r.isQuiescent()) {
                    ok = false;
                }
            }
            for (PlatformEventBridge b : bridges.values()) {
                if (!b.isEmpty()) {
                    ok = false;
                }
            }
            if (ok) {
                return true;
            }
            if (System.nanoTime() >= deadline) {
                return false;
            }
            try {
                Thread.sleep(1L);
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                return false;
            }
        }
    }

    /** Wakes every world's event bridge (resets retry backoff, schedules a prompt flush). */
    public void wakeSyncBridge() {
        for (PlatformEventBridge b : bridges.values()) {
            try {
                b.wake();
            } catch (Throwable ignored) {
            }
        }
    }

    /** True when any loaded region is not quiescent or any bridge still holds pending positions. */
    public boolean syncBacklog() {
        for (PlatformEventBridge b : bridges.values()) {
            if (!b.isEmpty()) {
                return true;
            }
        }
        for (PlatformRegion r : regionsSnapshot()) {
            if (r.isLoaded() && !r.isQuiescent()) {
                return true;
            }
        }
        return false;
    }

    /** Per-region backlog detail for status and coalescing warnings. */
    public String syncBacklogLine() {
        StringBuilder sb = new StringBuilder();
        int busy = 0;
        for (PlatformRegion r : regionsSnapshot()) {
            PlatformHost h = r.host();
            if (h == null) {
                continue;
            }
            boolean quiet = h.isQuiescent();
            if (!quiet) {
                busy++;
            }
            if (sb.length() > 0) {
                sb.append("; ");
            }
            sb.append(r.id()).append(quiet ? "=quiescent" : "=busy");
            if (h.runtime() != null) {
                sb.append("[status=").append(h.runtime().status())
                        .append(",accepted=").append(h.runtime().acceptedRevision())
                        .append(",applied=").append(h.runtime().appliedRevision())
                        .append(",queue=").append(h.runtime().queueSize()).append('/')
                        .append(h.runtime().queueCapacity()).append(",pending=").append(h.pendingCount())
                        .append(']');
            } else {
                sb.append("[runtime=null]");
            }
        }
        if (sb.length() == 0) {
            return "regions=none";
        }
        return "busyRegions=" + busy + " " + sb;
    }

    /** Aggregated event-bridge diagnostics for every world. */
    public String bridgeStatsLine() {
        if (bridges.isEmpty()) {
            return "coalesce: no pending events";
        }
        StringBuilder sb = new StringBuilder();
        for (PlatformEventBridge b : bridges.values()) {
            if (sb.length() > 0) {
                sb.append(" | ");
            }
            sb.append(b.statsLine());
        }
        return sb.toString();
    }

    /** {@code {loaded, quiescent, terminal}} counts for one world (bridge/backlog heuristics). */
    int[] syncRegionCounts(String world) {
        int loaded = 0;
        int quiescent = 0;
        int terminal = 0;
        for (PlatformRegion r : regionsSnapshot()) {
            if (!r.spec().world().equals(world)) {
                continue;
            }
            PlatformHost h = r.host();
            if (h == null) {
                continue;
            }
            loaded++;
            if (h.isQuiescent()) {
                quiescent++;
            } else if (r.terminalFailure()) {
                terminal++;
            }
        }
        return new int[]{loaded, quiescent, terminal};
    }

    /** Splits positions for the bridge: quiescent regions are runnable, busy regions deferred. */
    PlatformEventBridge.Split splitByQuiescence(String world, List<int[]> positions) {
        PlatformEventBridge.Split split = new PlatformEventBridge.Split();
        if (positions == null) {
            return split;
        }
        for (int[] loc : positions) {
            if (loc == null || loc.length < 3) {
                split.unloaded++;
                continue;
            }
            PlatformRegion r = regionAt(world, loc[0], loc[1], loc[2]);
            if (r == null || !r.isLoaded() || r.terminalFailure()) {
                split.unloaded++;
            } else if (r.isQuiescent()) {
                split.runnable.add(loc);
            } else {
                split.deferred.add(loc);
            }
        }
        return split;
    }

    /** Hands runnable world positions to their region hosts' pending sets (called by the bridge). */
    List<int[]> handoff(String world, List<int[]> runnable) {
        List<int[]> notAccepted = new ArrayList<>();
        Map<PlatformRegion, List<int[]>> byRegion = new LinkedHashMap<>();
        for (int[] loc : runnable) {
            PlatformRegion r = regionAt(world, loc[0], loc[1], loc[2]);
            if (r == null || r.host() == null) {
                notAccepted.add(loc);
                continue;
            }
            int ox = r.spec().originX();
            int oy = r.spec().originY();
            int oz = r.spec().originZ();
            byRegion.computeIfAbsent(r, k -> new ArrayList<>()).add(
                    new int[]{loc[0] - ox, loc[1] - oy, loc[2] - oz});
        }
        perf.beginSync(world);
        for (Map.Entry<PlatformRegion, List<int[]>> e : byRegion.entrySet()) {
            PlatformHost h = e.getKey().host();
            if (h == null) {
                for (int[] l : e.getValue()) {
                    notAccepted.add(new int[]{l[0] + e.getKey().spec().originX(),
                            l[1] + e.getKey().spec().originY(), l[2] + e.getKey().spec().originZ()});
                }
                continue;
            }
            h.notifyBlocksChanged(e.getValue());
        }
        return notAccepted;
    }

    private final class BridgeSink implements PlatformEventBridge.Sink {
        private final String world;

        BridgeSink(String world) {
            this.world = world;
        }

        @Override
        public PlatformEventBridge.Split split(List<int[]> positions) {
            return splitByQuiescence(world, positions);
        }

        @Override
        public List<int[]> handoff(List<int[]> runnable) {
            return PlatformService.this.handoff(world, runnable);
        }

        @Override
        public int[] regionCounts() {
            return syncRegionCounts(world);
        }

        @Override
        public void warn(String message) {
            log.accept(message);
        }
    }

    // ------------------------------------------------------------------
    // queries (world coordinates)
    // ------------------------------------------------------------------

    /** Freshness-gated query for a world position. */
    public PlatformQueryResult query(String world, int wx, int wy, int wz) {
        PlatformRegion r = regionAt(world, wx, wy, wz);
        if (r == null) {
            return unavailable("OUT_OF_DOMAIN");
        }
        PlatformQueryResult q = r.queryWorld(wx, wy, wz);
        if (q.verdict() == PlatformVerdict.UNAVAILABLE) {
            return q;
        }
        // Event-bridge freshness: notified positions wait in the per-world coalescing set until a
        // flush hands them to host pending sets. While any exist, the published map may lag the
        // world for this region, so never answer SEALED/OPEN (or a stale requiredRevision) from it.
        if (bridgePending(world)) {
            if (q.verdict() == PlatformVerdict.PENDING) {
                return q; // already PENDING from the host (rescan/backlog); keep its reason/requiredRevision
            }
            return new PlatformQueryResult(PlatformVerdict.PENDING, "PENDING_BLOCK_CHANGES", q.revision(), q.epoch(),
                    q.observedRevision(), Math.max(q.requiredRevision(), q.revision() + 1L), -1, 0, false, false,
                    0, false, new int[0]);
        }
        return q;
    }

    /** True when the world's event bridge still holds notified positions not yet handed to region hosts. */
    private boolean bridgePending(String world) {
        PlatformEventBridge b = world == null ? null : bridges.get(world);
        return b != null && !b.isEmpty();
    }

    private static PlatformQueryResult unavailable(String reason) {
        return new PlatformQueryResult(PlatformVerdict.UNAVAILABLE, reason, -1L, 0L, -1L, 0L, -1, 0,
                false, false, 0, false, new int[0]);
    }

    /**
     * Polls {@link #query(String, int, int, int)} until a non-PENDING answer or the timeout. Never
     * ticks the service itself: pending notifications need the adapter's normal {@code tick()}.
     */
    public PlatformQueryResult awaitCurrent(String world, int wx, int wy, int wz, long timeoutMs) {
        long deadline = System.nanoTime() + Math.max(1L, timeoutMs) * 1_000_000L;
        int spins = 0;
        while (true) {
            PlatformQueryResult q = query(world, wx, wy, wz);
            if (q.verdict() != PlatformVerdict.PENDING) {
                return q;
            }
            long remaining = deadline - System.nanoTime();
            if (remaining <= 0L) {
                return new PlatformQueryResult(PlatformVerdict.PENDING, "TIMEOUT", q.revision(), q.epoch(),
                        q.observedRevision(), q.requiredRevision(), -1, 0, false, false, 0, false, new int[0]);
            }
            if (spins++ < 64) {
                Thread.onSpinWait();
            } else {
                try {
                    Thread.sleep(0L, (int) Math.min(500_000L, Math.max(1L, remaining)));
                } catch (InterruptedException e) {
                    Thread.currentThread().interrupt();
                    return new PlatformQueryResult(PlatformVerdict.PENDING, "INTERRUPTED", q.revision(), q.epoch(),
                            q.observedRevision(), q.requiredRevision(), -1, 0, false, false, 0, false, new int[0]);
                }
            }
        }
    }

    public PlatformVerdict verdict(String world, int wx, int wy, int wz) {
        return query(world, wx, wy, wz).verdict();
    }

    public boolean isSealed(String world, int wx, int wy, int wz) {
        return query(world, wx, wy, wz).isSealed();
    }

    /**
     * Group containing a world position: the A cell's own group; for a non-A cell the unique
     * 6-adjacent group when exactly one touches it; empty while the region is not fresh.
     */
    public Optional<PlatformGroupInfo> groupAt(String world, int wx, int wy, int wz) {
        PlatformRegion r = regionAt(world, wx, wy, wz);
        if (r == null || !r.isQuiescent() || bridgePending(world)) {
            return Optional.empty();
        }
        PlatformQueryResult q = r.queryWorld(wx, wy, wz);
        if (!q.isFresh()) {
            return Optional.empty();
        }
        int g = q.groupId();
        if (g < 0) {
            int[] touch = q.groupsTouching();
            if (touch == null || touch.length != 1) {
                return Optional.empty();
            }
            g = touch[0];
        }
        final int want = g;
        for (PlatformGroupInfo gi : r.groups()) {
            if (gi.id() == want) {
                return Optional.of(gi);
            }
        }
        return Optional.empty();
    }

    /** Fresh groups across every loaded, quiescent region. Empty while a region is busy. */
    public List<PlatformGroupInfo> groups() {
        List<PlatformGroupInfo> out = new ArrayList<>();
        for (PlatformRegion r : regionsSnapshot()) {
            if (!r.isLoaded() || bridgePending(r.spec().world())) {
                continue;
            }
            out.addAll(r.groups());
        }
        return out;
    }

    /** Fresh groups of one region (empty when unloaded/busy). */
    public List<PlatformGroupInfo> groups(String regionId) {
        PlatformRegion r = region(regionId);
        return r == null || bridgePending(r.spec().world()) ? List.of() : r.groups();
    }

    /** Fresh groups of loaded regions in one world. */
    public List<PlatformGroupInfo> groupsForWorld(String world) {
        if (bridgePending(world)) {
            return List.of();
        }
        List<PlatformGroupInfo> out = new ArrayList<>();
        for (PlatformRegion r : regionsInWorld(world)) {
            if (r.isLoaded()) {
                out.addAll(r.groups());
            }
        }
        return out;
    }

    /** Lines for {@code /starbeam groups [limit]}: every loaded quiescent region up to limit groups. */
    public List<String> groupLines(int limit) {
        List<String> out = new ArrayList<>();
        int remaining = Math.max(0, limit);
        boolean any = false;
        for (PlatformRegion r : regionsSnapshot()) {
            if (!r.isLoaded()) {
                continue;
            }
            any = true;
            List<String> lines = r.groupLines(remaining);
            for (String line : lines) {
                out.add(line);
            }
            // Only the first region's group count is charged against the shared limit.
            int listed = 0;
            for (String line : lines) {
                if (line.startsWith("g") && line.contains("size=")) {
                    listed++;
                }
            }
            remaining = Math.max(0, remaining - listed);
        }
        if (!any) {
            out.add(PlatformMessages.tr("cmd.groups.none"));
        }
        return out;
    }

    /** Lines for {@code /starbeam at <worldX> <worldY> <worldZ>} (world coordinates route to a region). */
    public List<String> describePoint(String world, int wx, int wy, int wz) {
        PlatformRegion r = regionAt(world, wx, wy, wz);
        if (r == null) {
            return List.of(PlatformMessages.tr("cmd.target.out_of_domain", wx, wy, wz,
                    world == null ? cfg.defaultWorld() : world));
        }
        if (bridgePending(world)) {
            return List.of("at world=(" + wx + "," + wy + "," + wz + ") region=" + r.id()
                            + " verdict=PENDING reason=PENDING_BLOCK_CHANGES rev=" + r.revision()
                            + " (event-bridge notifications are pending; not a safety verdict)",
                    "  world position is inside region " + r.id() + " bounds=" + r.spec().boundsString());
        }
        return r.describePoint(wx, wy, wz);
    }

    // ------------------------------------------------------------------
    // service-level world-coordinate API view
    // ------------------------------------------------------------------

    /**
     * Returns a {@link StarbeamPlatformAPI} view whose coordinates are <b>world coordinates in the
     * given world</b>, routed across all bindings of that world (multi-region aware). Adapters can
     * publish this to mods/gameplay code; {@link PlatformRegion#api()} is the region-local view.
     */
    public StarbeamPlatformAPI api(String worldName) {
        return new WorldApiView(worldName == null ? cfg.defaultWorld() : worldName);
    }

    private PlatformRegion primaryInWorld(String world) {
        PlatformRegion primary = primaryRegion();
        if (primary != null && primary.spec().world().equals(world)) {
            return primary;
        }
        List<PlatformRegion> inWorld = regionsInWorld(world);
        return inWorld.isEmpty() ? null : inWorld.get(0);
    }

    private final class WorldApiView implements dev.starbeam.platform.api.StarbeamPlatformAPI {
        private final String world;

        WorldApiView(String world) {
            this.world = world;
        }

        @Override
        public PlatformQueryResult query(int wx, int wy, int wz) {
            return PlatformService.this.query(world, wx, wy, wz);
        }

        @Override
        public PlatformQueryResult awaitCurrent(int wx, int wy, int wz, long timeoutMs) {
            return PlatformService.this.awaitCurrent(world, wx, wy, wz, timeoutMs);
        }

        @Override
        public List<PlatformGroupInfo> groups() {
            return groupsForWorld(world);
        }

        @Override
        public void notifyBlockChanged(int wx, int wy, int wz) {
            PlatformService.this.notifyBlockChanged(world, wx, wy, wz);
        }

        @Override
        public void notifyBlocksChanged(Collection<int[]> worldPositions) {
            PlatformService.this.notifyBlocksChanged(world, worldPositions);
        }

        @Override
        public void registerBlockStateOracle(BlockStateOracle oracle) {
            PlatformService.this.registerBlockStateOracle(oracle);
        }

        @Override
        public void registerBlockStateOracle(BlockStateOracle oracle, int priority) {
            PlatformService.this.registerBlockStateOracle(oracle, priority);
        }

        @Override
        public boolean unregisterBlockStateOracle(BlockStateOracle oracle) {
            return PlatformService.this.unregisterBlockStateOracle(oracle);
        }

        @Override
        public List<BlockStateOracle> blockStateOracles() {
            return PlatformService.this.blockStateOracles();
        }

        @Override
        public boolean isTakeoverMode() {
            return PlatformService.this.isTakeoverMode();
        }

        @Override
        public void requestResync() {
            for (PlatformRegion r : regionsInWorld(world)) {
                if (r.isLoaded()) {
                    r.requestResync();
                }
            }
            wakeSyncBridge();
        }

        @Override
        public long revision() {
            PlatformRegion p = primaryInWorld(world);
            return p == null ? -1L : p.revision();
        }

        @Override
        public long epoch() {
            PlatformRegion p = primaryInWorld(world);
            return p == null ? 0L : p.epoch();
        }

        @Override
        public String status() {
            return worldStatus(world);
        }

        @Override
        public String stats() {
            StringBuilder sb = new StringBuilder("world=").append(world).append(" status=").append(worldStatus(world))
                    .append(" | ").append(bridgeStatsLine());
            for (PlatformRegion r : regionsInWorld(world)) {
                sb.append("\n").append(r.stats());
            }
            return sb.toString();
        }

        @Override
        public boolean isQuiescent() {
            return worldQuiescent(world);
        }

        @Override
        public String regionId() {
            PlatformRegion p = primaryInWorld(world);
            return p == null ? world : p.id();
        }

        @Override
        public String worldName() {
            return world;
        }

        @Override
        public int sizeX() {
            PlatformRegion p = primaryInWorld(world);
            return p == null ? 0 : p.sizeX();
        }

        @Override
        public int sizeY() {
            PlatformRegion p = primaryInWorld(world);
            return p == null ? 0 : p.sizeY();
        }

        @Override
        public int sizeZ() {
            PlatformRegion p = primaryInWorld(world);
            return p == null ? 0 : p.sizeZ();
        }

        @Override
        public int pendingCount() {
            int n = 0;
            for (PlatformRegion r : regionsInWorld(world)) {
                if (r.isLoaded()) {
                    n += r.pendingCount();
                }
            }
            PlatformEventBridge b = bridges.get(world);
            if (b != null) {
                n += b.pendingSize();
            }
            return n;
        }
    }

    private String worldStatus(String world) {
        List<PlatformRegion> rs = regionsInWorld(world);
        if (rs.isEmpty()) {
            return "NO_REGION";
        }
        int loaded = 0;
        boolean failed = false;
        boolean resyncing = false;
        boolean pending = false;
        for (PlatformRegion r : rs) {
            PlatformHost h = r.host();
            if (h == null) {
                continue;
            }
            loaded++;
            String st = h.status();
            if ("FAILED".equals(st) || "CLOSED".equals(st)) {
                failed = true;
            } else if ("RESYNCING".equals(st) || "NOT_STARTED".equals(st)) {
                resyncing = true;
            } else if ("PENDING".equals(st)) {
                pending = true;
            }
        }
        PlatformEventBridge b = bridges.get(world);
        if (b != null && !b.isEmpty()) {
            pending = true;
        }
        if (loaded == 0) {
            return "UNLOADED";
        }
        if (failed) {
            return "FAILED";
        }
        if (resyncing) {
            return "RESYNCING";
        }
        if (pending) {
            return "PENDING";
        }
        return "RUNNING";
    }

    private boolean worldQuiescent(String world) {
        PlatformEventBridge b = bridges.get(world);
        if (b != null && !b.isEmpty()) {
            return false;
        }
        boolean any = false;
        for (PlatformRegion r : regionsInWorld(world)) {
            if (r.isLoaded()) {
                any = true;
                if (!r.isQuiescent()) {
                    return false;
                }
            }
        }
        return any;
    }

    // ------------------------------------------------------------------
    // takeover oracles (manager-level)
    // ------------------------------------------------------------------

    public void registerBlockStateOracle(BlockStateOracle oracle) {
        if (oracle == null) {
            return;
        }
        registerBlockStateOracle(oracle, oracle.priority());
    }

    public void registerBlockStateOracle(BlockStateOracle oracle, int priority) {
        if (oracle == null) {
            return;
        }
        synchronized (this) {
            if (closed) {
                throw new IllegalStateException("PlatformService is closed");
            }
            oracleEntries.removeIf(e -> e.oracle == oracle);
            oracleEntries.add(new OracleEntry(oracle, priority));
            publishOraclesLocked();
            for (PlatformRegion r : regions.values()) {
                PlatformHost h = r.host();
                if (h != null) {
                    h.registerBlockStateOracle(oracle, priority);
                }
            }
        }
        wakeSyncBridge();
        log.accept("BlockStateOracle registered: " + oracle.getClass().getName() + " priority=" + priority
                + " -> takeover mode ACTIVE; loaded regions rescan on next tick");
    }

    public boolean unregisterBlockStateOracle(BlockStateOracle oracle) {
        if (oracle == null) {
            return false;
        }
        boolean removed;
        synchronized (this) {
            removed = oracleEntries.removeIf(e -> e.oracle == oracle);
            if (removed) {
                publishOraclesLocked();
                for (PlatformRegion r : regions.values()) {
                    PlatformHost h = r.host();
                    if (h != null) {
                        h.unregisterBlockStateOracle(oracle);
                    }
                }
            }
        }
        if (removed) {
            wakeSyncBridge();
            log.accept("BlockStateOracle unregistered: " + oracle.getClass().getName() + " -> takeover "
                    + (isTakeoverMode() ? "still ACTIVE" : "off; loaded regions rescan with remaining oracles/world defaults"));
        }
        return removed;
    }

    /** Clears every manager-level oracle (including a demo oracle) and rescans with world defaults. */
    public void clearBlockStateOracles() {
        synchronized (this) {
            List<OracleEntry> old = new ArrayList<>(oracleEntries);
            oracleEntries.clear();
            publishOraclesLocked();
            for (PlatformRegion r : regions.values()) {
                PlatformHost h = r.host();
                if (h == null) {
                    continue;
                }
                for (OracleEntry e : old) {
                    h.unregisterBlockStateOracle(e.oracle);
                }
                for (BlockStateOracle o : new ArrayList<>(h.blockStateOracles())) {
                    if (o instanceof DemoBarrierOracle) {
                        h.unregisterBlockStateOracle(o);
                    }
                }
            }
            demoOracleActive = false;
        }
        wakeSyncBridge();
    }

    private void publishOraclesLocked() {
        List<OracleEntry> sorted = new ArrayList<>(oracleEntries);
        sorted.sort((a, b) -> Integer.compare(b.priority, a.priority));
        List<BlockStateOracle> list = new ArrayList<>(sorted.size());
        for (OracleEntry e : sorted) {
            list.add(e.oracle);
        }
        orderedOracles = List.copyOf(list);
        takeoverActive = !list.isEmpty();
    }

    /** Snapshot of manager-level oracle registrations (in registration order). */
    public synchronized List<OracleEntry> oracleEntries() {
        return new ArrayList<>(oracleEntries);
    }

    /** Registered manager-level oracles in consultation order (priority descending). */
    public List<BlockStateOracle> blockStateOracles() {
        if (demoOracleActive) {
            List<BlockStateOracle> out = new ArrayList<>(orderedOracles);
            out.add(new DemoBarrierOracle(null));
            return List.copyOf(out);
        }
        return orderedOracles;
    }

    public boolean isTakeoverMode() {
        return takeoverActive || demoOracleActive;
    }

    public synchronized boolean isDemoOracleActive() {
        return demoOracleActive;
    }

    /**
     * Enables the built-in demo oracle (only STONE is BARRIER; every other block PASSABLE) on all
     * loaded regions and future loads. Diagnostic/acceptance only. The caller (command service)
     * should avoid enabling it while other oracles are registered or should expect first-match order.
     */
    public void registerDemoOracle() {
        synchronized (this) {
            if (closed) {
                return;
            }
            demoOracleActive = true;
            for (PlatformRegion r : regions.values()) {
                PlatformHost h = r.host();
                if (h != null && r.world() != null) {
                    h.registerBlockStateOracle(new DemoBarrierOracle(r.world()), 0);
                }
            }
        }
        wakeSyncBridge();
        log.accept("Demo takeover oracle ON (only STONE is BARRIER; every other block PASSABLE); loaded regions rescan");
    }

    /** Disables the demo oracle everywhere (remaining registered oracles keep working). */
    public void clearDemoOracle() {
        synchronized (this) {
            demoOracleActive = false;
            for (PlatformRegion r : regions.values()) {
                PlatformHost h = r.host();
                if (h == null) {
                    continue;
                }
                for (BlockStateOracle o : new ArrayList<>(h.blockStateOracles())) {
                    if (o instanceof DemoBarrierOracle) {
                        h.unregisterBlockStateOracle(o);
                    }
                }
            }
        }
        wakeSyncBridge();
        log.accept("Demo takeover oracle off; remaining oracles/world default restored and loaded regions rescan");
    }

    /** True when a demo oracle should be registered on a newly loaded region. */
    boolean demoOracleRequested() {
        return demoOracleActive;
    }

    /**
     * Manager-level classification helper for diagnostics/tests: consults registered oracles in
     * priority order (first non-null wins, exceptions defer) and falls back to
     * {@link PlatformWorld#isPassable}. Returns true when the position should be BARRIER.
     */
    public boolean classify(PlatformWorld world, int lx, int ly, int lz) {
        boolean passable = world.isPassable(lx, ly, lz);
        List<BlockStateOracle> current = orderedOracles;
        for (BlockStateOracle oracle : current) {
            BlockClassification c;
            try {
                c = oracle.classify(lx, ly, lz, passable);
            } catch (Throwable t) {
                c = null;
            }
            if (c != null) {
                return c == BlockClassification.BARRIER;
            }
        }
        return !passable;
    }

    public String oracleStatsLine() {
        List<BlockStateOracle> list = blockStateOracles();
        boolean active = isTakeoverMode();
        return "oracle=" + (active ? "ACTIVE(" + list.size() + ")" : "off")
                + " classes=" + list.size() + " registered=" + oracleEntries.size()
                + (demoOracleActive ? " demo=ON" : " demo=off");
    }

    // ------------------------------------------------------------------
    // archive / SBM persistence across regions
    // ------------------------------------------------------------------

    /** Path of a region's group archive ({@code <dataDir>/regions/<id>/latest.tsv}). */
    public Path archiveFile(String regionId) {
        return cfg.dataDirectory().resolve("regions").resolve(RegionSpec.sanitizeId(regionId)).resolve("latest.tsv");
    }

    /** Path of a region's binary StarMap archive ({@code <dataDir>/regions/<id>/starmap/domain.sbm}). */
    public Path sbmFile(String regionId) {
        return cfg.dataDirectory().resolve("regions").resolve(RegionSpec.sanitizeId(regionId))
                .resolve("starmap").resolve("domain.sbm");
    }

    /**
     * Path of a region's fast cold-load snapshot ({@code
     * <dataDir>/regions/<id>/starmap/domain.sbsnap}), next to the {@code .sbm} archive and unique per
     * region id.
     */
    public Path fastSnapshotFile(String regionId) {
        return cfg.dataDirectory().resolve("regions").resolve(RegionSpec.sanitizeId(regionId))
                .resolve("starmap").resolve("domain.sbsnap");
    }

    /**
     * Path of a region's gzip fast snapshot archive ({@code
     * <dataDir>/regions/<id>/starmap/domain.sbsnap.gz}), same directory/name as
     * {@link #fastSnapshotFile(String)} plus {@code .gz}.
     */
    public Path fastSnapshotArchiveFile(String regionId) {
        return cfg.dataDirectory().resolve("regions").resolve(RegionSpec.sanitizeId(regionId))
                .resolve("starmap").resolve("domain.sbsnap.gz");
    }

    /** Resolves the target regions of an archive operation and an error line when none apply. */
    private List<PlatformRegion> archiveTargets(String regionId, String[] errorOut) {
        List<PlatformRegion> targets = new ArrayList<>();
        if (regionId == null) {
            for (PlatformRegion r : regionsSnapshot()) {
                if (r.isLoaded()) {
                    targets.add(r);
                }
            }
            if (targets.isEmpty()) {
                errorOut[0] = PlatformMessages.tr("region.save.no_loaded");
            }
        } else {
            PlatformRegion r = region(regionId);
            if (r == null) {
                errorOut[0] = PlatformMessages.tr("region.load.no_such", regionId);
            } else if (!r.isLoaded()) {
                errorOut[0] = PlatformMessages.tr("region.not_loaded_id", r.id());
            } else {
                targets.add(r);
            }
        }
        return targets;
    }

    private static String joinRegionResults(List<PlatformRegion> targets, RegionOp op) throws IOException {
        StringBuilder sb = new StringBuilder();
        for (PlatformRegion r : targets) {
            if (sb.length() > 0) {
                sb.append('\n');
            }
            sb.append('[').append(r.id()).append("] ").append(op.run(r));
        }
        return sb.toString();
    }

    private interface RegionOp {
        String run(PlatformRegion r) throws IOException;
    }

    public String saveArchive() throws IOException {
        return saveArchive(null);
    }

    /** Saves v2 group archives; {@code regionId == null} means every loaded region. */
    public String saveArchive(String regionId) throws IOException {
        String[] err = new String[1];
        List<PlatformRegion> targets = archiveTargets(regionId, err);
        if (targets.isEmpty()) {
            return err[0];
        }
        return joinRegionResults(targets, PlatformRegion::saveArchive);
    }

    public String checkArchive() throws IOException {
        return checkArchive(null);
    }

    public String checkArchive(String regionId) throws IOException {
        String[] err = new String[1];
        List<PlatformRegion> targets = archiveTargets(regionId, err);
        if (targets.isEmpty()) {
            return err[0];
        }
        return joinRegionResults(targets, PlatformRegion::checkArchive);
    }

    public String loadArchive() throws IOException {
        return loadArchive(null);
    }

    public String loadArchive(String regionId) throws IOException {
        String[] err = new String[1];
        List<PlatformRegion> targets = archiveTargets(regionId, err);
        if (targets.isEmpty()) {
            return err[0];
        }
        String joined = joinRegionResults(targets, PlatformRegion::loadArchive);
        wakeSyncBridge();
        return joined;
    }

    public String saveSbm() throws IOException {
        return saveSbm(null);
    }

    public String saveSbm(String regionId) throws IOException {
        String[] err = new String[1];
        List<PlatformRegion> targets = archiveTargets(regionId, err);
        if (targets.isEmpty()) {
            return err[0];
        }
        return joinRegionResults(targets, PlatformRegion::saveSbm);
    }

    public String verifySbm() throws IOException {
        return verifySbm(null);
    }

    public String verifySbm(String regionId) throws IOException {
        String[] err = new String[1];
        List<PlatformRegion> targets = archiveTargets(regionId, err);
        if (targets.isEmpty()) {
            return err[0];
        }
        return joinRegionResults(targets, PlatformRegion::verifySbm);
    }

    public String loadSbm() throws IOException {
        return loadSbm(null);
    }

    public String loadSbm(String regionId) throws IOException {
        String[] err = new String[1];
        List<PlatformRegion> targets = archiveTargets(regionId, err);
        if (targets.isEmpty()) {
            return err[0];
        }
        String joined = joinRegionResults(targets, PlatformRegion::loadSbm);
        wakeSyncBridge();
        return joined;
    }

    public String sbmInfo() {
        return sbmInfo(null);
    }

    public String sbmInfo(String regionId) {
        String[] err = new String[1];
        List<PlatformRegion> targets = archiveTargets(regionId, err);
        if (targets.isEmpty()) {
            return err[0];
        }
        StringBuilder sb = new StringBuilder();
        for (PlatformRegion r : targets) {
            if (sb.length() > 0) {
                sb.append('\n');
            }
            sb.append('[').append(r.id()).append("] ").append(r.sbmInfo());
        }
        return sb.toString();
    }

    // ------------------------------------------------------------------
    // verify / audit / glass-house / visualization
    // ------------------------------------------------------------------

    /** Structural verification of the active (primary) region, or of {@code regionId} when given. */
    public SealEngine.Verification audit(String regionId) {
        PlatformRegion r = regionId == null ? activeRegion() : region(regionId);
        if (r == null) {
            SealEngine.Verification v = new SealEngine.Verification();
            v.fail("no region: " + (regionId == null ? "(none configured)" : regionId));
            return v;
        }
        return r.audit();
    }

    public SealEngine.Verification audit() {
        return audit(null);
    }

    /** Structural verification of every loaded region, keyed by region id in binding order. */
    public Map<String, SealEngine.Verification> auditAll() {
        Map<String, SealEngine.Verification> out = new LinkedHashMap<>();
        for (PlatformRegion r : regionsSnapshot()) {
            if (r.isLoaded()) {
                out.put(r.id(), r.audit());
            }
        }
        return out;
    }

    /** Deep audit (verify + partition vs pure-BFS oracle) of the active/primary region or a given id. */
    public boolean auditDeep(String regionId) {
        PlatformRegion r = regionId == null ? activeRegion() : region(regionId);
        return r != null && r.auditDeep();
    }

    public boolean auditDeep() {
        return auditDeep(null);
    }

    /** Deep audit of every loaded region, keyed by region id. */
    public Map<String, Boolean> auditDeepAll() {
        Map<String, Boolean> out = new LinkedHashMap<>();
        for (PlatformRegion r : regionsSnapshot()) {
            if (r.isLoaded()) {
                out.put(r.id(), r.auditDeep());
            }
        }
        return out;
    }

    /** Glass-house audit around a world point; null when no loaded region covers it. */
    public GlassHouseAudit.Result auditGlass(String world, int cx, int cy, int cz, int radius) {
        PlatformRegion r = regionAt(world, cx, cy, cz);
        if (r == null || !r.isLoaded()) {
            return null;
        }
        return r.auditGlass(cx, cy, cz, radius);
    }

    /**
     * Visualization data around a world point (all loaded regions of that world within radius; ghost
     * air from the glass audit of the covering region). A {@link VisualizationSink}, if registered, is
     * invoked by the {@code viz} command, not here.
     */
    public VisualizationData visualization(String world, int cx, int cy, int cz, int radius, boolean ghosts) {
        return buildVisualization(world, cx, cy, cz, radius, 30, ghosts);
    }

    /** Visualization data anchored on a region's world (used by the command service and region facade). */
    public VisualizationData buildVisualization(PlatformRegion centerRegion, int cx, int cy, int cz, int radius,
                                                int seconds, boolean ghosts) {
        return buildVisualization(centerRegion == null ? null : centerRegion.spec().world(), cx, cy, cz,
                radius, seconds, ghosts);
    }

    private VisualizationData buildVisualization(String world, int cx, int cy, int cz, int radius, int seconds,
                                                 boolean ghosts) {
        String w = world == null ? cfg.defaultWorld() : world;
        int r = Math.max(4, Math.min(32, radius));
        int s = Math.max(2, Math.min(120, seconds));
        long r2 = (long) r * r;
        List<int[]> aCells = new ArrayList<>();
        final boolean[] truncated = {false};
        for (PlatformRegion region : regionsInWorld(w)) {
            PlatformHost h = region.host();
            if (h == null || h.engine() == null) {
                continue;
            }
            SealEngine e = h.engine();
            int ox = region.spec().originX();
            int oy = region.spec().originY();
            int oz = region.spec().originZ();
            synchronized (e) {
                for (int g : e.groupIds()) {
                    e.forEachMember(g, p -> {
                        int wx = BinaryStarMap.px(p) + ox;
                        int wy = BinaryStarMap.py(p) + oy;
                        int wz = BinaryStarMap.pz(p) + oz;
                        long dx = wx - cx;
                        long dy = wy - cy;
                        long dz = wz - cz;
                        if (dx * dx + dy * dy + dz * dz <= r2) {
                            if (aCells.size() < VisualizationData.MAX_POINTS) {
                                aCells.add(new int[]{wx, wy, wz});
                            } else {
                                truncated[0] = true;
                            }
                        }
                        return true;
                    });
                }
            }
        }
        List<int[]> ghostCells = new ArrayList<>();
        if (ghosts) {
            GlassHouseAudit.Result ga = auditGlass(w, cx, cy, cz, r);
            if (ga != null) {
                for (int[] p : ga.ghostAir) {
                    if (ghostCells.size() < VisualizationData.MAX_POINTS) {
                        ghostCells.add(new int[]{p[0], p[1], p[2]});
                    }
                }
            }
        }
        List<String> lines = new ArrayList<>();
        lines.add("visualization: center=(" + cx + "," + cy + "," + cz + ") world=" + w + " radius=" + r
                + " seconds=" + s + " A=" + aCells.size() + " ghost=" + ghostCells.size()
                + (truncated[0] ? " (truncated at " + VisualizationData.MAX_POINTS + ")" : ""));
        for (int i = 0; i < Math.min(3, aCells.size()); i++) {
            int[] c = aCells.get(i);
            lines.add(PlatformMessages.tr("viz.sample", i + 1, c[0], c[1], c[2]));
        }
        return new VisualizationData(cx, cy, cz, r, s, ghosts, aCells, ghostCells, truncated[0],
                System.currentTimeMillis() + s * 1000L, lines);
    }

    // ------------------------------------------------------------------
    // admin/test edits (world coordinates)
    // ------------------------------------------------------------------

    /** Sets one block via the adapter editor and diffs it through the runtime; null when uncovered. */
    public SealEngine.BatchResult setSingleBlock(String world, int wx, int wy, int wz, String blockType) {
        PlatformRegion r = regionAt(world, wx, wy, wz);
        if (r == null) {
            log("No star map region covers " + wx + "," + wy + "," + wz + " in world " + world);
            return null;
        }
        SealEngine.BatchResult res;
        synchronized (this) {
            if (!r.isLoaded()) {
                loadInternal(r);
            }
        }
        if (!r.isLoaded()) {
            return null;
        }
        res = r.setSingleBlock(wx, wy, wz, blockType);
        return res;
    }

    /** Breaks one block (sets it to {@link BlockKinds#AIR}) and diffs it through the runtime. */
    public SealEngine.BatchResult breakBlock(String world, int wx, int wy, int wz) {
        return setSingleBlock(world, wx, wy, wz, BlockKinds.AIR);
    }

    /** Clears a cube of air around world point {@code (cx,cy,cz)}. */
    public SealEngine.BatchResult clearArea(String world, int cx, int cy, int cz, int radius) {
        PlatformRegion r = regionAt(world, cx, cy, cz);
        if (r == null) {
            return null;
        }
        synchronized (this) {
            if (!r.isLoaded()) {
                loadInternal(r);
            }
        }
        if (!r.isLoaded()) {
            return null;
        }
        return r.clearArea(cx, cy, cz, radius);
    }

    public SealEngine.BatchResult buildRoom5(String world, int cx, int cy, int cz) {
        PlatformRegion r = regionAt(world, cx, cy, cz);
        if (r == null || !ensureLoaded(r)) {
            return null;
        }
        return r.buildRoom5(cx, cy, cz);
    }

    public SealEngine.BatchResult buildRoom9(String world, int cx, int cy, int cz) {
        PlatformRegion r = regionAt(world, cx, cy, cz);
        if (r == null || !ensureLoaded(r)) {
            return null;
        }
        return r.buildRoom9(cx, cy, cz);
    }

    public SealEngine.BatchResult buildTwoRooms(String world, int cx, int cy, int cz) {
        PlatformRegion r = regionAt(world, cx, cy, cz);
        if (r == null || !ensureLoaded(r)) {
            return null;
        }
        return r.buildTwoRooms(cx, cy, cz);
    }

    public SealEngine.BatchResult buildS1(String world, int cx, int cy, int cz) {
        PlatformRegion r = regionAt(world, cx, cy, cz);
        if (r == null || !ensureLoaded(r)) {
            return null;
        }
        return r.buildS1(cx, cy, cz);
    }

    /** Runs one build scenario ({@code room5|room9|two|s1|clear}); records {@code lastBuild}. */
    public SealEngine.BatchResult build(String scenario, String world, int cx, int cy, int cz) {
        String s = scenario == null ? "" : scenario.toLowerCase(Locale.ROOT);
        SealEngine.BatchResult r;
        switch (s) {
            case "room5" -> r = buildRoom5(world, cx, cy, cz);
            case "room9" -> r = buildRoom9(world, cx, cy, cz);
            case "two" -> r = buildTwoRooms(world, cx, cy, cz);
            case "s1" -> r = buildS1(world, cx, cy, cz);
            case "clear" -> r = clearArea(world, cx, cy, cz, 8);
            default -> {
                return null;
            }
        }
        if (r != null) {
            lastBuild = s;
        }
        return r;
    }

    private boolean ensureLoaded(PlatformRegion r) {
        synchronized (this) {
            if (r.isLoaded()) {
                return true;
            }
            return loadInternal(r);
        }
    }

    /** Called by a region after an edit batch applied: updates results, runs optional auto-audit. */
    void afterEdit(PlatformRegion region, SealEngine.BatchResult result) {
        this.lastResult = result;
        this.lastBatchAtMillis = System.currentTimeMillis();
        if (result != null && cfg.autoAudit() && region.isLoaded()) {
            try {
                SealEngine.Verification v = region.audit();
                if (!v.ok) {
                    log("POST-BATCH VERIFY FAILED [" + region.id() + "]: " + v);
                }
            } catch (Throwable t) {
                log("POST-BATCH VERIFY THREW [" + region.id() + "]: " + t);
            }
        }
        wakeSyncBridge();
    }

    public SealEngine.BatchResult lastResult() {
        return lastResult;
    }

    public String lastBuild() {
        return lastBuild;
    }

    public void setLastBuild(String build) {
        this.lastBuild = build == null ? "-" : build;
    }

    public long lastBatchAtMillis() {
        return lastBatchAtMillis;
    }

    // ------------------------------------------------------------------
    // performance tracking entry points (adapters call when the acting player is known)
    // ------------------------------------------------------------------

    public void trackPlace(String player, String world, int wx, int wy, int wz,
                           boolean placedPassable, boolean replacedPassable) {
        perf.onPlace(player, world, wx, wy, wz, placedPassable, replacedPassable);
    }

    public void trackBreak(String player, String world, int wx, int wy, int wz,
                           boolean brokenPassable, boolean nowPassable) {
        perf.onBreak(player, world, wx, wy, wz, brokenPassable, nowPassable);
    }

    public void trackEdit(String op, String player, String world, int wx, int wy, int wz,
                          boolean oldPassable, boolean newPassable) {
        perf.onEdit(op, player, world, wx, wy, wz, oldPassable, newPassable);
    }

    // ------------------------------------------------------------------
    // text reports / lifecycle
    // ------------------------------------------------------------------

    /** One-line service status: mode/regions/loaded, active region detail, coalescing stats. */
    public String statusLine() {
        PlatformRegion s = activeRegion();
        StringBuilder sb = new StringBuilder();
        if (regions.size() > 1 || !"single".equals(mode())) {
            sb.append("mode=").append(mode()).append(" regions=").append(regions.size())
                    .append(" loaded=").append(loadedCount()).append(" | ");
        }
        if (s == null) {
            sb.append(PlatformMessages.tr("region.no_loaded_status", regionSummaryLine()));
            return sb.toString();
        }
        sb.append("region=").append(s.id()).append(' ').append(s.statusLine());
        sb.append(" | coalesce: ").append(bridgeStatsLine());
        return sb.toString();
    }

    public String regionSummaryLine() {
        StringBuilder sb = new StringBuilder();
        for (PlatformRegion r : regionsSnapshot()) {
            if (sb.length() > 0) {
                sb.append("; ");
            }
            sb.append(r.id()).append(r.isLoaded() ? "[loaded]" : "[unloaded]");
        }
        return sb.length() == 0 ? "regions=none" : sb.toString();
    }

    /** Lines for {@code /starbeam regions}: header + one line per binding. */
    public List<String> regionLines() {
        List<String> out = new ArrayList<>();
        synchronized (this) {
            out.add("mode=" + mode() + " regions=" + regions.size() + " preload=" + cfg.preload()
                    + " | " + oracleStatsLine());
            for (PlatformRegion r : regions.values()) {
                out.add(r.regionLine());
            }
        }
        return out;
    }

    /**
     * Closes the service: when {@code archiveEnabled}, saves a fast snapshot and legacy archives for
     * loaded regions (best effort; a failed save is logged and never prevents the close), then
     * closes every runtime worker, releases factory worlds, flushes perf diagnostics. Idempotent.
     * Further ticks are no-ops; region queries return UNLOADED. Explicit {@link #unloadRegion(String)}
     * is pure and writes nothing; only this graceful shutdown / {@link #saveAndUnloadRegion(String)}
     * keep the legacy save-on-close behaviour.
     */
    @Override
    public void close() {
        List<PlatformRegion> snapshot;
        synchronized (this) {
            if (closed) {
                return;
            }
            closed = true;
            snapshot = new ArrayList<>(regions.values());
        }
        for (PlatformRegion r : snapshot) {
            if (!r.isLoaded()) {
                continue;
            }
            PlatformWorld oldWorld = r.world();
            boolean fromFactory = r.hasFactoryWorld();
            try {
                if (cfg.archiveEnabled()) {
                    try {
                        r.saveFastSnapshotDual();
                    } catch (Throwable t) {
                        log("Region " + r.id() + " close fast snapshot warning: " + t);
                    }
                }
                r.unloadInternal(cfg.archiveEnabled());
            } catch (Throwable t) {
                log("Region " + r.id() + " close warning: " + t);
            }
            if (fromFactory && oldWorld != null) {
                PlatformWorldFactory f;
                synchronized (this) {
                    f = worldFactory;
                }
                if (f != null) {
                    try {
                        f.release(oldWorld);
                    } catch (Throwable ignored) {
                    }
                }
            }
        }
        try {
            perf.shutdown();
        } catch (Throwable ignored) {
        }
        log.accept("Starbeam platform service closed: regions=" + snapshot.size());
    }

    public boolean isClosed() {
        synchronized (this) {
            return closed;
        }
    }
}
