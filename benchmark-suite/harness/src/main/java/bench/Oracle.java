package bench;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;

/**
 * Independent oracles. Nothing here calls into dev.starbeam.engine or the mod ports.
 *
 * <ol>
 *   <li>{@link #validateGeometry(Geometry)}: independent 6-neighbour BFS over the
 *       baseline passable set (interior minus plugs) on the padded domain: every
 *       passable interior cell must lie in a component that never reaches the PAD
 *       ring; opening the top-centre skin cell must leak; removing the dumbbell
 *       plugs must merge the two rooms without leaking.</li>
 *   <li>{@link #analyze(Geometry, boolean[], boolean)}: independent reconstruction of
 *       Starbeam's A set (passable + barrier on both sides of every axis line),
 *       its 6-connected groups, sealed verdict and canonical partition encoding.
 *       Used to cross-check the real engine after baseline and after workloads.</li>
 * </ol>
 */
public final class Oracle {

    private static final int[] DX = {1, -1, 0, 0, 0, 0};
    private static final int[] DY = {0, 0, 1, -1, 0, 0};
    private static final int[] DZ = {0, 0, 0, 0, 1, -1};

    private Oracle() {
    }

    // ------------------------------------------------------------------
    // Starbeam-state oracle
    // ------------------------------------------------------------------

    public static final class StarbeamState {
        public int aCells;
        public int groups;
        public boolean sealed;
        public int sourceGroupSize;
        public long[] partition;
        public byte[] a;
    }

    /** A = passable cells with a barrier on both sides of every axis line (domain-local). */
    public static byte[] computeA(Geometry g, boolean[] barrier) {
        final int sx = g.sx, sy = g.sy, sz = g.sz, n = sx * sy * sz;
        byte[] cnt = new byte[n];

        // X lines
        for (int y = 0; y < sy; y++) {
            for (int z = 0; z < sz; z++) {
                int base = (y * sz + z) * sx;
                boolean left = false;
                for (int x = 0; x < sx; x++) {
                    int i = base + x;
                    if (barrier[i]) {
                        left = true;
                    } else if (left) {
                        cnt[i]++;
                    }
                }
                boolean right = false;
                for (int x = sx - 1; x >= 0; x--) {
                    int i = base + x;
                    if (barrier[i]) {
                        right = true;
                    } else if (right) {
                        cnt[i]++;
                    }
                }
            }
        }
        // Y lines: line = x * sz + z
        for (int x = 0; x < sx; x++) {
            for (int z = 0; z < sz; z++) {
                int line = x * sz + z;
                boolean lo = false;
                for (int y = 0; y < sy; y++) {
                    int i = (y * sz + z) * sx + x;
                    if (barrier[i]) {
                        lo = true;
                    } else if (lo) {
                        cnt[i]++;
                    }
                }
                boolean hi = false;
                for (int y = sy - 1; y >= 0; y--) {
                    int i = (y * sz + z) * sx + x;
                    if (barrier[i]) {
                        hi = true;
                    } else if (hi) {
                        cnt[i]++;
                    }
                }
            }
        }
        // Z lines: line = x * sy + y
        for (int x = 0; x < sx; x++) {
            for (int y = 0; y < sy; y++) {
                int base = (y * sz) * sx + x;
                boolean lo = false;
                for (int z = 0; z < sz; z++) {
                    int i = base + z * sx;
                    if (barrier[i]) {
                        lo = true;
                    } else if (lo) {
                        cnt[i]++;
                    }
                }
                boolean hi = false;
                for (int z = sz - 1; z >= 0; z--) {
                    int i = base + z * sx;
                    if (barrier[i]) {
                        hi = true;
                    } else if (hi) {
                        cnt[i]++;
                    }
                }
            }
        }
        byte[] a = new byte[n];
        for (int i = 0; i < n; i++) {
            // one point for each of the six directions that has a barrier on that side => 6
            if (!barrier[i] && cnt[i] == 6) {
                a[i] = 1;
            }
        }
        return a;
    }

    /**
     * @param needPartition also build the canonical partition (memory: ~8 bytes per A cell + int[] compId)
     */
    public static StarbeamState analyze(Geometry g, boolean[] barrier, boolean needPartition) {
        final int sx = g.sx, sy = g.sy, sz = g.sz, n = sx * sy * sz;
        StarbeamState out = new StarbeamState();
        byte[] a = computeA(g, barrier);
        out.a = a;
        int aCount = 0;
        for (int i = 0; i < n; i++) aCount += a[i];
        out.aCells = aCount;

        int src = g.sourceIdx();
        int[] compId = new int[n];
        Arrays.fill(compId, -1);
        int[] queue = new int[Math.max(16, aCount)];
        int groups = 0;
        int[] compSizes = new int[16];
        boolean[] compOpen = new boolean[16];
        List<long[]> comps = needPartition ? new ArrayList<>() : null;

        for (int start = 0; start < n; start++) {
            if (a[start] == 0 || compId[start] != -1) continue;
            int gid = groups++;
            if (gid == compSizes.length) {
                compSizes = Arrays.copyOf(compSizes, gid * 2);
                compOpen = Arrays.copyOf(compOpen, gid * 2);
            }
            int head = 0, tail = 0;
            queue[tail++] = start;
            compId[start] = gid;
            int[] members = needPartition ? new int[64] : null;
            int mcount = 0;
            boolean open = false;
            while (head < tail) {
                int cur = queue[head++];
                if (needPartition) {
                    if (mcount == members.length) members = Arrays.copyOf(members, members.length * 2);
                    members[mcount++] = cur;
                }
                int x = cur % sx;
                int t = cur / sx;
                int z = t % sz;
                int y = t / sz;
                for (int d = 0; d < 6; d++) {
                    int nx = x + DX[d], ny = y + DY[d], nz = z + DZ[d];
                    if (nx < 0 || ny < 0 || nz < 0 || nx >= sx || ny >= sy || nz >= sz) {
                        open = true; // A cell touches open vacuum outside the domain
                        continue;
                    }
                    int ni = (ny * sz + nz) * sx + nx;
                    if (a[ni] == 1) {
                        if (compId[ni] == -1) {
                            compId[ni] = gid;
                            queue[tail++] = ni;
                        }
                    } else if (!barrier[ni]) {
                        open = true; // passable non-A neighbour => boundary B contains PASSABLE
                    }
                }
            }
            compSizes[gid] = tail;
            compOpen[gid] = open;
            if (needPartition) {
                long[] arr = new long[mcount];
                for (int j = 0; j < mcount; j++) {
                    int i = members[j];
                    int x = i % sx;
                    int t = i / sx;
                    int z = t % sz;
                    int y = t / sz;
                    arr[j] = dev.starbeam.engine.BinaryStarMap.pack(x, y, z);
                }
                Arrays.sort(arr);
                comps.add(arr);
            }
        }
        out.groups = groups;
        int srcComp = compId[src];
        out.sourceGroupSize = srcComp >= 0 ? compSizes[srcComp] : 0;
        out.sealed = srcComp >= 0 && !compOpen[srcComp];
        if (needPartition) {
            // Same canonical encoding as SealEngine.currentPartition(): each component
            // sorted by engine-packed position, components sorted by (length, lexicographic).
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
            long[] encoded = new long[total + comps.size()];
            int p = 0;
            for (long[] c : comps) {
                encoded[p++] = c.length;
                System.arraycopy(c, 0, encoded, p, c.length);
                p += c.length;
            }
            out.partition = encoded;
        }
        return out;
    }

    // ------------------------------------------------------------------
    // Geometry validation oracle (baseline BFS)
    // ------------------------------------------------------------------

    public static final class GeometryValidation {
        public int passableInterior;
        public int interiorCells;
        public int barrierCells;
        public int plugCells;
        public int skinCells;
        public int oracleGroups;
        public int sourceComponentSize;
        public boolean allInteriorReachableFromSource;
        public boolean allInteriorInClosedComponents;
        public boolean allComponentsClosed;
        public int leakCellsAnyComponent;
        public boolean holeTopCenterLeaks;
        public int holeLeakCells;
        public int holeVisitedCells;
        public int starClosedCells;
        public int starClosedGroups;
        public boolean starClosedEqualsInteriorComponents;
        public boolean plugTestRan;
        public int plugRemovedGroups;
        public boolean plugRemovedLeaks;
        public boolean plugRemovedAllInteriorReachable;
        public int plugRemovedReachableCells;
        public boolean ok;
        public String summary;
    }

    private static final class BfsResult {
        int cells;
        int leakCells;
    }

    /** Flood over passable cells in the padded domain; counts cells whose global coord lies outside the region bbox. */
    private static BfsResult bfs(Geometry g, boolean[] barrier, int start, boolean[] seen, int[] queue) {
        int sx = g.sx, sy = g.sy, sz = g.sz;
        BfsResult r = new BfsResult();
        if (barrier[start]) return r;
        int head = 0, tail = 0;
        queue[tail++] = start;
        seen[start] = true;
        while (head < tail) {
            int cur = queue[head++];
            r.cells++;
            int x = cur % sx;
            int t = cur / sx;
            int z = t % sz;
            int y = t / sz;
            if (!g.inRegion(x, y, z)) r.leakCells++;
            for (int d = 0; d < 6; d++) {
                int nx = x + DX[d], ny = y + DY[d], nz = z + DZ[d];
                if (nx < 0 || ny < 0 || nz < 0 || nx >= sx || ny >= sy || nz >= sz) continue;
                int ni = (ny * sz + nz) * sx + nx;
                if (seen[ni] || barrier[ni]) continue;
                seen[ni] = true;
                queue[tail++] = ni;
            }
        }
        return r;
    }

    public static GeometryValidation validateGeometry(Geometry g) {
        GeometryValidation v = new GeometryValidation();
        v.passableInterior = g.passableInteriorCount;
        v.interiorCells = g.interiorCount;
        v.barrierCells = g.barrierCount;
        v.plugCells = g.plugCount;
        v.skinCells = g.skinCount;
        final int n = g.sx * g.sy * g.sz;
        int[] queue = new int[n];
        boolean[] seen = new boolean[n];

        // Baseline: source component, then every remaining passable interior cell.
        int src = g.sourceIdx();
        BfsResult first = bfs(g, g.barrier0, src, seen, queue);
        v.sourceComponentSize = first.cells;
        v.leakCellsAnyComponent = first.leakCells;
        int groups = 1;
        int visitedInterior = 0;
        for (int i = 0; i < n; i++) {
            if (g.interior[i] && !g.barrier0[i] && !seen[i]) {
                BfsResult r = bfs(g, g.barrier0, i, seen, queue);
                groups++;
                v.leakCellsAnyComponent += r.leakCells;
            }
        }
        for (int i = 0; i < n; i++) {
            if (seen[i] && g.interior[i] && !g.barrier0[i]) visitedInterior++;
        }
        v.oracleGroups = groups;
        v.allInteriorReachableFromSource = (first.cells == g.passableInteriorCount);
        v.allInteriorInClosedComponents = (visitedInterior == g.passableInteriorCount);
        v.allComponentsClosed = (v.leakCellsAnyComponent == 0);

        // Hole test: open the top-centre skin cell.
        boolean[] hole = g.barrier0.clone();
        hole[g.topCenterIdx()] = false;
        boolean[] seen2 = new boolean[n];
        BfsResult hr = bfs(g, hole, src, seen2, queue);
        v.holeTopCenterLeaks = hr.leakCells > 0;
        v.holeLeakCells = hr.leakCells;
        v.holeVisitedCells = hr.cells;

        // Star-closure at baseline must reproduce interior-minus-plugs and its components.
        byte[] a = computeA(g, g.barrier0);
        int ac = 0;
        for (int i = 0; i < n; i++) ac += a[i];
        v.starClosedCells = ac;
        // count components of A (union-find-free BFS using queue and a seen marker)
        int[] aid = new int[n];
        int ag = 0;
        int used = 0;
        for (int s = 0; s < n; s++) {
            if (a[s] == 0 || aid[s] != 0) continue;
            ag++;
            int head = 0, tail = 0;
            queue[tail++] = s;
            aid[s] = 1;
            while (head < tail) {
                int cur = queue[head++];
                used++;
                int x = cur % g.sx;
                int t = cur / g.sx;
                int z = t % g.sz;
                int y = t / g.sz;
                for (int d = 0; d < 6; d++) {
                    int nx = x + DX[d], ny = y + DY[d], nz = z + DZ[d];
                    if (!g.inDomain(nx, ny, nz)) continue;
                    int ni = g.idx(nx, ny, nz);
                    if (a[ni] == 1 && aid[ni] == 0) {
                        aid[ni] = 1;
                        queue[tail++] = ni;
                    }
                }
            }
        }
        v.starClosedGroups = ag;
        boolean starEquals = ac == g.passableInteriorCount && ag == groups;
        // For dumbbell (2 components) star-closure must equal the same 2 components.
        v.starClosedEqualsInteriorComponents = starEquals;

        if (g.plugCount > 0) {
            v.plugTestRan = true;
            boolean[] open = g.barrier0.clone();
            for (int i = 0; i < n; i++) if (g.plug[i]) open[i] = false;
            boolean[] seen3 = new boolean[n];
            BfsResult pr = bfs(g, open, src, seen3, queue);
            int pg = 1;
            for (int i = 0; i < n; i++) {
                if (g.interior[i] && !seen3[i]) {
                    bfs(g, open, i, seen3, queue);
                    pg++;
                }
            }
            int got = 0;
            for (int i = 0; i < n; i++) if (seen3[i] && g.interior[i]) got++;
            v.plugRemovedGroups = pg;
            v.plugRemovedLeaks = pr.leakCells > 0;
            v.plugRemovedReachableCells = pr.cells;
            v.plugRemovedAllInteriorReachable = got == g.interiorCount;
        }

        boolean baseOk = v.allInteriorInClosedComponents && v.allComponentsClosed && v.holeTopCenterLeaks
                && v.starClosedEqualsInteriorComponents;
        if (g.passableInteriorCount == 0) baseOk = false;
        if (g.plugCount == 0) {
            baseOk &= v.oracleGroups == 1 && v.allInteriorReachableFromSource;
        } else {
            baseOk &= v.plugRemovedGroups == 1 && !v.plugRemovedLeaks && v.plugRemovedAllInteriorReachable;
        }
        v.ok = baseOk;
        v.summary = "interior=" + g.interiorCount + " passableInterior=" + g.passableInteriorCount
                + " barrier=" + g.barrierCount + " (skin=" + g.skinCount + ", plugs=" + g.plugCount + ")"
                + " groups=" + groups + " sourceComp=" + first.cells
                + " leakCells=" + v.leakCellsAnyComponent
                + " holeLeaks=" + v.holeTopCenterLeaks + " (" + v.holeLeakCells + " cells outside region)"
                + " A=" + ac + " A-groups=" + ag
                + (v.plugTestRan ? " plugRemoved: groups=" + v.plugRemovedGroups + " reach=" + v.plugRemovedReachableCells + " leak=" + v.plugRemovedLeaks : "");
        return v;
    }
}
