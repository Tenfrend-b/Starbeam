package dev.starbeam.engine;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.io.ByteArrayOutputStream;
import java.io.DataOutputStream;
import java.io.IOException;
import java.io.OutputStream;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.util.zip.CRC32C;

/**
 * Binary seal-group engine, Starbeam 1.1: <b>tree-free flood / page-topology engine</b>.
 *
 * <p><b>Path B prototype — two-level ownership.</b> The A index value is
 * {@code (blockId << 32) | indexInBlock}: a cell points at a page-local ownership <em>block</em>
 * (one 6-connected local component of its 16<sup>3</sup> page, see {@link PageBlocks}) and a block
 * points at its global group ({@code blockOwner}). This is transparent to the public API: the
 * values and member views are exactly those of the 1.1 engine. The difference is mutation cost:
 * <ul>
 *   <li>a true split traverses the block graph (nodes = page-local components, edges = cross-page
 *       A-A contacts) and re-owns whole blocks; no survivor cell value is rewritten and no member
 *       list is rebuilt;</li>
 *   <li>a merge splices per-group block lists and re-points the absorbed blocks' owner;</li>
 *   <li>only pages whose A set actually changed are re-partitioned (at most 4096 cells/page), and
 *       cross-page adjacency lists are rebuilt lazily for the pages a flood expands.</li>
 * </ul>
 *
 * <h2>Data model</h2>
 * <ul>
 *   <li>{@code A} = PASSABLE cells with six-direction HIT. Groups are the 6-connected components of
 *       A (unchanged from 1.0).</li>
 *   <li>There is no tree, no root/anchor, no arm direction. Every live group owns a list of
 *       ownership blocks; each block owns a list of cells. A group's cells are the concatenation
 *       of its blocks' cell lists.</li>
 *   <li>Every 16<sup>3</sup> page can lazily maintain its <em>local topology</em>
 *       ({@link PageTopology}): the 6-connected components of A restricted to that page (1..8
 *       components), their sizes/labels, and - derived on the fly from labels - cross-page
 *       adjacency. The ownership partition ({@link PageBlocks}) is always kept for every non-empty
 *       page; {@link PageTopology} remains the lazily built flood/archive view. Pages with one
 *       local component are "single cavity" (including partial / edge
 *       pages); pages with 9+ local components are {@code COMPLEX} and expose no graph nodes
 *       (floods degrade to per-cell traversal there); pages of small groups are never maintained
 *       and floods use a cell-level fallback.</li>
 * </ul>
 *
 * <h2>Mutation</h2>
 * <ul>
 *   <li><b>A+</b>: find connected components among the newly created A cells; create one group per
 *       component; scan the new cells' 6-neighbours for A-A contacts and union adjacent groups;
 *       splice block lists into a preferred base group. No flood, no B materialisation, no page
 *       topology rebuild (changed pages are just invalidated).</li>
 *   <li><b>A-</b>: detach removed cells with O(1) swap-removes inside their block's cell list
 *       (using the old block/index), then re-partition only the pages that lost A cells. Large
 *       groups detect splits with a <em>block-graph flood</em>: surviving blocks adjacent to
 *       removed cells are multi-source seeds; cross-page adjacency lists are rebuilt lazily per
 *       dirty page; union-find over seed classes stops early as soon as all seeds are connected.
 *       If not all seeds connect, the visited blocks are bucketed into exact components and group
 *       ids are reassigned per block. Small groups use an exact cell-level BFS fallback.</li>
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
 * exact cell-level multi-source BFS over their blocks' cell lists. 4096 is the capacity of one 16^3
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
    /**
     * Fast-negation switch ({@code true} by default): a group that loses exactly one A cell runs
     * the 26-neighbour non-split witness first; when it succeeds the split flood and the page
     * re-partition are skipped. Set to {@code false} to force the exact path for A/B measurement
     * (no counter is reported as a miss while disabled).
     */
    public static final String FAST_NEGATION_PROPERTY = "starbeam.engine.fastNegation";

    private static final long MISSING = Long.MIN_VALUE;

    private static final long[] PACK_DELTA = {1L, -1L, 1L << 20, -(1L << 20), 1L << 10, -(1L << 10)};
    /** Local-index deltas for +X,-X,+Y,-Y,+Z,-Z inside a 16^3 page. */
    private static final int[] LOCAL_DELTA = {1, -1, 256, -256, 16, -16};

    // ------------------------------------------------------------------
    // fast-negation witness: the 3x3x3 shell around a removed cell (27 slots, centre unused).
    // Slot index = (dx+1) + 3*(dy+1) + 9*(dz+1); the six face slots have |dx|+|dy|+|dz| = 1.
    // ------------------------------------------------------------------
    static final int SHELL_CENTRE = 13;
    static final long SHELL_FACE_BITS = (1L << 4) | (1L << 10) | (1L << 12) | (1L << 14) | (1L << 16) | (1L << 22);
    static final long[] SHELL_PACK_OFFSET = new long[27];
    static final long[] SHELL_ADJ = new long[27];

    static {
        for (int i = 0; i < 27; i++) {
            int dx = (i % 3) - 1;
            int dy = ((i / 3) % 3) - 1;
            int dz = (i / 9) - 1;
            SHELL_PACK_OFFSET[i] = dx + ((long) dz << 10) + ((long) dy << 20);
            long adj = 0L;
            for (int d = 0; d < 6; d++) {
                int nx = dx + (d == 0 ? 1 : d == 1 ? -1 : 0);
                int ny = dy + (d == 2 ? 1 : d == 3 ? -1 : 0);
                int nz = dz + (d == 4 ? 1 : d == 5 ? -1 : 0);
                if (nx < -1 || nx > 1 || ny < -1 || ny > 1 || nz < -1 || nz > 1) {
                    continue;
                }
                int ni = (nx + 1) + 3 * (ny + 1) + 9 * (nz + 1);
                adj |= 1L << ni;
            }
            SHELL_ADJ[i] = adj;
        }
    }

    private final BinaryStarMap map;
    private AIndex a;
    private final int pagesX;
    private final int pagesZ;
    private final int pagesTotal;
    /** Whether single-A- removals of one group try the 26-neighbour fast-negation witness first. */
    private boolean fastNegationEnabled;

    // ------------------------------------------------------------------
    // group table (live group iff gSize[g] > 0; its cells are the union of its blocks)
    // ------------------------------------------------------------------
    private int[] gSize = new int[64];
    /** Intrusive doubly linked list of ownership blocks per group; -1 = empty. */
    private int[] gBlockHead = new int[64];
    private int[] gBlockTail = new int[64];
    /** Cached group open verdict and whether it is valid for the current state. */
    private boolean[] openValid = new boolean[64];
    private boolean[] openFlag = new boolean[64];
    private int[] freeIds = new int[64];
    private int freeCount;
    private int nextGroupId;
    private int activeGroups;
    /** Reused per-batch affected-group stamps; avoids allocating arrays sized by group history. */
    private int[] affectedStamp = new int[64];
    private int[] affectedIndex = new int[64];
    private int affectedToken;

    // ------------------------------------------------------------------
    // Path B prototype: two-level ownership.  cell -> block -> group.
    //
    // A block is one local component of one 16^3 page (or, transiently during an A+ batch, a
    // flat "temp" block holding a freshly created new-cell component before its pages are
    // re-partitioned).  The high 32 bits of an AIndex value are the block id and the low 32 bits
    // are the cell's index inside that block's cell list.  Splits and merges only change
    // blockOwner / splice per-group block lists; cells are never relabelled for them.
    // ------------------------------------------------------------------
    private static final int WARM_TOPOLOGY_PAGE_LIMIT =
            Integer.getInteger("starbeam.engine.warmTopologyPages", 128);
    /**
     * Legacy passable-count threshold for choosing the page-enumeration rebuild strategy. Kept
     * tunable for diagnostics; the normal path uses the estimated-cost choice in
     * {@link #rebuildIndexFromMap()}.
     */
    private static final long SPARSE_REBUILD_LIMIT =
            Long.getLong("starbeam.engine.sparseRebuildLimit", 3_000_000L);
    private int blockNextId;
    private int liveBlockCount;
    private int[] blockOwner = new int[256];
    private int[] blockPage = new int[256];
    private LongList[] blockCells = new LongList[256];
    private int[] blockPrev = new int[256];
    private int[] blockNext = new int[256];
    private int[][] blockAdj = new int[256][];
    /**
     * Per-block summary of the lazy c(p) cache: {@code blockOpenKnown} counts A cells with known
     * positive c(p); {@code blockUnknown} counts A cells whose c(p) is unknown (-1 or sparse page).
     * Cells with known c(p)==0 are counted by neither. Both zero means a block provably has no
     * open contribution, so isOpen may skip its cells; unknown cells are resolved lazily.
     */
    private int[] blockOpenKnown = new int[256];
    private int[] blockUnknown = new int[256];
    private int[] freeBlocks = new int[64];
    private int freeBlockCount;
    private int[] blockFloodStamp = new int[256];
    private int[] blockFloodClass = new int[256];
    /** Authored page-local ownership partition; null iff page has no A cells. */
    private final PageBlocks[] pageBlocks;
    /** Pages whose block adjacency lists are stale (touched page or one of its face neighbours). */
    private final boolean[] pageAdjDirty;
    private final LongList dirtyAdjList = new LongList(32);
    private int dirtyAdjPages;
    /** Reused scratch for page re-partitioning during applyChanges / baseline build. */
    private final int[] reblockLabels = new int[PageTopology.PAGE_CELLS];
    private final int[] reblockCells = new int[PageTopology.PAGE_CELLS];
    private final int[] reblockQueue = new int[PageTopology.PAGE_CELLS];
    private final int[] reblockOffsets = new int[PageTopology.PAGE_CELLS + 1];
    private final int[] reblockSizes = new int[PageTopology.PAGE_CELLS];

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
        this.fastNegationEnabled = Boolean.parseBoolean(System.getProperty(FAST_NEGATION_PROPERTY, "true"));
        this.pageTopo = new PageTopology[pagesTotal];
        this.pageDirty = new boolean[pagesTotal];
        this.pageBase = new long[pagesTotal];
        this.pageFloodToken = new int[pagesTotal];
        this.pageBlocks = new PageBlocks[pagesTotal];
        this.pageAdjDirty = new boolean[pagesTotal];
        Arrays.fill(gBlockHead, -1);
        Arrays.fill(gBlockTail, -1);
        Arrays.fill(blockOwner, -1);
        Arrays.fill(blockPage, -1);
        Arrays.fill(blockPrev, -1);
        Arrays.fill(blockNext, -1);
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

    /** Enables/disables the single-A- fast-negation witness for subsequent batches. */
    public synchronized void setFastNegationEnabled(boolean enabled) {
        this.fastNegationEnabled = enabled;
    }

    public synchronized boolean fastNegationEnabled() {
        return fastNegationEnabled;
    }

    // ------------------------------------------------------------------
    // basic helpers
    // ------------------------------------------------------------------
    /** AIndex value encoding: high 32 bits = tag (block id in steady state), low 32 = index. */
    private static long encode(int tag, int index) {
        return ((long) tag << 32) | (index & 0xFFFFFFFFL);
    }

    private static int tagOf(long v) {
        return (int) (v >>> 32);
    }

    private static int indexOf(long v) {
        return (int) v;
    }

    /** Owner group of an AIndex value, or -1 for MISSING / a free block. */
    private int ownerOfValue(long v) {
        if (v == MISSING) {
            return -1;
        }
        int b = tagOf(v);
        return (b >= 0 && b < blockOwner.length) ? blockOwner[b] : -1;
    }

    /** Internal group lookup (no synchronization): -1 when not A. */
    private int aGroup(long p) {
        return ownerOfValue(a.get(p, MISSING));
    }

    private boolean live(int g) {
        return g >= 0 && g < gSize.length && gSize[g] > 0;
    }

    private void ensureGroupCapacity(int id) {
        if (id >= gSize.length) {
            int old = gSize.length;
            int newCap = Math.max(id + 1, old + (old >> 1));
            gSize = Arrays.copyOf(gSize, newCap);
            gBlockHead = Arrays.copyOf(gBlockHead, newCap);
            Arrays.fill(gBlockHead, old, newCap, -1);
            gBlockTail = Arrays.copyOf(gBlockTail, newCap);
            Arrays.fill(gBlockTail, old, newCap, -1);
            openValid = Arrays.copyOf(openValid, newCap);
            openFlag = Arrays.copyOf(openFlag, newCap);
            affectedStamp = Arrays.copyOf(affectedStamp, newCap);
            affectedIndex = Arrays.copyOf(affectedIndex, newCap);
        }
    }

    private void ensureBlockCapacity(int id) {
        int old = blockOwner.length;
        if (id < old) {
            return;
        }
        int newCap = Math.max(id + 1, old + (old >> 1));
        blockOwner = Arrays.copyOf(blockOwner, newCap);
        Arrays.fill(blockOwner, old, newCap, -1);
        blockPage = Arrays.copyOf(blockPage, newCap);
        Arrays.fill(blockPage, old, newCap, -1);
        blockCells = Arrays.copyOf(blockCells, newCap);
        blockPrev = Arrays.copyOf(blockPrev, newCap);
        Arrays.fill(blockPrev, old, newCap, -1);
        blockNext = Arrays.copyOf(blockNext, newCap);
        Arrays.fill(blockNext, old, newCap, -1);
        blockAdj = Arrays.copyOf(blockAdj, newCap);
        blockOpenKnown = Arrays.copyOf(blockOpenKnown, newCap);
        blockUnknown = Arrays.copyOf(blockUnknown, newCap);
        blockFloodStamp = Arrays.copyOf(blockFloodStamp, newCap);
        blockFloodClass = Arrays.copyOf(blockFloodClass, newCap);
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

    /** Frees a live group id (its block list must already be empty; open cache reset). */
    private void freeGroup(int g) {
        if (gBlockHead[g] != -1) {
            throw new IllegalStateException("freeing group " + g + " while it still owns blocks");
        }
        gBlockHead[g] = -1;
        gBlockTail[g] = -1;
        gSize[g] = 0;
        openValid[g] = false;
        openFlag[g] = false;
        pushFreeId(g);
        activeGroups--;
    }

    // ------------------------------------------------------------------
    // block table helpers
    // ------------------------------------------------------------------
    private void appendBlockToGroup(int g, int b) {
        int tail = gBlockTail[g];
        blockOwner[b] = g;
        blockNext[b] = -1;
        blockPrev[b] = tail;
        if (tail >= 0) {
            blockNext[tail] = b;
        } else {
            gBlockHead[g] = b;
        }
        gBlockTail[g] = b;
    }

    /** Unlinks block b from the list of its current owner (does not touch blockOwner). */
    private void unlinkBlock(int b) {
        int g = blockOwner[b];
        int prev = blockPrev[b];
        int next = blockNext[b];
        if (prev >= 0) {
            blockNext[prev] = next;
        } else if (g >= 0) {
            gBlockHead[g] = next;
        }
        if (next >= 0) {
            blockPrev[next] = prev;
        } else if (g >= 0) {
            gBlockTail[g] = prev;
        }
        blockPrev[b] = -1;
        blockNext[b] = -1;
    }

    /**
     * Allocates a block. {@code cells} is adopted (exact-size array) and its length is the block
     * size. {@code page} is -1 for transient flat temp blocks, otherwise the owning page.
     */
    private int newBlock(int page, int owner, long[] cells, int n) {
        int id;
        if (freeBlockCount > 0) {
            id = freeBlocks[--freeBlockCount];
        } else {
            id = blockNextId++;
        }
        ensureBlockCapacity(id);
        blockOwner[id] = owner;
        blockPage[id] = page;
        blockCells[id] = new LongList(cells, n);
        blockAdj[id] = null;
        blockOpenKnown[id] = 0;
        blockUnknown[id] = n;
        blockPrev[id] = -1;
        blockNext[id] = -1;
        liveBlockCount++;
        if (owner >= 0) {
            appendBlockToGroup(owner, id);
        }
        return id;
    }

    private void freeBlock(int b) {
        if (b < 0 || b >= blockNextId || blockCells[b] == null) {
            throw new IllegalStateException("freeing dead block " + b);
        }
        if (blockOwner[b] >= 0) {
            unlinkBlock(b);
        }
        blockOwner[b] = -1;
        blockPage[b] = -1;
        blockCells[b] = null;
        blockAdj[b] = null;
        blockOpenKnown[b] = 0;
        blockUnknown[b] = 0;
        blockPrev[b] = -1;
        blockNext[b] = -1;
        liveBlockCount--;
        if (freeBlockCount == freeBlocks.length) {
            freeBlocks = Arrays.copyOf(freeBlocks, freeBlocks.length * 2);
        }
        freeBlocks[freeBlockCount++] = b;
    }

    /**
     * Creates a new group from a freshly found connected cell set. A single transient flat block
     * owns the cells until the pages touched by the batch are re-partitioned at the end of addA.
     */
    private int createGroupFromCells(LongList members, LongList tempBlocks) {
        int id = allocGroupId();
        ensureGroupCapacity(id);
        gBlockHead[id] = -1;
        gBlockTail[id] = -1;
        gSize[id] = members.size();
        openValid[id] = false;
        openFlag[id] = false;
        activeGroups++;
        long[] cells = members.toArray();
        int b = newBlock(-1, id, cells, cells.length);
        tempBlocks.add(b);
        for (int i = 0; i < cells.length; i++) {
            a.put(cells[i], encode(b, i));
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
    // two-level ownership: page partition, reblocking and cross-page adjacency
    // ------------------------------------------------------------------
    /**
     * Computes the canonical local-component partition of {@code page}'s current A cells into the
     * reblock scratch arrays. Returns the component count. {@code reblockLabels} is scratch only
     * (-1 non-A, -2 pending A, >= 0 component index); it is not persisted.
     */
    private int computePagePartition(int page) {
        int cnt = a.collectPageLocals(page, pageLocalScratch);
        if (cnt == 0) {
            reblockOffsets[0] = 0;
            return 0;
        }
        int[] labels = reblockLabels;
        Arrays.fill(labels, -1);
        for (int i = 0; i < cnt; i++) {
            labels[pageLocalScratch[i]] = -2;
        }
        int[] q = reblockQueue;
        int compCount = 0;
        int pos = 0;
        for (int i = 0; i < cnt; i++) {
            int start = pageLocalScratch[i];
            if (labels[start] != -2) {
                continue;
            }
            int c = compCount++;
            reblockOffsets[c] = pos;
            int head = 0;
            int tail = 0;
            q[tail++] = start;
            labels[start] = c;
            while (head < tail) {
                int li = q[head++];
                reblockCells[pos++] = li;
                if ((li & 15) != 15) {
                    int ni = li + 1;
                    if (labels[ni] == -2) {
                        labels[ni] = c;
                        q[tail++] = ni;
                    }
                }
                if ((li & 15) != 0) {
                    int ni = li - 1;
                    if (labels[ni] == -2) {
                        labels[ni] = c;
                        q[tail++] = ni;
                    }
                }
                if (((li >>> 8) & 15) != 15) {
                    int ni = li + 256;
                    if (labels[ni] == -2) {
                        labels[ni] = c;
                        q[tail++] = ni;
                    }
                }
                if (((li >>> 8) & 15) != 0) {
                    int ni = li - 256;
                    if (labels[ni] == -2) {
                        labels[ni] = c;
                        q[tail++] = ni;
                    }
                }
                if (((li >>> 4) & 15) != 15) {
                    int ni = li + 16;
                    if (labels[ni] == -2) {
                        labels[ni] = c;
                        q[tail++] = ni;
                    }
                }
                if (((li >>> 4) & 15) != 0) {
                    int ni = li - 16;
                    if (labels[ni] == -2) {
                        labels[ni] = c;
                        q[tail++] = ni;
                    }
                }
            }
            reblockSizes[c] = pos - reblockOffsets[c];
        }
        reblockOffsets[compCount] = pos;
        return compCount;
    }

    /**
     * Recomputes the per-block c(p) summary for every block of one page from the current cache
     * state. Used after a page is re-partitioned/re-blocked or receives new A cells; fast A-
     * removals keep their counters incrementally and do not call this. A sparse page has no
     * per-cell c(p) cache, so all its cells count as unknown.
     */
    private void rebuildBlockCounters(int page) {
        PageBlocks pb = pageBlocks[page];
        if (pb == null) {
            return;
        }
        boolean cached = a.hasContribCache(page);
        int[] ids = pb.blockIds;
        for (int c = 0; c < ids.length; c++) {
            recountBlock(ids[c], cached);
        }
    }

    /** Recomputes the c(p) summary for only the blocks changed by an incremental A+ page update. */
    private void rebuildBlockCounters(int page, LongList changed) {
        if (changed == null || changed.isEmpty()) {
            return;
        }
        boolean cached = a.hasContribCache(page);
        long[] raw = changed.raw();
        for (int i = 0; i < changed.size(); i++) {
            int b = (int) raw[i];
            if (b < 0 || b >= blockNextId || blockPage[b] != page || blockCells[b] == null) {
                continue;
            }
            recountBlock(b, cached);
        }
    }

    private void recountBlock(int b, boolean cached) {
        LongList m = blockCells[b];
        if (m == null) {
            blockOpenKnown[b] = 0;
            blockUnknown[b] = 0;
            return;
        }
        int pos = 0, unknown = 0;
        long[] raw = m.raw();
        int n = m.size();
        if (!cached) {
            unknown = n;
        } else {
            for (int i = 0; i < n; i++) {
                int cv = a.getContrib(raw[i]);
                if (cv < 0) {
                    unknown++;
                } else if (cv > 0) {
                    pos++;
                }
            }
        }
        blockOpenKnown[b] = pos;
        blockUnknown[b] = unknown;
    }

    private void markAdjDirty(int page) {
        if (!pageAdjDirty[page]) {
            pageAdjDirty[page] = true;
            dirtyAdjList.add(page);
            dirtyAdjPages++;
        }
    }

    /** Marks a re-partitioned page and its face-neighbour pages: their adjacency lists are stale. */
    private void markAdjDirtyAround(int page) {
        markAdjDirty(page);
        int px = page % pagesX;
        int rest = page / pagesX;
        int pz = rest % pagesZ;
        int py = rest / pagesZ;
        if (px + 1 < pagesX) {
            markAdjDirty(page + 1);
        }
        if (px > 0) {
            markAdjDirty(page - 1);
        }
        if (pz + 1 < pagesZ) {
            markAdjDirty(page + pagesX);
        }
        if (pz > 0) {
            markAdjDirty(page - pagesX);
        }
        int slice = pagesX * pagesZ;
        int pyCount = pagesTotal / slice;
        if (py + 1 < pyCount) {
            markAdjDirty(page + slice);
        }
        if (py > 0) {
            markAdjDirty(page - slice);
        }
    }

    /**
     * Re-partitions all pages in {@code pages} whose A set changed. Cells in those pages get new
     * block ids / indices (at most 4096 per page). Group ownership of each new local component is
     * read from any of its cells' old block, so callers must keep old blocks/owners intact until
     * this runs. {@code result} may be null.
     */
    private void reblockPages(LongList pages, BatchResult result) {
        int np = pages.size();
        if (np == 0) {
            return;
        }
        long[] raw = pages.raw();
        Arrays.sort(raw, 0, np);
        int uniq = 0;
        for (int i = 0; i < np; i++) {
            if (uniq == 0 || raw[uniq - 1] != raw[i]) {
                raw[uniq++] = raw[i];
            }
        }
        np = uniq;
        int[][] newCells = new int[np][];
        int[][] newOffsets = new int[np][];
        int[][] newOwners = new int[np][];
        int[] compCounts = new int[np];
        // Pass 1: partition + read owners while the old block table is still intact.
        for (int pi = 0; pi < np; pi++) {
            int page = (int) raw[pi];
            int k = computePagePartition(page);
            compCounts[pi] = k;
            if (k == 0) {
                continue;
            }
            int total = reblockOffsets[k];
            int[] cells = Arrays.copyOf(reblockCells, total);
            int[] offs = Arrays.copyOf(reblockOffsets, k + 1);
            int[] owners = new int[k];
            for (int c = 0; c < k; c++) {
                long p = packLocal(page, cells[offs[c]]);
                int owner = ownerOfValue(a.get(p, MISSING));
                if (owner < 0) {
                    throw new IllegalStateException("no owner for A cell " + p + " while reblocking page " + page);
                }
                owners[c] = owner;
            }
            newCells[pi] = cells;
            newOffsets[pi] = offs;
            newOwners[pi] = owners;
        }
        // Pass 2: free the old blocks of all touched pages before reusing block ids.
        for (int pi = 0; pi < np; pi++) {
            int page = (int) raw[pi];
            PageBlocks old = pageBlocks[page];
            if (old != null) {
                for (int b : old.blockIds) {
                    freeBlock(b);
                }
                pageBlocks[page] = null;
            }
        }
        // Pass 3: allocate new page-local blocks and rewrite the cells' AIndex values.
        long relabelled = 0;
        for (int pi = 0; pi < np; pi++) {
            int page = (int) raw[pi];
            int k = compCounts[pi];
            if (k == 0) {
                pageBlocks[page] = null;
                markAdjDirtyAround(page);
                continue;
            }
            int[] cells = newCells[pi];
            int[] offs = newOffsets[pi];
            int[] owners = newOwners[pi];
            int[] blockIds = new int[k];
            int total = offs[k];
            for (int c = 0; c < k; c++) {
                int from = offs[c];
                int to = offs[c + 1];
                long[] global = new long[to - from];
                int pos = 0;
                int unknown = 0;
                for (int j = from; j < to; j++) {
                    long gp = packLocal(page, cells[j]);
                    global[j - from] = gp;
                    // c(p) values are per cell and survive re-partitioning; summarize them in
                    // the same pass instead of walking the new blocks a second time.
                    int cv = a.getContrib(gp);
                    if (cv < 0) {
                        unknown++;
                    } else if (cv > 0) {
                        pos++;
                    }
                }
                int b = newBlock(page, owners[c], global, global.length);
                blockIds[c] = b;
                blockOpenKnown[b] = pos;
                blockUnknown[b] = unknown;
                for (int j = 0; j < global.length; j++) {
                    a.put(global[j], encode(b, j));
                }
            }
            pageBlocks[page] = new PageBlocks(blockIds, total);
            relabelled += total;
            markAdjDirtyAround(page);
        }
        if (result != null) {
            result.ownerPagesReblocked += np;
            result.ownerCellsReblocked += relabelled;
        }
    }

    // ------------------------------------------------------------------
    // A+ incremental ownership update (no full-page scan / no whole-page rewrite)
    // ------------------------------------------------------------------
    private static int ufFind(int[] parent, int x) {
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

    private static void ufUnion(int[] parent, int[] weight, int a, int b) {
        int ra = ufFind(parent, a);
        int rb = ufFind(parent, b);
        if (ra == rb) {
            return;
        }
        if (weight[ra] < weight[rb]) {
            int t = ra;
            ra = rb;
            rb = t;
        }
        parent[rb] = ra;
        weight[ra] += weight[rb];
    }

    /**
     * A+ incremental ownership update. Adding A cells can only merge local components, never split
     * one, so for each page that gained cells we run a small union-find over "existing page blocks
     * + new cells" using only the new cells' 6-neighbours:
     * <ul>
     *   <li>a component with no old block creates one new block for its new cells;</li>
     *   <li>a component with one old block appends the new cells to it (old cells untouched);</li>
     *   <li>a component bridging several old blocks keeps the largest one as survivor, appends the
     *       new cells and all cells of the absorbed blocks, and rewrites only the absorbed blocks'
     *       cell tags/indexes (union-by-size; no whole-page rescan/rewrite).</li>
     * </ul>
     * {@code blockOwner}, per-group block lists and {@code gSize} are already final: A+ contact
     * merges (mergeGroups) ran before this call. Adjacency is only marked dirty for the page and
     * its face neighbours and rebuilt lazily by the next flood. Caller frees the transient flat
     * temp blocks after this returns.
     */
    private void incrementalPageAdd(LongList plus, BatchResult result) {
        int pn = plus.size();
        if (pn == 0) {
            return;
        }
        Map<Integer, LongList> byPage = new HashMap<>();
        LongList pages = new LongList(Math.max(8, pn / 8 + 4));
        LongSet seenPages = new LongSet(Math.max(16, pn / 4 + 8));
        for (int i = 0; i < pn; i++) {
            long p = plus.get(i);
            int page = a.pageOf(p);
            LongList fl = byPage.get(page);
            if (fl == null) {
                fl = new LongList(8);
                byPage.put(page, fl);
            }
            fl.add(p);
            if (seenPages.add(page)) {
                pages.add(page);
            }
        }
        int np = pages.size();
        // block id -> local node index for the page currently being processed (-1 elsewhere).
        int[] blockToNode = new int[Math.max(16, blockNextId)];
        Arrays.fill(blockToNode, -1);
        int[] parent = new int[16];
        int[] weight = new int[16];
        int[] nextOld = new int[16];
        int[] nextNew = new int[16];
        int[] headOld = new int[16];
        int[] headNew = new int[16];
        int[] rootOf = new int[16];
        // Position -> new-cell node. Keys are unique across pages, so one map serves the batch.
        LongLongMap newMap = new LongLongMap(Math.max(8, pn * 2 + 4));
        long rewritten = 0;
        for (int pi = 0; pi < np; pi++) {
            int page = (int) pages.get(pi);
            LongList fresh = byPage.get(page);
            int n = fresh.size();
            PageBlocks pb = pageBlocks[page];
            int k = pb == null ? 0 : pb.blockIds.length;
            int nodes = k + n;
            if (parent.length < nodes) {
                int cap = Math.max(nodes, parent.length * 2);
                parent = new int[cap];
                weight = new int[cap];
                nextOld = new int[cap];
                nextNew = new int[cap];
                headOld = new int[cap];
                headNew = new int[cap];
                rootOf = new int[cap];
            }
            Arrays.fill(headOld, 0, nodes, -1);
            Arrays.fill(headNew, 0, nodes, -1);
            for (int c = 0; c < k; c++) {
                int b = pb.blockIds[c];
                parent[c] = c;
                weight[c] = blockCells[b].size();
                blockToNode[b] = c;
            }
            for (int i = 0; i < n; i++) {
                int node = k + i;
                parent[node] = node;
                weight[node] = 1;
            }
            // Position -> new-cell node for this page (new cells' AIndex tags are still temp tags).
            for (int i = 0; i < n; i++) {
                newMap.put(fresh.get(i), k + i);
            }
            for (int i = 0; i < n; i++) {
                long p = fresh.get(i);
                int ni = k + i;
                for (int d = 0; d < 6; d++) {
                    long q = neighbor(p, d);
                    if (q < 0 || a.pageOf(q) != page) {
                        continue; // cross-page contacts are adjacency edges, not page-local unions
                    }
                    long v = a.get(q, MISSING);
                    if (v == MISSING) {
                        continue;
                    }
                    int qb = tagOf(v);
                    int qnode = (qb >= 0 && qb < blockToNode.length) ? blockToNode[qb] : -1;
                    if (qnode >= 0) {
                        ufUnion(parent, weight, ni, qnode);
                    } else {
                        long nn = newMap.get(q, Long.MIN_VALUE);
                        if (nn != Long.MIN_VALUE) {
                            ufUnion(parent, weight, ni, (int) nn);
                        }
                    }
                }
            }
            // Group nodes by DSU root with intrusive linked lists (O(nodes), no per-root scans).
            for (int c = 0; c < k; c++) {
                int r = ufFind(parent, c);
                rootOf[c] = r;
                nextOld[c] = headOld[r];
                headOld[r] = c;
            }
            for (int i = 0; i < n; i++) {
                int node = k + i;
                int r = ufFind(parent, node);
                rootOf[node] = r;
                nextNew[i] = headNew[r];
                headNew[r] = i;
            }
            LongList newBlockIds = null;
            LongList absorbedIds = null;
            for (int r = 0; r < nodes; r++) {
                int ho = headOld[r];
                int hn = headNew[r];
                if ((ho < 0 && hn < 0) || rootOf[r] != r) {
                    continue;
                }
                int survivorNode = -1;
                int survivorSize = -1;
                int owner = -1;
                for (int c = ho; c >= 0; c = nextOld[c]) {
                    int b = pb.blockIds[c];
                    int bsize = blockCells[b].size();
                    if (bsize > survivorSize
                            || (bsize == survivorSize && (survivorNode < 0 || b < pb.blockIds[survivorNode]))) {
                        survivorSize = bsize;
                        survivorNode = c;
                    }
                    int bo = blockOwner[b];
                    if (owner < 0) {
                        owner = bo;
                    } else if (owner != bo) {
                        throw new IllegalStateException("A+ local component mixes group owners in page " + page);
                    }
                }
                if (hn >= 0) {
                    int no = aGroup(fresh.get(hn));
                    if (owner < 0) {
                        owner = no;
                    } else if (owner != no) {
                        throw new IllegalStateException("A+ new cells owner mismatch in page " + page);
                    }
                }
                if (owner < 0) {
                    throw new IllegalStateException("A+ component without owner in page " + page);
                }
                if (survivorNode < 0) {
                    // All-new component: allocate one page-local block for its new cells.
                    int cnt = 0;
                    for (int i = hn; i >= 0; i = nextNew[i]) {
                        cnt++;
                    }
                    long[] cells = new long[cnt];
                    int j = 0;
                    for (int i = hn; i >= 0; i = nextNew[i]) {
                        cells[j++] = fresh.get(i);
                    }
                    int b = newBlock(page, owner, cells, cnt);
                    if (newBlockIds == null) {
                        newBlockIds = new LongList(4);
                    }
                    newBlockIds.add(b);
                    for (int t = 0; t < cnt; t++) {
                        a.put(cells[t], encode(b, t));
                    }
                    rewritten += cnt;
                } else {
                    // Keep the largest old block; absorb the other old blocks (rewrite their cells
                    // only) and append the new cells. Old cells of the survivor are untouched.
                    int sb = pb.blockIds[survivorNode];
                    LongList sCells = blockCells[sb];
                    int absorbedOpen = 0;
                    int absorbedUnknown = 0;
                    for (int c = ho; c >= 0; c = nextOld[c]) {
                        if (c == survivorNode) {
                            continue;
                        }
                        int b = pb.blockIds[c];
                        LongList m = blockCells[b];
                        int start = sCells.size();
                        long[] mraw = m.raw();
                        int mn = m.size();
                        sCells.addAll(m);
                        for (int j = 0; j < mn; j++) {
                            a.put(mraw[j], encode(sb, start + j));
                        }
                        rewritten += mn;
                        absorbedOpen += blockOpenKnown[b];
                        absorbedUnknown += blockUnknown[b];
                        freeBlock(b);
                        // The freed id may be reused by a new block later in this same page; keep
                        // it out of blockToNode and out of the surviving-old-ids filter.
                        blockToNode[b] = -1;
                        if (absorbedIds == null) {
                            absorbedIds = new LongList(4);
                        }
                        absorbedIds.add(b);
                    }
                    int appended = 0;
                    for (int i = hn; i >= 0; i = nextNew[i]) {
                        long p = fresh.get(i);
                        int idx = sCells.size();
                        sCells.add(p);
                        a.put(p, encode(sb, idx));
                        rewritten++;
                        appended++;
                    }
                    if (absorbedOpen != 0 || absorbedUnknown != 0 || appended != 0) {
                        blockOpenKnown[sb] += absorbedOpen;
                        blockUnknown[sb] += absorbedUnknown + appended;
                    }
                }
            }
            if (absorbedIds == null && newBlockIds == null) {
                // Pure append: the page's block ids are unchanged; just bump the cell count.
                pb.aCount += n;
            } else {
                // Rebuild this page's block id list: surviving old blocks (absorbed ones were
                // freed) followed by freshly created all-new blocks. Order is not significant.
                LongList ids = new LongList(k + (newBlockIds == null ? 0 : newBlockIds.size()));
                for (int c = 0; c < k; c++) {
                    int b = pb.blockIds[c];
                    if (blockCells[b] != null && (absorbedIds == null || absorbedIds.indexOf(b) < 0)) {
                        ids.add(b);
                    }
                }
                if (newBlockIds != null) {
                    for (int i = 0; i < newBlockIds.size(); i++) {
                        ids.add(newBlockIds.get(i));
                    }
                }
                int[] idArr = new int[ids.size()];
                for (int i = 0; i < idArr.length; i++) {
                    idArr[i] = (int) ids.get(i);
                }
                pageBlocks[page] = new PageBlocks(idArr, (pb == null ? 0 : pb.aCount) + n);
            }
            for (int c = 0; c < k; c++) {
                blockToNode[pb.blockIds[c]] = -1;
            }
            markAdjDirtyAround(page);
        }
        result.ownerPagesReblocked += np;
        result.ownerCellsReblocked += rewritten;
    }

    /**
     * Full re-partition used by baseline rebuild and archive import. AIndex values must still
     * carry raw group tags in their high 32 bits ({@code encode(groupId, memberIndex)}); they are
     * rewritten to block ids here. All block lists, page partitions and adjacency lists are
     * rebuilt; group block heads/tails are reset while gSize / group liveness are kept.
     */
    private void reblockAllPagesFromRawGroups() {
        resetOwnershipTables();
        LongList pages = new LongList(64);
        for (int page = 0; page < pagesTotal; page++) {
            if (a.pageCount(page) > 0) {
                pages.add(page);
            }
        }
        int np = pages.size();
        if (np == 0) {
            return;
        }
        long[] raw = pages.raw();
        int[][] newCells = new int[np][];
        int[][] newOffsets = new int[np][];
        int[][] newOwners = new int[np][];
        int[] compCounts = new int[np];
        for (int pi = 0; pi < np; pi++) {
            int page = (int) raw[pi];
            int k = computePagePartition(page);
            compCounts[pi] = k;
            if (k == 0) {
                continue;
            }
            int total = reblockOffsets[k];
            int[] cells = Arrays.copyOf(reblockCells, total);
            int[] offs = Arrays.copyOf(reblockOffsets, k + 1);
            int[] owners = new int[k];
            for (int c = 0; c < k; c++) {
                long p = packLocal(page, cells[offs[c]]);
                long v = a.get(p, MISSING);
                if (v == MISSING) {
                    throw new IllegalStateException("missing A cell " + p + " during ownership rebuild");
                }
                int g = tagOf(v);
                if (g < 0 || g >= gSize.length || gSize[g] <= 0) {
                    throw new IllegalStateException("raw group tag " + g + " invalid during ownership rebuild");
                }
                owners[c] = g;
            }
            newCells[pi] = cells;
            newOffsets[pi] = offs;
            newOwners[pi] = owners;
        }
        for (int pi = 0; pi < np; pi++) {
            int page = (int) raw[pi];
            int k = compCounts[pi];
            if (k == 0) {
                continue;
            }
            int[] cells = newCells[pi];
            int[] offs = newOffsets[pi];
            int[] owners = newOwners[pi];
            int[] blockIds = new int[k];
            int total = offs[k];
            for (int c = 0; c < k; c++) {
                int from = offs[c];
                int to = offs[c + 1];
                long[] global = new long[to - from];
                for (int j = from; j < to; j++) {
                    global[j - from] = packLocal(page, cells[j]);
                }
                int b = newBlock(page, owners[c], global, global.length);
                blockIds[c] = b;
                for (int j = 0; j < global.length; j++) {
                    a.put(global[j], encode(b, j));
                }
            }
            pageBlocks[page] = new PageBlocks(blockIds, total);
            rebuildBlockCounters(page);
        }
        // Adjacency is built lazily per page (only pages a flood actually expands). Baseline
        // rebuild / archive import therefore do not pay an O(A) adjacency pass up front.
        for (int page = 0; page < pagesTotal; page++) {
            if (pageBlocks[page] != null) {
                markAdjDirty(page);
            }
        }
    }

    /** Clears all block/page-ownership state (group gSize / liveness are left to the caller). */
    private void resetOwnershipTables() {
        for (int b = 0; b < blockNextId; b++) {
            blockOwner[b] = -1;
            blockPage[b] = -1;
            blockCells[b] = null;
            blockAdj[b] = null;
            blockOpenKnown[b] = 0;
            blockUnknown[b] = 0;
            blockPrev[b] = -1;
            blockNext[b] = -1;
        }
        blockNextId = 0;
        freeBlockCount = 0;
        liveBlockCount = 0;
        Arrays.fill(pageBlocks, null);
        Arrays.fill(pageAdjDirty, false);
        dirtyAdjList.clear();
        dirtyAdjPages = 0;
        Arrays.fill(gBlockHead, -1);
        Arrays.fill(gBlockTail, -1);
    }

    /** Rebuilds one page's adjacency list lazily if it is dirty (called when a block is expanded). */
    private void ensurePageAdjacency(int page) {
        if (page < 0 || !pageAdjDirty[page]) {
            return;
        }
        pageAdjDirty[page] = false;
        dirtyAdjPages--;
        if (dirtyAdjPages == 0) {
            dirtyAdjList.clear();
        }
        rebuildPageAdjacency(page);
    }

    /**
     * Rebuilds the outgoing cross-page adjacency list of every block of one page from the current
     * AIndex values. Only face-neighbour pages are considered. Called for dirty pages only.
     */
    private void rebuildPageAdjacency(int page) {
        PageBlocks pb = pageBlocks[page];
        if (pb == null) {
            return;
        }
        int[] ids = pb.blockIds;
        int k = ids.length;
        for (int c = 0; c < k; c++) {
            blockAdj[ids[c]] = null;
        }
        LongSet edges = new LongSet(64);
        for (int c = 0; c < k; c++) {
            LongList cells = blockCells[ids[c]];
            long[] raw = cells.raw();
            int n = cells.size();
            for (int i = 0; i < n; i++) {
                long p = raw[i];
                int li = AIndex.localOf(p);
                if ((li & 15) == 15) {
                    addAdjEdge(edges, c, p, 0);
                }
                if ((li & 15) == 0) {
                    addAdjEdge(edges, c, p, 1);
                }
                if (((li >>> 8) & 15) == 15) {
                    addAdjEdge(edges, c, p, 2);
                }
                if (((li >>> 8) & 15) == 0) {
                    addAdjEdge(edges, c, p, 3);
                }
                if (((li >>> 4) & 15) == 15) {
                    addAdjEdge(edges, c, p, 4);
                }
                if (((li >>> 4) & 15) == 0) {
                    addAdjEdge(edges, c, p, 5);
                }
            }
        }
        if (edges.size() == 0) {
            return;
        }
        int[] counts = new int[k];
        edges.forEach(code -> {
            counts[(int) (code >>> 32)]++;
            return true;
        });
        int[][] tmp = new int[k][];
        for (int c = 0; c < k; c++) {
            tmp[c] = counts[c] == 0 ? null : new int[counts[c]];
        }
        int[] cur = new int[k];
        edges.forEach(code -> {
            int c = (int) (code >>> 32);
            tmp[c][cur[c]++] = (int) code;
            return true;
        });
        for (int c = 0; c < k; c++) {
            blockAdj[ids[c]] = tmp[c];
        }
    }

    private void addAdjEdge(LongSet edges, int comp, long p, int dir) {
        long n = neighbor(p, dir);
        if (n < 0) {
            return;
        }
        long v = a.get(n, MISSING);
        if (v == MISSING) {
            return;
        }
        int bq = tagOf(v);
        if (bq < 0 || bq >= blockNextId || blockOwner[bq] < 0 || blockPage[bq] < 0) {
            return;
        }
        edges.add(((long) comp << 32) | (bq & 0xFFFFFFFFL));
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
            int g = ownerOfValue(v);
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
        return map.contains(p) && a.containsKey(p);
    }

    public synchronized boolean isA(int x, int y, int z) {
        return map.contains(x, y, z) && a.containsKey(BinaryStarMap.pack(x, y, z));
    }

    /** @return group id, or -1 if p is out of domain or not an A cell. */
    public synchronized int groupOf(long p) {
        if (!map.contains(p)) {
            return -1;
        }
        return ownerOfValue(a.get(p, MISSING));
    }

    public synchronized int groupOf(int x, int y, int z) {
        if (!map.contains(x, y, z)) {
            return -1;
        }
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
        LongList out = new LongList(gSize[g]);
        for (int b = gBlockHead[g]; b >= 0; b = blockNext[b]) {
            LongList m = blockCells[b];
            long[] raw = m.raw();
            for (int i = 0, n = m.size(); i < n; i++) {
                out.add(raw[i]);
            }
        }
        return out.toArray();
    }

    /**
     * A stable representative cell of a live group: the first position in its first block, or -1
     * for a dead group. This replaces the 1.0 tree root only as a convenience for display/API;
     * it carries no structural meaning and may change after splits/merges.
     */
    public synchronized long firstCellOf(int g) {
        if (!live(g)) {
            return -1L;
        }
        int b = gBlockHead[g];
        if (b < 0) {
            return -1L;
        }
        return blockCells[b].get(0);
    }

    /** Visits every A cell of a group. The visitor must not modify the engine. */
    public synchronized boolean forEachMember(int g, java.util.function.LongPredicate visitor) {
        if (!live(g)) {
            return true;
        }
        for (int b = gBlockHead[g]; b >= 0; b = blockNext[b]) {
            LongList m = blockCells[b];
            long[] raw = m.raw();
            for (int i = 0, n = m.size(); i < n; i++) {
                if (!visitor.test(raw[i])) {
                    return false;
                }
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
        // Fast layer: any block with a known positive c(p) proves OPEN without touching cells.
        for (int blk = gBlockHead[g]; blk >= 0; blk = blockNext[blk]) {
            if (blockOpenKnown[blk] > 0) {
                openFlag[g] = true;
                openValid[g] = true;
                return true;
            }
        }
        // Slow layer: only blocks containing unknown c(p) cells need cell inspection. Blocks
        // whose c(p) cells are all known zero are skipped wholesale. Dense pages cache newly
        // computed contributions and shrink blockUnknown; sparse pages have no c(p) cache, so
        // their cells are recomputed here (they are bounded by the dense-promotion threshold).
        for (int blk = gBlockHead[g]; blk >= 0; blk = blockNext[blk]) {
            if (blockUnknown[blk] == 0) {
                continue;
            }
            int page = blockPage[blk];
            boolean cached = page >= 0 && a.hasContribCache(page);
            LongList m = blockCells[blk];
            long[] raw = m.raw();
            for (int i = 0, n = m.size(); i < n; i++) {
                long p = raw[i];
                int c = a.getContrib(p);
                if (c < 0) {
                    c = contribution(p);
                    if (cached) {
                        a.setContrib(p, c);
                        blockUnknown[blk]--;
                        if (c > 0) {
                            blockOpenKnown[blk]++;
                        }
                    }
                }
                if (c > 0) {
                    openFlag[g] = true;
                    openValid[g] = true;
                    return true;
                }
            }
        }
        openFlag[g] = false;
        openValid[g] = true;
        return false;
    }

    /**
     * Sufficient O(1) condition for a single barrier-to-air edit (A+) to leave the surrounding
     * group(s) SEALED: all six neighbours are in-domain and are either barriers or A cells of
     * groups whose verdict cache currently holds SEALED. At least one A neighbour is required so
     * the edit is a group append/merge (not an isolated new pocket). Under this condition the
     * removed barrier becomes star-closed, no old A cell loses star-closure, and no passable
     * boundary is created; merging only sealed groups stays sealed.
     */
    private boolean preservesSealedOnBreak(long v) {
        boolean anyA = false;
        for (int d = 0; d < 6; d++) {
            long q = neighbor(v, d);
            if (q < 0) {
                return false;
            }
            if (map.isBarrier(q)) {
                continue;
            }
            long av = a.get(q, MISSING);
            if (av == MISSING) {
                return false; // passable non-A (open boundary / open vacuum)
            }
            int g = ownerOfValue(av);
            if (g < 0 || !live(g) || !openValid[g] || openFlag[g]) {
                return false;
            }
            anyA = true;
        }
        return anyA;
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
        // Boundary cells are typically a few percent of a large room; sizing the hash from |G|*2
        // wasted tens of MB and made toArray() scan millions of empty slots.
        int expected = Math.max(64, Math.min(gSize[g] / 6 + 64, 1 << 19));
        LongSet out = new LongSet(expected);
        int sx = map.sizeX(), sy = map.sizeY(), sz = map.sizeZ();
        for (int blk = gBlockHead[g]; blk >= 0; blk = blockNext[blk]) {
            LongList m = blockCells[blk];
            long[] raw = m.raw();
            for (int i = 0, n = m.size(); i < n; i++) {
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
        if (!map.contains(p)) {
            return new int[0];
        }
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
        resetOwnershipTables();
        for (int g = 0; g < gSize.length; g++) {
            gSize[g] = 0;
            openValid[g] = false;
            openFlag[g] = false;
        }
        freeCount = 0;
        nextGroupId = 0;
        activeGroups = 0;
        // Zero-result baselines: no passable cell (solid rock) or no barrier at all (void) can
        // contain a star-closed A cell. This avoids an O(volume) line scan for 1024^3 solid maps.
        if (map.passableCount() == 0 || map.barrierCount() == 0) {
            revision++;
            return;
        }
        if (map.passableCount() <= SPARSE_REBUILD_LIMIT) {
            // Sparse passable cells: enumerate only passable page bits instead of scanning the
            // whole X-line interval (which is 0..sizeX-1 on every line of a default-barrier map).
            rebuildIndexFromPassablePages();
            reblockAllPagesFromRawGroups();
            revision++;
            return;
        }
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
        // The BFS above wrote raw (group, index) values. Partition every page into local
        // components (blocks) and rewrite the values to (block, indexInBlock).
        reblockAllPagesFromRawGroups();
        revision++;
    }

    /** Candidate enumeration for sparse passable maps: visit only set bits of non-barrier pages. */
    private void rebuildIndexFromPassablePages() {
        int pagesX = map.pagesX();
        int pagesZ = map.pagesZ();
        int pagesTotal = map.pagesTotal();
        for (int pi = 0; pi < pagesTotal; pi++) {
            byte state = map.pageStateAt(pi);
            if (state == BinaryStarMap.ALL_BARRIER) {
                continue;
            }
            int bx = (pi % pagesX) << 4;
            int rest = pi / pagesX;
            int bz = (rest % pagesZ) << 4;
            int by = (rest / pagesZ) << 4;
            if (state == BinaryStarMap.ALL_PASSABLE) {
                for (int li = 0; li < 4096; li++) {
                    tryBuildComponentAt(bx + (li & 15), by + ((li >>> 8) & 15), bz + ((li >>> 4) & 15));
                }
            } else {
                long[] words = map.mixedWordsReadOnly(pi);
                if (words == null) {
                    continue;
                }
                for (int wi = 0; wi < 64; wi++) {
                    long word = words[wi];
                    while (word != 0L) {
                        int bit = Long.numberOfTrailingZeros(word);
                        int li = (wi << 6) | bit;
                        tryBuildComponentAt(bx + (li & 15), by + ((li >>> 8) & 15), bz + ((li >>> 4) & 15));
                        word &= word - 1L;
                    }
                }
            }
        }
    }

    private void tryBuildComponentAt(int x, int y, int z) {
        long p = BinaryStarMap.pack(x, y, z);
        if (a.containsKey(p) || !map.isStarClosed(p)) {
            return;
        }
        buildComponent(p);
    }

    // ------------------------------------------------------------------
    // Fast (cold-load) self-contained snapshot
    // ------------------------------------------------------------------

    private static final class FastHeader {
        FastSnapshot.Meta meta;
        int pagesX, pagesY, pagesZ, pagesTotal;
        int pageSectionCount;
    }

    private static void writeFastString(DataOutputStream out, String s) throws IOException {
        byte[] b = (s == null ? "" : s).getBytes(StandardCharsets.UTF_8);
        if (b.length > (1 << 20)) {
            throw new IOException("fast snapshot string too long: " + b.length);
        }
        out.writeInt(b.length);
        out.write(b);
    }

    private static String readFastString(ByteBuffer bb) {
        int len = bb.getInt();
        if (len < 0 || len > (1 << 20) || len > bb.remaining()) {
            throw new IllegalArgumentException("invalid fast snapshot string length " + len);
        }
        byte[] b = new byte[len];
        bb.get(b);
        return new String(b, StandardCharsets.UTF_8);
    }

    private static byte[] fastHeaderBytes(FastSnapshot.Meta meta, BinaryStarMap map,
                                          int mixedCount, int pageSectionCount) throws IOException {
        ByteArrayOutputStream bos = new ByteArrayOutputStream(512);
        DataOutputStream out = new DataOutputStream(bos);
        out.write(FastSnapshot.MAGIC);
        out.writeInt(FastSnapshot.VERSION);
        out.writeInt(map.sizeX());
        out.writeInt(map.sizeY());
        out.writeInt(map.sizeZ());
        out.writeInt(map.pagesX());
        out.writeInt(map.pagesY());
        out.writeInt(map.pagesZ());
        out.writeInt(map.pagesTotal());
        out.writeLong(meta.revision);
        out.writeLong(meta.epoch);
        out.writeInt(meta.originX);
        out.writeInt(meta.originY);
        out.writeInt(meta.originZ);
        out.writeLong(meta.aCount);
        out.writeInt(meta.groupCount);
        out.writeInt(meta.blockCount);
        out.writeInt(pageSectionCount);
        writeFastString(out, meta.world);
        writeFastString(out, meta.policy);
        writeFastString(out, meta.island);
        out.flush();
        return bos.toByteArray();
    }

    private static FastHeader readFastHeader(ByteBuffer bb) {
        byte[] magic = new byte[FastSnapshot.MAGIC.length];
        bb.get(magic);
        if (!Arrays.equals(magic, FastSnapshot.MAGIC)) {
            throw new IllegalArgumentException("not a fast snapshot (bad magic)");
        }
        int version = bb.getInt();
        if (version != FastSnapshot.VERSION) {
            throw new IllegalArgumentException("unsupported fast snapshot version " + version);
        }
        FastHeader h = new FastHeader();
        FastSnapshot.Meta m = new FastSnapshot.Meta();
        m.sizeX = bb.getInt();
        m.sizeY = bb.getInt();
        m.sizeZ = bb.getInt();
        h.pagesX = bb.getInt();
        h.pagesY = bb.getInt();
        h.pagesZ = bb.getInt();
        h.pagesTotal = bb.getInt();
        m.revision = bb.getLong();
        m.epoch = bb.getLong();
        m.originX = bb.getInt();
        m.originY = bb.getInt();
        m.originZ = bb.getInt();
        m.aCount = bb.getLong();
        m.groupCount = bb.getInt();
        m.blockCount = bb.getInt();
        h.pageSectionCount = bb.getInt();
        m.world = readFastString(bb);
        m.policy = readFastString(bb);
        m.island = readFastString(bb);
        if (m.sizeX < 16 || m.sizeY < 16 || m.sizeZ < 16 || m.sizeX > 1024 || m.sizeY > 1024
                || m.sizeZ > 1024 || h.pagesX * 16 != m.sizeX || h.pagesY * 16 != m.sizeY
                || h.pagesZ * 16 != m.sizeZ || h.pagesTotal != h.pagesX * h.pagesY * h.pagesZ
                || h.pagesTotal <= 0 || m.aCount < 0 || m.groupCount < 0 || m.blockCount < 0
                || h.pageSectionCount < 0 || h.pageSectionCount > h.pagesTotal) {
            throw new IllegalArgumentException("invalid fast snapshot header");
        }
        h.meta = m;
        return h;
    }

    /** Reads only the metadata header of a fast snapshot (for host validation before a full load). */
    public static FastSnapshot.Meta readFastSnapshotMeta(Path source) throws IOException {
        try (java.io.InputStream in = FastSnapshot.open(source)) {
            byte[] head = in.readNBytes(1 << 20);
            FastHeader h = readFastHeader(ByteBuffer.wrap(head));
            return h.meta;
        } catch (RuntimeException ex) {
            throw new IOException("invalid fast snapshot metadata: " + ex.getMessage(), ex);
        }
    }

    /**
     * Writes a self-contained fast snapshot atomically (temp + rename). The call is made while the
     * runtime worker is paused; the engine is not mutated and remains usable after it returns.
     */
    public synchronized void exportFastSnapshot(Path target, FastSnapshot.Meta provided) throws IOException {
        if (provided == null) {
            throw new IllegalArgumentException("meta");
        }
        if (provided.sizeX != map.sizeX() || provided.sizeY != map.sizeY() || provided.sizeZ != map.sizeZ()) {
            throw new IllegalArgumentException("snapshot metadata domain does not match engine map");
        }
        int[] groupMap = new int[Math.max(1, nextGroupId)];
        Arrays.fill(groupMap, -1);
        int gcount = 0;
        for (int g = 0; g < nextGroupId; g++) {
            if (gSize[g] > 0) {
                groupMap[g] = gcount++;
            }
        }
        int mixedCount = 0;
        for (int p = 0; p < pagesTotal; p++) {
            if (map.pageStateAt(p) == BinaryStarMap.MIXED) {
                mixedCount++;
            }
        }
        int pageSectionCount = 0;
        long blockCount = 0;
        long summaryShorts = 2L * ((long) map.sizeY() * map.sizeZ() + (long) map.sizeX() * map.sizeZ()
                + (long) map.sizeX() * map.sizeY());
        long bodySize = (long) pagesTotal + 4L + (long) mixedCount * (4L + FastSnapshot.MIXED_BYTES)
                + 2L * summaryShorts + 4L;
        for (int p = 0; p < pagesTotal; p++) {
            PageBlocks pb = pageBlocks[p];
            if (pb == null) {
                continue;
            }
            pageSectionCount++;
            bodySize += 12L;
            for (int b : pb.blockIds) {
                if (b < 0 || b >= blockNextId || blockCells[b] == null) {
                    throw new IOException("live page block " + b + " is invalid on page " + p);
                }
                int owner = blockOwner[b];
                if (owner < 0 || owner >= groupMap.length || groupMap[owner] < 0) {
                    throw new IOException("page block " + b + " has non-live owner " + owner);
                }
                blockCount++;
                bodySize += 8L + 2L * blockCells[b].size();
            }
        }
        if (blockCount > Integer.MAX_VALUE) {
            throw new IOException("too many blocks for fast snapshot: " + blockCount);
        }
        FastSnapshot.Meta meta = provided.copy();
        meta.groupCount = gcount;
        meta.blockCount = (int) blockCount;
        meta.aCount = a.size();
        byte[] header = fastHeaderBytes(meta, map, mixedCount, pageSectionCount);
        long total = header.length + bodySize + 8L;
        if (total > Integer.MAX_VALUE - 16) {
            throw new IOException("fast snapshot too large: " + total + " bytes");
        }
        ByteBuffer bb = ByteBuffer.allocate((int) total).order(ByteOrder.BIG_ENDIAN);
        bb.put(header);
        bb.put(map.copyPageStates());
        bb.putInt(mixedCount);
        for (int p = 0; p < pagesTotal; p++) {
            if (map.pageStateAt(p) == BinaryStarMap.MIXED) {
                long[] words = map.mixedWordsReadOnly(p);
                bb.putInt(p);
                for (int i = 0; i < FastSnapshot.MIXED_WORDS; i++) {
                    bb.putLong(words == null ? 0L : words[i]);
                }
            }
        }
        short[] summaries = map.copyLineSummaries();
        for (short s : summaries) {
            bb.putShort(s);
        }
        bb.putInt(pageSectionCount);
        for (int p = 0; p < pagesTotal; p++) {
            PageBlocks pb = pageBlocks[p];
            if (pb == null) {
                continue;
            }
            bb.putInt(p);
            bb.putInt(pb.aCount);
            bb.putInt(pb.blockIds.length);
            for (int b : pb.blockIds) {
                LongList cells = blockCells[b];
                bb.putInt(groupMap[blockOwner[b]]);
                bb.putInt(cells.size());
                long[] raw = cells.raw();
                for (int i = 0, n = cells.size(); i < n; i++) {
                    bb.putShort((short) AIndex.localOf(raw[i]));
                }
            }
        }
        int bodyLimit = bb.position();
        CRC32C crc = new CRC32C();
        crc.update(bb.array(), 0, bodyLimit);
        bb.putLong(crc.getValue());
        int outLen = bb.position();
        Path abs = target.toAbsolutePath();
        if (abs.getParent() != null) {
            Files.createDirectories(abs.getParent());
        }
        Path tmp = abs.resolveSibling(abs.getFileName().toString() + ".tmp");
        try (OutputStream os = Files.newOutputStream(tmp)) {
            os.write(bb.array(), 0, outLen);
        }
        try {
            Files.move(tmp, abs, StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE);
        } catch (java.nio.file.AtomicMoveNotSupportedException ex) {
            Files.move(tmp, abs, StandardCopyOption.REPLACE_EXISTING);
        }
        provided.groupCount = meta.groupCount;
        provided.blockCount = meta.blockCount;
        provided.aCount = meta.aCount;
    }

    /**
     * Loads a self-contained fast snapshot without rebuilding the A index: raw map pages are
     * installed, then the serialized page-local block partition and group ownership are written
     * directly into the engine structures. Topology and adjacency are derived lazily on demand.
     * The file CRC and structural counts are validated; on any error nothing is returned and the
     * caller can fall back to a baseline scan/rebuild.
     */
    public static FastSnapshot.Loaded readFastSnapshot(Path source) throws IOException {
        long phase0 = System.nanoTime();
        byte[] data;
        try (java.io.InputStream in = FastSnapshot.open(source)) {
            data = in.readAllBytes();
        }
        long phaseRead = System.nanoTime();
        if (data.length < FastSnapshot.MAGIC.length + 4 + 8) {
            throw new IOException("fast snapshot too short");
        }
        CRC32C crc = new CRC32C();
        crc.update(data, 0, data.length - 8);
        long expectedCrc = ByteBuffer.wrap(data, data.length - 8, 8).getLong();
        if (crc.getValue() != expectedCrc) {
            throw new IOException("fast snapshot CRC32C mismatch");
        }
        long phaseCrc = System.nanoTime();
        try {
            ByteBuffer bb = ByteBuffer.wrap(data, 0, data.length - 8).order(ByteOrder.BIG_ENDIAN);
            FastHeader h = readFastHeader(bb);
            FastSnapshot.Meta meta = h.meta;
            int pt = h.pagesTotal;
            byte[] states = new byte[pt];
            bb.get(states);
            int mixedCount = bb.getInt();
            if (mixedCount < 0 || mixedCount > pt) {
                throw new IllegalArgumentException("invalid mixed page count " + mixedCount);
            }
            long[][] mixed = new long[pt][];
            for (int i = 0; i < mixedCount; i++) {
                int page = bb.getInt();
                if (page < 0 || page >= pt || mixed[page] != null) {
                    throw new IllegalArgumentException("invalid/duplicate mixed page " + page);
                }
                long[] words = new long[FastSnapshot.MIXED_WORDS];
                for (int j = 0; j < FastSnapshot.MIXED_WORDS; j++) {
                    words[j] = bb.getLong();
                }
                mixed[page] = words;
            }
            int summaryShorts = 2 * ((int) meta.sizeY * meta.sizeZ + (int) meta.sizeX * meta.sizeZ
                    + (int) meta.sizeX * meta.sizeY);
            short[] summaries = new short[summaryShorts];
            for (int i = 0; i < summaryShorts; i++) {
                summaries[i] = bb.getShort();
            }
            BinaryStarMap map = new BinaryStarMap(meta.sizeX, meta.sizeY, meta.sizeZ);
            map.installPagesWithSummaries(states, mixed, summaries);
            long phaseMap = System.nanoTime();
            SealEngine e = new SealEngine(map);
            int G = meta.groupCount;
            int B = meta.blockCount;
            if (G > 0) {
                e.ensureGroupCapacity(G - 1);
                for (int g = 0; g < G; g++) {
                    e.gSize[g] = 0;
                    e.openValid[g] = false;
                    e.openFlag[g] = false;
                    e.gBlockHead[g] = -1;
                    e.gBlockTail[g] = -1;
                }
            }
            if (B > 0) {
                e.ensureBlockCapacity(B - 1);
            }
            e.nextGroupId = G;
            e.activeGroups = 0;
            e.freeCount = 0;
            e.blockNextId = 0;
            e.liveBlockCount = 0;
            int pageSections = bb.getInt();
            if (pageSections != h.pageSectionCount) {
                throw new IllegalArgumentException("page section count mismatch");
            }
            long totalCells = 0;
            short[] localBuf = new short[FastSnapshot.PAGE_CELLS];
            for (int s = 0; s < pageSections; s++) {
                int page = bb.getInt();
                int aCount = bb.getInt();
                int blockCount = bb.getInt();
                if (page < 0 || page >= pt || e.pageBlocks[page] != null || aCount < 0
                        || aCount > FastSnapshot.PAGE_CELLS || blockCount < 0) {
                    throw new IllegalArgumentException("invalid page section page=" + page + " a=" + aCount
                            + " blocks=" + blockCount);
                }
                long[] arr = aCount >= FastSnapshot.MIN_PAGE_A_FOR_DENSE ? new long[FastSnapshot.PAGE_CELLS] : null;
                if (arr != null) {
                    Arrays.fill(arr, -1L);
                }
                int pageX = (page % h.pagesX) << 4;
                int pageRest = page / h.pagesX;
                int pageZ = (pageRest % h.pagesZ) << 4;
                int pageY = (pageRest / h.pagesZ) << 4;
                int[] blockIds = new int[blockCount];
                int sum = 0;
                for (int k = 0; k < blockCount; k++) {
                    int owner = bb.getInt();
                    int cellCount = bb.getInt();
                    if (owner < 0 || owner >= G || cellCount <= 0 || sum + cellCount > aCount) {
                        throw new IllegalArgumentException("invalid block owner/count in page " + page);
                    }
                    int b = e.blockNextId++;
                    if (b >= B) {
                        throw new IllegalArgumentException("block count exceeds header");
                    }
                    e.ensureBlockCapacity(b);
                    long[] cellArr = new long[cellCount];
                    int bbPos = bb.position();
                    bb.asShortBuffer().get(localBuf, 0, cellCount);
                    bb.position(bbPos + 2 * cellCount);
                    for (int i = 0; i < cellCount; i++) {
                        int li = localBuf[i] & 0xffff;
                        if (li >= FastSnapshot.PAGE_CELLS) {
                            throw new IllegalArgumentException("invalid local index " + li + " in page " + page);
                        }
                        long p = BinaryStarMap.pack(pageX + (li & 15), pageY + ((li >>> 8) & 15),
                                pageZ + ((li >>> 4) & 15));
                        if (arr != null) {
                            if (arr[li] != -1L) {
                                throw new IllegalArgumentException("duplicate A cell " + p + " in fast snapshot");
                            }
                            arr[li] = encode(b, i);
                        } else {
                            if (e.a.containsKey(p)) {
                                throw new IllegalArgumentException("duplicate A cell " + p + " in fast snapshot");
                            }
                            e.a.put(p, encode(b, i));
                        }
                        cellArr[i] = p;
                    }
                    LongList cells = new LongList(cellArr, cellCount);
                    e.blockOwner[b] = owner;
                    e.blockPage[b] = page;
                    e.blockCells[b] = cells;
                    e.blockNext[b] = -1;
                    e.blockPrev[b] = -1;
                    e.blockAdj[b] = null;
                    e.blockOpenKnown[b] = 0;
                    e.blockUnknown[b] = cellCount;
                    int tail = e.gBlockTail[owner];
                    if (tail < 0) {
                        e.gBlockHead[owner] = b;
                        e.gBlockTail[owner] = b;
                    } else {
                        e.blockNext[tail] = b;
                        e.blockPrev[b] = tail;
                        e.gBlockTail[owner] = b;
                    }
                    e.gSize[owner] += cellCount;
                    blockIds[k] = b;
                    sum += cellCount;
                    e.liveBlockCount++;
                }
                if (sum != aCount) {
                    throw new IllegalArgumentException("page " + page + " cell sum " + sum + " != aCount " + aCount);
                }
                if (arr != null) {
                    e.a.installDensePage(page, arr, aCount);
                }
                e.pageBlocks[page] = new PageBlocks(blockIds, aCount);
                e.markAdjDirty(page);
                totalCells += aCount;
            }
            if (e.blockNextId != B || e.liveBlockCount != B) {
                throw new IllegalArgumentException("block count mismatch: read " + e.blockNextId + " expected " + B);
            }
            if (e.a.size() != meta.aCount || totalCells != meta.aCount) {
                throw new IllegalArgumentException("A count mismatch: index=" + e.a.size() + " cells=" + totalCells
                        + " expected=" + meta.aCount);
            }
            int liveGroups = 0;
            for (int g = 0; g < G; g++) {
                if (e.gSize[g] <= 0) {
                    throw new IllegalArgumentException("empty group " + g + " in fast snapshot");
                }
                liveGroups++;
            }
            if (liveGroups != G || e.activeGroups != 0) {
                // activeGroups is set below; the check above catches empty groups.
            }
            e.activeGroups = G;
            e.nextGroupId = G;
            e.revision = meta.revision;
            long phaseFill = System.nanoTime();
            FastSnapshot.lastLoadPhaseNanos = new long[]{phaseRead - phase0, phaseCrc - phaseRead,
                    phaseMap - phaseCrc, phaseFill - phaseMap, phaseFill - phase0};
            return new FastSnapshot.Loaded(e, meta);
        } catch (java.nio.BufferUnderflowException ex) {
            throw new IOException("truncated fast snapshot", ex);
        } catch (RuntimeException ex) {
            throw new IOException("invalid fast snapshot: " + ex.getMessage(), ex);
        }
    }

    private void buildComponent(long start) {
        int g = allocGroupId();
        LongList comp = new LongList(32);
        LongList queue = new LongList(64);
        comp.add(start);
        queue.add(start);
        a.put(start, encode(g, 0));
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
                        a.put(n, encode(g, comp.size()));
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
                        a.put(n, encode(g, comp.size()));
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
                    a.put(n, encode(g, comp.size()));
                    comp.add(n);
                    queue.add(n);
                }
            }
            a.setContrib(p, openForP);
            totalOpen += openForP;
        }
        openFlag[g] = totalOpen > 0;
        openValid[g] = true;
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
        /** Single-A- group removals proven non-splitting by the 26-neighbour witness. */
        public int fastNegated;
        /** Single-A- group removals where the witness was inconclusive and the exact path ran. */
        public int fastNegationMisses;
        /** Single-A+ (barrier removed) edits whose new merged group was proven to stay SEALED. */
        public int fastBreakSealed;
        /** Single-cell block-graph splits proven two-way by the closed-side short-circuit. */
        public int twoWayShortCircuits;
        /** Multi-cell barrier-removal batches proven to merge only cached-SEALED groups. */
        public int fastBatchBreakSealed;
        /** Path B ownership metrics: pages re-partitioned / cells whose block value was rewritten. */
        public int ownerPagesReblocked;
        public long ownerCellsReblocked;
        /** Blocks whose owner changed during split/merge (the only per-split ownership work). */
        public long ownerBlockRelabels;
        /** Coarse Path B timing split (nanoseconds; 0 when the phase did not run). */
        public long ownerReblockNanos;
        public long ownerAdjacencyNanos;
        public long ownerFloodNanos;
        public long ownerWarmNanos;
        /** Whole-batch phase split: star-closure/candidate scan vs ownership mutation. */
        public long scanNanos;
        public long mutateNanos;
        public long nanos;
        public int groupsAfter;
        public int aAfter;
        public boolean fallbackUsed;
        public String fallbackReason;
    }

    /**
     * Normalizes one batch before it touches the map: last target per cell wins, then cells whose
     * final target equals the current map state are dropped. {@code toggles} therefore contains
     * distinct cells only; {@link BatchResult#actualToggles} reports these distinct real changes,
     * while {@link BatchResult#changes} keeps the input count.
     */
    private List<EngineChange> normalizeBatchChanges(List<EngineChange> changes) {
        int n = changes.size();
        if (n == 1) {
            EngineChange c = changes.get(0);
            if (c == null || !inBounds(c.x, c.y, c.z)) {
                return java.util.Collections.emptyList();
            }
            if (map.isBarrier(c.x, c.y, c.z) == c.barrier) {
                return java.util.Collections.emptyList();
            }
            List<EngineChange> one = new ArrayList<>(1);
            one.add(c);
            return one;
        }
        // Last write wins for duplicate / contradictory entries. LinkedHashMap keeps the order of
        // the last occurrence of each cell so candidate scans remain deterministic and local.
        LinkedHashMap<Long, EngineChange> finalTargets = new LinkedHashMap<>(Math.min(n * 2, 1 << 20));
        for (EngineChange c : changes) {
            if (c == null || !inBounds(c.x, c.y, c.z)) {
                continue;
            }
            long p = BinaryStarMap.pack(c.x, c.y, c.z);
            finalTargets.remove(p);
            finalTargets.put(p, c);
        }
        List<EngineChange> toggles = new ArrayList<>(finalTargets.size());
        for (EngineChange c : finalTargets.values()) {
            if (map.isBarrier(c.x, c.y, c.z) != c.barrier) {
                toggles.add(c);
            }
        }
        return toggles;
    }

    public synchronized BatchResult applyChanges(List<EngineChange> changes) {
        long t0 = System.nanoTime();
        BatchResult result = new BatchResult();
        result.changes = changes.size();
        long scanT0 = System.nanoTime();
        if (changes.isEmpty()) {
            result.nanos = System.nanoTime() - t0;
            result.groupsAfter = activeGroups;
            result.aAfter = a.size();
            return result;
        }
        List<EngineChange> toggles = normalizeBatchChanges(changes);
        result.actualToggles = toggles.size();
        if (toggles.isEmpty()) {
            result.nanos = System.nanoTime() - t0;
            result.groupsAfter = activeGroups;
            result.aAfter = a.size();
            return result;
        }
        result.changes = changes.size();

        // Single barrier-removal (A+ / "break block") verdict fast path. If every in-domain
        // neighbour is either a barrier or A of a group whose cached verdict is already SEALED,
        // turning this barrier into air cannot expose the group(s) to open vacuum: v itself is
        // forced star-closed, all old A cells keep their closure, and any merges only join sealed
        // groups. This is an O(1) sufficient condition on the six face neighbours; candidate
        // evaluation below remains authoritative and the fast path only applies when it confirms
        // plus={v}, minus=empty. Topology still goes through the normal exact A+ path.
        final long singleBreakCell;
        final boolean singleBreakCandidate;
        if (toggles.size() == 1 && !toggles.get(0).barrier) {
            singleBreakCell = BinaryStarMap.pack(toggles.get(0).x, toggles.get(0).y, toggles.get(0).z);
            singleBreakCandidate = preservesSealedOnBreak(singleBreakCell);
        } else {
            singleBreakCell = -1L;
            singleBreakCandidate = false;
        }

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

        final boolean fastBreakSingle = singleBreakCandidate && minus.isEmpty() && plus.size() == 1
                && plus.get(0) == singleBreakCell;
        // Safe A-removal shortcut: every toggle is a barrier PLACEMENT on a cell that was A before
        // the batch (minus is exactly the set of toggled A cells), no other A cell loses closure and
        // no new A cell appears. Changing A -> barrier leaves every surviving A cell's c(p)
        // unchanged (both an A neighbour and a barrier neighbour contribute 0), so only the removed
        // cells need their contribution dropped in removeA. The placementBatch guard is essential:
        // a passable toggle (barrier removal) can make a DIFFERENT old A cell lose closure; equal
        // sizes alone must never admit that case (D-01). With unique normalized toggles,
        // minus.size()==toggles.size() implies the coordinate sets are identical because placement
        // candidates can only remove A cells that were themselves toggled into barriers.
        final boolean pureARemoval = placementBatch && plus.isEmpty() && !minus.isEmpty()
                && minus.size() == toggles.size();

        // Multi-cell "break blocks" verdict fast path (pure barrier-removal batch). When every
        // toggle becomes an A cell (plus.size == toggles.size), no old A cell loses closure
        // (minus empty), and every neighbour of every new A cell is either an old barrier or A
        // of a cached-SEALED group, the whole batch only fills enclosed pockets/merges sealed
        // groups: every resulting group containing a plus cell is SEALED. This generalises the
        // single-cell six-neighbour break witness to a batch (e.g. an internal wall plane).
        boolean batchBreakCandidate = false;
        if (toggles.size() > 1 && purePassableBatch && !plus.isEmpty()
                && minus.isEmpty() && plus.size() == toggles.size()) {
            LongSet plusSet = new LongSet(plus.size() * 2 + 4);
            for (int i = 0; i < plus.size(); i++) {
                plusSet.add(plus.get(i));
            }
            boolean ok = true;
            outer:
            for (int i = 0; i < plus.size(); i++) {
                long p = plus.get(i);
                for (int d = 0; d < 6; d++) {
                    long q = neighbor(p, d);
                    if (q < 0) {
                        ok = false;
                        break outer;
                    }
                    long av = a.get(q, MISSING);
                    if (av != MISSING) {
                        int ng = ownerOfValue(av);
                        if (ng < 0 || !live(ng) || !openValid[ng] || openFlag[ng]) {
                            ok = false;
                            break outer;
                        }
                    } else if (!map.isBarrier(q) && !plusSet.contains(q)) {
                        // A passable non-A neighbour (open vacuum/cavity): the new A cell would
                        // create an open boundary. A toggled barrier that becomes A is in plusSet.
                        ok = false;
                        break outer;
                    }
                }
            }
            batchBreakCandidate = ok;
        }

        final int oldNextGroupId = nextGroupId;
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
        // Collect just those old groups using reusable generation stamps, then snapshot only them.
        // This keeps every batch O(#affected groups), independent of the historical nextGroupId
        // high-water mark (P-02).
        int aToken = ++affectedToken;
        if (aToken == 0) {
            Arrays.fill(affectedStamp, 0);
            aToken = ++affectedToken;
        }
        affectedToken = aToken;
        LongList affectedGroups = new LongList(Math.max(8, toggles.size() * 2 + 4));
        for (EngineChange c : toggles) {
            markAffectedCellFast(BinaryStarMap.pack(c.x, c.y, c.z), affectedGroups);
        }
        for (int i = 0; i < plus.size(); i++) {
            markAffectedCellFast(plus.get(i), affectedGroups);
        }
        for (int i = 0; i < minus.size(); i++) {
            markAffectedCellFast(minus.get(i), affectedGroups);
        }
        int nAffected = affectedGroups.size();
        boolean[] wasOpenValid = new boolean[nAffected];
        boolean[] wasOpenFlag = new boolean[nAffected];
        int[] oldSizeSnapshot = new int[nAffected];
        int[] minusCountByGroup = new int[nAffected];
        for (int i = 0; i < nAffected; i++) {
            int g = (int) affectedGroups.get(i);
            oldSizeSnapshot[i] = gSize[g];
            wasOpenValid[i] = openValid[g];
            wasOpenFlag[i] = openFlag[g];
        }
        for (int i = 0; i < minus.size(); i++) {
            long v = a.get(minus.get(i), MISSING);
            if (v != MISSING) {
                int og = ownerOfValue(v);
                if (og >= 0 && og < oldNextGroupId && affectedStamp[og] == affectedToken) {
                    minusCountByGroup[affectedIndex[og]]++;
                }
            }
        }
        for (int i = 0; i < nAffected; i++) {
            if (oldSizeSnapshot[i] > 0) {
                // In a barrier-placement-only batch old A only shrinks (and may split); a
                // previously cached SEALED group cannot become OPEN even if new A cells appear
                // elsewhere from the placement. Keep its verdict valid. Non-affected groups are
                // untouched as before.
                int g = (int) affectedGroups.get(i);
                if (!(placementBatch && wasOpenValid[i] && !wasOpenFlag[i])) {
                    openValid[g] = false;
                    openFlag[g] = false;
                }
                result.bDirtyGroups++;
            }
        }

        // Invalidate cached per-cell contributions only around changed A membership / map classes.
        // The three exact fast cases above preserve every surviving c(p), so only removed cells
        // need their summary entry dropped (in removeA).
        if (!(pureARemoval || fastBreakSingle || batchBreakCandidate)) {
            for (EngineChange c : toggles) {
                invalidateContribAround(BinaryStarMap.pack(c.x, c.y, c.z));
            }
            for (int i = 0; i < plus.size(); i++) {
                invalidateContribAround(plus.get(i));
            }
            for (int i = 0; i < minus.size(); i++) {
                invalidateContribAround(minus.get(i));
            }
        }

        long mutateT0 = System.nanoTime();
        result.scanNanos = mutateT0 - scanT0;
        try {
            // Deletions first (flood/split), then additions (components + A-A contact merges).
            if (!minus.isEmpty()) {
                removeA(minus, result, placementBatch);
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
        result.mutateNanos = System.nanoTime() - mutateT0;
        if (fastBreakSingle && !result.fallbackUsed) {
            int g = aGroup(singleBreakCell);
            if (g >= 0 && live(g)) {
                openValid[g] = true;
                openFlag[g] = false;
                result.fastBreakSealed++;
            }
        }
        if (batchBreakCandidate && !result.fallbackUsed) {
            LongSet done = new LongSet(16);
            for (int i = 0; i < plus.size(); i++) {
                int g = aGroup(plus.get(i));
                if (g >= 0 && live(g) && done.add(g)) {
                    openValid[g] = true;
                    openFlag[g] = false;
                    result.fastBatchBreakSealed++;
                }
            }
        }
        if (allBarrierToggles && !result.fallbackUsed) {
            // Adding barriers can never open a previously SEALED, size-preserving group.
            for (int i = 0; i < nAffected; i++) {
                if (!wasOpenValid[i] || wasOpenFlag[i]) {
                    continue;
                }
                int g = (int) affectedGroups.get(i);
                if (!live(g)) {
                    continue;
                }
                int expected = oldSizeSnapshot[i] - minusCountByGroup[i];
                if (gSize[g] == expected) {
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
        invalidateContribCell(p);
        for (int d = 0; d < 6; d++) {
            long q = neighbor(p, d);
            if (q >= 0) {
                invalidateContribCell(q);
            }
        }
    }

    /**
     * Invalidates c(p) for one page cell and moves an existing A cell's summary entry from
     * known (positive/zero) to unknown. Idempotent for already-unknown cells and harmless for
     * non-A cells; sparse pages have no per-cell cache and are left alone.
     */
    private void invalidateContribCell(long p) {
        int page = a.pageOf(p);
        if (a.hasContribCache(page)) {
            long v = a.get(p, MISSING);
            if (v != MISSING) {
                int b = tagOf(v);
                if (b >= 0 && b < blockOpenKnown.length && blockCells[b] != null) {
                    int c = a.getContrib(p);
                    if (c >= 0) {
                        if (c > 0) {
                            blockOpenKnown[b]--;
                        }
                        blockUnknown[b]++;
                    }
                }
            }
        }
        a.invalidateContrib(p);
    }

    /** Removes a detached A cell from its old block's c(p) summary before a.remove(p). */
    private void dropCellContribution(long p, int b) {
        if (b < 0 || b >= blockOpenKnown.length) {
            return;
        }
        int page = a.pageOf(p);
        if (a.hasContribCache(page)) {
            int c = a.getContrib(p);
            if (c < 0) {
                blockUnknown[b]--;
            } else if (c > 0) {
                blockOpenKnown[b]--;
            }
        } else {
            blockUnknown[b]--;
        }
    }

    private void markAffectedCellFast(long p, LongList affectedGroups) {
        markOldGroupFast(p, affectedGroups);
        for (int d = 0; d < 6; d++) {
            long q = neighbor(p, d);
            if (q >= 0) {
                markOldGroupFast(q, affectedGroups);
            }
        }
    }

    private void markOldGroupFast(long q, LongList affectedGroups) {
        long v = a.get(q, MISSING);
        if (v == MISSING) {
            return;
        }
        int g = ownerOfValue(v);
        if (g >= 0 && g < nextGroupId && affectedStamp[g] != affectedToken) {
            affectedStamp[g] = affectedToken;
            affectedIndex[g] = affectedGroups.size();
            affectedGroups.add(g);
        }
    }

    // ------------------------------------------------------------------
    // deletion: detach removed cells, re-partition their pages, split at block level
    // ------------------------------------------------------------------
    private static final class PendingRemoval {
        final int g;
        /** Packed positions of the removed cells of group g (used as component-graph seeds). */
        final LongList removed;

        PendingRemoval(int g, LongList removed) {
            this.g = g;
            this.removed = removed;
        }
    }

    private void removeA(LongList minus, BatchResult result, boolean placementBatch) {
        // Group removed cells by old group. AIndex / blocks are still in the old state.
        Map<Integer, LongList> byGroup = new HashMap<>();
        LongSet touched = new LongSet(Math.max(16, minus.size() * 2));
        for (int i = 0; i < minus.size(); i++) {
            long p = minus.get(i);
            long v = a.get(p, MISSING);
            if (v == MISSING) {
                continue;
            }
            int b = tagOf(v);
            if (b < 0 || b >= blockNextId || blockOwner[b] < 0) {
                throw new IllegalStateException("removed A cell " + p + " has no live block " + b);
            }
            int g = blockOwner[b];
            int idx = indexOf(v);
            LongList cells = blockCells[b];
            if (cells == null || idx < 0 || idx >= cells.size() || cells.get(idx) != p) {
                throw new IllegalStateException("block index mismatch while detaching " + p
                        + " block=" + b + " idx=" + idx);
            }
            // O(1) swap-remove from the block's cell list; update the moved survivor's block index.
            int last = cells.size() - 1;
            long moved = cells.get(last);
            cells.removeSwap(idx);
            dropCellContribution(p, b);
            a.remove(p);
            if (moved != p) {
                a.put(moved, encode(b, idx));
            }
            gSize[g]--;
            byGroup.computeIfAbsent(g, k -> new LongList()).add(p);
            touched.add(a.pageOf(p));
        }
        if (byGroup.isEmpty()) {
            return;
        }
        // Fast negation is decided per single-A- group BEFORE any page is re-partitioned. The
        // 26-neighbour witness is evaluated on the post-removal A state; block owners are still the
        // old ones (no reblock has run), so the shell probe resolves group membership as usual.
        // A proven-non-split single removal needs neither the split flood nor a page re-partition:
        // its old block stays one local component (see fastNegates) with one cell fewer, so only
        // the block list/index, gSize, PageBlocks.aCount and adjacency validity change.
        List<PendingRemoval> pending = new ArrayList<>(byGroup.size());
        List<Integer> emptyGroups = new ArrayList<>();
        LongSet normalTouched = new LongSet(Math.max(16, touched.size() * 2));
        LongList fastRemoved = new LongList();
        for (Map.Entry<Integer, LongList> e : byGroup.entrySet()) {
            int g = e.getKey();
            LongList removed = e.getValue();
            if (gSize[g] == 0) {
                emptyGroups.add(g);
                for (int i = 0; i < removed.size(); i++) {
                    normalTouched.add(a.pageOf(removed.get(i)));
                }
                continue;
            }
            if (fastNegationEnabled && removed.size() == 1) {
                if (fastNegates(g, removed.get(0))) {
                    result.fastNegated++;
                    fastRemoved.add(removed.get(0));
                    continue;
                }
                result.fastNegationMisses++;
            }
            pending.add(new PendingRemoval(g, removed));
            for (int i = 0; i < removed.size(); i++) {
                normalTouched.add(a.pageOf(removed.get(i)));
            }
        }
        // Re-partition every page that lost a cell through a non-fast removal (<= 4096 cells/page).
        // Group owners are read from the old blocks; gSize already reflects the detach. No
        // group-wide relabel.
        if (!normalTouched.isEmpty()) {
            LongList pages = new LongList(normalTouched.size());
            normalTouched.forEach(page -> {
                pages.add(page);
                return true;
            });
            long reblockT0 = System.nanoTime();
            reblockPages(pages, result);
            result.ownerReblockNanos += System.nanoTime() - reblockT0;
        }
        // Fast-negated removals in pages that were not re-partitioned: the page's local partition is
        // unchanged (the old block stays connected); update its cell count and invalidate adjacency
        // because removing v may have deleted cross-page contacts.
        for (int i = 0; i < fastRemoved.size(); i++) {
            int page = a.pageOf(fastRemoved.get(i));
            if (normalTouched.contains(page)) {
                continue;
            }
            PageBlocks pb = pageBlocks[page];
            if (pb == null) {
                throw new IllegalStateException("fast-negated removal in page without ownership: " + page);
            }
            pb.aCount--;
            markAdjDirtyAround(page);
        }
        for (int g : emptyGroups) {
            if (gBlockHead[g] != -1) {
                throw new IllegalStateException("empty group " + g + " still owns blocks after reblock");
            }
            freeGroup(g);
        }
        for (PendingRemoval pr : pending) {
            processRemovalGroup(pr.g, pr.removed, result, placementBatch);
        }
    }

    private void processRemovalGroup(int g, LongList removed, BatchResult result, boolean placementBatch) {
        result.splitAttempts++;
        int survivors = gSize[g];
        if (survivors <= 0) {
            return;
        }
        int[][] compBlocks;
        int[] compSizes;
        if (survivors < TINY_GROUP_CELLS) {
            // Tiny groups stay on an exact cell-level DFS (metrics: fallbackFloods, no page nodes).
            FloodOutcome out = floodTiny(g, result);
            compBlocks = out.compBlocks;
            compSizes = out.compSizes;
        } else {
            // Large groups: split detection is a traversal of the block (local-component) graph.
            FloodOutcome out = removed.size() == 1
                    ? floodBlockGraphSingleCell(g, removed.get(0), result)
                    : floodBlockGraph(g, removed, result);
            if (out.earlyStop) {
                return;
            }
            if (out.twoWay) {
                commitTwoWaySplit(g, out, survivors, result, placementBatch);
                return;
            }
            compBlocks = out.compBlocks;
            compSizes = out.compSizes;
        }
        if (compBlocks == null || compBlocks.length <= 1) {
            return;
        }
        long sum = 0;
        for (int s : compSizes) {
            sum += s;
        }
        if (sum != survivors) {
            // Defensive exact fallback if the component graph ever under/over-covered cells.
            FloodOutcome out = floodTiny(g, result);
            compBlocks = out.compBlocks;
            compSizes = out.compSizes;
            if (compBlocks == null || compBlocks.length <= 1) {
                return;
            }
        }
        result.splits++;
        // Pure barrier placement cannot turn a cached SEALED group into OPEN; if the pre-edit
        // cache was a valid SEALED verdict, every split child inherits that exact verdict.
        final boolean keepSealed = placementBatch && openValid[g] && !openFlag[g];
        int k = compBlocks.length;
        int baseI = 0;
        for (int i = 1; i < k; i++) {
            if (compSizes[i] > compSizes[baseI]) {
                baseI = i;
            }
        }
        int[] ids = new int[k];
        ids[baseI] = g;
        for (int i = 0; i < k; i++) {
            if (i == baseI) {
                continue;
            }
            int id = allocGroupId();
            ensureGroupCapacity(id);
            gBlockHead[id] = -1;
            gBlockTail[id] = -1;
            gSize[id] = 0;
            openValid[id] = keepSealed;
            openFlag[id] = false;
            ids[i] = id;
            activeGroups++;
            result.bDirtyGroups++;
        }
        gSize[g] = compSizes[baseI];
        if (!keepSealed) {
            openValid[g] = false;
            openFlag[g] = false;
        }
        // The only per-split ownership work: move each non-base component's blocks to its new
        // group (O(#blocks)). No cell's AIndex value changes and no member list is rebuilt.
        long movedBlocks = 0;
        for (int i = 0; i < k; i++) {
            if (i == baseI) {
                continue;
            }
            int id = ids[i];
            int[] blocks = compBlocks[i];
            for (int b : blocks) {
                unlinkBlock(b); // still owned by g
                appendBlockToGroup(id, b);
                movedBlocks++;
            }
            gSize[id] = compSizes[i];
        }
        result.ownerBlockRelabels += movedBlocks;
    }

    /**
     * Commits a proven two-component split when the short-circuit has fully explored one closed
     * side C1 and the other side is implicitly "all remaining blocks of g". Whole blocks move;
     * no cell values or block adjacency are rewritten. Largest side keeps the old group id
     * (ties keep C1, matching the first-maximum rule of the full path).
     */
    private void commitTwoWaySplit(int g, FloodOutcome out, int survivors, BatchResult result,
                                   boolean placementBatch) {
        int[] c1 = out.closedBlocks;
        int c1Size = out.closedSize;
        int c1Tok = out.closedMarkToken;
        if (c1 == null || c1Size <= 0 || c1Size >= survivors) {
            throw new IllegalStateException("invalid two-way split sizes: g=" + g + " c1=" + c1Size + " survivors=" + survivors);
        }
        long check = 0;
        for (int b : c1) {
            if (b < 0 || b >= blockNextId || blockOwner[b] != g || blockCells[b] == null
                    || blockFloodStamp[b] != c1Tok) {
                throw new IllegalStateException("invalid closed-side block " + b + " for group " + g);
            }
            check += blockCells[b].size();
        }
        if (check != c1Size) {
            throw new IllegalStateException("closed-side size mismatch: sum=" + check + " expected=" + c1Size);
        }
        int rSize = survivors - c1Size;
        final boolean keepSealed = placementBatch && openValid[g] && !openFlag[g];
        result.splits++;
        int newId = allocGroupId();
        ensureGroupCapacity(newId);
        gBlockHead[newId] = -1;
        gBlockTail[newId] = -1;
        gSize[newId] = 0;
        openValid[newId] = keepSealed;
        openFlag[newId] = false;
        activeGroups++;
        result.bDirtyGroups++;

        boolean keepC1 = c1Size >= rSize;
        long moved = 0;
        if (keepC1) {
            // C1 keeps old gid; scan g's block list once and move every non-C1 block.
            for (int b = gBlockHead[g]; b != -1; ) {
                int next = blockNext[b];
                if (blockFloodStamp[b] != c1Tok) {
                    unlinkBlock(b);
                    appendBlockToGroup(newId, b);
                    moved++;
                }
                b = next;
            }
            gSize[g] = c1Size;
            gSize[newId] = rSize;
        } else {
            // C1 is smaller: move only its known blocks; the remainder stays on g.
            for (int b : c1) {
                unlinkBlock(b);
                appendBlockToGroup(newId, b);
                moved++;
            }
            gSize[g] = rSize;
            gSize[newId] = c1Size;
        }
        if (!keepSealed) {
            openValid[g] = false;
            openFlag[g] = false;
        } else {
            openValid[g] = true;
            openFlag[g] = false;
        }
        result.ownerBlockRelabels += moved;
        result.twoWayShortCircuits++;
    }

    /**
     * Exact sufficient (not necessary) non-split witness for removing a single A cell {@code v}
     * from group {@code g}, evaluated on the post-removal A state. Let P be v's 16^3 page,
     * F_in = N6(v) & P & A, F_out = (N6(v) \ P) & A, L = A & N26(v). The removal cannot split g
     * when:
     * <ol>
     *   <li>F_in is non-empty;</li>
     *   <li>all F_in cells are 6-connected inside A & N26(v) & P (paths stay in the page);</li>
     *   <li>every F_out cell is 6-connected to F_in within L (paths may cross pages / use diagonal
     *       cells of the 26-shell, but never v). F_out empty makes this vacuous.</li>
     * </ol>
     * Then all six neighbours of v lie in one component of A\{v}, so any path through v can be
     * rerouted through its neighbours. The same argument shows v's old page-local block
     * {@code B\{v}} is still 6-connected inside P: every cell of B\{v} reaches a face neighbour of
     * v without revisiting v, and all in-page face neighbours lie in one in-page component.
     * Therefore a successful witness also lets the caller skip re-partitioning v's page.
     *
     * <p>Adapted from the engine-opt fast-negation witness; group membership is resolved through
     * the two-level ownership table ({@link #ownerOfValue(long)}), so the shell probe works
     * unchanged on block tags.</p>
     */
    private boolean fastNegates(int g, long v) {
        int x = BinaryStarMap.px(v), y = BinaryStarMap.py(v), z = BinaryStarMap.pz(v);
        int xPage = x >> 4, yPage = y >> 4, zPage = z >> 4;
        int sx = map.sizeX(), sy = map.sizeY(), sz = map.sizeZ();
        long[] dense = a.densePage(a.pageOf(v));
        long shellMask = 0L;
        long inPageMask = 0L;
        for (int i = 0; i < 27; i++) {
            if (i == SHELL_CENTRE) {
                continue;
            }
            int dx = (i % 3) - 1;
            int dy = ((i / 3) % 3) - 1;
            int dz = (i / 9) - 1;
            int nx = x + dx, ny = y + dy, nz = z + dz;
            if (nx < 0 || ny < 0 || nz < 0 || nx >= sx || ny >= sy || nz >= sz) {
                continue;
            }
            boolean samePage = (nx >> 4) == xPage && (ny >> 4) == yPage && (nz >> 4) == zPage;
            long val;
            if (samePage && dense != null) {
                val = dense[(nx & 15) | ((nz & 15) << 4) | ((ny & 15) << 8)];
            } else {
                val = a.get(v + SHELL_PACK_OFFSET[i], MISSING);
            }
            if (val == MISSING || ownerOfValue(val) != g) {
                continue;
            }
            long bit = 1L << i;
            shellMask |= bit;
            if (samePage) {
                inPageMask |= bit;
            }
        }
        long fIn = inPageMask & SHELL_FACE_BITS;
        if (fIn == 0L) {
            return false;
        }
        // (b) in-page face neighbours must already be connected inside the page-local 26 frame.
        // Grow from ONE face neighbour: starting from every F_in bit would trivially include them all.
        long reachedIn = shellFlood(fIn & -fIn, inPageMask);
        if ((fIn & ~reachedIn) != 0L) {
            return false;
        }
        long fOut = shellMask & SHELL_FACE_BITS & ~inPageMask;
        if (fOut == 0L) {
            return true;
        }
        // (c) out-of-page face neighbours must connect back to F_in via A cells of the 26-shell.
        long reachedAll = shellFlood(fIn, shellMask);
        return (fOut & ~reachedAll) == 0L;
    }

    /** BFS closure of {@code start} inside the 27-bit 3x3x3 shell, restricted to {@code allowed}. */
    private static long shellFlood(long start, long allowed) {
        long seen = start & allowed;
        long frontier = seen;
        while (frontier != 0L) {
            long neighbours = 0L;
            long f = frontier;
            while (f != 0L) {
                int i = Long.numberOfTrailingZeros(f);
                f &= f - 1;
                neighbours |= SHELL_ADJ[i];
            }
            long next = neighbours & allowed & ~seen;
            if (next == 0L) {
                break;
            }
            seen |= next;
            frontier = next;
        }
        return seen;
    }

    // ------------------------------------------------------------------
    // split detection over the block (local-component) graph
    // ------------------------------------------------------------------
    private static final class FloodOutcome {
        final boolean earlyStop;
        /** True when a single-cell block-graph flood proved exactly two components. */
        final boolean twoWay;
        /** Blocks of the fully explored closed side C1 (non-null iff twoWay). */
        final int[] closedBlocks;
        final int closedSize;
        /** blockFloodStamp token marking C1 blocks (nonzero iff twoWay). */
        final int closedMarkToken;
        final int[][] compBlocks;
        final int[] compSizes;

        FloodOutcome(boolean earlyStop, int[][] compBlocks, int[] compSizes) {
            this.earlyStop = earlyStop;
            this.twoWay = false;
            this.closedBlocks = null;
            this.closedSize = 0;
            this.closedMarkToken = 0;
            this.compBlocks = compBlocks;
            this.compSizes = compSizes;
        }

        private FloodOutcome(int[] closedBlocks, int closedSize, int closedMarkToken) {
            this.earlyStop = false;
            this.twoWay = true;
            this.closedBlocks = closedBlocks;
            this.closedSize = closedSize;
            this.closedMarkToken = closedMarkToken;
            this.compBlocks = null;
            this.compSizes = null;
        }

        static FloodOutcome twoWay(int[] closedBlocks, int closedSize, int closedMarkToken) {
            return new FloodOutcome(closedBlocks, closedSize, closedMarkToken);
        }
    }

    private int beginFlood(BatchResult result) {
        result.floodRuns++;
        return nextFloodToken();
    }

    /** Allocates a fresh non-zero flood token, resetting every token-stamped array on wrap. */
    private int nextFloodToken() {
        floodToken++;
        if (floodToken == Integer.MAX_VALUE || floodToken <= 0) {
            Arrays.fill(pageFloodToken, 0);
            Arrays.fill(blockFloodStamp, 0);
            Arrays.fill(blockFloodClass, 0);
            floodToken = 1;
        }
        return floodToken;
    }

    /** Legacy page-visit accounting used by the tiny cell-level fallback. */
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

    /** Visits a block in the component-graph flood; counts distinct pages / complex pages. */
    private void noteVisitedBlock(int b, int token, LongList visitedPages, BatchResult result) {
        int page = blockPage[b];
        if (page < 0) {
            return;
        }
        if (pageFloodToken[page] != token) {
            pageFloodToken[page] = token;
            visitedPages.add(page);
            result.floodVisitedPages++;
            PageBlocks pb = pageBlocks[page];
            if (pb != null && pb.compCount() > MAX_MULTI_COMPONENTS) {
                result.floodComplexPages++;
            }
        }
    }

    /**
     * Warms lazily maintained page topology for the pages a small/early-stop flood touched. This
     * keeps the existing "a cheap flood leaves its pages' local topology built" behaviour (and the
     * archive/diagnostic page states) without rebuilding topology for a whole multi-million-cell
     * split: a full-group flood over more than {@link #WARM_TOPOLOGY_PAGE_LIMIT} pages skips it.
     */
    private void warmTopology(LongList visitedPages, BatchResult result) {
        int n = visitedPages.size();
        if (n == 0 || n > WARM_TOPOLOGY_PAGE_LIMIT) {
            return;
        }
        long t0 = System.nanoTime();
        long[] raw = visitedPages.raw();
        for (int i = 0; i < n; i++) {
            int page = (int) raw[i];
            if (pageTopo[page] == null && pageBlocks[page] != null && pageHasMaintainedGroup(page)) {
                ensureTopology(page, result);
            }
        }
        result.ownerWarmNanos += System.nanoTime() - t0;
    }

    /** Tiny DSU for the block-graph flood (multi-source seed classes + early stop). */
    private static final class BlockDsu {
        int[] parent = new int[16];
        int[] sz = new int[16];
        int initialClasses;
        int classes;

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

        boolean union(int a, int b) {
            int ra = find(a);
            int rb = find(b);
            if (ra == rb) {
                return false;
            }
            if (sz[ra] < sz[rb]) {
                int t = ra;
                ra = rb;
                rb = t;
            }
            parent[rb] = ra;
            sz[ra] += sz[rb];
            classes--;
            return true;
        }
    }

    /**
     * Single-cell block-graph split detection with an exact two-way short-circuit.
     *
     * <p>After removing one A cell v, every component of the surviving group must contain at
     * least one surviving face neighbour of v (a seed; at most six, deduplicated to blocks).
     * Explore one component C1 completely from one seed. Let U be the seeds not in C1:
     * U empty proves no split; |U|==1 proves exactly two components without exploring the
     * remainder; if |U|>=2, a multi-source DSU flood only over U proves two components as soon
     * as all seeds in U are connected. Otherwise U exploration exhausts and yields the full
     * exact partition. Multi-way cases (e.g. a four-way crossroads) never satisfy either
     * two-way criterion and therefore return all components.</p>
     */
    private FloodOutcome floodBlockGraphSingleCell(int g, long v, BatchResult result) {
        long floodT0 = System.nanoTime();
        int[] seeds = new int[6];
        int m = 0;
        for (int d = 0; d < 6; d++) {
            long n = neighbor(v, d);
            if (n < 0) {
                continue;
            }
            long av = a.get(n, MISSING);
            if (av == MISSING) {
                continue;
            }
            int b = tagOf(av);
            if (b < 0 || b >= blockNextId || blockOwner[b] != g) {
                continue;
            }
            boolean dup = false;
            for (int i = 0; i < m; i++) {
                if (seeds[i] == b) {
                    dup = true;
                    break;
                }
            }
            if (!dup) {
                seeds[m++] = b;
            }
        }
        if (m == 0) {
            // Defensive: no surviving neighbour (should not occur for a live connected group).
            return floodBlockGraph(g, new LongList(new long[]{v}, 1), result);
        }
        int c1Tok = beginFlood(result);
        int uTok = nextFloodToken();
        LongList pages = new LongList(16);
        if (m == 1) {
            noteVisitedBlock(seeds[0], c1Tok, pages, result);
            warmTopology(pages, result);
            result.ownerFloodNanos += System.nanoTime() - floodT0;
            return new FloodOutcome(true, null, null);
        }
        // Correctness-neutral heuristic: probe the smallest seed block first, which usually is
        // the small tent/pocket side of a asymmetric split. Ties keep direction order.
        int s0 = seeds[0];
        for (int i = 1; i < m; i++) {
            if (blockCells[seeds[i]].size() < blockCells[s0].size()) {
                s0 = seeds[i];
            }
        }
        int[] stamp = blockFloodStamp;
        int[] cls = blockFloodClass;
        LongList c1 = new LongList(Math.max(16, gSize[g] / 256 + 8));
        LongList q = new LongList(Math.max(16, gSize[g] / 64 + 8));
        stamp[s0] = c1Tok;
        q.add(s0);
        c1.add(s0);
        int reached = 1; // s0 is a seed
        long c1Size = 0;
        // Phase 1: fully explore C1 from s0, ignoring other seeds as fronts.
        for (int h = 0; h < q.size(); h++) {
            int b = (int) q.get(h);
            noteVisitedBlock(b, c1Tok, pages, result);
            long bs = blockCells[b].size();
            c1Size += bs;
            result.floodVisitedCells += bs;
            result.floodBulkComponents++;
            int page = blockPage[b];
            PageBlocks pb = page < 0 ? null : pageBlocks[page];
            if (pb != null && pb.compCount() == 1) {
                result.floodBulkPages++;
            }
            long adjT0 = System.nanoTime();
            ensurePageAdjacency(page);
            result.ownerAdjacencyNanos += System.nanoTime() - adjT0;
            int[] adj = blockAdj[b];
            if (adj == null) {
                continue;
            }
            for (int nb : adj) {
                if (nb < 0 || nb >= blockNextId || blockOwner[nb] != g || stamp[nb] == c1Tok) {
                    continue;
                }
                stamp[nb] = c1Tok;
                q.add(nb);
                c1.add(nb);
                boolean isSeed = false;
                for (int i = 0; i < m; i++) {
                    if (seeds[i] == nb) {
                        isSeed = true;
                        break;
                    }
                }
                if (isSeed) {
                    reached++;
                    if (reached == m) {
                        // All seeds are in C1; every component must contain a seed -> no split.
                        warmTopology(pages, result);
                        result.ownerFloodNanos += System.nanoTime() - floodT0;
                        return new FloodOutcome(true, null, null);
                    }
                }
            }
        }
        // Queue drained: C1 is exactly the component of s0.
        int uCount = m - reached;
        if (uCount <= 0) {
            warmTopology(pages, result);
            result.ownerFloodNanos += System.nanoTime() - floodT0;
            return new FloodOutcome(true, null, null);
        }
        int[] c1Arr = new int[c1.size()];
        for (int i = 0; i < c1Arr.length; i++) {
            c1Arr[i] = (int) c1.get(i);
        }
        if (uCount == 1) {
            // Exactly one seed outside C1: the remainder contains exactly one component.
            warmTopology(pages, result);
            result.ownerFloodNanos += System.nanoTime() - floodT0;
            return FloodOutcome.twoWay(c1Arr, (int) c1Size, c1Tok);
        }
        // Phase 2 (CRC): flood only the remaining seeds U. If all of them become connected,
        // the remainder is one component (two total). If they remain in several classes, this
        // phase explores all of U exactly and yields the full partition (multi-way case).
        BlockDsu dsu = new BlockDsu();
        LongList uq = new LongList(64);
        LongList uVisited = new LongList(64);
        for (int i = 0; i < m; i++) {
            int s = seeds[i];
            if (stamp[s] == c1Tok) {
                continue;
            }
            int c = dsu.newClass();
            stamp[s] = uTok;
            cls[s] = c;
            uq.add(s);
            uVisited.add(((long) c << 32) | (s & 0xFFFFFFFFL));
            noteVisitedBlock(s, c1Tok, pages, result);
        }
        for (int h = 0; h < uq.size() && dsu.classes > 1; h++) {
            int b = (int) uq.get(h);
            int bcls = dsu.find(cls[b]);
            noteVisitedBlock(b, c1Tok, pages, result);
            result.floodVisitedCells += blockCells[b].size();
            result.floodBulkComponents++;
            int page = blockPage[b];
            PageBlocks pb = page < 0 ? null : pageBlocks[page];
            if (pb != null && pb.compCount() == 1) {
                result.floodBulkPages++;
            }
            long adjT0 = System.nanoTime();
            ensurePageAdjacency(page);
            result.ownerAdjacencyNanos += System.nanoTime() - adjT0;
            int[] adj = blockAdj[b];
            if (adj == null) {
                continue;
            }
            for (int nb : adj) {
                if (nb < 0 || nb >= blockNextId || blockOwner[nb] != g || stamp[nb] == c1Tok) {
                    continue;
                }
                if (stamp[nb] != uTok) {
                    int rr = dsu.find(bcls);
                    stamp[nb] = uTok;
                    cls[nb] = rr;
                    uq.add(nb);
                    uVisited.add(((long) rr << 32) | (nb & 0xFFFFFFFFL));
                } else {
                    int other = dsu.find(cls[nb]);
                    if (dsu.union(bcls, other)) {
                        bcls = dsu.find(bcls);
                        if (dsu.classes == 1) {
                            break;
                        }
                    }
                }
            }
        }
        if (dsu.classes == 1) {
            warmTopology(pages, result);
            result.ownerFloodNanos += System.nanoTime() - floodT0;
            return FloodOutcome.twoWay(c1Arr, (int) c1Size, c1Tok);
        }
        // Full multi-way partition: C1 is component 0; bucket the U blocks by DSU root.
        int[] rootComp = new int[dsu.initialClasses];
        Arrays.fill(rootComp, -1);
        int compN = 1;
        long[] uRaw = uVisited.raw();
        int un = uVisited.size();
        for (int i = 0; i < un; i++) {
            long code = uRaw[i];
            int root = dsu.find((int) (code >>> 32));
            if (rootComp[root] < 0) {
                rootComp[root] = compN++;
            }
        }
        int[] counts = new int[compN];
        int[] sizes = new int[compN];
        counts[0] = c1Arr.length;
        for (int i = 0; i < c1Arr.length; i++) {
            sizes[0] += blockCells[c1Arr[i]].size();
        }
        for (int i = 0; i < un; i++) {
            long code = uRaw[i];
            int ci = rootComp[dsu.find((int) (code >>> 32))];
            counts[ci]++;
            sizes[ci] += blockCells[(int) code].size();
        }
        long covered = 0;
        for (int s : sizes) {
            covered += s;
        }
        if (covered != gSize[g]) {
            result.ownerFloodNanos += System.nanoTime() - floodT0;
            return floodBlockGraph(g, new LongList(new long[]{v}, 1), result);
        }
        int[][] compBlocks = new int[compN][];
        for (int i = 0; i < compN; i++) {
            compBlocks[i] = new int[counts[i]];
        }
        System.arraycopy(c1Arr, 0, compBlocks[0], 0, c1Arr.length);
        int[] cur = new int[compN];
        cur[0] = c1Arr.length;
        for (int i = 0; i < un; i++) {
            long code = uRaw[i];
            int ci = rootComp[dsu.find((int) (code >>> 32))];
            compBlocks[ci][cur[ci]++] = (int) code;
        }
        warmTopology(pages, result);
        result.ownerFloodNanos += System.nanoTime() - floodT0;
        return new FloodOutcome(false, compBlocks, sizes);
    }

    /**
     * Exact split detection over the block graph of a large group. Nodes are page-local blocks,
     * edges are cross-page A-A contacts (maintained per page and rebuilt lazily for dirty pages).
     * A full split costs O(#blocks + #edges) block visits, not O(#cells); when it ends in
     * {@code earlyStop} all seed blocks were proven connected and the group is unchanged.
     */
    private FloodOutcome floodBlockGraph(int g, LongList removed, BatchResult result) {
        long floodT0 = System.nanoTime();
        int token = beginFlood(result);
        BlockDsu dsu = new BlockDsu();
        LongList queue = new LongList(Math.max(16, gSize[g] / 64 + 8));
        LongList visitedBlocks = new LongList(Math.max(16, gSize[g] / 256 + 8));
        LongList visitedPages = new LongList(16);
        int[] stamp = blockFloodStamp;
        int[] cls = blockFloodClass;
        // Multi-source seeds: surviving blocks adjacent to removed cells.
        for (int k = 0; k < removed.size(); k++) {
            long rp = removed.get(k);
            for (int d = 0; d < 6; d++) {
                long n = neighbor(rp, d);
                if (n < 0) {
                    continue;
                }
                long v = a.get(n, MISSING);
                if (v == MISSING) {
                    continue;
                }
                int b = tagOf(v);
                if (b < 0 || b >= blockNextId || blockOwner[b] != g || stamp[b] == token) {
                    continue;
                }
                int c = dsu.newClass();
                stamp[b] = token;
                cls[b] = c;
                queue.add(b);
                visitedBlocks.add(((long) c << 32) | (b & 0xFFFFFFFFL));
                noteVisitedBlock(b, token, visitedPages, result);
            }
        }
        if (dsu.initialClasses == 0) {
            // Defensive: no surviving neighbour was seeded (should not happen for a split of a
            // connected group); seed every block so the traversal is still exact.
            for (int b = gBlockHead[g]; b >= 0; b = blockNext[b]) {
                int c = dsu.newClass();
                stamp[b] = token;
                cls[b] = c;
                queue.add(b);
                visitedBlocks.add(((long) c << 32) | (b & 0xFFFFFFFFL));
                noteVisitedBlock(b, token, visitedPages, result);
            }
        }
        if (dsu.classes <= 1 && dsu.initialClasses >= 1) {
            // All seeds lie in one local component: no split, no block expansion at all.
            warmTopology(visitedPages, result);
            result.ownerFloodNanos += System.nanoTime() - floodT0;
            return new FloodOutcome(true, null, null);
        }
        int head = 0;
        boolean earlyStop = false;
        while (head < queue.size() && !earlyStop) {
            int b = (int) queue.get(head++);
            int bcls = dsu.find(cls[b]);
            noteVisitedBlock(b, token, visitedPages, result);
            result.floodBulkComponents++;
            int page = blockPage[b];
            PageBlocks pb = page < 0 ? null : pageBlocks[page];
            if (pb != null && pb.compCount() == 1) {
                result.floodBulkPages++;
            }
            result.floodVisitedCells += blockCells[b].size();
            long adjT0 = System.nanoTime();
            ensurePageAdjacency(page);
            result.ownerAdjacencyNanos += System.nanoTime() - adjT0;
            int[] adj = blockAdj[b];
            if (adj == null) {
                continue;
            }
            for (int nb : adj) {
                if (nb < 0 || nb >= blockNextId || blockOwner[nb] != g) {
                    continue;
                }
                if (stamp[nb] != token) {
                    stamp[nb] = token;
                    cls[nb] = bcls;
                    queue.add(nb);
                    visitedBlocks.add(((long) bcls << 32) | (nb & 0xFFFFFFFFL));
                } else if (dsu.union(cls[nb], bcls) && dsu.classes <= 1) {
                    earlyStop = true;
                    break;
                }
            }
        }
        if (earlyStop) {
            warmTopology(visitedPages, result);
            result.ownerFloodNanos += System.nanoTime() - floodT0;
            return new FloodOutcome(true, null, null);
        }
        // Every survivor component contains a removed-cell neighbour, so a non-early-stop flood
        // must have visited every block of g. If not, fall back to the exact cell-level DFS.
        long covered = 0;
        long[] vraw = visitedBlocks.raw();
        int vn = visitedBlocks.size();
        for (int i = 0; i < vn; i++) {
            covered += blockCells[(int) vraw[i]].size();
        }
        if (covered != gSize[g]) {
            result.ownerFloodNanos += System.nanoTime() - floodT0;
            return floodTiny(g, result);
        }
        // Map DSU roots to dense component indices, sum block sizes, scatter block ids.
        int[] classComp = new int[dsu.initialClasses];
        Arrays.fill(classComp, -1);
        int compN = 0;
        for (int i = 0; i < vn; i++) {
            long code = vraw[i];
            int root = dsu.find((int) (code >>> 32));
            int ci = classComp[root];
            if (ci < 0) {
                ci = compN++;
                classComp[root] = ci;
            }
            vraw[i] = ((long) ci << 32) | (code & 0xFFFFFFFFL);
        }
        int[] sizes = new int[compN];
        int[] counts = new int[compN];
        for (int i = 0; i < vn; i++) {
            int ci = (int) (vraw[i] >>> 32);
            counts[ci]++;
            sizes[ci] += blockCells[(int) vraw[i]].size();
        }
        int[][] compBlocks = new int[compN][];
        for (int c = 0; c < compN; c++) {
            compBlocks[c] = new int[counts[c]];
        }
        int[] cursor = new int[compN];
        for (int i = 0; i < vn; i++) {
            long code = vraw[i];
            int ci = (int) (code >>> 32);
            compBlocks[ci][cursor[ci]++] = (int) code;
        }
        warmTopology(visitedPages, result);
        result.ownerFloodNanos += System.nanoTime() - floodT0;
        return new FloodOutcome(false, compBlocks, sizes);
    }

    /**
     * Exact cell-level component DFS for tiny groups (< {@code TINY_GROUP_CELLS}). Returns the
     * partition as block lists, so the caller can still re-own whole blocks without relabelling
     * cells. This is the 1.1 "fallbackFloods" path.
     */
    private FloodOutcome floodTiny(int g, BatchResult result) {
        result.fallbackFloods++;
        int token = beginFlood(result);
        int n = gSize[g];
        LongList all = new LongList(Math.max(16, n));
        for (int b = gBlockHead[g]; b >= 0; b = blockNext[b]) {
            LongList m = blockCells[b];
            long[] raw = m.raw();
            for (int i = 0, sz = m.size(); i < sz; i++) {
                all.add(raw[i]);
            }
        }
        int an = all.size();
        LongSet member = new LongSet(Math.max(16, an * 2 + 8));
        for (int i = 0; i < an; i++) {
            member.add(all.get(i));
        }
        LongSet visited = new LongSet(Math.max(16, an * 2 + 8));
        LongList queue = new LongList(64);
        List<int[]> compList = new ArrayList<>();
        int[] sizeList = new int[8];
        int compN = 0;
        int[] blockStamp = blockFloodStamp;
        for (int si = 0; si < an; si++) {
            long s = all.get(si);
            if (visited.contains(s)) {
                continue;
            }
            int[] compBuf = new int[32];
            int bc = 0;
            int compSize = 0;
            visited.add(s);
            queue.clear();
            queue.add(s);
            touchPage(token, a.pageOf(s), result);
            result.floodVisitedCells++;
            while (!queue.isEmpty()) {
                long p = queue.removeLast();
                compSize++;
                long v = a.get(p, MISSING);
                int b = tagOf(v);
                if (blockStamp[b] != token) {
                    blockStamp[b] = token;
                    if (bc == compBuf.length) {
                        compBuf = Arrays.copyOf(compBuf, bc * 2);
                    }
                    compBuf[bc++] = b;
                }
                for (int d = 0; d < 6; d++) {
                    long q = neighbor(p, d);
                    if (q < 0 || visited.contains(q) || !member.contains(q)) {
                        continue;
                    }
                    visited.add(q);
                    queue.add(q);
                    touchPage(token, a.pageOf(q), result);
                    result.floodVisitedCells++;
                }
            }
            if (compN == sizeList.length) {
                sizeList = Arrays.copyOf(sizeList, compN * 2);
            }
            sizeList[compN] = compSize;
            compList.add(Arrays.copyOf(compBuf, bc));
            compN++;
        }
        int[][] compBlocks = compList.toArray(new int[0][]);
        return new FloodOutcome(false, compBlocks, Arrays.copyOf(sizeList, compN));
    }

    // ------------------------------------------------------------------
    // additions: new components first, then group-level A-A contact union/merge
    // ------------------------------------------------------------------
    private void addA(LongList plus, BatchResult result) {
        long addT0 = System.nanoTime();
        LongList newGroups = new LongList();
        LongList tempBlocks = new LongList(8);
        int pn = plus.size();
        if (pn == 1) {
            LongList comp = new LongList(4);
            comp.add(plus.get(0));
            int g = createGroupFromCells(comp, tempBlocks);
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
                int g = createGroupFromCells(comp, tempBlocks);
                newGroups.add(g);
            }
        }
        int newN = newGroups.size();
        if (newN > 0) {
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
        // Fold the new cells into their pages' existing local blocks incrementally (append to one
        // block, or union-by-size merge of the bridged old blocks); no whole-page rescan/rewrite.
        // This also replaces the transient flat temp blocks with page-local blocks.
        long reblockT0 = System.nanoTime();
        incrementalPageAdd(plus, result);
        result.ownerReblockNanos += System.nanoTime() - reblockT0;
        // Every cell of a temp flat block lives in one of the touched pages, so its cells are now
        // represented by page-local blocks; drop the temp block from its (possibly merged) group.
        for (int i = 0; i < tempBlocks.size(); i++) {
            freeBlock((int) tempBlocks.get(i));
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

    /**
     * Absorbs group {@code other} into {@code base} by splicing block lists and re-pointing each
     * absorbed block's owner. O(#blocks of other); no cell value changes.
     */
    private void mergeGroups(int base, int other, BatchResult result) {
        if (base == other || !live(base) || !live(other)) {
            return;
        }
        int moved = 0;
        for (int b = gBlockHead[other]; b >= 0; b = blockNext[b]) {
            blockOwner[b] = base;
            moved++;
        }
        int oh = gBlockHead[other];
        int ot = gBlockTail[other];
        if (oh >= 0) {
            int bt = gBlockTail[base];
            if (bt >= 0) {
                blockNext[bt] = oh;
                blockPrev[oh] = bt;
                gBlockTail[base] = ot;
            } else {
                gBlockHead[base] = oh;
                gBlockTail[base] = ot;
            }
        }
        gBlockHead[other] = -1;
        gBlockTail[other] = -1;
        gSize[base] += gSize[other];
        openValid[base] = false;
        openFlag[base] = false;
        freeGroup(other);
        result.merges++;
        result.ownerBlockRelabels += moved;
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
        /** True iff the independent raw-map oracle audit also ran and matched. */
        public boolean independentAuditOk;
        public long auditElapsedNanos;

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
     * Full correctness verification. First checks all structural invariants (AIndex/member-list/
     * group consistency, connectivity, no cross-group A-A edges, maintained page topology) and
     * then runs an INDEPENDENT oracle ({@link SealEngineAudit}) that recomputes A, groups and every
     * OPEN/SEALED verdict from the raw {@link BinaryStarMap} barrier bits, without reading the
     * engine's A index, c(p) cache, verdict cache, derived line summaries or page topology. It also
     * compares cached known c(p) contributions and cached verdicts. This is deliberately a
     * low-frequency, exact debug/CI primitive; performance is secondary.
     */
    public synchronized Verification verify() {
        Verification v = new Verification();
        int counted = 0;
        // --- ownership table: group -> block lists, block -> group, sizes ---
        boolean[] seenBlock = new boolean[Math.max(1, blockNextId)];
        for (int g = 0; g < nextGroupId; g++) {
            if (gSize[g] == 0) {
                if (gBlockHead[g] != -1 || gBlockTail[g] != -1 || openValid[g] || openFlag[g]) {
                    v.fail("dead group " + g + " has residual state");
                }
                continue;
            }
            counted += gSize[g];
            int h = gBlockHead[g];
            if (h < 0) {
                v.fail("live group " + g + " has no blocks");
                continue;
            }
            int prev = -1;
            int b = h;
            int sum = 0;
            int steps = 0;
            while (b >= 0) {
                if (++steps > blockNextId + 1) {
                    v.fail("group " + g + " block list has a cycle");
                    break;
                }
                if (b >= blockNextId || blockCells[b] == null) {
                    v.fail("group " + g + " references dead block " + b);
                    break;
                }
                if (seenBlock[b]) {
                    v.fail("block " + b + " is listed by more than one group (again in g" + g + ")");
                }
                seenBlock[b] = true;
                if (blockOwner[b] != g) {
                    v.fail("block " + b + " owner=" + blockOwner[b] + " but listed by group " + g);
                }
                if (blockPage[b] < 0 || pageBlocks[blockPage[b]] == null) {
                    v.fail("block " + b + " has no page partition");
                }
                if (blockPrev[b] != prev) {
                    v.fail("block " + b + " prev link broken in group " + g);
                }
                LongList m = blockCells[b];
                if (m.size() <= 0) {
                    v.fail("block " + b + " is empty");
                }
                sum += m.size();
                for (int i = 0, n = m.size(); i < n; i++) {
                    long p = m.get(i);
                    long val = a.get(p, MISSING);
                    if (val == MISSING) {
                        v.fail("block " + b + " cell not in A: " + p);
                        continue;
                    }
                    if (tagOf(val) != b || indexOf(val) != i) {
                        v.fail("A index mismatch for " + p + ": block=" + tagOf(val) + " idx=" + indexOf(val)
                                + " expected block=" + b + " idx=" + i);
                    }
                    if (ownerOfValue(val) != g) {
                        v.fail("cell " + p + " owner resolves to " + ownerOfValue(val)
                                + " but is in group " + g + "'s block " + b);
                    }
                }
                prev = b;
                b = blockNext[b];
            }
            if (prev != gBlockTail[g]) {
                v.fail("group " + g + " block tail=" + gBlockTail[g] + " but walk ended at " + prev);
            }
            if (sum != gSize[g]) {
                v.fail("group " + g + " size=" + gSize[g] + " but block sizes sum=" + sum);
            }
        }
        for (int b = 0; b < blockNextId; b++) {
            if (blockCells[b] == null) {
                if (blockOwner[b] != -1 || blockAdj[b] != null) {
                    v.fail("free block " + b + " has residual state");
                }
                continue;
            }
            if (blockOwner[b] < 0 || blockOwner[b] >= gSize.length || gSize[blockOwner[b]] == 0) {
                v.fail("block " + b + " has invalid/dead owner " + blockOwner[b]);
            }
            if (!seenBlock[b]) {
                v.fail("live block " + b + " is not listed by its owner " + blockOwner[b]);
            }
        }
        if (counted != a.size()) {
            v.fail("A index size=" + a.size() + " but group sizes sum=" + counted);
        }
        a.forEach((p, val) -> {
            int b = tagOf(val);
            if (b < 0 || b >= blockNextId || blockCells[b] == null) {
                v.fail("A index entry " + p + " references dead block " + b);
                return true;
            }
            int g = blockOwner[b];
            if (g < 0 || g >= gSize.length || gSize[g] == 0) {
                v.fail("A index entry for dead group " + g + " at " + p);
                return true;
            }
            int idx = indexOf(val);
            LongList m = blockCells[b];
            if (idx < 0 || idx >= m.size() || m.get(idx) != p) {
                v.fail("A index entry " + p + " not at block " + b + " index " + idx);
            }
            return true;
        });
        // --- connectivity + no cross-group A-A adjacency (cell BFS per group) ---
        long[][] seenBits = new long[pagesTotal][];
        LongList seenPages = new LongList(64);
        LongList queue = new LongList(64);
        for (int g = 0; g < nextGroupId; g++) {
            if (gSize[g] == 0) {
                continue;
            }
            int h = gBlockHead[g];
            if (h < 0) {
                continue;
            }
            long start = blockCells[h].get(0);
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
                    int ng = ownerOfValue(val);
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
            if (reached != gSize[g]) {
                v.fail("group " + g + " not connected: reached " + reached + " of " + gSize[g]);
            }
            long[] touched = seenPages.raw();
            for (int i = 0, n = seenPages.size(); i < n; i++) {
                seenBits[(int) touched[i]] = null;
            }
            seenPages.clear();
        }
        // --- page ownership partition must equal the canonical local-component partition ---
        for (int page = 0; page < pagesTotal; page++) {
            int cnt = a.pageCount(page);
            PageBlocks pb = pageBlocks[page];
            if (cnt == 0) {
                if (pb != null) {
                    v.fail("page " + page + " has ownership blocks but no A cells");
                }
                continue;
            }
            if (pb == null) {
                v.fail("page " + page + " has A cells but no ownership partition");
                continue;
            }
            if (pb.aCount != cnt || pb.blockIds.length == 0) {
                v.fail("page " + page + " ownership aCount=" + pb.aCount + " blocks=" + pb.blockIds.length
                        + " but A=" + cnt);
                continue;
            }
            int k = computePagePartition(page);
            if (k != pb.blockIds.length) {
                v.fail("page " + page + " ownership has " + pb.blockIds.length
                        + " blocks but current local components=" + k);
                continue;
            }
            // Compare as a partition, not by component order: a fast-negated single-cell removal
            // does not re-partition the page, and removing the minimal local-index cell of a block
            // can change that block's rank in the canonical discovery order even though the block
            // set is unchanged. Map each fresh local component -> the block of its first cell.
            LongSet seenBlocks = new LongSet(k * 2 + 8);
            for (int c = 0; c < k; c++) {
                int from = reblockOffsets[c];
                int to = reblockOffsets[c + 1];
                long first = packLocal(page, reblockCells[from]);
                long fv = a.get(first, MISSING);
                if (fv == MISSING) {
                    v.fail("page " + page + " local comp " + c + " first cell " + first + " not in A");
                    continue;
                }
                int b = tagOf(fv);
                if (b < 0 || b >= blockNextId || blockCells[b] == null) {
                    v.fail("page " + page + " local comp " + c + " references dead block " + b);
                    continue;
                }
                if (blockPage[b] != page) {
                    v.fail("block " + b + " page=" + blockPage[b] + " but listed in page " + page);
                }
                if (!seenBlocks.add(b)) {
                    v.fail("page " + page + " block " + b + " covers more than one local component");
                }
                LongList m = blockCells[b];
                if (m.size() != to - from) {
                    v.fail("page " + page + " block " + b + " size=" + m.size()
                            + " but local component size=" + (to - from));
                }
                for (int j = from; j < to; j++) {
                    long p = packLocal(page, reblockCells[j]);
                    long val = a.get(p, MISSING);
                    if (val == MISSING) {
                        v.fail("page " + page + " local cell " + p + " not in A");
                        continue;
                    }
                    int lb = tagOf(val);
                    int li = indexOf(val);
                    if (lb != b || li < 0 || li >= m.size() || m.get(li) != p) {
                        v.fail("page " + page + " local comp " + c + " cell " + p + " maps to block " + lb
                                + " idx " + li + " (expected block " + b + ")");
                    }
                }
            }
            if (seenBlocks.size() != pb.blockIds.length) {
                v.fail("page " + page + " ownership has " + pb.blockIds.length
                        + " blocks but local components reference " + seenBlocks.size());
            } else {
                for (int b : pb.blockIds) {
                    if (!seenBlocks.contains(b)) {
                        v.fail("page " + page + " lists block " + b + " that owns no local component");
                    }
                }
            }
        }
        // --- maintained page topology consistency (rebuild and compare as a partition) ---
        int[] locals = new int[PageTopology.PAGE_CELLS];
        int[] topoQueue = new int[PageTopology.PAGE_CELLS];
        for (int page = 0; page < pagesTotal; page++) {
            PageTopology t = pageTopo[page];
            if (t == null) {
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
            PageTopology built = buildPageTopology(a, page, locals, topoQueue);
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
        // --- independent raw-map oracle: map -> A -> groups -> verdicts/caches ---
        try {
            SealEngineAudit.AuditResult audit = SealEngineAudit.audit(this);
            v.auditElapsedNanos = audit.elapsedNanos;
            v.independentAuditOk = audit.ok;
            if (!audit.ok) {
                v.fail("independent raw-map oracle mismatch: " + audit.summary());
                int shown = 0;
                for (String p : audit.problems) {
                    if (shown++ >= 20) {
                        break;
                    }
                    v.fail("audit: " + p);
                }
            }
        } catch (RuntimeException ex) {
            v.independentAuditOk = false;
            v.fail("independent raw-map oracle threw " + ex);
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

    /**
     * Independent oracle partition: recomputed from the raw map's barrier bits (map -> A -> BFS)
     * in exactly the encoding of {@link #currentPartition()}.
     */
    public synchronized long[] oraclePartition() {
        return SealEngineAudit.oraclePartition(this);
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
            long[] ca = groupMembers(g);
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
                + " owners[blocks=" + liveBlockCount + ",blockHigh=" + blockNextId
                + ",adjDirty=" + dirtyAdjPages + "]"
                + " topo[built=" + (topoSinglePages + topoMultiPages + topoComplexPages)
                + ",single=" + topoSinglePages + ",multi=" + topoMultiPages
                + ",complex=" + topoComplexPages + ",dirty=" + dirtyTopologyPages + "]"
                + " map[" + map.pageStats() + "] batches=" + totalBatches
                + " lastBatchMs=" + String.format(java.util.Locale.ROOT, "%.3f", lastBatchNanos / 1_000_000.0);
    }

    /** Number of live ownership blocks (page-local components; Path B diagnostic). */
    public synchronized int ownerBlocks() {
        return liveBlockCount;
    }

    /** Number of pages that currently have an ownership partition (Path B diagnostic). */
    public synchronized int ownerPages() {
        int n = 0;
        for (PageBlocks pb : pageBlocks) {
            if (pb != null) {
                n++;
            }
        }
        return n;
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
            int n = 0;
            for (int b = gBlockHead[g]; b >= 0; b = blockNext[b]) {
                LongList m = blockCells[b];
                long[] raw = m.raw();
                for (int i = 0, sz = m.size(); i < sz; i++) {
                    long p = raw[i];
                    GroupArchive.AEntry e = new GroupArchive.AEntry();
                    e.x = BinaryStarMap.px(p);
                    e.y = BinaryStarMap.py(p);
                    e.z = BinaryStarMap.pz(p);
                    r.a.add(e);
                    n++;
                }
            }
            r.size = n;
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
                tmp.put(p, encode(gi, idx));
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
                    int ng = tagOf(v);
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
                        if (v != MISSING && tagOf(v) == gi) {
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
                            int g = tagOf(v);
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
        for (int g = 0; g < gSize.length; g++) {
            gSize[g] = 0;
            openValid[g] = false;
            openFlag[g] = false;
        }
        for (int gi = 0; gi < groupCount; gi++) {
            ensureGroupCapacity(gi);
            gSize[gi] = tmpSizes[gi];
            openValid[gi] = false;
            openFlag[gi] = false;
        }
        freeCount = 0;
        nextGroupId = groupCount;
        activeGroups = groupCount;
        // Values currently carry raw group tags from validation; partition pages into page-local
        // blocks and rewrite them to (block, index) so the loaded engine is on the two-level path.
        reblockAllPagesFromRawGroups();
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
            long[] arr = groupMembers(g);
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
