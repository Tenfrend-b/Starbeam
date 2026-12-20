package dev.starbeam.engine.archive;

import java.util.Objects;

/**
 * In-memory encoded archive and the metadata describing it.
 *
 * <p>{@link #bytes()} returns the internal array for efficiency; callers own the returned array
 * and must not expect it to stay unchanged if they mutate it. Use {@link SbmV2Writer#writeToBytes}
 * or {@link SbmV2Writer#write} for normal use.</p>
 */
public record EncodedArchive(byte[] bytes, ArchiveMetadata metadata) {
    public EncodedArchive {
        Objects.requireNonNull(bytes, "bytes");
        Objects.requireNonNull(metadata, "metadata");
    }
}
