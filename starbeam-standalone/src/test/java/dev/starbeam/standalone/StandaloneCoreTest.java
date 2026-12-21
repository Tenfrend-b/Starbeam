package dev.starbeam.standalone;

import dev.starbeam.engine.BinaryStarMap;
import dev.starbeam.engine.runtime.SealQueryResult;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Headless standalone core: build/query/split/restore, archive round trip and direct-edit guard.
 * No Minecraft/Paper types are involved anywhere.
 */
class StandaloneCoreTest {
    private static final int C = 24;       // room centre in a 48^3 world
    private static final int SIDE = 9;      // shell 9^3, interior 7^3 (A=343, shell toggles=386)
    private static final int SHELL = 386;
    private static final int A = 343;

    private static StandaloneService newService() {
        return StandaloneService.singleRegion(VirtualWorld.cube("test", 48), 64, 5000L, 0L);
    }

    private static StandaloneService newService(int queueCapacity) {
        return StandaloneService.singleRegion(VirtualWorld.cube("test", 48), queueCapacity, 5000L, 0L);
    }

    @Test
    void buildRoomIsSealedAndQueriesAgree() {
        try (StandaloneService svc = newService()) {
            StandaloneRegion r = svc.region("r0");
            assertTrue(r.quiescent());
            StandaloneService.DirectReport rep = svc.buildRoom(C, C, C, SIDE);
            assertTrue(rep.accepted());
            assertEquals(SHELL, rep.toggles);
            assertEquals(1, rep.batches);
            assertEquals(SHELL, rep.changedBlocks);
            assertTrue(r.quiescent());
            assertEquals(A, r.engine().aCount());
            assertEquals(1, r.engine().activeGroups());
            SealQueryResult q = svc.queryAt(C, C, C);
            SealQueryResult.Current c = assertInstanceOf(SealQueryResult.Current.class, q);
            assertEquals("SEALED", c.verdict());
            assertTrue(c.a());
            assertEquals(A, c.groupSize());
            assertEquals(1, c.revision());
            assertFalse(r.isOpen(c.groupId()));
            assertEquals(c.groupId(), r.groupOf(C, C, C));
            assertTrue(r.verify().ok());
            assertTrue(r.verify().oraclePartitionEqual());
        }
    }

    @Test
    void breakAndRestoreThroughEventBridge() {
        try (StandaloneService svc = newService()) {
            StandaloneRegion r = svc.region("r0");
            HeadlessBridge bridge = svc.bridge();
            svc.buildRoom(C, C, C, SIDE);
            int wx = C, wy = C, wz = C + 4; // centre of +z wall

            assertTrue(svc.eventEdit(wx, wy, wz, false));
            assertEquals(1, bridge.pendingSize());
            assertEquals(1L, bridge.nextFlushTick());
            assertTrue(bridge.tick());
            assertTrue(bridge.isEmpty(), "accepted diff drains the pending set");
            assertTrue(bridge.drain(5000) >= 0);
            assertTrue(r.quiescent());

            SealQueryResult.Current open = assertInstanceOf(SealQueryResult.Current.class, svc.queryAt(C, C, C));
            assertEquals("OPEN", open.verdict());
            assertFalse(open.a());
            assertEquals(A - 7, r.engine().aCount(), "the 7-cell hole column leaves A");

            assertTrue(svc.eventEdit(wx, wy, wz, true));
            assertTrue(bridge.drain(5000) >= 0);
            SealQueryResult.Current sealed = assertInstanceOf(SealQueryResult.Current.class, svc.queryAt(C, C, C));
            assertEquals("SEALED", sealed.verdict());
            assertEquals(A, sealed.groupSize());
            assertEquals(A, r.engine().aCount());
            assertTrue(r.verify().ok());
        }
    }

    @Test
    void archiveRoundTripRestoresMapTopologyAndWorld(@TempDir Path dir) throws Exception {
        try (StandaloneService svc = newService()) {
            StandaloneRegion r = svc.region("r0");
            svc.buildRoom(C, C, C, SIDE);
            Path groups = dir.resolve("groups.tsv");
            Path sbm = dir.resolve("world.sbm");
            String gLine = r.saveGroupArchive(groups);
            String sLine = r.saveSbm(sbm);
            assertTrue(Files.size(groups) > 0);
            assertTrue(Files.size(sbm) > 0);
            String text = Files.readString(groups, StandardCharsets.UTF_8);
            assertTrue(text.startsWith("#STARBEAM-GROUP-ARCHIVE v2"), "v2 group archive magic");
            assertTrue(gLine.contains("groups=1"));
            assertTrue(sLine.contains("sbm v2 saved"));

            svc.destroyRoom(C, C, C, SIDE);
            assertEquals(0, r.engine().aCount());
            assertEquals("OPEN", assertInstanceOf(SealQueryResult.Current.class, svc.queryAt(C, C, C)).verdict());

            r.loadSbm(sbm);
            r.loadGroupArchive(groups);
            assertTrue(r.quiescent());
            assertEquals(A, r.engine().aCount());
            assertEquals(1, r.engine().activeGroups());
            SealQueryResult.Current c = assertInstanceOf(SealQueryResult.Current.class, svc.queryAt(C, C, C));
            assertEquals("SEALED", c.verdict());
            assertEquals(A, c.groupSize());
            assertTrue(r.world().isBarrier(C, C, C + 4), "world classification re-derived from the loaded map");
            assertTrue(r.verify().ok());
        }
    }

    @Test
    void directEditIsRejectedWhileRegionIsBacklogged() {
        try (StandaloneService svc = newService()) {
            StandaloneRegion r = svc.region("r0");
            HeadlessBridge bridge = svc.bridge();
            svc.buildRoom(C, C, C, SIDE);
            r.pauseWorker();
            assertTrue(svc.eventEdit(C, C, C + 4, false));
            assertTrue(bridge.tick()); // accepted and queued behind the paused worker
            assertTrue(bridge.isEmpty());
            assertFalse(r.quiescent());
            IllegalStateException ex = assertThrows(IllegalStateException.class,
                    () -> svc.setBlock(C, C, C - 4, false));
            assertTrue(ex.getMessage().contains("not quiescent"), ex.getMessage());
            r.resumeWorker();
            assertTrue(bridge.drain(5000) >= 0);
            assertTrue(r.quiescent());
            assertEquals("OPEN", assertInstanceOf(SealQueryResult.Current.class, svc.queryAt(C, C, C)).verdict());
            assertTrue(r.verify().ok());
        }
    }

    @Test
    void repeatedEditsToggleBackToSealedStateAndStayVerified() {
        try (StandaloneService svc = newService()) {
            StandaloneRegion r = svc.region("r0");
            svc.buildRoom(C, C, C, SIDE);
            int wx = C, wy = C, wz = C + 4;
            for (int i = 0; i < 4; i++) {
                assertTrue(svc.eventEdit(wx, wy, wz, false));
                assertTrue(svc.bridge().drain(5000) >= 0);
                assertEquals("OPEN", assertInstanceOf(SealQueryResult.Current.class, svc.queryAt(C, C, C)).verdict());
                assertTrue(svc.eventEdit(wx, wy, wz, true));
                assertTrue(svc.bridge().drain(5000) >= 0);
                assertEquals("SEALED", assertInstanceOf(SealQueryResult.Current.class, svc.queryAt(C, C, C)).verdict());
                assertEquals(A, r.engine().aCount());
            }
            assertTrue(r.verify().ok());
        }
    }

    @Test
    void worldBoundsAndRoomShapesAreValidated() {
        try (StandaloneService svc = newService()) {
            assertThrows(IllegalArgumentException.class, () -> svc.buildRoom(2, 24, 24, 9));
            assertThrows(IllegalArgumentException.class, () -> svc.buildRoom(24, 24, 24, 8));
            assertThrows(IllegalArgumentException.class, () -> VirtualWorld.cube("bad", 40));
            assertFalse(svc.covered(-1, 0, 0));
            assertTrue(svc.queryAt(-1, 0, 0) instanceof SealQueryResult.Unavailable);
            // room edits: 9^3 shell + air buffer, shell = 9^3 - 7^3 = 386
            long shell = StandaloneService.roomEdits(24, 24, 24, 9).stream().filter(BlockEdit::barrier).count();
            assertEquals(SHELL, shell);
        }
    }
}
