package dev.starbeam.engine.archive;

import dev.starbeam.engine.BinaryStarMap;
import org.junit.jupiter.api.Test;

import java.util.Arrays;
import java.util.List;

import static dev.starbeam.engine.archive.ArchiveTestSupport.*;
import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

class SbmV2RoundTripTest {

    @Test
    void allBarrierRoundTripRawAndDeflate() throws Exception {
        BinaryStarMap map = new BinaryStarMap();
        assertEquals(0, map.passableCount());
        for (SaveOptions options : List.of(SaveOptions.rawOnly(), SaveOptions.defaults())) {
            EncodedArchive encoded = SbmV2Writer.encode(map, metadata(), options);
            LoadedSector loaded = SbmV2Reader.read(encoded.bytes(), fingerprint(),
                    LoadOptions.full());

            assertArrayEquals(map.copyPageStates(), loaded.map().copyPageStates());
            for (byte state : loaded.map().copyPageStates()) {
                assertEquals(BinaryStarMap.ALL_BARRIER, state);
            }
            assertEquals(1_073_741_824L, loaded.map().barrierCount());
            assertEquals(0L, loaded.map().passableCount());
            assertTrue(loaded.map().isBarrier(0, 0, 0));
            assertTrue(loaded.map().isBarrier(1023, 1023, 1023));
            assertFalse(loaded.map().isPassable(512, 512, 512));
            assertEquals(0, loaded.metadata().mixedPageCount());
            assertEquals(262_144, loaded.metadata().pageCount());
            assertEquals(encoded.metadata(), loaded.metadata());
            assertEquals(encoded.metadata(), loaded.meta());
            assertHeaderMatchesMetadata(encoded.bytes(), loaded.metadata());
            assertEquals(262_144, countUniform(loaded.map(), BinaryStarMap.ALL_BARRIER));
        }
    }

    @Test
    void allPassableRoundTripRawAndDeflate() throws Exception {
        BinaryStarMap map = new BinaryStarMap();
        map.resetAllPassable();
        for (SaveOptions options : List.of(SaveOptions.rawOnly(), SaveOptions.defaults())) {
            EncodedArchive encoded = SbmV2Writer.encode(map, metadata(), options);
            LoadedSector loaded = SbmV2Reader.read(encoded.bytes(), fingerprint(),
                    LoadOptions.full());

            assertArrayEquals(map.copyPageStates(), loaded.map().copyPageStates());
            for (byte state : loaded.map().copyPageStates()) {
                assertEquals(BinaryStarMap.ALL_PASSABLE, state);
            }
            assertEquals(0L, loaded.map().barrierCount());
            assertEquals(1_073_741_824L, loaded.map().passableCount());
            assertFalse(loaded.map().isBarrier(0, 0, 0));
            assertFalse(loaded.map().isBarrier(1023, 1023, 1023));
            assertEquals(0, loaded.metadata().mixedPageCount());
            assertEquals(encoded.metadata(), loaded.metadata());
            assertEquals(262_144, countUniform(loaded.map(), BinaryStarMap.ALL_PASSABLE));
        }
    }

    @Test
    void mixedMapRoundTripWithRawAndDeflate() throws Exception {
        BinaryStarMap map = mixedMap();
        assertEquals(9, countMixed(map));
        assertTrue(countUniform(map, BinaryStarMap.ALL_PASSABLE) > 0);
        assertTrue(countUniform(map, BinaryStarMap.ALL_BARRIER) > 0);
        assertTrue(map.barrierCount() > 0 && map.passableCount() > 0);

        for (SaveOptions options : List.of(SaveOptions.rawOnly(), SaveOptions.defaults())) {
            EncodedArchive encoded = SbmV2Writer.encode(map, metadata(), options);
            LoadedSector loaded = SbmV2Reader.read(encoded.bytes(), fingerprint(),
                    LoadOptions.full());

            assertMapsEquivalent(map, loaded.map(), true);
            assertEquals(map.barrierCount(), loaded.map().barrierCount());
            assertEquals(map.passableCount(), loaded.map().passableCount());
            assertEquals(countMixed(map), loaded.metadata().mixedPageCount());
            assertEquals(encoded.metadata(), loaded.metadata());
            assertEquals(encoded.metadata().mixedPageCount(), loaded.metadata().mixedPageCount());
            assertEquals(encoded.metadata().requiredFeatures(), 0);
            assertEquals(2, loaded.metadata().formatVersion());
            assertEquals(320, loaded.metadata().headerBytes());
            assertEquals(320, loaded.metadata().pageDirectoryOffset());
            assertEquals(262_144, loaded.metadata().pageCount());
            assertEquals(1_048_576, loaded.metadata().pageDirectoryRawBytes());
            assertEquals(encoded.bytes().length, loaded.metadata().totalFileBytes());
            assertEquals(encoded.metadata().payloadEndOffset() + 16,
                    encoded.metadata().totalFileBytes());
            assertHeaderMatchesMetadata(encoded.bytes(), loaded.metadata());

            // Metadata binding fields survive the round trip exactly.
            ArchiveMetadata m = loaded.metadata();
            assertEquals(0x1234_5678L, m.revision());
            assertEquals(42L, m.generation());
            assertEquals(-7, m.sectorX());
            assertEquals(3, m.sectorY());
            assertEquals(15, m.sectorZ());
            assertArrayEquals(POLICY_HASH, m.policyHash());
            assertArrayEquals(MAPPING_HASH, m.blockStateMappingHash());
            assertEquals(0L, m.worldOriginX());
            assertEquals(-64L, m.worldOriginY());
            assertEquals(512L, m.worldOriginZ());
            assertArrayEquals(WORLD_KEY, m.worldKey());
            assertEquals(WRITER_SESSION_ID, m.writerSessionId());
            assertArrayEquals(DURABLE_TOKEN, m.worldDurableToken());
            assertEquals(DURABLE_SEQUENCE, m.worldDurableSequence());
            assertArrayEquals(BUILD_HASH, m.writerBuildHash());
        }
    }

    @Test
    void mapBuiltFromSetBarrierEditsRoundTrips() throws Exception {
        BinaryStarMap map = editedOpenMap();
        assertTrue(map.passableCount() > 0);
        assertTrue(map.barrierCount() > 0);
        assertTrue(countMixed(map) > 0);
        assertEquals(0, countUniform(map, BinaryStarMap.ALL_BARRIER),
                "resetAllPassable map should have no ALL_BARRIER pages before canonicalization");
        for (SaveOptions options : List.of(SaveOptions.rawOnly(), SaveOptions.defaults())) {
            EncodedArchive encoded = SbmV2Writer.encode(map, metadata(), options);
            LoadedSector loaded = SbmV2Reader.read(encoded.bytes(), fingerprint(),
                    LoadOptions.full());
            assertMapsEquivalent(map, loaded.map(), false);
            assertEquals(encoded.metadata(), loaded.metadata());
            assertEquals(countMixed(map), loaded.metadata().mixedPageCount());
        }
    }

    @Test
    void nonCanonicalMixedPagesAreCanonicalizedByWriter() throws Exception {
        // Live edits now return pages to canonical ALL_* state when the last differing cell is
        // restored; the writer still must canonicalize non-canonical MIXED pages coming from
        // arbitrary installPages input (legacy/imported maps).
        byte[] initialStates = new byte[BinaryStarMap.PAGE_COUNT];
        initialStates[pageId(2, 0, 0)] = BinaryStarMap.ALL_PASSABLE;
        initialStates[pageId(3, 0, 0)] = BinaryStarMap.ALL_PASSABLE;
        BinaryStarMap map = new BinaryStarMap();
        map.installPages(initialStates, new long[BinaryStarMap.PAGE_COUNT][]);

        map.setBarrier(0, 0, 0, false);              // page 0: MIXED popcount 1
        map.setBarrier(0, 0, 0, true);               // page 0: MIXED popcount 0 (non-canonical)
        map.setBarrier(16 + 1, 0, 0, false);         // page 1: MIXED popcount 1 (canonical)
        map.setBarrier(32 + 2, 0, 0, true);          // page 2: MIXED popcount 4095
        map.setBarrier(32 + 2, 0, 0, false);         // page 2: MIXED popcount 4096 (non-canonical)
        map.setBarrier(48 + 3, 0, 0, true);          // page 3: MIXED popcount 4095 (canonical)

        int page0 = pageId(0, 0, 0);
        int page1 = pageId(1, 0, 0);
        int page2 = pageId(2, 0, 0);
        int page3 = pageId(3, 0, 0);
        assertEquals(BinaryStarMap.ALL_BARRIER, map.pageStateAt(page0),
                "live map returns to canonical ALL_BARRIER when its last passable bit is cleared");
        assertEquals(BinaryStarMap.ALL_PASSABLE, map.pageStateAt(page2),
                "live map returns to canonical ALL_PASSABLE when its last barrier bit is filled");
        assertEquals(BinaryStarMap.MIXED, map.pageStateAt(page1));
        assertEquals(BinaryStarMap.MIXED, map.pageStateAt(page3));

        // Build an input map that deliberately still carries non-canonical MIXED pages.
        byte[] canonicalStates = map.copyPageStates();
        long[][] canonicalWords = new long[BinaryStarMap.PAGE_COUNT][];
        canonicalWords[page1] = map.mixedWordsReadOnly(page1).clone();
        canonicalWords[page3] = map.mixedWordsReadOnly(page3).clone();
        BinaryStarMap expected = new BinaryStarMap();
        expected.installPages(canonicalStates, canonicalWords);
        byte[] nonCanonicalStates = canonicalStates.clone();
        nonCanonicalStates[page0] = BinaryStarMap.MIXED;
        nonCanonicalStates[page2] = BinaryStarMap.MIXED;
        long[][] nonCanonicalWords = new long[BinaryStarMap.PAGE_COUNT][];
        nonCanonicalWords[page0] = new long[64];
        nonCanonicalWords[page2] = new long[64];
        java.util.Arrays.fill(nonCanonicalWords[page2], -1L);
        nonCanonicalWords[page1] = canonicalWords[page1];
        nonCanonicalWords[page3] = canonicalWords[page3];
        BinaryStarMap nonCanonicalInput = new BinaryStarMap();
        nonCanonicalInput.installPages(nonCanonicalStates, nonCanonicalWords);
        assertEquals(map.barrierCount(), expected.barrierCount());
        assertEquals(map.passableCount(), expected.passableCount());
        assertEquals(expected.barrierCount(), nonCanonicalInput.barrierCount());

        byte[] rawArchive = SbmV2Writer.writeToBytes(nonCanonicalInput, metadata(), SaveOptions.rawOnly());
        assertEquals(0, le32(rawArchive, rawDirectoryStart(rawArchive) + page0 * 4),
                "canonicalized ALL_BARRIER page must have directory entry 0");
        assertEquals(1, le32(rawArchive, rawDirectoryStart(rawArchive) + page2 * 4),
                "canonicalized ALL_PASSABLE page must have directory entry 1");
        assertEquals(BinaryStarMap.MIXED,
                le32(rawArchive, rawDirectoryStart(rawArchive) + page1 * 4) & 3);
        assertEquals(BinaryStarMap.MIXED,
                le32(rawArchive, rawDirectoryStart(rawArchive) + page3 * 4) & 3);

        LoadedSector loaded = SbmV2Reader.read(rawArchive, fingerprint(), LoadOptions.full());
        assertMapsEquivalent(expected, loaded.map(), false);
        assertArrayEquals(canonicalStates, loaded.map().copyPageStates());
        assertEquals(BinaryStarMap.ALL_BARRIER, loaded.map().pageStateAt(page0));
        assertEquals(BinaryStarMap.ALL_PASSABLE, loaded.map().pageStateAt(page2));
        assertEquals(2, loaded.metadata().mixedPageCount());
        assertEquals(2, countMixed(loaded.map()));
        assertNull(loaded.map().mixedWordsReadOnly(page0));
        assertNull(loaded.map().mixedWordsReadOnly(page2));
        assertNull(loaded.map().mixedWordsReadOnly(pageId(10, 10, 10)));
    }

    @Test
    void headerAndFramesVerificationModeReturnsSameResult() throws Exception {
        BinaryStarMap map = mixedMap();
        byte[] archive = SbmV2Writer.writeToBytes(map, metadata(), SaveOptions.rawOnly());
        LoadedSector full = SbmV2Reader.read(archive, fingerprint(), LoadOptions.full());
        LoadedSector framesOnly = SbmV2Reader.read(archive, fingerprint(),
                LoadOptions.headerAndFrames());
        LoadedSector noSummaryCheck = SbmV2Reader.read(archive, fingerprint(),
                LoadOptions.builder().verifySummaries(false).build());
        LoadedSector docStyle = SbmV2Reader.read(archive, fingerprint(),
                new LoadOptions(false, true));
        for (LoadedSector other : List.of(framesOnly, noSummaryCheck, docStyle)) {
            assertMapsEquivalent(full.map(), other.map(), false);
            assertEquals(full.metadata(), other.metadata());
        }
    }

    @Test
    void metadataBuilderAndPolicyFingerprintAreDefensivelyCopied() {
        byte[] policy = POLICY_HASH.clone();
        byte[] mapping = MAPPING_HASH.clone();
        PolicyFingerprint fp = new PolicyFingerprint(policy, mapping);
        policy[0] ^= 0x7F;
        mapping[0] ^= 0x7F;
        assertArrayEquals(POLICY_HASH, fp.policyHash());
        assertArrayEquals(MAPPING_HASH, fp.blockStateMappingHash());
        byte[] returned = fp.policyHash();
        returned[1] ^= 0x7F;
        assertArrayEquals(POLICY_HASH, fp.policyHash());
        assertEquals(fp, new PolicyFingerprint(POLICY_HASH, MAPPING_HASH));
        byte[] differentMapping = MAPPING_HASH.clone();
        differentMapping[0] ^= 0x01;
        assertNotEquals(fp, new PolicyFingerprint(POLICY_HASH, differentMapping));
        assertEquals(fp, PolicyFingerprint.fromHex(hex(POLICY_HASH), hex(MAPPING_HASH)));

        ArchiveMetadata meta = metadata();
        byte[] key = meta.worldKey();
        key[0] ^= 0x7F;
        assertArrayEquals(WORLD_KEY, meta.worldKey());
        ArchiveMetadata copy = meta.toBuilder().revision(99).build();
        assertEquals(99, copy.revision());
        assertEquals(meta.generation(), copy.generation());
        assertNotEquals(meta, copy);
        assertNotNull(meta.toString());
        assertNotNull(fp.toString());
    }

    private static int countUniform(BinaryStarMap map, byte state) {
        int count = 0;
        for (byte s : map.copyPageStates()) {
            if (s == state) {
                count++;
            }
        }
        return count;
    }

    private static String hex(byte[] bytes) {
        return java.util.HexFormat.of().formatHex(bytes);
    }
}
