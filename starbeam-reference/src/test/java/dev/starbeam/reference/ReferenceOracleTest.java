package dev.starbeam.reference;

import dev.starbeam.core.column.ColumnMask;
import dev.starbeam.core.column.ColumnResult;
import dev.starbeam.core.column.RaySegment;
import dev.starbeam.core.column.RaySegments;
import dev.starbeam.core.geometry.Direction;
import dev.starbeam.core.geometry.WorldPos;
import dev.starbeam.seal.api.BoundaryCell;
import dev.starbeam.seal.api.SealGroupView;
import dev.starbeam.seal.api.SealState;
import org.junit.jupiter.api.Test;

import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Executable checks of the formal examples in docs/01-formal-spec.md.
 *
 * <p>These tests exercise the brute-force oracle, not a production engine. They pin down the
 * intended meaning of A/B/group/SEALED and the counterexamples S1 and S2.</p>
 */
class ReferenceOracleTest {

    private static final int WINDOW = 16;
    private static final WorldPos P = WorldPos.of(10, 10, 10);
    private static final Direction[] AXIS_DIRECTIONS = {
            Direction.POS_X, Direction.NEG_X,
            Direction.POS_Y, Direction.NEG_Y,
            Direction.POS_Z, Direction.NEG_Z
    };

    private static void putBarriers(ReferenceWorld world, WorldPos... positions) {
        for (WorldPos pos : positions) {
            world.setBarrier(pos);
        }
    }

    /** Fills the boundary of the inclusive box [lo, hi]^3 with barriers. */
    private static void shell(ReferenceWorld world, int lo, int hi) {
        for (int x = lo; x <= hi; x++) {
            for (int y = lo; y <= hi; y++) {
                for (int z = lo; z <= hi; z++) {
                    boolean onBoundary = x == lo || x == hi || y == lo || y == hi || z == lo || z == hi;
                    if (onBoundary) {
                        world.setBarrier(WorldPos.of(x, y, z));
                    }
                }
            }
        }
    }

    private static void assertOnlyGroup(ReferenceSealSnapshot snapshot, int expectedA, SealState expectedState) {
        assertEquals(1, snapshot.groups().size(), "exactly one seal group");
        SealGroupView group = snapshot.groups().get(0);
        assertEquals(expectedA, group.cellCount(), "|A|");
        assertEquals(expectedState, group.state(), "state");
    }

    @Test
    void t1_emptyWorldHasNoGroupsAndAllRaysMiss() {
        ReferenceWorld world = new ReferenceWorld(WINDOW);
        ColumnResult column = world.columnAt(P);
        assertEquals(ColumnResult.ALL_MISS, column);
        assertFalse(world.isStarClosed(P));

        ReferenceSealSnapshot snapshot = world.snapshot();
        assertTrue(snapshot.groups().isEmpty());
        assertTrue(snapshot.groupAt(P).isEmpty());
    }

    @Test
    void t2_singleCellSealedCavity() {
        ReferenceWorld world = new ReferenceWorld(WINDOW);
        for (Direction direction : AXIS_DIRECTIONS) {
            world.setBarrier(P.offset(direction));
        }

        ColumnResult column = world.columnAt(P);
        assertTrue(column.isFullyKnown());
        assertEquals(ColumnMask.ALL, column.hits());
        assertTrue(world.isStarClosed(P));

        ReferenceSealSnapshot snapshot = world.snapshot();
        assertOnlyGroup(snapshot, 1, SealState.SEALED);
        SealGroupView group = snapshot.groups().get(0);
        assertEquals(6, group.boundaryCount());
        assertEquals(0, group.passableBoundaryCount());
        assertEquals(0, group.unknownBoundaryCount());
        assertEquals(0, group.leakBoundaryCount());
        assertEquals(0, group.unresolvedBoundaryCount());
        assertEquals(6, group.barrierBoundaryCount());
        assertSame(group, snapshot.groupAt(P).orElseThrow());
        assertEquals(P, group.representative());
        assertTrue(group.boundary().stream().allMatch(c -> c instanceof BoundaryCell.Known known
                && known.blockStateId() == ReferenceWorld.STONE));
    }

    @Test
    void t3_starClosedIsNotAirtight_S1() {
        // Six isolated barriers at distance 2 along the axes of P=(10,10,10).
        ReferenceWorld world = worldWithSP1();

        ColumnResult column = world.columnAt(P);
        assertTrue(column.isFullyKnown());
        assertEquals(ColumnMask.ALL, column.hits(), "all six rays hit a barrier at distance 2");
        assertTrue(world.isStarClosed(P));

        ReferenceSealSnapshot snapshot = world.snapshot();
        assertOnlyGroup(snapshot, 1, SealState.OPEN);
        SealGroupView group = snapshot.groups().get(0);
        assertEquals(6, group.boundaryCount());
        assertEquals(6, group.passableBoundaryCount(), "all six face-neighbours of P are air");
        assertEquals(6, group.leakBoundaryCount(), "each face-neighbour has open MISS rays");
        assertEquals(0, group.barrierBoundaryCount());
        assertTrue(group.boundary().stream().allMatch(c -> c instanceof BoundaryCell.Known known
                && known.blockStateId() == ReferenceWorld.AIR
                && known.sealClass() == dev.starbeam.core.block.SealClass.PASSABLE));
    }

    private static ReferenceWorld world() {
        return new ReferenceWorld(WINDOW);
    }

    private static ReferenceWorld worldWithSP1() {
        ReferenceWorld world = world();
        putBarriers(world, WorldPos.of(8, 10, 10), WorldPos.of(12, 10, 10),
                WorldPos.of(10, 8, 10), WorldPos.of(10, 12, 10),
                WorldPos.of(10, 10, 8), WorldPos.of(10, 10, 12));
        return world;
    }

    @Test
    void t4_completeFiveByFiveByFiveRoom() {
        ReferenceWorld world = new ReferenceWorld(WINDOW);
        shell(world, 0, 4);

        ReferenceSealSnapshot snapshot = world.snapshot();
        assertOnlyGroup(snapshot, 27, SealState.SEALED);
        SealGroupView group = snapshot.groups().get(0);
        assertEquals(54, group.boundaryCount(), "six interior faces, 3x3 each");
        assertEquals(54, group.barrierBoundaryCount());
        assertEquals(0, group.passableBoundaryCount());
        assertEquals(0, group.leakBoundaryCount());
        assertEquals(0, group.unknownBoundaryCount());
        assertEquals(0, group.unresolvedBoundaryCount());

        // Every interior cell is star-closed; exterior air is not part of the group.
        for (int x = 1; x <= 3; x++) {
            for (int y = 1; y <= 3; y++) {
                for (int z = 1; z <= 3; z++) {
                    WorldPos pos = WorldPos.of(x, y, z);
                    assertTrue(world.isStarClosed(pos), "interior star-closed " + pos);
                    assertTrue(snapshot.groupAt(pos).isPresent(), "interior in A " + pos);
                }
            }
        }
        assertTrue(snapshot.groupAt(WorldPos.of(2, 5, 2)).isEmpty(), "exterior air is not in A");
        assertTrue(snapshot.groupAt(WorldPos.of(0, 2, 2)).isEmpty(), "shell barrier is not in A");
    }

    @Test
    void t5_t6_oneBlockHoleOpensAndClosingItSealsAgain_S2() {
        ReferenceWorld world = new ReferenceWorld(WINDOW);
        shell(world, 0, 4);
        assertOnlyGroup(world.snapshot(), 27, SealState.SEALED);

        // Remove one wall cell: (0,2,2). This makes the whole x-line inside non-star-closed.
        world.setAir(WorldPos.of(0, 2, 2));
        ReferenceSealSnapshot open = world.snapshot();
        assertOnlyGroup(open, 24, SealState.OPEN);
        SealGroupView openGroup = open.groups().get(0);
        assertEquals(3, openGroup.passableBoundaryCount(),
                "the three same-line air cells (1,2,2),(2,2,2),(3,2,2) are PASSABLE boundary cells");
        assertEquals(3, openGroup.leakBoundaryCount(),
                "each has a known MISS ray through the hole; the leak is confirmed");
        assertTrue(open.groupAt(WorldPos.of(2, 2, 2)).isEmpty(), "(2,2,2) is not star-closed");
        assertTrue(open.groupAt(WorldPos.of(2, 1, 2)).isPresent(), "(2,1,2) remains in A");

        // The passable boundary cells are exactly the three interior air cells on the opened axis.
        List<BoundaryCell> passable = openGroup.boundary().stream()
                .filter(c -> c instanceof BoundaryCell.Known k
                        && k.sealClass() == dev.starbeam.core.block.SealClass.PASSABLE)
                .toList();
        assertEquals(3, passable.size());
        assertTrue(passable.stream().allMatch(c -> c.pos().y() == 2 && c.pos().z() == 2
                && c.pos().x() >= 1 && c.pos().x() <= 3));

        // Put the barrier back: the whole line becomes star-closed again and the room reseals.
        world.setBarrier(WorldPos.of(0, 2, 2));
        ReferenceSealSnapshot resealed = world.snapshot();
        assertOnlyGroup(resealed, 27, SealState.SEALED);
        assertTrue(resealed.groupAt(WorldPos.of(2, 2, 2)).isPresent());
    }

    @Test
    void t7_twoByTwoByTwoCavityWithCyclesIsOneGroup_S4() {
        ReferenceWorld world = new ReferenceWorld(WINDOW);
        shell(world, 0, 3); // 4x4x4 solid cube with 2x2x2 air interior

        ReferenceSealSnapshot snapshot = world.snapshot();
        assertOnlyGroup(snapshot, 8, SealState.SEALED);
        SealGroupView group = snapshot.groups().get(0);
        for (int x = 1; x <= 2; x++) {
            for (int y = 1; y <= 2; y++) {
                for (int z = 1; z <= 2; z++) {
                    assertTrue(snapshot.groupAt(WorldPos.of(x, y, z)).isPresent());
                }
            }
        }
        assertTrue(group.boundaryCount() > 0);
        assertEquals(0, group.passableBoundaryCount());
    }

    @Test
    void columnExcludesTheCentreCell() {
        ReferenceWorld world = new ReferenceWorld(WINDOW);
        // A barrier behind the centre must not be counted as a hit in the opposite direction.
        world.setBarrier(WorldPos.of(5, 5, 5));
        world.setBarrier(WorldPos.of(7, 5, 5));
        WorldPos centre = WorldPos.of(6, 5, 5);

        ColumnResult column = world.columnAt(centre);
        assertTrue(column.isFullyKnown());
        assertEquals(ColumnMask.of(Direction.POS_X, Direction.NEG_X), column.hits());
        assertFalse(world.isStarClosed(centre), "Y/Z rays miss");
    }

    @Test
    void raySegmentsStopBeforeFirstBarrierAndNeverStopAtUnknown() {
        ReferenceWorld world = new ReferenceWorld(WINDOW);
        world.setBarrier(WorldPos.of(5, 5, 5));
        world.setUnknown(WorldPos.of(7, 5, 5));
        world.setBarrier(WorldPos.of(9, 5, 5));

        // From (2,5,5), +X: nearest barrier is at x=5, distance 3; segment is x=3,4.
        WorldPos origin = WorldPos.of(2, 5, 5);
        assertEquals(3, world.nearestBarrierDistance(origin, Direction.POS_X).orElseThrow());
        RaySegments fromTwo = world.raySegments(origin);
        RaySegment posX = fromTwo.forDirection(Direction.POS_X);
        assertEquals(WorldPos.of(3, 5, 5), posX.startInclusive());
        assertEquals(2, posX.length());
        assertEquals(13, posX.rayLength());
        assertTrue(posX.endsAtBarrier());

        RaySegment negX = fromTwo.forDirection(Direction.NEG_X);
        assertEquals(2, negX.length(), "no barrier behind origin: x=1 and x=0 reach the boundary");
        assertEquals(2, negX.rayLength());
        assertFalse(negX.endsAtBarrier());
        assertTrue(negX.endsAtBarrier() == (negX.length() < negX.rayLength()));

        // From (6,5,5), +X: x=7 is UNKNOWN, x=8 is air, x=9 is the first known BARRIER.
        // The segment must include the unknown cell and end just before the barrier.
        WorldPos beforeUnknown = WorldPos.of(6, 5, 5);
        assertEquals(3, world.nearestBarrierDistance(beforeUnknown, Direction.POS_X).orElseThrow());
        RaySegment acrossUnknown = world.raySegments(beforeUnknown).forDirection(Direction.POS_X);
        assertEquals(WorldPos.of(7, 5, 5), acrossUnknown.startInclusive());
        assertEquals(2, acrossUnknown.length(), "cells x=7 (UNKNOWN) and x=8 (PASSABLE)");
        assertTrue(acrossUnknown.endsAtBarrier());

        // Looking back at the adjacent barrier yields an empty segment ending at a barrier.
        RaySegment back = world.raySegments(beforeUnknown).forDirection(Direction.NEG_X);
        assertEquals(0, back.length());
        assertEquals(1, world.nearestBarrierDistance(beforeUnknown, Direction.NEG_X).orElseThrow());
        assertTrue(back.endsAtBarrier());
        assertTrue(back.isEmpty());

        // Boundary ray: empty, reaches the boundary, not a barrier; no out-of-window enumeration.
        RaySegment atBoundary = world.raySegments(WorldPos.of(0, 5, 5)).forDirection(Direction.NEG_X);
        assertEquals(0, atBoundary.length());
        assertEquals(0, atBoundary.rayLength());
        assertFalse(atBoundary.endsAtBarrier());
        assertTrue(atBoundary.startInclusive().x() == -1);

        // No barrier ahead: whole ray to the boundary; barriers behind the origin are ignored.
        WorldPos afterBarriers = WorldPos.of(10, 5, 5);
        assertTrue(world.nearestBarrierDistance(afterBarriers, Direction.POS_X).isEmpty());
        RaySegment toBoundary = world.raySegments(afterBarriers).forDirection(Direction.POS_X);
        assertEquals(5, toBoundary.rayLength());
        assertEquals(5, toBoundary.length());
        assertFalse(toBoundary.endsAtBarrier());
    }

    @Test
    void unknownBoundaryMakesGroupUnknownWithoutStealingTheSeal() {
        ReferenceWorld world = new ReferenceWorld(WINDOW);
        for (Direction direction : AXIS_DIRECTIONS) {
            world.setBarrier(P.offset(direction));
        }
        // Replace the +X adjacent barrier by UNKNOWN but keep a known barrier farther at distance 2.
        world.setBarrier(WorldPos.of(12, 10, 10));
        world.setUnknown(WorldPos.of(11, 10, 10));

        ColumnResult column = world.columnAt(P);
        assertEquals(ColumnMask.ALL, column.hits(),
                "a known barrier farther along +X still proves HIT despite the unknown cell");
        assertTrue(column.isFullyKnown());
        assertTrue(world.isStarClosed(P));

        ReferenceSealSnapshot snapshot = world.snapshot();
        assertOnlyGroup(snapshot, 1, SealState.UNKNOWN);
        SealGroupView group = snapshot.groups().get(0);
        assertEquals(1, group.unknownBoundaryCount());
        assertEquals(5, group.barrierBoundaryCount());
        assertEquals(0, group.leakBoundaryCount());
        assertEquals(0, group.passableBoundaryCount());
        assertEquals(1, group.unresolvedBoundaryCount());
        BoundaryCell unknownCell = group.boundary().stream()
                .filter(c -> c instanceof BoundaryCell.Unknown)
                .findFirst().orElseThrow();
        assertEquals(WorldPos.of(11, 10, 10), unknownCell.pos());

        // If the adjacent cell is air and the farther barrier remains, the group is OPEN, not SEALED.
        world.setAir(WorldPos.of(11, 10, 10));
        assertOnlyGroup(world.snapshot(), 1, SealState.OPEN);
        assertEquals(0, world.snapshot().groups().get(0).unknownBoundaryCount());
        assertEquals(1, world.snapshot().groups().get(0).passableBoundaryCount());
        assertEquals(1, world.snapshot().groups().get(0).leakBoundaryCount());
    }

    @Test
    void passableBoundaryWithOnlyUnknownRaysIsUnknownNotOpen() {
        // Regression for the partial-knowledge counterexample found in design review.
        // Geometry: p=(2,2,2) is a star-closed cell. Its neighbour q=(3,2,2) is PASSABLE and in
        // B_G, but q is not star-closed only because its +Y ray meets an UNKNOWN cell at (3,3,2).
        // If that unknown cell is completed as BARRIER, q becomes star-closed, joins A, and the
        // whole group becomes SEALED. Therefore the observations do NOT justify OPEN.
        ReferenceWorld world = new ReferenceWorld(WINDOW);
        putBarriers(world,
                WorldPos.of(1, 2, 2), WorldPos.of(2, 1, 2), WorldPos.of(2, 3, 2),
                WorldPos.of(2, 2, 1), WorldPos.of(2, 2, 3), WorldPos.of(4, 2, 2),
                WorldPos.of(3, 1, 2), WorldPos.of(3, 2, 1), WorldPos.of(3, 2, 3));
        world.setUnknown(WorldPos.of(3, 3, 2));

        ReferenceSealSnapshot before = world.snapshot();
        assertOnlyGroup(before, 1, SealState.UNKNOWN);
        SealGroupView group = before.groups().get(0);
        assertEquals(1, group.passableBoundaryCount(), "q=(3,2,2) is a known PASSABLE boundary cell");
        assertEquals(0, group.leakBoundaryCount(), "q has no known MISS ray; only UNKNOWN");
        assertEquals(1, group.passableBoundaryCount() - group.leakBoundaryCount(),
                "the PASSABLE cell is unresolved, not a confirmed leak");
        assertEquals(WorldPos.of(3, 2, 2), group.boundary().stream()
                .filter(c -> c instanceof BoundaryCell.Known k
                        && k.sealClass() == dev.starbeam.core.block.SealClass.PASSABLE)
                .findFirst().orElseThrow().pos());
        assertTrue(before.groupAt(WorldPos.of(3, 2, 2)).isEmpty(), "q is not in A yet");

        // Completion: the unknown cell is a barrier. q becomes star-closed and joins A; the
        // expanded group is sealed. This proves why OPEN would have been unsound.
        world.setBarrier(WorldPos.of(3, 3, 2));
        ReferenceSealSnapshot after = world.snapshot();
        assertOnlyGroup(after, 2, SealState.SEALED);
        assertTrue(after.groupAt(WorldPos.of(3, 2, 2)).isPresent());
    }

    @Test
    void v14_placingOneBarrierMergesTwoGroupsThroughNewACells() {
        // Tests the corrected merge trigger: the two old groups do NOT touch through B∩A
        // (B∩A is always empty). Placing a barrier at (2,4,2) makes (2,2,2) and (2,3,2)
        // newly star-closed; the new A cells bridge the two old groups.
        ReferenceWorld world = new ReferenceWorld(WINDOW);
        putBarriers(world,
                WorldPos.of(0, 2, 2), WorldPos.of(4, 2, 2),
                WorldPos.of(1, 1, 2), WorldPos.of(1, 3, 2),
                WorldPos.of(1, 2, 1), WorldPos.of(1, 2, 3),
                WorldPos.of(3, 1, 2), WorldPos.of(3, 3, 2),
                WorldPos.of(3, 2, 1), WorldPos.of(3, 2, 3),
                WorldPos.of(2, 1, 2), WorldPos.of(2, 2, 1),
                WorldPos.of(2, 2, 3), WorldPos.of(2, 3, 1),
                WorldPos.of(2, 3, 3));

        ReferenceSealSnapshot before = world.snapshot();
        assertEquals(2, before.groups().size());
        List<SealGroupView> oldGroups = before.groups();
        assertTrue(oldGroups.stream().allMatch(g -> g.cellCount() == 1 && g.state() == SealState.OPEN));
        assertEquals(6, oldGroups.get(0).boundaryCount());
        assertEquals(6, oldGroups.get(1).boundaryCount());
        // Each single-cell group has one PASSABLE boundary cell c=(2,2,2) and 5 barrier cells.
        assertEquals(1, oldGroups.get(0).leakBoundaryCount());
        assertEquals(1, oldGroups.get(1).leakBoundaryCount());
        assertEquals(5, oldGroups.get(0).barrierBoundaryCount());
        assertEquals(5, oldGroups.get(1).barrierBoundaryCount());

        // The shared PASSABLE boundary cell c=(2,2,2) is in B of both groups, but in no A.
        WorldPos c = WorldPos.of(2, 2, 2);
        assertTrue(before.groupAt(c).isEmpty(), "c is a boundary air cell, not in A");
        for (SealGroupView group : oldGroups) {
            assertTrue(group.boundary().stream().anyMatch(b -> b.pos().equals(c)
                    && b instanceof BoundaryCell.Known known
                    && known.sealClass() == dev.starbeam.core.block.SealClass.PASSABLE));
            // No B cell of either old group is in A.
            assertTrue(group.boundary().stream().noneMatch(b -> before.groupAt(b.pos()).isPresent()));
        }

        world.setBarrier(WorldPos.of(2, 4, 2));
        ReferenceSealSnapshot after = world.snapshot();
        assertOnlyGroup(after, 4, SealState.SEALED);
        SealGroupView merged = after.groups().get(0);
        assertEquals(16, merged.boundaryCount());
        assertEquals(16, merged.barrierBoundaryCount());
        assertEquals(0, merged.leakBoundaryCount());
        for (WorldPos pos : List.of(WorldPos.of(1, 2, 2), WorldPos.of(2, 2, 2),
                WorldPos.of(2, 3, 2), WorldPos.of(3, 2, 2))) {
            assertTrue(after.groupAt(pos).isPresent(), "new group contains " + pos);
        }
    }

    @Test
    void v13_placingBarrierInsideATunnelSplitsAndGroupsShareABarrierBoundary() {
        // Solid [0,4]^3 cube with a 1x1x3 air tunnel at y=z=1, x=1..3. Placing a barrier at
        // the middle cell splits the tunnel into two single-cell sealed groups. The placed
        // barrier is a B cell of BOTH groups, so per-group boundary counts cannot be summed.
        ReferenceWorld world = new ReferenceWorld(WINDOW);
        for (int x = 0; x <= 4; x++) {
            for (int y = 0; y <= 4; y++) {
                for (int z = 0; z <= 4; z++) {
                    boolean tunnel = y == 1 && z == 1 && x >= 1 && x <= 3;
                    if (!tunnel) {
                        world.setBarrier(WorldPos.of(x, y, z));
                    }
                }
            }
        }
        assertOnlyGroup(world.snapshot(), 3, SealState.SEALED);

        WorldPos middle = WorldPos.of(2, 1, 1);
        world.setBarrier(middle);
        ReferenceSealSnapshot snapshot = world.snapshot();
        assertEquals(2, snapshot.groups().size());
        List<SealGroupView> groups = snapshot.groups();
        for (SealGroupView group : groups) {
            assertEquals(1, group.cellCount());
            assertEquals(6, group.boundaryCount());
            assertEquals(6, group.barrierBoundaryCount());
            assertEquals(0, group.leakBoundaryCount());
            assertEquals(SealState.SEALED, group.state());
            assertTrue(group.boundary().stream().anyMatch(b -> b.pos().equals(middle)),
                    "the barrier between the two groups belongs to both B_G sets");
        }
        assertTrue(groups.get(0).id().value() != groups.get(1).id().value());
        assertTrue(snapshot.groupAt(WorldPos.of(1, 1, 1)).isPresent());
        assertTrue(snapshot.groupAt(WorldPos.of(3, 1, 1)).isPresent());
        assertTrue(snapshot.groupAt(middle).isEmpty(), "the new barrier is not A");
    }
}
