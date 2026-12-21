package dev.starbeam.platform;

import dev.starbeam.engine.SealEngine;
import dev.starbeam.platform.PlatformHarness.FakeWorld;
import dev.starbeam.platform.api.BlockClassification;
import dev.starbeam.platform.api.BlockStateOracle;
import dev.starbeam.platform.api.PlatformGroupInfo;
import dev.starbeam.platform.api.PlatformQueryResult;
import dev.starbeam.platform.api.PlatformVerdict;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.concurrent.atomic.AtomicInteger;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Takeover-mode oracles: registration/unregistration triggers a fail-closed baseline rescan through
 * the oracle set; priority, deferral, exceptions and the world-default fallback are all exercised.
 */
class OracleTakeoverTest {

    private static void assertEngineConsistent(PlatformHost h) {
        SealEngine e = h.engine();
        SealEngine.Verification v = e.verify();
        assertTrue(v.ok, "engine.verify: " + v);
        assertArrayEquals(e.oraclePartition(), e.currentPartition(),
                "engine groups must equal the pure-BFS oracle partition");
    }

    private static BlockStateOracle barrierAt(final int bx, final int by, final int bz) {
        return (x, y, z, passableByDefault) ->
                (x == bx && y == by && z == bz) ? BlockClassification.BARRIER : null;
    }

    @Test
    void registeringOracleTriggersFailClosedRescanAndUnregisterRestoresWorldDefault() {
        FakeWorld w = PlatformHarness.sealedBoxWorld();
        PlatformHost h = PlatformHarness.startedHost(w);
        try {
            assertEquals(PlatformVerdict.SEALED, h.query(5, 5, 5).verdict());
            assertEquals(125, h.query(5, 5, 5).groupSize());
            assertFalse(h.isTakeoverMode());

            // Takeover: the centre interior cell becomes a barrier even though it is air in the world.
            BlockStateOracle centerBarrier = barrierAt(5, 5, 5);
            h.registerBlockStateOracle(centerBarrier);
            assertTrue(h.isTakeoverMode());
            assertEquals(List.of(centerBarrier), h.blockStateOracles());
            assertSame(centerBarrier, h.blockStateOracles().get(0));

            // Fail-closed immediately: no stale SEALED from the old baseline, and no stale groups.
            PlatformQueryResult pending = h.query(5, 5, 5);
            assertEquals(PlatformVerdict.PENDING, pending.verdict());
            assertEquals("RESCAN_PENDING", pending.reason());
            assertFalse(pending.isSealed());
            assertEquals("RESYNCING", h.status());
            assertFalse(h.isQuiescent());
            assertTrue(h.groups().isEmpty());
            assertEquals(PlatformVerdict.PENDING, h.query(2, 5, 5).verdict());

            assertTrue(h.tick(), "tick performs the oracle-triggered rescan");
            assertTrue(h.flushNow(5000), h.stats());
            assertTrue(h.isQuiescent());
            assertEquals(2L, h.epoch(), "an oracle change installs a new baseline epoch");
            assertEquals("RUNNING", h.status());

            PlatformQueryResult overridden = h.query(5, 5, 5);
            assertEquals(PlatformVerdict.OPEN, overridden.verdict());
            assertEquals("TARGET_NOT_PASSABLE", overridden.reason());
            assertTrue(overridden.barrier());
            assertFalse(overridden.a());
            assertEquals(-1, overridden.groupId());

            PlatformQueryResult remaining = h.query(3, 5, 5);
            assertEquals(PlatformVerdict.SEALED, remaining.verdict(), "the remaining 124 air cells stay sealed");
            assertEquals(124, remaining.groupSize());
            assertTrue(remaining.a());

            List<PlatformGroupInfo> groups = h.groups();
            assertEquals(1, groups.size());
            assertEquals(PlatformVerdict.SEALED, groups.get(0).verdict());
            assertEquals(124, groups.get(0).size());
            assertEquals(remaining.groupId(), groups.get(0).id());
            assertEngineConsistent(h);

            String stats = h.stats();
            assertTrue(stats.contains("oracle=ACTIVE(1)"), stats);
            assertTrue(stats.contains("policy=platform-v1+takeover"), stats);
            assertTrue(stats.contains("oracleCalls="), stats);
            assertTrue(stats.contains("oracleErrors=0"), stats);
            assertTrue(stats.contains("rescanRequests=1"), stats);
            assertTrue(stats.contains("rescans=2"), stats);

            // Unregister: new rescan with the world defaults; the centre cell becomes air again.
            assertTrue(h.unregisterBlockStateOracle(centerBarrier));
            assertFalse(h.unregisterBlockStateOracle(centerBarrier), "second unregister is a no-op");
            assertFalse(h.isTakeoverMode());
            assertTrue(h.blockStateOracles().isEmpty());
            assertEquals("RESCAN_PENDING", h.query(5, 5, 5).reason());
            assertTrue(h.groups().isEmpty());
            assertTrue(h.flushNow(5000), h.stats());
            assertTrue(h.isQuiescent());
            assertEquals(3L, h.epoch());
            PlatformQueryResult restored = h.query(5, 5, 5);
            assertEquals(PlatformVerdict.SEALED, restored.verdict());
            assertEquals(125, restored.groupSize());
            assertEquals(1, h.groups().size());
            assertEquals(125, h.groups().get(0).size());
            assertTrue(h.stats().contains("oracle=off"), h.stats());
            assertEngineConsistent(h);

            // Null registrations are ignored.
            h.registerBlockStateOracle(null);
            h.registerBlockStateOracle(null, 5);
            assertFalse(h.unregisterBlockStateOracle(null));
            assertFalse(h.isTakeoverMode());
            assertTrue(h.isQuiescent());
        } finally {
            h.close();
        }
    }

    @Test
    void oracleRegisteredBeforeStartIsUsedByInitialScanAndOpensBarrierWallCell() {
        FakeWorld w = PlatformHarness.sealedBoxWorld();
        // World says (8,5,5) is a barrier wall, but the oracle says the wall block is passable (e.g. a
        // decorative solid that the gameplay mod treats as air).
        BlockStateOracle doorPassable = (x, y, z, passableByDefault) ->
                (x == 8 && y == 5 && z == 5) ? BlockClassification.PASSABLE : null;
        PlatformHost h = new PlatformHost(w, PlatformHarness.config().build());
        try {
            h.registerBlockStateOracle(doorPassable);
            assertTrue(h.isTakeoverMode());
            assertEquals("NOT_STARTED", h.status());
            assertEquals("NOT_STARTED", h.query(5, 5, 5).reason());
            assertFalse(h.tick(), "registering before start must not auto-start the host");
            assertFalse(h.isQuiescent());

            h.start();
            assertTrue(h.isQuiescent());
            assertEquals(1L, h.epoch());
            assertEquals("RUNNING", h.status());
            assertFalse(w.getPassable(8, 5, 5), "the world block itself is still a barrier");
            assertFalse(h.appliedMap().isBarrier(8, 5, 5), "the oracle made the wall cell PASSABLE in the map");
            assertTrue(h.stats().contains("policy=platform-v1+takeover"), h.stats());

            PlatformQueryResult opened = h.query(5, 5, 5);
            assertEquals(PlatformVerdict.OPEN, opened.verdict());
            assertEquals("NOT_STAR_CLOSED", opened.reason(),
                    "opening the +X wall breaks the +X barrier for the interior y=5,z=5 rod");
            assertFalse(opened.a());
            assertEquals(1, opened.groupsTouching().length,
                    "the rod cell touches the remaining OPEN A group created by the oracle-opened wall");
            PlatformQueryResult door = h.query(8, 5, 5);
            assertEquals(PlatformVerdict.OPEN, door.verdict());
            assertEquals("NOT_STAR_CLOSED", door.reason());
            assertFalse(door.a());
            assertFalse(door.barrier());
            List<PlatformGroupInfo> groups = h.groups();
            assertEquals(1, groups.size());
            assertEquals(120, groups.get(0).size(),
                    "125 interior cells minus the 5-cell rod that lost its +X barrier");
            assertEquals(PlatformVerdict.OPEN, groups.get(0).verdict());
            assertEquals(opened.groupsTouching()[0], groups.get(0).id());
            assertEngineConsistent(h);

            // Removing the oracle rescans with the world default and closes the box again.
            assertTrue(h.unregisterBlockStateOracle(doorPassable));
            assertEquals("RESCAN_PENDING", h.query(5, 5, 5).reason());
            assertTrue(h.flushNow(5000), h.stats());
            assertEquals(2L, h.epoch());
            PlatformQueryResult sealed = h.query(5, 5, 5);
            assertEquals(PlatformVerdict.SEALED, sealed.verdict());
            assertEquals(125, sealed.groupSize());
            assertEquals(1, h.groups().size());
            assertEquals(125, h.groups().get(0).size());
            assertTrue(h.appliedMap().isBarrier(8, 5, 5));
            assertFalse(h.isTakeoverMode());
            assertEngineConsistent(h);
        } finally {
            h.close();
        }
    }

    @Test
    void oraclePriorityOrderDeferralAndExceptions() {
        FakeWorld w = PlatformHarness.sealedBoxWorld();
        PlatformHost h = PlatformHarness.startedHost(w);
        try {
            BlockStateOracle mid = barrierAt(5, 5, 5);            // wants the centre as barrier
            BlockStateOracle high = (x, y, z, p) ->                 // outranks mid: centre stays passable
                    (x == 5 && y == 5 && z == 5) ? BlockClassification.PASSABLE : null;
            BlockStateOracle throwing = (x, y, z, p) -> {           // highest priority, always throws
                throw new IllegalStateException("oracle boom");
            };
            h.registerBlockStateOracle(mid, 10);
            h.registerBlockStateOracle(high, 20);
            h.registerBlockStateOracle(throwing, 30);
            assertEquals(List.of(throwing, high, mid), h.blockStateOracles(),
                    "higher priority first; registration order breaks ties");

            assertTrue(h.tick());
            assertTrue(h.flushNow(5000), h.stats());
            // throwing is tried first and errors; high answers PASSABLE at (5,5,5), so the group stays whole.
            PlatformQueryResult q = h.query(5, 5, 5);
            assertEquals(PlatformVerdict.SEALED, q.verdict());
            assertEquals(125, q.groupSize());
            String stats = h.stats();
            assertTrue(stats.contains("oracle=ACTIVE(3)"), stats);
            assertTrue(stats.contains("oracleErrors=32768"), "throwing oracle is consulted once per cell: " + stats);
            assertTrue(stats.contains("lastOracleError="), stats);
            assertTrue(stats.contains("takeover"), stats);

            // Drop the throwing oracle: high still wins over mid.
            assertTrue(h.unregisterBlockStateOracle(throwing));
            assertTrue(h.flushNow(5000), h.stats());
            assertEquals(PlatformVerdict.SEALED, h.query(5, 5, 5).verdict());
            assertEquals(125, h.query(5, 5, 5).groupSize());
            assertTrue(h.stats().contains("oracle=ACTIVE(2)"), h.stats());

            // Drop high: mid's BARRIER at (5,5,5) now takes effect.
            assertTrue(h.unregisterBlockStateOracle(high));
            assertTrue(h.flushNow(5000), h.stats());
            PlatformQueryResult barrier = h.query(5, 5, 5);
            assertEquals(PlatformVerdict.OPEN, barrier.verdict());
            assertEquals("TARGET_NOT_PASSABLE", barrier.reason());
            assertTrue(barrier.barrier());
            PlatformQueryResult air = h.query(3, 5, 5);
            assertEquals(PlatformVerdict.SEALED, air.verdict());
            assertEquals(124, air.groupSize());
            assertEquals(1, h.groups().size());
            assertEquals(124, h.groups().get(0).size());
            assertEngineConsistent(h);

            // Drop mid: back to the world default (all 125 interior cells passable and sealed).
            assertTrue(h.unregisterBlockStateOracle(mid));
            assertTrue(h.flushNow(5000), h.stats());
            assertFalse(h.isTakeoverMode());
            assertEquals(PlatformVerdict.SEALED, h.query(5, 5, 5).verdict());
            assertEquals(125, h.query(5, 5, 5).groupSize());
            assertTrue(h.stats().contains("oracle=off"), h.stats());
            assertEngineConsistent(h);
        } finally {
            h.close();
        }
    }

    @Test
    void oracleSeesWorldDefaultAndAllDeferFallsBackToIt() {
        FakeWorld w = PlatformHarness.sealedBoxWorld();
        PlatformHost h = PlatformHarness.startedHost(w);
        try {
            AtomicInteger calls = new AtomicInteger();
            AtomicInteger mismatches = new AtomicInteger();
            AtomicInteger worldPassable = new AtomicInteger();
            BlockStateOracle observer = (x, y, z, passableByDefault) -> {
                calls.incrementAndGet();
                boolean actual = w.isPassable(x, y, z);
                if (actual != passableByDefault) {
                    mismatches.incrementAndGet();
                }
                if (passableByDefault) {
                    worldPassable.incrementAndGet();
                }
                return null; // defer everything -> world default
            };
            h.registerBlockStateOracle(observer, 7);
            assertTrue(h.flushNow(5000), h.stats());
            assertEquals(32 * 32 * 32, calls.get(), "every world cell (and only world cells) is classified once per scan");
            assertEquals(0, mismatches.get(), "passableByDefault is exactly world.isPassable(x,y,z)");
            assertEquals(32 * 32 * 32 - 7 * 7 * 7 + 125, worldPassable.get(),
                    "all cells are passable except the 218 barrier shell cells");
            String stats = h.stats();
            assertTrue(stats.contains("oracleDeferred=32768"), stats);
            assertTrue(stats.contains("oracleErrors=0"), stats);
            // All-deferred observations change nothing: the box is still the sealed 125-cell group.
            assertEquals(PlatformVerdict.SEALED, h.query(5, 5, 5).verdict());
            assertEquals(125, h.query(5, 5, 5).groupSize());

            // An oracle can also turn ordinary passable cells into barriers for the engine.
            BlockStateOracle passableToBarrier = (x, y, z, passableByDefault) ->
                    passableByDefault ? BlockClassification.BARRIER : null;
            h.registerBlockStateOracle(passableToBarrier, 50);
            assertTrue(h.flushNow(5000), h.stats());
            assertTrue(h.isQuiescent());
            assertTrue(h.appliedMap().barrierCount() == 32L * 32 * 32,
                    "every passable world cell was reclassified as barrier");
            PlatformQueryResult allBarrier = h.query(5, 5, 5);
            assertEquals(PlatformVerdict.OPEN, allBarrier.verdict());
            assertEquals("TARGET_NOT_PASSABLE", allBarrier.reason());
            assertTrue(allBarrier.barrier());
            assertTrue(h.groups().isEmpty());
            assertEngineConsistent(h);

            // Removing both oracles restores the world-default 125-cell sealed box.
            assertTrue(h.unregisterBlockStateOracle(passableToBarrier));
            assertTrue(h.unregisterBlockStateOracle(observer));
            assertTrue(h.flushNow(5000), h.stats());
            PlatformQueryResult restored = h.query(5, 5, 5);
            assertEquals(PlatformVerdict.SEALED, restored.verdict());
            assertEquals(125, restored.groupSize());
            assertNull(restored.reason());
            assertTrue(h.isQuiescent());
            assertEngineConsistent(h);
        } finally {
            h.close();
        }
    }

    @Test
    void oraclePriorityMethodIsUsedBySingleArgumentRegistration() {
        FakeWorld w = PlatformHarness.sealedBoxWorld();
        PlatformHost h = PlatformHarness.startedHost(w);
        try {
            BlockStateOracle low = new BlockStateOracle() {
                @Override
                public BlockClassification classify(int x, int y, int z, boolean passableByDefault) {
                    return (x == 5 && y == 5 && z == 5) ? BlockClassification.BARRIER : null;
                }

                @Override
                public int priority() {
                    return 1;
                }
            };
            BlockStateOracle high = new BlockStateOracle() {
                @Override
                public BlockClassification classify(int x, int y, int z, boolean passableByDefault) {
                    return (x == 5 && y == 5 && z == 5) ? BlockClassification.PASSABLE : null;
                }

                @Override
                public int priority() {
                    return 5;
                }
            };
            h.registerBlockStateOracle(low);
            h.registerBlockStateOracle(high);
            assertEquals(List.of(high, low), h.blockStateOracles());
            assertTrue(h.flushNow(5000), h.stats());
            assertEquals(PlatformVerdict.SEALED, h.query(5, 5, 5).verdict(),
                    "priority()==5 oracle answers PASSABLE before the priority()==1 oracle");
            assertEquals(125, h.query(5, 5, 5).groupSize());
        } finally {
            h.close();
        }
    }
}
