package dev.starbeam.engine;

import dev.starbeam.engine.SealEngine.EngineChange;

import java.io.BufferedWriter;
import java.io.Closeable;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.OutputStreamWriter;
import java.lang.management.GarbageCollectorMXBean;
import java.lang.management.ManagementFactory;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.time.LocalDateTime;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Random;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Starbeam 1.1 Round-2 comprehensive benchmark (pure engine, one JVM per run).
 *
 * <p>Compiled against the frozen 1.1-final API (old jar) and also runnable against the optimised
 * engine build: new BatchResult counters / SplitStrategy are read via reflection. Strategy is
 * selected by the engine's own system property {@code -Dstarbeam.engine.splitStrategy=...}.</p>
 *
 * <p>Sections: {@code official} (all 17 official geometries, full action coverage incl. per-block
 * shell/wall build+destroy, ordered/random, fast row/random-batch/batch build and break),
 * {@code synthetic} (pipe grid, manifold, thin-wall 512-room array), {@code incremental} (32^3 /
 * 64^3 rooms built from all-passable one block at a time and in batches of 64), {@code archive}
 * (archiveStressMap regression + per-block Room A), {@code stress} (repeated door open/close, wall
 * splits, pipe/manifold cuts, long-run random edits) and {@code strategy} (A/B/hybrid suite; run
 * once per JVM with a different -Dstarbeam.engine.splitStrategy).</p>
 *
 * <p>Outputs: {@code round2_perf.csv} (raw per-op + aggregate + checkpoint rows),
 * {@code round2_steps.csv} (raw per-block step rows), {@code round2_percentiles.csv} (per-series
 * n/total/mean/min/p50/p70/p80/p95/p99/max + counter sums).</p>
 */
public final class Round2Bench {

    static final String TOOL = "Round2Bench";
    static final String RUN_TAG = System.getProperty("round2.tag", "base");
    static final String ENGINE_LABEL = System.getProperty("round2.engine", "unknown");
    static final String STRATEGY = System.getProperty("starbeam.engine.splitStrategy", "default");
    static final String FAST_NEG_PROP = System.getProperty("starbeam.engine.fastNegation", "default");
    static final String STRATEGY_LABEL = STRATEGY + (FAST_NEG_PROP.equals("default") ? "" : "+FN=" + FAST_NEG_PROP);
    static final boolean HAS_FAST = hasField(SealEngine.BatchResult.class, "fastNegated");
    static final Pattern TOPO = Pattern.compile(
            "topo\\[built=(\\d+),single=(\\d+),multi=(\\d+),complex=(\\d+),dirty=(\\d+)\\]");

    static final String[] PERF_COLS = {
            "kind", "run_tag", "section", "scenario", "shape", "phase", "op", "order", "cycle", "rep", "step",
            "warmup", "batch", "strategy", "engine",
            "samples", "ns", "ms", "total_ms", "mean_ms", "min_ms", "p50_ms", "p70_ms", "p80_ms", "p95_ms", "p99_ms", "max_ms",
            "changes", "actualToggles", "aBefore", "aAfter", "removedA", "addedA", "splits", "merges", "splitAttempts",
            "groupsAfter", "floodRuns", "floodVisitedCells", "floodVisitedPages", "floodBulkComponents", "floodBulkPages",
            "floodComplexPages", "pagesRebuilt", "bDirtyGroups", "fallbackFloods", "fallbackUsed", "fallbackReason",
            "fastNegated", "fastNegationMisses", "legacySplits", "streamSplits", "parallelSplits", "streamCells",
            "parallelTasks", "parallelCells",
            "verifyOk", "verifyMs", "oracleMatch", "oracleMs", "currentPartitionMs", "oracle2A", "oracle2Groups",
            "expectedGroups", "sizeMatch", "groupSizes",
            "topoBuilt", "topoSingle", "topoMulti", "topoComplex", "dirtyTopology", "notes"
    };

    static final String[] STEP_COLS = {
            "run_tag", "section", "scenario", "shape", "phase", "order", "cycle", "step", "tag", "batch",
            "ns", "ms", "changes", "actualToggles", "aBefore", "aAfter", "removedA", "addedA", "splits", "merges",
            "splitAttempts", "groupsAfter", "floodRuns", "floodVisitedCells", "floodVisitedPages", "pagesRebuilt",
            "fallbackFloods", "fastNegated", "fastNegationMisses", "legacySplits", "streamSplits", "parallelSplits",
            "streamCells", "parallelTasks", "parallelCells", "notes"
    };

    static final String[] PCT_COLS = {
            "series_id", "kind", "run_tag", "section", "scenario", "shape", "phase", "order", "strategy", "engine",
            "n", "total_ms", "mean_ms", "min_ms", "p50_ms", "p70_ms", "p80_ms", "p95_ms", "p99_ms", "max_ms",
            "removedA", "addedA", "splits", "merges", "floodRuns", "floodVisitedCells", "floodVisitedPages",
            "pagesRebuilt", "fallbackFloods", "fastNegated", "fastNegationMisses", "legacySplits", "streamSplits",
            "parallelSplits", "streamCells", "parallelTasks", "parallelCells",
            "aBefore", "aAfter", "groupsAfter", "notes"
    };

    // ------------------------------------------------------------------
    // small helpers
    // ------------------------------------------------------------------
    static String ms(long ns) {
        return String.format(Locale.ROOT, "%.4f", ns / 1_000_000.0);
    }

    static int clamp(int v, int lo, int hi) {
        return Math.max(lo, Math.min(hi, v));
    }

    static boolean hasField(Class<?> c, String name) {
        try {
            c.getField(name);
            return true;
        } catch (Throwable t) {
            return false;
        }
    }

    static String optInt(Object o, String name) {
        if (o == null) return "";
        try {
            return String.valueOf(o.getClass().getField(name).getInt(o));
        } catch (Throwable t) {
            return "";
        }
    }

    static String optLong(Object o, String name) {
        if (o == null) return "";
        try {
            return String.valueOf(o.getClass().getField(name).getLong(o));
        } catch (Throwable t) {
            return "";
        }
    }

    static int optIntVal(Object o, String name) {
        try {
            return o.getClass().getField(name).getInt(o);
        } catch (Throwable t) {
            return 0;
        }
    }

    static long optLongVal(Object o, String name) {
        try {
            return o.getClass().getField(name).getLong(o);
        } catch (Throwable t) {
            return 0L;
        }
    }

    static int[] sorted(int[] a) {
        int[] c = a.clone();
        Arrays.sort(c);
        return c;
    }

    static int sum(int[] a) {
        int s = 0;
        for (int v : a) s += v;
        return s;
    }

    static String sizesText(int[] a) {
        StringBuilder sb = new StringBuilder();
        for (int i = 0; i < a.length; i++) {
            if (i > 0) sb.append('/');
            sb.append(a[i]);
        }
        return sb.toString();
    }

    static int[] groupSizes(SealEngine e) {
        List<Integer> ids = e.groupIds();
        int[] out = new int[ids.size()];
        for (int i = 0; i < out.length; i++) out[i] = e.sizeOf(ids.get(i));
        Arrays.sort(out);
        return out;
    }

    static void shuffle(int[] a, Random r) {
        for (int i = a.length - 1; i > 0; i--) {
            int j = r.nextInt(i + 1);
            int t = a[i]; a[i] = a[j]; a[j] = t;
        }
    }

    static long pct(long[] sortedData, double q) {
        int n = sortedData.length;
        int idx = (int) Math.ceil(q * n) - 1;
        if (idx < 0) idx = 0;
        if (idx >= n) idx = n - 1;
        return sortedData[idx];
    }

    static int xof(int sx, int idx) { return idx % sx; }
    static int yof(int sx, int sz, int idx) { return (idx / sx) / sz; }
    static int zof(int sx, int sz, int idx) { return (idx / sx) % sz; }
    static int xof(Shape s, int idx) { return idx % s.sx; }
    static int yof(Shape s, int idx) { return (idx / s.sx) / s.sz; }
    static int zof(Shape s, int idx) { return (idx / s.sx) % s.sz; }

    static String pageEdgeTag(Shape s, int idx) {
        int x = xof(s, idx), y = yof(s, idx), z = zof(s, idx);
        if ((x & 15) == 0 || (x & 15) == 15 || (y & 15) == 0 || (y & 15) == 15 || (z & 15) == 0 || (z & 15) == 15) {
            return "page_edge";
        }
        return "";
    }

    // ------------------------------------------------------------------
    // streaming sink + series percentile accumulation
    // ------------------------------------------------------------------
    static final class Series {
        final String id, kind, section, scenario, shape, phase, order;
        long[] data = new long[64];
        int n;
        long totalNs;
        int aBefore = Integer.MIN_VALUE, aAfter, groupsAfter;
        long removedA, addedA, splits, merges, splitAttempts, floodRuns, floodVisitedCells, floodVisitedPages;
        long pagesRebuilt, fallbackFloods;
        long fastNegated, fastNegationMisses, legacySplits, streamSplits, parallelSplits, streamCells, parallelTasks, parallelCells;
        String notes = "";

        Series(String id, String kind, String section, String scenario, String shape, String phase, String order) {
            this.id = id; this.kind = kind; this.section = section; this.scenario = scenario; this.shape = shape;
            this.phase = phase; this.order = order;
        }

        void add(long ns, SealEngine.BatchResult br, int a0, int a1, int g1, String note) {
            if (n == data.length) data = Arrays.copyOf(data, data.length * 2);
            data[n++] = ns;
            totalNs += ns;
            if (aBefore == Integer.MIN_VALUE) aBefore = a0;
            aAfter = a1; groupsAfter = g1;
            if (note != null && !note.isEmpty() && notes.isEmpty()) notes = note;
            if (br != null) {
                removedA += br.removedA; addedA += br.addedA; splits += br.splits; merges += br.merges;
                splitAttempts += br.splitAttempts; floodRuns += br.floodRuns; floodVisitedCells += br.floodVisitedCells;
                floodVisitedPages += br.floodVisitedPages; pagesRebuilt += br.pagesRebuilt; fallbackFloods += br.fallbackFloods;
                if (HAS_FAST) {
                    fastNegated += optIntVal(br, "fastNegated");
                    fastNegationMisses += optIntVal(br, "fastNegationMisses");
                    legacySplits += optIntVal(br, "legacySplits");
                    streamSplits += optIntVal(br, "streamSplits");
                    parallelSplits += optIntVal(br, "parallelSplits");
                    streamCells += optLongVal(br, "streamCells");
                    parallelTasks += optLongVal(br, "parallelTasks");
                    parallelCells += optLongVal(br, "parallelCells");
                }
            }
        }
    }

    static final class Sink implements Closeable {
        final BufferedWriter perfW, stepsW;
        final LinkedHashMap<String, Series> series = new LinkedHashMap<>();
        final List<String> fails = new ArrayList<>();
        int perfRows, stepRows;

        Sink(Path perf, Path steps) throws IOException {
            if (perf.getParent() != null) Files.createDirectories(perf.getParent());
            perfW = new BufferedWriter(new OutputStreamWriter(new FileOutputStream(perf.toFile()), StandardCharsets.UTF_8), 1 << 20);
            perfW.write(String.join(",", PERF_COLS));
            perfW.write("\n");
            if (steps != null) {
                if (steps.getParent() != null) Files.createDirectories(steps.getParent());
                stepsW = new BufferedWriter(new OutputStreamWriter(new FileOutputStream(steps.toFile()), StandardCharsets.UTF_8), 1 << 20);
                stepsW.write(String.join(",", STEP_COLS));
                stepsW.write("\n");
            } else {
                stepsW = null;
            }
        }

        static void writeCols(BufferedWriter w, String[] cols, Map<String, String> m) throws IOException {
            StringBuilder sb = new StringBuilder(256);
            for (int i = 0; i < cols.length; i++) {
                if (i > 0) sb.append(',');
                String v = m.get(cols[i]);
                if (v != null && (v.indexOf(',') >= 0 || v.indexOf('"') >= 0 || v.indexOf('\n') >= 0 || v.indexOf('\r') >= 0)) {
                    sb.append('"').append(v.replace("\"", "\"\"")).append('"');
                } else if (v != null) {
                    sb.append(v);
                }
            }
            sb.append('\n');
            w.write(sb.toString());
        }

        void writePerf(Map<String, String> r) throws IOException {
            writeCols(perfW, PERF_COLS, r);
            perfRows++;
        }

        void writeStep(Map<String, String> r) throws IOException {
            if (stepsW == null) return;
            writeCols(stepsW, STEP_COLS, r);
            stepRows++;
        }

        void fail(String msg) {
            fails.add(msg);
            System.out.println("FAIL: " + msg);
        }

        void expect(boolean cond, String msg) {
            if (!cond) fail(msg);
        }

        Series getSeries(String id, String kind, String section, String scenario, String shape, String phase, String order) {
            return series.computeIfAbsent(id, k -> new Series(k, kind, section, scenario, shape, phase, order));
        }

        void addSeries(String id, String kind, String section, String scenario, String shape, String phase, String order,
                       long ns, SealEngine.BatchResult br, int a0, int a1, int g1, String note) {
            getSeries(id, kind, section, scenario, shape, phase, order).add(ns, br, a0, a1, g1, note);
            int slash = id.indexOf('/');
            if (slash > 0 && !id.endsWith("/*")) {
                String roll = id.substring(0, slash) + "/*";
                getSeries(roll, kind, section, "*", "*", phase, order).add(ns, br, a0, a1, g1, note);
            }
        }

        void addSeries(String id, String kind, String section, String scenario, String shape, String phase, String order,
                       long ns, SealEngine.BatchResult br, int a0, int a1, int g1) {
            addSeries(id, kind, section, scenario, shape, phase, order, ns, br, a0, a1, g1, null);
        }

        /** per-block step: writes raw step row + adds to series (and rollup). */
        void step(String section, String scenario, String shape, String phase, String order, int cycle, int step, String tag,
                  int batch, long ns, int aBefore, SealEngine.BatchResult br, String seriesId, String note) throws IOException {
            if (stepsW != null) {
                Map<String, String> r = new LinkedHashMap<>();
                r.put("run_tag", RUN_TAG);
                r.put("section", section); r.put("scenario", scenario); r.put("shape", shape);
                r.put("phase", phase); r.put("order", order); r.put("cycle", "" + cycle); r.put("step", "" + step);
                r.put("tag", tag == null ? "" : tag); r.put("batch", "" + batch);
                r.put("ns", "" + ns); r.put("ms", ms(ns));
                r.put("changes", "" + br.changes); r.put("actualToggles", "" + br.actualToggles);
                r.put("aBefore", "" + aBefore); r.put("aAfter", "" + br.aAfter);
                r.put("removedA", "" + br.removedA); r.put("addedA", "" + br.addedA);
                r.put("splits", "" + br.splits); r.put("merges", "" + br.merges);
                r.put("splitAttempts", "" + br.splitAttempts); r.put("groupsAfter", "" + br.groupsAfter);
                r.put("floodRuns", "" + br.floodRuns); r.put("floodVisitedCells", "" + br.floodVisitedCells);
                r.put("floodVisitedPages", "" + br.floodVisitedPages); r.put("pagesRebuilt", "" + br.pagesRebuilt);
                r.put("fallbackFloods", "" + br.fallbackFloods);
                r.put("fastNegated", optInt(br, "fastNegated"));
                r.put("fastNegationMisses", optInt(br, "fastNegationMisses"));
                r.put("legacySplits", optInt(br, "legacySplits"));
                r.put("streamSplits", optInt(br, "streamSplits"));
                r.put("parallelSplits", optInt(br, "parallelSplits"));
                r.put("streamCells", optLong(br, "streamCells"));
                r.put("parallelTasks", optLong(br, "parallelTasks"));
                r.put("parallelCells", optLong(br, "parallelCells"));
                r.put("notes", note == null ? "" : note);
                writeStep(r);
            }
            if (seriesId != null) {
                addSeries(seriesId, "step", section, scenario, shape, phase, order, ns, br, aBefore, br.aAfter, br.groupsAfter, note);
            }
        }

        void writeOutputs(Path pctPath, String sections) throws IOException {
            if (pctPath.getParent() != null) Files.createDirectories(pctPath.getParent());
            try (BufferedWriter w = new BufferedWriter(new OutputStreamWriter(new FileOutputStream(pctPath.toFile()), StandardCharsets.UTF_8), 1 << 18)) {
                w.write(String.join(",", PCT_COLS));
                w.write("\n");
                for (Series sr : series.values()) {
                    long[] d = Arrays.copyOf(sr.data, sr.n);
                    Arrays.sort(d);
                    Map<String, String> p = new LinkedHashMap<>();
                    p.put("series_id", sr.id); p.put("kind", sr.kind); p.put("run_tag", RUN_TAG);
                    p.put("section", sr.section); p.put("scenario", sr.scenario); p.put("shape", sr.shape);
                    p.put("phase", sr.phase); p.put("order", sr.order); p.put("strategy", STRATEGY_LABEL); p.put("engine", ENGINE_LABEL);
                    p.put("n", "" + sr.n);
                    p.put("total_ms", ms(sr.totalNs)); p.put("mean_ms", sr.n == 0 ? "" : ms(sr.totalNs / sr.n));
                    p.put("min_ms", ms(d[0])); p.put("p50_ms", ms(pct(d, 0.50))); p.put("p70_ms", ms(pct(d, 0.70)));
                    p.put("p80_ms", ms(pct(d, 0.80))); p.put("p95_ms", ms(pct(d, 0.95))); p.put("p99_ms", ms(pct(d, 0.99)));
                    p.put("max_ms", ms(d[sr.n - 1]));
                    p.put("removedA", "" + sr.removedA); p.put("addedA", "" + sr.addedA); p.put("splits", "" + sr.splits);
                    p.put("merges", "" + sr.merges); p.put("floodRuns", "" + sr.floodRuns);
                    p.put("floodVisitedCells", "" + sr.floodVisitedCells); p.put("floodVisitedPages", "" + sr.floodVisitedPages);
                    p.put("pagesRebuilt", "" + sr.pagesRebuilt); p.put("fallbackFloods", "" + sr.fallbackFloods);
                    if (HAS_FAST) {
                        p.put("fastNegated", "" + sr.fastNegated); p.put("fastNegationMisses", "" + sr.fastNegationMisses);
                        p.put("legacySplits", "" + sr.legacySplits); p.put("streamSplits", "" + sr.streamSplits);
                        p.put("parallelSplits", "" + sr.parallelSplits); p.put("streamCells", "" + sr.streamCells);
                        p.put("parallelTasks", "" + sr.parallelTasks); p.put("parallelCells", "" + sr.parallelCells);
                    } else {
                        for (String c : new String[]{"fastNegated", "fastNegationMisses", "legacySplits", "streamSplits",
                                "parallelSplits", "streamCells", "parallelTasks", "parallelCells"}) p.put(c, "");
                    }
                    p.put("aBefore", sr.aBefore == Integer.MIN_VALUE ? "" : String.valueOf(sr.aBefore));
                    p.put("aAfter", "" + sr.aAfter); p.put("groupsAfter", "" + sr.groupsAfter); p.put("notes", sr.notes);
                    writeCols(w, PCT_COLS, p);
                    // aggregate row in perf CSV: same statistics, kind=agg
                    Map<String, String> agg = new LinkedHashMap<>();
                    agg.put("kind", "agg"); agg.put("run_tag", RUN_TAG); agg.put("section", sr.section);
                    agg.put("scenario", sr.scenario); agg.put("shape", sr.shape); agg.put("phase", sr.phase);
                    agg.put("op", "series_aggregate"); agg.put("order", sr.order); agg.put("rep", "agg");
                    agg.put("warmup", "false"); agg.put("strategy", STRATEGY_LABEL); agg.put("engine", ENGINE_LABEL);
                    for (String c : new String[]{"n", "total_ms", "mean_ms", "min_ms", "p50_ms", "p70_ms", "p80_ms", "p95_ms", "p99_ms", "max_ms"}) {
                        agg.put(c.equals("n") ? "samples" : c, p.get(c));
                    }
                    for (String c : new String[]{"removedA", "addedA", "splits", "merges", "floodRuns", "floodVisitedCells",
                            "floodVisitedPages", "pagesRebuilt", "fallbackFloods", "fastNegated", "fastNegationMisses",
                            "legacySplits", "streamSplits", "parallelSplits", "streamCells", "parallelTasks", "parallelCells",
                            "aBefore", "aAfter", "groupsAfter"}) {
                        agg.put(c, p.get(c));
                    }
                    agg.put("series_id", sr.id);
                    agg.put("notes", "series_id=" + sr.id + (sr.notes.isEmpty() ? "" : "; " + sr.notes));
                    writePerf(agg);
                }
            }
        }

        @Override
        public void close() throws IOException {
            perfW.close();
            if (stepsW != null) stepsW.close();
        }
    }

    // ------------------------------------------------------------------
    // official geometry (definitions copied from benchmark-suite harness/Geometry.java)
    // ------------------------------------------------------------------
    static final int PAD = 2;
    static final int[] DX = {1, -1, 0, 0, 0, 0};
    static final int[] DY = {0, 0, 1, -1, 0, 0};
    static final int[] DZ = {0, 0, 0, 0, 1, -1};

    static long dk(int x, int y, int z) { return ((long) x << 42) | ((long) z << 21) | (long) y; }
    static int dkx(long k) { return (int) (k >>> 42); }
    static int dky(long k) { return (int) (k & 0x1FFFFFL); }
    static int dkz(long k) { return (int) ((k >>> 21) & 0x1FFFFFL); }

    static int roundUp16(int v) {
        int r = ((v + 15) >> 4) << 4;
        return Math.max(16, r);
    }

    static final class Geom {
        final String name, kind, definition, label;
        final int sx, sy, sz, n;
        final int ox, oy, oz;
        final boolean[] interior, plug, barrier0;
        final int[] aCells, barrierCells;
        final int aCount;
        final int[] wallCells;
        final int wallDoor;
        final int breakCell;
        final int[] shadowCells;
        final int interiorCell;

        Geom(String name, String kind, String definition, java.util.Set<Long> inSet, java.util.Set<Long> plugSet,
             int srcX, int srcY, int srcZ, List<int[]> wallDesign, int[] doorDesign,
             int[] breakDesign, int[] breakDir, int[] interiorDesign) {
            this.name = name; this.kind = kind; this.definition = definition;
            int minX = Integer.MAX_VALUE, minY = Integer.MAX_VALUE, minZ = Integer.MAX_VALUE;
            int maxX = Integer.MIN_VALUE, maxY = Integer.MIN_VALUE, maxZ = Integer.MIN_VALUE;
            for (long k : inSet) {
                int x = dkx(k), y = dky(k), z = dkz(k);
                minX = Math.min(minX, x); minY = Math.min(minY, y); minZ = Math.min(minZ, z);
                maxX = Math.max(maxX, x); maxY = Math.max(maxY, y); maxZ = Math.max(maxZ, z);
            }
            int dMinX = minX - 1, dMinY = minY - 1, dMinZ = minZ - 1;
            int rw = (maxX - minX + 1) + 2, rh = (maxY - minY + 1) + 2, rd = (maxZ - minZ + 1) + 2;
            this.sx = roundUp16(rw + 2 * PAD); this.sy = roundUp16(rh + 2 * PAD); this.sz = roundUp16(rd + 2 * PAD);
            this.n = sx * sy * sz;
            this.ox = PAD - dMinX; this.oy = PAD - dMinY; this.oz = PAD - dMinZ;
            this.interior = new boolean[n]; this.plug = new boolean[n]; this.barrier0 = new boolean[n];
            for (long k : inSet) interior[idx(dkx(k) + ox, dky(k) + oy, dkz(k) + oz)] = true;
            for (long k : plugSet) plug[idx(dkx(k) + ox, dky(k) + oy, dkz(k) + oz)] = true;
            boolean[] skin = new boolean[n];
            for (int i = 0; i < n; i++) {
                if (!interior[i]) continue;
                int x = i % sx, z = (i / sx) % sz, y = (i / sx) / sz;
                for (int d = 0; d < 6; d++) {
                    int nx = x + DX[d], ny = y + DY[d], nz = z + DZ[d];
                    if ((nx | ny | nz) < 0 || nx >= sx || ny >= sy || nz >= sz) continue;
                    int ni = idx(nx, ny, nz);
                    if (!interior[ni]) skin[ni] = true;
                }
            }
            int ac = 0, bc = 0;
            for (int i = 0; i < n; i++) {
                if (skin[i]) barrier0[i] = true;
                if (plug[i]) barrier0[i] = true;
                if (interior[i] && !plug[i]) ac++;
                if (barrier0[i]) bc++;
            }
            this.aCount = ac;
            this.aCells = new int[ac]; this.barrierCells = new int[bc];
            int ai = 0, bi = 0;
            for (int i = 0; i < n; i++) {
                if (interior[i] && !plug[i]) aCells[ai++] = i;
                if (barrier0[i]) barrierCells[bi++] = i;
            }
            this.wallCells = new int[wallDesign.size()];
            for (int j = 0; j < wallCells.length; j++) {
                int[] c = wallDesign.get(j);
                int ix = idx(c[0] + ox, c[1] + oy, c[2] + oz);
                wallCells[j] = ix;
                if (!interior[ix] || plug[ix]) throw new IllegalStateException(name + " wall cell not A: " + Arrays.toString(c));
            }
            this.wallDoor = idx(doorDesign[0] + ox, doorDesign[1] + oy, doorDesign[2] + oz);
            this.breakCell = idx(breakDesign[0] + ox, breakDesign[1] + oy, breakDesign[2] + oz);
            if (!barrier0[breakCell]) throw new IllegalStateException(name + " break cell not barrier");
            List<Integer> sh = new ArrayList<>();
            int x = breakDesign[0] + breakDir[0], y = breakDesign[1] + breakDir[1], z = breakDesign[2] + breakDir[2];
            while (x >= minX && x <= maxX && y >= minY && y <= maxY && z >= minZ && z <= maxZ) {
                int ix = idx(x + ox, y + oy, z + oz);
                if (!interior[ix] || plug[ix]) break;
                sh.add(ix); x += breakDir[0]; y += breakDir[1]; z += breakDir[2];
            }
            this.shadowCells = sh.stream().mapToInt(Integer::intValue).toArray();
            this.interiorCell = idx(interiorDesign[0] + ox, interiorDesign[1] + oy, interiorDesign[2] + oz);
            if (!interior[interiorCell] || plug[interiorCell]) throw new IllegalStateException(name + " interior cell not A");
            this.label = name + "@" + sx + "x" + sy + "x" + sz;
        }

        int idx(int x, int y, int z) { return (y * sz + z) * sx + x; }
    }

    static List<Geom> buildGeoms() {
        List<Geom> out = new ArrayList<>();
        for (int n : new int[]{5, 8, 10, 12, 16, 18, 32}) out.add(box(n));
        out.add(shell(64)); out.add(shell(128)); out.add(shell(200));
        out.add(hall("hall_x", 63, 7, 7, 0)); out.add(hall("hall_y", 7, 63, 7, 1)); out.add(hall("hall_z", 7, 7, 63, 2));
        out.add(sphere9()); out.add(utube()); out.add(net4()); out.add(dumbbell());
        return out;
    }

    static Geom box(int n) {
        java.util.Set<Long> in = new java.util.HashSet<>();
        for (int x = 1; x <= n; x++) for (int y = 1; y <= n; y++) for (int z = 1; z <= n; z++) in.add(dk(x, y, z));
        int c = (n + 1) / 2;
        List<int[]> wall = new ArrayList<>();
        for (int y = 1; y <= n; y++) for (int z = 1; z <= n; z++) wall.add(new int[]{c, y, z});
        return new Geom("box" + n, "box", "interior 1.." + n + " cubed", in, java.util.Set.of(), c, c, c,
                wall, new int[]{c, c, c}, new int[]{0, c, c}, new int[]{1, 0, 0}, new int[]{c, c, c});
    }

    static Geom shell(int n) {
        java.util.Set<Long> in = new java.util.HashSet<>();
        for (int x = 1; x <= n - 2; x++) for (int y = 1; y <= n - 2; y++) for (int z = 1; z <= n - 2; z++) in.add(dk(x, y, z));
        int c = n / 2;
        List<int[]> wall = new ArrayList<>();
        for (int y = 1; y <= n - 2; y++) for (int z = 1; z <= n - 2; z++) wall.add(new int[]{c, y, z});
        return new Geom("shell" + n, "shell", "outer region " + n + " cubed, interior 1.." + (n - 2) + " cubed", in, java.util.Set.of(), c, c, c,
                wall, new int[]{c, c, c}, new int[]{0, c, c}, new int[]{1, 0, 0}, new int[]{c, c, c});
    }

    static Geom hall(String name, int dx, int dy, int dz, int axis) {
        java.util.Set<Long> in = new java.util.HashSet<>();
        for (int x = 1; x <= dx; x++) for (int y = 1; y <= dy; y++) for (int z = 1; z <= dz; z++) in.add(dk(x, y, z));
        int cx = (dx + 1) / 2, cy = (dy + 1) / 2, cz = (dz + 1) / 2;
        List<int[]> wall = new ArrayList<>();
        int[] door, brk, dir, inner;
        if (axis == 0) {
            for (int y = 1; y <= dy; y++) for (int z = 1; z <= dz; z++) wall.add(new int[]{cx, y, z});
            door = new int[]{cx, cy, cz}; brk = new int[]{0, cy, cz}; dir = new int[]{1, 0, 0}; inner = new int[]{cx, cy, cz};
        } else if (axis == 1) {
            for (int x = 1; x <= dx; x++) for (int z = 1; z <= dz; z++) wall.add(new int[]{x, cy, z});
            door = new int[]{cx, cy, cz}; brk = new int[]{cx, 0, cz}; dir = new int[]{0, 1, 0}; inner = new int[]{cx, cy, cz};
        } else {
            for (int x = 1; x <= dx; x++) for (int y = 1; y <= dy; y++) wall.add(new int[]{x, y, cz});
            door = new int[]{cx, cy, cz}; brk = new int[]{cx, cy, 0}; dir = new int[]{0, 0, 1}; inner = new int[]{cx, cy, cz};
        }
        return new Geom(name, "hall", "interior 1.." + dx + " x 1.." + dy + " x 1.." + dz, in, java.util.Set.of(), cx, cy, cz,
                wall, door, brk, dir, inner);
    }

    static Geom sphere9() {
        java.util.Set<Long> in = new java.util.HashSet<>();
        for (int x = 0; x <= 20; x++) for (int y = 0; y <= 20; y++) for (int z = 0; z <= 20; z++) {
            int a = x - 10, b = y - 10, c = z - 10;
            if (a * a + b * b + c * c <= 81) in.add(dk(x, y, z));
        }
        List<int[]> wall = new ArrayList<>();
        for (int y = 0; y <= 20; y++) for (int z = 0; z <= 20; z++) {
            int a = y - 10, b = z - 10;
            if (a * a + b * b <= 81) wall.add(new int[]{10, y, z});
        }
        return new Geom("sphere9", "sphere", "cells in 0..20 within radius 9 of (10,10,10)", in, java.util.Set.of(), 10, 10, 10,
                wall, new int[]{10, 10, 10}, new int[]{0, 10, 10}, new int[]{1, 0, 0}, new int[]{10, 10, 10});
    }

    static Geom utube() {
        java.util.Set<Long> in = new java.util.HashSet<>();
        for (int x = 4; x <= 6; x++) for (int y = 4; y <= 30; y++) for (int z = 8; z <= 10; z++) in.add(dk(x, y, z));
        for (int x = 4; x <= 30; x++) for (int y = 4; y <= 6; y++) for (int z = 8; z <= 10; z++) in.add(dk(x, y, z));
        for (int x = 4; x <= 30; x++) for (int y = 28; y <= 30; y++) for (int z = 8; z <= 10; z++) in.add(dk(x, y, z));
        List<int[]> wall = new ArrayList<>();
        for (int y = 4; y <= 6; y++) for (int z = 8; z <= 10; z++) wall.add(new int[]{17, y, z});
        return new Geom("utube", "utube", "sideways U, 3x3 section, three 27-long runs", in, java.util.Set.of(), 5, 17, 9,
                wall, new int[]{17, 5, 9}, new int[]{3, 17, 9}, new int[]{1, 0, 0}, new int[]{20, 5, 9});
    }

    static Geom net4() {
        java.util.Set<Long> in = new java.util.HashSet<>();
        for (int cx : new int[]{8, 32}) for (int cz : new int[]{8, 32})
            for (int x = cx - 4; x <= cx + 4; x++) for (int y = 5; y <= 11; y++) for (int z = cz - 4; z <= cz + 4; z++) in.add(dk(x, y, z));
        for (int x = 13; x <= 27; x++) for (int y = 7; y <= 9; y++) for (int z = 7; z <= 9; z++) in.add(dk(x, y, z));
        for (int z = 13; z <= 27; z++) for (int y = 7; y <= 9; y++) for (int x = 31; x <= 33; x++) in.add(dk(x, y, z));
        for (int x = 13; x <= 27; x++) for (int y = 7; y <= 9; y++) for (int z = 31; z <= 33; z++) in.add(dk(x, y, z));
        for (int z = 13; z <= 27; z++) for (int y = 7; y <= 9; y++) for (int x = 7; x <= 9; x++) in.add(dk(x, y, z));
        List<int[]> wall = new ArrayList<>();
        for (int y = 7; y <= 9; y++) for (int z = 7; z <= 9; z++) wall.add(new int[]{20, y, z});
        for (int x = 7; x <= 9; x++) for (int y = 7; y <= 9; y++) wall.add(new int[]{x, y, 20});
        return new Geom("net4", "net4", "four 9x7x9 rooms joined in a ring by 3x3 corridors", in, java.util.Set.of(), 8, 8, 8,
                wall, new int[]{20, 8, 8}, new int[]{3, 8, 8}, new int[]{1, 0, 0}, new int[]{20, 8, 8});
    }

    static Geom dumbbell() {
        java.util.Set<Long> in = new java.util.HashSet<>();
        for (int x = 4; x <= 14; x++) for (int y = 5; y <= 11; y++) for (int z = 4; z <= 14; z++) in.add(dk(x, y, z));
        for (int x = 26; x <= 36; x++) for (int y = 5; y <= 11; y++) for (int z = 4; z <= 14; z++) in.add(dk(x, y, z));
        for (int x = 15; x <= 25; x++) for (int y = 7; y <= 9; y++) for (int z = 7; z <= 9; z++) in.add(dk(x, y, z));
        java.util.Set<Long> plugs = new java.util.HashSet<>();
        for (int y = 7; y <= 9; y++) for (int z = 7; z <= 9; z++) plugs.add(dk(20, y, z));
        List<int[]> wall = new ArrayList<>();
        for (int y = 5; y <= 11; y++) for (int z = 4; z <= 14; z++) wall.add(new int[]{9, y, z});
        return new Geom("dumbbell", "dumbbell", "two 11x7x11 rooms + 3x3 corridor with 9-cell plug at x=20", in, plugs, 9, 8, 9,
                wall, new int[]{9, 8, 9}, new int[]{3, 8, 8}, new int[]{1, 0, 0}, new int[]{9, 8, 9});
    }

    // ------------------------------------------------------------------
    // independent oracle: A = passable & six-direction HIT; groups = 6-connected components
    // ------------------------------------------------------------------
    static final class Oracle {
        final int sx, sy, sz, n;
        final boolean[] barrier, a;
        final int[] queue;

        Oracle(int sx, int sy, int sz, boolean[] base) {
            this.sx = sx; this.sy = sy; this.sz = sz; this.n = sx * sy * sz;
            this.barrier = new boolean[n];
            this.a = new boolean[n];
            this.queue = new int[n];
            if (base != null) System.arraycopy(base, 0, barrier, 0, n);
        }

        Oracle(Shape sh) { this(sh.sx, sh.sy, sh.sz, sh.base); }

        void set(int idx, boolean b) { barrier[idx] = b; }

        int[] evalSizes() {
            final int sx = this.sx, sy = this.sy, sz = this.sz, n = this.n;
            boolean[] a = this.a;
            Arrays.fill(a, false);
            for (int i = 0; i < n; i++) a[i] = !barrier[i];
            int plane = sx * sz;
            for (int y = 0; y < sy; y++) for (int z = 0; z < sz; z++) {
                int base = y * plane + z * sx;
                boolean seen = false;
                for (int x = 0; x < sx; x++) { int i = base + x; if (barrier[i]) seen = true; else if (!seen) a[i] = false; }
                seen = false;
                for (int x = sx - 1; x >= 0; x--) { int i = base + x; if (barrier[i]) seen = true; else if (!seen) a[i] = false; }
            }
            for (int z = 0; z < sz; z++) for (int x = 0; x < sx; x++) {
                boolean seen = false;
                for (int y = 0; y < sy; y++) { int i = y * plane + z * sx + x; if (barrier[i]) seen = true; else if (!seen) a[i] = false; }
                seen = false;
                for (int y = sy - 1; y >= 0; y--) { int i = y * plane + z * sx + x; if (barrier[i]) seen = true; else if (!seen) a[i] = false; }
            }
            for (int y = 0; y < sy; y++) for (int x = 0; x < sx; x++) {
                int base = y * plane + x;
                boolean seen = false;
                for (int z = 0; z < sz; z++) { int i = base + z * sx; if (barrier[i]) seen = true; else if (!seen) a[i] = false; }
                seen = false;
                for (int z = sz - 1; z >= 0; z--) { int i = base + z * sx; if (barrier[i]) seen = true; else if (!seen) a[i] = false; }
            }
            int[] q = queue;
            int[] sizes = new int[16];
            int sc = 0;
            for (int s = 0; s < n; s++) {
                if (!a[s]) continue;
                int head = 0, tail = 0;
                q[tail++] = s;
                a[s] = false;
                while (head < tail) {
                    int i = q[head++];
                    int x = i % sx, z = (i / sx) % sz, y = (i / sx) / sz;
                    if (x > 0) { int j = i - 1; if (a[j]) { a[j] = false; q[tail++] = j; } }
                    if (x < sx - 1) { int j = i + 1; if (a[j]) { a[j] = false; q[tail++] = j; } }
                    if (z > 0) { int j = i - sx; if (a[j]) { a[j] = false; q[tail++] = j; } }
                    if (z < sz - 1) { int j = i + sx; if (a[j]) { a[j] = false; q[tail++] = j; } }
                    if (y > 0) { int j = i - plane; if (a[j]) { a[j] = false; q[tail++] = j; } }
                    if (y < sy - 1) { int j = i + plane; if (a[j]) { a[j] = false; q[tail++] = j; } }
                }
                if (sc == sizes.length) sizes = Arrays.copyOf(sizes, sizes.length * 2);
                sizes[sc++] = tail;
            }
            return Arrays.copyOf(sizes, sc);
        }
    }

    // ------------------------------------------------------------------
    // generic shape wrapper (official + synthetic)
    // ------------------------------------------------------------------
    static final class Shape {
        String name, label;
        int sx, sy, sz, n, a0;
        boolean[] base;
        int[] barriers, aCells;
        int[] wall = new int[0];
        int[][] rows = new int[0][];
        int door = -1, breakCell = -1, interiorCell = -1;
        int[] shadow = new int[0];
        boolean heavy, wallSplits, allBarrierBase, official, doShellPerBlock;
        int splitCount, wallGroups;
        int[] baseSizes;
    }

    static int[][] rowsByAxis(int[] cells, int sx, int sy, int sz, int axis) {
        LinkedHashMap<Integer, List<Integer>> m = new LinkedHashMap<>();
        for (int c : cells) {
            int key = axis == 0 ? c % sx : (axis == 1 ? (c / sx) / sz : (c / sx) % sz);
            m.computeIfAbsent(key, k -> new ArrayList<>()).add(c);
        }
        int[][] out = new int[m.size()][];
        int i = 0;
        for (List<Integer> l : m.values()) {
            out[i] = new int[l.size()];
            for (int j = 0; j < l.size(); j++) out[i][j] = l.get(j);
            i++;
        }
        return out;
    }

    static Shape fromGeom(Geom g) {
        Shape sh = new Shape();
        sh.name = g.name; sh.label = g.label; sh.official = true;
        sh.sx = g.sx; sh.sy = g.sy; sh.sz = g.sz; sh.n = g.sx * g.sy * g.sz; sh.a0 = g.aCount;
        sh.base = g.barrier0.clone();
        sh.barriers = g.barrierCells.clone();
        sh.aCells = g.aCells.clone();
        sh.wall = g.wallCells.clone();
        sh.door = g.wallDoor;
        sh.breakCell = g.breakCell;
        sh.shadow = g.shadowCells.clone();
        sh.interiorCell = g.interiorCell;
        sh.heavy = g.aCount >= 3_000_000;
        sh.allBarrierBase = false;
        sh.rows = rowsByAxis(sh.wall, sh.sx, sh.sy, sh.sz,
                (g.kind.equals("hall_y") || g.kind.equals("hall_z")) ? 0 : 1);
        sh.doShellPerBlock = true;
        Oracle o = new Oracle(sh);
        sh.baseSizes = sorted(o.evalSizes());
        for (int c : sh.wall) o.set(c, true);
        sh.wallGroups = o.evalSizes().length;
        sh.splitCount = sh.wallGroups - sh.baseSizes.length;
        sh.wallSplits = sh.splitCount > 0;
        if (sh.a0 != sum(sh.baseSizes)) throw new IllegalStateException("oracle baseline mismatch " + sh.name);
        return sh;
    }

    static Shape makeShape(String name, String label, int sx, int sy, int sz, boolean[] base, int[] barriers, int[] aCells,
                           int[] wall, int rowAxis, int door, int breakCell, int interiorCell, int[] shadow,
                           boolean allBarrierBase, boolean doShell) {
        Shape sh = new Shape();
        sh.name = name; sh.label = label; sh.official = false;
        sh.sx = sx; sh.sy = sy; sh.sz = sz; sh.n = sx * sy * sz; sh.a0 = aCells.length;
        sh.base = base; sh.barriers = barriers; sh.aCells = aCells;
        sh.wall = wall == null ? new int[0] : wall;
        sh.rows = sh.wall.length == 0 ? new int[0][] : rowsByAxis(sh.wall, sx, sy, sz, rowAxis);
        sh.door = door; sh.breakCell = breakCell; sh.interiorCell = interiorCell;
        sh.shadow = shadow == null ? new int[0] : shadow;
        sh.allBarrierBase = allBarrierBase;
        sh.doShellPerBlock = doShell;
        sh.heavy = sh.a0 >= 3_000_000;
        Oracle o = new Oracle(sh);
        sh.baseSizes = sorted(o.evalSizes());
        for (int c : sh.wall) o.set(c, true);
        sh.wallGroups = o.evalSizes().length;
        sh.splitCount = sh.wallGroups - sh.baseSizes.length;
        sh.wallSplits = sh.splitCount > 0;
        if (sh.a0 != sum(sh.baseSizes)) throw new IllegalStateException("oracle baseline mismatch " + sh.name);
        return sh;
    }

    // synthetic predicates copied from V11Bench / SCENARIOS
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

    static boolean thinwallA(int x, int y, int z) {
        int lx = x - 8, ly = y - 8, lz = z - 8;
        if (lx < 0 || lx > 31 || ly < 0 || ly > 31 || lz < 0 || lz > 31) return false;
        return (lx & 3) >= 1 && (ly & 3) >= 1 && (lz & 3) >= 1;
    }

    /** Synthetic all-barrier-with-A-passable shape (64^3): pipegrid / manifold / thinwall. */
    static Shape syntheticShape(String name, String label, java.util.function.Predicate<Integer> aPred,
                                java.util.function.Predicate<Integer> wallPred, int door, int rowAxis,
                                int interiorCell, int[] shadow) {
        final int D = 64, n = D * D * D;
        boolean[] base = new boolean[n];
        List<Integer> aList = new ArrayList<>();
        List<Integer> wallList = new ArrayList<>();
        for (int i = 0; i < n; i++) {
            int x = i % D, z = (i / D) % D, y = (i / D) / D;
            if (aPred.test(i)) {
                aList.add(i);
                if (wallPred.test(i)) wallList.add(i);
            } else {
                base[i] = true;
            }
        }
        int[] aCells = aList.stream().mapToInt(Integer::intValue).toArray();
        int[] wall = wallList.stream().mapToInt(Integer::intValue).toArray();
        int[] barriers = new int[n - aList.size()];
        int bi = 0;
        for (int i = 0; i < n; i++) if (base[i]) barriers[bi++] = i;
        return makeShape(name, label, D, D, D, base, barriers, aCells, wall, rowAxis, door, -1, interiorCell, shadow, true, false);
    }

    static Shape pipeGridShape(int cutZ) {
        int door = (1 * 64 + cutZ) * 64 + 1;
        int interior = (1 * 64 + 5) * 64 + 1;
        return syntheticShape(cutZ == 31 ? "pipegrid" : "pipegrid_z" + cutZ, "pipegrid@64^3(z" + cutZ + ")", i -> {
            int x = i % 64, z = (i / 64) % 64, y = (i / 64) / 64;
            return pipe3x3A(x, y, z);
        }, i -> ((i / 64) % 64) == cutZ, door, 1, interior, null);
    }

    static Shape manifoldShape() {
        int door = (1 * 64 + 31) * 64 + 1;
        return syntheticShape("manifold", "manifold@64^3(wall144)", i -> {
            int x = i % 64, z = (i / 64) % 64, y = (i / 64) / 64;
            return manifoldA(x, y, z);
        }, i -> ((i / 64) % 64) == 31, door, 1, (1 * 64 + 5) * 64 + 1, null);
    }

    static Shape manifoldCut3Shape() {
        int door = (2 * 64 + 5) * 64 + 2;
        return syntheticShape("manifold_cut3", "manifold@64^3(cut3x3_z5)", i -> {
            int x = i % 64, z = (i / 64) % 64, y = (i / 64) / 64;
            return manifoldA(x, y, z);
        }, i -> {
            int x = i % 64, z = (i / 64) % 64, y = (i / 64) / 64;
            return z == 5 && x >= 1 && x <= 3 && y >= 1 && y <= 3;
        }, door, 1, (1 * 64 + 5) * 64 + 1, null);
    }

    static Shape thinwallShape() {
        int door = (10 * 64 + 10) * 64 + 10;
        return syntheticShape("thinwall", "thinwall@64^3(z10_64rooms)", i -> {
            int x = i % 64, z = (i / 64) % 64, y = (i / 64) / 64;
            return thinwallA(x, y, z);
        }, i -> {
            int x = i % 64, z = (i / 64) % 64, y = (i / 64) / 64;
            return z == 10 && thinwallA(x, y, z);
        }, door, 1, (9 * 64 + 9) * 64 + 9, null);
    }

    /** archiveStressMap Room A only in a 64^3 domain: shell 0..19 + inner wall x=8,y=1..15,z=1..15 (A=5607). */
    static Shape archiveRoomAShape() {
        final int D = 64, n = D * D * D;
        boolean[] base = new boolean[n];
        List<Integer> order = new ArrayList<>();
        for (int x = 0; x <= 19; x++) for (int y = 0; y <= 19; y++) for (int z = 0; z <= 19; z++) {
            if (x == 0 || x == 19 || y == 0 || y == 19 || z == 0 || z == 19) {
                int idx = (y * D + z) * D + x;
                base[idx] = true; order.add(idx);
            }
        }
        for (int y = 1; y <= 15; y++) for (int z = 1; z <= 15; z++) {
            int idx = (y * D + z) * D + 8;
            base[idx] = true; order.add(idx);
        }
        int[] barriers = order.stream().mapToInt(Integer::intValue).toArray();
        List<Integer> aList = new ArrayList<>();
        for (int x = 0; x <= 19; x++) for (int y = 0; y <= 19; y++) for (int z = 0; z <= 19; z++) {
            if (x == 0 || x == 19 || y == 0 || y == 19 || z == 0 || z == 19) continue;
            if (x == 8 && y >= 1 && y <= 15 && z >= 1 && z <= 15) continue;
            aList.add((y * D + z) * D + x);
        }
        int[] aCells = aList.stream().mapToInt(Integer::intValue).toArray();
        int breakCell = (8 * D + 8) * D + 0;
        List<Integer> sh = new ArrayList<>();
        for (int x = 1; x <= 7; x++) sh.add((8 * D + 8) * D + x);
        int[] shadow = sh.stream().mapToInt(Integer::intValue).toArray();
        int interior = (3 * D + 3) * D + 12;
        return makeShape("archive_roomA", "archive_RoomA@64^3", D, D, D, base, barriers, aCells, null, 1, -1,
                breakCell, interior, shadow, false, true);
    }

    static Shape byName(List<Shape> shapes, String name) {
        for (Shape s : shapes) if (s.name.equals(name)) return s;
        throw new IllegalArgumentException("no shape " + name);
    }

    static BinaryStarMap shapeMap(Shape sh, boolean baseline) {
        BinaryStarMap m = new BinaryStarMap(sh.sx, sh.sy, sh.sz);
        if (sh.allBarrierBase && baseline) {
            m.resetAllBarrier();
            for (int i = 0; i < sh.n; i++) {
                if (!sh.base[i]) m.setBarrier(i % sh.sx, (i / sh.sx) / sh.sz, (i / sh.sx) % sh.sz, false);
            }
            return m;
        }
        m.resetAllPassable();
        if (baseline) {
            for (int idx : sh.barriers) m.setBarrier(idx % sh.sx, (idx / sh.sx) / sh.sz, (idx / sh.sx) % sh.sz, true);
        }
        return m;
    }

    static SealEngine baselineEngine(Shape sh) {
        SealEngine e = new SealEngine(shapeMap(sh, true));
        e.rebuildIndexFromMap();
        return e;
    }

    // ------------------------------------------------------------------
    // rows / checks
    // ------------------------------------------------------------------
    static LinkedHashMap<String, String> row(String kind, String section, String scenario, String shape, String phase, String op) {
        LinkedHashMap<String, String> r = new LinkedHashMap<>();
        r.put("kind", kind);
        r.put("run_tag", RUN_TAG);
        r.put("section", section);
        r.put("scenario", scenario);
        r.put("shape", shape);
        r.put("phase", phase);
        r.put("op", op);
        r.put("strategy", STRATEGY_LABEL);
        r.put("engine", ENGINE_LABEL);
        return r;
    }

    static void topo(Map<String, String> r, SealEngine e) {
        Matcher m = TOPO.matcher(e.statsLine());
        if (m.find()) {
            r.put("topoBuilt", m.group(1)); r.put("topoSingle", m.group(2)); r.put("topoMulti", m.group(3));
            r.put("topoComplex", m.group(4)); r.put("dirtyTopology", m.group(5));
        }
    }

    static void counters(Map<String, String> r, SealEngine.BatchResult br) {
        r.put("changes", "" + br.changes); r.put("actualToggles", "" + br.actualToggles);
        r.put("removedA", "" + br.removedA); r.put("addedA", "" + br.addedA);
        r.put("splits", "" + br.splits); r.put("merges", "" + br.merges); r.put("splitAttempts", "" + br.splitAttempts);
        r.put("groupsAfter", "" + br.groupsAfter);
        r.put("floodRuns", "" + br.floodRuns); r.put("floodVisitedCells", "" + br.floodVisitedCells);
        r.put("floodVisitedPages", "" + br.floodVisitedPages); r.put("floodBulkComponents", "" + br.floodBulkComponents);
        r.put("floodBulkPages", "" + br.floodBulkPages); r.put("floodComplexPages", "" + br.floodComplexPages);
        r.put("pagesRebuilt", "" + br.pagesRebuilt); r.put("bDirtyGroups", "" + br.bDirtyGroups);
        r.put("fallbackFloods", "" + br.fallbackFloods); r.put("fallbackUsed", "" + br.fallbackUsed);
        r.put("fallbackReason", br.fallbackReason == null ? "" : br.fallbackReason);
        r.put("fastNegated", optInt(br, "fastNegated"));
        r.put("fastNegationMisses", optInt(br, "fastNegationMisses"));
        r.put("legacySplits", optInt(br, "legacySplits"));
        r.put("streamSplits", optInt(br, "streamSplits"));
        r.put("parallelSplits", optInt(br, "parallelSplits"));
        r.put("streamCells", optLong(br, "streamCells"));
        r.put("parallelTasks", optLong(br, "parallelTasks"));
        r.put("parallelCells", optLong(br, "parallelCells"));
    }

    /** One timed applyChanges op: writes an op row and adds to series (if seriesId != null). */
    static SealEngine.BatchResult op(Sink s, String section, Shape sh, String phase, String opName, String order, int cycle, int step,
                                     int batch, boolean warmup, SealEngine e, List<EngineChange> changes, String seriesId, String note) throws IOException {
        int a0 = e.aCount();
        long t0 = System.nanoTime();
        SealEngine.BatchResult br = e.applyChanges(changes);
        long ns = System.nanoTime() - t0;
        Map<String, String> r = row("op", section, sh.name, sh.label, phase, opName);
        r.put("order", order == null ? "" : order);
        r.put("cycle", "" + cycle); r.put("step", "" + step); r.put("warmup", warmup ? "true" : "false"); r.put("batch", "" + batch);
        r.put("ns", "" + ns); r.put("ms", ms(ns));
        counters(r, br);
        r.put("aBefore", "" + a0); r.put("aAfter", "" + br.aAfter);
        r.put("notes", note == null ? "" : note);
        topo(r, e);
        s.writePerf(r);
        if (seriesId != null) s.addSeries(seriesId, "op", section, sh.name, sh.label, phase, order == null ? "" : order,
                ns, br, a0, br.aAfter, br.groupsAfter, note);
        return br;
    }

    /**
     * Independent + engine correctness check at a checkpoint: verify(), engine current-vs-oracle partition,
     * and/or the Round2 independent star-closure oracle. Writes kind=check row.
     */
    static void check(Sink s, String section, Shape sh, String phase, String opName, int cycle, SealEngine e, Oracle o,
                      int[] expSizes, boolean verify, boolean engineOracle, String notes) throws IOException {
        long vms = 0;
        SealEngine.Verification v = null;
        if (verify) {
            long t0 = System.nanoTime();
            v = e.verify();
            vms = System.nanoTime() - t0;
        }
        long cms = 0, oms = 0;
        boolean om = false;
        if (engineOracle) {
            long c0 = System.nanoTime();
            long[] cur = e.currentPartition();
            long c1 = System.nanoTime();
            long[] orc = e.oraclePartition();
            long c2 = System.nanoTime();
            cms = c1 - c0; oms = c2 - c1;
            om = Arrays.equals(cur, orc);
        }
        int[] got = groupSizes(e);
        int oracleA = -1;
        int[] oracleSizes = null;
        if (o != null) {
            oracleSizes = sorted(o.evalSizes());
            oracleA = sum(oracleSizes);
        }
        int[] exp = oracleSizes != null ? oracleSizes : (expSizes != null ? sorted(expSizes) : null);
        boolean sizeOk = true;
        if (exp != null) {
            sizeOk = Arrays.equals(sorted(got), exp);
            if (oracleSizes != null) sizeOk = sizeOk && e.aCount() == oracleA;
            else sizeOk = sizeOk && e.aCount() == sum(exp);
        }
        Map<String, String> r = row("check", section, sh.name, sh.label, phase, opName);
        r.put("cycle", "" + cycle); r.put("rep", "0"); r.put("warmup", "false");
        r.put("verifyOk", verify ? String.valueOf(v.ok) : "skipped");
        if (verify) r.put("verifyMs", ms(vms));
        r.put("oracleMatch", engineOracle ? String.valueOf(om) : "skipped");
        if (engineOracle) { r.put("oracleMs", ms(oms)); r.put("currentPartitionMs", ms(cms)); }
        if (oracleSizes != null) { r.put("oracle2A", "" + oracleA); r.put("oracle2Groups", sizesText(oracleSizes)); }
        if (exp != null) r.put("expectedGroups", sizesText(exp));
        r.put("sizeMatch", String.valueOf(sizeOk));
        r.put("aAfter", "" + e.aCount()); r.put("groupsAfter", "" + e.activeGroups());
        r.put("groupSizes", sizesText(got));
        r.put("notes", notes == null ? "" : notes);
        topo(r, e);
        s.writePerf(r);
        if (verify && !v.ok) s.fail("verify failed " + sh.name + "/" + phase + "/" + opName + ": " + v);
        if (engineOracle && !om) s.fail("engine oracle mismatch " + sh.name + "/" + phase + "/" + opName);
        if (!sizeOk) {
            s.fail("size mismatch " + sh.name + "/" + phase + "/" + opName + " expected=" + sizesText(exp)
                    + " got=" + sizesText(got) + " A=" + e.aCount() + (oracleSizes != null ? " oracleA=" + oracleA : ""));
        }
    }

    // ------------------------------------------------------------------
    // suite pieces
    // ------------------------------------------------------------------
    static SealEngine measureBaseline(Sink s, String section, Shape sh, int reps, boolean fullCheck, boolean engineOracleAtBaseline) throws IOException {
        SealEngine keep = null;
        for (int rep = 0; rep < reps; rep++) {
            long t0 = System.nanoTime();
            BinaryStarMap m = shapeMap(sh, true);
            long t1 = System.nanoTime();
            SealEngine e = new SealEngine(m);
            long t2 = System.nanoTime();
            e.rebuildIndexFromMap();
            long t3 = System.nanoTime();
            Map<String, String> mf = row("baseline", section, sh.name, sh.label, "map_fill", "map_fill");
            mf.put("rep", "" + rep); mf.put("warmup", rep == 0 ? "true" : "false");
            mf.put("ns", "" + (t1 - t0)); mf.put("ms", ms(t1 - t0));
            mf.put("notes", "construct BinaryStarMap from shape barriers");
            s.writePerf(mf);
            Map<String, String> bb = row("baseline", section, sh.name, sh.label, "baseline_build", "baseline_build");
            bb.put("rep", "" + rep); bb.put("warmup", rep == 0 ? "true" : "false");
            bb.put("ns", "" + (t3 - t2)); bb.put("ms", ms(t3 - t2));
            bb.put("aBefore", "0"); bb.put("aAfter", "" + e.aCount()); bb.put("groupsAfter", "" + e.activeGroups());
            topo(bb, e);
            s.writePerf(bb);
            s.expect(e.aCount() == sh.a0 && e.activeGroups() == sh.baseSizes.length,
                    "baseline " + sh.name + " expected A=" + sh.a0 + " groups=" + sh.baseSizes.length
                            + " got A=" + e.aCount() + " groups=" + e.activeGroups());
            if (rep > 0) {
                s.addSeries("baseline_build/" + sh.name, "baseline", section, sh.name, sh.label, "baseline_build", "",
                        t3 - t2, null, 0, e.aCount(), e.activeGroups(), "fresh map; rebuildIndexFromMap only (map_fill separate)");
            }
            if (rep == 0) {
                keep = e;
                if (fullCheck) {
                    Oracle o = new Oracle(sh);
                    check(s, section, sh, "baseline", "baseline_check", 0, e, o, null, true, engineOracleAtBaseline,
                            "verify + independent star-closure oracle" + (engineOracleAtBaseline ? " + engine oraclePartition" : ""));
                }
            }
        }
        return keep;
    }

    static void interiorShadow(Sink s, String section, Shape sh, SealEngine e, Oracle o, int reps, boolean engineOracle) throws IOException {
        int[] baseSizes = sh.baseSizes;
        if (sh.interiorCell >= 0) {
            int c = sh.interiorCell;
            for (int rep = 0; rep < reps; rep++) {
                int a0 = e.aCount();
                SealEngine.BatchResult im = op(s, section, sh, "interior_put", "interior_a_minus_1", "single", 0, rep, 1, false, e,
                        List.of(EngineChange.barrier(xof(sh, c), yof(sh, c), zof(sh, c))), "interior_put/" + sh.name, "single interior A-1 at centre");
                o.set(c, true);
                s.expect(im.removedA == 1 && im.splits == 0 && im.groupsAfter == baseSizes.length,
                        "interior put counters " + sh.name + " removedA=" + im.removedA + " splits=" + im.splits + " groups=" + im.groupsAfter);
                if (rep == 0) check(s, section, sh, "interior_put", "interior_put_check", 0, e, o, null, !sh.heavy, false, "single interior A-1");
                SealEngine.BatchResult ip = op(s, section, sh, "interior_remove", "interior_a_plus_1", "single", 0, rep, 1, false, e,
                        List.of(EngineChange.passable(xof(sh, c), yof(sh, c), zof(sh, c))), "interior_remove/" + sh.name, "restore interior cell");
                o.set(c, false);
                s.expect(ip.addedA == 1 && ip.groupsAfter == baseSizes.length,
                        "interior remove counters " + sh.name + " addedA=" + ip.addedA + " groups=" + ip.groupsAfter);
                if (rep == 0) check(s, section, sh, "interior_remove", "interior_remove_check", 0, e, o, null, !sh.heavy, false, "restore interior A+1");
            }
        }
        if (sh.breakCell >= 0 && sh.shadow.length > 0) {
            int b = sh.breakCell;
            int shadowLen = sh.shadow.length;
            for (int rep = 0; rep < reps; rep++) {
                SealEngine.BatchResult sb = op(s, section, sh, "shadow_break", "shadow_break", "single", 0, rep, 1, false, e,
                        List.of(EngineChange.passable(xof(sh, b), yof(sh, b), zof(sh, b))), "shadow_break/" + sh.name,
                        "face-centre shell barrier removed -> shadow column of " + shadowLen + " A lost");
                o.set(b, false);
                s.expect(sb.removedA == shadowLen && sb.splits == 0 && sb.groupsAfter == baseSizes.length,
                        "shadow break counters " + sh.name + " removedA=" + sb.removedA + " expected=" + shadowLen + " splits=" + sb.splits);
                if (rep == 0) check(s, section, sh, "shadow_break", "shadow_break_check", 0, e, o, null, !sh.heavy, !sh.heavy && engineOracle, "shadow break");
                SealEngine.BatchResult sr = op(s, section, sh, "shadow_repair", "shadow_repair", "single", 0, rep, 1, false, e,
                        List.of(EngineChange.barrier(xof(sh, b), yof(sh, b), zof(sh, b))), "shadow_repair/" + sh.name,
                        "restore shell barrier: A+ " + shadowLen + ", no flood expected");
                o.set(b, true);
                s.expect(sr.addedA == shadowLen && sr.groupsAfter == baseSizes.length && sr.aAfter == sh.a0,
                        "shadow repair counters " + sh.name + " addedA=" + sr.addedA + " groups=" + sr.groupsAfter);
                if (rep == 0) check(s, section, sh, "shadow_repair", "shadow_repair_check", 0, e, o, null, !sh.heavy, !sh.heavy && engineOracle, "shadow repair");
            }
        }
    }

    /** Per-block wall build + door open/close + per-block wall destroy, on fresh baseline per cycle. */
    static void perBlockWall(Sink s, String section, Shape sh, String order, int cycles, boolean engineOracleFirst, boolean ab) throws IOException {
        int W = sh.wall.length;
        Random rnd = new Random(0x5EED0000L + sh.name.hashCode() * 31L + order.hashCode());
        String buildSeries = (order.equals("ordered") ? "wall_perblock_build/" : "wall_perblock_build_rand/") + sh.name;
        String destroySeries = (order.equals("ordered") ? "wall_perblock_destroy/" : "wall_perblock_destroy_rand/") + sh.name;
        for (int cycle = 0; cycle < cycles; cycle++) {
            SealEngine e = baselineEngine(sh);
            Oracle o = new Oracle(sh);
            int[] ord = new int[W];
            for (int i = 0; i < W; i++) ord[i] = i;
            if (order.equals("random")) shuffle(ord, rnd);
            int rowLen = sh.rows.length > 0 ? sh.rows[0].length : 0;
            boolean eo = engineOracleFirst && cycle == 0;
            long removed = 0, floods = 0, fastHit = 0, fastMiss = 0;
            int splits = 0, violations = 0;
            for (int k = 0; k < W; k++) {
                int wc = sh.wall[ord[k]];
                int a0 = e.aCount();
                long t0 = System.nanoTime();
                SealEngine.BatchResult br = e.applyChanges(List.of(EngineChange.barrier(xof(sh, wc), yof(sh, wc), zof(sh, wc))));
                long ns = System.nanoTime() - t0;
                o.set(wc, true);
                String tag = (k == W - 1) ? "closing" : pageEdgeTag(sh, wc);
                s.step(section, sh.name, sh.label, "wall_perblock_build", order, cycle, k, tag, 1, ns, a0, br,
                        buildSeries, null);
                removed += br.removedA; splits += br.splits; floods += br.floodRuns;
                fastHit += optIntVal(br, "fastNegated"); fastMiss += optIntVal(br, "fastNegationMisses");
                if (br.removedA != 1 || br.addedA != 0) violations++;
                int placed = k + 1;
                boolean last = placed == W, almost = placed == W - 1;
                boolean mid = placed == W / 4 || placed == W / 2 || placed == 3 * W / 4;
                boolean pageRow = order.equals("ordered") && !sh.heavy && rowLen > 0 && placed % (16 * rowLen) == 0 && placed < W;
                if (last || almost || mid || pageRow) {
                    // verify() is expensive at scale: run it at the closing checkpoints of cycle 0 only;
                    // the independent oracle validates every checkpoint (incl. page-boundary rows).
                    boolean v = cycle == 0 && (last || almost);
                    check(s, section, sh, "wall_perblock_build", "checkpoint", cycle, e, o, null, v, eo && (last || almost),
                            "order=" + order + " placed=" + placed + "/" + W + " tag=" + tag);
                }
            }
            if (violations > 0) s.fail("wall_perblock_build counters " + sh.name + " order=" + order + " cycle=" + cycle + " violations=" + violations);
            // splits counts split *events*: intermediate pockets (e.g. sphere9 rim cells) can split and later
            // merge again, so the event count need not equal the final group-count delta. Final groups are
            // validated by the independent oracle in the checkpoint above.
            s.expect(removed == W && splits >= 1,
                    "wall_perblock_build totals " + sh.name + " order=" + order + " cycle=" + cycle + " removed=" + removed
                            + " splitEvents=" + splits + " finalGroups=" + e.activeGroups() + " expectedGroups=" + sh.wallGroups);
            if (fastHit + fastMiss > 0) {
                System.out.println("  [fast] " + sh.name + " wall_build " + order + " cycle=" + cycle + " fastNegated=" + fastHit + " misses=" + fastMiss + " floods=" + floods);
            }
            // door open
            SealEngine.BatchResult od = op(s, section, sh, "door_open", "door_open", order, cycle, 0, 1, false, e,
                    List.of(EngineChange.passable(xof(sh, sh.door), yof(sh, sh.door), zof(sh, sh.door))), "door_open/" + sh.name, "1-cell door in wall centre");
            o.set(sh.door, false);
            s.expect(od.addedA == 1 && od.merges >= 1, "door_open counters " + sh.name + " addedA=" + od.addedA + " merges=" + od.merges);
            boolean vDoor = cycle == 0;
            check(s, section, sh, "door_open", "door_open_check", cycle, e, o, null, vDoor, false, "order=" + order + " door open");
            // door close
            SealEngine.BatchResult cd = op(s, section, sh, "door_close", "door_close", order, cycle, 0, 1, false, e,
                    List.of(EngineChange.barrier(xof(sh, sh.door), yof(sh, sh.door), zof(sh, sh.door))), "door_close/" + sh.name, "close 1-cell door -> re-split");
            o.set(sh.door, true);
            s.expect(cd.removedA == 1 && cd.addedA == 0, "door_close counters " + sh.name + " removedA=" + cd.removedA + " addedA=" + cd.addedA);
            check(s, section, sh, "door_close", "door_close_check", cycle, e, o, null, vDoor, false, "order=" + order + " door close");
            // destroy wall per-block in reverse build order
            long added = 0, dfloods = 0;
            int dsplits = 0, dviol = 0;
            for (int k = W - 1; k >= 0; k--) {
                int wc = sh.wall[ord[k]];
                int a0 = e.aCount();
                long t0 = System.nanoTime();
                SealEngine.BatchResult br = e.applyChanges(List.of(EngineChange.passable(xof(sh, wc), yof(sh, wc), zof(sh, wc))));
                long ns = System.nanoTime() - t0;
                o.set(wc, false);
                int removedCount = W - k;
                String tag = (k == 0) ? "closing" : pageEdgeTag(sh, wc);
                s.step(section, sh.name, sh.label, "wall_perblock_destroy", order, cycle, removedCount - 1, tag, 1, ns, a0, br,
                        destroySeries, null);
                added += br.addedA; dsplits += br.splits; dfloods += br.floodRuns;
                if (br.addedA != 1 || br.removedA != 0 || br.splits != 0) dviol++;
                boolean first = removedCount == 1, last = removedCount == W;
                boolean mid = removedCount == W / 4 || removedCount == W / 2 || removedCount == 3 * W / 4;
                boolean pageRow = order.equals("ordered") && !sh.heavy && rowLen > 0 && removedCount % (16 * rowLen) == 0 && removedCount < W;
                if (first || last || mid || pageRow) {
                    boolean v = cycle == 0 && last;
                    check(s, section, sh, "wall_perblock_destroy", "checkpoint", cycle, e, o, null, v, eo && last,
                            "order=" + order + " removed=" + removedCount + "/" + W);
                }
            }
            if (dviol > 0) s.fail("wall_perblock_destroy counters " + sh.name + " order=" + order + " cycle=" + cycle + " violations=" + dviol);
            s.expect(added == W && dsplits == 0, "wall_perblock_destroy totals " + sh.name + " order=" + order + " cycle=" + cycle + " added=" + added + " splits=" + dsplits);
        }
    }

    /**
     * Fast wall variants: rows (row-batch build -> door open/close -> all-in-one restore), randbatch
     * (random 64-cell batches build + random-batch break), batch (all wall cells in one batch), rowsbreak
     * (one-batch build -> row-by-row break).
     */
    static void fastCycles(Sink s, String section, Shape sh, String variant, int cycles, int rb, boolean ab) throws IOException {
        int W = sh.wall.length;
        Random rnd = new Random(0xFACE0000L + sh.name.hashCode() * 17L + variant.hashCode());
        int rowCount = sh.rows.length;
        int batches = (W + rb - 1) / rb;
        for (int cycle = 0; cycle < cycles; cycle++) {
            SealEngine e = baselineEngine(sh);
            Oracle o = new Oracle(sh);
            boolean v = cycle == 0;
            int sumSplits = 0;
            if (variant.equals("rows")) {
                for (int ri = 0; ri < rowCount; ri++) {
                    int[] row = sh.rows[ri];
                    List<EngineChange> cs = new ArrayList<>(row.length);
                    for (int wc : row) cs.add(EngineChange.barrier(xof(sh, wc), yof(sh, wc), zof(sh, wc)));
                    SealEngine.BatchResult br = op(s, section, sh, "wall_rows_build", "wall_rows_build", "rows", cycle, ri, row.length, false,
                            e, cs, "wall_rows_build/" + sh.name, "row " + (ri + 1) + "/" + rowCount + " batch=" + row.length);
                    for (int wc : row) o.set(wc, true);
                    sumSplits += br.splits;
                    if (br.removedA != row.length) s.fail("wall_rows_build removedA=" + br.removedA + " row=" + row.length + " " + sh.name + " cycle=" + cycle + " ri=" + ri);
                    if (ri == rowCount - 1) {
                        // splits counts split *events* (one per affected baseline group per batch), not new groups:
                        // a single batch can create many components in one event, so only groups/A are exact here.
                        s.expect(sumSplits >= 1 && br.groupsAfter == sh.wallGroups && br.aAfter == sh.a0 - W,
                                "wall_rows_build final counters " + sh.name + " splitEvents=" + sumSplits
                                        + " groups=" + br.groupsAfter + " expectedGroups=" + sh.wallGroups);
                        check(s, section, sh, "wall_rows_build", "split_check", cycle, e, o, null, v, false, "rows=" + rowCount + " W=" + W);
                    }
                }
                SealEngine.BatchResult od = op(s, section, sh, "door_open", "door_open", "rows", cycle, 0, 1, false, e,
                        List.of(EngineChange.passable(xof(sh, sh.door), yof(sh, sh.door), zof(sh, sh.door))), "door_open/" + sh.name, null);
                o.set(sh.door, false);
                s.expect(od.addedA == 1 && od.merges >= 1, "rows door_open counters " + sh.name + " addedA=" + od.addedA);
                check(s, section, sh, "door_open", "door_open_check", cycle, e, o, null, v, false, "rows door open");
                SealEngine.BatchResult cd = op(s, section, sh, "door_close", "door_close", "rows", cycle, 0, 1, false, e,
                        List.of(EngineChange.barrier(xof(sh, sh.door), yof(sh, sh.door), zof(sh, sh.door))), "door_close/" + sh.name, null);
                o.set(sh.door, true);
                s.expect(cd.removedA == 1 && cd.addedA == 0, "rows door_close counters " + sh.name + " removedA=" + cd.removedA);
                List<EngineChange> back = new ArrayList<>(W);
                for (int wc : sh.wall) back.add(EngineChange.passable(xof(sh, wc), yof(sh, wc), zof(sh, wc)));
                SealEngine.BatchResult brk = op(s, section, sh, "wall_batch_break", "wall_batch_break", "batch", cycle, 0, W, false, e, back,
                        "wall_batch_break/" + sh.name, "restore whole wall in one batch");
                for (int wc : sh.wall) o.set(wc, false);
                s.expect(brk.addedA == W && brk.groupsAfter == sh.baseSizes.length && brk.aAfter == sh.a0,
                        "rows restore counters " + sh.name + " addedA=" + brk.addedA + " groups=" + brk.groupsAfter);
                check(s, section, sh, "wall_batch_break", "restore_check", cycle, e, o, null, v, false, "rows cycle restored");
            } else if (variant.equals("randbatch")) {
                int[] ord = new int[W];
                for (int i = 0; i < W; i++) ord[i] = i;
                shuffle(ord, rnd);
                for (int b = 0; b < batches; b++) {
                    int lo = b * rb, hi = Math.min(W, lo + rb);
                    List<EngineChange> cs = new ArrayList<>(hi - lo);
                    for (int j = lo; j < hi; j++) { int wc = sh.wall[ord[j]]; cs.add(EngineChange.barrier(xof(sh, wc), yof(sh, wc), zof(sh, wc))); }
                    SealEngine.BatchResult br = op(s, section, sh, "wall_randbatch_build", "wall_randbatch_build", "randbatch", cycle, b, cs.size(), false,
                            e, cs, "wall_randbatch_build/" + sh.name, "batchSize=" + rb + " batch " + (b + 1) + "/" + batches);
                    for (int j = lo; j < hi; j++) o.set(sh.wall[ord[j]], true);
                    sumSplits += br.splits;
                    if (br.removedA != cs.size()) s.fail("wall_randbatch_build removedA=" + br.removedA + " expected=" + cs.size() + " " + sh.name);
                    if (b == batches - 1) {
                        s.expect(sumSplits >= 1 && br.groupsAfter == sh.wallGroups && br.aAfter == sh.a0 - W,
                                "randbatch final counters " + sh.name + " splitEvents=" + sumSplits
                                        + " groups=" + br.groupsAfter + " expectedGroups=" + sh.wallGroups);
                        check(s, section, sh, "wall_randbatch_build", "split_check", cycle, e, o, null, v, false, "random batches of " + rb);
                    }
                }
                SealEngine.BatchResult od = op(s, section, sh, "door_open", "door_open", "randbatch", cycle, 0, 1, false, e,
                        List.of(EngineChange.passable(xof(sh, sh.door), yof(sh, sh.door), zof(sh, sh.door))), "door_open/" + sh.name, null);
                o.set(sh.door, false);
                s.expect(od.addedA == 1 && od.merges >= 1, "randbatch door_open counters " + sh.name + " addedA=" + od.addedA);
                check(s, section, sh, "door_open", "door_open_check", cycle, e, o, null, v, false, "randbatch door open");
                SealEngine.BatchResult cd = op(s, section, sh, "door_close", "door_close", "randbatch", cycle, 0, 1, false, e,
                        List.of(EngineChange.barrier(xof(sh, sh.door), yof(sh, sh.door), zof(sh, sh.door))), "door_close/" + sh.name, null);
                o.set(sh.door, true);
                s.expect(cd.removedA == 1 && cd.addedA == 0, "randbatch door_close counters " + sh.name + " removedA=" + cd.removedA);
                check(s, section, sh, "door_close", "door_close_check", cycle, e, o, null, v, false, "randbatch door close");
                for (int b = 0; b < batches; b++) {
                    int lo = b * rb, hi = Math.min(W, lo + rb);
                    List<EngineChange> cs = new ArrayList<>(hi - lo);
                    for (int j = lo; j < hi; j++) { int wc = sh.wall[ord[j]]; cs.add(EngineChange.passable(xof(sh, wc), yof(sh, wc), zof(sh, wc))); }
                    SealEngine.BatchResult br = op(s, section, sh, "wall_randbatch_break", "wall_randbatch_break", "randbatch", cycle, b, cs.size(), false,
                            e, cs, "wall_randbatch_break/" + sh.name, "batchSize=" + rb + " batch " + (b + 1) + "/" + batches);
                    for (int j = lo; j < hi; j++) o.set(sh.wall[ord[j]], false);
                    if (br.addedA != cs.size()) s.fail("wall_randbatch_break addedA=" + br.addedA + " expected=" + cs.size() + " " + sh.name);
                }
                check(s, section, sh, "wall_randbatch_break", "restore_check", cycle, e, o, null, v, false, "random batch break restored");
            } else if (variant.equals("batch")) {
                List<EngineChange> all = new ArrayList<>(W);
                for (int wc : sh.wall) all.add(EngineChange.barrier(xof(sh, wc), yof(sh, wc), zof(sh, wc)));
                SealEngine.BatchResult bld = op(s, section, sh, "wall_batch_build", "wall_batch_build", "batch", cycle, 0, W, false, e, all,
                        "wall_batch_build/" + sh.name, "whole wall in one batch");
                for (int wc : sh.wall) o.set(wc, true);
                s.expect(bld.removedA == W && bld.splits >= 1 && bld.groupsAfter == sh.wallGroups, "wall_batch_build counters " + sh.name
                        + " removedA=" + bld.removedA + " splitEvents=" + bld.splits
                        + " groups=" + bld.groupsAfter + " expectedGroups=" + sh.wallGroups);
                check(s, section, sh, "wall_batch_build", "split_check", cycle, e, o, null, v, false, "whole wall batch");
                SealEngine.BatchResult od = op(s, section, sh, "door_open", "door_open", "batch", cycle, 0, 1, false, e,
                        List.of(EngineChange.passable(xof(sh, sh.door), yof(sh, sh.door), zof(sh, sh.door))), "door_open/" + sh.name, null);
                o.set(sh.door, false);
                s.expect(od.addedA == 1 && od.merges >= 1, "batch door_open counters " + sh.name + " addedA=" + od.addedA);
                check(s, section, sh, "door_open", "door_open_check", cycle, e, o, null, v, false, "batch door open");
                SealEngine.BatchResult cd = op(s, section, sh, "door_close", "door_close", "batch", cycle, 0, 1, false, e,
                        List.of(EngineChange.barrier(xof(sh, sh.door), yof(sh, sh.door), zof(sh, sh.door))), "door_close/" + sh.name, null);
                o.set(sh.door, true);
                s.expect(cd.removedA == 1 && cd.addedA == 0, "batch door_close counters " + sh.name + " removedA=" + cd.removedA);
                check(s, section, sh, "door_close", "door_close_check", cycle, e, o, null, v, false, "batch door close");
                List<EngineChange> back = new ArrayList<>(W);
                for (int wc : sh.wall) back.add(EngineChange.passable(xof(sh, wc), yof(sh, wc), zof(sh, wc)));
                SealEngine.BatchResult brk = op(s, section, sh, "wall_batch_break", "wall_batch_break", "batch", cycle, 0, W, false, e, back,
                        "wall_batch_break/" + sh.name, "whole wall removed in one batch");
                for (int wc : sh.wall) o.set(wc, false);
                s.expect(brk.addedA == W && brk.groupsAfter == sh.baseSizes.length && brk.aAfter == sh.a0,
                        "wall_batch_break counters " + sh.name + " addedA=" + brk.addedA + " groups=" + brk.groupsAfter);
                check(s, section, sh, "wall_batch_break", "restore_check", cycle, e, o, null, v, false, "batch cycle restored");
            } else if (variant.equals("rowsbreak")) {
                List<EngineChange> all = new ArrayList<>(W);
                for (int wc : sh.wall) all.add(EngineChange.barrier(xof(sh, wc), yof(sh, wc), zof(sh, wc)));
                SealEngine.BatchResult bld = op(s, section, sh, "wall_batch_build", "wall_batch_build", "batch", cycle, 0, W, false, e, all,
                        "wall_batch_build/" + sh.name, "whole wall in one batch (rowsbreak cycle)");
                for (int wc : sh.wall) o.set(wc, true);
                s.expect(bld.removedA == W && bld.splits >= 1 && bld.groupsAfter == sh.wallGroups,
                        "rowsbreak build counters " + sh.name + " splitEvents=" + bld.splits + " groups=" + bld.groupsAfter);
                check(s, section, sh, "wall_batch_build", "split_check", cycle, e, o, null, v, false, "rowsbreak build");
                for (int ri = 0; ri < rowCount; ri++) {
                    int[] row = sh.rows[ri];
                    List<EngineChange> cs = new ArrayList<>(row.length);
                    for (int wc : row) cs.add(EngineChange.passable(xof(sh, wc), yof(sh, wc), zof(sh, wc)));
                    SealEngine.BatchResult br = op(s, section, sh, "wall_rows_break", "wall_rows_break", "rows", cycle, ri, row.length, false,
                            e, cs, "wall_rows_break/" + sh.name, "row " + (ri + 1) + "/" + rowCount);
                    for (int wc : row) o.set(wc, false);
                    if (br.addedA != row.length) s.fail("wall_rows_break addedA=" + br.addedA + " row=" + row.length + " " + sh.name);
                }
                check(s, section, sh, "wall_rows_break", "restore_check", cycle, e, o, null, v, false, "row-by-row break restored");
            } else {
                throw new IllegalArgumentException("variant " + variant);
            }
        }
    }

    /** Per-block shell build from all-passable + per-block destroy (reverse order) for official shapes. */
    static void shellPerBlock(Sink s, String section, Shape sh, boolean buildOnly) throws IOException {
        int total = sh.barriers.length;
        BinaryStarMap empty = new BinaryStarMap(sh.sx, sh.sy, sh.sz);
        empty.resetAllPassable();
        SealEngine e = new SealEngine(empty);
        e.rebuildIndexFromMap();
        Oracle o = new Oracle(sh.sx, sh.sy, sh.sz, new boolean[sh.n]);
        int[] order = sh.barriers;
        long removed = 0, added = 0, floods = 0;
        int splits = 0;
        for (int k = 0; k < total; k++) {
            int c = order[k];
            int a0 = e.aCount();
            long t0 = System.nanoTime();
            SealEngine.BatchResult br = e.applyChanges(List.of(EngineChange.barrier(xof(sh, c), yof(sh, c), zof(sh, c))));
            long ns = System.nanoTime() - t0;
            o.set(c, true);
            s.step(section, sh.name, sh.label, "shell_perblock_build", "source_distance", 0, k, (k == total - 1) ? "closing" : pageEdgeTag(sh, c),
                    1, ns, a0, br, "shell_perblock_build/" + sh.name, null);
            removed += br.removedA; added += br.addedA; splits += br.splits; floods += br.floodRuns;
            int placed = k + 1;
            if (placed == total / 4 || placed == total / 2 || placed == 3 * total / 4 || placed == total) {
                check(s, section, sh, "shell_perblock_build", "checkpoint", 0, e, o, null, !sh.heavy, !sh.heavy && placed == total,
                        "placed=" + placed + "/" + total + " order=source_distance");
            }
        }
        s.expect(e.aCount() == sh.a0 && e.activeGroups() == sh.baseSizes.length,
                "shell_perblock_build final " + sh.name + " A=" + e.aCount() + " groups=" + e.activeGroups());
        System.out.println("  [shell] " + sh.name + " build steps=" + total + " removedA=" + removed + " addedA=" + added + " splits=" + splits + " floods=" + floods);
        if (buildOnly) return;
        long dAdded = 0, dFloods = 0, dFastHit = 0, dFastMiss = 0;
        int dSplits = 0;
        for (int k = total - 1; k >= 0; k--) {
            int c = order[k];
            int a0 = e.aCount();
            long t0 = System.nanoTime();
            SealEngine.BatchResult br = e.applyChanges(List.of(EngineChange.passable(xof(sh, c), yof(sh, c), zof(sh, c))));
            long ns = System.nanoTime() - t0;
            o.set(c, false);
            int removedCount = total - k;
            s.step(section, sh.name, sh.label, "shell_perblock_destroy", "reverse_source_distance", 0, removedCount - 1,
                    (k == 0) ? "closing" : pageEdgeTag(sh, c), 1, ns, a0, br, "shell_perblock_destroy/" + sh.name, null);
            dAdded += br.addedA; dSplits += br.splits; dFloods += br.floodRuns;
            dFastHit += optIntVal(br, "fastNegated"); dFastMiss += optIntVal(br, "fastNegationMisses");
            if (removedCount == total / 4 || removedCount == total / 2 || removedCount == 3 * total / 4 || removedCount == total) {
                check(s, section, sh, "shell_perblock_destroy", "checkpoint", 0, e, o, null, !sh.heavy, !sh.heavy && removedCount == total,
                        "removed=" + removedCount + "/" + total + " order=reverse_source_distance");
            }
        }
        s.expect(e.aCount() == 0 && e.activeGroups() == 0,
                "shell_perblock_destroy final " + sh.name + " A=" + e.aCount() + " groups=" + e.activeGroups());
        System.out.println("  [shell] " + sh.name + " destroy steps=" + total + " addedA=" + dAdded + " splits=" + dSplits + " floods=" + dFloods
                + " fastNegated=" + dFastHit + " misses=" + dFastMiss);
    }

    // ------------------------------------------------------------------
    // generic suite (official / synthetic / strategy A-B)
    // ------------------------------------------------------------------
    static void runSuite(Sink s, String section, Shape sh, boolean ab) throws IOException {
        SealEngine e = measureBaseline(s, section, sh, ab ? 2 : 3, true, !ab);
        Oracle o = new Oracle(sh);
        interiorShadow(s, section, sh, e, o, ab ? 2 : 3, false);
        int W = sh.wall.length;
        if (W > 0) {
            int ordCycles = ab ? 1 : clamp((150 + W - 1) / W, 1, 8);
            int rndCycles = ab ? 1 : clamp((120 + W - 1) / W, 1, 8);
            perBlockWall(s, section, sh, "ordered", ordCycles, !ab, ab);
            perBlockWall(s, section, sh, "random", rndCycles, false, ab);
            int rowsN = Math.max(1, sh.rows.length);
            int rowCycles = ab ? 2 : clamp((300 + rowsN - 1) / rowsN, 1, 8);
            int rb = W >= 512 ? 64 : Math.max(8, (int) Math.ceil(W / 8.0));
            int rbBatches = (W + rb - 1) / rb;
            int rbCycles = ab ? 1 : clamp((200 + rbBatches - 1) / rbBatches, 1, 8);
            int batchCycles = ab ? 2 : (sh.heavy ? 4 : (sh.a0 >= 200_000 ? 4 : 6));
            int rowsBreakCycles = ab ? 1 : clamp((150 + rowsN - 1) / rowsN, 1, 6);
            fastCycles(s, section, sh, "rows", rowCycles, rb, ab);
            fastCycles(s, section, sh, "randbatch", rbCycles, rb, ab);
            fastCycles(s, section, sh, "batch", batchCycles, rb, ab);
            fastCycles(s, section, sh, "rowsbreak", rowsBreakCycles, rb, ab);
        }
        if (!ab && sh.doShellPerBlock && !sh.heavy) {
            shellPerBlock(s, section, sh, sh.name.equals("shell128"));
        }
    }

    // ------------------------------------------------------------------
    // incremental rooms (32^3 box32, 64^3 shell64): from all-passable, per-block + batch 64
    // ------------------------------------------------------------------
    static void incrementalShape(Sink s, String section, Shape sh, long seed) throws IOException {
        int total = sh.barriers.length;
        int[] order = new int[total];
        for (int i = 0; i < total; i++) order[i] = i;
        shuffle(order, new Random(seed));
        // ---- per-block random build from all-passable ----
        BinaryStarMap m = new BinaryStarMap(sh.sx, sh.sy, sh.sz);
        m.resetAllPassable();
        SealEngine e = new SealEngine(m);
        e.rebuildIndexFromMap();
        Oracle o = new Oracle(sh.sx, sh.sy, sh.sz, new boolean[sh.n]);
        s.expect(e.aCount() == 0 && e.activeGroups() == 0, "incremental start A=" + e.aCount() + " " + sh.name);
        for (int k = 0; k < total; k++) {
            int c = sh.barriers[order[k]];
            int a0 = e.aCount();
            long t0 = System.nanoTime();
            SealEngine.BatchResult br = e.applyChanges(List.of(EngineChange.barrier(xof(sh, c), yof(sh, c), zof(sh, c))));
            long ns = System.nanoTime() - t0;
            o.set(c, true);
            s.step(section, sh.name, sh.label, "incr_perblock_build", "random", 0, k, pageEdgeTag(sh, c), 1, ns, a0, br,
                    "incr_perblock_build/" + sh.name, null);
            int placed = k + 1;
            if (placed == total / 4 || placed == total / 2 || placed == 3 * total / 4 || placed == total) {
                check(s, section, sh, "incr_perblock_build", "checkpoint", 0, e, o, null, true, placed == total,
                        "placed=" + placed + "/" + total + " random per-block build from all-passable");
            }
        }
        s.expect(e.aCount() == sh.a0 && e.activeGroups() == sh.baseSizes.length,
                "incremental final build " + sh.name + " A=" + e.aCount() + " groups=" + e.activeGroups());
        System.out.println("  [incr] " + sh.name + " per-block build done A=" + e.aCount());
        // shadow break/repair after incremental build
        if (sh.breakCell >= 0) {
            int b = sh.breakCell;
            SealEngine.BatchResult sb = op(s, section, sh, "incr_shadow_break", "shadow_break", "single", 0, 0, 1, false, e,
                    List.of(EngineChange.passable(xof(sh, b), yof(sh, b), zof(sh, b))), "incr_shadow_break/" + sh.name, "first flood after incremental build");
            o.set(b, false);
            s.expect(sb.removedA == sh.shadow.length && sb.splits == 0, "incr shadow break counters " + sh.name + " removedA=" + sb.removedA);
            check(s, section, sh, "incr_shadow_break", "break_check", 0, e, o, null, true, true, "post-incremental shadow break");
            SealEngine.BatchResult sr = op(s, section, sh, "incr_shadow_repair", "shadow_repair", "single", 0, 0, 1, false, e,
                    List.of(EngineChange.barrier(xof(sh, b), yof(sh, b), zof(sh, b))), "incr_shadow_repair/" + sh.name, "repair shadow column");
            o.set(b, true);
            s.expect(sr.addedA == sh.shadow.length && sr.groupsAfter == sh.baseSizes.length, "incr shadow repair counters " + sh.name);
            check(s, section, sh, "incr_shadow_repair", "repair_check", 0, e, o, null, true, false, "post-incremental shadow repair");
        }
        // ---- per-block random destroy (reverse build order) ----
        for (int k = total - 1; k >= 0; k--) {
            int c = sh.barriers[order[k]];
            int a0 = e.aCount();
            long t0 = System.nanoTime();
            SealEngine.BatchResult br = e.applyChanges(List.of(EngineChange.passable(xof(sh, c), yof(sh, c), zof(sh, c))));
            long ns = System.nanoTime() - t0;
            o.set(c, false);
            int removedCount = total - k;
            s.step(section, sh.name, sh.label, "incr_perblock_destroy", "reverse_random", 0, removedCount - 1, pageEdgeTag(sh, c), 1, ns, a0, br,
                    "incr_perblock_destroy/" + sh.name, null);
            if (removedCount == total / 4 || removedCount == total / 2 || removedCount == 3 * total / 4 || removedCount == total) {
                check(s, section, sh, "incr_perblock_destroy", "checkpoint", 0, e, o, null, true, removedCount == total,
                        "removed=" + removedCount + "/" + total + " reverse random per-block destroy");
            }
        }
        s.expect(e.aCount() == 0 && e.activeGroups() == 0, "incremental final destroy " + sh.name + " A=" + e.aCount());
        // ---- batched variant: 64-cell shuffled batches ----
        BinaryStarMap m2 = new BinaryStarMap(sh.sx, sh.sy, sh.sz);
        m2.resetAllPassable();
        SealEngine e2 = new SealEngine(m2);
        e2.rebuildIndexFromMap();
        Oracle o2 = new Oracle(sh.sx, sh.sy, sh.sz, new boolean[sh.n]);
        int[] order2 = new int[total];
        for (int i = 0; i < total; i++) order2[i] = i;
        shuffle(order2, new Random(seed + 1));
        int batchSize = 64;
        int batches = (total + batchSize - 1) / batchSize;
        for (int b = 0; b < batches; b++) {
            int lo = b * batchSize, hi = Math.min(total, lo + batchSize);
            List<EngineChange> cs = new ArrayList<>(hi - lo);
            for (int j = lo; j < hi; j++) { int c = sh.barriers[order2[j]]; cs.add(EngineChange.barrier(xof(sh, c), yof(sh, c), zof(sh, c))); }
            SealEngine.BatchResult br = op(s, section, sh, "incr_batch64_build", "incr_batch64_build", "randbatch64", 0, b, cs.size(), false,
                    e2, cs, "incr_batch64_build/" + sh.name, "batchSize=64 batch " + (b + 1) + "/" + batches);
            for (int j = lo; j < hi; j++) o2.set(sh.barriers[order2[j]], true);
            if (br.removedA != 0) s.fail("incr_batch64_build removedA=" + br.removedA + " " + sh.name + " batch=" + b);
        }
        check(s, section, sh, "incr_batch64_build", "final_check", 0, e2, o2, null, true, true, "batched incremental build final");
        s.expect(e2.aCount() == sh.a0 && e2.activeGroups() == sh.baseSizes.length,
                "incr batched build final " + sh.name + " A=" + e2.aCount() + " groups=" + e2.activeGroups());
        for (int b = 0; b < batches; b++) {
            int lo = b * batchSize, hi = Math.min(total, lo + batchSize);
            List<EngineChange> cs = new ArrayList<>(hi - lo);
            for (int j = lo; j < hi; j++) { int c = sh.barriers[order2[j]]; cs.add(EngineChange.passable(xof(sh, c), yof(sh, c), zof(sh, c))); }
            SealEngine.BatchResult br = op(s, section, sh, "incr_batch64_destroy", "incr_batch64_destroy", "randbatch64", 0, b, cs.size(), false,
                    e2, cs, "incr_batch64_destroy/" + sh.name, "batchSize=64 batch " + (b + 1) + "/" + batches);
            for (int j = lo; j < hi; j++) o2.set(sh.barriers[order2[j]], false);
            if (br.addedA != 0) s.fail("incr_batch64_destroy addedA=" + br.addedA + " " + sh.name + " batch=" + b);
        }
        check(s, section, sh, "incr_batch64_destroy", "final_check", 0, e2, o2, null, true, false, "batched incremental destroy final");
        s.expect(e2.aCount() == 0 && e2.activeGroups() == 0, "incr batched destroy final " + sh.name + " A=" + e2.aCount());
    }

    // ------------------------------------------------------------------
    // archive stress (archiveStressMap regression + per-block Room A)
    // ------------------------------------------------------------------
    static BinaryStarMap archiveStressMap() {
        BinaryStarMap map = new BinaryStarMap();
        map.resetAllPassable();
        for (int x = 0; x <= 19; x++)
            for (int y = 0; y <= 19; y++)
                for (int z = 0; z <= 19; z++)
                    if (x == 0 || x == 19 || y == 0 || y == 19 || z == 0 || z == 19) map.setBarrier(x, y, z, true);
        for (int y = 1; y <= 15; y++)
            for (int z = 1; z <= 15; z++) map.setBarrier(8, y, z, true);
        for (int x = 24; x <= 43; x++)
            for (int y = 24; y <= 43; y++)
                for (int z = 24; z <= 43; z++)
                    if (x == 24 || x == 43 || y == 24 || y == 43 || z == 24 || z == 43) map.setBarrier(x, y, z, true);
        int[] cs = {20, 22};
        for (int cx : cs)
            for (int cy : cs)
                for (int cz : cs) {
                    map.setBarrier(cx + 1, cy, cz, true);
                    map.setBarrier(cx - 1, cy, cz, true);
                    map.setBarrier(cx, cy + 1, cz, true);
                    map.setBarrier(cx, cy - 1, cz, true);
                    map.setBarrier(cx, cy, cz + 1, true);
                    map.setBarrier(cx, cy, cz - 1, true);
                }
        for (int x = 48; x <= 52; x++)
            for (int y = 48; y <= 52; y++)
                for (int z = 48; z <= 52; z++)
                    if (x == 48 || x == 52 || y == 48 || y == 52 || z == 48 || z == 52) map.setBarrier(x, y, z, true);
        return map;
    }

    static Shape archiveDummyShape() {
        // for check()/op() row metadata in the 1024^3 archive scenarios (not an actual geometry shape)
        Shape sh = new Shape();
        sh.name = "archive_stress"; sh.label = "archive_stress@1024^3(11groups)"; sh.official = false;
        sh.sx = 1024; sh.sy = 1024; sh.sz = 1024; sh.n = 0; sh.a0 = 11474;
        sh.base = new boolean[0]; sh.barriers = new int[0]; sh.aCells = new int[0]; sh.baseSizes = new int[]{1, 1, 1, 1, 1, 1, 1, 1, 27, 5607, 5832};
        return sh;
    }

    static void sectionArchive(Sink s) throws IOException {
        String sec = "archive";
        Shape sh = archiveDummyShape();
        int[] expBase = {1, 1, 1, 1, 1, 1, 1, 1, 27, 5607, 5832};
        int[] expMulti = {1, 1, 1, 1, 1, 1, 1, 1, 27, 5605, 5832};
        int[] expComplex = {1, 1, 1, 1, 1, 1, 1, 1, 27, 5606, 5832};
        int[] expMixed = {1, 1, 1, 1, 1, 1, 1, 1, 1, 26, 5598, 5826};
        List<EngineChange> multiCut = List.of(EngineChange.barrier(3, 3, 3), EngineChange.barrier(12, 3, 3));
        List<EngineChange> multiBack = List.of(EngineChange.passable(3, 3, 3), EngineChange.passable(12, 3, 3));
        List<EngineChange> mixed = new ArrayList<>();
        mixed.add(EngineChange.passable(0, 5, 5));
        mixed.add(EngineChange.barrier(12, 3, 3));
        mixed.add(EngineChange.barrier(17, 17, 17));
        mixed.add(EngineChange.passable(24, 30, 30));
        mixed.add(EngineChange.barrier(49, 49, 49));
        mixed.add(EngineChange.barrier(30, 30, 30));
        mixed.add(EngineChange.barrier(71, 70, 70));
        mixed.add(EngineChange.barrier(69, 70, 70));
        mixed.add(EngineChange.barrier(70, 71, 70));
        mixed.add(EngineChange.barrier(70, 69, 70));
        mixed.add(EngineChange.barrier(70, 70, 71));
        mixed.add(EngineChange.barrier(70, 70, 69));

        SealEngine keep = null;
        for (int rep = 0; rep < 3; rep++) {
            long t0 = System.nanoTime();
            BinaryStarMap map = archiveStressMap();
            long t1 = System.nanoTime();
            SealEngine e = new SealEngine(map);
            long t2 = System.nanoTime();
            e.rebuildIndexFromMap();
            long t3 = System.nanoTime();
            Map<String, String> mf = row("baseline", sec, "archive_stress", "archive_stress@1024^3", "map_fill", "map_fill");
            mf.put("rep", "" + rep); mf.put("warmup", rep == 0 ? "true" : "false"); mf.put("ns", "" + (t1 - t0)); mf.put("ms", ms(t1 - t0));
            s.writePerf(mf);
            Map<String, String> bb = row("baseline", sec, "archive_stress", "archive_stress@1024^3", "baseline_build", "baseline_build");
            bb.put("rep", "" + rep); bb.put("warmup", rep == 0 ? "true" : "false"); bb.put("ns", "" + (t3 - t2)); bb.put("ms", ms(t3 - t2));
            bb.put("aBefore", "0"); bb.put("aAfter", "" + e.aCount()); bb.put("groupsAfter", "" + e.activeGroups()); topo(bb, e);
            s.writePerf(bb);
            s.expect(e.aCount() == 11474 && e.activeGroups() == 11, "archive baseline A=" + e.aCount() + " groups=" + e.activeGroups());
            if (rep > 0) s.addSeries("baseline_build/archive_stress", "baseline", sec, "archive_stress", "archive_stress@1024^3", "baseline_build", "", t3 - t2, null, 0, e.aCount(), e.activeGroups(), null);
            if (rep == 0) {
                keep = e;
                check(s, sec, sh, "baseline", "baseline_check", 0, e, null, expBase, true, true, "verify + engine oracle on archiveStressMap");
                for (int i = 0; i < 3; i++) {
                    SealEngine.BatchResult im = op(s, sec, sh, "archive_multipage_cut", "multipage_a_minus_1", "batch", 0, i, 2, false, e, multiCut,
                            "archive_multipage_cut/archive_stress", "A-1 in both local comps of Room A MULTI page (3,3,3)+(12,3,3)");
                    s.expect(im.removedA == 2 && im.splits == 0 && im.groupsAfter == 11, "archive multipage cut counters removedA=" + im.removedA + " splits=" + im.splits);
                    if (i == 0) check(s, sec, sh, "archive_multipage_cut", "multipage_check", 0, e, null, expMulti, true, true, "multi-page A-1 state");
                    SealEngine.BatchResult ip = op(s, sec, sh, "archive_multipage_restore", "multipage_a_plus_1", "batch", 0, i, 2, false, e, multiBack,
                            "archive_multipage_restore/archive_stress", "restore both Room A cells");
                    s.expect(ip.addedA == 2 && ip.groupsAfter == 11, "archive multipage restore counters addedA=" + ip.addedA);
                    if (i == 0) check(s, sec, sh, "archive_multipage_restore", "multipage_restore_check", 0, e, null, expBase, true, false, "multi-page restore state");
                }
                for (int i = 0; i < 3; i++) {
                    SealEngine.BatchResult im = op(s, sec, sh, "archive_complex_cut", "complexpage_a_minus_1", "single", 0, i, 1, false, e,
                            List.of(EngineChange.barrier(17, 17, 17)), "archive_complex_cut/archive_stress", "A-1 in Room A inside COMPLEX page (1,1,1)");
                    s.expect(im.removedA == 1 && im.splits == 0 && im.groupsAfter == 11, "archive complex cut counters removedA=" + im.removedA);
                    if (i == 0) check(s, sec, sh, "archive_complex_cut", "complexpage_check", 0, e, null, expComplex, true, true, "complex-page A-1 state");
                    SealEngine.BatchResult ip = op(s, sec, sh, "archive_complex_restore", "complexpage_a_plus_1", "single", 0, i, 1, false, e,
                            List.of(EngineChange.passable(17, 17, 17)), "archive_complex_restore/archive_stress", "restore Room A cell in complex page");
                    s.expect(ip.addedA == 1 && ip.groupsAfter == 11, "archive complex restore counters addedA=" + ip.addedA);
                    if (i == 0) check(s, sec, sh, "archive_complex_restore", "complexpage_restore_check", 0, e, null, expBase, true, false, "complex-page restore");
                }
            } else if (rep == 1) {
                op(s, sec, sh, "archive_mixed", "mixed_batch_warmup", "batch", 0, 0, mixed.size(), true, e, mixed,
                        "archive_mixed/archive_stress", "warmup mixed batch");
                check(s, sec, sh, "archive_mixed", "mixed_batch_warmup_check", 0, e, null, expMixed, true, false, "mixed batch warmup");
            } else {
                SealEngine.BatchResult m = op(s, sec, sh, "archive_mixed", "mixed_batch", "batch", 0, 0, mixed.size(), false, e, mixed,
                        "archive_mixed/archive_stress", "mixed batch: shell holes + barrier placements + new 1-cell sealed room");
                s.expect(m.removedA == 16 && m.addedA == 1 && m.splits == 0 && m.groupsAfter == 12,
                        "archive mixed counters removedA=" + m.removedA + " addedA=" + m.addedA + " splits=" + m.splits + " groups=" + m.groupsAfter);
                check(s, sec, sh, "archive_mixed", "mixed_batch_check", 0, e, null, expMixed, true, true, "mixed batch final");
            }
        }
        keep = null;
        // per-block Room A (64^3 equivalent of archiveStressMap Room A) via the generic suite (no wall)
        Shape roomA = archiveRoomAShape();
        runSuite(s, sec, roomA, false);
    }

    // ------------------------------------------------------------------
    // stress: repeated high-cost ops + long-run random edits
    // ------------------------------------------------------------------
    static void stressShell(Sink s, Shape sh, int doorCycles, int wallCycles) throws IOException {
        String sec = "stress";
        SealEngine e = baselineEngine(sh);
        Oracle o = new Oracle(sh);
        int W = sh.wall.length;
        // build full wall in one batch
        List<EngineChange> all = new ArrayList<>(W);
        for (int wc : sh.wall) all.add(EngineChange.barrier(xof(sh, wc), yof(sh, wc), zof(sh, wc)));
        SealEngine.BatchResult b0 = op(s, sec, sh, "stress_wall_build", "wall_batch_build", "batch", 0, 0, W, false, e, all,
                "stress_" + sh.name + "_wall_build", "stress start: whole wall in one batch");
        for (int wc : sh.wall) o.set(wc, true);
        s.expect(b0.removedA == W && b0.splits == sh.splitCount, "stress wall build counters " + sh.name + " splits=" + b0.splits + " expected=" + sh.splitCount);
        check(s, sec, sh, "stress_wall_build", "split_check", 0, e, o, null, !sh.heavy, false, "stress start split state");
        // repeated door open/close on the split state
        int doorCheckEvery = Math.max(1, doorCycles / 5);
        for (int i = 0; i < doorCycles; i++) {
            SealEngine.BatchResult od = op(s, sec, sh, "stress_door_open", "door_open", "single", i, i, 1, false, e,
                    List.of(EngineChange.passable(xof(sh, sh.door), yof(sh, sh.door), zof(sh, sh.door))),
                    "stress_" + sh.name + "_door_open", "door open cycle " + (i + 1) + "/" + doorCycles);
            o.set(sh.door, false);
            s.expect(od.addedA == 1 && od.merges >= 1, "stress door open counters " + sh.name + " cycle=" + i + " addedA=" + od.addedA);
            SealEngine.BatchResult cd = op(s, sec, sh, "stress_door_close", "door_close", "single", i, i, 1, false, e,
                    List.of(EngineChange.barrier(xof(sh, sh.door), yof(sh, sh.door), zof(sh, sh.door))),
                    "stress_" + sh.name + "_door_close", "door close cycle " + (i + 1) + "/" + doorCycles);
            o.set(sh.door, true);
            s.expect(cd.removedA == 1 && cd.addedA == 0, "stress door close counters " + sh.name + " cycle=" + i + " removedA=" + cd.removedA);
            if ((i + 1) % doorCheckEvery == 0 || i == doorCycles - 1 || i == 0) {
                check(s, sec, sh, "stress_door_close", "cycle_check", i, e, o, null,
                        i == 0 || i == doorCycles - 1, false, "after door cycle " + (i + 1) + "/" + doorCycles);
            }
        }
        // restore whole wall
        List<EngineChange> back = new ArrayList<>(W);
        for (int wc : sh.wall) back.add(EngineChange.passable(xof(sh, wc), yof(sh, wc), zof(sh, wc)));
        SealEngine.BatchResult r0 = op(s, sec, sh, "stress_wall_restore", "wall_batch_break", "batch", 0, 0, W, false, e, back,
                "stress_" + sh.name + "_wall_restore", "restore whole wall after door cycles");
        for (int wc : sh.wall) o.set(wc, false);
        s.expect(r0.addedA == W && r0.groupsAfter == sh.baseSizes.length && r0.aAfter == sh.a0, "stress wall restore counters " + sh.name);
        check(s, sec, sh, "stress_wall_restore", "restore_check", 0, e, o, null, true, false, "restored after door cycles");
        // repeated wall build / restore
        for (int i = 0; i < wallCycles; i++) {
            SealEngine.BatchResult b = op(s, sec, sh, "stress_wall_build", "wall_batch_build", "batch", i + 1, 0, W, false, e, all,
                    "stress_" + sh.name + "_wall_build", "wall build cycle " + (i + 1) + "/" + wallCycles);
            for (int wc : sh.wall) o.set(wc, true);
            s.expect(b.removedA == W && b.splits == sh.splitCount, "stress wall build counters " + sh.name + " wallCycle=" + i + " splits=" + b.splits + " expected=" + sh.splitCount);
            if (i == wallCycles - 1) check(s, sec, sh, "stress_wall_build", "split_check", i + 1, e, o, null, !sh.heavy, false, "wall build cycle " + (i + 1));
            SealEngine.BatchResult r = op(s, sec, sh, "stress_wall_restore", "wall_batch_break", "batch", i + 1, 0, W, false, e, back,
                    "stress_" + sh.name + "_wall_restore", "wall restore cycle " + (i + 1) + "/" + wallCycles);
            for (int wc : sh.wall) o.set(wc, false);
            s.expect(r.addedA == W && r.groupsAfter == sh.baseSizes.length, "stress wall restore counters " + sh.name + " wallCycle=" + i);
            check(s, sec, sh, "stress_wall_restore", "restore_check", i + 1, e, o, null, i == 0 || i == wallCycles - 1, false, "wall restore cycle " + (i + 1));
        }
    }

    static void stressCut(Sink s, Shape sh, int cycles, int checkEvery) throws IOException {
        String sec = "stress";
        SealEngine e = baselineEngine(sh);
        Oracle o = new Oracle(sh);
        int W = sh.wall.length;
        List<EngineChange> cut = new ArrayList<>(W);
        for (int wc : sh.wall) cut.add(EngineChange.barrier(xof(sh, wc), yof(sh, wc), zof(sh, wc)));
        List<EngineChange> back = new ArrayList<>(W);
        for (int wc : sh.wall) back.add(EngineChange.passable(xof(sh, wc), yof(sh, wc), zof(sh, wc)));
        for (int i = 0; i < cycles; i++) {
            SealEngine.BatchResult b = op(s, sec, sh, "stress_cut_batch", "cut_batch", "batch", i, 0, W, false, e, cut,
                    "stress_" + sh.name + "_cut", "cut " + W + " cells in one batch, cycle " + (i + 1) + "/" + cycles);
            for (int wc : sh.wall) o.set(wc, true);
            s.expect(b.removedA == W && b.splits == sh.splitCount, "stress cut counters " + sh.name + " cycle=" + i
                    + " removedA=" + b.removedA + " splits=" + b.splits + " expectedSplits=" + sh.splitCount);
            if ((i + 1) % checkEvery == 0 || i == 0 || i == cycles - 1) {
                check(s, sec, sh, "stress_cut_batch", "split_check", i, e, o, null, i == 0 || i == cycles - 1, false, "cut cycle " + (i + 1));
            }
            SealEngine.BatchResult r = op(s, sec, sh, "stress_restore_batch", "restore_batch", "batch", i, 0, W, false, e, back,
                    "stress_" + sh.name + "_restore", "restore " + W + " cells in one batch, cycle " + (i + 1) + "/" + cycles);
            for (int wc : sh.wall) o.set(wc, false);
            s.expect(r.addedA == W && r.groupsAfter == sh.baseSizes.length && r.aAfter == sh.a0,
                    "stress restore counters " + sh.name + " cycle=" + i + " addedA=" + r.addedA + " groups=" + r.groupsAfter);
            if ((i + 1) % checkEvery == 0 || i == 0 || i == cycles - 1) {
                check(s, sec, sh, "stress_restore_batch", "restore_check", i, e, o, null, i == 0 || i == cycles - 1, false, "restore cycle " + (i + 1));
            }
        }
    }

    static void stressThinwall(Sink s, Shape sh, int cycles) throws IOException {
        String sec = "stress";
        SealEngine e = baselineEngine(sh);
        Oracle o = new Oracle(sh);
        int[] cells = new int[5];
        int[] xs = {10, 14, 18, 22, 26};
        for (int i = 0; i < 5; i++) cells[i] = (xs[i] * 64 + xs[i]) * 64 + xs[i];
        List<EngineChange> cut = new ArrayList<>();
        List<EngineChange> back = new ArrayList<>();
        for (int c : cells) { cut.add(EngineChange.barrier(xof(sh, c), yof(sh, c), zof(sh, c))); back.add(EngineChange.passable(xof(sh, c), yof(sh, c), zof(sh, c))); }
        for (int i = 0; i < cycles; i++) {
            SealEngine.BatchResult b = op(s, sec, sh, "stress_five_rooms_cut", "five_rooms_a_minus_5", "batch", i, 0, 5, false, e, cut,
                    "stress_thinwall_5room_cut", "5 rooms x 1 cell A-1, cycle " + (i + 1) + "/" + cycles);
            for (int c : cells) o.set(c, true);
            s.expect(b.removedA == 5 && b.splits == 0 && b.groupsAfter == 512, "thinwall cut counters cycle=" + i + " removedA=" + b.removedA);
            if (i == 0 || (i + 1) % 20 == 0 || i == cycles - 1) check(s, sec, sh, "stress_five_rooms_cut", "cycle_check", i, e, o, null, i == 0 || i == cycles - 1, false, "5-room cut cycle " + (i + 1));
            SealEngine.BatchResult r = op(s, sec, sh, "stress_five_rooms_restore", "five_rooms_a_plus_5", "batch", i, 0, 5, false, e, back,
                    "stress_thinwall_5room_restore", "5 rooms restore, cycle " + (i + 1) + "/" + cycles);
            for (int c : cells) o.set(c, false);
            s.expect(r.addedA == 5 && r.groupsAfter == 512, "thinwall restore counters cycle=" + i + " addedA=" + r.addedA);
            if (i == 0 || (i + 1) % 20 == 0 || i == cycles - 1) check(s, sec, sh, "stress_five_rooms_restore", "cycle_check", i, e, o, null, i == 0 || i == cycles - 1, false, "5-room restore cycle " + (i + 1));
        }
    }

    static void longRun(Sink s, Shape sh, int ops, long seed) throws IOException {
        String sec = "stress";
        SealEngine e = baselineEngine(sh);
        Oracle o = new Oracle(sh);
        boolean[] isA = new boolean[sh.aCells.length];
        Arrays.fill(isA, true);
        Random rnd = new Random(seed);
        int expectedA = sh.a0;
        int checkEvery = 100;
        for (int i = 0; i < ops; i++) {
            int pick = rnd.nextInt(sh.aCells.length);
            int c = sh.aCells[pick];
            boolean putting = isA[pick];
            isA[pick] = !putting;
            if (putting) {
                expectedA--;
                SealEngine.BatchResult br = op(s, sec, sh, "longrun_put", "random_a_minus_1", "single", i, i, 1, false, e,
                        List.of(EngineChange.barrier(xof(sh, c), yof(sh, c), zof(sh, c))), "longrun_ops/" + sh.name,
                        i + ": interior A-1 at (" + xof(sh, c) + "," + yof(sh, c) + "," + zof(sh, c) + ")");
                o.set(c, true);
                s.expect(br.removedA == 1 && br.splits == 0, "longrun put counters " + sh.name + " op=" + i + " removedA=" + br.removedA + " splits=" + br.splits);
            } else {
                expectedA++;
                SealEngine.BatchResult br = op(s, sec, sh, "longrun_remove", "random_a_plus_1", "single", i, i, 1, false, e,
                        List.of(EngineChange.passable(xof(sh, c), yof(sh, c), zof(sh, c))), "longrun_ops/" + sh.name,
                        i + ": restore A at (" + xof(sh, c) + "," + yof(sh, c) + "," + zof(sh, c) + ")");
                o.set(c, false);
                s.expect(br.addedA == 1 && br.groupsAfter == sh.baseSizes.length, "longrun remove counters " + sh.name + " op=" + i + " addedA=" + br.addedA);
            }
            if (e.aCount() != expectedA) {
                s.fail("longrun A mismatch " + sh.name + " op=" + i + " engine=" + e.aCount() + " expected=" + expectedA);
                break;
            }
            if ((i + 1) % checkEvery == 0 || i == ops - 1) {
                boolean eo = !sh.heavy && (i + 1) % 250 == 0;
                check(s, sec, sh, "longrun_put", "checkpoint", i, e, o, null, true, eo, "after " + (i + 1) + " random edits; expectedA=" + expectedA);
            }
        }
        System.out.println("  [longrun] " + sh.name + " ops=" + ops + " A=" + e.aCount() + " groups=" + e.activeGroups());
    }

    // ------------------------------------------------------------------
    // Round-2 addendum: new shapes (spheres, torus rings, square rings, grape clusters)
    // ------------------------------------------------------------------
    interface DesignPred {
        boolean test(int x, int y, int z);
    }

    static void finalizeShape(Shape sh) {
        Oracle o = new Oracle(sh);
        sh.baseSizes = sorted(o.evalSizes());
        for (int c : sh.wall) o.set(c, true);
        sh.wallGroups = o.evalSizes().length;
        sh.splitCount = sh.wallGroups - sh.baseSizes.length;
        sh.wallSplits = sh.splitCount > 0;
        if (sh.a0 != sum(sh.baseSizes)) throw new IllegalStateException("oracle baseline mismatch " + sh.name);
    }

    /** Generic official-style open-world shape: interior predicate on design coords 0..D-1, region = bbox+1, PAD=2, round16. */
    static Shape predShape(String name, String label, int D, DesignPred interior, DesignPred wall,
                           int[] doorD, int[] breakD, int[] breakDir, int[] innerD, int rowAxis, boolean doShell) {
        int minX = Integer.MAX_VALUE, minY = Integer.MAX_VALUE, minZ = Integer.MAX_VALUE;
        int maxX = Integer.MIN_VALUE, maxY = Integer.MIN_VALUE, maxZ = Integer.MIN_VALUE;
        for (int x = 0; x < D; x++) for (int y = 0; y < D; y++) for (int z = 0; z < D; z++) {
            if (interior.test(x, y, z)) {
                if (x < minX) minX = x; if (y < minY) minY = y; if (z < minZ) minZ = z;
                if (x > maxX) maxX = x; if (y > maxY) maxY = y; if (z > maxZ) maxZ = z;
            }
        }
        if (minX == Integer.MAX_VALUE) throw new IllegalStateException(name + ": empty interior");
        int dMinX = minX - 1, dMinY = minY - 1, dMinZ = minZ - 1;
        int rw = (maxX - minX + 1) + 2, rh = (maxY - minY + 1) + 2, rd = (maxZ - minZ + 1) + 2;
        int sx = roundUp16(rw + 2 * PAD), sy = roundUp16(rh + 2 * PAD), sz = roundUp16(rd + 2 * PAD);
        int ox = PAD - dMinX, oy = PAD - dMinY, oz = PAD - dMinZ;
        int n = sx * sy * sz;
        Shape sh = new Shape();
        sh.name = name; sh.label = label; sh.official = false;
        sh.sx = sx; sh.sy = sy; sh.sz = sz; sh.n = n;
        boolean[] inter = new boolean[n];
        for (int x = 0; x < D; x++) for (int y = 0; y < D; y++) for (int z = 0; z < D; z++) {
            if (interior.test(x, y, z)) inter[((y + oy) * sz + (z + oz)) * sx + (x + ox)] = true;
        }
        boolean[] skin = new boolean[n];
        for (int i = 0; i < n; i++) {
            if (!inter[i]) continue;
            int x = i % sx, z = (i / sx) % sz, y = (i / sx) / sz;
            for (int d = 0; d < 6; d++) {
                int nx = x + DX[d], ny = y + DY[d], nz = z + DZ[d];
                if ((nx | ny | nz) < 0 || nx >= sx || ny >= sy || nz >= sz) continue;
                int ni = (ny * sz + nz) * sx + nx;
                if (!inter[ni]) skin[ni] = true;
            }
        }
        int ac = 0, bc = 0;
        for (int i = 0; i < n; i++) {
            if (inter[i]) ac++;
            if (skin[i]) bc++;
        }
        sh.a0 = ac;
        sh.base = new boolean[n];
        sh.aCells = new int[ac];
        sh.barriers = new int[bc];
        int ai = 0, bi = 0;
        for (int i = 0; i < n; i++) {
            if (inter[i]) { sh.aCells[ai++] = i; sh.base[i] = false; }
            if (skin[i]) { sh.base[i] = true; sh.barriers[bi++] = i; }
        }
        List<Integer> wallList = new ArrayList<>();
        for (int x = 0; x < D; x++) for (int y = 0; y < D; y++) for (int z = 0; z < D; z++) {
            if (interior.test(x, y, z) && wall.test(x, y, z)) wallList.add(((y + oy) * sz + (z + oz)) * sx + (x + ox));
        }
        sh.wall = wallList.stream().mapToInt(Integer::intValue).toArray();
        sh.rows = rowsByAxis(sh.wall, sx, sy, sz, rowAxis);
        sh.door = ((doorD[1] + oy) * sz + (doorD[2] + oz)) * sx + (doorD[0] + ox);
        sh.breakCell = ((breakD[1] + oy) * sz + (breakD[2] + oz)) * sx + (breakD[0] + ox);
        if (!sh.base[sh.breakCell]) throw new IllegalStateException(name + ": break cell not skin");
        List<Integer> shadow = new ArrayList<>();
        int bx = breakD[0] + breakDir[0], by = breakD[1] + breakDir[1], bz = breakD[2] + breakDir[2];
        while (bx >= 0 && bx < D && by >= 0 && by < D && bz >= 0 && bz < D && interior.test(bx, by, bz)) {
            shadow.add(((by + oy) * sz + (bz + oz)) * sx + (bx + ox));
            bx += breakDir[0]; by += breakDir[1]; bz += breakDir[2];
        }
        sh.shadow = shadow.stream().mapToInt(Integer::intValue).toArray();
        sh.interiorCell = ((innerD[1] + oy) * sz + (innerD[2] + oz)) * sx + (innerD[0] + ox);
        sh.heavy = sh.a0 >= 3_000_000;
        sh.allBarrierBase = false;
        sh.doShellPerBlock = doShell;
        finalizeShape(sh);
        return sh;
    }

    static Shape sphereShape(int D) {
        final long r2 = (long) (D - 2) * (D - 2);
        DesignPred inter = (x, y, z) -> {
            long a = 2L * x - (D - 1), b = 2L * y - (D - 1), c = 2L * z - (D - 1);
            return a * a + b * b + c * c <= r2;
        };
        int half = D / 2;
        DesignPred wall = (x, y, z) -> inter.test(x, y, z) && x == half;
        return predShape("sphere" + D, "sphere" + D + "@outerD" + D, D, inter, wall,
                new int[]{half, half, half}, new int[]{0, half, half}, new int[]{1, 0, 0}, new int[]{half, half, half},
                1, D <= 32);
    }

    static Shape torusShape(int D, int r) {
        final int half = D / 2;
        final int Rm = half - r - 1;
        final double c = (D - 1) / 2.0;
        final int r2 = r * r;
        DesignPred inter = (x, y, z) -> {
            double dx = x - c, dz = z - c, dy = y - c;
            double rad = Math.sqrt(dx * dx + dz * dz);
            double d = rad - Rm;
            return d * d + dy * dy <= r2 + 1e-9;
        };
        final int cutP = (int) Math.floor(c + Rm), cutM = (int) Math.ceil(c - Rm);
        DesignPred wall = (x, y, z) -> inter.test(x, y, z) && (x == cutP || x == cutM);
        return predShape("torus_" + D + "_r" + r, "torus_D" + D + "_r" + r + "@outerD" + D, D, inter, wall,
                new int[]{cutP, half, half}, new int[]{D - 1, half, half}, new int[]{-1, 0, 0}, new int[]{cutP, half, half},
                1, D <= 32);
    }

    static Shape squareRingShape(int D, int r) {
        final int half = D / 2;
        final int h = half - r - 1;
        final double c = (D - 1) / 2.0;
        final int r2 = r * r;
        DesignPred inter = (x, y, z) -> {
            double dx = Math.abs(x - c), dz = Math.abs(z - c), dy = y - c;
            double d;
            if (dx <= h && dz <= h) d = Math.min(h - dx, h - dz);
            else {
                double ex = Math.max(dx - h, 0), ez = Math.max(dz - h, 0);
                d = Math.sqrt(ex * ex + ez * ez);
            }
            return d * d + dy * dy <= r2 + 1e-9;
        };
        final int cutZ = (int) Math.floor(c);
        final int doorX = half + h - 1;
        DesignPred wall = (x, y, z) -> inter.test(x, y, z) && z == cutZ;
        return predShape("sqring_" + D + "_r" + r, "sqring_D" + D + "_r" + r + "@outerD" + D, D, inter, wall,
                new int[]{doorX, half, cutZ}, new int[]{doorX, half, D - 1}, new int[]{0, 0, -1}, new int[]{doorX, half, cutZ},
                1, D <= 32);
    }

    static List<Shape> buildNewShapes() {
        List<Shape> out = new ArrayList<>();
        for (int D : new int[]{16, 32, 64, 128, 200}) out.add(sphereShape(D));
        // representative buildable (D, r) matrix covering r = 2,4,8,16,32 with 2r < D and a non-empty central hole
        int[][] combos = {
                {16, 2},
                {32, 2}, {32, 4},
                {64, 2}, {64, 4}, {64, 8},
                {128, 4}, {128, 8}, {128, 16},
                {200, 8}, {200, 16}, {200, 32},
        };
        for (int[] c : combos) out.add(torusShape(c[0], c[1]));
        for (int[] c : combos) out.add(squareRingShape(c[0], c[1]));
        return out;
    }

    // ---------------- grape clusters (all-BARRIER world; carved union of balls + narrow neck cylinders) ----------------
    static final class Grape {
        final String name, label;
        final int dim;
        final int bx0, by0, bz0, bw, bh, bd;
        final boolean[] carved; // over bbox (local idx = (ly*bd + lz)*bw + lx)
        final int[] cells;       // domain idx = (y*dim + z)*dim + x
        final int a0;

        Grape(String name, String label, int dim, int bx0, int by0, int bz0, int bw, int bh, int bd,
              boolean[] carved, int[] cells, int a0) {
            this.name = name; this.label = label; this.dim = dim;
            this.bx0 = bx0; this.by0 = by0; this.bz0 = bz0; this.bw = bw; this.bh = bh; this.bd = bd;
            this.carved = carved; this.cells = cells; this.a0 = a0;
        }

        int local(int x, int y, int z) { return ((y - by0) * bd + (z - bz0)) * bw + (x - bx0); }
        boolean isCarved(int idx) {
            int x = idx % dim, z = (idx / dim) % dim, y = (idx / dim) / dim;
            return carved[local(x, y, z)];
        }
        int count(boolean[] cut) {
            int c = 0;
            for (int i = 0; i < carved.length; i++) if (carved[i] && (cut == null || !cut[i])) c++;
            return c;
        }
        int[] evalSizes(boolean[] cut) {
            boolean[] seen = new boolean[carved.length];
            int[] q = new int[carved.length];
            int[] sizes = new int[16];
            int sc = 0;
            for (int s = 0; s < carved.length; s++) {
                if (!carved[s] || seen[s] || (cut != null && cut[s])) continue;
                int head = 0, tail = 0;
                q[tail++] = s; seen[s] = true;
                while (head < tail) {
                    int i = q[head++];
                    int lx = i % bw, lz = (i / bw) % bd, ly = (i / bw) / bd;
                    if (lx > 0) { int j = i - 1; if (carved[j] && !seen[j] && (cut == null || !cut[j])) { seen[j] = true; q[tail++] = j; } }
                    if (lx < bw - 1) { int j = i + 1; if (carved[j] && !seen[j] && (cut == null || !cut[j])) { seen[j] = true; q[tail++] = j; } }
                    if (lz > 0) { int j = i - bw; if (carved[j] && !seen[j] && (cut == null || !cut[j])) { seen[j] = true; q[tail++] = j; } }
                    if (lz < bd - 1) { int j = i + bw; if (carved[j] && !seen[j] && (cut == null || !cut[j])) { seen[j] = true; q[tail++] = j; } }
                    if (ly > 0) { int j = i - bw * bd; if (carved[j] && !seen[j] && (cut == null || !cut[j])) { seen[j] = true; q[tail++] = j; } }
                    if (ly < bh - 1) { int j = i + bw * bd; if (carved[j] && !seen[j] && (cut == null || !cut[j])) { seen[j] = true; q[tail++] = j; } }
                }
                if (sc == sizes.length) sizes = Arrays.copyOf(sizes, sizes.length * 2);
                sizes[sc++] = tail;
            }
            return Arrays.copyOf(sizes, sc);
        }
        BinaryStarMap allBarrierMap() {
            BinaryStarMap m = new BinaryStarMap(dim, dim, dim);
            m.resetAllBarrier();
            for (int idx : cells) m.setBarrier(idx % dim, (idx / dim) / dim, (idx / dim) % dim, false);
            return m;
        }
        boolean[] newCut() { return new boolean[carved.length]; }
    }

    static final class GrapeDef {
        final int dim, ballR;
        final int[] sacX, sacY, sacZ;
        final int[][] ballOff; // per sac: flat offsets x,y,z
        GrapeDef(int dim, int ballR, int[] sacX, int[] sacY, int[] sacZ, int[][] ballOff) {
            this.dim = dim; this.ballR = ballR; this.sacX = sacX; this.sacY = sacY; this.sacZ = sacZ; this.ballOff = ballOff;
        }
    }

    static Grape buildGrape(String name, String label, GrapeDef def, int chainLen) {
        // compute bbox from all balls/necks (+1 margin)
        int minX = Integer.MAX_VALUE, minY = Integer.MAX_VALUE, minZ = Integer.MAX_VALUE;
        int maxX = Integer.MIN_VALUE, maxY = Integer.MIN_VALUE, maxZ = Integer.MIN_VALUE;
        int r = def.ballR, nSacs = def.sacX.length;
        for (int s = 0; s < nSacs; s++) {
            int[] off = def.ballOff[s % def.ballOff.length];
            for (int j = 0; j < off.length; j += 3) {
                int cx = def.sacX[s] + off[j], cy = def.sacY[s] + off[j + 1], cz = def.sacZ[s] + off[j + 2];
                minX = Math.min(minX, cx - r - 1); maxX = Math.max(maxX, cx + r + 1);
                minY = Math.min(minY, cy - r - 1); maxY = Math.max(maxY, cy + r + 1);
                minZ = Math.min(minZ, cz - r - 1); maxZ = Math.max(maxZ, cz + r + 1);
            }
        }
        // clamp to domain
        minX = Math.max(0, minX); minY = Math.max(0, minY); minZ = Math.max(0, minZ);
        maxX = Math.min(def.dim - 1, maxX); maxY = Math.min(def.dim - 1, maxY); maxZ = Math.min(def.dim - 1, maxZ);
        int bw = maxX - minX + 1, bh = maxY - minY + 1, bd = maxZ - minZ + 1;
        boolean[] carved = new boolean[bw * bh * bd];
        int r2 = r * r;
        for (int s = 0; s < nSacs; s++) {
            int[] off = def.ballOff[s % def.ballOff.length];
            for (int j = 0; j < off.length; j += 3) {
                int cx = def.sacX[s] + off[j], cy = def.sacY[s] + off[j + 1], cz = def.sacZ[s] + off[j + 2];
                for (int z = Math.max(minZ, cz - r); z <= Math.min(maxZ, cz + r); z++)
                    for (int y = Math.max(minY, cy - r); y <= Math.min(maxY, cy + r); y++)
                        for (int x = Math.max(minX, cx - r); x <= Math.min(maxX, cx + r); x++) {
                            int dx = x - cx, dy = y - cy, dz = z - cz;
                            if (dx * dx + dy * dy + dz * dz <= r2) carved[((y - minY) * bd + (z - minZ)) * bw + (x - minX)] = true;
                        }
            }
        }
        // necks: cylinder radius 3 along x between consecutive sacs in each chain (chainLen sacs per chain)
        for (int s = 0; s + 1 < nSacs; s++) {
            if ((s % chainLen) == chainLen - 1) continue; // end of chain: no neck to next chain
            int x1 = def.sacX[s], x2 = def.sacX[s + 1], cy = def.sacY[s], cz = def.sacZ[s];
            for (int x = Math.min(x1, x2); x <= Math.max(x1, x2); x++)
                for (int y = cy - 3; y <= cy + 3; y++)
                    for (int z = cz - 3; z <= cz + 3; z++) {
                        int dy = y - cy, dz = z - cz;
                        if (dy * dy + dz * dz <= 9) carved[((y - minY) * bd + (z - minZ)) * bw + (x - minX)] = true;
                    }
        }
        int count = 0;
        for (boolean b : carved) if (b) count++;
        int[] cells = new int[count];
        int ci = 0;
        for (int ly = 0; ly < bh; ly++) for (int lz = 0; lz < bd; lz++) for (int lx = 0; lx < bw; lx++) {
            if (carved[(ly * bd + lz) * bw + lx]) {
                int x = minX + lx, y = minY + ly, z = minZ + lz;
                cells[ci++] = (y * def.dim + z) * def.dim + x;
            }
        }
        return new Grape(name, label, def.dim, minX, minY, minZ, bw, bh, bd, carved, cells, count);
    }

    static GrapeDef grapeMediumDef() {
        int[] sx = new int[8], sy = new int[8], sz = new int[8];
        for (int i = 0; i < 8; i++) { sx[i] = 64 + 48 * i; sy[i] = 256; sz[i] = 256; }
        int[] off = new int[8 * 3];
        int k = 0;
        for (int dx : new int[]{-7, 7}) for (int dy : new int[]{-7, 7}) for (int dz : new int[]{-7, 7}) {
            off[k++] = dx; off[k++] = dy; off[k++] = dz;
        }
        return new GrapeDef(512, 12, sx, sy, sz, new int[][]{off});
    }

    static GrapeDef grapeLargeDef() {
        int[] sx = new int[18], sy = new int[18], sz = new int[18];
        for (int g = 0; g < 6; g++) for (int j = 0; j < 3; j++) {
            int i = g * 3 + j;
            sx[i] = 180 + 60 * j; sy[i] = 384; sz[i] = 200 + 70 * g;
        }
        int[] off = new int[12 * 3];
        int k = 0;
        for (int dx : new int[]{-8, 0, 8}) for (int dy : new int[]{-5, 5}) for (int dz : new int[]{-5, 5}) {
            off[k++] = dx; off[k++] = dy; off[k++] = dz;
        }
        return new GrapeDef(768, 10, sx, sy, sz, new int[][]{off});
    }

    static int[] grapeCutCells(Grape g, GrapeDef def, int chainLen, int chain, int sacA, int sacB) {
        // wall = A cells of the neck cylinder at the midpoint plane between sacA and sacB of the given chain
        int a = chain * chainLen + sacA, b = chain * chainLen + sacB;
        int xMid = (def.sacX[a] + def.sacX[b]) / 2, cy = def.sacY[a], cz = def.sacZ[a];
        List<Integer> out = new ArrayList<>();
        for (int y = cy - 3; y <= cy + 3; y++) for (int z = cz - 3; z <= cz + 3; z++) {
            int dy = y - cy, dz = z - cz;
            if (dy * dy + dz * dz > 9) continue;
            int idx = (y * g.dim + z) * g.dim + xMid;
            if (g.isCarved(idx)) out.add(idx);
        }
        return out.stream().mapToInt(Integer::intValue).toArray();
    }

    static void checkGrape(Sink s, String section, Shape meta, String phase, String opName, int cycle, SealEngine e, Grape g,
                           boolean[] cut, boolean verify, String notes) throws IOException {
        int[] os = sorted(g.evalSizes(cut));
        int oa = sum(os);
        long vms = 0;
        SealEngine.Verification v = null;
        if (verify) {
            long t0 = System.nanoTime();
            v = e.verify();
            vms = System.nanoTime() - t0;
        }
        int[] got = groupSizes(e);
        boolean ok = Arrays.equals(sorted(got), os) && e.aCount() == oa;
        Map<String, String> r = row("check", section, g.name, g.label, phase, opName);
        r.put("cycle", "" + cycle); r.put("rep", "0"); r.put("warmup", "false");
        r.put("verifyOk", verify ? String.valueOf(v.ok) : "skipped");
        if (verify) r.put("verifyMs", ms(vms));
        r.put("oracleMatch", "skipped");
        r.put("oracle2A", "" + oa); r.put("oracle2Groups", sizesText(os)); r.put("expectedGroups", sizesText(os));
        r.put("sizeMatch", String.valueOf(ok));
        r.put("aAfter", "" + e.aCount()); r.put("groupsAfter", "" + e.activeGroups()); r.put("groupSizes", sizesText(got));
        r.put("notes", notes == null ? "" : notes);
        topo(r, e);
        s.writePerf(r);
        if (verify && !v.ok) s.fail("verify failed " + g.name + "/" + phase + "/" + opName + ": " + v);
        if (!ok) s.fail("size mismatch " + g.name + "/" + phase + "/" + opName + " expected=" + sizesText(os) + " got=" + sizesText(got) + " A=" + e.aCount() + " oracleA=" + oa);
    }

    /** Per-block wall cut/close/restore for the new ring/sphere shapes with bounded oracle checks. */
    static void perBlockWallNew(Sink s, String section, Shape sh, int cycles) throws IOException {
        int W = sh.wall.length;
        boolean big = sh.n > 1_500_000 || sh.a0 > 1_000_000;
        Random rnd = new Random(0x5EED0000L + sh.name.hashCode());
        for (int cycle = 0; cycle < cycles; cycle++) {
            SealEngine e = baselineEngine(sh);
            Oracle o = new Oracle(sh);
            long removed = 0, fastHit = 0, fastMiss = 0;
            int splits = 0, viol = 0;
            for (int k = 0; k < W; k++) {
                int wc = sh.wall[k];
                int a0 = e.aCount();
                long t0 = System.nanoTime();
                SealEngine.BatchResult br = e.applyChanges(List.of(EngineChange.barrier(xof(sh, wc), yof(sh, wc), zof(sh, wc))));
                long ns = System.nanoTime() - t0;
                o.set(wc, true);
                s.step(section, sh.name, sh.label, "wall_perblock_build", "ordered", cycle, k,
                        (k == W - 1) ? "closing" : pageEdgeTag(sh, wc), 1, ns, a0, br, "wall_perblock_build/" + sh.name, null);
                removed += br.removedA; splits += br.splits;
                fastHit += optIntVal(br, "fastNegated"); fastMiss += optIntVal(br, "fastNegationMisses");
                if (br.removedA != 1 || br.addedA != 0) viol++;
                int placed = k + 1;
                boolean last = placed == W, almost = placed == W - 1;
                boolean mid = !big && (placed == W / 4 || placed == W / 2 || placed == 3 * W / 4);
                if (last || almost || mid) {
                    boolean v = cycle == 0 && (last || almost) && (!big || last);
                    check(s, section, sh, "wall_perblock_build", "checkpoint", cycle, e, o, null, v, false,
                            "placed=" + placed + "/" + W + " tag=" + ((k == W - 1) ? "closing" : pageEdgeTag(sh, wc)));
                }
            }
            if (viol > 0) s.fail("wall_perblock_build counters " + sh.name + " violations=" + viol);
            s.expect(removed == W && splits >= 1 && e.activeGroups() == sh.wallGroups,
                    "wall_perblock_build totals " + sh.name + " removed=" + removed + " splitEvents=" + splits
                            + " groups=" + e.activeGroups() + " expectedGroups=" + sh.wallGroups);
            if (fastHit + fastMiss > 0) {
                System.out.println("  [fast] " + sh.name + " wall_build ordered fastNegated=" + fastHit + " misses=" + fastMiss);
            }
            SealEngine.BatchResult od = op(s, section, sh, "door_open", "door_open", "ordered", cycle, 0, 1, false, e,
                    List.of(EngineChange.passable(xof(sh, sh.door), yof(sh, sh.door), zof(sh, sh.door))), "door_open/" + sh.name, null);
            o.set(sh.door, false);
            s.expect(od.addedA == 1 && od.merges >= 1, "door_open counters " + sh.name + " addedA=" + od.addedA);
            if (!big) check(s, section, sh, "door_open", "door_open_check", cycle, e, o, null, cycle == 0, false, "door open");
            SealEngine.BatchResult cd = op(s, section, sh, "door_close", "door_close", "ordered", cycle, 0, 1, false, e,
                    List.of(EngineChange.barrier(xof(sh, sh.door), yof(sh, sh.door), zof(sh, sh.door))), "door_close/" + sh.name, null);
            o.set(sh.door, true);
            s.expect(cd.removedA == 1 && cd.addedA == 0 && cd.splits >= 1, "door_close counters " + sh.name + " removedA=" + cd.removedA + " splits=" + cd.splits);
            if (!big) check(s, section, sh, "door_close", "door_close_check", cycle, e, o, null, cycle == 0, false, "door close");
            long added = 0;
            int dsplits = 0, dviol = 0;
            for (int k = W - 1; k >= 0; k--) {
                int wc = sh.wall[k];
                int a0 = e.aCount();
                long t0 = System.nanoTime();
                SealEngine.BatchResult br = e.applyChanges(List.of(EngineChange.passable(xof(sh, wc), yof(sh, wc), zof(sh, wc))));
                long ns = System.nanoTime() - t0;
                o.set(wc, false);
                int removedCount = W - k;
                s.step(section, sh.name, sh.label, "wall_perblock_destroy", "ordered", cycle, removedCount - 1,
                        (k == 0) ? "closing" : pageEdgeTag(sh, wc), 1, ns, a0, br, "wall_perblock_destroy/" + sh.name, null);
                added += br.addedA; dsplits += br.splits;
                if (br.addedA != 1 || br.removedA != 0 || br.splits != 0) dviol++;
                boolean first = removedCount == 1, last = removedCount == W;
                boolean mid = !big && (removedCount == W / 4 || removedCount == W / 2 || removedCount == 3 * W / 4);
                if (first || last || mid) {
                    boolean v = cycle == 0 && last;
                    check(s, section, sh, "wall_perblock_destroy", "checkpoint", cycle, e, o, null, v, false,
                            "removed=" + removedCount + "/" + W);
                }
            }
            if (dviol > 0) s.fail("wall_perblock_destroy counters " + sh.name + " violations=" + dviol);
            s.expect(added == W && dsplits == 0 && e.aCount() == sh.a0 && e.activeGroups() == sh.baseSizes.length,
                    "wall_perblock_destroy totals " + sh.name + " added=" + added + " A=" + e.aCount() + " groups=" + e.activeGroups());
        }
    }

    static void runNewShapeSuite(Sink s, String section, Shape sh) throws IOException {
        SealEngine e = measureBaseline(s, section, sh, 2, true, false);
        Oracle o = new Oracle(sh);
        interiorShadow(s, section, sh, e, o, 2, false);
        int W = sh.wall.length;
        int cycles = clamp((300 + W - 1) / W, 1, 6);
        perBlockWallNew(s, section, sh, cycles);
        int batchCycles = (sh.n > 1_500_000 || sh.a0 > 1_000_000) ? 2 : 4;
        fastCycles(s, section, sh, "batch", batchCycles, 64, true);
        if (sh.doShellPerBlock && !sh.heavy) shellPerBlock(s, section, sh, false);
    }

    /** Grape cluster suite: baseline, interior A-/A+, neck cut/open/close/restore (per-block + batch), one-sac per-block carve/fill. */
    static void runGrapeSuite(Sink s, String section, Grape g, GrapeDef def, int chainLen, int chain, int sacA, int sacB,
                              int perBlockCarveSacs) throws IOException {
        Shape meta = new Shape();
        meta.name = g.name; meta.label = g.label; meta.official = false;
        meta.sx = g.dim; meta.sy = g.dim; meta.sz = g.dim; meta.n = g.dim * g.dim * g.dim; meta.a0 = g.a0;
        meta.baseSizes = sorted(g.evalSizes(null));
        System.out.println("[shapes] " + g.name + " " + g.label + " A=" + g.a0 + " groups=" + meta.baseSizes.length);
        // ---- baseline (single build: rebuild on all-BARRIER 512^3/1024^3 is the expensive part) ----
        long t0 = System.nanoTime();
        BinaryStarMap map = g.allBarrierMap();
        long t1 = System.nanoTime();
        SealEngine e = new SealEngine(map);
        long t2 = System.nanoTime();
        e.rebuildIndexFromMap();
        long t3 = System.nanoTime();
        Map<String, String> mf = row("baseline", section, g.name, g.label, "map_fill", "map_fill");
        mf.put("rep", "0"); mf.put("warmup", "false"); mf.put("ns", "" + (t1 - t0)); mf.put("ms", ms(t1 - t0));
        mf.put("notes", "all-BARRIER map + setBarrier(false) for " + g.a0 + " carved cells");
        s.writePerf(mf);
        Map<String, String> bb = row("baseline", section, g.name, g.label, "baseline_build", "baseline_build");
        bb.put("rep", "0"); bb.put("warmup", "false"); bb.put("ns", "" + (t3 - t2)); bb.put("ms", ms(t3 - t2));
        bb.put("aBefore", "0"); bb.put("aAfter", "" + e.aCount()); bb.put("groupsAfter", "" + e.activeGroups()); topo(bb, e);
        s.writePerf(bb);
        s.expect(e.aCount() == g.a0 && e.activeGroups() == meta.baseSizes.length,
                "grape baseline " + g.name + " A=" + e.aCount() + " expected " + g.a0 + " groups=" + e.activeGroups());
        s.addSeries("baseline_build/" + g.name, "baseline", section, g.name, g.label, "baseline_build", "", t3 - t2, null, 0, e.aCount(), e.activeGroups(), "single build; all-BARRIER sparse world");
        checkGrape(s, section, meta, "baseline", "baseline_check", 0, e, g, null, true, "verify + sparse grape oracle");
        // ---- interior A-1 / A+1 (center of a ball in sac 0) ----
        int ix = def.sacX[0] + def.ballOff[0][0], iy = def.sacY[0] + def.ballOff[0][1], iz = def.sacZ[0] + def.ballOff[0][2];
        for (int rep = 0; rep < 2; rep++) {
            SealEngine.BatchResult im = op(s, section, meta, "interior_put", "interior_a_minus_1", "single", 0, rep, 1, false, e,
                    List.of(EngineChange.barrier(ix, iy, iz)), "interior_put/" + g.name, "single ball-centre A-1 at (" + ix + "," + iy + "," + iz + ")");
            s.expect(im.removedA == 1 && im.splits == 0 && im.groupsAfter == meta.baseSizes.length, "grape interior put counters " + g.name);
            SealEngine.BatchResult ip = op(s, section, meta, "interior_remove", "interior_a_plus_1", "single", 0, rep, 1, false, e,
                    List.of(EngineChange.passable(ix, iy, iz)), "interior_remove/" + g.name, "restore ball-centre cell");
            s.expect(ip.addedA == 1 && ip.groupsAfter == meta.baseSizes.length, "grape interior remove counters " + g.name);
        }
        // ---- neck: per-block cut / door open / door close / per-block restore (one engine, reused across cycles) ----
        int[] wall = grapeCutCells(g, def, chainLen, chain, sacA, sacB);
        int W = wall.length;
        int a = chain * chainLen + sacA, b = chain * chainLen + sacB;
        int doorX = (def.sacX[a] + def.sacX[b]) / 2, doorY = def.sacY[a], doorZ = def.sacZ[a];
        int doorIdx = (doorY * g.dim + doorZ) * g.dim + doorX;
        s.expect(g.isCarved(doorIdx), "grape door cell not carved " + g.name);
        System.out.println("  [grape] " + g.name + " neck wall W=" + W + " at x=" + doorX + " y=" + doorY + " z=" + doorZ);
        int cycles = 6;
        for (int cycle = 0; cycle < cycles; cycle++) {
            boolean[] cut = g.newCut();
            for (int k = 0; k < W; k++) {
                int wc = wall[k];
                int a0 = e.aCount();
                long ns0 = System.nanoTime();
                SealEngine.BatchResult br = e.applyChanges(List.of(EngineChange.barrier(xof(meta, wc), yof(meta, wc), zof(meta, wc))));
                long ns = System.nanoTime() - ns0;
                cut[g.local(wc % g.dim, (wc / g.dim) / g.dim, (wc / g.dim) % g.dim)] = true;
                s.step(section, g.name, g.label, "necksplit_perblock_cut", "ordered", cycle, k,
                        (k == W - 1) ? "closing" : "", 1, ns, a0, br, "necksplit_perblock_cut/" + g.name, null);
                if (br.removedA != 1 || br.addedA != 0) s.fail("grape neck cut step counters " + g.name + " cycle=" + cycle + " k=" + k);
                int placed = k + 1;
                if (placed == W - 1 || placed == W) {
                    checkGrape(s, section, meta, "necksplit_perblock_cut", "checkpoint", cycle, e, g, cut,
                            cycle == 0 && placed == W, "placed=" + placed + "/" + W);
                }
            }
            SealEngine.BatchResult od = op(s, section, meta, "neck_door_open", "neck_door_open", "single", cycle, 0, 1, false, e,
                    List.of(EngineChange.passable(doorX, doorY, doorZ)), "neck_door_open/" + g.name, "open 1-cell door in the neck cross-section");
            cut[g.local(doorX, doorY, doorZ)] = false;
            s.expect(od.addedA == 1 && od.merges >= 1, "grape neck door open counters " + g.name + " addedA=" + od.addedA + " merges=" + od.merges);
            checkGrape(s, section, meta, "neck_door_open", "door_open_check", cycle, e, g, cut, false, "neck door open");
            SealEngine.BatchResult cd = op(s, section, meta, "neck_door_close", "neck_door_close", "single", cycle, 0, 1, false, e,
                    List.of(EngineChange.barrier(doorX, doorY, doorZ)), "neck_door_close/" + g.name, "close 1-cell neck door -> re-split");
            cut[g.local(doorX, doorY, doorZ)] = true;
            s.expect(cd.removedA == 1 && cd.splits >= 1, "grape neck door close counters " + g.name + " removedA=" + cd.removedA + " splits=" + cd.splits);
            checkGrape(s, section, meta, "neck_door_close", "door_close_check", cycle, e, g, cut, false, "neck door close");
            for (int k = W - 1; k >= 0; k--) {
                int wc = wall[k];
                int a0 = e.aCount();
                long ns0 = System.nanoTime();
                SealEngine.BatchResult br = e.applyChanges(List.of(EngineChange.passable(xof(meta, wc), yof(meta, wc), zof(meta, wc))));
                long ns = System.nanoTime() - ns0;
                cut[g.local(wc % g.dim, (wc / g.dim) / g.dim, (wc / g.dim) % g.dim)] = false;
                int removedCount = W - k;
                s.step(section, g.name, g.label, "necksplit_perblock_restore", "ordered", cycle, removedCount - 1,
                        (k == 0) ? "closing" : "", 1, ns, a0, br, "necksplit_perblock_restore/" + g.name, null);
                if (br.addedA != 1 || br.removedA != 0 || br.splits != 0) s.fail("grape neck restore step counters " + g.name + " cycle=" + cycle + " k=" + k);
            }
            checkGrape(s, section, meta, "necksplit_perblock_restore", "restore_check", cycle, e, g, cut,
                    cycle == 0 || cycle == cycles - 1, "neck restored cycle " + cycle);
        }
        // ---- batch neck cut/restore (same engine; each restore returns to baseline) ----
        int batchCycles = 5;
        for (int cycle = 0; cycle < batchCycles; cycle++) {
            boolean[] cut = g.newCut();
            List<EngineChange> cs = new ArrayList<>(W);
            for (int wc : wall) cs.add(EngineChange.barrier(xof(meta, wc), yof(meta, wc), zof(meta, wc)));
            SealEngine.BatchResult bc = op(s, section, meta, "necksplit_batch_cut", "necksplit_batch_cut", "batch", cycle, 0, W, false, e, cs,
                    "necksplit_batch_cut/" + g.name, "cut whole neck cross-section in one batch");
            for (int wc : wall) cut[g.local(wc % g.dim, (wc / g.dim) / g.dim, (wc / g.dim) % g.dim)] = true;
            s.expect(bc.removedA == W && bc.splits >= 1, "grape batch cut counters " + g.name + " removedA=" + bc.removedA + " splits=" + bc.splits);
            checkGrape(s, section, meta, "necksplit_batch_cut", "split_check", cycle, e, g, cut, cycle == 0, "batch neck cut");
            List<EngineChange> back = new ArrayList<>(W);
            for (int wc : wall) back.add(EngineChange.passable(xof(meta, wc), yof(meta, wc), zof(meta, wc)));
            SealEngine.BatchResult r = op(s, section, meta, "necksplit_batch_restore", "necksplit_batch_restore", "batch", cycle, 0, W, false, e, back,
                    "necksplit_batch_restore/" + g.name, "restore whole neck cross-section in one batch");
            for (int wc : wall) cut[g.local(wc % g.dim, (wc / g.dim) / g.dim, (wc / g.dim) % g.dim)] = false;
            s.expect(r.addedA == W && r.groupsAfter == meta.baseSizes.length && r.aAfter == g.a0, "grape batch restore counters " + g.name);
            checkGrape(s, section, meta, "necksplit_batch_restore", "restore_check", cycle, e, g, cut, cycle == 0, "batch neck restore");
        }
        // ---- per-block carve / fill of ONE ball (r=12, 7,238 cells) in an all-BARRIER world ----
        int r = def.ballR;
        int bx = def.sacX[0] + def.ballOff[0][0], by = def.sacY[0] + def.ballOff[0][1], bz = def.sacZ[0] + def.ballOff[0][2];
        int minX = bx - r, minY = by - r, minZ = bz - r;
        int sw = 2 * r + 1, shh = 2 * r + 1, sd = 2 * r + 1;
        boolean[] ballCarved = new boolean[sw * shh * sd];
        List<Integer> ballCells = new ArrayList<>();
        for (int z = minZ; z <= bz + r; z++) for (int y = minY; y <= by + r; y++) for (int x = minX; x <= bx + r; x++) {
            int dx = x - bx, dy = y - by, dz = z - bz;
            if (dx * dx + dy * dy + dz * dz <= r * r) {
                ballCarved[((y - minY) * sd + (z - minZ)) * sw + (x - minX)] = true;
                ballCells.add((y * g.dim + z) * g.dim + x);
            }
        }
        int ballA0 = ballCells.size();
        Grape ballG = new Grape(g.name, g.label, g.dim, minX, minY, minZ, sw, shh, sd, ballCarved,
                ballCells.stream().mapToInt(Integer::intValue).toArray(), ballA0);
        System.out.println("  [grape] " + g.name + " per-block carve unit: 1 ball r=" + r + " cells=" + ballA0 + " at (" + bx + "," + by + "," + bz + ")");
        BinaryStarMap empty = new BinaryStarMap(g.dim, g.dim, g.dim);
        empty.resetAllBarrier();
        SealEngine ce = new SealEngine(empty);
        ce.rebuildIndexFromMap();
        boolean[] cut = ballG.newCut();
        Arrays.fill(cut, true); // not carved yet
        s.expect(ce.aCount() == 0, "grape ball carve start A=" + ce.aCount());
        int total = ballCells.size();
        int[] order = new int[total];
        for (int i = 0; i < total; i++) order[i] = i;
        Random rnd = new Random(0x6EA9E000L + g.name.hashCode());
        shuffle(order, rnd);
        for (int k = 0; k < total; k++) {
            int c = ballCells.get(order[k]);
            int a0 = ce.aCount();
            long ns0 = System.nanoTime();
            SealEngine.BatchResult br = ce.applyChanges(List.of(EngineChange.passable(xof(meta, c), yof(meta, c), zof(meta, c))));
            long ns = System.nanoTime() - ns0;
            cut[ballG.local(c % g.dim, (c / g.dim) / g.dim, (c / g.dim) % g.dim)] = false;
            s.step(section, g.name, g.label, "grape_ball_build", "random", 0, k, "", 1, ns, a0, br, "grape_ball_build/" + g.name, null);
            int placed = k + 1;
            if (placed == total / 4 || placed == total / 2 || placed == 3 * total / 4 || placed == total) {
                checkGrape(s, section, meta, "grape_ball_build", "checkpoint", 0, ce, ballG, cut, placed == total, "placed=" + placed + "/" + total + " random per-block carve of one ball");
            }
        }
        s.expect(ce.aCount() == ballA0 && ce.activeGroups() == 1, "grape ball build final A=" + ce.aCount() + " groups=" + ce.activeGroups());
        for (int k = total - 1; k >= 0; k--) {
            int c = ballCells.get(order[k]);
            int a0 = ce.aCount();
            long ns0 = System.nanoTime();
            SealEngine.BatchResult br = ce.applyChanges(List.of(EngineChange.barrier(xof(meta, c), yof(meta, c), zof(meta, c))));
            long ns = System.nanoTime() - ns0;
            cut[ballG.local(c % g.dim, (c / g.dim) / g.dim, (c / g.dim) % g.dim)] = true;
            int removedCount = total - k;
            s.step(section, g.name, g.label, "grape_ball_destroy", "reverse_random", 0, removedCount - 1, "", 1, ns, a0, br, "grape_ball_destroy/" + g.name, null);
            if (removedCount == total / 4 || removedCount == total / 2 || removedCount == 3 * total / 4 || removedCount == total) {
                checkGrape(s, section, meta, "grape_ball_destroy", "checkpoint", 0, ce, ballG, cut, removedCount == total, "removed=" + removedCount + "/" + total + " per-block fill of one ball");
            }
        }
        s.expect(ce.aCount() == 0 && ce.activeGroups() == 0, "grape ball destroy final A=" + ce.aCount() + " groups=" + ce.activeGroups());
        System.out.println("  [grape] " + g.name + " per-block carve/fill done; A=" + ce.aCount());
    }


    static void sectionShapes(Sink s, List<Shape> newShapes, Grape gMedium, GrapeDef gm, Grape gLarge, GrapeDef gl) throws IOException {
        String sec = "shapes";
        for (Shape sh : newShapes) {
            System.out.println("[shapes] " + sh.name + " " + sh.label + " A=" + sh.a0 + " wall=" + sh.wall.length + " rows=" + sh.rows.length + " barriers=" + sh.barriers.length);
            runNewShapeSuite(s, sec, sh);
        }
        if (gMedium != null) runGrapeSuite(s, sec, gMedium, gm, 8, 0, 3, 4, 1);
        if (gLarge != null) runGrapeSuite(s, sec, gLarge, gl, 3, 2, 1, 2, 1);
    }

    static void sectionStress(Sink s, List<Shape> shapes) throws IOException {
        Shape shell200 = byName(shapes, "shell200");
        Shape shell128 = byName(shapes, "shell128");
        Shape shell64 = byName(shapes, "shell64");
        Shape box32 = byName(shapes, "box32");
        stressShell(s, shell200, 10, 5);
        stressShell(s, shell128, 30, 8);
        stressShell(s, shell64, 80, 10);
        stressShell(s, box32, 150, 15);
        stressCut(s, pipeGridShape(31), 100, 10);
        stressCut(s, manifoldCut3Shape(), 40, 5);
        stressCut(s, thinwallShape(), 30, 5);
        stressThinwall(s, thinwallShape(), 100);
        longRun(s, box32, 1500, 0xC0FFEE01L);
        longRun(s, shell64, 600, 0xC0FFEE02L);
    }

    // ------------------------------------------------------------------
    // environment + main
    // ------------------------------------------------------------------
    static void envRows(Sink s, String sections, String[] args) throws IOException {
        String sec = "environment";
        String[][] kv = {
                {"tool", TOOL + " (Starbeam 1.1 round-2 comprehensive probe)"},
                {"run_tag", RUN_TAG}, {"engine_label", ENGINE_LABEL},
                {"strategy_property", STRATEGY}, {"strategy_label", STRATEGY_LABEL},
                {"fast_negation_prop", FAST_NEG_PROP},
                {"java_version", System.getProperty("java.version") + " (" + System.getProperty("java.vendor") + ")"},
                {"java_vm", System.getProperty("java.vm.name") + " " + System.getProperty("java.vm.version")},
                {"os", System.getProperty("os.name") + " " + System.getProperty("os.version") + " " + System.getProperty("os.arch")},
                {"cpus", String.valueOf(Runtime.getRuntime().availableProcessors())},
                {"max_heap_mb", String.valueOf(Runtime.getRuntime().maxMemory() >> 20)},
                {"processor", System.getenv("PROCESSOR_IDENTIFIER") == null ? "" : System.getenv("PROCESSOR_IDENTIFIER")},
                {"timestamp", LocalDateTime.now().format(DateTimeFormatter.ISO_LOCAL_DATE_TIME)},
                {"sections", sections},
                {"args", String.join(" ", args)},
                {"engine_code_source", String.valueOf(SealEngine.class.getProtectionDomain().getCodeSource().getLocation())},
                {"engine_code_sha256", sha256Class()},
                {"tiny_group_cells_prop", System.getProperty("starbeam.engine.tinyGroupCells", "(default)")},
                {"parallel_min_cells_prop", System.getProperty("starbeam.engine.parallelMinCells", "(default)")},
                {"auto_parallel_min_cells_prop", System.getProperty("starbeam.engine.autoParallelMinCells", "(default)")},
                {"fast_counters_present", String.valueOf(HAS_FAST)},
                {"gc", gcNames()},
                {"warmup", "box16 + shell64 + pipegrid quick unrecorded warmup"},
        };
        for (String[] e : kv) {
            Map<String, String> r = row("env", sec, "environment", "", "env", e[0]);
            r.put("notes", e[1]);
            s.writePerf(r);
        }
    }

    static String gcNames() {
        StringBuilder gc = new StringBuilder();
        for (GarbageCollectorMXBean b : ManagementFactory.getGarbageCollectorMXBeans()) {
            if (gc.length() > 0) gc.append(", ");
            gc.append(b.getName());
        }
        return gc.toString();
    }

    static String sha256Class() {
        try {
            String path = SealEngine.class.getProtectionDomain().getCodeSource().getLocation().toURI().getPath();
            java.io.File f = new java.io.File(path);
            if (f.isDirectory()) f = new java.io.File(f, "dev/starbeam/engine/SealEngine.class");
            if (!f.isFile()) return "";
            java.security.MessageDigest md = java.security.MessageDigest.getInstance("SHA-256");
            byte[] b = Files.readAllBytes(f.toPath());
            StringBuilder sb = new StringBuilder();
            for (byte x : md.digest(b)) sb.append(String.format("%02x", x));
            return sb.toString();
        } catch (Throwable t) {
            return "";
        }
    }

    static void warmup() {
        Shape box16 = fromGeom(box(16));
        Shape shell64 = fromGeom(shell(64));
        // per-block wall build/destroy + door on box16
        SealEngine e = baselineEngine(box16);
        for (int wc : box16.wall) e.applyChanges(List.of(EngineChange.barrier(xof(box16, wc), yof(box16, wc), zof(box16, wc))));
        e.applyChanges(List.of(EngineChange.passable(xof(box16, box16.door), yof(box16, box16.door), zof(box16, box16.door))));
        e.applyChanges(List.of(EngineChange.barrier(xof(box16, box16.door), yof(box16, box16.door), zof(box16, box16.door))));
        for (int i = box16.wall.length - 1; i >= 0; i--) {
            int wc = box16.wall[i];
            e.applyChanges(List.of(EngineChange.passable(xof(box16, wc), yof(box16, wc), zof(box16, wc))));
        }
        // shell64 row build + door close + batch break
        SealEngine e2 = baselineEngine(shell64);
        for (int[] row : shell64.rows) {
            List<EngineChange> cs = new ArrayList<>(row.length);
            for (int wc : row) cs.add(EngineChange.barrier(xof(shell64, wc), yof(shell64, wc), zof(shell64, wc)));
            e2.applyChanges(cs);
        }
        e2.applyChanges(List.of(EngineChange.passable(xof(shell64, shell64.door), yof(shell64, shell64.door), zof(shell64, shell64.door))));
        e2.applyChanges(List.of(EngineChange.barrier(xof(shell64, shell64.door), yof(shell64, shell64.door), zof(shell64, shell64.door))));
        List<EngineChange> back = new ArrayList<>();
        for (int wc : shell64.wall) back.add(EngineChange.passable(xof(shell64, wc), yof(shell64, wc), zof(shell64, wc)));
        e2.applyChanges(back);
        // pipegrid wall cut
        Shape pg = pipeGridShape(31);
        SealEngine e3 = baselineEngine(pg);
        List<EngineChange> cs = new ArrayList<>();
        for (int wc : pg.wall) cs.add(EngineChange.barrier(xof(pg, wc), yof(pg, wc), zof(pg, wc)));
        e3.applyChanges(cs);
        List<EngineChange> bk = new ArrayList<>();
        for (int wc : pg.wall) bk.add(EngineChange.passable(xof(pg, wc), yof(pg, wc), zof(pg, wc)));
        e3.applyChanges(bk);
        // independent oracle warmup
        Oracle o = new Oracle(box16);
        o.evalSizes();
    }

    // ------------------------------------------------------------------
    // Per-shape steady memory probe (--memory <csv>)
    // ------------------------------------------------------------------
    static void runMemoryProbe(List<Shape> official, List<Shape> synthetic, List<Shape> newShapes,
                               Grape gMedium, Grape gLarge, Path out) throws Exception {
        if (out.toAbsolutePath().getParent() != null) Files.createDirectories(out.toAbsolutePath().getParent());
        try (BufferedWriter w = new BufferedWriter(new OutputStreamWriter(Files.newOutputStream(out), StandardCharsets.UTF_8))) {
            w.write("section,shape,label,dims,A,groups,heap_used_mb,heap_committed_mb,heap_delta_mb,bytes_per_a,heap_after_build_no_gc_mb,max_heap_mb,baseline_build_ms\n");
            // Warm up class loading / JIT on a tiny shape, then release it before measuring.
            Shape tiny = byName(official, "box5");
            SealEngine warm = new SealEngine(shapeMap(tiny, true));
            warm.rebuildIndexFromMap();
            warm = null;
            gcForMemory();
            for (Shape sh : official) {
                memoryRow(w, "official", sh.name, sh.label, sh.sx + "x" + sh.sy + "x" + sh.sz, sh.a0, shapeMap(sh, true));
            }
            for (Shape sh : synthetic) {
                memoryRow(w, "synthetic", sh.name, sh.label, sh.sx + "x" + sh.sy + "x" + sh.sz, sh.a0, shapeMap(sh, true));
            }
            for (Shape sh : newShapes) {
                memoryRow(w, "shapes", sh.name, sh.label, sh.sx + "x" + sh.sy + "x" + sh.sz, sh.a0, shapeMap(sh, true));
            }
            if (gMedium != null) {
                memoryRow(w, "shapes", gMedium.name, gMedium.label, gMedium.dim + "x" + gMedium.dim + "x" + gMedium.dim,
                        gMedium.a0, grapeMap(gMedium));
            }
            if (gLarge != null) {
                memoryRow(w, "shapes", gLarge.name, gLarge.label, gLarge.dim + "x" + gLarge.dim + "x" + gLarge.dim,
                        gLarge.a0, grapeMap(gLarge));
            }
        }
        System.out.println("[Round2Bench] memory probe written: " + out);
    }

    static BinaryStarMap grapeMap(Grape g) {
        BinaryStarMap m = new BinaryStarMap(g.dim, g.dim, g.dim);
        m.resetAllBarrier();
        for (int idx : g.cells) {
            m.setBarrier(idx % g.dim, (idx / g.dim) % g.dim, idx / (g.dim * g.dim), false);
        }
        return m;
    }

    static void gcForMemory() throws InterruptedException {
        for (int i = 0; i < 4; i++) {
            System.gc();
            Thread.sleep(120);
        }
    }

    static long heapUsedBytes() {
        Runtime r = Runtime.getRuntime();
        return r.totalMemory() - r.freeMemory();
    }

    static void memoryRow(BufferedWriter w, String section, String name, String label, String dims,
                          int expectedA, BinaryStarMap m) throws Exception {
        gcForMemory();
        long before = heapUsedBytes();
        long t0 = System.nanoTime();
        SealEngine e = new SealEngine(m);
        e.rebuildIndexFromMap();
        long buildMs = (System.nanoTime() - t0) / 1_000_000L;
        long afterNoGc = heapUsedBytes();
        int a = e.aCount();
        int groups = e.activeGroups();
        if (a != expectedA) {
            throw new IllegalStateException("memory probe A mismatch for " + name + ": " + a + " vs " + expectedA);
        }
        gcForMemory();
        long after = heapUsedBytes();
        double usedMb = after / 1048576.0;
        double committedMb = Runtime.getRuntime().totalMemory() / 1048576.0;
        double deltaMb = Math.max(0, after - before) / 1048576.0;
        double bytesPerA = a == 0 ? 0 : Math.max(0, after - before) / (double) a;
        double noGcMb = afterNoGc / 1048576.0;
        double maxMb = Runtime.getRuntime().maxMemory() / 1048576.0;
        w.write(String.format(Locale.ROOT, "%s,%s,\"%s\",%s,%d,%d,%.2f,%.2f,%.2f,%.2f,%.2f,%.2f,%d%n",
                section, name, label.replace("\"", "\"\""), dims, a, groups, usedMb, committedMb,
                deltaMb, bytesPerA, noGcMb, maxMb, buildMs));
        w.flush();
        System.out.printf(Locale.ROOT, "[memory] %-16s A=%9d groups=%3d heapAfterGC=%7.1f MiB delta=%7.1f MiB bytes/A=%5.1f%n",
                name, a, groups, usedMb, deltaMb, bytesPerA);
        e = null;
        m = null;
        gcForMemory();
    }

    public static void main(String[] args) throws Exception {
        String perf = "round2_perf.csv";
        String steps = "round2_steps.csv";
        String pct = "round2_percentiles.csv";
        String sections = "all";
        String onlyShapes = null;
        String memory = null;
        boolean noWarmup = false;
        for (int i = 0; i < args.length; i++) {
            if ("--perf".equals(args[i]) && i + 1 < args.length) perf = args[++i];
            else if ("--steps".equals(args[i]) && i + 1 < args.length) steps = args[++i];
            else if ("--pct".equals(args[i]) && i + 1 < args.length) pct = args[++i];
            else if ("--sections".equals(args[i]) && i + 1 < args.length) sections = args[++i];
            else if ("--only-shapes".equals(args[i]) && i + 1 < args.length) onlyShapes = args[++i];
            else if ("--memory".equals(args[i]) && i + 1 < args.length) memory = args[++i];
            else if ("--no-warmup".equals(args[i])) noWarmup = true;
        }
        Path perfP = Paths.get(perf), pctP = Paths.get(pct);
        Path stepsP = ("none".equalsIgnoreCase(steps) || steps.isEmpty()) ? null : Paths.get(steps);
        if (stepsP != null && stepsP.toAbsolutePath().equals(perfP.toAbsolutePath())) throw new IllegalArgumentException("--steps must differ from --perf");
        List<String> wanted = Arrays.asList(sections.split(","));
        boolean all = wanted.contains("all");
        List<Geom> geoms = buildGeoms();
        List<Shape> official = new ArrayList<>();
        for (Geom g : geoms) official.add(fromGeom(g));
        List<Shape> synthetic = List.of(pipeGridShape(31), pipeGridShape(16), manifoldShape(), manifoldCut3Shape(), thinwallShape());
        if (onlyShapes != null) {
            List<String> keep = Arrays.asList(onlyShapes.split(","));
            List<Shape> f = new ArrayList<>();
            for (Shape sh : official) if (keep.contains(sh.name)) f.add(sh);
            official = f;
            f = new ArrayList<>();
            for (Shape sh : synthetic) if (keep.contains(sh.name)) f.add(sh);
            synthetic = f;
        }
        List<Shape> allShapes = new ArrayList<>();
        allShapes.addAll(official);
        allShapes.addAll(synthetic);
        boolean wantShapes = all || wanted.contains("shapes") || memory != null;
        List<Shape> newShapes = new ArrayList<>();
        Grape gMedium = null, gLarge = null;
        GrapeDef gm = null, gl = null;
        if (wantShapes) {
            newShapes = buildNewShapes();
            if (onlyShapes != null) {
                List<String> keep = Arrays.asList(onlyShapes.split(","));
                List<Shape> f = new ArrayList<>();
                for (Shape sh : newShapes) if (keep.contains(sh.name)) f.add(sh);
                newShapes = f;
                if (keep.contains("grape_medium")) {
                    gm = grapeMediumDef();
                    gMedium = buildGrape("grape_medium", "grape_medium@512^3(64 balls,8 sacs,chain,1 group)", gm, 8);
                }
                if (keep.contains("grape_large")) {
                    gl = grapeLargeDef();
                    gLarge = buildGrape("grape_large", "grape_large@768^3(216 balls,18 sacs,6 chains,6 groups)", gl, 3);
                }
            } else {
                gm = grapeMediumDef();
                gl = grapeLargeDef();
                gMedium = buildGrape("grape_medium", "grape_medium@512^3(64 balls,8 sacs,chain,1 group)", gm, 8);
                gLarge = buildGrape("grape_large", "grape_large@768^3(216 balls,18 sacs,6 chains,6 groups)", gl, 3);
            }
        }
        if (memory != null) {
            runMemoryProbe(official, synthetic, newShapes, gMedium, gLarge, Paths.get(memory));
            return;
        }
        System.out.println("[Round2Bench] tag=" + RUN_TAG + " engine=" + ENGINE_LABEL + " strategy=" + STRATEGY_LABEL
                + " fastCounters=" + HAS_FAST + " sections=" + sections);
        long tStart = System.nanoTime();
        try (Sink s = new Sink(perfP, stepsP)) {
            envRows(s, sections, args);
            if (!noWarmup) {
                long w0 = System.nanoTime();
                warmup();
                System.out.println("[Round2Bench] warmup done in " + ms(System.nanoTime() - w0) + " ms");
            }
            if (all || wanted.contains("official")) {
                long t0 = System.nanoTime();
                for (Shape sh : official) {
                    System.out.println("[official] " + sh.name + " " + sh.label + " A=" + sh.a0 + " wall=" + sh.wall.length + " rows=" + sh.rows.length + " barriers=" + sh.barriers.length);
                    runSuite(s, "official", sh, false);
                }
                System.out.println("[Round2Bench] official done in " + ms(System.nanoTime() - t0) + " ms; fails=" + s.fails.size());
            }
            if (all || wanted.contains("synthetic")) {
                long t0 = System.nanoTime();
                for (Shape sh : synthetic) {
                    System.out.println("[synthetic] " + sh.name + " " + sh.label + " A=" + sh.a0 + " wall=" + sh.wall.length + " rows=" + sh.rows.length);
                    runSuite(s, "synthetic", sh, false);
                }
                System.out.println("[Round2Bench] synthetic done in " + ms(System.nanoTime() - t0) + " ms; fails=" + s.fails.size());
            }
            if (all || wanted.contains("archive")) {
                long t0 = System.nanoTime();
                sectionArchive(s);
                System.out.println("[Round2Bench] archive done in " + ms(System.nanoTime() - t0) + " ms; fails=" + s.fails.size());
            }
            if (all || wanted.contains("incremental")) {
                long t0 = System.nanoTime();
                incrementalShape(s, "incremental", byName(official, "box32"), 0x1234ABCDL);
                incrementalShape(s, "incremental", byName(official, "shell64"), 0x5678EF01L);
                System.out.println("[Round2Bench] incremental done in " + ms(System.nanoTime() - t0) + " ms; fails=" + s.fails.size());
            }
            if (all || wanted.contains("stress")) {
                long t0 = System.nanoTime();
                sectionStress(s, official);
                System.out.println("[Round2Bench] stress done in " + ms(System.nanoTime() - t0) + " ms; fails=" + s.fails.size());
            }
            if (wantShapes) {
                long t0 = System.nanoTime();
                sectionShapes(s, newShapes, gMedium, gm, gLarge, gl);
                System.out.println("[Round2Bench] shapes done in " + ms(System.nanoTime() - t0) + " ms; fails=" + s.fails.size());
            }
            if (all || wanted.contains("strategy")) {
                long t0 = System.nanoTime();
                String[] names = {"box10", "box16", "box32", "shell64", "shell128", "shell200", "hall_x", "sphere9", "utube", "net4", "dumbbell"};
                for (String n : names) {
                    if (onlyShapes != null && !Arrays.asList(onlyShapes.split(",")).contains(n)) continue;
                    runSuite(s, "strategy", byName(official, n), true);
                }
                for (Shape sh : synthetic) runSuite(s, "strategy", sh, true);
                System.out.println("[Round2Bench] strategy done in " + ms(System.nanoTime() - t0) + " ms; fails=" + s.fails.size());
            }
            Map<String, String> res = row("env", "environment", "environment", "", "env", "result");
            res.put("notes", "failures=" + s.fails.size() + "; perfRows=" + s.perfRows + "; stepRows=" + s.stepRows + "; elapsedMs=" + ms(System.nanoTime() - tStart));
            s.writePerf(res);
            s.writeOutputs(pctP, sections);
            System.out.println("[Round2Bench] done in " + ms(System.nanoTime() - tStart) + " ms; perfRows=" + s.perfRows + " stepRows=" + s.stepRows + " fails=" + s.fails.size() + " pct=" + pctP);
            for (String f : s.fails) System.out.println("  FAIL: " + f);
            if (!s.fails.isEmpty()) System.exit(2);
        }
    }
}
