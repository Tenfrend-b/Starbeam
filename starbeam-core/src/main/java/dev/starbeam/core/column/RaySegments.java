package dev.starbeam.core.column;

import dev.starbeam.core.geometry.Direction;

import java.util.List;
import java.util.Objects;

/**
 * The six directed segments needed to build the affected-candidate set of a block change.
 * Always contains exactly six entries in {@link Direction} bit order.
 */
public record RaySegments(List<RaySegment> inDirectionOrder) {

    public RaySegments {
        Objects.requireNonNull(inDirectionOrder, "inDirectionOrder");
        inDirectionOrder = List.copyOf(inDirectionOrder);
        if (inDirectionOrder.size() != Direction.COUNT) {
            throw new IllegalArgumentException(
                    "RaySegments must contain exactly 6 segments: " + inDirectionOrder.size());
        }
        for (int i = 0; i < Direction.COUNT; i++) {
            if (inDirectionOrder.get(i).direction().ordinal() != i) {
                throw new IllegalArgumentException(
                        "segments must be in Direction bit order at index " + i);
            }
        }
    }

    public RaySegment forDirection(Direction direction) {
        return inDirectionOrder.get(Objects.requireNonNull(direction, "direction").ordinal());
    }
}
