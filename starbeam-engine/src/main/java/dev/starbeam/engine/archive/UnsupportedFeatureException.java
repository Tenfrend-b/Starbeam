package dev.starbeam.engine.archive;

/**
 * Unknown bits in requiredFeatures/headerFlags, or an unsupported logical domain size/log2
 * configuration. Also the superclass of {@link UnsupportedCodecException}.
 */
public class UnsupportedFeatureException extends ArchiveFormatException {
    private static final long serialVersionUID = 1L;

    public UnsupportedFeatureException(String message) {
        super(message);
    }

    public UnsupportedFeatureException(String message, Throwable cause) {
        super(message, cause);
    }
}
