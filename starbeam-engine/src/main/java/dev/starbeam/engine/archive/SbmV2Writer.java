package dev.starbeam.engine.archive;

import dev.starbeam.engine.BinaryStarMap;

import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.channels.FileChannel;
import java.nio.file.AtomicMoveNotSupportedException;
import java.nio.file.Files;
import java.nio.file.NoSuchFileException;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.nio.file.StandardOpenOption;
import java.security.MessageDigest;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Objects;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.locks.ReentrantLock;

/**
 * Writer for the .sbm v2 binary StarMap archive (docs/02-starmap-and-column.md §6.2–§6.5).
 *
 * <p><b>Canonicalization.</b> {@link BinaryStarMap} can temporarily hold a MIXED page whose bitmap
 * has become all-zero or all-one after edits. v2 never stores a non-canonical MIXED page, so the
 * writer treats such a page as ALL_BARRIER (passable popcount 0) or ALL_PASSABLE (popcount 4096),
 * writes no page frame for it and excludes it from {@code mixedPageCount}. Page states and bitmap
 * contents are otherwise written verbatim (PASSABLE bitmap, 1 = PASSABLE).</p>
 *
 * <p><b>Frames and layout.</b> Directory frame at 320; page frames follow in ascending pageId
 * order, no padding. Frames are independently compressed; RAW is the baseline and a compressed
 * encoding is used only when strictly smaller than RAW. Directory frame length and page offsets
 * are mutually dependent (offsets are stored inside the compressed directory), so the writer
 * solves a small fixed-point iteration over candidate directory-frame lengths, falling back to a
 * RAW directory frame if no fixed point is reached. Directory and page frame positions are
 * deterministic for a fixed map, metadata and option set.</p>
 *
 * <p><b>Atomic save.</b> {@code write(Path, ...)} serializes saves to the same normalized target
 * within this JVM, validates all inputs, writes and fsyncs a unique
 * {@code .<name>.<pid>.<random>.tmp} in the target directory, optionally creates/replaces
 * {@code <name>.prev} as a hard link (or copy) of the old target, atomically renames the temp
 * file over the target, and fsyncs the directory best-effort. Temp files are removed on failure;
 * a pre-existing target is only replaced after the new file is complete and forced. If the file
 * system does not support atomic move, a backup-preserving move fallback is used. The source map
 * must not be mutated while {@code write}/{@code encode} runs; the writer detects page-state and
 * bitmap changes and fails rather than publishing a mixed-generation archive.</p>
 *
 * <p>Format layout choices documented here (all within docs/02 §6): frame reserved bytes and
 * header reserved fields are written zero and ignored on read; {@code keepPreviousGenerations}
 * supports 0 or 1 (single {@code .prev}) in this implementation; a file written to a path gets
 * pageDirectoryOffset 320 and payloadEndOffset equal to 320 + directory frame + page frames.</p>
 */
public final class SbmV2Writer {
    private static final int MAX_DIRECTORY_FIXED_POINT_ITERATIONS = 32;
    /**
     * Cross-save lock map keyed by normalized absolute target path. Entries are retained (bounded
     * by number of distinct save targets) to avoid lock-removal races.
     */
    private static final ConcurrentHashMap<Path, ReentrantLock> TARGET_LOCKS =
            new ConcurrentHashMap<>();

    private SbmV2Writer() {
    }

    // ------------------------------------------------------------------
    // Public in-memory API
    // ------------------------------------------------------------------

    /** Encodes to bytes with default options (DEFLATE preferred, RAW fallback, level 6). */
    public static EncodedArchive encode(BinaryStarMap map, ArchiveMetadata meta) throws IOException {
        return encode(map, meta, SaveOptions.defaults());
    }

    public static EncodedArchive encode(BinaryStarMap map, ArchiveMetadata meta, SaveOptions options)
            throws IOException {
        return encode(map, meta, options, CodecRegistry.defaults());
    }

    public static EncodedArchive encode(BinaryStarMap map, ArchiveMetadata meta, SaveOptions options,
                                        CodecRegistry registry) throws IOException {
        Objects.requireNonNull(map, "map");
        Objects.requireNonNull(meta, "meta");
        Objects.requireNonNull(options, "options");
        Objects.requireNonNull(registry, "registry");
        validateMetadataForWrite(meta);
        Plan plan = plan(map, meta, options, registry);
        return renderBytes(plan, map, options, registry);
    }

    /** Convenience: encoded archive bytes with default options. */
    public static byte[] writeToBytes(BinaryStarMap map, ArchiveMetadata meta) throws IOException {
        return writeToBytes(map, meta, SaveOptions.defaults());
    }

    /** Convenience: encoded archive bytes. */
    public static byte[] writeToBytes(BinaryStarMap map, ArchiveMetadata meta, SaveOptions options)
            throws IOException {
        return writeToBytes(map, meta, options, CodecRegistry.defaults());
    }

    public static byte[] writeToBytes(BinaryStarMap map, ArchiveMetadata meta, SaveOptions options,
                                      CodecRegistry registry) throws IOException {
        return encode(map, meta, options, registry).bytes();
    }

    // ------------------------------------------------------------------
    // Public file API (atomic write)
    // ------------------------------------------------------------------

    /** Atomically writes a v2 archive with default save options. */
    public static ArchiveWriteResult write(Path target, BinaryStarMap map, ArchiveMetadata meta)
            throws IOException {
        return write(target, map, meta, SaveOptions.defaults());
    }

    public static ArchiveWriteResult write(Path target, BinaryStarMap map, ArchiveMetadata meta,
                                           SaveOptions options) throws IOException {
        return write(target, map, meta, options, CodecRegistry.defaults());
    }

    /**
     * Atomically writes a v2 archive to {@code target}: temp file in the same directory, fsync,
     * optional previous-generation backup, atomic replace, best-effort directory fsync.
     */
    public static ArchiveWriteResult write(Path target, BinaryStarMap map, ArchiveMetadata meta,
                                           SaveOptions options, CodecRegistry registry)
            throws IOException {
        Objects.requireNonNull(target, "target");
        Objects.requireNonNull(map, "map");
        Objects.requireNonNull(meta, "meta");
        Objects.requireNonNull(options, "options");
        Objects.requireNonNull(registry, "registry");
        validateMetadataForWrite(meta);

        Path absolute = target.toAbsolutePath().normalize();
        Path fileName = absolute.getFileName();
        if (fileName == null) {
            throw new IOException("target has no file name: " + target);
        }
        Path parent = absolute.getParent();
        if (parent == null) {
            throw new IOException("target has no parent directory: " + target);
        }
        if (!Files.isDirectory(parent)) {
            throw new NoSuchFileException(parent.toString(), null,
                    "target parent directory does not exist");
        }
        if (Files.isDirectory(absolute)) {
            throw new IOException("target is a directory: " + absolute);
        }

        ReentrantLock lock = TARGET_LOCKS.computeIfAbsent(absolute, ignored -> new ReentrantLock());
        lock.lock();
        try {
            Plan plan = plan(map, meta, options, registry);
            Path temp = null;
            boolean moved = false;
            try {
                temp = Files.createTempFile(parent,
                        "." + fileName + "." + ProcessHandle.current().pid() + ".", ".tmp");
                ArchiveMetadata writtenMetadata;
                try (FileChannel channel = FileChannel.open(temp, StandardOpenOption.WRITE,
                        StandardOpenOption.TRUNCATE_EXISTING)) {
                    writtenMetadata = renderToChannel(channel, plan, map, options, registry);
                    if (options.fsync()) {
                        channel.force(true);
                    }
                }

                boolean hadTarget = Files.exists(absolute);
                Path backup = null;
                if (hadTarget && options.keepPreviousGenerations() == 1) {
                    backup = absolute.resolveSibling(fileName + ".prev");
                    installBackup(absolute, backup, options.fsync());
                }
                atomicReplace(temp, absolute, hadTarget);
                moved = true;
                if (options.fsync()) {
                    fsyncDirectoryBestEffort(parent);
                }
                return new ArchiveWriteResult(writtenMetadata, plan.totalFileBytes, absolute, backup);
            } finally {
                if (!moved && temp != null) {
                    try {
                        Files.deleteIfExists(temp);
                    } catch (IOException ignored) {
                        // Best-effort cleanup; the original failure is more important.
                    }
                }
            }
        } finally {
            lock.unlock();
        }
    }

    // ------------------------------------------------------------------
    // Planning
    // ------------------------------------------------------------------

    private static final class Plan {
        final ArchiveMetadata base;
        final byte[] rawStates;
        final byte[] states;
        final int[] frameSizes;
        final byte[] chosenCodec;
        final int[] pageRawHashes;
        final int[] pageOffsets;
        final FrameIO.EncodedFrame directoryFrame;
        final long payloadEndOffset;
        final long totalFileBytes;
        final int mixedPageCount;
        final int requiredFeatures;
        final int pageCount;
        final int directoryRawBytes;
        final int mapSizeX;
        final int mapSizeY;
        final int mapSizeZ;

        Plan(ArchiveMetadata base, byte[] rawStates, byte[] states, int[] frameSizes,
             byte[] chosenCodec, int[] pageRawHashes, int[] pageOffsets,
             FrameIO.EncodedFrame directoryFrame, long payloadEndOffset, long totalFileBytes,
             int mixedPageCount, int requiredFeatures, int pageCount, int directoryRawBytes,
             int mapSizeX, int mapSizeY, int mapSizeZ) {
            this.base = base;
            this.rawStates = rawStates;
            this.states = states;
            this.frameSizes = frameSizes;
            this.chosenCodec = chosenCodec;
            this.pageRawHashes = pageRawHashes;
            this.pageOffsets = pageOffsets;
            this.directoryFrame = directoryFrame;
            this.payloadEndOffset = payloadEndOffset;
            this.totalFileBytes = totalFileBytes;
            this.mixedPageCount = mixedPageCount;
            this.requiredFeatures = requiredFeatures;
            this.pageCount = pageCount;
            this.directoryRawBytes = directoryRawBytes;
            this.mapSizeX = mapSizeX;
            this.mapSizeY = mapSizeY;
            this.mapSizeZ = mapSizeZ;
        }
    }

    private static final class DirectoryPlan {
        final FrameIO.EncodedFrame frame;
        final byte[] rawDirectory;
        final long pageBase;

        DirectoryPlan(FrameIO.EncodedFrame frame, byte[] rawDirectory, long pageBase) {
            this.frame = frame;
            this.rawDirectory = rawDirectory;
            this.pageBase = pageBase;
        }
    }

    private static void validateMetadataForWrite(ArchiveMetadata meta) {
        if (meta.policyHash().length != SbmV2Format.POLICY_HASH_BYTES) {
            throw new IllegalArgumentException("policyHash must be "
                    + SbmV2Format.POLICY_HASH_BYTES + " bytes");
        }
        if (meta.blockStateMappingHash().length != SbmV2Format.BLOCK_STATE_MAPPING_HASH_BYTES) {
            throw new IllegalArgumentException("blockStateMappingHash must be "
                    + SbmV2Format.BLOCK_STATE_MAPPING_HASH_BYTES + " bytes");
        }
        if (meta.worldKey().length != SbmV2Format.WORLD_KEY_BYTES) {
            throw new IllegalArgumentException("worldKey must be "
                    + SbmV2Format.WORLD_KEY_BYTES + " bytes");
        }
        if (meta.worldDurableToken().length != SbmV2Format.WORLD_DURABLE_TOKEN_BYTES) {
            throw new IllegalArgumentException("worldDurableToken must be "
                    + SbmV2Format.WORLD_DURABLE_TOKEN_BYTES + " bytes");
        }
        if (meta.writerBuildHash().length != SbmV2Format.WRITER_BUILD_HASH_BYTES) {
            throw new IllegalArgumentException("writerBuildHash must be "
                    + SbmV2Format.WRITER_BUILD_HASH_BYTES + " bytes");
        }
    }

    private static List<CompressionCodec> resolveCandidates(SaveOptions options,
                                                            CodecRegistry registry)
            throws UnsupportedCodecException {
        LinkedHashSet<Integer> requested = new LinkedHashSet<>(options.codecPreference());
        List<CompressionCodec> candidates = new ArrayList<>();
        for (Integer id : requested) {
            if (id == SbmV2Format.CODEC_RAW) {
                continue; // RAW is always the implicit baseline
            }
            if (id != SbmV2Format.CODEC_DEFLATE && id != SbmV2Format.CODEC_ZSTD
                    && id != SbmV2Format.CODEC_LZ4) {
                throw new UnsupportedCodecException("SaveOptions.codecPreference contains "
                        + "unsupported codec id " + id + " (known ids: 0=RAW, 1=DEFLATE, "
                        + "2=ZSTD, 3=LZ4)");
            }
            candidates.add(registry.require(id));
        }
        return candidates;
    }

    private static Plan plan(BinaryStarMap map, ArchiveMetadata meta, SaveOptions options,
                             CodecRegistry registry) throws IOException {
        List<CompressionCodec> candidates = resolveCandidates(options, registry);
        byte[] rawStates = map.copyPageStates();
        int pageCount = rawStates.length;
        int directoryRawBytes = pageCount * 4;
        if (pageCount < 1 || pageCount > SbmV2Format.PAGE_COUNT) {
            throw new IllegalArgumentException("map page state array must have 1.."
                    + SbmV2Format.PAGE_COUNT + " entries, got " + rawStates.length);
        }
        byte[] states = rawStates.clone();
        int[] frameSizes = new int[pageCount];
        byte[] chosenCodec = new byte[pageCount];
        int[] pageRawHashes = new int[pageCount];
        int mixedCount = 0;

        for (int page = 0; page < pageCount; page++) {
            byte state = states[page];
            if (state == BinaryStarMap.ALL_BARRIER || state == BinaryStarMap.ALL_PASSABLE) {
                continue;
            }
            if (state != BinaryStarMap.MIXED) {
                throw new IllegalArgumentException("invalid page state " + state + " at page "
                        + page);
            }
            long[] words = map.mixedWordsReadOnly(page);
            if (words == null || words.length != 64) {
                throw new IllegalArgumentException("MIXED page " + page
                        + " needs a 64-word PASSABLE bitmap");
            }
            int passableCount = 0;
            for (long word : words) {
                passableCount += Long.bitCount(word);
            }
            // Canonicalize in-memory MIXED pages that have collapsed to a uniform state.
            if (passableCount == 0) {
                states[page] = BinaryStarMap.ALL_BARRIER;
                continue;
            }
            if (passableCount == 4096) {
                states[page] = BinaryStarMap.ALL_PASSABLE;
                continue;
            }
            byte[] raw = FrameIO.encodeWords(words);
            FrameIO.EncodedFrame frame = FrameIO.encodeBest(raw, candidates,
                    options.compressionLevel(), SbmV2Format.PAGE_MAX_STORED_BYTES,
                    "page " + page + " frame");
            frameSizes[page] = frame.bytes.length;
            chosenCodec[page] = (byte) frame.codecId;
            pageRawHashes[page] = Arrays.hashCode(raw);
            mixedCount++;
        }

        DirectoryPlan directoryPlan = planDirectory(states, frameSizes, candidates,
                options.compressionLevel(), pageCount, directoryRawBytes);
        long pageBase = directoryPlan.pageBase;
        int[] pageOffsets = new int[pageCount];
        long cursor = pageBase;
        for (int page = 0; page < pageCount; page++) {
            if (states[page] != BinaryStarMap.MIXED) {
                continue;
            }
            if (cursor >= SbmV2Format.PAGE_OFFSET_LIMIT) {
                throw new IOException("page " + page + " frame offset " + cursor
                        + " reaches the 30-bit v2 offset limit");
            }
            pageOffsets[page] = (int) cursor;
            cursor += frameSizes[page];
        }
        long payloadEndOffset = cursor;
        long totalFileBytes = payloadEndOffset + SbmV2Format.FOOTER_BYTES;
        if (payloadEndOffset < pageBase || totalFileBytes > SbmV2Format.PAGE_OFFSET_LIMIT) {
            throw new IOException("archive would exceed the v2 1 GiB file-size limit: payloadEnd="
                    + payloadEndOffset + ", total=" + totalFileBytes);
        }
        if (pageBase != SbmV2Format.HEADER_BYTES + directoryPlan.frame.bytes.length) {
            throw new IllegalStateException("directory planning base inconsistency");
        }
        // Self-check: final directory entries must point at the page offsets we will write.
        for (int page = 0; page < pageCount; page++) {
            if (states[page] == BinaryStarMap.MIXED) {
                int entry = SbmHeader.i32(directoryPlan.rawDirectory, page * 4);
                if ((entry & 3) != BinaryStarMap.MIXED || (entry >>> 2) != pageOffsets[page]) {
                    throw new IllegalStateException("directory planning mismatch at page " + page);
                }
            }
        }
        int requiredFeatures = SbmV2Format.featureBitForCodec(directoryPlan.frame.codecId);
        for (int page = 0; page < pageCount; page++) {
            if (states[page] == BinaryStarMap.MIXED) {
                requiredFeatures |= SbmV2Format.featureBitForCodec(chosenCodec[page] & 0xFF);
            }
        }
        return new Plan(meta, rawStates, states, frameSizes, chosenCodec, pageRawHashes,
                pageOffsets, directoryPlan.frame, payloadEndOffset, totalFileBytes, mixedCount,
                requiredFeatures, pageCount, directoryRawBytes, map.sizeX(), map.sizeY(), map.sizeZ());
    }

    private static DirectoryPlan planDirectory(byte[] states, int[] frameSizes,
                                               List<CompressionCodec> candidates, int level,
                                               int pageCount, int directoryRawBytes)
            throws IOException {
        final int rawFrameLength =
                SbmV2Format.FRAME_HEADER_BYTES + directoryRawBytes;
        int candidateLength = rawFrameLength;
        for (int iteration = 0; iteration < MAX_DIRECTORY_FIXED_POINT_ITERATIONS; iteration++) {
            long base = SbmV2Format.HEADER_BYTES + candidateLength;
            byte[] rawDirectory = buildDirectory(states, frameSizes, base, pageCount, directoryRawBytes);
            FrameIO.EncodedFrame frame = FrameIO.encodeBest(rawDirectory, candidates, level,
                    SbmV2Format.PAGE_DIRECTORY_MAX_STORED_BYTES, "page directory frame");
            int actualLength = frame.bytes.length;
            if (actualLength == candidateLength) {
                return new DirectoryPlan(frame, rawDirectory, base);
            }
            candidateLength = actualLength;
        }
        // Compression made the directory length oscillate: fall back to a RAW directory frame,
        // whose length is fixed, so offsets and frame length are consistent by construction.
        long base = SbmV2Format.HEADER_BYTES + rawFrameLength;
        byte[] rawDirectory = buildDirectory(states, frameSizes, base, pageCount, directoryRawBytes);
        FrameIO.EncodedFrame rawFrame = FrameIO.encodeBest(rawDirectory, List.of(), level,
                SbmV2Format.PAGE_DIRECTORY_MAX_STORED_BYTES, "page directory frame");
        return new DirectoryPlan(rawFrame, rawDirectory, base);
    }

    private static byte[] buildDirectory(byte[] states, int[] frameSizes, long pageBase,
                                         int pageCount, int directoryRawBytes)
            throws IOException {
        byte[] raw = new byte[directoryRawBytes];
        long cursor = pageBase;
        for (int page = 0; page < pageCount; page++) {
            byte state = states[page];
            int entry;
            if (state == BinaryStarMap.ALL_BARRIER) {
                entry = 0;
            } else if (state == BinaryStarMap.ALL_PASSABLE) {
                entry = 1;
            } else if (state == BinaryStarMap.MIXED) {
                if (cursor >= SbmV2Format.PAGE_OFFSET_LIMIT) {
                    throw new IOException("page " + page + " frame offset " + cursor
                            + " reaches the 30-bit v2 offset limit");
                }
                entry = (((int) cursor) << 2) | BinaryStarMap.MIXED;
                cursor += frameSizes[page];
            } else {
                throw new IllegalStateException("non-canonical page state " + state + " at page "
                        + page);
            }
            SbmHeader.putU32(raw, page * 4, entry);
        }
        return raw;
    }

    // ------------------------------------------------------------------
    // Rendering
    // ------------------------------------------------------------------

    private static EncodedArchive renderBytes(Plan plan, BinaryStarMap map, SaveOptions options,
                                              CodecRegistry registry) throws IOException {
        int totalBytes = Math.toIntExact(plan.totalFileBytes);
        byte[] out = new byte[totalBytes];
        byte[] directoryBytes = plan.directoryFrame.bytes;
        System.arraycopy(directoryBytes, 0, out, SbmV2Format.HEADER_BYTES,
                directoryBytes.length);
        MessageDigest digest = Digests.sha256();
        digest.update(directoryBytes);
        int cursor = SbmV2Format.HEADER_BYTES + directoryBytes.length;
        for (int page = 0; page < plan.pageCount; page++) {
            if (plan.states[page] != BinaryStarMap.MIXED) {
                continue;
            }
            byte[] frame = renderPageFrame(plan, page, map, options, registry);
            if (frame.length != plan.frameSizes[page]) {
                throw new IOException("page " + page + " frame length changed during save: planned "
                        + plan.frameSizes[page] + ", actual " + frame.length);
            }
            if (cursor != plan.pageOffsets[page]) {
                throw new IllegalStateException("page " + page + " offset inconsistency: cursor="
                        + cursor + ", planned=" + plan.pageOffsets[page]);
            }
            System.arraycopy(frame, 0, out, cursor, frame.length);
            digest.update(frame);
            cursor += frame.length;
        }
        ensurePayloadEnd(plan, cursor);
        writeFooter(out, cursor, plan.totalFileBytes);
        ensureSourceMapUnchanged(plan, map);
        byte[] payloadSha256 = digest.digest();
        ArchiveMetadata headerMeta = plan.base.toBuilder()
                .size(plan.mapSizeX, plan.mapSizeY, plan.mapSizeZ).build();
        byte[] header = SbmHeader.encode(headerMeta, plan.payloadEndOffset, plan.pageCount,
                plan.directoryRawBytes, plan.mixedPageCount, plan.requiredFeatures, payloadSha256);
        int headerCrc = (int) SbmHeader.u32(header, SbmV2Format.H_HEADER_CRC32C);
        System.arraycopy(header, 0, out, 0, SbmV2Format.HEADER_BYTES);
        ArchiveMetadata metadata = buildMetadata(plan, payloadSha256, headerCrc);
        return new EncodedArchive(out, metadata);
    }

    private static ArchiveMetadata renderToChannel(FileChannel channel, Plan plan,
                                                   BinaryStarMap map, SaveOptions options,
                                                   CodecRegistry registry) throws IOException {
        byte[] directoryBytes = plan.directoryFrame.bytes;
        writeFully(channel, directoryBytes, 0, directoryBytes.length, SbmV2Format.HEADER_BYTES);
        MessageDigest digest = Digests.sha256();
        digest.update(directoryBytes);
        long cursor = SbmV2Format.HEADER_BYTES + directoryBytes.length;
        for (int page = 0; page < plan.pageCount; page++) {
            if (plan.states[page] != BinaryStarMap.MIXED) {
                continue;
            }
            byte[] frame = renderPageFrame(plan, page, map, options, registry);
            if (frame.length != plan.frameSizes[page]) {
                throw new IOException("page " + page + " frame length changed during save: planned "
                        + plan.frameSizes[page] + ", actual " + frame.length);
            }
            if (cursor != plan.pageOffsets[page]) {
                throw new IllegalStateException("page " + page + " offset inconsistency: cursor="
                        + cursor + ", planned=" + plan.pageOffsets[page]);
            }
            writeFully(channel, frame, 0, frame.length, cursor);
            digest.update(frame);
            cursor += frame.length;
        }
        ensurePayloadEnd(plan, cursor);
        byte[] footer = new byte[SbmV2Format.FOOTER_BYTES];
        System.arraycopy(SbmV2Format.endMagic(), 0, footer, 0, 8);
        SbmHeader.putU64(footer, 8, plan.totalFileBytes);
        writeFully(channel, footer, 0, footer.length, cursor);
        ensureSourceMapUnchanged(plan, map);
        byte[] payloadSha256 = digest.digest();
        ArchiveMetadata headerMeta = plan.base.toBuilder()
                .size(plan.mapSizeX, plan.mapSizeY, plan.mapSizeZ).build();
        byte[] header = SbmHeader.encode(headerMeta, plan.payloadEndOffset, plan.pageCount,
                plan.directoryRawBytes, plan.mixedPageCount, plan.requiredFeatures, payloadSha256);
        int headerCrc = (int) SbmHeader.u32(header, SbmV2Format.H_HEADER_CRC32C);
        writeFully(channel, header, 0, header.length, 0);
        if (channel.size() != plan.totalFileBytes) {
            throw new IOException("written archive length " + channel.size()
                    + " does not match planned totalFileBytes " + plan.totalFileBytes);
        }
        return buildMetadata(plan, payloadSha256, headerCrc);
    }

    private static byte[] renderPageFrame(Plan plan, int page, BinaryStarMap map,
                                          SaveOptions options, CodecRegistry registry)
            throws IOException {
        if (map.pageStateAt(page) != BinaryStarMap.MIXED) {
            throw new IOException("source map changed during save: page " + page
                    + " is no longer MIXED");
        }
        long[] words = map.mixedWordsReadOnly(page);
        if (words == null || words.length != 64) {
            throw new IOException("source map changed during save: MIXED page " + page
                    + " has no 64-word bitmap");
        }
        byte[] raw = FrameIO.encodeWords(words);
        if (Arrays.hashCode(raw) != plan.pageRawHashes[page]) {
            throw new IOException("source map changed during save: bitmap of page " + page
                    + " differs from the planned snapshot");
        }
        int chosenCodec = plan.chosenCodec[page] & 0xFF;
        FrameIO.EncodedFrame frame = FrameIO.encodeWithChosen(raw, chosenCodec, registry,
                options.compressionLevel(), SbmV2Format.PAGE_MAX_STORED_BYTES,
                "page " + page + " frame");
        if (frame.codecId != chosenCodec || frame.bytes.length != plan.frameSizes[page]) {
            throw new IOException("codec output changed during save for page " + page
                    + ": planned codec " + FrameIO.codecName(chosenCodec) + " length "
                    + plan.frameSizes[page] + ", got " + FrameIO.codecName(frame.codecId)
                    + " length " + frame.bytes.length);
        }
        return frame.bytes;
    }

    private static void ensurePayloadEnd(Plan plan, long cursor) throws IOException {
        if (cursor != plan.payloadEndOffset) {
            throw new IllegalStateException("rendered payload end " + cursor
                    + " differs from planned " + plan.payloadEndOffset);
        }
    }

    private static void ensureSourceMapUnchanged(Plan plan, BinaryStarMap map) throws IOException {
        if (!Arrays.equals(plan.rawStates, map.copyPageStates())) {
            throw new IOException("source map page states changed during save; retry the save "
                    + "against a stable snapshot");
        }
    }

    private static void writeFooter(byte[] out, int payloadEnd, long totalFileBytes) {
        System.arraycopy(SbmV2Format.endMagic(), 0, out, payloadEnd, 8);
        SbmHeader.putU64(out, payloadEnd + 8, totalFileBytes);
    }

    private static ArchiveMetadata buildMetadata(Plan plan, byte[] payloadSha256, int headerCrc) {
        return plan.base.toBuilder()
                .formatVersion(SbmV2Format.FORMAT_VERSION)
                .headerBytes(SbmV2Format.HEADER_BYTES)
                .headerFlags(SbmV2Format.HEADER_FLAG_PAYLOAD_SHA256)
                .headerCrc32c(headerCrc)
                .size(plan.mapSizeX, plan.mapSizeY, plan.mapSizeZ)
                .finePageLog2(SbmV2Format.FINE_PAGE_LOG2)
                .coarseCellLog2(SbmV2Format.COARSE_CELL_LOG2)
                .pageDirectoryOffset(SbmV2Format.HEADER_BYTES)
                .payloadEndOffset(plan.payloadEndOffset)
                .pageDirectoryRawBytes(plan.directoryRawBytes)
                .pageCount(plan.pageCount)
                .mixedPageCount(plan.mixedPageCount)
                .requiredFeatures(plan.requiredFeatures)
                .payloadSha256(payloadSha256)
                .totalFileBytes(plan.totalFileBytes)
                .directoryFrameBytes(plan.directoryFrame.bytes.length)
                .build();
    }

    // ------------------------------------------------------------------
    // File primitives / backup handling
    // ------------------------------------------------------------------

    private static void writeFully(FileChannel channel, byte[] data, int offset, int length,
                                   long position) throws IOException {
        ByteBuffer buffer = ByteBuffer.wrap(data, offset, length);
        long at = position;
        int idle = 0;
        while (buffer.hasRemaining()) {
            int n = channel.write(buffer, at);
            if (n < 0) {
                throw new IOException("file channel closed while writing at offset " + at);
            }
            if (n == 0) {
                if (++idle > 1000) {
                    throw new IOException("file channel made no progress at offset " + at);
                }
                continue;
            }
            idle = 0;
            at += n;
        }
    }

    /**
     * Replaces target with temp. Primary path is an atomic rename. If the file system reports
     * atomic move unsupported, fall back to moving the old target to a safety path, moving temp
     * into place and restoring the old target on failure.
     */
    private static void atomicReplace(Path temp, Path target, boolean hadTarget) throws IOException {
        try {
            Files.move(temp, target, StandardCopyOption.ATOMIC_MOVE,
                    StandardCopyOption.REPLACE_EXISTING);
            return;
        } catch (AtomicMoveNotSupportedException | UnsupportedOperationException e) {
            // Fall through to the non-atomic fallback below.
        }
        if (!hadTarget) {
            Files.move(temp, target, StandardCopyOption.REPLACE_EXISTING);
            return;
        }
        Path safety = target.resolveSibling("." + target.getFileName() + ".old."
                + ProcessHandle.current().pid() + "." + Long.toUnsignedString(
                java.util.concurrent.ThreadLocalRandom.current().nextLong(), 36) + ".tmp");
        Files.move(target, safety, StandardCopyOption.REPLACE_EXISTING);
        try {
            Files.move(temp, target, StandardCopyOption.REPLACE_EXISTING);
        } catch (IOException moveFailure) {
            try {
                Files.move(safety, target, StandardCopyOption.REPLACE_EXISTING);
            } catch (IOException restoreFailure) {
                moveFailure.addSuppressed(restoreFailure);
            }
            throw moveFailure;
        }
        try {
            Files.deleteIfExists(safety);
        } catch (IOException ignored) {
            // Target is already complete; a leftover safety file is recoverable and non-authoritative.
        }
    }

    /**
     * Installs {@code backup} as a hard link to the existing target (fallback: copy + fsync),
     * replacing any older .prev only after the new link/copy is complete.
     */
    private static void installBackup(Path target, Path backup, boolean fsync) throws IOException {
        Path parent = target.getParent();
        Path tempBackup = Files.createTempFile(parent,
                "." + backup.getFileName() + ".", ".tmp");
        try {
            try {
                Files.delete(tempBackup);
                Files.createLink(tempBackup, target);
            } catch (UnsupportedOperationException | IOException linkFailure) {
                // Hard links unavailable: fall back to a full copy of the old generation.
                Files.copy(target, tempBackup, StandardCopyOption.REPLACE_EXISTING);
                if (fsync) {
                    fsyncFile(tempBackup);
                }
            }
            try {
                Files.move(tempBackup, backup, StandardCopyOption.ATOMIC_MOVE,
                        StandardCopyOption.REPLACE_EXISTING);
            } catch (AtomicMoveNotSupportedException | UnsupportedOperationException e) {
                Files.move(tempBackup, backup, StandardCopyOption.REPLACE_EXISTING);
            }
        } finally {
            try {
                Files.deleteIfExists(tempBackup);
            } catch (IOException ignored) {
                // Best-effort cleanup of an auxiliary .tmp file.
            }
        }
    }

    private static void fsyncFile(Path path) throws IOException {
        try (FileChannel channel = FileChannel.open(path, StandardOpenOption.WRITE)) {
            channel.force(true);
        }
    }

    /**
     * Best-effort directory fsync. Windows' default provider cannot open a directory channel, so
     * failures here are ignored; file data/metadata has already been forced before the rename.
     */
    private static void fsyncDirectoryBestEffort(Path directory) {
        try (FileChannel channel = FileChannel.open(directory, StandardOpenOption.READ)) {
            channel.force(true);
        } catch (IOException | UnsupportedOperationException ignored) {
            // Documented platform limitation (Windows); not a save failure.
        }
    }
}
