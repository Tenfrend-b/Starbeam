package dev.starbeam.standalone;

import dev.starbeam.engine.SealEngine;
import dev.starbeam.engine.runtime.SealQueryResult;
import dev.starbeam.engine.runtime.StarbeamRuntime;
import org.junit.jupiter.api.Test;

import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Tick-simulated headless bridge: shared SyncCoalescer/FlushPolicy semantics, per-region quiescence,
 * deferred/coalesced edits (no stale SEALED), backoff schedule and queue-full fence recovery.
 */
class HeadlessBridgeTest {
    private static final int C = 24;
    private static final int SIDE = 9;
    private static final int A = 343;

    private static StandaloneService newService() {
        return StandaloneService.singleRegion(VirtualWorld.cube("bridge", 48), 64, 5000L, 0L);
    }

    private static StandaloneService newService(int queueCapacity) {
        return StandaloneService.singleRegion(VirtualWorld.cube("bridge", 48), queueCapacity, 5000L, 0L);
    }

    @Test
    void coalescesBurstWhileWorkerPausedAndSubmitsOneFinalDiff() {
        try (StandaloneService svc = newService()) {
            StandaloneRegion r = svc.region("r0");
            HeadlessBridge bridge = svc.bridge();
            svc.buildRoom(C, C, C, SIDE);
            int[] wall1 = {C, C, C + 4};
            int[] wall2 = {C, C + 4, C};
            long batchesAtStart = r.syncBatchesSnapshot(); // 0: the direct build is not an event-bridge batch

            r.pauseWorker();
            long revBefore = r.runtime().acceptedRevision();
            // Prime: region is quiescent, so the break diff is accepted and then stuck behind the paused worker.
            assertTrue(svc.eventEdit(wall1[0], wall1[1], wall1[2], false));
            assertTrue(bridge.tick());
            assertTrue(bridge.isEmpty());
            assertFalse(r.quiescent());
            assertEquals(revBefore + 1, r.runtime().acceptedRevision());
            assertEquals(revBefore, r.runtime().appliedRevision());
            assertInstanceOf(SealQueryResult.Pending.class, svc.queryAt(C, C, C),
                    "API query is PENDING while accepted != applied, never a stale SEALED");

            // Burst while the region is non-quiescent: break/place pairs restore the final world.
            assertTrue(svc.eventEdit(wall2[0], wall2[1], wall2[2], false));
            assertTrue(svc.eventEdit(wall2[0], wall2[1], wall2[2], true));
            assertTrue(svc.eventEdit(wall1[0], wall1[1], wall1[2], false));
            assertTrue(svc.eventEdit(wall1[0], wall1[1], wall1[2], true));
            assertEquals(2, bridge.pendingSize(), "same positions merge into the pending set");
            assertEquals(2, bridge.duplicateEnqueues());

            long batchesAtDefer = r.syncBatchesSnapshot(); // 1: the priming passable batch accepted via the bridge
            assertEquals(1, batchesAtDefer - batchesAtStart);
            assertTrue(bridge.tick(), "next tick runs a flush, which must defer");
            assertEquals(2, bridge.pendingSize(), "deferred positions are kept, nothing was diffed");
            assertEquals(batchesAtDefer, r.syncBatchesSnapshot(), "no batch submitted against the stale map");
            assertTrue(bridge.deferredTicks() >= 1);
            assertEquals(0, bridge.coalescedSubmits(), "episode has not finished yet");
            assertTrue(bridge.nextFlushTick() > bridge.tickCount() - 1);
            assertTrue(bridge.peakPending() >= 2);
            // A few more ticks while paused: still deferred, still pending.
            int retry = bridge.runTicks(12);
            assertTrue(retry >= 2, "delayed retries ran with backoff");
            assertEquals(2, bridge.pendingSize());
            assertInstanceOf(SealQueryResult.Pending.class, svc.queryAt(C, C, C));

            // Resume: the stale passable batch applies, the bridge then diffs the FINAL world once.
            r.resumeWorker();
            bridge.wake();
            int drainTicks = bridge.drain(5000);
            assertTrue(drainTicks >= 0);
            assertTrue(bridge.isEmpty());
            assertTrue(r.quiescent());
            assertEquals(1, bridge.coalescedSubmits(), "the deferred episode closed as one coalesced submit");
            long batchesAfter = r.syncBatchesSnapshot() - batchesAtStart;
            assertEquals(2, batchesAfter, "priming passable batch + one final diff restoring wall1");
            SealQueryResult.Current c = assertInstanceOf(SealQueryResult.Current.class, svc.queryAt(C, C, C));
            assertEquals("SEALED", c.verdict());
            assertEquals(A, c.groupSize());
            assertEquals(A, r.engine().aCount());
            assertEquals(1, r.engine().activeGroups());
            assertTrue(r.verify().ok());
            assertEquals(r.runtime().acceptedRevision(), r.runtime().appliedRevision());
        }
    }

    @Test
    void flushPolicyBackoffFollowsSharedScheduleInTickSimulation() {
        try (StandaloneService svc = newService()) {
            StandaloneRegion r = svc.region("r0");
            HeadlessBridge bridge = svc.bridge();
            svc.buildRoom(C, C, C, SIDE);
            r.pauseWorker();
            assertTrue(svc.eventEdit(C, C, C + 4, false));
            assertTrue(bridge.tick()); // tick 1: accepted, queued behind the paused worker
            assertTrue(bridge.isEmpty());
            assertEquals(1L, bridge.tickCount());

            // New event -> immediate (next-tick) flush; retries then use the shared 1,2,5,10 backoff.
            assertTrue(svc.eventEdit(C + 4, C, C, false));
            assertEquals(2L, bridge.nextFlushTick());
            int flushesBefore = bridge.flushRuns();

            assertTrue(bridge.tick(), "tick 2: flush #1 deferred, retry +1");
            assertEquals(3L, bridge.nextFlushTick());
            assertTrue(bridge.tick(), "tick 3: flush #2 deferred, retry +2");
            assertEquals(5L, bridge.nextFlushTick());
            assertFalse(bridge.tick(), "tick 4: not due");
            assertEquals(5L, bridge.nextFlushTick());
            assertTrue(bridge.tick(), "tick 5: flush #3 deferred, retry +5");
            assertEquals(10L, bridge.nextFlushTick());
            for (int t = 6; t <= 9; t++) {
                assertFalse(bridge.tick(), "tick " + t + " must not flush (backoff)");
            }
            assertTrue(bridge.tick(), "tick 10: flush #4 deferred, retry +10");
            assertEquals(20L, bridge.nextFlushTick());
            assertEquals(flushesBefore + 4, bridge.flushRuns());
            assertEquals(1, bridge.pendingSize());

            // New external work expedites the waiting delayed retry to the next tick and resets backoff.
            assertTrue(svc.eventEdit(C, C + 4, C, false));
            assertEquals(11L, bridge.nextFlushTick());
            r.resumeWorker();
            bridge.wake();
            assertTrue(bridge.drain(5000) >= 0);
            assertTrue(bridge.isEmpty());
            assertTrue(r.quiescent());
            assertTrue(bridge.deferredTicks() >= 4);
            assertEquals("OPEN", assertInstanceOf(SealQueryResult.Current.class, svc.queryAt(C, C, C)).verdict());
            assertTrue(r.verify().ok());
        }
    }

    @Test
    void queueFullFenceKeepsPendingAndRecoverRescansWorld() {
        try (StandaloneService svc = newService(1)) {
            StandaloneRegion r = svc.region("r0");
            HeadlessBridge bridge = svc.bridge();
            svc.buildRoom(C, C, C, SIDE);
            r.pauseWorker();

            // External direct submissions fill the single-slot queue, then fence the runtime (OVERLOADED).
            // The worker may already have taken the first command (it blocks in the paused loop), so
            // submit until the bounded queue actually overflows.
            StarbeamRuntime.SubmitResult sr = null;
            int accepted = 0;
            for (int i = 0; i < 64 && (sr == null || sr.status == StarbeamRuntime.SubmitStatus.ACCEPTED); i++) {
                sr = r.runtime().submitChanges(List.of(
                        SealEngine.EngineChange.barrier(i % 16, 0, i / 16)));
                if (sr.status == StarbeamRuntime.SubmitStatus.ACCEPTED) {
                    accepted++;
                }
            }
            assertTrue(accepted >= 1, "at least one direct submission was accepted before the fence");
            assertEquals(StarbeamRuntime.SubmitStatus.OVERLOADED, sr.status);
            assertEquals("QUEUE_FULL", sr.cause);
            assertEquals(StarbeamRuntime.Status.RESYNCING, r.runtime().status());
            assertFalse(r.quiescent());
            assertFalse(r.terminalFailure(), "RESYNCING is recoverable, not terminal");

            int[] wall = {C, C, C + 4};
            assertTrue(svc.eventEdit(wall[0], wall[1], wall[2], false));
            assertTrue(bridge.tick(), "flush defers: the fenced runtime is not quiescent");
            assertEquals(1, bridge.pendingSize(), "pending position is kept until recovery");
            assertTrue(bridge.deferredTicks() >= 1);
            assertEquals(A, r.engine().aCount(), "sanity: engine still holds the pre-fence map");

            // Recovery rescans the virtual world (wall is air there) and resyncs the fenced runtime.
            // (A resync command is processed even while the worker is paused; resume it afterwards.)
            svc.recover("r0");
            svc.resume("r0");
            assertEquals(StarbeamRuntime.Status.RUNNING, r.runtime().status());
            assertTrue(r.quiescent());
            assertEquals(336, r.engine().aCount(), "baseline rebuilt from the current world (hole column not A)");
            assertEquals("OPEN", assertInstanceOf(SealQueryResult.Current.class, svc.queryAt(C, C, C)).verdict());
            assertTrue(bridge.drain(5000) >= 0);
            assertTrue(bridge.isEmpty(), "pending position matches the recovered baseline and is cleared");
            assertTrue(r.verify().ok());

            assertTrue(svc.eventEdit(wall[0], wall[1], wall[2], true));
            assertTrue(bridge.drain(5000) >= 0);
            SealQueryResult.Current c = assertInstanceOf(SealQueryResult.Current.class, svc.queryAt(C, C, C));
            assertEquals("SEALED", c.verdict());
            assertEquals(A, r.engine().aCount());
            assertTrue(r.verify().ok());
        }
    }

    @Test
    void perRegionQuiescenceOnlyDefersTheBackloggedRegionsPositions() {
        VirtualWorld world = VirtualWorld.cube("multi", 64);
        try (StandaloneService svc = StandaloneService.grid(world, 2, 1, 1, 64, 5000L, 0L)) {
            assertEquals(2, svc.regions().size());
            StandaloneRegion r0 = svc.region("r0_0_0"); // x 0..31
            StandaloneRegion r1 = svc.region("r1_0_0"); // x 32..63
            HeadlessBridge bridge = svc.bridge();
            svc.buildRoom(16, 32, 32, SIDE);
            assertEquals(A, r0.engine().aCount());
            assertEquals(0, r1.engine().aCount());

            // A lone barrier in region 1 (not A), so its later break is an actual diff.
            assertTrue(svc.setBlock(48, 32, 32, true).accepted());
            assertTrue(r1.quiescent());

            // Make only r0 non-quiescent: pause it, then break one wall block (accepted, queued).
            r0.pauseWorker();
            int[] priming = {16, 32, 36}; // +z wall of the room in r0
            assertTrue(svc.eventEdit(priming[0], priming[1], priming[2], false));
            assertTrue(bridge.tick());
            assertTrue(bridge.isEmpty());
            assertFalse(r0.quiescent());
            assertTrue(r1.quiescent());

            // Two new positions: A in busy r0, B in quiescent r1.
            int[] a = {20, 32, 32}; // +x wall of the room in r0
            int[] b = {48, 32, 32}; // region 1 barrier
            assertTrue(svc.eventEdit(a[0], a[1], a[2], false));
            assertTrue(svc.eventEdit(b[0], b[1], b[2], false));
            assertEquals(2, bridge.pendingSize());
            long r1BatchesBefore = r1.syncBatchesSnapshot();
            long r0BatchesBefore = r0.syncBatchesSnapshot(); // includes the priming batch
            assertTrue(bridge.tick(), "one flush handles both positions");
            assertEquals(1, bridge.pendingSize(), "only the busy region's position stays pending");
            assertEquals(1, r1.syncBatchesSnapshot() - r1BatchesBefore, "quiescent r1 was submitted immediately");
            assertEquals(0, r0.syncBatchesSnapshot() - r0BatchesBefore, "busy r0 was not diffed at all");
            assertTrue(r1.awaitQuiescent(5000));
            SealQueryResult.Current qb = assertInstanceOf(SealQueryResult.Current.class, svc.queryAt(48, 32, 32));
            assertEquals("OPEN", qb.verdict());
            assertFalse(qb.a());
            assertInstanceOf(SealQueryResult.Pending.class, svc.queryAt(16, 32, 32),
                    "r0 query is PENDING while its worker is paused/backlogged");
            assertTrue(r1.verify().ok());
            assertFalse(r0.quiescent());

            r0.resumeWorker();
            bridge.wake();
            assertTrue(bridge.drain(5000) >= 0);
            assertTrue(bridge.isEmpty());
            assertTrue(r0.quiescent());
            assertTrue(r1.quiescent());
            assertEquals(2, r0.syncBatchesSnapshot(),
                    "r0 accepted the priming batch and, after becoming quiescent, its deferred position");
            // The two 7-cell hole columns intersect at the centre cell (16,32,32): 7 + 7 - 1 = 13 lost.
            assertEquals(A - 13, r0.engine().aCount(), "two intersecting 7-cell hole columns removed from A");
            assertEquals("OPEN", assertInstanceOf(SealQueryResult.Current.class, svc.queryAt(16, 32, 32)).verdict());
            assertTrue(r0.verify().ok());
        }
    }

    @Test
    void sameClassNotifySubmitsNoBatchAndKeepsSealedState() {
        try (StandaloneService svc = newService()) {
            StandaloneRegion r = svc.region("r0");
            HeadlessBridge bridge = svc.bridge();
            svc.buildRoom(C, C, C, SIDE);
            long batchesBefore = r.syncBatchesSnapshot();

            // Interior air cell: world and map are both PASSABLE -> same class, no engine batch.
            assertTrue(svc.notifyBlock(C, C, C));
            assertTrue(bridge.tick());
            assertTrue(bridge.isEmpty());
            assertTrue(bridge.drain(5000) >= 0);
            assertEquals(batchesBefore, r.syncBatchesSnapshot(), "same-class position must not submit a batch");
            assertEquals(A, r.engine().aCount());
            assertEquals("SEALED", assertInstanceOf(SealQueryResult.Current.class, svc.queryAt(C, C, C)).verdict());
            assertTrue(r.verify().ok());

            // Positions outside every region are ignored by the bridge (no pending, no flush scheduled).
            bridge.enqueueWorldLocations(List.of(new int[]{-1, 0, 0}, new int[]{500, 500, 500}));
            assertTrue(bridge.isEmpty());
            assertEquals(-1L, bridge.nextFlushTick());
        }
    }
}
