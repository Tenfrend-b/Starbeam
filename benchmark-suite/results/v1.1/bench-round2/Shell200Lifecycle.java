package dev.starbeam.engine;

import dev.starbeam.engine.SealEngine.EngineChange;

import java.io.BufferedWriter;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.OutputStreamWriter;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;

/**
 * Starbeam 1.1 targeted probe: shell200 (200^3 outer shell, 198^3 interior air, A=7,762,392) lifecycle.
 *
 * <p>Official Geometry placement: 208^3 domain; region 2..201; interior 3..200; shell = 6*198^2 = 235,224
 * barrier cells (exactly one coordinate at 2 or 201, other two in 3..200); source (101,101,101).
 * Build/removal order = source-distance order (same as Round2Bench shell_perblock_* / Geometry.orderedCells:
 * sort by squared distance to source, tie by index).</p>
 *
 * <p>Measured phases (pure engine applyChanges; oracle/verify/isOpen excluded from timings):
 * one_shot_create (rebuildIndexFromMap), perblock_create (from all-PASSABLE, one barrier per op),
 * batch_create (all shell barriers in one applyChanges), batch_destroy (all shell barriers passable in one
 * applyChanges from a complete room), perblock_destroy (reverse order one op per step, hard time cap).</p>
 *
 * <p>Compiled against the frozen old 1.1-final API; new counters (fastNegated, owner*, nanos) are read by
 * reflection. Run with the final optimised jar on the classpath.</p>
 */
public final class Shell200Lifecycle {
    static final int D = 208;
    static final int LO = 3, HI = 200;       // interior air coordinates
    static final int SHELL_LO = 2, SHELL_HI = 201;
    static final int SRC = 101;
    static final int A_FULL = 7762392;
    static final int GROUPS_FULL = 1;
    static final int BARRIER_COUNT = 235224;

    static final String[] SUMMARY_COLS = {
            "phase", "run_tag", "engine", "order", "n", "reps", "steps_completed", "steps_total",
            "total_ms", "mean_ms", "min_ms", "p50_ms", "p70_ms", "p80_ms", "p95_ms", "p99_ms", "max_ms",
            "first_step_ms", "last_step_ms", "batch_nanos_sum_ms", "wall_vs_batch_pct",
            "removedA", "addedA", "splits", "merges", "splitAttempts", "floodRuns", "floodVisitedCells",
            "floodVisitedPages", "pagesRebuilt", "fallbackFloods", "fastNegated", "fastNegationMisses",
            "ownerPagesReblocked", "ownerCellsReblocked", "ownerBlockRelabels", "ownerReblockNanos",
            "ownerAdjacencyNanos", "ownerFloodNanos", "ownerWarmNanos", "counter_scope",
            "aBefore", "aAfter", "groupsBefore", "groupsAfter", "isOpen", "sealed", "verdictCached",
            "verifyOk", "verifyMs", "oracleMatch", "oracleMs", "expectedA", "expectedGroups", "sizeMatch",
            "status", "notes"
    };

    static final String[] STEP_COLS = {
            "step", "order", "barrier_index", "wall_ns", "wall_ms", "batch_nanos_ms",
            "aBefore", "aAfter", "removedA", "addedA", "splits", "merges", "splitAttempts", "groupsAfter",
            "floodRuns", "floodVisitedCells", "floodVisitedPages", "pagesRebuilt", "fallbackFloods",
            "fastNegated", "fastNegationMisses",
            "ownerPagesReblocked", "ownerCellsReblocked", "ownerBlockRelabels", "ownerReblockNanos",
            "ownerAdjacencyNanos", "ownerFloodNanos", "ownerWarmNanos", "note"
    };

    static final String RUN_TAG = System.getProperty("round2.tag", "shell200-lifecycle");
    static final String ENGINE_LABEL = System.getProperty("round2.engine", "unknown");

    static long[] barrierCells; // engine idx of 235,224 shell barrier cells, in source-distance order
    static boolean[] isShell;   // over D^3

    // ---------------- helpers ----------------
    static String ms(long ns) { return String.format(Locale.ROOT, "%.4f", ns / 1_000_000.0); }

    static int optInt(Object o, String name, int missing) {
        if (o == null) return missing;
        try { return o.getClass().getField(name).getInt(o); } catch (Throwable t) { return missing; }
    }
    static long optLong(Object o, String name, long missing) {
        if (o == null) return missing;
        try { return o.getClass().getField(name).getLong(o); } catch (Throwable t) { return missing; }
    }
    static String optStr(Object o, String name) {
        if (o == null) return "";
        try {
            Object v = o.getClass().getField(name).get(o);
            return v == null ? "" : String.valueOf(v);
        } catch (Throwable t) { return ""; }
    }

    static String fmtCounters(Object br, String field, boolean isLong) {
        if (br == null) return "";
        if (isLong) { long v = optLong(br, field, Long.MIN_VALUE); return v == Long.MIN_VALUE ? "" : String.valueOf(v); }
        int v = optInt(br, field, Integer.MIN_VALUE); return v == Integer.MIN_VALUE ? "" : String.valueOf(v);
    }

    static int x(int idx) { return idx % D; }
    static int y(int idx) { return (idx / D) / D; }
    static int z(int idx) { return (idx / D) % D; }
    static int idx(int x, int y, int z) { return (y * D + z) * D + x; }

    static void buildGeometry() {
        isShell = new boolean[D * D * D];
        int count = 0;
        for (int x = SHELL_LO; x <= SHELL_HI; x++)
            for (int y = SHELL_LO; y <= SHELL_HI; y++)
                for (int z = SHELL_LO; z <= SHELL_HI; z++) {
                    int extremes = (x == SHELL_LO || x == SHELL_HI ? 1 : 0) + (y == SHELL_LO || y == SHELL_HI ? 1 : 0)
                            + (z == SHELL_LO || z == SHELL_HI ? 1 : 0);
                    if (extremes == 1) { isShell[idx(x, y, z)] = true; count++; }
                }
        if (count != BARRIER_COUNT) throw new IllegalStateException("barrier count " + count + " != " + BARRIER_COUNT);
        List<int[]> cells = new ArrayList<>(count);
        for (int i = 0; i < isShell.length; i++) if (isShell[i]) cells.add(new int[]{i});
        cells.sort((a, b) -> {
            long ka = key(a[0]), kb = key(b[0]);
            return Long.compare(ka, kb);
        });
        barrierCells = new long[count];
        for (int i = 0; i < count; i++) barrierCells[i] = cells.get(i)[0];
    }

    static long key(int i) {
        long dx = x(i) - SRC, dy = y(i) - SRC, dz = z(i) - SRC;
        long dist2 = dx * dx + dy * dy + dz * dz;
        return (dist2 << 32) | (i & 0xFFFFFFFFL);
    }

    static BinaryStarMap emptyMap() {
        BinaryStarMap m = new BinaryStarMap(D, D, D);
        m.resetAllPassable();
        return m;
    }

    static BinaryStarMap fullMap(long[] mapFillOut) {
        long t0 = System.nanoTime();
        BinaryStarMap m = new BinaryStarMap(D, D, D);
        m.resetAllPassable();
        for (long c : barrierCells) {
            int i = (int) c;
            m.setBarrier(x(i), y(i), z(i), true);
        }
        if (mapFillOut != null) mapFillOut[0] = System.nanoTime() - t0;
        return m;
    }

    static SealEngine emptyEngine() {
        SealEngine e = new SealEngine(emptyMap());
        e.rebuildIndexFromMap();
        return e;
    }

    static SealEngine baselineEngine(long[] mapFillOut) {
        SealEngine e = new SealEngine(fullMap(mapFillOut));
        e.rebuildIndexFromMap();
        return e;
    }

    static List<EngineChange> barrierChanges() {
        List<EngineChange> cs = new ArrayList<>(BARRIER_COUNT);
        for (long c : barrierCells) { int i = (int) c; cs.add(EngineChange.barrier(x(i), y(i), z(i))); }
        return cs;
    }

    static List<EngineChange> passableChanges() {
        List<EngineChange> cs = new ArrayList<>(BARRIER_COUNT);
        for (long c : barrierCells) { int i = (int) c; cs.add(EngineChange.passable(x(i), y(i), z(i))); }
        return cs;
    }

    static int[] sortedGroupSizes(SealEngine e) {
        List<Integer> ids = e.groupIds();
        int[] out = new int[ids.size()];
        for (int i = 0; i < out.length; i++) out[i] = e.sizeOf(ids.get(i));
        Arrays.sort(out);
        return out;
    }

    static String sizesText(int[] a) {
        StringBuilder sb = new StringBuilder();
        for (int i = 0; i < a.length; i++) { if (i > 0) sb.append('/'); sb.append(a[i]); }
        return sb.toString();
    }

    static final class CheckResult {
        boolean verifyOk; long verifyNs; boolean oracleRan; boolean oracleMatch; long oracleNs;
        int a; int groups; boolean isOpen; boolean sealed; boolean verdictCached; boolean sizeOk; String notes = "";
    }

    /** verify + currentPartition vs oraclePartition + expected sizes + isOpen (SEALED). Not timed inside applyChanges. */
    static CheckResult check(SealEngine e, int[] expectedSizes) {
        CheckResult r = new CheckResult();
        r.a = e.aCount(); r.groups = e.activeGroups();
        int[] got = sortedGroupSizes(e);
        r.sizeOk = Arrays.equals(got, expectedSizes == null ? got : expectedSizes) && (expectedSizes == null || r.a == sum(expectedSizes));
        long v0 = System.nanoTime();
        SealEngine.Verification v = e.verify();
        r.verifyNs = System.nanoTime() - v0;
        r.verifyOk = v.ok;
        if (!v.ok) r.notes += "verify:" + v + "; ";
        long c0 = System.nanoTime();
        long[] cur = e.currentPartition();
        long c1 = System.nanoTime();
        long[] orc = e.oraclePartition();
        long c2 = System.nanoTime();
        r.oracleRan = true;
        r.oracleMatch = Arrays.equals(cur, orc);
        r.oracleNs = (c1 - c0) + (c2 - c1);
        int[] orcSizes = new int[orc.length];
        for (int i = 0; i < orc.length; i++) orcSizes[i] = orc[i] == 0 ? 0 : 1;
        // just record partition equality; sizes compared via groupIds
        if (r.groups > 0) {
            int g = e.groupIds().get(0);
            long o0 = System.nanoTime();
            boolean open = e.isOpen(g);
            long o1 = System.nanoTime();
            boolean cached = e.verdictCached(g);
            r.isOpen = open;
            r.sealed = !open;
            r.verdictCached = cached;
            r.notes += "isOpen=" + open + (open ? "(OPEN)" : "(SEALED)") + " verdictCached=" + cached + " isOpenMs=" + ms(o1 - o0) + "; ";
        }
        return r;
    }

    static int sum(int[] a) { int s = 0; for (int v : a) s += v; return s; }

    static long percentile(long[] sorted, double q) {
        int n = sorted.length;
        int i = (int) Math.ceil(q * n) - 1;
        if (i < 0) i = 0;
        if (i >= n) i = n - 1;
        return sorted[i];
    }

    static final class Row {
        final LinkedHashMap<String, String> m = new LinkedHashMap<>();
        Row p(String k, Object v) { if (v != null) m.put(k, String.valueOf(v)); return this; }
    }

    static void writeCsv(BufferedWriter w, String[] cols, Map<String, String> m) throws IOException {
        StringBuilder sb = new StringBuilder(384);
        for (int i = 0; i < cols.length; i++) {
            if (i > 0) sb.append(',');
            String v = m.get(cols[i]);
            if (v != null && (v.indexOf(',') >= 0 || v.indexOf('"') >= 0 || v.indexOf('\n') >= 0 || v.indexOf('\r') >= 0)) {
                sb.append('"').append(v.replace("\"", "\"\"")).append('"');
            } else if (v != null) sb.append(v);
        }
        sb.append('\n');
        w.write(sb.toString());
    }

    static String colOrBlank(Object br, String field, boolean isLong) {
        if (br == null) return "";
        if (isLong) {
            long v = optLong(br, field, Long.MIN_VALUE);
            return v == Long.MIN_VALUE ? "" : String.valueOf(v);
        }
        int v = optInt(br, field, Integer.MIN_VALUE);
        return v == Integer.MIN_VALUE ? "" : String.valueOf(v);
    }

    static void putCounters(Map<String, String> m, Object br) {
        if (br == null) return;
        m.put("removedA", colOrBlank(br, "removedA", false));
        m.put("addedA", colOrBlank(br, "addedA", false));
        m.put("splits", colOrBlank(br, "splits", false));
        m.put("merges", colOrBlank(br, "merges", false));
        m.put("splitAttempts", colOrBlank(br, "splitAttempts", false));
        m.put("floodRuns", colOrBlank(br, "floodRuns", true));
        m.put("floodVisitedCells", colOrBlank(br, "floodVisitedCells", true));
        m.put("floodVisitedPages", colOrBlank(br, "floodVisitedPages", true));
        m.put("pagesRebuilt", colOrBlank(br, "pagesRebuilt", true));
        m.put("fallbackFloods", colOrBlank(br, "fallbackFloods", false));
        m.put("fastNegated", colOrBlank(br, "fastNegated", false));
        m.put("fastNegationMisses", colOrBlank(br, "fastNegationMisses", false));
        m.put("ownerPagesReblocked", colOrBlank(br, "ownerPagesReblocked", false));
        m.put("ownerCellsReblocked", colOrBlank(br, "ownerCellsReblocked", true));
        m.put("ownerBlockRelabels", colOrBlank(br, "ownerBlockRelabels", true));
        m.put("ownerReblockNanos", colOrBlank(br, "ownerReblockNanos", true));
        m.put("ownerAdjacencyNanos", colOrBlank(br, "ownerAdjacencyNanos", true));
        m.put("ownerFloodNanos", colOrBlank(br, "ownerFloodNanos", true));
        m.put("ownerWarmNanos", colOrBlank(br, "ownerWarmNanos", true));
    }

    static final class StepSums {
        long removedA, addedA, splits, merges, splitAttempts, floodRuns, floodVisitedCells, floodVisitedPages,
                pagesRebuilt, fallbackFloods, fastNegated, fastNegationMisses, ownerPages, ownerCells, ownerRelabels,
                ownerReblockNanos, ownerAdjacencyNanos, ownerFloodNanos, ownerWarmNanos, batchNanos;
        void add(Object br) {
            removedA += optInt(br, "removedA", 0);
            addedA += optInt(br, "addedA", 0);
            splits += optInt(br, "splits", 0);
            merges += optInt(br, "merges", 0);
            splitAttempts += optInt(br, "splitAttempts", 0);
            floodRuns += optLong(br, "floodRuns", 0);
            floodVisitedCells += optLong(br, "floodVisitedCells", 0);
            floodVisitedPages += optLong(br, "floodVisitedPages", 0);
            pagesRebuilt += optLong(br, "pagesRebuilt", 0);
            fallbackFloods += optInt(br, "fallbackFloods", 0);
            fastNegated += optInt(br, "fastNegated", 0);
            fastNegationMisses += optInt(br, "fastNegationMisses", 0);
            ownerPages += optLong(br, "ownerPagesReblocked", 0);
            ownerCells += optLong(br, "ownerCellsReblocked", 0);
            ownerRelabels += optLong(br, "ownerBlockRelabels", 0);
            ownerReblockNanos += optLong(br, "ownerReblockNanos", 0);
            ownerAdjacencyNanos += optLong(br, "ownerAdjacencyNanos", 0);
            ownerFloodNanos += optLong(br, "ownerFloodNanos", 0);
            ownerWarmNanos += optLong(br, "ownerWarmNanos", 0);
            batchNanos += optLong(br, "nanos", 0);
        }
    }

    static long[] resize(long[] a, int n) { return n <= a.length ? a : Arrays.copyOf(a, Math.max(n, a.length * 2)); }

    static Row buildRow(String phase, String order, int n, int reps, int stepsCompleted, int stepsTotal, long[] stepNs,
                        long firstNs, long lastNs, StepSums sums, int aBefore, int aAfter, int gBefore, int gAfter,
                        CheckResult ch, String expectedSizes, String counterScope, String status, String notes) {
        Row r = new Row();
        r.p("phase", phase).p("run_tag", RUN_TAG).p("engine", ENGINE_LABEL).p("order", order)
                .p("n", n).p("reps", reps).p("steps_completed", stepsCompleted).p("steps_total", stepsTotal);
        int count = (stepNs != null && n > 0) ? Math.min(n, stepNs.length) : 0;
        if (count > 0) {
            long[] d = Arrays.copyOf(stepNs, count);
            Arrays.sort(d);
            long total = 0;
            for (long v : d) total += v;
            r.p("total_ms", ms(total)).p("mean_ms", ms(total / d.length)).p("min_ms", ms(d[0]))
                    .p("p50_ms", ms(percentile(d, 0.50))).p("p70_ms", ms(percentile(d, 0.70)))
                    .p("p80_ms", ms(percentile(d, 0.80))).p("p95_ms", ms(percentile(d, 0.95)))
                    .p("p99_ms", ms(percentile(d, 0.99))).p("max_ms", ms(d[d.length - 1]))
                    .p("first_step_ms", ms(firstNs)).p("last_step_ms", ms(lastNs));
        } else {
            r.p("total_ms", ms(0));
        }
        if (sums != null) {
            r.p("batch_nanos_sum_ms", sums.batchNanos == 0 ? "" : ms(sums.batchNanos));
            r.p("removedA", sums.removedA).p("addedA", sums.addedA).p("splits", sums.splits).p("merges", sums.merges)
                    .p("splitAttempts", sums.splitAttempts).p("floodRuns", sums.floodRuns)
                    .p("floodVisitedCells", sums.floodVisitedCells).p("floodVisitedPages", sums.floodVisitedPages)
                    .p("pagesRebuilt", sums.pagesRebuilt).p("fallbackFloods", sums.fallbackFloods)
                    .p("fastNegated", sums.fastNegated).p("fastNegationMisses", sums.fastNegationMisses)
                    .p("ownerPagesReblocked", sums.ownerPages).p("ownerCellsReblocked", sums.ownerCells)
                    .p("ownerBlockRelabels", sums.ownerRelabels).p("ownerReblockNanos", sums.ownerReblockNanos)
                    .p("ownerAdjacencyNanos", sums.ownerAdjacencyNanos).p("ownerFloodNanos", sums.ownerFloodNanos)
                    .p("ownerWarmNanos", sums.ownerWarmNanos);
        }
        r.p("counter_scope", counterScope).p("aBefore", aBefore).p("aAfter", aAfter)
                .p("groupsBefore", gBefore).p("groupsAfter", gAfter);
        if (ch != null) {
            r.p("isOpen", ch.groups > 0 ? ch.isOpen : "n/a").p("sealed", ch.groups > 0 ? (ch.sealed ? "true" : "false") : "n/a")
                    .p("verdictCached", ch.groups > 0 ? ch.verdictCached : "n/a")
                    .p("verifyOk", ch.verifyOk).p("verifyMs", ms(ch.verifyNs))
                    .p("oracleMatch", ch.oracleMatch).p("oracleMs", ms(ch.oracleNs))
                    .p("sizeMatch", ch.sizeOk);
        }
        r.p("expectedA", A_FULL).p("expectedGroups", expectedSizes).p("status", status).p("notes", notes);
        return r;
    }

    public static void main(String[] args) throws Exception {
        String outdir = ".";
        String mode = "all";
        int repsRebuild = 3;
        int repsBatchCreate = 2;
        int repsBatchDestroy = 3;
        double destroyCapSec = 360.0;
        boolean warmup = true;
        for (int i = 0; i < args.length; i++) {
            if ("--outdir".equals(args[i]) && i + 1 < args.length) outdir = args[++i];
            else if ("--mode".equals(args[i]) && i + 1 < args.length) mode = args[++i];
            else if ("--reps-rebuild".equals(args[i]) && i + 1 < args.length) repsRebuild = Integer.parseInt(args[++i]);
            else if ("--reps-batch-create".equals(args[i]) && i + 1 < args.length) repsBatchCreate = Integer.parseInt(args[++i]);
            else if ("--reps-batch-destroy".equals(args[i]) && i + 1 < args.length) repsBatchDestroy = Integer.parseInt(args[++i]);
            else if ("--destroy-cap-seconds".equals(args[i]) && i + 1 < args.length) destroyCapSec = Double.parseDouble(args[++i]);
            else if ("--no-warmup".equals(args[i])) warmup = false;
        }
        Path dir = Paths.get(outdir);
        Files.createDirectories(dir);
        Path rawCsv = dir.resolve("shell200_lifecycle_raw.csv");
        Path buildSteps = dir.resolve("shell200_lifecycle_steps_build.csv");
        Path destroySteps = dir.resolve("shell200_lifecycle_steps_destroy.csv");
        long tAll0 = System.nanoTime();
        buildGeometry();
        System.out.println("[lifecycle] tag=" + RUN_TAG + " engine=" + ENGINE_LABEL + " domain=" + D + "^3 shellCells=" + BARRIER_COUNT
                + " source=" + SRC + " mode=" + mode);
        if (mode.equals("check")) {
            long[] mf = new long[1];
            SealEngine e = baselineEngine(mf);
            System.out.println("[check] baseline map_fill=" + ms(mf[0]) + "ms A=" + e.aCount() + " groups=" + e.activeGroups()
                    + " sizes=" + sizesText(sortedGroupSizes(e)));
            CheckResult ch = check(e, new int[]{A_FULL});
            System.out.println("[check] verify=" + ch.verifyOk + " oracleMatch=" + ch.oracleMatch + " sizeOk=" + ch.sizeOk
                    + " isOpen=" + ch.isOpen + " sealed=" + ch.sealed + " verdictCached=" + ch.verdictCached);
            return;
        }
        List<Map<String, String>> rows = new ArrayList<>();
        try (BufferedWriter bw = new BufferedWriter(new OutputStreamWriter(new FileOutputStream(rawCsv.toFile()), StandardCharsets.UTF_8), 1 << 16);
             BufferedWriter sbw = new BufferedWriter(new OutputStreamWriter(new FileOutputStream(buildSteps.toFile()), StandardCharsets.UTF_8), 1 << 20);
             BufferedWriter dbw = new BufferedWriter(new OutputStreamWriter(new FileOutputStream(destroySteps.toFile()), StandardCharsets.UTF_8), 1 << 20)) {
            sbw.write(String.join(",", STEP_COLS));
            sbw.newLine();
            dbw.write(String.join(",", STEP_COLS));
            dbw.newLine();
            // ---------------- warmup ----------------
            if (warmup) {
                long w0 = System.nanoTime();
                baselineEngine(null);
                if (mode.equals("all") || mode.equals("create") || mode.equals("batch")) {
                    SealEngine we = emptyEngine();
                    for (int k = 0; k < 4000; k++) {
                        long c = barrierCells[k];
                        we.applyChanges(List.of(EngineChange.barrier(x((int) c), y((int) c), z((int) c))));
                    }
                    we = emptyEngine();
                    we.applyChanges(barrierChanges());
                }
                if (mode.equals("all") || mode.equals("destroy") || mode.equals("batch")) {
                    SealEngine wd = baselineEngine(null);
                    for (int k = BARRIER_COUNT - 1; k >= BARRIER_COUNT - 2000; k--) {
                        long c = barrierCells[k];
                        wd.applyChanges(List.of(EngineChange.passable(x((int) c), y((int) c), z((int) c))));
                    }
                    wd.applyChanges(passableChanges());
                }
                System.out.println("[lifecycle] warmup done in " + ms(System.nanoTime() - w0) + " ms");
            }
            // ---------------- phase 1: one-shot create (rebuildIndexFromMap) confirm ----------------
            if (mode.equals("all") || mode.equals("create")) {
                long[] repNs = new long[repsRebuild];
                long[] mapFills = new long[repsRebuild];
                SealEngine last = null;
                for (int rep = 0; rep < repsRebuild; rep++) {
                    BinaryStarMap m = fullMap(mapFills);
                    SealEngine e = new SealEngine(m);
                    long t0 = System.nanoTime();
                    e.rebuildIndexFromMap();
                    long t1 = System.nanoTime();
                    repNs[rep] = t1 - t0;
                    last = e;
                    System.out.println("[one_shot_create] rep=" + rep + " map_fill=" + ms(mapFills[rep]) + "ms rebuild=" + ms(repNs[rep])
                            + "ms A=" + e.aCount() + " groups=" + e.activeGroups());
                }
                CheckResult ch = check(last, new int[]{A_FULL});
                long[] d = repNs.clone(); Arrays.sort(d);
                long total = 0; for (long v : d) total += v;
                Row r = new Row().p("phase", "one_shot_create_rebuild").p("run_tag", RUN_TAG).p("engine", ENGINE_LABEL)
                        .p("order", "rebuildIndexFromMap").p("n", repsRebuild).p("reps", repsRebuild)
                        .p("steps_completed", repsRebuild).p("steps_total", repsRebuild)
                        .p("total_ms", ms(total)).p("mean_ms", ms(total / repsRebuild)).p("min_ms", ms(d[0]))
                        .p("p50_ms", ms(percentile(d, 0.50))).p("p70_ms", ms(percentile(d, 0.70))).p("p80_ms", ms(percentile(d, 0.80)))
                        .p("p95_ms", ms(percentile(d, 0.95))).p("p99_ms", ms(percentile(d, 0.99))).p("max_ms", ms(d[d.length - 1]))
                        .p("counter_scope", "n/a").p("aBefore", 0).p("aAfter", last.aCount()).p("groupsBefore", 0).p("groupsAfter", last.activeGroups())
                        .p("isOpen", ch.isOpen).p("sealed", ch.sealed ? "true" : "false").p("verdictCached", ch.verdictCached)
                        .p("verifyOk", ch.verifyOk).p("verifyMs", ms(ch.verifyNs)).p("oracleMatch", ch.oracleMatch).p("oracleMs", ms(ch.oracleNs))
                        .p("sizeMatch", ch.sizeOk).p("expectedA", A_FULL).p("expectedGroups", String.valueOf(A_FULL))
                        .p("status", "completed")
                        .p("notes", "fresh map with 235,224 shell barriers + rebuildIndexFromMap only; map_fill=" + ms(mapFills[repsRebuild - 1])
                                + "ms (not included); confirm run; canonical Round2 n=2 values also in lifecycle CSV; " + ch.notes);
                rows.add(r.m);
                // ---------------- phase 2: per-block initial create from all-PASSABLE ----------------
                long[] mf = new long[1];
                SealEngine e = emptyEngine();
                System.out.println("[perblock_create] start A=" + e.aCount() + " groups=" + e.activeGroups() + " steps=" + BARRIER_COUNT);
                long[] stepNs = new long[0];
                StepSums sums = new StepSums();
                long firstNs = 0, lastNs = 0;
                int a25 = -1, g25 = -1, a50 = -1, g50 = -1, a75 = -1, g75 = -1;
                BufferedWriter w = sbw;
                long tP0 = System.nanoTime();
                for (int k = 0; k < BARRIER_COUNT; k++) {
                    long c = barrierCells[k];
                    int before = e.aCount();
                    long t0 = System.nanoTime();
                    SealEngine.BatchResult br = e.applyChanges(List.of(EngineChange.barrier(x((int) c), y((int) c), z((int) c))));
                    long ns = System.nanoTime() - t0;
                    stepNs = resize(stepNs, k + 1);
                    stepNs[k] = ns;
                    if (k == 0) firstNs = ns;
                    lastNs = ns;
                    sums.add(br);
                    Map<String, String> sm = new LinkedHashMap<>();
                    sm.put("step", String.valueOf(k));
                    sm.put("order", "source_distance");
                    sm.put("barrier_index", String.valueOf(c));
                    sm.put("wall_ns", String.valueOf(ns)); sm.put("wall_ms", ms(ns));
                    sm.put("batch_nanos_ms", ms(optLong(br, "nanos", 0)));
                    sm.put("aBefore", String.valueOf(before)); sm.put("aAfter", String.valueOf(br.aAfter));
                    sm.put("removedA", String.valueOf(br.removedA)); sm.put("addedA", String.valueOf(br.addedA));
                    sm.put("splits", String.valueOf(br.splits)); sm.put("merges", String.valueOf(br.merges));
                    sm.put("splitAttempts", String.valueOf(br.splitAttempts)); sm.put("groupsAfter", String.valueOf(br.groupsAfter));
                    sm.put("floodRuns", String.valueOf(br.floodRuns)); sm.put("floodVisitedCells", String.valueOf(br.floodVisitedCells));
                    sm.put("floodVisitedPages", String.valueOf(br.floodVisitedPages)); sm.put("pagesRebuilt", String.valueOf(br.pagesRebuilt));
                    sm.put("fallbackFloods", String.valueOf(br.fallbackFloods));
                    sm.put("fastNegated", colOrBlank(br, "fastNegated", false));
                    sm.put("fastNegationMisses", colOrBlank(br, "fastNegationMisses", false));
                    sm.put("ownerPagesReblocked", colOrBlank(br, "ownerPagesReblocked", false));
                    sm.put("ownerCellsReblocked", colOrBlank(br, "ownerCellsReblocked", true));
                    sm.put("ownerBlockRelabels", colOrBlank(br, "ownerBlockRelabels", true));
                    sm.put("ownerReblockNanos", colOrBlank(br, "ownerReblockNanos", true));
                    sm.put("ownerAdjacencyNanos", colOrBlank(br, "ownerAdjacencyNanos", true));
                    sm.put("ownerFloodNanos", colOrBlank(br, "ownerFloodNanos", true));
                    sm.put("ownerWarmNanos", colOrBlank(br, "ownerWarmNanos", true));
                    sm.put("note", "");
                    writeCsv(w, STEP_COLS, sm);
                    int placed = k + 1;
                    if (placed == BARRIER_COUNT / 4) { a25 = e.aCount(); g25 = e.activeGroups(); w.flush(); System.out.println("[perblock_create] 25% step=" + placed + " A=" + a25 + " groups=" + g25 + " elapsed=" + ms(System.nanoTime() - tP0) + "ms"); }
                    if (placed == BARRIER_COUNT / 2) { a50 = e.aCount(); g50 = e.activeGroups(); System.out.println("[perblock_create] 50% step=" + placed + " A=" + a50 + " groups=" + g50 + " elapsed=" + ms(System.nanoTime() - tP0) + "ms"); }
                    if (placed == 3 * BARRIER_COUNT / 4) { a75 = e.aCount(); g75 = e.activeGroups(); System.out.println("[perblock_create] 75% step=" + placed + " A=" + a75 + " groups=" + g75 + " elapsed=" + ms(System.nanoTime() - tP0) + "ms"); }
                    if (placed % 25000 == 0) w.flush();
                }
                w.flush();
                long tP1 = System.nanoTime();
                CheckResult chP = check(e, new int[]{A_FULL});
                System.out.println("[perblock_create] done total=" + ms(tP1 - tP0) + "ms A=" + e.aCount() + " groups=" + e.activeGroups()
                        + " verify=" + chP.verifyOk + " oracleMatch=" + chP.oracleMatch + " sealed=" + chP.sealed);
                Row rp = buildRow("perblock_create", "source_distance", BARRIER_COUNT, 1, BARRIER_COUNT, BARRIER_COUNT, stepNs, firstNs, lastNs,
                        sums, 0, e.aCount(), 0, e.activeGroups(), chP, String.valueOf(A_FULL), "sum_over_steps", "completed",
                        "from all-PASSABLE empty map; one EngineChange.barrier per applyChanges; " + BARRIER_COUNT
                                + " steps; A/groups at 25%/50%/75% = " + a25 + "/" + g25 + ", " + a50 + "/" + g50 + ", " + a75 + "/" + g75
                                + "; map_fill+rebuild excluded; " + chP.notes);
                rows.add(rp.m);
                System.out.println("[perblock_create] row: total=" + ms(tP1 - tP0) + "ms");
            }
            // ---------------- phase 3: batch initial create (all barriers in one applyChanges) ----------------
            if (mode.equals("all") || mode.equals("create") || mode.equals("batch")) {
                long[] repNs = new long[repsBatchCreate];
                long[] batchNsArr = new long[repsBatchCreate];
                StepSums sumLast = null;
                CheckResult chB = null;
                for (int rep = 0; rep < repsBatchCreate; rep++) {
                    SealEngine e = emptyEngine();
                    List<EngineChange> cs = barrierChanges();
                    long t0 = System.nanoTime();
                    SealEngine.BatchResult br = e.applyChanges(cs);
                    long t1 = System.nanoTime();
                    repNs[rep] = t1 - t0;
                    batchNsArr[rep] = optLong(br, "nanos", 0);
                    System.out.println("[batch_create] rep=" + rep + " wall=" + ms(repNs[rep]) + "ms batchNanos=" + ms(batchNsArr[rep]) + "ms A=" + e.aCount()
                            + " groups=" + e.activeGroups() + " removedA=" + br.removedA + " addedA=" + br.addedA + " merges=" + br.merges
                            + " floods=" + br.floodRuns + " pagesRebuilt=" + br.pagesRebuilt);
                    if (rep == repsBatchCreate - 1) {
                        chB = check(e, new int[]{A_FULL});
                        sumLast = new StepSums(); sumLast.add(br);
                        sumLast.batchNanos = batchNsArr[rep];
                        lastBatchBr = br;
                    }
                }
                long[] d = repNs.clone(); Arrays.sort(d);
                long total = 0; for (long v : d) total += v;
                long bn = 0; for (long v : batchNsArr) bn += v;
                Row r = new Row().p("phase", "batch_create").p("run_tag", RUN_TAG).p("engine", ENGINE_LABEL)
                        .p("order", "all_shell_barriers_one_batch").p("n", repsBatchCreate).p("reps", repsBatchCreate)
                        .p("steps_completed", repsBatchCreate).p("steps_total", repsBatchCreate)
                        .p("total_ms", ms(total)).p("mean_ms", ms(total / repsBatchCreate)).p("min_ms", ms(d[0]))
                        .p("p50_ms", ms(percentile(d, 0.50))).p("p70_ms", ms(percentile(d, 0.70))).p("p80_ms", ms(percentile(d, 0.80)))
                        .p("p95_ms", ms(percentile(d, 0.95))).p("p99_ms", ms(percentile(d, 0.99))).p("max_ms", ms(d[d.length - 1]))
                        .p("batch_nanos_sum_ms", ms(bn)).p("wall_vs_batch_pct", String.format(Locale.ROOT, "%.2f", bn == 0 ? 0 : 100.0 * (total - bn) / total));
                putCounters(r.m, lastBatchBr);
                r.p("counter_scope", "per_rep").p("aBefore", 0).p("aAfter", A_FULL).p("groupsBefore", 0).p("groupsAfter", GROUPS_FULL)
                        .p("isOpen", chB.isOpen).p("sealed", chB.sealed ? "true" : "false").p("verdictCached", chB.verdictCached)
                        .p("verifyOk", chB.verifyOk).p("verifyMs", ms(chB.verifyNs)).p("oracleMatch", chB.oracleMatch).p("oracleMs", ms(chB.oracleNs))
                        .p("sizeMatch", chB.sizeOk).p("expectedA", A_FULL).p("expectedGroups", String.valueOf(A_FULL)).p("status", "completed")
                        .p("notes", "from all-PASSABLE empty map; one applyChanges with all 235,224 EngineChange.barrier; BatchResult.nanos from engine; per-rep counters shown (all reps identical); " + chB.notes);
                rows.add(r.m);
            }
            // ---------------- phase 4: batch destroy (all shell barriers passable from complete room) ----------------
            if (mode.equals("all") || mode.equals("destroy") || mode.equals("batch")) {
                long[] repNs = new long[repsBatchDestroy];
                long[] batchNsArr = new long[repsBatchDestroy];
                long[] baseMs = new long[repsBatchDestroy];
                SealEngine lastE = null; SealEngine.BatchResult lastBr = null;
                for (int rep = 0; rep < repsBatchDestroy; rep++) {
                    long[] mf = new long[1];
                    long b0 = System.nanoTime();
                    SealEngine e = baselineEngine(mf);
                    long b1 = System.nanoTime();
                    baseMs[rep] = b1 - b0;
                    if (e.aCount() != A_FULL || e.activeGroups() != GROUPS_FULL) throw new IllegalStateException("batch_destroy pre-state A=" + e.aCount());
                    List<EngineChange> cs = passableChanges();
                    long t0 = System.nanoTime();
                    SealEngine.BatchResult br = e.applyChanges(cs);
                    long t1 = System.nanoTime();
                    repNs[rep] = t1 - t0;
                    batchNsArr[rep] = optLong(br, "nanos", 0);
                    System.out.println("[batch_destroy] rep=" + rep + " wall=" + ms(repNs[rep]) + "ms batchNanos=" + ms(batchNsArr[rep]) + "ms A=" + e.aCount()
                            + " groups=" + e.activeGroups() + " removedA=" + br.removedA + " addedA=" + br.addedA + " splits=" + br.splits
                            + " floods=" + br.floodRuns + " pagesRebuilt=" + br.pagesRebuilt + " baselineBuild=" + ms(baseMs[rep]) + "ms");
                    lastE = e; lastBr = br;
                }
                CheckResult chD = check(lastE, new int[0]);
                long[] d = repNs.clone(); Arrays.sort(d);
                long total = 0; for (long v : d) total += v;
                long bn = 0; for (long v : batchNsArr) bn += v;
                Row r = new Row().p("phase", "batch_destroy").p("run_tag", RUN_TAG).p("engine", ENGINE_LABEL)
                        .p("order", "all_shell_barriers_passable_one_batch").p("n", repsBatchDestroy).p("reps", repsBatchDestroy)
                        .p("steps_completed", repsBatchDestroy).p("steps_total", repsBatchDestroy)
                        .p("total_ms", ms(total)).p("mean_ms", ms(total / repsBatchDestroy)).p("min_ms", ms(d[0]))
                        .p("p50_ms", ms(percentile(d, 0.50))).p("p70_ms", ms(percentile(d, 0.70))).p("p80_ms", ms(percentile(d, 0.80)))
                        .p("p95_ms", ms(percentile(d, 0.95))).p("p99_ms", ms(percentile(d, 0.99))).p("max_ms", ms(d[d.length - 1]))
                        .p("batch_nanos_sum_ms", ms(bn)).p("wall_vs_batch_pct", String.format(Locale.ROOT, "%.2f", bn == 0 ? 0 : 100.0 * (total - bn) / total));
                putCounters(r.m, lastBr);
                r.p("counter_scope", "per_rep").p("aBefore", A_FULL).p("aAfter", 0).p("groupsBefore", GROUPS_FULL).p("groupsAfter", 0)
                        .p("isOpen", "n/a").p("sealed", "n/a").p("verdictCached", "n/a")
                        .p("verifyOk", chD.verifyOk).p("verifyMs", ms(chD.verifyNs)).p("oracleMatch", chD.oracleMatch).p("oracleMs", ms(chD.oracleNs))
                        .p("sizeMatch", chD.sizeOk).p("expectedA", 0).p("expectedGroups", "").p("status", "completed")
                        .p("notes", "fresh complete room per rep (baseline map_fill+build 235,224 barriers + rebuildIndexFromMap + isOpen? no, excluded; baselineBuildMs="
                                + ms(baseMs[repsBatchDestroy - 1]) + "); one applyChanges with all 235,224 EngineChange.passable; A=0/groups=0; " + chD.notes);
                rows.add(r.m);
            }
            // ---------------- phase 5: per-block destroy (reverse source-distance order, hard cap) ----------------
            if (mode.equals("all") || mode.equals("destroy")) {
                long[] mf = new long[1];
                SealEngine e = baselineEngine(mf);
                if (e.aCount() != A_FULL || e.activeGroups() != GROUPS_FULL) throw new IllegalStateException("perblock_destroy pre-state A=" + e.aCount());
                long[] stepNs = new long[0];
                StepSums sums = new StepSums();
                long firstNs = 0, lastNs = 0;
                long t0 = System.nanoTime();
                int completed = 0;
                boolean partial = false;
                for (int k = BARRIER_COUNT - 1; k >= 0; k--) {
                    if (k != BARRIER_COUNT - 1 && (System.nanoTime() - t0) / 1e9 > destroyCapSec) { partial = true; break; }
                    long c = barrierCells[k];
                    int before = e.aCount();
                    long s0 = System.nanoTime();
                    SealEngine.BatchResult br = e.applyChanges(List.of(EngineChange.passable(x((int) c), y((int) c), z((int) c))));
                    long ns = System.nanoTime() - s0;
                    int rem = BARRIER_COUNT - k; // 1..235224
                    stepNs = resize(stepNs, rem);
                    stepNs[rem - 1] = ns;
                    if (rem == 1) firstNs = ns;
                    lastNs = ns;
                    sums.add(br);
                    completed = rem;
                    Map<String, String> sm = new LinkedHashMap<>();
                    sm.put("step", String.valueOf(rem - 1));
                    sm.put("order", "reverse_source_distance");
                    sm.put("barrier_index", String.valueOf(c));
                    sm.put("wall_ns", String.valueOf(ns)); sm.put("wall_ms", ms(ns));
                    sm.put("batch_nanos_ms", ms(optLong(br, "nanos", 0)));
                    sm.put("aBefore", String.valueOf(before)); sm.put("aAfter", String.valueOf(br.aAfter));
                    sm.put("removedA", String.valueOf(br.removedA)); sm.put("addedA", String.valueOf(br.addedA));
                    sm.put("splits", String.valueOf(br.splits)); sm.put("merges", String.valueOf(br.merges));
                    sm.put("splitAttempts", String.valueOf(br.splitAttempts)); sm.put("groupsAfter", String.valueOf(br.groupsAfter));
                    sm.put("floodRuns", String.valueOf(br.floodRuns)); sm.put("floodVisitedCells", String.valueOf(br.floodVisitedCells));
                    sm.put("floodVisitedPages", String.valueOf(br.floodVisitedPages)); sm.put("pagesRebuilt", String.valueOf(br.pagesRebuilt));
                    sm.put("fallbackFloods", String.valueOf(br.fallbackFloods));
                    sm.put("fastNegated", colOrBlank(br, "fastNegated", false));
                    sm.put("fastNegationMisses", colOrBlank(br, "fastNegationMisses", false));
                    sm.put("ownerPagesReblocked", colOrBlank(br, "ownerPagesReblocked", false));
                    sm.put("ownerCellsReblocked", colOrBlank(br, "ownerCellsReblocked", true));
                    sm.put("ownerBlockRelabels", colOrBlank(br, "ownerBlockRelabels", true));
                    sm.put("ownerReblockNanos", colOrBlank(br, "ownerReblockNanos", true));
                    sm.put("ownerAdjacencyNanos", colOrBlank(br, "ownerAdjacencyNanos", true));
                    sm.put("ownerFloodNanos", colOrBlank(br, "ownerFloodNanos", true));
                    sm.put("ownerWarmNanos", colOrBlank(br, "ownerWarmNanos", true));
                    sm.put("note", partial ? "partial" : "");
                    writeCsv(dbw, STEP_COLS, sm);
                    if (rem % 5000 == 0) {
                        dbw.flush();
                        System.out.println("[perblock_destroy] removed=" + rem + "/" + BARRIER_COUNT + " elapsed=" + ms(System.nanoTime() - t0)
                                + "ms A=" + e.aCount() + " groups=" + e.activeGroups() + " lastMs=" + ms(ns));
                    }
                    if (rem == BARRIER_COUNT / 4 || rem == BARRIER_COUNT / 2 || rem == 3 * BARRIER_COUNT / 4) {
                        System.out.println("[perblock_destroy] " + (rem * 100 / BARRIER_COUNT) + "% removed=" + rem + " elapsed=" + ms(System.nanoTime() - t0)
                                + "ms A=" + e.aCount() + " groups=" + e.activeGroups());
                    }
                }
                dbw.flush();
                long t1 = System.nanoTime();
                String status = partial ? "partial_cap" : "completed";
                CheckResult chX = null;
                if (!partial) chX = check(e, new int[0]);
                System.out.println("[perblock_destroy] " + status + " removed=" + completed + "/" + BARRIER_COUNT + " total=" + ms(t1 - t0)
                        + "ms A=" + e.aCount() + " groups=" + e.activeGroups() + (chX != null ? (" verify=" + chX.verifyOk + " oracleMatch=" + chX.oracleMatch + " sizeOk=" + chX.sizeOk) : ""));
                Row rx = buildRow("perblock_destroy", "reverse_source_distance", completed, 1, completed, BARRIER_COUNT, stepNs, firstNs, lastNs,
                        sums, A_FULL, e.aCount(), GROUPS_FULL, e.activeGroups(), chX, "", "sum_over_steps", status,
                        "complete room; one EngineChange.passable per applyChanges (reverse source-distance order); cap=" + destroyCapSec
                                + "s; baseline map_fill+build+rebuild excluded (map_fill=" + ms(mf[0]) + "ms); remaining=" + (BARRIER_COUNT - completed)
                                + ";" + (partial ? " PARTIAL: stopped at cap; stats over completed steps only; " : " final A=0/groups=0; ") + (chX != null ? chX.notes : ""));
                rows.add(rx.m);
            }
        }
        // write raw summary
        try (BufferedWriter w = new BufferedWriter(new OutputStreamWriter(new FileOutputStream(rawCsv.toFile()), StandardCharsets.UTF_8), 1 << 16)) {
            w.write(String.join(",", SUMMARY_COLS));
            w.newLine();
            for (Map<String, String> m : rows) writeCsv(w, SUMMARY_COLS, m);
        }
        System.out.println("[lifecycle] DONE in " + ms(System.nanoTime() - tAll0) + " ms; raw=" + rawCsv + " rows=" + rows.size());
    }

    static SealEngine.BatchResult lastBatchBr;
}
