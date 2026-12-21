package dev.starbeam.engine.bench;

import dev.starbeam.engine.BinaryStarMap;
import dev.starbeam.engine.SealEngine;
import dev.starbeam.engine.SealEngine.EngineChange;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;

/**
 * Standalone benchmark for the tree-driven engine. Not a unit test; run with a heap large enough
 * for the requested shell (200^3 solid interior needs roughly 0.5-1 GiB with the current maps).
 *
 * <pre>
 *   java -Xmx2G -cp starbeam-engine/target/classes:starbeam-core/target/classes \
 *        dev.starbeam.engine.bench.EngineBench 100 10
 * </pre>
 *
 * Workload: a 1-thick hollow shell of side S centred in the 1024^3 domain. A=(S-2)^3 is one solid
 * seal group; B=6*(S-2)^2 barrier cells. It mirrors W03 (S=200: A=7,762,392, B=235,224).
 */
public final class EngineBench {
    private EngineBench() {
    }

    public static final class Result {
        public int side;
        public long aCount;
        public long barrierCount;
        public int groups;
        public long baselineMs;
        public long usedBytes;
        public final List<Long> opNanos = new ArrayList<>();
        public final List<String> opNames = new ArrayList<>();
        public String error;

        public long percentile(double p) {
            if (opNanos.isEmpty()) return 0;
            List<Long> copy = new ArrayList<>(opNanos);
            copy.sort(Long::compare);
            int idx = (int) Math.ceil(p * copy.size()) - 1;
            idx = Math.max(0, Math.min(copy.size() - 1, idx));
            return copy.get(idx);
        }
    }

    public static Result run(int side, int editCycles, boolean verbose) {
        Result r = new Result();
        r.side = side;
        int origin = (1024 - side) / 2;
        BinaryStarMap map = new BinaryStarMap();
        map.resetAllPassable();
        long t0 = System.nanoTime();
        for (int x = origin; x < origin + side; x++) {
            for (int y = origin; y < origin + side; y++) {
                for (int z = origin; z < origin + side; z++) {
                    boolean shell = x == origin || x == origin + side - 1 || y == origin || y == origin + side - 1
                            || z == origin || z == origin + side - 1;
                    if (shell) {
                        map.setBarrier(x, y, z, true);
                    }
                }
            }
        }
        long t1 = System.nanoTime();
        SealEngine e = new SealEngine(map);
        e.rebuildIndexFromMap();
        long t2 = System.nanoTime();
        r.baselineMs = (t2 - t1) / 1_000_000L;
        r.aCount = e.aCount();
        r.groups = e.activeGroups();
        r.barrierCount = map.barrierCount();
        if (verbose) {
            System.out.println("baseline shell side=" + side + " mapFillMs=" + (t1 - t0) / 1_000_000L
                    + " indexMs=" + r.baselineMs + " A=" + r.aCount + " groups=" + r.groups
                    + " barriers=" + r.barrierCount + " " + e.statsLine());
        }
        if (e.activeGroups() != 1 || e.aCount() != (long) (side - 2) * (side - 2) * (side - 2)) {
            r.error = "unexpected baseline: " + e.statsLine();
            return r;
        }
        int c = origin + side / 2;
        // Operation list: (name, target barrier?, x,y,z)
        for (int cyc = 0; cyc < editCycles; cyc++) {
            eachOp(r, e, verbose, "interior-place-center", true, c, c, c);
            eachOp(r, e, verbose, "interior-remove-center", false, c, c, c);
            eachOp(r, e, verbose, "interior-place-corner", true, origin + 2, origin + 2, origin + 2);
            eachOp(r, e, verbose, "interior-remove-corner", false, origin + 2, origin + 2, origin + 2);
            eachOp(r, e, verbose, "shell-break-face", false, origin, c, c);
            eachOp(r, e, verbose, "shell-repair-face", true, origin, c, c);
            // also a small new A cell next to the interior? none: interior is full A.
        }
        System.gc();
        Runtime rt = Runtime.getRuntime();
        r.usedBytes = rt.totalMemory() - rt.freeMemory();
        if (verbose) {
            System.out.println("after edits: " + e.statsLine() + " A=" + e.aCount() + " groups=" + e.activeGroups());
        }
        return r;
    }

    private static void eachOp(Result r, SealEngine e, boolean verbose, String name, boolean barrier, int x, int y, int z) {
        long t = System.nanoTime();
        Seat: {
            try {
                SealEngine.BatchResult br = e.applyChanges(List.of(barrier
                        ? EngineChange.barrier(x, y, z) : EngineChange.passable(x, y, z)));
                long ns = System.nanoTime() - t;
                r.opNanos.add(ns);
                r.opNames.add(name);
                if (verbose) {
                    System.out.println(String.format(Locale.ROOT,
                            "%-24s %8.3f ms  toggles=%d A+%d A-%d splitAttempts=%d splits=%d merges=%d groups=%d"
                                    + " [floods=%d visitedCells=%d visitedPages=%d bulkComps=%d rebuiltPages=%d]",
                            name, ns / 1_000_000.0, br.actualToggles, br.addedA, br.removedA, br.splitAttempts,
                            br.splits, br.merges, br.groupsAfter, br.floodRuns, br.floodVisitedCells,
                            br.floodVisitedPages, br.floodBulkComponents, br.pagesRebuilt));
                }
            } catch (Throwable ex) {
                r.error = name + " at " + x + "," + y + "," + z + ": " + ex;
                if (verbose) {
                    ex.printStackTrace();
                }
                break Seat;
            }
        }
    }

    public static void main(String[] args) {
        int side = args.length > 0 ? Integer.parseInt(args[0]) : 100;
        int cycles = args.length > 1 ? Integer.parseInt(args[1]) : 3;
        Result r = run(side, cycles, true);
        System.out.println("=== RESULT side=" + side + " A=" + r.aCount + " groups=" + r.groups
                + " barrierCells=" + r.barrierCount + " baselineIndexMs=" + r.baselineMs
                + " heapUsedMB=" + (r.usedBytes / (1024 * 1024)));
        if (r.error != null) {
            System.out.println("ERROR: " + r.error);
        }
        if (!r.opNanos.isEmpty()) {
            System.out.println(String.format(Locale.ROOT, "ops=%d p50=%.3fms p95=%.3fms p99=%.3fms max=%.3fms",
                    r.opNanos.size(), r.percentile(0.50) / 1e6, r.percentile(0.95) / 1e6,
                    r.percentile(0.99) / 1e6, r.percentile(1.0) / 1e6));
            for (int i = 0; i < r.opNames.size(); i++) {
                System.out.println("  " + r.opNames.get(i) + " " + String.format(Locale.ROOT, "%.3fms", r.opNanos.get(i) / 1e6));
            }
        }
    }
}
