package dev.starbeam.platform;

import dev.starbeam.engine.FastSnapshot;
import dev.starbeam.engine.SealEngine;
import dev.starbeam.platform.ServiceHarness.Backing;
import dev.starbeam.platform.api.BlockKinds;
import dev.starbeam.platform.api.PlatformGroupInfo;
import dev.starbeam.platform.api.PlatformQueryResult;
import dev.starbeam.platform.api.PlatformVerdict;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionException;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Platform lifecycle: non-destructive fast snapshot save (save-only, still loaded), pure unload (no
 * files written), fast cold load via {@code .sbsnap} with metadata validation/fallback, user-pause
 * preservation and edits queued during a save. Uses the shared fake world/service harness.
 */
class PlatformFastSnapshotTest {
    private static final String W = "test:lifecycle";
    private static final int[] DOOR = {8, 5, 5};

    private Backing backing;
    private Map<String, Backing> backings;
    private PlatformService service;

    private void start(Path dir) {
        backing = ServiceHarness.world(W, 32, 32, 32);
        backing.buildBox(2, 2, 2, "minecraft:stone");
        backings = new LinkedHashMap<>();
        backings.put(W, backing);
        service = new PlatformService(ServiceHarness.config(dir, W).preload(true).build());
        service.setWorldFactory(ServiceHarness.factory(backings, null));
        service.addRegion(ServiceHarness.spec("alpha", W, 0, 0, 0, 32, 32, 32));
        service.init();
    }

    private void setDoor(boolean passable) {
        backing.setPassable(DOOR[0], DOOR[1], DOOR[2], passable);
        assertTrue(service.notifyBlockChanged(W, DOOR[0], DOOR[1], DOOR[2]));
        assertTrue(service.flushNow(5000), service.syncBacklogLine());
    }

    private static List<PlatformEdit> wallAtX(int x) {
        List<PlatformEdit> edits = new ArrayList<>();
        for (int y = 3; y <= 7; y++) {
            for (int z = 3; z <= 7; z++) {
                edits.add(new PlatformEdit(x, y, z, BlockKinds.STONE));
            }
        }
        return edits;
    }

    private static List<PlatformEdit> airAtX(int x) {
        List<PlatformEdit> edits = new ArrayList<>();
        for (int y = 3; y <= 7; y++) {
            for (int z = 3; z <= 7; z++) {
                edits.add(new PlatformEdit(x, y, z, BlockKinds.AIR));
            }
        }
        return edits;
    }

    /** A hollow barrier cube [lo..hi]^3 in a larger FakeWorld (interior is one SEALED group). */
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

    private static void assertTwoGroups(PlatformService s) {
        List<PlatformGroupInfo> groups = s.groups();
        assertEquals(2, groups.size(), groups.toString());
        int min = Integer.MAX_VALUE;
        int max = Integer.MIN_VALUE;
        for (PlatformGroupInfo g : groups) {
            assertEquals(PlatformVerdict.SEALED, g.verdict(), g.toString());
            min = Math.min(min, g.size());
            max = Math.max(max, g.size());
        }
        assertEquals(50, min);
        assertEquals(50, max);
    }

    /** Hot and gzip snapshots must carry identical metadata and expand to byte-identical raw files. */
    private static void assertDualPairMatches(Path hot, Path gz, Path scratchDir) throws Exception {
        assertTrue(Files.isRegularFile(hot), "hot snapshot exists: " + hot);
        assertTrue(Files.isRegularFile(gz), "gzip snapshot archive exists: " + gz);
        FastSnapshot.Meta hm = SealEngine.readFastSnapshotMeta(hot);
        FastSnapshot.Meta gm = SealEngine.readFastSnapshotMeta(gz);
        assertEquals(hm.world, gm.world);
        assertEquals(hm.originX, gm.originX);
        assertEquals(hm.originY, gm.originY);
        assertEquals(hm.originZ, gm.originZ);
        assertEquals(hm.sizeX, gm.sizeX);
        assertEquals(hm.sizeY, gm.sizeY);
        assertEquals(hm.sizeZ, gm.sizeZ);
        assertEquals(hm.revision, gm.revision);
        assertEquals(hm.epoch, gm.epoch);
        assertEquals(hm.policy, gm.policy);
        assertEquals(hm.island, gm.island);
        assertEquals(hm.groupCount, gm.groupCount);
        assertEquals(hm.blockCount, gm.blockCount);
        assertEquals(hm.aCount, gm.aCount);
        Path raw = scratchDir.resolve("expanded-" + System.nanoTime() + ".sbsnap");
        try {
            FastSnapshot.gunzipFile(gz, raw);
            assertArrayEquals(Files.readAllBytes(hot), Files.readAllBytes(raw),
                    "gunzip(.sbsnap.gz) must reproduce the exact hot .sbsnap bytes");
        } finally {
            Files.deleteIfExists(raw);
        }
        SealEngine hotEngine = SealEngine.readFastSnapshot(hot).engine();
        SealEngine gzEngine = SealEngine.readFastSnapshot(gz).engine();
        assertEquals(hotEngine.aCount(), gzEngine.aCount());
        assertEquals(hotEngine.activeGroups(), gzEngine.activeGroups());
        assertEquals(hotEngine.revision(), gzEngine.revision());
        assertTrue(gzEngine.verify().ok);
    }

    @Test
    void saveRegionIsNonDestructiveKeepsLoadedStateAndAllowsFurtherEdits(@TempDir Path dir) throws Exception {
        start(dir);
        try {
            setDoor(true);
            PlatformRegion r = service.region("alpha");
            PlatformHost h = r.host();
            SealEngine e = r.engine();
            long rev = h.revision();
            long ep = h.epoch();
            int aCount = e.aCount();
            int activeGroups = e.activeGroups();
            byte[] pageStates = e.map().copyPageStates();
            PlatformQueryResult before = service.query(W, 5, 5, 5);
            assertEquals(PlatformVerdict.OPEN, before.verdict());
            assertFalse(before.a(), "the opened rod cell is no longer A");
            assertEquals(1, before.groupsTouching().length);
            assertEquals(120, service.groups().get(0).size());

            Path snap = service.fastSnapshotFile("alpha");
            Path gz = service.fastSnapshotArchiveFile("alpha");
            assertEquals(dir.resolve("regions/alpha/starmap/domain.sbsnap").toAbsolutePath(),
                    snap.toAbsolutePath(), "fast snapshot is region-unique and next to .sbm");
            assertEquals(dir.resolve("regions/alpha/starmap/domain.sbsnap.gz").toAbsolutePath(),
                    gz.toAbsolutePath(), "gzip archive is the same name plus .gz");
            assertEquals(gz.toAbsolutePath(), r.fastSnapshotArchiveFile().toAbsolutePath());
            assertFalse(Files.exists(snap));
            assertFalse(Files.exists(gz));
            String saved = service.saveRegion("alpha");
            assertTrue(saved.contains("fast snapshot saved"), saved);
            assertTrue(saved.contains("dual"), saved);
            assertTrue(saved.contains("bytes=" + Files.size(snap)), saved);
            assertTrue(saved.contains("archiveBytes=" + Files.size(gz)), saved);
            assertTrue(Files.isRegularFile(gz), "dual save writes the gzip archive too");
            assertDualPairMatches(snap, gz, dir);

            // Still loaded, same host/engine/revision/epoch/state; the save did not mutate memory.
            assertTrue(r.isLoaded());
            assertTrue(service.region("alpha").isLoaded());
            assertSame(h, r.host(), "same host instance after save");
            assertSame(e, r.engine(), "same engine instance after save");
            assertEquals(rev, h.revision(), "save must not change the revision");
            assertEquals(ep, h.epoch(), "save must not change the epoch");
            assertEquals(aCount, e.aCount());
            assertEquals(activeGroups, e.activeGroups());
            assertArrayEquals(pageStates, e.map().copyPageStates(), "save must not change map pages");
            assertTrue(e.verify().ok);
            PlatformQueryResult after = service.query(W, 5, 5, 5);
            assertEquals(before.verdict(), after.verdict());
            assertEquals(before.groupSize(), after.groupSize());
            assertEquals(before.revision(), after.revision());
            assertEquals(1, service.groups().size());
            assertTrue(h.isQuiescent());

            // Host/region diagnostics and file metadata agree.
            assertEquals(Files.size(snap), h.lastSnapshotSaveBytes());
            assertEquals(Files.size(snap), r.lastFastSnapshotSaveBytes());
            assertEquals(Files.size(gz), h.lastSnapshotArchiveBytes());
            assertEquals(Files.size(gz), r.lastFastSnapshotArchiveBytes());
            assertTrue(h.lastSnapshotArchiveMillis() >= 0);
            assertTrue(r.lastFastSnapshotArchiveMillis() >= 0);
            assertTrue(h.lastSnapshotDual());
            assertTrue(r.lastFastSnapshotDual());
            assertEquals(rev, h.lastSnapshotSaveRevision());
            assertEquals(rev, r.lastFastSnapshotSaveRevision());
            assertEquals(ep, h.lastSnapshotSaveEpoch());
            assertTrue(h.lastSnapshotSaveMillis() >= 0);
            assertTrue(r.lastFastSnapshotSaveMillis() >= 0);
            assertEquals(0, h.runtime().workerPauseDepth());
            assertFalse(h.runtime().isWorkerPaused(), "save must release its internal pause");

            FastSnapshot.Meta meta = SealEngine.readFastSnapshotMeta(snap);
            assertEquals(W, meta.world);
            assertEquals(0, meta.originX);
            assertEquals(0, meta.originY);
            assertEquals(0, meta.originZ);
            assertEquals(32, meta.sizeX);
            assertEquals(32, meta.sizeY);
            assertEquals(32, meta.sizeZ);
            assertEquals(rev, meta.revision);
            assertEquals(ep, meta.epoch);
            assertEquals("platform-v1", meta.policy);
            assertEquals("-", meta.island);
            assertEquals(aCount, meta.aCount);
            assertEquals(activeGroups, meta.groupCount);

            // Saving again is repeatable and still non-destructive.
            String again = r.saveFastSnapshot();
            assertTrue(again.contains("fast snapshot saved"), again);
            assertEquals(rev, h.revision());
            assertSame(e, r.engine());

            // Continue editing after save: close door -> SEALED 125; wall split -> two groups;
            // remove wall -> merge back to one 125-cell group; A-/A+ all through the normal runtime.
            setDoor(false);
            assertEquals(PlatformVerdict.SEALED, service.query(W, 5, 5, 5).verdict());
            assertEquals(125, service.query(W, 5, 5, 5).groupSize());
            r.applyWorldEdits(wallAtX(5));
            assertTwoGroups(service);
            assertEquals(100, r.engine().aCount());
            assertTrue(r.engine().verify().ok);
            r.applyWorldEdits(airAtX(5));
            assertEquals(1, service.groups().size());
            assertEquals(125, service.groups().get(0).size());
            assertEquals(PlatformVerdict.SEALED, service.query(W, 5, 5, 5).verdict());
            assertTrue(r.engine().verify().ok);
        } finally {
            service.close();
        }
    }

    @Test
    void editsNotifiedDuringSaveStayQueuedUntilTheSaveEnds(@TempDir Path dir) throws Exception {
        start(dir);
        PlatformHost h = service.region("alpha").host();
        try {
            final long revBefore = h.revision();
            final int aBefore = h.engine().aCount();
            CountDownLatch entered = new CountDownLatch(1);
            CountDownLatch release = new CountDownLatch(1);
            h.setSnapshotSaveHook(() -> {
                entered.countDown();
                try {
                    assertTrue(release.await(15, TimeUnit.SECONDS), "test release latch");
                } catch (InterruptedException e) {
                    Thread.currentThread().interrupt();
                }
            });
            CompletableFuture<String> saving = CompletableFuture.supplyAsync(() -> {
                try {
                    return service.saveRegion("alpha");
                } catch (IOException e) {
                    throw new CompletionException(e);
                }
            });
            assertTrue(entered.await(5, TimeUnit.SECONDS), "save reached its paused write window");
            assertTrue(h.runtime().isWorkerPaused(), "worker paused during save");
            assertEquals(1, h.runtime().workerPauseDepth());

            // Edit while the save is held open: notify through the normal bridge + tick path.
            backing.setPassable(DOOR[0], DOOR[1], DOOR[2], true);
            assertTrue(service.notifyBlockChanged(W, DOOR[0], DOOR[1], DOOR[2]));
            service.tick();
            assertEquals(PlatformVerdict.PENDING, service.query(W, 5, 5, 5).verdict(),
                    "edit notified during save must not be applied or answered stale");
            assertEquals(revBefore, h.revision(), "accepted/queued edit must not apply while save is paused");
            assertEquals(aBefore, h.engine().aCount());
            assertTrue(h.runtime().isWorkerPaused());

            release.countDown();
            String msg = saving.get(15, TimeUnit.SECONDS);
            assertTrue(msg.contains("fast snapshot saved"), msg);
            assertTrue(service.region("alpha").isLoaded(), "save-only leaves the region loaded");
            assertEquals(revBefore, h.revision(), "save itself does not apply the queued edit");
            assertFalse(h.runtime().isWorkerPaused(), "internal pause released after save");
            assertEquals(0, h.runtime().workerPauseDepth());

            // The snapshot is the pre-edit published state.
            FastSnapshot.Meta meta = SealEngine.readFastSnapshotMeta(service.fastSnapshotFile("alpha"));
            assertEquals(revBefore, meta.revision);
            assertEquals(aBefore, meta.aCount, "snapshot captured the applied state before the queued edit");
            assertEquals(125, aBefore);
            FastSnapshot.Meta gzMeta = SealEngine.readFastSnapshotMeta(service.fastSnapshotArchiveFile("alpha"));
            assertEquals(revBefore, gzMeta.revision, "gzip archive captured the same pre-edit published state");
            assertEquals(aBefore, gzMeta.aCount);

            // After the save the queued edit applies through the normal tick/flush path.
            assertTrue(service.flushNow(5000), service.syncBacklogLine());
            PlatformQueryResult q = service.query(W, 5, 5, 5);
            assertEquals(PlatformVerdict.OPEN, q.verdict());
            assertEquals(1, q.groupsTouching().length);
            assertEquals(120, service.groups().get(0).size());
            assertTrue(h.revision() > revBefore, "edit applied after save completed");
            assertEquals(120, h.engine().aCount());
            assertTrue(h.engine().verify().ok);
            assertTrue(h.isQuiescent());
        } finally {
            h.setSnapshotSaveHook(null);
            service.close();
        }
    }

    @Test
    void userPauseIsPreservedBySaveAndQueuedWorkAppliesAfterUserResume(@TempDir Path dir) throws Exception {
        start(dir);
        PlatformHost h = service.region("alpha").host();
        try {
            h.pauseWorker();
            assertEquals(1, h.runtime().workerPauseDepth());
            long rev0 = h.revision();
            String first = service.saveRegion("alpha");
            assertTrue(first.contains("fast snapshot saved"), first);
            assertTrue(h.runtime().isWorkerPaused(), "save must preserve an existing user pause");
            assertEquals(1, h.runtime().workerPauseDepth(), "user pause depth restored, not cleared");
            assertEquals(rev0, h.revision());
            assertEquals(PlatformVerdict.SEALED, service.query(W, 5, 5, 5).verdict());
            assertTrue(h.engine().verify().ok);

            // Queue a batch behind the user pause, then save again: the snapshot is the applied state.
            backing.setPassable(DOOR[0], DOOR[1], DOOR[2], true);
            h.notifyBlockChanged(DOOR[0], DOOR[1], DOOR[2]);
            assertTrue(h.tick(), "batch accepted (worker paused, not applied)");
            long applied = h.revision();
            long accepted = h.runtime().acceptedRevision();
            assertTrue(accepted > applied, "accepted batch waits behind the user pause");
            assertEquals(PlatformVerdict.PENDING, service.query(W, 5, 5, 5).verdict());

            String second = service.saveRegion("alpha");
            assertTrue(second.contains("fast snapshot saved"), second);
            assertTrue(h.runtime().isWorkerPaused(), "user pause still active after save");
            assertEquals(1, h.runtime().workerPauseDepth());
            assertEquals(applied, h.revision(), "save did not apply the accepted batch");
            assertEquals(accepted, h.runtime().acceptedRevision(), "save did not drop or alter the queue");
            assertEquals(PlatformVerdict.PENDING, service.query(W, 5, 5, 5).verdict());
            assertTrue(h.engine().verify().ok, "applied map remains consistent pre-edit baseline");
            FastSnapshot.Meta meta = SealEngine.readFastSnapshotMeta(service.fastSnapshotFile("alpha"));
            assertEquals(applied, meta.revision);
            assertEquals(125, meta.aCount, "snapshot holds the published/applied state only");
            FastSnapshot.Meta gzMeta = SealEngine.readFastSnapshotMeta(service.fastSnapshotArchiveFile("alpha"));
            assertEquals(applied, gzMeta.revision);
            assertEquals(125, gzMeta.aCount);

            h.resumeWorker();
            assertEquals(0, h.runtime().workerPauseDepth());
            assertTrue(h.flushNow(5000), h.stats());
            PlatformQueryResult q = service.query(W, 5, 5, 5);
            assertEquals(PlatformVerdict.OPEN, q.verdict());
            assertEquals(1, q.groupsTouching().length);
            assertEquals(120, service.groups().get(0).size());
            assertEquals(accepted, h.revision());
            assertTrue(h.engine().verify().ok);
        } finally {
            h.resumeWorker();
            service.close();
        }
    }

    @Test
    void pureUnloadWritesNothingAndLoadRegionColdLoadsFromFastSnapshot(@TempDir Path dir) throws Exception {
        start(dir);
        try {
            setDoor(true);
            PlatformRegion r = service.region("alpha");
            PlatformHost h = r.host();
            long rev = h.revision();
            long ep = h.epoch();
            int aCount = h.engine().aCount();
            int groups = h.engine().activeGroups();
            assertEquals(120, aCount);
            assertEquals(1, groups);
            String saved = service.saveRegion("alpha");
            assertTrue(saved.contains("fast snapshot saved"), saved);
            Path snap = service.fastSnapshotFile("alpha");
            Path gz = service.fastSnapshotArchiveFile("alpha");
            long snapSize = Files.size(snap);
            long snapMtime = Files.getLastModifiedTime(snap).toMillis();
            long gzSize = Files.size(gz);
            long gzMtime = Files.getLastModifiedTime(gz).toMillis();
            assertDualPairMatches(snap, gz, dir);

            String unloaded = service.unloadRegion("alpha");
            assertTrue(unloaded.contains("region alpha unloaded"), unloaded);
            assertFalse(r.isLoaded());
            assertNull(r.host());
            assertNull(r.engine());
            assertFalse(Files.exists(service.archiveFile("alpha")), "pure unload must not write latest.tsv");
            assertFalse(Files.exists(service.sbmFile("alpha")), "pure unload must not write domain.sbm");
            assertTrue(Files.isRegularFile(snap), "pure unload keeps the previously saved snapshot");
            assertTrue(Files.isRegularFile(gz), "pure unload keeps the previously saved gzip archive");
            assertEquals(snapSize, Files.size(snap), "pure unload must not rewrite the snapshot");
            assertEquals(snapMtime, Files.getLastModifiedTime(snap).toMillis(),
                    "pure unload must not touch the snapshot mtime");
            assertEquals(gzSize, Files.size(gz), "pure unload must not rewrite the gzip archive");
            assertEquals(gzMtime, Files.getLastModifiedTime(gz).toMillis(),
                    "pure unload must not touch the gzip archive mtime");

            // Cold load: no archive/SBM exists, so the only possible source is the fast snapshot.
            long t0 = System.nanoTime();
            String loaded = service.loadRegion("alpha");
            long coldMs = (System.nanoTime() - t0) / 1_000_000L;
            assertTrue(loaded.contains("region alpha loaded"), loaded);
            PlatformRegion r2 = service.region("alpha");
            assertTrue(r2.isLoaded());
            assertEquals("fast-snapshot", r2.lastBuild(), "loadRegion must prefer the fast snapshot");
            assertTrue(r2.loadedFromFastSnapshot());
            assertFalse(r2.loadedFromFastSnapshotArchive(), "hot snapshot was present, so it wins over .gz");
            assertTrue(r2.host().loadedFromFastSnapshot());
            assertEquals("loaded: " + snap.toAbsolutePath(), r2.host().lastSnapshotNote());
            assertTrue(r2.lastLoadMillis() >= 0);
            assertTrue(r2.host().lastLoadMillis() >= 0);
            assertEquals(snapSize, r2.host().lastSnapshotLoadBytes());
            assertEquals(ep, r2.epoch(), "snapshot restores the saved epoch");
            assertEquals(rev, r2.host().revision(), "snapshot restores the saved revision");

            PlatformQueryResult q = service.query(W, 5, 5, 5);
            assertEquals(PlatformVerdict.OPEN, q.verdict(), "A/group/query state restored from fast snapshot");
            assertEquals(1, q.groupsTouching().length);
            assertEquals(1, service.groups().size());
            assertEquals(120, service.groups().get(0).size());
            assertEquals(PlatformVerdict.OPEN, service.groups().get(0).verdict());
            assertEquals(aCount, r2.engine().aCount());
            assertEquals(groups, r2.engine().activeGroups());
            assertTrue(r2.engine().verify().ok);
            assertTrue(r2.auditDeep(), "lazy topology/per-group partition must match the BFS oracle after load");
            assertTrue(coldMs < 3000L, "small-map cold load must be < 3s, was " + coldMs + " ms");
            System.out.println("[fast-snapshot] alpha 32^3 pure-unload->cold-load: " + coldMs
                    + " ms hostLoad=" + r2.host().lastLoadMillis() + " ms bytes=" + snapSize);

            // Continue editing on the restored region: A-/A+/split/merge all still work.
            setDoor(false);
            assertEquals(PlatformVerdict.SEALED, service.query(W, 5, 5, 5).verdict());
            assertEquals(125, service.query(W, 5, 5, 5).groupSize());
            r2.applyWorldEdits(wallAtX(5));
            assertTwoGroups(service);
            assertEquals(2, r2.engine().activeGroups());
            assertTrue(r2.engine().verify().ok);
            r2.applyWorldEdits(airAtX(5));
            assertEquals(1, service.groups().size());
            assertEquals(125, service.groups().get(0).size());
            assertTrue(r2.engine().verify().ok);

            // Save the post-edit state, unload purely and cold-load again: the new state is restored.
            service.saveRegion("alpha");
            long rev2 = r2.host().revision();
            service.unloadRegion("alpha");
            assertTrue(service.loadRegion("alpha").contains("region alpha loaded"));
            PlatformRegion r3 = service.region("alpha");
            assertTrue(r3.loadedFromFastSnapshot());
            assertEquals(rev2, r3.host().revision());
            assertEquals(PlatformVerdict.SEALED, service.query(W, 5, 5, 5).verdict());
            assertEquals(125, service.query(W, 5, 5, 5).groupSize());
            assertTrue(r3.engine().verify().ok);
        } finally {
            service.close();
        }
    }

    @Test
    void failedSaveKeepsRegionUsableAndPreviousSnapshotIntact(@TempDir Path dir) throws Exception {
        start(dir);
        PlatformRegion r = service.region("alpha");
        PlatformHost h = r.host();
        try {
            assertTrue(r.saveFastSnapshot().contains("fast snapshot saved"));
            Path snap = r.fastSnapshotFile();
            byte[] before = Files.readAllBytes(snap);
            long rev = h.revision();
            int aCount = h.engine().aCount();

            h.setSnapshotSaveHook(() -> {
                throw new IllegalStateException("boom-injected");
            });
            IOException ex = assertThrows(IOException.class, r::saveFastSnapshot);
            assertTrue(ex.getMessage().contains("boom-injected"), ex.getMessage());
            assertTrue(r.isLoaded(), "failed save keeps the region loaded");
            assertSame(h, r.host());
            assertFalse(h.runtime().isWorkerPaused(), "worker resumed after failed save");
            assertEquals(0, h.runtime().workerPauseDepth());
            assertEquals(rev, h.revision());
            assertEquals(aCount, h.engine().aCount());
            assertTrue(h.engine().verify().ok);
            assertArrayEquals(before, Files.readAllBytes(snap), "failed save must leave the previous snapshot intact");
            assertFalse(Files.exists(snap.resolveSibling("domain.sbsnap.pending")), "no staging file left behind");
            assertEquals(PlatformVerdict.SEALED, service.query(W, 5, 5, 5).verdict());
            assertTrue(service.region("alpha").lastError().contains("fast snapshot save failed"),
                    service.region("alpha").lastError());

            // A failure while a user pause is active must still restore the user pause depth.
            h.pauseWorker();
            IOException ex2 = assertThrows(IOException.class, r::saveFastSnapshot);
            assertTrue(ex2.getMessage().contains("boom-injected"), ex2.getMessage());
            assertTrue(h.runtime().isWorkerPaused(), "user pause preserved after failed save");
            assertEquals(1, h.runtime().workerPauseDepth());
            assertEquals(rev, h.revision());
            assertArrayEquals(before, Files.readAllBytes(snap));
            h.resumeWorker();

            // Recovery: clear the fault, save again; the region is still fully usable.
            h.setSnapshotSaveHook(null);
            String again = r.saveFastSnapshot();
            assertTrue(again.contains("fast snapshot saved"), again);
            assertTrue(Files.size(snap) > 0);
            assertFalse(h.runtime().isWorkerPaused());
            setDoor(true);
            assertEquals(PlatformVerdict.OPEN, service.query(W, 5, 5, 5).verdict());
            assertTrue(h.engine().verify().ok);
        } finally {
            h.setSnapshotSaveHook(null);
            h.resumeWorker();
            service.close();
        }
    }

    @Test
    void saveAndUnloadRegionRetainsLegacyArchiveBehaviorAndPureUnloadLeavesFilesUntouched(@TempDir Path dir)
            throws Exception {
        start(dir);
        try {
            setDoor(true);
            Path snap = service.fastSnapshotFile("alpha");
            Path gz = service.fastSnapshotArchiveFile("alpha");
            Path archive = service.archiveFile("alpha");
            Path sbm = service.sbmFile("alpha");
            String res = service.saveAndUnloadRegion("alpha");
            assertTrue(res.contains("region alpha unloaded"), res);
            assertFalse(service.region("alpha").isLoaded());
            assertTrue(Files.isRegularFile(snap), "saveAndUnloadRegion saves the fast snapshot");
            assertTrue(Files.isRegularFile(gz), "saveAndUnloadRegion saves the gzip fast snapshot archive");
            assertTrue(Files.isRegularFile(archive), "legacy saveAndUnload keeps the group archive");
            assertTrue(Files.isRegularFile(sbm), "legacy saveAndUnload keeps the .sbm");
            assertDualPairMatches(snap, gz, dir);
            FastSnapshot.Meta meta = SealEngine.readFastSnapshotMeta(snap);
            assertEquals(120, meta.aCount);
            assertEquals(1, meta.groupCount);

            assertTrue(service.loadRegion("alpha").contains("region alpha loaded"));
            assertTrue(service.region("alpha").loadedFromFastSnapshot());
            assertEquals(PlatformVerdict.OPEN, service.query(W, 5, 5, 5).verdict());
            assertEquals(120, service.groups().get(0).size());

            // With archive/SBM/snapshot files all present, pure unload must not touch any of them.
            long snapMtime = Files.getLastModifiedTime(snap).toMillis();
            long gzMtime = Files.getLastModifiedTime(gz).toMillis();
            long archiveMtime = Files.getLastModifiedTime(archive).toMillis();
            long sbmMtime = Files.getLastModifiedTime(sbm).toMillis();
            Thread.sleep(30L);
            assertTrue(service.unloadRegion("alpha").contains("region alpha unloaded"));
            assertEquals(snapMtime, Files.getLastModifiedTime(snap).toMillis(), "snapshot mtime unchanged");
            assertEquals(gzMtime, Files.getLastModifiedTime(gz).toMillis(), "gzip archive mtime unchanged");
            assertEquals(archiveMtime, Files.getLastModifiedTime(archive).toMillis(), "archive mtime unchanged");
            assertEquals(sbmMtime, Files.getLastModifiedTime(sbm).toMillis(), "sbm mtime unchanged");

            // And the snapshot still cold-loads the same state after the pure unload.
            assertTrue(service.loadRegion("alpha").contains("region alpha loaded"));
            assertTrue(service.region("alpha").loadedFromFastSnapshot());
            assertEquals(PlatformVerdict.OPEN, service.query(W, 5, 5, 5).verdict());
            assertEquals(120, service.groups().get(0).size());
        } finally {
            service.close();
        }
    }

    @Test
    void saveAllRegionsAndUnloadAllAreSaveOnlyAndPureRespectively(@TempDir Path dir) throws Exception {
        String world = "test:multi-lifecycle";
        Backing b = ServiceHarness.world(world, 32, 32, 32);
        b.buildBox(2, 2, 2, "minecraft:stone");
        b.buildBox(18, 2, 2, "minecraft:stone");
        Map<String, Backing> map = new LinkedHashMap<>();
        map.put(world, b);
        PlatformService s = new PlatformService(ServiceHarness.config(dir, world).preload(true).build());
        s.setWorldFactory(ServiceHarness.factory(map, null));
        s.addRegion(ServiceHarness.spec("alpha", world, 0, 0, 0, 16, 32, 32));
        s.addRegion(ServiceHarness.spec("beta", world, 16, 0, 0, 16, 32, 32));
        s.init();
        try {
            assertEquals(2, s.loadedCount());
            for (String id : List.of("alpha", "beta")) {
                assertEquals("baseline", s.region(id).lastBuild());
                assertFalse(s.region(id).loadedFromFastSnapshot());
            }
            assertEquals(PlatformVerdict.SEALED, s.query(world, 5, 5, 5).verdict());
            assertEquals(PlatformVerdict.SEALED, s.query(world, 21, 5, 5).verdict());

            String saved = s.saveAllRegions();
            assertTrue(saved.contains("[alpha] fast snapshot saved"), saved);
            assertTrue(saved.contains("[beta] fast snapshot saved"), saved);
            assertTrue(Files.isRegularFile(dir.resolve("regions/alpha/starmap/domain.sbsnap")));
            assertTrue(Files.isRegularFile(dir.resolve("regions/alpha/starmap/domain.sbsnap.gz")));
            assertTrue(Files.isRegularFile(dir.resolve("regions/beta/starmap/domain.sbsnap")));
            assertTrue(Files.isRegularFile(dir.resolve("regions/beta/starmap/domain.sbsnap.gz")));
            assertDualPairMatches(dir.resolve("regions/alpha/starmap/domain.sbsnap"),
                    dir.resolve("regions/alpha/starmap/domain.sbsnap.gz"), dir);
            assertEquals(2, s.loadedCount(), "saveAllRegions keeps every region loaded");
            assertFalse(Files.exists(s.archiveFile("alpha")));
            assertFalse(Files.exists(s.sbmFile("alpha")));
            assertEquals(125, s.query(world, 5, 5, 5).groupSize());
            assertEquals(125, s.query(world, 21, 5, 5).groupSize());

            assertTrue(s.unloadAllRegions().contains("unloaded regions=2"));
            assertEquals(0, s.loadedCount());
            assertFalse(Files.exists(s.archiveFile("alpha")), "unloadAllRegions is pure unload");
            assertFalse(Files.exists(s.sbmFile("alpha")), "unloadAllRegions is pure unload");
            assertFalse(Files.exists(s.archiveFile("beta")));
            assertFalse(Files.exists(s.sbmFile("beta")));
            assertTrue(Files.isRegularFile(s.fastSnapshotFile("alpha")), "pure unloadAll keeps saved snapshots");
            assertTrue(Files.isRegularFile(s.fastSnapshotArchiveFile("alpha")),
                    "pure unloadAll keeps saved gzip snapshots");
            assertTrue(s.saveRegion("alpha").contains("not loaded"));
            assertTrue(s.saveRegion("no-such").contains("no such region"));
            assertTrue(s.saveAllRegions().contains("no loaded region"));

            assertTrue(s.loadRegion("alpha").contains("region alpha loaded"));
            assertTrue(s.region("alpha").loadedFromFastSnapshot());
            assertEquals("fast-snapshot", s.region("alpha").lastBuild());
            assertTrue(s.loadRegion("beta").contains("region beta loaded"));
            assertTrue(s.region("beta").loadedFromFastSnapshot());
            assertEquals(125, s.query(world, 5, 5, 5).groupSize());
            assertEquals(125, s.query(world, 21, 5, 5).groupSize());
            assertEquals(2, s.groups().size());
            assertTrue(s.region("alpha").engine().verify().ok);
            assertTrue(s.region("beta").engine().verify().ok);
        } finally {
            s.close();
        }
    }

    @Test
    void hostStartValidatesSnapshotMetaAndFallsBackToWorldScan(@TempDir Path dir) throws Exception {
        Path snap = dir.resolve("state.sbsnap");
        PlatformHarness.FakeWorld w1 = PlatformHarness.sealedBoxWorld();
        PlatformHost h1 = new PlatformHost(w1, PlatformHarness.config().fastSnapshotFile(snap).build());
        h1.start();
        assertFalse(h1.loadedFromFastSnapshot());
        assertEquals("baseline", h1.lastBuild());
        assertTrue(h1.lastSnapshotNote().startsWith("missing:"), h1.lastSnapshotNote());
        long rev = h1.revision();
        long ep = h1.epoch();
        PlatformHost.SnapshotWrite write = h1.exportFastSnapshot(snap);
        assertEquals(rev, write.revision());
        assertEquals(ep, write.epoch());
        assertEquals(Files.size(snap), write.bytes());
        assertEquals(1, write.groups(), "7x7x7 shell => 125 A in one group");
        h1.close();

        // Matching host: cold-loads the snapshot even though the live world was changed after the save.
        PlatformHarness.FakeWorld w2 = PlatformHarness.sealedBoxWorld();
        w2.setPassable(8, 5, 5, true);
        PlatformHost h2 = new PlatformHost(w2, PlatformHarness.config().fastSnapshotFile(snap).build());
        h2.start();
        assertTrue(h2.loadedFromFastSnapshot(), h2.lastSnapshotNote());
        assertEquals("fast-snapshot", h2.lastBuild());
        assertEquals(ep, h2.epoch());
        assertEquals(rev, h2.revision());
        assertTrue(h2.lastSnapshotNote().startsWith("loaded"), h2.lastSnapshotNote());
        assertTrue(h2.lastLoadMillis() >= 0);
        assertTrue(h2.lastLoadMillis() < 3000L, "host fast cold load was " + h2.lastLoadMillis() + " ms");
        PlatformQueryResult cached = h2.query(5, 5, 5);
        assertEquals(PlatformVerdict.SEALED, cached.verdict(), "snapshot (pre-edit) state installed");
        assertEquals(125, cached.groupSize());
        assertEquals(1, h2.groups().size());
        assertTrue(h2.engine().verify().ok);
        try {
            // Explicit resync must still rebuild from the live world/oracle, not re-read the snapshot.
            assertTrue(h2.resyncNow(), h2.stats());
            assertEquals("baseline", h2.lastBuild());
            assertTrue(h2.epoch() > ep, "explicit resync installs a new epoch");
            PlatformQueryResult live = h2.query(5, 5, 5);
            assertEquals(PlatformVerdict.OPEN, live.verdict(), "resync reflects the current world door");
            assertEquals(1, live.groupsTouching().length);
            assertEquals(120, h2.groups().get(0).size());
        } finally {
            h2.close();
        }

        // Metadata mismatches fall back to the world baseline scan (never throw from start()).
        PlatformHarness.FakeWorld w3 = PlatformHarness.sealedBoxWorld();
        w3.setPassable(8, 5, 5, true);
        PlatformHost wrongWorld = new PlatformHost(w3, PlatformHarness.config()
                .worldName("other-world").fastSnapshotFile(snap).build());
        wrongWorld.start();
        assertFalse(wrongWorld.loadedFromFastSnapshot());
        assertEquals("baseline", wrongWorld.lastBuild());
        assertTrue(wrongWorld.lastSnapshotNote().contains("mismatch: world"), wrongWorld.lastSnapshotNote());
        assertEquals(PlatformVerdict.OPEN, wrongWorld.query(5, 5, 5).verdict());
        wrongWorld.close();

        PlatformHost wrongOrigin = new PlatformHost(w3, PlatformHarness.config()
                .origin(16, 0, 0).fastSnapshotFile(snap).build());
        wrongOrigin.start();
        assertFalse(wrongOrigin.loadedFromFastSnapshot());
        assertEquals("baseline", wrongOrigin.lastBuild());
        assertTrue(wrongOrigin.lastSnapshotNote().contains("mismatch: origin"), wrongOrigin.lastSnapshotNote());
        assertEquals(PlatformVerdict.OPEN, wrongOrigin.query(5, 5, 5).verdict());
        wrongOrigin.close();

        PlatformHarness.FakeWorld w48 = PlatformHarness.sealedBoxWorld("test-world", 48);
        PlatformHost wrongDomain = new PlatformHost(w48, PlatformHarness.config().fastSnapshotFile(snap).build());
        wrongDomain.start();
        assertFalse(wrongDomain.loadedFromFastSnapshot());
        assertEquals("baseline", wrongDomain.lastBuild());
        assertTrue(wrongDomain.lastSnapshotNote().contains("mismatch: domain"), wrongDomain.lastSnapshotNote());
        assertEquals(125, wrongDomain.query(5, 5, 5).groupSize());
        wrongDomain.close();

        PlatformHost wrongPolicy = new PlatformHost(w3, PlatformHarness.config()
                .policyVersion("other-policy").fastSnapshotFile(snap).build());
        wrongPolicy.start();
        assertFalse(wrongPolicy.loadedFromFastSnapshot());
        assertEquals("baseline", wrongPolicy.lastBuild());
        assertTrue(wrongPolicy.lastSnapshotNote().contains("mismatch: policy"), wrongPolicy.lastSnapshotNote());
        assertEquals(PlatformVerdict.OPEN, wrongPolicy.query(5, 5, 5).verdict());
        wrongPolicy.close();

        PlatformHost wrongIsland = new PlatformHost(w3, PlatformHarness.config()
                .islandId("island-a").fastSnapshotFile(snap).build());
        wrongIsland.start();
        assertFalse(wrongIsland.loadedFromFastSnapshot());
        assertEquals("baseline", wrongIsland.lastBuild());
        assertTrue(wrongIsland.lastSnapshotNote().contains("mismatch: island"), wrongIsland.lastSnapshotNote());
        wrongIsland.close();

        // A corrupt snapshot also falls back to the live world scan.
        Files.writeString(snap, "not a fast snapshot");
        PlatformHost corrupt = new PlatformHost(w3, PlatformHarness.config().fastSnapshotFile(snap).build());
        corrupt.start();
        assertFalse(corrupt.loadedFromFastSnapshot());
        assertEquals("baseline", corrupt.lastBuild());
        assertTrue(corrupt.lastSnapshotNote().startsWith("failed:"), corrupt.lastSnapshotNote());
        assertEquals(PlatformVerdict.OPEN, corrupt.query(5, 5, 5).verdict());
        corrupt.close();

        // A missing snapshot is the ordinary fallback (lastBuild=baseline, no error).
        PlatformHost missing = new PlatformHost(w3, PlatformHarness.config()
                .fastSnapshotFile(dir.resolve("absent.sbsnap")).build());
        missing.start();
        assertFalse(missing.loadedFromFastSnapshot());
        assertEquals("baseline", missing.lastBuild());
        assertTrue(missing.lastSnapshotNote().startsWith("missing:"), missing.lastSnapshotNote());
        assertEquals(PlatformVerdict.OPEN, missing.query(5, 5, 5).verdict());
        missing.close();
    }

    @Test
    void takeoverOracleSkipsFastSnapshotAndScansThroughTheOracle(@TempDir Path dir) throws Exception {
        start(dir);
        try {
            Path snap = service.fastSnapshotFile("alpha");
            assertTrue(service.saveRegion("alpha").contains("fast snapshot saved"));
            service.unloadRegion("alpha");
            assertFalse(service.region("alpha").isLoaded());

            // Register an oracle that opens the door: the normal-mode snapshot must not be used.
            service.registerBlockStateOracle((x, y, z, p) ->
                    (x == 8 && y == 5 && z == 5)
                            ? dev.starbeam.platform.api.BlockClassification.PASSABLE : null);
            assertTrue(service.loadRegion("alpha").contains("region alpha loaded"));
            PlatformRegion r = service.region("alpha");
            assertTrue(r.isLoaded());
            assertFalse(r.loadedFromFastSnapshot(), "takeover mode must classify through the live oracle");
            assertEquals("baseline", r.lastBuild());
            assertTrue(r.host().lastSnapshotNote().contains("takeover"), r.host().lastSnapshotNote());
            assertTrue(r.host().isTakeoverMode());
            PlatformQueryResult q = service.query(W, 5, 5, 5);
            assertEquals(PlatformVerdict.OPEN, q.verdict());
            assertEquals(1, q.groupsTouching().length);
            assertEquals(120, service.groups().get(0).size());
            assertTrue(r.engine().verify().ok);
        } finally {
            service.close();
        }
    }

    @Test
    void mediumMapSaveAndColdLoadStaysUnderThreeSeconds(@TempDir Path dir) throws Exception {
        String world = "test:medium";
        PlatformHarness.FakeWorld w = new PlatformHarness.FakeWorld(world, 128, 128, 128);
        buildShell(w, 16, 79); // 64^3 shell => 62^3 = 238,328 A in one SEALED group
        int expectedA = 62 * 62 * 62;
        PlatformService s = new PlatformService(ServiceHarness.config(dir, world).build());
        s.addRegion(ServiceHarness.spec("medium", world, 0, 0, 0, 128, 128, 128), w);
        s.init();
        try {
            assertTrue(s.loadRegion("medium").contains("region medium loaded"));
            PlatformRegion r = s.region("medium");
            assertEquals("baseline", r.lastBuild());
            assertFalse(r.loadedFromFastSnapshot());
            long baselineMs = r.lastLoadMillis();
            PlatformQueryResult center = s.query(world, 47, 47, 47);
            assertEquals(PlatformVerdict.SEALED, center.verdict());
            assertEquals(expectedA, center.groupSize());
            assertEquals(1, r.engine().activeGroups());

            String saved = s.saveRegion("medium");
            assertTrue(saved.contains("fast snapshot saved"), saved);
            long saveMs = r.lastFastSnapshotSaveMillis();
            long bytes = r.lastFastSnapshotSaveBytes();
            long gzBytes = r.lastFastSnapshotArchiveBytes();
            Path snap = s.fastSnapshotFile("medium");
            Path gz = s.fastSnapshotArchiveFile("medium");
            assertTrue(bytes > 0);
            assertTrue(gzBytes > 0);
            assertTrue(Files.isRegularFile(snap));
            assertTrue(Files.isRegularFile(gz));
            assertEquals(bytes, Files.size(snap));
            assertEquals(gzBytes, Files.size(gz));
            assertDualPairMatches(snap, gz, dir);
            assertTrue(r.isLoaded(), "save-only keeps the medium region loaded");
            assertEquals(expectedA, r.engine().aCount());
            assertEquals(PlatformVerdict.SEALED, s.query(world, 47, 47, 47).verdict());

            s.unloadRegion("medium");
            assertFalse(r.isLoaded());
            assertFalse(Files.exists(s.archiveFile("medium")));
            assertFalse(Files.exists(s.sbmFile("medium")));

            // Delete the hot file: loadRegion must fall back to the gzip archive and materialize hot.
            Files.delete(snap);
            long t0 = System.nanoTime();
            String loaded = s.loadRegion("medium");
            long coldMs = (System.nanoTime() - t0) / 1_000_000L;
            assertTrue(loaded.contains("region medium loaded"), loaded);
            PlatformRegion r2 = s.region("medium");
            assertTrue(r2.loadedFromFastSnapshot(), r2.host().lastSnapshotNote());
            assertTrue(r2.loadedFromFastSnapshotArchive(), r2.host().lastSnapshotNote());
            assertTrue(r2.host().lastSnapshotNote().contains("(gzip)"), r2.host().lastSnapshotNote());
            assertEquals("fast-snapshot", r2.lastBuild());
            assertEquals(expectedA, r2.engine().aCount());
            assertEquals(1, r2.engine().activeGroups());
            PlatformQueryResult restored = s.query(world, 47, 47, 47);
            assertEquals(PlatformVerdict.SEALED, restored.verdict());
            assertEquals(expectedA, restored.groupSize());
            assertTrue(r2.engine().verify().ok);
            assertTrue(coldMs < 3000L, "medium gzip cold load must be < 3s, was " + coldMs + " ms");
            assertTrue(Files.isRegularFile(snap), "gzip cold load materializes the hot snapshot");
            assertEquals(bytes, Files.size(snap), "materialized hot equals the original hot size");
            assertDualPairMatches(snap, gz, dir);
            System.out.println("[fast-snapshot] medium 128^3 shell64: A=" + expectedA + " baseline=" + baselineMs
                    + " ms dualSave=" + saveMs + " ms hotBytes=" + bytes + " gzipBytes=" + gzBytes
                    + " gzipCold=" + coldMs + " ms hostLoad=" + r2.host().lastLoadMillis() + " ms");

            // Hot is now materialized: a second pure unload -> load should take the hot path again.
            s.unloadRegion("medium");
            long tHot = System.nanoTime();
            String loadedHot = s.loadRegion("medium");
            long hotColdMs = (System.nanoTime() - tHot) / 1_000_000L;
            assertTrue(loadedHot.contains("region medium loaded"), loadedHot);
            PlatformRegion r3 = s.region("medium");
            assertTrue(r3.loadedFromFastSnapshot());
            assertFalse(r3.loadedFromFastSnapshotArchive(), "materialized hot snapshot is preferred over .gz");
            assertTrue(hotColdMs < 3000L, "medium hot cold load must be < 3s, was " + hotColdMs + " ms");
            assertEquals(expectedA, r3.engine().aCount());
            System.out.println("[fast-snapshot] medium 128^3 shell64 hot cold=" + hotColdMs
                    + " ms hostLoad=" + r3.host().lastLoadMillis() + " ms");

            // One edit after the fast load still goes through the normal runtime path.
            w.setPassable(16, 47, 47, true); // remove one shell wall cell -> interior opens
            assertTrue(s.notifyBlockChanged(world, 16, 47, 47));
            assertTrue(s.flushNow(5000), s.syncBacklogLine());
            PlatformQueryResult opened = s.query(world, 47, 47, 47);
            assertEquals(PlatformVerdict.OPEN, opened.verdict());
            // The 62-cell air column behind the new hole is no longer star-closed.
            assertEquals(expectedA - 62, r3.engine().aCount());
            assertTrue(r3.engine().verify().ok);
        } finally {
            s.close();
        }
    }

    @Test
    void gracefulCloseSavesAFastSnapshotThatTheNextServiceColdLoads(@TempDir Path dir) throws Exception {
        start(dir);
        PlatformService second = null;
        try {
            setDoor(true);
            assertEquals(PlatformVerdict.OPEN, service.query(W, 5, 5, 5).verdict());
            service.close();
            Path snap = dir.resolve("regions/alpha/starmap/domain.sbsnap");
            assertTrue(Files.isRegularFile(snap), "graceful close saves the fast snapshot when archiveEnabled");
            assertTrue(Files.isRegularFile(dir.resolve("regions/alpha/starmap/domain.sbsnap.gz")),
                    "graceful close saves the gzip fast snapshot archive when archiveEnabled");
            assertTrue(Files.isRegularFile(dir.resolve("regions/alpha/latest.tsv")),
                    "graceful close keeps the legacy group archive");
            assertTrue(Files.isRegularFile(dir.resolve("regions/alpha/starmap/domain.sbm")),
                    "graceful close keeps the legacy .sbm");

            second = new PlatformService(ServiceHarness.config(dir, W).preload(true).build());
            second.setWorldFactory(ServiceHarness.factory(backings, null));
            second.addRegion(ServiceHarness.spec("alpha", W, 0, 0, 0, 32, 32, 32));
            second.init();
            PlatformRegion r = second.region("alpha");
            assertTrue(r.isLoaded());
            assertTrue(r.loadedFromFastSnapshot(), r.host().lastSnapshotNote());
            assertEquals("fast-snapshot", r.lastBuild());
            assertEquals(PlatformVerdict.OPEN, second.query(W, 5, 5, 5).verdict());
            assertEquals(120, second.groups().get(0).size());
            assertTrue(r.engine().verify().ok);
        } finally {
            if (second != null) {
                second.close();
            }
            service.close();
        }
    }

    @Test
    void missingOrCorruptHotFallsBackToGzipColdLoadAndMaterializesHot(@TempDir Path dir) throws Exception {
        start(dir);
        try {
            setDoor(true);
            PlatformRegion r = service.region("alpha");
            long rev = r.host().revision();
            long ep = r.epoch();
            String saved = service.saveRegion("alpha");
            assertTrue(saved.contains("fast snapshot saved"), saved);
            Path hot = service.fastSnapshotFile("alpha");
            Path gz = service.fastSnapshotArchiveFile("alpha");
            assertDualPairMatches(hot, gz, dir);
            byte[] hotBytes = Files.readAllBytes(hot);
            long gzSize = Files.size(gz);
            assertTrue(gzSize > 0);
            assertEquals(120, SealEngine.readFastSnapshotMeta(gz).aCount);

            // 1) Hot missing: a pure unload must not create it; loadRegion falls back to .sbsnap.gz.
            Files.delete(hot);
            assertTrue(service.unloadRegion("alpha").contains("region alpha unloaded"));
            assertFalse(Files.exists(hot), "pure unload does not materialize a missing hot snapshot");
            long t0 = System.nanoTime();
            String loaded = service.loadRegion("alpha");
            long gzColdMs = (System.nanoTime() - t0) / 1_000_000L;
            assertTrue(loaded.contains("region alpha loaded"), loaded);
            PlatformRegion r2 = service.region("alpha");
            assertTrue(r2.isLoaded());
            assertTrue(r2.loadedFromFastSnapshot(), r2.host().lastSnapshotNote());
            assertTrue(r2.loadedFromFastSnapshotArchive(), r2.host().lastSnapshotNote());
            assertTrue(r2.host().loadedFromFastSnapshotArchive());
            assertEquals("fast-snapshot", r2.lastBuild());
            assertTrue(r2.host().lastSnapshotNote().contains("(gzip)"), r2.host().lastSnapshotNote());
            assertTrue(r2.host().lastSnapshotNote().contains("hot materialized"), r2.host().lastSnapshotNote());
            assertEquals(gzSize, r2.host().lastSnapshotLoadBytes());
            assertEquals(rev, r2.host().revision());
            assertEquals(ep, r2.epoch());
            PlatformQueryResult q = service.query(W, 5, 5, 5);
            assertEquals(PlatformVerdict.OPEN, q.verdict());
            assertEquals(1, q.groupsTouching().length);
            assertEquals(120, service.groups().get(0).size());
            assertTrue(r2.engine().verify().ok);
            assertTrue(gzColdMs < 3000L, "gzip cold load must be < 3s, was " + gzColdMs + " ms");
            assertTrue(Files.isRegularFile(hot), "gzip cold load materializes the hot snapshot");
            assertArrayEquals(hotBytes, Files.readAllBytes(hot), "materialized hot equals the original hot bytes");
            System.out.println("[fast-snapshot] alpha 32^3 gzip cold load: " + gzColdMs + " ms hostLoad="
                    + r2.host().lastLoadMillis() + " ms gzBytes=" + gzSize);

            // 2) Hot corrupt: the gzip archive still wins and repairs the hot file.
            Files.writeString(hot, "corrupt hot snapshot");
            assertTrue(service.unloadRegion("alpha").contains("region alpha unloaded"));
            String loaded2 = service.loadRegion("alpha");
            assertTrue(loaded2.contains("region alpha loaded"), loaded2);
            PlatformRegion r3 = service.region("alpha");
            assertTrue(r3.loadedFromFastSnapshot(), r3.host().lastSnapshotNote());
            assertTrue(r3.loadedFromFastSnapshotArchive(), r3.host().lastSnapshotNote());
            assertTrue(r3.host().lastSnapshotNote().contains("(gzip)"), r3.host().lastSnapshotNote());
            assertArrayEquals(hotBytes, Files.readAllBytes(hot), "corrupt hot is repaired from the gzip archive");
            assertEquals(PlatformVerdict.OPEN, service.query(W, 5, 5, 5).verdict());
            assertEquals(120, service.groups().get(0).size());
            assertTrue(r3.engine().verify().ok);

            // 3) Both files corrupt: fall back to the normal world scan, still loaded and consistent.
            Files.writeString(hot, "junk hot");
            Files.writeString(gz, "junk gzip");
            assertTrue(service.unloadRegion("alpha").contains("region alpha unloaded"));
            String loaded3 = service.loadRegion("alpha");
            assertTrue(loaded3.contains("region alpha loaded"), loaded3);
            PlatformRegion r4 = service.region("alpha");
            assertFalse(r4.loadedFromFastSnapshot());
            assertFalse(r4.loadedFromFastSnapshotArchive());
            assertEquals("baseline", r4.lastBuild());
            assertTrue(r4.host().lastSnapshotNote().startsWith("failed:"), r4.host().lastSnapshotNote());
            assertTrue(r4.host().lastSnapshotNote().contains("archive failed:"), r4.host().lastSnapshotNote());
            assertEquals(PlatformVerdict.OPEN, service.query(W, 5, 5, 5).verdict());
            assertEquals(120, service.groups().get(0).size());
            assertTrue(r4.engine().verify().ok);
        } finally {
            service.close();
        }
    }

    @Test
    void dualSaveFailureRollsBackBothFilesAndPreservesUserPause(@TempDir Path dir) throws Exception {
        start(dir);
        PlatformRegion r = service.region("alpha");
        PlatformHost h = r.host();
        try {
            setDoor(true);
            assertTrue(service.saveRegion("alpha").contains("fast snapshot saved"));
            Path hot = service.fastSnapshotFile("alpha");
            Path gz = service.fastSnapshotArchiveFile("alpha");
            assertDualPairMatches(hot, gz, dir);
            byte[] hotOld = Files.readAllBytes(hot);
            byte[] gzOld = Files.readAllBytes(gz);
            long rev = h.revision();
            long ep = h.epoch();
            int aCount = h.engine().aCount();

            h.setSnapshotSaveHook(() -> {
                throw new IllegalStateException("dual-boom");
            });
            IOException ex = assertThrows(IOException.class, r::saveFastSnapshotDual);
            assertTrue(ex.getMessage().contains("dual-boom"), ex.getMessage());
            assertTrue(r.isLoaded(), "failed dual save keeps the region loaded");
            assertSame(h, r.host());
            assertFalse(h.runtime().isWorkerPaused(), "worker resumed after failed dual save");
            assertEquals(0, h.runtime().workerPauseDepth());
            assertEquals(rev, h.revision());
            assertEquals(ep, h.epoch());
            assertEquals(aCount, h.engine().aCount());
            assertArrayEquals(hotOld, Files.readAllBytes(hot), "old hot snapshot intact after failed dual save");
            assertArrayEquals(gzOld, Files.readAllBytes(gz), "old gzip archive intact after failed dual save");
            assertFalse(Files.exists(hot.resolveSibling("domain.sbsnap.pending")));
            assertFalse(Files.exists(gz.resolveSibling("domain.sbsnap.gz.pending")));
            assertFalse(Files.exists(hot.resolveSibling("domain.sbsnap.bak")));
            assertFalse(Files.exists(gz.resolveSibling("domain.sbsnap.gz.bak")));
            assertTrue(h.engine().verify().ok);
            assertEquals(PlatformVerdict.OPEN, service.query(W, 5, 5, 5).verdict());

            // The same failure while a user pause is active must leave the user pause in effect.
            h.pauseWorker();
            IOException ex2 = assertThrows(IOException.class, r::saveFastSnapshotDual);
            assertTrue(ex2.getMessage().contains("dual-boom"), ex2.getMessage());
            assertTrue(h.runtime().isWorkerPaused(), "user pause preserved after failed dual save");
            assertEquals(1, h.runtime().workerPauseDepth());
            assertArrayEquals(hotOld, Files.readAllBytes(hot));
            assertArrayEquals(gzOld, Files.readAllBytes(gz));
            h.resumeWorker();

            // Recovery: clear the fault, dual save succeeds and both files are replaced consistently.
            h.setSnapshotSaveHook(null);
            String again = r.saveFastSnapshotDual();
            assertTrue(again.contains("fast snapshot saved") && again.contains("dual"), again);
            assertDualPairMatches(hot, gz, dir);
            assertFalse(h.runtime().isWorkerPaused());
            assertEquals(PlatformVerdict.OPEN, service.query(W, 5, 5, 5).verdict());
            assertTrue(h.engine().verify().ok);
        } finally {
            h.setSnapshotSaveHook(null);
            h.resumeWorker();
            service.close();
        }
    }

    @Test
    void dualCommitFailureRestoresThePreviousHotFile(@TempDir Path dir) throws Exception {
        Path hot = dir.resolve("state.sbsnap");
        Path gz = dir.resolve("state.sbsnap.gz");
        PlatformHarness.FakeWorld w = PlatformHarness.sealedBoxWorld();
        PlatformHost h = new PlatformHost(w, PlatformHarness.config().fastSnapshotFile(hot).build());
        h.start();
        try {
            assertEquals("baseline", h.lastBuild());
            PlatformHost.DualSnapshotWrite first = h.saveFastSnapshotDual();
            assertEquals(hot.toAbsolutePath(), first.hotFile());
            assertEquals(gz.toAbsolutePath(), first.archiveFile());
            assertTrue(first.hotBytes() > 0);
            assertTrue(first.archiveBytes() > 0);
            assertEquals(first.hotBytes(), Files.size(hot));
            assertEquals(first.archiveBytes(), Files.size(gz));
            assertTrue(h.lastSnapshotDual());
            byte[] hotOld = Files.readAllBytes(hot);
            FastSnapshot.Meta hm = SealEngine.readFastSnapshotMeta(hot);
            FastSnapshot.Meta gm = SealEngine.readFastSnapshotMeta(gz);
            assertEquals(hm.revision, gm.revision);
            assertEquals(hm.aCount, gm.aCount);

            // Force the second commit move (gz target) to fail: replace the archive path with a
            // non-empty directory. The hot move already succeeded, so rollback must restore old hot.
            Files.delete(gz);
            Path blocker = Files.createDirectory(gz);
            Files.writeString(blocker.resolve("keep.txt"), "x");
            IOException ex = assertThrows(IOException.class, h::saveFastSnapshotDual);
            assertNotNull(ex.getMessage());
            assertTrue(Files.isRegularFile(hot), "hot target exists after rollback");
            assertArrayEquals(hotOld, Files.readAllBytes(hot), "previous hot snapshot restored after commit failure");
            assertTrue(Files.isDirectory(gz), "blocked archive target left untouched");
            assertTrue(Files.isRegularFile(blocker.resolve("keep.txt")));
            assertFalse(Files.exists(hot.resolveSibling("state.sbsnap.pending")));
            assertFalse(Files.exists(gz.resolveSibling("state.sbsnap.gz.pending")));
            assertFalse(Files.exists(hot.resolveSibling("state.sbsnap.bak")));
            assertFalse(Files.exists(gz.resolveSibling("state.sbsnap.gz.bak")));
            assertTrue(h.isStarted());
            assertFalse(h.runtime().isWorkerPaused(), "worker resumed after commit failure");
            assertTrue(h.engine().verify().ok);
            assertEquals(PlatformVerdict.SEALED, h.query(5, 5, 5).verdict());
        } finally {
            h.close();
        }
    }
}
