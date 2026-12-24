package dev.starbeam.engine;

import dev.starbeam.engine.SealEngine.EngineChange;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.List;
import java.util.Random;

import static dev.starbeam.engine.EngineTestSupport.*;
import static org.junit.jupiter.api.Assertions.*;

/** Random differential tests against the independent BFS partition oracle + structural verification. */
class SealEngineRandomTest {

    /** The random edits stay in a 12^3 corner; a 32^3 domain is enough and keeps the deep map oracle fast. */
    private static SealEngine smallEmpty() {
        BinaryStarMap map = new BinaryStarMap(32, 32, 32);
        map.resetAllPassable();
        SealEngine e = new SealEngine(map);
        e.rebuildIndexFromMap();
        return e;
    }

    @Test
    void randomTogglesInSmallRegion_matchOracleAndStructuralInvariants() {
        Random rnd = new Random(0x5EA1BEEFL);
        for (int trial = 0; trial < 25; trial++) {
            SealEngine e = smallEmpty();
            List<EngineChange> initial = new ArrayList<>();
            for (int x = 0; x < 10; x++) {
                for (int y = 0; y < 10; y++) {
                    for (int z = 0; z < 10; z++) {
                        if (rnd.nextInt(100) < 34) {
                            initial.add(EngineChange.barrier(x, y, z));
                        }
                    }
                }
            }
            e.applyChanges(initial);
            assertOk(e);
            for (int step = 0; step < 80; step++) {
                int x = rnd.nextInt(12) - 1;
                int y = rnd.nextInt(12) - 1;
                int z = rnd.nextInt(12) - 1;
                boolean barrier = rnd.nextBoolean();
                try {
                    setBarrierOrPassable(e, x, y, z, barrier);
                    assertOk(e);
                } catch (Throwable t) {
                    throw new AssertionError("trial=" + trial + " step=" + step + " toggle=" + barrier
                            + " at " + x + "," + y + "," + z + ": " + t, t);
                }
            }
        }
    }

    @Test
    void randomAddsAndRemovesAroundOpenRooms() {
        Random rnd = new Random(1234567L);
        for (int trial = 0; trial < 15; trial++) {
            SealEngine e = smallEmpty();
            // A random solid box that contains a carved random cavity: many A cells and tree edges.
            int side = 8;
            List<EngineChange> cs = new ArrayList<>();
            for (int x = 0; x < side; x++) {
                for (int y = 0; y < side; y++) {
                    for (int z = 0; z < side; z++) {
                        boolean shell = x == 0 || x == side - 1 || y == 0 || y == side - 1
                                || z == 0 || z == side - 1;
                        if (shell) {
                            cs.add(EngineChange.barrier(x, y, z));
                        }
                    }
                }
            }
            e.applyChanges(cs);
            assertOk(e);
            for (int step = 0; step < 60; step++) {
                // Toggle one shell cell (may open/close a hole) or an interior cell (may split/shrink A).
                int x, y, z;
                if (rnd.nextBoolean()) {
                    // interior random
                    x = 1 + rnd.nextInt(side - 2);
                    y = 1 + rnd.nextInt(side - 2);
                    z = 1 + rnd.nextInt(side - 2);
                } else {
                    // boundary face random
                    x = rnd.nextInt(side);
                    y = rnd.nextInt(side);
                    z = rnd.nextInt(side);
                    int face = rnd.nextInt(6);
                    switch (face) {
                        case 0 -> x = 0;
                        case 1 -> x = side - 1;
                        case 2 -> y = 0;
                        case 3 -> y = side - 1;
                        case 4 -> z = 0;
                        default -> z = side - 1;
                    }
                }
                boolean barrier = rnd.nextBoolean();
                try {
                    setBarrierOrPassable(e, x, y, z, barrier);
                    assertOk(e);
                } catch (Throwable t) {
                    throw new AssertionError("trial=" + trial + " step=" + step + " toggle=" + barrier
                            + " at " + x + "," + y + "," + z + ": " + t, t);
                }
            }
        }
    }

    private static void setBarrierOrPassable(SealEngine e, int x, int y, int z, boolean barrier) {
        e.applyChanges(List.of(barrier ? EngineChange.barrier(x, y, z) : EngineChange.passable(x, y, z)));
        SealEngine.Verification v = e.verify();
        assertTrue(v.ok, () -> "verify failed: " + v);
        long[] oracle = e.oraclePartition();
        long[] cur = e.currentPartition();
        assertArrayEquals(oracle, cur, "partition differs from oracle after toggle " + barrier + " at " + x + "," + y + "," + z);
    }
}
