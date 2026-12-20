package dev.starbeam.core.geometry;

/**
 * Fixed dimensions of one Starbeam sector ({@code 1024^3} blocks).
 *
 * <p>The design is intentionally constants-first: the first implementation targets exactly one
 * 1024^3 sector. Multi-sector support is an adapter/indexing concern and must not silently change
 * these dimensions.</p>
 *
 * <p>See {@code docs/02-starmap-and-column.md} and {@code docs/00-requirements-and-decisions.md}
 * (decision D-01) for the fine-page / coarse-cell interpretation.</p>
 */
public final class Geometry {
    private Geometry() {
    }

    /** Number of blocks along each axis of one sector. */
    public static final int SECTOR_SIZE = 1024;
    /** Number of blocks along each axis of a fine page (vanilla subchunk size). */
    public static final int FINE_SIZE = 16;
    /** Number of blocks along each axis of a coarse cell (assumed interpretation; see D-01). */
    public static final int COARSE_SIZE = 64;

    /** Fine pages per coarse cell along one axis. */
    public static final int FINE_PER_COARSE = COARSE_SIZE / FINE_SIZE;
    /** Fine pages per sector along one axis. */
    public static final int FINE_PAGES_PER_AXIS = SECTOR_SIZE / FINE_SIZE;
    /** Coarse cells per sector along one axis. */
    public static final int COARSE_CELLS_PER_AXIS = SECTOR_SIZE / COARSE_SIZE;

    /** Total fine pages in a sector: 64^3 = 262,144. */
    public static final int FINE_PAGE_COUNT = FINE_PAGES_PER_AXIS * FINE_PAGES_PER_AXIS * FINE_PAGES_PER_AXIS;
    /** Total coarse cells in a sector: 16^3 = 4,096. */
    public static final int COARSE_CELL_COUNT = COARSE_CELLS_PER_AXIS * COARSE_CELLS_PER_AXIS * COARSE_CELLS_PER_AXIS;
    /** Total block cells in a sector: 1024^3 = 2^30. */
    public static final long CELL_COUNT = (long) SECTOR_SIZE * SECTOR_SIZE * SECTOR_SIZE;

    /** Raw one-bit-per-cell presence bitmap size in bytes (no summaries, no metadata). */
    public static final long RAW_PRESENCE_BITMAP_BYTES = CELL_COUNT / 8L; // 134_217_728 = 128 MiB

    /** Bits in one fine page: 16^3 = 4,096. */
    public static final int FINE_PAGE_BITS = FINE_SIZE * FINE_SIZE * FINE_SIZE;
    /** Bits in one coarse cell: 64^3 = 262,144. */
    public static final int COARSE_CELL_BITS = COARSE_SIZE * COARSE_SIZE * COARSE_SIZE;

    /** Axis-aligned line count for one axis of a fine page: 16*16 = 256. */
    public static final int FINE_LINES_PER_AXIS = FINE_SIZE * FINE_SIZE;
    /** Axis-aligned line count for one axis of a coarse cell: 64*64 = 4,096. */
    public static final int COARSE_LINES_PER_AXIS = COARSE_SIZE * COARSE_SIZE;
    /** Axis-aligned line count for one axis of a whole sector: 1024*1024 = 1,048,576. */
    public static final int ROOT_LINES_PER_AXIS = SECTOR_SIZE * SECTOR_SIZE;

    private static final int COORD_MASK = SECTOR_SIZE - 1;

    /** @return true if all three coordinates are in {@code [0, 1024)}. */
    public static boolean inSector(int x, int y, int z) {
        return (x | y | z) >= 0 && x < SECTOR_SIZE && y < SECTOR_SIZE && z < SECTOR_SIZE;
    }

    /** Number of fine pages along each axis, 64. */
    public static int finePageCountPerAxis() {
        return FINE_PAGES_PER_AXIS;
    }

    /**
     * Index of the fine page containing a valid sector coordinate.
     *
     * <p>Layout mirrors {@link dev.starbeam.core.geometry.WorldPos#packed()}: x is fastest,
     * then z, then y. Result is in {@code [0, 64^3)}.</p>
     */
    public static int finePageIndex(int x, int y, int z) {
        return ((x >>> 4) & 63) | (((z >>> 4) & 63) << 6) | (((y >>> 4) & 63) << 12);
    }

    /** Index of the coarse cell containing a valid sector coordinate, in {@code [0, 16^3)}. */
    public static int coarseCellIndex(int x, int y, int z) {
        return ((x >>> 6) & 15) | (((z >>> 6) & 15) << 4) | (((y >>> 6) & 15) << 8);
    }

    /** Local x offset of a sector coordinate inside its fine page. */
    public static int fineLocalX(int x) {
        return x & (FINE_SIZE - 1);
    }

    /** Local y offset of a sector coordinate inside its fine page. */
    public static int fineLocalY(int y) {
        return y & (FINE_SIZE - 1);
    }

    /** Local z offset of a sector coordinate inside its fine page. */
    public static int fineLocalZ(int z) {
        return z & (FINE_SIZE - 1);
    }

    /** Local x offset of a sector coordinate inside its coarse cell. */
    public static int coarseLocalX(int x) {
        return x & (COARSE_SIZE - 1);
    }

    /** Local y offset of a sector coordinate inside its coarse cell. */
    public static int coarseLocalY(int y) {
        return y & (COARSE_SIZE - 1);
    }

    /** Local z offset of a sector coordinate inside its coarse cell. */
    public static int coarseLocalZ(int z) {
        return z & (COARSE_SIZE - 1);
    }

    /** Mask selecting the low ten bits of a sector coordinate. */
    public static int coordinateMask() {
        return COORD_MASK;
    }
}
