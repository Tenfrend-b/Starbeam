package dev.starbeam.platform.audit;

import dev.starbeam.platform.command.PlatformCommandSource;

/**
 * Optional platform hook for rendering {@link VisualizationData}: particles/overlays are entirely
 * the adapter's job. The shared layer computes the data and calls {@link #show} on the tick/command
 * thread; the adapter (or its scheduler) refreshes the points until {@link VisualizationData#endAtMillis()}
 * and clears them on {@link #stop}. When no sink is registered, {@code /starbeam viz} still prints
 * the data summary and samples, so the feature is available without particles.
 */
public interface VisualizationSink {
    /** Starts or replaces the active visualization for the given command source's viewers. */
    void show(PlatformCommandSource source, VisualizationData data);

    /** Stops any active visualization (for the given source / all viewers). */
    default void stop(PlatformCommandSource source) {
    }
}
