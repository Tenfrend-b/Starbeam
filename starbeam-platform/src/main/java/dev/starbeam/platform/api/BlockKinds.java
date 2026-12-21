package dev.starbeam.platform.api;

/**
 * Block-kind names passed by the shared service layer to {@link PlatformWorldEditor#setBlock}.
 * Values are plain strings ("AIR", "STONE", "GLASS") so adapters stay free to map them to their own
 * block state / registry objects. Adapters may additionally accept namespaced ids (e.g.
 * {@code "minecraft:stone"}); the shared build/set commands pass these constants.
 */
public final class BlockKinds {
    /** Air / empty space (used by break, clear and the interior of built test rooms). */
    public static final String AIR = "AIR";
    /** Default barrier block for test builds and the demo oracle (Paper uses STONE). */
    public static final String STONE = "STONE";
    /** Glass block for ad-hoc /set commands exercising the glass-house audit. */
    public static final String GLASS = "GLASS";

    private BlockKinds() {
    }
}
