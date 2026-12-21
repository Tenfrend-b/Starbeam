package dev.starbeam.standalone;

import dev.starbeam.engine.runtime.SealQueryResult;
import org.junit.jupiter.api.Test;

import java.util.HashSet;
import java.util.List;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * The standalone geometry catalogue must reproduce the benchmark-suite definitions exactly and the
 * standalone host must build/toggle them with the expected A/group/verdict counts.
 */
class GeometryCatalogTest {

    @Test
    void catalogueMatchesPublishedGeometryTable() {
        List<GeometryCatalog.GeometryDef> all = GeometryCatalog.all();
        assertEquals(17, all.size());
        List<String> names = GeometryCatalog.names();
        assertEquals(List.of("box5", "box8", "box10", "box12", "box16", "box18", "box32", "shell64",
                "shell128", "shell200", "hall_x", "hall_y", "hall_z", "sphere9", "utube", "net4", "dumbbell"), names);

        GeometryCatalog.GeometryDef box5 = GeometryCatalog.byName("box5");
        assertEquals(16, box5.sx);
        assertEquals(150, box5.barrierCount);
        assertEquals(125, box5.interiorCount);
        assertEquals(125, box5.expectedA);
        assertEquals(1, box5.expectedGroups);
        assertEquals(5, box5.sourceX);
        assertEquals(5, box5.sourceY);
        assertEquals(5, box5.sourceZ);
        assertEquals(5, box5.topCenterX);
        assertEquals(8, box5.topCenterY);
        assertEquals(5, box5.topCenterZ);
        assertEquals(25, box5.topSkin.length);

        GeometryCatalog.GeometryDef dumbbell = GeometryCatalog.byName("dumbbell");
        assertEquals(48, dumbbell.sx);
        assertEquals(16, dumbbell.sy);
        assertEquals(32, dumbbell.sz);
        assertEquals(1199, dumbbell.barrierCount);
        assertEquals(1793, dumbbell.interiorCount);
        assertEquals(1784, dumbbell.expectedA);
        assertEquals(9, dumbbell.plugCount);
        assertEquals(2, dumbbell.expectedGroups);
        assertEquals(8, dumbbell.topCenterX);
        assertEquals(10, dumbbell.topCenterY);
        assertEquals(8, dumbbell.topCenterZ);
        assertEquals(275, dumbbell.topSkin.length);

        GeometryCatalog.GeometryDef shell200 = GeometryCatalog.byName("shell200");
        assertEquals(208, shell200.sx);
        assertEquals(235224, shell200.barrierCount);
        assertEquals(7762392, shell200.interiorCount);
        assertEquals(39204, shell200.topSkin.length);

        for (GeometryCatalog.GeometryDef g : all) {
            Set<Long> seen = new HashSet<>();
            for (int[] c : g.barrierCells) {
                assertTrue(c[0] >= 0 && c[0] < g.sx && c[1] >= 0 && c[1] < g.sy && c[2] >= 0 && c[2] < g.sz,
                        g.name + " barrier cell in domain: " + c[0] + "," + c[1] + "," + c[2]);
                assertTrue(seen.add(((long) c[0] << 32) | ((long) c[1] << 16) | c[2]), g.name + " duplicate barrier cell");
            }
            assertEquals(g.barrierCount, seen.size());
            assertEquals(g.barrierCount, g.barrierCells.length);
            // barrier cells are ordered bottom-up (y, z, x)
            for (int i = 1; i < g.barrierCells.length; i++) {
                int[] p = g.barrierCells[i - 1];
                int[] q = g.barrierCells[i];
                assertTrue(p[1] < q[1] || (p[1] == q[1] && (p[2] < q[2] || (p[2] == q[2] && p[0] <= q[0]))),
                        g.name + " barrierCells sort order at " + i);
            }
        }
    }

    private static void buildAndToggle(String name) {
        GeometryCatalog.GeometryDef def = GeometryCatalog.byName(name);
        VirtualWorld world = new VirtualWorld("geo-" + name, def.sx, def.sy, def.sz);
        try (StandaloneService svc = StandaloneService.singleRegion(world, 64, 10000L, 0L)) {
            StandaloneRegion r = svc.region("r0");
            java.util.List<BlockEdit> edits = new java.util.ArrayList<>();
            for (int[] c : def.barrierCells) {
                edits.add(BlockEdit.barrier(c[0], c[1], c[2]));
            }
            StandaloneService.DirectReport rep = svc.applyDirect(edits);
            assertTrue(rep.accepted(), name + " build accepted");
            assertEquals(def.barrierCount, rep.toggles, name + " toggles");
            assertEquals(1, rep.batches, name + " one batch");
            assertTrue(r.quiescent());
            assertEquals(def.expectedA, r.engine().aCount(), name + " baseline A");
            assertEquals(def.expectedGroups, r.engine().activeGroups(), name + " baseline groups");
            SealQueryResult.Current base = assertInstanceOf(SealQueryResult.Current.class,
                    svc.queryAt(def.sourceX, def.sourceY, def.sourceZ));
            assertEquals("SEALED", base.verdict(), name + " baseline source SEALED");
            // dumbbell has two sealed groups (892 cells each); every other geometry has one group = A.
            int sourceGroup = "dumbbell".equals(name) ? 892 : def.expectedA;
            assertEquals(sourceGroup, base.groupSize(), name + " baseline group size");
            assertTrue(r.verify().ok(), name + " baseline verify");

            // Break the top-centre skin block through the event bridge -> source opens.
            assertTrue(svc.eventEdit(def.topCenterX, def.topCenterY, def.topCenterZ, false));
            assertTrue(svc.bridge().drain(10000) >= 0);
            SealQueryResult opened = svc.queryAt(def.sourceX, def.sourceY, def.sourceZ);
            if (opened instanceof SealQueryResult.Current oc) {
                assertEquals("OPEN", oc.verdict(), name + " source OPEN after top-centre break");
            } else {
                throw new AssertionError(name + " source query after break was not Current: " + opened);
            }
            assertTrue(r.verify().ok(), name + " verify after break");

            // Restore -> exact baseline state returns.
            assertTrue(svc.eventEdit(def.topCenterX, def.topCenterY, def.topCenterZ, true));
            assertTrue(svc.bridge().drain(10000) >= 0);
            SealQueryResult.Current restored = assertInstanceOf(SealQueryResult.Current.class,
                    svc.queryAt(def.sourceX, def.sourceY, def.sourceZ));
            assertEquals("SEALED", restored.verdict(), name + " restored source SEALED");
            assertEquals(def.expectedA, r.engine().aCount(), name + " restored A");
            assertEquals(def.expectedGroups, r.engine().activeGroups(), name + " restored groups");
            assertTrue(r.verify().ok(), name + " verify after restore");
        }
    }

    @Test
    void box10BuildToggleRestoreMatchesExpectedCounts() {
        buildAndToggle("box10");
    }

    @Test
    void dumbbellBuildToggleRestoreKeepsTwoGroupsAndPlugSemantics() {
        buildAndToggle("dumbbell");
    }

    @Test
    void net4BuildToggleRestoreMatchesExpectedCounts() {
        buildAndToggle("net4");
    }
}
