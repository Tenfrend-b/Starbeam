package dev.starbeam.standalone;

import dev.starbeam.engine.BinaryStarMap;
import dev.starbeam.engine.FastSnapshot;
import dev.starbeam.engine.SealEngine;
import dev.starbeam.engine.SealEngine.EngineChange;
import dev.starbeam.engine.runtime.SealQueryResult;
import dev.starbeam.engine.runtime.StarbeamRuntime;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.TimeUnit;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Standalone lifecycle for fast snapshots: non-destructive save while the worker is frozen, pure
 * unload that only releases the runtime/engine/map, cold load that restores A/groups/queries and
 * keeps editing (split/merge) working, pause-depth preservation, and failure atomicity.
 */
class StandaloneFastSnapshotTest {
    private static final int C = 24;
    private static final int SIDE = 9;
    private static final int SHELL = 386;
    private static final int A = 343;

    private static StandaloneService newService() {
        return StandaloneService.singleRegion(VirtualWorld.cube("test", 48), 64, 5000L, 0L);
    }

    private static void waitUntil(String what, long timeoutMs, java.util.function.BooleanSupplier condition)
            throws Exception {
        long deadline = System.nanoTime() + timeoutMs * 1_000_000L;
        while (System.nanoTime() < deadline) {
            if (condition.getAsBoolean()) {
                return;
            }
            Thread.sleep(5L);
        }
        assertTrue(condition.getAsBoolean(), "timed out waiting for " + what);
    }

    /** Barrier cells of the 9^3 shell room at C: world positions on the shell. */
    private static List<int[]> shellCells() {
        List<int[]> cells = new ArrayList<>();
        for (int x = C - 4; x <= C + 4; x++) {
            for (int y = C - 4; y <= C + 4; y++) {
                for (int z = C - 4; z <= C + 4; z++) {
                    int ax = Math.abs(x - C), ay = Math.abs(y - C), az = Math.abs(z - C);
                    if (Math.max(ax, Math.max(ay, az)) == 4) {
                        cells.add(new int[]{x, y, z});
                    }
                }
            }
        }
        return cells;
    }

    /** 49 interior cells of the z=C plane, i.e. a full wall splitting the 7^3 A interior in two. */
    private static List<BlockEdit> splitPlaneEdits(boolean barrier) {
        List<BlockEdit> edits = new ArrayList<>();
        for (int x = C - 3; x <= C + 3; x++) {
            for (int y = C - 3; y <= C + 3; y++) {
                edits.add(new BlockEdit(x, y, C, barrier));
            }
        }
        return edits;
    }

    private static FastSnapshot.Meta metaFor(StandaloneRegion r, String world, String policy, int originX) {
        FastSnapshot.Meta m = new FastSnapshot.Meta();
        m.world = world;
        m.originX = originX;
        m.originY = r.originY();
        m.originZ = r.originZ();
        m.sizeX = r.sizeX();
        m.sizeY = r.sizeY();
        m.sizeZ = r.sizeZ();
        m.revision = r.runtime().appliedRevision();
        m.epoch = r.runtime().epoch();
        m.policy = policy;
        m.island = "-";
        return m;
    }

    private static void assertLoadedState(StandaloneRegion r, SealEngine engBefore, StarbeamRuntime rtBefore,
                                          long epochBefore, long revBefore, int expectedA, String context) {
        assertTrue(r.loaded(), context + ": still loaded");
        assertSame(rtBefore, r.runtime(), context + ": runtime identity");
        assertSame(engBefore, r.engine(), context + ": engine identity");
        assertEquals(epochBefore, r.epoch(), context + ": epoch unchanged");
        assertEquals(revBefore, r.runtime().appliedRevision(), context + ": applied revision unchanged");
        assertEquals(revBefore, r.runtime().acceptedRevision(), context + ": accepted revision unchanged");
        assertTrue(r.quiescent(), context + ": still quiescent");
        assertEquals(expectedA, r.engine().aCount(), context + ": A count");
    }

    // ------------------------------------------------------------------
    // save: non-destructive, no world/memory change, queue frozen then applied
    // ------------------------------------------------------------------

    @Test
    void saveFastSnapshotIsNonDestructiveAndMetadataMatches(@TempDir Path dir) throws Exception {
        try (StandaloneService svc = newService()) {
            StandaloneRegion r = svc.region("r0");
            svc.buildRoom(C, C, C, SIDE);
            StarbeamRuntime rt = r.runtime();
            SealEngine eng = r.engine();
            long rev = rt.appliedRevision();
            long epoch = r.epoch();
            long[] partition = eng.currentPartition();
            List<int[]> probes = new ArrayList<>(shellCells());
            probes.add(new int[]{C, C, C});
            boolean[] worldBefore = new boolean[probes.size()];
            for (int i = 0; i < probes.size(); i++) {
                worldBefore[i] = r.world().isBarrier(probes.get(i)[0], probes.get(i)[1], probes.get(i)[2]);
            }

            Path snap = dir.resolve("nested").resolve("fast.sbsnap");
            StandaloneRegion.FastSaveResult saved = r.saveFastSnapshot(snap);
            assertTrue(saved.ms() >= 0.0);
            assertEquals(snap.toAbsolutePath(), saved.target());
            assertEquals(Files.size(snap), saved.bytes());
            assertTrue(saved.bytes() > 0);
            assertEquals(A, saved.meta().aCount);
            assertEquals(1, saved.meta().groupCount);
            assertEquals(rev, saved.meta().revision);
            assertEquals(epoch, saved.meta().epoch);
            assertEquals("test", saved.meta().world);
            assertEquals("starbeam-standalone-1.1", saved.meta().policy);
            assertEquals("-", saved.meta().island);
            assertTrue(saved.summary().contains("bytes=" + saved.bytes()), saved.summary());
            assertTrue(saved.summary().contains("saveMs="), saved.summary());

            // In-memory state is untouched: same runtime, engine, revision, epoch, A, partition, world.
            assertLoadedState(r, eng, rt, epoch, rev, A, "after save");
            assertEquals(1, r.engine().activeGroups());
            assertArrayEquals(partition, eng.currentPartition(), "partition unchanged by save");
            for (int i = 0; i < probes.size(); i++) {
                int[] p = probes.get(i);
                assertEquals(worldBefore[i], r.world().isBarrier(p[0], p[1], p[2]),
                        "world classification unchanged by save at " + Arrays.toString(p));
            }
            assertTrue(r.verify().ok());

            FastSnapshot.Meta meta = SealEngine.readFastSnapshotMeta(snap);
            assertEquals("test", meta.world);
            assertEquals(r.originX(), meta.originX);
            assertEquals(r.originY(), meta.originY);
            assertEquals(r.originZ(), meta.originZ);
            assertEquals(r.sizeX(), meta.sizeX);
            assertEquals(r.sizeY(), meta.sizeY);
            assertEquals(r.sizeZ(), meta.sizeZ);
            assertEquals(rev, meta.revision);
            assertEquals(epoch, meta.epoch);
            assertEquals("starbeam-standalone-1.1", meta.policy);
            assertEquals(A, meta.aCount);
            assertEquals(1, meta.groupCount);
            assertTrue(meta.blockCount > 0);

            // The region keeps working and saving again is fine.
            StandaloneService.DirectReport rep = svc.setBlock(C, C, C + 4, false);
            assertTrue(rep.accepted());
            assertEquals(A - 7, r.engine().aCount());
            assertEquals("OPEN", assertInstanceOf(SealQueryResult.Current.class, svc.queryAt(C, C, C)).verdict());
            assertTrue(r.verify().ok());
            Path snap2 = dir.resolve("fast2.sbsnap");
            StandaloneRegion.FastSaveResult saved2 = r.saveFastSnapshot(snap2);
            assertEquals(A - 7, saved2.meta().aCount);
            assertEquals(rev + 1, saved2.meta().revision);
        }
    }

    @Test
    void saveFastSnapshotWhileUserPausedFreezesQueueAndAppliesAfterResume(@TempDir Path dir) throws Exception {
        try (StandaloneService svc = newService()) {
            StandaloneRegion r = svc.region("r0");
            HeadlessBridge bridge = svc.bridge();
            svc.buildRoom(C, C, C, SIDE);
            StarbeamRuntime rt = r.runtime();
            r.pauseWorker();
            r.pauseWorker();
            assertEquals(2, r.workerPauseDepth());

            int[] wall1 = {C, C, C + 4};
            int[] wall2 = {C + 4, C, C};
            // Prime: accepted into the runtime queue behind the paused worker.
            assertTrue(svc.eventEdit(wall1[0], wall1[1], wall1[2], false));
            assertTrue(bridge.tick());
            assertTrue(bridge.isEmpty());
            long appliedBefore = rt.appliedRevision();
            long acceptedAfterTick = rt.acceptedRevision();
            assertTrue(acceptedAfterTick > appliedBefore, "backlog must exist");
            // Second event arrives while non-quiescent: deferred and kept pending by the bridge.
            assertTrue(svc.eventEdit(wall2[0], wall2[1], wall2[2], false));
            assertTrue(bridge.tick());
            assertEquals(1, bridge.pendingSize());
            assertFalse(r.quiescent());
            assertEquals("STALE_REVISION",
                    assertInstanceOf(SealQueryResult.Pending.class, svc.queryAt(C, C, C)).reason());

            Path snap = dir.resolve("paused.sbsnap");
            StandaloneRegion.FastSaveResult saved = r.saveFastSnapshot(snap);
            assertTrue(saved.bytes() > 0);
            assertTrue(r.isWorkerPaused(), "save must not clear the user pause");
            assertEquals(2, r.workerPauseDepth(), "both internal pause ops must be balanced");
            assertEquals(appliedBefore, rt.appliedRevision(), "save must not apply queued edits");
            assertEquals(acceptedAfterTick, rt.acceptedRevision(), "save must not fence or consume the queue");
            assertSame(rt, r.runtime(), "save does not replace the runtime");
            assertEquals(1, bridge.pendingSize(), "pending bridge position survives the save");
            assertFalse(r.quiescent());
            assertEquals("STALE_REVISION",
                    assertInstanceOf(SealQueryResult.Pending.class, svc.queryAt(C, C, C)).reason());
            // The saved baseline is the published/applied state, not the world which already has edits.
            FastSnapshot.Meta meta = SealEngine.readFastSnapshotMeta(snap);
            assertEquals(appliedBefore, meta.revision);
            assertEquals(A, meta.aCount, "snapshot stores the pre-edit published baseline");
            assertEquals(1, meta.groupCount);

            // A wrongly-unpaused worker would consume the backlog; it must stay frozen.
            Thread.sleep(100L);
            assertEquals(appliedBefore, rt.appliedRevision(), "backlog must not be consumed while user-paused");
            assertTrue(r.isWorkerPaused());
            assertEquals(1, bridge.pendingSize());

            // One resume leaves one user pause active: still frozen.
            r.resumeWorker();
            assertTrue(r.isWorkerPaused());
            assertEquals(1, r.workerPauseDepth());
            Thread.sleep(100L);
            assertEquals(appliedBefore, rt.appliedRevision(), "one remaining user pause keeps the worker frozen");

            // Final resume: the queued batch and the deferred bridge position apply normally.
            r.resumeWorker();
            assertFalse(r.isWorkerPaused());
            assertEquals(0, r.workerPauseDepth());
            bridge.wake();
            assertTrue(bridge.drain(5000) >= 0);
            assertTrue(bridge.isEmpty());
            assertTrue(r.quiescent());
            assertEquals("OPEN", assertInstanceOf(SealQueryResult.Current.class, svc.queryAt(C, C, C)).verdict());
            assertEquals(A - 13, r.engine().aCount(), "both wall hole columns removed (7 + 7 - 1 overlap)");
            assertTrue(r.verify().ok());

            // The snapshot really captured the pre-edit baseline: unload + load returns to A=343 SEALED.
            r.unload();
            StandaloneRegion.FastLoadResult loaded = r.loadFastSnapshot(snap);
            assertEquals(A, loaded.aCount());
            assertEquals(1, loaded.groups());
            assertTrue(r.quiescent());
            assertEquals("SEALED", assertInstanceOf(SealQueryResult.Current.class, svc.queryAt(C, C, C)).verdict());
            assertEquals(A, r.engine().aCount());
            assertTrue(r.world().isBarrier(wall1[0], wall1[1], wall1[2]), "world re-derived from the snapshot map");
            assertTrue(r.verify().ok());
        }
    }

    // ------------------------------------------------------------------
    // pure unload: no save, no disk write, world kept, references released
    // ------------------------------------------------------------------

    @Test
    void pureUnloadWritesNothingReleasesReferencesAndKeepsWorld(@TempDir Path dir) throws Exception {
        try (StandaloneService svc = newService()) {
            StandaloneRegion r = svc.region("r0");
            svc.buildRoom(C, C, C, SIDE);
            SealEngine eng = r.engine();
            StarbeamRuntime rt = r.runtime();
            long epoch = r.epoch();
            Path snap = dir.resolve("already.sbsnap");
            r.saveFastSnapshot(snap);
            byte[] snapshotBytes = Files.readAllBytes(snap);
            long sizeBefore = Files.size(snap);
            long mtimeBefore = Files.getLastModifiedTime(snap).toMillis();
            String[] filesBefore = Files.list(dir).map(p -> p.getFileName().toString()).sorted().toArray(String[]::new);
            assertEquals(1, filesBefore.length);

            // Mutate the world through an event edit and advance the runtime; unloading must not save it.
            assertTrue(svc.eventEdit(C, C, C + 4, false));
            assertTrue(svc.bridge().drain(5000) >= 0);
            assertTrue(r.quiescent());
            assertEquals("OPEN", assertInstanceOf(SealQueryResult.Current.class, svc.queryAt(C, C, C)).verdict());
            assertEquals(A - 7, r.engine().aCount());

            StandaloneRegion.UnloadResult unloaded = r.unload();
            assertTrue(unloaded.wasLoaded());
            assertTrue(unloaded.ms() >= 0.0);
            assertTrue(unloaded.summary().contains("saved=false"), unloaded.summary());
            assertFalse(r.loaded());
            assertNull(r.runtime(), "runtime reference released");
            assertNull(r.engine(), "engine reference released");
            assertNull(r.map(), "map reference released");
            assertEquals(epoch, r.epoch(), "epoch retained across unload");
            assertFalse(r.isWorkerPaused());
            assertEquals(0, r.workerPauseDepth());
            assertTrue(r.terminalFailure());
            assertFalse(r.quiescent());
            assertNotNull(rt, "the old runtime object was captured before unload");

            // The virtual world is retained (standalone world is authoritative and shared), including
            // the unsaved edit made above: pure unload is not a save and must not roll the world back.
            assertFalse(r.world().isBarrier(C, C, C + 4), "unsaved world edit kept by pure unload");
            assertTrue(r.world().isBarrier(C + 4, C, C), "rest of the shell kept by pure unload");
            assertFalse(r.world().isBarrier(C, C, C));
            assertEquals(SHELL - 1, svc.world().barrierCount(),
                    "world barrier count after breaking one shell block");

            // Queries report NO_RUNTIME; save APIs refuse an unloaded region.
            SealQueryResult.Unavailable q = assertInstanceOf(SealQueryResult.Unavailable.class, svc.queryAt(C, C, C));
            assertEquals("NO_RUNTIME", q.reason());
            assertThrows(IllegalStateException.class, () -> r.saveFastSnapshot(dir.resolve("after.sbsnap")));
            assertThrows(IllegalStateException.class, () -> r.saveSbm(dir.resolve("after.sbm")));
            assertThrows(IllegalStateException.class, () -> r.saveGroupArchive(dir.resolve("after.tsv")));
            assertEquals("NO_RUNTIME",
                    assertInstanceOf(SealQueryResult.Unavailable.class, r.query(C, C, C)).reason());

            // Pure unload wrote nothing and did not modify the existing snapshot.
            String[] filesAfter = Files.list(dir).map(p -> p.getFileName().toString()).sorted().toArray(String[]::new);
            assertArrayEquals(filesBefore, filesAfter, "unload must not create/remove files");
            assertEquals(sizeBefore, Files.size(snap));
            assertEquals(mtimeBefore, Files.getLastModifiedTime(snap).toMillis());
            assertArrayEquals(snapshotBytes, Files.readAllBytes(snap), "existing snapshot untouched by unload");

            // Idempotent second unload: nothing loaded, still no disk change.
            StandaloneRegion.UnloadResult again = r.unload();
            assertFalse(again.wasLoaded());
            assertArrayEquals(filesBefore,
                    Files.list(dir).map(p -> p.getFileName().toString()).sorted().toArray(String[]::new));

            // The retained world + existing snapshot still cold-load and reflect the SAVED state (A=343),
            // replacing the unsaved world edit with the snapshot's map classification.
            StandaloneRegion.FastLoadResult loaded = r.loadFastSnapshot(snap);
            assertEquals(A, loaded.aCount());
            assertEquals(1, loaded.groups());
            assertTrue(r.loaded());
            assertTrue(r.quiescent());
            assertEquals("SEALED", assertInstanceOf(SealQueryResult.Current.class, svc.queryAt(C, C, C)).verdict());
            assertTrue(r.world().isBarrier(C, C, C + 4), "load syncs world back to the snapshot map");
            assertTrue(r.verify().ok());
        }
    }

    // ------------------------------------------------------------------
    // save -> unload -> load -> query/edit/split/merge/save again
    // ------------------------------------------------------------------

    @Test
    void coldLoadRestoresQueriesAndContinuesSplitMergeEditing(@TempDir Path dir) throws Exception {
        try (StandaloneService svc = newService()) {
            StandaloneRegion r = svc.region("r0");
            svc.buildRoom(C, C, C, SIDE);
            Path snap = dir.resolve("world.sbsnap");
            StandaloneRegion.FastSaveResult saved = r.saveFastSnapshot(snap);
            long savedRev = saved.meta().revision;
            long savedEpoch = saved.meta().epoch;
            long epochBeforeUnload = r.epoch();

            StandaloneRegion.UnloadResult unloaded = r.unload();
            assertTrue(unloaded.wasLoaded());
            assertFalse(r.loaded());
            assertThrows(IllegalStateException.class, () -> svc.setBlock(C, C, C + 4, false));

            StandaloneRegion.FastLoadResult loaded = r.loadFastSnapshot(snap);
            assertTrue(loaded.ms() >= 0.0);
            assertTrue(loaded.summary().contains("worldSync="), loaded.summary());
            assertEquals(snap.toAbsolutePath(), loaded.source());
            assertEquals(A, loaded.aCount());
            assertEquals(1, loaded.groups());
            assertEquals(savedRev, loaded.revision());
            assertEquals(savedEpoch, loaded.snapshotEpoch());
            assertTrue(loaded.epoch() >= epochBeforeUnload + 1, "epoch must not regress on load");
            assertEquals(loaded.epoch(), r.epoch());
            assertEquals(savedRev, r.runtime().appliedRevision());
            assertEquals(loaded.epoch(), r.runtime().epoch());
            assertTrue(r.loaded());
            assertTrue(r.quiescent());
            assertEquals(A, r.engine().aCount());
            assertEquals(1, r.engine().activeGroups());
            assertEquals("SEALED", assertInstanceOf(SealQueryResult.Current.class, svc.queryAt(C, C, C)).verdict());
            assertEquals(r.groupOf(C, C, C), assertInstanceOf(SealQueryResult.Current.class, svc.queryAt(C, C, C)).groupId());
            assertFalse(r.isOpen(r.groupOf(C, C, C)));
            // World was synced from the loaded map (including cells that were never touched by edits).
            for (int[] p : shellCells()) {
                assertTrue(r.world().isBarrier(p[0], p[1], p[2]), "shell world cell " + Arrays.toString(p));
            }
            assertFalse(r.world().isBarrier(C, C, C), "interior A cell is passable in the world");
            assertTrue(r.verify().ok(), "verify after load");
            assertTrue(r.verify().oraclePartitionEqual(), "oracle partition after load");

            // direct edit after cold load: open then re-seal the room
            StandaloneService.DirectReport open = svc.setBlock(C, C, C + 4, false);
            assertTrue(open.accepted());
            assertEquals(1, open.toggles);
            assertTrue(r.quiescent());
            assertEquals(A - 7, r.engine().aCount());
            assertEquals("OPEN", assertInstanceOf(SealQueryResult.Current.class, svc.queryAt(C, C, C)).verdict());
            assertTrue(r.verify().ok());
            assertTrue(svc.setBlock(C, C, C + 4, true).accepted());
            assertTrue(r.quiescent());
            assertEquals(A, r.engine().aCount());
            assertEquals("SEALED", assertInstanceOf(SealQueryResult.Current.class, svc.queryAt(C, C, C)).verdict());
            assertTrue(r.verify().ok());

            // split the single group in two with a 7x7 wall plane at z=C
            StandaloneService.DirectReport split = svc.applyDirect(splitPlaneEdits(true));
            assertTrue(split.accepted(), "split batch accepted");
            assertEquals(49, split.toggles);
            assertTrue(r.quiescent());
            assertEquals(A - 49, r.engine().aCount(), "A after split wall");
            assertEquals(2, r.engine().activeGroups(), "one group split into two");
            SealQueryResult.Current left = assertInstanceOf(SealQueryResult.Current.class, svc.queryAt(C, C, C - 2));
            SealQueryResult.Current right = assertInstanceOf(SealQueryResult.Current.class, svc.queryAt(C, C, C + 2));
            assertEquals("SEALED", left.verdict());
            assertEquals("SEALED", right.verdict());
            assertEquals(147, left.groupSize());
            assertEquals(147, right.groupSize());
            assertTrue(left.groupId() != right.groupId(), "two distinct groups");
            assertEquals(left.groupId(), r.groupOf(C, C, C - 2));
            assertEquals(right.groupId(), r.groupOf(C, C, C + 2));
            assertTrue(r.verify().ok(), "verify after split");

            // merge the two groups back by clearing the wall plane
            StandaloneService.DirectReport merge = svc.applyDirect(splitPlaneEdits(false));
            assertTrue(merge.accepted(), "merge batch accepted");
            assertEquals(49, merge.toggles);
            assertTrue(r.quiescent());
            assertEquals(A, r.engine().aCount(), "A after merge");
            assertEquals(1, r.engine().activeGroups(), "groups merged back into one");
            SealQueryResult.Current merged = assertInstanceOf(SealQueryResult.Current.class, svc.queryAt(C, C, C));
            assertEquals("SEALED", merged.verdict());
            assertEquals(A, merged.groupSize());
            assertTrue(r.verify().ok(), "verify after merge");

            // save again after the cold load + edits, then round-trip once more (epoch keeps climbing)
            Path snap2 = dir.resolve("world2.sbsnap");
            StandaloneRegion.FastSaveResult saved2 = r.saveFastSnapshot(snap2);
            assertEquals(A, saved2.meta().aCount);
            assertEquals(1, saved2.meta().groupCount);
            assertEquals(loaded.epoch(), saved2.meta().epoch);
            assertTrue(saved2.bytes() > 0);
            long epoch2 = r.epoch();
            r.unload();
            StandaloneRegion.FastLoadResult loaded2 = r.loadFastSnapshot(snap2);
            assertEquals(A, loaded2.aCount());
            assertEquals(1, loaded2.groups());
            assertTrue(loaded2.epoch() >= epoch2 + 1, "second load epoch also monotonic");
            assertEquals(saved2.meta().revision, r.runtime().appliedRevision());
            assertTrue(r.quiescent());
            assertEquals("SEALED", assertInstanceOf(SealQueryResult.Current.class, svc.queryAt(C, C, C)).verdict());
            assertTrue(r.verify().ok());
            // editing still works after the second round trip
            assertTrue(svc.setBlock(C, C, C - 4, false).accepted());
            assertTrue(r.quiescent());
            assertEquals(A - 7, r.engine().aCount());
            assertEquals("OPEN", assertInstanceOf(SealQueryResult.Current.class, svc.queryAt(C, C, C)).verdict());
            assertTrue(r.verify().ok());
        }
    }

    // ------------------------------------------------------------------
    // user pause: save and load preserve pause depth, loaded worker stays frozen
    // ------------------------------------------------------------------

    @Test
    void loadFastSnapshotPreservesUserPauseDepthAndDoesNotResumeFrozenWorker(@TempDir Path dir) throws Exception {
        try (StandaloneService svc = newService()) {
            StandaloneRegion r = svc.region("r0");
            svc.buildRoom(C, C, C, SIDE);
            Path snap = dir.resolve("paused-load.sbsnap");
            StandaloneRegion.FastSaveResult saved = r.saveFastSnapshot(snap);
            long savedRev = saved.meta().revision;
            long savedEpoch = saved.meta().epoch;

            // User pauses twice; a submission is accepted into the old runtime's queue but not applied.
            r.pauseWorker();
            r.pauseWorker();
            assertEquals(2, r.workerPauseDepth());
            StarbeamRuntime old = r.runtime();
            CompletableFuture<SealEngine.BatchResult> oldFuture = old.submitChangesWithFuture(
                    List.of(EngineChange.passable(C, C, C + 4))).future;
            assertNotNull(oldFuture);
            assertEquals(savedRev + 1, old.acceptedRevision());
            Thread.sleep(100L);
            assertFalse(oldFuture.isDone(), "old worker is frozen by the user pause");
            assertEquals(savedRev, old.appliedRevision());
            assertFalse(r.quiescent());

            // Load while paused with a backlog: explicit load fences the old queue and preserves pause depth.
            StandaloneRegion.FastLoadResult loaded = r.loadFastSnapshot(snap);
            assertEquals(A, loaded.aCount());
            assertEquals(1, loaded.groups());
            assertTrue(r.loaded());
            assertTrue(old != r.runtime(), "load installed a fresh runtime");
            assertTrue(r.isWorkerPaused(), "load must not clear the user pause");
            assertEquals(2, r.workerPauseDepth(), "nested pause depth survives runtime replacement");
            assertEquals(StarbeamRuntime.Status.RUNNING, r.runtime().status());
            assertTrue(r.quiescent(), "fresh paused runtime is RUNNING and caught up (empty queue)");
            assertEquals(A, r.engine().aCount());
            assertEquals(savedRev, r.runtime().appliedRevision());
            assertEquals(savedEpoch, loaded.snapshotEpoch());
            assertTrue(loaded.epoch() >= savedEpoch + 1, "epoch advanced, not regressed");
            assertEquals("SEALED", assertInstanceOf(SealQueryResult.Current.class, svc.queryAt(C, C, C)).verdict());
            assertTrue(r.world().isBarrier(C, C, C + 4), "world restored to the snapshot classification");

            // The old runtime was closed; its queued future is fenced, not silently applied.
            waitUntil("old queued future fenced", 3000, oldFuture::isDone);
            ExecutionException ex = assertThrows(ExecutionException.class,
                    () -> oldFuture.get(1, TimeUnit.SECONDS));
            assertNotNull(ex.getCause());

            // A new edit submitted to the replacement runtime while still user-paused must wait.
            StarbeamRuntime rt = r.runtime();
            CompletableFuture<SealEngine.BatchResult> waiting = rt.submitChangesWithFuture(
                    List.of(EngineChange.passable(C, C, C + 4))).future;
            assertEquals(savedRev + 1, rt.acceptedRevision());
            Thread.sleep(100L);
            assertFalse(waiting.isDone(), "replacement worker must stay frozen while user-paused");
            assertEquals(savedRev, rt.appliedRevision());
            assertFalse(r.quiescent());
            assertEquals("STALE_REVISION",
                    assertInstanceOf(SealQueryResult.Pending.class, svc.queryAt(C, C, C)).reason());

            // Save while paused again: internal pause is reference-counted on top of the user pause.
            Path snapPaused = dir.resolve("paused-again.sbsnap");
            r.saveFastSnapshot(snapPaused);
            assertTrue(r.isWorkerPaused());
            assertEquals(2, r.workerPauseDepth(), "internal save pause balanced on top of 2 user pauses");
            assertEquals(savedRev, rt.appliedRevision(), "save did not consume the queued edit");
            assertFalse(waiting.isDone());

            // One resume still leaves one user pause: worker remains frozen and the future pending.
            r.resumeWorker();
            assertTrue(r.isWorkerPaused());
            assertEquals(1, r.workerPauseDepth());
            Thread.sleep(100L);
            assertFalse(waiting.isDone(), "worker stays frozen until the final user pause is released");
            assertEquals(savedRev, rt.appliedRevision());

            // Final resume releases the worker: the queued edit applies normally.
            r.resumeWorker();
            assertFalse(r.isWorkerPaused());
            assertEquals(0, r.workerPauseDepth());
            assertNotNull(waiting.get(3, TimeUnit.SECONDS));
            assertTrue(r.awaitQuiescent(5000));
            assertEquals("OPEN", assertInstanceOf(SealQueryResult.Current.class, svc.queryAt(C, C, C)).verdict());
            assertEquals(A - 7, r.engine().aCount());
            assertTrue(r.verify().ok(), "verify after paused load + resume");

            // Normal direct edits continue to work.
            assertTrue(svc.setBlock(C, C, C + 4, true).accepted());
            assertTrue(r.quiescent());
            assertEquals(A, r.engine().aCount());
            assertEquals("SEALED", assertInstanceOf(SealQueryResult.Current.class, svc.queryAt(C, C, C)).verdict());
            assertTrue(r.verify().ok());
        }
    }

    @Test
    void unloadAndLoadPreservePauseDepthAcrossDetachedRuntime(@TempDir Path dir) throws Exception {
        try (StandaloneService svc = newService()) {
            StandaloneRegion r = svc.region("r0");
            svc.buildRoom(C, C, C, SIDE);
            Path snap = dir.resolve("detached-pause.sbsnap");
            r.saveFastSnapshot(snap);

            r.pauseWorker();
            r.pauseWorker();
            assertEquals(2, r.workerPauseDepth());
            r.unload();
            assertFalse(r.loaded());
            assertTrue(r.isWorkerPaused(), "pause state is remembered while unloaded");
            assertEquals(2, r.workerPauseDepth());

            r.loadFastSnapshot(snap);
            assertTrue(r.loaded());
            assertTrue(r.isWorkerPaused(), "pause depth replayed on the loaded runtime");
            assertEquals(2, r.workerPauseDepth());
            StarbeamRuntime rt = r.runtime();
            CompletableFuture<SealEngine.BatchResult> f = rt.submitChangesWithFuture(
                    List.of(EngineChange.passable(C, C, C + 4))).future;
            Thread.sleep(100L);
            assertFalse(f.isDone(), "loaded runtime must stay frozen under the preserved pause");
            r.resumeWorker();
            r.resumeWorker();
            assertFalse(r.isWorkerPaused());
            assertEquals(0, r.workerPauseDepth());
            assertNotNull(f.get(3, TimeUnit.SECONDS));
            assertTrue(r.awaitQuiescent(5000));
            assertEquals("OPEN", assertInstanceOf(SealQueryResult.Current.class, svc.queryAt(C, C, C)).verdict());
            assertTrue(r.verify().ok());
        }
    }

    // ------------------------------------------------------------------
    // failure atomicity: bad snapshots and failed saves leave current state intact
    // ------------------------------------------------------------------

    @Test
    void badSnapshotIsRejectedWithoutChangingCurrentState(@TempDir Path dir) throws Exception {
        try (StandaloneService svc = newService()) {
            StandaloneRegion r = svc.region("r0");
            svc.buildRoom(C, C, C, SIDE);
            Path good = dir.resolve("good.sbsnap");
            r.saveFastSnapshot(good);
            byte[] goodBytes = Files.readAllBytes(good);

            // Change the live state so it differs from `good` (snapshot has A=343 SEALED; live has a hole).
            assertTrue(svc.setBlock(C, C, C + 4, false).accepted());
            assertTrue(r.quiescent());
            StarbeamRuntime rt = r.runtime();
            SealEngine eng = r.engine();
            long epoch = r.epoch();
            long rev = rt.appliedRevision();
            assertEquals(A - 7, eng.aCount());
            assertEquals("OPEN", assertInstanceOf(SealQueryResult.Current.class, svc.queryAt(C, C, C)).verdict());
            assertFalse(r.world().isBarrier(C, C, C + 4));

            // --- unreadable / corrupt / truncated / missing files ---
            assertThrows(IOException.class, () -> r.loadFastSnapshot(dir.resolve("missing.sbsnap")));
            Path junk = dir.resolve("junk.sbsnap");
            Files.writeString(junk, "not a fast snapshot", StandardCharsets.UTF_8);
            assertThrows(IOException.class, () -> r.loadFastSnapshot(junk));
            Path truncated = dir.resolve("truncated.sbsnap");
            Files.write(truncated, Arrays.copyOf(goodBytes, goodBytes.length / 2));
            assertThrows(IOException.class, () -> r.loadFastSnapshot(truncated));
            Path badCrc = dir.resolve("badcrc.sbsnap");
            byte[] flipped = goodBytes.clone();
            flipped[flipped.length / 2] ^= 0x40;
            Files.write(badCrc, flipped);
            assertThrows(IOException.class, () -> r.loadFastSnapshot(badCrc));

            // --- valid snapshots whose header metadata does not match this region ---
            Path wrongWorld = dir.resolve("wrong-world.sbsnap");
            eng.exportFastSnapshot(wrongWorld, metaFor(r, "other-world", r.policyVersion(), r.originX()));
            IllegalArgumentException wex = assertThrows(IllegalArgumentException.class,
                    () -> r.loadFastSnapshot(wrongWorld));
            assertTrue(wex.getMessage().contains("world"), wex.getMessage());

            Path wrongOrigin = dir.resolve("wrong-origin.sbsnap");
            eng.exportFastSnapshot(wrongOrigin, metaFor(r, r.worldName(), r.policyVersion(), r.originX() + 16));
            IllegalArgumentException oex = assertThrows(IllegalArgumentException.class,
                    () -> r.loadFastSnapshot(wrongOrigin));
            assertTrue(oex.getMessage().contains("origin"), oex.getMessage());

            Path wrongPolicy = dir.resolve("wrong-policy.sbsnap");
            eng.exportFastSnapshot(wrongPolicy, metaFor(r, r.worldName(), "some-other-policy", r.originX()));
            IllegalArgumentException pex = assertThrows(IllegalArgumentException.class,
                    () -> r.loadFastSnapshot(wrongPolicy));
            assertTrue(pex.getMessage().contains("policy"), pex.getMessage());

            Path wrongDomain = dir.resolve("wrong-domain.sbsnap");
            BinaryStarMap smallMap = new BinaryStarMap(16, 16, 16);
            smallMap.resetAllPassable();
            smallMap.setBarrier(4, 4, 4, true);
            smallMap.rebuildSummariesFromPages();
            SealEngine smallEngine = new SealEngine(smallMap);
            smallEngine.rebuildIndexFromMap();
            FastSnapshot.Meta sm = new FastSnapshot.Meta();
            sm.world = r.worldName();
            sm.originX = r.originX();
            sm.originY = r.originY();
            sm.originZ = r.originZ();
            sm.sizeX = 16;
            sm.sizeY = 16;
            sm.sizeZ = 16;
            sm.revision = 1;
            sm.epoch = 1;
            sm.policy = r.policyVersion();
            sm.island = "-";
            smallEngine.exportFastSnapshot(wrongDomain, sm);
            IllegalArgumentException dex = assertThrows(IllegalArgumentException.class,
                    () -> r.loadFastSnapshot(wrongDomain));
            assertTrue(dex.getMessage().contains("domain"), dex.getMessage());

            // Every failed load left the live runtime/engine/revision/epoch/world exactly as it was.
            assertLoadedState(r, eng, rt, epoch, rev, A - 7, "after rejected loads");
            assertEquals(1, r.engine().activeGroups());
            assertEquals("OPEN", assertInstanceOf(SealQueryResult.Current.class, svc.queryAt(C, C, C)).verdict());
            assertEquals(r.groupOf(C, C, C),
                    assertInstanceOf(SealQueryResult.Current.class, svc.queryAt(C, C, C)).groupId());
            assertFalse(r.world().isBarrier(C, C, C + 4), "world edit not rolled back by failed loads");
            assertTrue(r.world().isBarrier(C + 4, C, C), "shell intact");
            assertTrue(r.verify().ok());
            assertFalse(Files.exists(dir.resolve("missing.sbsnap")));

            // Still fully operational after the rejections.
            StandaloneService.DirectReport rep = svc.setBlock(C, C, C + 4, true);
            assertTrue(rep.accepted());
            assertTrue(r.quiescent());
            assertEquals(A, r.engine().aCount());
            assertEquals("SEALED", assertInstanceOf(SealQueryResult.Current.class, svc.queryAt(C, C, C)).verdict());
            assertTrue(r.verify().ok());

            // And the valid snapshot loads correctly afterwards (snapshot revision/epoch are older
            // than the current ones, epoch advances instead of regressing).
            long epochBeforeLoad = r.epoch();
            StandaloneRegion.FastLoadResult loaded = r.loadFastSnapshot(good);
            assertEquals(A, loaded.aCount());
            assertEquals(1, loaded.groups());
            assertEquals(rev - 1, loaded.revision(), "snapshot revision restored");
            assertTrue(loaded.epoch() >= epochBeforeLoad + 1, "epoch never goes backwards");
            assertTrue(r.quiescent());
            assertEquals("SEALED", assertInstanceOf(SealQueryResult.Current.class, svc.queryAt(C, C, C)).verdict());
            assertTrue(r.world().isBarrier(C, C, C + 4), "failed loads did not corrupt world sync");
            assertTrue(r.verify().ok());
        }
    }

    @Test
    void failedSaveReleasesInternalPauseAndLeavesRegionUsable(@TempDir Path dir) throws Exception {
        try (StandaloneService svc = newService()) {
            StandaloneRegion r = svc.region("r0");
            HeadlessBridge bridge = svc.bridge();
            svc.buildRoom(C, C, C, SIDE);
            StarbeamRuntime rt = r.runtime();
            SealEngine eng = r.engine();
            long epoch = r.epoch();
            long rev = rt.appliedRevision();

            // A regular file as the target's parent forces createDirectories() to fail.
            Path blocker = dir.resolve("blocker");
            Files.writeString(blocker, "x", StandardCharsets.UTF_8);
            Path badTarget = blocker.resolve("snap.sbsnap");
            IOException first = assertThrows(IOException.class, () -> r.saveFastSnapshot(badTarget));
            assertNotNull(first.getMessage());
            assertLoadedState(r, eng, rt, epoch, rev, A, "after failed unpaused save");
            assertFalse(r.isWorkerPaused(), "failed save must release its internal pause");
            assertEquals(0, r.workerPauseDepth());
            assertEquals("SEALED", assertInstanceOf(SealQueryResult.Current.class, svc.queryAt(C, C, C)).verdict());
            assertTrue(r.verify().ok());

            // Failure while the user holds two pauses must keep those pauses (and the backlog) intact.
            r.pauseWorker();
            r.pauseWorker();
            assertTrue(svc.eventEdit(C, C, C + 4, false));
            assertTrue(bridge.tick());
            assertTrue(bridge.isEmpty());
            long appliedBefore = rt.appliedRevision();
            long acceptedAfterTick = rt.acceptedRevision();
            assertTrue(acceptedAfterTick > appliedBefore);
            assertThrows(IOException.class, () -> r.saveFastSnapshot(badTarget));
            assertTrue(r.isWorkerPaused());
            assertEquals(2, r.workerPauseDepth(), "internal pause balanced; two user pauses remain");
            assertSame(rt, r.runtime());
            assertEquals(appliedBefore, rt.appliedRevision(), "failed save did not consume the queue");
            assertEquals(acceptedAfterTick, rt.acceptedRevision());
            assertFalse(r.quiescent());
            assertTrue(r.loaded());

            // User resumes and the queued edit applies; the region keeps working and can save.
            r.resumeWorker();
            r.resumeWorker();
            assertFalse(r.isWorkerPaused());
            assertTrue(bridge.drain(5000) >= 0);
            assertTrue(r.quiescent());
            assertEquals("OPEN", assertInstanceOf(SealQueryResult.Current.class, svc.queryAt(C, C, C)).verdict());
            assertEquals(A - 7, r.engine().aCount());
            Path goodTarget = dir.resolve("ok.sbsnap");
            StandaloneRegion.FastSaveResult saved = r.saveFastSnapshot(goodTarget);
            assertEquals(A - 7, saved.meta().aCount);
            assertTrue(Files.isRegularFile(goodTarget));
            assertTrue(saved.bytes() > 0);
            assertTrue(r.verify().ok());
        }
    }

    // ------------------------------------------------------------------
    // service wrappers: regionId | all, directory layout, pure unload, missing sources
    // ------------------------------------------------------------------

    @Test
    void serviceSnapshotApiCoversRegionAndAllAndUnloadWritesNothing(@TempDir Path dir) throws Exception {
        VirtualWorld world = VirtualWorld.cube("multi", 32);
        try (StandaloneService svc = StandaloneService.grid(world, 2, 1, 1, 64, 5000L, 0L)) {
            StandaloneService.DirectReport r0 = svc.buildRoom(8, 8, 8, 5);
            StandaloneService.DirectReport r1 = svc.buildRoom(24, 8, 8, 5);
            assertTrue(r0.accepted());
            assertTrue(r1.accepted());
            StandaloneRegion a = svc.region("r0_0_0");
            StandaloneRegion b = svc.region("r1_0_0");
            assertEquals(27, a.engine().aCount());
            assertEquals(27, b.engine().aCount());
            assertEquals(2, svc.loadedRegionIds().size());

            // save one region only (non-existent directory is created)
            Path sub = dir.resolve("snaps");
            List<StandaloneRegion.FastSaveResult> one = svc.saveSnapshot("r0_0_0", sub);
            assertEquals(1, one.size());
            assertEquals("r0_0_0", one.get(0).regionId());
            assertTrue(Files.isRegularFile(sub.resolve("r0_0_0.sbsnap")));
            assertFalse(Files.exists(sub.resolve("r1_0_0.sbsnap")));
            assertEquals(27, one.get(0).meta().aCount);
            assertTrue(a.loaded() && b.loaded(), "saving one region keeps both loaded");
            assertEquals(2, svc.loadedRegionIds().size());

            // snapshot all regions
            List<StandaloneRegion.FastSaveResult> all = svc.saveSnapshot("all", sub);
            assertEquals(2, all.size());
            assertTrue(Files.isRegularFile(sub.resolve("r1_0_0.sbsnap")));
            assertTrue(Files.isRegularFile(sub.resolve("r0_0_0.sbsnap")));
            String[] filesBefore = Files.list(sub).map(p -> p.getFileName().toString()).sorted().toArray(String[]::new);
            assertArrayEquals(new String[]{"r0_0_0.sbsnap", "r1_0_0.sbsnap"}, filesBefore);
            long mtimeA = Files.getLastModifiedTime(sub.resolve("r0_0_0.sbsnap")).toMillis();
            long mtimeB = Files.getLastModifiedTime(sub.resolve("r1_0_0.sbsnap")).toMillis();

            // unload one region only: pure release, world kept, nothing written
            List<StandaloneRegion.UnloadResult> unloadedOne = svc.unload("r0_0_0");
            assertEquals(1, unloadedOne.size());
            assertTrue(unloadedOne.get(0).wasLoaded());
            assertTrue(svc.loadedRegionIds().equals(List.of("r1_0_0")), "only r1_0_0 stays loaded");
            assertFalse(a.loaded());
            assertTrue(b.loaded());
            assertNull(a.engine());
            assertEquals("NO_RUNTIME",
                    assertInstanceOf(SealQueryResult.Unavailable.class, svc.queryAt(8, 8, 8)).reason());
            assertEquals("SEALED",
                    assertInstanceOf(SealQueryResult.Current.class, svc.queryAt(24, 8, 8)).verdict());
            assertTrue(world.isBarrier(10, 8, 8), "r0_0_0 world shell retained by unload");
            assertTrue(world.isBarrier(26, 8, 8), "r1_0_0 world shell untouched");
            assertArrayEquals(filesBefore,
                    Files.list(sub).map(p -> p.getFileName().toString()).sorted().toArray(String[]::new),
                    "unload wrote no files");
            assertEquals(mtimeA, Files.getLastModifiedTime(sub.resolve("r0_0_0.sbsnap")).toMillis());
            assertEquals(mtimeB, Files.getLastModifiedTime(sub.resolve("r1_0_0.sbsnap")).toMillis());

            // load one region back
            long epochBefore = a.epoch();
            List<StandaloneRegion.FastLoadResult> loadedOne = svc.loadSnapshot("r0_0_0", sub);
            assertEquals(1, loadedOne.size());
            assertEquals(27, loadedOne.get(0).aCount());
            assertEquals(1, loadedOne.get(0).groups());
            assertTrue(loadedOne.get(0).epoch() >= epochBefore + 1);
            assertTrue(a.loaded());
            assertTrue(a.quiescent());
            assertEquals("SEALED", assertInstanceOf(SealQueryResult.Current.class, svc.queryAt(8, 8, 8)).verdict());
            assertTrue(a.verify().ok());
            assertEquals(2, svc.loadedRegionIds().size());

            // unload all
            List<StandaloneRegion.UnloadResult> unloadedAll = svc.unload(null);
            assertEquals(2, unloadedAll.size());
            assertTrue(svc.loadedRegionIds().isEmpty());
            assertArrayEquals(filesBefore,
                    Files.list(sub).map(p -> p.getFileName().toString()).sorted().toArray(String[]::new));

            // missing snapshot directory/file: reject before touching any loaded region
            Path missingDir = dir.resolve("missing-snaps");
            Files.createDirectories(missingDir);
            assertTrue(svc.loadSnapshot("all", sub).size() == 2, "load both from their snapshots");
            assertTrue(svc.loadedRegionIds().size() == 2);
            IOException mex = assertThrows(IOException.class, () -> svc.loadSnapshot("all", missingDir));
            assertTrue(mex.getMessage().contains("no fast snapshot"), mex.getMessage());
            assertEquals(2, svc.loadedRegionIds().size(), "missing sources do not unload already loaded regions");
            assertEquals("SEALED", assertInstanceOf(SealQueryResult.Current.class, svc.queryAt(8, 8, 8)).verdict());
            assertEquals("SEALED", assertInstanceOf(SealQueryResult.Current.class, svc.queryAt(24, 8, 8)).verdict());

            // save-and-unload convenience: saves first, then separate pure unload
            List<StandaloneRegion.FastSaveResult> sau = svc.saveSnapshotAndUnload("all", sub);
            assertEquals(2, sau.size());
            assertTrue(svc.loadedRegionIds().isEmpty(), "saveSnapshotAndUnload unloads after saving");
            assertTrue(Files.isRegularFile(sub.resolve("r0_0_0.sbsnap")));
            assertTrue(Files.isRegularFile(sub.resolve("r1_0_0.sbsnap")));
            // and the saved state reloads and verifies
            assertEquals(2, svc.loadSnapshot("all", sub).size());
            assertTrue(a.quiescent() && b.quiescent());
            assertEquals(27, a.engine().aCount());
            assertEquals(27, b.engine().aCount());
            assertTrue(a.verify().ok());
            assertTrue(b.verify().ok());
            assertEquals("SEALED", assertInstanceOf(SealQueryResult.Current.class, svc.queryAt(8, 8, 8)).verdict());
            assertEquals("SEALED", assertInstanceOf(SealQueryResult.Current.class, svc.queryAt(24, 8, 8)).verdict());
        }
    }
}
