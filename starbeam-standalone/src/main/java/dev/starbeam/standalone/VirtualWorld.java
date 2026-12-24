package dev.starbeam.standalone;

import dev.starbeam.engine.BinaryStarMap;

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
    /** Replaced atomically on a full-world map sync, so make the array reference safely published. */
    private volatile BitSet[] layers;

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

    /**
     * Replaces this world's classification inside a map-sized slice with the classification of
     * {@code map}. Map origin (0,0,0) is placed at world position (originX, originY, originZ).
     *
     * <p>This is the bulk counterpart of the per-cell map-diff used by archive loads: it reads the
     * map's page states / MIXED passable words directly instead of calling {@link #isBarrier} for
     * every cell. For a passable-default world that is the 1&nbsp;GiB 1024^3 domain, which used to
     * be ~1.07B page lookups before any region could become visible after a cold load. Pages that
     * are uniform only touch full bit ranges; MIXED pages walk their set exception bits.</p>
     *
     * <p>The replacement is atomic with respect to failures during the bitmap build: nothing in
     * this world is modified until the whole slice has been derived in {@code slice} bitmaps.
     * A full-world slice is installed by replacing the layer array; a sub-slice is merged into the
     * existing layers in place without disturbing cells outside the slice.</p>
     *
     * @throws IllegalArgumentException when the map slice does not fit in this world
     */
    public synchronized void replaceRegionFromMap(BinaryStarMap map, int originX, int originY, int originZ) {
        if (map == null) {
            throw new IllegalArgumentException("map required");
        }
        int sx = map.sizeX();
        int sy = map.sizeY();
        int sz = map.sizeZ();
        if (originX < 0 || originY < 0 || originZ < 0
                || originX + sx > sizeX || originY + sy > sizeY || originZ + sz > sizeZ) {
            throw new IllegalArgumentException("map slice " + sx + "x" + sy + "x" + sz + " at ("
                    + originX + "," + originY + "," + originZ + ") does not fit world "
                    + sizeX + "x" + sizeY + "x" + sizeZ);
        }
        int wordsPerLayer = (sx * sz + 63) >>> 6;
        int pagesX = sx >>> 4;
        int pagesY = sy >>> 4;
        int pagesZ = sz >>> 4;
        BitSet[] slice = new BitSet[sy];
        // One 16-layer Y page slab at a time keeps the transient word buffers tiny (~2 MiB at
        // 1024^2 per layer) while still reading the map's pages in cache-friendly page order.
        long[][] block = new long[16][];
        for (int py = 0; py < pagesY; py++) {
            for (int ly = 0; ly < 16; ly++) {
                block[ly] = null;
            }
            for (int pz = 0; pz < pagesZ; pz++) {
                for (int px = 0; px < pagesX; px++) {
                    int pi = map.pageIndex(px << 4, py << 4, pz << 4);
                    byte st = map.pageStateAt(pi);
                    if (st == BinaryStarMap.ALL_BARRIER || st == BinaryStarMap.ALL_PASSABLE) {
                        // Exception bit = barrier XOR defaultBarrier.
                        boolean allExceptions = st == BinaryStarMap.ALL_BARRIER ? !defaultBarrier : defaultBarrier;
                        if (!allExceptions) {
                            continue;
                        }
                        int pageX = px << 4;
                        for (int ly = 0; ly < 16; ly++) {
                            long[] w = block[ly];
                            if (w == null) {
                                w = new long[wordsPerLayer];
                                block[ly] = w;
                            }
                            int zBase = pz << 4;
                            for (int lz = 0; lz < 16; lz++) {
                                setBitRange(w, (zBase + lz) * sx + pageX, 16);
                            }
                        }
                    } else if (st == BinaryStarMap.MIXED) {
                        long[] pw = map.mixedWordsReadOnly(pi);
                        if (pw == null) {
                            throw new IllegalStateException("MIXED page " + pi + " has no bitmap");
                        }
                        int pageX = px << 4;
                        for (int ly = 0; ly < 16; ly++) {
                            long[] w = block[ly];
                            for (int g = 0; g < 4; g++) {
                                long packed = pw[(ly << 2) | g];
                                for (int r = 0; r < 4; r++) {
                                    int mask = (int) ((packed >>> (r * 16)) & 0xFFFFL);
                                    int exc = defaultBarrier ? mask : (~mask & 0xFFFF);
                                    if (exc == 0) {
                                        continue;
                                    }
                                    if (w == null) {
                                        w = new long[wordsPerLayer];
                                        block[ly] = w;
                                    }
                                    int base = ((pz << 4) + (g << 2) + r) * sx + pageX;
                                    if (exc == 0xFFFF) {
                                        setBitRange(w, base, 16);
                                    } else {
                                        while (exc != 0) {
                                            int b = Integer.numberOfTrailingZeros(exc);
                                            int bit = base + b;
                                            w[bit >>> 6] |= 1L << (bit & 63);
                                            exc &= exc - 1;
                                        }
                                    }
                                }
                            }
                        }
                    } else {
                        throw new IllegalStateException("invalid page state " + st + " at page " + pi);
                    }
                }
            }
            for (int ly = 0; ly < 16; ly++) {
                if (block[ly] != null) {
                    slice[(py << 4) + ly] = BitSet.valueOf(block[ly]);
                }
            }
        }
        boolean fullWorld = originX == 0 && originY == 0 && originZ == 0
                && sx == sizeX && sy == sizeY && sz == sizeZ;
        if (fullWorld) {
            this.layers = slice;
            return;
        }
        for (int ly = 0; ly < sy; ly++) {
            int wy = originY + ly;
            BitSet src = slice[ly];
            BitSet dst = layers[wy];
            if (dst == null && src == null) {
                continue;
            }
            if (dst != null) {
                for (int lz = 0; lz < sz; lz++) {
                    int base = (originZ + lz) * sizeX + originX;
                    dst.clear(base, base + sx);
                }
            }
            if (src != null) {
                if (dst == null) {
                    dst = new BitSet(sizeX * sizeZ);
                    layers[wy] = dst;
                }
                int i = src.nextSetBit(0);
                while (i >= 0) {
                    int z = i / sx;
                    int x = i - z * sx;
                    dst.set((originZ + z) * sizeX + originX + x);
                    i = src.nextSetBit(i + 1);
                }
            }
        }
    }

    /** Sets {@code len} consecutive bits starting at bit index {@code from}. */
    private static void setBitRange(long[] words, int from, int len) {
        int to = from + len;
        int wi = from >>> 6;
        int wj = (to - 1) >>> 6;
        long first = -1L << (from & 63);
        int endBits = to & 63;
        long last = endBits == 0 ? -1L : (1L << endBits) - 1L;
        if (wi == wj) {
            words[wi] |= first & last;
            return;
        }
        words[wi] |= first;
        for (int i = wi + 1; i < wj; i++) {
            words[i] = -1L;
        }
        words[wj] |= last;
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
