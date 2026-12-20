package dev.starbeam.engine.archive;

import java.util.Arrays;
import java.util.HexFormat;
import java.util.Objects;

/**
 * Immutable metadata of a .sbm v2 archive (docs/02-starmap-and-column.md §6.2/§6.6/§9.3).
 *
 * <p>An instance describes both the header and useful derived layout diagnostics. When passed to
 * {@link SbmV2Writer}, only the semantic binding fields are consumed: revision, generation,
 * sector labels, policyHash, blockStateMappingHash, worldOrigin, worldKey, writerSessionId,
 * worldDurableToken, worldDurableSequence and writerBuildHash. Format constants, offsets, counts,
 * requiredFeatures, payloadSha256 and directory/frame sizes are always derived from the map and
 * encoded frames and are written back into the returned metadata. Use {@link #toBuilder()} on a
 * loaded metadata object to prepare a new save.</p>
 *
 * <p>All byte-array getters return defensive copies. The default builder values for hashes/tokens
 * are all-zero arrays of the proper length (per the format, a zero worldKey/durable token means
 * "unset"); callers should set real policy/mapping hashes before writing.</p>
 */
public final class ArchiveMetadata {
    private final int formatVersion;
    private final int headerBytes;
    private final int headerFlags;
    private final int headerCrc32c;
    private final int sectorX;
    private final int sectorY;
    private final int sectorZ;
    private final int sizeX;
    private final int sizeY;
    private final int sizeZ;
    private final int finePageLog2;
    private final int coarseCellLog2;
    private final long revision;
    private final long generation;
    private final byte[] policyHash;
    private final byte[] blockStateMappingHash;
    private final long worldOriginX;
    private final long worldOriginY;
    private final long worldOriginZ;
    private final byte[] worldKey;
    private final long writerSessionId;
    private final byte[] worldDurableToken;
    private final long worldDurableSequence;
    private final long pageDirectoryOffset;
    private final long payloadEndOffset;
    private final int pageDirectoryRawBytes;
    private final int pageCount;
    private final int mixedPageCount;
    private final int requiredFeatures;
    private final byte[] payloadSha256;
    private final byte[] writerBuildHash;
    private final long totalFileBytes;
    private final int directoryFrameBytes;

    private ArchiveMetadata(Builder b) {
        this.formatVersion = b.formatVersion;
        this.headerBytes = b.headerBytes;
        this.headerFlags = b.headerFlags;
        this.headerCrc32c = b.headerCrc32c;
        this.sectorX = b.sectorX;
        this.sectorY = b.sectorY;
        this.sectorZ = b.sectorZ;
        this.sizeX = b.sizeX;
        this.sizeY = b.sizeY;
        this.sizeZ = b.sizeZ;
        this.finePageLog2 = b.finePageLog2;
        this.coarseCellLog2 = b.coarseCellLog2;
        this.revision = b.revision;
        this.generation = b.generation;
        this.policyHash = b.policyHash;
        this.blockStateMappingHash = b.blockStateMappingHash;
        this.worldOriginX = b.worldOriginX;
        this.worldOriginY = b.worldOriginY;
        this.worldOriginZ = b.worldOriginZ;
        this.worldKey = b.worldKey;
        this.writerSessionId = b.writerSessionId;
        this.worldDurableToken = b.worldDurableToken;
        this.worldDurableSequence = b.worldDurableSequence;
        this.pageDirectoryOffset = b.pageDirectoryOffset;
        this.payloadEndOffset = b.payloadEndOffset;
        this.pageDirectoryRawBytes = b.pageDirectoryRawBytes;
        this.pageCount = b.pageCount;
        this.mixedPageCount = b.mixedPageCount;
        this.requiredFeatures = b.requiredFeatures;
        this.payloadSha256 = b.payloadSha256;
        this.writerBuildHash = b.writerBuildHash;
        this.totalFileBytes = b.totalFileBytes;
        this.directoryFrameBytes = b.directoryFrameBytes;
    }

    public static Builder builder() {
        return new Builder();
    }

    public Builder toBuilder() {
        Builder b = new Builder();
        b.formatVersion = formatVersion;
        b.headerBytes = headerBytes;
        b.headerFlags = headerFlags;
        b.headerCrc32c = headerCrc32c;
        b.sectorX = sectorX;
        b.sectorY = sectorY;
        b.sectorZ = sectorZ;
        b.sizeX = sizeX;
        b.sizeY = sizeY;
        b.sizeZ = sizeZ;
        b.finePageLog2 = finePageLog2;
        b.coarseCellLog2 = coarseCellLog2;
        b.revision = revision;
        b.generation = generation;
        b.policyHash = policyHash.clone();
        b.blockStateMappingHash = blockStateMappingHash.clone();
        b.worldOriginX = worldOriginX;
        b.worldOriginY = worldOriginY;
        b.worldOriginZ = worldOriginZ;
        b.worldKey = worldKey.clone();
        b.writerSessionId = writerSessionId;
        b.worldDurableToken = worldDurableToken.clone();
        b.worldDurableSequence = worldDurableSequence;
        b.pageDirectoryOffset = pageDirectoryOffset;
        b.payloadEndOffset = payloadEndOffset;
        b.pageDirectoryRawBytes = pageDirectoryRawBytes;
        b.pageCount = pageCount;
        b.mixedPageCount = mixedPageCount;
        b.requiredFeatures = requiredFeatures;
        b.payloadSha256 = payloadSha256.clone();
        b.writerBuildHash = writerBuildHash.clone();
        b.totalFileBytes = totalFileBytes;
        b.directoryFrameBytes = directoryFrameBytes;
        return b;
    }

    public int formatVersion() {
        return formatVersion;
    }

    public int headerBytes() {
        return headerBytes;
    }

    public int headerFlags() {
        return headerFlags;
    }

    public int headerCrc32c() {
        return headerCrc32c;
    }

    public int sectorX() {
        return sectorX;
    }

    public int sectorY() {
        return sectorY;
    }

    public int sectorZ() {
        return sectorZ;
    }

    public int sizeX() {
        return sizeX;
    }

    public int sizeY() {
        return sizeY;
    }

    public int sizeZ() {
        return sizeZ;
    }

    public int finePageLog2() {
        return finePageLog2;
    }

    public int coarseCellLog2() {
        return coarseCellLog2;
    }

    public long revision() {
        return revision;
    }

    public long generation() {
        return generation;
    }

    public byte[] policyHash() {
        return policyHash.clone();
    }

    public byte[] blockStateMappingHash() {
        return blockStateMappingHash.clone();
    }

    public long worldOriginX() {
        return worldOriginX;
    }

    public long worldOriginY() {
        return worldOriginY;
    }

    public long worldOriginZ() {
        return worldOriginZ;
    }

    public byte[] worldKey() {
        return worldKey.clone();
    }

    public long writerSessionId() {
        return writerSessionId;
    }

    public byte[] worldDurableToken() {
        return worldDurableToken.clone();
    }

    public long worldDurableSequence() {
        return worldDurableSequence;
    }

    public long pageDirectoryOffset() {
        return pageDirectoryOffset;
    }

    public long payloadEndOffset() {
        return payloadEndOffset;
    }

    /** Payload length in bytes: {@code payloadEndOffset - pageDirectoryOffset}. */
    public long payloadLength() {
        return payloadEndOffset - pageDirectoryOffset;
    }

    public int pageDirectoryRawBytes() {
        return pageDirectoryRawBytes;
    }

    public int pageCount() {
        return pageCount;
    }

    public int mixedPageCount() {
        return mixedPageCount;
    }

    public int requiredFeatures() {
        return requiredFeatures;
    }

    public byte[] payloadSha256() {
        return payloadSha256.clone();
    }

    public byte[] writerBuildHash() {
        return writerBuildHash.clone();
    }

    /** Actual file length: {@code payloadEndOffset + 16} (footer included). */
    public long totalFileBytes() {
        return totalFileBytes;
    }

    /** Total bytes of the directory frame, including its 16-byte frame header. */
    public int directoryFrameBytes() {
        return directoryFrameBytes;
    }

    @Override
    public boolean equals(Object other) {
        if (this == other) {
            return true;
        }
        if (!(other instanceof ArchiveMetadata that)) {
            return false;
        }
        return formatVersion == that.formatVersion
                && headerBytes == that.headerBytes
                && headerFlags == that.headerFlags
                && headerCrc32c == that.headerCrc32c
                && sectorX == that.sectorX && sectorY == that.sectorY && sectorZ == that.sectorZ
                && sizeX == that.sizeX && sizeY == that.sizeY && sizeZ == that.sizeZ
                && finePageLog2 == that.finePageLog2 && coarseCellLog2 == that.coarseCellLog2
                && revision == that.revision && generation == that.generation
                && Arrays.equals(policyHash, that.policyHash)
                && Arrays.equals(blockStateMappingHash, that.blockStateMappingHash)
                && worldOriginX == that.worldOriginX && worldOriginY == that.worldOriginY
                && worldOriginZ == that.worldOriginZ
                && Arrays.equals(worldKey, that.worldKey)
                && writerSessionId == that.writerSessionId
                && Arrays.equals(worldDurableToken, that.worldDurableToken)
                && worldDurableSequence == that.worldDurableSequence
                && pageDirectoryOffset == that.pageDirectoryOffset
                && payloadEndOffset == that.payloadEndOffset
                && pageDirectoryRawBytes == that.pageDirectoryRawBytes
                && pageCount == that.pageCount && mixedPageCount == that.mixedPageCount
                && requiredFeatures == that.requiredFeatures
                && Arrays.equals(payloadSha256, that.payloadSha256)
                && Arrays.equals(writerBuildHash, that.writerBuildHash)
                && totalFileBytes == that.totalFileBytes
                && directoryFrameBytes == that.directoryFrameBytes;
    }

    @Override
    public int hashCode() {
        int result = Objects.hash(formatVersion, headerBytes, headerFlags, headerCrc32c,
                sectorX, sectorY, sectorZ, sizeX, sizeY, sizeZ, finePageLog2, coarseCellLog2,
                revision, generation, worldOriginX, worldOriginY, worldOriginZ, writerSessionId,
                worldDurableSequence, pageDirectoryOffset, payloadEndOffset, pageDirectoryRawBytes,
                pageCount, mixedPageCount, requiredFeatures, totalFileBytes, directoryFrameBytes);
        result = 31 * result + Arrays.hashCode(policyHash);
        result = 31 * result + Arrays.hashCode(blockStateMappingHash);
        result = 31 * result + Arrays.hashCode(worldKey);
        result = 31 * result + Arrays.hashCode(worldDurableToken);
        result = 31 * result + Arrays.hashCode(payloadSha256);
        result = 31 * result + Arrays.hashCode(writerBuildHash);
        return result;
    }

    @Override
    public String toString() {
        HexFormat hex = HexFormat.of();
        return "ArchiveMetadata[formatVersion=" + formatVersion
                + ", revision=" + revision + ", generation=" + generation
                + ", sector=(" + sectorX + "," + sectorY + "," + sectorZ + ")"
                + ", size=" + sizeX + "x" + sizeY + "x" + sizeZ
                + ", worldOrigin=(" + worldOriginX + "," + worldOriginY + "," + worldOriginZ + ")"
                + ", worldKey=" + hex.formatHex(worldKey)
                + ", writerSessionId=" + writerSessionId
                + ", worldDurableSequence=" + worldDurableSequence
                + ", mixedPageCount=" + mixedPageCount
                + ", pageCount=" + pageCount
                + ", requiredFeatures=0x" + Integer.toHexString(requiredFeatures)
                + ", pageDirectoryOffset=" + pageDirectoryOffset
                + ", payloadEndOffset=" + payloadEndOffset
                + ", totalFileBytes=" + totalFileBytes
                + ", directoryFrameBytes=" + directoryFrameBytes
                + ", payloadSha256=" + hex.formatHex(payloadSha256) + "]";
    }

    /** Mutable builder; array setters defensively copy and enforce exact field sizes. */
    public static final class Builder {
        private int formatVersion = SbmV2Format.FORMAT_VERSION;
        private int headerBytes = SbmV2Format.HEADER_BYTES;
        private int headerFlags = SbmV2Format.HEADER_FLAG_PAYLOAD_SHA256;
        private int headerCrc32c;
        private int sectorX;
        private int sectorY;
        private int sectorZ;
        private int sizeX = SbmV2Format.SIZE_X;
        private int sizeY = SbmV2Format.SIZE_Y;
        private int sizeZ = SbmV2Format.SIZE_Z;
        private int finePageLog2 = SbmV2Format.FINE_PAGE_LOG2;
        private int coarseCellLog2 = SbmV2Format.COARSE_CELL_LOG2;
        private long revision;
        private long generation;
        private byte[] policyHash = new byte[SbmV2Format.POLICY_HASH_BYTES];
        private byte[] blockStateMappingHash =
                new byte[SbmV2Format.BLOCK_STATE_MAPPING_HASH_BYTES];
        private long worldOriginX;
        private long worldOriginY;
        private long worldOriginZ;
        private byte[] worldKey = new byte[SbmV2Format.WORLD_KEY_BYTES];
        private long writerSessionId;
        private byte[] worldDurableToken = new byte[SbmV2Format.WORLD_DURABLE_TOKEN_BYTES];
        private long worldDurableSequence;
        private long pageDirectoryOffset = SbmV2Format.HEADER_BYTES;
        private long payloadEndOffset;
        private int pageDirectoryRawBytes = SbmV2Format.PAGE_DIRECTORY_RAW_BYTES;
        private int pageCount = SbmV2Format.PAGE_COUNT;
        private int mixedPageCount;
        private int requiredFeatures;
        private byte[] payloadSha256 = new byte[SbmV2Format.PAYLOAD_SHA256_BYTES];
        private byte[] writerBuildHash = new byte[SbmV2Format.WRITER_BUILD_HASH_BYTES];
        private long totalFileBytes;
        private int directoryFrameBytes;

        private Builder() {
        }

        public Builder formatVersion(int value) {
            this.formatVersion = value;
            return this;
        }

        public Builder headerBytes(int value) {
            this.headerBytes = value;
            return this;
        }

        public Builder headerFlags(int value) {
            this.headerFlags = value;
            return this;
        }

        public Builder headerCrc32c(int value) {
            this.headerCrc32c = value;
            return this;
        }

        public Builder sectorX(int value) {
            this.sectorX = value;
            return this;
        }

        public Builder sectorY(int value) {
            this.sectorY = value;
            return this;
        }

        public Builder sectorZ(int value) {
            this.sectorZ = value;
            return this;
        }

        public Builder sector(int x, int y, int z) {
            this.sectorX = x;
            this.sectorY = y;
            this.sectorZ = z;
            return this;
        }

        public Builder sizeX(int value) {
            this.sizeX = value;
            return this;
        }

        public Builder sizeY(int value) {
            this.sizeY = value;
            return this;
        }

        public Builder sizeZ(int value) {
            this.sizeZ = value;
            return this;
        }

        public Builder size(int x, int y, int z) {
            this.sizeX = x;
            this.sizeY = y;
            this.sizeZ = z;
            return this;
        }

        public Builder finePageLog2(int value) {
            this.finePageLog2 = value;
            return this;
        }

        public Builder coarseCellLog2(int value) {
            this.coarseCellLog2 = value;
            return this;
        }

        public Builder revision(long value) {
            this.revision = value;
            return this;
        }

        public Builder generation(long value) {
            this.generation = value;
            return this;
        }

        public Builder policyHash(byte[] value) {
            this.policyHash = requireLength(value, SbmV2Format.POLICY_HASH_BYTES, "policyHash");
            return this;
        }

        public Builder blockStateMappingHash(byte[] value) {
            this.blockStateMappingHash = requireLength(value,
                    SbmV2Format.BLOCK_STATE_MAPPING_HASH_BYTES, "blockStateMappingHash");
            return this;
        }

        /** Alias for {@link #blockStateMappingHash(byte[])}. */
        public Builder mappingHash(byte[] value) {
            return blockStateMappingHash(value);
        }

        public Builder worldOriginX(long value) {
            this.worldOriginX = value;
            return this;
        }

        public Builder worldOriginY(long value) {
            this.worldOriginY = value;
            return this;
        }

        public Builder worldOriginZ(long value) {
            this.worldOriginZ = value;
            return this;
        }

        public Builder worldOrigin(long x, long y, long z) {
            this.worldOriginX = x;
            this.worldOriginY = y;
            this.worldOriginZ = z;
            return this;
        }

        public Builder worldKey(byte[] value) {
            this.worldKey = requireLength(value, SbmV2Format.WORLD_KEY_BYTES, "worldKey");
            return this;
        }

        public Builder writerSessionId(long value) {
            this.writerSessionId = value;
            return this;
        }

        public Builder worldDurableToken(byte[] value) {
            this.worldDurableToken = requireLength(value,
                    SbmV2Format.WORLD_DURABLE_TOKEN_BYTES, "worldDurableToken");
            return this;
        }

        public Builder worldDurableSequence(long value) {
            this.worldDurableSequence = value;
            return this;
        }

        public Builder pageDirectoryOffset(long value) {
            this.pageDirectoryOffset = value;
            return this;
        }

        public Builder payloadEndOffset(long value) {
            this.payloadEndOffset = value;
            return this;
        }

        public Builder pageDirectoryRawBytes(int value) {
            this.pageDirectoryRawBytes = value;
            return this;
        }

        public Builder pageCount(int value) {
            this.pageCount = value;
            return this;
        }

        public Builder mixedPageCount(int value) {
            this.mixedPageCount = value;
            return this;
        }

        public Builder requiredFeatures(int value) {
            this.requiredFeatures = value;
            return this;
        }

        public Builder payloadSha256(byte[] value) {
            this.payloadSha256 = requireLength(value, SbmV2Format.PAYLOAD_SHA256_BYTES,
                    "payloadSha256");
            return this;
        }

        public Builder writerBuildHash(byte[] value) {
            this.writerBuildHash = requireLength(value, SbmV2Format.WRITER_BUILD_HASH_BYTES,
                    "writerBuildHash");
            return this;
        }

        public Builder totalFileBytes(long value) {
            this.totalFileBytes = value;
            return this;
        }

        public Builder directoryFrameBytes(int value) {
            this.directoryFrameBytes = value;
            return this;
        }

        public ArchiveMetadata build() {
            return new ArchiveMetadata(this);
        }

        private static byte[] requireLength(byte[] value, int expected, String name) {
            Objects.requireNonNull(value, name);
            if (value.length != expected) {
                throw new IllegalArgumentException(name + " must be " + expected + " bytes, got "
                        + value.length);
            }
            return value.clone();
        }
    }
}
