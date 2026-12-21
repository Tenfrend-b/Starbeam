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

    /** Builds a baseline by writing barriers straight into the map, then indexes it from the map. */
    static BinaryStarMap mapWithBarriers(int[][] barriers) {
        BinaryStarMap map = new BinaryStarMap();
        map.resetAllPassable();
        for (int[] b : barriers) {
            map.setBarrier(b[0], b[1], b[2], true);
        }
        return map;
    }

    /**
     * A shape exercising all 1.1 page states:
     * <ul>
     *   <li>Room A: 20^3 shell at origin with an internal wall x=8 inside page 0 -> MULTI page
     *       (2 local comps, same group) plus partial SINGLE pages; group A = 5607.</li>
     *   <li>Room B: 20^3 shell at base 24 -> groups of 5832; its page (1,1,1) also holds 8 isolated
     *       tiny singletons -> 10 local comps -> COMPLEX page.</li>
     *   <li>Room C: 5^3 shell at base 48 -> tiny group (27) whose only page is SKIPPED.</li>
     * </ul>
     */
    static BinaryStarMap archiveStressMap() {
        BinaryStarMap map = new BinaryStarMap();
        map.resetAllPassable();
        // Room A: shell 0..19, interior 1..18.
        for (int x = 0; x <= 19; x++) {
            for (int y = 0; y <= 19; y++) {
                for (int z = 0; z <= 19; z++) {
                    boolean shell = x == 0 || x == 19 || y == 0 || y == 19 || z == 0 || z == 19;
                    if (shell) {
                        map.setBarrier(x, y, z, true);
                    }
                }
            }
        }
        // Internal wall inside page (0,0,0): x=8, local y/z 1..15. Connects around at y=16..18.
        for (int y = 1; y <= 15; y++) {
            for (int z = 1; z <= 15; z++) {
                map.setBarrier(8, y, z, true);
            }
        }
        // Room B: shell 24..43, interior 25..42.
        for (int x = 24; x <= 43; x++) {
            for (int y = 24; y <= 43; y++) {
                for (int z = 24; z <= 43; z++) {
                    boolean shell = x == 24 || x == 43 || y == 24 || y == 43 || z == 24 || z == 43;
                    if (shell) {
                        map.setBarrier(x, y, z, true);
                    }
                }
            }
        }
        // Eight isolated tiny singletons in page (1,1,1), walled on all six sides.
        int[] cs = {20, 22};
        for (int cx : cs) {
            for (int cy : cs) {
                for (int cz : cs) {
                    map.setBarrier(cx + 1, cy, cz, true);
                    map.setBarrier(cx - 1, cy, cz, true);
                    map.setBarrier(cx, cy + 1, cz, true);
                    map.setBarrier(cx, cy - 1, cz, true);
                    map.setBarrier(cx, cy, cz + 1, true);
                    map.setBarrier(cx, cy, cz - 1, true);
                }
            }
        }
        // Room C: shell 48..52, interior 49..51 (27 cells).
        for (int x = 48; x <= 52; x++) {
            for (int y = 48; y <= 52; y++) {
                for (int z = 48; z <= 52; z++) {
                    boolean shell = x == 48 || x == 52 || y == 48 || y == 52 || z == 48 || z == 52;
                    if (shell) {
                        map.setBarrier(x, y, z, true);
                    }
                }
            }
        }
        return map;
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

    /** A solid shell cube [base, base+side-1]^3; interior is a single A room of (side-2)^3 cells. */
    static BinaryStarMap roomMap(int side, int base) {
        BinaryStarMap map = new BinaryStarMap();
        map.resetAllPassable();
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
        return map;
    }

    /** Baseline-indexed engine for a single room shell (lazy: no page topology built yet). */
    static SealEngine roomEngine(int side, int base) {
        SealEngine e = new SealEngine(roomMap(side, base));
        e.rebuildIndexFromMap();
        return e;
    }

    static List<EngineChange> roomShell(int side, int base) {
        List<EngineChange> cs = new ArrayList<>();
        for (int x = base; x < base + side; x++) {
            for (int y = base; y < base + side; y++) {
                for (int z = base; z < base + side; z++) {
                    boolean shell = x == base || x == base + side - 1
                            || y == base || y == base + side - 1
                            || z == base || z == base + side - 1;
                    if (shell) {
                        cs.add(EngineChange.barrier(x, y, z));
                    }
                }
            }
        }
        return cs;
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
