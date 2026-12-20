package dev.starbeam.paper;

import dev.starbeam.engine.SealEngine;
import dev.starbeam.engine.runtime.StarbeamRuntime;
import org.bukkit.Material;
import org.bukkit.plugin.java.JavaPlugin;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Deque;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.atomic.AtomicLong;

/**
 * Per-placement performance tracker for one configured player (normally the tester).
 *
 * For every BlockPlaceEvent by the target player it records:
 *   - main-thread event-sync cost (classification + map compare + runtime submit), split evenly
 *     across the tracked placements of that flush;
 *   - async engine batch cost (SealEngine.BatchResult.nanos) and batch outcome for placements
 *     that produced a real barrier/passable transition (same-class placements cost 0 engine time);
 *   - placed/replaced material, batch toggles, A/groups after, fallback reason.
 *
 * Samples are kept in a bounded ring; a summary is logged every N placements, an outlier warning
 * is emitted when main-thread sync or engine time exceeds configured thresholds, and a CSV file
 * can be written on demand or at shutdown. This is diagnostics only; tracking itself is a handful
 * of map operations per placement.
 */
final class PlacementPerfTracker {
    private static final int RING = 2048;

    private static final class Rec {
        final long seq;
        final String player;
        final String op;
        final int x, y, z;
        final Material placed, replaced;
        final long eventNanos;
        long syncNanos = -1;
        long engineNanos = -1;
        int batchToggles = -1;
        int aAfter = -1;
        int groupsAfter = -1;
        boolean fallback;
        String batch = "";
        boolean syncRecorded;
        boolean engineDone;
        boolean toggled;
        boolean finalized;
        boolean slowLogged;

        Rec(long seq, String player, String op, int x, int y, int z, Material placed, Material replaced) {
            this.seq = seq;
            this.player = player;
            this.op = op;
            this.x = x;
            this.y = y;
            this.z = z;
            this.placed = placed;
            this.replaced = replaced;
            this.eventNanos = System.nanoTime();
        }
    }

    private final JavaPlugin plugin;
    private final DomainConfig cfg;
    private final int logEvery;
    private final double slowSyncMs;
    private final double slowEngineMs;
    private final Map<Long, CopyOnWriteArrayList<Rec>> open = new ConcurrentHashMap<>();
    private final Deque<Rec> ring = new ArrayDeque<>();
    private final AtomicLong seq = new AtomicLong();
    private volatile boolean enabled;
    private volatile String target;
    private List<Rec> flushRecords = new ArrayList<>();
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

    PlacementPerfTracker(JavaPlugin plugin, DomainConfig cfg) {
        this.plugin = plugin;
        this.cfg = cfg;
        this.target = cfg.trackPlayer == null ? "" : cfg.trackPlayer.trim();
        this.enabled = !this.target.isEmpty();
        this.logEvery = Math.max(1, cfg.trackLogEvery);
        this.slowSyncMs = Math.max(0.1, cfg.trackSlowSyncMs);
        this.slowEngineMs = Math.max(0.1, cfg.trackSlowEngineMs);
        if (enabled) {
            plugin.getLogger().info("Placement performance tracking ON for player '" + target
                    + "' (logEvery=" + logEvery + " slowSyncMs=" + slowSyncMs
                    + " slowEngineMs=" + slowEngineMs + ")");
        }
    }

    static long key(int x, int y, int z) {
        return ((long) (x & 0x3FFFFFF) << 38) | ((long) (z & 0x3FFFFFF) << 12) | (y & 0xFFF);
    }

    boolean enabled() {
        return enabled && target != null && !target.isEmpty();
    }

    boolean isTarget(String player) {
        return enabled() && player != null && player.equalsIgnoreCase(target);
    }

    String target() {
        return target;
    }

    void setTarget(String player) {
        String p = player == null ? "" : player.trim();
        this.target = p;
        this.enabled = !p.isEmpty();
        plugin.getLogger().info("Placement performance tracking target=" + (p.isEmpty() ? "(off)" : p));
    }

    void setEnabled(boolean on) {
        this.enabled = on;
        plugin.getLogger().info("Placement performance tracking enabled=" + on + " target=" + target);
    }

    int openCount() {
        int n = 0;
        for (CopyOnWriteArrayList<Rec> l : open.values()) {
            n += l.size();
        }
        return n;
    }

    /** Called from the block-place event (main thread) before the coordinate is enqueued. */
    void onPlace(String player, int x, int y, int z, Material placed, Material replaced) {
        record("PLACE", player, x, y, z, placed, replaced);
    }

    /** Called from BlockBreakEvent (main thread) for the target player; old block becomes AIR. */
    void onBreak(String player, int x, int y, int z, Material broken) {
        record("BREAK", player, x, y, z, Material.AIR, broken);
    }

    private void record(String op, String player, int x, int y, int z, Material placed, Material replaced) {
        if (!isTarget(player)) {
            return;
        }
        Rec r = new Rec(seq.incrementAndGet(), player, op, x, y, z, placed, replaced);
        open.computeIfAbsent(key(x, y, z), k -> new CopyOnWriteArrayList<>()).add(r);
        if (openCount() > 4096) {
            // Defensive cap: never let diagnostics grow without bound if callbacks are lost.
            for (Map.Entry<Long, CopyOnWriteArrayList<Rec>> en : open.entrySet()) {
                CopyOnWriteArrayList<Rec> l = en.getValue();
                for (Rec old : l) {
                    if (!old.finalized && System.nanoTime() - old.eventNanos > 10_000_000_000L) {
                        old.batch = "lost-callback";
                        old.engineNanos = 0;
                        old.engineDone = true;
                        old.syncRecorded = true;
                        old.syncNanos = 0;
                        finalizeIfReady(old);
                        l.remove(old);
                    }
                }
                if (l.isEmpty()) {
                    open.remove(en.getKey(), l);
                }
            }
        }
    }

    /** Listener calls this immediately before syncWorldLocations for the queued batch. */
    synchronized void beginSync(List<int[]> locations) {
        flushRecords = new ArrayList<>();
        if (!enabled() || locations == null) {
            return;
        }
        for (int[] loc : locations) {
            CopyOnWriteArrayList<Rec> list = open.get(key(loc[0], loc[1], loc[2]));
            if (list == null) {
                continue;
            }
            for (Rec r : list) {
                if (!r.syncRecorded && !r.finalized) {
                    r.syncRecorded = true; // claimed by this flush
                    flushRecords.add(r);
                }
            }
        }
    }

    /** Listener calls this after syncWorldLocations returned; sync cost is split across tracked placements. */
    synchronized void endSync(long syncNanos) {
        List<Rec> recs = flushRecords;
        flushRecords = new ArrayList<>();
        if (recs.isEmpty()) {
            return;
        }
        long share = Math.max(0, syncNanos) / recs.size();
        for (Rec r : recs) {
            r.syncNanos = share;
            if (!r.engineDone) {
                // No engine callback will arrive (region unloaded, rejected, or no batch):
                // treat as zero engine cost unless a toggle was already announced.
                if (!r.toggled) {
                    r.engineNanos = 0;
                    r.engineDone = true;
                    if (r.batch.isEmpty()) {
                        r.batch = "no-engine-batch";
                    }
                }
            }
            finalizeIfReady(r);
        }
    }

    /**
     * Called by RegionService.syncWorldLocations after classification/submit. toggledKeys are
     * world-coordinate keys that produced at least one EngineChange; null submit means no batch
     * (same-class/no-op/rejected/unloaded) and is finalized immediately at zero engine cost.
     */
    void onRegionSync(List<int[]> locations, Set<Long> toggledKeys, StarbeamRuntime.SubmitResult sr) {
        if (!enabled() || locations == null) {
            return;
        }
        List<Rec> toggledRecs = new ArrayList<>();
        boolean accepted = sr != null && sr.status == StarbeamRuntime.SubmitStatus.ACCEPTED
                && sr.future != null && toggledKeys != null && !toggledKeys.isEmpty();
        for (int[] loc : locations) {
            CopyOnWriteArrayList<Rec> list = open.get(key(loc[0], loc[1], loc[2]));
            if (list == null) {
                continue;
            }
            boolean toggled = toggledKeys != null && toggledKeys.contains(key(loc[0], loc[1], loc[2]));
            for (Rec r : list) {
                if (r.finalized) {
                    continue;
                }
                if (toggled && accepted) {
                    r.toggled = true;
                    toggledRecs.add(r);
                } else {
                    // Same-class replacement (or region skipped / submit rejected): zero engine time.
                    r.toggled = false;
                    r.engineNanos = 0;
                    r.engineDone = true;
                    r.batch = toggled ? ("rejected:" + (sr == null ? "no-submit" : sr.status)) : "same-class";
                    finalizeIfReady(r);
                }
            }
        }
        if (!toggledRecs.isEmpty()) {
            sr.future.whenComplete((res, err) -> {
                if (res == null) {
                    for (Rec r : toggledRecs) {
                        r.batch = "engine-error:" + err;
                        r.engineNanos = 0;
                        r.engineDone = true;
                        finalizeIfReady(r);
                    }
                    return;
                }
                int n = Math.max(1, toggledRecs.size());
                long share = Math.max(0, res.nanos) / n;
                for (Rec r : toggledRecs) {
                    r.engineNanos = share;
                    r.engineDone = true;
                    r.batch = "engine";
                    r.batchToggles = res.actualToggles;
                    r.aAfter = res.aAfter;
                    r.groupsAfter = res.groupsAfter;
                    r.fallback = res.fallbackReason != null;
                    finalizeIfReady(r);
                }
            });
        }
    }

    /** Called by RegionService for every sync path, including cs empty (all same-class). */
    void onRegionNoChanges(List<int[]> locations) {
        onRegionSync(locations, Set.of(), null);
    }

    private void finalizeIfReady(Rec r) {
        synchronized (this) {
            if (r.finalized || r.syncNanos < 0 || !r.engineDone) {
                return;
            }
            r.finalized = true;
            total++;
            if ("BREAK".equals(r.op)) {
                breakCount++;
            } else {
                placeCount++;
            }
            if (r.engineNanos <= 0 && !r.toggled) {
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
            if (slowSync) slowSyncCount++;
            if (slowEng) slowEngineCount++;
            ring.addLast(r);
            while (ring.size() > RING) {
                ring.removeFirst();
            }
            CopyOnWriteArrayList<Rec> list = open.get(key(r.x, r.y, r.z));
            if (list != null) {
                list.remove(r);
                if (list.isEmpty()) {
                    open.remove(key(r.x, r.y, r.z), list);
                }
            }
            if (slowSync || slowEng || r.fallback) {
                plugin.getLogger().warning(String.format(Locale.ROOT,
                        "PlacementPerf SLOW/OUTLIER #%d %s player=%s at=(%d,%d,%d) %s->%s sync=%.3fms engine=%.3fms "
                                + "toggles=%d A=%d groups=%d batch=%s%s",
                        r.seq, r.op, r.player, r.x, r.y, r.z, r.replaced, r.placed,
                        syncMs, engMs, r.batchToggles, r.aAfter, r.groupsAfter, r.batch,
                        r.fallback ? " fallback=true" : ""));
            }
            if (total % logEvery == 0) {
                plugin.getLogger().info("PlacementPerf " + summaryLine());
            }
        }
    }

    private long percentile(long[] sorted, double p) {
        if (sorted.length == 0) return 0;
        int idx = (int) Math.ceil(p * sorted.length) - 1;
        return sorted[Math.max(0, Math.min(sorted.length - 1, idx))];
    }

    /** One-line rolling summary over the recent ring. */
    synchronized String summaryLine() {
        Rec[] recs;
        synchronized (this) {
            recs = ring.toArray(new Rec[0]);
        }
        long[] sync = new long[recs.length];
        long[] eng = new long[recs.length];
        long same = 0;
        for (int i = 0; i < recs.length; i++) {
            sync[i] = Math.max(0, recs[i].syncNanos);
            eng[i] = Math.max(0, recs[i].engineNanos);
            if (recs[i].engineNanos <= 0 && !recs[i].toggled) same++;
        }
        Arrays.sort(sync);
        Arrays.sort(eng);
        return String.format(Locale.ROOT,
                "target=%s total=%d (place=%d break=%d) window=%d sameClass/noEngine=%d | sync p50=%.3f p95=%.3f p99=%.3f max=%.3f ms"
                        + " | engine p50=%.3f p95=%.3f p99=%.3f max=%.3f ms | slowSync=%d slowEngine=%d avgSync=%.3fms avgEngine=%.3fms",
                target, total, placeCount, breakCount, recs.length, same,
                percentile(sync, 0.50) / 1e6, percentile(sync, 0.95) / 1e6, percentile(sync, 0.99) / 1e6,
                maxSyncNanos / 1e6,
                percentile(eng, 0.50) / 1e6, percentile(eng, 0.95) / 1e6, percentile(eng, 0.99) / 1e6,
                maxEngineNanos / 1e6, slowSyncCount, slowEngineCount,
                total > 0 ? totalSyncNanos / 1e6 / total : 0.0,
                total > 0 ? totalEngineNanos / 1e6 / total : 0.0);
    }

    synchronized List<String> reportLines() {
        List<String> out = new ArrayList<>();
        out.add("PlacementPerf report: " + summaryLine());
        out.add("  ring=" + ring.size() + " openPending=" + openCount() + " slowSyncWarn=" + slowSyncCount
                + " slowEngineWarn=" + slowEngineCount + " logEvery=" + logEvery);
        Rec[] recs = ring.toArray(new Rec[0]);
        Arrays.sort(recs, (a, b) -> Long.compare(
                (b.syncNanos + Math.max(0, b.engineNanos)), (a.syncNanos + Math.max(0, a.engineNanos))));
        out.add("  slowest recent placements (sync+engine ms):");
        for (int i = 0; i < Math.min(8, recs.length); i++) {
            Rec r = recs[i];
            out.add(String.format(Locale.ROOT,
                    "   #%d %s (%d,%d,%d) %s->%s sync=%.3fms engine=%.3fms toggles=%d A=%d groups=%d batch=%s%s",
                    r.seq, r.op, r.x, r.y, r.z, r.replaced, r.placed,
                    r.syncNanos / 1e6, r.engineNanos / 1e6, r.batchToggles, r.aAfter, r.groupsAfter,
                    r.batch, r.fallback ? " fallback=true" : ""));
        }
        return out;
    }

    synchronized String writeReportCsv() {
        Path dir = plugin.getDataFolder().toPath().resolve("perf");
        String who = (target == null || target.isEmpty() ? "all" : target).replaceAll("[^A-Za-z0-9_.-]", "_");
        Path file = dir.resolve("placements-" + who + ".csv");
        try {
            Files.createDirectories(dir);
            List<String> lines = new ArrayList<>();
            lines.add("seq,time,op,x,y,z,placed,replaced,sync_ms,engine_ms,batch_toggles,a_after,groups_after,fallback,batch");
            for (Rec r : ring) {
                lines.add(String.format(Locale.ROOT, "%d,%s,%s,%d,%d,%d,%s,%s,%.6f,%.6f,%d,%d,%d,%s,%s",
                        r.seq, java.time.Instant.ofEpochMilli(System.currentTimeMillis() - (System.nanoTime() - r.eventNanos) / 1_000_000L),
                        r.op,
                        r.x, r.y, r.z, r.placed, r.replaced,
                        r.syncNanos / 1e6, r.engineNanos / 1e6, r.batchToggles, r.aAfter, r.groupsAfter,
                        r.fallback, r.batch));
            }
            Files.write(file, lines, StandardCharsets.UTF_8);
            return "PlacementPerf CSV written: " + file + " rows=" + ring.size();
        } catch (IOException e) {
            return "PlacementPerf CSV write failed: " + e;
        }
    }

    synchronized void reset() {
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
        plugin.getLogger().info("PlacementPerf stats reset");
    }

    synchronized void shutdown() {
        if (enabled() && total > 0) {
            plugin.getLogger().info("PlacementPerf shutdown " + summaryLine());
            plugin.getLogger().info(writeReportCsv());
        }
    }
}
