package dev.starbeam.paper;

import dev.starbeam.engine.FastSnapshot;
import dev.starbeam.engine.SealEngine;
import dev.starbeam.engine.SealEngine.EngineChange;
import dev.starbeam.engine.runtime.SealQueryResult;
import dev.starbeam.engine.runtime.StarbeamRuntime;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.util.List;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicLong;
import java.util.concurrent.atomic.AtomicReference;
import java.util.stream.Stream;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Lifecycle contract of {@link RegionService} with the self-contained fast snapshot:
 * non-destructive save (revision/engine unchanged, user pause preserved, edits queued while the
 * save pause is held), failure recovery, fast-snapshot cold load (no world scan, no baseline
 * fallback) and fallback on corruption/policy mismatch.
 */
class RegionFastLifecycleTest {
    @TempDir
    Path tmp;
    PaperTestHarness h;

    @BeforeEach
    void setUp() throws Exception {
        h = new PaperTestHarness(tmp);
    }

    @AfterEach
    void tearDown() {
        h.close();
    }

    static DomainConfig config() {
        DomainConfig cfg = new DomainConfig();
        cfg.world = "test_world";
        cfg.originX = 0;
        cfg.originY = 0;
        cfg.originZ = 0;
        cfg.autoOrigin = false;
        cfg.scanCenterX = 16;
        cfg.scanCenterY = 8;
        cfg.scanCenterZ = 16;
        cfg.scanRadius = 16;
        cfg.scanMinY = 0;
        cfg.scanMaxY = 15;
        cfg.testX = 16;
        cfg.testY = 8;
        cfg.testZ = 16;
        cfg.domainSizeX = 32;
        cfg.domainSizeY = 16;
        cfg.domainSizeZ = 32;
        cfg.policyMode = "passable-list";
        cfg.archiveEnabled = true;
        cfg.archiveDirectory = "group-archive";
        cfg.sbmFile = "starmap/domain.sbm";
        cfg.sbmDeflate = false;
        cfg.sbmWarmLoad = false;
        cfg.autoAudit = false;
        cfg.logBatches = false;
        cfg.runtimeQueueCapacity = 64;
        cfg.trackPlayer = "";
        return cfg;
    }

    private RegionService newRegion(DomainConfig cfg) {
        RegionService rs = new RegionService(h.plugin, cfg, new BentoBoxHook());
        assertTrue(rs.init(), "region init should succeed");
        return rs;
    }

    /** 5x5x5 shell at (16,8,16): A=27, one group. */
    private static void buildRoom(RegionService rs) {
        rs.buildRoom5(16, 8, 16);
        assertTrue(rs.awaitQuiescent(5000), "room build should settle");
        assertEquals(27, rs.engine().aCount());
        assertEquals(1, rs.engine().activeGroups());
    }

    /** second structure at (8,8,16): two rooms, A=18, two groups. */
    private static void buildTwoRooms(RegionService rs) {
        rs.buildTwoRooms(8, 8, 16);
        assertTrue(rs.awaitQuiescent(5000), "two-room build should settle");
    }

    private static void openRoomWall(RegionService rs) {
        rs.setSingleBlock(14, 8, 16, org.bukkit.Material.AIR);
        assertTrue(rs.awaitQuiescent(5000), "wall open should settle");
    }

    private static List<String> filesUnder(Path root) throws Exception {
        try (Stream<Path> walk = Files.walk(root)) {
            return walk.filter(Files::isRegularFile)
                    .map(p -> root.relativize(p).toString().replace('\\', '/'))
                    .sorted()
                    .toList();
        }
    }

    @Test
    void fastSnapshotPathIsStableAndUniquePerRegionBinding() {
        DomainConfig cfg = config();
        RegionService rs = newRegion(cfg);
        assertEquals(h.dataFolder.resolve("starmap/domain.sbsnap").toAbsolutePath().normalize(),
                rs.fastSnapshotFile());
        assertEquals(rs.sbmFile().getParent(), rs.fastSnapshotFile().getParent(),
                "fast snapshot must live next to the region's .sbm file");
        assertFalse(rs.fastSnapshotFile().getFileName().toString().endsWith(".sbm"));
        assertEquals(rs.fastSnapshotFile().resolveSibling("domain.sbsnap.gz"), rs.fastSnapshotArchiveFile(),
                "compressed archive is the hot path plus .gz in the same directory");
        assertEquals(h.dataFolder.resolve("starmap/domain.sbsnap.gz").toAbsolutePath().normalize(),
                RegionService.resolveFastSnapshotArchiveFile(h.plugin, cfg));

        DomainConfig regionCfg = cfg.copyForRegion("spawn", 0, 0, 0, 32, 16, 32, 16, 8, 16);
        assertEquals(h.dataFolder.resolve("starmap/regions/spawn/domain.sbsnap").toAbsolutePath().normalize(),
                RegionService.resolveFastSnapshotFile(h.plugin, regionCfg));
        DomainConfig arenaCfg = cfg.copyForRegion("arena", 64, 0, 0, 32, 16, 32, 80, 8, 16);
        assertEquals(h.dataFolder.resolve("starmap/regions/arena/domain.sbsnap").toAbsolutePath().normalize(),
                RegionService.resolveFastSnapshotFile(h.plugin, arenaCfg));
        assertEquals(h.dataFolder.resolve("starmap/regions/spawn/domain.sbsnap.gz").toAbsolutePath().normalize(),
                RegionService.resolveFastSnapshotArchiveFile(h.plugin, regionCfg));
        assertEquals(h.dataFolder.resolve("starmap/regions/arena/domain.sbsnap.gz").toAbsolutePath().normalize(),
                RegionService.resolveFastSnapshotArchiveFile(h.plugin, arenaCfg));
        assertFalse(RegionService.resolveFastSnapshotFile(h.plugin, regionCfg)
                .equals(RegionService.resolveFastSnapshotFile(h.plugin, arenaCfg)));
    }

    @Test
    void saveIsNonDestructiveKeepsLoadedQueriesAndHeadlessSnapshotData() throws Exception {
        RegionService rs = newRegion(config());
        buildRoom(rs);
        buildTwoRooms(rs);
        assertEquals(45, rs.engine().aCount());
        assertEquals(3, rs.engine().activeGroups());

        SealEngine engineBefore = rs.engine();
        long engineRevBefore = engineBefore.revision();
        long revBefore = rs.runtime().appliedRevision();
        StarbeamRuntime.PublishedState pubBefore = rs.runtime().published();
        List<String> queryBefore = rs.describePoint(16, 8, 16);
        String rawBefore = rs.engine().statsLine();

        RegionService.FastSaveResult result = rs.saveFastSnapshot();
        assertTrue(result.saved(), result.describe());
        assertTrue(result.bytes() > 0);
        assertTrue(result.millis() >= 0);
        assertEquals(revBefore, result.revision());
        assertEquals(pubBefore.epoch(), result.epoch());
        assertTrue(Files.isRegularFile(rs.fastSnapshotFile()));
        assertEquals(Files.size(rs.fastSnapshotFile()), result.bytes());
        assertEquals(Files.size(rs.fastSnapshotFile()), rs.lastSaveBytes());
        assertEquals(result.millis(), rs.lastSaveMillis());

        // In-memory state is untouched and the region remains loaded and queryable.
        assertTrue(rs.ready());
        assertSame(engineBefore, rs.engine());
        assertEquals(engineRevBefore, rs.engine().revision(), "save must not bump the engine revision");
        assertEquals(revBefore, rs.runtime().appliedRevision());
        assertSame(pubBefore, rs.runtime().published());
        assertFalse(rs.runtime().isWorkerPaused());
        assertEquals(0, rs.runtime().workerPauseDepth());
        assertEquals(45, rs.engine().aCount());
        assertEquals(3, rs.engine().activeGroups());
        assertEquals(rawBefore, rs.engine().statsLine());
        assertEquals(queryBefore, rs.describePoint(16, 8, 16));
        assertTrue(rs.auditDeep());

        // The save path writes only the fast snapshot, not the legacy archives.
        assertFalse(Files.exists(rs.sbmFile()), "saveFastSnapshot must be save-only (no .sbm)");
        assertFalse(Files.exists(rs.archiveFile().toPath()), "saveFastSnapshot must not write the group archive");
        assertFalse(Files.exists(rs.fastSnapshotArchiveFile()),
                "the hot-only primitive must not create/update the gzip archive");

        // Header metadata is consistent with the published state and region binding.
        FastSnapshot.Meta meta = SealEngine.readFastSnapshotMeta(rs.fastSnapshotFile());
        assertEquals("test_world", meta.world);
        assertEquals(0, meta.originX);
        assertEquals(0, meta.originY);
        assertEquals(0, meta.originZ);
        assertEquals(32, meta.sizeX);
        assertEquals(16, meta.sizeY);
        assertEquals(32, meta.sizeZ);
        assertEquals(revBefore, meta.revision);
        assertEquals(pubBefore.epoch(), meta.epoch);
        assertEquals(rs.policyVersion(), meta.policy);
        assertEquals(45, meta.aCount);
        assertEquals(3, meta.groupCount);

        // The snapshot can be read back as a complete engine (A/groups/query) with no world.
        FastSnapshot.Loaded loaded = SealEngine.readFastSnapshot(rs.fastSnapshotFile());
        assertEquals(45, loaded.engine().aCount());
        assertEquals(3, loaded.engine().activeGroups());
        assertEquals(revBefore, loaded.engine().revision(), "fast-loaded engine revision equals snapshot revision");
        assertTrue(loaded.engine().verify().ok);
        assertTrue(loaded.engine().map().isBarrier(14, 8, 16));
    }

    @Test
    void saveUnderUserPauseKeepsPauseAndQueuedEditAppliesAfterResume() throws Exception {
        RegionService rs = newRegion(config());
        buildRoom(rs);
        StarbeamRuntime rt = rs.runtime();
        long appliedBefore = rt.appliedRevision();

        rt.pauseWorker(); // user pause (reference-counted)
        assertEquals(1, rt.workerPauseDepth());
        StarbeamRuntime.SubmitResult queued = rt.submitChanges(List.of(EngineChange.passable(14, 8, 16)));
        assertEquals(StarbeamRuntime.SubmitStatus.ACCEPTED, queued.status);
        assertEquals(appliedBefore + 1, queued.revision);
        assertEquals(appliedBefore, rt.appliedRevision(), "queued edit must not be applied before the save");

        RegionService.FastSaveResult result = rs.saveFastSnapshot();
        assertTrue(result.saved(), result.describe());
        assertEquals(appliedBefore, result.revision(), "snapshot must capture only the applied revision");
        assertTrue(rt.isWorkerPaused(), "internal save pause must not clear the user pause");
        assertEquals(1, rt.workerPauseDepth(), "save must balance its internal pause reference");
        assertEquals(appliedBefore, rt.appliedRevision());
        assertTrue(rs.engine().map().isBarrier(14, 8, 16), "queued edit must not be in the snapshot");
        FastSnapshot.Meta meta = SealEngine.readFastSnapshotMeta(rs.fastSnapshotFile());
        assertEquals(appliedBefore, meta.revision);

        rt.resumeWorker();
        assertFalse(rt.isWorkerPaused());
        assertEquals(0, rt.workerPauseDepth());
        assertTrue(rs.awaitQuiescent(5000));
        assertEquals(appliedBefore + 1, rt.appliedRevision());
        assertFalse(rs.engine().map().isBarrier(14, 8, 16));
        assertEquals(24, rs.engine().aCount());
        SealQueryResult.Current q = assertInstanceOf(SealQueryResult.Current.class,
                rt.tryCurrent(dev.starbeam.engine.BinaryStarMap.pack(16, 8, 16)));
        assertEquals("OPEN", q.verdict());
    }

    @Test
    void editQueuedDuringSaveIsNotInSnapshotAndAppliesAfterResume() throws Exception {
        RegionService rs = newRegion(config());
        buildRoom(rs);
        StarbeamRuntime rt = rs.runtime();
        long appliedBefore = rt.appliedRevision();
        AtomicReference<StarbeamRuntime.SubmitResult> submitted = new AtomicReference<>();
        AtomicLong appliedInsideHook = new AtomicLong(-1);
        AtomicInteger depthInsideHook = new AtomicInteger(-1);
        rs.setFastSnapshotPauseHook(() -> {
            appliedInsideHook.set(rt.appliedRevision());
            depthInsideHook.set(rt.workerPauseDepth());
            // Direct runtime submission bypasses RegionService's monitor: it is accepted into the
            // queue while the save pause is held and must wait for resume.
            submitted.set(rt.submitChanges(List.of(EngineChange.passable(14, 8, 16))));
        });
        RegionService.FastSaveResult result;
        try {
            result = rs.saveFastSnapshot();
        } finally {
            rs.setFastSnapshotPauseHook(null);
        }
        assertTrue(result.saved(), result.describe());
        assertTrue(depthInsideHook.get() >= 1, "hook must observe the internal pause");
        assertEquals(appliedBefore, appliedInsideHook.get());
        assertEquals(StarbeamRuntime.SubmitStatus.ACCEPTED, submitted.get().status);
        assertEquals(appliedBefore + 1, submitted.get().revision);
        assertEquals(appliedBefore, result.revision(), "save must capture the pre-edit applied revision");

        // Live state after resume: the queued edit applied.
        assertTrue(rs.awaitQuiescent(5000));
        assertEquals(appliedBefore + 1, rt.appliedRevision());
        assertFalse(rs.engine().map().isBarrier(14, 8, 16));
        assertEquals(24, rs.engine().aCount());

        // The saved snapshot still contains the pre-edit state.
        FastSnapshot.Loaded snap = SealEngine.readFastSnapshot(rs.fastSnapshotFile());
        assertEquals(appliedBefore, snap.meta().revision);
        assertEquals(27, snap.engine().aCount());
        assertTrue(snap.engine().map().isBarrier(14, 8, 16));
    }

    @Test
    void failedSaveRestoresQueueAndKeepsRegionLoaded() throws Exception {
        RegionService rs = newRegion(config());
        buildRoom(rs);
        StarbeamRuntime rt = rs.runtime();
        long appliedBefore = rt.appliedRevision();
        Path target = rs.fastSnapshotFile();
        Files.createDirectories(target);
        Files.writeString(target.resolve("keep.txt"), "not a snapshot", StandardCharsets.UTF_8);

        AtomicReference<StarbeamRuntime.SubmitResult> submitted = new AtomicReference<>();
        rs.setFastSnapshotPauseHook(() -> submitted.set(rt.submitChanges(List.of(EngineChange.passable(14, 8, 16)))));
        RegionService.FastSaveResult result;
        try {
            result = rs.saveFastSnapshot();
        } finally {
            rs.setFastSnapshotPauseHook(null);
        }
        assertFalse(result.saved(), "moving over a non-empty directory must fail");
        assertNotNull(result.error());
        assertTrue(Files.isDirectory(target), "failed atomic save must not replace the target directory");
        assertFalse(Files.exists(target.resolveSibling(target.getFileName() + ".tmp")),
                "failed save must clean its temp sibling");
        assertTrue(rs.ready(), "failed save must leave the region loaded");
        assertSame(rt, rs.runtime());
        assertFalse(rt.isWorkerPaused(), "failed save must release its internal pause");
        assertEquals(0, rt.workerPauseDepth());
        assertEquals(StarbeamRuntime.SubmitStatus.ACCEPTED, submitted.get().status);
        assertTrue(rs.awaitQuiescent(5000), "queued edit must drain after a failed save");
        assertEquals(appliedBefore + 1, rt.appliedRevision());
        assertEquals(24, rs.engine().aCount());
    }

    @Test
    void saveThenContinueEditingSplitsAndMergesGroups() {
        RegionService rs = newRegion(config());
        buildRoom(rs);
        assertTrue(rs.saveFastSnapshot().saved());
        assertTrue(rs.ready());

        // Insert a full inner wall at x=16 through the 3x3x3 interior: 27 A / 1 group -> 18 A / 2 groups.
        for (int y = 7; y <= 9; y++) {
            for (int z = 15; z <= 17; z++) {
                rs.setSingleBlock(16, y, z, org.bukkit.Material.STONE);
            }
        }
        assertTrue(rs.awaitQuiescent(5000));
        assertEquals(18, rs.engine().aCount());
        assertEquals(2, rs.engine().activeGroups());
        assertTrue(rs.auditDeep());

        // Remove the wall again: the two groups merge back to A=27 / 1 group.
        for (int y = 7; y <= 9; y++) {
            for (int z = 15; z <= 17; z++) {
                rs.setSingleBlock(16, y, z, org.bukkit.Material.AIR);
            }
        }
        assertTrue(rs.awaitQuiescent(5000));
        assertEquals(27, rs.engine().aCount());
        assertEquals(1, rs.engine().activeGroups());
        assertTrue(rs.auditDeep());
    }

    @Test
    void coldLoadUsesFastSnapshotWithoutWorldDegradedFallback() {
        DomainConfig cfg = config();
        RegionService first = newRegion(cfg);
        buildRoom(first);
        buildTwoRooms(first);
        long rev = first.runtime().appliedRevision();
        long epoch = first.runtime().epoch();
        assertEquals(45, first.engine().aCount());
        assertEquals(3, first.engine().activeGroups());
        assertTrue(first.saveFastSnapshot().saved());

        // Wipe the world: a baseline fallback would now produce an empty map (A=0). The fast
        // snapshot must restore the full state without consulting the world.
        h.clearWorld();

        RegionService second = newRegion(cfg);
        assertEquals("fast-snapshot", second.lastBuild());
        assertEquals("raw", second.fastLoadSource());
        assertTrue(second.ready());
        assertTrue(second.fastLoadMillis() >= 0, "fast load timing must be recorded");
        assertTrue(second.lastLoadMillis() >= 0);
        assertEquals(45, second.engine().aCount(), "state must come from the snapshot, not the wiped world");
        assertEquals(3, second.engine().activeGroups());
        assertEquals(rev, second.engine().revision());
        assertEquals(rev, second.runtime().appliedRevision());
        assertEquals(epoch, second.runtime().epoch(), "snapshot epoch must be adopted");
        assertEquals(second.runtime().published().engine(), second.engine());
        assertTrue(second.quiescent());
        assertTrue(second.auditDeep());

        // Queries and edits continue to work after the fast cold load.
        List<String> query = second.describePoint(16, 8, 16);
        assertTrue(String.join("\n", query).contains("SEALED"),
                "expected a fresh SEALED answer after load: " + query);
        second.setSingleBlock(16, 8, 16, org.bukkit.Material.STONE);
        assertTrue(second.awaitQuiescent(5000));
        assertEquals(44, second.engine().aCount(), "making the room centre a barrier removes one A cell (45-1)");
        second.setSingleBlock(16, 8, 16, org.bukkit.Material.AIR);
        assertTrue(second.awaitQuiescent(5000));
        assertEquals(45, second.engine().aCount());
    }

    @Test
    void corruptSnapshotFallsBackToBaselineAndIsInvalidated() throws Exception {
        DomainConfig cfg = config();
        RegionService first = newRegion(cfg);
        buildRoom(first);
        assertTrue(first.saveFastSnapshot().saved());
        Files.writeString(first.fastSnapshotFile(), "garbage not a snapshot", StandardCharsets.UTF_8);

        RegionService second = newRegion(cfg);
        assertEquals("baseline", second.lastBuild());
        assertEquals(-1L, second.fastLoadMillis());
        assertEquals(27, second.engine().aCount(),
                "corrupt snapshot falls back to a world scan (the fake world still contains the room)");
        assertTrue(second.ready());
        // Rebuilding the baseline invalidates the stale/corrupt snapshot.
        assertFalse(Files.exists(first.fastSnapshotFile()));
    }

    @Test
    void policyMismatchFallsBackToBaseline() {
        DomainConfig cfg = config();
        RegionService first = newRegion(cfg);
        buildRoom(first);
        assertTrue(first.saveFastSnapshot().saved());
        assertEquals(27, first.engine().aCount());

        DomainConfig other = config();
        other.policyMode = "barrier-list"; // empty barrier list => everything passable: no A, policy differs
        RegionService second = newRegion(other);
        assertEquals("baseline", second.lastBuild());
        assertEquals(0, second.engine().aCount());
        assertEquals(other.policyVersion(), second.runtime().policyVersion());
        assertFalse(Files.exists(first.fastSnapshotFile()), "mismatched snapshot is invalidated by baseline rebuild");
    }

    @Test
    void legacySbmWarmLoadStillWorksAndMigratesToFastSnapshot() throws Exception {
        DomainConfig cfg = config();
        RegionService first = newRegion(cfg);
        buildRoom(first);
        String saved = first.saveSbm();
        assertTrue(saved.contains("sbm v2 saved"), saved);
        assertTrue(Files.isRegularFile(first.sbmFile()));
        assertFalse(Files.exists(first.fastSnapshotFile()));

        cfg.sbmWarmLoad = true;
        RegionService warm = newRegion(cfg);
        assertEquals("sbm-warm-load", warm.lastBuild(), "missing fast snapshot must fall back to .sbm warm-load");
        assertEquals(27, warm.engine().aCount());
        assertTrue(Files.isRegularFile(warm.fastSnapshotFile()),
                "a successful .sbm warm-load must migrate to a fast snapshot for the next cold load");
        assertTrue(Files.isRegularFile(warm.fastSnapshotArchiveFile()),
                "warm-load migration must write the dual archive as well");

        RegionService fast = newRegion(cfg);
        assertEquals("fast-snapshot", fast.lastBuild(), "migrated snapshot must win over .sbm warm-load");
        assertEquals(27, fast.engine().aCount());
        assertEquals(1, fast.engine().activeGroups());
        assertEquals(warm.runtime().appliedRevision(), fast.runtime().appliedRevision());
        assertEquals(warm.runtime().epoch(), fast.runtime().epoch());
    }

    @Test
    void legacyArchiveAndSbmLoadPathsStillWorkAndRefreshFastSnapshot() throws Exception {
        DomainConfig cfg = config();
        RegionService rs = newRegion(cfg);
        buildRoom(rs);
        assertTrue(rs.saveArchive().contains("group archive saved"));
        assertTrue(rs.loadArchive().contains("archive loaded"));
        assertEquals(27, rs.engine().aCount());
        assertTrue(Files.isRegularFile(rs.fastSnapshotFile()),
                "loadArchive must refresh the fast snapshot to keep it aligned with the loaded state");
        assertTrue(Files.isRegularFile(rs.fastSnapshotArchiveFile()),
                "loadArchive must refresh the dual gzip archive too");

        assertTrue(rs.saveSbm().contains("sbm v2 saved"));
        assertTrue(rs.loadSbm().contains("sbm loaded"));
        assertEquals(27, rs.engine().aCount());
        assertTrue(Files.isRegularFile(rs.fastSnapshotFile()));
        assertTrue(Files.isRegularFile(rs.fastSnapshotArchiveFile()));
        assertTrue(rs.ready());
        assertFalse(rs.runtime().isWorkerPaused());
        assertEquals(0, rs.runtime().workerPauseDepth());

        RegionService cold = newRegion(cfg);
        assertEquals("fast-snapshot", cold.lastBuild());
        assertEquals(27, cold.engine().aCount());
        assertEquals(1, cold.engine().activeGroups());
        assertEquals(rs.runtime().appliedRevision(), cold.runtime().appliedRevision());
        assertEquals(rs.runtime().epoch(), cold.runtime().epoch());
    }

    @Test
    void rebuiltEpochNeverRegressesAndSnapshotEpochIsKept() {
        DomainConfig cfg = config();
        RegionService first = newRegion(cfg);
        buildRoom(first);
        long savedEpoch = first.runtime().epoch();
        assertTrue(first.saveFastSnapshot().saved());
        assertEquals(savedEpoch, first.runtime().epoch());

        RegionService second = newRegion(cfg);
        assertEquals("fast-snapshot", second.lastBuild());
        assertEquals(savedEpoch, second.runtime().epoch());
        assertTrue(second.runtime().epoch() >= savedEpoch);

        // An explicit baseline rebuild moves the epoch forward and invalidates the old snapshot.
        second.rebuildBaseline();
        assertTrue(second.runtime().epoch() > savedEpoch, "baseline rebuild must advance the epoch");
        assertFalse(Files.exists(second.fastSnapshotFile()));
        assertEquals("baseline", second.lastBuild());
    }

    @Test
    void openingWallAfterFastLoadMatchesBaselineEngine() {
        DomainConfig cfg = config();
        RegionService baseline = newRegion(cfg);
        buildRoom(baseline);
        buildTwoRooms(baseline);
        baseline.setSingleBlock(14, 8, 16, org.bukkit.Material.AIR);
        assertTrue(baseline.awaitQuiescent(5000));
        int expectedOpenA = baseline.engine().aCount();
        // The opened shell cell becomes star-closed itself: its -X ray now ends at the neighbouring
        // structure's outer wall (x=10). All 27 room A cells survive (the opening still sees that
        // wall), so 45 + 1 = 46. This is normal engine semantics, not a fast-load difference.
        assertEquals(46, expectedOpenA);
        assertTrue(baseline.engine().verify().ok);
        baseline.setSingleBlock(14, 8, 16, org.bukkit.Material.STONE);
        assertTrue(baseline.awaitQuiescent(5000));
        assertEquals(45, baseline.engine().aCount());
        assertTrue(baseline.saveFastSnapshot().saved());

        RegionService fast = newRegion(cfg);
        assertEquals("fast-snapshot", fast.lastBuild());
        assertEquals(45, fast.engine().aCount());
        fast.setSingleBlock(14, 8, 16, org.bukkit.Material.AIR);
        assertTrue(fast.awaitQuiescent(5000));
        assertEquals(expectedOpenA, fast.engine().aCount(), "opening a wall after fast load must match baseline");
        assertTrue(fast.engine().verify().ok);
    }

    @Test
    void dualSaveWritesHotAndGzipArchivesWithIdenticalContent() throws Exception {
        RegionService rs = newRegion(config());
        buildRoom(rs);
        buildTwoRooms(rs);

        SealEngine engineBefore = rs.engine();
        long engineRevBefore = engineBefore.revision();
        long revBefore = rs.runtime().appliedRevision();
        StarbeamRuntime.PublishedState pubBefore = rs.runtime().published();
        List<String> queryBefore = rs.describePoint(16, 8, 16);
        long epochBefore = rs.runtime().epoch();

        RegionService.DualSaveResult result = rs.saveFastSnapshotDual();
        assertTrue(result.saved(), result.describe());
        assertTrue(result.rawBytes() > 0);
        assertTrue(result.archiveBytes() > 0);
        assertTrue(result.archiveBytes() < result.rawBytes(), "gzip archive should shrink this sparse snapshot");
        assertTrue(result.millis() >= 0);
        assertTrue(result.rawMillis() >= 0);
        assertTrue(result.archiveMillis() >= 0);
        assertEquals(revBefore, result.revision());
        assertEquals(epochBefore, result.epoch());
        assertEquals(Files.size(rs.fastSnapshotFile()), result.rawBytes());
        assertEquals(Files.size(rs.fastSnapshotArchiveFile()), result.archiveBytes());

        // In-memory state is untouched, the region stays loaded and the worker is resumed.
        assertTrue(rs.ready());
        assertSame(engineBefore, rs.engine());
        assertEquals(engineRevBefore, rs.engine().revision(), "dual save must not bump the engine revision");
        assertEquals(revBefore, rs.runtime().appliedRevision());
        assertSame(pubBefore, rs.runtime().published());
        assertFalse(rs.runtime().isWorkerPaused());
        assertEquals(0, rs.runtime().workerPauseDepth());
        assertEquals(45, rs.engine().aCount());
        assertEquals(3, rs.engine().activeGroups());
        assertEquals(queryBefore, rs.describePoint(16, 8, 16));
        assertTrue(rs.auditDeep());

        // Only the two fast-snapshot files are written; no legacy archives.
        assertFalse(Files.exists(rs.sbmFile()), "dual save is save-only (no .sbm)");
        assertFalse(Files.exists(rs.archiveFile().toPath()), "dual save must not write the group archive");
        assertEquals(List.of("starmap/domain.sbsnap", "starmap/domain.sbsnap.gz"), filesUnder(h.dataFolder));

        // hot == gunzip(archive), byte for byte.
        Path unzipped = tmp.resolve("unzipped.sbsnap");
        FastSnapshot.gunzipFile(rs.fastSnapshotArchiveFile(), unzipped);
        assertArrayEquals(Files.readAllBytes(rs.fastSnapshotFile()), Files.readAllBytes(unzipped),
                "hot .sbsnap must be byte-identical to gunzip(.sbsnap.gz)");

        // Both read directly through the gzip-magic-detecting engine API and expose the same state.
        FastSnapshot.Meta rawMeta = SealEngine.readFastSnapshotMeta(rs.fastSnapshotFile());
        FastSnapshot.Meta gzMeta = SealEngine.readFastSnapshotMeta(rs.fastSnapshotArchiveFile());
        assertEquals(rawMeta.revision, gzMeta.revision);
        assertEquals(rawMeta.epoch, gzMeta.epoch);
        assertEquals(rawMeta.aCount, gzMeta.aCount);
        assertEquals(rawMeta.groupCount, gzMeta.groupCount);
        assertEquals(rawMeta.world, gzMeta.world);
        assertEquals(rawMeta.policy, gzMeta.policy);
        FastSnapshot.Loaded rawLoaded = SealEngine.readFastSnapshot(rs.fastSnapshotFile());
        FastSnapshot.Loaded gzLoaded = SealEngine.readFastSnapshot(rs.fastSnapshotArchiveFile());
        assertEquals(45, rawLoaded.engine().aCount());
        assertEquals(45, gzLoaded.engine().aCount());
        assertEquals(3, rawLoaded.engine().activeGroups());
        assertEquals(3, gzLoaded.engine().activeGroups());
        assertEquals(revBefore, rawLoaded.engine().revision());
        assertEquals(revBefore, gzLoaded.engine().revision());
        assertTrue(rawLoaded.engine().verify().ok);
        assertTrue(gzLoaded.engine().verify().ok);

        // Snapshot diagnostics match the returned result.
        assertEquals(result.rawBytes(), rs.lastSaveBytes());
        assertEquals(result.archiveBytes(), rs.lastArchiveBytes());
        assertEquals(result.archiveMillis(), rs.lastArchiveMillis());
        assertEquals(result.millis(), rs.lastSaveMillis());
    }

    @Test
    void dualSaveUnderUserPauseKeepsPauseAndQueuedEditAppliesAfterResume() throws Exception {
        RegionService rs = newRegion(config());
        buildRoom(rs);
        StarbeamRuntime rt = rs.runtime();
        long appliedBefore = rt.appliedRevision();

        rt.pauseWorker(); // user pause (reference-counted)
        assertEquals(1, rt.workerPauseDepth());
        StarbeamRuntime.SubmitResult queued = rt.submitChanges(List.of(EngineChange.passable(14, 8, 16)));
        assertEquals(StarbeamRuntime.SubmitStatus.ACCEPTED, queued.status);

        RegionService.DualSaveResult result = rs.saveFastSnapshotDual();
        assertTrue(result.saved(), result.describe());
        assertEquals(appliedBefore, result.revision());
        assertTrue(rt.isWorkerPaused(), "internal dual-save pause must not clear the user pause");
        assertEquals(1, rt.workerPauseDepth());
        assertTrue(rs.engine().map().isBarrier(14, 8, 16), "queued edit must not be in either snapshot");
        assertEquals(appliedBefore, SealEngine.readFastSnapshotMeta(rs.fastSnapshotFile()).revision);
        assertEquals(appliedBefore, SealEngine.readFastSnapshotMeta(rs.fastSnapshotArchiveFile()).revision);
        assertEquals(27, SealEngine.readFastSnapshot(rs.fastSnapshotArchiveFile()).engine().aCount());

        rt.resumeWorker();
        assertFalse(rt.isWorkerPaused());
        assertEquals(0, rt.workerPauseDepth());
        assertTrue(rs.awaitQuiescent(5000));
        assertEquals(appliedBefore + 1, rt.appliedRevision());
        assertFalse(rs.engine().map().isBarrier(14, 8, 16));
        assertEquals(24, rs.engine().aCount());
    }

    @Test
    void editQueuedDuringDualSaveIsInNeitherFileAndAppliesAfterResume() throws Exception {
        RegionService rs = newRegion(config());
        buildRoom(rs);
        StarbeamRuntime rt = rs.runtime();
        long appliedBefore = rt.appliedRevision();
        AtomicReference<StarbeamRuntime.SubmitResult> submitted = new AtomicReference<>();
        AtomicInteger depthInsideHook = new AtomicInteger(-1);
        rs.setFastSnapshotPauseHook(() -> {
            depthInsideHook.set(rt.workerPauseDepth());
            submitted.set(rt.submitChanges(List.of(EngineChange.passable(14, 8, 16))));
        });
        RegionService.DualSaveResult result;
        try {
            result = rs.saveFastSnapshotDual();
        } finally {
            rs.setFastSnapshotPauseHook(null);
        }
        assertTrue(result.saved(), result.describe());
        assertTrue(depthInsideHook.get() >= 1);
        assertEquals(appliedBefore, result.revision());
        assertEquals(StarbeamRuntime.SubmitStatus.ACCEPTED, submitted.get().status);
        assertTrue(rs.awaitQuiescent(5000));
        assertEquals(appliedBefore + 1, rt.appliedRevision());
        assertEquals(24, rs.engine().aCount());

        // Neither the hot file nor the gzip archive contains the edit queued during the save.
        assertEquals(27, SealEngine.readFastSnapshot(rs.fastSnapshotFile()).engine().aCount());
        assertEquals(27, SealEngine.readFastSnapshot(rs.fastSnapshotArchiveFile()).engine().aCount());
        assertEquals(appliedBefore, SealEngine.readFastSnapshotMeta(rs.fastSnapshotFile()).revision);
        assertEquals(appliedBefore, SealEngine.readFastSnapshotMeta(rs.fastSnapshotArchiveFile()).revision);
    }

    @Test
    void dualSaveFailureKeepsOldFilesAndRestoresQueue() throws Exception {
        RegionService rs = newRegion(config());
        buildRoom(rs);
        RegionService.DualSaveResult first = rs.saveFastSnapshotDual();
        assertTrue(first.saved(), first.describe());
        Path raw = rs.fastSnapshotFile();
        Path gz = rs.fastSnapshotArchiveFile();
        byte[] rawV1 = Files.readAllBytes(raw);
        byte[] gzV1 = Files.readAllBytes(gz);
        long rev1 = first.revision();

        // 1) Failure inside the pause: the raw staging path is a non-empty directory, so the hot
        // export fails after pauseWorker() and after the test hook queued an edit. Both old files
        // must survive, the pause must be released and the queued edit must apply after resume.
        Path rawStage = raw.resolveSibling(raw.getFileName() + ".dual.tmp");
        Files.createDirectories(rawStage);
        Files.writeString(rawStage.resolve("keep.txt"), "blocks the staging path");
        StarbeamRuntime rt = rs.runtime();
        AtomicReference<StarbeamRuntime.SubmitResult> submitted = new AtomicReference<>();
        rs.setFastSnapshotPauseHook(() -> submitted.set(rt.submitChanges(List.of(EngineChange.passable(14, 8, 16)))));
        RegionService.DualSaveResult failedStage;
        try {
            failedStage = rs.saveFastSnapshotDual();
        } finally {
            rs.setFastSnapshotPauseHook(null);
        }
        assertFalse(failedStage.saved());
        assertNotNull(failedStage.error());
        assertArrayEquals(rawV1, Files.readAllBytes(raw), "old hot .sbsnap must survive a failed dual save");
        assertArrayEquals(gzV1, Files.readAllBytes(gz), "old .sbsnap.gz must survive a failed dual save");
        assertNotNull(submitted.get(), "hook must run while the internal pause is held");
        assertEquals(StarbeamRuntime.SubmitStatus.ACCEPTED, submitted.get().status);
        assertFalse(rt.isWorkerPaused(), "failed dual save must release its internal pause");
        assertEquals(0, rt.workerPauseDepth());
        assertTrue(rs.awaitQuiescent(5000), "queued edit must drain after a failed dual save");
        assertEquals(24, rs.engine().aCount());
        assertEquals(rev1, SealEngine.readFastSnapshotMeta(raw).revision);
        assertEquals(27, SealEngine.readFastSnapshot(raw).engine().aCount());
        assertEquals(27, SealEngine.readFastSnapshot(gz).engine().aCount());
        assertFalse(Files.exists(gz.resolveSibling(gz.getFileName() + ".dual.tmp")));
        assertFalse(Files.exists(raw.resolveSibling(raw.getFileName() + ".dual.tmp.tmp")));
        Files.delete(rawStage.resolve("keep.txt"));
        Files.delete(rawStage);

        // 2) Archive destination is not a regular file: preflight fails before touching either old
        // file, so the old hot snapshot stays byte-identical.
        Path gzSaved = tmp.resolve("old.sbsnap.gz");
        Files.copy(gz, gzSaved);
        Files.delete(gz);
        Files.createDirectories(gz);
        Files.writeString(gz.resolve("keep.txt"), "not an archive");
        RegionService.DualSaveResult failedGz = rs.saveFastSnapshotDual();
        assertFalse(failedGz.saved());
        assertNotNull(failedGz.error());
        assertArrayEquals(rawV1, Files.readAllBytes(raw), "old hot .sbsnap must survive a preflight failure");
        assertTrue(Files.isDirectory(gz), "failed save must not replace the archive target");
        assertFalse(rt.isWorkerPaused());
        assertEquals(0, rt.workerPauseDepth());

        // 3) Hot destination is not a regular file: old archive stays byte-identical.
        Files.delete(gz.resolve("keep.txt"));
        Files.delete(gz);
        Files.copy(gzSaved, gz);
        byte[] gzBeforeFailedRaw = Files.readAllBytes(gz);
        Path rawMoved = tmp.resolve("old.sbsnap");
        Files.move(raw, rawMoved);
        Files.createDirectories(raw);
        Files.writeString(raw.resolve("keep.txt"), "not a snapshot");
        RegionService.DualSaveResult failedRaw = rs.saveFastSnapshotDual();
        assertFalse(failedRaw.saved());
        assertNotNull(failedRaw.error());
        assertArrayEquals(gzBeforeFailedRaw, Files.readAllBytes(gz),
                "old .sbsnap.gz must survive a failed dual save");
        assertTrue(Files.isDirectory(raw));
        assertFalse(rt.isWorkerPaused());
        assertEquals(0, rt.workerPauseDepth());
        assertArrayEquals(rawV1, Files.readAllBytes(rawMoved));
    }

    @Test
    void gzipArchiveColdLoadsWhenHotSnapshotIsDeletedAndMaterializesHot() throws Exception {
        DomainConfig cfg = config();
        RegionService first = newRegion(cfg);
        buildRoom(first);
        buildTwoRooms(first);
        long rev = first.runtime().appliedRevision();
        long epoch = first.runtime().epoch();
        RegionService.DualSaveResult saved = first.saveFastSnapshotDual();
        assertTrue(saved.saved(), saved.describe());
        byte[] rawV1 = Files.readAllBytes(first.fastSnapshotFile());
        Files.delete(first.fastSnapshotFile());
        assertFalse(Files.exists(first.fastSnapshotFile()));
        assertTrue(Files.isRegularFile(first.fastSnapshotArchiveFile()));

        long t0 = System.nanoTime();
        RegionService second = newRegion(cfg);
        long ms = (System.nanoTime() - t0) / 1_000_000L;
        assertEquals("fast-snapshot", second.lastBuild());
        assertEquals("gzip", second.fastLoadSource());
        assertTrue(second.fastLoadMillis() >= 0);
        assertTrue(ms < 3000, "gzip fast cold load must stay under 3s, was " + ms + "ms");
        assertEquals(45, second.engine().aCount());
        assertEquals(3, second.engine().activeGroups());
        assertEquals(rev, second.runtime().appliedRevision());
        assertEquals(epoch, second.runtime().epoch());
        assertTrue(second.quiescent());
        assertTrue(second.auditDeep());
        assertTrue(String.join("\n", second.describePoint(16, 8, 16)).contains("SEALED"));

        // The gzip cold load materialises the hot .sbsnap again; archive stays and both match.
        assertTrue(Files.isRegularFile(second.fastSnapshotFile()),
                "gzip load must materialise the hot .sbsnap for the next cold load");
        assertArrayEquals(rawV1, Files.readAllBytes(second.fastSnapshotFile()),
                "materialised hot file must equal the original hot snapshot");
        assertTrue(Files.isRegularFile(second.fastSnapshotArchiveFile()),
                "gzip archive must remain after materialisation");
        RegionService third = newRegion(cfg);
        assertEquals("raw", third.fastLoadSource(), "the materialised hot file must win on the next load");
        assertEquals(45, third.engine().aCount());
        third.runtime().close();

        // Editing and querying continue to work after a gzip cold load.
        second.setSingleBlock(16, 8, 16, org.bukkit.Material.STONE);
        assertTrue(second.awaitQuiescent(5000));
        assertEquals(44, second.engine().aCount());
        second.setSingleBlock(16, 8, 16, org.bukkit.Material.AIR);
        assertTrue(second.awaitQuiescent(5000));
        assertEquals(45, second.engine().aCount());
        assertTrue(second.auditDeep());
    }

    @Test
    void corruptHotSnapshotFallsBackToGzipArchive() throws Exception {
        DomainConfig cfg = config();
        RegionService first = newRegion(cfg);
        buildRoom(first);
        assertTrue(first.saveFastSnapshotDual().saved());
        Files.writeString(first.fastSnapshotFile(), "garbage hot snapshot", StandardCharsets.UTF_8);

        RegionService second = newRegion(cfg);
        assertEquals("fast-snapshot", second.lastBuild());
        assertEquals("gzip", second.fastLoadSource());
        assertEquals(27, second.engine().aCount());
        assertEquals(1, second.engine().activeGroups());
        assertTrue(Files.isRegularFile(second.fastSnapshotFile()));
        assertEquals(27, SealEngine.readFastSnapshot(second.fastSnapshotFile()).engine().aCount(),
                "a valid gzip archive must re-materialise a valid hot snapshot");
    }

    @Test
    void corruptGzipWithMissingHotFallsBackToBaseline() throws Exception {
        DomainConfig cfg = config();
        RegionService first = newRegion(cfg);
        buildRoom(first);
        assertTrue(first.saveFastSnapshotDual().saved());
        Files.delete(first.fastSnapshotFile());
        Files.writeString(first.fastSnapshotArchiveFile(), "garbage gzip archive", StandardCharsets.UTF_8);

        RegionService second = newRegion(cfg);
        assertEquals("baseline", second.lastBuild());
        assertEquals("-", second.fastLoadSource());
        assertEquals(-1L, second.fastLoadMillis());
        assertEquals(27, second.engine().aCount(), "baseline rescans the world (the room is still there)");
        assertFalse(Files.exists(first.fastSnapshotFile()));
        assertFalse(Files.exists(first.fastSnapshotArchiveFile()),
                "baseline rebuild invalidates both corrupt snapshot files");
    }

    @Test
    void hotSnapshotIsPreferredOverGzipArchive() throws Exception {
        DomainConfig cfg = config();
        RegionService first = newRegion(cfg);
        buildRoom(first);
        RegionService.DualSaveResult v1 = first.saveFastSnapshotDual();
        assertTrue(v1.saved(), v1.describe());
        Path oldGz = tmp.resolve("v1.sbsnap.gz");
        Files.copy(first.fastSnapshotArchiveFile(), oldGz);
        openRoomWall(first);
        assertEquals(24, first.engine().aCount());
        RegionService.DualSaveResult v2 = first.saveFastSnapshotDual();
        assertTrue(v2.saved(), v2.describe());
        assertTrue(v2.revision() > v1.revision());
        // Put the older gzip archive back while the hot file remains the newer revision.
        Files.copy(oldGz, first.fastSnapshotArchiveFile(), StandardCopyOption.REPLACE_EXISTING);

        RegionService second = newRegion(cfg);
        assertEquals("fast-snapshot", second.lastBuild());
        assertEquals("raw", second.fastLoadSource(), "the hot .sbsnap must take priority over .sbsnap.gz");
        assertEquals(v2.revision(), second.runtime().appliedRevision());
        assertEquals(24, second.engine().aCount());
    }
}
