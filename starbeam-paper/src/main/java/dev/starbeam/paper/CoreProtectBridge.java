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
        if (!service.ready()) {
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
            plugin.getServer().getScheduler().runTask(plugin,
                    () -> service.syncWorldLocations(java.util.List.of(new int[]{x, y, z})));
            applied++;
        } catch (Throwable t) {
            ignored++;
            plugin.getLogger().warning("CoreProtect event schedule failed: " + t);
        }
    }
}
