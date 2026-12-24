package dev.starbeam.engine;

import dev.starbeam.engine.SealEngine.EngineChange;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.List;

import static dev.starbeam.engine.EngineTestSupport.*;
import static org.junit.jupiter.api.Assertions.*;

/** Multi-cell barrier-removal ("break blocks") sealed-verdict fast path. */
class SealEngineBatchBreakFastPathTest {
    private static List<EngineChange> wall20() {
        List<EngineChange> wall = new ArrayList<>();
        for (int y = 1; y <= 18; y++) {
            for (int z = 1; z <= 18; z++) {
                wall.add(EngineChange.barrier(10, y, z));
            }
        }
        return wall;
    }

    private static List<EngineChange> passableWall20() {
        List<EngineChange> out = new ArrayList<>();
        for (EngineChange c : wall20()) {
            out.add(EngineChange.passable(c.x, c.y, c.z));
        }
        return out;
    }

    private static void assertAllVerdicts(SealEngine e) {
        for (int g : e.groupIds()) {
            boolean oracle = e.boundaryOf(g).passable > 0;
            assertEquals(oracle, e.isOpen(g), "isOpen vs boundary oracle for group " + g);
        }
    }

    @Test
    void wholeWallBreakInOneBatchIsProvenSealedAndCached() {
        SealEngine e = roomEngine(20, 0);
        SealEngine.BatchResult rw = e.applyChanges(wall20());
        assertEquals(1, rw.splits);
        for (int g : e.groupIds()) {
            assertTrue(e.verdictCached(g), "all-barrier wall split keeps SEALED cache");
        }
        List<EngineChange> open = passableWall20();
        SealEngine.BatchResult r = e.applyChanges(open);
        assertEquals(324, r.addedA);
        assertEquals(0, r.removedA);
        assertEquals(1, r.groupsAfter);
        assertEquals(1, r.fastBatchBreakSealed, "whole wall break meets the batch fast-negation condition");
        assertEquals(0, r.fastBreakSealed, "not a single-cell break");
        int g = e.groupIds().get(0);
        assertTrue(e.verdictCached(g), "batch fast path must leave a valid cached SEALED verdict");
        assertFalse(e.isOpen(g));
        assertEquals(0, e.boundaryOf(g).passable);
        assertAllVerdicts(e);

        // Close the wall again in one batch: pure barrier placement splits the sealed group into
        // two sealed children and must keep both verdict caches valid (placementBatch inheritance).
        SealEngine.BatchResult rb = e.applyChanges(wall20());
        assertEquals(1, rb.splits);
        assertEquals(2, rb.groupsAfter);
        for (int gx : e.groupIds()) {
            assertTrue(e.verdictCached(gx), "all-barrier split keeps SEALED cache");
            assertEquals(e.boundaryOf(gx).passable > 0, e.isOpen(gx), "verdict " + gx);
        }
        assertOk(e);
    }

    @Test
    void batchBreakOverOpenGroupDoesNotClaimFastSealed() {
        SealEngine e = roomEngine(20, 0);
        assertEquals(1, e.applyChanges(wall20()).splits);
        // Punch a hole through the outer shell on the left side: that side becomes OPEN.
        SealEngine.BatchResult hole = e.applyChanges(List.of(EngineChange.passable(0, 5, 5)));
        assertEquals(9, hole.removedA, "the wall at x=10 truncates the shadow column after 9 cells");
        assertTrue(e.groupIds().stream().anyMatch(e::isOpen), "a hole opens the left side");
        List<EngineChange> open = passableWall20();
        SealEngine.BatchResult r = e.applyChanges(open);
        assertEquals(323, r.addedA,
                "the wall cell in front of the existing hole cannot become A; plus != toggles");
        assertEquals(0, r.fastBatchBreakSealed, "an open adjacent group vetoes the fast SEALED claim");
        assertEquals(1, r.groupsAfter);
        int g = e.groupIds().get(0);
        assertTrue(e.isOpen(g), "room with an outer hole stays OPEN after wall removal");
        assertTrue(e.boundaryOf(g).passable > 0,
                "the outer hole and the non-A wall cell form an open boundary");
        assertAllVerdicts(e);
        assertOk(e);
    }
}
