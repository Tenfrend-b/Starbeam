package dev.starbeam.engine.runtime;

/**
 * Query result for a point in the current published state. Mirrors docs/04 §6.4:
 * Current(SEALED/OPEN) only when RUNNING + fresh; otherwise Pending or Unavailable.
 * PENDING is a lifecycle/visibility state, never a cell classification.
 */
public sealed interface SealQueryResult permits SealQueryResult.Current, SealQueryResult.Pending,
        SealQueryResult.Unavailable {

    String reason();

    long observedRevision();

    long requiredRevision();

    long epoch();

    /**
     * Fresh, current answer. Non-A cells are Current(OPEN) with a reason (TARGET_NOT_PASSABLE/NOT_STAR_CLOSED).
     * 1.1 is tree-free: there is no root/anchor; {@code firstCell} is only an opaque representative cell of
     * the group (the first member position), or -1 for non-A / dead groups.
     */
    record Current(String verdict, String reason, long observedRevision, long requiredRevision, long epoch,
                   int groupId, long firstCell, int groupSize, boolean a, boolean barrier,
                   int columnMask, boolean allSixHit, int[] groupsTouching, long revision)
            implements SealQueryResult {
    }

    record Pending(String reason, long observedRevision, long requiredRevision, long epoch)
            implements SealQueryResult {
    }

    record Unavailable(String reason, long observedRevision, long requiredRevision, long epoch)
            implements SealQueryResult {
    }
}
