package dev.starbeam.engine;

import dev.starbeam.engine.SealEngine.EngineChange;

import java.lang.reflect.Field;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Locale;
import java.util.Random;

/**
 * Standalone Path B (two-level ownership) microbenchmark for the Starbeam 1.1 engine.
 *
 * <p>Uses only the public 1.1 API and the 1.1 {@code BatchResult} fields, so the same class can be
 * run against the unmodified 1.1 classes and against the two-level prototype for a same-machine
 * A/B (Path B fields are read reflectively and print as 0 on the old engine).</p>
 *
 * <pre>
 * java -Xmx3G -XX:+UseSerialGC -cp "starbeam-engine/target/test-classes;starbeam-engine/target/classes" \
 *      dev.starbeam.engine.TwoLevelBench [shell200|shell128|shell64|pipe|manifold|memory|all] [reps]
 * </pre>
 */
public final class TwoLevelBench {
    private static final int DEFAULT_REPS = 3;

    private TwoLevelBench() {
    }

    interface CellPred {
        boolean test(int x, int y, int z);
    }

    // ------------------------------------------------------------------
    // shape builders (same geometry as V11Bench / ShapeBench where applicable)
    // ------------------------------------------------------------------
    static BinaryStarMap roomMap(int side, int base, int dim, boolean wall, boolean door) {
        BinaryStarMap map = dim == 1024 ? new BinaryStarMap() : new BinaryStarMap(dim, dim, dim);
        map.resetAllPassable();
        int hi = base + side - 1;
        int sx = base + side / 2;
        int c = base + side / 2;
        for (int x = base; x <= hi; x++) {
            for (int y = base; y <= hi; y++) {
                for (int z = base; z <= hi; z++) {
                    boolean shell = x == base || x == hi || y == base || y == hi || z == base || z == hi;
                    boolean wallCell = wall && x == sx && y >= base + 1 && y <= hi - 1 && z >= base + 1 && z <= hi - 1
                            && !(door && y == c && z == c);
                    if (shell || wallCell) {
                        map.setBarrier(x, y, z, true);
                    }
                }
            }
        }
        return map;
    }

    /** Compact-domain solid shell room (for the small 48^3-row-wall fast-negation benchmark). */
    static BinaryStarMap compactRoom(int side, int base, int dim) {
        BinaryStarMap map = new BinaryStarMap(dim, dim, dim);
        map.resetAllPassable();
        int hi = base + side - 1;
        for (int x = base; x <= hi; x++) {
            for (int y = base; y <= hi; y++) {
                for (int z = base; z <= hi; z++) {
                    boolean shell = x == base || x == hi || y == base || y == hi || z == base || z == hi;
                    if (shell) {
                        map.setBarrier(x, y, z, true);
                    }
                }
            }
        }
        return map;
    }

    static BinaryStarMap aShape(int dx, int dy, int dz, CellPred pred) {
        BinaryStarMap map = new BinaryStarMap(dx, dy, dz);
        map.resetAllBarrier();
        for (int x = 0; x < dx; x++) {
            for (int y = 0; y < dy; y++) {
                for (int z = 0; z < dz; z++) {
                    if (pred.test(x, y, z)) {
                        map.setBarrier(x, y, z, false);
                    }
                }
            }
        }
        return map;
    }

    static boolean pipeBand(int v) {
        int o = v & 15;
        return (o >= 1 && o <= 3) || (o >= 6 && o <= 8) || (o >= 11 && o <= 13);
    }

    static boolean pipe3x3A(int x, int y, int z) {
        return z >= 1 && z <= 62 && pipeBand(x) && pipeBand(y);
    }

    static boolean manifoldA(int x, int y, int z) {
        if (z >= 40 && z <= 42) {
            if (pipeBand(x) && y >= 1 && y <= 62) return true;
            if (pipeBand(y) && x >= 1 && x <= 62) return true;
            return false;
        }
        return pipe3x3A(x, y, z);
    }

    // ------------------------------------------------------------------
    // small helpers
    // ------------------------------------------------------------------
    private static long fieldLong(Object o, String name) {
        try {
            Field f = o.getClass().getField(name);
            return f.getLong(o);
        } catch (Throwable t) {
            return 0L;
        }
    }

    private static String owners(String stats) {
        int i = stats.indexOf("owners[");
        if (i < 0) return "owners=n/a(old)";
        int j = stats.indexOf(']', i);
        return stats.substring(i, j + 1);
    }

    private static String med(long[] ns) {
        long[] c = ns.clone();
        Arrays.sort(c);
        return String.format(Locale.ROOT, "%.3f", c[c.length / 2] / 1e6);
    }

    private static String all(long[] ns) {
        StringBuilder sb = new StringBuilder();
        for (int i = 0; i < ns.length; i++) {
            if (i > 0) sb.append('/');
            sb.append(String.format(Locale.ROOT, "%.2f", ns[i] / 1e6));
        }
        return sb.toString();
    }

    private static void report(String scenario, long[] ns, SealEngine.BatchResult r, SealEngine e, int expectedGroups) {
        System.out.printf(Locale.ROOT,
                "%-28s med=%8s ms  reps=[%s]  A-=%d A+=%d splits=%d merges=%d fast=%d miss=%d groups=%d  visCells=%d visPages=%d bulk=%d rebuilt=%d"
                        + "  owner[pages=%d cells=%d blocksMoved=%d reblockMs=%.2f adjMs=%.2f floodMs=%.2f warmMs=%.2f] %s%n",
                scenario, med(ns), all(ns), r.removedA, r.addedA, r.splits, r.merges,
                (int) fieldLong(r, "fastNegated"), (int) fieldLong(r, "fastNegationMisses"), r.groupsAfter,
                r.floodVisitedCells, r.floodVisitedPages, r.floodBulkComponents, r.pagesRebuilt,
                (int) fieldLong(r, "ownerPagesReblocked"), fieldLong(r, "ownerCellsReblocked"),
                fieldLong(r, "ownerBlockRelabels"),
                fieldLong(r, "ownerReblockNanos") / 1e6, fieldLong(r, "ownerAdjacencyNanos") / 1e6,
                fieldLong(r, "ownerFloodNanos") / 1e6, fieldLong(r, "ownerWarmNanos") / 1e6,
                owners(e.statsLine()));
        System.out.printf(Locale.ROOT, "%-28s   scanMs=%.2f mutateMs=%.2f (of last rep; old engine prints 0/0)%n", "",
                fieldLong(r, "scanNanos") / 1e6, fieldLong(r, "mutateNanos") / 1e6);
        if (r.fallbackUsed) {
            System.out.println("  !! FALLBACK USED: " + r.fallbackReason);
        }
        if (expectedGroups >= 0 && r.groupsAfter != expectedGroups) {
            System.out.println("  !! groupsAfter=" + r.groupsAfter + " expected " + expectedGroups);
        }
    }

    private static long[] runRepeated(int reps, java.util.function.Supplier<SealEngine.BatchResult> op,
                                      SealEngine.BatchResult[] lastOut) {
        long[] ns = new long[reps];
        for (int i = 0; i < reps; i++) {
            long t0 = System.nanoTime();
            SealEngine.BatchResult r = op.get();
            ns[i] = System.nanoTime() - t0;
            lastOut[0] = r;
        }
        return ns;
    }

    /** Each measured op starts from a freshly prepared state; reset/prepare work is untimed. */
    private static long[] runCycles(int reps, Runnable before, java.util.function.Supplier<SealEngine.BatchResult> op,
                                    Runnable after, SealEngine.BatchResult[] lastOut) {
        long[] ns = new long[reps];
        for (int i = 0; i < reps; i++) {
            if (before != null) {
                before.run();
            }
            long t0 = System.nanoTime();
            SealEngine.BatchResult r = op.get();
            ns[i] = System.nanoTime() - t0;
            lastOut[0] = r;
            if (after != null) {
                after.run();
            }
        }
        return ns;
    }

    // ------------------------------------------------------------------
    // scenarios
    // ------------------------------------------------------------------
    /** 200^3 room: full wall split (placement + split), door close/open, wall restore. */
    static void shell200(int reps) {
        System.out.println("=== shell200: 200^3 room (A=7,762,392, 2,197 pages) ===");
        // (a) full-wall true split from a wall-less room, measured through applyChanges (includes placement).
        {
            BinaryStarMap map = roomMap(200, 0, 1024, false, false);
            SealEngine e = new SealEngine(map);
            long b0 = System.nanoTime();
            e.rebuildIndexFromMap();
            System.out.printf(Locale.ROOT, "baseline build %.1f ms, A=%d groups=%d %s%n",
                    (System.nanoTime() - b0) / 1e6, e.aCount(), e.activeGroups(), owners(e.statsLine()));
            List<EngineChange> wall = wall(200, 0);
            List<EngineChange> restore = restore(wall);
            // warmup cycle (placement JIT + ownership/adjacency paths)
            e.applyChanges(wall);
            e.applyChanges(restore);
            SealEngine.BatchResult[] last = new SealEngine.BatchResult[1];
            long[] ns = runCycles(reps, null, () -> e.applyChanges(wall), () -> e.applyChanges(restore), last);
            report("wall_split(39204 barriers)", ns, last[0], e, 2);
            SealEngine.BatchResult[] last2 = new SealEngine.BatchResult[1];
            long[] ns2 = runCycles(reps, () -> e.applyChanges(wall), () -> e.applyChanges(restore), null, last2);
            report("wall_restore_merge", ns2, last2[0], e, 1);
            System.out.println("  after wall cycles: " + e.statsLine());
        }
        // (b) door-close single-cell true split from a pre-built wall-with-door baseline.
        {
            BinaryStarMap map = roomMap(200, 0, 1024, true, true);
            SealEngine e = new SealEngine(map);
            long b0 = System.nanoTime();
            e.rebuildIndexFromMap();
            System.out.printf(Locale.ROOT, "door baseline build %.1f ms, A=%d groups=%d%n",
                    (System.nanoTime() - b0) / 1e6, e.aCount(), e.activeGroups());
            int sx = 100, c = 100;
            EngineChange close = EngineChange.barrier(sx, c, c);
            EngineChange open = EngineChange.passable(sx, c, c);
            // warmup close/open
            e.applyChanges(List.of(close));
            e.applyChanges(List.of(open));
            SealEngine.BatchResult[] last = new SealEngine.BatchResult[1];
            long[] ns = runCycles(reps, () -> e.applyChanges(List.of(open)), () -> e.applyChanges(List.of(close)), null, last);
            report("door_close_split(1 cell)", ns, last[0], e, 2);
            SealEngine.BatchResult[] lastOpen = new SealEngine.BatchResult[1];
            long[] nsOpen = runCycles(reps, null, () -> e.applyChanges(List.of(open)),
                    () -> e.applyChanges(List.of(close)), lastOpen);
            report("door_open_merge(+close)", nsOpen, lastOpen[0], e, 1);
        }
    }

    static List<EngineChange> wall(int side, int base) {
        int sx = base + side / 2;
        List<EngineChange> wall = new ArrayList<>();
        for (int y = base + 1; y <= base + side - 2; y++) {
            for (int z = base + 1; z <= base + side - 2; z++) {
                wall.add(EngineChange.barrier(sx, y, z));
            }
        }
        return wall;
    }

    static List<EngineChange> restore(List<EngineChange> wall) {
        List<EngineChange> r = new ArrayList<>(wall.size());
        for (EngineChange c : wall) {
            r.add(EngineChange.passable(c.x, c.y, c.z));
        }
        return r;
    }

    static void shell(int side, int base, int dim, int reps) {
        System.out.println("=== shell" + side + ": room side=" + side + " base=" + base + " dim=" + dim + " ===");
        {
            BinaryStarMap map = roomMap(side, base, dim, false, false);
            SealEngine e = new SealEngine(map);
            long b0 = System.nanoTime();
            e.rebuildIndexFromMap();
            System.out.printf(Locale.ROOT, "baseline build %.1f ms, A=%d groups=%d %s%n",
                    (System.nanoTime() - b0) / 1e6, e.aCount(), e.activeGroups(), owners(e.statsLine()));
            List<EngineChange> wall = wall(side, base);
            List<EngineChange> restore = restore(wall);
            e.applyChanges(wall);
            e.applyChanges(restore);
            SealEngine.BatchResult[] last = new SealEngine.BatchResult[1];
            long[] ns = runCycles(reps, null, () -> e.applyChanges(wall), () -> e.applyChanges(restore), last);
            report("wall_split(" + wall.size() + " barriers)", ns, last[0], e, 2);
            SealEngine.BatchResult[] last2 = new SealEngine.BatchResult[1];
            long[] ns2 = runCycles(reps, () -> e.applyChanges(wall), () -> e.applyChanges(restore), null, last2);
            report("wall_restore_merge", ns2, last2[0], e, 1);
        }
        {
            BinaryStarMap map = roomMap(side, base, dim, true, true);
            SealEngine e = new SealEngine(map);
            long b0 = System.nanoTime();
            e.rebuildIndexFromMap();
            System.out.printf(Locale.ROOT, "door baseline build %.1f ms, A=%d groups=%d%n",
                    (System.nanoTime() - b0) / 1e6, e.aCount(), e.activeGroups());
            int sx = base + side / 2;
            int c = base + side / 2;
            EngineChange close = EngineChange.barrier(sx, c, c);
            EngineChange open = EngineChange.passable(sx, c, c);
            e.applyChanges(List.of(close));
            e.applyChanges(List.of(open));
            SealEngine.BatchResult[] last = new SealEngine.BatchResult[1];
            long[] ns = runCycles(reps, () -> e.applyChanges(List.of(open)), () -> e.applyChanges(List.of(close)), null, last);
            report("door_close_split(1 cell)", ns, last[0], e, 2);
            SealEngine.BatchResult[] lastOpen = new SealEngine.BatchResult[1];
            long[] nsOpen = runCycles(reps, null, () -> e.applyChanges(List.of(open)),
                    () -> e.applyChanges(List.of(close)), lastOpen);
            report("door_open_merge(+close)", nsOpen, lastOpen[0], e, 1);
        }
    }

    static void pipeGrid(int reps) {
        System.out.println("=== pipe_grid_3x3 @64^3: 144 tiny groups x 558 = A 80,352 (complex pages) ===");
        List<EngineChange> cut = new ArrayList<>();
        List<EngineChange> uncut = new ArrayList<>();
        for (int x = 1; x <= 3; x++) {
            for (int y = 1; y <= 3; y++) {
                cut.add(EngineChange.barrier(x, y, 5));
                uncut.add(EngineChange.passable(x, y, 5));
            }
        }
        BinaryStarMap map = aShape(64, 64, 64, TwoLevelBench::pipe3x3A);
        SealEngine e = new SealEngine(map);
        long b0 = System.nanoTime();
        e.rebuildIndexFromMap();
        System.out.printf(Locale.ROOT, "baseline build %.1f ms, A=%d groups=%d %s%n",
                (System.nanoTime() - b0) / 1e6, e.aCount(), e.activeGroups(), owners(e.statsLine()));
        e.applyChanges(cut);
        e.applyChanges(uncut);
        SealEngine.BatchResult[] last = new SealEngine.BatchResult[1];
        long[] ns = runCycles(reps, null, () -> e.applyChanges(cut), () -> e.applyChanges(uncut), last);
        report("pipe_cross_section_cut", ns, last[0], e, 145);
        SealEngine.BatchResult[] last2 = new SealEngine.BatchResult[1];
        long[] ns2 = runCycles(reps, () -> e.applyChanges(cut), () -> e.applyChanges(uncut), null, last2);
        report("pipe_cross_section_restore", ns2, last2[0], e, 144);
    }

    static void manifold(int reps) {
        System.out.println("=== pipe_manifold_3x3 @64^3: one group A 85,968 over 64 pages (48 complex) ===");
        List<EngineChange> cut = new ArrayList<>();
        List<EngineChange> uncut = new ArrayList<>();
        for (int x = 1; x <= 3; x++) {
            for (int y = 1; y <= 3; y++) {
                cut.add(EngineChange.barrier(x, y, 5));
                uncut.add(EngineChange.passable(x, y, 5));
            }
        }
        BinaryStarMap map = aShape(64, 64, 64, TwoLevelBench::manifoldA);
        SealEngine e = new SealEngine(map);
        long b0 = System.nanoTime();
        e.rebuildIndexFromMap();
        System.out.printf(Locale.ROOT, "baseline build %.1f ms, A=%d groups=%d %s%n",
                (System.nanoTime() - b0) / 1e6, e.aCount(), e.activeGroups(), owners(e.statsLine()));
        e.applyChanges(cut);
        e.applyChanges(uncut);
        SealEngine.BatchResult[] last = new SealEngine.BatchResult[1];
        long[] ns = runCycles(reps, null, () -> e.applyChanges(cut), () -> e.applyChanges(uncut), last);
        report("manifold_pipe_cut", ns, last[0], e, 2);
        SealEngine.BatchResult[] last2 = new SealEngine.BatchResult[1];
        long[] ns2 = runCycles(reps, () -> e.applyChanges(cut), () -> e.applyChanges(uncut), null, last2);
        report("manifold_pipe_restore", ns2, last2[0], e, 1);
    }

    static void memory() {
        System.out.println("=== memory-ish: Runtime.used after System.gc() (NOT a footprint measurement) ===");
        memCase("shell200", 200, 0, 1024, false, false);
        memCase("shell128", 128, 8, 144, false, false);
        memCase("shell64", 64, 8, 80, false, false);
        memCase("manifold64", 64, 0, 0, false, true);
    }

    /**
     * 48^3 room in a 64^3 domain: build the interior separator wall x=24 one barrier cell at a
     * time, row by row (46x46 = 2116 placements). Reports fast-negation hits/misses, floods and
     * total wall-build time. Same geometry as SealEngineFastNegationTest.
     */
    static void wallBuild(int reps) {
        System.out.println("=== wall_build 48^3 room: 2116 single-cell placements, wall x=24 row by row ===");
        int inner = 46;
        int total = inner * inner;
        for (int rep = 0; rep <= reps; rep++) {
            BinaryStarMap map = compactRoom(48, 0, 64);
            SealEngine e = new SealEngine(map);
            e.rebuildIndexFromMap();
            long t0 = System.nanoTime();
            int hits = 0, misses = 0, floods = 0, splits = 0, fallbacks = 0;
            StringBuilder missAt = new StringBuilder();
            for (int y = 1; y <= inner; y++) {
                for (int z = 1; z <= inner; z++) {
                    SealEngine.BatchResult r = e.applyChanges(List.of(EngineChange.barrier(24, y, z)));
                    hits += (int) fieldLong(r, "fastNegated");
                    misses += (int) fieldLong(r, "fastNegationMisses");
                    floods += r.floodRuns;
                    splits += r.splits;
                    fallbacks += r.fallbackFloods;
                    if (fieldLong(r, "fastNegationMisses") > 0 && missAt.length() < 160) {
                        missAt.append(y).append(',').append(z).append(' ');
                    }
                }
            }
            long ns = System.nanoTime() - t0;
            boolean warm = rep == 0;
            SealEngine.Verification v = e.verify();
            int[] sizes = e.groupIds().stream().mapToInt(e::sizeOf).sorted().toArray();
            System.out.printf(Locale.ROOT,
                    "wall_build%s blocks=%d fast=%d miss=%d hitRate=%.2f%% floods=%d splits=%d fallback=%d total=%.1f ms avg=%.3f us/op groups=%d sizes=%s verify=%s missAt=[%s]%n",
                    warm ? "(warmup)" : " rep" + (rep - 1), total, hits, misses,
                    misses + hits == 0 ? 0.0 : 100.0 * hits / (hits + misses), floods, splits, fallbacks,
                    ns / 1e6, ns / 1000.0 / total, e.activeGroups(), Arrays.toString(sizes), v.ok,
                    missAt.toString().trim());
        }
    }

    /** Single interior A-1 (non-cut cell) on the wall-with-door baseline: fast-negation path. */
    static void fastNegation(int reps) {
        System.out.println("=== fast_negation: single interior A-1 on wall-with-door baseline (then repair) ===");
        fastNegCase("shell64", 64, 8, 80, 20, 20, 20, reps);
        fastNegCase("shell200", 200, 0, 1024, 50, 50, 50, Math.max(1, reps - 1));
    }

    private static void fastNegCase(String name, int side, int base, int dim, int x, int y, int z, int reps) {
        BinaryStarMap map = roomMap(side, base, dim, true, true);
        SealEngine e = new SealEngine(map);
        e.rebuildIndexFromMap();
        EngineChange rem = EngineChange.barrier(x, y, z);
        EngineChange add = EngineChange.passable(x, y, z);
        e.applyChanges(List.of(rem));
        e.applyChanges(List.of(add));
        SealEngine.BatchResult[] last = new SealEngine.BatchResult[1];
        long[] ns = runCycles(reps, null, () -> e.applyChanges(List.of(rem)),
                () -> e.applyChanges(List.of(add)), last);
        report(name + " interior A-1", ns, last[0], e, 1);
    }

    private static void shuffle(int[] a, Random rnd) {
        for (int i = a.length - 1; i > 0; i--) {
            int j = rnd.nextInt(i + 1);
            int t = a[i];
            a[i] = a[j];
            a[j] = t;
        }
    }

    /** wall_perblock_destroy: split state -> make wall cells passable one A+ cell at a time, reverse order. */
    static void wallPerBlockDestroy(int side, int base, int dim, int reps) {
        System.out.println("=== A+ wall_perblock_destroy shell" + side + " (W=" + (side - 2) * (side - 2) + ") ===");
        List<EngineChange> wall = wall(side, base);
        int W = wall.size();
        for (int rep = 0; rep <= reps; rep++) {
            BinaryStarMap map = roomMap(side, base, dim, false, false);
            SealEngine e = new SealEngine(map);
            e.rebuildIndexFromMap();
            e.applyChanges(wall); // reach the split state untimed
            long t0 = System.nanoTime();
            long added = 0, splits = 0, cells = 0, pages = 0, maxOp = 0;
            for (int i = W - 1; i >= 0; i--) {
                EngineChange c = wall.get(i);
                long t1 = System.nanoTime();
                SealEngine.BatchResult r = e.applyChanges(List.of(EngineChange.passable(c.x, c.y, c.z)));
                long d = System.nanoTime() - t1;
                if (d > maxOp) maxOp = d;
                added += r.addedA;
                splits += r.splits;
                cells += fieldLong(r, "ownerCellsReblocked");
                pages += fieldLong(r, "ownerPagesReblocked");
            }
            long ns = System.nanoTime() - t0;
            boolean warm = rep == 0;
            System.out.printf(Locale.ROOT,
                    "wall_perblock_destroy shell%d%s steps=%d total=%.1f ms avg=%.3f us/op maxOp=%.2f ms added=%d splits=%d ownerCells=%d ownerPages=%d A=%d groups=%d%n",
                    side, warm ? "(warmup)" : " rep" + (rep - 1), W, ns / 1e6, ns / 1000.0 / W,
                    maxOp / 1e6, added, splits, cells, pages, e.aCount(), e.activeGroups());
        }
    }

    /** wall_perblock_build: place wall barriers one A- cell at a time (fast-negation path). */
    static void wallPerBlockBuild(int side, int base, int dim, int reps) {
        System.out.println("=== A- wall_perblock_build shell" + side + " (W=" + (side - 2) * (side - 2) + ") ===");
        List<EngineChange> wall = wall(side, base);
        int W = wall.size();
        for (int rep = 0; rep <= reps; rep++) {
            BinaryStarMap map = roomMap(side, base, dim, false, false);
            SealEngine e = new SealEngine(map);
            e.rebuildIndexFromMap();
            long t0 = System.nanoTime();
            long removed = 0, hits = 0, misses = 0, floods = 0, splits = 0, maxOp = 0;
            for (EngineChange c : wall) {
                long t1 = System.nanoTime();
                SealEngine.BatchResult r = e.applyChanges(List.of(EngineChange.barrier(c.x, c.y, c.z)));
                long d = System.nanoTime() - t1;
                if (d > maxOp) maxOp = d;
                removed += r.removedA;
                splits += r.splits;
                floods += r.floodRuns;
                hits += fieldLong(r, "fastNegated");
                misses += fieldLong(r, "fastNegationMisses");
            }
            long ns = System.nanoTime() - t0;
            boolean warm = rep == 0;
            System.out.printf(Locale.ROOT,
                    "wall_perblock_build shell%d%s steps=%d total=%.1f ms avg=%.3f us/op maxOp=%.2f ms removed=%d splits=%d fast=%d miss=%d floods=%d groups=%d A=%d%n",
                    side, warm ? "(warmup)" : " rep" + (rep - 1), W, ns / 1e6, ns / 1000.0 / W,
                    maxOp / 1e6, removed, splits, hits, misses, floods, e.activeGroups(), e.aCount());
        }
    }

    /** wall_randbatch_break: from split state, restore random wall batches of 64 cells (A+). */
    static void wallRandBatchBreak(int side, int base, int dim, int reps) {
        System.out.println("=== A+ wall_randbatch_break shell" + side + " (batch=64 random) ===");
        List<EngineChange> wall = wall(side, base);
        int W = wall.size();
        int rb = 64;
        int batches = (W + rb - 1) / rb;
        for (int rep = 0; rep <= reps; rep++) {
            BinaryStarMap map = roomMap(side, base, dim, false, false);
            SealEngine e = new SealEngine(map);
            e.rebuildIndexFromMap();
            e.applyChanges(wall);
            int[] ord = new int[W];
            for (int i = 0; i < W; i++) ord[i] = i;
            shuffle(ord, new Random(0xFACE0000L + side * 17L + rb));
            long t0 = System.nanoTime();
            long added = 0, splits = 0, cells = 0, pages = 0, maxBatch = 0;
            for (int b = 0; b < batches; b++) {
                int lo = b * rb, hi = Math.min(W, lo + rb);
                List<EngineChange> cs = new ArrayList<>(hi - lo);
                for (int j = lo; j < hi; j++) {
                    EngineChange wc = wall.get(ord[j]);
                    cs.add(EngineChange.passable(wc.x, wc.y, wc.z));
                }
                long t1 = System.nanoTime();
                SealEngine.BatchResult r = e.applyChanges(cs);
                long d = System.nanoTime() - t1;
                if (d > maxBatch) maxBatch = d;
                added += r.addedA;
                splits += r.splits;
                cells += fieldLong(r, "ownerCellsReblocked");
                pages += fieldLong(r, "ownerPagesReblocked");
            }
            long ns = System.nanoTime() - t0;
            boolean warm = rep == 0;
            System.out.printf(Locale.ROOT,
                    "wall_randbatch_break shell%d%s batches=%d total=%.1f ms avgBatch=%.2f ms maxBatch=%.2f ms added=%d splits=%d ownerCells=%d ownerPages=%d A=%d groups=%d%n",
                    side, warm ? "(warmup)" : " rep" + (rep - 1), batches, ns / 1e6, ns / 1e6 / batches,
                    maxBatch / 1e6, added, splits, cells, pages, e.aCount(), e.activeGroups());
        }
    }

    /** A+ single cell back into an existing room block (interior_remove). */
    static void interiorAdd(int reps) {
        System.out.println("=== A+ interior_remove (A+1 interior cell after A-1) ===");
        interiorAddCase("shell64", 64, 8, 80, reps);
        interiorAddCase("shell128", 128, 8, 144, Math.max(1, reps - 1));
        interiorAddCase("shell200", 200, 0, 1024, Math.max(1, reps - 1));
    }

    private static void interiorAddCase(String name, int side, int base, int dim, int reps) {
        BinaryStarMap map = roomMap(side, base, dim, false, false);
        SealEngine e = new SealEngine(map);
        e.rebuildIndexFromMap();
        int c = base + side / 2;
        EngineChange rem = EngineChange.barrier(c, c, c);
        EngineChange add = EngineChange.passable(c, c, c);
        e.applyChanges(List.of(rem));
        e.applyChanges(List.of(add));
        SealEngine.BatchResult[] last = new SealEngine.BatchResult[1];
        long[] ns = runCycles(reps, () -> e.applyChanges(List.of(rem)), () -> e.applyChanges(List.of(add)), null, last);
        report(name + " interior A+1", ns, last[0], e, 1);
    }

    /** A+ shadow-column repair: close a face-centre shell barrier; the shadow column returns as A. */
    static void shadowRepair(int reps) {
        System.out.println("=== A+ shadow_repair (198/126/62-cell shadow column) ===");
        shadowRepairCase("shell64", 64, 8, 80, reps);
        shadowRepairCase("shell128", 128, 8, 144, Math.max(1, reps - 1));
        shadowRepairCase("shell200", 200, 0, 1024, Math.max(1, reps - 1));
    }

    private static void shadowRepairCase(String name, int side, int base, int dim, int reps) {
        BinaryStarMap map = roomMap(side, base, dim, false, false);
        SealEngine e = new SealEngine(map);
        e.rebuildIndexFromMap();
        int c = base + side / 2;
        EngineChange brk = EngineChange.passable(base, c, c);
        EngineChange rep = EngineChange.barrier(base, c, c);
        e.applyChanges(List.of(brk));
        e.applyChanges(List.of(rep));
        SealEngine.BatchResult[] last = new SealEngine.BatchResult[1];
        long[] ns = runCycles(reps, () -> e.applyChanges(List.of(brk)), () -> e.applyChanges(List.of(rep)), null, last);
        report(name + " shadow_repair", ns, last[0], e, 1);
    }

    /** shell_perblock_build/destroy on a 64^3 room in an 80^3 all-passable domain (23,816 shell cells). */
    static void shellPerBlock64() {
        int side = 64, base = 8, dim = 80;
        System.out.println("=== shell_perblock build/destroy 64^3 room in 80^3 all-passable domain (23,816 shell cells) ===");
        List<EngineChange> shell = new ArrayList<>();
        int hi = base + side - 1;
        for (int x = base; x <= hi; x++) {
            for (int y = base; y <= hi; y++) {
                for (int z = base; z <= hi; z++) {
                    boolean sh = x == base || x == hi || y == base || y == hi || z == base || z == hi;
                    if (sh) {
                        shell.add(EngineChange.barrier(x, y, z));
                    }
                }
            }
        }
        BinaryStarMap map = new BinaryStarMap(dim, dim, dim);
        map.resetAllPassable();
        SealEngine e = new SealEngine(map);
        e.rebuildIndexFromMap();
        int total = shell.size();
        long t0 = System.nanoTime();
        long removed = 0, added = 0, hits = 0, misses = 0, floods = 0, splits = 0, cells = 0, maxOp = 0;
        for (EngineChange c : shell) {
            long t1 = System.nanoTime();
            SealEngine.BatchResult r = e.applyChanges(List.of(EngineChange.barrier(c.x, c.y, c.z)));
            long d = System.nanoTime() - t1;
            if (d > maxOp) maxOp = d;
            removed += r.removedA;
            added += r.addedA;
            splits += r.splits;
            floods += r.floodRuns;
            hits += fieldLong(r, "fastNegated");
            misses += fieldLong(r, "fastNegationMisses");
            cells += fieldLong(r, "ownerCellsReblocked");
        }
        long ns = System.nanoTime() - t0;
        System.out.printf(Locale.ROOT,
                "shell_perblock_build steps=%d total=%.1f ms avg=%.3f us/op maxOp=%.2f ms removed=%d added=%d splits=%d fast=%d miss=%d floods=%d ownerCells=%d A=%d groups=%d%n",
                total, ns / 1e6, ns / 1000.0 / total, maxOp / 1e6, removed, added, splits, hits, misses,
                floods, cells, e.aCount(), e.activeGroups());
        long t2 = System.nanoTime();
        long dAdded = 0, dRemoved = 0, dFloods = 0, dSplits = 0, dCells = 0, dMax = 0;
        for (int i = total - 1; i >= 0; i--) {
            EngineChange c = shell.get(i);
            long t1 = System.nanoTime();
            SealEngine.BatchResult r = e.applyChanges(List.of(EngineChange.passable(c.x, c.y, c.z)));
            long d = System.nanoTime() - t1;
            if (d > dMax) dMax = d;
            dAdded += r.addedA;
            dRemoved += r.removedA;
            dSplits += r.splits;
            dFloods += r.floodRuns;
            dCells += fieldLong(r, "ownerCellsReblocked");
        }
        long ns2 = System.nanoTime() - t2;
        System.out.printf(Locale.ROOT,
                "shell_perblock_destroy steps=%d total=%.1f ms avg=%.3f us/op maxOp=%.2f ms added=%d removed=%d splits=%d floods=%d ownerCells=%d A=%d groups=%d%n",
                total, ns2 / 1e6, ns2 / 1000.0 / total, dMax / 1e6, dAdded, dRemoved, dSplits, dFloods,
                dCells, e.aCount(), e.activeGroups());
    }

    /** All A+ regression scenarios requested for the incremental-ownership fix. */
    static void aplus(int reps) {
        wallPerBlockDestroy(64, 8, 80, reps);
        wallPerBlockDestroy(128, 8, 144, Math.max(1, reps - 1));
        wallPerBlockDestroy(200, 0, 1024, Math.max(1, reps - 1));
        wallPerBlockBuild(64, 8, 80, reps);
        wallPerBlockBuild(128, 8, 144, Math.max(1, reps - 1));
        wallPerBlockBuild(200, 0, 1024, Math.max(1, reps - 1));
        wallRandBatchBreak(64, 8, 80, reps);
        wallRandBatchBreak(128, 8, 144, Math.max(1, reps - 1));
        wallRandBatchBreak(200, 0, 1024, Math.max(1, reps - 1));
        shadowRepair(reps);
        interiorAdd(reps);
        if (System.getProperty("starbeam.bench.skipShell") == null) {
            shellPerBlock64();
        }
    }

    private static void memCase(String name, int side, int base, int dim, boolean wall, boolean door) {
        BinaryStarMap map = name.startsWith("manifold")
                ? aShape(64, 64, 64, TwoLevelBench::manifoldA)
                : roomMap(side, base, dim, wall, door);
        SealEngine e = new SealEngine(map);
        e.rebuildIndexFromMap();
        long used = -1;
        for (int i = 0; i < 4; i++) {
            System.gc();
            try {
                Thread.sleep(120);
            } catch (InterruptedException ignored) {
            }
            Runtime rt = Runtime.getRuntime();
            used = (rt.totalMemory() - rt.freeMemory()) / (1024 * 1024);
        }
        System.out.printf(Locale.ROOT, "%-12s A=%d groups=%d heapUsedMB=%d %s%n",
                name, e.aCount(), e.activeGroups(), used, owners(e.statsLine()));
    }

    public static void main(String[] args) {
        String section = args.length > 0 ? args[0] : "all";
        int reps = args.length > 1 ? Integer.parseInt(args[1]) : DEFAULT_REPS;
        boolean all = section.equals("all");
        if (all || section.equals("shell200")) {
            shell200(reps);
        }
        if (all || section.equals("shell128")) {
            shell(128, 8, 144, Math.max(1, reps - 1));
        }
        if (all || section.equals("shell64")) {
            shell(64, 8, 80, reps);
        }
        if (all || section.equals("pipe")) {
            pipeGrid(reps);
        }
        if (all || section.equals("manifold")) {
            manifold(reps);
        }
        if (all || section.equals("wallbuild")) {
            wallBuild(Math.max(1, reps));
        }
        if (all || section.equals("fastneg")) {
            fastNegation(reps);
        }
        if (all || section.equals("aplus")) {
            aplus(reps);
        }
        if (section.equals("shadow")) {
            shadowRepair(reps);
        }
        if (section.equals("interior")) {
            interiorAdd(reps);
        }
        if (all || section.equals("memory")) {
            memory();
        }
    }
}
