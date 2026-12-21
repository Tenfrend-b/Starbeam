package dev.starbeam.paper;

import net.coreprotect.event.CoreProtectPreLogEvent;
import org.bukkit.Location;
import org.bukkit.event.EventHandler;
import org.bukkit.event.EventPriority;
import org.bukkit.event.Listener;

/**
 * Optional CoreProtect integration. CoreProtect records almost every block change (players,
 * explosions, pistons, fluids, fire, WorldEdit/FAWE when hooked, etc.). Its
 * {@code CoreProtectPreLogEvent} is emitted asynchronously for each block place/break record; we
 * use the event's target material/location as a second delta source. The listener never touches
 * the live world (async-safe); it only schedules a next-tick main-thread sync of the affected
 * block, which reads the real world and submits the target state. Duplicate delivery with the
 * Bukkit listener is harmless (idempotent).
 *
 * <p>This class is only loaded when the CoreProtect plugin is present; the dependency is provided
 * and not shaded.</p>
 */
public final class CoreProtectBridge implements Listener {
    private final StarbeamPlugin plugin;
    private final StarbeamService service;
    private long applied;
    private long ignored;

    public CoreProtectBridge(StarbeamPlugin plugin, StarbeamService service) {
        this.plugin = plugin;
        this.service = service;
    }

    public void register() {
        plugin.getServer().getPluginManager().registerEvents(this, plugin);
    }

    public long applied() {
        return applied;
    }

    public long ignored() {
        return ignored;
    }

    @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = true)
    public void onPreLog(CoreProtectPreLogEvent event) {
        // Do NOT require service.ready() here: a single-region runtime that is RESYNCING or has a
        // worker backlog is not "ready", yet its triggers must still be queued so the event bridge
        // can keep/merge them and replay the final world state once the region is quiescent again.
        if (service.world() == null) {
            return;
        }
        CoreProtectPreLogEvent.Action action = event.getAction();
        if (action != CoreProtectPreLogEvent.Action.BLOCK_PLACE
                && action != CoreProtectPreLogEvent.Action.BLOCK_BREAK) {
            return;
        }
        Location loc = event.getLocation();
        if (loc == null || loc.getWorld() == null || !loc.getWorld().getName().equals(service.world().getName())) {
            return;
        }
        final int x = loc.getBlockX(), y = loc.getBlockY(), z = loc.getBlockZ();
        try {
            // The pre-log event is async and may carry a target material that is already superseded
            // by a newer change. Use it only as a trigger; the main-thread sync reads the real
            // world (the authoritative state) and lets the runtime submit the target delta.
            // On the main thread the trigger joins the event bridge's coalescing pending set:
            // backlogged regions keep/merge the position and diff the final world once quiescent.
            // Next-tick global task (on Folia the GlobalRegionScheduler can be called from this
            // async CoreProtect thread; elsewhere this is BukkitScheduler#runTask).
            plugin.scheduler().run(() -> service.queueWorldSync(java.util.List.of(new int[]{x, y, z})));
            applied++;
        } catch (Throwable t) {
            ignored++;
            plugin.getLogger().warning("CoreProtect event schedule failed: " + t);
        }
    }
}
