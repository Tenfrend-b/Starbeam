package dev.starbeam.bridge;

/**
 * Pure scheduling/backoff policy for a host's event-bridge flush task (no Bukkit types, unit-testable).
 *
 * <p>Extracted unchanged in behaviour from {@code starbeam-paper}'s {@code dev.starbeam.paper.FlushPolicy}
 * into the host-agnostic {@code starbeam-bridge} module. The Paper listener maps {@link Kind} to
 * {@code runTask} / {@code runTaskLater}; the standalone headless bridge maps it to a tick due
 * time. Both therefore poll a paused/backlogged worker with the same backoff.</p>
 *
 * <p><b>Why this exists (live 1.1 regression).</b> Paper's {@code CraftScheduler} executes a
 * 0-delay task queued from <em>inside</em> a running scheduler task within the same tick heartbeat.
 * The first 1.1 listener re-queued its deferred flush with {@code runTask(...)} from inside
 * {@code flush()}, so a paused worker caused an unbounded same-tick recursion
 * ({@code flush -> scheduleFlush -> flush -> ...}, tens of thousands of deferrals per second,
 * watchdog kill). Therefore: a flush that has to retry/defer may only re-schedule itself through
 * {@link Kind#DELAYED} with {@code delayTicks >= 1}; only external entry points (block events, API
 * notify, wake-ups) may request {@link Kind#IMMEDIATE}.</p>
 *
 * <p>While a region stays busy/backlogged the retry delay backs off monotonically
 * (1 &rarr; 2 &rarr; 5 &rarr; 10 &rarr; 10 &hellip; ticks), so a paused or long-running worker is
 * polled a few times per second instead of every tick. New work or an explicit wake-up resets the
 * backoff and expedites a waiting delayed retry to the next tick; draining the pending set also
 * resets it, so the no-backlog path keeps its original next-tick latency.</p>
 *
 * <p>Threading: single host thread only (the Paper main server thread, or the standalone tick
 * driver thread). Not thread-safe.</p>
 */
public final class FlushPolicy {
    /** Retry delays in ticks; the last value repeats (cap 10 ticks = 500 ms at 20 TPS). */
    public static final int[] RETRY_DELAYS_TICKS = {1, 2, 5, 10};

    public enum Kind {
        /** Nothing to schedule: a suitable flush task is already queued. */
        NONE,
        /** {@code runTask}: next-tick flush requested from an external entry point. */
        IMMEDIATE,
        /** {@code runTaskLater(delayTicks)} with delayTicks >= 1: flush-internal retry/deferral. */
        DELAYED
    }

    public record Action(Kind kind, int delayTicks) {
        public static final Action NONE = new Action(Kind.NONE, 0);
    }

    private boolean scheduled;
    /** Delay of the currently queued task: 0 = runTask (next tick), >0 = runTaskLater, -1 = none. */
    private int scheduledDelayTicks = -1;
    private int retryIndex;

    /**
     * New work arrived (block event, API notify, explicit wake-up). Must only be called from
     * outside {@code flush()}.
     *
     * <ul>
     *   <li>Not scheduled: request a next-tick flush ({@link Kind#IMMEDIATE}).</li>
     *   <li>Already queued for the next tick: nothing to do ({@link Kind#NONE}); the new position
     *       simply merges into the pending set that the queued flush will drain.</li>
     *   <li>A delayed retry is waiting: reset the backoff and request an immediate (next-tick)
     *       flush; the caller must cancel the old delayed task so it does not run twice.</li>
     * </ul>
     */
    public Action onWork() {
        resetBackoff();
        if (scheduled && scheduledDelayTicks <= 0) {
            return Action.NONE;
        }
        scheduled = true;
        scheduledDelayTicks = 0;
        return new Action(Kind.IMMEDIATE, 0);
    }

    /** The queued flush task started running: no task is currently scheduled any more. */
    public void onFlushStart() {
        scheduled = false;
        scheduledDelayTicks = -1;
    }

    /** The host scheduler rejected/failed to create the task: clear the queued state. */
    public void onScheduleFailed() {
        scheduled = false;
        scheduledDelayTicks = -1;
    }

    /**
     * Called from inside {@code flush()} when work remains pending (busy/not-ready region,
     * rejected submission, unexpected error). The returned action is ALWAYS {@link Kind#DELAYED}
     * with {@code delayTicks >= 1}, or {@link Kind#NONE} if a task is already scheduled (defensive
     * against double-scheduling). Never returns {@link Kind#IMMEDIATE}.
     */
    public Action onRetryNeeded() {
        if (scheduled) {
            return Action.NONE;
        }
        int delay = RETRY_DELAYS_TICKS[Math.min(retryIndex, RETRY_DELAYS_TICKS.length - 1)];
        if (retryIndex < RETRY_DELAYS_TICKS.length - 1) {
            retryIndex++;
        }
        scheduled = true;
        scheduledDelayTicks = delay;
        return new Action(Kind.DELAYED, delay);
    }

    /** The pending set drained (accepted or safely discarded): reset the backoff for next time. */
    public void onDrained() {
        resetBackoff();
    }

    public void resetBackoff() {
        retryIndex = 0;
    }

    public boolean isScheduled() {
        return scheduled;
    }

    public int scheduledDelayTicks() {
        return scheduledDelayTicks;
    }
}
