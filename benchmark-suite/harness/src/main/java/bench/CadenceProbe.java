package bench;

import java.io.BufferedWriter;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Locale;

/**
 * Cadence probe: run one real "normal minute" (1200 ticks, 60 single-edit ticks taken from
 * workloads/normal-minute-ticks.txt) through every runner under RELAXED caps, and report
 * WHEN work happens and how much each work unit costs.
 *
 * <p>This is a trigger/timing probe, not a CPU model by itself. <b>Edit cell:</b> an interior
 * cell adjacent to the source (source.x+1, source.y, source.z), toggled between PASSABLE and
 * BARRIER at each edit tick. This is the "one cell whose class flips" choice allowed by the
 * task: it triggers every runner's full work (Starbeam applyChanges; GC5/AdAstra/naive full
 * scan; Northstar round; beyond bake) WITHOUT opening the room to infinite exterior air.
 * We verified that a top-skin hole would be infeasible under relaxed caps: any leak makes
 * GC5 / AdAstra / beyond-oxygen flood the infinite exterior up to the 8,000,000 cap, i.e.
 * 38-65 s per scan/bake (see raised baseline shell200 and README §12), so a 1200-tick window
 * with 60 alternating top-skin toggles would take tens of minutes. The interior toggle keeps
 * every scan in-room (sealed stays 1 for all runners); the removal/addition per-edit costs
 * for a real top-skin hole are decomposed separately from the original results/kernel/raw.csv
 * (edit_cost_decomposition.csv). Setup is unrecorded, identical to the matrix protocol. The
 * JVM is shared across engines/geometries (engines in fixed order; geometries ascend in size
 * so later large runs see warm JIT). For timing-model use, per-round/per-scan costs come from
 * the raised baseline matrix (separate JVMs); this cadence run supplies counts/frequency and
 * the empirical work-tick pattern.</p>
 *
 * Outputs (in results/kernel-raised/):
 *   cadence.csv       one row per engine x geometry (summary)
 *   cadence_ticks.csv 1200 rows per engine x geometry (per-tick compute/work; for audit)
 */
final class CadenceProbe {
    static final int TICKS = 1200;
    static final int EXPECTED_EDITS = 60;
    static final String[] DEFAULT_GEOS = {"box10", "net4", "box16", "shell64"};
    static final String CADENCE_HEADER = "engine,geometry,caps,ticks,edit_ticks,edits,rounds,calls,work_ticks,total_compute_ms,mean_active_ms,per_round_ms,max_tick_ms,first_work_tick,last_work_tick,work_pattern,work_tick_list,round_ticks_median,round_ticks_min,round_ticks_max,rounds_completed,northstar_in_progress,covered_cells_end,sealed_end,completed_end,note";
    static final String TICKS_HEADER = "engine,geometry,tick,global_tick,edits,compute_ms,work,sealed,completed,cells,rounds,note";

    private CadenceProbe() {
    }

    static void run(Main.Opts o) throws Exception {
        Caps.configure("relaxed", null);
        Path suite = Paths.get("").toAbsolutePath();
        Path tickFile = suite.resolve("workloads/normal-minute-ticks.txt");
        if (!Files.exists(tickFile)) throw new IllegalStateException("missing cadence ticks file: " + tickFile);

        String raw = Files.readString(tickFile, StandardCharsets.UTF_8).trim();
        String[] parts = raw.split("\\s*,\\s*|\\s+");
        List<Integer> vals = new ArrayList<>();
        for (String p : parts) {
            p = p.trim();
            if (p.isEmpty()) continue;
            vals.add(Integer.parseInt(p));
        }
        if (vals.size() != TICKS) throw new IllegalStateException("cadence ticks file must have " + TICKS + " entries, got " + vals.size());
        int[] tickEdits = new int[TICKS];
        int editTicks = 0;
        for (int i = 0; i < TICKS; i++) {
            tickEdits[i] = vals.get(i) == 0 ? 0 : 1;
            editTicks += tickEdits[i];
        }
        if (editTicks != EXPECTED_EDITS) throw new IllegalStateException("expected " + EXPECTED_EDITS + " edit ticks, got " + editTicks);

        Path outDir = o.outDir != null ? o.outDir : Paths.get("results/kernel-raised");
        Files.createDirectories(outDir);
        Path cadenceCsv = outDir.resolve("cadence.csv");
        Path ticksCsv = outDir.resolve("cadence_ticks.csv");

        List<String> engines = new ArrayList<>();
        if (o.engines != null) {
            for (String e : o.engines.split(",")) {
                e = e.trim();
                if (!e.isEmpty()) engines.add(e);
            }
        } else {
            engines.addAll(Arrays.asList(Main.ENGINES));
        }
        List<String> geoNames = new ArrayList<>();
        if (o.geos != null) geoNames.addAll(o.geos);
        else geoNames.addAll(Arrays.asList(DEFAULT_GEOS));

        try (BufferedWriter cw = Csv.openWriter(cadenceCsv, CADENCE_HEADER);
             BufferedWriter tw = Csv.openWriter(ticksCsv, TICKS_HEADER)) {
            for (String engine : engines) {
                for (String geoName : geoNames) {
                    Geometry g = Geometry.byName(geoName);
                    long tStart = System.nanoTime();
                    World world = new World(g);
                    Runner r = Main.createRunner(engine, world);
                    r.init();
                    int g0 = r.setup();
                    r.resetCounters();
                    // Edit cell: an interior passable cell next to the source. It flips PASSABLE<->BARRIER
                    // at each edit tick and stays inside the room (no exterior leak under relaxed caps).
                    int editX = g.sourceX + 1, editY = g.sourceY, editZ = g.sourceZ;
                    if (!g.inDomain(editX, editY, editZ) || !g.interior[g.idx(editX, editY, editZ)] || g.plug[g.idx(editX, editY, editZ)]) {
                        int eidx = g.passableInteriorCells[0];
                        editX = g.px(eidx);
                        editY = g.py(eidx);
                        editZ = g.pz(eidx);
                    }
                    boolean editBarrier = false; // baseline: passable
                    long[] computes = new long[TICKS];
                    boolean[] workArr = new boolean[TICKS];
                    int[] cellsArr = new int[TICKS];
                    int[] sealedArr = new int[TICKS];
                    int[] completedArr = new int[TICKS];
                    int[] roundsArr = new int[TICKS];
                    int[] editsArr = new int[TICKS];
                    String[] workStr = new String[TICKS];
                    List<Integer> workTicks = new ArrayList<>();
                    List<Integer> roundLens = new ArrayList<>();
                    int global = g0;
                    int totalEdits = 0;
                    for (int t = 0; t < TICKS; t++) {
                        List<Edit> edits;
                        if (tickEdits[t] == 1) {
                            editBarrier = !editBarrier;
                            edits = List.of(Edit.toggleTo(editX, editY, editZ, editBarrier));
                            totalEdits++;
                        } else {
                            edits = List.of();
                        }
                        int roundsBefore = r.scanRounds();
                        r.resetTick();
                        r.preTick(global);
                        for (Edit e : edits) world.apply(e);
                        r.onEdits(global, edits);
                        r.tick(global, edits.size());
                        int roundsAfter = r.scanRounds();
                        if (engine.equals("northstar") && roundsAfter > roundsBefore) {
                            // completed a round this tick; roundStart() is the global tick where that round began
                            int len = global - ((NorthstarRunner) r).roundStart() + 1;
                            roundLens.add(len);
                        }
                        computes[t] = r.tickComputeNanos;
                        workArr[t] = computes[t] > 0;
                        cellsArr[t] = r.cells();
                        sealedArr[t] = r.sealed();
                        completedArr[t] = r.completed();
                        roundsArr[t] = roundsAfter;
                        editsArr[t] = edits.size();
                        workStr[t] = r.tickWork;
                        if (computes[t] > 0) workTicks.add(t);
                        tw.write(Csv.row(engine, geoName, t, global, edits.size(), Csv.ms(computes[t]), r.tickWork,
                                Csv.opt(r.sealed()), Csv.opt(r.completed()), Csv.opt(r.cells()), roundsAfter, r.tickNote));
                        tw.newLine();
                        global++;
                    }
                    // summary
                    long totalNs = 0;
                    long maxNs = 0;
                    int maxTick = -1;
                    for (int t = 0; t < TICKS; t++) {
                        totalNs += computes[t];
                        if (computes[t] > maxNs) {
                            maxNs = computes[t];
                            maxTick = t;
                        }
                    }
                    int rounds = r.scanRounds();
                    double totalMs = totalNs / 1e6;
                    double perRound = rounds > 0 ? totalMs / rounds : Double.NaN;
                    double meanActive = workTicks.size() > 0 ? totalMs / workTicks.size() : Double.NaN;
                    int firstWork = workTicks.isEmpty() ? -1 : workTicks.get(0);
                    int lastWork = workTicks.isEmpty() ? -1 : workTicks.get(workTicks.size() - 1);
                    String pattern = describePattern(workTicks, tickEdits, engine, rounds, workTicks.size());
                    String listStr = "";
                    if (workTicks.size() <= 80) {
                        StringBuilder sb = new StringBuilder();
                        for (int i = 0; i < workTicks.size(); i++) {
                            if (i > 0) sb.append(' ');
                            sb.append(workTicks.get(i));
                        }
                        listStr = sb.toString();
                    }
                    double rMed = Double.NaN, rMin = Double.NaN, rMax = Double.NaN;
                    if (!roundLens.isEmpty()) {
                        int[] la = roundLens.stream().mapToInt(Integer::intValue).toArray();
                        Arrays.sort(la);
                        rMin = la[0];
                        rMax = la[la.length - 1];
                        rMed = la.length % 2 == 1 ? la[la.length / 2] : (la[la.length / 2 - 1] + la[la.length / 2]) / 2.0;
                    }
                    int inProg = -1;
                    int covered = cellsArr[TICKS - 1];
                    if (r instanceof NorthstarRunner ns) {
                        inProg = ns.inProgressRound() ? 1 : 0;
                        covered = ns.visitedNow();
                    }
                    String note = r.note();
                    if (note == null) note = "";
                    if (note.length() > 200) note = note.substring(0, 199) + "…";
                    cw.write(Csv.row(engine, geoName, "relaxed", TICKS, editTicks, totalEdits, rounds, rounds, workTicks.size(),
                            Csv.msD(totalMs), Double.isNaN(meanActive) ? "" : Csv.msD(meanActive),
                            Double.isNaN(perRound) ? "" : Csv.msD(perRound), Csv.msD(maxNs / 1e6),
                            firstWork, lastWork, pattern, listStr,
                            Double.isNaN(rMed) ? "" : fmt(rMed), Double.isNaN(rMin) ? "" : fmt(rMin), Double.isNaN(rMax) ? "" : fmt(rMax),
                            rounds, inProg, covered, Csv.opt(sealedArr[TICKS - 1]), Csv.opt(completedArr[TICKS - 1]), note));
                    cw.newLine();
                    cw.flush();
                    tw.flush();
                    System.out.printf("[cadence] %-12s %-8s rounds=%d workTicks=%d total=%.3fms perRound=%s max=%.3fms pattern=%s (%.1fs)%n",
                            engine, geoName, rounds, workTicks.size(), totalMs, Double.isNaN(perRound) ? "-" : fmt(perRound),
                            maxNs / 1e6, pattern, (System.nanoTime() - tStart) / 1e9);
                    System.out.flush();
                    System.gc();
                }
            }
        }
    }

    static String fmt(double v) {
        return String.format(Locale.ROOT, "%.4f", v);
    }

    static String describePattern(List<Integer> workTicks, int[] tickEdits, String engine, int rounds, int workCount) {
        if (workTicks.isEmpty()) return "no work";
        // edit ticks list
        List<Integer> editList = new ArrayList<>();
        for (int i = 0; i < TICKS; i++) if (tickEdits[i] == 1) editList.add(i);
        if (workTicks.equals(editList)) return "edit-ticks-only";
        List<Integer> shifted = new ArrayList<>();
        for (int e : editList) if (e + 1 < TICKS) shifted.add(e + 1);
        if (workTicks.equals(shifted)) return "edit-ticks+1 (deferred bake)";
        // check constant period
        boolean constDiff = true;
        int d0 = workTicks.size() > 1 ? workTicks.get(1) - workTicks.get(0) : 0;
        for (int i = 2; i < workTicks.size(); i++) {
            if (workTicks.get(i) - workTicks.get(i - 1) != d0) {
                constDiff = false;
                break;
            }
        }
        if (constDiff && workTicks.size() > 1) {
            return "every " + d0 + " ticks (from " + workTicks.get(0) + " to " + workTicks.get(workTicks.size() - 1) + ")";
        }
        if (engine.equals("northstar")) {
            // progressive rounds: work in most ticks while a round is in progress
            int workInFirst = 0;
            for (int t : workTicks) if (t < 300) workInFirst++;
            return "progressive" + (rounds == 0 ? " (round in progress at end of 1200 ticks)" : " (multiple rounds)") + ", work in " + workCount + "/1200 ticks";
        }
        return "irregular: " + workCount + "/1200 ticks";
    }
}
