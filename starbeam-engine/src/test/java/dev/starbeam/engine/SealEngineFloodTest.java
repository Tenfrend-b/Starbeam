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
 * 1.1 tree-free flood / page-topology tests: advanced flood over local components, complex-page
 * per-cell fallback, tiny-group cell-level fallback, false/true splits, multi-page groups, mixed
 * batches, lazy open verdicts and large 200^3 smoke performance.
 */
class SealEngineFloodTest {

    private static int pageOf(int x, int y, int z) {
        return new BinaryStarMap().pageIndex(x, y, z);
    }

    @Test
    void partialSingleCavityPagesBulkFillAcrossDirtyPages() {
        SealEngine e = roomEngine(20, 0);
        assertEquals(5832, e.aCount());
        assertEquals(1, e.groupIds().size());
        int g = e.groupIds().get(0);
        // Baseline rebuild is lazy: no page topology yet.
        assertNull(e.pageTopologyOf(0));
        assertNull(e.pageTopologyOf(1));
        assertFalse(e.hasDirtyTopology());

        // Remove the shell barrier at (0,5,5): the shadow column x=1..18, y=5, z=5 loses A.
        // D spans pages xPage 0 (x=1..15) and xPage 1 (x=16..18), which are partial edge pages.
        SealEngine.BatchResult r = e.applyChanges(List.of(EngineChange.passable(0, 5, 5)));
        assertEquals(18, r.removedA);
        assertEquals(0, r.addedA);
        assertEquals(1, r.splitAttempts);
        assertEquals(0, r.splits);
        assertEquals(1, r.groupsAfter);
        assertEquals(5814, r.aAfter);
        assertEquals(0, r.fallbackFloods, "large group must use the advanced flood, not cell BFS");
        assertEquals(1, r.floodRuns);
        assertEquals(2, r.pagesRebuilt, "only the two dirty pages of the removed shadow column");
        assertEquals(0, r.floodComplexPages);
        assertTrue(r.floodBulkComponents >= 1);
        assertTrue(r.floodBulkPages >= 1, "both partial pages are single-cavity and bulk-filled");
        assertTrue(r.floodVisitedPages >= 2);
        assertTrue(r.floodVisitedCells > 0);
        assertTrue(r.bDirtyGroups >= 1);
        assertTrue(r.merges == 0);

        // Partial page x=16..18 is still a single local component (single cavity).
        int page0 = pageOf(0, 0, 0);
        int page1 = pageOf(16, 0, 0);
        assertEquals("SINGLE", e.pageTopologyStateOf(page0));
        assertEquals("SINGLE", e.pageTopologyStateOf(page1));
        PageTopology t1 = e.pageTopologyOf(page1);
        assertNotNull(t1);
        assertEquals(672, t1.aCount, "3x15x15 partial page minus the 3-cell shadow line");
        assertEquals(1, t1.compCount);
        assertFalse(e.hasDirtyTopology(), "flood rebuilt the dirty pages it needed");
        assertEquals(5814, e.aCount());
        assertEquals(1, e.groupIds().size());
        assertEquals(g, e.groupIds().get(0), "connected group keeps its id");
        assertTrue(e.isOpen(g), "the opened shell hole makes the remaining group OPEN");
        assertOk(e);

        // Repair the hole: the 18 shadow cells are re-created as A (plus), join the old group.
        SealEngine.BatchResult r2 = e.applyChanges(List.of(EngineChange.barrier(0, 5, 5)));
        assertEquals(18, r2.addedA);
        assertEquals(0, r2.removedA);
        assertEquals(1, r2.merges, "new 18-cell component merges into the old group");
        assertEquals(0, r2.floodRuns, "A+ fast path performs no flood");
        assertEquals(0, r2.pagesRebuilt, "A+ does not rebuild page topology");
        assertEquals(1, r2.groupsAfter);
        assertEquals(5832, r2.aAfter);
        int g2 = e.groupIds().get(0);
        assertFalse(e.isOpen(g2), "repairing the shell seals the room again");
        assertOk(e);
    }

    @Test
    void multiComponentPageIsTraversedThroughLocalNodesAndOtherPages() {
        SealEngine e = new SealEngine(archiveStressMap());
        e.rebuildIndexFromMap();
        assertOk(e);
        int gA = -1;
        for (int g : e.groupIds()) {
            if (e.sizeOf(g) == 5607) {
                gA = g;
            }
        }
        assertTrue(gA >= 0, "Room A group present");
        int page0 = pageOf(0, 0, 0);
        assertNull(e.pageTopologyOf(page0));

        // Room A's page 0 has two local components (wall x=8 inside y/z 1..15). Delete one A cell
        // in each local component in one batch: seeds start in two different local comps, so the
        // flood must traverse local-component nodes across other pages to connect them.
        SealEngine.BatchResult r = e.applyChanges(List.of(
                EngineChange.barrier(3, 3, 3), EngineChange.barrier(12, 3, 3)));
        assertEquals(2, r.removedA);
        assertEquals(0, r.addedA);
        assertEquals(1, r.splitAttempts);
        assertEquals(0, r.splits, "the two local comps are connected around the wall via page y=16..18");
        assertEquals(11, r.groupsAfter, "Room A stays one group; the other 10 groups are untouched");
        assertEquals(0, r.fallbackFloods);
        assertEquals(1, r.floodRuns);
        assertTrue(r.floodBulkComponents >= 2, "both seed local components are bulk-filled as nodes");
        assertEquals(0, r.floodComplexPages, "must not use the complex page here");
        assertEquals("MULTI", e.pageTopologyStateOf(page0));
        PageTopology t0 = e.pageTopologyOf(page0);
        assertEquals(2, t0.compCount);
        assertEquals(11472, e.aCount());
        assertEquals(5605, e.sizeOf(gA), "Room A remains one group");
        assertOk(e);
        // Room B and the tiny rooms are untouched.
        int groups = e.groupIds().size();
        assertEquals(11, groups);
    }

    @Test
    void multiComponentPageSeparatesDifferentGroups() {
        // Two rooms share page (16..31)^3: R1 18^3 (interior 16^3 = 4096, A comp is one corner cell
        // at (16,16,16) in that page) and R2 20^3 at base 20 (interior 21..38, 5832; 11^3 in page).
        BinaryStarMap map = new BinaryStarMap();
        map.resetAllPassable();
        for (int base : new int[]{0, 20}) {
            int side = base == 0 ? 18 : 20;
            for (int x = base; x < base + side; x++) {
                for (int y = base; y < base + side; y++) {
                    for (int z = base; z < base + side; z++) {
                        boolean shell = x == base || x == base + side - 1
                                || y == base || y == base + side - 1
                                || z == base || z == base + side - 1;
                        if (shell) {
                            map.setBarrier(x, y, z, true);
                        }
                    }
                }
            }
        }
        SealEngine e = new SealEngine(map);
        e.rebuildIndexFromMap();
        assertOk(e);
        assertEquals(2, e.groupIds().size());
        int small = -1, big = -1;
        for (int g : e.groupIds()) {
            if (e.sizeOf(g) == 4096) small = g;
            if (e.sizeOf(g) == 5832) big = g;
        }
        assertTrue(small >= 0 && big >= 0);
        int shared = pageOf(16, 16, 16);
        // Delete one interior cell of the big room in the shared page. The 26-neighbour witness
        // proves the removal is not a cut vertex, so no flood runs and the page topology is not
        // rebuilt eagerly (it stays dirty until something needs it).
        SealEngine.BatchResult r = e.applyChanges(List.of(EngineChange.barrier(25, 25, 25)));
        assertEquals(1, r.removedA);
        assertEquals(0, r.splits);
        assertEquals(1, r.fastNegated, "single interior A- is fast-negated");
        assertEquals(0, r.floodRuns, "fast negation skips the split flood");
        assertEquals(0, r.pagesRebuilt);
        assertEquals(5831, e.sizeOf(big));
        assertEquals(4096, e.sizeOf(small), "flood for R2 must not touch R1's local comp in same page");
        assertEquals(2, e.groupIds().size());
        assertNull(e.pageTopologyOf(shared), "fast-negated page was never built");
        assertOk(e);
        // A two-cell removal in R2 cannot be fast-negated, so the full flood runs and builds the
        // shared page: R1's single cell and R2's local component remain two separate MULTI comps.
        SealEngine.BatchResult rb = e.applyChanges(List.of(
                EngineChange.barrier(27, 27, 27), EngineChange.barrier(27, 27, 28)));
        assertEquals(2, rb.removedA);
        assertEquals(0, rb.fastNegated);
        assertEquals(1, rb.floodRuns);
        assertEquals(0, rb.fallbackFloods);
        assertEquals(0, rb.splits);
        assertEquals(5829, e.sizeOf(big));
        assertEquals(4096, e.sizeOf(small), "flood for R2 must not touch R1's local comp in same page");
        assertEquals("MULTI", e.pageTopologyStateOf(shared));
        assertEquals(2, e.pageTopologyOf(shared).compCount);
        assertOk(e);

        // Removing the only A cell of R1 inside the shared page leaves 4095 survivors, still above
        // TINY_GROUP_CELLS (512). That cell sits at the local corner (0,0,0) of the shared page and
        // its only A neighbours (15,16,16), (16,15,16), (16,16,15) are all out-of-page, so F_in is
        // empty and the witness conservatively misses. The block-graph flood runs for R1, rebuilds
        // its pages, and never needs the shared page (R1 has no surviving cell there).
        SealEngine.BatchResult r2 = e.applyChanges(List.of(EngineChange.barrier(16, 16, 16)));
        assertEquals(1, r2.removedA);
        assertEquals(0, r2.splits);
        assertEquals(0, r2.fastNegated, "F_in is empty at a page corner -> fallback");
        assertEquals(1, r2.fastNegationMisses);
        assertEquals(4095, e.sizeOf(small));
        assertEquals(0, r2.fallbackFloods);
        assertEquals(1, r2.floodRuns);
        assertTrue(r2.pagesRebuilt >= 3);
        assertNull(e.pageTopologyOf(shared), "shared page was invalidated and is not needed by R1's flood");
        assertEquals(2, e.groupIds().size());
        // The shared page now only contains R2's local component: settling rebuilds it as SINGLE.
        assertTrue(e.settleTopology() >= 1);
        assertEquals("SINGLE", e.pageTopologyStateOf(shared));
        assertOk(e);
    }

    @Test
    void fullWallSplitsLargeGroupThenDoorMergesItBack() {
        SealEngine e = roomEngine(20, 0);
        assertEquals(5832, e.aCount());
        List<EngineChange> wall = new ArrayList<>();
        for (int y = 1; y <= 18; y++) {
            for (int z = 1; z <= 18; z++) {
                wall.add(EngineChange.barrier(10, y, z));
            }
        }
        SealEngine.BatchResult r = e.applyChanges(wall);
        assertEquals(324, r.removedA, "the wall plane was A and is removed from the group");
        assertEquals(0, r.addedA);
        assertEquals(1, r.splitAttempts);
        assertEquals(1, r.splits, "removing the plane splits the room into two groups");
        assertEquals(0, r.fallbackFloods, "the pre-split group was large -> advanced flood");
        assertEquals(1, r.floodRuns);
        assertEquals(5508, r.floodVisitedCells, "after a true split the whole surviving group was visited");
        assertTrue(r.floodBulkComponents > 0);
        assertEquals(0, r.floodComplexPages);
        assertEquals(2, r.groupsAfter);
        assertEquals(5508, r.aAfter);
        int[] sizes = e.groupIds().stream().mapToInt(e::sizeOf).sorted().toArray();
        assertArrayEquals(new int[]{2592, 2916}, sizes);
        // The walled pages are MULTI pages (left and right local comps separated by the wall).
        assertEquals("MULTI", e.pageTopologyStateOf(pageOf(0, 0, 0)));
        assertEquals(2, e.pageTopologyOf(pageOf(0, 0, 0)).compCount);
        assertOk(e);

        // Open a door at the wall centre: one new A cell connects both old groups -> 2 merges.
        SealEngine.BatchResult r2 = e.applyChanges(List.of(EngineChange.passable(10, 5, 5)));
        assertEquals(1, r2.addedA);
        assertEquals(0, r2.removedA);
        assertEquals(2, r2.merges, "the new cell bridges and absorbs both old groups");
        assertEquals(0, r2.floodRuns, "A+ union/merge is contact-scan only");
        assertEquals(0, r2.pagesRebuilt, "A+ never rebuilds page topology");
        assertEquals(1, r2.groupsAfter);
        assertEquals(5509, r2.aAfter);
        int g = e.groupIds().get(0);
        assertEquals(5509, e.sizeOf(g));
        assertFalse(e.isOpen(g), "all boundary cells are still barriers");
        assertOk(e);

        // Close the door again: A-1 truly splits the merged group back into the two halves.
        SealEngine.BatchResult r3 = e.applyChanges(List.of(EngineChange.barrier(10, 5, 5)));
        assertEquals(1, r3.removedA);
        assertEquals(1, r3.splits);
        assertEquals(1, r3.floodRuns);
        assertEquals(1, r3.twoWayShortCircuits, "single-cell door close uses the two-way closed-side short-circuit");
        assertEquals(0, r3.fallbackFloods);
        assertEquals(2592, r3.floodVisitedCells,
                "two-way short-circuit fully explores only the 2592-cell side; the 2916-cell remainder is implicit");
        assertEquals(2, r3.groupsAfter);
        assertEquals(5508, r3.aAfter);
        assertArrayEquals(new int[]{2592, 2916},
                e.groupIds().stream().mapToInt(e::sizeOf).sorted().toArray());
        assertOk(e);

        // Restore the whole wall plane in one opening batch (A+324): the old interior A cells stay
        // A (the outer shell is still beyond the wall), every wall cell becomes A, 2 merges.
        List<EngineChange> restore = new ArrayList<>();
        for (EngineChange c : wall) {
            restore.add(EngineChange.passable(c.x, c.y, c.z));
        }
        SealEngine.BatchResult r4 = e.applyChanges(restore);
        assertEquals(324, r4.addedA);
        assertEquals(0, r4.removedA, "opening an interior plane must not remove the surrounding A");
        assertEquals(2, r4.merges);
        assertEquals(0, r4.floodRuns, "bulk opening is candidate-scan only");
        assertEquals(0, r4.pagesRebuilt);
        assertEquals(1, r4.groupsAfter);
        assertEquals(5832, r4.aAfter);
        int g4 = e.groupIds().get(0);
        assertFalse(e.isOpen(g4), "restoring the wall seals the room again");
        assertOk(e);
    }

    @Test
    void multiCellShellOpeningCreatesExactShadowColumnsThenRepairs() {
        SealEngine e = roomEngine(20, 0);
        List<EngineChange> open = new ArrayList<>();
        List<EngineChange> close = new ArrayList<>();
        for (int x = 5; x <= 8; x++) {
            open.add(EngineChange.passable(x, 0, 5));
            close.add(EngineChange.barrier(x, 0, 5));
        }
        // Four adjacent top-face shell barriers opened in one batch: each creates an 18-cell
        // shadow column; all old A cells on the four rays lose closure, nothing becomes A.
        SealEngine.BatchResult r = e.applyChanges(open);
        assertEquals(72, r.removedA);
        assertEquals(0, r.addedA);
        assertEquals(0, r.splits);
        assertEquals(1, r.groupsAfter);
        assertEquals(1, r.floodRuns);
        assertEquals(0, r.fallbackFloods);
        assertEquals(5832 - 72, r.aAfter);
        assertTrue(e.isOpen(e.groupIds().get(0)));
        assertOk(e);

        // Restoring the four barriers in one A+ batch re-creates exactly the 72 shadow cells and
        // merges the new component back into the room; no flood and no page rebuild.
        SealEngine.BatchResult r2 = e.applyChanges(close);
        assertEquals(72, r2.addedA);
        assertEquals(0, r2.removedA);
        assertEquals(1, r2.merges);
        assertEquals(0, r2.floodRuns);
        assertEquals(0, r2.pagesRebuilt);
        assertEquals(1, r2.groupsAfter);
        assertEquals(5832, r2.aAfter);
        assertFalse(e.isOpen(e.groupIds().get(0)));
        assertOk(e);
    }

    @Test
    void complexPageDegradesToPerCellFloodAndIsolatesOtherGroups() {
        SealEngine e = new SealEngine(archiveStressMap());
        e.rebuildIndexFromMap();
        assertOk(e);
        assertEquals(11, e.groupIds().size());
        int gA = -1;
        for (int g : e.groupIds()) {
            if (e.sizeOf(g) == 5607) {
                gA = g;
            }
        }
        assertTrue(gA >= 0);
        int complexPage = pageOf(17, 17, 17);
        assertNull(e.pageTopologyOf(complexPage));

        // Delete two adjacent A cells of Room A inside the complex page (it also holds Room B's
        // big local component and 8 tiny singletons). Two removed cells from the same group use
        // the conservative multi-cell path (no fast negation), so the block-graph flood traverses
        // the page's local-component blocks and never merges other groups' local components.
        SealEngine.BatchResult r = e.applyChanges(List.of(
                EngineChange.barrier(17, 17, 17), EngineChange.barrier(18, 17, 17)));
        assertEquals(2, r.removedA);
        assertEquals(0, r.fastNegated, "multi-cell removal falls back to the full flood");
        assertEquals(0, r.fastNegationMisses, "miss counter is for single-cell removals only");
        assertEquals(0, r.splits);
        assertEquals(1, r.floodRuns);
        assertEquals(0, r.fallbackFloods);
        assertTrue(r.floodComplexPages >= 1, "complex page encountered and reported");
        assertTrue(r.pagesRebuilt >= 1);
        assertEquals("COMPLEX", e.pageTopologyStateOf(complexPage));
        assertNull(e.pageTopologyOf(complexPage).labels, "complex pages persist no labels");
        assertNull(e.pageTopologyOf(complexPage).cells, "complex pages persist no cell lists");
        assertEquals(11, r.groupsAfter);
        assertEquals(11472, r.aAfter);
        assertEquals(5605, e.sizeOf(gA));
        assertEquals(-1, e.groupOf(p(17, 17, 17)));
        assertEquals(-1, e.groupOf(p(18, 17, 17)));
        assertOk(e);
        for (int g : e.groupIds()) {
            assertFalse(e.isOpen(g), "all rooms remain sealed");
        }
    }

    @Test
    void tinyGroupsUseCellLevelFallbackForSplit() {
        // 3-long, 1-wide, 1-high corridor A = {(6,6,6),(7,6,6),(8,6,6)} inside a solid box.
        BinaryStarMap m = new BinaryStarMap();
        m.resetAllPassable();
        // 8^3 shell at base 5 (interior 6..11); fill the interior except a 3-cell corridor
        // at y=z=6, x=6..8.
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
        assertOk(e);
        assertEquals(3, e.aCount());
        assertEquals(1, e.groupIds().size());
        int g = e.groupIds().get(0);

        SealEngine.BatchResult r = e.applyChanges(List.of(EngineChange.barrier(7, 6, 6)));
        assertEquals(1, r.removedA);
        assertEquals(1, r.splitAttempts);
        assertEquals(1, r.splits);
        assertEquals(1, r.fallbackFloods, "tiny group (<4096 A) uses cell-level BFS, not page graph");
        assertEquals(0, r.floodBulkComponents);
        assertEquals(0, r.pagesRebuilt, "tiny groups never build page topology");
        assertEquals(2, r.groupsAfter);
        assertNull(e.pageTopologyOf(pageOf(6, 6, 6)));
        int[] sizes = e.groupIds().stream().mapToInt(e::sizeOf).sorted().toArray();
        assertArrayEquals(new int[]{1, 1}, sizes);
        assertOk(e);

        // Adding the middle cell back merges the two singleton groups via A-A contact.
        SealEngine.BatchResult r2 = e.applyChanges(List.of(EngineChange.passable(7, 6, 6)));
        assertEquals(1, r2.addedA);
        assertEquals(2, r2.merges);
        assertEquals(1, r2.groupsAfter);
        assertOk(e);
    }

    @Test
    void mixedBatchRemovalWallPlusNewRoomStaysExact() {
        SealEngine e = roomEngine(20, 0);
        List<EngineChange> batch = new ArrayList<>();
        for (int y = 1; y <= 18; y++) {
            for (int z = 1; z <= 18; z++) {
                batch.add(EngineChange.barrier(10, y, z));
            }
        }
        // Remove a shell cell: shadow column x=1..9 (stops at the new wall) loses A.
        batch.add(EngineChange.passable(0, 2, 2));
        // Create a new tiny room at (30,10,10) in the same batch (new A cell + new group).
        for (int d = 0; d < 6; d++) {
            long n = BinaryStarMap.offset(p(30, 10, 10), d);
            batch.add(EngineChange.barrier(BinaryStarMap.px(n), BinaryStarMap.py(n), BinaryStarMap.pz(n)));
        }
        SealEngine.BatchResult r = e.applyChanges(batch);
        assertEquals(333, r.removedA, "324 wall cells + 9 shadow cells in the left half");
        assertEquals(1, r.addedA, "the new tiny room's centre becomes A");
        assertEquals(1, r.splitAttempts);
        assertEquals(1, r.splits);
        assertEquals(0, r.fallbackFloods);
        assertEquals(3, r.groupsAfter);
        assertEquals(5500, r.aAfter);
        int[] sizes = e.groupIds().stream().mapToInt(e::sizeOf).sorted().toArray();
        assertArrayEquals(new int[]{1, 2592, 2907}, sizes);
        // Lazy verdicts must be exact: left room is OPEN (broken shell), right room and new tiny
        // room are SEALED (barrier-only boundaries / removed shell is in the left half).
        List<Integer> open = new ArrayList<>();
        List<Integer> sealed = new ArrayList<>();
        for (int g : e.groupIds()) {
            if (e.isOpen(g)) open.add(e.sizeOf(g)); else sealed.add(e.sizeOf(g));
        }
        assertEquals(List.of(2907), open);
        assertEquals(2, sealed.size());
        assertTrue(sealed.contains(2592));
        assertTrue(sealed.contains(1));
        assertOk(e);
    }

    @Test
    void openClosedVerdictsAreLazyAndSealedCacheSurvivesBarrierPlacement() {
        SealEngine e = roomEngine(20, 0);
        int g = e.groupIds().get(0);
        assertFalse(e.isOpen(g));
        assertTrue(e.verdictCached(g), "baseline seeds the sealed verdict");
        // Interior barrier placement on a 5832-cell group: the 26-neighbour witness proves the
        // removal is not a cut vertex, so even the split flood is skipped; no B scan, sealed
        // verdict stays valid.
        SealEngine.BatchResult r = e.applyChanges(List.of(EngineChange.barrier(5, 5, 5)));
        assertEquals(1, r.removedA);
        assertEquals(1, r.fastNegated, "single interior A- is fast-negated");
        assertEquals(0, r.floodRuns, "fast negation needs no flood at all");
        assertEquals(0, r.floodBulkComponents);
        assertEquals(0, r.pagesRebuilt);
        assertEquals(0, r.splits);
        assertEquals(1, r.groupsAfter);
        assertEquals(5831, e.aCount());
        assertTrue(e.verdictCached(g), "all-barrier placement cannot open a previously SEALED group");
        assertFalse(e.isOpen(g));
        assertOk(e);

        // Open one shell cell -> OPEN lazily.
        r = e.applyChanges(List.of(EngineChange.passable(0, 4, 4)));
        assertEquals(1, r.groupsAfter);
        assertEquals(5831 - 18, e.aCount());
        g = e.groupIds().get(0);
        assertTrue(e.isOpen(g));
        assertTrue(e.verdictCached(g));
        // Put the shell cell back -> SEALED again (verdict had to be recomputed).
        r = e.applyChanges(List.of(EngineChange.barrier(0, 4, 4)));
        assertEquals(5831, e.aCount());
        g = e.groupIds().get(0);
        assertFalse(e.isOpen(g));
        assertTrue(e.verdictCached(g));
        assertOk(e);
    }

    @Test
    void deferredTopologySettleRebuildsDirtyPages() {
        SealEngine e = roomEngine(20, 0);
        assertFalse(e.hasDirtyTopology());
        assertEquals(0, e.dirtyTopologyPages());
        // Break a shell cell, flood rebuilds the dirty pages it visits.
        e.applyChanges(List.of(EngineChange.passable(0, 5, 5)));
        assertOk(e);
        assertFalse(e.hasDirtyTopology());
        // A+ on a clean page invalidates topology; no rebuild happens during apply.
        e.applyChanges(List.of(EngineChange.barrier(0, 5, 5))); // close the hole again -> plus
        // At this point topology pages were invalidated by new A cells in the hole column.
        assertTrue(e.hasDirtyTopology(), "A+ only marks dirty pages");
        int dirty = e.dirtyTopologyPages();
        assertTrue(dirty >= 1);
        long buildsBefore = e.topologyBuilds();
        int rebuilt = e.settleTopology();
        assertTrue(rebuilt >= 1);
        assertEquals(buildsBefore + rebuilt, e.topologyBuilds());
        assertFalse(e.hasDirtyTopology());
        assertOk(e);
    }

    @Test
    void randomEditsInsideLargeRoomMatchOracle() {
        Random rnd = new Random(0x11F100DL);
        for (int trial = 0; trial < 4; trial++) {
            SealEngine e = roomEngine(20, 0);
            assertOk(e);
            for (int step = 0; step < 35; step++) {
                int x = rnd.nextInt(20);
                int y = rnd.nextInt(20);
                int z = rnd.nextInt(20);
                boolean barrier = rnd.nextBoolean();
                try {
                    e.applyChanges(List.of(barrier ? EngineChange.barrier(x, y, z) : EngineChange.passable(x, y, z)));
                    assertOk(e);
                } catch (Throwable t) {
                    throw new AssertionError("trial=" + trial + " step=" + step + " toggle=" + barrier
                            + " at " + x + "," + y + "," + z + ": " + t, t);
                }
            }
        }
    }

    @Test
    void randomMixedBatchesInsideLargeRoomMatchOracle() {
        Random rnd = new Random(0x11F1B47EL);
        for (int trial = 0; trial < 3; trial++) {
            SealEngine e = roomEngine(20, 0);
            assertOk(e);
            for (int step = 0; step < 25; step++) {
                int k = 1 + rnd.nextInt(5);
                List<EngineChange> batch = new ArrayList<>();
                for (int j = 0; j < k; j++) {
                    int x = rnd.nextInt(20);
                    int y = rnd.nextInt(20);
                    int z = rnd.nextInt(20);
                    batch.add(rnd.nextBoolean() ? EngineChange.barrier(x, y, z) : EngineChange.passable(x, y, z));
                }
                try {
                    e.applyChanges(batch);
                    assertOk(e);
                } catch (Throwable t) {
                    throw new AssertionError("trial=" + trial + " step=" + step + " batch=" + batch.size() + ": " + t, t);
                }
            }
        }
    }

    @Test
    void randomEditsOnStressShapeWithAllPageStatesMatchOracle() {
        Random rnd = new Random(0xA11CE5L);
        SealEngine e = new SealEngine(archiveStressMap());
        e.rebuildIndexFromMap();
        assertOk(e);
        for (int step = 0; step < 30; step++) {
            // Toggle cells inside Room A, Room B, Room C or the open air around them.
            int base = switch (rnd.nextInt(3)) {
                case 0 -> 0;
                case 1 -> 24;
                default -> 48;
            };
            int side = base == 48 ? 5 : 20;
            int x = base + rnd.nextInt(side);
            int y = base + rnd.nextInt(side);
            int z = base + rnd.nextInt(side);
            boolean barrier = rnd.nextBoolean();
            try {
                e.applyChanges(List.of(barrier ? EngineChange.barrier(x, y, z) : EngineChange.passable(x, y, z)));
                assertOk(e);
            } catch (Throwable t) {
                throw new AssertionError("step=" + step + " toggle=" + barrier + " at " + x + "," + y + "," + z + ": " + t, t);
            }
        }
    }

    @Test
    void large200CubeRootShadowDeletionIsFastAndExact() {
        int side = 200;
        long t0 = System.nanoTime();
        BinaryStarMap map = roomMap(side, 0);
        SealEngine e = new SealEngine(map);
        e.rebuildIndexFromMap();
        long buildNanos = System.nanoTime() - t0;
        long air = (long) (side - 2) * (side - 2) * (side - 2);
        assertEquals(air, e.aCount(), "200^3 room interior A count");
        assertEquals(1, e.groupIds().size());
        int g = e.groupIds().get(0);
        assertFalse(e.isOpen(g), "initial verdict (cached from baseline) is sealed");
        e.isOpen(g);

        // Break the face-centre shell barrier: 198-cell shadow column across 13 pages.
        long t1 = System.nanoTime();
        SealEngine.BatchResult r = e.applyChanges(List.of(EngineChange.passable(0, 100, 100)));
        long breakNanos = System.nanoTime() - t1;
        long expectedA = air - (side - 2);
        assertEquals(198, r.removedA);
        assertEquals(0, r.addedA);
        assertEquals(0, r.splits, "the room stays one group (false split / shadow deletion)");
        assertEquals(1, r.groupsAfter);
        assertEquals(expectedA, r.aAfter);
        assertEquals(expectedA, e.aCount());
        assertEquals(0, r.fallbackFloods);
        assertEquals(1, r.floodRuns);
        assertEquals(0, r.fastNegated, "198-cell shadow removal is not a single-cell placement");
        assertEquals(0, r.fastNegationMisses);
        assertEquals(13, r.pagesRebuilt, "13 dirty pages along the 198-cell shadow column");
        assertTrue(r.floodVisitedCells < 100_000,
                "advanced flood must not visit the whole 7.7M-cell group; visited=" + r.floodVisitedCells);
        assertTrue(r.floodBulkComponents >= 1);
        assertEquals(1, e.groupIds().size());
        assertTrue(e.isOpen(g), "broken shell opens the room");
        long tv = System.nanoTime();
        SealEngine.Verification v = e.verify();
        long verifyNanos = System.nanoTime() - tv;
        assertTrue(v.ok, () -> "verify failed after 200^3 break: " + v);
        // verify() proves each group is connected, disjoint (no cross-group A-A edges) and covers
        // all A cells, which uniquely determines the 6-connected component partition. The BFS
        // oracle equality is exercised exhaustively on smaller shapes in the other tests.

        // Repair: 198 shadow cells re-created; new component merges into the huge old group.
        long t2 = System.nanoTime();
        SealEngine.BatchResult r2 = e.applyChanges(List.of(EngineChange.barrier(0, 100, 100)));
        long repairNanos = System.nanoTime() - t2;
        assertEquals(198, r2.addedA);
        assertEquals(1, r2.merges);
        assertEquals(0, r2.floodRuns);
        assertEquals(0, r2.pagesRebuilt);
        assertEquals(air, e.aCount());
        assertEquals(1, e.groupIds().size());
        assertFalse(e.isOpen(e.groupIds().get(0)));
        assertTrue(e.verify().ok);

        System.out.printf(java.util.Locale.ROOT,
                "[perf 200^3] baseline build=%.1f ms, break(shadow 198)=%.3f ms (flood visited=%d cells, pages=%d, bulk=%d, rebuilt=%d), repair=%.3f ms, verifyMs=%.1f, stats=%s%n",
                buildNanos / 1e6, breakNanos / 1e6, r.floodVisitedCells, r.floodVisitedPages,
                r.floodBulkComponents, r.pagesRebuilt, repairNanos / 1e6,
                verifyNanos / 1e6, e.statsLine());
        assertTrue(breakNanos < 100_000_000L, "200^3 shadow deletion should be well below the old 136-167 ms tree reconnect: "
                + (breakNanos / 1e6) + " ms");
    }
}
