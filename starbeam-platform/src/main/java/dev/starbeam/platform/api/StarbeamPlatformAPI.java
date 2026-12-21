package dev.starbeam.platform.api;

import java.util.Collection;
import java.util.List;

/**
 * Host-neutral public API for one embedded Starbeam platform region. Obtain it from
 * {@code PlatformHost.api()}; platform adapters expose it through their own service/registry so mods
 * can query without depending on engine or host classes.
 *
 * <p><b>Coordinates.</b> Every {@code x,y,z} is region-local (0..size-1), the same space as
 * {@link PlatformWorld}. Adapters map their host world coordinates to this space.</p>
 *
 * <p><b>Freshness.</b> {@link #query} never returns SEALED unless the answer comes from a fully
 * quiescent host: runtime RUNNING, accepted==applied, empty runtime queue, published state pointing
 * at the applied engine, no baseline rescan requested/in flight, and no host-notified positions or
 * submitted-but-unapplied batch outstanding. While any of those is true the result is PENDING (or
 * UNAVAILABLE for out-of-domain/not-started/failed/closed). {@link #groups()} returns an empty list
 * while the host is not fresh, so no stale group verdict escapes.</p>
 *
 * <p><b>Threading.</b> Query/notify/stats methods are safe from any thread (they take the host's
 * short state lock and may briefly wait for an in-progress tick rescan). {@code tick()},
 * {@code flushNow()}, {@code resyncNow()} and oracle (un)registration must be driven from the
 * platform server thread, in the same order the adapter performs world edits and fires
 * {@code notify*}. Oracle callbacks run on that thread.</p>
 */
public interface StarbeamPlatformAPI {
    /**
     * Freshness-gated query for a region-local position. SEALED/OPEN only when fresh; otherwise
     * PENDING (rescan, pending notifications, worker backlog) or UNAVAILABLE (bad coordinates,
     * not started, failed, closed).
     */
    PlatformQueryResult query(int x, int y, int z);

    /**
     * Convenience for off-tick callers: polls {@link #query} until a non-PENDING answer or the
     * timeout expires. This method never ticks the host itself, so pending positions only drain
     * while the adapter keeps calling {@code PlatformHost.tick()}; do not call it from the tick
     * thread. On timeout/interrupt a PENDING result with reason {@code TIMEOUT}/{@code INTERRUPTED}
     * is returned.
     */
    PlatformQueryResult awaitCurrent(int x, int y, int z, long timeoutMs);

    /**
     * Snapshot of live groups with fresh SEALED/OPEN verdicts. Empty while the host is not fresh
     * (quiescent with no pending work), so group diagnostics never expose a stale SEALED verdict.
     */
    List<PlatformGroupInfo> groups();

    /**
     * Tell the host that the block at this region-local position changed (or may have changed).
     * Non-blocking and thread-safe; the host only records the position. Duplicate/extra calls are
     * harmless and coalesce into one pending entry. The world is read and diffed on a later
     * {@code tick()}/`flushNow()` once the runtime is quiescent. Out-of-domain positions are ignored.
     */
    void notifyBlockChanged(int x, int y, int z);

    /**
     * Batch form of {@link #notifyBlockChanged}; each entry is {@code {x, y, z}} in region-local
     * coordinates. Null entries, short arrays and out-of-domain positions are ignored. Duplicates
     * coalesce. The whole call is recorded atomically with respect to the host state lock.
     */
    void notifyBlocksChanged(Collection<int[]> positions);

    // ------------------------------------------------------------------
    // Takeover-mode block-state oracles (in-process only; never exposed over the bridge)
    // ------------------------------------------------------------------

    /**
     * Registers an oracle with the priority returned by {@link BlockStateOracle#priority()}. A
     * registration replaces any previous registration of the same instance. Registering schedules a
     * fresh baseline rescan through the oracles; queries are PENDING from this call until the rescan
     * has been installed (next {@code tick()}, {@code flushNow()} or {@code resyncNow()}). If the
     * host has not been started yet the oracle set is simply used by the initial {@code start()} scan.
     */
    void registerBlockStateOracle(BlockStateOracle oracle);

    /** Registers an oracle with an explicit priority; higher is consulted first. Null is ignored. */
    void registerBlockStateOracle(BlockStateOracle oracle, int priority);

    /**
     * Removes an oracle and schedules a fresh baseline rescan with the remaining oracles/world
     * defaults. Returns true when the oracle was registered (false otherwise).
     */
    boolean unregisterBlockStateOracle(BlockStateOracle oracle);

    /** Currently registered oracles in consultation order (highest priority first, then registration order). */
    List<BlockStateOracle> blockStateOracles();

    /** True while at least one oracle owns passable/barrier classification (takeover mode ACTIVE). */
    boolean isTakeoverMode();

    // ------------------------------------------------------------------
    // Lifecycle / diagnostics
    // ------------------------------------------------------------------

    /**
     * Requests a full authoritative baseline rescan (new epoch; queries PENDING meanwhile). Pending
     * notifications are kept and diffed against the rebuilt runtime once it is quiescent. The
     * rescan happens on the next {@code tick()}, or immediately in {@code flushNow()}/{@code resyncNow()}.
     * Before {@code start()} this is a no-op (the initial scan is always fresh).
     */
    void requestResync();

    /** Last applied/published revision, or -1 before the baseline is installed. */
    long revision();

    /** Current baseline epoch (incremented by every successful baseline scan/rescan); 0 before start. */
    long epoch();

    /**
     * Host-level status: {@code NOT_STARTED}, {@code RUNNING} (quiescent, nothing pending),
     * {@code PENDING} (runtime RUNNING but notifications/submitted batch awaiting diff/apply),
     * {@code RESYNCING} (baseline rescan requested/in progress, or runtime fenced), {@code FAILED},
     * or {@code CLOSED}.
     */
    String status();

    /** One-line diagnostics: region/world/domain, runtime stats, pending/inflight counts and counters. */
    String stats();

    /** True iff RUNNING, caught up, published, with no rescan requested and no pending/in-flight work. */
    boolean isQuiescent();

    /** Display identifier of this region (from PlatformConfig, or the world name). */
    String regionId();

    /** Display world name (from PlatformConfig, or the world name). */
    String worldName();

    /** Region extents in local coordinates. */
    int sizeX();

    int sizeY();

    int sizeZ();

    /** Number of distinct notified positions currently waiting for diff/apply (0 when quiescent). */
    int pendingCount();
}
