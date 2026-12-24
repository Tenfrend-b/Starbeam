package dev.starbeam.engine;

import java.util.Arrays;

/**
 * Compact, cache-friendly A index for {@link SealEngine} (1.1 encoding).
 *
 * <p>The 1.1 engine has no tree: a value is {@code (tag << 32) | index}. In the Path B two-level
 * ownership prototype the tag is a page-local ownership block id (see {@link PageBlocks}) and the
 * index is the position of the cell inside that block's cell list; {@code blockOwner[tag]} resolves
 * the block's group. (During baseline rebuild / archive import validation the tag temporarily holds
 * a raw group id and is rewritten to the block id by the ownership rebuild.) The index lets a
 * removal swap-remove the cell in O(1) and keeps block, index and member views in lockstep. The
 * old arm-direction bits are gone.</p>
 *
 * <p>Pages with only a few A cells stay in a sparse primitive hash; once a page holds enough A
 * cells it is promoted to a page-local dense {@code long[4096]} array (32 KiB) so neighbour/label
 * probes become one array access. A page-local open-boundary contribution cache {@code c(p)} lives
 * beside the dense array for the lazy {@link SealEngine#isOpen(int)} verdict.</p>
 *
 * <p>Every change to the A set (new cell / removed cell) notifies the engine's page listener so
 * that maintained page topology can be invalidated lazily; updates of an existing cell's tag /
 * index (page re-partitioning, block ownership changes) do not change the A set and therefore do
 * not invalidate topology.</p>
 */
final class AIndex {
    private static final int PAGE_CELLS = 4096;
    /**
     * Promote a page from hash entries to a dense long[4096] once it holds this many A cells.
     * 24 cells cost ~3.4 KiB in the hash table but ~32 KiB dense; promotion is about latency, not
     * raw memory: from here a page has enough traffic to pay for the dense array.
     */
    private static final int PROMOTE_THRESHOLD = 24;

    @FunctionalInterface
    interface PageListener {
        void pageChanged(int page);
    }

    private final int pagesX;
    private final int pagesZ;
    private final int pageCountTotal;
    private final long[][] dense;
    /** Cached open-boundary contribution (0..6) per dense A cell; -1 = not computed. */
    private final byte[][] contribDense;
    private final LongList[] sparseMembers;
    private final int[] pageCount;
    private final LongLongMap sparse = new LongLongMap(1024);
    private PageListener pageListener;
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

    void setPageListener(PageListener listener) {
        this.pageListener = listener;
    }

    private void pageChanged(int page) {
        PageListener l = pageListener;
        if (l != null) {
            l.pageChanged(page);
        }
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

    int pagesTotal() {
        return pageCountTotal;
    }

    /** Number of A cells currently in a page. */
    int pageCount(int page) {
        return pageCount[page];
    }

    /**
     * Fast-load hook: installs an already-built dense page without per-cell listener/promotion
     * overhead. The caller owns the array and must fill every slot with either -1 or a valid value;
     * {@code count} is the number of non--1 slots. Used by fast snapshots whose block/local layout
     * was produced by the same engine.
     */
    void installDensePage(int page, long[] arr, int count) {
        dense[page] = arr;
        byte[] contrib = new byte[PAGE_CELLS];
        Arrays.fill(contrib, (byte) -1);
        contribDense[page] = contrib;
        sparseMembers[page] = null;
        pageCount[page] = count;
        size += count;
    }

    /** Internal dense page words (read/write; only for pages that are already promoted). */
    long[] densePage(int page) {
        return dense[page];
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

    /** True when this page keeps a per-cell c(p) cache (i.e. is promoted to the dense layout). */
    boolean hasContribCache(int page) {
        return contribDense[page] != null;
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
                pageChanged(page);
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
        pageChanged(page);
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
        // reset the table instead of making later absent-neighbour probes walk long tombstone chains.
        if (sparse.size() == 0) {
            sparse.clear();
        }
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
            pageChanged(page);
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
            int c = --pageCount[page];
            LongList members = sparseMembers[page];
            if (members != null) {
                int idx = members.indexOf(p);
                if (idx >= 0) {
                    members.removeSwap(idx);
                }
            }
            if (c == 0) {
                sparseMembers[page] = null;
            }
            if (sparse.size() == 0) {
                sparse.clear();
            }
            pageChanged(page);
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

    /**
     * Copies the local indices (x | z<<4 | y<<8) of all A cells in a page into {@code out}.
     * {@code out} must have room for {@link #pageCount(int)} entries. Returns the number copied.
     * Dense pages scan their 4096 slots; sparse pages walk their (kept exact) member list.
     */
    int collectPageLocals(int page, int[] out) {
        long[] arr = dense[page];
        if (arr != null) {
            int n = 0;
            for (int li = 0; li < PAGE_CELLS; li++) {
                if (arr[li] != -1L) {
                    out[n++] = li;
                }
            }
            return n;
        }
        LongList members = sparseMembers[page];
        if (members == null) {
            return 0;
        }
        return collectSparseLocals(members, out);
    }

    private static int collectSparseLocals(LongList members, int[] out) {
        long[] raw = members.raw();
        int n = 0;
        for (int i = 0, sz = members.size(); i < sz; i++) {
            out[n++] = localOf(raw[i]);
        }
        return n;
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
