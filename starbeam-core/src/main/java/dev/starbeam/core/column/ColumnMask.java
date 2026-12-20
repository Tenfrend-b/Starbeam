package dev.starbeam.core.column;

import dev.starbeam.core.geometry.Direction;

import java.util.Objects;

/**
 * Immutable set of the six directed axes, encoded in the low six bits.
 *
 * <p>Bit order follows {@link Direction}: {@code +X, -X, +Y, -Y, +Z, -Z}. The constructor
 * rejects bits outside {@link Direction#ALL_MASK}.</p>
 */
public record ColumnMask(int bits) {

    public static final ColumnMask NONE = new ColumnMask(0);
    public static final ColumnMask ALL = new ColumnMask(Direction.ALL_MASK);

    public ColumnMask {
        if ((bits & ~Direction.ALL_MASK) != 0) {
            throw new IllegalArgumentException("ColumnMask uses only six direction bits: " + bits);
        }
    }

    public static ColumnMask of(Direction... directions) {
        Objects.requireNonNull(directions, "directions");
        int bits = 0;
        for (Direction direction : directions) {
            Objects.requireNonNull(direction, "direction");
            bits |= direction.bit();
        }
        return new ColumnMask(bits);
    }

    public static ColumnMask single(Direction direction) {
        return new ColumnMask(Objects.requireNonNull(direction, "direction").bit());
    }

    public boolean has(Direction direction) {
        return (bits & Objects.requireNonNull(direction, "direction").bit()) != 0;
    }

    public boolean isEmpty() {
        return bits == 0;
    }

    public boolean isAll() {
        return bits == Direction.ALL_MASK;
    }

    public int count() {
        return Integer.bitCount(bits);
    }

    public ColumnMask or(ColumnMask other) {
        return new ColumnMask(bits | other.bits);
    }

    public ColumnMask and(ColumnMask other) {
        return new ColumnMask(bits & other.bits);
    }

    /**
     * True iff both directions of every axis are present: all six bits set.
     */
    public boolean allAxesClosed() {
        return bits == Direction.ALL_MASK;
    }

    @Override
    public String toString() {
        return "ColumnMask[0b" + Integer.toBinaryString(0x40 | bits).substring(1) + "]";
    }
}
