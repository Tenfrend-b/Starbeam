package dev.starbeam.engine;

import org.junit.jupiter.api.Test;

import java.time.Duration;
import java.util.ArrayDeque;
import java.util.List;

import static org.junit.jupiter.api.Assertions.*;

/**
 * Regression coverage for the developer feedback package (2026-12-24):
 * D-01 stale dense c(p) cache, D-06 out-of-domain queries, D-07 duplicate batch entries,
 * P-01 zero-result rebuild cost. The verifier work is covered separately.
 */
class SealEngineFeedbackRegressionTest {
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
            int id = (y * nz + z) * nx + x;
            if (seen[id]) {
                continue;
            }
            seen[id] = true;
            if (x == 0 || y == 0 || z == 0 || x == nx - 1 || y == ny - 1 || z == nz - 1) {
                return false;
            }
            for (int d = 0; d < 6; d++) {
                int ax = x + dx[d], ay = y + dy[d], az = z + dz[d];
                if (m.isPassable(ax, ay, az)) {
                    q.addLast(new int[]{ax, ay, az});
                }
            }
        }
        return true;
    }

    private static void assertVerdictMatchesBfs(SealEngine e, BinaryStarMap m, int x, int y, int z) {
        int g = e.groupOf(x, y, z);
        assertTrue(g >= 0, "cell must be A");
        assertEquals(bfsSealed(m, x, y, z), !e.isOpen(g),
                "engine verdict must equal independent air-BFS at " + x + "," + y + "," + z);
    }

    private static void carve(BinaryStarMap m, int x0, int x1, int y0, int y1, int z0, int z1) {
        for (int y = y0; y <= y1; y++) {
            for (int z = z0; z <= z1; z++) {
                for (int x = x0; x <= x1; x++) {
                    m.setBarrier(x, y, z, false);
                }
            }
        }
    }

    /** Exact feedback CounterexampleClean: dense page, boundary opening, plus=minus=0 and equal sizes. */
    @Test
    void d01BoundaryOpeningInvalidatesStaleDenseContribution() {
        for (String fast : new String[]{"true", "false"}) {
            BinaryStarMap m = new BinaryStarMap(16, 16, 16);
            m.setBarrier(1, 13, 10, false);
            m.setBarrier(1, 13, 11, false);
            carve(m, 4, 6, 4, 6, 4, 6);
            m.rebuildSummariesFromPages();
            SealEngine e = new SealEngine(m);
            e.setFastNegationEnabled(Boolean.parseBoolean(fast));
            e.rebuildIndexFromMap();
            int gw = e.groupOf(p(1, 13, 10));
            assertFalse(e.isOpen(gw));
            assertTrue(bfsSealed(m, 1, 13, 10));
            SealEngine.BatchResult r = e.applyChanges(List.of(SealEngine.EngineChange.passable(0, 13, 11)));
            assertEquals(1, r.actualToggles);
            assertEquals(0, r.addedA);
            assertEquals(1, r.removedA);
            assertTrue(e.isOpen(e.groupOf(p(1, 13, 10))), "dense c(p) cache must be invalidated");
            assertFalse(bfsSealed(m, 1, 13, 10));
            assertTrue(e.verify().ok);
        }
    }

    /**
     * User-requested 32^3 geometry: the destroyed wall cell is NOT at the domain boundary, but its
     * open side is an internal tunnel that reaches the boundary. It must not receive a sealed fast
     * negation; the room becomes OPEN and the stale c(p) cache is refreshed.
     */
    @Test
    void d01InteriorRemovalFacingInternalOpenTunnelIsNotFastSealed() {
        BinaryStarMap m = new BinaryStarMap(32, 32, 32);
        carve(m, 8, 12, 8, 12, 8, 12);          // sealed 5^3 room
        for (int x = 14; x < 32; x++) {        // internal tunnel to the domain boundary
            m.setBarrier(x, 10, 10, false);
        }
        m.rebuildSummariesFromPages();
        SealEngine e = new SealEngine(m);
        e.rebuildIndexFromMap();
        // (10,11,10) is off the tunnel axis, so it stays an A cell and belongs to the room group.
        int g = e.groupOf(p(10, 11, 10));
        assertFalse(e.isOpen(g));
        assertTrue(bfsSealed(m, 10, 11, 10));
        // (13,10,10) is an interior wall cell (not on any domain boundary); its +X neighbour is
        // passable non-A tunnel air. Removing it opens the room.
        SealEngine.BatchResult r = e.applyChanges(List.of(SealEngine.EngineChange.passable(13, 10, 10)));
        assertEquals(0, r.fastBreakSealed, "open-facing interior removal must not fast-claim SEALED");
        int g2 = e.groupOf(p(10, 11, 10));
        assertTrue(g2 >= 0);
        assertTrue(e.isOpen(g2));
        assertFalse(bfsSealed(m, 10, 11, 10));
        assertTrue(e.verify().ok);
    }

    /** An interior enclosed break (32^3, not at the boundary) still uses the A+ fast verdict. */
    @Test
    void d01InteriorEnclosedBreakStillUsesFastSealedVerdict() {
        BinaryStarMap m = new BinaryStarMap(32, 32, 32);
        carve(m, 8, 12, 8, 12, 8, 12);
        m.setBarrier(10, 10, 10, true); // one barrier pillar inside the sealed 5^3 air room
        m.rebuildSummariesFromPages();
        SealEngine e = new SealEngine(m);
        e.rebuildIndexFromMap();
        int g = e.groupOf(p(9, 10, 10));
        assertFalse(e.isOpen(g)); // warm the SEALED verdict cache
        SealEngine.BatchResult r = e.applyChanges(List.of(SealEngine.EngineChange.passable(10, 10, 10)));
        assertEquals(1, r.fastBreakSealed);
        assertEquals(0, r.splits);
        assertEquals(1, r.addedA);
        assertEquals(125, e.sizeOf(e.groupOf(p(10, 10, 10))));
        assertFalse(e.isOpen(e.groupOf(p(10, 10, 10))));
        assertTrue(bfsSealed(m, 10, 10, 10));
        assertTrue(e.verify().ok);
    }

    /**
     * A barrier placement on a NON-A passable tunnel cell can close an old A cell's contribution
     * (c: 1 -> 0). The A- shortcut must not skip invalidation just because every toggle is a
     * barrier placement; minus is empty here, so it must fall back to full invalidation.
     */
    @Test
    void placementOnNonATunnelCellStillInvalidatesSurvivingNeighbourCache() {
        BinaryStarMap m = new BinaryStarMap(16, 16, 16);
        carve(m, 4, 8, 4, 8, 4, 8);              // 5^3 room
        for (int x = 9; x < 16; x++) {           // tunnel from (9,6,6) to boundary
            m.setBarrier(x, 6, 6, false);
        }
        m.rebuildSummariesFromPages();
        SealEngine e = new SealEngine(m);
        e.rebuildIndexFromMap();
        // (4,7,6) is off the tunnel axis: it stays A and its group is open through the tunnel.
        int g = e.groupOf(p(4, 7, 6));
        assertTrue(e.isOpen(g));
        // Close the tunnel at (9,6,6). It was passable non-A, so minus is empty.
        SealEngine.BatchResult r = e.applyChanges(List.of(SealEngine.EngineChange.barrier(9, 6, 6)));
        assertEquals(1, r.actualToggles);
        assertTrue(bfsSealed(m, 4, 6, 6), "closing the only tunnel must seal the room");
        assertFalse(e.isOpen(e.groupOf(p(4, 7, 6))), "stale c(p)=1 must be invalidated to 0");
        assertTrue(e.verify().ok);
    }

    /** D-06: out-of-domain coordinates never alias real A cells and never throw. */
    @Test
    void d06OutOfDomainQueriesAreSafe() {
        BinaryStarMap m = new BinaryStarMap(16, 16, 16);
        carve(m, 4, 6, 4, 6, 4, 6);
        m.rebuildSummariesFromPages();
        SealEngine e = new SealEngine(m);
        e.rebuildIndexFromMap();
        assertTrue(e.isA(5, 5, 5));
        assertEquals(0, e.groupOf(5, 5, 5));
        assertFalse(e.isA(1029, 5, 5));
        assertEquals(-1, e.groupOf(1029, 5, 5));
        assertFalse(e.isA(-1, 5, 5));
        assertEquals(-1, e.groupOf(-1, 5, 5));
        assertFalse(e.isA(16, 5, 5));
        assertEquals(-1, e.groupOf(16, 5, 5));
        long valid = p(5, 5, 5);
        assertFalse(e.isA(valid | (1L << 32)));
        assertEquals(-1, e.groupOf(valid | (1L << 32)));
        assertFalse(e.isA(Long.MIN_VALUE));
        assertEquals(-1, e.groupOf(Long.MIN_VALUE));
        assertEquals(0, e.groupsTouching(-1).length);
        assertFalse(e.isA(0, 0, 0));
        assertTrue(e.isA(5, 5, 5));
    }

    /** D-07: duplicates are normalized by last-write-wins and counted per distinct changed cell. */
    @Test
    void d07DuplicateAndContradictoryChangesUseLastWriteWins() {
        BinaryStarMap m = new BinaryStarMap(16, 16, 16);
        m.resetAllPassable();
        SealEngine e = new SealEngine(m);
        e.rebuildIndexFromMap();
        // last target is barrier -> final barrier; only one distinct cell actually changes
        SealEngine.BatchResult r = e.applyChanges(List.of(
                SealEngine.EngineChange.barrier(5, 5, 5),
                SealEngine.EngineChange.passable(5, 5, 5),
                SealEngine.EngineChange.barrier(5, 5, 5)));
        assertTrue(m.isBarrier(5, 5, 5));
        assertEquals(1, r.actualToggles);
        assertEquals(3, r.changes);
        assertTrue(e.verify().ok);

        // last target is passable (equals initial) -> nothing toggles
        SealEngine.BatchResult r2 = e.applyChanges(List.of(
                SealEngine.EngineChange.barrier(5, 6, 5),
                SealEngine.EngineChange.passable(5, 6, 5)));
        assertFalse(m.isBarrier(5, 6, 5));
        assertEquals(0, r2.actualToggles);
        assertEquals(2, r2.changes);

        // duplicate identical target -> one distinct toggle
        SealEngine.BatchResult r3 = e.applyChanges(List.of(
                SealEngine.EngineChange.barrier(5, 6, 5),
                SealEngine.EngineChange.barrier(5, 6, 5)));
        assertTrue(m.isBarrier(5, 6, 5));
        assertEquals(1, r3.actualToggles);
        assertTrue(e.verify().ok);
    }

    /** P-01: all-solid and all-passable baselines have no A and must not scan the whole volume. */
    @Test
    void p01ZeroResultBaselinesDoNotScanWholeVolume() {
        BinaryStarMap solid = new BinaryStarMap(1024, 1024, 1024);
        SealEngine es = new SealEngine(solid);
        assertTimeout(Duration.ofSeconds(3), es::rebuildIndexFromMap);
        assertEquals(0, es.aCount());
        assertEquals(0, es.activeGroups());
        assertTrue(es.verify().ok);

        BinaryStarMap open = new BinaryStarMap(256, 256, 256);
        open.resetAllPassable();
        SealEngine eo = new SealEngine(open);
        assertTimeout(Duration.ofSeconds(3), eo::rebuildIndexFromMap);
        assertEquals(0, eo.aCount());
        assertTrue(eo.verify().ok);
    }

    /** P-02 sanity: many groups, unrelated boundary toggle keeps exact state. */
    @Test
    void p02ManyGroupsUnrelatedBoundaryToggleStaysExact() {
        BinaryStarMap m = new BinaryStarMap(128, 128, 128);
        for (int y = 4; y < 124; y += 4) {
            for (int z = 4; z < 124; z += 4) {
                for (int x = 4; x < 124; x += 4) {
                    m.setBarrier(x, y, z, false); // isolated single-A cells
                }
            }
        }
        m.rebuildSummariesFromPages();
        SealEngine e = new SealEngine(m);
        e.rebuildIndexFromMap();
        int a0 = e.aCount();
        int g0 = e.activeGroups();
        assertEquals(30 * 30 * 30, g0);
        // corner cell: air at (0,1,1) is not star-closed (domain boundary is open) and is unrelated
        SealEngine.BatchResult r = e.applyChanges(List.of(SealEngine.EngineChange.passable(0, 1, 1)));
        assertEquals(1, r.actualToggles);
        assertEquals(a0, e.aCount());
        assertEquals(g0, e.activeGroups());
        assertTrue(e.verify().ok);
    }
}
