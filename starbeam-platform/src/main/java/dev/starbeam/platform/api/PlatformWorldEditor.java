package dev.starbeam.platform.api;

/**
 * Optional write SPI for a {@link PlatformWorld}: implement it when the shared admin commands
 * ({@code set}, {@code break}, {@code build}) should be able to change blocks. Adapters that expose
 * read-only world views simply do not implement it; edit commands then fail with a clear message
 * instead of throwing.
 *
 * <p>Coordinates are region-local, like {@link PlatformWorld}. All calls happen on the thread that
 * executes the command / drives the host (normally the server thread), never concurrently with a
 * tick from the shared layer. {@code blockType} is one of the {@link BlockKinds} constants
 * ({@code "AIR"}, {@code "STONE"}, {@code "GLASS"}) or, for ad-hoc {@code /starbeam set}, a
 * block name supplied by the admin (adapters should accept their own block ids / namespaced ids).</p>
 */
public interface PlatformWorldEditor {
    /** True when {@link #setBlock} is supported for this world. */
    boolean isWritable();

    /**
     * Sets the block at a region-local position.
     *
     * @return true when the write was applied (or the block already had that kind); false when the
     *         kind is unknown or the write is not possible (the shared layer reports a failure)
     */
    boolean setBlock(int x, int y, int z, String blockType);
}
