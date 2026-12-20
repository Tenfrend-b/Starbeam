package dev.starbeam.engine.archive;

import dev.starbeam.engine.BinaryStarMap;
import org.junit.jupiter.api.Test;

import java.security.MessageDigest;
import java.util.Arrays;
import java.util.HexFormat;

import static dev.starbeam.engine.archive.ArchiveTestSupport.*;
import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** Byte-exact checks of the v2 header, directory, frames, footer and writer canonical order. */
class SbmV2LayoutTest {

    private static final byte[] MAGIC = {'S', 'B', 'M', '2', '\r', '\n', 0x1A, '\n'};
    private static final byte[] END_MAGIC = {'S', 'B', 'M', '2', 'E', 'N', 'D', '\n'};

    @Test
    void rawHeaderFrameDirectoryFooterFollowDocumentedOffsets() throws Exception {
        // One MIXED page (page 0) with a single PASSABLE cell; everything else ALL_BARRIER.
        BinaryStarMap map = mixedSinglePassableMap();
        SaveOptions options = SaveOptions.rawOnly();
        EncodedArchive encoded = SbmV2Writer.encode(map, metadata(), options);
        byte[] a = encoded.bytes();
        ArchiveMetadata meta = encoded.metadata();

        final long dirFrameLen = 16L + 1_048_576L;
        final long pageFrameStart = 320L + dirFrameLen; // 1,048,912
        final long payloadEnd = pageFrameStart + 16L + 512L; // 1,049,440
        final long total = payloadEnd + 16L; // 1,049,456
        assertEquals(pageFrameStart, 1_048_912L);
        assertEquals(payloadEnd, 1_049_440L);
        assertEquals(total, a.length);
        assertEquals(total, meta.totalFileBytes());
        assertEquals(payloadEnd, meta.payloadEndOffset());
        assertEquals(320L, meta.pageDirectoryOffset());
        assertEquals(1_048_592, meta.directoryFrameBytes());
        assertEquals(1, meta.mixedPageCount());
        assertEquals(0, meta.requiredFeatures());

        // ---- Header: magic, version, sizes, flags, CRC ----
        assertArrayEquals(MAGIC, Arrays.copyOfRange(a, 0, 8));
        assertEquals(2, le16(a, 8), "formatVersion u16 at 8");
        assertEquals(320, le16(a, 10), "headerBytes u16 at 10");
        assertEquals(1, le32(a, 12), "headerFlags u32 at 12 (payloadSha256 bit0)");
        assertEquals(SbmCrc32c.headerCrc(a), le32(a, 16), "headerCrc32c over [0,320) with field zeroed");
        assertNotEquals(0, le32(a, 16));
        assertEquals(-7, le32(a, 20));
        assertEquals(3, le32(a, 24));
        assertEquals(15, le32(a, 28));
        assertEquals(1024, le32(a, 32));
        assertEquals(1024, le32(a, 36));
        assertEquals(1024, le32(a, 40));
        assertEquals(4, a[44] & 0xFF);
        assertEquals(6, a[45] & 0xFF);
        assertEquals(0, le16(a, 46), "reserved0");
        assertEquals(0x1234_5678L, le64(a, 48));
        assertEquals(42L, le64(a, 56));
        assertArrayEquals(POLICY_HASH, Arrays.copyOfRange(a, 64, 96));
        assertArrayEquals(MAPPING_HASH, Arrays.copyOfRange(a, 96, 128));
        assertEquals(0L, le64(a, 128));
        assertEquals(-64L, le64(a, 136));
        assertEquals(512L, le64(a, 144));
        assertArrayEquals(WORLD_KEY, Arrays.copyOfRange(a, 152, 168));
        assertEquals(WRITER_SESSION_ID, le64(a, 168));
        assertArrayEquals(DURABLE_TOKEN, Arrays.copyOfRange(a, 176, 192));
        assertEquals(DURABLE_SEQUENCE, le64(a, 192));
        assertEquals(320L, le64(a, 200), "pageDirectoryOffset");
        assertEquals(payloadEnd, le64(a, 208), "payloadEndOffset");
        assertEquals(1_048_576, le32(a, 216), "pageDirectoryRawBytes");
        assertEquals(262_144, le32(a, 220), "pageCount");
        assertEquals(1, le32(a, 224), "mixedPageCount");
        assertEquals(0, le32(a, 228), "requiredFeatures");
        assertEquals(0, le32(a, 232), "reserved1");
        assertEquals(0, le32(a, 236), "reserved2");
        byte[] expectedPayloadSha = MessageDigest.getInstance("SHA-256")
                .digest(Arrays.copyOfRange(a, 320, (int) payloadEnd));
        assertArrayEquals(expectedPayloadSha, Arrays.copyOfRange(a, 240, 272));
        assertArrayEquals(expectedPayloadSha, meta.payloadSha256());
        assertArrayEquals(BUILD_HASH, Arrays.copyOfRange(a, 272, 304));
        assertArrayEquals(new byte[16], Arrays.copyOfRange(a, 304, 320), "reserved3");

        // ---- Footer ----
        assertArrayEquals(END_MAGIC, Arrays.copyOfRange(a, (int) payloadEnd, (int) payloadEnd + 8));
        assertEquals(total, le64(a, (int) payloadEnd + 8));
        assertEquals(total, meta.totalFileBytes());

        // ---- Directory frame at 320: 16-byte header + RAW 1,048,576-byte directory ----
        int dirOffset = 320;
        assertEquals(0, a[dirOffset] & 0xFF, "RAW codec id 0");
        assertEquals(0, a[dirOffset + 1] & 0xFF, "frameFlags");
        assertEquals(0, le16(a, dirOffset + 2), "frame reserved");
        assertEquals(1_048_576, le32(a, dirOffset + 4), "directory rawLen");
        assertEquals(1_048_576, le32(a, dirOffset + 8), "directory storedLen (RAW)");
        byte[] rawDirectory = Arrays.copyOfRange(a, dirOffset + 16, dirOffset + 16 + 1_048_576);
        assertEquals(SbmCrc32c.of(rawDirectory), le32(a, dirOffset + 12), "directory rawCrc32c");
        assertArrayEquals(rawDirectory, Arrays.copyOfRange(a, rawDirectoryStart(a),
                rawDirectoryStart(a) + 1_048_576));
        for (int page = 0; page < 262_144; page++) {
            int entry = le32(a, dirOffset + 16 + page * 4);
            if (page == 0) {
                long off = pageFrameStart;
                int expectedEntry = 2 | ((int) off << 2);
                assertEquals(expectedEntry, entry, "MIXED page 0 entry: state=2 low bits, offset<<2");
                assertEquals(2, entry & 3);
                assertEquals(pageFrameStart, entry >>> 2);
            } else {
                assertEquals(0, entry, "every other page is implicit ALL_BARRIER (entry 0): page " + page);
            }
        }

        // ---- Page frame for page 0 at the absolute offset recorded in the directory ----
        int pageOffset = (int) pageFrameStart;
        assertEquals(0, a[pageOffset] & 0xFF, "RAW page codec id 0");
        assertEquals(0, a[pageOffset + 1] & 0xFF, "page frameFlags");
        assertEquals(0, le16(a, pageOffset + 2), "page frame reserved");
        assertEquals(512, le32(a, pageOffset + 4), "page rawLen");
        assertEquals(512, le32(a, pageOffset + 8), "page storedLen (RAW)");
        byte[] rawPage = Arrays.copyOfRange(a, pageOffset + 16, pageOffset + 16 + 512);
        assertEquals(SbmCrc32c.of(rawPage), le32(a, pageOffset + 12), "page rawCrc32c");
        // PASSABLE bitmap word 0 has only bit 0 set (local 0,0,0 PASSABLE; rest barriers).
        assertEquals(1L, le64(rawPage, 0));
        for (int word = 1; word < 64; word++) {
            assertEquals(0L, le64(rawPage, word * 8), "page PASSABLE word " + word);
        }
        for (int i = 8; i < 512; i++) {
            assertEquals(0, rawPage[i] & 0xFF, "page bitmap tail byte " + i);
        }
    }

    @Test
    void emptyUniformRawArchivesHaveOnlyDirectoryFrameAndNoPageFrames() throws Exception {
        for (boolean passable : new boolean[]{false, true}) {
            BinaryStarMap map = new BinaryStarMap();
            if (passable) {
                map.resetAllPassable();
            }
            EncodedArchive encoded = SbmV2Writer.encode(map, metadata(), SaveOptions.rawOnly());
            byte[] a = encoded.bytes();
            long expectedPayloadEnd = 320L + 16L + 1_048_576L;
            assertEquals(expectedPayloadEnd + 16L, a.length);
            assertEquals(expectedPayloadEnd, encoded.metadata().payloadEndOffset());
            assertEquals(0, encoded.metadata().mixedPageCount());
            int entryValue = passable ? 1 : 0;
            for (int page = 0; page < 262_144; page++) {
                assertEquals(entryValue, le32(a, rawDirectoryStart(a) + page * 4),
                        "uniform page " + page + " directory state");
            }
            assertArrayEquals(END_MAGIC, Arrays.copyOfRange(a, (int) expectedPayloadEnd,
                    (int) expectedPayloadEnd + 8));
            // No page frame bytes exist: only RAW dir frame and footer after header.
            assertEquals(320 + 16 + 1_048_576 + 16, a.length);
            assertEquals(0, le32(a, 208) - (320 + 16 + 1_048_576), "payloadEnd - dir frame end");
        }
    }

    @Test
    void directoryStateBitsOffsetsAndPageOrderAreCanonical() throws Exception {
        int p0 = pageId(0, 0, 0);
        int p1 = pageId(1, 0, 0);
        int p2 = pageId(2, 0, 0);
        int p64 = pageId(0, 1, 0);
        byte[] states = new byte[BinaryStarMap.PAGE_COUNT];
        long[][] mixed = new long[BinaryStarMap.PAGE_COUNT][];
        states[p0] = BinaryStarMap.MIXED;
        mixed[p0] = singlePassablePage(0, 0, 0);
        states[p1] = BinaryStarMap.ALL_PASSABLE;
        states[p2] = BinaryStarMap.MIXED;
        mixed[p2] = randomWords(0x1111222233334444L);
        states[p64] = BinaryStarMap.MIXED;
        mixed[p64] = checkerboardPage();
        BinaryStarMap map = new BinaryStarMap();
        map.installPages(states, mixed);

        EncodedArchive encoded = SbmV2Writer.encode(map, metadata(), SaveOptions.rawOnly());
        byte[] a = encoded.bytes();
        final int dirRawStart = rawDirectoryStart(a);
        int frame0 = 320 + 16 + 1_048_576;

        int entry0 = le32(a, dirRawStart + p0 * 4);
        int entry1 = le32(a, dirRawStart + p1 * 4);
        int entry2 = le32(a, dirRawStart + p2 * 4);
        int entry64 = le32(a, dirRawStart + p64 * 4);
        assertEquals(2, entry0 & 3);
        assertEquals(1, entry1, "ALL_PASSABLE entry is exactly state=1, offset bits zero");
        assertEquals(2, entry2 & 3);
        assertEquals(2, entry64 & 3);
        assertEquals(frame0, entry0 >>> 2);
        assertEquals(frame0 + 528, entry2 >>> 2, "second MIXED frame follows first in pageId order");
        assertEquals(frame0 + 528 + 528, entry64 >>> 2,
                "third MIXED frame follows second in pageId order");
        assertEquals(3, encoded.metadata().mixedPageCount());
        assertEquals(320 + 16 + 1_048_576 + 3 * 528 + 16, a.length);

        // Verify each RAW page frame's raw payload equals the installed PASSABLE words exactly.
        for (int page : new int[]{p0, p2, p64}) {
            int entry = le32(a, dirRawStart + page * 4);
            int off = entry >>> 2;
            assertEquals(0, a[off] & 0xFF);
            assertEquals(0, a[off + 1] & 0xFF);
            assertEquals(0, le16(a, off + 2));
            assertEquals(512, le32(a, off + 4));
            assertEquals(512, le32(a, off + 8));
            byte[] raw = Arrays.copyOfRange(a, off + 16, off + 16 + 512);
            assertEquals(SbmCrc32c.of(raw), le32(a, off + 12));
            long[] expectedWords = map.mixedWordsReadOnly(page);
            for (int word = 0; word < 64; word++) {
                assertEquals(expectedWords[word], le64(raw, word * 8),
                        "word " + word + " page " + page);
            }
        }
        // Non-MIXED entries have offset bits 0; every other page is ALL_BARRIER entry 0.
        for (int page = 0; page < 262_144; page++) {
            if (page == p0 || page == p1 || page == p2 || page == p64) {
                continue;
            }
            assertEquals(0, le32(a, dirRawStart + page * 4));
        }
    }

    @Test
    void writerIgnoresDerivedInputMetadataAndFillsActualFields() throws Exception {
        BinaryStarMap map = mixedSinglePassableMap();
        ArchiveMetadata bogusDerived = metadataBuilder()
                .formatVersion(99)
                .headerBytes(1)
                .headerFlags(0)
                .headerCrc32c(0xDEADBEEF)
                .size(1, 2, 3)
                .finePageLog2(9)
                .coarseCellLog2(7)
                .pageDirectoryOffset(5)
                .payloadEndOffset(12345)
                .pageDirectoryRawBytes(1)
                .pageCount(1)
                .mixedPageCount(999)
                .requiredFeatures(3)
                .payloadSha256(new byte[32])
                .totalFileBytes(1)
                .directoryFrameBytes(1)
                .build();
        EncodedArchive encoded = SbmV2Writer.encode(map, bogusDerived, SaveOptions.rawOnly());
        ArchiveMetadata m = encoded.metadata();
        assertEquals(2, m.formatVersion());
        assertEquals(320, m.headerBytes());
        assertEquals(1, m.headerFlags());
        assertEquals(1024, m.sizeX());
        assertEquals(1024, m.sizeY());
        assertEquals(1024, m.sizeZ());
        assertEquals(4, m.finePageLog2());
        assertEquals(6, m.coarseCellLog2());
        assertEquals(320, m.pageDirectoryOffset());
        assertEquals(1_048_576, m.pageDirectoryRawBytes());
        assertEquals(262_144, m.pageCount());
        assertEquals(1, m.mixedPageCount());
        assertEquals(0, m.requiredFeatures());
        assertEquals(encoded.bytes().length, m.totalFileBytes());
        assertEquals(1_048_592, m.directoryFrameBytes());
        assertEquals(SbmCrc32c.headerCrc(encoded.bytes()), m.headerCrc32c());
        // Binding fields still come from the caller's metadata.
        assertEquals(0x1234_5678L, m.revision());
        assertEquals(42L, m.generation());
        assertArrayEquals(POLICY_HASH, m.policyHash());
        assertArrayEquals(WORLD_KEY, m.worldKey());
        assertEquals(WRITER_SESSION_ID, m.writerSessionId());
        assertArrayEquals(encoded.metadata().payloadSha256(),
                Arrays.copyOfRange(encoded.bytes(), 240, 272));
    }

    @Test
    void encodeIsDeterministicForRawAndDeflate() throws Exception {
        BinaryStarMap map = mixedMap();
        for (SaveOptions options : new SaveOptions[]{SaveOptions.rawOnly(), SaveOptions.defaults()}) {
            byte[] first = SbmV2Writer.writeToBytes(map, metadata(), options);
            byte[] second = SbmV2Writer.writeToBytes(map, metadata(), options);
            assertArrayEquals(first, second, "same map/metadata/options should encode identically");
            EncodedArchive encoded = SbmV2Writer.encode(map, metadata(), options);
            assertArrayEquals(first, encoded.bytes());
            assertEquals(first.length, encoded.metadata().totalFileBytes());
        }
    }

    @Test
    void rawGoldenArchiveDigestIsStable() throws Exception {
        // Golden vector (RT-11): RAW archive for one MIXED page with a single PASSABLE cell at
        // local (0,0,0), using ArchiveTestSupport.metadata(). Freezes header fields, directory
        // entry encoding, RAW page frame layout, footer and the whole-file SHA-256.
        byte[] archive = SbmV2Writer.writeToBytes(mixedSinglePassableMap(), metadata(),
                SaveOptions.rawOnly());
        assertEquals(1_049_456, archive.length);
        String digest = HexFormat.of().formatHex(
                MessageDigest.getInstance("SHA-256").digest(archive));
        assertEquals("d16423493d10b91336fed9f6f289230972a3ea27f54a929eb2363fd9755a6c65",
                digest);
    }

    @Test
    void deflateArchiveUsesValidFrameHeadersAndSmallerDirectory() throws Exception {
        BinaryStarMap map = mixedSinglePassableMap();
        EncodedArchive encoded = SbmV2Writer.encode(map, metadata(), SaveOptions.defaults());
        byte[] a = encoded.bytes();
        int dirOffset = (int) le64(a, 200);
        assertEquals(1, a[dirOffset] & 0xFF, "sparse directory should use DEFLATE");
        assertEquals(0, a[dirOffset + 1] & 0xFF);
        assertEquals(0, le16(a, dirOffset + 2));
        assertEquals(1_048_576, le32(a, dirOffset + 4));
        int dirStored = le32(a, dirOffset + 8);
        assertTrue(dirStored > 0 && dirStored < 1_048_576,
                "DEFLATE directory should be smaller than RAW, got " + dirStored);
        assertTrue(dirStored <= 2 * 1024 * 1024);
        byte[] decoded = DeflateCodec.INSTANCE.decode(
                Arrays.copyOfRange(a, dirOffset + 16, dirOffset + 16 + dirStored), 1_048_576);
        assertEquals(SbmCrc32c.of(decoded), le32(a, dirOffset + 12));
        int entry0 = le32(decoded, 0);
        int pageOff = entry0 >>> 2;
        assertTrue(pageOff >= dirOffset + 16 + dirStored, "page frame starts after compressed dir frame");
        assertEquals(1, a[pageOff] & 0xFF, "sparse single-PASSABLE page should use DEFLATE");
        assertEquals(0, a[pageOff + 1] & 0xFF);
        assertEquals(512, le32(a, pageOff + 4));
        int pageStored = le32(a, pageOff + 8);
        assertTrue(pageStored > 0 && pageStored < 512);
        byte[] pageRaw = DeflateCodec.INSTANCE.decode(
                Arrays.copyOfRange(a, pageOff + 16, pageOff + 16 + pageStored), 512);
        assertEquals(1L, le64(pageRaw, 0));
        assertEquals(SbmCrc32c.of(pageRaw), le32(a, pageOff + 12));
        assertEquals(encoded.metadata().payloadEndOffset(),
                dirOffset + 16L + dirStored + 16L + pageStored);
        assertEquals(0, encoded.metadata().requiredFeatures(),
                "DEFLATE is a core feature and must not set optional feature bits");
    }
}
