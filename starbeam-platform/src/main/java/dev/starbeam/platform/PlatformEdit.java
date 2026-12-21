package dev.starbeam.platform;

/**
 * One world-coordinate block edit for admin/test commands ({@code set}/{@code break}/{@code build}):
 * the block at {@code (x,y,z)} should become {@code blockType}. The shared layer applies edits through
 * the adapter's {@link dev.starbeam.platform.api.PlatformWorldEditor} and then diffs the affected
 * positions through the runtime; classification (including takeover oracles) is never derived from
 * the edit itself.
 */
public record PlatformEdit(int x, int y, int z, String blockType) {
    public PlatformEdit {
        if (blockType == null || blockType.isBlank()) {
            throw new IllegalArgumentException("blockType");
        }
    }
}
