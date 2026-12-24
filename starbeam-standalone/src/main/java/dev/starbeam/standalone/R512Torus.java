package dev.starbeam.standalone;

/**
 * R512 extreme shape ("大环" / big torus) for the standalone-only stress benchmark.
 *
 * <h2>Geometry convention (tube radius 32, outer radius 512)</h2>
 * <ul>
 *   <li>Domain: the full {@code 1024^3} StarMap domain, cell centres at integer coordinates
 *       {@code (x,y,z)} in {@code 0..1023}; continuous centre {@code (511.5, 511.5, 511.5)}.</li>
 *   <li>Ring plane: XZ at {@code y = 511.5}; the ring's centreline circle has radius
 *       {@code R = 479} around {@code (511.5, 511.5)} in XZ.</li>
 *   <li>Tube: circular cross-section of radius {@code r = 32} around the centreline
 *       (distance from the circle: {@code d^2 = (sqrt((x-cx)^2+(z-cz)^2) - R)^2 + (y-cy)^2}).
 *       A cell is <b>A</b> iff {@code d <= 32}. So A's nominal radial extent is
 *       {@code R - r = 447} to {@code R + r = 511}; over actual cell centres rho is
 *       {@code 447.006 .. 510.996}.</li>
 *   <li>Everything that is not A is <b>barrier</b> in the solid-rock contrast world. In the
 *       open-world representation the barriers are the 1-cell-thick shell: non-A, in-domain cells
 *       6-adjacent to A ({@code 524,544} cells); everything else is passable open air. A is
 *       bounded and surrounded by barrier (the outermost barrier cells at x/z = 0 and 1023 act as
 *       the 1-cell shell at radial 512), so every A cell is star-closed along +-x, +-y, +-z and
 *       the torus is one sealed group in the baseline.</li>
 * </ul>
 *
 * <p><b>Radius interpretation note.</b> "大环半径 512" is taken here as the <em>outer radius</em>
 * 512 <em>including the 1-cell shell</em>: centreline {@code 512 - 1 - 32 = 479}. If it were read
 * as the centreline radius with tube 32, the tube would span radial 480..544; at x = 1023
 * ({@code rho = 511.5}) the radial offset would be -0.5, so that domain-boundary cell would be A
 * and the outer 1-cell shell would be lost. The outer-radius-512 convention (R = 479) is the one
 * measured here. R = 480 already puts A on the domain boundary; R = 479 is the largest integer
 * radius that keeps A off every boundary and preserves the 1-cell shell.</p>
 *
 * <p>Only A cells are ever enumerated/visited (analytic column-wise sweep over 1024 x 1024 XZ
 * columns; ~9.69M cells), never the full 1024^3 domain. The baseline is built through the normal
 * standalone host: a barrier-default {@link VirtualWorld} whose exceptions are the A cells, then
 * the region scans only those exceptions into a default-barrier {@code BinaryStarMap}.</p>
 */
public final class R512Torus {
    private R512Torus() {
    }

    public static final int DOMAIN = 1024;
    /** Continuous centre of the 1024^3 domain (cell centres at integer coordinates). */
    public static final double CENTER = 511.5;
    /** Centreline radius: outer radius 512 - 1-cell shell - tube radius 32. */
    public static final double MAJOR_RADIUS = 479.0;
    public static final double TUBE_RADIUS = 32.0;
    /** Inner radial extent of A: 479 - 32 = 447. */
    public static final double INNER_RADIUS = MAJOR_RADIUS - TUBE_RADIUS;
    /** Outer radius including the 1-cell shell: 479 + 32 + 1 = 512. */
    public static final double OUTER_RADIUS = MAJOR_RADIUS + TUBE_RADIUS + 1.0;

    /** Source / query cell (inside A on the +z outer side of the ring). */
    public static final int SOURCE_X = 511;
    public static final int SOURCE_Y = 511;
    public static final int SOURCE_Z = 1006;

    /** "Single-cell A-" edit: one A cell in the tube wall, not on the cut plane. */
    public static final int SINGLE_BREAK_X = 1006;
    public static final int SINGLE_BREAK_Y = 511;
    public static final int SINGLE_BREAK_Z = 510;

    /**
     * Cut plane: z = 511. The ring circle crosses this plane at two places (x ~= 32.5 and
     * x ~= 990.5), so blocking every A cell with z=511 severs the tube at TWO cross-sections and
     * splits the torus into two arcs/groups (z &lt; 511 and z &gt; 511).
     */
    public static final int CUT_Z = 511;
    /** Cells with x below this are the inner (x ~= 32.5) cut cross-section. */
    public static final int CUT_INNER_MAX_X = 511;

    /**
     * One-cell bridge used by the optional near-split probe: a cell in the middle of the inner
     * cross-section. Blocking every other z=511 A cell leaves a single-cell hinge, so the torus is
     * still one group; blocking this cell too gives the real two-cross-section split.
     */
    public static final int NEAR_SPLIT_BRIDGE_X = 34;
    public static final int NEAR_SPLIT_BRIDGE_Y = 511;
    public static final int NEAR_SPLIT_BRIDGE_Z = 511;

    // Exact integer predicate constants (see inTube): L = q + 4R^2 + d^2 - 4r^2.
    private static final long RR = (long) MAJOR_RADIUS * (long) MAJOR_RADIUS;
    private static final long FOUR_RR = 4L * RR;
    private static final long SIXTEEN_RR = 16L * RR;
    private static final long FOUR_R2 = 4L * (long) TUBE_RADIUS * (long) TUBE_RADIUS;

    private static boolean inDomain(int x, int y, int z) {
        return (x | y | z) >= 0 && x < DOMAIN && y < DOMAIN && z < DOMAIN;
    }

    /**
     * Exact test of {@code (sqrt(q)/2 - R)^2 + (d/2)^2 <= r^2} where {@code q = a^2+b^2} and
     * {@code a,b,d} are doubled cell-centre offsets (odd integers). Multiplying by 4 gives
     * {@code q + 4R^2 + d^2 - 4r^2 <= 4R sqrt(q)}; with
     * {@code L = q + 4R^2 + d^2 - 4r^2} this is {@code L <= 0 || L^2 <= 16 R^2 q}.
     */
    private static boolean inTube(long q, long d) {
        long L = q + FOUR_RR + d * d - FOUR_R2;
        if (L <= 0L) {
            return true;
        }
        return L * L <= SIXTEEN_RR * q;
    }

    /** True iff the world cell (integer cell centre) is in the torus A set. */
    public static boolean isA(int x, int y, int z) {
        if (!inDomain(x, y, z)) {
            return false;
        }
        long a = 2L * x - 1023L;
        long b = 2L * z - 1023L;
        long d = 2L * y - 1023L;
        return inTube(a * a + b * b, d);
    }

    public static boolean isSingleBreakCell(int x, int y, int z) {
        return x == SINGLE_BREAK_X && y == SINGLE_BREAK_Y && z == SINGLE_BREAK_Z;
    }

    public static boolean isNearSplitBridgeCell(int x, int y, int z) {
        return x == NEAR_SPLIT_BRIDGE_X && y == NEAR_SPLIT_BRIDGE_Y && z == NEAR_SPLIT_BRIDGE_Z;
    }

    /** All A cells on the cut plane z=511 (each becomes barrier to sever the ring at two cross-sections). */
    public static boolean isCutCell(int x, int y, int z) {
        return z == CUT_Z && isA(x, y, z);
    }

    /** Inner (x ~= 32.5) cut cross-section: A cells with z=511 and x &lt; 512. */
    public static boolean isInnerCutCell(int x, int y, int z) {
        return z == CUT_Z && x <= CUT_INNER_MAX_X && isA(x, y, z);
    }

    /**
     * False-split "interior partition wall": the outer (x ~= 990.5) cut cross-section only, i.e.
     * all A cells with z=511 and x &gt; 512 ({@code 3,228} cells). It is a full 1-cell-thick
     * meridional disk of the solid torus. Blocking it severs the tube at ONE cross-section; the two
     * sides of the wall remain connected around the -x side of the ring, so this is NOT a split.
     */
    public static boolean isWallCell(int x, int y, int z) {
        return z == CUT_Z && x > CUT_INNER_MAX_X && isA(x, y, z);
    }

    @FunctionalInterface
    public interface CellVisitor {
        void visit(int x, int y, int z);
    }

    /**
     * Analytic enumeration of the torus A cells (never scans non-A cells exhaustively): for each
     * XZ column a radial test decides whether the column intersects the tube, then only the Y
     * interval inside the tube is visited (the final membership test is the exact integer
     * predicate, so enumeration and {@link #isA} can never disagree at a boundary). Returns the A
     * count.
     */
    public static long forEachA(CellVisitor visitor) {
        final double r2 = TUBE_RADIUS * TUBE_RADIUS;
        long count = 0;
        for (int z = 0; z < DOMAIN; z++) {
            long b = 2L * z - 1023L;
            for (int x = 0; x < DOMAIN; x++) {
                long a = 2L * x - 1023L;
                long q = a * a + b * b;
                double rho = Math.sqrt((double) q) * 0.5;
                double radial = rho - MAJOR_RADIUS;
                double dr2 = radial * radial;
                if (dr2 > r2 + 1e-9) {
                    continue;
                }
                double h = Math.sqrt(Math.max(0.0, r2 - dr2));
                // +-1 margin keeps boundary cells even if h has floating-point rounding at the last ulp.
                int yLo = Math.max(0, (int) Math.floor(CENTER - h) - 1);
                int yHi = Math.min(DOMAIN - 1, (int) Math.ceil(CENTER + h) + 1);
                for (int y = yLo; y <= yHi; y++) {
                    if (inTube(q, 2L * y - 1023L)) {
                        visitor.visit(x, y, z);
                        count++;
                    }
                }
            }
        }
        return count;
    }

    /** Analytic A count (9,689,320 for tube radius 32). */
    public static long countA() {
        return forEachA((x, y, z) -> {
        });
    }

    /**
     * A cells on the cut plane z=511, in deterministic order (x asc, then y asc). Blocking all of
     * these cells divides the torus into two arcs; restoring them merges the two groups again.
     * Count: 6,456 = 3,228 inner + 3,228 outer.
     */
    public static int[][] cutCells() {
        java.util.List<int[]> cells = new java.util.ArrayList<>(7_000);
        forEachA((x, y, z) -> {
            if (z == CUT_Z) {
                cells.add(new int[]{x, y, z});
            }
        });
        return cells.toArray(new int[0][]);
    }

    /** Inner cut cross-section only (3,228 cells); complement of {@link #wallCells()} in {@link #cutCells()}. */
    public static int[][] innerCutCells() {
        java.util.List<int[]> cells = new java.util.ArrayList<>(3_500);
        forEachA((x, y, z) -> {
            if (isInnerCutCell(x, y, z)) {
                cells.add(new int[]{x, y, z});
            }
        });
        return cells.toArray(new int[0][]);
    }

    /**
     * False-split wall cells: the outer cross-section only ({@code z == 511 && x > 512}), 3,228
     * cells in deterministic order (x asc, then y asc).
     */
    public static int[][] wallCells() {
        java.util.List<int[]> cells = new java.util.ArrayList<>(3_500);
        forEachA((x, y, z) -> {
            if (isWallCell(x, y, z)) {
                cells.add(new int[]{x, y, z});
            }
        });
        return cells.toArray(new int[0][]);
    }

    /**
     * Near-split toggle set: every A cell on z=511 except the single bridge
     * {@code (34,511,511)} (6,455 cells). Blocking these cells leaves the bridge as the only
     * path between the two halves, so the torus is still one group (false split).
     */
    public static int[][] nearSplitCells() {
        java.util.List<int[]> cells = new java.util.ArrayList<>(6_500);
        forEachA((x, y, z) -> {
            if (z == CUT_Z && !isNearSplitBridgeCell(x, y, z)) {
                cells.add(new int[]{x, y, z});
            }
        });
        return cells.toArray(new int[0][]);
    }

    // ------------------------------------------------------------------
    // open-world / thin-shell representation
    // ------------------------------------------------------------------

    private static final int[] DX = {1, -1, 0, 0, 0, 0};
    private static final int[] DY = {0, 0, 1, -1, 0, 0};
    private static final int[] DZ = {0, 0, 0, 0, 1, -1};

    /**
     * Open-world thin shell cell: not in A, inside the domain, and 6-adjacent to at least one A
     * cell. These are exactly the barrier cells of the open-world R512 variant (a 1-cell-thick
     * shell around the tube); every other non-A cell is passable open air.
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
        return ((long) x << 20) | ((long) z << 10) | y;
    }

    /**
     * Visits every open-world shell cell once (deduplicated), in no particular order. Returns the
     * shell count (524,544 for tube radius 32) — far below the 1.07B all-barrier solid-rock world.
     */
    public static long forEachShell(CellVisitor visitor) {
        java.util.HashSet<Long> set = new java.util.HashSet<>(1_200_000);
        forEachA((x, y, z) -> {
            for (int d = 0; d < 6; d++) {
                int nx = x + DX[d], ny = y + DY[d], nz = z + DZ[d];
                if (inDomain(nx, ny, nz) && !isA(nx, ny, nz)) {
                    set.add(key(nx, ny, nz));
                }
            }
        });
        for (long k : set) {
            visitor.visit((int) (k >>> 20), (int) (k & 1023L), (int) ((k >>> 10) & 1023L));
        }
        return set.size();
    }

    /** Number of open-world shell barrier cells (1-cell shell = non-A cells 6-adjacent to A). */
    public static long countShell() {
        return forEachShell((x, y, z) -> {
        });
    }

    /** Human-readable geometric summary for reports/tests. */
    public static String summary() {
        return "R512 torus: domain=1024^3 centre=(511.5,511.5,511.5) centrelineR=479 tubeR=32 shell=1 outerR=512 "
                + "(A radial 447..511, barrier shell to 512); every non-A cell is barrier in solid-rock, shell-only in open-world";
    }
}
