package dev.starbeam.engine.archive;

import java.util.Arrays;
import java.util.Objects;

/**
 * Internal parser/encoder for the 320-byte .sbm v2 header. Header reserved fields are written as
 * zero and ignored on read (docs/02 §6.2/§6.10); headerFlags and requiredFeatures are validated by
 * the reader before this parsed object is trusted.
 */
final class SbmHeader {
    final int formatVersion;
    final int headerBytes;
    final long headerFlags;
    final int headerCrc32c;
    final int sectorX;
    final int sectorY;
    final int sectorZ;
    final long sizeX;
    final long sizeY;
    final long sizeZ;
    final int finePageLog2;
    final int coarseCellLog2;
    final long revision;
    final long generation;
    final byte[] policyHash;
    final byte[] blockStateMappingHash;
    final long worldOriginX;
    final long worldOriginY;
    final long worldOriginZ;
    final byte[] worldKey;
    final long writerSessionId;
    final byte[] worldDurableToken;
    final long worldDurableSequence;
    final long pageDirectoryOffset;
    final long payloadEndOffset;
    final long pageDirectoryRawBytes;
    final long pageCount;
    final long mixedPageCount;
    final long requiredFeatures;
    final byte[] payloadSha256;
    final byte[] writerBuildHash;

    private SbmHeader(byte[] h) {
        this.formatVersion = u16(h, SbmV2Format.H_FORMAT_VERSION);
        this.headerBytes = u16(h, SbmV2Format.H_HEADER_BYTES);
        this.headerFlags = u32(h, SbmV2Format.H_HEADER_FLAGS);
        this.headerCrc32c = (int) u32(h, SbmV2Format.H_HEADER_CRC32C);
        this.sectorX = i32(h, SbmV2Format.H_SECTOR_X);
        this.sectorY = i32(h, SbmV2Format.H_SECTOR_Y);
        this.sectorZ = i32(h, SbmV2Format.H_SECTOR_Z);
        this.sizeX = u32(h, SbmV2Format.H_SIZE_X);
        this.sizeY = u32(h, SbmV2Format.H_SIZE_Y);
        this.sizeZ = u32(h, SbmV2Format.H_SIZE_Z);
        this.finePageLog2 = u8(h, SbmV2Format.H_FINE_PAGE_LOG2);
        this.coarseCellLog2 = u8(h, SbmV2Format.H_COARSE_CELL_LOG2);
        this.revision = u64(h, SbmV2Format.H_REVISION);
        this.generation = u64(h, SbmV2Format.H_GENERATION);
        this.policyHash = Arrays.copyOfRange(h, SbmV2Format.H_POLICY_HASH,
                SbmV2Format.H_POLICY_HASH + SbmV2Format.POLICY_HASH_BYTES);
        this.blockStateMappingHash = Arrays.copyOfRange(h, SbmV2Format.H_BLOCK_STATE_MAPPING_HASH,
                SbmV2Format.H_BLOCK_STATE_MAPPING_HASH
                        + SbmV2Format.BLOCK_STATE_MAPPING_HASH_BYTES);
        this.worldOriginX = u64(h, SbmV2Format.H_WORLD_ORIGIN_X);
        this.worldOriginY = u64(h, SbmV2Format.H_WORLD_ORIGIN_Y);
        this.worldOriginZ = u64(h, SbmV2Format.H_WORLD_ORIGIN_Z);
        this.worldKey = Arrays.copyOfRange(h, SbmV2Format.H_WORLD_KEY,
                SbmV2Format.H_WORLD_KEY + SbmV2Format.WORLD_KEY_BYTES);
        this.writerSessionId = u64(h, SbmV2Format.H_WRITER_SESSION_ID);
        this.worldDurableToken = Arrays.copyOfRange(h, SbmV2Format.H_WORLD_DURABLE_TOKEN,
                SbmV2Format.H_WORLD_DURABLE_TOKEN + SbmV2Format.WORLD_DURABLE_TOKEN_BYTES);
        this.worldDurableSequence = u64(h, SbmV2Format.H_WORLD_DURABLE_SEQUENCE);
        this.pageDirectoryOffset = u64(h, SbmV2Format.H_PAGE_DIRECTORY_OFFSET);
        this.payloadEndOffset = u64(h, SbmV2Format.H_PAYLOAD_END_OFFSET);
        this.pageDirectoryRawBytes = u32(h, SbmV2Format.H_PAGE_DIRECTORY_RAW_BYTES);
        this.pageCount = u32(h, SbmV2Format.H_PAGE_COUNT);
        this.mixedPageCount = u32(h, SbmV2Format.H_MIXED_PAGE_COUNT);
        this.requiredFeatures = u32(h, SbmV2Format.H_REQUIRED_FEATURES);
        this.payloadSha256 = Arrays.copyOfRange(h, SbmV2Format.H_PAYLOAD_SHA256,
                SbmV2Format.H_PAYLOAD_SHA256 + SbmV2Format.PAYLOAD_SHA256_BYTES);
        this.writerBuildHash = Arrays.copyOfRange(h, SbmV2Format.H_WRITER_BUILD_HASH,
                SbmV2Format.H_WRITER_BUILD_HASH + SbmV2Format.WRITER_BUILD_HASH_BYTES);
    }

    static SbmHeader parse(byte[] headerBytes) {
        Objects.requireNonNull(headerBytes, "headerBytes");
        if (headerBytes.length < SbmV2Format.HEADER_BYTES) {
            throw new IllegalArgumentException("header buffer too short");
        }
        return new SbmHeader(headerBytes);
    }

    /**
     * Encodes a complete 320-byte header, including its header CRC, from semantic metadata and
     * writer-derived fields. Throws IllegalArgumentException for wrong hash lengths.
     */
    static byte[] encode(ArchiveMetadata meta, long payloadEndOffset, int pageCount,
                         int pageDirectoryRawBytes, int mixedPageCount,
                         int requiredFeatures, byte[] payloadSha256) {
        Objects.requireNonNull(meta, "meta");
        Objects.requireNonNull(payloadSha256, "payloadSha256");
        byte[] h = new byte[SbmV2Format.HEADER_BYTES];
        System.arraycopy(SbmV2Format.magic(), 0, h, SbmV2Format.H_MAGIC, 8);
        putU16(h, SbmV2Format.H_FORMAT_VERSION, SbmV2Format.FORMAT_VERSION);
        putU16(h, SbmV2Format.H_HEADER_BYTES, SbmV2Format.HEADER_BYTES);
        putU32(h, SbmV2Format.H_HEADER_FLAGS, SbmV2Format.HEADER_FLAG_PAYLOAD_SHA256);
        putU32(h, SbmV2Format.H_HEADER_CRC32C, 0);
        putI32(h, SbmV2Format.H_SECTOR_X, meta.sectorX());
        putI32(h, SbmV2Format.H_SECTOR_Y, meta.sectorY());
        putI32(h, SbmV2Format.H_SECTOR_Z, meta.sectorZ());
        putU32(h, SbmV2Format.H_SIZE_X, meta.sizeX());
        putU32(h, SbmV2Format.H_SIZE_Y, meta.sizeY());
        putU32(h, SbmV2Format.H_SIZE_Z, meta.sizeZ());
        h[SbmV2Format.H_FINE_PAGE_LOG2] = (byte) SbmV2Format.FINE_PAGE_LOG2;
        h[SbmV2Format.H_COARSE_CELL_LOG2] = (byte) SbmV2Format.COARSE_CELL_LOG2;
        // H_RESERVED0 at 46..47 stays zero.
        putU64(h, SbmV2Format.H_REVISION, meta.revision());
        putU64(h, SbmV2Format.H_GENERATION, meta.generation());
        putExact(h, SbmV2Format.H_POLICY_HASH, meta.policyHash(),
                SbmV2Format.POLICY_HASH_BYTES, "policyHash");
        putExact(h, SbmV2Format.H_BLOCK_STATE_MAPPING_HASH, meta.blockStateMappingHash(),
                SbmV2Format.BLOCK_STATE_MAPPING_HASH_BYTES, "blockStateMappingHash");
        putU64(h, SbmV2Format.H_WORLD_ORIGIN_X, meta.worldOriginX());
        putU64(h, SbmV2Format.H_WORLD_ORIGIN_Y, meta.worldOriginY());
        putU64(h, SbmV2Format.H_WORLD_ORIGIN_Z, meta.worldOriginZ());
        putExact(h, SbmV2Format.H_WORLD_KEY, meta.worldKey(),
                SbmV2Format.WORLD_KEY_BYTES, "worldKey");
        putU64(h, SbmV2Format.H_WRITER_SESSION_ID, meta.writerSessionId());
        putExact(h, SbmV2Format.H_WORLD_DURABLE_TOKEN, meta.worldDurableToken(),
                SbmV2Format.WORLD_DURABLE_TOKEN_BYTES, "worldDurableToken");
        putU64(h, SbmV2Format.H_WORLD_DURABLE_SEQUENCE, meta.worldDurableSequence());
        putU64(h, SbmV2Format.H_PAGE_DIRECTORY_OFFSET, SbmV2Format.HEADER_BYTES);
        putU64(h, SbmV2Format.H_PAYLOAD_END_OFFSET, payloadEndOffset);
        putU32(h, SbmV2Format.H_PAGE_DIRECTORY_RAW_BYTES, pageDirectoryRawBytes);
        putU32(h, SbmV2Format.H_PAGE_COUNT, pageCount);
        putU32(h, SbmV2Format.H_MIXED_PAGE_COUNT, mixedPageCount);
        putU32(h, SbmV2Format.H_REQUIRED_FEATURES, requiredFeatures);
        // H_RESERVED1 (232) and H_RESERVED2 (236) stay zero.
        putExact(h, SbmV2Format.H_PAYLOAD_SHA256, payloadSha256,
                SbmV2Format.PAYLOAD_SHA256_BYTES, "payloadSha256");
        putExact(h, SbmV2Format.H_WRITER_BUILD_HASH, meta.writerBuildHash(),
                SbmV2Format.WRITER_BUILD_HASH_BYTES, "writerBuildHash");
        // H_RESERVED3 at 304..319 stays zero.
        int crc = SbmCrc32c.headerCrc(h);
        putU32(h, SbmV2Format.H_HEADER_CRC32C, crc);
        return h;
    }

    ArchiveMetadata toMetadata(int directoryFrameBytes, long totalFileBytes) {
        // toMetadata is called after full validation; fields were already checked by the reader.
        return ArchiveMetadata.builder()
                .formatVersion(formatVersion)
                .headerBytes(headerBytes)
                .headerFlags((int) headerFlags)
                .headerCrc32c(headerCrc32c)
                .sector(sectorX, sectorY, sectorZ)
                .size((int) sizeX, (int) sizeY, (int) sizeZ)
                .finePageLog2(finePageLog2)
                .coarseCellLog2(coarseCellLog2)
                .revision(revision)
                .generation(generation)
                .policyHash(policyHash)
                .blockStateMappingHash(blockStateMappingHash)
                .worldOrigin(worldOriginX, worldOriginY, worldOriginZ)
                .worldKey(worldKey)
                .writerSessionId(writerSessionId)
                .worldDurableToken(worldDurableToken)
                .worldDurableSequence(worldDurableSequence)
                .pageDirectoryOffset(pageDirectoryOffset)
                .payloadEndOffset(payloadEndOffset)
                .pageDirectoryRawBytes((int) pageDirectoryRawBytes)
                .pageCount((int) pageCount)
                .mixedPageCount((int) mixedPageCount)
                .requiredFeatures((int) requiredFeatures)
                .payloadSha256(payloadSha256)
                .writerBuildHash(writerBuildHash)
                .totalFileBytes(totalFileBytes)
                .directoryFrameBytes(directoryFrameBytes)
                .build();
    }

    // ------------------------------------------------------------------
    // little-endian primitives
    // ------------------------------------------------------------------
    static int u8(byte[] b, int off) {
        return b[off] & 0xFF;
    }

    static int u16(byte[] b, int off) {
        return (b[off] & 0xFF) | ((b[off + 1] & 0xFF) << 8);
    }

    static long u32(byte[] b, int off) {
        return ((long) (b[off] & 0xFF))
                | ((long) (b[off + 1] & 0xFF) << 8)
                | ((long) (b[off + 2] & 0xFF) << 16)
                | ((long) (b[off + 3] & 0xFF) << 24);
    }

    static int i32(byte[] b, int off) {
        return (int) u32(b, off);
    }

    static long u64(byte[] b, int off) {
        return ((long) (b[off] & 0xFF))
                | ((long) (b[off + 1] & 0xFF) << 8)
                | ((long) (b[off + 2] & 0xFF) << 16)
                | ((long) (b[off + 3] & 0xFF) << 24)
                | ((long) (b[off + 4] & 0xFF) << 32)
                | ((long) (b[off + 5] & 0xFF) << 40)
                | ((long) (b[off + 6] & 0xFF) << 48)
                | ((long) (b[off + 7] & 0xFF) << 56);
    }

    static void putU16(byte[] b, int off, int value) {
        b[off] = (byte) value;
        b[off + 1] = (byte) (value >>> 8);
    }

    static void putU32(byte[] b, int off, int value) {
        b[off] = (byte) value;
        b[off + 1] = (byte) (value >>> 8);
        b[off + 2] = (byte) (value >>> 16);
        b[off + 3] = (byte) (value >>> 24);
    }

    static void putI32(byte[] b, int off, int value) {
        putU32(b, off, value);
    }

    static void putU64(byte[] b, int off, long value) {
        b[off] = (byte) value;
        b[off + 1] = (byte) (value >>> 8);
        b[off + 2] = (byte) (value >>> 16);
        b[off + 3] = (byte) (value >>> 24);
        b[off + 4] = (byte) (value >>> 32);
        b[off + 5] = (byte) (value >>> 40);
        b[off + 6] = (byte) (value >>> 48);
        b[off + 7] = (byte) (value >>> 56);
    }

    static void putI64(byte[] b, int off, long value) {
        putU64(b, off, value);
    }

    private static void putExact(byte[] dst, int off, byte[] src, int expectedLength, String name) {
        Objects.requireNonNull(src, name);
        if (src.length != expectedLength) {
            throw new IllegalArgumentException(name + " must be " + expectedLength
                    + " bytes, got " + src.length);
        }
        System.arraycopy(src, 0, dst, off, expectedLength);
    }
}
