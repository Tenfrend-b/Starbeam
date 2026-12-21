package dev.starbeam.paper;

import dev.starbeam.paper.compat.ServerCompat;
import org.bukkit.event.EventHandler;
import org.bukkit.event.EventPriority;
import org.bukkit.event.Listener;
import world.bentobox.bentobox.api.events.island.IslandEvent;
import world.bentobox.bentobox.database.objects.Island;

/**
 * BentoBox/BSkyBlock island lifecycle integration (optional, loaded only when BentoBox is present).
 * Island creation/blueprint paste/reset/delete change blocks in bulk without normal Bukkit block
 * events, so after the island operation settles we rebuild the whole resident baseline from the
 * authoritative world. This keeps the StarMap independent of game chunks while staying in sync
 * with the island's actual state.
 */
public final class BentoBoxEvents implements Listener {
    private final StarbeamPlugin plugin;
    private final StarbeamService service;

    public BentoBoxEvents(StarbeamPlugin plugin, StarbeamService service) {
        this.plugin = plugin;
        this.service = service;
    }

    @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = true)
    public void onIslandEvent(IslandEvent event) {
        IslandEvent.Reason reason = event.getReason();
        if (reason != IslandEvent.Reason.CREATED && reason != IslandEvent.Reason.RESETTED
                && reason != IslandEvent.Reason.DELETED && reason != IslandEvent.Reason.UNREGISTERED
                && reason != IslandEvent.Reason.RANGE_CHANGE) {
            return;
        }
        Island island = event.getIsland();
        if (island == null || island.getWorld() == null || service.world() == null
                || !island.getWorld().getName().equals(service.world().getName())) {
            return;
        }
        final String reasonName = reason.name();
        final String worldName = island.getWorld().getName();
        final String islandId = island.getUniqueId() == null ? null : island.getUniqueId().toString();
        plugin.getLogger().info("BentoBox island event " + reason + " for " + islandId
                + " -> scheduling region lifecycle update");
        // Give blueprint paste / deletion cleanup a few ticks to finish, then rebuild the complete
        // resident baseline from the actual world. Queries are PENDING during the resync.
        // Global region scheduler on Folia (RegionService routes every world read to the owning
        // region thread), the normal BukkitScheduler elsewhere.
        plugin.scheduler().runLater(() -> {
            try {
                String result = service.onBentoIslandEvent(reasonName, worldName, islandId);
                plugin.getLogger().info("BentoBox region update (" + reasonName + "): " + result);
            } catch (StarbeamService.RegionLayoutException e) {
                plugin.getLogger().severe("BentoBox region layout became invalid; server shutdown requested: " + e.getMessage());
                if (!ServerCompat.isStopping(plugin.getServer())) {
                    plugin.getServer().shutdown();
                }
            } catch (Throwable t) {
                plugin.getLogger().warning("BentoBox-triggered region update failed: " + t);
            }
        }, 40L);
    }
}
