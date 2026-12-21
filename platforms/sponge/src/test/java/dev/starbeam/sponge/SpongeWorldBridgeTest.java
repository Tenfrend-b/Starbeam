package dev.starbeam.sponge;

import dev.starbeam.platform.PlatformConfig;
import dev.starbeam.platform.PlatformHost;
import dev.starbeam.platform.api.PlatformQueryResult;
import dev.starbeam.platform.api.PlatformVerdict;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Exercises {@link SpongePlatformWorld}'s region mapping and passability seam against the real
 * shared {@link PlatformHost} without a Sponge server: a 32^3 region is placed at a non-zero origin
 * and backed by an injected sampler keyed by <b>host-world</b> coordinates, mirroring the sealed-box
 * fixture used by the platform tests. (The full shared runtime over Sponge-equivalent fake worlds is
 * covered by {@link SpongePlatformServiceTest}; the Sponge plugin glue itself is exercised live on
 * SpongeVanilla 1.20.6 - see README.)
 */
class SpongeWorldBridgeTest {
    private static final int OX = 100;
    private static final int OY = 50;
    private static final int OZ = -20;
    private static final int SIZE = 32;
    private static final int WALL_LOW = 2;
    private static final int WALL_HIGH = 8;

    /** Mutable fake "Sponge world": all passable, with a barrier box shell at local 2..8. */
    private static final class FakeSpongeWorld {
        final boolean[][][] barrier = new boolean[SIZE][SIZE][SIZE];

        FakeSpongeWorld() {
            for (int y = WALL_LOW; y <= WALL_HIGH; y++) {
                for (int z = WALL_LOW; z <= WALL_HIGH; z++) {
                    for (int x = WALL_LOW; x <= WALL_HIGH; x++) {
                        barrier[x][y][z] = x == WALL_LOW || x == WALL_HIGH
                                || y == WALL_LOW || y == WALL_HIGH
                                || z == WALL_LOW || z == WALL_HIGH;
                    }
                }
            }
        }

        /** Sampler as seen by the adapter: world coords in, passable out. */
        boolean isPassableAtWorld(int wx, int wy, int wz) {
            int x = wx - OX;
            int y = wy - OY;
            int z = wz - OZ;
            if (x < 0 || y < 0 || z < 0 || x >= SIZE || y >= SIZE || z >= SIZE) {
                return false;
            }
            return !barrier[x][y][z];
        }

        void setWallPassable(int lx, int ly, int lz, boolean passable) {
            barrier[lx][ly][lz] = !passable;
        }
    }

    private static final class Started {
        final SpongePlatformWorld bridge;
        final PlatformHost host;

        Started(SpongePlatformWorld bridge, PlatformHost host) {
            this.bridge = bridge;
            this.host = host;
        }
    }

    private static Started start(FakeSpongeWorld world) {
        SpongePlatformWorld bridge = new SpongePlatformWorld("bridge-test", OX, OY, OZ, SIZE, SIZE, SIZE,
                world::isPassableAtWorld);
        PlatformConfig pc = PlatformConfig.builder()
                .regionId("bridge-test")
                .worldName("minecraft:overworld")
                .origin(OX, OY, OZ)
                .queueCapacity(64)
                .flushTimeoutMillis(5000)
                .policyVersion("sponge-test")
                .autoResyncOnOverload(true)
                .build();
        PlatformHost host = new PlatformHost(bridge, pc);
        host.start();
        return new Started(bridge, host);
    }

    @Test
    void worldBridgeReadsLiveBlocksAtOriginAndDiffsNotifiedChanges() {
        FakeSpongeWorld world = new FakeSpongeWorld();
        Started started = start(world);
        SpongePlatformWorld bridge = started.bridge;
        PlatformHost host = started.host;
        try {
            // Region extents / label / origin+size mapping (test seam is read-only).
            assertEquals(SIZE, bridge.sizeX());
            assertEquals(SIZE, bridge.sizeY());
            assertEquals(SIZE, bridge.sizeZ());
            assertEquals("bridge-test", bridge.name());
            assertFalse(bridge.isWritable(), "the registry-free test seam is read-only");
            assertFalse(bridge.setBlock(5, 5, 5, "STONE"), "test seam rejects writes");
            assertTrue(bridge.isPassable(5, 5, 5), "interior cell is passable");
            assertFalse(bridge.isPassable(2, 5, 5), "box shell cell is a barrier");
            assertFalse(bridge.isPassable(-1, 5, 5), "out-of-domain reads are fail-closed");
            assertFalse(bridge.isPassable(SIZE + 5, 5, 5));
            assertEquals(OX + 5, bridge.toWorld(5, 5, 5)[0]);
            assertEquals(OY + 5, bridge.toWorld(5, 5, 5)[1]);
            assertEquals(OZ + 5, bridge.toWorld(5, 5, 5)[2]);
            assertEquals(null, bridge.toWorld(-1, 0, 0));

            // Fresh sealed state for the 5^3 interior.
            PlatformQueryResult sealed = host.query(5, 5, 5);
            assertEquals(PlatformVerdict.SEALED, sealed.verdict());
            assertTrue(sealed.isSealed());
            assertEquals(125, sealed.groupSize());
            assertTrue(sealed.a());
            assertFalse(sealed.barrier());
            assertEquals(63, sealed.columnHitMask());
            assertTrue(sealed.allSixHit());
            assertEquals(1, host.groups().size());
            assertEquals(125, host.groups().get(0).size());
            assertEquals("bridge-test", host.groups().get(0).regionId());

            // A barrier cell is OPEN(TARGET_NOT_PASSABLE); outside passable air is OPEN(NOT_STAR_CLOSED).
            PlatformQueryResult wall = host.query(2, 5, 5);
            assertEquals(PlatformVerdict.OPEN, wall.verdict());
            assertEquals("TARGET_NOT_PASSABLE", wall.reason());
            assertTrue(wall.barrier());
            PlatformQueryResult openAir = host.query(0, 0, 0);
            assertEquals(PlatformVerdict.OPEN, openAir.verdict());
            assertEquals("NOT_STAR_CLOSED", openAir.reason());
            assertFalse(openAir.a());

            // Out-of-domain local coords are rejected by the host.
            assertEquals(PlatformVerdict.UNAVAILABLE, host.query(-1, 5, 5).verdict());
            assertEquals("OUT_OF_DOMAIN", host.query(-1, 5, 5).reason());
            assertEquals("OUT_OF_DOMAIN", host.query(5, SIZE, 5).reason());

            // A world edit that is not notified is invisible until notified (notifications are hints).
            world.setWallPassable(WALL_HIGH, 5, 5, true);
            assertEquals(PlatformVerdict.SEALED, host.query(5, 5, 5).verdict(),
                    "an unnotified edit must not change the applied map");

            // This is what the ChangeBlockEvent.Post listener does after converting world->local.
            host.notifyBlockChanged(WALL_HIGH, 5, 5);
            assertEquals(1, host.pendingCount());
            PlatformQueryResult pending = host.query(5, 5, 5);
            assertEquals(PlatformVerdict.PENDING, pending.verdict());
            assertEquals("PENDING_BLOCK_CHANGES", pending.reason());
            assertTrue(host.groups().isEmpty(), "no stale SEALED groups while PENDING");

            // The server tick task calls host.tick(); flushNow drives tick() and waits for the worker.
            assertTrue(host.flushNow(5000), "batch must apply: " + host.stats());
            PlatformQueryResult opened = host.query(5, 5, 5);
            assertEquals(PlatformVerdict.OPEN, opened.verdict());
            assertEquals("NOT_STAR_CLOSED", opened.reason());
            assertEquals(62, opened.columnHitMask());
            assertFalse(opened.allSixHit());
            assertEquals(1, opened.groupsTouching().length);
            // The remaining 120 star-closed A cells still form one group, but it is OPEN (the
            // 5-cell rod that lost its +X barrier is passable non-A air touching the group).
            assertEquals(1, host.groups().size());
            assertEquals(120, host.groups().get(0).size());
            assertEquals(PlatformVerdict.OPEN, host.groups().get(0).verdict());

            // Re-sealing the wall restores the same sealed 125-cell group through another notify+tick cycle.
            world.setWallPassable(WALL_HIGH, 5, 5, false);
            host.notifyBlockChanged(WALL_HIGH, 5, 5);
            assertTrue(host.flushNow(5000), "re-seal batch must apply: " + host.stats());
            PlatformQueryResult resealed = host.query(5, 5, 5);
            assertEquals(PlatformVerdict.SEALED, resealed.verdict());
            assertEquals(125, resealed.groupSize());
            assertEquals(1, host.groups().size());
        } finally {
            host.close();
        }
    }
}
