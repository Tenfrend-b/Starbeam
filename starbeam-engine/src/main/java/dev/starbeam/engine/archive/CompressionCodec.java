package dev.starbeam.engine.archive;

/**
 * Optional compression SPI for .sbm v2 frames, loaded through {@link java.util.ServiceLoader}.
 *
 * <p>Ids 0 (RAW) and 1 (DEFLATE/zlib) are built in. Ids 2 (ZSTD) and 3 (LZ4) are reserved for
 * conforming optional providers (ZSTD frame / LZ4 frame streams). The archive core contains no
 * third-party codec dependency; an archive that needs a missing provider is rejected with
 * {@link UnsupportedCodecException}.</p>
 *
 * <p>Implementations must be stateless/thread-safe, deterministic for a fixed input and level,
 * and must reject malformed input. {@code decode} must return exactly {@code rawLength} bytes or
 * throw an unchecked exception; it must not return a truncated/expanded buffer.</p>
 */
public interface CompressionCodec {
    /** Codec id stored in the frame header: 2 (ZSTD) or 3 (LZ4) for plugins. */
    int id();

    /**
     * Encodes {@code raw}. {@code level} is the writer's compression level (-1..9); providers may
     * map it to their own level range.
     */
    byte[] encode(byte[] raw, int level);

    /**
     * Decodes {@code stored} to exactly {@code rawLength} bytes. Throws an unchecked exception
     * (for example {@link IllegalArgumentException}) for invalid or truncated streams.
     */
    byte[] decode(byte[] stored, int rawLength);
}
