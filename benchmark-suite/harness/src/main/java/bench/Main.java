package bench;

import dev.starbeam.engine.SealEngine;

import java.io.BufferedWriter;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.time.LocalDateTime;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * Kernel benchmark driver.
 *
 * <pre>
 * modes:
 *   run                run scenarios for one engine and write raw/summary/validation CSVs
 *   merge              concatenate per-engine parts, write raw.csv, summary.csv, validation.csv,
 *                      matrix.csv and the auto-generated summary.md
 *   export-geometries  write geometries/geometries.json + workloads/workloads.json (with oracle validation)
 * </pre>
 */
public final class Main {
    static final String[] ENGINES = {"starbeam", "gc5", "northstar", "adastra", "beyondoxygen", "naive"};
    static final String RAW_HEADER = "engine,geometry,scenario,param,phase,run,tick,global_tick,edits,compute_ms,sealed,completed,leak,a_cells,groups,cells,rounds,work,note";
    static final String SUMMARY_HEADER = "engine,geometry,scenario,param,run,warmups,reps,main_ticks,settle_ticks,edits_total,init_ms,setup_ms,main_total_ms,settle_total_ms,total_ms,main_mean_tick_ms,main_p50_tick_ms,main_p95_tick_ms,main_p99_tick_ms,main_max_tick_ms,active_ticks,per_edit_main_ms,per_edit_total_ms,steady20_ms,rounds,sealed_main_end,sealed_end,completed_end,leak_end,a_cells,groups,cells_end,limit,converged,note";
    static final String VALIDATION_HEADER = "engine,geometry,scenario,param,run,tick,stage,verify_ok,verify_ms,engine_oracle_ok,independent_ok,oracle_a,oracle_groups,oracle_sealed,engine_a,engine_groups,engine_sealed,note";

    private Main() {
    }

    public static void main(String[] args) throws Exception {
        new Main().run(args);
    }

    // ------------------------------------------------------------------
    // options
    // ------------------------------------------------------------------
    static final class Opts {
        String mode = "run";
        String engine;
        String engines; // comma list, used by cadence mode; run mode uses --engine
        String caps = "default"; // default | relaxed
        String preset = "full";
        Set<String> geos;
        Set<String> scenarios;
        Set<String> params;
        Integer warmups;
        Integer reps;
        int settleCap = 110;
        Path out;
        Path summaryOut;
        Path validationOut;
        Path partsDir;
        Path outDir;
        Path geometriesJson;
        Path workloadsJson;
        boolean verifyHuge = false;
        boolean noValidation = false;
        boolean gcBetweenRuns = true; // System.gc() after each run, outside timed regions (see README)
    }

    static Opts parse(String[] args) {
        Opts o = new Opts();
        for (int i = 0; i < args.length; i++) {
            String a = args[i];
            switch (a) {
                case "--mode" -> o.mode = args[++i];
                case "--engine" -> o.engine = args[++i];
                case "--engines" -> o.engines = args[++i];
                case "--caps" -> o.caps = args[++i];
                case "--preset" -> o.preset = args[++i];
                case "--geometries" -> o.geos = new LinkedHashSet<>(Arrays.asList(args[++i].split(",")));
                case "--scenarios" -> o.scenarios = new LinkedHashSet<>(Arrays.asList(args[++i].split(",")));
                case "--params" -> o.params = new LinkedHashSet<>(Arrays.asList(args[++i].split(",")));
                case "--warmups" -> o.warmups = Integer.parseInt(args[++i]);
                case "--reps" -> o.reps = Integer.parseInt(args[++i]);
                case "--settle-cap" -> o.settleCap = Integer.parseInt(args[++i]);
                case "--out" -> o.out = Paths.get(args[++i]);
                case "--summary-out" -> o.summaryOut = Paths.get(args[++i]);
                case "--validation-out" -> o.validationOut = Paths.get(args[++i]);
                case "--parts-dir" -> o.partsDir = Paths.get(args[++i]);
                case "--out-dir" -> o.outDir = Paths.get(args[++i]);
                case "--geometries-json" -> o.geometriesJson = Paths.get(args[++i]);
                case "--workloads-json" -> o.workloadsJson = Paths.get(args[++i]);
                case "--verify-huge" -> o.verifyHuge = true;
                case "--no-validation" -> o.noValidation = true;
                case "--gc-between-runs" -> o.gcBetweenRuns = true;
                case "--no-gc-between-runs" -> o.gcBetweenRuns = false;
                default -> throw new IllegalArgumentException("unknown option: " + a);
            }
        }
        if (o.geometriesJson == null) o.geometriesJson = Paths.get("geometries/geometries.json");
        if (o.workloadsJson == null) o.workloadsJson = Paths.get("workloads/workloads.json");
        if (o.outDir == null && (o.caps.equals("relaxed") || o.preset.equals("raised"))) o.outDir = Paths.get("results/kernel-raised");
        if (o.partsDir == null) o.partsDir = (o.outDir != null ? o.outDir : Paths.get("results/kernel")).resolve("parts");
        if (!o.caps.equals("default") && !o.caps.equals("relaxed") && !o.caps.equals("minimal")) {
            throw new IllegalArgumentException("--caps must be default, relaxed or minimal");
        }
        // Relaxed runs may need a full Northstar round after the last edit to settle
        // (shell200: ~40k-70k ticks per round); the raw CSV keeps every settle tick.
        if (o.caps.equals("relaxed") && o.settleCap == 110) o.settleCap = 300_000;
        if (o.preset.equals("raised") && o.settleCap == 110) o.settleCap = 300_000;
        return o;
    }

    void run(String[] args) throws Exception {
        Opts o = parse(args);
        switch (o.mode) {
            case "run" -> runEngine(o);
            case "merge" -> Summary.merge(o);
            case "export-geometries" -> exportMetadata(o);
            case "cadence" -> CadenceProbe.run(o);
            default -> throw new IllegalArgumentException("unknown mode: " + o.mode);
        }
    }

    // ------------------------------------------------------------------
    // metadata export
    // ------------------------------------------------------------------
    void exportMetadata(Opts o) throws Exception {
        List<Geometry> geos = filteredGeometries(o);
        List<Object> glist = new ArrayList<>();
        boolean allOk = true;
        for (Geometry g : geos) {
            Oracle.GeometryValidation v = Oracle.validateGeometry(g);
            allOk &= v.ok;
            Map<String, Object> m = new LinkedHashMap<>();
            m.put("name", g.name);
            m.put("kind", g.kind);
            m.put("definition", g.definition);
            Map<String, Object> dims = new LinkedHashMap<>();
            dims.put("x", g.sx);
            dims.put("y", g.sy);
            dims.put("z", g.sz);
            m.put("dims", dims);
            Map<String, Object> rd = new LinkedHashMap<>();
            rd.put("x", g.regDimX);
            rd.put("y", g.regDimY);
            rd.put("z", g.regDimZ);
            m.put("region_dims", rd);
            m.put("region_min", List.of(g.regMinX, g.regMinY, g.regMinZ));
            m.put("pad", Geometry.PAD);
            m.put("interior_cells", g.interiorCount);
            m.put("passable_interior_cells", g.passableInteriorCount);
            m.put("barrier_cells", g.barrierCount);
            m.put("skin_cells", g.skinCount);
            m.put("plug_cells", g.plugCount);
            List<Object> plugs = new ArrayList<>();
            for (int j = 0; j < g.plugCount; j++) {
                Map<String, Object> pm = new LinkedHashMap<>();
                pm.put("x", g.plugCoords[j * 3]);
                pm.put("y", g.plugCoords[j * 3 + 1]);
                pm.put("z", g.plugCoords[j * 3 + 2]);
                plugs.add(pm);
            }
            m.put("plugs", plugs);
            Map<String, Object> src = new LinkedHashMap<>();
            src.put("x", g.sourceX);
            src.put("y", g.sourceY);
            src.put("z", g.sourceZ);
            m.put("source", src);
            Map<String, Object> tc = new LinkedHashMap<>();
            tc.put("x", g.topCenterX);
            tc.put("y", g.topCenterY);
            tc.put("z", g.topCenterZ);
            m.put("top_center", tc);
            m.put("top_skin_cells", g.topSkin.length);
            List<Object> top = new ArrayList<>();
            int nTop = Math.min(256, g.topSkin.length);
            for (int j = 0; j < nTop; j++) {
                int i = g.topSkin[j];
                Map<String, Object> tm = new LinkedHashMap<>();
                tm.put("x", g.px(i));
                tm.put("y", g.py(i));
                tm.put("z", g.pz(i));
                top.add(tm);
            }
            m.put("top_skin_order_first_" + nTop, top);
            m.put("oracle_groups_baseline", v.oracleGroups);
            m.put("a_cells_baseline", v.starClosedCells);
            Map<String, Object> val = new LinkedHashMap<>();
            val.put("ok", v.ok);
            val.put("oracle_groups", v.oracleGroups);
            val.put("source_component_cells", v.sourceComponentSize);
            val.put("all_interior_reachable_from_source", v.allInteriorReachableFromSource);
            val.put("all_interior_in_closed_components", v.allInteriorInClosedComponents);
            val.put("all_components_closed", v.allComponentsClosed);
            val.put("leak_cells_any_component", v.leakCellsAnyComponent);
            val.put("hole_top_center_leaks", v.holeTopCenterLeaks);
            val.put("hole_leak_cells_outside_region", v.holeLeakCells);
            val.put("hole_visited_cells", v.holeVisitedCells);
            val.put("star_closed_cells", v.starClosedCells);
            val.put("star_closed_groups", v.starClosedGroups);
            val.put("star_closed_equals_interior_components", v.starClosedEqualsInteriorComponents);
            if (v.plugTestRan) {
                val.put("plug_removed_groups", v.plugRemovedGroups);
                val.put("plug_removed_leaks", v.plugRemovedLeaks);
                val.put("plug_removed_reachable_cells", v.plugRemovedReachableCells);
                val.put("plug_removed_all_interior_reachable", v.plugRemovedAllInteriorReachable);
            }
            val.put("summary", v.summary);
            m.put("validation", val);
            glist.add(m);
        }
        Map<String, Object> root = new LinkedHashMap<>();
        root.put("generated_by", "bench.Main --mode export-geometries");
        root.put("note", "All coordinates are Starbeam-domain coordinates: region origin = (2,2,2), domain = region padded by >=2 passable cells and rounded up to a multiple of 16. oracle_* fields come from an independent BFS oracle (bench.Oracle), not from the Starbeam engine.");
        root.put("conventions", "interior includes plug cells; barrier = skin (outside interior, 6-adjacent to interior) union plugs; source = interior passable cell; top_center = top-facing skin cell nearest in xz to source; top_skin order = xz distance to source, then x, z, y.");
        root.put("all_validated", allOk);
        root.put("geometries", glist);
        Files.createDirectories(o.geometriesJson.toAbsolutePath().getParent());
        Files.writeString(o.geometriesJson, Json.write(root, 2) + "\n", StandardCharsets.UTF_8);

        // workloads metadata (full preset)
        List<Object> wlist = new ArrayList<>();
        for (Geometry g : Geometry.all()) {
            wlist.add(Scenario.describe(g, "full"));
        }
        Map<String, Object> wroot = new LinkedHashMap<>();
        wroot.put("generated_by", "bench.Main --mode export-geometries");
        wroot.put("preset", "full");
        wroot.put("tick_protocol", "Each tick: preTick (beyond-oxygen deferred bake) -> apply edits to shared world -> onEdits (Starbeam applyChanges; beyond-oxygen dirty) -> tick (GC5 every 20, AdAstra every 100, Northstar processSeal every tick, naive on edit ticks). Before a non-baseline scenario every runner runs unrecorded setup to align its schedule so main tick 0 is a work/schedule tick; see README.");
        wroot.put("workloads", wlist);
        Files.createDirectories(o.workloadsJson.toAbsolutePath().getParent());
        Files.writeString(o.workloadsJson, Json.write(wroot, 2) + "\n", StandardCharsets.UTF_8);
        System.out.println("exported " + geos.size() + " geometries -> " + o.geometriesJson + " (all_validated=" + allOk + ")");
        System.out.println("exported workloads -> " + o.workloadsJson);
    }

    static List<Geometry> filteredGeometries(Opts o) {
        List<Geometry> out = new ArrayList<>();
        for (Geometry g : Geometry.all()) {
            if (o.geos == null || o.geos.contains(g.name)) out.add(g);
        }
        return out;
    }

    // ------------------------------------------------------------------
    // run
    // ------------------------------------------------------------------
    static int defaultWarmups(Geometry g, Scenario sc) {
        if (g.name.equals("shell128") || g.name.equals("shell200")) return 1;
        if (g.name.equals("shell64") || g.name.equals("box32")) return 1;
        return 2;
    }

    static int defaultReps(Geometry g, Scenario sc) {
        if (g.name.equals("shell200")) {
            return (sc.baseline || sc.name.equals("idle_1s") || sc.name.equals("toggle_1")) ? 2 : 1;
        }
        if (g.name.equals("shell128")) return 2;
        if (g.name.equals("shell64") || g.name.equals("box32")) return 2;
        return 3;
    }

    void runEngine(Opts o) throws Exception {
        String engine = o.engine;
        if (engine == null || !Arrays.asList(ENGINES).contains(engine)) {
            throw new IllegalArgumentException("--engine must be one of " + Arrays.toString(ENGINES));
        }
        Caps.configure(o.caps, null);
        String partDir = (o.preset.equals("raised") || o.caps.equals("relaxed")) ? "results/kernel-raised/parts" : "results/kernel/parts";
        Path rawPath = o.out != null ? o.out : Paths.get(partDir + "/raw_" + engine + ".csv");
        Path sumPath = o.summaryOut != null ? o.summaryOut : Paths.get(partDir + "/summary_" + engine + ".csv");
        Path valPath = o.validationOut != null ? o.validationOut : Paths.get(partDir + "/validation_" + engine + ".csv");
        List<Geometry> geos = filteredGeometries(o);
        System.out.println("engine=" + engine + " caps=" + Caps.mode() + " preset=" + o.preset
                + " geos=" + geos.size() + " settleCap=" + o.settleCap);
        long tStart = System.nanoTime();
        int runsDone = 0;
        int formalRuns = 0;
        Path skipOut = (o.outDir != null ? o.outDir : Paths.get("results/kernel-raised")).resolve("skipped_" + engine + ".csv");
        if (skipOut.getParent() != null) Files.createDirectories(skipOut.getParent());
        try (BufferedWriter rawW = Csv.openWriter(rawPath, RAW_HEADER);
             BufferedWriter sumW = Csv.openWriter(sumPath, SUMMARY_HEADER);
             BufferedWriter valW = Csv.openWriter(valPath, VALIDATION_HEADER);
             BufferedWriter skipW = Csv.openWriter(skipOut, "engine,geometry,scenario,param,reason")) {
            for (Geometry geo : geos) {
                Caps.configure(o.caps, geo);
                List<Scenario> scs = Scenario.forGeometry(geo, o.preset);
                for (Scenario sc : scs) {
                    if (sc.note.startsWith("SKIPPED")) continue;
                    if (o.scenarios != null && !o.scenarios.contains(sc.name)) continue;
                    if (o.params != null && !o.params.contains(sc.param)) continue;
                    int W;
                    int R;
                    boolean raised = o.preset.equals("raised");
                    boolean relaxed = o.caps.equals("relaxed");
                    if (raised) {
                        // relaxed-cap matrix: 1 warmup; baseline gets 2 formal reps, everything else 1
                        W = 1;
                        R = sc.baseline ? 2 : 1;
                    } else {
                        W = defaultWarmups(geo, sc);
                        R = defaultReps(geo, sc);
                    }
                    // Feasibility rules for the 2026-12-20 raised run (documented in README/KEY_FINDINGS):
                    //  - The mods treat the area outside the room as infinite air. Under the stock caps a
                    //    hole stops at 1024/4096/6000/2048 cells; under relaxed caps it floods up to
                    //    8,000,000 cells. Measured: GC5 ~60.5 s, AdAstra ~38.5 s, beyond ~64.5 s per leak
                    //    scan/bake; Northstar needs ~60k ticks (~3.6 s+harness) per leak round. So every
                    //    top-skin-hole scenario (toggle_1, batch_wall) is infeasible for the mods within the
                    //    20-30 min budget: they are SKIPPED for gc5/northstar/adastra/beyondoxygen and recorded
                    //    in skipped_<engine>.csv. Starbeam and naive (bounded-domain arrays) still run them.
                    //  - shell200 non-baseline mod scenarios are skipped too (one full pass 38-65 s; Northstar
                    //    settle needs two extra 60k-tick rounds + ~120k raw rows per run). shell200 baseline:
                    //    GC5/AdAstra/beyond W=0,R=1 (one 38-65 s pass); Northstar W=1,R=1.
                    //  - shell128 non-baseline feasible mod scenarios: W=1,R=1 (baseline R=2).
                    boolean skip = false;
                    String skipReason = "";
                    if (raised && relaxed) {
                        boolean heavyObj = engine.equals("gc5") || engine.equals("adastra") || engine.equals("beyondoxygen");
                        boolean mod = heavyObj || engine.equals("northstar");
                        if (mod && (sc.name.equals("toggle_1") || sc.name.startsWith("batch_wall"))) {
                            skip = true;
                            skipReason = "leaky top-skin edit under relaxed cap: mods flood infinite exterior up to 8M cells; "
                                    + (engine.equals("northstar") ? "leak round ~60k ticks (~3.6 s+) and settle needs 2 rounds/run"
                                    : (engine.equals("gc5") ? "one leak scan ~60.5 s" : engine.equals("adastra") ? "one leak FloodFill ~38.5 s" : "one leak bake ~64.5 s"))
                                    + "; infeasible within budget. Single full-pass anchor = shell200 baseline.";
                        } else if (geo.name.equals("shell200") && mod) {
                            if (!sc.baseline) {
                                skip = true;
                                skipReason = "shell200 " + engine + " non-baseline skipped: one full pass costs "
                                        + (engine.equals("northstar") ? "~3.6 s / 60,645 ticks; settle needs 2 more full rounds (~120k raw rows/run)"
                                        : (engine.equals("gc5") ? "~60.5 s" : engine.equals("adastra") ? "~38.5 s" : "~64.5 s"))
                                        + "; budget 20-30 min. baseline measured.";
                            } else if (engine.equals("northstar")) {
                                W = 1;
                                R = 1;
                            } else {
                                W = 0;
                                R = 1;
                                skipReason = "baseline only, W=0/R=1 (one 38-65 s pass; warmup skipped for budget)";
                            }
                        } else if (geo.name.equals("shell128") && mod) {
                            if (sc.baseline) {
                                W = 1;
                                R = 2;
                            } else {
                                W = 1;
                                R = 1;
                            }
                        }
                    }
                    if (o.warmups != null) W = o.warmups;
                    if (o.reps != null) R = o.reps;
                    if (skip) {
                        System.out.printf("[skip] %s %s %s %s%n", engine, geo.name, sc.name, sc.param);
                        skipW.write(Csv.row(engine, geo.name, sc.name, sc.param, skipReason));
                        skipW.newLine();
                        continue;
                    }
                    if (!skipReason.isEmpty()) {
                        skipW.write(Csv.row(engine, geo.name, sc.name, sc.param, "NOTE " + skipReason));
                        skipW.newLine();
                    }
                    for (int run = 1; run <= W + R; run++) {
                        boolean formal = run > W;
                        runOne(engine, geo, sc, run - W, W, R, formal, o, rawW, sumW, valW);
                        runsDone++;
                        if (formal) formalRuns++;
                    }
                    double elapsed = (System.nanoTime() - tStart) / 1e9;
                    System.out.printf("[%s] %-8s %-15s %-6s W=%d R=%d  (runs=%d, elapsed=%.1fs)%n",
                            engine, geo.name, sc.name, sc.param, W, R, runsDone, elapsed);
                    System.out.flush();
                }
            }
        }
        double elapsed = (System.nanoTime() - tStart) / 1e9;
        System.out.printf("DONE engine=%s runs=%d formal=%d elapsed=%.1fs raw=%s summary=%s%n",
                engine, runsDone, formalRuns, elapsed, rawPath, sumPath);
    }

    static Runner createRunner(String engine, World world) {
        return switch (engine) {
            case "starbeam" -> new StarbeamRunner(world);
            case "gc5" -> new Gc5Runner(world);
            case "northstar" -> new NorthstarRunner(world);
            case "adastra" -> new AdAstraRunner(world);
            case "beyondoxygen" -> new BeyondOxygenRunner(world);
            case "naive" -> new NaiveRunner(world);
            default -> throw new IllegalArgumentException("unknown engine " + engine);
        };
    }

    static final class TickMetric {
        int localTick;
        int globalTick;
        String phase;
        int edits;
        long computeNanos;
        int sealed = -1;
        int completed = -1;
        int leak = -1;
        int aCells = -1;
        int groups = -1;
        int cells = -1;
        int rounds = 0;
        String work = "";
        String note = "";
    }

    static TickMetric capture(Runner r, int localTick, int g, String phase, int edits) {
        TickMetric m = new TickMetric();
        m.localTick = localTick;
        m.globalTick = g;
        m.phase = phase;
        m.edits = edits;
        m.computeNanos = r.tickComputeNanos;
        m.sealed = r.sealed();
        m.completed = r.completed();
        m.leak = r.leak();
        m.aCells = r.aCells();
        m.groups = r.groups();
        m.cells = r.cells();
        m.rounds = r.scanRounds();
        m.work = r.tickWork;
        m.note = r.tickNote;
        return m;
    }

    static void writeRaw(BufferedWriter w, String engine, Geometry geo, Scenario sc, int runNo, TickMetric m) throws IOException {
        w.write(Csv.row(engine, geo.name, sc.name, sc.param, m.phase, runNo, m.localTick, m.globalTick, m.edits,
                Csv.ms(m.computeNanos), Csv.opt(m.sealed), Csv.opt(m.completed), Csv.opt(m.leak),
                Csv.opt(m.aCells), Csv.opt(m.groups), Csv.opt(m.cells), m.rounds, m.work, m.note));
        w.newLine();
    }

    void runOne(String engine, Geometry geo, Scenario sc, int runNo, int W, int R, boolean formal, Opts o,
                BufferedWriter rawW, BufferedWriter sumW, BufferedWriter valW) throws IOException {
        World world = new World(geo);
        Runner r = createRunner(engine, world);
        long it0 = System.nanoTime();
        r.init();
        long initNs = System.nanoTime() - it0;

        long setupNs = 0;
        int gStart;
        boolean baseline = sc.baseline;
        if (baseline) {
            r.prepareBaseline();
            gStart = 0;
        } else {
            long st0 = System.nanoTime();
            gStart = r.setup();
            setupNs = System.nanoTime() - st0;
            r.resetCounters();
        }

        List<TickMetric> main = new ArrayList<>();
        List<TickMetric> settle = new ArrayList<>();
        int g = gStart;
        int lastEditTick = -1;
        int editsTotal = 0;
        boolean validating = formal && runNo == 1 && !o.noValidation && engine.equals("starbeam");

        if (baseline) {
            int ticksRun = 0;
            while (true) {
                r.resetTick();
                r.preTick(g);
                r.tick(g, 0);
                TickMetric m = capture(r, ticksRun, g, "main", 0);
                main.add(m);
                if (formal) writeRaw(rawW, engine, geo, sc, runNo, m);
                ticksRun++;
                g++;
                if (r.baselineDone(ticksRun)) break;
                if (ticksRun >= (Caps.wide() ? 300_000 : 200)) break;
            }
            if (validating) validate(r, world, geo, sc, runNo, -1, "baseline", valW, o);
            lastEditTick = -1;
        } else {
            int T = sc.ticks;
            for (int t = 0; t < T; t++) {
                List<Edit> edits = sc.edits.get(t);
                r.resetTick();
                r.preTick(g);
                for (Edit e : edits) world.apply(e);
                r.onEdits(g, edits);
                r.tick(g, edits.size());
                if (!edits.isEmpty()) {
                    lastEditTick = g;
                    editsTotal += edits.size();
                }
                TickMetric m = capture(r, t, g, "main", edits.size());
                main.add(m);
                if (formal) writeRaw(rawW, engine, geo, sc, runNo, m);
                if (validating && t == 0) {
                    String stage = snapshotStage(sc.name);
                    if (stage != null) validate(r, world, geo, sc, runNo, t, stage, valW, o);
                }
                if (validating && t == 1 && sc.name.equals("dumbbell_plug")) {
                    validate(r, world, geo, sc, runNo, t, "plugs_restored", valW, o);
                }
                g++;
            }
            int settleUsed = 0;
            while (!r.settled(lastEditTick) && settleUsed < o.settleCap) {
                r.resetTick();
                r.preTick(g);
                r.tick(g, 0);
                TickMetric m = capture(r, T + settleUsed, g, "settle", 0);
                settle.add(m);
                if (formal) writeRaw(rawW, engine, geo, sc, runNo, m);
                settleUsed++;
                g++;
            }
            if (validating && !sc.name.equals("idle_1s")) {
                int lt = settle.isEmpty() ? T - 1 : T + settle.size() - 1;
                validate(r, world, geo, sc, runNo, lt, "main_end", valW, o);
            }
        }

        if (formal) {
            sumW.write(summaryRow(engine, geo, sc, runNo, W, R, initNs, setupNs, main, settle, r,
                    editsTotal, lastEditTick, baseline));
            sumW.newLine();
        }
        if (o.gcBetweenRuns) {
            // keep old-gen garbage from previous runs out of the next timed region (outside timing)
            System.gc();
        }
    }

    static String snapshotStage(String scenario) {
        return switch (scenario) {
            case "toggle_1" -> "open";
            case "batch_wall" -> "open_batch";
            case "rate_sweep" -> "open_batch";
            case "batch_same_class" -> "same_class_edit";
            case "dumbbell_plug" -> "plugs_removed";
            default -> null;
        };
    }

    // ------------------------------------------------------------------
    // summary row
    // ------------------------------------------------------------------
    static double percentile(double[] sorted, double p) {
        if (sorted.length == 0) return 0.0;
        int idx = (int) Math.ceil(p / 100.0 * sorted.length) - 1;
        if (idx < 0) idx = 0;
        if (idx >= sorted.length) idx = sorted.length - 1;
        return sorted[idx];
    }

    static String summaryRow(String engine, Geometry geo, Scenario sc, int runNo, int W, int R,
                             long initNs, long setupNs, List<TickMetric> main, List<TickMetric> settle,
                             Runner r, int editsTotal, int lastEditTick, boolean baseline) {
        int mainTicks = main.size();
        double[] ms = new double[mainTicks];
        double mainTotal = 0;
        int active = 0;
        for (int i = 0; i < mainTicks; i++) {
            ms[i] = main.get(i).computeNanos / 1_000_000.0;
            mainTotal += ms[i];
            if (main.get(i).computeNanos > 0) active++;
        }
        double[] sorted = ms.clone();
        Arrays.sort(sorted);
        double p50 = percentile(sorted, 50);
        double p95 = percentile(sorted, 95);
        double p99 = percentile(sorted, 99);
        double max = sorted.length == 0 ? 0 : sorted[sorted.length - 1];
        double settleTotal = 0;
        for (TickMetric m : settle) settleTotal += m.computeNanos / 1_000_000.0;
        double total = mainTotal + settleTotal;
        TickMetric mainEnd = main.get(main.size() - 1);
        TickMetric end = settle.isEmpty() ? mainEnd : settle.get(settle.size() - 1);
        int converged = (baseline || r.settled(lastEditTick)) ? 1 : 0;
        String note = r.note();
        if (!sc.note.isEmpty()) {
            note = note == null || note.isEmpty() ? sc.note : note + " | " + sc.note;
        }
        return Csv.row(engine, geo.name, sc.name, sc.param, runNo, W, R, mainTicks, settle.size(), editsTotal,
                Csv.ms(initNs), Csv.ms(setupNs), Csv.msD(mainTotal), Csv.msD(settleTotal), Csv.msD(total),
                Csv.msD(mainTicks > 0 ? mainTotal / mainTicks : 0),
                Csv.msD(p50), Csv.msD(p95), Csv.msD(p99), Csv.msD(max), active,
                editsTotal > 0 ? Csv.msD(mainTotal / editsTotal) : "",
                editsTotal > 0 ? Csv.msD(total / editsTotal) : "",
                Csv.msD(mainTicks > 0 ? mainTotal / mainTicks * 20 : 0),
                r.scanRounds(), Csv.opt(mainEnd.sealed), Csv.opt(end.sealed), Csv.opt(end.completed),
                Csv.opt(end.leak), Csv.opt(end.aCells), Csv.opt(end.groups), Csv.opt(end.cells),
                r.limit(), converged, note);
    }

    // ------------------------------------------------------------------
    // Starbeam validation against independent oracle + engine.verify()
    // ------------------------------------------------------------------
    void validate(Runner r, World world, Geometry geo, Scenario sc, int runNo, int localTick, String stage,
                  BufferedWriter valW, Opts o) throws IOException {
        if (!(r instanceof StarbeamRunner sr)) return;
        SealEngine engine = (SealEngine) r.engineHandle();
        boolean heavy = geo.interiorCount > 500_000;
        boolean doFull = !heavy || o.verifyHuge;
        long t0 = System.nanoTime();
        boolean verifyOk = false;
        double verifyMs = 0;
        boolean engineOracleOk = false;
        boolean independentOk = false;
        int oracleA = -1, oracleGroups = -1, engineA = -1, engineGroups = -1;
        boolean oracleSealed = false, engineSealed = false;
        String note = "";
        try {
            Oracle.StarbeamState st = Oracle.analyze(geo, world.barrier, doFull);
            oracleA = st.aCells;
            oracleGroups = st.groups;
            oracleSealed = st.sealed;
            engineA = engine.aCount();
            engineGroups = engine.activeGroups();
            engineSealed = r.sealed() == 1;
            boolean countsOk = engineA == oracleA && engineGroups == oracleGroups && engineSealed == oracleSealed;
            independentOk = countsOk;
            if (doFull) {
                long[] cur = engine.currentPartition();
                independentOk = countsOk && Arrays.equals(cur, st.partition);
                long v0 = System.nanoTime();
                SealEngine.Verification ver = engine.verify();
                verifyMs = (System.nanoTime() - v0) / 1_000_000.0;
                verifyOk = ver.ok;
                engineOracleOk = verifyOk && Arrays.equals(engine.currentPartition(), engine.oraclePartition());
                if (!ver.ok) {
                    note = "verify FAILED: " + ver;
                }
            } else {
                note = "light validation (huge geometry): independent A/groups/sealed counts only; verify()+partition skipped";
            }
            if (!countsOk) {
                note = "MISMATCH engine(A=" + engineA + ",groups=" + engineGroups + ",sealed=" + engineSealed
                        + ") oracle(A=" + oracleA + ",groups=" + oracleGroups + ",sealed=" + oracleSealed + ")";
            }
        } catch (Throwable t) {
            note = "EXCEPTION: " + t;
            t.printStackTrace();
        }
        valW.write(Csv.row("starbeam", geo.name, sc.name, sc.param, runNo, localTick, stage,
                verifyOk ? 1 : 0, Csv.msD(verifyMs), engineOracleOk ? 1 : 0, independentOk ? 1 : 0,
                oracleA, oracleGroups, oracleSealed ? 1 : 0, engineA, engineGroups, engineSealed ? 1 : 0, note));
        valW.newLine();
    }
}
