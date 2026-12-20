package dev.starbeam.engine;

import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.List;

import static dev.starbeam.engine.EngineTestSupport.*;
import static org.junit.jupiter.api.Assertions.*;

/** Exact R0 multi-source BFS fallback/oracle and raySegments checks. */
class SealEngineR0Test {

    @Test
    void r0AfterRemovalIn3D_connected_earlyStopsAndEnumeratesAllSurvivors() {
        SealEngine e = empty();
        List<SealEngine.EngineChange> cs = new ArrayList<>();
        for (int x = 0; x <= 4; x++) {
            for (int y = 0; y <= 4; y++) {
                for (int z = 0; z <= 4; z++) {
                    boolean shell = x == 0 || x == 4 || y == 0 || y == 4 || z == 0 || z == 4;
                    if (shell) cs.add(SealEngine.EngineChange.barrier(x, y, z));
                }
            }
        }
        setBatch(e, cs);
        int g = e.groupIds().get(0);
        assertEquals(27, e.aCount());
        LongList d = new LongList();
        d.add(p(2, 2, 2));
        SealEngine.R0Result r = e.testR0RemoveAndPartition(g, d);
        assertTrue(r.earlyStop || r.visited <= 27);
        assertEquals(1, r.components.size(), "removing an interior cell from a 3D room leaves one component");
        assertEquals(26, r.components.get(0).size());
        // the oracle includes the non-removed cells and excludes the removed one
        assertFalse(r.components.get(0).toArray().length == 0);
        boolean hasRemoved = false;
        for (long q : r.components.get(0).toArray()) {
            if (q == p(2, 2, 2)) hasRemoved = true;
        }
        assertFalse(hasRemoved);
    }

    @Test
    void r0AfterRemoval_realSplitProducesExactComponents() {
        SealEngine e = empty();
        // 3-long, 1-wide, 1-high corridor A = {(6,6,6),(7,6,6),(8,6,6)} inside a solid box.
        List<SealEngine.EngineChange> cs = new ArrayList<>();
        for (int x = 5; x <= 9; x++) {
            for (int y = 5; y <= 7; y++) {
                for (int z = 5; z <= 7; z++) {
                    boolean air = (y == 6 && z == 6 && x >= 6 && x <= 8);
                    if (!air) cs.add(SealEngine.EngineChange.barrier(x, y, z));
                }
            }
        }
        setBatch(e, cs);
        assertEquals(3, e.aCount());
        assertEquals(1, e.groupIds().size());
        int g = e.groupIds().get(0);
        LongList d = new LongList();
        d.add(p(7, 6, 6));
        SealEngine.R0Result r = e.testR0RemoveAndPartition(g, d);
        assertFalse(r.earlyStop);
        assertEquals(2, r.components.size(), "removing the middle of a 3-cell corridor splits into two cells");
        int total = 0;
        for (LongList c : r.components) {
            total += c.size();
            assertEquals(1, c.size());
        }
        assertEquals(2, total);
    }

    @Test
    void raySegments_respectFirstBarrierAndAxis() {
        SealEngine e = empty();
        List<SealEngine.EngineChange> cs = new ArrayList<>();
        for (int x = 0; x <= 8; x++) {
            for (int y = 0; y <= 8; y++) {
                for (int z = 0; z <= 8; z++) {
                    boolean shell = x == 0 || x == 8 || y == 0 || y == 8 || z == 0 || z == 8;
                    if (shell) cs.add(SealEngine.EngineChange.barrier(x, y, z));
                }
            }
        }
        setBatch(e, cs);
        int[][] seg = e.map().raySegments(4, 4, 4);
        // from center to the inner shell face: 3 passable cells each direction
        for (int d = 0; d < 6; d++) {
            assertEquals(1, seg[d][0], "dir " + d);
            assertEquals(3, seg[d][1], "dir " + d);
        }
        assertEquals(4, e.map().nearestBarrierDistance(4, 4, 4, 0));
        // remove the +X inner shell face (8,4,4): +X segment now reaches the boundary without barrier
        e.applyChanges(List.of(SealEngine.EngineChange.passable(8, 4, 4)));
        int[][] seg2 = e.map().raySegments(4, 4, 4);
        assertEquals(1, seg2[0][0]);
        assertEquals(1019, seg2[0][1], "+X has no barrier after x=8 is opened; passable to the domain boundary (1023-4)");
        assertEquals(-1, e.map().nearestBarrierDistance(4, 4, 4, 0));
    }

    @Test
    void exactLargeRemovalPath_matchesOracle() {
        // 15^3 room: interior A=13^3=2197 (>=2048), so removing the face-centre barrier removes the
        // root and the whole shadow column; this uses the exact R0 + tree rebuild fast path.
        SealEngine e = empty();
        List<SealEngine.EngineChange> cs = new ArrayList<>();
        for (int x = 0; x <= 14; x++) {
            for (int y = 0; y <= 14; y++) {
                for (int z = 0; z <= 14; z++) {
                    boolean shell = x == 0 || x == 14 || y == 0 || y == 14 || z == 0 || z == 14;
                    if (shell) cs.add(SealEngine.EngineChange.barrier(x, y, z));
                }
            }
        }
        setBatch(e, cs);
        assertEquals(2197, e.aCount());
        assertEquals(1, e.groupIds().size());
        long root = e.rootOf(e.groupIds().get(0));
        long anchor = e.anchorOf(e.groupIds().get(0));
        // The baseline root is a boundary-accessible cell near the centroid and `anchor` is an
        // adjacent B barrier. Break the shell barrier that is its anchor; the shadow column includes
        // the root itself, so the exact large-removal path (root removed, group size >= 2048) is taken.
        assertTrue(BinaryStarMap.inBounds(anchor));
        assertTrue(BinaryStarMap.isAdjacent(root, anchor), "root and anchor must be adjacent");
        e.applyChanges(List.of(SealEngine.EngineChange.passable(
                BinaryStarMap.px(anchor), BinaryStarMap.py(anchor), BinaryStarMap.pz(anchor))));
        SealEngine.Verification v = e.verify();
        assertTrue(v.ok, "exact path must produce a valid tree: " + v);
        assertEquals(2197 - 13, e.aCount());
        assertEquals(1, e.groupIds().size());
        assertArrayEquals(e.oraclePartition(), e.currentPartition(),
                "exact large-removal path must match the BFS partition oracle");
        // The hole remains part of one sealed group? Removing a shell cell makes the group OPEN
        // (the shadow cells are PASSABLE boundary), while the remaining interior stays one group.
        assertTrue(e.isOpen(e.groupIds().get(0)));
    }

    @Test
    void v24_rootRemovalWithSingleChild() {
        // 1x2x1 corridor A={(10,10,10),(11,10,10)} in a solid 4x3x3 box.
        SealEngine e = empty();
        List<SealEngine.EngineChange> cs = new ArrayList<>();
        for (int x = 9; x <= 12; x++) {
            for (int y = 9; y <= 11; y++) {
                for (int z = 9; z <= 11; z++) {
                    boolean air = y == 10 && z == 10 && (x == 10 || x == 11);
                    if (!air) cs.add(SealEngine.EngineChange.barrier(x, y, z));
                }
            }
        }
        setBatch(e, cs);
        assertEquals(2, e.aCount());
        int g = e.groupIds().get(0);
        // root at the left cell, its only tree child is the right cell; anchor is the left shell wall
        e.testRebuildTree(g, p(10, 10, 10), p(9, 10, 10));
        assertOk(e);
        // remove the root (turn the root A cell into BARRIER)
        setBarrier(e, 10, 10, 10);
        assertEquals(1, e.aCount());
        assertEquals(1, e.groupIds().size(), "single child subtree becomes the surviving group");
        assertTrue(e.isA(p(11, 10, 10)));
        int g2 = e.groupIds().get(0);
        assertEquals(p(11, 10, 10), e.rootOf(g2));
        assertEquals(p(10, 10, 10), e.anchorOf(g2), "removed root is now the child subtree's B anchor");
        assertFalse(e.isOpen(g2));
    }

    @Test
    void v26_batchDeletionOfShadowColumns() {
        SealEngine e = empty();
        List<SealEngine.EngineChange> cs = new ArrayList<>();
        for (int x = 0; x <= 4; x++) {
            for (int y = 0; y <= 4; y++) {
                for (int z = 0; z <= 4; z++) {
                    boolean shell = x == 0 || x == 4 || y == 0 || y == 4 || z == 0 || z == 4;
                    if (shell) cs.add(SealEngine.EngineChange.barrier(x, y, z));
                }
            }
        }
        setBatch(e, cs);
        assertEquals(27, e.aCount());
        // Batch: remove 3 adjacent +X face barriers at y=2,z=1,2,3 -> 3 shadow columns x 3 cells = 9 A cells lost.
        e.applyChanges(List.of(
                SealEngine.EngineChange.passable(4, 2, 1),
                SealEngine.EngineChange.passable(4, 2, 2),
                SealEngine.EngineChange.passable(4, 2, 3)
        ));
        SealEngine.Verification v = e.verify();
        assertTrue(v.ok, "batch deletion must leave valid trees: " + v);
        assertEquals(18, e.aCount());
        // Removing the whole middle y=2 layer's +X shadow splits the 3x3x3 interior into two 3x3
        // layers (y=1 and y=3), separated by the now-non-A passable y=2 layer -> two OPEN groups.
        assertEquals(2, e.groupIds().size());
        assertArrayEquals(e.oraclePartition(), e.currentPartition());
        for (int g : e.groupIds()) {
            assertTrue(e.isOpen(g));
        }
    }
}
