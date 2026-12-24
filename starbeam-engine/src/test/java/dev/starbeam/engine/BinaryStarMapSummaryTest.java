package dev.starbeam.engine;

import org.junit.jupiter.api.Test;

import java.time.Duration;
import java.util.Arrays;
import java.util.Random;

import static org.junit.jupiter.api.Assertions.*;

/**
 * D-03 regression coverage for {@link BinaryStarMap} root line summaries.
 *
 * <p>The map defaults to an all-barrier domain, so the constructor must initialise every line
 * summary to [0, size-1] (not the empty 1024/-1 sentinel). Incremental {@code setBarrier}
 * maintenance, resets, bulk {@code installPages} and page canonicalisation must all keep the
 * summaries identical to what {@code rebuildSummariesFromPages()} would derive from the pages.</p>
 */
class BinaryStarMapSummaryTest {
    private static final int EMPTY_MIN = 1024;
    private static final int EMPTY_MAX = -1;

    private static long p(int x, int y, int z) {
        return BinaryStarMap.pack(x, y, z);
    }

    private static void carveCube(BinaryStarMap m, int x0, int y0, int z0) {
        for (int x = x0; x < x0 + 3; x++) {
            for (int y = y0; y < y0 + 3; y++) {
                for (int z = z0; z < z0 + 3; z++) {
                    assertTrue(m.setBarrier(x, y, z, false),
                            "cell " + x + "," + y + "," + z + " must start as a barrier");
                }
            }
        }
    }

    /**
     * Indexes the current map (without any summary rebuild) and asserts that the 3^3 cavity at
     * the given base is a single sealed group of 27 A cells.
     */
    private static void assertSealedCavity(BinaryStarMap m, int x0, int y0, int z0, String context) {
        int cx = x0 + 1, cy = y0 + 1, cz = z0 + 1;
        assertTrue(m.isPassable(cx, cy, cz), context + ": cavity centre must be passable");
        assertTrue(m.allSixHit(cx, cy, cz), context + ": cavity centre must have all six hits");
        assertEquals(63, m.columnMask(cx, cy, cz), context + ": cavity centre column mask");
        assertTrue(m.isStarClosed(cx, cy, cz), context + ": cavity centre must be star-closed");
        SealEngine e = new SealEngine(m);
        e.rebuildIndexFromMap();
        assertEquals(27, e.aCount(), context + ": A count");
        assertEquals(1, e.groupIds().size(), context + ": group count");
        assertEquals(1, e.activeGroups(), context + ": active groups");
        for (int x = x0; x <= x0 + 2; x++) {
            for (int y = y0; y <= y0 + 2; y++) {
                for (int z = z0; z <= z0 + 2; z++) {
                    assertTrue(e.isA(p(x, y, z)), context + ": expected A cell " + x + "," + y + "," + z);
                }
            }
        }
        int g = e.groupOf(cx, cy, cz);
        assertTrue(g >= 0, context + ": cavity centre must belong to a group");
        assertFalse(e.isOpen(g), context + ": single 3x3x3 cavity must be SEALED");
    }

    private static void assertAllPages(BinaryStarMap m, byte expected) {
        for (int pi = 0; pi < m.pagesTotal(); pi++) {
            byte actual = m.pageStateAt(pi);
            if (actual != expected) {
                fail("page " + pi + " state=" + actual + " expected=" + expected);
            }
            if (expected != BinaryStarMap.MIXED && m.mixedWordsReadOnly(pi) != null) {
                fail("page " + pi + " still owns mixed words in state " + actual);
            }
        }
    }

    private static void assertFullBarrierSummary(BinaryStarMap m) {
        int sx = m.sizeX(), sy = m.sizeY(), sz = m.sizeZ();
        for (int y = 0; y < sy; y++) {
            for (int z = 0; z < sz; z++) {
                if (m.minX(y, z) != 0 || m.maxX(y, z) != sx - 1) {
                    fail("expected full barrier X line (y=" + y + ", z=" + z + "), got ["
                            + m.minX(y, z) + ", " + m.maxX(y, z) + "]");
                }
            }
        }
        for (int x = 0; x < sx; x++) {
            for (int z = 0; z < sz; z++) {
                if (m.minY(x, z) != 0 || m.maxY(x, z) != sy - 1) {
                    fail("expected full barrier Y line (x=" + x + ", z=" + z + "), got ["
                            + m.minY(x, z) + ", " + m.maxY(x, z) + "]");
                }
            }
        }
        for (int x = 0; x < sx; x++) {
            for (int y = 0; y < sy; y++) {
                if (m.minZ(x, y) != 0 || m.maxZ(x, y) != sz - 1) {
                    fail("expected full barrier Z line (x=" + x + ", y=" + y + "), got ["
                            + m.minZ(x, y) + ", " + m.maxZ(x, y) + "]");
                }
            }
        }
    }

    private static void assertNoBarrierSummary(BinaryStarMap m) {
        int sx = m.sizeX(), sy = m.sizeY(), sz = m.sizeZ();
        for (int y = 0; y < sy; y++) {
            for (int z = 0; z < sz; z++) {
                if (m.minX(y, z) != EMPTY_MIN || m.maxX(y, z) != EMPTY_MAX) {
                    fail("expected empty X line (y=" + y + ", z=" + z + "), got ["
                            + m.minX(y, z) + ", " + m.maxX(y, z) + "]");
                }
            }
        }
        for (int x = 0; x < sx; x++) {
            for (int z = 0; z < sz; z++) {
                if (m.minY(x, z) != EMPTY_MIN || m.maxY(x, z) != EMPTY_MAX) {
                    fail("expected empty Y line (x=" + x + ", z=" + z + "), got ["
                            + m.minY(x, z) + ", " + m.maxY(x, z) + "]");
                }
            }
        }
        for (int x = 0; x < sx; x++) {
            for (int y = 0; y < sy; y++) {
                if (m.minZ(x, y) != EMPTY_MIN || m.maxZ(x, y) != EMPTY_MAX) {
                    fail("expected empty Z line (x=" + x + ", y=" + y + "), got ["
                            + m.minZ(x, y) + ", " + m.maxZ(x, y) + "]");
                }
            }
        }
    }

    private static long[][] copyMixed(BinaryStarMap m) {
        long[][] out = new long[m.pagesTotal()][];
        for (int pi = 0; pi < m.pagesTotal(); pi++) {
            long[] words = m.mixedWordsReadOnly(pi);
            if (words != null) {
                out[pi] = words.clone();
            }
        }
        return out;
    }

    /**
     * Snapshots the incremental summary, calls {@code rebuildSummariesFromPages()} and asserts
     * that the rebuild derives exactly the same extents, column masks and allSixHit values.
     */
    private static void assertIncrementalMatchesRebuild(BinaryStarMap m, String context) {
        LineSummarySnapshot expected = LineSummarySnapshot.capture(m);
        int sx = m.sizeX(), sy = m.sizeY(), sz = m.sizeZ();
        int sampleCount = 24;
        int[][] cells = new int[sampleCount][3];
        int[] masks = new int[sampleCount];
        boolean[] six = new boolean[sampleCount];
        for (int i = 0; i < sampleCount; i++) {
            cells[i][0] = (i * 37 + 11) % sx;
            cells[i][1] = (i * 53 + 7) % sy;
            cells[i][2] = (i * 71 + 3) % sz;
            masks[i] = m.columnMask(cells[i][0], cells[i][1], cells[i][2]);
            six[i] = m.allSixHit(cells[i][0], cells[i][1], cells[i][2]);
        }
        m.rebuildSummariesFromPages();
        expected.assertMatches(m, context + " (incremental vs rebuildSummariesFromPages)");
        for (int i = 0; i < sampleCount; i++) {
            int x = cells[i][0], y = cells[i][1], z = cells[i][2];
            assertEquals(masks[i], m.columnMask(x, y, z),
                    context + ": columnMask changed after rebuild at " + x + "," + y + "," + z);
            assertEquals(six[i], m.allSixHit(x, y, z),
                    context + ": allSixHit changed after rebuild at " + x + "," + y + "," + z);
        }
    }

    /** Immutable snapshot of every root line extent; used to compare maps or before/after rebuild. */
    private record LineSummarySnapshot(int sx, int sy, int sz,
                                       int[] minX, int[] maxX,
                                       int[] minY, int[] maxY,
                                       int[] minZ, int[] maxZ) {
        static LineSummarySnapshot capture(BinaryStarMap m) {
            int sx = m.sizeX(), sy = m.sizeY(), sz = m.sizeZ();
            int[] minX = new int[sy * sz];
            int[] maxX = new int[sy * sz];
            for (int y = 0; y < sy; y++) {
                for (int z = 0; z < sz; z++) {
                    int i = y * sz + z;
                    minX[i] = m.minX(y, z);
                    maxX[i] = m.maxX(y, z);
                }
            }
            int[] minY = new int[sx * sz];
            int[] maxY = new int[sx * sz];
            for (int x = 0; x < sx; x++) {
                for (int z = 0; z < sz; z++) {
                    int i = x * sz + z;
                    minY[i] = m.minY(x, z);
                    maxY[i] = m.maxY(x, z);
                }
            }
            int[] minZ = new int[sx * sy];
            int[] maxZ = new int[sx * sy];
            for (int x = 0; x < sx; x++) {
                for (int y = 0; y < sy; y++) {
                    int i = x * sy + y;
                    minZ[i] = m.minZ(x, y);
                    maxZ[i] = m.maxZ(x, y);
                }
            }
            return new LineSummarySnapshot(sx, sy, sz, minX, maxX, minY, maxY, minZ, maxZ);
        }

        void assertMatches(BinaryStarMap m, String context) {
            assertEquals(sx, m.sizeX(), context + ": sizeX");
            assertEquals(sy, m.sizeY(), context + ": sizeY");
            assertEquals(sz, m.sizeZ(), context + ": sizeZ");
            for (int y = 0; y < sy; y++) {
                for (int z = 0; z < sz; z++) {
                    int i = y * sz + z;
                    if (m.minX(y, z) != minX[i] || m.maxX(y, z) != maxX[i]) {
                        fail(context + ": X line (y=" + y + ", z=" + z + ") expected ["
                                + minX[i] + ", " + maxX[i] + "] actual ["
                                + m.minX(y, z) + ", " + m.maxX(y, z) + "]");
                    }
                }
            }
            for (int x = 0; x < sx; x++) {
                for (int z = 0; z < sz; z++) {
                    int i = x * sz + z;
                    if (m.minY(x, z) != minY[i] || m.maxY(x, z) != maxY[i]) {
                        fail(context + ": Y line (x=" + x + ", z=" + z + ") expected ["
                                + minY[i] + ", " + maxY[i] + "] actual ["
                                + m.minY(x, z) + ", " + m.maxY(x, z) + "]");
                    }
                }
            }
            for (int x = 0; x < sx; x++) {
                for (int y = 0; y < sy; y++) {
                    int i = x * sy + y;
                    if (m.minZ(x, y) != minZ[i] || m.maxZ(x, y) != maxZ[i]) {
                        fail(context + ": Z line (x=" + x + ", y=" + y + ") expected ["
                                + minZ[i] + ", " + maxZ[i] + "] actual ["
                                + m.minZ(x, y) + ", " + m.maxZ(x, y) + "]");
                    }
                }
            }
        }
    }

    // ------------------------------------------------------------------
    // default constructor / all-barrier baseline
    // ------------------------------------------------------------------

    @Test
    void defaultConstructor_initialisesAllBarrierSummary() {
        BinaryStarMap m = new BinaryStarMap();
        assertEquals(BinaryStarMap.SIZE, m.sizeX());
        assertEquals(BinaryStarMap.SIZE, m.sizeY());
        assertEquals(BinaryStarMap.SIZE, m.sizeZ());
        assertEquals(1024L * 1024 * 1024, m.totalCells());
        assertEquals(m.totalCells(), m.barrierCount());
        assertEquals(0, m.passableCount());
        assertFullBarrierSummary(m);
        assertAllPages(m, BinaryStarMap.ALL_BARRIER);

        int[][] interior = {{1, 1, 1}, {5, 6, 7}, {512, 512, 512}, {1022, 1022, 1022}};
        for (int[] c : interior) {
            int x = c[0], y = c[1], z = c[2];
            assertTrue(m.isBarrier(x, y, z));
            assertTrue(m.allSixHit(x, y, z), "allSixHit at " + x + "," + y + "," + z);
            assertEquals(63, m.columnMask(x, y, z), "columnMask at " + x + "," + y + "," + z);
            assertEquals(0, m.minX(y, z));
            assertEquals(1023, m.maxX(y, z));
            assertEquals(0, m.minY(x, z));
            assertEquals(1023, m.maxY(x, z));
            assertEquals(0, m.minZ(x, y));
            assertEquals(1023, m.maxZ(x, y));
            assertFalse(m.isStarClosed(x, y, z), "barrier cells are never A");
        }
        // Boundary cells only have barriers on the inward side.
        assertEquals(21, m.columnMask(0, 0, 0));
        assertFalse(m.allSixHit(0, 0, 0));
        assertFalse(m.isStarClosed(0, 0, 0));
    }

    @Test
    void defaultLargeMap_carvedCavityKeepsFullBarrierExtents() {
        BinaryStarMap m = new BinaryStarMap();
        carveCube(m, 100, 200, 300);
        assertEquals(0, m.minX(201, 301));
        assertEquals(1023, m.maxX(201, 301));
        assertTrue(m.allSixHit(101, 201, 301));
        assertEquals(63, m.columnMask(101, 201, 301));
        assertTrue(m.isStarClosed(101, 201, 301));
        assertEquals(m.totalCells() - 27, m.barrierCount());
        assertIncrementalMatchesRebuild(m, "default 1024^3 with a 3^3 cavity");
    }

    @Test
    void freshDefaultMap_carvedCavityIndexesAsSealedWithoutSummaryRebuild() {
        BinaryStarMap m = new BinaryStarMap(16, 16, 16);
        carveCube(m, 4, 4, 4);

        assertEquals(4096L - 27, m.barrierCount());
        assertEquals(27, m.passableCount());
        // Every line through the cavity still has barriers at both domain ends.
        assertEquals(0, m.minX(5, 5));
        assertEquals(15, m.maxX(5, 5));
        assertEquals(0, m.minY(5, 5));
        assertEquals(15, m.maxY(5, 5));
        assertEquals(0, m.minZ(5, 5));
        assertEquals(15, m.maxZ(5, 5));
        // No rebuildSummariesFromPages() call: indexing uses the incrementally maintained summary.
        assertSealedCavity(m, 4, 4, 4, "fresh default 16^3 cavity");
    }

    @Test
    void defaultConstructor_carvedCavityRebuildsAsSealedWithoutSummaryRebuild() {
        BinaryStarMap m = new BinaryStarMap(); // 1024^3 all-barrier constructor default
        carveCube(m, 4, 4, 4);
        assertEquals(0, m.minX(5, 5));
        assertEquals(1023, m.maxX(5, 5));
        assertTrue(m.isStarClosed(5, 5, 5));
        // Direct indexing of the default map, with no rebuildSummariesFromPages() call.
        assertSealedCavity(m, 4, 4, 4, "default 1024^3 cavity");
    }

    // ------------------------------------------------------------------
    // reset paths
    // ------------------------------------------------------------------

    @Test
    void resetAllBarrier_restoresSummaryAndCarvedCavityIndexesAsSealed() {
        BinaryStarMap m = new BinaryStarMap(16, 16, 16);
        carveCube(m, 4, 4, 4);
        m.resetAllPassable();
        assertFalse(m.setBarrier(3, 7, 9, true), "setBarrier returns the previous (passable) state");
        m.resetAllBarrier();

        assertEquals(m.totalCells(), m.barrierCount());
        assertEquals(0, m.passableCount());
        assertAllPages(m, BinaryStarMap.ALL_BARRIER);
        assertFullBarrierSummary(m);
        assertTrue(m.isBarrier(5, 5, 5));
        assertTrue(m.allSixHit(5, 5, 5));
        assertEquals(63, m.columnMask(5, 5, 5));

        carveCube(m, 9, 5, 7);
        assertSealedCavity(m, 9, 5, 7, "resetAllBarrier 16^3 cavity");
    }

    @Test
    void resetAllPassable_clearsBarriersSummaryAndIndex() {
        BinaryStarMap m = new BinaryStarMap(16, 16, 16);
        carveCube(m, 4, 4, 4); // dirty mixed state with many barriers
        m.resetAllPassable();

        assertEquals(0, m.barrierCount());
        assertEquals(m.totalCells(), m.passableCount());
        assertAllPages(m, BinaryStarMap.ALL_PASSABLE);
        assertNoBarrierSummary(m);
        int[][] cells = {{0, 0, 0}, {5, 5, 5}, {15, 15, 15}, {3, 9, 12}};
        for (int[] c : cells) {
            assertTrue(m.isPassable(c[0], c[1], c[2]));
            assertEquals(0, m.columnMask(c[0], c[1], c[2]));
            assertFalse(m.allSixHit(c[0], c[1], c[2]));
            assertFalse(m.isStarClosed(c[0], c[1], c[2]));
        }
        SealEngine e = new SealEngine(m);
        e.rebuildIndexFromMap();
        assertEquals(0, e.aCount());
        assertEquals(0, e.groupIds().size());
        assertEquals(0, e.activeGroups());

        // Adding the first barrier to an all-passable map grows each line from the empty
        // sentinel to the single barrier coordinate; removing it restores the sentinel.
        assertFalse(m.setBarrier(5, 6, 7, true));
        assertEquals(1, m.barrierCount());
        assertEquals(5, m.minX(6, 7));
        assertEquals(5, m.maxX(6, 7));
        assertEquals(6, m.minY(5, 7));
        assertEquals(6, m.maxY(5, 7));
        assertEquals(7, m.minZ(5, 6));
        assertEquals(7, m.maxZ(5, 6));
        assertEquals(32, m.columnMask(5, 6, 8), "barrier at z=7 is on the -Z side of z=8");
        assertEquals(16, m.columnMask(5, 6, 6), "barrier at z=7 is on the +Z side of z=6");

        assertTrue(m.setBarrier(5, 6, 7, false));
        assertEquals(0, m.barrierCount());
        assertEquals(m.totalCells(), m.passableCount());
        assertAllPages(m, BinaryStarMap.ALL_PASSABLE);
        assertNoBarrierSummary(m);
    }

    // ------------------------------------------------------------------
    // non-cubic domains
    // ------------------------------------------------------------------

    @Test
    void nonCubicDomains_initialiseAndMaintainSummaryOnEveryAxis() {
        int[][] dims = {{16, 32, 48}, {48, 16, 16}};
        for (int[] d : dims) {
            int sx = d[0], sy = d[1], sz = d[2];
            String tag = sx + "x" + sy + "x" + sz;
            BinaryStarMap m = new BinaryStarMap(sx, sy, sz);
            assertEquals(sx, m.sizeX(), tag);
            assertEquals(sy, m.sizeY(), tag);
            assertEquals(sz, m.sizeZ(), tag);
            assertEquals((sx / 16) * (sy / 16) * (sz / 16), m.pagesTotal(), tag);
            assertEquals(m.totalCells(), m.barrierCount(), tag);
            assertFullBarrierSummary(m);
            assertTrue(m.allSixHit(5, 5, 5), tag + ": allSixHit at 5,5,5");
            assertEquals(63, m.columnMask(5, 5, 5), tag + ": columnMask at 5,5,5");

            // Carve a cavity that crosses page boundaries along the longer axes.
            int[] base = sx == 48 ? new int[]{14, 5, 5} : new int[]{4, 14, 14};
            carveCube(m, base[0], base[1], base[2]);
            assertSealedCavity(m, base[0], base[1], base[2], tag + " cross-page cavity");
            assertIncrementalMatchesRebuild(m, tag + " after cross-page carve");

            // resetAllBarrier must restore full extents for this exact non-cubic shape.
            m.resetAllBarrier();
            assertFullBarrierSummary(m);
            assertAllPages(m, BinaryStarMap.ALL_BARRIER);
            carveCube(m, 4, 5, 6);
            assertSealedCavity(m, 4, 5, 6, tag + " cavity after resetAllBarrier");

            m.resetAllPassable();
            assertNoBarrierSummary(m);
            assertAllPages(m, BinaryStarMap.ALL_PASSABLE);
        }
    }

    // ------------------------------------------------------------------
    // carve -> fill back
    // ------------------------------------------------------------------

    @Test
    void carveThenFillBack_restoresAllBarrierSummaryAndEmptyIndex() {
        BinaryStarMap m = new BinaryStarMap(32, 32, 32);
        carveCube(m, 4, 4, 4);
        int[][] boundary = {{0, 5, 5}, {31, 5, 5}, {5, 0, 5}, {5, 31, 5}, {5, 5, 0}, {5, 5, 31}};
        for (int[] c : boundary) {
            assertTrue(m.setBarrier(c[0], c[1], c[2], false),
                    "expected barrier at " + Arrays.toString(c));
        }
        // Removing the extreme barriers must rescan and move the line extrema inward.
        assertEquals(1, m.minX(5, 5));
        assertEquals(30, m.maxX(5, 5));
        assertEquals(1, m.minY(5, 5));
        assertEquals(30, m.maxY(5, 5));
        assertEquals(1, m.minZ(5, 5));
        assertEquals(30, m.maxZ(5, 5));
        assertTrue(m.allSixHit(5, 5, 5));
        assertEquals(63, m.columnMask(5, 5, 5));
        assertSealedCavity(m, 4, 4, 4, "carve with boundary openings");
        assertFalse(m.allSixHit(0, 5, 5), "opened boundary cell cannot be star-closed");
        assertFalse(m.isStarClosed(0, 5, 5));
        assertIncrementalMatchesRebuild(m, "after carving cavity and boundary cells");

        for (int[] c : boundary) {
            assertFalse(m.setBarrier(c[0], c[1], c[2], true),
                    "expected passable cell at " + Arrays.toString(c));
        }
        assertEquals(0, m.minX(5, 5));
        assertEquals(31, m.maxX(5, 5));
        assertEquals(0, m.minY(5, 5));
        assertEquals(31, m.maxY(5, 5));
        assertEquals(0, m.minZ(5, 5));
        assertEquals(31, m.maxZ(5, 5));

        for (int x = 4; x <= 6; x++) {
            for (int y = 4; y <= 6; y++) {
                for (int z = 4; z <= 6; z++) {
                    assertFalse(m.setBarrier(x, y, z, true),
                            "cavity cell must be passable before refilling: " + x + "," + y + "," + z);
                }
            }
        }
        assertEquals(m.totalCells(), m.barrierCount());
        assertEquals(0, m.passableCount());
        assertAllPages(m, BinaryStarMap.ALL_BARRIER);
        assertFullBarrierSummary(m);
        assertTrue(m.isBarrier(5, 5, 5));
        assertTrue(m.allSixHit(5, 5, 5));
        assertEquals(63, m.columnMask(5, 5, 5));

        SealEngine e = new SealEngine(m);
        e.rebuildIndexFromMap();
        assertEquals(0, e.aCount());
        assertEquals(0, e.groupIds().size());
        assertEquals(0, e.activeGroups());
    }

    // ------------------------------------------------------------------
    // bulk install
    // ------------------------------------------------------------------

    @Test
    void installPages_rebuildsSummariesForMixedAllPassableAndAllBarrierArchives() {
        BinaryStarMap src = new BinaryStarMap(32, 32, 32);
        // Page (0,0,0) is entirely passable, leaving lines through y,z < 16 with non-trivial minX.
        for (int x = 0; x < 16; x++) {
            for (int y = 0; y < 16; y++) {
                for (int z = 0; z < 16; z++) {
                    assertTrue(src.setBarrier(x, y, z, false));
                }
            }
        }
        carveCube(src, 19, 19, 19); // 3^3 cavity in page (1,1,1)
        assertTrue(src.setBarrier(31, 5, 5, false)); // moves maxX(5,5) from 31 to 30
        assertEquals(16, src.minX(5, 5));
        assertEquals(30, src.maxX(5, 5));
        assertTrue(src.allSixHit(20, 20, 20));
        assertEquals(63, src.columnMask(20, 20, 20));
        LineSummarySnapshot srcSummary = LineSummarySnapshot.capture(src);

        BinaryStarMap dst = new BinaryStarMap(32, 32, 32);
        dst.resetAllPassable();
        assertFalse(dst.setBarrier(1, 2, 3, true)); // destination starts with a different state/summary
        dst.installPages(src.copyPageStates(), copyMixed(src));
        assertEquals(src.barrierCount(), dst.barrierCount());
        assertEquals(src.passableCount(), dst.passableCount());
        assertArrayEquals(src.copyPageStates(), dst.copyPageStates());
        srcSummary.assertMatches(dst, "installPages from mixed source");
        assertIncrementalMatchesRebuild(dst, "installed mixed archive");
        assertSealedCavity(dst, 19, 19, 19, "installed mixed archive");

        // Installing an all-passable archive clears every line summary.
        byte[] allPassable = new byte[dst.pagesTotal()];
        Arrays.fill(allPassable, BinaryStarMap.ALL_PASSABLE);
        long[][] noMixed = new long[dst.pagesTotal()][];
        dst.installPages(allPassable, noMixed);
        assertEquals(0, dst.barrierCount());
        assertEquals(dst.totalCells(), dst.passableCount());
        assertAllPages(dst, BinaryStarMap.ALL_PASSABLE);
        assertNoBarrierSummary(dst);
        assertEquals(0, dst.columnMask(10, 10, 10));
        assertFalse(dst.allSixHit(10, 10, 10));

        // Installing an all-barrier archive restores full [0, size-1] extents.
        byte[] allBarrier = new byte[dst.pagesTotal()]; // zero = ALL_BARRIER
        dst.installPages(allBarrier, noMixed);
        assertEquals(dst.totalCells(), dst.barrierCount());
        assertEquals(0, dst.passableCount());
        assertAllPages(dst, BinaryStarMap.ALL_BARRIER);
        assertFullBarrierSummary(dst);
        assertTrue(dst.allSixHit(10, 10, 10));
        assertEquals(63, dst.columnMask(10, 10, 10));
    }

    @Test
    void installPages_singleMixedPageRebuildsSparseSummary() {
        BinaryStarMap src = new BinaryStarMap(16, 16, 16);
        carveCube(src, 4, 4, 4); // one MIXED page, no ALL_BARRIER page -> sparse rebuild path
        assertEquals(BinaryStarMap.MIXED, src.pageStateAt(0));
        LineSummarySnapshot srcSummary = LineSummarySnapshot.capture(src);

        BinaryStarMap dst = new BinaryStarMap(16, 16, 16);
        dst.installPages(src.copyPageStates(), copyMixed(src));
        assertEquals(src.barrierCount(), dst.barrierCount());
        assertEquals(src.passableCount(), dst.passableCount());
        assertArrayEquals(src.copyPageStates(), dst.copyPageStates());
        assertArrayEquals(src.mixedWordsReadOnly(0), dst.mixedWordsReadOnly(0));
        srcSummary.assertMatches(dst, "installPages single MIXED page");
        assertIncrementalMatchesRebuild(dst, "installed single MIXED page");
        assertSealedCavity(dst, 4, 4, 4, "installed single MIXED page");
    }

    @Test
    void installPages_nonCanonicalUniformMixedPagesStillMatchTheirCounts() {
        BinaryStarMap m = new BinaryStarMap(16, 16, 16);
        byte[] mixedStates = {BinaryStarMap.MIXED};

        // A MIXED page whose PASSABLE bitmap is all zero is logically all-barrier.
        long[][] allBarrierWords = new long[1][];
        allBarrierWords[0] = new long[64];
        m.installPages(mixedStates, allBarrierWords);
        assertEquals(m.totalCells(), m.barrierCount());
        assertEquals(0, m.passableCount());
        assertFullBarrierSummary(m);
        assertTrue(m.isBarrier(5, 5, 5));
        assertEquals(63, m.columnMask(5, 5, 5));
        m.rebuildSummariesFromPages(); // uniform-count fast path must also see a full barrier domain
        assertFullBarrierSummary(m);

        // A MIXED page whose PASSABLE bitmap is all ones is logically all-passable.
        long[][] allPassableWords = new long[1][];
        allPassableWords[0] = new long[64];
        Arrays.fill(allPassableWords[0], -1L);
        m.installPages(mixedStates, allPassableWords);
        assertEquals(0, m.barrierCount());
        assertEquals(m.totalCells(), m.passableCount());
        assertNoBarrierSummary(m);
        assertFalse(m.isBarrier(5, 5, 5));
        assertEquals(0, m.columnMask(5, 5, 5));
        m.rebuildSummariesFromPages();
        assertNoBarrierSummary(m);
    }

    @Test
    void installPages_rejectsInvalidArchivesWithoutMutatingStateOrSummary() {
        BinaryStarMap m = new BinaryStarMap(32, 32, 32);
        carveCube(m, 4, 4, 4);
        assertTrue(m.setBarrier(0, 1, 1, false)); // non-trivial line extents
        long barrierBefore = m.barrierCount();
        long passableBefore = m.passableCount();
        LineSummarySnapshot summaryBefore = LineSummarySnapshot.capture(m);
        byte[] pagesBefore = m.copyPageStates();
        long[][] mixedBefore = copyMixed(m);

        // Wrong page-state array length.
        assertThrows(IllegalArgumentException.class,
                () -> m.installPages(new byte[0], new long[m.pagesTotal()][]));
        // Wrong mixed-page array length.
        assertThrows(IllegalArgumentException.class,
                () -> m.installPages(m.copyPageStates(), new long[0][]));
        // Valid first page followed by an invalid state on the last page: no partial install.
        byte[] badState = m.copyPageStates();
        badState[0] = BinaryStarMap.ALL_PASSABLE;
        badState[badState.length - 1] = 7;
        assertThrows(IllegalArgumentException.class,
                () -> m.installPages(badState, new long[m.pagesTotal()][]));
        // MIXED page with missing words on a later page.
        byte[] withMixed = m.copyPageStates();
        withMixed[0] = BinaryStarMap.MIXED;
        assertThrows(IllegalArgumentException.class,
                () -> m.installPages(withMixed, new long[m.pagesTotal()][]));
        // MIXED page with a short word array.
        long[][] shortWords = new long[m.pagesTotal()][];
        shortWords[0] = new long[63];
        assertThrows(IllegalArgumentException.class, () -> m.installPages(withMixed, shortWords));
        // Valid MIXED first page with 64 words followed by an invalid last state: the word array
        // must not be installed either.
        byte[] mixedThenBad = m.copyPageStates();
        mixedThenBad[0] = BinaryStarMap.MIXED;
        mixedThenBad[mixedThenBad.length - 1] = 7;
        long[][] mixedThenBadWords = new long[m.pagesTotal()][];
        mixedThenBadWords[0] = new long[64];
        Arrays.fill(mixedThenBadWords[0], -1L); // all-passable bitmap, deliberately different
        assertThrows(IllegalArgumentException.class, () -> m.installPages(mixedThenBad, mixedThenBadWords));

        // Page states, mixed words, counts and summaries are all untouched.
        assertArrayEquals(pagesBefore, m.copyPageStates());
        assertEquals(barrierBefore, m.barrierCount());
        assertEquals(passableBefore, m.passableCount());
        summaryBefore.assertMatches(m, "after rejected installs");
        for (int pi = 0; pi < m.pagesTotal(); pi++) {
            if (mixedBefore[pi] == null) {
                assertNull(m.mixedWordsReadOnly(pi), "mixed page " + pi);
            } else {
                assertNotNull(m.mixedWordsReadOnly(pi), "mixed page " + pi);
                assertArrayEquals(mixedBefore[pi], m.mixedWordsReadOnly(pi), "mixed page " + pi);
            }
        }
        // The unchanged map still indexes its sealed cavity correctly.
        assertSealedCavity(m, 4, 4, 4, "after rejected installs");
    }

    // ------------------------------------------------------------------
    // rebuildSummariesFromPages on uniform domains (P-01 count fast path)
    // ------------------------------------------------------------------

    @Test
    void rebuildSummariesFromPages_uniformMapsStayConsistentAndFast() {
        BinaryStarMap m = new BinaryStarMap();
        assertEquals(m.totalCells(), m.barrierCount());
        assertFullBarrierSummary(m);
        assertTimeout(Duration.ofMillis(500), m::rebuildSummariesFromPages,
                "all-barrier 1024^3 rebuild must use the count fast path, not a page walk");
        assertFullBarrierSummary(m);
        assertEquals(63, m.columnMask(512, 512, 512));
        assertTrue(m.allSixHit(512, 512, 512));

        m.resetAllPassable();
        assertEquals(0, m.barrierCount());
        assertNoBarrierSummary(m);
        assertTimeout(Duration.ofMillis(500), m::rebuildSummariesFromPages,
                "all-passable 1024^3 rebuild must use the count fast path, not a page walk");
        assertNoBarrierSummary(m);
        assertEquals(0, m.columnMask(512, 512, 512));
        assertFalse(m.allSixHit(512, 512, 512));

        // resetAllBarrier then rebuild is the other uniform fast path.
        m.resetAllBarrier();
        m.rebuildSummariesFromPages();
        assertFullBarrierSummary(m);

        // Non-cubic uniform domains use the same fast path with per-axis extents.
        for (int[] d : new int[][]{{16, 32, 48}, {48, 16, 16}}) {
            BinaryStarMap c = new BinaryStarMap(d[0], d[1], d[2]);
            c.rebuildSummariesFromPages();
            assertFullBarrierSummary(c);
            c.resetAllPassable();
            c.rebuildSummariesFromPages();
            assertNoBarrierSummary(c);
        }

        // A mixed map must not take the uniform fast path: its extents come from the pages.
        BinaryStarMap mixed = new BinaryStarMap(16, 16, 16);
        carveCube(mixed, 4, 4, 4);
        assertTrue(mixed.setBarrier(0, 5, 5, false));
        assertEquals(1, mixed.minX(5, 5));
        assertEquals(15, mixed.maxX(5, 5));
        assertNotEquals(0L, mixed.barrierCount());
        assertNotEquals(mixed.totalCells(), mixed.barrierCount());
        mixed.rebuildSummariesFromPages();
        assertEquals(1, mixed.minX(5, 5));
        assertEquals(15, mixed.maxX(5, 5));
        assertIncrementalMatchesRebuild(mixed, "uniform fast path does not affect mixed maps");
    }

    // ------------------------------------------------------------------
    // randomized incremental vs rebuild consistency
    // ------------------------------------------------------------------

    @Test
    void incrementalSummariesMatchRebuildOnRandomStates() {
        Random rnd = new Random(0xD03L);
        for (int trial = 0; trial < 3; trial++) {
            String tag = "trial " + trial;
            BinaryStarMap m = new BinaryStarMap(32, 32, 48);
            if (trial == 1) {
                // Every page MIXED with roughly half barriers: rebuild takes the sparse barrier walk.
                for (int x = 0; x < 32; x++) {
                    for (int y = 0; y < 32; y++) {
                        for (int z = 0; z < 48; z++) {
                            m.setBarrier(x, y, z, false);
                        }
                    }
                }
                for (int x = 0; x < 32; x++) {
                    for (int y = 0; y < 32; y++) {
                        for (int z = 0; z < 48; z++) {
                            if (rnd.nextBoolean()) {
                                m.setBarrier(x, y, z, true);
                            }
                        }
                    }
                }
            } else if (trial == 2) {
                m.resetAllPassable(); // sparse: start with no barriers at all
            }
            // trial 0 starts from the default all-barrier constructor state.
            for (int step = 0; step < 360; step++) {
                int op = rnd.nextInt(40);
                if (op == 0) {
                    m.resetAllBarrier();
                } else if (op == 1) {
                    m.resetAllPassable();
                } else {
                    int x = rnd.nextInt(m.sizeX());
                    int y = rnd.nextInt(m.sizeY());
                    int z = rnd.nextInt(m.sizeZ());
                    boolean barrier = rnd.nextInt(3) != 0;
                    m.setBarrier(x, y, z, barrier);
                }
                if (step % 6 == 0 || step == 359) {
                    assertIncrementalMatchesRebuild(m, tag + " step=" + step);
                    assertEquals(m.totalCells(), m.barrierCount() + m.passableCount(),
                            tag + " step=" + step + ": barrier/passable counts must sum to totalCells");
                }
            }
            long actualBarriers = 0;
            for (int x = 0; x < m.sizeX(); x++) {
                for (int y = 0; y < m.sizeY(); y++) {
                    for (int z = 0; z < m.sizeZ(); z++) {
                        if (m.isBarrier(x, y, z)) {
                            actualBarriers++;
                        }
                    }
                }
            }
            assertEquals(actualBarriers, m.barrierCount(), tag + ": barrierCount must match page content");
            assertEquals(m.totalCells() - actualBarriers, m.passableCount(),
                    tag + ": passableCount must match page content");
        }
    }
}
