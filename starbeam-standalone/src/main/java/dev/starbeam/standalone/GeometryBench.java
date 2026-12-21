package dev.starbeam.standalone;

import dev.starbeam.engine.runtime.SealQueryResult;

import java.io.IOException;
import java.io.PrintStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Comparator;
import java.util.List;
import java.util.Locale;
import java.util.stream.Stream;

/**
 * Per-geometry standalone benchmark over the 17 standard benchmark-suite geometries, emitting a
 * machine-readable CSV for coupled-Paper vs standalone comparisons.
 *
 * <p>Phases per geometry: {@code boot}, optional {@code build_step} (one direct batch per barrier
 * block, bottom-up), {@code destroy_batch}, {@code build_batch} (all baseline barrier blocks in a
 * single direct batch), {@code verify} (when the interior is small enough), {@code query},
 * {@code toggle_baseline} (event break/place of top-facing skin cells, each flushed next tick and
 * drained), {@code toggle_coalesced} (worker held during the burst; events merge, final diff once
 * quiescent), {@code archive_save}/{@code archive_load}, {@code destroy_final}.</p>
 *
 * <p>CSV columns: {@code geometry,phase,ops,total_ms,ops_per_s,p50_ms,p95_ms,p99_ms,max_ms,engine_ms,
 * batches,toggles,a_cells,groups,sealed,verify_ok,note}. {@code sealed}: 1 = source is Current
 * SEALED, 0 = not sealed, -1 = n/a. {@code verify_ok}: 1 = engine.verify()+oracle partition equal,
 * 0 = failed, -1 = not run on this geometry.</p>
 */
public final class GeometryBench {
    private GeometryBench() {
    }

    public static final class Config {
        public Path outCsv;
        public String only;
        public int toggles = 10;
        public int queryOps = 1000;
        public int stepMaxCells = 20000;
        public long verifyMaxCells = 500_000L;
        public boolean step = true;
        public boolean archive = true;
        public boolean warmup = true;
        public int queueCapacity = 64;
        public long timeoutMs = 30000L;
    }

    private record Row(String geometry, String phase, int ops, long totalNanos, double p50Ms, double p95Ms,
                       double p99Ms, double maxMs, double engineMs, int batches, int toggles, long a, int groups,
                       int sealed, int verify, String note) {
    }

    private static final List<Row> ROWS = new ArrayList<>();

    /** Runs the geometry benchmark; returns false if any geometry failed (error rows are still written). */
    public static boolean run(PrintStream out, Config cfg) throws IOException {
        ROWS.clear();
        List<GeometryCatalog.GeometryDef> all = GeometryCatalog.all();
        List<GeometryCatalog.GeometryDef> selected = new ArrayList<>();
        if (cfg.only != null && !cfg.only.isBlank()) {
            for (String n : cfg.only.split(",")) {
                String name = n.trim();
                if (name.isEmpty()) {
                    continue;
                }
                GeometryCatalog.GeometryDef found = null;
                for (GeometryCatalog.GeometryDef g : all) {
                    if (g.name.equals(name)) {
                        found = g;
                        break;
                    }
                }
                if (found == null) {
                    throw new IllegalArgumentException("unknown geometry '" + name + "'; known: " + GeometryCatalog.names());
                }
                selected.add(found);
            }
        } else {
            selected.addAll(all);
        }
        out.println("Starbeam 1.1 standalone geometry benchmark (pure Java, no Bukkit/Paper)");
        out.println("java=" + System.getProperty("java.version") + " os=" + System.getProperty("os.name")
                + " cpus=" + Runtime.getRuntime().availableProcessors() + " maxHeapMB="
                + Runtime.getRuntime().maxMemory() / (1024 * 1024));
        out.println("geometries=" + selected.size() + " toggles(cycles)=" + cfg.toggles + " queryOps=" + cfg.queryOps
                + " stepMaxCells=" + cfg.stepMaxCells + " verifyMaxCells=" + cfg.verifyMaxCells
                + " step=" + cfg.step + " archive=" + cfg.archive + " timeoutMs=" + cfg.timeoutMs);
        out.println("source geometries: benchmark-suite harness Geometry.java (domain coordinates, exact barrier sets)");
        out.println();
        if (cfg.warmup) {
            long wt = System.nanoTime();
            warmup(cfg);
            out.println(String.format(Locale.ROOT, "warmup: %.1f ms (not recorded)", (System.nanoTime() - wt) / 1e6));
        }
        Path tmp = Files.createTempDirectory("starbeam-geometry-bench-");
        int errors = 0;
        try {
            for (GeometryCatalog.GeometryDef def : selected) {
                long g0 = System.nanoTime();
                try {
                    runGeometry(out, def, cfg, tmp);
                    out.println(String.format(Locale.ROOT, "[%s] done in %.1f ms", def.name,
                            (System.nanoTime() - g0) / 1e6));
                } catch (Throwable t) {
                    errors++;
                    out.println("[" + def.name + "] ERROR: " + t);
                    ROWS.add(new Row(def.name, "error", 0, System.nanoTime() - g0, 0, 0, 0, 0, 0, 0, 0,
                            -1, -1, -1, -1, "error=" + String.valueOf(t).replace(',', ';')));
                }
                // Let large per-geometry structures become collectible before the next geometry.
                if (def.sx >= 80 || def.sy >= 80 || def.sz >= 80) {
                    System.gc();
                }
            }
        } finally {
            try (Stream<Path> walk = Files.walk(tmp)) {
                walk.sorted(Comparator.reverseOrder()).forEach(p -> {
                    try {
                        Files.deleteIfExists(p);
                    } catch (IOException ignored) {
                    }
                });
            } catch (IOException ignored) {
            }
        }
        printTable(out);
        Path target = cfg.outCsv != null ? cfg.outCsv : Path.of("starbeam-standalone-geometries.csv");
        if (target.getParent() != null) {
            Files.createDirectories(target.getParent());
        }
        Files.writeString(target, toCsv(), StandardCharsets.UTF_8);
        out.println();
        out.println("CSV: " + target.toAbsolutePath());
        out.println("GEOMETRY BENCH " + (errors == 0 ? "OK" : "FAIL") + " (" + selected.size() + " geometries, "
                + errors + " errors)");
        return errors == 0;
    }

    private static void warmup(Config cfg) {
        GeometryCatalog.GeometryDef def = GeometryCatalog.byName("box5");
        VirtualWorld world = new VirtualWorld("warmup", def.sx, def.sy, def.sz);
        try (StandaloneService svc = StandaloneService.singleRegion(world, cfg.queueCapacity, 5000, 250)) {
            List<BlockEdit> edits = new ArrayList<>();
            for (int[] c : def.barrierCells) {
                edits.add(BlockEdit.barrier(c[0], c[1], c[2]));
            }
            svc.applyDirect(edits);
            int[] tc = {def.topCenterX, def.topCenterY, def.topCenterZ};
            svc.eventEdit(tc[0], tc[1], tc[2], false);
            svc.bridge().drain(5000);
            svc.eventEdit(tc[0], tc[1], tc[2], true);
            svc.bridge().drain(5000);
            svc.queryAt(def.sourceX, def.sourceY, def.sourceZ);
            svc.region("r0").verify();
        }
    }

    private static void runGeometry(PrintStream out, GeometryCatalog.GeometryDef def, Config cfg, Path tmp)
            throws IOException {
        VirtualWorld world = new VirtualWorld("geo-" + def.name, def.sx, def.sy, def.sz);
        long b0 = System.nanoTime();
        StandaloneService svc = StandaloneService.singleRegion(world, cfg.queueCapacity, cfg.timeoutMs, 250);
        long bootNs = System.nanoTime() - b0;
        HeadlessBridge bridge = svc.bridge();
        StandaloneRegion region = svc.region("r0");
        try {
            ROWS.add(new Row(def.name, "boot", 0, bootNs, 0, 0, 0, 0, 0, 0, 0, 0, 0, -1, -1,
                    "domain=" + def.sx + "x" + def.sy + "x" + def.sz + " barrier=" + def.barrierCount
                            + " interior=" + def.interiorCount + " plugs=" + def.plugCount
                            + " topSkin=" + def.topSkin.length));

            List<BlockEdit> barrierEdits = new ArrayList<>(def.barrierCount);
            List<BlockEdit> airEdits = new ArrayList<>(def.barrierCount);
            for (int[] c : def.barrierCells) {
                barrierEdits.add(BlockEdit.barrier(c[0], c[1], c[2]));
                airEdits.add(BlockEdit.passable(c[0], c[1], c[2]));
            }

            int verifyState = -1;
            // ---- optional stepwise build (one direct batch per barrier block, bottom-up) --------
            if (cfg.step && def.barrierCount <= cfg.stepMaxCells) {
                long t0 = System.nanoTime();
                Timing tm = svc.stepApply(barrierEdits);
                long wallNs = System.nanoTime() - t0;
                checkBaseline(def, region, svc, "build_step");
                ROWS.add(new Row(def.name, "build_step", tm.ops(), wallNs, tm.p50Ms(), tm.p95Ms(), tm.p99Ms(),
                        tm.maxMs(), tm.engineMs(), tm.batches, tm.toggles, region.engine().aCount(),
                        region.engine().activeGroups(), sealedAtSource(svc, def), -1,
                        "one direct batch per barrier block, order y,z,x; ops=" + tm.ops()));
                long d0 = System.nanoTime();
                StandaloneService.DirectReport dr = svc.applyDirect(airEdits);
                long dNs = System.nanoTime() - d0;
                ROWS.add(new Row(def.name, "destroy_batch", 1, dNs, 0, 0, 0, 0, dr.engineNanos / 1e6, dr.batches,
                        dr.toggles, region.engine().aCount(), region.engine().activeGroups(), sealedAtSource(svc, def),
                        -1, "single direct batch passable for all barrier cells; toggles=" + dr.toggles));
            }

            // ---- batch build: all baseline barrier blocks in one direct batch -------------------
            long bb0 = System.nanoTime();
            StandaloneService.DirectReport build = svc.applyDirect(barrierEdits);
            long bbNs = System.nanoTime() - bb0;
            if (!build.accepted()) {
                throw new IllegalStateException("build_batch rejected: " + build.regions);
            }
            checkBaseline(def, region, svc, "build_batch");
            ROWS.add(new Row(def.name, "build_batch", 1, bbNs, 0, 0, 0, 0, build.engineNanos / 1e6, build.batches,
                    build.toggles, region.engine().aCount(), region.engine().activeGroups(), sealedAtSource(svc, def),
                    -1, "single direct batch of " + barrierEdits.size() + " barrier blocks; toggles=" + build.toggles
                            + " A=" + region.engine().aCount() + " groups=" + region.engine().activeGroups()));

            // ---- verify + query ---------------------------------------------------------------
            if (def.interiorCount <= cfg.verifyMaxCells) {
                long v0 = System.nanoTime();
                StandaloneRegion.VerifyResult vr = region.verify();
                long vNs = System.nanoTime() - v0;
                verifyState = vr.ok() ? 1 : 0;
                ROWS.add(new Row(def.name, "verify", 1, vNs, 0, 0, 0, 0, 0, 0, 0, region.engine().aCount(),
                        region.engine().activeGroups(), sealedAtSource(svc, def), verifyState,
                        "engine.verify()+oraclePartition ok=" + (vr.ok() ? 1 : 0)
                                + (vr.problems().isEmpty() ? "" : " problems=" + vr.problems())));
            }
            int nq = Math.max(1, cfg.queryOps);
            long[] qs = new long[nq];
            long qt = 0;
            for (int i = 0; i < nq; i++) {
                long q0 = System.nanoTime();
                SealQueryResult r = svc.queryAt(def.sourceX, def.sourceY, def.sourceZ);
                long q1 = System.nanoTime();
                qs[i] = q1 - q0;
                qt += q1 - q0;
                if (!(r instanceof SealQueryResult.Current c) || !"SEALED".equals(c.verdict())) {
                    throw new IllegalStateException("query " + i + " at source was not Current SEALED");
                }
            }
            ROWS.add(new Row(def.name, "query", nq, qt, Timing.percentileMs(qs, 0.50),
                    Timing.percentileMs(qs, 0.95), Timing.percentileMs(qs, 0.99), Timing.percentileMs(qs, 1.0),
                    0, 0, 0, region.engine().aCount(), region.engine().activeGroups(), sealedAtSource(svc, def),
                    verifyState, "tryCurrent(local) at source -> Current SEALED; p50/p95/p99 per query"));

            int cycles = Math.max(1, cfg.toggles);
            int totalEvents = 2 * cycles; // break + place per cycle

            // ---- toggle baseline: each event flushed next tick and drained ---------------------
            long[] baseSamples = new long[totalEvents];
            long baseTotal = 0;
            long baseEngine = 0;
            long baseBatchesBefore = region.syncBatchesSnapshot();
            for (int c = 0; c < cycles; c++) {
                int[] cell = def.topSkin[c % def.topSkin.length];
                long a0 = System.nanoTime();
                svc.eventEdit(cell[0], cell[1], cell[2], false);
                if (bridge.drain(cfg.timeoutMs) < 0) {
                    throw new IllegalStateException("toggle_baseline drain timed out (break) at cycle " + c);
                }
                long a1 = System.nanoTime();
                baseSamples[2 * c] = a1 - a0;
                baseTotal += a1 - a0;
                baseEngine += region.runtime().lastApplyNanos();
                long b1 = System.nanoTime();
                svc.eventEdit(cell[0], cell[1], cell[2], true);
                if (bridge.drain(cfg.timeoutMs) < 0) {
                    throw new IllegalStateException("toggle_baseline drain timed out (place) at cycle " + c);
                }
                long b2 = System.nanoTime();
                baseSamples[2 * c + 1] = b2 - b1;
                baseTotal += b2 - b1;
                baseEngine += region.runtime().lastApplyNanos();
            }
            int baseBatches = (int) (region.syncBatchesSnapshot() - baseBatchesBefore);
            checkBaseline(def, region, svc, "toggle_baseline");
            ROWS.add(new Row(def.name, "toggle_baseline", totalEvents, baseTotal,
                    Timing.percentileMs(baseSamples, 0.50), Timing.percentileMs(baseSamples, 0.95),
                    Timing.percentileMs(baseSamples, 0.99), Timing.percentileMs(baseSamples, 1.0),
                    baseEngine / 1e6, baseBatches, totalEvents, region.engine().aCount(),
                    region.engine().activeGroups(), sealedAtSource(svc, def), verifyState,
                    "cycles=" + cycles + " topSkin[c%n] event break/place, each tick-flushed+drained (no backlog); "
                            + "per-event timing; engineMs=sum(lastApplyNanos)"));

            // ---- toggle coalesced: worker held during burst, events merge ---------------------
            region.pauseWorker();
            long coalescedBefore = bridge.coalescedSubmits();
            long deferredBefore = bridge.deferredTicks();
            int batchesBefore = (int) region.syncBatchesSnapshot();
            long c0 = System.nanoTime();
            int[] first = def.topSkin[0];
            svc.eventEdit(first[0], first[1], first[2], false);
            bridge.tick(); // quiescent before: priming break accepted and queued behind the paused worker
            for (int c = 0; c < cycles; c++) {
                int[] cell = def.topSkin[c % def.topSkin.length];
                svc.eventEdit(cell[0], cell[1], cell[2], false);
                svc.eventEdit(cell[0], cell[1], cell[2], true);
            }
            bridge.tick(); // non-quiescent: every pending position is deferred, nothing diffed
            int pendingAfterBurst = bridge.pendingSize();
            int peakPending = bridge.peakPending();
            region.resumeWorker();
            bridge.wake();
            int drainTicks = bridge.drain(cfg.timeoutMs);
            long c1 = System.nanoTime();
            if (drainTicks < 0) {
                throw new IllegalStateException("toggle_coalesced drain timed out");
            }
            int coalescedBatches = (int) (region.syncBatchesSnapshot() - batchesBefore);
            checkBaseline(def, region, svc, "toggle_coalesced");
            ROWS.add(new Row(def.name, "toggle_coalesced", 1 + 2 * cycles, c1 - c0, 0, 0, 0, 0, 0,
                    coalescedBatches, 2 * cycles, region.engine().aCount(), region.engine().activeGroups(),
                    sealedAtSource(svc, def), verifyState,
                    "worker paused during burst; events=" + (1 + 2 * cycles) + " distinctPending=" + pendingAfterBurst
                            + " peakPending=" + peakPending + " deferredTicksDelta="
                            + (bridge.deferredTicks() - deferredBefore) + " coalescedSubmitsDelta="
                            + (bridge.coalescedSubmits() - coalescedBefore) + " drainTicks=" + drainTicks
                            + " batches=" + coalescedBatches + " pending=" + bridge.pendingSize()));

            // ---- archive round trip -----------------------------------------------------------
            if (cfg.archive) {
                Path g = tmp.resolve(def.name + "-groups.tsv");
                Path s = tmp.resolve(def.name + "-world.sbm");
                long a0 = System.nanoTime();
                region.saveGroupArchive(g);
                long a1 = System.nanoTime();
                region.saveSbm(s);
                long a2 = System.nanoTime();
                ROWS.add(new Row(def.name, "archive_save", 2, a2 - a0, 0, 0, 0, 0, 0, 0, 0,
                        region.engine().aCount(), region.engine().activeGroups(), sealedAtSource(svc, def),
                        verifyState, "groupsMs=" + String.format(Locale.ROOT, "%.2f", (a1 - a0) / 1e6)
                                + " sbmMs=" + String.format(Locale.ROOT, "%.2f", (a2 - a1) / 1e6)
                                + " groupsBytes=" + Files.size(g) + " sbmBytes=" + Files.size(s)));
                long l0 = System.nanoTime();
                region.loadSbm(s);
                long l1 = System.nanoTime();
                region.loadGroupArchive(g);
                long l2 = System.nanoTime();
                boolean sealed = sealedAtSource(svc, def) == 1;
                boolean aOk = region.engine().aCount() == def.expectedA;
                boolean gOk = region.engine().activeGroups() == def.expectedGroups;
                int reloadVerify = -1;
                if (verifyState == 1) {
                    reloadVerify = region.verify().ok() ? 1 : 0;
                }
                checkBaseline(def, region, svc, "archive_load");
                ROWS.add(new Row(def.name, "archive_load", 2, l2 - l0, 0, 0, 0, 0, 0, 0, 0,
                        region.engine().aCount(), region.engine().activeGroups(), sealedAtSource(svc, def),
                        reloadVerify, "sbmMs=" + String.format(Locale.ROOT, "%.2f", (l1 - l0) / 1e6)
                                + " groupsMs=" + String.format(Locale.ROOT, "%.2f", (l2 - l1) / 1e6)
                                + " restored=" + (sealed && aOk && gOk ? 1 : 0)));
                if (!(sealed && aOk && gOk)) {
                    throw new IllegalStateException("archive round trip did not restore baseline state");
                }
            }

            // ---- final destroy ----------------------------------------------------------------
            long f0 = System.nanoTime();
            StandaloneService.DirectReport fin = svc.applyDirect(airEdits);
            long fNs = System.nanoTime() - f0;
            ROWS.add(new Row(def.name, "destroy_final", 1, fNs, 0, 0, 0, 0, fin.engineNanos / 1e6, fin.batches,
                    fin.toggles, region.engine().aCount(), region.engine().activeGroups(), sealedAtSource(svc, def),
                    -1, "single direct batch passable for all barrier cells; toggles=" + fin.toggles));
        } finally {
            try {
                svc.close();
            } catch (Throwable ignored) {
            }
        }
    }

    private static int sealedAtSource(StandaloneService svc, GeometryCatalog.GeometryDef def) {
        SealQueryResult q = svc.queryAt(def.sourceX, def.sourceY, def.sourceZ);
        if (q instanceof SealQueryResult.Current c) {
            return "SEALED".equals(c.verdict()) ? 1 : 0;
        }
        return 0;
    }

    private static void checkBaseline(GeometryCatalog.GeometryDef def, StandaloneRegion region,
                                      StandaloneService svc, String phase) {
        int a = region.engine().aCount();
        int groups = region.engine().activeGroups();
        int sealed = sealedAtSource(svc, def);
        if (a != def.expectedA || groups != def.expectedGroups || sealed != 1 || !svc.bridge().isEmpty()
                || !region.quiescent()) {
            throw new IllegalStateException(phase + ": baseline state mismatch for " + def.name + ": A=" + a
                    + " (expected " + def.expectedA + ") groups=" + groups + " (expected " + def.expectedGroups
                    + ") sealed=" + sealed + " pending=" + svc.bridge().pendingSize() + " quiescent="
                    + region.quiescent());
        }
    }

    private static void printTable(PrintStream out) {
        out.println();
        out.println(String.format(Locale.ROOT, "%-9s %-18s %6s %11s %9s %9s %9s %9s %9s %6s %7s %7s %5s %6s  %s",
                "geometry", "phase", "ops", "total_ms", "p50_ms", "p95_ms", "p99_ms", "max_ms", "engine_ms",
                "batch", "A", "groups", "seal", "verif", "note"));
        for (Row r : ROWS) {
            double totalMs = r.totalNanos() / 1e6;
            double opsPerSec = r.ops() > 0 && r.totalNanos() > 0 ? r.ops() * 1e9 / r.totalNanos() : 0.0;
            out.println(String.format(Locale.ROOT,
                    "%-9s %-18s %6d %11.2f %9.3f %9.3f %9.3f %9.3f %9.3f %6d %7d %7d %5d %6d  %s",
                    r.geometry(), r.phase(), r.ops(), totalMs, r.p50Ms(), r.p95Ms(), r.p99Ms(), r.maxMs(),
                    r.engineMs(), r.batches(), r.a(), r.groups(), r.sealed(), r.verify(), r.note()));
        }
    }

    private static String toCsv() {
        StringBuilder sb = new StringBuilder();
        sb.append("geometry,phase,ops,total_ms,ops_per_s,p50_ms,p95_ms,p99_ms,max_ms,engine_ms,batches,toggles,")
                .append("a_cells,groups,sealed,verify_ok,note\n");
        for (Row r : ROWS) {
            double totalMs = r.totalNanos() / 1e6;
            double opsPerSec = r.ops() > 0 && r.totalNanos() > 0 ? r.ops() * 1e9 / r.totalNanos() : 0.0;
            sb.append(r.geometry()).append(',').append(r.phase()).append(',').append(r.ops()).append(',')
                    .append(fmt(totalMs)).append(',').append(fmt(opsPerSec)).append(',')
                    .append(fmt(r.p50Ms())).append(',').append(fmt(r.p95Ms())).append(',')
                    .append(fmt(r.p99Ms())).append(',').append(fmt(r.maxMs())).append(',')
                    .append(fmt(r.engineMs())).append(',').append(r.batches()).append(',')
                    .append(r.toggles()).append(',').append(r.a()).append(',').append(r.groups()).append(',')
                    .append(r.sealed()).append(',').append(r.verify()).append(',')
                    .append(csv(r.note())).append('\n');
        }
        return sb.toString();
    }

    private static String fmt(double v) {
        return String.format(Locale.ROOT, "%.4f", v);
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
}
