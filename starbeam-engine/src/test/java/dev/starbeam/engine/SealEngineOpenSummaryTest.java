package dev.starbeam.engine;

import dev.starbeam.engine.SealEngine.BatchResult;
import dev.starbeam.engine.SealEngine.EngineChange;
import org.junit.jupiter.api.Test;

import java.lang.reflect.Field;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.HashSet;
import java.util.List;
import java.util.Random;
import java.util.Set;

import static dev.starbeam.engine.EngineTestSupport.*;
import static org.junit.jupiter.api.Assertions.*;

/**
 * Regression tests for the per-block c(p) summary ({@code blockOpenKnown}/{@code blockUnknown})
 * used by {@link SealEngine#isOpen(int)}, and for the A+ fast-break / all-barrier SEALED-preserve
 * shortcuts.
 *
 * <p>Every live group is checked against the independent oracle
 * {@code boundaryOf(g).passable > 0}, never against the summary itself. The block summary is
 * additionally cross-checked against the physical c(p) cache so that a stale counter is caught
 * directly (this is the mechanism that lets {@code isOpen} skip blocks).</p>
 */
class SealEngineOpenSummaryTest {

    // ------------------------------------------------------------------
    // shared helpers
    // ------------------------------------------------------------------

    /** Same compact page index as {@code AIndex.pageOf}; x fastest, then z, then y. */
    private static int pageOf(SealEngine e, int x, int y, int z) {
        return (((y >> 4) * e.map().pagesZ() + (z >> 4)) * e.map().pagesX()) + (x >> 4);
    }

    private static Object privateField(Object target, String name) {
        try {
            Field f = target.getClass().getDeclaredField(name);
            f.setAccessible(true);
            return f.get(target);
        } catch (ReflectiveOperationException ex) {
            throw new AssertionError("cannot read SealEngine." + name, ex);
        }
    }

    /** Sum of blockUnknown over all live blocks. */
    private static int totalBlockUnknown(SealEngine e) {
        int[] unknown = (int[]) privateField(e, "blockUnknown");
        LongList[] blockCells = (LongList[]) privateField(e, "blockCells");
        int blockNextId = (Integer) privateField(e, "blockNextId");
        int total = 0;
        for (int b = 0; b < blockNextId; b++) {
            if (blockCells[b] != null) {
                total += unknown[b];
            }
        }
        return total;
    }

    /**
     * Directly validates the block summary against the c(p) cache:
     * <ul>
     *   <li>dense page block: openKnown = #cells with cached c &gt; 0, unknown = #cells with cached c &lt; 0;</li>
     *   <li>sparse page block: openKnown = 0 and unknown = block size (sparse cells have no cache and
     *       are always counted unknown by the current implementation).</li>
     * </ul>
     * This is intentionally stricter than the public oracle; it is the invariant that makes the
     * block-skipping fast paths sound.
     */
    private static void assertBlockSummaryMatchesCaches(SealEngine e, String ctx) {
        AIndex a = (AIndex) privateField(e, "a");
        LongList[] blockCells = (LongList[]) privateField(e, "blockCells");
        int[] blockPage = (int[]) privateField(e, "blockPage");
        int[] blockOpenKnown = (int[]) privateField(e, "blockOpenKnown");
        int[] blockUnknown = (int[]) privateField(e, "blockUnknown");
        int blockNextId = (Integer) privateField(e, "blockNextId");
        for (int b = 0; b < blockNextId; b++) {
            LongList m = blockCells[b];
            if (m == null) {
                assertEquals(0, blockOpenKnown[b], ctx + ": free block " + b + " blockOpenKnown");
                assertEquals(0, blockUnknown[b], ctx + ": free block " + b + " blockUnknown");
                continue;
            }
            int page = blockPage[b];
            int n = m.size();
            int knownPositive = 0;
            int unknown = 0;
            if (page >= 0 && a.hasContribCache(page)) {
                long[] raw = m.raw();
                for (int i = 0; i < n; i++) {
                    int c = a.getContrib(raw[i]);
                    if (c < 0) {
                        unknown++;
                    } else if (c > 0) {
                        knownPositive++;
                    }
                }
            } else {
                unknown = n;
            }
            assertEquals(knownPositive, blockOpenKnown[b],
                    ctx + ": blockOpenKnown[" + b + "] page=" + page + " size=" + n);
            assertEquals(unknown, blockUnknown[b],
                    ctx + ": blockUnknown[" + b + "] page=" + page + " size=" + n);
        }
    }

    /**
     * Checks every live group's lazy isOpen result against the independent boundary oracle, checks
     * that the verdict becomes cached, and checks the second call agrees.
     */
    private static void assertIsOpenMatchesOracle(SealEngine e, String ctx) {
        for (int g : e.groupIds()) {
            boolean oracle = e.boundaryOf(g).passable > 0;
            boolean first = e.isOpen(g);
            assertEquals(oracle, first, ctx + ": isOpen(g=" + g + ")");
            assertTrue(e.verdictCached(g), ctx + ": isOpen must cache verdict for g=" + g);
            assertEquals(first, e.isOpen(g), ctx + ": second cached isOpen(g=" + g + ")");
        }
    }

    /**
     * Structural verify + BFS partition oracle + block-summary/cache agreement + per-group oracle.
     * Returns {unknownBeforeQueries, unknownAfterQueries} so callers can prove that lazy unknown
     * counters were actually resolved by isOpen.
     */
    private static int[] assertStateAndOracle(SealEngine e, String ctx) {
        int before = totalBlockUnknown(e);
        assertOk(e); // verify() + oraclePartition/currentPartition
        assertBlockSummaryMatchesCaches(e, ctx + " (before isOpen)");
        assertIsOpenMatchesOracle(e, ctx);
        assertBlockSummaryMatchesCaches(e, ctx + " (after isOpen)");
        int after = totalBlockUnknown(e);
        assertTrue(after <= before, ctx + ": isOpen must not increase unknown counters: " + before + " -> " + after);
        return new int[]{before, after};
    }

    /** Builds an engine from a compact map and runs the baseline rebuild. */
    private static SealEngine engineOf(BinaryStarMap map) {
        SealEngine e = new SealEngine(map);
        e.rebuildIndexFromMap();
        return e;
    }

    // ------------------------------------------------------------------
    // 1. mixed-owner page: a page-level total cannot answer a group verdict
    // ------------------------------------------------------------------

    @Test
    void mixedOwnerPage_keepsSealedAndOpenGroupsExact() {
        // All coordinates are in page 0 (0..15)^3. Two local components, two owners:
        //   s = (2,2,2): walled pocket of six barrier neighbours -> sealed group, c=0.
        //   q = (8,8,8): barrier neighbour on five faces plus a barrier behind (9,8,8), with
        //                (9,8,8) passable non-A -> q has c=1, its group is OPEN.
        // A group-agnostic page total is positive because of q; s must still be SEALED.
        int[][] barriers = {
                {1, 2, 2}, {3, 2, 2}, {2, 1, 2}, {2, 3, 2}, {2, 2, 1}, {2, 2, 3},
                {7, 8, 8}, {8, 7, 8}, {8, 9, 8}, {8, 8, 7}, {8, 8, 9}, {10, 8, 8}
        };
        SealEngine e = engineOf(mapWithBarriers(barriers));
        assertEquals(2, e.groupIds().size(), "geometry must yield exactly two groups");
        int gSealed = e.groupOf(p(2, 2, 2));
        int gOpen = e.groupOf(p(8, 8, 8));
        assertTrue(gSealed >= 0 && gOpen >= 0, "both pocket cells must be A");
        assertNotEquals(gSealed, gOpen);
        assertEquals(1, e.sizeOf(gSealed));
        assertEquals(1, e.sizeOf(gOpen));
        assertTrue(e.isA(2, 2, 2));
        assertTrue(e.isA(8, 8, 8));
        assertFalse(e.isA(9, 8, 8), "(9,8,8) is passable non-A: q's open boundary cell");
        assertEquals(0, pageOf(e, 2, 2, 2), "sealed group must be in page 0");
        assertEquals(pageOf(e, 2, 2, 2), pageOf(e, 8, 8, 8),
                "both groups must share the same 16^3 page for this counterexample");

        assertStateAndOracle(e, "mixed-owner page initial");
        assertFalse(e.isOpen(gSealed), "sealed group on a page whose total is positive must stay SEALED");
        assertTrue(e.isOpen(gOpen));
        assertEquals(0, e.boundaryOf(gSealed).passable);
        assertTrue(e.boundaryOf(gOpen).passable > 0);

        // Close the open group by turning its only passable boundary cell into a barrier.
        BatchResult close = e.applyChanges(List.of(EngineChange.barrier(9, 8, 8)));
        assertEquals(0, close.fastBreakSealed, "barrier placement is not an A+ fast-break");
        assertStateAndOracle(e, "open group closed; page total is now zero");
        assertTrue(e.isA(8, 8, 8), "closing the boundary cell must not remove q");
        assertFalse(e.isA(9, 8, 8));
        assertEquals(gOpen, e.groupOf(p(8, 8, 8)));
        assertFalse(e.isOpen(gOpen), "q now has c=0 and must be SEALED");
        assertEquals(0, e.boundaryOf(gOpen).passable);

        // Re-open it: q's cached zero/unknown contribution must resolve to c=1 lazily.
        BatchResult reopen = e.applyChanges(List.of(EngineChange.passable(9, 8, 8)));
        assertStateAndOracle(e, "open group reopened; c(q) must resolve lazily");
        assertEquals(gOpen, e.groupOf(p(8, 8, 8)));
        assertTrue(e.isOpen(gOpen));
        assertEquals(1, e.boundaryOf(gOpen).passable, "q's only passable boundary cell is (9,8,8)");
        assertFalse(e.isOpen(gSealed), "opening the other group on the same page must not affect s");

        // Open the sealed pocket without removing s: make (3,2,2) passable and put a barrier
        // behind it at (4,2,2) so s still has a barrier in +X and remains star-closed.
        BatchResult openPocket = e.applyChanges(List.of(
                EngineChange.passable(3, 2, 2), EngineChange.barrier(4, 2, 2)));
        assertStateAndOracle(e, "previously sealed pocket opened");
        assertEquals(2, e.groupIds().size(), "no new groups expected from the pocket edit");
        assertEquals(gSealed, e.groupOf(p(2, 2, 2)));
        assertTrue(e.isA(2, 2, 2), "s must stay A: (4,2,2) is the barrier behind the new air cell");
        assertTrue(e.isOpen(gSealed), "s now sees passable (3,2,2)");
        assertEquals(1, e.boundaryOf(gSealed).passable);
        assertTrue(e.isOpen(gOpen));

        // Put the pocket back: (3,2,2) barrier, (4,2,2) passable -> s sealed again, gOpen open.
        BatchResult closePocket = e.applyChanges(List.of(
                EngineChange.barrier(3, 2, 2), EngineChange.passable(4, 2, 2)));
        assertStateAndOracle(e, "pocket closed again while the other group stays open");
        assertEquals(2, e.groupIds().size());
        assertEquals(gSealed, e.groupOf(p(2, 2, 2)));
        assertFalse(e.isOpen(gSealed), "s must be SEALED again; the page total is still positive via gOpen");
        assertEquals(0, e.boundaryOf(gSealed).passable);
        assertTrue(e.isOpen(gOpen));
    }

    // ------------------------------------------------------------------
    // 2. random edits on a medium box, including page-boundary planes
    // ------------------------------------------------------------------

    @Test
    void randomEditsOnMediumBox_matchOracleForEveryGroupAndPageBoundaries() {
        Random rnd = new Random(0x0B0C0FFEEL);
        SealEngine e = roomEngine(24, 4); // interior 5..26; spans 16^3 pages 0 and 1 in all axes
        assertEquals(0, pageOf(e, 8, 8, 8));
        assertNotEquals(0, pageOf(e, 24, 24, 24), "room must also touch the next page in x/y/z");
        assertNotEquals(pageOf(e, 15, 8, 8), pageOf(e, 16, 8, 8),
                "x=15/16 must straddle a page boundary");
        int initialGroups = e.groupIds().size();
        assertEquals(1, initialGroups);

        assertStateAndOracle(e, "medium box initial");
        int openSeen = 0;
        int sealedSeen = 0;
        int pageBoundaryEdits = 0;
        int lazyResolvedSteps = 0;
        for (int g : e.groupIds()) {
            if (e.isOpen(g)) {
                openSeen++;
            } else {
                sealedSeen++;
            }
        }

        // First open the sealed room so the walk starts in a non-trivial OPEN state.
        e.applyChanges(List.of(EngineChange.passable(4, 16, 16)));
        int[] r0 = assertStateAndOracle(e, "after initial shadow break");
        if (r0[1] < r0[0]) {
            lazyResolvedSteps++;
        }

        for (int step = 0; step < 110; step++) {
            int x, y, z;
            int mode = rnd.nextInt(10);
            if (mode < 3) {
                // A coordinate on the page boundary plane x/y/z = 15 or 16.
                int axis = rnd.nextInt(3);
                int pageCoord = rnd.nextBoolean() ? 15 : 16;
                x = 4 + rnd.nextInt(24);
                y = 4 + rnd.nextInt(24);
                z = 4 + rnd.nextInt(24);
                if (axis == 0) {
                    x = pageCoord;
                } else if (axis == 1) {
                    y = pageCoord;
                } else {
                    z = pageCoord;
                }
                pageBoundaryEdits++;
            } else if (mode < 6) {
                // Interior of the room.
                x = 5 + rnd.nextInt(22);
                y = 5 + rnd.nextInt(22);
                z = 5 + rnd.nextInt(22);
            } else if (mode < 8) {
                // Just inside/outside the shell; includes page-edge and page-corner cells.
                x = 3 + rnd.nextInt(26);
                y = 3 + rnd.nextInt(26);
                z = 3 + rnd.nextInt(26);
            } else {
                // A shell face (may open the room or build a wall segment).
                x = 4 + rnd.nextInt(24);
                y = 4 + rnd.nextInt(24);
                z = 4 + rnd.nextInt(24);
                switch (rnd.nextInt(6)) {
                    case 0 -> x = 4;
                    case 1 -> x = 27;
                    case 2 -> y = 4;
                    case 3 -> y = 27;
                    case 4 -> z = 4;
                    default -> z = 27;
                }
            }
            boolean barrier = !e.map().isBarrier(x, y, z); // always an actual toggle
            List<EngineChange> batch = List.of(barrier
                    ? EngineChange.barrier(x, y, z) : EngineChange.passable(x, y, z));
            String ctx = "medium step=" + step + " toggle=" + (barrier ? "barrier" : "passable")
                    + " at " + x + "," + y + "," + z;
            BatchResult r;
            int[] unknownPair;
            try {
                r = e.applyChanges(batch);
                unknownPair = assertStateAndOracle(e, ctx);
            } catch (Throwable t) {
                throw new AssertionError(ctx + ": " + t, t);
            }
            if (unknownPair[1] < unknownPair[0]) {
                lazyResolvedSteps++;
            }
            for (int g : e.groupIds()) {
                if (e.isOpen(g)) {
                    openSeen++;
                } else {
                    sealedSeen++;
                }
            }
            assertTrue(r.changes >= 1);
        }

        assertTrue(pageBoundaryEdits >= 20, "the walk must exercise toggles on page-boundary planes");
        assertTrue(openSeen > 0, "the walk must observe OPEN groups");
        assertTrue(sealedSeen > 0, "the walk must observe SEALED groups");
        assertTrue(lazyResolvedSteps > 0,
                "some invalidations must leave unknown counters that isOpen resolves lazily");
        assertStateAndOracle(e, "medium box final");
    }

    // ------------------------------------------------------------------
    // 3. interior barrier removal from a sealed room -> A+ fast-break
    // ------------------------------------------------------------------

    @Test
    void interiorBarrierRemovalFromSealedRoom_postsFastBreakSealedCache() {
        SealEngine e = roomEngine(24, 0); // interior 1..22, one sealed group of 10648 A cells
        int g0 = e.groupIds().get(0);
        long a0 = e.aCount();
        assertEquals(22L * 22 * 22, a0);
        assertFalse(e.isOpen(g0), "room starts SEALED");
        assertTrue(e.verdictCached(g0));

        // Place a single interior barrier: all six neighbours remain A, the room stays sealed.
        BatchResult place = e.applyChanges(List.of(EngineChange.barrier(12, 12, 12)));
        assertEquals(1, place.removedA, "placing the center barrier removes exactly the center A cell");
        assertEquals(0, place.addedA);
        assertEquals(a0 - 1, e.aCount());
        assertFalse(e.isOpen(g0), "room is still SEALED with the barrier hole");
        assertTrue(e.verdictCached(g0), "placement keeps the SEALED cache valid");
        assertEquals(g0, e.groupOf(p(11, 12, 12)));
        assertEquals(g0, e.groupOf(p(13, 12, 12)));

        // Break it again. All six neighbours are A of the same valid-SEALED group: the A+
        // fast-break condition holds, plus={center}, minus empty.
        BatchResult br = e.applyChanges(List.of(EngineChange.passable(12, 12, 12)));
        assertEquals(1, br.fastBreakSealed, "interior barrier removal must hit fastBreakSealed");
        assertEquals(1, br.addedA);
        assertEquals(0, br.removedA);
        assertFalse(br.fallbackUsed, "fast-break must not fall back to rebuild");
        int g = e.groupOf(p(12, 12, 12));
        assertEquals(g0, g, "the center rejoins the original room group");
        assertEquals(a0, e.aCount());
        assertTrue(e.verdictCached(g), "fastBreak must post a valid SEALED verdict cache");
        assertFalse(e.isOpen(g), "fast-break must be SEALED, not OPEN");
        assertEquals(0, e.boundaryOf(g).passable, "oracle: merged group boundary has no passable cell");
        assertStateAndOracle(e, "after interior fast-break");
    }

    // ------------------------------------------------------------------
    // 4. removal adjacent to open air / passable non-A -> no fast-break, oracle OPEN
    // ------------------------------------------------------------------

    @Test
    void removalAdjacentToOpenAir_rejectsFastBreakAndMatchesOracleOpen() {
        SealEngine e = roomEngine(24, 4); // interior 5..26; (4,16,16) is on the -X shell
        int g0 = e.groupIds().get(0);
        long a0 = e.aCount();
        assertFalse(e.isOpen(g0));
        assertTrue(e.map().isBarrier(4, 16, 16));
        assertTrue(e.map().isPassable(3, 16, 16), "(3,16,16) is in-domain open air outside the room");
        assertFalse(e.isA(3, 16, 16), "open air outside the room must not be A");

        BatchResult br = e.applyChanges(List.of(EngineChange.passable(4, 16, 16)));
        assertEquals(0, br.fastBreakSealed,
                "a passable non-A neighbour must make preservesSealedOnBreak reject the fast-break");
        assertEquals(0, br.addedA, "the toggled shell cell cannot be star-closed toward open air");
        assertTrue(br.removedA > 0, "the shadow column behind the hole loses star-closure");
        assertEquals(a0 - br.removedA, e.aCount());
        assertFalse(e.isA(4, 16, 16), "the broken shell cell itself is not A");

        // The surviving room is now OPEN: the hole exposes its shadow cells as passable boundary.
        int g = e.groupOf(p(6, 17, 16));
        assertTrue(g >= 0, "room interior beside the shadow line must remain A");
        assertTrue(e.isOpen(g), "the opened room must be OPEN");
        assertTrue(e.boundaryOf(g).passable > 0, "oracle: the opened room boundary has passable cells");
        boolean anyOracleOpen = false;
        for (int gx : e.groupIds()) {
            if (e.isOpen(gx)) {
                anyOracleOpen = true;
            }
        }
        assertTrue(anyOracleOpen, "at least one live group must be OPEN after opening the room");
        assertStateAndOracle(e, "after removal adjacent to open air");
    }

    // ------------------------------------------------------------------
    // 5. two sealed groups bridged by a single barrier removal -> fastBreak + SEALED merge
    // ------------------------------------------------------------------

    @Test
    void twoSealedGroupsBridgedBySingleBarrierRemoval_mergesAndStaysSealed() {
        // Box x=0..18, y=0..9, z=0..9: perimeter is barrier, internal wall at x=9.
        // Interiors: R1 = x 1..8 (512 cells), R2 = x 10..17 (512 cells). Both sealed.
        // v=(9,4,4) has R1's (8,4,4) and R2's (10,4,4) as A neighbours and four barriers;
        // removing the barrier makes v A and bridges the two groups.
        List<int[]> bs = new ArrayList<>();
        for (int x = 0; x <= 18; x++) {
            for (int y = 0; y <= 9; y++) {
                for (int z = 0; z <= 9; z++) {
                    boolean shell = x == 0 || x == 18 || y == 0 || y == 9 || z == 0 || z == 9;
                    if (shell || x == 9) {
                        bs.add(new int[]{x, y, z});
                    }
                }
            }
        }
        SealEngine e = engineOf(mapWithBarriers(bs.toArray(new int[0][])));
        assertEquals(2, e.groupIds().size(), "two rooms separated by the central wall");
        assertEquals(512, e.sizeOf(e.groupOf(p(4, 4, 4))));
        assertEquals(512, e.sizeOf(e.groupOf(p(12, 4, 4))));
        assertFalse(e.isOpen(e.groupOf(p(4, 4, 4))));
        assertStateAndOracle(e, "two sealed rooms initial");
        assertTrue(e.groupIds().stream().noneMatch(e::isOpen), "both rooms must start SEALED");

        BatchResult br = e.applyChanges(List.of(EngineChange.passable(9, 4, 4)));
        assertTrue(br.fastBreakSealed >= 1,
                "single barrier removal bridged by two valid-SEALED groups must hit fastBreakSealed");
        assertEquals(1, br.addedA, "only the removed wall cell becomes A");
        assertEquals(0, br.removedA, "no existing A cell loses closure");
        assertEquals(1, e.activeGroups(), "the new A cell must merge the two rooms into one group");
        assertEquals(1025, e.aCount());
        int g = e.groupOf(p(9, 4, 4));
        assertTrue(g >= 0);
        assertTrue(e.verdictCached(g), "fastBreak must leave the merged group's SEALED cache valid");
        assertFalse(e.isOpen(g), "bridging two sealed rooms must stay SEALED");
        assertEquals(0, e.boundaryOf(g).passable, "oracle: merged boundary has no passable cell");
        assertStateAndOracle(e, "after bridging door");
    }

    // ------------------------------------------------------------------
    // 6. all-barrier wall build: the final split inherits the SEALED cache
    // ------------------------------------------------------------------

    @Test
    void allBarrierWallBuildFinalSplit_childrenInheritSealedCache() {
        // 32^3 room, interior 1..30; build the x=16 wall row by row (y outer, z inner).
        int side = 32;
        int c = 16;
        int inner = side - 2;
        SealEngine e = engineOf(roomMap(side, 0));
        long a0 = (long) inner * inner * inner;
        assertEquals(a0, e.aCount());
        assertEquals(1, e.groupIds().size());
        int g0 = e.groupIds().get(0);
        assertFalse(e.isOpen(g0));
        assertTrue(e.verdictCached(g0), "baseline rebuild must seed the SEALED cache");

        BatchResult last = null;
        for (int y = 1; y <= inner; y++) {
            for (int z = 1; z <= inner; z++) {
                boolean closing = (y == inner && z == inner);
                BatchResult r = e.applyChanges(List.of(EngineChange.barrier(c, y, z)));
                assertEquals(1, r.removedA, "placement at " + y + "," + z);
                assertEquals(0, r.addedA);
                if (closing) {
                    assertEquals(1, r.splits, "the final closure cell must split the room into two");
                } else {
                    assertEquals(0, r.splits, "no earlier wall cell may split; at " + y + "," + z);
                    // All-barrier placements must preserve the existing valid SEALED cache without
                    // any isOpen call between steps (that is exactly the sealed-preserve shortcut).
                    List<Integer> gs = e.groupIds();
                    assertEquals(1, gs.size());
                    assertTrue(e.verdictCached(gs.get(0)),
                            "all-barrier placement must keep SEALED cache valid at " + y + "," + z);
                    assertFalse(e.isOpen(gs.get(0)),
                            "sealed room must remain SEALED at " + y + "," + z);
                }
                if ((y & 7) == 0 && z == inner) {
                    assertOk(e);
                }
                last = r;
            }
        }
        assertNotNull(last);
        assertEquals(1, last.splits);
        assertEquals(2, e.activeGroups(), "final wall split must produce exactly two groups");
        int[] sizes = e.groupIds().stream().mapToInt(e::sizeOf).sorted().toArray();
        assertArrayEquals(new int[]{14 * inner * inner, 15 * inner * inner}, sizes);
        assertEquals((long) inner * inner * inner - (long) inner * inner, e.aCount());

        // Both children must have inherited a valid SEALED cache from the all-barrier split.
        for (int g : e.groupIds()) {
            assertTrue(e.verdictCached(g),
                    "all-barrier split must inherit the SEALED cache for child g=" + g);
            assertFalse(e.isOpen(g), "both children of a sealed room must be SEALED");
            assertEquals(0, e.boundaryOf(g).passable, "oracle: child boundary has no passable cell");
        }
        assertStateAndOracle(e, "after final all-barrier wall split");
    }

    // ------------------------------------------------------------------
    // 7. shadow break/repair + random A+/A- invalidations / lazy unknown resolution
    // ------------------------------------------------------------------

    @Test
    void shadowBreakAndRepair_matchesOracleAndSummariesEveryStep() {
        SealEngine e = roomEngine(24, 4);
        int g0 = e.groupIds().get(0);
        long a0 = e.aCount();
        assertFalse(e.isOpen(g0));
        assertTrue(e.verdictCached(g0));

        for (int cycle = 0; cycle < 3; cycle++) {
            String tag = "shadow cycle " + cycle;
            BatchResult brk = e.applyChanges(List.of(EngineChange.passable(4, 16, 16)));
            assertEquals(0, brk.fastBreakSealed, tag + ": hole opens to passable non-A neighbour");
            assertTrue(brk.removedA > 0, tag + ": breaking the shell removes its shadow column");
            assertEquals(0, brk.addedA, tag + ": the hole cell itself is not A");
            assertEquals(a0 - brk.removedA, e.aCount(), tag + ": break A count");
            int[] u1 = assertStateAndOracle(e, tag + " after break");
            assertTrue(e.isOpen(e.groupOf(p(6, 17, 16))), tag + ": opened room must be OPEN");
            boolean anyOpen = false;
            for (int g : e.groupIds()) {
                if (e.isOpen(g)) {
                    anyOpen = true;
                }
            }
            assertTrue(anyOpen, tag + ": at least one group OPEN after break");

            BatchResult rep = e.applyChanges(List.of(EngineChange.barrier(4, 16, 16)));
            assertTrue(rep.addedA > 0, tag + ": repairing the shell restores the shadow column to A");
            assertEquals(0, rep.removedA, tag + ": repair must not remove existing A");
            assertEquals(a0, e.aCount(), tag + ": repair must restore the original A count");
            int[] u2 = assertStateAndOracle(e, tag + " after repair");
            for (int g : e.groupIds()) {
                assertFalse(e.isOpen(g), tag + ": repaired sealed room must be SEALED for g=" + g);
                assertEquals(0, e.boundaryOf(g).passable, tag + ": oracle sealed after repair");
            }
            assertFalse(e.isOpen(g0), tag + ": original group id must be healthy and SEALED again");
            if (cycle == 0) {
                assertTrue(u1[0] > 0 && u1[1] < u1[0],
                        tag + ": break must leave unknown counters that isOpen resolves lazily ("
                                + Arrays.toString(u1) + ")");
            }
            if (cycle == 0) {
                assertTrue(u2[0] > 0 && u2[1] < u2[0],
                        tag + ": repair must leave unknown counters that isOpen resolves lazily ("
                                + Arrays.toString(u2) + ")");
            }
        }
    }

    @Test
    void randomAddsRemovesOnArchiveStressMap_matchOracleAndResolveUnknownLazily() {
        for (int trial = 0; trial < 2; trial++) {
            Random rnd = new Random(0x5EED0000L + trial * 7919L);
            SealEngine e = engineOf(archiveStressMap());
            assertStateAndOracle(e, "archive stress trial " + trial + " initial");
            int lazyResolvedSteps = 0;
            int openObservations = 0;
            int sealedObservations = 0;
            int addedEvents = 0;
            int removedEvents = 0;

            for (int step = 0; step < 45; step++) {
                int k = 1 + rnd.nextInt(3);
                List<EngineChange> batch = new ArrayList<>();
                Set<Long> seen = new HashSet<>();
                for (int j = 0; j < k; j++) {
                    int base = switch (rnd.nextInt(3)) {
                        case 0 -> 0;
                        case 1 -> 24;
                        default -> 48;
                    };
                    int side = base == 48 ? 5 : 20;
                    long pos;
                    int x, y, z;
                    do {
                        x = base + rnd.nextInt(side);
                        y = base + rnd.nextInt(side);
                        z = base + rnd.nextInt(side);
                        pos = BinaryStarMap.pack(x, y, z);
                    } while (!seen.add(pos));
                    boolean barrier = !e.map().isBarrier(x, y, z);
                    batch.add(barrier
                            ? EngineChange.barrier(x, y, z) : EngineChange.passable(x, y, z));
                }
                String ctx = "archive trial=" + trial + " step=" + step + " batch=" + batch;
                BatchResult r;
                int[] unknownPair;
                try {
                    r = e.applyChanges(batch);
                    unknownPair = assertStateAndOracle(e, ctx);
                } catch (Throwable t) {
                    throw new AssertionError(ctx + ": " + t, t);
                }
                if (unknownPair[1] < unknownPair[0]) {
                    lazyResolvedSteps++;
                }
                addedEvents += r.addedA > 0 ? 1 : 0;
                removedEvents += r.removedA > 0 ? 1 : 0;

                // Query every live group in alternating order; all must agree with the oracle,
                // both lazily (first call) and from cache (second call).
                List<Integer> gs = new ArrayList<>(e.groupIds());
                if ((step & 1) == 1) {
                    Collections.reverse(gs);
                }
                for (int g : gs) {
                    boolean oracle = e.boundaryOf(g).passable > 0;
                    boolean actual = e.isOpen(g);
                    assertEquals(oracle, actual, ctx + ": isOpen(g=" + g + ")");
                    assertEquals(actual, e.isOpen(g), ctx + ": cached isOpen(g=" + g + ")");
                    if (actual) {
                        openObservations++;
                    } else {
                        sealedObservations++;
                    }
                }
                assertBlockSummaryMatchesCaches(e, ctx + " (after ordered isOpen)");
                assertTrue(totalBlockUnknown(e) <= unknownPair[0],
                        ctx + ": unknown counters may only shrink as groups are queried");
            }

            assertTrue(addedEvents > 0, "trial " + trial + ": random walk must include A+ events");
            assertTrue(removedEvents > 0, "trial " + trial + ": random walk must include A- events");
            assertTrue(openObservations > 0, "trial " + trial + ": should observe OPEN groups");
            assertTrue(sealedObservations > 0, "trial " + trial + ": should observe SEALED groups");
            assertTrue(lazyResolvedSteps > 0,
                    "trial " + trial + ": unknown counters must be resolved lazily by isOpen");
            assertStateAndOracle(e, "archive stress trial " + trial + " final");
        }
    }
}
