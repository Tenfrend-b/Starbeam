package dev.starbeam.platform.command;

import dev.starbeam.engine.SealEngine;
import dev.starbeam.engine.bench.EngineBench;
import dev.starbeam.platform.PlatformRegion;
import dev.starbeam.platform.PlatformService;
import dev.starbeam.platform.api.BlockKinds;
import dev.starbeam.platform.api.BlockStateOracle;
import dev.starbeam.platform.api.PlatformGroupInfo;
import dev.starbeam.platform.api.PlatformQueryResult;
import dev.starbeam.platform.api.PlatformVerdict;
import dev.starbeam.platform.audit.GlassHouseAudit;
import dev.starbeam.platform.audit.VisualizationData;
import dev.starbeam.platform.audit.VisualizationSink;
import dev.starbeam.platform.i18n.PlatformMessages;
import dev.starbeam.platform.perf.PlatformPerfTracker;

import java.io.IOException;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Locale;

/**
 * Loader-neutral admin command model: the shared port of Paper's {@code StarbeamCommand}. Adapters
 * only register the root {@code /starbeam} command (aliases optional) and forward
 * {@code (PlatformCommandSource, String[] args)} to {@link #execute} plus tab completion to
 * {@link #complete}; replies are already localised and prefixed with {@code [Starbeam] }.
 *
 * <p>Subcommands: {@code status groups at set break build selftest audit auditdeep save archivecheck
 * archiveload sbm-save sbm-verify sbm-load sbm-info regions region oracle notify perf glass viz api
 * runtime bench reload help}. Coordinates are host world coordinates in the source's world (or the
 * service default world for console); region ids can be passed where noted. Commands run synchronously
 * on the calling thread: use the server thread; {@code audit}/{@code auditdeep}/{@code bench}/
 * {@code selftest} may be moved to an async executor by the adapter (the shared layer performs no
 * scheduling of its own).</p>
 */
public final class PlatformCommandService {
    public static final String PERMISSION = PlatformCommandSource.PERMISSION;
    public static final List<String> SUBCOMMANDS = List.of("status", "groups", "at", "set", "break", "build",
            "selftest", "audit", "auditdeep", "save", "archivecheck", "archiveload", "bench", "reload",
            "runtime", "sbm-save", "sbm-verify", "sbm-load", "sbm-info", "regions", "region", "oracle",
            "notify", "perf", "glass", "viz", "api", "help");
    public static final List<String> BUILDS = List.of("room5", "room9", "two", "s1", "clear");
    private static final List<String> REGION_ACTIONS = List.of("list", "info", "load", "unload", "reload",
            "loadall", "unloadall", "create", "remove");
    private static final List<String> ORACLE_ACTIONS = List.of("status", "stats", "demo", "clear", "off");
    private static final List<String> PERF_ACTIONS = List.of("report", "status", "csv", "reset", "on", "off", "track");
    private static final List<String> RUNTIME_ACTIONS = List.of("pause", "resume");
    private static final List<String> VIZ_ARGS = List.of("stop", "ghost");

    private final PlatformService service;

    public PlatformCommandService(PlatformService service) {
        if (service == null) {
            throw new IllegalArgumentException("service");
        }
        this.service = service;
    }

    private static String tr(String key, Object... args) {
        return PlatformMessages.tr(key, args);
    }

    private void send(PlatformCommandSource source, String line) {
        if (line == null) {
            return;
        }
        for (String part : line.split("\n", -1)) {
            source.sendMessage("[Starbeam] " + part);
        }
    }

    public List<String> subcommands() {
        return SUBCOMMANDS;
    }

    /**
     * Executes one command invocation. Returns true when the command was handled (including
     * permission errors and unknown subcommands, which reply with help/usage). Never throws for
     * user errors; unexpected exceptions are reported to the sender via {@code cmd.error}.
     */
    public boolean execute(PlatformCommandSource source, String[] args) {
        if (source == null) {
            return false;
        }
        if (!source.hasPermission(PERMISSION)) {
            source.sendMessage("[Starbeam] " + tr("cmd.no_permission", PERMISSION));
            return true;
        }
        if (args == null) {
            args = new String[0];
        }
        String sourceWorld = source.worldName() == null || source.worldName().isBlank()
                ? service.config().defaultWorld() : source.worldName();
        try {
            if (args.length == 0 || args[0].equalsIgnoreCase("help")) {
                help(source);
                return true;
            }
            String sub = args[0].toLowerCase(Locale.ROOT);
            switch (sub) {
                case "status" -> cmdStatus(source);
                case "groups" -> {
                    int limit = args.length > 1 ? parseInt(args[1], 20) : 20;
                    String regionId = args.length > 2 ? args[2] : null;
                    List<String> lines;
                    if (regionId != null) {
                        PlatformRegion r = service.region(regionId);
                        if (r == null) {
                            send(source, tr("cmd.region.no_such", regionId));
                            return true;
                        }
                        lines = r.groupLines(limit);
                    } else {
                        lines = service.groupLines(limit);
                    }
                    for (String line : lines) {
                        send(source, line);
                    }
                }
                case "at" -> cmdAt(source, args, sourceWorld);
                case "set" -> cmdSet(source, args, sourceWorld);
                case "break" -> cmdBreak(source, args, sourceWorld);
                case "build" -> cmdBuild(source, args, sourceWorld);
                case "selftest" -> {
                    for (String line : new PlatformSelfTest(service).run(sourceWorld)) {
                        send(source, line);
                    }
                }
                case "audit" -> cmdAudit(source, false);
                case "auditdeep" -> cmdAudit(source, true);
                case "save" -> send(source, service.saveArchive(args.length > 1 ? args[1] : null));
                case "archivecheck" -> send(source, service.checkArchive(args.length > 1 ? args[1] : null));
                case "archiveload" -> send(source, service.loadArchive(args.length > 1 ? args[1] : null));
                case "sbm-save" -> send(source, service.saveSbm(args.length > 1 ? args[1] : null));
                case "sbm-verify" -> send(source, service.verifySbm(args.length > 1 ? args[1] : null));
                case "sbm-load" -> send(source, service.loadSbm(args.length > 1 ? args[1] : null));
                case "sbm-info" -> send(source, service.sbmInfo(args.length > 1 ? args[1] : null));
                case "regions" -> {
                    for (String line : service.regionLines()) {
                        send(source, line);
                    }
                }
                case "region" -> cmdRegion(source, args, sourceWorld);
                case "oracle" -> cmdOracle(source, args);
                case "notify" -> cmdNotify(source, args, sourceWorld);
                case "perf" -> cmdPerf(source, args);
                case "glass" -> cmdGlass(source, args, sourceWorld);
                case "viz" -> cmdViz(source, args, sourceWorld);
                case "api" -> cmdApi(source, args, sourceWorld);
                case "runtime" -> cmdRuntime(source, args);
                case "bench" -> cmdBench(source, args);
                case "reload" -> send(source, tr("cmd.reload.done", service.rebuildBaseline()));
                default -> help(source);
            }
            return true;
        } catch (Throwable t) {
            send(source, tr("cmd.error", t));
            service.log("Starbeam command error (" + source.name() + "): " + t);
            return true;
        }
    }

    // ------------------------------------------------------------------
    // subcommands
    // ------------------------------------------------------------------

    private void cmdStatus(PlatformCommandSource source) {
        send(source, service.statusLine());
        SealEngine.BatchResult r = service.lastResult();
        if (r != null) {
            send(source, tr("cmd.status.last_batch_v11", r.actualToggles, r.addedA, r.removedA, r.splits,
                    r.merges, r.floodRuns, r.pagesRebuilt, r.bDirtyGroups,
                    String.format(Locale.ROOT, "%.3f", r.nanos / 1e6)));
        }
        send(source, tr("cmd.status.last_build", service.lastBuild()));
    }

    private void cmdAt(PlatformCommandSource source, String[] args, String sourceWorld) {
        if (args.length < 4) {
            send(source, tr("cmd.at.usage"));
            return;
        }
        int x = parseInt(args[1], 0);
        int y = parseInt(args[2], 0);
        int z = parseInt(args[3], 0);
        String world = resolveWorld(sourceWorld, x, y, z);
        for (String line : service.describePoint(world, x, y, z)) {
            send(source, line);
        }
    }

    private void cmdSet(PlatformCommandSource source, String[] args, String sourceWorld) {
        if (args.length < 5) {
            send(source, tr("cmd.set.usage"));
            return;
        }
        int x = parseInt(args[1], 0);
        int y = parseInt(args[2], 0);
        int z = parseInt(args[3], 0);
        String block = args[4];
        String world = resolveWorld(sourceWorld, x, y, z);
        PlatformRegion r = service.regionAt(world, x, y, z);
        if (r == null) {
            send(source, tr("cmd.target.out_of_domain", x, y, z, world));
            return;
        }
        if (!r.isWritable()) {
            send(source, tr("cmd.edit.unsupported", r.id()));
            return;
        }
        SealEngine.BatchResult res = service.setSingleBlock(world, x, y, z, block);
        send(source, tr("cmd.set.done", block, x, y, z, summary(res)));
    }

    private void cmdBreak(PlatformCommandSource source, String[] args, String sourceWorld) {
        if (args.length < 4) {
            send(source, tr("cmd.break.usage"));
            return;
        }
        int x = parseInt(args[1], 0);
        int y = parseInt(args[2], 0);
        int z = parseInt(args[3], 0);
        String world = resolveWorld(sourceWorld, x, y, z);
        PlatformRegion r = service.regionAt(world, x, y, z);
        if (r == null) {
            send(source, tr("cmd.target.out_of_domain", x, y, z, world));
            return;
        }
        if (!r.isWritable()) {
            send(source, tr("cmd.edit.unsupported", r.id()));
            return;
        }
        SealEngine.BatchResult res = service.breakBlock(world, x, y, z);
        send(source, tr("cmd.break.done", x, y, z, summary(res)));
    }

    private void cmdBuild(PlatformCommandSource source, String[] args, String sourceWorld) {
        if (args.length < 2) {
            send(source, tr("cmd.build.usage", String.join("|", BUILDS)));
            return;
        }
        String scenario = args[1].toLowerCase(Locale.ROOT);
        if (!BUILDS.contains(scenario)) {
            send(source, tr("cmd.build.unknown", scenario));
            return;
        }
        // Explicit coords: build <scenario> [x y z]; otherwise the test centre of the source world.
        PlatformRegion r;
        int cx;
        int cy;
        int cz;
        if (args.length >= 5) {
            cx = parseInt(args[2], 0);
            cy = parseInt(args[3], 0);
            cz = parseInt(args[4], 0);
            String world = resolveWorld(sourceWorld, cx, cy, cz);
            r = service.regionAt(world, cx, cy, cz);
            if (r != null) {
                sourceWorld = world;
            }
        } else {
            r = service.testRegion(sourceWorld);
            if (r == null) {
                send(source, tr("cmd.region.no_loaded_status", service.regionSummaryLine()));
                return;
            }
            cx = r.spec().testX();
            cy = r.spec().testY();
            cz = r.spec().testZ();
        }
        if (r == null) {
            send(source, tr("cmd.target.out_of_domain", cx, cy, cz, sourceWorld));
            return;
        }
        if (!r.isWritable()) {
            send(source, tr("cmd.edit.unsupported", r.id()));
            return;
        }
        SealEngine.BatchResult res = service.build(scenario, r.worldName(), cx, cy, cz);
        service.setLastBuild(scenario);
        send(source, tr("cmd.build.done", scenario, cx, cy, cz, summary(res)));
        for (String line : r.groupLines(8)) {
            send(source, line);
        }
    }

    private void cmdAudit(PlatformCommandSource source, boolean deep) {
        send(source, tr("cmd.audit.started"));
        boolean any = false;
        for (PlatformRegion r : service.regions()) {
            if (!r.isLoaded()) {
                continue;
            }
            any = true;
            SealEngine.Verification v = r.audit();
            if (deep) {
                boolean match = r.auditDeep();
                String line = tr("cmd.auditdeep", v, match ? "MATCH" : "DIFF");
                send(source, "[" + r.id() + "] " + line);
                service.log("auditdeep [" + r.id() + "]: " + line);
            } else {
                String line = tr("cmd.audit", v, r.statusLine());
                send(source, "[" + r.id() + "] " + line);
                service.log("audit [" + r.id() + "]: " + line);
            }
        }
        if (!any) {
            send(source, tr("region.no_loaded_status", service.regionSummaryLine()));
        }
    }

    private void cmdRegion(PlatformCommandSource source, String[] args, String sourceWorld) {
        if (args.length < 2) {
            send(source, tr("cmd.region.usage"));
            return;
        }
        String action = args[1].toLowerCase(Locale.ROOT);
        switch (action) {
            case "list" -> {
                for (String line : service.regionLines()) {
                    send(source, line);
                }
            }
            case "load" -> {
                if (args.length < 3) {
                    send(source, tr("cmd.region.load.usage"));
                    return;
                }
                send(source, service.loadRegion(args[2]));
            }
            case "unload" -> {
                if (args.length < 3) {
                    send(source, tr("cmd.region.unload.usage"));
                    return;
                }
                send(source, service.unloadRegion(args[2]));
            }
            case "reload" -> {
                if (args.length < 3) {
                    send(source, tr("cmd.region.reload.usage"));
                    return;
                }
                send(source, service.reloadRegion(args[2]));
            }
            case "loadall" -> {
                int ok = 0;
                for (PlatformRegion r : service.regions()) {
                    if (!r.isLoaded()) {
                        String res = service.loadRegion(r.id());
                        if (r.isLoaded()) {
                            ok++;
                        }
                    }
                }
                send(source, tr("cmd.region.loadall", ok, service.regionSummaryLine()));
            }
            case "unloadall" -> send(source, service.unloadAllRegions());
            case "remove" -> {
                if (args.length < 3) {
                    send(source, tr("cmd.region.remove.usage"));
                    return;
                }
                send(source, service.removeRegion(args[2]));
            }
            case "create" -> {
                if (args.length < 9) {
                    send(source, tr("cmd.region.create.usage"));
                    return;
                }
                String owner = args.length > 9 ? args[9] : null;
                send(source, service.createRegion(source.worldName() == null ? sourceWorld : source.worldName(),
                        args[2], Integer.parseInt(args[3]), Integer.parseInt(args[4]), Integer.parseInt(args[5]),
                        Integer.parseInt(args[6]), Integer.parseInt(args[7]), Integer.parseInt(args[8]), owner));
            }
            case "info" -> {
                if (args.length < 3) {
                    send(source, tr("cmd.region.info.usage"));
                    return;
                }
                PlatformRegion r = service.region(args[2]);
                if (r == null) {
                    send(source, tr("cmd.region.no_such", args[2]));
                } else {
                    send(source, tr("cmd.region.info", r.id(), r.spec().boundsString(),
                            r.isLoaded() ? r.statusLine() : "UNLOADED", String.valueOf(r.spec().owner()),
                            String.valueOf(r.spec().islandId())));
                }
            }
            default -> send(source, tr("cmd.region.unknown_action", action));
        }
    }

    private void cmdOracle(PlatformCommandSource source, String[] args) {
        String action = args.length > 1 ? args[1].toLowerCase(Locale.ROOT) : "status";
        switch (action) {
            case "status" -> {
                send(source, tr("cmd.oracle.status", service.isTakeoverMode() ? "ACTIVE" : "off",
                        service.oracleStatsLine()));
                for (BlockStateOracle o : service.blockStateOracles()) {
                    send(source, tr("cmd.oracle.entry", o.getClass().getName(), o.priority()));
                }
            }
            case "demo" -> {
                String onOff = args.length > 2 ? args[2].toLowerCase(Locale.ROOT) : "on";
                if (onOff.equals("off") || onOff.equals("disable")) {
                    service.clearDemoOracle();
                    send(source, tr("cmd.oracle.demo_off"));
                } else {
                    service.registerDemoOracle();
                    send(source, tr("cmd.oracle.demo_on"));
                }
            }
            case "clear", "off" -> {
                service.clearBlockStateOracles();
                send(source, tr("cmd.oracle.cleared"));
            }
            case "stats" -> send(source, service.oracleStatsLine());
            default -> send(source, tr("cmd.oracle.usage"));
        }
    }

    private void cmdNotify(PlatformCommandSource source, String[] args, String sourceWorld) {
        if (args.length < 4) {
            send(source, tr("cmd.notify.usage"));
            return;
        }
        int nx = Integer.parseInt(args[1]);
        int ny = Integer.parseInt(args[2]);
        int nz = Integer.parseInt(args[3]);
        String world = resolveWorld(sourceWorld, nx, ny, nz);
        boolean queued = service.notifyBlockChanged(world, nx, ny, nz);
        if (!queued) {
            send(source, tr("cmd.target.out_of_domain", nx, ny, nz, world));
            return;
        }
        send(source, tr("cmd.notify.done", nx, ny, nz, service.oracleStatsLine()));
    }

    private void cmdPerf(PlatformCommandSource source, String[] args) {
        PlatformPerfTracker pt = service.perf();
        String action = args.length > 1 ? args[1].toLowerCase(Locale.ROOT) : "report";
        switch (action) {
            case "status", "report" -> {
                for (String line : pt.reportLines()) {
                    send(source, line);
                }
            }
            case "csv" -> send(source, pt.writeReportCsv());
            case "reset" -> {
                pt.reset();
                send(source, tr("cmd.perf.reset"));
            }
            case "on" -> {
                pt.setEnabled(true);
                send(source, tr("cmd.perf.on", pt.target()));
            }
            case "off" -> {
                pt.setEnabled(false);
                send(source, tr("cmd.perf.off"));
            }
            case "track" -> {
                if (args.length < 3) {
                    send(source, tr("cmd.perf.track.usage"));
                    return;
                }
                pt.setTarget(args[2]);
                pt.setEnabled(true);
                send(source, tr("cmd.perf.track", pt.target()));
            }
            default -> send(source, tr("cmd.perf.usage"));
        }
    }

    private void cmdGlass(PlatformCommandSource source, String[] args, String sourceWorld) {
        int gx;
        int gy;
        int gz;
        int gr = 48;
        String world = sourceWorld;
        if (args.length >= 4) {
            gx = Integer.parseInt(args[1]);
            gy = Integer.parseInt(args[2]);
            gz = Integer.parseInt(args[3]);
            if (args.length >= 5) {
                gr = parseInt(args[4], 48);
            }
            world = resolveWorld(sourceWorld, gx, gy, gz);
        } else {
            PlatformRegion pr = service.testRegion(sourceWorld);
            if (pr == null) {
                send(source, tr("cmd.glass.no_binding"));
                return;
            }
            gx = pr.spec().centerX();
            gy = pr.spec().centerY();
            gz = pr.spec().centerZ();
            if (args.length >= 2) {
                gr = parseInt(args[1], 48);
            }
        }
        GlassHouseAudit.Result a = service.auditGlass(world, gx, gy, gz, gr);
        if (a == null) {
            send(source, tr("cmd.glass.no_loaded", gx, gy, gz));
            return;
        }
        for (String line : a.lines) {
            send(source, line);
        }
        if (a.foundGlass) {
            send(source, tr("cmd.glass.verdict", a.enclosedPassable, a.enclosedA, a.enclosedGhostAir,
                    a.enclosedGhostOther, a.aNotEnclosed));
        }
    }

    private void cmdViz(PlatformCommandSource source, String[] args, String sourceWorld) {
        VisualizationSink sink = service.visualizationSink();
        if (args.length > 1 && args[1].equalsIgnoreCase("stop")) {
            if (sink == null) {
                send(source, tr("viz.stop_none"));
            } else {
                sink.stop(source);
                send(source, tr("viz.stopped", "stop"));
            }
            return;
        }
        int vr = args.length > 1 ? parseInt(args[1], 24) : 24;
        int vs = args.length > 2 ? parseInt(args[2], 30) : 30;
        boolean ghosts = Arrays.stream(args).anyMatch("ghost"::equalsIgnoreCase);
        int cx;
        int cy;
        int cz;
        String world;
        if (source.isPlayer()) {
            cx = source.x();
            cy = source.y();
            cz = source.z();
            world = resolveWorld(sourceWorld, cx, cy, cz);
        } else {
            PlatformRegion r = service.testRegion(sourceWorld);
            if (r == null) {
                send(source, tr("cmd.glass.no_binding"));
                return;
            }
            cx = r.spec().centerX();
            cy = r.spec().centerY();
            cz = r.spec().centerZ();
            world = r.worldName();
        }
        VisualizationData data = service.buildVisualization(service.regionAt(world, cx, cy, cz), cx, cy, cz,
                vr, vs, ghosts);
        if (sink != null) {
            sink.show(source, data);
            send(source, tr("viz.start", 1, data.radius(), data.seconds(), data.aCells().size(),
                    ghosts ? " redGhost=" + data.ghosts().size() : ""));
        } else {
            send(source, tr("cmd.viz.data_only", data.aCells().size(), data.ghosts().size()));
            for (String line : data.lines()) {
                send(source, line);
            }
        }
    }

    private void cmdApi(PlatformCommandSource source, String[] args, String sourceWorld) {
        PlatformRegion region = service.regionForSource(source);
        if (args.length >= 4) {
            int x = Integer.parseInt(args[1]);
            int y = Integer.parseInt(args[2]);
            int z = Integer.parseInt(args[3]);
            String world = resolveWorld(sourceWorld, x, y, z);
            PlatformRegion r = service.regionAt(world, x, y, z);
            if (r == null) {
                send(source, tr("cmd.target.out_of_domain", x, y, z, world));
                return;
            }
            PlatformQueryResult q = service.query(world, x, y, z);
            send(source, tr("cmd.api.query", x, y, z, q.verdict(), q.reason(), q.groupId(), q.groupSize(),
                    q.revision(), q.a(), q.barrier(), q.columnHitMask(), q.isSealed()));
        } else if (region == null) {
            send(source, tr("region.no_loaded_status", service.regionSummaryLine()));
        } else {
            send(source, tr("cmd.api.ok", region.revision(), region.epoch(), region.status(),
                    service.groups().size(), service.regions().size()));
        }
    }

    private void cmdRuntime(PlatformCommandSource source, String[] args) {
        String action = args.length > 1 ? args[1].toLowerCase(Locale.ROOT) : "info";
        if (action.equals("pause")) {
            boolean any = false;
            String stats = "no loaded region";
            for (PlatformRegion r : service.regions()) {
                if (r.isLoaded() && r.host() != null) {
                    r.host().pauseWorker();
                    any = true;
                    stats = r.host().stats();
                    break;
                }
            }
            send(source, tr("cmd.runtime.paused", stats));
        } else if (action.equals("resume")) {
            String stats = "no loaded region";
            for (PlatformRegion r : service.regions()) {
                if (r.isLoaded() && r.host() != null) {
                    r.host().resumeWorker();
                    stats = r.host().stats();
                }
            }
            service.wakeSyncBridge();
            send(source, tr("cmd.runtime.resumed", stats));
        } else {
            PlatformRegion s = service.activeRegion();
            if (s == null || !s.isLoaded() || s.host() == null) {
                send(source, tr("region.no_loaded_status", service.regionSummaryLine()));
                return;
            }
            send(source, tr("cmd.runtime.info", s.host().stats()));
            send(source, tr("cmd.runtime.status", s.host().status()));
            send(source, tr("cmd.runtime.sync", service.syncBacklogLine()));
            send(source, tr("cmd.runtime.coalesce", service.bridgeStatsLine()));
        }
    }

    private void cmdBench(PlatformCommandSource source, String[] args) {
        int side = args.length > 1 ? parseInt(args[1], 100) : 100;
        int cycles = args.length > 2 ? parseInt(args[2], 1) : 1;
        send(source, tr("cmd.bench.started", side, cycles));
        EngineBench.Result r = EngineBench.run(side, cycles, false);
        String msg = "bench side=" + side + " A=" + r.aCount + " baselineIndexMs=" + r.baselineMs
                + " ops=" + r.opNanos.size()
                + String.format(Locale.ROOT, " p50=%.3fms p95=%.3fms p99=%.3fms max=%.3fms",
                r.percentile(0.5) / 1e6, r.percentile(0.95) / 1e6, r.percentile(0.99) / 1e6,
                r.percentile(1.0) / 1e6)
                + " heapMB=" + (r.usedBytes / (1024 * 1024)) + (r.error != null ? " ERROR=" + r.error : "");
        send(source, msg);
    }

    private void help(PlatformCommandSource source) {
        for (String line : PlatformMessages.lines("help.lines")) {
            send(source, line);
        }
    }

    /**
     * Resolves the world for a world-coordinate command: the source world when it covers the
     * position, else any world whose regions cover it (console convenience), else the source world.
     */
    private String resolveWorld(String sourceWorld, int x, int y, int z) {
        if (service.regionAt(sourceWorld, x, y, z) != null) {
            return sourceWorld;
        }
        for (PlatformRegion r : service.regions()) {
            if (r.spec().containsWorld(x, y, z)) {
                return r.spec().world();
            }
        }
        return sourceWorld;
    }

    private static int parseInt(String s, int def) {
        try {
            return Integer.parseInt(s);
        } catch (NumberFormatException e) {
            return def;
        }
    }

    private static String summary(SealEngine.BatchResult r) {
        if (r == null) {
            return "not ready";
        }
        return "toggles=" + r.actualToggles + " A+" + r.addedA + " A-" + r.removedA
                + " splitAttempts=" + r.splitAttempts + " splits=" + r.splits + " merges=" + r.merges
                + " floodRuns=" + r.floodRuns + " floodCells=" + r.floodVisitedCells
                + " floodPages=" + r.floodVisitedPages + " bulkComps=" + r.floodBulkComponents
                + " bulkPages=" + r.floodBulkPages + " complexPages=" + r.floodComplexPages
                + " pagesRebuilt=" + r.pagesRebuilt + " bDirtyGroups=" + r.bDirtyGroups
                + " fallbackFloods=" + r.fallbackFloods
                + " groups=" + r.groupsAfter + " A=" + r.aAfter
                + (r.fallbackReason != null ? " fallback=" + r.fallbackReason : "")
                + String.format(Locale.ROOT, " ms=%.3f", r.nanos / 1e6);
    }

    /** Tab completion for the shared command tree. */
    public List<String> complete(String[] args) {
        if (args == null || args.length == 0 || args.length == 1) {
            String prefix = args == null || args.length == 0 ? "" : args[0].toLowerCase(Locale.ROOT);
            List<String> out = new ArrayList<>();
            for (String s : SUBCOMMANDS) {
                if (s.startsWith(prefix)) {
                    out.add(s);
                }
            }
            return out;
        }
        String sub = args[0].toLowerCase(Locale.ROOT);
        String prefix = args[args.length - 1].toLowerCase(Locale.ROOT);
        List<String> pool = null;
        if (args.length == 2) {
            switch (sub) {
                case "build" -> pool = BUILDS;
                case "region" -> pool = REGION_ACTIONS;
                case "oracle" -> pool = ORACLE_ACTIONS;
                case "perf" -> pool = PERF_ACTIONS;
                case "runtime" -> pool = RUNTIME_ACTIONS;
                case "viz" -> pool = VIZ_ARGS;
                default -> pool = null;
            }
        } else if (args.length == 3 && sub.equals("region")
                && (args[1].equalsIgnoreCase("load") || args[1].equalsIgnoreCase("unload")
                || args[1].equalsIgnoreCase("reload") || args[1].equalsIgnoreCase("remove")
                || args[1].equalsIgnoreCase("info"))) {
            pool = new ArrayList<>();
            for (PlatformRegion r : service.regions()) {
                pool.add(r.id());
            }
        } else if (sub.equals("groups") || sub.equals("save") || sub.equals("archivecheck")
                || sub.equals("archiveload") || sub.equals("sbm-save") || sub.equals("sbm-verify")
                || sub.equals("sbm-load") || sub.equals("sbm-info")) {
            if (args.length == 2 && !sub.equals("groups")) {
                pool = new ArrayList<>();
                for (PlatformRegion r : service.regions()) {
                    pool.add(r.id());
                }
            } else if (args.length == 3 && sub.equals("groups")) {
                pool = new ArrayList<>();
                for (PlatformRegion r : service.regions()) {
                    pool.add(r.id());
                }
            }
        } else if (args.length == 2 && sub.equals("oracle") && prefix.equals("demo")) {
            pool = List.of("on", "off");
        }
        if (pool == null) {
            return List.of();
        }
        List<String> out = new ArrayList<>();
        for (String s : pool) {
            if (s.toLowerCase(Locale.ROOT).startsWith(prefix)) {
                out.add(s);
            }
        }
        return out;
    }
}
