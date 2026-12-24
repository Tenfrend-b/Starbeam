package dev.starbeam.standalone;

import dev.starbeam.engine.BinaryStarMap;
import dev.starbeam.engine.SealEngine;
import dev.starbeam.engine.SealEngine.EngineChange;
import dev.starbeam.engine.runtime.SealQueryResult;
import dev.starbeam.engine.runtime.StarbeamRuntime;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.util.ArrayList;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.BooleanSupplier;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Headless standalone core: build/query/split/restore, archive round trip and direct-edit guard.
 * No Minecraft/Paper types are involved anywhere.
 */
class StandaloneCoreTest {
    private static final int C = 24;       // room centre in a 48^3 world
    private static final int SIDE = 9;      // shell 9^3, interior 7^3 (A=343, shell toggles=386)
    private static final int SHELL = 386;
    private static final int A = 343;

    private static StandaloneService newService() {
        return StandaloneService.singleRegion(VirtualWorld.cube("test", 48), 64, 5000L, 0L);
    }

    private static StandaloneService newService(int queueCapacity) {
        return StandaloneService.singleRegion(VirtualWorld.cube("test", 48), queueCapacity, 5000L, 0L);
    }

    private static void waitUntil(String what, long timeoutMs, BooleanSupplier condition) throws Exception {
        long deadline = System.nanoTime() + timeoutMs * 1_000_000L;
        while (System.nanoTime() < deadline) {
            if (condition.getAsBoolean()) {
                return;
            }
            Thread.sleep(5L);
        }
        assertTrue(condition.getAsBoolean(), "timed out waiting for " + what);
    }

    /** Fills a capacity-N region behind its paused worker until the overflow fence trips. */
    private static StarbeamRuntime.SubmitResult overflowPaused(StandaloneRegion r,
            List<CompletableFuture<SealEngine.BatchResult>> fenced) {
        for (int i = 0; i < 64; i++) {
            StarbeamRuntime.SubmitResult s = r.runtime().submitChangesWithFuture(List.of(
                    EngineChange.barrier(i % 16, 0, i / 16)));
            if (s.status == StarbeamRuntime.SubmitStatus.OVERLOADED) {
                return s;
            }
            assertEquals(StarbeamRuntime.SubmitStatus.ACCEPTED, s.status);
            fenced.add(s.future);
        }
        throw new AssertionError("queue never overflowed behind a paused worker");
    }

    private static void assertFutureFailed(CompletableFuture<?> future, String expectedCode) throws Exception {
        ExecutionException ex = assertThrows(ExecutionException.class,
                () -> future.get(3, TimeUnit.SECONDS), "discarded Apply future must not hang");
        assertInstanceOf(StarbeamRuntime.RuntimeFailureException.class, ex.getCause());
        assertTrue(String.valueOf(ex.getCause()).contains(expectedCode),
                "expected " + expectedCode + " in " + ex.getCause());
    }

    @Test
    void buildRoomIsSealedAndQueriesAgree() {
        try (StandaloneService svc = newService()) {
            StandaloneRegion r = svc.region("r0");
            assertTrue(r.quiescent());
            StandaloneService.DirectReport rep = svc.buildRoom(C, C, C, SIDE);
            assertTrue(rep.accepted());
            assertEquals(SHELL, rep.toggles);
            assertEquals(1, rep.batches);
            assertEquals(SHELL, rep.changedBlocks);
            assertTrue(r.quiescent());
            assertEquals(A, r.engine().aCount());
            assertEquals(1, r.engine().activeGroups());
            SealQueryResult q = svc.queryAt(C, C, C);
            SealQueryResult.Current c = assertInstanceOf(SealQueryResult.Current.class, q);
            assertEquals("SEALED", c.verdict());
            assertTrue(c.a());
            assertEquals(A, c.groupSize());
            assertEquals(1, c.revision());
            assertFalse(r.isOpen(c.groupId()));
            assertEquals(c.groupId(), r.groupOf(C, C, C));
            assertTrue(r.verify().ok());
            assertTrue(r.verify().oraclePartitionEqual());
        }
    }

    @Test
    void breakAndRestoreThroughEventBridge() {
        try (StandaloneService svc = newService()) {
            StandaloneRegion r = svc.region("r0");
            HeadlessBridge bridge = svc.bridge();
            svc.buildRoom(C, C, C, SIDE);
            int wx = C, wy = C, wz = C + 4; // centre of +z wall

            assertTrue(svc.eventEdit(wx, wy, wz, false));
            assertEquals(1, bridge.pendingSize());
            assertEquals(1L, bridge.nextFlushTick());
            assertTrue(bridge.tick());
            assertTrue(bridge.isEmpty(), "accepted diff drains the pending set");
            assertTrue(bridge.drain(5000) >= 0);
            assertTrue(r.quiescent());

            SealQueryResult.Current open = assertInstanceOf(SealQueryResult.Current.class, svc.queryAt(C, C, C));
            assertEquals("OPEN", open.verdict());
            assertFalse(open.a());
            assertEquals(A - 7, r.engine().aCount(), "the 7-cell hole column leaves A");

            assertTrue(svc.eventEdit(wx, wy, wz, true));
            assertTrue(bridge.drain(5000) >= 0);
            SealQueryResult.Current sealed = assertInstanceOf(SealQueryResult.Current.class, svc.queryAt(C, C, C));
            assertEquals("SEALED", sealed.verdict());
            assertEquals(A, sealed.groupSize());
            assertEquals(A, r.engine().aCount());
            assertTrue(r.verify().ok());
        }
    }

    @Test
    void archiveRoundTripRestoresMapTopologyAndWorld(@TempDir Path dir) throws Exception {
        try (StandaloneService svc = newService()) {
            StandaloneRegion r = svc.region("r0");
            svc.buildRoom(C, C, C, SIDE);
            Path groups = dir.resolve("groups.tsv");
            Path sbm = dir.resolve("world.sbm");
            String gLine = r.saveGroupArchive(groups);
            String sLine = r.saveSbm(sbm);
            assertTrue(Files.size(groups) > 0);
            assertTrue(Files.size(sbm) > 0);
            String text = Files.readString(groups, StandardCharsets.UTF_8);
            assertTrue(text.startsWith("#STARBEAM-GROUP-ARCHIVE v2"), "v2 group archive magic");
            assertTrue(gLine.contains("groups=1"));
            assertTrue(sLine.contains("sbm v2 saved"));

            svc.destroyRoom(C, C, C, SIDE);
            assertEquals(0, r.engine().aCount());
            assertEquals("OPEN", assertInstanceOf(SealQueryResult.Current.class, svc.queryAt(C, C, C)).verdict());

            r.loadSbm(sbm);
            r.loadGroupArchive(groups);
            assertTrue(r.quiescent());
            assertEquals(A, r.engine().aCount());
            assertEquals(1, r.engine().activeGroups());
            SealQueryResult.Current c = assertInstanceOf(SealQueryResult.Current.class, svc.queryAt(C, C, C));
            assertEquals("SEALED", c.verdict());
            assertEquals(A, c.groupSize());
            assertTrue(r.world().isBarrier(C, C, C + 4), "world classification re-derived from the loaded map");
            assertTrue(r.verify().ok());
        }
    }

    @Test
    void directEditIsRejectedWhileRegionIsBacklogged() {
        try (StandaloneService svc = newService()) {
            StandaloneRegion r = svc.region("r0");
            HeadlessBridge bridge = svc.bridge();
            svc.buildRoom(C, C, C, SIDE);
            r.pauseWorker();
            assertTrue(svc.eventEdit(C, C, C + 4, false));
            assertTrue(bridge.tick()); // accepted and queued behind the paused worker
            assertTrue(bridge.isEmpty());
            assertFalse(r.quiescent());
            IllegalStateException ex = assertThrows(IllegalStateException.class,
                    () -> svc.setBlock(C, C, C - 4, false));
            assertTrue(ex.getMessage().contains("not quiescent"), ex.getMessage());
            r.resumeWorker();
            assertTrue(bridge.drain(5000) >= 0);
            assertTrue(r.quiescent());
            assertEquals("OPEN", assertInstanceOf(SealQueryResult.Current.class, svc.queryAt(C, C, C)).verdict());
            assertTrue(r.verify().ok());
        }
    }

    @Test
    void repeatedEditsToggleBackToSealedStateAndStayVerified() {
        try (StandaloneService svc = newService()) {
            StandaloneRegion r = svc.region("r0");
            svc.buildRoom(C, C, C, SIDE);
            int wx = C, wy = C, wz = C + 4;
            for (int i = 0; i < 4; i++) {
                assertTrue(svc.eventEdit(wx, wy, wz, false));
                assertTrue(svc.bridge().drain(5000) >= 0);
                assertEquals("OPEN", assertInstanceOf(SealQueryResult.Current.class, svc.queryAt(C, C, C)).verdict());
                assertTrue(svc.eventEdit(wx, wy, wz, true));
                assertTrue(svc.bridge().drain(5000) >= 0);
                assertEquals("SEALED", assertInstanceOf(SealQueryResult.Current.class, svc.queryAt(C, C, C)).verdict());
                assertEquals(A, r.engine().aCount());
            }
            assertTrue(r.verify().ok());
        }
    }

    @Test
    void worldBoundsAndRoomShapesAreValidated() {
        try (StandaloneService svc = newService()) {
            assertThrows(IllegalArgumentException.class, () -> svc.buildRoom(2, 24, 24, 9));
            assertThrows(IllegalArgumentException.class, () -> svc.buildRoom(24, 24, 24, 8));
            assertThrows(IllegalArgumentException.class, () -> VirtualWorld.cube("bad", 40));
            assertFalse(svc.covered(-1, 0, 0));
            assertTrue(svc.queryAt(-1, 0, 0) instanceof SealQueryResult.Unavailable);
            // room edits: 9^3 shell + air buffer, shell = 9^3 - 7^3 = 386
            long shell = StandaloneService.roomEdits(24, 24, 24, 9).stream().filter(BlockEdit::barrier).count();
            assertEquals(SHELL, shell);
        }
    }

    /**
     * D-08: saving while the user paused the worker must keep the pause (reference-counted internal
     * pause), must not consume the queued backlog, and the backlog must apply normally after the
     * user resumes.
     */
    @Test
    void saveOperationsPreserveUserPauseAndDoNotConsumeBacklog(@TempDir Path dir) throws Exception {
        try (StandaloneService svc = newService()) {
            StandaloneRegion r = svc.region("r0");
            HeadlessBridge bridge = svc.bridge();
            svc.buildRoom(C, C, C, SIDE);
            StarbeamRuntime rt = r.runtime();
            r.pauseWorker();
            assertEquals(1, r.workerPauseDepth());

            int[] wall1 = {C, C, C + 4};
            int[] wall2 = {C + 4, C, C};
            // Prime: the quiescent region accepts one bridge batch which then waits behind the pause.
            assertTrue(svc.eventEdit(wall1[0], wall1[1], wall1[2], false));
            assertTrue(bridge.tick());
            assertTrue(bridge.isEmpty());
            long appliedBefore = rt.appliedRevision();
            long acceptedAfterTick = rt.acceptedRevision();
            assertTrue(acceptedAfterTick > appliedBefore, "backlog must exist");
            // A second event while non-quiescent is deferred and kept pending by the bridge.
            assertTrue(svc.eventEdit(wall2[0], wall2[1], wall2[2], false));
            assertTrue(bridge.tick());
            assertEquals(1, bridge.pendingSize());
            assertFalse(r.quiescent());
            assertEquals("STALE_REVISION",
                    assertInstanceOf(SealQueryResult.Pending.class, svc.queryAt(C, C, C)).reason());

            Path groups = dir.resolve("groups.tsv");
            Path sbm = dir.resolve("world.sbm");
            r.saveGroupArchive(groups);
            assertTrue(r.isWorkerPaused(), "saveGroupArchive must not clear the user pause");
            assertEquals(1, r.workerPauseDepth(), "the internal pause must be fully balanced");
            assertEquals(appliedBefore, rt.appliedRevision(), "saveGroupArchive must not consume the backlog");
            assertEquals(acceptedAfterTick, rt.acceptedRevision());
            assertEquals(1, bridge.pendingSize(), "deferred pending position must survive the save");
            assertFalse(r.quiescent());
            assertTrue(Files.size(groups) > 0);

            r.saveSbm(sbm);
            assertTrue(r.isWorkerPaused(), "saveSbm must not clear the user pause");
            assertEquals(1, r.workerPauseDepth());
            assertEquals(appliedBefore, rt.appliedRevision(), "saveSbm must not consume the backlog");
            assertEquals(acceptedAfterTick, rt.acceptedRevision());
            assertEquals(1, bridge.pendingSize());
            assertFalse(r.quiescent());
            assertEquals("STALE_REVISION",
                    assertInstanceOf(SealQueryResult.Pending.class, svc.queryAt(C, C, C)).reason());
            assertTrue(Files.size(sbm) > 0);
            assertTrue(svc.pausedRegionIds().contains("r0"));

            // Give a wrongly-unpaused worker ample time to consume the backlog; it must stay frozen.
            Thread.sleep(100L);
            assertEquals(appliedBefore, rt.appliedRevision(), "backlog must not be consumed while user-paused");
            assertTrue(r.isWorkerPaused());
            assertEquals(1, bridge.pendingSize());

            // User resumes: the queued batch and the deferred bridge position are applied normally.
            r.resumeWorker();
            assertFalse(r.isWorkerPaused());
            bridge.wake();
            assertTrue(bridge.drain(5000) >= 0);
            assertTrue(bridge.isEmpty());
            assertTrue(r.quiescent());
            assertEquals("OPEN", assertInstanceOf(SealQueryResult.Current.class, svc.queryAt(C, C, C)).verdict());
            assertEquals(A - 13, r.engine().aCount(), "both wall hole columns removed (7 + 7 - 1 overlap)");
            assertTrue(r.verify().ok());

            // Further ordinary edits work after resume.
            assertTrue(svc.eventEdit(wall1[0], wall1[1], wall1[2], true));
            assertTrue(svc.eventEdit(wall2[0], wall2[1], wall2[2], true));
            assertTrue(bridge.drain(5000) >= 0);
            assertTrue(r.quiescent());
            assertEquals(A, r.engine().aCount());
            assertEquals("SEALED", assertInstanceOf(SealQueryResult.Current.class, svc.queryAt(C, C, C)).verdict());
            assertTrue(r.verify().ok());
        }
    }

    /**
     * D-08: loadGroupArchive and loadSbm must preserve the user pause (including nested pause depth)
     * and must leave the worker frozen: a submission accepted while paused is only applied after
     * every user pause is released.
     */
    @Test
    void loadGroupArchiveAndLoadSbmPreserveUserPauseDepth(@TempDir Path dir) throws Exception {
        try (StandaloneService svc = newService()) {
            StandaloneRegion r = svc.region("r0");
            svc.buildRoom(C, C, C, SIDE);
            Path groups = dir.resolve("groups.tsv");
            Path sbm = dir.resolve("world.sbm");
            r.saveGroupArchive(groups);
            r.saveSbm(sbm);

            // --- loadGroupArchive while user-paused: stays paused, loads the archive, then waits.
            r.pauseWorker();
            String loaded = r.loadGroupArchive(groups);
            assertTrue(loaded.contains("group archive loaded"), loaded);
            assertTrue(r.isWorkerPaused(), "loadGroupArchive must not clear the user pause");
            assertEquals(1, r.workerPauseDepth());
            assertEquals(StarbeamRuntime.Status.RUNNING, r.runtime().status());
            assertTrue(r.quiescent());
            assertEquals(A, r.engine().aCount());
            assertEquals("SEALED", assertInstanceOf(SealQueryResult.Current.class, svc.queryAt(C, C, C)).verdict());
            assertTrue(r.verify().ok());

            StarbeamRuntime rt = r.runtime();
            long revBefore = rt.appliedRevision();
            CompletableFuture<SealEngine.BatchResult> f1 = rt.submitChangesWithFuture(
                    List.of(EngineChange.passable(C, C, C + 4))).future;
            assertEquals(revBefore + 1, rt.acceptedRevision());
            Thread.sleep(100L);
            assertEquals(revBefore, rt.appliedRevision(), "loadGroupArchive must leave the worker paused");
            assertFalse(f1.isDone());
            assertFalse(r.quiescent());
            r.resumeWorker();
            assertFalse(r.isWorkerPaused());
            assertNotNull(f1.get(3, TimeUnit.SECONDS));
            assertTrue(r.awaitQuiescent(5000));
            assertEquals("OPEN", assertInstanceOf(SealQueryResult.Current.class, svc.queryAt(C, C, C)).verdict());
            assertTrue(r.verify().ok());

            // --- loadSbm replaces the runtime; it must replay the user's pause depth on the new one.
            r.pauseWorker();
            r.pauseWorker();
            assertEquals(2, r.workerPauseDepth());
            r.loadSbm(sbm);
            assertTrue(r.isWorkerPaused(), "loadSbm must not resume a user-paused worker");
            assertEquals(2, r.workerPauseDepth(), "nested user pause depth must survive runtime replacement");
            assertEquals(StarbeamRuntime.Status.RUNNING, r.runtime().status());
            assertTrue(r.quiescent());
            assertEquals(A, r.engine().aCount());
            assertEquals("SEALED", assertInstanceOf(SealQueryResult.Current.class, svc.queryAt(C, C, C)).verdict());
            assertTrue(r.verify().ok());

            CompletableFuture<SealEngine.BatchResult> f2 = r.runtime().submitChangesWithFuture(
                    List.of(EngineChange.passable(C, C, C + 4))).future;
            r.resumeWorker();
            assertTrue(r.isWorkerPaused(), "one user pause is still active after the first resume");
            assertEquals(1, r.workerPauseDepth());
            Thread.sleep(100L);
            assertFalse(f2.isDone(), "worker must stay frozen until the last user pause is released");
            assertEquals(1L, r.runtime().appliedRevision());
            r.resumeWorker();
            assertFalse(r.isWorkerPaused(), "the final resume releases the worker");
            assertEquals(0, r.workerPauseDepth());
            assertNotNull(f2.get(3, TimeUnit.SECONDS));
            assertTrue(r.awaitQuiescent(5000));
            assertEquals("OPEN", assertInstanceOf(SealQueryResult.Current.class, svc.queryAt(C, C, C)).verdict());
            assertTrue(r.verify().ok());

            // Normal direct edits work again after the loads + resume.
            StandaloneService.DirectReport rep = svc.setBlock(C, C, C + 4, true);
            assertTrue(rep.accepted());
            assertTrue(r.quiescent());
            assertEquals(A, r.engine().aCount());
            assertEquals("SEALED", assertInstanceOf(SealQueryResult.Current.class, svc.queryAt(C, C, C)).verdict());
            assertTrue(r.verify().ok());
        }
    }

    /**
     * D-04 integration: a failing automatic rebuild becomes terminal FAILED (explicit lastFailure,
     * no retry storm); the manual recover() fallback still rebuilds from the world and resumes
     * normal operation.
     */
    @Test
    void autoRecoveryFailureIsTerminalAndManualRecoverStillWorks() throws Exception {
        try (StandaloneService svc = newService(1)) {
            StandaloneRegion r = svc.region("r0");
            svc.buildRoom(C, C, C, SIDE);
            AtomicInteger builds = new AtomicInteger();
            r.runtime().setRecoveryBaselineSource(request -> {
                builds.incrementAndGet();
                throw new IllegalStateException("scan-failed");
            });

            r.pauseWorker();
            List<CompletableFuture<SealEngine.BatchResult>> fenced = new ArrayList<>();
            StarbeamRuntime.SubmitResult fence = overflowPaused(r, fenced);
            assertEquals("QUEUE_FULL", fence.cause);
            for (CompletableFuture<SealEngine.BatchResult> f : fenced) {
                assertFutureFailed(f, "QUEUE_FULL");
            }
            assertTrue(r.isResyncing());
            assertEquals(0, builds.get(), "auto rebuild is deferred while paused");
            long epochBefore = r.epoch();

            r.resumeWorker();
            waitUntil("automatic rebuild failure -> FAILED", 4000,
                    () -> r.runtime().status() == StarbeamRuntime.Status.FAILED);
            assertEquals(1, builds.get());
            assertEquals(1, r.recoveryFailures());
            assertEquals(0, r.autoResyncs());
            assertTrue(r.terminalFailure());
            assertFalse(r.isResyncing());
            assertFalse(r.isWorkerPaused());
            assertNotNull(r.runtime().lastFailure());
            assertTrue(r.runtime().lastFailure().contains("AUTO_RESYNC_FAILED"), r.runtime().lastFailure());
            assertTrue(r.runtime().lastFailure().contains("scan-failed"), r.runtime().lastFailure());
            assertEquals("ENGINE_FAILED",
                    assertInstanceOf(SealQueryResult.Unavailable.class, svc.queryAt(C, C, C)).reason());
            assertEquals(StarbeamRuntime.SubmitStatus.REJECTED,
                    r.runtime().submitChanges(List.of(EngineChange.barrier(1, 1, 1))).status);

            // No infinite retry: the source is invoked once and the state stays FAILED.
            Thread.sleep(200L);
            assertEquals(1, builds.get(), "failed automatic recovery must not retry");
            assertEquals(1, r.recoveryFailures());
            assertEquals(StarbeamRuntime.Status.FAILED, r.runtime().status());
            assertTrue(r.recoveryLine().contains("rebuilding=false"));
            assertTrue(r.recoveryLine().contains("recoveryFailures=1"));

            // Manual recover() remains the fallback: rescans the world and installs a RUNNING baseline.
            svc.recover("r0");
            assertEquals(StarbeamRuntime.Status.RUNNING, r.runtime().status());
            assertTrue(r.quiescent());
            assertFalse(r.terminalFailure());
            assertNull(r.runtime().lastFailure());
            assertEquals(epochBefore + 1, r.epoch());
            assertEquals(1, r.recoveryFailures(), "historical failure counter is retained");
            assertEquals(A, r.engine().aCount());
            assertEquals("SEALED", assertInstanceOf(SealQueryResult.Current.class, svc.queryAt(C, C, C)).verdict());
            assertTrue(r.verify().ok());

            // Normal edits work after the manual recovery.
            StandaloneService.DirectReport rep = svc.setBlock(C, C, C + 4, false);
            assertTrue(rep.accepted());
            assertTrue(r.quiescent());
            assertEquals("OPEN", assertInstanceOf(SealQueryResult.Current.class, svc.queryAt(C, C, C)).verdict());
            assertTrue(r.verify().ok());
        }
    }
}
