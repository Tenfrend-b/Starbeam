package dev.starbeam.standalone;

import dev.starbeam.engine.BinaryStarMap;
import dev.starbeam.engine.SealEngine;
import dev.starbeam.engine.runtime.SealQueryResult;

import java.io.IOException;
import java.io.PrintStream;
import java.lang.management.ManagementFactory;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.OffsetDateTime;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Random;
import java.util.Set;
import java.util.function.Supplier;
import java.util.stream.Collectors;

/**
 * Repeatable cold-load benchmark for the standalone lifecycle:
 * saveFastSnapshot (non-destructive) -&gt; pure unload (close/release) -&gt; loadFastSnapshot
 * (read+CRC+install, world sync, no rebuildIndexFromMap), then sample queries + one edit + resave.
 *
 * <p>Covered domains/shapes: 16^3, 32^3, 48^3, 64^3, 128^3, shell200 (208^3), 256^3, 512^3,
 * R512 open-world torus (1024^3) and R512^3 triple torus (1024^3, barrier-default solid rock;
 * needs about 5 GiB heap). Baseline/world construction is measured separately and is NOT part of
 * the cold-load time; only {@link StandaloneRegion#loadFastSnapshot(Path)} (metadata validation,
 * CRC + full read/install, runtime start, world sync, old-runtime close) is.</p>
 *
 * <p>Run from the repository root (shaded jar built with {@code mvn -pl starbeam-standalone -am
 * -DskipTests package}):</p>
 * <pre>
 * java -Xmx5g -cp starbeam-standalone/target/Starbeam-1.1-standalone.jar \
 *      dev.starbeam.standalone.ColdLoadBench \
 *      --cases all --samples 64 \
 *      --snap-dir starbeam-standalone/target/cold-load-snaps \
 *      --out benchmark-suite/results/v1.1/load-fast/cold-load-bench.csv \
 *      --md benchmark-suite/results/v1.1/load-fast/cold-load-bench.md
 * </pre>
 */
public final class ColdLoadBench {
    private static final int QUEUE_CAPACITY = 64;
    private static final long OP_TIMEOUT_MS = 120_000L;
    private static final long LIMIT_NANOS = 3_000_000_000L;
    private static final int SMALL_A_FOR_VERIFY = 300_000;

    private static final String[] COLUMNS = {
            "case", "world", "shape", "domain", "world_build_ms", "baseline_build_ms", "baseline_total_ms",
            "a_baseline", "groups_baseline",
            "save_ms", "save_bytes", "save_mb", "save_revision", "save_epoch", "save_blocks",
            "unload_ms", "gc_ms",
            "load_ms", "load_meta_ms", "load_engine_ms", "load_runtime_ms", "load_worldsync_ms",
            "load_closeold_ms", "load_under_3s", "a_loaded", "groups_loaded", "load_revision", "load_epoch",
            "snapshot_epoch",
            "resave_ms", "resave_bytes", "resave_a",
            "sample_checks", "sample_ok", "edit_ms", "edit_toggles", "a_after_edit", "groups_after_edit",
            "verify_ok", "verify_ms", "heap_before_load_mb", "heap_after_load_mb", "max_heap_mb",
            "passed", "error"
    };

    private record Config(List<String> cases, Path snapDir, Path outCsv, Path outMd, int samples,
                          boolean keepSnapshots, boolean gc) {
    }

    /** One benchmark world. {@code roomSide > 0} means a passable-default world with a room shell. */
    private record CaseDef(String name, String world, String shape, int side, int roomSide, int center,
                           long expectedA, int expectedGroups, Supplier<VirtualWorld> worldBuilder) {
    }

    /** One baseline cell probe: expected classification/group/query answer captured before saving. */
    private record Probe(int x, int y, int z, boolean barrier, boolean a, int group, long groupSize,
                         boolean open, String verdict) {
    }

    public static void main(String[] args) throws Exception {
        Config cfg = parseArgs(args);
        List<CaseDef> all = cases();
        List<CaseDef> selected;
        if (cfg.cases.size() == 1 && cfg.cases.get(0).equalsIgnoreCase("all")) {
            selected = all;
        } else {
            Map<String, CaseDef> byName = all.stream().collect(Collectors.toMap(CaseDef::name, c -> c));
            selected = new ArrayList<>();
            for (String name : cfg.cases) {
                CaseDef d = byName.get(name);
                if (d == null) {
                    throw new IllegalArgumentException("unknown case '" + name + "' (known: " + byName.keySet() + ")");
                }
                selected.add(d);
            }
        }
        PrintStream out = System.out;
        Runtime rt = Runtime.getRuntime();
        long maxHeapMb = rt.maxMemory() / (1024 * 1024);
        String jvmArgs = String.join(" ", ManagementFactory.getRuntimeMXBean().getInputArguments());
        String generated = OffsetDateTime.now().format(DateTimeFormatter.ISO_OFFSET_DATE_TIME);
        out.println("Starbeam 1.1 standalone COLD-LOAD benchmark (save non-destructive / pure unload / fast load)");
        out.println("java=" + System.getProperty("java.version") + " os=" + System.getProperty("os.name")
                + " arch=" + System.getProperty("os.arch") + " cpus=" + rt.availableProcessors()
                + " maxHeapMB=" + maxHeapMb + " jvmArgs=[" + jvmArgs + "]");
        out.println("samplesPerKind=" + cfg.samples + " gc=" + cfg.gc + " keepSnapshots=" + cfg.keepSnapshots
                + " snapDir=" + cfg.snapDir.toAbsolutePath().normalize());
        out.println("generated=" + generated);
        out.println("limit: cold load (loadFastSnapshot wall time) < 3000 ms for every supported size");
        out.println();

        if (cfg.outCsv != null && cfg.outCsv.getParent() != null) {
            Files.createDirectories(cfg.outCsv.getParent());
        }
        if (cfg.snapDir != null) {
            Files.createDirectories(cfg.snapDir);
        }
        List<Map<String, String>> rows = new ArrayList<>();
        int failed = 0;
        for (CaseDef def : selected) {
            Map<String, String> row = new LinkedHashMap<>();
            row.put("case", def.name);
            row.put("world", def.world);
            row.put("shape", def.shape);
            row.put("domain", def.side + "x" + def.side + "x" + def.side);
            row.put("max_heap_mb", Long.toString(maxHeapMb));
            out.println("===== case " + def.name + " | " + def.shape + " | " + def.side + "^3 =====");
            long t0 = System.nanoTime();
            boolean ok = false;
            String error = "";
            try {
                runCase(def, cfg, out, row);
                ok = true;
            } catch (Throwable t) {
                error = t.getClass().getSimpleName() + ": " + t.getMessage();
                out.println("CASE FAILED: " + error);
                t.printStackTrace(out);
            }
            long totalNs = System.nanoTime() - t0;
            row.put("passed", ok ? "1" : "0");
            row.put("error", error);
            rows.add(row);
            if (!ok) {
                failed++;
            }
            out.println(String.format(Locale.ROOT, "===== case %s: %s (phase wall %.1f s) =====",
                    def.name, ok ? "PASS" : "FAIL", totalNs / 1e9));
            out.println();
            if (cfg.outCsv != null) {
                writeCsv(cfg.outCsv, rows);
            }
        }
        if (cfg.outCsv != null) {
            writeCsv(cfg.outCsv, rows);
            out.println("CSV: " + cfg.outCsv.toAbsolutePath());
        }
        if (cfg.outMd != null) {
            writeMd(cfg.outMd, rows, generated, maxHeapMb, jvmArgs, cfg);
            out.println("MD: " + cfg.outMd.toAbsolutePath());
        }
        out.println();
        out.println(String.format(Locale.ROOT, "COLD-LOAD BENCH %s: cases=%d failed=%d", failed == 0 ? "OK" : "FAIL",
                rows.size(), failed));
        if (failed != 0) {
            System.exit(1);
        }
    }

    private static Config parseArgs(String[] args) {
        List<String> cases = new ArrayList<>(List.of("all"));
        Path snapDir = Path.of("target", "cold-load-snaps");
        Path outCsv = null;
        Path outMd = null;
        int samples = 64;
        boolean keep = false;
        boolean gc = true;
        for (int i = 0; i < args.length; i++) {
            String a = args[i];
            switch (a) {
                case "--cases" -> {
                    if (++i >= args.length) {
                        throw new IllegalArgumentException("--cases needs a comma-separated list or 'all'");
                    }
                    cases = new ArrayList<>();
                    for (String s : args[i].split(",")) {
                        if (!s.isBlank()) {
                            cases.add(s.trim());
                        }
                    }
                }
                case "--snap-dir" -> snapDir = Path.of(need(args, ++i, a));
                case "--out" -> outCsv = Path.of(need(args, ++i, a));
                case "--md" -> outMd = Path.of(need(args, ++i, a));
                case "--samples" -> samples = Integer.parseInt(need(args, ++i, a));
                case "--keep-snapshots" -> keep = true;
                case "--no-gc" -> gc = false;
                default -> throw new IllegalArgumentException("unknown argument " + a);
            }
        }
        if (samples < 1) {
            throw new IllegalArgumentException("--samples must be >= 1");
        }
        return new Config(cases, snapDir, outCsv, outMd, samples, keep, gc);
    }

    private static String need(String[] args, int i, String arg) {
        if (i >= args.length) {
            throw new IllegalArgumentException(arg + " needs a value");
        }
        return args[i];
    }

    // ------------------------------------------------------------------
    // case catalogue
    // ------------------------------------------------------------------

    private static List<CaseDef> cases() {
        List<CaseDef> out = new ArrayList<>();
        out.add(roomCase("16cube", 16, 5));
        out.add(roomCase("32cube", 32, 9));
        out.add(roomCase("48cube", 48, 15));
        out.add(roomCase("64cube", 64, 31));
        out.add(roomCase("128cube", 128, 63));
        out.add(roomCase("shell200", 208, 200));
        out.add(roomCase("256cube", 256, 127));
        out.add(roomCase("512cube", 512, 255));
        out.add(new CaseDef("r512-open", "cold-r512-open", "R512 torus open-world thin shell (1024^3)",
                1024, 0, 0, -1L, 1, ColdLoadBench::r512OpenWorld));
        out.add(new CaseDef("r512-cube", "cold-r512-cube", "R512^3 triple torus barrier-default solid rock (1024^3)",
                1024, 0, 0, 28_016_376L, 1, ColdLoadBench::r512CubeWorld));
        return out;
    }

    private static CaseDef roomCase(String name, int side, int roomSide) {
        int center = side / 2;
        long expectedA = (long) (roomSide - 2) * (roomSide - 2) * (roomSide - 2);
        return new CaseDef(name, "cold-" + name, "room shell " + roomSide + "^3 in " + side + "^3",
                side, roomSide, center, expectedA, 1, () -> roomWorld(name, side, center, roomSide));
    }

    /**
     * Passable-default world with a 1-cell-thick hollow box shell of outer side {@code roomSide}
     * around its centre. The shell spans exactly {@code roomSide} cells per axis (so for an even
     * side such as shell200 it is not symmetric around the integer centre) and the passable interior
     * is {@code (roomSide-2)^3} = the engine A count of a sealed room.
     */
    private static VirtualWorld roomWorld(String name, int side, int center, int roomSide) {
        VirtualWorld w = VirtualWorld.cube("cold-" + name, side);
        int lo = center - roomSide / 2;
        int hi = lo + roomSide - 1;
        for (int x = lo; x <= hi; x++) {
            int lx = x - lo;
            for (int y = lo; y <= hi; y++) {
                int ly = y - lo;
                for (int z = lo; z <= hi; z++) {
                    int lz = z - lo;
                    if (lx == 0 || lx == roomSide - 1 || ly == 0 || ly == roomSide - 1
                            || lz == 0 || lz == roomSide - 1) {
                        w.setBarrier(x, y, z, true);
                    }
                }
            }
        }
        return w;
    }

    private static VirtualWorld r512OpenWorld() {
        VirtualWorld w = VirtualWorld.cube("cold-r512-open", R512Torus.DOMAIN);
        R512Torus.forEachShell((x, y, z) -> w.setBarrier(x, y, z, true));
        return w;
    }

    private static VirtualWorld r512CubeWorld() {
        VirtualWorld w = VirtualWorld.barrierCube("cold-r512-cube", R512TripleTorus.DOMAIN);
        R512TripleTorus.forEachA((x, y, z) -> w.setBarrier(x, y, z, false));
        return w;
    }

    // ------------------------------------------------------------------
    // one case
    // ------------------------------------------------------------------

    private static void runCase(CaseDef def, Config cfg, PrintStream out, Map<String, String> row) throws Exception {
        Path snap = cfg.snapDir.toAbsolutePath().normalize().resolve(def.name + ".sbsnap");
        Files.createDirectories(snap.getParent());
        Files.deleteIfExists(snap);
        StandaloneService svc = null;
        try {
            long w0 = System.nanoTime();
            VirtualWorld world = def.worldBuilder.get();
            long worldNs = System.nanoTime() - w0;
            row.put("world_build_ms", ms(worldNs));

            long b0 = System.nanoTime();
            svc = StandaloneService.singleRegion(world, QUEUE_CAPACITY, OP_TIMEOUT_MS, 0L);
            long baselineNs = System.nanoTime() - b0;
            row.put("baseline_build_ms", ms(baselineNs));
            row.put("baseline_total_ms", ms(worldNs + baselineNs));
            StandaloneRegion r = svc.region("r0");
            if (!r.loaded() || !r.quiescent()) {
                throw new IllegalStateException("baseline is not loaded/quiescent");
            }
            long baseA = r.engine().aCount();
            int baseGroups = r.engine().activeGroups();
            long baseBlocks = -1;
            if (def.expectedA >= 0 && baseA != def.expectedA) {
                throw new IllegalStateException("baseline A=" + baseA + " expected " + def.expectedA);
            }
            if (baseGroups != def.expectedGroups) {
                throw new IllegalStateException("baseline groups=" + baseGroups + " expected " + def.expectedGroups);
            }
            row.put("a_baseline", Long.toString(baseA));
            row.put("groups_baseline", Integer.toString(baseGroups));
            out.println(String.format(Locale.ROOT,
                    "setup (not counted): world=%s build=%.1f ms, baseline build=%.1f ms (singleRegion scan+rebuild+start) | A=%d groups=%d",
                    def.world, worldNs / 1e6, baselineNs / 1e6, baseA, baseGroups));
            out.println("  baseline: " + r.lastBuildBreakdownLine());

            long p0 = System.nanoTime();
            List<Probe> probes = collectProbes(world, r, cfg.samples);
            long probeNs = System.nanoTime() - p0;
            int aProbes = 0;
            for (Probe p : probes) {
                if (p.a) {
                    aProbes++;
                }
            }
            if (aProbes == 0) {
                throw new IllegalStateException("probe collection found no A cells");
            }

            // -------- (b) save: non-destructive, worker frozen by reference-counted pause --------
            SealEngine engBefore = r.engine();
            long revBefore = r.runtime().appliedRevision();
            long epochBefore = r.epoch();
            long save0 = System.nanoTime();
            StandaloneRegion.FastSaveResult saved = r.saveFastSnapshot(snap);
            long saveNs = System.nanoTime() - save0;
            baseBlocks = saved.meta().blockCount;
            boolean saveOk = r.loaded() && r.engine() == engBefore && r.runtime().appliedRevision() == revBefore
                    && r.runtime().acceptedRevision() == revBefore && r.epoch() == epochBefore
                    && r.engine().aCount() == baseA && r.engine().activeGroups() == baseGroups
                    && r.quiescent() && saved.bytes() == Files.size(snap);
            engBefore = null; // drop the baseline engine reference so unload+GC can reclaim it
            if (!saveOk) {
                throw new IllegalStateException("saveFastSnapshot changed live state or reported wrong bytes");
            }
            row.put("save_ms", ms(saveNs));
            row.put("save_bytes", Long.toString(saved.bytes()));
            row.put("save_mb", String.format(Locale.ROOT, "%.3f", saved.bytes() / (1024.0 * 1024.0)));
            row.put("save_revision", Long.toString(saved.meta().revision));
            row.put("save_epoch", Long.toString(saved.meta().epoch));
            row.put("save_blocks", Long.toString(saved.meta().blockCount));
            out.println("  " + saved.summary());
            out.println("  save non-destructive check: same engine, revision=" + revBefore + ", A=" + baseA
                    + ", still loaded+quiescent | probes=" + probes.size() + " (A=" + aProbes + ") in "
                    + ms(probeNs));

            // -------- (c) pure unload: close runtime and release engine/map references --------
            long u0 = System.nanoTime();
            StandaloneRegion.UnloadResult unloaded = r.unload();
            long unloadNs = System.nanoTime() - u0;
            if (r.loaded() || r.runtime() != null || r.engine() != null || r.map() != null) {
                throw new IllegalStateException("unload() did not release runtime/engine/map");
            }
            if (!unloaded.wasLoaded()) {
                throw new IllegalStateException("unload() reported wasLoaded=false");
            }
            row.put("unload_ms", ms(unloadNs));
            out.println("  " + unloaded.summary());
            out.println("  released: loaded=" + r.loaded() + " runtime=" + r.runtime() + " engine=" + r.engine()
                    + " map=" + r.map());

            // -------- release original engine/map, then cold load --------
            long g0 = System.nanoTime();
            if (cfg.gc) {
                System.gc();
                System.runFinalization();
                Thread.sleep(30L);
                System.gc();
                Thread.sleep(30L);
            }
            long gcNs = System.nanoTime() - g0;
            row.put("gc_ms", ms(gcNs));
            long heapBefore = usedHeapMb();
            row.put("heap_before_load_mb", Long.toString(heapBefore));

            // -------- (d) cold load: ONLY loadFastSnapshot is timed here --------
            long l0 = System.nanoTime();
            StandaloneRegion.FastLoadResult loaded = r.loadFastSnapshot(snap);
            long loadNs = System.nanoTime() - l0;
            double loadMs = loaded.ms();
            boolean under3s = loadNs < LIMIT_NANOS;
            row.put("load_ms", String.format(Locale.ROOT, "%.3f", loadMs));
            row.put("load_meta_ms", ms(loaded.metaNanos()));
            row.put("load_engine_ms", ms(loaded.engineNanos()));
            row.put("load_runtime_ms", ms(loaded.runtimeNanos()));
            row.put("load_worldsync_ms", ms(loaded.worldSyncNanos()));
            row.put("load_closeold_ms", ms(loaded.closeOldNanos()));
            row.put("load_under_3s", under3s ? "1" : "0");
            row.put("heap_after_load_mb", Long.toString(usedHeapMb()));
            out.println("  " + loaded.summary());
            out.println(String.format(Locale.ROOT, "  cold load wall=%.3f ms -> %s (<3000 ms)", loadNs / 1e6,
                    under3s ? "UNDER 3s" : "OVER 3s"));
            out.println("  load phases: meta=" + ms(loaded.metaNanos()) + "ms engine(read+CRC+install)="
                    + ms(loaded.engineNanos()) + "ms runtime=" + ms(loaded.runtimeNanos()) + "ms worldSync="
                    + ms(loaded.worldSyncNanos()) + "ms closeOld=" + ms(loaded.closeOldNanos()) + "ms");

            // -------- (e) restored state: A/groups/revision, sampled queries, world sync --------
            if (!r.loaded() || !r.quiescent()) {
                throw new IllegalStateException("after cold load region is not loaded/quiescent");
            }
            if (r.engine().aCount() != baseA || loaded.aCount() != baseA) {
                throw new IllegalStateException("A after load=" + r.engine().aCount() + " expected " + baseA);
            }
            if (r.engine().activeGroups() != baseGroups || loaded.groups() != baseGroups) {
                throw new IllegalStateException("groups after load=" + r.engine().activeGroups() + " expected " + baseGroups);
            }
            if (r.runtime().appliedRevision() != saved.meta().revision
                    || r.runtime().appliedRevision() != loaded.revision()) {
                throw new IllegalStateException("revision after load=" + r.runtime().appliedRevision()
                        + " expected snapshot revision " + saved.meta().revision);
            }
            if (r.epoch() < saved.meta().epoch) {
                throw new IllegalStateException("epoch regressed: " + r.epoch() + " < " + saved.meta().epoch);
            }
            row.put("a_loaded", Long.toString(r.engine().aCount()));
            row.put("groups_loaded", Integer.toString(r.engine().activeGroups()));
            row.put("load_revision", Long.toString(r.runtime().appliedRevision()));
            row.put("load_epoch", Long.toString(r.epoch()));
            row.put("snapshot_epoch", Long.toString(saved.meta().epoch));

            int checks = 0;
            for (Probe p : probes) {
                verifyProbe(svc, r, p);
                checks++;
            }
            row.put("sample_checks", Integer.toString(checks));
            row.put("sample_ok", "1");
            out.println("  restored: A=" + r.engine().aCount() + " groups=" + r.engine().activeGroups()
                    + " revision=" + r.runtime().appliedRevision() + " epoch=" + r.epoch()
                    + " (snapshotEpoch=" + saved.meta().epoch + ") | sampled queries OK: " + checks
                    + " (A=" + aProbes + ")");

            // -------- (e) one edit after load: an A cell -> barrier; A must drop by exactly one --------
            Probe target = null;
            for (Probe p : probes) {
                if (p.a) {
                    target = p;
                    break;
                }
            }
            if (target == null) {
                throw new IllegalStateException("no A probe available as edit target");
            }
            long editLocal = BinaryStarMap.pack(target.x, target.y, target.z);
            long e0 = System.nanoTime();
            StandaloneService.DirectReport edit = svc.applyDirect(
                    List.of(new BlockEdit(target.x, target.y, target.z, true)));
            long editNs = System.nanoTime() - e0;
            if (!edit.accepted() || edit.toggles != 1) {
                String detail = edit.regions.isEmpty() ? "no region result"
                        : "status=" + edit.regions.get(0).status + " cause=" + edit.regions.get(0).cause;
                throw new IllegalStateException("post-load edit rejected or wrong toggles: accepted=" + edit.accepted()
                        + " toggles=" + edit.toggles + " " + detail);
            }
            if (!r.awaitQuiescent(10_000L)) {
                throw new IllegalStateException("post-load edit did not reach quiescence");
            }
            long aAfterEdit = r.engine().aCount();
            int groupsAfterEdit = r.engine().activeGroups();
            if (aAfterEdit != baseA - 1) {
                throw new IllegalStateException("post-load edit A=" + aAfterEdit + " expected " + (baseA - 1));
            }
            if (r.engine().isA(editLocal)) {
                throw new IllegalStateException("post-load edit target is still A");
            }
            SealQueryResult qr = svc.queryAt(target.x, target.y, target.z);
            if (!(qr instanceof SealQueryResult.Current qc) || qc.a() || !qc.barrier()) {
                throw new IllegalStateException("post-load edit query mismatch: " + qr);
            }
            row.put("edit_ms", ms(editNs));
            row.put("edit_toggles", Integer.toString(edit.toggles));
            row.put("a_after_edit", Long.toString(aAfterEdit));
            row.put("groups_after_edit", Integer.toString(groupsAfterEdit));
            out.println(String.format(Locale.ROOT,
                    "  post-load edit: (%d,%d,%d) A->barrier accepted toggles=%d editMs=%.3f | A %d -> %d groups=%d | query a=false barrier=true",
                    target.x, target.y, target.z, edit.toggles, editNs / 1e6, baseA, aAfterEdit, groupsAfterEdit));

            // -------- save again after load+edit (still non-destructive) --------
            long rs0 = System.nanoTime();
            StandaloneRegion.FastSaveResult resaved = r.saveFastSnapshot(snap);
            long resaveNs = System.nanoTime() - rs0;
            if (!r.loaded() || !r.quiescent() || r.engine().aCount() != aAfterEdit
                    || resaved.meta().aCount != aAfterEdit || resaved.bytes() <= 0
                    || resaved.meta().revision != r.runtime().appliedRevision()) {
                throw new IllegalStateException("re-save after load+edit failed its non-destructive check: "
                        + resaved.summary());
            }
            row.put("resave_ms", ms(resaveNs));
            row.put("resave_bytes", Long.toString(resaved.bytes()));
            row.put("resave_a", Long.toString(resaved.meta().aCount));
            out.println("  " + resaved.summary());

            // Stronger self-check for small/medium shapes; large ones stay sample+edit to keep the run bounded.
            if (baseA <= SMALL_A_FOR_VERIFY) {
                long v0 = System.nanoTime();
                StandaloneRegion.VerifyResult v = r.verify();
                long vNs = System.nanoTime() - v0;
                row.put("verify_ok", v.ok() && v.oraclePartitionEqual() ? "1" : "0");
                row.put("verify_ms", ms(vNs));
                if (!v.ok() || !v.oraclePartitionEqual()) {
                    throw new IllegalStateException("verify after load+edit failed: " + v);
                }
                out.println("  verify after load+edit: OK (oracle equal) in " + ms(vNs) + " ms");
            } else {
                row.put("verify_ok", "skipped");
                row.put("verify_ms", "-");
            }
            if (!under3s) {
                throw new IllegalStateException("cold load " + String.format(Locale.ROOT, "%.1f", loadMs)
                        + " ms >= 3000 ms limit");
            }
        } finally {
            if (svc != null) {
                try {
                    svc.close();
                } catch (Throwable ignored) {
                }
            }
            if (!cfg.keepSnapshots) {
                try {
                    Files.deleteIfExists(snap);
                } catch (Throwable ignored) {
                }
                try {
                    Files.deleteIfExists(snap.resolveSibling(snap.getFileName().toString() + ".tmp"));
                } catch (Throwable ignored) {
                }
            }
        }
    }

    // ------------------------------------------------------------------
    // probes: classification, group, query captured from the baseline engine
    // ------------------------------------------------------------------

    private static List<Probe> collectProbes(VirtualWorld world, StandaloneRegion r, int perKind) {
        List<Probe> out = new ArrayList<>();
        Set<Long> seen = new LinkedHashSet<>();
        SealEngine eng = r.engine();
        // Include a representative of every group first (important for split/merge group checks).
        for (int g : eng.groupIds()) {
            long local = eng.firstCellOf(g);
            int[] w = r.worldOf(local);
            addProbe(world, r, w[0], w[1], w[2], seen, out);
        }
        Random rnd = new Random(0xC01D10ADL ^ (world.sizeX() * 0x9E3779B1L) ^ (world.sizeY() * 31L)
                ^ (world.sizeZ() * 0x85EBCA6BL));
        boolean noPassableNonA = world.barrierCount() == world.totalCells() - eng.aCount();
        for (int kind = 0; kind < 3; kind++) {
            if (kind == 2 && noPassableNonA) {
                continue;
            }
            int got = 0;
            long tries = 0;
            long maxTries = 8_000_000L;
            while (got < perKind && tries < maxTries) {
                int x = rnd.nextInt(world.sizeX());
                int y = rnd.nextInt(world.sizeY());
                int z = rnd.nextInt(world.sizeZ());
                tries++;
                long local = BinaryStarMap.pack(x, y, z);
                if (seen.contains(local)) {
                    continue;
                }
                boolean barrier = world.isBarrier(x, y, z);
                boolean a = eng.isA(local);
                boolean match = kind == 0 ? a : (kind == 1 ? barrier : (!a && !barrier));
                if (!match) {
                    continue;
                }
                if (addProbe(world, r, x, y, z, seen, out)) {
                    got++;
                }
            }
        }
        return out;
    }

    private static boolean addProbe(VirtualWorld world, StandaloneRegion r, int x, int y, int z,
                                    Set<Long> seen, List<Probe> out) {
        long local = BinaryStarMap.pack(x, y, z);
        if (!seen.add(local)) {
            return false;
        }
        SealEngine eng = r.engine();
        boolean worldBarrier = world.isBarrier(x, y, z);
        boolean mapBarrier = eng.map().isBarrier(local);
        if (worldBarrier != mapBarrier) {
            throw new IllegalStateException("baseline world/map mismatch at " + x + "," + y + "," + z);
        }
        boolean a = eng.isA(local);
        int g = eng.groupOf(local);
        long gs = g >= 0 ? eng.sizeOf(g) : 0L;
        boolean open = g >= 0 && eng.isOpen(g);
        SealQueryResult q = r.query(x, y, z);
        if (!(q instanceof SealQueryResult.Current c)) {
            throw new IllegalStateException("baseline query not Current at " + x + "," + y + "," + z + ": " + q);
        }
        if (c.a() != a || c.barrier() != worldBarrier || c.groupId() != g || c.groupSize() != gs) {
            throw new IllegalStateException("baseline query/engine disagreement at " + x + "," + y + "," + z);
        }
        out.add(new Probe(x, y, z, worldBarrier, a, g, gs, open, c.verdict()));
        return true;
    }

    private static void verifyProbe(StandaloneService svc, StandaloneRegion r, Probe p) {
        long local = BinaryStarMap.pack(p.x, p.y, p.z);
        if (r.world().isBarrier(p.x, p.y, p.z) != p.barrier) {
            throw new IllegalStateException("world classification mismatch after load at " + p.x + "," + p.y + "," + p.z
                    + " expected barrier=" + p.barrier);
        }
        SealEngine eng = r.engine();
        if (eng.map().isBarrier(local) != p.barrier) {
            throw new IllegalStateException("map classification mismatch after load at " + p.x + "," + p.y + "," + p.z);
        }
        if (eng.isA(local) != p.a) {
            throw new IllegalStateException("isA mismatch after load at " + p.x + "," + p.y + "," + p.z
                    + " expected " + p.a);
        }
        if (eng.groupOf(local) != p.group) {
            throw new IllegalStateException("groupOf mismatch after load at " + p.x + "," + p.y + "," + p.z
                    + " expected " + p.group + " got " + eng.groupOf(local));
        }
        if (p.group >= 0) {
            if (eng.sizeOf(p.group) != p.groupSize) {
                throw new IllegalStateException("group size mismatch after load at " + p.x + "," + p.y + "," + p.z
                        + " expected " + p.groupSize + " got " + eng.sizeOf(p.group));
            }
            if (eng.isOpen(p.group) != p.open) {
                throw new IllegalStateException("group verdict mismatch after load at " + p.x + "," + p.y + "," + p.z
                        + " expected open=" + p.open);
            }
        }
        SealQueryResult q = svc.queryAt(p.x, p.y, p.z);
        if (!(q instanceof SealQueryResult.Current c)) {
            throw new IllegalStateException("query after load not Current at " + p.x + "," + p.y + "," + p.z + ": " + q);
        }
        if (c.a() != p.a || c.barrier() != p.barrier || c.groupId() != p.group || c.groupSize() != p.groupSize
                || !c.verdict().equals(p.verdict)) {
            throw new IllegalStateException("query mismatch after load at " + p.x + "," + p.y + "," + p.z
                    + ": expected a=" + p.a + " barrier=" + p.barrier + " group=" + p.group + " size="
                    + p.groupSize + " verdict=" + p.verdict + " got a=" + c.a() + " barrier=" + c.barrier()
                    + " group=" + c.groupId() + " size=" + c.groupSize() + " verdict=" + c.verdict());
        }
    }

    // ------------------------------------------------------------------
    // report helpers
    // ------------------------------------------------------------------

    private static String ms(long ns) {
        return String.format(Locale.ROOT, "%.3f", ns / 1_000_000.0);
    }

    private static long usedHeapMb() {
        Runtime rt = Runtime.getRuntime();
        return (rt.totalMemory() - rt.freeMemory()) / (1024 * 1024);
    }

    private static String csvCell(String s) {
        if (s == null) {
            return "";
        }
        if (s.indexOf(',') >= 0 || s.indexOf('"') >= 0 || s.indexOf('\n') >= 0 || s.indexOf('\r') >= 0) {
            return "\"" + s.replace("\"", "\"\"") + "\"";
        }
        return s;
    }

    private static void writeCsv(Path path, List<Map<String, String>> rows) throws IOException {
        StringBuilder sb = new StringBuilder();
        sb.append(String.join(",", COLUMNS)).append('\n');
        for (Map<String, String> row : rows) {
            for (int i = 0; i < COLUMNS.length; i++) {
                if (i > 0) {
                    sb.append(',');
                }
                sb.append(csvCell(row.get(COLUMNS[i])));
            }
            sb.append('\n');
        }
        if (path.getParent() != null) {
            Files.createDirectories(path.getParent());
        }
        Files.writeString(path, sb.toString(), StandardCharsets.UTF_8);
    }

    private static void writeMd(Path path, List<Map<String, String>> rows, String generated, long maxHeapMb,
                                String jvmArgs, Config cfg) throws IOException {
        StringBuilder md = new StringBuilder();
        md.append("# Cold-load benchmark (save non-destructive / pure unload / fast load)\n\n");
        md.append("- generated: `").append(generated).append("`\n");
        md.append("- java: `").append(System.getProperty("java.version")).append("` on ")
                .append(System.getProperty("os.name")).append(" (").append(System.getProperty("os.arch"))
                .append("), cpus=").append(Runtime.getRuntime().availableProcessors())
                .append(", maxHeapMB=").append(maxHeapMb).append("\n");
        md.append("- jvmArgs: `").append(jvmArgs).append("`\n");
        md.append("- samples per category: ").append(cfg.samples).append("; GC before load: ").append(cfg.gc)
                .append("\n");
        md.append("- cold-load time = wall time of `StandaloneRegion.loadFastSnapshot` (meta validation + CRC/full read/install + runtime start + world sync + old-runtime close). World/baseline construction is excluded.\n");
        md.append("- save time = wall time of `StandaloneRegion.saveFastSnapshot` while the worker is frozen (non-destructive: same engine/revision/epoch, still loaded+quiescent).\n");
        md.append("- unload time = wall time of pure `StandaloneRegion.unload()` (close runtime, release engine/map; no save, no disk write).\n");
        md.append("- `<3s` compares the cold-load wall time with 3000 ms; **PASS** also requires A/groups/revision match, sampled query checks and one post-load edit.\n\n");
        md.append("| Case | Domain | Shape | A | Groups | Save ms | Save MB | Unload ms | Load ms | meta / engine / worldSync ms | <3s | Samples | Edit | Re-save ms | Result |\n");
        md.append("|---|---|---|---:|---:|---:|---:|---:|---:|---|---:|:---:|:---:|---:|---|\n");
        for (Map<String, String> r : rows) {
            md.append("| ").append(r.getOrDefault("case", "")).append(" | ")
                    .append(r.getOrDefault("domain", "")).append(" | ")
                    .append(r.getOrDefault("shape", "")).append(" | ")
                    .append(r.getOrDefault("a_baseline", "")).append(" | ")
                    .append(r.getOrDefault("groups_baseline", "")).append(" | ")
                    .append(r.getOrDefault("save_ms", "")).append(" | ")
                    .append(r.getOrDefault("save_mb", "")).append(" | ")
                    .append(r.getOrDefault("unload_ms", "")).append(" | ")
                    .append(r.getOrDefault("load_ms", "")).append(" | ")
                    .append(r.getOrDefault("load_meta_ms", "")).append(" / ")
                    .append(r.getOrDefault("load_engine_ms", "")).append(" / ")
                    .append(r.getOrDefault("load_worldsync_ms", "")).append(" | ")
                    .append("1".equals(r.get("load_under_3s")) ? "YES" : "NO").append(" | ")
                    .append(r.getOrDefault("sample_checks", "")).append(" | ")
                    .append("1".equals(r.get("edit_toggles")) ? "OK" : "-").append(" | ")
                    .append(r.getOrDefault("resave_ms", "")).append(" | ")
                    .append("1".equals(r.get("passed")) ? "PASS" : "FAIL").append(" |\n");
        }
        md.append("\n");
        for (Map<String, String> r : rows) {
            if ("0".equals(r.get("passed"))) {
                md.append("- FAIL `").append(r.getOrDefault("case", "")).append("`: ")
                        .append(r.getOrDefault("error", "")).append("\n");
            }
        }
        md.append("\nRaw per-case details (including load phase split, world/baseline build times, heap, and the full column list) are in the CSV next to this file.\n");
        if (path.getParent() != null) {
            Files.createDirectories(path.getParent());
        }
        Files.writeString(path, md.toString(), StandardCharsets.UTF_8);
    }

    private ColdLoadBench() {
    }
}
