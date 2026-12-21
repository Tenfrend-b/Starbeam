package dev.starbeam.bridge;

import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Regression tests for the live 1.1 hang: Paper's scheduler executes a 0-delay task queued from
 * inside a running scheduler task in the SAME tick heartbeat, so a deferred flush that re-queued
 * itself with {@code runTask} recursed without bound on a paused worker
 * ({@code pending=1 deferredTicks=52820} in under a second). The policy must never return
 * {@link FlushPolicy.Kind#IMMEDIATE} for a flush-internal retry: only {@code runTaskLater} with a
 * delay of at least one tick is allowed there.
 */
class FlushPolicyTest {

    @Test
    void retryFromInsideFlushIsAlwaysDelayedAtLeastOneTick() {
        FlushPolicy p = new FlushPolicy();
        int[] expected = {1, 2, 5, 10, 10, 10};
        for (int i = 0; i < expected.length; i++) {
            p.onFlushStart(); // the retry task is now running
            FlushPolicy.Action a = p.onRetryNeeded();
            assertEquals(FlushPolicy.Kind.DELAYED, a.kind(), "retry #" + i + " must be delayed, never a 0-delay runTask");
            assertEquals(expected[i], a.delayTicks(), "backoff sequence");
            assertTrue(a.delayTicks() >= 1, "flush-internal retry must wait at least one tick");
            assertTrue(p.isScheduled());
            assertEquals(a.delayTicks(), p.scheduledDelayTicks());
        }
    }

    @Test
    void retryIsNeverDoubleScheduled() {
        FlushPolicy p = new FlushPolicy();
        p.onFlushStart();
        FlushPolicy.Action first = p.onRetryNeeded();
        assertEquals(FlushPolicy.Kind.DELAYED, first.kind());
        // A second call without the scheduled task having started must not queue a duplicate task.
        FlushPolicy.Action second = p.onRetryNeeded();
        assertEquals(FlushPolicy.Kind.NONE, second.kind());
        assertEquals(first.delayTicks(), p.scheduledDelayTicks());
    }

    @Test
    void externalWorkSchedulesImmediateOnceAndDeduplicates() {
        FlushPolicy p = new FlushPolicy();
        FlushPolicy.Action a1 = p.onWork();
        assertEquals(FlushPolicy.Kind.IMMEDIATE, a1.kind());
        assertEquals(0, a1.delayTicks());
        assertTrue(p.isScheduled());
        assertEquals(0, p.scheduledDelayTicks());

        // More events in the same tick merge into pending: no second task.
        FlushPolicy.Action a2 = p.onWork();
        assertEquals(FlushPolicy.Kind.NONE, a2.kind());
        assertEquals(0, p.scheduledDelayTicks());
    }

    @Test
    void newWorkExpeditesDelayedRetryAndResetsBackoff() {
        FlushPolicy p = new FlushPolicy();
        // Build up the backoff: retry 1, then retry 2 -> a 2-tick delayed task is waiting.
        p.onFlushStart();
        assertEquals(1, p.onRetryNeeded().delayTicks());
        p.onFlushStart();
        FlushPolicy.Action delayed = p.onRetryNeeded();
        assertEquals(2, delayed.delayTicks());
        assertEquals(2, p.scheduledDelayTicks());

        // New event/wake-up while the delayed retry waits: expedite to next tick.
        FlushPolicy.Action work = p.onWork();
        assertEquals(FlushPolicy.Kind.IMMEDIATE, work.kind());
        assertEquals(0, p.scheduledDelayTicks());
        // Further events in the same tick do not duplicate the task.
        assertEquals(FlushPolicy.Kind.NONE, p.onWork().kind());

        // Backoff was reset: the next retry after this flush is a 1-tick delay again.
        p.onFlushStart();
        assertEquals(1, p.onRetryNeeded().delayTicks());
    }

    @Test
    void drainingPendingResetsBackoff() {
        FlushPolicy p = new FlushPolicy();
        p.onFlushStart();
        assertEquals(1, p.onRetryNeeded().delayTicks());
        p.onFlushStart();
        assertEquals(2, p.onRetryNeeded().delayTicks());

        p.onFlushStart(); // flush runs and empties pending
        p.onDrained();
        assertFalse(p.isScheduled());

        // No-backlog path: next work is immediate, and a later busy episode starts at 1 tick.
        assertEquals(FlushPolicy.Kind.IMMEDIATE, p.onWork().kind());
        p.onFlushStart();
        assertEquals(1, p.onRetryNeeded().delayTicks());
    }

    @Test
    void scheduleFailureClearsQueuedStateSoTheNextEventCanScheduleAgain() {
        FlushPolicy p = new FlushPolicy();
        assertEquals(FlushPolicy.Kind.IMMEDIATE, p.onWork().kind());
        p.onScheduleFailed(); // e.g. plugin disabling / scheduler rejected the task
        assertFalse(p.isScheduled());
        assertEquals(-1, p.scheduledDelayTicks());
        assertEquals(FlushPolicy.Kind.IMMEDIATE, p.onWork().kind());
    }

    /**
     * Simulates a paused/backlogged worker over 200 ticks (10 s at 20 TPS). The old bug produced
     * tens of thousands of flushes in under a second (same-tick recursion); the fixed policy must
     * wake only a few times per second: due ticks 1, 2, 4, 9, 19, 29, ... (gaps 1,2,5,10,10,...).
     */
    @Test
    void pausedWorkerIsPolledWithBackoffInsteadOfBusyLooping() {
        FlushPolicy p = new FlushPolicy();
        List<Integer> flushTicks = new ArrayList<>();
        List<Integer> retryDelays = new ArrayList<>();

        assertEquals(FlushPolicy.Kind.IMMEDIATE, p.onWork().kind());
        int dueTick = 1; // runTask from an event handler runs on the next tick
        int lastTick = 0;
        for (int tick = 1; tick <= 200; tick++) {
            if (tick != dueTick) {
                continue;
            }
            flushTicks.add(tick);
            assertTrue(tick > lastTick, "at most one flush per tick");
            lastTick = tick;
            p.onFlushStart();
            // Worker still paused/backlogged: the flush defers and asks for a retry.
            FlushPolicy.Action retry = p.onRetryNeeded();
            assertEquals(FlushPolicy.Kind.DELAYED, retry.kind());
            assertTrue(retry.delayTicks() >= 1);
            retryDelays.add(retry.delayTicks());
            dueTick = tick + retry.delayTicks();
        }

        // Exact schedule for the backoff: flushes at 1,2,4,9 then every 10 ticks.
        assertEquals(List.of(1, 2, 4, 9, 19, 29, 39), flushTicks.subList(0, 7));
        assertEquals(List.of(1, 2, 5, 10, 10, 10), retryDelays.subList(0, 6));
        assertTrue(flushTicks.size() >= 15 && flushTicks.size() <= 30,
                "a paused worker must cause a handful of wake-ups per 10s, not per-tick polling: " + flushTicks.size());
        for (int i = 1; i < flushTicks.size(); i++) {
            int gap = flushTicks.get(i) - flushTicks.get(i - 1);
            assertNotEquals(0, gap, "two flushes must never run in the same tick");
            assertTrue(gap >= 1);
        }
        // Never enough flushes to look like a same-tick loop: at most one per tick over 200 ticks.
        assertTrue(flushTicks.size() < 50, "wake count must stay far below one-per-tick: " + flushTicks.size());
    }
}
