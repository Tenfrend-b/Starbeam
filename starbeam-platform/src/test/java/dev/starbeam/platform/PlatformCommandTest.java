package dev.starbeam.platform;

import dev.starbeam.platform.ServiceHarness.Backing;
import dev.starbeam.platform.api.PlatformVerdict;
import dev.starbeam.platform.command.PlatformCommandSource;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Shared admin command model ({@link dev.starbeam.platform.command.PlatformCommandService}):
 * help/status/regions/groups/at/api, set/break/build/selftest/audit/auditdeep/notify/runtime,
 * region management, oracle demo, perf, and permission handling — all driven through the same
 * {@link PlatformCommandSource} adapter implementations use.
 */
class PlatformCommandTest {
    private static final String OW = "test:overworld";
    private static final String STAGE = "test:stage";
    private static final String FREE = "test:free";

    private Backing ow;
    private Backing stage;
    private Backing free;
    private PlatformService service;

    private void start(Path dir) {
        ow = ServiceHarness.world(OW, 32, 32, 32);
        ow.buildBox(2, 2, 2, "minecraft:stone");
        ow.buildBox(18, 2, 2, "minecraft:stone");
        stage = ServiceHarness.world(STAGE, 48, 48, 48);
        free = ServiceHarness.world(FREE, 64, 64, 64);
        Map<String, Backing> backings = new LinkedHashMap<>();
        backings.put(OW, ow);
        backings.put(STAGE, stage);
        backings.put(FREE, free);
        service = new PlatformService(ServiceHarness.config(dir, STAGE).preload(true)
                .trackPlayer("alice").build());
        service.setWorldFactory(ServiceHarness.factory(backings, null));
        service.addRegion(ServiceHarness.spec("alpha", OW, 0, 0, 0, 16, 32, 32));
        service.addRegion(ServiceHarness.spec("beta", OW, 16, 0, 0, 16, 32, 32));
        service.addRegion(ServiceHarness.spec("stage", STAGE, 0, 0, 0, 48, 48, 48));
        service.addRegion(ServiceHarness.spec("free", FREE, 0, 0, 0, 16, 16, 16));
        service.init();
    }

    private List<String> run(String world, int x, int y, int z, String... args) {
        List<String> lines = new ArrayList<>();
        PlatformCommandSource src = PlatformCommandSource.of("tester", true, world, x, y, z, lines::add);
        assertTrue(service.commands().execute(src, args), "command must be handled: " + String.join(" ", args));
        return lines;
    }

    private static String joined(List<String> lines) {
        return String.join("\n", lines);
    }

    @Test
    void helpStatusRegionsGroupsAtApiAndPermissions(@TempDir Path dir) {
        start(dir);
        try {
            List<String> help = run(STAGE, 24, 24, 24, "help");
            assertTrue(help.size() > 5, "help lines from bundled en.yml: " + help);
            assertTrue(help.get(0).startsWith("[Starbeam] "), help.get(0));
            assertTrue(joined(help).contains("Starbeam commands"));
            assertTrue(joined(help).contains("sbm-save"));
            assertTrue(run(STAGE, 24, 24, 24).get(0).startsWith("[Starbeam] "), "empty args -> help");
            assertTrue(joined(run(STAGE, 24, 24, 24, "definitely-not-a-command")).contains("Starbeam commands"));

            // i18n keys resolve (not raw key names) even for new platform-only keys.
            String helpText = joined(help);
            assertFalse(helpText.contains("help.lines"), "raw key leaked: " + helpText);
            assertFalse(helpText.contains("cmd."), "raw cmd key leaked: " + helpText);

            String status = joined(run(STAGE, 24, 24, 24, "status"));
            assertTrue(status.contains("mode=multi"), status);
            assertTrue(status.contains("region=alpha"), status);
            assertTrue(status.contains("epoch=1"), status);
            assertTrue(status.contains("coalesce:"), status);
            assertTrue(status.contains("lastBuild=-"), status);
            assertTrue(status.contains("status=RUNNING"), status);

            String regions = joined(run(STAGE, 24, 24, 24, "regions"));
            assertTrue(regions.contains("mode=multi regions=4"), regions);
            for (String id : List.of("alpha", "beta", "stage", "free")) {
                assertTrue(regions.contains(id + " LOADED bounds="), "region line for " + id + ": " + regions);
            }
            assertTrue(regions.contains("oracle=off"), regions);

            String groups = joined(run(STAGE, 24, 24, 24, "groups"));
            assertTrue(groups.contains("region=alpha groups=1 A=125"), groups);
            assertTrue(groups.contains("region=beta groups=1 A=125"), groups);
            assertTrue(groups.contains("region=stage groups=0 A=0"), groups);
            assertTrue(groups.contains("SEALED size=125"), groups);
            String limited = joined(run(STAGE, 24, 24, 24, "groups", "1"));
            assertTrue(limited.contains("region=alpha"), limited);
            String betaOnly = joined(run(STAGE, 24, 24, 24, "groups", "5", "beta"));
            assertTrue(betaOnly.contains("region=beta groups=1"), betaOnly);
            assertFalse(betaOnly.contains("region=alpha"), betaOnly);
            assertTrue(joined(run(STAGE, 24, 24, 24, "groups", "5", "nope")).contains("no such region"));

            // at: world coordinates routed to the covering region in the source world.
            String atAlpha = joined(run(OW, 0, 0, 0, "at", "5", "5", "5"));
            assertTrue(atAlpha.contains("world=(5,5,5) local=(5,5,5) region=alpha"), atAlpha);
            assertTrue(atAlpha.contains("verdict=SEALED"), atAlpha);
            assertTrue(atAlpha.contains("group=0 groupSize=125"), atAlpha);
            assertTrue(atAlpha.contains("A (star-closed air) member"), atAlpha);
            String atBeta = joined(run(OW, 0, 0, 0, "at", "21", "5", "5"));
            assertTrue(atBeta.contains("world=(21,5,5) local=(5,5,5) region=beta"), atBeta);
            String atWall = joined(run(OW, 0, 0, 0, "at", "2", "5", "5"));
            assertTrue(atWall.contains("barrier=true"), atWall);
            assertTrue(atWall.contains("TARGET_NOT_PASSABLE"), atWall);
            assertTrue(atWall.contains("touches groups g0"), atWall);
            assertTrue(joined(run(OW, 0, 0, 0, "at", "99", "0", "0")).contains("no region covers (99,0,0)"),
                    joined(run(OW, 0, 0, 0, "at", "99", "0", "0")));
            assertTrue(joined(run(OW, 0, 0, 0, "at", "1", "2")).contains("usage: /starbeam at"));
            // A console source whose world does not cover the point can still address a coordinate
            // covered by a region in another world (resolved by coverage): (24,24,24) is inside the
            // stage region but outside the free region.
            String atCrossWorld = joined(run(FREE, 0, 0, 0, "at", "40", "40", "40"));
            assertTrue(atCrossWorld.contains("region=stage"), "world resolved by region coverage: " + atCrossWorld);
            assertTrue(atCrossWorld.contains("world=(40,40,40)"), atCrossWorld);

            // api: service summary and a concrete world-coordinate query.
            String apiSummary = joined(run(OW, 0, 0, 0, "api"));
            assertTrue(apiSummary.contains("API service OK: revision=0 epoch=1 status=RUNNING"), apiSummary);
            assertTrue(apiSummary.contains("groups=2"), apiSummary);
            assertTrue(apiSummary.contains("regions=4"), apiSummary);
            String apiQuery = joined(run(OW, 0, 0, 0, "api", "5", "5", "5"));
            assertTrue(apiQuery.contains("API query(5,5,5): SEALED"), apiQuery);
            assertTrue(apiQuery.contains("sealed=true"), apiQuery);
            assertTrue(apiQuery.contains("group=0 size=125 rev=0"), apiQuery);
            String apiWall = joined(run(OW, 0, 0, 0, "api", "2", "5", "5"));
            assertTrue(apiWall.contains("API query(2,5,5): OPEN reason=TARGET_NOT_PASSABLE"), apiWall);
            assertTrue(apiWall.contains("sealed=false"), apiWall);
            assertTrue(joined(run(OW, 0, 0, 0, "api", "99", "0", "0")).contains("does not cover")
                    || joined(run(OW, 0, 0, 0, "api", "99", "0", "0")).contains("out of domain")
                    || joined(run(OW, 0, 0, 0, "api", "99", "0", "0")).contains("no region"));

            // Permission: non-admin senders are refused; tab completion covers the tree.
            List<String> denied = new ArrayList<>();
            PlatformCommandSource guest = PlatformCommandSource.of("guest", false, STAGE, 24, 24, 24, denied::add);
            assertTrue(service.commands().execute(guest, new String[]{"status"}));
            assertTrue(joined(denied).contains("permission"), joined(denied));
            assertTrue(joined(denied).contains("starbeam.admin"), joined(denied));
            List<String> root = service.commands().complete(new String[]{""});
            assertTrue(root.containsAll(List.of("status", "groups", "at", "set", "break", "build", "selftest",
                    "audit", "auditdeep", "save", "archivecheck", "archiveload", "sbm-save", "sbm-verify",
                    "sbm-load", "sbm-info", "regions", "region", "oracle", "notify", "perf", "glass", "viz",
                    "api", "runtime", "bench", "reload", "help")), root.toString());
            assertEquals(List.of("room5", "room9"), service.commands().complete(new String[]{"build", "room"}));
            assertTrue(service.commands().complete(new String[]{"region", "lo"}).containsAll(List.of("load", "loadall")));
            assertTrue(service.commands().complete(new String[]{"region", "load", "al"}).contains("alpha"));
            assertEquals(List.of("demo"), service.commands().complete(new String[]{"oracle", "d"}));
            assertTrue(service.commands().subcommands().contains("auditdeep"));
        } finally {
            service.close();
        }
    }

    @Test
    void editsBuildSelftestAuditNotifyAndRuntime(@TempDir Path dir) throws Exception {
        start(dir);
        try {
            // build room5 at the stage region's test centre (24,24,24).
            String built = joined(run(STAGE, 24, 24, 24, "build", "room5"));
            assertTrue(built.contains("build room5 at 24,24,24"), built);
            assertTrue(built.contains("A+27"), built);
            assertTrue(built.contains("groups=1 A=27"), built);
            assertTrue(built.contains("region=stage groups=1 A=27"), built);
            assertTrue(built.contains("g0 SEALED size=27"), built);
            assertEquals("room5", service.lastBuild());
            assertEquals(PlatformVerdict.SEALED, service.query(STAGE, 24, 24, 24).verdict());
            assertEquals(27, service.query(STAGE, 24, 24, 24).groupSize());
            // status now reports lastBuild=room5 and the last batch summary.
            String status = joined(run(STAGE, 24, 24, 24, "status"));
            assertTrue(status.contains("lastBuild=room5"), status);
            assertTrue(status.contains("lastBatch toggles="), status);

            String room9 = joined(run(STAGE, 24, 24, 24, "build", "room9"));
            assertTrue(room9.contains("groups=1 A=343"), room9);
            String two = joined(run(STAGE, 24, 24, 24, "build", "two"));
            assertTrue(two.contains("groups=2 A=18"), two);
            String s1 = joined(run(STAGE, 24, 24, 24, "build", "s1"));
            assertTrue(s1.contains("groups=1 A=1"), s1);
            assertTrue(s1.contains("OPEN size=1"), s1);
            String cleared = joined(run(STAGE, 24, 24, 24, "build", "clear"));
            assertTrue(cleared.contains("groups=0 A=0"), cleared);
            assertTrue(joined(run(STAGE, 24, 24, 24, "build", "nope")).contains("unknown build scenario: nope"));
            assertTrue(joined(run(STAGE, 24, 24, 24, "build")).contains("usage: /starbeam build"));

            // selftest after leaving a room5 in the test area (baseline must be taken after clean).
            assertTrue(joined(run(STAGE, 24, 24, 24, "build", "room5")).contains("groups=1 A=27"));
            List<String> selftest = run(STAGE, 24, 24, 24, "selftest");
            String st = joined(selftest);
            assertTrue(st.contains("SELFTEST PASS passed=8 failed=0"), st);
            assertTrue(st.contains("PASS room5: A=27, one SEALED group"), st);
            assertTrue(st.contains("PASS room5 break: A=24, OPEN"), st);
            assertTrue(st.contains("PASS two rooms: A=18, 2 SEALED groups"), st);
            assertTrue(st.contains("PASS door: A=19"), st);
            assertTrue(st.contains("PASS S1: A=1"), st);
            assertFalse(st.contains("FAIL"), st);
            // Repeat immediately: no stale baseline, still passes.
            assertTrue(joined(run(STAGE, 24, 24, 24, "selftest")).contains("SELFTEST PASS passed=8 failed=0"));

            // set / break through the adapter editor + host diff path.
            String set = joined(run(STAGE, 24, 24, 24, "set", "20", "20", "20", "STONE"));
            assertTrue(set.contains("set STONE at 20,20,20 -> toggles=1"), set);
            assertEquals(PlatformVerdict.OPEN, service.query(STAGE, 20, 20, 20).verdict());
            assertTrue(service.query(STAGE, 20, 20, 20).barrier());
            assertEquals("minecraft:stone", stage.typeAt(20, 20, 20));
            String brk = joined(run(STAGE, 24, 24, 24, "break", "20", "20", "20"));
            assertTrue(brk.contains("break at 20,20,20 -> toggles=1"), brk);
            assertEquals(PlatformVerdict.OPEN, service.query(STAGE, 20, 20, 20).verdict());
            assertFalse(service.query(STAGE, 20, 20, 20).barrier());
            assertTrue(stage.isPassableAt(20, 20, 20));
            assertTrue(joined(run(STAGE, 24, 24, 24, "set", "1", "2")).contains("usage: /starbeam set"));
            assertTrue(joined(run(STAGE, 24, 24, 24, "break", "1", "2")).contains("usage: /starbeam break"));
            // Out-of-domain world coordinate is reported, not thrown.
            String outside = joined(run(STAGE, 24, 24, 24, "set", "100", "0", "0", "STONE"));
            assertTrue(outside.contains("no region covers (100,0,0)"), outside);

            // audit / auditdeep report per loaded region.
            List<String> audit = run(STAGE, 24, 24, 24, "audit");
            String au = joined(audit);
            assertTrue(au.contains("audit started"), au);
            for (String id : List.of("alpha", "beta", "stage", "free")) {
                assertTrue(au.contains("[" + id + "] audit:"), "audit line for " + id + ": " + au);
            }
            assertTrue(au.contains("audit: OK"), "engine verify should report OK: " + au);
            assertFalse(au.contains("cmd.audit"), "raw i18n key leaked: " + au);
            String deep = joined(run(STAGE, 24, 24, 24, "auditdeep"));
            assertTrue(deep.contains("auditDeep: verify="), deep);
            assertTrue(deep.contains("partitionVsBfsOracle=MATCH"), deep);
            assertFalse(deep.contains("DIFF"), deep);

            // reload rebuilds every loaded region's baseline under a new epoch.
            long epochBefore = service.region("alpha").epoch();
            String reload = joined(run(STAGE, 24, 24, 24, "reload"));
            assertTrue(reload.contains("reloaded baseline: reloaded regions=4"), reload);
            assertEquals(epochBefore + 1, service.region("alpha").epoch());
            assertTrue(service.region("alpha").isQuiescent());

            // notify: already-changed world position enters the event bridge; query is PENDING until tick.
            stage.setPassable(30, 30, 30, false);
            String notify = joined(run(STAGE, 24, 24, 24, "notify", "30", "30", "30"));
            assertTrue(notify.contains("notified (30,30,30)"), notify);
            assertFalse(notify.contains("cmd.notify"), notify);
            String pending = joined(run(STAGE, 24, 24, 24, "api", "30", "30", "30"));
            assertTrue(pending.contains(": PENDING reason=PENDING_BLOCK_CHANGES"), pending);
            assertTrue(service.flushNow(5000));
            String afterNotify = joined(run(STAGE, 24, 24, 24, "api", "30", "30", "30"));
            assertTrue(afterNotify.contains("API query(30,30,30): OPEN reason=TARGET_NOT_PASSABLE"), afterNotify);
            assertTrue(joined(run(STAGE, 24, 24, 24, "notify")).contains("usage: /starbeam notify"));

            // runtime info/pause/resume and bench smoke.
            String runtime = joined(run(STAGE, 24, 24, 24, "runtime"));
            assertTrue(runtime.contains("runtime:"), runtime);
            assertTrue(runtime.contains("syncRegions:"), runtime);
            assertTrue(runtime.contains("coalesce:"), runtime);
            assertTrue(joined(run(STAGE, 24, 24, 24, "runtime", "pause")).contains("runtime paused"));
            assertTrue(joined(run(STAGE, 24, 24, 24, "runtime", "resume")).contains("runtime resumed"));
            String bench = joined(run(STAGE, 24, 24, 24, "bench", "16", "1"));
            assertTrue(bench.contains("bench side=16"), bench);
            assertTrue(bench.contains("p99="), bench);
        } finally {
            service.close();
        }
    }

    @Test
    void regionLifecycleOracleDemoAndPerfCommands(@TempDir Path dir) throws Exception {
        start(dir);
        try {
            // region list/info
            assertTrue(joined(run(FREE, 0, 0, 0, "region", "list")).contains("mode=multi regions=4"));
            String info = joined(run(FREE, 0, 0, 0, "region", "info", "alpha"));
            assertTrue(info.contains("region=alpha bounds=world=" + OW), info);
            assertTrue(info.contains("state=region=alpha"), info);
            assertTrue(joined(run(FREE, 0, 0, 0, "region", "info", "nope")).contains("no such region: nope"));
            assertTrue(joined(run(FREE, 0, 0, 0, "region", "bogus")).contains("unknown region action: bogus"));
            assertTrue(joined(run(FREE, 0, 0, 0, "region")).contains("usage: /starbeam region"));

            // create (not loaded) -> load -> query -> unload -> reload (loads) -> remove.
            String created = joined(run(FREE, 0, 0, 0, "region", "create", "extra", "16", "0", "0", "16", "16", "16", "alice"));
            assertTrue(created.contains("region extra created"), created);
            assertTrue(created.contains("not loaded; use region load extra"), created);
            assertNotNull(service.region("extra"));
            assertFalse(service.region("extra").isLoaded());
            assertEquals(1, service.regionsOwnedBy("alice").size());
            assertEquals("extra", service.regionsOwnedBy("alice").get(0).id());
            assertTrue(joined(run(FREE, 0, 0, 0, "region", "create", "extra", "32", "0", "0", "16", "16", "16"))
                    .contains("region already exists: extra"));
            assertTrue(joined(run(FREE, 0, 0, 0, "region", "create", "clash", "0", "0", "0", "16", "16", "16"))
                    .contains("overlaps"), "create overlapping free rejects without crashing");

            String loaded = joined(run(FREE, 0, 0, 0, "region", "load", "extra"));
            assertTrue(loaded.contains("region extra loaded"), loaded);
            assertEquals(PlatformVerdict.OPEN, service.query(FREE, 20, 5, 5).verdict());
            assertEquals("NOT_STAR_CLOSED", service.query(FREE, 20, 5, 5).reason());
            String infoLoaded = joined(run(FREE, 0, 0, 0, "region", "info", "extra"));
            assertTrue(infoLoaded.contains("state=region=extra") && infoLoaded.contains("status=RUNNING"),
                    "region info shows the loaded state: " + infoLoaded);
            assertTrue(joined(run(FREE, 0, 0, 0, "region", "unload", "extra")).contains("region extra unloaded"));
            assertFalse(service.region("extra").isLoaded());
            assertTrue(joined(run(FREE, 0, 0, 0, "region", "reload", "extra")).contains("region extra loaded"));
            assertTrue(service.region("extra").isLoaded());
            assertTrue(joined(run(FREE, 0, 0, 0, "region", "remove", "extra")).contains("region extra removed"));
            assertNull(service.region("extra"));
            assertTrue(joined(run(FREE, 0, 0, 0, "region", "remove", "extra")).contains("no such region"));
            assertTrue(joined(run(FREE, 0, 0, 0, "region", "load", "nope")).contains("no such region: nope"));
            assertTrue(joined(run(FREE, 0, 0, 0, "region", "load")).contains("usage: /starbeam region load"));

            // unloadall -> loadall
            assertTrue(joined(run(FREE, 0, 0, 0, "region", "unloadall")).contains("unloaded regions=4"));
            assertEquals(0, service.loadedCount());
            String loadAll = joined(run(FREE, 0, 0, 0, "region", "loadall"));
            assertTrue(loadAll.contains("loadall: loaded regions=4"), loadAll);
            assertEquals(4, service.loadedCount());
            assertTrue(service.region("alpha").isQuiescent());

            // oracle status / demo on|off / stats / clear
            String oracleOff = joined(run(STAGE, 24, 24, 24, "oracle", "status"));
            assertTrue(oracleOff.contains("takeover=off"), oracleOff);
            assertTrue(oracleOff.contains("oracle=off"), oracleOff);
            String demoOn = joined(run(STAGE, 24, 24, 24, "oracle", "demo", "on"));
            assertTrue(demoOn.contains("demo oracle ON"), demoOn);
            assertTrue(service.isTakeoverMode());
            assertTrue(joined(run(STAGE, 24, 24, 24, "oracle", "status")).contains("takeover=ACTIVE"));
            assertTrue(joined(run(STAGE, 24, 24, 24, "oracle", "status")).contains("oracle=ACTIVE(1)"));
            assertTrue(joined(run(STAGE, 24, 24, 24, "oracle", "stats")).contains("oracle=ACTIVE(1)"));
            assertTrue(service.flushNow(5000));
            long epochAfterOracle = service.region("alpha").epoch();
            String demoOff = joined(run(STAGE, 24, 24, 24, "oracle", "demo", "off"));
            assertTrue(demoOff.contains("demo oracle off"), demoOff);
            assertTrue(service.flushNow(5000));
            assertFalse(service.isTakeoverMode());
            assertEquals(epochAfterOracle + 1, service.region("alpha").epoch(), "demo off rescans via world default");
            assertTrue(joined(run(STAGE, 24, 24, 24, "oracle", "clear")).contains("all oracles cleared"));
            assertTrue(joined(run(STAGE, 24, 24, 24, "oracle", "bogus")).contains("usage: /starbeam oracle"));
            assertFalse(service.isTakeoverMode());
            assertTrue(service.flushNow(5000));
            assertEquals(PlatformVerdict.SEALED, service.query(OW, 5, 5, 5).verdict());

            // perf: track a real event-bridge edit by the configured target player, then report/csv/reset.
            service.trackPlace("alice", STAGE, 30, 30, 31, false, true);
            stage.setBlock(30, 30, 31, "minecraft:stone");
            assertTrue(service.notifyBlockChanged(STAGE, 30, 30, 31));
            assertTrue(service.flushNow(5000), service.syncBacklogLine());
            String report = joined(run(STAGE, 24, 24, 24, "perf"));
            assertTrue(report.contains("PlacementPerf report: target=alice total=1 (place=1 break=0)"),
                    "report: " + report + "\n" + service.syncBacklogLine());
            assertTrue(report.contains("sync p50="), report);
            assertTrue(report.contains("engine p50="), report);
            assertTrue(report.contains("slowest recent edits"), report);
            String csv = joined(run(STAGE, 24, 24, 24, "perf", "csv"));
            assertTrue(csv.contains("PlacementPerf CSV written"), csv);
            assertTrue(Files.isRegularFile(dir.resolve("perf/placements-alice.csv")));
            assertTrue(Files.readString(dir.resolve("perf/placements-alice.csv")).startsWith("seq,time,op,player,world"));
            assertTrue(joined(run(STAGE, 24, 24, 24, "perf", "track", "bob")).contains("target=bob"));
            assertTrue(joined(run(STAGE, 24, 24, 24, "perf", "off")).contains("tracking OFF"));
            assertTrue(joined(run(STAGE, 24, 24, 24, "perf", "on")).contains("tracking ON"));
            assertTrue(joined(run(STAGE, 24, 24, 24, "perf", "reset")).contains("stats reset"));
            assertTrue(joined(run(STAGE, 24, 24, 24, "perf")).contains("total=0"), "reset clears counters");
            assertTrue(joined(run(STAGE, 24, 24, 24, "perf", "bogus")).contains("usage: /starbeam perf"));
            assertTrue(joined(run(STAGE, 24, 24, 24, "perf", "track")).contains("usage: /starbeam perf track"));
        } finally {
            service.close();
        }
    }
}
