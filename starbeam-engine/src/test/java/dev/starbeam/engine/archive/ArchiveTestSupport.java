package dev.starbeam.engine.archive;

import dev.starbeam.engine.BinaryStarMap;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Random;
import java.util.SplittableRandom;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** Shared fixtures and byte-level helpers for the .sbm v2 archive tests. */
final class ArchiveTestSupport {
    private ArchiveTestSupport() {
    }

    static final byte[] POLICY_HASH = sha256("starbeam-test-policy-v1");
    static final byte[] MAPPING_HASH = sha256("starbeam-test-block-mapping-v1");
    static final byte[] WORLD_KEY = bytes(16, 0x10);
    static final byte[] DURABLE_TOKEN = bytes(16, 0x40);
    static final byte[] BUILD_HASH = sha256("starbeam-test-writer-build-v1");
    static final long WRITER_SESSION_ID = 0x811C9DC5FEDCBA98L; // deliberately high-bit set (u64)
    static final long DURABLE_SEQUENCE = 0x0102030405060708L;

    static byte[] sha256(String text) {
        try {
            return MessageDigest.getInstance("SHA-256")
                    .digest(text.getBytes(StandardCharsets.UTF_8));
        } catch (NoSuchAlgorithmException e) {
            throw new AssertionError(e);
        }
    }

    static byte[] bytes(int length, int start) {
        byte[] out = new byte[length];
        for (int i = 0; i < length; i++) {
            out[i] = (byte) (start + i * 7);
        }
        return out;
    }

    static PolicyFingerprint fingerprint() {
        return new PolicyFingerprint(POLICY_HASH, MAPPING_HASH);
    }

    static ArchiveMetadata.Builder metadataBuilder() {
        return ArchiveMetadata.builder()
                .revision(0x0000_0000_1234_5678L)
                .generation(42L)
                .sector(-7, 3, 15)
                .policyHash(POLICY_HASH)
                .blockStateMappingHash(MAPPING_HASH)
                .worldOrigin(0L, -64L, 512L)
                .worldKey(WORLD_KEY)
                .writerSessionId(WRITER_SESSION_ID)
                .worldDurableToken(DURABLE_TOKEN)
                .worldDurableSequence(DURABLE_SEQUENCE)
                .writerBuildHash(BUILD_HASH);
    }

    static ArchiveMetadata metadata() {
        return metadataBuilder().build();
    }

    static int pageId(int pageX, int pageY, int pageZ) {
        return ((pageY & 63) << 12) | ((pageZ & 63) << 6) | (pageX & 63);
    }

    /** Local index used by BinaryStarMap: word index = li >>> 6, bit = li & 63. */
    static int localIndex(int lx, int ly, int lz) {
        return ((ly & 15) << 8) | ((lz & 15) << 4) | (lx & 15);
    }

    static void setPassable(long[] words, int lx, int ly, int lz) {
        int li = localIndex(lx, ly, lz);
        words[li >>> 6] |= 1L << (li & 63);
    }

    static void setBarrier(long[] words, int lx, int ly, int lz) {
        int li = localIndex(lx, ly, lz);
        words[li >>> 6] &= ~(1L << (li & 63));
    }

    static long[] allWords() {
        long[] words = new long[64];
        Arrays.fill(words, -1L);
        return words;
    }

    static long[] singlePassablePage(int lx, int ly, int lz) {
        long[] words = new long[64];
        setPassable(words, lx, ly, lz);
        return words;
    }

    static long[] singleBarrierPage(int lx, int ly, int lz) {
        long[] words = allWords();
        setBarrier(words, lx, ly, lz);
        return words;
    }

    static long[] checkerboardPage() {
        long[] words = new long[64];
        for (int ly = 0; ly < 16; ly++) {
            for (int lz = 0; lz < 16; lz++) {
                for (int lx = 0; lx < 16; lx++) {
                    if (((lx + ly + lz) & 1) == 0) {
                        setPassable(words, lx, ly, lz);
                    }
                }
            }
        }
        return words;
    }

    static long[] randomWords(long seed) {
        SplittableRandom random = new SplittableRandom(seed);
        long[] words = new long[64];
        for (int i = 0; i < 64; i++) {
            words[i] = random.nextLong();
        }
        int pop = popcount(words);
        if (pop == 0) {
            words[0] |= 1L;
        } else if (pop == 4096) {
            words[0] &= ~1L;
        }
        return words;
    }

    static int popcount(long[] words) {
        int pop = 0;
        for (long word : words) {
            pop += Long.bitCount(word);
        }
        return pop;
    }

    /**
     * Builds a mixed fixture containing ALL_BARRIER, ALL_PASSABLE and MIXED pages (single one,
     * single zero, checkerboard, sparse, random) including the first and last page ids. A couple
     * of pages are first installed as uniform and then edited with setBarrier to exercise the
     * incremental path.
     */
    static BinaryStarMap mixedMap() {
        byte[] states = new byte[BinaryStarMap.PAGE_COUNT];
        long[][] mixed = new long[BinaryStarMap.PAGE_COUNT][];

        // Default is ALL_BARRIER. Explicit ALL_PASSABLE pages:
        int[] allPassablePages = {
                pageId(0, 0, 0), pageId(63, 0, 0), pageId(0, 0, 63), pageId(0, 63, 0),
                pageId(63, 63, 63)
        };
        for (int page : allPassablePages) {
            states[page] = BinaryStarMap.ALL_PASSABLE;
        }

        // MIXED pages:
        int singleOne = pageId(2, 0, 0);
        states[singleOne] = BinaryStarMap.MIXED;
        mixed[singleOne] = singlePassablePage(0, 0, 0);

        int singleZero = pageId(3, 0, 0);
        states[singleZero] = BinaryStarMap.MIXED;
        mixed[singleZero] = singleBarrierPage(5, 6, 7);

        int checker = pageId(4, 0, 0);
        states[checker] = BinaryStarMap.MIXED;
        mixed[checker] = checkerboardPage();

        int random = pageId(0, 1, 0);
        states[random] = BinaryStarMap.MIXED;
        mixed[random] = randomWords(0xC0FFEE123456789L);

        int sparse = pageId(0, 0, 1);
        states[sparse] = BinaryStarMap.MIXED;
        mixed[sparse] = new long[64];
        setPassable(mixed[sparse], 0, 0, 0);
        setPassable(mixed[sparse], 15, 0, 0);
        setPassable(mixed[sparse], 0, 15, 0);
        setPassable(mixed[sparse], 0, 0, 15);
        setPassable(mixed[sparse], 15, 15, 15);
        setPassable(mixed[sparse], 7, 8, 9);

        int mid = pageId(10, 5, 20);
        states[mid] = BinaryStarMap.MIXED;
        mixed[mid] = randomWords(0x5EED5EEDL);

        int last = BinaryStarMap.PAGE_COUNT - 1; // pageId(63,63,63), overwrites all-passable above
        states[last] = BinaryStarMap.MIXED;
        mixed[last] = randomWords(0xFACEFEEDL);

        BinaryStarMap map = new BinaryStarMap();
        map.installPages(states, mixed);

        // Incremental edits after install:
        // pageId(1,0,0) starts ALL_BARRIER; one PASSABLE cell turns it into MIXED popcount 1.
        assertTrue(map.isBarrier(pageX(1), pageY(1), pageZ(1)));
        map.setBarrier(16, 0, 0, false);
        // pageId(0,0,0) starts ALL_PASSABLE; one BARRIER cell turns it into MIXED popcount 4095.
        assertTrue(map.isPassable(0, 0, 0));
        map.setBarrier(3, 4, 5, true);
        // Modify the random page through the incremental API too.
        map.setBarrier(5, 16 + 6, 7, true);
        map.setBarrier(8, 16 + 9, 10, false);
        return map;
    }

    private static int pageX(int page) {
        return (page & 63) << 4;
    }

    private static int pageY(int page) {
        return ((page >>> 12) & 63) << 4;
    }

    private static int pageZ(int page) {
        return ((page >>> 6) & 63) << 4;
    }

    /**
     * A map built from resetAllPassable + setBarrier edits (all pages start ALL_PASSABLE; edits
     * create MIXED pages across several regions, including high and low coordinates).
     */
    static BinaryStarMap editedOpenMap() {
        BinaryStarMap map = new BinaryStarMap();
        map.resetAllPassable();
        // A small 5x5x5 shell near the origin (makes several pages MIXED).
        for (int x = 0; x <= 4; x++) {
            for (int y = 0; y <= 4; y++) {
                for (int z = 0; z <= 4; z++) {
                    if (x == 0 || x == 4 || y == 0 || y == 4 || z == 0 || z == 4) {
                        map.setBarrier(x, y, z, true);
                    }
                }
            }
        }
        // A second shell at a page boundary / high coordinates.
        for (int x = 1016; x <= 1020; x++) {
            for (int y = 500; y <= 504; y++) {
                for (int z = 1008; z <= 1012; z++) {
                    if (x == 1016 || x == 1020 || y == 500 || y == 504 || z == 1008 || z == 1012) {
                        map.setBarrier(x, y, z, true);
                    }
                }
            }
        }
        // Scattered barriers in a few other pages, plus a deep single barrier.
        int[][] scattered = {
                {17, 0, 0}, {33, 0, 0}, {0, 17, 0}, {0, 0, 17}, {31, 31, 31},
                {1023, 0, 0}, {0, 1023, 0}, {0, 0, 1023}, {1023, 1023, 1023},
                {500, 333, 777}, {8, 8, 8}, {9, 9, 9}, {700, 800, 900}
        };
        for (int[] c : scattered) {
            map.setBarrier(c[0], c[1], c[2], true);
        }
        // A single PASSABLE island inside an otherwise mostly-barrier page would require first
        // making the page all-barrier; leave this open map with ALL_PASSABLE -> MIXED pages.
        return map;
    }

    /** For a barrier at local coordinates in page 0, checks page 0 becomes MIXED with 1 PASSABLE. */
    static BinaryStarMap mixedSinglePassableMap() {
        BinaryStarMap map = new BinaryStarMap();
        map.resetAllBarrier(); // also initializes counts/summaries for the incremental edit path
        map.setBarrier(0, 0, 0, false); // ALL_BARRIER page -> MIXED, popcount 1
        return map;
    }

    static SaveOptions raw() {
        return SaveOptions.rawOnly();
    }

    static SaveOptions deflate() {
        return SaveOptions.deflate();
    }

    static byte[] rawArchive(BinaryStarMap map) throws Exception {
        return SbmV2Writer.writeToBytes(map, metadata(), SaveOptions.rawOnly());
    }

    static byte[] defaultArchive(BinaryStarMap map) throws Exception {
        return SbmV2Writer.writeToBytes(map, metadata(), SaveOptions.defaults());
    }

    static LoadedSector load(byte[] bytes) throws Exception {
        return SbmV2Reader.read(bytes, fingerprint(), LoadOptions.full());
    }

    static void assertHeaderMatchesMetadata(byte[] archive, ArchiveMetadata meta) {
        assertEquals(320, meta.headerBytes());
        assertEquals(2, meta.formatVersion());
        assertEquals(meta.totalFileBytes(), archive.length);
        assertEquals(meta.payloadEndOffset() + 16, meta.totalFileBytes());
        assertArrayEquals(meta.payloadSha256(), Arrays.copyOfRange(archive, 240, 272));
    }

    static void assertMapsEquivalent(BinaryStarMap expected, BinaryStarMap actual,
                                     boolean compareAllLines) {
        assertArrayEquals(expected.copyPageStates(), actual.copyPageStates(),
                "page states must round-trip exactly");
        int mixed = 0;
        for (int page = 0; page < BinaryStarMap.PAGE_COUNT; page++) {
            if (expected.pageStateAt(page) == BinaryStarMap.MIXED) {
                mixed++;
                long[] ew = expected.mixedWordsReadOnly(page);
                long[] aw = actual.mixedWordsReadOnly(page);
                assertNotNull(ew);
                assertNotNull(aw);
                assertArrayEquals(ew, aw, "PASSABLE bitmap mismatch at page " + page);
            } else {
                assertEquals(null, actual.mixedWordsReadOnly(page),
                        "non-MIXED page must not carry a bitmap at page " + page);
            }
        }
        assertEquals(mixed, countMixed(expected));
        assertEquals(mixed, countMixed(actual));
        assertEquals(expected.barrierCount(), actual.barrierCount());
        assertEquals(expected.passableCount(), actual.passableCount());

        // Deterministic random cell probes over the whole domain.
        SplittableRandom random = new SplittableRandom(0x5A17BEA3L);
        for (int i = 0; i < 3000; i++) {
            int x = random.nextInt(1024);
            int y = random.nextInt(1024);
            int z = random.nextInt(1024);
            assertEquals(expected.isBarrier(x, y, z), actual.isBarrier(x, y, z),
                    "isBarrier mismatch at " + x + "," + y + "," + z);
            assertEquals(expected.columnMask(x, y, z), actual.columnMask(x, y, z),
                    "columnMask mismatch at " + x + "," + y + "," + z);
        }
        // Boundary / special probes.
        int[][] probes = {
                {0, 0, 0}, {1023, 0, 0}, {0, 1023, 0}, {0, 0, 1023}, {1023, 1023, 1023},
                {3, 4, 5}, {16, 0, 0}, {5, 22, 7}, {8, 25, 10},
                {1016, 500, 1008}, {1020, 504, 1012}, {500, 333, 777}
        };
        for (int[] p : probes) {
            assertEquals(expected.isBarrier(p[0], p[1], p[2]), actual.isBarrier(p[0], p[1], p[2]),
                    "isBarrier mismatch at special probe " + Arrays.toString(p));
            assertEquals(expected.columnMask(p[0], p[1], p[2]),
                    actual.columnMask(p[0], p[1], p[2]),
                    "columnMask mismatch at special probe " + Arrays.toString(p));
        }

        // Root summaries: full comparison for small mixed tests, structured sampling otherwise.
        if (compareAllLines) {
            for (int axis = 0; axis < 3; axis++) {
                for (int u = 0; u < 1024; u++) {
                    for (int v = 0; v < 1024; v++) {
                        assertEquals(expected.lineMin(axis, u, v), actual.lineMin(axis, u, v),
                                "lineMin mismatch axis=" + axis + " u=" + u + " v=" + v);
                        assertEquals(expected.lineMax(axis, u, v), actual.lineMax(axis, u, v),
                                "lineMax mismatch axis=" + axis + " u=" + u + " v=" + v);
                    }
                }
            }
        } else {
            for (int axis = 0; axis < 3; axis++) {
                for (int u = 0; u < 1024; u += 13) {
                    for (int v = 0; v < 1024; v += 17) {
                        assertEquals(expected.lineMin(axis, u, v), actual.lineMin(axis, u, v));
                        assertEquals(expected.lineMax(axis, u, v), actual.lineMax(axis, u, v));
                    }
                }
            }
        }
    }

    static int countMixed(BinaryStarMap map) {
        int mixed = 0;
        for (byte state : map.copyPageStates()) {
            if (state == BinaryStarMap.MIXED) {
                mixed++;
            }
        }
        return mixed;
    }

    // ------------------------------------------------------------------
    // byte-level test helpers
    // ------------------------------------------------------------------

    static int le16(byte[] data, int offset) {
        return (data[offset] & 0xFF) | ((data[offset + 1] & 0xFF) << 8);
    }

    static int le32(byte[] data, int offset) {
        return (data[offset] & 0xFF)
                | ((data[offset + 1] & 0xFF) << 8)
                | ((data[offset + 2] & 0xFF) << 16)
                | ((data[offset + 3] & 0xFF) << 24);
    }

    static long le64(byte[] data, int offset) {
        return (data[offset] & 0xFFL)
                | ((data[offset + 1] & 0xFFL) << 8)
                | ((data[offset + 2] & 0xFFL) << 16)
                | ((data[offset + 3] & 0xFFL) << 24)
                | ((data[offset + 4] & 0xFFL) << 32)
                | ((data[offset + 5] & 0xFFL) << 40)
                | ((data[offset + 6] & 0xFFL) << 48)
                | ((data[offset + 7] & 0xFFL) << 56);
    }

    static void putLe16(byte[] data, int offset, int value) {
        data[offset] = (byte) value;
        data[offset + 1] = (byte) (value >>> 8);
    }

    static void putLe32(byte[] data, int offset, long value) {
        data[offset] = (byte) value;
        data[offset + 1] = (byte) (value >>> 8);
        data[offset + 2] = (byte) (value >>> 16);
        data[offset + 3] = (byte) (value >>> 24);
    }

    static void putLe64(byte[] data, int offset, long value) {
        data[offset] = (byte) value;
        data[offset + 1] = (byte) (value >>> 8);
        data[offset + 2] = (byte) (value >>> 16);
        data[offset + 3] = (byte) (value >>> 24);
        data[offset + 4] = (byte) (value >>> 32);
        data[offset + 5] = (byte) (value >>> 40);
        data[offset + 6] = (byte) (value >>> 48);
        data[offset + 7] = (byte) (value >>> 56);
    }

    static byte[] withHeaderCrcFixed(byte[] archive) {
        byte[] copy = archive.clone();
        putLe32(copy, 16, 0);
        putLe32(copy, 16, SbmCrc32c.headerCrc(copy));
        return copy;
    }

    static void fixHeaderCrc(byte[] archive) {
        putLe32(archive, 16, 0);
        putLe32(archive, 16, SbmCrc32c.headerCrc(archive));
    }

    static void fixPayloadDigestAndHeaderCrc(byte[] archive) {
        int dir = (int) le64(archive, 200);
        int payloadEnd = (int) le64(archive, 208);
        byte[] digest;
        try {
            MessageDigest md = MessageDigest.getInstance("SHA-256");
            md.update(archive, dir, payloadEnd - dir);
            digest = md.digest();
        } catch (NoSuchAlgorithmException e) {
            throw new AssertionError(e);
        }
        System.arraycopy(digest, 0, archive, 240, 32);
        fixHeaderCrc(archive);
    }

    /** Raw directory payload offset for archives written with SaveOptions.rawOnly(). */
    static int rawDirectoryStart(byte[] archive) {
        int dirOffset = (int) le64(archive, 200);
        return dirOffset + 16;
    }

    static int rawDirectoryEntry(byte[] archive, int pageId) {
        return le32(archive, rawDirectoryStart(archive) + pageId * 4);
    }

    static void putRawDirectoryEntry(byte[] archive, int pageId, int entry) {
        putLe32(archive, rawDirectoryStart(archive) + pageId * 4, entry);
    }

    /** Recomputes RAW directory frame rawCrc, payload SHA-256 and header CRC. */
    static void fixRawDirectoryChecksums(byte[] archive) {
        int dirOffset = (int) le64(archive, 200);
        int rawStart = rawDirectoryStart(archive);
        putLe32(archive, dirOffset + 12, SbmCrc32c.of(archive, rawStart, 1_048_576));
        fixPayloadDigestAndHeaderCrc(archive);
    }

    static void fixRawPageChecksums(byte[] archive, int frameOffset) {
        int rawLen = le32(archive, frameOffset + 4);
        putLe32(archive, frameOffset + 12, SbmCrc32c.of(archive, frameOffset + 16, rawLen));
        fixPayloadDigestAndHeaderCrc(archive);
    }

    static byte[] concat(byte[] prefix, byte[] suffix) {
        byte[] out = Arrays.copyOf(prefix, prefix.length + suffix.length);
        System.arraycopy(suffix, 0, out, prefix.length, suffix.length);
        return out;
    }

    static List<Integer> mixedPages(BinaryStarMap map) {
        List<Integer> pages = new ArrayList<>();
        for (int page = 0; page < BinaryStarMap.PAGE_COUNT; page++) {
            if (map.pageStateAt(page) == BinaryStarMap.MIXED) {
                pages.add(page);
            }
        }
        return pages;
    }

    static byte[] headerSlice(byte[] archive) {
        return Arrays.copyOfRange(archive, 0, 320);
    }

    static void flipBit(byte[] data, int offset, int bitMask) {
        data[offset] ^= (byte) bitMask;
    }

    static int[] randomInts(int count, long seed) {
        Random random = new Random(seed);
        int[] out = new int[count];
        for (int i = 0; i < count; i++) {
            out[i] = random.nextInt();
        }
        return out;
    }
}
