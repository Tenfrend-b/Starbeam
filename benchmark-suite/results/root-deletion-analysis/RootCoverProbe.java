import dev.starbeam.engine.BinaryStarMap;
import dev.starbeam.engine.SealEngine;
import dev.starbeam.engine.SealEngine.BatchResult;
import dev.starbeam.engine.SealEngine.EngineChange;
import java.util.List;
import java.util.Locale;

/** Analysis-only probe (does not touch starbeam sources): cover only the current tree root with one barrier. */
public final class RootCoverProbe {
    static BinaryStarMap makeShell(int side) {
        int origin = (1024 - side) / 2;
        BinaryStarMap map = new BinaryStarMap();
        map.resetAllPassable();
        for (int x = origin; x < origin + side; x++)
            for (int y = origin; y < origin + side; y++)
                for (int z = origin; z < origin + side; z++)
                    if (x == origin || x == origin + side - 1 || y == origin || y == origin + side - 1
                            || z == origin || z == origin + side - 1)
                        map.setBarrier(x, y, z, true);
        return map;
    }

    static void run(String name, int interiorSide) {
        long t0 = System.nanoTime();
        BinaryStarMap map = makeShell(interiorSide + 2);
        SealEngine e = new SealEngine(map);
        e.rebuildIndexFromMap();
        long baselineMs = (System.nanoTime() - t0) / 1_000_000L;
        System.out.printf(Locale.ROOT, "== %s interiorSide=%d A=%d groups=%d baseline(ms, incl map fill)=%d%n",
                name, interiorSide, e.aCount(), e.activeGroups(), baselineMs);
        // 3 warmup/measurement cycles: cover the current root with ONE barrier, then restore it.
        // Group id can change when splitGroup discards the old root group; locate the active group.
        for (int cyc = 1; cyc <= 3; cyc++) {
            int g = -1;
            for (int gi = 0; gi < 32; gi++) {
                if (e.rootOf(gi) >= 0) { g = gi; break; }
            }
            long root = e.rootOf(g);
            if (root < 0) { System.out.println("  no root"); break; }
            int rx = BinaryStarMap.px(root), ry = BinaryStarMap.py(root), rz = BinaryStarMap.pz(root);
            long beforeA = e.aCount();
            long t = System.nanoTime();
            BatchResult br = e.applyChanges(List.of(EngineChange.barrier(rx, ry, rz)));
            long ms = System.nanoTime() - t;
            System.out.printf(Locale.ROOT,
                    "  coverRoot#%d root=(%d,%d,%d) A_before=%d total=%.3fms A+%d A-%d split=%d merges=%d reroot=%d groups=%d "
                            + "[splitCut=%.2f contactScan=%.2f merge=%.2f addBuild=%.2f fastR0=%.2f fastRoot=%.2f fastOrient=%.2f fallback=%b]%n",
                    cyc, rx, ry, rz, beforeA, ms / 1e6, br.addedA, br.removedA, br.splitAttempts, br.merges,
                    br.rerootSteps, br.groupsAfter, br.splitCutNanos / 1e6, br.contactScanNanos / 1e6,
                    br.mergeNanos / 1e6, br.additionNanos / 1e6, br.debugFastR0Nanos / 1e6,
                    br.debugFastRootNanos / 1e6, br.debugFastOrientNanos / 1e6, br.fallbackUsed);
            t = System.nanoTime();
            BatchResult back = e.applyChanges(List.of(EngineChange.passable(rx, ry, rz)));
            long backMs = System.nanoTime() - t;
            System.out.printf(Locale.ROOT,
                    "  restoreRoot#%d A+%d A-%d total=%.3fms split=%d merges=%d reroot=%d groups=%d [splitCut=%.2f merge=%.2f addBuild=%.2f]%n",
                    cyc, back.addedA, back.removedA, backMs / 1e6, back.splitAttempts, back.merges,
                    back.rerootSteps, back.groupsAfter, back.splitCutNanos / 1e6, back.mergeNanos / 1e6,
                    back.additionNanos / 1e6);
        }
    }

    public static void main(String[] args) {
        run("box10", 10);
        run("box16", 16);
        run("box18", 18);
        run("box32", 32);
        run("shell64", 62);
        run("shell128", 126);
        run("shell200", 198);
    }
}
