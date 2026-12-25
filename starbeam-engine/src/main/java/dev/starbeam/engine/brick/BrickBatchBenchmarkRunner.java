package dev.starbeam.engine.brick;

import java.lang.management.ManagementFactory;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Random;

/**
 * Bulk-update benchmark: transactional 100-cell plugs, 125-cell split/merge of a ~95M-cell
 * cavity, locally random and world-scattered random edits, and mass destruction/repair of 125
 * simultaneously maintained small cavities.
 */
public final class BrickBatchBenchmarkRunner {
    private BrickBatchBenchmarkRunner() {
    }

    private static final class Phase {
        final String name;
        final long[] updateNs;
        final long[] endToEndNs;
        final int[] affectedBricks;

        Phase(String name, int n) {
            this.name = name;
            this.updateNs = new long[n];
            this.endToEndNs = new long[n];
            this.affectedBricks = new int[n];
        }
    }

    private static final class ScenarioResult {
        String name;
        String description;
        int side;
        int brickSize;
        long initNs;
        int warmupPairs;
        StarbeamBrickEngine.Stats statsAfterInit;
        StarbeamBrickEngine.Stats statsAfterRun;
        final List<Phase> phases = new ArrayList<>();
    }

    public static void run(String[] args) {
        try {
            boolean quick = false;
            Path jsonOut = null;
            Path mdOut = null;
            for (int i = 0; i < args.length; i++) {
                switch (args[i]) {
                    case "--quick" -> quick = true;
                    case "--out" -> jsonOut = Path.of(args[++i]);
                    case "--markdown" -> mdOut = Path.of(args[++i]);
                    default -> throw new IllegalArgumentException("Unknown batch-benchmark option: " + args[i]);
                }
            }
            int splitPairs = quick ? 60 : 500;
            int plugPairs = quick ? 60 : 500;
            int localBatches = quick ? 60 : 500;
            int scatterBatches = quick ? 20 : 200;
            int scatterWarmup = quick ? 10 : 100;
            int smallPairs = quick ? 40 : 300;
            int warm = quick ? 20 : 250;

            List<ScenarioResult> results = new ArrayList<>();
            results.add(partitionSplit(splitPairs, warm));
            results.add(outerPlug(plugPairs, warm));
            results.add(localRandom(localBatches, warm));
            results.add(scatteredRandom(scatterBatches, scatterWarmup, 32));
            results.add(scatteredRandom(scatterBatches, scatterWarmup, 16));
            results.add(manySmall(smallPairs, warm / 2));
            String json = toJson(results);
            if (jsonOut != null) {
                createParent(jsonOut);
                Files.writeString(jsonOut, json, StandardCharsets.UTF_8);
            }
            if (mdOut != null) {
                createParent(mdOut);
                Files.writeString(mdOut, toMarkdown(results), StandardCharsets.UTF_8);
            }
            printSummary(results);
        } catch (Exception e) {
            throw new RuntimeException(e);
        }
    }

    private static void createParent(Path path) throws Exception {
        Path parent = path.toAbsolutePath().getParent();
        if (parent != null) {
            Files.createDirectories(parent);
        }
    }

    private static ScenarioResult partitionSplit(int measuredPairs, int warmupPairs) {
        ScenarioResult result = new ScenarioResult();
        result.name = "partition-94M";
        result.description = "sealed 94.8M-cell room split into two sealed cavities by filling a 125-cell tunnel through a partition; opening merges them";
        result.side = 512;
        result.brickSize = 32;
        result.warmupPairs = warmupPairs;
        StarbeamBrickEngine e;
        long t0 = System.nanoTime();
        e = StarbeamBrickEngine.create(512, 32, BrickBatchBenchmarkRunner::paintPartitionRoom);
        result.initNs = System.nanoTime() - t0;
        result.statsAfterInit = e.stats();
        if (e.sealedComponentCount() != 1
                || !e.isCellAirtight(128, 256, 256) || !e.isCellAirtight(384, 256, 256)) {
            throw new IllegalStateException("Partition-room initial state is wrong");
        }
        List<StarbeamBrickEngine.BlockEdit> fill = tunnelEdits(true);
        List<StarbeamBrickEngine.BlockEdit> open = tunnelEdits(false);
        for (int i = 0; i < warmupPairs; i++) {
            StarbeamBrickEngine.BatchResult c = e.setBlocks(fill);
            if (c.changedCells != 125 || e.sealedComponentCount() != 2) {
                throw new IllegalStateException("Warm-up split failed");
            }
            StarbeamBrickEngine.BatchResult o = e.setBlocks(open);
            if (o.changedCells != 125 || e.sealedComponentCount() != 1) {
                throw new IllegalStateException("Warm-up merge failed");
            }
            e.isAnyAirtight();
            e.isCellAirtight(128, 256, 256);
            e.isCellAirtight(384, 256, 256);
        }
        Phase split = new Phase("split-125 (partition tunnel closed)", measuredPairs);
        Phase merge = new Phase("merge-125 (partition tunnel opened)", measuredPairs);
        for (int i = 0; i < measuredPairs; i++) {
            long a = System.nanoTime();
            StarbeamBrickEngine.BatchResult c = e.setBlocks(fill);
            long b = System.nanoTime();
            boolean any = e.isAnyAirtight();
            boolean left = e.isCellAirtight(128, 256, 256);
            boolean right = e.isCellAirtight(384, 256, 256);
            long cend = System.nanoTime();
            if (c.changedCells != 125 || c.sealedComponentsAfter != 2 || !any || !left || !right) {
                throw new IllegalStateException("Split result verification failed: " + c.sealedComponentsAfter
                        + " / " + any + "/" + left + "/" + right);
            }
            split.updateNs[i] = b - a;
            split.endToEndNs[i] = cend - a;
            split.affectedBricks[i] = c.affectedBricks;

            long d = System.nanoTime();
            StarbeamBrickEngine.BatchResult o = e.setBlocks(open);
            long f = System.nanoTime();
            boolean any2 = e.isAnyAirtight();
            boolean left2 = e.isCellAirtight(128, 256, 256);
            boolean right2 = e.isCellAirtight(384, 256, 256);
            long g = System.nanoTime();
            if (o.changedCells != 125 || o.sealedComponentsAfter != 1 || !any2 || !left2 || !right2) {
                throw new IllegalStateException("Merge result verification failed");
            }
            merge.updateNs[i] = f - d;
            merge.endToEndNs[i] = g - d;
            merge.affectedBricks[i] = o.affectedBricks;
        }
        result.phases.add(split);
        result.phases.add(merge);
        result.statsAfterRun = e.stats();
        return result;
    }

    private static void paintPartitionRoom(SolidBitmap b) {
        new HollowCube(512, 24, 4, false).initialize(b);
        for (int x = 253; x < 258; x++) {
            for (int y = 28; y < 484; y++) {
                for (int z = 28; z < 484; z++) {
                    if (y < 253 || y >= 258 || z < 253 || z >= 258) {
                        b.set(x, y, z, true);
                    }
                }
            }
        }
    }

    private static List<StarbeamBrickEngine.BlockEdit> tunnelEdits(boolean solid) {
        List<StarbeamBrickEngine.BlockEdit> edits = new ArrayList<>(125);
        for (int x = 253; x < 258; x++) {
            for (int y = 253; y < 258; y++) {
                for (int z = 253; z < 258; z++) {
                    edits.add(new StarbeamBrickEngine.BlockEdit(x, y, z, solid));
                }
            }
        }
        return edits;
    }

    private static final int PLUG_X0 = 253;
    private static final int PLUG_X1 = 258;
    private static final int PLUG_Z0 = 484;
    private static final int PLUG_Z1 = 488;

    private static ScenarioResult outerPlug(int measuredPairs, int warmupPairs) {
        ScenarioResult result = new ScenarioResult();
        result.name = "outer-plug-94M";
        result.description = "sealed 94.8M-cell room with a 5x5x4 = 100-cell opening in its outer wall; one batch seals it, one batch opens it";
        result.side = 512;
        result.brickSize = 32;
        result.warmupPairs = warmupPairs;
        long t0 = System.nanoTime();
        StarbeamBrickEngine e = StarbeamBrickEngine.create(512, 32, b -> {
            new HollowCube(512, 24, 4, false).initialize(b);
            for (int x = PLUG_X0; x < PLUG_X1; x++) {
                for (int y = PLUG_X0; y < PLUG_X1; y++) {
                    for (int z = PLUG_Z0; z < PLUG_Z1; z++) {
                        b.set(x, y, z, false);
                    }
                }
            }
        });
        result.initNs = System.nanoTime() - t0;
        result.statsAfterInit = e.stats();
        if (e.sealedComponentCount() != 0 || e.isCellAirtight(128, 256, 256)) {
            throw new IllegalStateException("Outer-plug initial state is wrong");
        }
        List<StarbeamBrickEngine.BlockEdit> close = new ArrayList<>(100);
        List<StarbeamBrickEngine.BlockEdit> open = new ArrayList<>(100);
        for (int x = PLUG_X0; x < PLUG_X1; x++) {
            for (int y = PLUG_X0; y < PLUG_X1; y++) {
                for (int z = PLUG_Z0; z < PLUG_Z1; z++) {
                    close.add(new StarbeamBrickEngine.BlockEdit(x, y, z, true));
                    open.add(new StarbeamBrickEngine.BlockEdit(x, y, z, false));
                }
            }
        }
        for (int i = 0; i < warmupPairs; i++) {
            if (e.setBlocks(close).changedCells != 100 || e.sealedComponentCount() != 1) {
                throw new IllegalStateException("Warm-up plug close failed");
            }
            if (e.setBlocks(open).changedCells != 100 || e.sealedComponentCount() != 0) {
                throw new IllegalStateException("Warm-up plug open failed");
            }
            e.isCellAirtight(128, 256, 256);
        }
        Phase closePhase = new Phase("seal-100 (5x5x4 outer wall plug)", measuredPairs);
        Phase openPhase = new Phase("open-100 (5x5x4 outer wall plug)", measuredPairs);
        for (int i = 0; i < measuredPairs; i++) {
            long a = System.nanoTime();
            StarbeamBrickEngine.BatchResult c = e.setBlocks(close);
            long b = System.nanoTime();
            boolean any = e.isAnyAirtight();
            boolean point = e.isCellAirtight(128, 256, 256);
            long d = System.nanoTime();
            if (c.changedCells != 100 || c.sealedComponentsAfter != 1 || !any || !point) {
                throw new IllegalStateException("Outer plug close verification failed");
            }
            closePhase.updateNs[i] = b - a;
            closePhase.endToEndNs[i] = d - a;
            closePhase.affectedBricks[i] = c.affectedBricks;

            long e0 = System.nanoTime();
            StarbeamBrickEngine.BatchResult o = e.setBlocks(open);
            long e1 = System.nanoTime();
            boolean any2 = e.isAnyAirtight();
            boolean point2 = e.isCellAirtight(128, 256, 256);
            long e2 = System.nanoTime();
            if (o.changedCells != 100 || o.sealedComponentsAfter != 0 || any2 || point2) {
                throw new IllegalStateException("Outer plug open verification failed");
            }
            openPhase.updateNs[i] = e1 - e0;
            openPhase.endToEndNs[i] = e2 - e0;
            openPhase.affectedBricks[i] = o.affectedBricks;
        }
        result.phases.add(closePhase);
        result.phases.add(openPhase);
        result.statsAfterRun = e.stats();
        return result;
    }

    private static ScenarioResult localRandom(int measuredBatches, int warmupBatches) {
        ScenarioResult result = new ScenarioResult();
        result.name = "local-random-125";
        result.description = "125 distinct randomly chosen cells in one 32^3 brick per batch; the brick sits inside a solid embedded block so every toggle changes its local topology";
        result.side = 512;
        result.brickSize = 32;
        result.warmupPairs = warmupBatches;
        long t0 = System.nanoTime();
        StarbeamBrickEngine e = StarbeamBrickEngine.create(512, 32, b -> {
            b.fillBox(223, 223, 223, 257, 257, 257);
        });
        result.initNs = System.nanoTime() - t0;
        result.statsAfterInit = e.stats();
        Random random = new Random(0x10CA1125L);
        int[][][] coordinates = new int[measuredBatches][125][3];
        for (int batch = 0; batch < measuredBatches; batch++) {
            HashSet<Integer> chosen = new HashSet<>();
            while (chosen.size() < 125) {
                chosen.add(random.nextInt(32768));
            }
            int k = 0;
            for (int v : chosen) {
                coordinates[batch][k][0] = 224 + (v & 31);
                coordinates[batch][k][1] = 224 + ((v >> 5) & 31);
                coordinates[batch][k][2] = 224 + ((v >> 10) & 31);
                k++;
            }
            List<StarbeamBrickEngine.BlockEdit> edits = editsFor(e, coordinates[batch]);
            StarbeamBrickEngine.BatchResult w = e.setBlocks(edits);
            if (w.affectedBricks != 1 || w.changedCells != 125) {
                throw new IllegalStateException("Warm-up local batch should affect one brick");
            }
            e.isAnyAirtight();
        }
        Phase phase = new Phase("toggle-125 (one brick, random cells)", measuredBatches);
        for (int batch = 0; batch < measuredBatches; batch++) {
            List<StarbeamBrickEngine.BlockEdit> edits = editsFor(e, coordinates[batch]);
            long a = System.nanoTime();
            StarbeamBrickEngine.BatchResult r = e.setBlocks(edits);
            long b = System.nanoTime();
            boolean any = e.isAnyAirtight();
            long c = System.nanoTime();
            if (r.changedCells != 125 || r.affectedBricks != 1) {
                throw new IllegalStateException("Local random batch should change 125 cells in one brick: "
                        + r.changedCells + "/" + r.affectedBricks);
            }
            if (any != (r.sealedComponentsAfter > 0)) {
                throw new IllegalStateException("Global query disagrees with batch result");
            }
            phase.updateNs[batch] = b - a;
            phase.endToEndNs[batch] = c - a;
            phase.affectedBricks[batch] = r.affectedBricks;
        }
        result.phases.add(phase);
        result.statsAfterRun = e.stats();
        return result;
    }

    /** Builds a toggle list for precomputed coordinates, querying current state outside the timed section. */
    private static List<StarbeamBrickEngine.BlockEdit> editsFor(StarbeamBrickEngine e, int[][] coords) {
        List<StarbeamBrickEngine.BlockEdit> edits = new ArrayList<>(coords.length);
        for (int[] c : coords) {
            edits.add(new StarbeamBrickEngine.BlockEdit(c[0], c[1], c[2], !e.isSolid(c[0], c[1], c[2])));
        }
        return edits;
    }

    private static ScenarioResult scatteredRandom(int measuredBatches, int warmupBatches, int brickSize) {
        ScenarioResult result = new ScenarioResult();
        result.name = "scattered-random-128-B" + brickSize;
        result.description = "128 distinct random cells uniformly scattered over the 512^3 world per batch; includes the cost of recomputing every touched brick";
        result.side = 512;
        result.brickSize = brickSize;
        result.warmupPairs = warmupBatches;
        long t0 = System.nanoTime();
        StarbeamBrickEngine e = StarbeamBrickEngine.create(512, brickSize, BrickBatchBenchmarkRunner::paintPartitionRoom);
        result.initNs = System.nanoTime() - t0;
        result.statsAfterInit = e.stats();
        Random random = new Random(0x5CA77E2EDL);
        for (int batch = 0; batch < warmupBatches; batch++) {
            List<StarbeamBrickEngine.BlockEdit> edits = randomScatteredEdits(e, random, 128);
            e.setBlocks(edits);
            e.isAnyAirtight();
        }
        Phase phase = new Phase("toggle-128 (uniform over 512^3)", measuredBatches);
        for (int batch = 0; batch < measuredBatches; batch++) {
            List<StarbeamBrickEngine.BlockEdit> edits = randomScatteredEdits(e, random, 128);
            long a = System.nanoTime();
            StarbeamBrickEngine.BatchResult r = e.setBlocks(edits);
            long b = System.nanoTime();
            boolean any = e.isAnyAirtight();
            long c = System.nanoTime();
            if (r.changedCells == 0) {
                throw new IllegalStateException("Scattered random batch unexpectedly changed no cells");
            }
            if (any != (r.sealedComponentsAfter > 0)) {
                throw new IllegalStateException("Global query disagrees with scattered batch result");
            }
            phase.updateNs[batch] = b - a;
            phase.endToEndNs[batch] = c - a;
            phase.affectedBricks[batch] = r.affectedBricks;
        }
        result.phases.add(phase);
        result.statsAfterRun = e.stats();
        return result;
    }

    private static List<StarbeamBrickEngine.BlockEdit> randomScatteredEdits(StarbeamBrickEngine e, Random rng, int n) {
        HashSet<Integer> chosen = new HashSet<>();
        while (chosen.size() < n) {
            chosen.add(rng.nextInt(1 << 27));
        }
        List<StarbeamBrickEngine.BlockEdit> edits = new ArrayList<>(n);
        for (int v : chosen) {
            int x = v & 511;
            int y = (v >>> 9) & 511;
            int z = (v >>> 18) & 511;
            edits.add(new StarbeamBrickEngine.BlockEdit(x, y, z, !e.isSolid(x, y, z)));
        }
        return edits;
    }

    private static ScenarioResult manySmall(int measuredPairs, int warmupPairs) {
        ScenarioResult result = new ScenarioResult();
        result.name = "many-small-125";
        result.description = "125 simultaneously maintained hollow spheres (radius 6, wall 2); a 100-cell batch destroys 50 of them, another repairs them";
        result.side = 128;
        result.brickSize = 32;
        result.warmupPairs = warmupPairs;
        int[][] seeds = new int[125][3];
        int idx = 0;
        for (int i = 0; i < 5; i++) {
            for (int j = 0; j < 5; j++) {
                for (int k = 0; k < 5; k++) {
                    seeds[idx][0] = 34 + i * 14;
                    seeds[idx][1] = 34 + j * 14;
                    seeds[idx][2] = 34 + k * 14;
                    idx++;
                }
            }
        }
        long t0 = System.nanoTime();
        StarbeamBrickEngine e = StarbeamBrickEngine.create(128, 32, b -> {
            for (int[] seed : seeds) {
                ComplexShapes.hollowSphere(b, seed[0], seed[1], seed[2], 6, 2);
            }
        });
        result.initNs = System.nanoTime() - t0;
        result.statsAfterInit = e.stats();
        if (e.sealedComponentCount() != 125) {
            throw new IllegalStateException("Many-small initial sealed count should be 125");
        }
        List<StarbeamBrickEngine.BlockEdit> destroy50 = new ArrayList<>();
        List<StarbeamBrickEngine.BlockEdit> repair50 = new ArrayList<>();
        for (int i = 0; i < 50; i++) {
            destroy50.add(new StarbeamBrickEngine.BlockEdit(seeds[i][0] + 5, seeds[i][1], seeds[i][2], false));
            destroy50.add(new StarbeamBrickEngine.BlockEdit(seeds[i][0] + 6, seeds[i][1], seeds[i][2], false));
            repair50.add(new StarbeamBrickEngine.BlockEdit(seeds[i][0] + 5, seeds[i][1], seeds[i][2], true));
            repair50.add(new StarbeamBrickEngine.BlockEdit(seeds[i][0] + 6, seeds[i][1], seeds[i][2], true));
        }
        for (int i = 0; i < warmupPairs; i++) {
            StarbeamBrickEngine.BatchResult d = e.setBlocks(destroy50);
            if (d.changedCells != 100 || e.sealedComponentCount() != 75) {
                throw new IllegalStateException("Many-small warm-up destroy failed");
            }
            StarbeamBrickEngine.BatchResult r = e.setBlocks(repair50);
            if (r.changedCells != 100 || e.sealedComponentCount() != 125) {
                throw new IllegalStateException("Many-small warm-up repair failed");
            }
            e.isAnyAirtight();
            e.isCellAirtight(seeds[0][0], seeds[0][1], seeds[0][2]);
            e.isCellAirtight(seeds[124][0], seeds[124][1], seeds[124][2]);
        }
        Phase destroy = new Phase("destroy-50x2 (125 -> 75 cavities)", measuredPairs);
        Phase repair = new Phase("repair-50x2 (75 -> 125 cavities)", measuredPairs);
        for (int i = 0; i < measuredPairs; i++) {
            long a = System.nanoTime();
            StarbeamBrickEngine.BatchResult d = e.setBlocks(destroy50);
            long b = System.nanoTime();
            boolean any = e.isAnyAirtight();
            boolean dead = e.isCellAirtight(seeds[0][0], seeds[0][1], seeds[0][2]);
            boolean alive = e.isCellAirtight(seeds[124][0], seeds[124][1], seeds[124][2]);
            long c = System.nanoTime();
            if (d.changedCells != 100 || d.sealedComponentsAfter != 75 || !any || dead || !alive) {
                throw new IllegalStateException("Many-small destroy verification failed");
            }
            destroy.updateNs[i] = b - a;
            destroy.endToEndNs[i] = c - a;
            destroy.affectedBricks[i] = d.affectedBricks;

            long d0 = System.nanoTime();
            StarbeamBrickEngine.BatchResult r = e.setBlocks(repair50);
            long d1 = System.nanoTime();
            boolean any2 = e.isAnyAirtight();
            boolean alive2 = e.isCellAirtight(seeds[0][0], seeds[0][1], seeds[0][2]);
            boolean alive3 = e.isCellAirtight(seeds[124][0], seeds[124][1], seeds[124][2]);
            long d2 = System.nanoTime();
            if (r.changedCells != 100 || r.sealedComponentsAfter != 125 || !any2 || !alive2 || !alive3) {
                throw new IllegalStateException("Many-small repair verification failed");
            }
            repair.updateNs[i] = d1 - d0;
            repair.endToEndNs[i] = d2 - d0;
            repair.affectedBricks[i] = r.affectedBricks;
        }
        result.phases.add(destroy);
        result.phases.add(repair);
        result.statsAfterRun = e.stats();
        return result;
    }

    // ---------------------------------------------------------------------------------------------
    // Reporting
    // ---------------------------------------------------------------------------------------------

    private static String toJson(List<ScenarioResult> results) {
        StringBuilder sb = new StringBuilder(12000);
        Runtime rt = Runtime.getRuntime();
        sb.append("{\n  \"engine\": \"airtight-engine\",\n  \"timestampUtc\": \"")
                .append(Instant.now()).append("\",\n  \"environment\": {\"javaVersion\": ")
                .append(q(System.getProperty("java.version"))).append(", \"javaVm\": ")
                .append(q(System.getProperty("java.vm.name"))).append(", \"os\": ")
                .append(q(System.getProperty("os.name") + " " + System.getProperty("os.version")))
                .append(", \"arch\": ").append(q(System.getProperty("os.arch")))
                .append(", \"availableProcessors\": ").append(rt.availableProcessors())
                .append(", \"maxHeapBytes\": ").append(rt.maxMemory()).append(", \"jvmInputArguments\": [");
        List<String> args = ManagementFactory.getRuntimeMXBean().getInputArguments();
        for (int i = 0; i < args.size(); i++) {
            if (i > 0) sb.append(", ");
            sb.append(q(args.get(i)));
        }
        sb.append("]},\n  \"scenarios\": [\n");
        for (int si = 0; si < results.size(); si++) {
            ScenarioResult r = results.get(si);
            sb.append("    {\"name\": ").append(q(r.name)).append(", \"description\": ")
                    .append(q(r.description)).append(", \"side\": ").append(r.side)
                    .append(", \"brickSize\": ").append(r.brickSize)
                    .append(", \"warmupPairs\": ").append(r.warmupPairs)
                    .append(", \"initMillis\": ").append(fmt(r.initNs / 1e6))
                    .append(", \"statsAfterInit\": ").append(statsJson(r.statsAfterInit))
                    .append(", \"statsAfterRun\": ").append(statsJson(r.statsAfterRun))
                    .append(", \"phases\": [\n");
            for (int pi = 0; pi < r.phases.size(); pi++) {
                Phase p = r.phases.get(pi);
                sb.append("      {\"name\": ").append(q(p.name))
                        .append(", \"updateOnly\": ").append(latencyJson(p.updateNs))
                        .append(", \"updatePlusQueries\": ").append(latencyJson(p.endToEndNs))
                        .append(", \"affectedBricksMean\": ").append(fmt(mean(p.affectedBricks)))
                        .append(", \"affectedBricksMax\": ").append(max(p.affectedBricks)).append("}")
                        .append(pi + 1 < r.phases.size() ? "," : "").append("\n");
            }
            sb.append("    ]}").append(si + 1 < results.size() ? "," : "").append("\n");
        }
        sb.append("  ]\n}\n");
        return sb.toString();
    }

    private static String toMarkdown(List<ScenarioResult> results) {
        StringBuilder sb = new StringBuilder(6000);
        sb.append("# airtight-engine 批量更新/复杂拓扑基准\n\n");
        sb.append("- 时间：").append(Instant.now()).append("\n");
        sb.append("- JVM：").append(System.getProperty("java.version")).append(" / ")
                .append(System.getProperty("java.vm.name")).append("\n");
        sb.append("- JVM 参数：`")
                .append(String.join(" ", ManagementFactory.getRuntimeMXBean().getInputArguments()))
                .append("`\n");
        sb.append("- 每个阶段先预热（见场景表），计时只覆盖 `setBlocks`；`update+queries` 再加全局与点查询。\n");
        sb.append("- 同一个批量批次的分块重算只做一次；跨砖旧顶点先全部拆掉，再装新顶点，最后按最终摘要重连。\n\n");
        sb.append("| 场景 | 阶段 | n | mean ms | p50 | p99 | p99.9 | max | >10ms | 平均影响砖数 |\n");
        sb.append("|---|---|---:|---:|---:|---:|---:|---:|---:|---:|\n");
        for (ScenarioResult r : results) {
            for (Phase p : r.phases) {
                Latency u = new Latency(p.updateNs);
                sb.append("| ").append(r.name).append(" | ").append(p.name).append(" | ")
                        .append(u.n).append(" | ").append(fmt(u.meanMs)).append(" | ")
                        .append(fmt(u.p50Ms)).append(" | ").append(fmt(u.p99Ms)).append(" | ")
                        .append(fmt(u.p999Ms)).append(" | ").append(fmt(u.maxMs)).append(" | ")
                        .append(u.over10Ms).append(" | ").append(fmt(mean(p.affectedBricks))).append(" |\n");
            }
        }
        sb.append("\n## 场景说明与建图\n\n");
        for (ScenarioResult r : results) {
            sb.append("- **").append(r.name).append("**（").append(r.side).append("^3, B=")
                    .append(r.brickSize).append(", init ").append(fmt(r.initNs / 1e6))
                    .append(" ms, warmup pairs ").append(r.warmupPairs).append("）：")
                    .append(r.description).append("\n");
        }
        sb.append("\n> 计时值包含 Java 分配、HDT 更新及 JVM 调度；这是单机实测，不是硬实时证明。\n");
        return sb.toString();
    }

    private static void printSummary(List<ScenarioResult> results) {
        System.out.println("BATCH BENCHMARK SUMMARY");
        for (ScenarioResult r : results) {
            System.out.println(r.name + " init=" + fmt(r.initNs / 1e6) + "ms " + r.statsAfterInit);
            for (Phase p : r.phases) {
                Latency u = new Latency(p.updateNs);
                System.out.printf(Locale.ROOT,
                        "  %-42s n=%d mean=%.3f p99=%.3f max=%.3f ms over10=%d avgBricks=%.1f%n",
                        p.name, u.n, u.meanMs, u.p99Ms, u.maxMs, u.over10Ms, mean(p.affectedBricks));
            }
        }
    }

    private static final class Latency {
        final int n;
        final double meanMs;
        final double p50Ms;
        final double p99Ms;
        final double p999Ms;
        final double maxMs;
        final long over10Ms;

        Latency(long[] nanos) {
            n = nanos.length;
            long[] sorted = nanos.clone();
            Arrays.sort(sorted);
            double sum = 0;
            for (long v : nanos) sum += v;
            meanMs = sum / n / 1e6;
            p50Ms = p(sorted, .50) / 1e6;
            p99Ms = p(sorted, .99) / 1e6;
            p999Ms = p(sorted, .999) / 1e6;
            maxMs = sorted[n - 1] / 1e6;
            long o = 0;
            for (long v : nanos) if (v > 10_000_000L) o++;
            over10Ms = o;
        }

        static long p(long[] sorted, double q) {
            int i = (int) Math.ceil(sorted.length * q) - 1;
            return sorted[Math.min(sorted.length - 1, Math.max(0, i))];
        }
    }

    private static String latencyJson(long[] n) {
        Latency x = new Latency(n);
        return "{\"n\": " + x.n + ", \"meanMs\": " + fmt(x.meanMs) + ", \"p50Ms\": " + fmt(x.p50Ms)
                + ", \"p99Ms\": " + fmt(x.p99Ms) + ", \"p999Ms\": " + fmt(x.p999Ms)
                + ", \"maxMs\": " + fmt(x.maxMs) + ", \"over10Ms\": " + x.over10Ms + "}";
    }

    private static String statsJson(StarbeamBrickEngine.Stats s) {
        return "{\"bricks\": " + s.bricks() + ", \"solidCells\": " + s.solidCells()
                + ", \"airCells\": " + s.airCells() + ", \"localComponents\": " + s.localComponents()
                + ", \"graphVertices\": " + s.graphVertices() + ", \"graphEdges\": " + s.graphEdges()
                + ", \"sealedComponents\": " + s.sealedComponents() + ", \"version\": " + s.version() + "}";
    }

    private static double mean(int[] values) {
        long sum = 0;
        for (int v : values) sum += v;
        return (double) sum / values.length;
    }

    private static int max(int[] values) {
        int m = 0;
        for (int v : values) m = Math.max(m, v);
        return m;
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
                    if (c < 0x20) b.append(String.format("\\u%04x", (int) c));
                    else b.append(c);
                }
            }
        }
        b.append('"');
        return b.toString();
    }

    private static String fmt(double v) {
        return String.format(Locale.ROOT, "%.4f", v);
    }
}
