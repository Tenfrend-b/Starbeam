package dev.starbeam.core.map;

import dev.starbeam.core.geometry.WorldPos;

/**
 * Revision-pinned sidecar for the full block-state identifiers needed by B metadata.
 *
 * <p>The occupancy snapshot ({@link StarMap}) deliberately stores only BARRIER / PASSABLE /
 * UNKNOWN classification bits; storing a 16-bit block-state id for every cell of a 1024^3 sector
 * would cost about 2 GiB. The integration layer (or a world mirror) supplies this separate view at
 * the same revision so the seal engine can record the block type of each B cell. Normal runtime
 * reads state ids only for B cells (and for applying change batches), never for the whole volume
 * through this interface.</p>
 *
 * <p>Implementations must not silently mix revisions. The reference oracle implements this
 * interface alongside {@link StarMap} for small test worlds.</p>
 */
public interface BlockStateView {

    /**
     * @return true iff the block state at {@code pos} is known in this view
     * @throws IllegalArgumentException if {@code pos} is outside the sector
     */
    boolean isKnown(WorldPos pos);

    /**
     * Returns the opaque block-state id at a known position.
     *
     * @throws IllegalStateException if the position is not known
     * @throws IllegalArgumentException if {@code pos} is outside the sector
     */
    int blockStateAt(WorldPos pos);
}
