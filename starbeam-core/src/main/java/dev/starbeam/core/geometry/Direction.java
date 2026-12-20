package dev.starbeam.core.geometry;

import java.util.List;

/**
 * The six directed axis rays used by Column and by star-closure.
 *
 * <p>Ordinal / bit order is exactly {@code +X, -X, +Y, -Y, +Z, -Z}. A set of directions is encoded
 * as a six-bit mask; all six bits set is {@code 0b111111 == 63}, not 8. When compressed to one
 * bit per axis, "both directions hit" for all three axes is {@code 0b111 == 7}.</p>
 */
public enum Direction {
    POS_X(1, 0, 0, Axis.X, true),
    NEG_X(-1, 0, 0, Axis.X, false),
    POS_Y(0, 1, 0, Axis.Y, true),
    NEG_Y(0, -1, 0, Axis.Y, false),
    POS_Z(0, 0, 1, Axis.Z, true),
    NEG_Z(0, 0, -1, Axis.Z, false);

    /** Number of directed axis rays. */
    public static final int COUNT = 6;
    /** Mask with every direction bit set: 0b111111 = 63. */
    public static final int ALL_MASK = (1 << COUNT) - 1;

    private static final Direction[] VALUES = values();

    public final int dx;
    public final int dy;
    public final int dz;
    public final Axis axis;
    public final boolean positive;

    Direction(int dx, int dy, int dz, Axis axis, boolean positive) {
        this.dx = dx;
        this.dy = dy;
        this.dz = dz;
        this.axis = axis;
        this.positive = positive;
    }

    /** Bit for this direction in a Column mask. */
    public int bit() {
        return 1 << ordinal();
    }

    /** The direction pointing the opposite way along the same axis. */
    public Direction opposite() {
        return VALUES[ordinal() ^ 1];
    }

    /** Mask containing both directions of an axis. */
    public static int axisMask(Axis axis) {
        return switch (axis) {
            case X -> POS_X.bit() | NEG_X.bit();
            case Y -> POS_Y.bit() | NEG_Y.bit();
            case Z -> POS_Z.bit() | NEG_Z.bit();
        };
    }

    /** Returns the positive or negative direction of the given axis. */
    public static Direction of(Axis axis, boolean positive) {
        return switch (axis) {
            case X -> positive ? POS_X : NEG_X;
            case Y -> positive ? POS_Y : NEG_Y;
            case Z -> positive ? POS_Z : NEG_Z;
        };
    }

    /** Unmodifiable list in bit order. */
    public static List<Direction> all() {
        return List.of(VALUES);
    }
}
