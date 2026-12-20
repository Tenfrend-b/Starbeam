package dev.starbeam.engine;

import java.util.Arrays;

/**
 * Compact, cache-friendly A index for {@link SealEngine}.
 *
 * <p>Historical layout was one global open-addressing hash table (position -> group/dir/index):
 * every neighbour test in tree walks was a random probe into a 256 MB table for a 7.7M-cell
 * group, and JFR showed ~70% of all CPU samples in {@code LongLongMap.get}. This index keeps the
 * same 64-bit value but stores it in 16^3-page-local arrays once a page holds enough A cells
 * (dense pages, 32 KiB each), while pages with only a few A cells stay in a sparse primitive hash.
 * The 1024^3 domain is sparse in real SkyBlock worlds, so this respects the "small resident
 * structure" principle: a page allocates 32 KiB only when dense enough to benefit, and dense
 * lookups become one array access instead of a hash probe + modulo/mix.</p>
 *
 * <p>API is intentionally the subset of {@link LongLongMap} used by the engine. Missing entries
 * return {@code missing} / {@code false}; values are non-negative engine info words.</p>
 */
final class AIndex {
    private static final int PAGE_CELLS = 4096;
    /**
     * Promote a page from hash entries to a dense long[4096] once it holds this many A cells.
     * 24 cells cost ~3.4 KiB in the hash table but ~32 KiB dense; promotion is about latency, not
     * raw memory: from here a page has enough traffic to pay for the dense array. A full 1024^3
     * dense A world would still be capped by page-local allocation (only touched pages allocate).
     */
    private static final int PROMOTE_THRESHOLD = 24;

    private final int pagesX;
    private final int pagesZ;
    private final int pageCountTotal;
    private final long[][] dense;
    /** Cached open-boundary contribution (0..6) per dense A cell; -1 = not computed. */
    private final byte[][] contribDense;
    private final LongList[] sparseMembers;
    private final int[] pageCount;
    private final LongLongMap sparse = new LongLongMap(1024);
    private int size;
    private long promotions;
    private long denseLookups;
    private long sparseLookups;

    AIndex(BinaryStarMap map) {
        this.pagesX = map.pagesX();
        this.pagesZ = map.pagesZ();
        this.pageCountTotal = map.pagesTotal();
        this.dense = new long[pageCountTotal][];
        this.contribDense = new byte[pageCountTotal][];
        this.sparseMembers = new LongList[pageCountTotal];
        this.pageCount = new int[pageCountTotal];
    }

    int pageOf(long p) {
        // Compact page index: x-page fastest, then z, then y; identical to BinaryStarMap.pageIndex.
        int x = (int) p & 1023;
        int z = ((int) (p >>> 10)) & 1023;
        int y = ((int) (p >>> 20)) & 1023;
        return (((y >> 4) * pagesZ + (z >> 4)) * pagesX) + (x >> 4);
    }

    static int localOf(long p) {
        return ((int) p & 15) | (((int) (p >>> 10) & 15) << 4) | (((int) (p >>> 20) & 15) << 8);
    }

    int size() {
        return size;
    }

    /** Internal dense page words (read/write; only for pages that are already promoted). */
    long[] densePage(int page) {
        return dense[page];
    }

    byte[] contribPage(int page) {
        return contribDense[page];
    }

    /** Cached contribution, or -1 when the cell is sparse / not computed yet. */
    int getContrib(long p) {
        int page = pageOf(p);
        byte[] c = contribDense[page];
        if (c == null) {
            return -1;
        }
        return c[localOf(p)];
    }

    void setContrib(long p, int value) {
        int page = pageOf(p);
        byte[] c = contribDense[page];
        if (c != null) {
            c[localOf(p)] = (byte) value;
        }
    }

    void invalidateContrib(long p) {
        int page = pageOf(p);
        byte[] c = contribDense[page];
        if (c != null) {
            c[localOf(p)] = -1;
        }
    }

    boolean containsKey(long p) {
        int page = pageOf(p);
        long[] arr = dense[page];
        if (arr != null) {
            denseLookups++;
            return arr[localOf(p)] != -1L;
        }
        if (sparse.size() == 0) {
            return false;
        }
        sparseLookups++;
        return sparse.containsKey(p);
    }

    long get(long p, long missing) {
        int page = pageOf(p);
        long[] arr = dense[page];
        if (arr != null) {
            denseLookups++;
            long v = arr[localOf(p)];
            return v == -1L ? missing : v;
        }
        if (sparse.size() == 0) {
            return missing;
        }
        sparseLookups++;
        return sparse.get(p, missing);
    }

    void put(long p, long value) {
        int page = pageOf(p);
        int li = localOf(p);
        long[] arr = dense[page];
        if (arr != null) {
            if (arr[li] == -1L) {
                arr[li] = value;
                size++;
                pageCount[page]++;
            } else {
                arr[li] = value;
            }
            return;
        }
        long old = sparse.get(p, Long.MIN_VALUE);
        if (old != Long.MIN_VALUE) {
            sparse.put(p, value);
            return;
        }
        sparse.put(p, value);
        size++;
        int count = ++pageCount[page];
        LongList members = sparseMembers[page];
        if (members == null) {
            members = new LongList(8);
            sparseMembers[page] = members;
        }
        members.add(p);
        if (count >= PROMOTE_THRESHOLD) {
            promote(page);
        }
    }

    private void promote(int page) {
        long[] arr = new long[PAGE_CELLS];
        Arrays.fill(arr, -1L);
        LongList members = sparseMembers[page];
        if (members != null) {
            long[] raw = members.raw();
            int n = members.size();
            for (int i = 0; i < n; i++) {
                long q = raw[i];
                long v = sparse.remove(q);
                if (v != Long.MIN_VALUE) {
                    arr[localOf(q)] = v;
                }
            }
        }
        dense[page] = arr;
        byte[] contrib = new byte[PAGE_CELLS];
        Arrays.fill(contrib, (byte) -1);
        contribDense[page] = contrib;
        sparseMembers[page] = null;
        promotions++;
        // Deleted entries leave tombstones in the global sparse table. When no sparse cell remains,
        // reset the table instead of making later absent-neighbour probes walk long tombstone chains
        // (this was a measurable baseline cost before the fast size==0 checks).
        if (sparse.size() == 0) {
            sparse.clear();
        }
    }

    /**
     * Promotes a sparse page to a dense page even when its A count is below the usual threshold.
     * Large-removal tree repair needs dense arrays for every page of the affected group; forcing
     * only the touched boundary pages keeps curved shapes (sphere/egg/island) on the fast path
     * instead of falling back to a full rebuild for a handful of low-count pages.
     */
    long[] forceDense(int page) {
        long[] arr = dense[page];
        if (arr != null) {
            return arr;
        }
        if (pageCount[page] == 0) {
            return null;
        }
        promote(page);
        return dense[page];
    }

    long remove(long p) {
        int page = pageOf(p);
        int li = localOf(p);
        long[] arr = dense[page];
        if (arr != null) {
            long old = arr[li];
            if (old == -1L) {
                return Long.MIN_VALUE;
            }
            arr[li] = -1L;
            byte[] contrib = contribDense[page];
            if (contrib != null) {
                contrib[li] = -1;
            }
            size--;
            int c = --pageCount[page];
            if (c == 0) {
                dense[page] = null;
                contribDense[page] = null;
                sparseMembers[page] = null;
            }
            return old;
        }
        long old = sparse.remove(p);
        if (old != Long.MIN_VALUE) {
            size--;
            pageCount[page]--;
            if (sparse.size() == 0) {
                sparse.clear();
            }
        }
        return old;
    }

    void clear() {
        Arrays.fill(dense, null);
        Arrays.fill(contribDense, null);
        Arrays.fill(sparseMembers, null);
        Arrays.fill(pageCount, 0);
        sparse.clear();
        size = 0;
    }

    boolean forEach(LongLongMap.EntryVisitor visitor) {
        for (int page = 0; page < pageCountTotal; page++) {
            long[] arr = dense[page];
            if (arr == null) {
                continue;
            }
            int baseX = (page % pagesX) << 4;
            int rest = page / pagesX;
            int baseZ = (rest % pagesZ) << 4;
            int baseY = (rest / pagesZ) << 4;
            for (int li = 0; li < PAGE_CELLS; li++) {
                long v = arr[li];
                if (v == -1L) {
                    continue;
                }
                long p = BinaryStarMap.pack(baseX + (li & 15), baseY + ((li >>> 8) & 15),
                        baseZ + ((li >>> 4) & 15));
                if (!visitor.visit(p, v)) {
                    return false;
                }
            }
        }
        return sparse.forEach(visitor);
    }

    long promotions() {
        return promotions;
    }

    String statsLine() {
        return "AIndex[size=" + size + ", densePages=" + promotions + ", denseLookups=" + denseLookups
                + ", sparseLookups=" + sparseLookups + ", sparseSize=" + sparse.size() + "]";
    }
}
