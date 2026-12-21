package dev.starbeam.platform;

import dev.starbeam.platform.ServiceHarness.Backing;
import dev.starbeam.platform.api.PlatformVerdict;
import dev.starbeam.platform.audit.GlassHouseAudit;
import dev.starbeam.platform.audit.VisualizationData;
import dev.starbeam.platform.audit.VisualizationSink;
import dev.starbeam.platform.command.PlatformCommandSource;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Glass-house audit + visualization data/business layer and the optional {@link VisualizationSink}
 * render hook. A 9x9x9 glass shell (386 glass blocks) around world (24,24,24) encloses 7^3=343 air
 * cells, which are exactly one SEALED A group.
 */
class PlatformGlassVisualizationTest {
    private static final String W = "test:stage";
    private Backing backing;
    private PlatformService service;

    private void start(Path dir) {
        backing = ServiceHarness.world(W, 48, 48, 48);
        Map<String, Backing> backings = new LinkedHashMap<>();
        backings.put(W, backing);
        service = new PlatformService(ServiceHarness.config(dir, W).preload(true).build());
        service.setWorldFactory(ServiceHarness.factory(backings, null));
        service.addRegion(ServiceHarness.spec("stage", W, 0, 0, 0, 48, 48, 48));
        service.init();
    }

    private List<String> cmd(String... args) {
        List<String> lines = new ArrayList<>();
        PlatformCommandSource src = PlatformCommandSource.of("tester", true, W, 24, 24, 24, lines::add);
        assertTrue(service.commands().execute(src, args));
        return lines;
    }

    private static String joined(List<String> lines) {
        return String.join("\n", lines);
    }

    private List<int[]> buildGlassShell() {
        List<int[]> changed = new ArrayList<>();
        for (int y = 20; y <= 28; y++) {
            for (int z = 20; z <= 28; z++) {
                for (int x = 20; x <= 28; x++) {
                    boolean shell = x == 20 || x == 28 || y == 20 || y == 28 || z == 20 || z == 28;
                    if (shell) {
                        backing.setBlock(x, y, z, "minecraft:glass");
                        changed.add(new int[]{x, y, z});
                    }
                }
            }
        }
        return changed;
    }

    @Test
    void glassAuditAndVisualizationDataWithRenderHook(@TempDir Path dir) {
        start(dir);
        try {
            List<int[]> changed = buildGlassShell();
            assertEquals(386, changed.size(), "9^3 - 7^3 glass blocks in the shell");
            assertEquals(386, service.notifyBlocksChanged(W, changed));
            assertTrue(service.flushNow(15000), service.syncBacklogLine());
            assertTrue(service.region("stage").isQuiescent());
            assertEquals(PlatformVerdict.SEALED, service.query(W, 24, 24, 24).verdict());
            assertEquals(343, service.query(W, 24, 24, 24).groupSize());
            assertEquals(1, service.groups().size());
            assertEquals(343, service.groups().get(0).size());
            assertEquals(PlatformVerdict.SEALED, service.groups().get(0).verdict());
            assertTrue(service.region("stage").engine().verify().ok);

            // --- glass-house audit: closed shell -> physically enclosed interior all A, no ghosts ---
            GlassHouseAudit.Result a = service.auditGlass(W, 24, 24, 24, 12);
            assertNotNull(a);
            assertTrue(a.foundGlass);
            assertTrue(a.fullyEnclosed);
            assertEquals(386, a.glassBlocks);
            assertEquals(343, a.enclosedPassable);
            assertEquals(343, a.enclosedAir);
            assertEquals(0, a.enclosedOther);
            assertEquals(343, a.enclosedA);
            assertEquals(0, a.enclosedGhostAir);
            assertEquals(0, a.enclosedGhostOther);
            assertEquals(343, a.aInBbox);
            assertEquals(0, a.aNotEnclosed);
            assertEquals(343, a.bboxA);
            assertEquals(0, a.bboxNonA);
            assertTrue(a.ghostAir.isEmpty());
            assertTrue(a.nonAAirInBbox.isEmpty());
            assertTrue(a.aNotEnclosedSamples.isEmpty());
            assertEquals(1, a.groupSummary.size());
            assertTrue(a.groupSummary.get(0).contains("SEALED size=343"), a.groupSummary.get(0));
            assertTrue(a.groupSummary.get(0).contains("A-in-glass-bbox=343"), a.groupSummary.get(0));
            assertTrue(joined(a.lines).contains("glass audit: center=(24,24,24) radius=12 glassBlocks=386"), joined(a.lines));
            assertTrue(joined(a.lines).contains("GHOST") == false);
            assertTrue(a.lines.size() >= 3);
            // The audit is data only: it does not mutate the engine or pending state.
            assertTrue(service.region("stage").isQuiescent());
            assertEquals(343, service.query(W, 24, 24, 24).groupSize());

            // --- glass command (data output; no renderer needed) ---
            String glassCmd = joined(cmd("glass", "24", "24", "24", "12"));
            assertTrue(glassCmd.contains("glass audit: center=(24,24,24) radius=12 glassBlocks=386"), glassCmd);
            assertTrue(glassCmd.contains("groups with A inside glass bbox: g0 SEALED size=343 A-in-glass-bbox=343"), glassCmd);
            assertTrue(glassCmd.contains("verdict: physical interior=343 A=343 ghostAir=0 ghostOther=0 | A-not-flood-enclosed=0"), glassCmd);
            String glassDefaultCenter = joined(cmd("glass", "12"));
            assertTrue(glassDefaultCenter.contains("center=(24,24,24)"), glassDefaultCenter);
            assertTrue(joined(cmd("glass", "99", "0", "0")).contains("no loaded region covers (99,0,0)"),
                    joined(cmd("glass", "99", "0", "0")));
            // Unloaded region -> audit returns null, command reports it.
            service.unloadRegion("stage");
            assertNotNull(service.unloadRegion("stage"));
            assertTrue(service.auditGlass(W, 24, 24, 24, 12) == null);
            assertTrue(joined(cmd("glass", "24", "24", "24")).contains("no loaded region covers (24,24,24)"),
                    joined(cmd("glass", "24", "24", "24")));
            // Reload the stage and rebuild the glass shell from the world (it is still there).
            assertTrue(service.loadRegion("stage").contains("region stage loaded"));
            assertTrue(service.flushNow(15000));
            assertEquals(PlatformVerdict.SEALED, service.query(W, 24, 24, 24).verdict());
            assertEquals(343, service.query(W, 24, 24, 24).groupSize());

            // --- visualization data (A cells + ghosts) ---
            VisualizationData data = service.visualization(W, 24, 24, 24, 12, true);
            assertEquals(24, data.centerX());
            assertEquals(24, data.centerY());
            assertEquals(24, data.centerZ());
            assertEquals(12, data.radius());
            assertEquals(30, data.seconds());
            assertTrue(data.ghostsRequested());
            assertEquals(343, data.aCells().size());
            assertTrue(data.ghosts().isEmpty(), "no ghost air in a fully enclosed, all-A glass house");
            assertFalse(data.truncated());
            assertTrue(data.endAtMillis() > System.currentTimeMillis());
            for (int[] c : data.aCells()) {
                assertTrue(c[0] >= 21 && c[0] <= 27 && c[1] >= 21 && c[1] <= 27 && c[2] >= 21 && c[2] <= 27,
                        "A cells are world coordinates of the interior");
            }
            assertTrue(joined(data.lines()).contains("visualization: center=(24,24,24) world=" + W + " radius=12 seconds=30 A=343 ghost=0"),
                    joined(data.lines()));
            assertTrue(joined(data.lines()).contains("A sample 1:"), joined(data.lines()));

            // --- viz command without a sink: data is still produced and reported as text ---
            String noSink = joined(cmd("viz", "12", "30", "ghost"));
            assertTrue(noSink.contains("no particle sink registered"), noSink);
            assertTrue(noSink.contains("A=343 ghost=0"), noSink);
            assertTrue(noSink.contains("A sample 1:"), noSink);
            assertTrue(joined(cmd("viz", "stop")).contains("no active visualization"));

            // --- viz command with a render hook: the sink receives the data; stop reaches the sink ---
            AtomicReference<VisualizationData> shown = new AtomicReference<>();
            AtomicReference<PlatformCommandSource> viewer = new AtomicReference<>();
            AtomicInteger stops = new AtomicInteger();
            service.setVisualizationSink(new VisualizationSink() {
                @Override
                public void show(PlatformCommandSource source, VisualizationData d) {
                    viewer.set(source);
                    shown.set(d);
                }

                @Override
                public void stop(PlatformCommandSource source) {
                    stops.incrementAndGet();
                }
            });
            String withSink = joined(cmd("viz", "12", "30", "ghost"));
            assertTrue(withSink.contains("visualization started"), withSink);
            assertTrue(withSink.contains("A-cells=343") || withSink.contains("A=343"), withSink);
            assertNotNull(shown.get());
            assertEquals(343, shown.get().aCells().size());
            assertTrue(shown.get().ghosts().isEmpty());
            assertEquals(12, shown.get().radius());
            assertEquals(30, shown.get().seconds());
            assertEquals("tester", viewer.get().name());
            String stopped = joined(cmd("viz", "stop"));
            assertTrue(stopped.contains("visualization stopped"), stopped);
            assertEquals(1, stops.get());

            // --- punch a hole: interior opens, A shrinks, the flood reaches the interior ---
            backing.setBlock(28, 24, 24, "minecraft:air");
            assertTrue(service.notifyBlockChanged(W, 28, 24, 24));
            assertTrue(service.flushNow(15000), service.syncBacklogLine());
            PlatformVerdict q = service.query(W, 24, 24, 24).verdict();
            assertEquals(PlatformVerdict.OPEN, q);
            assertFalse(service.query(W, 24, 24, 24).a(), "the y=24,z=24 rod lost its +X barrier");
            assertEquals(1, service.query(W, 24, 24, 24).groupsTouching().length);
            assertEquals(1, service.groups().size());
            assertEquals(PlatformVerdict.OPEN, service.groups().get(0).verdict());
            int remainingA = service.groups().get(0).size();
            assertEquals(336, remainingA, "343 interior cells minus the 7-cell rod");

            GlassHouseAudit.Result hole = service.auditGlass(W, 24, 24, 24, 12);
            assertNotNull(hole);
            assertTrue(hole.foundGlass);
            assertEquals(385, hole.glassBlocks);
            assertFalse(hole.fullyEnclosed, "flood fill escapes through the hole; nothing is physically enclosed");
            assertEquals(0, hole.enclosedPassable);
            assertEquals(0, hole.enclosedA);
            assertEquals(0, hole.enclosedGhostAir);
            assertEquals(336, hole.bboxA);
            assertEquals(336, hole.aInBbox);
            assertEquals(336, hole.aNotEnclosed);
            assertFalse(hole.aNotEnclosedSamples.isEmpty());
            assertTrue(joined(hole.lines).contains("NOTE: no fully enclosed passable cells found"), joined(hole.lines));
            assertTrue(service.region("stage").engine().verify().ok);
        } finally {
            service.close();
        }
    }
}
