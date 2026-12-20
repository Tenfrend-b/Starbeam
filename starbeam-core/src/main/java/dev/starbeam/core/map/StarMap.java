package dev.starbeam.core.map;

import dev.starbeam.core.block.SealClass;
import dev.starbeam.core.block.SealPolicy;
import dev.starbeam.core.column.ColumnOracle;
import dev.starbeam.core.geometry.WorldPos;
import dev.starbeam.core.version.Revision;

/**
 * Read-only view of a StarMap snapshot.
 *
 * <p>Writers are owned by the structure worker; the public contract is this read view plus
 * {@link ColumnOracle}. The production paged implementation is a later milestone; the test-only
 * reference model in {@code starbeam-reference} implements the same semantics for small volumes.</p>
 *
 * <p>The star map stores classification only ({@code BARRIER}/{@code PASSABLE}/{@code UNKNOWN}),
 * not full block-state ids. Block types for B metadata come from a separate, revision-pinned
 * {@link BlockStateView}; see docs/02 and the interface decision in docs/00.</p>
 */
public interface StarMap extends ColumnOracle {

    /**
     * Classification of one cell in this snapshot. Returns {@link SealClass#UNKNOWN} for an
     * unloaded/unknown page or when the policy cannot classify the state.
     *
     * @throws IllegalArgumentException if {@code pos} is outside the sector
     */
    SealClass sealClassAt(WorldPos pos);

    /** Revision at which this view was verified/published. */
    Revision revision();

    /** The block semantic policy that was active for this snapshot. */
    SealPolicy sealPolicy();
}
