package dev.starbeam.standalone;

import dev.starbeam.engine.runtime.SealQueryResult;

import java.io.IOException;
import java.io.PrintStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Locale;
import java.util.stream.Stream;

/**
 * Standalone (headless, no Minecraft server) benchmark for the Starbeam 1.1 host path.
 *
 * <p>Two scopes: {@code small} and {@code large} worlds, each with one region and a centred stone
 * room. Phases: standalone boot/baseline, batch build/destroy, stepwise per-block build/destroy,
 * direct toggles, bridge toggles with no backlog (one flush per event, next tick), bridge toggles
 * coalesced while the worker is held (all events merge; final diff taken once quiescent), point
 * queries, engine verify/oracle partition, group-archive + .sbm save/load round trip.</p>
 *
 * <p>All numbers are in-process wall time for the pure-Java host (runtime worker threads + tick
 * simulation on the calling thread). They contain no Bukkit scheduler, event dispatch, world
 * read/write or network cost; compare against Paper coupled timings with that in mind.</p>
 */
public final class Bench {
    private Bench() {
    }

    public static final class Config {
        public int smallGrid = 64;
        public int largeGrid = 256;
        public int smallRoom = 9;
        public int largeRoom = 17;
        public int smallToggles = 100;
        public int largeToggles = 300;
        public boolean large = true;
        public boolean stepLarge = true;
        public boolean warmup = true;
        public int queryOps = 2000;
        public int queueCapacity = 64;
        public long timeoutMs = 10000L;
        public Path outCsv;
    }

    private record Row(String scope, String phase, int ops, long totalNanos, double p50Ms, double p95Ms,
                       double p99Ms, double maxMs, double engineMs, int batches, int toggles, String note) {
    }

    private static final List<Row> ROWS = new ArrayList<>();

    /** Runs the benchmark; throws IOException only if the CSV output cannot be written. */
    public static boolean run(PrintStream out, Config cfg) throws IOException {
        ROWS.clear();
        out.println("Starbeam 1.1 standalone benchmark (pure Java, no Bukkit/Paper)");
        out.println("java=" + System.getProperty("java.version") + " os=" + System.getProperty("os.name")
                + " cpus=" + Runtime.getRuntime().availableProcessors() + " maxHeapMB="
                + Runtime.getRuntime().maxMemory() / (1024 * 1024));
        out.println(String.format(Locale.ROOT,
                "small: grid=%d room=%d toggles=%d | large: grid=%d room=%d toggles=%d | queue=%d timeoutMs=%d",
                cfg.smallGrid, cfg.smallRoom, cfg.smallToggles, cfg.largeGrid, cfg.largeRoom, cfg.largeToggles,
                cfg.queueCapacity, cfg.timeoutMs));
        out.println("note: in-process host only; excludes server/event/world/chunk/network cost");
        out.println();
        if (cfg.warmup) {
            long t0 = System.nanoTime();
            warmup(cfg);
            out.println(String.format(Locale.ROOT, "warmup: %.1f ms (not recorded)", (System.nanoTime() - t0) / 1e6));
        }
        try {
            runScope(out, "small", cfg.smallGrid, cfg.smallRoom, cfg.smallToggles, true, cfg);
            if (cfg.large) {
                runScope(out, "large", cfg.largeGrid, cfg.largeRoom, cfg.largeToggles, cfg.stepLarge, cfg);
            }
        } finally {
            printTable(out);
        }
        String csv = toCsv();
        Path target = cfg.outCsv != null ? cfg.outCsv : Path.of("starbeam-standalone-bench.csv");
        if (target.getParent() != null) {
            Files.createDirectories(target.getParent());
        }
        Files.writeString(target, csv, StandardCharsets.UTF_8);
        out.println();
        out.println("CSV: " + target.toAbsolutePath());
        return true;
    }

    private static void warmup(Config cfg) {
        VirtualWorld w = VirtualWorld.cube("warmup", 32);
        try (StandaloneService svc = StandaloneService.singleRegion(w, cfg.queueCapacity, cfg.timeoutMs, 250)) {
            svc.buildRoom(16, 16, 16, 5);
            for (int i = 0; i < 10; i++) {
                svc.eventEdit(16, 16, 18, false);
                svc.bridge().drain(5000);
                svc.eventEdit(16, 16, 18, true);
                svc.bridge().drain(5000);
            }
            svc.setBlock(16, 16, 18, false);
            svc.setBlock(16, 16, 18, true);
            svc.queryAt(16, 16, 16);
            svc.region("r0").verify();
        }
    }

    private static void runScope(PrintStream out, String scope, int grid, int roomSide, int toggles,
                                 boolean stepwise, Config cfg) throws IOException {
        int cx = grid / 2, cy = grid / 2, cz = grid / 2;
        VirtualWorld world = VirtualWorld.cube("bench-" + scope, grid);
        long t0 = System.nanoTime();
        StandaloneService svc = StandaloneService.singleRegion(world, cfg.queueCapacity, cfg.timeoutMs, 250);
        long bootNs = System.nanoTime() - t0;
        HeadlessBridge bridge = svc.bridge();
        StandaloneRegion region = svc.region("r0");
        Path tmpDir = Files.createTempDirectory("starbeam-standalone-bench-" + scope);
        try {
            out.println("== scope " + scope + ": world " + grid + "^3, room side " + roomSide
                    + " at (" + cx + "," + cy + "," + cz + "), toggles " + toggles + " ==");
            ROWS.add(new Row(scope, "baseline", 0, bootNs, 0, 0, 0, 0, 0, 0, 0,
                    "grid=" + grid + " room=" + roomSide + " worldCells=" + world.totalCells()
                            + " regions=1 queue=" + cfg.queueCapacity + " boot=scan+engineIndex+runtimeStart"));

            // ---- batch build / destroy -------------------------------------------------------
            long b0 = System.nanoTime();
            StandaloneService.DirectReport build = svc.buildRoom(cx, cy, cz, roomSide);
            long buildNs = System.nanoTime() - b0;
            int roomA = (roomSide - 2) * (roomSide - 2) * (roomSide - 2);
            SealQueryResult q = svc.queryAt(cx, cy, cz);
            boolean sealed = q instanceof SealQueryResult.Current c && "SEALED".equals(c.verdict());
            StandaloneRegion.VerifyResult vr = region.verify();
            ROWS.add(new Row(scope, "build_batch", 1, buildNs, 0, 0, 0, 0, build.engineNanos / 1e6,
                    build.batches, build.toggles, "toggles=" + build.toggles + " changedBlocks=" + build.changedBlocks
                    + " A=" + region.engine().aCount() + " groups=" + region.engine().activeGroups()
                    + " sealed=" + (sealed ? 1 : 0) + " verify=" + (vr.ok() ? 1 : 0)));

            long d0 = System.nanoTime();
            StandaloneService.DirectReport destroy = svc.destroyRoom(cx, cy, cz, roomSide);
            long destroyNs = System.nanoTime() - d0;
            ROWS.add(new Row(scope, "destroy_batch", 1, destroyNs, 0, 0, 0, 0, destroy.engineNanos / 1e6,
                    destroy.batches, destroy.toggles, "toggles=" + destroy.toggles
                    + " A=" + region.engine().aCount() + " groups=" + region.engine().activeGroups()
                    + " sealed=" + (sealedNow(svc, cx, cy, cz) ? 1 : 0)));

            // ---- stepwise per-block build / destroy ------------------------------------------
            if (stepwise) {
                long s0 = System.nanoTime();
                Timing sb = svc.stepBuildRoom(cx, cy, cz, roomSide);
                long sbNs = System.nanoTime() - s0;
                ROWS.add(new Row(scope, "build_step", sb.ops(), sbNs, sb.p50Ms(), sb.p95Ms(), sb.p99Ms(),
                        sb.maxMs(), sb.engineMs(), sb.batches, sb.toggles,
                        "one direct batch per block; A=" + region.engine().aCount() + " groups="
                                + region.engine().activeGroups() + " sealed=" + (sealedNow(svc, cx, cy, cz) ? 1 : 0)));
                long s1 = System.nanoTime();
                Timing sd = svc.stepDestroyRoom(cx, cy, cz, roomSide);
                long sdNs = System.nanoTime() - s1;
                ROWS.add(new Row(scope, "destroy_step", sd.ops(), sdNs, sd.p50Ms(), sd.p95Ms(), sd.p99Ms(),
                        sd.maxMs(), sd.engineMs(), sd.batches, sd.toggles,
                        "one direct batch per block; A=" + region.engine().aCount() + " groups="
                                + region.engine().activeGroups() + " sealed=" + (sealedNow(svc, cx, cy, cz) ? 1 : 0)));
            }

            // rebuild for toggle phases (not recorded)
            svc.buildRoom(cx, cy, cz, roomSide);
            if (!sealedNow(svc, cx, cy, cz) || region.engine().aCount() != roomA) {
                throw new IllegalStateException("room rebuild failed before toggles: A=" + region.engine().aCount());
            }
            List<int[]> wallCells = new ArrayList<>();
            for (BlockEdit e : StandaloneService.roomEdits(cx, cy, cz, roomSide)) {
                if (e.barrier() && world.isBarrier(e.x(), e.y(), e.z())) {
                    wallCells.add(new int[]{e.x(), e.y(), e.z()});
                }
            }

            // ---- direct toggles (no bridge; one direct batch per break/place) -----------------
            int nDirect = Math.max(1, toggles);
            long[] directSamples = new long[2 * nDirect];
            long directTotal = 0;
            long directEngine = 0;
            int directBatches = 0;
            int directToggles = 0;
            for (int i = 0; i < nDirect; i++) {
                int[] cell = wallCells.get(i % wallCells.size());
                long a0 = System.nanoTime();
                StandaloneService.DirectReport rb = svc.setBlock(cell[0], cell[1], cell[2], false);
                long a1 = System.nanoTime();
                directSamples[2 * i] = a1 - a0;
                directTotal += a1 - a0;
                directBatches += rb.batches;
                directToggles += rb.toggles;
                directEngine += rb.engineNanos;
                long b1 = System.nanoTime();
                StandaloneService.DirectReport rp = svc.setBlock(cell[0], cell[1], cell[2], true);
                long b2 = System.nanoTime();
                directSamples[2 * i + 1] = b2 - b1;
                directTotal += b2 - b1;
                directBatches += rp.batches;
                directToggles += rp.toggles;
                directEngine += rp.engineNanos;
            }
            ROWS.add(new Row(scope, "direct_toggle", 2 * nDirect, directTotal,
                    Timing.percentileMs(directSamples, 0.50), Timing.percentileMs(directSamples, 0.95),
                    Timing.percentileMs(directSamples, 0.99), Timing.percentileMs(directSamples, 1.0),
                    directEngine / 1e6, directBatches, directToggles,
                    "direct setBlock break+place per wall cell (await applied); sealed="
                            + (sealedNow(svc, cx, cy, cz) ? 1 : 0) + " A=" + region.engine().aCount()));

            // ---- bridge baseline: one event -> next-tick flush -> drain, per break/place -------
            int nBridge = Math.max(1, toggles);
            long[] bridgeSamples = new long[2 * nBridge];
            long bridgeTotal = 0;
            long bridgeEngine = 0;
            int bridgeBatchesBefore = (int) region.syncBatchesSnapshot();
            for (int i = 0; i < nBridge; i++) {
                int[] cell = wallCells.get(i % wallCells.size());
                long a0 = System.nanoTime();
                svc.eventEdit(cell[0], cell[1], cell[2], false);
                int d = bridge.drain(cfg.timeoutMs);
                if (d < 0) {
                    throw new IllegalStateException("bridge baseline drain timed out (break) at " + i);
                }
                long a1 = System.nanoTime();
                bridgeSamples[2 * i] = a1 - a0;
                bridgeTotal += a1 - a0;
                bridgeEngine += region.runtime().lastApplyNanos();
                long b1 = System.nanoTime();
                svc.eventEdit(cell[0], cell[1], cell[2], true);
                int d2 = bridge.drain(cfg.timeoutMs);
                if (d2 < 0) {
                    throw new IllegalStateException("bridge baseline drain timed out (place) at " + i);
                }
                long b2 = System.nanoTime();
                bridgeSamples[2 * i + 1] = b2 - b1;
                bridgeTotal += b2 - b1;
                bridgeEngine += region.runtime().lastApplyNanos();
            }
            int bridgeBatches = (int) (region.syncBatchesSnapshot() - bridgeBatchesBefore);
            ROWS.add(new Row(scope, "bridge_toggle_baseline", 2 * nBridge, bridgeTotal,
                    Timing.percentileMs(bridgeSamples, 0.50), Timing.percentileMs(bridgeSamples, 0.95),
                    Timing.percentileMs(bridgeSamples, 0.99), Timing.percentileMs(bridgeSamples, 1.0),
                    bridgeEngine / 1e6, bridgeBatches, 2 * nBridge,
                    "event break/place + tick flush + drain each; no backlog; sealed="
                            + (sealedNow(svc, cx, cy, cz) ? 1 : 0) + " A=" + region.engine().aCount()
                            + " engineMs=sum(lastApplyNanos)"));

            // ---- bridge coalesced: worker held during the whole burst, events merge ------------
            region.pauseWorker();
            long coalescedBefore = bridge.coalescedSubmits();
            long deferredBefore = bridge.deferredTicks();
            long enqueuedBefore = bridge.enqueuedKeys();
            int syncBatchesBefore = (int) region.syncBatchesSnapshot();
            long c0 = System.nanoTime();
            int[] first = wallCells.get(0);
            svc.eventEdit(first[0], first[1], first[2], false);
            bridge.tick(); // region was quiescent: priming break is accepted and queued behind paused worker
            int events = 1;
            for (int i = 0; i < nBridge; i++) {
                int[] cell = wallCells.get(i % wallCells.size());
                svc.eventEdit(cell[0], cell[1], cell[2], false);
                svc.eventEdit(cell[0], cell[1], cell[2], true);
                events += 2;
            }
            bridge.tick(); // non-quiescent: every pending position must be deferred, nothing diffed
            int pendingAfterBurst = bridge.pendingSize();
            int peakPending = bridge.peakPending();
            region.resumeWorker();
            bridge.wake();
            int drainTicks = bridge.drain(cfg.timeoutMs);
            long c1 = System.nanoTime();
            if (drainTicks < 0) {
                throw new IllegalStateException("coalesced drain timed out");
            }
            int coalescedBatches = (int) (region.syncBatchesSnapshot() - syncBatchesBefore);
            ROWS.add(new Row(scope, "bridge_toggle_coalesced", events, c1 - c0, 0, 0, 0, 0, 0,
                    coalescedBatches, 2 * nBridge,
                    "worker paused during burst; events=" + events + " distinctPending=" + pendingAfterBurst
                            + " peakPending=" + peakPending + " enqueuedDelta=" + (bridge.enqueuedKeys() - enqueuedBefore)
                            + " duplicates=" + bridge.duplicateEnqueues() + " deferredTicksDelta="
                            + (bridge.deferredTicks() - deferredBefore) + " coalescedSubmitsDelta="
                            + (bridge.coalescedSubmits() - coalescedBefore) + " drainTicks=" + drainTicks
                            + " batches=" + coalescedBatches + " sealed=" + (sealedNow(svc, cx, cy, cz) ? 1 : 0)
                            + " A=" + region.engine().aCount() + " pending=" + bridge.pendingSize()));
            if (!sealedNow(svc, cx, cy, cz) || region.engine().aCount() != roomA || !bridge.isEmpty()) {
                throw new IllegalStateException("coalesced phase did not converge: sealed="
                        + sealedNow(svc, cx, cy, cz) + " A=" + region.engine().aCount() + " pending="
                        + bridge.pendingSize());
            }

            // ---- point queries (freshness-gated path) ------------------------------------------
            int nq = Math.max(1, cfg.queryOps);
            long[] qs = new long[nq];
            long qt = 0;
            for (int i = 0; i < nq; i++) {
                long q0 = System.nanoTime();
                SealQueryResult r = svc.queryAt(cx, cy, cz);
                long q1 = System.nanoTime();
                qs[i] = q1 - q0;
                qt += q1 - q0;
                if (!(r instanceof SealQueryResult.Current c) || !"SEALED".equals(c.verdict())) {
                    throw new IllegalStateException("query " + i + " was not Current SEALED");
                }
            }
            ROWS.add(new Row(scope, "query", nq, qt, Timing.percentileMs(qs, 0.50),
                    Timing.percentileMs(qs, 0.95), Timing.percentileMs(qs, 0.99), Timing.percentileMs(qs, 1.0),
                    0, 0, 0, "tryCurrent(local) at room centre -> Current SEALED"));

            // ---- verify / oracle partition -----------------------------------------------------
            long v0 = System.nanoTime();
            StandaloneRegion.VerifyResult vr2 = region.verify();
            long vNs = System.nanoTime() - v0;
            ROWS.add(new Row(scope, "verify", 1, vNs, 0, 0, 0, 0, 0, 0, 0,
                    "engine.verify()+oraclePartition; ok=" + (vr2.ok() ? 1 : 0) + " A=" + region.engine().aCount()
                            + " groups=" + region.engine().activeGroups()));

            // ---- archive save / load round trip ------------------------------------------------
            Path groupsFile = tmpDir.resolve("groups.tsv");
            Path sbmFile = tmpDir.resolve("world.sbm");
            long g0 = System.nanoTime();
            region.saveGroupArchive(groupsFile);
            long g1 = System.nanoTime();
            region.saveSbm(sbmFile);
            long g2 = System.nanoTime();
            ROWS.add(new Row(scope, "archive_save", 2, g2 - g0, 0, 0, 0, 0, 0, 0, 0,
                    "groupsMs=" + String.format(Locale.ROOT, "%.2f", (g1 - g0) / 1e6) + " sbmMs="
                            + String.format(Locale.ROOT, "%.2f", (g2 - g1) / 1e6) + " groupsBytes="
                            + Files.size(groupsFile) + " sbmBytes=" + Files.size(sbmFile)));
            long l0 = System.nanoTime();
            region.loadSbm(sbmFile);
            long l1 = System.nanoTime();
            region.loadGroupArchive(groupsFile);
            long l2 = System.nanoTime();
            boolean loadedSealed = sealedNow(svc, cx, cy, cz);
            boolean loadedVerify = region.verify().ok();
            ROWS.add(new Row(scope, "archive_load", 2, l2 - l0, 0, 0, 0, 0, 0, 0, 0,
                    "sbmMs=" + String.format(Locale.ROOT, "%.2f", (l1 - l0) / 1e6) + " groupsMs="
                            + String.format(Locale.ROOT, "%.2f", (l2 - l1) / 1e6) + " sealed="
                            + (loadedSealed ? 1 : 0) + " verify=" + (loadedVerify ? 1 : 0) + " A="
                            + region.engine().aCount() + " groups=" + region.engine().activeGroups()));
            if (!loadedSealed || !loadedVerify) {
                throw new IllegalStateException("archive round trip did not restore sealed room");
            }
            out.println("   (scope " + scope + " done: " + scopeRows(scope).size() + " rows)");
        } finally {
            try {
                svc.close();
            } catch (Throwable ignored) {
            }
            try (Stream<Path> walk = Files.walk(tmpDir)) {
                walk.sorted(Comparator.reverseOrder()).forEach(p -> {
                    try {
                        Files.deleteIfExists(p);
                    } catch (IOException ignored) {
                    }
                });
            } catch (IOException ignored) {
            }
        }
    }

    private static boolean sealedNow(StandaloneService svc, int x, int y, int z) {
        SealQueryResult q = svc.queryAt(x, y, z);
        return q instanceof SealQueryResult.Current c && "SEALED".equals(c.verdict());
    }

    private static List<Row> scopeRows(String scope) {
        List<Row> out = new ArrayList<>();
        for (Row r : ROWS) {
            if (r.scope().equals(scope)) {
                out.add(r);
            }
        }
        return out;
    }

    private static void printTable(PrintStream out) {
        out.println();
        out.println(String.format(Locale.ROOT, "%-6s %-24s %6s %11s %11s %9s %9s %9s %9s %9s %6s %6s  %s",
                "scope", "phase", "ops", "total_ms", "ops/s", "p50_ms", "p95_ms", "p99_ms", "max_ms",
                "engine_ms", "batch", "toggles", "note"));
        for (Row r : ROWS) {
            double totalMs = r.totalNanos() / 1e6;
            double opsPerSec = r.ops() > 0 && r.totalNanos() > 0 ? r.ops() * 1e9 / r.totalNanos() : 0.0;
            out.println(String.format(Locale.ROOT,
                    "%-6s %-24s %6d %11.2f %11.0f %9.3f %9.3f %9.3f %9.3f %9.3f %6d %6d  %s",
                    r.scope(), r.phase(), r.ops(), totalMs, opsPerSec, r.p50Ms(), r.p95Ms(), r.p99Ms(),
                    r.maxMs(), r.engineMs(), r.batches(), r.toggles(), r.note()));
        }
    }

    private static String toCsv() {
        StringBuilder sb = new StringBuilder();
        sb.append("scope,phase,ops,total_ms,ops_per_s,p50_ms,p95_ms,p99_ms,max_ms,engine_ms,batches,toggles,note\n");
        for (Row r : ROWS) {
            double totalMs = r.totalNanos() / 1e6;
            double opsPerSec = r.ops() > 0 && r.totalNanos() > 0 ? r.ops() * 1e9 / r.totalNanos() : 0.0;
            sb.append(r.scope()).append(',').append(r.phase()).append(',').append(r.ops()).append(',')
                    .append(fmt(totalMs)).append(',').append(fmt(opsPerSec)).append(',')
                    .append(fmt(r.p50Ms())).append(',').append(fmt(r.p95Ms())).append(',')
                    .append(fmt(r.p99Ms())).append(',').append(fmt(r.maxMs())).append(',')
                    .append(fmt(r.engineMs())).append(',').append(r.batches()).append(',')
                    .append(r.toggles()).append(',').append(csv(r.note())).append('\n');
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
