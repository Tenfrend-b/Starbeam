package dev.starbeam.standalone;

/**
 * R512³ extreme shape: three orthogonal tori (XY, XZ, YZ planes) with the same centre, tube
 * radius 32 and centreline radius 479, in the full {@code 1024^3} domain.
 *
 * <h2>Definition</h2>
 * <pre>
 *   c = 511.5, R = 479, r = 32
 *   T_XY: (sqrt((x-c)^2 + (y-c)^2) - R)^2 + (z-c)^2 &lt;= r^2
 *   T_XZ: (sqrt((x-c)^2 + (z-c)^2) - R)^2 + (y-c)^2 &lt;= r^2
 *   T_YZ: (sqrt((y-c)^2 + (z-c)^2) - R)^2 + (x-c)^2 &lt;= r^2
 *   A = T_XY | T_XZ | T_YZ
 * </pre>
 *
 * <p><b>Why equal radii / R = 479.</b> Two orthogonal coordinate-plane centreline circles with the
 * same centre intersect exactly when their radii are equal (they meet on their shared axis); three
 * pairwise intersections (the six centreline points) therefore force one common R. With the
 * outer-radius-512 / 1-cell-shell convention of {@link R512Torus}, R = 512 - 1 - 32 = 479 is the
 * largest integer radius that keeps A off every domain boundary and leaves a complete 1-cell shell.
 * Smaller common radii also give six points but fewer A cells.</p>
 *
 * <h2>Six intersections (centreline-circle crossings, absolute cell-centre coordinates)</h2>
 * <pre>
 *   T_XY ∩ T_XZ: (32.5, 511.5, 511.5) and (990.5, 511.5, 511.5)     (c-R,c,c), (c+R,c,c)
 *   T_XY ∩ T_YZ: (511.5, 32.5, 511.5) and (511.5, 990.5, 511.5)     (c,c-R,c), (c,c+R,c)
 *   T_XZ ∩ T_YZ: (511.5, 511.5, 32.5) and (511.5, 511.5, 990.5)     (c,c,c-R), (c,c,c+R)
 * </pre>
 * Each pair's tubes overlap in a 3-D blob around each crossing: exactly {@code 350,528} cells per
 * pair, with zero triple-overlap cells. Each torus has {@code 9,689,320} cells; the union has
 * {@code 28,016,376} cells and is one sealed 6-connected group. The open-world shell is
 * {@code 1,483,392} cells. In the XY-plane cut {@code z = 511} there are {@code 192,580} A cells
 * (all belong to T_XY): blocking them splits the union into two groups
 * ({@code 13,815,608} for z &lt; 511 and {@code 14,008,188} for z &gt; 511). Removing all
 * {@code XY∩XZ} overlap cells ({@code 350,528}) does <em>not</em> split the union (a false split:
 * XY and XZ remain connected through YZ); removing all pairwise overlap cells ({@code 1,051,584})
 * splits it into 12 equal arcs of {@code 2,247,066} cells each.
 *
 * <p>All predicates use the same exact integer test as {@link R512Torus}: with doubled offsets
 * {@code a = 2*u - 1023} for the two in-plane coordinates and {@code d = 2*w - 1023} for the
 * tube-normal coordinate, {@code q = a^2+b^2} and
 * {@code L = q + 4R^2 + d^2 - 4r^2}; the cell is in that torus iff
 * {@code L <= 0 || L^2 <= 16 R^2 q}.</p>
 */
public final class R512TripleTorus {
    private R512TripleTorus() {
    }

    public static final int DOMAIN = 1024;
    public static final double CENTER = 511.5;
    public static final double MAJOR_RADIUS = 479.0;
    public static final double TUBE_RADIUS = 32.0;
    public static final double INNER_RADIUS = MAJOR_RADIUS - TUBE_RADIUS;
    /** Outer radius including the 1-cell shell: 479 + 32 + 1 = 512. */
    public static final double OUTER_RADIUS = MAJOR_RADIUS + TUBE_RADIUS + 1.0;

    /** Torus membership bits returned by {@link #mask(int, int, int)}. */
    public static final int XY = 1;
    public static final int XZ = 2;
    public static final int YZ = 4;
    public static final int XY_XZ = XY | XZ;   // 3
    public static final int XY_YZ = XY | YZ;   // 5
    public static final int XZ_YZ = XZ | YZ;   // 6
    public static final int ALL = XY | XZ | YZ; // 7 (never present; triple overlap is 0)

    /** Cut plane: all A cells on z=511 (192,580 cells; all belong to T_XY). */
    public static final int CUT_Z = 511;

    /** Source/query cell: XY-only, z=520 > 511 (survives the cut), away from all crossings. */
    public static final int SOURCE_X = 850;
    public static final int SOURCE_Y = 850;
    public static final int SOURCE_Z = 520;

    /** Single A- cell: XY-only, adjacent to the source, z=521 > 511 (not on the cut plane). */
    public static final int SINGLE_BREAK_X = 850;
    public static final int SINGLE_BREAK_Y = 850;
    public static final int SINGLE_BREAK_Z = 521;

    private static final long RR = (long) MAJOR_RADIUS * (long) MAJOR_RADIUS;
    private static final long FOUR_RR = 4L * RR;
    private static final long SIXTEEN_RR = 16L * RR;
    private static final long FOUR_R2 = 4L * (long) TUBE_RADIUS * (long) TUBE_RADIUS;
    private static final int[] DX = {1, -1, 0, 0, 0, 0};
    private static final int[] DY = {0, 0, 1, -1, 0, 0};
    private static final int[] DZ = {0, 0, 0, 0, 1, -1};

    private static boolean inDomain(int x, int y, int z) {
        return (x | y | z) >= 0 && x < DOMAIN && y < DOMAIN && z < DOMAIN;
    }

    private static boolean inTube(long q, long d) {
        long L = q + FOUR_RR + d * d - FOUR_R2;
        if (L <= 0L) {
            return true;
        }
        return L * L <= SIXTEEN_RR * q;
    }

    /** True iff the cell is in T_XY (ring in the XY plane at z = 511.5; tube-normal offset is z). */
    public static boolean inXY(int x, int y, int z) {
        if (!inDomain(x, y, z)) {
            return false;
        }
        long a = 2L * x - 1023L, b = 2L * y - 1023L, d = 2L * z - 1023L;
        return inTube(a * a + b * b, d);
    }

    /** True iff the cell is in T_XZ (ring in the XZ plane at y = 511.5; tube-normal offset is y). */
    public static boolean inXZ(int x, int y, int z) {
        if (!inDomain(x, y, z)) {
            return false;
        }
        long a = 2L * x - 1023L, b = 2L * z - 1023L, d = 2L * y - 1023L;
        return inTube(a * a + b * b, d);
    }

    /** True iff the cell is in T_YZ (ring in the YZ plane at x = 511.5; tube-normal offset is x). */
    public static boolean inYZ(int x, int y, int z) {
        if (!inDomain(x, y, z)) {
            return false;
        }
        long a = 2L * y - 1023L, b = 2L * z - 1023L, d = 2L * x - 1023L;
        return inTube(a * a + b * b, d);
    }

    /** Union membership: true iff the cell is in at least one of the three tori. */
    public static boolean isA(int x, int y, int z) {
        return inXY(x, y, z) || inXZ(x, y, z) || inYZ(x, y, z);
    }

    /** Membership bitmask: bit 1 = XY, bit 2 = XZ, bit 4 = YZ (0 = not A, 7 = would be triple overlap). */
    public static int mask(int x, int y, int z) {
        int m = 0;
        if (inXY(x, y, z)) {
            m |= XY;
        }
        if (inXZ(x, y, z)) {
            m |= XZ;
        }
        if (inYZ(x, y, z)) {
            m |= YZ;
        }
        return m;
    }

    /** Exactly-two-torus cells (mask 3, 5 or 6): 1,051,584 cells in total. */
    public static boolean isPairOverlap(int x, int y, int z) {
        int m = mask(x, y, z);
        return m == XY_XZ || m == XY_YZ || m == XZ_YZ;
    }

    /** XY∩XZ overlap only (mask 3): 350,528 cells around the two x-axis crossings. */
    public static boolean isXYXZOverlap(int x, int y, int z) {
        return mask(x, y, z) == XY_XZ;
    }

    public static boolean isSingleBreakCell(int x, int y, int z) {
        return x == SINGLE_BREAK_X && y == SINGLE_BREAK_Y && z == SINGLE_BREAK_Z;
    }

    public static boolean isCutCell(int x, int y, int z) {
        return z == CUT_Z && isA(x, y, z);
    }

    @FunctionalInterface
    public interface CellVisitor {
        void visit(int x, int y, int z);
    }

    /**
     * Analytic enumeration of one torus's cells. {@code plane} is {@link #XY}, {@link #XZ} or
     * {@link #YZ}. The two loop coordinates are the ring-plane coordinates, the swept interval is
     * the tube-normal coordinate; the final test is the exact predicate. Returns that torus's
     * count (9,689,320 each).
     */
    public static long forEachTorus(int plane, CellVisitor visitor) {
        if (plane != XY && plane != XZ && plane != YZ) {
            throw new IllegalArgumentException("plane must be XY, XZ or YZ: " + plane);
        }
        final double r2 = TUBE_RADIUS * TUBE_RADIUS;
        long count = 0;
        for (int u = 0; u < DOMAIN; u++) {
            long au = 2L * u - 1023L;
            for (int v = 0; v < DOMAIN; v++) {
                long av = 2L * v - 1023L;
                long q = au * au + av * av;
                double rho = Math.sqrt((double) q) * 0.5;
                double radial = rho - MAJOR_RADIUS;
                double dr2 = radial * radial;
                if (dr2 > r2 + 1e-9) {
                    continue;
                }
                double h = Math.sqrt(Math.max(0.0, r2 - dr2));
                int lo = Math.max(0, (int) Math.floor(CENTER - h) - 1);
                int hi = Math.min(DOMAIN - 1, (int) Math.ceil(CENTER + h) + 1);
                for (int w = lo; w <= hi; w++) {
                    long d = 2L * w - 1023L;
                    if (!inTube(q, d)) {
                        continue;
                    }
                    if (plane == XY) {
                        visitor.visit(u, v, w);
                    } else if (plane == XZ) {
                        visitor.visit(u, w, v);
                    } else {
                        visitor.visit(w, u, v);
                    }
                    count++;
                }
            }
        }
        return count;
    }

    /**
     * Visits every union A cell exactly once, in deterministic order: all T_XY cells, then T_XZ
     * cells not in T_XY, then T_YZ cells not in T_XY or T_XZ. Returns the union A count
     * ({@code 28,016,376}).
     */
    public static long forEachA(CellVisitor visitor) {
        final long[] count = {0L};
        forEachTorus(XY, (x, y, z) -> {
            visitor.visit(x, y, z);
            count[0]++;
        });
        forEachTorus(XZ, (x, y, z) -> {
            if (!inXY(x, y, z)) {
                visitor.visit(x, y, z);
                count[0]++;
            }
        });
        forEachTorus(YZ, (x, y, z) -> {
            if (!inXY(x, y, z) && !inXZ(x, y, z)) {
                visitor.visit(x, y, z);
                count[0]++;
            }
        });
        return count[0];
    }

    /** Analytic union A count (28,016,376). */
    public static long countA() {
        return forEachA((x, y, z) -> {
        });
    }

    /**
     * All A cells on the cut plane z=511 (192,580 cells), deterministic order x asc then y asc.
     */
    public static int[][] cutCells() {
        java.util.List<int[]> cells = new java.util.ArrayList<>(200_000);
        forEachA((x, y, z) -> {
            if (z == CUT_Z) {
                cells.add(new int[]{x, y, z});
            }
        });
        return cells.toArray(new int[0][]);
    }

    /**
     * Cells whose membership mask is exactly {@code mask}: e.g. 3/5/6 -> 350,528 cells each,
     * {3,5} -> 701,056, {3,5,6} -> 1,051,584. Deterministic order (union enumeration order).
     */
    public static int[][] cellsWithMask(java.util.function.IntPredicate maskPredicate, int expected) {
        java.util.List<int[]> cells = new java.util.ArrayList<>(expected);
        forEachA((x, y, z) -> {
            if (maskPredicate.test(mask(x, y, z))) {
                cells.add(new int[]{x, y, z});
            }
        });
        return cells.toArray(new int[0][]);
    }

    /** Cells with a single exact mask value (e.g. 3 -> XY∩XZ overlap, 350,528 cells). */
    public static int[][] junctionCells(int maskValue) {
        return cellsWithMask(m -> m == maskValue, 350_528);
    }

    /** All pairwise-overlap cells (masks 3, 5 and 6): 1,051,584 cells. */
    public static int[][] pairOverlapCells() {
        return cellsWithMask(m -> m == XY_XZ || m == XY_YZ || m == XZ_YZ, 1_051_584);
    }

    // ------------------------------------------------------------------
    // open-world / thin-shell representation
    // ------------------------------------------------------------------

    /**
     * Open-world thin shell cell: not in A, inside the domain, and 6-adjacent to at least one A
     * cell. These are the barrier cells of the open-world R512³ variant (1-cell shell); every
     * other non-A cell is passable open air.
     */
    public static boolean isShell(int x, int y, int z) {
        if (!inDomain(x, y, z) || isA(x, y, z)) {
            return false;
        }
        for (int d = 0; d < 6; d++) {
            if (isA(x + DX[d], y + DY[d], z + DZ[d])) {
                return true;
            }
        }
        return false;
    }

    private static long key(int x, int y, int z) {
        return ((long) x << 20) | ((long) y << 10) | z;
    }

    /**
     * Visits every open-world shell cell once (deduplicated), in no particular order. Returns the
     * shell count (1,483,392 for R512³).
     */
    public static long forEachShell(CellVisitor visitor) {
        java.util.HashSet<Long> set = new java.util.HashSet<>(3_000_000);
        forEachA((x, y, z) -> {
            for (int d = 0; d < 6; d++) {
                int nx = x + DX[d], ny = y + DY[d], nz = z + DZ[d];
                if (inDomain(nx, ny, nz) && !isA(nx, ny, nz)) {
                    set.add(key(nx, ny, nz));
                }
            }
        });
        for (long k : set) {
            visitor.visit((int) (k >>> 20), (int) ((k >>> 10) & 1023L), (int) (k & 1023L));
        }
        return set.size();
    }

    /** Number of open-world shell barrier cells (1,483,392). */
    public static long countShell() {
        return forEachShell((x, y, z) -> {
        });
    }

    /** Human-readable geometric summary for reports/tests. */
    public static String summary() {
        return "R512^3 triple torus: domain=1024^3 centre=(511.5,511.5,511.5) R=479 r=32 outerR=512; "
                + "3 orthogonal tori (XY,XZ,YZ), 6 centreline crossings, per-torus A=9,689,320, "
                + "pair overlap=350,528 each, triple overlap=0, union A=28,016,376, shell=1,483,392, one sealed group";
    }
}
