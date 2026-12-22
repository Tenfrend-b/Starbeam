package bench;

import java.io.BufferedWriter;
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
 * Derives the CPU/min model inputs from the relaxed-cap results:
 *  - baseline single-call costs (raised summary.csv, baseline rows, median main_total_ms)
 *  - empirical cadence counts (cadence.csv: rounds/calls per 1200-tick minute, work ticks, total)
 *  - Northstar round period (baseline main_ticks = ticks from beginSeal to onSealComplete; +20 cooldown)
 *  - Starbeam / naive per-edit add vs remove cost decomposition from the ORIGINAL
 *    results/kernel/raw.csv toggle_1 rows (even tick = remove/hole, odd tick = restore; read-only input)
 *
 * Outputs: results/kernel-raised/cpu_model_inputs.csv, edit_cost_decomposition.csv.
 * This class never modifies results/kernel/.
 */
public final class RaisedInsights {
    public static void main(String[] args) throws Exception {
        Path dir = Paths.get(args.length > 0 ? args[0] : "results/kernel-raised");
        Path origRaw = Paths.get(args.length > 1 ? args[1] : "results/kernel/raw.csv");
        Path sumPath = dir.resolve("summary.csv");
        Path cadPath = dir.resolve("cadence.csv");
        if (!Files.exists(sumPath) || !Files.exists(cadPath)) throw new IllegalStateException("missing " + sumPath + " or " + cadPath);

        // ---------- baseline aggregates from raised summary.csv ----------
        String[] sh = Csv.header(sumPath);
        int iEng = col(sh, "engine"), iGeo = col(sh, "geometry"), iScn = col(sh, "scenario"),
                iMain = col(sh, "main_total_ms"), iTicks = col(sh, "main_ticks"), iInit = col(sh, "init_ms"),
                iSeal = col(sh, "sealed_end"), iComp = col(sh, "completed_end"), iLim = col(sh, "limit");
        Map<String, List<String[]>> baseGroups = new LinkedHashMap<>();
        List<String[]> srows = Csv.readAll(sumPath);
        for (String[] r : srows) {
            if (!r[iScn].equals("baseline")) continue;
            baseGroups.computeIfAbsent(r[iGeo] + "|" + r[iEng], k -> new ArrayList<>()).add(r);
        }

        // ---------- edit decomposition from original kernel raw (toggle_1) ----------
        String[] oh = Csv.header(origRaw);
        int oEng = col(oh, "engine"), oGeo = col(oh, "geometry"), oScn = col(oh, "scenario"), oPhase = col(oh, "phase"),
                oTick = col(oh, "tick"), oCmp = col(oh, "compute_ms"), oWork = col(oh, "work");
        Map<String, List<Double>> removals = new LinkedHashMap<>();
        Map<String, List<Double>> restores = new LinkedHashMap<>();
        for (String[] r : Csv.readAll(origRaw)) {
            if (!r[oScn].equals("toggle_1") || !r[oPhase].equals("main")) continue;
            String e = r[oEng];
            if (!e.equals("starbeam") && !e.equals("naive")) continue;
            int tick = Integer.parseInt(r[oTick]);
            double ms = Double.parseDouble(r[oCmp]);
            String key = e + "|" + r[oGeo];
            if (tick % 2 == 0) removals.computeIfAbsent(key, k -> new ArrayList<>()).add(ms);
            else restores.computeIfAbsent(key, k -> new ArrayList<>()).add(ms);
        }
        Path editOut = dir.resolve("edit_cost_decomposition.csv");
        Map<String, double[]> editStats = new LinkedHashMap<>();
        try (BufferedWriter w = Csv.openWriter(editOut, "engine,geometry,n_remove,n_restore,remove_median_ms,remove_mean_ms,remove_min_ms,remove_max_ms,restore_median_ms,restore_mean_ms,restore_min_ms,restore_max_ms,note")) {
            for (String key : removals.keySet()) {
                List<Double> rm = removals.get(key);
                List<Double> rs = restores.getOrDefault(key, List.of());
                double[] rmS = stats(rm), rsS = stats(rs);
                editStats.put(key, new double[]{rmS[0], rsS[0]});
                w.write(Csv.row(key.split("\\|")[0], key.split("\\|")[1], rm.size(), rs.size(),
                        Csv.msD(rmS[0]), Csv.msD(rmS[1]), Csv.msD(rmS[2]), Csv.msD(rmS[3]),
                        rs.isEmpty() ? "" : Csv.msD(rsS[0]), rs.isEmpty() ? "" : Csv.msD(rsS[1]),
                        rs.isEmpty() ? "" : Csv.msD(rsS[2]), rs.isEmpty() ? "" : Csv.msD(rsS[3]),
                        "from original results/kernel/raw.csv toggle_1 main ticks; even tick = top-skin remove (open), odd tick = restore (add); median over all runs/ticks"));
                w.newLine();
            }
        }
        System.out.println("wrote " + editOut + " (" + removals.size() + " engine x geometry rows)");

        // ---------- cadence + baseline -> cpu_model_inputs.csv ----------
        String[] ch = Csv.header(cadPath);
        int cEng = col(ch, "engine"), cGeo = col(ch, "geometry"), cRounds = col(ch, "rounds"), cWork = col(ch, "work_ticks"),
                cTotal = col(ch, "total_compute_ms"), cPerRound = col(ch, "per_round_ms"), cMax = col(ch, "max_tick_ms"),
                cPattern = col(ch, "work_pattern"), cRoundMed = col(ch, "round_ticks_median"), cInProg = col(ch, "northstar_in_progress"),
                cCovered = col(ch, "covered_cells_end"), cSealed = col(ch, "sealed_end"), cCompleted = col(ch, "completed_end");
        Path modelOut = dir.resolve("cpu_model_inputs.csv");
        String header = "geometry,engine,baseline_main_ms,baseline_main_ticks,cold_start_init_ms,sealed_completed,cap,"
                + "cadence_rounds_per_min,cadence_work_ticks,cadence_total_ms,cadence_per_round_ms,cadence_max_tick_ms,"
                + "northstar_round_ticks_from_baseline,implied_rounds_per_min,single_call_cost_ms,linear_model_ms_per_min,"
                + "cadence_work_pattern,cadence_in_progress,covered_cells_end,note";
        try (BufferedWriter w = Csv.openWriter(modelOut, header)) {
            for (String[] c : Csv.readAll(cadPath)) {
                String geo = c[cGeo], eng = c[cEng];
                List<String[]> bg = baseGroups.get(geo + "|" + eng);
                String baseMs = "", baseTicks = "", initMs = "", sc = "", cap = "";
                if (bg != null && !bg.isEmpty()) {
                    List<Double> ms = new ArrayList<>(), ticks = new ArrayList<>(), inits = new ArrayList<>();
                    for (String[] r : bg) {
                        ms.add(Double.parseDouble(r[iMain]));
                        ticks.add(Double.parseDouble(r[iTicks]));
                        inits.add(Double.parseDouble(r[iInit]));
                    }
                    baseMs = fmt(med(ms), 4);
                    baseTicks = fmt(med(ticks), 0);
                    initMs = fmt(med(inits), 4);
                    sc = bg.get(0)[iSeal] + "/" + bg.get(0)[iComp];
                    cap = bg.get(0)[iLim];
                }
                int rounds = Integer.parseInt(c[cRounds]);
                String perRound = c[cPerRound];
                String single = "";
                String linear = "";
                String implied = "";
                String roundTicks = "";
                String modelNote = "";
                if (eng.equals("starbeam")) {
                    modelNote = "Starbeam baseline = rebuildIndexFromMap (cold index), NOT per-call; model uses 30 remove + 30 restore per minute from edit_cost_decomposition.csv";
                    double[] es = editStats.get("starbeam|" + geo);
                    if (es != null) {
                        linear = fmt(30 * es[0] + 30 * es[1], 4);
                        single = "remove=" + fmt(es[0], 4) + ";restore=" + fmt(es[1], 4);
                    }
                } else if (eng.equals("northstar")) {
                    roundTicks = baseTicks;
                    if (!baseTicks.isEmpty()) {
                        double rt = Double.parseDouble(baseTicks);
                        double cyc = rt + 20.0;
                        implied = fmt(1200.0 / cyc, 4);
                        single = baseMs;
                        if (rounds > 0) linear = fmt(rounds * Double.parseDouble(baseMs), 4);
                        else linear = fmt((1200.0 / cyc) * Double.parseDouble(baseMs), 4);
                        modelNote = rounds > 0
                                ? "cadence completed rounds counted directly (rounds x baseline round cost)"
                                : "cadence round in progress at 1200 ticks (rounds=0, covered=" + c[cCovered] + "); implied rounds/min = 1200/(baseline main_ticks + 20 cooldown)";
                    }
                } else if (eng.equals("beyondoxygen")) {
                    single = baseMs;
                    linear = fmt(rounds * Double.parseDouble(baseMs), 4);
                    modelNote = rounds + " bakes/min (one per edit tick, deferred to next tick) x baseline bake cost (in-room; leak bakes cost ~8M-cap flood)";
                } else {
                    single = baseMs;
                    linear = fmt(rounds * Double.parseDouble(baseMs), 4);
                    modelNote = rounds + " calls/min x baseline full-pass cost (in-room; leak cost differs: see README/KEY_FINDINGS)";
                }
                w.write(Csv.row(geo, eng, baseMs, baseTicks, initMs, sc, cap, rounds, c[cWork], c[cTotal], perRound, c[cMax],
                        roundTicks, implied, single, linear, c[cPattern], c[cInProg], c[cCovered], modelNote));
                w.newLine();
            }
        }
        System.out.println("wrote " + modelOut);
    }

    static int col(String[] h, String name) {
        for (int i = 0; i < h.length; i++) if (h[i].equals(name)) return i;
        throw new IllegalArgumentException("missing column " + name + " in " + Arrays.toString(h));
    }

    static double[] stats(List<Double> vals) {
        if (vals.isEmpty()) return new double[]{Double.NaN, Double.NaN, Double.NaN, Double.NaN};
        double[] a = vals.stream().mapToDouble(Double::doubleValue).toArray();
        Arrays.sort(a);
        double sum = 0, min = a[0], max = a[a.length - 1];
        for (double x : a) sum += x;
        double med = a.length % 2 == 1 ? a[a.length / 2] : (a[a.length / 2 - 1] + a[a.length / 2]) / 2.0;
        return new double[]{med, sum / a.length, min, max};
    }

    static double med(List<Double> vals) {
        return stats(vals)[0];
    }

    static String fmt(double v, int decimals) {
        if (Double.isNaN(v)) return "";
        return String.format(Locale.ROOT, "%." + decimals + "f", v);
    }
}
