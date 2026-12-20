package dev.starbeam.core.geometry;

import java.util.Objects;

/**
 * An integer position in one 1024^3 sector.
 *
 * <p>The record deliberately permits out-of-sector values so that {@link #offset(Direction)} can be
 * used at the boundary and the caller can inspect {@link #isInSector()}. Packing and storage
 * indices require a valid in-sector position.</p>
 *
 * <p>Packed layout (30 bits, low to high): {@code x[9:0] | z[19:10] | y[29:20]}. This makes x the
 * fastest coordinate, then z, then y; it is identical to the linear cell index
 * {@code x + 1024*(z + 1024*y)}.</p>
 */
public record WorldPos(int x, int y, int z) {

    public static WorldPos of(int x, int y, int z) {
        return new WorldPos(x, y, z);
    }

    /** @return true iff all coordinates lie in {@code [0, 1024)}. */
    public boolean isInSector() {
        return Geometry.inSector(x, y, z);
    }

    /** Returns the neighbour in the given direction; may be outside the sector. */
    public WorldPos offset(Direction direction) {
        return new WorldPos(x + direction.dx, y + direction.dy, z + direction.dz);
    }

    /** Returns the position shifted by raw offsets; may be outside the sector. */
    public WorldPos offset(int dx, int dy, int dz) {
        return new WorldPos(x + dx, y + dy, z + dz);
    }

    public int coordinate(Axis axis) {
        return switch (axis) {
            case X -> x;
            case Y -> y;
            case Z -> z;
        };
    }

    /** Packs a valid sector position into 30 bits. */
    public long packed() {
        requireInSector();
        return ((long) z << 10) | ((long) y << 20) | x;
    }

    /** Linear cell index in {@code [0, 2^30)}; same layout as {@link #packed()}. */
    public int linearIndex() {
        requireInSector();
        return (z << 10) | (y << 20) | x;
    }

    /** Decodes a 30-bit packed position. */
    public static WorldPos fromPacked(long packed) {
        if ((packed & ~0x3FFF_FFFFL) != 0L) {
            throw new IllegalArgumentException("not a 30-bit sector position: " + packed);
        }
        int x = (int) (packed & 1023L);
        int z = (int) ((packed >>> 10) & 1023L);
        int y = (int) ((packed >>> 20) & 1023L);
        return new WorldPos(x, y, z);
    }

    /**
     * @throws IllegalArgumentException if this position is outside {@code [0, 1024)^3}
     */
    public void requireInSector() {
        if (!isInSector()) {
            throw new IllegalArgumentException("position outside 1024^3 sector: " + this);
        }
    }

    /** Index of the fine page containing this position; requires an in-sector position. */
    public int finePageIndex() {
        requireInSector();
        return Geometry.finePageIndex(x, y, z);
    }

    /** Index of the coarse cell containing this position; requires an in-sector position. */
    public int coarseCellIndex() {
        requireInSector();
        return Geometry.coarseCellIndex(x, y, z);
    }

    @Override
    public String toString() {
        return "(" + x + ", " + y + ", " + z + ")";
    }

    /** Null-safe convenience used in validation code. */
    public static WorldPos requireNonNull(WorldPos pos, String name) {
        return Objects.requireNonNull(pos, name);
    }
}
