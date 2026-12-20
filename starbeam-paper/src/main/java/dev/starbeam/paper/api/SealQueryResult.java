package dev.starbeam.paper.api;

/**
 * Immutable query result for one world position.
 * {@code PENDING}/{@code UNAVAILABLE} are lifecycle states, never a cell classification.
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
        int rootX, int rootY, int rootZ,
        int anchorX, int anchorY, int anchorZ,
        boolean a,
        boolean barrier,
        int columnHitMask,
        boolean allSixHit
) {
    public boolean isFresh() {
        return verdict == SealVerdict.SEALED || verdict == SealVerdict.OPEN;
    }

    public boolean isSealed() {
        return verdict == SealVerdict.SEALED;
    }
}
