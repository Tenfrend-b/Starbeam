package dev.starbeam.standalone;

import java.util.BitSet;

/**
 * Minecraft-free virtual voxel world: a dense {@code BARRIER}/{@code PASSABLE} grid addressed by
 * world coordinates {@code [0, sizeX) x [0, sizeY) x [0, sizeZ)}.
 *
 * <p>This is the standalone counterpart of the Paper world: it is the authoritative "real world"
 * that direct edits and event-style edits mutate, while each region keeps its own {@code BinaryStarMap}
 * that may lag behind while a worker batch is queued (the ABA / stale-SEALED hazard the bridge's
 * quiescence guard protects against). Only classification is stored (one bit per cell, split into one
 * {@link BitSet} per Y layer so the full 1024^3 maximum fits); block names are synthesized for
 * archive B metadata.</p>
 *
 * <p><b>Two storage conventions.</b> A normal world is <em>passable by default</em> (air) and its
 * bit set marks barriers — this is what the small room/benchmark worlds and all {@code geometries}
 * use. A world can instead be <em>barrier by default</em> ({@link #barrierCube}, used for the R512
 * torus extreme: 1,073,741,824 cells minus ~2.5M A cells are barrier). In both conventions the bit
 * set stores only <em>exceptions</em> to the default, so the mostly-barrier 1024^3 torus world only
 * allocates the 32 Y layers that actually contain A cells. {@link #forEachException} visits the
 * exception cells (barriers in a normal world, passable A cells in a barrier-default world) and is
 * what the region baseline scan uses, so neither convention ever iterates all 1024^3 cells.</p>
 *
 * <p>Sizes must be multiples of 16 and at most 1024 per axis (the engine page granularity and the
 * packed-coordinate maximum). {@code --grid 1024} works for a sparse/passable-default world, but a
 * fully touched 1024^3 world is 128 MiB, so pass a suitable {@code -Xmx}.</p>
 */
public final class VirtualWorld {
    private final String name;
    private final int sizeX;
    private final int sizeY;
    private final int sizeZ;
    private final boolean defaultBarrier;
    private final long totalCells;
    /**
     * One bitset per Y layer; bit index within a layer = z * sizeX + x. A set bit means the cell is
     * an EXCEPTION to {@link #defaultBarrier}: barrier in a passable-default world (the common
     * case), passable in a barrier-default world (the R512 torus).
     */
    private final BitSet[] layers;

    /** Normal world: passable (air) by default; its bit set marks barriers. */
    public VirtualWorld(String name, int sizeX, int sizeY, int sizeZ) {
        this(name, sizeX, sizeY, sizeZ, false);
    }

    /**
     * @param defaultBarrier false: all cells passable (air) until set barrier; true: all cells
     *                       barrier (solid) until set passable — only the exceptions are stored
     */
    public VirtualWorld(String name, int sizeX, int sizeY, int sizeZ, boolean defaultBarrier) {
        if (name == null || name.isBlank()) {
            throw new IllegalArgumentException("world name required");
        }
        this.name = name;
        this.sizeX = validateExtent(sizeX, "x");
        this.sizeY = validateExtent(sizeY, "y");
        this.sizeZ = validateExtent(sizeZ, "z");
        this.defaultBarrier = defaultBarrier;
        this.totalCells = (long) this.sizeX * this.sizeY * this.sizeZ;
        this.layers = new BitSet[this.sizeY];
    }

    private static int validateExtent(int v, String axis) {
        if (v < 16 || v > 1024 || (v & 15) != 0) {
            throw new IllegalArgumentException("world " + axis + " extent must be a multiple of 16 in 16..1024, got " + v);
        }
        return v;
    }

    /** Creates a cube world with all cells passable (air). */
    public static VirtualWorld cube(String name, int side) {
        return new VirtualWorld(name, side, side, side, false);
    }

    /** Creates a cube world with all cells barrier (solid); use setBarrier(..., false) to carve air. */
    public static VirtualWorld barrierCube(String name, int side) {
        return new VirtualWorld(name, side, side, side, true);
    }

    public String name() {
        return name;
    }

    public int sizeX() {
        return sizeX;
    }

    public int sizeY() {
        return sizeY;
    }

    public int sizeZ() {
        return sizeZ;
    }

    public long totalCells() {
        return totalCells;
    }

    /** True when the default classification is barrier (only passable exceptions are stored). */
    public boolean defaultBarrier() {
        return defaultBarrier;
    }

    public boolean inBounds(int x, int y, int z) {
        return x >= 0 && y >= 0 && z >= 0 && x < sizeX && y < sizeY && z < sizeZ;
    }

    private void requireInBounds(int x, int y, int z) {
        if (!inBounds(x, y, z)) {
            throw new IndexOutOfBoundsException("(" + x + "," + y + "," + z + ") outside world "
                    + sizeX + "x" + sizeY + "x" + sizeZ);
        }
    }

    private int layerIndex(int x, int z) {
        return z * sizeX + x;
    }

    /** True when the world cell is a barrier (stone); passable (air) otherwise. */
    public boolean isBarrier(int x, int y, int z) {
        requireInBounds(x, y, z);
        BitSet layer = layers[y];
        boolean exception = layer != null && layer.get(layerIndex(x, z));
        return exception != defaultBarrier;
    }

    /**
     * Sets one world cell to barrier or passable.
     *
     * @return the previous classification
     */
    public boolean setBarrier(int x, int y, int z, boolean barrier) {
        requireInBounds(x, y, z);
        BitSet layer = layers[y];
        int i = layerIndex(x, z);
        boolean previousException = layer != null && layer.get(i);
        boolean previous = previousException != defaultBarrier;
        // The bit means "differs from default": barrier is the exception in a passable-default
        // world, passable is the exception in a barrier-default world.
        boolean exceptionWanted = barrier != defaultBarrier;
        if (previousException != exceptionWanted) {
            if (exceptionWanted) {
                if (layer == null) {
                    layer = new BitSet(sizeX * sizeZ);
                    layers[y] = layer;
                }
                layer.set(i);
            } else {
                layer.clear(i);
            }
        }
        return previous;
    }

    /** Block name used as group-archive B metadata: {@code stone} for barriers, {@code air} otherwise. */
    public String blockName(int x, int y, int z) {
        return isBarrier(x, y, z) ? "stone" : "air";
    }

    public long barrierCount() {
        long exceptions = exceptionCount();
        return defaultBarrier ? totalCells - exceptions : exceptions;
    }

    /** Number of cells that differ from the default classification. */
    public long exceptionCount() {
        long n = 0;
        for (BitSet layer : layers) {
            if (layer != null) {
                n += layer.cardinality();
            }
        }
        return n;
    }

    /** Resets every cell to the default classification (passable for a normal world, barrier for a barrier-default world). */
    public void clear() {
        for (int y = 0; y < layers.length; y++) {
            layers[y] = null;
        }
    }

    /** Visitor over exception cells (barriers in a passable-default world; passable A cells in a barrier-default world). */
    @FunctionalInterface
    public interface ExceptionVisitor {
        void visit(int x, int y, int z);
    }

    /**
     * Visits only the exception cells (O(exception count + words scanned)): barriers for a normal
     * passable-default world, passable cells for a barrier-default world. The region baseline scan
     * uses this, so a mostly-barrier 1024^3 torus world only touches its ~2.5M A cells instead of
     * all ~1.07B cells.
     */
    public void forEachException(ExceptionVisitor visitor) {
        for (int y = 0; y < sizeY; y++) {
            BitSet layer = layers[y];
            if (layer == null) {
                continue;
            }
            int i = layer.nextSetBit(0);
            while (i >= 0) {
                visitor.visit(i % sizeX, y, i / sizeX);
                if (i == Integer.MAX_VALUE) {
                    break;
                }
                i = layer.nextSetBit(i + 1);
            }
        }
    }

    /** Visitor over barrier world positions (only set bits are visited). */
    @FunctionalInterface
    public interface BarrierVisitor {
        void visit(int x, int y, int z);
    }

    /**
     * Visits every barrier cell of a passable-default world; O(barrier count + words scanned).
     * Not supported for a barrier-default world (that would visit up to 1024^3 cells); use
     * {@link #forEachException} there (visits the passable exceptions).
     */
    public void forEachBarrier(BarrierVisitor visitor) {
        if (defaultBarrier) {
            throw new IllegalStateException("forEachBarrier on a barrier-default world would visit up to 1024^3 cells; "
                    + "use forEachException() (passable exceptions) or setBarrier/isBarrier");
        }
        for (int y = 0; y < sizeY; y++) {
            BitSet layer = layers[y];
            if (layer == null) {
                continue;
            }
            int i = layer.nextSetBit(0);
            while (i >= 0) {
                visitor.visit(i % sizeX, y, i / sizeX);
                if (i == Integer.MAX_VALUE) {
                    break;
                }
                i = layer.nextSetBit(i + 1);
            }
        }
    }

    @Override
    public String toString() {
        return "VirtualWorld[" + name + " " + sizeX + "x" + sizeY + "x" + sizeZ
                + " default=" + (defaultBarrier ? "barrier" : "passable")
                + " barriers=" + barrierCount() + " exceptions=" + exceptionCount() + "]";
    }
}
