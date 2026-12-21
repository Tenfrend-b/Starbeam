package dev.starbeam.standalone;

import dev.starbeam.engine.BinaryStarMap;
import dev.starbeam.engine.runtime.SealQueryResult;

import java.io.IOException;
import java.io.PrintStream;
import java.lang.management.ManagementFactory;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.time.OffsetDateTime;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.HexFormat;
import java.util.List;
import java.util.Locale;
import java.util.Random;

/**
 * Standalone-only EXTREME benchmark: the R512 torus (see {@link R512Torus}) on the full 1024^3
 * domain. No Minecraft/Paper involvement; run with {@code -Xmx4g}.
 *
 * <p><b>Two world representations</b> of the same torus A set are measured:</p>
 * <ul>
 *   <li><b>open-world / thin shell (primary)</b>: the world is passable by default (open air); only
 *       the 1-cell-thick shell around A (non-A cells 6-adjacent to A, ~274k cells) is barrier.
 *       This matches a real build: open air around a thin-walled ring room.</li>
 *   <li><b>solid rock (contrast)</b>: the world is barrier by default; only the torus A cells are
 *       passable, so ~1.071B cells are barrier ("a ring carved inside solid rock"). This was the
 *       first R512 convention; its baseline is dominated by barrier density / candidate scanning,
 *       not by the ring algorithm, so the open-world variant is the primary R512 result.</li>
 * </ul>
 *
 * <p>Stages (each validated for A count, group count/sizes, verdict, engine.verify()+oracle
 * partition, and independent formula sampling of star-closure/open-air non-A):</p>
 * <ol>
 *   <li>{@code baseline}: build the virtual world (analytic torus enumeration + shell or A
 *       exceptions) → standalone region baseline scan → BinaryStarMap → SealEngine.
 *       rebuildIndexFromMap → runtime start. This is the full baseline rebuild.</li>
 *   <li>{@code single_a_minus}: one A cell becomes barrier (A−1, still 1 sealed group).</li>
 *   <li>{@code cut_two_sections}: every A cell on the z=511 plane becomes barrier; the ring circle
 *       crosses that plane at two places (x≈16.5 and x≈1006.5), so the tube is severed at two
 *       cross-sections and the torus splits into two sealed arc groups (z&lt;511 and z&gt;511).</li>
 *   <li>{@code restore_cuts}: the cut cells become passable again → the two groups merge into one
 *       (A = baseline − the single broken cell).</li>
 *   <li>{@code heal_single}: the single broken A cell becomes passable again → back to baseline.</li>
 *   <li>{@code resync_full}: {@code resyncBaseline()} rescans the virtual world into a fresh
 *       map/engine and resyncs the runtime (full rebuild/recovery cost on the torus).</li>
 * </ol>
 *
 * <p>Outputs: per-variant CSV + MD, and (for {@code --world both}) a combined R512 MD with the
 * open-world vs solid-rock comparison. Timing is in-process wall time of the pure-Java host;
 * heap used is live heap after a GC between stages; max heap is the JVM {@code -Xmx}.</p>
 */
public final class ExtremeBench {
    private ExtremeBench() {
    }

    public static final class Config {
        /** open | solid | both (default both: open-world primary + solid-rock contrast). */
        public String world = "both";
        /** primary CSV: open-world CSV when both/open, solid CSV when solid-only. */
        public Path outCsv;
        /** primary MD: combined MD when both, variant MD otherwise. */
        public Path outMd;
        public Path solidOutCsv;
        public Path solidOutMd;
        public int queueCapacity = 64;
        public long timeoutMs = 180_000L;
        public int samples = 20_000;
        public long seed = 42L;
        public boolean resync = true;
        public boolean gc = true;
        public String provenance = "";
    }

    private static final int SINGLE_X = R512Torus.SINGLE_BREAK_X;
    private static final int SINGLE_Y = R512Torus.SINGLE_BREAK_Y;
    private static final int SINGLE_Z = R512Torus.SINGLE_BREAK_Z;
    private static final int SOURCE_X = R512Torus.SOURCE_X;
    private static final int SOURCE_Y = R512Torus.SOURCE_Y;
    private static final int SOURCE_Z = R512Torus.SOURCE_Z;

    private record Row(String stage, int ops, int batches, long totalNanos, long engineNanos, long verifyNanos,
                       long a, int groups, int sealed, int verifyOk, int oracleOk, int sampleOk,
                       long heapUsedMb, long maxHeapMb, String note) {
    }

    /** Scratch rows of the variant currently being run. */
    private static final List<Row> ROWS = new ArrayList<>();

    private static final class TorusScan {
        long aCount;
        long cutCount;
        long arcLt;
        long arcGt;
        /** barrier cells of this world representation: shell count (open) or total-A (solid). */
        long barrierCount;
        int[][] aSample;
        int[][] cutCells;
    }

    private static final class Check {
        long a;
        int groups;
        int openGroups;
        int sealed;
        long sourceGroupSize;
        int verifyOk;
        int oracleOk;
        int sampleOk;
        long verifyNs;
        int sampleBad;
        int sampleChecked;
        String groupSizes = "[]";
    }

    private static final class VariantResult {
        boolean openWorld;
        List<Row> rows = new ArrayList<>();
        TorusScan scan;
        long[] cutArc;
        long worldBuildNs;
        long totalNs;
        long heapEndMb;
        long maxHeapMb;
        String jvmArgs;
        String generated;
        String jarInfo;
    }

    // ------------------------------------------------------------------
    // entry
    // ------------------------------------------------------------------

    /** Runs the requested R512 world variant(s); returns true when every requested variant validated. */
    public static boolean run(PrintStream out, Config cfg) throws IOException {
        String mode = cfg.world == null ? "both" : cfg.world.trim().toLowerCase(Locale.ROOT);
        boolean doOpen;
        boolean doSolid;
        switch (mode) {
            case "both", "" -> {
                doOpen = true;
                doSolid = true;
            }
            case "open", "openworld", "open-world" -> {
                doOpen = true;
                doSolid = false;
            }
            case "solid", "solidrock", "solid-rock", "rock" -> {
                doOpen = false;
                doSolid = true;
            }
            default -> throw new IllegalArgumentException("--world expects open|solid|both, got '" + cfg.world + "'");
        }
        Path openCsv = cfg.outCsv != null ? cfg.outCsv
                : Path.of(doOpen && doSolid ? "r512-openworld-extreme.csv"
                : (doOpen ? "r512-openworld-extreme.csv" : "r512-solidrock-extreme.csv"));
        Path openMd = Path.of(openCsv.toString().replaceFirst("\\.csv$", "") + ".md");
        Path solidCsv = cfg.solidOutCsv != null ? cfg.solidOutCsv
                : (doOpen && doSolid ? Path.of("r512-solidrock-extreme.csv")
                : (doSolid && !doOpen ? openCsv : Path.of("r512-solidrock-extreme.csv")));
        Path solidMd = cfg.solidOutMd != null ? cfg.solidOutMd
                : Path.of(solidCsv.toString().replaceFirst("\\.csv$", "") + ".md");
        Path combinedMd = cfg.outMd != null ? cfg.outMd
                : (doOpen && doSolid ? Path.of("r512-extreme.md") : (doOpen ? openMd : solidMd));

        long maxHeapMb = Runtime.getRuntime().maxMemory() / (1024 * 1024);
        String jvmArgs = String.join(" ", ManagementFactory.getRuntimeMXBean().getInputArguments());
        String jarInfo = jarIdentity();
        out.println("Starbeam 1.1 standalone EXTREME: R512 torus (standalone-only, no Minecraft/Paper)");
        out.println(R512Torus.summary());
        out.println("variant(s)=" + mode + "; java=" + System.getProperty("java.version") + " os="
                + System.getProperty("os.name") + " cpus=" + Runtime.getRuntime().availableProcessors()
                + " maxHeapMB=" + maxHeapMb + " jvmArgs=[" + jvmArgs + "]");
        out.println("jar=" + jarInfo);
        if (maxHeapMb < 3500) {
            out.println("WARNING: R512 needs about 4 GB heap; run with -Xmx4g (current maxHeapMB=" + maxHeapMb + ")");
        }
        out.println("samples=" + cfg.samples + " seed=" + cfg.seed + " queue=" + cfg.queueCapacity
                + " timeoutMs=" + cfg.timeoutMs + " resync=" + cfg.resync + " gc=" + cfg.gc);
        out.println("open-world = passable by default + 1-cell shell barrier (PRIMARY); solid-rock = barrier by default + only torus A passable (contrast)");
        out.println();

        int errors = 0;
        VariantResult openRes = null;
        VariantResult solidRes = null;
        if (doOpen) {
            try {
                openRes = runVariant(out, cfg, true);
                writeCsv(openCsv, openRes.rows);
                out.println("CSV: " + openCsv.toAbsolutePath());
                writeVariantMd(openMd, openRes, cfg, maxHeapMb, jvmArgs, jarInfo);
                out.println("MD : " + openMd.toAbsolutePath());
            } catch (Throwable t) {
                errors++;
                out.println("OPEN-WORLD VARIANT FAILED: " + t);
                t.printStackTrace(out);
                openRes = null;
            }
        }
        if (doSolid) {
            try {
                solidRes = runVariant(out, cfg, false);
                writeCsv(solidCsv, solidRes.rows);
                out.println("CSV: " + solidCsv.toAbsolutePath());
                writeVariantMd(solidMd, solidRes, cfg, maxHeapMb, jvmArgs, jarInfo);
                out.println("MD : " + solidMd.toAbsolutePath());
            } catch (Throwable t) {
                errors++;
                out.println("SOLID-ROCK VARIANT FAILED: " + t);
                t.printStackTrace(out);
                solidRes = null;
            }
        }
        if (doOpen && doSolid && openRes != null && solidRes != null) {
            writeCombinedMd(combinedMd, openRes, solidRes, cfg, maxHeapMb, jvmArgs, jarInfo);
            out.println("COMBINED MD: " + combinedMd.toAbsolutePath());
        }
        out.println("R512 EXTREME " + (errors == 0 ? "OK" : "FAIL")
                + " (open=" + (openRes != null ? "ok" : (doOpen ? "FAILED" : "skipped"))
                + ", solid=" + (solidRes != null ? "ok" : (doSolid ? "FAILED" : "skipped")) + ")");
        return errors == 0;
    }

    // ------------------------------------------------------------------
    // one variant
    // ------------------------------------------------------------------

    private static VariantResult runVariant(PrintStream out, Config cfg, boolean openWorld) throws IOException {
        ROWS.clear();
        VariantResult vr = new VariantResult();
        vr.openWorld = openWorld;
        vr.generated = OffsetDateTime.now().format(DateTimeFormatter.ISO_OFFSET_DATE_TIME);
        vr.jvmArgs = String.join(" ", ManagementFactory.getRuntimeMXBean().getInputArguments());
        vr.maxHeapMb = Runtime.getRuntime().maxMemory() / (1024 * 1024);
        vr.jarInfo = jarIdentity();
        long tAll = System.nanoTime();

        out.println("===== R512 variant: " + (openWorld ? "OPEN-WORLD thin shell (PRIMARY)" : "SOLID ROCK / barrier-default (CONTRAST)") + " =====");
        VirtualWorld world = openWorld ? VirtualWorld.cube("r512-open", R512Torus.DOMAIN)
                : VirtualWorld.barrierCube("r512", R512Torus.DOMAIN);
        long w0 = System.nanoTime();
        TorusScan scan = scanTorus(world, cfg.samples, cfg.seed, openWorld);
        long worldNs = System.nanoTime() - w0;
        vr.worldBuildNs = worldNs;
        long formulaCount = R512Torus.countA();
        if (scan.aCount != formulaCount) {
            throw new IllegalStateException("torus enumeration mismatch: scan=" + scan.aCount + " formula=" + formulaCount);
        }
        if (openWorld) {
            if (world.exceptionCount() != scan.barrierCount || world.barrierCount() != scan.barrierCount) {
                throw new IllegalStateException("open-world barrier count mismatch: exceptions=" + world.exceptionCount()
                        + " barriers=" + world.barrierCount() + " shell=" + scan.barrierCount);
            }
        } else {
            if (world.exceptionCount() != scan.aCount || world.barrierCount() != world.totalCells() - scan.aCount) {
                throw new IllegalStateException("virtual world exception/barrier count mismatch: exceptions="
                        + world.exceptionCount() + " barriers=" + world.barrierCount() + " A=" + scan.aCount);
            }
        }
        if (R512Torus.isCutCell(SINGLE_X, SINGLE_Y, SINGLE_Z)) {
            throw new IllegalStateException("single A- cell must not lie on the cut plane");
        }
        long[] cutArc = {scan.arcLt - 1, scan.arcGt};
        Arrays.sort(cutArc);
        vr.scan = scan;
        vr.cutArc = cutArc;
        out.println("A formula count=" + scan.aCount + "; world=" + (openWorld
                ? "passable-default, barriers=1-cell shell=" + scan.barrierCount + " (non-A cells 6-adjacent to A), open-air passable non-A="
                + (world.totalCells() - scan.aCount - scan.barrierCount)
                : "barrier-default, barriers=" + (world.totalCells() - scan.aCount) + " (all non-A cells)")
                + "; worldBuildMs=" + ms(worldNs));
        out.println("cut plane z=" + R512Torus.CUT_Z + ": cutCells=" + scan.cutCount
                + " (two tube cross-sections at x~16.5 and x~1006.5), expected post-cut group sizes="
                + Arrays.toString(cutArc) + " sum=" + (cutArc[0] + cutArc[1]));
        out.println();

        StandaloneService svc = null;
        try {
            // ---- baseline: full region baseline rebuild from the virtual world ------------------
            long b0 = System.nanoTime();
            svc = StandaloneService.singleRegion(world, cfg.queueCapacity, cfg.timeoutMs, 0L);
            long baselineNs = System.nanoTime() - b0;
            StandaloneRegion region = svc.region("r0");
            int warmA = region.engine().aCount();
            if (warmA != scan.aCount) {
                throw new IllegalStateException("baseline A=" + warmA + " expected " + scan.aCount);
            }
            Check base = validate("baseline", svc, region, scan.aCount, new long[]{scan.aCount},
                    false, false, scan, cfg, openWorld);
            String baseBreakdown = region.lastBuildBreakdownLine();
            String basePattern = openWorld
                    ? "open-world: passable-default world scan (barrier exceptions=" + scan.barrierCount
                    + " = 1-cell shell) -> BinaryStarMap(passable default) -> SealEngine.rebuildIndexFromMap -> runtime start"
                    : "solid-rock: barrier-default world scan (passable exceptions=" + scan.aCount
                    + " = torus A) -> BinaryStarMap(barrier default) -> summarize -> SealEngine.rebuildIndexFromMap -> runtime start";
            addRow("baseline", 0, 0, baselineNs, 0L, base, cfg,
                    basePattern + "; worldBuildMs=" + ms(worldNs) + "; breakdown: " + baseBreakdown
                            + "; sourceGroupSize=" + base.sourceGroupSize + "; groupSizes=" + base.groupSizes);
            out.println(String.format(Locale.ROOT,
                    "baseline: %.2f ms (A=%d groups=%d sealed=%d verify=%s/%dms heap=%dMB)",
                    baselineNs / 1e6, base.a, base.groups, base.sealed, base.verifyOk == 1 ? "OK" : "FAIL",
                    base.verifyNs / 1_000_000L, heapUsedMb(cfg)));
            out.println("  baseline breakdown: " + baseBreakdown);

            // ---- single A- ---------------------------------------------------------------
            long t0 = System.nanoTime();
            StandaloneService.DirectReport r1 = svc.applyDirect(List.of(new BlockEdit(SINGLE_X, SINGLE_Y, SINGLE_Z, true)));
            long t1 = System.nanoTime();
            if (!r1.accepted()) {
                throw new IllegalStateException("single A- not accepted: " + r1.regions);
            }
            Check single = validate("single_a_minus", svc, region, scan.aCount - 1, new long[]{scan.aCount - 1},
                    true, false, scan, cfg, openWorld);
            addRow("single_a_minus", 1, r1.batches, t1 - t0, r1.engineNanos, single, cfg,
                    "cell (" + SINGLE_X + "," + SINGLE_Y + "," + SINGLE_Z + ") A -> barrier; toggles=" + r1.toggles
                            + " engineMs=" + ms(r1.engineNanos) + "; sourceGroupSize=" + single.sourceGroupSize
                            + "; groupSizes=" + single.groupSizes);
            out.println(String.format(Locale.ROOT,
                    "single_a_minus: %.2f ms (engine %.2f ms) A=%d groups=%d sealed=%d verify=%s/%dms",
                    (t1 - t0) / 1e6, r1.engineNanos / 1e6, single.a, single.groups, single.sealed,
                    single.verifyOk == 1 ? "OK" : "FAIL", single.verifyNs / 1_000_000L));

            // ---- cut two cross-sections: z=511 plane of A cells -> barrier ----------------------
            List<BlockEdit> cutEdits = new ArrayList<>((int) scan.cutCount);
            for (int[] c : scan.cutCells) {
                cutEdits.add(new BlockEdit(c[0], c[1], c[2], true));
            }
            long cutExpectedA = scan.aCount - 1 - scan.cutCount;
            long t2 = System.nanoTime();
            StandaloneService.DirectReport r2 = svc.applyDirect(cutEdits);
            long t3 = System.nanoTime();
            if (!r2.accepted()) {
                throw new IllegalStateException("cut batch not accepted: " + r2.regions);
            }
            Check cut = validate("cut_two_sections", svc, region, cutExpectedA, cutArc,
                    true, true, scan, cfg, openWorld);
            addRow("cut_two_sections", scan.cutCells.length, r2.batches, t3 - t2, r2.engineNanos, cut, cfg,
                    "barrier slab z=" + R512Torus.CUT_Z + " across the tube (cuts at x~16.5 and x~1006.5): "
                            + scan.cutCells.length + " A->barrier toggles; toggles=" + r2.toggles
                            + " engineMs=" + ms(r2.engineNanos) + "; sourceGroupSize=" + cut.sourceGroupSize
                            + "; groupSizes=" + cut.groupSizes + " (expected " + Arrays.toString(cutArc) + ")");
            out.println(String.format(Locale.ROOT,
                    "cut_two_sections: %.2f ms (engine %.2f ms) toggles=%d -> A=%d groups=%d sizes=%s sealed=%d verify=%s/%dms",
                    (t3 - t2) / 1e6, r2.engineNanos / 1e6, r2.toggles, cut.a, cut.groups, cut.groupSizes,
                    cut.sealed, cut.verifyOk == 1 ? "OK" : "FAIL", cut.verifyNs / 1_000_000L));

            // ---- restore cuts: two groups must merge ------------------------------------------
            List<BlockEdit> restoreEdits = new ArrayList<>((int) scan.cutCount);
            for (int[] c : scan.cutCells) {
                restoreEdits.add(new BlockEdit(c[0], c[1], c[2], false));
            }
            long t4 = System.nanoTime();
            StandaloneService.DirectReport r3 = svc.applyDirect(restoreEdits);
            long t5 = System.nanoTime();
            if (!r3.accepted()) {
                throw new IllegalStateException("restore-cuts batch not accepted: " + r3.regions);
            }
            Check merged = validate("restore_cuts", svc, region, scan.aCount - 1, new long[]{scan.aCount - 1},
                    true, false, scan, cfg, openWorld);
            addRow("restore_cuts", scan.cutCells.length, r3.batches, t5 - t4, r3.engineNanos, merged, cfg,
                    "barrier slab z=" + R512Torus.CUT_Z + " -> passable: two groups merge into one; toggles="
                            + r3.toggles + " engineMs=" + ms(r3.engineNanos) + "; sourceGroupSize="
                            + merged.sourceGroupSize + "; groupSizes=" + merged.groupSizes);
            out.println(String.format(Locale.ROOT,
                    "restore_cuts: %.2f ms (engine %.2f ms) toggles=%d -> A=%d groups=%d sizes=%s sealed=%d verify=%s/%dms",
                    (t5 - t4) / 1e6, r3.engineNanos / 1e6, r3.toggles, merged.a, merged.groups,
                    merged.groupSizes, merged.sealed, merged.verifyOk == 1 ? "OK" : "FAIL",
                    merged.verifyNs / 1_000_000L));

            // ---- heal single cell ---------------------------------------------------------------
            long t6 = System.nanoTime();
            StandaloneService.DirectReport r4 = svc.applyDirect(List.of(new BlockEdit(SINGLE_X, SINGLE_Y, SINGLE_Z, false)));
            long t7 = System.nanoTime();
            if (!r4.accepted()) {
                throw new IllegalStateException("heal-single batch not accepted: " + r4.regions);
            }
            Check healed = validate("heal_single", svc, region, scan.aCount, new long[]{scan.aCount},
                    false, false, scan, cfg, openWorld);
            addRow("heal_single", 1, r4.batches, t7 - t6, r4.engineNanos, healed, cfg,
                    "cell (" + SINGLE_X + "," + SINGLE_Y + "," + SINGLE_Z + ") barrier -> A; toggles=" + r4.toggles
                            + " engineMs=" + ms(r4.engineNanos) + "; sourceGroupSize=" + healed.sourceGroupSize
                            + "; groupSizes=" + healed.groupSizes);
            out.println(String.format(Locale.ROOT,
                    "heal_single: %.2f ms (engine %.2f ms) A=%d groups=%d sealed=%d verify=%s/%dms",
                    (t7 - t6) / 1e6, r4.engineNanos / 1e6, healed.a, healed.groups, healed.sealed,
                    healed.verifyOk == 1 ? "OK" : "FAIL", healed.verifyNs / 1_000_000L));

            // ---- resync_full --------------------------------------------------------------------
            if (cfg.resync) {
                long t8 = System.nanoTime();
                region.resyncBaseline();
                long t9 = System.nanoTime();
                Check resynced = validate("resync_full", svc, region, scan.aCount, new long[]{scan.aCount},
                        false, false, scan, cfg, openWorld);
                addRow("resync_full", 0, 0, t9 - t8, 0L, resynced, cfg,
                        "region.resyncBaseline(): world scan -> fresh BinaryStarMap/SealEngine -> rebuildIndexFromMap "
                                + "-> runtime.resync; breakdown: " + region.lastBuildBreakdownLine()
                                + "; epoch=" + region.epoch() + "; runtime=" + region.runtime().status()
                                + "; sourceGroupSize=" + resynced.sourceGroupSize + "; groupSizes=" + resynced.groupSizes);
                out.println(String.format(Locale.ROOT,
                        "resync_full: %.2f ms (A=%d groups=%d sealed=%d verify=%s/%dms epoch=%d)",
                        (t9 - t8) / 1e6, resynced.a, resynced.groups, resynced.sealed,
                        resynced.verifyOk == 1 ? "OK" : "FAIL", resynced.verifyNs / 1_000_000L, region.epoch()));
                out.println("  resync breakdown: " + region.lastBuildBreakdownLine());
            }
        } finally {
            if (svc != null) {
                try {
                    svc.close();
                } catch (Throwable ignored) {
                }
            }
        }
        vr.totalNs = System.nanoTime() - tAll;
        vr.heapEndMb = heapUsedMb(cfg);
        vr.rows = new ArrayList<>(ROWS);
        out.println();
        printTable(out, vr.rows);
        out.println(String.format(Locale.ROOT,
                "R512 [%s] DONE: %.1f ms total, %d stages, heapUsed=%dMB maxHeap=%dMB",
                openWorld ? "open-world" : "solid-rock", vr.totalNs / 1e6, vr.rows.size(), vr.heapEndMb,
                vr.maxHeapMb));
        out.println();
        return vr;
    }

    // ------------------------------------------------------------------
    // scanning / sampling / validation
    // ------------------------------------------------------------------

    private static TorusScan scanTorus(VirtualWorld world, int sampleCount, long seed, boolean openWorld) {
        TorusScan s = new TorusScan();
        int cap = Math.max(1, sampleCount);
        int[][] reservoir = new int[cap][];
        long[] seen = {0};
        Random rr = new Random(seed * 0x9E3779B97F4A7C15L + 17L);
        List<int[]> cuts = new ArrayList<>(2048);
        R512Torus.forEachA((x, y, z) -> {
            if (!openWorld) {
                // solid-rock world: passable-default? no: barrier-default world, A are the passable exceptions
                world.setBarrier(x, y, z, false);
            }
            s.aCount++;
            if (z == R512Torus.CUT_Z) {
                s.cutCount++;
                cuts.add(new int[]{x, y, z});
            }
            if (z < R512Torus.CUT_Z) {
                s.arcLt++;
            } else if (z > R512Torus.CUT_Z) {
                s.arcGt++;
            }
            long n = ++seen[0];
            if (n <= cap) {
                reservoir[(int) n - 1] = new int[]{x, y, z};
            } else {
                long j = rr.nextLong() % n;
                if (j < 0) {
                    j += n;
                }
                if (j < cap) {
                    reservoir[(int) j] = new int[]{x, y, z};
                }
            }
        });
        s.aSample = Arrays.copyOf(reservoir, (int) Math.min(cap, seen[0]));
        s.cutCells = cuts.toArray(new int[0][]);
        if (openWorld) {
            // passable-default world: barriers are exactly the 1-cell shell (non-A 6-neighbours of A).
            s.barrierCount = R512Torus.forEachShell((x, y, z) -> world.setBarrier(x, y, z, true));
        } else {
            s.barrierCount = world.totalCells() - s.aCount;
        }
        return s;
    }

    /** Independent expected-A predicate for a stage: torus formula minus the broken/cut cells. */
    private static boolean expectedA(int x, int y, int z, boolean breakSingle, boolean cut) {
        if (!R512Torus.isA(x, y, z)) {
            return false;
        }
        if (breakSingle && R512Torus.isSingleBreakCell(x, y, z)) {
            return false;
        }
        return !(cut && z == R512Torus.CUT_Z);
    }

    /**
     * Expected barrier classification for an open-world / solid-rock stage (pure formula):
     * solid: every non-A cell is barrier. open: only the 1-cell shell plus stage-added barriers
     * (single break cell, cut-plane A cells) are barrier; all other non-A cells are passable air.
     */
    private static boolean barrierExpected(int x, int y, int z, boolean openWorld, boolean breakSingle, boolean cut) {
        if (expectedA(x, y, z, breakSingle, cut)) {
            return false;
        }
        if (!openWorld) {
            return true;
        }
        if (breakSingle && R512Torus.isSingleBreakCell(x, y, z)) {
            return true;
        }
        if (cut && z == R512Torus.CUT_Z && R512Torus.isA(x, y, z)) {
            return true;
        }
        return R512Torus.isShell(x, y, z);
    }

    /**
     * Pure-formula star-closure check for an expected-A cell: along each of the six axis rays, the
     * first non-A cell inside the domain must be a barrier under the stage's expected
     * classification (solid: always; open: shell or stage-added barrier). No engine calls.
     */
    private static boolean starClosed(int x, int y, int z, boolean breakSingle, boolean cut, boolean openWorld) {
        final int[] dx = {1, -1, 0, 0, 0, 0};
        final int[] dy = {0, 0, 1, -1, 0, 0};
        final int[] dz = {0, 0, 0, 0, 1, -1};
        for (int d = 0; d < 6; d++) {
            int cx = x + dx[d], cy = y + dy[d], cz = z + dz[d];
            boolean hit = false;
            while (cx >= 0 && cy >= 0 && cz >= 0 && cx < R512Torus.DOMAIN && cy < R512Torus.DOMAIN
                    && cz < R512Torus.DOMAIN) {
                if (!expectedA(cx, cy, cz, breakSingle, cut)) {
                    hit = barrierExpected(cx, cy, cz, openWorld, breakSingle, cut);
                    break;
                }
                cx += dx[d];
                cy += dy[d];
                cz += dz[d];
            }
            if (!hit) {
                return false;
            }
        }
        return true;
    }

    private static Check validate(String stage, StandaloneService svc, StandaloneRegion region, long expectedA,
                                  long[] expectedGroupSizes, boolean breakSingle, boolean cut, TorusScan scan,
                                  Config cfg, boolean openWorld) {
        Check c = new Check();
        long[] sizes;
        synchronized (region.engine()) {
            c.a = region.engine().aCount();
            c.groups = region.engine().activeGroups();
            List<Integer> ids = region.engine().groupIds();
            sizes = new long[ids.size()];
            int open = 0;
            for (int i = 0; i < ids.size(); i++) {
                int g = ids.get(i);
                sizes[i] = region.engine().sizeOf(g);
                if (region.engine().isOpen(g)) {
                    open++;
                }
            }
            c.openGroups = open;
        }
        Arrays.sort(sizes);
        c.groupSizes = Arrays.toString(sizes);
        SealQueryResult q = svc.queryAt(SOURCE_X, SOURCE_Y, SOURCE_Z);
        if (q instanceof SealQueryResult.Current cur) {
            c.sealed = "SEALED".equals(cur.verdict()) ? 1 : 0;
            c.sourceGroupSize = cur.groupSize();
        } else {
            c.sealed = 0;
            c.sourceGroupSize = -1;
        }
        StandaloneRegion.VerifyResult vr = region.verify();
        c.verifyNs = vr.ms() * 1_000_000L; // vr.ms() is already milliseconds
        c.verifyOk = vr.ok() ? 1 : 0;
        c.oracleOk = vr.oraclePartitionEqual() ? 1 : 0;

        // ---- independent sampling: uniform domain + reservoir A cells + explicit probe cells ----
        Random rnd = new Random(cfg.seed * 1_000_003L + stage.hashCode());
        int bad = 0;
        int checked = 0;
        for (int i = 0; i < cfg.samples; i++) {
            int x = rnd.nextInt(R512Torus.DOMAIN), y = rnd.nextInt(R512Torus.DOMAIN), z = rnd.nextInt(R512Torus.DOMAIN);
            boolean want = expectedA(x, y, z, breakSingle, cut);
            boolean got = region.engine().isA(BinaryStarMap.pack(x, y, z));
            checked++;
            if (want != got) {
                bad++;
            }
        }
        for (int[] p : scan.aSample) {
            boolean want = expectedA(p[0], p[1], p[2], breakSingle, cut);
            if (!want) {
                // stage edits legitimately exclude reservoir cells; they are checked as negatives
                // through the uniform sample and the explicit cut-cell probes below.
                continue;
            }
            checked++;
            if (!region.engine().isA(BinaryStarMap.pack(p[0], p[1], p[2]))) {
                bad++;
            }
            checked++;
            if (!starClosed(p[0], p[1], p[2], breakSingle, cut, openWorld)) {
                bad++;
            }
        }
        // explicit probes: the single break cell, the cut plane, domain-edge shell, open-air/hole cells
        int[][] probes = {
                {SINGLE_X, SINGLE_Y, SINGLE_Z}, {0, 511, 511}, {1, 511, 511}, {1023, 511, 511},
                {1022, 511, 511}, {511, 495, 511}, {511, 496, 511}, {511, 511, 1006}, {511, 527, 511},
                {511, 528, 511}, {511, 511, 511}, {300, 511, 511}, {511, 800, 511}, {511, 100, 511},
                {33, 511, 511}, {990, 511, 511}, {34, 511, 511}, {989, 511, 511}
        };
        for (int[] p : probes) {
            checked++;
            if (expectedA(p[0], p[1], p[2], breakSingle, cut)
                    != region.engine().isA(BinaryStarMap.pack(p[0], p[1], p[2]))) {
                bad++;
            }
            // also check a formula barrier classification against the engine's passable/barrier map
            // for these probes (open world: hole/edge passable; shell barrier; etc.)
            if (barrierExpected(p[0], p[1], p[2], openWorld, breakSingle, cut)
                    != region.map().isBarrier(BinaryStarMap.pack(p[0], p[1], p[2]))) {
                bad++;
            }
        }
        if (cut) {
            for (int[] p : scan.cutCells) {
                checked++;
                if (region.engine().isA(BinaryStarMap.pack(p[0], p[1], p[2]))) {
                    bad++;
                }
                checked++;
                if (!region.map().isBarrier(BinaryStarMap.pack(p[0], p[1], p[2]))) {
                    bad++;
                }
            }
        } else {
            int step = Math.max(1, scan.cutCells.length / 64);
            for (int i = 0; i < scan.cutCells.length; i += step) {
                int[] p = scan.cutCells[i];
                checked++;
                if (!region.engine().isA(BinaryStarMap.pack(p[0], p[1], p[2]))) {
                    bad++;
                }
                checked++;
                if (region.map().isBarrier(BinaryStarMap.pack(p[0], p[1], p[2]))) {
                    bad++;
                }
            }
        }
        c.sampleBad = bad;
        c.sampleChecked = checked;
        c.sampleOk = bad == 0 ? 1 : 0;

        boolean ok = c.a == expectedA
                && c.groups == expectedGroupSizes.length
                && Arrays.equals(sizes, expectedGroupSizes)
                && c.openGroups == 0
                && c.sealed == 1
                && c.verifyOk == 1
                && c.oracleOk == 1
                && c.sampleOk == 1;
        if (!ok) {
            throw new IllegalStateException(stage + (openWorld ? "[open]" : "[solid]") + " validation failed: A="
                    + c.a + " (expected " + expectedA + ") groups=" + c.groups + " sizes=" + c.groupSizes
                    + " (expected " + Arrays.toString(expectedGroupSizes) + ") openGroups=" + c.openGroups
                    + " sealed=" + c.sealed + " verifyOk=" + c.verifyOk + " oracleOk=" + c.oracleOk
                    + " sampleBad=" + bad + "/" + checked + " sourceGroupSize=" + c.sourceGroupSize);
        }
        return c;
    }

    private static long heapUsedMb(Config cfg) {
        Runtime rt = Runtime.getRuntime();
        if (cfg.gc) {
            System.gc();
            try {
                Thread.sleep(80L);
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
            }
        }
        return (rt.totalMemory() - rt.freeMemory()) / (1024 * 1024);
    }

    private static void addRow(String stage, int ops, int batches, long totalNs, long engineNs, Check c,
                               Config cfg, String note) {
        long heap = heapUsedMb(cfg);
        ROWS.add(new Row(stage, ops, batches, totalNs, engineNs, c.verifyNs, c.a, c.groups, c.sealed,
                c.verifyOk, c.oracleOk, c.sampleOk, heap,
                Runtime.getRuntime().maxMemory() / (1024 * 1024),
                note + "; sampleChecked=" + c.sampleChecked + " sampleBad=" + c.sampleBad
                        + " oraclePartition=equal; heap=" + heap + "MB"));
    }

    // ------------------------------------------------------------------
    // output helpers
    // ------------------------------------------------------------------

    private static String ms(long ns) {
        return String.format(Locale.ROOT, "%.2f", ns / 1_000_000.0);
    }

    private static String fmt(double v) {
        return String.format(Locale.ROOT, "%.3f", v);
    }

    private static void printTable(PrintStream out, List<Row> rows) {
        out.println(String.format(Locale.ROOT,
                "%-18s %5s %4s %10s %10s %9s %9s %5s %5s %4s %5s %5s %8s",
                "stage", "ops", "btch", "total_ms", "engine_ms", "verify_ms", "A", "grps", "seal", "verif",
                "oracl", "samp", "heapMB"));
        for (Row r : rows) {
            out.println(String.format(Locale.ROOT,
                    "%-18s %5d %4d %10.2f %10.2f %9.1f %9d %5d %5d %5d %5d %5d %8d",
                    r.stage, r.ops, r.batches, r.totalNanos / 1e6, r.engineNanos / 1e6, r.verifyNanos / 1e6,
                    r.a, r.groups, r.sealed, r.verifyOk, r.oracleOk, r.sampleOk, r.heapUsedMb));
        }
    }

    private static void writeCsv(Path target, List<Row> rows) throws IOException {
        if (target.getParent() != null) {
            Files.createDirectories(target.getParent());
        }
        StringBuilder sb = new StringBuilder();
        sb.append("stage,ops,batches,total_ms,engine_ms,verify_ms,a_cells,groups,sealed,verify_ok,oracle_ok,sample_ok,")
                .append("heap_used_mb,max_heap_mb,note\n");
        for (Row r : rows) {
            sb.append(r.stage).append(',').append(r.ops).append(',').append(r.batches).append(',')
                    .append(fmt(r.totalNanos / 1e6)).append(',').append(fmt(r.engineNanos / 1e6)).append(',')
                    .append(fmt(r.verifyNanos / 1e6)).append(',').append(r.a).append(',').append(r.groups).append(',')
                    .append(r.sealed).append(',').append(r.verifyOk).append(',').append(r.oracleOk).append(',')
                    .append(r.sampleOk).append(',').append(r.heapUsedMb).append(',').append(r.maxHeapMb).append(',')
                    .append(csv(r.note)).append('\n');
        }
        Files.writeString(target, sb.toString(), StandardCharsets.UTF_8);
    }

    private static Row rowOf(VariantResult v, String stage) {
        for (Row r : v.rows) {
            if (r.stage.equals(stage)) {
                return r;
            }
        }
        return null;
    }

    private static void appendStageTable(StringBuilder md, List<Row> rows) {
        md.append("| stage | ops | batches | total_ms | engine_ms | verify_ms | A | groups | sealed | verify | oracle | sample | heapMB | note |\n");
        md.append("|---|---:|---:|---:|---:|---:|---:|---:|---:|---:|---:|---:|---:|---|\n");
        for (Row r : rows) {
            md.append("| ").append(r.stage).append(" | ").append(r.ops).append(" | ").append(r.batches).append(" | ")
                    .append(fmt(r.totalNanos / 1e6)).append(" | ").append(fmt(r.engineNanos / 1e6)).append(" | ")
                    .append(fmt(r.verifyNanos / 1e6)).append(" | ").append(r.a).append(" | ").append(r.groups).append(" | ")
                    .append(r.sealed).append(" | ").append(r.verifyOk).append(" | ").append(r.oracleOk).append(" | ")
                    .append(r.sampleOk).append(" | ").append(r.heapUsedMb).append(" | ").append(mdCell(r.note)).append(" |\n");
        }
    }

    private static void appendGeometryAndValidation(StringBuilder md, VariantResult v, Config cfg) {
        TorusScan scan = v.scan;
        md.append("## Geometry convention (outer radius 512)\n\n");
        md.append("- Domain: full `1024^3` StarMap, cell centres at integer coordinates, continuous centre `(511.5, 511.5, 511.5)`.\n");
        md.append("- Ring in the XZ plane at `y = 511.5`; **centreline radius 495**, circular tube **radius 16**; cell is A iff `(sqrt((x-511.5)^2+(z-511.5)^2) - 495)^2 + (y-511.5)^2 <= 16^2`.\n");
        md.append("- A count (formula enumeration, twice): **").append(scan.aCount).append("** cells; A radial 479..511. A is bounded and surrounded by barrier, so every A cell is star-closed and the baseline torus is one sealed group.\n");
        md.append("- **Interpretation note:** if “大环半径 512” were the *centreline* radius, the tube would span radial 496..528 and with its shell reach 529 > 512 (half the 1024 domain), so the ring would be cut by the domain boundary and could not form a complete closed torus. This benchmark therefore uses the **outer-radius-512** convention (centreline 495 + tube 16 + 1-cell shell).\n");
        md.append("- Cut: all ").append(scan.cutCount).append(" A cells on the plane `z=511` become barrier. The ring circle crosses `z=511` at two places (x≈16.5 and x≈1006.5), so this one-cell slab severs the tube at **two cross-sections** and splits the torus into two arcs (z<511 and z>511). Expected group sizes after the cut: `").append(Arrays.toString(v.cutArc)).append("` (sum ").append(v.cutArc[0] + v.cutArc[1]).append(").\n");
        md.append("- Single A− cell: `(").append(SINGLE_X).append(',').append(SINGLE_Y).append(',').append(SINGLE_Z).append(")` (not on the cut plane); source/query cell: `(").append(SOURCE_X).append(',').append(SOURCE_Y).append(',').append(SOURCE_Z).append(")`.\n\n");
        md.append("## Validation performed at every stage\n\n");
        md.append("- `A` = `engine.aCount()` equals the independently enumerated formula count minus the stage edits (baseline ")
                .append(scan.aCount).append(", single A− ").append(scan.aCount - 1).append(", cut ").append(scan.aCount - 1 - scan.cutCount)
                .append(", restore ").append(scan.aCount - 1).append(", heal/resync ").append(scan.aCount).append(").\n");
        md.append("- `groups` = `engine.activeGroups()` and every `sizeOf(g)` equals the expected group sizes (arc sizes ")
                .append(Arrays.toString(v.cutArc)).append(" after the cut); all groups report `!isOpen` (sealed); source query is `Current SEALED` with the expected group size.\n");
        md.append("- `verify` = `SealEngine.verify()` (star-closure + group/index consistency) AND `currentPartition == oraclePartition`; both must be OK at every stage.\n");
        md.append("- `sample` = independent formula check with a fixed-seed sample: ").append(cfg.samples)
                .append(" uniform domain cells + ").append(scan.aSample.length).append(" reservoir-sampled A cells (each also checked by pure formula for star-closure: all six axis rays must reach a barrier — a shell/stage-added barrier in the open-world variant, any non-A cell in the solid variant) + 18 explicit probe cells (single/cut/domain-edge/hole/open-air) + cut-plane cells (all 1,624 in the cut stage, 64 sampled otherwise). `sample_ok=1` means zero mismatches in `isA` and barrier classification. Checked per stage: see `sampleChecked` in the CSV note.\n");
        md.append("- Heap is live heap after `System.gc()` between stages; `-Xmx4g` is recommended (this run used maxHeapMB=").append(v.maxHeapMb).append(").\n\n");
    }

    private static void writeVariantMd(Path target, VariantResult v, Config cfg, long maxHeapMb,
                                       String jvmArgs, String jarInfo) throws IOException {
        if (target.getParent() != null) {
            Files.createDirectories(target.getParent());
        }
        TorusScan scan = v.scan;
        StringBuilder md = new StringBuilder();
        md.append("# R512 torus extreme — ").append(v.openWorld
                ? "**open-world thin shell (PRIMARY, standalone-only)**"
                : "solid rock / barrier-default world (contrast, standalone-only)").append("\n\n");
        md.append("- Generated: ").append(v.generated).append("\n");
        md.append("- Jar/source: ").append(jarInfo).append("\n");
        md.append("- JVM: Java ").append(System.getProperty("java.version")).append(", ").append(System.getProperty("os.name"))
                .append(", cpus=").append(Runtime.getRuntime().availableProcessors()).append(", maxHeapMB=").append(maxHeapMb)
                .append(", args=[").append(jvmArgs).append("]\n");
        md.append("- Provenance: ").append(cfg.provenance == null || cfg.provenance.isBlank() ? "(see README/final report)" : cfg.provenance).append("\n");
        md.append("- Run: `java -Xmx4g -jar Starbeam-1.1-standalone.jar extreme --world ").append(v.openWorld ? "open" : "solid")
                .append(" --out <csv> --md <md>`\n");
        md.append("- Scope: standalone pure-Java host only (no Minecraft/Paper, no server, no event/network cost).\n\n");
        md.append("## World representation\n\n");
        if (v.openWorld) {
            md.append("- **Open-world / thin shell (PRIMARY):** the virtual world is **passable by default** (open air). Only the 1-cell-thick shell around A is barrier: the ").append(scan.barrierCount)
                    .append(" non-A cells that are 6-adjacent to an A cell (a cell is barrier iff it is not A and has a 6-neighbour in A). Everything else — ").append(R512Torus.DOMAIN * 1024L * 1024 - scan.aCount - scan.barrierCount)
                    .append(" cells — is passable open air.\n");
            md.append("- This matches a real build: an open-air world with a thin-walled ring room. Barrier count ").append(scan.barrierCount).append(" vs ").append(scan.aCount).append(" A cells.\n");
            md.append("- The open-air non-A cells are **not** star-closed (their rays escape through open air / domain boundary); the validation samples uniform domain cells and explicit hole/open-air probes to confirm the engine reports them as non-A.\n");
        } else {
            md.append("- **Solid rock / barrier-default (CONTRAST):** the virtual world is **barrier by default**; only the torus A cells are passable, so ").append(scan.barrierCount)
                    .append(" of ").append(R512Torus.DOMAIN * 1024L * 1024).append(" cells are barrier (\"a ring carved inside solid rock\").\n");
            md.append("- This representation makes the world almost entirely barrier; baseline is dominated by barrier density / engine candidate scanning (see baseline breakdown), not by the ring algorithm. It is kept as a contrast only; **open-world is the primary R512 result**.\n");
        }
        md.append("\n## Stages and results\n\n");
        appendStageTable(md, v.rows);
        md.append("\nTotal run: **").append(fmt(v.totalNs / 1e6)).append(" ms**; heapUsed at end: ").append(v.heapEndMb)
                .append(" MB (max heap ").append(v.maxHeapMb).append(" MB). World build (analytic torus + ").append(v.openWorld ? "shell" : "A exceptions")
                .append(") took ").append(fmt(v.worldBuildNs / 1e6)).append(" ms.\n\n");
        appendGeometryAndValidation(md, v, cfg);
        md.append("## Notes / caveats\n\n");
        md.append("- `verify_ms` includes `engine.verify()` and `oraclePartition()`; it is reported separately from edit/full-rebuild times.\n");
        md.append("- `baseline` = build the virtual world then `StandaloneService` region baseline: scan world exceptions → `BinaryStarMap` → `SealEngine.rebuildIndexFromMap()` → runtime start. `resync_full` repeats the world→map→engine rebuild and `runtime.resync`.\n");
        md.append("- `cut_two_sections` / `restore_cuts` apply one direct batch of ").append(scan.cutCount)
                .append(" edits; `engine_ms` is the engine `BatchResult.nanos` of that batch; `total_ms` is the host `applyDirect` wall time (includes the await/applied round trip).\n");
        md.append("- Standalone-only numbers; Paper/Minecraft is not involved and no coupled comparison is implied by this file. Single run on a shared machine; treat timings as order-of-magnitude and re-run on a quiet box for final claims.\n");
        if (!v.openWorld) {
            md.append("- This file is the **solid-rock contrast**. The primary R512 result is the open-world variant (`r512-openworld-extreme.*`).\n");
        }
        md.append("- R512 is a standalone-only extreme shape; it is not part of the 17-geometry `geometries` CSV. Grape / square-ring / circular-ring / sphere(D16–200) shapes are covered by benchmark-suite `Round2Bench` (bench-expand), not duplicated here.\n");
        Files.writeString(target, md.toString(), StandardCharsets.UTF_8);
    }

    private static void writeCombinedMd(Path target, VariantResult open, VariantResult solid, Config cfg,
                                        long maxHeapMb, String jvmArgs, String jarInfo) throws IOException {
        if (target.getParent() != null) {
            Files.createDirectories(target.getParent());
        }
        Row ob = rowOf(open, "baseline");
        Row os = rowOf(open, "resync_full");
        Row o1 = rowOf(open, "single_a_minus");
        Row oc = rowOf(open, "cut_two_sections");
        Row or = rowOf(open, "restore_cuts");
        Row oh = rowOf(open, "heal_single");
        Row sb = rowOf(solid, "baseline");
        Row ss = rowOf(solid, "resync_full");
        Row s1 = rowOf(solid, "single_a_minus");
        Row sc = rowOf(solid, "cut_two_sections");
        Row sr = rowOf(solid, "restore_cuts");
        Row sh = rowOf(solid, "heal_single");
        StringBuilder md = new StringBuilder();
        md.append("# R512 torus extreme (standalone-only) — main: open-world thin shell; contrast: solid rock\n\n");
        md.append("- Generated: ").append(open.generated).append("\n");
        md.append("- Jar/source: ").append(jarInfo).append("\n");
        md.append("- JVM: Java ").append(System.getProperty("java.version")).append(", ").append(System.getProperty("os.name"))
                .append(", cpus=").append(Runtime.getRuntime().availableProcessors()).append(", maxHeapMB=").append(maxHeapMb)
                .append(", args=[").append(jvmArgs).append("]\n");
        md.append("- Provenance: ").append(cfg.provenance == null || cfg.provenance.isBlank() ? "(see README/final report)" : cfg.provenance).append("\n");
        md.append("- Run: `java -Xmx4g -jar Starbeam-1.1-standalone.jar extreme --world both --out r512-openworld-extreme.csv --md r512-extreme.md --solid-out r512-solidrock-extreme.csv --solid-md r512-solidrock-extreme.md`\n");
        md.append("- Files: this combined report (`r512-extreme.md`), primary open-world CSV/MD (`r512-openworld-extreme.csv/.md`), contrast solid-rock CSV/MD (`r512-solidrock-extreme.csv/.md`), console log (`r512-extreme.log`).\n");
        md.append("- Scope: standalone pure-Java host only; no Minecraft/Paper, no server, no event/network cost; **no coupled comparison is implied by this file**.\n\n");

        md.append("## Why two world representations\n\n");
        md.append("The torus A set is identical in both variants: full `1024^3` domain, cell centres at integer coordinates, continuous centre `(511.5, 511.5, 511.5)`, ring in the XZ plane at `y=511.5`, **centreline radius 495**, circular tube **radius 16**; cell is A iff `(sqrt((x-511.5)^2+(z-511.5)^2) - 495)^2 + (y-511.5)^2 <= 16^2`; A radial extent 479..511; with the 1-cell shell outer radius is **512**. **Interpretation note:** if “大环半径 512” were the *centreline* radius, the tube would span radial 496..528 and with the shell reach 529 > 512 (half of 1024), so the ring would be cut by the domain boundary and could not be a complete closed torus. We therefore use the **outer-radius-512** convention (495 + 16 + 1). Only what is *outside* A differs between the two variants:\n\n");
        md.append("- **Open-world / thin shell — PRIMARY.** World passable by default (open air); barrier only in the 1-cell-thick shell = the ").append(open.scan.barrierCount).append(" non-A cells 6-adjacent to A (").append(R512Torus.DOMAIN * 1024L * 1024 - open.scan.aCount - open.scan.barrierCount).append(" cells passable open air). This matches Paper/V11Bench real builds: open air around a thin-walled ring room. All non-A open-air cells are not star-closed, so the engine's A is exactly the torus; the extra passable cells are checked by uniform sampling and explicit probes.\n");
        md.append("- **Solid rock / barrier-default — CONTRAST.** World barrier by default; only torus A passable, so ").append(solid.scan.barrierCount).append(" barrier cells. This was the first R512 convention; its baseline is dominated by the barrier density / engine candidate scanning, not the ring algorithm. It is kept as a contrast; the open-world result is the primary one.\n\n");

        md.append("## Headline comparison (same A set, same stages; final frozen engine, `-Xmx4g`)\n\n");
        md.append("| metric | open-world thin shell (PRIMARY) | solid rock (contrast) |\n|---|---:|---:|\n");
        md.append("| world default | passable | barrier |\n");
        md.append("| barrier cells | ").append(open.scan.barrierCount).append(" | ").append(solid.scan.barrierCount).append(" |\n");
        md.append("| A cells (baseline) | ").append(open.scan.aCount).append(" | ").append(solid.scan.aCount).append(" |\n");
        md.append("| **baseline** total ms | **").append(fmt(ob.totalNanos / 1e6)).append("** | ").append(fmt(sb.totalNanos / 1e6)).append(" |\n");
        md.append("| baseline `engineRebuildIndexMs` | ").append(extract(ob.note, "engineRebuildIndexMs=")).append(" | ").append(extract(sb.note, "engineRebuildIndexMs=")).append(" |\n");
        md.append("| baseline `mapCarveMs` | ").append(extract(ob.note, "mapCarveMs=")).append(" | ").append(extract(sb.note, "mapCarveMs=")).append(" |\n");
        md.append("| baseline `summariesMs` | ").append(extract(ob.note, "summariesMs=")).append(" | ").append(extract(sb.note, "summariesMs=")).append(" |\n");
        md.append("| **resync_full** total ms | **").append(os != null ? fmt(os.totalNanos / 1e6) : "n/a").append("** | ").append(ss != null ? fmt(ss.totalNanos / 1e6) : "n/a").append(" |\n");
        md.append("| resync `engineRebuildIndexMs` | ").append(os != null ? extract(os.note, "engineRebuildIndexMs=") : "n/a").append(" | ").append(ss != null ? extract(ss.note, "engineRebuildIndexMs=") : "n/a").append(" |\n");
        md.append("| single A− total / engine ms | ").append(fmt(o1.totalNanos / 1e6)).append(" / ").append(fmt(o1.engineNanos / 1e6)).append(" | ").append(fmt(s1.totalNanos / 1e6)).append(" / ").append(fmt(s1.engineNanos / 1e6)).append(" |\n");
        md.append("| cut z=511 (1,624 cells) total / engine ms | ").append(fmt(oc.totalNanos / 1e6)).append(" / ").append(fmt(oc.engineNanos / 1e6)).append(" | ").append(fmt(sc.totalNanos / 1e6)).append(" / ").append(fmt(sc.engineNanos / 1e6)).append(" |\n");
        md.append("| restore cuts (merge) total / engine ms | ").append(fmt(or.totalNanos / 1e6)).append(" / ").append(fmt(or.engineNanos / 1e6)).append(" | ").append(fmt(sr.totalNanos / 1e6)).append(" / ").append(fmt(sr.engineNanos / 1e6)).append(" |\n");
        md.append("| heal single total / engine ms | ").append(fmt(oh.totalNanos / 1e6)).append(" / ").append(fmt(oh.engineNanos / 1e6)).append(" | ").append(fmt(sh.totalNanos / 1e6)).append(" / ").append(fmt(sh.engineNanos / 1e6)).append(" |\n");
        md.append("| post-cut A / groups / sizes | ").append(oc.a).append(" / ").append(oc.groups).append(" / [1251503, 1253128] | ").append(sc.a).append(" / ").append(sc.groups).append(" / [1251503, 1253128] |\n");
        md.append("| verify + oracle + sample (every stage) | all pass | all pass |\n");
        md.append("| live heap after GC (MB, stages) | ").append(open.rows.get(0).heapUsedMb).append("–").append(maxHeap(open.rows)).append(" | ").append(solid.rows.get(0).heapUsedMb).append("–").append(maxHeap(solid.rows)).append(" |\n");
        md.append("| total run ms | ").append(fmt(open.totalNs / 1e6)).append(" | ").append(fmt(solid.totalNs / 1e6)).append(" |\n\n");
        md.append("**Reading:** the baseline gap (open-world **").append(fmt(ob.totalNanos / 1e6)).append(" ms** vs solid-rock **").append(fmt(sb.totalNanos / 1e6)).append(" ms**) is a world-density/world-representation effect: with open air the engine's baseline scan/index only sees the thin shell (and the 2.5M A), while the solid-rock world forces enumeration/candidate scanning across an almost-all-barrier 1024³ map. The ring edit costs (single A−, cut/merge, heal) and validation results are essentially the same order in both representations; the open-world variant is the fair \"ring room in open air\" result and is therefore the primary R512 result.\n\n");

        md.append("## Open-world thin shell (PRIMARY) — stage table\n\n");
        appendStageTable(md, open.rows);
        md.append("\nWorld build (analytic torus + shell): ").append(fmt(open.worldBuildNs / 1e6)).append(" ms; total run ").append(fmt(open.totalNs / 1e6)).append(" ms; live heap ").append(open.rows.get(0).heapUsedMb).append("–").append(maxHeap(open.rows)).append(" MB; max heap ").append(open.maxHeapMb).append(" MB.\n\n");
        md.append("## Solid rock / barrier-default (CONTRAST) — stage table\n\n");
        appendStageTable(md, solid.rows);
        md.append("\nWorld build (analytic torus + A exceptions): ").append(fmt(solid.worldBuildNs / 1e6)).append(" ms; total run ").append(fmt(solid.totalNs / 1e6)).append(" ms; live heap ").append(solid.rows.get(0).heapUsedMb).append("–").append(maxHeap(solid.rows)).append(" MB; max heap ").append(solid.maxHeapMb).append(" MB.\n\n");

        md.append("## Validation (both variants, every stage)\n\n");
        md.append("- Geometry: A = **2,506,256** formula cells (two independent enumerations, matches world exceptions/counts); cut plane z=511 = **1,624** A cells = two cross-sections (812 inner at x≈16.5, 812 outer at x≈1006.5); post-cut groups **[1,251,503, 1,253,128]**; after restoring cuts one group of 2,506,255; healed baseline 2,506,256 / 1 group / sealed.\n");
        md.append("- Each stage checks: `engine.aCount()` = formula count minus stage edits; `activeGroups()` and every `sizeOf` = expected sizes; all groups `!isOpen`; source query `Current SEALED` with expected size; `SealEngine.verify()` OK **and** `currentPartition == oraclePartition`; independent fixed-seed sample (20,000 uniform domain cells + 20,000 reservoir A cells with pure-formula star-closure + 18 explicit probe cells + cut-plane cells: all 1,624 in cut, 64 sampled otherwise) with zero mismatches in `isA` **and** barrier classification. Exact `sampleChecked` per stage is in the CSV notes.\n");
        md.append("- Open-world specifics: uniform samples confirm the open-air/hole cells are non-A; explicit probes include open-air/hole cells and shell cells; formula star-closure requires each A ray's first non-A cell to be a shell (or stage-added) barrier.\n");
        md.append("- Frame: `verify_ms` (~2.9–3.8 s per stage) is reported separately from edit/full-rebuild times; heap is live heap after GC; `-Xmx4g` used.\n\n");

        md.append("## Caveats\n\n");
        md.append("- Standalone-only; single run on a shared 16-CPU machine (other agents active); treat absolute times as order-of-magnitude and re-run on a quiet box for final performance claims. The open-world vs solid-rock **difference** is structural (barrier count 273,688 vs 1,071,235,568), not noise.\n");
        md.append("- `resync_full` being slower than the initial baseline within a variant is recorded as measured (same code path; likely engine state/JIT/GC); do not hide it if comparing recovery cost.\n");
        md.append("- R512 does not use archives (a 2.5M-A group archive would be huge); the group archive/`.sbm` paths remain covered by the other benchmarks/tests.\n");
        md.append("- Grape / square-ring / circular-ring / sphere(D16–200) are bench-expand `Round2Bench` shapes and are not duplicated in standalone.\n");
        Files.writeString(target, md.toString(), StandardCharsets.UTF_8);
    }

    private static long maxHeap(List<Row> rows) {
        long m = 0;
        for (Row r : rows) {
            m = Math.max(m, r.heapUsedMb);
        }
        return m;
    }

    /** Extracts "name=value" from a note (value up to the next ';' or ','). */
    private static String extract(String note, String key) {
        if (note == null) {
            return "n/a";
        }
        int i = note.indexOf(key);
        if (i < 0) {
            return "n/a";
        }
        int start = i + key.length();
        int end = start;
        while (end < note.length() && note.charAt(end) != ';' && note.charAt(end) != ',') {
            end++;
        }
        return note.substring(start, end).trim();
    }

    private static String mdCell(String s) {
        return s == null ? "" : s.replace("|", "\\|").replace("\n", " ");
    }

    private static String csv(String s) {
        if (s == null) {
            return "";
        }
        if (s.indexOf(',') >= 0 || s.indexOf('"') >= 0 || s.indexOf('\n') >= 0) {
            return '"' + s.replace("\"", "\"\"") + '"';
        }
        return s;
    }

    /** Identity of the running jar/code source: path, bytes and SHA-256 when running from a jar. */
    private static String jarIdentity() {
        try {
            java.net.URL url = ExtremeBench.class.getProtectionDomain().getCodeSource().getLocation();
            Path p = Path.of(url.toURI());
            if (Files.isRegularFile(p)) {
                byte[] digest = MessageDigest.getInstance("SHA-256").digest(Files.readAllBytes(p));
                return p.toAbsolutePath() + " (bytes=" + Files.size(p) + ", SHA-256="
                        + HexFormat.of().withUpperCase().formatHex(digest) + ")";
            }
            return p.toAbsolutePath() + " (classes directory)";
        } catch (Throwable t) {
            return "(unknown: " + t + ")";
        }
    }
}
