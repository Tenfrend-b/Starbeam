package dev.starbeam.standalone;

import dev.starbeam.engine.SealEngine;
import dev.starbeam.engine.runtime.SealQueryResult;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Random;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * R512 extreme torus (standalone-only) with tube radius 32 / centreline radius 479 / outer radius
 * 512: analytic formula/counts/cut/false-split semantics, the barrier-default/open-world
 * {@link VirtualWorld} paths, and a small real-engine ring that verifies the false-split wall
 * (one meridional wall -> still 1 group, splits=0) and the true two-cross-section cut
 * (-> 2 groups, splits=1).
 *
 * <p>The full 1024^3 R512 run is the {@code extreme} command, not a unit test; see
 * {@code results/r512-extreme.md}. Exact counts are computed by the analytic enumeration; the
 * small ring engine test runs the same placement/split code path at 48^3 so the false-split
 * measurement is covered by fast tests too.</p>
 */
class R512TorusTest {
    // ---- exact 1024^3 counts for R=479, r=32 (see design/r512.md) ----
    private static final long A_COUNT = 9_689_320L;
    private static final long ARC_LT = 4_838_204L;   // A cells with z < 511
    private static final long ARC_GT = 4_844_660L;   // A cells with z > 511
    private static final long CUT_COUNT = 6_456L;    // A cells on z = 511
    private static final long CUT_EACH = 3_228L;     // inner (x=1..64) and outer (x=959..1022) cross-sections
    private static final long WALL_COUNT = 3_228L;   // false-split wall = outer cross-section only
    private static final long NEAR_SPLIT_COUNT = 6_455L; // all z=511 A cells except bridge (34,511,511)
    private static final long SHELL_COUNT = 524_544L; // open-world 1-cell shell = non-A cells 6-adjacent to A

    @Test
    void formulaCountsCutAndGroupArcs() {
        assertEquals(A_COUNT, R512Torus.countA());
        assertEquals(1024, R512Torus.DOMAIN);
        assertEquals(479.0, R512Torus.MAJOR_RADIUS);
        assertEquals(32.0, R512Torus.TUBE_RADIUS);
        assertEquals(447.0, R512Torus.INNER_RADIUS);
        assertEquals(512.0, R512Torus.OUTER_RADIUS);
        assertEquals(1, R512Torus.isA(R512Torus.SOURCE_X, R512Torus.SOURCE_Y, R512Torus.SOURCE_Z) ? 1 : 0);
        assertTrue(R512Torus.isA(R512Torus.SINGLE_BREAK_X, R512Torus.SINGLE_BREAK_Y, R512Torus.SINGLE_BREAK_Z));
        assertFalse(R512Torus.isCutCell(R512Torus.SINGLE_BREAK_X, R512Torus.SINGLE_BREAK_Y, R512Torus.SINGLE_BREAK_Z));
        assertFalse(R512Torus.isWallCell(R512Torus.SINGLE_BREAK_X, R512Torus.SINGLE_BREAK_Y, R512Torus.SINGLE_BREAK_Z));

        // Domain-edge shell: A's outer radial extent is 511 (x=1..1022); x=0/1023 are the barrier shell.
        assertFalse(R512Torus.isA(0, 511, 511));
        assertTrue(R512Torus.isA(1, 511, 511));
        assertTrue(R512Torus.isA(1022, 511, 511));
        assertFalse(R512Torus.isA(1023, 511, 511));
        // y tube bounds at the outer ring point (x=511, z=1006): radial offset 15.5003, r=32 ->
        // |dy| <= sqrt(1024 - 240.2578) = 27.995 -> y = 484..539.
        assertTrue(R512Torus.isA(511, 484, 1006));
        assertTrue(R512Torus.isA(511, 539, 1006));
        assertFalse(R512Torus.isA(511, 483, 1006));
        assertFalse(R512Torus.isA(511, 540, 1006));
        assertTrue(R512Torus.isA(511, 495, 1006), "old r=16 probe is still A (inside the wider tube)");
        assertTrue(R512Torus.isA(511, 528, 1006), "old r=16 probe is still A (inside the wider tube)");
        // the hole in the middle is barrier; hole-side boundary at z=64/65 (inner radial 447)
        assertFalse(R512Torus.isA(511, 511, 511));
        assertTrue(R512Torus.isA(511, 511, 64));
        assertFalse(R512Torus.isA(511, 511, 65));
        assertTrue(R512Torus.isA(511, 511, 959));
        assertFalse(R512Torus.isA(511, 511, 958));

        // Cut plane z=511: ring circle crosses at two places (x~32.5 inner, x~990.5 outer).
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
        assertEquals(CUT_EACH, cutInner, "inner cross-section cells");
        assertEquals(CUT_EACH, cutOuter, "outer cross-section cells");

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
    void falseSplitWallAndNearSplitFormula() {
        // The false-split wall is exactly the outer cross-section of the z=511 plane (3,228 cells).
        int[][] wall = R512Torus.wallCells();
        int[][] inner = R512Torus.innerCutCells();
        int[][] cut = R512Torus.cutCells();
        assertEquals(WALL_COUNT, wall.length);
        assertEquals(CUT_EACH, inner.length);
        assertEquals(CUT_COUNT, wall.length + inner.length);
        for (int[] c : wall) {
            assertEquals(511, c[2]);
            assertTrue(c[0] > 512, "wall is the outer cross-section only: " + Arrays.toString(c));
            assertTrue(c[0] >= 959 && c[0] <= 1022, "outer cross-section x range: " + Arrays.toString(c));
            assertTrue(R512Torus.isA(c[0], c[1], c[2]));
            assertTrue(R512Torus.isWallCell(c[0], c[1], c[2]));
            assertTrue(R512Torus.isCutCell(c[0], c[1], c[2]));
            assertFalse(R512Torus.isInnerCutCell(c[0], c[1], c[2]));
        }
        for (int[] c : inner) {
            assertEquals(511, c[2]);
            assertTrue(c[0] < 512);
            assertTrue(R512Torus.isA(c[0], c[1], c[2]));
            assertTrue(R512Torus.isInnerCutCell(c[0], c[1], c[2]));
            assertFalse(R512Torus.isWallCell(c[0], c[1], c[2]));
        }
        long wallUnion = java.util.Arrays.stream(cut).filter(c -> c[0] > 512).count();
        assertEquals(WALL_COUNT, wallUnion);
        long innerUnion = java.util.Arrays.stream(cut).filter(c -> c[0] < 512).count();
        assertEquals(CUT_EACH, innerUnion);

        // Blocking only the outer wall: A = A_0 - wall (3,228 -> 9,686,092). The remaining z=511
        // cells are the inner cross-section, so the ring still goes around the other side.
        long expectedAfterWall = A_COUNT - WALL_COUNT;
        assertEquals(9_686_092L, expectedAfterWall);
        final long[] afterWall = {0};
        R512Torus.forEachA((x, y, z) -> {
            if (!R512Torus.isWallCell(x, y, z)) {
                afterWall[0]++;
            }
        });
        assertEquals(expectedAfterWall, afterWall[0]);

        // Near-split: block all z=511 A cells except the single bridge (34,511,511); 6,455 toggles.
        int[][] nearSplit = R512Torus.nearSplitCells();
        assertEquals(NEAR_SPLIT_COUNT, nearSplit.length);
        assertEquals(CUT_COUNT - 1, nearSplit.length);
        assertTrue(R512Torus.isNearSplitBridgeCell(34, 511, 511));
        assertTrue(R512Torus.isA(34, 511, 511));
        assertTrue(R512Torus.isA(34, 511, 510), "bridge has an A neighbour on the z<511 side");
        assertTrue(R512Torus.isA(34, 511, 512), "bridge has an A neighbour on the z>511 side");
        assertTrue(R512Torus.isCutCell(34, 511, 511));
        assertFalse(R512Torus.isWallCell(34, 511, 511), "bridge is on the inner cross-section");
        final long[] afterNear = {0};
        R512Torus.forEachA((x, y, z) -> {
            if (z != 511 || R512Torus.isNearSplitBridgeCell(x, y, z)) {
                afterNear[0]++;
            }
        });
        assertEquals(A_COUNT - NEAR_SPLIT_COUNT, afterNear[0]);
        assertEquals(9_682_865L, afterNear[0]);
        for (int[] c : nearSplit) {
            assertEquals(511, c[2]);
            assertFalse(R512Torus.isNearSplitBridgeCell(c[0], c[1], c[2]));
        }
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
        assertTrue(R512Torus.isShell(1023, 511, 511), "outer domain-edge shell cell (+x)");
        assertTrue(R512Torus.isShell(511, 511, 65), "hole-side shell cell at z=65 (adjacent to A at z=64)");
        assertFalse(R512Torus.isShell(511, 511, 66), "open air just inside the hole");
        assertTrue(R512Torus.isShell(511, 511, 958), "hole-side shell cell at z=958 (adjacent to A at z=959)");
        assertFalse(R512Torus.isShell(511, 511, 957), "open air just inside the hole");
        assertFalse(R512Torus.isShell(511, 511, 511), "hole centre is open air, not shell");
        assertFalse(R512Torus.isShell(511, 528, 511), "open air above the hole is not shell");
        assertFalse(R512Torus.isShell(1, 511, 511), "A cells are not shell");
        assertTrue(R512Torus.isShell(65, 511, 511), "hole-side shell cell on the x axis");
        assertFalse(R512Torus.isShell(66, 511, 511), "open air just inside the hole on the x axis");
        assertTrue(R512Torus.isShell(511, 483, 1006), "shell just below the outer-ring tube (y=483)");
        assertTrue(R512Torus.isShell(511, 540, 1006), "shell just above the outer-ring tube (y=540)");
        assertFalse(R512Torus.isShell(511, 482, 1006));
        assertFalse(R512Torus.isShell(511, 541, 1006));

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

    /**
     * Real-engine false-split / true-split test on a small 48^3 ring (centre 23.5, R=18, r=4,
     * ring in XZ at y=23.5). Same placement/split code path as R512: one full meridional wall at
     * the +x side is a false split (1 group, splits=0); a one-cell bridge is also a false split;
     * closing the second cross-section splits into two arcs (splits=1).
     */
    @Test
    void smallRingEngineFalseSplitWallStaysOneGroupAndTrueCutSplits() {
        final int D = 48;
        final double c = 23.5, R = 18.0, r = 4.0;
        final int cutZ = 23;           // c - 0.5, analogous to R512 CUT_Z = 511
        final int bridgeX = 6, bridgeY = 23, bridgeZ = 23; // inner cross-section centre x~5.5
        java.util.function.IntPredicate smallA = (key) -> {
            int x = key >>> 20, y = (key >>> 10) & 1023, z = key & 1023;
            if (x < 0 || y < 0 || z < 0 || x >= D || y >= D || z >= D) {
                return false;
            }
            double dx = x - c, dz = z - c, dy = y - c;
            double rho = Math.sqrt(dx * dx + dz * dz);
            double radial = rho - R;
            return radial * radial + dy * dy <= r * r;
        };
        // Build the open-world ring: passable by default; barrier = 1-cell shell (non-A 6-neighbours of A).
        int a0 = 0;
        int shell = 0;
        final int[] dx = {1, -1, 0, 0, 0, 0};
        final int[] dy = {0, 0, 1, -1, 0, 0};
        final int[] dz = {0, 0, 0, 0, 1, -1};
        VirtualWorld world = VirtualWorld.cube("ring-false-split", D);
        for (int x = 0; x < D; x++) {
            for (int y = 0; y < D; y++) {
                for (int z = 0; z < D; z++) {
                    int key = (x << 20) | (y << 10) | z;
                    if (smallA.test(key)) {
                        a0++;
                        continue;
                    }
                    boolean adjA = false;
                    for (int d = 0; d < 6 && !adjA; d++) {
                        adjA = smallA.test(((x + dx[d]) << 20) | ((y + dy[d]) << 10) | (z + dz[d]));
                    }
                    if (adjA) {
                        world.setBarrier(x, y, z, true);
                        shell++;
                    }
                }
            }
        }
        assertTrue(a0 > 1000, "small ring A=" + a0);
        assertEquals(shell, world.barrierCount());
        assertEquals(shell, world.exceptionCount());

        try (StandaloneService svc = StandaloneService.singleRegion(world, 64, 5000L, 0L)) {
            StandaloneRegion region = svc.region("r0");
            assertEquals(a0, region.engine().aCount());
            assertEquals(1, region.engine().activeGroups());
            assertTrue(region.verify().ok());
            SealQueryResult.Current baseQ = assertInstanceOf(SealQueryResult.Current.class, svc.queryAt(23, 23, 41));
            assertEquals("SEALED", baseQ.verdict());
            assertEquals(a0, baseQ.groupSize());

            // ---- false-split wall: outer cross-section only (z=cutZ, x>23) ----
            List<BlockEdit> wallEdits = new ArrayList<>();
            List<Integer> cutX = new ArrayList<>();
            for (int x = 0; x < D; x++) {
                for (int y = 0; y < D; y++) {
                    int key = (x << 20) | (y << 10) | cutZ;
                    if (smallA.test(key)) {
                        cutX.add(x);
                        if (x > 23) {
                            wallEdits.add(new BlockEdit(x, y, cutZ, true));
                        }
                    }
                }
            }
            assertFalse(wallEdits.isEmpty());
            assertTrue(wallEdits.size() < cutX.size(), "wall is only one of the two cross-sections");
            StandaloneService.DirectReport wr = svc.applyDirect(wallEdits);
            assertTrue(wr.accepted());
            SealEngine.BatchResult wb = wr.regions.get(0).batch;
            assertEquals(wallEdits.size(), wb.removedA);
            assertEquals(0, wb.addedA);
            assertEquals(0, wb.splits, "one meridional wall is a false split");
            assertEquals(1, wb.groupsAfter);
            assertEquals(a0 - wallEdits.size(), region.engine().aCount());
            assertEquals(1, region.engine().activeGroups());
            assertTrue(region.verify().ok());
            SealQueryResult.Current wallQ = assertInstanceOf(SealQueryResult.Current.class, svc.queryAt(23, 23, 41));
            assertEquals("SEALED", wallQ.verdict());
            assertEquals(a0 - wallEdits.size(), wallQ.groupSize());

            // restore the wall -> baseline
            List<BlockEdit> restoreWall = new ArrayList<>(wallEdits.size());
            for (BlockEdit e : wallEdits) {
                restoreWall.add(new BlockEdit(e.x(), e.y(), e.z(), false));
            }
            StandaloneService.DirectReport rw = svc.applyDirect(restoreWall);
            assertTrue(rw.accepted());
            assertEquals(0, rw.regions.get(0).batch.splits);
            assertEquals(1, rw.regions.get(0).batch.groupsAfter);
            assertEquals(a0, region.engine().aCount());
            assertEquals(1, region.engine().activeGroups());
            assertTrue(region.verify().ok());

            // ---- near-split: block every cut cell except one bridge (bridgeX,bridgeY,cutZ) ----
            List<BlockEdit> nearEdits = new ArrayList<>();
            int cutCount = 0;
            for (int x = 0; x < D; x++) {
                for (int y = 0; y < D; y++) {
                    int key = (x << 20) | (y << 10) | cutZ;
                    if (!smallA.test(key)) {
                        continue;
                    }
                    cutCount++;
                    if (x == bridgeX && y == bridgeY) {
                        continue;
                    }
                    nearEdits.add(new BlockEdit(x, y, cutZ, true));
                }
            }
            assertTrue(smallA.test((bridgeX << 20) | (bridgeY << 10) | cutZ), "bridge cell is A");
            assertTrue(smallA.test((bridgeX << 20) | (bridgeY << 10) | (cutZ - 1)));
            assertTrue(smallA.test((bridgeX << 20) | (bridgeY << 10) | (cutZ + 1)));
            assertEquals(cutCount - 1, nearEdits.size());
            StandaloneService.DirectReport nr = svc.applyDirect(nearEdits);
            assertTrue(nr.accepted());
            SealEngine.BatchResult nb = nr.regions.get(0).batch;
            assertEquals(cutCount - 1, nb.removedA);
            assertEquals(0, nb.splits, "one surviving bridge cell means no split");
            assertEquals(1, nb.groupsAfter);
            assertEquals(a0 - (cutCount - 1), region.engine().aCount());
            assertEquals(1, region.engine().activeGroups());
            assertTrue(region.verify().ok());
            SealQueryResult.Current nearQ = assertInstanceOf(SealQueryResult.Current.class, svc.queryAt(23, 23, 41));
            assertEquals("SEALED", nearQ.verdict());
            assertEquals(a0 - (cutCount - 1), nearQ.groupSize());

            // close the last bridge -> true two-cross-section split into 2 arcs
            StandaloneService.DirectReport cr = svc.applyDirect(List.of(new BlockEdit(bridgeX, bridgeY, cutZ, true)));
            assertTrue(cr.accepted());
            SealEngine.BatchResult cb = cr.regions.get(0).batch;
            assertEquals(1, cb.removedA);
            assertEquals(1, cb.splits, "closing the bridge gives a true split");
            assertEquals(2, cb.groupsAfter);
            assertEquals(a0 - cutCount, region.engine().aCount());
            assertEquals(2, region.engine().activeGroups());
            long zLt = 0, zGt = 0;
            for (int x = 0; x < D; x++) {
                for (int y = 0; y < D; y++) {
                    for (int z = 0; z < D; z++) {
                        if (z == cutZ || !smallA.test((x << 20) | (y << 10) | z)) {
                            continue;
                        }
                        if (z < cutZ) {
                            zLt++;
                        } else {
                            zGt++;
                        }
                    }
                }
            }
            long[] expectedSizes = {zLt, zGt};
            Arrays.sort(expectedSizes);
            long[] gotSizes = new long[region.engine().groupIds().size()];
            for (int i = 0; i < gotSizes.length; i++) {
                gotSizes[i] = region.engine().sizeOf(region.engine().groupIds().get(i));
            }
            Arrays.sort(gotSizes);
            assertEquals(Arrays.toString(expectedSizes), Arrays.toString(gotSizes));
            assertTrue(region.verify().ok());
            SealQueryResult.Current cutQ = assertInstanceOf(SealQueryResult.Current.class, svc.queryAt(23, 23, 41));
            assertEquals("SEALED", cutQ.verdict());

            // restore every cut cell -> merge back to one group at baseline A
            List<BlockEdit> restoreAll = new ArrayList<>(cutCount);
            for (int x = 0; x < D; x++) {
                for (int y = 0; y < D; y++) {
                    if (smallA.test((x << 20) | (y << 10) | cutZ)) {
                        restoreAll.add(new BlockEdit(x, y, cutZ, false));
                    }
                }
            }
            assertEquals(cutCount, restoreAll.size());
            StandaloneService.DirectReport rr = svc.applyDirect(restoreAll);
            assertTrue(rr.accepted());
            assertEquals(0, rr.regions.get(0).batch.splits);
            assertEquals(1, rr.regions.get(0).batch.groupsAfter);
            assertEquals(a0, region.engine().aCount());
            assertEquals(1, region.engine().activeGroups());
            assertTrue(region.verify().ok());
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
