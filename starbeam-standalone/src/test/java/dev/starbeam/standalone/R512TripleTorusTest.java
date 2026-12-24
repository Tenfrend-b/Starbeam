package dev.starbeam.standalone;

import org.junit.jupiter.api.Test;

import java.util.Random;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * R512³ extreme shape (three orthogonal tori XY/XZ/YZ, centre (511.5,511.5,511.5), R=479, r=32):
 * analytic formula counts, six-intersection evidence, pairwise-overlap / cut-cell counts and
 * shell/star-closure checks. The full 28M-A engine run is the {@code extreme-cube} benchmark, not
 * a unit test.
 */
class R512TripleTorusTest {
    // ---- exact counts from the design note / exact enumeration ----
    private static final long A_EACH = 9_689_320L;
    private static final long UNION = 28_016_376L;
    private static final long PAIR = 350_528L;
    private static final long ONLY_ONE_EACH = 8_988_264L;
    private static final long ALL_PAIRS = 1_051_584L;   // 3 * 350,528
    private static final long ISOLATE_XY = 701_056L;    // 2 * 350,528
    private static final long SHELL = 1_483_392L;
    private static final long CUT = 192_580L;
    private static final long CUT_XY_ONLY = 179_668L;
    private static final long CUT_XY_XZ = 6_456L;
    private static final long CUT_XY_YZ = 6_456L;
    private static final long ARC_LT = 13_815_608L;
    private static final long ARC_GT = 14_008_188L;

    @Test
    void formulaCountsMasksIntersectionsAndCutPlane() {
        assertEquals(1024, R512TripleTorus.DOMAIN);
        assertEquals(479.0, R512TripleTorus.MAJOR_RADIUS);
        assertEquals(32.0, R512TripleTorus.TUBE_RADIUS);
        assertEquals(447.0, R512TripleTorus.INNER_RADIUS);
        assertEquals(512.0, R512TripleTorus.OUTER_RADIUS);

        // Each of the three tori has the same A count as the single R512 torus.
        assertEquals(A_EACH, R512TripleTorus.forEachTorus(R512TripleTorus.XY, (x, y, z) -> {
        }));
        assertEquals(A_EACH, R512TripleTorus.forEachTorus(R512TripleTorus.XZ, (x, y, z) -> {
        }));
        assertEquals(A_EACH, R512TripleTorus.forEachTorus(R512TripleTorus.YZ, (x, y, z) -> {
        }));

        // One union pass: exact A count, mask histogram, cut breakdown, and a reservoir A sample.
        final long[] hist = new long[8];
        final long[] cutByMask = new long[8];
        final long[] arcs = new long[3]; // z<511, z==511, z>511
        final long[] x1 = {0};
        final int k = 200;
        final int[][] sample = new int[k][];
        final long[] seen = {0};
        final Random rr = new Random(20261224L);
        long union = R512TripleTorus.forEachA((x, y, z) -> {
            int m = R512TripleTorus.mask(x, y, z);
            assertTrue(m != 0, "forEachA yielded a non-A cell " + x + "," + y + "," + z);
            hist[m]++;
            if (z < 511) {
                arcs[0]++;
            } else if (z == 511) {
                arcs[1]++;
                cutByMask[m]++;
            } else {
                arcs[2]++;
            }
            if (x == 1) {
                x1[0]++;
            }
            long n = ++seen[0];
            if (n <= k) {
                sample[(int) n - 1] = new int[]{x, y, z};
            } else {
                long j = rr.nextLong() % n;
                if (j < 0) {
                    j += n;
                }
                if (j < k) {
                    sample[(int) j] = new int[]{x, y, z};
                }
            }
        });
        assertEquals(UNION, union);
        assertEquals(UNION, R512TripleTorus.countA());
        assertEquals(ONLY_ONE_EACH, hist[R512TripleTorus.XY], "XY-only cells");
        assertEquals(ONLY_ONE_EACH, hist[R512TripleTorus.XZ], "XZ-only cells");
        assertEquals(ONLY_ONE_EACH, hist[R512TripleTorus.YZ], "YZ-only cells");
        assertEquals(PAIR, hist[R512TripleTorus.XY_XZ], "XY∩XZ overlap cells");
        assertEquals(PAIR, hist[R512TripleTorus.XY_YZ], "XY∩YZ overlap cells");
        assertEquals(PAIR, hist[R512TripleTorus.XZ_YZ], "XZ∩YZ overlap cells");
        assertEquals(0, hist[R512TripleTorus.ALL], "no triple overlap");
        assertEquals(ONLY_ONE_EACH, hist[R512TripleTorus.XY]);
        assertEquals(ALL_PAIRS, hist[3] + hist[5] + hist[6]);
        assertEquals(ISOLATE_XY, hist[3] + hist[5]);
        assertEquals(UNION, hist[1] + hist[2] + hist[4] + hist[3] + hist[5] + hist[6]);
        assertEquals(676L, x1[0], "A cells on x=1 layer");

        // z-arcs from the union pass.
        assertEquals(ARC_LT, arcs[0]);
        assertEquals(CUT, arcs[1]);
        assertEquals(ARC_GT, arcs[2]);
        assertEquals(UNION, arcs[0] + arcs[1] + arcs[2]);

        // Cut plane z=511: 192,580 cells, all belong to T_XY:
        // 179,668 XY-only + 6,456 XY∩XZ + 6,456 XY∩YZ; no XZ-only or YZ-only cut cells.
        assertEquals(CUT_XY_ONLY, cutByMask[R512TripleTorus.XY]);
        assertEquals(CUT_XY_XZ, cutByMask[R512TripleTorus.XY_XZ]);
        assertEquals(CUT_XY_YZ, cutByMask[R512TripleTorus.XY_YZ]);
        assertEquals(0, cutByMask[2]);
        assertEquals(0, cutByMask[4]);
        assertEquals(CUT, cutByMask[1] + cutByMask[3] + cutByMask[5]);
        int[][] cut = R512TripleTorus.cutCells();
        assertEquals(CUT, cut.length);
        long co = 0, c3 = 0, c5 = 0;
        for (int[] p : cut) {
            assertEquals(511, p[2]);
            assertTrue(R512TripleTorus.isCutCell(p[0], p[1], p[2]));
            int m = R512TripleTorus.mask(p[0], p[1], p[2]);
            if (m == 1) {
                co++;
            } else if (m == 3) {
                c3++;
            } else if (m == 5) {
                c5++;
            } else {
                throw new AssertionError("unexpected cut mask " + m + " at " + java.util.Arrays.toString(p));
            }
        }
        assertEquals(CUT_XY_ONLY, co);
        assertEquals(CUT_XY_XZ, c3);
        assertEquals(CUT_XY_YZ, c5);

        // Pairwise-overlap cell lists (mask 3 = the 350,528-cell XY∩XZ junction set).
        int[][] j3 = R512TripleTorus.junctionCells(3);
        assertEquals(PAIR, j3.length);
        for (int[] p : j3) {
            assertEquals(3, R512TripleTorus.mask(p[0], p[1], p[2]));
            assertTrue(R512TripleTorus.isPairOverlap(p[0], p[1], p[2]));
            assertTrue(R512TripleTorus.isXYXZOverlap(p[0], p[1], p[2]));
        }

        // Six centreline crossings: the six representative cells near (c±R,c,c) etc. each belong
        // to exactly the expected pair (two tori), never to a third.
        assertEquals(3, R512TripleTorus.mask(990, 511, 511), "near (c+R,c,c): XY∩XZ");
        assertEquals(3, R512TripleTorus.mask(33, 511, 511), "near (c-R,c,c): XY∩XZ");
        assertEquals(5, R512TripleTorus.mask(511, 990, 511), "near (c,c+R,c): XY∩YZ");
        assertEquals(5, R512TripleTorus.mask(511, 33, 511), "near (c,c-R,c): XY∩YZ");
        assertEquals(6, R512TripleTorus.mask(511, 511, 990), "near (c,c,c+R): XZ∩YZ");
        assertEquals(6, R512TripleTorus.mask(511, 511, 33), "near (c,c,c-R): XZ∩YZ");

        // Source / single-break are XY-only and above the cut plane.
        assertEquals(1, R512TripleTorus.mask(R512TripleTorus.SOURCE_X, R512TripleTorus.SOURCE_Y, R512TripleTorus.SOURCE_Z));
        assertEquals(1, R512TripleTorus.mask(R512TripleTorus.SINGLE_BREAK_X, R512TripleTorus.SINGLE_BREAK_Y, R512TripleTorus.SINGLE_BREAK_Z));
        assertTrue(R512TripleTorus.isA(R512TripleTorus.SOURCE_X, R512TripleTorus.SOURCE_Y, R512TripleTorus.SOURCE_Z));
        assertTrue(R512TripleTorus.isA(R512TripleTorus.SINGLE_BREAK_X, R512TripleTorus.SINGLE_BREAK_Y, R512TripleTorus.SINGLE_BREAK_Z));
        assertTrue(R512TripleTorus.SOURCE_Z > R512TripleTorus.CUT_Z);
        assertTrue(R512TripleTorus.SINGLE_BREAK_Z > R512TripleTorus.CUT_Z);
        assertFalse(R512TripleTorus.isCutCell(R512TripleTorus.SOURCE_X, R512TripleTorus.SOURCE_Y, R512TripleTorus.SOURCE_Z));
        assertFalse(R512TripleTorus.isCutCell(R512TripleTorus.SINGLE_BREAK_X, R512TripleTorus.SINGLE_BREAK_Y, R512TripleTorus.SINGLE_BREAK_Z));

        // Other probes: baseline XY-only cells, XZ∩YZ cells, hole, domain edges.
        assertEquals(1, R512TripleTorus.mask(850, 850, 520));
        assertEquals(1, R512TripleTorus.mask(850, 850, 521));
        assertEquals(1, R512TripleTorus.mask(850, 850, 510));
        assertEquals(1, R512TripleTorus.mask(850, 850, 512));
        assertEquals(6, R512TripleTorus.mask(511, 511, 1006));
        assertEquals(6, R512TripleTorus.mask(511, 511, 32));
        assertEquals(0, R512TripleTorus.mask(511, 511, 511), "hole centre is not A");
        assertEquals(0, R512TripleTorus.mask(0, 511, 511));
        assertEquals(0, R512TripleTorus.mask(1023, 511, 511));
        assertTrue(R512TripleTorus.isA(1, 511, 511));
        assertTrue(R512TripleTorus.isA(1022, 511, 511));
        assertEquals(3, R512TripleTorus.mask(1, 511, 511));
        assertEquals(3, R512TripleTorus.mask(1022, 511, 511));

        // Sample A cells' open-world star-closure: first non-A along each of the six rays is shell.
        final int[] dx = {1, -1, 0, 0, 0, 0};
        final int[] dy = {0, 0, 1, -1, 0, 0};
        final int[] dz = {0, 0, 0, 0, 1, -1};
        int nonNull = 0;
        int rays = 0;
        for (int[] p : sample) {
            if (p == null) {
                continue;
            }
            nonNull++;
            for (int d = 0; d < 6; d++) {
                int x = p[0] + dx[d], y = p[1] + dy[d], z = p[2] + dz[d];
                while (x >= 0 && y >= 0 && z >= 0 && x < 1024 && y < 1024 && z < 1024
                        && R512TripleTorus.isA(x, y, z)) {
                    x += dx[d];
                    y += dy[d];
                    z += dz[d];
                }
                assertTrue(R512TripleTorus.isShell(x, y, z),
                        "open-world ray " + d + " from A cell " + p[0] + "," + p[1] + "," + p[2]
                                + " must hit the 1-cell shell at " + x + "," + y + "," + z);
                rays++;
            }
        }
        assertTrue(nonNull > 0);
        assertTrue(rays > 0);
    }

    @Test
    void shellCountAndShellProbes() {
        assertEquals(SHELL, R512TripleTorus.countShell());
        assertTrue(R512TripleTorus.isShell(0, 511, 511), "outer domain-edge shell cell on -x");
        assertTrue(R512TripleTorus.isShell(1023, 511, 511), "outer domain-edge shell cell on +x");
        assertTrue(R512TripleTorus.isShell(850, 850, 544), "shell above an XY-only cell (z=544)");
        assertFalse(R512TripleTorus.isShell(850, 850, 545), "open air above the shell");
        assertTrue(R512TripleTorus.isShell(850, 850, 479), "shell below an XY-only cell (z=479)");
        assertFalse(R512TripleTorus.isShell(850, 850, 478), "open air below the shell");
        assertFalse(R512TripleTorus.isShell(511, 511, 511), "hole centre is open air, not shell");
        assertFalse(R512TripleTorus.isShell(1, 511, 511), "A cell is not shell");
        assertFalse(R512TripleTorus.isShell(850, 850, 520), "A cell is not shell");
    }
}
