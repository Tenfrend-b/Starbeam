package dev.starbeam.paper;

import dev.starbeam.bridge.FlushPolicy;
import dev.starbeam.bridge.SyncCoalescer;
import dev.starbeam.bridge.WorldKey;
import dev.starbeam.paper.compat.SchedulerCompat;
import org.bukkit.Location;
import org.bukkit.block.Block;
import org.bukkit.block.BlockFace;
import org.bukkit.block.BlockState;
import org.bukkit.event.EventHandler;
import org.bukkit.event.EventPriority;
import org.bukkit.event.Listener;
import org.bukkit.event.block.BlockBreakEvent;
import org.bukkit.event.block.BlockBurnEvent;
import org.bukkit.event.block.BlockExplodeEvent;
import org.bukkit.event.block.BlockFadeEvent;
import org.bukkit.event.block.BlockFormEvent;
import org.bukkit.event.block.BlockGrowEvent;
import org.bukkit.event.block.BlockMultiPlaceEvent;
import org.bukkit.event.block.BlockPistonExtendEvent;
import org.bukkit.event.block.BlockPistonRetractEvent;
import org.bukkit.event.block.BlockPlaceEvent;
import org.bukkit.event.block.BlockSpreadEvent;
import org.bukkit.event.block.LeavesDecayEvent;
import org.bukkit.event.entity.EntityChangeBlockEvent;
import org.bukkit.event.entity.EntityExplodeEvent;
import org.bukkit.event.server.ServerCommandEvent;

import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.concurrent.ConcurrentLinkedQueue;
import java.util.concurrent.atomic.AtomicBoolean;

/**
 * Generic server-event bridge and the single entry point for event-driven world syncs (Bukkit
 * events, CoreProtect pre-log triggers and {@code StarbeamAPI.notifyBlockChanged}).
 *
 * <p>Every relevant event merely records the affected block positions in a pending key set; a
 * single task runs at the start of the next tick and compares the real world with the StarMap.</p>
 *
 * <p><b>1.1 deferred / coalesced edits.</b> A world-vs-map diff is only safe while the region's
 * runtime is quiescent ({@code RUNNING} and {@code acceptedRevision == appliedRevision}): if a
 * worker batch is still queued or a resync is in progress, the map lags the world and a diff
 * against it can drop a compensating change (ABA: e.g. place then break before the first batch is
 * applied would compare "air" with the stale "air" map and submit nothing, then the stale barrier
 * batch applies). Therefore pending positions for a backlogged or not-yet-ready region are
 * <em>kept</em> in {@link SyncCoalescer}; new events for the same positions merge into the pending
 * set. When the region becomes quiescent, the bridge reads the final world once and submits one
 * diff. Quiescent regions in the same flush are submitted immediately, so they are never delayed
 * by another region's backlog. With no backlog the behaviour is unchanged: submit on the next tick.
 * </p>
 *
 * <p>The soft coalescing window ({@code runtime.coalesce-window-ms}) is a diagnostics bound: when a
 * backlog outlasts it, one warning is logged per episode and the bridge keeps waiting (it never
 * diffs against a non-quiescent map). Pending positions are only discarded when their region is
 * unloaded (the next load rescans the world) or terminally failed (requires reload/resync). A
 * rejected submission (OVERLOADED fence, runtime not ready) leaves those positions pending and is
 * retried later.</p>
 *
 * <p><b>Scheduling rule (live 1.1 hang fix).</b> A flush-internal retry is always queued with
 * {@code runTaskLater(..., delay >= 1)} (see {@link FlushPolicy}): Paper's scheduler executes a
 * 0-delay task queued from inside a running scheduler task in the SAME tick heartbeat, so calling
 * {@code runTask(flush)} from the deferred branch recursed infinitely on a paused worker. External
 * entry points (events, API notify, wake-ups) still use {@code runTask} for next-tick latency.
 * Both map to {@link SchedulerCompat}: on Paper/Spigot/Purpur/Bukkit the ordinary BukkitScheduler,
 * on Folia the GlobalRegionScheduler (delayed retries stay delayed by >= 1 tick there too).
 * While a region stays busy, retries back off 1&rarr;2&rarr;5&rarr;10 ticks; new work, an explicit
 * wake-up or draining pending resets the backoff.</p>
 *
 * <p><b>Folia threading.</b> On Folia block events arrive on the region thread that owns the
 * changed block, so several region threads may enqueue concurrently while the flush task runs on
 * the global region thread. Region-thread events therefore never take {@link #stateLock}: they
 * append their packed key to a lock-free inbox and schedule one global wake task (CAS). The global
 * thread drains the inbox under {@link #stateLock}, then runs the normal flush. Because region
 * threads never block on {@link #stateLock}, the flush may safely wait for Folia region-thread
 * world reads ({@code RegionService} routes block reads to the owning region thread): a region
 * thread that is handling an event finishes the non-blocking inbox append and can then run the
 * scheduled world-read task. The coalescer/policy state machine itself stays exactly the same
 * single-threaded (global thread) state machine as on Paper.</p>
 */
public final class StarbeamListener implements Listener, StarbeamService.SyncBridge {
    private final StarbeamPlugin plugin;
    private final StarbeamService service;
    private final PlacementPerfTracker tracker;
    private final SyncCoalescer coalescer;
    private final FlushPolicy flushPolicy = new FlushPolicy();
    private final SchedulerCompat scheduler;
    /** Serialises the coalescer/policy state machine; only ever acquired on the global/main thread. */
    private final Object stateLock = new Object();
    /** Folia-only lock-free inbox filled by region-thread events; drained on the global thread. */
    private final ConcurrentLinkedQueue<Long> foliaInbox = new ConcurrentLinkedQueue<>();
    private final AtomicBoolean foliaWakeQueued = new AtomicBoolean(false);
    /** Currently queued one-shot flush task (null while none is queued or while flush runs). */
    private SchedulerCompat.TaskHandle flushTask;

    public StarbeamListener(StarbeamPlugin plugin, StarbeamService service) {
        this.plugin = plugin;
        this.service = service;
        this.tracker = service.perfTracker();
        this.coalescer = new SyncCoalescer(Math.max(0, service.config().coalesceWindowMs) * 1_000_000L);
        this.scheduler = plugin.scheduler() != null ? plugin.scheduler() : SchedulerCompat.create(plugin);
        service.attachSyncBridge(this);
    }

    // Pending-set keys are packed/unpacked by the shared dev.starbeam.bridge.WorldKey helper.

    private void enqueue(Block b) {
        enqueue(b.getX(), b.getY(), b.getZ());
    }

    private void enqueue(int x, int y, int z) {
        if (scheduler.isFolia()) {
            // Region-thread event: do not read the region routing map from this thread and never
            // block on stateLock (the global flush may be waiting for this very region thread to
            // run a world read). Hand the key to the global inbox; routing is validated when the
            // global thread drains it.
            foliaInbox.add(WorldKey.pack(x, y, z));
            requestFoliaWake();
            return;
        }
        // Routing only needs the configured region bindings: do NOT require service.ready() here.
        // A single-region runtime that is currently RESYNCING is not "ready", yet its block events
        // must be kept pending and replayed once it is quiescent again.
        if (service.localOf(x, y, z) < 0) {
            return;
        }
        synchronized (stateLock) {
            coalescer.enqueue(WorldKey.pack(x, y, z), System.nanoTime());
            scheduleFlushLocked();
        }
    }

    private void enqueue(Location loc) {
        enqueue(loc.getBlockX(), loc.getBlockY(), loc.getBlockZ());
    }

    /**
     * Entry point for non-Bukkit-event callers (CoreProtect pre-log, public API notify). Must be
     * called on the server main thread. Positions outside every configured region are ignored;
     * positions in unloaded regions are covered by the next baseline scan when that region loads.
     */
    @Override
    public void enqueueWorldLocations(List<int[]> locations) {
        if (locations == null || locations.isEmpty()) {
            return;
        }
        if (scheduler.isFolia()) {
            boolean any = false;
            for (int[] loc : locations) {
                if (loc == null || loc.length < 3) {
                    continue;
                }
                foliaInbox.add(WorldKey.pack(loc[0], loc[1], loc[2]));
                any = true;
            }
            if (any) {
                requestFoliaWake();
            }
            return;
        }
        long now = System.nanoTime();
        synchronized (stateLock) {
            boolean any = false;
            for (int[] loc : locations) {
                if (loc == null || loc.length < 3) {
                    continue;
                }
                if (service.localOf(loc[0], loc[1], loc[2]) < 0) {
                    continue;
                }
                coalescer.enqueue(WorldKey.pack(loc[0], loc[1], loc[2]), now);
                any = true;
            }
            if (any) {
                scheduleFlushLocked();
            }
        }
    }

    /**
     * Folia: schedule a single global-thread wake that drains {@link #foliaInbox} and enters the
     * normal {@link FlushPolicy} entry-point path. Region threads only do a CAS + scheduler call
     * here, never touch the coalescer/policy state, and never block on {@link #stateLock}.
     */
    private void requestFoliaWake() {
        if (foliaWakeQueued.compareAndSet(false, true)) {
            try {
                scheduler.run(this::drainFoliaInboxAndSchedule);
            } catch (Throwable t) {
                foliaWakeQueued.set(false);
                plugin.getLogger().warning("event bridge could not schedule Folia inbox wake: " + t);
            }
        }
    }

    private void drainFoliaInboxAndSchedule() {
        synchronized (stateLock) {
            foliaWakeQueued.set(false);
            drainInboxLocked();
            if (!coalescer.isEmpty()) {
                scheduleFlushLocked();
            }
        }
    }

    /** Drains the Folia inbox into the coalescer. Caller must hold {@link #stateLock}. */
    private void drainInboxLocked() {
        Long key;
        long now = System.nanoTime();
        while ((key = foliaInbox.poll()) != null) {
            // Routing is validated on the global thread (never read the region-routing map from a
            // Folia region thread). Positions outside every configured region are ignored.
            int[] w = WorldKey.unpack(key);
            if (service.localOf(w[0], w[1], w[2]) < 0) {
                continue;
            }
            coalescer.enqueue(key, now);
        }
    }

    /**
     * Entry-point scheduling (block event, API notify, wake-up): next-tick flush via
     * {@code runTask}. The policy dedupes while a next-tick flush is already queued, and expedites
     * a waiting delayed retry (the old delayed task is cancelled first so it cannot run twice).
     */
    private void scheduleFlushLocked() {
        FlushPolicy.Action action = flushPolicy.onWork();
        if (action.kind() == FlushPolicy.Kind.NONE) {
            return;
        }
        cancelFlushTask();
        scheduleTask(action.delayTicks());
    }

    /**
     * Flush-internal retry scheduling: ALWAYS delayed by at least one tick (never {@code runTask}),
     * with monotonic backoff while the region stays busy. Paper's scheduler executes a 0-delay task
     * queued from inside a running scheduler task in the SAME tick heartbeat, so the old
     * {@code scheduleFlush()} call from the deferred branch recursed infinitely on a paused worker.
     */
    private void scheduleRetryLocked() {
        FlushPolicy.Action action = flushPolicy.onRetryNeeded();
        if (action.kind() != FlushPolicy.Kind.DELAYED) {
            return;
        }
        cancelFlushTask();
        scheduleTask(action.delayTicks());
    }

    /**
     * Queues the one-shot flush task. {@code delayTicks == 0} ({@code runTask}) is only ever used
     * from external entry points; flush-internal retries always pass {@code >= 1}
     * ({@code runTaskLater}) and therefore never run in the current tick heartbeat.
     */
    private void scheduleTask(int delayTicks) {
        try {
            flushTask = delayTicks <= 0
                    ? scheduler.run(this::flush)
                    : scheduler.runLater(this::flush, delayTicks);
        } catch (Throwable t) {
            flushTask = null;
            flushPolicy.onScheduleFailed();
            plugin.getLogger().warning("event bridge could not schedule flush (plugin disabling?): " + t);
        }
    }

    private void cancelFlushTask() {
        SchedulerCompat.TaskHandle task = flushTask;
        flushTask = null;
        if (task != null) {
            try {
                task.cancel();
            } catch (Throwable ignored) {
            }
        }
    }

    private void flush() {
        synchronized (stateLock) {
            // Events that arrived on Folia region threads after the wake task ran are folded into
            // this flush; their keys are not in the snapshot yet, so completeAttempt keeps them.
            foliaWakeQueued.set(false);
            drainInboxLocked();
            flushTask = null;
            flushPolicy.onFlushStart();
            try {
                flushBody();
            } catch (Throwable t) {
                // Keep pending positions and retry with the flush-internal (delayed >= 1 tick) path.
                plugin.getLogger().severe("event bridge flush failed (pending kept for retry): " + t);
                t.printStackTrace();
                if (!coalescer.isEmpty()) {
                    scheduleRetryLocked();
                } else {
                    flushPolicy.onDrained();
                }
            }
        }
    }

    private void flushBody() {
        if (coalescer.isEmpty()) {
            flushPolicy.onDrained();
            return;
        }
        // Region state can only change on this (main) thread, so the classification below is
        // stable until the synchronous submit calls return; the worker only drains its queue.
        int[] counts = service.syncRegionCounts(); // {loaded, quiescent, terminal}
        int loaded = counts[0], quiescent = counts[1], terminal = counts[2];
        if (loaded == 0 || (quiescent == 0 && terminal == loaded)) {
            // Every covered region is unloaded (its next load rescans the world) or terminally
            // failed (only an explicit reload/resync recovers it, which also rescans the world).
            int dropped = coalescer.discardPending();
            if (dropped > 0) {
                plugin.getLogger().fine("event bridge discarded " + dropped
                        + " pending position(s): all covered regions are unloaded or failed");
            }
            flushPolicy.onDrained();
            return;
        }
        long now = System.nanoTime();
        if (quiescent == 0) {
            // Backlog / resync in progress and no quiescent region to drain: keep every pending
            // position untouched, do not read or diff the world, retry later (delayed >= 1 tick,
            // with backoff while the backlog persists).
            if (coalescer.deferIdleTick(now)) {
                logSlowWindow();
            }
            scheduleRetryLocked();
            return;
        }

        long[] keys = coalescer.snapshot();
        List<int[]> all = new ArrayList<>(keys.length);
        for (long k : keys) {
            all.add(WorldKey.unpack(k));
        }
        StarbeamService.QuiescenceSplit split = service.splitByQuiescence(all);

        List<int[]> retryLocs = new ArrayList<>(split.deferred);
        int rejected = 0;
        if (!split.runnable.isEmpty()) {
            boolean tracking = tracker != null && tracker.enabled();
            long t0 = System.nanoTime();
            if (tracking) {
                tracker.beginSync(split.runnable);
            }
            try {
                StarbeamService.SyncReport report = service.syncWorldLocations(split.runnable);
                // Normally empty here (splitByQuiescence already selected quiescent regions);
                // keep them if a region became non-quiescent or the runtime rejected the submit.
                retryLocs.addAll(report.deferred);
                retryLocs.addAll(report.rejected);
                rejected = report.rejected.size();
            } catch (Throwable t) {
                plugin.getLogger().severe("event bridge sync failed (positions kept for retry): " + t);
                t.printStackTrace();
                retryLocs.addAll(split.runnable);
            } finally {
                if (tracking) {
                    tracker.endSync(System.nanoTime() - t0);
                }
            }
        }

        Set<Long> retryKeys = new HashSet<>();
        for (int[] loc : retryLocs) {
            retryKeys.add(WorldKey.pack(loc[0], loc[1], loc[2]));
        }
        SyncCoalescer.AttemptResult result = coalescer.completeAttempt(
                keys, retryKeys, rejected, split.unloaded, System.nanoTime());
        if (result.windowJustExpired) {
            logSlowWindow();
        }
        if (result.retryNeeded) {
            scheduleRetryLocked();
        } else {
            flushPolicy.onDrained();
        }
    }

    private void logSlowWindow() {
        plugin.getLogger().warning("event bridge coalescing window ("
                + Math.max(0, service.config().coalesceWindowMs) + "ms) exceeded: still deferring "
                + coalescer.pendingSize() + " pending position(s); the world diff will be taken only "
                + "after the region is quiescent (RUNNING, accepted==applied), never against a stale map | "
                + service.syncBacklogLine() + " | " + coalescer.statsLine());
    }

    /** Diagnostics shown by {@code /starbeam status}; exposed through {@link StarbeamService}. */
    @Override
    public String statsLine() {
        synchronized (stateLock) {
            return coalescer.statsLine() + " inbox=" + foliaInbox.size()
                    + " backlog=" + service.syncBacklog();
        }
    }

    /**
     * Explicit wake-up (runtime resume, region reload/load, archive load): reset the retry backoff
     * and expedite pending positions to the next tick. No-op when nothing is pending.
     */
    @Override
    public void wake() {
        synchronized (stateLock) {
            drainInboxLocked();
            if (coalescer.isEmpty()) {
                return;
            }
            scheduleFlushLocked();
        }
    }

    @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = true)
    public void onPlace(BlockPlaceEvent e) {
        if (tracker != null && service.ready() && tracker.isTarget(e.getPlayer().getName())
                && service.localOf(e.getBlock().getX(), e.getBlock().getY(), e.getBlock().getZ()) >= 0) {
            tracker.onPlace(e.getPlayer().getName(), e.getBlock().getX(), e.getBlock().getY(),
                    e.getBlock().getZ(), e.getBlock().getType(), e.getBlockReplacedState().getType());
        }
        enqueue(e.getBlock());
    }

    /**
     * Folia pre-shutdown hook: Folia halts region threads (and clears regionized world data) before
     * calling onDisable, so the normal shutdown archive save cannot read world blocks. When the
     * console runs {@code stop}/{@code restart}, save all archives NOW while the plugin is enabled
     * and region threads are still alive. Paper keeps its onDisable save (this is a no-op there).
     */
    @EventHandler(priority = EventPriority.MONITOR)
    public void onServerCommand(ServerCommandEvent e) {
        if (!scheduler.isFolia() || e.getCommand() == null) {
            return;
        }
        String cmd = e.getCommand().trim().toLowerCase(Locale.ROOT);
        int sp = cmd.indexOf(' ');
        if (sp >= 0) {
            cmd = cmd.substring(0, sp);
        }
        if (cmd.equals("stop") || cmd.equals("restart") || cmd.equals("shutdown")) {
            try {
                service.saveArchivesBeforeShutdown("console command: " + cmd);
            } catch (Throwable t) {
                plugin.getLogger().warning("Pre-shutdown archive hook failed: " + t);
            }
        }
    }

    @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = true)
    public void onMultiPlace(BlockMultiPlaceEvent e) {
        for (BlockState s : e.getReplacedBlockStates()) {
            enqueue(s.getLocation());
        }
        enqueue(e.getBlock());
    }

    @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = true)
    public void onBreak(BlockBreakEvent e) {
        if (tracker != null && service.ready() && tracker.isTarget(e.getPlayer().getName())
                && service.localOf(e.getBlock().getX(), e.getBlock().getY(), e.getBlock().getZ()) >= 0) {
            tracker.onBreak(e.getPlayer().getName(), e.getBlock().getX(), e.getBlock().getY(),
                    e.getBlock().getZ(), e.getBlock().getType());
        }
        enqueue(e.getBlock());
    }

    @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = true)
    public void onEntityChange(EntityChangeBlockEvent e) {
        enqueue(e.getBlock());
    }

    @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = true)
    public void onEntityExplode(EntityExplodeEvent e) {
        for (Block b : e.blockList()) {
            enqueue(b);
        }
    }

    @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = true)
    public void onBlockExplode(BlockExplodeEvent e) {
        for (Block b : e.blockList()) {
            enqueue(b);
        }
    }

    @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = true)
    public void onPistonExtend(BlockPistonExtendEvent e) {
        BlockFace dir = e.getDirection();
        for (Block b : e.getBlocks()) {
            enqueue(b);
            enqueue(b.getLocation().add(dir.getModX(), dir.getModY(), dir.getModZ()));
        }
    }

    @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = true)
    public void onPistonRetract(BlockPistonRetractEvent e) {
        BlockFace dir = e.getDirection();
        for (Block b : e.getBlocks()) {
            enqueue(b);
            enqueue(b.getLocation().add(dir.getModX(), dir.getModY(), dir.getModZ()));
        }
    }

    @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = true)
    public void onFade(BlockFadeEvent e) {
        enqueue(e.getBlock());
    }

    @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = true)
    public void onForm(BlockFormEvent e) {
        enqueue(e.getBlock());
    }

    @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = true)
    public void onGrow(BlockGrowEvent e) {
        enqueue(e.getBlock());
    }

    @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = true)
    public void onSpread(BlockSpreadEvent e) {
        enqueue(e.getBlock());
    }

    @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = true)
    public void onBurn(BlockBurnEvent e) {
        enqueue(e.getBlock());
    }

    @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = true)
    public void onLeavesDecay(LeavesDecayEvent e) {
        enqueue(e.getBlock());
    }
}
