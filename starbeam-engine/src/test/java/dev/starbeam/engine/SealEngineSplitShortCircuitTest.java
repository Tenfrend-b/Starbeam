package dev.starbeam.engine;

import dev.starbeam.engine.SealEngine.EngineChange;
import org.junit.jupiter.api.Test;

import java.util.HashSet;
import java.util.List;
import java.util.Set;

import static dev.starbeam.engine.EngineTestSupport.assertOk;
import static dev.starbeam.engine.EngineTestSupport.p;
import static dev.starbeam.engine.EngineTestSupport.roomMap;
import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Adversarial regression tests for the single-cell two-way split short-circuit
 * ({@code floodBlockGraphSingleCell} + {@code commitTwoWaySplit}).
 *
 * <p>Every checkpoint ends with {@link EngineTestSupport#assertOk(SealEngine)}, which runs both
 * {@code verify()} and the independent {@code oraclePartition()} / {@code currentPartition()}
 * comparison. Only barrier placement batches are used for true splits, so these tests also keep
 * the new "cached SEALED child" ownership path in play when a verdict was warmed first.</p>
 */
class SealEngineSplitShortCircuitTest {

    // ------------------------------------------------------------------
    // map construction helpers
    // ------------------------------------------------------------------

    private static BinaryStarMap allBarrierMap(int side) {
        BinaryStarMap m = new BinaryStarMap(side, side, side);
        m.resetAllBarrier();
        return m;
    }

    /** Makes the inclusive box [x0..x1] x [y0..y1] x [z0..z1] passable. */
    private static void makeAir(BinaryStarMap m,
                                int x0, int x1,
                                int y0, int y1,
                                int z0, int z1) {
        for (int x = x0; x <= x1; x++) {
            for (int y = y0; y <= y1; y++) {
                for (int z = z0; z <= z1; z++) {
                    m.setBarrier(x, y, z, false);
                }
            }
        }
    }

    /**
     * Four-arm cross around (cx, cy, cz): each arm has an 8-cell one-wide corridor followed by
     * a 7x7x7 room (343 cells), for 351 cells per arm and 1405 A cells including the centre.
     * The arms lie in the x/z plane, so removing the centre creates exactly four components;
     * the +x/-x/+z/-z arms are not adjacent to each other.
     */
    private static void makeCross(BinaryStarMap m, int cx, int cy, int cz) {
        makeAir(m, cx, cx, cy, cy, cz, cz);                  // centre
        makeAir(m, cx + 1, cx + 8, cy, cy, cz, cz);          // +x corridor
        makeAir(m, cx + 9, cx + 15, cy - 5, cy + 1, cz - 5, cz + 1); // +x room
        makeAir(m, cx - 8, cx - 1, cy, cy, cz, cz);          // -x corridor
        makeAir(m, cx - 15, cx - 9, cy - 5, cy + 1, cz - 5, cz + 1); // -x room
        makeAir(m, cx, cx, cy, cy, cz + 1, cz + 8);          // +z corridor
        makeAir(m, cx - 5, cx + 1, cy - 5, cy + 1, cz + 9, cz + 15); // +z room
        makeAir(m, cx, cx, cy, cy, cz - 8, cz - 1);          // -z corridor
        makeAir(m, cx - 5, cx + 1, cy - 5, cy + 1, cz - 15, cz - 9); // -z room
    }

    private static SealEngine engineOf(BinaryStarMap m) {
        SealEngine e = new SealEngine(m);
        e.rebuildIndexFromMap();
        assertOk(e);
        return e;
    }

    private static int[] sizes(SealEngine e) {
        return e.groupIds().stream().mapToInt(e::sizeOf).sorted().toArray();
    }

    private static Set<Integer> groupsAt(SealEngine e, int[][] positions) {
        Set<Integer> gs = new HashSet<>();
        for (int[] c : positions) {
            gs.add(e.groupOf(p(c[0], c[1], c[2])));
        }
        return gs;
    }

    // ------------------------------------------------------------------
    // 1. four-way cross, centre inside a page (four large arms)
    // ------------------------------------------------------------------

    @Test
    void fourWayCrossInsidePageReturnsFourGroupsWithoutShortCircuit() {
        BinaryStarMap m = allBarrierMap(64);
        makeCross(m, 20, 20, 20);
        SealEngine e = engineOf(m);
        assertEquals(1405, e.aCount(), "four arms of 351 cells plus centre");
        assertEquals(1, e.groupIds().size(), "pre-removal cross is one connected group");

        SealEngine.BatchResult r = e.applyChanges(List.of(EngineChange.barrier(20, 20, 20)));

        assertEquals(1, r.removedA);
        assertEquals(0, r.fastNegated, "four disconnected F_in arms must miss the local witness");
        assertEquals(1, r.fastNegationMisses);
        assertEquals(1, r.splitAttempts);
        assertEquals(1, r.splits);
        assertEquals(4, r.groupsAfter, "centre removal splits the cross into exactly four arms");
        assertEquals(1404, r.aAfter);
        assertEquals(1, r.floodRuns);
        assertEquals(0, r.fallbackFloods, "large cross stays on the block-graph path");
        assertEquals(0, r.twoWayShortCircuits, "four-way must never be reported as a two-way split");
        assertEquals(1404, r.floodVisitedCells, "CRC drains after rejecting the two-way criteria");
        assertTrue(r.ownerBlockRelabels > 0, "multi-way full path moves all non-base arm blocks");
        assertArrayEquals(new int[]{351, 351, 351, 351}, sizes(e));

        int[][] arms = {{21, 20, 20}, {19, 20, 20}, {20, 20, 21}, {20, 20, 19}};
        assertEquals(4, groupsAt(e, arms).size(), "the four seed cells belong to four distinct groups");
        assertOk(e);
        assertArrayEquals(e.oraclePartition(), e.currentPartition(), "oracle partition at four-way cross");
    }

    // ------------------------------------------------------------------
    // 2. page-corner four-way cross (seeds span pages / multi-block page)
    // ------------------------------------------------------------------

    @Test
    void pageCornerCrossReturnsFourGroupsAndNeverTwo() {
        BinaryStarMap m = allBarrierMap(64);
        makeCross(m, 32, 32, 32); // centre at the 16-page corner (32,32,32)
        SealEngine e = engineOf(m);
        assertEquals(1405, e.aCount());
        assertEquals(1, e.groupIds().size());

        SealEngine.BatchResult r = e.applyChanges(List.of(EngineChange.barrier(32, 32, 32)));

        assertEquals(1, r.removedA);
        assertEquals(0, r.fastNegated);
        assertEquals(1, r.fastNegationMisses);
        assertEquals(1, r.splits);
        assertEquals(4, r.groupsAfter);
        assertEquals(1404, r.aAfter);
        assertEquals(1, r.floodRuns);
        assertEquals(0, r.fallbackFloods);
        assertEquals(0, r.twoWayShortCircuits);
        assertEquals(1404, r.floodVisitedCells);
        assertArrayEquals(new int[]{351, 351, 351, 351}, sizes(e));

        int[][] arms = {{33, 32, 32}, {31, 32, 32}, {32, 32, 33}, {32, 32, 31}};
        assertEquals(4, groupsAt(e, arms).size());
        assertOk(e);
        assertArrayEquals(e.oraclePartition(), e.currentPartition(), "oracle partition at page-corner cross");
    }

    // ------------------------------------------------------------------
    // 3. small tent: C1 is the 18-cell pocket, two-way short-circuit
    // ------------------------------------------------------------------

    @Test
    void smallTentSplitShortCircuitsThePocketSide() {
        BinaryStarMap m = allBarrierMap(32);
        makeAir(m, 1, 15, 1, 15, 1, 15);       // main room: 3375 cells
        makeAir(m, 17, 18, 7, 9, 7, 9);        // pocket: 18 cells
        makeAir(m, 16, 16, 8, 8, 8, 8);        // v, the only connection
        SealEngine e = engineOf(m);
        assertEquals(3394, e.aCount());
        assertEquals(1, e.groupIds().size());
        int old = e.groupIds().get(0);
        assertFalse(e.isOpen(old), "warm a cached SEALED verdict before closing the tent");
        assertTrue(e.verdictCached(old));

        SealEngine.BatchResult r = e.applyChanges(List.of(EngineChange.barrier(16, 8, 8)));

        assertEquals(1, r.removedA);
        assertEquals(0, r.fastNegated);
        assertEquals(1, r.fastNegationMisses, "F_out cannot reach F_in inside the 26-shell");
        assertEquals(1, r.splitAttempts);
        assertEquals(1, r.splits);
        assertEquals(1, r.twoWayShortCircuits, "pocket is C1 and the unique remaining seed is main");
        assertEquals(2, r.groupsAfter);
        assertEquals(3393, r.aAfter);
        assertEquals(1, r.floodRuns);
        assertEquals(0, r.fallbackFloods);
        assertEquals(18, r.floodVisitedCells, "only the 18-cell pocket side is fully explored");
        assertEquals(1, r.ownerBlockRelabels, "the single pocket block moves to the new group");
        assertArrayEquals(new int[]{18, 3375}, sizes(e));

        assertEquals(old, e.groupOf(p(1, 1, 1)), "largest main room keeps the old group id");
        assertNotEquals(old, e.groupOf(p(17, 8, 8)), "pocket receives the new group id");
        assertEquals(3375, e.sizeOf(old));
        for (int g : e.groupIds()) {
            assertFalse(e.isOpen(g), "both children stay SEALED");
            assertTrue(e.verdictCached(g), "pure barrier split inherits the warmed SEALED verdict");
        }
        assertOk(e);
        assertArrayEquals(e.oraclePartition(), e.currentPartition(), "oracle partition for tent split");
    }

    // ------------------------------------------------------------------
    // 4. CRC path: two seed blocks remain, both in one connected remainder
    // ------------------------------------------------------------------

    @Test
    void crcConnectsTwoRemainingSeedBlocksAndShortCircuits() {
        BinaryStarMap m = allBarrierMap(32);
        makeAir(m, 1, 14, 1, 14, 1, 14);       // A room: 2744 cells (pages x0,y0/z0)
        makeAir(m, 14, 14, 15, 15, 14, 16);    // bridge cells: (14,15,14..16)
        makeAir(m, 15, 15, 15, 15, 16, 16);    // connector (15,15,16)
        makeAir(m, 15, 15, 16, 16, 16, 16);    // A seed -x: (15,16,16)
        makeAir(m, 16, 16, 15, 15, 16, 16);    // A seed -y: (16,15,16)
        makeAir(m, 17, 17, 16, 16, 16, 16);    // B pocket +x: (17,16,16)
        makeAir(m, 16, 16, 16, 16, 16, 16);    // v: the only edge between A and the pocket
        SealEngine e = engineOf(m);
        assertEquals(2752, e.aCount());
        assertEquals(1, e.groupIds().size());
        int old = e.groupIds().get(0);

        SealEngine.BatchResult r = e.applyChanges(List.of(EngineChange.barrier(16, 16, 16)));

        assertEquals(1, r.removedA);
        assertEquals(0, r.fastNegated);
        assertEquals(1, r.fastNegationMisses);
        assertEquals(1, r.splits);
        assertEquals(1, r.twoWayShortCircuits,
                "C1 is the +x seed block; U has two A seed blocks and CRC must prove them connected");
        assertEquals(2, r.groupsAfter);
        assertEquals(2751, r.aAfter);
        assertEquals(1, r.floodRuns);
        assertEquals(0, r.fallbackFloods);
        assertEquals(3, r.floodVisitedCells,
                "pocket (1) + two A seed blocks (2); CRC proves connectivity before draining A");
        assertTrue(r.floodVisitedCells < r.aAfter, "CRC short-circuits the remainder");
        assertEquals(1, r.ownerBlockRelabels, "only the 1-cell pocket block moves; A keeps old gid");
        assertArrayEquals(new int[]{1, 2750}, sizes(e));

        assertEquals(old, e.groupOf(p(1, 1, 1)), "large A remainder keeps the old group id");
        assertNotEquals(old, e.groupOf(p(17, 16, 16)), "pocket gets the new group id");
        assertOk(e);
        assertArrayEquals(e.oraclePartition(), e.currentPartition(), "oracle partition for CRC two-way case");
    }

    // ------------------------------------------------------------------
    // 5. large no-split rollback: fast-negation miss, connected through an out-of-shell corridor
    // ------------------------------------------------------------------

    @Test
    void largeNoSplitFastNegationMissRollsBackWithoutShortCircuit() {
        BinaryStarMap m = allBarrierMap(40);
        makeAir(m, 16, 24, 3, 11, 3, 11);      // big block: 729 cells (page1)
        makeAir(m, 14, 14, 8, 8, 8, 11);       // corridor leg (14,8,8..11)
        makeAir(m, 15, 15, 8, 8, 8, 8);        // corridor entrance (15,8,8)
        makeAir(m, 15, 15, 8, 8, 11, 11);      // corridor exit (15,8,11) -> block (16,8,11)
        SealEngine e = engineOf(m);
        assertEquals(735, e.aCount(), "9^3 block + 6 corridor cells outside the block");
        assertEquals(1, e.groupIds().size());

        SealEngine.BatchResult r = e.applyChanges(List.of(EngineChange.barrier(16, 8, 8)));

        assertEquals(1, r.removedA);
        assertEquals(0, r.fastNegated, "F_out reaches the block only outside the 26-shell");
        assertEquals(1, r.fastNegationMisses);
        assertEquals(0, r.splits, "corridor keeps the 734-cell group connected");
        assertEquals(1, r.groupsAfter);
        assertEquals(734, r.aAfter);
        assertEquals(1, r.floodRuns, "large group runs the block-graph flood, not the tiny fallback");
        assertEquals(0, r.fallbackFloods);
        assertEquals(0, r.twoWayShortCircuits, "a connected group must never produce a two-way outcome");
        assertEquals(6, r.floodVisitedCells,
                "C1 pops the 6-cell corridor block, discovers the 728-cell block and stops on all seeds reached");
        assertEquals(0, r.ownerBlockRelabels);
        assertArrayEquals(new int[]{734}, sizes(e));
        assertOk(e);
        assertArrayEquals(e.oraclePartition(), e.currentPartition(), "oracle partition after no-split rollback");
    }

    // ------------------------------------------------------------------
    // 6. repeated close/open cycles (two-way -> merge -> two-way)
    // ------------------------------------------------------------------

    @Test
    void repeatedDoorCloseOpenCyclesUseTwoWayEachClose() {
        BinaryStarMap m = roomMap(20, 0);
        // Full wall plane x=10, except the door cell (10,5,5). The baseline has one merged group.
        for (int y = 1; y <= 18; y++) {
            for (int z = 1; z <= 18; z++) {
                if (y == 5 && z == 5) {
                    continue;
                }
                m.setBarrier(10, y, z, true);
            }
        }
        SealEngine e = new SealEngine(m);
        e.rebuildIndexFromMap();
        assertOk(e);
        assertEquals(5509, e.aCount());
        assertEquals(1, e.groupIds().size());

        for (int cycle = 0; cycle < 3; cycle++) {
            SealEngine.BatchResult close = e.applyChanges(List.of(EngineChange.barrier(10, 5, 5)));
            assertEquals(1, close.removedA);
            assertEquals(0, close.fastNegated);
            assertEquals(1, close.fastNegationMisses);
            assertEquals(1, close.splits);
            assertEquals(1, close.twoWayShortCircuits, "close cycle " + cycle);
            assertEquals(2, close.groupsAfter);
            assertEquals(5508, e.aCount());
            assertEquals(1, close.floodRuns);
            assertEquals(0, close.fallbackFloods);
            assertEquals(2592, close.floodVisitedCells, "one side (right 2592) is fully explored");
            assertArrayEquals(new int[]{2592, 2916}, sizes(e));
            if (cycle > 0) {
                // The open-door step warmed one SEALED verdict; closing inherits it for both children.
                for (int g : e.groupIds()) {
                    assertFalse(e.isOpen(g));
                    assertTrue(e.verdictCached(g), "cached SEALED inherited by child on cycle " + cycle);
                }
            }
            assertOk(e);

            SealEngine.BatchResult open = e.applyChanges(List.of(EngineChange.passable(10, 5, 5)));
            assertEquals(1, open.addedA);
            assertEquals(0, open.splits);
            assertEquals(0, open.twoWayShortCircuits);
            assertEquals(0, open.floodRuns);
            assertEquals(2, open.merges, "door cell bridges both old groups");
            assertEquals(1, open.groupsAfter);
            assertEquals(5509, e.aCount());
            assertOk(e);

            int g = e.groupIds().get(0);
            assertFalse(e.isOpen(g), "opening and sealing the only doorway keeps the merged room SEALED");
            assertTrue(e.verdictCached(g));
        }
    }

    // ------------------------------------------------------------------
    // 7. equal-lobe split: C1 is the whole tie-sized side (keepC1 commit branch)
    // ------------------------------------------------------------------

    @Test
    void equalLobeSplitExercisesKeepClosedSideCommitBranch() {
        BinaryStarMap m = allBarrierMap(48);
        makeAir(m, 1, 15, 1, 31, 1, 31);       // left lobe: 15 * 31 * 31 = 14415
        makeAir(m, 17, 31, 1, 31, 1, 31);      // right lobe: 15 * 31 * 31 = 14415
        makeAir(m, 16, 16, 16, 16, 16, 16);    // door v at the 16-page corner
        SealEngine e = engineOf(m);
        assertEquals(28831, e.aCount());
        assertEquals(1, e.groupIds().size());

        SealEngine.BatchResult r = e.applyChanges(List.of(EngineChange.barrier(16, 16, 16)));

        assertEquals(1, r.removedA);
        assertEquals(0, r.fastNegated);
        assertEquals(1, r.fastNegationMisses);
        assertEquals(1, r.splits);
        assertEquals(1, r.twoWayShortCircuits);
        assertEquals(2, r.groupsAfter);
        assertEquals(28830, r.aAfter);
        assertEquals(1, r.floodRuns);
        assertEquals(0, r.fallbackFloods);
        assertEquals(14415, r.floodVisitedCells, "one entire equal side is C1");
        assertEquals(4, r.ownerBlockRelabels,
                "C1 is the tie-sized side and keeps old gid; all four remainder blocks move");
        assertArrayEquals(new int[]{14415, 14415}, sizes(e));
        assertOk(e);
        assertArrayEquals(e.oraclePartition(), e.currentPartition(), "oracle partition for equal lobes");
    }

    // ------------------------------------------------------------------
    // 8. tiny group: cell-level fallback remains exact and does not use the block short-circuit
    // ------------------------------------------------------------------

    @Test
    void tinyCorridorSingleCellSplitStaysOnExactCellFallback() {
        BinaryStarMap m = allBarrierMap(16);
        makeAir(m, 6, 8, 6, 6, 6, 6); // three-cell corridor
        SealEngine e = engineOf(m);
        assertEquals(3, e.aCount());
        assertEquals(1, e.groupIds().size());

        SealEngine.BatchResult r = e.applyChanges(List.of(EngineChange.barrier(7, 6, 6)));

        assertEquals(1, r.removedA);
        assertEquals(0, r.fastNegated, "two opposite F_in cells are disconnected in the shell");
        assertEquals(1, r.fastNegationMisses);
        assertEquals(1, r.splitAttempts);
        assertEquals(1, r.splits);
        assertEquals(1, r.fallbackFloods, "survivors < 512 stay on floodTiny");
        assertEquals(1, r.floodRuns);
        assertEquals(0, r.twoWayShortCircuits, "tiny path has no block-graph two-way counter");
        assertEquals(2, r.groupsAfter);
        assertEquals(2, r.aAfter);
        assertEquals(2, r.floodVisitedCells, "old tiny flood visits both surviving cells");
        assertEquals(1, r.ownerBlockRelabels);
        assertArrayEquals(new int[]{1, 1}, sizes(e));
        assertOk(e);

        SealEngine.BatchResult r2 = e.applyChanges(List.of(EngineChange.passable(7, 6, 6)));
        assertEquals(1, r2.addedA);
        assertEquals(0, r2.splits);
        assertEquals(0, r2.twoWayShortCircuits);
        assertEquals(2, r2.merges);
        assertEquals(1, r2.groupsAfter);
        assertEquals(3, e.aCount());
        assertOk(e);
    }

    @Test
    void tinyFourWayCrossRemainsFourGroups() {
        BinaryStarMap m = allBarrierMap(16);
        makeAir(m, 8, 8, 8, 8, 8, 8);       // centre
        makeAir(m, 7, 7, 8, 8, 8, 8);       // -x arm
        makeAir(m, 9, 9, 8, 8, 8, 8);       // +x arm
        makeAir(m, 8, 8, 8, 8, 7, 7);       // -z arm
        makeAir(m, 8, 8, 8, 8, 9, 9);       // +z arm
        SealEngine e = engineOf(m);
        assertEquals(5, e.aCount());
        assertEquals(1, e.groupIds().size());

        SealEngine.BatchResult r = e.applyChanges(List.of(EngineChange.barrier(8, 8, 8)));

        assertEquals(1, r.removedA);
        assertEquals(1, r.fastNegationMisses);
        assertEquals(1, r.splits);
        assertEquals(4, r.groupsAfter);
        assertEquals(4, r.aAfter);
        assertEquals(1, r.fallbackFloods);
        assertEquals(0, r.twoWayShortCircuits);
        assertEquals(4, r.floodVisitedCells);
        assertArrayEquals(new int[]{1, 1, 1, 1}, sizes(e));
        assertEquals(4, groupsAt(e, new int[][]{{7, 8, 8}, {9, 8, 8}, {8, 8, 7}, {8, 8, 9}}).size());
        assertOk(e);
    }
}
