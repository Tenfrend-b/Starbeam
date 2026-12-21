package io.papermc.paper.threadedregions.scheduler;

import org.bukkit.plugin.Plugin;

import java.util.function.Consumer;

/**
 * Test-only fixture mirroring the Folia 1.20.1 {@code AsyncScheduler#runNow} signature used by
 * {@code SchedulerCompat}. Not compiled into the plugin jar.
 */
public interface AsyncScheduler {
    ScheduledTask runNow(Plugin plugin, Consumer<ScheduledTask> task);
}
