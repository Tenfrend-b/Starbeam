package dev.starbeam.standalone;

import dev.starbeam.engine.BinaryStarMap;
import dev.starbeam.engine.FastSnapshot;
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
 *      --cases all --samples 64 --dual \
 *      --snap-dir starbeam-standalone/target/cold-load-snaps \
 *      --out benchmark-suite/results/v1.1/load-fast/cold-load-bench.csv \
 *      --md benchmark-suite/results/v1.1/load-fast/cold-load-bench.md
 * </pre>
 *
 * <p>Without {@code --dual} the bench is the hot-only lifecycle (save .sbsnap, unload, load
 * .sbsnap). With {@code --dual} each case measures: hot-only save, dual save (raw .sbsnap + gzip
 * .sbsnap.gz in one freeze), pure unload, cold load from .sbsnap, then unload + delete the hot
 * file + cold load from .sbsnap.gz; both load paths are validated with the same probes and the gz
 * path gets the post-load edit + resave + small-shape verify.</p>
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
            "mode",
            "dual_save_ms", "dual_raw_ms", "dual_gzip_ms", "dual_raw_bytes", "dual_gz_bytes", "dual_gz_mb",
            "dual_gz_ratio", "dual_gunzip_equal",
            "dual_unload_ms", "dual_gc_ms",
            "gz_load_ms", "gz_load_meta_ms", "gz_load_engine_ms", "gz_load_runtime_ms",
            "gz_load_worldsync_ms", "gz_load_closeold_ms", "gz_load_under_3s", "gz_a_loaded", "gz_groups_loaded",
            "gz_load_revision", "gz_load_epoch", "gz_sample_checks", "gz_sample_ok",
            "passed", "error"
    };

    private record Config(List<String> cases, Path snapDir, Path outCsv, Path outMd, int samples,
                          boolean keepSnapshots, boolean gc, boolean dual) {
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
        out.println("Starbeam 1.1 standalone COLD-LOAD benchmark (save non-destructive / pure unload / fast load)"
                + " mode=" + (cfg.dual ? "dual(.sbsnap + .sbsnap.gz)" : "hot-only(.sbsnap)"));
        out.println("java=" + System.getProperty("java.version") + " os=" + System.getProperty("os.name")
                + " arch=" + System.getProperty("os.arch") + " cpus=" + rt.availableProcessors()
                + " maxHeapMB=" + maxHeapMb + " jvmArgs=[" + jvmArgs + "]");
        out.println("samplesPerKind=" + cfg.samples + " gc=" + cfg.gc + " keepSnapshots=" + cfg.keepSnapshots
                + " snapDir=" + cfg.snapDir.toAbsolutePath().normalize());
        out.println("generated=" + generated);
        out.println("limit: cold load (loadFastSnapshot wall time) < 3000 ms for every supported size"
                + (cfg.dual ? " (both hot .sbsnap and archive .sbsnap.gz)" : ""));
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
            row.put("mode", cfg.dual ? "dual" : "hot-only");
            out.println("===== case " + def.name + " | " + def.shape + " | " + def.side + "^3 =====");
            long t0 = System.nanoTime();
            boolean ok = false;
            String error = "";
            try {
                if (cfg.dual) {
                    runCaseDual(def, cfg, out, row);
                } else {
                    runCase(def, cfg, out, row);
                }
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
        boolean dual = false;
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
                case "--dual" -> dual = true;
                default -> throw new IllegalArgumentException("unknown argument " + a);
            }
        }
        if (samples < 1) {
            throw new IllegalArgumentException("--samples must be >= 1");
        }
        return new Config(cases, snapDir, outCsv, outMd, samples, keep, gc, dual);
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
    // dual-archive case: hot save, dual save (raw+gz), raw load, delete hot, gz load
    // ------------------------------------------------------------------

    private static void runCaseDual(CaseDef def, Config cfg, PrintStream out, Map<String, String> row)
            throws Exception {
        Path raw = cfg.snapDir.toAbsolutePath().normalize().resolve(def.name + ".sbsnap");
        Path archive = raw.resolveSibling(raw.getFileName().toString() + ".gz");
        Path gunzipTmp = raw.resolveSibling(raw.getFileName().toString() + ".gunzip.tmp");
        Files.createDirectories(raw.getParent());
        deleteQuietly(raw);
        deleteQuietly(archive);
        deleteQuietly(gunzipTmp);
        deleteQuietly(raw.resolveSibling(raw.getFileName().toString() + ".dual.tmp"));
        deleteQuietly(archive.resolveSibling(archive.getFileName().toString() + ".dual.tmp"));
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
            if (def.expectedA >= 0 && baseA != def.expectedA) {
                throw new IllegalStateException("baseline A=" + baseA + " expected " + def.expectedA);
            }
            if (baseGroups != def.expectedGroups) {
                throw new IllegalStateException("baseline groups=" + baseGroups + " expected " + def.expectedGroups);
            }
            row.put("a_baseline", Long.toString(baseA));
            row.put("groups_baseline", Integer.toString(baseGroups));
            out.println(String.format(Locale.ROOT,
                    "setup (not counted): world=%s build=%.1f ms, baseline build=%.1f ms | A=%d groups=%d",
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

            // -------- (b1) hot-only save, kept for comparison --------
            SealEngine engBefore = r.engine();
            long revBefore = r.runtime().appliedRevision();
            long epochBefore = r.epoch();
            long save0 = System.nanoTime();
            StandaloneRegion.FastSaveResult hotSaved = r.saveFastSnapshot(raw);
            long saveNs = System.nanoTime() - save0;
            boolean hotOk = r.loaded() && r.engine() == engBefore && r.runtime().appliedRevision() == revBefore
                    && r.runtime().acceptedRevision() == revBefore && r.epoch() == epochBefore
                    && r.engine().aCount() == baseA && r.engine().activeGroups() == baseGroups
                    && r.quiescent() && hotSaved.bytes() == Files.size(raw) && Files.isRegularFile(raw)
                    && !Files.exists(archive);
            engBefore = null;
            if (!hotOk) {
                throw new IllegalStateException("hot save changed live state, missed bytes, or wrote .gz unexpectedly");
            }
            row.put("save_ms", ms(saveNs));
            row.put("save_bytes", Long.toString(hotSaved.bytes()));
            row.put("save_mb", String.format(Locale.ROOT, "%.3f", hotSaved.bytes() / (1024.0 * 1024.0)));
            row.put("save_revision", Long.toString(hotSaved.meta().revision));
            row.put("save_epoch", Long.toString(hotSaved.meta().epoch));
            row.put("save_blocks", Long.toString(hotSaved.meta().blockCount));
            out.println("  " + hotSaved.summary());
            out.println("  hot-only save non-destructive check OK | probes=" + probes.size() + " (A=" + aProbes
                    + ") in " + ms(probeNs) + " ms; no .gz written by hot-only save");

            // -------- (b2) dual save: hot raw .sbsnap + gzip .sbsnap.gz in one pause window --------
            long d0 = System.nanoTime();
            StandaloneRegion.FastDualSaveResult dual = r.saveFastSnapshotDual(raw);
            long dualNs = System.nanoTime() - d0;
            boolean dualOk = r.loaded() && r.runtime().appliedRevision() == revBefore
                    && r.runtime().acceptedRevision() == revBefore && r.epoch() == epochBefore
                    && r.engine().aCount() == baseA && r.engine().activeGroups() == baseGroups
                    && r.quiescent() && Files.size(raw) == dual.rawBytes() && Files.size(archive) == dual.archiveBytes()
                    && dual.archiveTarget().equals(archive) && dual.rawTarget().equals(raw)
                    && dual.rawBytes() == hotSaved.bytes();
            if (!dualOk) {
                throw new IllegalStateException("dual save changed live state, or raw/archive sizes/paths are wrong: "
                        + dual.summary());
            }
            row.put("dual_save_ms", ms(dualNs));
            row.put("dual_raw_ms", ms(dual.rawNanos()));
            row.put("dual_gzip_ms", ms(dual.gzipNanos()));
            row.put("dual_raw_bytes", Long.toString(dual.rawBytes()));
            row.put("dual_gz_bytes", Long.toString(dual.archiveBytes()));
            row.put("dual_gz_mb", String.format(Locale.ROOT, "%.3f", dual.archiveBytes() / (1024.0 * 1024.0)));
            row.put("dual_gz_ratio", String.format(Locale.ROOT, "%.4f", dual.archiveRatio()));
            out.println("  " + dual.summary());
            out.println(String.format(Locale.ROOT,
                    "  dual save non-destructive check: same engine, revision=%d, A=%d, still loaded+quiescent | raw %d B, gz %d B (%.3f of raw), dualMs=%.3f (raw export=%.3f gzip=%.3f commit=%.3f)",
                    revBefore, baseA, dual.rawBytes(), dual.archiveBytes(), dual.archiveRatio(), dualNs / 1e6,
                    dual.rawNanos() / 1e6, dual.gzipNanos() / 1e6, dual.commitNanos() / 1e6));

            // The gz archive is not just loadable: gunzip(gz) is byte-identical to the hot raw file.
            FastSnapshot.gunzipFile(archive, gunzipTmp);
            boolean gunzipEqual = Files.mismatch(raw, gunzipTmp) == -1L;
            deleteQuietly(gunzipTmp);
            row.put("dual_gunzip_equal", gunzipEqual ? "1" : "0");
            if (!gunzipEqual) {
                throw new IllegalStateException("gunzip(.sbsnap.gz) did not reproduce the hot .sbsnap bytes");
            }
            out.println("  dual archive check: gunzip(.sbsnap.gz) == hot .sbsnap byte-for-byte");

            // -------- (c) pure unload before the hot cold load --------
            long u0 = System.nanoTime();
            StandaloneRegion.UnloadResult unloaded = r.unload();
            long unloadNs = System.nanoTime() - u0;
            if (r.loaded() || r.runtime() != null || r.engine() != null || r.map() != null || !unloaded.wasLoaded()) {
                throw new IllegalStateException("unload() did not release runtime/engine/map");
            }
            row.put("unload_ms", ms(unloadNs));
            out.println("  " + unloaded.summary());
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
            row.put("heap_before_load_mb", Long.toString(usedHeapMb()));

            // -------- (d1) cold load from the hot raw .sbsnap --------
            long l0 = System.nanoTime();
            StandaloneRegion.FastLoadResult loadedRaw = r.loadFastSnapshot(raw);
            long rawLoadNs = System.nanoTime() - l0;
            boolean rawUnder3s = rawLoadNs < LIMIT_NANOS;
            row.put("load_ms", String.format(Locale.ROOT, "%.3f", loadedRaw.ms()));
            row.put("load_meta_ms", ms(loadedRaw.metaNanos()));
            row.put("load_engine_ms", ms(loadedRaw.engineNanos()));
            row.put("load_runtime_ms", ms(loadedRaw.runtimeNanos()));
            row.put("load_worldsync_ms", ms(loadedRaw.worldSyncNanos()));
            row.put("load_closeold_ms", ms(loadedRaw.closeOldNanos()));
            row.put("load_under_3s", rawUnder3s ? "1" : "0");
            row.put("heap_after_load_mb", Long.toString(usedHeapMb()));
            out.println("  " + loadedRaw.summary());
            out.println(String.format(Locale.ROOT,
                    "  hot .sbsnap cold load wall=%.3f ms -> %s (<3000 ms) | phases meta=%.3f engine=%.3f runtime=%.3f worldSync=%.3f closeOld=%.3f ms",
                    rawLoadNs / 1e6, rawUnder3s ? "UNDER 3s" : "OVER 3s", loadedRaw.metaNanos() / 1e6,
                    loadedRaw.engineNanos() / 1e6, loadedRaw.runtimeNanos() / 1e6,
                    loadedRaw.worldSyncNanos() / 1e6, loadedRaw.closeOldNanos() / 1e6));
            if (!r.loaded() || !r.quiescent() || r.engine().aCount() != baseA
                    || r.engine().activeGroups() != baseGroups || loadedRaw.aCount() != baseA
                    || loadedRaw.groups() != baseGroups
                    || r.runtime().appliedRevision() != dual.meta().revision
                    || loadedRaw.revision() != dual.meta().revision || r.epoch() < dual.meta().epoch) {
                throw new IllegalStateException("hot load state mismatch: A=" + r.engine().aCount()
                        + " groups=" + r.engine().activeGroups() + " rev=" + r.runtime().appliedRevision()
                        + " expected rev=" + dual.meta().revision);
            }
            row.put("a_loaded", Long.toString(r.engine().aCount()));
            row.put("groups_loaded", Integer.toString(r.engine().activeGroups()));
            row.put("load_revision", Long.toString(r.runtime().appliedRevision()));
            row.put("load_epoch", Long.toString(r.epoch()));
            row.put("snapshot_epoch", Long.toString(dual.meta().epoch));
            int rawChecks = 0;
            for (Probe p : probes) {
                verifyProbe(svc, r, p);
                rawChecks++;
            }
            row.put("sample_checks", Integer.toString(rawChecks));
            row.put("sample_ok", "1");
            out.println("  hot load restored: A=" + r.engine().aCount() + " groups=" + r.engine().activeGroups()
                    + " revision=" + r.runtime().appliedRevision() + " epoch=" + r.epoch()
                    + " | sampled queries OK: " + rawChecks + " (A=" + aProbes + ")");

            // -------- unload, delete the hot file, then (d2) cold load from the .sbsnap.gz archive --------
            long u2 = System.nanoTime();
            StandaloneRegion.UnloadResult unloaded2 = r.unload();
            long unload2Ns = System.nanoTime() - u2;
            if (r.loaded() || r.runtime() != null || r.engine() != null || r.map() != null || !unloaded2.wasLoaded()) {
                throw new IllegalStateException("second unload() did not release runtime/engine/map");
            }
            row.put("dual_unload_ms", ms(unload2Ns));
            row.put("dual_gc_ms", "");
            Files.delete(raw);
            if (Files.exists(raw) || !Files.isRegularFile(archive)) {
                throw new IllegalStateException("hot .sbsnap should be deleted while .sbsnap.gz remains");
            }
            out.println("  " + unloaded2.summary() + " | deleted hot .sbsnap (" + raw.getFileName()
                    + "), loading archive " + archive.getFileName());
            long gg0 = System.nanoTime();
            if (cfg.gc) {
                System.gc();
                System.runFinalization();
                Thread.sleep(30L);
                System.gc();
                Thread.sleep(30L);
            }
            long gzGcNs = System.nanoTime() - gg0;
            row.put("dual_gc_ms", ms(gzGcNs));
            long gl0 = System.nanoTime();
            StandaloneRegion.FastLoadResult loadedGz = r.loadFastSnapshot(archive);
            long gzLoadNs = System.nanoTime() - gl0;
            boolean gzUnder3s = gzLoadNs < LIMIT_NANOS;
            row.put("gz_load_ms", String.format(Locale.ROOT, "%.3f", loadedGz.ms()));
            row.put("gz_load_meta_ms", ms(loadedGz.metaNanos()));
            row.put("gz_load_engine_ms", ms(loadedGz.engineNanos()));
            row.put("gz_load_runtime_ms", ms(loadedGz.runtimeNanos()));
            row.put("gz_load_worldsync_ms", ms(loadedGz.worldSyncNanos()));
            row.put("gz_load_closeold_ms", ms(loadedGz.closeOldNanos()));
            row.put("gz_load_under_3s", gzUnder3s ? "1" : "0");
            out.println("  " + loadedGz.summary());
            out.println(String.format(Locale.ROOT,
                    "  .sbsnap.gz cold load wall=%.3f ms -> %s (<3000 ms) | phases meta=%.3f engine=%.3f runtime=%.3f worldSync=%.3f closeOld=%.3f ms",
                    gzLoadNs / 1e6, gzUnder3s ? "UNDER 3s" : "OVER 3s", loadedGz.metaNanos() / 1e6,
                    loadedGz.engineNanos() / 1e6, loadedGz.runtimeNanos() / 1e6,
                    loadedGz.worldSyncNanos() / 1e6, loadedGz.closeOldNanos() / 1e6));
            if (!r.loaded() || !r.quiescent() || r.engine().aCount() != baseA
                    || r.engine().activeGroups() != baseGroups || loadedGz.aCount() != baseA
                    || loadedGz.groups() != baseGroups
                    || r.runtime().appliedRevision() != dual.meta().revision
                    || loadedGz.revision() != dual.meta().revision || r.epoch() < dual.meta().epoch
                    || !loadedGz.source().equals(archive)) {
                throw new IllegalStateException("gz load state mismatch: A=" + r.engine().aCount()
                        + " groups=" + r.engine().activeGroups() + " rev=" + r.runtime().appliedRevision()
                        + " expected rev=" + dual.meta().revision + " source=" + loadedGz.source());
            }
            row.put("gz_a_loaded", Long.toString(r.engine().aCount()));
            row.put("gz_groups_loaded", Integer.toString(r.engine().activeGroups()));
            row.put("gz_load_revision", Long.toString(r.runtime().appliedRevision()));
            row.put("gz_load_epoch", Long.toString(r.epoch()));
            int gzChecks = 0;
            for (Probe p : probes) {
                verifyProbe(svc, r, p);
                gzChecks++;
            }
            row.put("gz_sample_checks", Integer.toString(gzChecks));
            row.put("gz_sample_ok", "1");
            out.println("  gz load restored: A=" + r.engine().aCount() + " groups=" + r.engine().activeGroups()
                    + " revision=" + r.runtime().appliedRevision() + " epoch=" + r.epoch()
                    + " | sampled queries OK: " + gzChecks + " (A=" + aProbes + ")");

            // -------- (e) one edit after the gz cold load, then save again (hot) and small-shape verify --------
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
            if (aAfterEdit != baseA - 1 || r.engine().isA(editLocal)) {
                throw new IllegalStateException("post-load edit A=" + aAfterEdit + " expected " + (baseA - 1)
                        + " targetStillA=" + r.engine().isA(editLocal));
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
                    "  post-gz-load edit: (%d,%d,%d) A->barrier accepted toggles=%d editMs=%.3f | A %d -> %d groups=%d | query a=false barrier=true",
                    target.x, target.y, target.z, edit.toggles, editNs / 1e6, baseA, aAfterEdit, groupsAfterEdit));

            long rs0 = System.nanoTime();
            StandaloneRegion.FastSaveResult resaved = r.saveFastSnapshot(raw);
            long resaveNs = System.nanoTime() - rs0;
            if (!r.loaded() || !r.quiescent() || r.engine().aCount() != aAfterEdit
                    || resaved.meta().aCount != aAfterEdit || resaved.bytes() <= 0
                    || resaved.meta().revision != r.runtime().appliedRevision() || !Files.isRegularFile(raw)) {
                throw new IllegalStateException("re-save after gz load+edit failed its non-destructive check: "
                        + resaved.summary());
            }
            row.put("resave_ms", ms(resaveNs));
            row.put("resave_bytes", Long.toString(resaved.bytes()));
            row.put("resave_a", Long.toString(resaved.meta().aCount));
            out.println("  " + resaved.summary());

            if (baseA <= SMALL_A_FOR_VERIFY) {
                long v0 = System.nanoTime();
                StandaloneRegion.VerifyResult v = r.verify();
                long vNs = System.nanoTime() - v0;
                row.put("verify_ok", v.ok() && v.oraclePartitionEqual() ? "1" : "0");
                row.put("verify_ms", ms(vNs));
                if (!v.ok() || !v.oraclePartitionEqual()) {
                    throw new IllegalStateException("verify after gz load+edit failed: " + v);
                }
                out.println("  verify after gz load+edit: OK (oracle equal) in " + ms(vNs) + " ms");
            } else {
                row.put("verify_ok", "skipped");
                row.put("verify_ms", "-");
            }
            if (!rawUnder3s || !gzUnder3s) {
                throw new IllegalStateException("cold load limit exceeded: hot="
                        + String.format(Locale.ROOT, "%.1f", loadedRaw.ms()) + " ms, gz="
                        + String.format(Locale.ROOT, "%.1f", loadedGz.ms()) + " ms (limit 3000 ms)");
            }
        } finally {
            if (svc != null) {
                try {
                    svc.close();
                } catch (Throwable ignored) {
                }
            }
            if (!cfg.keepSnapshots) {
                deleteQuietly(raw);
                deleteQuietly(archive);
                deleteQuietly(gunzipTmp);
                deleteQuietly(raw.resolveSibling(raw.getFileName().toString() + ".tmp"));
                deleteQuietly(raw.resolveSibling(raw.getFileName().toString() + ".dual.tmp"));
                deleteQuietly(archive.resolveSibling(archive.getFileName().toString() + ".dual.tmp"));
            }
        }
    }

    private static void deleteQuietly(Path path) {
        try {
            Files.deleteIfExists(path);
        } catch (Throwable ignored) {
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
        md.append("# Cold-load benchmark (save non-destructive / pure unload / fast load) — ")
                .append(cfg.dual ? "dual archive mode (.sbsnap + .sbsnap.gz)" : "hot-only mode (.sbsnap)").append("\n\n");
        md.append("- generated: `").append(generated).append("`\n");
        md.append("- java: `").append(System.getProperty("java.version")).append("` on ")
                .append(System.getProperty("os.name")).append(" (").append(System.getProperty("os.arch"))
                .append("), cpus=").append(Runtime.getRuntime().availableProcessors())
                .append(", maxHeapMB=").append(maxHeapMb).append("\n");
        md.append("- jvmArgs: `").append(jvmArgs).append("`\n");
        md.append("- samples per category: ").append(cfg.samples).append("; GC before load: ").append(cfg.gc)
                .append("\n");
        md.append("- cold-load time = wall time of `StandaloneRegion.loadFastSnapshot` (meta validation + CRC/full read/install + runtime start + world sync + old-runtime close). World/baseline construction is excluded.\n");
        md.append("- hot save time = wall time of `StandaloneRegion.saveFastSnapshot` while the worker is frozen (non-destructive: same engine/revision/epoch, still loaded+quiescent).\n");
        if (cfg.dual) {
            md.append("- dual save time = wall time of `StandaloneRegion.saveFastSnapshotDual`: one worker-freeze window writes the hot raw `.sbsnap` (engine export) and its gzip archive `.sbsnap.gz` (`FastSnapshot.gzipFile`), staged and committed as a pair by rollback-safe rename. CSV also has the raw-export / gzip / commit split (`dual_raw_ms` / `dual_gzip_ms`).\n");
            md.append("- dual mode sequence per case: hot-only save (compat) → dual save (raw+gz) → pure unload → cold load hot `.sbsnap` → pure unload → **delete hot `.sbsnap`** → cold load `.sbsnap.gz`. The archive can also be expanded byte-identically with `FastSnapshot.gunzipFile` (checked: `dual_gunzip_equal=1`).\n");
            md.append("- both hot and gz loads are validated with the same probes/A/groups/revision checks; the post-load edit, re-save and (small-shape) `verify()` run after the gz cold load. **PASS** requires BOTH hot and gz cold loads < 3000 ms plus all checks.\n");
        }
        md.append("- unload time = wall time of pure `StandaloneRegion.unload()` (close runtime, release engine/map; no save, no disk write).\n");
        if (!cfg.dual) {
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
        } else {
            md.append("\n");
            md.append("| Case | Domain | Shape | A | Groups | Hot save ms | Dual save ms | Hot MB | GZ MB | GZ/raw | Unload ms | Hot load ms | GZ load ms | GZ meta / engine / sync ms | Hot <3s | GZ <3s | Samples hot/gz | Edit | Re-save ms | Result |\n");
            md.append("|---|---|---|---:|---:|---:|---:|---:|---:|---:|---:|---:|---:|---|---:|:---:|:---:|:---:|---:|---|\n");
            for (Map<String, String> r : rows) {
                md.append("| ").append(r.getOrDefault("case", "")).append(" | ")
                        .append(r.getOrDefault("domain", "")).append(" | ")
                        .append(r.getOrDefault("shape", "")).append(" | ")
                        .append(r.getOrDefault("a_baseline", "")).append(" | ")
                        .append(r.getOrDefault("groups_baseline", "")).append(" | ")
                        .append(r.getOrDefault("save_ms", "")).append(" | ")
                        .append(r.getOrDefault("dual_save_ms", "")).append(" | ")
                        .append(r.getOrDefault("save_mb", "")).append(" | ")
                        .append(r.getOrDefault("dual_gz_mb", "")).append(" | ")
                        .append(r.getOrDefault("dual_gz_ratio", "")).append(" | ")
                        .append(r.getOrDefault("unload_ms", "")).append(" | ")
                        .append(r.getOrDefault("load_ms", "")).append(" | ")
                        .append(r.getOrDefault("gz_load_ms", "")).append(" | ")
                        .append(r.getOrDefault("gz_load_meta_ms", "")).append(" / ")
                        .append(r.getOrDefault("gz_load_engine_ms", "")).append(" / ")
                        .append(r.getOrDefault("gz_load_worldsync_ms", "")).append(" | ")
                        .append("1".equals(r.get("load_under_3s")) ? "YES" : "NO").append(" | ")
                        .append("1".equals(r.get("gz_load_under_3s")) ? "YES" : "NO").append(" | ")
                        .append(r.getOrDefault("sample_checks", "")).append(" / ")
                        .append(r.getOrDefault("gz_sample_checks", "")).append(" | ")
                        .append("1".equals(r.get("edit_toggles")) ? "OK" : "-").append(" | ")
                        .append(r.getOrDefault("resave_ms", "")).append(" | ")
                        .append("1".equals(r.get("passed")) ? "PASS" : "FAIL").append(" |\n");
            }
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
