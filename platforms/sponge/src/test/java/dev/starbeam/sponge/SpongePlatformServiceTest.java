package dev.starbeam.sponge;

import dev.starbeam.platform.PlatformService;
import dev.starbeam.platform.PlatformServiceConfig;
import dev.starbeam.platform.PlatformWorldFactory;
import dev.starbeam.platform.RegionSpec;
import dev.starbeam.platform.api.BlockClassification;
import dev.starbeam.platform.api.BlockStateOracle;
import dev.starbeam.platform.api.PlatformGroupInfo;
import dev.starbeam.platform.api.PlatformQueryResult;
import dev.starbeam.platform.api.PlatformVerdict;
import dev.starbeam.platform.api.PlatformWorld;
import dev.starbeam.platform.api.PlatformWorldEditor;
import dev.starbeam.platform.audit.VisualizationData;
import dev.starbeam.platform.audit.VisualizationSink;
import dev.starbeam.platform.command.PlatformCommandSource;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CopyOnWriteArrayList;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * End-to-end adapter integration test without a Sponge server: the real shared
 * {@link PlatformService} (multi-region manager, command service, archives/.sbm, audits, perf,
 * oracle manager, visualization data) runs over {@link SpongePlatformWorld}-equivalent fake worlds
 * created by a test {@link PlatformWorldFactory} from the regions parsed by
 * {@link SpongeRegionsConfig}. This exercises the exact contract the Sponge plugin uses in
 * {@code StarbeamSpongePlugin.start(...)}: config.yml -> PlatformServiceConfig + RegionSpecs ->
 * factory -> addRegion -> init -> commands/events/tick -> close.
 */
class SpongePlatformServiceTest {
    private static final String WORLD = "minecraft:overworld";

    @TempDir
    Path tmp;

    private final List<String> logs = new CopyOnWriteArrayList<>();

    // ------------------------------------------------------------------ fake world SPI

    /** Mutable fake world implementing the shared PlatformWorld + PlatformWorldEditor contracts. */
    static final class FakeWorld implements PlatformWorld, PlatformWorldEditor {
        private final RegionSpec spec;
        private final byte[] blocks;

        FakeWorld(RegionSpec spec) {
            this.spec = spec;
            this.blocks = new byte[spec.sizeX() * spec.sizeY() * spec.sizeZ()];
        }

        private int index(int x, int y, int z) {
            return (y * spec.sizeZ() + z) * spec.sizeX() + x;
        }

        @Override
        public String name() {
            return spec.id();
        }

        @Override
        public int sizeX() {
            return spec.sizeX();
        }

        @Override
        public int sizeY() {
            return spec.sizeY();
        }

        @Override
        public int sizeZ() {
            return spec.sizeZ();
        }

        @Override
        public boolean isPassable(int x, int y, int z) {
            return blocks[index(x, y, z)] == 0;
        }

        @Override
        public String blockType(int x, int y, int z) {
            return switch (blocks[index(x, y, z)]) {
                case 1 -> "minecraft:stone";
                case 2 -> "minecraft:glass";
                default -> "minecraft:air";
            };
        }

        @Override
        public boolean isWritable() {
            return true;
        }

        @Override
        public boolean setBlock(int x, int y, int z, String blockType) {
            if (x < 0 || y < 0 || z < 0 || x >= sizeX() || y >= sizeY() || z >= sizeZ() || blockType == null) {
                return false;
            }
            String s = blockType.trim().toLowerCase(java.util.Locale.ROOT);
            int colon = s.indexOf(':');
            if (colon >= 0) {
                s = s.substring(colon + 1);
            }
            byte v;
            switch (s) {
                case "air", "cave_air", "void_air" -> v = 0;
                case "stone" -> v = 1;
                case "glass" -> v = 2;
                default -> {
                    return false;
                }
            }
            blocks[index(x, y, z)] = v;
            return true;
        }

        /** Direct world mutation (simulates an external block change before/without an event). */
        void putWorld(int wx, int wy, int wz, byte value) {
            blocks[index(wx - spec.originX(), wy - spec.originY(), wz - spec.originZ())] = value;
        }
    }

    private static final class TestSink implements VisualizationSink {
        VisualizationData shown;
        int stopCalls;

        @Override
        public void show(PlatformCommandSource source, VisualizationData data) {
            this.shown = data;
        }

        @Override
        public void stop(PlatformCommandSource source) {
            stopCalls++;
        }
    }

    private static final class Started implements AutoCloseable {
        final SpongeRegionsConfig cfg;
        final PlatformService service;
        final Map<String, FakeWorld> worlds = new ConcurrentHashMap<>();
        final List<String> out = new CopyOnWriteArrayList<>();
        final PlatformCommandSource source;

        Started(SpongeRegionsConfig cfg, PlatformService service, String sourceWorld, int sx, int sy, int sz) {
            this.cfg = cfg;
            this.service = service;
            this.source = PlatformCommandSource.of("tester", true, sourceWorld, sx, sy, sz, out::add);
        }

        boolean run(String... args) {
            return service.commands().execute(source, args);
        }

        String lastOutput() {
            return out.isEmpty() ? "" : out.get(out.size() - 1);
        }

        String allOutput() {
            return String.join("\n", out);
        }

        void clearOutput() {
            out.clear();
        }

        @Override
        public void close() {
            service.close();
        }
    }

    private Started start(String yaml, int sourceX, int sourceY, int sourceZ) throws IOException {
        Files.writeString(tmp.resolve("config.yml"), yaml, StandardCharsets.UTF_8);
        SpongeRegionsConfig cfg = SpongeRegionsConfig.load(tmp, new java.util.Properties());
        List<RegionSpec> specs = cfg.toRegionSpecs();
        PlatformServiceConfig sc = cfg.toServiceConfig(tmp, logs::add);
        PlatformService svc = new PlatformService(sc);
        Started st = new Started(cfg, svc, cfg.defaultWorld, sourceX, sourceY, sourceZ);
        PlatformWorldFactory factory = spec -> st.worlds.computeIfAbsent(spec.id(), id -> new FakeWorld(spec));
        svc.setWorldFactory(factory);
        for (RegionSpec spec : specs) {
            svc.addRegion(spec);
        }
        assertTrue(svc.init(), "PlatformService.init() must succeed");
        if (!cfg.multiRegion()) {
            // Mirrors the plugin: legacy single mode is active at startup.
            RegionSpec primary = specs.get(0);
            if (!svc.primaryRegion().isLoaded()) {
                svc.loadRegion(primary.id());
            }
            assertTrue(svc.primaryRegion().isLoaded(), "single-mode primary region should be loaded: " + logs);
        }
        return st;
    }

    private static String singleConfig() {
        return String.join("\n",
                "language: en",
                "domain:",
                "  world: " + WORLD,
                "  origin-x: 100",
                "  origin-y: 50",
                "  origin-z: -20",
                "  size-x: 32",
                "  size-y: 32",
                "  size-z: 32",
                "test:",
                "  center-x: 116",
                "  center-y: 66",
                "  center-z: 4",
                "policy:",
                "  mode: passable-list",
                "runtime:",
                "  queue-capacity: 64",
                "  coalesce-window-ms: 0",
                "  tick-interval: 1",
                "regions:",
                "  mode: single",
                "  preload: false",
                "");
    }

    private static String multiConfig() {
        return String.join("\n",
                "language: en",
                "domain:",
                "  world: " + WORLD,
                "  origin-x: 0",
                "  origin-y: 0",
                "  origin-z: 0",
                "  size-x: 32",
                "  size-y: 32",
                "  size-z: 32",
                "regions:",
                "  mode: multi",
                "  preload: true",
                "  list:",
                "    - id: spawn",
                "      world: " + WORLD,
                "      origin-x: 0",
                "      origin-y: 0",
                "      origin-z: 0",
                "      size-x: 32",
                "      size-y: 32",
                "      size-z: 32",
                "      test-x: 16",
                "      test-y: 16",
                "      test-z: 16",
                "      owner: \"owner-spawn\"",
                "    - id: arena",
                "      world: " + WORLD,
                "      origin-x: 64",
                "      origin-y: 0",
                "      origin-z: 0",
                "      size-x: 32",
                "      size-y: 32",
                "      size-z: 32",
                "      test-x: 80",
                "      test-y: 16",
                "      test-z: 16",
                "      owner: \"owner-arena\"",
                "");
    }

    // ------------------------------------------------------------------ tests

    @Test
    void singleRegionFullCommandArchiveAuditOracleAndPerfFlow() throws IOException {
        Started st = start(singleConfig(), 116, 66, 4);
        PlatformService svc = st.service;
        try {
            FakeWorld world = st.worlds.get("default");
            assertNotNull(world, "world factory must have created the single 'default' world");
            assertEquals(1, svc.regions().size());
            assertEquals(1, svc.loadedCount());

            // --- build room5 through the shared command service (writes via PlatformWorldEditor) ---
            assertTrue(st.run("build", "room5"), "build command must succeed: " + st.allOutput());
            assertTrue(st.allOutput().contains("room5"), st.allOutput());
            PlatformQueryResult sealed = svc.query(WORLD, 116, 66, 4);
            assertEquals(PlatformVerdict.SEALED, sealed.verdict(), "room5 centre should be SEALED: " + logs);
            assertEquals(27, sealed.groupSize(), "room5 interior is 3^3 A cells");
            assertTrue(sealed.allSixHit());
            assertEquals(63, sealed.columnHitMask());

            // at / groups / status / regions commands read back the same state
            st.clearOutput();
            assertTrue(st.run("at", "116", "66", "4"));
            String at = st.allOutput();
            assertTrue(at.contains("SEALED"), at);
            assertTrue(at.contains("local") || at.contains("group"), at);

            st.clearOutput();
            assertTrue(st.run("groups"));
            assertTrue(st.allOutput().contains("27"), "groups output should mention the 27-cell group: " + st.allOutput());

            st.clearOutput();
            assertTrue(st.run("status"));
            assertTrue(st.allOutput().contains("default"), st.allOutput());

            st.clearOutput();
            assertTrue(st.run("regions"));
            assertTrue(st.allOutput().contains("default"), st.allOutput());

            st.clearOutput();
            assertTrue(st.run("region", "info", "default"));
            assertTrue(st.allOutput().contains("default"), st.allOutput());

            // --- event path: external block change + service.notifyBlockChanged(world, wx,wy,wz) ---
            // room5 shell +X wall is at local (18,16,24) = world (118,66,4); test centre local (16,16,24).
            world.putWorld(118, 66, 4, (byte) 0);
            boolean notified = svc.notifyBlockChanged(WORLD, 118, 66, 4);
            assertEquals(PlatformVerdict.PENDING, svc.query(WORLD, 116, 66, 4).verdict(),
                    "notified change must be PENDING until the next tick diffs it: notified=" + notified
                            + " bridge=" + svc.bridgeStatsLine() + " status=" + svc.statusLine());
            svc.tick();
            assertTrue(svc.flushNow(5000), "batch must apply: " + svc.statusLine());
            PlatformQueryResult opened = svc.query(WORLD, 116, 66, 4);
            assertEquals(PlatformVerdict.OPEN, opened.verdict());
            assertEquals("NOT_STAR_CLOSED", opened.reason());
            assertFalse(opened.allSixHit());

            // re-seal through a notified world change
            world.putWorld(118, 66, 4, (byte) 1);
            svc.notifyBlockChanged(WORLD, 118, 66, 4);
            svc.tick();
            assertTrue(svc.flushNow(5000));
            assertEquals(PlatformVerdict.SEALED, svc.query(WORLD, 116, 66, 4).verdict());
            assertEquals(1, svc.groups().size());

            // --- set / break commands ---
            st.clearOutput();
            assertTrue(st.run("set", "118", "66", "4", "GLASS"), st.allOutput());
            // World (118,66,4) = local (118-100, 66-50, 4-(-20)) = (18,16,24).
            assertEquals("minecraft:glass", world.blockType(18, 16, 24), "set GLASS must write a glass block");
            // glass is a barrier by default (passable-list: only air is passable), seal stays
            assertEquals(PlatformVerdict.SEALED, svc.query(WORLD, 116, 66, 4).verdict());
            st.clearOutput();
            assertTrue(st.run("break", "118", "66", "4"), st.allOutput());
            assertEquals("minecraft:air", world.blockType(18, 16, 24), "break must write air");
            assertEquals(PlatformVerdict.OPEN, svc.query(WORLD, 116, 66, 4).verdict());
            // restore stone wall via the set command
            assertTrue(st.run("set", "118", "66", "4", "STONE"), st.allOutput());
            assertEquals(PlatformVerdict.SEALED, svc.query(WORLD, 116, 66, 4).verdict());

            // --- group archive v2 + .sbm ---
            st.clearOutput();
            assertTrue(st.run("save"), st.allOutput());
            assertTrue(Files.isRegularFile(svc.archiveFile("default")), "save must write latest.tsv: " + st.allOutput());
            assertTrue(st.allOutput().contains("saved") || st.allOutput().contains("archive"), st.allOutput());
            st.clearOutput();
            assertTrue(st.run("archivecheck"), st.allOutput());
            st.clearOutput();
            assertTrue(st.run("archiveload"), st.allOutput());
            st.clearOutput();
            assertTrue(st.run("sbm-save"), st.allOutput());
            assertTrue(Files.isRegularFile(svc.sbmFile("default")), "sbm-save must write starmap/domain.sbm: " + st.allOutput());
            st.clearOutput();
            assertTrue(st.run("sbm-info"), st.allOutput());
            assertTrue(st.allOutput().toLowerCase().contains("sbm") || st.allOutput().contains("revision"), st.allOutput());
            st.clearOutput();
            assertTrue(st.run("sbm-verify"), st.allOutput());

            // --- manager-level takeover oracle: applies to every region, rescan on next tick ---
            BlockStateOracle forceBarrier = (x, y, z, passableByDefault) ->
                    (x == 16 && y == 16 && z == 24) ? BlockClassification.BARRIER : null;
            svc.registerBlockStateOracle(forceBarrier, 100);
            assertTrue(svc.isTakeoverMode());
            assertTrue(svc.flushNow(5000), "oracle rescan must complete: " + svc.statusLine());
            PlatformQueryResult taken = svc.query(WORLD, 116, 66, 4);
            assertEquals(PlatformVerdict.OPEN, taken.verdict());
            assertEquals("TARGET_NOT_PASSABLE", taken.reason());
            assertTrue(taken.barrier());
            assertTrue(svc.unregisterBlockStateOracle(forceBarrier));
            assertTrue(svc.flushNow(5000), "oracle removal rescan must complete: " + svc.statusLine());
            assertFalse(svc.isTakeoverMode());
            assertEquals(PlatformVerdict.SEALED, svc.query(WORLD, 116, 66, 4).verdict());

            // --- audit / auditdeep / glass ---
            st.clearOutput();
            assertTrue(st.run("audit"), st.allOutput());
            assertTrue(st.allOutput().toLowerCase().contains("audit"), st.allOutput());
            st.clearOutput();
            assertTrue(st.run("auditdeep"), st.allOutput());
            st.clearOutput();
            assertTrue(st.run("glass"), st.allOutput());
            assertFalse(st.allOutput().isEmpty());

            // --- perf tracker commands ---
            st.clearOutput();
            assertTrue(st.run("perf", "on"), st.allOutput());
            assertTrue(st.run("perf", "report"), st.allOutput());
            assertFalse(st.allOutput().isEmpty());
            assertTrue(st.run("perf", "off"), st.allOutput());
            assertTrue(st.run("perf", "reset"), st.allOutput());

            // --- viz: without sink -> shared runtime prints coordinate/data lines ---
            st.clearOutput();
            assertTrue(st.run("viz", "8", "2"), st.allOutput());
            assertFalse(st.allOutput().isEmpty(), "viz without sink must still output data");
            // --- viz: with sink -> show() receives shared VisualizationData; viz stop -> stop() ---
            TestSink sink = new TestSink();
            svc.setVisualizationSink(sink);
            st.clearOutput();
            assertTrue(st.run("viz", "8", "2"), st.allOutput());
            assertNotNull(sink.shown, "VisualizationSink.show must be called: " + st.allOutput());
            assertFalse(sink.shown.aCells().isEmpty(), "room5 A cells should be visible near the test centre");
            assertTrue(sink.shown.aCells().get(0)[0] >= 0 && sink.shown.aCells().get(0)[0] < 1000,
                    "VisualizationData carries world coordinates");
            st.clearOutput();
            assertTrue(st.run("viz", "stop"), st.allOutput());
            assertEquals(1, sink.stopCalls);
            svc.setVisualizationSink(null);

            // --- api command + public world-coordinate API view ---
            st.clearOutput();
            assertTrue(st.run("api"), st.allOutput());
            assertFalse(st.allOutput().isEmpty());
            var worldApi = svc.api(WORLD);
            assertEquals(PlatformVerdict.SEALED, worldApi.query(116, 66, 4).verdict(),
                    "service.api(world) uses world coordinates and routes by region");
            assertTrue(worldApi.query(116, 66, 4).isSealed());
            assertEquals(1, worldApi.groups().size());
            assertTrue(worldApi.groups().get(0).regionId().contains("default"));

            // --- auditdeep already done; selftest runs the shared build/audit scenarios ---
            st.clearOutput();
            try {
                assertTrue(st.run("selftest"), "selftest command should execute: " + st.allOutput());
                assertFalse(st.allOutput().isEmpty());
            } catch (Throwable t) {
                throw new AssertionError("selftest threw (logs=" + logs + ", out=" + st.allOutput() + ")", t);
            }

            // --- runtime pause/resume + reload ---
            st.clearOutput();
            assertTrue(st.run("runtime", "pause"), st.allOutput());
            assertFalse(st.allOutput().isEmpty());
            st.clearOutput();
            assertTrue(st.run("runtime", "resume"), st.allOutput());
            assertFalse(st.allOutput().isEmpty());
            assertTrue(svc.flushNow(5000), "service must recover after resume: " + svc.statusLine());
            st.clearOutput();
            assertTrue(st.run("reload"), st.allOutput());
            assertFalse(st.allOutput().isEmpty());
        } finally {
            st.close();
        }
        // close() saved archives/SBM for the loaded region (archiveEnabled default true)
        assertTrue(Files.isRegularFile(tmp.resolve("regions").resolve("default").resolve("latest.tsv")));
        assertTrue(Files.isRegularFile(tmp.resolve("regions").resolve("default").resolve("starmap").resolve("domain.sbm")));
    }

    @Test
    void multiRegionRoutesEventsEditsRegionsCommandsAndManagerOracles() throws IOException {
        Started st = start(multiConfig(), 80, 16, 16);
        PlatformService svc = st.service;
        try {
            assertEquals(2, svc.regions().size());
            assertEquals(2, svc.loadedCount(), "regions.preload=true must load both bindings: " + logs);
            assertNotNull(st.worlds.get("spawn"));
            assertNotNull(st.worlds.get("arena"));
            assertEquals("spawn", svc.primaryRegion().id());
            assertEquals("arena", svc.regionAt(WORLD, 80, 16, 16).id());
            assertEquals("spawn", svc.regionAt(WORLD, 16, 16, 16).id());
            assertTrue(svc.regionsOwnedBy("owner-arena").stream().anyMatch(r -> r.id().equals("arena")));

            // Build a sealed room in arena at its centre and in spawn at its centre.
            assertNotNull(svc.build("room5", WORLD, 80, 16, 16), "arena build must apply");
            assertEquals(PlatformVerdict.SEALED, svc.query(WORLD, 80, 16, 16).verdict());
            assertEquals(PlatformVerdict.OPEN, svc.query(WORLD, 16, 16, 16).verdict(),
                    "arena edits must not affect spawn");
            assertNotNull(svc.build("room5", WORLD, 16, 16, 16));
            assertEquals(PlatformVerdict.SEALED, svc.query(WORLD, 16, 16, 16).verdict());
            assertEquals(2, svc.groups().size(), "one sealed group per region");

            // Event routing: break the +X wall of arena's room at world (82,16,16).
            FakeWorld arena = st.worlds.get("arena");
            arena.putWorld(82, 16, 16, (byte) 0);
            svc.notifyBlockChanged(WORLD, 82, 16, 16);
            assertEquals(PlatformVerdict.PENDING, svc.query(WORLD, 80, 16, 16).verdict());
            // Freshness is conservative and world-scoped in the shared service: while any
            // notification for this world is still in the event bridge, every region in that
            // world answers PENDING. Once drained, only arena reflects the change.
            assertEquals(PlatformVerdict.PENDING, svc.query(WORLD, 16, 16, 16).verdict(),
                    "world-wide bridge freshness while an arena notification is pending");
            svc.tick();
            assertTrue(svc.flushNow(5000), svc.statusLine());
            assertEquals(PlatformVerdict.OPEN, svc.query(WORLD, 80, 16, 16).verdict());
            assertEquals("NOT_STAR_CLOSED", svc.query(WORLD, 80, 16, 16).reason());
            assertEquals(PlatformVerdict.SEALED, svc.query(WORLD, 16, 16, 16).verdict());

            // Unknown world / out-of-region positions are ignored by the bridge (no pending).
            assertFalse(svc.notifyBlockChanged("minecraft:the_end", 80, 16, 16));
            assertFalse(svc.notifyBlockChanged(WORLD, 5000, 16, 16));
            assertEquals(0, svc.regions().get(0).pendingCount());
            assertEquals(0, svc.regions().get(1).pendingCount());

            // Region commands: list/info/unload/load/reload; commands use world coordinates.
            st.clearOutput();
            assertTrue(st.run("regions"), st.allOutput());
            assertTrue(st.allOutput().contains("spawn") && st.allOutput().contains("arena"), st.allOutput());
            st.clearOutput();
            assertTrue(st.run("region", "info", "arena"), st.allOutput());
            assertTrue(st.allOutput().contains("arena"), st.allOutput());
            st.clearOutput();
            assertTrue(st.run("region", "unload", "arena"), st.allOutput());
            assertFalse(svc.region("arena").isLoaded(), "region unload must close the arena host");
            st.clearOutput();
            assertTrue(st.run("region", "load", "arena"), st.allOutput());
            assertTrue(svc.region("arena").isLoaded(), "region load must re-scan and load arena: " + st.allOutput());
            // reload rescans from the live world: the opened wall is observed again as OPEN
            st.clearOutput();
            assertTrue(st.run("region", "reload", "arena"), st.allOutput());
            assertEquals(PlatformVerdict.OPEN, svc.query(WORLD, 80, 16, 16).verdict());
            st.clearOutput();
            assertTrue(st.run("region", "list"), st.allOutput());
            // a new binding can be created at runtime (not auto-loaded)
            st.clearOutput();
            assertTrue(st.run("region", "create", "extra", "128", "0", "0", "32", "32", "32"), st.allOutput());
            assertEquals("extra", svc.region("extra").id());
            assertFalse(svc.region("extra").isLoaded());
            st.clearOutput();
            assertTrue(st.run("region", "remove", "extra"), st.allOutput());
            assertEquals(null, svc.region("extra"));

            // Manager-level oracle applies to ALL loaded regions (local coordinates per region).
            BlockStateOracle force = (x, y, z, passableByDefault) ->
                    (x == 16 && y == 16 && z == 16) ? BlockClassification.BARRIER : null;
            svc.registerBlockStateOracle(force);
            assertTrue(svc.isTakeoverMode());
            assertTrue(svc.flushNow(5000), "oracle rescan for all regions: " + svc.statusLine());
            PlatformQueryResult spawnTaken = svc.query(WORLD, 16, 16, 16);
            assertTrue(spawnTaken.barrier(), "spawn centre forced to barrier by manager oracle");
            assertTrue(svc.query(WORLD, 80, 16, 16).barrier(), "arena centre forced to barrier by manager oracle");
            assertTrue(svc.unregisterBlockStateOracle(force));
            assertTrue(svc.flushNow(5000));
            assertFalse(svc.isTakeoverMode());
            assertEquals(PlatformVerdict.SEALED, svc.query(WORLD, 16, 16, 16).verdict());
            assertEquals(PlatformVerdict.OPEN, svc.query(WORLD, 80, 16, 16).verdict());

            // The world-coordinate API view routes each query to the covering region.
            var worldApi = svc.api(WORLD);
            assertEquals(PlatformVerdict.SEALED, worldApi.query(16, 16, 16).verdict());
            assertEquals(PlatformVerdict.OPEN, worldApi.query(80, 16, 16).verdict());
            assertEquals(PlatformVerdict.UNAVAILABLE, worldApi.query(1000, 16, 16).verdict());

            // Save/verify per region through the service methods used by sbm-* commands.
            assertFalse(svc.saveSbm("arena").isEmpty(), "sbm-save for arena should report a result");
            assertTrue(Files.isRegularFile(svc.sbmFile("arena")));
            assertFalse(svc.saveSbm("spawn").isEmpty(), "sbm-save for spawn should report a result");
            assertTrue(Files.isRegularFile(svc.sbmFile("spawn")));
        } finally {
            st.close();
        }
    }

    @Test
    void overlappingRegionsAreRejectedByTheSharedService() throws IOException {
        Files.writeString(tmp.resolve("config.yml"), singleConfig(), StandardCharsets.UTF_8);
        SpongeRegionsConfig cfg = SpongeRegionsConfig.load(tmp, new java.util.Properties());
        PlatformService svc = new PlatformService(cfg.toServiceConfig(tmp, logs::add));
        try {
            svc.addRegion(RegionSpec.builder("a").world(WORLD).origin(0, 0, 0).size(32, 32, 32).build());
            RegionSpec overlap = RegionSpec.builder("b").world(WORLD).origin(16, 0, 0).size(32, 32, 32).build();
            IllegalArgumentException e = assertThrows(IllegalArgumentException.class, () -> svc.addRegion(overlap));
            assertTrue(e.getMessage().contains("overlaps"), e.getMessage());
        } finally {
            svc.close();
        }
    }
}
