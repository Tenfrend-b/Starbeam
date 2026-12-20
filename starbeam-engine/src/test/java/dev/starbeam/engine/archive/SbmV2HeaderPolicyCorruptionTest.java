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
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** Header, footer, truncation, payload-digest and policy-binding corruption tests. */
class SbmV2HeaderPolicyCorruptionTest {

    private static LoadedSector read(byte[] archive, LoadOptions options) throws IOException {
        return SbmV2Reader.read(archive, fingerprint(), options);
    }

    private static byte[] mutateHeader(byte[] valid, Consumer<byte[]> mutation) {
        byte[] bad = valid.clone();
        mutation.accept(bad);
        fixHeaderCrc(bad);
        return bad;
    }

    @Test
    void truncationAtRepresentativeLengthsIsRejected() throws Exception {
        byte[] valid = rawArchive(mixedMap());
        int payloadEnd = (int) le64(valid, 208);
        int dirEnd = rawDirectoryStart(valid) + 1_048_576;
        int[] lengths = {
                0, 1, 7, 8, 9, 12, 319, 320, 321, 335, 336, 337, 500,
                rawDirectoryStart(valid) + 100, dirEnd - 1, dirEnd,
                payloadEnd - 1, payloadEnd, payloadEnd + 1, valid.length - 1
        };
        for (int length : lengths) {
            byte[] truncated = Arrays.copyOf(valid, length);
            ArchiveCorruptedException ex = assertThrows(ArchiveCorruptedException.class,
                    () -> read(truncated, LoadOptions.full()),
                    "truncation to " + length + " bytes must be rejected as corrupt");
            assertTrue(ex.getMessage() != null && !ex.getMessage().isEmpty());
        }
    }

    @Test
    void everyTruncationLengthOfSmallDeflateArchiveIsRejected() throws Exception {
        byte[] valid = defaultArchive(new BinaryStarMap());
        assertTrue(valid.length < 20_000, "small archive should compress the zero directory well, got "
                + valid.length);
        // Sanity: full archive is valid.
        assertEquals(1_073_741_824L, read(valid, LoadOptions.full()).map().barrierCount());
        for (int length = 0; length < valid.length; length++) {
            byte[] truncated = Arrays.copyOf(valid, length);
            assertThrows(ArchiveCorruptedException.class,
                    () -> read(truncated, LoadOptions.full()),
                    "truncation to " + length + " of " + valid.length + " bytes must fail closed");
        }
    }

    @Test
    void everyHeaderBitFlipIsDetectedByHeaderCrc() throws Exception {
        byte[] valid = defaultArchive(new BinaryStarMap());
        for (int offset = 0; offset < 320; offset++) {
            for (int bit = 0; bit < 8; bit++) {
                byte[] bad = valid.clone();
                flipBit(bad, offset, 1 << bit);
                int at = offset;
                int mask = 1 << bit;
                assertThrows(ArchiveCorruptedException.class,
                        () -> read(bad, LoadOptions.full()),
                        "header byte " + at + " bit mask 0x" + Integer.toHexString(mask)
                                + " flip must fail header CRC validation");
            }
        }
    }

    @Test
    void headerSemanticMutationsWithValidCrcAreRejectedWithTypedErrors() throws Exception {
        byte[] valid = defaultArchive(new BinaryStarMap());

        // Wrong magic (not the legacy v1 magic): corruption.
        assertThrows(ArchiveCorruptedException.class,
                () -> read(mutateHeader(valid, a -> a[0] ^= 0x01), LoadOptions.full()));
        assertThrows(ArchiveCorruptedException.class,
                () -> read(mutateHeader(valid, a -> System.arraycopy(
                        SbmV2Format.legacyV1Magic(), 0, a, 0, 8)), LoadOptions.full()),
                "SBM1 magic with v2 version bytes is corruption, not a real v1 archive");

        // Real-looking legacy v1 magic + formatVersion 1: explicit unsupported-version rejection
        // before CRC/v2 parsing.
        byte[] legacyMagic = valid.clone();
        System.arraycopy(SbmV2Format.legacyV1Magic(), 0, legacyMagic, 0, 8);
        putLe16(legacyMagic, 8, 1);
        UnsupportedFormatVersionException v1 = assertThrows(UnsupportedFormatVersionException.class,
                () -> read(legacyMagic, LoadOptions.full()));
        assertTrue(v1.getMessage().contains("v1"));
        assertTrue(v1 instanceof VersionMismatchException);

        // SBM2 magic but formatVersion 1/3/0/0xFFFF with a valid header CRC: unsupported version.
        for (int version : new int[]{1, 3, 0, 0xFFFF}) {
            byte[] bad = mutateHeader(valid, a -> putLe16(a, 8, version));
            assertThrows(UnsupportedFormatVersionException.class,
                    () -> read(bad, LoadOptions.full()), "formatVersion " + version);
        }

        // Header size.
        assertThrows(ArchiveCorruptedException.class,
                () -> read(mutateHeader(valid, a -> putLe16(a, 10, 512)), LoadOptions.full()));

        // headerFlags: bit0 required; unknown bits rejected as unsupported feature.
        assertThrows(ArchiveFormatException.class,
                () -> read(mutateHeader(valid, a -> putLe32(a, 12, 0)), LoadOptions.full()));
        assertThrows(UnsupportedFeatureException.class,
                () -> read(mutateHeader(valid, a -> putLe32(a, 12, 0x2)), LoadOptions.full()));
        assertThrows(UnsupportedFeatureException.class,
                () -> read(mutateHeader(valid, a -> putLe32(a, 12, 0x8000_0001L)), LoadOptions.full()));

        // Unsupported geometry/log2 values use UnsupportedFeatureException per spec.
        for (int offset : new int[]{32, 36, 40}) {
            int fieldOffset = offset;
            assertThrows(UnsupportedFeatureException.class,
                    () -> read(mutateHeader(valid, a -> putLe32(a, fieldOffset, 2048)),
                            LoadOptions.full()), "dimension at " + fieldOffset);
        }
        assertThrows(UnsupportedFeatureException.class,
                () -> read(mutateHeader(valid, a -> a[44] = 5), LoadOptions.full()));
        assertThrows(UnsupportedFeatureException.class,
                () -> read(mutateHeader(valid, a -> a[45] = 5), LoadOptions.full()));

        // Fixed header counts.
        assertThrows(ArchiveCorruptedException.class,
                () -> read(mutateHeader(valid, a -> putLe32(a, 216, 1_048_577L)),
                        LoadOptions.full()));
        assertThrows(ArchiveCorruptedException.class,
                () -> read(mutateHeader(valid, a -> putLe32(a, 220, 262_143L)),
                        LoadOptions.full()));
        assertThrows(ArchiveCorruptedException.class,
                () -> read(mutateHeader(valid, a -> putLe32(a, 224, 1)),
                        LoadOptions.full()), "all-barrier directory cannot claim one MIXED page");

        // Unknown requiredFeatures bits vs a known optional codec without a provider.
        assertThrows(UnsupportedFeatureException.class,
                () -> read(mutateHeader(valid, a -> putLe32(a, 228, 4)), LoadOptions.full()));
        assertThrows(UnsupportedFeatureException.class,
                () -> read(mutateHeader(valid, a -> putLe32(a, 228, 0x8000_0000L)),
                        LoadOptions.full()));
        assertThrows(UnsupportedCodecException.class,
                () -> read(mutateHeader(valid, a -> putLe32(a, 228, 1)),
                        LoadOptions.full()), "ZSTD required but no plugin registered");
        assertThrows(UnsupportedCodecException.class,
                () -> read(mutateHeader(valid, a -> putLe32(a, 228, 2)),
                        LoadOptions.full()), "LZ4 required but no plugin registered");
    }

    @Test
    void headerReservedFieldsAreWrittenZeroAndIgnoredOnRead() throws Exception {
        BinaryStarMap map = new BinaryStarMap();
        byte[] valid = defaultArchive(map);
        LoadedSector base = read(valid, LoadOptions.full());
        byte[] withReserved = valid.clone();
        withReserved[46] = 0x5A;
        withReserved[47] = (byte) 0xA5;
        putLe32(withReserved, 232, 0x1234_5678L);
        putLe32(withReserved, 236, 0x9ABC_DEF0L);
        Arrays.fill(withReserved, 304, 320, (byte) 0x5A);
        fixHeaderCrc(withReserved);

        LoadedSector reserved = read(withReserved, LoadOptions.full());
        // Reserved bytes changed, so the stored header CRC (reported for diagnostics) differs;
        // every semantic metadata field is unchanged.
        assertNotEquals(base.metadata().headerCrc32c(), reserved.metadata().headerCrc32c());
        assertEquals(base.metadata().toBuilder()
                        .headerCrc32c(reserved.metadata().headerCrc32c()).build(),
                reserved.metadata());
        assertArrayEquals(base.map().copyPageStates(), reserved.map().copyPageStates());
        assertEquals(0L, reserved.map().passableCount());
        // A freshly written header still has these reserved ranges zero.
        for (int i = 46; i < 48; i++) {
            assertEquals(0, valid[i]);
        }
        for (int i = 232; i < 240; i++) {
            assertEquals(0, valid[i]);
        }
        for (int i = 304; i < 320; i++) {
            assertEquals(0, valid[i]);
        }
    }

    @Test
    void footerLengthAndOffsetMutationsAreRejected() throws Exception {
        byte[] valid = defaultArchive(new BinaryStarMap());
        int payloadEnd = (int) le64(valid, 208);
        int payloadEndField = 208;
        int directoryOffsetField = 200;

        byte[] badMagic = valid.clone();
        badMagic[payloadEnd] ^= 0x01;
        assertThrows(ArchiveCorruptedException.class,
                () -> read(badMagic, LoadOptions.full()));

        byte[] badTotal = valid.clone();
        putLe64(badTotal, payloadEnd + 8, valid.length + 1L);
        assertThrows(ArchiveCorruptedException.class,
                () -> read(badTotal, LoadOptions.full()));

        byte[] trailing = concat(valid, new byte[]{0x00});
        assertThrows(ArchiveCorruptedException.class,
                () -> read(trailing, LoadOptions.full()));
        byte[] trailingMany = concat(valid, new byte[100]);
        assertThrows(ArchiveCorruptedException.class,
                () -> read(trailingMany, LoadOptions.full()));

        for (long badPayloadEnd : new long[]{payloadEnd + 1L, payloadEnd - 1L,
                0L, -1L, 0x8000_0000_0000_0000L}) {
            byte[] bad = mutateHeader(valid, a -> putLe64(a, payloadEndField, badPayloadEnd));
            assertThrows(ArchiveCorruptedException.class,
                    () -> read(bad, LoadOptions.full()),
                    "payloadEndOffset " + Long.toUnsignedString(badPayloadEnd));
        }

        long[] badDirectoryOffsets = {
                0L, 300L, 319L, payloadEnd, payloadEnd - 8L, payloadEnd + 100L,
                valid.length + 10L, 0x8000_0000_0000_0000L
        };
        for (long badDirectoryOffset : badDirectoryOffsets) {
            byte[] bad = mutateHeader(valid,
                    a -> putLe64(a, directoryOffsetField, badDirectoryOffset));
            assertThrows(ArchiveCorruptedException.class,
                    () -> read(bad, LoadOptions.full()),
                    "pageDirectoryOffset " + Long.toUnsignedString(badDirectoryOffset));
        }
    }

    @Test
    void policyAndMappingMismatchThrowPolicyMismatchException() throws Exception {
        byte[] valid = rawArchive(mixedSinglePassableMap());
        // Correct binding loads.
        LoadedSector ok = read(valid, LoadOptions.full());
        assertEquals(1, ok.metadata().mixedPageCount());
        assertArrayEquals(POLICY_HASH, ok.metadata().policyHash());
        assertArrayEquals(MAPPING_HASH, ok.metadata().blockStateMappingHash());

        byte[] otherPolicy = sha256("some-other-policy");
        byte[] otherMapping = sha256("some-other-mapping");

        PolicyMismatchException policyOnly = assertThrows(PolicyMismatchException.class,
                () -> SbmV2Reader.read(valid, new PolicyFingerprint(otherPolicy, MAPPING_HASH),
                        LoadOptions.full()));
        assertTrue(policyOnly.policyHashDiffers());
        assertFalse(policyOnly.blockStateMappingHashDiffers());
        assertTrue(policyOnly.getMessage().contains("policyHash"));
        assertArrayEquals(otherPolicy, policyOnly.expectedPolicyHash());
        assertArrayEquals(MAPPING_HASH, policyOnly.expectedBlockStateMappingHash());
        assertArrayEquals(POLICY_HASH, policyOnly.actualPolicyHash());
        assertArrayEquals(MAPPING_HASH, policyOnly.actualBlockStateMappingHash());
        // Returned arrays are defensive copies.
        byte[] returned = policyOnly.actualPolicyHash();
        returned[0] ^= 0x7F;
        assertArrayEquals(POLICY_HASH, policyOnly.actualPolicyHash());
        assertTrue(policyOnly instanceof ArchiveFormatException);

        PolicyMismatchException mappingOnly = assertThrows(PolicyMismatchException.class,
                () -> SbmV2Reader.read(valid, new PolicyFingerprint(POLICY_HASH, otherMapping),
                        LoadOptions.full()));
        assertFalse(mappingOnly.policyHashDiffers());
        assertTrue(mappingOnly.blockStateMappingHashDiffers());
        assertTrue(mappingOnly.getMessage().contains("blockStateMappingHash"));
        assertArrayEquals(MAPPING_HASH, mappingOnly.actualBlockStateMappingHash());

        PolicyMismatchException both = assertThrows(PolicyMismatchException.class,
                () -> SbmV2Reader.read(valid, new PolicyFingerprint(otherPolicy, otherMapping),
                        LoadOptions.full()));
        assertTrue(both.policyHashDiffers());
        assertTrue(both.blockStateMappingHashDiffers());
        assertTrue(both.getMessage().contains("policyHash"));
        assertTrue(both.getMessage().contains("blockStateMappingHash"));

        // A wrong binding is also rejected in HEADER_AND_FRAMES mode (policy always mandatory).
        assertThrows(PolicyMismatchException.class,
                () -> SbmV2Reader.read(valid, new PolicyFingerprint(otherPolicy, MAPPING_HASH),
                        LoadOptions.headerAndFrames()));
    }

    @Test
    void payloadDigestIsMandatoryInFullModeButSkippedInHeaderAndFramesMode() throws Exception {
        BinaryStarMap map = mixedSinglePassableMap();
        byte[] valid = defaultArchive(map);
        LoadedSector expected = read(valid, LoadOptions.full());

        // Tamper only the header's declared payload digest (valid header CRC): FULL catches it;
        // HEADER_AND_FRAMES trusts the frames CRCs/footer and succeeds, reporting the declared digest.
        byte[] badDeclaredDigest = valid.clone();
        badDeclaredDigest[240] ^= 0x01;
        fixHeaderCrc(badDeclaredDigest);
        assertThrows(ArchiveCorruptedException.class,
                () -> read(badDeclaredDigest, LoadOptions.full()));
        LoadedSector trusted = read(badDeclaredDigest, LoadOptions.headerAndFrames());
        assertMapsEquivalent(map, trusted.map(), false);
        assertArrayEquals(Arrays.copyOfRange(badDeclaredDigest, 240, 272),
                trusted.metadata().payloadSha256());
        assertNotEquals(expected.metadata().payloadSha256(), trusted.metadata().payloadSha256());

        // Flip one payload byte that is covered by a frame CRC (the directory rawCrc field):
        // FULL catches via aggregate SHA, HEADER_AND_FRAMES still catches via frame CRC.
        byte[] badPayload = valid.clone();
        int dirOffset = (int) le64(valid, 200);
        badPayload[dirOffset + 12] ^= 0x01;
        assertThrows(ArchiveCorruptedException.class,
                () -> read(badPayload, LoadOptions.full()));
        assertThrows(ArchiveCorruptedException.class,
                () -> read(badPayload, LoadOptions.headerAndFrames()));

        // Even if the aggregate digest is recomputed to match the tampered payload, frame
        // CRC/decompression validation still rejects it in both modes.
        byte[] reconDigest = badPayload.clone();
        fixPayloadDigestAndHeaderCrc(reconDigest);
        assertThrows(ArchiveCorruptedException.class,
                () -> read(reconDigest, LoadOptions.full()));
        assertThrows(ArchiveCorruptedException.class,
                () -> read(reconDigest, LoadOptions.headerAndFrames()));
    }

    @Test
    void sampledPayloadBitFlipsAreDetectedInFullMode() throws Exception {
        BinaryStarMap map = mixedSinglePassableMap();
        byte[] valid = rawArchive(map);
        int dirOffset = (int) le64(valid, 200);
        int dirRawLen = le32(valid, dirOffset + 8);
        assertEquals(1_048_576, dirRawLen);
        int pageOffset = le32(valid, rawDirectoryStart(valid)) >>> 2;
        int payloadEnd = (int) le64(valid, 208);
        int[] offsets = {
                dirOffset, dirOffset + 1, dirOffset + 4, dirOffset + 8, dirOffset + 12,
                dirOffset + 16, dirOffset + 16 + dirRawLen / 2, dirOffset + 16 + dirRawLen - 1,
                pageOffset, pageOffset + 1, pageOffset + 4, pageOffset + 8, pageOffset + 12,
                pageOffset + 16, pageOffset + 16 + 250, payloadEnd - 1
        };
        for (int offset : offsets) {
            assertTrue(offset >= dirOffset && offset < payloadEnd);
            byte[] bad = valid.clone();
            flipBit(bad, offset, 0x01);
            int at = offset;
            assertThrows(ArchiveCorruptedException.class,
                    () -> read(bad, LoadOptions.full()),
                    "one-bit payload flip at " + at + " must fail FULL verification");
        }
    }

    @Test
    void configuredFileSizeLimitRejectsOversizedInputBeforeParsing() throws Exception {
        byte[] valid = defaultArchive(new BinaryStarMap());
        LoadOptions tooSmall = LoadOptions.builder().maxFileBytes(valid.length - 1L).build();
        assertThrows(ArchiveFormatException.class,
                () -> read(valid, tooSmall));
        LoadedSector exact = read(valid,
                LoadOptions.builder().maxFileBytes(valid.length).build());
        assertEquals(0L, exact.map().passableCount());
        assertThrows(IllegalArgumentException.class,
                () -> LoadOptions.builder().maxFileBytes(0).build());
        assertThrows(IllegalArgumentException.class,
                () -> new LoadOptions(LoadOptions.Verification.FULL, true, -1));
    }

    @Test
    void failedLoadDoesNotDisturbPreviouslyLoadedMapOrReturnPartialState() throws Exception {
        BinaryStarMap source = mixedMap();
        byte[] valid = defaultArchive(source);
        LoadedSector first = SbmV2Reader.read(valid, fingerprint(), LoadOptions.full());
        long firstBarrierCount = first.map().barrierCount();
        long firstPassableCount = first.map().passableCount();
        byte[] firstStates = first.map().copyPageStates();

        // Corrupt payload (directory stored byte) and try to load; must throw.
        byte[] corrupt = valid.clone();
        int dirOffset = (int) le64(valid, 200);
        corrupt[dirOffset + 16] ^= 0x01;
        assertThrows(ArchiveCorruptedException.class,
                () -> SbmV2Reader.read(corrupt, fingerprint(), LoadOptions.full()));

        // The previously returned snapshot is untouched and still semantically equal to source.
        assertArrayEquals(firstStates, first.map().copyPageStates());
        assertEquals(firstBarrierCount, first.map().barrierCount());
        assertEquals(firstPassableCount, first.map().passableCount());
        assertMapsEquivalent(source, first.map(), false);

        // A fresh valid load after the failure works and matches.
        LoadedSector second = SbmV2Reader.read(valid, fingerprint(), LoadOptions.full());
        assertMapsEquivalent(first.map(), second.map(), false);
        assertEquals(first.metadata(), second.metadata());
    }
}
