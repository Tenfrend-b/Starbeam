package dev.starbeam.engine.archive;

/**
 * Constants of the StarMap binary archive format {@code .sbm} v2 (docs/02-starmap-and-column.md §6).
 *
 * <p>All multi-byte integers in the format are little-endian. The v2 file is:</p>
 * <pre>
 *   Header (320 B) | PageDirectory frame | Page frames ... | Footer (16 B)
 * </pre>
 */
public final class SbmV2Format {
    private SbmV2Format() {
    }

    public static final int FORMAT_VERSION = 2;
    public static final int HEADER_BYTES = 320;
    public static final int FOOTER_BYTES = 16;
    public static final int FRAME_HEADER_BYTES = 16;

    public static final int SIZE_X = 1024;
    public static final int SIZE_Y = 1024;
    public static final int SIZE_Z = 1024;
    public static final int FINE_PAGE_LOG2 = 4;
    public static final int COARSE_CELL_LOG2 = 6;
    public static final int PAGE_COUNT = 262_144;
    public static final int PAGE_DIRECTORY_RAW_BYTES = 1_048_576;
    public static final int PAGE_RAW_BYTES = 512;
    public static final int PAGE_MAX_STORED_BYTES = 4 * 1024;
    public static final int PAGE_DIRECTORY_MAX_STORED_BYTES = 2 * 1024 * 1024;

    /** Header flag bit 0: payloadSha256 is present. v2 always sets it. */
    public static final int HEADER_FLAG_PAYLOAD_SHA256 = 1;
    public static final int KNOWN_HEADER_FLAGS = HEADER_FLAG_PAYLOAD_SHA256;

    /** requiredFeatures bit 0: at least one frame is ZSTD. */
    public static final int FEATURE_ZSTD = 1;
    /** requiredFeatures bit 1: at least one frame is LZ4. */
    public static final int FEATURE_LZ4 = 1 << 1;
    public static final int KNOWN_FEATURES = FEATURE_ZSTD | FEATURE_LZ4;

    public static final int CODEC_RAW = 0;
    public static final int CODEC_DEFLATE = 1;
    public static final int CODEC_ZSTD = 2;
    public static final int CODEC_LZ4 = 3;

    /** 30-bit MIXED page-frame offsets bound the v2 payload/file size to less than 1 GiB. */
    public static final long PAGE_OFFSET_LIMIT = 1L << 30;

    // Header field offsets (bytes from the start of the file).
    public static final int H_MAGIC = 0;
    public static final int H_FORMAT_VERSION = 8;
    public static final int H_HEADER_BYTES = 10;
    public static final int H_HEADER_FLAGS = 12;
    public static final int H_HEADER_CRC32C = 16;
    public static final int H_SECTOR_X = 20;
    public static final int H_SECTOR_Y = 24;
    public static final int H_SECTOR_Z = 28;
    public static final int H_SIZE_X = 32;
    public static final int H_SIZE_Y = 36;
    public static final int H_SIZE_Z = 40;
    public static final int H_FINE_PAGE_LOG2 = 44;
    public static final int H_COARSE_CELL_LOG2 = 45;
    public static final int H_RESERVED0 = 46;
    public static final int H_REVISION = 48;
    public static final int H_GENERATION = 56;
    public static final int H_POLICY_HASH = 64;
    public static final int H_BLOCK_STATE_MAPPING_HASH = 96;
    public static final int H_WORLD_ORIGIN_X = 128;
    public static final int H_WORLD_ORIGIN_Y = 136;
    public static final int H_WORLD_ORIGIN_Z = 144;
    public static final int H_WORLD_KEY = 152;
    public static final int H_WRITER_SESSION_ID = 168;
    public static final int H_WORLD_DURABLE_TOKEN = 176;
    public static final int H_WORLD_DURABLE_SEQUENCE = 192;
    public static final int H_PAGE_DIRECTORY_OFFSET = 200;
    public static final int H_PAYLOAD_END_OFFSET = 208;
    public static final int H_PAGE_DIRECTORY_RAW_BYTES = 216;
    public static final int H_PAGE_COUNT = 220;
    public static final int H_MIXED_PAGE_COUNT = 224;
    public static final int H_REQUIRED_FEATURES = 228;
    public static final int H_RESERVED1 = 232;
    public static final int H_RESERVED2 = 236;
    public static final int H_PAYLOAD_SHA256 = 240;
    public static final int H_WRITER_BUILD_HASH = 272;
    public static final int H_RESERVED3 = 304;

    public static final int POLICY_HASH_BYTES = 32;
    public static final int BLOCK_STATE_MAPPING_HASH_BYTES = 32;
    public static final int WORLD_KEY_BYTES = 16;
    public static final int WORLD_DURABLE_TOKEN_BYTES = 16;
    public static final int WRITER_BUILD_HASH_BYTES = 32;
    public static final int PAYLOAD_SHA256_BYTES = 32;

    private static final byte[] MAGIC = {
            'S', 'B', 'M', '2', '\r', '\n', 0x1A, '\n'
    };
    /** The obsolete v1 (three-valued) magic. It is only recognized so it can be rejected clearly. */
    private static final byte[] LEGACY_V1_MAGIC = {
            'S', 'B', 'M', '1', '\r', '\n', 0x1A, '\n'
    };
    private static final byte[] END_MAGIC = {
            'S', 'B', 'M', '2', 'E', 'N', 'D', '\n'
    };

    public static byte[] magic() {
        return MAGIC.clone();
    }

    public static byte[] legacyV1Magic() {
        return LEGACY_V1_MAGIC.clone();
    }

    public static byte[] endMagic() {
        return END_MAGIC.clone();
    }

    /**
     * Returns the requiredFeatures bit contributed by a codec id: 1 for ZSTD (id 2), 2 for LZ4
     * (id 3), and 0 for the core RAW/DEFLATE codecs.
     */
    public static int featureBitForCodec(int codecId) {
        return switch (codecId) {
            case CODEC_ZSTD -> FEATURE_ZSTD;
            case CODEC_LZ4 -> FEATURE_LZ4;
            default -> 0;
        };
    }
}
