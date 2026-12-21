package dev.starbeam.bridge;

import java.util.LinkedHashSet;
import java.util.Locale;
import java.util.Set;

/**
 * Pure-Java pending-position ledger for the 1.1 event bridge (deferred / coalesced edits).
 *
 * <p>Extracted unchanged in behaviour from {@code starbeam-paper}'s {@code dev.starbeam.paper.SyncCoalescer}
 * into the host-agnostic {@code starbeam-bridge} module, so both the Paper listener and the
 * headless standalone bridge run the exact same accounting state machine. It deliberately contains
 * no Bukkit, Paper or engine types.</p>
 *
 * <p>Every world-coordinate key reported by a block event is added to {@link #pending}. A flush
 * never removes a position until the corresponding submit has been <em>accepted</em> (or the
 * position's region is unloaded/terminally failed, in which case the region's next baseline scan
 * covers the world state). Positions whose region is still backlogged stay in the pending set and
 * new events for the same position merge into the existing entry, so the next accepted flush reads
 * the final world once and submits a single diff.</p>
 *
 * <p>The host owns scheduling and the quiescence decision; it calls {@link #enqueue} for new keys,
 * {@link #snapshot()} for an attempt, and then either {@link #completeAttempt} (after a real submit
 * attempt) or {@link #deferIdleTick} (when every loaded region is backlogged and no world
 * read/diff is attempted).</p>
 *
 * <p>Threading: single host thread only (the Paper main server thread, or the standalone tick
 * driver thread). Not thread-safe.</p>
 */
public final class SyncCoalescer {
    private final long windowNanos;
    private final LinkedHashSet<Long> pending = new LinkedHashSet<>();

    // cumulative metrics
    private long enqueuedKeys;
    private long duplicateEnqueues;
    private long flushes;
    private long deferredTicks;
    private long coalescedSubmits;
    private long rejectedAttempts;
    private long retriedKeys;
    private long discardedKeys;
    private int peakPending;
    private long slowEpisodes;
    private long maxDeferNanos;
    private long totalDeferNanos;

    // current coalescing episode (first pending key until pending becomes empty)
    private long episodeStartNanos = -1L;
    private long lastDeferNanos = -1L;
    private int episodeDeferredTicks;
    private boolean episodeSlowLogged;

    public SyncCoalescer(long windowNanos) {
        this.windowNanos = Math.max(0L, windowNanos);
    }

    /** Result of a completed flush attempt. */
    public static final class AttemptResult {
        /** True when at least one position must stay pending and be retried. */
        public final boolean retryNeeded;
        /** True exactly once per episode when the soft coalescing window is first exceeded. */
        public final boolean windowJustExpired;
        /** True when this attempt emptied the pending set and closed a coalescing episode. */
        public final boolean episodeFinished;

        public AttemptResult(boolean retryNeeded, boolean windowJustExpired, boolean episodeFinished) {
            this.retryNeeded = retryNeeded;
            this.windowJustExpired = windowJustExpired;
            this.episodeFinished = episodeFinished;
        }
    }

    /**
     * Adds a world position key. Re-enqueueing a key that is already pending only bumps the
     * duplicate counter: the final world read at flush time sees the latest block state, so the
     * older pending entry safely merges into the newer one.
     *
     * @return true when the key was newly added to the pending set
     */
    public boolean enqueue(long key, long nowNanos) {
        boolean added = pending.add(key);
        if (!added) {
            duplicateEnqueues++;
            return false;
        }
        enqueuedKeys++;
        if (episodeStartNanos < 0) {
            episodeStartNanos = nowNanos;
            lastDeferNanos = nowNanos;
            episodeDeferredTicks = 0;
            episodeSlowLogged = false;
        }
        if (pending.size() > peakPending) {
            peakPending = pending.size();
        }
        return true;
    }

    public int pendingSize() {
        return pending.size();
    }

    public boolean isEmpty() {
        return pending.isEmpty();
    }

    /** Copy of the pending keys to attempt. The pending set itself is not cleared. */
    public long[] snapshot() {
        long[] out = new long[pending.size()];
        int i = 0;
        for (long k : pending) {
            out[i++] = k;
        }
        return out;
    }

    /**
     * Called when no diff could even be attempted: every loaded region is backlogged (or being
     * rebuilt), so the pending set is kept as-is and the flush is rescheduled for the next tick.
     *
     * @return true exactly once per episode when the soft window has just been exceeded
     */
    public boolean deferIdleTick(long nowNanos) {
        if (pending.isEmpty()) {
            return false;
        }
        if (episodeStartNanos < 0) {
            episodeStartNanos = nowNanos;
            episodeDeferredTicks = 0;
            episodeSlowLogged = false;
        }
        deferredTicks++;
        episodeDeferredTicks++;
        lastDeferNanos = nowNanos;
        if (pending.size() > peakPending) {
            peakPending = pending.size();
        }
        return windowJustExpired(nowNanos);
    }

    /**
     * Completes a real flush attempt. {@code attempted} keys that are not in {@code retryKeys}
     * are removed from the pending set; {@code retryKeys} (deferred busy/not-ready regions plus
     * submissions the runtime rejected) stay pending. Any key enqueued after {@link #snapshot()}
     * is untouched.
     *
     * @param attempted     keys passed to {@link #snapshot()} for this attempt
     * @param retryKeys     subset of attempted keys that must be retried later
     * @param rejectedCount number of attempted keys rejected by the runtime (for metrics)
     * @param discarded     attempted keys dropped because their region is unloaded or terminally
     *                      failed (next baseline scan owns their world state)
     */
    public AttemptResult completeAttempt(long[] attempted, Set<Long> retryKeys, int rejectedCount,
                                         int discarded, long nowNanos) {
        flushes++;
        for (long k : attempted) {
            if (!retryKeys.contains(k)) {
                pending.remove(k);
            }
        }
        pending.addAll(retryKeys);
        retriedKeys += retryKeys.size();
        discardedKeys += Math.max(0, discarded);
        if (rejectedCount > 0) {
            rejectedAttempts++;
        }
        boolean retry = !pending.isEmpty();
        boolean windowExpired = false;
        if (retry) {
            if (episodeStartNanos < 0) {
                episodeStartNanos = nowNanos;
                episodeDeferredTicks = 0;
                episodeSlowLogged = false;
            }
            deferredTicks++;
            episodeDeferredTicks++;
            lastDeferNanos = nowNanos;
            if (pending.size() > peakPending) {
                peakPending = pending.size();
            }
            windowExpired = windowJustExpired(nowNanos);
            return new AttemptResult(true, windowExpired, false);
        }
        boolean finished = episodeStartNanos >= 0;
        if (finished) {
            long duration = Math.max(0L, nowNanos - episodeStartNanos);
            if (episodeDeferredTicks > 0) {
                coalescedSubmits++;
                maxDeferNanos = Math.max(maxDeferNanos, duration);
                totalDeferNanos += duration;
            }
            resetEpisode();
        }
        return new AttemptResult(false, false, finished);
    }

    /**
     * Drops every pending position because no loaded region can ever consume it: all covered
     * regions are unloaded (a load rebuilds the baseline from the real world) or terminally failed
     * (only an explicit reload/resync can recover them, which rescans the world).
     */
    public int discardPending() {
        int n = pending.size();
        if (n > 0) {
            discardedKeys += n;
            pending.clear();
            resetEpisode();
        }
        return n;
    }

    private boolean windowJustExpired(long nowNanos) {
        if (episodeSlowLogged || episodeStartNanos < 0) {
            return false;
        }
        if (windowNanos <= 0 || nowNanos - episodeStartNanos < windowNanos) {
            return false;
        }
        episodeSlowLogged = true;
        slowEpisodes++;
        return true;
    }

    private void resetEpisode() {
        episodeStartNanos = -1L;
        lastDeferNanos = -1L;
        episodeDeferredTicks = 0;
        episodeSlowLogged = false;
    }

    // ------------------------------------------------------------------
    // metrics (public for bridge hosts, diagnostics and tests)
    // ------------------------------------------------------------------
    public long enqueuedKeys() { return enqueuedKeys; }
    public long duplicateEnqueues() { return duplicateEnqueues; }
    public long flushes() { return flushes; }
    public long deferredTicks() { return deferredTicks; }
    public long coalescedSubmits() { return coalescedSubmits; }
    public long rejectedAttempts() { return rejectedAttempts; }
    public long retriedKeys() { return retriedKeys; }
    public long discardedKeys() { return discardedKeys; }
    public int peakPending() { return peakPending; }
    public long slowEpisodes() { return slowEpisodes; }
    public long maxDeferNanos() { return maxDeferNanos; }
    public long totalDeferNanos() { return totalDeferNanos; }
    public long windowNanos() { return windowNanos; }

    public String statsLine() {
        double avgMs = coalescedSubmits > 0 ? totalDeferNanos / 1_000_000.0 / coalescedSubmits : 0.0;
        return String.format(Locale.ROOT,
                "windowMs=%.0f pending=%d peakPending=%d enqueued=%d duplicates=%d flushes=%d "
                        + "deferredTicks=%d coalescedSubmits=%d rejectedAttempts=%d retriedKeys=%d "
                        + "discarded=%d slowEpisodes=%d maxDeferMs=%.1f avgDeferMs=%.1f",
                windowNanos / 1_000_000.0, pending.size(), peakPending, enqueuedKeys, duplicateEnqueues,
                flushes, deferredTicks, coalescedSubmits, rejectedAttempts, retriedKeys, discardedKeys,
                slowEpisodes, maxDeferNanos / 1_000_000.0, avgMs);
    }
}
