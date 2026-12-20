package dev.starbeam.engine.archive;

/**
 * A frame uses an unknown codec id, or a known optional codec (ZSTD/LZ4) for which no
 * {@link CompressionCodec} ServiceLoader provider is registered. The archive is never
 * silently treated as all-barrier.
 */
public class UnsupportedCodecException extends UnsupportedFeatureException {
    private static final long serialVersionUID = 1L;

    public UnsupportedCodecException(String message) {
        super(message);
    }

    public UnsupportedCodecException(String message, Throwable cause) {
        super(message, cause);
    }
}
