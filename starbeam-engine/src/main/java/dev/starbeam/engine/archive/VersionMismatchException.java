package dev.starbeam.engine.archive;

/** The archive declares a format version this reader does not support. */
public class VersionMismatchException extends ArchiveFormatException {
    private static final long serialVersionUID = 1L;

    public VersionMismatchException(String message) {
        super(message);
    }

    public VersionMismatchException(String message, Throwable cause) {
        super(message, cause);
    }
}
