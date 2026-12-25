package dev.starbeam.engine.brick;

import java.lang.management.ManagementFactory;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Locale;

/**
 * Self-contained benchmark for the two headline workloads:
 *   - a 94.8M-cell sealed cavity in a 512^3 world (the "hundred-million" target)
 *   - a 445.9M-cell sealed cavity in a full 1024^3 world
 *
 * The measured operation closes or opens the room by changing one tile of its tunnel. It pays
 * for the brick rescan, HDT edge changes, and the immediate player-facing queries.
 */
public final class BrickBenchmarkRunner {
    private BrickBenchmarkRunner() {
    }

    private static final class ScenarioResult {
        String name;
        HollowCube cube;
        StarbeamBrickEngine.Stats statsAfterInit;
        StarbeamBrickEngine.Stats statsAfterRun;
        int warmupPairs;
        long initNanos;
        long heapUsedAfterInitBytes;
        long[] updateNanos;
        long[] endToEndNanos;
        long[] pointClosedNanos;
        long[] pointOpenNanos;
        long[] globalClosedNanos;
        long[] globalOpenNanos;
        int updatesOverTenMs;
        int endToEndOverTenMs;
    }

    public static void run(String[] args) {
        try {
            int pairs512 = 5000;
            int pairs1024 = 2500;
            int warmupPairs = 2000;
            boolean quick = false;
            Path jsonOut = null;
            Path mdOut = null;
            boolean only512 = false;
            boolean only1024 = false;
            for (int i = 0; i < args.length; i++) {
                switch (args[i]) {
                    case "--quick" -> quick = true;
                    case "--out" -> jsonOut = Path.of(args[++i]);
                    case "--markdown" -> mdOut = Path.of(args[++i]);
                    case "--pairs" -> {
                        int p = Integer.parseInt(args[++i]);
                        pairs512 = p;
                        pairs1024 = Math.max(100, p / 2);
                    }
                    case "--warmup" -> warmupPairs = Integer.parseInt(args[++i]);
                    case "--only-512" -> only512 = true;
                    case "--only-1024" -> only1024 = true;
                    default -> throw new IllegalArgumentException("Unknown benchmark option: " + args[i]);
                }
            }
            if (quick) {
                pairs512 = 500;
                pairs1024 = 250;
                warmupPairs = 150;
            }
            warmupPairs &= ~1;
            List<ScenarioResult> results = new ArrayList<>();
            if (!only1024) {
                results.add(runScenario("cavity-94M", new HollowCube(512, 24, 4, true),
                        warmupPairs, pairs512));
            }
            if (!only512) {
                results.add(runScenario("world-1024", new HollowCube(1024, 128, 2, true),
                        warmupPairs, pairs1024));
            }
            String json = toJson(results, warmupPairs);
            if (jsonOut != null) {
                Path parent = jsonOut.toAbsolutePath().getParent();
                if (parent != null) {
                    Files.createDirectories(parent);
                }
                Files.writeString(jsonOut, json, StandardCharsets.UTF_8);
            }
            if (mdOut != null) {
                Path parent = mdOut.toAbsolutePath().getParent();
                if (parent != null) {
                    Files.createDirectories(parent);
                }
                Files.writeString(mdOut, toMarkdown(results, warmupPairs), StandardCharsets.UTF_8);
            }
            printSummary(results);
        } catch (Exception e) {
            throw new RuntimeException(e);
        }
    }

    private static ScenarioResult runScenario(String name, HollowCube cube, int warmupPairs,
                                              int measuredPairs) {
        int side = cube.side();
        int center = side / 2;
        int hx = cube.holeX();
        int hy = cube.holeY();
        int hz = cube.holeZ();

        long t0 = System.nanoTime();
        StarbeamBrickEngine engine = StarbeamBrickEngine.create(side, cube);
        ScenarioResult result = new ScenarioResult();
        result.name = name;
        result.cube = cube;
        result.warmupPairs = warmupPairs;
        result.initNanos = System.nanoTime() - t0;
        result.statsAfterInit = engine.stats();

        // Warm up both the engine's local/brick paths and the HDT replacement paths. Each pair is
        // one close + one open, so the world is left open for the first measured operation.
        for (int i = 0; i < warmupPairs; i++) {
            engine.setBlock(hx, hy, hz, true);
            engine.isAnyAirtight();
            engine.isCellAirtight(center, center, center);
            StarbeamBrickEngine.UpdateResult open = engine.setBlock(hx, hy, hz, false);
            if (open.airtightAfter) {
                throw new IllegalStateException("Warm-up failed to reopen the cavity");
            }
            engine.isAnyAirtight();
            engine.isCellAirtight(center, center, center);
        }
        System.gc();
        quietSleep(250);
        Runtime rt = Runtime.getRuntime();
        result.heapUsedAfterInitBytes = rt.totalMemory() - rt.freeMemory();

        result.updateNanos = new long[measuredPairs * 2];
        result.endToEndNanos = new long[measuredPairs * 2];
        for (int i = 0; i < result.updateNanos.length; i++) {
            boolean close = (i & 1) == 0;
            long a = System.nanoTime();
            StarbeamBrickEngine.UpdateResult change = engine.setBlock(hx, hy, hz, close);
            long b = System.nanoTime();
            boolean any = engine.isAnyAirtight();
            long c = System.nanoTime();
            boolean point = engine.isCellAirtight(center, center, center);
            long d = System.nanoTime();
            if (!change.changed || change.airtightAfter != close || any != close || point != close) {
                throw new IllegalStateException("Benchmark correctness check failed at update " + i);
            }
            result.updateNanos[i] = b - a;
            result.endToEndNanos[i] = d - a;
            if (result.updateNanos[i] > 10_000_000L) {
                result.updatesOverTenMs++;
            }
            if (result.endToEndNanos[i] > 10_000_000L) {
                result.endToEndOverTenMs++;
            }
        }
        result.statsAfterRun = engine.stats();
        if (engine.isAnyAirtight()) {
            engine.setBlock(hx, hy, hz, false);
        }

        // Point-query latency in both semantic states.
        result.pointClosedNanos = new long[50_000];
        StarbeamBrickEngine.UpdateResult close = engine.setBlock(hx, hy, hz, true);
        if (!close.airtightAfter || !engine.isCellAirtight(center, center, center)) {
            throw new IllegalStateException("Could not establish the closed state for point queries");
        }
        for (int i = 0; i < result.pointClosedNanos.length; i++) {
            long a = System.nanoTime();
            boolean v = engine.isCellAirtight(center, center, center);
            long b = System.nanoTime();
            if (!v) {
                throw new IllegalStateException("Closed point query returned false");
            }
            result.pointClosedNanos[i] = b - a;
        }
        result.globalClosedNanos = new long[50_000];
        for (int i = 0; i < result.globalClosedNanos.length; i++) {
            long a = System.nanoTime();
            boolean v = engine.isAnyAirtight();
            long b = System.nanoTime();
            if (!v) {
                throw new IllegalStateException("Global closed query lost the sealed state");
            }
            result.globalClosedNanos[i] = b - a;
        }

        StarbeamBrickEngine.UpdateResult open = engine.setBlock(hx, hy, hz, false);
        if (open.airtightAfter || engine.isCellAirtight(center, center, center)) {
            throw new IllegalStateException("Could not establish the open state for point queries");
        }
        result.pointOpenNanos = new long[50_000];
        for (int i = 0; i < result.pointOpenNanos.length; i++) {
            long a = System.nanoTime();
            boolean v = engine.isCellAirtight(center, center, center);
            long b = System.nanoTime();
            if (v) {
                throw new IllegalStateException("Open point query returned true");
            }
            result.pointOpenNanos[i] = b - a;
        }
        result.globalOpenNanos = new long[50_000];
        for (int i = 0; i < result.globalOpenNanos.length; i++) {
            long a = System.nanoTime();
            boolean v = engine.isAnyAirtight();
            long b = System.nanoTime();
            if (v) {
                throw new IllegalStateException("Global open query returned true");
            }
            result.globalOpenNanos[i] = b - a;
        }
        return result;
    }

    private static void quietSleep(long millis) {
        try {
            Thread.sleep(millis);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        }
    }

    private static final class Latency {
        final int n;
        final double meanMs;
        final double p50Ms;
        final double p90Ms;
        final double p99Ms;
        final double p999Ms;
        final double maxMs;
        final long p50Nanos;
        final long p99Nanos;
        final long maxNanos;
        final long over10Ms;

        Latency(long[] nanos) {
            n = nanos.length;
            long[] sorted = nanos.clone();
            Arrays.sort(sorted);
            double sum = 0;
            for (long value : nanos) {
                sum += value;
            }
            meanMs = sum / n / 1e6;
            p50Ms = percentile(sorted, 0.50) / 1e6;
            p90Ms = percentile(sorted, 0.90) / 1e6;
            p99Ms = percentile(sorted, 0.99) / 1e6;
            p999Ms = percentile(sorted, 0.999) / 1e6;
            maxMs = sorted[n - 1] / 1e6;
            p50Nanos = percentile(sorted, 0.50);
            p99Nanos = percentile(sorted, 0.99);
            maxNanos = sorted[n - 1];
            long over = 0;
            for (long value : nanos) {
                if (value > 10_000_000L) {
                    over++;
                }
            }
            over10Ms = over;
        }

        private static long percentile(long[] sorted, double p) {
            int index = (int) Math.ceil(sorted.length * p) - 1;
            if (index < 0) {
                index = 0;
            }
            if (index >= sorted.length) {
                index = sorted.length - 1;
            }
            return sorted[index];
        }
    }

    private static String toJson(List<ScenarioResult> results, int warmupPairs) {
        Runtime rt = Runtime.getRuntime();
        StringBuilder sb = new StringBuilder(8192);
        sb.append("{\n");
        sb.append("  \"engine\": \"airtight-engine\",\n");
        sb.append("  \"timestampUtc\": \"").append(Instant.now()).append("\",\n");
        sb.append("  \"environment\": {\n");
        sb.append("    \"javaVersion\": ").append(q(System.getProperty("java.version"))).append(",\n");
        sb.append("    \"javaVm\": ").append(q(System.getProperty("java.vm.name"))).append(",\n");
        sb.append("    \"os\": ").append(q(System.getProperty("os.name") + " " + System.getProperty("os.version"))).append(",\n");
        sb.append("    \"arch\": ").append(q(System.getProperty("os.arch"))).append(",\n");
        sb.append("    \"availableProcessors\": ").append(rt.availableProcessors()).append(",\n");
        sb.append("    \"maxHeapBytes\": ").append(rt.maxMemory()).append(",\n");
        sb.append("    \"jvmInputArguments\": [");
        List<String> jvmArgs = ManagementFactory.getRuntimeMXBean().getInputArguments();
        for (int i = 0; i < jvmArgs.size(); i++) {
            if (i > 0) sb.append(", ");
            sb.append(q(jvmArgs.get(i)));
        }
        sb.append("]\n  },\n");
        sb.append("  \"protocol\": {\"warmupPairsPerScenario\": ").append(warmupPairs)
                .append(", \"description\": \"close/open the single tunnel block; immediate global + point query; System.gc before timing\"},\n");
        sb.append("  \"scenarios\": [\n");
        for (int si = 0; si < results.size(); si++) {
            ScenarioResult r = results.get(si);
            Latency update = new Latency(r.updateNanos);
            Latency end = new Latency(r.endToEndNanos);
            Latency pointClosed = new Latency(r.pointClosedNanos);
            Latency pointOpen = new Latency(r.pointOpenNanos);
            Latency globalClosed = new Latency(r.globalClosedNanos);
            Latency globalOpen = new Latency(r.globalOpenNanos);
            sb.append("    {\n");
            sb.append("      \"name\": ").append(q(r.name)).append(",\n");
            sb.append("      \"side\": ").append(r.cube.side()).append(",\n");
            sb.append("      \"brickSize\": ").append(StarbeamBrickEngine.DEFAULT_BRICK_SIZE).append(",\n");
            sb.append("      \"interiorVolume\": ").append(r.cube.interiorVolume()).append(",\n");
            sb.append("      \"sealedVoidVolumeAfterClose\": ").append(r.cube.sealedVoidVolumeWithHoleClosed()).append(",\n");
            sb.append("      \"hole\": [").append(r.cube.holeX()).append(", ")
                    .append(r.cube.holeY()).append(", ").append(r.cube.holeZ()).append("],\n");
            sb.append("      \"initMillis\": ").append(fmt(r.initNanos / 1e6)).append(",\n");
            sb.append("      \"heapUsedAfterInitMiB\": ").append(fmt(r.heapUsedAfterInitBytes / 1048576.0)).append(",\n");
            sb.append("      \"statsAfterInit\": ").append(statsJson(r.statsAfterInit)).append(",\n");
            sb.append("      \"statsAfterRun\": ").append(statsJson(r.statsAfterRun)).append(",\n");
            sb.append("      \"updateOnly\": ").append(latencyJson(update)).append(",\n");
            sb.append("      \"updatePlusImmediateQueries\": ").append(latencyJson(end)).append(",\n");
            sb.append("      \"pointQueryClosed\": ").append(latencyJson(pointClosed)).append(",\n");
            sb.append("      \"pointQueryOpen\": ").append(latencyJson(pointOpen)).append(",\n");
            sb.append("      \"globalQueryClosed\": ").append(latencyJson(globalClosed)).append(",\n");
            sb.append("      \"globalQueryOpen\": ").append(latencyJson(globalOpen)).append("\n");
            sb.append("    }").append(si + 1 < results.size() ? "," : "").append("\n");
        }
        sb.append("  ]\n");
        sb.append("}\n");
        return sb.toString();
    }

    private static String statsJson(StarbeamBrickEngine.Stats s) {
        return "{\"bricks\": " + s.bricks()
                + ", \"solidCells\": " + s.solidCells()
                + ", \"airCells\": " + s.airCells()
                + ", \"localComponents\": " + s.localComponents()
                + ", \"graphVertices\": " + s.graphVertices()
                + ", \"graphEdges\": " + s.graphEdges()
                + ", \"sealedComponents\": " + s.sealedComponents()
                + ", \"version\": " + s.version() + "}";
    }

    private static String latencyJson(Latency x) {
        return "{\"n\": " + x.n
                + ", \"meanMs\": " + fmt(x.meanMs)
                + ", \"p50Ms\": " + fmt(x.p50Ms)
                + ", \"p90Ms\": " + fmt(x.p90Ms)
                + ", \"p99Ms\": " + fmt(x.p99Ms)
                + ", \"p999Ms\": " + fmt(x.p999Ms)
                + ", \"maxMs\": " + fmt(x.maxMs)
                + ", \"p50Ns\": " + x.p50Nanos
                + ", \"p99Ns\": " + x.p99Nanos
                + ", \"maxNs\": " + x.maxNanos
                + ", \"over10Ms\": " + x.over10Ms + "}";
    }

    private static String toMarkdown(List<ScenarioResult> results, int warmupPairs) {
        StringBuilder sb = new StringBuilder(4096);
        sb.append("# airtight-engine 内置性能基准\n\n");
        sb.append("- 时间：").append(Instant.now()).append("\n");
        sb.append("- JVM：").append(System.getProperty("java.version")).append(" / ")
                .append(System.getProperty("java.vm.name")).append("\n");
        sb.append("- 可用处理器：").append(Runtime.getRuntime().availableProcessors()).append("\n");
        sb.append("- JVM 参数：`")
                .append(String.join(" ", ManagementFactory.getRuntimeMXBean().getInputArguments()))
                .append("`\n");
        sb.append("- 预热：每个场景 ").append(warmupPairs).append(" 对 close/open 操作\n");
        sb.append("- 计时范围：`updateOnly` 是 `setBlock` 返回时间；`updatePlusImmediateQueries` 再加上紧接的 `isAnyAirtight()` 与 `isCellAirtight(center)`。\n");
        sb.append("- 每次操作交替封住/打开穿过顶壁的单格隧道；时间包含砖重扫、HDT 边更新；不是查询缓存命中率测试。\n\n");
        sb.append("| 场景 | 密封空腔体积 | 建图 (ms) | 操作 | 样本 | mean ms | p50 | p99 | p99.9 | max | >10ms |\n");
        sb.append("|---|---:|---:|---|---:|---:|---:|---:|---:|---:|---:|\n");
        for (ScenarioResult r : results) {
            Latency up = new Latency(r.updateNanos);
            Latency e2e = new Latency(r.endToEndNanos);
            sb.append("| ").append(r.name).append(" | ").append(r.cube.sealedVoidVolumeWithHoleClosed())
                    .append(" | ").append(fmt(r.initNanos / 1e6)).append(" | updateOnly | ")
                    .append(up.n).append(" | ").append(fmt(up.meanMs)).append(" | ").append(fmt(up.p50Ms))
                    .append(" | ").append(fmt(up.p99Ms)).append(" | ").append(fmt(up.p999Ms))
                    .append(" | ").append(fmt(up.maxMs)).append(" | ").append(up.over10Ms).append(" |\n");
            sb.append("| ").append(r.name).append(" | ").append(r.cube.sealedVoidVolumeWithHoleClosed())
                    .append(" | ").append(fmt(r.initNanos / 1e6)).append(" | update+queries | ")
                    .append(e2e.n).append(" | ").append(fmt(e2e.meanMs)).append(" | ").append(fmt(e2e.p50Ms))
                    .append(" | ").append(fmt(e2e.p99Ms)).append(" | ").append(fmt(e2e.p999Ms))
                    .append(" | ").append(fmt(e2e.maxMs)).append(" | ").append(e2e.over10Ms).append(" |\n");
        }
        sb.append("\n## 查询路径\n\n| 场景 | 状态 | 点查询 p50 (µs) | 点查询 p99 (µs) | 点查询 max (µs) | 全局查询 p50 (µs) | 全局查询 p99 (µs) | 全局查询 max (µs) |\n");
        sb.append("|---|---|---:|---:|---:|---:|---:|---:|\n");
        for (ScenarioResult r : results) {
            Latency pc = new Latency(r.pointClosedNanos);
            Latency po = new Latency(r.pointOpenNanos);
            Latency gc = new Latency(r.globalClosedNanos);
            Latency go = new Latency(r.globalOpenNanos);
            sb.append("| ").append(r.name).append(" | sealed | ").append(us(pc.p50Nanos))
                    .append(" | ").append(us(pc.p99Nanos)).append(" | ").append(us(pc.maxNanos))
                    .append(" | ").append(us(gc.p50Nanos)).append(" | ").append(us(gc.p99Nanos))
                    .append(" | ").append(us(gc.maxNanos)).append(" |\n");
            sb.append("| ").append(r.name).append(" | open | ").append(us(po.p50Nanos))
                    .append(" | ").append(us(po.p99Nanos)).append(" | ").append(us(po.maxNanos))
                    .append(" | ").append(us(go.p50Nanos)).append(" | ").append(us(go.p99Nanos))
                    .append(" | ").append(us(go.maxNanos)).append(" |\n");
        }
        sb.append("\n> 这些数字是一次运行的可复现实测值，不是所有硬件/所有 JVM 的最坏情况证明。JVM 垃圾回收、JIT 与操作系统调度仍会产生尾延迟；正式部署应固定堆、选用低暂停收集器并做 WCET 验证。\n");
        return sb.toString();
    }

    private static void printSummary(List<ScenarioResult> results) {
        System.out.println("BENCHMARK SUMMARY");
        for (ScenarioResult r : results) {
            Latency up = new Latency(r.updateNanos);
            Latency e2e = new Latency(r.endToEndNanos);
            System.out.printf(Locale.ROOT,
                    "%-12s side=%d cavity=%d init=%.1fms update mean=%.3f p99=%.3f max=%.3f ms; "
                            + "update+queries mean=%.3f p99=%.3f max=%.3f ms; >10ms=%d%n",
                    r.name, r.cube.side(), r.cube.sealedVoidVolumeWithHoleClosed(),
                    r.initNanos / 1e6, up.meanMs, up.p99Ms, up.maxMs,
                    e2e.meanMs, e2e.p99Ms, e2e.maxMs, e2e.over10Ms);
        }
    }

    private static String q(String value) {
        StringBuilder b = new StringBuilder(value.length() + 2);
        b.append('"');
        for (int i = 0; i < value.length(); i++) {
            char c = value.charAt(i);
            switch (c) {
                case '"' -> b.append("\\\"");
                case '\\' -> b.append("\\\\");
                case '\n' -> b.append("\\n");
                case '\r' -> b.append("\\r");
                case '\t' -> b.append("\\t");
                default -> {
                    if (c < 0x20) {
                        b.append(String.format("\\u%04x", (int) c));
                    } else {
                        b.append(c);
                    }
                }
            }
        }
        b.append('"');
        return b.toString();
    }

    private static String fmt(double value) {
        return String.format(Locale.ROOT, "%.4f", value);
    }

    private static String us(long nanos) {
        return String.format(Locale.ROOT, "%.3f", nanos / 1000.0);
    }
}
