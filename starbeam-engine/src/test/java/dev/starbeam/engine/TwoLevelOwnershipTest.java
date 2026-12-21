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
 * Path B (two-level ownership) prototype tests: cell -> page-local block -> group.
 *
 * <p>Existing suites (basic / flood / archive / variable-domain / random) already exercise the same
 * public API. These tests add checks aimed at the ownership layer itself: true splits must re-own
 * blocks without relabelling the whole group, every public member/query view must stay exact, page
 * topology and archive round-trips must not leave stale block ids, and cross-page adjacency must
 * survive A+ re-partitioning (dirty-page adjacency rebuild).</p>
 */
class TwoLevelOwnershipTest {

    /** Public API + ownership invariants for every live group (also runs verify() + oracle). */
    private static void assertOwnershipExact(SealEngine e) {
        assertOk(e);
        int total = 0;
        for (int g : e.groupIds()) {
            long[] m = e.groupMembers(g);
            assertEquals(e.sizeOf(g), m.length, "sizeOf must equal groupMembers length for g" + g);
            assertTrue(m.length > 0);
            long first = e.firstCellOf(g);
            boolean firstFound = false;
            for (long p : m) {
                assertEquals(g, e.groupOf(p), "stale groupOf for member " + p + " of g" + g);
                if (p == first) {
                    firstFound = true;
                }
            }
            assertTrue(firstFound, "firstCellOf must be a member of g" + g);
            int[] seen = {0};
            assertTrue(e.forEachMember(g, p -> {
                seen[0]++;
                return true;
            }));
            assertEquals(m.length, seen[0], "forEachMember count for g" + g);
            total += m.length;
        }
        assertEquals(e.aCount(), total, "groupMembers union must cover A exactly");
        assertTrue(e.ownerBlocks() >= e.ownerPages(), "one block per non-empty page at minimum");
        assertTrue(e.ownerPages() <= e.aCount());
    }

    /** 39204-cell wall / 324-cell door cycle on the 20^3 room (exercises MULTI pages and merges). */
    @Test
    void wallSplitDoorCyclesAndWallRestoreKeepOwnershipExact() {
        SealEngine e = roomEngine(20, 0);
        assertOwnershipExact(e);
        int baseBlocks = e.ownerBlocks();
        int basePages = e.ownerPages();
        assertTrue(baseBlocks >= 8);
        assertEquals(5832, e.aCount());

        List<EngineChange> wall = new ArrayList<>();
        for (int y = 1; y <= 18; y++) {
            for (int z = 1; z <= 18; z++) {
                wall.add(EngineChange.barrier(10, y, z));
            }
        }
        // True split: 4 wall pages re-partitioned, blocks re-owned; no group-wide cell relabel.
        SealEngine.BatchResult r = e.applyChanges(wall);
        assertEquals(324, r.removedA);
        assertEquals(1, r.splits);
        assertEquals(2, r.groupsAfter);
        assertTrue(r.ownerPagesReblocked > 0 && r.ownerPagesReblocked <= 4,
                "only wall pages are re-partitioned: " + r.ownerPagesReblocked);
        assertTrue(r.ownerCellsReblocked < e.aCount(),
                "split must not relabel every survivor cell: " + r.ownerCellsReblocked + " vs A=" + e.aCount());
        assertTrue(r.ownerBlockRelabels > 0 && r.ownerBlockRelabels < e.ownerBlocks(),
                "only the non-base component's blocks are moved: " + r.ownerBlockRelabels);
        assertOwnershipExact(e);
        assertArrayEquals(new int[]{2592, 2916},
                e.groupIds().stream().mapToInt(e::sizeOf).sorted().toArray());
        // Every cell of the left half resolves to one group and every right-half cell to the other.
        int left = e.groupOf(p(1, 1, 1));
        int right = e.groupOf(p(18, 18, 18));
        assertNotEquals(left, right);
        for (int y = 1; y <= 3; y++) {
            for (int z = 1; z <= 3; z++) {
                assertEquals(left, e.groupOf(p(9, y, z)));
                assertEquals(right, e.groupOf(p(11, y, z)));
            }
        }

        // Open a door: 2 merges, blocks of both halves are spliced; member indices are not touched.
        SealEngine.BatchResult rOpen = e.applyChanges(List.of(EngineChange.passable(10, 5, 5)));
        assertEquals(1, rOpen.addedA);
        assertEquals(2, rOpen.merges);
        assertEquals(1, rOpen.groupsAfter);
        assertEquals(1, rOpen.ownerPagesReblocked, "A+ only re-partitions the page that gained a cell");
        assertOwnershipExact(e);
        assertEquals(5509, e.sizeOf(e.groupIds().get(0)));
        assertFalse(e.isOpen(e.groupIds().get(0)));

        // Close the door again: a second full split after an A+ re-partition (adjacency was dirty).
        SealEngine.BatchResult rClose = e.applyChanges(List.of(EngineChange.barrier(10, 5, 5)));
        assertEquals(1, rClose.removedA);
        assertEquals(1, rClose.splits);
        assertEquals(2, rClose.groupsAfter);
        assertOwnershipExact(e);
        assertArrayEquals(new int[]{2592, 2916},
                e.groupIds().stream().mapToInt(e::sizeOf).sorted().toArray());

        // Restore the whole wall plane: A+ 324 cells, 2 merges, ownership blocks fold back to base.
        List<EngineChange> restore = new ArrayList<>();
        for (EngineChange c : wall) {
            restore.add(EngineChange.passable(c.x, c.y, c.z));
        }
        SealEngine.BatchResult rRestore = e.applyChanges(restore);
        assertEquals(324, rRestore.addedA);
        assertEquals(2, rRestore.merges);
        assertEquals(1, rRestore.groupsAfter);
        assertEquals(0, rRestore.floodRuns);
        assertOwnershipExact(e);
        assertEquals(5832, e.aCount());
        assertEquals(baseBlocks, e.ownerBlocks(), "wall restore folds back to one block per page");
        assertEquals(basePages, e.ownerPages());
        assertEquals(1, e.groupIds().size());

        // Repeated split/merge cycles: remove the whole wall plane again (true split), re-open a
        // door (A+1 bridge merge), close the door (split), restore the wall (A+324 merge).
        for (int cycle = 0; cycle < 3; cycle++) {
            SealEngine.BatchResult c = e.applyChanges(wall);
            assertEquals(324, c.removedA);
            assertEquals(1, c.splits);
            assertEquals(2, c.groupsAfter);
            assertOwnershipExact(e);
            SealEngine.BatchResult o = e.applyChanges(List.of(EngineChange.passable(10, 5, 5)));
            assertEquals(1, o.addedA);
            assertEquals(2, o.merges);
            assertEquals(1, o.groupsAfter);
            assertOwnershipExact(e);
            assertEquals(5509, e.aCount());
            SealEngine.BatchResult close = e.applyChanges(List.of(EngineChange.barrier(10, 5, 5)));
            assertEquals(1, close.removedA);
            assertEquals(1, close.splits);
            assertEquals(2, close.groupsAfter);
            assertOwnershipExact(e);
            SealEngine.BatchResult restoreCycle = e.applyChanges(restore);
            assertEquals(324, restoreCycle.addedA);
            assertEquals(2, restoreCycle.merges);
            assertEquals(1, restoreCycle.groupsAfter);
            assertOwnershipExact(e);
            assertEquals(5832, e.aCount());
            assertEquals(baseBlocks, e.ownerBlocks());
        }
    }

    /**
     * Two rooms separated by a wall whose only door lies on the page boundary (x=15): removing that
     * one A cell removes the only cross-page A-A edge. Page 0 and page 1 adjacency lists are dirty;
     * a stale neighbour list would falsely keep the rooms connected.
     */
    @Test
    void crossPageBoundaryEdgeRemovalSplitsAndAdditionMerges() {
        BinaryStarMap m = new BinaryStarMap();
        m.resetAllPassable();
        for (int x = 0; x <= 19; x++) {
            for (int y = 0; y <= 19; y++) {
                for (int z = 0; z <= 19; z++) {
                    boolean shell = x == 0 || x == 19 || y == 0 || y == 19 || z == 0 || z == 19;
                    boolean wall = x == 15 && y >= 1 && y <= 18 && z >= 1 && z <= 18
                            && !(y == 5 && z == 5);
                    if (shell || wall) {
                        m.setBarrier(x, y, z, true);
                    }
                }
            }
        }
        SealEngine e = new SealEngine(m);
        e.rebuildIndexFromMap();
        assertOwnershipExact(e);
        assertEquals(5509, e.aCount(), "left 14x18x18 + right 3x18x18 + door cell");
        assertEquals(1, e.groupIds().size());

        SealEngine.BatchResult close = e.applyChanges(List.of(EngineChange.barrier(15, 5, 5)));
        assertEquals(1, close.removedA);
        assertEquals(1, close.splits);
        assertEquals(2, close.groupsAfter);
        assertOwnershipExact(e);
        assertArrayEquals(new int[]{972, 4536},
                e.groupIds().stream().mapToInt(e::sizeOf).sorted().toArray());
        assertEquals(e.groupOf(p(14, 5, 5)), e.groupOf(p(10, 5, 5)));
        assertEquals(e.groupOf(p(16, 5, 5)), e.groupOf(p(18, 5, 5)));
        assertNotEquals(e.groupOf(p(14, 5, 5)), e.groupOf(p(16, 5, 5)));

        // Re-open the door: new A cell on the page boundary re-creates the edge; merges both groups.
        SealEngine.BatchResult open = e.applyChanges(List.of(EngineChange.passable(15, 5, 5)));
        assertEquals(1, open.addedA);
        assertEquals(2, open.merges);
        assertEquals(1, open.groupsAfter);
        assertOwnershipExact(e);
        assertEquals(5509, e.aCount());

        // Open a *different* wall cell far from the first: A+1 bridges the two groups again...
        SealEngine.BatchResult second = e.applyChanges(List.of(EngineChange.passable(15, 12, 12)));
        assertEquals(1, second.addedA);
        assertEquals(1, second.merges, "new 1-cell group joins the already-merged group");
        assertEquals(1, second.groupsAfter);
        assertOwnershipExact(e);
        // ...then close the original door: the new bridge keeps the group connected (false split).
        SealEngine.BatchResult falseSplit = e.applyChanges(List.of(EngineChange.barrier(15, 5, 5)));
        assertEquals(1, falseSplit.removedA);
        assertEquals(0, falseSplit.splits);
        assertEquals(1, falseSplit.groupsAfter);
        assertOwnershipExact(e);
        // Close the second bridge as well: now it truly splits.
        SealEngine.BatchResult realSplit = e.applyChanges(List.of(EngineChange.barrier(15, 12, 12)));
        assertEquals(1, realSplit.removedA);
        assertEquals(1, realSplit.splits);
        assertEquals(2, realSplit.groupsAfter);
        assertOwnershipExact(e);
    }

    /** Tiny group (cell-level fallback) and complex/multi pages still stay exact at block level. */
    @Test
    void tinyAndComplexShapesKeepBlockOwnershipExact() {
        // 3-cell corridor in an otherwise solid 8^3 box: tiny group -> cell-level DFS fallback.
        BinaryStarMap m = new BinaryStarMap();
        m.resetAllPassable();
        for (int x = 5; x <= 12; x++) {
            for (int y = 5; y <= 12; y++) {
                for (int z = 5; z <= 12; z++) {
                    boolean shell = x == 5 || x == 12 || y == 5 || y == 12 || z == 5 || z == 12;
                    boolean air = x >= 6 && x <= 8 && y == 6 && z == 6;
                    if (shell || (!air && x >= 6 && x <= 11 && y >= 6 && y <= 11 && z >= 6 && z <= 11)) {
                        m.setBarrier(x, y, z, true);
                    }
                }
            }
        }
        SealEngine e = new SealEngine(m);
        e.rebuildIndexFromMap();
        assertOwnershipExact(e);
        assertEquals(1, e.ownerBlocks(), "tiny corridor is a single local component block");
        SealEngine.BatchResult r = e.applyChanges(List.of(EngineChange.barrier(7, 6, 6)));
        assertEquals(1, r.splits);
        assertEquals(1, r.fallbackFloods, "tiny group uses the cell-level fallback");
        assertEquals(1, r.ownerBlockRelabels, "only one of the two page blocks changes owner");
        assertOwnershipExact(e);
        assertArrayEquals(new int[]{1, 1}, e.groupIds().stream().mapToInt(e::sizeOf).sorted().toArray());
        assertEquals(2, e.ownerBlocks());
        // Restore the middle cell: two merges, page re-partitioned back to one block.
        SealEngine.BatchResult r2 = e.applyChanges(List.of(EngineChange.passable(7, 6, 6)));
        assertEquals(2, r2.merges);
        assertEquals(1, r2.groupsAfter);
        assertOwnershipExact(e);
        assertEquals(1, e.ownerBlocks());

        // archiveStressMap: single-cavity pages, MULTI pages and a COMPLEX page (10 local comps).
        SealEngine s = new SealEngine(archiveStressMap());
        s.rebuildIndexFromMap();
        assertOwnershipExact(s);
        assertTrue(s.ownerBlocks() > s.ownerPages(), "some pages have multiple local components");
        // Toggle cells in each shape: Room A plain page, Room A walled page, Room B complex page,
        // and the tiny 5^3 Room C. Every edit re-partitions only the touched page(s).
        int[][] edits = {
                {3, 3, 3}, {12, 3, 3}, {17, 17, 17}, {25, 25, 25}, {49, 50, 49}, {20, 20, 20}
        };
        for (int[] c : edits) {
            SealEngine.BatchResult tr = s.applyChanges(List.of(EngineChange.barrier(c[0], c[1], c[2])));
            // A fast-negated single-cell removal skips re-partitioning altogether; otherwise at
            // most the touched page + a couple of neighbours are re-partitioned.
            assertTrue(tr.ownerPagesReblocked <= 3,
                    "a single toggle touches at most a few pages: " + tr.ownerPagesReblocked);
            assertOwnershipExact(s);
        }
        // The complex page (8 tiny singletons + 2 big rooms = 10 local comps) still verifies as
        // COMPLEX once a flood touched it. Two adjacent removals from Room A bypass fast negation
        // and run the block-graph flood over the page's local-component blocks.
        SealEngine.BatchResult complex = s.applyChanges(List.of(
                EngineChange.barrier(18, 17, 17), EngineChange.barrier(18, 17, 18)));
        assertEquals(2, complex.removedA);
        assertEquals(0, complex.fastNegated);
        assertEquals(1, complex.floodRuns);
        assertOwnershipExact(s);
        assertEquals("COMPLEX", s.pageTopologyStateOf(new BinaryStarMap().pageIndex(17, 17, 17)));
        assertTrue(complex.floodComplexPages >= 1, "graph flood still reports complex pages");
    }

    /** Archive v2 export/import rebuilds ownership blocks; loaded engines keep splitting correctly. */
    @Test
    void archiveRoundTripRebuildsOwnershipAndKeepsSplitting() {
        SealEngine e = new SealEngine(archiveStressMap());
        e.rebuildIndexFromMap();
        assertOwnershipExact(e);
        // Make a non-baseline state: split Room A's upper part via its internal wall? Simply remove
        // the Room A walled-page shell cell (shadow column) to exercise dirty topology + ownership.
        e.applyChanges(List.of(EngineChange.passable(0, 2, 2)));
        assertOwnershipExact(e);
        GroupArchive.Archive ar = GroupArchive.export(e, p -> "minecraft:stone");
        GroupArchive.verifyAgainst(e, ar);
        int blocksBefore = e.ownerBlocks();
        int pagesBefore = e.ownerPages();
        long[] partitionBefore = e.currentPartition();

        BinaryStarMap archivedMap = archiveStressMap();
        archivedMap.setBarrier(0, 2, 2, false);
        SealEngine fresh = new SealEngine(archivedMap);
        fresh.rebuildIndexFromMap();
        GroupArchive.loadInto(fresh, ar);
        assertOwnershipExact(fresh);
        assertEquals(blocksBefore, fresh.ownerBlocks(), "import recreates the same page-local blocks");
        assertEquals(pagesBefore, fresh.ownerPages());
        assertArrayEquals(partitionBefore, fresh.currentPartition());
        assertFalse(fresh.hasDirtyTopology(), "archive-restored topology is clean");
        GroupArchive.verifyAgainst(fresh, ar);

        // A fresh edit on the loaded engine must re-partition only its page and keep exact.
        SealEngine.BatchResult r = fresh.applyChanges(List.of(EngineChange.barrier(10, 10, 10)));
        assertOwnershipExact(fresh);
        assertTrue(r.ownerPagesReblocked <= 3);
        assertThrows(IllegalArgumentException.class, () -> GroupArchive.verifyAgainst(fresh, ar),
                "archive must no longer match after an edit");

        // Importing into an engine whose previous ownership state differs must fully replace it.
        SealEngine reused = new SealEngine(archiveStressMap());
        reused.rebuildIndexFromMap();
        reused.applyChanges(List.of(EngineChange.passable(0, 2, 2)));
        // Different ownership history / block ids, same map state as the archive.
        reused.applyChanges(List.of(EngineChange.barrier(25, 25, 25)));
        reused.applyChanges(List.of(EngineChange.passable(25, 25, 25)));
        assertOwnershipExact(reused);
        GroupArchive.loadInto(reused, ar);
        assertOwnershipExact(reused);
        assertEquals(blocksBefore, reused.ownerBlocks());
        assertEquals(pagesBefore, reused.ownerPages());
        assertArrayEquals(partitionBefore, reused.currentPartition());
    }

    /** Random edits including page-boundary cells, with exact ownership views after every step. */
    @Test
    void randomEditsAcrossPageBoundariesStayExact() {
        Random rnd = new Random(0x71E1E7L);
        for (int trial = 0; trial < 2; trial++) {
            SealEngine e = roomEngine(20, 0);
            assertOwnershipExact(e);
            for (int step = 0; step < 40; step++) {
                int x = 1 + rnd.nextInt(18);
                int y = 1 + rnd.nextInt(18);
                int z = 1 + rnd.nextInt(18);
                // Bias toward the page boundary x=15/16, y=15/16, z=15/16 to exercise cross-page edges.
                if (rnd.nextBoolean()) {
                    x = 14 + rnd.nextInt(4);
                }
                if (rnd.nextBoolean()) {
                    y = 14 + rnd.nextInt(4);
                }
                boolean barrier = rnd.nextBoolean();
                e.applyChanges(List.of(barrier ? EngineChange.barrier(x, y, z) : EngineChange.passable(x, y, z)));
                assertOwnershipExact(e);
            }
        }
    }

    /** Variable domain (64x48x32): page grid is 4x3x2; a true split across pages stays exact. */
    @Test
    void variableDomainWallSplitAndDoorMerge() {
        BinaryStarMap m = new BinaryStarMap(64, 48, 32);
        m.resetAllPassable();
        int base = 3;
        int side = 20;
        int hi = base + side - 1;
        int wallX = base + side / 2;
        for (int x = base; x <= hi; x++) {
            for (int y = base; y <= hi; y++) {
                for (int z = base; z <= hi; z++) {
                    boolean shell = x == base || x == hi || y == base || y == hi || z == base || z == hi;
                    if (shell) {
                        m.setBarrier(x, y, z, true);
                    }
                }
            }
        }
        SealEngine e = new SealEngine(m);
        e.rebuildIndexFromMap();
        assertOwnershipExact(e);
        assertEquals(5832, e.aCount());
        List<EngineChange> wall = new ArrayList<>();
        for (int y = base + 1; y <= hi - 1; y++) {
            for (int z = base + 1; z <= hi - 1; z++) {
                wall.add(EngineChange.barrier(wallX, y, z));
            }
        }
        SealEngine.BatchResult r = e.applyChanges(wall);
        assertEquals(324, r.removedA);
        assertEquals(1, r.splits);
        assertEquals(2, r.groupsAfter);
        assertOwnershipExact(e);
        assertArrayEquals(new int[]{2592, 2916},
                e.groupIds().stream().mapToInt(e::sizeOf).sorted().toArray());
        assertTrue(r.ownerCellsReblocked < e.aCount());
        SealEngine.BatchResult open = e.applyChanges(List.of(EngineChange.passable(wallX, 12, 12)));
        assertEquals(2, open.merges);
        assertEquals(1, open.groupsAfter);
        assertOwnershipExact(e);
        assertEquals(5509, e.aCount());
    }

    /**
     * A+ is incremental: append-only adds rewrite only the new cells, and a bridge merges only the
     * absorbed block's cells (union-by-size). No whole-page rescan / whole-page cell rewrite.
     */
    @Test
    void aPlusIncrementalOwnershipAvoidsWholePageRewrite() {
        SealEngine e = roomEngine(20, 0);
        assertOwnershipExact(e);
        int baseBlocks = e.ownerBlocks();
        int basePages = e.ownerPages();
        assertEquals(8, baseBlocks);

        // Single interior A-1 (fast-negated) then A+1: the new cell appends to the existing block.
        e.applyChanges(List.of(EngineChange.barrier(5, 5, 5)));
        assertOwnershipExact(e);
        SealEngine.BatchResult a1 = e.applyChanges(List.of(EngineChange.passable(5, 5, 5)));
        assertEquals(1, a1.addedA);
        assertEquals(1, a1.ownerPagesReblocked);
        assertEquals(1, a1.ownerCellsReblocked, "single A+ rewrites just the new cell");
        assertEquals(baseBlocks, e.ownerBlocks());
        assertOwnershipExact(e);

        // Shadow repair: 18 new A cells in two pages append to the existing single blocks.
        e.applyChanges(List.of(EngineChange.passable(0, 5, 5)));
        assertOwnershipExact(e);
        SealEngine.BatchResult rep = e.applyChanges(List.of(EngineChange.barrier(0, 5, 5)));
        assertEquals(18, rep.addedA);
        assertEquals(2, rep.ownerPagesReblocked);
        assertEquals(18, rep.ownerCellsReblocked, "shadow repair only writes the 18 new cells");
        assertEquals(baseBlocks, e.ownerBlocks());
        assertEquals(5832, e.aCount());
        assertOwnershipExact(e);

        // Split by a full wall, then destroy it one A+ cell at a time in reverse order
        // (the wall_perblock_destroy pattern): the first opened cell in each wall page bridges
        // that page's left/right blocks; the smaller right block is absorbed once per page.
        List<EngineChange> wall = new ArrayList<>();
        for (int y = 1; y <= 18; y++) {
            for (int z = 1; z <= 18; z++) {
                wall.add(EngineChange.barrier(10, y, z));
            }
        }
        SealEngine.BatchResult split = e.applyChanges(wall);
        assertEquals(1, split.splits);
        assertOwnershipExact(e);
        assertEquals(baseBlocks + 4, e.ownerBlocks());

        long cellsRewritten = 0;
        for (int i = wall.size() - 1; i >= 0; i--) {
            EngineChange c = wall.get(i);
            SealEngine.BatchResult r = e.applyChanges(List.of(EngineChange.passable(c.x, c.y, c.z)));
            assertEquals(1, r.addedA);
            assertEquals(1, r.ownerPagesReblocked);
            assertEquals(0, r.splits);
            cellsRewritten += r.ownerCellsReblocked;
            if ((i & 63) == 0) {
                assertOwnershipExact(e);
            }
        }
        // 324 new cells + the absorbed right blocks once per wall page (1125+225+225+45 = 1620).
        assertEquals(1944, cellsRewritten, "incremental wall destroy rewrites new + absorbed cells only");
        assertEquals(1, e.activeGroups());
        assertEquals(baseBlocks, e.ownerBlocks(), "bridged page blocks fold back to one per page");
        assertEquals(basePages, e.ownerPages());
        assertEquals(5832, e.aCount());
        assertOwnershipExact(e);
    }
}
