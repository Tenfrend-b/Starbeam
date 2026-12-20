package dev.starbeam.engine.archive;

/**
 * The archive is structurally not a valid supported .sbm v2 file (as opposed to an IO error).
 *
 * <p>Hierarchy note: {@link ArchiveCorruptedException}, {@link VersionMismatchException},
 * {@link UnsupportedFeatureException}, {@link UnsupportedCodecException} and
 * {@link PolicyMismatchException} are more specific format/load rejections. Catch
 * {@link ArchiveException} to handle every typed archive failure, or the specific type where
 * the caller needs to distinguish recovery paths.</p>
 */
public class ArchiveFormatException extends ArchiveException {
    private static final long serialVersionUID = 1L;

    public ArchiveFormatException(String message) {
        super(message);
    }

    public ArchiveFormatException(String message, Throwable cause) {
        super(message, cause);
    }
}
