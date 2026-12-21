package dev.starbeam.engine;

import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.List;

import static dev.starbeam.engine.EngineTestSupport.assertOk;
import static org.junit.jupiter.api.Assertions.*;

/** Independent X/Y/Z domain extents (16..1024, page granularity) for per-island star maps. */
class VariableDomainTest {

    private static long p(int x, int y, int z) {
        return BinaryStarMap.pack(x, y, z);
    }

    @Test
    void smallerDomain_boundsSummariesAndColumnAreDimensionAware() {
        BinaryStarMap m = new BinaryStarMap(64, 48, 32);
        assertEquals(64, m.sizeX());
        assertEquals(48, m.sizeY());
        assertEquals(32, m.sizeZ());
        assertEquals(4 * 3 * 2, m.pagesTotal());
        assertEquals(64L * 48 * 32, m.totalCells());
        m.resetAllPassable();
        assertEquals(0, m.barrierCount());
        assertEquals(m.totalCells(), m.passableCount());

        // A 5^3 room near the lower corner; the +X wall sits at x=4, far from the 64-wide max.
        List<SealEngine.EngineChange> cs = new ArrayList<>();
        for (int x = 0; x <= 4; x++)
            for (int y = 2; y <= 6; y++)
                for (int z = 1; z <= 5; z++) {
                    boolean shell = x == 0 || x == 4 || y == 2 || y == 6 || z == 1 || z == 5;
                    if (shell) cs.add(SealEngine.EngineChange.barrier(x, y, z));
                }
        SealEngine e = new SealEngine(m);
        e.rebuildIndexFromMap();
        e.applyChanges(cs);
        assertEquals(27, e.aCount());
        assertEquals(1, e.groupIds().size());
        assertTrue(e.isA(p(2, 4, 3)));
        assertFalse(e.isOpen(e.groupIds().get(0)));
    }

    @Test
    void room5InSmallerDomain_isSealedAndBoundaryRayStopsAtDomainEdge() {
        BinaryStarMap m = new BinaryStarMap(48, 32, 64);
        m.resetAllPassable();
        List<SealEngine.EngineChange> cs = new ArrayList<>();
        for (int x = 2; x <= 6; x++)
            for (int y = 2; y <= 6; y++)
                for (int z = 2; z <= 6; z++) {
                    boolean shell = x == 2 || x == 6 || y == 2 || y == 6 || z == 2 || z == 6;
                    if (shell) cs.add(SealEngine.EngineChange.barrier(x, y, z));
                }
        SealEngine e = new SealEngine(m);
        e.rebuildIndexFromMap();
        e.applyChanges(cs);
        assertEquals(27, e.aCount());
        int g = e.groupIds().get(0);
        assertFalse(e.isOpen(g));
        assertEquals(63, m.columnMask(4, 4, 4));
        assertEquals(2, m.nearestBarrierDistance(4, 4, 4, 0)); // x=5 passable, x=6 wall
        int[][] seg = m.raySegments(4, 4, 4);
        assertEquals(1, seg[0][0]);
        assertEquals(1, seg[0][1]);
        // A ray from a cell near the small domain's edge runs only to that edge, never to 1023.
        BinaryStarMap tiny = new BinaryStarMap(16, 16, 16);
        tiny.resetAllPassable();
        int[][] seg2 = tiny.raySegments(15, 5, 5);
        assertEquals(-1, seg2[0][0]);
        assertEquals(1, seg2[1][0]);
        assertEquals(15, seg2[1][1]);
        assertEquals(-1, tiny.nearestBarrierDistance(0, 5, 5, 0));
    }

    @Test
    void largeGroupInSmallerDomain_floodAndOracleMatch() {
        int side = 80;
        BinaryStarMap m = new BinaryStarMap(side, side, side);
        m.resetAllPassable();
        for (int x = 0; x < side; x++)
            for (int y = 0; y < side; y++)
                for (int z = 0; z < side; z++) {
                    boolean shell = x == 0 || x == side - 1 || y == 0 || y == side - 1 || z == 0 || z == side - 1;
                    if (shell) m.setBarrier(x, y, z, true);
                }
        SealEngine e = new SealEngine(m);
        e.rebuildIndexFromMap();
        long air = (long) (side - 2) * (side - 2) * (side - 2);
        assertEquals(air, e.aCount());
        assertEquals(1, e.groupIds().size());
        // Break the centre of the +X face: a 78-cell shadow column loses A.
        e.applyChanges(List.of(SealEngine.EngineChange.passable(0, side / 2, side / 2)));
        SealEngine.Verification v = e.verify();
        assertTrue(v.ok, "smaller-domain flood must keep valid groups/page topology: " + v);
        assertEquals(air - (side - 2), e.aCount());
        assertEquals(1, e.groupIds().size());
        assertArrayEquals(e.oraclePartition(), e.currentPartition());
        assertTrue(e.isOpen(e.groupIds().get(0)));
        // Repair again and ensure the group seals; no out-of-domain neighbour was ever consulted.
        e.applyChanges(List.of(SealEngine.EngineChange.barrier(0, side / 2, side / 2)));
        assertEquals(air, e.aCount());
        assertFalse(e.isOpen(e.groupIds().get(0)));
        assertTrue(e.verify().ok);
    }

    /**
     * Regression for the 224x320x224 Paper domain (pages 14x20x14 = 3920): an opening-only
     * batch (S1: remove walls/shell barriers inside a 9^3 box) walks passable cells to the domain
     * boundary along Y. BinaryStarMap.offset is only 1024-bounded and returns a packed position
     * beyond y=319 instead of -1; indexing AIndex/page arrays with it threw
     * ArrayIndexOutOfBoundsException (page 4010). Reproduces the SelfTest sequence:
     * clear -> room5 -> break -> repair -> two-rooms -> door -> S1 -> cleanup.
     */
    @Test
    void variableDomain224x320x224_selfTestSequenceIncludingS1StaysInDomain() {
        BinaryStarMap m = new BinaryStarMap(224, 320, 224);
        assertEquals(14 * 20 * 14, m.pagesTotal());
        m.resetAllPassable();
        SealEngine e = new SealEngine(m);
        e.rebuildIndexFromMap();
        int cx = 108, cy = 164, cz = 108; // world (100,100,100) mapped into this domain

        // room5: 5^3 shell at [cx-2..cx+2] x [cy-2..cy+2] x [cz-2..cz+2].
        List<SealEngine.EngineChange> room5 = new ArrayList<>();
        for (int x = cx - 2; x <= cx + 2; x++) {
            for (int y = cy - 2; y <= cy + 2; y++) {
                for (int z = cz - 2; z <= cz + 2; z++) {
                    boolean shell = x == cx - 2 || x == cx + 2 || y == cy - 2 || y == cy + 2
                            || z == cz - 2 || z == cz + 2;
                    if (shell) {
                        room5.add(SealEngine.EngineChange.barrier(x, y, z));
                    }
                }
            }
        }
        e.applyChanges(room5);
        assertOk(e);
        assertEquals(27, e.aCount());
        assertEquals(1, e.groupIds().size());
        int g = e.groupIds().get(0);
        assertFalse(e.isOpen(g));

        // break the +X wall centre: 3-cell shadow column opens the room (A=24).
        e.applyChanges(List.of(SealEngine.EngineChange.passable(cx + 2, cy, cz)));
        assertOk(e);
        assertEquals(24, e.aCount());
        assertTrue(e.isOpen(e.groupIds().get(0)));
        // repair: A=27 sealed again.
        e.applyChanges(List.of(SealEngine.EngineChange.barrier(cx + 2, cy, cz)));
        assertOk(e);
        assertEquals(27, e.aCount());
        assertFalse(e.isOpen(e.groupIds().get(0)));

        // two-rooms: full inner wall x=cx at [cy-1..cy+1] x [cz-1..cz+1]; A=18, 2 sealed groups.
        List<SealEngine.EngineChange> wall = new ArrayList<>();
        for (int y = cy - 1; y <= cy + 1; y++) {
            for (int z = cz - 1; z <= cz + 1; z++) {
                wall.add(SealEngine.EngineChange.barrier(cx, y, z));
            }
        }
        e.applyChanges(wall);
        assertOk(e);
        assertEquals(18, e.aCount());
        assertEquals(2, e.groupIds().size());
        // door: opening the wall centre adds one A cell and merges both rooms -> A=19, 1 group.
        e.applyChanges(List.of(SealEngine.EngineChange.passable(cx, cy, cz)));
        assertOk(e);
        assertEquals(19, e.aCount());
        assertEquals(1, e.groupIds().size());

        // S1: 9^3 box cleared to PASSABLE (opening the old shell/wall barriers) + six barriers at
        // distance 2 along the axes (old barriers, stay barriers). Only toggles are barrier->passable.
        List<SealEngine.EngineChange> s1 = new ArrayList<>();
        for (int dx = -4; dx <= 4; dx++) {
            for (int dy = -4; dy <= 4; dy++) {
                for (int dz = -4; dz <= 4; dz++) {
                    int ax = Math.abs(dx), ay = Math.abs(dy), az = Math.abs(dz);
                    boolean oldBarrier = Math.max(ax, Math.max(ay, az)) == 2
                            || (dx == 0 && ay <= 1 && az <= 1 && !(dy == 0 && dz == 0));
                    boolean staysBarrier = (ax == 2 && dy == 0 && dz == 0)
                            || (dx == 0 && ay == 2 && dz == 0)
                            || (dx == 0 && dy == 0 && az == 2);
                    if (oldBarrier && !staysBarrier) {
                        s1.add(SealEngine.EngineChange.passable(cx + dx, cy + dy, cz + dz));
                    }
                }
            }
        }
        assertFalse(s1.isEmpty());
        e.applyChanges(s1);
        assertOk(e);
        assertEquals(1, e.aCount(), "S1: only the centre cell remains A (six distant axis barriers)");
        assertEquals(1, e.groupIds().size());
        assertTrue(e.isA(p(cx, cy, cz)));
        assertTrue(e.isOpen(e.groupIds().get(0)), "six distant barriers leave the neighbours PASSABLE");
        assertEquals(63, e.map().columnMask(cx, cy, cz));
        // groupsTouching on a passable boundary cell near the domain edge must stay in bounds.
        e.groupsTouching(p(0, 0, 0));
        e.groupsTouching(p(223, 319, 223));

        // cleanup: clear the six axis barriers -> no A at all.
        List<SealEngine.EngineChange> cleanup = new ArrayList<>();
        for (int d = 0; d < 6; d++) {
            long n = BinaryStarMap.offset(p(cx, cy, cz), d);
            n = BinaryStarMap.offset(n, d);
            cleanup.add(SealEngine.EngineChange.passable(BinaryStarMap.px(n), BinaryStarMap.py(n), BinaryStarMap.pz(n)));
        }
        e.applyChanges(cleanup);
        assertOk(e);
        assertEquals(0, e.aCount());
        assertEquals(0, e.groupIds().size());
        assertEquals(0, e.activeGroups());
    }
}
