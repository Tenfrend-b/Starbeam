package dev.starbeam.core.column;

import dev.starbeam.core.geometry.WorldPos;

/**
 * The single Column contract shared by every storage level and by the seal engine.
 *
 * <p>Implementations must answer for valid sector positions. The centre cell is excluded from all
 * six rays; see {@link ColumnResult} and {@code docs/01-formal-spec.md} §2.</p>
 */
@FunctionalInterface
public interface ColumnOracle {

    /**
     * Probes the six axial rays starting at the neighbour of {@code pos} in each direction.
     *
     * @param pos a position inside {@code [0, 1024)^3}
     * @throws IllegalArgumentException if {@code pos} is outside the sector
     */
    ColumnResult columnAt(WorldPos pos);

    default ColumnResult columnAt(int x, int y, int z) {
        return columnAt(new WorldPos(x, y, z));
    }
}
