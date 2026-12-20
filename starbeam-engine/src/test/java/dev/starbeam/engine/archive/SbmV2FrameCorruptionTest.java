package dev.starbeam.engine.archive;

import dev.starbeam.engine.BinaryStarMap;
import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.util.Arrays;
import java.util.function.Consumer;

import static dev.starbeam.engine.archive.ArchiveTestSupport.*;
import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Frame-level corruption: directory frame headers/CRC/stream, page frame headers/CRC/stream,
 * semantic directory validation, canonical MIXED enforcement, codec/feature failures and
 * fail-closed behavior.
 */
class SbmV2FrameCorruptionTest {

    private static final int P0 = pageId(0, 0, 0);
    private static final int P1 = pageId(1, 0, 0);
    private static final int P2 = pageId(2, 0, 0);

    /** Two MIXED pages (p0 popcount 1, p2 random), p1 ALL_PASSABLE, everything else ALL_BARRIER. */
    private static BinaryStarMap twoMixedMap() {
        byte[] states = new byte[BinaryStarMap.PAGE_COUNT];
        long[][] mixed = new long[BinaryStarMap.PAGE_COUNT][];
        states[P0] = BinaryStarMap.MIXED;
        mixed[P0] = singlePassablePage(0, 0, 0);
        states[P1] = BinaryStarMap.ALL_PASSABLE;
        states[P2] = BinaryStarMap.MIXED;
        mixed[P2] = randomWords(0x0123456789ABCDEFL);
        BinaryStarMap map = new BinaryStarMap();
        map.installPages(states, mixed);
        return map;
    }

    private static int frame0(byte[] rawArchive) {
        return rawDirectoryStart(rawArchive) + 1_048_576;
    }

    private static LoadedSector read(byte[] archive, LoadOptions options) throws IOException {
        return SbmV2Reader.read(archive, fingerprint(), options);
    }

    private static byte[] directoryMutation(byte[] valid, Consumer<byte[]> mutation) {
        byte[] bad = valid.clone();
        mutation.accept(bad);
        fixRawDirectoryChecksums(bad);
        return bad;
    }

    // ------------------------------------------------------------------
    // Directory frame header / stream corruption
    // ------------------------------------------------------------------

    @Test
    void directoryFrameHeaderAndStreamCorruptionIsRejected() throws Exception {
        byte[] valid = defaultArchive(new BinaryStarMap());
        int dirOffset = 320;
        int payloadEnd = (int) le64(valid, 208);

        // Unknown codec ids are typed unsupported-codec errors (SHA skipped so we reach the frame).
        for (int unknownCodec : new int[]{4, 7, 255}) {
            byte[] bad = valid.clone();
            bad[dirOffset] = (byte) unknownCodec;
            assertThrows(UnsupportedCodecException.class,
                    () -> read(bad, LoadOptions.headerAndFrames()));
        }
        // A known optional codec without its requiredFeatures bit is a format error even before
        // plugin lookup.
        for (int optionalCodec : new int[]{2, 3}) {
            byte[] bad = valid.clone();
            bad[dirOffset] = (byte) optionalCodec;
            assertThrows(ArchiveFormatException.class,
                    () -> read(bad, LoadOptions.headerAndFrames()));
        }

        // frameFlags must be 0.
        for (int flags : new int[]{1, 2, 0x80}) {
            byte[] bad = valid.clone();
            bad[dirOffset + 1] = (byte) flags;
            assertThrows(ArchiveCorruptedException.class,
                    () -> read(bad, LoadOptions.headerAndFrames()));
        }

        // rawLen must equal 1,048,576.
        for (long rawLen : new long[]{0L, 1_048_575L, 1_048_577L, 0xFFFF_FFFFL}) {
            byte[] bad = valid.clone();
            putLe32(bad, dirOffset + 4, rawLen);
            assertThrows(ArchiveCorruptedException.class,
                    () -> read(bad, LoadOptions.headerAndFrames()));
        }

        // storedLen must be within [1, 2 MiB] and within the payload.
        int actualStored = le32(valid, dirOffset + 8);
        assertTrue(actualStored > 0 && actualStored < 1_048_576);
        for (long storedLen : new long[]{0L, 2L * 1024 * 1024 + 1L, 0xFFFF_FFFFL,
                payloadEnd - dirOffset - 16L + 1L}) {
            byte[] bad = valid.clone();
            putLe32(bad, dirOffset + 8, storedLen);
            assertThrows(ArchiveCorruptedException.class,
                    () -> read(bad, LoadOptions.headerAndFrames()),
                    "directory storedLen " + storedLen);
        }

        // rawCrc mismatch (header and compressed stream unchanged).
        byte[] badCrc = valid.clone();
        flipBit(badCrc, dirOffset + 12, 0x01);
        assertThrows(ArchiveCorruptedException.class,
                () -> read(badCrc, LoadOptions.headerAndFrames()));

        // Stored stream bit flips: FULL's aggregate SHA-256 catches every change to stored bytes,
        // including any change that happens to decode to the same raw directory (e.g. padding bits).
        // HEADER_AND_FRAMES deliberately does not hash stored bytes; it relies on the frame CRC of
        // the decompressed bytes, so a semantically harmless stored-bit change is not necessarily
        // detectable in that trusted-storage mode.
        for (int delta : new int[]{0, actualStored / 2, actualStored - 1}) {
            byte[] badStream = valid.clone();
            flipBit(badStream, dirOffset + 16 + delta, 0x01);
            assertThrows(ArchiveCorruptedException.class,
                    () -> read(badStream, LoadOptions.full()),
                    "directory stream flip at +" + delta);
        }
    }

    @Test
    void frameReservedBytesAreIgnoredWhenAggregateDigestIsSkipped() throws Exception {
        // docs/02 §6.2/§6.10: reserved bits/fields are written zero and ignored on read; only
        // frameFlags is explicitly a reject-on-nonzero field.
        byte[] valid = defaultArchive(new BinaryStarMap());
        int dirOffset = 320;
        byte[] reservedDir = valid.clone();
        reservedDir[dirOffset + 2] = 0x5A;
        reservedDir[dirOffset + 3] = (byte) 0xA5;
        LoadedSector loaded = read(reservedDir, LoadOptions.headerAndFrames());
        assertEquals(0L, loaded.map().passableCount());
        assertEquals(0, countMixedPages(loaded.map()));
        // The payload digest covers the mutated bytes, so FULL still rejects the archive.
        assertThrows(ArchiveCorruptedException.class, () -> read(reservedDir, LoadOptions.full()));

        // Reserved bytes of a page frame are likewise ignored (HEADER_AND_FRAMES skips payload SHA).
        byte[] raw = rawArchive(twoMixedMap());
        int f0 = frame0(raw);
        byte[] reservedPage = raw.clone();
        reservedPage[f0 + 2] = 0x5A;
        reservedPage[f0 + 3] = (byte) 0xA5;
        LoadedSector pageLoaded = read(reservedPage, LoadOptions.headerAndFrames());
        assertEquals(2, pageLoaded.metadata().mixedPageCount());
        assertTrue(pageLoaded.map().isPassable(0, 0, 0));
        assertThrows(ArchiveCorruptedException.class, () -> read(reservedPage, LoadOptions.full()));
    }

    private static int countMixedPages(BinaryStarMap map) {
        int count = 0;
        for (byte state : map.copyPageStates()) {
            if (state == BinaryStarMap.MIXED) {
                count++;
            }
        }
        return count;
    }

    // ------------------------------------------------------------------
    // Page frame header / stream corruption
    // ------------------------------------------------------------------

    @Test
    void pageFrameHeaderAndPayloadCorruptionIsRejected() throws Exception {
        byte[] valid = rawArchive(twoMixedMap());
        int f0 = frame0(valid);
        int payloadEnd = (int) le64(valid, 208);
        assertEquals(f0 + 2 * 528, payloadEnd);
        assertEquals(2 | (f0 << 2), rawDirectoryEntry(valid, P0));
        assertEquals(2 | ((f0 + 528) << 2), rawDirectoryEntry(valid, P2));
        assertEquals(0, le32(valid, f0) & 0xFF, "page 0 RAW codec");
        assertEquals(512, le32(valid, f0 + 4));
        assertEquals(512, le32(valid, f0 + 8));

        // flags must be 0.
        for (int flags : new int[]{1, 2, 0x80}) {
            byte[] bad = valid.clone();
            bad[f0 + 1] = (byte) flags;
            assertThrows(ArchiveCorruptedException.class,
                    () -> read(bad, LoadOptions.headerAndFrames()));
            assertThrows(ArchiveCorruptedException.class,
                    () -> read(bad, LoadOptions.full()));
        }

        // rawLen must equal 512.
        for (long rawLen : new long[]{0L, 511L, 513L, 1024L, 0xFFFF_FFFFL}) {
            byte[] bad = valid.clone();
            putLe32(bad, f0 + 4, rawLen);
            assertThrows(ArchiveCorruptedException.class,
                    () -> read(bad, LoadOptions.headerAndFrames()),
                    "page rawLen " + rawLen);
        }

        // storedLen must be within [1, 4096] and within the payload.
        for (long storedLen : new long[]{0L, 4097L, 4096L, 0xFFFF_FFFFL,
                payloadEnd - f0 - 16L + 1L}) {
            byte[] bad = valid.clone();
            putLe32(bad, f0 + 8, storedLen);
            assertThrows(ArchiveCorruptedException.class,
                    () -> read(bad, LoadOptions.headerAndFrames()),
                    "page storedLen " + storedLen);
        }

        // rawCrc mismatch.
        byte[] badCrc = valid.clone();
        flipBit(badCrc, f0 + 12, 0x01);
        assertThrows(ArchiveCorruptedException.class,
                () -> read(badCrc, LoadOptions.headerAndFrames()));

        // Raw payload bit flips: CRC mismatch in RAW mode.
        for (int delta : new int[]{0, 1, 100, 511}) {
            byte[] badPayload = valid.clone();
            flipBit(badPayload, f0 + 16 + delta, 0x01);
            assertThrows(ArchiveCorruptedException.class,
                    () -> read(badPayload, LoadOptions.headerAndFrames()),
                    "page payload flip at +" + delta);
        }

        // Unknown page codec ids.
        for (int unknownCodec : new int[]{4, 7, 255}) {
            byte[] bad = valid.clone();
            bad[f0] = (byte) unknownCodec;
            assertThrows(UnsupportedCodecException.class,
                    () -> read(bad, LoadOptions.headerAndFrames()));
        }
        // Optional codec without its requiredFeatures bit is rejected before plugin lookup.
        for (int optionalCodec : new int[]{2, 3}) {
            byte[] bad = valid.clone();
            bad[f0] = (byte) optionalCodec;
            assertThrows(ArchiveFormatException.class,
                    () -> read(bad, LoadOptions.headerAndFrames()));
        }

        // A declared DEFLATE frame containing RAW bytes: invalid zlib stream -> corrupted.
        byte[] mislabeled = valid.clone();
        mislabeled[f0] = (byte) SbmV2Format.CODEC_DEFLATE;
        assertThrows(ArchiveCorruptedException.class,
                () -> read(mislabeled, LoadOptions.headerAndFrames()));
    }

    // ------------------------------------------------------------------
    // Directory semantics with all CRCs/digests valid
    // ------------------------------------------------------------------

    @Test
    void directorySemanticCorruptionWithFixedChecksumsIsRejected() throws Exception {
        BinaryStarMap map = twoMixedMap();
        byte[] valid = rawArchive(map);
        int f0 = frame0(valid);
        int f2 = f0 + 528;
        int payloadEnd = (int) le64(valid, 208);
        int rawStart = rawDirectoryStart(valid);
        assertEquals(f0, rawDirectoryEntry(valid, P0) >>> 2);
        assertEquals(f2, rawDirectoryEntry(valid, P2) >>> 2);
        assertEquals(1, rawDirectoryEntry(valid, P1));
        LoadedSector good = read(valid, LoadOptions.full());
        assertEquals(2, good.metadata().mixedPageCount());
        assertTrue(good.map().isPassable(0, 0, 0));

        // state 3 is reserved/illegal.
        byte[] illegalState = directoryMutation(valid,
                a -> putRawDirectoryEntry(a, P1, 3));
        assertThrows(ArchiveCorruptedException.class,
                () -> read(illegalState, LoadOptions.full()));

        // Non-MIXED entries must have offset bits zero.
        byte[] passableWithOffset = directoryMutation(valid,
                a -> putRawDirectoryEntry(a, P1, 1 | (f0 << 2)));
        assertThrows(ArchiveCorruptedException.class,
                () -> read(passableWithOffset, LoadOptions.full()));
        int p3 = pageId(3, 0, 0);
        assertEquals(0, rawDirectoryEntry(valid, p3));
        byte[] barrierWithOffset = directoryMutation(valid,
                a -> putRawDirectoryEntry(a, p3, f0 << 2)); // state 0, nonzero offset bits
        assertThrows(ArchiveCorruptedException.class,
                () -> read(barrierWithOffset, LoadOptions.full()));
        byte[] barrierWithOffset2 = directoryMutation(valid,
                a -> putRawDirectoryEntry(a, p3, 1 | (f0 << 2))); // state 1, nonzero offset
        assertThrows(ArchiveCorruptedException.class,
                () -> read(barrierWithOffset2, LoadOptions.full()));

        // MIXED offsets must point inside [directoryFrameEnd, payloadEnd - 16].
        long[] badOffsets = {
                0L, 320L, rawStart, rawStart + 100L, rawStart + 1_048_575L,
                payloadEnd - 16L, payloadEnd - 8L, payloadEnd, payloadEnd + 1L, payloadEnd + 100L
        };
        for (long badOffset : badOffsets) {
            // For offsets that point at footer/end, the directory parser itself rejects the range.
            // For in-payload offsets, frame parsing/overlap checks reject them. Either way: corrupt.
            if (badOffset >= (1L << 30)) {
                continue;
            }
            byte[] bad = directoryMutation(valid,
                    a -> putRawDirectoryEntry(a, P0, 2 | ((int) badOffset << 2)));
            assertThrows(ArchiveException.class,
                    () -> read(bad, LoadOptions.full()),
                    "MIXED page offset " + badOffset + " must be rejected");
        }

        // Duplicate offsets (shared frames) are forbidden.
        byte[] duplicate = directoryMutation(valid,
                a -> putRawDirectoryEntry(a, P2, rawDirectoryEntry(a, P0)));
        ArchiveCorruptedException dupEx = assertThrows(ArchiveCorruptedException.class,
                () -> read(duplicate, LoadOptions.full()));
        assertTrue(dupEx.getMessage().contains("overlap") || dupEx.getMessage().contains("duplicate")
                || dupEx.getMessage().contains("forbidden"), dupEx.getMessage());

        // Distinct but overlapping offsets are forbidden too (p2 points 16 bytes into p0's frame).
        byte[] overlap = directoryMutation(valid,
                a -> putRawDirectoryEntry(a, P2, 2 | ((f0 + 16) << 2)));
        ArchiveCorruptedException overlapEx = assertThrows(ArchiveCorruptedException.class,
                () -> read(overlap, LoadOptions.full()));
        assertTrue(overlapEx.getMessage().contains("overlap") || overlapEx.getMessage().contains("duplicate")
                || overlapEx.getMessage().contains("forbidden"), overlapEx.getMessage());

        // header mixedPageCount must equal the number of state=2 entries.
        for (long declared : new long[]{0L, 1L, 3L, 262_144L}) {
            byte[] badCount = valid.clone();
            putLe32(badCount, 224, declared);
            fixHeaderCrc(badCount);
            assertThrows(ArchiveCorruptedException.class,
                    () -> read(badCount, LoadOptions.full()),
                    "mixedPageCount " + declared);
        }
    }

    // ------------------------------------------------------------------
    // Canonical MIXED / orphan bytes / fail-closed
    // ------------------------------------------------------------------

    @Test
    void nonCanonicalMixedPagesWithPopcountZeroOr4096AreRejected() throws Exception {
        byte[] valid = rawArchive(twoMixedMap());
        int f0 = frame0(valid);
        int payloadEnd = (int) le64(valid, 208);
        assertEquals(512, le32(valid, f0 + 4));
        assertEquals(512, le32(valid, f0 + 8));
        assertTrue(f0 + 16 + 512 <= payloadEnd);

        for (int fill : new int[]{0x00, 0xFF}) {
            byte[] bad = valid.clone();
            Arrays.fill(bad, f0 + 16, f0 + 16 + 512, (byte) fill);
            fixRawPageChecksums(bad, f0); // new rawCrc, payload SHA and header CRC all valid
            // Directory is valid, rawLen=512, RAW storedLen=512, raw CRC matches, SHA matches.
            ArchiveCorruptedException ex = assertThrows(ArchiveCorruptedException.class,
                    () -> read(bad, LoadOptions.full()),
                    "non-canonical MIXED with fill 0x" + Integer.toHexString(fill));
            assertTrue(ex.getMessage().contains("non-canonical")
                            || ex.getMessage().contains("passableCount"),
                    "expected non-canonical diagnostic, got: " + ex.getMessage());
            // HEADER_AND_FRAMES must reject it too (canonicality is structural, not SHA-only).
            assertThrows(ArchiveCorruptedException.class,
                    () -> read(bad, LoadOptions.headerAndFrames()));
        }

        // Popcount 1 (already p0) and popcount 4095 must remain acceptable canonical pages.
        LoadedSector good = read(valid, LoadOptions.full());
        assertEquals(1, popcount(good.map().mixedWordsReadOnly(P0)));
        int p2pop = popcount(good.map().mixedWordsReadOnly(P2));
        assertTrue(p2pop >= 1 && p2pop <= 4095);
    }

    @Test
    void orphanedPageFrameBytesAreIgnoredButNonMixedOffsetIsRejected() throws Exception {
        // Changing p0 to ALL_BARRIER with offset 0 (and decrementing mixedPageCount) leaves p0's
        // old frame bytes unreferenced in a payload gap. The format describes frames through the
        // directory and does not require contiguous coverage; non-MIXED entries must carry no
        // offset, but unreferenced gap bytes are not a "frame on a non-MIXED page". This test
        // documents that boundary; the same state change *with* an offset is rejected above.
        byte[] valid = rawArchive(twoMixedMap());
        int f0 = frame0(valid);
        byte[] orphaned = valid.clone();
        putRawDirectoryEntry(orphaned, P0, 0); // ALL_BARRIER, offset 0; p0's old frame is now unreferenced
        putLe32(orphaned, 224, 1); // header mixedPageCount: only p2 remains MIXED
        fixRawDirectoryChecksums(orphaned);

        LoadedSector loaded = read(orphaned, LoadOptions.full());
        assertEquals(1, loaded.metadata().mixedPageCount());
        assertEquals(BinaryStarMap.ALL_BARRIER, loaded.map().pageStateAt(P0));
        assertEquals(BinaryStarMap.MIXED, loaded.map().pageStateAt(P2));
        assertFalse(loaded.map().isPassable(0, 0, 0));
        assertTrue(loaded.map().isBarrier(0, 0, 0));
        // p2's frame and semantics are unchanged.
        assertEquals(BinaryStarMap.MIXED, loaded.map().pageStateAt(P2));
        assertArrayEquals(goodWordsAt(valid, P2), loaded.map().mixedWordsReadOnly(P2));

        // In contrast, claiming ALL_BARRIER yet carrying a nonzero offset is explicitly invalid.
        byte[] withOffset = directoryMutation(valid, a -> putRawDirectoryEntry(a, P1, f0 << 2));
        assertThrows(ArchiveCorruptedException.class,
                () -> read(withOffset, LoadOptions.full()));
    }

    private static long[] goodWordsAt(byte[] rawArchive, int page) {
        long[] words = new long[64];
        int entry = rawDirectoryEntry(rawArchive, page);
        int off = entry >>> 2;
        for (int i = 0; i < 64; i++) {
            words[i] = le64(rawArchive, off + 16 + i * 8);
        }
        return words;
    }
}
