package dev.starbeam.engine;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * Binary seal-group engine with tree-driven splits/merges (ADR-006, ADR-009).
 *
 * <h2>Data model</h2>
 * <ul>
 *   <li>{@code A} = PASSABLE cells with six-direction HIT. Groups are the 6-connected components of A.</li>
 *   <li>A_tree: every A cell stores {@code armDir} (piston-arm orientation). A stable group has one root
 *       whose arm points to a boundary cell; every other A cell points to its parent A.</li>
 *   <li>A_set: per-group member lists (the "set" view used for all group/member work); B is always
 *       computed from A, never from the tree.</li>
 * </ul>
 *
 * <h2>Batch algorithm (primary, path A)</h2>
 * Delete: for every removed A cell x, surviving A neighbours whose arm points to x lose their tree
 * parent; their subtrees become candidate groups. Contacts between candidate/main groups are found by
 * scanning A-A adjacency (the equivalent of B∩A); each contact closure is merged with reroot. Any
 * contact is repaired, so even "false" splits heal. Additions: new A cells first form new trees, then
 * the same B∩A closure decides whether they are independent or merge into existing groups.
 *
 * <p>This is a single-writer mutable engine. The public methods are synchronized so that a reader
 * thread (plugin query) never observes a half-applied batch. Full snapshot/COW and archive layers are
 * built on top of this class.</p>
 */
public final class SealEngine {
    private static final int SMALL = 256;
    private static final int DIR_NONE = 7;
    private static final long MISSING = Long.MIN_VALUE;

    private final BinaryStarMap map;
    private final AIndex a;
    private long[] gRoot = new long[64];
    private int[] gSize = new int[64];
    private LongList[] gMembers = new LongList[64];
    /** Cached group open verdict and whether it is valid for the current batch. */
    private boolean[] openValid = new boolean[64];
    private boolean[] openFlag = new boolean[64];
    private int[] freeIds = new int[64];
    private int freeCount;
    private int nextGroupId;
    private int activeGroups;
    /** Group id that must not be reused while a split is creating candidate groups. */
    private int avoidGroupId = -1;
    private boolean avoidSkipped;
    private long revision;
    private long totalBatches;
    private long lastBatchNanos;
    private long lastAddedA;
    private long lastRemovedA;
    private long lastSplitAttempts;
    private long lastMergeCount;
    private long lastRerootSteps;
    private long lastFallbackCount;
    private long lastFlaggedRays;
    private long lastAnchorRepairs;
    private long contactEdgesScanned;
    private long lastOrientVisited;
    private long lastOrientMaxStack;
    /** Reusable DFS stack: a 200^3 solid DFS can hold ~4M pending cells; reallocating it per edit
     * caused repeated multi-MB copies/GC and made later breaks several times slower. */
    private long[] orientStack = new long[1 << 16];
    private final int[] pageStack = new int[4096];
    private final ThreadLocal<int[]> workerPageStack = ThreadLocal.withInitial(() -> new int[4096]);
    private final ThreadLocal<byte[]> workerOpenTmp = ThreadLocal.withInitial(() -> new byte[4096]);
    private final ThreadLocal<int[]> workerVisitedList = ThreadLocal.withInitial(() -> new int[4096]);
    /** Dedicated small pool for page-parallel orientation; keeps server common pool untouched. */
    private java.util.concurrent.ForkJoinPool orientPool;

    public synchronized long lastOrientVisited() {
        return lastOrientVisited;
    }

    public synchronized long lastOrientMaxStack() {
        return lastOrientMaxStack;
    }

    public SealEngine(BinaryStarMap map) {
        this.map = map;
        this.a = new AIndex(map);
        Arrays.fill(gRoot, -1L);
    }

    public BinaryStarMap map() {
        return map;
    }

    /** Per-domain bounds helpers (the static BinaryStarMap.inBounds is the 1024 maximum layout). */
    private boolean inBounds(long p) {
        return map.contains(p);
    }

    private boolean inBounds(int x, int y, int z) {
        return map.contains(x, y, z);
    }

    private int pageBaseX(int page) {
        return (page % map.pagesX()) << 4;
    }

    private int pageBaseZ(int page) {
        return ((page / map.pagesX()) % map.pagesZ()) << 4;
    }

    private int pageBaseY(int page) {
        return ((page / map.pagesX()) / map.pagesZ()) << 4;
    }

    public synchronized long revision() {
        return revision;
    }

    // ------------------------------------------------------------------
    // A index encoding: value = (group << 35) | (armDir << 32) | memberIndex
    // ------------------------------------------------------------------
    private static long info(int group, int dir, int index) {
        return ((long) group << 35) | ((long) (dir & 7) << 32) | (index & 0xFFFFFFFFL);
    }

    private static int infoGroup(long v) {
        return (int) (v >>> 35);
    }

    private static int infoDir(long v) {
        return (int) ((v >>> 32) & 7);
    }

    private static int infoIndex(long v) {
        return (int) v;
    }

    private void ensureGroupCapacity(int id) {
        if (id >= gRoot.length) {
            int newCap = Math.max(id + 1, gRoot.length + (gRoot.length >> 1));
            int oldCap = gRoot.length;
            gRoot = Arrays.copyOf(gRoot, newCap);
            gSize = Arrays.copyOf(gSize, newCap);
            gMembers = Arrays.copyOf(gMembers, newCap);
            openValid = Arrays.copyOf(openValid, newCap);
            openFlag = Arrays.copyOf(openFlag, newCap);
            Arrays.fill(gRoot, oldCap, newCap, -1L);
        }
    }

    private int allocGroupId() {
        int id;
        while (true) {
            if (freeCount > 0) {
                id = freeIds[--freeCount];
            } else {
                id = nextGroupId++;
            }
            if (id != avoidGroupId) {
                break;
            }
            // The removed root's old id is reserved for the duration of this split; do not reuse it.
            avoidSkipped = true;
        }
        ensureGroupCapacity(id);
        return id;
    }

    private int createGroup(long root, LongList members) {
        int id = allocGroupId();
        int size = members == null ? 1 : members.size();
        gRoot[id] = root;
        gSize[id] = size;
        gMembers[id] = size > 1 ? members : null;
        openValid[id] = false;
        openFlag[id] = false;
        activeGroups++;
        return id;
    }

    private void freeGroup(int g) {
        gRoot[g] = -1L;
        gSize[g] = 0;
        gMembers[g] = null;
        openValid[g] = false;
        openFlag[g] = false;
        if (freeCount == freeIds.length) {
            freeIds = Arrays.copyOf(freeIds, freeIds.length * 2);
        }
        freeIds[freeCount++] = g;
        activeGroups--;
    }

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

    public synchronized int armDir(long p) {
        long v = a.get(p, MISSING);
        return v == MISSING ? -1 : infoDir(v);
    }

    public synchronized long rootOf(int g) {
        return (g < 0 || g >= gRoot.length) ? -1L : gRoot[g];
    }

    public synchronized long anchorOf(int g) {
        long r = rootOf(g);
        if (r < 0) {
            return -1L;
        }
        int d = armDir(r);
        if (d < 0) {
            return -1L;
        }
        long t = BinaryStarMap.offset(r, d);
        return inBounds(t) ? t : -1L;
    }

    public synchronized int sizeOf(int g) {
        return (g < 0 || g >= gSize.length) ? 0 : gSize[g];
    }

    private void setArmDir(long p, int dir) {
        long v = a.get(p, MISSING);
        if (v == MISSING) {
            throw new IllegalStateException("setArmDir on non-A " + p);
        }
        int g = infoGroup(v);
        int idx = infoIndex(v);
        a.put(p, info(g, dir, idx));
    }

    private long targetOf(long p) {
        int d = armDir(p);
        if (d < 0) {
            return -1L;
        }
        long t = BinaryStarMap.offset(p, d);
        return inBounds(t) ? t : -1L;
    }

    private long parentOf(long p, int g) {
        long t = targetOf(p);
        if (t >= 0 && groupOf(t) == g) {
            return t;
        }
        return -1L;
    }

    // ------------------------------------------------------------------
    // public group views
    // ------------------------------------------------------------------
    public synchronized List<Integer> groupIds() {
        List<Integer> out = new ArrayList<>(activeGroups);
        for (int g = 0; g < nextGroupId; g++) {
            if (gRoot[g] >= 0) {
                out.add(g);
            }
        }
        return out;
    }

    public synchronized long[] groupMembers(int g) {
        if (g < 0 || g >= gRoot.length || gRoot[g] < 0) {
            return new long[0];
        }
        LongList m = gMembers[g];
        if (m == null) {
            return new long[]{gRoot[g]};
        }
        return m.toArray();
    }

    /**
     * Visits every A cell of a group. The visitor must not modify the engine.
     */
    public synchronized boolean forEachMember(int g, java.util.function.LongPredicate visitor) {
        if (g < 0 || g >= gRoot.length || gRoot[g] < 0) {
            return true;
        }
        LongList m = gMembers[g];
        if (m == null) {
            return visitor.test(gRoot[g]);
        }
        long[] raw = m.raw();
        int n = m.size();
        for (int i = 0; i < n; i++) {
            if (!visitor.test(raw[i])) {
                return false;
            }
        }
        return true;
    }

    /** True iff G's boundary B_G contains a PASSABLE cell (i.e. G is OPEN). */
    public synchronized boolean isOpen(int g) {
        if (g < 0 || g >= gRoot.length || gRoot[g] < 0) {
            return false;
        }
        if (openValid[g]) {
            return openFlag[g];
        }
        // Scan cached per-cell open-boundary contributions. Dense pages cache c(p) (0..6) in a
        // side byte array; baseline/exact paths fill it while visiting neighbours. If a cell is
        // stale/sparse, recompute its six-neighbour contribution and cache it where possible.
        // Open groups exit at the first positive contribution; sealed huge groups scan bytes
        // only, not neighbour graphs (the old O(6|G|) hash walk took ~240 ms per query on W03).
        LongList m = gMembers[g];
        if (m == null) {
            int c = contribution(gRoot[g]);
            a.setContrib(gRoot[g], c);
            openFlag[g] = c > 0;
            openValid[g] = true;
            return openFlag[g];
        }
        long[] raw = m.raw();
        for (int i = 0; i < m.size(); i++) {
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
            long n = BinaryStarMap.offset(p, d);
            if (!inBounds(n)) {
                c++; // open vacuum outside the domain
                continue;
            }
            int ng = groupOf(n);
            if (ng >= 0) {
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

    /** Computes the whole-group boundary B_G = N6(A_G) \\ A_G once (from A, not from the tree). */
    public synchronized Boundary boundaryOf(int g) {
        Boundary b = new Boundary();
        if (g < 0 || g >= gRoot.length || gRoot[g] < 0) {
            b.cells = new long[0];
            return b;
        }
        LongSet out = new LongSet(Math.max(16, Math.min(gSize[g] * 2, 1 << 22)));
        LongList m = gMembers[g];
        if (m == null) {
            collectBoundary(gRoot[g], g, out);
        } else {
            long[] raw = m.raw();
            for (int i = 0; i < m.size(); i++) {
                collectBoundary(raw[i], g, out);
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

    private void collectBoundary(long p, int g, LongSet out) {
        for (int d = 0; d < 6; d++) {
            long n = BinaryStarMap.offset(p, d);
            if (!inBounds(n)) {
                continue;
            }
            if (groupOf(n) != g) {
                out.add(n);
            }
        }
    }

    /** Groups whose A is 6-adjacent to the given cell (for non-A boundary queries). */
    public synchronized int[] groupsTouching(long p) {
        int[] tmp = new int[6];
        int n = 0;
        for (int d = 0; d < 6; d++) {
            long q = BinaryStarMap.offset(p, d);
            if (!inBounds(q)) {
                continue;
            }
            int g = groupOf(q);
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
     * Rebuilds A/group/tree indexes from the current StarMap. Used after loading a full
     * baseline and as an exact oracle/fallback. O(number of candidate A cells + |A|).
     */
    public synchronized void rebuildIndexFromMap() {
        a.clear();
        Arrays.fill(openValid, false);
        Arrays.fill(openFlag, false);
        for (int g = 0; g < nextGroupId; g++) {
            gRoot[g] = -1L;
            gSize[g] = 0;
            gMembers[g] = null;
        }
        freeCount = 0;
        nextGroupId = 0;
        activeGroups = 0;
        Arrays.fill(gRoot, -1L);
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
        a.put(start, info(g, DIR_NONE, 0));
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
                        a.put(n, info(g, DIR_NONE, comp.size()));
                        comp.add(n);
                        queue.add(n);
                    } else {
                        long n = BinaryStarMap.offset(p, d);
                        if (!inBounds(n)) {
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
                        a.put(n, info(g, DIR_NONE, comp.size()));
                        comp.add(n);
                        queue.add(n);
                    }
                }
            } else {
                for (int d = 0; d < 6; d++) {
                    long n = BinaryStarMap.offset(p, d);
                    if (!inBounds(n)) {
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
                    a.put(n, info(g, DIR_NONE, comp.size()));
                    comp.add(n);
                    queue.add(n);
                }
            }
            a.setContrib(p, openForP);
            totalOpen += openForP;
        }
        openFlag[g] = totalOpen > 0;
        openValid[g] = true;
        gRoot[g] = -1L;
        gSize[g] = comp.size();
        gMembers[g] = comp.size() > 1 ? comp : null;
        // choose a boundary-accessible root near the component centroid, then orient a BFS tree
        // towards it. For solid volumes this keeps the tree balanced around the centre.
        long sumX = 0, sumY = 0, sumZ = 0;
        for (int i = 0; i < comp.size(); i++) {
            long p = comp.get(i);
            sumX += BinaryStarMap.px(p);
            sumY += BinaryStarMap.py(p);
            sumZ += BinaryStarMap.pz(p);
        }
        double cxAvg = (double) sumX / comp.size();
        double cyAvg = (double) sumY / comp.size();
        double czAvg = (double) sumZ / comp.size();
        long root = -1L;
        long rootAnchor = -1L;
        {
            // Find the cell nearest the centroid (one cheap arithmetic pass, no neighbour probes),
            // then walk straight through A until the component ends: the last cell before leaving
            // is boundary-accessible with an external B anchor. For solid volumes this lands on a
            // face centre near the centroid, replacing ~hundreds of thousands of per-cell boundary
            // probes (a measured JFR hot spot in baseline construction).
            long nearest = -1L;
            long bestDist = Long.MAX_VALUE;
            for (int i = 0; i < comp.size(); i++) {
                long p = comp.get(i);
                long dx = BinaryStarMap.px(p) - Math.round(cxAvg);
                long dy = BinaryStarMap.py(p) - Math.round(cyAvg);
                long dz = BinaryStarMap.pz(p) - Math.round(czAvg);
                long dist = dx * dx + dy * dy + dz * dz;
                if (dist < bestDist || (dist == bestDist && p < nearest)) {
                    bestDist = dist;
                    nearest = p;
                }
            }
            for (int d = 0; d < 6 && root < 0; d++) {
                long cur = nearest;
                while (true) {
                    long n = BinaryStarMap.offset(cur, d);
                    if (!inBounds(n)) {
                        break;
                    }
                    if (groupOf(n) != g) {
                        root = cur;
                        rootAnchor = n;
                        break;
                    }
                    cur = n;
                }
            }
            // Generic fallback for exotic shapes (e.g. a straight ray leaves the domain).
            for (int i = 0; i < comp.size() && root < 0; i++) {
                long p = comp.get(i);
                for (int d = 0; d < 6; d++) {
                    long n = BinaryStarMap.offset(p, d);
                    if (!inBounds(n)) {
                        continue;
                    }
                    if (groupOf(n) != g) {
                        root = p;
                        rootAnchor = n;
                        break;
                    }
                }
            }
        }
        if (root < 0) {
            // Should not happen for a finite star-closed group; fall back to first cell.
            root = comp.get(0);
            rootAnchor = BinaryStarMap.offset(root, 0);
        }
        gRoot[g] = root;
        int rootDir = BinaryStarMap.dirBetween(root, rootAnchor);
        if (rootDir < 0) {
            rootDir = 0;
        }
        long rootValue = a.get(root, MISSING);
        if (rootValue != MISSING) {
            a.put(root, info(g, rootDir, infoIndex(rootValue)));
        } else {
            setArmDir(root, rootDir);
        }
        // BFS from root; DIR_NONE marks unvisited in aInfo
        bfsOrientDense(comp, g, root);
        // any unvisited cell (should not happen) -> reattach directly to root
        if (lastOrientVisited != comp.size()) {
            for (int i = 0; i < comp.size(); i++) {
                long p = comp.get(i);
                if (armDir(p) == DIR_NONE) {
                    setArmDir(p, BinaryStarMap.dirBetween(p, root));
                }
            }
        }
        activeGroups++;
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

    public static final class BatchResult {
        public int changes;
        public int actualToggles;
        public int addedA;
        public int removedA;
        public int splitAttempts;
        public int merges;
        public int rerootSteps;
        public int anchorRepairs;
        public long nanos;
        public int groupsAfter;
        public int aAfter;
        public long splitCutNanos;
        public long contactScanNanos;
        public long mergeNanos;
        public long additionNanos;
        public boolean fallbackUsed;
        public String fallbackReason;
        public long debugPass1Nanos;
        public long debugRootNanos;
        public long debugBfsNanos;
        public long debugDefensiveNanos;
        public long debugFastR0Nanos;
        public long debugFastRootNanos;
        public long debugFastOrientNanos;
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

        // Candidate star-closure cells: union of old and new axis rays through every toggled cell.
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
        result.changes = changes.size();

        LongList plus = new LongList();
        LongList minus = new LongList();
        candidates.forEach(p -> {
            boolean oldA = a.containsKey(p);
            boolean newA = map.isStarClosed(p);
            if (newA && !oldA) {
                plus.add(p);
            } else if (oldA && !newA) {
                minus.add(p);
            }
            return true;
        });
        result.addedA = plus.size();
        result.removedA = minus.size();
        lastFlaggedRays += candidates.size();
        lastAddedA += plus.size();
        lastRemovedA += minus.size();

        // Snapshot sealed-group cache facts before mutation. A batch that only creates barriers
        // (all toggles target BARRIER, no new A) cannot create a new PASSABLE non-A boundary, and
        // removing A to BARRIER cannot open a previously SEALED group. If the old group keeps its
        // identity and all surviving members, its SEALED verdict stays valid in O(1): this avoids a
        // ~22 ms cached-c scan on the next query after a single interior placement in a 7.7M group.
        final int oldNextGroupId = nextGroupId;
        final boolean[] wasOpenValid = Arrays.copyOf(openValid, oldNextGroupId);
        final boolean[] wasOpenFlag = Arrays.copyOf(openFlag, oldNextGroupId);
        final int[] oldSizeSnapshot = Arrays.copyOf(gSize, oldNextGroupId);
        final int[] minusCountByGroup = new int[oldNextGroupId];
        for (int i = 0; i < minus.size(); i++) {
            int og = groupOf(minus.get(i));
            if (og >= 0 && og < oldNextGroupId) {
                minusCountByGroup[og]++;
            }
        }
        boolean allBarrierToggles = plus.isEmpty();
        if (allBarrierToggles) {
            for (EngineChange c : toggles) {
                if (!c.barrier) {
                    allBarrierToggles = false;
                    break;
                }
            }
        }

        // Invalidate open-boundary caches. Structural changes can only alter c(p) for cells in
        // toggles/plus/minus or their six neighbours (membership/class of a neighbour); open verdicts
        // are conservatively unknown for the batch and recomputed (from cached c) on demand, while
        // baseline/exact reconstruction seeds them directly.
        Arrays.fill(openValid, false);
        Arrays.fill(openFlag, false);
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
            // Deletions first (tree cut + B∩A closure; large removals use exact R0 + tree rebuild).
            if (!minus.isEmpty()) {
                removeA(minus, result);
            }
            // Then additions (new trees first, then B∩A closure).
            if (!plus.isEmpty()) {
                addA(plus, result);
            }
            // Final safety: repair anchor targets that became A (root-anchor invalidation).
            // (addA already repairs groups involved in its closure; this catches any remaining group.)
            repairInvalidRootsForAllAffected(result);
        } catch (RuntimeException ex) {
            // Tree/index inconsistency fallback: the StarMap itself already holds the exact new
            // binary classes; rebuild the entire A/group/tree index from it. The published result is
            // then exact, never a partial candidate forest. (Plugin auto-audit verifies after.)
            result.fallbackUsed = true;
            result.fallbackReason = ex.toString();
            lastFallbackCount++;
            rebuildIndexFromMap();
        }
        if (allBarrierToggles && !result.fallbackUsed) {
            for (int g = 0; g < oldNextGroupId; g++) {
                if (!wasOpenValid[g] || wasOpenFlag[g] || gRoot[g] < 0) {
                    continue;
                }
                int expected = oldSizeSnapshot[g] - minusCountByGroup[g];
                LongList m = gMembers[g];
                int actual = m == null ? (gRoot[g] >= 0 ? 1 : 0) : m.size();
                if (gSize[g] == expected && actual == expected) {
                    openValid[g] = true;
                    openFlag[g] = false;
                }
            }
        }
        if (result.debugFastOrientNanos > 0 || result.debugFastRootNanos > 0
                || result.debugFastR0Nanos > 0) {
            result.splitCutNanos = result.debugFastR0Nanos + result.debugFastRootNanos
                    + result.debugFastOrientNanos;
        }
        revision++;
        totalBatches++;
        result.nanos = System.nanoTime() - t0;
        result.groupsAfter = activeGroups;
        result.aAfter = a.size();
        lastBatchNanos = result.nanos;
        lastSplitAttempts += result.splitAttempts;
        lastMergeCount += result.merges;
        lastRerootSteps += result.rerootSteps;
        lastAnchorRepairs += result.anchorRepairs;
        return result;
    }

    /**
     * Collects all cells whose star-closure may change when x toggles: x itself, and the
     * passable cells on each of the six axis rays from x up to the first barrier.
     */
    /**
     * @param placement true when the toggled cell becomes a BARRIER (block placed). A ray through
     *                  open vacuum with no barrier before the domain boundary cannot contribute a
     *                  newly star-closed cell: for every cell on that ray the same axis direction
     *                  still reaches the open boundary, so it cannot be A before or after. Skipping
     *                  such rays keeps open-air building O(local) instead of adding up to ~3k
     *                  distant candidates per placed block. Barrier removals keep the full rays
     *                  (cells may lose star-closure even when the ray ends at the boundary).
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
            if (placement) {
                // First confirm that there is a barrier somewhere before the domain boundary.
                int tx = x + dx, ty = y + dy, tz = z + dz;
                boolean barrierAhead = false;
                while (inBounds(tx, ty, tz)) {
                    if (map.isBarrier(BinaryStarMap.pack(tx, ty, tz))) {
                        barrierAhead = true;
                        break;
                    }
                    tx += dx;
                    ty += dy;
                    tz += dz;
                }
                if (!barrierAhead) {
                    continue;
                }
            }
            int cx = x + dx, cy = y + dy, cz = z + dz;
            while (inBounds(cx, cy, cz)) {
                long p = BinaryStarMap.pack(cx, cy, cz);
                if (map.isBarrier(p)) {
                    break;
                }
                out.add(p);
                cx += dx;
                cy += dy;
                cz += dz;
            }
        }
    }

    private void invalidateContribAround(long p) {
        a.invalidateContrib(p);
        for (int d = 0; d < 6; d++) {
            long q = BinaryStarMap.offset(p, d);
            if (inBounds(q)) {
                a.invalidateContrib(q);
            }
        }
    }

    // ------------------------------------------------------------------
    // deletion: tree cut + B∩A closure
    // ------------------------------------------------------------------
    private void removeA(LongList minus, BatchResult result) {
        // Group removed A cells by old group.
        Map<Integer, LongList> byGroup = new HashMap<>();
        for (int i = 0; i < minus.size(); i++) {
            long p = minus.get(i);
            int g = groupOf(p);
            if (g >= 0) {
                byGroup.computeIfAbsent(g, k -> new LongList()).add(p);
            }
        }
        for (Map.Entry<Integer, LongList> e : byGroup.entrySet()) {
            int g = e.getKey();
            LongList d = e.getValue();
            if (shouldUseExactRemoval(g, d)) {
                if (!tryFastReconnect(g, d, result)) {
                    exactSplitGroup(g, d, result);
                }
            } else {
                splitGroup(g, d, result);
            }
        }
        // Any leftover removed cell that was not in A: nothing to do.
    }

    /**
     * Performance fallback for large removals / removed roots in large groups: use the exact R0
     * multi-source BFS to determine components, then rebuild each component's tree in one BFS
     * pass. This avoids per-candidate subtree enumeration + contact closure when a huge tree-cut
     * would otherwise churn millions of A entries. Semantics are identical (exact components);
     * small/typical edits keep the primary tree path.
     */
    private boolean shouldUseExactRemoval(int g, LongList D) {
        if (g < 0 || g >= gRoot.length || gRoot[g] < 0) {
            return false;
        }
        // Full-page reconnect visits the whole group. For moderate groups the tree-cut path is
        // usually cheaper (it only walks the affected candidate subtrees); reserve the O(|G|)
        // R0+page rebuild for genuinely large groups (200^3 shell / W03 and beyond).
        if (gSize[g] < 100_000) {
            return false;
        }
        if (D.size() >= 24) {
            return true;
        }
        return D.size() > 0 && gRoot[g] >= 0 && containsCell(D, gRoot[g]);
    }

    private static boolean containsCell(LongList list, long p) {
        for (int i = 0; i < list.size(); i++) {
            if (list.get(i) == p) {
                return true;
            }
        }
        return false;
    }

    private void exactSplitGroup(int g, LongList D, BatchResult result) {
        long t0 = System.nanoTime();
        R0Result r0 = r0AfterRemoval(g, D, true);
        result.splitCutNanos += System.nanoTime() - t0;
        long oldRoot = gRoot[g];
        int oldActive = activeGroups;
        // Remove D from the A index. If D is the whole group, no components remain.
        for (int i = 0; i < D.size(); i++) {
            a.remove(D.get(i));
        }
        // retire the old group id but keep it reserved until all new component groups are built
        gRoot[g] = -1L;
        gSize[g] = 0;
        gMembers[g] = null;
        activeGroups--;
        if (r0.components.isEmpty()) {
            pushFreeId(g);
            result.groupsAfter = activeGroups;
            return;
        }
        // Build each component group + tree. Use a fresh group id (old g remains reserved).
        LongList oldMembers = null;
        for (LongList comp : r0.components) {
            int ng = allocGroupId();
            int n = comp.size();
            long tp1 = System.nanoTime();
            // install group id + sentinel dir + indexes
            for (int i = 0; i < n; i++) {
                a.put(comp.get(i), info(ng, DIR_NONE, i));
            }
            result.debugPass1Nanos += System.nanoTime() - tp1;
            // Pick a boundary-accessible root cheaply. R0 component lists start at a seed adjacent
            // to a removed cell (a B cell now) for split components, and old member order starts
            // near the old root for a connected remainder; the first cell with a neighbour outside
            // the new group is normally found immediately. Avoid scanning every cell's six
            // neighbours (that was a large fraction of the rebuild cost for 7.7M-cell groups).
            long root = centroidFaceRoot(comp, ng);
            long anchor = root >= 0 ? boundaryAnchor(root, ng) : -1L;
            long troot = System.nanoTime();
            for (int i = 0; i < n && root < 0; i++) {
                long p = comp.get(i);
                for (int d = 0; d < 6; d++) {
                    long q = BinaryStarMap.offset(p, d);
                    if (!inBounds(q)) {
                        continue;
                    }
                    if (groupOf(q) != ng) {
                        root = p;
                        anchor = q;
                        break;
                    }
                }
            }
            if (root < 0) {
                root = comp.get(0);
                anchor = BinaryStarMap.offset(root, 0);
            }
            result.debugRootNanos += System.nanoTime() - troot;
            int rd = BinaryStarMap.dirBetween(root, anchor);
            if (rd < 0) {
                rd = 0;
            }
            // root is comp[0] in almost all cases; write its final value directly
            long rv = a.get(root, MISSING);
            if (rv != MISSING) {
                a.put(root, info(ng, rd, infoIndex(rv)));
            } else {
                setArmDir(root, rd);
            }
            long tbfs = System.nanoTime();
            long open = bfsOrientDense(comp, ng, root);
            result.debugBfsNanos += System.nanoTime() - tbfs;
            openFlag[ng] = open > 0;
            openValid[ng] = true;
            // Defensive only: for a valid connected component the DFS visits every cell. Avoid a
            // full second A-index scan in the common case (it was a measurable W03 cost).
            if (lastOrientVisited != n) {
                long tdef = System.nanoTime();
                for (int i = 0; i < n; i++) {
                    long p = comp.get(i);
                    if (armDir(p) == DIR_NONE) {
                        setArmDir(p, BinaryStarMap.dirBetween(p, root));
                    }
                }
                result.debugDefensiveNanos += System.nanoTime() - tdef;
            }
            gRoot[ng] = root;
            gSize[ng] = n;
            gMembers[ng] = n > 1 ? comp : null;
            activeGroups++;
        }
        pushFreeId(g);
        result.splitAttempts++;
        result.splitCutNanos += 0; // already accounted above (R0 only)
        result.groupsAfter = activeGroups;
        lastAnchorRepairs += 0;
    }

    /**
     * Fast path for a large deletion whose remainder is still one connected component:
     * keep the old group id/members (swap-remove only D), choose a root, and re-orient the old
     * tree with a page-local DFS. Unlike the generic exact rebuild this does not relabel 7.7M A
     * cells or rebuild the member list; all pages are dense arrays and the DFS uses an int[4096]
     * local stack per 16^3 page. Returns false when R0 proves a real split (caller runs the exact
     * multi-component rebuild); if a pathological sparse-page layout is encountered after D was
     * detached, it falls back to a full index rebuild so correctness is never sacrificed.
     */
    private boolean tryFastReconnect(int g, LongList D, BatchResult result) {
        long t0 = System.nanoTime();
        R0Result r0 = r0ConnectivityOnly(g, D);
        result.debugFastR0Nanos += System.nanoTime() - t0;
        if (!r0.connected || r0.firstSeed < 0) {
            return false;
        }
        long tDetach = System.nanoTime();
        for (int i = 0; i < D.size(); i++) {
            long p = D.get(i);
            if (isA(p) && groupOf(p) == g) {
                detachCell(p, g);
            }
        }
        if (gRoot[g] < 0) {
            result.splitCutNanos += System.nanoTime() - tDetach;
            result.splitAttempts++;
            return true;
        }
        long root = centroidFaceRoot(gMembers[g], g);
        result.debugFastRootNanos += System.nanoTime() - tDetach;
        long anchor = root >= 0 ? boundaryAnchor(root, g) : -1L;
        if (root < 0) {
            root = gRoot[g];
            if (!isA(root) || groupOf(root) != g) {
                root = r0.firstSeed;
            }
            if (!isA(root) || groupOf(root) != g) {
                // search the member list once for a boundary cell (defensive)
                LongList m = gMembers[g];
                root = -1L;
                if (m != null) {
                    long[] raw = m.raw();
                    for (int i = 0; i < m.size(); i++) {
                        long p = raw[i];
                        if (boundaryAnchor(p, g) >= 0) {
                            root = p;
                            break;
                        }
                    }
                }
                if (root < 0) {
                    rebuildIndexFromMap();
                    result.fallbackUsed = true;
                    result.fallbackReason = "fast-reconnect root not found";
                    return true;
                }
            }
            anchor = root >= 0 ? boundaryAnchor(root, g) : -1L;
        }
        if (anchor < 0) {
            rebuildIndexFromMap();
            result.fallbackUsed = true;
            result.fallbackReason = "fast-reconnect anchor not found";
            return true;
        }
        int rootDir = BinaryStarMap.dirBetween(root, anchor);
        if (rootDir < 0) {
            rootDir = 0;
        }
        gRoot[g] = root;

        long tOrient = System.nanoTime();
        // Fastest path: pages are locally connected (solid rooms/shells). One page-level DFS pass
        // over the group, parallel across pages. Curved/holed large groups where a page splits into
        // several local components return null here and use the component-level algorithm below.
        long[] simple = tryPageLevelOrient(g, root, rootDir);
        if (simple != null) {
            result.debugFastOrientNanos += System.nanoTime() - tOrient;
            openFlag[g] = simple[0] > 0;
            openValid[g] = true;
            result.splitAttempts++;
            if (simple[1] != gSize[g]) {
                rebuildIndexFromMap();
                result.fallbackUsed = true;
                result.fallbackReason = "fast-reconnect page visited " + simple[1] + " != size " + gSize[g];
                return true;
            }
            return true;
        }
        int rootPage = a.pageOf(root);
        long[] rootArr = a.forceDense(rootPage);
        byte[] rootC = a.contribPage(rootPage);
        if (rootArr == null || rootC == null) {
            rebuildIndexFromMap();
            result.fallbackUsed = true;
            result.fallbackReason = "fast-reconnect sparse root page";
            return true;
        }
        // Phase 0: discover every dense page of group g through cross-page boundary edges.
        byte[] pageQueued = new byte[262144];
        int[] pages = new int[8192];
        int pageCount = 0;
        pageQueued[rootPage] = 1;
        pages[pageCount++] = rootPage;
        int scanHead = 0;
        while (scanHead < pageCount) {
            int page = pages[scanHead++];
            long[] arr = a.forceDense(page);
            if (arr == null) {
                rebuildIndexFromMap();
                result.fallbackUsed = true;
                result.fallbackReason = "fast-reconnect sparse page " + page;
                return true;
            }
            int baseX = pageBaseX(page);
            int baseZ = pageBaseZ(page);
            int baseY = pageBaseY(page);
            for (int d = 0; d < 6; d++) {
                for (int u = 0; u < 16; u++) {
                    for (int v = 0; v < 16; v++) {
                        int lx, ly, lz;
                        if (d == 0) { lx = 15; ly = u; lz = v; }
                        else if (d == 1) { lx = 0; ly = u; lz = v; }
                        else if (d == 2) { lx = u; ly = 15; lz = v; }
                        else if (d == 3) { lx = u; ly = 0; lz = v; }
                        else if (d == 4) { lx = u; ly = v; lz = 15; }
                        else { lx = u; ly = v; lz = 0; }
                        int li = lx | (lz << 4) | (ly << 8);
                        long av = arr[li];
                        if (av == -1L || infoGroup(av) != g) {
                            continue;
                        }
                        long p = BinaryStarMap.pack(baseX + lx, baseY + ly, baseZ + lz);
                        long q = BinaryStarMap.offset(p, d);
                        if (!inBounds(q)) {
                            continue;
                        }
                        long qv = a.get(q, MISSING);
                        if (qv == MISSING || infoGroup(qv) != g) {
                            continue;
                        }
                        int qp = a.pageOf(q);
                        if (qp == page || pageQueued[qp] != 0) {
                            continue;
                        }
                        if (a.forceDense(qp) == null || a.contribPage(qp) == null) {
                            rebuildIndexFromMap();
                            result.fallbackUsed = true;
                            result.fallbackReason = "fast-reconnect sparse neighbour page";
                            return true;
                        }
                        pageQueued[qp] = 1;
                        if (pageCount == pages.length) {
                            pages = java.util.Arrays.copyOf(pages, pages.length << 1);
                        }
                        pages[pageCount++] = qp;
                    }
                }
            }
        }
        final int pgN = pageCount;
        final int gg = g;
        final int[] pagesF = pages;
        final int[] pageTask = new int[262144];
        java.util.Arrays.fill(pageTask, -1);
        for (int i = 0; i < pgN; i++) {
            pageTask[pagesF[i]] = i;
        }
        final int[] pageTaskF = pageTask;
        final long[][] compEntries = new long[pgN][];
        final int[] compCounts = new int[pgN];
        final boolean[] failedPg = new boolean[pgN];

        // Phase A: label local connected components of group g inside every page (parallel).
        java.util.stream.IntStream.range(0, pgN).parallel().forEach(idx -> {
            int page = pagesF[idx];
            long[] arr = a.forceDense(page);
            byte[] cArr = a.contribPage(page);
            java.util.Arrays.fill(cArr, (byte) -2);
            long[] entries = new long[63];
            int n = 0;
            int baseX = pageBaseX(page);
            int baseZ = pageBaseZ(page);
            int baseY = pageBaseY(page);
            int[] stack = workerPageStack.get();
            for (int li = 0; li < 4096; li++) {
                long v = arr[li];
                if (v == -1L || infoGroup(v) != gg || cArr[li] != -2) {
                    continue;
                }
                if (n >= 63) {
                    failedPg[idx] = true;
                    return;
                }
                int cid = n + 1;
                int lx0 = li & 15;
                int lz0 = (li >>> 4) & 15;
                int ly0 = (li >>> 8) & 15;
                entries[n++] = BinaryStarMap.pack(baseX + lx0, baseY + ly0, baseZ + lz0);
                int top = 0;
                stack[top++] = li;
                cArr[li] = (byte) cid;
                while (top > 0) {
                    int cli = stack[--top];
                    int lx = cli & 15;
                    int lz = (cli >>> 4) & 15;
                    int ly = (cli >>> 8) & 15;
                    for (int d = 0; d < 6; d++) {
                        boolean cross = (d == 0 && lx == 15) || (d == 1 && lx == 0)
                                || (d == 2 && ly == 15) || (d == 3 && ly == 0)
                                || (d == 4 && lz == 15) || (d == 5 && lz == 0);
                        if (cross) {
                            continue;
                        }
                        int nli = cli + LOCAL_DELTA[d];
                        long wv = arr[nli];
                        if (wv != -1L && infoGroup(wv) == gg && cArr[nli] == -2) {
                            cArr[nli] = (byte) cid;
                            stack[top++] = nli;
                        }
                    }
                }
            }
            compEntries[idx] = java.util.Arrays.copyOf(entries, n);
            compCounts[idx] = n;
        });
        for (int i = 0; i < pgN; i++) {
            if (failedPg[i]) {
                rebuildIndexFromMap();
                result.fallbackUsed = true;
                result.fallbackReason = "fast-reconnect local component labelling failed";
                return true;
            }
        }
        int totalComps = 0;
        final int[] compBase = new int[pgN];
        for (int i = 0; i < pgN; i++) {
            compBase[i] = totalComps;
            totalComps += compCounts[i];
        }
        if (totalComps == 0) {
            rebuildIndexFromMap();
            result.fallbackUsed = true;
            result.fallbackReason = "fast-reconnect no local components";
            return true;
        }
        final int[] compPage = new int[totalComps];
        final int[] compCid = new int[totalComps];
        final long[] compEntry = new long[totalComps];
        int ci = 0;
        for (int i = 0; i < pgN; i++) {
            long[] es = compEntries[i];
            for (int k = 0; k < compCounts[i]; k++) {
                compPage[ci] = pagesF[i];
                compCid[ci] = k + 1;
                compEntry[ci] = es[k];
                ci++;
            }
        }
        byte rootByte = a.contribPage(rootPage)[AIndex.localOf(root)];
        int rootCid = rootByte & 63;
        if (rootCid <= 0) {
            rebuildIndexFromMap();
            result.fallbackUsed = true;
            result.fallbackReason = "fast-reconnect root local component missing";
            return true;
        }
        final int rootComp = compBase[pageTaskF[rootPage]] + rootCid - 1;

        // Build a spanning tree over local components using actual cross-page boundary edges.
        final boolean[] compSeen = new boolean[totalComps];
        final long[] compParentCell = new long[totalComps];
        final long[] compEntryCell = new long[totalComps];
        int[] cq = new int[totalComps];
        int cqh = 0, cqt = 0;
        compSeen[rootComp] = true;
        compEntryCell[rootComp] = root;
        compParentCell[rootComp] = root;
        cq[cqt++] = rootComp;
        while (cqh < cqt) {
            int comp = cq[cqh++];
            int page = compPage[comp];
            int cid = compCid[comp];
            long[] arr = a.forceDense(page);
            byte[] cArr = a.contribPage(page);
            int baseX = pageBaseX(page);
            int baseZ = pageBaseZ(page);
            int baseY = pageBaseY(page);
            for (int d = 0; d < 6; d++) {
                for (int u = 0; u < 16; u++) {
                    for (int v = 0; v < 16; v++) {
                        int lx, ly, lz;
                        if (d == 0) { lx = 15; ly = u; lz = v; }
                        else if (d == 1) { lx = 0; ly = u; lz = v; }
                        else if (d == 2) { lx = u; ly = 15; lz = v; }
                        else if (d == 3) { lx = u; ly = 0; lz = v; }
                        else if (d == 4) { lx = u; ly = v; lz = 15; }
                        else { lx = u; ly = v; lz = 0; }
                        int li = lx | (lz << 4) | (ly << 8);
                        long av = arr[li];
                        if (av == -1L || infoGroup(av) != gg || (cArr[li] & 63) != cid) {
                            continue;
                        }
                        long p = BinaryStarMap.pack(baseX + lx, baseY + ly, baseZ + lz);
                        long q = BinaryStarMap.offset(p, d);
                        if (!inBounds(q)) {
                            continue;
                        }
                        long qv = a.get(q, MISSING);
                        if (qv == MISSING || infoGroup(qv) != gg) {
                            continue;
                        }
                        int qp = a.pageOf(q);
                        int qpt = pageTaskF[qp];
                        if (qpt < 0) {
                            continue;
                        }
                        byte qc = a.contribPage(qp)[AIndex.localOf(q)];
                        int qcid = qc & 63;
                        if (qcid <= 0) {
                            continue;
                        }
                        int qcomp = compBase[qpt] + qcid - 1;
                        if (!compSeen[qcomp]) {
                            compSeen[qcomp] = true;
                            compParentCell[qcomp] = p;
                            compEntryCell[qcomp] = q;
                            cq[cqt++] = qcomp;
                        }
                    }
                }
            }
        }
        for (int i = 0; i < totalComps; i++) {
            if (!compSeen[i]) {
                rebuildIndexFromMap();
                result.fallbackUsed = true;
                result.fallbackReason = "fast-reconnect component graph disconnected";
                return true;
            }
        }

        // Phase B: orient every local component independently (parallel, disjoint cells).
        final int totalF = totalComps;
        final int rootCompF = rootComp;
        final int rootDirF = rootDir;
        final int[] compPageF = compPage;
        final int[] compCidF = compCid;
        final long[] compEntryF = compEntry;
        final long[] compParentF = compParentCell;
        final long[] compEntryCellF = compEntryCell;
        final long[] compOpen = new long[totalF];
        final int[] compVisited = new int[totalF];
        final boolean[] failedComp = new boolean[totalF];
        java.util.stream.IntStream.range(0, totalF).parallel().forEach(idx -> {
            int page = compPageF[idx];
            int cid = compCidF[idx];
            long entry = compEntryCellF[idx];
            long parent = compParentF[idx];
            long[] arr = a.forceDense(page);
            byte[] cArr = a.contribPage(page);
            int baseX = pageBaseX(page);
            int baseZ = pageBaseZ(page);
            int baseY = pageBaseY(page);
            int eli = AIndex.localOf(entry);
            long ev = arr[eli];
            if (ev == -1L || infoGroup(ev) != gg) {
                failedComp[idx] = true;
                return;
            }
            int edir = idx == rootCompF ? rootDirF : BinaryStarMap.dirBetween(entry, parent);
            if (edir < 0) {
                failedComp[idx] = true;
                return;
            }
            arr[eli] = info(gg, edir, infoIndex(ev));
            cArr[eli] = (byte) (cid | 64);
            int[] stack = workerPageStack.get();
            byte[] openTmp = workerOpenTmp.get();
            int[] visitedList = workerVisitedList.get();
            int vn = 0;
            int top = 0;
            stack[top++] = eli;
            long open = 0;
            while (top > 0) {
                int li = stack[--top];
                visitedList[vn++] = li;
                int lx = li & 15;
                int lz = (li >>> 4) & 15;
                int ly = (li >>> 8) & 15;
                long p = BinaryStarMap.pack(baseX + lx, baseY + ly, baseZ + lz);
                int openForP = 0;
                for (int d = 0; d < 6; d++) {
                    boolean cross = (d == 0 && lx == 15) || (d == 1 && lx == 0)
                            || (d == 2 && ly == 15) || (d == 3 && ly == 0)
                            || (d == 4 && lz == 15) || (d == 5 && lz == 0);
                    if (!cross) {
                        int nli = li + LOCAL_DELTA[d];
                        long wv = arr[nli];
                        if (wv == -1L) {
                            if (map.isPassable(p + PACK_DELTA[d])) {
                                openForP++;
                            }
                        } else if (infoGroup(wv) == gg) {
                            byte cv = cArr[nli];
                            if ((cv & 63) == cid && (cv & 64) == 0) {
                                cArr[nli] = (byte) (cid | 64);
                                arr[nli] = info(gg, DIR_OPP[d], infoIndex(wv));
                                stack[top++] = nli;
                            }
                        }
                    } else {
                        long q = BinaryStarMap.offset(p, d);
                        if (!inBounds(q)) {
                            openForP++;
                            continue;
                        }
                        long qv = a.get(q, MISSING);
                        if (qv == MISSING && map.isPassable(q)) {
                            openForP++;
                        }
                    }
                }
                openTmp[li] = (byte) openForP;
                open += openForP;
            }
            for (int i = 0; i < vn; i++) {
                int li = visitedList[i];
                cArr[li] = openTmp[li];
            }
            compOpen[idx] = open;
            compVisited[idx] = vn;
        });
        for (int i = 0; i < totalF; i++) {
            if (failedComp[i]) {
                rebuildIndexFromMap();
                result.fallbackUsed = true;
                result.fallbackReason = "fast-reconnect component orientation failed";
                return true;
            }
        }
        for (int i = 0; i < pgN; i++) {
            int page = pagesF[i];
            long[] arr = a.forceDense(page);
            byte[] cArr = a.contribPage(page);
            for (int li = 0; li < 4096; li++) {
                long v = arr[li];
                if (v != -1L && infoGroup(v) == gg && cArr[li] < 0) {
                    rebuildIndexFromMap();
                    result.fallbackUsed = true;
                    result.fallbackReason = "fast-reconnect locally unvisited group cell";
                    return true;
                }
            }
        }
        long totalOpen = 0;
        long visitedCount = 0;
        for (int i = 0; i < totalF; i++) {
            totalOpen += compOpen[i];
            visitedCount += compVisited[i];
        }
        result.anchorRepairs += 0;
        result.debugFastOrientNanos += System.nanoTime() - tOrient;
        openFlag[g] = totalOpen > 0;
        openValid[g] = true;
        result.splitAttempts++;
        if (visitedCount != gSize[g]) {
            // Should be impossible after the per-page check; keep the invariant explicit.
            rebuildIndexFromMap();
            result.fallbackUsed = true;
            result.fallbackReason = "fast-reconnect visited " + visitedCount + " != size " + gSize[g];
            return true;
        }
        return true;
    }

    private long boundaryAnchor(long p, int g) {
        for (int d = 0; d < 6; d++) {
            long q = BinaryStarMap.offset(p, d);
            if (!inBounds(q)) {
                continue;
            }
            if (groupOf(q) != g) {
                return q;
            }
        }
        return -1L;
    }

    /**
     * One-pass page-level orientation for groups whose pages are locally connected. Returns
     * {totalOpen, visited}; null when a page's group cells are locally disconnected (retry with
     * the component-level algorithm) or a sparse page cannot be promoted.
     */
    private long[] tryPageLevelOrient(int g, long root, int rootDir) {
        int rootPage = a.pageOf(root);
        if (a.forceDense(rootPage) == null || a.contribPage(rootPage) == null) {
            return null;
        }
        byte[] pageQueued = new byte[262144];
        int[] pages = new int[8192];
        long[] entries = new long[8192];
        long[] parents = new long[8192];
        int pageCount = 0;
        pageQueued[rootPage] = 1;
        pages[pageCount] = rootPage;
        entries[pageCount] = root;
        parents[pageCount] = root;
        pageCount++;
        java.util.Arrays.fill(a.contribPage(rootPage), (byte) -2);
        int head = 0;
        while (head < pageCount) {
            int page = pages[head++];
            long[] arr = a.forceDense(page);
            if (arr == null) {
                return null;
            }
            int baseX = pageBaseX(page);
            int baseZ = pageBaseZ(page);
            int baseY = pageBaseY(page);
            for (int d = 0; d < 6; d++) {
                for (int u = 0; u < 16; u++) {
                    for (int v = 0; v < 16; v++) {
                        int lx, ly, lz;
                        if (d == 0) { lx = 15; ly = u; lz = v; }
                        else if (d == 1) { lx = 0; ly = u; lz = v; }
                        else if (d == 2) { lx = u; ly = 15; lz = v; }
                        else if (d == 3) { lx = u; ly = 0; lz = v; }
                        else if (d == 4) { lx = u; ly = v; lz = 15; }
                        else { lx = u; ly = v; lz = 0; }
                        int li = lx | (lz << 4) | (ly << 8);
                        long av = arr[li];
                        if (av == -1L || infoGroup(av) != g) {
                            continue;
                        }
                        long p = BinaryStarMap.pack(baseX + lx, baseY + ly, baseZ + lz);
                        long q = BinaryStarMap.offset(p, d);
                        if (!inBounds(q)) {
                            continue;
                        }
                        long qv = a.get(q, MISSING);
                        if (qv == MISSING || infoGroup(qv) != g) {
                            continue;
                        }
                        int qp = a.pageOf(q);
                        if (qp == page || pageQueued[qp] != 0) {
                            continue;
                        }
                        if (a.forceDense(qp) == null || a.contribPage(qp) == null) {
                            return null;
                        }
                        pageQueued[qp] = 1;
                        java.util.Arrays.fill(a.contribPage(qp), (byte) -2);
                        if (pageCount == pages.length) {
                            int nc = pages.length << 1;
                            pages = java.util.Arrays.copyOf(pages, nc);
                            entries = java.util.Arrays.copyOf(entries, nc);
                            parents = java.util.Arrays.copyOf(parents, nc);
                        }
                        pages[pageCount] = qp;
                        entries[pageCount] = q;
                        parents[pageCount] = p;
                        pageCount++;
                    }
                }
            }
        }
        final int n = pageCount;
        final int gg = g;
        final int rootPageF = rootPage;
        final int rootDirF = rootDir;
        final long rootF = root;
        final int[] pagesF = pages;
        final long[] entriesF = entries;
        final long[] parentsF = parents;
        final long[] openArr = new long[n];
        final int[] visitedArr = new int[n];
        final boolean[] failedArr = new boolean[n];
        try {
            orientationPool().submit(() -> java.util.stream.IntStream.range(0, n).parallel().forEach(idx -> {
                int page = pagesF[idx];
                long entry = entriesF[idx];
                long parent = parentsF[idx];
                long[] arr = a.forceDense(page);
                byte[] cArr = a.contribPage(page);
                int baseX = pageBaseX(page);
                int baseZ = pageBaseZ(page);
                int baseY = pageBaseY(page);
                int eli = AIndex.localOf(entry);
                long ev = arr[eli];
                if (ev == -1L || infoGroup(ev) != gg) {
                    failedArr[idx] = true;
                    return;
                }
                int edir = (page == rootPageF && entry == rootF)
                        ? rootDirF : BinaryStarMap.dirBetween(entry, parent);
                if (edir < 0) {
                    failedArr[idx] = true;
                    return;
                }
                arr[eli] = info(gg, edir, infoIndex(ev));
                cArr[eli] = -3;
                int[] stack = workerPageStack.get();
                int top = 0;
                stack[top++] = eli;
                int visited = 0;
                long open = 0;
                while (top > 0) {
                    int li = stack[--top];
                    visited++;
                    int lx = li & 15;
                    int lz = (li >>> 4) & 15;
                    int ly = (li >>> 8) & 15;
                    long p = BinaryStarMap.pack(baseX + lx, baseY + ly, baseZ + lz);
                    int openForP = 0;
                    for (int d = 0; d < 6; d++) {
                        boolean cross = (d == 0 && lx == 15) || (d == 1 && lx == 0)
                                || (d == 2 && ly == 15) || (d == 3 && ly == 0)
                                || (d == 4 && lz == 15) || (d == 5 && lz == 0);
                        if (!cross) {
                            int nli = li + LOCAL_DELTA[d];
                            long wv = arr[nli];
                            if (wv == -1L) {
                                if (map.isPassable(p + PACK_DELTA[d])) {
                                    openForP++;
                                }
                            } else if (infoGroup(wv) == gg && cArr[nli] == -2) {
                                cArr[nli] = -3;
                                arr[nli] = info(gg, DIR_OPP[d], infoIndex(wv));
                                stack[top++] = nli;
                            }
                        } else {
                            long q = BinaryStarMap.offset(p, d);
                            if (!inBounds(q)) {
                                openForP++;
                                continue;
                            }
                            long qv = a.get(q, MISSING);
                            if (qv == MISSING && map.isPassable(q)) {
                                openForP++;
                            }
                        }
                    }
                    cArr[li] = (byte) openForP;
                    open += openForP;
                }
                visitedArr[idx] = visited;
                openArr[idx] = open;
                for (int li = 0; li < 4096; li++) {
                    long v = arr[li];
                    if (v != -1L && infoGroup(v) == gg && cArr[li] < 0) {
                        failedArr[idx] = true;
                        return;
                    }
                }
            })).join();
        } catch (RuntimeException ex) {
            return null;
        }
        long totalOpen = 0;
        long visited = 0;
        for (int i = 0; i < n; i++) {
            if (failedArr[i]) {
                return null;
            }
            totalOpen += openArr[i];
            visited += visitedArr[i];
        }
        if (visited != gSize[g]) {
            return null;
        }
        return new long[]{totalOpen, visited};
    }

    private java.util.concurrent.ForkJoinPool orientationPool() {
        if (orientPool == null) {
            int parallelism = Math.max(1, Math.min(4, Runtime.getRuntime().availableProcessors() / 2));
            orientPool = new java.util.concurrent.ForkJoinPool(parallelism);
        }
        return orientPool;
    }

    /**
     * Chooses a boundary-accessible root near the centroid, preferring a face-centre of the
     * component's bounding box (six candidates). For solid volumes this lands on a face centre
     * (not a corner or an interior hole edge), which keeps the DFS tree path-like and makes later
     * single-cell edits cut only small subtrees. Returns -1 when no candidate face centre is A.
     */
    private long centroidFaceRoot(LongList comp, int g) {
        if (comp == null || comp.isEmpty()) {
            return -1L;
        }
        long minX = Integer.MAX_VALUE, minY = Integer.MAX_VALUE, minZ = Integer.MAX_VALUE;
        long maxX = Integer.MIN_VALUE, maxY = Integer.MIN_VALUE, maxZ = Integer.MIN_VALUE;
        long sumX = 0, sumY = 0, sumZ = 0;
        long[] raw = comp.raw();
        int n = comp.size();
        for (int i = 0; i < n; i++) {
            long p = raw[i];
            int x = BinaryStarMap.px(p), y = BinaryStarMap.py(p), z = BinaryStarMap.pz(p);
            if (x < minX) minX = x;
            if (x > maxX) maxX = x;
            if (y < minY) minY = y;
            if (y > maxY) maxY = y;
            if (z < minZ) minZ = z;
            if (z > maxZ) maxZ = z;
            sumX += x;
            sumY += y;
            sumZ += z;
        }
        int cx = (int) Math.round((double) sumX / n);
        int cy = (int) Math.round((double) sumY / n);
        int cz = (int) Math.round((double) sumZ / n);
        int[][] cand = {
                {cx, (int) maxY, cz}, {cx, (int) minY, cz},
                {cx, cy, (int) maxZ}, {cx, cy, (int) minZ},
                {(int) maxX, cy, cz}, {(int) minX, cy, cz}
        };
        for (int[] c : cand) {
            if (!inBounds(c[0], c[1], c[2])) {
                continue;
            }
            long p = BinaryStarMap.pack(c[0], c[1], c[2]);
            if (!isA(p) || (g >= 0 && groupOf(p) != g)) {
                continue;
            }
            if (boundaryAnchor(p, g) >= 0) {
                return p;
            }
        }
        return -1L;
    }

    private static final int[] DIR_OPP = {1, 0, 3, 2, 5, 4};
    private static final int[] LOCAL_DELTA = {1, -1, 256, -256, 16, -16};
    private static final long[] PACK_DELTA = {1L, -1L, 1L << 20, -(1L << 20), 1L << 10, -(1L << 10)};

    /**
     * Orient a tree over a component whose cells already carry (group=g, DIR_NONE, index) in the
     * A index. Dense page-local neighbourhoods are traversed with direct array accesses and packed
     * coordinate deltas; only page-boundary edges take the generic offset/lookup path. JFR after
     * AIndex showed neighbour-loop mechanics (offset/inBounds/get/queue) as the remaining hot spot
     * in large tree rebuilds, so this keeps the inner loop to a bounds flag + array read/write.
     */
    private long bfsOrientDense(LongList comp, int g, long root) {
        // LIFO (depth-first) orientation, matching the historical tree shape: long paths mean a
        // single-cell interior removal usually cuts only a few tree children, so local tree
        // repair stays cheap. A FIFO/BFS tree makes the same edit cut 5-6 huge subtrees (measured
        // 1.1 s vs a few ms for 200^3); tree shape is a performance contract, not just validity.
        long[] stack = orientStack;
        int top = 0;
        stack[top++] = root;
        long totalOpen = 0;
        long visited = 0;
        long maxStack = 0;
        while (top > 0) {
            long p = stack[--top];
            visited++;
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
                        long wv = arr[nli];
                        if (wv == -1L) {
                            if (map.isPassable(p + PACK_DELTA[d])) {
                                openForP++;
                            }
                        } else if (infoGroup(wv) == g && infoDir(wv) == DIR_NONE) {
                            arr[nli] = info(g, DIR_OPP[d], infoIndex(wv));
                            if (top == stack.length) {
                                stack = orientStack = Arrays.copyOf(stack, stack.length << 1);
                            }
                            stack[top++] = p + PACK_DELTA[d];
                        }
                    } else {
                        long w = BinaryStarMap.offset(p, d);
                        if (!inBounds(w)) {
                            openForP++;
                            continue;
                        }
                        long wv = a.get(w, MISSING);
                        if (wv == MISSING) {
                            if (map.isPassable(w)) {
                                openForP++;
                            }
                            continue;
                        }
                        if (infoGroup(wv) != g || infoDir(wv) != DIR_NONE) {
                            continue;
                        }
                        a.put(w, info(g, DIR_OPP[d], infoIndex(wv)));
                        if (top == stack.length) {
                            stack = orientStack = Arrays.copyOf(stack, stack.length << 1);
                        }
                        stack[top++] = w;
                    }
                }
            } else {
                for (int d = 0; d < 6; d++) {
                    long w = BinaryStarMap.offset(p, d);
                    if (!inBounds(w)) {
                        openForP++;
                        continue;
                    }
                    long wv = a.get(w, MISSING);
                    if (wv == MISSING) {
                        if (map.isPassable(w)) {
                            openForP++;
                        }
                        continue;
                    }
                    if (infoGroup(wv) != g || infoDir(wv) != DIR_NONE) {
                        continue;
                    }
                    a.put(w, info(g, DIR_OPP[d], infoIndex(wv)));
                    if (top == stack.length) {
                        stack = orientStack = Arrays.copyOf(stack, stack.length << 1);
                    }
                    stack[top++] = w;
                }
            }
            a.setContrib(p, openForP);
            totalOpen += openForP;
            if (top > maxStack) {
                maxStack = top;
            }
        }
        lastOrientVisited = visited;
        lastOrientMaxStack = maxStack;
        return totalOpen;
    }

    private void pushFreeId(int g) {
        if (freeCount == freeIds.length) {
            freeIds = Arrays.copyOf(freeIds, freeIds.length * 2);
        }
        freeIds[freeCount++] = g;
    }

    private void splitGroup(int g, LongList D, BatchResult result) {
        long splitT0 = System.nanoTime();
        if (g < 0 || g >= gRoot.length || gRoot[g] < 0) {
            return;
        }
        long oldRoot = gRoot[g];
        LongSet dset = new LongSet(D.size() * 2 + 4);
        for (int i = 0; i < D.size(); i++) {
            dset.add(D.get(i));
        }
        // Candidate roots: surviving children of removed cells (by old parent/armDir).
        LongList candidateRoots = new LongList();
        LongSet rootSet = new LongSet();
        for (int i = 0; i < D.size(); i++) {
            long x = D.get(i);
            for (int d = 0; d < 6; d++) {
                long y = BinaryStarMap.offset(x, d);
                if (!inBounds(y) || dset.contains(y)) {
                    continue;
                }
                if (groupOf(y) == g && targetOf(y) == x && rootSet.add(y)) {
                    candidateRoots.add(y);
                }
            }
        }
        boolean oldRootRemoved = dset.contains(oldRoot);
        boolean fastRootGone = oldRootRemoved;
        int oldSize = gSize[g];
        // Remove D from A/group membership.
        if (fastRootGone) {
            // The old group will be discarded as a whole; do not pay O(size) list maintenance for
            // it. Candidate subtrees are enumerated from the tree and installed as new groups.
            for (int i = 0; i < D.size(); i++) {
                long x = D.get(i);
                if (isA(x)) {
                    a.remove(x);
                }
            }
        } else {
            for (int i = 0; i < D.size(); i++) {
                long x = D.get(i);
                if (isA(x)) {
                    detachCell(x, g);
                }
            }
        }
        // Note: detaching can free the old group id when the last cell is removed; in that case
        // gRoot[g] is gone (and the id may be reused only after we create candidates).
        if (candidateRoots.isEmpty()) {
            // No tree child cut: just a shrink (or group death). No split attempt.
            if (fastRootGone) {
                if (gRoot[g] >= 0) {
                    freeGroup(g);
                }
                return;
            }
            if (gSize[g] > 0 && gRoot[g] < 0) {
                // old root removed but no candidate roots: no survivors possible; free.
                freeGroup(g);
            }
            return;
        }
        result.splitAttempts++;
        // Enumerate candidate subtrees (each root + descendants through child edges, stopping at
        // other candidate roots).
        LongList newGroups = new LongList();
        avoidGroupId = oldRootRemoved ? g : -1;
        avoidSkipped = false;
        for (int i = 0; i < candidateRoots.size(); i++) {
            long r = candidateRoots.get(i);
            if (!isA(r)) {
                continue;
            }
            LongList comp = collectSubtree(r, g, rootSet);
            int[] compDirs = new int[comp.size()];
            for (int j = 0; j < comp.size(); j++) {
                compDirs[j] = armDir(comp.get(j));
            }
            // Move cells out of the old group's A_set/list first (detachCell may free the old group
            // when its last survivor is moved).
            if (!fastRootGone) {
                for (int j = 0; j < comp.size(); j++) {
                    long p = comp.get(j);
                    if (isA(p) && groupOf(p) == g) {
                        detachCell(p, g);
                    }
                }
            }
            int ng = createGroup(r, comp);
            // createGroup expects members list with indexes already matching; update aInfo for moved cells.
            for (int j = 0; j < comp.size(); j++) {
                long p = comp.get(j);
                a.put(p, info(ng, compDirs[j], j));
            }
            newGroups.add(ng);
        }
        if (fastRootGone) {
            if (gRoot[g] >= 0) {
                freeGroup(g);
            }
            avoidGroupId = -1;
            avoidSkipped = false;
        } else if (avoidGroupId >= 0) {
            if (avoidSkipped && gRoot[g] < 0 && gSize[g] == 0) {
                // re-offer the reserved old id for future allocations (it was skipped above)
                if (freeCount == freeIds.length) {
                    freeIds = Arrays.copyOf(freeIds, freeIds.length * 2);
                }
                freeIds[freeCount++] = g;
                // avoidSkipped consumed; make sure id is not counted twice
                avoidSkipped = false;
            }
            avoidGroupId = -1;
        }
        boolean mainSurvives = !oldRootRemoved && gRoot[g] == oldRoot && isA(oldRoot) && gSize[g] > 0;
        long afterCut = System.nanoTime();
        result.splitCutNanos += afterCut - splitT0;
        // Contact edges: skip the largest involved group and scan every other group. Every
        // cross-group edge has an endpoint outside the skipped group, so this is complete while
        // avoiding a full scan of the largest piece when the cut subtrees are large and the main
        // remainder is small.
        LongList scanGroups = new LongList();
        for (int i = 0; i < newGroups.size(); i++) {
            scanGroups.add(newGroups.get(i));
        }
        if (mainSurvives) {
            scanGroups.add(g);
        }
        int skip = -1;
        int skipSize = -1;
        for (int i = 0; i < scanGroups.size(); i++) {
            int gg2 = (int) scanGroups.get(i);
            if (gSize[gg2] > skipSize) {
                skipSize = gSize[gg2];
                skip = gg2;
            }
        }
        List<Edge> edges = new ArrayList<>();
        for (int i = 0; i < scanGroups.size(); i++) {
            int gg2 = (int) scanGroups.get(i);
            if (gg2 != skip) {
                collectContactEdges(gg2, edges, null);
            }
        }
        if (edges.isEmpty()) {
            return;
        }
        // Closure components over involved groups. Base: old main if it survived, else largest.
        Set<Integer> involved = new HashSet<>();
        if (mainSurvives) {
            involved.add(g);
        }
        for (int i = 0; i < newGroups.size(); i++) {
            involved.add((int) newGroups.get(i));
        }
        long ct = System.nanoTime();
        result.contactScanNanos += ct - afterCut;
        mergeByEdges(edges, involved, mainSurvives ? g : -1, result);
        result.mergeNanos += System.nanoTime() - ct;
    }

    /**
     * Collects the candidate subtree rooted at r: r and all descendants reachable through child
     * edges, not entering removed cells or other candidate roots.
     */
    private LongList collectSubtree(long r, int g, LongSet rootSet) {
        LongList comp = new LongList(32);
        LongList stack = new LongList(32);
        comp.add(r);
        stack.add(r);
        while (!stack.isEmpty()) {
            long p = stack.removeLast();
            for (int d = 0; d < 6; d++) {
                long n = BinaryStarMap.offset(p, d);
                if (!inBounds(n) || groupOf(n) != g) {
                    continue;
                }
                if (targetOf(n) != p) {
                    continue;
                }
                if (n != r && rootSet.contains(n)) {
                    continue;
                }
                comp.add(n);
                stack.add(n);
            }
        }
        return comp;
    }

    /** Removes p from its group's A_set/group membership and from the A index. */
    private void detachCell(long p, int expectedGroup) {
        long v = a.get(p, MISSING);
        if (v == MISSING) {
            return;
        }
        int g = infoGroup(v);
        if (expectedGroup >= 0 && g != expectedGroup) {
            throw new IllegalStateException("detachCell group mismatch");
        }
        LongList m = gMembers[g];
        if (m == null) {
            // singleton
            a.remove(p);
            gRoot[g] = -1L;
            gSize[g] = 0;
            if (activeGroups > 0) {
                // caller may free; free here for a real singleton removal
                freeGroup(g);
            }
            return;
        }
        int idx = infoIndex(v);
        int lastIdx = m.size() - 1;
        long last = m.get(lastIdx);
        m.removeSwap(idx);
        gSize[g]--;
        int newSize = gSize[g];
        if (idx < newSize) {
            // moved cell now lives at idx; preserve its dir
            long mv = a.get(last, MISSING);
            a.put(last, info(g, infoDir(mv), idx));
        }
        a.remove(p);
        if (newSize == 0) {
            gRoot[g] = -1L;
            freeGroup(g);
        } else if (newSize == 1) {
            long only = m.get(0);
            gRoot[g] = only;
            gMembers[g] = null;
            long ov = a.get(only, MISSING);
            a.put(only, info(g, infoDir(ov), 0));
        }
    }

    private record Edge(long a, long b) {
    }

    /**
     * Scans all A cells of group g for A neighbours in other groups and records contact edges.
     * If allowed is non-null, only neighbours whose group is in allowed are recorded.
     */
    private void collectContactEdges(int g, List<Edge> out, Set<Integer> allowed) {
        LongList m = gMembers[g];
        if (m == null) {
            long p = gRoot[g];
            if (p >= 0) {
                scanContactAt(p, g, out, allowed);
            }
            return;
        }
        long[] raw = m.raw();
        int n = m.size();
        for (int i = 0; i < n; i++) {
            scanContactAt(raw[i], g, out, allowed);
        }
    }

    private void scanContactAt(long p, int g, List<Edge> out, Set<Integer> allowed) {
        for (int d = 0; d < 6; d++) {
            long n = BinaryStarMap.offset(p, d);
            if (!inBounds(n)) {
                continue;
            }
            int ng = groupOf(n);
            if (ng < 0 || ng == g) {
                continue;
            }
            if (allowed != null && !allowed.contains(ng)) {
                continue;
            }
            out.add(new Edge(p, n));
            contactEdgesScanned++;
        }
    }

    /**
     * Merges contact components using recorded A-A edges. baseGroup is preferred (preserved root);
     * if negative, the largest group is chosen as base per component.
     *
     * @return number of attach/reroot operations performed
     */
    private int mergeByEdges(List<Edge> edges, Set<Integer> involved, int baseGroup, BatchResult result) {
        if (edges.isEmpty()) {
            return 0;
        }
        Map<Integer, Integer> dsu = new HashMap<>();
        for (int g : involved) {
            dsu.put(g, g);
        }
        for (Edge e : edges) {
            int ga = groupOf(e.a);
            int gb = groupOf(e.b);
            if (ga < 0 || gb < 0 || ga == gb) {
                continue;
            }
            dsu.putIfAbsent(ga, ga);
            dsu.putIfAbsent(gb, gb);
            union(dsu, ga, gb);
        }
        // Group original member ids by DSU root, choose base per component.
        Map<Integer, List<Integer>> comps = new HashMap<>();
        for (int g : dsu.keySet()) {
            comps.computeIfAbsent(find(dsu, g), k -> new ArrayList<>()).add(g);
        }
        Map<Integer, Integer> baseOfComp = new HashMap<>();
        for (Map.Entry<Integer, List<Integer>> ce : comps.entrySet()) {
            List<Integer> gs = ce.getValue();
            int base;
            if (baseGroup >= 0 && gs.contains(baseGroup)) {
                base = baseGroup;
            } else {
                base = gs.get(0);
                int bestSize = gSize[base];
                for (int g : gs) {
                    if (gRoot[g] < 0) {
                        continue;
                    }
                    if (gSize[g] > bestSize || (gSize[g] == bestSize && gRoot[g] < gRoot[base])) {
                        base = g;
                        bestSize = gSize[g];
                    }
                }
            }
            baseOfComp.put(ce.getKey(), base);
        }
        // Build original-group -> component root lookup before merging.
        Map<Integer, Integer> componentOfGroup = new HashMap<>();
        for (Map.Entry<Integer, List<Integer>> ce : comps.entrySet()) {
            for (int g : ce.getValue()) {
                componentOfGroup.put(g, ce.getKey());
            }
        }
        int merges = 0;
        for (Edge e : edges) {
            int ga = groupOf(e.a);
            int gb = groupOf(e.b);
            if (ga < 0 || gb < 0 || ga == gb) {
                continue;
            }
            Integer compKey = componentOfGroup.get(ga);
            if (compKey == null) {
                compKey = componentOfGroup.get(gb);
            }
            if (compKey == null) {
                continue;
            }
            int base = baseOfComp.get(compKey);
            // Make x the base-side endpoint and y the non-base-side endpoint.
            long x, y;
            if (ga == base) {
                x = e.a;
                y = e.b;
            } else if (gb == base) {
                x = e.b;
                y = e.a;
            } else {
                x = e.a;
                y = e.b;
            }
            int gx = groupOf(x);
            int gy = groupOf(y);
            if (gx == gy) {
                continue;
            }
            if (gx != base && gy == base) {
                long t = x;
                x = y;
                y = t;
                gx = groupOf(x);
                gy = groupOf(y);
            }
            attachGroup(y, x, result);
            merges++;
        }
        return merges;
    }

    private static int find(Map<Integer, Integer> dsu, int x) {
        int p = dsu.getOrDefault(x, x);
        while (p != x) {
            int gp = dsu.getOrDefault(p, p);
            dsu.put(x, gp);
            x = p;
            p = gp;
        }
        return p;
    }

    private static void union(Map<Integer, Integer> dsu, int a, int b) {
        int ra = find(dsu, a);
        int rb = find(dsu, b);
        if (ra != rb) {
            dsu.put(rb, ra);
        }
    }

    /**
     * Reroots group Y at the contact endpoint y and attaches it under x (which belongs to another
     * group X). The root of X is preserved. Applies the per-edge arm reversal (ADR-009 §5).
     */
    private void attachGroup(long y, long x, BatchResult result) {
        int gy = groupOf(y);
        int gx = groupOf(x);
        if (gy < 0 || gx < 0 || gy == gx) {
            return;
        }
        long rootY = gRoot[gy];
        // Build path y -> ... -> rootY, then reverse to rootY -> ... -> y.
        LongList path = new LongList(32);
        long cur = y;
        int guard = 0;
        while (true) {
            path.add(cur);
            if (cur == rootY) {
                break;
            }
            long p = parentOf(cur, gy);
            if (p < 0 || ++guard > gSize[gy] + 2) {
                throw new IllegalStateException("broken tree while rerooting group " + gy + " root=" + rootY
                        + " y=" + y + " cur=" + cur + " size=" + gSize[gy] + " curGroup=" + groupOf(cur)
                        + " curTarget=" + targetOf(cur) + " rootTarget=" + targetOf(rootY)
                        + " dir=" + armDir(cur));
            }
            cur = p;
        }
        // reverse in place
        for (int i = 0, j = path.size() - 1; i < j; i++, j--) {
            long t = path.get(i);
            path.set(i, path.get(j));
            path.set(j, t);
        }
        int m = path.size() - 1;
        for (int i = 0; i < m; i++) {
            long vi = path.get(i);
            long vn = path.get(i + 1);
            int d = BinaryStarMap.dirBetween(vi, vn);
            if (d < 0) {
                throw new IllegalStateException("reroot path is not adjacent");
            }
            setArmDir(vi, d);
        }
        int dy = BinaryStarMap.dirBetween(y, x);
        if (dy < 0) {
            throw new IllegalStateException("contact endpoints are not adjacent");
        }
        setArmDir(y, dy);
        result.rerootSteps += path.size();
        // Move all Y members into X, preserving dirs.
        LongList my = gMembers[gy];
        LongList mx = gMembers[gx];
        if (mx == null) {
            mx = new LongList(8);
            long rx = gRoot[gx];
            mx.add(rx);
            long rv = a.get(rx, MISSING);
            a.put(rx, info(gx, infoDir(rv), 0));
            gMembers[gx] = mx;
        }
        if (my == null) {
            long p = gRoot[gy];
            long pv = a.get(p, MISSING);
            int idx = mx.size();
            mx.add(p);
            a.put(p, info(gx, infoDir(pv), idx));
            gSize[gx]++;
        } else {
            long[] raw = my.raw();
            int n = my.size();
            for (int i = 0; i < n; i++) {
                long p = raw[i];
                long pv = a.get(p, MISSING);
                int idx = mx.size();
                mx.add(p);
                a.put(p, info(gx, infoDir(pv), idx));
            }
            gSize[gx] += n;
        }
        gSize[gy] = 0;
        gMembers[gy] = null;
        gRoot[gy] = -1L;
        // free Y id (do not call freeGroup twice)
        if (freeCount == freeIds.length) {
            freeIds = Arrays.copyOf(freeIds, freeIds.length * 2);
        }
        freeIds[freeCount++] = gy;
        activeGroups--;
        if (result != null) {
            result.merges++;
        }
    }

    // ------------------------------------------------------------------
    // additions: new trees first, then B∩A closure
    // ------------------------------------------------------------------
    private void addA(LongList plus, BatchResult result) {
        long addT0 = System.nanoTime();
        LongSet plusSet = new LongSet(plus.size() * 2 + 4);
        for (int i = 0; i < plus.size(); i++) {
            plusSet.add(plus.get(i));
        }
        LongSet visited = new LongSet(plus.size() * 2 + 4);
        LongList newGroups = new LongList();
        for (int i = 0; i < plus.size(); i++) {
            long start = plus.get(i);
            if (visited.contains(start)) {
                continue;
            }
            LongList comp = new LongList(32);
            LongList queue = new LongList(32);
            visited.add(start);
            comp.add(start);
            queue.add(start);
            while (!queue.isEmpty()) {
                long p = queue.removeLast();
                for (int d = 0; d < 6; d++) {
                    long n = BinaryStarMap.offset(p, d);
                    if (!inBounds(n) || visited.contains(n) || !plusSet.contains(n)) {
                        continue;
                    }
                    visited.add(n);
                    comp.add(n);
                    queue.add(n);
                }
            }
            // Choose a root with a neighbour outside the new component (a B anchor for the provisional group).
            long root = -1L, anchor = -1L;
            for (int j = 0; j < comp.size(); j++) {
                long p = comp.get(j);
                for (int d = 0; d < 6; d++) {
                    long n = BinaryStarMap.offset(p, d);
                    if (!inBounds(n) || !plusSet.contains(n)) {
                        root = p;
                        anchor = n;
                        break;
                    }
                }
                if (root >= 0) {
                    break;
                }
            }
            if (root < 0) {
                root = comp.get(0);
                anchor = BinaryStarMap.offset(root, 0);
            }
            // Build BFS tree over the new component from root.
            LongSet inComp = new LongSet(comp.size() * 2 + 4);
            for (int j = 0; j < comp.size(); j++) {
                inComp.add(comp.get(j));
            }
            LongSet seen = new LongSet(comp.size() * 2 + 4);
            LongList order = new LongList(comp.size());
            queue.clear();
            seen.add(root);
            order.add(root);
            queue.add(root);
            HashMap<Long, Long> parent = new HashMap<>();
            while (!queue.isEmpty()) {
                long p = queue.removeLast();
                for (int d = 0; d < 6; d++) {
                    long n = BinaryStarMap.offset(p, d);
                    if (!inBounds(n) || !inComp.contains(n) || seen.contains(n)) {
                        continue;
                    }
                    seen.add(n);
                    parent.put(n, p);
                    order.add(n);
                    queue.add(n);
                }
            }
            // Assign dirs; root first.
            int g = allocGroupId();
            int rootDir = BinaryStarMap.dirBetween(root, anchor);
            if (rootDir < 0) {
                rootDir = 0;
            }
            // insert root with dir, then others.
            a.put(root, info(g, rootDir, 0));
            LongList members = new LongList(comp.size());
            members.add(root);
            // order[0] is root; process rest in BFS order
            for (int j = 1; j < order.size(); j++) {
                long p = order.get(j);
                long par = parent.get(p);
                int d = BinaryStarMap.dirBetween(p, par);
                a.put(p, info(g, d, members.size()));
                members.add(p);
            }
            gRoot[g] = root;
            gSize[g] = members.size();
            gMembers[g] = members.size() > 1 ? members : null;
            activeGroups++;
            newGroups.add(g);
        }
        if (newGroups.isEmpty()) {
            result.additionNanos += System.nanoTime() - addT0;
            return;
        }
        // Contact edges: scan all new group cells; every new contact has a new-group endpoint.
        List<Edge> edges = new ArrayList<>();
        for (int i = 0; i < newGroups.size(); i++) {
            collectContactEdges((int) newGroups.get(i), edges, null);
        }
        if (!edges.isEmpty()) {
            Set<Integer> involved = new HashSet<>();
            for (int i = 0; i < newGroups.size(); i++) {
                involved.add((int) newGroups.get(i));
            }
            for (Edge e : edges) {
                int ga = groupOf(e.a);
                int gb = groupOf(e.b);
                if (ga >= 0) involved.add(ga);
                if (gb >= 0) involved.add(gb);
            }
            // Base preference: an old (non-new) group; largest old group. New-only components stay independent.
            Set<Integer> newSet = new HashSet<>();
            for (int i = 0; i < newGroups.size(); i++) {
                newSet.add((int) newGroups.get(i));
            }
            // Precompute per connected component base; mergeByEdges with base=-1 chooses largest,
            // which could be a new group. Instead pass a preference via per-component selection:
            // pick globally largest old group in each component.
            // We implement by calling a variant that prefers old groups.
            mergeByEdgesPreferOld(edges, involved, newSet, result);
        }
        result.additionNanos += System.nanoTime() - addT0;
        // Any group whose root arm target became A must be repaired (root-anchor invalidation).
        Set<Integer> check = new HashSet<>();
        for (int i = 0; i < newGroups.size(); i++) {
            int g = (int) newGroups.get(i);
            if (gRoot[g] >= 0) {
                check.add(g);
            }
        }
        for (Edge e : edges) {
            int ga = groupOf(e.a);
            int gb = groupOf(e.b);
            if (ga >= 0) check.add(ga);
            if (gb >= 0) check.add(gb);
        }
        // Also include groups that were merged-away? They no longer exist. Current groups suffice.
        for (int g : check) {
            repairInvalidRoot(g, result);
        }
    }

    /**
     * Same as mergeByEdges but base selection prefers old (non-new) groups. New-only components
     * are not merged (no edges between distinct new components by construction).
     */
    private int mergeByEdgesPreferOld(List<Edge> edges, Set<Integer> involved, Set<Integer> newSet, BatchResult result) {
        Map<Integer, Integer> dsu = new HashMap<>();
        for (int g : involved) {
            dsu.put(g, g);
        }
        for (Edge e : edges) {
            int ga = groupOf(e.a);
            int gb = groupOf(e.b);
            if (ga < 0 || gb < 0 || ga == gb) {
                continue;
            }
            dsu.putIfAbsent(ga, ga);
            dsu.putIfAbsent(gb, gb);
            union(dsu, ga, gb);
        }
        Map<Integer, List<Integer>> comps = new HashMap<>();
        for (int g : dsu.keySet()) {
            comps.computeIfAbsent(find(dsu, g), k -> new ArrayList<>()).add(g);
        }
        Map<Integer, Integer> baseOfComp = new HashMap<>();
        for (Map.Entry<Integer, List<Integer>> ce : comps.entrySet()) {
            List<Integer> gs = ce.getValue();
            int base = -1;
            int bestSize = -1;
            // prefer old groups
            for (int g : gs) {
                if (newSet.contains(g) || gRoot[g] < 0) {
                    continue;
                }
                if (gSize[g] > bestSize) {
                    bestSize = gSize[g];
                    base = g;
                }
            }
            if (base < 0) {
                for (int g : gs) {
                    if (gRoot[g] < 0) continue;
                    if (gSize[g] > bestSize) {
                        bestSize = gSize[g];
                        base = g;
                    }
                }
            }
            if (base >= 0) {
                baseOfComp.put(ce.getKey(), base);
            }
        }
        Map<Integer, Integer> componentOfGroup = new HashMap<>();
        for (Map.Entry<Integer, List<Integer>> ce : comps.entrySet()) {
            for (int g : ce.getValue()) {
                componentOfGroup.put(g, ce.getKey());
            }
        }
        for (Edge e : edges) {
            int ga = groupOf(e.a);
            int gb = groupOf(e.b);
            if (ga < 0 || gb < 0 || ga == gb) {
                continue;
            }
            Integer compKey = componentOfGroup.get(ga);
            if (compKey == null) {
                compKey = componentOfGroup.get(gb);
            }
            if (compKey == null) {
                continue;
            }
            Integer baseObj = baseOfComp.get(compKey);
            if (baseObj == null) {
                continue;
            }
            int base = baseObj;
            long x, y;
            if (ga == base) {
                x = e.a;
                y = e.b;
            } else if (gb == base) {
                x = e.b;
                y = e.a;
            } else {
                x = e.a;
                y = e.b;
            }
            int gx = groupOf(x);
            int gy = groupOf(y);
            if (gx == gy) {
                continue;
            }
            if (gx != base && gy == base) {
                long t = x;
                x = y;
                y = t;
            }
            attachGroup(y, x, result);
        }
        return 0;
    }

    // ------------------------------------------------------------------
    // root-anchor invalidation repair
    // ------------------------------------------------------------------
    private void repairInvalidRootsForAllAffected(BatchResult result) {
        // Called after additions; any group whose root target is now A is invalid.
        // Only groups with root target A can be affected. Scan all groups for safety.
        for (int g = 0; g < nextGroupId; g++) {
            if (gRoot[g] < 0) {
                continue;
            }
            long t = targetOf(gRoot[g]);
            if (t >= 0 && groupOf(t) >= 0) {
                repairInvalidRoot(g, result);
            }
        }
    }

    /**
     * Rebuilds a group's directed tree if its root no longer points to a boundary cell.
     * Chooses a new boundary-accessible root and BFS/DFS-orients all members.
     */
    public synchronized boolean repairInvalidRoot(int g, BatchResult result) {
        if (g < 0 || g >= gRoot.length || gRoot[g] < 0) {
            return false;
        }
        long root = gRoot[g];
        long t = targetOf(root);
        if (t < 0 || groupOf(t) < 0) {
            return false;
        }
        // Fast path: the old root itself may still have another non-A neighbour. Re-anchor in O(1).
        for (int d = 0; d < 6; d++) {
            long q = BinaryStarMap.offset(root, d);
            if (inBounds(q) && groupOf(q) == -1) {
                setArmDir(root, d);
                if (result != null) {
                    result.anchorRepairs++;
                }
                lastAnchorRepairs++;
                return true;
            }
        }
        // Choose another boundary-accessible cell and reroot to it along the existing parent chain
        // (O(path)), rather than rebuilding the whole tree.
        LongList m = gMembers[g];
        long newRoot = -1L, anchor = -1L;
        if (m == null) {
            newRoot = gRoot[g];
            for (int d = 0; d < 6; d++) {
                long n = BinaryStarMap.offset(newRoot, d);
                if (inBounds(n) && groupOf(n) != g) {
                    anchor = n;
                    break;
                }
            }
        } else {
            long[] raw = m.raw();
            int n = m.size();
            for (int i = 0; i < n; i++) {
                long p = raw[i];
                for (int d = 0; d < 6; d++) {
                    long q = BinaryStarMap.offset(p, d);
                    if (inBounds(q) && groupOf(q) != g) {
                        newRoot = p;
                        anchor = q;
                        break;
                    }
                }
                if (newRoot >= 0) {
                    break;
                }
            }
        }
        if (newRoot < 0 || anchor < 0) {
            // No boundary-accessible cell found (should be impossible for a finite star-closed
            // group); fall back to a full rebuild attempt.
            if (gRoot[g] >= 0) {
                rebuildTree(g, gRoot[g], BinaryStarMap.offset(gRoot[g], 0));
                return true;
            }
            return false;
        }
        if (newRoot != root) {
            // Collect path newRoot -> ... -> root by parent pointers; stop at root even if its
            // current arm is invalid.
            LongList path = new LongList(32);
            long cur = newRoot;
            int guard = 0;
            while (true) {
                path.add(cur);
                if (cur == root) {
                    break;
                }
                long p = parentOf(cur, g);
                if (p < 0 || ++guard > gSize[g] + 2) {
                    // parent chain broken; full rebuild fallback
                    rebuildTree(g, newRoot, anchor);
                    if (result != null) {
                        result.anchorRepairs++;
                    }
                    lastAnchorRepairs++;
                    return true;
                }
                cur = p;
            }
            for (int i = 0, j = path.size() - 1; i < j; i++, j--) {
                long tmp = path.get(i);
                path.set(i, path.get(j));
                path.set(j, tmp);
            }
            int mm = path.size() - 1;
            for (int i = 0; i < mm; i++) {
                long vi = path.get(i);
                long vn = path.get(i + 1);
                setArmDir(vi, BinaryStarMap.dirBetween(vi, vn));
            }
            setArmDir(newRoot, BinaryStarMap.dirBetween(newRoot, anchor));
            gRoot[g] = newRoot;
        } else {
            rebuildTree(g, newRoot, anchor);
        }
        if (result != null) {
            result.anchorRepairs++;
        }
        lastAnchorRepairs++;
        return true;
    }

    private void rebuildTree(int g, long root, long anchor) {
        LongList m = gMembers[g];
        LongList members = new LongList(gSize[g]);
        if (m == null) {
            members.add(gRoot[g]);
        } else {
            long[] raw = m.raw();
            for (int i = 0; i < m.size(); i++) {
                members.add(raw[i]);
            }
        }
        LongSet inGroup = new LongSet(gSize[g] * 2 + 4);
        for (int i = 0; i < members.size(); i++) {
            inGroup.add(members.get(i));
        }
        int rootDir = BinaryStarMap.dirBetween(root, anchor);
        if (rootDir < 0) {
            rootDir = 0;
        }
        // reset all dirs to sentinel (7)
        for (int i = 0; i < members.size(); i++) {
            long p = members.get(i);
            long v = a.get(p, MISSING);
            a.put(p, info(g, DIR_NONE, infoIndex(v)));
        }
        a.put(root, info(g, rootDir, infoIndex(a.get(root, MISSING))));
        LongList queue = new LongList(32);
        queue.add(root);
        while (!queue.isEmpty()) {
            long p = queue.removeLast();
            for (int d = 0; d < 6; d++) {
                long n = BinaryStarMap.offset(p, d);
                if (!inBounds(n) || !inGroup.contains(n)) {
                    continue;
                }
                long v = a.get(n, MISSING);
                if (v == MISSING || infoDir(v) != DIR_NONE) {
                    continue;
                }
                setArmDir(n, BinaryStarMap.dirBetween(n, p));
                queue.add(n);
            }
        }
        for (int i = 0; i < members.size(); i++) {
            long p = members.get(i);
            if (armDir(p) == DIR_NONE) {
                setArmDir(p, BinaryStarMap.dirBetween(p, root));
            }
        }
        gRoot[g] = root;
    }

    /**
     * Replaces all A/group/tree indexes with groups from the independent group archive. The
     * StarMap baseline must already be loaded and must match; validation is fail-closed.
     *
     * @throws IllegalArgumentException when the archive is inconsistent with the current map
     */
    public synchronized void replaceGroupsFromArchive(GroupArchive.Archive ar) {
        // First validate without mutating the live index.
        long countCells = 0;
        java.util.Set<Long> seen = new java.util.HashSet<>();
        for (GroupArchive.GroupRecord r : ar.groups) {
            long root = BinaryStarMap.pack(r.rootX, r.rootY, r.rootZ);
            java.util.Map<Long, Integer> dirMap = new java.util.HashMap<>();
            for (GroupArchive.AEntry e : r.a) {
                if (e.armDir < 0 || e.armDir > 5) {
                    throw new IllegalArgumentException("bad armDir " + e.armDir);
                }
                long p = BinaryStarMap.pack(e.x, e.y, e.z);
                if (!seen.add(p)) {
                    throw new IllegalArgumentException("duplicate A cell in archive: " + p);
                }
                if (!map.isStarClosed(p)) {
                    throw new IllegalArgumentException("archive A cell is not star-closed in baseline: " + p);
                }
                dirMap.put(p, e.armDir);
                countCells++;
            }
            if (!dirMap.containsKey(root)) {
                throw new IllegalArgumentException("group root missing from A list: " + root);
            }
            long anchor = BinaryStarMap.offset(root, dirMap.get(root));
            if (!inBounds(anchor) || map.isStarClosed(anchor)) {
                throw new IllegalArgumentException("group root anchor is not a B cell: " + anchor);
            }
            for (java.util.Map.Entry<Long, Integer> en : dirMap.entrySet()) {
                long p = en.getKey();
                if (p == root) {
                    continue;
                }
                long t = BinaryStarMap.offset(p, en.getValue());
                if (!inBounds(t) || !dirMap.containsKey(t)) {
                    throw new IllegalArgumentException("non-root arm does not point to a group A cell: " + p + " -> " + t);
                }
            }
        }
        // Coverage: every star-closed cell in the current map must appear in the archive.
        long mapA = countMapStarClosed();
        if (mapA != countCells) {
            throw new IllegalArgumentException("archive A count " + countCells + " != map A count " + mapA);
        }

        // Commit: clear index, install groups in archive order.
        a.clear();
        Arrays.fill(openValid, false);
        Arrays.fill(openFlag, false);
        for (int g = 0; g < nextGroupId; g++) {
            gRoot[g] = -1L;
            gSize[g] = 0;
            gMembers[g] = null;
        }
        freeCount = 0;
        nextGroupId = 0;
        activeGroups = 0;
        avoidGroupId = -1;
        avoidSkipped = false;
        for (GroupArchive.GroupRecord r : ar.groups) {
            long root = BinaryStarMap.pack(r.rootX, r.rootY, r.rootZ);
            LongList members = new LongList(r.a.size());
            members.add(root);
            int rootDir = -1;
            for (GroupArchive.AEntry e : r.a) {
                long p = BinaryStarMap.pack(e.x, e.y, e.z);
                if (p == root) {
                    rootDir = e.armDir;
                } else {
                    members.add(p);
                }
            }
            int g = allocGroupId();
            gRoot[g] = root;
            gSize[g] = members.size();
            gMembers[g] = members.size() > 1 ? members : null;
            a.put(root, info(g, rootDir, 0));
            for (int i = 1; i < members.size(); i++) {
                long p = members.get(i);
                int d = -1;
                for (GroupArchive.AEntry e : r.a) {
                    if (BinaryStarMap.pack(e.x, e.y, e.z) == p) {
                        d = e.armDir;
                        break;
                    }
                }
                a.put(p, info(g, d, i));
            }
            activeGroups++;
        }
        Verification v = verify();
        if (!v.ok) {
            throw new IllegalArgumentException("archive tree validation failed: " + v);
        }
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

    /** Test hook: rebuild one group's tree with an explicit root/anchor (for V18-style vectors). */
    synchronized void testRebuildTree(int g, long root, long anchor) {
        rebuildTree(g, root, anchor);
    }

    // ------------------------------------------------------------------
    // validation / diagnostics
    // ------------------------------------------------------------------
    /** Result of the exact R0 multi-source BFS used as fallback/oracle. */
    public static final class R0Result {
        public final List<LongList> components = new ArrayList<>();
        public boolean earlyStop;
        public int seeds;
        public long visited;
        public long nanos;
        public boolean connected;
        public long firstSeed = -1L;
    }

    /**
     * Exact R0 multi-source BFS after removing D from old group g (03 §5.11). A_rem is expected to
     * already be removed from the A index (D not in A); this method uses the current group id g for
     * surviving cells and excludes dset defensively. It performs the early-stop certificate when
     * all R0 seeds join one DSU class. Components are returned as A cells; if early-stopped, the
     * single component is enumerated from the old group's member list minus D.
     */
    public synchronized R0Result r0AfterRemoval(int g, LongList D) {
        return r0AfterRemoval(g, D, false);
    }

    /**
     * @param reuseMembers when true and the survivors form one component, compact the old
     *                     gMembers list in place and return it as the component list. exactSplitGroup
     *                     uses this to avoid allocating/copying a second 62 MB member list for W03
     *                     on every large repair-cycle (which caused ~60 MB churn/cycle and
     *                     repeated GC slowdown after several breaks).
     */
    private R0Result r0AfterRemoval(int g, LongList D, boolean reuseMembers) {
        long t0 = System.nanoTime();
        R0Result res = new R0Result();
        LongSet dset = new LongSet(D.size() * 2 + 4);
        for (int i = 0; i < D.size(); i++) {
            dset.add(D.get(i));
        }
        LongSet seedSet = new LongSet();
        LongList seeds = new LongList();
        for (int i = 0; i < D.size(); i++) {
            long x = D.get(i);
            for (int d = 0; d < 6; d++) {
                long y = BinaryStarMap.offset(x, d);
                if (!inBounds(y) || dset.contains(y)) {
                    continue;
                }
                int gy = groupOf(y);
                if (gy == g && seedSet.add(y)) {
                    seeds.add(y);
                }
            }
        }
        res.seeds = seeds.size();
        if (seeds.isEmpty()) {
            res.nanos = System.nanoTime() - t0;
            return res;
        }
        res.firstSeed = seeds.get(0);
        int n = seeds.size();
        int[] parent = new int[n];
        for (int i = 0; i < n; i++) {
            parent[i] = i;
        }
        LongLongMap owner = new LongLongMap(Math.max(16, n * 4));
        LongList queue = new LongList(Math.max(16, n * 2));
        long[] seedArr = seeds.toArray();
        for (int i = 0; i < n; i++) {
            owner.put(seedArr[i], i);
            queue.add(seedArr[i]);
        }
        int comps = n;
        int qi = 0;
        while (qi < queue.size() && comps > 1) {
            long u = queue.get(qi++);
            long ou = owner.get(u, -1L);
            int su = (int) ou;
            for (int d = 0; d < 6; d++) {
                long w = BinaryStarMap.offset(u, d);
                if (!inBounds(w) || dset.contains(w) || groupOf(w) != g) {
                    continue;
                }
                long ow = owner.get(w, -1L);
                if (ow < 0) {
                    owner.put(w, su);
                    queue.add(w);
                } else {
                    int sw = (int) ow;
                    int ra = find(parent, su);
                    int rb = find(parent, sw);
                    if (ra != rb) {
                        parent[rb] = ra;
                        comps--;
                    }
                }
            }
        }
        res.visited = owner.size();
        if (comps == 1) {
            res.connected = true;
            res.earlyStop = qi < queue.size();
            // one component: enumerate all surviving members of the old group
            LongList m = gMembers[g];
            LongList comp;
            if (reuseMembers && m != null) {
                long[] raw = m.raw();
                int size = m.size();
                int w = 0;
                for (int i = 0; i < size; i++) {
                    long p = raw[i];
                    if (!dset.contains(p)) {
                        raw[w++] = p;
                    }
                }
                m.setSize(w);
                comp = m;
            } else {
                comp = new LongList(Math.max(16, gSize[g]));
                if (m == null) {
                    if (gRoot[g] >= 0 && !dset.contains(gRoot[g])) {
                        comp.add(gRoot[g]);
                    }
                } else {
                    long[] raw = m.raw();
                    int size = m.size();
                    for (int i = 0; i < size; i++) {
                        long p = raw[i];
                        if (!dset.contains(p)) {
                            comp.add(p);
                        }
                    }
                }
            }
            if (!comp.isEmpty()) {
                res.components.add(comp);
            }
            res.nanos = System.nanoTime() - t0;
            return res;
        }
        // real split: BFS must have exhausted the queue and visited all survivors
        Map<Integer, LongList> classes = new LinkedHashMap<>();
        for (int i = 0; i < queue.size(); i++) {
            long p = queue.get(i);
            int s = (int) owner.get(p, 0L);
            int root = find(parent, s);
            classes.computeIfAbsent(root, k -> new LongList()).add(p);
        }
        res.components.addAll(classes.values());
        res.nanos = System.nanoTime() - t0;
        return res;
    }

    /** R0 connectivity certificate only (no component enumeration), used by the fast reconnect path. */
    private synchronized R0Result r0ConnectivityOnly(int g, LongList D) {
        long t0 = System.nanoTime();
        R0Result res = new R0Result();
        LongSet dset = new LongSet(D.size() * 2 + 4);
        for (int i = 0; i < D.size(); i++) {
            dset.add(D.get(i));
        }
        LongSet seedSet = new LongSet();
        LongList seeds = new LongList();
        for (int i = 0; i < D.size(); i++) {
            long x = D.get(i);
            for (int d = 0; d < 6; d++) {
                long y = BinaryStarMap.offset(x, d);
                if (!inBounds(y) || dset.contains(y)) {
                    continue;
                }
                if (groupOf(y) == g && seedSet.add(y)) {
                    seeds.add(y);
                }
            }
        }
        res.seeds = seeds.size();
        if (seeds.isEmpty()) {
            res.nanos = System.nanoTime() - t0;
            return res;
        }
        res.firstSeed = seeds.get(0);
        int n = seeds.size();
        int[] parent = new int[n];
        for (int i = 0; i < n; i++) {
            parent[i] = i;
        }
        LongLongMap owner = new LongLongMap(Math.max(16, n * 4));
        LongList queue = new LongList(Math.max(16, n * 2));
        for (int i = 0; i < n; i++) {
            owner.put(seeds.get(i), i);
            queue.add(seeds.get(i));
        }
        int comps = n;
        int qi = 0;
        while (qi < queue.size() && comps > 1) {
            long u = queue.get(qi++);
            int su = (int) owner.get(u, -1L);
            for (int d = 0; d < 6; d++) {
                long w = BinaryStarMap.offset(u, d);
                if (!inBounds(w) || dset.contains(w) || groupOf(w) != g) {
                    continue;
                }
                long ow = owner.get(w, -1L);
                if (ow < 0) {
                    owner.put(w, su);
                    queue.add(w);
                } else {
                    int sw = (int) ow;
                    int ra = find(parent, su);
                    int rb = find(parent, sw);
                    if (ra != rb) {
                        parent[rb] = ra;
                        comps--;
                    }
                }
            }
        }
        res.visited = owner.size();
        res.connected = comps == 1;
        res.earlyStop = qi < queue.size();
        res.nanos = System.nanoTime() - t0;
        return res;
    }

    private static int find(int[] parent, int x) {
        int p = parent[x];
        while (p != x) {
            int gp = parent[p];
            parent[x] = gp;
            x = p;
            p = gp;
        }
        return p;
    }

    /** Test hook: detach D from group g in place and run R0 on the resulting survivors. */
    synchronized R0Result testR0RemoveAndPartition(int g, LongList D) {
        for (int i = 0; i < D.size(); i++) {
            long p = D.get(i);
            if (isA(p) && groupOf(p) == g) {
                detachCell(p, g);
            }
        }
        return r0AfterRemoval(g, D);
    }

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

    /** Checks G1–G7-style structural invariants (A index, members, tree, no cross-group A-A edges). */
    public synchronized Verification verify() {
        Verification v = new Verification();
        int counted = 0;
        for (int g = 0; g < nextGroupId; g++) {
            if (gRoot[g] < 0) {
                if (gSize[g] != 0 || gMembers[g] != null) {
                    v.fail("dead group " + g + " has residual state");
                }
                continue;
            }
            counted += gSize[g];
            long root = gRoot[g];
            if (!isA(root)) {
                v.fail("group " + g + " root not A: " + root);
                continue;
            }
            if (groupOf(root) != g) {
                v.fail("group " + g + " root belongs to " + groupOf(root));
            }
            LongList m = gMembers[g];
            int memberCount = m == null ? 1 : m.size();
            if (memberCount != gSize[g]) {
                v.fail("group " + g + " size=" + gSize[g] + " members=" + memberCount);
            }
            if (m == null) {
                if (gSize[g] != 1) {
                    v.fail("group " + g + " singleton list null but size=" + gSize[g]);
                }
            } else {
                for (int i = 0; i < m.size(); i++) {
                    long p = m.get(i);
                    long info = a.get(p, MISSING);
                    if (info == MISSING) {
                        v.fail("group " + g + " member not in A: " + p);
                        continue;
                    }
                    if (infoGroup(info) != g || infoIndex(info) != i) {
                        v.fail("group " + g + " member index mismatch at " + i + " for " + p);
                    }
                    int d = infoDir(info);
                    if (d < 0 || d > 5) {
                        v.fail("A cell with invalid armDir " + d + " at " + p);
                    }
                }
            }
            // root anchor and tree reachability
            int rd = armDir(root);
            if (rd < 0 || rd > 5) {
                v.fail("root " + root + " has no valid arm");
            } else {
                long anchor = BinaryStarMap.offset(root, rd);
                if (!inBounds(anchor)) {
                    v.fail("root " + root + " anchor outside domain");
                } else if (groupOf(anchor) == g) {
                    v.fail("group " + g + " root anchor is own A: " + anchor);
                }
            }
            // each non-root points to same-group A; follow to root. Validate reachability in O(N)
            // with a memoized "known good" set + path compression: an 80^3 solid group has a
            // DFS-path depth of ~470k, so the historical per-node walk to root was O(N*depth) and
            // could take minutes in verify() although the tree itself was valid.
            LongSet good = new LongSet(memberCount * 2 + 8);
            good.add(root);
            LongList chain = new LongList(64);
            for (int i = 0; i < memberCount; i++) {
                long p = m == null ? root : m.get(i);
                if (p == root || good.contains(p)) {
                    continue;
                }
                long cur = p;
                chain.clear();
                boolean reaches = false;
                int guard = 0;
                while (guard <= gSize[g]) {
                    if (cur == root || good.contains(cur)) {
                        reaches = true;
                        break;
                    }
                    int d = armDir(cur);
                    if (d < 0 || d > 5) {
                        break;
                    }
                    long t = BinaryStarMap.offset(cur, d);
                    if (!inBounds(t) || groupOf(t) != g) {
                        break;
                    }
                    chain.add(cur);
                    cur = t;
                    guard++;
                }
                if (!reaches) {
                    v.fail("group " + g + " node " + p + " does not reach root (cycle/broken)");
                    continue;
                }
                for (int k = 0; k < chain.size(); k++) {
                    good.add(chain.get(k));
                }
            }
            // Also validate every non-root's direct target once (cheap, catches bad pointers even
            // for nodes whose descendants were visited first).
            for (int i = 0; i < memberCount; i++) {
                long p = m == null ? root : m.get(i);
                if (p == root) {
                    continue;
                }
                int d = armDir(p);
                if (d < 0 || d > 5) {
                    continue; // already reported above
                }
                long t = BinaryStarMap.offset(p, d);
                if (!inBounds(t) || groupOf(t) != g) {
                    v.fail("non-root " + p + " in group " + g + " points outside group: " + t);
                }
            }
            // no cross-group A-A adjacency and no missing boundary
            for (int i = 0; i < memberCount; i++) {
                long p = m == null ? root : m.get(i);
                for (int d = 0; d < 6; d++) {
                    long n = BinaryStarMap.offset(p, d);
                    if (!inBounds(n)) {
                        continue;
                    }
                    int ng = groupOf(n);
                    if (ng >= 0 && ng != g) {
                        v.fail("cross-group A-A edge " + p + " (g" + g + ") - " + n + " (g" + ng + ")");
                    }
                }
            }
        }
        if (counted != a.size()) {
            v.fail("A index size=" + a.size() + " but group sizes sum=" + counted);
        }
        // check every A index entry is in a live group and listed
        a.forEach((p, val) -> {
            int g = infoGroup(val);
            if (g < 0 || g >= gRoot.length || gRoot[g] < 0) {
                v.fail("A index entry for dead group " + g + " at " + p);
                return true;
            }
            LongList m = gMembers[g];
            int idx = infoIndex(val);
            long at = (m == null) ? (idx == 0 ? gRoot[g] : -1L) : (idx >= 0 && idx < m.size() ? m.get(idx) : -1L);
            if (at != p) {
                v.fail("A index entry " + p + " not at group " + g + " index " + idx);
            }
            return true;
        });
        return v;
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
                    long nn = BinaryStarMap.offset(p, d);
                    if (!inBounds(nn) || seen.contains(nn) || !isA(nn)) {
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
        comps.sort((x, y) -> {
            int c = Integer.compare(x.length, y.length);
            if (c != 0) return c;
            for (int i = 0; i < x.length; i++) {
                c = Long.compare(x[i], y[i]);
                if (c != 0) return c;
            }
            return 0;
        });
        long[] out = new long[sortedCells.length + comps.size()];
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
        for (int g = 0; g < nextGroupId; g++) {
            if (gRoot[g] < 0) continue;
            LongList m = gMembers[g];
            long[] ca = m == null ? new long[]{gRoot[g]} : m.toArray();
            Arrays.sort(ca);
            comps.add(ca);
        }
        comps.sort((x, y) -> {
            int c = Integer.compare(x.length, y.length);
            if (c != 0) return c;
            for (int i = 0; i < x.length; i++) {
                c = Long.compare(x[i], y[i]);
                if (c != 0) return c;
            }
            return 0;
        });
        int total = 0;
        for (long[] c : comps) total += c.length;
        long[] out = new long[total + comps.size()];
        int n = 0;
        for (long[] c : comps) {
            out[n++] = c.length;
            System.arraycopy(c, 0, out, n, c.length);
            n += c.length;
        }
        return Arrays.copyOf(out, n);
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
}
