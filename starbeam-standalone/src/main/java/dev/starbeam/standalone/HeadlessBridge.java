package dev.starbeam.standalone;

import dev.starbeam.bridge.FlushPolicy;
import dev.starbeam.bridge.SyncCoalescer;
import dev.starbeam.bridge.WorldKey;

import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Set;

/**
 * Minecraft-free event bridge: the exact state machine of the Paper plugin's {@code StarbeamListener}
 * plus the quiescence split of {@code StarbeamService} / {@code RegionService}, driven by a
 * simulated tick clock instead of Bukkit's scheduler.
 *
 * <p>It uses the <b>same shared classes</b> as Paper ({@link SyncCoalescer}, {@link FlushPolicy},
 * {@link WorldKey} from {@code starbeam-bridge}); only the host glue differs:</p>
 * <ul>
 *   <li>external work ({@link #enqueueWorldLocations}, {@link #wake}) calls
 *       {@code FlushPolicy.onWork()} and schedules the flush for the next tick;</li>
 *   <li>a flush-internal retry calls {@code FlushPolicy.onRetryNeeded()} and is always scheduled
 *       with {@code delayTicks >= 1} (backoff 1 &rarr; 2 &rarr; 5 &rarr; 10);</li>
 *   <li>{@link #tick()} advances the simulated clock by one tick and runs at most one due flush
 *       (one bridge operation per tick; the runtime worker threads run independently);</li>
 *   <li>the flush body mirrors {@code StarbeamListener.flushBody}: discard when every covered region
 *       is unloaded/terminal; idle-defer when all loaded regions are backlogged; otherwise split
 *       pending positions by region quiescence, diff+submit only quiescent regions, keep deferred
 *       and rejected positions pending, and finish the attempt through {@code SyncCoalescer}.</li>
 * </ul>
 *
 * <p><b>Why the quiescence guard matters.</b> The map can lag the world while a batch is queued or
 * a worker is paused. Diffing the world against that stale map could see "no change" for a
 * break-then-rebuild and drop the pending position, then let the stale queued batch apply: the map
 * would claim a sealed room that the world no longer has (stale SEALED). The bridge therefore never
 * reads/diffs a non-quiescent region; it keeps the position pending until {@code RUNNING &&
 * accepted == applied && queue empty} and then diffs the final world once.</p>
 *
 * <p>Threading: all methods are expected to be called from one host/tick thread (the Paper main
 * thread analogue). Region runtime worker threads apply batches asynchronously. Not thread-safe.</p>
 */
public final class HeadlessBridge {
    /** Optional hook for slow-window warnings (Paper logs them; the CLI may print them). */
    @FunctionalInterface
    public interface WarningSink {
        void warn(String message);
    }

    private final StandaloneService service;
    private final SyncCoalescer coalescer;
    private final FlushPolicy flushPolicy = new FlushPolicy();
    private WarningSink warnings;

    private long tick;
    private long dueTick = Long.MAX_VALUE;
    private int flushRuns;
    private String lastError;

    public HeadlessBridge(StandaloneService service, long coalesceWindowMs) {
        this.service = service;
        this.coalescer = new SyncCoalescer(Math.max(0L, coalesceWindowMs) * 1_000_000L);
    }

    public void setWarningSink(WarningSink warnings) {
        this.warnings = warnings;
    }

    // ------------------------------------------------------------------
    // entry points (mirror StarbeamListener.enqueueWorldLocations / wake)
    // ------------------------------------------------------------------

    /**
     * Event-style / API notify entry point: adds covered world positions to the pending set and
     * requests a next-tick flush. Positions outside every configured region are ignored.
     */
    public void enqueueWorldLocations(List<int[]> locations) {
        if (locations == null || locations.isEmpty()) {
            return;
        }
        long now = System.nanoTime();
        boolean any = false;
        for (int[] loc : locations) {
            if (loc == null || loc.length < 3) {
                continue;
            }
            if (!service.covered(loc[0], loc[1], loc[2])) {
                continue;
            }
            coalescer.enqueue(WorldKey.pack(loc[0], loc[1], loc[2]), now);
            any = true;
        }
        if (any) {
            scheduleFlush();
        }
    }

    public void enqueuePosition(int x, int y, int z) {
        enqueueWorldLocations(List.of(new int[]{x, y, z}));
    }

    /** Explicit wake-up (runtime resume, region reload/resync, archive load): resets backoff. */
    public void wake() {
        if (coalescer.isEmpty()) {
            return;
        }
        scheduleFlush();
    }

    /** External work: next-tick flush, or expedite a waiting delayed retry. */
    private void scheduleFlush() {
        FlushPolicy.Action action = flushPolicy.onWork();
        if (action.kind() == FlushPolicy.Kind.NONE) {
            return;
        }
        dueTick = tick + Math.max(1, action.delayTicks());
    }

    /** Flush-internal retry: ALWAYS delayed by at least one tick, with monotonic backoff. */
    private void scheduleRetry() {
        FlushPolicy.Action action = flushPolicy.onRetryNeeded();
        if (action.kind() != FlushPolicy.Kind.DELAYED) {
            return;
        }
        dueTick = tick + Math.max(1, action.delayTicks());
    }

    // ------------------------------------------------------------------
    // tick simulation (one bridge operation per tick at most)
    // ------------------------------------------------------------------

    /**
     * Advances the simulated clock by one tick and runs the scheduled flush if it is due. Worker
     * threads are independent; a flush that submits work does not wait for it (the next flush is
     * allowed only once regions are quiescent).
     *
     * @return true when a flush ran on this tick
     */
    public boolean tick() {
        tick++;
        if (!flushPolicy.isScheduled() || tick < dueTick) {
            return false;
        }
        dueTick = Long.MAX_VALUE;
        flushPolicy.onFlushStart();
        flushRuns++;
        try {
            flushBody();
        } catch (Throwable t) {
            lastError = String.valueOf(t);
            if (!coalescer.isEmpty()) {
                scheduleRetry();
            } else {
                flushPolicy.onDrained();
            }
        }
        return true;
    }

    /** Advances {@code n} ticks; returns the number of flushes that ran. */
    public int runTicks(int n) {
        int ran = 0;
        for (int i = 0; i < Math.max(0, n); i++) {
            if (tick()) {
                ran++;
            }
        }
        return ran;
    }

    /**
     * Advances ticks until the pending set is empty and every region is quiescent, or the deadline
     * expires. Used by scripts/benchmarks; production hosts would simply keep ticking.
     *
     * @return number of ticks advanced, or -1 on timeout
     */
    public int drain(long timeoutMs) {
        long deadline = System.nanoTime() + Math.max(1L, timeoutMs) * 1_000_000L;
        int ticks = 0;
        while (!coalescer.isEmpty() || service.syncBacklog()) {
            if (System.nanoTime() >= deadline) {
                return -1;
            }
            if (coalescer.isEmpty()) {
                // Only the worker is behind: there is no pending flush to run, so let the worker
                // catch up without inflating the tick counter (real hosts simply keep receiving
                // ticks at 20 TPS; drain is a convenience driver).
                pauseBriefly();
                continue;
            }
            tick();
            ticks++;
            if (!coalescer.isEmpty()) {
                // Give the runtime worker a brief chance to apply an accepted batch before the next
                // simulated tick, so the retry backoff is exercised a realistic number of times
                // instead of spinning thousands of no-op ticks in a microsecond.
                pauseBriefly();
            }
        }
        return ticks;
    }

    private static void pauseBriefly() {
        try {
            Thread.sleep(0L, 150_000);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        }
    }

    // ------------------------------------------------------------------
    // flush (mirror StarbeamListener.flushBody + Service quiescence split)
    // ------------------------------------------------------------------

    private void flushBody() {
        if (coalescer.isEmpty()) {
            flushPolicy.onDrained();
            return;
        }
        int[] counts = service.syncRegionCounts(); // {loaded, quiescent, terminal}
        int loaded = counts[0], quiescent = counts[1], terminal = counts[2];
        if (loaded == 0 || (quiescent == 0 && terminal == loaded)) {
            // Every covered region is unloaded or terminally failed: its recovery rescans the world.
            coalescer.discardPending();
            flushPolicy.onDrained();
            return;
        }
        long now = System.nanoTime();
        if (quiescent == 0) {
            // Backlog/resync in progress and no quiescent region to drain: keep every pending
            // position untouched, do not read or diff the world, retry later (delayed >= 1 tick).
            if (coalescer.deferIdleTick(now)) {
                warnSlowWindow();
            }
            scheduleRetry();
            return;
        }

        long[] keys = coalescer.snapshot();
        List<int[]> all = new ArrayList<>(keys.length);
        for (long k : keys) {
            all.add(WorldKey.unpack(k));
        }
        StandaloneService.QuiescenceSplit split = service.splitByQuiescence(all);

        List<int[]> retryLocs = new ArrayList<>(split.deferred);
        int rejected = 0;
        if (!split.runnable.isEmpty()) {
            try {
                StandaloneService.SyncReport report = service.syncWorldLocations(split.runnable);
                // Normally empty here (splitByQuiescence already selected quiescent regions);
                // keep them if a region became non-quiescent or the runtime rejected the submit.
                retryLocs.addAll(report.deferred);
                retryLocs.addAll(report.rejected);
                rejected = report.rejected.size();
            } catch (Throwable t) {
                lastError = String.valueOf(t);
                retryLocs.addAll(split.runnable);
            }
        }

        Set<Long> retryKeys = new HashSet<>();
        for (int[] loc : retryLocs) {
            retryKeys.add(WorldKey.pack(loc[0], loc[1], loc[2]));
        }
        SyncCoalescer.AttemptResult result = coalescer.completeAttempt(
                keys, retryKeys, rejected, split.unloaded, System.nanoTime());
        if (result.windowJustExpired) {
            warnSlowWindow();
        }
        if (result.retryNeeded) {
            scheduleRetry();
        } else {
            flushPolicy.onDrained();
        }
    }

    private void warnSlowWindow() {
        WarningSink sink = warnings;
        if (sink != null) {
            sink.warn("event bridge coalescing window (" + coalescer.windowNanos() / 1_000_000L
                    + "ms) exceeded: still deferring " + coalescer.pendingSize()
                    + " pending position(s); the world diff is taken only once the region is quiescent "
                    + "(RUNNING, accepted==applied) | " + service.syncBacklogLine() + " | " + coalescer.statsLine());
        }
    }

    // ------------------------------------------------------------------
    // diagnostics
    // ------------------------------------------------------------------

    /** Current simulated tick (0 before the first {@link #tick()}). */
    public long tickCount() {
        return tick;
    }

    /** Tick at which the queued flush is due, or -1 when none is scheduled. */
    public long nextFlushTick() {
        return flushPolicy.isScheduled() ? dueTick : -1L;
    }

    public int flushRuns() {
        return flushRuns;
    }

    public int pendingSize() {
        return coalescer.pendingSize();
    }

    public boolean isEmpty() {
        return coalescer.isEmpty();
    }

    public String lastError() {
        return lastError;
    }

    public long enqueuedKeys() { return coalescer.enqueuedKeys(); }
    public long duplicateEnqueues() { return coalescer.duplicateEnqueues(); }
    public long coalescedSubmits() { return coalescer.coalescedSubmits(); }
    public long deferredTicks() { return coalescer.deferredTicks(); }
    public long discardedKeys() { return coalescer.discardedKeys(); }
    public int peakPending() { return coalescer.peakPending(); }
    public long rejectedAttempts() { return coalescer.rejectedAttempts(); }
    public long retriedKeys() { return coalescer.retriedKeys(); }
    public long slowEpisodes() { return coalescer.slowEpisodes(); }

    public SyncCoalescer coalescer() {
        return coalescer;
    }

    public String statsLine() {
        return "tick=" + tickCount() + " nextFlushTick=" + nextFlushTick() + " flushRuns=" + flushRuns
                + " " + coalescer.statsLine();
    }
}
