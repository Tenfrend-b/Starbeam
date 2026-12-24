package dev.starbeam.platform.api;

/**
 * The only world view a platform adapter must implement. One {@code PlatformHost} owns one region
 * (one domain) of one host world; all coordinates in this interface and in
 * {@link StarbeamPlatformAPI} are <b>region-local</b> ({@code x in 0..sizeX-1}, etc.). The adapter
 * maps host world coordinates to local coordinates (subtract its origin) before notifying or
 * querying, and maps local coordinates back when it reacts to a result.
 *
 * <p>{@link #isPassable(int, int, int)} is the default, pure classification: the adapter reads the
 * real block at the mapped host position and decides whether it is passable (air/fluid/non-solid).
 * The host reads it on the thread calling {@code start()}, {@code tick()}, {@code flushNow()} or
 * {@code resyncNow()} (normally the server thread), so the read must see the live, authoritative
 * block state at that moment. The same read is also performed on the runtime's automatic-recovery
 * thread when a queue-full fence triggers a full baseline rebuild, so adapters must make
 * {@code isPassable} safe for that thread (read-only, non-blocking). All three extents must be in
 * {@code 1..1024}; the engine's backing map is padded to the next multiple of 16, and padded cells
 * outside the world extents are treated as BARRIER (fail-closed outside boundary). Use multiples of
 * 16 to avoid padding.</p>
 */
public interface PlatformWorld {
    /** Host world name used for display; must not be null. */
    String name();

    /** Region extent along X, 1..1024. */
    int sizeX();

    /** Region extent along Y, 1..1024. */
    int sizeY();

    /** Region extent along Z, 1..1024. */
    int sizeZ();

    /**
     * Pure default classification of a region-local position: true = passable (open air), false =
     * barrier. The host only calls this for in-bounds coordinates.
     */
    boolean isPassable(int x, int y, int z);

    /** True when the local position lies inside this region's declared extents. */
    default boolean contains(int x, int y, int z) {
        return x >= 0 && y >= 0 && z >= 0 && x < sizeX() && y < sizeY() && z < sizeZ();
    }

    /**
     * Block identifier at a region-local position, used for group-archive B entries, glass-house
     * detection and diagnostics. Adapters should return a stable name (e.g. {@code "minecraft:stone"},
     * {@code "STONE"} or a registry id); return {@code "?"} when unknown. Purely informational for
     * the seal engine: classification still comes from {@link #isPassable} or takeover oracles.
     */
    default String blockType(int x, int y, int z) {
        return "?";
    }

    /**
     * True when the block at this local position should be treated as glass by the glass-house audit
     * ({@code /starbeam glass}). The default derives from {@link #blockType}: {@code glass},
     * {@code *_glass} and namespaced forms such as {@code minecraft:white_stained_glass} count.
     * Adapters with a dedicated glass predicate should override this.
     */
    default boolean isGlass(int x, int y, int z) {
        String t = blockType(x, y, z);
        if (t == null) {
            return false;
        }
        String s = t.trim().toLowerCase(java.util.Locale.ROOT);
        int colon = s.indexOf(':');
        if (colon >= 0) {
            s = s.substring(colon + 1);
        }
        return s.equals("glass") || s.endsWith("_glass");
    }
}
