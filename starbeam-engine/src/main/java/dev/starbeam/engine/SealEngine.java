package dev.starbeam.engine;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

/**
 * Binary seal-group engine, Starbeam 1.1: <b>tree-free flood / page-topology engine</b>.
 *
 * <h2>Data model</h2>
 * <ul>
 *   <li>{@code A} = PASSABLE cells with six-direction HIT. Groups are the 6-connected components of
 *       A (unchanged from 1.0).</li>
 *   <li>There is no tree, no root/anchor, no arm direction. The A index stores only
 *       {@code (group, memberIndex)} per A cell, and every live group owns a member-position
 *       list.</li>
 *   <li>Every 16<sup>3</sup> page can lazily maintain its <em>local topology</em>
 *       ({@link PageTopology}): the 6-connected components of A restricted to that page (1..8
 *       components), their sizes/labels, and - derived on the fly from labels - cross-page
 *       adjacency. Pages with one local component are "single cavity" (including partial / edge
 *       pages); pages with 9+ local components are {@code COMPLEX} and expose no graph nodes
 *       (floods degrade to per-cell traversal there); pages of small groups are never maintained
 *       and floods use a cell-level fallback.</li>
 * </ul>
 *
 * <h2>Mutation</h2>
 * <ul>
 *   <li><b>A+</b>: find connected components among the newly created A cells; create one group per
 *       component; scan the new cells' 6-neighbours for A-A contacts and union adjacent groups;
 *       merge member lists into a preferred base group. No flood, no B materialisation, no page
 *       topology rebuild (changed pages are just invalidated).</li>
 *   <li><b>A-</b>: detach removed cells with O(1) member swap-removes (using the old member
 *       index), invalidate dirty pages lazily, then run a group-internal flood to detect splits.
 *       Large groups use an <em>advanced flood</em> over local-component nodes: survivors adjacent
 *       to removed cells are multi-source seeds; clean local components are bulk-filled as whole
 *       nodes; complex pages are traversed per cell; union-find over seed classes stops early as
 *       soon as all seeds are connected. If not all seeds connect, the visited cells are bucketed
 *       into exact components and group ids/member lists are reassigned. Small groups use an exact
 *       cell-level BFS fallback.</li>
 *   <li><b>Mixed batches</b>: all removals/splits are processed first on the post-toggle A state,
 *       then all additions/merges, inside one synchronized batch. The final partition is exact.</li>
 * </ul>
 *
 * <h2>B (open/SEALED) is lazy and decoupled</h2>
 * Split detection reads A only. {@link #isOpen(int)} is evaluated on demand from a cached per-cell
 * boundary contribution {@code c(p)} (0..6, dense pages) and a per-group open flag; A changes
 * invalidate only the contributions/groups that can actually be affected. {@code applyChanges}
 * never scans B. {@link #boundaryOf(int)} is an on-demand diagnostic.
 *
 * <p>This is a single-writer mutable engine; public methods are synchronized so a reader thread
 * never observes a half-applied batch.</p>
 */
public final class SealEngine {
    /**
     * Groups with fewer A cells than this skip maintained page topology; floods for them use an
     * exact cell-level multi-source BFS over their member list. 4096 is the capacity of one 16^3
     * page, so every group large enough to span pages (and every 32k/64^3 room where page-level
     * bulk filling pays off) stays on the maintained path. Tunable constant.
     */
    static final int TINY_GROUP_CELLS_DEFAULT = 512;
    /**
     * Groups below this many A cells skip maintained page topology and use an exact cell-level BFS.
     * Tunable via {@code -Dstarbeam.engine.tinyGroupCells=N}; the default 512 keeps tiny rooms
     * (box5=125, box8=512) on the cheap cell path while box10=1000, net4=2808, sphere9=3071,
     * box16=4096 and dumbbell=892 use lazy page topology.
     */
    static final int TINY_GROUP_CELLS = Integer.getInteger("starbeam.engine.tinyGroupCells", TINY_GROUP_CELLS_DEFAULT);
    /** Local-component threshold: a page with 1..8 local components is maintained; >=9 is COMPLEX. */
    static final int MAX_MULTI_COMPONENTS = 8;

    private static final long MISSING = Long.MIN_VALUE;
    private static final long LEAF_TAG = 1L << 62;
    /** Packed positions use 30 bits; the low 30 bits of a LEAF_TAG node hold the position. */
    private static final long CELL_MASK = (1L << 30) - 1;
    private static final long NO_NODE = -1L;

    private static final long[] PACK_DELTA = {1L, -1L, 1L << 20, -(1L << 20), 1L << 10, -(1L << 10)};
    /** Local-index deltas for +X,-X,+Y,-Y,+Z,-Z inside a 16^3 page. */
    private static final int[] LOCAL_DELTA = {1, -1, 256, -256, 16, -16};

    private final BinaryStarMap map;
    private AIndex a;
    private final int pagesX;
    private final int pagesZ;
    private final int pagesTotal;

    // ------------------------------------------------------------------
    // group table (live group iff gSize[g] > 0; member lists are always non-null for live groups)
    // ------------------------------------------------------------------
    private LongList[] gMembers = new LongList[64];
    private int[] gSize = new int[64];
    /** Cached group open verdict and whether it is valid for the current state. */
    private boolean[] openValid = new boolean[64];
    private boolean[] openFlag = new boolean[64];
    private int[] freeIds = new int[64];
    private int freeCount;
    private int nextGroupId;
    private int activeGroups;

    // ------------------------------------------------------------------
    // lazy page topology
    // ------------------------------------------------------------------
    private final PageTopology[] pageTopo;
    private final boolean[] pageDirty;
    private final LongList dirtyTopologyList = new LongList(32);
    private int dirtyTopologyPages;
    private int topoSinglePages;
    private int topoMultiPages;
    private int topoComplexPages;
    /** Packed base position (xBase | zBase<<10 | yBase<<20) of each page. */
    private final long[] pageBase;
    /** Per-page transient flood token for counting distinct visited pages / complex pages. */
    private final int[] pageFloodToken;
    private int floodToken;
    /** Single-threaded scratch arrays reused by page topology builds. */
    private final int[] pageLocalScratch = new int[PageTopology.PAGE_CELLS];
    private final int[] pageBuildQueue = new int[PageTopology.PAGE_CELLS];

    // ------------------------------------------------------------------
    // metrics / revision
    // ------------------------------------------------------------------
    private long revision;
    private long totalBatches;
    private long lastBatchNanos;
    private long lastFlaggedRays;
    private long lastAddedA;
    private long lastRemovedA;
    private long lastFallbackCount;
    private long lastSplitAttempts;
    private long lastSplits;
    private long lastMergeCount;
    private long lastFloodRuns;
    private long lastFloodVisitedCells;
    private long lastFloodVisitedPages;
    private long lastFloodBulkComponents;
    private long lastPagesRebuilt;
    private long topologyBuilds;

    // merge DSU scratch (group ids are dense enough for array-indexed lazy init)
    private int[] mParent = new int[64];
    private int[] mSize = new int[64];
    private int[] mStamp = new int[64];
    private int mToken;
    private int[] mBase = new int[64];
    private int[] mBaseStamp = new int[64];
    private int mBaseToken;

    public SealEngine(BinaryStarMap map) {
        this.map = map;
        this.pagesX = map.pagesX();
        this.pagesZ = map.pagesZ();
        this.pagesTotal = map.pagesTotal();
        this.a = new AIndex(map);
        this.a.setPageListener(this::pageChanged);
        this.pageTopo = new PageTopology[pagesTotal];
        this.pageDirty = new boolean[pagesTotal];
        this.pageBase = new long[pagesTotal];
        this.pageFloodToken = new int[pagesTotal];
        for (int page = 0; page < pagesTotal; page++) {
            int xb = (page % pagesX) << 4;
            int rest = page / pagesX;
            int zb = (rest % pagesZ) << 4;
            int yb = (rest / pagesZ) << 4;
            pageBase[page] = BinaryStarMap.pack(xb, yb, zb);
        }
    }

    public BinaryStarMap map() {
        return map;
    }

    // ------------------------------------------------------------------
    // basic helpers
    // ------------------------------------------------------------------
    private static long info(int group, int index) {
        return ((long) group << 32) | (index & 0xFFFFFFFFL);
    }

    private static int infoGroup(long v) {
        return (int) (v >>> 32);
    }

    private static int infoIndex(long v) {
        return (int) v;
    }

    /** Internal group lookup (no synchronization): -1 when not A. */
    private int aGroup(long p) {
        long v = a.get(p, MISSING);
        return v == MISSING ? -1 : infoGroup(v);
    }

    private boolean live(int g) {
        return g >= 0 && g < gSize.length && gSize[g] > 0;
    }

    private void ensureGroupCapacity(int id) {
        if (id >= gMembers.length) {
            int newCap = Math.max(id + 1, gMembers.length + (gMembers.length >> 1));
            gMembers = Arrays.copyOf(gMembers, newCap);
            gSize = Arrays.copyOf(gSize, newCap);
            openValid = Arrays.copyOf(openValid, newCap);
            openFlag = Arrays.copyOf(openFlag, newCap);
        }
    }

    private int allocGroupId() {
        int id;
        if (freeCount > 0) {
            id = freeIds[--freeCount];
        } else {
            id = nextGroupId++;
        }
        ensureGroupCapacity(id);
        return id;
    }

    private void pushFreeId(int g) {
        if (freeCount == freeIds.length) {
            freeIds = Arrays.copyOf(freeIds, freeIds.length * 2);
        }
        freeIds[freeCount++] = g;
    }

    /** Frees a live group id (member list cleared, open cache reset). */
    private void freeGroup(int g) {
        gMembers[g] = null;
        gSize[g] = 0;
        openValid[g] = false;
        openFlag[g] = false;
        pushFreeId(g);
        activeGroups--;
    }

    /** Installs a new group from a freshly built member list and indexes its cells. */
    private int createGroup(LongList members) {
        int id = allocGroupId();
        ensureGroupCapacity(id);
        gMembers[id] = members;
        gSize[id] = members.size();
        openValid[id] = false;
        openFlag[id] = false;
        activeGroups++;
        long[] raw = members.raw();
        int n = members.size();
        for (int i = 0; i < n; i++) {
            a.put(raw[i], info(id, i));
        }
        return id;
    }

    public synchronized long revision() {
        return revision;
    }

    private boolean inBounds(long p) {
        return map.contains(p);
    }

    private boolean inBounds(int x, int y, int z) {
        return map.contains(x, y, z);
    }

    /**
     * Domain-aware 6-neighbour, or -1 when the neighbour is outside the map domain.
     * {@link BinaryStarMap#offset(long, int)} is static and only knows the 1024^3 maximum layout,
     * so on a variable-sized domain (e.g. 224x320x224) it returns a packed position beyond the
     * map's real extent instead of -1. Every engine neighbour step must therefore re-check with
     * {@code map.contains} before indexing pages/AIndex.
     */
    private long neighbor(long p, int d) {
        long q = BinaryStarMap.offset(p, d);
        return (q >= 0 && map.contains(q)) ? q : -1L;
    }

    // ------------------------------------------------------------------
    // page topology lifecycle
    // ------------------------------------------------------------------
    /** AIndex listener: an A-set change in this page invalidates its maintained topology lazily. */
    private void pageChanged(int page) {
        PageTopology t = pageTopo[page];
        if (t == null) {
            return;
        }
        pageTopo[page] = null;
        if (t.state == PageTopology.SINGLE) {
            topoSinglePages--;
        } else if (t.state == PageTopology.MULTI) {
            topoMultiPages--;
        } else if (t.state == PageTopology.COMPLEX) {
            topoComplexPages--;
        }
        if (!pageDirty[page]) {
            pageDirty[page] = true;
            dirtyTopologyList.add(page);
            dirtyTopologyPages++;
        }
    }

    private void clearDirty(int page) {
        if (pageDirty[page]) {
            pageDirty[page] = false;
            dirtyTopologyPages--;
        }
    }

    private void clearAllTopology() {
        Arrays.fill(pageTopo, null);
        Arrays.fill(pageDirty, false);
        dirtyTopologyList.clear();
        dirtyTopologyPages = 0;
        topoSinglePages = 0;
        topoMultiPages = 0;
        topoComplexPages = 0;
    }

    private void recomputeTopoCounts() {
        topoSinglePages = 0;
        topoMultiPages = 0;
        topoComplexPages = 0;
        for (PageTopology t : pageTopo) {
            if (t == null) {
                continue;
            }
            if (t.state == PageTopology.SINGLE) {
                topoSinglePages++;
            } else if (t.state == PageTopology.MULTI) {
                topoMultiPages++;
            } else {
                topoComplexPages++;
            }
        }
    }

    /**
     * Builds (or returns the cached) local topology of a page. Lazy: only floods / archive export /
     * settleTopology call this; A+ never does. {@code result} may be null (non-batch caller).
     */
    private PageTopology ensureTopology(int page, BatchResult result) {
        PageTopology t = pageTopo[page];
        if (t != null) {
            return t;
        }
        int cnt = a.pageCount(page);
        if (cnt == 0) {
            clearDirty(page);
            return null;
        }
        t = buildPageTopology(a, page, pageLocalScratch, pageBuildQueue);
        pageTopo[page] = t;
        topologyBuilds++;
        if (result != null) {
            result.pagesRebuilt++;
        }
        if (t.state == PageTopology.SINGLE) {
            topoSinglePages++;
        } else if (t.state == PageTopology.MULTI) {
            topoMultiPages++;
        } else {
            topoComplexPages++;
        }
        clearDirty(page);
        return t;
    }

    /**
     * Computes one page's local A components. Returns SINGLE (1 comp), MULTI (2..8 comps) or
     * COMPLEX (>=9 comps; labels/cell lists discarded). The caller must pass scratch arrays of
     * length 4096. Pure with respect to `idx` (read-only).
     */
    private static PageTopology buildPageTopology(AIndex idx, int page, int[] locals, int[] q) {
        int cnt = idx.collectPageLocals(page, locals);
        if (cnt == 0) {
            return null;
        }
        byte[] labels = new byte[PageTopology.PAGE_CELLS];
        Arrays.fill(labels, (byte) -1);
        for (int i = 0; i < cnt; i++) {
            labels[locals[i]] = (byte) -2;
        }
        int[] cells = new int[cnt];
        int[] offsets = new int[MAX_MULTI_COMPONENTS + 1];
        int[] sizes = new int[MAX_MULTI_COMPONENTS];
        int compCount = 0;
        int pos = 0;
        for (int i = 0; i < cnt; i++) {
            int start = locals[i];
            if (labels[start] != (byte) -2) {
                continue;
            }
            if (compCount == MAX_MULTI_COMPONENTS) {
                return PageTopology.complex(cnt);
            }
            int c = compCount++;
            offsets[c] = pos;
            int head = 0;
            int tail = 0;
            q[tail++] = start;
            labels[start] = (byte) c;
            while (head < tail) {
                int li = q[head++];
                cells[pos++] = li;
                if ((li & 15) != 15) {
                    int ni = li + 1;
                    if (labels[ni] == (byte) -2) {
                        labels[ni] = (byte) c;
                        q[tail++] = ni;
                    }
                }
                if ((li & 15) != 0) {
                    int ni = li - 1;
                    if (labels[ni] == (byte) -2) {
                        labels[ni] = (byte) c;
                        q[tail++] = ni;
                    }
                }
                if (((li >>> 8) & 15) != 15) {
                    int ni = li + 256;
                    if (labels[ni] == (byte) -2) {
                        labels[ni] = (byte) c;
                        q[tail++] = ni;
                    }
                }
                if (((li >>> 8) & 15) != 0) {
                    int ni = li - 256;
                    if (labels[ni] == (byte) -2) {
                        labels[ni] = (byte) c;
                        q[tail++] = ni;
                    }
                }
                if (((li >>> 4) & 15) != 15) {
                    int ni = li + 16;
                    if (labels[ni] == (byte) -2) {
                        labels[ni] = (byte) c;
                        q[tail++] = ni;
                    }
                }
                if (((li >>> 4) & 15) != 0) {
                    int ni = li - 16;
                    if (labels[ni] == (byte) -2) {
                        labels[ni] = (byte) c;
                        q[tail++] = ni;
                    }
                }
            }
            sizes[c] = pos - offsets[c];
        }
        offsets[compCount] = pos;
        if (compCount == 1) {
            return PageTopology.single(labels, cells, cnt);
        }
        return PageTopology.multi(labels, cells, Arrays.copyOf(offsets, compCount + 1),
                Arrays.copyOf(sizes, compCount), cnt);
    }

    private long packLocal(int page, int li) {
        return pageBase[page] | (li & 15) | ((li & 0xF0) << 6) | ((li & 0xF00) << 12);
    }

    /** True when the page contains a cell of a group large enough to maintain topology. */
    private boolean pageHasMaintainedGroup(int page) {
        int cnt = a.pageCount(page);
        if (cnt == 0) {
            return false;
        }
        int n = a.collectPageLocals(page, pageLocalScratch);
        for (int i = 0; i < n; i++) {
            long p = packLocal(page, pageLocalScratch[i]);
            long v = a.get(p, MISSING);
            if (v == MISSING) {
                continue;
            }
            int g = infoGroup(v);
            if (g >= 0 && g < gSize.length && gSize[g] >= TINY_GROUP_CELLS) {
                return true;
            }
        }
        return false;
    }

    // ------------------------------------------------------------------
    // public queries
    // ------------------------------------------------------------------
    public synchronized int activeGroups() {
        return activeGroups;
    }

    public synchronized int aCount() {
        return a.size();
    }

    public synchronized boolean isA(long p) {
        return a.containsKey(p);
    }

    public synchronized boolean isA(int x, int y, int z) {
        return a.containsKey(BinaryStarMap.pack(x, y, z));
    }

    /** @return group id, or -1 if p is not an A cell. */
    public synchronized int groupOf(long p) {
        long v = a.get(p, MISSING);
        return v == MISSING ? -1 : infoGroup(v);
    }

    public synchronized int groupOf(int x, int y, int z) {
        return groupOf(BinaryStarMap.pack(x, y, z));
    }

    public synchronized int sizeOf(int g) {
        return live(g) ? gSize[g] : 0;
    }

    public synchronized List<Integer> groupIds() {
        List<Integer> out = new ArrayList<>(activeGroups);
        for (int g = 0; g < nextGroupId; g++) {
            if (gSize[g] > 0) {
                out.add(g);
            }
        }
        return out;
    }

    public synchronized long[] groupMembers(int g) {
        if (!live(g)) {
            return new long[0];
        }
        return gMembers[g].toArray();
    }

    /**
     * A stable representative cell of a live group: the first position in its member list, or -1
     * for a dead group. This replaces the 1.0 tree root only as a convenience for display/API;
     * it carries no structural meaning and may change after splits/merges.
     */
    public synchronized long firstCellOf(int g) {
        if (!live(g)) {
            return -1L;
        }
        return gMembers[g].get(0);
    }

    /** Visits every A cell of a group. The visitor must not modify the engine. */
    public synchronized boolean forEachMember(int g, java.util.function.LongPredicate visitor) {
        if (!live(g)) {
            return true;
        }
        LongList m = gMembers[g];
        long[] raw = m.raw();
        int n = m.size();
        for (int i = 0; i < n; i++) {
            if (!visitor.test(raw[i])) {
                return false;
            }
        }
        return true;
    }

    /**
     * Whether the group currently has a valid cached open/SEALED verdict. A dirty verdict is still
     * answered exactly (computed lazily) by {@link #isOpen(int)}; this hook is only informational
     * for callers that model Pending/Current themselves.
     */
    public synchronized boolean verdictCached(int g) {
        return live(g) && openValid[g];
    }

    /** True iff G's boundary B_G contains a PASSABLE cell (i.e. G is OPEN). Lazy, never stale. */
    public synchronized boolean isOpen(int g) {
        if (!live(g)) {
            return false;
        }
        if (openValid[g]) {
            return openFlag[g];
        }
        LongList m = gMembers[g];
        long[] raw = m.raw();
        int n = m.size();
        for (int i = 0; i < n; i++) {
            long p = raw[i];
            int c = a.getContrib(p);
            if (c < 0) {
                c = contribution(p);
                a.setContrib(p, c);
            }
            if (c > 0) {
                openFlag[g] = true;
                openValid[g] = true;
                return true;
            }
        }
        openFlag[g] = false;
        openValid[g] = true;
        return false;
    }

    /** Number of neighbours of A cell p that are outside the domain or non-A PASSABLE cells. */
    private int contribution(long p) {
        int x = BinaryStarMap.px(p), y = BinaryStarMap.py(p), z = BinaryStarMap.pz(p);
        int c = 0;
        for (int d = 0; d < 6; d++) {
            long n = neighbor(p, d);
            if (n < 0) {
                c++; // open vacuum outside the domain
                continue;
            }
            if (a.containsKey(n)) {
                continue;
            }
            if (map.isPassable(n)) {
                c++;
            }
        }
        return c;
    }

    public static final class Boundary {
        public long[] cells;
        public int size;
        public int barrier;
        public int passable;
    }

    /** Computes the whole-group boundary B_G = N6(A_G) \\ A_G once (from A, not from any tree). */
    public synchronized Boundary boundaryOf(int g) {
        Boundary b = new Boundary();
        if (!live(g)) {
            b.cells = new long[0];
            return b;
        }
        LongList m = gMembers[g];
        // Boundary cells are typically a few percent of a large room; sizing the hash from |G|*2
        // wasted tens of MB and made toArray() scan millions of empty slots.
        int expected = Math.max(64, Math.min(m.size() / 6 + 64, 1 << 19));
        LongSet out = new LongSet(expected);
        long[] raw = m.raw();
        int n = m.size();
        int sx = map.sizeX(), sy = map.sizeY(), sz = map.sizeZ();
        for (int i = 0; i < n; i++) {
            long p = raw[i];
            int x = BinaryStarMap.px(p);
            int y = BinaryStarMap.py(p);
            int z = BinaryStarMap.pz(p);
            if (x > 0) {
                addIfNotA(out, p - 1L);
            }
            if (x + 1 < sx) {
                addIfNotA(out, p + 1L);
            }
            if (y > 0) {
                addIfNotA(out, p - (1L << 20));
            }
            if (y + 1 < sy) {
                addIfNotA(out, p + (1L << 20));
            }
            if (z > 0) {
                addIfNotA(out, p - (1L << 10));
            }
            if (z + 1 < sz) {
                addIfNotA(out, p + (1L << 10));
            }
        }
        b.cells = out.toArray();
        b.size = b.cells.length;
        for (long p : b.cells) {
            if (map.isPassable(p)) {
                b.passable++;
            } else {
                b.barrier++;
            }
        }
        return b;
    }

    private void addIfNotA(LongSet out, long q) {
        if (a.get(q, MISSING) == MISSING) {
            out.add(q);
        }
    }

    /** Groups whose A is 6-adjacent to the given cell (for non-A boundary queries). */
    public synchronized int[] groupsTouching(long p) {
        int[] tmp = new int[6];
        int n = 0;
        for (int d = 0; d < 6; d++) {
            long q = neighbor(p, d);
            if (q < 0) {
                continue;
            }
            int g = aGroup(q);
            if (g < 0) {
                continue;
            }
            boolean seen = false;
            for (int i = 0; i < n; i++) {
                if (tmp[i] == g) {
                    seen = true;
                    break;
                }
            }
            if (!seen) {
                tmp[n++] = g;
            }
        }
        return Arrays.copyOf(tmp, n);
    }

    // ------------------------------------------------------------------
    // baseline index construction
    // ------------------------------------------------------------------
    /**
     * Rebuilds the A/group indexes from the current StarMap. Used after loading a full baseline
     * and as a defensive fallback. No tree is built; page topology is discarded (lazy).
     */
    public synchronized void rebuildIndexFromMap() {
        a.clear();
        clearAllTopology();
        for (int g = 0; g < gMembers.length; g++) {
            gMembers[g] = null;
            gSize[g] = 0;
            openValid[g] = false;
            openFlag[g] = false;
        }
        freeCount = 0;
        nextGroupId = 0;
        activeGroups = 0;
        // Enumerate candidate star-closed cells from the root line intervals along X.
        for (int y = 0; y < map.sizeY(); y++) {
            for (int z = 0; z < map.sizeZ(); z++) {
                int min = map.minX(y, z);
                int max = map.maxX(y, z);
                if (min >= max) {
                    continue;
                }
                for (int x = min + 1; x < max; x++) {
                    long p = BinaryStarMap.pack(x, y, z);
                    if (a.containsKey(p) || !map.isStarClosed(p)) {
                        continue;
                    }
                    buildComponent(p);
                }
            }
        }
        revision++;
    }

    private void buildComponent(long start) {
        int g = allocGroupId();
        LongList comp = new LongList(32);
        LongList queue = new LongList(64);
        comp.add(start);
        queue.add(start);
        a.put(start, info(g, 0));
        long totalOpen = 0;
        while (!queue.isEmpty()) {
            long p = queue.removeLast();
            int openForP = 0;
            int page = a.pageOf(p);
            long[] arr = a.densePage(page);
            int li = AIndex.localOf(p);
            if (arr != null) {
                int lx = li & 15;
                int lz = (li >>> 4) & 15;
                int ly = (li >>> 8) & 15;
                for (int d = 0; d < 6; d++) {
                    boolean cross = (d == 0 && lx == 15) || (d == 1 && lx == 0)
                            || (d == 2 && ly == 15) || (d == 3 && ly == 0)
                            || (d == 4 && lz == 15) || (d == 5 && lz == 0);
                    if (!cross) {
                        int nli = li + LOCAL_DELTA[d];
                        if (arr[nli] != -1L) {
                            continue;
                        }
                        long n = p + PACK_DELTA[d];
                        if (!map.isStarClosed(n)) {
                            if (map.isPassable(n)) {
                                openForP++;
                            }
                            continue;
                        }
                        a.put(n, info(g, comp.size()));
                        comp.add(n);
                        queue.add(n);
                    } else {
                        long n = neighbor(p, d);
                        if (n < 0) {
                            openForP++;
                            continue;
                        }
                        if (a.containsKey(n)) {
                            continue;
                        }
                        if (!map.isStarClosed(n)) {
                            if (map.isPassable(n)) {
                                openForP++;
                            }
                            continue;
                        }
                        a.put(n, info(g, comp.size()));
                        comp.add(n);
                        queue.add(n);
                    }
                }
            } else {
                for (int d = 0; d < 6; d++) {
                    long n = neighbor(p, d);
                    if (n < 0) {
                        openForP++;
                        continue;
                    }
                    if (a.containsKey(n)) {
                        continue;
                    }
                    if (!map.isStarClosed(n)) {
                        if (map.isPassable(n)) {
                            openForP++;
                        }
                        continue;
                    }
                    a.put(n, info(g, comp.size()));
                    comp.add(n);
                    queue.add(n);
                }
            }
            a.setContrib(p, openForP);
            totalOpen += openForP;
        }
        openFlag[g] = totalOpen > 0;
        openValid[g] = true;
        gMembers[g] = comp;
        gSize[g] = comp.size();
        activeGroups++;
    }

    /** Counts cells that are star-closed in the current map, independently of the A index. */
    private long countMapStarClosed() {
        long count = 0;
        for (int y = 0; y < map.sizeY(); y++) {
            for (int z = 0; z < map.sizeZ(); z++) {
                int min = map.minX(y, z);
                int max = map.maxX(y, z);
                if (min >= max) {
                    continue;
                }
                for (int x = min + 1; x < max; x++) {
                    long p = BinaryStarMap.pack(x, y, z);
                    if (map.isStarClosed(p)) {
                        count++;
                    }
                }
            }
        }
        return count;
    }

    // ------------------------------------------------------------------
    // mutation: public batch API
    // ------------------------------------------------------------------
    public static final class EngineChange {
        public final int x;
        public final int y;
        public final int z;
        /** target barrier state */
        public final boolean barrier;

        public EngineChange(int x, int y, int z, boolean barrier) {
            this.x = x;
            this.y = y;
            this.z = z;
            this.barrier = barrier;
        }

        public static EngineChange barrier(int x, int y, int z) {
            return new EngineChange(x, y, z, true);
        }

        public static EngineChange passable(int x, int y, int z) {
            return new EngineChange(x, y, z, false);
        }
    }

    /**
     * Result of one {@link #applyChanges(List)} batch.
     *
     * <p>Common fields: changes/actualToggles/addedA/removedA/nanos/groupsAfter/aAfter/merges.
     * 1.1 metrics: splitAttempts (A- groups examined), splits (groups that actually broke),
     * floodRuns, floodVisitedCells, floodVisitedPages, floodBulkComponents (clean local comps
     * bulk-filled), floodBulkPages (single-cavity pages bulk-filled), floodComplexPages (distinct
     * complex pages entered), pagesRebuilt (lazy page-topology builds), bDirtyGroups (groups whose
     * lazy open verdict cache was invalidated or newly created), fallbackFloods (cell-level BFS
     * fallbacks for small groups), fallbackUsed/fallbackReason (whole-batch defensive rebuild).</p>
     */
    public static final class BatchResult {
        public int changes;
        public int actualToggles;
        public int addedA;
        public int removedA;
        public int splitAttempts;
        public int splits;
        public int merges;
        public long floodRuns;
        public long floodVisitedCells;
        public long floodVisitedPages;
        public long floodBulkComponents;
        public long floodBulkPages;
        public long floodComplexPages;
        public long pagesRebuilt;
        public int bDirtyGroups;
        public int fallbackFloods;
        public long nanos;
        public int groupsAfter;
        public int aAfter;
        public boolean fallbackUsed;
        public String fallbackReason;
    }

    public synchronized BatchResult applyChanges(List<EngineChange> changes) {
        long t0 = System.nanoTime();
        BatchResult result = new BatchResult();
        result.changes = changes.size();
        if (changes.isEmpty()) {
            result.nanos = System.nanoTime() - t0;
            result.groupsAfter = activeGroups;
            result.aAfter = a.size();
            return result;
        }
        List<EngineChange> toggles = new ArrayList<>(changes.size());
        for (EngineChange c : changes) {
            if (!inBounds(c.x, c.y, c.z)) {
                continue;
            }
            boolean old = map.isBarrier(c.x, c.y, c.z);
            if (old != c.barrier) {
                toggles.add(c);
            }
        }
        result.actualToggles = toggles.size();
        if (toggles.isEmpty()) {
            result.nanos = System.nanoTime() - t0;
            result.groupsAfter = activeGroups;
            result.aAfter = a.size();
            return result;
        }
        result.changes = changes.size();

        LongList plus = new LongList();
        LongList minus = new LongList();
        boolean anyPlacement = false;
        boolean anyPassable = false;
        for (EngineChange c : toggles) {
            if (c.barrier) {
                anyPlacement = true;
            } else {
                anyPassable = true;
            }
        }
        final boolean placementBatch = anyPlacement && !anyPassable;
        final boolean purePassableBatch = anyPassable && !anyPlacement;
        if (purePassableBatch) {
            // Pure opening (barrier -> passable) fast path.
            //
            // Removing barriers can only make OLD A cells lose star-closure, and only cells whose
            // ray toward a toggled cell previously ended at that toggle as its first barrier. For a
            // toggle t and direction d, those cells are the old passable cells on the old ray from t
            // in direction d; every one of them loses closure once the final map has NO barrier
            // beyond t in the opposite direction (an "escape"). That escape test is O(1) with the
            // map's per-line min/max barrier summaries. New A cells can only be the toggled cells
            // themselves (removing a barrier never adds a hit to another passable cell). This avoids
            // building the huge candidate set (the whole 7.7M interior for a wall restore) and avoids
            // per-cell isStarClosed checks for cells that remain A.
            LongSet toggleCells = new LongSet(toggles.size() * 2 + 4);
            LongList unique = new LongList(toggles.size());
            for (EngineChange c : toggles) {
                long t = BinaryStarMap.pack(c.x, c.y, c.z);
                if (toggleCells.add(t)) {
                    unique.add(t);
                    map.setBarrier(c.x, c.y, c.z, false);
                }
            }
            LongSet minusSet = new LongSet(Math.max(16, toggles.size() * 4));
            long[] ut = unique.raw();
            int un = unique.size();
            for (int i = 0; i < un; i++) {
                long t = ut[i];
                int x = BinaryStarMap.px(t), y = BinaryStarMap.py(t), z = BinaryStarMap.pz(t);
                if (map.isStarClosed(t)) {
                    plus.add(t);
                }
                for (int d = 0; d < 6; d++) {
                    if (!escapeOpen(x, y, z, d ^ 1)) {
                        continue;
                    }
                    long cur = neighbor(t, d);
                    while (cur >= 0) {
                        if (map.isBarrier(cur) || toggleCells.contains(cur)) {
                            break; // barrier, or a toggled cell that was an old barrier (its own ray continues)
                        }
                        if (a.containsKey(cur)) {
                            minusSet.add(cur);
                        }
                        cur = neighbor(cur, d);
                    }
                }
            }
            minusSet.forEach(p -> {
                minus.add(p);
                return true;
            });
            result.addedA = plus.size();
            result.removedA = minus.size();
            lastFlaggedRays += un;
            lastAddedA += plus.size();
            lastRemovedA += minus.size();
        } else {
            // Placement / mixed batch: candidate star-closure cells = union of old and new axis rays
            // through every toggled cell. Placement-mode rays skip old A cells (adding barriers can
            // never remove their star-closure); barrierAhead checks use O(1) line summaries.
            LongSet candidates = new LongSet(256);
            for (EngineChange c : toggles) {
                collectCandidates(c.x, c.y, c.z, candidates, c.barrier);
            }
            for (EngineChange c : toggles) {
                map.setBarrier(c.x, c.y, c.z, c.barrier);
            }
            for (EngineChange c : toggles) {
                collectCandidates(c.x, c.y, c.z, candidates, c.barrier);
            }
            final LongSet toggleCells = placementBatch ? null : new LongSet(toggles.size() * 2 + 4);
            if (toggleCells != null) {
                for (EngineChange c : toggles) {
                    toggleCells.add(BinaryStarMap.pack(c.x, c.y, c.z));
                }
            }
            candidates.forEach(p -> {
                boolean oldA = a.containsKey(p);
                if (oldA) {
                    // Placing barriers can never make an existing A cell lose star-closure, unless
                    // the A cell itself was toggled into a barrier. Removing barriers can.
                    if (map.isBarrier(p)) {
                        minus.add(p);
                    } else if (!placementBatch && !map.isStarClosed(p)) {
                        minus.add(p);
                    }
                } else {
                    boolean newA;
                    if (map.isBarrier(p)) {
                        newA = false;
                    } else if (placementBatch) {
                        newA = map.isStarClosed(p);
                    } else if (toggleCells != null && toggleCells.contains(p)) {
                        newA = map.isStarClosed(p);
                    } else if (purePassableBatch) {
                        newA = false;
                    } else {
                        // Mixed batch: old non-A passable cells may become A through placed barriers.
                        newA = map.isStarClosed(p);
                    }
                    if (newA) {
                        plus.add(p);
                    }
                }
                return true;
            });
            result.addedA = plus.size();
            result.removedA = minus.size();
            lastFlaggedRays += candidates.size();
            lastAddedA += plus.size();
            lastRemovedA += minus.size();
        }

        final int oldNextGroupId = nextGroupId;
        final boolean[] wasOpenValid = Arrays.copyOf(openValid, oldNextGroupId);
        final boolean[] wasOpenFlag = Arrays.copyOf(openFlag, oldNextGroupId);
        final int[] oldSizeSnapshot = Arrays.copyOf(gSize, oldNextGroupId);
        final int[] minusCountByGroup = new int[oldNextGroupId];
        boolean allBarrierToggles = plus.isEmpty();
        if (allBarrierToggles) {
            for (EngineChange c : toggles) {
                if (!c.barrier) {
                    allBarrierToggles = false;
                    break;
                }
            }
        }

        // Only groups with a cell in S_aff = toggles U plus U minus U N6(...) can change verdict.
        boolean[] affected = new boolean[oldNextGroupId];
        for (EngineChange c : toggles) {
            markAffectedCell(BinaryStarMap.pack(c.x, c.y, c.z), affected, oldNextGroupId);
        }
        for (int i = 0; i < plus.size(); i++) {
            markAffectedCell(plus.get(i), affected, oldNextGroupId);
        }
        for (int i = 0; i < minus.size(); i++) {
            long p = minus.get(i);
            long v = a.get(p, MISSING);
            if (v != MISSING) {
                int og = infoGroup(v);
                if (og >= 0 && og < oldNextGroupId) {
                    minusCountByGroup[og]++;
                }
            }
            markAffectedCell(p, affected, oldNextGroupId);
        }
        for (int g = 0; g < oldNextGroupId; g++) {
            if (affected[g] && oldSizeSnapshot[g] > 0) {
                openValid[g] = false;
                openFlag[g] = false;
                result.bDirtyGroups++;
            }
        }

        // Invalidate cached per-cell contributions only around changed A membership / map classes.
        for (EngineChange c : toggles) {
            invalidateContribAround(BinaryStarMap.pack(c.x, c.y, c.z));
        }
        for (int i = 0; i < plus.size(); i++) {
            invalidateContribAround(plus.get(i));
        }
        for (int i = 0; i < minus.size(); i++) {
            invalidateContribAround(minus.get(i));
        }

        try {
            // Deletions first (flood/split), then additions (components + A-A contact merges).
            if (!minus.isEmpty()) {
                removeA(minus, result);
            }
            if (!plus.isEmpty()) {
                addA(plus, result);
            }
        } catch (RuntimeException ex) {
            // Defensive: the StarMap already holds the exact new binary state; rebuild A/groups.
            result.fallbackUsed = true;
            result.fallbackReason = ex.toString();
            lastFallbackCount++;
            rebuildIndexFromMap();
        }
        if (allBarrierToggles && !result.fallbackUsed) {
            // Adding barriers can never open a previously SEALED, size-preserving group.
            for (int g = 0; g < oldNextGroupId; g++) {
                if (!wasOpenValid[g] || wasOpenFlag[g] || !live(g)) {
                    continue;
                }
                int expected = oldSizeSnapshot[g] - minusCountByGroup[g];
                LongList m = gMembers[g];
                if (gSize[g] == expected && m != null && m.size() == expected) {
                    openValid[g] = true;
                    openFlag[g] = false;
                }
            }
        }
        revision++;
        totalBatches++;
        result.nanos = System.nanoTime() - t0;
        result.groupsAfter = activeGroups;
        result.aAfter = a.size();
        lastBatchNanos = result.nanos;
        lastSplitAttempts += result.splitAttempts;
        lastSplits += result.splits;
        lastMergeCount += result.merges;
        lastFloodRuns += result.floodRuns;
        lastFloodVisitedCells += result.floodVisitedCells;
        lastFloodVisitedPages += result.floodVisitedPages;
        lastFloodBulkComponents += result.floodBulkComponents;
        lastPagesRebuilt += result.pagesRebuilt;
        return result;
    }

    /**
     * Collects all cells whose star-closure may change when x toggles: x itself, and the passable
     * cells on each of the six axis rays from x up to the first barrier. For a placement
     * (passable -> barrier) a ray with no barrier before the domain edge is skipped: every cell on
     * it still reaches open vacuum, so none can become star-closed.
     */
    private void collectCandidates(int x, int y, int z, LongSet out, boolean placement) {
        out.add(BinaryStarMap.pack(x, y, z));
        for (int d = 0; d < 6; d++) {
            int dx, dy, dz;
            switch (d) {
                case 0: dx = 1; dy = 0; dz = 0; break;
                case 1: dx = -1; dy = 0; dz = 0; break;
                case 2: dx = 0; dy = 1; dz = 0; break;
                case 3: dx = 0; dy = -1; dz = 0; break;
                case 4: dx = 0; dy = 0; dz = 1; break;
                case 5: dx = 0; dy = 0; dz = -1; break;
                default: throw new IllegalStateException();
            }
            if (placement && !barrierBeyond(x, y, z, d)) {
                // No barrier beyond the toggled cell in this direction: every passable cell on the
                // ray still reaches open vacuum after placement, so none can become star-closed.
                // Per-line min/max barrier summaries answer this in O(1) instead of a full scan.
                continue;
            }
            int cx = x + dx, cy = y + dy, cz = z + dz;
            while (inBounds(cx, cy, cz)) {
                long p = BinaryStarMap.pack(cx, cy, cz);
                if (map.isBarrier(p)) {
                    break;
                }
                // For a pure placement, old A cells on the ray cannot change status (adding barriers
                // never removes star closure); skipping them keeps huge placement batches (e.g. a
                // full wall plane in a 200^3 room) from building a 7.7M-cell candidate set.
                if (!(placement && a.containsKey(p))) {
                    out.add(p);
                }
                cx += dx;
                cy += dy;
                cz += dz;
            }
        }
    }

    /** True iff the current map has a barrier strictly beyond (x,y,z) in direction d. */
    private boolean barrierBeyond(int x, int y, int z, int d) {
        switch (d) {
            case 0: return map.maxX(y, z) > x;
            case 1: return map.minX(y, z) < x;
            case 2: return map.maxY(x, z) > y;
            case 3: return map.minY(x, z) < y;
            case 4: return map.maxZ(x, y) > z;
            case 5: return map.minZ(x, y) < z;
            default: throw new IllegalArgumentException("bad direction " + d);
        }
    }

    /**
     * True iff, in the current map, a ray starting at (x,y,z) in direction d reaches the domain
     * boundary (or starts outside) without hitting a barrier. O(1) from line barrier summaries.
     */
    private boolean escapeOpen(int x, int y, int z, int d) {
        switch (d) {
            case 0: return map.maxX(y, z) <= x;
            case 1: return map.minX(y, z) >= x;
            case 2: return map.maxY(x, z) <= y;
            case 3: return map.minY(x, z) >= y;
            case 4: return map.maxZ(x, y) <= z;
            case 5: return map.minZ(x, y) >= z;
            default: throw new IllegalArgumentException("bad direction " + d);
        }
    }

    private void invalidateContribAround(long p) {
        a.invalidateContrib(p);
        for (int d = 0; d < 6; d++) {
            long q = neighbor(p, d);
            if (q >= 0) {
                a.invalidateContrib(q);
            }
        }
    }

    private void markAffectedCell(long p, boolean[] affected, int oldNextGroupId) {
        markOldGroupAt(p, affected, oldNextGroupId);
        for (int d = 0; d < 6; d++) {
            long q = neighbor(p, d);
            if (q >= 0) {
                markOldGroupAt(q, affected, oldNextGroupId);
            }
        }
    }

    private void markOldGroupAt(long q, boolean[] affected, int oldNextGroupId) {
        long v = a.get(q, MISSING);
        if (v == MISSING) {
            return;
        }
        int g = infoGroup(v);
        if (g >= 0 && g < oldNextGroupId) {
            affected[g] = true;
        }
    }

    // ------------------------------------------------------------------
    // deletion: detach removed cells, flood for split detection
    // ------------------------------------------------------------------
    private static final class PendingRemoval {
        final int g;
        /** Encoded (oldMemberIndex << 32) | packedPosition, sorted ascending by old index. */
        final LongList encoded;

        PendingRemoval(int g, LongList encoded) {
            this.g = g;
            this.encoded = encoded;
        }
    }

    private void removeA(LongList minus, BatchResult result) {
        // Group removed cells by old group and old member index. AIndex is still in the old state.
        Map<Integer, LongList> byGroup = new HashMap<>();
        for (int i = 0; i < minus.size(); i++) {
            long p = minus.get(i);
            long v = a.get(p, MISSING);
            if (v == MISSING) {
                continue;
            }
            int g = infoGroup(v);
            int idx = infoIndex(v);
            byGroup.computeIfAbsent(g, k -> new LongList()).add(((long) idx << 32) | (p & 0xFFFFFFFFL));
        }
        List<PendingRemoval> pending = new ArrayList<>(byGroup.size());
        for (Map.Entry<Integer, LongList> e : byGroup.entrySet()) {
            int g = e.getKey();
            LongList enc = e.getValue();
            int n = enc.size();
            long[] raw = enc.raw();
            Arrays.sort(raw, 0, n);
            LongList members = gMembers[g];
            if (members == null) {
                throw new IllegalStateException("missing member list for group " + g);
            }
            // Descending old index: swap-remove keeps all lower indices stable and updates the
            // moved survivor's AIndex member index in O(1).
            for (int k = n - 1; k >= 0; k--) {
                long code = raw[k];
                int idx = (int) (code >>> 32);
                long p = code & 0xFFFFFFFFL;
                long cur = a.get(p, MISSING);
                if (cur == MISSING || infoGroup(cur) != g || infoIndex(cur) != idx) {
                    throw new IllegalStateException("member index mismatch while detaching " + p
                            + " old g=" + g + " idx=" + idx + " cur=" + cur);
                }
                int last = members.size() - 1;
                long moved = members.get(last);
                a.remove(p);
                members.removeSwap(idx);
                if (moved != p) {
                    a.put(moved, info(g, idx));
                }
                gSize[g]--;
            }
            if (gSize[g] == 0) {
                freeGroup(g);
            } else {
                pending.add(new PendingRemoval(g, enc));
            }
        }
        for (PendingRemoval pr : pending) {
            processRemovalGroup(pr.g, pr.encoded, result);
        }
    }

    private void processRemovalGroup(int g, LongList removedEnc, BatchResult result) {
        result.splitAttempts++;
        int survivors = gSize[g];
        List<LongList> comps;
        boolean connected;
        if (survivors >= TINY_GROUP_CELLS) {
            FloodOutcome out = floodAdvanced(g, removedEnc, result);
            if (!out.hasSeeds) {
                comps = floodPlain(g, result);
                connected = comps.size() <= 1;
            } else if (out.earlyStop) {
                comps = null;
                connected = true;
            } else {
                comps = out.components;
                long sum = 0;
                for (LongList c : comps) {
                    sum += c.size();
                }
                if (sum != survivors) {
                    // Defensive exact fallback if the component graph ever under-covered cells.
                    comps = floodPlain(g, result);
                }
                connected = comps.size() <= 1;
            }
        } else {
            comps = floodPlain(g, result);
            connected = comps.size() <= 1;
        }
        if (connected) {
            // Member list and member indices were already compacted by the swap-removes.
            return;
        }
        result.splits++;
        int k = comps.size();
        int baseI = 0;
        for (int i = 1; i < k; i++) {
            if (comps.get(i).size() > comps.get(baseI).size()) {
                baseI = i;
            }
        }
        int[] ids = new int[k];
        ids[baseI] = g;
        for (int i = 0; i < k; i++) {
            if (i != baseI) {
                ids[i] = allocGroupId();
            }
        }
        for (int i = 0; i < k; i++) {
            LongList comp = comps.get(i);
            int id = ids[i];
            if (id == g) {
                gMembers[g] = comp;
                gSize[g] = comp.size();
                openValid[g] = false;
                openFlag[g] = false;
            } else {
                ensureGroupCapacity(id);
                gMembers[id] = comp;
                gSize[id] = comp.size();
                openValid[id] = false;
                openFlag[id] = false;
                activeGroups++;
                result.bDirtyGroups++;
            }
            long[] raw = comp.raw();
            int n = comp.size();
            for (int j = 0; j < n; j++) {
                a.put(raw[j], info(id, j));
            }
        }
    }

    // ------------------------------------------------------------------
    // advanced flood over local-component graph
    // ------------------------------------------------------------------
    private static final class FloodOutcome {
        final boolean earlyStop;
        final List<LongList> components;
        final boolean hasSeeds;

        FloodOutcome(boolean earlyStop, List<LongList> components, boolean hasSeeds) {
            this.earlyStop = earlyStop;
            this.components = components;
            this.hasSeeds = hasSeeds;
        }
    }

    private int beginFlood(BatchResult result) {
        result.floodRuns++;
        floodToken++;
        if (floodToken == 0) {
            Arrays.fill(pageFloodToken, 0);
            floodToken = 1;
        }
        return floodToken;
    }

    private void touchPage(int token, int page, BatchResult result) {
        if (pageFloodToken[page] != token) {
            pageFloodToken[page] = token;
            result.floodVisitedPages++;
            PageTopology t = pageTopo[page];
            if (t != null && t.state == PageTopology.COMPLEX) {
                result.floodComplexPages++;
            }
        }
    }

    private FloodOutcome floodAdvanced(int g, LongList removedEnc, BatchResult result) {
        int token = beginFlood(result);
        Flood f = new Flood(g, token, result);
        // Multi-source seeds: surviving A neighbours of removed cells.
        for (int k = 0; k < removedEnc.size(); k++) {
            long removed = removedEnc.get(k) & 0xFFFFFFFFL;
            for (int d = 0; d < 6; d++) {
                long n = neighbor(removed, d);
                if (n < 0) {
                    continue;
                }
                long v = a.get(n, MISSING);
                if (v == MISSING || infoGroup(v) != g) {
                    continue;
                }
                long node = f.nodeForCell(n);
                if (node == NO_NODE) {
                    continue;
                }
                if (f.isVisited(node)) {
                    continue;
                }
                int cls = f.newClass();
                f.markVisited(node, cls);
            }
        }
        if (f.classes == 0) {
            return new FloodOutcome(false, null, false);
        }
        if (f.classes == 1) {
            return new FloodOutcome(true, null, true);
        }
        f.seedCount = f.queue.size();
        // FIFO: all seed nodes (level 0) are expanded before any newly discovered node. This is what
        // makes the multi-source early stop cheap: in a 200^3 room broken at the face centre the
        // 13 seed page components union with each other before any side page is expanded.
        while (!f.earlyStop) {
            if (f.deferring && f.queueHead >= f.seedCount) {
                // All seed components are expanded. Only now materialise neighbour pages that were
                // not built yet; if the seeds already unioned, those pages are never touched.
                f.deferring = false;
                f.processDeferred();
                if (f.earlyStop) {
                    break;
                }
            }
            if (f.queueHead >= f.queue.size()) {
                break;
            }
            long node = f.queue.get(f.queueHead++);
            if ((node & LEAF_TAG) != 0) {
                f.expandLeaf(node & CELL_MASK);
            } else {
                f.expandComp((int) (node >>> 8), (int) (node & 0xFF));
            }
        }
        if (f.earlyStop) {
            return new FloodOutcome(true, null, true);
        }
        // Not all seeds connected: every survivor component contains a seed, and all visited nodes
        // were expanded, so `out` covers all survivors. `out` packs (class << 32) | cell. Map class
        // roots to dense component indices in place, count, then scatter into exact-size arrays
        // (no repeated LongList growth/copies for multi-million-cell splits).
        int initial = f.initialClasses;
        int[] classComp = new int[initial];
        Arrays.fill(classComp, -1);
        int compN = 0;
        long[] codes = f.out.raw();
        int on = f.out.size();
        for (int i = 0; i < on; i++) {
            long code = codes[i];
            int root = f.find((int) (code >>> 32));
            int ci = classComp[root];
            if (ci < 0) {
                ci = compN++;
                classComp[root] = ci;
            }
            codes[i] = ((long) ci << 32) | (code & 0xFFFFFFFFL);
        }
        int[] counts = new int[compN];
        for (int i = 0; i < on; i++) {
            counts[(int) (codes[i] >>> 32)]++;
        }
        long[][] arrays = new long[compN][];
        for (int c = 0; c < compN; c++) {
            arrays[c] = new long[counts[c]];
        }
        int[] cursor = new int[compN];
        for (int i = 0; i < on; i++) {
            long code = codes[i];
            int ci = (int) (code >>> 32);
            arrays[ci][cursor[ci]++] = code & 0xFFFFFFFFL;
        }
        List<LongList> comps = new ArrayList<>(compN);
        for (int c = 0; c < compN; c++) {
            comps.add(new LongList(arrays[c], counts[c]));
        }
        return new FloodOutcome(false, comps, true);
    }

    /**
     * Exact cell-level multi-source BFS across every survivor member of g. Used for small / skipped
     * groups and as a defensive fallback.
     */
    private List<LongList> floodPlain(int g, BatchResult result) {
        result.fallbackFloods++;
        int token = beginFlood(result);
        LongList members = gMembers[g];
        int n = members.size();
        long[] raw = members.raw();
        LongSet visited = new LongSet(n * 2 + 8);
        List<LongList> comps = new ArrayList<>();
        LongList queue = new LongList(64);
        for (int i = 0; i < n; i++) {
            long s = raw[i];
            if (visited.contains(s)) {
                continue;
            }
            LongList comp = new LongList(16);
            comp.add(s);
            visited.add(s);
            queue.clear();
            queue.add(s);
            touchPage(token, a.pageOf(s), result);
            result.floodVisitedCells++;
            while (!queue.isEmpty()) {
                long p = queue.removeLast();
                for (int d = 0; d < 6; d++) {
                    long q = neighbor(p, d);
                    if (q < 0 || visited.contains(q)) {
                        continue;
                    }
                    long v = a.get(q, MISSING);
                    if (v == MISSING || infoGroup(v) != g) {
                        continue;
                    }
                    visited.add(q);
                    comp.add(q);
                    queue.add(q);
                    touchPage(token, a.pageOf(q), result);
                    result.floodVisitedCells++;
                }
            }
            comps.add(comp);
        }
        return comps;
    }

    /**
     * Per-flood state over the local-component graph. A graph node is either a clean local
     * component (bulk-filled via its stored cell list) or a single leaf cell inside a complex page
     * (per-cell traversal). Clean components are marked visited immediately and their cells are
     * enumerated when the node is expanded; leaf cells are expanded individually.
     */
    private final class Flood {
        final int g;
        final int token;
        final BatchResult result;
        /** Visited cells in expansion order, packed as (seedClass << 32) | cell (< 2^30). */
        final LongList out = new LongList();
        final LongList queue = new LongList();
        final LongLongMap leafClass = new LongLongMap(64);
        final LongList deferredCells = new LongList();
        final LongList deferredClasses = new LongList();
        int queueHead;
        int seedCount;
        boolean deferring = true;
        int[] parent = new int[8];
        int[] sz = new int[8];
        int initialClasses;
        int classes;
        boolean earlyStop;

        Flood(int g, int token, BatchResult result) {
            this.g = g;
            this.token = token;
            this.result = result;
        }

        int newClass() {
            if (initialClasses == parent.length) {
                parent = Arrays.copyOf(parent, parent.length * 2);
                sz = Arrays.copyOf(sz, sz.length * 2);
            }
            int c = initialClasses++;
            parent[c] = c;
            sz[c] = 1;
            classes++;
            return c;
        }

        int find(int x) {
            int r = x;
            while (parent[r] != r) {
                r = parent[r];
            }
            while (parent[x] != r) {
                int p = parent[x];
                parent[x] = r;
                x = p;
            }
            return r;
        }

        void unionExisting(int a, int b) {
            int ra = find(a);
            int rb = find(b);
            if (ra == rb) {
                return;
            }
            if (sz[ra] < sz[rb]) {
                int t = ra;
                ra = rb;
                rb = t;
            }
            parent[rb] = ra;
            sz[ra] += sz[rb];
            classes--;
            if (classes <= 1) {
                earlyStop = true;
            }
        }

        long nodeForCell(long n) {
            int page = a.pageOf(n);
            PageTopology t = ensureTopology(page, result);
            if (t == null) {
                return NO_NODE;
            }
            if (t.state == PageTopology.COMPLEX) {
                return LEAF_TAG | n;
            }
            int lab = t.labels[AIndex.localOf(n)];
            if (lab < 0) {
                return NO_NODE;
            }
            return ((long) page << 8) | lab;
        }

        boolean isVisited(long node) {
            if ((node & LEAF_TAG) != 0) {
                return leafClass.get(node & CELL_MASK, MISSING) != MISSING;
            }
            int page = (int) (node >>> 8);
            int c = (int) (node & 0xFF);
            PageTopology t = pageTopo[page];
            return t.visitStamp[c] == token;
        }

        void markVisited(long node, int cls) {
            if ((node & LEAF_TAG) != 0) {
                long cell = node & CELL_MASK;
                leafClass.put(cell, cls);
                queue.add(node);
                touchPage(token, a.pageOf(cell), result);
            } else {
                int page = (int) (node >>> 8);
                int c = (int) (node & 0xFF);
                PageTopology t = pageTopo[page];
                t.visitStamp[c] = token;
                t.visitClass[c] = cls;
                queue.add(node);
                touchPage(token, page, result);
            }
        }

        void visit(long node, int cls) {
            int root = find(cls);
            if ((node & LEAF_TAG) != 0) {
                long cell = node & CELL_MASK;
                long v = leafClass.get(cell, MISSING);
                if (v == MISSING) {
                    leafClass.put(cell, root);
                    queue.add(node);
                    touchPage(token, a.pageOf(cell), result);
                } else {
                    unionExisting((int) v, root);
                }
            } else {
                int page = (int) (node >>> 8);
                int c = (int) (node & 0xFF);
                PageTopology t = pageTopo[page];
                if (t.visitStamp[c] != token) {
                    t.visitStamp[c] = token;
                    t.visitClass[c] = root;
                    queue.add(node);
                    touchPage(token, page, result);
                } else {
                    unionExisting(t.visitClass[c], root);
                }
            }
        }

        void expandNeighbor(long p, int dir, int cls) {
            long n = neighbor(p, dir);
            if (n < 0) {
                return;
            }
            long v = a.get(n, MISSING);
            if (v == MISSING || infoGroup(v) != g) {
                return;
            }
            if (deferring) {
                int np = a.pageOf(n);
                if (pageTopo[np] == null) {
                    deferredCells.add(n);
                    deferredClasses.add(cls);
                    return;
                }
            }
            long node = nodeForCell(n);
            if (node == NO_NODE) {
                return;
            }
            visit(node, cls);
        }

        void processDeferred() {
            int n = deferredCells.size();
            for (int i = 0; i < n && !earlyStop; i++) {
                long cell = deferredCells.get(i);
                int cls = (int) deferredClasses.get(i);
                int page = a.pageOf(cell);
                PageTopology t = ensureTopology(page, result);
                if (t == null) {
                    continue;
                }
                long node;
                if (t.state == PageTopology.COMPLEX) {
                    node = LEAF_TAG | cell;
                } else {
                    int lab = t.labels[AIndex.localOf(cell)];
                    if (lab < 0) {
                        continue;
                    }
                    node = ((long) page << 8) | lab;
                }
                visit(node, cls);
            }
            deferredCells.clear();
            deferredClasses.clear();
        }

        void expandComp(int page, int c) {
            PageTopology t = pageTopo[page];
            int cls = find(t.visitClass[c]);
            result.floodBulkComponents++;
            if (t.state == PageTopology.SINGLE) {
                result.floodBulkPages++;
            }
            int[] cells = t.cells;
            long base = pageBase[page];
            int from = t.offsets[c];
            int to = t.offsets[c + 1];
            for (int k = from; k < to; k++) {
                int li = cells[k];
                long p = base | (li & 15) | ((li & 0xF0) << 6) | ((li & 0xF00) << 12);
                out.add(((long) cls << 32) | p);
                result.floodVisitedCells++;
                if ((li & 15) == 15) {
                    expandNeighbor(p, 0, cls);
                }
                if ((li & 15) == 0) {
                    expandNeighbor(p, 1, cls);
                }
                if (((li >>> 8) & 15) == 15) {
                    expandNeighbor(p, 2, cls);
                }
                if (((li >>> 8) & 15) == 0) {
                    expandNeighbor(p, 3, cls);
                }
                if (((li >>> 4) & 15) == 15) {
                    expandNeighbor(p, 4, cls);
                }
                if (((li >>> 4) & 15) == 0) {
                    expandNeighbor(p, 5, cls);
                }
                if (earlyStop) {
                    break;
                }
            }
        }

        void expandLeaf(long cell) {
            long cv = leafClass.get(cell, MISSING);
            int cls = find((int) cv);
            out.add(((long) cls << 32) | cell);
            result.floodVisitedCells++;
            for (int d = 0; d < 6; d++) {
                long n = neighbor(cell, d);
                if (n < 0) {
                    continue;
                }
                long v = a.get(n, MISSING);
                if (v == MISSING || infoGroup(v) != g) {
                    continue;
                }
                if (deferring) {
                    int np = a.pageOf(n);
                    if (pageTopo[np] == null) {
                        deferredCells.add(n);
                        deferredClasses.add(cls);
                        continue;
                    }
                }
                long node = nodeForCell(n);
                if (node == NO_NODE) {
                    continue;
                }
                visit(node, cls);
                if (earlyStop) {
                    break;
                }
            }
        }
    }

    // ------------------------------------------------------------------
    // additions: new components first, then group-level A-A contact union/merge
    // ------------------------------------------------------------------
    private void addA(LongList plus, BatchResult result) {
        long addT0 = System.nanoTime();
        LongList newGroups = new LongList();
        int pn = plus.size();
        if (pn == 1) {
            LongList comp = new LongList(4);
            comp.add(plus.get(0));
            int g = createGroup(comp);
            newGroups.add(g);
        } else {
            LongSet plusSet = new LongSet(pn * 2 + 4);
            for (int i = 0; i < pn; i++) {
                plusSet.add(plus.get(i));
            }
            LongSet visited = new LongSet(pn * 2 + 4);
            LongList queue = new LongList(64);
            for (int i = 0; i < pn; i++) {
                long start = plus.get(i);
                if (visited.contains(start)) {
                    continue;
                }
                LongList comp = new LongList(16);
                visited.add(start);
                comp.add(start);
                queue.clear();
                queue.add(start);
                while (!queue.isEmpty()) {
                    long p = queue.removeLast();
                    for (int d = 0; d < 6; d++) {
                        long n = neighbor(p, d);
                        if (n < 0 || visited.contains(n) || !plusSet.contains(n)) {
                            continue;
                        }
                        visited.add(n);
                        comp.add(n);
                        queue.add(n);
                    }
                }
                int g = createGroup(comp);
                newGroups.add(g);
            }
        }
        int newN = newGroups.size();
        if (newN == 0) {
            return;
        }
        boolean[] isNew = new boolean[nextGroupId];
        for (int i = 0; i < newN; i++) {
            isNew[(int) newGroups.get(i)] = true;
            result.bDirtyGroups++;
        }
        // Contact union-find over groups touched by a new A cell's 6-neighbourhood.
        ensureMergeCapacity(nextGroupId);
        int token = ++mToken;
        if (token == 0) {
            Arrays.fill(mStamp, 0);
            token = ++mToken;
        }
        LongList involved = new LongList(Math.max(8, newN * 2));
        for (int i = 0; i < pn; i++) {
            long p = plus.get(i);
            int ga = aGroup(p);
            if (ga < 0) {
                continue;
            }
            mTouch(ga, token, involved);
            for (int d = 0; d < 6; d++) {
                long q = neighbor(p, d);
                if (q < 0) {
                    continue;
                }
                int gb = aGroup(q);
                if (gb < 0 || gb == ga) {
                    continue;
                }
                mTouch(gb, token, involved);
                int ra = mFind(ga);
                int rb = mFind(gb);
                if (ra != rb) {
                    if (mSize[ra] < mSize[rb]) {
                        int t = ra;
                        ra = rb;
                        rb = t;
                    }
                    mParent[rb] = ra;
                    mSize[ra] += mSize[rb];
                }
            }
        }
        if (involved.size() <= 1) {
            return;
        }
        // Choose a base per DSU component: prefer an old (non-new) group; then largest; then smallest id.
        int bToken = ++mBaseToken;
        if (bToken == 0) {
            Arrays.fill(mBaseStamp, 0);
            bToken = ++mBaseToken;
        }
        int invN = involved.size();
        for (int i = 0; i < invN; i++) {
            int g = (int) involved.get(i);
            int root = mFind(g);
            if (mBaseStamp[root] != bToken) {
                mBaseStamp[root] = bToken;
                mBase[root] = g;
            } else if (preferBase(g, mBase[root], isNew)) {
                mBase[root] = g;
            }
        }
        for (int i = 0; i < invN; i++) {
            int g = (int) involved.get(i);
            int base = mBase[mFind(g)];
            if (base != g) {
                mergeGroups(base, g, result);
            }
        }
    }

    private boolean preferBase(int a, int b, boolean[] isNew) {
        boolean aOld = !isNew[a];
        boolean bOld = !isNew[b];
        if (aOld != bOld) {
            return aOld;
        }
        if (gSize[a] != gSize[b]) {
            return gSize[a] > gSize[b];
        }
        return a < b;
    }

    private void ensureMergeCapacity(int cap) {
        if (cap > mParent.length) {
            int newCap = Math.max(cap, mParent.length + (mParent.length >> 1));
            mParent = Arrays.copyOf(mParent, newCap);
            mSize = Arrays.copyOf(mSize, newCap);
            mStamp = Arrays.copyOf(mStamp, newCap);
            mBase = Arrays.copyOf(mBase, newCap);
            mBaseStamp = Arrays.copyOf(mBaseStamp, newCap);
        }
    }

    private void mTouch(int g, int token, LongList involved) {
        if (mStamp[g] != token) {
            mStamp[g] = token;
            mParent[g] = g;
            mSize[g] = 1;
            involved.add(g);
        }
    }

    private int mFind(int g) {
        int r = g;
        while (mParent[r] != r) {
            r = mParent[r];
        }
        while (mParent[g] != r) {
            int p = mParent[g];
            mParent[g] = r;
            g = p;
        }
        return r;
    }

    /** Absorbs group {@code other} into {@code base}, updating AIndex member indices. */
    private void mergeGroups(int base, int other, BatchResult result) {
        if (base == other || !live(base) || !live(other)) {
            return;
        }
        LongList mb = gMembers[base];
        LongList mo = gMembers[other];
        long[] raw = mo.raw();
        int n = mo.size();
        int start = mb.size();
        for (int i = 0; i < n; i++) {
            long p = raw[i];
            mb.add(p);
            a.put(p, info(base, start + i));
        }
        gSize[base] += n;
        openValid[base] = false;
        openFlag[base] = false;
        freeGroup(other);
        result.merges++;
    }

    // ------------------------------------------------------------------
    // deferred topology settlement helpers
    // ------------------------------------------------------------------
    /** True when at least one previously built page topology was invalidated and not yet rebuilt. */
    public synchronized boolean hasDirtyTopology() {
        return dirtyTopologyPages > 0;
    }

    public synchronized int dirtyTopologyPages() {
        return dirtyTopologyPages;
    }

    /** Total page-topology builds since construction (diagnostic). */
    public synchronized long topologyBuilds() {
        return topologyBuilds;
    }

    /** Package-private test/diagnostic access to a page's maintained topology (null = unbuilt). */
    synchronized PageTopology pageTopologyOf(int page) {
        return pageTopo[page];
    }

    /** Package-private test/diagnostic state name of a page: SINGLE/MULTI/COMPLEX/UNBUILT. */
    synchronized String pageTopologyStateOf(int page) {
        PageTopology t = pageTopo[page];
        return t == null ? "UNBUILT" : PageTopology.stateName(t.state);
    }

    /**
     * Eagerly rebuilds dirty maintained page topologies (pages containing a cell of a non-tiny
     * group). Purely a cache warm-up: correctness never depends on it because floods rebuild dirty
     * pages on demand. Returns the number of pages rebuilt.
     */
    public synchronized int settleTopology() {
        if (dirtyTopologyList.isEmpty()) {
            return 0;
        }
        int rebuilt = 0;
        int n = dirtyTopologyList.size();
        long[] raw = dirtyTopologyList.raw();
        for (int i = 0; i < n; i++) {
            int page = (int) raw[i];
            if (!pageDirty[page]) {
                continue;
            }
            if (a.pageCount(page) == 0 || !pageHasMaintainedGroup(page)) {
                clearDirty(page);
                continue;
            }
            if (ensureTopology(page, null) != null) {
                rebuilt++;
            }
        }
        dirtyTopologyList.clear();
        return rebuilt;
    }

    // ------------------------------------------------------------------
    // validation / diagnostics
    // ------------------------------------------------------------------
    public static final class Verification {
        public boolean ok = true;
        public final List<String> problems = new ArrayList<>();

        public void fail(String s) {
            ok = false;
            if (problems.size() < 30) {
                problems.add(s);
            }
        }

        @Override
        public String toString() {
            return ok ? "OK" : "FAIL " + problems;
        }
    }

    /**
     * Checks structural invariants: AIndex/member-list/group consistency, group connectivity, no
     * cross-group A-A edges, and consistency of every maintained page topology (rebuilt and
     * compared). Does not rely on any tree (there is none).
     */
    public synchronized Verification verify() {
        Verification v = new Verification();
        int counted = 0;
        // Page-local visited bitsets: 512 B per touched page instead of a multi-hundred-MB
        // LongSet for a 7.7M-cell group, so verify() stays cheap on 200^3 rooms.
        long[][] seenBits = new long[pagesTotal][];
        LongList seenPages = new LongList(64);
        for (int g = 0; g < nextGroupId; g++) {
            if (gSize[g] == 0) {
                if (gMembers[g] != null || openValid[g] || openFlag[g]) {
                    v.fail("dead group " + g + " has residual state");
                }
                continue;
            }
            counted += gSize[g];
            LongList m = gMembers[g];
            if (m == null) {
                v.fail("live group " + g + " has null member list");
                continue;
            }
            if (m.size() != gSize[g]) {
                v.fail("group " + g + " size=" + gSize[g] + " members=" + m.size());
            }
            for (int i = 0; i < m.size(); i++) {
                long p = m.get(i);
                long val = a.get(p, MISSING);
                if (val == MISSING) {
                    v.fail("group " + g + " member not in A: " + p);
                    continue;
                }
                if (infoGroup(val) != g || infoIndex(val) != i) {
                    v.fail("group " + g + " member index mismatch at " + i + " for " + p);
                }
            }
            // Connectivity + no cross-group A-A adjacency.
            LongList queue = new LongList(64);
            long start = m.get(0);
            markSeenBit(seenBits, seenPages, a.pageOf(start), AIndex.localOf(start));
            queue.add(start);
            int reached = 0;
            while (!queue.isEmpty()) {
                long p = queue.removeLast();
                reached++;
                for (int d = 0; d < 6; d++) {
                    long n = neighbor(p, d);
                    if (n < 0) {
                        continue;
                    }
                    long val = a.get(n, MISSING);
                    if (val == MISSING) {
                        continue;
                    }
                    int ng = infoGroup(val);
                    if (ng != g) {
                        v.fail("cross-group A-A edge " + p + " (g" + g + ") - " + n + " (g" + ng + ")");
                        continue;
                    }
                    int np = a.pageOf(n);
                    int nli = AIndex.localOf(n);
                    if (!seenBit(seenBits, np, nli)) {
                        markSeenBit(seenBits, seenPages, np, nli);
                        queue.add(n);
                    }
                }
            }
            if (reached != m.size()) {
                v.fail("group " + g + " not connected: reached " + reached + " of " + m.size());
            }
            long[] touched = seenPages.raw();
            for (int i = 0, n = seenPages.size(); i < n; i++) {
                seenBits[(int) touched[i]] = null;
            }
            seenPages.clear();
        }
        if (counted != a.size()) {
            v.fail("A index size=" + a.size() + " but group sizes sum=" + counted);
        }
        a.forEach((p, val) -> {
            int g = infoGroup(val);
            if (g < 0 || g >= gSize.length || gSize[g] == 0) {
                v.fail("A index entry for dead group " + g + " at " + p);
                return true;
            }
            LongList m = gMembers[g];
            int idx = infoIndex(val);
            if (m == null || idx < 0 || idx >= m.size() || m.get(idx) != p) {
                v.fail("A index entry " + p + " not at group " + g + " index " + idx);
            }
            return true;
        });
        // Maintained page topology consistency (rebuild and compare as a partition).
        int[] locals = new int[PageTopology.PAGE_CELLS];
        int[] queue = new int[PageTopology.PAGE_CELLS];
        for (int page = 0; page < pagesTotal; page++) {
            PageTopology t = pageTopo[page];
            if (t == null) {
                // A dirty (or never-built) page legitimately has no topology: rebuild is lazy.
                continue;
            }
            if (pageDirty[page]) {
                v.fail("page " + page + " still marked dirty but has topology");
            }
            int cnt = a.pageCount(page);
            if (cnt == 0) {
                v.fail("page " + page + " has topology but no A cells");
                continue;
            }
            if (cnt != t.aCount) {
                v.fail("page " + page + " topology aCount=" + t.aCount + " but A has " + cnt);
            }
            PageTopology built = buildPageTopology(a, page, locals, queue);
            if (built == null) {
                v.fail("page " + page + " topology exists but page is now empty");
                continue;
            }
            if (built.state != t.state) {
                v.fail("page " + page + " topology state=" + t.state + " but rebuilt state=" + built.state);
                continue;
            }
            if (t.state == PageTopology.COMPLEX) {
                continue;
            }
            if (!sameLocalPartition(t, built)) {
                v.fail("page " + page + " topology labels differ from current A local components");
            }
        }
        return v;
    }

    private static boolean seenBit(long[][] seenBits, int page, int li) {
        long[] b = seenBits[page];
        return b != null && ((b[li >>> 6] >>> (li & 63)) & 1L) != 0L;
    }

    private static void markSeenBit(long[][] seenBits, LongList touched, int page, int li) {
        long[] b = seenBits[page];
        if (b == null) {
            b = new long[PageTopology.PAGE_CELLS / 64];
            seenBits[page] = b;
            touched.add(page);
        }
        b[li >>> 6] |= 1L << (li & 63);
    }

    private static boolean sameLocalPartition(PageTopology a, PageTopology b) {
        if (a.compCount != b.compCount || a.state != b.state) {
            return false;
        }
        int[] mapA = new int[a.compCount];
        int[] mapB = new int[b.compCount];
        Arrays.fill(mapA, -1);
        Arrays.fill(mapB, -1);
        for (int li = 0; li < PageTopology.PAGE_CELLS; li++) {
            int la = a.labels[li];
            int lb = b.labels[li];
            if ((la >= 0) != (lb >= 0)) {
                return false;
            }
            if (la < 0) {
                continue;
            }
            if (la >= a.compCount || lb >= b.compCount) {
                return false;
            }
            if (mapA[la] == -1) {
                mapA[la] = lb;
            } else if (mapA[la] != lb) {
                return false;
            }
            if (mapB[lb] == -1) {
                mapB[lb] = la;
            } else if (mapB[lb] != la) {
                return false;
            }
        }
        for (int c = 0; c < a.compCount; c++) {
            if (mapA[c] == -1 || mapB[c] == -1) {
                return false;
            }
            if (a.sizes[c] != b.sizes[c]) {
                return false;
            }
        }
        return true;
    }

    /** Recomputes the canonical partition by pure BFS from A; used as an oracle in tests. */
    public synchronized long[] oraclePartition() {
        LongList cells = new LongList(a.size());
        a.forEach((p, v) -> {
            cells.add(p);
            return true;
        });
        long[] arr = cells.toArray();
        Arrays.sort(arr);
        return canonicalPartition(arr);
    }

    private long[] canonicalPartition(long[] sortedCells) {
        LongSet seen = new LongSet(sortedCells.length * 2 + 4);
        List<long[]> comps = new ArrayList<>();
        for (long s : sortedCells) {
            if (seen.contains(s)) {
                continue;
            }
            LongList comp = new LongList(16);
            LongList q = new LongList(16);
            seen.add(s);
            comp.add(s);
            q.add(s);
            while (!q.isEmpty()) {
                long p = q.removeLast();
                for (int d = 0; d < 6; d++) {
                    long nn = neighbor(p, d);
                    if (nn < 0 || seen.contains(nn) || !a.containsKey(nn)) {
                        continue;
                    }
                    seen.add(nn);
                    comp.add(nn);
                    q.add(nn);
                }
            }
            long[] ca = comp.toArray();
            Arrays.sort(ca);
            comps.add(ca);
        }
        return encodeCanonical(comps, sortedCells.length);
    }

    private static long[] encodeCanonical(List<long[]> comps, int total) {
        comps.sort((x, y) -> {
            int c = Integer.compare(x.length, y.length);
            if (c != 0) return c;
            for (int i = 0; i < x.length; i++) {
                c = Long.compare(x[i], y[i]);
                if (c != 0) return c;
            }
            return 0;
        });
        long[] out = new long[total + comps.size()];
        int n = 0;
        for (long[] c : comps) {
            out[n++] = c.length;
            System.arraycopy(c, 0, out, n, c.length);
            n += c.length;
        }
        return Arrays.copyOf(out, n);
    }

    /** Canonical partition of the current engine groups (same encoding as oraclePartition). */
    public synchronized long[] currentPartition() {
        List<long[]> comps = new ArrayList<>();
        int total = 0;
        for (int g = 0; g < nextGroupId; g++) {
            if (gSize[g] == 0) {
                continue;
            }
            LongList m = gMembers[g];
            long[] ca = m.toArray();
            Arrays.sort(ca);
            comps.add(ca);
            total += ca.length;
        }
        return encodeCanonical(comps, total);
    }

    public synchronized long lastBatchNanos() {
        return lastBatchNanos;
    }

    public synchronized long totalBatches() {
        return totalBatches;
    }

    public synchronized String statsLine() {
        return "rev=" + revision + " groups=" + activeGroups + " A=" + a.size()
                + " " + a.statsLine()
                + " topo[built=" + (topoSinglePages + topoMultiPages + topoComplexPages)
                + ",single=" + topoSinglePages + ",multi=" + topoMultiPages
                + ",complex=" + topoComplexPages + ",dirty=" + dirtyTopologyPages + "]"
                + " map[" + map.pageStats() + "] batches=" + totalBatches
                + " lastBatchMs=" + String.format(java.util.Locale.ROOT, "%.3f", lastBatchNanos / 1_000_000.0);
    }

    /** Public read delegates (same snapshot rules as the other read methods). */
    public synchronized int columnMask(long p) {
        return map.columnMask(p);
    }

    public synchronized int nearestBarrierDistance(long p, int dir) {
        return map.nearestBarrierDistance(p, dir);
    }

    public synchronized int[][] raySegments(long p) {
        return map.raySegments(p);
    }

    // ------------------------------------------------------------------
    // GroupArchive v2 import / export / verification
    // ------------------------------------------------------------------
    private static long encodeEdge(int pageA, int compA, int pageB, int compB) {
        return ((long) pageA << 24) | ((long) compA << 21) | ((long) pageB << 3) | compB;
    }

    private static int edgePageA(long code) {
        return (int) ((code >>> 24) & 0x3FFFFL);
    }

    private static int edgeCompA(long code) {
        return (int) ((code >>> 21) & 7L);
    }

    private static int edgePageB(long code) {
        return (int) ((code >>> 3) & 0x3FFFFL);
    }

    private static int edgeCompB(long code) {
        return (int) (code & 7L);
    }

    private void addCleanEdge(LongSet edges, AIndex idx, PageTopology[] topos, long[] pageBase,
                              int page, int comp, long p, int dir) {
        long n = neighbor(p, dir);
        if (n < 0 || idx.get(n, MISSING) == MISSING) {
            return;
        }
        int q = idx.pageOf(n);
        if (q == page) {
            return;
        }
        PageTopology tq = topos[q];
        if (tq == null || tq.state == PageTopology.COMPLEX) {
            return;
        }
        int lab = tq.labels[AIndex.localOf(n)];
        if (lab < 0) {
            return;
        }
        int pa = page;
        int ca = comp;
        int pb = q;
        int cb = lab;
        if (pa > pb) {
            int t = pa;
            pa = pb;
            pb = t;
            t = ca;
            ca = cb;
            cb = t;
        }
        edges.add(encodeEdge(pa, ca, pb, cb));
    }

    /**
     * Cross-page adjacency between clean local components ({@code pageA < pageB}), derived from
     * the labels of both pages. Complex / unbuilt / skipped pages expose no graph nodes and are
     * excluded. Used by archive export, import validation and archive verification.
     */
    private LongSet collectCleanEdges(AIndex idx, PageTopology[] topos, long[] pageBase, int pagesTotal) {
        LongSet edges = new LongSet(1024);
        for (int page = 0; page < pagesTotal; page++) {
            PageTopology t = topos[page];
            if (t == null || t.state == PageTopology.COMPLEX) {
                continue;
            }
            int[] cells = t.cells;
            byte[] labels = t.labels;
            long base = pageBase[page];
            for (int k = 0; k < cells.length; k++) {
                int li = cells[k];
                int comp = labels[li];
                long p = base | (li & 15) | ((li & 0xF0) << 6) | ((li & 0xF00) << 12);
                if ((li & 15) == 15) {
                    addCleanEdge(edges, idx, topos, pageBase, page, comp, p, 0);
                }
                if ((li & 15) == 0) {
                    addCleanEdge(edges, idx, topos, pageBase, page, comp, p, 1);
                }
                if (((li >>> 8) & 15) == 15) {
                    addCleanEdge(edges, idx, topos, pageBase, page, comp, p, 2);
                }
                if (((li >>> 8) & 15) == 0) {
                    addCleanEdge(edges, idx, topos, pageBase, page, comp, p, 3);
                }
                if (((li >>> 4) & 15) == 15) {
                    addCleanEdge(edges, idx, topos, pageBase, page, comp, p, 4);
                }
                if (((li >>> 4) & 15) == 0) {
                    addCleanEdge(edges, idx, topos, pageBase, page, comp, p, 5);
                }
            }
        }
        return edges;
    }

    /**
     * Exports the current state as a 1.1 GroupArchive. Lazy page topology is warmed for every
     * page that contains a cell of a non-tiny group, so the archive carries complete local
     * topology + cross-page edges. Pages whose A cells all belong to skip groups become SKIPPED.
     * When {@code types != null}, optional B boundary cells/types are included (on demand).
     */
    public synchronized GroupArchive.Archive exportArchive(GroupArchive.BTypeLookup types) {
        for (int page = 0; page < pagesTotal; page++) {
            if (a.pageCount(page) > 0 && pageTopo[page] == null && pageHasMaintainedGroup(page)) {
                ensureTopology(page, null);
            }
        }
        GroupArchive.Archive ar = new GroupArchive.Archive();
        ar.sizeX = map.sizeX();
        ar.sizeY = map.sizeY();
        ar.sizeZ = map.sizeZ();
        ar.revision = revision;
        for (int g : groupIds()) {
            GroupArchive.GroupRecord r = new GroupArchive.GroupRecord();
            r.id = g;
            LongList m = gMembers[g];
            long[] raw = m.raw();
            int n = m.size();
            r.size = n;
            for (int i = 0; i < n; i++) {
                long p = raw[i];
                GroupArchive.AEntry e = new GroupArchive.AEntry();
                e.x = BinaryStarMap.px(p);
                e.y = BinaryStarMap.py(p);
                e.z = BinaryStarMap.pz(p);
                r.a.add(e);
            }
            if (types != null) {
                Boundary b = boundaryOf(g);
                for (long p : b.cells) {
                    GroupArchive.BEntry e = new GroupArchive.BEntry();
                    e.x = BinaryStarMap.px(p);
                    e.y = BinaryStarMap.py(p);
                    e.z = BinaryStarMap.pz(p);
                    e.passable = map.isPassable(p);
                    String type = types.typeAt(p);
                    e.type = (type == null || type.isEmpty()) ? "-" : type;
                    r.b.add(e);
                }
                r.bsize = r.b.size();
            }
            ar.groups.add(r);
        }
        for (int page = 0; page < pagesTotal; page++) {
            int cnt = a.pageCount(page);
            if (cnt == 0) {
                continue;
            }
            GroupArchive.PageRecord pr = new GroupArchive.PageRecord();
            pr.page = page;
            pr.aCount = cnt;
            PageTopology t = pageTopo[page];
            if (t == null) {
                pr.state = pageHasMaintainedGroup(page) ? GroupArchive.PAGE_DIRTY : GroupArchive.PAGE_SKIPPED;
            } else if (t.state == PageTopology.SINGLE) {
                pr.state = GroupArchive.PAGE_SINGLE;
                pr.compCount = 1;
            } else if (t.state == PageTopology.MULTI) {
                pr.state = GroupArchive.PAGE_MULTI;
                pr.compCount = t.compCount;
                pr.componentSizes = Arrays.copyOf(t.sizes, t.compCount);
                for (int c = 0; c < t.compCount; c++) {
                    pr.components.add(Arrays.copyOfRange(t.cells, t.offsets[c], t.offsets[c + 1]));
                }
            } else {
                pr.state = GroupArchive.PAGE_COMPLEX;
                pr.compCount = 0;
            }
            ar.pages.add(pr);
        }
        LongSet edgeSet = collectCleanEdges(a, pageTopo, pageBase, pagesTotal);
        LongList codes = new LongList(edgeSet.size());
        edgeSet.forEach(code -> {
            codes.add(code);
            return true;
        });
        long[] sorted = codes.toArray();
        Arrays.sort(sorted);
        for (long code : sorted) {
            GroupArchive.Edge e = new GroupArchive.Edge();
            e.pageA = edgePageA(code);
            e.compA = edgeCompA(code);
            e.pageB = edgePageB(code);
            e.compB = edgeCompB(code);
            ar.edges.add(e);
        }
        return ar;
    }

    /**
     * Validates and installs a 1.1 GroupArchive into this engine (StarMap baseline must already
     * match). Fail-closed: all validation first, using a temporary AIndex; live state is only
     * replaced after the whole archive is accepted. Installs A groups/members, maintained page
     * topologies, cross-page edges and validates optional B entries. Lazy B verdicts remain dirty.
     */
    public synchronized void importArchive(GroupArchive.Archive ar) {
        if (ar == null) {
            throw new IllegalArgumentException("null archive");
        }
        if (ar.sizeX != 0 || ar.sizeY != 0 || ar.sizeZ != 0) {
            if (ar.sizeX != map.sizeX() || ar.sizeY != map.sizeY() || ar.sizeZ != map.sizeZ()) {
                throw new IllegalArgumentException("archive domain " + ar.sizeX + "x" + ar.sizeY + "x"
                        + ar.sizeZ + " != map domain " + map.sizeX() + "x" + map.sizeY() + "x" + map.sizeZ());
            }
        }
        int groupCount = ar.groups.size();
        AIndex tmp = new AIndex(map);
        LongList[] tmpMembers = new LongList[groupCount];
        int[] tmpSizes = new int[groupCount];
        long total = 0;
        for (int gi = 0; gi < groupCount; gi++) {
            GroupArchive.GroupRecord r = ar.groups.get(gi);
            if (r == null) {
                throw new IllegalArgumentException("null group record " + gi);
            }
            if (r.size >= 0 && r.size != r.a.size()) {
                throw new IllegalArgumentException("group " + gi + " declared size " + r.size + " but has "
                        + r.a.size() + " A entries");
            }
            if (r.a.isEmpty()) {
                throw new IllegalArgumentException("empty group record " + gi);
            }
            LongList m = new LongList(r.a.size());
            for (GroupArchive.AEntry ae : r.a) {
                if (ae == null) {
                    throw new IllegalArgumentException("null A entry in group " + gi);
                }
                if (!inBounds(ae.x, ae.y, ae.z)) {
                    throw new IllegalArgumentException("archive A cell outside domain: " + ae.x + "," + ae.y + "," + ae.z);
                }
                long p = BinaryStarMap.pack(ae.x, ae.y, ae.z);
                if (tmp.containsKey(p)) {
                    throw new IllegalArgumentException("duplicate A cell in archive: " + p);
                }
                if (!map.isStarClosed(p)) {
                    throw new IllegalArgumentException("archive A cell is not star-closed in baseline: " + p);
                }
                int idx = m.size();
                m.add(p);
                tmp.put(p, info(gi, idx));
            }
            tmpMembers[gi] = m;
            tmpSizes[gi] = m.size();
            total += m.size();
        }
        long mapA = countMapStarClosed();
        if (mapA != total) {
            throw new IllegalArgumentException("archive A count " + total + " != map A count " + mapA);
        }
        // Each archive group must be exactly one 6-connected component and disjoint from others.
        for (int gi = 0; gi < groupCount; gi++) {
            LongList m = tmpMembers[gi];
            int n = m.size();
            LongSet visited = new LongSet(n * 2 + 8);
            LongList queue = new LongList(64);
            long start = m.get(0);
            visited.add(start);
            queue.add(start);
            int reached = 0;
            while (!queue.isEmpty()) {
                long p = queue.removeLast();
                reached++;
                for (int d = 0; d < 6; d++) {
                    long nn = neighbor(p, d);
                    if (nn < 0) {
                        continue;
                    }
                    long v = tmp.get(nn, MISSING);
                    if (v == MISSING) {
                        continue;
                    }
                    int ng = infoGroup(v);
                    if (ng != gi) {
                        throw new IllegalArgumentException("archive cross-group A-A edge between group " + gi
                                + " and " + ng + " at " + p + " - " + nn);
                    }
                    if (!visited.contains(nn)) {
                        visited.add(nn);
                        queue.add(nn);
                    }
                }
            }
            if (reached != n) {
                throw new IllegalArgumentException("archive group " + gi + " is not connected: reached "
                        + reached + " of " + n);
            }
        }
        // Optional B section: coordinates/class must match the map and group adjacency.
        for (int gi = 0; gi < groupCount; gi++) {
            GroupArchive.GroupRecord r = ar.groups.get(gi);
            if (r.b.isEmpty()) {
                continue;
            }
            if (r.bsize >= 0 && r.bsize != r.b.size()) {
                throw new IllegalArgumentException("group " + gi + " declared bsize " + r.bsize + " but has "
                        + r.b.size() + " B entries");
            }
            for (GroupArchive.BEntry be : r.b) {
                if (be == null) {
                    throw new IllegalArgumentException("null B entry in group " + gi);
                }
                if (!inBounds(be.x, be.y, be.z)) {
                    throw new IllegalArgumentException("archive B cell outside domain: " + be.x + "," + be.y + "," + be.z);
                }
                long p = BinaryStarMap.pack(be.x, be.y, be.z);
                if (tmp.get(p, MISSING) != MISSING) {
                    throw new IllegalArgumentException("archive B cell is an A cell: " + p);
                }
                if (map.isPassable(p) != be.passable) {
                    throw new IllegalArgumentException("archive B cell class mismatch at " + p);
                }
                if (be.type == null || be.type.isEmpty()) {
                    throw new IllegalArgumentException("archive B cell has no type at " + p);
                }
                boolean touches = false;
                for (int d = 0; d < 6 && !touches; d++) {
                    long q = neighbor(p, d);
                    if (q >= 0) {
                        long v = tmp.get(q, MISSING);
                        if (v != MISSING && infoGroup(v) == gi) {
                            touches = true;
                        }
                    }
                }
                if (!touches) {
                    throw new IllegalArgumentException("archive B cell " + p + " is not on group " + gi + " boundary");
                }
            }
        }
        // Page topology records.
        int[] locals = new int[PageTopology.PAGE_CELLS];
        int[] queue = new int[PageTopology.PAGE_CELLS];
        GroupArchive.PageRecord[] recByPage = new GroupArchive.PageRecord[pagesTotal];
        for (GroupArchive.PageRecord pr : ar.pages) {
            if (pr == null) {
                throw new IllegalArgumentException("null page record");
            }
            if (pr.page < 0 || pr.page >= pagesTotal) {
                throw new IllegalArgumentException("archive page out of range: " + pr.page);
            }
            if (recByPage[pr.page] != null) {
                throw new IllegalArgumentException("duplicate archive page record: " + pr.page);
            }
            if (pr.state == null) {
                throw new IllegalArgumentException("archive page " + pr.page + " has no state");
            }
            recByPage[pr.page] = pr;
        }
        PageTopology[] newTopo = new PageTopology[pagesTotal];
        for (int page = 0; page < pagesTotal; page++) {
            int cnt = tmp.pageCount(page);
            GroupArchive.PageRecord pr = recByPage[page];
            if (cnt == 0) {
                if (pr != null) {
                    throw new IllegalArgumentException("archive records topology for empty page " + page);
                }
                continue;
            }
            if (pr == null) {
                throw new IllegalArgumentException("archive missing page record for non-empty page " + page);
            }
            if (pr.aCount != cnt) {
                throw new IllegalArgumentException("archive page " + page + " aCount " + pr.aCount
                        + " != actual " + cnt);
            }
            switch (pr.state) {
                case GroupArchive.PAGE_SINGLE: {
                    PageTopology built = buildPageTopology(tmp, page, locals, queue);
                    if (built == null || built.state != PageTopology.SINGLE) {
                        throw new IllegalArgumentException("archive page " + page + " is not a single local component");
                    }
                    newTopo[page] = built;
                    break;
                }
                case GroupArchive.PAGE_MULTI: {
                    newTopo[page] = installMultiFromArchive(tmp, page, pr, locals, queue);
                    break;
                }
                case GroupArchive.PAGE_COMPLEX: {
                    PageTopology built = buildPageTopology(tmp, page, locals, queue);
                    if (built == null || built.state != PageTopology.COMPLEX) {
                        throw new IllegalArgumentException("archive page " + page + " is not complex (local components <= 8)");
                    }
                    newTopo[page] = built;
                    break;
                }
                case GroupArchive.PAGE_SKIPPED: {
                    int n = tmp.collectPageLocals(page, locals);
                    for (int i = 0; i < n; i++) {
                        long p = packLocal(page, locals[i]);
                        long v = tmp.get(p, MISSING);
                        if (v != MISSING) {
                            int g = infoGroup(v);
                            if (tmpSizes[g] >= TINY_GROUP_CELLS) {
                                throw new IllegalArgumentException("archive page " + page + " is SKIPPED but contains a cell of non-tiny group " + g);
                            }
                        }
                    }
                    newTopo[page] = null;
                    break;
                }
                case GroupArchive.PAGE_DIRTY: {
                    newTopo[page] = null;
                    break;
                }
                default:
                    throw new IllegalArgumentException("unknown archive page state: " + pr.state);
            }
        }
        // Cross-page edges: canonical undirected set, exact match against topology labels.
        LongSet actualEdges = collectCleanEdges(tmp, newTopo, pageBase, pagesTotal);
        LongSet archiveEdges = new LongSet(Math.max(16, ar.edges.size() * 2 + 8));
        for (GroupArchive.Edge e : ar.edges) {
            if (e == null) {
                throw new IllegalArgumentException("null edge record");
            }
            if (e.pageA < 0 || e.pageA >= pagesTotal || e.pageB < 0 || e.pageB >= pagesTotal) {
                throw new IllegalArgumentException("archive edge page out of range");
            }
            if (e.pageA >= e.pageB) {
                throw new IllegalArgumentException("archive edge is not canonical (pageA<pageB): "
                        + e.pageA + "," + e.compA + " -> " + e.pageB + "," + e.compB);
            }
            PageTopology ta = newTopo[e.pageA];
            PageTopology tb = newTopo[e.pageB];
            if (ta == null || tb == null || ta.state == PageTopology.COMPLEX || tb.state == PageTopology.COMPLEX) {
                throw new IllegalArgumentException("archive edge references a page without clean local components");
            }
            if (e.compA < 0 || e.compA >= ta.compCount || e.compB < 0 || e.compB >= tb.compCount) {
                throw new IllegalArgumentException("archive edge component out of range");
            }
            long code = encodeEdge(e.pageA, e.compA, e.pageB, e.compB);
            if (!archiveEdges.add(code)) {
                throw new IllegalArgumentException("duplicate archive edge");
            }
            if (!actualEdges.contains(code)) {
                throw new IllegalArgumentException("archive edge not present in topology: "
                        + e.pageA + "," + e.compA + " -> " + e.pageB + "," + e.compB);
            }
        }
        if (archiveEdges.size() != actualEdges.size()) {
            throw new IllegalArgumentException("archive edges count " + archiveEdges.size()
                    + " != topology edges " + actualEdges.size());
        }
        // Commit (validation passed): install the temporary index and restored groups/topology.
        a.clear();
        clearAllTopology();
        this.a = tmp;
        tmp.setPageListener(this::pageChanged);
        for (int g = 0; g < gMembers.length; g++) {
            gMembers[g] = null;
            gSize[g] = 0;
            openValid[g] = false;
            openFlag[g] = false;
        }
        for (int gi = 0; gi < groupCount; gi++) {
            ensureGroupCapacity(gi);
            gMembers[gi] = tmpMembers[gi];
            gSize[gi] = tmpSizes[gi];
            openValid[gi] = false;
            openFlag[gi] = false;
        }
        freeCount = 0;
        nextGroupId = groupCount;
        activeGroups = groupCount;
        System.arraycopy(newTopo, 0, pageTopo, 0, pagesTotal);
        recomputeTopoCounts();
        Arrays.fill(pageDirty, false);
        dirtyTopologyList.clear();
        dirtyTopologyPages = 0;
    }

    private static PageTopology installMultiFromArchive(AIndex idx, int page, GroupArchive.PageRecord pr,
                                                        int[] locals, int[] queue) {
        int cnt = idx.pageCount(page);
        int k = pr.compCount;
        if (k < 2 || k > MAX_MULTI_COMPONENTS) {
            throw new IllegalArgumentException("archive page " + page + " MULTI component count " + k + " out of range");
        }
        if (pr.components.size() != k || pr.componentSizes == null || pr.componentSizes.length != k) {
            throw new IllegalArgumentException("archive page " + page + " MULTI descriptor malformed");
        }
        if (pr.aCount != cnt) {
            throw new IllegalArgumentException("archive page " + page + " aCount " + pr.aCount + " != " + cnt);
        }
        byte[] labels = new byte[PageTopology.PAGE_CELLS];
        Arrays.fill(labels, (byte) -1);
        int n = idx.collectPageLocals(page, locals);
        if (n != cnt) {
            throw new IllegalStateException("page local count mismatch");
        }
        for (int i = 0; i < n; i++) {
            labels[locals[i]] = (byte) -2;
        }
        int[] cells = new int[cnt];
        int[] offsets = new int[k + 1];
        int[] sizes = new int[k];
        int pos = 0;
        boolean[] seen = new boolean[PageTopology.PAGE_CELLS];
        for (int c = 0; c < k; c++) {
            int[] comp = pr.components.get(c);
            if (comp == null || comp.length == 0) {
                throw new IllegalArgumentException("archive page " + page + " component " + c + " is empty/null");
            }
            if (comp.length != pr.componentSizes[c]) {
                throw new IllegalArgumentException("archive page " + page + " component " + c + " size "
                        + pr.componentSizes[c] + " != actual " + comp.length);
            }
            offsets[c] = pos;
            for (int li : comp) {
                if (li < 0 || li >= PageTopology.PAGE_CELLS) {
                    throw new IllegalArgumentException("archive page " + page + " local index out of range: " + li);
                }
                if (labels[li] != (byte) -2) {
                    throw new IllegalArgumentException("archive page " + page + " component cell is not A or is duplicated: " + li);
                }
                labels[li] = (byte) c;
                cells[pos++] = li;
            }
            sizes[c] = comp.length;
            // Connectivity of the declared local component.
            Arrays.fill(seen, false);
            int head = 0;
            int tail = 0;
            queue[tail++] = comp[0];
            seen[comp[0]] = true;
            int reached = 0;
            while (head < tail) {
                int li = queue[head++];
                reached++;
                if ((li & 15) != 15 && labels[li + 1] == (byte) c && !seen[li + 1]) {
                    seen[li + 1] = true;
                    queue[tail++] = li + 1;
                }
                if ((li & 15) != 0 && labels[li - 1] == (byte) c && !seen[li - 1]) {
                    seen[li - 1] = true;
                    queue[tail++] = li - 1;
                }
                if (((li >>> 8) & 15) != 15 && labels[li + 256] == (byte) c && !seen[li + 256]) {
                    seen[li + 256] = true;
                    queue[tail++] = li + 256;
                }
                if (((li >>> 8) & 15) != 0 && labels[li - 256] == (byte) c && !seen[li - 256]) {
                    seen[li - 256] = true;
                    queue[tail++] = li - 256;
                }
                if (((li >>> 4) & 15) != 15 && labels[li + 16] == (byte) c && !seen[li + 16]) {
                    seen[li + 16] = true;
                    queue[tail++] = li + 16;
                }
                if (((li >>> 4) & 15) != 0 && labels[li - 16] == (byte) c && !seen[li - 16]) {
                    seen[li - 16] = true;
                    queue[tail++] = li - 16;
                }
            }
            if (reached != comp.length) {
                throw new IllegalArgumentException("archive page " + page + " component " + c
                        + " is not 6-connected: reached " + reached + " of " + comp.length);
            }
        }
        if (pos != cnt) {
            throw new IllegalArgumentException("archive page " + page + " components cover " + pos + " of " + cnt + " A cells");
        }
        offsets[k] = pos;
        // Distinct declared components must not be adjacent (they would be one local component).
        for (int li = 0; li < PageTopology.PAGE_CELLS; li++) {
            int c = labels[li];
            if (c < 0) {
                continue;
            }
            if ((li & 15) != 15 && labels[li + 1] >= 0 && labels[li + 1] != c) {
                throw new IllegalArgumentException("archive page " + page + " adjacent cells in different components");
            }
            if ((li & 15) != 0 && labels[li - 1] >= 0 && labels[li - 1] != c) {
                throw new IllegalArgumentException("archive page " + page + " adjacent cells in different components");
            }
            if (((li >>> 8) & 15) != 15 && labels[li + 256] >= 0 && labels[li + 256] != c) {
                throw new IllegalArgumentException("archive page " + page + " adjacent cells in different components");
            }
            if (((li >>> 8) & 15) != 0 && labels[li - 256] >= 0 && labels[li - 256] != c) {
                throw new IllegalArgumentException("archive page " + page + " adjacent cells in different components");
            }
            if (((li >>> 4) & 15) != 15 && labels[li + 16] >= 0 && labels[li + 16] != c) {
                throw new IllegalArgumentException("archive page " + page + " adjacent cells in different components");
            }
            if (((li >>> 4) & 15) != 0 && labels[li - 16] >= 0 && labels[li - 16] != c) {
                throw new IllegalArgumentException("archive page " + page + " adjacent cells in different components");
            }
        }
        return PageTopology.multi(labels, cells, offsets, sizes, cnt);
    }

    /**
     * Compares a v2 archive against the current engine: A partition, maintained page topology,
     * cross-page edges and optional B boundary cells. Throws IllegalArgumentException on mismatch.
     */
    public synchronized void verifyArchiveAgainst(GroupArchive.Archive ar) {
        if (ar == null) {
            throw new IllegalArgumentException("null archive");
        }
        if (ar.sizeX != 0 || ar.sizeY != 0 || ar.sizeZ != 0) {
            if (ar.sizeX != map.sizeX() || ar.sizeY != map.sizeY() || ar.sizeZ != map.sizeZ()) {
                throw new IllegalArgumentException("archive domain " + ar.sizeX + "x" + ar.sizeY + "x"
                        + ar.sizeZ + " != map domain " + map.sizeX() + "x" + map.sizeY() + "x" + map.sizeZ());
            }
        }
        List<long[]> expected = new ArrayList<>(ar.groups.size());
        for (int gi = 0; gi < ar.groups.size(); gi++) {
            GroupArchive.GroupRecord r = ar.groups.get(gi);
            if (r == null) {
                throw new IllegalArgumentException("null group record " + gi);
            }
            if (r.size >= 0 && r.size != r.a.size()) {
                throw new IllegalArgumentException("archive group " + gi + " declared size " + r.size
                        + " but has " + r.a.size() + " A entries");
            }
            long[] arr = new long[r.a.size()];
            for (int i = 0; i < arr.length; i++) {
                GroupArchive.AEntry e = r.a.get(i);
                arr[i] = BinaryStarMap.pack(e.x, e.y, e.z);
            }
            Arrays.sort(arr);
            expected.add(arr);
        }
        List<long[]> actual = new ArrayList<>();
        for (int g = 0; g < nextGroupId; g++) {
            if (gSize[g] == 0) {
                continue;
            }
            long[] arr = gMembers[g].toArray();
            Arrays.sort(arr);
            actual.add(arr);
        }
        sortComponents(expected);
        sortComponents(actual);
        if (expected.size() != actual.size()) {
            throw new IllegalArgumentException("archive groups=" + expected.size() + " engine groups=" + actual.size());
        }
        for (int i = 0; i < expected.size(); i++) {
            if (!Arrays.equals(expected.get(i), actual.get(i))) {
                throw new IllegalArgumentException("archive group #" + i + " differs from engine A partition");
            }
        }
        // Topology records.
        GroupArchive.PageRecord[] recByPage = new GroupArchive.PageRecord[pagesTotal];
        for (GroupArchive.PageRecord pr : ar.pages) {
            if (pr == null || pr.page < 0 || pr.page >= pagesTotal) {
                throw new IllegalArgumentException("archive page record out of range");
            }
            if (recByPage[pr.page] != null) {
                throw new IllegalArgumentException("duplicate archive page record: " + pr.page);
            }
            recByPage[pr.page] = pr;
        }
        for (int page = 0; page < pagesTotal; page++) {
            int cnt = a.pageCount(page);
            GroupArchive.PageRecord pr = recByPage[page];
            if (cnt == 0) {
                if (pr != null) {
                    throw new IllegalArgumentException("archive records topology for empty page " + page);
                }
                if (pageTopo[page] != null) {
                    throw new IllegalArgumentException("engine has topology for empty page " + page);
                }
                continue;
            }
            if (pr == null) {
                throw new IllegalArgumentException("archive missing page record for non-empty page " + page);
            }
            if (pr.aCount != cnt) {
                throw new IllegalArgumentException("archive page " + page + " aCount " + pr.aCount + " != " + cnt);
            }
            PageTopology t = pageTopo[page];
            switch (pr.state) {
                case GroupArchive.PAGE_SINGLE:
                    if (t == null || t.state != PageTopology.SINGLE) {
                        throw new IllegalArgumentException("archive page " + page + " SINGLE differs from engine topology");
                    }
                    break;
                case GroupArchive.PAGE_MULTI: {
                    if (t == null || t.state != PageTopology.MULTI) {
                        throw new IllegalArgumentException("archive page " + page + " MULTI differs from engine topology");
                    }
                    if (t.compCount != pr.compCount) {
                        throw new IllegalArgumentException("archive page " + page + " component count differs: "
                                + pr.compCount + " vs " + t.compCount);
                    }
                    List<int[]> exp = new ArrayList<>(pr.compCount);
                    for (int c = 0; c < pr.compCount; c++) {
                        int[] comp = pr.components.get(c);
                        if (comp == null) {
                            throw new IllegalArgumentException("archive page " + page + " missing component " + c);
                        }
                        int[] cp = Arrays.copyOf(comp, comp.length);
                        Arrays.sort(cp);
                        exp.add(cp);
                    }
                    List<int[]> act = new ArrayList<>(t.compCount);
                    for (int c = 0; c < t.compCount; c++) {
                        int[] cp = Arrays.copyOfRange(t.cells, t.offsets[c], t.offsets[c + 1]);
                        Arrays.sort(cp);
                        act.add(cp);
                    }
                    sortIntArrays(exp);
                    sortIntArrays(act);
                    if (exp.size() != act.size()) {
                        throw new IllegalArgumentException("archive page " + page + " component count differs");
                    }
                    for (int c = 0; c < exp.size(); c++) {
                        if (!Arrays.equals(exp.get(c), act.get(c))) {
                            throw new IllegalArgumentException("archive page " + page + " local components differ");
                        }
                    }
                    break;
                }
                case GroupArchive.PAGE_COMPLEX:
                    if (t == null || t.state != PageTopology.COMPLEX) {
                        throw new IllegalArgumentException("archive page " + page + " COMPLEX differs from engine topology");
                    }
                    break;
                case GroupArchive.PAGE_SKIPPED:
                case GroupArchive.PAGE_DIRTY:
                    if (t != null) {
                        throw new IllegalArgumentException("archive page " + page + " is " + pr.state
                                + " but engine maintains topology for it");
                    }
                    break;
                default:
                    throw new IllegalArgumentException("unknown archive page state: " + pr.state);
            }
        }
        // Cross-page edges.
        LongSet actualEdges = collectCleanEdges(a, pageTopo, pageBase, pagesTotal);
        LongSet archiveEdges = new LongSet(Math.max(16, ar.edges.size() * 2 + 8));
        for (GroupArchive.Edge e : ar.edges) {
            if (e == null) {
                throw new IllegalArgumentException("null edge record");
            }
            if (e.pageA >= e.pageB) {
                throw new IllegalArgumentException("archive edge is not canonical (pageA<pageB)");
            }
            long code = encodeEdge(e.pageA, e.compA, e.pageB, e.compB);
            if (!archiveEdges.add(code)) {
                throw new IllegalArgumentException("duplicate archive edge");
            }
            if (!actualEdges.contains(code)) {
                throw new IllegalArgumentException("archive edge not present in engine topology");
            }
        }
        if (archiveEdges.size() != actualEdges.size()) {
            throw new IllegalArgumentException("archive edges count " + archiveEdges.size()
                    + " != engine topology edges " + actualEdges.size());
        }
        // Optional B: exact boundary set and passable flags for each group that has B entries.
        for (GroupArchive.GroupRecord r : ar.groups) {
            if (r.b.isEmpty()) {
                continue;
            }
            if (r.a.isEmpty()) {
                throw new IllegalArgumentException("archive group with B but no A");
            }
            long first = BinaryStarMap.pack(r.a.get(0).x, r.a.get(0).y, r.a.get(0).z);
            int g = groupOf(first);
            if (g < 0) {
                throw new IllegalArgumentException("archive group first A cell not in engine: " + first);
            }
            Boundary b = boundaryOf(g);
            LongSet bset = new LongSet(b.size * 2 + 8);
            for (long p : b.cells) {
                bset.add(p);
            }
            if (r.b.size() != b.size) {
                throw new IllegalArgumentException("archive B size " + r.b.size() + " != engine boundary " + b.size
                        + " for group " + g);
            }
            for (GroupArchive.BEntry be : r.b) {
                long p = BinaryStarMap.pack(be.x, be.y, be.z);
                if (!bset.contains(p)) {
                    throw new IllegalArgumentException("archive B cell " + p + " is not on engine boundary of group " + g);
                }
                if (map.isPassable(p) != be.passable) {
                    throw new IllegalArgumentException("archive B cell passable flag mismatch at " + p);
                }
                if (be.type == null || be.type.isEmpty()) {
                    throw new IllegalArgumentException("archive B cell has no type at " + p);
                }
            }
        }
    }

    private static void sortComponents(List<long[]> comps) {
        comps.sort((x, y) -> {
            int c = Integer.compare(x.length, y.length);
            if (c != 0) {
                return c;
            }
            for (int i = 0; i < x.length; i++) {
                c = Long.compare(x[i], y[i]);
                if (c != 0) {
                    return c;
                }
            }
            return 0;
        });
    }

    private static void sortIntArrays(List<int[]> comps) {
        comps.sort((x, y) -> {
            int c = Integer.compare(x.length, y.length);
            if (c != 0) {
                return c;
            }
            for (int i = 0; i < x.length; i++) {
                c = Integer.compare(x[i], y[i]);
                if (c != 0) {
                    return c;
                }
            }
            return 0;
        });
    }
}
