package dev.starbeam.paper;

import dev.starbeam.engine.BinaryStarMap;
import dev.starbeam.engine.SealEngine;
import dev.starbeam.engine.SealEngine.EngineChange;
import dev.starbeam.engine.runtime.SealQueryResult;
import dev.starbeam.engine.runtime.StarbeamRuntime;
import org.junit.jupiter.api.Test;

import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Locks in the engine/runtime contract that the 1.1 event bridge and query conversion rely on:
 *
 * <ul>
 *   <li>{@code acceptedRevision != appliedRevision} / {@code queueSize() > 0} is a reliable
 *       backlog signal (the predicate {@link RegionService#quiescent()} is built from it);</li>
 *   <li>while a batch is queued, {@code tryCurrent} returns {@code Pending(STALE_REVISION)} - never
 *       a stale {@code Current(SEALED)} - and becomes {@code Current} only after the batch applies;</li>
 *   <li>a place-then-break pair during a backlog follows the bridge protocol (defer while not
 *       quiescent, then diff the FINAL world against the up-to-date map) and ends SEALED with no
 *       lost compensating edit. Diffing the final world against the stale map instead would have
 *       seen "no change" and left the room OPEN after the first stale batch applied.</li>
 * </ul>
 */
class RuntimeQuiescenceContractTest {
    private static final long EPOCH = 7L;
    private static final String POLICY = "unit-test-policy";

    /** 5x5x5 room: barrier shell at 0..4, 27 interior A cells. */
    private static BinaryStarMap roomMap() {
        BinaryStarMap map = new BinaryStarMap();
        map.resetAllPassable();
        for (int x = 0; x <= 4; x++) {
            for (int y = 0; y <= 4; y++) {
                for (int z = 0; z <= 4; z++) {
                    boolean shell = x == 0 || x == 4 || y == 0 || y == 4 || z == 0 || z == 4;
                    if (shell) {
                        map.setBarrier(x, y, z, true);
                    }
                }
            }
        }
        return map;
    }

    /** Mirrors RegionService.quiescent(): RUNNING, accepted == applied, empty worker queue. */
    private static boolean quiescent(StarbeamRuntime rt) {
        StarbeamRuntime.PublishedState pub = rt.published();
        return rt.status() == StarbeamRuntime.Status.RUNNING
                && rt.acceptedRevision() == rt.appliedRevision()
                && rt.queueSize() == 0
                && pub != null && pub.engine() == rt.engine() && pub.revision() == rt.appliedRevision();
    }

    private static void drain(StarbeamRuntime rt, long inside, String expectedVerdict) {
        SealQueryResult q = rt.awaitCurrent(inside, rt.epoch(), rt.policyVersion(), 5000);
        SealQueryResult.Current c = assertInstanceOf(SealQueryResult.Current.class, q);
        assertEquals(expectedVerdict, c.verdict());
        assertTrue(quiescent(rt), "runtime must be quiescent after awaitCurrent returned Current");
        assertEquals(rt.acceptedRevision(), rt.appliedRevision());
        assertEquals(0, rt.queueSize());
    }

    @Test
    void queuedBatchIsVisibleAsBacklogAndQueriesStayPendingUntilApplied() {
        SealEngine eng = new SealEngine(roomMap());
        eng.rebuildIndexFromMap();
        assertEquals(27, eng.aCount());
        StarbeamRuntime rt = new StarbeamRuntime(eng, EPOCH, POLICY, 64);
        try {
            long inside = BinaryStarMap.pack(2, 2, 2);
            assertTrue(quiescent(rt));
            SealQueryResult.Current before = assertInstanceOf(SealQueryResult.Current.class, rt.tryCurrent(inside));
            assertEquals("SEALED", before.verdict());
            assertEquals(27, before.groupSize());

            rt.pauseWorker();
            StarbeamRuntime.SubmitResult sr = rt.submitChanges(List.of(EngineChange.passable(0, 2, 2)));
            assertEquals(StarbeamRuntime.SubmitStatus.ACCEPTED, sr.status);
            assertEquals(1L, sr.revision);

            // Backlog signal used by RegionService.quiescent() / StarbeamService.splitByQuiescence().
            assertFalse(quiescent(rt));
            assertNotEquals(rt.acceptedRevision(), rt.appliedRevision());
            // queueSize() alone is NOT authoritative: the worker may already have dequeued the
            // command while paused/in-flight, so it can be 0 while accepted != applied. That is why
            // the bridge's backlog predicate is acceptedRevision != appliedRevision (plus status),
            // not queueSize > 0.
            assertTrue(rt.queueSize() <= 1);
            assertTrue(rt.acceptedRevision() > rt.appliedRevision());
            assertEquals(0L, rt.appliedRevision());

            // Freshness gate: no stale Current(SEALED) while the opening edit is still queued.
            SealQueryResult queued = rt.tryCurrent(inside);
            SealQueryResult.Pending pending = assertInstanceOf(SealQueryResult.Pending.class, queued);
            assertEquals("STALE_REVISION", pending.reason());
            assertEquals(0L, pending.observedRevision());
            assertEquals(1L, pending.requiredRevision());
            assertFalse(queued instanceof SealQueryResult.Current);

            rt.resumeWorker();
            drain(rt, inside, "OPEN");
            assertEquals(24, eng.aCount());
            // (2,2,2) was in the shadow column that lost A when the wall opened: the point is now
            // a fresh non-A OPEN answer (NOT_STAR_CLOSED), with no group.
            SealQueryResult.Current opened = assertInstanceOf(SealQueryResult.Current.class, rt.tryCurrent(inside));
            assertEquals("OPEN", opened.verdict());
            assertFalse(opened.a());
            assertEquals(0, opened.groupSize());
            // A surviving member of the opened group still reports the group (size 24) and its
            // opaque firstCell; there is no root/anchor in the 1.1 Current record.
            SealQueryResult.Current member = assertInstanceOf(SealQueryResult.Current.class,
                    rt.tryCurrent(BinaryStarMap.pack(1, 1, 1)));
            assertEquals("OPEN", member.verdict());
            assertTrue(member.a());
            assertEquals(24, member.groupSize());
            assertTrue(member.firstCell() >= 0, "1.1 Current exposes an opaque firstCell, not root/anchor");
        } finally {
            rt.close();
        }
    }

    @Test
    void placeThenBreakDuringBacklogIsNotLostWhenFinalDiffWaitsForQuiescence() {
        SealEngine eng = new SealEngine(roomMap());
        eng.rebuildIndexFromMap();
        StarbeamRuntime rt = new StarbeamRuntime(eng, EPOCH, POLICY, 64);
        try {
            long inside = BinaryStarMap.pack(2, 2, 2);

            // Tick 1: the wall block (world z=0 face) is broken; a batch is accepted but the worker
            // is paused so it is still queued (map still shows the barrier there).
            rt.pauseWorker();
            assertEquals(StarbeamRuntime.SubmitStatus.ACCEPTED,
                    rt.submitChanges(List.of(EngineChange.passable(0, 2, 2))).status);
            assertFalse(quiescent(rt));

            // Tick 2: the player places the wall block back before the first batch applied. The
            // real world now equals the ORIGINAL state, and the map is still the original state.
            // Diffing now would see no change and drop the compensating edit; the bridge instead
            // keeps the pending position and waits for quiescence.
            SealQueryResult queued = rt.tryCurrent(inside);
            assertInstanceOf(SealQueryResult.Pending.class, queued);
            assertFalse(quiescent(rt), "a diff must not be attempted while this is false");

            // Worker catches up: the stale 'passable' batch applies and the room is now OPEN/map
            // passable at (0,2,2), while the real world already has the barrier back.
            rt.resumeWorker();
            drain(rt, inside, "OPEN");
            assertFalse(eng.map().isBarrier(0, 2, 2));
            assertEquals(24, eng.aCount());

            // Quiescent again: the bridge reads the final world and diffs against the now-current
            // map -> one barrier toggle, which re-seals the room.
            assertTrue(quiescent(rt));
            StarbeamRuntime.SubmitResult fix = rt.submitChanges(List.of(EngineChange.barrier(0, 2, 2)));
            assertEquals(StarbeamRuntime.SubmitStatus.ACCEPTED, fix.status);
            drain(rt, inside, "SEALED");
            assertTrue(eng.map().isBarrier(0, 2, 2));
            assertEquals(27, eng.aCount());
            assertTrue(quiescent(rt));
        } finally {
            rt.close();
        }
    }
}
