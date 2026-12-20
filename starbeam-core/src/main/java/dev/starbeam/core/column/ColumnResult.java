package dev.starbeam.core.column;

import dev.starbeam.core.geometry.Direction;

import java.util.Objects;

/**
 * Result of a six-direction Column query.
 *
 * <p>{@code hits} and {@code unknown} must be disjoint. A direction absent from both is
 * {@link RayOutcome#MISS}. The queried centre cell is never part of any ray.</p>
 *
 * <p>Semantics are defined in {@code docs/01-formal-spec.md} §2:
 * HIT if any known BARRIER lies on the ray; otherwise UNKNOWN if any UNKNOWN cell lies on it;
 * otherwise MISS. The "known barrier wins over unknown" rule is intentional: a known barrier
 * anywhere on the ray proves that the ray contains a barrier regardless of unknown cells.</p>
 */
public record ColumnResult(ColumnMask hits, ColumnMask unknown) {

    public static final ColumnResult ALL_MISS = new ColumnResult(ColumnMask.NONE, ColumnMask.NONE);

    public ColumnResult {
        Objects.requireNonNull(hits, "hits");
        Objects.requireNonNull(unknown, "unknown");
        if ((hits.bits() & unknown.bits()) != 0) {
            throw new IllegalArgumentException(
                    "a direction cannot be both HIT and UNKNOWN: hits=" + hits + ", unknown=" + unknown);
        }
    }

    /** A fully known result: the given directions hit, every other direction misses. */
    public static ColumnResult known(ColumnMask hits) {
        return new ColumnResult(Objects.requireNonNull(hits, "hits"), ColumnMask.NONE);
    }

    /** A result with unknown directions and no known hits. */
    public static ColumnResult unknown(ColumnMask unknown) {
        return new ColumnResult(ColumnMask.NONE, Objects.requireNonNull(unknown, "unknown"));
    }

    public RayOutcome outcome(Direction direction) {
        Objects.requireNonNull(direction, "direction");
        if (hits.has(direction)) {
            return RayOutcome.HIT;
        }
        if (unknown.has(direction)) {
            return RayOutcome.UNKNOWN;
        }
        return RayOutcome.MISS;
    }

    public boolean hasUnknown() {
        return !unknown.isEmpty();
    }

    public boolean isFullyKnown() {
        return unknown.isEmpty();
    }

    /**
     * True iff all six directions are known HITs. This is a ray-only fact; a caller must still
     * check that the centre cell is a known PASSABLE cell before calling it star-closed.
     */
    public boolean allSixHit() {
        return hits.isAll() && unknown.isEmpty();
    }

    @Override
    public String toString() {
        return "ColumnResult[hits=" + hits + ", unknown=" + unknown + "]";
    }
}
