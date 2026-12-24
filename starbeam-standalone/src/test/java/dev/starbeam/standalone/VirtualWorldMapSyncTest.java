package dev.starbeam.standalone;

import dev.starbeam.engine.BinaryStarMap;
import org.junit.jupiter.api.Test;

import java.util.Random;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

/**
 * The bulk map-to-world sync replaces the old per-cell O(volume) loop used by archive loads. It must
 * be bit-exact for both world storage conventions (passable-default / barrier-default), for full
 * worlds and arbitrary sub-slices (including unaligned origins), and must leave the world untouched
 * when the slice does not fit.
 */
class VirtualWorldMapSyncTest {
    private static BinaryStarMap randomMap(int side, boolean passableDefault, long seed) {
        BinaryStarMap m = new BinaryStarMap(side, side, side);
        if (passableDefault) {
            m.resetAllPassable();
        }
        Random rnd = new Random(seed);
        // Random mixed pages.
        int n = Math.max(500, side * side * side / 8);
        for (int i = 0; i < n; i++) {
            m.setBarrier(rnd.nextInt(side), rnd.nextInt(side), rnd.nextInt(side), rnd.nextBoolean());
        }
        if (side >= 32) {
            // Force a full ALL_BARRIER page and a full ALL_PASSABLE page so uniform-page paths are hit.
            for (int y = 0; y < 16; y++) {
                for (int z = 0; z < 16; z++) {
                    for (int x = 0; x < 16; x++) {
                        m.setBarrier(x, y, z, true);
                        m.setBarrier(16 + x, 16 + y, 16 + z, false);
                    }
                }
            }
        }
        return m;
    }

    private static void assertWorldEqualsMap(VirtualWorld w, BinaryStarMap m, int ox, int oy, int oz, String ctx) {
        for (int y = 0; y < w.sizeY(); y++) {
            for (int z = 0; z < w.sizeZ(); z++) {
                for (int x = 0; x < w.sizeX(); x++) {
                    boolean inSlice = x >= ox && x < ox + m.sizeX() && y >= oy && y < oy + m.sizeY()
                            && z >= oz && z < oz + m.sizeZ();
                    boolean want = inSlice ? m.isBarrier(x - ox, y - oy, z - oz) : w.isBarrier(x, y, z);
                    boolean got = w.isBarrier(x, y, z);
                    if (inSlice && got != want) {
                        throw new AssertionError(ctx + ": world/map mismatch at " + x + "," + y + "," + z
                                + " got=" + got + " want=" + want);
                    }
                }
            }
        }
    }

    private static boolean[][][] snapshot(VirtualWorld w) {
        boolean[][][] s = new boolean[w.sizeX()][w.sizeY()][w.sizeZ()];
        for (int y = 0; y < w.sizeY(); y++) {
            for (int z = 0; z < w.sizeZ(); z++) {
                for (int x = 0; x < w.sizeX(); x++) {
                    s[x][y][z] = w.isBarrier(x, y, z);
                }
            }
        }
        return s;
    }

    @Test
    void fullWorldSyncIsBitExactForBothStorageConventions() {
        for (int mode = 0; mode < 2; mode++) {
            boolean passableDefault = mode == 0;
            VirtualWorld world = new VirtualWorld("full-" + passableDefault, 48, 48, 48, !passableDefault);
            // Pre-fill the world with the opposite classification to prove the sync replaces it.
            for (int y = 0; y < 48; y++) {
                for (int z = 0; z < 48; z++) {
                    for (int x = 0; x < 48; x++) {
                        world.setBarrier(x, y, z, passableDefault);
                    }
                }
            }
            BinaryStarMap map = randomMap(48, passableDefault, 1234L + mode);
            world.replaceRegionFromMap(map, 0, 0, 0);
            assertWorldEqualsMap(world, map, 0, 0, 0, "full mode=" + mode);
            assertEquals(map.barrierCount(), world.barrierCount(), "barrier count mode=" + mode);
            assertEquals(map.passableCount(), world.totalCells() - world.barrierCount());

            // Mutate the map (including clearing/setting whole rows) and sync again; the world follows.
            for (int i = 0; i < 200; i++) {
                map.setBarrier(i % 48, (i * 7) % 48, (i * 13) % 48, (i & 1) == 0);
            }
            world.replaceRegionFromMap(map, 0, 0, 0);
            assertWorldEqualsMap(world, map, 0, 0, 0, "full resync mode=" + mode);
            assertEquals(map.barrierCount(), world.barrierCount(), "barrier count after resync mode=" + mode);
        }
    }

    @Test
    void subSliceSyncOnlyChangesTheSliceForBothConventions() {
        for (int mode = 0; mode < 2; mode++) {
            boolean passableDefault = mode == 0;
            VirtualWorld world = new VirtualWorld("slice-" + passableDefault, 48, 48, 48, !passableDefault);
            // Distinct pattern everywhere, including inside the slice: cells inside must be replaced.
            for (int y = 0; y < 48; y++) {
                for (int z = 0; z < 48; z++) {
                    for (int x = 0; x < 48; x++) {
                        world.setBarrier(x, y, z, ((x + 2 * y + 3 * z) & 7) < 2);
                    }
                }
            }
            BinaryStarMap map = randomMap(16, passableDefault, 77L + mode);
            int ox = 16;
            int oy = 8;
            int oz = 16;
            boolean[][][] expected = snapshot(world);
            for (int y = 0; y < 16; y++) {
                for (int z = 0; z < 16; z++) {
                    for (int x = 0; x < 16; x++) {
                        expected[ox + x][oy + y][oz + z] = map.isBarrier(x, y, z);
                    }
                }
            }
            world.replaceRegionFromMap(map, ox, oy, oz);
            for (int y = 0; y < 48; y++) {
                for (int z = 0; z < 48; z++) {
                    for (int x = 0; x < 48; x++) {
                        boolean got = world.isBarrier(x, y, z);
                        if (got != expected[x][y][z]) {
                            throw new AssertionError("slice mode=" + mode + " mismatch at " + x + "," + y + "," + z
                                    + " got=" + got + " want=" + expected[x][y][z]);
                        }
                    }
                }
            }
            // Sync a second, unaligned slice and check the first slice is preserved.
            BinaryStarMap map2 = randomMap(16, passableDefault, 99L + mode);
            boolean[][][] expected2 = snapshot(world);
            int ox2 = 5;
            int oy2 = 3;
            int oz2 = 7;
            for (int y = 0; y < 16; y++) {
                for (int z = 0; z < 16; z++) {
                    for (int x = 0; x < 16; x++) {
                        expected2[ox2 + x][oy2 + y][oz2 + z] = map2.isBarrier(x, y, z);
                    }
                }
            }
            world.replaceRegionFromMap(map2, ox2, oy2, oz2);
            for (int y = 0; y < 48; y++) {
                for (int z = 0; z < 48; z++) {
                    for (int x = 0; x < 48; x++) {
                        boolean got = world.isBarrier(x, y, z);
                        if (got != expected2[x][y][z]) {
                            throw new AssertionError("unaligned slice mode=" + mode + " mismatch at " + x + "," + y
                                    + "," + z + " got=" + got + " want=" + expected2[x][y][z]);
                        }
                    }
                }
            }
        }
    }

    @Test
    void invalidSliceIsRejectedWithoutMutatingTheWorld() {
        VirtualWorld world = VirtualWorld.cube("guard", 32);
        for (int y = 0; y < 32; y++) {
            for (int z = 0; z < 32; z++) {
                for (int x = 0; x < 32; x++) {
                    world.setBarrier(x, y, z, ((x + y + z) & 3) == 0);
                }
            }
        }
        boolean[][][] before = snapshot(world);
        BinaryStarMap map = randomMap(32, true, 5L);
        assertThrows(IllegalArgumentException.class, () -> world.replaceRegionFromMap(map, 16, 0, 0));
        assertThrows(IllegalArgumentException.class, () -> world.replaceRegionFromMap(map, 0, 0, -1));
        assertThrows(IllegalArgumentException.class, () -> world.replaceRegionFromMap(null, 0, 0, 0));
        for (int y = 0; y < 32; y++) {
            for (int z = 0; z < 32; z++) {
                for (int x = 0; x < 32; x++) {
                    assertEquals(before[x][y][z], world.isBarrier(x, y, z),
                            "world must be untouched after rejected slice at " + x + "," + y + "," + z);
                }
            }
        }
    }
}
