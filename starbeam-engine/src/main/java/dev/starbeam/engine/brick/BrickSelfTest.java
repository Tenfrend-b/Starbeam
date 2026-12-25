package dev.starbeam.engine.brick;

import java.util.Random;

/**
 * Built-in deterministic correctness suite. The oracle is an independent all-cell flood fill.
 */
public final class BrickSelfTest {
    static long checks;
    static int scenarios;

    private BrickSelfTest() {
    }

    public static void main(String[] args) {
        long start = System.nanoTime();
        boolean verbose = args.length > 0 && args[0].equals("--verbose");
        try {
            basicSingleCavity();
            log(verbose, "single all-solid world, one-cell cavity, opening path");
            largeHollowCube();
            log(verbose, "hollow 128^3 cube: close/open hole and invisible interior edit");
            randomScenario("dense-16-B4", 16, 4, 0.50, 0x51A7E1L, 260, verbose);
            randomScenario("sparse-24-B8", 24, 8, 0.35, 0x51A7E2L, 220, verbose);
            randomScenario("very-dense-20-B4", 20, 4, 0.68, 0x51A7E3L, 240, verbose);
            randomScenario("alternating-32-B16", 32, 16, 0.50, 0x51A7E4L, 120, verbose);
            ComplexBrickSelfTest.run(verbose);
        } catch (Throwable t) {
            System.err.println("SELFTEST FAILED after " + checks + " checks: " + t);
            t.printStackTrace(System.err);
            System.exit(1);
            return;
        }
        double seconds = (System.nanoTime() - start) / 1e9;
        System.out.println("SELFTEST PASS: " + checks + " checks in " + scenarios
                + " scenarios, " + String.format("%.3f", seconds) + " s");
    }

    static void log(boolean verbose, String message) {
        if (verbose) {
            System.out.println("[ok] " + message);
        }
    }

    static void check(boolean condition, String message) {
        checks++;
        if (!condition) {
            throw new AssertionError(message);
        }
    }

    static void checkAgainstOracle(StarbeamBrickEngine engine, FullCellOracle oracle,
                                   boolean exhaustiveCells) {
        FullCellOracle.Snapshot snap = oracle.analyze();
        StarbeamBrickEngine.Stats stats = engine.stats();
        check(engine.sealedComponentCount() == snap.sealedComponents,
                "sealed count engine=" + engine.sealedComponentCount() + " oracle=" + snap.sealedComponents);
        check(engine.isAnyAirtight() == (snap.sealedComponents > 0), "isAnyAirtight differs from oracle");
        check(stats.sealedComponents() == snap.sealedComponents, "stats.sealedComponents differs");
        check(stats.solidCells() == snap.solidCells, "solid cell count differs");
        check(stats.airCells() == snap.airCells, "air cell count differs");
        check(stats.graphVertices() == stats.localComponents(),
                "active graph vertices should equal local brick components");
        if (exhaustiveCells) {
            for (int z = 0; z < engine.side(); z++) {
                for (int y = 0; y < engine.side(); y++) {
                    for (int x = 0; x < engine.side(); x++) {
                        boolean expected = snap.isSolid(x, y, z) ? false : snap.isAirtightAt(x, y, z);
                        boolean actual = engine.isCellAirtight(x, y, z);
                        check(actual == expected, "cell mismatch at (" + x + "," + y + "," + z + ")");
                    }
                }
            }
        } else {
            Random sampler = new Random(0x0C0FFEE ^ engine.version());
            int side = engine.side();
            int samples = Math.min(80, side * side * side);
            for (int i = 0; i < samples; i++) {
                int x = sampler.nextInt(side);
                int y = sampler.nextInt(side);
                int z = sampler.nextInt(side);
                boolean expected = !snap.isSolid(x, y, z) && snap.isAirtightAt(x, y, z);
                check(engine.isCellAirtight(x, y, z) == expected,
                        "sampled point mismatch at (" + x + "," + y + "," + z + ")");
            }
        }
    }

    private static void basicSingleCavity() {
        scenarios++;
        int side = 8;
        int brick = 4;
        FullCellOracle oracle = new FullCellOracle(side);
        for (int z = 0; z < side; z++) {
            for (int y = 0; y < side; y++) {
                for (int x = 0; x < side; x++) {
                    oracle.setBlock(x, y, z, true);
                }
            }
        }
        StarbeamBrickEngine engine = StarbeamBrickEngine.create(side, brick,
                bitmap -> bitmap.fillBox(0, 0, 0, side, side, side));
        checkAgainstOracle(engine, oracle, true);
        check(engine.airCells() == 0, "all-solid world should have zero air");

        engine.setBlock(4, 4, 4, false);
        oracle.setBlock(4, 4, 4, false);
        check(engine.isAnyAirtight(), "removing one interior block should make a sealed cavity");
        check(engine.sealedComponentCount() == 1, "one single-cell cavity expected");
        checkAgainstOracle(engine, oracle, true);

        // A boundary pocket is exterior, so it is not counted as airtight.
        engine.setBlock(0, 4, 4, false);
        oracle.setBlock(0, 4, 4, false);
        check(engine.sealedComponentCount() == 1, "independent boundary pocket must be exterior");
        check(!engine.isCellAirtight(0, 4, 4), "boundary pocket must not be airtight");
        checkAgainstOracle(engine, oracle, true);

        // Open a one-cell-wide corridor to the boundary: the sealed component must disappear.
        for (int x = 1; x <= 3; x++) {
            engine.setBlock(x, 4, 4, false);
            oracle.setBlock(x, 4, 4, false);
        }
        check(engine.sealedComponentCount() == 0, "opened cavity must become exterior");
        check(!engine.isAnyAirtight(), "opened cavity must not be airtight");
        checkAgainstOracle(engine, oracle, true);

        long before = engine.version();
        StarbeamBrickEngine.UpdateResult noop = engine.setBlock(4, 4, 4, false);
        check(!noop.changed && engine.version() == before, "no-op must not change the version");
    }

    private static void largeHollowCube() {
        scenarios++;
        int side = 128;
        HollowCube cube = new HollowCube(side, 16, 2, true);
        StarbeamBrickEngine engine = StarbeamBrickEngine.create(side, cube);
        int cx = side / 2;
        int cy = side / 2;
        int cz = side / 2;
        check(!engine.isAnyAirtight(), "open hole must leak");
        check(!engine.isCellAirtight(cx, cy, cz), "room center should be exterior through the tunnel");

        StarbeamBrickEngine.UpdateResult closed = engine.setBlock(cube.holeX(), cube.holeY(), cube.holeZ(), true);
        check(closed.changed && !closed.airtightBefore && closed.airtightAfter,
                "filling the outermost tunnel block should seal the room");
        check(engine.sealedComponentCount() == 1, "hollow cube should form exactly one sealed component");
        check(engine.isCellAirtight(cx, cy, cz), "room center should now be sealed");
        check(engine.isCellAirtight(cx + 1, cy, cz), "neighboring room cell should be sealed");

        // Put a lone block in the middle of the room. It cannot change the brick's boundary
        // connectivity signature: all six faces still expose the same single air component.
        StarbeamBrickEngine.Stats before = engine.stats();
        engine.setBlock(cx, cy, cz, true);
        StarbeamBrickEngine.Stats after = engine.stats();
        check(engine.version() == before.version() + 1, "interior block edit should bump version");
        check(after.graphEdges() == before.graphEdges(), "signature-neutral edit must not touch graph edges");
        check(after.localComponents() == before.localComponents(),
                "signature-neutral edit must not disturb local component count");
        check(engine.sealedComponentCount() == 1 && engine.isCellAirtight(cx + 1, cy, cz),
                "sealed room must stay sealed around an isolated interior block");
        engine.setBlock(cx, cy, cz, false);

        StarbeamBrickEngine.UpdateResult opened = engine.setBlock(cube.holeX(), cube.holeY(), cube.holeZ(), false);
        check(opened.changed && opened.airtightBefore && !opened.airtightAfter,
                "breaking the tunnel block should open the room");
        check(!engine.isAnyAirtight() && !engine.isCellAirtight(cx, cy, cz),
                "open room must not be reported airtight");

        for (int i = 0; i < 20; i++) {
            StarbeamBrickEngine.UpdateResult r =
                    engine.setBlock(cube.holeX(), cube.holeY(), cube.holeZ(), true);
            check(r.airtightAfter && r.sealedComponentsAfter == 1, "repeated close should seal");
            check(engine.isCellAirtight(cx, cy, cz), "sealed point must remain sealed");
            StarbeamBrickEngine.UpdateResult back =
                    engine.setBlock(cube.holeX(), cube.holeY(), cube.holeZ(), false);
            check(!back.airtightAfter && back.sealedComponentsAfter == 0, "repeated open should leak");
            check(!engine.isCellAirtight(cx, cy, cz), "open point must remain exterior");
        }
    }

    private static void randomScenario(String name, int side, int brick, double density,
                                       long seed, int steps, boolean verbose) {
        scenarios++;
        Random rng = new Random(seed);
        FullCellOracle oracle = new FullCellOracle(side);
        WorldInitializer initializer = bitmap -> {
            for (int z = 0; z < side; z++) {
                for (int y = 0; y < side; y++) {
                    for (int x = 0; x < side; x++) {
                        if (rng.nextDouble() < density) {
                            bitmap.set(x, y, z, true);
                            oracle.setBlock(x, y, z, true);
                        }
                    }
                }
            }
        };
        StarbeamBrickEngine engine = StarbeamBrickEngine.create(side, brick, initializer);
        checkAgainstOracle(engine, oracle, false);
        int maxSealed = oracle.analyze().sealedComponents;
        long transitions = 0;
        boolean previous = engine.isAnyAirtight();
        for (int step = 0; step < steps; step++) {
            int x = rng.nextInt(side);
            int y = rng.nextInt(side);
            int z = rng.nextInt(side);
            boolean wantSolid = rng.nextInt(100) < (int) (density * 100);
            boolean before = oracle.getBlock(x, y, z);
            oracle.setBlock(x, y, z, wantSolid);
            StarbeamBrickEngine.UpdateResult result = engine.setBlock(x, y, z, wantSolid);
            check(result.changed == (before != wantSolid), "changed flag mismatch");
            boolean exhaustive = step % 23 == 0 || step == steps - 1;
            checkAgainstOracle(engine, oracle, exhaustive);
            boolean now = engine.isAnyAirtight();
            if (now != previous) {
                transitions++;
                previous = now;
            }
            maxSealed = Math.max(maxSealed, oracle.analyze().sealedComponents);
        }
        log(verbose, name + ": side=" + side + ", brick=" + brick + ", density=" + density
                + ", updates=" + steps + ", ncomp=" + oracle.analyze().componentCount
                + ", maxSealed=" + maxSealed + ", answerFlips=" + transitions);
    }
}
