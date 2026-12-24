package dev.starbeam.engine;

import dev.starbeam.engine.SealEngine.EngineChange;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.List;
import java.util.Random;

import static dev.starbeam.engine.EngineTestSupport.*;
import static org.junit.jupiter.api.Assertions.*;

/**
 * Adversarial tests for the A+ single-barrier-removal ("break") SEALED fast path
 * ({@code preservesSealedOnBreak}/{@code fastBreakSealed}) and for the SEALED verdict inheritance
 * on pure-barrier-placement splits ({@code allBarrierToggles}).
 *
 * <p>Every state is cross-checked against the independent boundary oracle
 * {@code isOpen(g) == (boundaryOf(g).passable > 0)} and against {@code verify()} +
 * {@code oraclePartition()}.  The A+ fast path is intentionally not gated by
 * {@code setFastNegationEnabled(false)} (that switch only disables the A鈭?shell witness), so the
 * differential tests compare a default engine with a fast-negation-disabled engine and expect the
 * same partitions, splits, merges and {@code fastBreakSealed} counts.</p>
 */
class SealEngineBreakFastPathTest {

    // ------------------------------------------------------------------
    // geometry helpers
    // ------------------------------------------------------------------

    private static BinaryStarMap barrierMap(int dim) {
        BinaryStarMap m = new BinaryStarMap(dim, dim, dim);
        m.resetAllBarrier();
        return m;
    }

    /** Marks the inclusive box [x0..x1] x [y0..y1] x [z0..z1] passable. */
    private static void box(BinaryStarMap m, int x0, int x1, int y0, int y1, int z0, int z1) {
        for (int x = x0; x <= x1; x++) {
            for (int y = y0; y <= y1; y++) {
                for (int z = z0; z <= z1; z++) {
                    m.setBarrier(x, y, z, false);
                }
            }
        }
    }

    private static void air(BinaryStarMap m, int x, int y, int z) {
        m.setBarrier(x, y, z, false);
    }

    /**
     * A sealed hollow box: shell [base..base+side-1]^3 is barrier (all other cells are barriers
     * too), interior is passable/A.  With base >= 1 the shell is enclosed by barrier, so breaking
     * a shell cell next to the interior appends a new A cell and keeps the room SEALED.
     */
    private static BinaryStarMap hollowBox(int dim, int base, int side) {
        BinaryStarMap m = barrierMap(dim);
        box(m, base + 1, base + side - 2, base + 1, base + side - 2, base + 1, base + side - 2);
        return m;
    }

    private static SealEngine engine(BinaryStarMap m) {
        SealEngine e = new SealEngine(m);
        e.rebuildIndexFromMap();
        assertOk(e);
        return e;
    }

    private static int onlyGroup(SealEngine e) {
        assertEquals(1, e.activeGroups(), "expected exactly one live group");
        return e.groupIds().get(0);
    }

    private static int groupOfSize(SealEngine e, int size) {
        int found = -1;
        for (int g : e.groupIds()) {
            if (e.sizeOf(g) == size) {
                assertTrue(found < 0, "more than one group of size " + size);
                found = g;
            }
        }
        assertTrue(found >= 0, "no group of size " + size);
        return found;
    }

    /** Independent verdict oracle: boundaryOf(g).passable > 0; checks every live group. */
    private static void assertVerdicts(SealEngine e, String msg) {
        int live = 0;
        for (int g : e.groupIds()) {
            live++;
            boolean oracle = e.boundaryOf(g).passable > 0;
            boolean actual = e.isOpen(g);
            assertEquals(oracle, actual, msg + ": isOpen(" + g + ") size=" + e.sizeOf(g)
                    + " disagrees with boundaryOf.passable>0");
            assertTrue(e.verdictCached(g), msg + ": isOpen(" + g + ") did not leave a cached verdict");
        }
        assertEquals(e.activeGroups(), live, msg + ": groupIds() size != activeGroups()");
    }

    private static void assertEngine(SealEngine e, String msg) {
        assertOk(e);                       // verify() + oraclePartition() vs currentPartition()
        assertVerdicts(e, msg);            // isOpen vs boundaryOf(g).passable>0
    }

    // ------------------------------------------------------------------
    // 1. positive A+ break fast path, and the A鈭?switch does not gate it
    // ------------------------------------------------------------------

    @Test
    void fastBreakAppendsToCachedSealedGroupAndCountsFastBreakSealed() {
        SealEngine e = engine(hollowBox(16, 2, 8));
        int g = onlyGroup(e);
        assertFalse(e.isOpen(g));
        assertTrue(e.verdictCached(g));
        int before = e.aCount();
        assertEquals(216, before);

        SealEngine.BatchResult r = e.applyChanges(List.of(EngineChange.passable(2, 5, 5)));
        assertEquals(1, r.addedA, "broken shell barrier becomes one new A cell");
        assertEquals(0, r.removedA);
        assertEquals(0, r.splits);
        assertEquals(1, r.fastBreakSealed, "all-barrier/A neighbours of a cached SEALED group");
        assertEquals(1, r.groupsAfter);
        assertEquals(before + 1, e.aCount());

        int g2 = onlyGroup(e);
        assertTrue(e.isA(2, 5, 5));
        assertEquals(217, e.sizeOf(g2));
        assertFalse(e.isOpen(g2), "merged group must remain SEALED");
        assertTrue(e.verdictCached(g2), "fastBreakSealed must leave a valid cached SEALED verdict");
        assertEngine(e, "sealed append");

        // The A+ fast path is not controlled by the A- witness switch; both engines must agree.
        SealEngine slow = engine(hollowBox(16, 2, 8));
        slow.setFastNegationEnabled(false);
        SealEngine.BatchResult rs = slow.applyChanges(List.of(EngineChange.passable(2, 5, 5)));
        assertEquals(1, rs.fastBreakSealed, "A+ break fast path is independent of fastNegationEnabled");
        assertArrayEquals(e.currentPartition(), slow.currentPartition());
        assertEngine(slow, "sealed append (fastNegation off)");
    }

    @Test
    void isolatedBarrierBreakIsNotClaimedAsFastBreak() {
        // The cell is far from the room: all six neighbours are barriers, so it becomes a new
        // isolated A pocket.  anyA == false must make preservesSealedOnBreak return false.
        SealEngine e = engine(hollowBox(16, 2, 8));
        int g = onlyGroup(e);
        assertFalse(e.isOpen(g));
        assertEquals(216, e.aCount());

        SealEngine.BatchResult r = e.applyChanges(List.of(EngineChange.passable(12, 12, 12)));
        assertEquals(1, r.addedA);
        assertEquals(0, r.removedA);
        assertEquals(0, r.fastBreakSealed, "no A neighbour: not a group append/merge, no fast claim");
        assertEquals(2, r.groupsAfter);
        int isolated = e.groupOf(12, 12, 12);
        assertTrue(isolated >= 0);
        assertEquals(1, e.sizeOf(isolated));
        assertFalse(e.isOpen(isolated));
        assertFalse(e.isOpen(g));
        assertEngine(e, "isolated barrier break");
    }

    // ------------------------------------------------------------------
    // 2. open groups must not be claimed/blessed as SEALED
    // ------------------------------------------------------------------

    @Test
    void fastBreakDoesNotClaimWhenAnAdjacentGroupIsOpen() {
        // 3x3x3 A box with an open shadow pocket at (3,4,4) / escape column (3,5..15,4).
        BinaryStarMap m = barrierMap(16);
        box(m, 4, 6, 4, 6, 4, 6);
        air(m, 3, 4, 4);
        for (int y = 5; y <= 15; y++) {
            air(m, 3, y, 4);
        }
        SealEngine e = engine(m);
        int g = onlyGroup(e);
        assertTrue(e.isOpen(g), "shadow pocket makes the group OPEN");
        assertTrue(e.boundaryOf(g).passable > 0);
        assertTrue(e.verdictCached(g));

        // Barrier at (4,4,3) is adjacent to A(4,4,4); its six neighbours are barriers or A.
        // It would become A and append to the group, but the old group is cached OPEN -> no claim.
        SealEngine.BatchResult r = e.applyChanges(List.of(EngineChange.passable(4, 4, 3)));
        assertEquals(1, r.addedA);
        assertEquals(0, r.removedA);
        assertEquals(0, r.fastBreakSealed, "an OPEN adjacent group forbids the SEALED fast path");
        assertEquals(1, r.groupsAfter);
        int g2 = onlyGroup(e);
        assertTrue(e.isOpen(g2), "appending a c=0 cell cannot close the old open witness");
        assertTrue(e.boundaryOf(g2).passable > 0);
        assertEngine(e, "open adjacent group");
    }

    @Test
    void multiGroupBreakWithOneOpenSideIsNotFast() {
        // Left sealed box and right open box sharing barrier connector v=(6,6,6).
        BinaryStarMap m = barrierMap(16);
        box(m, 3, 5, 5, 7, 5, 7);
        box(m, 7, 9, 5, 7, 5, 7);
        air(m, 10, 6, 6);
        for (int y = 7; y <= 15; y++) {
            air(m, 10, y, 6);
        }
        SealEngine e = engine(m);
        assertEquals(2, e.activeGroups());
        int left = e.groupOf(4, 6, 6);
        int right = e.groupOf(8, 6, 6);
        assertNotEquals(left, right);
        assertFalse(e.isOpen(left));
        assertTrue(e.isOpen(right), "right box sees the shadow pocket");
        assertEquals(27, e.sizeOf(left));
        assertEquals(27, e.sizeOf(right));

        SealEngine.BatchResult r = e.applyChanges(List.of(EngineChange.passable(6, 6, 6)));
        assertEquals(1, r.addedA);
        assertEquals(0, r.removedA);
        assertEquals(0, r.fastBreakSealed, "one adjacent group is OPEN -> no SEALED claim");
        assertEquals(1, r.groupsAfter);
        int merged = onlyGroup(e);
        assertTrue(e.isOpen(merged), "merging with an open group stays OPEN");
        assertTrue(e.boundaryOf(merged).passable > 0);
        assertEngine(e, "multi-group one open side");
    }

    // ------------------------------------------------------------------
    // 3. passable non-A neighbours / cache-invalid groups / domain edge
    // ------------------------------------------------------------------

    @Test
    void passableNonANeighbourForbidsFastBreakEvenWhenTheOpenWitnessIsNew() {
        // Sealed room with a shadow column just outside the shell: (1,5..15,5) passable.
        // The column is not adjacent to A before the edit, so the room is sealed.  Breaking
        // v=(2,5,5) makes v star-closed *and* adjacent to the passable non-A cell (1,5,5),
        // which opens the room.  preservesSealedOnBreak must reject because of the passable
        // non-A neighbour; the final plus/minus guard alone is not enough (addedA=1, removedA=0).
        BinaryStarMap m = hollowBox(16, 2, 8);
        for (int y = 5; y <= 15; y++) {
            air(m, 1, y, 5);
        }
        SealEngine e = engine(m);
        int g = onlyGroup(e);
        assertFalse(e.isOpen(g), "the shadow column is not yet adjacent to A");
        assertEquals(216, e.aCount());

        SealEngine.BatchResult r = e.applyChanges(List.of(EngineChange.passable(2, 5, 5)));
        assertEquals(1, r.addedA, "v becomes A");
        assertEquals(0, r.removedA);
        assertEquals(0, r.fastBreakSealed, "passable non-A (1,5,5) must veto the fast path");
        int g2 = onlyGroup(e);
        assertTrue(e.isOpen(g2), "v has c(v)=1 via (1,5,5), so the merged group is OPEN");
        assertTrue(e.boundaryOf(g2).passable > 0);
        assertEngine(e, "passable non-A neighbour");
    }

    @Test
    void cacheInvalidSealedGroupBreakFallsBackAndStillReportsSealed() {
        // Room with boundary shell at base 0; opening (0,4,4) removes the shadow column and
        // makes the group OPEN.  Restoring that barrier creates the shadow as plus cells, so
        // allBarrierToggles is false and the repaired SEALED group's cache is left invalid.
        SealEngine e = engine(hollowBox(16, 0, 8));
        int g = onlyGroup(e);
        assertFalse(e.isOpen(g));
        assertTrue(e.verdictCached(g));

        SealEngine.BatchResult open = e.applyChanges(List.of(EngineChange.passable(0, 4, 4)));
        assertTrue(open.removedA > 0, "opening the boundary shell cell removes its shadow column");
        int gOpen = onlyGroup(e);
        assertTrue(e.isOpen(gOpen));

        SealEngine.BatchResult repair = e.applyChanges(List.of(EngineChange.barrier(0, 4, 4)));
        assertTrue(repair.addedA > 0, "repair recreates the shadow column as new A cells");
        int gSealed = onlyGroup(e);
        assertFalse(e.verdictCached(gSealed),
                "plus cells made allBarrierToggles false; the old OPEN cache must be invalid, not kept");
        assertEquals(216, e.aCount());

        // Break another shell barrier adjacent to the (actually sealed, but cache-invalid) group.
        SealEngine.BatchResult r = e.applyChanges(List.of(EngineChange.passable(7, 4, 4)));
        assertEquals(1, r.addedA);
        assertEquals(0, r.removedA);
        assertEquals(0, r.fastBreakSealed, "cache-invalid group must not be trusted as SEALED");
        assertEquals(0, r.splits);
        int gAfter = onlyGroup(e);
        assertFalse(e.isOpen(gAfter));
        assertTrue(e.verdictCached(gAfter), "lazy isOpen must re-seal the group correctly");
        assertTrue(e.boundaryOf(gAfter).passable == 0);
        assertEngine(e, "cache-invalid sealed group");
    }

    @Test
    void domainBoundaryBreakIsNeverFastAndUsesTheOpeningPath() {
        // Breaking a barrier on the domain boundary: one neighbour is out-of-domain, so
        // preservesSealedOnBreak must return false.  The shadow column is removed and the group
        // becomes OPEN via the new passable boundary column.
        SealEngine e = engine(hollowBox(16, 0, 8));
        int g = onlyGroup(e);
        assertFalse(e.isOpen(g));
        assertEquals(216, e.aCount());

        SealEngine.BatchResult r = e.applyChanges(List.of(EngineChange.passable(0, 4, 4)));
        assertEquals(0, r.addedA, "boundary cells can never be A");
        assertTrue(r.removedA > 0, "the shadow column behind the opened barrier loses closure");
        assertEquals(0, r.fastBreakSealed, "out-of-domain neighbour forbids the fast path");
        assertEquals(0, r.splits);
        int g2 = onlyGroup(e);
        assertTrue(e.isOpen(g2));
        assertTrue(e.boundaryOf(g2).passable > 0);
        assertEngine(e, "domain-boundary break");
    }

    // ------------------------------------------------------------------
    // 4. allBarrierToggles must not retain an old OPEN verdict, and must not be
    //    confused by barrier placements at non-A cells
    // ------------------------------------------------------------------

    @Test
    void allBarrierPlacementAtNonACanSealOpenGroupWithoutKeepingOldOpenFlag() {
        // A = x=2..7, y=5, z=5 line; shadow w=(8,5,5) with escape column (8,6..15,5).
        // The line is OPEN only through w.  Placing a barrier at w (a non-A passable cell)
        // removes the only passable boundary cell and seals the group.  allBarrierToggles is
        // true (plus is empty), but the old cached OPEN flag must be invalidated, not retained.
        BinaryStarMap m = barrierMap(16);
        box(m, 2, 7, 5, 5, 5, 5);
        air(m, 8, 5, 5);
        for (int y = 6; y <= 15; y++) {
            air(m, 8, y, 5);
        }
        SealEngine e = engine(m);
        int g = onlyGroup(e);
        assertTrue(e.isOpen(g), "w=(8,5,5) is the only open witness");
        assertTrue(e.verdictCached(g));

        SealEngine.BatchResult r = e.applyChanges(List.of(EngineChange.barrier(8, 5, 5)));
        assertEquals(0, r.fastBreakSealed, "a barrier placement is not a single-break A+");
        assertEquals(0, r.splits);
        int g2 = onlyGroup(e);
        assertFalse(e.isOpen(g2), "closing the shadow cell makes the line SEALED");
        assertTrue(e.verdictCached(g2));
        assertEquals(0, e.boundaryOf(g2).passable);
        assertEngine(e, "all-barrier placement seals open group");
    }

    @Test
    void barrierPlacementCreatingPlusCellsDoesNotInheritSealedOrCountFastBreak() {
        // E7 geometry: old A = {(5,5,5),(6,5,5)}; shadow (7,5,5) + escape (7,6..15,5).
        // Old group is OPEN via p=(6,5,5).  Placing a barrier at u=(7,9,5) turns the escape
        // cells (7,5..8,5) into new A cells that join the group and make every c(p)=0: the
        // group becomes SEALED.  This is a barrier placement creating plus cells, so
        // allBarrierToggles must be false and no sealed fast claim/retention may happen.
        BinaryStarMap m = barrierMap(16);
        air(m, 5, 5, 5);
        air(m, 6, 5, 5);
        air(m, 7, 5, 5);
        for (int y = 6; y <= 15; y++) {
            air(m, 7, y, 5);
        }
        SealEngine e = engine(m);
        int g = onlyGroup(e);
        assertEquals(2, e.sizeOf(g));
        assertTrue(e.isOpen(g), "p sees the shadow w=(7,5,5)");

        SealEngine.BatchResult r = e.applyChanges(List.of(EngineChange.barrier(7, 9, 5)));
        assertEquals(0, r.removedA);
        assertEquals(4, r.addedA, "w and (7,6..8,5) become new A cells");
        assertEquals(0, r.fastBreakSealed);
        assertEquals(1, r.groupsAfter);
        int g2 = onlyGroup(e);
        assertEquals(6, e.sizeOf(g2));
        assertFalse(e.isOpen(g2), "plus cells join the group and remove its only open boundary");
        assertEquals(0, e.boundaryOf(g2).passable);
        assertEngine(e, "barrier placement creating plus cells");

        // Mixed batch: remove v=(5,5,5) (A-) and place barrier at u=(7,9,5) at once.
        // c(v)=0 in the old state, yet the old OPEN group becomes SEALED through plus cells;
        // the A- verdict shortcut must not run because minus.size() != toggles.size().
        SealEngine mixE = new SealEngine(e7Map());
        mixE.rebuildIndexFromMap();
        assertOk(mixE);
        int gm = onlyGroup(mixE);
        assertTrue(mixE.isOpen(gm));
        SealEngine.BatchResult rm = mixE.applyChanges(List.of(
                EngineChange.barrier(5, 5, 5), EngineChange.barrier(7, 9, 5)));
        assertEquals(1, rm.removedA);
        assertEquals(4, rm.addedA);
        assertEquals(0, rm.fastBreakSealed, "two toggles: never the single-break A+ fast path");
        assertEquals(0, rm.splits);
        assertEquals(1, rm.groupsAfter);
        int gm2 = onlyGroup(mixE);
        assertFalse(mixE.isOpen(gm2), "old OPEN group becomes SEALED despite c(v)=0");
        assertEngine(mixE, "mixed E7 batch");
    }

    @Test
    void plusCellsFromBarrierPlacementDoNotBreakSealedSplitCorrectness() {
        // A sealed three-way A group in page 0 (55 cells: left box + v + right box), plus a
        // separate passable column (12,12,12..15).  u=(12,12,14) is a passable non-A escape cell.
        // One batch removes v (A- split of the sealed group) AND places a barrier at u (creates
        // two new A cells at z=12,13).  plus is non-empty, so allBarrierToggles is false and the
        // SEALED inheritance shortcut must not run; the splits and the new group must still be
        // exact (all three groups are actually SEALED and lazily recomputed).
        BinaryStarMap m = barrierMap(16);
        box(m, 2, 4, 2, 4, 2, 4);
        box(m, 6, 8, 2, 4, 2, 4);
        air(m, 5, 3, 3);
        for (int z = 12; z <= 15; z++) {
            air(m, 12, 12, z);
        }
        SealEngine e = engine(m);
        int g = onlyGroup(e);
        assertEquals(55, e.sizeOf(g));
        assertFalse(e.isOpen(g));
        assertTrue(e.verdictCached(g));

        SealEngine.BatchResult r = e.applyChanges(List.of(
                EngineChange.barrier(5, 3, 3),      // splits the sealed A group
                EngineChange.barrier(12, 12, 14))); // closes the escape column -> plus cells
        assertEquals(1, r.removedA);
        assertEquals(2, r.addedA, "(12,12,12) and (12,12,13) become new A cells");
        assertEquals(1, r.splits);
        assertEquals(0, r.fastBreakSealed);
        assertEquals(3, r.groupsAfter);
        assertEquals(56, e.aCount());

        int[] sizes = e.groupIds().stream().mapToInt(e::sizeOf).sorted().toArray();
        assertArrayEquals(new int[]{2, 27, 27}, sizes);
        for (int gx : e.groupIds()) {
            assertFalse(e.isOpen(gx), "all split pieces and the new pocket are SEALED, group " + gx);
            assertTrue(e.verdictCached(gx), "lazy isOpen must resolve every group after the batch");
        }
        assertEngine(e, "plus cells with sealed split");
    }

    private static BinaryStarMap e7Map() {
        BinaryStarMap m = barrierMap(16);
        air(m, 5, 5, 5);
        air(m, 6, 5, 5);
        air(m, 7, 5, 5);
        for (int y = 6; y <= 15; y++) {
            air(m, 7, y, 5);
        }
        return m;
    }

    // ------------------------------------------------------------------
    // 5. multi-group A+ break (all sealed) and safe fallback
    // ------------------------------------------------------------------

    @Test
    void multiGroupContactBreakMergesCachedSealedGroups() {
        // Two sealed 3x3x3 boxes separated by a one-cell barrier wall; v=(6,6,6) touches both.
        BinaryStarMap m = barrierMap(16);
        box(m, 3, 5, 5, 7, 5, 7);
        box(m, 7, 9, 5, 7, 5, 7);
        SealEngine e = engine(m);
        assertEquals(2, e.activeGroups());
        int left = e.groupOf(4, 6, 6);
        int right = e.groupOf(8, 6, 6);
        assertNotEquals(left, right);
        assertFalse(e.isOpen(left));
        assertFalse(e.isOpen(right));
        assertTrue(e.verdictCached(left) && e.verdictCached(right));
        assertFalse(e.isA(6, 6, 6));

        SealEngine.BatchResult r = e.applyChanges(List.of(EngineChange.passable(6, 6, 6)));
        assertEquals(1, r.addedA);
        assertEquals(0, r.removedA);
        assertEquals(1, r.fastBreakSealed, "both adjacent groups are cached SEALED");
        assertEquals(0, r.splits);
        assertEquals(1, r.groupsAfter);
        int merged = onlyGroup(e);
        assertEquals(55, e.sizeOf(merged));
        assertFalse(e.isOpen(merged));
        assertTrue(e.verdictCached(merged));
        assertEquals(0, e.boundaryOf(merged).passable);
        assertEngine(e, "multi-group sealed break");

        // Cross-check with the A- witness switch off: the A+ result must be identical.
        SealEngine slow = engine(barrierMap(16));
        // Build the same two boxes on the slow engine's map.
        box(slow.map(), 3, 5, 5, 7, 5, 7);
        box(slow.map(), 7, 9, 5, 7, 5, 7);
        slow.rebuildIndexFromMap();
        slow.setFastNegationEnabled(false);
        assertOk(slow);
        SealEngine.BatchResult rs = slow.applyChanges(List.of(EngineChange.passable(6, 6, 6)));
        assertEquals(1, rs.fastBreakSealed);
        assertEquals(1, rs.groupsAfter);
        assertArrayEquals(e.currentPartition(), slow.currentPartition());
        assertEngine(slow, "multi-group sealed break (fastNegation off)");
    }

    // ------------------------------------------------------------------
    // 6. sealed inheritance on splits: tiny three-way, large two-way, mixed owners
    // ------------------------------------------------------------------

    @Test
    void tinyThreeWaySplitInheritsSealedAcrossMixedOwnerPage() {
        // Page 0 holds two groups: A = left box + connector v + right box (55 cells), and
        // B = a separate 3x3x3 box (27 cells).  Removing v splits A three ways; all pieces of A
        // inherit SEALED and B is untouched.  All groups and blocks share page 0.
        BinaryStarMap m = barrierMap(16);
        box(m, 2, 4, 2, 4, 2, 4);
        box(m, 6, 8, 2, 4, 2, 4);
        air(m, 5, 3, 3);
        box(m, 11, 13, 2, 4, 2, 4);
        SealEngine e = engine(m);
        assertEquals(2, e.activeGroups());
        int aGroup = e.groupOf(3, 3, 3);
        int bGroup = e.groupOf(12, 3, 3);
        assertNotEquals(aGroup, bGroup);
        assertEquals(55, e.sizeOf(aGroup));
        assertEquals(27, e.sizeOf(bGroup));
        assertFalse(e.isOpen(aGroup));
        assertFalse(e.isOpen(bGroup));
        assertTrue(e.verdictCached(aGroup) && e.verdictCached(bGroup));

        SealEngine.BatchResult r = e.applyChanges(List.of(EngineChange.barrier(5, 3, 3)));
        assertEquals(1, r.removedA);
        assertEquals(1, r.splits);
        assertEquals(0, r.twoWayShortCircuits, "tiny groups use floodTiny, not the block-graph short-circuit");
        assertEquals(3, r.groupsAfter);
        assertEquals(81, e.aCount());
        int[] sizes = e.groupIds().stream().mapToInt(e::sizeOf).sorted().toArray();
        assertArrayEquals(new int[]{27, 27, 27}, sizes);
        for (int g : e.groupIds()) {
            assertFalse(e.isOpen(g), "all pieces of a pre-edit SEALED group must be SEALED, group " + g);
            assertTrue(e.verdictCached(g), "sealed inheritance must leave a valid cache for group " + g);
            assertEquals(0, e.boundaryOf(g).passable);
        }
        assertEngine(e, "tiny three-way split mixed owner page");
    }

    @Test
    void largeTwoWaySplitInheritsSealedWhenOldGroupWasSealed() {
        // 32^3 stored domain (32 is 16-page rounded), two 8x8x8 sealed boxes (512 cells each) joined by one A connector
        // v=(10,7,7).  Sliding each side spans page 0 and (for the right box) page 1.
        // Symmetric case: both sides 512 -> biggest tie, C1 keeps g; two-way short-circuit.
        BinaryStarMap sym = barrierMap(32);
        box(sym, 2, 9, 4, 11, 4, 11);
        box(sym, 11, 18, 4, 11, 4, 11);
        air(sym, 10, 7, 7);
        SealEngine e = engine(sym);
        int g = onlyGroup(e);
        assertEquals(1025, e.sizeOf(g));
        assertFalse(e.isOpen(g));
        assertTrue(e.verdictCached(g));

        SealEngine.BatchResult r = e.applyChanges(List.of(EngineChange.barrier(10, 7, 7)));
        assertEquals(1, r.removedA);
        assertEquals(1, r.splits);
        assertEquals(1, r.twoWayShortCircuits, "single-cell two-box split must take the two-way short-circuit");
        assertEquals(2, r.groupsAfter);
        assertEquals(1024, e.aCount());
        int[] sizes = e.groupIds().stream().mapToInt(e::sizeOf).sorted().toArray();
        assertArrayEquals(new int[]{512, 512}, sizes);
        for (int gx : e.groupIds()) {
            assertFalse(e.isOpen(gx), "sealed split piece " + gx + " must stay SEALED");
            assertTrue(e.verdictCached(gx), "sealed split piece must have a valid cache");
            assertEquals(0, e.boundaryOf(gx).passable);
        }
        assertEngine(e, "symmetric two-way sealed split");

        // Asymmetric sealed case: left 512, right 320 -> C1 is the smaller right side; the
        // keepC1=false branch moves C1 to the new id and leaves the remainder on g.  Both
        // pieces (including both group ids) must still be SEALED.
        BinaryStarMap asym = barrierMap(32);
        box(asym, 2, 9, 4, 11, 4, 11);
        box(asym, 11, 15, 4, 11, 4, 11);
        air(asym, 10, 7, 7);
        SealEngine ea = engine(asym);
        int ga = onlyGroup(ea);
        assertEquals(833, ea.sizeOf(ga));
        assertFalse(ea.isOpen(ga));
        assertTrue(ea.verdictCached(ga));

        SealEngine.BatchResult ra = ea.applyChanges(List.of(EngineChange.barrier(10, 7, 7)));
        assertEquals(1, ra.splits);
        assertEquals(1, ra.twoWayShortCircuits);
        assertEquals(832, ea.aCount());
        int[] sizesA = ea.groupIds().stream().mapToInt(ea::sizeOf).sorted().toArray();
        assertArrayEquals(new int[]{320, 512}, sizesA);
        int g512 = groupOfSize(ea, 512);
        int g320 = groupOfSize(ea, 320);
        assertFalse(ea.isOpen(g512));
        assertFalse(ea.isOpen(g320));
        assertTrue(ea.verdictCached(g512) && ea.verdictCached(g320),
                "sealed inheritance must cover both the old gid and the newly allocated gid");
        assertEngine(ea, "asymmetric two-way sealed split");
    }

    @Test
    void largeTwoWaySplitOfOpenGroupDoesNotCopyOpenFlagToSealedPiece() {
        // Left 512-cell box is sealed; right 320-cell box has an open shadow column at x=16
        // (w=(16,7,7), escape (16,8..31,7)), so the whole old group is OPEN.
        // Removing v splits it into left (512, sealed) and right (320, open); the old group's
        // cached OPEN flag must not be copied to either split id.
        BinaryStarMap m = barrierMap(32);
        box(m, 2, 9, 4, 11, 4, 11);
        box(m, 11, 15, 4, 11, 4, 11);
        air(m, 10, 7, 7);
        air(m, 16, 7, 7);
        for (int y = 8; y <= 31; y++) {
            air(m, 16, y, 7);
        }
        SealEngine e = engine(m);
        int g = onlyGroup(e);
        assertEquals(833, e.sizeOf(g));
        assertTrue(e.isOpen(g), "right box sees the shadow column");
        assertTrue(e.verdictCached(g));
        assertTrue(e.boundaryOf(g).passable > 0);

        SealEngine.BatchResult r = e.applyChanges(List.of(EngineChange.barrier(10, 7, 7)));
        assertEquals(1, r.removedA);
        assertEquals(1, r.splits);
        assertEquals(1, r.twoWayShortCircuits);
        assertEquals(2, r.groupsAfter);
        assertEquals(832, e.aCount());

        int g512 = groupOfSize(e, 512);
        int g320 = groupOfSize(e, 320);
        assertFalse(e.isOpen(g512), "left 512-cell piece is SEALED");
        assertTrue(e.isOpen(g320), "right 320-cell piece keeps the shadow witness and is OPEN");
        assertTrue(e.verdictCached(g512) && e.verdictCached(g320),
                "both split pieces must be lazily resolved and cached correctly");
        assertEquals(0, e.boundaryOf(g512).passable);
        assertTrue(e.boundaryOf(g320).passable > 0);
        assertEngine(e, "two-way split of open group");
    }

    // ------------------------------------------------------------------
    // 7. randomized differential against the boundary oracle
    // ------------------------------------------------------------------

    @Test
    void randomizedBreakAndPlacementEditsMatchBoundaryOracleAndFastNegationOffEngine() {
        Random rnd = new Random(0x5EA1B4EAL);
        for (int trial = 0; trial < 3; trial++) {
            SealEngine fast = engine(hollowBox(16, 2, 8));
            SealEngine slow = new SealEngine(hollowBox(16, 2, 8));
            slow.rebuildIndexFromMap();
            slow.setFastNegationEnabled(false);
            assertOk(slow);

            for (int step = 0; step < 60; step++) {
                List<EngineChange> batch = new ArrayList<>();
                int x = rnd.nextInt(16), y = rnd.nextInt(16), z = rnd.nextInt(16);
                boolean barrier = rnd.nextBoolean();
                batch.add(barrier
                        ? EngineChange.barrier(x, y, z)
                        : EngineChange.passable(x, y, z));
                if (rnd.nextInt(5) == 0) {
                    // Occasionally mix a second, different toggle to exercise mixed batches
                    // (plus cells / minus cells together, no single-break fast path).
                    int x2 = rnd.nextInt(16), y2 = rnd.nextInt(16), z2 = rnd.nextInt(16);
                    if (x2 != x || y2 != y || z2 != z) {
                        boolean b2 = rnd.nextBoolean();
                        batch.add(b2
                                ? EngineChange.barrier(x2, y2, z2)
                                : EngineChange.passable(x2, y2, z2));
                    }
                }
                String ctx = "trial=" + trial + " step=" + step + " batch=" + batchText(batch);
                SealEngine.BatchResult rf = fast.applyChanges(batch);
                SealEngine.BatchResult rs = slow.applyChanges(batch);
                assertEquals(rs.removedA, rf.removedA, ctx + " removedA");
                assertEquals(rs.addedA, rf.addedA, ctx + " addedA");
                assertEquals(rs.splits, rf.splits, ctx + " splits");
                assertEquals(rs.merges, rf.merges, ctx + " merges");
                assertEquals(rs.groupsAfter, rf.groupsAfter, ctx + " groupsAfter");
                assertEquals(rs.fastBreakSealed, rf.fastBreakSealed,
                        ctx + " fastBreakSealed (A+ fast path is not gated by fastNegationEnabled)");
                assertEngine(fast, ctx + " fast");
                assertEngine(slow, ctx + " slow");
                assertArrayEquals(slow.currentPartition(), fast.currentPartition(), ctx + " partition");
            }
        }
    }

    private static String batchText(List<EngineChange> batch) {
        StringBuilder sb = new StringBuilder("[");
        for (int i = 0; i < batch.size(); i++) {
            EngineChange c = batch.get(i);
            if (i > 0) sb.append(", ");
            sb.append(c.barrier ? "barrier(" : "passable(")
                    .append(c.x).append(',').append(c.y).append(',').append(c.z).append(')');
        }
        return sb.append(']').toString();
    }
}

