package bench;

import dev.starbeam.engine.BinaryStarMap;
import dev.starbeam.engine.SealEngine;

import java.util.ArrayList;
import java.util.List;

/**
 * Standalone corroboration probe for the live shell200 finding (not part of the workload matrix).
 *
 * <p>Same layout as scripts/Shell200Probe.java: 224x320x224 domain, 200^3 outer wall (237,608
 * barrier cells including edges/corners) as ONE applyChanges batch. Two modes:
 * <ul>
 *   <li>{@code baseline}: fill the barrier map, then time new SealEngine + rebuildIndexFromMap;</li>
 *   <li>{@code batch}: start from a passable map with an empty baseline index, then time one
 *       applyChanges(...) adding all 237,608 barriers.</li>
 * </ul>
 * Run with {@code -Xmx2g} to reproduce the OOM and {@code -Xmx4g} to measure the success case.
 * This is not a DESIGN.md workload: the kernel matrix's largest single batch is batch_wall K=256
 * (256 barrier restores -> 50,688 A cells), which is an order of magnitude smaller.
 */
public final class Shell200BatchProbe {
    public static void main(String[] args) throws Exception {
        String mode = args.length > 0 ? args[0] : "baseline";
        int sx = 224, sy = 320, sz = 224;
        int ox = 8, oy = 84, oz = 8;
        int n = 200;
        List<int[]> cells = new ArrayList<>();
        for (int x = 0; x < n; x++) for (int y = 0; y < n; y++) for (int z = 0; z < n; z++) {
            if (x == 0 || x == n - 1 || y == 0 || y == n - 1 || z == 0 || z == n - 1) {
                cells.add(new int[]{ox + x, oy + y, oz + z});
            }
        }
        System.out.println("mode=" + mode + " shell cells=" + cells.size()
                + " heapMaxMB=" + Runtime.getRuntime().maxMemory() / 1048576
                + " java=" + System.getProperty("java.version"));
        if (mode.equals("baseline")) {
            BinaryStarMap map = new BinaryStarMap(sx, sy, sz);
            map.resetAllPassable();
            for (int[] p : cells) map.setBarrier(p[0], p[1], p[2], true);
            long t0 = System.nanoTime();
            SealEngine eng = new SealEngine(map);
            eng.rebuildIndexFromMap();
            long ns = System.nanoTime() - t0;
            System.out.printf("baseline ms=%.3f A=%d groups=%d verify=%s heapUsedMB=%d%n",
                    ns / 1e6, eng.aCount(), eng.activeGroups(), eng.verify().ok, used());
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
                long ns = System.nanoTime() - t0;
                System.out.printf("batch ms=%.3f toggles=%d A=%d groups=%d verify=%s fallback=%s heapUsedMB=%d%n",
                        ns / 1e6, r.actualToggles, eng.aCount(), eng.activeGroups(), eng.verify().ok,
                        r.fallbackUsed, used());
            } catch (Throwable t) {
                System.out.printf("FAILED after %.3f ms: %s%n", (System.nanoTime() - t0) / 1e6, t);
                t.printStackTrace(System.out);
                System.out.println("heapUsedMB=" + used());
                System.exit(2);
            }
        }
    }

    static long used() {
        System.gc();
        Runtime r = Runtime.getRuntime();
        return (r.totalMemory() - r.freeMemory()) / 1048576;
    }
}
