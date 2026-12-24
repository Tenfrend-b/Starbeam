package dev.starbeam.platform;

import dev.starbeam.engine.BinaryStarMap;
import dev.starbeam.engine.SealEngine;
import dev.starbeam.engine.runtime.StarbeamRuntime;
import dev.starbeam.platform.PlatformHarness.FakeWorld;
import dev.starbeam.platform.api.PlatformGroupInfo;
import dev.starbeam.platform.api.PlatformQueryResult;
import dev.starbeam.platform.api.PlatformVerdict;
import dev.starbeam.platform.api.PlatformWorld;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.TimeUnit;
import java.util.function.BooleanSupplier;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** End-to-end behaviour of the tick-driven host, its freshness rules and its lifecycle. */
class PlatformHostTest {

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

    private static void assertEngineConsistent(PlatformHost h) {
        SealEngine e = h.engine();
        SealEngine.Verification v = e.verify();
        assertTrue(v.ok, "engine.verify: " + v);
        assertArrayEquals(e.oraclePartition(), e.currentPartition(),
                "engine groups must equal the pure-BFS oracle partition");
    }

    @Test
    void initialSealedBoxQueriesAndGroups() {
        FakeWorld w = PlatformHarness.sealedBoxWorld();
        PlatformHost h = PlatformHarness.startedHost(w);
        try {
            assertSame(h, h.api());
            assertEquals("test-region", h.regionId());
            assertEquals("test-world", h.worldName());
            assertTrue(h.isQuiescent());
            assertEquals("RUNNING", h.status());
            assertEquals(1L, h.epoch());
            assertEquals(0L, h.revision(), "initial baseline is published at revision 0");
            assertEquals(0, h.pendingCount());

            PlatformQueryResult inside = h.query(5, 5, 5);
            assertEquals(PlatformVerdict.SEALED, inside.verdict());
            assertEquals(null, inside.reason());
            assertTrue(inside.isFresh());
            assertTrue(inside.isSealed());
            assertTrue(inside.a());
            assertFalse(inside.barrier());
            assertEquals(125, inside.groupSize());
            assertTrue(inside.groupId() >= 0);
            assertEquals(63, inside.columnHitMask());
            assertTrue(inside.allSixHit());
            assertEquals(0, inside.groupsTouching().length);
            assertEquals(0L, inside.revision());
            assertEquals(1L, inside.epoch());
            assertEquals(inside.revision(), inside.observedRevision());
            assertEquals(inside.revision(), inside.requiredRevision());

            PlatformQueryResult wall = h.query(2, 5, 5);
            assertEquals(PlatformVerdict.OPEN, wall.verdict());
            assertEquals("TARGET_NOT_PASSABLE", wall.reason());
            assertFalse(wall.a());
            assertTrue(wall.barrier());
            assertEquals(-1, wall.groupId());
            assertEquals(0, wall.groupSize());

            PlatformQueryResult openAir = h.query(10, 10, 10);
            assertEquals(PlatformVerdict.OPEN, openAir.verdict());
            assertEquals("NOT_STAR_CLOSED", openAir.reason());
            assertFalse(openAir.a());
            assertFalse(openAir.barrier());
            assertEquals(-1, openAir.groupId());
            assertEquals(0, openAir.groupSize());
            assertEquals(0, openAir.groupsTouching().length);

            List<PlatformGroupInfo> groups = h.groups();
            assertEquals(1, groups.size());
            PlatformGroupInfo g = groups.get(0);
            assertEquals("test-region", g.regionId());
            assertEquals(inside.groupId(), g.id());
            assertEquals(125, g.size());
            assertEquals(PlatformVerdict.SEALED, g.verdict());
            assertTrue(g.isSealed());

            assertEngineConsistent(h);
            String stats = h.stats();
            assertTrue(stats.contains("status=RUNNING"), stats);
            assertTrue(stats.contains("quiescent=true"), stats);
            assertTrue(stats.contains("domain=32x32x32"), stats);
            assertTrue(stats.contains("oracle=off"), stats);
            assertTrue(stats.contains("pending=0"), stats);
            assertTrue(stats.contains("batchesSubmitted=0"), stats);

            assertEquals(PlatformVerdict.UNAVAILABLE, h.query(-1, 0, 0).verdict());
            assertEquals("OUT_OF_DOMAIN", h.query(-1, 0, 0).reason());
            assertEquals("OUT_OF_DOMAIN", h.query(32, 0, 0).reason());
            assertEquals("OUT_OF_DOMAIN", h.query(0, 0, 32).reason());
        } finally {
            h.close();
        }
    }

    @Test
    void paddedMapCellsOutsideWorldStayBarrier() {
        FakeWorld w = new FakeWorld("small", 20, 20, 20);
        PlatformHost h = new PlatformHost(w, PlatformHarness.config().build());
        h.start();
        try {
            BinaryStarMap map = h.appliedMap();
            assertEquals(32, map.sizeX(), "engine map is padded to the next multiple of 16");
            assertEquals(32, map.sizeY());
            assertEquals(32, map.sizeZ());
            assertTrue(map.isBarrier(20, 0, 0), "padding cell x=20 is fail-closed barrier");
            assertTrue(map.isBarrier(31, 31, 31));
            assertFalse(map.isPassable(20, 10, 10));

            PlatformQueryResult corner = h.query(0, 0, 0);
            assertEquals(PlatformVerdict.OPEN, corner.verdict());
            assertFalse(corner.a());
            assertEquals("NOT_STAR_CLOSED", corner.reason());
            assertEquals(PlatformVerdict.OPEN, h.query(19, 19, 19).verdict());
            assertEquals("OUT_OF_DOMAIN", h.query(20, 0, 0).reason());
            assertTrue(h.groups().isEmpty(), "no passable cell in the all-passable world is star-closed");
            assertTrue(h.isQuiescent());
            assertEngineConsistent(h);
        } finally {
            h.close();
        }
    }

    @Test
    void breakWallOpensGroupAndSealingRestoresIt() {
        FakeWorld w = PlatformHarness.sealedBoxWorld();
        PlatformHost h = PlatformHarness.startedHost(w);
        try {
            // A world edit that is not notified is invisible to the host (adapter's contract).
            w.setPassable(8, 5, 5, true);
            assertEquals(PlatformVerdict.SEALED, h.query(5, 5, 5).verdict());

            h.notifyBlockChanged(8, 5, 5);
            assertEquals(1, h.pendingCount());
            PlatformQueryResult before = h.query(5, 5, 5);
            assertEquals(PlatformVerdict.PENDING, before.verdict(), "a notified-but-undrained edit must be PENDING");
            assertEquals("PENDING_BLOCK_CHANGES", before.reason());
            assertFalse(before.isFresh());
            assertTrue(h.groups().isEmpty(), "groups must not expose the pre-edit SEALED verdict");
            assertEquals("PENDING", h.status());
            assertEquals(0L, before.observedRevision());
            assertEquals(1L, before.requiredRevision());

            assertTrue(h.tick(), "quiescent host submits the diff on tick");
            assertTrue(h.flushNow(5000), "flushNow waits for the batch to apply: " + h.stats());
            assertTrue(h.isQuiescent());
            assertEquals("RUNNING", h.status());
            assertEquals(0, h.pendingCount());

            PlatformQueryResult opened = h.query(5, 5, 5);
            assertEquals(PlatformVerdict.OPEN, opened.verdict());
            assertEquals("NOT_STAR_CLOSED", opened.reason());
            assertFalse(opened.a(),
                    "opening the +X wall removes the +X barrier for the interior y=5,z=5 rod");
            assertEquals(0, opened.groupSize());
            assertEquals(-1, opened.groupId());
            assertEquals(1, opened.groupsTouching().length, "the rod cell touches the remaining OPEN A group");
            assertEquals(62, opened.columnHitMask(), "the +X hit bit is gone");
            assertFalse(opened.allSixHit());
            assertTrue(opened.revision() >= 1L);
            assertEquals(opened.revision(), opened.observedRevision());
            PlatformQueryResult door = h.query(8, 5, 5);
            assertEquals(PlatformVerdict.OPEN, door.verdict());
            assertEquals("NOT_STAR_CLOSED", door.reason());
            assertFalse(door.a());
            assertFalse(door.barrier());
            assertEquals(-1, door.groupId());
            assertEquals(0, door.groupSize());
            assertEquals(0, door.groupsTouching().length, "no A cell is 6-adjacent to the opened wall cell");

            List<PlatformGroupInfo> openGroups = h.groups();
            assertEquals(1, openGroups.size());
            assertEquals(120, openGroups.get(0).size(),
                    "A cells are the 125 interior cells minus the 5-cell y=5,z=5 rod that lost its +X barrier");
            assertEquals(PlatformVerdict.OPEN, openGroups.get(0).verdict());
            assertEquals(opened.groupsTouching()[0], openGroups.get(0).id());
            assertEngineConsistent(h);

            // Seal the door again: the group shrinks back to the 125 interior cells and is SEALED.
            w.setPassable(8, 5, 5, false);
            h.notifyBlockChanged(8, 5, 5);
            assertEquals(PlatformVerdict.PENDING, h.query(5, 5, 5).verdict());
            assertTrue(h.flushNow(5000));
            PlatformQueryResult sealed = h.query(5, 5, 5);
            assertEquals(PlatformVerdict.SEALED, sealed.verdict());
            assertEquals(125, sealed.groupSize());
            List<PlatformGroupInfo> sealedGroups = h.groups();
            assertEquals(1, sealedGroups.size());
            assertEquals(PlatformVerdict.SEALED, sealedGroups.get(0).verdict());
            assertEquals(125, sealedGroups.get(0).size());
            assertEngineConsistent(h);
        } finally {
            h.close();
        }
    }

    @Test
    void batchingManyNotificationsSplitsThenMergesGroups() {
        FakeWorld w = PlatformHarness.sealedBoxWorld();
        PlatformHost h = PlatformHarness.startedHost(w);
        try {
            // A barrier wall at x=5 divides the 5x5x5 interior into two 2x5x5 = 50-cell sealed groups.
            List<int[]> divider = new ArrayList<>();
            for (int y = 3; y <= 7; y++) {
                for (int z = 3; z <= 7; z++) {
                    w.setPassable(5, y, z, false);
                    divider.add(new int[]{5, y, z});
                }
            }
            h.notifyBlocksChanged(divider);
            assertEquals(25, h.pendingCount());
            assertTrue(h.query(3, 5, 5).isPending());
            assertTrue(h.groups().isEmpty());
            assertTrue(h.flushNow(5000), h.stats());
            assertTrue(h.isQuiescent());

            PlatformQueryResult left = h.query(3, 5, 5);
            PlatformQueryResult right = h.query(6, 5, 5);
            assertEquals(PlatformVerdict.SEALED, left.verdict());
            assertEquals(PlatformVerdict.SEALED, right.verdict());
            assertEquals(50, left.groupSize());
            assertEquals(50, right.groupSize());
            assertNotEquals(left.groupId(), right.groupId(), "the divider must split the air group");
            PlatformQueryResult dividerCell = h.query(5, 5, 5);
            assertEquals(PlatformVerdict.OPEN, dividerCell.verdict());
            assertEquals("TARGET_NOT_PASSABLE", dividerCell.reason());
            assertTrue(dividerCell.barrier());

            List<PlatformGroupInfo> split = h.groups();
            assertEquals(2, split.size());
            for (PlatformGroupInfo g : split) {
                assertEquals(PlatformVerdict.SEALED, g.verdict());
                assertEquals(50, g.size());
            }
            assertEngineConsistent(h);
            assertTrue(h.stats().contains("batchesSubmitted=1"), h.stats());
            assertTrue(h.stats().contains("togglesSubmitted=25"), h.stats());

            // Remove the divider: both halves and the 25 reopened cells merge into one 125-cell group.
            List<int[]> reopen = new ArrayList<>();
            for (int y = 3; y <= 7; y++) {
                for (int z = 3; z <= 7; z++) {
                    w.setPassable(5, y, z, true);
                    reopen.add(new int[]{5, y, z});
                }
            }
            h.notifyBlocksChanged(reopen);
            assertTrue(h.flushNow(5000), h.stats());
            PlatformQueryResult merged = h.query(5, 5, 5);
            assertEquals(PlatformVerdict.SEALED, merged.verdict());
            assertEquals(125, merged.groupSize());
            assertEquals(1, h.groups().size());
            assertEquals(125, h.groups().get(0).size());
            assertEngineConsistent(h);
        } finally {
            h.close();
        }
    }

    @Test
    void duplicateAndInvalidNotificationsCoalesceIntoOnePendingPosition() {
        FakeWorld w = PlatformHarness.sealedBoxWorld();
        PlatformHost h = PlatformHarness.startedHost(w);
        try {
            w.setPassable(8, 5, 5, true);
            h.notifyBlockChanged(8, 5, 5);
            h.notifyBlockChanged(8, 5, 5);
            h.notifyBlockChanged(8, 5, 5);
            h.notifyBlocksChanged(Arrays.asList(
                    new int[]{8, 5, 5},
                    null,
                    new int[]{8, 5},
                    new int[]{-1, 0, 0},
                    new int[]{32, 0, 0},
                    new int[]{8, 5, 5},
                    new int[]{8, 5, 5}));
            assertEquals(1, h.pendingCount(), "all duplicate/invalid notifications collapse to one position");
            assertTrue(h.query(5, 5, 5).isPending());
            assertTrue(h.flushNow(5000), h.stats());
            assertEquals(0, h.pendingCount());
            assertEquals(PlatformVerdict.OPEN, h.query(5, 5, 5).verdict());
            assertEquals("NOT_STAR_CLOSED", h.query(5, 5, 5).reason());
            assertEquals(1, h.query(5, 5, 5).groupsTouching().length);
            assertEquals(1, h.groups().size());
            assertEquals(PlatformVerdict.OPEN, h.groups().get(0).verdict());
            assertEquals(120, h.groups().get(0).size());
            String stats = h.stats();
            assertTrue(stats.contains("batchesSubmitted=1"), stats);
            assertTrue(stats.contains("togglesSubmitted=1"), stats);
            assertTrue(stats.contains("duplicateNotifications="), stats);
            assertTrue(stats.contains("ignoredNotifications="), stats);
            // Null collection, empty collection and null entries are harmless.
            h.notifyBlocksChanged(null);
            h.notifyBlocksChanged(List.of());
            h.notifyBlocksChanged(Arrays.asList((int[]) null));
            assertEquals(0, h.pendingCount());

            // A position whose classification did not change is a no-op: cleared without a batch.
            h.notifyBlockChanged(2, 5, 5);   // still barrier
            h.notifyBlockChanged(10, 10, 10); // still passable air
            assertEquals(2, h.pendingCount());
            assertTrue(h.tick());
            assertTrue(h.isQuiescent());
            assertEquals(0, h.pendingCount());
            String after = h.stats();
            assertTrue(after.contains("batchesSubmitted=1"), "same-class notifications must not submit: " + after);
            assertTrue(after.contains("sameClassNoOps=2"), after);
            assertTrue(h.query(5, 5, 5).isFresh());
        } finally {
            h.close();
        }
    }

    @Test
    void pausedWorkerKeepsPendingAndNeverAnswersStaleSealed() {
        FakeWorld w = PlatformHarness.sealedBoxWorld();
        PlatformHost h = PlatformHarness.startedHost(w);
        try {
            h.pauseWorker();
            w.setPassable(8, 5, 5, true);
            h.notifyBlockChanged(8, 5, 5);
            assertTrue(h.tick(), "first tick accepts the diff");
            StarbeamRuntime rt = h.runtime();
            assertEquals(StarbeamRuntime.Status.RUNNING, rt.status());
            assertTrue(rt.acceptedRevision() > rt.appliedRevision(), "batch is accepted but held by the paused worker");
            assertEquals(1, h.pendingCount(), "pending position stays while the batch is unapplied");

            PlatformQueryResult q = h.query(5, 5, 5);
            assertEquals(PlatformVerdict.PENDING, q.verdict(), "never stale SEALED while a batch is in flight");
            assertFalse(q.isSealed());
            assertEquals("PENDING_BLOCK_CHANGES", q.reason());
            assertEquals(rt.appliedRevision(), q.observedRevision());
            assertEquals(rt.acceptedRevision(), q.requiredRevision());
            assertEquals("PENDING", h.status());
            assertTrue(h.groups().isEmpty());
            assertTrue(h.query(8, 5, 5).isPending());
            assertTrue(h.query(2, 5, 5).isPending(), "even a barrier cell is PENDING while the host is not fresh");

            assertFalse(h.tick(), "no diff may be taken while the runtime is not quiescent");
            assertEquals(1, h.pendingCount());
            assertFalse(h.flushNow(60), "flushNow times out while the worker is paused");
            assertEquals(1, h.pendingCount());
            assertEquals(PlatformVerdict.PENDING, h.query(5, 5, 5).verdict());
            assertTrue(h.engine().verify().ok, "applied map is still the consistent pre-edit baseline");

            h.resumeWorker();
            assertTrue(h.flushNow(5000), h.stats());
            assertTrue(h.isQuiescent());
            PlatformQueryResult after = h.query(5, 5, 5);
            assertEquals(PlatformVerdict.OPEN, after.verdict());
            assertEquals("NOT_STAR_CLOSED", after.reason());
            assertFalse(after.a());
            assertEquals(1, after.groupsTouching().length);
            List<PlatformGroupInfo> afterGroups = h.groups();
            assertEquals(1, afterGroups.size());
            assertEquals(PlatformVerdict.OPEN, afterGroups.get(0).verdict());
            assertEquals(120, afterGroups.get(0).size());
            assertEquals(0, h.pendingCount());
            assertEngineConsistent(h);
        } finally {
            h.resumeWorker();
            h.close();
        }
    }

    @Test
    void abaPlaceThenBreakWhileBatchInFlightDoesNotLoseTheCompensatingEdit() {
        FakeWorld w = PlatformHarness.sealedBoxWorld();
        PlatformHost h = PlatformHarness.startedHost(w);
        try {
            h.pauseWorker();
            // Notify #1: door opened.
            w.setPassable(8, 5, 5, true);
            h.notifyBlockChanged(8, 5, 5);
            assertTrue(h.tick());
            // Notify #2, same position, while batch #1 is still unapplied: door closed again.
            w.setPassable(8, 5, 5, false);
            h.notifyBlockChanged(8, 5, 5);
            assertEquals(1, h.pendingCount(), "same position coalesces into one pending entry with a newer sequence");
            assertEquals(PlatformVerdict.PENDING, h.query(5, 5, 5).verdict());
            assertFalse(h.tick(), "unapplied batch #1 blocks any new diff");
            assertEquals(PlatformVerdict.PENDING, h.query(5, 5, 5).verdict());

            h.resumeWorker();
            assertTrue(h.flushNow(5000), h.stats());
            assertTrue(h.isQuiescent());
            assertTrue(w.getPassable(8, 5, 5) == false, "world ends closed");
            assertTrue(h.appliedMap().isBarrier(8, 5, 5), "applied map ends barrier (batch #2 compensated batch #1)");
            PlatformQueryResult q = h.query(5, 5, 5);
            assertEquals(PlatformVerdict.SEALED, q.verdict(), "no stale OPEN/SEALED may survive the ABA pair");
            assertEquals(125, q.groupSize());
            assertEquals(1, h.groups().size());
            assertEquals(125, h.groups().get(0).size());
            String stats = h.stats();
            assertTrue(stats.contains("batchesSubmitted=2"), stats);
            assertTrue(stats.contains("batchesApplied=2"), stats);
            assertTrue(stats.contains("togglesSubmitted=2"), stats);
            assertEngineConsistent(h);
        } finally {
            h.resumeWorker();
            h.close();
        }
    }

    @Test
    void queueFullFenceIsAutoRecoveredAndPendingEditSurvivesRescan() throws Exception {
        FakeWorld w = PlatformHarness.sealedBoxWorld();
        PlatformHost h = new PlatformHost(w, PlatformHarness.config()
                .queueCapacity(1).flushTimeoutMillis(2000).build());
        h.start();
        try {
            long epochBefore = h.epoch();
            h.pauseWorker();
            // Fill the capacity-1 queue through the raw runtime test hook until the fence trips.
            StarbeamRuntime.SubmitResult overloaded = null;
            List<CompletableFuture<SealEngine.BatchResult>> fenced = new ArrayList<>();
            for (int i = 0; i < 32 && overloaded == null; i++) {
                StarbeamRuntime.SubmitResult r = h.runtime().submitChangesWithFuture(
                        List.of(SealEngine.EngineChange.barrier(12 + i, 12, 12)));
                if (r.status == StarbeamRuntime.SubmitStatus.OVERLOADED) {
                    overloaded = r;
                } else {
                    assertEquals(StarbeamRuntime.SubmitStatus.ACCEPTED, r.status);
                    fenced.add(r.future);
                }
                Thread.sleep(5L);
            }
            assertNotNull(overloaded, "queue capacity 1 must fence after the worker is paused");
            final StarbeamRuntime.SubmitResult overflow = overloaded;
            assertEquals("QUEUE_FULL", overflow.cause);
            assertFalse(fenced.isEmpty());
            // Discarded Apply futures complete with an explicit QUEUE_FULL failure (never hang).
            for (CompletableFuture<SealEngine.BatchResult> f : fenced) {
                ExecutionException ex = assertThrows(ExecutionException.class,
                        () -> f.get(3, TimeUnit.SECONDS), "discarded Apply future must not hang");
                assertTrue(String.valueOf(ex.getCause()).contains("QUEUE_FULL"), String.valueOf(ex.getCause()));
            }
            ExecutionException oex = assertThrows(ExecutionException.class,
                    () -> overflow.future.get(3, TimeUnit.SECONDS));
            assertTrue(String.valueOf(oex.getCause()).contains("QUEUE_FULL"), String.valueOf(oex.getCause()));

            // The user pause defers the runtime's automatic rebuild, so the fenced state is cleanly
            // observable and no tick has run yet.
            assertEquals("RESYNCING", h.runtimeStatus());
            assertEquals("RESYNCING", h.status());
            PlatformQueryResult fencedQuery = h.query(5, 5, 5);
            assertEquals(PlatformVerdict.PENDING, fencedQuery.verdict());
            assertEquals("RESYNC_REQUIRED", fencedQuery.reason());
            assertTrue(h.groups().isEmpty());
            assertEquals(0, h.runtime().totalAutoResyncs());
            assertEquals(epochBefore, h.epoch());

            // A world edit notified while fenced must stay pending across the automatic rebuild.
            w.setPassable(8, 5, 5, true);
            h.notifyBlockChanged(8, 5, 5);
            assertEquals(1, h.pendingCount());
            h.resumeWorker();

            // No tick is needed for recovery: the runtime rebuilds the baseline from the current
            // world through the injected world/oracle recovery source and publishes epoch+1.
            waitUntil("automatic overflow recovery from the world", 4000,
                    () -> h.runtime().status() == StarbeamRuntime.Status.RUNNING
                            && h.runtime().totalAutoResyncs() >= 1);
            assertEquals(1, h.runtime().totalAutoResyncs(), "one automatic world rebuild per fence");
            assertEquals(1, h.runtime().totalResyncs());
            assertEquals(0, h.runtime().totalRecoveryFailures());
            assertNull(h.runtime().recoveryWarning(), "world/oracle-sourced recovery is not the deep-copy fallback");
            assertFalse(h.runtime().isWorkerPaused());
            assertEquals(epochBefore + 1, h.epoch(), "the host reports the runtime's recovered epoch");
            assertEquals(epochBefore + 1, h.runtime().epoch());
            assertEquals(1, h.pendingCount(), "automatic recovery must not drop pending notifications");
            assertEquals("PENDING", h.status());

            // tick/flushNow still complete the host-level work: the pending position is diffed
            // against the rebuilt baseline and clears as a same-class no-op.
            assertTrue(h.tick(), "tick finalizes the pending edit against the auto-recovered baseline");
            assertTrue(h.flushNow(5000), h.stats());
            assertTrue(h.isQuiescent());
            assertEquals("RUNNING", h.status());
            assertEquals(epochBefore + 1, h.epoch());
            assertEquals(1, h.runtime().totalAutoResyncs());
            assertTrue(h.pendingCount() == 0);
            PlatformQueryResult q = h.query(5, 5, 5);
            assertEquals(PlatformVerdict.OPEN, q.verdict());
            assertEquals("NOT_STAR_CLOSED", q.reason());
            assertEquals(1, q.groupsTouching().length, "the pending door edit lives on in the rebuilt baseline");
            assertEquals(1, h.groups().size());
            assertEquals(PlatformVerdict.OPEN, h.groups().get(0).verdict());
            assertEquals(120, h.groups().get(0).size());
            assertEquals(0, h.pendingCount());
            assertEngineConsistent(h);
        } finally {
            h.resumeWorker();
            h.close();
        }
    }

    @Test
    void tickAutoRescanFallbackStillRecoversResyncingRuntimeWhilePaused() throws Exception {
        FakeWorld w = PlatformHarness.sealedBoxWorld();
        PlatformHost h = new PlatformHost(w, PlatformHarness.config()
                .queueCapacity(1).flushTimeoutMillis(2000).build());
        h.start();
        try {
            h.pauseWorker();
            StarbeamRuntime.SubmitResult overloaded = null;
            for (int i = 0; i < 32 && overloaded == null; i++) {
                StarbeamRuntime.SubmitResult r = h.runtime().submitChanges(
                        List.of(SealEngine.EngineChange.barrier(12 + i, 12, 12)));
                if (r.status == StarbeamRuntime.SubmitStatus.OVERLOADED) {
                    overloaded = r;
                }
                Thread.sleep(5L);
            }
            assertNotNull(overloaded);
            assertEquals("RESYNCING", h.status());
            assertEquals(0, h.runtime().totalAutoResyncs(), "the runtime's own rebuild is deferred while paused");

            // autoResyncOnOverload (default true): tick performs an explicit world/oracle rescan even
            // while the worker is paused, superseding the deferred automatic rebuild.
            assertTrue(h.tick(), "tick auto-rescans a RESYNCING runtime");
            assertTrue(h.flushNow(5000), h.stats());
            assertEquals("RUNNING", h.status());
            assertTrue(h.isQuiescent());
            assertTrue(h.runtime().isWorkerPaused(), "a tick rescan must not clear the user pause");
            assertEquals(2L, h.epoch(), "tick fallback installs a fresh baseline epoch");
            assertEquals(2L, h.runtime().epoch());
            assertEquals(0, h.runtime().totalAutoResyncs(), "the runtime rebuild did not run while paused");
            assertTrue(h.stats().contains("autoResyncs=1"), "host tick fallback was counted: " + h.stats());
            assertEquals(PlatformVerdict.SEALED, h.query(5, 5, 5).verdict());
            assertEngineConsistent(h);

            // Resuming afterwards leaves normal editing functional.
            h.resumeWorker();
            w.setPassable(8, 5, 5, true);
            h.notifyBlockChanged(8, 5, 5);
            assertTrue(h.flushNow(5000), h.stats());
            assertEquals(PlatformVerdict.OPEN, h.query(5, 5, 5).verdict());
            assertTrue(h.isQuiescent());
            assertEngineConsistent(h);
        } finally {
            h.resumeWorker();
            h.close();
        }
    }

    @Test
    void autoResyncOnOverloadFalseDisablesOnlyTickFallback() throws Exception {
        FakeWorld w = PlatformHarness.sealedBoxWorld();
        PlatformHost h = new PlatformHost(w, PlatformHarness.config().queueCapacity(1)
                .autoResyncOnOverload(false).flushTimeoutMillis(2000).build());
        h.start();
        try {
            long epochBefore = h.epoch();
            h.pauseWorker();
            StarbeamRuntime.SubmitResult overloaded = null;
            for (int i = 0; i < 32 && overloaded == null; i++) {
                StarbeamRuntime.SubmitResult r = h.runtime().submitChanges(
                        List.of(SealEngine.EngineChange.barrier(12 + i, 12, 12)));
                if (r.status == StarbeamRuntime.SubmitStatus.OVERLOADED) {
                    overloaded = r;
                }
                Thread.sleep(5L);
            }
            assertNotNull(overloaded);
            assertEquals("RESYNCING", h.status());
            // Explicit fallback behavior retained: with the flag off, tick does not rescan.
            assertFalse(h.tick(), "autoResyncOnOverload=false keeps the tick fallback off");
            assertTrue(h.runtime().isWorkerPaused());
            assertEquals(StarbeamRuntime.Status.RESYNCING, h.runtime().status());

            // The runtime's own injected world rebuild still recovers once the pause is released.
            h.resumeWorker();
            waitUntil("runtime automatic recovery after resume", 4000,
                    () -> h.runtime().status() == StarbeamRuntime.Status.RUNNING
                            && h.runtime().totalAutoResyncs() >= 1);
            assertEquals(epochBefore + 1, h.epoch());
            assertNull(h.runtime().recoveryWarning());
            assertTrue(h.flushNow(5000), h.stats());
            assertEquals("RUNNING", h.status());
            assertEquals(PlatformVerdict.SEALED, h.query(5, 5, 5).verdict());
            assertTrue(h.isQuiescent());
            assertEngineConsistent(h);
        } finally {
            h.resumeWorker();
            h.close();
        }
    }

    @Test
    void requestResyncAndResyncNowRescanWhileKeepingPendingPositions() {
        FakeWorld w = PlatformHarness.sealedBoxWorld();
        PlatformHost h = PlatformHarness.startedHost(w);
        try {
            // World changed without a notification; explicit resync must pick it up.
            w.setPassable(8, 5, 5, true);
            h.requestResync();
            PlatformQueryResult pending = h.query(5, 5, 5);
            assertEquals(PlatformVerdict.PENDING, pending.verdict());
            assertEquals("RESCAN_PENDING", pending.reason());
            assertEquals("RESYNCING", h.status());
            assertTrue(h.groups().isEmpty());

            assertTrue(h.tick(), "tick performs the requested rescan");
            assertTrue(h.isQuiescent());
            assertEquals(2L, h.epoch());
            PlatformQueryResult opened = h.query(5, 5, 5);
            assertEquals(PlatformVerdict.OPEN, opened.verdict());
            assertEquals("NOT_STAR_CLOSED", opened.reason());
            assertEquals(1, opened.groupsTouching().length);
            assertEquals(1, h.groups().size());
            assertEquals(120, h.groups().get(0).size());

            // Blocking explicit rescan sees a revert that was never notified.
            w.setPassable(8, 5, 5, false);
            assertTrue(h.resyncNow(), h.stats());
            assertEquals(3L, h.epoch());
            assertTrue(h.isQuiescent());
            assertEquals(PlatformVerdict.SEALED, h.query(5, 5, 5).verdict());
            assertEquals(125, h.query(5, 5, 5).groupSize());

            // A pending notification survives resyncNow and is diffed by the next tick/flush.
            w.setPassable(8, 5, 5, true);
            h.notifyBlockChanged(8, 5, 5);
            assertTrue(h.resyncNow(), h.stats());
            assertEquals(1, h.pendingCount(), "resync never drops pending notifications");
            assertFalse(h.isQuiescent(), "pending notification keeps the host PENDING");
            assertEquals(PlatformVerdict.PENDING, h.query(5, 5, 5).verdict());
            assertTrue(h.flushNow(5000), h.stats());
            assertEquals(0, h.pendingCount());
            assertEquals(PlatformVerdict.OPEN, h.query(5, 5, 5).verdict());
            assertEquals("NOT_STAR_CLOSED", h.query(5, 5, 5).reason());
            assertEquals(1, h.query(5, 5, 5).groupsTouching().length);
            assertEquals(1, h.groups().size());
            assertEquals(120, h.groups().get(0).size());
            assertEngineConsistent(h);
        } finally {
            h.close();
        }
    }

    @Test
    void awaitCurrentIsFreshWhenQuiescentAndTimesOutOffTick() {
        FakeWorld w = PlatformHarness.sealedBoxWorld();
        PlatformHost h = PlatformHarness.startedHost(w);
        try {
            PlatformQueryResult fresh = h.awaitCurrent(5, 5, 5, 200);
            assertEquals(PlatformVerdict.SEALED, fresh.verdict());
            assertEquals(PlatformVerdict.UNAVAILABLE, h.awaitCurrent(99, 0, 0, 200).verdict());

            w.setPassable(8, 5, 5, true);
            h.notifyBlockChanged(8, 5, 5);
            long t0 = System.nanoTime();
            PlatformQueryResult timedOut = h.awaitCurrent(5, 5, 5, 80);
            long elapsedMs = (System.nanoTime() - t0) / 1_000_000L;
            assertEquals(PlatformVerdict.PENDING, timedOut.verdict(), "awaitCurrent never ticks the host itself");
            assertEquals("TIMEOUT", timedOut.reason());
            assertTrue(elapsedMs >= 50, "expected to wait for the timeout, waited " + elapsedMs + "ms");

            assertTrue(h.flushNow(5000));
            PlatformQueryResult open = h.awaitCurrent(5, 5, 5, 200);
            assertEquals(PlatformVerdict.OPEN, open.verdict());
            assertEquals("NOT_STAR_CLOSED", open.reason());
            assertEquals(1, open.groupsTouching().length);
            assertEquals(120, h.groups().get(0).size());
        } finally {
            h.close();
        }
    }

    @Test
    void lifecycleNotStartedClosedAndValidation() {
        assertThrows(IllegalArgumentException.class, () -> new PlatformHost(null, PlatformConfig.defaults()));
        FakeWorld w = PlatformHarness.sealedBoxWorld();
        assertThrows(IllegalArgumentException.class, () -> new PlatformHost(w, null));
        assertThrows(IllegalArgumentException.class, () -> PlatformConfig.builder().queueCapacity(0).build());
        assertThrows(IllegalArgumentException.class, () -> PlatformConfig.builder().flushTimeoutMillis(0).build());
        assertThrows(IllegalArgumentException.class, () -> PlatformConfig.builder().policyVersion(" ").build());
        PlatformWorld oversized = new PlatformWorld() {
            @Override
            public String name() {
                return "oversized";
            }

            @Override
            public int sizeX() {
                return 1025;
            }

            @Override
            public int sizeY() {
                return 16;
            }

            @Override
            public int sizeZ() {
                return 16;
            }

            @Override
            public boolean isPassable(int x, int y, int z) {
                return true;
            }
        };
        assertThrows(IllegalArgumentException.class, () -> new PlatformHost(oversized, PlatformConfig.defaults()));

        PlatformHost h = new PlatformHost(w, PlatformHarness.config().build());
        assertEquals("NOT_STARTED", h.status());
        PlatformQueryResult before = h.query(5, 5, 5);
        assertEquals(PlatformVerdict.UNAVAILABLE, before.verdict());
        assertEquals("NOT_STARTED", before.reason());
        assertEquals(-1L, before.revision());
        assertEquals(-1L, h.revision());
        assertEquals(0L, h.epoch());
        assertFalse(h.tick());
        assertFalse(h.flushNow(30));
        assertTrue(h.groups().isEmpty());
        assertFalse(h.isQuiescent());

        // A notification before start is retained; the baseline scan reads the current world and the
        // first tick clears the position as a same-class no-op.
        h.notifyBlockChanged(5, 5, 5);
        assertEquals(1, h.pendingCount());
        h.start();
        h.start(); // idempotent
        assertEquals(1L, h.epoch());
        assertTrue(h.flushNow(5000), h.stats());
        assertEquals(0, h.pendingCount());
        assertEquals(PlatformVerdict.SEALED, h.query(5, 5, 5).verdict());
        assertTrue(h.stats().contains("batchesSubmitted=0"), h.stats());

        h.close();
        h.close(); // idempotent
        assertEquals("CLOSED", h.status());
        PlatformQueryResult closed = h.query(5, 5, 5);
        assertEquals(PlatformVerdict.UNAVAILABLE, closed.verdict());
        assertEquals("ENGINE_CLOSED", closed.reason());
        assertFalse(h.tick());
        assertFalse(h.flushNow(30));
        assertTrue(h.groups().isEmpty());
        assertFalse(h.isQuiescent());
        assertThrows(IllegalStateException.class, h::start);
        assertThrows(IllegalStateException.class, () -> h.registerBlockStateOracle((x, y, z, p) -> null));
        assertEquals(0, h.pendingCount());
        h.notifyBlockChanged(5, 5, 5);
        assertEquals(0, h.pendingCount(), "notifications after close are ignored");

        // A 1x1x1 world is valid; the map is padded to 16^3 with barrier padding.
        FakeWorld tiny = new FakeWorld("tiny", 1, 1, 1);
        PlatformHost th = new PlatformHost(tiny, PlatformConfig.defaults());
        th.start();
        try {
            assertEquals("RUNNING", th.status());
            PlatformQueryResult cell = th.query(0, 0, 0);
            assertEquals(PlatformVerdict.OPEN, cell.verdict());
            assertFalse(cell.a());
            assertEquals("NOT_STAR_CLOSED", cell.reason());
            assertEquals("OUT_OF_DOMAIN", th.query(1, 0, 0).reason());
            assertTrue(th.groups().isEmpty());
            assertTrue(th.engine().verify().ok);
        } finally {
            th.close();
        }
    }
}
