package dev.starbeam.bridge;

import org.junit.jupiter.api.Test;

import java.util.Arrays;
import java.util.HashSet;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Pure-Java tests for the 1.1 event-bridge pending ledger: merge, no-drop retry, rejection,
 * discard-on-unloaded, and the soft window metrics.
 */
class SyncCoalescerTest {
    private static final long MS = 1_000_000L;

    private static Set<Long> keys(long... ks) {
        Set<Long> s = new HashSet<>();
        for (long k : ks) {
            s.add(k);
        }
        return s;
    }

    @Test
    void normalPathRemovesOnlyAttemptedKeysAndDoesNotCountAsCoalesced() {
        SyncCoalescer c = new SyncCoalescer(250 * MS);
        assertTrue(c.enqueue(10L, 0));
        assertTrue(c.enqueue(20L, 0));
        assertFalse(c.enqueue(10L, 1 * MS)); // duplicate while pending
        assertEquals(2, c.pendingSize());
        assertEquals(1, c.duplicateEnqueues());

        long[] attempted = c.snapshot();
        assertEquals(2, attempted.length);
        SyncCoalescer.AttemptResult r = c.completeAttempt(attempted, Set.of(), 0, 0, 5 * MS);
        assertFalse(r.retryNeeded);
        assertFalse(r.windowJustExpired);
        assertTrue(r.episodeFinished);
        assertEquals(0, c.pendingSize());
        assertEquals(1, c.flushes());
        assertEquals(0, c.coalescedSubmits());
        assertEquals(0, c.deferredTicks());
        assertEquals(0, c.slowEpisodes());
        assertEquals(0, c.retriedKeys());
        assertEquals(0, c.discardedKeys());
    }

    @Test
    void backlogKeepsPositionsMergesNewEventsAndSubmitsOneFinalDiff() {
        SyncCoalescer c = new SyncCoalescer(250 * MS);
        c.enqueue(1L, 0);
        c.enqueue(2L, 0);

        // Flush 1: region is busy -> key 1 stays pending, key 2 confirmed.
        long[] a1 = c.snapshot();
        SyncCoalescer.AttemptResult r1 = c.completeAttempt(a1, keys(1L), 0, 0, 50 * MS);
        assertTrue(r1.retryNeeded);
        assertFalse(r1.episodeFinished);
        assertEquals(1, c.pendingSize());
        assertEquals(1, c.deferredTicks());
        assertEquals(1, c.flushes());

        // New events arrive while deferred: same key merges (duplicate), new key joins.
        assertFalse(c.enqueue(1L, 60 * MS));
        assertTrue(c.enqueue(3L, 60 * MS));
        assertEquals(2, c.pendingSize());
        assertEquals(1, c.duplicateEnqueues());
        assertEquals(3, c.enqueuedKeys());

        // Flush 2 (region now quiescent): final diff covers {1,3} and is accepted.
        long[] a2 = c.snapshot();
        Arrays.sort(a2);
        assertEquals(1L, a2[0]);
        assertEquals(3L, a2[1]);
        SyncCoalescer.AttemptResult r2 = c.completeAttempt(a2, Set.of(), 0, 0, 100 * MS);
        assertFalse(r2.retryNeeded);
        assertTrue(r2.episodeFinished);
        assertEquals(0, c.pendingSize());
        assertEquals(2, c.flushes());
        assertEquals(1, c.coalescedSubmits());
        assertEquals(100 * MS, c.maxDeferNanos());
        assertEquals(100 * MS, c.totalDeferNanos());
    }

    @Test
    void rejectedSubmissionKeepsEveryToggledPositionForRetry() {
        SyncCoalescer c = new SyncCoalescer(250 * MS);
        c.enqueue(7L, 0);
        c.enqueue(8L, 0);
        long[] a1 = c.snapshot();
        SyncCoalescer.AttemptResult r1 = c.completeAttempt(a1, keys(7L, 8L), 2, 0, 10 * MS);
        assertTrue(r1.retryNeeded);
        assertEquals(2, c.pendingSize());
        assertEquals(1, c.rejectedAttempts());
        assertEquals(2, c.retriedKeys());
        assertEquals(1, c.deferredTicks());

        long[] a2 = c.snapshot();
        SyncCoalescer.AttemptResult r2 = c.completeAttempt(a2, Set.of(), 0, 0, 20 * MS);
        assertFalse(r2.retryNeeded);
        assertEquals(0, c.pendingSize());
        assertEquals(1, c.coalescedSubmits());
        assertEquals(1, c.rejectedAttempts());
    }

    @Test
    void keyEnqueuedAfterSnapshotSurvivesTheAttempt() {
        SyncCoalescer c = new SyncCoalescer(250 * MS);
        c.enqueue(100L, 0);
        long[] attempted = c.snapshot();
        // Defensive: a key added after the snapshot must never be removed by the older attempt.
        assertTrue(c.enqueue(200L, 1 * MS));
        SyncCoalescer.AttemptResult r = c.completeAttempt(attempted, Set.of(), 0, 0, 2 * MS);
        assertTrue(r.retryNeeded);
        assertEquals(1, c.pendingSize());
        long[] next = c.snapshot();
        assertEquals(200L, next[0]);
        SyncCoalescer.AttemptResult r2 = c.completeAttempt(next, Set.of(), 0, 0, 3 * MS);
        assertFalse(r2.retryNeeded);
        assertTrue(r2.episodeFinished);
        assertEquals(1, c.coalescedSubmits());
    }

    @Test
    void idleDeferralKeepsPendingAndReportsWindowOnlyOncePerEpisode() {
        SyncCoalescer c = new SyncCoalescer(250 * MS);
        assertFalse(c.deferIdleTick(10 * MS)); // nothing pending -> no-op
        assertEquals(0, c.deferredTicks());

        c.enqueue(5L, 100 * MS);
        assertFalse(c.deferIdleTick(150 * MS)); // 50ms into the episode
        assertTrue(c.deferIdleTick(350 * MS));  // 250ms -> window exceeded, first time
        assertFalse(c.deferIdleTick(400 * MS)); // still deferred, no duplicate report
        assertEquals(3, c.deferredTicks());
        assertEquals(1, c.slowEpisodes());
        assertEquals(1, c.pendingSize());
        assertEquals(0, c.flushes()); // no diff was attempted while all regions were busy

        long[] attempted = c.snapshot();
        SyncCoalescer.AttemptResult r = c.completeAttempt(attempted, Set.of(), 0, 0, 500 * MS);
        assertFalse(r.retryNeeded);
        assertTrue(r.episodeFinished);
        assertEquals(1, c.coalescedSubmits());
        assertEquals(400 * MS, c.maxDeferNanos());
        assertEquals(1, c.slowEpisodes());
    }

    @Test
    void windowZeroDisablesSlowEpisodeReporting() {
        SyncCoalescer c = new SyncCoalescer(0);
        c.enqueue(1L, 0);
        assertFalse(c.deferIdleTick(1_000 * MS));
        assertFalse(c.deferIdleTick(2_000 * MS));
        assertEquals(0, c.slowEpisodes());
        assertEquals(2, c.deferredTicks());
    }

    @Test
    void discardOnlyHappensForUnloadedOrTerminallyFailedRegions() {
        SyncCoalescer c = new SyncCoalescer(250 * MS);
        c.enqueue(11L, 0);
        c.enqueue(12L, 0);
        c.deferIdleTick(10 * MS);
        assertEquals(2, c.discardPending());
        assertEquals(0, c.pendingSize());
        assertEquals(2, c.discardedKeys());
        assertEquals(0, c.coalescedSubmits());
        assertEquals(0, c.slowEpisodes());

        // A fresh episode starts cleanly after the discard.
        c.enqueue(13L, 200 * MS);
        long[] attempted = c.snapshot();
        SyncCoalescer.AttemptResult r = c.completeAttempt(attempted, Set.of(), 0, 2, 250 * MS);
        assertFalse(r.retryNeeded);
        assertTrue(r.episodeFinished);
        // The 'discarded' parameter counts positions in unloaded regions reported by the split.
        assertEquals(4, c.discardedKeys());
        assertEquals(0, c.coalescedSubmits()); // no deferral in this episode
    }

    @Test
    void discardedUnloadedPositionsDoNotExtendTheEpisode() {
        SyncCoalescer c = new SyncCoalescer(250 * MS);
        c.enqueue(1L, 0);
        c.enqueue(2L, 0);
        long[] attempted = c.snapshot();
        // key 2 belongs to an unloaded region (discarded); key 1 accepted.
        SyncCoalescer.AttemptResult r = c.completeAttempt(attempted, Set.of(), 0, 1, 30 * MS);
        assertFalse(r.retryNeeded);
        assertTrue(r.episodeFinished);
        assertEquals(0, c.pendingSize());
        assertEquals(1, c.discardedKeys());
        assertEquals(0, c.coalescedSubmits());
    }

    @Test
    void statsLineReportsPendingAndCounters() {
        SyncCoalescer c = new SyncCoalescer(250 * MS);
        c.enqueue(1L, 0);
        String s = c.statsLine();
        assertTrue(s.contains("windowMs=250"));
        assertTrue(s.contains("pending=1"));
        assertTrue(s.contains("peakPending=1"));
        assertTrue(s.contains("enqueued=1"));
        assertTrue(s.contains("coalescedSubmits=0"));
    }

    @Test
    void noKeyIsEverLostOrInventedAcrossManyPartialAttempts() {
        SyncCoalescer c = new SyncCoalescer(250 * MS);
        Set<Long> enqueued = new HashSet<>();
        Set<Long> confirmed = new HashSet<>();
        long now = 0;
        long nextKey = 1;

        for (int tick = 0; tick < 40; tick++) {
            now += 5 * MS;
            // Each tick produces five new world positions plus re-reports of some older ones.
            for (int i = 0; i < 5; i++) {
                long k = nextKey++;
                enqueued.add(k);
                c.enqueue(k, now);
            }
            long[] stillPending = c.snapshot();
            for (int i = 0; i < stillPending.length; i += 3) {
                c.enqueue(stillPending[i], now); // duplicate while pending: must merge, never duplicate
            }
            assertEquals(enqueued, union(confirmed, keySet(c.snapshot())),
                    "every enqueued key must be either confirmed or still pending at tick " + tick);

            long[] attempted = c.snapshot();
            Set<Long> retry = new HashSet<>();
            // Simulate busy regions on the first ticks, then a draining phase, then a final accept.
            boolean busy = tick < 20 || (tick < 34 && tick % 2 == 0);
            if (busy) {
                for (long k : attempted) {
                    if ((k % 4) == 0 || tick < 20) {
                        retry.add(k);
                    }
                }
            }
            SyncCoalescer.AttemptResult r = c.completeAttempt(attempted, retry, 0, 0, now);
            for (long k : attempted) {
                if (!retry.contains(k)) {
                    confirmed.add(k);
                }
            }
            Set<Long> pendingAfter = keySet(c.snapshot());
            assertEquals(enqueued, union(confirmed, pendingAfter),
                    "no key may be dropped or invented after attempt at tick " + tick);
            assertTrue(disjoint(confirmed, pendingAfter), "a confirmed key must not stay pending");
            assertTrue(retry.containsAll(pendingAfter), "pending keys after attempt are exactly the retried ones");
            assertEquals(!pendingAfter.isEmpty(), r.retryNeeded);
            if (pendingAfter.isEmpty()) {
                assertTrue(r.episodeFinished);
            }
        }
        // After the drain every key was accepted exactly once and pending is empty.
        assertEquals(enqueued, confirmed);
        assertEquals(0, c.pendingSize());
        assertTrue(c.coalescedSubmits() > 0, "at least one episode was deferred and later coalesced");
    }

    private static Set<Long> keySet(long[] keys) {
        Set<Long> s = new HashSet<>();
        for (long k : keys) {
            s.add(k);
        }
        return s;
    }

    private static Set<Long> union(Set<Long> a, Set<Long> b) {
        Set<Long> s = new HashSet<>(a);
        s.addAll(b);
        return s;
    }

    private static boolean disjoint(Set<Long> a, Set<Long> b) {
        for (long k : b) {
            if (a.contains(k)) {
                return false;
            }
        }
        return true;
    }
}
