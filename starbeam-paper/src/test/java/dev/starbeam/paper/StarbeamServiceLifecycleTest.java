package dev.starbeam.paper;

import dev.starbeam.engine.runtime.StarbeamRuntime;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Files;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.util.HexFormat;
import java.util.List;
import java.util.stream.Stream;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * End-to-end lifecycle tests for {@link StarbeamService}: save-only (fast snapshot, still loaded),
 * pure unload (no disk write at all), fast cold load through {@code loadRegion -> RegionService.init},
 * the legacy {@code saveAndUnloadRegion} path, multi-region snapshot naming/uniqueness and the
 * shutdown checkpoint used for the next server start.
 */
class StarbeamServiceLifecycleTest {
    @TempDir
    Path tmp;
    PaperTestHarness h;
    StarbeamService service;

    @BeforeEach
    void setUp() throws Exception {
        h = new PaperTestHarness(tmp);
    }

    @AfterEach
    void tearDown() {
        try {
            if (service != null) {
                service.unloadAllRegions();
            }
        } catch (Throwable ignored) {
        }
        h.close();
    }

    private static DomainConfig singleConfig() {
        DomainConfig cfg = RegionFastLifecycleTest.config();
        cfg.regionMode = "single";
        cfg.archiveEnabled = true;
        cfg.sbmWarmLoad = false;
        return cfg;
    }

    private static DomainConfig multiConfig() {
        DomainConfig cfg = singleConfig();
        cfg.regionMode = "multi";
        cfg.testX = 16;
        cfg.testY = 8;
        cfg.testZ = 16;
        DomainConfig.RegionDef spawn = new DomainConfig.RegionDef();
        spawn.id = "spawn";
        spawn.world = "test_world";
        spawn.originX = 0;
        spawn.originY = 0;
        spawn.originZ = 0;
        spawn.sizeX = 32;
        spawn.sizeY = 16;
        spawn.sizeZ = 32;
        spawn.owner = "00000000-0000-0000-0000-000000000001";
        cfg.regionList.add(spawn);
        DomainConfig.RegionDef arena = new DomainConfig.RegionDef();
        arena.id = "arena";
        arena.world = "test_world";
        arena.originX = 32;
        arena.originY = 0;
        arena.originZ = 0;
        arena.sizeX = 32;
        arena.sizeY = 16;
        arena.sizeZ = 32;
        arena.owner = "00000000-0000-0000-0000-000000000002";
        cfg.regionList.add(arena);
        return cfg;
    }

    private StarbeamService newService(DomainConfig cfg) {
        StarbeamService s = new StarbeamService(h.plugin, cfg, new BentoBoxHook());
        assertTrue(s.init(), "service init should succeed");
        return s;
    }

    private static String sha256(Path file) throws Exception {
        MessageDigest md = MessageDigest.getInstance("SHA-256");
        return HexFormat.of().formatHex(md.digest(Files.readAllBytes(file)));
    }

    private static List<String> filesUnder(Path root) throws Exception {
        if (!Files.isDirectory(root)) {
            return List.of();
        }
        try (Stream<Path> walk = Files.walk(root)) {
            return walk.filter(Files::isRegularFile)
                    .map(p -> root.relativize(p).toString().replace('\\', '/'))
                    .sorted()
                    .toList();
        }
    }

    @Test
    void saveOnlyStaysLoaded_pureUnloadWritesNothing_fastColdLoadRestoresAndEditsContinue() throws Exception {
        DomainConfig cfg = singleConfig();
        service = newService(cfg);
        StarbeamService.Region r = service.regionById("default");
        assertNotNull(r);
        RegionService rs = r.service;
        assertNotNull(rs);
        assertEquals("baseline", rs.lastBuild());

        service.buildRoom5(16, 8, 16);
        service.buildTwoRooms(8, 8, 16);
        assertTrue(service.awaitQuiescent(5000));
        SealEngineSnapshot before = new SealEngineSnapshot(rs);
        assertEquals(45, before.a);
        assertEquals(3, before.groups);

        String queryBefore = String.join("\n", service.describePoint(16, 8, 16));
        assertTrue(queryBefore.contains("Current(SEALED"), queryBefore);

        // --- save-only: fast snapshot written, engine/runtime state and loaded status untouched ---
        long tSave0 = System.nanoTime();
        StarbeamService.RegionSaveResult saved = service.saveRegion("default");
        long saveMs = (System.nanoTime() - tSave0) / 1_000_000L;
        assertTrue(saved.saved(), saved.line());
        assertTrue(saved.bytes() > 0);
        assertTrue(saved.archiveSaved(), "saveRegion defaults to dual save (hot + gzip archive)");
        assertTrue(saved.archiveBytes() > 0);
        assertTrue(saved.archiveMillis() >= 0);
        assertTrue(saved.millis() >= 0);
        assertTrue(saveMs < 3000, "save should be quick on this small region: " + saveMs + "ms");
        assertTrue(r.loaded(), "saveRegion must keep the region loaded");
        assertTrue(r.ready());
        assertSame(rs, r.service);
        assertSame(before.engine, rs.engine());
        assertEquals(before.engineRevision, rs.engine().revision(), "save must not change engine revision");
        assertEquals(before.runtimeRevision, rs.runtime().appliedRevision(), "save must not change runtime revision");
        assertEquals(before.a, rs.engine().aCount());
        assertEquals(before.groups, rs.engine().activeGroups());
        assertEquals(before.pubRevision, rs.runtime().published().revision());
        assertFalse(rs.runtime().isWorkerPaused());
        assertEquals(0, rs.runtime().workerPauseDepth());
        assertEquals("baseline", rs.lastBuild());
        assertTrue(rs.auditDeep());
        assertEquals(queryBefore, String.join("\n", service.describePoint(16, 8, 16)),
                "queries must be unchanged after save");
        assertEquals(before.runtimeRevision, saved.revision());
        assertEquals(before.epoch, saved.epoch());
        assertTrue(Files.isRegularFile(rs.fastSnapshotFile()));
        assertEquals(Files.size(rs.fastSnapshotFile()), saved.bytes());
        assertEquals(rs.fastSnapshotFile().resolveSibling("domain.sbsnap.gz"), rs.fastSnapshotArchiveFile());
        assertTrue(Files.isRegularFile(rs.fastSnapshotArchiveFile()));
        assertEquals(Files.size(rs.fastSnapshotArchiveFile()), saved.archiveBytes());
        assertEquals(saved.bytes(), saved.rawBytes());
        assertEquals(saved.archiveBytes(), rs.lastArchiveBytes());
        assertEquals(saved.archiveMillis(), rs.lastArchiveMillis());
        assertEquals(rs.fastSnapshotArchiveFile().toString(), saved.archiveFile());
        assertEquals(rs.fastSnapshotFile().toString(), saved.file());

        // save-only does not write the legacy archives.
        assertFalse(Files.exists(rs.sbmFile()));
        assertFalse(Files.exists(rs.archiveFile().toPath()));
        assertEquals(List.of("starmap/domain.sbsnap", "starmap/domain.sbsnap.gz"), filesUnder(h.dataFolder),
                "saveRegion must write only the dual fast snapshot (hot + gzip archive)");

        // --- pure unload: close/release only, no archive/snapshot writes, file untouched ---
        Path snap = rs.fastSnapshotFile();
        Path snapGz = rs.fastSnapshotArchiveFile();
        String hashBefore = sha256(snap);
        String hashGzBefore = sha256(snapGz);
        long sizeBefore = Files.size(snap);
        long sizeGzBefore = Files.size(snapGz);
        long mtimeBefore = Files.getLastModifiedTime(snap).toMillis();
        long mtimeGzBefore = Files.getLastModifiedTime(snapGz).toMillis();
        StarbeamRuntime oldRuntime = rs.runtime();

        long tUnload0 = System.nanoTime();
        String unloadMessage = service.unloadRegion("default");
        long unloadMs = (System.nanoTime() - tUnload0) / 1_000_000L;
        assertNull(r.service, "pure unload releases the service");
        assertFalse(r.loaded());
        assertEquals(StarbeamRuntime.Status.CLOSED, oldRuntime.status());
        assertNotNull(unloadMessage);
        assertEquals(hashBefore, sha256(snap), "pure unload must not rewrite the snapshot");
        assertEquals(hashGzBefore, sha256(snapGz), "pure unload must not rewrite the gzip archive");
        assertEquals(sizeBefore, Files.size(snap));
        assertEquals(sizeGzBefore, Files.size(snapGz));
        assertEquals(mtimeBefore, Files.getLastModifiedTime(snap).toMillis());
        assertEquals(mtimeGzBefore, Files.getLastModifiedTime(snapGz).toMillis());
        assertFalse(Files.exists(rs.sbmFile()), "pure unload must not write .sbm");
        assertFalse(Files.exists(rs.archiveFile().toPath()), "pure unload must not write a group archive");
        assertEquals(List.of("starmap/domain.sbsnap", "starmap/domain.sbsnap.gz"), filesUnder(h.dataFolder),
                "pure unload must not write any file at all; unloadMs=" + unloadMs);

        // --- cold load: RegionService.init must take the fast-snapshot path ---
        long tLoad0 = System.nanoTime();
        String loadMessage = service.loadRegion("default");
        long loadMs = (System.nanoTime() - tLoad0) / 1_000_000L;
        assertTrue(r.loaded(), loadMessage);
        assertTrue(r.ready());
        RegionService reloaded = r.service;
        assertNotNull(reloaded);
        assertSame(reloaded, r.service);
        assertEquals("fast-snapshot", reloaded.lastBuild());
        assertEquals("raw", reloaded.fastLoadSource());
        assertEquals("fast-snapshot", service.lastBuild());
        assertTrue(reloaded.fastLoadMillis() >= 0, "fast load timing must be recorded");
        assertTrue(loadMs < 3000, "fast cold load must be < 3s, was " + loadMs + "ms");
        assertEquals(before.a, reloaded.engine().aCount());
        assertEquals(before.groups, reloaded.engine().activeGroups());
        assertEquals(before.runtimeRevision, reloaded.engine().revision());
        assertEquals(before.runtimeRevision, reloaded.runtime().appliedRevision());
        assertEquals(before.epoch, reloaded.runtime().epoch());
        assertTrue(reloaded.quiescent());
        assertTrue(reloaded.auditDeep());
        String queryAfter = String.join("\n", service.describePoint(16, 8, 16));
        assertEquals(queryBefore, queryAfter, "queries must be identical after save -> unload -> fast load");
        // describePoint uses the runtime; double-check the full query verdict explicitly.
        assertTrue(queryAfter.contains("Current(SEALED"), queryAfter);
        assertTrue(queryAfter.contains("size=27"), queryAfter);

        // --- keep editing after the fast cold load: open/close, split and merge groups ---
        service.setSingleBlock(14, 8, 16, org.bukkit.Material.AIR);
        assertTrue(service.awaitQuiescent(5000));
        // The opened shell cell itself becomes A (its -X ray hits the neighbouring structure's
        // wall), while the original 27 room cells stay star-closed: 45 + 1 = 46.
        assertEquals(46, reloaded.engine().aCount());
        service.setSingleBlock(14, 8, 16, org.bukkit.Material.STONE);
        assertTrue(service.awaitQuiescent(5000));
        assertEquals(45, reloaded.engine().aCount());
        assertEquals(3, reloaded.engine().activeGroups());
        for (int y = 7; y <= 9; y++) {
            for (int z = 15; z <= 17; z++) {
                service.setSingleBlock(16, y, z, org.bukkit.Material.STONE);
            }
        }
        assertTrue(service.awaitQuiescent(5000));
        assertEquals(36, reloaded.engine().aCount(), "9 interior cells become barrier");
        assertEquals(4, reloaded.engine().activeGroups(), "the 5x5x5 room splits into two groups");
        for (int y = 7; y <= 9; y++) {
            for (int z = 15; z <= 17; z++) {
                service.setSingleBlock(16, y, z, org.bukkit.Material.AIR);
            }
        }
        assertTrue(service.awaitQuiescent(5000));
        assertEquals(45, reloaded.engine().aCount());
        assertEquals(3, reloaded.engine().activeGroups(), "the split room merges back into one group");
        assertTrue(reloaded.auditDeep());

        // A second save/unload/load cycle keeps the newer revision and edits.
        long revAfterEdits = reloaded.runtime().appliedRevision();
        assertTrue(revAfterEdits > before.runtimeRevision);
        StarbeamService.RegionSaveResult secondSave = service.saveRegion("default");
        assertTrue(secondSave.saved(), secondSave.line());
        assertEquals(revAfterEdits, secondSave.revision());
        service.unloadRegion("default");
        assertFalse(r.loaded());
        service.loadRegion("default");
        assertEquals("fast-snapshot", r.service.lastBuild());
        assertEquals(revAfterEdits, r.service.runtime().appliedRevision());
        assertEquals(45, r.service.engine().aCount());
        assertEquals(3, r.service.engine().activeGroups());
        assertTrue(r.service.auditDeep());

        // A third cycle deletes the hot snapshot: loadRegion must cold-load from .sbsnap.gz, then
        // materialise the hot .sbsnap again for the next start.
        byte[] hotBeforeGzipLoad = Files.readAllBytes(r.service.fastSnapshotFile());
        String gzHash = sha256(r.service.fastSnapshotArchiveFile());
        service.unloadRegion("default");
        assertFalse(r.loaded());
        Files.delete(snap);
        assertFalse(Files.exists(snap));
        long tGzLoad0 = System.nanoTime();
        service.loadRegion("default");
        long gzLoadMs = (System.nanoTime() - tGzLoad0) / 1_000_000L;
        assertTrue(r.loaded());
        assertTrue(gzLoadMs < 3000, "gzip fast cold load must be < 3s, was " + gzLoadMs + "ms");
        assertEquals("fast-snapshot", r.service.lastBuild());
        assertEquals("gzip", r.service.fastLoadSource());
        assertEquals("fast-snapshot", service.lastBuild());
        assertEquals(revAfterEdits, r.service.runtime().appliedRevision());
        assertEquals(45, r.service.engine().aCount());
        assertEquals(3, r.service.engine().activeGroups());
        assertEquals(gzHash, sha256(r.service.fastSnapshotArchiveFile()),
                "gzip archive must remain after a gzip cold load");
        assertTrue(Files.isRegularFile(snap), "gzip cold load must materialise the hot .sbsnap");
        assertArrayEquals(hotBeforeGzipLoad, Files.readAllBytes(snap));
        assertTrue(r.service.auditDeep());
    }

    @Test
    void multiRegionSaveAllOwnedAndSaveAndUnloadCompatibility() throws Exception {
        DomainConfig cfg = multiConfig();
        service = newService(cfg);
        assertEquals(2, service.regions().size());
        assertFalse(service.regionById("spawn").loaded());
        assertFalse(service.regionById("arena").loaded());

        // Save-only never loads an unloaded region and reports a structured failure.
        StarbeamService.RegionSaveResult unloaded = service.saveRegion("spawn");
        assertFalse(unloaded.saved());
        assertNotNull(unloaded.error());
        assertFalse(service.regionById("spawn").loaded(), "saveRegion must not implicitly load");
        StarbeamService.RegionSaveResult noSuch = service.saveRegion("does-not-exist");
        assertFalse(noSuch.saved());

        assertNotNull(service.loadRegion("spawn"));
        assertNotNull(service.loadRegion("arena"));
        assertTrue(service.buildRoom5(16, 8, 16) != null);
        StarbeamService.Region arena = service.regionById("arena");
        assertNotNull(arena.service);
        arena.service.buildRoom5(48, 8, 16);
        assertTrue(service.awaitQuiescent(5000));
        assertEquals(27, service.regionById("spawn").service.engine().aCount());
        assertEquals(27, arena.service.engine().aCount());

        // Multi-region paths are stable and unique per region.
        Path spawnSnap = service.regionById("spawn").service.fastSnapshotFile();
        Path arenaSnap = arena.service.fastSnapshotFile();
        Path spawnSnapGz = service.regionById("spawn").service.fastSnapshotArchiveFile();
        Path arenaSnapGz = arena.service.fastSnapshotArchiveFile();
        assertEquals(h.dataFolder.resolve("starmap/regions/spawn/domain.sbsnap").toAbsolutePath().normalize(), spawnSnap);
        assertEquals(h.dataFolder.resolve("starmap/regions/arena/domain.sbsnap").toAbsolutePath().normalize(), arenaSnap);
        assertEquals(h.dataFolder.resolve("starmap/regions/spawn/domain.sbsnap.gz").toAbsolutePath().normalize(), spawnSnapGz);
        assertEquals(h.dataFolder.resolve("starmap/regions/arena/domain.sbsnap.gz").toAbsolutePath().normalize(), arenaSnapGz);
        assertFalse(spawnSnap.equals(arenaSnap));
        assertFalse(spawnSnapGz.equals(arenaSnapGz));

        List<StarbeamService.RegionSaveResult> all = service.saveAllRegions();
        assertEquals(2, all.size());
        for (StarbeamService.RegionSaveResult res : all) {
            assertTrue(res.saved(), res.line());
            assertTrue(res.archiveSaved(), res.line());
            assertTrue(res.archiveBytes() > 0, res.line());
        }
        assertTrue(Files.isRegularFile(spawnSnap));
        assertTrue(Files.isRegularFile(spawnSnapGz));
        assertTrue(Files.isRegularFile(arenaSnap));
        assertTrue(Files.isRegularFile(arenaSnapGz));
        assertTrue(service.regionById("spawn").loaded());
        assertTrue(arena.loaded());
        assertFalse(Files.exists(service.regionById("spawn").service.sbmFile()),
                "saveRegion/saveAllRegions are save-only (no legacy .sbm)");
        assertEquals(27, service.regionById("spawn").service.engine().aCount());
        assertEquals(27, arena.service.engine().aCount());

        // Player-logout style save-only path: only owned loaded regions, still loaded.
        List<StarbeamService.RegionSaveResult> owned = service.saveRegionsOwnedBy("00000000-0000-0000-0000-000000000001");
        assertEquals(1, owned.size());
        assertEquals("spawn", owned.get(0).regionId());
        assertTrue(owned.get(0).saved());
        assertTrue(service.regionById("spawn").loaded());
        assertTrue(service.regionById("spawn").service.ready());

        // Pure unload of one region leaves the other loaded and does not write files.
        long arenaMtime = Files.getLastModifiedTime(arenaSnap).toMillis();
        long arenaGzMtime = Files.getLastModifiedTime(arenaSnapGz).toMillis();
        assertNotNull(service.unloadRegion("spawn"));
        assertFalse(service.regionById("spawn").loaded());
        assertTrue(arena.loaded());
        assertEquals(27, arena.service.engine().aCount());
        assertEquals(arenaMtime, Files.getLastModifiedTime(arenaSnap).toMillis());
        assertEquals(arenaGzMtime, Files.getLastModifiedTime(arenaSnapGz).toMillis());
        assertTrue(Files.isRegularFile(spawnSnap));
        assertTrue(Files.isRegularFile(spawnSnapGz));

        // null id targets a loaded region without implicit loading of the unloaded test region.
        StarbeamService.RegionSaveResult activeOnly = service.saveRegion(null);
        assertTrue(activeOnly.saved(), activeOnly.line());
        assertEquals("arena", activeOnly.regionId());
        assertFalse(service.regionById("spawn").loaded(), "saveRegion(null) must not load an unloaded region");

        // Reload the unloaded one from its fast snapshot; the other region is untouched.
        assertNotNull(service.loadRegion("spawn"));
        assertEquals("fast-snapshot", service.regionById("spawn").service.lastBuild());
        assertEquals(27, service.regionById("spawn").service.engine().aCount());
        assertEquals(27, arena.service.engine().aCount(), "the other loaded region is untouched");

        // Legacy combined save+unload: fast snapshot + legacy .sbm/group archive, then release.
        String combined = service.saveAndUnloadRegion("arena");
        assertNotNull(combined);
        assertFalse(arena.loaded());
        assertTrue(Files.isRegularFile(arenaSnap), "saveAndUnloadRegion must write the fast snapshot");
        assertTrue(Files.isRegularFile(arenaSnapGz), "saveAndUnloadRegion must write the gzip archive too");
        StarbeamService.Region arenaAfter = service.regionById("arena");
        assertNotNull(arenaAfter.cfg);
        Path legacySbm = h.dataFolder.resolve("starmap/regions/arena/domain.sbm").toAbsolutePath().normalize();
        Path legacyArchive = h.dataFolder.resolve("group-archive/regions/arena/latest.tsv").toAbsolutePath().normalize();
        assertTrue(Files.isRegularFile(legacySbm), "legacy .sbm compatibility path must still be written");
        assertTrue(Files.isRegularFile(legacyArchive), "legacy group archive compatibility path must still be written");

        // The next load still prefers the fast snapshot (and restores the room).
        assertNotNull(service.loadRegion("arena"));
        assertEquals("fast-snapshot", arenaAfter.service.lastBuild());
        assertEquals(27, arenaAfter.service.engine().aCount());
        assertEquals(27, service.regionById("spawn").service.engine().aCount());

        // saveAndUnloadAllRegions: saves every loaded region then releases them.
        assertFalse(service.saveAllRegions().isEmpty());
        service.saveAndUnloadAllRegions();
        assertFalse(service.regionById("spawn").loaded());
        assertFalse(service.regionById("arena").loaded());
        assertTrue(Files.isRegularFile(spawnSnap));
        assertTrue(Files.isRegularFile(arenaSnap));
        assertTrue(Files.isRegularFile(spawnSnapGz));
        assertTrue(Files.isRegularFile(arenaSnapGz));
    }

    @Test
    void saveRegionDualAliasAndHotOnlyPrimitive() throws Exception {
        DomainConfig cfg = singleConfig();
        service = newService(cfg);
        service.buildRoom5(16, 8, 16);
        assertTrue(service.awaitQuiescent(5000));
        RegionService rs = service.regionById("default").service;

        // Hot-only low-level path: writes .sbsnap, no .gz, region stays loaded.
        StarbeamService.RegionSaveResult hot = service.saveRegionHotOnly("default");
        assertTrue(hot.saved(), hot.line());
        assertFalse(hot.archiveSaved());
        assertEquals(-1L, hot.archiveBytes());
        assertTrue(Files.isRegularFile(rs.fastSnapshotFile()));
        assertFalse(Files.exists(rs.fastSnapshotArchiveFile()));
        assertTrue(service.regionById("default").loaded());
        assertEquals(27, rs.engine().aCount());

        // Dual alias / default: both files, still loaded and non-destructive.
        StarbeamService.RegionSaveResult dual = service.saveRegionDual("default");
        assertTrue(dual.saved(), dual.line());
        assertTrue(dual.archiveSaved());
        assertTrue(Files.isRegularFile(rs.fastSnapshotFile()));
        assertTrue(Files.isRegularFile(rs.fastSnapshotArchiveFile()));
        assertEquals(Files.size(rs.fastSnapshotFile()), dual.bytes());
        assertEquals(Files.size(rs.fastSnapshotArchiveFile()), dual.archiveBytes());
        assertTrue(service.regionById("default").loaded());
        assertTrue(rs.ready());
        assertEquals(27, rs.engine().aCount());
        assertEquals(1, rs.engine().activeGroups());
        assertTrue(rs.auditDeep());
    }

    @Test
    void shutdownWritesFastSnapshotForTheNextColdStart() throws Exception {
        DomainConfig cfg = singleConfig();
        service = newService(cfg);
        service.buildRoom5(16, 8, 16);
        assertTrue(service.awaitQuiescent(5000));
        RegionService rs = service.regionById("default").service;
        long rev = rs.runtime().appliedRevision();
        long epoch = rs.runtime().epoch();
        Path snap = rs.fastSnapshotFile();
        Path snapGz = rs.fastSnapshotArchiveFile();

        service.shutdown();
        service = null;
        assertTrue(Files.isRegularFile(snap), "shutdown must write the hot fast snapshot");
        assertTrue(Files.isRegularFile(snapGz), "shutdown must write the gzip fast snapshot archive");
        // Legacy archives are still written for compatibility.
        assertTrue(Files.isRegularFile(h.dataFolder.resolve("starmap/domain.sbm")));
        assertTrue(Files.isRegularFile(h.dataFolder.resolve("group-archive/latest.tsv")));

        // Simulate the next server start with a wiped world and a missing hot .sbsnap: only the
        // compressed archive has the room, so the gzip cold-load path must take over and then
        // materialise the hot file again.
        Files.delete(snap);
        assertFalse(Files.exists(snap));
        h.clearWorld();
        service = newService(cfg);
        StarbeamService.Region r = service.regionById("default");
        assertTrue(r.loaded());
        assertEquals("fast-snapshot", r.service.lastBuild());
        assertEquals("gzip", r.service.fastLoadSource());
        assertEquals("fast-snapshot", service.lastBuild());
        assertEquals(27, r.service.engine().aCount());
        assertEquals(1, r.service.engine().activeGroups());
        assertEquals(rev, r.service.runtime().appliedRevision());
        assertEquals(epoch, r.service.runtime().epoch());
        assertTrue(r.service.fastLoadMillis() >= 0);
        assertTrue(Files.isRegularFile(snap), "gzip cold load must materialise the hot .sbsnap");
        assertTrue(Files.isRegularFile(snapGz), "gzip archive must remain after cold load");
        assertTrue(r.service.auditDeep());
        assertTrue(String.join("\n", service.describePoint(16, 8, 16)).contains("Current(SEALED"));
    }

    /** Immutable snapshot of the region state used by the assertions above. */
    private static final class SealEngineSnapshot {
        final dev.starbeam.engine.SealEngine engine;
        final long engineRevision;
        final long runtimeRevision;
        final long pubRevision;
        final long epoch;
        final int a;
        final int groups;

        SealEngineSnapshot(RegionService rs) {
            this.engine = rs.engine();
            this.engineRevision = engine.revision();
            this.runtimeRevision = rs.runtime().appliedRevision();
            this.pubRevision = rs.runtime().published().revision();
            this.epoch = rs.runtime().epoch();
            this.a = engine.aCount();
            this.groups = engine.activeGroups();
        }
    }
}
