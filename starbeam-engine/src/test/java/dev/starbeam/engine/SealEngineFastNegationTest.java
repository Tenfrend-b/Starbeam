package dev.starbeam.engine;

import dev.starbeam.engine.SealEngine.EngineChange;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Random;

import static dev.starbeam.engine.EngineTestSupport.*;
import static org.junit.jupiter.api.Assertions.*;

/**
 * Targeted tests for the single-A- fast-negation witness: the exact sufficient condition based on
 * the 26-cell shell around the removed cell, its interior / page-face / page-edge / page-corner
 * geometry (F_in in-page connectivity, F_out back-connection inside L), conservative fallbacks, tiny
 * groups, mixed batches, a row-by-row wall build, and a differential random oracle against the same
 * engine with fast negation disabled.
 */
class SealEngineFastNegationTest {

    // ------------------------------------------------------------------
    // geometry helpers
    // ------------------------------------------------------------------
    private interface CellPred {
        boolean test(int x, int y, int z);
    }

    /** All-BARRIER map with exactly the predicate cells PASSABLE (A iff star-closed). */
    private static BinaryStarMap aMap(int dx, int dy, int dz, CellPred pred) {
        BinaryStarMap map = new BinaryStarMap(dx, dy, dz);
        map.resetAllBarrier();
        for (int x = 0; x < dx; x++) {
            for (int y = 0; y < dy; y++) {
                for (int z = 0; z < dz; z++) {
                    if (pred.test(x, y, z)) {
                        map.setBarrier(x, y, z, false);
                    }
                }
            }
        }
        return map;
    }

    private static SealEngine engineOf(BinaryStarMap map) {
        SealEngine e = new SealEngine(map);
        e.rebuildIndexFromMap();
        assertOk(e);
        return e;
    }

    /** Compact-domain solid shell room (same geometry as EngineTestSupport.roomMap, smaller domain). */
    private static BinaryStarMap compactRoom(int side, int base, int dim) {
        BinaryStarMap map = new BinaryStarMap(dim, dim, dim);
        map.resetAllPassable();
        int hi = base + side - 1;
        for (int x = base; x <= hi; x++) {
            for (int y = base; y <= hi; y++) {
                for (int z = base; z <= hi; z++) {
                    boolean shell = x == base || x == hi || y == base || y == hi || z == base || z == hi;
                    if (shell) {
                        map.setBarrier(x, y, z, true);
                    }
                }
            }
        }
        return map;
    }

    private static void expectSingleFastPass(SealEngine e, int x, int y, int z, String what) {
        SealEngine.BatchResult r = e.applyChanges(List.of(EngineChange.barrier(x, y, z)));
        assertEquals(1, r.removedA, what + ": removedA");
        assertEquals(0, r.addedA, what + ": addedA");
        assertEquals(0, r.splits, what + ": splits");
        assertEquals(1, r.fastNegated, what + ": fastNegated");
        assertEquals(0, r.fastNegationMisses, what + ": fastNegationMisses");
        assertEquals(0, r.floodRuns, what + ": no flood may run");
        assertEquals(0, r.pagesRebuilt, what + ": no page topology rebuild");
        assertEquals(0, r.fallbackFloods, what + ": no fallback flood");
        assertOk(e);
        long g = e.groupIds().get(0);
        assertEquals(-1L, e.groupOf(p(x, y, z)), what + ": v must not be A");
        assertTrue(e.sizeOf((int) g) > 0);
        // Repair: the cell comes back as A through the A+ path, restoring the original group.
        SealEngine.BatchResult back = e.applyChanges(List.of(EngineChange.passable(x, y, z)));
        assertEquals(1, back.addedA, what + ": repair addedA");
        assertEquals(0, back.floodRuns, what + ": repair is A+ only");
        assertOk(e);
    }

    // ------------------------------------------------------------------
    // 1. interior / face / edge / corner cases, F_out empty and non-empty
    // ------------------------------------------------------------------
    @Test
    void singlePlacementFastPassesForInteriorFaceEdgeAndCornerCells() {
        // 32^3 room in a 48^3 domain: interior 1..30 crosses page boundaries at 16 in all axes.
        // Positions cover: interior of a page (F_out empty, all 26 shell cells A), page face on both
        // the local-0 and local-15 side (|F_out| = 1), page edge (|F_out| = 2) and page corner
        // (|F_out| = 3); the page-local F_in cells are connected through the block of A inside the
        // 26-frame, and each out-of-page neighbour connects back through diagonal L cells.
        BinaryStarMap map = compactRoom(32, 0, 48);
        SealEngine e = engineOf(map);
        long air = 30L * 30L * 30L;
        assertEquals(air, e.aCount());
        int[][] cases = {
                {20, 20, 20}, // page interior, all 26 neighbours A (F_out empty)
                {16, 20, 20}, // page face, local x=0: F_out = (15,20,20)
                {15, 20, 20}, // page face, local x=15: F_out = (16,20,20)
                {16, 16, 20}, // page edge (x,y local 0)
                {15, 15, 20}, // page edge (x,y local 15)
                {20, 16, 16}, // page edge (y,z local 0)
                {16, 16, 16}, // page corner (all local 0)
                {15, 15, 15}, // page corner (all local 15)
                {15, 16, 16}, // mixed page corner
        };
        for (int[] c : cases) {
            int x = c[0], y = c[1], z = c[2];
            for (int d = 0; d < 6; d++) {
                long q = BinaryStarMap.offset(p(x, y, z), d);
                assertTrue(e.isA(q), "test geometry: every 6-neighbour of " + x + "," + y + "," + z + " must be A");
            }
            expectSingleFastPass(e, x, y, z, "placement at " + x + "," + y + "," + z);
            assertEquals(air, e.aCount());
        }
        // The interior case really had all 26 surrounding cells in A.
        for (int dx = -1; dx <= 1; dx++) {
            for (int dy = -1; dy <= 1; dy++) {
                for (int dz = -1; dz <= 1; dz++) {
                    if (dx != 0 || dy != 0 || dz != 0) {
                        assertTrue(e.isA(p(20 + dx, 20 + dy, 20 + dz)));
                    }
                }
            }
        }
        assertEquals(1, e.groupIds().size());
        assertEquals(air, e.sizeOf(e.groupIds().get(0)));
    }

    // ------------------------------------------------------------------
    // 2. F_out non-empty: local detour inside L accepted; detour leaving L rejected
    // ------------------------------------------------------------------
    private static boolean blockAndCorridor(int x, int y, int z, boolean localDetour) {
        // A block x=16..22, y=6..10, z=6..10 in page x=1 (v=(16,8,8) sits on its page-x face).
        if (x >= 16 && x <= 22 && y >= 6 && y <= 10 && z >= 6 && z <= 10) {
            return true;
        }
        // Corridor from the out-of-page neighbour u=(15,8,8) that goes around the 26-shell:
        // (15,8,8) -> (14,8,8..11) -> (15,8,11) -> (16,8,11) -> block (16,8,10).
        if (x == 15 && y == 8 && z == 8) {
            return true;
        }
        if (x == 14 && y == 8 && z >= 8 && z <= 11) {
            return true;
        }
        if (x == 15 && y == 8 && z == 11) {
            return true;
        }
        if (x == 16 && y == 8 && z == 11) {
            return true;
        }
        // Optional one-cell local bridge u=(15,8,8) -> (15,8,9) -> F_in cell (16,8,9).
        return localDetour && x == 15 && y == 8 && z == 9;
    }

    @Test
    void outOfPageNeighbourNeedsALocalPathBackIntoThe26Shell() {
        // Without the local bridge: F_in (the five in-page neighbours of v=(16,8,8)) is connected,
        // but u=(15,8,8) can only reach the group through a corridor that leaves the 26-shell, so
        // condition (c) fails and the witness conservatively misses. The group is still connected,
        // hence the exact flood finds no split.
        BinaryStarMap far = aMap(40, 40, 40, (x, y, z) -> blockAndCorridor(x, y, z, false));
        SealEngine ef = engineOf(far);
        assertEquals(182, ef.aCount(), "block 175 + corridor 7");
        assertEquals(1, ef.groupIds().size());
        SealEngine.BatchResult rf = ef.applyChanges(List.of(EngineChange.barrier(16, 8, 8)));
        assertEquals(1, rf.removedA);
        assertEquals(0, rf.splits, "corridor keeps the group connected");
        assertEquals(0, rf.fastNegated, "F_out is not locally connected to F_in -> must fall back");
        assertEquals(1, rf.fastNegationMisses);
        assertEquals(1, rf.floodRuns, "tiny group runs the exact cell fallback after the miss");
        assertEquals(1, rf.fallbackFloods);
        assertEquals(1, ef.groupIds().size());
        assertEquals(181, ef.aCount());
        assertOk(ef);

        // With the local bridge (15,8,9) A, u connects to F_in via (15,8,9)-(16,8,9) inside L, so
        // condition (c) holds and the same removal is fast-negated with no flood at all.
        BinaryStarMap near = aMap(40, 40, 40, (x, y, z) -> blockAndCorridor(x, y, z, true));
        SealEngine en = engineOf(near);
        assertEquals(183, en.aCount(), "block 175 + corridor 7 + bridge 1");
        SealEngine.BatchResult rn = en.applyChanges(List.of(EngineChange.barrier(16, 8, 8)));
        assertEquals(1, rn.removedA);
        assertEquals(0, rn.splits);
        assertEquals(1, rn.fastNegated, "local bridge inside L makes the witness succeed");
        assertEquals(0, rn.fastNegationMisses);
        assertEquals(0, rn.floodRuns);
        assertEquals(0, rn.fallbackFloods);
        assertEquals(1, en.groupIds().size());
        assertEquals(182, en.aCount());
        assertOk(en);
    }

    // ------------------------------------------------------------------
    // 3. F_in empty / F_in disconnected / tiny groups
    // ------------------------------------------------------------------
    @Test
    void emptyOrDisconnectedInPageNeighboursFallBackConservatively() {
        // 2x2x2 A block at the corner of page (16..31)^3: v=(16,16,16) has only out-of-page A
        // neighbours, so F_in is empty -> conservative miss; the tiny 7-cell survivor stays connected.
        BinaryStarMap corner = aMap(32, 32, 32, (x, y, z) -> {
            int lx = x - 15, ly = y - 15, lz = z - 15;
            return lx >= 0 && lx <= 1 && ly >= 0 && ly <= 1 && lz >= 0 && lz <= 1;
        });
        SealEngine ec = engineOf(corner);
        assertEquals(8, ec.aCount());
        SealEngine.BatchResult rc = ec.applyChanges(List.of(EngineChange.barrier(16, 16, 16)));
        assertEquals(1, rc.removedA);
        assertEquals(0, rc.splits);
        assertEquals(0, rc.fastNegated, "F_in is empty at a page corner");
        assertEquals(1, rc.fastNegationMisses);
        assertEquals(1, rc.floodRuns, "the miss runs the exact flood/fallback");
        assertEquals(1, rc.fallbackFloods, "tiny group uses cell-level BFS");
        assertEquals(1, ec.groupIds().size());
        assertEquals(7, ec.aCount());
        assertOk(ec);

        // Three-cell corridor, middle cell removed: F_in = {both ends}, disconnected in-page, so
        // the witness misses and the exact tiny BFS does split the group.
        BinaryStarMap line = aMap(24, 24, 24, (x, y, z) ->
                y == 6 && z == 6 && x >= 6 && x <= 8);
        SealEngine el = engineOf(line);
        assertEquals(3, el.aCount());
        SealEngine.BatchResult rl = el.applyChanges(List.of(EngineChange.barrier(7, 6, 6)));
        assertEquals(1, rl.removedA);
        assertEquals(1, rl.splits);
        assertEquals(0, rl.fastNegated);
        assertEquals(1, rl.fastNegationMisses);
        assertEquals(1, rl.floodRuns);
        assertEquals(1, rl.fallbackFloods);
        assertEquals(2, el.activeGroups());
        assertArrayEquals(new int[]{1, 1}, el.groupIds().stream().mapToInt(el::sizeOf).sorted().toArray());
        assertOk(el);
    }

    @Test
    void tinyGroupSinglePlacementIsFastNegatedWithoutCellFlood() {
        // 2x2 A square: removing corner (5,5,5) leaves (6,5,5) and (5,6,5), which are connected
        // through the diagonal A cell (6,6,5) inside the page-local 26-frame. Group size is 4
        // (< TINY_GROUP_CELLS), yet fast negation must skip the cell-level flood as well.
        BinaryStarMap sq = aMap(24, 24, 24, (x, y, z) ->
                y == 5 && z == 5 && x >= 5 && x <= 6
                        || y == 6 && z == 5 && x >= 5 && x <= 6);
        SealEngine e = engineOf(sq);
        assertEquals(4, e.aCount());
        SealEngine.BatchResult r = e.applyChanges(List.of(EngineChange.barrier(5, 5, 5)));
        assertEquals(1, r.removedA);
        assertEquals(0, r.splits);
        assertEquals(1, r.fastNegated, "tiny group fast-passes through the in-page diagonal");
        assertEquals(0, r.fastNegationMisses);
        assertEquals(0, r.floodRuns, "no cell-level flood for a fast-negated tiny group");
        assertEquals(0, r.fallbackFloods);
        assertEquals(1, e.activeGroups());
        assertEquals(3, e.aCount());
        assertEquals(3, e.sizeOf(e.groupIds().get(0)));
        assertOk(e);

        // A 3-cell L: removing (6,5,5) leaves two adjacent cells; F_in is just (5,5,5), F_out empty.
        BinaryStarMap l = aMap(24, 24, 24, (x, y, z) ->
                y == 5 && z == 5 && x >= 5 && x <= 6 || x == 5 && y == 6 && z == 5);
        SealEngine el = engineOf(l);
        assertEquals(3, el.aCount());
        SealEngine.BatchResult rl = el.applyChanges(List.of(EngineChange.barrier(6, 5, 5)));
        assertEquals(0, rl.splits);
        assertEquals(1, rl.fastNegated);
        assertEquals(0, rl.floodRuns);
        assertEquals(1, el.activeGroups());
        assertEquals(2, el.sizeOf(el.groupIds().get(0)));
        assertOk(el);
    }

    // ------------------------------------------------------------------
    // 4. conservative multi-cell / cross-group / mixed batches
    // ------------------------------------------------------------------
    @Test
    void multiCellRemovalsAndMixedGroupBatchesStayExact() {
        // Two adjacent removals from the same huge group: no fast negation; the flood proves the
        // room is still connected.
        SealEngine e = roomEngine(20, 0);
        SealEngine.BatchResult r = e.applyChanges(List.of(
                EngineChange.barrier(10, 10, 10), EngineChange.barrier(10, 10, 11)));
        assertEquals(2, r.removedA);
        assertEquals(0, r.splits);
        assertEquals(0, r.fastNegated, "multi-cell removal must not use the single-cell witness");
        assertEquals(0, r.fastNegationMisses, "misses count single-cell removal groups only");
        assertEquals(1, r.floodRuns);
        assertEquals(1, e.activeGroups());
        assertEquals(5830, e.sizeOf(e.groupIds().get(0)));
        assertOk(e);

        // Two different groups each lose exactly one A cell in one batch: each group's 26-shell
        // witness is independent, both are fast-negated, and no flood runs.
        SealEngine s = new SealEngine(archiveStressMap());
        s.rebuildIndexFromMap();
        assertOk(s);
        int gA = -1, gB = -1;
        for (int g : s.groupIds()) {
            if (s.sizeOf(g) == 5607) gA = g;
            if (s.sizeOf(g) == 5832) gB = g;
        }
        assertTrue(gA >= 0 && gB >= 0);
        SealEngine.BatchResult both = s.applyChanges(List.of(
                EngineChange.barrier(5, 5, 5), EngineChange.barrier(30, 30, 30)));
        assertEquals(2, both.removedA);
        assertEquals(0, both.splits);
        assertEquals(2, both.fastNegated, "one single-A- group per room, both fast-negated");
        assertEquals(0, both.floodRuns);
        assertEquals(5606, s.sizeOf(gA));
        assertEquals(5831, s.sizeOf(gB));
        assertEquals(11, s.activeGroups());
        assertOk(s);

        // Mixed batch: Room A loses one A cell (fast-negated) while opening Room C's shell removes
        // three shadow cells from Room C (multi-cell -> its tiny flood runs). Room A's decision is
        // unaffected by the other group's removals; the final partition is exact.
        SealEngine m = new SealEngine(archiveStressMap());
        m.rebuildIndexFromMap();
        assertOk(m);
        int gA2 = -1, gC = -1;
        for (int g : m.groupIds()) {
            if (m.sizeOf(g) == 5607) gA2 = g;
            if (m.sizeOf(g) == 27) gC = g;
        }
        assertTrue(gA2 >= 0 && gC >= 0);
        SealEngine.BatchResult mixed = m.applyChanges(List.of(
                EngineChange.barrier(5, 6, 5), EngineChange.passable(48, 50, 50)));
        assertEquals(4, mixed.removedA, "1 A cell from Room A + 3 shadow cells from Room C");
        assertEquals(0, mixed.addedA);
        assertEquals(0, mixed.splits);
        assertEquals(1, mixed.fastNegated, "only Room A's single-A- group is fast-negated");
        assertEquals(0, mixed.fastNegationMisses, "Room C's multi-cell removal is not a single-cell miss");
        assertEquals(1, mixed.floodRuns, "Room C's tiny flood runs");
        assertEquals(5606, m.sizeOf(gA2));
        assertEquals(24, m.sizeOf(gC));
        assertEquals(11, m.activeGroups());
        assertOk(m);
    }

    // ------------------------------------------------------------------
    // 5. row-by-row single-cell wall build
    // ------------------------------------------------------------------
    @Test
    void rowByRowSingleCellWallBuildMostlyFastNegatesAndClosureSplits() {
        // 48^3 room in a 64^3 domain. Build the full interior wall x=24 one cell at a time, row by
        // row (y outer, z inner). Every placement except the final closing cell must leave the room
        // connected. Interior placements and most page-boundary placements are fast-negated; the
        // page-edge/page-tail corners where the in-page F_in connection is blocked fall back to the
        // exact flood, and the last cell (198,198-style closure) is a real true split.
        BinaryStarMap map = compactRoom(48, 0, 64);
        SealEngine e = engineOf(map);
        int inner = 46;
        assertEquals((long) inner * inner * inner, e.aCount());
        int total = inner * inner;
        int hits = 0, misses = 0, floods = 0;
        long t0 = System.nanoTime();
        for (int y = 1; y <= inner; y++) {
            for (int z = 1; z <= inner; z++) {
                SealEngine.BatchResult r = e.applyChanges(List.of(EngineChange.barrier(24, y, z)));
                assertEquals(1, r.removedA, "placement at " + y + "," + z);
                assertEquals(0, r.addedA);
                boolean last = (y == inner && z == inner);
                if (last) {
                    assertEquals(1, r.splits, "only the final closure cell truly splits");
                    assertEquals(1, r.fastNegationMisses, "the closing cell's F_out cannot rejoin F_in in L");
                    assertEquals(0, r.fastNegated);
                } else {
                    assertEquals(0, r.splits, "no earlier placement may split; at " + y + "," + z);
                }
                if (r.fastNegated > 0) {
                    hits++;
                    assertEquals(0, r.floodRuns, "fast-negated placements run no flood");
                } else {
                    misses++;
                    assertEquals(1, r.floodRuns, "every miss falls back to the exact flood");
                }
                floods += (int) r.floodRuns;
                if ((y & 7) == 0 && z == inner) {
                    // Periodic structural check keeps the test bounded while exercising splits.
                    assertOk(e);
                }
            }
        }
        long ms = (System.nanoTime() - t0) / 1_000_000;
        System.out.printf(java.util.Locale.ROOT,
                "[fast-negation 48^3 row wall] blocks=%d fast=%d miss=%d hitRate=%.2f%% totalMs=%d%n",
                total, hits, misses, 100.0 * hits / total, ms);
        assertEquals(total, hits + misses);
        assertEquals(misses, floods, "every witness miss ran exactly one flood");
        assertTrue(hits >= total * 0.95, "expected most row-by-row placements to fast-pass: hits=" + hits);
        assertTrue(misses >= 1, "the closure cell must fall back");
        assertEquals(2, e.activeGroups());
        int[] sizes = e.groupIds().stream().mapToInt(e::sizeOf).sorted().toArray();
        // left x=1..23 (23 columns), right x=25..46 (22 columns), each 46*46.
        assertArrayEquals(new int[]{22 * inner * inner, 23 * inner * inner}, sizes);
        assertEquals((long) inner * inner * inner - total, e.aCount());
        assertOk(e);
    }

    // ------------------------------------------------------------------
    // 6. differential random oracle: fast negation on vs off
    // ------------------------------------------------------------------
    @Test
    void randomEditsWithFastNegationMatchExactEngineAndOracle() {
        Random rnd = new Random(0xF457A11L);
        for (int trial = 0; trial < 3; trial++) {
            // Each engine must own its map: the binary map is mutated by applyChanges and is shared
            // state outside the engine's synchronization.
            SealEngine fast = new SealEngine(roomMap(20, 0));
            SealEngine slow = new SealEngine(roomMap(20, 0));
            fast.rebuildIndexFromMap();
            slow.rebuildIndexFromMap();
            slow.setFastNegationEnabled(false);
            assertOk(fast);
            assertOk(slow);
            int fastHits = 0;
            for (int step = 0; step < 60; step++) {
                int x = rnd.nextInt(20);
                int y = rnd.nextInt(20);
                int z = rnd.nextInt(20);
                boolean barrier = rnd.nextBoolean();
                List<EngineChange> batch = List.of(barrier
                        ? EngineChange.barrier(x, y, z) : EngineChange.passable(x, y, z));
                SealEngine.BatchResult rf = fast.applyChanges(batch);
                SealEngine.BatchResult rs = slow.applyChanges(batch);
                fastHits += rf.fastNegated;
                assertEquals(0, rs.fastNegated, "disabled engine must never fast-negate");
                assertEquals(rs.removedA, rf.removedA, "removedA at step " + step + " toggle " + barrier
                        + " " + x + "," + y + "," + z);
                assertEquals(rs.addedA, rf.addedA, "addedA at step " + step);
                assertEquals(rs.splits, rf.splits, "splits at step " + step + " toggle " + barrier
                        + " " + x + "," + y + "," + z);
                assertEquals(rs.groupsAfter, rf.groupsAfter, "groupsAfter at step " + step);
                assertOk(fast);
                assertOk(slow);
                assertArrayEquals(slow.currentPartition(), fast.currentPartition(),
                        "partition differs from the conservative engine at step " + step);
            }
            assertTrue(fastHits > 0, "the random walk should hit the fast-negation path at least once");
        }

        // Same differential check over the archive stress shape (MULTI + COMPLEX pages, tiny group),
        // including small mixed batches.
        Random rnd2 = new Random(0xF457B47EL);
        for (int trial = 0; trial < 2; trial++) {
            SealEngine fast = new SealEngine(archiveStressMap());
            SealEngine slow = new SealEngine(archiveStressMap());
            fast.rebuildIndexFromMap();
            slow.rebuildIndexFromMap();
            slow.setFastNegationEnabled(false);
            assertOk(fast);
            assertOk(slow);
            for (int step = 0; step < 30; step++) {
                int k = 1 + rnd2.nextInt(3);
                List<EngineChange> batch = new ArrayList<>();
                for (int j = 0; j < k; j++) {
                    int base = switch (rnd2.nextInt(3)) {
                        case 0 -> 0;
                        case 1 -> 24;
                        default -> 48;
                    };
                    int side = base == 48 ? 5 : 20;
                    batch.add(rnd2.nextBoolean()
                            ? EngineChange.barrier(base + rnd2.nextInt(side), base + rnd2.nextInt(side),
                            base + rnd2.nextInt(side))
                            : EngineChange.passable(base + rnd2.nextInt(side), base + rnd2.nextInt(side),
                            base + rnd2.nextInt(side)));
                }
                SealEngine.BatchResult rf = fast.applyChanges(batch);
                SealEngine.BatchResult rs = slow.applyChanges(batch);
                assertEquals(rs.removedA, rf.removedA, "archive removedA at step " + step);
                assertEquals(rs.addedA, rf.addedA, "archive addedA at step " + step);
                assertEquals(rs.splits, rf.splits, "archive splits at step " + step);
                assertEquals(rs.groupsAfter, rf.groupsAfter, "archive groupsAfter at step " + step);
                assertOk(fast);
                assertOk(slow);
                assertArrayEquals(slow.currentPartition(), fast.currentPartition(),
                        "archive partition differs at step " + step + " batch=" + batch);
            }
        }
    }
}
