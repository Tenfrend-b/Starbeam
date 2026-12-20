package dev.starbeam.seal.api;

/**
 * Verdict for a seal group at a particular revision.
 *
 * <p>{@link #SEALED} and {@link #OPEN} are verified facts about a snapshot revision.
 * SEALED means every boundary cell of the group is a known BARRIER. OPEN means a confirmed leak:
 * some boundary cell is a known PASSABLE cell with at least one fully known MISS ray, so it can
 * never become star-closed and the group cannot be sealed in any completion of the unknown cells.
 * Merely seeing a PASSABLE boundary cell with an UNKNOWN ray is not enough for OPEN: completing
 * that unknown area with barriers could make the cell star-closed and join A; such a group is
 * {@link #UNKNOWN}. {@link #UNKNOWN} also covers unloaded/unknown boundary cells and incomplete
 * policy. {@link #PENDING} means no verified verdict is available yet for the requested revision;
 * it is produced by the query/visibility layer and must not be treated as sealed.</p>
 */
public enum SealState {
    SEALED,
    OPEN,
    UNKNOWN,
    PENDING;

    /** True only for a verified, airtight verdict. */
    public boolean isSealed() {
        return this == SEALED;
    }
}
