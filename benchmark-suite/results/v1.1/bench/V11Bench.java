package dev.starbeam.engine;

import dev.starbeam.engine.SealEngine.EngineChange;

import java.io.BufferedWriter;
import java.io.IOException;
import java.lang.management.GarbageCollectorMXBean;
import java.lang.management.ManagementFactory;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Random;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Starbeam 1.1 performance/correctness probe: pure engine (no server, no mod), one JVM.
 *
 * <p>Builds realistic A shapes directly in {@link BinaryStarMap} / {@link SealEngine}
 * (baseline via {@code rebuildIndexFromMap}, edits via {@code applyChanges}) and measures
 * single-call latency plus the engine's own counters, with verify()/oraclePartition() checks
 * on the selected states. Produces one CSV row per measured call (plus aggregate rows for
 * batch series and check rows with verify/oracle timings).</p>
 *
 * <p>Run with: {@code java -Xmx3G -XX:+UseSerialGC -cp "out;<engine jar>;<core jar>"
 * dev.starbeam.engine.V11Bench --out <perf.csv> [--sections 200,shell64,...]}</p>
 *
 * <p>This class is in package {@code dev.starbeam.engine} only so it can be compiled against
 * the engine jar without extra dependencies; it uses public API plus the public statsLine().</p>
 */
public final class V11Bench {

    static final String TOOL = "V11Bench";
    static final Pattern TOPO = Pattern.compile(
            "topo\\[built=(\\d+),single=(\\d+),multi=(\\d+),complex=(\\d+),dirty=(\\d+)\\]");

    static final List<String> COLS = List.of(
            "section", "scenario", "shape", "op", "rep", "warmup", "changes", "actualToggles", "samples",
            "ns", "ms", "median_ms", "p50_ms", "p95_ms", "min_ms", "max_ms",
            "aBefore", "aAfter", "removedA", "addedA", "splitAttempts", "splits", "merges", "groupsAfter",
            "floodRuns", "floodVisitedCells", "floodVisitedPages", "floodBulkComponents", "floodBulkPages",
            "floodComplexPages", "pagesRebuilt", "dirtyTopology", "topoBuilt", "topoSingle", "topoMulti",
            "topoComplex", "bDirtyGroups", "fallbackFloods", "fallbackUsed", "fallbackReason",
            "verifyOk", "verifyMs", "oracleMatch", "oracleMs", "currentPartitionMs", "groupSizes", "sizeMatch",
            "notes", "heapUsedMB");

    static final List<String> FAILS = new ArrayList<>();

    // ------------------------------------------------------------------
    // CSV rows / sink
    // ------------------------------------------------------------------
    static final class Row {
        final LinkedHashMap<String, String> m = new LinkedHashMap<>();

        Row(String section, String scenario, String shape, String op) {
            m.put("section", section);
            m.put("scenario", scenario);
            m.put("shape", shape);
            m.put("op", op);
        }

        Row p(String k, Object v) {
            if (v != null) m.put(k, String.valueOf(v));
            return this;
        }

        long num(String k) {
            String v = m.get(k);
            if (v == null || v.isEmpty()) return Long.MIN_VALUE;
            return Long.parseLong(v);
        }

        void note(String s) {
            if (s == null || s.isEmpty()) return;
            String old = m.get("notes");
            m.put("notes", old == null || old.isEmpty() ? s : old + "; " + s);
        }
    }

    static final class Sink {
        final List<Row> rows = new ArrayList<>();

        void add(Row r) {
            rows.add(r);
        }

        void write(Path out) throws IOException {
            if (out.getParent() != null) Files.createDirectories(out.getParent());
            try (BufferedWriter w = Files.newBufferedWriter(out, StandardCharsets.UTF_8)) {
                w.write(String.join(",", COLS));
                w.write("\n");
                for (Row r : rows) {
                    StringBuilder sb = new StringBuilder();
                    for (int i = 0; i < COLS.size(); i++) {
                        if (i > 0) sb.append(',');
                        String v = r.m.getOrDefault(COLS.get(i), "");
                        if (v.indexOf(',') >= 0 || v.indexOf('"') >= 0 || v.indexOf('\n') >= 0 || v.indexOf('\r') >= 0) {
                            sb.append('"').append(v.replace("\"", "\"\"")).append('"');
                        } else {
                            sb.append(v);
                        }
                    }
                    sb.append('\n');
                    w.write(sb.toString());
                }
            }
        }
    }

    // ------------------------------------------------------------------
    // formatting / checks
    // ------------------------------------------------------------------
    static String fmt(double v) {
        return String.format(Locale.ROOT, "%.3f", v);
    }

    static String fms(long ns) {
        return fmt(ns / 1_000_000.0);
    }

    static void expect(boolean cond, String msg, Row r) {
        if (!cond) {
            FAILS.add(msg + (r == null ? "" : " [" + r.m.get("section") + "/" + r.m.get("op") + " rep=" + r.m.get("rep") + "]"));
            if (r != null) r.note("CHECK_FAIL: " + msg);
        }
    }

    static void topo(Row r, SealEngine e) {
        String s = e.statsLine();
        Matcher m = TOPO.matcher(s);
        if (m.find()) {
            r.p("topoBuilt", m.group(1)).p("topoSingle", m.group(2)).p("topoMulti", m.group(3))
                    .p("topoComplex", m.group(4)).p("dirtyTopology", m.group(5));
        } else {
            FAILS.add("cannot parse statsLine: " + s);
            r.note("cannot parse statsLine");
        }
    }

    static int[] groupSizes(SealEngine e) {
        List<Integer> ids = e.groupIds();
        int[] out = new int[ids.size()];
        for (int i = 0; i < out.length; i++) out[i] = e.sizeOf(ids.get(i));
        Arrays.sort(out);
        return out;
    }

    static String sizesText(int[] sizes) {
        StringBuilder sb = new StringBuilder();
        for (int i = 0; i < sizes.length; i++) {
            if (i > 0) sb.append('/');
            sb.append(sizes[i]);
        }
        return sb.toString();
    }

    static int[] sorted(int... v) {
        int[] c = v.clone();
        Arrays.sort(c);
        return c;
    }

    /** Times applyChanges and records every BatchResult counter plus post-op topology counts. */
    static Row applyRow(Sink sink, String sec, String scenario, String shape, String op, int rep,
                        boolean warmup, SealEngine e, List<EngineChange> changes, String notes) {
        int a0 = e.aCount();
        long t0 = System.nanoTime();
        SealEngine.BatchResult br = e.applyChanges(changes);
        long ns = System.nanoTime() - t0;
        Row r = new Row(sec, scenario, shape, op).p("rep", rep).p("warmup", warmup ? "true" : "false")
                .p("changes", changes.size()).p("actualToggles", br.actualToggles)
                .p("ns", ns).p("ms", fms(ns))
                .p("aBefore", a0).p("aAfter", br.aAfter)
                .p("removedA", br.removedA).p("addedA", br.addedA)
                .p("splitAttempts", br.splitAttempts).p("splits", br.splits).p("merges", br.merges)
                .p("groupsAfter", br.groupsAfter)
                .p("floodRuns", br.floodRuns).p("floodVisitedCells", br.floodVisitedCells)
                .p("floodVisitedPages", br.floodVisitedPages).p("floodBulkComponents", br.floodBulkComponents)
                .p("floodBulkPages", br.floodBulkPages).p("floodComplexPages", br.floodComplexPages)
                .p("pagesRebuilt", br.pagesRebuilt).p("bDirtyGroups", br.bDirtyGroups)
                .p("fallbackFloods", br.fallbackFloods).p("fallbackUsed", br.fallbackUsed)
                .p("fallbackReason", br.fallbackReason);
        r.p("notes", notes);
        topo(r, e);
        sink.add(r);
        return r;
    }

    /**
     * verify() + currentPartition() + optional oraclePartition(). Fills verifyOk/verifyMs,
     * oracleMatch/oracleMs/currentPartitionMs, groupSizes/sizeMatch. Adds to FAILS on mismatch.
     */
    static void check(Sink sink, String sec, String scenario, String shape, String op, int rep,
                      SealEngine e, int[] expectedSizes, boolean withOracle) {
        long t0 = System.nanoTime();
        SealEngine.Verification v = e.verify();
        long t1 = System.nanoTime();
        long t2 = System.nanoTime();
        long[] cur = e.currentPartition();
        long t3 = System.nanoTime();
        boolean match = false;
        long orMs = 0;
        if (withOracle) {
            long t4 = System.nanoTime();
            long[] orc = e.oraclePartition();
            long t5 = System.nanoTime();
            match = Arrays.equals(cur, orc);
            orMs = t5 - t4;
            orc = null;
        }
        cur = null;
        int[] got = groupSizes(e);
        boolean sizeOk = true;
        Row r = new Row(sec, scenario + "_check", shape, op).p("rep", rep).p("warmup", "false")
                .p("verifyOk", v.ok)
                .p("verifyMs", fms(t1 - t0))
                .p("currentPartitionMs", fms(t3 - t2))
                .p("groupSizes", sizesText(got))
                .p("aAfter", e.aCount()).p("groupsAfter", e.activeGroups());
        if (withOracle) {
            r.p("oracleMatch", match).p("oracleMs", fms(orMs));
        } else {
            r.p("oracleMatch", "skipped");
        }
        if (expectedSizes != null) {
            int[] exp = sorted(expectedSizes);
            sizeOk = Arrays.equals(exp, got);
            r.p("sizeMatch", sizeOk);
            if (!sizeOk) r.note("expected sizes " + sizesText(exp));
        }
        if (!v.ok) r.note("verify: " + v);
        topo(r, e);
        sink.add(r);
        expect(v.ok, op + ": verify() failed", r);
        if (withOracle) expect(match, op + ": currentPartition != oraclePartition", r);
        if (expectedSizes != null) expect(sizeOk, op + ": group sizes wrong", r);
    }

    static Row aggregate(Sink sink, String sec, String scenario, String shape, String op, List<Long> nanos,
                         int aBefore, int aAfter, int groupsAfter, String notes) {
        List<Long> copy = new ArrayList<>(nanos);
        Collections.sort(copy);
        long p50 = copy.get(Math.max(0, (int) Math.ceil(0.50 * copy.size()) - 1));
        long p95 = copy.get(Math.max(0, (int) Math.ceil(0.95 * copy.size()) - 1));
        long total = 0;
        for (long n : copy) total += n;
        Row r = new Row(sec, scenario, shape, op).p("rep", "agg").p("warmup", "false")
                .p("samples", copy.size()).p("median_ms", fms(p50)).p("p50_ms", fms(p50))
                .p("p95_ms", fms(p95)).p("min_ms", fms(copy.get(0))).p("max_ms", fms(copy.get(copy.size() - 1)))
                .p("aBefore", aBefore).p("aAfter", aAfter).p("groupsAfter", groupsAfter)
                .p("notes", notes + "; totalMs=" + fms(total));
        sink.add(r);
        return r;
    }

    static long usedMB() {
        Runtime rt = Runtime.getRuntime();
        return (rt.totalMemory() - rt.freeMemory()) >> 20;
    }

    /**
     * Reads the engine's TINY_GROUP_CELLS threshold reflectively so the expected fallback counters
     * follow the engine if the threshold is tuned (no compile-time dependency on the constant).
     */
    static int tinyCells() {
        try {
            java.lang.reflect.Field f = SealEngine.class.getDeclaredField("TINY_GROUP_CELLS");
            f.setAccessible(true);
            return f.getInt(null);
        } catch (Throwable t) {
            return 4096;
        }
    }

    // ------------------------------------------------------------------
    // shape builders
    // ------------------------------------------------------------------
    static BinaryStarMap roomMap(int side, int base, int dim) {
        BinaryStarMap map = dim == 1024 ? new BinaryStarMap() : new BinaryStarMap(dim, dim, dim);
        map.resetAllPassable();
        int hi = base + side - 1;
        for (int x = base; x <= hi; x++) {
            for (int y = base; y <= hi; y++) {
                for (int z = base; z <= hi; z++) {
                    boolean shell = x == base || x == hi || y == base || y == hi || z == base || z == hi;
                    if (shell) map.setBarrier(x, y, z, true);
                }
            }
        }
        return map;
    }

    interface CellPred {
        boolean test(int x, int y, int z);
    }

    /** All-BARRIER map with exactly the predicate cells PASSABLE (so A = predicate, if star-closed). */
    static BinaryStarMap aShape(int dx, int dy, int dz, CellPred pred) {
        BinaryStarMap map = new BinaryStarMap(dx, dy, dz);
        map.resetAllBarrier(); // also initialises the barrier line summaries (raw constructor does not)
        for (int x = 0; x < dx; x++) {
            for (int y = 0; y < dy; y++) {
                for (int z = 0; z < dz; z++) {
                    if (pred.test(x, y, z)) map.setBarrier(x, y, z, false);
                }
            }
        }
        return map;
    }

    /** The archiveStressMap of EngineTestSupport (Room A 20^3 + internal wall, Room B + 8 singletons, Room C 5^3). */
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

    static boolean net4A(int x, int y, int z) {
        for (int cx : new int[]{8, 32})
            for (int cz : new int[]{8, 32})
                if (x >= cx - 4 && x <= cx + 4 && y >= 5 && y <= 11 && z >= cz - 4 && z <= cz + 4) return true;
        if (x >= 13 && x <= 27 && y >= 7 && y <= 9 && z >= 7 && z <= 9) return true;
        if (z >= 13 && z <= 27 && y >= 7 && y <= 9 && x >= 31 && x <= 33) return true;
        if (x >= 13 && x <= 27 && y >= 7 && y <= 9 && z >= 31 && z <= 33) return true;
        if (z >= 13 && z <= 27 && y >= 7 && y <= 9 && x >= 7 && x <= 9) return true;
        return false;
    }

    static boolean dumbbellA(int x, int y, int z) {
        if (x >= 4 && x <= 14 && y >= 5 && y <= 11 && z >= 4 && z <= 14) return true;
        if (x >= 26 && x <= 36 && y >= 5 && y <= 11 && z >= 4 && z <= 14) return true;
        if (x >= 15 && x <= 25 && y >= 7 && y <= 9 && z >= 7 && z <= 9) {
            return !(x == 20 && y >= 7 && y <= 9 && z >= 7 && z <= 9);
        }
        return false;
    }

    static boolean sphere9A(int x, int y, int z) {
        int dx = x - 10, dy = y - 10, dz = z - 10;
        return dx * dx + dy * dy + dz * dz <= 81;
    }

    static boolean pipeBand(int v) {
        int o = v & 15;
        return (o >= 1 && o <= 3) || (o >= 6 && o <= 8) || (o >= 11 && o <= 13);
    }

    static boolean pipe3x3A(int x, int y, int z) {
        return z >= 1 && z <= 62 && pipeBand(x) && pipeBand(y);
    }

    /**
     * 3x3 pipe grid + a header "cross-strip" plate at z=40..42: for every pipe-band row the whole
     * x=1..62 is passable, and for every pipe-band column the whole y=1..62 is passable. This is
     * still star-closed (every line run is bounded by barriers on both sides) and it connects all
     * 144 pipes into one A group of 85,968 cells, while z-pages 0,1,3 keep 9 local comps each.
     */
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

    // ------------------------------------------------------------------
    // generic room scenario (shell200, shell64, shell128, box32, box16)
    // ------------------------------------------------------------------
    /**
     * Baseline (fresh maps x buildReps), shadow break/repair, interior A-1/A+1, optional full-wall
     * true split + door bridge, with warm cycles. {@code huge} = 200^3: full oracle only on the key
     * states, not every intermediate check, to keep the run bounded.
     */
    static void roomScenario(Sink sink, String sec, String shape, int side, int base, int dim,
                             int buildReps, int warmCycles, boolean doBoundary, boolean doSplit,
                             int splitWarmups, int splitReps, boolean huge) {
        String S = "room";
        int inner = side - 2;
        int a0 = inner * inner * inner;
        int cx = base + side / 2; // room centre; also the middle of the face to break
        int breakShadow = inner;
        int tinyThreshold = tinyCells();
        // A group whose surviving A count is below TINY_GROUP_CELLS uses the cell-level floodPlain fallback.
        boolean breakFallback = (long) a0 - breakShadow < tinyThreshold;
        boolean interiorFallback = (long) a0 - 1 < tinyThreshold;
        int[] expBase = {a0};
        int[] expBreak = {a0 - breakShadow};

        SealEngine keep = null;
        for (int rep = 0; rep < buildReps; rep++) {
            long t0 = System.nanoTime();
            BinaryStarMap map = roomMap(side, base, dim);
            long t1 = System.nanoTime();
            sink.add(new Row(sec, "baseline", shape, "map_fill").p("rep", rep).p("warmup", rep == 0 ? "true" : "false")
                    .p("ns", t1 - t0).p("ms", fms(t1 - t0)));
            SealEngine e = new SealEngine(map);
            long b0 = System.nanoTime();
            e.rebuildIndexFromMap();
            long b1 = System.nanoTime();
            Row br = new Row(sec, "baseline", shape, "baseline_build").p("rep", rep).p("warmup", rep == 0 ? "true" : "false")
                    .p("ns", b1 - b0).p("ms", fms(b1 - b0)).p("aBefore", 0).p("aAfter", e.aCount())
                    .p("groupsAfter", e.activeGroups());
            topo(br, e);
            sink.add(br);
            expect(e.aCount() == a0 && e.activeGroups() == 1, "baseline A=" + e.aCount() + " groups=" + e.activeGroups(), br);
            if (rep == 0) {
                keep = e;
                System.gc();
                sink.add(new Row(sec, "baseline", shape, "heap_after_gc").p("rep", rep).p("warmup", "false")
                        .p("heapUsedMB", usedMB()).p("notes", "memory-ish: Runtime used after System.gc(); not a footprint measurement"));
                // B: isOpen baseline (verdict seeded by rebuild)
                long o0 = System.nanoTime();
                boolean open0 = e.isOpen(e.groupIds().get(0));
                long o1 = System.nanoTime();
                sink.add(new Row(sec, "b_deferred", shape, "isopen_baseline_cold").p("rep", 0).p("warmup", "false")
                        .p("ns", o1 - o0).p("ms", fms(o1 - o0))
                        .p("notes", "open=" + open0 + " verdictCached=" + e.verdictCached(e.groupIds().get(0))));
                long o2 = System.nanoTime();
                e.isOpen(e.groupIds().get(0));
                long o3 = System.nanoTime();
                sink.add(new Row(sec, "b_deferred", shape, "isopen_baseline_cached").p("rep", 0).p("warmup", "false")
                        .p("ns", o3 - o2).p("ms", fms(o3 - o2)).p("notes", "cached verdict"));
                if (doBoundary) {
                    long d0 = System.nanoTime();
                    SealEngine.Boundary bd = e.boundaryOf(e.groupIds().get(0));
                    long d1 = System.nanoTime();
                    sink.add(new Row(sec, "b_deferred", shape, "boundary_of_baseline").p("rep", 0).p("warmup", "false")
                            .p("ns", d1 - d0).p("ms", fms(d1 - d0)).p("notes",
                                    "size=" + bd.size + " barrier=" + bd.barrier + " passable=" + bd.passable));
                    long d2 = System.nanoTime();
                    SealEngine.Boundary bd2 = e.boundaryOf(e.groupIds().get(0));
                    long d3 = System.nanoTime();
                    sink.add(new Row(sec, "b_deferred", shape, "boundary_of_baseline_repeat").p("rep", 1).p("warmup", "false")
                            .p("ns", d3 - d2).p("ms", fms(d3 - d2)).p("notes",
                                    "size=" + bd2.size + " barrier=" + bd2.barrier + " passable=" + bd2.passable));
                    bd = null;
                    bd2 = null;
                }
            } else {
                // additional measured shadow cycles on fresh baselines
                Row rb = applyRow(sink, sec, "shadow", shape, "shadow_break", rep, false, e,
                        List.of(EngineChange.passable(base, cx, cx)), null);
                expect(rb.num("removedA") == breakShadow && rb.num("splits") == 0 && rb.num("groupsAfter") == 1,
                        "break counters removed=" + rb.num("removedA") + " splits=" + rb.num("splits"), rb);
                Row rr = applyRow(sink, sec, "shadow", shape, "shadow_repair", rep, false, e,
                        List.of(EngineChange.barrier(base, cx, cx)), null);
                expect(rr.num("addedA") == breakShadow && rr.num("merges") == 1 && rr.num("floodRuns") == 0
                        && rr.num("pagesRebuilt") == 0, "repair counters", rr);
            }
        }

        SealEngine e = keep;
        check(sink, sec, "baseline", shape, "baseline_check", 0, e, expBase, true);

        // ---- first break on the warm engine
        Row b = applyRow(sink, sec, "shadow", shape, "shadow_break", 0, false, e,
                List.of(EngineChange.passable(base, cx, cx)), "face-centre shell barrier -> shadow column of " + breakShadow + " A cells");
        expect(b.num("removedA") == breakShadow && b.num("addedA") == 0 && b.num("splits") == 0
                && b.num("groupsAfter") == 1 && b.num("floodRuns") == 1
                && b.num("fallbackFloods") == (breakFallback ? 1 : 0),
                "shadow break counters (fallback expected=" + breakFallback + ", TINY=" + tinyThreshold + ")", b);
        int g = e.groupIds().get(0);
        long io0 = System.nanoTime();
        boolean openAfterBreak = e.isOpen(g);
        long io1 = System.nanoTime();
        sink.add(new Row(sec, "b_deferred", shape, "isopen_after_break").p("rep", 0).p("warmup", "false")
                .p("ns", io1 - io0).p("ms", fms(io1 - io0))
                .p("notes", "open=" + openAfterBreak + " verdictCached=" + e.verdictCached(g)));
        long io2 = System.nanoTime();
        e.isOpen(g);
        long io3 = System.nanoTime();
        sink.add(new Row(sec, "b_deferred", shape, "isopen_after_break_cached").p("rep", 0).p("warmup", "false")
                .p("ns", io3 - io2).p("ms", fms(io3 - io2)).p("notes", "cached verdict"));
        if (doBoundary) {
            long d0 = System.nanoTime();
            SealEngine.Boundary bd = e.boundaryOf(g);
            long d1 = System.nanoTime();
            sink.add(new Row(sec, "b_deferred", shape, "boundary_of_after_break").p("rep", 0).p("warmup", "false")
                    .p("ns", d1 - d0).p("ms", fms(d1 - d0)).p("notes",
                            "size=" + bd.size + " barrier=" + bd.barrier + " passable=" + bd.passable));
            bd = null;
            long d2 = System.nanoTime();
            SealEngine.Boundary bd2 = e.boundaryOf(g);
            long d3 = System.nanoTime();
            sink.add(new Row(sec, "b_deferred", shape, "boundary_of_after_break_repeat").p("rep", 1).p("warmup", "false")
                    .p("ns", d3 - d2).p("ms", fms(d3 - d2)).p("notes",
                            "size=" + bd2.size + " barrier=" + bd2.barrier + " passable=" + bd2.passable));
            bd2 = null;
        }
        check(sink, sec, "shadow", shape, "break_check", 0, e, expBreak, true);

        Row rp = applyRow(sink, sec, "shadow", shape, "shadow_repair", 0, false, e,
                List.of(EngineChange.barrier(base, cx, cx)), "restore the face-centre barrier; " + breakShadow + " shadow cells return as A");
        expect(rp.num("addedA") == breakShadow && rp.num("removedA") == 0 && rp.num("floodRuns") == 0
                && rp.num("pagesRebuilt") == 0 && rp.num("groupsAfter") == 1, "shadow repair counters", rp);
        check(sink, sec, "shadow", shape, "repair_check", 0, e, expBase, true);

        // ---- warm break/repair cycles (steady state)
        for (int rep = 1; rep <= warmCycles; rep++) {
            Row wb = applyRow(sink, sec, "shadow", shape, "shadow_break", rep, false, e,
                    List.of(EngineChange.passable(base, cx, cx)), "steady-state cycle after repair");
            expect(wb.num("removedA") == breakShadow && wb.num("splits") == 0 && wb.num("groupsAfter") == 1,
                    "warm break counters", wb);
            Row wr = applyRow(sink, sec, "shadow", shape, "shadow_repair", rep, false, e,
                    List.of(EngineChange.barrier(base, cx, cx)), "steady-state cycle");
            expect(wr.num("addedA") == breakShadow && wr.num("floodRuns") == 0 && wr.num("pagesRebuilt") == 0,
                    "warm repair counters", wr);
        }

        // ---- single interior A-1 (non-root; 1.1 has no root), 3 reps with restore
        for (int rep = 0; rep < 3; rep++) {
            Row im = applyRow(sink, sec, "interior", shape, "interior_a_minus_1", rep, false, e,
                    List.of(EngineChange.barrier(cx, cx, cx)), "single interior A-1 at room centre (non-representative cell)");
            expect(im.num("removedA") == 1 && im.num("splits") == 0 && im.num("groupsAfter") == 1 && im.num("floodRuns") == 1
                    && im.num("fallbackFloods") == (interiorFallback ? 1 : 0),
                    "interior A-1 counters (fallback expected=" + interiorFallback + ", TINY=" + tinyThreshold + ")", im);
            if (rep == 0) check(sink, sec, "interior", shape, "interior_a_minus_1_check", 0, e,
                    new int[]{a0 - 1}, !huge);
            Row ip = applyRow(sink, sec, "interior", shape, "interior_a_plus_1", rep, false, e,
                    List.of(EngineChange.passable(cx, cx, cx)), "restore the interior cell");
            expect(ip.num("addedA") == 1 && ip.num("merges") == 1 && ip.num("floodRuns") == 0 && ip.num("pagesRebuilt") == 0,
                    "interior A+1 counters", ip);
            if (rep == 0) check(sink, sec, "interior", shape, "interior_a_plus_1_check", 0, e,
                    new int[]{a0}, !huge);
        }

        // ---- full-wall true split + single-cell door bridge + wall restore merge
        if (doSplit) {
            int sx = cx;
            int lo = base + 1, hi = base + side - 2;
            List<EngineChange> wall = new ArrayList<>();
            for (int y = lo; y <= hi; y++)
                for (int z = lo; z <= hi; z++) wall.add(EngineChange.barrier(sx, y, z));
            List<EngineChange> wallRestore = new ArrayList<>();
            for (EngineChange c : wall) wallRestore.add(EngineChange.passable(c.x, c.y, c.z));
            int left = (sx - lo) * inner * inner;
            int right = (hi - sx) * inner * inner;
            int[] expSplit = {left, right};
            int[] expDoor = {left + right + 1};
            int totalCycles = splitWarmups + splitReps;
            for (int rep = 0; rep < totalCycles; rep++) {
                boolean warm = rep < splitWarmups;
                Row sp = applyRow(sink, sec, "true_split", shape, "true_split_wall", rep, warm, e, wall,
                        "full interior separator plane x=" + sx + " (" + wall.size() + " barrier cells) -> 2 huge components");
                expect(sp.num("removedA") == wall.size() && sp.num("splits") == 1 && sp.num("splitAttempts") == 1
                        && sp.num("groupsAfter") == 2 && sp.num("fallbackFloods") == 0, "true split counters", sp);
                boolean firstMeasured = !warm && rep == splitWarmups;
                boolean lastCycle = rep == totalCycles - 1;
                if (!warm) {
                    check(sink, sec, "true_split", shape, "split_check", rep, e, expSplit, !huge || firstMeasured);
                }
                if (huge && firstMeasured) {
                    System.gc(); // diagnostic rebuild is measured on a quiet heap (not a clean-process baseline)
                    long d0 = System.nanoTime();
                    e.rebuildIndexFromMap();
                    long d1 = System.nanoTime();
                    Row diag = new Row(sec, "diagnostic", shape, "rebuild_index_on_split_state").p("rep", rep).p("warmup", "false")
                            .p("ns", d1 - d0).p("ms", fms(d1 - d0)).p("aBefore", a0 - wall.size()).p("aAfter", e.aCount())
                            .p("groupsAfter", e.activeGroups())
                            .p("notes", "diagnostic: rebuildIndexFromMap() on the already-split map (not an engine edit path); compare with split cost");
                    topo(diag, e);
                    sink.add(diag);
                    expect(e.aCount() == a0 - wall.size() && e.activeGroups() == 2, "diagnostic rebuild state", diag);
                    check(sink, sec, "diagnostic", shape, "rebuild_on_split_check", rep, e, expSplit, false);
                }

                // Open a 1-cell door in the wall centre: A+1 bridges both groups (2 merges).
                Row od = applyRow(sink, sec, "true_split", shape, "door_open_merge", rep, warm, e,
                        List.of(EngineChange.passable(sx, cx, cx)), "1-cell door in wall centre: A+1, merges 2 huge groups");
                expect(od.num("addedA") == 1 && od.num("merges") == 2 && od.num("floodRuns") == 0
                        && od.num("pagesRebuilt") == 0 && od.num("groupsAfter") == 1, "door open counters", od);
                if (!warm && firstMeasured) {
                    check(sink, sec, "true_split", shape, "door_open_check", rep, e, expDoor, false);
                }

                // Close the door: single A-1 that truly splits the 7.7M group again (full flood).
                Row cd = applyRow(sink, sec, "true_split", shape, "door_close_split", rep, warm, e,
                        List.of(EngineChange.barrier(sx, cx, cx)), "1-cell A-1 that truly splits the huge group -> full flood");
                expect(cd.num("removedA") == 1 && cd.num("splits") == 1 && cd.num("groupsAfter") == 2, "door close counters", cd);
                if (!warm) {
                    check(sink, sec, "true_split", shape, "door_close_check", rep, e, expSplit, !huge || firstMeasured);
                }

                // Restore the whole wall: A+ wall.size()-1 (door cell is already A) merges the 2 huge groups.
                Row mr = applyRow(sink, sec, "true_split", shape, "wall_restore_merge", rep, warm, e, wallRestore,
                        "restore the whole wall: " + wall.size() + " new A cells merge the 2 huge groups");
                expect(mr.num("addedA") == wall.size() && mr.num("floodRuns") == 0 && mr.num("pagesRebuilt") == 0
                        && mr.num("groupsAfter") == 1 && mr.num("aAfter") == a0, "wall restore counters", mr);
                if (!warm) {
                    check(sink, sec, "true_split", shape, "restore_check", rep, e, expBase, !huge || lastCycle);
                }
            }
        }
    }

    // ------------------------------------------------------------------
    // 200^3 extras: batch of 256 top-face barriers
    // ------------------------------------------------------------------
    /**
     * batch_wall-like workload on 200^3: remove a 16x16 patch (256) of top-face shell barriers in one
     * batch (each creates a 198-cell shadow column -> 50,688 A removed), then restore the 256 barriers
     * (A+ 50,688 cells). This mirrors the 1.0 kernel "batch_wall K=256 remove/restore" reference.
     */
    static void sectionBatch256(Sink sink, String sideName, SealEngine e, int side, String sec, String shape) {
        List<EngineChange> open = new ArrayList<>();
        for (int x = 50; x <= 65; x++)
            for (int z = 50; z <= 65; z++) open.add(EngineChange.passable(x, 0, z));
        List<EngineChange> close = new ArrayList<>();
        for (int x = 50; x <= 65; x++)
            for (int z = 50; z <= 65; z++) close.add(EngineChange.barrier(x, 0, z));
        int shadow = (side - 2) * open.size();
        int a0 = (side - 2) * (side - 2) * (side - 2);
        // warmup cycle
        Row wb = applyRow(sink, sec, "batch256", shape, "batch256_break", 0, true, e, open, "warmup: remove 16x16 top-face shell barriers (256 -> 50,688 A lost)");
        expect(wb.num("removedA") == shadow && wb.num("splits") == 0 && wb.num("groupsAfter") == 1 && wb.num("floodRuns") == 1,
                "batch256 warmup break", wb);
        Row wr = applyRow(sink, sec, "batch256", shape, "batch256_repair", 0, true, e, close, "warmup: restore the 256 top-face barriers");
        expect(wr.num("addedA") == shadow && wr.num("pagesRebuilt") == 0 && wr.num("floodRuns") == 0 && wr.num("groupsAfter") == 1,
                "batch256 warmup repair", wr);
        for (int rep = 1; rep <= 2; rep++) {
            Row b = applyRow(sink, sec, "batch256", shape, "batch256_break", rep, false, e, open,
                    "256 top-face barrier cells set passable -> 256 shadow columns of " + (side - 2) + " = " + shadow + " A removed");
            expect(b.num("removedA") == shadow && b.num("splits") == 0 && b.num("groupsAfter") == 1
                    && b.num("floodRuns") == 1 && b.num("fallbackFloods") == 0, "batch256 break counters", b);
            if (rep == 1) check(sink, sec, "batch256", shape, "batch256_break_check", rep, e, new int[]{a0 - shadow}, false);
            Row r = applyRow(sink, sec, "batch256", shape, "batch256_repair", rep, false, e, close,
                    "restore the 256 barriers: A+ " + shadow + " cells merge into the single group; must not run floods or rebuild pages");
            expect(r.num("addedA") == shadow && r.num("floodRuns") == 0 && r.num("pagesRebuilt") == 0
                    && r.num("groupsAfter") == 1 && r.num("aAfter") == a0, "batch256 repair counters", r);
            if (rep == 2) check(sink, sec, "batch256", shape, "batch256_restore_check", rep, e, new int[]{a0}, false);
        }
    }

    static void sectionBatch256Fresh(Sink sink) {
        String sec = "batch256";
        String shape = "shell200@1024^3(base0)";
        BinaryStarMap map = roomMap(200, 0, 1024);
        SealEngine e = new SealEngine(map);
        long b0 = System.nanoTime();
        e.rebuildIndexFromMap();
        long b1 = System.nanoTime();
        Row br = new Row(sec, "baseline", shape, "baseline_build").p("rep", 0).p("warmup", "true")
                .p("ns", b1 - b0).p("ms", fms(b1 - b0)).p("aBefore", 0).p("aAfter", e.aCount()).p("groupsAfter", e.activeGroups());
        topo(br, e);
        sink.add(br);
        expect(e.aCount() == 7762392L && e.activeGroups() == 1, "batch256 baseline", br);
        e.isOpen(e.groupIds().get(0));
        sectionBatch256(sink, shape, e, 200, sec, shape);
    }

    // ------------------------------------------------------------------
    // main sections
    // ------------------------------------------------------------------
    static void section200(Sink sink) {
        String sec = "200_shell";
        String shape = "shell200@1024^3(base0)";
        roomScenario(sink, sec, shape, 200, 0, 1024, 3, 4, true, true, 1, 2, true);
    }

    static void sectionShell64(Sink sink) {
        roomScenario(sink, "shell64", "shell64@80^3(base8)", 64, 8, 80, 3, 4, true, true, 1, 2, false);
    }

    static void sectionShell128(Sink sink) {
        roomScenario(sink, "shell128", "shell128@144^3(base8)", 128, 8, 144, 3, 3, true, true, 1, 1, false);
    }

    static void sectionBox32(Sink sink) {
        roomScenario(sink, "box32", "box32@48^3(base0,outer34)", 34, 0, 48, 3, 4, false, true, 1, 2, false);
    }

    static void sectionBox16(Sink sink) {
        roomScenario(sink, "box16", "box16@32^3(base0,outer18)", 18, 0, 32, 3, 4, false, false, 0, 0, false);
    }

    /** box10: 16^3 domain, outer 12, interior 10^3=1000 A in one page; 1.0 baseline 0.45 ms. */
    static void sectionBox10(Sink sink) {
        roomScenario(sink, "box10", "box10@16^3(base0,outer12)", 12, 0, 16, 3, 4, false, false, 0, 0, false);
    }

    /** net4: 4 rooms ring, A=2808, 9 pages, 1 group (fallback iff survivors < TINY_GROUP_CELLS). */
    static void sectionNet4(Sink sink) {
        String sec = "net4";
        String shape = "net4@48x16x48";
        int[] exp = {2808};
        int tiny = tinyCells();
        boolean aMinusFallback = 2807 < tiny;
        for (int rep = 0; rep < 3; rep++) {
            BinaryStarMap map = aShape(48, 16, 48, V11Bench::net4A);
            SealEngine e = new SealEngine(map);
            long b0 = System.nanoTime();
            e.rebuildIndexFromMap();
            long b1 = System.nanoTime();
            Row br = new Row(sec, "baseline", shape, "baseline_build").p("rep", rep).p("warmup", rep == 0 ? "true" : "false")
                    .p("ns", b1 - b0).p("ms", fms(b1 - b0)).p("aBefore", 0).p("aAfter", e.aCount()).p("groupsAfter", e.activeGroups());
            topo(br, e);
            sink.add(br);
            expect(e.aCount() == 2808 && e.activeGroups() == 1, "net4 baseline A=" + e.aCount() + " groups=" + e.activeGroups(), br);
            if (rep == 0) {
                System.gc();
                sink.add(new Row(sec, "baseline", shape, "heap_after_gc").p("rep", 0).p("warmup", "false").p("heapUsedMB", usedMB())
                        .p("notes", "memory-ish: Runtime used after System.gc()"));
                check(sink, sec, "baseline", shape, "baseline_check", 0, e, exp, true);
                for (int i = 0; i < 3; i++) {
                    Row im = applyRow(sink, sec, "interior", shape, "interior_a_minus_1", i, false, e,
                            List.of(EngineChange.barrier(20, 8, 8)), "corridor cell A-1 (fallback expected=" + aMinusFallback + ", TINY=" + tiny + ")");
                    expect(im.num("removedA") == 1 && im.num("splits") == 0 && im.num("groupsAfter") == 1
                            && im.num("fallbackFloods") == (aMinusFallback ? 1 : 0), "net4 A-1 counters", im);
                    if (i == 0) check(sink, sec, "interior", shape, "interior_a_minus_1_check", i, e, new int[]{2807}, true);
                    Row ip = applyRow(sink, sec, "interior", shape, "interior_a_plus_1", i, false, e,
                            List.of(EngineChange.passable(20, 8, 8)), "restore corridor cell");
                    expect(ip.num("addedA") == 1 && ip.num("merges") == 1 && ip.num("floodRuns") == 0, "net4 A+1 counters", ip);
                    if (i == 0) check(sink, sec, "interior", shape, "interior_a_plus_1_check", i, e, exp, true);
                }
            }
        }
    }

    /** dumbbell: 2 rooms + 3x3 corridor with a 9-cell plug; 2 groups of 892. */
    static void sectionDumbbell(Sink sink) {
        String sec = "dumbbell";
        String shape = "dumbbell@48x16x32";
        int[] exp2 = {892, 892};
        int[] exp1 = {1793};
        int tiny = tinyCells();
        boolean plugInFallback = 1784 < tiny;
        List<EngineChange> plugOut = new ArrayList<>();
        List<EngineChange> plugIn = new ArrayList<>();
        for (int y = 7; y <= 9; y++)
            for (int z = 7; z <= 9; z++) {
                plugOut.add(EngineChange.passable(20, y, z));
                plugIn.add(EngineChange.barrier(20, y, z));
            }
        for (int rep = 0; rep < 3; rep++) {
            BinaryStarMap map = aShape(48, 16, 32, V11Bench::dumbbellA);
            SealEngine e = new SealEngine(map);
            long b0 = System.nanoTime();
            e.rebuildIndexFromMap();
            long b1 = System.nanoTime();
            Row br = new Row(sec, "baseline", shape, "baseline_build").p("rep", rep).p("warmup", rep == 0 ? "true" : "false")
                    .p("ns", b1 - b0).p("ms", fms(b1 - b0)).p("aBefore", 0).p("aAfter", e.aCount()).p("groupsAfter", e.activeGroups());
            topo(br, e);
            sink.add(br);
            expect(e.aCount() == 1784 && e.activeGroups() == 2, "dumbbell baseline A=" + e.aCount() + " groups=" + e.activeGroups(), br);
            if (rep == 0) {
                System.gc();
                sink.add(new Row(sec, "baseline", shape, "heap_after_gc").p("rep", 0).p("warmup", "false").p("heapUsedMB", usedMB())
                        .p("notes", "memory-ish: Runtime used after System.gc()"));
                check(sink, sec, "baseline", shape, "baseline_check", 0, e, exp2, true);
                Row po = applyRow(sink, sec, "plug", shape, "plug_remove_A_plus_9", 0, false, e, plugOut,
                        "remove the 9-cell plug: 2 groups -> 1 (A+9, no flood, no page rebuild)");
                expect(po.num("addedA") == 9 && po.num("floodRuns") == 0 && po.num("pagesRebuilt") == 0
                        && po.num("groupsAfter") == 1, "plug out counters", po);
                check(sink, sec, "plug", shape, "plug_out_check", 0, e, exp1, true);
                Row pi = applyRow(sink, sec, "plug", shape, "plug_restore_A_minus_9", 0, false, e, plugIn,
                        "restore the 9-cell plug: 1 group -> 2 (fallback expected=" + plugInFallback + ", TINY=" + tiny + ")");
                expect(pi.num("removedA") == 9 && pi.num("splits") == 1 && pi.num("groupsAfter") == 2
                        && pi.num("fallbackFloods") == (plugInFallback ? 1 : 0), "plug in counters", pi);
                check(sink, sec, "plug", shape, "plug_in_check", 0, e, exp2, true);
                for (int i = 1; i <= 3; i++) {
                    applyRow(sink, sec, "plug", shape, "plug_remove_A_plus_9", i, false, e, plugOut, "steady-state cycle");
                    Row p2 = applyRow(sink, sec, "plug", shape, "plug_restore_A_minus_9", i, false, e, plugIn, "steady-state cycle");
                    expect(p2.num("splits") == 1 && p2.num("groupsAfter") == 2, "plug cycle counters", p2);
                }
            }
        }
    }

    /** sphere9: curved A in 32^3, A=3071, one group (fallback iff survivors < TINY_GROUP_CELLS). */
    static void sectionSphere9(Sink sink) {
        String sec = "sphere9";
        String shape = "sphere9@32^3";
        int[] exp = {3071};
        int tiny = tinyCells();
        boolean aMinusFallback = 3070 < tiny;
        for (int rep = 0; rep < 3; rep++) {
            BinaryStarMap map = aShape(32, 32, 32, V11Bench::sphere9A);
            SealEngine e = new SealEngine(map);
            long b0 = System.nanoTime();
            e.rebuildIndexFromMap();
            long b1 = System.nanoTime();
            Row br = new Row(sec, "baseline", shape, "baseline_build").p("rep", rep).p("warmup", rep == 0 ? "true" : "false")
                    .p("ns", b1 - b0).p("ms", fms(b1 - b0)).p("aBefore", 0).p("aAfter", e.aCount()).p("groupsAfter", e.activeGroups());
            topo(br, e);
            sink.add(br);
            expect(e.aCount() == 3071 && e.activeGroups() == 1, "sphere baseline A=" + e.aCount() + " groups=" + e.activeGroups(), br);
            if (rep == 0) {
                System.gc();
                sink.add(new Row(sec, "baseline", shape, "heap_after_gc").p("rep", 0).p("warmup", "false").p("heapUsedMB", usedMB())
                        .p("notes", "memory-ish: Runtime used after System.gc()"));
                check(sink, sec, "baseline", shape, "baseline_check", 0, e, exp, true);
                for (int i = 0; i < 3; i++) {
                    Row im = applyRow(sink, sec, "interior", shape, "interior_a_minus_1", i, false, e,
                            List.of(EngineChange.barrier(10, 10, 10)), "sphere centre A-1 (fallback expected=" + aMinusFallback + ", TINY=" + tiny + ")");
                    expect(im.num("removedA") == 1 && im.num("splits") == 0 && im.num("groupsAfter") == 1
                            && im.num("fallbackFloods") == (aMinusFallback ? 1 : 0), "sphere A-1 counters", im);
                    if (i == 0) check(sink, sec, "interior", shape, "interior_a_minus_1_check", i, e, new int[]{3070}, true);
                    Row ip = applyRow(sink, sec, "interior", shape, "interior_a_plus_1", i, false, e,
                            List.of(EngineChange.passable(10, 10, 10)), "restore sphere centre");
                    expect(ip.num("addedA") == 1 && ip.num("merges") == 1 && ip.num("floodRuns") == 0, "sphere A+1 counters", ip);
                    if (i == 0) check(sink, sec, "interior", shape, "interior_a_plus_1_check", i, e, exp, true);
                }
            }
        }
    }

    /** Synthetic 3x3 pipe grid (9 local comps per page, 144 tiny groups of 558 A). */
    static void sectionPipeGrid(Sink sink) {
        String sec = "pipe_grid_3x3";
        String shape = "syn_pipe_grid_3x3@64^3(caps@z0,z63)";
        int[] exp = new int[144];
        Arrays.fill(exp, 558);
        List<EngineChange> cut = new ArrayList<>();
        List<EngineChange> uncut = new ArrayList<>();
        for (int x = 1; x <= 3; x++)
            for (int y = 1; y <= 3; y++) {
                cut.add(EngineChange.barrier(x, y, 5));
                uncut.add(EngineChange.passable(x, y, 5));
            }
        // expSingle: 143 untouched pipes of 558 + one pipe with one cell removed (557).
        int[] expSingle = new int[144];
        expSingle[0] = 557;
        for (int i = 1; i < 144; i++) expSingle[i] = 558;
        // expCut: 143 untouched pipes of 558 + one cut pipe split into 36 (z=1..4) and 513 (z=6..62) = 145 groups.
        int[] expCut = new int[145];
        expCut[0] = 36;
        expCut[1] = 513;
        for (int i = 2; i < 145; i++) expCut[i] = 558;
        int tiny = tinyCells();
        // 557/549 are the surviving A counts of the edited 558-cell pipe; they are maintained
        // (page topology, these pages are COMPLEX: 9 local comps) iff >= TINY_GROUP_CELLS.
        boolean singleFallback = 557 < tiny;
        boolean cutFallback = 549 < tiny;
        for (int rep = 0; rep < 3; rep++) {
            BinaryStarMap map = aShape(64, 64, 64, V11Bench::pipe3x3A);
            SealEngine e = new SealEngine(map);
            long b0 = System.nanoTime();
            e.rebuildIndexFromMap();
            long b1 = System.nanoTime();
            Row br = new Row(sec, "baseline", shape, "baseline_build").p("rep", rep).p("warmup", rep == 0 ? "true" : "false")
                    .p("ns", b1 - b0).p("ms", fms(b1 - b0)).p("aBefore", 0).p("aAfter", e.aCount()).p("groupsAfter", e.activeGroups());
            topo(br, e);
            sink.add(br);
            expect(e.aCount() == 80352 && e.activeGroups() == 144, "pipe grid baseline A=" + e.aCount() + " groups=" + e.activeGroups(), br);
            if (rep == 0) {
                System.gc();
                sink.add(new Row(sec, "baseline", shape, "heap_after_gc").p("rep", 0).p("warmup", "false").p("heapUsedMB", usedMB())
                        .p("notes", "memory-ish: Runtime used after System.gc()"));
                check(sink, sec, "baseline", shape, "baseline_check", 0, e, exp, true);
                for (int i = 0; i < 3; i++) {
                    Row im = applyRow(sink, sec, "interior", shape, "interior_a_minus_1", i, false, e,
                            List.of(EngineChange.barrier(1, 1, 5)), "single pipe cell A-1 (fallback expected=" + singleFallback + ", TINY=" + tiny + ")");
                    if (singleFallback) {
                        expect(im.num("removedA") == 1 && im.num("splits") == 0 && im.num("groupsAfter") == 144
                                && im.num("fallbackFloods") == 1 && im.num("pagesRebuilt") == 0 && im.num("topoBuilt") == 0,
                                "pipe grid A-1 counters (tiny fallback)", im);
                    } else {
                        expect(im.num("removedA") == 1 && im.num("splits") == 0 && im.num("groupsAfter") == 144
                                && im.num("fallbackFloods") == 0 && im.num("floodRuns") == 1,
                                "pipe grid A-1 counters (advanced flood over COMPLEX pages)", im);
                    }
                    if (i == 0) check(sink, sec, "interior", shape, "interior_a_minus_1_check", i, e, expSingle, true);
                    Row ip = applyRow(sink, sec, "interior", shape, "interior_a_plus_1", i, false, e,
                            List.of(EngineChange.passable(1, 1, 5)), "restore pipe cell");
                    expect(ip.num("addedA") == 1 && ip.num("merges") == 1 && ip.num("floodRuns") == 0 && ip.num("pagesRebuilt") == 0,
                            "pipe grid A+1 counters", ip);
                    if (i == 0) check(sink, sec, "interior", shape, "interior_a_plus_1_check", i, e, exp, true);
                }
                // cut one whole 3x3 pipe cross-section: small true split in a tiny group
                Row c = applyRow(sink, sec, "split", shape, "pipe_cross_section_cut", 0, false, e, cut,
                        "remove a full 3x3 cross-section at z=5: one pipe (558) splits into 36 + 513 (fallback expected=" + cutFallback + ", TINY=" + tiny + ")");
                if (cutFallback) {
                    expect(c.num("removedA") == 9 && c.num("splits") == 1 && c.num("groupsAfter") == 145
                            && c.num("fallbackFloods") == 1 && c.num("pagesRebuilt") == 0, "pipe cut counters (tiny fallback)", c);
                } else {
                    expect(c.num("removedA") == 9 && c.num("splits") == 1 && c.num("groupsAfter") == 145
                            && c.num("fallbackFloods") == 0 && c.num("floodComplexPages") >= 1, "pipe cut counters (advanced flood over COMPLEX pages)", c);
                }
                check(sink, sec, "split", shape, "pipe_cut_check", 0, e, expCut, true);
                Row u = applyRow(sink, sec, "split", shape, "pipe_cross_section_restore", 0, false, e, uncut,
                        "restore the cross-section: A+9 creates a 9-cell bridge (merges=2: stub + main)");
                expect(u.num("addedA") == 9 && u.num("merges") == 2 && u.num("floodRuns") == 0 && u.num("pagesRebuilt") == 0,
                        "pipe restore counters", u);
                check(sink, sec, "split", shape, "pipe_restore_check", 0, e, exp, true);
            }
        }
    }

    /**
     * Synthetic 3x3 pipe grid + header cross-strip plate: one big group (A=85968) spanning 64 pages,
     * 48 of which have 9 local components (COMPLEX) and 16 single-cavity header pages -> exercises
     * the complex page per-cell flood path with a large group.
     */
    static void sectionManifold(Sink sink) {
        String sec = "pipe_manifold_3x3";
        String shape = "syn_pipe_manifold_3x3@64^3";
        int a0 = 85968;
        int[] expBase = {a0};
        List<EngineChange> cut = new ArrayList<>();
        List<EngineChange> uncut = new ArrayList<>();
        for (int x = 1; x <= 3; x++)
            for (int y = 1; y <= 3; y++) {
                cut.add(EngineChange.barrier(x, y, 5));
                uncut.add(EngineChange.passable(x, y, 5));
            }
        int[] expCut = {36, a0 - 9 - 36};
        for (int rep = 0; rep < 3; rep++) {
            BinaryStarMap map = aShape(64, 64, 64, V11Bench::manifoldA);
            SealEngine e = new SealEngine(map);
            long b0 = System.nanoTime();
            e.rebuildIndexFromMap();
            long b1 = System.nanoTime();
            Row br = new Row(sec, "baseline", shape, "baseline_build").p("rep", rep).p("warmup", rep == 0 ? "true" : "false")
                    .p("ns", b1 - b0).p("ms", fms(b1 - b0)).p("aBefore", 0).p("aAfter", e.aCount()).p("groupsAfter", e.activeGroups());
            topo(br, e);
            sink.add(br);
            if (rep == 0) {
                System.out.println("  [manifold] baseline A=" + e.aCount() + " groups=" + e.activeGroups() + " " + e.statsLine());
            }
            expect(e.aCount() == a0 && e.activeGroups() == 1, "manifold baseline A=" + e.aCount() + " groups=" + e.activeGroups(), br);
            if (rep == 0) {
                System.gc();
                sink.add(new Row(sec, "baseline", shape, "heap_after_gc").p("rep", 0).p("warmup", "false").p("heapUsedMB", usedMB())
                        .p("notes", "memory-ish: Runtime used after System.gc()"));
                check(sink, sec, "baseline", shape, "baseline_check", 0, e, expBase, true);
                // single cell A-1 inside a complex page (z page 0); small local traversal
                for (int i = 0; i < 3; i++) {
                    Row im = applyRow(sink, sec, "interior", shape, "interior_a_minus_1", i, false, e,
                            List.of(EngineChange.barrier(1, 1, 5)), "single pipe cell A-1 in a 9-component COMPLEX page");
                    expect(im.num("removedA") == 1 && im.num("splits") == 0 && im.num("groupsAfter") == 1
                            && im.num("fallbackFloods") == 0, "manifold A-1 counters", im);
                    if (i == 0) check(sink, sec, "interior", shape, "interior_a_minus_1_check", i, e, new int[]{a0 - 1}, true);
                    Row ip = applyRow(sink, sec, "interior", shape, "interior_a_plus_1", i, false, e,
                            List.of(EngineChange.passable(1, 1, 5)), "restore pipe cell");
                    expect(ip.num("addedA") == 1 && ip.num("merges") == 1 && ip.num("floodRuns") == 0 && ip.num("pagesRebuilt") == 0,
                            "manifold A+1 counters", ip);
                    if (i == 0) check(sink, sec, "interior", shape, "interior_a_plus_1_check", i, e, expBase, true);
                }
                // Full pipe cross-section cut: forces a whole-group flood over 48 complex pages.
                for (int cycle = 0; cycle < 2; cycle++) {
                    Row c = applyRow(sink, sec, "split", shape, "pipe_cross_section_cut", cycle, false, e, cut,
                            "remove a full 3x3 cross-section at z=5: stub 36 splits from main " + (a0 - 9 - 36) + "; whole-group flood over complex pages");
                    expect(c.num("removedA") == 9 && c.num("splits") == 1 && c.num("groupsAfter") == 2, "manifold cut counters", c);
                    if (cycle == 0) {
                        check(sink, sec, "split", shape, "pipe_cut_check", cycle, e, expCut, true);
                        Row st = new Row(sec, "page_topology", shape, "after_full_group_flood").p("rep", 0).p("warmup", "false")
                                .p("notes", "topology counters after a flood that visited the whole group (all 64 pages built)");
                        topo(st, e);
                        sink.add(st);
                    }
                    Row u = applyRow(sink, sec, "split", shape, "pipe_cross_section_restore", cycle, false, e, uncut,
                            "restore the 9-cell cross-section: A+9 bridge merges the 36-cell stub and the main group (merges=2)");
                    expect(u.num("addedA") == 9 && u.num("merges") == 2 && u.num("floodRuns") == 0 && u.num("pagesRebuilt") == 0
                            && u.num("aAfter") == a0, "manifold restore counters", u);
                    if (cycle == 0) check(sink, sec, "split", shape, "pipe_restore_check", cycle, e, expBase, true);
                }
            }
        }
    }

    /** Thin-wall micro-room array embedded in 48^3 (base 8): 512 groups of 27 A, pages never maintained. */
    static void sectionThinwall(Sink sink) {
        String sec = "thinwall";
        String shape = "syn_thinwall_512rooms@48^3(base8)";
        int[] exp = new int[512];
        Arrays.fill(exp, 27);
        List<EngineChange> five = new ArrayList<>();
        for (int[] c : new int[][]{{10, 10, 10}, {14, 14, 14}, {18, 18, 18}, {22, 22, 22}, {26, 26, 26}}) {
            five.add(EngineChange.barrier(c[0], c[1], c[2]));
        }
        List<EngineChange> fiveBack = new ArrayList<>();
        for (int[] c : new int[][]{{10, 10, 10}, {14, 14, 14}, {18, 18, 18}, {22, 22, 22}, {26, 26, 26}}) {
            fiveBack.add(EngineChange.passable(c[0], c[1], c[2]));
        }
        for (int rep = 0; rep < 3; rep++) {
            BinaryStarMap map = aShape(48, 48, 48, V11Bench::thinwallA);
            SealEngine e = new SealEngine(map);
            long b0 = System.nanoTime();
            e.rebuildIndexFromMap();
            long b1 = System.nanoTime();
            Row br = new Row(sec, "baseline", shape, "baseline_build").p("rep", rep).p("warmup", rep == 0 ? "true" : "false")
                    .p("ns", b1 - b0).p("ms", fms(b1 - b0)).p("aBefore", 0).p("aAfter", e.aCount()).p("groupsAfter", e.activeGroups());
            topo(br, e);
            sink.add(br);
            expect(e.aCount() == 13824 && e.activeGroups() == 512, "thinwall baseline A=" + e.aCount() + " groups=" + e.activeGroups(), br);
            if (rep == 0) {
                System.gc();
                sink.add(new Row(sec, "baseline", shape, "heap_after_gc").p("rep", 0).p("warmup", "false").p("heapUsedMB", usedMB())
                        .p("notes", "memory-ish: Runtime used after System.gc()"));
                check(sink, sec, "baseline", shape, "baseline_check", 0, e, exp, true);
                for (int i = 0; i < 3; i++) {
                    Row im = applyRow(sink, sec, "interior", shape, "interior_a_minus_1", i, false, e,
                            List.of(EngineChange.barrier(10, 10, 10)), "single room cell A-1; group 27 -> tiny-group cell BFS");
                    expect(im.num("removedA") == 1 && im.num("splits") == 0 && im.num("groupsAfter") == 512
                            && im.num("fallbackFloods") == 1 && im.num("pagesRebuilt") == 0, "thinwall A-1 counters", im);
                    if (i == 0) {
                        int[] e1 = exp.clone();
                        e1[0] = 26;
                        check(sink, sec, "interior", shape, "interior_a_minus_1_check", i, e, e1, true);
                    }
                    Row ip = applyRow(sink, sec, "interior", shape, "interior_a_plus_1", i, false, e,
                            List.of(EngineChange.passable(10, 10, 10)), "restore room cell");
                    expect(ip.num("addedA") == 1 && ip.num("merges") == 1 && ip.num("floodRuns") == 0 && ip.num("pagesRebuilt") == 0,
                            "thinwall A+1 counters", ip);
                    if (i == 0) check(sink, sec, "interior", shape, "interior_a_plus_1_check", i, e, exp, true);
                }
                Row m = applyRow(sink, sec, "mixed", shape, "five_rooms_a_minus_1", 0, false, e, five,
                        "5 A-1 in 5 different 27-cell groups: 5 tiny-group fallback floods");
                expect(m.num("removedA") == 5 && m.num("splits") == 0 && m.num("groupsAfter") == 512
                        && m.num("fallbackFloods") == 5 && m.num("pagesRebuilt") == 0, "thinwall 5-room batch counters", m);
                int[] e5 = exp.clone();
                for (int i = 0; i < 5; i++) e5[i] = 26;
                check(sink, sec, "mixed", shape, "five_rooms_check", 0, e, e5, true);
                Row b = applyRow(sink, sec, "mixed", shape, "five_rooms_restore", 0, false, e, fiveBack, "restore 5 room cells: A+5, 5 merges");
                expect(b.num("addedA") == 5 && b.num("merges") == 5 && b.num("floodRuns") == 0 && b.num("pagesRebuilt") == 0,
                        "thinwall 5-room restore counters", b);
                check(sink, sec, "mixed", shape, "five_rooms_restore_check", 0, e, exp, true);
            }
        }
    }

    /** archiveStressMap: all three page states in one engine (11 groups; MULTI + COMPLEX pages). */
    static void sectionArchive(Sink sink) {
        String sec = "archive_stress";
        String shape = "archive_stress@1024^3(11groups)";
        int[] expBase = {1, 1, 1, 1, 1, 1, 1, 1, 27, 5607, 5832};
        int[] expMulti = {1, 1, 1, 1, 1, 1, 1, 1, 27, 5605, 5832};
        int[] expComplex = {1, 1, 1, 1, 1, 1, 1, 1, 27, 5606, 5832};
        List<EngineChange> multiCut = List.of(EngineChange.barrier(3, 3, 3), EngineChange.barrier(12, 3, 3));
        List<EngineChange> multiBack = List.of(EngineChange.passable(3, 3, 3), EngineChange.passable(12, 3, 3));
        int[] expMixed = {1, 1, 1, 1, 1, 1, 1, 1, 1, 26, 5598, 5826};
        List<EngineChange> mixed = new ArrayList<>();
        mixed.add(EngineChange.passable(0, 5, 5));      // Room A shell hole at wall line -> shadow x=1..7 (7 A lost)
        mixed.add(EngineChange.barrier(12, 3, 3));      // Room A interior A-1
        mixed.add(EngineChange.barrier(17, 17, 17));    // Room A interior in COMPLEX page A-1
        mixed.add(EngineChange.passable(24, 30, 30));   // Room B shell hole; barrier(30,30,30) below truncates its shadow
        mixed.add(EngineChange.barrier(49, 49, 49));    // Room C (tiny) A-1
        mixed.add(EngineChange.barrier(30, 30, 30));    // Room B interior A-1, also blocks x=31..42 shadow
        // new isolated tiny room at (70,70,70): center becomes A, 6 neighbours become barriers
        mixed.add(EngineChange.barrier(71, 70, 70));
        mixed.add(EngineChange.barrier(69, 70, 70));
        mixed.add(EngineChange.barrier(70, 71, 70));
        mixed.add(EngineChange.barrier(70, 69, 70));
        mixed.add(EngineChange.barrier(70, 70, 71));
        mixed.add(EngineChange.barrier(70, 70, 69));
        for (int rep = 0; rep < 3; rep++) {
            BinaryStarMap map = archiveStressMap();
            SealEngine e = new SealEngine(map);
            long b0 = System.nanoTime();
            e.rebuildIndexFromMap();
            long b1 = System.nanoTime();
            Row br = new Row(sec, "baseline", shape, "baseline_build").p("rep", rep).p("warmup", rep == 0 ? "true" : "false")
                    .p("ns", b1 - b0).p("ms", fms(b1 - b0)).p("aBefore", 0).p("aAfter", e.aCount()).p("groupsAfter", e.activeGroups());
            topo(br, e);
            sink.add(br);
            expect(e.aCount() == 11474 && e.activeGroups() == 11, "archive baseline A=" + e.aCount() + " groups=" + e.activeGroups(), br);
            if (rep == 0) {
                System.gc();
                sink.add(new Row(sec, "baseline", shape, "heap_after_gc").p("rep", 0).p("warmup", "false").p("heapUsedMB", usedMB())
                        .p("notes", "memory-ish: Runtime used after System.gc()"));
                check(sink, sec, "baseline", shape, "baseline_check", 0, e, expBase, true);
                // MULTI page edit: Room A page (0,0,0) has 2 local comps around wall x=8. Remove one cell
                // in EACH local comp in one batch, so the advanced flood has seeds in two different local
                // components and must traverse the local-component graph across other pages.
                for (int i = 0; i < 3; i++) {
                    Row im = applyRow(sink, sec, "multi_page", shape, "multipage_a_minus_1", i, false, e, multiCut,
                            "A-1 in BOTH local comps (x=3 and x=12) of Room A MULTI page (0,0,0): must traverse local-component nodes");
                    expect(im.num("removedA") == 2 && im.num("splits") == 0 && im.num("groupsAfter") == 11
                            && im.num("fallbackFloods") == 0 && im.num("floodBulkComponents") >= 2
                            && im.num("floodComplexPages") == 0, "archive multipage counters", im);
                    if (i == 0) check(sink, sec, "multi_page", shape, "multipage_check", i, e, expMulti, true);
                    Row ip = applyRow(sink, sec, "multi_page", shape, "multipage_a_plus_1", i, false, e, multiBack,
                            "restore both Room A cells; A+2");
                    expect(ip.num("addedA") == 2 && ip.num("merges") >= 1 && ip.num("floodRuns") == 0
                            && ip.num("pagesRebuilt") == 0 && ip.num("groupsAfter") == 11, "archive multipage restore counters", ip);
                    if (i == 0) check(sink, sec, "multi_page", shape, "multipage_restore_check", i, e, expBase, true);
                }
                // COMPLEX page edit: page (1,1,1) holds Room A 3^3 + Room B 7^3 + 8 singletons = 10 local comps.
                for (int i = 0; i < 3; i++) {
                    Row im = applyRow(sink, sec, "complex_page", shape, "complexpage_a_minus_1", i, false, e,
                            List.of(EngineChange.barrier(17, 17, 17)), "A-1 in Room A inside the COMPLEX page (1,1,1) -> per-cell traversal");
                    expect(im.num("removedA") == 1 && im.num("splits") == 0 && im.num("groupsAfter") == 11
                            && im.num("fallbackFloods") == 0, "archive complexpage counters", im);
                    if (i == 0) {
                        check(sink, sec, "complex_page", shape, "complexpage_check", i, e, expComplex, true);
                        long st0 = System.nanoTime();
                        int settled = e.settleTopology();
                        long st1 = System.nanoTime();
                        Row st = new Row(sec, "page_topology", shape, "settle_after_multipage_and_complex").p("rep", 0).p("warmup", "false")
                                .p("ns", st1 - st0).p("ms", fms(st1 - st0))
                                .p("notes", "rebuiltDirtyPages=" + settled + "; lazily built pages only: Room A MULTI page (0,0,0) + Complex page (1,1,1)");
                        topo(st, e);
                        sink.add(st);
                        expect(e.activeGroups() == 11 && e.aCount() == 11473, "archive settle state", st);
                    }
                    Row ip = applyRow(sink, sec, "complex_page", shape, "complexpage_a_plus_1", i, false, e,
                            List.of(EngineChange.passable(17, 17, 17)), "restore Room A cell in complex page");
                    expect(ip.num("addedA") == 1 && ip.num("merges") == 1 && ip.num("floodRuns") == 0 && ip.num("pagesRebuilt") == 0,
                            "archive complexpage restore counters", ip);
                }
            } else if (rep == 1) {
                // warmup for the mixed batch on a fresh engine (after one multipage + one complex edit to warm topology)
                applyRow(sink, sec, "mixed", shape, "mixed_batch_warmup", 0, true, e, mixed,
                        "warmup mixed batch: 6 barrier placements (5 removals + 1 in tiny room) + passable shell holes + new tiny room");
                check(sink, sec, "mixed", shape, "mixed_batch_warmup_check", 0, e, expMixed, true);
            }
            if (rep == 0) {
                Row m = applyRow(sink, sec, "mixed", shape, "mixed_batch", 0, false, e, mixed,
                        "mixed batch: shell holes + barrier placements + new 1-cell sealed room; post-toggle state: removedA=16 (Room A shadow 7, Room B shadow 5 + barrier(30,30,30) + 3 single cells)");
                expect(m.num("removedA") == 16 && m.num("addedA") == 1 && m.num("splits") == 0
                        && m.num("groupsAfter") == 12 && m.num("fallbackFloods") >= 1, "archive mixed batch counters", m);
                check(sink, sec, "mixed", shape, "mixed_batch_check", 0, e, expMixed, true);
            }
        }
    }

    /**
     * A+ fast path / incremental room construction: start all-PASSABLE (A=0), then place the shell
     * of a 32^3 / 64^3 room in shuffled batches of 64 barrier placements. Every batch is an A+
     * (or no-op) edit; pages are only invalidated, never rebuilt during applyChanges.
     */
    static void sectionIncremental(Sink sink, int outerSide, int base, int dim, int batchSize, String sec, String shape, int seed) {
        BinaryStarMap map = new BinaryStarMap(dim, dim, dim);
        map.resetAllPassable();
        SealEngine e = new SealEngine(map);
        e.rebuildIndexFromMap();
        expect(e.aCount() == 0 && e.activeGroups() == 0, "incremental start A=" + e.aCount(), null);
        List<EngineChange> shell = new ArrayList<>();
        int hi = base + outerSide - 1;
        for (int x = base; x <= hi; x++)
            for (int y = base; y <= hi; y++)
                for (int z = base; z <= hi; z++)
                    if (x == base || x == hi || y == base || y == hi || z == base || z == hi)
                        shell.add(EngineChange.barrier(x, y, z));
        Collections.shuffle(shell, new Random(seed));
        int expectedA = (outerSide - 2) * (outerSide - 2) * (outerSide - 2);
        List<Long> batchNanos = new ArrayList<>();
        long totalRemoved = 0, totalMerges = 0, totalPagesRebuilt = 0;
        int aBefore = 0;
        int batches = (shell.size() + batchSize - 1) / batchSize;
        long tAll0 = System.nanoTime();
        for (int b = 0; b < batches; b++) {
            List<EngineChange> cs = shell.subList(b * batchSize, Math.min(shell.size(), (b + 1) * batchSize));
            Row r = applyRow(sink, sec, "incremental_build", shape, "incremental_batch", b, false, e, cs, "batch " + (b + 1) + "/" + batches);
            batchNanos.add(r.num("ns"));
            totalRemoved += Math.max(0, r.num("removedA"));
            totalMerges += Math.max(0, r.num("merges"));
            totalPagesRebuilt += Math.max(0, r.num("pagesRebuilt"));
            expect(r.num("removedA") == 0, "incremental barrier placement must not remove A", r);
            expect(r.num("pagesRebuilt") == 0 && r.num("floodRuns") == 0, "A+ path must not flood/rebuild pages", r);
        }
        long tAll1 = System.nanoTime();
        Row agg = aggregate(sink, sec, "incremental_build", shape, "incremental_batches_summary", batchNanos, aBefore, e.aCount(), e.activeGroups(),
                "batches=" + batches + " batchSize=" + batchSize + " shellBarriers=" + shell.size() + " totalMs=" + fms(tAll1 - tAll0)
                        + " totalPagesRebuilt=" + totalPagesRebuilt + " totalRemovedA=" + totalRemoved + " totalMerges=" + totalMerges
                        + " dirtyTopologyAfter=" + e.dirtyTopologyPages());
        topo(agg, e);
        expect(e.aCount() == expectedA && e.activeGroups() == 1, "incremental final A=" + e.aCount() + " groups=" + e.activeGroups(), agg);
        expect(totalPagesRebuilt == 0, "incremental A+ pagesRebuilt total=" + totalPagesRebuilt, agg);
        Row mem = new Row(sec, "incremental_build", shape, "heap_after_gc").p("rep", 0).p("warmup", "false").p("heapUsedMB", usedMB())
                .p("notes", "memory-ish: Runtime used after System.gc()");
        sink.add(mem);
        check(sink, sec, "incremental_build", shape, "incremental_final_check", 0, e, new int[]{expectedA}, true);
        long st0 = System.nanoTime();
        int rebuilt = e.settleTopology();
        long st1 = System.nanoTime();
        Row st = new Row(sec, "page_topology", shape, "settle_topology_after_incremental").p("rep", 0).p("warmup", "false")
                .p("ns", st1 - st0).p("ms", fms(st1 - st0)).p("notes", "rebuiltDirtyPages=" + rebuilt);
        topo(st, e);
        sink.add(st);
        check(sink, sec, "page_topology", shape, "after_settle_check", 0, e, new int[]{expectedA}, true);
        // First flood after the incremental build: break the face centre -> shadow column, topology built lazily.
        int inner = outerSide - 2;
        int cx = base + outerSide / 2;
        int firstPage = (base + 1) >> 4, lastPage = (base + inner) >> 4;
        int expectedPages = lastPage - firstPage + 1;
        Row pb = applyRow(sink, sec, "post_build", shape, "post_build_shadow_break", 0, false, e,
                List.of(EngineChange.passable(base, cx, cx)),
                "first flood after incremental build: shadow column of " + inner + " A across " + expectedPages + " pages");
        expect(pb.num("removedA") == inner && pb.num("splits") == 0 && pb.num("groupsAfter") == 1
                && pb.num("floodRuns") == 1 && pb.num("pagesRebuilt") == expectedPages, "incremental post-build break counters", pb);
        check(sink, sec, "post_build", shape, "post_build_break_check", 0, e, new int[]{expectedA - inner}, true);
        Row pr = applyRow(sink, sec, "post_build", shape, "post_build_shadow_repair", 0, false, e,
                List.of(EngineChange.barrier(base, cx, cx)), "repair shadow column: A+ " + inner + ", no flood/pagesRebuilt");
        expect(pr.num("addedA") == inner && pr.num("floodRuns") == 0 && pr.num("pagesRebuilt") == 0
                && pr.num("groupsAfter") == 1 && pr.num("aAfter") == expectedA, "incremental post-build repair counters", pr);
    }

    // ------------------------------------------------------------------
    // main
    // ------------------------------------------------------------------
    static void envRows(Sink sink) {
        String sec = "environment";
        sink.add(new Row(sec, "jvm", "", "java_version").p("notes", System.getProperty("java.version") + " (" + System.getProperty("java.vendor") + ")"));
        sink.add(new Row(sec, "jvm", "", "java_vm").p("notes", System.getProperty("java.vm.name") + " " + System.getProperty("java.vm.version")));
        sink.add(new Row(sec, "jvm", "", "os").p("notes", System.getProperty("os.name") + " " + System.getProperty("os.version") + " " + System.getProperty("os.arch")));
        sink.add(new Row(sec, "jvm", "", "cpus").p("notes", String.valueOf(Runtime.getRuntime().availableProcessors())));
        sink.add(new Row(sec, "jvm", "", "max_heap_mb").p("notes", String.valueOf(Runtime.getRuntime().maxMemory() >> 20)));
        StringBuilder gc = new StringBuilder();
        for (GarbageCollectorMXBean b : ManagementFactory.getGarbageCollectorMXBeans()) {
            if (gc.length() > 0) gc.append(", ");
            gc.append(b.getName());
        }
        sink.add(new Row(sec, "jvm", "", "gc").p("notes", gc.toString()));
        sink.add(new Row(sec, "probe", "", "tool").p("notes", TOOL + " (Starbeam 1.1 engine probe)"));
    }

    public static void main(String[] args) throws Exception {
        String out = "perf.csv";
        String only = "all";
        for (int i = 0; i < args.length; i++) {
            if ("--out".equals(args[i]) && i + 1 < args.length) out = args[++i];
            else if ("--sections".equals(args[i]) && i + 1 < args.length) only = args[++i];
        }
        List<String> wanted = Arrays.asList(only.split(","));
        boolean all = wanted.contains("all");
        Sink sink = new Sink();
        envRows(sink);
        long tStart = System.nanoTime();

        LinkedHashMap<String, Runnable> sections = new LinkedHashMap<>();
        sections.put("200", () -> section200(sink));
        sections.put("batch256", () -> sectionBatch256Fresh(sink));
        sections.put("shell64", () -> sectionShell64(sink));
        sections.put("shell128", () -> sectionShell128(sink));
        sections.put("box32", () -> sectionBox32(sink));
        sections.put("box10", () -> sectionBox10(sink));
        sections.put("box16", () -> sectionBox16(sink));
        sections.put("net4", () -> sectionNet4(sink));
        sections.put("dumbbell", () -> sectionDumbbell(sink));
        sections.put("sphere9", () -> sectionSphere9(sink));
        sections.put("pipegrid", () -> sectionPipeGrid(sink));
        sections.put("manifold", () -> sectionManifold(sink));
        sections.put("thinwall", () -> sectionThinwall(sink));
        sections.put("archive", () -> sectionArchive(sink));
        sections.put("incremental", () -> {
            sectionIncremental(sink, 34, 0, 48, 64, "incremental32", "incremental_room32@48^3(outer34,base0)", 0x11B32);
            sectionIncremental(sink, 64, 8, 80, 64, "incremental64", "incremental_room64@80^3(outer64,base8)", 0x11B64);
        });

        for (Map.Entry<String, Runnable> en : sections.entrySet()) {
            if (!all && !wanted.contains(en.getKey())) continue;
            long t0 = System.nanoTime();
            System.out.println("=== section " + en.getKey() + " start at " + String.format(Locale.ROOT, "%.1fs", (t0 - tStart) / 1e9));
            try {
                en.getValue().run();
            } catch (Throwable t) {
                FAILS.add("section " + en.getKey() + " threw " + t);
                System.out.println("!!! section " + en.getKey() + " threw " + t);
                t.printStackTrace(System.out);
            }
            System.gc();
            System.out.println("=== section " + en.getKey() + " done in " + String.format(Locale.ROOT, "%.1fs", (System.nanoTime() - t0) / 1e9)
                    + " (total rows=" + sink.rows.size() + ", failures=" + FAILS.size() + ")");
        }

        sink.write(Paths.get(out));
        double totalSec = (System.nanoTime() - tStart) / 1e9;
        System.out.println("=== wrote " + out + " rows=" + sink.rows.size() + " failures=" + FAILS.size()
                + " elapsed=" + String.format(Locale.ROOT, "%.1fs", totalSec));
        for (String f : FAILS) System.out.println("FAIL: " + f);
        if (!FAILS.isEmpty()) System.exit(1);
    }
}
