package io.papermc.paper.threadedregions.scheduler;

import org.bukkit.plugin.Plugin;

import java.util.function.Consumer;

/**
 * Test-only fixture mirroring the Folia 1.20.1 {@code GlobalRegionScheduler} signatures used by
 * {@code SchedulerCompat}. Not compiled into the plugin jar.
 */
public interface GlobalRegionScheduler {
    void execute(Plugin plugin, Runnable run);

    ScheduledTask run(Plugin plugin, Consumer<ScheduledTask> task);

    ScheduledTask runDelayed(Plugin plugin, Consumer<ScheduledTask> task, long delayTicks);

    ScheduledTask runAtFixedRate(Plugin plugin, Consumer<ScheduledTask> task, long initialDelayTicks, long periodTicks);

    void cancelTasks(Plugin plugin);
}
