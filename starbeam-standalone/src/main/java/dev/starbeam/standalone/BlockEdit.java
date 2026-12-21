package dev.starbeam.standalone;

/**
 * One direct world edit in world coordinates: make the cell a barrier (solid) or passable (air).
 *
 * <p>The standalone virtual world is binary at the engine boundary ({@code BARRIER}/{@code PASSABLE}),
 * exactly the classification the engine consumes; block names are only used for archive B metadata
 * ({@code stone}/{@code air}). A host adapter for another game maps its own block states to this
 * boolean classification before calling the service.</p>
 */
public record BlockEdit(int x, int y, int z, boolean barrier) {
    public static BlockEdit barrier(int x, int y, int z) {
        return new BlockEdit(x, y, z, true);
    }

    public static BlockEdit passable(int x, int y, int z) {
        return new BlockEdit(x, y, z, false);
    }
}
