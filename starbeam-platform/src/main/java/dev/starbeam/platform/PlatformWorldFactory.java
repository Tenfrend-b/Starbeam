package dev.starbeam.platform;

import dev.starbeam.platform.api.PlatformWorld;

/**
 * Adapter SPI that maps a {@link RegionSpec} (world name + world-coordinate box) to a live
 * {@link PlatformWorld} view. The shared {@link PlatformService} calls this lazily for regions that
 * were registered without a prebuilt world (for example after {@code /starbeam region load} or
 * {@code /starbeam region create}). Return {@code null} when the world is not available right now;
 * the load then fails with a message and the binding stays registered.
 *
 * <p>The returned world is used for that region's lifetime; {@link #release(PlatformWorld)} is called
 * after the region host is closed (unload/reload/remove/service close) so adapters can drop caches
 * or chunk tickets. Implementations run on the server thread.</p>
 */
@FunctionalInterface
public interface PlatformWorldFactory {
    /** Creates the world view for a region binding, or null when the world/box is unavailable. */
    PlatformWorld create(RegionSpec spec);

    /** Called after a region that obtained its world from this factory has been unloaded/closed. */
    default void release(PlatformWorld world) {
    }
}
