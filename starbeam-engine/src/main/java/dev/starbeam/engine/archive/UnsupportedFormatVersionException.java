package dev.starbeam.engine.archive;

/**
 * The archive is not formatVersion 2. This includes the obsolete v1 three-valued format
 * ({@code SBM1}, formatVersion 1), which must be rebuilt from the authoritative world and is
 * never migrated or interpreted as v2.
 */
public class UnsupportedFormatVersionException extends VersionMismatchException {
    private static final long serialVersionUID = 1L;

    public UnsupportedFormatVersionException(String message) {
        super(message);
    }

    public UnsupportedFormatVersionException(String message, Throwable cause) {
        super(message, cause);
    }
}
