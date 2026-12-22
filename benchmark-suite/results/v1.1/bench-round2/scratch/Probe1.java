package dev.starbeam.engine;

import dev.starbeam.engine.SealEngine.EngineChange;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;

/** Timing probe 1: shell build/destroy + wall build/destroy per-block. */
public final class Probe1 {

    static BinaryStarMap roomMap(int side, int base, int dim) {
        BinaryStarMap map = dim == 1024 ? new BinaryStarMap() : new BinaryStarMap(dim, dim, dim);
        map.resetAllPassable();
        int hi = base + side - 1;
        for (int x = base; x <= hi; x++)
            for (int y = base; y <= hi; y++)
                for (int z = base; z <= hi; z++)
                    if (x == base || x == hi || y == base || y == hi || z == base || z == hi) map.setBarrier(x, y, z, true);
        return map;
    }

    static List<int[]> shellCells(int side, int base) {
        List<int[]> cells = new ArrayList<>();
        int hi = base + side - 1;
        for (int x = base; x <= hi; x++)
            for (int y = base; y <= hi; y++)
                for (int z = base; z <= hi; z++)
                    if (x == base || x == hi || y == base || y == hi || z == base || z == hi) cells.add(new int[]{x, y, z});
        return cells;
    }

    static List<int[]> wallCells(int side, int base) {
        List<int[]> cells = new ArrayList<>();
        int sx = base + side / 2, lo = base + 1, hi = base + side - 2;
        for (int y = lo; y <= hi; y++)
            for (int z = lo; z <= hi; z++) cells.add(new int[]{sx, y, z});
        return cells;
    }

    static void run(String label, int side, int base, int dim, List<int[]> cells, boolean barrierStart, boolean barrierOps, boolean reverse, boolean doCheck) {
        BinaryStarMap map = roomMap(side, base, dim);
        if (!barrierStart) { map.resetAllPassable(); }
        SealEngine e = new SealEngine(map);
        e.rebuildIndexFromMap();
        List<int[]> order = new ArrayList<>(cells);
        if (reverse) java.util.Collections.reverse(order);
        long total = 0, max = 0, p99approx = 0; int n = 0;
        long splits = 0, merges = 0, floodRuns = 0, fallback = 0, visited = 0;
        long[] ds = new long[order.size()];
        for (int i = 0; i < order.size(); i++) {
            int[] c = order.get(i);
            long a = System.nanoTime();
            SealEngine.BatchResult br = e.applyChanges(List.of(barrierOps ? EngineChange.barrier(c[0], c[1], c[2]) : EngineChange.passable(c[0], c[1], c[2])));
            long d = System.nanoTime() - a;
            ds[i] = d; total += d; if (d > max) max = d;
            splits += br.splits; merges += br.merges; floodRuns += br.floodRuns; fallback += br.fallbackFloods; visited += br.floodVisitedCells;
        }
        Arrays.sort(ds);
        long p50 = ds[ds.length / 2], p95 = ds[(int) Math.ceil(0.95 * ds.length) - 1], p99 = ds[(int) Math.ceil(0.99 * ds.length) - 1];
        long vms = 0; String vok = "skipped";
        if (doCheck) {
            long v0 = System.nanoTime(); SealEngine.Verification v = e.verify(); vms = (System.nanoTime() - v0) / 1_000_000; vok = String.valueOf(v.ok);
        }
        String gs = Arrays.toString(e.groupIds().stream().mapToInt(e::sizeOf).sorted().toArray());
        System.out.printf("%s steps=%d total=%.1fms mean=%.4fms p50=%.4f p95=%.4f p99=%.3f max=%.2fms A=%d groups=%s splits=%d merges=%d floodRuns=%d visited=%d fallback=%d verify=%s/%dms%n",
                label, n = ds.length, total / 1e6, total / 1e6 / n, p50 / 1e6, p95 / 1e6, p99 / 1e6, max / 1e6,
                e.aCount(), gs, splits, merges, floodRuns, visited, fallback, vok, vms);
    }

    public static void main(String[] args) {
        String what = args.length > 0 ? args[0] : "all";
        if (what.equals("all") || what.equals("shell64")) {
            run("shell64-shell-build-perblock", 64, 8, 80, shellCells(64, 8), false, true, false, true);
            run("shell64-shell-destroy-perblock", 64, 8, 80, shellCells(64, 8), true, false, false, true);
        }
        if (what.equals("all") || what.equals("shell128")) {
            run("shell128-shell-build-perblock", 128, 8, 144, shellCells(128, 8), false, true, false, false);
            run("shell128-shell-destroy-perblock", 128, 8, 144, shellCells(128, 8), true, false, false, true);
        }
        if (what.equals("all") || what.equals("wall64")) {
            run("shell64-wall-build-perblock", 64, 8, 80, wallCells(64, 8), true, true, false, true);
            run("shell64-wall-destroy-perblock", 64, 8, 80, wallCells(64, 8), true, false, false, true);
        }
        if (what.equals("all") || what.equals("wall128")) {
            run("shell128-wall-build-perblock", 128, 8, 144, wallCells(128, 8), true, true, false, false);
            run("shell128-wall-destroy-perblock", 128, 8, 144, wallCells(128, 8), true, false, false, true);
        }
        if (what.equals("wall200")) {
            run("shell200-wall-build-perblock", 200, 0, 1024, wallCells(200, 0), true, true, false, false);
            run("shell200-wall-destroy-perblock", 200, 0, 1024, wallCells(200, 0), true, false, false, true);
        }
        if (what.equals("shell200")) {
            run("shell200-shell-build-perblock", 200, 0, 1024, shellCells(200, 0), false, true, false, false);
            run("shell200-shell-destroy-perblock", 200, 0, 1024, shellCells(200, 0), true, false, false, true);
        }
    }
}
