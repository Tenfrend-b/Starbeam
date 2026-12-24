package dev.starbeam.platform.api;

/**
 * Takeover-mode classifier for one platform host. While at least one oracle is registered, the host
 * stops deciding passable/barrier purely from {@link PlatformWorld#isPassable(int, int, int)} and asks
 * the registered oracles for every coordinate (baseline scan and every pending-position diff).
 *
 * <p>Oracles let an adapter or gameplay mod distinguish an airtight shell from interior decoration
 * built from ordinary solid blocks: return {@link BlockClassification#PASSABLE} for decoration even
 * when the host reports it as non-passable. Coordinates are the host's region-local coordinates,
 * exactly like {@link PlatformWorld}. The oracle runs on the thread calling
 * {@code PlatformHost.start()}, {@code tick()}, {@code flushNow()} or {@code resyncNow()} (normally the
 * platform server thread), or on the runtime's automatic-recovery thread after a queue-full fence
 * (see {@link PlatformHost}'s overflow auto-recovery; the oracle list is snapshotted without taking
 * the host lock). It must therefore be fast, non-blocking, safe to call from those threads, and must
 * not call back into the host to register/unregister or rescan.</p>
 *
 * <p>Return {@code null} (or throw) to defer to the next lower-priority oracle, and finally to the
 * world default ({@code passableByDefault}, read from {@link PlatformWorld#isPassable} just before
 * this call). Exceptions are counted in {@code stats()} and never propagate into the host tick.
 * Higher {@link #priority()} is consulted first; equal priorities keep registration order; the first
 * non-null answer wins.</p>
 */
@FunctionalInterface
public interface BlockStateOracle {
    /**
     * @param x                 region-local block X (0..sizeX-1)
     * @param y                 region-local block Y (0..sizeY-1)
     * @param z                 region-local block Z (0..sizeZ-1)
     * @param passableByDefault the host's default classification for this coordinate (true = passable)
     * @return the classification this oracle wants, or {@code null} to defer
     */
    BlockClassification classify(int x, int y, int z, boolean passableByDefault);

    /** Higher priority is consulted first; equal priorities keep registration order. */
    default int priority() {
        return 0;
    }
}
