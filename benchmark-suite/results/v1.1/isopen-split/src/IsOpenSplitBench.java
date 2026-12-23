package dev.starbeam.engine;

import dev.starbeam.engine.SealEngine.EngineChange;

import java.io.BufferedWriter;
import java.io.Closeable;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.OutputStreamWriter;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.security.MessageDigest;
import java.time.LocalDateTime;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.HexFormat;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Random;

/**
 * IsOpen-split benchmark for the pure Starbeam engine (standalone; no Bukkit/Paper).
 *
 * <p>For every recorded operation it separates three wall-clock values:</p>
 * <ul>
 *   <li><b>apply_ns</b>: only {@link SealEngine#applyChanges(List)} (same scope as Round2Bench);</li>
 *   <li><b>isopen_ns</b>: the cold {@link SealEngine#isOpen(int)} calls for every live group after
 *       the edit (the engine's real lazy boundary/SEALED check; no boundaryOf materialisation);</li>
 *   <li><b>total_ns</b>: from just before applyChanges until the last isOpen call returned; it also
 *       contains the groupIds() enumeration between apply and the first isOpen.</li>
 * </ul>
 *
 * <p>Before every measured op the current groups' verdict caches are warmed by calling isOpen;
 * this mirrors a long-running engine whose previous state has already been queried. A group whose
 * cached verdict is invalidated by the edit is evaluated cold. All groups are queried, so
 * {@code result=SEALED} means every live group is closed; {@code OPEN} means at least one is open;
 * {@code NO_GROUPS} means A is empty.</p>
 *
 * <p>Shapes and scenario definitions are reused verbatim from
 * {@code benchmark-suite/results/v1.1/bench-round2/Round2Bench.java} (compiled alongside this
 * class).</p>
 */
public final class IsOpenSplitBench {
    static final String TOOL = "IsOpenSplitBench";
    static final String[] RAW_COLS = {
            "case_id", "shape", "op", "subop", "order", "cycle", "step", "batch",
            "apply_ns", "isopen_ns", "total_ns", "lookup_ns",
            "groups", "open_groups", "result", "expected_open", "correct",
            "cached_before", "cached_after",
            "a_before", "a_after", "removed_a", "added_a", "splits", "merges", "b_dirty_groups",
            "note"
    };
    static final String[] SUMMARY_COLS = {
            "case_id", "shape", "op", "metric", "n", "total_ms", "mean_ms", "min_ms",
            "p50_ms", "p70_ms", "p80_ms", "p95_ms", "p99_ms", "max_ms",
            "groups_mean", "groups_max", "open_samples", "sealed_samples", "no_group_samples",
            "all_expected", "verify_ok", "notes"
    };
    static final String[] METRICS = {"apply", "isopen", "total", "lookup"};

    static String ts() {
        return LocalDateTime.now().format(DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm:ss"));
    }

    static String ms(long ns) {
        return String.format(Locale.ROOT, "%.6f", ns / 1_000_000.0);
    }

    static String pctText(long ns) {
        return String.format(Locale.ROOT, "%.6f", ns / 1_000_000.0);
    }

    static long pct(long[] sorted, double q) {
        int idx = (int) Math.ceil(q * sorted.length) - 1;
        if (idx < 0) idx = 0;
        if (idx >= sorted.length) idx = sorted.length - 1;
        return sorted[idx];
    }

    static String csv(String s) {
        if (s == null) return "";
        if (s.indexOf(',') >= 0 || s.indexOf('"') >= 0 || s.indexOf('\n') >= 0 || s.indexOf('\r') >= 0) {
            return "\"" + s.replace("\"", "\"\"") + "\"";
        }
        return s;
    }

    /** One measured operation + its verdict sweep. */
    static final class Obs {
        long applyNs, isopenNs, totalNs, lookupNs;
        int groups, open, cachedBefore, cachedAfter;
        int aBefore, aAfter, removedA, addedA, splits, merges, bDirty;
        int expectedOpen = -1;
        String subop = "";
        String note = "";
    }

    static final class Series {
        final String caseId, shape, op;
        long[] apply = new long[16], isopen = new long[16], total = new long[16], lookup = new long[16];
        int n;
        long sumApply, sumIsopen, sumTotal, sumLookup;
        long sumGroups;
        int maxGroups, openSamples, sealedSamples, noGroupSamples, wrong, expectedChecked;
        final List<String> notes = new ArrayList<>();

        Series(String caseId, String shape, String op) {
            this.caseId = caseId;
            this.shape = shape;
            this.op = op;
        }

        void add(Obs o) {
            if (n == apply.length) {
                int cap = n * 2;
                apply = Arrays.copyOf(apply, cap);
                isopen = Arrays.copyOf(isopen, cap);
                total = Arrays.copyOf(total, cap);
                lookup = Arrays.copyOf(lookup, cap);
            }
            apply[n] = o.applyNs;
            isopen[n] = o.isopenNs;
            total[n] = o.totalNs;
            lookup[n] = o.lookupNs;
            n++;
            sumApply += o.applyNs;
            sumIsopen += o.isopenNs;
            sumTotal += o.totalNs;
            sumLookup += o.lookupNs;
            sumGroups += o.groups;
            maxGroups = Math.max(maxGroups, o.groups);
            if (o.groups == 0) noGroupSamples++;
            if (o.open > 0) openSamples++;
            if (o.open == 0 && o.groups > 0) sealedSamples++;
            if (o.expectedOpen >= 0 && o.open != o.expectedOpen) wrong++;
            if (o.expectedOpen >= 0) expectedChecked++;
            if (o.note != null && !o.note.isEmpty() && notes.size() < 12) notes.add(o.note);
        }
    }

    /** Streaming raw CSV + per-series statistics. */
    static final class Recorder implements Closeable {
        final String caseId;
        final BufferedWriter raw;
        final LinkedHashMap<String, Series> series = new LinkedHashMap<>();
        final List<String> failures = new ArrayList<>();
        int rows;
        boolean verifyOk = true;
        boolean closed;
        String finalNote = "";

        Recorder(String caseId, Path rawPath) throws IOException {
            this.caseId = caseId;
            if (rawPath.getParent() != null) Files.createDirectories(rawPath.getParent());
            raw = new BufferedWriter(new OutputStreamWriter(new FileOutputStream(rawPath.toFile()), StandardCharsets.UTF_8), 1 << 20);
            raw.write(String.join(",", RAW_COLS));
            raw.write("\n");
        }

        Series series(String shape, String op) {
            return series.computeIfAbsent(op, k -> new Series(caseId, shape, k));
        }

        void record(String shape, String op, String subop, String order, int cycle, int step, int batch,
                    Obs o, boolean write) throws IOException {
            Series s = series(shape, op);
            if (!write) return;
            if (o.cachedAfter != o.groups) {
                failures.add(op + " step=" + step + " cachedAfter=" + o.cachedAfter + " groups=" + o.groups);
            }
            if (o.expectedOpen >= 0 && o.open != o.expectedOpen) {
                failures.add(op + " step=" + step + " open=" + o.open + " expected=" + o.expectedOpen);
            }
            s.add(o);
            rows++;
            raw.write(String.join(",",
                    csv(caseId), csv(shape), csv(op), csv(subop), csv(order),
                    Integer.toString(cycle), Integer.toString(step), Integer.toString(batch),
                    Long.toString(o.applyNs), Long.toString(o.isopenNs), Long.toString(o.totalNs), Long.toString(o.lookupNs),
                    Integer.toString(o.groups), Integer.toString(o.open),
                    csv(o.groups == 0 ? "NO_GROUPS" : (o.open > 0 ? "OPEN" : "SEALED")),
                    o.expectedOpen < 0 ? "variable" : Integer.toString(o.expectedOpen),
                    o.expectedOpen < 0 ? "n/a" : Boolean.toString(o.open == o.expectedOpen),
                    Integer.toString(o.cachedBefore), Integer.toString(o.cachedAfter),
                    Integer.toString(o.aBefore), Integer.toString(o.aAfter),
                    Integer.toString(o.removedA), Integer.toString(o.addedA),
                    Integer.toString(o.splits), Integer.toString(o.merges), Integer.toString(o.bDirty),
                    csv(o.note)));
            raw.write("\n");
        }

        void expectFinal(String what, boolean ok, String detail) {
            if (!ok) {
                failures.add("final " + what + ": " + detail);
                System.out.println("FINAL CHECK FAIL " + what + ": " + detail);
            } else {
                System.out.println("FINAL CHECK OK   " + what + (detail.isEmpty() ? "" : " (" + detail + ")"));
            }
        }

        void closeRaw() throws IOException {
            if (closed) return;
            closed = true;
            raw.flush();
            raw.close();
        }

        void writeSummary(Path path) throws IOException {
            if (path.getParent() != null) Files.createDirectories(path.getParent());
            try (BufferedWriter w = new BufferedWriter(new OutputStreamWriter(new FileOutputStream(path.toFile()), StandardCharsets.UTF_8), 1 << 16)) {
                w.write(String.join(",", SUMMARY_COLS));
                w.write("\n");
                for (Series s : series.values()) {
                    long[][] data = {s.apply, s.isopen, s.total, s.lookup};
                    long[] sums = {s.sumApply, s.sumIsopen, s.sumTotal, s.sumLookup};
                    for (int mi = 0; mi < METRICS.length; mi++) {
                        if (s.n == 0) continue;
                        long[] d = Arrays.copyOf(data[mi], s.n);
                        Arrays.sort(d);
                        Map<String, String> r = new LinkedHashMap<>();
                        r.put("case_id", caseId);
                        r.put("shape", s.shape);
                        r.put("op", s.op);
                        r.put("metric", METRICS[mi]);
                        r.put("n", Integer.toString(s.n));
                        r.put("total_ms", ms(sums[mi]));
                        r.put("mean_ms", ms(sums[mi] / s.n));
                        r.put("min_ms", ms(d[0]));
                        r.put("p50_ms", pctText(pct(d, 0.50)));
                        r.put("p70_ms", pctText(pct(d, 0.70)));
                        r.put("p80_ms", pctText(pct(d, 0.80)));
                        r.put("p95_ms", pctText(pct(d, 0.95)));
                        r.put("p99_ms", pctText(pct(d, 0.99)));
                        r.put("max_ms", ms(d[s.n - 1]));
                        r.put("groups_mean", String.format(Locale.ROOT, "%.4f", (double) s.sumGroups / s.n));
                        r.put("groups_max", Integer.toString(s.maxGroups));
                        r.put("open_samples", Integer.toString(s.openSamples));
                        r.put("sealed_samples", Integer.toString(s.sealedSamples));
                        r.put("no_group_samples", Integer.toString(s.noGroupSamples));
                        r.put("all_expected", s.wrong > 0 ? "FALSE" : (s.expectedChecked == s.n ? "true"
                                : (s.expectedChecked == 0 ? "n/a" : "partial")));
                        r.put("verify_ok", Boolean.toString(verifyOk && failures.isEmpty()));
                        String notes = finalNote;
                        if (s.wrong > 0) notes += "; wrong=" + s.wrong;
                        if (!s.notes.isEmpty()) notes += (notes.isEmpty() ? "" : "; ") + String.join(" | ", s.notes);
                        r.put("notes", notes);
                        StringBuilder sb = new StringBuilder();
                        for (int i = 0; i < SUMMARY_COLS.length; i++) {
                            if (i > 0) sb.append(',');
                            sb.append(csv(r.get(SUMMARY_COLS[i])));
                        }
                        sb.append('\n');
                        w.write(sb.toString());
                    }
                }
            }
        }

        @Override
        public void close() throws IOException {
            closeRaw();
        }
    }

    static EngineChange change(Round2Bench.Shape sh, int cell, boolean barrier) {
        int x = Round2Bench.xof(sh, cell);
        int y = Round2Bench.yof(sh, cell);
        int z = Round2Bench.zof(sh, cell);
        return barrier ? EngineChange.barrier(x, y, z) : EngineChange.passable(x, y, z);
    }

    static boolean allCached(SealEngine e, List<Integer> ids) {
        for (int g : ids) {
            if (!e.verdictCached(g)) return false;
        }
        return true;
    }

    static int cachedCount(SealEngine e, List<Integer> ids) {
        int c = 0;
        for (int g : ids) if (e.verdictCached(g)) c++;
        return c;
    }

    /** Warm every live group's verdict (untimed, outside measured interval). */
    static void warmAll(SealEngine e) {
        for (int g : e.groupIds()) e.isOpen(g);
    }

    /**
     * Timed apply + cold isOpen verdict sweep for all live groups after the edit.
     * {@code before()} must have warmed the pre-edit caches.
     */
    static Obs timed(SealEngine e, List<EngineChange> changes, int expectedOpen, String subop, String note) {
        Obs o = new Obs();
        o.expectedOpen = expectedOpen;
        o.subop = subop == null ? "" : subop;
        o.note = note == null ? "" : note;
        List<Integer> before = e.groupIds();
        o.cachedBefore = cachedCount(e, before);
        o.aBefore = e.aCount();

        long t0 = System.nanoTime();
        SealEngine.BatchResult br = e.applyChanges(changes);
        long t1 = System.nanoTime();
        List<Integer> after = e.groupIds();
        long t2 = System.nanoTime();
        int open = 0;
        for (int g : after) {
            if (e.isOpen(g)) open++;
        }
        long t3 = System.nanoTime();

        o.applyNs = t1 - t0;
        o.lookupNs = t2 - t1;
        o.isopenNs = t3 - t2;
        o.totalNs = t3 - t0;
        o.groups = after.size();
        o.open = open;
        o.cachedAfter = cachedCount(e, after);
        o.aAfter = br.aAfter;
        o.removedA = br.removedA;
        o.addedA = br.addedA;
        o.splits = br.splits;
        o.merges = br.merges;
        o.bDirty = br.bDirtyGroups;
        return o;
    }

    // ------------------------------------------------------------------
    // scenarios
    // ------------------------------------------------------------------

    static void interiorCycle(Recorder rec, Round2Bench.Shape sh, int cycles, int warmup, boolean measure) throws IOException {
        int c = sh.interiorCell;
        SealEngine e = Round2Bench.baselineEngine(sh);
        for (int i = 0; i < cycles; i++) {
            warmAll(e);
            Obs put = timed(e, List.of(change(sh, c, true)), 0, "put", "barrier on interiorCell");
            if (measure) rec.record(sh.name, "interior_put", "put", "cycle", i, i, 1, put, true);
            warmAll(e);
            Obs rem = timed(e, List.of(change(sh, c, false)), 0, "remove", "restore interiorCell");
            if (measure) rec.record(sh.name, "interior_remove", "remove", "cycle", i, i, 1, rem, true);
        }
        if (measure) {
            rec.expectFinal("interior_cycle", e.aCount() == sh.a0 && e.activeGroups() == sh.baseSizes.length,
                    "A=" + e.aCount() + " expected=" + sh.a0 + " groups=" + e.activeGroups());
            SealEngine.Verification v = e.verify();
            rec.expectFinal("verify", v.ok, v.toString());
            rec.verifyOk = v.ok;
        }
    }

    static void shadowCycle(Recorder rec, Round2Bench.Shape sh, int cycles, int warmup, boolean measure) throws IOException {
        int b = sh.breakCell;
        SealEngine e = Round2Bench.baselineEngine(sh);
        for (int i = 0; i < cycles; i++) {
            warmAll(e);
            Obs brk = timed(e, List.of(change(sh, b, false)), 1, "passable", "remove face-centre shell cell");
            if (measure) rec.record(sh.name, "shadow_break", "break", "cycle", i, i, 1, brk, true);
            warmAll(e);
            Obs rep = timed(e, List.of(change(sh, b, true)), 0, "barrier", "restore face-centre shell cell");
            if (measure) rec.record(sh.name, "shadow_repair", "repair", "cycle", i, i, 1, rep, true);
        }
        if (measure) {
            rec.expectFinal("shadow_cycle", e.aCount() == sh.a0 && e.activeGroups() == sh.baseSizes.length,
                    "A=" + e.aCount() + " expected=" + sh.a0 + " groups=" + e.activeGroups());
            SealEngine.Verification v = e.verify();
            rec.expectFinal("verify", v.ok, v.toString());
            rec.verifyOk = v.ok;
        }
    }

    static void buildWall(SealEngine e, Round2Bench.Shape sh) {
        List<EngineChange> all = new ArrayList<>(sh.wall.length);
        for (int wc : sh.wall) all.add(change(sh, wc, true));
        e.applyChanges(all);
    }

    static void doorCycle(Recorder rec, Round2Bench.Shape sh, int cycles, int warmup, boolean measure) throws IOException {
        SealEngine e = Round2Bench.baselineEngine(sh);
        buildWall(e, sh);
        int d = sh.door;
        for (int i = 0; i < cycles; i++) {
            warmAll(e);
            Obs od = timed(e, List.of(change(sh, d, false)), 0, "open", "passable at door cell");
            if (measure) rec.record(sh.name, "door_open", "open", "cycle", i, i, 1, od, true);
            warmAll(e);
            Obs cd = timed(e, List.of(change(sh, d, true)), 0, "close", "barrier at door cell");
            if (measure) rec.record(sh.name, "door_close", "close", "cycle", i, i, 1, cd, true);
        }
        if (measure) {
            rec.expectFinal("door_cycle", e.aCount() == sh.a0 - sh.wall.length && e.activeGroups() == sh.wallGroups,
                    "A=" + e.aCount() + " expected=" + (sh.a0 - sh.wall.length) + " groups=" + e.activeGroups()
                            + " expectedGroups=" + sh.wallGroups);
            SealEngine.Verification v = e.verify();
            rec.expectFinal("verify", v.ok, v.toString());
            rec.verifyOk = v.ok;
        }
    }

    static void wallPerBlockBuild(Recorder rec, Round2Bench.Shape sh, int maxSteps) throws IOException {
        int W = sh.wall.length;
        int n = maxSteps > 0 ? Math.min(maxSteps, W) : W;
        SealEngine e = Round2Bench.baselineEngine(sh);
        long tStart = System.nanoTime();
        for (int k = 0; k < n; k++) {
            warmAll(e);
            int wc = sh.wall[k];
            Obs o = timed(e, List.of(change(sh, wc, true)), 0, "barrier", "wall cell " + k);
            rec.record(sh.name, "wall_perblock_build", "barrier", "ordered", 0, k, 1, o, true);
            if (k > 0 && k % 5000 == 0) {
                System.out.printf("[%s] progress %d/%d elapsed=%.1fs%n", ts(), k, n, (System.nanoTime() - tStart) / 1e9);
                rec.raw.flush();
            }
        }
        if (n == W) {
            rec.expectFinal("wall_perblock_build", e.aCount() == sh.a0 - W && e.activeGroups() == sh.wallGroups,
                    "A=" + e.aCount() + " expected=" + (sh.a0 - W) + " groups=" + e.activeGroups() + " expectedGroups=" + sh.wallGroups);
            SealEngine.Verification v = e.verify();
            rec.expectFinal("verify", v.ok, v.toString());
            rec.verifyOk = v.ok;
        }
    }

    static void wallPerBlockDestroy(Recorder rec, Round2Bench.Shape sh, int maxSteps) throws IOException {
        int W = sh.wall.length;
        int n = maxSteps > 0 ? Math.min(maxSteps, W) : W;
        SealEngine e = Round2Bench.baselineEngine(sh);
        buildWall(e, sh);
        // Match Round2Bench.perBlockWall: door open then close between wall build and wall destroy.
        if (sh.door >= 0) {
            e.applyChanges(List.of(change(sh, sh.door, false)));
            warmAll(e);
            e.applyChanges(List.of(change(sh, sh.door, true)));
            warmAll(e);
        }
        long tStart = System.nanoTime();
        for (int k = 0; k < n; k++) {
            warmAll(e);
            int wc = sh.wall[k];
            Obs o = timed(e, List.of(change(sh, wc, false)), 0, "passable", "wall cell " + k);
            rec.record(sh.name, "wall_perblock_destroy", "passable", "ordered", 0, k, 1, o, true);
            if (k > 0 && k % 2000 == 0) {
                System.out.printf("[%s] progress %d/%d elapsed=%.1fs groups=%d%n", ts(), k, n, (System.nanoTime() - tStart) / 1e9, o.groups);
                rec.raw.flush();
            }
        }
        if (n == W) {
            rec.expectFinal("wall_perblock_destroy", e.aCount() == sh.a0 && e.activeGroups() == sh.baseSizes.length,
                    "A=" + e.aCount() + " expected=" + sh.a0 + " groups=" + e.activeGroups());
            SealEngine.Verification v = e.verify();
            rec.expectFinal("verify", v.ok, v.toString());
            rec.verifyOk = v.ok;
        }
    }

    static void wallBatchCycle(Recorder rec, Round2Bench.Shape sh, int cycles, int warmup, boolean measure) throws IOException {
        int W = sh.wall.length;
        List<EngineChange> build = new ArrayList<>(W);
        List<EngineChange> remove = new ArrayList<>(W);
        for (int wc : sh.wall) {
            build.add(change(sh, wc, true));
            remove.add(change(sh, wc, false));
        }
        SealEngine e = Round2Bench.baselineEngine(sh);
        int totalCycles = cycles + (measure ? warmup : 0);
        for (int i = 0; i < totalCycles; i++) {
            boolean record = measure && i >= warmup;
            int cycleIdx = record ? i - warmup : i;
            warmAll(e);
            Obs b = timed(e, build, 0, "build", "whole wall in one batch");
            if (record) rec.record(sh.name, "wall_batch_build", "build", "batch", cycleIdx, 0, W, b, true);
            if (sh.door >= 0) {
                warmAll(e);
                timed(e, List.of(change(sh, sh.door, false)), 0, "open", "door open between batch build/break");
                warmAll(e);
                timed(e, List.of(change(sh, sh.door, true)), 0, "close", "door close between batch build/break");
            }
            warmAll(e);
            Obs r = timed(e, remove, 0, "break", "whole wall in one batch");
            if (record) rec.record(sh.name, "wall_batch_break", "break", "batch", cycleIdx, 0, W, r, true);
        }
        if (measure) {
            rec.expectFinal("wall_batch_cycle", e.aCount() == sh.a0 && e.activeGroups() == sh.baseSizes.length,
                    "A=" + e.aCount() + " expected=" + sh.a0 + " groups=" + e.activeGroups());
            SealEngine.Verification v = e.verify();
            rec.expectFinal("verify", v.ok, v.toString());
            rec.verifyOk = v.ok;
        }
    }

    static void randomPlace(Recorder rec, Round2Bench.Shape sh, int ops) throws IOException {
        SealEngine e = Round2Bench.baselineEngine(sh);
        long seed = sh.name.equals("box32") ? 0xC0FFEE01L : (sh.name.equals("shell64") ? 0xC0FFEE02L : 0xC0FFEE03L);
        Random rnd = new Random(seed);
        boolean[] isA = new boolean[sh.aCells.length];
        Arrays.fill(isA, true);
        int expectedA = sh.a0, puts = 0, removes = 0;
        long tStart = System.nanoTime();
        for (int i = 0; i < ops; i++) {
            int pick = rnd.nextInt(sh.aCells.length);
            int c = sh.aCells[pick];
            boolean putting = isA[pick];
            isA[pick] = !putting;
            if (putting) {
                expectedA--;
                puts++;
            } else {
                expectedA++;
                removes++;
            }
            warmAll(e);
            Obs o = timed(e, List.of(change(sh, c, putting)), 0, putting ? "put" : "remove",
                    i + ": " + (putting ? "A-1" : "A+1") + " at (" + (c % sh.sx) + "," + ((c / sh.sx) / sh.sz) + "," + ((c / sh.sx) % sh.sz) + ")");
            rec.record(sh.name, "random_place", putting ? "put" : "remove", "random", i, i, 1, o, true);
            if (i > 0 && i % 500 == 0) {
                System.out.printf("[%s] progress %d/%d elapsed=%.1fs%n", ts(), i, ops, (System.nanoTime() - tStart) / 1e9);
                rec.raw.flush();
            }
        }
        rec.expectFinal("random_place", e.aCount() == expectedA && e.activeGroups() == sh.baseSizes.length,
                "A=" + e.aCount() + " expected=" + expectedA + " groups=" + e.activeGroups()
                        + " puts=" + puts + " removes=" + removes);
        SealEngine.Verification v = e.verify();
        rec.expectFinal("verify", v.ok, v.toString());
        rec.verifyOk = v.ok;
    }

    static void shellPerBlock(Recorder rec, Round2Bench.Shape sh, int maxSteps,
                              boolean recordBuild, boolean recordDestroy) throws IOException {
        int total = sh.barriers.length;
        int n = maxSteps > 0 ? Math.min(maxSteps, total) : total;
        BinaryStarMap m = new BinaryStarMap(sh.sx, sh.sy, sh.sz);
        m.resetAllPassable();
        SealEngine e = new SealEngine(m);
        e.rebuildIndexFromMap();
        long tStart = System.nanoTime();
        System.out.println("  shell build start: steps=" + n + " A=" + e.aCount() + " groups=" + e.activeGroups());
        for (int k = 0; k < n; k++) {
            int c = sh.barriers[k];
            Obs o;
            if (recordBuild) {
                warmAll(e);
                o = timed(e, List.of(change(sh, c, true)), -1, "barrier", "shell barrier " + k);
                rec.record(sh.name, "shell_perblock_build", "barrier", "source_distance", 0, k, 1, o, true);
            } else {
                e.applyChanges(List.of(change(sh, c, true)));
                o = null;
            }
            if (k > 0 && k % 5000 == 0) {
                System.out.printf("[%s] build progress %d/%d elapsed=%.1fs A=%d groups=%d%n",
                        ts(), k, n, (System.nanoTime() - tStart) / 1e9, e.aCount(), e.activeGroups());
                if (recordBuild) rec.raw.flush();
            }
        }
        if (n == total) {
            int[] sizes = Round2Bench.groupSizes(e);
            rec.expectFinal("shell_perblock_build", e.aCount() == sh.a0 && e.activeGroups() == sh.baseSizes.length
                            && Arrays.equals(sizes, sh.baseSizes),
                    "A=" + e.aCount() + " expected=" + sh.a0 + " groups=" + e.activeGroups() + " sizesMatch="
                            + Arrays.equals(sizes, sh.baseSizes));
            SealEngine.Verification v = e.verify();
            rec.expectFinal("verify_after_build", v.ok, v.toString());
            rec.verifyOk = rec.verifyOk && v.ok;
            System.out.println("  shell build done: steps=" + n + " A=" + e.aCount() + " groups=" + e.activeGroups());
            if (!recordDestroy) return;
            warmAll(e);
            long tD = System.nanoTime();
            for (int k = n - 1; k >= 0; k--) {
                warmAll(e);
                int c = sh.barriers[k];
                Obs o = timed(e, List.of(change(sh, c, false)), -1, "passable", "shell barrier " + k);
                rec.record(sh.name, "shell_perblock_destroy", "passable", "reverse_source_distance", 0, n - 1 - k, 1, o, true);
                if (k < n - 1 && (n - 1 - k) % 5000 == 0) {
                    System.out.printf("[%s] destroy progress %d/%d elapsed=%.1fs A=%d groups=%d%n",
                            ts(), n - 1 - k, n, (System.nanoTime() - tD) / 1e9, o.aAfter, o.groups);
                    rec.raw.flush();
                }
            }
            rec.expectFinal("shell_perblock_destroy", e.aCount() == 0 && e.activeGroups() == 0,
                    "A=" + e.aCount() + " groups=" + e.activeGroups());
            SealEngine.Verification v2 = e.verify();
            rec.expectFinal("verify_after_destroy", v2.ok, v2.toString());
            rec.verifyOk = rec.verifyOk && v2.ok;
        }
    }

    // ------------------------------------------------------------------
    // CLI
    // ------------------------------------------------------------------

    static void usage() {
        System.out.println("usage: IsOpenSplitBench --case <shape>.<op> --raw <csv> --summary <csv> [--n N] [--warmup N] [--tag T]");
        System.out.println("shapes: official 17 from Round2Bench.buildGeoms()");
        System.out.println("ops: interior_cycle, shadow_cycle, door_cycle, wall_perblock_build, wall_perblock_destroy,");
        System.out.println("     wall_batch_cycle, random_place, shell_perblock_build, shell_perblock_destroy");
    }

    static int defaultN(String op, Round2Bench.Shape sh) {
        switch (op) {
            case "interior_cycle":
            case "shadow_cycle":
            case "door_cycle":
                return sh.name.equals("shell200") ? 1000 : 100;
            case "wall_perblock_build":
            case "wall_perblock_destroy":
                return sh.wall.length;
            case "wall_batch_cycle":
                return 30;
            case "random_place":
                return sh.name.equals("box32") ? 1500 : (sh.name.equals("shell64") ? 600 : 1000);
            case "shell_perblock_build":
            case "shell_perblock_destroy":
                return sh.barriers.length;
            default:
                throw new IllegalArgumentException("unknown op " + op);
        }
    }

    static int defaultWarmup(String op) {
        switch (op) {
            case "interior_cycle":
            case "shadow_cycle":
            case "door_cycle":
                return 300;
            case "wall_batch_cycle":
                return 3;
            default:
                return 0;
        }
    }

    public static void main(String[] args) throws Exception {
        String caseArg = null, raw = null, summary = null, tag = "";
        int n = -1, warmup = -1;
        for (int i = 0; i < args.length; i++) {
            switch (args[i]) {
                case "--case": caseArg = args[++i]; break;
                case "--raw": raw = args[++i]; break;
                case "--summary": summary = args[++i]; break;
                case "--n": n = Integer.parseInt(args[++i]); break;
                case "--warmup": warmup = Integer.parseInt(args[++i]); break;
                case "--tag": tag = args[++i]; break;
                case "--help": case "-h": usage(); return;
                default: throw new IllegalArgumentException("unknown arg " + args[i]);
            }
        }
        if (caseArg == null || raw == null || summary == null) {
            usage();
            System.exit(1);
        }
        int dot = caseArg.indexOf('.');
        if (dot <= 0) throw new IllegalArgumentException("--case must be <shape>.<op>: " + caseArg);
        String shapeName = caseArg.substring(0, dot);
        String op = caseArg.substring(dot + 1);
        Round2Bench.Geom geom = Round2Bench.buildGeoms().stream()
                .filter(g -> g.name.equals(shapeName)).findFirst()
                .orElseThrow(() -> new IllegalArgumentException("unknown shape " + shapeName));
        Round2Bench.Shape sh = Round2Bench.fromGeom(geom);
        if (n < 0) n = defaultN(op, sh);
        if (warmup < 0) warmup = defaultWarmup(op);
        String caseId = sh.name + "." + op + (tag.isEmpty() ? "" : "@" + tag);

        System.out.println("==== " + TOOL + " ====");
        System.out.println("started=" + ts());
        System.out.println("java=" + System.getProperty("java.version") + " vm=" + System.getProperty("java.vm.name")
                + " os=" + System.getProperty("os.name") + " cpus=" + Runtime.getRuntime().availableProcessors()
                + " maxHeapMB=" + Runtime.getRuntime().maxMemory() / (1024 * 1024));
        System.out.println("case=" + caseId + " shape=" + sh.label + " A0=" + sh.a0 + " wall=" + sh.wall.length
                + " door=" + sh.door + " shadow=" + sh.shadow.length + " bars=" + sh.barriers.length);
        System.out.println("n=" + n + " warmup=" + warmup + " raw=" + raw + " summary=" + summary);
        System.out.println("java.class.path=" + System.getProperty("java.class.path"));
        long tw = System.nanoTime();
        Round2Bench.warmup();
        System.out.printf("Round2Bench.warmup: %.1f ms%n", (System.nanoTime() - tw) / 1e6);

        Path rawP = Paths.get(raw), sumP = Paths.get(summary);
        Recorder rec = new Recorder(caseId, rawP);
        try {
            switch (op) {
                case "interior_cycle":
                    if (warmup > 0) interiorCycle(rec, sh, warmup, warmup, false);
                    interiorCycle(rec, sh, n, warmup, true);
                    break;
                case "shadow_cycle":
                    if (warmup > 0) shadowCycle(rec, sh, warmup, warmup, false);
                    shadowCycle(rec, sh, n, warmup, true);
                    break;
                case "door_cycle":
                    if (warmup > 0) doorCycle(rec, sh, warmup, warmup, false);
                    doorCycle(rec, sh, n, warmup, true);
                    break;
                case "wall_perblock_build":
                    wallPerBlockBuild(rec, sh, n == sh.wall.length ? -1 : n);
                    break;
                case "wall_perblock_destroy":
                    wallPerBlockDestroy(rec, sh, n == sh.wall.length ? -1 : n);
                    break;
                case "wall_batch_cycle":
                    wallBatchCycle(rec, sh, n, warmup, true);
                    break;
                case "random_place":
                    randomPlace(rec, sh, n);
                    break;
                case "shell_perblock_build":
                    shellPerBlock(rec, sh, n == sh.barriers.length ? -1 : n, true, false);
                    break;
                case "shell_perblock_destroy":
                    // Build the full shell untimed, then record the reverse per-block destroy.
                    shellPerBlock(rec, sh, -1, false, true);
                    break;
                default:
                    throw new IllegalArgumentException("unknown op " + op);
            }
            rec.finalNote = "records=" + rec.rows + " failures=" + rec.failures.size();
            rec.closeRaw();
            for (String f : rec.failures) System.out.println("FAIL " + f);
            rec.writeSummary(sumP);
            System.out.println("done=" + ts() + " rows=" + rec.rows + " failures=" + rec.failures.size()
                    + " verifyOk=" + rec.verifyOk);
            if (!rec.failures.isEmpty() || !rec.verifyOk) System.exit(2);
        } finally {
            if (!rec.closed) rec.closeRaw();
        }
    }
}
