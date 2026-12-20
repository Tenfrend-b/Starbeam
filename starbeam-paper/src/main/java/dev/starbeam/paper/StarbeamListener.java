package dev.starbeam.paper;

import org.bukkit.Bukkit;
import org.bukkit.Location;
import org.bukkit.block.Block;
import org.bukkit.block.BlockFace;
import org.bukkit.block.BlockState;
import org.bukkit.event.EventHandler;
import org.bukkit.event.EventPriority;
import org.bukkit.event.Listener;
import org.bukkit.event.block.BlockBreakEvent;
import org.bukkit.event.block.BlockBurnEvent;
import org.bukkit.event.block.BlockExplodeEvent;
import org.bukkit.event.block.BlockFadeEvent;
import org.bukkit.event.block.BlockFormEvent;
import org.bukkit.event.block.BlockGrowEvent;
import org.bukkit.event.block.BlockMultiPlaceEvent;
import org.bukkit.event.block.BlockPistonExtendEvent;
import org.bukkit.event.block.BlockPistonRetractEvent;
import org.bukkit.event.block.BlockPlaceEvent;
import org.bukkit.event.block.BlockSpreadEvent;
import org.bukkit.event.block.LeavesDecayEvent;
import org.bukkit.event.entity.EntityChangeBlockEvent;
import org.bukkit.event.entity.EntityExplodeEvent;

import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;

/**
 * Generic server-event bridge. Every relevant event merely enqueues the affected block positions;
 * a single task at the start of the next tick compares the real world with the StarMap and applies
 * all differences as one engine batch. This avoids relying on event ordering, handles multi-block
 * events (explosions, pistons, multi-place) uniformly, and is idempotent. CoreProtect pre-log
 * events (when installed) provide a second, asynchronous delta source.
 */
public final class StarbeamListener implements Listener {
    private final StarbeamPlugin plugin;
    private final StarbeamService service;
    private final PlacementPerfTracker tracker;
    private final Set<Long> pending = new LinkedHashSet<>();
    private boolean scheduled;

    public StarbeamListener(StarbeamPlugin plugin, StarbeamService service) {
        this.plugin = plugin;
        this.service = service;
        this.tracker = service.perfTracker();
    }

    private static long key(int x, int y, int z) {
        return ((long) (x & 0x3FFFFFF) << 38) | ((long) (z & 0x3FFFFFF) << 12) | (y & 0xFFF);
    }

    private void enqueue(Block b) {
        enqueue(b.getX(), b.getY(), b.getZ());
    }

    private void enqueue(int x, int y, int z) {
        if (!service.ready()) {
            return;
        }
        if (service.localOf(x, y, z) < 0) {
            return;
        }
        pending.add(key(x, y, z));
        if (!scheduled) {
            scheduled = true;
            Bukkit.getScheduler().runTask(plugin, this::flush);
        }
    }

    private void enqueue(Location loc) {
        enqueue(loc.getBlockX(), loc.getBlockY(), loc.getBlockZ());
    }

    private void flush() {
        scheduled = false;
        if (pending.isEmpty()) {
            return;
        }
        List<int[]> locs = new ArrayList<>(pending.size());
        for (long k : pending) {
            int x = (int) (k >> 38);
            int z = (int) ((k >> 12) & 0x3FFFFFF);
            int y = (int) (k & 0xFFF);
            // sign extension for negative x/z
            if (x >= 1 << 25) x -= 1 << 26;
            if (z >= 1 << 25) z -= 1 << 26;
            if (y >= 1 << 11) y -= 1 << 12;
            locs.add(new int[]{x, y, z});
        }
        pending.clear();
        long t0 = System.nanoTime();
        boolean tracking = tracker != null && tracker.enabled();
        if (tracking) {
            tracker.beginSync(locs);
        }
        try {
            service.syncWorldLocations(locs);
        } catch (Throwable t) {
            plugin.getLogger().severe("event bridge sync failed: " + t);
            t.printStackTrace();
        } finally {
            if (tracking) {
                tracker.endSync(System.nanoTime() - t0);
            }
        }
    }

    @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = true)
    public void onPlace(BlockPlaceEvent e) {
        if (tracker != null && service.ready() && tracker.isTarget(e.getPlayer().getName())
                && service.localOf(e.getBlock().getX(), e.getBlock().getY(), e.getBlock().getZ()) >= 0) {
            tracker.onPlace(e.getPlayer().getName(), e.getBlock().getX(), e.getBlock().getY(),
                    e.getBlock().getZ(), e.getBlock().getType(), e.getBlockReplacedState().getType());
        }
        enqueue(e.getBlock());
    }

    @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = true)
    public void onMultiPlace(BlockMultiPlaceEvent e) {
        for (BlockState s : e.getReplacedBlockStates()) {
            enqueue(s.getLocation());
        }
        enqueue(e.getBlock());
    }

    @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = true)
    public void onBreak(BlockBreakEvent e) {
        if (tracker != null && service.ready() && tracker.isTarget(e.getPlayer().getName())
                && service.localOf(e.getBlock().getX(), e.getBlock().getY(), e.getBlock().getZ()) >= 0) {
            tracker.onBreak(e.getPlayer().getName(), e.getBlock().getX(), e.getBlock().getY(),
                    e.getBlock().getZ(), e.getBlock().getType());
        }
        enqueue(e.getBlock());
    }

    @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = true)
    public void onEntityChange(EntityChangeBlockEvent e) {
        enqueue(e.getBlock());
    }

    @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = true)
    public void onEntityExplode(EntityExplodeEvent e) {
        for (Block b : e.blockList()) {
            enqueue(b);
        }
    }

    @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = true)
    public void onBlockExplode(BlockExplodeEvent e) {
        for (Block b : e.blockList()) {
            enqueue(b);
        }
    }

    @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = true)
    public void onPistonExtend(BlockPistonExtendEvent e) {
        BlockFace dir = e.getDirection();
        for (Block b : e.getBlocks()) {
            enqueue(b);
            enqueue(b.getLocation().add(dir.getModX(), dir.getModY(), dir.getModZ()));
        }
    }

    @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = true)
    public void onPistonRetract(BlockPistonRetractEvent e) {
        BlockFace dir = e.getDirection();
        for (Block b : e.getBlocks()) {
            enqueue(b);
            enqueue(b.getLocation().add(dir.getModX(), dir.getModY(), dir.getModZ()));
        }
    }

    @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = true)
    public void onFade(BlockFadeEvent e) {
        enqueue(e.getBlock());
    }

    @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = true)
    public void onForm(BlockFormEvent e) {
        enqueue(e.getBlock());
    }

    @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = true)
    public void onGrow(BlockGrowEvent e) {
        enqueue(e.getBlock());
    }

    @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = true)
    public void onSpread(BlockSpreadEvent e) {
        enqueue(e.getBlock());
    }

    @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = true)
    public void onBurn(BlockBurnEvent e) {
        enqueue(e.getBlock());
    }

    @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = true)
    public void onLeavesDecay(LeavesDecayEvent e) {
        enqueue(e.getBlock());
    }
}
