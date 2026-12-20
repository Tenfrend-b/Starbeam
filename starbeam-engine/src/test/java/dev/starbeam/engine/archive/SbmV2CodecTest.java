package dev.starbeam.engine.archive;

import dev.starbeam.engine.BinaryStarMap;
import org.junit.jupiter.api.Test;

import java.util.List;

import static dev.starbeam.engine.archive.ArchiveTestSupport.*;
import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** RAW/DEFLATE codec selection, fallback-to-RAW, requiredFeatures and registry behavior. */
class SbmV2CodecTest {

    private static BinaryStarMap randomAndSparseMap() {
        int randomPage = pageId(0, 0, 0);
        int sparsePage = pageId(1, 0, 0);
        byte[] states = new byte[BinaryStarMap.PAGE_COUNT];
        long[][] mixed = new long[BinaryStarMap.PAGE_COUNT][];
        states[randomPage] = BinaryStarMap.MIXED;
        mixed[randomPage] = randomWords(0xDEADBEEFCAFEBABEL);
        states[sparsePage] = BinaryStarMap.MIXED;
        mixed[sparsePage] = singlePassablePage(3, 4, 5);
        BinaryStarMap map = new BinaryStarMap();
        map.installPages(states, mixed);
        return map;
    }

    @Test
    void deflateDirectoryAndSparsePageWithRawFallbackForIncompressiblePage() throws Exception {
        BinaryStarMap map = randomAndSparseMap();
        int pRandom = pageId(0, 0, 0);
        int pSparse = pageId(1, 0, 0);
        int randomPop = popcount(map.mixedWordsReadOnly(pRandom));
        assertTrue(randomPop > 1000 && randomPop < 3096, "random page popcount=" + randomPop);

        EncodedArchive encoded = SbmV2Writer.encode(map, metadata(), SaveOptions.deflate());
        byte[] archive = encoded.bytes();
        int payloadEnd = (int) le64(archive, 208);
        FrameIO.DecodedFrame directory = FrameIO.readFrame(new ArrayByteSource(archive),
                CodecRegistry.builtins(), 320, payloadEnd, SbmV2Format.PAGE_DIRECTORY_RAW_BYTES,
                SbmV2Format.PAGE_DIRECTORY_MAX_STORED_BYTES, 0, "test directory");
        assertEquals(SbmV2Format.CODEC_DEFLATE, directory.codecId(),
                "zero-heavy directory should compress with DEFLATE");
        byte[] rawDirectory = directory.raw();
        int randomFrame = le32(rawDirectory, pRandom * 4) >>> 2;
        int sparseFrame = le32(rawDirectory, pSparse * 4) >>> 2;
        assertEquals(SbmV2Format.CODEC_RAW, archive[randomFrame] & 0xFF,
                "incompressible random bitmap must fall back to RAW (compressed is not smaller)");
        assertEquals(512, le32(archive, randomFrame + 4));
        assertEquals(512, le32(archive, randomFrame + 8));
        assertEquals(SbmV2Format.CODEC_DEFLATE, archive[sparseFrame] & 0xFF,
                "sparse single-PASSABLE bitmap should use DEFLATE");
        int sparseStored = le32(archive, sparseFrame + 8);
        assertTrue(sparseStored < 512, "sparse page should be smaller than RAW, got " + sparseStored);
        assertTrue(sparseFrame > randomFrame, "frames follow pageId order");
        assertEquals(0, encoded.metadata().requiredFeatures(),
                "core RAW/DEFLATE never set optional feature bits");
        assertEquals(0, le32(archive, 228));

        byte[] raw = SbmV2Writer.writeToBytes(map, metadata(), SaveOptions.rawOnly());
        assertTrue(archive.length < raw.length, "DEFLATE archive should be smaller than RAW archive");
        assertTrue(raw.length - archive.length > 1000,
                "directory compression should save well over 1 KiB on this mostly-barrier map");

        LoadedSector loaded = SbmV2Reader.read(archive, fingerprint(), LoadOptions.full());
        assertMapsEquivalent(map, loaded.map(), false);
        assertEquals(encoded.metadata(), loaded.metadata());
        assertEquals(0, loaded.metadata().requiredFeatures());
        assertEquals(randomPop, popcount(loaded.map().mixedWordsReadOnly(pRandom)));
        assertEquals(1, popcount(loaded.map().mixedWordsReadOnly(pSparse)));
    }

    @Test
    void rawOnlyWritesRawDirectoryAndRawPagesWithNoFeatureBits() throws Exception {
        BinaryStarMap map = randomAndSparseMap();
        byte[] archive = SbmV2Writer.writeToBytes(map, metadata(), SaveOptions.rawOnly());
        assertEquals(SbmV2Format.CODEC_RAW, archive[320] & 0xFF);
        assertEquals(1_048_576, le32(archive, 328));
        int pRandom = pageId(0, 0, 0);
        int pSparse = pageId(1, 0, 0);
        int randomFrame = le32(archive, 336 + pRandom * 4) >>> 2;
        int sparseFrame = le32(archive, 336 + pSparse * 4) >>> 2;
        assertEquals(SbmV2Format.CODEC_RAW, archive[randomFrame] & 0xFF);
        assertEquals(SbmV2Format.CODEC_RAW, archive[sparseFrame] & 0xFF);
        assertEquals(512, le32(archive, randomFrame + 8));
        assertEquals(512, le32(archive, sparseFrame + 8));
        assertEquals(0, le32(archive, 228));
        LoadedSector loaded = SbmV2Reader.read(archive, fingerprint(), LoadOptions.full());
        assertMapsEquivalent(map, loaded.map(), false);
        assertEquals(0, loaded.metadata().requiredFeatures());
    }

    @Test
    void compressionLevelsProduceValidEquivalentArchives() throws Exception {
        BinaryStarMap map = mixedMap();
        byte[] first = null;
        for (int level : new int[]{-1, 0, 1, 6, 9}) {
            SaveOptions options = SaveOptions.builder().compressionLevel(level).build();
            EncodedArchive encoded = SbmV2Writer.encode(map, metadata(), options);
            LoadedSector loaded = SbmV2Reader.read(encoded.bytes(), fingerprint(), LoadOptions.full());
            assertMapsEquivalent(map, loaded.map(), false);
            assertEquals(encoded.metadata(), loaded.metadata());
            assertEquals(0, encoded.metadata().requiredFeatures());
            if (first == null) {
                first = encoded.bytes();
            }
        }
        assertTrue(first != null && first.length > 0);
    }

    @Test
    void codecRegistryBuiltinsAndOptionValidation() throws Exception {
        CodecRegistry builtins = CodecRegistry.builtins();
        assertTrue(builtins.supports(SbmV2Format.CODEC_RAW));
        assertTrue(builtins.supports(SbmV2Format.CODEC_DEFLATE));
        assertFalse(builtins.supports(SbmV2Format.CODEC_ZSTD));
        assertFalse(builtins.supports(SbmV2Format.CODEC_LZ4));
        assertEquals(0, builtins.supportedFeatureBits());
        assertEquals(SbmV2Format.CODEC_RAW, builtins.require(SbmV2Format.CODEC_RAW).id());
        assertEquals(SbmV2Format.CODEC_DEFLATE,
                builtins.require(SbmV2Format.CODEC_DEFLATE).id());
        UnsupportedCodecException missingZstd = assertThrows(UnsupportedCodecException.class,
                () -> builtins.require(SbmV2Format.CODEC_ZSTD));
        assertTrue(missingZstd.getMessage().contains("ZSTD"));
        assertThrows(UnsupportedCodecException.class, () -> builtins.require(SbmV2Format.CODEC_LZ4));
        assertThrows(UnsupportedCodecException.class, () -> builtins.require(7));
        assertThrows(UnsupportedCodecException.class, () -> builtins.require(-1));

        // Defaults always include the core codecs; optional support depends on ServiceLoader.
        CodecRegistry defaults = CodecRegistry.defaults();
        assertTrue(defaults.supports(SbmV2Format.CODEC_RAW));
        assertTrue(defaults.supports(SbmV2Format.CODEC_DEFLATE));
        assertArrayEquals(new byte[]{1, 2, 3}, defaults.require(SbmV2Format.CODEC_DEFLATE).decode(
                DeflateCodec.INSTANCE.encode(new byte[]{1, 2, 3}, 6), 3));

        // Options validation.
        assertThrows(IllegalArgumentException.class,
                () -> SaveOptions.builder().compressionLevel(10).build());
        assertThrows(IllegalArgumentException.class,
                () -> SaveOptions.builder().compressionLevel(-2).build());
        assertThrows(IllegalArgumentException.class,
                () -> SaveOptions.builder().keepPreviousGenerations(2).build());
        assertThrows(IllegalArgumentException.class,
                () -> SaveOptions.builder().keepPreviousGenerations(-1).build());
        SaveOptions emptyPreference = new SaveOptions(List.of(), 6, true, 0);
        assertEquals(List.of(), emptyPreference.codecPreference());
        assertEquals(0, SbmV2Writer.writeToBytes(new BinaryStarMap(), metadata(), emptyPreference)[320] & 0xFF,
                "empty codec preference falls back to RAW");

        // Extra codecs injected via with(...) may only use optional ids 2/3.
        assertThrows(IllegalArgumentException.class,
                () -> builtins.with(new CompressionCodec() {
                    @Override
                    public int id() {
                        return SbmV2Format.CODEC_RAW;
                    }

                    @Override
                    public byte[] encode(byte[] raw, int level) {
                        return raw;
                    }

                    @Override
                    public byte[] decode(byte[] stored, int rawLength) {
                        return stored;
                    }
                }));
    }
}
