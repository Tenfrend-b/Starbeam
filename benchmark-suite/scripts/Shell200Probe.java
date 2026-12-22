import dev.starbeam.engine.BinaryStarMap;
import dev.starbeam.engine.SealEngine;

import java.util.ArrayList;
import java.util.List;

/** Standalone probe for the live shell200 failure. Not part of the kernel harness. */
public class Shell200Probe {
    public static void main(String[] args) throws Exception {
        int sx = 224, sy = 320, sz = 224;
        int ox = 8, oy = 84, oz = 8; // world (0,20,0) - region origin (-8,-64,-8)
        int n = 200;
        List<int[]> cells = new ArrayList<>();
        for (int x = 0; x < n; x++) for (int y = 0; y < n; y++) for (int z = 0; z < n; z++) {
            if (x == 0 || x == n - 1 || y == 0 || y == n - 1 || z == 0 || z == n - 1) cells.add(new int[]{ox + x, oy + y, oz + z});
        }
        System.out.println("shell cells=" + cells.size() + " heapMaxMB=" + Runtime.getRuntime().maxMemory() / 1048576);
        if (args.length > 0 && args[0].equals("baseline")) {
            BinaryStarMap map = new BinaryStarMap(sx, sy, sz);
            map.resetAllPassable();
            for (int[] p : cells) map.setBarrier(p[0], p[1], p[2], true);
            long t0 = System.nanoTime();
            SealEngine eng = new SealEngine(map);
            eng.rebuildIndexFromMap();
            System.out.printf("baseline ms=%.1f A=%d groups=%d verify=%s heapUsedMB=%d%n",
                    (System.nanoTime() - t0) / 1e6, eng.aCount(), eng.activeGroups(), eng.verify(), used());
        } else {
            BinaryStarMap map = new BinaryStarMap(sx, sy, sz);
            map.resetAllPassable();
            SealEngine eng = new SealEngine(map);
            eng.rebuildIndexFromMap();
            System.out.println("empty baseline done; A=" + eng.aCount());
            List<SealEngine.EngineChange> changes = new ArrayList<>(cells.size());
            for (int[] p : cells) changes.add(SealEngine.EngineChange.barrier(p[0], p[1], p[2]));
            long t0 = System.nanoTime();
            try {
                SealEngine.BatchResult r = eng.applyChanges(changes);
                System.out.printf("batch ms=%.1f toggles=%d A=%d groups=%d verify=%s heapUsedMB=%d%n",
                        (System.nanoTime() - t0) / 1e6, r.actualToggles, eng.aCount(), eng.activeGroups(), eng.verify(), used());
            } catch (Throwable t) {
                System.out.printf("FAILED after %.1f ms: %s%n", (System.nanoTime() - t0) / 1e6, t);
                t.printStackTrace(System.out);
                System.out.println("heapUsedMB=" + used());
            }
        }
    }
    static long used() { System.gc(); Runtime r = Runtime.getRuntime(); return (r.totalMemory() - r.freeMemory()) / 1048576; }
}
