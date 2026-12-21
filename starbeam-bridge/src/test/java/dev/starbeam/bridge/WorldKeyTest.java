package dev.starbeam.bridge;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotEquals;

/** Round-trip and collision checks for the shared world-coordinate pending key. */
class WorldKeyTest {

    @Test
    void roundTripsPositiveNegativeAndBoundaryCoordinates() {
        int[][] samples = {
                {0, 0, 0}, {1, 64, -1}, {-1, -1, -1}, {512, 512, 512}, {-512, 320, -2048},
                {33_554_431, 2_047, 33_554_431}, {-33_554_432, -2_048, -33_554_432},
                {1_000_000, 100, -1_000_000}, {42, 0, 0}, {0, 0, 42}, {0, 42, 0}
        };
        for (int[] p : samples) {
            long key = WorldKey.pack(p[0], p[1], p[2]);
            assertArrayEquals(p, WorldKey.unpack(key), "round trip for " + p[0] + "," + p[1] + "," + p[2]);
        }
    }

    @Test
    void distinctCoordinatesProduceDistinctKeys() {
        assertNotEquals(WorldKey.pack(1, 0, 0), WorldKey.pack(0, 1, 0));
        assertNotEquals(WorldKey.pack(1, 0, 0), WorldKey.pack(0, 0, 1));
        assertNotEquals(WorldKey.pack(0, 1, 0), WorldKey.pack(0, 0, 1));
        assertNotEquals(WorldKey.pack(-1, 0, 0), WorldKey.pack(1, 0, 0));
    }

    @Test
    void repeatedPackIsStableForTheCoalescerPendingSet() {
        long a = WorldKey.pack(100, 70, -30);
        long b = WorldKey.pack(100, 70, -30);
        assertEquals(a, b);
        assertEquals(0, Long.bitCount(a ^ b));
    }
}
