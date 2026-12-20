package dev.starbeam.seal.api;

import dev.starbeam.core.geometry.WorldPos;
import dev.starbeam.core.version.Revision;

import java.util.List;
import java.util.Optional;

/**
 * An immutable, internally consistent view of all seal groups at one revision.
 *
 * <p>A position belongs to at most one group: exactly when it is a cell of A. Positions that are
 * barriers, unknown, or ordinary open air outside A have no group. Group state must be read
 * together with {@link #revision()}; if the caller needs a newer world revision, it must wait for a
 * snapshot at least that new (or treat the answer as PENDING). See docs/04.</p>
 */
public interface SealSnapshot {

    Revision revision();

    /** All groups in this snapshot. The list is immutable. */
    List<SealGroupView> groups();

    /**
     * Returns the group whose A contains {@code pos}, or empty if the position is not a member of
     * any group at this revision.
     */
    Optional<SealGroupView> groupAt(WorldPos pos);

    default Optional<SealGroupView> groupAt(int x, int y, int z) {
        return groupAt(new WorldPos(x, y, z));
    }
}
