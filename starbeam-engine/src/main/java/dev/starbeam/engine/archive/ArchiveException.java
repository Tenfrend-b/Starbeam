package dev.starbeam.engine.archive;

import java.io.IOException;

/**
 * Base checked exception for archive read/write failures. Underlying IO failures stay ordinary
 * {@link IOException}s; malformed or unreadable archive data uses the typed subclasses.
 */
public class ArchiveException extends IOException {
    private static final long serialVersionUID = 1L;

    public ArchiveException(String message) {
        super(message);
    }

    public ArchiveException(String message, Throwable cause) {
        super(message, cause);
    }
}
