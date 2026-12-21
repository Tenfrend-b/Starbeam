package dev.starbeam.platform.api;

/**
 * Immutable freshness-gated query result for one region-local position. Shape mirrors Paper's
 * {@code SealQueryResult}; Starbeam 1.1 is tree-free so results carry group id/size and, for non-A
 * passable cells, the ids of touching groups, but no root/anchor coordinates.
 *
 * <ul>
 *   <li>{@code verdict}: SEALED/OPEN are fresh classifications; PENDING/UNAVAILABLE are lifecycle states.</li>
 *   <li>{@code reason}: null for SEALED and for OPEN cells that are A; {@code TARGET_NOT_PASSABLE} for a
 *       BARRIER cell; {@code NOT_STAR_CLOSED} for a PASSABLE cell that is not star-closed; pending
 *       reasons include {@code RESCAN_PENDING}, {@code PENDING_BLOCK_CHANGES}, {@code TIMEOUT},
 *       {@code RESYNC_REQUIRED}, {@code STALE_REVISION}; unavailable reasons include
 *       {@code OUT_OF_DOMAIN}, {@code NOT_STARTED}, {@code ENGINE_FAILED}, {@code ENGINE_CLOSED}.</li>
 *   <li>{@code revision}/{@code epoch}: published state the answer is based on (the engine's published
 *       revision for SEALED/OPEN; the applied revision for PENDING/UNAVAILABLE, -1 before start).</li>
 *   <li>{@code observedRevision}: applied revision at answer time; {@code requiredRevision}: the
 *       accepted revision when a batch is accepted but not yet applied, observed itself when the
 *       batch has applied and only host finalization is due, otherwise at least observed+1 while
 *       host-notified changes are waiting or a rescan is due.</li>
 *   <li>{@code groupId}/{@code groupSize}: the air group for an A cell, else -1/0.</li>
 *   <li>{@code a}/{@code barrier}: whether the cell is an A (star-closed air) cell / a barrier block.</li>
 *   <li>{@code columnHitMask}: six-direction column hit mask (bit order +X,-X,+Y,-Y,+Z,-Z; 1=HIT);
 *       {@code allSixHit}: all six axis rays hit a barrier.</li>
 *   <li>{@code groupsTouching}: ids of groups whose boundary touches this non-A, non-barrier cell;
 *       empty for A cells, barrier cells, PENDING and UNAVAILABLE.</li>
 * </ul>
 */
public record PlatformQueryResult(
        PlatformVerdict verdict,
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
    public PlatformQueryResult {
        groupsTouching = groupsTouching == null ? new int[0] : groupsTouching;
    }

    /** True only for a fresh classification (SEALED or OPEN); PENDING/UNAVAILABLE are not fresh. */
    public boolean isFresh() {
        return verdict == PlatformVerdict.SEALED || verdict == PlatformVerdict.OPEN;
    }

    /** True only for a fresh SEALED answer; PENDING/UNAVAILABLE/OPEN are false. */
    public boolean isSealed() {
        return verdict == PlatformVerdict.SEALED;
    }

    public boolean isPending() {
        return verdict == PlatformVerdict.PENDING;
    }

    public boolean isUnavailable() {
        return verdict == PlatformVerdict.UNAVAILABLE;
    }
}
