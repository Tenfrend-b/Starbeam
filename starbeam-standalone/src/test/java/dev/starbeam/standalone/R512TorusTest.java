package dev.starbeam.standalone;

import dev.starbeam.engine.runtime.SealQueryResult;
import org.junit.jupiter.api.Test;

import java.util.Random;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * R512 extreme torus (standalone-only): analytic formula/counts/cut semantics, plus the
 * barrier-default {@link VirtualWorld} path used to build it (small instance with the real engine).
 * The full 1024^3 R512 run (32-45 s baseline, ~100 s total) is the {@code extreme} command, not a
 * unit test; see {@code results/r512-extreme.md}.
 */
class R512TorusTest {
    private static final long A_COUNT = 2_506_256L;
    private static final long ARC_LT = 1_251_504L;   // A cells with z < 511
    private static final long ARC_GT = 1_253_128L;   // A cells with z > 511
    private static final long CUT_COUNT = 1_624L;    // A cells on z = 511
    private static final long SHELL_COUNT = 273_688L; // open-world 1-cell shell = non-A cells 6-adjacent to A

    @Test
    void formulaCountsCutAndGroupArcs() {
        assertEquals(A_COUNT, R512Torus.countA());
        assertEquals(1024, R512Torus.DOMAIN);
        assertEquals(495.0, R512Torus.MAJOR_RADIUS);
        assertEquals(16.0, R512Torus.TUBE_RADIUS);
        assertEquals(512.0, R512Torus.OUTER_RADIUS);
        assertEquals(1, R512Torus.isA(R512Torus.SOURCE_X, R512Torus.SOURCE_Y, R512Torus.SOURCE_Z) ? 1 : 0);
        assertTrue(R512Torus.isA(R512Torus.SINGLE_BREAK_X, R512Torus.SINGLE_BREAK_Y, R512Torus.SINGLE_BREAK_Z));
        assertFalse(R512Torus.isCutCell(R512Torus.SINGLE_BREAK_X, R512Torus.SINGLE_BREAK_Y, R512Torus.SINGLE_BREAK_Z));

        // Domain-edge shell: A's outer radial extent is 511 (x=1..1022); x=0/1023 are the barrier shell.
        assertFalse(R512Torus.isA(0, 511, 511));
        assertTrue(R512Torus.isA(1, 511, 511));
        assertTrue(R512Torus.isA(1022, 511, 511));
        assertFalse(R512Torus.isA(1023, 511, 511));
        // y tube half-thickness at the outer ring: |y-511.5| <= sqrt(256 - 0.25) ~ 15.99 -> y=496..527
        assertTrue(R512Torus.isA(511, 496, 1006));
        assertTrue(R512Torus.isA(511, 527, 1006));
        assertFalse(R512Torus.isA(511, 495, 1006));
        assertFalse(R512Torus.isA(511, 528, 1006));
        // the hole in the middle is barrier
        assertFalse(R512Torus.isA(511, 511, 511));

        // Cut plane z=511: ring circle crosses it at two places (x~16.5 inner, x~1006.5 outer).
        int[][] cut = R512Torus.cutCells();
        assertEquals(CUT_COUNT, cut.length);
        long cutInner = 0, cutOuter = 0;
        for (int[] c : cut) {
            assertEquals(511, c[2]);
            assertTrue(R512Torus.isA(c[0], c[1], c[2]));
            assertTrue(R512Torus.isCutCell(c[0], c[1], c[2]));
            if (c[0] < 512) {
                cutInner++;
            } else {
                cutOuter++;
            }
        }
        assertEquals(812, cutInner, "inner cross-section cells");
        assertEquals(812, cutOuter, "outer cross-section cells");

        final long[] counts = new long[3]; // z<511, z==511, z>511
        R512Torus.forEachA((x, y, z) -> {
            if (z < 511) {
                counts[0]++;
            } else if (z == 511) {
                counts[1]++;
            } else {
                counts[2]++;
            }
        });
        assertEquals(ARC_LT, counts[0]);
        assertEquals(CUT_COUNT, counts[1]);
        assertEquals(ARC_GT, counts[2]);
        assertEquals(A_COUNT, counts[0] + counts[1] + counts[2]);
        // After cutting the plane, the two arcs have these sizes (the single A- cell is z=510 < 511).
        assertEquals(ARC_LT - 1, counts[0] - 1);
        assertEquals(A_COUNT - 1 - CUT_COUNT, (counts[0] - 1) + counts[2]);
    }

    @Test
    void openWorldShellIsOneCellThickAndClosesEveryASample() {
        // Open-world representation: world passable by default; barrier = exactly the non-A cells
        // 6-adjacent to A (1-cell shell); everything else is passable open air.
        assertEquals(SHELL_COUNT, R512Torus.countShell());
        final long[] visited = {0};
        final int[] bad = {0};
        R512Torus.forEachShell((x, y, z) -> {
            visited[0]++;
            if (R512Torus.isA(x, y, z) || !R512Torus.isShell(x, y, z)) {
                bad[0]++;
            }
        });
        assertEquals(SHELL_COUNT, visited[0], "forEachShell must visit each shell cell exactly once");
        assertEquals(0, bad[0]);

        assertTrue(R512Torus.isShell(0, 511, 511), "outer domain-edge shell cell");
        assertTrue(R512Torus.isShell(33, 511, 511), "hole-side shell cell of the inner arc");
        assertFalse(R512Torus.isShell(34, 511, 511), "open air just inside the hole");
        assertFalse(R512Torus.isShell(511, 511, 511), "hole centre is open air, not shell");
        assertFalse(R512Torus.isShell(511, 528, 511), "open air above the hole is not shell");
        assertFalse(R512Torus.isShell(1, 511, 511), "A cells are not shell");

        // Pure-formula: first non-A cell on each of the six rays from a sampled A cell must be shell
        // (so every A cell is star-closed in the open-world representation), and open air is not A.
        int k = 500;
        int[][] sample = new int[k][];
        long[] seen = {0};
        java.util.Random rr = new java.util.Random(987654321L);
        R512Torus.forEachA((x, y, z) -> {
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
        final int[] dx = {1, -1, 0, 0, 0, 0};
        final int[] dy = {0, 0, 1, -1, 0, 0};
        final int[] dz = {0, 0, 0, 0, 1, -1};
        for (int[] p : sample) {
            for (int d = 0; d < 6; d++) {
                int x = p[0] + dx[d], y = p[1] + dy[d], z = p[2] + dz[d];
                while (x >= 0 && y >= 0 && z >= 0 && x < 1024 && y < 1024 && z < 1024 && R512Torus.isA(x, y, z)) {
                    x += dx[d];
                    y += dy[d];
                    z += dz[d];
                }
                assertTrue(R512Torus.isShell(x, y, z),
                        "open-world ray " + d + " from A cell " + p[0] + "," + p[1] + "," + p[2]
                                + " must hit the 1-cell shell at " + x + "," + y + "," + z);
            }
        }
    }

    @Test
    void openWorldSmallInstanceBuildsAWithShellBarriersAndOpenAir() {
        // Passable-default world: A = a 5^3 passable cube; barrier = its 1-cell shell (non-A 6-neighbours
        // of the cube = 6 faces x 25 = 150 cells); all other cells are open-air passable non-A.
        VirtualWorld world = VirtualWorld.cube("open-small", 48);
        int c = 24;
        for (int x = c - 3; x <= c + 3; x++) {
            for (int y = c - 3; y <= c + 3; y++) {
                for (int z = c - 3; z <= c + 3; z++) {
                    int ax = Math.abs(x - c), ay = Math.abs(y - c), az = Math.abs(z - c);
                    if (ax <= 2 && ay <= 2 && az <= 2) {
                        continue; // the 5^3 A cube: passable
                    }
                    // 1-cell shell: a face cell at distance 3 on exactly one axis, inside the face
                    // footprint on the other two (6 faces x 5 x 5 = 150). 7^3-box edge/corner cells are
                    // open air: they are not 6-adjacent to A and must stay passable non-A.
                    boolean face = (ax == 3 && ay <= 2 && az <= 2)
                            || (ay == 3 && ax <= 2 && az <= 2)
                            || (az == 3 && ax <= 2 && ay <= 2);
                    if (face) {
                        world.setBarrier(x, y, z, true);
                    }
                }
            }
        }
        assertEquals(150, world.barrierCount());
        assertEquals(0, world.exceptionCount() - 150);
        assertTrue(world.isBarrier(c + 3, c, c), "shell cell next to the cube face");
        assertFalse(world.isBarrier(c + 4, c, c), "open air beyond the shell is passable");
        try (StandaloneService svc = StandaloneService.singleRegion(world, 64, 5000L, 0L)) {
            StandaloneRegion r = svc.region("r0");
            assertEquals(125, r.engine().aCount(), "open-air cells are not star-closed; A is exactly the 5^3 cube");
            assertEquals(1, r.engine().activeGroups());
            SealQueryResult.Current q = assertInstanceOf(SealQueryResult.Current.class, svc.queryAt(c, c, c));
            assertEquals("SEALED", q.verdict());
            assertEquals(125, q.groupSize());
            assertTrue(r.verify().ok());
            // An open-air cell outside is Current OPEN and not A.
            SealQueryResult.Current air = assertInstanceOf(SealQueryResult.Current.class, svc.queryAt(c + 4, c, c));
            assertEquals("OPEN", air.verdict());
            assertFalse(air.a());
            assertTrue(r.verify().ok());
        }
    }

    @Test
    void everySampledACellIsStarClosedByPureFormula() {
        // All non-A cells are barrier; every A cell must hit a non-A cell along all six axis rays.
        // Sample deterministically using reservoir sampling over the analytic enumeration.
        int k = 1500;
        int[][] sample = new int[k][];
        long[] seen = {0};
        Random rr = new Random(1234567L);
        R512Torus.forEachA((x, y, z) -> {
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
        assertEquals(A_COUNT, seen[0]);
        final int[] dx = {1, -1, 0, 0, 0, 0};
        final int[] dy = {0, 0, 1, -1, 0, 0};
        final int[] dz = {0, 0, 0, 0, 1, -1};
        int checked = 0;
        for (int[] p : sample) {
            if (p == null) {
                continue;
            }
            assertTrue(R512Torus.isA(p[0], p[1], p[2]));
            for (int d = 0; d < 6; d++) {
                int x = p[0] + dx[d], y = p[1] + dy[d], z = p[2] + dz[d];
                boolean hit = false;
                while (x >= 0 && y >= 0 && z >= 0 && x < 1024 && y < 1024 && z < 1024) {
                    if (!R512Torus.isA(x, y, z)) {
                        hit = true;
                        break;
                    }
                    x += dx[d];
                    y += dy[d];
                    z += dz[d];
                }
                assertTrue(hit, "A cell " + p[0] + "," + p[1] + "," + p[2] + " ray " + d + " never hits a barrier");
                checked++;
            }
        }
        assertTrue(checked > 0);
    }

    @Test
    void barrierDefaultVirtualWorldCarvesPassableExceptionsAndBaselineRebuildsSummaries() {
        // Small barrier-default world: all stone, carve one 5^3 passable cube. This exercises the
        // same default-barrier path R512 uses (exception bits = passable cells; rebuildSummariesFromPages
        // after the bulk carve) with a real region baseline scan + SealEngine rebuild.
        VirtualWorld world = VirtualWorld.barrierCube("bdefault", 48);
        long total = world.totalCells();
        assertEquals(total, world.barrierCount());
        assertEquals(0, world.exceptionCount());
        assertTrue(world.isBarrier(24, 24, 24), "barrier-default world starts all solid");
        assertThrows(IllegalStateException.class, () -> world.forEachBarrier((x, y, z) -> {
        }));

        int c = 24;
        int n = 0;
        for (int x = c - 2; x <= c + 2; x++) {
            for (int y = c - 2; y <= c + 2; y++) {
                for (int z = c - 2; z <= c + 2; z++) {
                    world.setBarrier(x, y, z, false);
                    n++;
                }
            }
        }
        assertEquals(125, n);
        assertEquals(125, world.exceptionCount());
        assertEquals(total - 125, world.barrierCount());
        assertFalse(world.isBarrier(c, c, c));
        assertTrue(world.isBarrier(c - 3, c, c));
        final int[] visited = {0};
        world.forEachException((x, y, z) -> visited[0]++);
        assertEquals(125, visited[0]);

        try (StandaloneService svc = StandaloneService.singleRegion(world, 64, 5000L, 0L)) {
            StandaloneRegion r = svc.region("r0");
            assertEquals(125, r.engine().aCount(), "carved 5^3 passable cube is A");
            assertEquals(1, r.engine().activeGroups());
            SealQueryResult.Current q = assertInstanceOf(SealQueryResult.Current.class,
                    svc.queryAt(c, c, c));
            assertEquals("SEALED", q.verdict());
            assertEquals(125, q.groupSize());
            assertTrue(r.verify().ok());
            // A direct edit on the barrier-default world: one A cell -> barrier (A-1, still sealed).
            StandaloneService.DirectReport rep = svc.setBlock(c, c, c, true);
            assertTrue(rep.accepted());
            assertEquals(1, rep.toggles);
            assertEquals(124, r.engine().aCount());
            assertTrue(r.verify().ok());
            // Restore -> 125 again.
            assertTrue(svc.setBlock(c, c, c, false).accepted());
            assertEquals(125, r.engine().aCount());
            assertTrue(r.verify().ok());
        }
    }
}
