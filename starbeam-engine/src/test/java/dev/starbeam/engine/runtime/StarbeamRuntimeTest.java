package dev.starbeam.engine.runtime;

import dev.starbeam.engine.BinaryStarMap;
import dev.starbeam.engine.SealEngine;
import dev.starbeam.engine.SealEngine.EngineChange;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.TimeUnit;

import static org.junit.jupiter.api.Assertions.*;

class StarbeamRuntimeTest {

    private static long p(int x, int y, int z) {
        return BinaryStarMap.pack(x, y, z);
    }

    /** 5³ room at (10..14) centre 12; A=27; one group. */
    private static SealEngine roomEngine() {
        BinaryStarMap map = new BinaryStarMap();
        map.resetAllPassable();
        SealEngine e = new SealEngine(map);
        e.rebuildIndexFromMap();
        List<EngineChange> cs = new ArrayList<>();
        for (int x = 10; x <= 14; x++) {
            for (int y = 10; y <= 14; y++) {
                for (int z = 10; z <= 14; z++) {
                    boolean shell = x == 10 || x == 14 || y == 10 || y == 14 || z == 10 || z == 14;
                    if (shell) cs.add(EngineChange.barrier(x, y, z));
                }
            }
        }
        e.applyChanges(cs);
        assertEquals(27, e.aCount());
        return e;
    }

    private static StarbeamRuntime roomRuntime(int capacity) {
        return new StarbeamRuntime(roomEngine(), 7L, "policy-1", capacity);
    }

    @Test
    void freshCurrent_pendingWhilePaused_currentAfterApply() throws Exception {
        StarbeamRuntime rt = roomRuntime(8);
        try {
            SealQueryResult q = rt.tryCurrent(p(12, 12, 12));
            assertInstanceOf(SealQueryResult.Current.class, q);
            SealQueryResult.Current c = (SealQueryResult.Current) q;
            assertEquals("SEALED", c.verdict());
            assertTrue(c.a());
            assertEquals(63, c.columnMask());
            assertEquals(27, c.groupSize());
            assertEquals(7L, c.epoch());

            rt.pauseWorker();
            StarbeamRuntime.SubmitResult sr = rt.submitChanges(List.of(EngineChange.passable(14, 12, 12)));
            assertEquals(StarbeamRuntime.SubmitStatus.ACCEPTED, sr.status);
            assertEquals(1, sr.revision);
            assertEquals(1, rt.acceptedRevision());
            assertEquals(0, rt.appliedRevision());
            SealQueryResult pending = rt.tryCurrent(p(12, 12, 12));
            assertInstanceOf(SealQueryResult.Pending.class, pending);
            assertEquals("STALE_REVISION", pending.reason());
            // awaitCurrent from another thread must time out while paused
            CompletableFuture<SealQueryResult> f = CompletableFuture.supplyAsync(
                    () -> rt.awaitCurrent(p(12, 12, 12), 7L, "policy-1", 120));
            SealQueryResult timed = f.get(2, TimeUnit.SECONDS);
            assertInstanceOf(SealQueryResult.Pending.class, timed);
            assertEquals("TIMEOUT", timed.reason());
            rt.resumeWorker();
            SealQueryResult after = rt.awaitCurrent(p(12, 12, 12), 7L, "policy-1", 2000);
            assertInstanceOf(SealQueryResult.Current.class, after);
            assertEquals("OPEN", ((SealQueryResult.Current) after).verdict());
            assertEquals(1, rt.appliedRevision());
            assertEquals(1, rt.acceptedRevision());
        } finally {
            rt.close();
        }
    }

    @Test
    void queueOverflow_fencesAndRequiresResync() throws Exception {
        StarbeamRuntime rt = roomRuntime(1);
        try {
            rt.pauseWorker();
            StarbeamRuntime.SubmitResult s1 = rt.submitChanges(List.of(EngineChange.passable(14, 12, 12)));
            assertEquals(StarbeamRuntime.SubmitStatus.ACCEPTED, s1.status);
            // worker may take or still hold s1; enqueue until queue is full and one submit fails
            StarbeamRuntime.SubmitResult overloaded = null;
            for (int i = 0; i < 5 && overloaded == null; i++) {
                StarbeamRuntime.SubmitResult s = rt.submitChanges(List.of(EngineChange.passable(13, 12, 12)));
                if (s.status == StarbeamRuntime.SubmitStatus.OVERLOADED) {
                    overloaded = s;
                }
            }
            assertNotNull(overloaded, "queue capacity 1 with a paused worker must overflow");
            assertEquals("QUEUE_FULL", overloaded.cause);
            assertEquals(StarbeamRuntime.Status.RESYNCING, rt.status());
            assertEquals(overloaded.revision, rt.acceptedRevision());
            assertTrue(rt.appliedRevision() < rt.acceptedRevision());
            SealQueryResult q = rt.tryCurrent(p(12, 12, 12));
            assertInstanceOf(SealQueryResult.Pending.class, q);
            assertEquals("RESYNC_REQUIRED", q.reason());
            StarbeamRuntime.SubmitResult rejected = rt.submitChanges(List.of(EngineChange.barrier(1, 1, 1)));
            assertEquals(StarbeamRuntime.SubmitStatus.OVERLOADED, rejected.status);
            assertEquals("RESYNC_IN_PROGRESS", rejected.cause);
            // Build a fresh complete baseline (same shape) and resync; must publish revision >= fence.
            SealEngine fresh = roomEngine();
            rt.resumeWorker();
            long newRev = rt.resync(fresh, 8L, "policy-2", 3000);
            assertTrue(newRev >= overloaded.revision, "resync revision must be >= fence");
            assertEquals(StarbeamRuntime.Status.RUNNING, rt.status());
            assertEquals(newRev, rt.appliedRevision());
            assertEquals(newRev, rt.acceptedRevision());
            SealQueryResult after = rt.tryCurrent(p(12, 12, 12), 8L, "policy-2");
            assertInstanceOf(SealQueryResult.Current.class, after);
            assertEquals("SEALED", ((SealQueryResult.Current) after).verdict());
            // old epoch/policy no longer current
            assertEquals("EPOCH_MISMATCH", rt.tryCurrent(p(12, 12, 12), 7L, "policy-2").reason());
            assertEquals("POLICY_MISMATCH", rt.tryCurrent(p(12, 12, 12), 8L, "policy-1").reason());
        } finally {
            rt.resumeWorker();
            rt.close();
        }
    }

    @Test
    void nonACellsAndOutOfDomainAndClosed() {
        StarbeamRuntime rt = roomRuntime(4);
        try {
            SealQueryResult barrier = rt.tryCurrent(p(10, 12, 12));
            assertInstanceOf(SealQueryResult.Current.class, barrier);
            SealQueryResult.Current b = (SealQueryResult.Current) barrier;
            assertEquals("OPEN", b.verdict());
            assertEquals("TARGET_NOT_PASSABLE", b.reason());
            assertFalse(b.a());
            assertTrue(b.barrier());
            assertTrue(b.groupsTouching().length >= 1);
            SealQueryResult passableOutside = rt.tryCurrent(p(20, 20, 20));
            assertInstanceOf(SealQueryResult.Current.class, passableOutside);
            assertEquals("NOT_STAR_CLOSED", passableOutside.reason());
            SealQueryResult out = rt.tryCurrent(-1L);
            assertInstanceOf(SealQueryResult.Unavailable.class, out);
            assertEquals("OUT_OF_DOMAIN", out.reason());
        } finally {
            rt.close();
        }
        assertEquals(StarbeamRuntime.Status.CLOSED, rt.status());
        assertEquals("ENGINE_CLOSED", rt.tryCurrent(p(12, 12, 12)).reason());
        assertEquals(StarbeamRuntime.SubmitStatus.REJECTED, rt.submitChanges(List.of(EngineChange.barrier(1, 1, 1))).status);
    }
}
