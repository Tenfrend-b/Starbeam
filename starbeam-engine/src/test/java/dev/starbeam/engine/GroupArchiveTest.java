package dev.starbeam.engine;

import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.List;

import static dev.starbeam.engine.EngineTestSupport.*;
import static org.junit.jupiter.api.Assertions.*;

/** 1.1 GroupArchive v2: groups + page/local topology + cross-page edges (+ optional B). */
class GroupArchiveTest {

    private static SealEngine stressEngine() {
        SealEngine e = new SealEngine(archiveStressMap());
        e.rebuildIndexFromMap();
        assertOk(e);
        return e;
    }

    @Test
    void roundTripStoresGroupsTopologyEdgesAndOptionalB() {
        SealEngine e = stressEngine();
        GroupArchive.Archive noB = GroupArchive.export(e);
        assertTrue(noB.groups.stream().allMatch(r -> r.b.isEmpty()), "export without lookup stores no B");
        for (GroupArchive.GroupRecord r : noB.groups) {
            assertEquals(r.a.size(), r.size);
        }

        GroupArchive.Archive ar = GroupArchive.export(e, p -> "minecraft:stone");
        assertEquals(e.map().sizeX(), ar.sizeX);
        assertEquals(e.map().sizeY(), ar.sizeY);
        assertEquals(e.map().sizeZ(), ar.sizeZ);
        assertEquals(e.revision(), ar.revision);
        assertEquals(11, ar.groups.size(), "Room A + Room B + 8 tiny rooms + Room C");
        long totalA = 0;
        for (GroupArchive.GroupRecord r : ar.groups) {
            totalA += r.a.size();
            if (!r.b.isEmpty()) {
                SealEngine.Boundary b = e.boundaryOf(e.groupOf(BinaryStarMap.pack(r.a.get(0).x, r.a.get(0).y, r.a.get(0).z)));
                assertEquals(b.size, r.b.size(), "optional B must equal the group boundary");
                assertTrue(r.b.stream().allMatch(x -> x.type != null && !x.type.isEmpty()));
            }
        }
        assertEquals(11474, totalA);
        assertEquals(11474, e.aCount());

        int single = 0, multi = 0, complex = 0, skipped = 0;
        for (GroupArchive.PageRecord p : ar.pages) {
            switch (p.state) {
                case GroupArchive.PAGE_SINGLE -> single++;
                case GroupArchive.PAGE_MULTI -> multi++;
                case GroupArchive.PAGE_COMPLEX -> complex++;
                case GroupArchive.PAGE_SKIPPED -> skipped++;
                default -> fail("unexpected page state in warmed export: " + p.state);
            }
        }
        assertTrue(single > 0);
        assertEquals(1, multi, "Room A's walled page has exactly 2 local components");
        assertEquals(1, complex, "Room B page with 8 tiny rooms has 10 local components");
        assertTrue(skipped >= 1, "Room C's page belongs only to a tiny group -> SKIPPED");
        assertFalse(ar.edges.isEmpty(), "clean pages have cross-page adjacency edges");
        for (GroupArchive.Edge edge : ar.edges) {
            assertTrue(edge.pageA < edge.pageB, "edges are canonical undirected (pageA < pageB)");
        }

        String text = GroupArchive.format(ar);
        assertTrue(text.startsWith(GroupArchive.MAGIC));
        assertTrue(text.contains("#engine 1.1"));
        GroupArchive.Archive parsed = GroupArchive.parse(text);
        assertEquals(ar.groups.size(), parsed.groups.size());
        assertEquals(ar.pages.size(), parsed.pages.size());
        assertEquals(ar.edges.size(), parsed.edges.size());
        GroupArchive.verifyAgainst(e, parsed);

        // Reload into a fresh engine over the same StarMap baseline.
        SealEngine fresh = new SealEngine(archiveStressMap());
        fresh.rebuildIndexFromMap();
        assertNotEquals(0, fresh.aCount());
        assertNull(fresh.pageTopologyOf(0), "baseline is lazy: no page topology built yet");
        GroupArchive.loadInto(fresh, parsed);
        GroupArchive.verifyAgainst(fresh, parsed);
        assertOk(fresh);
        assertEquals(e.aCount(), fresh.aCount());
        assertArrayEquals(e.currentPartition(), fresh.currentPartition());
        assertFalse(fresh.hasDirtyTopology(), "loaded topology is clean");
        assertEquals("MULTI", fresh.pageTopologyStateOf(0), "Room A walled page restored as MULTI");
        PageTopology multiPage = fresh.pageTopologyOf(0);
        assertNotNull(multiPage);
        assertEquals(2, multiPage.compCount);
        for (int p : new int[]{0, 1}) {
            GroupArchive.PageRecord pr = parsed.pages.stream().filter(x -> x.page == p).findFirst().orElse(null);
            if (pr != null && GroupArchive.PAGE_SINGLE.equals(pr.state)) {
                assertEquals("SINGLE", fresh.pageTopologyStateOf(p));
            }
        }
        for (int g : e.groupIds()) {
            assertEquals(e.isOpen(g), fresh.isOpen(g), "lazy verdict after reload for group " + g);
            assertEquals(e.sizeOf(g), fresh.sizeOf(g));
        }
        // The loaded engine is operational: break the Room A shell; its shadow column vanishes.
        int before = fresh.aCount();
        fresh.applyChanges(List.of(SealEngine.EngineChange.passable(0, 2, 2)));
        assertOk(fresh);
        // Room A's internal wall at x=8 stops the shadow after x=1..7 (7 cells).
        assertEquals(before - 7, fresh.aCount(), "the 7-cell shadow column x=1..7 at y=2,z=2 loses A");
        assertThrows(IllegalArgumentException.class, () -> GroupArchive.verifyAgainst(fresh, parsed),
                "archive must no longer match after an edit");
    }

    @Test
    void tinyOnlyArchiveUsesSkippedPagesAndRoundTrips() {
        SealEngine e = empty();
        List<SealEngine.EngineChange> cs = new ArrayList<>();
        for (int x = 0; x <= 4; x++) {
            for (int y = 0; y <= 4; y++) {
                for (int z = 0; z <= 4; z++) {
                    if (x == 0 || x == 4 || y == 0 || y == 4 || z == 0 || z == 4) {
                        cs.add(SealEngine.EngineChange.barrier(x, y, z));
                    }
                }
            }
        }
        e.applyChanges(cs);
        assertOk(e);
        GroupArchive.Archive ar = GroupArchive.export(e);
        assertEquals(1, ar.groups.size());
        assertEquals(27, ar.groups.get(0).a.size());
        assertEquals(1, ar.pages.size());
        assertEquals(GroupArchive.PAGE_SKIPPED, ar.pages.get(0).state, "tiny groups never maintain topology");
        assertTrue(ar.edges.isEmpty());
        String text = GroupArchive.format(ar);
        GroupArchive.Archive parsed = GroupArchive.parse(text);
        GroupArchive.verifyAgainst(e, parsed);

        SealEngine fresh = new SealEngine(mapWithBarriersFrom(cs));
        fresh.rebuildIndexFromMap();
        GroupArchive.loadInto(fresh, parsed);
        GroupArchive.verifyAgainst(fresh, parsed);
        assertOk(fresh);
        assertNull(fresh.pageTopologyOf(0));
        assertEquals(1, fresh.groupIds().size());
        assertFalse(fresh.isOpen(fresh.groupIds().get(0)));
        // Breaking the room still works after a topology-less load.
        fresh.applyChanges(List.of(SealEngine.EngineChange.passable(0, 2, 2)));
        assertOk(fresh);
        assertEquals(1, fresh.groupIds().size());
        assertTrue(fresh.isOpen(fresh.groupIds().get(0)));
    }

    private static BinaryStarMap mapWithBarriersFrom(List<SealEngine.EngineChange> cs) {
        BinaryStarMap m = new BinaryStarMap();
        m.resetAllPassable();
        for (SealEngine.EngineChange c : cs) {
            if (c.barrier) {
                m.setBarrier(c.x, c.y, c.z, true);
            }
        }
        return m;
    }

    @Test
    void corruptArchivesAreRejectedWithoutMutatingTheLiveEngine() {
        SealEngine e = stressEngine();
        GroupArchive.Archive good = GroupArchive.export(e, p -> "minecraft:stone");
        String text = GroupArchive.format(good);
        GroupArchive.loadInto(e, GroupArchive.parse(text));
        assertOk(e);
        GroupArchive.verifyAgainst(e, GroupArchive.parse(text));

        // 1) A cell that is not star-closed in the baseline.
        {
            GroupArchive.Archive bad = GroupArchive.parse(text);
            GroupArchive.GroupRecord r = bad.groups.stream().filter(g -> g.id == 0).findFirst().orElseThrow();
            // Move the first A entry to an unrelated barrier interior cell (or out of domain).
            r.a.get(0).x = 100;
            assertThrows(IllegalArgumentException.class, () -> GroupArchive.loadInto(e, bad));
            assertOk(e);
            GroupArchive.verifyAgainst(e, GroupArchive.parse(text));
        }
        // 2) Duplicate A cell across groups.
        {
            GroupArchive.Archive bad = GroupArchive.parse(text);
            GroupArchive.AEntry dup = bad.groups.get(1).a.get(0);
            bad.groups.get(0).a.add(dup);
            assertThrows(IllegalArgumentException.class, () -> GroupArchive.loadInto(e, bad));
            assertOk(e);
        }
        // 3) Page aCount mismatch.
        {
            GroupArchive.Archive bad = GroupArchive.parse(text);
            bad.pages.get(0).aCount++;
            assertThrows(IllegalArgumentException.class, () -> GroupArchive.loadInto(e, bad));
            assertOk(e);
        }
        // 4) A SINGLE page falsely marked COMPLEX.
        {
            GroupArchive.Archive bad = GroupArchive.parse(text);
            GroupArchive.PageRecord pr = bad.pages.stream()
                    .filter(p -> GroupArchive.PAGE_SINGLE.equals(p.state)).findFirst().orElseThrow();
            pr.state = GroupArchive.PAGE_COMPLEX;
            pr.compCount = 0;
            assertThrows(IllegalArgumentException.class, () -> GroupArchive.loadInto(e, bad));
            assertOk(e);
        }
        // 5) A MULTI component with duplicated / misassigned local cell.
        {
            GroupArchive.Archive bad = GroupArchive.parse(text);
            GroupArchive.PageRecord pr = bad.pages.stream()
                    .filter(p -> GroupArchive.PAGE_MULTI.equals(p.state)).findFirst().orElseThrow();
            int[] c0 = pr.components.get(0);
            int[] c1 = pr.components.get(1);
            int[] broken = c1.clone();
            broken[0] = c0[0];
            pr.components.set(1, broken);
            assertThrows(IllegalArgumentException.class, () -> GroupArchive.loadInto(e, bad));
            assertOk(e);
        }
        // 6) Missing cross-page edge.
        {
            GroupArchive.Archive bad = GroupArchive.parse(text);
            assertFalse(bad.edges.isEmpty());
            bad.edges.remove(0);
            assertThrows(IllegalArgumentException.class, () -> GroupArchive.loadInto(e, bad));
            assertOk(e);
        }
        // 7) Duplicate / non-canonical edge.
        {
            GroupArchive.Archive bad = GroupArchive.parse(text);
            GroupArchive.Edge first = bad.edges.get(0);
            GroupArchive.Edge rev = new GroupArchive.Edge();
            rev.pageA = first.pageB;
            rev.compA = first.compB;
            rev.pageB = first.pageA;
            rev.compB = first.compA;
            bad.edges.add(rev);
            assertThrows(IllegalArgumentException.class, () -> GroupArchive.loadInto(e, bad));
            assertOk(e);
        }
        // 8) Optional B passable flag mismatch.
        {
            GroupArchive.Archive bad = GroupArchive.parse(text);
            bad.groups.get(0).b.get(0).passable = !bad.groups.get(0).b.get(0).passable;
            assertThrows(IllegalArgumentException.class, () -> GroupArchive.loadInto(e, bad));
            assertOk(e);
        }
        // 9) 1.0 tree archive magic is rejected explicitly.
        {
            String v1 = text.replace("v2", "v1");
            assertThrows(IllegalArgumentException.class, () -> GroupArchive.parse(v1));
        }
        // 10) Unknown engine version is rejected.
        {
            String v10 = text.replace("#engine 1.1", "#engine 1.0");
            assertThrows(IllegalArgumentException.class, () -> GroupArchive.parse(v10));
        }
        // 11) Malformed text / unknown record is rejected.
        {
            assertThrows(IllegalArgumentException.class, () -> GroupArchive.parse(text + "BOGUS 1 2 3\n"));
            assertThrows(IllegalArgumentException.class, () -> GroupArchive.parse("not an archive"));
        }
        // Live engine was never partially mutated by all those rejected loads.
        GroupArchive.verifyAgainst(e, GroupArchive.parse(text));
        assertOk(e);
    }

    @Test
    void archiveTextIsDeterministicAndLoadRestoresDirtyState() {
        SealEngine e = stressEngine();
        GroupArchive.Archive a1 = GroupArchive.export(e);
        String t1 = GroupArchive.format(a1);
        SealEngine fresh = new SealEngine(archiveStressMap());
        fresh.rebuildIndexFromMap();
        GroupArchive.loadInto(fresh, GroupArchive.parse(t1));
        GroupArchive.Archive a2 = GroupArchive.export(fresh);
        String t2 = GroupArchive.format(a2);
        // Group ids/pages/edges must be identical after a load/export cycle (deterministic layout).
        assertEquals(t1, t2);
        // Break a wall cell of the big room, then settleTopology: dirty pages are rebuilt eagerly.
        SealEngine live = new SealEngine(archiveStressMap());
        live.rebuildIndexFromMap();
        live.applyChanges(List.of(SealEngine.EngineChange.passable(0, 2, 2)));
        assertOk(live);
        // Warm topology by exporting; then edit inside a page and settle.
        GroupArchive.export(live);
        int builtBefore = live.hasDirtyTopology() ? -1 : 0;
        assertEquals(0, builtBefore);
        live.applyChanges(List.of(SealEngine.EngineChange.barrier(10, 10, 10)));
        assertOk(live);
        // The edit may or may not change A; if it does, dirty pages were invalidated.
        int dirty = live.dirtyTopologyPages();
        if (dirty > 0) {
            assertTrue(live.hasDirtyTopology());
            int rebuilt = live.settleTopology();
            assertTrue(rebuilt > 0);
            assertFalse(live.hasDirtyTopology());
            assertEquals(0, live.dirtyTopologyPages());
            assertOk(live);
        }
    }
}
