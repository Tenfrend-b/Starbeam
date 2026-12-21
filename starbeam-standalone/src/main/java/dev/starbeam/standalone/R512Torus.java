package dev.starbeam.standalone;

/**
 * R512 extreme shape ("大环" / big torus) for the standalone-only stress benchmark.
 *
 * <h2>Geometry convention (outer-radius 512)</h2>
 * <ul>
 *   <li>Domain: the full {@code 1024^3} StarMap domain, cell centres at integer coordinates
 *       {@code (x,y,z)} in {@code 0..1023}; continuous centre {@code (511.5, 511.5, 511.5)}.</li>
 *   <li>Ring plane: XZ at {@code y = 511.5}; the ring's centreline circle has radius
 *       {@code R = 495} around {@code (511.5, 511.5)} in XZ.</li>
 *   <li>Tube: circular cross-section of radius {@code r = 16} around the centreline
 *       (distance from the circle: {@code d^2 = (sqrt((x-cx)^2+(z-cz)^2) - R)^2 + (y-cy)^2}).
 *       A cell is <b>A</b> iff {@code d <= 16}. So A's outer radial extent is
 *       {@code R + r = 511}, and its inner edge is {@code R - r = 479}.</li>
 *   <li>Everything that is not A is <b>barrier</b> (the whole 1024^3 minus ~2.5M A cells).
 *       A is bounded and surrounded by barrier (the outermost barrier cells at x/z = 0 and 1023
 *       act as the 1-cell shell at radial 512), so every A cell is star-closed along +-x, +-y,
 *       +-z and the torus is one sealed group in the baseline.</li>
 * </ul>
 *
 * <p><b>Radius interpretation note.</b> "大环半径 512" is taken here as the <em>outer radius</em>
 * 512 <em>including the 1-cell shell</em>: centreline 512 - 1 - 16 = 495. If it were read as the
 * centreline radius 512, the tube would span radial 496..528 and with the shell reach 529 &gt; 512
 * (half the 1024 domain), so the ring would be cut by the domain boundary and could not be a
 * complete closed torus. The outer-radius-512 convention is the one measured here.</p>
 *
 * <p>Only A cells are ever enumerated/visited (analytic column-wise sweep over 1024 x 1024 XZ
 * columns; ~2.5M cells), never the full 1024^3 domain. The baseline is built through the normal
 * standalone host: a barrier-default {@link VirtualWorld} whose exceptions are the A cells, then
 * the region scans only those exceptions into a default-barrier {@code BinaryStarMap}.</p>
 */
public final class R512Torus {
    private R512Torus() {
    }

    public static final int DOMAIN = 1024;
    /** Continuous centre of the 1024^3 domain (cell centres at integer coordinates). */
    public static final double CENTER = 511.5;
    /** Centreline radius: outer radius 512 - 1-cell shell - tube radius 16. */
    public static final double MAJOR_RADIUS = 495.0;
    public static final double TUBE_RADIUS = 16.0;
    /** Outer radius including the 1-cell shell: 495 + 16 + 1 = 512. */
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
     * Cut plane: z = 511. The ring circle crosses this plane at two places (x ~= 16.5 and
     * x ~= 1006.5), so blocking every A cell with z=511 severs the tube at TWO cross-sections and
     * splits the torus into two arcs/groups (z &lt; 511 and z &gt; 511).
     */
    public static final int CUT_Z = 511;

    /** True iff the world cell (integer cell centre) is in the torus A set. */
    public static boolean isA(int x, int y, int z) {
        if (x < 0 || y < 0 || z < 0 || x >= DOMAIN || y >= DOMAIN || z >= DOMAIN) {
            return false;
        }
        double dx = x - CENTER;
        double dy = y - CENTER;
        double dz = z - CENTER;
        double rho = Math.sqrt(dx * dx + dz * dz);
        double radial = rho - MAJOR_RADIUS;
        return radial * radial + dy * dy <= TUBE_RADIUS * TUBE_RADIUS;
    }

    public static boolean isSingleBreakCell(int x, int y, int z) {
        return x == SINGLE_BREAK_X && y == SINGLE_BREAK_Y && z == SINGLE_BREAK_Z;
    }

    /** All A cells on the cut plane z=511 (each becomes barrier to sever the ring at two cross-sections). */
    public static boolean isCutCell(int x, int y, int z) {
        return z == CUT_Z && isA(x, y, z);
    }

    @FunctionalInterface
    public interface CellVisitor {
        void visit(int x, int y, int z);
    }

    /**
     * Analytic enumeration of the torus A cells (never scans non-A cells exhaustively): for each
     * XZ column a radial test decides whether the column intersects the tube, then only the Y
     * interval inside the tube is visited. Returns the A count.
     */
    public static long forEachA(CellVisitor visitor) {
        final double r2 = TUBE_RADIUS * TUBE_RADIUS;
        long count = 0;
        for (int z = 0; z < DOMAIN; z++) {
            double dz = z - CENTER;
            for (int x = 0; x < DOMAIN; x++) {
                double dx = x - CENTER;
                double rho = Math.sqrt(dx * dx + dz * dz);
                double radial = rho - MAJOR_RADIUS;
                double dr2 = radial * radial;
                if (dr2 > r2) {
                    continue;
                }
                double h = Math.sqrt(r2 - dr2);
                // Test the exact condition on every candidate Y (the +-1 margin keeps boundary
                // cells even if h has floating-point rounding at the last ulp).
                int yLo = Math.max(0, (int) Math.floor(CENTER - h) - 1);
                int yHi = Math.min(DOMAIN - 1, (int) Math.ceil(CENTER + h) + 1);
                for (int y = yLo; y <= yHi; y++) {
                    double dy = y - CENTER;
                    if (dr2 + dy * dy <= r2) {
                        visitor.visit(x, y, z);
                        count++;
                    }
                }
            }
        }
        return count;
    }

    /** Analytic A count (~2.5M). */
    public static long countA() {
        return forEachA((x, y, z) -> {
        });
    }

    /**
     * A cells on the cut plane z=511, in deterministic order (x asc, then y asc). Blocking exactly
     * these cells divides the torus into two arcs; restoring them merges the two groups again.
     */
    public static int[][] cutCells() {
        java.util.List<int[]> cells = new java.util.ArrayList<>(1800);
        forEachA((x, y, z) -> {
            if (z == CUT_Z) {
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

    private static boolean inDomain(int x, int y, int z) {
        return x >= 0 && y >= 0 && z >= 0 && x < DOMAIN && y < DOMAIN && z < DOMAIN;
    }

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
     * shell count (~hundreds of thousands) — far below the 1.07B all-barrier solid-rock world.
     */
    public static long forEachShell(CellVisitor visitor) {
        java.util.HashSet<Long> set = new java.util.HashSet<>(400_000);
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
        return "R512 torus: domain=1024^3 centre=(511.5,511.5,511.5) centrelineR=495 tubeR=16 shell=1 outerR=512 "
                + "(A radial 479..511, barrier shell to 512); every non-A cell is barrier";
    }
}
