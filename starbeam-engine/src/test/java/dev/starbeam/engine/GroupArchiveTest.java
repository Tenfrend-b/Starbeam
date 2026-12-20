package dev.starbeam.engine;

import org.junit.jupiter.api.Test;

import java.util.List;

import static dev.starbeam.engine.EngineTestSupport.*;
import static org.junit.jupiter.api.Assertions.*;

class GroupArchiveTest {

    @Test
    void exportParseReloadRoundTrip() {
        SealEngine e = empty();
        // 5-cube shell plus a second independent 5-cube shell at x+8.
        java.util.ArrayList<SealEngine.EngineChange> cs = new java.util.ArrayList<>();
        for (int base : new int[]{0, 8}) {
            for (int x = base; x <= base + 4; x++) {
                for (int y = 0; y <= 4; y++) {
                    for (int z = 0; z <= 4; z++) {
                        boolean shell = x == base || x == base + 4 || y == 0 || y == 4 || z == 0 || z == 4;
                        if (shell) cs.add(SealEngine.EngineChange.barrier(x, y, z));
                    }
                }
            }
        }
        setBatch(e, cs);
        assertEquals(2, e.groupIds().size());
        long rev = e.revision();
        GroupArchive.Archive ar = GroupArchive.export(e, p -> {
            int x = BinaryStarMap.px(p), y = BinaryStarMap.py(p), z = BinaryStarMap.pz(p);
            return (x == 0 || x == 8 || y == 0 || y == 4 || z == 0 || z == 4) ? "minecraft:stone" : "minecraft:air";
        });
        ar.world = "test_world";
        ar.originX = 0;
        ar.originY = 0;
        ar.originZ = 0;
        ar.revision = rev;
        String text = GroupArchive.format(ar);
        assertTrue(text.startsWith(GroupArchive.MAGIC));
        GroupArchive.Archive parsed = GroupArchive.parse(text);
        assertEquals(2, parsed.groups.size());
        assertEquals("test_world", parsed.world);
        assertEquals(rev, parsed.revision);
        GroupArchive.verifyAgainst(e, parsed);
        // Every group has A (coord, armDir), root/anchor, B coords and types.
        int a = 0, b = 0;
        for (GroupArchive.GroupRecord r : parsed.groups) {
            a += r.a.size();
            b += r.b.size();
            assertEquals(1, r.a.stream().filter(x -> x.x == r.rootX && x.y == r.rootY && x.z == r.rootZ).count());
            assertTrue(r.a.stream().allMatch(x -> x.armDir >= 0 && x.armDir <= 5));
            assertTrue(r.b.stream().allMatch(x -> x.type != null && !x.type.isEmpty()));
        }
        assertEquals(54, a);
        assertEquals(2 * 54, b, "two 5-cube shells: each group B=54 barrier cells");
        // Reload into the same engine from the archive; result must be equivalent.
        GroupArchive.loadInto(e, parsed);
        GroupArchive.verifyAgainst(e, parsed);
        assertOk(e);
        assertEquals(2, e.groupIds().size());
        // The loaded tree is operational: break a wall of the first room; must still work.
        setPassable(e, 0, 2, 2);
        assertOk(e);
        assertEquals(2, e.groupIds().size());
    }

    @Test
    void corruptArchiveIsRejected() {
        SealEngine e = empty();
        setBatch(e, sixNeighboursBarrier(10, 10, 10));
        GroupArchive.Archive ar = GroupArchive.export(e, p -> "minecraft:stone");
        // Corrupt: an A entry that is not a star-closed cell in the current baseline.
        GroupArchive.GroupRecord r = ar.groups.get(0);
        r.a.get(0).x = 100;
        assertThrows(IllegalArgumentException.class, () -> GroupArchive.loadInto(e, ar));
        // After a rejected load the engine's old valid index must still be usable.
        assertOk(e);
        assertEquals(1, e.aCount());
    }
}
