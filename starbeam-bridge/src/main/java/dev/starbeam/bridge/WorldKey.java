package dev.starbeam.bridge;

/**
 * Lossless packing of a world coordinate triple into one {@code long} pending-set key.
 *
 * <p>Layout (from high to low bits): {@code x[25:0] | z[25:0] | y[11:0]}, i.e. x and z are signed
 * 26-bit values ({@code -33,554,432 .. 33,554,431}) and y is a signed 12-bit value
 * ({@code -2,048 .. 2,047}), sufficient for every Minecraft-like world and for the 1024^3 engine
 * domains placed at arbitrary world origins. This is the same key the 1.1 Paper event bridge used;
 * it lives here so both the Paper listener and the headless standalone bridge share one definition
 * instead of two copies that could drift.</p>
 *
 * <p>Pure Java, no dependencies.</p>
 */
public final class WorldKey {
    private WorldKey() {
    }

    /** Packs world coordinates into a pending-set key. */
    public static long pack(int x, int y, int z) {
        return ((long) (x & 0x3FFFFFF) << 38) | ((long) (z & 0x3FFFFFF) << 12) | (y & 0xFFF);
    }

    /** Unpacks a key produced by {@link #pack(int, int, int)} back into {@code {x, y, z}}. */
    public static int[] unpack(long k) {
        int x = (int) (k >> 38);
        int z = (int) ((k >> 12) & 0x3FFFFFF);
        int y = (int) (k & 0xFFF);
        // sign extension for negative x/z/y (the 26/12-bit fields were masked when packed)
        if (x >= 1 << 25) x -= 1 << 26;
        if (z >= 1 << 25) z -= 1 << 26;
        if (y >= 1 << 11) y -= 1 << 12;
        return new int[]{x, y, z};
    }
}
