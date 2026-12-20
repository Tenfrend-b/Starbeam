package dev.starbeam.engine.archive;

import java.nio.file.Path;
import java.util.Objects;

/**
 * Result of an atomic archive save.
 *
 * @param metadata     metadata describing the file that was written (all derived fields filled)
 * @param bytesWritten total file length written
 * @param target       normalized absolute target path
 * @param backupPath   path of the retained previous-generation backup, or null when none was made
 */
public record ArchiveWriteResult(ArchiveMetadata metadata, long bytesWritten, Path target, Path backupPath) {
    public ArchiveWriteResult {
        Objects.requireNonNull(metadata, "metadata");
        Objects.requireNonNull(target, "target");
        if (bytesWritten < 0) {
            throw new IllegalArgumentException("bytesWritten must be non-negative");
        }
    }

    public boolean hasBackup() {
        return backupPath != null;
    }
}
