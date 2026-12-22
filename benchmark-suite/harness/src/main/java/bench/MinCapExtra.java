package bench;

import java.io.BufferedWriter;
import java.lang.reflect.Constructor;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;

/**
 * Minimal-cap coverage helper (results/kernel-mincap-all only).
 *
 * <p>Same tick protocol, timing, CSV columns and validation as {@code bench.Main --mode run},
 * but with an explicit scenario menu available for <em>every</em> geometry so the mod
 * minimal-cap gaps can be filled without changing {@code Main}/{@code Scenario} or the
 * existing presets:</p>
 *
 * <ul>
 *   <li>{@code idle_1s}</li>
 *   <li>{@code toggle_1} (top-centre skin cell: remove even ticks / restore odd ticks)</li>
 *   <li>{@code batch_wall} K=64 and K=256 (effective K is truncated to topSkin count; see summary note)</li>
 *   <li>{@code batch_same_class} K=64</li>
 *   <li>{@code rate_sweep} r=1 and r=4</li>
 *   <li>{@code dumbbell_plug} (dumbbell only)</li>
 * </ul>
 *
 * <p>Filters/CLI flags are the same as bench.Main run mode: {@code --engine}, {@code --caps},
 * {@code --geometries}, {@code --scenarios}, {@code --params}, {@code --warmups}, {@code --reps},
 * {@code --settle-cap}, {@code --out}, {@code --summary-out}, {@code --validation-out},
 * {@code --out-dir}, {@code --no-validation}, {@code --gc-between-runs/--no-gc-between-runs}.
 * W/R are always explicit here (no preset-dependent defaults).</p>
 */
public final class MinCapExtra {
    private MinCapExtra() {
    }

    public static void main(String[] args) throws Exception {
        run(args);
    }

    static List<Scenario> scenarios(Geometry g) {
        List<Scenario> out = new ArrayList<>();
        out.add(Scenario.idle());
        out.add(Scenario.toggle(g));
        out.addAll(Scenario.batchWall(g, new int[]{64, 256}));
        out.addAll(Scenario.batchSameClass(g, new int[]{64}));
        out.addAll(Scenario.rateSweep(g, new int[]{1, 4}));
        if (g.name.equals("dumbbell")) out.add(Scenario.dumbbellPlug(g));
        return out;
    }

    static void run(String[] args) throws Exception {
        Main.Opts o = Main.parse(args);
        String engine = o.engine;
        if (engine == null || !Arrays.asList(Main.ENGINES).contains(engine)) {
            throw new IllegalArgumentException("--engine must be one of " + Arrays.toString(Main.ENGINES));
        }
        Caps.configure(o.caps, null);
        Path rawPath = o.out != null ? o.out : Paths.get("results/kernel-mincap-all/raw/extra_" + engine + ".csv");
        Path sumPath = o.summaryOut != null ? o.summaryOut : Paths.get("results/kernel-mincap-all/summary/extra_" + engine + ".csv");
        Path valPath = o.validationOut != null ? o.validationOut : Paths.get("results/kernel-mincap-all/validation/extra_" + engine + ".csv");
        List<Geometry> geos = Main.filteredGeometries(o);
        System.out.println("engine=" + engine + " caps=" + Caps.mode() + " preset=mincap-extra geos=" + geos.size()
                + " settleCap=" + o.settleCap);
        // Main has a private constructor (bench.Main.main is the only entry point); the helper
        // reuses Main.runOne unchanged, so instantiate it reflectively instead of editing Main.
        Constructor<Main> ctor = Main.class.getDeclaredConstructor();
        ctor.setAccessible(true);
        Main m = ctor.newInstance();
        long tStart = System.nanoTime();
        int runsDone = 0;
        int formalRuns = 0;
        try (BufferedWriter rawW = Csv.openWriter(rawPath, Main.RAW_HEADER);
             BufferedWriter sumW = Csv.openWriter(sumPath, Main.SUMMARY_HEADER);
             BufferedWriter valW = Csv.openWriter(valPath, Main.VALIDATION_HEADER)) {
            for (Geometry geo : geos) {
                Caps.configure(o.caps, geo);
                List<Scenario> scs = scenarios(geo);
                for (Scenario sc : scs) {
                    if (o.scenarios != null && !o.scenarios.contains(sc.name)) continue;
                    if (o.params != null && !o.params.contains(sc.param)) continue;
                    int W = o.warmups != null ? o.warmups : 1;
                    int R = o.reps != null ? o.reps : 1;
                    for (int run = 1; run <= W + R; run++) {
                        boolean formal = run > W;
                        m.runOne(engine, geo, sc, run - W, W, R, formal, o, rawW, sumW, valW);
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
}
