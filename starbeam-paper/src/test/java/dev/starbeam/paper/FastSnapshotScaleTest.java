package dev.starbeam.paper;

import dev.starbeam.engine.BinaryStarMap;
import dev.starbeam.engine.FastSnapshot;
import dev.starbeam.engine.SealEngine;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Locale;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Scale evidence for the fast cold-load path on large supported domains:
 *
 * <ul>
 *   <li>R512^3 with 16 enclosed rooms (476,656 A cells / 16 groups), and</li>
 *   <li>R1024^3 (the maximum supported domain) with 8 enclosed rooms (238,328 A cells / 8 groups).</li>
 * </ul>
 *
 * Each domain is exported to a self-contained .sbsnap and cold-loaded directly through
 * {@link SealEngine#readFastSnapshot(Path)} and through {@code RegionService.init()}. Both must
 * finish well under the 3s budget without a world scan, index rebuild or baseline fallback. The
 * large in-memory state is also saved once to confirm the non-destructive save path scales.
 */
class FastSnapshotScaleTest {
    private static final int ROOM = 31; // interior side -> 29,791 A cells per room

    private static int[][] roomOrigins(int size, int rooms) {
        if (size == 512 && rooms == 16) {
            int[][] out = new int[rooms][];
            int i = 0;
            for (int gy = 0; gy < 2; gy++) {
                for (int gx = 0; gx < 2; gx++) {
                    for (int gz = 0; gz < 4; gz++) {
                        out[i++] = new int[]{64 + gx * 192, 64 + gy * 192, 32 + gz * 112};
                    }
                }
            }
            return out;
        }
        if (size == 1024 && rooms == 8) {
            int[][] out = new int[rooms][];
            int i = 0;
            for (int gy = 0; gy < 2; gy++) {
                for (int gx = 0; gx < 2; gx++) {
                    for (int gz = 0; gz < 2; gz++) {
                        out[i++] = new int[]{128 + gx * 512, 128 + gy * 512, 128 + gz * 512};
                    }
                }
            }
            return out;
        }
        throw new IllegalArgumentException("unsupported scenario " + size + "/" + rooms);
    }

    @Test
    void largeDomainsColdLoadUnder3Seconds(@TempDir Path tmp) throws Exception {
        int[][] scenarios = {{512, 16}, {1024, 8}};
        for (int[] scenario : scenarios) {
            int size = scenario[0];
            int rooms = scenario[1];
            int[][] origins = roomOrigins(size, rooms);

            long tBuild0 = System.nanoTime();
            BinaryStarMap map = new BinaryStarMap(size, size, size); // default all-barrier
            for (int[] origin : origins) {
                for (int x = origin[0]; x < origin[0] + ROOM; x++) {
                    for (int y = origin[1]; y < origin[1] + ROOM; y++) {
                        for (int z = origin[2]; z < origin[2] + ROOM; z++) {
                            map.setBarrier(x, y, z, false);
                        }
                    }
                }
            }
            SealEngine engine = new SealEngine(map);
            engine.rebuildIndexFromMap();
            long tBuild = System.nanoTime() - tBuild0;
            long expectedA = (long) rooms * ROOM * ROOM * ROOM;
            assertEquals(expectedA, engine.aCount());
            assertEquals(rooms, engine.activeGroups());

            try (PaperTestHarness h = new PaperTestHarness(tmp.resolve("harness-" + size), "scale_world")) {
                Path snap = h.dataFolder.resolve("starmap/domain.sbsnap");
                FastSnapshot.Meta meta = new FastSnapshot.Meta();
                meta.world = "scale_world";
                meta.originX = 0;
                meta.originY = 0;
                meta.originZ = 0;
                meta.sizeX = size;
                meta.sizeY = size;
                meta.sizeZ = size;
                meta.revision = 42;
                meta.epoch = 5;
                meta.policy = "air-only-v1";
                meta.island = "-";
                long tExport0 = System.nanoTime();
                engine.exportFastSnapshot(snap, meta);
                long exportMs = (System.nanoTime() - tExport0) / 1_000_000L;
                long bytes = Files.size(snap);
                assertTrue(bytes > 0);

                long tRead0 = System.nanoTime();
                FastSnapshot.Loaded direct = SealEngine.readFastSnapshot(snap);
                long readMs = (System.nanoTime() - tRead0) / 1_000_000L;
                assertEquals(expectedA, direct.engine().aCount());
                assertEquals(rooms, direct.engine().activeGroups());
                assertEquals(42, direct.engine().revision());
                assertEquals(42, direct.meta().revision);
                assertEquals(5, direct.meta().epoch);

                DomainConfig cfg = RegionFastLifecycleTest.config();
                cfg.world = "scale_world";
                cfg.originX = 0;
                cfg.originY = 0;
                cfg.originZ = 0;
                cfg.domainSizeX = size;
                cfg.domainSizeY = size;
                cfg.domainSizeZ = size;
                cfg.scanCenterX = size / 2;
                cfg.scanCenterY = size / 2;
                cfg.scanCenterZ = size / 2;
                cfg.scanRadius = size / 2;
                cfg.scanMinY = 0;
                cfg.scanMaxY = size - 1;
                cfg.testX = origins[0][0] + 16;
                cfg.testY = origins[0][1] + 16;
                cfg.testZ = origins[0][2] + 16;
                cfg.archiveEnabled = false;
                cfg.sbmWarmLoad = false;
                cfg.runtimeQueueCapacity = 1024;

                long tInit0 = System.nanoTime();
                RegionService rs = new RegionService(h.plugin, cfg, new BentoBoxHook());
                assertTrue(rs.init(), "RegionService.init should fast-load the R" + size + " snapshot");
                long initMs = (System.nanoTime() - tInit0) / 1_000_000L;

                assertEquals("fast-snapshot", rs.lastBuild());
                assertTrue(rs.fastLoadMillis() >= 0);
                assertEquals(expectedA, rs.engine().aCount());
                assertEquals(rooms, rs.engine().activeGroups());
                assertEquals(42, rs.runtime().appliedRevision());
                assertEquals(5, rs.runtime().epoch());
                assertEquals("air-only-v1", rs.runtime().policyVersion());
                assertTrue(rs.quiescent());

                // Dual save of the large loaded state: hot .sbsnap + gzip .sbsnap.gz in one pause,
                // non-destructive and still loaded.
                long engineRev = rs.engine().revision();
                long tSave0 = System.nanoTime();
                RegionService.DualSaveResult save = rs.saveFastSnapshotDual();
                long saveMs = (System.nanoTime() - tSave0) / 1_000_000L;
                assertTrue(save.saved(), save.describe());
                assertEquals(engineRev, rs.engine().revision());
                assertEquals(expectedA, rs.engine().aCount());
                assertEquals(rooms, rs.engine().activeGroups());
                assertFalse(rs.runtime().isWorkerPaused());
                assertEquals(0, rs.runtime().workerPauseDepth());
                assertTrue(save.rawBytes() > 0);
                assertTrue(save.archiveBytes() > 0);
                assertEquals(Files.size(snap), save.rawBytes());
                Path snapGz = rs.fastSnapshotArchiveFile();
                assertEquals(Files.size(snapGz), save.archiveBytes());
                assertTrue(save.archiveBytes() < save.rawBytes(), "gzip alias should compress the snapshot");

                long tGzRead0 = System.nanoTime();
                FastSnapshot.Loaded gzDirect = SealEngine.readFastSnapshot(snapGz);
                long gzipDirectReadMs = (System.nanoTime() - tGzRead0) / 1_000_000L;
                assertEquals(expectedA, gzDirect.engine().aCount());
                assertEquals(rooms, gzDirect.engine().activeGroups());
                assertEquals(42, gzDirect.engine().revision());
                assertEquals(5, gzDirect.meta().epoch);

                System.out.printf(Locale.ROOT,
                        "FAST_SNAPSHOT_SCALE domain=%dx%dx%d rooms=%d A=%d groups=%d bytes=%d "
                                + "buildMs=%d exportMs=%d directReadMs=%d initMs=%d fastLoadMs=%d "
                                + "source=%s gzipArchiveBytes=%d gzipDirectReadMs=%d%n",
                        size, size, size, rooms, expectedA, rooms, bytes, tBuild / 1_000_000L, exportMs,
                        readMs, initMs, rs.fastLoadMillis(), rs.fastLoadSource(), save.archiveBytes(),
                        gzipDirectReadMs);

                // Delete the hot file and cold-load the same domain from .sbsnap.gz; it must also
                // be <3s and then materialise the hot file again.
                rs.runtime().close();
                Files.delete(snap);
                assertFalse(Files.exists(snap));
                long tGzInit0 = System.nanoTime();
                RegionService gzRs = new RegionService(h.plugin, cfg, new BentoBoxHook());
                assertTrue(gzRs.init(), "RegionService.init should cold-load the R" + size + " gzip archive");
                long gzipInitMs = (System.nanoTime() - tGzInit0) / 1_000_000L;
                assertEquals("fast-snapshot", gzRs.lastBuild());
                assertEquals("gzip", gzRs.fastLoadSource());
                assertTrue(gzRs.fastLoadMillis() >= 0);
                assertEquals(expectedA, gzRs.engine().aCount());
                assertEquals(rooms, gzRs.engine().activeGroups());
                assertEquals(42, gzRs.runtime().appliedRevision());
                assertEquals(5, gzRs.runtime().epoch());
                assertTrue(gzRs.quiescent());
                assertTrue(Files.isRegularFile(snap), "gzip cold load must materialize the hot .sbsnap");
                assertEquals(save.rawBytes(), Files.size(snap));
                assertTrue(Files.isRegularFile(snapGz), "gzip archive must remain after cold load");

                System.out.printf(Locale.ROOT,
                        "FAST_SNAPSHOT_DUAL_SCALE domain=%dx%dx%d rooms=%d A=%d groups=%d rawBytes=%d "
                                + "archiveBytes=%d ratio=%.3f rawMs=%d gzipMs=%d saveTotalMs=%d "
                                + "gzipDirectReadMs=%d gzipInitMs=%d gzipFastLoadMs=%d%n",
                        size, size, size, rooms, expectedA, rooms, save.rawBytes(), save.archiveBytes(),
                        (double) save.archiveBytes() / (double) save.rawBytes(), save.rawMillis(),
                        save.archiveMillis(), saveMs, gzipDirectReadMs, gzipInitMs, gzRs.fastLoadMillis());
                gzRs.runtime().close();

                assertTrue(readMs < 3000, "R" + size + " direct readFastSnapshot was " + readMs + "ms");
                assertTrue(initMs < 3000, "R" + size + " RegionService fast init was " + initMs + "ms");
                assertTrue(gzipDirectReadMs < 3000, "R" + size + " direct gzip readFastSnapshot was "
                        + gzipDirectReadMs + "ms");
                assertTrue(gzipInitMs < 3000, "R" + size + " gzip RegionService init was " + gzipInitMs + "ms");
            }
        }
    }
}
