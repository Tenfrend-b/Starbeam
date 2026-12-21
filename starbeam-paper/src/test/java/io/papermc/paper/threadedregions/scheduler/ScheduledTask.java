package io.papermc.paper.threadedregions.scheduler;

/**
 * Test-only fixture mirroring the Folia scheduler callback type closely enough to exercise
 * {@code SchedulerCompat}'s reflection. Not compiled into the plugin jar.
 */
public interface ScheduledTask {
    void cancel();
}
