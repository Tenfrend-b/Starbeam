package dev.starbeam.paper;

import dev.starbeam.engine.SealEngine;
import static dev.starbeam.paper.Messages.tr;
import dev.starbeam.engine.bench.EngineBench;
import dev.starbeam.paper.api.SealQueryResult;
import dev.starbeam.paper.api.BlockStateOracle;
import dev.starbeam.paper.api.StarbeamAPI;
import org.bukkit.Location;
import org.bukkit.Material;
import org.bukkit.command.Command;
import org.bukkit.command.CommandExecutor;
import org.bukkit.command.CommandSender;
import org.bukkit.command.TabCompleter;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Locale;

public final class StarbeamCommand implements CommandExecutor, TabCompleter {
    private static final List<String> SUBS = List.of("status", "groups", "at", "set", "break", "build",
            "selftest", "audit", "auditdeep", "save", "saveregion", "saveall",
            "archivecheck", "archiveload", "island", "bench", "reload",
            "runtime", "sbm-save", "sbm-verify", "sbm-load", "sbm-info", "regions", "region", "oracle", "notify", "perf",
            "glass", "viz", "api", "help");
    private static final List<String> BUILDS = List.of("room5", "room9", "two", "s1", "clear");
    private static final List<String> REGION_ACTIONS = List.of("list", "info", "load", "unload", "reload",
            "loadall", "unloadall", "save", "saveall", "saveunload", "saveunloadall", "create", "remove");
    private final StarbeamPlugin plugin;
    private final StarbeamService service;
    private final GroupVisualizer visualizer;
    private BlockStateOracle demoOracle;

    public StarbeamCommand(StarbeamPlugin plugin, StarbeamService service) {
        this.plugin = plugin;
        this.service = service;
        this.visualizer = new GroupVisualizer(plugin, service);
    }

    private void send(CommandSender sender, String s) {
        sender.sendMessage("[Starbeam] " + s);
    }

    @Override
    public boolean onCommand(CommandSender sender, Command command, String label, String[] args) {
        if (plugin.scheduler().isFolia() && !plugin.scheduler().isGlobalTickThread()) {
            // Folia player commands run on the player's region thread. The whole command body
            // (engine queries, world reads/writes, archive I/O) is coordinated from the global
            // thread; RegionService routes every world access back to the owning region thread.
            // Commands from console/global tick thread (or Paper's main thread) run inline below.
            final String[] copy = args == null ? new String[0] : args.clone();
            plugin.scheduler().run(() -> executeCommand(sender, command, label, copy));
            return true;
        }
        return executeCommand(sender, command, label, args);
    }

    private boolean executeCommand(CommandSender sender, Command command, String label, String[] args) {
        try {
            if (args.length == 0 || args[0].equalsIgnoreCase("help")) {
                help(sender);
                return true;
            }
            String sub = args[0].toLowerCase(Locale.ROOT);
            switch (sub) {
                case "status" -> {
                    send(sender, service.statusLine());
                    SealEngine.BatchResult r = service.lastResult();
                    if (r != null) {
                        // New key (v11): existing 1.0 plugins/Starbeam/lang/*.yml overrides still
                        // carry the old reroot wording/placeholder layout for cmd.status.last_batch;
                        // a fresh key lets the bundled 1.1 text win over those stale overrides.
                        send(sender, tr("cmd.status.last_batch_v11", r.actualToggles, r.addedA, r.removedA,
                                r.splits, r.merges, r.floodRuns, r.pagesRebuilt, r.bDirtyGroups,
                                String.format(Locale.ROOT, "%.3f", r.nanos / 1e6)));
                    }
                    send(sender, tr("cmd.status.last_build", service.lastBuild()));
                }
                case "groups" -> {
                    int limit = args.length > 1 ? parseInt(args[1], 20) : 20;
                    for (String line : service.groupLines(limit)) {
                        send(sender, line);
                    }
                }
                case "at" -> {
                    if (args.length < 4) {
                        send(sender, tr("cmd.at.usage"));
                        return true;
                    }
                    int x = parseInt(args[1], 0), y = parseInt(args[2], 0), z = parseInt(args[3], 0);
                    for (String line : service.describePoint(x, y, z)) {
                        send(sender, line);
                    }
                }
                case "set" -> {
                    if (args.length < 5) {
                        send(sender, tr("cmd.set.usage"));
                        return true;
                    }
                    Material m = Material.matchMaterial(args[4]);
                    if (m == null || !m.isBlock()) {
                        send(sender, tr("cmd.set.unknown_material", args[4]));
                        return true;
                    }
                    int x = parseInt(args[1], 0), y = parseInt(args[2], 0), z = parseInt(args[3], 0);
                    SealEngine.BatchResult r = service.setSingleBlock(x, y, z, m);
                    send(sender, tr("cmd.set.done", m, x, y, z, summary(r)));
                }
                case "break" -> {
                    if (args.length < 4) {
                        send(sender, tr("cmd.break.usage"));
                        return true;
                    }
                    int x = parseInt(args[1], 0), y = parseInt(args[2], 0), z = parseInt(args[3], 0);
                    SealEngine.BatchResult r = service.setSingleBlock(x, y, z, Material.AIR);
                    send(sender, tr("cmd.break.done", x, y, z, summary(r)));
                }
                case "build" -> {
                    if (args.length < 2) {
                        send(sender, tr("cmd.build.usage", String.join("|", BUILDS)));
                        return true;
                    }
                    String scenario = args[1].toLowerCase(Locale.ROOT);
                    int cx = service.testX(), cy = service.testY(), cz = service.testZ();
                    SealEngine.BatchResult r;
                    switch (scenario) {
                        case "room5" -> r = service.buildRoom5(cx, cy, cz);
                        case "room9" -> r = service.buildRoom9(cx, cy, cz);
                        case "two" -> r = service.buildTwoRooms(cx, cy, cz);
                        case "s1" -> r = service.buildS1(cx, cy, cz);
                        case "clear" -> r = service.clearArea(cx, cy, cz, 8);
                        default -> {
                            send(sender, tr("cmd.build.unknown", scenario));
                            return true;
                        }
                    }
                    service.setLastBuild(scenario);
                    send(sender, tr("cmd.build.done", scenario, cx, cy, cz, summary(r)));
                    for (String line : service.groupLines(8)) {
                        send(sender, line);
                    }
                }
                case "selftest" -> {
                    SelfTest test = new SelfTest(service);
                    for (String line : test.run()) {
                        send(sender, line);
                    }
                }
                case "audit" -> {
                    // Diagnostics can take seconds on a multi-million-cell group; never run them
                    // on the server main/global region thread (watchdog warnings / stalled ticks).
                    // Folia: AsyncScheduler.runNow for the audit, then GlobalRegionScheduler.run to
                    // deliver the answer; Paper/Spigot/Purpur/Bukkit: async task + runTask.
                    send(sender, tr("cmd.audit.started"));
                    plugin.scheduler().runAsync(() -> {
                        SealEngine.Verification v = service.audit();
                        String line = tr("cmd.audit", v, service.statusLine());
                        plugin.getLogger().info(line);
                        plugin.scheduler().run(() -> send(sender, line));
                    });
                }
                case "auditdeep" -> {
                    send(sender, tr("cmd.audit.started"));
                    plugin.scheduler().runAsync(() -> {
                        SealEngine.Verification v = service.audit();
                        boolean deep = service.auditDeep();
                        String line = tr("cmd.auditdeep", v, deep ? "MATCH" : "DIFF");
                        plugin.getLogger().info(line);
                        plugin.scheduler().run(() -> send(sender, line));
                    });
                }
                case "save" -> send(sender, service.saveArchive(args.length > 1 ? args[1] : null));
                case "saveregion" -> {
                    // Save-only lifecycle path: writes the dual fast snapshot (hot + .gz), keeps the region loaded.
                    StarbeamService.RegionSaveResult res = service.saveRegion(args.length > 1 ? args[1] : null);
                    send(sender, res.line());
                }
                case "saveall" -> {
                    List<StarbeamService.RegionSaveResult> results = service.saveAllRegions();
                    if (results.isEmpty()) {
                        send(sender, tr("region.save.no_loaded"));
                    } else {
                        for (StarbeamService.RegionSaveResult res : results) {
                            send(sender, res.line());
                        }
                    }
                }
                case "archivecheck" -> send(sender, service.checkArchive(args.length > 1 ? args[1] : null));
                case "archiveload" -> send(sender, service.loadArchive(args.length > 1 ? args[1] : null));
                case "sbm-save" -> send(sender, service.saveSbm(args.length > 1 ? args[1] : null));
                case "sbm-verify" -> send(sender, service.verifySbm(args.length > 1 ? args[1] : null));
                case "sbm-load" -> send(sender, service.loadSbm(args.length > 1 ? args[1] : null));
                case "sbm-info" -> send(sender, service.sbmInfo(args.length > 1 ? args[1] : null));
                case "regions" -> {
                    for (String line : service.regionLines()) {
                        send(sender, line);
                    }
                }
                case "region" -> {
                    if (args.length < 2) {
                        send(sender, tr("cmd.region.usage"));
                        return true;
                    }
                    String action = args[1].toLowerCase(Locale.ROOT);
                    switch (action) {
                        case "list" -> {
                            for (String line : service.regionLines()) send(sender, line);
                        }
                        case "load" -> {
                            if (args.length < 3) { send(sender, tr("cmd.region.load.usage")); return true; }
                            send(sender, service.loadRegion(args[2]));
                        }
                        case "unload" -> {
                            if (args.length < 3) { send(sender, tr("cmd.region.unload.usage")); return true; }
                            send(sender, service.unloadRegion(args[2]));
                        }
                        case "save" -> {
                            if (args.length < 3) { send(sender, tr("cmd.region.save.usage")); return true; }
                            send(sender, service.saveRegion(args[2]).line());
                        }
                        case "saveall" -> {
                            List<StarbeamService.RegionSaveResult> results = service.saveAllRegions();
                            if (results.isEmpty()) {
                                send(sender, tr("region.save.no_loaded"));
                            } else {
                                for (StarbeamService.RegionSaveResult res : results) {
                                    send(sender, res.line());
                                }
                            }
                        }
                        case "saveunload" -> {
                            if (args.length < 3) { send(sender, tr("cmd.region.save.usage")); return true; }
                            send(sender, service.saveAndUnloadRegion(args[2]));
                        }
                        case "saveunloadall" -> send(sender, service.saveAndUnloadAllRegions());
                        case "reload" -> {
                            if (args.length < 3) { send(sender, tr("cmd.region.reload.usage")); return true; }
                            send(sender, service.rebuildRegion(args[2]));
                        }
                        case "loadall" -> {
                            int ok = 0;
                            for (StarbeamService.Region r : service.regions()) {
                                if (!r.loaded() && r.service == null) {
                                    String res = service.loadRegion(r.id);
                                    if (r.service != null) ok++;
                                }
                            }
                            send(sender, tr("cmd.region.loadall", ok, service.regionSummaryLine()));
                        }
                        case "unloadall" -> send(sender, service.unloadAllRegions());
                        case "remove" -> {
                            if (args.length < 3) { send(sender, tr("cmd.region.remove.usage")); return true; }
                            send(sender, service.removeRegion(args[2]));
                        }
                        case "create" -> {
                            if (args.length < 9) {
                                send(sender, tr("cmd.region.create.usage"));
                                return true;
                            }
                            send(sender, service.createRegion(args[2], Integer.parseInt(args[3]), Integer.parseInt(args[4]),
                                    Integer.parseInt(args[5]), Integer.parseInt(args[6]), Integer.parseInt(args[7]),
                                    Integer.parseInt(args[8]), args.length > 9 ? args[9] : null));
                        }
                        case "info" -> {
                            if (args.length < 3) { send(sender, tr("cmd.region.info.usage")); return true; }
                            StarbeamService.Region r = service.regionById(args[2]);
                            if (r == null) {
                                send(sender, tr("cmd.region.no_such", args[2]));
                            } else {
                                send(sender, tr("cmd.region.info", r.id, r.boundsString(),
                                        r.service == null ? "UNLOADED" : r.service.statusLine(), r.owner, r.islandId));
                            }
                        }
                        default -> send(sender, tr("cmd.region.unknown_action", action));
                    }
                }
                case "api" -> {
                    StarbeamAPI api = StarbeamAPI.get();
                    if (api == null) {
                        send(sender, tr("cmd.api.not_registered"));
                    } else if (args.length >= 4) {
                        int x = Integer.parseInt(args[1]), y = Integer.parseInt(args[2]), z = Integer.parseInt(args[3]);
                        SealQueryResult q = api.query(service.world(), x, y, z);
                        send(sender, tr("cmd.api.query", x, y, z, q.verdict(), q.reason(), q.groupId(), q.groupSize(),
                                q.revision(), q.a(), q.barrier(), q.columnHitMask(),
                                // Pure location query: no world block read is needed here (on
                                // Folia this command runs on the global thread).
                                api.isSealed(new Location(service.world(), x, y, z))));
                    } else {
                        send(sender, tr("cmd.api.ok", api.revision(), api.epoch(), api.status(), api.groups().size(), api.regions().size()));
                    }
                }
                case "island" -> {
                    BentoBoxHook.IslandInfo info = service.island();
                    send(sender, tr("cmd.island", service.bentoAvailable(), info != null ? info : "none",
                            service.bentoAvailable() ? "" : " (" + service.bentoReason() + ")"));
                }
                case "oracle" -> {
                    String action = args.length > 1 ? args[1].toLowerCase(Locale.ROOT) : "status";
                    switch (action) {
                        case "status" -> {
                            send(sender, tr("cmd.oracle.status", service.takeoverActive() ? "ACTIVE" : "off", service.oracleStatsLine()));
                            for (BlockStateOracle o : service.blockStateOracles()) {
                                send(sender, tr("cmd.oracle.entry", o.getClass().getName(), o.priority()));
                            }
                        }
                        case "demo" -> {
                            String onOff = args.length > 2 ? args[2].toLowerCase(Locale.ROOT) : "on";
                            if (onOff.equals("off") || onOff.equals("disable")) {
                                if (demoOracle != null) {
                                    service.unregisterBlockStateOracle(demoOracle);
                                }
                                send(sender, tr("cmd.oracle.demo_off"));
                            } else {
                                if (demoOracle == null) {
                                    demoOracle = new DemoBarrierOracle();
                                }
                                if (!service.blockStateOracles().contains(demoOracle)) {
                                    service.registerBlockStateOracle(demoOracle, 0);
                                }
                                send(sender, tr("cmd.oracle.demo_on"));
                            }
                        }
                        case "clear", "off" -> {
                            service.clearBlockStateOracles();
                            demoOracle = null;
                            send(sender, tr("cmd.oracle.cleared"));
                        }
                        case "stats" -> send(sender, service.oracleStatsLine());
                        default -> send(sender, tr("cmd.oracle.usage"));
                    }
                }
                case "notify" -> {
                    // Diagnostic: feed already-changed world coordinates through the same event sync
                    // path that StarbeamListener / CoreProtectBridge / API.notifyBlocksChanged use.
                    if (args.length < 4) {
                        send(sender, tr("cmd.notify.usage"));
                        return true;
                    }
                    int nx = Integer.parseInt(args[1]), ny = Integer.parseInt(args[2]), nz = Integer.parseInt(args[3]);
                    List<int[]> one = List.of(new int[]{nx, ny, nz});
                    PlacementPerfTracker pt = service.perfTracker();
                    Material at = service.materialAt(nx, ny, nz);
                    if (pt != null && pt.enabled() && at != null) {
                        pt.onPlace(pt.target(), nx, ny, nz,
                                at, org.bukkit.Material.AIR);
                    }
                    // Route through the event bridge exactly like a Bukkit event / API notify:
                    // coalescing, quiescence gating and retry are handled there.
                    service.queueWorldSync(one);
                    send(sender, tr("cmd.notify.done", nx, ny, nz, service.oracleStatsLine()));
                }
                case "perf" -> {
                    PlacementPerfTracker pt = service.perfTracker();
                    String action = args.length > 1 ? args[1].toLowerCase(Locale.ROOT) : "report";
                    switch (action) {
                        case "status", "report" -> {
                            for (String line : pt.reportLines()) send(sender, line);
                        }
                        case "csv" -> send(sender, pt.writeReportCsv());
                        case "reset" -> { pt.reset(); send(sender, tr("cmd.perf.reset")); }
                        case "on" -> { pt.setEnabled(true); send(sender, tr("cmd.perf.on", pt.target())); }
                        case "off" -> { pt.setEnabled(false); send(sender, tr("cmd.perf.off")); }
                        case "track" -> {
                            if (args.length < 3) { send(sender, tr("cmd.perf.track.usage")); return true; }
                            pt.setTarget(args[2]);
                            pt.setEnabled(true);
                            send(sender, tr("cmd.perf.track", pt.target()));
                        }
                        default -> send(sender, tr("cmd.perf.usage"));
                    }
                }
                case "glass" -> {
                    int gx, gy, gz, gr = 48;
                    if (args.length >= 4) {
                        gx = Integer.parseInt(args[1]); gy = Integer.parseInt(args[2]); gz = Integer.parseInt(args[3]);
                        if (args.length >= 5) gr = parseInt(args[4], 48);
                    } else {
                        StarbeamService.Region pr = service.primaryRegion();
                        if (pr == null) {
                            send(sender, tr("cmd.glass.no_binding"));
                            return true;
                        }
                        gx = pr.originX + pr.sizeX / 2;
                        gy = pr.originY + pr.sizeY / 2;
                        gz = pr.originZ + pr.sizeZ / 2;
                        if (args.length >= 2) gr = parseInt(args[1], 48);
                    }
                    RegionService.GlassAudit a = service.auditGlass(gx, gy, gz, gr);
                    if (a == null) {
                        send(sender, tr("cmd.glass.no_loaded", gx, gy, gz));
                    } else {
                        for (String line : a.lines) send(sender, line);
                        if (a.foundGlass) {
                            send(sender, tr("cmd.glass.verdict", a.enclosedPassable, a.enclosedA, a.enclosedGhostAir,
                                    a.enclosedGhostOther, a.aNotEnclosed));
                        }
                    }
                }
                case "viz" -> {
                    if (args.length > 1 && args[1].equalsIgnoreCase("stop")) {
                        send(sender, visualizer.stop());
                    } else {
                        int vr = args.length > 1 ? parseInt(args[1], 24) : 24;
                        int vs = args.length > 2 ? parseInt(args[2], 30) : 30;
                        boolean ghosts = Arrays.stream(args).anyMatch("ghost"::equalsIgnoreCase);
                        send(sender, visualizer.start(sender, vr, vs, ghosts));
                    }
                }
                case "runtime" -> {
                    if (args.length > 1 && args[1].equalsIgnoreCase("pause")) {
                        service.runtime().pauseWorker();
                        send(sender, tr("cmd.runtime.paused", service.runtime().statsLine()));
                    } else if (args.length > 1 && args[1].equalsIgnoreCase("resume")) {
                        service.runtime().resumeWorker();
                        // Expedite a waiting coalescing retry: pending positions are diffed on the
                        // next tick after resume instead of waiting for the backoff delay.
                        service.wakeSyncBridge();
                        send(sender, tr("cmd.runtime.resumed", service.runtime().statsLine()));
                    } else {
                        send(sender, tr("cmd.runtime.info", service.runtime() == null ? "null" : service.runtime().statsLine()));
                        send(sender, tr("cmd.runtime.status", service.runtime() == null ? "null" : service.runtime().status()));
                        send(sender, tr("cmd.runtime.sync", service.syncBacklogLine()));
                        if (service.syncBridge() != null) {
                            send(sender, tr("cmd.runtime.coalesce", service.syncBridge().statsLine()));
                        }
                    }
                }
                case "bench" -> {
                    int side = args.length > 1 ? parseInt(args[1], 100) : 100;
                    int cycles = args.length > 2 ? parseInt(args[2], 1) : 1;
                    send(sender, tr("cmd.bench.started", side, cycles));
                    plugin.scheduler().runAsync(() -> {
                        try {
                            EngineBench.Result r = EngineBench.run(side, cycles, false);
                            String msg = "bench side=" + side + " A=" + r.aCount + " baselineIndexMs=" + r.baselineMs
                                    + " ops=" + r.opNanos.size()
                                    + String.format(Locale.ROOT, " p50=%.3fms p95=%.3fms p99=%.3fms max=%.3fms",
                                    r.percentile(0.5) / 1e6, r.percentile(0.95) / 1e6, r.percentile(0.99) / 1e6,
                                    r.percentile(1.0) / 1e6)
                                    + " heapMB=" + (r.usedBytes / (1024 * 1024)) + (r.error != null ? " ERROR=" + r.error : "");
                            plugin.getLogger().info(msg);
                        } catch (Throwable t) {
                            plugin.getLogger().severe("bench failed: " + t);
                            t.printStackTrace();
                        }
                    });
                }
                case "reload" -> {
                    service.rebuildBaseline();
                    send(sender, tr("cmd.reload.done", service.statusLine()));
                }
                default -> help(sender);
            }
            return true;
        } catch (Throwable t) {
            send(sender, tr("cmd.error", t));
            plugin.getLogger().severe("command error: " + t);
            t.printStackTrace();
            return true;
        }
    }

    private static int parseInt(String s, int def) {
        try {
            return Integer.parseInt(s);
        } catch (NumberFormatException e) {
            return def;
        }
    }

    private static String summary(SealEngine.BatchResult r) {
        if (r == null) return "not ready";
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

    private void help(CommandSender sender) {
        for (String line : Messages.get().lines("help.lines")) {
            send(sender, line);
        }
    }

    @Override
    public List<String> onTabComplete(CommandSender sender, Command command, String alias, String[] args) {
        if (args.length == 1) {
            List<String> out = new ArrayList<>();
            for (String s : SUBS) {
                if (s.startsWith(args[0].toLowerCase(Locale.ROOT))) out.add(s);
            }
            return out;
        }
        if (args.length == 2 && args[0].equalsIgnoreCase("build")) {
            List<String> out = new ArrayList<>();
            for (String s : BUILDS) {
                if (s.startsWith(args[1].toLowerCase(Locale.ROOT))) out.add(s);
            }
            return out;
        }
        if (args.length == 2 && args[0].equalsIgnoreCase("region")) {
            List<String> out = new ArrayList<>();
            for (String s : REGION_ACTIONS) {
                if (s.startsWith(args[1].toLowerCase(Locale.ROOT))) {
                    out.add(s);
                }
            }
            return out;
        }
        return List.of();
    }
}
