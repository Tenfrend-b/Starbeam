package dev.starbeam.engine.archive;

import dev.starbeam.engine.BinaryStarMap;
import org.junit.jupiter.api.Test;

import java.util.List;

import static dev.starbeam.engine.archive.ArchiveTestSupport.*;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Optional codec SPI plumbing and requiredFeatures bits.
 *
 * <p><b>Important:</b> these tests inject test-only id-2/id-3 codecs whose payload is a zlib
 * stream, not real ZSTD/LZ4 frame streams. They verify ServiceLoader-registry/feature-bit/
 * missing-provider/rejection behavior only; the production core bundles no ZSTD/LZ4 provider and
 * this suite makes no claim of real ZSTD/LZ4 interoperability.</p>
 */
class SbmV2OptionalCodecTest {

    private static final class FakeOptionalCodec implements CompressionCodec {
        private final int id;
        private final boolean directoryOnly;

        FakeOptionalCodec(int id, boolean directoryOnly) {
            this.id = id;
            this.directoryOnly = directoryOnly;
        }

        @Override
        public int id() {
            return id;
        }

        @Override
        public byte[] encode(byte[] raw, int level) {
            if (directoryOnly && raw.length != SbmV2Format.PAGE_DIRECTORY_RAW_BYTES) {
                return raw.clone(); // never smaller than RAW for pages -> writer must fall back
            }
            return DeflateCodec.INSTANCE.encode(raw, level);
        }

        @Override
        public byte[] decode(byte[] stored, int rawLength) {
            return DeflateCodec.INSTANCE.decode(stored, rawLength);
        }
    }

    @Test
    void zstdFeatureBitIsSetWhenOnlyZstdFrameIsUsedAndReaderNeedsProvider() throws Exception {
        BinaryStarMap map = new BinaryStarMap();
        FakeOptionalCodec zstd = new FakeOptionalCodec(SbmV2Format.CODEC_ZSTD, false);
        CodecRegistry registry = CodecRegistry.builtins().with(zstd);
        assertEquals(SbmV2Format.FEATURE_ZSTD, registry.supportedFeatureBits());
        SaveOptions options = SaveOptions.builder()
                .codecPreference(List.of(SbmV2Format.CODEC_ZSTD)).build();

        EncodedArchive encoded = SbmV2Writer.encode(map, metadata(), options, registry);
        byte[] archive = encoded.bytes();
        assertEquals(SbmV2Format.FEATURE_ZSTD, le32(archive, 228),
                "requiredFeatures bit0 must be set for a ZSTD directory frame");
        assertEquals(1, encoded.metadata().requiredFeatures());
        assertEquals(SbmV2Format.CODEC_ZSTD, archive[320] & 0xFF,
                "directory frame should use id 2 when it wins over RAW");
        assertTrue(archive.length < 10_000, "injected ZSTD frame should compress");

        LoadedSector loaded = SbmV2Reader.read(archive, fingerprint(), LoadOptions.full(), registry);
        assertEquals(0L, loaded.map().passableCount());
        assertEquals(encoded.metadata(), loaded.metadata());
        assertEquals(1, loaded.metadata().requiredFeatures());

        // Without a provider, requiredFeatures is rejected up-front; never treated as empty.
        UnsupportedCodecException noProvider = assertThrows(UnsupportedCodecException.class,
                () -> SbmV2Reader.read(archive, fingerprint(), LoadOptions.full(),
                        CodecRegistry.builtins()));
        assertTrue(noProvider.getMessage().contains("ZSTD"), noProvider.getMessage());
        assertThrows(UnsupportedCodecException.class,
                () -> SbmV2Reader.read(archive, fingerprint(), LoadOptions.full()));
    }

    @Test
    void lz4FeatureBitIsSetWhenOnlyLz4FrameIsUsedAndReaderNeedsProvider() throws Exception {
        BinaryStarMap map = new BinaryStarMap();
        FakeOptionalCodec lz4 = new FakeOptionalCodec(SbmV2Format.CODEC_LZ4, false);
        CodecRegistry registry = CodecRegistry.builtins().with(lz4);
        assertEquals(SbmV2Format.FEATURE_LZ4, registry.supportedFeatureBits());
        SaveOptions options = SaveOptions.builder()
                .codecPreference(List.of(SbmV2Format.CODEC_LZ4)).build();

        EncodedArchive encoded = SbmV2Writer.encode(map, metadata(), options, registry);
        byte[] archive = encoded.bytes();
        assertEquals(SbmV2Format.FEATURE_LZ4, le32(archive, 228),
                "requiredFeatures bit1 must be set for an LZ4 directory frame");
        assertEquals(2, encoded.metadata().requiredFeatures());
        assertEquals(SbmV2Format.CODEC_LZ4, archive[320] & 0xFF);

        LoadedSector loaded = SbmV2Reader.read(archive, fingerprint(), LoadOptions.full(), registry);
        assertEquals(0L, loaded.map().passableCount());
        assertEquals(encoded.metadata(), loaded.metadata());
        assertEquals(2, loaded.metadata().requiredFeatures());

        UnsupportedCodecException noProvider = assertThrows(UnsupportedCodecException.class,
                () -> SbmV2Reader.read(archive, fingerprint(), LoadOptions.full(),
                        CodecRegistry.builtins()));
        assertTrue(noProvider.getMessage().contains("LZ4"), noProvider.getMessage());
    }

    @Test
    void bothOptionalCodecsSetBothBitsAndRoundTripThroughInjectedRegistry() throws Exception {
        BinaryStarMap map = mixedSinglePassableMap();
        FakeOptionalCodec zstdDir = new FakeOptionalCodec(SbmV2Format.CODEC_ZSTD, true);
        FakeOptionalCodec lz4Page = new FakeOptionalCodec(SbmV2Format.CODEC_LZ4, false);
        CodecRegistry both = CodecRegistry.builtins().with(zstdDir, lz4Page);
        assertEquals(SbmV2Format.FEATURE_ZSTD | SbmV2Format.FEATURE_LZ4,
                both.supportedFeatureBits());
        SaveOptions options = SaveOptions.builder()
                .codecPreference(List.of(SbmV2Format.CODEC_ZSTD, SbmV2Format.CODEC_LZ4)).build();

        EncodedArchive encoded = SbmV2Writer.encode(map, metadata(), options, both);
        byte[] archive = encoded.bytes();
        int requiredFeatures = le32(archive, 228);
        assertEquals(SbmV2Format.FEATURE_ZSTD | SbmV2Format.FEATURE_LZ4, requiredFeatures,
                "directory uses ZSTD and page uses LZ4 -> both feature bits");
        assertEquals(3, encoded.metadata().requiredFeatures());
        assertEquals(SbmV2Format.CODEC_ZSTD, archive[320] & 0xFF,
                "directory picks first preference (ZSTD) on equal stored size");

        int payloadEnd = (int) le64(archive, 208);
        FrameIO.DecodedFrame directory = FrameIO.readFrame(new ArrayByteSource(archive), both, 320,
                payloadEnd, SbmV2Format.PAGE_DIRECTORY_RAW_BYTES,
                SbmV2Format.PAGE_DIRECTORY_MAX_STORED_BYTES, requiredFeatures, "test directory");
        assertEquals(SbmV2Format.CODEC_ZSTD, directory.codecId());
        int pageFrame = le32(directory.raw(), 0) >>> 2;
        assertEquals(SbmV2Format.CODEC_LZ4, archive[pageFrame] & 0xFF,
                "page uses LZ4 because the ZSTD test codec declines pages and falls back to RAW");
        assertEquals(512, le32(archive, pageFrame + 4));
        assertTrue(le32(archive, pageFrame + 8) < 512);

        LoadedSector loaded = SbmV2Reader.read(archive, fingerprint(), LoadOptions.full(), both);
        assertMapsEquivalent(map, loaded.map(), false);
        assertEquals(encoded.metadata(), loaded.metadata());
        assertEquals(3, loaded.metadata().requiredFeatures());

        // Missing either or both providers is rejected before any page is considered.
        assertThrows(UnsupportedCodecException.class,
                () -> SbmV2Reader.read(archive, fingerprint(), LoadOptions.full()));
        assertThrows(UnsupportedCodecException.class,
                () -> SbmV2Reader.read(archive, fingerprint(), LoadOptions.full(),
                        CodecRegistry.builtins()));
        assertThrows(UnsupportedCodecException.class,
                () -> SbmV2Reader.read(archive, fingerprint(), LoadOptions.full(),
                        CodecRegistry.builtins().with(zstdDir)));
        assertThrows(UnsupportedCodecException.class,
                () -> SbmV2Reader.read(archive, fingerprint(), LoadOptions.full(),
                        CodecRegistry.builtins().with(lz4Page)));
    }

    @Test
    void requiredFeaturesMustMatchOptionalCodecsActuallyUsedByFrames() throws Exception {
        // Actual both bits.
        FakeOptionalCodec zstdDir = new FakeOptionalCodec(SbmV2Format.CODEC_ZSTD, true);
        FakeOptionalCodec lz4Page = new FakeOptionalCodec(SbmV2Format.CODEC_LZ4, false);
        CodecRegistry both = CodecRegistry.builtins().with(zstdDir, lz4Page);
        SaveOptions options = SaveOptions.builder()
                .codecPreference(List.of(SbmV2Format.CODEC_ZSTD, SbmV2Format.CODEC_LZ4)).build();
        byte[] archive = SbmV2Writer.writeToBytes(mixedSinglePassableMap(), metadata(), options, both);
        assertEquals(3, le32(archive, 228));

        // Declare fewer required feature bits than frames use (valid header CRC, payload intact).
        for (long declared : new long[]{0L, 1L, 2L}) {
            byte[] underDeclared = archive.clone();
            putLe32(underDeclared, 228, declared);
            fixHeaderCrc(underDeclared);
            assertThrows(ArchiveFormatException.class,
                    () -> SbmV2Reader.read(underDeclared, fingerprint(), LoadOptions.full(), both),
                    "declaring requiredFeatures=" + declared + " while frames use 3 must be rejected");
        }

        // Declare an optional feature that no frame actually uses.
        FakeOptionalCodec zstdOnly = new FakeOptionalCodec(SbmV2Format.CODEC_ZSTD, false);
        CodecRegistry zstdRegistry = CodecRegistry.builtins().with(zstdOnly);
        SaveOptions zstdOptions = SaveOptions.builder()
                .codecPreference(List.of(SbmV2Format.CODEC_ZSTD)).build();
        byte[] zstdOnlyArchive = SbmV2Writer.writeToBytes(new BinaryStarMap(), metadata(),
                zstdOptions, zstdRegistry);
        assertEquals(1, le32(zstdOnlyArchive, 228));
        byte[] overDeclared = zstdOnlyArchive.clone();
        putLe32(overDeclared, 228, 3);
        fixHeaderCrc(overDeclared);
        ArchiveFormatException mismatch = assertThrows(ArchiveFormatException.class,
                () -> SbmV2Reader.read(overDeclared, fingerprint(), LoadOptions.full(),
                        CodecRegistry.builtins().with(zstdOnly, lz4Page)));
        assertTrue(mismatch.getMessage().contains("requiredFeatures"), mismatch.getMessage());
    }

    @Test
    void writerFailsWithTypedErrorWhenConfiguredOptionalProviderIsMissing() throws Exception {
        SaveOptions zstd = SaveOptions.builder()
                .codecPreference(List.of(SbmV2Format.CODEC_ZSTD)).build();
        assertThrows(UnsupportedCodecException.class,
                () -> SbmV2Writer.writeToBytes(mixedSinglePassableMap(), metadata(), zstd,
                        CodecRegistry.builtins()));
        SaveOptions lz4 = SaveOptions.builder()
                .codecPreference(List.of(SbmV2Format.CODEC_LZ4)).build();
        assertThrows(UnsupportedCodecException.class,
                () -> SbmV2Writer.writeToBytes(new BinaryStarMap(), metadata(), lz4,
                        CodecRegistry.builtins()));
    }
}
