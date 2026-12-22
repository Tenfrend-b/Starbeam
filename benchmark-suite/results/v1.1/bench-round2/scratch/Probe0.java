package dev.starbeam.engine;

import dev.starbeam.engine.SealEngine.EngineChange;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;

/** Quick timing probe to size the per-block Round2 scenarios. Not a deliverable. */
public final class Probe0 {
    static long t0;
    static void start() { t0 = System.nanoTime(); }
    static double ms() { return (System.nanoTime() - t0) / 1e6; }

    static void shellBuild(String name, int side, int base, int dim) {
        BinaryStarMap map = dim == 1024 ? new BinaryStarMap() : new BinaryStarMap(dim, dim, dim);
        map.resetAllPassable();
        SealEngine e = new SealEngine(map);
        e.rebuildIndexFromMap();
        List<int[]> cells = new ArrayList<>();
        int hi = base + side - 1;
        for (int x = base; x <= hi; x++)
            for (int y = base; y <= hi; y++)
                for (int z = base; z <= hi; z++)
                    if (x == base || x == hi || y == base || y == hi || z == base || z == hi) cells.add(new int[]{x, y, z});
        // warmup 50
        for (int i = 0; i < Math.min(50, cells.size()); i++) {
            int[] c = cells.get(i);
            e.applyChanges(List.of(EngineChange.barrier(c[0], c[1], c[2])));
        }
        // rebuild fresh
        map.resetAllPassable();
        e = new SealEngine(map);
        e.rebuildIndexFromMap();
        long total = 0, max = 0;
        int n = 0, splits = 0, merges = 0;
        long floodRuns = 0, fallback = 0;
        for (int[] c : cells) {
            long a = System.nanoTime();
            SealEngine.BatchResult br = e.applyChanges(List.of(EngineChange.barrier(c[0], c[1], c[2])));
            long d = System.nanoTime() - a;
            total += d; if (d > max) max = d; n++;
            splits += br.splits; merges += br.merges; floodRuns += br.floodRuns; fallback += br.fallbackFloods;
        }
        double totalMs = total / 1e6;
        long v0 = System.nanoTime();
        SealEngine.Verification v = e.verify();
        long vms = (System.nanoTime() - v0) / 1_000_000;
        System.out.printf("shellBuild %s side=%d cells=%d total=%.1fms mean=%.3fms max=%.2fms verify=%s/%dms A=%d groups=%d splits=%d merges=%d floodRuns=%d fallback=%d%n",
                name, side, n, totalMs, totalMs / n, max / 1e6, v.ok, vms, e.aCount(), e.activeGroups(), splits, merges, floodRuns, fallback);
    }

    static void wallBuild(String name, int side, int base, int dim, int warm, int reps, boolean rows) {
        int inner = side - 2;
        for (int rep = 0; rep < reps; rep++) {
            BinaryStarMap map = dim == 1024 ? new BinaryStarMap() : new BinaryStarMap(dim, dim, dim);
            map.resetAllPassable();
            int hi = base + side - 1;
            for (int x = base; x <= hi; x++)
                for (int y = base; y <= hi; y++)
                    for (int z = base; z <= hi; z++)
                        if (x == base || x == hi || y == base || y == hi || z == base || z == hi) map.setBarrier(x, y, z, true);
            SealEngine e = new SealEngine(map);
            e.rebuildIndexFromMap();
            int sx = base + side / 2;
            int lo = base + 1, h2 = base + side - 2;
            long total = 0, max = 0; int n = 0; long splits = 0, merges = 0, floodRuns = 0, fallback = 0, maxSplits = 0;
            if (rows) {
                for (int y = lo; y <= h2; y++) {
                    List<EngineChange> row = new ArrayList<>();
                    for (int z = lo; z <= h2; z++) row.add(EngineChange.barrier(sx, y, z));
                    long a = System.nanoTime();
                    SealEngine.BatchResult br = e.applyChanges(row);
                    long d = System.nanoTime() - a;
                    total += d; if (d > max) max = d; n++;
                    splits += br.splits; merges += br.merges; floodRuns += br.floodRuns; fallback += br.fallbackFloods;
                }
            } else {
                for (int y = lo; y <= h2; y++)
                    for (int z = lo; z <= h2; z++) {
                        long a = System.nanoTime();
                        SealEngine.BatchResult br = e.applyChanges(List.of(EngineChange.barrier(sx, y, z)));
                        long d = System.nanoTime() - a;
                        total += d; if (d > max) max = d; n++;
                        splits += br.splits; merges += br.merges; floodRuns += br.floodRuns; fallback += br.fallbackFloods;
                    }
            }
            long v0 = System.nanoTime(); SealEngine.Verification v = e.verify(); long vms = (System.nanoTime() - v0) / 1_000_000;
            String gs = Arrays.toString(e.groupIds().stream().mapToInt(e::sizeOf).sorted().toArray());
            System.out.printf("wallBuild%s %s rep=%d steps=%d total=%.1fms mean=%.3fms max=%.2fms verify=%s/%dms A=%d groups=%s splits=%d merges=%d floodRuns=%d fallback=%d%n",
                    rows ? "-rows" : "-perblock", name, rep, n, total / 1e6, total / 1e6 / n, max / 1e6, v.ok, vms, e.aCount(), gs, splits, merges, floodRuns, fallback);
        }
    }

    public static void main(String[] args) {
        String what = args.length > 0 ? args[0] : "all";
        if (what.equals("all") || what.equals("box32")) shellBuild("box32", 32, 0, 48);
        if (what.equals("all") || what.equals("shell64")) shellBuild("shell64", 64, 8, 80);
        if (what.equals("all") || what.equals("wall64")) { wallBuild("shell64", 64, 8, 80, 1, 1, false); wallBuild("shell64", 64, 8, 80, 1, 1, true); }
        if (what.equals("all") || what.equals("wall128")) { wallBuild("shell128", 128, 8, 144, 1, 1, false); wallBuild("shell128", 128, 8, 144, 1, 1, true); }
        if (what.equals("all") || what.equals("wall200")) wallBuild("shell200", 200, 0, 1024, 1, 1, false);
        if (what.equals("wall200rows")) wallBuild("shell200", 200, 0, 1024, 1, 1, true);
    }
}
