package io.papermc.paper.threadedregions.scheduler;

import org.bukkit.World;
import org.bukkit.plugin.Plugin;

import java.util.function.Consumer;

/**
 * Test-only fixture mirroring the Folia 1.20.1 {@code RegionScheduler#run} signature used by
 * {@code SchedulerCompat}'s region-thread world access. Not compiled into the plugin jar.
 */
public interface RegionScheduler {
    ScheduledTask run(Plugin plugin, World world, int chunkX, int chunkZ, Consumer<ScheduledTask> task);
}
