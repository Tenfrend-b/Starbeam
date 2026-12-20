package dev.starbeam.engine.archive;

import dev.starbeam.engine.BinaryStarMap;

import java.util.Objects;

/**
 * Result of a successful full-domain load: a completely built binary map plus archive metadata.
 * A {@code LoadedSector} is never returned for a partial or corrupt archive, and loading does not
 * publish it or declare it fresh/SEALED (that remains the integration layer's decision).
 *
 * <p>Reserved field name {@code metadata} is exposed as {@code metadata()}; {@link #meta()} is a
 * convenience alias.</p>
 */
public record LoadedSector(BinaryStarMap map, ArchiveMetadata metadata) {
    public LoadedSector {
        Objects.requireNonNull(map, "map");
        Objects.requireNonNull(metadata, "metadata");
    }

    /** Alias for {@link #metadata()}. */
    public ArchiveMetadata meta() {
        return metadata;
    }
}
