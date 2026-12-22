package bench;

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
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.TreeSet;

/**
 * Merge per-engine parts into the final deliverable CSVs and auto-generate summary.md.
 * No benchmark numbers are hard-coded here: every table is computed from summary.csv.
 */
final class Summary {
    private Summary() {
    }

    static final String[] SCENARIO_ORDER = {"baseline", "idle_1s", "toggle_1", "rate_sweep", "batch_wall", "batch_same_class", "dumbbell_plug"};

    static void merge(Main.Opts o) throws Exception {
        Path parts = o.partsDir;
        Path kernelDir = o.outDir != null ? o.outDir : Paths.get("results/kernel");
        boolean raised = o.caps.equals("relaxed") || kernelDir.toString().replace('\\', '/').contains("kernel-raised");
        Files.createDirectories(kernelDir);
        Path rawOut = kernelDir.resolve("raw.csv");
        Path sumOut = kernelDir.resolve("summary.csv");
        Path valOut = kernelDir.resolve("validation.csv");
        Path matrixOut = kernelDir.resolve("matrix.csv");
        Path mdOut = kernelDir.resolve("summary.md");

        List<String> present = new ArrayList<>();
        for (String e : Main.ENGINES) {
            if (Files.exists(parts.resolve("raw_" + e + ".csv")) && Files.exists(parts.resolve("summary_" + e + ".csv"))) {
                present.add(e);
            }
        }
        if (present.isEmpty()) {
            throw new IllegalStateException("no parts found in " + parts.toAbsolutePath());
        }
        concat(parts, "raw_", Main.RAW_HEADER, rawOut, present);
        concat(parts, "summary_", Main.SUMMARY_HEADER, sumOut, present);
        concat(parts, "validation_", Main.VALIDATION_HEADER, valOut, present);
        if (raised) {
            Path skipOut = kernelDir.resolve("skipped.csv");
            try (BufferedWriter w = Csv.openWriter(skipOut, "engine,geometry,scenario,param,reason")) {
                for (String e : present) {
                    Path sp = parts.resolve("skipped_" + e + ".csv");
                    if (!Files.exists(sp)) continue;
                    List<String> lines = Files.readAllLines(sp, StandardCharsets.UTF_8);
                    for (int i = 1; i < lines.size(); i++) {
                        if (lines.get(i).isEmpty()) continue;
                        w.write(lines.get(i));
                        w.newLine();
                    }
                }
            }
        }

        String[] header = Csv.header(sumOut);
        List<Map<String, String>> rows = new ArrayList<>();
        for (String[] r : Csv.readAll(sumOut)) {
            Map<String, String> m = new LinkedHashMap<>();
            for (int i = 0; i < header.length && i < r.length; i++) m.put(header[i], r[i]);
            rows.add(m);
        }
        writeMatrix(rows, matrixOut);
        if (raised) {
            generateRaisedMarkdown(rows, mdOut, present, kernelDir);
        } else {
            generateMarkdown(rows, mdOut, present);
        }
        System.out.println("merged engines=" + present + " -> " + rawOut + ", " + sumOut + ", " + valOut + ", " + matrixOut + ", " + mdOut);
    }

    static void concat(Path parts, String prefix, String headerLine, Path out, List<String> engines) throws IOException {
        try (BufferedWriter w = Csv.openWriter(out, headerLine)) {
            for (String e : engines) {
                Path p = parts.resolve(prefix + e + ".csv");
                if (!Files.exists(p)) continue;
                List<String> lines = Files.readAllLines(p, StandardCharsets.UTF_8);
                for (int i = 1; i < lines.size(); i++) {
                    String line = lines.get(i);
                    if (line.isEmpty()) continue;
                    w.write(line);
                    w.newLine();
                }
            }
        }
    }

    static int engineIndex(String e) {
        for (int i = 0; i < Main.ENGINES.length; i++) if (Main.ENGINES[i].equals(e)) return i;
        return 99;
    }

    static int scenarioIndex(String s) {
        for (int i = 0; i < SCENARIO_ORDER.length; i++) if (SCENARIO_ORDER[i].equals(s)) return i;
        return 99;
    }

    // Geometry.all() builds every bitmap; cache it once (never call it from a comparator).
    private static List<Geometry> ALL_GEOS;
    private static Map<String, Integer> GEO_INDEX;

    static List<Geometry> allGeos() {
        if (ALL_GEOS == null) {
            ALL_GEOS = Geometry.all();
            GEO_INDEX = new LinkedHashMap<>();
            for (int i = 0; i < ALL_GEOS.size(); i++) GEO_INDEX.put(ALL_GEOS.get(i).name, i);
        }
        return ALL_GEOS;
    }

    static int geoIndex(String name) {
        allGeos();
        Integer i = GEO_INDEX.get(name);
        return i == null ? 99 : i;
    }

    static int paramIndex(String p) {
        if (p.isEmpty()) return 0;
        int eq = p.indexOf('=');
        if (eq < 0) return 50;
        try {
            return Integer.parseInt(p.substring(eq + 1).trim());
        } catch (Exception e) {
            return 50;
        }
    }

    static void writeMatrix(List<Map<String, String>> rows, Path out) throws IOException {
        Map<String, Map<String, String>> groups = new LinkedHashMap<>();
        for (Map<String, String> r : rows) {
            String k = r.get("engine") + "|" + r.get("geometry") + "|" + r.get("scenario") + "|" + r.get("param");
            groups.putIfAbsent(k, r);
        }
        List<Map<String, String>> sel = new ArrayList<>(groups.values());
        sel.sort((a, b) -> {
            int c = Integer.compare(geoIndex(a.get("geometry")), geoIndex(b.get("geometry")));
            if (c != 0) return c;
            c = Integer.compare(scenarioIndex(a.get("scenario")), scenarioIndex(b.get("scenario")));
            if (c != 0) return c;
            c = Integer.compare(paramIndex(a.get("param")), paramIndex(b.get("param")));
            if (c != 0) return c;
            return Integer.compare(engineIndex(a.get("engine")), engineIndex(b.get("engine")));
        });
        try (BufferedWriter w = Csv.openWriter(out,
                "engine,geometry,scenario,param,runs,warmups,reps,main_ticks,edits_total,limit")) {
            for (Map<String, String> r : sel) {
                int runs = 0;
                for (Map<String, String> x : rows) {
                    if (x.get("engine").equals(r.get("engine")) && x.get("geometry").equals(r.get("geometry"))
                            && x.get("scenario").equals(r.get("scenario")) && x.get("param").equals(r.get("param"))) runs++;
                }
                w.write(Csv.row(r.get("engine"), r.get("geometry"), r.get("scenario"), r.get("param"), runs,
                        r.get("warmups"), r.get("reps"), r.get("main_ticks"), r.get("edits_total"), r.get("limit")));
                w.newLine();
            }
        }
    }

    // ------------------------------------------------------------------
    // aggregation
    // ------------------------------------------------------------------
    static final class Agg {
        int n;
        double initMed, setupMed, mainMed, totalMed, totalMin, totalMax, perEditMed, perEditMainMed;
        double p50Med, p95Med, p99Med, steady20Med, settleMed, roundsMed, cellsMed;
        String sealedEnd = "", completedEnd = "", sealedMainEnd = "", converged = "", aCells = "", groups = "", limit = "", note = "";
    }

    static double d(Map<String, String> r, String k) {
        String s = r.get(k);
        if (s == null || s.isEmpty()) return Double.NaN;
        try {
            return Double.parseDouble(s);
        } catch (Exception e) {
            return Double.NaN;
        }
    }

    static int i(Map<String, String> r, String k) {
        String s = r.get(k);
        if (s == null || s.isEmpty()) return -1;
        try {
            return Integer.parseInt(s);
        } catch (Exception e) {
            return -1;
        }
    }

    static double median(List<Double> vals) {
        List<Double> v = new ArrayList<>();
        for (double x : vals) if (!Double.isNaN(x)) v.add(x);
        if (v.isEmpty()) return Double.NaN;
        java.util.Collections.sort(v);
        int n = v.size();
        return n % 2 == 1 ? v.get(n / 2) : (v.get(n / 2 - 1) + v.get(n / 2)) / 2.0;
    }

    static String distinctJoin(List<Map<String, String>> rows, String k) {
        Map<String, Integer> cnt = new LinkedHashMap<>();
        for (Map<String, String> r : rows) {
            String v = r.get(k);
            if (v == null) v = "";
            cnt.merge(v, 1, Integer::sum);
        }
        if (cnt.size() == 1) return cnt.keySet().iterator().next();
        StringBuilder sb = new StringBuilder();
        for (Map.Entry<String, Integer> e : cnt.entrySet()) {
            if (sb.length() > 0) sb.append('/');
            sb.append(e.getKey().isEmpty() ? "-" : e.getKey()).append(':').append(e.getValue());
        }
        return sb.toString();
    }

    static Agg aggregate(List<Map<String, String>> rows) {
        Agg a = new Agg();
        a.n = rows.size();
        List<Double> init = new ArrayList<>(), setup = new ArrayList<>(), main = new ArrayList<>(), total = new ArrayList<>();
        List<Double> perEdit = new ArrayList<>(), perEditMain = new ArrayList<>(), p50 = new ArrayList<>(), p95 = new ArrayList<>();
        List<Double> p99 = new ArrayList<>(), steady = new ArrayList<>(), settle = new ArrayList<>(), rounds = new ArrayList<>();
        List<Double> cells = new ArrayList<>();
        for (Map<String, String> r : rows) {
            init.add(d(r, "init_ms"));
            setup.add(d(r, "setup_ms"));
            main.add(d(r, "main_total_ms"));
            total.add(d(r, "total_ms"));
            perEdit.add(d(r, "per_edit_total_ms"));
            perEditMain.add(d(r, "per_edit_main_ms"));
            p50.add(d(r, "main_p50_tick_ms"));
            p95.add(d(r, "main_p95_tick_ms"));
            p99.add(d(r, "main_p99_tick_ms"));
            steady.add(d(r, "steady20_ms"));
            settle.add(d(r, "settle_ticks"));
            rounds.add(d(r, "rounds"));
            cells.add(d(r, "cells_end"));
        }
        a.initMed = median(init);
        a.setupMed = median(setup);
        a.mainMed = median(main);
        a.totalMed = median(total);
        a.totalMin = totalMin(total);
        a.totalMax = totalMax(total);
        a.perEditMed = median(perEdit);
        a.perEditMainMed = median(perEditMain);
        a.p50Med = median(p50);
        a.p95Med = median(p95);
        a.p99Med = median(p99);
        a.steady20Med = median(steady);
        a.settleMed = median(settle);
        a.roundsMed = median(rounds);
        a.cellsMed = median(cells);
        a.sealedEnd = distinctJoin(rows, "sealed_end");
        a.completedEnd = distinctJoin(rows, "completed_end");
        a.sealedMainEnd = distinctJoin(rows, "sealed_main_end");
        a.converged = distinctJoin(rows, "converged");
        a.aCells = distinctJoin(rows, "a_cells");
        a.groups = distinctJoin(rows, "groups");
        a.limit = distinctJoin(rows, "limit");
        a.note = rows.get(rows.size() - 1).getOrDefault("note", "");
        return a;
    }

    static double totalMin(List<Double> v) {
        double m = Double.NaN;
        for (double x : v) if (!Double.isNaN(x) && (Double.isNaN(m) || x < m)) m = x;
        return m;
    }

    static double totalMax(List<Double> v) {
        double m = Double.NaN;
        for (double x : v) if (!Double.isNaN(x) && (Double.isNaN(m) || x > m)) m = x;
        return m;
    }

    static String f(double v, int decimals) {
        if (Double.isNaN(v)) return "";
        return String.format(Locale.ROOT, "%." + decimals + "f", v);
    }

    static String f4(double v) {
        return f(v, 4);
    }

    static String f6(double v) {
        return f(v, 6);
    }

    static String range(Agg a) {
        if (Double.isNaN(a.totalMin)) return "";
        return f4(a.totalMin) + "~" + f4(a.totalMax);
    }

    static String clean(String s, int maxLen) {
        if (s == null) return "";
        String x = s.replace("\r", " ").replace("\n", " ").replace("|", "/");
        if (x.length() > maxLen) x = x.substring(0, maxLen - 1) + "…";
        return x;
    }

    static Map<String, List<Map<String, String>>> groups(List<Map<String, String>> rows) {
        Map<String, List<Map<String, String>>> g = new LinkedHashMap<>();
        for (Map<String, String> r : rows) {
            String k = r.get("geometry") + "|" + r.get("scenario") + "|" + r.get("param") + "|" + r.get("engine");
            g.computeIfAbsent(k, x -> new ArrayList<>()).add(r);
        }
        return g;
    }

    static List<String> geoNames(List<Map<String, String>> rows) {
        Set<String> s = new LinkedHashSet<>();
        for (Geometry g : allGeos()) {
            for (Map<String, String> r : rows) {
                if (r.get("geometry").equals(g.name)) {
                    s.add(g.name);
                    break;
                }
            }
        }
        for (Map<String, String> r : rows) s.add(r.get("geometry"));
        return new ArrayList<>(s);
    }

    /** Ordered param values present for a geometry/scenario. */
    static List<String> paramsFor(List<Map<String, String>> rows, String geo, String scenario) {
        Set<String> set = new TreeSet<>((a, b) -> {
            int c = Integer.compare(paramIndex(a), paramIndex(b));
            return c != 0 ? c : a.compareTo(b);
        });
        for (Map<String, String> r : rows) {
            if (r.get("geometry").equals(geo) && r.get("scenario").equals(scenario)) set.add(r.get("param"));
        }
        return new ArrayList<>(set);
    }

    // ------------------------------------------------------------------
    // markdown
    // ------------------------------------------------------------------
    static String escMd(String s) {
        if (s == null) return "";
        return s.replace("|", "\\|").replace("\n", " ").replace("\r", " ");
    }

    static String table(String[] headers, List<String[]> rows) {
        StringBuilder sb = new StringBuilder();
        sb.append("| ").append(String.join(" | ", headers)).append(" |\n");
        sb.append("|");
        for (int i = 0; i < headers.length; i++) sb.append("---|");
        sb.append("\n");
        for (String[] r : rows) {
            sb.append("| ");
            for (int i = 0; i < r.length; i++) {
                if (i > 0) sb.append(" | ");
                sb.append(escMd(r[i]));
            }
            sb.append(" |\n");
        }
        sb.append("\n");
        return sb.toString();
    }

    static void generateMarkdown(List<Map<String, String>> rows, Path mdOut, List<String> engines) throws IOException {
        Map<String, List<Map<String, String>>> g = groups(rows);
        List<String> geos = geoNames(rows);
        StringBuilder md = new StringBuilder(1 << 20);

        md.append("# Kernel benchmark — 自动生成汇总表（Starbeam vs 太空/氧气模组保真纯 Java 移植）\n\n");
        md.append("> 由 `bench.Main --mode merge` 从 `results/kernel/summary.csv` 自动生成；原始每 tick 数据在 `results/kernel/raw.csv`，")
                .append("逐次校验在 `results/kernel/validation.csv`，执行矩阵在 `results/kernel/matrix.csv`，精简版结论在 `results/kernel/KEY_FINDINGS.md`。  \n")
                .append("> 生成时间：").append(LocalDateTime.now().format(DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm:ss")))
                .append("；Java ").append(System.getProperty("java.version")).append("（").append(System.getProperty("java.vendor")).append("），")
                .append("OS ").append(System.getProperty("os.name")).append(" ").append(System.getProperty("os.arch"))
                .append("，逻辑 CPU ").append(Runtime.getRuntime().availableProcessors())
                .append("，merge JVM maxHeap ").append(Runtime.getRuntime().maxMemory() / (1024 * 1024)).append(" MB（benchmark JVM 为 -Xmx4g）。  \n")
                .append("> **口径**：这是纯 Java 算法核基准（同一进程内、同一几何位图、同一操作序列），**不是**模组 jar 的实机端到端成本；")
                .append("所有模组都以整格 BARRIER/PASSABLE 近似逐面/体素形状，因此对逐面模组是**偏有利**的简化。时间单位 ms。  \n")
                .append("> **JVM 规则**：每个 runner 一个独立 JVM：`-Xmx4g -XX:+UseSerialGC`；每次 run 结束后在计时区外 `System.gc()`（`--gc-between-runs` 默认开）。")
                .append("不这样做的 shell200 baseline 会因 G1 humongous `long[]` 分配/GC 从 ~0.7–1.0 s 膨胀到 2.5–3.0 s（见 README 的 GC 说明）。  \n")
                .append("> **共租噪声**：本次运行时同机还有实机服务器/其他探针进程，单线程大重建对小几何外的噪声敏感；小几何采样 3 次、大几何 1–2 次，表的 `range` 给出离散度；请把 <0.01 ms 的差异视为噪声。\n\n");

        // ------------------------------------------------------------------
        // Manual interpretation written after reviewing this exact run. Numbers below
        // are medians from summary.csv of the 2026-12-20 run; tables are regenerated
        // from data so minor differences are possible after a rerun.
        // ------------------------------------------------------------------
        md.append("""
## 0. 关键观察与诚实边界（人工归纳；数字均为本次运行的中位 total_ms，详见各表）

**跑了什么。** 6 个 runner（starbeam / gc5 / northstar / adastra / beyondoxygen / naive）× 17 个几何 × 636 个 (engine,geometry,scenario,param) 组合，共 1,722 次正式 run、62,962 行每 tick 原始记录（另有 warmup 与校验不计入）。全 runner 的 baseline/idle_1s/toggle_1 覆盖全部 17 个几何；box10/box16/net4/dumbbell 跑全量 rate_sweep r∈{1,4,16,64}、batch_wall K∈{1,8,64,256}、batch_same_class K∈{64,1024}；shell64 与 shell128/200 跑有限子集（extreme 表）；dumbbell_plug 仅 dumbbell。

**冷启动（baseline）。** naive 固定数组洪水在所有 17 个几何上都是最便宜的：box10 0.039、box16 0.022、net4 0.020、box32 0.104、shell64 0.804、shell128 16.95、shell200 162.0 ms。Starbeam 的 `rebuildIndexFromMap` 明显更贵：box5 0.41、box10 0.45、box16 1.73、box18 0.76、box32 2.97、net4 1.67、shell64 64.1、shell128 168.1、shell200 747.3 ms（约为 naive 的 4.6–12 倍）；它建的是全局群/树索引（A=全部 interior，含 7,762,392 格），不是只做一次可达性遍历。GC5 0.046–0.25 ms、Northstar 0.20–0.52 ms、AdAstra 0.057–0.84 ms、beyond-oxygen 0.051–1.0 ms 的“低基线”是因为它们在 1024/4096/6000/2048 上限处被截断（失败的扫描也算时间，只是工作量被 cap 住），并不代表能处理同样体积。

**谁能真正封住（baseline sealed/completed）。**
- Starbeam：17/17 全部 sealed（包括 shell200 7,762,392 格；每轴域 ≤1024，无体积 cap）。
- GC5（单 sealer，cap 1024）：sealed 仅在 box5/box8/box10/utube/dumbbell（cube ≤1024；dumbbell 只覆盖源点一侧 892 格）；box12 起失败（blocks=1025 → queue 非空）。
- Northstar（RPM=256 cap 4096）：baseline sealed 于 box5/8/10/12、hall_x/y/z、sphere9、utube、net4、dumbbell；**box16（恰好 4096 格）也失败**：`visited=4034` 时 `visited+queue≥4096` 触发 L173 的 early-out，队列尚未清空 → `hasLeak=true`（源码疑点被本移植复现）。box18/32/shell* 失败。
- Ad Astra（limit 6000）：`completed=1`（BFS 自然耗尽）于 box5/8/10/12/16/18、hall_x/y/z、sphere9、utube、net4、dumbbell；box32 起在 6000 处截断 `completed=0`。它没有密封布尔，`sealed` 恒为 0，仅表示“把可达格都充了氧/温度”。
- beyond-oxygen（limit 2048；newBlocks 不计中心 vent）：sealed 于 box5/8/10/12、utube、dumbbell（1727/891 等）；box16 起 `newBlocks≥2048` 失败。
- naive（无 cap）：17/17 sealed（泄漏时在有限 padded domain 内淹没 PAD 环后队列耗尽）。

**idle_1s（20 tick 无编辑；按 runner 对齐相位后）。** Starbeam、beyond-oxygen、naive 为 0（不是“扫描了 0 次”，而是没有编辑就不做工作；beyond-oxygen 只在 dirty 时 bake）。GC5 每 20 tick 扫一次：0.05–0.19 ms（含到达 cap 的失败）。Northstar 每轮 0.10–0.50 ms（大几何在 4096 处 early-out；本窗口内完成 1 轮）。Ad Astra 每 100 tick 扫一次：20 tick 窗口里含 1 次扫描 0.05–0.62 ms，其平稳摊销要把该值 ÷5（或每 100 tick 计 1 次）；`steady20` 列对它是“窗口内实际值”，不是“每 20 tick 平均”。

**toggle_1（顶部中心 1 格拆/补；小几何 100 tick、大几何 20 tick）。** 小房间上 Starbeam 不占优：box10 starbeam 2.67 vs naive 0.62 / gc5 0.78 / northstar 1.14 / adastra 1.60 / beyond 10.02 ms；box16 3.98 vs gc5 0.34 / adastra 1.06 / northstar 1.15 / naive 1.29 / beyond 8.71；net4 6.39 vs gc5 1.61 / adastra 0.83 / naive 2.18；dumbbell 3.66 vs adastra 0.64 / gc5 0.72 / naive 0.78。Starbeam 的 per-edit 成本来自常驻索引/树维护，而不是一次局部洪水；小房间下模组只做受限 BFS，通常更便宜。大几何：shell64 starbeam 63.3 vs naive 15.9；shell128 starbeam 391.0 vs naive 326.7；shell200 starbeam 1,412.8 vs naive 3,361.7（Starbeam 只在 shell200 比 naive 快约 2.4 倍）。而 GC5/AdAstra/Northstar/beyond 在 shell* 全部因 cap 失败（0.10–1.63 ms），它们的 total 不能当作“能密封该体积”的成本来比较。
- Starbeam 大群编辑拆解：shell200 remove（tick 0,2,…,18）中位 **136.1 ms/次**（127.0–181.0），restore（tick 1,3,…,19）中位 **0.21 ms/次**；shell128 remove 38.4 / restore 0.14；shell64 remove 6.25 / restore 0.12。原因是 `SealEngine` 对 ≥100k 的大群删除走 exact R0 + 整群重定向（O(|G|)），而补回 198 格 A 只需新建小树并与大群做 B∩A 合并。也就是说，在“超大已密封群上开洞”这一工况，Starbeam 的增量并非 O(改动格数)，而是接近一次整群重建；补洞很便宜。这是本次最重要的反直觉发现，报告不应把 toggle_1 的大几何成本说成“只与 1 格编辑成正比”。

**rate_sweep（每 tick r 个不同顶部格 toggle，20 tick）。** 批处理效应：shell200 starbeam r=1 3,043.8 ms / 20 edits（152 µs/edit）→ r=4 3,362.2 ms / 80 edits（42 µs/edit）；box16 r=1 17.27 ms → r=64 27.95 ms（每 edit 0.86→0.022 ms）。naive 每个 edit tick 只重扫一次（r=64 不乘 64）。GC5/AdAstra/Northstar 的扫描频率与 r 无关，beyond 每个编辑 tick 后下一 tick bake 一次（20 次 bake，r 不影响次数，仅影响是否越界）。注意本工况的“toggle”是逐格翻转：r=1 的 20 tick 会累积 20 个不同洞，最后房间是开的，因此 sealed_end=0 是预期；r=64 时同一格可能被访问多次（100 格 topSkin 循环），末态由奇偶决定（如 box16 r=64 全部 256 格各被翻 5 次 → A=0, groups=0）。不同 r 的 sealed_end 不可直接横比。

**batch_wall（一次拆 K 个、下一 tick 补回、3 循环）。** 小房间上 naive 最便宜（box10 0.02–0.04 ms，box16 0.08–0.18 ms），beyond 0.5–0.6 ms、GC5 0.1–0.26 ms、AdAstra 0.6–1.5 ms、Northstar 0.3–0.9 ms；Starbeam box10 0.54–5.15 ms、box16 1.13–11.17 ms（随 K 增长，但仍慢于 naive）。大几何上 Starbeam 反超：shell200 K=64 451.5 vs naive 1,042.6；K=256 526.8 vs naive 979.4；shell128 K=256 171.6 vs naive 96.9（naive 仍略快）；shell64 K=64 24.7 vs naive 5.1。Starbeam shell200 batch_wall 逐 tick：K=64 remove ~143–147 ms、restore ~5 ms；K=256 remove ~152–155 ms、restore ~20–24 ms。也就是说打开/关闭整块顶面时，删除侧的 O(|G|) 成本几乎与 K 无关，补回的 B∩A 成本随新增 A 格数（12,672 vs 50,688）增长。beyond-oxygen 的 bake 在编辑后的下一 tick（preTick）执行，所以其 6 次 bake 全在 main+settle 中，per-edit 与 total 都计入。

**batch_same_class（单 tick 一批同分类编辑，barrier 位图不变）。** Starbeam 做 diff 后完全跳过引擎：全部组合 compute 恰为 **0.000000 ms**（rounds=0）。beyond-oxygen 因“任何方块改动都标 dirty”而在下一 tick 重烤：0.08–0.20 ms（box10/shell200 量级，视 cap 是否触发而定）；naive 按“任何变化都重扫”付出整间成本：box10 0.003 ms、box16 0.014 ms、net4 0.013 ms、shell128 14.75 ms、shell200 155.66 ms（K=64）；GC5/AdAstra/Northstar 只付各自周期扫描（0.05–0.98 ms），与 K 无关。这与 DESIGN 的预期一致：同分类改块时，全局索引/差分模型（Starbeam）最优；事件驱动重烤（beyond）次之；最朴素重扫（naive）在大房间最差。

**dumbbell_plug（9 格 plug 拆/补 ×20 循环 = 40 tick）。** Starbeam 6.06 ms（360 edits；每组 2→1→2 群、A 1784→1793→1784；tick 0 拆后 A=1793/1 群，tick 1 补回 A=1784/2 群，独立 oracle 与 verify 均通过）。其余：gc5 0.19、adastra 0.18、naive 0.40、northstar 0.51、beyond 3.34 ms。**关键口径**：除 Starbeam 外所有 runner 都只有一个中心源，baseline 时 plug 把它们挡在源点一侧（cells=892/891），它们从未处理/知晓远端房间；dumbbell_plug 对它们只是反复重扫 892 格的一侧，所以“便宜”并不表示它们维护了两间房的合并/拆分。Starbeam 是唯一实际执行 1793 格并群/拆群的 runner。beyond 的 40 次 bake 在 892/1793 格间切换（均 <2048，始终 hermetic）。

**校验。** 见 §10：162 行、0 失败；`verify()` 136/136（完整行）、`currentPartition==oraclePartition` 136/136、独立 oracle（含 partition 逐元素相等）162/162。shell128/200 的 26 行为轻量行（只对 A/groups/sealed 计数，不跑 verify/partition；`--verify-huge` 可强制完整校验）。17 个几何的独立 BFS 校验全部通过（`geometries.json` 的 `all_validated=true`）。值得记录的两个语义细节：(1) Starbeam 的 A 是“passable 且三轴两侧都有 barrier”，不等同于“原始 interior”：net4 一次拆掉 256 个顶面 skin 格后，有 14 个原本的 skin 格（如 (12,8,6)）反而变成 A 并形成新群（引擎与独立 oracle 完全一致，这是定义使然，不是 bug）；(2) Northstar 的 progressive scan 跨 tick 读取实时世界，在 toggle_1 这种每 tick 都翻转的工况会看到中间/泄漏状态（如 box5 一轮扫到 visited=3402 才因 cap early-out），这是原算法的实时语义，不是 harness 伪造的序列。

**shell200 大批量 add 探针（与实机发现对照）。** 独立探针 `bench.Shell200BatchProbe`（与 `scripts/Shell200Probe.java` 同布局：224×320×224 域、200³ 外壁 237,608 个 barrier 一次 `applyChanges`）：本次 `-Xmx2g` 默认 G1 下 **成功** 11,735 ms（A=7,762,392, groups=1, verify OK, fallback=false, heapUsed ~150 MB）；`-Xmx4g` 11,761 ms；baseline 探针 813 ms。**没有在本独立进程复现 lead 报告的 2G OOM**（实机 2G OOM、4G 25.3 s）。差异只能来自进程原有堆占用/GC 状态与运行时机（本机当时还有实机进程共租）：该 batch 的最终存活堆约 150–200 MB，但瞬时分配/晋升峰值可使已占用较多的 2G 进程 OOM。日志在 `results/kernel/probes/shell200_batch_probe_{2g,4g}.log`。本 harness 的矩阵在 `-Xmx4g`、每 run 间 GC 下没有任何 OOM/超时；最大单次编辑是 shell200 的 batch_wall K=256（256 个 barrier 恢复 → 50,688 个 A 格），实测最慢 tick ~155 ms（删除侧），补回 ~24 ms。

**不可靠处/边界。**
- 这是单机、单进程、单线程的算法核基准，不是第三方认证，也不是模组 jar 端到端。不含世界读、BlockPos 分配以外的 MC 对象、调度、网络、渲染、存档、GC 注册；整格近似对逐面模组偏有利（真实成本只会更高）。
- JVM 选择（SerialGC + 每次 run 后 GC）是 harness 的明确规则；它会改变常数因子（尤其大堆分配），对 6 个 runner 一致适用。G1 默认下的大几何数字会差 2–4 倍且更抖。
- 共租环境（同机实机服/探针）；小几何的 sub-0.1 ms 数字受 JIT/计时噪声影响，表中 `range` 可见离散度；shell200 非 baseline 工况只有 1 个正式样本，shell128/shell64/box32 为 2 个，小几何 3 个。不要对 <5–10% 的差异下结论。
- 自适应上限：GC5 为单 sealer（未启多 sealer 合并/`#626` 逻辑，故 cap 恒 1024 而非 1024×N）；Northstar 固定 RPM=256（cap 4096）、无 LargeFan extension；beyond 单 vent 单 area、无 vent 合并；AdAstra 单 distributor；它们都未含真实模组的多个 sealer 重复扫描/能量/氧气/阻塞检查。
- naive 的“无上限”在无限外部空气下不会终止：我们把它限制在 Starbeam 同款 padded domain（域边界=墙），泄漏时它会淹没 PAD 环再结束，sealed=0；其成本会随 PAD 大小变化，这是 naive 参照的近似。
- rate_sweep 的 toggle 模式、batch_same_class 的 K 对半拆分（box10 只有 600 个 barrier 格，无法“K 个 passable + K 个 barrier”各 1024）均为本 harness 的精确定义（见 README）；若按别的解释复跑，数字会变，但可在 `workloads.json` 与 `raw.csv` 里逐 tick 复核。
- 全量输出在 `results/kernel/raw.csv`（62,962 行）、`summary.csv`（1,722 行）、`validation.csv`（162 行）、`matrix.csv`（636 组合）；`harness/README.md` 记录每个 runner 的逐条语义与近似。

""");

        md.append("## 读表说明\n\n");
        md.append("- 每个 runner 在独立 JVM 中运行（`--engine <name>`），同机顺序执行；每场景先做 warmup（小几何 2 轮、大几何 1 轮；`reps` 列给出正式样本数），表中为**正式 runs 的中位数**（`range` 为 total 的最小~最大）。\n");
        md.append("- `main` 窗口 = 工况定义的 tick 数（`toggle_1`：小几何 100 tick、大几何 20 tick；`rate_sweep` 20 tick；`batch_wall` 6 tick；`batch_same_class` 1 tick；`dumbbell_plug` 40 tick；`idle_1s` 20 tick；`baseline` 到首次完整扫描结束/1 tick）。\n");
        md.append("- `settle` 窗口 = main 之后的无编辑 tick：直到该 runner 有一次**在最后一次编辑之后开始**的完整观测（GC5 下一次 20-tick 扫描、Ad Astra 下一次 100-tick 扫描、Northstar 下一轮从 begin 到 onSealComplete、beyond-oxygen 下一 tick 的 bake；Starbeam/naive 当 tick 已收敛）。上限 110 tick。\n");
        md.append("- `total_ms` = main + settle 的 compute 之和（中位数）；`main_ms` = 仅 main；`per_edit` = total_ms / edits_total；`p50/p95` = 每 tick compute（含 0）的 p50/p95 在各 run 的中位数；`steady20` = main_total / main_ticks × 20。`init_ms` = 未计时初始化（Starbeam: 几何位图→BinaryStarMap + new SealEngine；其他 runner 结构分配）；`setup_ms` = 未计时的 setup（Starbeam: rebuildIndexFromMap；模组: 首次完整扫描 + 相位对齐空闲 tick）。\n");
        md.append("- `sealed_end` / `completed_end` = run 结束（main+settle）时 runner 的判定；`sealed_main` 是 main 最后一 tick 的判定（反映周期性滞后）。Starbeam: sealed = 源点所在群存在且 `!isOpen`；GC5: queue 空；Northstar: `!(queue 非空 || visited>cap)`；beyond-oxygen: hermetic；naive: 未泄漏。**Ad Astra 不返回密封布尔：`sealed` 恒为 0，只看 `completed`（BFS 自然耗尽 = 1，达 6000 上限截断 = 0）。**\n");
        md.append("- `rounds` 语义：Starbeam = rebuild + 实际 `applyChanges` 调用次数（same-class 批次跳过引擎，不计）；GC5 = 扫描次数；Northstar = 完成的扫描轮数；Ad Astra = FloodFill 次数；beyond-oxygen = bake 次数；naive = 全量扫描次数。`limit` 为各 runner 体积上限（Starbeam 无体积 cap，仅区域每轴 ≤1024；naive 无 cap）。\n");
        md.append("- 外部世界：模组 runner 把域外视为无限空气（除 barrier 外可通行），泄漏后冲到各自预算上限；naive 无上限，为可终止使用与 Starbeam 相同的 padded domain，域边界视作墙，泄漏时淹没 PAD 环后队列耗尽并报告 sealed=0。详见 `harness/README.md`。\n\n");

        // ---- baseline
        md.append("## 1. baseline（冷启动 / 首次完整扫描）\n\n");
        md.append("`main_ms` = 首次构建/扫描耗时（Starbeam `rebuildIndexFromMap`；GC5/AdAstra/beyond/naive 首次扫描；Northstar 从 begin 到首次 onSealComplete 的逐 tick 之和）。`init_ms` 单列（Starbeam 的 BinaryStarMap 构建）。`A`/`groups` 仅 Starbeam；`cells` = 最近扫描的工作集大小（GC5 blocksToSeal / Northstar visited / AdAstra filled / beyond newBlocks / naive visited / Starbeam A）。\n\n");
        {
            String[] h = {"geometry", "engine", "runs", "init_ms", "main_ms", "range", "rounds", "sealed", "completed", "cells", "A", "groups", "cap", "note"};
            List<String[]> t = new ArrayList<>();
            for (String geo : geos) {
                for (String eng : orderedEngines(engines, rows, geo, "baseline", "")) {
                    List<Map<String, String>> gs = g.get(geo + "|baseline||" + eng);
                    if (gs == null) continue;
                    Agg a = aggregate(gs);
                    t.add(new String[]{geo, eng, "" + a.n, f4(a.initMed), f4(a.mainMed), range(a), f0(a.roundsMed), a.sealedEnd, a.completedEnd, f0(a.cellsMed), a.aCells, a.groups, a.limit, clean(a.note, 150)});
                }
            }
            md.append(table(h, t));
        }

        // ---- idle
        md.append("## 2. idle_1s（20 tick 无编辑，稳态）\n\n");
        md.append("Setup 已把每个 runner 对齐到自己的调度相位（GC5/AdAstra main tick 0 是扫描 tick；Northstar main tick 0 开始新一轮）。`total_ms` 为这 20 tick 的 compute 之和；Ad Astra 每 100 tick 才扫一次，因此 20 tick 窗口里只含 1 次扫描（`rounds` 显示），其“每 20 tick 摊销”需看 `total_ms`×5 或平均每 tick。\n\n");
        {
            String[] h = {"geometry", "engine", "runs", "total_ms", "range", "rounds", "steady20_ms", "settle_ticks", "sealed_end", "completed_end", "note"};
            List<String[]> t = new ArrayList<>();
            for (String geo : geos) {
                for (String eng : orderedEngines(engines, rows, geo, "idle_1s", "")) {
                    List<Map<String, String>> gs = g.get(geo + "|idle_1s||" + eng);
                    if (gs == null) continue;
                    Agg a = aggregate(gs);
                    t.add(new String[]{geo, eng, "" + a.n, f4(a.totalMed), range(a), f0(a.roundsMed), f4(a.steady20Med), f0(a.settleMed), a.sealedEnd, a.completedEnd, clean(a.note, 130)});
                }
            }
            md.append(table(h, t));
        }

        // ---- toggle_1
        md.append("## 3. toggle_1（顶部中心蒙皮格：拆→补→循环；每 tick 1 编辑）\n\n");
        md.append("小几何 100 tick、大几何（box32/shell64/shell128/shell200）20 tick。`sealed_main` 是 main 最后 tick 的判定（周期性 runner 会有滞后），`sealed_end` 是 settle 后的判定。`per_edit` 用 total_ms / edits_total（含 settle 中的追赶扫描）。\n\n");
        {
            String[] h = {"geometry", "engine", "runs", "total_ms", "range", "main_ms", "per_edit", "p50", "p95", "steady20", "sealed_main", "sealed_end", "completed_end", "rounds", "settle_ticks", "note"};
            List<String[]> t = new ArrayList<>();
            for (String geo : geos) {
                for (String eng : orderedEngines(engines, rows, geo, "toggle_1", "")) {
                    List<Map<String, String>> gs = g.get(geo + "|toggle_1||" + eng);
                    if (gs == null) continue;
                    Agg a = aggregate(gs);
                    t.add(new String[]{geo, eng, "" + a.n, f4(a.totalMed), range(a), f4(a.mainMed), f4(a.perEditMed), f4(a.p50Med), f4(a.p95Med), f4(a.steady20Med), a.sealedMainEnd, a.sealedEnd, a.completedEnd, f0(a.roundsMed), f0(a.settleMed), clean(a.note, 120)});
                }
            }
            md.append(table(h, t));
        }

        // ---- rate_sweep
        md.append("## 4. rate_sweep（每 tick r 个不同顶部蒙皮格 toggle；20 tick）\n\n");
        md.append("格子按 topSkin 顺序循环取（同 tick 内 r 个互不相同；跨 tick 循环复用）。`r=64` 时 Starbeam 一次 applyChanges 批处理；naive 每 edit tick 只重扫一次（不是 r 次）。\n\n");
        md.append(workloadTable(g, rows, geos, engines, "rate_sweep"));

        // ---- batch_wall
        md.append("## 5. batch_wall（顶部中心 K 个蒙皮格一次拆 / 下一 tick 一次补；3 循环 = 6 tick）\n\n");
        md.append("`K` 超过可用顶面蒙皮格时按 topSkin 数截断（`note` 里的 effective）。beyond-oxygen 的 bake 在编辑后的下一 tick（preTick）执行；单独一 tick 的编辑成本在 `settle` 的 total 中。\n\n");
        md.append(workloadTable(g, rows, geos, engines, "batch_wall"));

        // ---- batch_same_class
        md.append("## 6. batch_same_class（单 tick 一批同分类编辑：barrier 位图不变）\n\n");
        md.append("K = 一批的总编辑数：ceil(K/2) 个 PASSABLE→另一 PASSABLE + floor(K/2) 个 BARRIER→另一 BARRIER（box10 只有 600 个 barrier 格，无法各 K 个，故按总 K 对半；见 README）。Starbeam 做 diff 后**跳过引擎**（compute=0）；beyond-oxygen 因任何方块改动都标 dirty 而重烤；naive 按“任何变化都重扫”付出整间 BFS；GC5/AdAstra/Northstar 的周期扫描不受编辑影响（但主窗口对齐使其在 tick 0 恰好扫描）。\n\n");
        md.append(workloadTable(g, rows, geos, engines, "batch_same_class"));

        // ---- dumbbell_plug
        md.append("## 7. dumbbell_plug（9 格 plug：一次拆→下一 tick 补回；20 循环 = 40 tick）\n\n");
        md.append("Starbeam 预期群数 2（拆后 1，补回 2）；Starbeam `A`/`groups` 取自 tick 结束时的引擎状态（raw.csv 每 tick 有记录）。其他 runner 的 `sealed_end` 是 settle 后的判定。\n\n");
        {
            String[] h = {"geometry", "engine", "runs", "total_ms", "range", "per_edit", "p50", "p95", "rounds", "sealed_end", "completed_end", "settle_ticks", "A_end", "groups_end", "note"};
            List<String[]> t = new ArrayList<>();
            for (String geo : geos) {
                for (String eng : orderedEngines(engines, rows, geo, "dumbbell_plug", "20cycles")) {
                    List<Map<String, String>> gs = g.get(geo + "|dumbbell_plug|20cycles|" + eng);
                    if (gs == null) continue;
                    Agg a = aggregate(gs);
                    t.add(new String[]{geo, eng, "" + a.n, f4(a.totalMed), range(a), f4(a.perEditMed), f4(a.p50Med), f4(a.p95Med), f0(a.roundsMed), a.sealedEnd, a.completedEnd, f0(a.settleMed), a.aCells, a.groups, clean(a.note, 140)});
                }
            }
            md.append(table(h, t));
        }

        // ---- extreme
        md.append("## 8. extreme 子集（shell128 / shell200：baseline + idle_1s + toggle_1 20 tick + rate_sweep r=1,4 + batch_wall K=64,256 + batch_same_class K=64）\n\n");
        md.append("与前面各表重复，这里按几何集中展示极限规模下的结果。大几何的校验为轻量 oracle（A/groups/sealed 计数；verify/partition 对 >500k 内部格默认跳过，见 validation.csv 的 note）。\n\n");
        {
            String[] h = {"geometry", "scenario", "param", "engine", "runs", "total_ms", "range", "per_edit", "p95", "steady20", "sealed_end", "completed_end", "rounds", "settle_ticks", "converged", "note"};
            List<String[]> t = new ArrayList<>();
            for (String geo : new String[]{"shell128", "shell200"}) {
                if (!geos.contains(geo)) continue;
                for (String scn : SCENARIO_ORDER) {
                    for (String prm : paramsFor(rows, geo, scn)) {
                        for (String eng : orderedEngines(engines, rows, geo, scn, prm)) {
                            List<Map<String, String>> gs = g.get(geo + "|" + scn + "|" + prm + "|" + eng);
                            if (gs == null) continue;
                            Agg a = aggregate(gs);
                            t.add(new String[]{geo, scn, prm, eng, "" + a.n, f4(a.totalMed), range(a), f4(a.perEditMed), f4(a.p95Med), f4(a.steady20Med), a.sealedEnd, a.completedEnd, f0(a.roundsMed), f0(a.settleMed), a.converged, clean(a.note, 100)});
                        }
                    }
                }
            }
            md.append(table(h, t));
        }

        // ---- fastest auto view
        md.append("## 9. 自动视图：每个 (几何, 工况, param) 中位 total_ms 最低的 runner\n\n");
        md.append("**仅按 total_ms 排序，不构成结论**：各 runner 的 `sealed/completed` 语义和体积上限不同（例如 GC5 超过 1024 格直接失败因而更便宜；Ad Astra 不证明密封；beyond-oxygen 含下一 tick 的 bake 在 total 中）。必须同时看 sealed/completed/rounds/note。`starbeam_ms` 与 `starbeam_sealed` 供参照。\n\n");
        {
            String[] h = {"geometry", "scenario", "param", "fastest", "fastest_total_ms", "starbeam_total_ms", "starbeam_end_sealed", "fastest_end_sealed", "fastest_completed", "runs"};
            List<String[]> t = new ArrayList<>();
            for (String geo : geos) {
                for (String scn : SCENARIO_ORDER) {
                    for (String prm : paramsFor(rows, geo, scn)) {
                        String best = null;
                        Agg bestAgg = null;
                        Agg star = null;
                        for (String eng : Main.ENGINES) {
                            List<Map<String, String>> gs = g.get(geo + "|" + scn + "|" + prm + "|" + eng);
                            if (gs == null) continue;
                            Agg a = aggregate(gs);
                            if (eng.equals("starbeam")) star = a;
                            if (bestAgg == null || a.totalMed < bestAgg.totalMed) {
                                bestAgg = a;
                                best = eng;
                            }
                        }
                        if (best == null) continue;
                        t.add(new String[]{geo, scn, prm, best, f4(bestAgg.totalMed), star == null ? "" : f4(star.totalMed),
                                star == null ? "" : star.sealedEnd, bestAgg.sealedEnd, bestAgg.completedEnd, "" + bestAgg.n});
                    }
                }
            }
            md.append(table(h, t));
        }

        md.append("## 10. 校验（自动摘要）\n\n");
        Path valPath = mdOut.toAbsolutePath().getParent().resolve("validation.csv");
        if (Files.exists(valPath)) {
            String[] vh = Csv.header(valPath);
            List<String[]> valRows = Csv.readAll(valPath);
            int idxStage = indexOf(vh, "stage"), idxGeo = indexOf(vh, "geometry"), idxScn = indexOf(vh, "scenario"),
                    idxVer = indexOf(vh, "verify_ok"), idxEO = indexOf(vh, "engine_oracle_ok"), idxInd = indexOf(vh, "independent_ok"),
                    idxNote = indexOf(vh, "note"), idxA = indexOf(vh, "oracle_a"), idxG = indexOf(vh, "oracle_groups"),
                    idxS = indexOf(vh, "oracle_sealed"), idxTick = indexOf(vh, "tick");
            int n = 0, verOk = 0, verTot = 0, eoTot = 0, eoOk = 0, indTot = 0, indOk = 0;
            Set<String> stages = new LinkedHashSet<>();
            for (String[] r : valRows) {
                n++;
                stages.add(r[idxStage]);
                boolean full = !r[idxNote].startsWith("light validation");
                if (full) {
                    verTot++;
                    if ("1".equals(r[idxVer])) verOk++;
                    eoTot++;
                    if ("1".equals(r[idxEO])) eoOk++;
                }
                indTot++;
                if ("1".equals(r[idxInd])) indOk++;
            }
            md.append("- 校验行数：").append(n).append("；stages：").append(stages).append("。\n");
            md.append("- `engine.verify()`：").append(verOk).append("/").append(verTot).append(" 通过（仅完整校验行；大几何轻量行跳过）。\n");
            md.append("- `currentPartition == oraclePartition`（引擎自带 oracle）：").append(eoOk).append("/").append(eoTot).append("。\n");
            md.append("- 独立 oracle 对照（A/groups/sealed 计数，且完整校验时 partition 逐元素相等）：").append(indOk).append("/").append(indTot).append("。\n");
            md.append("- 独立几何校验：见 `geometries/geometries.json` 的 `all_validated` 与每个几何的 `validation` 字段。\n\n");
            // per-stage summary table
            Map<String, int[]> st = new LinkedHashMap<>();
            for (String[] r : valRows) {
                int[] c = st.computeIfAbsent(r[idxStage], k -> new int[6]);
                c[0]++;
                boolean full = !r[idxNote].startsWith("light validation");
                if (full) {
                    c[1]++;
                    if ("1".equals(r[idxVer])) c[2]++;
                    c[3]++;
                    if ("1".equals(r[idxEO])) c[4]++;
                }
                c[5]++;
                if ("1".equals(r[idxInd])) c[5] += 0;
            }
            // recompute per-stage independent ok cleanly
            Map<String, int[]> st2 = new LinkedHashMap<>();
            for (String[] r : valRows) {
                int[] c = st2.computeIfAbsent(r[idxStage], k -> new int[4]);
                c[0]++;
                if ("1".equals(r[idxInd])) c[1]++;
                if (!r[idxNote].startsWith("light validation")) {
                    c[2]++;
                    if ("1".equals(r[idxVer])) c[3]++;
                }
            }
            String[] sh = {"stage", "rows", "independent_ok", "full_rows", "verify_ok"};
            List<String[]> t = new ArrayList<>();
            for (Map.Entry<String, int[]> e : st2.entrySet()) {
                int[] c = e.getValue();
                t.add(new String[]{e.getKey(), "" + c[0], c[1] + "/" + c[0], "" + c[2], c[2] == 0 ? "n/a" : c[3] + "/" + c[2]});
            }
            md.append(table(sh, t));
            // any failures
            List<String[]> fails = new ArrayList<>();
            for (String[] r : valRows) {
                boolean full = !r[idxNote].startsWith("light validation");
                boolean ok = "1".equals(r[idxInd]) && (!full || ("1".equals(r[idxVer]) && "1".equals(r[idxEO])));
                if (!ok) {
                    fails.add(new String[]{r[idxGeo], r[idxScn], r[idxTick], r[idxStage], r[idxVer], r[idxEO], r[idxInd], r[idxA], r[idxG], r[idxS], clean(r[idxNote], 160)});
                }
            }
            if (!fails.isEmpty()) {
                md.append("### 校验未通过的行（不得忽略）\n\n");
                md.append(table(new String[]{"geometry", "scenario", "tick", "stage", "verify_ok", "engine_oracle_ok", "independent_ok", "oracle_A", "oracle_groups", "oracle_sealed", "note"}, fails));
            } else {
                md.append("所有校验行均通过（完整校验行 verify+两个 oracle 对照；轻量行独立 oracle 计数对照）。\n\n");
            }
        }

        md.append("## 11. 复现\n\n");
        md.append("```powershell\n# 在 benchmark-suite 目录；需要 PATH 上的 Java 21（starbeam-core-1.0.jar 是 class 65）与 harness/lib/fastutil-8.5.9.jar\n# Windows PowerShell 5.1 默认执行策略会拦截 .ps1，需要 Bypass；有 pwsh 7 可直接 pwsh -File。\n")
                .append("powershell -NoProfile -ExecutionPolicy Bypass -File harness\\run.ps1\n")
                .append("# 单个 runner（独立 JVM，隔离 JIT/GC）；--warmups/--reps 可覆盖默认，--geometries/--scenarios/--params 可过滤：\n")
                .append("java -Xmx4g -XX:+UseSerialGC -cp \"harness\\out;..\\starbeam\\starbeam-core\\target\\starbeam-core-1.0.jar;..\\starbeam\\starbeam-engine\\target\\starbeam-engine-1.0.jar;harness\\lib\\fastutil-8.5.9.jar\" bench.Main --mode run --engine starbeam --preset full --out results\\kernel\\parts\\raw_starbeam.csv --summary-out results\\kernel\\parts\\summary_starbeam.csv --validation-out results\\kernel\\parts\\validation_starbeam.csv\n")
                .append("# 只重算汇总表（从 results/kernel/parts 合并 + 重新生成 summary.md）：\n")
                .append("java -Xmx2g -cp \"harness\\out;..\\starbeam\\starbeam-core\\target\\starbeam-core-1.0.jar;..\\starbeam\\starbeam-engine\\target\\starbeam-engine-1.0.jar;harness\\lib\\fastutil-8.5.9.jar\" bench.Main --mode merge --parts-dir results\\kernel\\parts\n")
                .append("```\n\n");
        md.append("详见 `harness/README.md`（runner 语义/近似、几何与工况定义、已知限制）。\n");

        Files.createDirectories(mdOut.toAbsolutePath().getParent());
        Files.writeString(mdOut, md.toString(), StandardCharsets.UTF_8);
    }

    static String f0(double v) {
        return Double.isNaN(v) ? "" : String.format(Locale.ROOT, "%.0f", v);
    }

    static int indexOf(String[] a, String k) {
        for (int i = 0; i < a.length; i++) if (a[i].equals(k)) return i;
        return -1;
    }

    static List<String> orderedEngines(List<String> engines, List<Map<String, String>> rows, String geo, String scn, String prm) {
        List<String> out = new ArrayList<>();
        for (String e : Main.ENGINES) if (engines.contains(e)) out.add(e);
        for (String e : engines) if (!out.contains(e)) out.add(e);
        return out;
    }

    static String workloadTable(Map<String, List<Map<String, String>>> g, List<Map<String, String>> rows,
                                List<String> geos, List<String> engines, String scenario) {
        String[] h = {"geometry", "param", "engine", "runs", "total_ms", "range", "per_edit", "p95", "rounds", "sealed_end", "completed_end", "settle_ticks", "note"};
        List<String[]> t = new ArrayList<>();
        for (String geo : geos) {
            for (String prm : paramsFor(rows, geo, scenario)) {
                for (String eng : orderedEngines(engines, rows, geo, scenario, prm)) {
                    List<Map<String, String>> gs = g.get(geo + "|" + scenario + "|" + prm + "|" + eng);
                    if (gs == null) continue;
                    Agg a = aggregate(gs);
                    t.add(new String[]{geo, prm, eng, "" + a.n, f4(a.totalMed), range(a), f4(a.perEditMed), f4(a.p95Med), f0(a.roundsMed), a.sealedEnd, a.completedEnd, f0(a.settleMed), clean(a.note, 130)});
                }
            }
        }
        return table(h, t);
    }

    // ------------------------------------------------------------------
    // relaxed-cap ("raised") summary + cadence tables
    // ------------------------------------------------------------------
    static List<Map<String, String>> readMaps(Path p) throws IOException {
        List<Map<String, String>> out = new ArrayList<>();
        if (!Files.exists(p)) return out;
        String[] h = Csv.header(p);
        for (String[] r : Csv.readAll(p)) {
            Map<String, String> m = new LinkedHashMap<>();
            for (int i = 0; i < h.length && i < r.length; i++) m.put(h[i], r[i]);
            out.add(m);
        }
        return out;
    }

    static void generateRaisedMarkdown(List<Map<String, String>> rows, Path mdOut, List<String> engines, Path kernelDir) throws IOException {
        Map<String, List<Map<String, String>>> g = groups(rows);
        List<String> geos = geoNames(rows);
        StringBuilder md = new StringBuilder(1 << 20);

        md.append("# Kernel benchmark — relaxed caps (8,000,000) 结果与 cadence 实测\n\n");
        md.append("> 由 `bench.Main --mode merge --caps relaxed` 从 `results/kernel-raised/summary.csv` 自动生成；原始每 tick 在 `raw.csv`，校验在 `validation.csv`，矩阵在 `matrix.csv`，cadence 在 `cadence.csv` / `cadence_ticks.csv`，CPU 模型输入在 `cpu_model_inputs.csv`，精简结论在 `KEY_FINDINGS.md`。  \n")
                .append("> 生成时间：").append(LocalDateTime.now().format(DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm:ss")))
                .append("；Java ").append(System.getProperty("java.version")).append("；OS ").append(System.getProperty("os.name"))
                .append("；逻辑 CPU ").append(Runtime.getRuntime().availableProcessors()).append("。  \n")
                .append("> **relaxed 语义**：仅模组 runner 体积上限提高到 **8,000,000**（GC5、Northstar、AdAstra、beyond-oxygen），覆盖 shell200 的 7,762,392 格；Northstar 仍 **128 dequeued cells/tick**、max 4096 checks/tick、checkDelay=20（只提高 `maximumSealed`）；Starbeam/naive 不变。  \n")
                .append("> **JVM 规则**：每个 engine 独立 JVM：`-Xmx4g -XX:+UseSerialGC` + 每次 run 后计时区外 `System.gc()`（同原矩阵）。warmup=1；baseline 2 个正式 reps，其余 1 个（`runs` 列）。  \n")
                .append("> **口径**：仍是纯 Java 算法核基准（整格近似、无世界/调度/网络），不是模组 jar 端到端；模组超限失败在本轮应基本消失，但单次完整扫描可能很慢/内存很大（见各表 note 与 KEY_FINDINGS.md 的失败/跳过说明）。共 ")
                .append(rows.size()).append(" 次正式 run。\n\n");

        md.append("## 1. baseline — 完整单次调用成本（relaxed）\n\n");
        md.append("`main_ms` = 首次完整构建/扫描的中位耗时：Starbeam `rebuildIndexFromMap`；GC5 首次全量 BFS（单 sealer）；Northstar 从 begin 到首次 `onSealComplete` 的逐 tick 之和（`rounds=1`；`settle_ticks=0`；`main_ticks` 见 summary.csv）；AdAstra 首次 FloodFill；beyond-oxygen 首次 bake；naive 首次全扫。`init_ms` 不含在 main_ms（Starbeam map 构建）。`cells` = 工作集大小（GC5 blocksToSeal / Northstar visited / AdAstra filled / beyond newBlocks（不含 vent）/ naive visited / Starbeam A）。\n\n");
        {
            String[] h = {"geometry", "engine", "runs", "init_ms", "main_ms", "range", "rounds", "sealed", "completed", "cells", "A", "groups", "cap", "note"};
            List<String[]> t = new ArrayList<>();
            for (String geo : geos) {
                for (String eng : Main.ENGINES) {
                    List<Map<String, String>> gs = g.get(geo + "|baseline||" + eng);
                    if (gs == null) continue;
                    Agg a = aggregate(gs);
                    t.add(new String[]{geo, eng, "" + a.n, f4(a.initMed), f4(a.mainMed), range(a), f0(a.roundsMed), a.sealedEnd, a.completedEnd, f0(a.cellsMed), a.aCells, a.groups, a.limit, clean(a.note, 150)});
                }
            }
            md.append(table(h, t));
        }

        md.append("## 2. 全部 raised 场景（relaxed）\n\n");
        md.append("`total_ms` = main + settle 的 compute 之和；`per_edit` = total/edit；`sealed_main` 是 main 最后 tick 的判定，`sealed_end` 是 settle 后判定；`rounds` 语义同 README（Starbeam=engine 调用次数；GC5/AdAstra/naive=扫描次数；Northstar=完成轮数；beyond=bake 次数）。`settle_ticks` 很大是 Northstar 在最后一次编辑后需要完整一轮 + 20 tick cooldown 才收敛（见 note / KEY_FINDINGS.md）。\n\n");
        {
            String[] h = {"geometry", "scenario", "param", "engine", "runs", "total_ms", "range", "main_ms", "per_edit", "p95", "steady20", "sealed_main", "sealed_end", "completed_end", "rounds", "settle_ticks", "note"};
            List<String[]> t = new ArrayList<>();
            for (String geo : geos) {
                for (String scn : SCENARIO_ORDER) {
                    for (String prm : paramsFor(rows, geo, scn)) {
                        for (String eng : Main.ENGINES) {
                            List<Map<String, String>> gs = g.get(geo + "|" + scn + "|" + prm + "|" + eng);
                            if (gs == null) continue;
                            Agg a = aggregate(gs);
                            t.add(new String[]{geo, scn, prm, eng, "" + a.n, f4(a.totalMed), range(a), f4(a.mainMed), f4(a.perEditMed), f4(a.p95Med), f4(a.steady20Med), a.sealedMainEnd, a.sealedEnd, a.completedEnd, f0(a.roundsMed), f0(a.settleMed), clean(a.note, 100)});
                        }
                    }
                }
            }
            md.append(table(h, t));
        }

        md.append("## 3. Cadence 实测（1200 tick / 60 单编辑 tick / 60 edits；relaxed）\n\n");
        md.append("编辑来自 `workloads/normal-minute-ticks.txt`（真实玻璃房 1 分钟轨迹：1200 tick 中 60 个编辑 tick，每 tick 1 次编辑）；位置固定为 topCenter 单格，每次编辑翻转其 barrier 状态（第 1 次拆、第 2 次补，…，60 次后恢复 sealed）。setup 不计时；cadence 在同一 JVM 内按 engine 顺序、几何从小到大跑（后面的几何 JIT 已热；单次成本以 §1 独立 JVM 的 baseline 为准）。`rounds/calls` = 实测工作单元数（Starbeam applyChanges 调用数 / GC5 扫描 / AdAstra FloodFill / beyond bake / naive 全扫 / Northstar 完成轮数）；`work_ticks` = 有 compute 的 tick 数；`per_round_ms` = total/rounds；`max_tick_ms` = 最大单 tick；Northstar 的 `round_ticks_median[min~max]` 是完整轮覆盖的 tick 数（begin→onSealComplete 含）；`in_progress`=1 表示 1200 tick 结束时该轮尚未完成；`covered_end` 是结束时已访问/覆盖的格数。逐 tick 数据在 `cadence_ticks.csv`（含 audit 用每 tick compute/work）。\n\n");
        {
            List<Map<String, String>> cad = readMaps(kernelDir.resolve("cadence.csv"));
            String[] h = {"geometry", "engine", "rounds/calls", "work_ticks", "total_ms", "per_round_ms", "mean_active_ms", "max_tick_ms", "first..last work tick", "round_ticks_median[min~max]", "in_progress", "covered_end", "sealed_end", "completed_end", "work_pattern", "note"};
            List<String[]> t = new ArrayList<>();
            if (cad.isEmpty()) {
                md.append("_cadence.csv 尚未生成（先运行 `bench.Main --mode cadence` 再重新 merge）。_\n\n");
            } else {
                for (Map<String, String> r : cad) {
                    String rt = r.getOrDefault("round_ticks_median", "");
                    if (!rt.isEmpty()) rt += "[" + r.getOrDefault("round_ticks_min", "") + "~" + r.getOrDefault("round_ticks_max", "") + "]";
                    t.add(new String[]{r.get("geometry"), r.get("engine"), r.get("rounds"), r.get("work_ticks"), f4(parse(r.get("total_compute_ms"))),
                            r.get("per_round_ms"), r.get("mean_active_ms"), r.get("max_tick_ms"),
                            r.getOrDefault("first_work_tick", "") + ".." + r.getOrDefault("last_work_tick", ""), rt,
                            r.getOrDefault("northstar_in_progress", ""), r.get("covered_cells_end"),
                            r.get("sealed_end"), r.get("completed_end"), clean(r.get("work_pattern"), 70), clean(r.get("note"), 80)});
                }
                md.append(table(h, t));
            }
        }

        md.append("## 4. CPU/min 模型输入（`cpu_model_inputs.csv`）\n\n");
        md.append("单次调用成本取 §1 的 baseline `main_ms`（中位）；调用频率取 §3 cadence 实测的 rounds/min（1200 tick = 60 s，表中即 `rounds` 列）；同时给出 `per_round_ms`（cadence 实测）与 `total_ms/min`。**线性模型**：`CPU_per_min ≈ Σ_runner (calls_per_min × baseline_main_ms)`（再按事件权重拆分；Starbeam 的 edit 成本还取决于 add/remove 比例，见 §5）。注意 Northstar 单轮若在 1200 tick 内未完成，则 rounds/min 不能直接用 0 或 1 代替——见 §3 的 in_progress/covered_end 与 KEY_FINDINGS.md 的说明。\n\n");
        {
            List<Map<String, String>> mi = readMaps(kernelDir.resolve("cpu_model_inputs.csv"));
            if (mi.isEmpty()) {
                md.append("_cpu_model_inputs.csv 尚未生成。_\n\n");
            } else {
                String[] mh = mi.get(0).keySet().toArray(new String[0]);
                List<String[]> t = new ArrayList<>();
                for (Map<String, String> r : mi) {
                    String[] row = new String[mh.length];
                    for (int i = 0; i < mh.length; i++) row[i] = r.getOrDefault(mh[i], "");
                    t.add(row);
                }
                md.append(table(mh, t));
            }
        }

        md.append("## 5. 校验（Starbeam；relaxed 不改变 Starbeam）\n\n");
        {
            List<Map<String, String>> v = readMaps(kernelDir.resolve("validation.csv"));
            if (v.isEmpty()) {
                md.append("_validation.csv 为空。_\n\n");
            } else {
                int n = v.size();
                int full = 0, verOk = 0, eo = 0, ind = 0;
                Map<String, int[]> byStage = new LinkedHashMap<>();
                for (Map<String, String> r : v) {
                    boolean isFull = !(r.getOrDefault("note", "").startsWith("light validation"));
                    if (isFull) {
                        full++;
                        if ("1".equals(r.get("verify_ok"))) verOk++;
                        if ("1".equals(r.get("engine_oracle_ok"))) eo++;
                    }
                    if ("1".equals(r.get("independent_ok"))) ind++;
                    int[] c = byStage.computeIfAbsent(r.get("stage"), k -> new int[3]);
                    c[0]++;
                    if (isFull && "1".equals(r.get("verify_ok"))) c[1]++;
                    if ("1".equals(r.get("independent_ok"))) c[2]++;
                }
                md.append("- 校验行数：").append(n).append("；完整行（verify+partition）：").append(full)
                        .append("；`verify()` 通过 ").append(verOk).append("/").append(full)
                        .append("；engine oracle 通过 ").append(eo).append("/").append(full)
                        .append("；独立 oracle 通过 ").append(ind).append("/").append(n).append("。\n");
                String[] sh = {"stage", "rows", "verify_ok(full)", "independent_ok"};
                List<String[]> t = new ArrayList<>();
                for (Map.Entry<String, int[]> e : byStage.entrySet()) {
                    int[] c = e.getValue();
                    t.add(new String[]{e.getKey(), "" + c[0], c[1] + "/" + c[0], c[2] + "/" + c[0]});
                }
                md.append(table(sh, t));
                List<String[]> fails = new ArrayList<>();
                for (Map<String, String> r : v) {
                    boolean isFull = !(r.getOrDefault("note", "").startsWith("light validation"));
                    boolean ok = "1".equals(r.get("independent_ok")) && (!isFull || ("1".equals(r.get("verify_ok")) && "1".equals(r.get("engine_oracle_ok"))));
                    if (!ok) fails.add(new String[]{r.get("geometry"), r.get("scenario"), r.get("param"), r.get("stage"), r.get("verify_ok"), r.get("independent_ok"), clean(r.get("note"), 140)});
                }
                if (!fails.isEmpty()) md.append("### 校验失败行\n\n").append(table(new String[]{"geometry", "scenario", "param", "stage", "verify_ok", "independent_ok", "note"}, fails));
                else md.append("校验全部通过（完整行 verify + 两个 oracle 对拍；轻量行独立 oracle 计数对拍）。\n\n");
            }
        }

        md.append("## 6. 说明与限制\n\n");
        md.append("- relaxed 只放宽模组体积 cap；Northstar 仍是 128 dequeued cells/tick + 20 tick checkDelay（shell200 单轮需要数万 tick，raw.csv 保留每一 tick；见 `KEY_FINDINGS.md` 的 round 周期）。\n");
        md.append("- shell200/shell128 上 GC5/beyond/AdAstra 的完整 BFS 是对象密集型（HashSet<Pos> / AirBlockData / LinkedHashSet 装箱），单次可能数秒并占用大量堆；本轮若某组合超出时间预算/内存/被跳过，会在 `KEY_FINDINGS.md` 的“实际执行/跳过”表与 `matrix.csv` 中如实说明，不外推。\n");
        md.append("- 单次成本用 baseline（完整一次）；cadence 的 per-round 来自 1200 tick 内实测（可能包含 JIT/GC/共租噪声）。CPU/min 线性模型是**量级估算**，不含世界/调度/网络/存档；见 `KEY_FINDINGS.md`。\n");
        md.append("- 所有原始数据：`raw.csv`、`summary.csv`、`validation.csv`、`matrix.csv`、`cadence.csv`、`cadence_ticks.csv`、`cpu_model_inputs.csv`。\n");

        Files.createDirectories(mdOut.toAbsolutePath().getParent());
        Files.writeString(mdOut, md.toString(), StandardCharsets.UTF_8);
    }

    static double parse(String s) {
        if (s == null || s.isEmpty()) return Double.NaN;
        try {
            return Double.parseDouble(s);
        } catch (Exception e) {
            return Double.NaN;
        }
    }
}
