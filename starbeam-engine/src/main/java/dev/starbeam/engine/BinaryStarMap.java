package dev.starbeam.engine;

import dev.starbeam.core.geometry.Direction;

import java.util.Arrays;

/**
 * Binary, fully resident 1024^3 StarMap (ADR-006/007/008).
 *
 * <p>Every cell is either PASSABLE or BARRIER. There is no UNKNOWN. Pages are 16^3 and
 * have three states: ALL_BARRIER (default), ALL_PASSABLE, MIXED (a 512-byte PASSABLE bitmap,
 * 1 = PASSABLE). Only MIXED pages allocate storage.</p>
 *
 * <p>Root line summaries keep only minBarrier/maxBarrier per axis line (32-bit in the design;
 * this implementation uses two shorts per line). They are derived data and can be rebuilt.</p>
 *
 * <p>This class is a single-writer mutable store. {@link SealEngine} owns the writer; callers
 * that need a stable read must use its published view/snapshot conventions.</p>
 */
public final class BinaryStarMap {
    public static final int SIZE = 1024;
    public static final int MASK = SIZE - 1;
    public static final int PAGE = 16;
    public static final int PAGES_PER_AXIS = SIZE / PAGE; // 64
    public static final int PAGE_COUNT = PAGES_PER_AXIS * PAGES_PER_AXIS * PAGES_PER_AXIS;

    public static final byte ALL_BARRIER = 0;
    public static final byte ALL_PASSABLE = 1;
    public static final byte MIXED = 2;

    private static final int NONE = 1024;
    private static final short NO_MIN = 1024;
    private static final short NO_MAX = -1;

    private final int sizeX;
    private final int sizeY;
    private final int sizeZ;
    private final int pagesX;
    private final int pagesY;
    private final int pagesZ;
    private final int pagesTotal;
    private final long totalCells;
    /** Page state. 0 = ALL_BARRIER, 1 = ALL_PASSABLE, 2 = MIXED. Compact page order: x fastest, then z, then y. */
    private final byte[] pageState;
    /** PASSABLE bitmaps (1 = PASSABLE) for MIXED pages, indexed by compact page id. */
    private final long[][] mixed;
    /** Barrier min/max along each axis line. X line=y*sizeZ+z; Y=x*sizeZ+z; Z=x*sizeY+y. */
    private final short[] minX;
    private final short[] maxX;
    private final short[] minY;
    private final short[] maxY;
    private final short[] minZ;
    private final short[] maxZ;
    private long barrierCount;
    private long passableCount;

    public BinaryStarMap() {
        this(SIZE, SIZE, SIZE);
    }

    /**
     * Creates a domain with independent X/Y/Z extents. Extents are 16..1024; values are rounded up
     * to the 16-cell page granularity (the physical storage granularity). Packed positions keep the
     * 10-bit x/z/y layout, so 1024 remains the maximum per axis while smaller maps only allocate the
     * pages, root-line summaries and A-index structures they actually use.
     */
    public BinaryStarMap(int requestedX, int requestedY, int requestedZ) {
        int sx = Math.max(16, Math.min(SIZE, ((requestedX + 15) >>> 4) << 4));
        int sy = Math.max(16, Math.min(SIZE, ((requestedY + 15) >>> 4) << 4));
        int sz = Math.max(16, Math.min(SIZE, ((requestedZ + 15) >>> 4) << 4));
        this.sizeX = sx;
        this.sizeY = sy;
        this.sizeZ = sz;
        this.pagesX = sx >>> 4;
        this.pagesY = sy >>> 4;
        this.pagesZ = sz >>> 4;
        this.pagesTotal = pagesX * pagesY * pagesZ;
        this.totalCells = (long) sx * sy * sz;
        this.pageState = new byte[pagesTotal];
        this.mixed = new long[pagesTotal][];
        this.minX = new short[sy * sz];
        this.maxX = new short[sy * sz];
        this.minY = new short[sx * sz];
        this.maxY = new short[sx * sz];
        this.minZ = new short[sx * sy];
        this.maxZ = new short[sx * sy];
        // Default is ALL_BARRIER per ADR-006; a baseline loader explicitly fills PASSABLE pages.
        // The page state is all-barrier, so every line summary must describe a full barrier line
        // (min=0, max=size-1) right away. Leaving the empty sentinel here would make later
        // removeBarrierFromSummary calls skip the rescan and leave stale extents behind.
        fillAllBarrierSummary();
        // Default pages are ALL_BARRIER, so the initial counts must reflect a full barrier domain.
        barrierCount = totalCells;
        passableCount = 0;
    }

    public int sizeX() { return sizeX; }
    public int sizeY() { return sizeY; }
    public int sizeZ() { return sizeZ; }
    public int pagesX() { return pagesX; }
    public int pagesY() { return pagesY; }
    public int pagesZ() { return pagesZ; }
    public int pagesTotal() { return pagesTotal; }
    public long totalCells() { return totalCells; }

    /** Per-map domain check. Static {@link #inBounds(int,int,int)} remains the 1024 maximum-layout check. */
    public boolean contains(int x, int y, int z) {
        return (x | y | z) >= 0 && x < sizeX && y < sizeY && z < sizeZ;
    }

    public boolean contains(long p) {
        return (p & ~0x3FFF_FFFFL) == 0L && contains(px(p), py(p), pz(p));
    }

    // ------------------------------------------------------------------
    // packing helpers (layout matches core WorldPos: x low, z, y high)
    // ------------------------------------------------------------------
    public static int pack(int x, int y, int z) {
        return (x & 1023) | ((z & 1023) << 10) | ((y & 1023) << 20);
    }

    public static int px(long p) {
        return (int) (p & 1023L);
    }

    public static int pz(long p) {
        return (int) ((p >>> 10) & 1023L);
    }

    public static int py(long p) {
        return (int) ((p >>> 20) & 1023L);
    }

    /** Signed direction from a to adjacent b, or -1 if not adjacent. */
    public static int dirBetween(int ax, int ay, int az, int bx, int by, int bz) {
        int dx = bx - ax;
        int dy = by - ay;
        int dz = bz - az;
        if (dx == 1 && dy == 0 && dz == 0) return 0;
        if (dx == -1 && dy == 0 && dz == 0) return 1;
        if (dx == 0 && dy == 1 && dz == 0) return 2;
        if (dx == 0 && dy == -1 && dz == 0) return 3;
        if (dx == 0 && dy == 0 && dz == 1) return 4;
        if (dx == 0 && dy == 0 && dz == -1) return 5;
        return -1;
    }

    public static int dirBetween(long a, long b) {
        return dirBetween(px(a), py(a), pz(a), px(b), py(b), pz(b));
    }

    public static long offset(long p, int dir) {
        int x = px(p), y = py(p), z = pz(p);
        switch (dir) {
            case 0: x++; break;
            case 1: x--; break;
            case 2: y++; break;
            case 3: y--; break;
            case 4: z++; break;
            case 5: z--; break;
            default: throw new IllegalArgumentException("bad direction " + dir);
        }
        if (!inBounds(x, y, z)) {
            return -1L; // out-of-domain neighbour: never wrap around to the opposite face
        }
        return pack(x, y, z);
    }

    public static boolean inBounds(int x, int y, int z) {
        return (x | y | z) >= 0 && x < SIZE && y < SIZE && z < SIZE;
    }

    public static boolean inBounds(long p) {
        // Packed positions use at most 30 bits; anything above that is not a domain position.
        if ((p & ~0x3FFF_FFFFL) != 0L) {
            return false;
        }
        return inBounds(px(p), py(p), pz(p));
    }

    /** True iff a and b are 6-adjacent domain positions. */
    public static boolean isAdjacent(long a, long b) {
        if (!inBounds(a) || !inBounds(b)) {
            return false;
        }
        return dirBetween(a, b) >= 0;
    }

    /** Compact page id: x-page fastest, then z-page, then y-page. */
    public int pageIndex(int x, int y, int z) {
        return (((y >> 4) * pagesZ + (z >> 4)) * pagesX) + (x >> 4);
    }

    public int pageIndex(long p) {
        return pageIndex(px(p), py(p), pz(p));
    }

    private static int localIndex(int x, int y, int z) {
        return ((y & 15) << 8) | ((z & 15) << 4) | (x & 15);
    }

    // ------------------------------------------------------------------
    // lifecycle / baseline
    // ------------------------------------------------------------------
    /**
     * Fills every root line summary with the extents of an all-barrier domain: [0, size-1].
     * This is O(lines), not O(volume), so the constructor and resets stay cheap even at 1024^3.
     */
    private void fillAllBarrierSummary() {
        Arrays.fill(minX, (short) 0);
        Arrays.fill(maxX, (short) (sizeX - 1));
        Arrays.fill(minY, (short) 0);
        Arrays.fill(maxY, (short) (sizeY - 1));
        Arrays.fill(minZ, (short) 0);
        Arrays.fill(maxZ, (short) (sizeZ - 1));
    }

    /** Fills every root line summary with the empty sentinel (no barrier on any line). O(lines). */
    private void fillNoBarrierSummary() {
        Arrays.fill(minX, NO_MIN);
        Arrays.fill(maxX, NO_MAX);
        Arrays.fill(minY, NO_MIN);
        Arrays.fill(maxY, NO_MAX);
        Arrays.fill(minZ, NO_MIN);
        Arrays.fill(maxZ, NO_MAX);
    }

    /**
     * Reinitialises the whole domain to PASSABLE (open vacuum) with no barriers.
     * This is the baseline start for a void/skyblock world; every page becomes ALL_PASSABLE.
     */
    public void resetAllPassable() {
        Arrays.fill(pageState, ALL_PASSABLE);
        Arrays.fill(mixed, null);
        fillNoBarrierSummary();
        barrierCount = 0;
        passableCount = totalCells;
    }

    /** Reinitialises the whole domain to BARRIER (storage default). */
    public void resetAllBarrier() {
        Arrays.fill(pageState, ALL_BARRIER);
        Arrays.fill(mixed, null);
        fillAllBarrierSummary();
        barrierCount = totalCells;
        passableCount = 0;
    }

    public long barrierCount() {
        return barrierCount;
    }

    public long passableCount() {
        return passableCount;
    }

    // ------------------------------------------------------------------
    // archive / bulk accessors (SBM v2 and tests)
    // ------------------------------------------------------------------
    /** Maximum number of 16^3 pages for the maximum 1024^3 domain (262,144). */
    public static int pageCount() {
        return PAGE_COUNT;
    }

    /** Reads the raw page state: 0 ALL_BARRIER, 1 ALL_PASSABLE, 2 MIXED. */
    public byte pageStateAt(int page) {
        return pageState[page];
    }

    /** Copies all page states (262,144 bytes). */
    public byte[] copyPageStates() {
        return Arrays.copyOf(pageState, pagesTotal);
    }

    /**
     * Internal PASSABLE bitmap words of a MIXED page (1 = PASSABLE). The returned array must be
     * treated as read-only by callers (the writer only reads it).
     *
     * @return the 64 words, or null when the page is not MIXED
     */
    public long[] mixedWordsReadOnly(int page) {
        return mixed[page];
    }

    /**
     * Replaces the whole page content (used by the SBM v2 reader after it has validated the
     * archive). The arrays become owned by this map. Recomputes counts and root line summaries.
     */
    public void installPages(byte[] states, long[][] mixedPages) {
        if (states == null || states.length != pagesTotal) {
            throw new IllegalArgumentException("page state array must have " + pagesTotal + " entries");
        }
        if (mixedPages == null || mixedPages.length != pagesTotal) {
            throw new IllegalArgumentException("mixed page array must have " + pagesTotal + " entries");
        }
        // Validate everything before mutating this map so a rejected archive leaves the previous
        // pages, counts and summaries fully intact instead of half-installed and inconsistent.
        long barrier = 0;
        for (int i = 0; i < pagesTotal; i++) {
            byte st = states[i];
            if (st == MIXED) {
                long[] w = mixedPages[i];
                if (w == null || w.length != 64) {
                    throw new IllegalArgumentException("MIXED page " + i + " needs 64 words");
                }
                for (long word : w) {
                    barrier += 64 - Long.bitCount(word);
                }
            } else if (st == ALL_BARRIER) {
                barrier += 4096;
            } else if (st != ALL_PASSABLE) {
                throw new IllegalArgumentException("invalid page state " + st + " at page " + i);
            }
        }
        System.arraycopy(states, 0, pageState, 0, pagesTotal);
        Arrays.fill(mixed, null);
        for (int i = 0; i < pagesTotal; i++) {
            if (states[i] == MIXED) {
                mixed[i] = mixedPages[i];
            }
        }
        barrierCount = barrier;
        passableCount = totalCells - barrier;
        rebuildSummariesFromPages();
    }

    /**
     * Fast-snapshot variant of {@link #installPages}: the six root line-summary arrays are supplied
     * alongside the validated pages, so the O(lines) summary reconstruction is skipped. This is the
     * same derived data a normal map has; the snapshot carries it solely to make cold load fast.
     */
    void installPagesWithSummaries(byte[] states, long[][] mixedPages, short[] summaries) {
        if (states == null || states.length != pagesTotal) {
            throw new IllegalArgumentException("page state array must have " + pagesTotal + " entries");
        }
        if (mixedPages == null || mixedPages.length != pagesTotal) {
            throw new IllegalArgumentException("mixed page array must have " + pagesTotal + " entries");
        }
        int lenX = sizeY * sizeZ;
        int lenY = sizeX * sizeZ;
        int lenZ = sizeX * sizeY;
        int expected = 2 * (lenX + lenY + lenZ);
        if (summaries == null || summaries.length != expected) {
            throw new IllegalArgumentException("summary array must have " + expected + " shorts");
        }
        long barrier = 0;
        for (int i = 0; i < pagesTotal; i++) {
            byte st = states[i];
            if (st == MIXED) {
                long[] w = mixedPages[i];
                if (w == null || w.length != 64) {
                    throw new IllegalArgumentException("MIXED page " + i + " needs 64 words");
                }
                for (long word : w) {
                    barrier += 64 - Long.bitCount(word);
                }
            } else if (st == ALL_BARRIER) {
                barrier += 4096;
            } else if (st != ALL_PASSABLE) {
                throw new IllegalArgumentException("invalid page state " + st + " at page " + i);
            }
        }
        System.arraycopy(states, 0, pageState, 0, pagesTotal);
        Arrays.fill(mixed, null);
        for (int i = 0; i < pagesTotal; i++) {
            if (states[i] == MIXED) {
                mixed[i] = mixedPages[i];
            }
        }
        barrierCount = barrier;
        passableCount = totalCells - barrier;
        int at = 0;
        System.arraycopy(summaries, at, minX, 0, lenX);
        at += lenX;
        System.arraycopy(summaries, at, maxX, 0, lenX);
        at += lenX;
        System.arraycopy(summaries, at, minY, 0, lenY);
        at += lenY;
        System.arraycopy(summaries, at, maxY, 0, lenY);
        at += lenY;
        System.arraycopy(summaries, at, minZ, 0, lenZ);
        at += lenZ;
        System.arraycopy(summaries, at, maxZ, 0, lenZ);
    }

    /** Copies the six root line-summary arrays in order minX,maxX,minY,maxY,minZ,maxZ. */
    short[] copyLineSummaries() {
        int lenX = sizeY * sizeZ;
        int lenY = sizeX * sizeZ;
        int lenZ = sizeX * sizeY;
        short[] out = new short[2 * (lenX + lenY + lenZ)];
        int at = 0;
        System.arraycopy(minX, 0, out, at, lenX);
        at += lenX;
        System.arraycopy(maxX, 0, out, at, lenX);
        at += lenX;
        System.arraycopy(minY, 0, out, at, lenY);
        at += lenY;
        System.arraycopy(maxY, 0, out, at, lenY);
        at += lenY;
        System.arraycopy(minZ, 0, out, at, lenZ);
        at += lenZ;
        System.arraycopy(maxZ, 0, out, at, lenZ);
        return out;
    }

    /**
     * Recomputes all root min/max summaries from the current pages. Used after bulk install.
     * Uniform domains (all barrier or all passable, as tracked by the counts) are restored with a
     * direct O(lines) fill; otherwise for sparse maps (no ALL_BARRIER page) it visits only barrier
     * bits of MIXED pages, and maps with ALL_BARRIER pages scan axis lines through page states
     * (still no per-cell loop).
     */
    public void rebuildSummariesFromPages() {
        // Every mutator keeps barrierCount in lockstep with the pages, so a uniform domain has a
        // known summary without walking pages or lines: all-barrier lines are [0, size-1], and an
        // all-passable domain has no barrier lines. This keeps a defensive rebuild O(lines) (a
        // couple of array fills) for the 1024^3 default/reset cases instead of ~1s of page walks.
        if (barrierCount == 0) {
            fillNoBarrierSummary();
            return;
        }
        if (barrierCount == totalCells) {
            fillAllBarrierSummary();
            return;
        }
        fillNoBarrierSummary();
        boolean anyAllBarrier = false;
        for (byte s : pageState) {
            if (s == ALL_BARRIER) {
                anyAllBarrier = true;
                break;
            }
        }
        if (!anyAllBarrier) {
            // Sparse-friendly: only barrier bits in MIXED pages contribute.
            for (int pi = 0; pi < pagesTotal; pi++) {
                if (pageState[pi] != MIXED) {
                    continue;
                }
                long[] words = mixed[pi];
                int bx = (pi % pagesX) << 4;
                int rest = pi / pagesX;
                int bz = (rest % pagesZ) << 4;
                int by = (rest / pagesZ) << 4;
                for (int wi = 0; wi < 64; wi++) {
                    long word = words[wi];
                    if (word == -1L) {
                        continue;
                    }
                    for (int bit = 0; bit < 64; bit++) {
                        if ((word & (1L << bit)) == 0L) {
                            int li = (wi << 6) | bit;
                            int x = bx + (li & 15);
                            int z = bz + ((li >>> 4) & 15);
                            int y = by + ((li >>> 8) & 15);
                            addBarrierToSummary(x, y, z);
                        }
                    }
                }
            }
            return;
        }
        // Dense/default-barrier fallback: scan lines using page states (no per-cell loops for
        // uniform pages).
        for (int y = 0; y < sizeY; y++) {
            for (int z = 0; z < sizeZ; z++) {
                scanLineSummary(0, y, z);
            }
        }
        for (int x = 0; x < sizeX; x++) {
            for (int z = 0; z < sizeZ; z++) {
                scanLineSummary(1, x, z);
            }
        }
        for (int x = 0; x < sizeX; x++) {
            for (int y = 0; y < sizeY; y++) {
                scanLineSummary(2, x, y);
            }
        }
    }

    private void scanLineSummary(int axis, int u, int v) {
        int lo = -1;
        int hi = -1;
        int blocks = axis == 0 ? pagesX : axis == 1 ? pagesY : pagesZ;
        for (int block = 0; block < blocks; block++) {
            int base = block << 4;
            int pi;
            if (axis == 0) {
                pi = (((u >> 4) * pagesZ + (v >> 4)) * pagesX) + block; // x=block
            } else if (axis == 1) {
                pi = ((block * pagesZ + (v >> 4)) * pagesX) + (u >> 4); // y=block
            } else {
                pi = (((v >> 4) * pagesZ + block) * pagesX) + (u >> 4); // z=block; u=x, v=y
            }
            byte st = pageState[pi];
            if (st == ALL_PASSABLE) {
                continue;
            }
            if (st == ALL_BARRIER) {
                if (lo < 0) {
                    lo = base;
                }
                hi = base + 15;
                continue;
            }
            for (int k = 0; k < 16; k++) {
                int coord = base + k;
                boolean barrier;
                if (axis == 0) {
                    barrier = isBarrier(coord, u, v);
                } else if (axis == 1) {
                    barrier = isBarrier(u, coord, v);
                } else {
                    barrier = isBarrier(u, v, coord);
                }
                if (barrier) {
                    if (lo < 0) {
                        lo = coord;
                    }
                    hi = coord;
                }
            }
        }
        if (axis == 0) {
            int line = u * sizeZ + v;
            minX[line] = (short) (lo < 0 ? NO_MIN : lo);
            maxX[line] = (short) (hi < 0 ? NO_MAX : hi);
        } else if (axis == 1) {
            int line = u * sizeZ + v;
            minY[line] = (short) (lo < 0 ? NO_MIN : lo);
            maxY[line] = (short) (hi < 0 ? NO_MAX : hi);
        } else {
            int line = u * sizeY + v;
            minZ[line] = (short) (lo < 0 ? NO_MIN : lo);
            maxZ[line] = (short) (hi < 0 ? NO_MAX : hi);
        }
    }

    // ------------------------------------------------------------------
    // cell access
    // ------------------------------------------------------------------
    public boolean isBarrier(int x, int y, int z) {
        if (!contains(x, y, z)) {
            // Outside the domain is open vacuum, never a barrier.
            return false;
        }
        int pi = pageIndex(x, y, z);
        byte st = pageState[pi];
        if (st == ALL_BARRIER) {
            return true;
        }
        if (st == ALL_PASSABLE) {
            return false;
        }
        long[] words = mixed[pi];
        int li = localIndex(x, y, z);
        return (words[li >>> 6] & (1L << (li & 63))) == 0L;
    }

    public boolean isBarrier(long p) {
        return isBarrier(px(p), py(p), pz(p));
    }

    public boolean isPassable(int x, int y, int z) {
        return !isBarrier(x, y, z);
    }

    public boolean isPassable(long p) {
        return !isBarrier(p);
    }

    /**
     * Sets a cell to BARRIER or PASSABLE. Updates page bits and root line extrema.
     *
     * @return the previous state (true = BARRIER)
     */
    public boolean setBarrier(int x, int y, int z, boolean barrier) {
        if (!contains(x, y, z)) {
            throw new IllegalArgumentException("outside domain: " + x + "," + y + "," + z);
        }
        boolean old = isBarrier(x, y, z);
        if (old == barrier) {
            return old;
        }
        int pi = pageIndex(x, y, z);
        int li = localIndex(x, y, z);
        byte st = pageState[pi];
        long[] words;
        if (st == ALL_BARRIER) {
            words = new long[64];
            // PASSABLE bitmap: 0 = barrier, so ALL_BARRIER starts as all zero bits.
            mixed[pi] = words;
            pageState[pi] = MIXED;
        } else if (st == ALL_PASSABLE) {
            words = new long[64];
            Arrays.fill(words, -1L); // every cell PASSABLE; barrier bits will be cleared below
            mixed[pi] = words;
            pageState[pi] = MIXED;
        } else {
            words = mixed[pi];
        }
        int wi = li >>> 6;
        long bit = 1L << (li & 63);
        if (barrier) {
            words[wi] &= ~bit; // 0 = barrier in the PASSABLE bitmap
        } else {
            words[wi] |= bit;
        }
        // Keep pages canonical when they become uniform again: a MIXED page must have at least
        // one barrier and one passable cell. Without this, the live map could hold an all-0/all--1
        // MIXED page while an archive round-trip canonicalizes it to ALL_BARRIER/ALL_PASSABLE, making
        // byte-level verify against the live map report a false content mismatch.
        if (words[wi] == 0L || words[wi] == -1L) {
            long expect = words[wi];
            boolean uniform = true;
            for (int k = 0; k < 64; k++) {
                if (words[k] != expect) {
                    uniform = false;
                    break;
                }
            }
            if (uniform) {
                pageState[pi] = expect == 0L ? ALL_BARRIER : ALL_PASSABLE;
                mixed[pi] = null;
            }
        }
        if (barrier) {
            barrierCount++;
            passableCount--;
            addBarrierToSummary(x, y, z);
        } else {
            barrierCount--;
            passableCount++;
            removeBarrierFromSummary(x, y, z);
        }
        return old;
    }

    private void addBarrierToSummary(int x, int y, int z) {
        int lx = y * sizeZ + z;
        if (x < (minX[lx] & 0xFFFF)) minX[lx] = (short) x;
        if (x > maxX[lx]) maxX[lx] = (short) x;
        int ly = x * sizeZ + z;
        if (y < (minY[ly] & 0xFFFF)) minY[ly] = (short) y;
        if (y > maxY[ly]) maxY[ly] = (short) y;
        int lz = x * sizeY + y;
        if (z < (minZ[lz] & 0xFFFF)) minZ[lz] = (short) z;
        if (z > maxZ[lz]) maxZ[lz] = (short) z;
    }

    private void removeBarrierFromSummary(int x, int y, int z) {
        int lx = y * sizeZ + z;
        if (x == (minX[lx] & 0xFFFF)) minX[lx] = scanMin(0, x, y, z);
        if (x == maxX[lx]) maxX[lx] = scanMax(0, x, y, z);
        int ly = x * sizeZ + z;
        if (y == (minY[ly] & 0xFFFF)) minY[ly] = scanMin(1, x, y, z);
        if (y == maxY[ly]) maxY[ly] = scanMax(1, x, y, z);
        int lz = x * sizeY + y;
        if (z == (minZ[lz] & 0xFFFF)) minZ[lz] = scanMin(2, x, y, z);
        if (z == maxZ[lz]) maxZ[lz] = scanMax(2, x, y, z);
    }

    private short scanMin(int axis, int x, int y, int z) {
        if (axis == 0) {
            for (int i = 0; i < sizeX; i++) {
                if (isBarrier(i, y, z)) return (short) i;
            }
        } else if (axis == 1) {
            for (int i = 0; i < sizeY; i++) {
                if (isBarrier(x, i, z)) return (short) i;
            }
        } else {
            for (int i = 0; i < sizeZ; i++) {
                if (isBarrier(x, y, i)) return (short) i;
            }
        }
        return NO_MIN;
    }

    private short scanMax(int axis, int x, int y, int z) {
        if (axis == 0) {
            for (int i = sizeX - 1; i >= 0; i--) {
                if (isBarrier(i, y, z)) return (short) i;
            }
        } else if (axis == 1) {
            for (int i = sizeY - 1; i >= 0; i--) {
                if (isBarrier(x, i, z)) return (short) i;
            }
        } else {
            for (int i = sizeZ - 1; i >= 0; i--) {
                if (isBarrier(x, y, i)) return (short) i;
            }
        }
        return NO_MAX;
    }

    // ------------------------------------------------------------------
    // summaries / Column
    // ------------------------------------------------------------------
    public int minX(int y, int z) {
        return minX[y * sizeZ + z] & 0xFFFF;
    }

    public int maxX(int y, int z) {
        return maxX[y * sizeZ + z];
    }

    public int minY(int x, int z) {
        return minY[x * sizeZ + z] & 0xFFFF;
    }

    public int maxY(int x, int z) {
        return maxY[x * sizeZ + z];
    }

    public int minZ(int x, int y) {
        return minZ[x * sizeY + y] & 0xFFFF;
    }

    public int maxZ(int x, int y) {
        return maxZ[x * sizeY + y];
    }

    /**
     * Six-direction Column result for one cell. The centre cell is excluded.
     *
     * @return hitMask in [0, 63] with bit order +X, -X, +Y, -Y, +Z, -Z; 1 = HIT.
     */
    public int columnMask(int x, int y, int z) {
        if (!contains(x, y, z)) {
            throw new IllegalArgumentException("outside domain: " + x + "," + y + "," + z);
        }
        int m = 0;
        if (maxX(y, z) > x) m |= 1;
        if (minX(y, z) < x) m |= 2;
        if (maxY(x, z) > y) m |= 4;
        if (minY(x, z) < y) m |= 8;
        if (maxZ(x, y) > z) m |= 16;
        if (minZ(x, y) < z) m |= 32;
        return m;
    }

    public int columnMask(long p) {
        return columnMask(px(p), py(p), pz(p));
    }

    /** A PASSABLE cell is star-closed iff every axis has a barrier on both sides. */
    public boolean allSixHit(int x, int y, int z) {
        if (!contains(x, y, z)) {
            return false;
        }
        return minX(y, z) < x && maxX(y, z) > x
                && minY(x, z) < y && maxY(x, z) > y
                && minZ(x, y) < z && maxZ(x, y) > z;
    }

    public boolean allSixHit(long p) {
        return allSixHit(px(p), py(p), pz(p));
    }

    /** True iff the cell currently belongs to A (PASSABLE and six-direction HIT). */
    public boolean isStarClosed(int x, int y, int z) {
        return isPassable(x, y, z) && allSixHit(x, y, z);
    }

    public boolean isStarClosed(long p) {
        return isStarClosed(px(p), py(p), pz(p));
    }

    /** Distance in cells from origin+direction to the first barrier, or -1 if none. */
    public int nearestBarrierDistance(int x, int y, int z, int dir) {
        int dx, dy, dz;
        switch (dir) {
            case 0: dx = 1; dy = 0; dz = 0; break;
            case 1: dx = -1; dy = 0; dz = 0; break;
            case 2: dx = 0; dy = 1; dz = 0; break;
            case 3: dx = 0; dy = -1; dz = 0; break;
            case 4: dx = 0; dy = 0; dz = 1; break;
            case 5: dx = 0; dy = 0; dz = -1; break;
            default: throw new IllegalArgumentException("bad direction " + dir);
        }
        int cx = x + dx, cy = y + dy, cz = z + dz;
        int d = 1;
        while (contains(cx, cy, cz)) {
            if (isBarrier(cx, cy, cz)) {
                return d;
            }
            cx += dx;
            cy += dy;
            cz += dz;
            d++;
        }
        return -1;
    }

    public int nearestBarrierDistance(long p, int dir) {
        return nearestBarrierDistance(px(p), py(p), pz(p), dir);
    }

    /**
     * Six directed passable segments from origin (excluding origin), each {startOffset, endOffset}
     * inclusive, in cells relative to origin; {-1,-1} for an empty ray. A segment ends immediately
     * before the first barrier or at the domain boundary. Order: +X,-X,+Y,-Y,+Z,-Z.
     */
    public int[][] raySegments(int x, int y, int z) {
        if (!contains(x, y, z)) {
            throw new IllegalArgumentException("outside domain: " + x + "," + y + "," + z);
        }
        int[][] out = new int[6][];
        int[] dxs = {1, -1, 0, 0, 0, 0};
        int[] dys = {0, 0, 1, -1, 0, 0};
        int[] dzs = {0, 0, 0, 0, 1, -1};
        for (int d = 0; d < 6; d++) {
            int cx = x + dxs[d], cy = y + dys[d], cz = z + dzs[d];
            int start = -1, end = -1, off = 1;
            while (contains(cx, cy, cz)) {
                if (isBarrier(cx, cy, cz)) {
                    break;
                }
                if (start < 0) {
                    start = off;
                }
                end = off;
                cx += dxs[d];
                cy += dys[d];
                cz += dzs[d];
                off++;
            }
            out[d] = start < 0 ? new int[]{-1, -1} : new int[]{start, end};
        }
        return out;
    }

    public int[][] raySegments(long p) {
        return raySegments(px(p), py(p), pz(p));
    }

    /** Barrier min/max line values exposed for baseline construction. */
    public int lineMin(int axis, int u, int v) {
        return switch (axis) {
            case 0 -> minX(u, v);
            case 1 -> minY(u, v);
            case 2 -> minZ(u, v);
            default -> throw new IllegalArgumentException();
        };
    }

    public int lineMax(int axis, int u, int v) {
        return switch (axis) {
            case 0 -> maxX(u, v);
            case 1 -> maxY(u, v);
            case 2 -> maxZ(u, v);
            default -> throw new IllegalArgumentException();
        };
    }

    public static Direction direction(int index) {
        return Direction.all().get(index);
    }

    /** Engine-level diagnostic dump of page usage. */
    public String pageStats() {
        int allBarrier = 0, allPassable = 0, mixedPages = 0;
        for (byte s : pageState) {
            if (s == ALL_BARRIER) allBarrier++;
            else if (s == ALL_PASSABLE) allPassable++;
            else mixedPages++;
        }
        return "pages=" + pagesTotal + " allBarrier=" + allBarrier + " allPassable=" + allPassable
                + " mixed=" + mixedPages + " barrierCells=" + barrierCount;
    }
}
