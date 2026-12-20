package dev.starbeam.core;

import dev.starbeam.core.column.ColumnMask;
import dev.starbeam.core.column.ColumnResult;
import dev.starbeam.core.column.RaySegment;
import dev.starbeam.core.column.RaySegments;
import dev.starbeam.core.column.RayOutcome;
import dev.starbeam.core.geometry.Axis;
import dev.starbeam.core.geometry.Direction;
import dev.starbeam.core.geometry.Geometry;
import dev.starbeam.core.geometry.WorldPos;
import org.junit.jupiter.api.Test;

import java.util.Random;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

class GeometryAndColumnTest {

    @Test
    void directionBitsAndAxisMasksFollowTheSpec() {
        assertEquals(0, Direction.POS_X.ordinal());
        assertEquals(1, Direction.NEG_X.ordinal());
        assertEquals(5, Direction.NEG_Z.ordinal());
        assertEquals(63, Direction.ALL_MASK);

        assertEquals(0b000001, Direction.POS_X.bit());
        assertEquals(0b000010, Direction.NEG_X.bit());
        assertEquals(0b000100, Direction.POS_Y.bit());
        assertEquals(0b100000, Direction.NEG_Z.bit());

        assertEquals(0b000011, Direction.axisMask(Axis.X));
        assertEquals(0b001100, Direction.axisMask(Axis.Y));
        assertEquals(0b110000, Direction.axisMask(Axis.Z));
        assertEquals(0b111, 0b001 | 0b010 | 0b100); // 3-bit compression: all three axes = 7, not 8

        for (Direction d : Direction.all()) {
            assertEquals(d, d.opposite().opposite());
            assertEquals(-d.dx, d.opposite().dx);
            assertEquals(Axis.X, Direction.POS_X.opposite().axis);
        }
    }

    @Test
    void sectorGeometryMatchesTheMemoryStory() {
        assertEquals(1024, Geometry.SECTOR_SIZE);
        assertEquals(16, Geometry.FINE_SIZE);
        assertEquals(64, Geometry.COARSE_SIZE);
        assertEquals(64, Geometry.FINE_PAGES_PER_AXIS);
        assertEquals(16, Geometry.COARSE_CELLS_PER_AXIS);
        assertEquals(262_144, Geometry.FINE_PAGE_COUNT);
        assertEquals(4_096, Geometry.COARSE_CELL_COUNT);
        assertEquals(1L << 30, Geometry.CELL_COUNT);
        assertEquals(128L * 1024 * 1024, Geometry.RAW_PRESENCE_BITMAP_BYTES);
        assertEquals(4096, Geometry.FINE_PAGE_BITS);
        assertEquals(262_144, Geometry.COARSE_CELL_BITS);
    }

    @Test
    void packedRoundTripAndIndices() {
        WorldPos[] positions = {
                WorldPos.of(0, 0, 0),
                WorldPos.of(1, 2, 3),
                WorldPos.of(15, 0, 0),
                WorldPos.of(16, 0, 0),
                WorldPos.of(0, 0, 16),
                WorldPos.of(0, 16, 0),
                WorldPos.of(1023, 1023, 1023),
                WorldPos.of(513, 777, 1011)
        };
        for (WorldPos p : positions) {
            assertEquals(p, WorldPos.fromPacked(p.packed()), "round trip " + p);
            assertEquals(p.packed(), p.linearIndex());
        }

        assertEquals(31, WorldPos.of(31, 0, 0).linearIndex());
        assertEquals(32, WorldPos.of(32, 0, 0).linearIndex());
        assertEquals(1024, WorldPos.of(0, 0, 1).linearIndex());
        assertEquals(1 << 20, WorldPos.of(0, 1, 0).linearIndex());

        // Fine-page indices follow x-fastest, then z, then y; 6 bits per axis.
        assertEquals(0, WorldPos.of(0, 0, 0).finePageIndex());
        assertEquals(1, WorldPos.of(16, 0, 0).finePageIndex());
        assertEquals(64, WorldPos.of(0, 0, 16).finePageIndex());
        assertEquals(4096, WorldPos.of(0, 16, 0).finePageIndex());
        assertEquals(262_143, WorldPos.of(1023, 1023, 1023).finePageIndex());

        // Coarse cells: 4 bits per axis, 64 blocks per step.
        assertEquals(0, WorldPos.of(63, 63, 63).coarseCellIndex());
        assertEquals(1, WorldPos.of(64, 0, 0).coarseCellIndex());
        assertEquals(16, WorldPos.of(0, 0, 64).coarseCellIndex());
        assertEquals(256, WorldPos.of(0, 64, 0).coarseCellIndex());
        assertEquals(4095, WorldPos.of(1023, 1023, 1023).coarseCellIndex());

        // Cross-check page/coarse containment for a spot-check set.
        Random random = new Random(0x57A2BEA3L);
        for (int i = 0; i < 10_000; i++) {
            int x = random.nextInt(1024);
            int y = random.nextInt(1024);
            int z = random.nextInt(1024);
            assertEquals(WorldPos.of(x, y, z), WorldPos.fromPacked(new WorldPos(x, y, z).packed()));
            int coarse = Geometry.coarseCellIndex(x, y, z);
            int page = Geometry.finePageIndex(x, y, z);
            assertEquals(coarse, Geometry.coarseCellIndex((x >>> 6) << 6, (y >>> 6) << 6, (z >>> 6) << 6));
            assertTrue(page >= 0 && page < Geometry.FINE_PAGE_COUNT);
            assertTrue(coarse >= 0 && coarse < Geometry.COARSE_CELL_COUNT);
        }
    }

    @Test
    void outOfSectorPositionsCannotBePacked() {
        WorldPos outside = WorldPos.of(-1, 0, 0);
        assertFalse(outside.isInSector());
        assertThrows(IllegalArgumentException.class, outside::packed);
        assertThrows(IllegalArgumentException.class, () -> WorldPos.of(1024, 0, 0).finePageIndex());
        assertThrows(IllegalArgumentException.class, () -> WorldPos.fromPacked(1L << 30));
        assertTrue(WorldPos.of(1023, 0, 0).offset(Direction.POS_X).offset(0, 0, 0).x() == 1024);
        assertFalse(WorldPos.of(1023, 0, 0).offset(Direction.POS_X).isInSector());
    }

    @Test
    void columnMasksAndTriStateResults() {
        ColumnMask mask = ColumnMask.of(Direction.POS_X, Direction.NEG_X);
        assertTrue(mask.has(Direction.POS_X));
        assertFalse(mask.has(Direction.POS_Y));
        assertEquals(2, mask.count());
        assertEquals(ColumnMask.ALL, mask.or(ColumnMask.of(Direction.POS_Y, Direction.NEG_Y,
                Direction.POS_Z, Direction.NEG_Z)));
        assertTrue(ColumnMask.ALL.allAxesClosed());
        assertFalse(mask.allAxesClosed());
        assertThrows(IllegalArgumentException.class, () -> new ColumnMask(1 << 6));

        ColumnResult known = ColumnResult.known(ColumnMask.ALL);
        assertTrue(known.allSixHit());
        assertTrue(known.isFullyKnown());
        assertEquals(RayOutcome.HIT, known.outcome(Direction.NEG_Z));

        ColumnResult partial = new ColumnResult(
                ColumnMask.of(Direction.POS_X),
                ColumnMask.of(Direction.POS_Y, Direction.NEG_Z));
        assertEquals(RayOutcome.HIT, partial.outcome(Direction.POS_X));
        assertEquals(RayOutcome.UNKNOWN, partial.outcome(Direction.POS_Y));
        assertEquals(RayOutcome.UNKNOWN, partial.outcome(Direction.NEG_Z));
        assertEquals(RayOutcome.MISS, partial.outcome(Direction.NEG_X));
        assertFalse(partial.allSixHit());
        assertTrue(partial.hasUnknown());

        assertThrows(IllegalArgumentException.class, () -> new ColumnResult(
                ColumnMask.single(Direction.POS_X), ColumnMask.single(Direction.POS_X)));
        assertEquals(ColumnResult.ALL_MISS, ColumnResult.known(ColumnMask.NONE));
    }

    @Test
    void raySegmentValueTypesEnforceTheirInvariants() {
        RaySegment segment = new RaySegment(Direction.POS_X, WorldPos.of(1, 2, 3), 2, 5, true);
        assertFalse(segment.isEmpty());
        assertThrows(IllegalArgumentException.class,
                () -> new RaySegment(Direction.POS_X, WorldPos.of(1, 2, 3), 2, 5, false));
        assertThrows(IllegalArgumentException.class,
                () -> new RaySegment(Direction.POS_X, WorldPos.of(1, 2, 3), 6, 5, true));
        assertThrows(IllegalArgumentException.class,
                () -> new RaySegment(Direction.POS_X, WorldPos.of(1, 2, 3), -1, 5, true));

        java.util.List<RaySegment> ordered = new java.util.ArrayList<>();
        for (Direction direction : Direction.all()) {
            ordered.add(new RaySegment(direction, WorldPos.of(1, 2, 3), 0, 0, false));
        }
        RaySegments segments = new RaySegments(ordered);
        assertEquals(Direction.NEG_Z, segments.forDirection(Direction.NEG_Z).direction());
        assertEquals(6, segments.inDirectionOrder().size());
        assertThrows(UnsupportedOperationException.class,
                () -> segments.inDirectionOrder().add(ordered.get(0)));
        assertThrows(IllegalArgumentException.class,
                () -> new RaySegments(ordered.subList(0, 5)));
        java.util.List<RaySegment> reversed = new java.util.ArrayList<>(ordered);
        java.util.Collections.reverse(reversed);
        assertThrows(IllegalArgumentException.class, () -> new RaySegments(reversed));
    }
}
