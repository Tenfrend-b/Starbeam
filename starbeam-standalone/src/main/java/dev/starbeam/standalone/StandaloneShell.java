package dev.starbeam.standalone;

import dev.starbeam.engine.runtime.SealQueryResult;

import java.io.BufferedReader;
import java.io.IOException;
import java.io.PrintStream;
import java.io.Reader;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Locale;
import java.util.Random;

/**
 * Line-oriented scenario runner and interactive shell for the standalone Starbeam core.
 *
 * <p>Reads simple commands (one per line, {@code #} comments) from an interactive console
 * ({@link #runInteractive}) or a script file ({@link #runFile}). The same command set drives
 * builds, stepwise per-block build/destroy, event-style place/break (which go through the
 * coalescing tick bridge), direct edits, queries, archive save/load and stress loops.</p>
 */
public final class StandaloneShell {
    private final StandaloneService service;
    private final Path workDir;
    private final PrintStream out;
    private int errors;

    public StandaloneShell(StandaloneService service, Path workDir, PrintStream out) {
        this.service = service;
        this.workDir = workDir;
        this.out = out;
    }

    public int errors() {
        return errors;
    }

    public int runInteractive() throws IOException {
        BufferedReader in = new BufferedReader(new java.io.InputStreamReader(System.in, StandardCharsets.UTF_8));
        out.println("Starbeam standalone shell — type 'help' for commands, 'quit' to exit.");
        String line;
        while (true) {
            out.print("starbeam> ");
            out.flush();
            line = in.readLine();
            if (line == null) {
                break;
            }
            if (!execute(line)) {
                break;
            }
        }
        return errors == 0 ? 0 : 1;
    }

    public int runFile(Path script) throws IOException {
        List<String> lines = Files.readAllLines(script, StandardCharsets.UTF_8);
        for (String line : lines) {
            if (!execute(line)) {
                break;
            }
        }
        return errors == 0 ? 0 : 1;
    }

    public int run(Reader reader) throws IOException {
        BufferedReader in = new BufferedReader(reader);
        String line;
        while ((line = in.readLine()) != null) {
            if (!execute(line)) {
                break;
            }
        }
        return errors == 0 ? 0 : 1;
    }

    /** Executes one command line; returns false when the shell should quit. */
    public boolean execute(String rawLine) {
        if (rawLine == null) {
            return false;
        }
        String line = rawLine.trim();
        // Tolerate a UTF-8 BOM on the first line of a script file written by Windows editors.
        if (!line.isEmpty() && line.charAt(0) == '\uFEFF') {
            line = line.substring(1).trim();
        }
        if (line.isEmpty() || line.startsWith("#")) {
            return true;
        }
        String[] t = line.split("\\s+");
        String cmd = t[0].toLowerCase(Locale.ROOT);
        try {
            switch (cmd) {
                case "help", "?" -> help();
                case "quit", "exit", "q" -> {
                    return false;
                }
                case "status", "stats" -> status();
                case "room", "buildroom", "build" -> room(t, false);
                case "stepbuild", "steproom" -> room(t, true);
                case "destroy", "destroyroom", "delroom" -> destroy(t, false);
                case "stepdestroy" -> destroy(t, true);
                case "clear" -> clear(t);
                case "set" -> set(t);
                case "place", "eventplace" -> event(t, true);
                case "break", "eventbreak" -> event(t, false);
                case "notify" -> notify(t);
                case "tick", "step" -> tick(t);
                case "drain" -> drain(t);
                case "await" -> await(t);
                case "pause" -> pause(t, true);
                case "resume" -> pause(t, false);
                case "recover", "reload" -> recover(t);
                case "query", "qat" -> query(t);
                case "groups" -> groups(t);
                case "verify" -> verify(t);
                case "save" -> save(t);
                case "load" -> load(t);
                case "savefast" -> saveFast(t);
                case "savefastdual" -> saveFastDual(t);
                case "loadfast" -> loadFast(t);
                case "unload" -> unload(t);
                case "batch" -> batch(t);
                case "stress" -> stress(t);
                default -> fail("unknown command '" + t[0] + "' (type 'help')");
            }
        } catch (IllegalArgumentException | IllegalStateException | IndexOutOfBoundsException e) {
            fail(e.getMessage() == null ? e.toString() : e.getMessage());
        } catch (IOException e) {
            fail("I/O error: " + e.getMessage());
        }
        return true;
    }

    private void fail(String message) {
        errors++;
        out.println("ERROR: " + message);
    }

    private static int intArg(String[] t, int i, int def) {
        if (t.length <= i) {
            return def;
        }
        try {
            return Integer.parseInt(t[i]);
        } catch (NumberFormatException e) {
            throw new IllegalArgumentException("not an integer: '" + t[i] + "'");
        }
    }

    private static long longArg(String[] t, int i, long def) {
        if (t.length <= i) {
            return def;
        }
        try {
            return Long.parseLong(t[i]);
        } catch (NumberFormatException e) {
            throw new IllegalArgumentException("not an integer: '" + t[i] + "'");
        }
    }

    private static boolean boolArg(String s) {
        return switch (s.toLowerCase(Locale.ROOT)) {
            case "stone", "barrier", "solid", "true", "1", "place" -> true;
            case "air", "passable", "clear", "false", "0", "break" -> false;
            default -> throw new IllegalArgumentException("expected stone|barrier or air|passable, got '" + s + "'");
        };
    }

    private String validateRoom(int cx, int cy, int cz, int side) {
        if (side < 3 || (side & 1) == 0) {
            return "room side must be odd and >= 3";
        }
        int buffer = side / 2 + 2;
        VirtualWorld w = service.world();
        if (cx - buffer < 0 || cy - buffer < 0 || cz - buffer < 0
                || cx + buffer >= w.sizeX() || cy + buffer >= w.sizeY() || cz + buffer >= w.sizeZ()) {
            return "room side=" + side + " at (" + cx + "," + cy + "," + cz + ") needs buffer " + buffer
                    + " and exceeds world " + w.sizeX() + "x" + w.sizeY() + "x" + w.sizeZ()
                    + " (valid centers: " + buffer + ".." + (w.sizeX() - 1 - buffer) + " per axis)";
        }
        return null;
    }

    // ------------------------------------------------------------------

    private void help() {
        out.println("""
                Commands (coordinates are world coordinates; side is odd >= 3, default 9):
                  room <cx> <cy> <cz> [side]       direct batch build: stone shell + air interior + air buffer
                  stepbuild <cx> <cy> <cz> [side]  same, one block per direct batch (timed)
                  destroy <cx> <cy> <cz> [side]    direct batch: clear shell+interior+buffer to air
                  stepdestroy <cx> <cy> <cz> [side] same, one block per direct batch (timed)
                  clear <cx> <cy> <cz> [radius]    direct batch: cube -> air
                  set <x> <y> <z> <stone|air>      direct single-block edit (waits for the worker)
                  place <x> <y> <z>                event-style: world -> barrier, enqueue pending position
                  break <x> <y> <z>                event-style: world -> air, enqueue pending position
                  notify <x> <y> <z>               API-style notify only (enqueue current world cell)
                  tick [n]                         advance n simulated ticks (one flush per tick at most)
                  drain [timeoutMs]                tick until pending empty and all regions quiescent
                  await [timeoutMs]                wait for worker batches only (no ticks)
                  pause [regionId|all]             pause runtime worker(s)  (creates backlog)
                  resume [regionId|all]            resume worker(s) and wake the bridge
                  recover [regionId|all]           rescan world -> fresh baseline (recovers fenced region)
                  query <x> <y> <z>                freshness-gated verdict (Current/Pending/Unavailable)
                  groups [regionId] [limit]        list active groups (id, size, verdict, first cell)
                  verify [regionId|all]            engine.verify() + oracle partition comparison
                  save [dir]                       save group archive(s) + .sbm snapshot(s) (default workDir)
                  load [dir]                       load .sbm snapshot(s) + group archive(s) from dir
                  savefast [dir] [region]          non-destructive fast snapshot (<region>.sbsnap); stays loaded
                  savefastdual [dir] [region]      dual archive: hot <region>.sbsnap + gzip <region>.sbsnap.gz in one freeze
                  loadfast [dir] [region]          cold-load fast snapshot(s): hot .sbsnap, else .sbsnap.gz fallback
                  unload [region]                  pure unload: close/release runtime+engine+map, no save, no write
                  batch <n> [seed]                 n random direct edits in one batch per region (timed)
                  stress <n> [seed]                n random event toggles + ticks, then drain (timed)
                  status                           world/regions/runtime/bridge/backlog summary
                  quit                             exit
                """);
    }

    private void status() {
        for (String line : service.statusLines()) {
            out.println(line);
        }
        out.println("pending=" + service.bridge().pendingSize()
                + " nextFlushTick=" + service.bridge().nextFlushTick()
                + " tick=" + service.bridge().tickCount()
                + " quiescent=" + !service.syncBacklog());
    }

    private void room(String[] t, boolean stepwise) {
        int cx = intArg(t, 1, 0), cy = intArg(t, 2, 0), cz = intArg(t, 3, 0), side = intArg(t, 4, 9);
        String problem = validateRoom(cx, cy, cz, side);
        if (problem != null) {
            fail(problem);
            return;
        }
        if (!stepwise) {
            StandaloneService.DirectReport r = service.buildRoom(cx, cy, cz, side);
            out.println(String.format(Locale.ROOT,
                    "room side=%d center=(%d,%d,%d) edits=%d toggles=%d changedBlocks=%d batches=%d failed=%d ms=%.2f engineMs=%.3f | %s",
                    side, cx, cy, cz, r.edits, r.toggles, r.changedBlocks, r.batches, r.failed, r.ms(),
                    r.engineNanos / 1_000_000.0, engineSummary(cx, cy, cz)));
        } else {
            Timing tm = service.stepBuildRoom(cx, cy, cz, side);
            out.println(String.format(Locale.ROOT,
                    "stepbuild side=%d center=(%d,%d,%d) ops=%d toggles=%d batches=%d totalMs=%.2f p50Ms=%.3f p95Ms=%.3f p99Ms=%.3f maxMs=%.3f engineMs=%.3f | %s",
                    side, cx, cy, cz, tm.ops(), tm.toggles, tm.batches, tm.totalMs(), tm.p50Ms(), tm.p95Ms(),
                    tm.p99Ms(), tm.maxMs(), tm.engineMs(), engineSummary(cx, cy, cz)));
        }
    }

    private void destroy(String[] t, boolean stepwise) {
        int cx = intArg(t, 1, 0), cy = intArg(t, 2, 0), cz = intArg(t, 3, 0), side = intArg(t, 4, 9);
        String problem = validateRoom(cx, cy, cz, side);
        if (problem != null) {
            fail(problem);
            return;
        }
        if (!stepwise) {
            StandaloneService.DirectReport r = service.destroyRoom(cx, cy, cz, side);
            out.println(String.format(Locale.ROOT,
                    "destroy side=%d center=(%d,%d,%d) edits=%d toggles=%d changedBlocks=%d batches=%d failed=%d ms=%.2f engineMs=%.3f | %s",
                    side, cx, cy, cz, r.edits, r.toggles, r.changedBlocks, r.batches, r.failed, r.ms(),
                    r.engineNanos / 1_000_000.0, engineSummary(cx, cy, cz)));
        } else {
            Timing tm = service.stepDestroyRoom(cx, cy, cz, side);
            out.println(String.format(Locale.ROOT,
                    "stepdestroy side=%d center=(%d,%d,%d) ops=%d toggles=%d batches=%d totalMs=%.2f p50Ms=%.3f p95Ms=%.3f p99Ms=%.3f maxMs=%.3f engineMs=%.3f | %s",
                    side, cx, cy, cz, tm.ops(), tm.toggles, tm.batches, tm.totalMs(), tm.p50Ms(), tm.p95Ms(),
                    tm.p99Ms(), tm.maxMs(), tm.engineMs(), engineSummary(cx, cy, cz)));
        }
    }

    private String engineSummary(int cx, int cy, int cz) {
        StandaloneRegion r = service.regionAt(cx, cy, cz);
        if (r == null) {
            return "engine=n/a";
        }
        synchronized (r.engine()) {
            return "region=" + r.id() + " A=" + r.engine().aCount() + " groups=" + r.engine().activeGroups()
                    + " quiescent=" + r.quiescent();
        }
    }

    private void clear(String[] t) {
        int cx = intArg(t, 1, 0), cy = intArg(t, 2, 0), cz = intArg(t, 3, 0), radius = intArg(t, 4, 4);
        StandaloneService.DirectReport r = service.clearArea(cx, cy, cz, radius);
        out.println(String.format(Locale.ROOT,
                "clear center=(%d,%d,%d) radius=%d edits=%d toggles=%d changedBlocks=%d batches=%d failed=%d ms=%.2f",
                cx, cy, cz, radius, r.edits, r.toggles, r.changedBlocks, r.batches, r.failed, r.ms()));
    }

    private void set(String[] t) {
        if (t.length < 5) {
            fail("usage: set <x> <y> <z> <stone|air>");
            return;
        }
        int x = intArg(t, 1, 0), y = intArg(t, 2, 0), z = intArg(t, 3, 0);
        boolean barrier = boolArg(t[4]);
        StandaloneService.DirectReport r = service.setBlock(x, y, z, barrier);
        out.println(String.format(Locale.ROOT,
                "set (%d,%d,%d) %s toggles=%d changedBlocks=%d accepted=%s ms=%.2f status=%s",
                x, y, z, barrier ? "stone" : "air", r.toggles, r.changedBlocks, r.accepted(), r.ms(),
                r.regions.isEmpty() ? "uncovered" : r.regions.get(0).status));
    }

    private void event(String[] t, boolean barrier) {
        if (t.length < 4) {
            fail("usage: " + t[0] + " <x> <y> <z>");
            return;
        }
        int x = intArg(t, 1, 0), y = intArg(t, 2, 0), z = intArg(t, 3, 0);
        boolean ok = service.eventEdit(x, y, z, barrier);
        if (!ok) {
            fail("position (" + x + "," + y + "," + z + ") is outside every region");
            return;
        }
        out.println(t[0] + " (" + x + "," + y + "," + z + ") world=" + (barrier ? "stone" : "air")
                + " pending=" + service.bridge().pendingSize()
                + " nextFlushTick=" + service.bridge().nextFlushTick()
                + " (map updates on a later tick)");
    }

    private void notify(String[] t) {
        if (t.length < 4) {
            fail("usage: notify <x> <y> <z>");
            return;
        }
        int x = intArg(t, 1, 0), y = intArg(t, 2, 0), z = intArg(t, 3, 0);
        if (!service.notifyBlock(x, y, z)) {
            fail("position (" + x + "," + y + "," + z + ") is outside every region");
            return;
        }
        out.println("notify (" + x + "," + y + "," + z + ") pending=" + service.bridge().pendingSize()
                + " nextFlushTick=" + service.bridge().nextFlushTick());
    }

    private void tick(String[] t) {
        int n = Math.max(1, intArg(t, 1, 1));
        int ran = service.bridge().runTicks(n);
        out.println("tick=" + service.bridge().tickCount() + " advanced=" + n + " flushes=" + ran
                + " pending=" + service.bridge().pendingSize()
                + " nextFlushTick=" + service.bridge().nextFlushTick()
                + " backlog=" + service.syncBacklog());
    }

    private void drain(String[] t) {
        long timeout = longArg(t, 1, 5000L);
        long t0 = System.nanoTime();
        int ticks = service.bridge().drain(timeout);
        long ms = (System.nanoTime() - t0) / 1_000_000L;
        out.println((ticks < 0 ? "DRAIN TIMEOUT" : "drained") + " ticks=" + ticks + " ms=" + ms
                + " pending=" + service.bridge().pendingSize() + " backlog=" + service.syncBacklog()
                + " | " + service.bridge().statsLine());
    }

    private void await(String[] t) {
        long timeout = longArg(t, 1, 5000L);
        boolean all = true;
        for (StandaloneRegion r : service.regions()) {
            if (!r.awaitQuiescent(timeout)) {
                all = false;
            }
        }
        out.println((all ? "quiescent" : "NOT QUIESCENT") + " | " + service.syncBacklogLine());
    }

    private void pause(String[] t, boolean pause) {
        String regionId = t.length > 1 ? t[1] : null;
        if (pause) {
            service.pause(regionId);
            out.println("paused worker(s): " + (regionId == null ? "all" : regionId));
        } else {
            service.resume(regionId);
            out.println("resumed worker(s): " + (regionId == null ? "all" : regionId)
                    + " pending=" + service.bridge().pendingSize());
        }
    }

    private void recover(String[] t) {
        String regionId = t.length > 1 ? t[1] : null;
        service.recover(regionId);
        out.println("recovered " + (regionId == null ? "all regions" : regionId)
                + " from virtual world | pending=" + service.bridge().pendingSize() + " | " + service.syncBacklogLine());
    }

    private void query(String[] t) {
        int x = intArg(t, 1, 0), y = intArg(t, 2, 0), z = intArg(t, 3, 0);
        StandaloneRegion region = service.regionAt(x, y, z);
        SealQueryResult q = service.queryAt(x, y, z);
        String where = "(" + x + "," + y + "," + z + ") region=" + (region == null ? "none" : region.id());
        if (q instanceof SealQueryResult.Current c) {
            out.println("query " + where + " state=CURRENT verdict=" + c.verdict()
                    + (c.reason() == null ? "" : " reason=" + c.reason())
                    + " a=" + c.a() + " barrier=" + c.barrier() + " group=" + c.groupId()
                    + " groupSize=" + c.groupSize() + " firstCell=" + firstCellWorld(region, c.firstCell())
                    + " revision=" + c.revision());
        } else if (q instanceof SealQueryResult.Pending p) {
            out.println("query " + where + " state=PENDING reason=" + p.reason()
                    + " observedRevision=" + p.observedRevision() + " requiredRevision=" + p.requiredRevision());
        } else if (q instanceof SealQueryResult.Unavailable u) {
            out.println("query " + where + " state=UNAVAILABLE reason=" + u.reason());
        }
    }

    private static String firstCellWorld(StandaloneRegion region, long local) {
        if (region == null || local < 0) {
            return "-";
        }
        int[] w = region.worldOf(local);
        return "(" + w[0] + "," + w[1] + "," + w[2] + ")";
    }

    private void groups(String[] t) {
        String regionId = t.length > 1 ? t[1] : null;
        int limit = intArg(t, 2, 200);
        for (String line : service.groupLines(regionId, limit)) {
            out.println(line);
        }
    }

    private void verify(String[] t) {
        String regionId = t.length > 1 ? t[1] : null;
        for (String line : service.verifyLines(regionId)) {
            out.println(line);
        }
    }

    private Path archiveDir(String[] t) {
        Path dir = t.length > 1 ? Path.of(t[1]) : workDir;
        return dir.toAbsolutePath().normalize();
    }

    private String groupsName(StandaloneService service, StandaloneRegion r) {
        return service.regions().size() == 1 ? "groups.tsv" : "groups-" + r.id() + ".tsv";
    }

    private String sbmName(StandaloneService service, StandaloneRegion r) {
        return service.regions().size() == 1 ? "world.sbm" : "world-" + r.id() + ".sbm";
    }

    private void save(String[] t) throws IOException {
        if (!service.bridge().isEmpty()) {
            service.bridge().drain(service.opTimeoutMs());
        }
        Path dir = archiveDir(t);
        Files.createDirectories(dir);
        for (StandaloneRegion r : service.regions()) {
            Path g = dir.resolve(groupsName(service, r));
            Path s = dir.resolve(sbmName(service, r));
            out.println(r.saveGroupArchive(g));
            out.println(r.saveSbm(s));
        }
        out.println("saved to " + dir);
    }

    private void load(String[] t) throws IOException {
        Path dir = archiveDir(t);
        for (StandaloneRegion r : service.regions()) {
            Path s = dir.resolve(sbmName(service, r));
            Path g = dir.resolve(groupsName(service, r));
            if (Files.isRegularFile(s)) {
                out.println(r.loadSbm(s));
            }
            if (Files.isRegularFile(g)) {
                out.println(r.loadGroupArchive(g));
            }
            if (!Files.isRegularFile(s) && !Files.isRegularFile(g)) {
                fail("no archive files for region " + r.id() + " in " + dir);
            }
        }
        service.bridge().wake();
        out.println("loaded from " + dir + " | pending=" + service.bridge().pendingSize());
    }

    private void saveFast(String[] t) throws IOException {
        Path dir = archiveDir(t);
        String regionId = t.length > 2 ? t[2] : null;
        for (StandaloneRegion.FastSaveResult r : service.saveSnapshot(regionId, dir)) {
            out.println(r.summary());
        }
        out.println("fast-saved to " + dir + " | loaded=" + service.loadedRegionIds());
    }

    private void saveFastDual(String[] t) throws IOException {
        Path dir = archiveDir(t);
        String regionId = t.length > 2 ? t[2] : null;
        for (StandaloneRegion.FastDualSaveResult r : service.saveDual(regionId, dir)) {
            out.println(r.summary());
        }
        out.println("fast-dual-saved to " + dir + " | loaded=" + service.loadedRegionIds());
    }

    private void loadFast(String[] t) throws IOException {
        Path dir = archiveDir(t);
        String regionId = t.length > 2 ? t[2] : null;
        for (StandaloneRegion.FastLoadResult r : service.loadSnapshot(regionId, dir)) {
            out.println(r.summary());
        }
        out.println("fast-loaded from " + dir + " | loaded=" + service.loadedRegionIds()
                + " pending=" + service.bridge().pendingSize());
    }

    private void unload(String[] t) {
        String regionId = t.length > 1 ? t[1] : null;
        for (StandaloneRegion.UnloadResult r : service.unload(regionId)) {
            out.println(r.summary());
        }
        out.println("loaded regions: " + service.loadedRegionIds());
    }

    private int[] randomCovered(Random rnd) {
        List<StandaloneRegion> rs = service.regions();
        StandaloneRegion r = rs.get(rnd.nextInt(rs.size()));
        return new int[]{r.originX() + rnd.nextInt(r.sizeX()), r.originY() + rnd.nextInt(r.sizeY()),
                r.originZ() + rnd.nextInt(r.sizeZ())};
    }

    private void batch(String[] t) {
        int n = Math.max(1, intArg(t, 1, 1000));
        long seed = longArg(t, 2, 1L);
        Random rnd = new Random(seed);
        List<BlockEdit> edits = new java.util.ArrayList<>(n);
        for (int i = 0; i < n; i++) {
            int[] p = randomCovered(rnd);
            boolean wantBarrier = !service.world().isBarrier(p[0], p[1], p[2]);
            edits.add(new BlockEdit(p[0], p[1], p[2], wantBarrier));
        }
        StandaloneService.DirectReport r = service.applyDirect(edits);
        out.println(String.format(Locale.ROOT,
                "batch n=%d seed=%d edits=%d toggles=%d changedBlocks=%d batches=%d failed=%d ms=%.2f engineMs=%.3f",
                n, seed, r.edits, r.toggles, r.changedBlocks, r.batches, r.failed, r.ms(), r.engineNanos / 1_000_000.0));
    }

    private void stress(String[] t) {
        int n = Math.max(1, intArg(t, 1, 1000));
        long seed = longArg(t, 2, 1L);
        Random rnd = new Random(seed);
        HeadlessBridge bridge = service.bridge();
        long t0 = System.nanoTime();
        for (int i = 0; i < n; i++) {
            int[] p = randomCovered(rnd);
            StandaloneRegion region = service.regionAt(p[0], p[1], p[2]);
            boolean wantBarrier = !region.world().isBarrier(p[0], p[1], p[2]);
            service.eventEdit(p[0], p[1], p[2], wantBarrier);
            bridge.tick();
        }
        int drainTicks = bridge.drain(Math.max(5000L, service.opTimeoutMs() * 4));
        long ms = (System.nanoTime() - t0) / 1_000_000L;
        out.println(String.format(Locale.ROOT,
                "stress n=%d seed=%d drainTicks=%d ms=%d eventsPerSec=%.0f | bridge: %s | backlog: %s",
                n, seed, drainTicks, ms, ms <= 0 ? 0.0 : n * 1000.0 / ms, bridge.statsLine(),
                service.syncBacklogLine()));
    }
}
