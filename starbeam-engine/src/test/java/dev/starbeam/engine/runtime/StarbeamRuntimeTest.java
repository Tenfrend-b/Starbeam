package dev.starbeam.engine.runtime;

import dev.starbeam.engine.BinaryStarMap;
import dev.starbeam.engine.SealEngine;
import dev.starbeam.engine.SealEngine.EngineChange;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.BooleanSupplier;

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

    /** Same room with the middle of the +x wall removed: OPEN, not SEALED. */
    private static SealEngine holedRoomEngine() {
        SealEngine e = roomEngine();
        e.applyChanges(List.of(EngineChange.passable(14, 12, 12)));
        assertFalse(e.map().isBarrier(p(14, 12, 12)));
        return e;
    }

    private static StarbeamRuntime roomRuntime(int capacity) {
        return new StarbeamRuntime(roomEngine(), 7L, "policy-1", capacity);
    }

    private static void waitUntil(String what, long timeoutMs, BooleanSupplier condition) throws Exception {
        long deadline = System.nanoTime() + timeoutMs * 1_000_000L;
        while (System.nanoTime() < deadline) {
            if (condition.getAsBoolean()) {
                return;
            }
            Thread.sleep(5L);
        }
        assertTrue(condition.getAsBoolean(), "timed out waiting for " + what);
    }

    private static StarbeamRuntime.RuntimeFailureException futureFailure(CompletableFuture<?> future, String expectedCode)
            throws Exception {
        ExecutionException ex = assertThrows(ExecutionException.class,
                () -> future.get(3, TimeUnit.SECONDS), "future must complete quickly (not hang)");
        assertInstanceOf(StarbeamRuntime.RuntimeFailureException.class, ex.getCause(),
                "future must fail with an explicit runtime failure, got " + ex.getCause());
        StarbeamRuntime.RuntimeFailureException r = (StarbeamRuntime.RuntimeFailureException) ex.getCause();
        assertEquals(expectedCode, r.causeCode());
        assertTrue(r.getMessage().contains(expectedCode), r.getMessage());
        return r;
    }

    /**
     * Fills a capacity-N queue behind a paused worker, submitting until the fence trips. Every
     * accepted submission's future is collected so the caller can assert they are all failed (never
     * hanging) by the overflow.
     */
    private static StarbeamRuntime.SubmitResult overflowWhilePaused(StarbeamRuntime rt,
            List<CompletableFuture<SealEngine.BatchResult>> fenced) {
        for (int i = 0; i < 64; i++) {
            StarbeamRuntime.SubmitResult s = rt.submitChangesWithFuture(
                    List.of(EngineChange.passable(14, 12, 12)));
            if (s.status == StarbeamRuntime.SubmitStatus.OVERLOADED) {
                return s;
            }
            assertEquals(StarbeamRuntime.SubmitStatus.ACCEPTED, s.status);
            fenced.add(s.future);
        }
        fail("queue never overflowed behind a paused worker");
        return null;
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
    void pauseIsReferenceCountedAndResyncStillRunsWhilePaused() throws Exception {
        StarbeamRuntime rt = roomRuntime(8);
        try {
            rt.pauseWorker();
            rt.pauseWorker();
            assertTrue(rt.isWorkerPaused());
            assertEquals(2, rt.workerPauseDepth());

            CompletableFuture<SealEngine.BatchResult> backlog =
                    rt.submitChangesWithFuture(List.of(EngineChange.passable(14, 12, 12))).future;
            assertEquals(1, rt.acceptedRevision());
            Thread.sleep(80L);
            assertEquals(0, rt.appliedRevision(), "paused worker must not apply the backlog");
            assertFalse(backlog.isDone());
            assertEquals("STALE_REVISION", rt.tryCurrent(p(12, 12, 12)).reason());

            // Extra internal pauses (e.g. save/load) nest and release without clearing the user pause.
            rt.pauseWorker(); // depth 3
            rt.resumeWorker(); // depth 2
            assertTrue(rt.isWorkerPaused());
            assertEquals(2, rt.workerPauseDepth());
            Thread.sleep(50L);
            assertEquals(0, rt.appliedRevision());
            assertFalse(backlog.isDone());

            // Explicit resync is a control command and is processed even while paused; it fences the
            // old queued batch (future fails explicitly, never hangs).
            long rev = rt.resync(roomEngine(), 8L, "policy-2", 3000);
            assertTrue(rev >= 1L, "resync must publish at/after the fence revision");
            assertEquals(StarbeamRuntime.Status.RUNNING, rt.status());
            assertTrue(rt.isWorkerPaused(), "explicit resync must not clear the user pause");
            assertEquals(2, rt.workerPauseDepth());
            futureFailure(backlog, "RESYNC_IN_PROGRESS");

            // New work submitted while paused is accepted but still not applied until every pause
            // depth is released.
            CompletableFuture<SealEngine.BatchResult> afterResync =
                    rt.submitChangesWithFuture(List.of(EngineChange.passable(14, 12, 12))).future;
            rt.resumeWorker(); // depth 1
            assertTrue(rt.isWorkerPaused());
            Thread.sleep(80L);
            assertFalse(afterResync.isDone(), "one outstanding pause must still freeze the worker");
            assertEquals(rev, rt.appliedRevision());

            rt.resumeWorker(); // depth 0
            assertFalse(rt.isWorkerPaused());
            SealEngine.BatchResult br = afterResync.get(2, TimeUnit.SECONDS);
            assertNotNull(br);
            SealQueryResult.Current cur = assertInstanceOf(SealQueryResult.Current.class,
                    rt.awaitCurrent(p(12, 12, 12), 8L, "policy-2", 3000));
            assertEquals("OPEN", cur.verdict());
            assertEquals(rev + 1, rt.acceptedRevision());
            assertEquals(rev + 1, rt.appliedRevision());
            assertTrue(rt.engine().map().isBarrier(p(10, 12, 12)), "old baseline room shell is still present");

            // An extra resume must not make the depth negative or pause a later operation.
            rt.resumeWorker();
            assertEquals(0, rt.workerPauseDepth());
            assertFalse(rt.isWorkerPaused());
        } finally {
            rt.close();
        }
    }

    @Test
    void queueOverflowAutoRecoversWithFallbackDeepCopyAndQueuedWork() throws Exception {
        StarbeamRuntime rt = roomRuntime(1);
        try {
            rt.pauseWorker();
            List<CompletableFuture<SealEngine.BatchResult>> fenced = new ArrayList<>();
            StarbeamRuntime.SubmitResult overloaded = overflowWhilePaused(rt, fenced);
            assertEquals(StarbeamRuntime.SubmitStatus.OVERLOADED, overloaded.status);
            assertEquals("QUEUE_FULL", overloaded.cause);
            assertEquals(1, rt.totalOverloads());
            assertEquals(StarbeamRuntime.Status.RESYNCING, rt.status(),
                    "the fence is observable immediately (auto rebuild is deferred while paused)");
            assertEquals(overloaded.revision, rt.acceptedRevision());
            assertEquals(0, rt.appliedRevision());
            assertEquals(0, rt.queueSize());
            assertNull(rt.recoveryWarning(), "no recovery has run yet");

            // Every queued/in-flight Apply future that was discarded must fail explicitly.
            assertFalse(fenced.isEmpty());
            for (CompletableFuture<SealEngine.BatchResult> f : fenced) {
                futureFailure(f, "QUEUE_FULL");
            }
            futureFailure(overloaded.future, "QUEUE_FULL");

            SealQueryResult pending = rt.tryCurrent(p(12, 12, 12));
            assertInstanceOf(SealQueryResult.Pending.class, pending);
            assertEquals("RESYNC_REQUIRED", pending.reason());
            assertEquals(0L, pending.observedRevision());
            assertEquals(overloaded.revision, pending.requiredRevision());

            // A task submitted while RESYNCING is accepted into the queue, after the future Resync.
            StarbeamRuntime.SubmitResult q1 = rt.submitChangesWithFuture(
                    List.of(EngineChange.passable(14, 12, 12)));
            assertEquals(StarbeamRuntime.SubmitStatus.ACCEPTED, q1.status);
            assertEquals(overloaded.revision + 1, q1.revision);
            assertEquals(1, rt.queueSize());
            assertEquals(StarbeamRuntime.Status.RESYNCING, rt.status());

            // Multiple overflow: filling the queue again during RESYNCING fences again. The queued
            // q1 is discarded with an explicit failure and the latest fence revision wins.
            StarbeamRuntime.SubmitResult duringOverflow = rt.submitChangesWithFuture(
                    List.of(EngineChange.passable(13, 12, 12)));
            assertEquals(StarbeamRuntime.SubmitStatus.OVERLOADED, duringOverflow.status);
            assertEquals("QUEUE_FULL_DURING_RESYNC", duringOverflow.cause);
            assertEquals(q1.revision + 1, duringOverflow.revision);
            assertEquals(2, rt.totalOverloads());
            assertEquals(0, rt.queueSize());
            futureFailure(q1.future, "QUEUE_FULL");
            futureFailure(duringOverflow.future, "QUEUE_FULL");
            assertEquals("RESYNC_REQUIRED", rt.tryCurrent(p(12, 12, 12)).reason());

            // Another task submitted during the still-pending rebuild is accepted at the new fence+1.
            StarbeamRuntime.SubmitResult q3 = rt.submitChangesWithFuture(
                    List.of(EngineChange.passable(14, 12, 12)));
            assertEquals(StarbeamRuntime.SubmitStatus.ACCEPTED, q3.status);
            assertEquals(duringOverflow.revision + 1, q3.revision);
            assertEquals(1, rt.queueSize());
            assertEquals(StarbeamRuntime.Status.RESYNCING, rt.status());

            // Resume: the automatic rebuild from the current map deep copy publishes at the latest
            // fence revision, then the queued task is applied.
            rt.resumeWorker();
            assertTrue(rt.awaitResynced(3000), "automatic recovery must reach RUNNING: " + rt.statsLine());
            assertEquals(StarbeamRuntime.Status.RUNNING, rt.status());
            assertEquals(8L, rt.epoch(), "fallback rebuild installs epoch+1");
            assertEquals(1, rt.totalAutoResyncs());
            assertEquals(1, rt.totalResyncs());
            assertEquals(0, rt.totalRecoveryFailures());
            String warning = rt.recoveryWarning();
            assertNotNull(warning, "fallback recovery must expose an explicit warning");
            assertTrue(warning.contains("AUTO_RESYNC_FALLBACK"), warning);
            assertTrue(warning.contains("deep copy"), warning);

            SealEngine.BatchResult q3Result = q3.future.get(3, TimeUnit.SECONDS);
            assertNotNull(q3Result);
            SealQueryResult.Current cur = assertInstanceOf(SealQueryResult.Current.class,
                    rt.awaitCurrent(p(12, 12, 12), 8L, "policy-1", 3000));
            assertEquals("OPEN", cur.verdict());
            assertFalse(rt.engine().map().isBarrier(p(14, 12, 12)), "the queued task was applied after resync");
            assertEquals(duringOverflow.revision, rt.appliedRevision() - 1);
            assertEquals(q3.revision, rt.acceptedRevision());
            assertEquals(q3.revision, rt.appliedRevision());
            assertEquals(0, rt.queueSize());
            assertTrue(rt.engine().aCount() > 0);

            // Old epoch no longer current; default query is current.
            assertEquals("EPOCH_MISMATCH", rt.tryCurrent(p(12, 12, 12), 7L, "policy-1").reason());
            assertInstanceOf(SealQueryResult.Current.class, rt.tryCurrent(p(11, 11, 11), 8L, "policy-1"));

            // Subsequent submissions work normally after automatic recovery.
            StarbeamRuntime.SubmitResult restore = rt.submitChangesAndWait(
                    List.of(EngineChange.barrier(14, 12, 12)), 3000);
            assertEquals(StarbeamRuntime.SubmitStatus.ACCEPTED, restore.status);
            SealQueryResult.Current sealed = assertInstanceOf(SealQueryResult.Current.class,
                    rt.awaitCurrent(p(12, 12, 12), 8L, "policy-1", 3000));
            assertEquals("SEALED", sealed.verdict());
            assertEquals(q3.revision + 1, rt.appliedRevision());
            assertEquals(q3.revision + 1, rt.acceptedRevision());
            assertNotNull(rt.recoveryWarning(), "warning remains queryable after recovery");
        } finally {
            rt.resumeWorker();
            rt.close();
        }
    }

    @Test
    void injectedRecoverySourceRebuildsAndQueuedTasksApplyOnlyAfterResync() throws Exception {
        CountDownLatch entered = new CountDownLatch(1);
        CountDownLatch release = new CountDownLatch(1);
        AtomicInteger builds = new AtomicInteger();
        StarbeamRuntime.RecoveryBaselineSource source = request -> {
            builds.incrementAndGet();
            entered.countDown();
            assertTrue(release.await(10, TimeUnit.SECONDS), "test latch released");
            // The rebuilt baseline reflects the world: the wall hole is OPEN.
            return new StarbeamRuntime.RecoveryBaseline(holedRoomEngine(), request.epoch() + 1L,
                    request.policyVersion(), null);
        };
        StarbeamRuntime rt = new StarbeamRuntime(roomEngine(), 7L, "policy-1", 2, 0L, source, 10_000L);
        try {
            rt.pauseWorker();
            List<CompletableFuture<SealEngine.BatchResult>> fenced = new ArrayList<>();
            StarbeamRuntime.SubmitResult overloaded = overflowWhilePaused(rt, fenced);
            assertEquals("QUEUE_FULL", overloaded.cause);
            for (CompletableFuture<SealEngine.BatchResult> f : fenced) {
                futureFailure(f, "QUEUE_FULL");
            }
            rt.resumeWorker();
            assertTrue(entered.await(3, TimeUnit.SECONDS), "recovery source must be invoked off the worker");
            assertEquals(StarbeamRuntime.Status.RESYNCING, rt.status());
            assertEquals(1, builds.get());

            // Queue tasks during the real rebuild window. They must wait for the Resync (applied
            // revision stays at the baseline) and only then run, in submission order.
            StarbeamRuntime.SubmitResult t1 = rt.submitChangesWithFuture(
                    List.of(EngineChange.barrier(14, 12, 12)));
            StarbeamRuntime.SubmitResult t2 = rt.submitChangesWithFuture(
                    List.of(EngineChange.barrier(12, 12, 12)));
            assertEquals(StarbeamRuntime.SubmitStatus.ACCEPTED, t1.status);
            assertEquals(StarbeamRuntime.SubmitStatus.ACCEPTED, t2.status);
            assertEquals(overloaded.revision + 1, t1.revision);
            assertEquals(overloaded.revision + 2, t2.revision);
            assertEquals(2, rt.queueSize());
            assertEquals(StarbeamRuntime.Status.RESYNCING, rt.status());
            assertEquals(0, rt.appliedRevision(), "queued tasks must not apply before the rebuild");
            assertFalse(t1.future.isDone());
            assertFalse(t2.future.isDone());
            assertEquals("RESYNC_REQUIRED", rt.tryCurrent(p(12, 12, 12)).reason());

            release.countDown();
            assertTrue(rt.awaitResynced(3000), "auto recovery must install the injected baseline: " + rt.statsLine());
            assertEquals(StarbeamRuntime.Status.RUNNING, rt.status());
            assertNull(rt.recoveryWarning(), "injected source without warning exposes none");
            assertEquals(1, rt.totalAutoResyncs());
            assertEquals(1, builds.get(), "one rebuild per fence");
            assertNotNull(t1.future.get(3, TimeUnit.SECONDS));
            assertNotNull(t2.future.get(3, TimeUnit.SECONDS));

            // Source baseline is open; t1 re-seals the wall, t2 places an interior barrier. Had the
            // tasks been applied to the old baseline before the resync, the hole would have been
            // restored by the rebuild and the final map would still be OPEN.
            SealQueryResult.Current after = assertInstanceOf(SealQueryResult.Current.class,
                    rt.awaitCurrent(p(11, 11, 11), 8L, "policy-1", 3000));
            assertEquals("SEALED", after.verdict());
            assertTrue(rt.engine().map().isBarrier(p(14, 12, 12)));
            assertTrue(rt.engine().map().isBarrier(p(12, 12, 12)));
            assertEquals(t2.revision, rt.acceptedRevision());
            assertEquals(t2.revision, rt.appliedRevision());
            assertEquals(0, rt.queueSize());
            assertEquals(8L, rt.epoch());
            assertEquals(1, rt.totalResyncs());
            assertEquals(0, rt.totalRecoveryFailures());
        } finally {
            release.countDown();
            rt.close();
        }
    }

    @Test
    void queueFullDuringResyncFencesAgainAndInFlightRebuildPublishesAtNewFence() throws Exception {
        CountDownLatch entered = new CountDownLatch(1);
        CountDownLatch release = new CountDownLatch(1);
        AtomicInteger builds = new AtomicInteger();
        StarbeamRuntime.RecoveryBaselineSource source = request -> {
            builds.incrementAndGet();
            entered.countDown();
            assertTrue(release.await(10, TimeUnit.SECONDS), "test latch released");
            return new StarbeamRuntime.RecoveryBaseline(holedRoomEngine(), request.epoch() + 1L,
                    request.policyVersion(), null);
        };
        StarbeamRuntime rt = new StarbeamRuntime(roomEngine(), 7L, "policy-1", 1, 0L, source, 10_000L);
        try {
            rt.pauseWorker();
            List<CompletableFuture<SealEngine.BatchResult>> fenced = new ArrayList<>();
            StarbeamRuntime.SubmitResult firstFence = overflowWhilePaused(rt, fenced);
            for (CompletableFuture<SealEngine.BatchResult> f : fenced) {
                futureFailure(f, "QUEUE_FULL");
            }
            rt.resumeWorker();
            assertTrue(entered.await(3, TimeUnit.SECONDS), "rebuild started");
            assertEquals(StarbeamRuntime.Status.RESYNCING, rt.status());

            StarbeamRuntime.SubmitResult q1 = rt.submitChangesWithFuture(
                    List.of(EngineChange.barrier(14, 12, 12)));
            assertEquals(StarbeamRuntime.SubmitStatus.ACCEPTED, q1.status);
            assertEquals(1, rt.queueSize());
            assertEquals(firstFence.revision + 1, q1.revision);

            StarbeamRuntime.SubmitResult secondFence = rt.submitChangesWithFuture(
                    List.of(EngineChange.barrier(12, 12, 12)));
            assertEquals(StarbeamRuntime.SubmitStatus.OVERLOADED, secondFence.status);
            assertEquals("QUEUE_FULL_DURING_RESYNC", secondFence.cause);
            assertEquals(q1.revision + 1, secondFence.revision);
            assertEquals(2, rt.totalOverloads());
            assertEquals(0, rt.queueSize());
            assertEquals(StarbeamRuntime.Status.RESYNCING, rt.status());
            futureFailure(q1.future, "QUEUE_FULL");
            futureFailure(secondFence.future, "QUEUE_FULL");
            assertEquals(1, builds.get(), "the in-flight rebuild continues; no retry storm");

            StarbeamRuntime.SubmitResult q3 = rt.submitChangesWithFuture(
                    List.of(EngineChange.barrier(14, 12, 12)));
            assertEquals(StarbeamRuntime.SubmitStatus.ACCEPTED, q3.status);
            assertEquals(secondFence.revision + 1, q3.revision);
            assertEquals(1, rt.queueSize());
            assertEquals("RESYNC_REQUIRED", rt.tryCurrent(p(12, 12, 12)).reason());

            release.countDown();
            assertTrue(rt.awaitResynced(3000), "auto recovery must recover after repeated fencing: " + rt.statsLine());
            assertNotNull(q3.future.get(3, TimeUnit.SECONDS));
            SealQueryResult.Current cur = assertInstanceOf(SealQueryResult.Current.class,
                    rt.awaitCurrent(p(11, 11, 11), 8L, "policy-1", 3000));
            assertEquals("SEALED", cur.verdict());
            // The rebuild publishes at the newest fence revision (the second fence), then q3 applies.
            assertEquals(secondFence.revision + 1, rt.appliedRevision());
            assertEquals(q3.revision, rt.appliedRevision());
            assertEquals(q3.revision, rt.acceptedRevision());
            assertEquals(1, rt.totalAutoResyncs());
            assertEquals(1, rt.totalResyncs());
            assertEquals(1, builds.get());
            assertEquals(0, rt.totalRecoveryFailures());
        } finally {
            release.countDown();
            rt.close();
        }
    }

    @Test
    void autoRecoveryFailureMarksFailedFailsQueuedFuturesAndNeverRetries() throws Exception {
        AtomicInteger builds = new AtomicInteger();
        StarbeamRuntime.RecoveryBaselineSource source = request -> {
            builds.incrementAndGet();
            throw new IllegalStateException("boom-recovery");
        };
        StarbeamRuntime rt = new StarbeamRuntime(roomEngine(), 7L, "policy-1", 1, 0L, source, 5000L);
        try {
            rt.pauseWorker();
            List<CompletableFuture<SealEngine.BatchResult>> fenced = new ArrayList<>();
            StarbeamRuntime.SubmitResult overloaded = overflowWhilePaused(rt, fenced);
            for (CompletableFuture<SealEngine.BatchResult> f : fenced) {
                futureFailure(f, "QUEUE_FULL");
            }
            rt.resumeWorker();
            waitUntil("automatic recovery FAILED state", 4000, () -> rt.status() == StarbeamRuntime.Status.FAILED);
            assertEquals(1, builds.get());
            assertEquals(1, rt.totalRecoveryFailures());
            assertEquals(0, rt.totalAutoResyncs());
            assertNotNull(rt.lastFailure());
            assertTrue(rt.lastFailure().startsWith("AUTO_RESYNC_FAILED:"), rt.lastFailure());
            assertTrue(rt.lastFailure().contains("boom-recovery"), rt.lastFailure());
            assertEquals("ENGINE_FAILED", rt.tryCurrent(p(12, 12, 12)).reason());
            assertEquals(StarbeamRuntime.SubmitStatus.REJECTED,
                    rt.submitChanges(List.of(EngineChange.barrier(1, 1, 1))).status);

            // No infinite retry: after a quiet period the failure is still terminal and the source
            // was invoked exactly once.
            Thread.sleep(200L);
            assertEquals(StarbeamRuntime.Status.FAILED, rt.status());
            assertEquals(1, builds.get(), "failed automatic recovery must not retry");
            assertEquals(1, rt.totalRecoveryFailures());

            // Explicit resync remains the manual fallback and recovers a FAILED runtime.
            long rev = rt.resync(roomEngine(), 9L, "policy-2", 3000);
            assertTrue(rev >= overloaded.revision, "manual recovery publishes at/after the fence");
            assertEquals(StarbeamRuntime.Status.RUNNING, rt.status());
            assertNull(rt.lastFailure());
            SealQueryResult.Current cur = assertInstanceOf(SealQueryResult.Current.class,
                    rt.tryCurrent(p(12, 12, 12), 9L, "policy-2"));
            assertEquals("SEALED", cur.verdict());
            assertEquals(rev, rt.appliedRevision());
            assertEquals(rev, rt.acceptedRevision());
            StarbeamRuntime.SubmitResult ok = rt.submitChangesAndWait(
                    List.of(EngineChange.passable(14, 12, 12)), 3000);
            assertEquals(StarbeamRuntime.SubmitStatus.ACCEPTED, ok.status);
            assertEquals("OPEN", assertInstanceOf(SealQueryResult.Current.class,
                    rt.awaitCurrent(p(12, 12, 12), 9L, "policy-2", 3000)).verdict());
        } finally {
            rt.close();
        }
    }

    @Test
    void autoRecoveryTimeoutMarksFailedFailsQueuedFuturesAndNeverRetries() throws Exception {
        CountDownLatch release = new CountDownLatch(1);
        AtomicInteger builds = new AtomicInteger();
        StarbeamRuntime.RecoveryBaselineSource source = request -> {
            builds.incrementAndGet();
            release.await(10, TimeUnit.SECONDS);
            return new StarbeamRuntime.RecoveryBaseline(roomEngine(), request.epoch() + 1L,
                    request.policyVersion(), null);
        };
        StarbeamRuntime rt = new StarbeamRuntime(roomEngine(), 7L, "policy-1", 1, 0L, source, 80L);
        try {
            rt.pauseWorker();
            List<CompletableFuture<SealEngine.BatchResult>> fenced = new ArrayList<>();
            overflowWhilePaused(rt, fenced);
            for (CompletableFuture<SealEngine.BatchResult> f : fenced) {
                futureFailure(f, "QUEUE_FULL");
            }
            rt.resumeWorker();

            // A task accepted while RESYNCING must fail explicitly when the rebuild times out.
            waitUntil("recovery build started", 2000, () -> builds.get() == 1);
            StarbeamRuntime.SubmitResult queued;
            // Submit during RESYNCING while the slow source is running; retry briefly in case the
            // build already timed out before the submit landed.
            CompletableFuture<SealEngine.BatchResult> queuedFuture = null;
            long submitDeadline = System.nanoTime() + 500_000_000L;
            while (System.nanoTime() < submitDeadline && rt.status() == StarbeamRuntime.Status.RESYNCING) {
                queued = rt.submitChangesWithFuture(List.of(EngineChange.barrier(14, 12, 12)));
                if (queued.status == StarbeamRuntime.SubmitStatus.ACCEPTED) {
                    queuedFuture = queued.future;
                    break;
                }
                Thread.sleep(2L);
            }

            waitUntil("automatic recovery timeout -> FAILED", 4000,
                    () -> rt.status() == StarbeamRuntime.Status.FAILED);
            assertNotNull(rt.lastFailure());
            assertTrue(rt.lastFailure().startsWith("AUTO_RESYNC_TIMEOUT:"), rt.lastFailure());
            assertEquals(1, rt.totalRecoveryFailures());
            assertEquals(0, rt.totalAutoResyncs());
            assertEquals(1, builds.get());
            assertEquals("ENGINE_FAILED", rt.tryCurrent(p(12, 12, 12)).reason());
            if (queuedFuture != null) {
                futureFailure(queuedFuture, "AUTO_RESYNC_TIMEOUT");
            }

            Thread.sleep(200L);
            assertEquals(StarbeamRuntime.Status.FAILED, rt.status(), "timeout must not retry automatically");
            assertEquals(1, builds.get());
            assertEquals(1, rt.totalRecoveryFailures());

            // Manual recovery still works and publishes a fresh baseline.
            long rev = rt.resync(roomEngine(), 9L, "policy-1", 3000);
            assertTrue(rev >= 0L);
            assertEquals(StarbeamRuntime.Status.RUNNING, rt.status());
            assertNotNull(assertInstanceOf(SealQueryResult.Current.class,
                    rt.tryCurrent(p(12, 12, 12), 9L, "policy-1")));
            assertTrue(rt.submitChangesAndWait(List.of(EngineChange.passable(14, 12, 12)), 3000).status
                    == StarbeamRuntime.SubmitStatus.ACCEPTED);
            assertEquals("OPEN", assertInstanceOf(SealQueryResult.Current.class,
                    rt.awaitCurrent(p(12, 12, 12), 9L, "policy-1", 3000)).verdict());
        } finally {
            release.countDown();
            rt.close();
        }
    }

    @Test
    void overflowWhileRunningAutoRecoversAndFencesTheInFlightBatch() throws Exception {
        AtomicInteger builds = new AtomicInteger();
        StarbeamRuntime.RecoveryBaselineSource source = request -> {
            builds.incrementAndGet();
            return new StarbeamRuntime.RecoveryBaseline(roomEngine(), request.epoch() + 1L,
                    request.policyVersion(), null);
        };
        StarbeamRuntime rt = new StarbeamRuntime(roomEngine(), 7L, "policy-1", 1, 0L, source, 5000L);
        try {
            SealEngine oldEngine = rt.engine();
            CompletableFuture<SealEngine.BatchResult> first;
            CompletableFuture<SealEngine.BatchResult> second;
            CompletableFuture<SealEngine.BatchResult> third;
            // Deterministic "running" overflow: hold the engine monitor so the worker (not paused)
            // has taken the first Apply and blocks inside the engine, then fill the single slot.
            synchronized (oldEngine) {
                StarbeamRuntime.SubmitResult s1 = rt.submitChangesWithFuture(
                        List.of(EngineChange.passable(14, 12, 12)));
                assertEquals(StarbeamRuntime.SubmitStatus.ACCEPTED, s1.status);
                first = s1.future;
                waitUntil("worker took the first Apply and is blocked on the engine monitor", 2000,
                        () -> rt.queueSize() == 0 && rt.acceptedRevision() == 1L);
                Thread.sleep(30L);
                assertFalse(rt.isWorkerPaused());
                StarbeamRuntime.SubmitResult s2 = rt.submitChangesWithFuture(
                        List.of(EngineChange.passable(13, 12, 12)));
                assertEquals(StarbeamRuntime.SubmitStatus.ACCEPTED, s2.status);
                second = s2.future;
                StarbeamRuntime.SubmitResult s3 = rt.submitChangesWithFuture(
                        List.of(EngineChange.passable(12, 12, 12)));
                assertEquals(StarbeamRuntime.SubmitStatus.OVERLOADED, s3.status);
                assertEquals("QUEUE_FULL", s3.cause);
                third = s3.future;
                assertEquals(StarbeamRuntime.Status.RESYNCING, rt.status());
                assertEquals(1, rt.totalOverloads());
                assertEquals(0, rt.appliedRevision());
                assertEquals("RESYNC_REQUIRED", rt.tryCurrent(p(12, 12, 12)).reason());
                futureFailure(second, "QUEUE_FULL");
                futureFailure(third, "QUEUE_FULL");
            }

            waitUntil("automatic recovery from running overflow", 4000,
                    () -> rt.status() == StarbeamRuntime.Status.RUNNING);
            // The in-flight batch was applied to the old engine but fenced: its future must fail and
            // the recovery baseline is the fresh source engine, not the mutated old one.
            futureFailure(first, "QUEUE_FULL");
            assertTrue(rt.awaitResynced(3000));
            assertEquals(1, builds.get());
            assertEquals(1, rt.totalAutoResyncs());
            assertNotSame(oldEngine, rt.engine());
            assertTrue(rt.engine().map().isBarrier(p(14, 12, 12)), "fenced first batch must not leak into the new baseline");
            SealQueryResult.Current cur = assertInstanceOf(SealQueryResult.Current.class,
                    rt.tryCurrent(p(12, 12, 12), 8L, "policy-1"));
            assertEquals("SEALED", cur.verdict());
            assertEquals(3L, rt.appliedRevision(), "the fence revision is published");
            assertEquals(3L, rt.acceptedRevision());

            StarbeamRuntime.SubmitResult ok = rt.submitChangesAndWait(
                    List.of(EngineChange.passable(14, 12, 12)), 3000);
            assertEquals(StarbeamRuntime.SubmitStatus.ACCEPTED, ok.status);
            assertEquals("OPEN", assertInstanceOf(SealQueryResult.Current.class,
                    rt.awaitCurrent(p(12, 12, 12), 8L, "policy-1", 3000)).verdict());
            assertEquals(4L, rt.appliedRevision());
        } finally {
            rt.close();
        }
    }

    @Test
    void explicitResyncSupersedesInFlightAutoRecoveryWithoutDeadlock() throws Exception {
        CountDownLatch entered = new CountDownLatch(1);
        CountDownLatch release = new CountDownLatch(1);
        AtomicInteger builds = new AtomicInteger();
        StarbeamRuntime.RecoveryBaselineSource source = request -> {
            builds.incrementAndGet();
            entered.countDown();
            release.await(10, TimeUnit.SECONDS);
            return new StarbeamRuntime.RecoveryBaseline(holedRoomEngine(), request.epoch() + 1L,
                    request.policyVersion(), null);
        };
        StarbeamRuntime rt = new StarbeamRuntime(roomEngine(), 7L, "policy-1", 1, 0L, source, 10_000L);
        try {
            rt.pauseWorker();
            List<CompletableFuture<SealEngine.BatchResult>> fenced = new ArrayList<>();
            StarbeamRuntime.SubmitResult overloaded = overflowWhilePaused(rt, fenced);
            rt.resumeWorker();
            assertTrue(entered.await(3, TimeUnit.SECONDS), "automatic rebuild started");
            assertEquals(StarbeamRuntime.Status.RESYNCING, rt.status());

            // Explicit resync must not wait for the slow automatic build (no deadlock); it
            // supersedes it and installs its own replacement baseline.
            SealEngine replacement = roomEngine();
            long rev = rt.resync(replacement, 9L, "policy-2", 3000);
            assertTrue(rev >= overloaded.revision, "explicit resync publishes at/after the fence");
            assertEquals(StarbeamRuntime.Status.RUNNING, rt.status());
            assertEquals(9L, rt.epoch());
            assertEquals("policy-2", rt.policyVersion());
            assertSame(replacement, rt.engine());
            assertNull(rt.recoveryWarning());
            SealQueryResult.Current cur = assertInstanceOf(SealQueryResult.Current.class,
                    rt.tryCurrent(p(12, 12, 12), 9L, "policy-2"));
            assertEquals("SEALED", cur.verdict());
            assertEquals(0, rt.totalAutoResyncs());
            assertEquals(1, rt.totalResyncs());
            assertEquals(1, builds.get());

            // Releasing the stale automatic build must not overwrite the explicit baseline.
            release.countDown();
            Thread.sleep(150L);
            assertEquals(StarbeamRuntime.Status.RUNNING, rt.status());
            assertSame(replacement, rt.engine());
            assertEquals(9L, rt.epoch());
            assertEquals("SEALED", assertInstanceOf(SealQueryResult.Current.class,
                    rt.tryCurrent(p(12, 12, 12), 9L, "policy-2")).verdict());
            assertEquals(0, rt.totalAutoResyncs(), "superseded automatic result must be ignored");
            assertEquals(0, rt.totalRecoveryFailures());
        } finally {
            release.countDown();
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
