package dev.starbeam.engine.archive;

import dev.starbeam.engine.BinaryStarMap;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.NoSuchFileException;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.stream.Collectors;
import java.util.stream.Stream;

import static dev.starbeam.engine.archive.ArchiveTestSupport.*;
import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** Atomic file save, backup retention, cleanup on failure and concurrent-writer serialization. */
class SbmV2AtomicWriteTest {

    @TempDir
    Path dir;

    private static List<String> fileNames(Path directory) throws IOException {
        try (Stream<Path> stream = Files.list(directory)) {
            return stream.map(p -> p.getFileName().toString()).sorted().collect(Collectors.toList());
        }
    }

    private static void assertNoTempFiles(Path directory) throws IOException {
        List<String> leftovers = fileNames(directory).stream()
                .filter(name -> name.endsWith(".tmp"))
                .collect(Collectors.toList());
        assertTrue(leftovers.isEmpty(), "temporary files must be cleaned up, found " + leftovers);
    }

    private static ArchiveMetadata withGen(long generation, long revision) {
        return metadataBuilder().generation(generation).revision(revision).build();
    }

    @Test
    void freshTargetWriteIsCompleteAndLeavesNoTemp() throws Exception {
        Path target = dir.resolve("fresh.sbm");
        BinaryStarMap map = mixedMap();
        ArchiveMetadata meta = metadata();
        SaveOptions options = SaveOptions.defaults();
        byte[] inMemory = SbmV2Writer.writeToBytes(map, meta, options);

        ArchiveWriteResult result = SbmV2Writer.write(target, map, meta, options);
        assertTrue(Files.isRegularFile(target));
        assertEquals(target.toAbsolutePath().normalize(), result.target());
        assertEquals(target.toAbsolutePath().normalize(), result.target());
        assertNull(result.backupPath());
        assertFalse(result.hasBackup());
        assertEquals(inMemory.length, result.bytesWritten());
        assertEquals(inMemory.length, Files.size(target));
        assertArrayEquals(inMemory, Files.readAllBytes(target),
                "path save and in-memory encode must produce identical bytes");
        assertEquals(meta.toBuilder()
                        .formatVersion(2).headerBytes(320).headerFlags(1)
                        .headerCrc32c(result.metadata().headerCrc32c())
                        .pageDirectoryOffset(320).payloadEndOffset(result.metadata().payloadEndOffset())
                        .mixedPageCount(result.metadata().mixedPageCount())
                        .requiredFeatures(result.metadata().requiredFeatures())
                        .payloadSha256(result.metadata().payloadSha256())
                        .totalFileBytes(result.metadata().totalFileBytes())
                        .directoryFrameBytes(result.metadata().directoryFrameBytes())
                        .build(),
                result.metadata());
        assertArrayEquals(inMemory, SbmV2Writer.writeToBytes(map, meta, options));

        LoadedSector loaded = SbmV2Reader.read(target, fingerprint(), LoadOptions.full());
        assertMapsEquivalent(map, loaded.map(), false);
        assertEquals(result.metadata(), loaded.metadata());
        assertEquals(inMemory.length, loaded.metadata().totalFileBytes());

        assertNoTempFiles(dir);
        assertEquals(List.of("fresh.sbm"), fileNames(dir));
    }

    @Test
    void overwriteRetainsPreviousGenerationAsPrevBackup() throws Exception {
        Path target = dir.resolve("domain.sbm");
        Path backup = dir.resolve("domain.sbm.prev");

        BinaryStarMap map1 = mixedSinglePassableMap();
        ArchiveMetadata meta1 = withGen(7, 100);
        byte[] bytes1 = SbmV2Writer.writeToBytes(map1, meta1, SaveOptions.defaults());
        ArchiveWriteResult r1 = SbmV2Writer.write(target, map1, meta1, SaveOptions.defaults());
        assertNull(r1.backupPath());
        assertFalse(Files.exists(backup));
        assertArrayEquals(bytes1, Files.readAllBytes(target));

        BinaryStarMap map2 = editedOpenMap();
        ArchiveMetadata meta2 = withGen(8, 101);
        byte[] bytes2 = SbmV2Writer.writeToBytes(map2, meta2, SaveOptions.defaults());
        ArchiveWriteResult r2 = SbmV2Writer.write(target, map2, meta2, SaveOptions.defaults());
        assertEquals(backup.toAbsolutePath().normalize(), r2.backupPath());
        assertTrue(Files.isRegularFile(backup));
        assertArrayEquals(bytes2, Files.readAllBytes(target), "target must be the new generation");
        assertArrayEquals(bytes1, Files.readAllBytes(backup), ".prev must be the old generation");
        assertNotEquals(r2.metadata(), meta1);
        assertEquals(r2.metadata(), SbmV2Reader.read(target, fingerprint(), LoadOptions.full()).metadata());
        assertEquals(r1.metadata(), SbmV2Reader.read(backup, fingerprint(), LoadOptions.full()).metadata());
        assertMapsEquivalent(map1, SbmV2Reader.read(backup, fingerprint(), LoadOptions.full()).map(), false);
        assertMapsEquivalent(map2, SbmV2Reader.read(target, fingerprint(), LoadOptions.full()).map(), false);
        assertNoTempFiles(dir);
        assertEquals(List.of("domain.sbm", "domain.sbm.prev"), fileNames(dir));

        // Third generation: .prev is replaced by generation 2, generation 1 is no longer retained.
        BinaryStarMap map3 = new BinaryStarMap();
        ArchiveMetadata meta3 = withGen(9, 102);
        byte[] bytes3 = SbmV2Writer.writeToBytes(map3, meta3, SaveOptions.defaults());
        ArchiveWriteResult r3 = SbmV2Writer.write(target, map3, meta3, SaveOptions.defaults());
        assertEquals(backup.toAbsolutePath().normalize(), r3.backupPath());
        assertArrayEquals(bytes3, Files.readAllBytes(target));
        assertArrayEquals(bytes2, Files.readAllBytes(backup));
        assertEquals(r3.metadata(), SbmV2Reader.read(target, fingerprint(), LoadOptions.full()).metadata());
        assertEquals(r2.metadata(), SbmV2Reader.read(backup, fingerprint(), LoadOptions.full()).metadata());
        assertNoTempFiles(dir);
        assertEquals(List.of("domain.sbm", "domain.sbm.prev"), fileNames(dir));
    }

    @Test
    void zeroBackupRetentionOverwritesWithoutCreatingPrev() throws Exception {
        Path target = dir.resolve("nobackup.sbm");
        SaveOptions noBackup = SaveOptions.builder().keepPreviousGenerations(0).build();
        BinaryStarMap map1 = mixedSinglePassableMap();
        BinaryStarMap map2 = new BinaryStarMap();
        byte[] bytes1 = SbmV2Writer.writeToBytes(map1, withGen(1, 1), noBackup);
        ArchiveWriteResult r1 = SbmV2Writer.write(target, map1, withGen(1, 1), noBackup);
        assertNull(r1.backupPath());
        byte[] bytes2 = SbmV2Writer.writeToBytes(map2, withGen(2, 2), noBackup);
        ArchiveWriteResult r2 = SbmV2Writer.write(target, map2, withGen(2, 2), noBackup);
        assertNull(r2.backupPath());
        assertFalse(r2.hasBackup());
        assertFalse(Files.exists(dir.resolve("nobackup.sbm.prev")));
        assertArrayEquals(bytes2, Files.readAllBytes(target));
        assertFalse(Arrays.equals(bytes1, bytes2));
        assertEquals(r2.metadata(), SbmV2Reader.read(target, fingerprint(), LoadOptions.full()).metadata());
        assertNoTempFiles(dir);
        assertEquals(List.of("nobackup.sbm"), fileNames(dir));
    }

    @Test
    void invalidCodecOptionFailsBeforeTouchingExistingTarget() throws Exception {
        Path target = dir.resolve("protected.sbm");
        BinaryStarMap map1 = mixedSinglePassableMap();
        ArchiveWriteResult initial = SbmV2Writer.write(target, map1, withGen(1, 1));
        byte[] original = Files.readAllBytes(target);

        SaveOptions unknownCodec = SaveOptions.builder().codecPreference(List.of(99)).build();
        assertThrows(UnsupportedCodecException.class,
                () -> SbmV2Writer.write(target, new BinaryStarMap(), withGen(2, 2), unknownCodec));
        assertArrayEquals(original, Files.readAllBytes(target),
                "existing target must be preserved when option validation fails");
        assertFalse(Files.exists(dir.resolve("protected.sbm.prev")));
        assertNoTempFiles(dir);
        assertEquals(List.of("protected.sbm"), fileNames(dir));
        assertNotNull(initial.metadata());

        SaveOptions missingOptional = SaveOptions.builder()
                .codecPreference(List.of(SbmV2Format.CODEC_ZSTD)).build();
        assertThrows(UnsupportedCodecException.class,
                () -> SbmV2Writer.write(target, new BinaryStarMap(), withGen(2, 2),
                        missingOptional, CodecRegistry.builtins()));
        assertArrayEquals(original, Files.readAllBytes(target));
        assertFalse(Files.exists(dir.resolve("protected.sbm.prev")));
        assertNoTempFiles(dir);
    }

    @Test
    void failureAfterTempCreationCleansUpTempAndPreservesOldTarget() throws Exception {
        Path target = dir.resolve("flaky.sbm");
        BinaryStarMap oldMap = mixedMap();
        ArchiveMetadata oldMeta = withGen(10, 10);
        ArchiveWriteResult oldResult = SbmV2Writer.write(target, oldMap, oldMeta, SaveOptions.defaults());
        byte[] oldBytes = Files.readAllBytes(target);
        assertNull(oldResult.backupPath());

        // Test-only codec id 2: encodes the page once during planning, then throws on the render
        // pass after the temp file has been created. (This is not a real ZSTD stream provider; it
        // only injects a mid-write failure to exercise temp cleanup.)
        FlakyCodec flaky = new FlakyCodec();
        CodecRegistry registry = CodecRegistry.builtins().with(flaky);
        SaveOptions options = SaveOptions.builder()
                .codecPreference(List.of(SbmV2Format.CODEC_ZSTD)).build();
        BinaryStarMap newMap = mixedSinglePassableMap();
        ArchiveMetadata newMeta = withGen(11, 11);

        ArchiveException thrown = assertThrows(ArchiveException.class,
                () -> SbmV2Writer.write(target, newMap, newMeta, options, registry));
        assertTrue(thrown.getMessage().contains("injected")
                        || (thrown.getCause() != null && thrown.getCause().getMessage().contains("injected")),
                "expected injected failure, got: " + thrown);
        assertTrue(flaky.pageEncodes >= 2, "failure must happen during the render pass");

        assertArrayEquals(oldBytes, Files.readAllBytes(target),
                "old target must remain byte-identical after a failed save");
        assertFalse(Files.exists(dir.resolve("flaky.sbm.prev")),
                "no new backup should be created when rendering fails before backup");
        assertNoTempFiles(dir);
        assertEquals(List.of("flaky.sbm"), fileNames(dir));
        assertEquals(oldResult.metadata(),
                SbmV2Reader.read(target, fingerprint(), LoadOptions.full()).metadata());
        assertMapsEquivalent(oldMap, SbmV2Reader.read(target, fingerprint(), LoadOptions.full()).map(), false);
    }

    @Test
    void missingParentAndDirectoryTargetsFailCleanly() throws Exception {
        BinaryStarMap map = mixedSinglePassableMap();
        Path missingParent = dir.resolve("does-not-exist").resolve("x.sbm");
        assertThrows(NoSuchFileException.class,
                () -> SbmV2Writer.write(missingParent, map, metadata()));
        assertFalse(Files.exists(missingParent.getParent()));

        Path targetDirectory = Files.createDirectory(dir.resolve("a-directory.sbm"));
        assertThrows(IOException.class,
                () -> SbmV2Writer.write(targetDirectory, map, metadata()));
        assertTrue(Files.isDirectory(targetDirectory));
        assertNoTempFiles(dir);
        assertEquals(List.of("a-directory.sbm"), fileNames(dir));
    }

    @Test
    void concurrentWritesToSameTargetAreSerializedAndLeaveValidTargetAndPrev() throws Exception {
        Path target = dir.resolve("concurrent.sbm");
        Path backup = dir.resolve("concurrent.sbm.prev");
        int writers = 4;
        ExecutorService executor = Executors.newFixedThreadPool(writers);
        try {
            List<Future<ArchiveWriteResult>> futures = new ArrayList<>();
            for (int i = 0; i < writers; i++) {
                final long generation = 100L + i;
                final BinaryStarMap map = (i % 2 == 0) ? mixedSinglePassableMap() : mixedMap();
                futures.add(executor.submit(() ->
                        SbmV2Writer.write(target, map, withGen(generation, generation),
                                SaveOptions.defaults())));
            }
            Set<Long> generations = new HashSet<>();
            for (Future<ArchiveWriteResult> future : futures) {
                ArchiveWriteResult result = future.get(60, TimeUnit.SECONDS);
                assertEquals(target.toAbsolutePath().normalize(), result.target());
                generations.add(result.metadata().generation());
            }
            assertTrue(generations.size() >= 2, "distinct writers should have distinct generations");
        } finally {
            executor.shutdownNow();
            assertTrue(executor.awaitTermination(30, TimeUnit.SECONDS));
        }

        // Every serialize order leaves a complete final generation and a complete previous one.
        assertTrue(Files.isRegularFile(target));
        assertTrue(Files.isRegularFile(backup));
        LoadedSector loadedTarget = SbmV2Reader.read(target, fingerprint(), LoadOptions.full());
        LoadedSector loadedBackup = SbmV2Reader.read(backup, fingerprint(), LoadOptions.full());
        long targetGen = loadedTarget.metadata().generation();
        long backupGen = loadedBackup.metadata().generation();
        assertTrue(targetGen >= 100 && targetGen < 100 + writers, "target gen=" + targetGen);
        assertTrue(backupGen >= 100 && backupGen < 100 + writers, "backup gen=" + backupGen);
        assertNotEquals(targetGen, backupGen, "target and .prev must be different generations");
        // The two retained generations are the last two serialized writes; at least one writer's
        // map was the small mixed map and both are valid canonical archives.
        assertTrue(countMixed(loadedTarget.map()) > 0);
        assertTrue(countMixed(loadedBackup.map()) > 0);
        assertNoTempFiles(dir);
        assertEquals(List.of("concurrent.sbm", "concurrent.sbm.prev"), fileNames(dir));
    }

    /** Test-only id-2 codec: deflate-compatible, throws on the second 512-byte page encode. */
    private static final class FlakyCodec implements CompressionCodec {
        int pageEncodes;

        @Override
        public int id() {
            return SbmV2Format.CODEC_ZSTD;
        }

        @Override
        public byte[] encode(byte[] raw, int level) {
            if (raw.length == SbmV2Format.PAGE_RAW_BYTES) {
                pageEncodes++;
                if (pageEncodes >= 2) {
                    throw new IllegalStateException("injected failure on page render encode");
                }
            }
            return DeflateCodec.INSTANCE.encode(raw, level);
        }

        @Override
        public byte[] decode(byte[] stored, int rawLength) {
            return DeflateCodec.INSTANCE.decode(stored, rawLength);
        }
    }
}
