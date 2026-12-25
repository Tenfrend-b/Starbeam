package dev.starbeam.standalone;

import dev.starbeam.engine.brick.BrickBenchmarkRunner;
import dev.starbeam.engine.brick.BrickBatchBenchmarkRunner;
import dev.starbeam.engine.brick.BrickSelfTest;

import java.io.IOException;
import java.io.PrintStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Locale;

/**
 * Entry point of the executable standalone jar ({@code Starbeam-1.1-standalone.jar}).
 *
 * <pre>
 *   java -jar Starbeam-1.1-standalone.jar smoke
 *   java -jar Starbeam-1.1-standalone.jar bench [--out bench.csv] [--quick]
 *   java -jar Starbeam-1.1-standalone.jar geometries [--only box5,box10,...] [--out geometries.csv]
 *   java -jar Starbeam-1.1-standalone.jar serve [--grid 64] [--regions 2,1,2] [--window-ms 250]
 *   java -jar Starbeam-1.1-standalone.jar run script.txt [--grid 64]
 *   java -jar Starbeam-1.1-standalone.jar version
 * </pre>
 *
 * <p>Pure Java: no Bukkit/Paper dependency and no Minecraft server is started.</p>
 */
public final class StandaloneMain {
    private StandaloneMain() {
    }

    public static void main(String[] args) {
        int code = run(args, System.out, System.err);
        if (code != 0) {
            System.exit(code);
        }
    }

    /** Testable entry: returns the process exit code. */
    public static int run(String[] args, PrintStream out, PrintStream err) {
        if (args == null || args.length == 0) {
            usage(out);
            return 1;
        }
        String cmd = args[0].toLowerCase(Locale.ROOT);
        try {
            switch (cmd) {
                case "version", "--version", "-v" -> {
                    out.println("Starbeam 1.1 standalone (Minecraft-free host; engine + core + bridge)");
                    return 0;
                }
                case "help", "--help", "-h" -> {
                    usage(out);
                    return 0;
                }
                case "smoke" -> {
                    return Smoke.run(out) ? 0 : 1;
                }
                case "bench" -> {
                    Bench.Config cfg = benchConfig(args, out);
                    return Bench.run(out, cfg) ? 0 : 1;
                }
                case "geometries", "geometry", "shapes" -> {
                    GeometryBench.Config cfg = geometryConfig(args, out);
                    return GeometryBench.run(out, cfg) ? 0 : 1;
                }
                case "extreme", "r512", "r512-torus" -> {
                    ExtremeBench.Config cfg = extremeConfig(args);
                    return ExtremeBench.run(out, cfg) ? 0 : 1;
                }
                case "extreme-cube", "r512-cube", "r512-triple", "extreme3" -> {
                    ExtremeBench.Config cfg = extremeConfig(args);
                    return ExtremeBench.runCube(out, cfg) ? 0 : 1;
                }
                case "brickbench" -> {
                    BrickBenchmarkRunner.run(rest(args));
                    return 0;
                }
                case "brickbatch", "brickbatchbench" -> {
                    BrickBatchBenchmarkRunner.run(rest(args));
                    return 0;
                }
                case "brickselftest" -> {
                    BrickSelfTest.main(rest(args));
                    return 0;
                }
                case "serve", "shell", "interactive" -> {
                    return session(args, out, err, null);
                }
                case "run", "script" -> {
                    String script = positional(args, 1);
                    if (script == null && args.length > 1 && !args[1].startsWith("--")) {
                        script = args[1];
                    }
                    if (script == null) {
                        err.println("usage: run <script-file> [--grid 64] [--regions 1,1,1] ...");
                        return 2;
                    }
                    return session(args, out, err, Path.of(script));
                }
                default -> {
                    err.println("unknown command '" + args[0] + "'");
                    usage(err);
                    return 2;
                }
            }
        } catch (IllegalArgumentException e) {
            err.println("ERROR: " + e.getMessage());
            return 2;
        } catch (IOException e) {
            err.println("I/O ERROR: " + e.getMessage());
            return 2;
        }
    }

    private static void usage(PrintStream out) {
        out.println("""
                Starbeam 1.1 standalone host — run the Starbeam engine + edit bridge without Minecraft/Paper.

                usage: java -jar Starbeam-1.1-standalone.jar <command> [options]

                commands:
                  smoke         end-to-end self-check (build/split/restore/archive/deferred-edit); exit 0 on pass
                  bench         small/large standalone timings (build, direct/bridge toggles, coalesced burst, archive)
                  geometries    per-geometry CSV over the 17 standard benchmark-suite geometries (box5..shell200, ...)
                  extreme       R512 torus extreme (standalone-only; 1024^3, tube 32, centreline 479, outer radius 512, ~9.69M A cells); run with -Xmx4g
                  extreme-cube  R512^3 three orthogonal tori extreme (XY/XZ/YZ, R=479, r=32, 28,016,376 A cells, barrier-default solid rock); run with -Xmx6g/8g
                  brickbench    brick-HDT airtightness core: 512^3/1024^3 single-cell latency benchmark (--quick, --pairs, --only-512/--only-1024, --out, --markdown)
                  brickbatch    brick-HDT core: 125-cell partition/plug/local/scattered batches and many-small maintenance (--quick, --out, --markdown)
                  brickselftest brick-HDT core: 803k-check independent flood-fill self-test (--verbose)
                  serve         interactive line-mode shell (set/break/notify/status/query/save/load/quit + room/tick/...)
                  run <file>    execute a script file of shell commands
                  version       print the standalone host version

                common options (serve/run):
                  --grid <n|X,Y,Z>    virtual world size, multiples of 16, 16..1024 (default 64)
                  --regions nx,ny,nz  split the world into a region grid (default 1,1,1); each region owns a runtime
                  --queue <n>         per-region runtime queue capacity (default 64)
                  --window-ms <n>     coalescing soft window in ms (default 250; 0 disables slow-window metrics)
                  --timeout-ms <n>    await/drain timeout used by direct edits and archive ops (default 5000)
                  --work-dir <dir>    default save/load directory (default starbeam-standalone-work)

                bench options:
                  --out <csv>         CSV output path (default starbeam-standalone-bench.csv)
                  --small-grid/--large-grid <n>   default 64 / 256
                  --small-room/--large-room <n>   odd room side, default 9 / 17
                  --small-toggles/--large-toggles <n>  default 100 / 300
                  --query-ops <n>     default 2000
                  --quick             small scope only (no large)
                  --no-large          same as --quick without changing other options
                  --no-step-large     skip per-block build/destroy for the large scope
                  --no-warmup         skip the warmup pass

                geometries options:
                  --out <csv>         CSV output path (default starbeam-standalone-geometries.csv)
                  --only a,b,...      subset of: box5,box8,box10,box12,box16,box18,box32,shell64,shell128,shell200,
                                      hall_x,hall_y,hall_z,sphere9,utube,net4,dumbbell (default all 17)
                  --toggles <n>       break/place cycles per geometry for toggle phases (default 10)
                  --query-ops <n>     point queries per geometry (default 1000)
                  --step-max-cells <n>  run build_step only when barrier cells <= n (default 20000; 0 disables)
                  --verify-max-cells <n> run verify when interior cells <= n (default 500000)
                  --no-step / --no-archive / --no-warmup
                  --queue <n> / --timeout-ms <n>
                  (large geometries benefit from -Xmx3G; shell200 is the heaviest)

                extreme options (R512 torus, standalone-only, full 1024^3 domain, tube radius 32, centreline 479, outer radius 512):
                  --world open|solid|both   open-world thin shell = PRIMARY (default: both = open + solid contrast)
                                            open: passable world + 1-cell shell barrier (524,544); solid: barrier-default rock (~1.06B)
                  --out <csv>         primary CSV (default r512-openworld-extreme.csv)
                  --md <md>           primary MD (both: combined report, default r512-extreme.md; single: <out>.md)
                  --solid-out <csv>   solid-rock CSV (default r512-solidrock-extreme.csv)
                  --solid-md <md>     solid-rock MD (default r512-solidrock-extreme.md)
                  --provenance <s>    free-text provenance line written into the MD reports
                  --samples <n>       independent formula sample size per stage (default 20000)
                  --seed <n>          sampling seed (default 42)
                  --queue <n>         runtime queue capacity (default 64)
                  --timeout-ms <n>    per-edit await timeout (default 180000)
                  --no-resync         skip the final full resyncBaseline() stage
                  --no-gc             do not force GC between stages for heap readings
                  Run: java -Xmx4g -jar Starbeam-1.1-standalone.jar extreme --world both --out results/r512-openworld-extreme.csv --md results/r512-extreme.md --solid-out results/r512-solidrock-extreme.csv --solid-md results/r512-solidrock-extreme.md
                  Stages: baseline full rebuild -> false-split wall (outer cross-section only, 3,228 cells, 1 group / splits=0)
                          -> restore wall -> single A- -> cut z=511 plane (two cross-sections, 6,456 cells, 2 groups / splits=1)
                          -> restore cuts (merge) -> heal single -> full resyncBaseline; all verified + sampled.

                extreme-cube options (R512^3: XY/XZ/YZ tori, R=479, r=32, 28,016,376 A cells, barrier-default solid rock;
                                      open-world thin shell is NOT used because it makes engine A 39,167,712 via extra star-closed cells):
                  --out <csv>         CSV output path (default r512-cube-extreme.csv)
                  --md <md>           MD output path (default <out>.md)
                  --samples <n>       independent formula sample size per stage (default 20000)
                  --timeout-ms <n>    per-edit await timeout (default 180000; use 600000 for 28M A)
                  --no-resync / --no-gc
                  Run: java -Xmx6g -jar Starbeam-1.1-standalone.jar extreme-cube --out results/r512-cube-extreme.csv --md results/r512-cube-extreme.md
                  Stages: baseline -> single A- -> junction false-split (remove XY∩XZ overlap, 350,528 cells, 1 group / splits=0)
                          -> restore junction -> cut z=511 plane (192,580 cells, 2 groups / splits=1)
                          -> restore cut -> heal single -> full resyncBaseline; all verified + sampled.
                """);
    }

    private static String[] rest(String[] args) {
        String[] out = new String[Math.max(0, args.length - 1)];
        if (out.length > 0) {
            System.arraycopy(args, 1, out, 0, out.length);
        }
        return out;
    }

    private static String positional(String[] args, int from) {
        for (int i = from; i < args.length; i++) {
            if (!args[i].startsWith("--")) {
                return args[i];
            }
            // skip a following option value (a token not starting with --) only when the flag is known to take one
            if (i + 1 < args.length && !args[i + 1].startsWith("--") && takesValue(args[i])) {
                i++;
            }
        }
        return null;
    }

    private static boolean takesValue(String flag) {
        return switch (flag) {
            case "--grid", "--regions", "--queue", "--window-ms", "--timeout-ms", "--work-dir", "--out",
                 "--small-grid", "--large-grid", "--small-room", "--large-room", "--small-toggles",
                 "--large-toggles", "--query-ops", "--only", "--toggles", "--step-max-cells",
                 "--verify-max-cells", "--md", "--samples", "--seed", "--world", "--solid-out",
                 "--solid-md", "--provenance" -> true;
            default -> false;
        };
    }

    private static String opt(String[] args, String name, String def) {
        for (int i = 1; i < args.length; i++) {
            if (args[i].equals(name)) {
                if (i + 1 < args.length && !args[i + 1].startsWith("--")) {
                    return args[i + 1];
                }
                return "true";
            }
        }
        return def;
    }

    private static boolean flag(String[] args, String name) {
        return "true".equals(opt(args, name, "false"));
    }

    private static int intOpt(String[] args, String name, int def) {
        String v = opt(args, name, null);
        if (v == null) {
            return def;
        }
        try {
            return Integer.parseInt(v);
        } catch (NumberFormatException e) {
            throw new IllegalArgumentException("option " + name + " expects an integer, got '" + v + "'");
        }
    }

    private static long longOpt(String[] args, String name, long def) {
        String v = opt(args, name, null);
        if (v == null) {
            return def;
        }
        try {
            return Long.parseLong(v);
        } catch (NumberFormatException e) {
            throw new IllegalArgumentException("option " + name + " expects an integer, got '" + v + "'");
        }
    }

    private static int[] parseGrid(String s) {
        String[] t = s.split(",");
        if (t.length == 1) {
            int n = parseInt(t[0], "--grid");
            return new int[]{n, n, n};
        }
        if (t.length != 3) {
            throw new IllegalArgumentException("--grid expects N or X,Y,Z, got '" + s + "'");
        }
        return new int[]{parseInt(t[0], "--grid x"), parseInt(t[1], "--grid y"), parseInt(t[2], "--grid z")};
    }

    private static int[] parseRegions(String s) {
        String[] t = s.split(",");
        if (t.length != 3) {
            throw new IllegalArgumentException("--regions expects nx,ny,nz, got '" + s + "'");
        }
        return new int[]{parseInt(t[0], "--regions"), parseInt(t[1], "--regions"), parseInt(t[2], "--regions")};
    }

    private static int parseInt(String s, String what) {
        try {
            return Integer.parseInt(s.trim());
        } catch (NumberFormatException e) {
            throw new IllegalArgumentException(what + " expects an integer, got '" + s + "'");
        }
    }

    private static Bench.Config benchConfig(String[] args, PrintStream out) {
        Bench.Config cfg = new Bench.Config();
        String grid = opt(args, "--small-grid", null);
        if (grid != null) {
            cfg.smallGrid = parseInt(grid, "--small-grid");
        }
        grid = opt(args, "--large-grid", null);
        if (grid != null) {
            cfg.largeGrid = parseInt(grid, "--large-grid");
        }
        cfg.smallRoom = intOpt(args, "--small-room", cfg.smallRoom);
        cfg.largeRoom = intOpt(args, "--large-room", cfg.largeRoom);
        cfg.smallToggles = intOpt(args, "--small-toggles", cfg.smallToggles);
        cfg.largeToggles = intOpt(args, "--large-toggles", cfg.largeToggles);
        cfg.queryOps = intOpt(args, "--query-ops", cfg.queryOps);
        cfg.queueCapacity = intOpt(args, "--queue", cfg.queueCapacity);
        cfg.timeoutMs = longOpt(args, "--timeout-ms", cfg.timeoutMs);
        if (flag(args, "--quick") || flag(args, "--no-large")) {
            cfg.large = false;
        }
        if (flag(args, "--no-step-large")) {
            cfg.stepLarge = false;
        }
        if (flag(args, "--no-warmup")) {
            cfg.warmup = false;
        }
        String outPath = opt(args, "--out", null);
        if (outPath != null) {
            cfg.outCsv = Path.of(outPath);
        }
        return cfg;
    }

    private static GeometryBench.Config geometryConfig(String[] args, PrintStream out) {
        GeometryBench.Config cfg = new GeometryBench.Config();
        String outPath = opt(args, "--out", null);
        if (outPath != null) {
            cfg.outCsv = Path.of(outPath);
        }
        cfg.only = opt(args, "--only", null);
        cfg.toggles = intOpt(args, "--toggles", cfg.toggles);
        cfg.queryOps = intOpt(args, "--query-ops", cfg.queryOps);
        cfg.stepMaxCells = intOpt(args, "--step-max-cells", cfg.stepMaxCells);
        cfg.verifyMaxCells = longOpt(args, "--verify-max-cells", cfg.verifyMaxCells);
        cfg.queueCapacity = intOpt(args, "--queue", cfg.queueCapacity);
        cfg.timeoutMs = longOpt(args, "--timeout-ms", cfg.timeoutMs);
        if (flag(args, "--no-step")) {
            cfg.step = false;
        }
        if (flag(args, "--no-archive")) {
            cfg.archive = false;
        }
        if (flag(args, "--no-warmup")) {
            cfg.warmup = false;
        }
        return cfg;
    }

    private static ExtremeBench.Config extremeConfig(String[] args) {
        ExtremeBench.Config cfg = new ExtremeBench.Config();
        String outPath = opt(args, "--out", null);
        if (outPath != null) {
            cfg.outCsv = Path.of(outPath);
        }
        String mdPath = opt(args, "--md", null);
        if (mdPath != null) {
            cfg.outMd = Path.of(mdPath);
        }
        cfg.world = opt(args, "--world", cfg.world);
        String solidCsv = opt(args, "--solid-out", null);
        if (solidCsv != null) {
            cfg.solidOutCsv = Path.of(solidCsv);
        }
        String solidMd = opt(args, "--solid-md", null);
        if (solidMd != null) {
            cfg.solidOutMd = Path.of(solidMd);
        }
        cfg.provenance = opt(args, "--provenance", cfg.provenance);
        cfg.samples = intOpt(args, "--samples", cfg.samples);
        cfg.seed = longOpt(args, "--seed", cfg.seed);
        cfg.queueCapacity = intOpt(args, "--queue", cfg.queueCapacity);
        cfg.timeoutMs = longOpt(args, "--timeout-ms", cfg.timeoutMs);
        if (flag(args, "--no-resync")) {
            cfg.resync = false;
        }
        if (flag(args, "--no-gc")) {
            cfg.gc = false;
        }
        return cfg;
    }

    private static int session(String[] args, PrintStream out, PrintStream err, Path script) throws IOException {
        int[] g = parseGrid(opt(args, "--grid", "64"));
        int[] rg = parseRegions(opt(args, "--regions", "1,1,1"));
        int queue = intOpt(args, "--queue", 64);
        long windowMs = longOpt(args, "--window-ms", 250L);
        long timeoutMs = longOpt(args, "--timeout-ms", 5000L);
        Path workDir = Path.of(opt(args, "--work-dir", "starbeam-standalone-work")).toAbsolutePath().normalize();
        Files.createDirectories(workDir);

        VirtualWorld world = new VirtualWorld("standalone", g[0], g[1], g[2]);
        java.util.List<StandaloneService.RegionSpec> specs = StandaloneService.gridSpecs(world, rg[0], rg[1], rg[2]);
        StandaloneService svc = new StandaloneService(world, specs, queue, timeoutMs, windowMs);
        StandaloneShell shell = new StandaloneShell(svc, workDir, out);
        long t0 = System.nanoTime();
        try {
            out.println("Starbeam 1.1 standalone host (pure Java; no Minecraft/Paper)");
            out.println("world=" + world.name() + " " + g[0] + "x" + g[1] + "x" + g[2] + " regions=" + specs.size()
                    + " queue=" + queue + " coalesceWindowMs=" + windowMs + " timeoutMs=" + timeoutMs);
            for (StandaloneService.RegionSpec s : specs) {
                out.println("  region " + s.id() + " origin=(" + s.originX() + "," + s.originY() + "," + s.originZ()
                        + ") size=" + s.sizeX() + "x" + s.sizeY() + "x" + s.sizeZ());
            }
            out.println("workDir=" + workDir);
            int rc = script == null ? shell.runInteractive() : shell.runFile(script);
            out.println(String.format(Locale.ROOT, "session ended (%.1f ms, errors=%d) | %s", (System.nanoTime() - t0) / 1e6,
                    shell.errors(), svc.bridge().statsLine()));
            return rc;
        } finally {
            svc.close();
        }
    }
}
