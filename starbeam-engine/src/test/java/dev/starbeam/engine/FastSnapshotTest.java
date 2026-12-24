package dev.starbeam.engine;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Random;

import dev.starbeam.engine.archive.ArchiveMetadata;
import dev.starbeam.engine.archive.ArchiveWriteResult;
import dev.starbeam.engine.archive.LoadedSector;
import dev.starbeam.engine.archive.PolicyFingerprint;
import dev.starbeam.engine.archive.SaveOptions;
import dev.starbeam.engine.archive.SbmV2Reader;
import dev.starbeam.engine.archive.SbmV2Writer;

import static org.junit.jupiter.api.Assertions.*;

/**
 * Cold-load snapshot correctness: raw map + A/group/block layout round-trips without
 * rebuildIndexFromMap; lazy c(p)/topology/adjacency must be rebuilt on demand after load, and later
 * edits (split/merge/A+/A-) must behave exactly like the never-saved control engine.
 */
class FastSnapshotTest {
    private static long p(int x, int y, int z) {
        return BinaryStarMap.pack(x, y, z);
    }

    private static FastSnapshot.Meta meta(BinaryStarMap m, String world) {
        FastSnapshot.Meta meta = new FastSnapshot.Meta();
        meta.world = world;
        meta.originX = 0;
        meta.originY = 0;
        meta.originZ = 0;
        meta.sizeX = m.sizeX();
        meta.sizeY = m.sizeY();
        meta.sizeZ = m.sizeZ();
        meta.revision = 7;
        meta.epoch = 3;
        meta.policy = "test-policy";
        meta.island = "island-x";
        return meta;
    }

    private static void compareEngines(SealEngine a, SealEngine b, String context) {
        assertEquals(a.aCount(), b.aCount(), context + ": A count");
        assertEquals(a.activeGroups(), b.activeGroups(), context + ": group count");
        assertArrayEquals(a.currentPartition(), b.currentPartition(), context + ": partition");
        for (int g : a.groupIds()) {
            int q = b.groupOf(a.firstCellOf(g));
            assertTrue(q >= 0, context + ": control group missing in loaded engine");
            assertEquals(a.sizeOf(g), b.sizeOf(q), context + ": size of group " + g);
            assertEquals(a.isOpen(g), b.isOpen(q), context + ": verdict of group " + g);
        }
        assertTrue(b.verify().ok, context + ": loaded engine verify: " + b.verify());
    }

    private static void randomBatch(SealEngine e, Random r, int sx, int sy, int sz, int n) {
        List<SealEngine.EngineChange> batch = new ArrayList<>();
        int[] dx = {1, -1, 0, 0, 0, 0}, dy = {0, 0, 1, -1, 0, 0}, dz = {0, 0, 0, 0, 1, -1};
        for (int i = 0; i < n; i++) {
            int x, y, z;
            int mode = r.nextInt(5);
            if (mode == 0) {
                x = 0;
                y = r.nextInt(sy);
                z = r.nextInt(sz);
            } else if (mode == 1) {
                x = sx - 1;
                y = r.nextInt(sy);
                z = r.nextInt(sz);
            } else if (mode == 2) {
                // around a current A cell
                long found = -1;
                for (int t = 0; t < 30; t++) {
                    int tx = r.nextInt(sx), ty = r.nextInt(sy), tz = r.nextInt(sz);
                    if (e.isA(p(tx, ty, tz))) {
                        found = p(tx, ty, tz);
                        break;
                    }
                }
                if (found >= 0) {
                    x = BinaryStarMap.px(found);
                    y = BinaryStarMap.py(found);
                    z = BinaryStarMap.pz(found);
                } else {
                    x = r.nextInt(sx);
                    y = r.nextInt(sy);
                    z = r.nextInt(sz);
                }
            } else if (mode == 3) {
                x = r.nextInt(sx);
                y = r.nextInt(sy);
                z = r.nextInt(sz);
                int d = r.nextInt(6);
                x = Math.max(0, Math.min(sx - 1, x + dx[d]));
                y = Math.max(0, Math.min(sy - 1, y + dy[d]));
                z = Math.max(0, Math.min(sz - 1, z + dz[d]));
            } else {
                x = r.nextInt(sx);
                y = r.nextInt(sy);
                z = r.nextInt(sz);
            }
            batch.add(new SealEngine.EngineChange(x, y, z, r.nextBoolean()));
        }
        e.applyChanges(batch);
    }

    @Test
    void roundTripPreservesAkgAndContinuesSplitMergeEditing(@TempDir Path dir) throws Exception {
        BinaryStarMap m = new BinaryStarMap(48, 48, 48);
        // ceiling/floor slabs plus open rooms and tunnels: produces open + sealed groups and splits.
        for (int y = 0; y < 6; y++) {
            for (int z = 0; z < 48; z++) {
                for (int x = 0; x < 48; x++) {
                    if (y == 0 || y == 5 || x == 0 || x == 47 || z == 0 || z == 47) {
                        m.setBarrier(x, y, z, true);
                    }
                }
            }
        }
        for (int y = 8; y < 12; y++) {
            for (int z = 8; z < 12; z++) {
                for (int x = 8; x < 12; x++) {
                    if (x == 8 || x == 11 || y == 8 || y == 11 || z == 8 || z == 11) {
                        m.setBarrier(x, y, z, true);
                    }
                }
            }
        }
        m.rebuildSummariesFromPages();
        SealEngine control = new SealEngine(m);
        control.rebuildIndexFromMap();
        Random r = new Random(0x51F7);
        for (int i = 0; i < 12; i++) {
            randomBatch(control, r, 48, 48, 48, 1 + r.nextInt(3));
        }
        assertTrue(control.verify().ok);

        Path snap = dir.resolve("state.sbsnap");
        FastSnapshot.Meta exportMeta = meta(m, "world-test");
        control.exportFastSnapshot(snap, exportMeta);
        FastSnapshot.Meta readMeta = SealEngine.readFastSnapshotMeta(snap);
        assertEquals("world-test", readMeta.world);
        assertEquals(3, readMeta.epoch);
        assertEquals(7, readMeta.revision);
        assertEquals(48, readMeta.sizeX);
        assertEquals("test-policy", readMeta.policy);
        assertEquals(control.aCount(), readMeta.aCount);

        FastSnapshot.Loaded loaded = SealEngine.readFastSnapshot(snap);
        SealEngine restored = loaded.engine();
        assertEquals(7, restored.revision());
        compareEngines(control, restored, "roundtrip");
        // open verdicts must be recomputed lazily after load; repeated calls stay stable
        for (int g : restored.groupIds()) {
            boolean first = restored.isOpen(g);
            assertEquals(first, restored.isOpen(g));
        }

        // Continue with the same random edits on both: splits, merges, boundary opens and closes.
        for (int step = 0; step < 60; step++) {
            int n = 1 + r.nextInt(4);
            long seed = r.nextLong();
            randomBatch(control, new Random(seed), 48, 48, 48, n);
            randomBatch(restored, new Random(seed), 48, 48, 48, n);
            compareEngines(control, restored, "post-load step " + step);
        }

        // Snapshot of the restored engine must round-trip again.
        Path snap2 = dir.resolve("state2.sbsnap");
        restored.exportFastSnapshot(snap2, meta(m, "world-test"));
        SealEngine restored2 = SealEngine.readFastSnapshot(snap2).engine();
        compareEngines(restored, restored2, "second roundtrip");
    }

    @Test
    void openGroupsAndBoundaryEdgesRoundTrip(@TempDir Path dir) throws Exception {
        BinaryStarMap m = new BinaryStarMap(32, 32, 32);
        // A sealed cube plus an open tunnel to the boundary; both are A initially and then opened.
        for (int y = 8; y < 16; y++) {
            for (int z = 8; z < 16; z++) {
                for (int x = 8; x < 16; x++) {
                    if (x == 8 || x == 15 || y == 8 || y == 15 || z == 8 || z == 15) {
                        m.setBarrier(x, y, z, true);
                    }
                }
            }
        }
        for (int x = 16; x < 32; x++) {
            m.setBarrier(x, 8, 8, false);
        }
        m.rebuildSummariesFromPages();
        SealEngine control = new SealEngine(m);
        control.rebuildIndexFromMap();
        assertTrue(control.verify().ok);
        Path snap = dir.resolve("open.sbsnap");
        control.exportFastSnapshot(snap, meta(m, "open"));
        SealEngine loaded = SealEngine.readFastSnapshot(snap).engine();
        compareEngines(control, loaded, "open roundtrip");
        // close/open the tunnel on both and compare
        control.applyChanges(List.of(SealEngine.EngineChange.barrier(16, 8, 8)));
        loaded.applyChanges(List.of(SealEngine.EngineChange.barrier(16, 8, 8)));
        compareEngines(control, loaded, "after closing tunnel");
        control.applyChanges(List.of(SealEngine.EngineChange.passable(20, 8, 8)));
        loaded.applyChanges(List.of(SealEngine.EngineChange.passable(20, 8, 8)));
        compareEngines(control, loaded, "after opening boundary");
    }

    @Test
    void uniformMapsRoundTrip(@TempDir Path dir) throws Exception {
        for (int mode = 0; mode < 2; mode++) {
            BinaryStarMap m = new BinaryStarMap(32, 32, 32);
            if (mode == 1) {
                m.resetAllPassable();
            }
            SealEngine e = new SealEngine(m);
            e.rebuildIndexFromMap();
            Path snap = dir.resolve("uniform-" + mode + ".sbsnap");
            e.exportFastSnapshot(snap, meta(m, "uniform"));
            SealEngine r = SealEngine.readFastSnapshot(snap).engine();
            compareEngines(e, r, "uniform " + mode);
            // editing after load must still work
            r.applyChanges(List.of(SealEngine.EngineChange.barrier(5, 5, 5)));
            e.applyChanges(List.of(SealEngine.EngineChange.barrier(5, 5, 5)));
            compareEngines(e, r, "uniform " + mode + " after edit");
        }
    }

    @Test
    void corruptedOrTruncatedSnapshotIsRejected(@TempDir Path dir) throws Exception {
        BinaryStarMap m = new BinaryStarMap(16, 16, 16);
        m.setBarrier(5, 5, 5, false);
        m.rebuildSummariesFromPages();
        SealEngine e = new SealEngine(m);
        e.rebuildIndexFromMap();
        Path good = dir.resolve("good.sbsnap");
        e.exportFastSnapshot(good, meta(m, "corrupt"));
        byte[] bytes = Files.readAllBytes(good);
        byte[] flipped = bytes.clone();
        flipped[flipped.length / 2] ^= 0x40;
        Path badCrc = dir.resolve("badcrc.sbsnap");
        Files.write(badCrc, flipped);
        assertThrows(IOException.class, () -> SealEngine.readFastSnapshot(badCrc));
        Path truncated = dir.resolve("trunc.sbsnap");
        Files.write(truncated, Arrays.copyOf(bytes, bytes.length / 2));
        assertThrows(IOException.class, () -> SealEngine.readFastSnapshot(truncated));
        Path junk = dir.resolve("junk.sbsnap");
        Files.writeString(junk, "not a snapshot");
        assertThrows(IOException.class, () -> SealEngine.readFastSnapshotMeta(junk));
    }

    @Test
    void compressedArchiveRoundTripAndBothFormatsLoad(@TempDir Path dir) throws Exception {
        BinaryStarMap m = new BinaryStarMap(32, 32, 32);
        for (int y = 6; y < 18; y++) {
            for (int z = 6; z < 18; z++) {
                for (int x = 6; x < 18; x++) {
                    boolean shell = x == 6 || x == 17 || y == 6 || y == 17 || z == 6 || z == 17;
                    if (shell) {
                        m.setBarrier(x, y, z, true);
                    }
                }
            }
        }
        m.rebuildSummariesFromPages();
        SealEngine control = new SealEngine(m);
        control.rebuildIndexFromMap();
        control.applyChanges(List.of(SealEngine.EngineChange.passable(6, 8, 8)));
        assertTrue(control.verify().ok);
        Path raw = dir.resolve("state.sbsnap");
        Path gz = dir.resolve("state.sbsnap.gz");
        control.exportFastSnapshot(raw, meta(m, "compressed"));
        long rawBytes = Files.size(raw);
        FastSnapshot.gzipFile(raw, gz);
        long gzBytes = Files.size(gz);
        assertTrue(gzBytes < rawBytes, "compressed archive should be smaller: " + gzBytes + " vs " + rawBytes);
        FastSnapshot.Meta gzMeta = SealEngine.readFastSnapshotMeta(gz);
        assertEquals("compressed", gzMeta.world);
        assertEquals(control.aCount(), gzMeta.aCount);
        SealEngine fromGz = SealEngine.readFastSnapshot(gz).engine();
        compareEngines(control, fromGz, "load from gzip archive");
        // expanded raw archive must be byte-identical to the original raw snapshot
        Path raw2 = dir.resolve("expanded.sbsnap");
        FastSnapshot.gunzipFile(gz, raw2);
        assertArrayEquals(Files.readAllBytes(raw), Files.readAllBytes(raw2));
        compareEngines(control, SealEngine.readFastSnapshot(raw2).engine(), "expanded raw archive");
    }

    /**
     * Bidirectional conversion between FastSnapshot and the legacy archive pair
     * (SBM v2 StarMap archive + GroupArchive v2). The legacy pair is written from a
     * FastSnapshot-loaded engine; a fresh engine is then restored from SBM + GroupArchive without
     * rebuildIndexFromMap, and exported back to FastSnapshot.
     */
    @Test
    void fastSnapshotConvertsBothWaysWithLegacySbmAndGroupArchive(@TempDir Path dir) throws Exception {
        BinaryStarMap m = new BinaryStarMap(32, 32, 32);
        for (int y = 5; y < 15; y++) {
            for (int z = 5; z < 15; z++) {
                for (int x = 5; x < 15; x++) {
                    if (x == 5 || x == 14 || y == 5 || y == 14 || z == 5 || z == 14) {
                        m.setBarrier(x, y, z, true);
                    }
                }
            }
        }
        m.setBarrier(20, 20, 20, false); // isolated single A cell, small/sparse page path
        m.rebuildSummariesFromPages();
        SealEngine control = new SealEngine(m);
        control.rebuildIndexFromMap();
        control.applyChanges(List.of(SealEngine.EngineChange.passable(5, 8, 8)));
        assertTrue(control.verify().ok);
        Path snap = dir.resolve("source.sbsnap");
        control.exportFastSnapshot(snap, meta(m, "legacy-convert"));
        SealEngine fromSnap = SealEngine.readFastSnapshot(snap).engine();
        compareEngines(control, fromSnap, "fast snapshot source");

        // (1) FastSnapshot -> legacy SBM v2 map archive + GroupArchive v2 text.
        byte[] z32 = new byte[32];
        byte[] z16 = new byte[16];
        ArchiveMetadata sbmMeta = ArchiveMetadata.builder().sector(0, 0, 0).revision(9).generation(2)
                .policyHash(z32).mappingHash(z32).worldOrigin(0, 0, 0).worldKey(z16)
                .writerSessionId(1).worldDurableToken(z16).worldDurableSequence(2).writerBuildHash(z32).build();
        Path sbm = dir.resolve("legacy.sbm");
        ArchiveWriteResult wr = SbmV2Writer.write(sbm, fromSnap.map(), sbmMeta, SaveOptions.rawOnly());
        assertTrue(wr.bytesWritten() > 0);
        GroupArchive.Archive ar = GroupArchive.export(fromSnap, null);
        ar.world = "legacy-convert";
        ar.originX = 0;
        ar.originY = 0;
        ar.originZ = 0;
        ar.sizeX = 32;
        ar.sizeY = 32;
        ar.sizeZ = 32;
        ar.revision = 9;
        ar.epoch = 2;
        ar.policyVersion = "test-policy";
        Path group = dir.resolve("legacy-groups.tsv");
        Files.writeString(group, GroupArchive.format(ar), StandardCharsets.UTF_8);

        // (2) Legacy archives -> fresh engine without rebuildIndexFromMap -> FastSnapshot again.
        LoadedSector sector = SbmV2Reader.read(sbm, new PolicyFingerprint(z32, z32));
        SealEngine legacy = new SealEngine(sector.map());
        GroupArchive.loadInto(legacy, GroupArchive.parse(Files.readString(group, StandardCharsets.UTF_8)));
        compareEngines(control, legacy, "legacy SBM+GroupArchive restore");
        Path snap2 = dir.resolve("converted.sbsnap");
        FastSnapshot.Meta meta2 = meta(m, "legacy-convert");
        meta2.revision = 9;
        meta2.epoch = 2;
        legacy.exportFastSnapshot(snap2, meta2);
        SealEngine fromLegacy = SealEngine.readFastSnapshot(snap2).engine();
        compareEngines(control, fromLegacy, "legacy -> FastSnapshot conversion");
        assertEquals(9, fromLegacy.revision());
    }
}
