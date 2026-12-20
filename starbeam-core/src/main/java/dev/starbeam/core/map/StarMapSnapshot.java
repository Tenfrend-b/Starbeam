package dev.starbeam.core.map;

import dev.starbeam.core.column.RaySegments;
import dev.starbeam.core.geometry.Direction;
import dev.starbeam.core.geometry.WorldPos;

import java.util.OptionalInt;

/**
 * Revision-pinned read view with the directional ray primitives required by the seal engine.
 *
 * <p>This is the proposed extension described in docs/02 §9.2 and consumed by docs/03. The
 * production paged implementation is a later milestone; the test-only reference oracle implements
 * the same semantics for small volumes. All methods must read the same immutable snapshot.</p>
 */
public interface StarMapSnapshot extends StarMap {

    /**
     * Distance (in cells, starting at 1 for {@code origin + direction}) to the first known BARRIER
     * on the ray, skipping UNKNOWN cells. Empty if no known barrier lies before the boundary.
     *
     * @throws IllegalArgumentException if {@code origin} is outside the sector
     */
    OptionalInt nearestBarrierDistance(WorldPos origin, Direction direction);

    /**
     * The six directed segments from {@code origin}; see {@link dev.starbeam.core.column.RaySegment}.
     * The query excludes the origin cell itself.
     *
     * @throws IllegalArgumentException if {@code origin} is outside the sector
     */
    RaySegments raySegments(WorldPos origin);
}
