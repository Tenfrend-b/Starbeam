package dev.starbeam.engine.archive;

/**
 * CRC/SHA mismatch, truncation, bad footer/magic, out-of-bounds or overlapping frame offsets,
 * malformed frame headers, decompression failure, illegal directory state, or a non-canonical
 * MIXED page. Never treated as an all-barrier default.
 */
public class ArchiveCorruptedException extends ArchiveFormatException {
    private static final long serialVersionUID = 1L;

    public ArchiveCorruptedException(String message) {
        super(message);
    }

    public ArchiveCorruptedException(String message, Throwable cause) {
        super(message, cause);
    }
}
