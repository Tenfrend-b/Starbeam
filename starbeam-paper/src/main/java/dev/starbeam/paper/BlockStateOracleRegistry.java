package dev.starbeam.paper;

import dev.starbeam.paper.api.BlockClassification;
import dev.starbeam.paper.api.BlockStateOracle;
import org.bukkit.Material;
import org.bukkit.World;
import org.bukkit.plugin.java.JavaPlugin;

import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.atomic.AtomicLong;

/**
 * Thread-safe ordered registry of takeover-mode classifiers. Reads use a volatile immutable
 * snapshot; registration/unregistration publishes a new snapshot. Classification calls happen on
 * the server main thread (baseline scan and event flush) and are counted for diagnostics.
 */
final class BlockStateOracleRegistry {
    private static final class Entry {
        final BlockStateOracle oracle;
        final int priority;
        final long sequence;

        Entry(BlockStateOracle oracle, int priority, long sequence) {
            this.oracle = oracle;
            this.priority = priority;
            this.sequence = sequence;
        }
    }

    private final JavaPlugin plugin;
    private final List<Entry> entries = new CopyOnWriteArrayList<>();
    private final AtomicLong sequence = new AtomicLong();
    private volatile List<BlockStateOracle> ordered = List.of();

    private long calls;
    private long deferred;
    private long errors;
    private long nanos;
    private long lastErrorLogMillis;

    BlockStateOracleRegistry(JavaPlugin plugin) {
        this.plugin = plugin;
    }

    synchronized boolean register(BlockStateOracle oracle, int priority) {
        if (oracle == null) {
            return false;
        }
        entries.removeIf(e -> e.oracle == oracle);
        entries.add(new Entry(oracle, priority, sequence.incrementAndGet()));
        publish();
        return true;
    }

    synchronized boolean unregister(BlockStateOracle oracle) {
        boolean removed = entries.removeIf(e -> e.oracle == oracle);
        if (removed) {
            publish();
        }
        return removed;
    }

    private void publish() {
        List<Entry> sorted = new ArrayList<>(entries);
        sorted.sort((a, b) -> {
            int c = Integer.compare(b.priority, a.priority);
            return c != 0 ? c : Long.compare(a.sequence, b.sequence);
        });
        List<BlockStateOracle> list = new ArrayList<>(sorted.size());
        for (Entry e : sorted) {
            list.add(e.oracle);
        }
        ordered = List.copyOf(list);
    }

    boolean active() {
        return !ordered.isEmpty();
    }

    List<BlockStateOracle> list() {
        return ordered;
    }

    /** Returns null when no oracle is registered or every oracle deferred. */
    BlockClassification classify(World world, int x, int y, int z, Material material) {
        List<BlockStateOracle> current = ordered;
        if (current.isEmpty()) {
            return null;
        }
        long t0 = System.nanoTime();
        calls++;
        BlockClassification result = null;
        for (BlockStateOracle oracle : current) {
            try {
                result = oracle.classify(world, x, y, z, material);
            } catch (Throwable t) {
                errors++;
                long now = System.currentTimeMillis();
                if (now - lastErrorLogMillis > 5000L) {
                    lastErrorLogMillis = now;
                    plugin.getLogger().warning("BlockStateOracle " + oracle.getClass().getName()
                            + " threw at " + x + "," + y + "," + z + ": " + t);
                }
                result = null;
            }
            if (result != null) {
                break;
            }
        }
        nanos += System.nanoTime() - t0;
        if (result == null) {
            deferred++;
        }
        return result;
    }

    synchronized String statsLine() {
        double ms = nanos / 1_000_000.0;
        return "oracle=" + (active() ? "ACTIVE(" + ordered.size() + ")" : "off")
                + " calls=" + calls + " deferred=" + deferred + " errors=" + errors
                + " oracleMs=" + String.format(java.util.Locale.ROOT, "%.3f", ms);
    }

    synchronized void resetStats() {
        calls = 0;
        deferred = 0;
        errors = 0;
        nanos = 0;
    }
}
