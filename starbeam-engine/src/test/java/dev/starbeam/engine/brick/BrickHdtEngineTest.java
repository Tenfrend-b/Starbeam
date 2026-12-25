package dev.starbeam.engine.brick;

import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.List;
import java.util.Random;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Correctness of the two-level brick-HDT backend against an independent cell flood fill.
 * Exercises single edits, scattered batches, dense batches, lazy sub-brick materialisation and
 * the exact top-summary composition check.
 */
class BrickHdtEngineTest {
    private static final int SIDE = 64;
    private static final int BRICK = 32;
    private static final int SUB = 16;

    @Test
    void twoLevelUpdatesMatchCellOracleAndComposeExactly() {
        HollowCube cube = new HollowCube(SIDE, 6, 2, true);
        SolidBitmap initial = new SolidBitmap(SIDE, BRICK);
        cube.initialize(initial);
        FullCellOracle oracle = new FullCellOracle(SIDE);
        for (int z = 0; z < SIDE; z++) {
            for (int y = 0; y < SIDE; y++) {
                for (int x = 0; x < SIDE; x++) {
                    oracle.setBlock(x, y, z, initial.isSolid(x, y, z));
                }
            }
        }
        StarbeamBrickEngine engine = StarbeamBrickEngine.createWithSubBricks(SIDE, BRICK, SUB,
                bitmap -> cube.initialize(bitmap));
        assertEquals(SUB, engine.subBrickSize());
        FullCellOracle.Snapshot snap = oracle.analyze();
        assertEquals(snap.sealedComponents, engine.stats().sealedComponents());
        assertEquals(snap.sealedComponents > 0, engine.isAnyAirtight());
        for (int z = 0; z < SIDE; z += 7) {
            for (int y = 0; y < SIDE; y += 5) {
                for (int x = 0; x < SIDE; x += 9) {
                    assertEquals(snap.isAirtightAt(x, y, z), engine.isCellAirtight(x, y, z));
                }
            }
        }

        Random rnd = new Random(20261225L);
        // Close the tunnel -> a sealed cavity appears; sub-bricks are materialised lazily.
        assertEquals(0, engine.stats().sealedComponents());
        engine.setBlock(cube.holeX(), cube.holeY(), cube.holeZ(), true);
        snap = oracle.analyze();
        oracle.setBlock(cube.holeX(), cube.holeY(), cube.holeZ(), true);
        snap = oracle.analyze();
        assertEquals(snap.sealedComponents, engine.stats().sealedComponents());
        assertTrue(engine.isAnyAirtight());
        assertTrue(engine.debugValidateSubSummaries());

        // Alternating single edits around the wall/interior.
        for (int i = 0; i < 80; i++) {
            int x = rnd.nextInt(SIDE);
            int y = rnd.nextInt(SIDE);
            int z = rnd.nextInt(SIDE);
            boolean solid = rnd.nextBoolean();
            engine.setBlock(x, y, z, solid);
            oracle.setBlock(x, y, z, solid);
            if (i % 10 == 0) {
                snap = oracle.analyze();
                assertEquals(snap.sealedComponents, engine.stats().sealedComponents(), "step " + i);
                assertEquals(snap.sealedComponents > 0, engine.isAnyAirtight());
                assertTrue(engine.debugValidateSubSummaries(), "sub cache at step " + i);
                for (int k = 0; k < 12; k++) {
                    int sx = rnd.nextInt(SIDE);
                    int sy = rnd.nextInt(SIDE);
                    int sz = rnd.nextInt(SIDE);
                    assertEquals(snap.isAirtightAt(sx, sy, sz),
                            engine.isCellAirtight(sx, sy, sz), "cell at step " + i);
                }
            }
        }

        // Scattered sparse batch across many top bricks.
        List<StarbeamBrickEngine.BlockEdit> scattered = new ArrayList<>();
        for (int i = 0; i < 24; i++) {
            int x = rnd.nextInt(SIDE);
            int y = rnd.nextInt(SIDE);
            int z = rnd.nextInt(SIDE);
            boolean solid = rnd.nextBoolean();
            scattered.add(new StarbeamBrickEngine.BlockEdit(x, y, z, solid));
            oracle.setBlock(x, y, z, solid);
        }
        engine.setBlocks(scattered);
        snap = oracle.analyze();
        assertEquals(snap.sealedComponents, engine.stats().sealedComponents());
        assertTrue(engine.debugValidateSubSummaries());

        // Dense local batch in one top brick selects the direct top-brick path and invalidates
        // the cached sub grid safely.
        List<StarbeamBrickEngine.BlockEdit> dense = new ArrayList<>();
        for (int i = 0; i < 80; i++) {
            int x = 1 + rnd.nextInt(30);
            int y = 1 + rnd.nextInt(30);
            int z = 33 + rnd.nextInt(30);
            boolean solid = rnd.nextBoolean();
            dense.add(new StarbeamBrickEngine.BlockEdit(x, y, z, solid));
            oracle.setBlock(x, y, z, solid);
        }
        engine.setBlocks(dense);
        snap = oracle.analyze();
        assertEquals(snap.sealedComponents, engine.stats().sealedComponents());
        assertTrue(engine.debugValidateSubSummaries());
        for (int k = 0; k < 20; k++) {
            int x = rnd.nextInt(SIDE);
            int y = rnd.nextInt(SIDE);
            int z = rnd.nextInt(SIDE);
            assertEquals(snap.isAirtightAt(x, y, z), engine.isCellAirtight(x, y, z));
        }
        // After a dense batch a sparse edit must rebuild the sub grid and remain exact.
        int x = rnd.nextInt(30) + 1;
        int y = rnd.nextInt(30) + 1;
        int z = rnd.nextInt(30) + 1;
        boolean solid = rnd.nextBoolean();
        engine.setBlock(x, y, z, solid);
        oracle.setBlock(x, y, z, solid);
        snap = oracle.analyze();
        assertEquals(snap.sealedComponents, engine.stats().sealedComponents());
        assertTrue(engine.debugValidateSubSummaries());
    }
}
