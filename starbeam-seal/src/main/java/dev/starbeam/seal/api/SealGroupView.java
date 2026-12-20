package dev.starbeam.seal.api;

import dev.starbeam.core.geometry.WorldPos;

import java.util.List;

/**
 * Immutable, read-only view of one seal group (one 6-connected component of A) at a snapshot.
 *
 * <p>Implementations may expose a lazily materialised boundary; callers must not assume the view
 * is cheap to hold beyond the snapshot's lifetime. The production engine is a later milestone;
 * the reference oracle implements this interface for small test worlds.</p>
 */
public interface SealGroupView {

    GroupId id();

    /**
     * Verified verdict at this snapshot's revision: SEALED iff every B cell is a known BARRIER;
     * OPEN iff {@link #leakBoundaryCount()} > 0; otherwise UNKNOWN. The ordering matters in a
     * partially known world (see {@link SealState}).
     *
     * <p>Group views in a published snapshot contain only SEALED / OPEN / UNKNOWN. PENDING is
     * produced by the query/visibility layer (freshness gate) when no verified snapshot covers the
     * required revision; a group view must never be treated as sealed when the query is pending.
     * Deferred verification is represented by UNKNOWN or by not publishing the group yet.</p>
     */
    SealState state();

    /** Number of cells in A (the air interior of this candidate group). */
    int cellCount();

    /** A deterministic A cell belonging to this group, for diagnostics/anchors. */
    WorldPos representative();

    /** Number of cells in B = N6(A) \\ A. */
    int boundaryCount();

    /**
     * Boundary cells classified as known PASSABLE. This includes confirmed leaks as well as
     * PASSABLE cells whose non-HIT rays are still UNKNOWN and which might become star-closed and
     * join A when the unknown area is resolved; therefore a non-zero value does NOT by itself
     * imply OPEN.
     */
    int passableBoundaryCount();

    /** Boundary cells whose sealing class is UNKNOWN (unloaded position or undecided policy). */
    int unknownBoundaryCount();

    /** Boundary cells known to be BARRIER. */
    default int barrierBoundaryCount() {
        return boundaryCount() - passableBoundaryCount() - unknownBoundaryCount();
    }

    /**
     * Boundary cells that are a confirmed leak: known PASSABLE and with at least one ray that is
     * a known MISS (all cells along that ray are known PASSABLE up to the open boundary or the
     * ray is known to have no barrier). Such a cell can never be star-closed and can never join
     * A, in any completion of unknown cells. OPEN iff this count is positive.
     */
    int leakBoundaryCount();

    /**
     * Boundary cells whose leak/seal status is not settled: unknown-class cells plus known
     * PASSABLE cells that are not confirmed leaks (their unclosed rays are unknown). These keep
     * a group from being SEALED and, unless a confirmed leak exists, make it UNKNOWN.
     */
    default int unresolvedBoundaryCount() {
        return boundaryCount() - barrierBoundaryCount() - leakBoundaryCount();
    }

    /**
     * The B set as an immutable list. This can be large for a big cavity; it is intended for
     * diagnostics, shell-quality work and tests. Ordering is unspecified unless an implementation
     * documents otherwise.
     */
    List<BoundaryCell> boundary();
}
