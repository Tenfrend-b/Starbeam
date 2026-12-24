package dev.starbeam.standalone;

import dev.starbeam.engine.FastSnapshot;
import dev.starbeam.engine.SealEngine;
import dev.starbeam.engine.runtime.SealQueryResult;
import dev.starbeam.engine.runtime.StarbeamRuntime;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Dual-archive mode: one worker-freeze window writes a hot raw {@code .sbsnap} plus its gzip
 * archive {@code .sbsnap.gz}. Both forms carry the same snapshot content (partition-equal), are
 * cold-loadable (the engine auto-detects gzip), convert to each other with
 * {@link FastSnapshot#gzipFile}/{@link FastSnapshot#gunzipFile}, keep the region loaded and
 * non-destructive (including under a user pause), and roll back cleanly on failure.
 */
class StandaloneDualSnapshotTest {
    private static final int C = 24;
    private static final int SIDE = 9;
    private static final int A = 343;

    private static StandaloneService newService() {
        return StandaloneService.singleRegion(VirtualWorld.cube("test", 48), 64, 5000L, 0L);
    }

    private static List<BlockEdit> splitPlaneEdits(boolean barrier) {
        List<BlockEdit> edits = new ArrayList<>();
        for (int x = C - 3; x <= C + 3; x++) {
            for (int y = C - 3; y <= C + 3; y++) {
                edits.add(new BlockEdit(x, y, C, barrier));
            }
        }
        return edits;
    }

    private static void assertLoadedUnchanged(StandaloneRegion r, StarbeamRuntime rt, SealEngine eng, long epoch,
                                              long rev, long a, int groups, String context) {
        assertTrue(r.loaded(), context + ": loaded");
        assertSame(rt, r.runtime(), context + ": runtime identity");
        assertSame(eng, r.engine(), context + ": engine identity");
        assertEquals(epoch, r.epoch(), context + ": epoch unchanged");
        assertEquals(rev, rt.appliedRevision(), context + ": applied revision unchanged");
        assertEquals(rev, rt.acceptedRevision(), context + ": accepted revision unchanged");
        assertTrue(r.quiescent(), context + ": quiescent");
        assertEquals(a, r.engine().aCount(), context + ": A count");
        assertEquals(groups, r.engine().activeGroups(), context + ": group count");
    }

    private static String[] fileNames(Path dir) throws IOException {
        try (java.util.stream.Stream<Path> s = Files.list(dir)) {
            return s.map(p -> p.getFileName().toString()).sorted().toArray(String[]::new);
        }
    }

    private static void assertNoDualLeftovers(Path dir, String context) throws IOException {
        for (String name : fileNames(dir)) {
            assertFalse(name.endsWith(".dual.tmp") || name.endsWith(".dual.bak"),
                    context + ": leftover staging/backup file " + name);
        }
    }

    private static FastSnapshot.Meta assertMeta(FastSnapshot.Meta m, String world, long revision, long epoch,
                                                long a, int groups, String context) {
        assertNotNull(m, context);
        assertEquals(world, m.world, context + " world");
        assertEquals(0, m.originX, context + " originX");
        assertEquals(0, m.originY, context + " originY");
        assertEquals(0, m.originZ, context + " originZ");
        assertEquals(48, m.sizeX, context + " sizeX");
        assertEquals(48, m.sizeY, context + " sizeY");
        assertEquals(48, m.sizeZ, context + " sizeZ");
        assertEquals("starbeam-standalone-1.1", m.policy, context + " policy");
        assertEquals("-", m.island, context + " island");
        assertEquals(revision, m.revision, context + " revision");
        assertEquals(epoch, m.epoch, context + " epoch");
        assertEquals(a, m.aCount, context + " A");
        assertEquals(groups, m.groupCount, context + " groups");
        assertTrue(m.blockCount > 0, context + " blocks");
        return m;
    }

    // ------------------------------------------------------------------
    // both forms, same content, non-destructive
    // ------------------------------------------------------------------

    @Test
    void dualSaveWritesBothFormsWithIdenticalContentAndIsNonDestructive(@TempDir Path dir) throws Exception {
        try (StandaloneService svc = newService()) {
            StandaloneRegion r = svc.region("r0");
            svc.buildRoom(C, C, C, SIDE);
            // Split into two groups so the partition check is not just a single-group trivial case.
            assertTrue(svc.applyDirect(splitPlaneEdits(true)).accepted());
            assertTrue(r.quiescent());
            assertEquals(A - 49, r.engine().aCount());
            assertEquals(2, r.engine().activeGroups());
            StarbeamRuntime rt = r.runtime();
            SealEngine eng = r.engine();
            long rev = rt.appliedRevision();
            long epoch = r.epoch();
            long[] livePartition = eng.currentPartition();
            boolean wallBarrier = r.world().isBarrier(C, C, C + 4);
            boolean interiorPassable = !r.world().isBarrier(C, C, C);

            Path raw = dir.resolve("dual.sbsnap");
            StandaloneRegion.FastDualSaveResult res = r.saveFastSnapshotDual(raw);
            Path gz = StandaloneRegion.archivePathFor(raw);
            assertEquals(dir.resolve("dual.sbsnap.gz").toAbsolutePath().normalize(), gz);
            assertEquals(raw.toAbsolutePath().normalize(), res.rawTarget());
            assertEquals(gz.toAbsolutePath().normalize(), res.archiveTarget());
            assertEquals(gz.toAbsolutePath().normalize(), res.gzTarget());
            assertTrue(Files.isRegularFile(raw));
            assertTrue(Files.isRegularFile(gz));
            assertEquals(Files.size(raw), res.rawBytes());
            assertEquals(Files.size(gz), res.archiveBytes());
            assertEquals(res.archiveBytes(), res.gzBytes());
            assertTrue(res.rawBytes() > 0);
            assertTrue(res.archiveBytes() > 0);
            assertTrue(res.archiveBytes() < res.rawBytes(), "gzip archive should be smaller than raw for this shape");
            assertTrue(res.archiveRatio() < 1.0);
            assertTrue(res.ms() >= 0.0 && res.rawMs() >= 0.0 && res.gzipMs() >= 0.0);
            assertEquals(A - 49, res.meta().aCount);
            assertEquals(2, res.meta().groupCount);
            assertEquals(rev, res.meta().revision);
            assertEquals(epoch, res.meta().epoch);
            assertTrue(res.summary().contains("rawBytes=" + res.rawBytes()), res.summary());
            assertTrue(res.summary().contains("archiveBytes=" + res.archiveBytes()), res.summary());
            assertTrue(res.summary().contains("raw=" + raw.toAbsolutePath().normalize()), res.summary());

            // Non-destructive in memory/world and still loaded+quiescent.
            assertLoadedUnchanged(r, rt, eng, epoch, rev, A - 49, 2, "after dual save");
            assertArrayEquals(livePartition, r.engine().currentPartition(), "partition unchanged by dual save");
            assertEquals(wallBarrier, r.world().isBarrier(C, C, C + 4), "world unchanged by dual save");
            assertEquals(interiorPassable, !r.world().isBarrier(C, C, C));
            assertTrue(r.verify().ok());
            assertNoDualLeftovers(dir, "after successful dual save");

            // Both headers and both full loads agree with each other and with the live engine.
            FastSnapshot.Meta rawMeta = assertMeta(SealEngine.readFastSnapshotMeta(raw), "test", rev, epoch, A - 49, 2, "raw meta");
            FastSnapshot.Meta gzMeta = assertMeta(SealEngine.readFastSnapshotMeta(gz), "test", rev, epoch, A - 49, 2, "gz meta");
            assertEquals(rawMeta.blockCount, gzMeta.blockCount);
            assertEquals(rawMeta.aCount, gzMeta.aCount);
            FastSnapshot.Loaded loadedRaw = SealEngine.readFastSnapshot(raw);
            FastSnapshot.Loaded loadedGz = SealEngine.readFastSnapshot(gz);
            assertArrayEquals(livePartition, loadedRaw.engine().currentPartition(), "raw load partition == live");
            assertArrayEquals(livePartition, loadedGz.engine().currentPartition(), "gz load partition == live");
            assertArrayEquals(loadedRaw.engine().currentPartition(), loadedGz.engine().currentPartition(),
                    "raw and gz partitions identical");
            assertEquals(A - 49, loadedRaw.engine().aCount());
            assertEquals(2, loadedRaw.engine().activeGroups());
            assertEquals(A - 49, loadedGz.engine().aCount());
            assertEquals(2, loadedGz.engine().activeGroups());
            assertTrue(loadedRaw.engine().verify().ok);
            assertTrue(loadedGz.engine().verify().ok);

            // Direct conversion both ways: gunzip(gz) is byte-identical to raw; gzip(raw) loads identically.
            Path expanded = dir.resolve("expanded.sbsnap");
            FastSnapshot.gunzipFile(gz, expanded);
            assertArrayEquals(Files.readAllBytes(raw), Files.readAllBytes(expanded),
                    "gunzipFile(gz) must reproduce the raw .sbsnap byte-for-byte");
            FastSnapshot.Loaded loadedExpanded = SealEngine.readFastSnapshot(expanded);
            assertArrayEquals(livePartition, loadedExpanded.engine().currentPartition(), "expanded partition == live");
            assertTrue(loadedExpanded.engine().verify().ok);
            Path regz = dir.resolve("regz.sbsnap.gz");
            FastSnapshot.gzipFile(raw, regz);
            assertMeta(SealEngine.readFastSnapshotMeta(regz), "test", rev, epoch, A - 49, 2, "regz meta");
            assertArrayEquals(livePartition, SealEngine.readFastSnapshot(regz).engine().currentPartition(),
                    "re-gzipped raw partition == live");

            // Passing the .gz path to dual save maps back to the raw sibling (same pair).
            StandaloneRegion.FastDualSaveResult viaGz = r.saveFastSnapshotDual(gz);
            assertEquals(raw.toAbsolutePath().normalize(), viaGz.rawTarget());
            assertEquals(gz.toAbsolutePath().normalize(), viaGz.archiveTarget());
            assertTrue(Files.isRegularFile(raw) && Files.isRegularFile(gz));
            assertLoadedUnchanged(r, rt, eng, epoch, rev, A - 49, 2, "after dual save via .gz path");

            // Hot-only save remains hot-only: no .gz sibling is created.
            Path hotOnly = dir.resolve("hotonly.sbsnap");
            StandaloneRegion.FastSaveResult hot = r.saveFastSnapshot(hotOnly);
            assertTrue(Files.isRegularFile(hotOnly));
            assertFalse(Files.exists(hotOnly.resolveSibling("hotonly.sbsnap.gz")), "hot-only save must not write .gz");
            assertEquals(Files.size(hotOnly), hot.bytes());
            assertEquals(A - 49, hot.meta().aCount);
            assertLoadedUnchanged(r, rt, eng, epoch, rev, A - 49, 2, "after hot-only save");
            assertNoDualLeftovers(dir, "after hot-only save");
        }
    }

    // ------------------------------------------------------------------
    // user pause / frozen queue
    // ------------------------------------------------------------------

    @Test
    void dualSaveWhileUserPausedFreezesQueueAndPreservesPause(@TempDir Path dir) throws Exception {
        try (StandaloneService svc = newService()) {
            StandaloneRegion r = svc.region("r0");
            HeadlessBridge bridge = svc.bridge();
            svc.buildRoom(C, C, C, SIDE);
            StarbeamRuntime rt = r.runtime();
            r.pauseWorker();
            r.pauseWorker();
            assertEquals(2, r.workerPauseDepth());

            int[] wall1 = {C, C, C + 4};
            int[] wall2 = {C + 4, C, C};
            assertTrue(svc.eventEdit(wall1[0], wall1[1], wall1[2], false));
            assertTrue(bridge.tick());
            assertTrue(bridge.isEmpty());
            long appliedBefore = rt.appliedRevision();
            long acceptedAfterTick = rt.acceptedRevision();
            assertTrue(acceptedAfterTick > appliedBefore, "backlog must exist");
            assertTrue(svc.eventEdit(wall2[0], wall2[1], wall2[2], false));
            assertTrue(bridge.tick());
            assertEquals(1, bridge.pendingSize());
            assertFalse(r.quiescent());

            Path raw = dir.resolve("paused-dual.sbsnap");
            StandaloneRegion.FastDualSaveResult res = r.saveFastSnapshotDual(raw);
            Path gz = res.archiveTarget();
            assertTrue(Files.isRegularFile(raw));
            assertTrue(Files.isRegularFile(gz));
            assertTrue(res.rawBytes() > 0 && res.archiveBytes() > 0);
            assertTrue(r.isWorkerPaused(), "dual save must not clear the user pause");
            assertEquals(2, r.workerPauseDepth(), "internal pause must be balanced");
            assertEquals(appliedBefore, rt.appliedRevision(), "dual save must not apply queued edits");
            assertEquals(acceptedAfterTick, rt.acceptedRevision(), "dual save must not fence/consume the queue");
            assertSame(rt, r.runtime());
            assertEquals(1, bridge.pendingSize(), "pending bridge position survives dual save");
            assertFalse(r.quiescent());
            assertEquals("STALE_REVISION",
                    assertInstanceOf(SealQueryResult.Pending.class, svc.queryAt(C, C, C)).reason());
            // Both forms snapshot the published baseline (A=343), not the world which already has the edits.
            assertMeta(SealEngine.readFastSnapshotMeta(raw), "test", appliedBefore, r.epoch(), A, 1, "paused raw meta");
            FastSnapshot.Meta gzMeta = assertMeta(SealEngine.readFastSnapshotMeta(gz), "test", appliedBefore, r.epoch(), A, 1,
                    "paused gz meta");
            assertEquals(res.meta().blockCount, gzMeta.blockCount);

            Thread.sleep(100L);
            assertEquals(appliedBefore, rt.appliedRevision(), "backlog must not be consumed while user-paused");
            assertTrue(r.isWorkerPaused());
            assertEquals(1, bridge.pendingSize());

            r.resumeWorker();
            assertTrue(r.isWorkerPaused());
            assertEquals(1, r.workerPauseDepth());
            Thread.sleep(100L);
            assertEquals(appliedBefore, rt.appliedRevision());

            r.resumeWorker();
            assertFalse(r.isWorkerPaused());
            assertEquals(0, r.workerPauseDepth());
            bridge.wake();
            assertTrue(bridge.drain(5000) >= 0);
            assertTrue(bridge.isEmpty());
            assertTrue(r.quiescent());
            assertEquals("OPEN", assertInstanceOf(SealQueryResult.Current.class, svc.queryAt(C, C, C)).verdict());
            assertEquals(A - 13, r.engine().aCount());
            assertTrue(r.verify().ok());

            // The duplicated archive captured the pre-edit baseline: cold-load it from gz after deleting hot.
            r.unload();
            assertTrue(Files.deleteIfExists(raw), "delete hot raw before gz cold load");
            assertFalse(Files.exists(raw));
            assertTrue(Files.isRegularFile(gz));
            StandaloneRegion.FastLoadResult loaded = r.loadFastSnapshot(gz);
            assertEquals(gz.toAbsolutePath(), loaded.source());
            assertEquals(A, loaded.aCount());
            assertEquals(1, loaded.groups());
            assertTrue(r.quiescent());
            assertEquals("SEALED", assertInstanceOf(SealQueryResult.Current.class, svc.queryAt(C, C, C)).verdict());
            assertTrue(r.world().isBarrier(wall1[0], wall1[1], wall1[2]), "gz load syncs world back to baseline");
            assertTrue(r.verify().ok());
        }
    }

    // ------------------------------------------------------------------
    // cold load from .gz after deleting the hot file
    // ------------------------------------------------------------------

    @Test
    void coldLoadFromGzAfterDeletingHotMatchesRawAndContinuesEditing(@TempDir Path dir) throws Exception {
        try (StandaloneService svc = newService()) {
            StandaloneRegion r = svc.region("r0");
            svc.buildRoom(C, C, C, SIDE);
            long[] partition = r.engine().currentPartition();
            Path raw = dir.resolve("r0.sbsnap");
            StandaloneRegion.FastDualSaveResult saved = svc.saveDual("r0", dir).get(0);
            Path gz = saved.archiveTarget();
            assertEquals(raw.toAbsolutePath().normalize(), saved.rawTarget());
            long savedRev = saved.meta().revision;
            long savedEpoch = saved.meta().epoch;
            long epochBeforeUnload = r.epoch();
            assertTrue(Files.isRegularFile(raw) && Files.isRegularFile(gz));

            // service loadSnapshot prefers the hot raw file when both exist
            r.unload();
            List<StandaloneRegion.FastLoadResult> viaServiceRaw = svc.loadSnapshot("r0", dir);
            assertEquals(1, viaServiceRaw.size());
            assertEquals(raw.toAbsolutePath().normalize(), viaServiceRaw.get(0).source());
            assertEquals(A, viaServiceRaw.get(0).aCount());
            assertArrayEquals(partition, r.engine().currentPartition(), "raw service load partition == baseline");
            assertTrue(r.quiescent());
            assertTrue(r.verify().ok());

            // delete the hot file: direct gz cold load restores the same state and partition
            r.unload();
            assertTrue(Files.deleteIfExists(raw));
            assertFalse(Files.exists(raw));
            assertTrue(Files.isRegularFile(gz));
            long epochBeforeGz = r.epoch();
            StandaloneRegion.FastLoadResult loaded = r.loadFastSnapshot(gz);
            assertEquals(gz.toAbsolutePath(), loaded.source());
            assertEquals(A, loaded.aCount());
            assertEquals(1, loaded.groups());
            assertEquals(savedRev, loaded.revision());
            assertEquals(savedEpoch, loaded.snapshotEpoch());
            assertTrue(loaded.epoch() >= epochBeforeUnload + 1, "epoch monotonic on gz load");
            assertTrue(loaded.epoch() >= epochBeforeGz + 1);
            assertEquals(savedRev, r.runtime().appliedRevision());
            assertTrue(r.loaded() && r.quiescent());
            assertArrayEquals(partition, r.engine().currentPartition(), "gz load partition == baseline");
            assertEquals("SEALED", assertInstanceOf(SealQueryResult.Current.class, svc.queryAt(C, C, C)).verdict());
            assertEquals(A, r.engine().aCount());
            assertTrue(r.world().isBarrier(C, C, C + 4), "world synced from gz-loaded map");
            assertTrue(r.verify().ok(), "verify after direct gz load");

            // Continue editing after a gz cold load: split then merge, verify, save dual again.
            assertTrue(svc.applyDirect(splitPlaneEdits(true)).accepted());
            assertTrue(r.quiescent());
            assertEquals(A - 49, r.engine().aCount());
            assertEquals(2, r.engine().activeGroups());
            SealQueryResult.Current left = assertInstanceOf(SealQueryResult.Current.class, svc.queryAt(C, C, C - 2));
            SealQueryResult.Current right = assertInstanceOf(SealQueryResult.Current.class, svc.queryAt(C, C, C + 2));
            assertEquals(147, left.groupSize());
            assertEquals(147, right.groupSize());
            assertTrue(left.groupId() != right.groupId());
            assertTrue(r.verify().ok());
            assertTrue(svc.applyDirect(splitPlaneEdits(false)).accepted());
            assertTrue(r.quiescent());
            assertEquals(A, r.engine().aCount());
            assertEquals(1, r.engine().activeGroups());
            assertTrue(r.verify().ok());

            Path raw2 = raw;
            StandaloneRegion.FastDualSaveResult saved2 = svc.saveDual("r0", dir).get(0);
            Path gz2 = saved2.archiveTarget();
            assertEquals(A, saved2.meta().aCount);
            assertEquals(1, saved2.meta().groupCount);
            assertEquals(loaded.epoch(), saved2.meta().epoch);
            assertTrue(Files.isRegularFile(raw2) && Files.isRegularFile(gz2));

            // service fallback: only the .gz remains -> loadSnapshot picks it up
            r.unload();
            assertTrue(Files.deleteIfExists(raw2));
            assertFalse(Files.exists(raw2));
            List<StandaloneRegion.FastLoadResult> viaServiceGz = svc.loadSnapshot("r0", dir);
            assertEquals(1, viaServiceGz.size());
            assertEquals(gz2.toAbsolutePath().normalize(), viaServiceGz.get(0).source());
            assertEquals(A, viaServiceGz.get(0).aCount());
            assertEquals(1, viaServiceGz.get(0).groups());
            assertTrue(r.quiescent());
            assertEquals("SEALED", assertInstanceOf(SealQueryResult.Current.class, svc.queryAt(C, C, C)).verdict());
            assertTrue(r.verify().ok());

            // direct gz load of the second pair also works after another unload
            r.unload();
            StandaloneRegion.FastLoadResult loaded2 = r.loadFastSnapshot(gz2);
            assertEquals(gz2.toAbsolutePath(), loaded2.source());
            assertEquals(A, loaded2.aCount());
            assertEquals(saved2.meta().revision, loaded2.revision());
            assertTrue(r.quiescent());
            assertEquals("SEALED", assertInstanceOf(SealQueryResult.Current.class, svc.queryAt(C, C, C)).verdict());
            assertTrue(svc.setBlock(C, C, C - 4, false).accepted());
            assertTrue(r.quiescent());
            assertEquals(A - 7, r.engine().aCount());
            assertEquals("OPEN", assertInstanceOf(SealQueryResult.Current.class, svc.queryAt(C, C, C)).verdict());
            assertTrue(r.verify().ok());
        }
    }

    // ------------------------------------------------------------------
    // failure rollback: existing pair preserved, no staging leftovers, pause released
    // ------------------------------------------------------------------

    @Test
    void failedDualSaveRollsBackWithoutTouchingExistingArchivesOrLiveState(@TempDir Path dir) throws Exception {
        try (StandaloneService svc = newService()) {
            StandaloneRegion r = svc.region("r0");
            HeadlessBridge bridge = svc.bridge();
            svc.buildRoom(C, C, C, SIDE);
            StarbeamRuntime rt = r.runtime();
            SealEngine eng = r.engine();
            long epoch = r.epoch();
            long rev = r.runtime().appliedRevision();

            // (a) target parent is a regular file: raw export fails before anything is published.
            Path blocker = dir.resolve("blocker");
            Files.writeString(blocker, "x", StandardCharsets.UTF_8);
            Path badRaw = blocker.resolve("x.sbsnap");
            assertThrows(IOException.class, () -> r.saveFastSnapshotDual(badRaw));
            assertFalse(Files.exists(badRaw));
            assertFalse(Files.exists(blocker.resolve("x.sbsnap.gz")));
            assertLoadedUnchanged(r, rt, eng, epoch, rev, A, 1, "after parent-file failure");
            assertFalse(r.isWorkerPaused(), "failed dual save must release the internal pause");
            assertEquals(0, r.workerPauseDepth());
            assertTrue(r.verify().ok());

            // (b) archive target is a directory: rejected before changing the existing raw sentinel.
            Path rawB = dir.resolve("b.sbsnap");
            Path gzB = dir.resolve("b.sbsnap.gz");
            Files.writeString(rawB, "OLD-RAW-B", StandardCharsets.UTF_8);
            Files.createDirectory(gzB);
            assertThrows(IOException.class, () -> r.saveFastSnapshotDual(rawB));
            assertEquals("OLD-RAW-B", Files.readString(rawB, StandardCharsets.UTF_8), "existing raw preserved");
            assertTrue(Files.isDirectory(gzB), "existing gz directory untouched");
            assertLoadedUnchanged(r, rt, eng, epoch, rev, A, 1, "after gz-directory failure");
            assertFalse(r.isWorkerPaused());
            assertNoDualLeftovers(dir, "after gz-directory failure");
            Files.delete(gzB);

            // (c) commit failure AFTER both staged files were built: existing raw+gz restored, temps gone.
            Path rawC = dir.resolve("c.sbsnap");
            Path gzC = dir.resolve("c.sbsnap.gz");
            Files.writeString(rawC, "OLD-RAW-C", StandardCharsets.UTF_8);
            Files.writeString(gzC, "OLD-GZ-C", StandardCharsets.UTF_8);
            Path bakBlocker = rawC.resolveSibling("c.sbsnap.dual.bak");
            Files.createDirectory(bakBlocker);
            Files.writeString(bakBlocker.resolve("keep.txt"), "block deleteIfExists on a non-empty dir",
                    StandardCharsets.UTF_8);
            long revBeforeC = rt.appliedRevision();
            assertThrows(IOException.class, () -> r.saveFastSnapshotDual(rawC));
            assertEquals("OLD-RAW-C", Files.readString(rawC, StandardCharsets.UTF_8),
                    "pre-existing raw restored/untouched after commit failure");
            assertEquals("OLD-GZ-C", Files.readString(gzC, StandardCharsets.UTF_8),
                    "pre-existing gz restored/untouched after commit failure");
            assertFalse(Files.exists(rawC.resolveSibling("c.sbsnap.dual.tmp")), "raw staging cleaned");
            assertFalse(Files.exists(gzC.resolveSibling("c.sbsnap.gz.dual.tmp")), "gz staging cleaned");
            assertTrue(Files.isDirectory(bakBlocker), "blocker directory itself left alone");
            assertLoadedUnchanged(r, rt, eng, epoch, revBeforeC, A, 1, "after commit failure");
            assertFalse(r.isWorkerPaused());
            assertTrue(r.verify().ok());
            // remove blocker: the same targets now save as a consistent pair and gz reloads.
            Files.delete(bakBlocker.resolve("keep.txt"));
            Files.delete(bakBlocker);
            StandaloneRegion.FastDualSaveResult okC = r.saveFastSnapshotDual(rawC);
            assertTrue(Files.size(rawC) > 0 && Files.size(gzC) > 0);
            assertEquals(Files.size(rawC), okC.rawBytes());
            assertTrue(Files.size(gzC) > 0);
            assertNoDualLeftovers(dir, "after recovered dual save");

            // (d) failure while user-paused with a queued edit: pause depth + backlog stay frozen.
            r.pauseWorker();
            r.pauseWorker();
            assertTrue(svc.eventEdit(C, C, C + 4, false));
            assertTrue(bridge.tick());
            assertTrue(bridge.isEmpty());
            long appliedBefore = rt.appliedRevision();
            long acceptedAfterTick = rt.acceptedRevision();
            assertTrue(acceptedAfterTick > appliedBefore);
            Path rawD = dir.resolve("d.sbsnap");
            Path gzD = dir.resolve("d.sbsnap.gz");
            Files.writeString(rawD, "OLD-RAW-D", StandardCharsets.UTF_8);
            Files.createDirectory(gzD);
            assertThrows(IOException.class, () -> r.saveFastSnapshotDual(rawD));
            assertEquals("OLD-RAW-D", Files.readString(rawD, StandardCharsets.UTF_8));
            assertTrue(r.isWorkerPaused());
            assertEquals(2, r.workerPauseDepth(), "two user pauses remain after failed internal pause");
            assertEquals(appliedBefore, rt.appliedRevision(), "failed dual save did not consume the queue");
            assertEquals(acceptedAfterTick, rt.acceptedRevision());
            assertFalse(r.quiescent());
            Files.delete(gzD);
            r.resumeWorker();
            r.resumeWorker();
            assertFalse(r.isWorkerPaused());
            assertEquals(0, r.workerPauseDepth());
            assertTrue(bridge.drain(5000) >= 0);
            assertTrue(r.quiescent());
            assertEquals("OPEN", assertInstanceOf(SealQueryResult.Current.class, svc.queryAt(C, C, C)).verdict());
            assertEquals(A - 7, r.engine().aCount());
            assertTrue(r.verify().ok());
        }
    }

    // ------------------------------------------------------------------
    // gzip corruption / wrong metadata is rejected without changing state
    // ------------------------------------------------------------------

    @Test
    void corruptOrMismatchedGzipIsRejectedWithoutChangingCurrentState(@TempDir Path dir) throws Exception {
        try (StandaloneService svc = newService()) {
            StandaloneRegion r = svc.region("r0");
            svc.buildRoom(C, C, C, SIDE);
            Path raw = dir.resolve("good.sbsnap");
            Path gz = r.saveFastSnapshotDual(raw).archiveTarget();
            byte[] gzBytes = Files.readAllBytes(gz);

            // Diverge live state from the snapshot.
            assertTrue(svc.setBlock(C, C, C + 4, false).accepted());
            assertTrue(r.quiescent());
            StarbeamRuntime rt = r.runtime();
            SealEngine eng = r.engine();
            long epoch = r.epoch();
            long rev = rt.appliedRevision();
            assertEquals(A - 7, eng.aCount());

            // junk / truncated / bit-flipped gzip files are all rejected and leave live state untouched.
            Path junk = dir.resolve("junk.sbsnap.gz");
            Files.writeString(junk, "not a gzip snapshot", StandardCharsets.UTF_8);
            assertThrows(IOException.class, () -> r.loadFastSnapshot(junk));
            Path truncated = dir.resolve("truncated.sbsnap.gz");
            Files.write(truncated, Arrays.copyOf(gzBytes, gzBytes.length / 2));
            assertThrows(IOException.class, () -> r.loadFastSnapshot(truncated));
            Path flipped = dir.resolve("flipped.sbsnap.gz");
            byte[] bad = gzBytes.clone();
            bad[bad.length / 2] ^= 0x40;
            Files.write(flipped, bad);
            assertThrows(IOException.class, () -> r.loadFastSnapshot(flipped));

            // gzip of a raw snapshot with mismatched metadata is rejected by the header validation.
            dev.starbeam.engine.FastSnapshot.Meta wrong = new dev.starbeam.engine.FastSnapshot.Meta();
            wrong.world = "other-world";
            wrong.originX = r.originX();
            wrong.originY = r.originY();
            wrong.originZ = r.originZ();
            wrong.sizeX = r.sizeX();
            wrong.sizeY = r.sizeY();
            wrong.sizeZ = r.sizeZ();
            wrong.revision = rev;
            wrong.epoch = epoch;
            wrong.policy = r.policyVersion();
            wrong.island = "-";
            Path wrongRaw = dir.resolve("wrong-world.sbsnap");
            eng.exportFastSnapshot(wrongRaw, wrong);
            Path wrongGz = dir.resolve("wrong-world.sbsnap.gz");
            FastSnapshot.gzipFile(wrongRaw, wrongGz);
            IllegalArgumentException wex = assertThrows(IllegalArgumentException.class,
                    () -> r.loadFastSnapshot(wrongGz));
            assertTrue(wex.getMessage().contains("world"), wex.getMessage());

            // None of the failed gz loads changed live state, world edit or quiescence.
            assertLoadedUnchanged(r, rt, eng, epoch, rev, A - 7, 1, "after rejected gzip loads");
            assertEquals("OPEN", assertInstanceOf(SealQueryResult.Current.class, svc.queryAt(C, C, C)).verdict());
            assertFalse(r.world().isBarrier(C, C, C + 4), "world edit not rolled back by failed gz loads");
            assertTrue(r.verify().ok());

            // The valid gzip still cold-loads correctly and restores the saved baseline.
            StandaloneRegion.FastLoadResult loaded = r.loadFastSnapshot(gz);
            assertEquals(gz.toAbsolutePath(), loaded.source());
            assertEquals(A, loaded.aCount());
            assertEquals(1, loaded.groups());
            assertTrue(loaded.epoch() >= epoch + 1, "epoch monotonic");
            assertTrue(r.quiescent());
            assertEquals("SEALED", assertInstanceOf(SealQueryResult.Current.class, svc.queryAt(C, C, C)).verdict());
            assertTrue(r.world().isBarrier(C, C, C + 4), "world restored from gz snapshot");
            assertTrue(r.verify().ok());
        }
    }

    // ------------------------------------------------------------------
    // service dual API, hot-only compatibility, gz fallback for all regions
    // ------------------------------------------------------------------

    @Test
    void serviceDualApiCoversAllRegionsAndFallsBackToGzip(@TempDir Path dir) throws Exception {
        VirtualWorld world = VirtualWorld.cube("multi", 32);
        try (StandaloneService svc = StandaloneService.grid(world, 2, 1, 1, 64, 5000L, 0L)) {
            assertTrue(svc.buildRoom(8, 8, 8, 5).accepted());
            assertTrue(svc.buildRoom(24, 8, 8, 5).accepted());
            StandaloneRegion a = svc.region("r0_0_0");
            StandaloneRegion b = svc.region("r1_0_0");
            assertEquals(27, a.engine().aCount());
            assertEquals(27, b.engine().aCount());

            // hot-only save keeps its existing behavior: two .sbsnap files, no .gz siblings.
            Path hotDir = dir.resolve("hot");
            List<StandaloneRegion.FastSaveResult> hot = svc.saveSnapshot("all", hotDir);
            assertEquals(2, hot.size());
            assertArrayEquals(new String[]{"r0_0_0.sbsnap", "r1_0_0.sbsnap"}, fileNames(hotDir));
            assertTrue(a.loaded() && b.loaded());

            // dual save for all: four files, both regions still loaded.
            Path dualDir = dir.resolve("dual");
            List<StandaloneRegion.FastDualSaveResult> dual = svc.saveDual("all", dualDir);
            assertEquals(2, dual.size());
            assertArrayEquals(new String[]{"r0_0_0.sbsnap", "r0_0_0.sbsnap.gz", "r1_0_0.sbsnap", "r1_0_0.sbsnap.gz"},
                    fileNames(dualDir));
            for (StandaloneRegion.FastDualSaveResult res : dual) {
                assertTrue(res.rawBytes() > 0 && res.archiveBytes() > 0);
                assertEquals(Files.size(res.rawTarget()), res.rawBytes());
                assertEquals(Files.size(res.archiveTarget()), res.archiveBytes());
                assertEquals(27, res.meta().aCount);
                assertEquals(1, res.meta().groupCount);
            }
            assertEquals(2, svc.loadedRegionIds().size(), "dual save keeps both regions loaded");
            assertTrue(a.quiescent() && b.quiescent());

            // alias saveSnapshotDual for one region writes only that region's pair.
            Path oneDir = dir.resolve("one");
            List<StandaloneRegion.FastDualSaveResult> one = svc.saveSnapshotDual("r0_0_0", oneDir);
            assertEquals(1, one.size());
            assertArrayEquals(new String[]{"r0_0_0.sbsnap", "r0_0_0.sbsnap.gz"}, fileNames(oneDir));
            assertEquals("r0_0_0", one.get(0).regionId());

            // loadSnapshot prefers raw when both exist.
            svc.unload("all");
            List<StandaloneRegion.FastLoadResult> rawLoads = svc.loadSnapshot("all", dualDir);
            assertEquals(2, rawLoads.size());
            for (StandaloneRegion.FastLoadResult r : rawLoads) {
                assertTrue(r.source().getFileName().toString().endsWith(".sbsnap"), "raw preferred: " + r.source());
            }
            assertTrue(a.quiescent() && b.quiescent());
            assertEquals(27, a.engine().aCount());
            assertEquals(27, b.engine().aCount());
            assertTrue(a.verify().ok() && b.verify().ok());
            assertEquals("SEALED", assertInstanceOf(SealQueryResult.Current.class, svc.queryAt(8, 8, 8)).verdict());
            assertEquals("SEALED", assertInstanceOf(SealQueryResult.Current.class, svc.queryAt(24, 8, 8)).verdict());

            // delete both hot files: loadSnapshot falls back to the .gz archives for all regions.
            svc.unload("all");
            assertTrue(Files.deleteIfExists(dualDir.resolve("r0_0_0.sbsnap")));
            assertTrue(Files.deleteIfExists(dualDir.resolve("r1_0_0.sbsnap")));
            List<StandaloneRegion.FastLoadResult> gzLoads = svc.loadSnapshot("all", dualDir);
            assertEquals(2, gzLoads.size());
            for (StandaloneRegion.FastLoadResult r : gzLoads) {
                assertTrue(r.source().getFileName().toString().endsWith(".gz"), "gz fallback: " + r.source());
            }
            assertEquals(27, a.engine().aCount());
            assertEquals(27, b.engine().aCount());
            assertTrue(a.quiescent() && b.quiescent());
            assertTrue(a.verify().ok() && b.verify().ok());
            assertEquals("SEALED", assertInstanceOf(SealQueryResult.Current.class, svc.queryAt(8, 8, 8)).verdict());
            assertEquals("SEALED", assertInstanceOf(SealQueryResult.Current.class, svc.queryAt(24, 8, 8)).verdict());

            // saveSnapshotAndUnloadDual: dual save first, then pure unload; hot can be deleted, gz reloads all.
            Path sauDir = dir.resolve("sau");
            List<StandaloneRegion.FastDualSaveResult> sau = svc.saveSnapshotAndUnloadDual("all", sauDir);
            assertEquals(2, sau.size());
            assertTrue(svc.loadedRegionIds().isEmpty(), "dual save-and-unload releases both runtimes");
            assertArrayEquals(new String[]{"r0_0_0.sbsnap", "r0_0_0.sbsnap.gz", "r1_0_0.sbsnap", "r1_0_0.sbsnap.gz"},
                    fileNames(sauDir));
            assertTrue(Files.deleteIfExists(sauDir.resolve("r0_0_0.sbsnap")));
            assertTrue(Files.deleteIfExists(sauDir.resolve("r1_0_0.sbsnap")));
            List<StandaloneRegion.FastLoadResult> fromGz = svc.loadSnapshot("all", sauDir);
            assertEquals(2, fromGz.size());
            for (StandaloneRegion.FastLoadResult r : fromGz) {
                assertTrue(r.source().getFileName().toString().endsWith(".gz"), "gz fallback: " + r.source());
            }
            assertEquals(27, a.engine().aCount());
            assertEquals(27, b.engine().aCount());
            assertTrue(a.verify().ok() && b.verify().ok());

            // alias saveDualAndUnload writes both forms and releases; reload from raw works.
            Path daluDir = dir.resolve("dalu");
            assertEquals(2, svc.saveDualAndUnload("all", daluDir).size());
            assertTrue(svc.loadedRegionIds().isEmpty());
            assertTrue(Files.isRegularFile(daluDir.resolve("r0_0_0.sbsnap.gz")));
            assertTrue(Files.isRegularFile(daluDir.resolve("r1_0_0.sbsnap.gz")));
            assertEquals(2, svc.loadSnapshot("all", daluDir).size());
            assertEquals(27, a.engine().aCount());
            assertEquals("SEALED", assertInstanceOf(SealQueryResult.Current.class, svc.queryAt(8, 8, 8)).verdict());

            // missing both forms: rejected before touching any loaded region.
            svc.unload("all");
            Path emptyDir = dir.resolve("empty");
            Files.createDirectories(emptyDir);
            IOException mex = assertThrows(IOException.class, () -> svc.loadSnapshot("all", emptyDir));
            assertTrue(mex.getMessage().contains("no fast snapshot"), mex.getMessage());
            assertTrue(mex.getMessage().contains(".sbsnap.gz"), mex.getMessage());
            assertTrue(svc.loadedRegionIds().isEmpty(), "missing sources do not load anything");
            assertEquals(2, svc.loadSnapshot("all", dualDir).size());
            assertTrue(a.quiescent() && b.quiescent());
        }
    }
}
