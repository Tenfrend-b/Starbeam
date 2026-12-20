package dev.starbeam.engine;

import dev.starbeam.engine.SealEngine.EngineChange;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.List;

import static dev.starbeam.engine.EngineTestSupport.*;
import static org.junit.jupiter.api.Assertions.*;

class SealEngineBasicTest {

    @Test
    void t2_singleCellSealedRoom() {
        SealEngine e = empty();
        setBatch(e, sixNeighboursBarrier(10, 10, 10));
        assertSealed(e, p(10, 10, 10));
        int[] groups = e.groupIds().stream().mapToInt(Integer::intValue).toArray();
        assertEquals(1, groups.length);
        int g = groups[0];
        SealEngine.Boundary b = e.boundaryOf(g);
        assertEquals(6, b.size);
        assertEquals(6, b.barrier);
        assertEquals(0, b.passable);
        assertEquals(p(10, 10, 10), e.rootOf(g));
        assertTrue(e.anchorOf(g) >= 0);
        assertEquals(63, e.map().columnMask(10, 10, 10));
    }

    @Test
    void t3_sixAxisBarriersAtDistance2_isOpen() {
        SealEngine e = empty();
        for (int d = 0; d < 6; d++) {
            long n = BinaryStarMap.offset(BinaryStarMap.pack(10, 10, 10), d);
            long n2 = BinaryStarMap.offset(n, d);
            setBarrier(e, BinaryStarMap.px(n2), BinaryStarMap.py(n2), BinaryStarMap.pz(n2));
        }
        assertEquals(1, e.aCount());
        assertTrue(e.isA(p(10, 10, 10)));
        int g = e.groupIds().get(0);
        assertTrue(e.isOpen(g), "six distant barriers leave the six adjacent cells PASSABLE");
        SealEngine.Boundary b = e.boundaryOf(g);
        assertEquals(6, b.size);
        assertEquals(6, b.passable);
        assertEquals(63, e.map().columnMask(10, 10, 10));
    }

    @Test
    void t4_t5_t6_5cubeRoomBreakAndRepair() {
        SealEngine e = empty();
        List<EngineChange> shell = new ArrayList<>();
        for (int x = 0; x <= 4; x++) {
            for (int y = 0; y <= 4; y++) {
                for (int z = 0; z <= 4; z++) {
                    boolean shellCell = x == 0 || x == 4 || y == 0 || y == 4 || z == 0 || z == 4;
                    if (shellCell) {
                        shell.add(EngineChange.barrier(x, y, z));
                    }
                }
            }
        }
        setBatch(e, shell);
        assertEquals(27, e.aCount());
        int g = e.groupIds().get(0);
        assertFalse(e.isOpen(g));
        // T5: remove (0,2,2): shadow column (1,2,2),(2,2,2),(3,2,2) loses closure too.
        setPassable(e, 0, 2, 2);
        assertEquals(24, e.aCount());
        int g2 = e.groupIds().get(0);
        assertTrue(e.isOpen(g2));
        SealEngine.Boundary b = e.boundaryOf(g2);
        assertEquals(3, b.passable);
        // T6: put it back
        setBarrier(e, 0, 2, 2);
        assertEquals(27, e.aCount());
        assertFalse(e.isOpen(e.groupIds().get(0)));
        assertSealed(e);
    }

    @Test
    void t7_twoByTwoByTwoCavity_hasCycle() {
        SealEngine e = empty();
        List<EngineChange> shell = new ArrayList<>();
        for (int x = 0; x <= 3; x++) {
            for (int y = 0; y <= 3; y++) {
                for (int z = 0; z <= 3; z++) {
                    boolean inner = x >= 1 && x <= 2 && y >= 1 && y <= 2 && z >= 1 && z <= 2;
                    if (!inner) {
                        shell.add(EngineChange.barrier(x, y, z));
                    }
                }
            }
        }
        setBatch(e, shell);
        assertEquals(8, e.aCount());
        assertSealed(e);
    }

    @Test
    void v05_removeHub_candidatesHealBackToOneGroup() {
        SealEngine e = empty();
        List<EngineChange> shell = new ArrayList<>();
        for (int x = 0; x <= 3; x++) {
            for (int y = 0; y <= 3; y++) {
                for (int z = 0; z <= 3; z++) {
                    boolean inner = x >= 1 && x <= 2 && y >= 1 && y <= 2 && z >= 1 && z <= 2;
                    if (!inner) {
                        shell.add(EngineChange.barrier(x, y, z));
                    }
                }
            }
        }
        setBatch(e, shell);
        long before = e.groupIds().get(0);
        setBarrier(e, 1, 1, 1);
        assertEquals(7, e.aCount());
        assertEquals(1, e.groupIds().size(), "false tree split must heal via B∩A contacts");
        assertSealed(e);
        assertEquals(22, e.boundaryOf(e.groupIds().get(0)).size);
    }

    @Test
    void t8_twoRoomsSeparatedByWall() {
        SealEngine e = empty();
        // 5x5x5 outer shell with a solid wall x=2; room left x=1, right x=3.
        List<EngineChange> shell = new ArrayList<>();
        for (int x = 0; x <= 4; x++) {
            for (int y = 0; y <= 4; y++) {
                for (int z = 0; z <= 4; z++) {
                    boolean wall = x == 0 || x == 4 || y == 0 || y == 4 || z == 0 || z == 4 || x == 2;
                    if (wall) {
                        shell.add(EngineChange.barrier(x, y, z));
                    }
                }
            }
        }
        setBatch(e, shell);
        assertEquals(18, e.aCount());
        assertEquals(2, e.groupIds().size());
        for (int g : e.groupIds()) {
            assertFalse(e.isOpen(g));
        }
    }

    @Test
    void t9_doorOpeningConnectsRooms() {
        SealEngine e = empty();
        List<EngineChange> shell = new ArrayList<>();
        for (int x = 0; x <= 4; x++) {
            for (int y = 0; y <= 4; y++) {
                for (int z = 0; z <= 4; z++) {
                    boolean wall = x == 0 || x == 4 || y == 0 || y == 4 || z == 0 || z == 4 || x == 2;
                    if (wall) {
                        shell.add(EngineChange.barrier(x, y, z));
                    }
                }
            }
        }
        setBatch(e, shell);
        assertEquals(2, e.groupIds().size());
        // Remove the centre of the separating wall. The door cell becomes OPEN air; shadow A can change.
        setPassable(e, 2, 2, 2);
        assertOk(e);
    }

    @Test
    void t11_diagonalSingletonsDoNotMerge() {
        SealEngine e = empty();
        // two 1-cell rooms at (10,10,10) and (11,11,10): diagonally adjacent only.
        setBatch(e, sixNeighboursBarrier(10, 10, 10));
        setBatch(e, sixNeighboursBarrier(11, 11, 10));
        assertEquals(2, e.aCount());
        assertEquals(2, e.groupIds().size());
    }

    @Test
    void t12_typeChangeNotModeled_butPassableNeighbourOpens() {
        SealEngine e = empty();
        setBatch(e, sixNeighboursBarrier(10, 10, 10));
        assertEquals(1, e.aCount());
        setPassable(e, 11, 10, 10);
        assertEquals(0, e.aCount(), "removing the only +X barrier makes p non-star-closed");
        assertEquals(0, e.groupIds().size());
    }

    @Test
    void v18_rootRemoval_createsCandidatesAndMergesBack() {
        SealEngine e = empty();
        List<EngineChange> shell = new ArrayList<>();
        for (int x = 0; x <= 3; x++) {
            for (int y = 0; y <= 3; y++) {
                for (int z = 0; z <= 3; z++) {
                    boolean inner = x >= 1 && x <= 2 && y >= 1 && y <= 2 && z >= 1 && z <= 2;
                    if (!inner) {
                        shell.add(EngineChange.barrier(x, y, z));
                    }
                }
            }
        }
        setBatch(e, shell);
        int g = e.groupIds().get(0);
        // root at the centre (1,1,1); anchor a barrier neighbour (0,1,1)
        e.testRebuildTree(g, p(1, 1, 1), p(0, 1, 1));
        assertOk(e);
        setBatch(e, List.of(EngineChange.barrier(1, 1, 1)));
        assertEquals(7, e.aCount());
        assertEquals(1, e.groupIds().size(), "three candidate subtrees must heal via B∩A contacts");
        assertSealed(e);
    }

    @Test
    void v29_newAoccupiesRootAnchor_repairsTree() {
        SealEngine e = empty();
        // T3: p=(10,10,10), six barriers at distance 2 along the axes -> A={p}, OPEN.
        for (int d = 0; d < 6; d++) {
            long n = BinaryStarMap.offset(BinaryStarMap.pack(10, 10, 10), d);
            long n2 = BinaryStarMap.offset(n, d);
            setBarrier(e, BinaryStarMap.px(n2), BinaryStarMap.py(n2), BinaryStarMap.pz(n2));
        }
        assertEquals(1, e.aCount());
        int g = e.groupIds().get(0);
        long root = e.rootOf(g);
        long anchor = e.anchorOf(g);
        assertTrue(root == p(10, 10, 10));
        assertEquals(p(11, 10, 10), anchor, "first B neighbour +X is the anchor");
        // Make the anchor cell itself star-closed by giving it barriers on the other five sides.
        setBatch(e, List.of(
                EngineChange.barrier(11, 12, 10), EngineChange.barrier(11, 8, 10),
                EngineChange.barrier(11, 10, 12), EngineChange.barrier(11, 10, 8)
        ));
        // Both p and the new cell are A, adjacent -> must be one group, and root's anchor must be valid.
        assertEquals(2, e.aCount());
        assertEquals(1, e.groupIds().size(), "new A cell adjacent to old A must merge");
        int g2 = e.groupIds().get(0);
        long anchor2 = e.anchorOf(g2);
        assertTrue(anchor2 >= 0);
        assertFalse(e.isA(anchor2), "root anchor must not be an A cell after repair");
        assertOk(e);
    }

    @Test
    void newIndependentRoomSharingWallStaysSeparate() {
        SealEngine e = empty();
        // Old 5x5x5 room shell at [0,4]^3.
        List<EngineChange> shell = new ArrayList<>();
        for (int x = 0; x <= 4; x++) {
            for (int y = 0; y <= 4; y++) {
                for (int z = 0; z <= 4; z++) {
                    boolean outer = x == 0 || x == 4 || y == 0 || y == 4 || z == 0 || z == 4;
                    if (outer) shell.add(EngineChange.barrier(x, y, z));
                }
            }
        }
        setBatch(e, shell);
        assertEquals(1, e.groupIds().size());
        // New 3x3x3 room at [5,7]^3 attached to the +X outer face; interior is (6,2,2).
        List<EngineChange> shell2 = new ArrayList<>();
        for (int x = 5; x <= 7; x++) {
            for (int y = 1; y <= 3; y++) {
                for (int z = 1; z <= 3; z++) {
                    boolean outer = x == 5 || x == 7 || y == 1 || y == 3 || z == 1 || z == 3;
                    if (outer) shell2.add(EngineChange.barrier(x, y, z));
                }
            }
        }
        setBatch(e, shell2);
        assertOk(e);
        assertEquals(2, e.groupIds().size(), "two rooms separated by a wall remain two groups");
        for (int g : e.groupIds()) {
            assertFalse(e.isOpen(g));
        }
        assertEquals(27 + 1, e.aCount(), "old 5x5x5 interior plus the new 3x3x3 interior");
    }
}
