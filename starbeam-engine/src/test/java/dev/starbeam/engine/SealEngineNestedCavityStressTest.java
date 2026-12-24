package dev.starbeam.engine;

import org.junit.jupiter.api.Test;

import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.List;

import static org.junit.jupiter.api.Assertions.*;

/**
 * Stress geometry requested after the feedback review: a small SEALED cavity constructed inside
 * an OPEN star-closed group, and then opened / closed / split again with A+ breaks and A-
 * placements. 48^3 is a scaled-down shell200-like box: a 40^3 room, a tunnel to the boundary to
 * open the outer group, then a 7^3 barrier box producing a 5^3 sealed inner cavity. A branch of
 * this exact geometry is the "closed group inside an open group" motif of the R512^3 centre.
 */
class SealEngineNestedCavityStressTest {
    private static long p(int x, int y, int z) {
        return BinaryStarMap.pack(x, y, z);
    }

    private static boolean bfsSealed(BinaryStarMap m, int sx, int sy, int sz) {
        if (m.isBarrier(sx, sy, sz)) {
            return true;
        }
        int nx = m.sizeX(), ny = m.sizeY(), nz = m.sizeZ();
        boolean[] seen = new boolean[nx * ny * nz];
        ArrayDeque<int[]> q = new ArrayDeque<>();
        q.add(new int[]{sx, sy, sz});
        int[] dx = {1, -1, 0, 0, 0, 0}, dy = {0, 0, 1, -1, 0, 0}, dz = {0, 0, 0, 0, 1, -1};
        while (!q.isEmpty()) {
            int[] v = q.removeFirst();
            int x = v[0], y = v[1], z = v[2];
            if (x == 0 || y == 0 || z == 0 || x == nx - 1 || y == ny - 1 || z == nz - 1) {
                return false;
            }
            int id = (y * nz + z) * nx + x;
            if (seen[id]) {
                continue;
            }
            seen[id] = true;
            for (int d = 0; d < 6; d++) {
                int ax = x + dx[d], ay = y + dy[d], az = z + dz[d];
                if (m.isPassable(ax, ay, az)) {
                    q.addLast(new int[]{ax, ay, az});
                }
            }
        }
        return true;
    }

    private static void assertSealed(SealEngine e, BinaryStarMap m, int x, int y, int z, boolean expected) {
        int g = e.groupOf(x, y, z);
        assertTrue(g >= 0, "cell must be A: " + x + "," + y + "," + z);
        assertEquals(!expected, e.isOpen(g), "engine verdict for group of " + x + "," + y + "," + z);
        assertEquals(expected, bfsSealed(m, x, y, z), "independent BFS for " + x + "," + y + "," + z);
    }

    @Test
    void sealedCavityInsideOpenGroupSurvivesBreaksAndBarrierPlacements() {
        BinaryStarMap m = new BinaryStarMap(48, 48, 48);
        // Outer 40^3 air room (x,y,z = 4..43), initially sealed.
        for (int y = 4; y <= 43; y++) {
            for (int z = 4; z <= 43; z++) {
                for (int x = 4; x <= 43; x++) {
                    m.setBarrier(x, y, z, false);
                }
            }
        }
        m.rebuildSummariesFromPages();
        SealEngine e = new SealEngine(m);
        e.rebuildIndexFromMap();
        assertSealed(e, m, 10, 10, 10, true);

        // Open the outer room through a tunnel at y=z=8 to the +X domain boundary.
        List<SealEngine.EngineChange> tunnel = new ArrayList<>();
        for (int x = 44; x <= 47; x++) {
            tunnel.add(SealEngine.EngineChange.passable(x, 8, 8));
        }
        e.applyChanges(tunnel);
        assertSealed(e, m, 10, 10, 10, false);
        int outerOpen = e.groupOf(p(10, 10, 10));
        assertTrue(outerOpen >= 0);
        assertTrue(e.isOpen(outerOpen));

        // Build a 7^3 barrier box inside the open room; its 5^3 interior is a new SEALED group.
        List<SealEngine.EngineChange> shell = new ArrayList<>();
        for (int y = 18; y <= 24; y++) {
            for (int z = 18; z <= 24; z++) {
                for (int x = 18; x <= 24; x++) {
                    boolean boundary = x == 18 || x == 24 || y == 18 || y == 24 || z == 18 || z == 24;
                    if (boundary) {
                        shell.add(SealEngine.EngineChange.barrier(x, y, z));
                    }
                }
            }
        }
        SealEngine.BatchResult rBox = e.applyChanges(shell);
        assertEquals(shell.size(), rBox.actualToggles);
        assertTrue(e.verify().ok);
        assertSealed(e, m, 21, 21, 21, true); // inner sealed cavity
        assertSealed(e, m, 10, 10, 10, false); // outer ring still open
        int inner = e.groupOf(p(21, 21, 21));
        int outer = e.groupOf(p(10, 10, 10));
        assertNotEquals(inner, outer);
        assertEquals(125, e.sizeOf(inner));
        assertTrue(e.sizeOf(outer) > 125);

        // Break one cell of the inner barrier box. It becomes A and merges the inner sealed
        // cavity with the outer open group; the merged group must be OPEN (no fast SEALED claim).
        SealEngine.BatchResult rBreak = e.applyChanges(
                List.of(SealEngine.EngineChange.passable(21, 18, 21)));
        assertEquals(0, rBreak.fastBreakSealed);
        assertSealed(e, m, 21, 21, 21, false);
        int merged = e.groupOf(p(21, 21, 21));
        assertEquals(merged, e.groupOf(p(10, 10, 10)));
        assertTrue(e.isOpen(merged));
        assertTrue(e.verify().ok);

        // Re-place the barrier: the merged open group splits into inner SEALED + outer OPEN.
        SealEngine.BatchResult rRepair = e.applyChanges(
                List.of(SealEngine.EngineChange.barrier(21, 18, 21)));
        assertTrue(rRepair.splits >= 1, "barrier placement must split the merged group");
        assertTrue(e.verify().ok);
        assertSealed(e, m, 21, 21, 21, true);
        assertSealed(e, m, 10, 10, 10, false);
        assertEquals(125, e.sizeOf(e.groupOf(p(21, 21, 21))));
        assertNotEquals(e.groupOf(p(21, 21, 21)), e.groupOf(p(10, 10, 10)));

        // A- placement inside the sealed inner cavity shrinks it without opening it.
        e.applyChanges(List.of(SealEngine.EngineChange.barrier(21, 21, 21)));
        assertSealed(e, m, 20, 20, 20, true);
        assertEquals(124, e.sizeOf(e.groupOf(p(20, 20, 20))));
        assertSealed(e, m, 10, 10, 10, false);
        assertTrue(e.verify().ok);

        // Restore the cavity centre and then open the inner box through its opposite face.
        e.applyChanges(List.of(SealEngine.EngineChange.passable(21, 21, 21)));
        assertSealed(e, m, 21, 21, 21, true);
        e.applyChanges(List.of(SealEngine.EngineChange.passable(21, 24, 21)));
        assertSealed(e, m, 21, 21, 21, false);
        assertTrue(e.verify().ok);
    }

    /** A smaller 32^3 variant with two nested sealed cavities inside one open carrier group. */
    @Test
    void twoSealedCavitiesInsideOneOpenGroupKeepIndependentVerdicts() {
        BinaryStarMap m = new BinaryStarMap(32, 32, 32);
        for (int y = 3; y <= 28; y++) {
            for (int z = 3; z <= 28; z++) {
                for (int x = 3; x <= 28; x++) {
                    m.setBarrier(x, y, z, false);
                }
            }
        }
        m.rebuildSummariesFromPages();
        SealEngine e = new SealEngine(m);
        e.rebuildIndexFromMap();
        // Open the carrier via a tunnel x=29..31 at y=z=5.
        for (int x = 29; x < 32; x++) {
            m.setBarrier(x, 5, 5, false);
        }
        e = new SealEngine(m);
        e.rebuildIndexFromMap();
        assertSealed(e, m, 10, 10, 10, false);

        // Build two 5^3 barrier boxes (3^3 sealed interiors) at opposite corners of the carrier.
        List<SealEngine.EngineChange> boxes = new ArrayList<>();
        for (int[] base : new int[][]{{8, 8, 8}, {18, 18, 18}}) {
            int bx = base[0], by = base[1], bz = base[2];
            for (int y = by; y <= by + 4; y++) {
                for (int z = bz; z <= bz + 4; z++) {
                    for (int x = bx; x <= bx + 4; x++) {
                        if (x == bx || x == bx + 4 || y == by || y == by + 4 || z == bz || z == bz + 4) {
                            boxes.add(SealEngine.EngineChange.barrier(x, y, z));
                        }
                    }
                }
            }
        }
        e.applyChanges(boxes);
        assertTrue(e.verify().ok);
        assertSealed(e, m, 10, 10, 10, true);
        assertSealed(e, m, 20, 20, 20, true);
        assertSealed(e, m, 15, 15, 15, false);
        int g1 = e.groupOf(p(10, 10, 10));
        int g2 = e.groupOf(p(20, 20, 20));
        assertNotEquals(g1, g2);
        // Open only cavity 1; cavity 2 must remain SEALED.
        e.applyChanges(List.of(SealEngine.EngineChange.passable(10, 8, 10)));
        assertSealed(e, m, 10, 10, 10, false);
        assertSealed(e, m, 20, 20, 20, true);
        assertTrue(e.verify().ok);
        // Re-close cavity 1; both sealed again.
        e.applyChanges(List.of(SealEngine.EngineChange.barrier(10, 8, 10)));
        assertSealed(e, m, 10, 10, 10, true);
        assertSealed(e, m, 20, 20, 20, true);
        assertTrue(e.verify().ok);
    }
}
