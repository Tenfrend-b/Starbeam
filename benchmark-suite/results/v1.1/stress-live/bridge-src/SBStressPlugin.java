package stress;

import dev.starbeam.paper.api.GroupInfo;
import dev.starbeam.paper.api.RegionInfo;
import dev.starbeam.paper.api.SealQueryResult;
import dev.starbeam.paper.api.SealVerdict;
import dev.starbeam.paper.api.StarbeamAPI;
import org.bukkit.Bukkit;
import org.bukkit.Location;
import org.bukkit.Material;
import org.bukkit.World;
import org.bukkit.block.Block;
import org.bukkit.block.data.BlockData;
import org.bukkit.command.Command;
import org.bukkit.command.CommandExecutor;
import org.bukkit.command.CommandSender;
import org.bukkit.plugin.java.JavaPlugin;
import org.bukkit.scheduler.BukkitTask;

import java.io.PrintWriter;
import java.lang.reflect.InvocationTargetException;
import java.lang.reflect.Proxy;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.Comparator;
import java.util.HashSet;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.concurrent.Callable;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * SBStress: Starbeam 1.1 Paper live stress / exact-geometry benchmark bridge.
 *
 * <p>Geometry definitions follow benchmark-suite/harness Geometry.java (same domain/design coordinates
 * as geometries.json): world = bench region origin (-8,-64,-8) + design + 2. All 17 official shapes are
 * built with skin-only barriers (plus dumbbell plugs), matching the standalone/kernel oracle counts.</p>
 *
 * <p>Commands (via RCON / console):
 * <pre>
 *   sbstress bench [all|name,...] [cycles] [batchK]   full baseline/toggle/batch/plug/clear matrix
 *   sbstress kbatch &lt;shape&gt; &lt;k1,k2,...&gt; [cycles]     calibrated K-cell top-face open/close ops
 *   sbstress heavy &lt;shape&gt; &lt;seconds&gt; &lt;k&gt;             repeated waiting heavy open/close ops
 *   sbstress flood &lt;shape&gt; &lt;seconds&gt; &lt;k&gt;             every-tick K-cell top toggles (backlog)
 *   sbstress pauseflood &lt;shape&gt; &lt;seconds&gt; &lt;k&gt;       pause worker, every-tick toggles, resume, drain
 *   sbstress wall &lt;W&gt; [host] [teardown]               single-block interior wall build (fast-negation)
 *   sbstress step &lt;shape&gt; [axis] [wait|burst]          incremental layer-by-layer build then destroy
 *   sbstress repair                                    re-close all top-face holes, verify SEALED
 *   sbstress clear                                     remove all tracked barrier blocks, verify A=0
 *   sbstress status                                    print status snapshot
 *   sbstress stop                                      abort current run
 * </pre>
 * The worker thread never blocks the main thread; all world access happens through the Bukkit scheduler.
 */
public final class SBStressPlugin extends JavaPlugin implements CommandExecutor {

    // bench region origin in the world; design coordinate d maps to world = origin + 2 + d
    static final int RX = -8, RY = -64, RZ = -8;
    static final int OFF = 2;

    static final BlockData GLASS = Material.GLASS.createBlockData();
    static final BlockData AIR = Material.AIR.createBlockData();

    private StarbeamAPI api;
    private World world;
    private Path dataDir;

    private final AtomicBoolean running = new AtomicBoolean(false);
    private volatile boolean stopRequested = false;
    private final Set<Long> worldGlass = Collections.synchronizedSet(new LinkedHashSet<>());
    private final Set<Long> worldStone = Collections.synchronizedSet(new LinkedHashSet<>());
    private Thread worker;

    // ---- tick monitor (main thread only)
    private BukkitTask tickTask;
    private boolean tickRecording = false;
    private PrintWriter tickOut;

    // ---- flood/pause loop state (main thread access only, set up by worker)
    private volatile boolean loopActive = false;
    private volatile boolean loopStop = false;
    private volatile Throwable loopError = null;
    private volatile CountDownLatch loopDone;
    private BukkitTask loopTask;
    private List<int[]> loopCells = List.of();
    private int[] loopGridIdx;
    private boolean[] loopGlass;
    private int loopK;
    private int loopPtr;
    private long loopDeadlineNanos;
    private int loopOps;
    private long loopEdits;
    private PrintWriter loopOut;
    private Shape loopShape;

    @Override
    public void onEnable() {
        api = getServer().getServicesManager().load(StarbeamAPI.class);
        if (api == null) api = StarbeamAPI.get();
        world = getServer().getWorld("world");
        dataDir = getDataFolder().toPath();
        try {
            Files.createDirectories(dataDir);
        } catch (Exception ignored) {
        }
        if (getCommand("sbstress") != null) getCommand("sbstress").setExecutor(this);
        tickTask = Bukkit.getScheduler().runTaskTimer(this, this::tickSample, 1L, 1L);
        getLogger().info("SBStress enabled; api=" + (api != null) + " world=" + (world != null)
                + " dataDir=" + dataDir);
    }

    @Override
    public void onDisable() {
        loopStop = true;
        stopRequested = true;
        if (loopTask != null) {
            try {
                loopTask.cancel();
            } catch (Throwable ignored) {
            }
            loopTask = null;
        }
        if (tickTask != null) {
            try {
                tickTask.cancel();
            } catch (Throwable ignored) {
            }
            tickTask = null;
        }
        if (tickOut != null) {
            tickOut.flush();
            tickOut.close();
            tickOut = null;
        }
        if (loopOut != null) {
            loopOut.flush();
            loopOut.close();
            loopOut = null;
        }
    }

    // ------------------------------------------------------------------ command dispatch

    @Override
    public boolean onCommand(CommandSender sender, Command command, String label, String[] args) {
        if (args.length == 0 || args[0].equalsIgnoreCase("help")) {
            sender.sendMessage("Usage: /sbstress <bench|kbatch|heavy|flood|pauseflood|wall|step|repair|clear|status|stop> ...");
            return true;
        }
        String sub = args[0].toLowerCase(Locale.ROOT);
        try {
            switch (sub) {
                case "stop" -> {
                    stopRequested = true;
                    loopStop = true;
                    sender.sendMessage("[SBStress] stop requested");
                }
                case "status" -> {
                    // Note: RCON/console commands run on the main thread; do not call onMain() here.
                    // Delegate directly to /starbeam status so the caller receives the full line.
                    Bukkit.dispatchCommand(sender, "starbeam status");
                }
                case "bench" -> {
                    List<String> names = new ArrayList<>();
                    if (args.length > 1 && !args[1].equalsIgnoreCase("all")) {
                        for (String n : args[1].split(",")) if (!n.isBlank()) names.add(n.trim());
                    } else {
                        names.addAll(ALL_SHAPES);
                    }
                    int cycles = args.length > 2 ? Integer.parseInt(args[2]) : 6;
                    int batchK = args.length > 3 ? Integer.parseInt(args[3]) : 64;
                    launch("bench " + names + " cycles=" + cycles + " batchK=" + batchK, () -> runBench(names, cycles, batchK));
                }
                case "kbatch" -> {
                    if (args.length < 3) {
                        sender.sendMessage("Usage: /sbstress kbatch <shape> <k1,k2,...> [cycles]");
                        return true;
                    }
                    String shape = args[1];
                    int[] ks = Arrays.stream(args[2].split(",")).filter(x -> !x.isBlank()).mapToInt(Integer::parseInt).toArray();
                    int cycles = args.length > 3 ? Integer.parseInt(args[3]) : 2;
                    launch("kbatch " + shape + " ks=" + Arrays.toString(ks), () -> runKBatch(shape, ks, cycles));
                }
                case "heavy" -> {
                    if (args.length < 4) {
                        sender.sendMessage("Usage: /sbstress heavy <shape> <seconds> <k>");
                        return true;
                    }
                    String shape = args[1];
                    int seconds = Integer.parseInt(args[2]);
                    int k = Integer.parseInt(args[3]);
                    launch("heavy " + shape + " " + seconds + "s k=" + k, () -> runHeavy(shape, seconds, k));
                }
                case "flood" -> {
                    if (args.length < 4) {
                        sender.sendMessage("Usage: /sbstress flood <shape> <seconds> <k>");
                        return true;
                    }
                    String shape = args[1];
                    int seconds = Integer.parseInt(args[2]);
                    int k = Integer.parseInt(args[3]);
                    launch("flood " + shape + " " + seconds + "s k=" + k, () -> runFlood(shape, seconds, k, false));
                }
                case "pauseflood" -> {
                    if (args.length < 4) {
                        sender.sendMessage("Usage: /sbstress pauseflood <shape> <seconds> <k>");
                        return true;
                    }
                    String shape = args[1];
                    int seconds = Integer.parseInt(args[2]);
                    int k = Integer.parseInt(args[3]);
                    launch("pauseflood " + shape + " " + seconds + "s k=" + k, () -> runFlood(shape, seconds, k, true));
                }
                case "wall" -> {
                    int w = args.length > 1 ? Integer.parseInt(args[1]) : 0;
                    String host = args.length > 2 ? args[2] : "shell200";
                    boolean teardown = args.length > 3 && args[3].equalsIgnoreCase("teardown");
                    launch("wall w=" + w + " host=" + host + " teardown=" + teardown, () -> runWall(w, host, teardown));
                }
                case "step" -> {
                    if (args.length < 2) {
                        sender.sendMessage("Usage: /sbstress step <shape> [axis] [wait|burst]");
                        return true;
                    }
                    String shape = args[1];
                    String axis = args.length > 2 ? args[2] : "auto";
                    String mode = args.length > 3 ? args[3] : "wait";
                    launch("step " + shape + " axis=" + axis + " mode=" + mode, () -> runStep(shape, axis, mode));
                }
                case "repair" -> {
                    String shape = args.length > 1 ? args[1] : "shell200";
                    launch("repair " + shape, () -> runRepair(shape));
                }
                case "auditdeep" -> {
                    String lbl = args.length > 1 ? args[1] : "default";
                    launch("auditdeep " + lbl, () -> runAuditDeep(lbl));
                }
                case "clear" -> launch("clear", this::runClear);
                default -> sender.sendMessage("[SBStress] unknown subcommand " + sub);
            }
        } catch (Exception e) {
            sender.sendMessage("[SBStress] bad command: " + e);
        }
        return true;
    }

    private interface Body {
        void run() throws Exception;
    }

    private void launch(String label, Body body) {
        if (!running.compareAndSet(false, true)) {
            getLogger().warning("SBStress busy; ignored: " + label);
            return;
        }
        stopRequested = false;
        loopStop = false;
        deleteMarkers();
        worker = new Thread(() -> {
            long t0 = System.nanoTime();
            String result = "DONE";
            try {
                getLogger().info("SBStress START: " + label);
                body.run();
                marker("DONE", label + " elapsedMs=" + ((System.nanoTime() - t0) / 1_000_000L));
                getLogger().info("SBStress DONE: " + label + " elapsedMs=" + ((System.nanoTime() - t0) / 1_000_000L));
            } catch (Throwable t) {
                result = "FAILED: " + t;
                getLogger().severe("SBStress FAILED: " + label + " -> " + t);
                t.printStackTrace();
                try {
                    marker("FAILED", label + " -> " + t);
                } catch (Throwable ignored) {
                }
            } finally {
                try {
                    onMain(() -> {
                        if (loopTask != null) {
                            loopTask.cancel();
                            loopTask = null;
                        }
                        if (loopOut != null) {
                            loopOut.flush();
                            loopOut.close();
                            loopOut = null;
                        }
                        tickStop();
                        return null;
                    });
                } catch (Throwable ignored) {
                }
                running.set(false);
            }
        }, "SBStress-worker");
        worker.setDaemon(true);
        worker.start();
    }

    // ------------------------------------------------------------------ markers & small utils

    private void deleteMarkers() {
        try {
            Files.deleteIfExists(dataDir.resolve("DONE"));
            Files.deleteIfExists(dataDir.resolve("FAILED"));
        } catch (Exception ignored) {
        }
    }

    private void marker(String name, String text) throws Exception {
        Files.writeString(dataDir.resolve(name), text, StandardCharsets.UTF_8);
    }

    private long key(int[] p) {
        return ((long) (p[0] & 0x3FFFFFF) << 38) | ((long) (p[2] & 0x3FFFFFF) << 12) | (p[1] & 0xFFF);
    }

    private static String csv(String... cols) {
        StringBuilder sb = new StringBuilder();
        for (int i = 0; i < cols.length; i++) {
            if (i > 0) sb.append(',');
            String c = cols[i] == null ? "" : cols[i];
            sb.append(c.replace(',', ';').replace('\n', ' ').replace('\r', ' '));
        }
        return sb.toString();
    }

    private static String f(double v) {
        return String.format(Locale.ROOT, "%.4f", v);
    }

    private PrintWriter openCsv(String name, String header) throws Exception {
        PrintWriter pw = new PrintWriter(Files.newBufferedWriter(dataDir.resolve(name), StandardCharsets.UTF_8,
                StandardOpenOption.CREATE, StandardOpenOption.TRUNCATE_EXISTING), true);
        pw.println(header);
        return pw;
    }

    // ------------------------------------------------------------------ main-thread helpers

    private <T> T onMain(Callable<T> c) throws Exception {
        Future<T> f = Bukkit.getScheduler().callSyncMethod(this, c);
        return f.get(240, TimeUnit.SECONDS);
    }

    private record EditResult(long editNs, long notifyNs) {
    }

    private void setBlocksMain(List<int[]> cells, boolean toGlass) {
        BlockData data = toGlass ? GLASS : AIR;
        for (int[] p : cells) {
            world.getBlockAt(p[0], p[1], p[2]).setBlockData(data, false);
            if (toGlass) worldGlass.add(key(p));
            else worldGlass.remove(key(p));
        }
    }

    private List<Location> locsOf(List<int[]> cells) {
        List<Location> locs = new ArrayList<>(cells.size());
        for (int[] p : cells) locs.add(new Location(world, p[0], p[1], p[2]));
        return locs;
    }

    private EditResult editAndNotify(List<int[]> cells, boolean toGlass) throws Exception {
        return onMain(() -> {
            long t0 = System.nanoTime();
            setBlocksMain(cells, toGlass);
            long t1 = System.nanoTime();
            api.notifyBlocksChanged(locsOf(cells));
            long t2 = System.nanoTime();
            return new EditResult(t1 - t0, t2 - t1);
        });
    }

    private long waitRevision(long before, long timeoutMs) throws InterruptedException {
        long t0 = System.nanoTime();
        long deadline = System.currentTimeMillis() + timeoutMs;
        while (System.currentTimeMillis() < deadline) {
            if (api.revision() > before) return System.nanoTime() - t0;
            Thread.sleep(2);
        }
        return -1;
    }

    private SealQueryResult freshQuery(int[] p) throws Exception {
        long deadline = System.currentTimeMillis() + 15000;
        SealQueryResult q = api.query(world, p[0], p[1], p[2]);
        while (q.verdict() == SealVerdict.PENDING && System.currentTimeMillis() < deadline) {
            Thread.sleep(2);
            q = api.query(world, p[0], p[1], p[2]);
        }
        return q;
    }

    private RegionInfo regionInfo() {
        for (RegionInfo r : api.regions()) {
            if ("bench".equals(r.id())) return r;
        }
        List<RegionInfo> rs = api.regions();
        return rs.isEmpty() ? null : rs.get(0);
    }

    // ------------------------------------------------------------------ status snapshot capture

    static final class StatusSnap {
        String raw = "";
        String status = "?";
        long accepted = -1, applied = -1, batches = -1, overloads = -1, resyncs = -1;
        int queue = -1, queueCap = -1;
        double lastApplyMs = -1;
        int pending = -1, peakPending = -1;
        long enqueued = -1, duplicates = -1, flushes = -1, deferredTicks = -1, coalescedSubmits = -1;
        long rejectedAttempts = -1, retriedKeys = -1, discarded = -1, slowEpisodes = -1;
        double maxDeferMs = -1, avgDeferMs = -1;
        boolean backlog = false, quiescent = false;
        int aCount = -1, groups = -1;
        String lastBatch = "";
        long syncedBytes = 0;
    }

    private static final Pattern P_RUNTIME = Pattern.compile("status=([A-Z_]+) epoch=(\\d+) policy=\\S+ accepted=(\\d+) applied=(\\d+) queue=(\\d+)/(\\d+) batches=(\\d+) overloads=(\\d+) resyncs=(\\d+) lastApplyMs=([0-9.]+)");
    private static final Pattern P_A = Pattern.compile("groups=(\\d+) A=(\\d+)");
    private static final Pattern P_QUIESCENT = Pattern.compile("quiescent=(true|false)");
    private static final Pattern P_COALESCE = Pattern.compile("coalesce: windowMs=([0-9.]+) pending=(\\d+) peakPending=(\\d+) enqueued=(\\d+) duplicates=(\\d+) flushes=(\\d+) deferredTicks=(\\d+) coalescedSubmits=(\\d+) rejectedAttempts=(\\d+) retriedKeys=(\\d+) discarded=(\\d+) slowEpisodes=(\\d+) maxDeferMs=([0-9.]+) avgDeferMs=([0-9.]+) backlog=(true|false)");
    private static final Pattern P_SYNCREG = Pattern.compile("busyRegions=(\\d+) bench=(quiescent|busy)\\[status=([A-Z_]+),accepted=(\\d+),applied=(\\d+),queue=(\\d+)/(\\d+)\\]");

    private List<String> captureStarbeam(String command) throws Exception {
        return onMain(() -> {
            List<String> captured = Collections.synchronizedList(new ArrayList<>());
            CommandSender proxy = (CommandSender) Proxy.newProxyInstance(CommandSender.class.getClassLoader(),
                    new Class<?>[]{CommandSender.class}, (p, m, a) -> {
                        String n = m.getName();
                        if (n.equals("sendMessage")) {
                            if (a != null && a.length > 0) {
                                if (a[0] instanceof String) captured.add((String) a[0]);
                                else if (a[0] instanceof String[]) captured.addAll(Arrays.asList((String[]) a[0]));
                            }
                            return null;
                        }
                        if (n.equals("getName")) return "SBStressCapture";
                        if (n.equals("getServer")) return Bukkit.getServer();
                        if (n.equals("spigot")) return Bukkit.getConsoleSender().spigot();
                        if (n.equals("toString")) return "SBStressCapture";
                        if (n.equals("hashCode")) return System.identityHashCode(p);
                        if (n.equals("equals")) return p == a[0];
                        if (n.equals("isOp")) return true;
                        if (n.equals("hasPermission")) return true;
                        if (n.equals("isPermissionSet")) return false;
                        try {
                            return m.invoke(Bukkit.getConsoleSender(), a);
                        } catch (InvocationTargetException e) {
                            throw e.getCause();
                        }
                    });
            Bukkit.dispatchCommand(proxy, command);
            return new ArrayList<>(captured);
        });
    }

    private StatusSnap statusSnapshot() throws Exception {
        List<String> lines = captureStarbeam("starbeam status");
        StatusSnap s = new StatusSnap();
        s.raw = String.join("\n", lines);
        Matcher m = P_RUNTIME.matcher(s.raw);
        if (m.find()) {
            s.status = m.group(1);
            s.accepted = Long.parseLong(m.group(3));
            s.applied = Long.parseLong(m.group(4));
            s.queue = Integer.parseInt(m.group(5));
            s.queueCap = Integer.parseInt(m.group(6));
            s.batches = Long.parseLong(m.group(7));
            s.overloads = Long.parseLong(m.group(8));
            s.resyncs = Long.parseLong(m.group(9));
            s.lastApplyMs = Double.parseDouble(m.group(10));
        }
        Matcher ma = P_A.matcher(s.raw);
        if (ma.find()) {
            s.groups = Integer.parseInt(ma.group(1));
            s.aCount = Integer.parseInt(ma.group(2));
        }
        Matcher mq = P_QUIESCENT.matcher(s.raw);
        if (mq.find()) s.quiescent = Boolean.parseBoolean(mq.group(1));
        Matcher mc = P_COALESCE.matcher(s.raw);
        if (mc.find()) {
            s.pending = Integer.parseInt(mc.group(2));
            s.peakPending = Integer.parseInt(mc.group(3));
            s.enqueued = Long.parseLong(mc.group(4));
            s.duplicates = Long.parseLong(mc.group(5));
            s.flushes = Long.parseLong(mc.group(6));
            s.deferredTicks = Long.parseLong(mc.group(7));
            s.coalescedSubmits = Long.parseLong(mc.group(8));
            s.rejectedAttempts = Long.parseLong(mc.group(9));
            s.retriedKeys = Long.parseLong(mc.group(10));
            s.discarded = Long.parseLong(mc.group(11));
            s.slowEpisodes = Long.parseLong(mc.group(12));
            s.maxDeferMs = Double.parseDouble(mc.group(13));
            s.avgDeferMs = Double.parseDouble(mc.group(14));
            s.backlog = Boolean.parseBoolean(mc.group(15));
        }
        for (String l : lines) {
            if (l.contains("lastBatch")) s.lastBatch = l;
        }
        return s;
    }

    /**
     * Non-blocking status poll: /starbeam runtime prints only runtime + syncRegions + coalesce
     * statistics and does NOT call SealEngine.statsLine(), whose monitor is held by the worker
     * during a heavy applyChanges.  /starbeam status would block the main thread for the rest of
     * that apply (>=10 s on shell200), so waitDrained polls this and only confirms with one
     * /starbeam status call once the runtime reports quiescent.
     */
    private StatusSnap runtimeSnapshot() throws Exception {
        List<String> lines = captureStarbeam("starbeam runtime");
        StatusSnap s = new StatusSnap();
        s.raw = String.join("\n", lines);
        Matcher m = P_RUNTIME.matcher(s.raw);
        if (m.find()) {
            s.status = m.group(1);
            s.accepted = Long.parseLong(m.group(3));
            s.applied = Long.parseLong(m.group(4));
            s.queue = Integer.parseInt(m.group(5));
            s.queueCap = Integer.parseInt(m.group(6));
            s.batches = Long.parseLong(m.group(7));
            s.overloads = Long.parseLong(m.group(8));
            s.resyncs = Long.parseLong(m.group(9));
            s.lastApplyMs = Double.parseDouble(m.group(10));
        }
        Matcher ms = P_SYNCREG.matcher(s.raw);
        if (ms.find()) {
            s.quiescent = "0".equals(ms.group(1)) && "quiescent".equals(ms.group(2));
        }
        Matcher mc = P_COALESCE.matcher(s.raw);
        if (mc.find()) {
            s.pending = Integer.parseInt(mc.group(2));
            s.peakPending = Integer.parseInt(mc.group(3));
            s.enqueued = Long.parseLong(mc.group(4));
            s.duplicates = Long.parseLong(mc.group(5));
            s.flushes = Long.parseLong(mc.group(6));
            s.deferredTicks = Long.parseLong(mc.group(7));
            s.coalescedSubmits = Long.parseLong(mc.group(8));
            s.rejectedAttempts = Long.parseLong(mc.group(9));
            s.retriedKeys = Long.parseLong(mc.group(10));
            s.discarded = Long.parseLong(mc.group(11));
            s.slowEpisodes = Long.parseLong(mc.group(12));
            s.maxDeferMs = Double.parseDouble(mc.group(13));
            s.avgDeferMs = Double.parseDouble(mc.group(14));
            s.backlog = Boolean.parseBoolean(mc.group(15));
        }
        return s;
    }

    private StatusSnap waitDrained(long timeoutMs) throws Exception {
        long deadline = System.currentTimeMillis() + timeoutMs;
        int stable = 0;
        while (System.currentTimeMillis() < deadline) {
            // Poll the non-blocking runtime command (see runtimeSnapshot javadoc).
            StatusSnap s = runtimeSnapshot();
            boolean ok = "RUNNING".equals(s.status) && s.quiescent && s.pending == 0
                    && s.accepted >= 0 && s.accepted == s.applied && s.queue == 0;
            if (ok) {
                stable++;
                if (stable >= 3) {
                    // Confirm with one full status call; at quiescence the engine monitor is free
                    // (or nearly free), so this returns quickly and carries A/groups for callers.
                    StatusSnap full = statusSnapshot();
                    if ("RUNNING".equals(full.status) && full.quiescent && full.pending == 0
                            && full.accepted == full.applied && full.queue == 0) {
                        return full;
                    }
                    stable = 0;
                }
            } else {
                stable = 0;
            }
            Thread.sleep(60);
        }
        return statusSnapshot();
    }

    private static String snapLine(StatusSnap s) {
        if (s == null) return "null";
        return "status=" + s.status + " accepted=" + s.accepted + " applied=" + s.applied
                + " queue=" + s.queue + "/" + s.queueCap + " batches=" + s.batches
                + " overloads=" + s.overloads + " resyncs=" + s.resyncs + " lastApplyMs=" + s.lastApplyMs
                + " A=" + s.aCount + " groups=" + s.groups + " quiescent=" + s.quiescent
                + " pending=" + s.pending + " peakPending=" + s.peakPending + " enqueued=" + s.enqueued
                + " duplicates=" + s.duplicates + " flushes=" + s.flushes + " deferredTicks=" + s.deferredTicks
                + " coalescedSubmits=" + s.coalescedSubmits + " rejectedAttempts=" + s.rejectedAttempts
                + " retriedKeys=" + s.retriedKeys + " discarded=" + s.discarded + " slowEpisodes=" + s.slowEpisodes
                + " maxDeferMs=" + s.maxDeferMs + " avgDeferMs=" + s.avgDeferMs + " backlog=" + s.backlog;
    }

    // ------------------------------------------------------------------ tick monitor

    private long tickLastNanos = 0;
    private long tickIndex = 0;

    private void tickSample() {
        if (!tickRecording || tickOut == null) {
            tickLastNanos = System.nanoTime();
            return;
        }
        try {
            long now = System.nanoTime();
            long interval = tickLastNanos == 0 ? 0 : now - tickLastNanos;
            tickLastNanos = now;
            tickIndex++;
            double avg = Bukkit.getServer().getAverageTickTime();
            long[] times = Bukkit.getServer().getTickTimes();
            double last = (times != null && times.length > 0) ? times[0] / 1_000_000.0 : -1;
            double[] tps = Bukkit.getServer().getTPS();
            tickOut.println(csv(String.format(Locale.ROOT, "%.3f", (now - tickStartNanos) / 1e6),
                    String.valueOf(Bukkit.getCurrentTick()), String.format(Locale.ROOT, "%.3f", interval / 1e6),
                    String.format(Locale.ROOT, "%.3f", avg), String.format(Locale.ROOT, "%.3f", last),
                    String.format(Locale.ROOT, "%.2f", tps[0]), String.format(Locale.ROOT, "%.2f", tps[1]),
                    String.format(Locale.ROOT, "%.2f", tps[2])));
            if (tickIndex % 20 == 0) tickOut.flush();
        } catch (Throwable ignored) {
        }
    }

    private long tickStartNanos = 0;

    private void tickBegin() throws Exception {
        onMain(() -> {
            if (tickOut != null) {
                tickOut.flush();
                tickOut.close();
                tickOut = null;
            }
            tickOut = openCsv("tick.csv", "wall_ms,tick,interval_ms,avg_tick_ms,last_tick_ms,tps1,tps5,tps15");
            tickStartNanos = System.nanoTime();
            tickLastNanos = tickStartNanos;
            tickIndex = 0;
            tickRecording = true;
            return null;
        });
    }

    private void tickStop() {
        // main thread only
        if (tickRecording) {
            tickRecording = false;
            if (tickOut != null) {
                tickOut.flush();
                tickOut.close();
                tickOut = null;
            }
        }
    }

    // ------------------------------------------------------------------ geometry

    static final List<String> ALL_SHAPES = List.of("box5", "box8", "box10", "box12", "box16", "box18", "box32",
            "hall_x", "hall_y", "hall_z", "sphere9", "utube", "net4", "dumbbell",
            "shell64", "shell128", "shell200");

    static final class Shape {
        String name;
        List<int[]> barrier = new ArrayList<>();   // world coords
        List<int[]> plugs = new ArrayList<>();
        List<int[]> topSkin = new ArrayList<>();   // world coords, ordered
        int[] source;
        int[] topCenter;
        int interiorCells, barrierCells, plugCells, topSkinCells;
        int expectedGroups;
        int expectedA;
        int expectedSourceGroupSize;
        // box/shell column grid (for top-face toggle oracle)
        boolean grid;
        int gridW, gridH, gridX0, gridZ0; // world coords of first column / interior height
        int[] topGrid;     // topSkin index -> grid index (gx*gridW + gz)
        int[] gridToTop;   // grid index -> topSkin index
        int srcGrid;
        List<int[]> toggleOrder = new ArrayList<>(); // topSkin cells excluding the source column
        int[] toggleGrid;  // grid index for each toggleOrder entry
    }

    private static long dkey(int x, int y, int z) {
        return ((long) x << 42) | ((long) y << 21) | (long) z;
    }

    private static int dkx(long k) {
        return (int) (k >> 42);
    }

    private static int dky(long k) {
        return (int) ((k >> 21) & 0x1FFFFF);
    }

    private static int dkz(long k) {
        return (int) (k & 0x1FFFFF);
    }

    private static void box(Set<Long> s, int x1, int x2, int y1, int y2, int z1, int z2) {
        for (int x = x1; x <= x2; x++)
            for (int y = y1; y <= y2; y++)
                for (int z = z1; z <= z2; z++) s.add(dkey(x, y, z));
    }

    private static int[] domainSource(String name) {
        return switch (name) {
            case "box5" -> new int[]{5, 5, 5};
            case "box8" -> new int[]{6, 6, 6};
            case "box10" -> new int[]{7, 7, 7};
            case "box12" -> new int[]{8, 8, 8};
            case "box16" -> new int[]{10, 10, 10};
            case "box18" -> new int[]{11, 11, 11};
            case "box32" -> new int[]{18, 18, 18};
            case "shell64" -> new int[]{33, 33, 33};
            case "shell128" -> new int[]{65, 65, 65};
            case "shell200" -> new int[]{101, 101, 101};
            case "hall_x" -> new int[]{34, 6, 6};
            case "hall_y" -> new int[]{6, 34, 6};
            case "hall_z" -> new int[]{6, 6, 34};
            case "sphere9" -> new int[]{12, 12, 12};
            case "utube" -> new int[]{4, 16, 4};
            case "net4" -> new int[]{7, 6, 7};
            case "dumbbell" -> new int[]{8, 6, 8};
            default -> throw new IllegalArgumentException("unknown geometry " + name);
        };
    }

    private static int[] expectedCounts(String name) {
        // interior, barrier, topSkin, groups, A, sourceGroupSize
        return switch (name) {
            case "box5" -> new int[]{125, 150, 25, 1, 125, 125};
            case "box8" -> new int[]{512, 384, 64, 1, 512, 512};
            case "box10" -> new int[]{1000, 600, 100, 1, 1000, 1000};
            case "box12" -> new int[]{1728, 864, 144, 1, 1728, 1728};
            case "box16" -> new int[]{4096, 1536, 256, 1, 4096, 4096};
            case "box18" -> new int[]{5832, 1944, 324, 1, 5832, 5832};
            case "box32" -> new int[]{32768, 6144, 1024, 1, 32768, 32768};
            case "shell64" -> new int[]{238328, 23064, 3844, 1, 238328, 238328};
            case "shell128" -> new int[]{2000376, 95256, 15876, 1, 2000376, 2000376};
            case "shell200" -> new int[]{7762392, 235224, 39204, 1, 7762392, 7762392};
            case "hall_x", "hall_y", "hall_z" -> new int[]{3087, 1862, name.equals("hall_y") ? 49 : 441, 1, 3087, 3087};
            case "sphere9" -> new int[]{3071, 918, 253, 1, 3071, 3071};
            case "utube" -> new int[]{675, 912, 153, 1, 675, 675};
            case "net4" -> new int[]{2808, 2208, 504, 1, 2808, 2808};
            case "dumbbell" -> new int[]{1793, 1199, 275, 2, 1784, 892};
            default -> throw new IllegalArgumentException("unknown geometry " + name);
        };
    }

    private static Shape makeShape(String name) {
        Set<Long> in = new HashSet<>();
        Set<Long> plug = new HashSet<>();
        switch (name) {
            case "box5", "box8", "box10", "box12", "box16", "box18", "box32" -> {
                int n = Integer.parseInt(name.substring(3));
                box(in, 1, n, 1, n, 1, n);
            }
            case "shell64", "shell128", "shell200" -> {
                int n = Integer.parseInt(name.substring(5));
                box(in, 1, n - 2, 1, n - 2, 1, n - 2);
            }
            case "hall_x" -> box(in, 1, 63, 1, 7, 1, 7);
            case "hall_y" -> box(in, 1, 7, 1, 63, 1, 7);
            case "hall_z" -> box(in, 1, 7, 1, 7, 1, 63);
            case "sphere9" -> {
                for (int x = 0; x <= 20; x++)
                    for (int y = 0; y <= 20; y++)
                        for (int z = 0; z <= 20; z++) {
                            int dx = x - 10, dy = y - 10, dz = z - 10;
                            if (dx * dx + dy * dy + dz * dz <= 81) in.add(dkey(x, y, z));
                        }
            }
            case "utube" -> {
                box(in, 4, 6, 4, 30, 8, 10);
                box(in, 4, 30, 4, 6, 8, 10);
                box(in, 4, 30, 28, 30, 8, 10);
            }
            case "net4" -> {
                for (int cx : new int[]{8, 32})
                    for (int cz : new int[]{8, 32}) box(in, cx - 4, cx + 4, 5, 11, cz - 4, cz + 4);
                box(in, 13, 27, 7, 9, 7, 9);
                box(in, 31, 33, 7, 9, 13, 27);
                box(in, 13, 27, 7, 9, 31, 33);
                box(in, 7, 9, 7, 9, 13, 27);
            }
            case "dumbbell" -> {
                box(in, 4, 14, 5, 11, 4, 14);
                box(in, 26, 36, 5, 11, 4, 14);
                box(in, 15, 25, 7, 9, 7, 9);
                box(plug, 20, 20, 7, 9, 7, 9);
            }
            default -> throw new IllegalArgumentException("unknown geometry " + name);
        }

        Shape s = new Shape();
        s.name = name;
        s.interiorCells = in.size();
        s.plugCells = plug.size();

        // skin: every non-interior 6-neighbour of an interior cell
        Set<Long> skin = new HashSet<>();
        for (long k : in) {
            int x = dkx(k), y = dky(k), z = dkz(k);
            int[][] dirs = {{1, 0, 0}, {-1, 0, 0}, {0, 1, 0}, {0, -1, 0}, {0, 0, 1}, {0, 0, -1}};
            for (int[] d : dirs) {
                long nk = dkey(x + d[0], y + d[1], z + d[2]);
                if (!in.contains(nk)) skin.add(nk);
            }
        }

        int[] srcD = domainSource(name);
        s.source = new int[]{RX + srcD[0], RY + srcD[1], RZ + srcD[2]};

        int minX = Integer.MAX_VALUE, minY = Integer.MAX_VALUE, minZ = Integer.MAX_VALUE;
        int maxX = Integer.MIN_VALUE, maxY = Integer.MIN_VALUE, maxZ = Integer.MIN_VALUE;
        for (long k : in) {
            int x = dkx(k), y = dky(k), z = dkz(k);
            minX = Math.min(minX, x); maxX = Math.max(maxX, x);
            minY = Math.min(minY, y); maxY = Math.max(maxY, y);
            minZ = Math.min(minZ, z); maxZ = Math.max(maxZ, z);
        }
        // domain = design + offset, where region bbox = interior bbox expanded by 1 on every side
        // and region origin (2,2,2) in domain coords => offset = PAD - (min - 1) = 3 - min.
        final int ox = 3 - minX, oy = 3 - minY, oz = 3 - minZ;
        s.grid = name.startsWith("box") || name.startsWith("shell");
        if (s.grid) {
            s.gridH = maxY - minY + 1;
            s.gridW = maxX - minX + 1;
            s.gridX0 = RX + ox + minX;
            s.gridZ0 = RZ + oz + minZ;
            s.topGrid = new int[s.gridW * s.gridW];
            s.gridToTop = new int[s.gridW * s.gridW];
            Arrays.fill(s.gridToTop, -1);
        }

        // barrier = skin + plugs
        List<Long> barrierDesign = new ArrayList<>();
        for (long k : skin) barrierDesign.add(k);
        for (long k : plug) barrierDesign.add(k);
        barrierDesign.sort(Comparator.comparingLong((Long k) -> (long) dky(k)).thenComparingLong(k -> dkx(k)).thenComparingLong(k -> dkz(k)));

        for (long k : barrierDesign) {
            int wx = RX + ox + dkx(k), wy = RY + oy + dky(k), wz = RZ + oz + dkz(k);
            s.barrier.add(new int[]{wx, wy, wz});
            if (plug.contains(k)) s.plugs.add(new int[]{wx, wy, wz});
        }
        s.barrierCells = s.barrier.size();

        // top-facing skin cells: skin cells whose cell directly below is interior
        // (matches Geometry.java: every room/hall/corridor top contributes), ordered by
        // xz distance to source then x, z, y.
        List<int[]> top = new ArrayList<>();
        for (long k : skin) {
            int x = dkx(k), y = dky(k), z = dkz(k);
            if (in.contains(dkey(x, y - 1, z))) {
                top.add(new int[]{RX + ox + x, RY + oy + y, RZ + oz + z});
            }
        }
        final int fx = s.source[0], fz = s.source[2];
        top.sort(Comparator.comparingLong((int[] p) -> {
            long dx = p[0] - fx, dz = p[2] - fz;
            return dx * dx + dz * dz;
        }).thenComparingInt(p -> p[0]).thenComparingInt(p -> p[2]).thenComparingInt(p -> p[1]));
        s.topSkin = top;
        s.topSkinCells = top.size();
        s.topCenter = top.get(0);

        if (s.grid) {
            int W = s.gridW;
            int srcGx = s.source[0] - s.gridX0, srcGz = s.source[2] - s.gridZ0;
            s.srcGrid = srcGx * W + srcGz;
            for (int i = 0; i < top.size(); i++) {
                int[] p = top.get(i);
                int gx = p[0] - s.gridX0, gz = p[2] - s.gridZ0;
                if (gx < 0 || gx >= W || gz < 0 || gz >= W) throw new IllegalStateException(name + ": topSkin outside grid");
                int gi = gx * W + gz;
                s.topGrid[i] = gi;
                if (s.gridToTop[gi] != -1) throw new IllegalStateException(name + ": duplicate top column");
                s.gridToTop[gi] = i;
                if (gi != s.srcGrid) {
                    s.toggleOrder.add(p);
                }
            }
            s.toggleGrid = new int[s.toggleOrder.size()];
            for (int i = 0; i < s.toggleOrder.size(); i++) {
                int[] p = s.toggleOrder.get(i);
                s.toggleGrid[i] = (p[0] - s.gridX0) * W + (p[2] - s.gridZ0);
            }
        }

        int[] ec = expectedCounts(name);
        s.expectedGroups = ec[3];
        s.expectedA = ec[4];
        s.expectedSourceGroupSize = ec[5];
        if (s.interiorCells != ec[0] || s.barrierCells != ec[1] || s.topSkinCells != ec[2]) {
            throw new IllegalStateException(name + ": generated counts int=" + s.interiorCells + " barrier=" + s.barrierCells
                    + " top=" + s.topSkinCells + " do not match expected " + Arrays.toString(ec));
        }
        return s;
    }

    // ------------------------------------------------------------------ top-face oracle (box/shell only)

    static final class Expect {
        int totalA;
        int sealedGroups;
        int openGroups;
        int[] sealedSizes = new int[0];
        int[] openSizes = new int[0];
        boolean srcA;
        int srcVerdict; // 0=none, 1=SEALED, 2=OPEN
        int srcSize;
        boolean srcOpen;
    }

    private static Expect topOracle(Shape s, boolean[] colGlass) {
        int W = s.gridW;
        Expect e = new Expect();
        boolean[] visited = new boolean[W * W];
        List<Integer> sealed = new ArrayList<>();
        List<Integer> open = new ArrayList<>();
        int[] q = new int[W * W];
        for (int start = 0; start < W * W; start++) {
            if (!colGlass[start] || visited[start]) continue;
            int head = 0, tail = 0;
            q[tail++] = start;
            visited[start] = true;
            boolean isOpen = false;
            while (head < tail) {
                int c = q[head++];
                int gx = c / W, gz = c % W;
                int[][] nb = {{1, 0}, {-1, 0}, {0, 1}, {0, -1}};
                for (int[] d : nb) {
                    int nx = gx + d[0], nz = gz + d[1];
                    if (nx < 0 || nx >= W || nz < 0 || nz >= W) continue;
                    int nc = nx * W + nz;
                    if (!colGlass[nc]) {
                        isOpen = true;
                    } else if (!visited[nc]) {
                        visited[nc] = true;
                        q[tail++] = nc;
                    }
                }
            }
            int size = tail * s.gridH;
            e.totalA += size;
            if (isOpen) {
                open.add(size);
                e.openSizes = appendInt(e.openSizes, size);
            } else {
                sealed.add(size);
                e.sealedSizes = appendInt(e.sealedSizes, size);
            }
            if (colGlass[s.srcGrid]) {
                // determine whether the source cell is in this component: visited[srcGrid] only true for its own comp
            }
            // check source membership without relying on visited order: re-walk is overkill; mark via component id array
            // (we use a second simple pass below)
            if (containsComponent(s, colGlass, start, s.srcGrid, W, visited)) {
                e.srcA = true;
                e.srcVerdict = isOpen ? 2 : 1;
                e.srcSize = size;
                e.srcOpen = isOpen;
            }
        }
        e.sealedGroups = sealed.size();
        e.openGroups = open.size();
        Arrays.sort(e.sealedSizes);
        return e;
    }

    private static boolean containsComponent(Shape s, boolean[] colGlass, int start, int target, int W, boolean[] visited) {
        // Simple BFS from start; W<=198 so cost is tiny compared to engine work.
        boolean[] seen = new boolean[W * W];
        int[] q = new int[W * W];
        int head = 0, tail = 0;
        q[tail++] = start;
        seen[start] = true;
        while (head < tail) {
            int c = q[head++];
            if (c == target) return true;
            int gx = c / W, gz = c % W;
            int[][] nb = {{1, 0}, {-1, 0}, {0, 1}, {0, -1}};
            for (int[] d : nb) {
                int nx = gx + d[0], nz = gz + d[1];
                if (nx < 0 || nx >= W || nz < 0 || nz >= W) continue;
                int nc = nx * W + nz;
                if (colGlass[nc] && !seen[nc]) {
                    seen[nc] = true;
                    q[tail++] = nc;
                }
            }
        }
        return false;
    }

    private static int[] appendInt(int[] a, int v) {
        int[] b = Arrays.copyOf(a, a.length + 1);
        b[a.length] = v;
        return b;
    }

    /** Returns null when the observed state matches the oracle, else a mismatch description. */
    private static String checkOracle(Shape s, Expect e, StatusSnap snap, List<GroupInfo> groups, SealQueryResult q) {
        StringBuilder bad = new StringBuilder();
        if (snap == null) return "no status snapshot";
        if (snap.aCount != e.totalA) bad.append("airCount=").append(snap.aCount).append(" expected=").append(e.totalA).append("; ");
        List<Integer> obsSealed = new ArrayList<>();
        List<Integer> obsOpen = new ArrayList<>();
        for (GroupInfo g : groups) {
            if (g.verdict() == SealVerdict.SEALED) obsSealed.add(g.size());
            else if (g.verdict() == SealVerdict.OPEN) obsOpen.add(g.size());
            else bad.append("group ").append(g.id()).append(" verdict=").append(g.verdict()).append("; ");
        }
        Collections.sort(obsSealed);
        List<Integer> expSealed = new ArrayList<>();
        for (int v : e.sealedSizes) expSealed.add(v);
        Collections.sort(expSealed);
        if (!obsSealed.equals(expSealed)) bad.append("sealedGroups=").append(obsSealed).append(" expected=").append(expSealed).append("; ");
        Collections.sort(obsOpen);
        int[] expOpenSorted = Arrays.copyOf(e.openSizes, e.openSizes.length);
        Arrays.sort(expOpenSorted);
        List<Integer> expOpenList = new ArrayList<>();
        for (int v : expOpenSorted) expOpenList.add(v);
        if (obsOpen.size() != e.openGroups) bad.append("openGroups=").append(obsOpen.size()).append(" expected=").append(e.openGroups).append(" obsSizes=").append(obsOpen).append("; ");
        else if (!obsOpen.equals(expOpenList)) bad.append("openGroupSizes=").append(obsOpen).append(" expected=").append(expOpenList).append("; ");
        if (q != null) {
            if (e.srcA) {
                if (e.srcVerdict == 1) {
                    if (q.verdict() != SealVerdict.SEALED) bad.append("srcVerdict=").append(q.verdict()).append(" expected=SEALED; ");
                    if (q.groupSize() != e.srcSize) bad.append("srcGroupSize=").append(q.groupSize()).append(" expected=").append(e.srcSize).append("; ");
                    if (!q.a()) bad.append("src.a=false expected true; ");
                } else if (e.srcVerdict == 2) {
                    if (q.verdict() != SealVerdict.OPEN) bad.append("srcVerdict=").append(q.verdict()).append(" expected=OPEN; ");
                    if (q.a() != e.srcA) bad.append("src.a=").append(q.a()).append(" expected=").append(e.srcA).append("; ");
                    if (q.a()) {
                        if (q.groupSize() != e.srcSize) bad.append("srcGroupSize=").append(q.groupSize()).append(" expected=").append(e.srcSize).append("; ");
                    } else if (q.groupSize() != 0 && q.groupSize() != e.srcSize) {
                        bad.append("srcGroupSize=").append(q.groupSize()).append(" expected=0|").append(e.srcSize).append("; ");
                    }
                }
            } else {
                if (q.a()) bad.append("src.a=true expected false; ");
            }
        }
        return bad.length() == 0 ? null : bad.toString();
    }

    // ------------------------------------------------------------------ ensure empty / clear

    private boolean isTrackedEmpty() {
        return worldGlass.isEmpty() && worldStone.isEmpty();
    }

    private void ensureEmpty() throws Exception {
        if (isTrackedEmpty()) return;
        getLogger().info("SBStress ensureEmpty: clearing " + worldGlass.size() + " glass, " + worldStone.size() + " stone");
        clearAll();
    }

    private void clearAll() throws Exception {
        List<int[]> cells = new ArrayList<>();
        synchronized (worldGlass) {
            for (long k : worldGlass) cells.add(unkey(k));
        }
        synchronized (worldStone) {
            for (long k : worldStone) cells.add(unkey(k));
        }
        if (cells.isEmpty()) return;
        long rev = api.revision();
        EditResult er = editAndNotify(cells, false);
        long wait = waitRevision(rev, 120000);
        StatusSnap s = waitDrained(120000);
        getLogger().info("SBStress clearAll: cells=" + cells.size() + " editMs=" + f(er.editNs / 1e6)
                + " notifyMs=" + f(er.notifyNs / 1e6) + " waitMs=" + f(wait / 1e6) + " " + snapLine(s));
        if (wait < 0) throw new IllegalStateException("clearAll: revision did not advance");
        if (!isTrackedEmpty()) throw new IllegalStateException("clearAll: tracked set not empty");
        if (s == null || s.aCount != 0 || s.groups != 0) throw new IllegalStateException("clearAll: not empty: " + snapLine(s));
    }

    private static int[] unkey(long k) {
        int x = (int) (k >> 38);
        int z = (int) ((k >> 12) & 0x3FFFFFF);
        int y = (int) (k & 0xFFF);
        if (x >= 1 << 25) x -= 1 << 26;
        if (z >= 1 << 25) z -= 1 << 26;
        if (y >= 1 << 11) y -= 1 << 12;
        return new int[]{x, y, z};
    }

    // ------------------------------------------------------------------ bench

    private void runBench(List<String> names, int cycles, int batchK) throws Exception {
        ensureEmpty();
        tickBegin();
        PrintWriter out = openCsv("bench.csv",
                "shape,phase,cycle,k,edit_ms,notify_ms,wait_ms,total_ms,rev_before,rev_after,verdict,sealed,groups_n,group_size,a,air_count,barrier_cells,interior_cells,top_glass_cols,note");
        long runStart = System.nanoTime();
        int checked = 0;
        List<String> failed = new ArrayList<>();
        try {
            for (String name : names) {
                Shape s = makeShape(name);
                getLogger().info("SBStress bench start: " + name + " interior=" + s.interiorCells + " barrier=" + s.barrierCells + " topSkin=" + s.topSkinCells);
                try {
                    if (!isTrackedEmpty()) ensureEmpty();
                    runBenchShape(s, out, cycles, batchK);
                    checked++;
                } catch (Throwable t) {
                    out.println(csv(name, "error", "-1", "-1", "-1", "-1", "-1", "-1", "-1", "-1", "ERROR", "false", "-1", "-1", "false", "-1", "-1", "-1", "-1", String.valueOf(t)));
                    out.flush();
                    getLogger().severe("SBStress bench shape " + name + " failed: " + t);
                    failed.add(name);
                    t.printStackTrace();
                    try {
                        ensureEmpty();
                    } catch (Throwable ignored) {
                    }
                }
            }
        } finally {
            out.flush();
            out.close();
    }
        StatusSnap end = statusSnapshot();
        getLogger().info("SBStress bench done: shapes=" + checked + "/" + names.size() + " failed=" + failed + " elapsedMs="
                + ((System.nanoTime() - runStart) / 1_000_000L) + " " + snapLine(end));
        if (!failed.isEmpty()) throw new IllegalStateException("bench shapes failed: " + failed);
    }

    private void runBenchShape(Shape s, PrintWriter out, int cycles, int batchK) throws Exception {
        // ---- baseline
        long r0 = api.revision();
        EditResult b = editAndNotify(s.barrier, true);
        long w = waitRevision(r0, 180000);
        SealQueryResult q = freshQuery(s.source);
        List<GroupInfo> gs = api.groups();
        RegionInfo ri = regionInfo();
        boolean ok = w >= 0 && q.verdict() == SealVerdict.SEALED && ri != null && ri.airCount() == s.expectedA
                && gs.size() == s.expectedGroups && q.groupSize() == s.expectedSourceGroupSize;
        String note = "baseline ok=" + ok + " expected(groups=" + s.expectedGroups + ",A=" + s.expectedA + ",srcSize=" + s.expectedSourceGroupSize + ")"
                + (ri != null ? " air=" + ri.airCount() + " rgroups=" + ri.groupCount() : "");
        out.println(csv(s.name, "baseline", "0", "0", f(b.editNs / 1e6), f(b.notifyNs / 1e6), f(w / 1e6),
                f((b.editNs + b.notifyNs + Math.max(w, 0)) / 1e6), String.valueOf(r0), String.valueOf(api.revision()),
                q.verdict().name(), String.valueOf(q.isSealed()), String.valueOf(gs.size()), String.valueOf(q.groupSize()),
                String.valueOf(q.a()), String.valueOf(ri == null ? -1 : ri.airCount()), String.valueOf(s.barrierCells),
                String.valueOf(s.interiorCells), String.valueOf(s.topSkinCells), note));
        out.flush();
        if (w < 0) throw new IllegalStateException(s.name + ": baseline wait timeout");
        if (!ok) throw new IllegalStateException(s.name + ": baseline mismatch: " + note + " verdict=" + q.verdict() + " srcSize=" + q.groupSize() + " groups=" + gs.size());

        // ---- single-block toggle at topCenter (open then close)
        for (int c = 1; c <= cycles; c++) {
            r0 = api.revision();
            EditResult eo = editAndNotify(List.of(s.topCenter), false);
            long wo = waitRevision(r0, 60000);
            SealQueryResult qo = freshQuery(s.source);
            List<GroupInfo> go = api.groups();
            RegionInfo ro = regionInfo();
            boolean okO = wo >= 0 && qo.verdict() == SealVerdict.OPEN && !qo.a();
            out.println(csv(s.name, "toggle_open", String.valueOf(c), "1", f(eo.editNs / 1e6), f(eo.notifyNs / 1e6), f(wo / 1e6),
                    f((eo.editNs + eo.notifyNs + Math.max(wo, 0)) / 1e6), String.valueOf(r0), String.valueOf(api.revision()),
                    qo.verdict().name(), String.valueOf(qo.isSealed()), String.valueOf(go.size()), String.valueOf(qo.groupSize()),
                    String.valueOf(qo.a()), String.valueOf(ro == null ? -1 : ro.airCount()), String.valueOf(s.barrierCells),
                    String.valueOf(s.interiorCells), "-1", "open ok=" + okO));
            r0 = api.revision();
            EditResult ec = editAndNotify(List.of(s.topCenter), true);
            long wc = waitRevision(r0, 120000);
            SealQueryResult qc = freshQuery(s.source);
            List<GroupInfo> gc = api.groups();
            RegionInfo rc = regionInfo();
            boolean okC = wc >= 0 && qc.verdict() == SealVerdict.SEALED && qc.groupSize() == s.expectedSourceGroupSize
                    && rc != null && rc.airCount() == s.expectedA && gc.size() == s.expectedGroups;
            out.println(csv(s.name, "toggle_close", String.valueOf(c), "1", f(ec.editNs / 1e6), f(ec.notifyNs / 1e6), f(wc / 1e6),
                    f((ec.editNs + ec.notifyNs + Math.max(wc, 0)) / 1e6), String.valueOf(r0), String.valueOf(api.revision()),
                    qc.verdict().name(), String.valueOf(qc.isSealed()), String.valueOf(gc.size()), String.valueOf(qc.groupSize()),
                    String.valueOf(qc.a()), String.valueOf(rc == null ? -1 : rc.airCount()), String.valueOf(s.barrierCells),
                    String.valueOf(s.interiorCells), "-1", "close ok=" + okC));
            out.flush();
            if (wo < 0 || wc < 0) throw new IllegalStateException(s.name + ": toggle wait timeout c=" + c);
            if (!okC) throw new IllegalStateException(s.name + ": toggle_close mismatch c=" + c + " verdict=" + qc.verdict()
                    + " srcSize=" + qc.groupSize() + " air=" + (rc == null ? -1 : rc.airCount()) + " groups=" + gc.size());
        }

        // ---- batch open/restore top-skin cells
        int k = Math.min(batchK, s.topSkin.size());
        List<int[]> batch = new ArrayList<>(s.topSkin.subList(0, k));
        r0 = api.revision();
        EditResult bo = editAndNotify(batch, false);
        long wbo = waitRevision(r0, 120000);
        SealQueryResult qbo = freshQuery(s.source);
        List<GroupInfo> gbo = api.groups();
        RegionInfo rbo = regionInfo();
        boolean okBO = wbo >= 0 && qbo.verdict() == SealVerdict.OPEN && !qbo.a();
        out.println(csv(s.name, "batch_open", "1", String.valueOf(k), f(bo.editNs / 1e6), f(bo.notifyNs / 1e6), f(wbo / 1e6),
                f((bo.editNs + bo.notifyNs + Math.max(wbo, 0)) / 1e6), String.valueOf(r0), String.valueOf(api.revision()),
                qbo.verdict().name(), String.valueOf(qbo.isSealed()), String.valueOf(gbo.size()), String.valueOf(qbo.groupSize()),
                String.valueOf(qbo.a()), String.valueOf(rbo == null ? -1 : rbo.airCount()), String.valueOf(s.barrierCells),
                String.valueOf(s.interiorCells), "-1", "batch open K=" + k + " ok=" + okBO));
        r0 = api.revision();
        EditResult br = editAndNotify(batch, true);
        long wbr = waitRevision(r0, 120000);
        SealQueryResult qbr = freshQuery(s.source);
        List<GroupInfo> gbr = api.groups();
        RegionInfo rbr = regionInfo();
        boolean okBR = wbr >= 0 && qbr.verdict() == SealVerdict.SEALED && qbr.groupSize() == s.expectedSourceGroupSize
                && rbr != null && rbr.airCount() == s.expectedA && gbr.size() == s.expectedGroups;
        out.println(csv(s.name, "batch_restore", "1", String.valueOf(k), f(br.editNs / 1e6), f(br.notifyNs / 1e6), f(wbr / 1e6),
                f((br.editNs + br.notifyNs + Math.max(wbr, 0)) / 1e6), String.valueOf(r0), String.valueOf(api.revision()),
                qbr.verdict().name(), String.valueOf(qbr.isSealed()), String.valueOf(gbr.size()), String.valueOf(qbr.groupSize()),
                String.valueOf(qbr.a()), String.valueOf(rbr == null ? -1 : rbr.airCount()), String.valueOf(s.barrierCells),
                String.valueOf(s.interiorCells), "-1", "batch restore K=" + k + " ok=" + okBR));
        out.flush();
        if (wbo < 0 || wbr < 0) throw new IllegalStateException(s.name + ": batch wait timeout");
        if (!okBR) throw new IllegalStateException(s.name + ": batch_restore mismatch verdict=" + qbr.verdict() + " srcSize=" + qbr.groupSize()
                + " air=" + (rbr == null ? -1 : rbr.airCount()) + " groups=" + gbr.size());

        // ---- dumbbell plug merge/split
        if (!s.plugs.isEmpty()) {
            int pc = Math.min(cycles, 5);
            for (int c = 1; c <= pc; c++) {
                r0 = api.revision();
                EditResult po = editAndNotify(s.plugs, false);
                long wpo = waitRevision(r0, 60000);
                SealQueryResult qpo = freshQuery(s.source);
                List<GroupInfo> gpo = api.groups();
                RegionInfo rpo = regionInfo();
                // Removing the 9 plug barriers makes those cells passable and star-closed again, so the
                // merged group contains the full interior (1793 = 1784 baseline A + 9 former plug cells).
                boolean okPO = wpo >= 0 && qpo.verdict() == SealVerdict.SEALED && qpo.groupSize() == s.interiorCells && gpo.size() == 1
                        && rpo != null && rpo.airCount() == s.interiorCells;
                out.println(csv(s.name, "plug_open", String.valueOf(c), String.valueOf(s.plugs.size()), f(po.editNs / 1e6), f(po.notifyNs / 1e6),
                        f(wpo / 1e6), f((po.editNs + po.notifyNs + Math.max(wpo, 0)) / 1e6), String.valueOf(r0), String.valueOf(api.revision()),
                        qpo.verdict().name(), String.valueOf(qpo.isSealed()), String.valueOf(gpo.size()), String.valueOf(qpo.groupSize()),
                        String.valueOf(qpo.a()), String.valueOf(rpo == null ? -1 : rpo.airCount()), String.valueOf(s.barrierCells),
                        String.valueOf(s.interiorCells), "-1", "plug merged groups=1 ok=" + okPO));
                r0 = api.revision();
                EditResult pr = editAndNotify(s.plugs, true);
                long wpr = waitRevision(r0, 60000);
                SealQueryResult qpr = freshQuery(s.source);
                List<GroupInfo> gpr = api.groups();
                RegionInfo rpr = regionInfo();
                boolean okPR = wpr >= 0 && qpr.verdict() == SealVerdict.SEALED && qpr.groupSize() == s.expectedSourceGroupSize
                        && gpr.size() == s.expectedGroups && rpr != null && rpr.airCount() == s.expectedA;
                out.println(csv(s.name, "plug_close", String.valueOf(c), String.valueOf(s.plugs.size()), f(pr.editNs / 1e6), f(pr.notifyNs / 1e6),
                        f(wpr / 1e6), f((pr.editNs + pr.notifyNs + Math.max(wpr, 0)) / 1e6), String.valueOf(r0), String.valueOf(api.revision()),
                        qpr.verdict().name(), String.valueOf(qpr.isSealed()), String.valueOf(gpr.size()), String.valueOf(qpr.groupSize()),
                        String.valueOf(qpr.a()), String.valueOf(rpr == null ? -1 : rpr.airCount()), String.valueOf(s.barrierCells),
                        String.valueOf(s.interiorCells), "-1", "plug split groups=" + gpr.size() + " ok=" + okPR));
                out.flush();
                if (wpo < 0 || wpr < 0) throw new IllegalStateException(s.name + ": plug wait timeout c=" + c);
                if (!okPO || !okPR) throw new IllegalStateException(s.name + ": plug mismatch c=" + c + " openOk=" + okPO + " closeOk=" + okPR
                        + " sizes=" + gpo.size() + "/" + gpr.size());
            }
        }

        // ---- clear geometry
        List<int[]> all = new ArrayList<>(s.barrier);
        r0 = api.revision();
        EditResult ce = editAndNotify(all, false);
        long wcl = waitRevision(r0, 180000);
        StatusSnap cs = waitDrained(60000);
        SealQueryResult qcl = freshQuery(s.source);
        List<GroupInfo> gcl = api.groups();
        RegionInfo rcl = regionInfo();
        boolean okCL = wcl >= 0 && cs != null && cs.aCount == 0 && cs.groups == 0 && qcl.verdict() != SealVerdict.SEALED
                && gcl.isEmpty() && (rcl == null || rcl.airCount() == 0) && isTrackedEmpty();
        out.println(csv(s.name, "clear", "0", "0", f(ce.editNs / 1e6), f(ce.notifyNs / 1e6), f(wcl < 0 ? -1 : wcl / 1e6),
                f((ce.editNs + ce.notifyNs + Math.max(wcl, 0)) / 1e6), String.valueOf(r0), String.valueOf(api.revision()),
                qcl.verdict().name(), String.valueOf(qcl.isSealed()), String.valueOf(gcl.size()), String.valueOf(qcl.groupSize()),
                String.valueOf(qcl.a()), String.valueOf(rcl == null ? -1 : rcl.airCount()), String.valueOf(s.barrierCells),
                String.valueOf(s.interiorCells), "-1", "clear ok=" + okCL + " tracked=" + worldGlass.size()));
        out.flush();
        if (!okCL) throw new IllegalStateException(s.name + ": clear mismatch " + snapLine(cs) + " verdict=" + qcl.verdict());
        getLogger().info("SBStress bench shape done: " + s.name);
    }

    // ------------------------------------------------------------------ kbatch (calibration)

    private void runKBatch(String shape, int[] ks, int cycles) throws Exception {
        Shape s = makeShape(shape);
        if (!s.grid) throw new IllegalArgumentException("kbatch requires a box/shell shape");
        ensureEmpty();
        tickBegin();
        PrintWriter out = openCsv("kbatch.csv",
                "shape,phase,cycle,k,edit_ms,notify_ms,wait_ms,total_ms,rev_before,rev_after,verdict,sealed,groups_n,group_size,a,air_count,barrier_cells,interior_cells,top_glass_cols,note");
        try {
            // baseline
            long r0 = api.revision();
            EditResult b = editAndNotify(s.barrier, true);
            long w = waitRevision(r0, 180000);
            SealQueryResult q = freshQuery(s.source);
            List<GroupInfo> gs = api.groups();
            RegionInfo ri = regionInfo();
            boolean ok = w >= 0 && q.verdict() == SealVerdict.SEALED && ri != null && ri.airCount() == s.expectedA;
            out.println(csv(shape, "baseline", "0", "0", f(b.editNs / 1e6), f(b.notifyNs / 1e6), f(w / 1e6),
                    f((b.editNs + b.notifyNs + Math.max(w, 0)) / 1e6), String.valueOf(r0), String.valueOf(api.revision()),
                    q.verdict().name(), String.valueOf(q.isSealed()), String.valueOf(gs.size()), String.valueOf(q.groupSize()),
                    String.valueOf(q.a()), String.valueOf(ri == null ? -1 : ri.airCount()), String.valueOf(s.barrierCells),
                    String.valueOf(s.interiorCells), "-1", "baseline ok=" + ok));
            out.flush();
            if (!ok) throw new IllegalStateException("kbatch baseline mismatch");
            boolean[] colGlass = new boolean[s.gridW * s.gridW];
            Arrays.fill(colGlass, true);
            int ptr = 0;
            for (int cyc = 1; cyc <= cycles; cyc++) {
                for (int kk : ks) {
                    int k = Math.min(kk, s.toggleOrder.size());
                    List<int[]> batch = new ArrayList<>(k);
                    for (int i = 0; i < k; i++) {
                        int pos = (ptr + i) % s.toggleOrder.size();
                        batch.add(s.toggleOrder.get(pos));
                    }
                    // open
                    r0 = api.revision();
                    EditResult eo = editAndNotify(batch, false);
                    long wo = waitRevision(r0, 120000);
                    for (int i = 0; i < k; i++) colGlass[s.toggleGrid[(ptr + i) % s.toggleOrder.size()]] = false;
                    SealQueryResult qo = freshQuery(s.source);
                    List<GroupInfo> go = api.groups();
                    RegionInfo ro = regionInfo();
                    StatusSnap s1 = statusSnapshot();
                    Expect eoExp = topOracle(s, colGlass);
                    String oo = checkOracle(s, eoExp, s1, go, qo);
                    out.println(csv(shape, "open", String.valueOf(cyc), String.valueOf(k), f(eo.editNs / 1e6), f(eo.notifyNs / 1e6), f(wo / 1e6),
                            f((eo.editNs + eo.notifyNs + Math.max(wo, 0)) / 1e6), String.valueOf(r0), String.valueOf(api.revision()),
                            qo.verdict().name(), String.valueOf(qo.isSealed()), String.valueOf(go.size()), String.valueOf(qo.groupSize()),
                            String.valueOf(qo.a()), String.valueOf(ro == null ? -1 : ro.airCount()), String.valueOf(s.barrierCells),
                            String.valueOf(s.interiorCells), "-1", "open oracle=" + (oo == null ? "OK" : oo) + " expectedA=" + eoExp.totalA
                            + " lastApplyMs=" + (s1 == null ? -1 : s1.lastApplyMs)));
                    // close
                    r0 = api.revision();
                    EditResult ec = editAndNotify(batch, true);
                    long wc = waitRevision(r0, 120000);
                    for (int i = 0; i < k; i++) colGlass[s.toggleGrid[(ptr + i) % s.toggleOrder.size()]] = true;
                    SealQueryResult qc = freshQuery(s.source);
                    List<GroupInfo> gc = api.groups();
                    RegionInfo rc = regionInfo();
                    StatusSnap s2 = statusSnapshot();
                    Expect ecExp = topOracle(s, colGlass);
                    String oc = checkOracle(s, ecExp, s2, gc, qc);
                    out.println(csv(shape, "close", String.valueOf(cyc), String.valueOf(k), f(ec.editNs / 1e6), f(ec.notifyNs / 1e6), f(wc / 1e6),
                            f((ec.editNs + ec.notifyNs + Math.max(wc, 0)) / 1e6), String.valueOf(r0), String.valueOf(api.revision()),
                            qc.verdict().name(), String.valueOf(qc.isSealed()), String.valueOf(gc.size()), String.valueOf(qc.groupSize()),
                            String.valueOf(qc.a()), String.valueOf(rc == null ? -1 : rc.airCount()), String.valueOf(s.barrierCells),
                            String.valueOf(s.interiorCells), "-1", "close oracle=" + (oc == null ? "OK" : oc) + " expectedA=" + ecExp.totalA
                            + " lastApplyMs=" + (s2 == null ? -1 : s2.lastApplyMs)));
                    out.flush();
                    ptr = (ptr + k) % s.toggleOrder.size();
                    if (wo < 0 || wc < 0) throw new IllegalStateException("kbatch wait timeout k=" + kk);
                    getLogger().info("SBStress kbatch " + shape + " K=" + k + " openWait=" + f(wo / 1e6) + " closeWait=" + f(wc / 1e6));
                }
            }
        } finally {
            out.flush();
            out.close();
        }
        // leave world SEALED; verification of empty happens via clear/ensureEmpty later
        StatusSnap end = waitDrained(30000);
        getLogger().info("SBStress kbatch done " + shape + " " + snapLine(end));
    }

    // ------------------------------------------------------------------ heavy (paced repeated heavy ops)

    private void runHeavy(String shape, int seconds, int k) throws Exception {
        Shape s = makeShape(shape);
        if (!s.grid) throw new IllegalArgumentException("heavy requires a box/shell shape");
        k = Math.min(k, s.toggleOrder.size());
        ensureEmpty();
        tickBegin();
        PrintWriter out = openCsv("heavy.csv",
                "shape,phase,cycle,k,edit_ms,notify_ms,wait_ms,total_ms,rev_before,rev_after,verdict,sealed,groups_n,group_size,a,air_count,top_glass_cols,oracle_ok,note");
        int cycles = 0;
        long totalOps = 0;
        long[] openWaits = new long[0];
        long[] closeWaits = new long[0];
        boolean[] colGlass = new boolean[s.gridW * s.gridW];
        Arrays.fill(colGlass, true);
        try {
            // baseline
            long r0 = api.revision();
            EditResult b = editAndNotify(s.barrier, true);
            long w = waitRevision(r0, 180000);
            SealQueryResult q = freshQuery(s.source);
            List<GroupInfo> gs = api.groups();
            RegionInfo ri = regionInfo();
            boolean ok = w >= 0 && q.verdict() == SealVerdict.SEALED && ri != null && ri.airCount() == s.expectedA && gs.size() == s.expectedGroups;
            out.println(csv(shape, "baseline", "0", "0", f(b.editNs / 1e6), f(b.notifyNs / 1e6), f(w / 1e6),
                    f((b.editNs + b.notifyNs + Math.max(w, 0)) / 1e6), String.valueOf(r0), String.valueOf(api.revision()),
                    q.verdict().name(), String.valueOf(q.isSealed()), String.valueOf(gs.size()), String.valueOf(q.groupSize()),
                    String.valueOf(q.a()), String.valueOf(ri == null ? -1 : ri.airCount()), "-1", String.valueOf(ok),
                    "baseline ok=" + ok));
            out.flush();
            if (!ok) throw new IllegalStateException("heavy baseline mismatch");
            long deadline = System.nanoTime() + seconds * 1_000_000_000L;
            int ptr = 0;
            while (System.nanoTime() < deadline && !stopRequested) {
                cycles++;
                // open K columns
                List<int[]> batch = new ArrayList<>(k);
                for (int i = 0; i < k; i++) batch.add(s.toggleOrder.get((ptr + i) % s.toggleOrder.size()));
                r0 = api.revision();
                EditResult eo = editAndNotify(batch, false);
                long wo = waitRevision(r0, 120000);
                for (int i = 0; i < k; i++) colGlass[s.toggleGrid[(ptr + i) % s.toggleOrder.size()]] = false;
                SealQueryResult qo = freshQuery(s.source);
                List<GroupInfo> go = api.groups();
                RegionInfo ro = regionInfo();
                StatusSnap s1 = statusSnapshot();
                Expect xo = topOracle(s, colGlass);
                String oo = checkOracle(s, xo, s1, go, qo);
                out.println(csv(shape, "open", String.valueOf(cycles), String.valueOf(k), f(eo.editNs / 1e6), f(eo.notifyNs / 1e6), f(wo / 1e6),
                        f((eo.editNs + eo.notifyNs + Math.max(wo, 0)) / 1e6), String.valueOf(r0), String.valueOf(api.revision()),
                        qo.verdict().name(), String.valueOf(qo.isSealed()), String.valueOf(go.size()), String.valueOf(qo.groupSize()),
                        String.valueOf(qo.a()), String.valueOf(ro == null ? -1 : ro.airCount()), String.valueOf(countTrue(colGlass)),
                        String.valueOf(oo == null), "open oracle=" + (oo == null ? "OK" : oo) + " expectedA=" + xo.totalA
                        + " lastApplyMs=" + (s1 == null ? -1 : s1.lastApplyMs) + " batches=" + (s1 == null ? -1 : s1.batches)));
                // close same K columns
                r0 = api.revision();
                EditResult ec = editAndNotify(batch, true);
                long wc = waitRevision(r0, 120000);
                for (int i = 0; i < k; i++) colGlass[s.toggleGrid[(ptr + i) % s.toggleOrder.size()]] = true;
                SealQueryResult qc = freshQuery(s.source);
                List<GroupInfo> gc = api.groups();
                RegionInfo rc = regionInfo();
                StatusSnap s2 = statusSnapshot();
                Expect xc = topOracle(s, colGlass);
                String oc = checkOracle(s, xc, s2, gc, qc);
                out.println(csv(shape, "close", String.valueOf(cycles), String.valueOf(k), f(ec.editNs / 1e6), f(ec.notifyNs / 1e6), f(wc / 1e6),
                        f((ec.editNs + ec.notifyNs + Math.max(wc, 0)) / 1e6), String.valueOf(r0), String.valueOf(api.revision()),
                        qc.verdict().name(), String.valueOf(qc.isSealed()), String.valueOf(gc.size()), String.valueOf(qc.groupSize()),
                        String.valueOf(qc.a()), String.valueOf(rc == null ? -1 : rc.airCount()), String.valueOf(countTrue(colGlass)),
                        String.valueOf(oc == null), "close oracle=" + (oc == null ? "OK" : oc) + " expectedA=" + xc.totalA
                        + " lastApplyMs=" + (s2 == null ? -1 : s2.lastApplyMs) + " batches=" + (s2 == null ? -1 : s2.batches)));
                out.flush();
                openWaits = appendLong(openWaits, wo);
                closeWaits = appendLong(closeWaits, wc);
                totalOps += 2;
                ptr = (ptr + k) % s.toggleOrder.size();
                if (wo < 0 || wc < 0) throw new IllegalStateException("heavy wait timeout cycle=" + cycles);
                if (oo != null || oc != null) throw new IllegalStateException("heavy oracle mismatch cycle=" + cycles + " open=" + oo + " close=" + oc);
            }
        } finally {
            out.flush();
            out.close();
        }
        StatusSnap end = waitDrained(30000);
        java.util.Arrays.sort(openWaits);
        java.util.Arrays.sort(closeWaits);
        String summary = "shape=" + shape + " seconds=" + seconds + " k=" + k + " cycles=" + cycles + " ops=" + totalOps
                + "\nopenWaitMs[p50=" + f(pct(openWaits, .5)) + " p95=" + f(pct(openWaits, .95)) + " p99=" + f(pct(openWaits, .99))
                + " min=" + f(openWaits.length == 0 ? 0 : openWaits[0] / 1e6) + " max=" + f(openWaits.length == 0 ? 0 : openWaits[openWaits.length - 1] / 1e6) + "]"
                + "\ncloseWaitMs[p50=" + f(pct(closeWaits, .5)) + " p95=" + f(pct(closeWaits, .95)) + " p99=" + f(pct(closeWaits, .99))
                + " min=" + f(closeWaits.length == 0 ? 0 : closeWaits[0] / 1e6) + " max=" + f(closeWaits.length == 0 ? 0 : closeWaits[closeWaits.length - 1] / 1e6) + "]"
                + "\nend: " + snapLine(end) + "\n";
        Files.writeString(dataDir.resolve("heavy-summary.txt"), summary, StandardCharsets.UTF_8);
        getLogger().info("SBStress heavy done: " + summary.replace('\n', ' '));
    }

    private static long[] appendLong(long[] a, long v) {
        long[] b = Arrays.copyOf(a, a.length + 1);
        b[a.length] = v;
        return b;
    }

    private static int countTrue(boolean[] a) {
        int n = 0;
        for (boolean b : a) if (b) n++;
        return n;
    }

    private static double pct(long[] sorted, double p) {
        if (sorted.length == 0) return -1;
        int idx = (int) Math.ceil(p * sorted.length) - 1;
        if (idx < 0) idx = 0;
        if (idx >= sorted.length) idx = sorted.length - 1;
        return sorted[idx] / 1e6;
    }

    // ------------------------------------------------------------------ flood / pauseflood

    private void runFlood(String shape, int seconds, int k, boolean pause) throws Exception {
        Shape s = makeShape(shape);
        if (!s.grid) throw new IllegalArgumentException("flood requires a box/shell shape");
        k = Math.min(k, s.toggleOrder.size());
        ensureEmpty();
        tickBegin();
        long baseR0 = api.revision();
        EditResult base = editAndNotify(s.barrier, true);
        long baseWait = waitRevision(baseR0, 180000);
        SealQueryResult baseQ = freshQuery(s.source);
        RegionInfo baseRi = regionInfo();
        boolean baseOk = baseWait >= 0 && baseQ.verdict() == SealVerdict.SEALED && baseRi != null && baseRi.airCount() == s.expectedA;
        getLogger().info("SBStress flood baseline built: editMs=" + f(base.editNs / 1e6) + " notifyMs=" + f(base.notifyNs / 1e6)
                + " waitMs=" + f(baseWait / 1e6) + " ok=" + baseOk);
        if (!baseOk) throw new IllegalStateException("flood baseline mismatch");

        StatusSnap pre = statusSnapshot();
        boolean[] colGlass = new boolean[s.gridW * s.gridW];
        Arrays.fill(colGlass, true);
        loopCells = s.toggleOrder;
        loopGridIdx = s.toggleGrid;
        loopGlass = colGlass;
        loopK = k;
        loopPtr = 0;
        loopOps = 0;
        loopEdits = 0;
        loopStop = false;
        loopError = null;
        loopDone = new CountDownLatch(1);
        String csvName = pause ? "pauseflood.csv" : "flood.csv";
        PrintWriter out = openCsv(csvName,
                "op,tick_wall_ms,edit_ms,notify_ms,cells,rev_before,rev_after_notify,top_glass_cols");
        loopOut = out;

        if (pause) {
            onMain(() -> {
                Bukkit.dispatchCommand(Bukkit.getConsoleSender(), "starbeam runtime pause");
                return null;
            });
            Thread.sleep(200);
        }
        StatusSnap atStart = statusSnapshot();
        long loopStart = System.nanoTime();
        loopStartNanosField = loopStart;
        loopDeadlineNanos = System.nanoTime() + seconds * 1_000_000_000L;
        loopActive = true;
        final boolean pauseMode = pause;
        final long startTick = onMain(() -> (long) Bukkit.getServer().getCurrentTick());
        onMain(() -> {
            loopTask = Bukkit.getScheduler().runTaskTimer(this, this::loopTick, 1L, 1L);
            return null;
        });
        boolean finished = loopDone.await(seconds + 180L, TimeUnit.SECONDS);
        long loopEnd = System.nanoTime();
        if (!finished) {
            loopStop = true;
            onMain(() -> {
                if (loopTask != null) {
                    loopTask.cancel();
                    loopTask = null;
                }
                return null;
            });
            throw new IllegalStateException("flood loop did not finish in time");
        }
        onMain(() -> {
            loopActive = false;
            if (loopTask != null) {
                try {
                    loopTask.cancel();
                } catch (Throwable ignored) {
                }
                loopTask = null;
            }
            loopOut.flush();
            loopOut.close();
            loopOut = null;
            return null;
        });
        if (loopError != null) throw new IllegalStateException("flood loop error", loopError);
        long loopMs = (loopEnd - loopStart) / 1_000_000L;
        int ops = loopOps;
        long edits = loopEdits;

        StatusSnap mid = null;
        long resumeAt = 0;
        long pauseMidMs = 0;
        if (pause) {
            // Let the deferred flush attempts run while the worker is paused so deferredTicks grows.
            Thread.sleep(1500);
            mid = statusSnapshot();
            pauseMidMs = (System.nanoTime() - loopEnd) / 1_000_000L;
            onMain(() -> {
                Bukkit.dispatchCommand(Bukkit.getConsoleSender(), "starbeam runtime resume");
                return null;
            });
            resumeAt = System.nanoTime();
        }
        StatusSnap drained = waitDrained(240000);
        long drainMs = (System.nanoTime() - (pause ? resumeAt : loopEnd)) / 1_000_000L;
        // verification: oracle from final column state
        Thread.sleep(100);
        SealQueryResult q = freshQuery(s.source);
        List<GroupInfo> gs = api.groups();
        StatusSnap fin = statusSnapshot();
        Expect exp = topOracle(s, colGlass);
        String bad = checkOracle(s, exp, fin, gs, q);
        boolean oracleOk = bad == null;

        StringBuilder sb = new StringBuilder();
        sb.append("mode=").append(pause ? "pauseflood" : "flood").append(" shape=").append(shape)
                .append(" seconds=").append(seconds).append(" k=").append(k)
                .append(" startTick=").append(startTick).append(" endTick=")
                .append(onMain(() -> (long) Bukkit.getServer().getCurrentTick())).append('\n');
        sb.append("baseline: editMs=").append(f(base.editNs / 1e6)).append(" notifyMs=").append(f(base.notifyNs / 1e6))
                .append(" waitMs=").append(f(baseWait / 1e6)).append(" air=").append(baseRi.airCount()).append('\n');
        sb.append("pre: ").append(snapLine(pre)).append('\n');
        sb.append("atStart: ").append(snapLine(atStart)).append('\n');
        sb.append("loop: ops=").append(ops).append(" edits=").append(edits).append(" loopMs=").append(loopMs).append('\n');
        if (pause) {
            sb.append("pausedMid(pauseMidMs=").append(pauseMidMs).append("): ").append(snapLine(mid)).append('\n');
        }
        sb.append("drainMs=").append(drainMs).append(" drained: ").append(snapLine(drained)).append('\n');
        sb.append("final: ").append(snapLine(fin)).append('\n');
        sb.append("oracle: ").append(oracleOk ? "OK" : ("FAIL " + bad)).append(" expectedA=").append(exp.totalA)
                .append(" sealedGroups=").append(exp.sealedGroups).append(" openGroups=").append(exp.openGroups)
                .append(" srcVerdict=").append(exp.srcVerdict == 1 ? "SEALED" : exp.srcVerdict == 2 ? "OPEN" : "NONE")
                .append(" srcSize=").append(exp.srcSize).append('\n');
        sb.append("observed: verdict=").append(q.verdict()).append(" sealed=").append(q.isSealed()).append(" a=").append(q.a())
                .append(" groupSize=").append(q.groupSize()).append(" groups=").append(gs.size()).append('\n');
        Files.writeString(dataDir.resolve(pause ? "pauseflood-summary.txt" : "flood-summary.txt"), sb.toString(), StandardCharsets.UTF_8);
        getLogger().info("SBStress " + (pause ? "pauseflood" : "flood") + " done: " + sb.toString().replace('\n', ' '));
        if (!oracleOk) throw new IllegalStateException("flood oracle mismatch: " + bad);
        if (drained == null || !"RUNNING".equals(drained.status) || drained.pending != 0 || drained.accepted != drained.applied) {
            throw new IllegalStateException("flood did not drain cleanly: " + snapLine(drained));
        }
        // Leave world in the verified mixed state; the orchestrator runs auditdeep and then calls repair.
    }

    private void loopTick() {
        if (!loopActive || loopStop) {
            if (loopTask != null) {
                loopTask.cancel();
                loopTask = null;
            }
            loopActive = false;
            if (loopDone != null) loopDone.countDown();
            return;
        }
        try {
            long now = System.nanoTime();
            int k = loopK;
            List<int[]> cells = loopCells;
            int n = cells.size();
            List<Location> locs = new ArrayList<>(k);
            for (int i = 0; i < k; i++) {
                int pos = (loopPtr + i) % n;
                int[] p = cells.get(pos);
                Block block = world.getBlockAt(p[0], p[1], p[2]);
                boolean isGlass = block.getType() == Material.GLASS;
                block.setBlockData(isGlass ? AIR : GLASS, false);
                long key = key(p);
                if (isGlass) worldGlass.remove(key);
                else worldGlass.add(key);
                loopGlass[loopGridIdx[pos]] = !isGlass;
                locs.add(new Location(world, p[0], p[1], p[2]));
            }
            long t1 = System.nanoTime();
            long rev = api.revision();
            api.notifyBlocksChanged(locs);
            long t2 = System.nanoTime();
            loopOps++;
            loopEdits += k;
            loopPtr = (loopPtr + k) % n;
            if (loopOut != null) {
                loopOut.println(csv(String.valueOf(loopOps), String.format(Locale.ROOT, "%.3f", (t1 - loopStartNanos()) / 1e6),
                        f((t1 - now) / 1e6), f((t2 - t1) / 1e6), String.valueOf(k), String.valueOf(rev),
                        String.valueOf(api.revision()), String.valueOf(countTrue(loopGlass))));
                if (loopOps % 10 == 0) loopOut.flush();
            }
            if (now >= loopDeadlineNanos || loopStop) {
                loopActive = false;
                if (loopTask != null) {
                    loopTask.cancel();
                    loopTask = null;
                }
                if (loopDone != null) loopDone.countDown();
            }
        } catch (Throwable t) {
            loopError = t;
            loopActive = false;
            if (loopTask != null) {
                try {
                    loopTask.cancel();
                } catch (Throwable ignored) {
                }
                loopTask = null;
            }
            if (loopDone != null) loopDone.countDown();
        }
    }

    private long loopStartNanos() {
        return loopStartNanosField;
    }

    private long loopStartNanosField = 0;

    // ------------------------------------------------------------------ repair / clear

    private CommandSender captureProxy(List<String> captured, CountDownLatch done, String marker) {
        return (CommandSender) Proxy.newProxyInstance(CommandSender.class.getClassLoader(),
                new Class<?>[]{CommandSender.class}, (p, m, a) -> {
                    String n = m.getName();
                    if (n.equals("sendMessage")) {
                        if (a != null && a.length > 0) {
                            if (a[0] instanceof String) {
                                String s = (String) a[0];
                                captured.add(s);
                                if (marker != null && s.contains(marker) && done != null) done.countDown();
                            } else if (a[0] instanceof String[]) {
                                for (String s : (String[]) a[0]) {
                                    captured.add(s);
                                    if (marker != null && s.contains(marker) && done != null) done.countDown();
                                }
                            }
                        }
                        return null;
                    }
                    if (n.equals("getName")) return "SBStressCapture";
                    if (n.equals("getServer")) return Bukkit.getServer();
                    if (n.equals("spigot")) return Bukkit.getConsoleSender().spigot();
                    if (n.equals("toString")) return "SBStressCapture";
                    if (n.equals("hashCode")) return System.identityHashCode(p);
                    if (n.equals("equals")) return p == a[0];
                    if (n.equals("isOp")) return true;
                    if (n.equals("hasPermission")) return true;
                    if (n.equals("isPermissionSet")) return false;
                    try {
                        return m.invoke(Bukkit.getConsoleSender(), a);
                    } catch (InvocationTargetException e) {
                        throw e.getCause();
                    }
                });
    }

    /**
     * Run the now-asynchronous /starbeam auditdeep and capture its result through a proxy sender.
     * While it runs on the async pool, poll /starbeam status every 100 ms from the worker (main
     * thread is free) and record the RCON-equivalent call latency -> auditdeep-status.csv.  This is
     * the live proof that auditdeep no longer blocks the main thread and that status stays
     * responsive during a 7.76M-A deep audit.
     */
    private void runAuditDeep(String label) throws Exception {
        tickBegin();
        List<String> captured = Collections.synchronizedList(new ArrayList<>());
        CountDownLatch done = new CountDownLatch(1);
        long t0 = System.nanoTime();
        onMain(() -> {
            CommandSender proxy = captureProxy(captured, done, "auditDeep");
            Bukkit.dispatchCommand(proxy, "starbeam auditdeep");
            return null;
        });
        PrintWriter out = openCsv("auditdeep-status.csv",
                "wall_ms,call_ms,status,accepted,applied,queue,pending,quiescent,a_count,groups");
        long deadline = System.currentTimeMillis() + 240000;
        List<Long> calls = new ArrayList<>();
        int polls = 0;
        while (done.getCount() > 0 && System.currentTimeMillis() < deadline) {
            long c0 = System.nanoTime();
            StatusSnap s = statusSnapshot();
            long cms = (System.nanoTime() - c0) / 1_000_000L;
            calls.add(cms);
            polls++;
            out.println(csv(String.format(Locale.ROOT, "%.1f", (System.nanoTime() - t0) / 1e6), String.valueOf(cms),
                    s.status, String.valueOf(s.accepted), String.valueOf(s.applied), String.valueOf(s.queue),
                    String.valueOf(s.pending), String.valueOf(s.quiescent), String.valueOf(s.aCount), String.valueOf(s.groups)));
            out.flush();
            Thread.sleep(100);
        }
        out.flush();
        out.close();
        long durMs = (System.nanoTime() - t0) / 1_000_000L;
        boolean got = done.getCount() == 0;
        Thread.sleep(120);
        String joined = String.join("\n", new ArrayList<>(captured));
        boolean ok = joined.contains("auditDeep") && joined.contains("verify=OK") && joined.contains("partitionVsBfsOracle=MATCH");
        Collections.sort(calls);
        long p50 = calls.isEmpty() ? -1 : calls.get(calls.size() / 2);
        long p95 = calls.isEmpty() ? -1 : calls.get(Math.min(calls.size() - 1, (int) Math.ceil(calls.size() * 0.95) - 1));
        long max = calls.isEmpty() ? -1 : calls.get(calls.size() - 1);
        String txt = "label=" + label + " completed=" + got + " wallMs=" + durMs + " polls=" + polls
                + " statusCallMs[p50=" + p50 + " p95=" + p95 + " max=" + max + "]\n" + joined + "\n";
        Files.writeString(dataDir.resolve("auditdeep.txt"), txt, StandardCharsets.UTF_8);
        getLogger().info("SBStress auditdeep: " + txt.replace('\n', ' '));
        if (!got) throw new IllegalStateException("auditdeep did not return within 240s");
        if (!ok) throw new IllegalStateException("auditdeep result not OK: " + joined);
    }

    /**
     * Re-closes every top-skin hole of a box/shell shape (sets all top-skin cells to GLASS), drains,
     * and verifies the fully SEALED state via query + groups + airCount. Used after a flood run that
     * left the room in a verified mixed/open state.
     */
    private void runRepair(String shape) throws Exception {
        Shape s = makeShape(shape);
        if (!s.grid) throw new IllegalArgumentException("repair requires a box/shell shape");
        tickBegin();
        // Only top-skin cells that are currently AIR need an edit; if every top cell is already
        // GLASS there is nothing to submit (an empty diff would not advance the revision).
        List<int[]> holes = onMain(() -> {
            List<int[]> out = new ArrayList<>();
            for (int[] p : s.topSkin) {
                if (world.getBlockAt(p[0], p[1], p[2]).getType() != Material.GLASS) out.add(p);
            }
            return out;
        });
        if (holes.isEmpty()) {
            StatusSnap dr = waitDrained(60000);
            SealQueryResult q0 = freshQuery(s.source);
            List<GroupInfo> g0 = api.groups();
            boolean ok0 = dr != null && dr.aCount == s.expectedA && dr.groups == s.expectedGroups
                    && q0.verdict() == SealVerdict.SEALED && q0.groupSize() == s.expectedSourceGroupSize && g0.size() == s.expectedGroups;
            String txt = "repair shape=" + shape + " noHoles=true drained: " + snapLine(dr) + " observed: verdict=" + q0.verdict()
                    + " srcSize=" + q0.groupSize() + " groups=" + g0.size() + " repairOk=" + ok0 + "\n";
            Files.writeString(dataDir.resolve("repair.txt"), txt, StandardCharsets.UTF_8);
            getLogger().info("SBStress repair: " + txt.replace('\n', ' '));
            if (!ok0) throw new IllegalStateException("repair (no holes) mismatch: " + snapLine(dr));
            return;
        }
        long r0 = api.revision();
        EditResult er = editAndNotify(holes, true);
        long w = waitRevision(r0, 180000);
        StatusSnap drained = waitDrained(180000);
        SealQueryResult q = freshQuery(s.source);
        List<GroupInfo> gs = api.groups();
        RegionInfo ri = regionInfo();
        boolean ok = w >= 0 && drained != null && drained.aCount == s.expectedA && drained.groups == s.expectedGroups
                && q.verdict() == SealVerdict.SEALED && q.groupSize() == s.expectedSourceGroupSize && gs.size() == s.expectedGroups;
        StringBuilder sb = new StringBuilder();
        sb.append("repair shape=").append(shape).append(" holes=").append(holes.size()).append(" topSkin=").append(s.topSkinCells)
                .append(" editMs=").append(f(er.editNs / 1e6)).append(" notifyMs=").append(f(er.notifyNs / 1e6))
                .append(" waitMs=").append(f(w / 1e6)).append('\n');
        sb.append("drained: ").append(snapLine(drained)).append('\n');
        sb.append("observed: verdict=").append(q.verdict()).append(" srcSize=").append(q.groupSize()).append(" a=").append(q.a())
                .append(" groups=").append(gs.size()).append(" air=").append(ri == null ? -1 : ri.airCount())
                .append(" repairOk=").append(ok).append('\n');
        Files.writeString(dataDir.resolve("repair.txt"), sb.toString(), StandardCharsets.UTF_8);
        getLogger().info("SBStress repair: " + sb.toString().replace('\n', ' '));
        if (!ok) throw new IllegalStateException("repair mismatch: " + snapLine(drained) + " verdict=" + q.verdict()
                + " srcSize=" + q.groupSize() + " groups=" + gs.size());
    }

    private void runClear() throws Exception {
        clearAll();
        StatusSnap s = statusSnapshot();
        Files.writeString(dataDir.resolve("clear.txt"), "cleared tracked glass=" + worldGlass.size() + " " + snapLine(s) + "\n", StandardCharsets.UTF_8);
    }

    // ------------------------------------------------------------------ step (incremental build/destroy)

    private void runStep(String shape, String axisArg, String mode) throws Exception {
        Shape s = makeShape(shape);
        String axis = axisArg;
        if (axis == null || axis.equalsIgnoreCase("auto")) {
            int spanX = 0, spanY = 0, spanZ = 0;
            for (int[] p : s.barrier) {
                spanX = Math.max(spanX, p[0]); spanY = Math.max(spanY, p[1]); spanZ = Math.max(spanZ, p[2]);
            }
            // default: y for box/shell/sphere; x for hall_x/utube; y for hall_y; z for hall_z; x for net4/dumbbell
            axis = switch (shape) {
                case "hall_x", "utube", "net4", "dumbbell" -> "x";
                case "hall_y" -> "y";
                case "hall_z" -> "z";
                default -> "y";
            };
        }
        final int ai = axis.equalsIgnoreCase("x") ? 0 : axis.equalsIgnoreCase("y") ? 1 : axis.equalsIgnoreCase("z") ? 2 : -1;
        if (ai < 0) throw new IllegalArgumentException("axis must be x|y|z|auto");
        ensureEmpty();
        tickBegin();
        boolean burst = mode.equalsIgnoreCase("burst");
        final String shapeF = shape;
        final String axisF = axis;
        PrintWriter out = openCsv("step-" + shape + ".csv",
                "shape,phase,step,axis,cells_slice,cum_barrier,edit_ms,notify_ms,wait_ms,total_ms,rev_before,rev_after,verdict,sealed,groups_n,group_size,a,air_count,note");
        // group barrier cells by slice coordinate (world axis)
        java.util.TreeMap<Integer, List<int[]>> layers = new java.util.TreeMap<>();
        for (int[] p : s.barrier) {
            layers.computeIfAbsent(p[ai], k -> new ArrayList<>()).add(p);
        }
        for (List<int[]> l : layers.values()) {
            l.sort(Comparator.<int[]>comparingInt(p -> p[0]).thenComparingInt(p -> p[1]).thenComparingInt(p -> p[2]));
        }
        List<Integer> order = new ArrayList<>(layers.keySet());
        long runT0 = System.nanoTime();
        try {
            // ---------- build
            int cum = 0;
            int step = 0;
            if (!burst) {
                for (int layerKey : order) {
                    if (stopRequested) throw new IllegalStateException("stop requested");
                    step++;
                    List<int[]> cells = layers.get(layerKey);
                    cum += cells.size();
                    long r0 = api.revision();
                    EditResult er = editAndNotify(cells, true);
                    long w = waitRevision(r0, 180000);
                    SealQueryResult q = freshQuery(s.source);
                    List<GroupInfo> gs = api.groups();
                    RegionInfo ri = regionInfo();
                    out.println(csv(shape, "build", String.valueOf(step), axis, String.valueOf(cells.size()), String.valueOf(cum),
                            f(er.editNs / 1e6), f(er.notifyNs / 1e6), f(w < 0 ? -1 : w / 1e6),
                            f((er.editNs + er.notifyNs + Math.max(w, 0)) / 1e6), String.valueOf(r0), String.valueOf(api.revision()),
                            q.verdict().name(), String.valueOf(q.isSealed()), String.valueOf(gs.size()), String.valueOf(q.groupSize()),
                            String.valueOf(q.a()), String.valueOf(ri == null ? -1 : ri.airCount()),
                            "layer=" + layerKey + " waitOk=" + (w >= 0)));
                    if (step % 8 == 0) out.flush();
                    if (w < 0) throw new IllegalStateException("step build wait timeout layer=" + layerKey);
                }
            } else {
                // burst: one layer per tick, notify each tick without waiting; then drain.
                final List<Integer> oKeys = order;
                CountDownLatch done = new CountDownLatch(1);
                final int[] stepH = {0};
                final int[] cumH = {0};
                final long[] revH = {api.revision()};
                final long[] burstStart = {System.nanoTime()};
                final Throwable[] errH = {null};
                final BukkitTask[] taskH = {null};
                final PrintWriter outF = out;
                onMain(() -> {
                    taskH[0] = Bukkit.getScheduler().runTaskTimer(this, () -> {
                        try {
                            if (stopRequested || stepH[0] >= oKeys.size()) {
                                taskH[0].cancel();
                                done.countDown();
                                return;
                            }
                            int layerKey = oKeys.get(stepH[0]);
                            List<int[]> cells = layers.get(layerKey);
                            long t0 = System.nanoTime();
                            setBlocksMain(cells, true);
                            long t1 = System.nanoTime();
                            api.notifyBlocksChanged(locsOf(cells));
                            long t2 = System.nanoTime();
                            stepH[0]++;
                            cumH[0] += cells.size();
                            outF.println(csv(shapeF, "build_burst", String.valueOf(stepH[0]), axisF, String.valueOf(cells.size()),
                                    String.valueOf(cumH[0]), f((t1 - t0) / 1e6), f((t2 - t1) / 1e6), "-1", "-1",
                                    String.valueOf(revH[0]), String.valueOf(api.revision()), "-", "false", "-1", "-1", "-1", "-1",
                                    "layer=" + layerKey));
                            if (stepH[0] >= oKeys.size()) {
                                taskH[0].cancel();
                                done.countDown();
                            }
                        } catch (Throwable t) {
                            errH[0] = t;
                            try {
                                taskH[0].cancel();
                            } catch (Throwable ignored) {
                            }
                            done.countDown();
                        }
                    }, 1L, 1L);
                    return null;
                });
                if (!done.await(300, TimeUnit.SECONDS)) throw new IllegalStateException("step burst build timed out");
                if (errH[0] != null) throw new IllegalStateException("step burst build error", errH[0]);
                long burstMs = (System.nanoTime() - burstStart[0]) / 1_000_000L;
                StatusSnap dr = waitDrained(180000);
                SealQueryResult q = freshQuery(s.source);
                List<GroupInfo> gs = api.groups();
                updateBurstDone(out, shape, "build_burst_end", burstMs, layers.size(), s.barrierCells, dr, q, gs);
            }
            out.flush();
            // ---------- final build verification
            StatusSnap fin = waitDrained(60000);
            SealQueryResult qf = freshQuery(s.source);
            List<GroupInfo> gf = api.groups();
            RegionInfo rif = regionInfo();
            boolean buildOk = fin != null && fin.aCount == s.expectedA && fin.groups == s.expectedGroups
                    && qf.verdict() == SealVerdict.SEALED && qf.groupSize() == s.expectedSourceGroupSize
                    && gf.size() == s.expectedGroups;
            Files.writeString(dataDir.resolve("step-" + shape + "-build.txt"),
                    "phase=build status=" + snapLine(fin) + " verdict=" + qf.verdict() + " srcSize=" + qf.groupSize()
                            + " groups=" + gf.size() + " buildOk=" + buildOk + "\n", StandardCharsets.UTF_8);
            if (!buildOk) throw new IllegalStateException("step build final mismatch: " + snapLine(fin) + " verdict=" + qf.verdict()
                    + " srcSize=" + qf.groupSize() + " groups=" + gf.size());
            getLogger().info("SBStress step " + shape + " build complete ok=" + buildOk + " elapsedMs=" + ((System.nanoTime() - runT0) / 1_000_000L));

            // ---------- destroy (reverse layer order)
            List<Integer> revOrder = new ArrayList<>(order);
            Collections.reverse(revOrder);
            cum = s.barrierCells;
            step = 0;
            if (!burst) {
                for (int layerKey : revOrder) {
                    if (stopRequested) throw new IllegalStateException("stop requested");
                    step++;
                    List<int[]> cells = layers.get(layerKey);
                    cum -= cells.size();
                    long r0 = api.revision();
                    EditResult er = editAndNotify(cells, false);
                    long w = waitRevision(r0, 180000);
                    SealQueryResult q = freshQuery(s.source);
                    List<GroupInfo> gs = api.groups();
                    RegionInfo ri = regionInfo();
                    out.println(csv(shape, "destroy", String.valueOf(step), axis, String.valueOf(cells.size()), String.valueOf(cum),
                            f(er.editNs / 1e6), f(er.notifyNs / 1e6), f(w < 0 ? -1 : w / 1e6),
                            f((er.editNs + er.notifyNs + Math.max(w, 0)) / 1e6), String.valueOf(r0), String.valueOf(api.revision()),
                            q.verdict().name(), String.valueOf(q.isSealed()), String.valueOf(gs.size()), String.valueOf(q.groupSize()),
                            String.valueOf(q.a()), String.valueOf(ri == null ? -1 : ri.airCount()),
                            "layer=" + layerKey + " waitOk=" + (w >= 0)));
                    if (step % 8 == 0) out.flush();
                    if (w < 0) throw new IllegalStateException("step destroy wait timeout layer=" + layerKey);
                }
            } else {
                final List<Integer> oKeys = revOrder;
                CountDownLatch done = new CountDownLatch(1);
                final int[] stepH = {0};
                final int[] cumH = {s.barrierCells};
                final long[] burstStart = {System.nanoTime()};
                final Throwable[] errH = {null};
                final BukkitTask[] taskH = {null};
                final PrintWriter outF = out;
                onMain(() -> {
                    taskH[0] = Bukkit.getScheduler().runTaskTimer(this, () -> {
                        try {
                            if (stopRequested || stepH[0] >= oKeys.size()) {
                                taskH[0].cancel();
                                done.countDown();
                                return;
                            }
                            int layerKey = oKeys.get(stepH[0]);
                            List<int[]> cells = layers.get(layerKey);
                            long t0 = System.nanoTime();
                            setBlocksMain(cells, false);
                            long t1 = System.nanoTime();
                            api.notifyBlocksChanged(locsOf(cells));
                            long t2 = System.nanoTime();
                            stepH[0]++;
                            cumH[0] -= cells.size();
                            outF.println(csv(shapeF, "destroy_burst", String.valueOf(stepH[0]), axisF, String.valueOf(cells.size()),
                                    String.valueOf(cumH[0]), f((t1 - t0) / 1e6), f((t2 - t1) / 1e6), "-1", "-1",
                                    "-1", String.valueOf(api.revision()), "-", "false", "-1", "-1", "-1", "-1", "layer=" + layerKey));
                            if (stepH[0] >= oKeys.size()) {
                                taskH[0].cancel();
                                done.countDown();
                            }
                        } catch (Throwable t) {
                            errH[0] = t;
                            try {
                                taskH[0].cancel();
                            } catch (Throwable ignored) {
                            }
                            done.countDown();
                        }
                    }, 1L, 1L);
                    return null;
                });
                if (!done.await(300, TimeUnit.SECONDS)) throw new IllegalStateException("step burst destroy timed out");
                if (errH[0] != null) throw new IllegalStateException("step burst destroy error", errH[0]);
                long burstMs = (System.nanoTime() - burstStart[0]) / 1_000_000L;
                StatusSnap dr = waitDrained(180000);
                SealQueryResult q = freshQuery(s.source);
                List<GroupInfo> gs = api.groups();
                updateBurstDone(out, shape, "destroy_burst_end", burstMs, layers.size(), 0, dr, q, gs);
            }
            out.flush();
            StatusSnap end = waitDrained(60000);
            SealQueryResult qe = freshQuery(s.source);
            List<GroupInfo> ge = api.groups();
            boolean clearOk = end != null && end.aCount == 0 && end.groups == 0 && ge.isEmpty() && isTrackedEmpty()
                    && qe.verdict() != SealVerdict.SEALED;
            Files.writeString(dataDir.resolve("step-" + shape + "-destroy.txt"),
                    "phase=destroy status=" + snapLine(end) + " verdict=" + qe.verdict() + " groups=" + ge.size()
                            + " clearOk=" + clearOk + " trackedGlass=" + worldGlass.size() + "\n", StandardCharsets.UTF_8);
            if (!clearOk) throw new IllegalStateException("step destroy final not empty: " + snapLine(end) + " groups=" + ge.size()
                    + " tracked=" + worldGlass.size());
            getLogger().info("SBStress step " + shape + " done ok elapsedMs=" + ((System.nanoTime() - runT0) / 1_000_000L));
        } finally {
            out.flush();
            out.close();
        }
    }

    private void updateBurstDone(PrintWriter out, String shape, String phase, long burstMs, int layers, int cum,
                                 StatusSnap dr, SealQueryResult q, List<GroupInfo> gs) {
        out.println(csv(shape, phase, String.valueOf(layers), "-", "-", String.valueOf(cum), "-", "-", "-",
                String.valueOf(burstMs), "-", String.valueOf(api.revision()), q.verdict().name(), String.valueOf(q.isSealed()),
                String.valueOf(gs.size()), String.valueOf(q.groupSize()), String.valueOf(q.a()),
                String.valueOf(dr == null ? -1 : dr.aCount),
                "burstMs=" + burstMs + " drained=" + (dr != null && "RUNNING".equals(dr.status) && dr.quiescent && dr.pending == 0)
                        + " " + snapLine(dr)));
        out.flush();
    }

    // ------------------------------------------------------------------ wall (single-block build inside sealed host)

    private void runWall(int wArg, String host, boolean teardown) throws Exception {
        Shape hs = makeShape(host);
        if (!hs.grid) throw new IllegalArgumentException("wall host must be a box/shell shape");
        int W = hs.gridW;
        if (wArg <= 0) wArg = W;
        int Ww = Math.min(wArg, W);
        // interior world bounds of host
        int minX = Integer.MAX_VALUE, maxX = Integer.MIN_VALUE, minY = Integer.MAX_VALUE, maxY = Integer.MIN_VALUE,
                minZ = Integer.MAX_VALUE, maxZ = Integer.MIN_VALUE;
        // recover from barrier cells: host interior is the grid range; recompute interior span from shape name
        // For box/shell the interior is [gridX0 .. gridX0+gridW-1] x [minY..maxY] x [gridZ0 .. gridZ0+gridW-1].
        int[] srcD = domainSource(host);
        int[] ec = expectedCounts(host);
        int height = (int) Math.round(Math.cbrt((double) ec[0])); // interior cells = H^3 for box/shell
        // gridX0/gridZ0 are world coords of the first interior column; gridW = interior width; height = H
        int ix0 = hs.gridX0, iz0 = hs.gridZ0;
        int iy0 = hs.source[1] - (srcD[1] - 2) + 1; // interior design min y is 1 -> world RY+3
        int ay = iy0 + height - 1;
        // wall plane slightly right of the middle so the source (center) stays in the left room
        int wx = ix0 + W / 2;
        // wall cells: (wx, y, z) for y in iy0..iy0+H-1, z in iz0..iz0+W-1
        List<int[]> wallCells = new ArrayList<>(height * W);
        for (int y = iy0; y <= ay; y++) {
            for (int z = iz0; z < iz0 + W; z++) {
                wallCells.add(new int[]{wx, y, z});
            }
        }
        int wallCount = wallCells.size();
        int leftLayers = wx - ix0;
        int rightLayers = (ix0 + W - 1) - wx;
        long leftSize = (long) leftLayers * height * W;
        long rightSize = (long) rightLayers * height * W;
        // source is in room A (left side) for our mid-wall choice
        boolean srcLeft = hs.source[0] < wx;
        long srcExpected = srcLeft ? leftSize : rightSize;
        getLogger().info("SBStress wall: host=" + host + " W=" + W + " height=" + height + " wallX=" + wx
                + " cells=" + wallCount + " left=" + leftSize + " right=" + rightSize + " srcExpected=" + srcExpected + " teardown=" + teardown);

        ensureEmpty();
        tickBegin();
        PrintWriter out = openCsv("wall.csv",
                "idx,phase,x,y,z,edit_us,notify_us,wait_ms,rev_before,rev_after,verdict,sealed,group_size,a,air_count,groups_n,note");
        long tStart = System.nanoTime();
        try {
            // ---- build host baseline (shell/box)
            long r0 = api.revision();
            EditResult hb = editAndNotify(hs.barrier, true);
            long hw = waitRevision(r0, 180000);
            SealQueryResult hq = freshQuery(hs.source);
            RegionInfo hri = regionInfo();
            boolean hOk = hw >= 0 && hq.verdict() == SealVerdict.SEALED && hri != null && hri.airCount() == hs.expectedA;
            out.println(csv("0", "host_baseline", "-", "-", "-", f(hb.editNs / 1e3), f(hb.notifyNs / 1e3), f(hw / 1e6),
                    String.valueOf(r0), String.valueOf(api.revision()), hq.verdict().name(), String.valueOf(hq.isSealed()),
                    String.valueOf(hq.groupSize()), String.valueOf(hq.a()), String.valueOf(hri == null ? -1 : hri.airCount()),
                    String.valueOf(hs.expectedGroups), "host=" + host + " editMs=" + f(hb.editNs / 1e6) + " notifyMs=" + f(hb.notifyNs / 1e6)
                            + " waitMs=" + f(hw / 1e6) + " ok=" + hOk));
            out.flush();
            if (!hOk) throw new IllegalStateException("wall host baseline mismatch: " + snapLine(null));

            // ---- build wall one block per operation, waiting for the applied revision each time
            long[] waits = new long[0];
            long buildStart = System.nanoTime();
            for (int i = 0; i < wallCount; i++) {
                if (stopRequested) throw new IllegalStateException("stop requested");
                int[] p = wallCells.get(i);
                long rb = api.revision();
                long t0 = System.nanoTime();
                EditResult er = editAndNotify(List.of(p), true);
                long w = waitRevision(rb, 30000);
                if (w < 0) throw new IllegalStateException("wall wait timeout idx=" + i + " at " + Arrays.toString(p));
                long rr = api.revision();
                SealQueryResult q = freshQuery(hs.source);
                waits = appendLong(waits, w);
                int idx = i + 1;
                // expected A before the closing block: hostA - idx for all blocks before the last; after last: srcExpected
                long expA = idx < wallCount ? hs.expectedA - idx : srcExpected;
                String note = "expA=" + expA + " elapsedMs=" + ((System.nanoTime() - buildStart) / 1_000_000L)
                        + (idx == wallCount ? " CLOSING_BLOCK" : "");
                out.println(csv(String.valueOf(idx), "build", String.valueOf(p[0]), String.valueOf(p[1]), String.valueOf(p[2]),
                        f(er.editNs / 1e3), f(er.notifyNs / 1e3), f(w / 1e6), String.valueOf(rb), String.valueOf(rr),
                        q.verdict().name(), String.valueOf(q.isSealed()), String.valueOf(q.groupSize()), String.valueOf(q.a()),
                        "-1", "-1", note));
                if (idx % 16 == 0 || idx == wallCount) out.flush();
                if (idx % 1000 == 0) getLogger().info("SBStress wall progress " + idx + "/" + wallCount + " avgWaitMs=" + f((System.nanoTime() - buildStart) / 1e6 / idx));
            }
            out.flush();
            long buildMs = (System.nanoTime() - buildStart) / 1_000_000L;
            StatusSnap fb = waitDrained(60000);
            SealQueryResult qb = freshQuery(hs.source);
            List<GroupInfo> gb = api.groups();
            RegionInfo rib = regionInfo();
            boolean wallOk = fb != null && fb.aCount == hs.expectedA - wallCount && fb.groups == 2 && gb.size() == 2
                    && qb.verdict() == SealVerdict.SEALED && qb.groupSize() == srcExpected;
            // groups sizes check (both sealed)
            int[] gsizes = new int[gb.size()];
            for (int i = 0; i < gb.size(); i++) gsizes[i] = gb.get(i).size();
            Arrays.sort(gsizes);
            int[] expSizes = new int[]{Math.toIntExact(leftSize), Math.toIntExact(rightSize)};
            Arrays.sort(expSizes);
            boolean sizesOk = Arrays.equals(gsizes, expSizes);
            java.util.Arrays.sort(waits);
            StringBuilder sb = new StringBuilder();
            sb.append("host=").append(host).append(" wallW=").append(W).append(" height=").append(height)
                    .append(" wallX=").append(wx).append(" wallCells=").append(wallCount).append(" teardown=").append(teardown).append('\n');
            sb.append("hostBaseline: editMs=").append(f(hb.editNs / 1e6)).append(" notifyMs=").append(f(hb.notifyNs / 1e6))
                    .append(" waitMs=").append(f(hw / 1e6)).append('\n');
            sb.append("wallBuild: totalMs=").append(buildMs).append(" p50=").append(f(pct(waits, .5)))
                    .append(" p90=").append(f(pct(waits, .9))).append(" p95=").append(f(pct(waits, .95)))
                    .append(" p99=").append(f(pct(waits, .99))).append(" p999=").append(f(pct(waits, .999)))
                    .append(" max=").append(f(waits[waits.length - 1] / 1e6))
                    .append(" avg=").append(f((double) buildMs / wallCount)).append('\n');
            sb.append("wallBuild.slow(>50ms)=").append(countOver(waits, 50_000_000L))
                    .append(" >100ms=").append(countOver(waits, 100_000_000L))
                    .append(" >250ms=").append(countOver(waits, 250_000_000L)).append('\n');
            sb.append("final: ").append(snapLine(fb)).append('\n');
            sb.append("final: verdict=").append(qb.verdict()).append(" srcSize=").append(qb.groupSize()).append(" a=").append(qb.a())
                    .append(" obsGroupSizes=").append(Arrays.toString(gsizes)).append(" expGroupSizes=").append(Arrays.toString(expSizes))
                    .append(" wallOk=").append(wallOk).append(" sizesOk=").append(sizesOk).append('\n');
            Files.writeString(dataDir.resolve("wall-summary.txt"), sb.toString(), StandardCharsets.UTF_8);
            getLogger().info("SBStress wall built: " + sb.toString().replace('\n', ' '));
            if (!wallOk || !sizesOk) throw new IllegalStateException("wall final mismatch: wallOk=" + wallOk + " sizesOk=" + sizesOk
                    + " obs=" + Arrays.toString(gsizes) + " exp=" + Arrays.toString(expSizes));

            if (teardown) {
                long[] tw = new long[0];
                long tdStart = System.nanoTime();
                for (int i = wallCount - 1; i >= 0; i--) {
                    if (stopRequested) throw new IllegalStateException("stop requested");
                    int[] p = wallCells.get(i);
                    long rb = api.revision();
                    EditResult er = editAndNotify(List.of(p), false);
                    long w = waitRevision(rb, 30000);
                    if (w < 0) throw new IllegalStateException("wall teardown wait timeout idx=" + i);
                    SealQueryResult q = freshQuery(hs.source);
                    tw = appendLong(tw, w);
                    out.println(csv(String.valueOf(i + 1), "teardown", String.valueOf(p[0]), String.valueOf(p[1]), String.valueOf(p[2]),
                            f(er.editNs / 1e3), f(er.notifyNs / 1e3), f(w / 1e6), String.valueOf(rb), String.valueOf(api.revision()),
                            q.verdict().name(), String.valueOf(q.isSealed()), String.valueOf(q.groupSize()), String.valueOf(q.a()),
                            "-1", "-1", "elapsedMs=" + ((System.nanoTime() - tdStart) / 1_000_000L)));
                    if ((wallCount - i) % 16 == 0) out.flush();
                }
                out.flush();
                StatusSnap td = waitDrained(60000);
                SealQueryResult tq = freshQuery(hs.source);
                List<GroupInfo> tg = api.groups();
                boolean tdOk = td != null && td.aCount == hs.expectedA && td.groups == 1 && tg.size() == 1
                        && tq.verdict() == SealVerdict.SEALED && tq.groupSize() == hs.expectedSourceGroupSize;
                java.util.Arrays.sort(tw);
                StringBuilder ts = new StringBuilder();
                ts.append("wallTeardown: totalMs=").append((System.nanoTime() - tdStart) / 1_000_000L)
                        .append(" p50=").append(f(pct(tw, .5))).append(" p95=").append(f(pct(tw, .95)))
                        .append(" p99=").append(f(pct(tw, .99))).append(" max=").append(f(tw[tw.length - 1] / 1e6))
                        .append(" ok=").append(tdOk).append('\n').append("final: ").append(snapLine(td)).append('\n');
                Files.writeString(dataDir.resolve("wall-teardown-summary.txt"), ts.toString(), StandardCharsets.UTF_8);
                getLogger().info("SBStress wall teardown: " + ts.toString().replace('\n', ' '));
                if (!tdOk) throw new IllegalStateException("wall teardown mismatch: " + snapLine(td) + " verdict=" + tq.verdict()
                        + " srcSize=" + tq.groupSize() + " groups=" + tg.size());
            }
        } finally {
            out.flush();
            out.close();
        }
        getLogger().info("SBStress wall done elapsedMs=" + ((System.nanoTime() - tStart) / 1_000_000L));
        // leave the host+wall in place; orchestrator audits/clears
    }

    private static long countOver(long[] sorted, long threshold) {
        int n = 0;
        for (long v : sorted) if (v > threshold) n++;
        return n;
    }

    // ------------------------------------------------------------------ unused placeholder
    static final class ShapeRef {
        private ShapeRef() {
        }
    }
}
