package dev.starbeam.engine;

import org.junit.jupiter.api.Test;

import java.util.List;

import static dev.starbeam.engine.EngineTestSupport.*;
import static org.junit.jupiter.api.Assertions.*;

/** Domain-boundary semantics: W is a single 1024^3 window with open vacuum outside. */
class SealEngineBoundaryTest {

    @Test
    void barriersNeverWrapAcrossOppositeFaces() {
        SealEngine e = empty();
        // A barrier at x=0 must not be seen from x=1023 (the old packed-offset wrap bug).
        e.applyChanges(List.of(SealEngine.EngineChange.barrier(0, 5, 5)));
        // -X from x=1023 exits the domain -> MISS; +X from x=0 exits -> MISS
        assertFalse((e.map().columnMask(1023, 5, 5) & 1) != 0, "+X from x=1023 must not wrap to barrier at x=0");
        assertFalse((e.map().columnMask(0, 5, 5) & 2) != 0, "-X from x=0 must not wrap to barrier at x=1023");
        assertTrue(e.map().isBarrier(0, 5, 5));
        assertFalse(e.map().isBarrier(1023, 5, 5));
        // x=1..1023 are passable with no barrier in +X; the ray ends at the boundary.
        assertEquals(-1, e.map().nearestBarrierDistance(0, 5, 5, 0));
    }

    @Test
    void boundaryAirCannotBeStarClosed_becauseOutsideIsOpenVacuum() {
        SealEngine e = empty();
        // Surround (0,5,5) with barriers in-domain; the -X ray still exits the domain => not A.
        e.applyChanges(List.of(
                SealEngine.EngineChange.barrier(0, 6, 5), SealEngine.EngineChange.barrier(0, 4, 5),
                SealEngine.EngineChange.barrier(0, 5, 6), SealEngine.EngineChange.barrier(0, 5, 4),
                SealEngine.EngineChange.barrier(1, 5, 5),
                SealEngine.EngineChange.barrier(0, 5, 5)
        ));
        assertFalse(e.isA(p(0, 5, 5)), "a boundary cell can never be star-closed under open boundary");
        assertTrue(e.map().isBarrier(0, 5, 5));
        // An interior cell 1 is still open: -X is barrier at 0, +X? no barrier after 2 unless added.
        assertFalse(e.isA(p(1, 5, 5)));
    }

    @Test
    void nearBoundaryInteriorCellCanBeStarClosed() {
        SealEngine e = empty();
        // x=1 surrounded by barriers at x=0 and x=2 plus four side barriers => A={1}.
        e.applyChanges(List.of(
                SealEngine.EngineChange.barrier(0, 5, 5),
                SealEngine.EngineChange.barrier(2, 5, 5),
                SealEngine.EngineChange.barrier(1, 4, 5),
                SealEngine.EngineChange.barrier(1, 6, 5),
                SealEngine.EngineChange.barrier(1, 5, 4),
                SealEngine.EngineChange.barrier(1, 5, 6)
        ));
        assertEquals(1, e.aCount());
        assertTrue(e.isA(p(1, 5, 5)));
        assertEquals(1, e.groupIds().size());
        assertFalse(e.isOpen(e.groupIds().get(0)));
        assertEquals(63, e.map().columnMask(1, 5, 5));
    }

    @Test
    void raySegmentsAtBoundaryStopAtBoundary() {
        SealEngine e = empty();
        int[][] seg = e.map().raySegments(0, 5, 5);
        // -X has no in-domain cells; +X is passable to the boundary (1023 cells, offsets 1..1023)
        assertEquals(-1, seg[1][0]);
        assertEquals(1, seg[0][0]);
        assertEquals(1023, seg[0][1]);
        int[][] seg2 = e.map().raySegments(1023, 5, 5);
        assertEquals(-1, seg2[0][0]);
        assertEquals(1, seg2[1][0]);
        assertEquals(1023, seg2[1][1]);
    }

    @Test
    void pagesReturnToCanonicalUniformState() {
        BinaryStarMap m = new BinaryStarMap();
        m.resetAllPassable();
        int pi = ((500 >>> 4) << 12) | ((500 >>> 4) << 6) | (500 >>> 4);
        m.setBarrier(500, 500, 500, true);
        assertEquals(BinaryStarMap.MIXED, m.pageStateAt(pi));
        m.setBarrier(500, 500, 500, false);
        assertEquals(BinaryStarMap.ALL_PASSABLE, m.pageStateAt(pi));
        m.setBarrier(500, 500, 500, true);
        assertEquals(BinaryStarMap.MIXED, m.pageStateAt(pi));
        assertEquals(1, m.barrierCount());
    }
}
