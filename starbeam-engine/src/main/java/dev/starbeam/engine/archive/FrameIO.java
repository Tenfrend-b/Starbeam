package dev.starbeam.engine.archive;

import java.io.IOException;
import java.util.List;
import java.util.Objects;

/**
 * Shared 16-byte frame header encoding/decoding and bounded compression logic for directory and
 * page frames (docs/02 §6.4).
 */
final class FrameIO {
    private FrameIO() {
    }

    record DecodedFrame(byte[] raw, int codecId, int storedLen) {
    }

    static final class EncodedFrame {
        final int codecId;
        final byte[] bytes;
        final int storedLen;

        EncodedFrame(int codecId, byte[] bytes, int storedLen) {
            this.codecId = codecId;
            this.bytes = bytes;
            this.storedLen = storedLen;
        }
    }

    /**
     * Reads and validates one frame at {@code offset}, bounded by {@code payloadEnd}. The frame's
     * codec, flags, lengths, stored bounds, decompressed length and CRC32C are all checked before
     * any bytes are returned.
     */
    static DecodedFrame readFrame(ByteSource source, CodecRegistry registry, long offset,
                                  long payloadEnd, int expectedRawLen, int maxStoredLen,
                                  long requiredFeatures, String label) throws IOException {
        Objects.requireNonNull(source, "source");
        Objects.requireNonNull(registry, "registry");
        if (offset < 0 || offset > payloadEnd - SbmV2Format.FRAME_HEADER_BYTES) {
            throw new ArchiveCorruptedException(label + ": frame offset " + offset
                    + " is outside payload [0, " + payloadEnd + ")");
        }
        byte[] frameHeader = new byte[SbmV2Format.FRAME_HEADER_BYTES];
        source.readFully(offset, frameHeader, 0, SbmV2Format.FRAME_HEADER_BYTES);

        int codecId = SbmHeader.u8(frameHeader, 0);
        int frameFlags = SbmHeader.u8(frameHeader, 1);
        // bytes 2..3 are reserved: writer writes 0, reader ignores non-semantic reserved bits.
        long rawLen = SbmHeader.u32(frameHeader, 4);
        long storedLen = SbmHeader.u32(frameHeader, 8);
        long rawCrc = SbmHeader.u32(frameHeader, 12);

        if (frameFlags != 0) {
            throw new ArchiveCorruptedException(label + ": frameFlags must be 0 in v2, got 0x"
                    + Integer.toHexString(frameFlags));
        }
        if (rawLen != expectedRawLen) {
            throw new ArchiveCorruptedException(label + ": rawLen must be " + expectedRawLen
                    + ", got " + rawLen);
        }
        if (storedLen <= 0 || storedLen > maxStoredLen) {
            throw new ArchiveCorruptedException(label + ": storedLen " + storedLen
                    + " outside allowed range [1, " + maxStoredLen + "]");
        }
        if (storedLen > payloadEnd - offset - SbmV2Format.FRAME_HEADER_BYTES) {
            throw new ArchiveCorruptedException(label + ": stored bytes [" + (offset + 16) + ", "
                    + (offset + 16 + storedLen) + ") exceed payloadEndOffset " + payloadEnd);
        }
        if (codecId != SbmV2Format.CODEC_RAW && codecId != SbmV2Format.CODEC_DEFLATE
                && codecId != SbmV2Format.CODEC_ZSTD && codecId != SbmV2Format.CODEC_LZ4) {
            throw new UnsupportedCodecException(label + ": unsupported codecId " + codecId
                    + " (known ids: 0=RAW, 1=DEFLATE, 2=ZSTD, 3=LZ4)");
        }
        if (codecId == SbmV2Format.CODEC_ZSTD
                && (requiredFeatures & SbmV2Format.FEATURE_ZSTD) == 0) {
            throw new ArchiveFormatException(label + ": frame uses ZSTD (id 2) but "
                    + "requiredFeatures bit0 is not set");
        }
        if (codecId == SbmV2Format.CODEC_LZ4
                && (requiredFeatures & SbmV2Format.FEATURE_LZ4) == 0) {
            throw new ArchiveFormatException(label + ": frame uses LZ4 (id 3) but "
                    + "requiredFeatures bit1 is not set");
        }
        CompressionCodec codec = registry.require(codecId);
        byte[] stored = new byte[(int) storedLen];
        source.readFully(offset + SbmV2Format.FRAME_HEADER_BYTES, stored, 0, (int) storedLen);
        byte[] raw;
        try {
            raw = codec.decode(stored, (int) rawLen);
        } catch (RuntimeException e) {
            throw new ArchiveCorruptedException(label + ": failed to decode "
                    + codecName(codecId) + " frame: " + e.getMessage(), e);
        }
        if (raw == null || raw.length != expectedRawLen) {
            throw new ArchiveCorruptedException(label + ": decoded length "
                    + (raw == null ? "<null>" : raw.length) + " does not match rawLen "
                    + expectedRawLen);
        }
        int computedCrc = SbmCrc32c.of(raw);
        if (SbmCrc32c.unsigned(computedCrc) != rawCrc) {
            throw new ArchiveCorruptedException(label + ": rawCrc32c mismatch: stored "
                    + SbmCrc32c.toHex((int) rawCrc) + ", computed " + SbmCrc32c.toHex(computedCrc));
        }
        return new DecodedFrame(raw, codecId, (int) storedLen);
    }

    /**
     * Selects the smallest encoding among RAW and the configured compression candidates. RAW wins
     * ties and any compression that is not strictly smaller; candidate order breaks ties between
     * compression codecs.
     */
    static EncodedFrame encodeBest(byte[] raw, List<CompressionCodec> candidates, int level,
                                   int maxStoredLen, String label) throws IOException {
        Objects.requireNonNull(raw, "raw");
        Objects.requireNonNull(candidates, "candidates");
        if (raw.length == 0 || raw.length > maxStoredLen) {
            throw new ArchiveException(label + ": raw length " + raw.length
                    + " is outside [1, " + maxStoredLen + "]");
        }
        byte[] bestStored = raw;
        int bestCodec = SbmV2Format.CODEC_RAW;
        for (CompressionCodec candidate : candidates) {
            int id = candidate.id();
            if (id == SbmV2Format.CODEC_RAW) {
                continue;
            }
            byte[] stored;
            try {
                stored = candidate.encode(raw, level);
            } catch (RuntimeException e) {
                throw new ArchiveException(label + ": codec " + id + " encode failed: "
                        + e.getMessage(), e);
            }
            if (stored == null) {
                throw new ArchiveException(label + ": codec " + id + " returned null");
            }
            if (stored.length == 0) {
                throw new ArchiveException(label + ": codec " + id + " returned an empty payload");
            }
            if (stored.length > maxStoredLen) {
                // Cannot be chosen: RAW/another candidate is always within the limit.
                continue;
            }
            if (stored.length < bestStored.length) {
                bestStored = stored;
                bestCodec = id;
            }
        }
        return new EncodedFrame(bestCodec, buildFrame(bestCodec, raw, bestStored), bestStored.length);
    }

    /**
     * Re-encodes with the codec chosen during planning (used for the second pass of a file save).
     * The caller verifies that the total frame length matches the planned length.
     */
    static EncodedFrame encodeWithChosen(byte[] raw, int chosenCodec, CodecRegistry registry,
                                         int level, int maxStoredLen, String label)
            throws IOException {
        Objects.requireNonNull(raw, "raw");
        Objects.requireNonNull(registry, "registry");
        if (chosenCodec == SbmV2Format.CODEC_RAW) {
            return new EncodedFrame(SbmV2Format.CODEC_RAW, buildFrame(chosenCodec, raw, raw),
                    raw.length);
        }
        CompressionCodec codec = registry.require(chosenCodec);
        byte[] stored;
        try {
            stored = codec.encode(raw, level);
        } catch (RuntimeException e) {
            throw new ArchiveException(label + ": codec " + chosenCodec + " encode failed: "
                    + e.getMessage(), e);
        }
        if (stored == null || stored.length == 0 || stored.length > maxStoredLen) {
            throw new ArchiveException(label + ": codec " + chosenCodec + " produced invalid "
                    + "stored length " + (stored == null ? "<null>" : stored.length));
        }
        return new EncodedFrame(chosenCodec, buildFrame(chosenCodec, raw, stored), stored.length);
    }

    private static byte[] buildFrame(int codecId, byte[] raw, byte[] stored) {
        byte[] frame = new byte[SbmV2Format.FRAME_HEADER_BYTES + stored.length];
        frame[0] = (byte) codecId;
        frame[1] = 0; // frameFlags
        // bytes 2..3 reserved = 0
        SbmHeader.putU32(frame, 4, raw.length);
        SbmHeader.putU32(frame, 8, stored.length);
        SbmHeader.putU32(frame, 12, SbmCrc32c.of(raw));
        System.arraycopy(stored, 0, frame, SbmV2Format.FRAME_HEADER_BYTES, stored.length);
        return frame;
    }

    /** Encodes 64 PASSABLE-bitmap words (1 = PASSABLE) as 512 little-endian bytes. */
    static byte[] encodeWords(long[] words) {
        Objects.requireNonNull(words, "words");
        if (words.length != 64) {
            throw new IllegalArgumentException("page bitmap must have 64 words, got " + words.length);
        }
        byte[] raw = new byte[SbmV2Format.PAGE_RAW_BYTES];
        for (int i = 0; i < 64; i++) {
            SbmHeader.putU64(raw, i * 8, words[i]);
        }
        return raw;
    }

    /** Decodes 512 bytes into 64 little-endian PASSABLE-bitmap words. */
    static long[] decodeWords(byte[] raw) {
        Objects.requireNonNull(raw, "raw");
        if (raw.length != SbmV2Format.PAGE_RAW_BYTES) {
            throw new IllegalArgumentException("page payload must be 512 bytes, got " + raw.length);
        }
        long[] words = new long[64];
        for (int i = 0; i < 64; i++) {
            words[i] = SbmHeader.u64(raw, i * 8);
        }
        return words;
    }

    static String codecName(int codecId) {
        return switch (codecId) {
            case SbmV2Format.CODEC_RAW -> "RAW";
            case SbmV2Format.CODEC_DEFLATE -> "DEFLATE";
            case SbmV2Format.CODEC_ZSTD -> "ZSTD";
            case SbmV2Format.CODEC_LZ4 -> "LZ4";
            default -> "codec#" + codecId;
        };
    }
}
