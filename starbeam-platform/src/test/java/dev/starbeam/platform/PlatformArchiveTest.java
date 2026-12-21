package dev.starbeam.platform;

import dev.starbeam.platform.ServiceHarness.Backing;
import dev.starbeam.platform.api.BlockClassification;
import dev.starbeam.platform.api.BlockStateOracle;
import dev.starbeam.platform.api.PlatformGroupInfo;
import dev.starbeam.platform.api.PlatformVerdict;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Persistence: .sbm v2 (binary StarMap archive) and group archive v2 (latest.tsv + groups-rev*.tsv)
 * save/verify/check/load round trips under {@code <dataDir>/regions/<id>/}, fail-closed rejections,
 * and takeover-mode load guards.
 */
class PlatformArchiveTest {
    private static final String W = "test:archive";

    private Backing backing;
    private PlatformService service;

    private void start(Path dir) {
        backing = ServiceHarness.world(W, 32, 32, 32);
        backing.buildBox(2, 2, 2, "minecraft:stone");
        Map<String, Backing> backings = new LinkedHashMap<>();
        backings.put(W, backing);
        service = new PlatformService(ServiceHarness.config(dir, W).preload(true).build());
        service.setWorldFactory(ServiceHarness.factory(backings, null));
        service.addRegion(ServiceHarness.spec("arch", W, 0, 0, 0, 32, 32, 32));
        service.init();
    }

    private void setDoor(boolean passable) {
        backing.setPassable(8, 5, 5, passable);
        assertTrue(service.notifyBlockChanged(W, 8, 5, 5));
        assertTrue(service.flushNow(5000), service.syncBacklogLine());
    }

    @Test
    void sbmV2SaveVerifyAndLoadRoundTrip(@TempDir Path dir) throws Exception {
        start(dir);
        try {
            Path sbm = service.sbmFile("arch");
            assertEquals(dir.resolve("regions/arch/starmap/domain.sbm").toAbsolutePath(), sbm.toAbsolutePath());
            assertFalse(Files.exists(sbm));
            assertTrue(service.sbmInfo().contains("no .sbm archive"), service.sbmInfo());
            assertTrue(service.verifySbm().contains("no .sbm archive"), service.verifySbm());
            assertTrue(service.loadSbm().contains("no .sbm archive"), service.loadSbm());

            String saved = service.saveSbm();
            assertTrue(saved.contains("sbm v2 saved"), saved);
            assertTrue(Files.isRegularFile(sbm), "sbm file written under dataDirectory/regions/arch/starmap");
            assertTrue(Files.size(sbm) > 0);
            String verified = service.verifySbm();
            assertTrue(verified.contains("sbm archive matches current engine"), verified);
            String info = service.sbmInfo();
            assertTrue(info.contains("sbm: bytes="), info);
            assertTrue(info.contains("revision=0"), info);
            assertTrue(info.contains("generation=1"), info);

            // A world edit changes the applied map/revision: the old .sbm is stale and must not verify.
            setDoor(true);
            assertEquals(PlatformVerdict.OPEN, service.query(W, 5, 5, 5).verdict());
            String stale = service.verifySbm();
            assertFalse(stale.contains("matches current engine"), stale);
            assertTrue(stale.contains("revision") || stale.contains("differs")
                    || stale.contains("generation"), stale);

            // Saving again stamps the current revision/epoch and verifies.
            assertTrue(service.saveSbm().contains("sbm v2 saved"));
            assertTrue(service.verifySbm().contains("sbm archive matches current engine"), service.verifySbm());

            // Move the engine on (door closed -> SEALED 125), then load the archived OPEN-120 map.
            setDoor(false);
            assertEquals(PlatformVerdict.SEALED, service.query(W, 5, 5, 5).verdict());
            assertEquals(125, service.query(W, 5, 5, 5).groupSize());
            String loaded = service.loadSbm();
            assertTrue(loaded.contains("sbm loaded"), loaded);
            assertTrue(loaded.contains("A=120"), loaded);
            assertEquals(2L, service.region("arch").epoch(), "sbm load installs a new epoch");
            PlatformQueryResultMarker.mark(service, W);
            assertEquals(PlatformVerdict.OPEN, service.query(W, 5, 5, 5).verdict(),
                    "the archived map (door open, 120-cell OPEN group) is the new baseline");
            assertFalse(service.query(W, 5, 5, 5).a());
            assertEquals(1, service.query(W, 5, 5, 5).groupsTouching().length);
            List<PlatformGroupInfo> groups = service.groups();
            assertEquals(1, groups.size());
            assertEquals(PlatformVerdict.OPEN, groups.get(0).verdict());
            assertEquals(120, groups.get(0).size());
            // loadSbm restamps the archive, so an immediate verify matches the installed engine.
            String after = service.verifySbm();
            assertTrue(after.contains("sbm archive matches current engine"), after);
            assertTrue(service.region("arch").engine().verify().ok);
            assertTrue(java.util.Arrays.equals(service.region("arch").engine().currentPartition(),
                    service.region("arch").engine().oraclePartition()));

            // Deleting the archive is reported, not thrown.
            Files.delete(sbm);
            assertTrue(service.loadSbm().contains("no .sbm archive"));
        } finally {
            service.close();
        }
    }

    @Test
    void groupArchiveV2SaveCheckAndLoadRoundTrip(@TempDir Path dir) throws Exception {
        start(dir);
        try {
            Path latest = service.archiveFile("arch");
            assertEquals(dir.resolve("regions/arch/latest.tsv").toAbsolutePath(), latest.toAbsolutePath());
            assertFalse(Files.exists(latest));
            assertTrue(service.checkArchive().contains("no group archive"), service.checkArchive());
            assertTrue(service.loadArchive().contains("no group archive"), service.loadArchive());

            String saved = service.saveArchive();
            assertTrue(saved.contains("group archive saved: groups=1 revision=0"), saved);
            assertTrue(Files.isRegularFile(latest));
            assertTrue(Files.isRegularFile(latest.getParent().resolve("groups-rev0.tsv")),
                    "versioned archive groups-rev<revision>.tsv written next to latest.tsv");
            String text = Files.readString(latest, StandardCharsets.UTF_8);
            assertTrue(text.startsWith("#STARBEAM-GROUP-ARCHIVE v2"), "v2 archive magic");
            assertTrue(text.contains("#world " + W), "archive records the world");
            assertTrue(text.contains("domain 32 32 32"), "archive records the domain extents");
            assertTrue(text.contains("policy platform-v1"), "archive records the policy identity");

            String checked = service.checkArchive();
            assertTrue(checked.contains("archive matches current engine"), checked);

            // Open the door: the engine moves on, the archive no longer verifies.
            setDoor(true);
            String mismatch = service.checkArchive();
            assertFalse(mismatch.contains("matches current engine"), mismatch);
            assertTrue(mismatch.contains("archive mismatch"), mismatch);
            String resaved = service.saveArchive();
            assertTrue(resaved.contains("group archive saved: groups=1"), resaved);
            String rechecked = service.checkArchive();
            assertTrue(rechecked.contains("archive matches current engine"), rechecked);
            assertTrue(Files.isRegularFile(latest.getParent().resolve("groups-rev1.tsv")));

            // Close the door in the live engine (SEALED 125): the OPEN-120 archive no longer matches
            // the map's A/baseline, so a load is rejected fail-closed (v2 import verifies the baseline).
            setDoor(false);
            PlatformGroupInfo sealedGroup = service.groups().get(0);
            assertEquals(125, sealedGroup.size());
            assertEquals(PlatformVerdict.SEALED, sealedGroup.verdict());
            String mismatchLoad = service.loadArchive();
            assertTrue(mismatchLoad.contains("archive load rejected"), mismatchLoad);
            assertTrue(mismatchLoad.contains("baseline mismatch"), mismatchLoad);
            assertEquals(125, service.groups().get(0).size(), "a rejected load leaves the engine untouched");

            // Re-open the live door so the applied map again matches the archive's A/B baseline; then
            // the archive import (group reconstruction from the verified archive) succeeds.
            setDoor(true);
            String loaded = service.loadArchive();
            assertTrue(loaded.contains("archive loaded"), loaded);
            assertTrue(loaded.contains("groups=1"), loaded);
            PlatformQueryResultMarker.mark(service, W);
            assertEquals(1, service.groups().size());
            assertEquals(120, service.groups().get(0).size(), "the archived 120-cell OPEN group is restored");
            assertEquals(PlatformVerdict.OPEN, service.groups().get(0).verdict());
            assertEquals(PlatformVerdict.OPEN, service.query(W, 5, 5, 5).verdict());
            assertEquals(0, service.query(W, 5, 5, 5).groupSize());
            assertEquals(1, service.query(W, 5, 5, 5).groupsTouching().length);
            String after = service.checkArchive();
            assertTrue(after.contains("archive matches current engine"), after);
            assertTrue(service.region("arch").isQuiescent());

            // A v1 tree archive (or any non-v2 text) is rejected fail-closed with an actionable message.
            Files.writeString(latest, "#STARBEAM-GROUP-ARCHIVE v1\nroot 0 0 0\n", StandardCharsets.UTF_8);
            String rejected = service.checkArchive();
            assertTrue(rejected.contains("archive rejected"), rejected);
            assertTrue(rejected.contains("v2"), rejected);
            String loadRejected = service.loadArchive();
            assertTrue(loadRejected.contains("archive load rejected"), loadRejected);
            assertTrue(loadRejected.contains("v2"), loadRejected);
            // The engine is untouched by the rejected load.
            assertEquals(1, service.groups().size());
            assertEquals(120, service.groups().get(0).size());
        } finally {
            service.close();
        }
    }

    @Test
    void takeoverModeDisablesArchiveLoadsAndMissingWorldsAreReported(@TempDir Path dir) throws Exception {
        start(dir);
        try {
            service.saveArchive();
            service.saveSbm();
            // Take an oracle that makes the centre cell a barrier. Archive loads must be refused while
            // it owns classification (a loaded map would silently contradict the oracle).
            BlockStateOracle oracle = (x, y, z, p) ->
                    (x == 5 && y == 5 && z == 5) ? BlockClassification.BARRIER : null;
            service.registerBlockStateOracle(oracle);
            assertTrue(service.flushNow(5000));
            assertTrue(service.isTakeoverMode());
            String sbmGuard = service.loadSbm();
            assertTrue(sbmGuard.contains("disabled while takeover oracle active"), sbmGuard);
            String archiveGuard = service.loadArchive();
            assertTrue(archiveGuard.contains("disabled while takeover oracle active"), archiveGuard);
            assertEquals(PlatformVerdict.OPEN, service.query(W, 5, 5, 5).verdict());
            assertTrue(service.query(W, 5, 5, 5).barrier());
            assertTrue(service.unregisterBlockStateOracle(oracle));
            assertTrue(service.flushNow(5000));
            assertFalse(service.isTakeoverMode());
            // The archive saved under world-default policy verifies/loads again once takeover is off.
            String sbmLoaded = service.loadSbm();
            assertTrue(sbmLoaded.contains("sbm loaded"), sbmLoaded);
            String archiveLoaded = service.loadArchive();
            assertTrue(archiveLoaded.contains("archive loaded"), archiveLoaded);
            assertEquals(PlatformVerdict.SEALED, service.query(W, 5, 5, 5).verdict());

            // Unknown region ids and unloaded regions produce messages, not exceptions.
            String noSuchSbm = service.saveSbm("nope");
            assertTrue(noSuchSbm.contains("no such region"), noSuchSbm);
            String noSuchArchive = service.saveArchive("nope");
            assertTrue(noSuchArchive.contains("no such region"), noSuchArchive);
            service.unloadRegion("arch");
            String noneLoaded = service.saveArchive();
            assertTrue(noneLoaded.contains("no loaded region"), noneLoaded);
            String notLoaded = service.checkArchive("arch");
            assertTrue(notLoaded.contains("not loaded"), notLoaded);
        } finally {
            service.close();
        }
    }

    /** Small helper to keep the archive tests readable without importing PlatformQueryResult everywhere. */
    private static final class PlatformQueryResultMarker {
        static void mark(PlatformService s, String world) {
            assertTrue(s.query(world, 5, 5, 5).verdict() == PlatformVerdict.SEALED
                    || s.query(world, 5, 5, 5).verdict() == PlatformVerdict.OPEN);
        }
    }
}
