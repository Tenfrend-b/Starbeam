package bench;

/**
 * Small immutable (x,y,z) key standing in for net.minecraft.core.BlockPos.
 * Hash/equals mimic BlockPos semantics closely enough for HashSet/ArrayDeque use:
 * identity = value triple, cached hash, no boxing of coordinates.
 */
public final class Pos {
    public final int x;
    public final int y;
    public final int z;
    private final int hash;

    public Pos(int x, int y, int z) {
        this.x = x;
        this.y = y;
        this.z = z;
        this.hash = (y + z * 31) * 31 + x;
    }

    @Override
    public int hashCode() {
        return hash;
    }

    @Override
    public boolean equals(Object o) {
        if (this == o) {
            return true;
        }
        if (!(o instanceof Pos p)) {
            return false;
        }
        return x == p.x && y == p.y && z == p.z;
    }

    /** BlockPos.asLong() layout: x (26 signed bits) | z (26) | y (12). */
    public static long pack(int x, int y, int z) {
        return ((long) (x & 0x3FFFFFF) << 38) | ((long) (z & 0x3FFFFFF) << 12) | (y & 0xFFFL);
    }

    public static int unpackX(long packed) {
        return (int) (packed >> 38);
    }

    public static int unpackZ(long packed) {
        return (int) ((packed << 26) >> 38);
    }

    public static int unpackY(long packed) {
        return (int) (packed & 0xFFFL);
    }

    public long asLong() {
        return pack(x, y, z);
    }

    /** BlockPos.of(long) inverse for the ranges this benchmark uses. */
    public static Pos of(long packed) {
        return new Pos(unpackX(packed), unpackY(packed), unpackZ(packed));
    }

    @Override
    public String toString() {
        return x + "," + y + "," + z;
    }
}
