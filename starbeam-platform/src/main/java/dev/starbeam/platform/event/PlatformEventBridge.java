package dev.starbeam.platform.event;

import dev.starbeam.bridge.FlushPolicy;
import dev.starbeam.bridge.SyncCoalescer;
import dev.starbeam.bridge.WorldKey;

import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Set;

/**
 * Loader-neutral event bridge for one host world, built on the same {@link SyncCoalescer},
 * {@link FlushPolicy} and {@link WorldKey} primitives the Paper listener and the headless standalone
 * bridge use. It is the shared replacement for Paper's {@code StarbeamListener} state machine:
 *
 * <ul>
 *   <li>external work ({@link #enqueueWorldLocations}) only records world-coordinate keys in the
 *       coalescing pending set and schedules a flush for a later tick;</li>
 *   <li>every {@link #tick()} runs at most one due flush; retries after a flush-internal retry are
 *       delayed by at least one tick with the shared 1 &rarr; 2 &rarr; 5 &rarr; 10 backoff;</li>
 *   <li>the flush body asks the {@link Sink} to split pending positions into runnable (loaded and
 *       quiescent regions), deferred (loaded but backlogged) and unloaded positions; only runnable
 *       positions are handed to the region hosts' pending sets, deferred positions stay in the
 *       coalescer, unloaded positions are dropped (their next load rescans the world);</li>
 *   <li>when every covered region is unloaded/terminal the pending set is discarded; when none is
 *       quiescent the bridge defers idle without reading or diffing anything (ABA guard); a slow
 *       coalescing window emits a warning via the configured sink.</li>
 * </ul>
 *
 * <p>Threading: {@link #enqueueWorldLocations} may be called from any thread (short synchronized
 * section); {@link #tick()}, {@link #wake()} and the flush callbacks run on the server/tick thread.
 * {@link PlatformService} owns one bridge per host world and drives {@code tick()} from
 * {@code PlatformService.tick()}.</p>
 */
public final class PlatformEventBridge {
    /** Callback into the owning service; all methods run on the tick thread except enqueue. */
    public interface Sink {
        /** Classifies world positions by region sync state without reading the world. */
        Split split(List<int[]> positions);

        /**
         * Hands runnable world positions to their region hosts' pending sets. Returns the positions
         * that could NOT be handed over (normally empty because runnable regions are quiescent);
         * they stay pending and are retried.
         */
        List<int[]> handoff(List<int[]> runnable);

        /** {@code {loaded, quiescent, terminal}} region counts for this bridge's world. */
        int[] regionCounts();

        /** Slow-window warning (human-readable); may be null. */
        void warn(String message);
    }

    /** Result of {@link Sink#split}: runnable, deferred, unloaded/unknown count. */
    public static final class Split {
        public final List<int[]> runnable = new ArrayList<>();
        public final List<int[]> deferred = new ArrayList<>();
        public int unloaded;
    }

    private final String worldName;
    private final Sink sink;
    private final SyncCoalescer coalescer;
    private final FlushPolicy flushPolicy = new FlushPolicy();

    private long tick;
    private long dueTick = Long.MAX_VALUE;
    private int flushRuns;
    private long acceptedHandoffs;
    private String lastError;

    public PlatformEventBridge(String worldName, Sink sink, long coalesceWindowMs) {
        if (worldName == null || worldName.isBlank()) {
            throw new IllegalArgumentException("worldName");
        }
        if (sink == null) {
            throw new IllegalArgumentException("sink");
        }
        this.worldName = worldName;
        this.sink = sink;
        this.coalescer = new SyncCoalescer(Math.max(0L, coalesceWindowMs) * 1_000_000L);
    }

    public String worldName() {
        return worldName;
    }

    // ------------------------------------------------------------------
    // entry points (mirror StarbeamListener.enqueueWorldLocations / wake)
    // ------------------------------------------------------------------

    /**
     * Records already-covered world positions (the caller has checked region coverage) and schedules
     * a flush for the next tick. Thread-safe.
     */
    public synchronized void enqueueWorldLocations(List<int[]> locations) {
        if (locations == null || locations.isEmpty()) {
            return;
        }
        long now = System.nanoTime();
        boolean any = false;
        for (int[] loc : locations) {
            if (loc == null || loc.length < 3) {
                continue;
            }
            coalescer.enqueue(WorldKey.pack(loc[0], loc[1], loc[2]), now);
            any = true;
        }
        if (any) {
            scheduleFlushLocked();
        }
    }

    /** Explicit wake-up (runtime resume, region load/reload/resync): schedules a prompt flush. */
    public synchronized void wake() {
        if (coalescer.isEmpty()) {
            return;
        }
        flushPolicy.resetBackoff();
        FlushPolicy.Action action = flushPolicy.onWork();
        if (action.kind() != FlushPolicy.Kind.NONE) {
            dueTick = tick + Math.max(1, action.delayTicks());
        }
    }

    private void scheduleFlushLocked() {
        FlushPolicy.Action action = flushPolicy.onWork();
        if (action.kind() == FlushPolicy.Kind.NONE) {
            return;
        }
        dueTick = tick + Math.max(1, action.delayTicks());
    }

    private void scheduleRetry() {
        FlushPolicy.Action action = flushPolicy.onRetryNeeded();
        if (action.kind() != FlushPolicy.Kind.DELAYED) {
            return;
        }
        dueTick = tick + Math.max(1, action.delayTicks());
    }

    // ------------------------------------------------------------------
    // tick (one flush at most per tick)
    // ------------------------------------------------------------------

    /**
     * Advances the bridge clock by one tick and runs the due flush, if any. Called by
     * {@code PlatformService.tick()} on the server thread.
     *
     * @return true when a flush ran on this tick
     */
    public synchronized boolean tick() {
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

    private void flushBody() {
        if (coalescer.isEmpty()) {
            flushPolicy.onDrained();
            return;
        }
        int[] counts = sink.regionCounts(); // {loaded, quiescent, terminal}
        int loaded = counts[0];
        int quiescent = counts[1];
        int terminal = counts[2];
        if (loaded == 0 || (quiescent == 0 && terminal == loaded)) {
            // Every covered region is unloaded or terminally failed: its recovery rescans the world.
            coalescer.discardPending();
            flushPolicy.onDrained();
            return;
        }
        long now = System.nanoTime();
        if (quiescent == 0) {
            // Backlog/resync in progress and no quiescent region: never diff against a stale map.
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
        Split split = sink.split(all);
        List<int[]> retryLocs = new ArrayList<>(split.deferred);
        int rejected = 0;
        if (!split.runnable.isEmpty()) {
            try {
                List<int[]> notAccepted = sink.handoff(split.runnable);
                if (notAccepted != null && !notAccepted.isEmpty()) {
                    retryLocs.addAll(notAccepted);
                    rejected = notAccepted.size();
                } else {
                    acceptedHandoffs += split.runnable.size();
                }
            } catch (Throwable t) {
                lastError = String.valueOf(t);
                retryLocs.addAll(split.runnable);
                rejected = split.runnable.size();
            }
        }
        Set<Long> retryKeys = new HashSet<>();
        for (int[] loc : retryLocs) {
            retryKeys.add(WorldKey.pack(loc[0], loc[1], loc[2]));
        }
        SyncCoalescer.AttemptResult result = coalescer.completeAttempt(keys, retryKeys, rejected,
                split.unloaded, System.nanoTime());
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
        String msg = "world=" + worldName + " event bridge coalescing window ("
                + coalescer.windowNanos() / 1_000_000L + "ms) exceeded: still deferring "
                + coalescer.pendingSize()
                + " pending position(s); the world diff is taken only once the region is quiescent "
                + "(RUNNING, accepted==applied) | " + coalescer.statsLine();
        try {
            sink.warn(msg);
        } catch (Throwable ignored) {
        }
    }

    // ------------------------------------------------------------------
    // diagnostics
    // ------------------------------------------------------------------

    public synchronized int pendingSize() {
        return coalescer.pendingSize();
    }

    public synchronized boolean isEmpty() {
        return coalescer.isEmpty();
    }

    public synchronized long tickCount() {
        return tick;
    }

    public synchronized long nextFlushTick() {
        return flushPolicy.isScheduled() ? dueTick : -1L;
    }

    public synchronized int flushRuns() {
        return flushRuns;
    }

    public synchronized long acceptedHandoffs() {
        return acceptedHandoffs;
    }

    public synchronized String lastError() {
        return lastError;
    }

    public synchronized String statsLine() {
        return "world=" + worldName + " tick=" + tick + " nextFlushTick=" + nextFlushTick()
                + " flushRuns=" + flushRuns + " handedOff=" + acceptedHandoffs + " " + coalescer.statsLine();
    }

    public synchronized SyncCoalescer coalescer() {
        return coalescer;
    }
}
