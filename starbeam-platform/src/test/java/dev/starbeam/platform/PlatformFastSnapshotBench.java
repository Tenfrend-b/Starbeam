package dev.starbeam.platform;

import dev.starbeam.engine.FastSnapshot;
import dev.starbeam.engine.SealEngine;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Files;
import java.nio.file.Path;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Opt-in platform-level benchmark (not part of the default surefire include patterns; run with
 * {@code -Dtest=PlatformFastSnapshotBench}). Builds a 200-span sealed shell in a 512^3 domain
 * through the normal baseline scan, saves a fast snapshot non-destructively, purely unloads and
 * measures the resulting platform cold load. Nothing here changes engine code.
 */
class PlatformFastSnapshotBench {
    private static void buildShell(PlatformHarness.FakeWorld w, int lo, int hi) {
        for (int y = lo; y <= hi; y++) {
            for (int z = lo; z <= hi; z++) {
                for (int x = lo; x <= hi; x++) {
                    if (x == lo || x == hi || y == lo || y == hi || z == lo || z == hi) {
                        w.setPassable(x, y, z, false);
                    }
                }
            }
        }
    }

    /** 512^3 domain, hollow barrier cube [156..355]^3 => 198^3 = 7,762,392 A in one group. */
    @Test
    void shell200InR512Domain(@TempDir Path dir) throws Exception {
        long tAll = System.nanoTime();
        int n = 512;
        int lo = 156;
        int hi = 355;
        PlatformHarness.FakeWorld w = new PlatformHarness.FakeWorld("test:bench-shell200", n, n, n);
        buildShell(w, lo, hi);
        long expectedA = 198L * 198L * 198L;
        PlatformService s = new PlatformService(ServiceHarness.config(dir, "test:bench-shell200")
                .archiveEnabled(false).build());
        s.addRegion(ServiceHarness.spec("bench", "test:bench-shell200", 0, 0, 0, n, n, n), w);
        s.init();
        try {
            long t0 = System.nanoTime();
            String loaded = s.loadRegion("bench");
            long baselineMs = (System.nanoTime() - t0) / 1_000_000L;
            assertTrue(loaded.contains("region bench loaded"), loaded);
            PlatformRegion r = s.region("bench");
            assertEquals("baseline", r.lastBuild());
            long a = r.engine().aCount();
            int groups = r.engine().activeGroups();
            assertEquals(expectedA, a, "baseline A");
            assertEquals(1, groups, "baseline groups");
            System.out.println("[bench] shell200 baseline scan: " + baselineMs + " ms A=" + a);

            long t1 = System.nanoTime();
            String saved = s.saveRegion("bench");
            long saveMs = (System.nanoTime() - t1) / 1_000_000L;
            assertTrue(saved.contains("fast snapshot saved"), saved);
            Path snap = s.fastSnapshotFile("bench");
            Path gz = s.fastSnapshotArchiveFile("bench");
            long bytes = Files.size(snap);
            long gzBytes = Files.size(gz);
            assertEquals(bytes, r.lastFastSnapshotSaveBytes());
            assertEquals(gzBytes, r.lastFastSnapshotArchiveBytes());
            assertTrue(r.lastFastSnapshotDual());
            assertEquals(a, r.engine().aCount(), "save must not change A");
            assertTrue(r.isLoaded());
            assertEquals(SealEngine.readFastSnapshotMeta(snap).aCount, SealEngine.readFastSnapshotMeta(gz).aCount,
                    "hot and gzip metadata agree");
            Path expanded = dir.resolve("expanded.sbsnap");
            FastSnapshot.gunzipFile(gz, expanded);
            assertEquals(-1L, Files.mismatch(snap, expanded), "gzip expands to the exact hot bytes");
            Files.deleteIfExists(expanded);
            System.out.println("[bench] shell200 non-destructive dual save: " + saveMs + " ms ("
                    + r.lastFastSnapshotSaveMillis() + " ms reported, gzip=" + r.lastFastSnapshotArchiveMillis()
                    + " ms) hotBytes=" + bytes + " gzipBytes=" + gzBytes);

            long t2 = System.nanoTime();
            String unloaded = s.unloadRegion("bench");
            long unloadMs = (System.nanoTime() - t2) / 1_000_000L;
            assertTrue(unloaded.contains("region bench unloaded"), unloaded);
            assertFalse(s.region("bench").isLoaded());
            assertFalse(Files.exists(s.archiveFile("bench")));
            assertFalse(Files.exists(s.sbmFile("bench")));
            assertTrue(Files.isRegularFile(snap));
            assertTrue(Files.isRegularFile(gz));
            assertFalse(Files.exists(s.archiveFile("bench")), "pure unload writes no group archive");

            // Delete the hot file: loadRegion must cold-load from the gzip archive and materialize hot.
            Files.delete(snap);
            long tGz = System.nanoTime();
            String loadedGz = s.loadRegion("bench");
            long gzColdMs = (System.nanoTime() - tGz) / 1_000_000L;
            PlatformRegion rg = s.region("bench");
            assertTrue(loadedGz.contains("region bench loaded"), loadedGz);
            assertTrue(rg.loadedFromFastSnapshot(), rg.host().lastSnapshotNote());
            assertTrue(rg.loadedFromFastSnapshotArchive(), rg.host().lastSnapshotNote());
            assertEquals("fast-snapshot", rg.lastBuild());
            assertEquals(expectedA, rg.engine().aCount(), "gzip cold-loaded A");
            assertEquals(1, rg.engine().activeGroups(), "gzip cold-loaded groups");
            var qg = s.query("test:bench-shell200", 255, 255, 255);
            assertEquals(dev.starbeam.platform.api.PlatformVerdict.SEALED, qg.verdict());
            assertEquals(expectedA, qg.groupSize());
            assertTrue(Files.isRegularFile(snap), "gzip cold load materializes the hot snapshot");
            assertEquals(bytes, Files.size(snap), "materialized hot size matches original hot");
            System.out.println("[bench] shell200 pure-unload->gzip cold load: " + gzColdMs
                    + " ms (host=" + rg.host().lastLoadMillis() + " ms, gzipBytes=" + gzBytes
                    + ", hot materialized=" + Files.size(snap) + " bytes)");
            assertTrue(gzColdMs < 3000L, "platform shell200 gzip cold load must be < 3s, was " + gzColdMs + " ms");

            // Now the materialized hot snapshot exists: measure the hot cold load after another unload.
            s.unloadRegion("bench");
            long t3 = System.nanoTime();
            String reloaded = s.loadRegion("bench");
            long coldMs = (System.nanoTime() - t3) / 1_000_000L;
            long hostLoadMs = s.region("bench").host().lastLoadMillis();
            assertTrue(reloaded.contains("region bench loaded"), reloaded);
            PlatformRegion r2 = s.region("bench");
            assertTrue(r2.loadedFromFastSnapshot(), r2.host().lastSnapshotNote());
            assertFalse(r2.loadedFromFastSnapshotArchive(), "materialized hot wins over gzip");
            assertEquals("fast-snapshot", r2.lastBuild());
            assertEquals(expectedA, r2.engine().aCount(), "cold-loaded A");
            assertEquals(1, r2.engine().activeGroups(), "cold-loaded groups");
            var q = s.query("test:bench-shell200", 255, 255, 255);
            assertEquals(dev.starbeam.platform.api.PlatformVerdict.SEALED, q.verdict());
            assertEquals(expectedA, q.groupSize());
            long verifyStart = System.nanoTime();
            assertTrue(r2.engine().verify().ok, "cold-loaded engine verify");
            long verifyMs = (System.nanoTime() - verifyStart) / 1_000_000L;
            long totalMs = (System.nanoTime() - tAll) / 1_000_000L;
            System.out.println("[bench] shell200 pure unload: " + unloadMs + " ms");
            System.out.println("[bench] shell200 pure-unload->loadRegion hot cold load: " + coldMs
                    + " ms (hostStart=" + hostLoadMs + " ms, verify=" + verifyMs + " ms, bytes=" + bytes
                    + ", total=" + totalMs + " ms)");
            assertTrue(coldMs < 3000L, "platform shell200 cold load must be < 3s, was " + coldMs + " ms");
        } finally {
            s.close();
        }
    }
}
