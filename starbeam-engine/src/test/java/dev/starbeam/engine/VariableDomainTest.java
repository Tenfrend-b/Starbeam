package dev.starbeam.engine;

import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.List;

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
    void largeGroupInSmallerDomain_usesExactFastReconnectAndOracleMatches() {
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
        // Break the centre of the +X face: 78-column shadow loses A and includes the face-centre root.
        e.applyChanges(List.of(SealEngine.EngineChange.passable(0, side / 2, side / 2)));
        SealEngine.Verification v = e.verify();
        assertTrue(v.ok, "smaller-domain fast reconnect must keep a valid tree: " + v);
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
}
