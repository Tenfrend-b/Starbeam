package dev.starbeam.paper.api;

/**
 * Immutable query result for one world position.
 * {@code PENDING}/{@code UNAVAILABLE} are lifecycle states, never a cell classification.
 *
 * <p>Starbeam 1.1 is tree-free: results carry the group id/size and (for non-A, passable cells)
 * the ids of the touching groups, but no root/anchor coordinates. {@code groupsTouching} is empty
 * for A cells, PENDING and UNAVAILABLE results.</p>
 */
public record SealQueryResult(
        SealVerdict verdict,
        String reason,
        long revision,
        long epoch,
        long observedRevision,
        long requiredRevision,
        int groupId,
        int groupSize,
        boolean a,
        boolean barrier,
        int columnHitMask,
        boolean allSixHit,
        int[] groupsTouching
) {
    public boolean isFresh() {
        return verdict == SealVerdict.SEALED || verdict == SealVerdict.OPEN;
    }

    public boolean isSealed() {
        return verdict == SealVerdict.SEALED;
    }
}
