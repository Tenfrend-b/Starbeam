package dev.starbeam.engine.archive;

import dev.starbeam.engine.BinaryStarMap;
import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.util.Arrays;

import static org.junit.jupiter.api.Assertions.*;

/** .sbm v2 with independent X/Y/Z extents smaller than 1024 (per-island star maps). */
class SbmV2VariableDomainTest {

    @Test
    void smallerIndependentDimensionsRoundTripWithDynamicDirectorySize() throws IOException {
        BinaryStarMap map = new BinaryStarMap(32, 48, 64);
        assertEquals(32, map.sizeX());
        assertEquals(48, map.sizeY());
        assertEquals(64, map.sizeZ());
        assertEquals(2 * 3 * 4, map.pagesTotal());
        map.resetAllPassable();
        // mix all three page states across the compact page order
        for (int x = 0; x < 32; x++) for (int z = 0; z < 64; z++) map.setBarrier(x, 0, z, true); // bottom shell
        for (int x = 0; x < 32; x++) for (int y = 0; y < 48; y++) map.setBarrier(x, y, 0, true);
        // a small sealed pocket in the interior
        for (int x = 8; x <= 12; x++)
            for (int y = 8; y <= 12; y++)
                for (int z = 8; z <= 12; z++) {
                    boolean shell = x == 8 || x == 12 || y == 8 || y == 12 || z == 8 || z == 12;
                    if (shell) map.setBarrier(x, y, z, true);
                    else map.setBarrier(x, y, z, false);
                }

        ArchiveMetadata meta = ArchiveMetadata.builder().revision(42).generation(7).build();
        EncodedArchive encoded = SbmV2Writer.encode(map, meta, SaveOptions.deflate());
        ArchiveMetadata written = encoded.metadata();
        assertEquals(32, written.sizeX());
        assertEquals(48, written.sizeY());
        assertEquals(64, written.sizeZ());
        assertEquals(24, written.pageCount());
        assertEquals(96, written.pageDirectoryRawBytes());
        assertTrue(written.totalFileBytes() < 200_000, "directory is pageCount*4 bytes, not 1 MiB");

        PolicyFingerprint fp = PolicyFingerprint.of(new byte[32], new byte[32]);
        LoadedSector loaded = SbmV2Reader.read(encoded.bytes(), fp, LoadOptions.full());
        BinaryStarMap out = loaded.map();
        assertEquals(32, out.sizeX());
        assertEquals(48, out.sizeY());
        assertEquals(64, out.sizeZ());
        assertArrayEquals(map.copyPageStates(), out.copyPageStates());
        for (int x = 0; x < 32; x += 3)
            for (int y = 0; y < 48; y += 5)
                for (int z = 0; z < 64; z += 7) {
                    assertEquals(map.isBarrier(x, y, z), out.isBarrier(x, y, z), x + "," + y + "," + z);
                }
        assertEquals(map.barrierCount(), out.barrierCount());
        assertEquals(32 * 48 * 64L, out.totalCells());
        assertEquals(42, loaded.metadata().revision());
        assertEquals(7, loaded.metadata().generation());
        // sealed pocket present as an air group in a 1024-layout engine with this map's dimensions
        dev.starbeam.engine.SealEngine engine = new dev.starbeam.engine.SealEngine(out);
        engine.rebuildIndexFromMap();
        assertTrue(engine.aCount() >= 27, "interior pocket survived archive round-trip");
    }

    @Test
    void defaultMetadataUsesDynamicPageFieldsFromMap() throws IOException {
        BinaryStarMap m = new BinaryStarMap(16, 16, 16);
        m.resetAllPassable();
        m.setBarrier(0, 0, 0, true);
        EncodedArchive e = SbmV2Writer.encode(m, ArchiveMetadata.builder().revision(1).generation(1).build());
        assertEquals(1, e.metadata().pageCount());
        assertEquals(4, e.metadata().pageDirectoryRawBytes());
        LoadedSector l = SbmV2Reader.read(e.bytes(), PolicyFingerprint.of(new byte[32], new byte[32]), LoadOptions.full());
        assertEquals(16, l.map().sizeX());
        assertEquals(16, l.map().sizeY());
        assertEquals(16, l.map().sizeZ());
        assertTrue(l.map().isBarrier(0, 0, 0));
        assertFalse(l.map().isBarrier(15, 15, 15));
    }
}
