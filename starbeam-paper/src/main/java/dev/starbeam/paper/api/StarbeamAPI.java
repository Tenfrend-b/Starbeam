package dev.starbeam.paper.api;

import org.bukkit.Bukkit;
import org.bukkit.Location;
import org.bukkit.World;
import org.bukkit.plugin.RegisteredServiceProvider;

import java.util.Collection;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

/**
 * Public service API for other Paper plugins. Obtain it with {@link #get()} or
 * {@code Bukkit.getServicesManager().load(StarbeamAPI.class)}.
 *
 * <p>All query methods are thread-safe and never return SEALED unless the answer is fresh
 * (engine RUNNING, worker caught up, epoch/policy match). Callers that need an immediate safety
 * decision should treat PENDING/UNAVAILABLE as "not safe yet" or wait off the main thread with
 * {@link #awaitCurrent(Location, long)}.</p>
 *
 * <p>If another plugin changes blocks without firing normal Bukkit events (custom mechanics,
 * schematic/FAWE paths, async edits), call {@link #notifyBlockChanged(Location)} after the world
 * actually has the new block state. The plugin reads the authoritative world on the next tick and
 * submits the delta to the Starbeam worker; no double bookkeeping is required. In Starbeam 1.1
 * these notifications join the event bridge's coalescing pending set: while a region's worker is
 * backlogged (or resyncing) the positions are kept and merged with later events, and one final
 * world-vs-map diff is submitted once the region is quiescent again.</p>
 */
public interface StarbeamAPI {
    /** Static accessor; returns null when Starbeam is not enabled. */
    static StarbeamAPI get() {
        RegisteredServiceProvider<StarbeamAPI> rsp = Bukkit.getServicesManager().getRegistration(StarbeamAPI.class);
        return rsp == null ? null : rsp.getProvider();
    }

    /** Freshness-gated query for a world position. */
    SealQueryResult query(Location location);

    /** Freshness-gated query for a world position. */
    SealQueryResult query(World world, int x, int y, int z);

    /** Convenience: SEALED only when fresh; PENDING/UNAVAILABLE otherwise. */
    SealVerdict verdict(Location location);

    /** Convenience: true only for a fresh SEALED answer. */
    boolean isSealed(Location location);

    /** Group containing the position (for non-A cells, the unique touching group if any). */
    Optional<GroupInfo> groupAt(Location location);

    /**
     * Snapshot list of live groups (diagnostics/scoreboard integration). Only regions whose runtime
     * is quiescent (RUNNING and fully applied) contribute, so a group verdict here is never a stale
     * SEALED from before a queued/resync change.
     */
    List<GroupInfo> groups();

    /** All configured region bindings (loaded or unloaded), in routing priority order. */
    List<RegionInfo> regions();

    /** Region covering a location, or empty when no star map is bound to that area. */
    Optional<RegionInfo> regionAt(Location location);

    /** Region bindings owned by a player UUID (island owner binding). */
    List<RegionInfo> regionsOwnedBy(UUID playerId);

    /** Loads a region's star map (world scan or validated .sbm warm-load). Returns the new state. */
    RegionInfo loadRegion(String regionId);

    /**
     * Save-only lifecycle path: writes the region's dual fast snapshot (hot {@code .sbsnap} +
     * gzip {@code .sbsnap.gz} archive) and keeps it loaded, queryable and editable. No memory is
     * released. This is the "save terminal" alternative to
     * {@link #unloadRegion(String)} for player-logout / idle-threshold paths; call
     * {@code unloadRegion} separately when memory should actually be freed.
     */
    RegionInfo saveRegion(String regionId);

    /** Save-only dual-snapshot path for all loaded regions; every region stays loaded and is not unloaded. */
    List<RegionInfo> saveAllRegions();

    /**
     * Save-only dual-snapshot path for the loaded regions owned by a player (player-logout / owner-offline
     * paths). Every region stays loaded; pair with {@link #unloadRegion(String)} later if memory
     * should be released. Regions that are not loaded are not loaded by this call.
     */
    List<RegionInfo> saveRegionsOwnedBy(UUID playerId);

    /**
     * Pure unload: releases a region's map/engine/runtime memory <b>without writing any snapshot
     * or archive to disk</b>. Call {@link #saveRegion(String)} first if the state must be
     * persisted; the old auto-save-on-unload behavior is available on StarbeamService as
     * {@code saveAndUnloadRegion}.
     */
    RegionInfo unloadRegion(String regionId);

    // ------------------------------------------------------------------
    // Takeover-mode classification (optional external block-state oracle)
    // ------------------------------------------------------------------
    /** Registers an oracle with the priority returned by {@link BlockStateOracle#priority()}. */
    void registerBlockStateOracle(BlockStateOracle oracle);

    /** Registers an oracle; higher priority is consulted first. */
    void registerBlockStateOracle(BlockStateOracle oracle, int priority);

    /** Removes an oracle; when the last one is removed the local material policy takes over again. */
    boolean unregisterBlockStateOracle(BlockStateOracle oracle);

    /** Currently registered oracles in consultation order. */
    List<BlockStateOracle> blockStateOracles();

    /** True while at least one oracle owns passable/barrier classification. */
    boolean isTakeoverMode();

    long revision();

    long epoch();

    String status();

    /**
     * Tell Starbeam that the world block at this location changed (or may have changed). The call
     * is non-blocking: the actual world read and engine batch happen on the next server tick on the
     * main thread (or later, coalesced, while the region's worker is backlogged). Safe from any
     * thread. Duplicate/extra calls are harmless (idempotent).
     */
    void notifyBlockChanged(Location location);

    /**
     * Same as {@link #notifyBlockChanged(Location)} for a collection of positions. Use this for
     * explosions, multi-block edits or region operations to avoid one task per block.
     */
    void notifyBlocksChanged(Collection<Location> locations);

    /**
     * Requests a full authoritative baseline rebuild (new epoch; queries PENDING meanwhile).
     * Positions still pending in the event bridge stay pending and are diffed once the rebuilt
     * runtime is quiescent again.
     */
    void requestResync();

    /**
     * Blocks the calling thread until a fresh answer is available or the timeout expires. Never
     * call this from the server main thread; useful for async gameplay checks/scoreboards.
     */
    SealQueryResult awaitCurrent(Location location, long timeoutMs);
}
