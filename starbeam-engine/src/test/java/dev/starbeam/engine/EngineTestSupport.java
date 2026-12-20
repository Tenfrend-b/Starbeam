package dev.starbeam.engine;

import dev.starbeam.engine.SealEngine.EngineChange;

import java.util.ArrayList;
import java.util.List;

final class EngineTestSupport {
    private EngineTestSupport() {
    }

    static SealEngine empty() {
        BinaryStarMap map = new BinaryStarMap();
        map.resetAllPassable();
        SealEngine e = new SealEngine(map);
        e.rebuildIndexFromMap();
        return e;
    }

    static SealEngine fromBarriers(int[][] barriers) {
        SealEngine e = empty();
        List<EngineChange> cs = new ArrayList<>();
        for (int[] b : barriers) {
            cs.add(EngineChange.barrier(b[0], b[1], b[2]));
        }
        e.applyChanges(cs);
        assertOk(e);
        return e;
    }

    static void setBarrier(SealEngine e, int x, int y, int z) {
        e.applyChanges(List.of(EngineChange.barrier(x, y, z)));
        assertOk(e);
    }

    static void setPassable(SealEngine e, int x, int y, int z) {
        e.applyChanges(List.of(EngineChange.passable(x, y, z)));
        assertOk(e);
    }

    static void setBatch(SealEngine e, List<EngineChange> changes) {
        e.applyChanges(changes);
        assertOk(e);
    }

    static void assertOk(SealEngine e) {
        SealEngine.Verification v = e.verify();
        if (!v.ok) {
            throw new AssertionError("engine verification failed: " + v);
        }
        long[] oracle = e.oraclePartition();
        long[] cur = e.currentPartition();
        if (!java.util.Arrays.equals(oracle, cur)) {
            throw new AssertionError("partition differs from BFS oracle: cur=" + java.util.Arrays.toString(cur)
                    + " oracle=" + java.util.Arrays.toString(oracle));
        }
    }

    static void assertSealed(SealEngine e, long... expectedA) {
        if (expectedA.length > 0 && e.aCount() != expectedA.length) {
            throw new AssertionError("A count " + e.aCount() + " expected " + expectedA.length);
        }
        for (long p : expectedA) {
            if (!e.isA(p)) {
                throw new AssertionError("expected A cell " + p);
            }
        }
        for (int g : e.groupIds()) {
            if (e.isOpen(g)) {
                throw new AssertionError("group " + g + " should be SEALED");
            }
        }
    }

    static long p(int x, int y, int z) {
        return BinaryStarMap.pack(x, y, z);
    }

    /** Adds the six barrier neighbours of p. */
    static List<EngineChange> sixNeighboursBarrier(int x, int y, int z) {
        List<EngineChange> cs = new ArrayList<>();
        for (int d = 0; d < 6; d++) {
            long n = BinaryStarMap.offset(BinaryStarMap.pack(x, y, z), d);
            cs.add(EngineChange.barrier(BinaryStarMap.px(n), BinaryStarMap.py(n), BinaryStarMap.pz(n)));
        }
        return cs;
    }
}
