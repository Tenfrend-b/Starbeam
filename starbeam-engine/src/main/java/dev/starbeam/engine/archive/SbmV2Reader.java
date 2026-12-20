package dev.starbeam.engine.archive;

import dev.starbeam.engine.BinaryStarMap;

import java.io.IOException;
import java.nio.channels.FileChannel;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.security.MessageDigest;
import java.util.Arrays;
import java.util.Objects;

/**
 * Fail-closed reader for the .sbm v2 binary StarMap archive (docs/02-starmap-and-column.md §6.2–§6.6).
 *
 * <p>Validation order (strictly before any snapshot is returned):</p>
 * <ol>
 *   <li>file-size cap, header length, magic, header CRC32C, formatVersion == 2, header size/flags,
 *       fixed dimensions/log2, page counts and requiredFeatures support;</li>
 *   <li>policyHash and blockStateMappingHash compare against the supplied
 *       {@link PolicyFingerprint} ({@link PolicyMismatchException});</li>
 *   <li>offset bounds, footer endMagic and totalFileBytes, exact file length;</li>
 *   <li>FULL mode: aggregate payload SHA-256 over {@code [pageDirectoryOffset, payloadEndOffset)};</li>
 *   <li>directory frame header/flags/rawLen/stored bounds/codec/CRC/decompression, then all
 *       262,144 directory entries (illegal state 3, non-MIXED nonzero offset, MIXED offset range,
 *       mixedPageCount);</li>
 *   <li>every MIXED page frame in ascending-offset order with overlap/duplicate rejection, frame
 *       header/codec/rawLen/stored bounds/CRC/decompression, canonical MIXED popcount 1..4095;</li>
 *   <li>requiredFeatures consistency against codecs actually used, install into a fresh
 *       {@link BinaryStarMap} (which rebuilds all counts/root summaries), optional summary
 *       consistency verification, and only then metadata/result construction.</li>
 * </ol>
 *
 * <p>Any failure throws a typed {@link ArchiveException}; no partially built map is ever returned.
 * A corrupt directory can never fall back to all-zero/all-barrier defaults. Header reserved
 * fields and frame reserved bytes are ignored on read (written as zero) per §6.2/§6.10;
 * {@code headerFlags}, {@code frameFlags}, directory states, counts and {@code requiredFeatures}
 * are enforced strictly.</p>
 *
 * <p>Directory frame location: v2 writers in this module always place it at 320. The reader
 * accepts any {@code pageDirectoryOffset >= 320} that leaves room for a complete directory frame
 * within the payload, as allowed by §6.2 for future padding; page frames must lie after the
 * directory frame. Page offsets may be in any order, must be distinct, non-overlapping, and no
 * referenced frame may extend past {@code payloadEndOffset}. Gaps between frames are not treated
 * as data; every referenced frame is individually CRC-verified.</p>
 */
public final class SbmV2Reader {
    private SbmV2Reader() {
    }

    // ------------------------------------------------------------------
    // Path overloads
    // ------------------------------------------------------------------
    public static LoadedSector read(Path source, PolicyFingerprint expectedPolicy) throws IOException {
        return read(source, expectedPolicy, LoadOptions.defaults());
    }

    public static LoadedSector read(Path source, PolicyFingerprint expectedPolicy,
                                    LoadOptions options) throws IOException {
        return read(source, expectedPolicy, options, CodecRegistry.defaults());
    }

    public static LoadedSector read(Path source, PolicyFingerprint expectedPolicy,
                                    LoadOptions options, CodecRegistry registry) throws IOException {
        Objects.requireNonNull(source, "source");
        Objects.requireNonNull(expectedPolicy, "expectedPolicy");
        Objects.requireNonNull(options, "options");
        Objects.requireNonNull(registry, "registry");
        try (FileChannel channel = FileChannel.open(source, StandardOpenOption.READ)) {
            long size = channel.size();
            return readSource(new ChannelByteSource(channel, size), expectedPolicy, options, registry);
        }
    }

    // ------------------------------------------------------------------
    // byte[] overloads (tests / in-memory archives)
    // ------------------------------------------------------------------
    public static LoadedSector read(byte[] archive, PolicyFingerprint expectedPolicy) throws IOException {
        return read(archive, expectedPolicy, LoadOptions.defaults());
    }

    public static LoadedSector read(byte[] archive, PolicyFingerprint expectedPolicy,
                                    LoadOptions options) throws IOException {
        return read(archive, expectedPolicy, options, CodecRegistry.defaults());
    }

    public static LoadedSector read(byte[] archive, PolicyFingerprint expectedPolicy,
                                    LoadOptions options, CodecRegistry registry) throws IOException {
        Objects.requireNonNull(archive, "archive");
        Objects.requireNonNull(expectedPolicy, "expectedPolicy");
        Objects.requireNonNull(options, "options");
        Objects.requireNonNull(registry, "registry");
        return readSource(new ArrayByteSource(archive), expectedPolicy, options, registry);
    }

    // ------------------------------------------------------------------
    // core
    // ------------------------------------------------------------------
    private static LoadedSector readSource(ByteSource source, PolicyFingerprint expectedPolicy,
                                           LoadOptions options, CodecRegistry registry)
            throws IOException {
        final long fileSize = source.size();
        if (fileSize > options.maxFileBytes()) {
            throw new ArchiveFormatException("archive size " + fileSize
                    + " exceeds configured LoadOptions.maxFileBytes " + options.maxFileBytes());
        }
        if (fileSize < SbmV2Format.HEADER_BYTES) {
            throw new ArchiveCorruptedException("truncated header: archive has " + fileSize
                    + " bytes, need " + SbmV2Format.HEADER_BYTES);
        }

        byte[] headerBytes = new byte[SbmV2Format.HEADER_BYTES];
        source.readFully(0, headerBytes, 0, SbmV2Format.HEADER_BYTES);

        // ---- magic (before header CRC so a bit-flipped v2 magic is reported as corruption,
        // while a genuine legacy v1 file gets the explicit migration/rebuild message) ----
        byte[] magic = SbmV2Format.magic();
        if (!Arrays.equals(headerBytes, SbmV2Format.H_MAGIC, SbmV2Format.H_MAGIC + 8,
                magic, 0, 8)) {
            byte[] v1Magic = SbmV2Format.legacyV1Magic();
            int versionAt8 = SbmHeader.u16(headerBytes, SbmV2Format.H_FORMAT_VERSION);
            if (Arrays.equals(headerBytes, SbmV2Format.H_MAGIC, SbmV2Format.H_MAGIC + 8,
                    v1Magic, 0, 8) && versionAt8 == 1) {
                throw new UnsupportedFormatVersionException("SBM v1 (three-valued) archives are "
                        + "obsolete and cannot be read or migrated as v2; rebuild the binary "
                        + "baseline from the authoritative world");
            }
            throw new ArchiveCorruptedException("invalid header magic: expected SBM2\\r\\n\\u001a\\n, "
                    + "got " + Digests.hex(Arrays.copyOfRange(headerBytes, 0, 8)));
        }

        // ---- header CRC (covers bytes [0,320) with the CRC field treated as zero) ----
        int storedHeaderCrc = (int) SbmHeader.u32(headerBytes, SbmV2Format.H_HEADER_CRC32C);
        int computedHeaderCrc = SbmCrc32c.headerCrc(headerBytes);
        if (storedHeaderCrc != computedHeaderCrc) {
            throw new ArchiveCorruptedException("header CRC32C mismatch: stored "
                    + SbmCrc32c.toHex(storedHeaderCrc) + ", computed "
                    + SbmCrc32c.toHex(computedHeaderCrc));
        }

        SbmHeader header = SbmHeader.parse(headerBytes);
        if (header.formatVersion != SbmV2Format.FORMAT_VERSION) {
            throw new UnsupportedFormatVersionException("unsupported .sbm formatVersion "
                    + header.formatVersion + "; this reader supports only v2 (formatVersion 2)"
                    + (header.formatVersion == 1
                    ? "; v1 three-valued archives are obsolete and must be rebuilt from the "
                    + "authoritative world" : ""));
        }
        if (header.headerBytes != SbmV2Format.HEADER_BYTES) {
            throw new ArchiveCorruptedException("headerBytes must be " + SbmV2Format.HEADER_BYTES
                    + ", got " + header.headerBytes);
        }

        // ---- headerFlags ----
        if ((header.headerFlags & ~((long) SbmV2Format.KNOWN_HEADER_FLAGS)) != 0L) {
            throw new UnsupportedFeatureException("unknown headerFlags bits 0x"
                    + Long.toHexString(header.headerFlags & ~((long) SbmV2Format.KNOWN_HEADER_FLAGS))
                    + "; v2 defines only bit0 (payloadSha256)");
        }
        if ((header.headerFlags & SbmV2Format.HEADER_FLAG_PAYLOAD_SHA256) == 0L) {
            throw new ArchiveFormatException("headerFlags bit0 (payloadSha256) must be set in v2");
        }

        // ---- logical geometry: independent X/Y/Z extents, 16..1024, 16-cell page granularity ----
        if (header.sizeX < 16 || header.sizeX > SbmV2Format.SIZE_X
                || header.sizeY < 16 || header.sizeY > SbmV2Format.SIZE_Y
                || header.sizeZ < 16 || header.sizeZ > SbmV2Format.SIZE_Z) {
            throw new UnsupportedFeatureException("unsupported logical domain size "
                    + Long.toUnsignedString(header.sizeX) + "x"
                    + Long.toUnsignedString(header.sizeY) + "x"
                    + Long.toUnsignedString(header.sizeZ)
                    + " (supported 16..1024 per axis)");
        }
        if ((header.sizeX & 15) != 0 || (header.sizeY & 15) != 0 || (header.sizeZ & 15) != 0) {
            throw new ArchiveCorruptedException("logical domain size "
                    + Long.toUnsignedString(header.sizeX) + "x"
                    + Long.toUnsignedString(header.sizeY) + "x"
                    + Long.toUnsignedString(header.sizeZ)
                    + " must be multiples of 16 (page granularity)");
        }
        if (header.finePageLog2 != SbmV2Format.FINE_PAGE_LOG2
                || header.coarseCellLog2 != SbmV2Format.COARSE_CELL_LOG2) {
            throw new UnsupportedFeatureException("unsupported finePageLog2/coarseCellLog2 "
                    + header.finePageLog2 + "/" + header.coarseCellLog2 + "; v2 requires "
                    + SbmV2Format.FINE_PAGE_LOG2 + "/" + SbmV2Format.COARSE_CELL_LOG2);
        }
        long expectedPages = (header.sizeX >> 4) * (header.sizeY >> 4) * (header.sizeZ >> 4);
        long expectedDirectoryRawBytes = expectedPages * 4;
        if (header.pageDirectoryRawBytes != expectedDirectoryRawBytes) {
            throw new ArchiveCorruptedException("pageDirectoryRawBytes must be "
                    + expectedDirectoryRawBytes + ", got " + header.pageDirectoryRawBytes);
        }
        if (header.pageCount != expectedPages) {
            throw new ArchiveCorruptedException("pageCount must be " + expectedPages
                    + ", got " + header.pageCount);
        }
        final int pageCount = (int) expectedPages;
        final int directoryRawBytes = (int) expectedDirectoryRawBytes;
        if (header.mixedPageCount < 0 || header.mixedPageCount > pageCount) {
            throw new ArchiveCorruptedException("mixedPageCount " + header.mixedPageCount
                    + " outside [0, " + pageCount + "]");
        }

        // ---- requiredFeatures: only two known bits; declared optional codecs must be installed ----
        if ((header.requiredFeatures & ~((long) SbmV2Format.KNOWN_FEATURES)) != 0L) {
            throw new UnsupportedFeatureException("unknown requiredFeatures bits 0x"
                    + Long.toHexString(header.requiredFeatures
                    & ~((long) SbmV2Format.KNOWN_FEATURES))
                    + "; v2 defines only bit0 (ZSTD) and bit1 (LZ4)");
        }
        final int requiredFeatures = (int) header.requiredFeatures;
        if ((requiredFeatures & SbmV2Format.FEATURE_ZSTD) != 0
                && !registry.supports(SbmV2Format.CODEC_ZSTD)) {
            throw new UnsupportedCodecException("archive requiredFeatures requires ZSTD (bit0), "
                    + "but no CompressionCodec ServiceLoader provider with id 2 is registered");
        }
        if ((requiredFeatures & SbmV2Format.FEATURE_LZ4) != 0
                && !registry.supports(SbmV2Format.CODEC_LZ4)) {
            throw new UnsupportedCodecException("archive requiredFeatures requires LZ4 (bit1), "
                    + "but no CompressionCodec ServiceLoader provider with id 3 is registered");
        }

        // ---- policy/mapping binding (must be checked before any snapshot can exist) ----
        byte[] expectedPolicyHash = expectedPolicy.policyHash();
        byte[] expectedMappingHash = expectedPolicy.blockStateMappingHash();
        if (!Arrays.equals(header.policyHash, expectedPolicyHash)
                || !Arrays.equals(header.blockStateMappingHash, expectedMappingHash)) {
            throw new PolicyMismatchException(expectedPolicyHash, expectedMappingHash,
                    header.policyHash, header.blockStateMappingHash);
        }

        // ---- offsets / footer / exact file length ----
        final long directoryOffset = header.pageDirectoryOffset;
        final long payloadEnd = header.payloadEndOffset;
        if (directoryOffset < SbmV2Format.HEADER_BYTES) {
            throw new ArchiveCorruptedException("pageDirectoryOffset " + directoryOffset
                    + " points into the header (must be >= " + SbmV2Format.HEADER_BYTES + ")");
        }
        if (payloadEnd != fileSize - SbmV2Format.FOOTER_BYTES) {
            throw new ArchiveCorruptedException("payloadEndOffset " + payloadEnd
                    + " must equal file length minus 16 (" + (fileSize - 16)
                    + "); truncation, trailing bytes or bad offset");
        }
        if (directoryOffset > payloadEnd - SbmV2Format.FRAME_HEADER_BYTES) {
            throw new ArchiveCorruptedException("pageDirectoryOffset " + directoryOffset
                    + " leaves no room for a directory frame header before payloadEndOffset "
                    + payloadEnd);
        }
        byte[] footer = new byte[SbmV2Format.FOOTER_BYTES];
        source.readFully(payloadEnd, footer, 0, SbmV2Format.FOOTER_BYTES);
        byte[] endMagic = SbmV2Format.endMagic();
        if (!Arrays.equals(footer, 0, 8, endMagic, 0, 8)) {
            throw new ArchiveCorruptedException("footer endMagic mismatch: expected SBM2END\\n, got "
                    + Digests.hex(Arrays.copyOfRange(footer, 0, 8)));
        }
        long footerTotalBytes = SbmHeader.u64(footer, 8);
        if (footerTotalBytes != fileSize) {
            throw new ArchiveCorruptedException("footer totalFileBytes " + footerTotalBytes
                    + " does not equal actual file length " + fileSize);
        }

        // ---- aggregate payload digest (FULL only; header/frame checks still happen otherwise) ----
        if (options.verifyFullDigest()) {
            MessageDigest digest = Digests.sha256();
            source.updateDigest(directoryOffset, payloadEnd - directoryOffset, digest);
            byte[] actualDigest = digest.digest();
            if (!MessageDigest.isEqual(actualDigest, header.payloadSha256)) {
                throw new ArchiveCorruptedException("payload SHA-256 mismatch: declared "
                        + Digests.hex(header.payloadSha256) + ", computed "
                        + Digests.hex(actualDigest));
            }
        }

        // ---- directory frame ----
        FrameIO.DecodedFrame directoryFrame = FrameIO.readFrame(source, registry, directoryOffset,
                payloadEnd, directoryRawBytes,
                SbmV2Format.PAGE_DIRECTORY_MAX_STORED_BYTES, requiredFeatures,
                "page directory frame");
        final long directoryFrameEnd = directoryOffset + SbmV2Format.FRAME_HEADER_BYTES
                + directoryFrame.storedLen();
        byte[] rawDirectory = directoryFrame.raw();

        // ---- all page directory entries (only now may zero entries be interpreted as
        // ALL_BARRIER; they are accepted only after the whole directory and counts validate) ----
        byte[] states = new byte[pageCount];
        int[] mixedOffsets = new int[pageCount];
        int[] mixedPageIds = new int[pageCount];
        int actualMixed = 0;
        for (int page = 0; page < pageCount; page++) {
            int entry = SbmHeader.i32(rawDirectory, page * 4);
            int state = entry & 0x3;
            int offset = entry >>> 2;
            switch (state) {
                case 0, 1 -> {
                    if (offset != 0) {
                        throw new ArchiveCorruptedException("directory page " + page
                                + ": non-MIXED state " + state + " must have offset 0, got "
                                + offset);
                    }
                    states[page] = (byte) state;
                }
                case 2 -> {
                    if (offset < directoryFrameEnd || offset > payloadEnd - 16) {
                        throw new ArchiveCorruptedException("directory page " + page
                                + ": MIXED frame offset " + offset + " outside ["
                                + directoryFrameEnd + ", " + (payloadEnd - 16) + "]");
                    }
                    states[page] = BinaryStarMap.MIXED;
                    mixedOffsets[page] = offset;
                    mixedPageIds[actualMixed++] = page;
                }
                default -> throw new ArchiveCorruptedException("directory page " + page
                        + ": state " + state + " is reserved/illegal (state 3)");
            }
        }
        if (actualMixed != (int) header.mixedPageCount) {
            throw new ArchiveCorruptedException("mixedPageCount mismatch: header says "
                    + header.mixedPageCount + ", directory has " + actualMixed + " MIXED entries");
        }

        // ---- page frames: sort by file offset, reject duplicate/overlapping frames, decode ----
        long[] frameRefs = new long[actualMixed];
        for (int i = 0; i < actualMixed; i++) {
            int page = mixedPageIds[i];
            frameRefs[i] = ((long) mixedOffsets[page] << 18) | (long) page;
        }
        Arrays.sort(frameRefs);
        long[][] mixedWords = new long[pageCount][];
        long previousFrameEnd = directoryFrameEnd;
        int usedFeatures = SbmV2Format.featureBitForCodec(directoryFrame.codecId());
        for (long ref : frameRefs) {
            int page = (int) (ref & ((1L << 18) - 1));
            long frameOffset = ref >>> 18;
            if (frameOffset < previousFrameEnd) {
                throw new ArchiveCorruptedException("page " + page + ": frame offset "
                        + frameOffset + " overlaps or duplicates an earlier frame ending at "
                        + previousFrameEnd + " (shared/overlapping frames are forbidden)");
            }
            FrameIO.DecodedFrame pageFrame = FrameIO.readFrame(source, registry, frameOffset,
                    payloadEnd, SbmV2Format.PAGE_RAW_BYTES, SbmV2Format.PAGE_MAX_STORED_BYTES,
                    requiredFeatures, "page " + page + " frame");
            long frameEnd = frameOffset + SbmV2Format.FRAME_HEADER_BYTES + pageFrame.storedLen();
            if (frameEnd > payloadEnd) {
                throw new ArchiveCorruptedException("page " + page + ": frame ends at " + frameEnd
                        + " beyond payloadEndOffset " + payloadEnd);
            }
            previousFrameEnd = frameEnd;
            long[] words = FrameIO.decodeWords(pageFrame.raw());
            int passableCount = 0;
            for (long word : words) {
                passableCount += Long.bitCount(word);
            }
            if (passableCount == 0 || passableCount == 4096) {
                throw new ArchiveCorruptedException("page " + page + ": non-canonical MIXED page "
                        + "(passableCount=" + passableCount + "; canonical MIXED requires "
                        + "1..4095, at least one PASSABLE and one BARRIER)");
            }
            mixedWords[page] = words;
            usedFeatures |= SbmV2Format.featureBitForCodec(pageFrame.codecId());
        }
        if (usedFeatures != requiredFeatures) {
            throw new ArchiveFormatException("requiredFeatures mismatch: header declares 0x"
                    + Integer.toHexString(requiredFeatures) + ", but frames actually use 0x"
                    + Integer.toHexString(usedFeatures)
                    + " (bit0=ZSTD, bit1=LZ4)");
        }

        // ---- install into a fresh map only after every byte-level and semantic check passed ----
        BinaryStarMap map = new BinaryStarMap((int) header.sizeX, (int) header.sizeY, (int) header.sizeZ);
        try {
            map.installPages(states, mixedWords);
        } catch (RuntimeException e) {
            throw new ArchiveCorruptedException("validated pages could not be installed: "
                    + e.getMessage(), e);
        }
        if (options.verifySummaries()) {
            ArchiveSummaryVerifier.verify(map);
        }

        ArchiveMetadata metadata = header.toMetadata(
                SbmV2Format.FRAME_HEADER_BYTES + directoryFrame.storedLen(), fileSize);
        return new LoadedSector(map, metadata);
    }
}
