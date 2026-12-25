package dev.starbeam.engine.brick;

/**
 * The only persistent copy of the voxel world: one bit per cell.
 *
 * <p>The bitmap is mutable only while an {@link StarbeamBrickEngine} is being constructed. It is
 * deliberately not exposed by the engine after construction; ordinary gameplay changes must go
 * through {@link StarbeamBrickEngine#setBlock(int, int, int, boolean)}.</p>
 */
public final class SolidBitmap {
    final int side;
    final int brickSize;
    final int bricksPerAxis;
    final int cellsPerBrick;
    final int wordsPerBrick;
    final int brickCount;
    final long[] words;

    private long solidCount;

    SolidBitmap(int side, int brickSize) {
        this.side = side;
        this.brickSize = brickSize;
        this.bricksPerAxis = side / brickSize;
        this.cellsPerBrick = brickSize * brickSize * brickSize;
        this.wordsPerBrick = (cellsPerBrick + 63) >>> 6;
        this.brickCount = bricksPerAxis * bricksPerAxis * bricksPerAxis;
        this.words = new long[Math.multiplyExact(brickCount, wordsPerBrick)];
    }

    public int side() {
        return side;
    }

    public int brickSize() {
        return brickSize;
    }

    public long solidCount() {
        return solidCount;
    }

    public boolean isSolid(int x, int y, int z) {
        checkCoordinate(x, y, z);
        return getFast(x, y, z);
    }

    boolean getFast(int x, int y, int z) {
        int brick = brickIndex(x / brickSize, y / brickSize, z / brickSize);
        int local = localIndex(x & (brickSize - 1), y & (brickSize - 1), z & (brickSize - 1));
        long bit = (long) brick * cellsPerBrick + local;
        return ((words[(int) (bit >>> 6)] >>> (int) (bit & 63)) & 1L) != 0L;
    }

    boolean getLocal(int brick, int local) {
        long bit = (long) brick * cellsPerBrick + local;
        return ((words[(int) (bit >>> 6)] >>> (int) (bit & 63)) & 1L) != 0L;
    }

    /** Sets one voxel. This is also the low-level write used after topology indexing. */
    public boolean set(int x, int y, int z, boolean solid) {
        checkCoordinate(x, y, z);
        int brick = brickIndex(x / brickSize, y / brickSize, z / brickSize);
        int local = localIndex(x & (brickSize - 1), y & (brickSize - 1), z & (brickSize - 1));
        long bit = (long) brick * cellsPerBrick + local;
        int wordIndex = (int) (bit >>> 6);
        long mask = 1L << (int) (bit & 63);
        long before = words[wordIndex];
        boolean old = (before & mask) != 0L;
        if (old != solid) {
            words[wordIndex] = solid ? (before | mask) : (before & ~mask);
            solidCount += solid ? 1 : -1;
        }
        return old;
    }

    /**
     * Fills the half-open box [x0,x1) x [y0,y1) x [z0,z1) with solid blocks.
     * Intended for world generators, not for gameplay edits.
     */
    public void fillBox(int x0, int y0, int z0, int x1, int y1, int z1) {
        if (x0 < 0 || y0 < 0 || z0 < 0 || x1 > side || y1 > side || z1 > side
                || x0 >= x1 || y0 >= y1 || z0 >= z1) {
            throw new IllegalArgumentException("Invalid fill box");
        }
        for (int z = z0; z < z1; z++) {
            for (int y = y0; y < y1; y++) {
                for (int x = x0; x < x1; x++) {
                    set(x, y, z, true);
                }
            }
        }
    }

    public int brickIndex(int bx, int by, int bz) {
        return bx + bricksPerAxis * (by + bricksPerAxis * bz);
    }

    public int localIndex(int lx, int ly, int lz) {
        return lx + brickSize * (ly + brickSize * lz);
    }

    private void checkCoordinate(int x, int y, int z) {
        if (x < 0 || y < 0 || z < 0 || x >= side || y >= side || z >= side) {
            throw new IndexOutOfBoundsException(
                    "Coordinate outside " + side + "^3 world: (" + x + "," + y + "," + z + ")");
        }
    }
}
