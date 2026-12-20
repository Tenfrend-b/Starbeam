package dev.starbeam.core.column;

import dev.starbeam.core.geometry.Direction;
import dev.starbeam.core.geometry.WorldPos;

import java.util.Objects;

/**
 * One directional affected-ray segment from a snapshot, corresponding to {@code Segment_s(p,d)}
 * in docs/01 §7 and docs/02 §5.5.
 *
 * <p>The segment starts at {@code p + d} (exclusive of the centre), contains {@code length} cells
 * in direction {@code direction}, and stops immediately before the first known BARRIER. UNKNOWN
 * cells do not truncate the segment and may be enumerated inside it. If {@code endsAtBarrier} is
 * true then {@code length < rayLength}; otherwise the segment reaches the open boundary (or is
 * empty at a boundary).</p>
 *
 * <p>{@code startInclusive} may be outside the sector when {@code rayLength == 0}; in that case
 * {@code length} is zero and the caller must not enumerate cells.</p>
 */
public record RaySegment(Direction direction, WorldPos startInclusive,
                         int length, int rayLength, boolean endsAtBarrier) {

    public RaySegment {
        Objects.requireNonNull(direction, "direction");
        Objects.requireNonNull(startInclusive, "startInclusive");
        if (rayLength < 0) {
            throw new IllegalArgumentException("rayLength must be non-negative: " + rayLength);
        }
        if (length < 0 || length > rayLength) {
            throw new IllegalArgumentException(
                    "length must be in [0, rayLength]: length=" + length + ", rayLength=" + rayLength);
        }
        if (endsAtBarrier != (length < rayLength)) {
            throw new IllegalArgumentException(
                    "endsAtBarrier must be exactly (length < rayLength): length=" + length
                            + ", rayLength=" + rayLength + ", endsAtBarrier=" + endsAtBarrier);
        }
    }

    public boolean isEmpty() {
        return length == 0;
    }
}
