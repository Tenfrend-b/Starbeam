package dev.starbeam.engine.archive;

import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Objects;
import java.util.ServiceLoader;

/**
 * Codec lookup used by the reader and writer. The two core codecs (RAW id 0, DEFLATE id 1) are
 * always registered. Optional ZSTD (id 2) and LZ4 (id 3) codecs are discovered with
 * {@link ServiceLoader} from {@link CompressionCodec} providers on the classpath.
 *
 * <p>{@link #builtins()} and {@link #with(CompressionCodec...)} make it possible to construct a
 * registry with explicitly supplied optional codecs (used by tests and embedders that do not use
 * the service configuration). {@link #defaults()} is what the no-registry reader/writer overloads
 * use.</p>
 */
public final class CodecRegistry {
    private static final CodecRegistry BUILTINS = new CodecRegistry(Map.of(
            SbmV2Format.CODEC_RAW, RawCodec.INSTANCE,
            SbmV2Format.CODEC_DEFLATE, DeflateCodec.INSTANCE));

    private final Map<Integer, CompressionCodec> codecs;

    private CodecRegistry(Map<Integer, CompressionCodec> codecs) {
        this.codecs = Map.copyOf(codecs);
    }

    private static final class DefaultHolder {
        static final CodecRegistry INSTANCE = loadDefaults();
    }

    private static CodecRegistry loadDefaults() {
        Map<Integer, CompressionCodec> map = new LinkedHashMap<>();
        map.put(SbmV2Format.CODEC_RAW, RawCodec.INSTANCE);
        map.put(SbmV2Format.CODEC_DEFLATE, DeflateCodec.INSTANCE);
        for (CompressionCodec provider : ServiceLoader.load(CompressionCodec.class)) {
            int id = provider.id();
            if ((id == SbmV2Format.CODEC_ZSTD || id == SbmV2Format.CODEC_LZ4)
                    && !map.containsKey(id)) {
                map.put(id, provider);
            }
        }
        return new CodecRegistry(map);
    }

    /** RAW and DEFLATE only; ServiceLoader providers are not consulted. */
    public static CodecRegistry builtins() {
        return BUILTINS;
    }

    /** Core codecs plus ServiceLoader-discovered optional ZSTD/LZ4 providers. */
    public static CodecRegistry defaults() {
        return DefaultHolder.INSTANCE;
    }

    /**
     * Returns a new registry with the given optional codecs added/overridden. Extras must use
     * optional ids 2 (ZSTD) or 3 (LZ4); core ids cannot be overridden.
     */
    public CodecRegistry with(CompressionCodec... extras) {
        Objects.requireNonNull(extras, "extras");
        Map<Integer, CompressionCodec> map = new LinkedHashMap<>(codecs);
        for (CompressionCodec codec : extras) {
            Objects.requireNonNull(codec, "codec");
            int id = codec.id();
            if (id != SbmV2Format.CODEC_ZSTD && id != SbmV2Format.CODEC_LZ4) {
                throw new IllegalArgumentException("extra CompressionCodec must use optional id 2 "
                        + "(ZSTD) or 3 (LZ4), got " + id);
            }
            map.put(id, codec);
        }
        return new CodecRegistry(map);
    }

    /** True when a codec implementation is registered for the id. */
    public boolean supports(int codecId) {
        return codecs.containsKey(codecId);
    }

    /**
     * Returns the codec for an id or throws a typed error. Missing optional codecs and unknown
     * ids are never silently treated as RAW/empty.
     */
    public CompressionCodec require(int codecId) throws UnsupportedCodecException {
        CompressionCodec codec = codecs.get(codecId);
        if (codec != null) {
            return codec;
        }
        if (codecId == SbmV2Format.CODEC_ZSTD) {
            throw new UnsupportedCodecException("ZSTD codec (id 2) is required by this archive, "
                    + "but no CompressionCodec ServiceLoader provider is registered");
        }
        if (codecId == SbmV2Format.CODEC_LZ4) {
            throw new UnsupportedCodecException("LZ4 codec (id 3) is required by this archive, "
                    + "but no CompressionCodec ServiceLoader provider is registered");
        }
        throw new UnsupportedCodecException("unsupported codec id " + codecId
                + " (known ids: 0=RAW, 1=DEFLATE, 2=ZSTD, 3=LZ4)");
    }

    /** Bit mask of optional frame features supported by this registry (bit0 ZSTD, bit1 LZ4). */
    public int supportedFeatureBits() {
        int bits = 0;
        if (supports(SbmV2Format.CODEC_ZSTD)) {
            bits |= SbmV2Format.FEATURE_ZSTD;
        }
        if (supports(SbmV2Format.CODEC_LZ4)) {
            bits |= SbmV2Format.FEATURE_LZ4;
        }
        return bits;
    }
}
