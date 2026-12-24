package dev.starbeam.platform;

import dev.starbeam.platform.ServiceHarness.Backing;
import dev.starbeam.platform.ServiceHarness.View;
import dev.starbeam.platform.api.BlockClassification;
import dev.starbeam.platform.api.BlockStateOracle;
import dev.starbeam.platform.api.PlatformGroupInfo;
import dev.starbeam.platform.api.PlatformQueryResult;
import dev.starbeam.platform.api.PlatformVerdict;
import dev.starbeam.platform.api.PlatformWorld;
import dev.starbeam.platform.api.StarbeamPlatformAPI;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.stream.Collectors;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Multi-region service: bindings, routing, load/unload/reload/create/remove, event-bridge freshness
 * gating, manager-level takeover oracles, and the world-coordinate API view.
 *
 * <p>World {@code test:overworld} is 32x32x48 with three sealed boxes (125-cell interiors): alpha at
 * (2..8, 2..8, 2..8), beta at (18..24, 2..8, 2..8), gamma at (2..8, 2..8, 34..40).</p>
 */
class PlatformServiceTest {
    private static final String OW = "test:overworld";

    private Backing ow;
    private Map<String, Backing> backings;
    private List<String> factoryLog;

    private Path dataDir;

    private PlatformService newService(Path dir, boolean preload) {
        ow = ServiceHarness.world(OW, 32, 32, 48);
        ow.buildBox(2, 2, 2, "minecraft:stone");
        ow.buildBox(18, 2, 2, "minecraft:stone");
        ow.buildBox(2, 2, 34, "minecraft:stone");
        backings = new LinkedHashMap<>();
        backings.put(OW, ow);
        factoryLog = new ArrayList<>();
        PlatformService s = new PlatformService(ServiceHarness.config(dir, OW).preload(preload).build());
        s.setWorldFactory(ServiceHarness.factory(backings, factoryLog));
        s.addRegion(ServiceHarness.spec("alpha", OW, 0, 0, 0, 16, 32, 32));
        s.addRegion(ServiceHarness.spec("beta", OW, 16, 0, 0, 16, 32, 32));
        s.addRegion(ServiceHarness.spec("gamma", OW, 0, 0, 32, 16, 16, 16));
        s.init();
        return s;
    }

    @Test
    void multiRegionLifecycleRoutingAndFreshness(@TempDir Path dir) {
        PlatformService s = newService(dir, false);
        try {
            assertEquals("multi", s.mode());
            assertEquals(3, s.regions().size());
            assertEquals(0, s.loadedCount());
            assertNotNull(s.regionAt(OW, 5, 5, 5));
            assertEquals("alpha", s.regionAt(OW, 5, 5, 5).id());
            assertEquals("beta", s.regionAt(OW, 21, 5, 5).id());
            assertEquals("gamma", s.regionAt(OW, 5, 5, 37).id());
            assertEquals("alpha", s.regionAt(OW, 15, 0, 0).id());
            assertEquals("beta", s.regionAt(OW, 16, 0, 0).id());
            assertNull(s.regionAt(OW, 32, 0, 0));
            assertNull(s.regionAt("other:world", 5, 5, 5));
            assertTrue(s.covers(OW, 21, 5, 5));

            // Bound but not loaded: covered query -> UNAVAILABLE REGION_NOT_LOADED; no host started yet.
            PlatformQueryResult unloaded = s.query(OW, 5, 5, 5);
            assertEquals(PlatformVerdict.UNAVAILABLE, unloaded.verdict());
            assertEquals("REGION_NOT_LOADED", unloaded.reason());
            assertTrue(s.groups().isEmpty());
            assertTrue(s.syncBacklogLine().contains("regions=none"));

            // Notifications for unloaded bindings are dropped at flush (their load rescans the world).
            assertTrue(s.notifyBlockChanged(OW, 5, 5, 5));
            assertTrue(s.notifyBlockChanged(OW, 21, 5, 5));
            assertFalse(s.notifyBlockChanged(OW, 99, 0, 0), "outside every binding");
            assertFalse(s.notifyBlockChanged("other:world", 5, 5, 5));
            assertTrue(s.groups().isEmpty());
            assertTrue(s.flushNow(3000));
            assertFalse(s.syncBacklog());

            String loadAlpha = s.loadRegion("alpha");
            assertTrue(loadAlpha.contains("region alpha loaded"), loadAlpha);
            assertTrue(s.region("alpha").isLoaded());
            assertFalse(s.region("beta").isLoaded());
            assertTrue(loadAlpha.contains("loaded in"), loadAlpha);
            assertTrue(factoryLog.contains("alpha"));

            PlatformQueryResult alphaSealed = s.query(OW, 5, 5, 5);
            assertEquals(PlatformVerdict.SEALED, alphaSealed.verdict());
            assertEquals(125, alphaSealed.groupSize());
            PlatformQueryResult betaUnloaded = s.query(OW, 21, 5, 5);
            assertEquals(PlatformVerdict.UNAVAILABLE, betaUnloaded.verdict());
            assertEquals("REGION_NOT_LOADED", betaUnloaded.reason());
            List<PlatformGroupInfo> loadedGroups = s.groups();
            assertEquals(1, loadedGroups.size());
            assertEquals("alpha", loadedGroups.get(0).regionId());
            assertEquals(125, loadedGroups.get(0).size());
            assertEquals(PlatformVerdict.SEALED, loadedGroups.get(0).verdict());

            // A beta-side notification stays in the world bridge (alpha is loaded): all queries in the
            // world are PENDING until the bridge flushes; the unloaded binding's position is then dropped.
            assertTrue(s.notifyBlockChanged(OW, 21, 5, 5));
            assertEquals(PlatformVerdict.PENDING, s.query(OW, 5, 5, 5).verdict());
            assertEquals("PENDING_BLOCK_CHANGES", s.query(OW, 5, 5, 5).reason());
            assertTrue(s.groups().isEmpty(), "no groups while the world bridge holds pending positions");
            assertTrue(s.groups("alpha").isEmpty());
            assertTrue(s.flushNow(3000));
            assertEquals(PlatformVerdict.SEALED, s.query(OW, 5, 5, 5).verdict());

            String loadBeta = s.loadRegion("beta");
            assertTrue(loadBeta.contains("region beta loaded"), loadBeta);
            assertTrue(s.region("beta").isLoaded());
            assertEquals(2, s.groups().size());
            assertEquals(Set.of("alpha", "beta"),
                    s.groups().stream().map(PlatformGroupInfo::regionId).collect(Collectors.toSet()));
            assertEquals(PlatformVerdict.SEALED, s.query(OW, 21, 5, 5).verdict());
            assertEquals(125, s.query(OW, 21, 5, 5).groupSize());
            assertTrue(s.loadRegion("beta").contains("already loaded"), "second load is a no-op message");

            // World-coordinate API view routes across regions and accounts for bridge pending state.
            StarbeamPlatformAPI api = s.api(OW);
            assertEquals("RUNNING", api.status());
            assertTrue(api.isQuiescent());
            assertEquals(PlatformVerdict.SEALED, api.query(5, 5, 5).verdict());
            assertEquals(PlatformVerdict.SEALED, api.query(21, 5, 5).verdict());
            assertEquals(2, api.groups().size());
            assertEquals(16, api.sizeX());
            assertEquals(32, api.sizeY());
            assertEquals(32, api.sizeZ());
            assertEquals(OW, api.worldName());

            // Open alpha's +X door through the world and notify: bridge pending => PENDING everywhere in
            // the world, no stale SEALED, empty groups; after flush only alpha is OPEN.
            ow.setPassable(8, 5, 5, true);
            assertTrue(s.notifyBlockChanged(OW, 8, 5, 5));
            assertEquals(PlatformVerdict.PENDING, api.query(5, 5, 5).verdict());
            assertEquals("PENDING_BLOCK_CHANGES", api.query(5, 5, 5).reason());
            assertEquals(PlatformVerdict.PENDING, api.query(21, 5, 5).verdict(),
                    "world bridge pending suppresses fresh answers for every region in that world");
            assertEquals(PlatformVerdict.PENDING, s.query(OW, 5, 5, 5).verdict());
            assertFalse(api.isQuiescent());
            assertEquals("PENDING", api.status());
            assertTrue(api.pendingCount() >= 1);
            assertTrue(api.groups().isEmpty());
            assertFalse(s.groupAt(OW, 5, 5, 5).isPresent());

            assertTrue(s.flushNow(5000), s.syncBacklogLine() + " | " + s.bridgeStatsLine());
            assertTrue(api.isQuiescent());
            assertEquals("RUNNING", api.status());
            PlatformQueryResult alphaOpen = api.query(5, 5, 5);
            assertEquals(PlatformVerdict.OPEN, alphaOpen.verdict());
            assertEquals("NOT_STAR_CLOSED", alphaOpen.reason());
            assertFalse(alphaOpen.a());
            assertEquals(1, alphaOpen.groupsTouching().length, "the rod cell touches the 120-cell OPEN group");
            PlatformQueryResult betaStillSealed = api.query(21, 5, 5);
            assertEquals(PlatformVerdict.SEALED, betaStillSealed.verdict());
            assertEquals(125, betaStillSealed.groupSize());
            List<PlatformGroupInfo> mixed = api.groups();
            assertEquals(2, mixed.size());
            PlatformGroupInfo alphaGroup = mixed.stream().filter(g -> g.regionId().equals("alpha")).findFirst().orElseThrow();
            PlatformGroupInfo betaGroup = mixed.stream().filter(g -> g.regionId().equals("beta")).findFirst().orElseThrow();
            assertEquals(120, alphaGroup.size());
            assertEquals(PlatformVerdict.OPEN, alphaGroup.verdict());
            assertEquals(125, betaGroup.size());
            assertEquals(PlatformVerdict.SEALED, betaGroup.verdict());
            assertEquals(alphaGroup.id(), alphaOpen.groupsTouching()[0]);
            assertEquals(alphaGroup, s.groupAt(OW, 5, 5, 5).orElseThrow());
            assertEquals(betaGroup, s.groupAt(OW, 21, 5, 5).orElseThrow());
            assertTrue(s.isSealed(OW, 21, 5, 5));
            assertFalse(s.isSealed(OW, 5, 5, 5));

            // Close the door again -> back to two SEALED groups.
            ow.setPassable(8, 5, 5, false);
            assertTrue(s.notifyBlockChanged(OW, 8, 5, 5));
            assertEquals(PlatformVerdict.PENDING, api.query(5, 5, 5).verdict());
            assertTrue(s.flushNow(5000));
            assertEquals(PlatformVerdict.SEALED, api.query(5, 5, 5).verdict());
            assertEquals(125, api.query(5, 5, 5).groupSize());
            assertEquals(PlatformVerdict.SEALED, api.query(21, 5, 5).verdict());

            // Unload alpha: PURE unload - runtime released, binding stays, nothing is written to disk;
            // beta keeps serving. Use saveRegion before unloading (or saveAndUnloadRegion) to persist.
            String unloadAlpha = s.unloadRegion("alpha");
            assertTrue(unloadAlpha.contains("region alpha unloaded"), unloadAlpha);
            assertFalse(s.region("alpha").isLoaded());
            assertFalse(Files.exists(dir.resolve("regions/alpha/latest.tsv")), "pure unload does not save group archive");
            assertFalse(Files.exists(dir.resolve("regions/alpha/starmap/domain.sbm")), "pure unload does not save sbm");
            assertFalse(Files.exists(dir.resolve("regions/alpha/starmap/domain.sbsnap")),
                    "pure unload does not save a fast snapshot");
            assertFalse(Files.exists(dir.resolve("regions/alpha/starmap/domain.sbsnap.gz")),
                    "pure unload does not save a gzip fast snapshot archive");
            assertEquals("REGION_NOT_LOADED", s.query(OW, 5, 5, 5).reason());
            assertEquals(PlatformVerdict.SEALED, s.query(OW, 21, 5, 5).verdict());
            assertEquals(1, s.groups().size());
            assertTrue(s.unloadRegion("alpha").contains("not loaded"));
            assertTrue(s.loadRegion("alpha").contains("region alpha loaded"));
            assertTrue(s.region("alpha").isLoaded());
            assertEquals("baseline", s.region("alpha").lastBuild(),
                    "no fast snapshot exists, so loadRegion falls back to the world scan");
            assertEquals(PlatformVerdict.SEALED, s.query(OW, 5, 5, 5).verdict());
            assertEquals(125, s.query(OW, 5, 5, 5).groupSize());

            // Reload a loaded region: new epoch, still fresh and consistent.
            long epochBefore = s.region("alpha").epoch();
            String reloaded = s.reloadRegion("alpha");
            assertTrue(reloaded.contains("reloaded region alpha"), reloaded);
            assertEquals(epochBefore + 1, s.region("alpha").epoch());
            assertEquals(PlatformVerdict.SEALED, s.query(OW, 5, 5, 5).verdict());

            // Dynamic bindings: overlap rejected; non-overlapping binding created unloaded and loadable.
            String overlap = s.createRegion(OW, "bad", 0, 0, 0, 16, 32, 32, null);
            assertTrue(overlap.contains("overlaps"), overlap);
            assertNull(s.region("bad"));
            String created = s.createRegion(OW, "delta", 0, 16, 32, 16, 16, 16, "bob");
            assertTrue(created.contains("region delta created"), created);
            assertTrue(created.contains("not loaded"), created);
            PlatformRegion delta = s.region("delta");
            assertNotNull(delta);
            assertFalse(delta.isLoaded());
            assertEquals(1, s.regionsOwnedBy("bob").size());
            assertEquals("delta", s.regionsOwnedBy("bob").get(0).id());
            assertTrue(s.loadRegion("delta").contains("region delta loaded"));
            PlatformQueryResult deltaAir = s.query(OW, 5, 20, 40);
            assertEquals(PlatformVerdict.OPEN, deltaAir.verdict());
            assertEquals("NOT_STAR_CLOSED", deltaAir.reason());
            // gamma was never loaded yet: reload loads it on demand; its box is the same 2..8 local shape.
            assertFalse(s.region("gamma").isLoaded());
            assertTrue(s.reloadRegion("gamma").contains("region gamma loaded"));
            PlatformQueryResult gamma = s.query(OW, 5, 5, 37);
            assertEquals(PlatformVerdict.SEALED, gamma.verdict());
            assertEquals(125, gamma.groupSize());
            assertTrue(s.removeRegion("delta").contains("region delta removed"));
            assertNull(s.region("delta"));

            String unloadAll = s.unloadAllRegions();
            assertTrue(unloadAll.contains("unloaded regions=3"), unloadAll);
            assertEquals(0, s.loadedCount());
            assertEquals(PlatformVerdict.UNAVAILABLE, s.query(OW, 5, 5, 5).verdict());
            assertEquals("REGION_NOT_LOADED", s.query(OW, 5, 5, 5).reason());
            assertTrue(s.groups().isEmpty());
        } finally {
            s.close();
            s.close();
            assertTrue(s.isClosed());
            assertEquals(PlatformVerdict.UNAVAILABLE, s.query(OW, 5, 5, 5).verdict());
            s.tick(); // no-op after close
        }
    }

    @Test
    void managerLevelOracleRegistrationRescansEveryLoadedRegion(@TempDir Path dir) {
        PlatformService s = newService(dir, true);
        try {
            assertEquals(3, s.loadedCount(), "preload=true loads all three bindings");
            // Work with alpha+beta only; gamma is loaded later to test oracle registration before load.
            assertTrue(s.unloadRegion("gamma").contains("region gamma unloaded"));
            assertEquals(2, s.loadedCount());
            assertEquals(PlatformVerdict.SEALED, s.query(OW, 5, 5, 5).verdict());
            assertEquals(PlatformVerdict.SEALED, s.query(OW, 21, 5, 5).verdict());

            // The same local-coordinate override applies to every region: local (5,5,5) is barrier in
            // alpha and in beta (world 21,5,5).
            BlockStateOracle centerBarrier = (x, y, z, passableByDefault) ->
                    (x == 5 && y == 5 && z == 5) ? BlockClassification.BARRIER : null;
            s.registerBlockStateOracle(centerBarrier);
            assertTrue(s.isTakeoverMode());
            assertEquals(List.of(centerBarrier), s.blockStateOracles());
            assertTrue(s.oracleStatsLine().contains("ACTIVE(1)"), s.oracleStatsLine());

            // Fail-closed immediately: both regions PENDING (RESCAN_PENDING), groups empty, until tick.
            for (int[] p : new int[][]{{5, 5, 5}, {21, 5, 5}}) {
                PlatformQueryResult q = s.query(OW, p[0], p[1], p[2]);
                assertEquals(PlatformVerdict.PENDING, q.verdict());
                assertEquals("RESCAN_PENDING", q.reason());
            }
            assertTrue(s.groups().isEmpty());
            assertTrue(s.api(OW).isQuiescent() == false);
            assertEquals("RESYNCING", s.api(OW).status());

            assertTrue(s.flushNow(5000), s.syncBacklogLine());
            PlatformQueryResult alphaCenter = s.query(OW, 5, 5, 5);
            PlatformQueryResult betaCenter = s.query(OW, 21, 5, 5);
            assertEquals(PlatformVerdict.OPEN, alphaCenter.verdict());
            assertEquals("TARGET_NOT_PASSABLE", alphaCenter.reason());
            assertTrue(alphaCenter.barrier());
            assertEquals(PlatformVerdict.OPEN, betaCenter.verdict());
            assertTrue(betaCenter.barrier());
            assertEquals(PlatformVerdict.SEALED, s.query(OW, 3, 5, 5).verdict());
            assertEquals(124, s.query(OW, 3, 5, 5).groupSize());
            assertEquals(PlatformVerdict.SEALED, s.query(OW, 19, 5, 5).verdict());
            assertEquals(124, s.query(OW, 19, 5, 5).groupSize());
            List<PlatformGroupInfo> groups = s.groups();
            assertEquals(2, groups.size());
            for (PlatformGroupInfo g : groups) {
                assertEquals(124, g.size());
                assertEquals(PlatformVerdict.SEALED, g.verdict());
                assertTrue(s.region(g.regionId()).epoch() >= 2, "oracle change installed a new epoch");
                assertTrue(s.region(g.regionId()).stats().contains("+takeover"));
            }

            // Unregister: every loaded region rescans with the world default again.
            assertTrue(s.unregisterBlockStateOracle(centerBarrier));
            assertFalse(s.unregisterBlockStateOracle(centerBarrier));
            assertFalse(s.isTakeoverMode());
            assertTrue(s.blockStateOracles().isEmpty());
            assertEquals("RESCAN_PENDING", s.query(OW, 5, 5, 5).reason());
            assertEquals("RESCAN_PENDING", s.query(OW, 21, 5, 5).reason());
            assertTrue(s.flushNow(5000));
            assertEquals(PlatformVerdict.SEALED, s.query(OW, 5, 5, 5).verdict());
            assertEquals(PlatformVerdict.SEALED, s.query(OW, 21, 5, 5).verdict());
            assertEquals(125, s.query(OW, 5, 5, 5).groupSize());
            assertEquals(125, s.query(OW, 21, 5, 5).groupSize());
            assertTrue(s.oracleStatsLine().contains("off"), s.oracleStatsLine());

            // A new oracle set is also applied to a region loaded after registration (gamma).
            s.unloadRegion("gamma");
            BlockStateOracle gammaBarrier = (x, y, z, p) ->
                    (x == 5 && y == 5 && z == 5) ? BlockClassification.BARRIER : null;
            s.registerBlockStateOracle(gammaBarrier, 7);
            assertTrue(s.flushNow(5000));
            assertEquals(PlatformVerdict.OPEN, s.query(OW, 5, 5, 5).verdict());
            assertTrue(s.query(OW, 5, 5, 5).barrier());
            assertEquals(1, s.groups().stream().filter(g -> g.regionId().equals("alpha")).count());
            // Reload gamma: it must be scanned through the oracle set registered before its load.
            assertTrue(s.loadRegion("gamma").contains("region gamma loaded"));
            PlatformQueryResult gammaCenter = s.query(OW, 5, 5, 37);
            assertEquals(PlatformVerdict.OPEN, gammaCenter.verdict());
            assertEquals("TARGET_NOT_PASSABLE", gammaCenter.reason());
            assertEquals(124, s.query(OW, 3, 5, 37).groupSize());
            s.clearBlockStateOracles();
            assertFalse(s.isTakeoverMode());
            assertTrue(s.flushNow(5000));
            assertEquals(PlatformVerdict.SEALED, s.query(OW, 5, 5, 5).verdict());
            assertEquals(PlatformVerdict.SEALED, s.query(OW, 5, 5, 37).verdict());
            assertEquals(125, s.query(OW, 5, 5, 37).groupSize());
        } finally {
            s.close();
        }
    }

    @Test
    void oracleRegisteredBeforeInitIsUsedByEveryInitialScan(@TempDir Path dir) {
        ow = ServiceHarness.world(OW, 32, 32, 48);
        ow.buildBox(2, 2, 2, "minecraft:stone");
        ow.buildBox(18, 2, 2, "minecraft:stone");
        backings = new LinkedHashMap<>();
        backings.put(OW, ow);
        PlatformService s = new PlatformService(ServiceHarness.config(dir, OW).preload(true).build());
        s.setWorldFactory(ServiceHarness.factory(backings, factoryLog));
        // Oracle says local (8,5,5) is passable although the world block is a barrier (stone wall).
        BlockStateOracle wallPassable = (x, y, z, p) ->
                (x == 8 && y == 5 && z == 5) ? BlockClassification.PASSABLE : null;
        s.registerBlockStateOracle(wallPassable);
        assertTrue(s.isTakeoverMode());
        s.addRegion(ServiceHarness.spec("alpha", OW, 0, 0, 0, 16, 32, 32));
        s.addRegion(ServiceHarness.spec("beta", OW, 16, 0, 0, 16, 32, 32));
        s.init();
        try {
            assertEquals(2, s.loadedCount());
            assertFalse(ow.isPassableAt(8, 5, 5), "the world block is still a barrier");
            for (int[] p : new int[][]{{5, 5, 5}, {21, 5, 5}}) {
                PlatformQueryResult q = s.query(OW, p[0], p[1], p[2]);
                assertEquals(PlatformVerdict.OPEN, q.verdict(), "oracle-opened door makes the room OPEN");
                assertEquals("NOT_STAR_CLOSED", q.reason());
                assertFalse(q.a());
                assertEquals(1, q.groupsTouching().length);
            }
            List<PlatformGroupInfo> groups = s.groups();
            assertEquals(2, groups.size());
            for (PlatformGroupInfo g : groups) {
                assertEquals(120, g.size());
                assertEquals(PlatformVerdict.OPEN, g.verdict());
                assertTrue(s.region(g.regionId()).stats().contains("policy=platform-v1+takeover"),
                        s.region(g.regionId()).stats());
            }
            assertTrue(s.unregisterBlockStateOracle(wallPassable));
            assertTrue(s.flushNow(5000));
            assertEquals(PlatformVerdict.SEALED, s.query(OW, 5, 5, 5).verdict());
            assertEquals(PlatformVerdict.SEALED, s.query(OW, 21, 5, 5).verdict());
            assertEquals(125, s.query(OW, 5, 5, 5).groupSize());
            assertEquals(2, s.groups().size());
        } finally {
            s.close();
        }
    }

    @Test
    void demoOracleTurnsNonStoneBarriersPassableAndBack(@TempDir Path dir) {
        String w = "test:demo";
        Backing b = ServiceHarness.world(w, 32, 32, 32);
        // A glass-walled box: barrier under the world default, but the demo oracle only treats STONE as dense.
        b.buildBox(2, 2, 2, "minecraft:glass");
        Map<String, Backing> backings = new LinkedHashMap<>();
        backings.put(w, b);
        PlatformService s = new PlatformService(ServiceHarness.config(dir, w).preload(true).build());
        s.setWorldFactory(ServiceHarness.factory(backings, null));
        s.addRegion(ServiceHarness.spec("dome", w, 0, 0, 0, 32, 32, 32));
        s.init();
        try {
            assertEquals(PlatformVerdict.SEALED, s.query(w, 5, 5, 5).verdict());
            assertEquals(125, s.query(w, 5, 5, 5).groupSize());
            s.registerDemoOracle();
            assertTrue(s.isTakeoverMode());
            assertTrue(s.isDemoOracleActive());
            assertEquals("RESCAN_PENDING", s.query(w, 5, 5, 5).reason());
            assertTrue(s.flushNow(5000));
            // Every cell (glass and air) is PASSABLE under the demo oracle: no star-closed cell remains.
            PlatformQueryResult q = s.query(w, 5, 5, 5);
            assertEquals(PlatformVerdict.OPEN, q.verdict());
            assertEquals("NOT_STAR_CLOSED", q.reason());
            assertFalse(q.a());
            assertTrue(s.groups().isEmpty());
            assertTrue(s.region("dome").stats().contains("+takeover"));
            s.clearDemoOracle();
            assertFalse(s.isDemoOracleActive());
            assertFalse(s.isTakeoverMode());
            assertTrue(s.flushNow(5000));
            assertEquals(PlatformVerdict.SEALED, s.query(w, 5, 5, 5).verdict());
            assertEquals(125, s.query(w, 5, 5, 5).groupSize());
            assertEquals(1, s.groups().size());
        } finally {
            s.close();
        }
    }
}
