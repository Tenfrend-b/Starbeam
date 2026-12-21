package dev.starbeam.platform.perf;

import dev.starbeam.bridge.WorldKey;
import dev.starbeam.platform.PlatformServiceConfig;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Instant;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Deque;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.function.Consumer;

/**
 * Loader-neutral per-edit performance tracker (the port of Paper's {@code PlacementPerfTracker}).
 * It is diagnostics only: tracking itself is a handful of map operations per edit and never affects
 * seal semantics.
 *
 * <p>Adapters that know the acting player call {@link #onEdit}, {@link #onPlace} or {@link #onBreak}
 * when they forward a block change (before/around {@code notifyBlockChanged}). Records are kept only
 * for the configured target player ({@code trackPlayer}; case-insensitive). When the shared service
 * flushes the event bridge it calls {@link #beginSync}/{@link #endSync}; when the world is quiescent
 * again it calls {@link #completeApply} with the applied batch cost. Every record then carries:</p>
 * <ul>
 *   <li>main-thread event-sync cost (classification + diff + runtime submit), split across the
 *       tracked edits of that flush; and</li>
 *   <li>engine batch cost ({@code BatchResult.nanos}) split across the tracked edits that produced a
 *       real barrier/passable transition (same-class edits cost 0 engine time), plus batch outcome
 *       (toggles, A after, groups after, fallback reason).</li>
 * </ul>
 *
 * <p>Samples live in a bounded ring (2048). {@link #reportLines()} prints rolling p50/p95/p99/max for
 * sync and engine time plus the slowest recent edits; {@link #writeReportCsv()} writes
 * {@code <dataDirectory>/perf/placements-<target>.csv}; slow sync/engine edits are logged.</p>
 */
public final class PlatformPerfTracker {
    public static final int RING = 2048;
    private static final long STALE_NANOS = 10_000_000_000L;

    private static final class Rec {
        final long seq;
        final String player;
        final String op;
        final String world;
        final int x;
        final int y;
        final int z;
        final String from;
        final String to;
        final long eventNanos;
        long syncNanos = -1;
        long engineNanos = -1;
        int batchToggles = -1;
        int aAfter = -1;
        int groupsAfter = -1;
        boolean fallback;
        String batch = "";
        boolean syncRecorded;
        boolean finalized;

        Rec(long seq, String player, String op, String world, int x, int y, int z, String from, String to) {
            this.seq = seq;
            this.player = player;
            this.op = op;
            this.world = world;
            this.x = x;
            this.y = y;
            this.z = z;
            this.from = from;
            this.to = to;
            this.eventNanos = System.nanoTime();
        }
    }

    private final Path dataDirectory;
    private final Consumer<String> logger;
    private final int logEvery;
    private final double slowSyncMs;
    private final double slowEngineMs;

    /** key = world + "|" + WorldKey.pack(x,y,z) -> open records at that position. */
    private final Map<String, List<Rec>> open = new LinkedHashMap<>();
    private final Deque<Rec> ring = new ArrayDeque<>();
    private final List<Rec> syncBatch = new ArrayList<>();
    private long seq;
    private volatile boolean enabled;
    private volatile String target;
    private long total;
    private long placeCount;
    private long breakCount;
    private long noOpCount;
    private long slowSyncCount;
    private long slowEngineCount;
    private long totalSyncNanos;
    private long totalEngineNanos;
    private long maxSyncNanos;
    private long maxEngineNanos;
    private long droppedOpen;

    public PlatformPerfTracker(PlatformServiceConfig cfg) {
        if (cfg == null) {
            throw new IllegalArgumentException("cfg");
        }
        this.dataDirectory = cfg.dataDirectory();
        this.logger = cfg.logger();
        this.target = cfg.trackPlayer() == null ? "" : cfg.trackPlayer().trim();
        this.enabled = !this.target.isEmpty();
        this.logEvery = Math.max(1, cfg.trackLogEvery());
        this.slowSyncMs = Math.max(0.1, cfg.trackSlowSyncMs());
        this.slowEngineMs = Math.max(0.1, cfg.trackSlowEngineMs());
        if (enabled) {
            logger.accept("Placement performance tracking ON for player '" + target + "' (logEvery="
                    + logEvery + " slowSyncMs=" + slowSyncMs + " slowEngineMs=" + slowEngineMs + ")");
        }
    }

    public static long key(int x, int y, int z) {
        return WorldKey.pack(x, y, z);
    }

    private static String mapKey(String world, int x, int y, int z) {
        return (world == null ? "" : world) + "|" + WorldKey.pack(x, y, z);
    }

    public boolean enabled() {
        return enabled && target != null && !target.isEmpty();
    }

    public boolean isTarget(String player) {
        return enabled() && player != null && player.equalsIgnoreCase(target);
    }

    public String target() {
        return target;
    }

    public void setTarget(String player) {
        String p = player == null ? "" : player.trim();
        this.target = p;
        this.enabled = !p.isEmpty();
        logger.accept("Placement performance tracking target=" + (p.isEmpty() ? "(off)" : p));
    }

    public void setEnabled(boolean on) {
        this.enabled = on;
        logger.accept("Placement performance tracking enabled=" + on + " target=" + target);
    }

    public synchronized int openCount() {
        int n = 0;
        for (List<Rec> l : open.values()) {
            n += l.size();
        }
        return n;
    }

    // ------------------------------------------------------------------
    // recording (called by adapters on the event thread / server thread)
    // ------------------------------------------------------------------

    /** Generic edit record; from/to are the passable classification before/after the edit. */
    public void onEdit(String op, String player, String world, int wx, int wy, int wz,
                       boolean oldPassable, boolean newPassable) {
        record(op == null ? "EDIT" : op.toUpperCase(Locale.ROOT), player, world, wx, wy, wz,
                oldPassable ? "PASSABLE" : "BARRIER", newPassable ? "PASSABLE" : "BARRIER");
    }

    /**
     * Block placed: {@code placedPassable} is the classification of the new block,
     * {@code replacedPassable} that of the block it replaced.
     */
    public void onPlace(String player, String world, int wx, int wy, int wz,
                        boolean placedPassable, boolean replacedPassable) {
        record("PLACE", player, world, wx, wy, wz, replacedPassable ? "PASSABLE" : "BARRIER",
                placedPassable ? "PASSABLE" : "BARRIER");
    }

    /** Block broken: {@code brokenPassable} was the old block, {@code nowPassable} is the block after. */
    public void onBreak(String player, String world, int wx, int wy, int wz,
                        boolean brokenPassable, boolean nowPassable) {
        record("BREAK", player, world, wx, wy, wz, brokenPassable ? "PASSABLE" : "BARRIER",
                nowPassable ? "PASSABLE" : "BARRIER");
    }

    private synchronized void record(String op, String player, String world, int x, int y, int z,
                                     String from, String to) {
        if (!isTarget(player)) {
            return;
        }
        Rec r = new Rec(++seq, player, op, world == null ? "" : world, x, y, z, from, to);
        open.computeIfAbsent(mapKey(world, x, y, z), k -> new ArrayList<>()).add(r);
        if (openCount() > 4096) {
            reapLocked();
        }
    }

    /** Called by the service right before diffing/handing off the positions of one world flush. */
    public synchronized void beginSync(String world) {
        syncBatch.clear();
        if (!enabled()) {
            return;
        }
        for (List<Rec> list : open.values()) {
            for (Rec r : list) {
                if (!r.syncRecorded && !r.finalized && (world == null || world.equals(r.world))) {
                    r.syncRecorded = true;
                    syncBatch.add(r);
                }
            }
        }
    }

    /**
     * Called by the service after the event bridge flush for one world. The sync cost (from bridge
     * start to hand-off/queue submit) is split across the tracked records claimed by
     * {@link #beginSync(String)}.
     */
    public synchronized void endSync(String world, long syncNanos) {
        List<Rec> recs = new ArrayList<>();
        for (Rec r : syncBatch) {
            if (world == null || world.equals(r.world)) {
                recs.add(r);
            }
        }
        syncBatch.removeAll(recs);
        if (recs.isEmpty()) {
            return;
        }
        long share = Math.max(0L, syncNanos) / recs.size();
        for (Rec r : recs) {
            r.syncNanos = share;
        }
    }

    /**
     * Called by the service once every region of a world is quiescent again: assigns the applied
     * batch cost to the records claimed by sync, then finalizes them. Records that never saw a sync
     * (crash/lost callback/backlog) are finalized as {@code lost-callback} once older than 10 s.
     */
    public synchronized void completeApply(String world, long engineNanos, int toggles, int aAfter,
                                           int groupsAfter, boolean fallback) {
        List<Rec> ready = new ArrayList<>();
        for (List<Rec> list : open.values()) {
            for (Rec r : list) {
                if (!r.finalized && (world == null || world.equals(r.world)) && r.syncNanos >= 0) {
                    ready.add(r);
                }
            }
        }
        if (!ready.isEmpty()) {
            long share = toggles > 0 ? Math.max(0L, engineNanos) / ready.size() : 0L;
            for (Rec r : ready) {
                r.engineNanos = share;
                r.batchToggles = toggles;
                r.aAfter = aAfter;
                r.groupsAfter = groupsAfter;
                r.fallback = fallback;
                r.batch = toggles > 0 ? "engine" : "same-class/no-engine-batch";
                finalizeIfReadyLocked(r);
            }
        }
        reapLocked();
    }

    private void reapLocked() {
        long now = System.nanoTime();
        List<Rec> stale = new ArrayList<>();
        for (List<Rec> list : open.values()) {
            for (Rec r : list) {
                if (!r.finalized && now - r.eventNanos > STALE_NANOS) {
                    stale.add(r);
                }
            }
        }
        for (Rec r : stale) {
            if (r.syncNanos < 0) {
                r.syncNanos = 0;
            }
            r.engineNanos = 0;
            r.batch = "lost-callback";
            finalizeIfReadyLocked(r);
        }
    }

    private void finalizeIfReadyLocked(Rec r) {
        if (r.finalized || r.syncNanos < 0 || r.engineNanos < 0) {
            return;
        }
        r.finalized = true;
        total++;
        if ("BREAK".equals(r.op)) {
            breakCount++;
        } else if ("PLACE".equals(r.op)) {
            placeCount++;
        }
        if (r.engineNanos <= 0) {
            noOpCount++;
        }
        totalSyncNanos += Math.max(0, r.syncNanos);
        totalEngineNanos += Math.max(0, r.engineNanos);
        maxSyncNanos = Math.max(maxSyncNanos, r.syncNanos);
        maxEngineNanos = Math.max(maxEngineNanos, r.engineNanos);
        double syncMs = r.syncNanos / 1_000_000.0;
        double engMs = r.engineNanos / 1_000_000.0;
        boolean slowSync = syncMs > slowSyncMs;
        boolean slowEng = engMs > slowEngineMs;
        if (slowSync) {
            slowSyncCount++;
        }
        if (slowEng) {
            slowEngineCount++;
        }
        ring.addLast(r);
        while (ring.size() > RING) {
            ring.removeFirst();
        }
        String k = mapKey(r.world, r.x, r.y, r.z);
        List<Rec> list = open.get(k);
        if (list != null) {
            list.remove(r);
            if (list.isEmpty()) {
                open.remove(k);
            }
        }
        if (slowSync || slowEng || r.fallback) {
            logger.accept(String.format(Locale.ROOT,
                    "PlacementPerf SLOW/OUTLIER #%d %s player=%s world=%s at=(%d,%d,%d) %s->%s sync=%.3fms "
                            + "engine=%.3fms toggles=%d A=%d groups=%d batch=%s%s",
                    r.seq, r.op, r.player, r.world, r.x, r.y, r.z, r.from, r.to, syncMs, engMs,
                    r.batchToggles, r.aAfter, r.groupsAfter, r.batch,
                    r.fallback ? " fallback=true" : ""));
        }
        if (total % logEvery == 0) {
            logger.accept("PlacementPerf " + summaryLineLocked());
        }
    }

    private static long percentile(long[] sorted, double p) {
        if (sorted.length == 0) {
            return 0;
        }
        int idx = (int) Math.ceil(p * sorted.length) - 1;
        return sorted[Math.max(0, Math.min(sorted.length - 1, idx))];
    }

    /** One-line rolling summary over the recent ring (sync/engine p50/p95/p99/max, slow counts). */
    public synchronized String summaryLine() {
        return summaryLineLocked();
    }

    private String summaryLineLocked() {
        Rec[] recs = ring.toArray(new Rec[0]);
        long[] sync = new long[recs.length];
        long[] eng = new long[recs.length];
        long same = 0;
        for (int i = 0; i < recs.length; i++) {
            sync[i] = Math.max(0, recs[i].syncNanos);
            eng[i] = Math.max(0, recs[i].engineNanos);
            if (recs[i].engineNanos <= 0) {
                same++;
            }
        }
        Arrays.sort(sync);
        Arrays.sort(eng);
        return String.format(Locale.ROOT,
                "target=%s total=%d (place=%d break=%d) window=%d sameClass/noEngine=%d | sync p50=%.3f "
                        + "p95=%.3f p99=%.3f max=%.3f ms | engine p50=%.3f p95=%.3f p99=%.3f max=%.3f ms | "
                        + "slowSync=%d slowEngine=%d avgSync=%.3fms avgEngine=%.3fms",
                target, total, placeCount, breakCount, recs.length, same,
                percentile(sync, 0.50) / 1e6, percentile(sync, 0.95) / 1e6, percentile(sync, 0.99) / 1e6,
                maxSyncNanos / 1e6,
                percentile(eng, 0.50) / 1e6, percentile(eng, 0.95) / 1e6, percentile(eng, 0.99) / 1e6,
                maxEngineNanos / 1e6, slowSyncCount, slowEngineCount,
                total > 0 ? totalSyncNanos / 1e6 / total : 0.0,
                total > 0 ? totalEngineNanos / 1e6 / total : 0.0);
    }

    /** Multi-line report: rolling summary, counters and the slowest recent edits. */
    public synchronized List<String> reportLines() {
        List<String> out = new ArrayList<>();
        out.add("PlacementPerf report: " + summaryLineLocked());
        out.add("  ring=" + ring.size() + " openPending=" + openCount() + " slowSyncWarn=" + slowSyncCount
                + " slowEngineWarn=" + slowEngineCount + " logEvery=" + logEvery + " enabled=" + enabled
                + " target=" + (target == null || target.isEmpty() ? "(none)" : target));
        Rec[] recs = ring.toArray(new Rec[0]);
        Arrays.sort(recs, (a, b) -> Long.compare(
                b.syncNanos + Math.max(0, b.engineNanos), a.syncNanos + Math.max(0, a.engineNanos)));
        out.add("  slowest recent edits (sync+engine ms):");
        for (int i = 0; i < Math.min(8, recs.length); i++) {
            Rec r = recs[i];
            out.add(String.format(Locale.ROOT,
                    "   #%d %s %s (%d,%d,%d) %s->%s sync=%.3fms engine=%.3fms toggles=%d A=%d groups=%d batch=%s%s",
                    r.seq, r.op, r.world, r.x, r.y, r.z, r.from, r.to, r.syncNanos / 1e6,
                    r.engineNanos / 1e6, r.batchToggles, r.aAfter, r.groupsAfter, r.batch,
                    r.fallback ? " fallback=true" : ""));
        }
        return out;
    }

    /** Writes the ring to {@code <dataDirectory>/perf/placements-<target>.csv}; returns a status line. */
    public synchronized String writeReportCsv() {
        Path dir = dataDirectory.resolve("perf");
        String who = (target == null || target.isEmpty() ? "all" : target).replaceAll("[^A-Za-z0-9_.-]", "_");
        Path file = dir.resolve("placements-" + who + ".csv");
        try {
            Files.createDirectories(dir);
            List<String> lines = new ArrayList<>();
            lines.add("seq,time,op,player,world,x,y,z,from,to,sync_ms,engine_ms,batch_toggles,a_after,"
                    + "groups_after,fallback,batch");
            for (Rec r : ring) {
                lines.add(String.format(Locale.ROOT,
                        "%d,%s,%s,%s,%s,%d,%d,%d,%s,%s,%.6f,%.6f,%d,%d,%d,%s,%s",
                        r.seq,
                        Instant.ofEpochMilli(System.currentTimeMillis()
                                - (System.nanoTime() - r.eventNanos) / 1_000_000L),
                        r.op, r.player, r.world, r.x, r.y, r.z, r.from, r.to,
                        r.syncNanos / 1e6, r.engineNanos / 1e6, r.batchToggles, r.aAfter, r.groupsAfter,
                        r.fallback, r.batch));
            }
            Files.write(file, lines, StandardCharsets.UTF_8);
            return "PlacementPerf CSV written: " + file + " rows=" + ring.size();
        } catch (IOException e) {
            return "PlacementPerf CSV write failed: " + e;
        }
    }

    /** Clears counters and the ring; open records are kept (they may still complete). */
    public synchronized void reset() {
        total = 0;
        placeCount = 0;
        breakCount = 0;
        noOpCount = 0;
        slowSyncCount = 0;
        slowEngineCount = 0;
        totalSyncNanos = 0;
        totalEngineNanos = 0;
        maxSyncNanos = 0;
        maxEngineNanos = 0;
        ring.clear();
        droppedOpen += 0;
        logger.accept("PlacementPerf stats reset");
    }

    /** Logs the summary and writes the CSV when tracking is enabled and samples exist. */
    public synchronized void shutdown() {
        if (enabled() && total > 0) {
            logger.accept("PlacementPerf shutdown " + summaryLineLocked());
            logger.accept(writeReportCsv());
        }
    }
}
