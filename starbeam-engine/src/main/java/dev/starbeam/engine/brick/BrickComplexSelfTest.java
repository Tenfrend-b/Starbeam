package dev.starbeam.engine.brick;

import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Random;
import java.util.Set;

/**
 * Stress suite for nested, interlocked, fused and many-small cavity geometries, plus batch
 * transactions that split, merge or destroy sealed components. It extends the same independent
 * all-cell oracle used by BrickSelfTest and is called at the end of BrickSelfTest.main.
 */
final class ComplexBrickSelfTest {
    private ComplexBrickSelfTest() {
    }

    private static void check(boolean condition, String message) {
        BrickSelfTest.check(condition, message);
    }

    static void run(boolean verbose) {
        nestedShells(verbose);
        linkedTori(verbose);
        mortiseTenon(verbose);
        socketPillar(verbose);
        manySmallSpheres(verbose);
        gallery(verbose);
        randomBatches(verbose);
    }

    static void nestedShells(boolean verbose) {
        BrickSelfTest.scenarios++;
        int c = 64;
        StarbeamBrickEngine e = StarbeamBrickEngine.create(128, 16, b -> {
            ComplexShapes.hollowSphere(b, c, c, c, 46, 3);
            ComplexShapes.hollowSphere(b, c, c, c, 27, 3);
            ComplexShapes.hollowSphere(b, c, c, c, 14, 3);
            ComplexShapes.solidPolyhedron(b, ComplexShapes.PolyType.DODECAHEDRON, c, c, c, 7);
        });
        FullCellOracle o = oracleFrom(e);
        int[][] seeds = {
                {c + 35, c, c}, {c + 19, c, c}, {c + 8, c, c}
        };
        check(e.sealedComponentCount() == 3, "nested shells should expose three distinct cavities");
        checkSeeds(e, seeds, 0, seeds.length, true);
        checkDistinct(o, seeds);
        BrickSelfTest.checkAgainstOracle(e, o, false);

        // A wall three voxels thick needs a complete three-voxel bore, not a nick in its outer skin.
        int[][] holes = {
                {c, c, c + 44}, {c, c, c + 45}, {c, c, c + 46},
                {c, c, c + 25}, {c, c, c + 26}, {c, c, c + 27},
                {c, c, c + 12}, {c, c, c + 13}, {c, c, c + 14}
        };
        for (int[] h : holes) {
            check(e.isSolid(h[0], h[1], h[2]), "nested shell breach cell must be solid");
        }
        for (int g = 0; g < 3; g++) {
            List<StarbeamBrickEngine.BlockEdit> bore = new ArrayList<>();
            for (int k = g * 3; k < g * 3 + 3; k++) {
                bore.add(new StarbeamBrickEngine.BlockEdit(holes[k][0], holes[k][1], holes[k][2], false));
            }
            StarbeamBrickEngine.BatchResult r = e.setBlocks(bore);
            apply(o, bore);
            check(r.changedCells == 3, "a sphere wall bore should be three changed cells");
            check(e.sealedComponentCount() == 2 - g,
                    "after breaching " + (g + 1) + " nested shell(s) sealed count should be " + (2 - g)
                            + ", got " + e.sealedComponentCount());
            checkSeeds(e, seeds, 0, g + 1, false);
            checkSeeds(e, seeds, g + 1, 3, true);
            BrickSelfTest.checkAgainstOracle(e, o, false);
        }

        // Close all three holes in one transaction: three splits/restorations at once.
        List<StarbeamBrickEngine.BlockEdit> close = new ArrayList<>();
        for (int[] h : holes) {
            close.add(new StarbeamBrickEngine.BlockEdit(h[0], h[1], h[2], true));
        }
        long beforeVersion = e.version();
        StarbeamBrickEngine.BatchResult closed = e.setBlocks(close);
        apply(o, close);
        check(closed.changedCells == 9 && closed.version == beforeVersion + 1,
                "nested repair batch should be one atomic version with nine changes");
        check(e.sealedComponentCount() == 3, "atomic repair should restore all three nested cavities");
        checkSeeds(e, seeds, 0, 3, true);
        checkDistinct(o, seeds);
        BrickSelfTest.checkAgainstOracle(e, o, false);

        List<StarbeamBrickEngine.BlockEdit> open = new ArrayList<>();
        for (int[] h : holes) {
            open.add(new StarbeamBrickEngine.BlockEdit(h[0], h[1], h[2], false));
        }
        StarbeamBrickEngine.BatchResult opened = e.setBlocks(open);
        apply(o, open);
        check(opened.changedCells == 9 && e.sealedComponentCount() == 0,
                "atomic destruction should open all nested cavities");
        BrickSelfTest.checkAgainstOracle(e, o, false);
        e.setBlocks(close);
        apply(o, close);
        check(e.sealedComponentCount() == 3, "second atomic repair should restore three cavities");
        BrickSelfTest.checkAgainstOracle(e, o, false);
        BrickSelfTest.log(verbose, "nested shells: 3 -> 2 -> 1 -> 0 breaches, atomic restore/open (B=16)");
    }

    static void linkedTori(boolean verbose) {
        BrickSelfTest.scenarios++;
        int c = 96;
        StarbeamBrickEngine e = StarbeamBrickEngine.create(192, 32, b -> {
            ComplexShapes.hollowTorus(b, c, c, c, 40, 12, 3, ComplexShapes.TorusAxis.Z);
            ComplexShapes.hollowTorus(b, c + 40, c, c, 40, 12, 3, ComplexShapes.TorusAxis.Y);
        });
        FullCellOracle o = oracleFrom(e);
        int[][] seeds = {{c + 40, c, c}, {c + 80, c, c}};
        int[][] aHoles = {{c + 40, c, c + 10}, {c + 40, c, c + 11}, {c + 40, c, c + 12}};
        int[][] bHoles = {{c + 80, c + 10, c}, {c + 80, c + 11, c}, {c + 80, c + 12, c}};
        List<StarbeamBrickEngine.BlockEdit> openA = new ArrayList<>();
        List<StarbeamBrickEngine.BlockEdit> closeA = new ArrayList<>();
        List<StarbeamBrickEngine.BlockEdit> openB = new ArrayList<>();
        List<StarbeamBrickEngine.BlockEdit> closeB = new ArrayList<>();
        for (int[] h : aHoles) {
            check(e.isSolid(h[0], h[1], h[2]), "linked-torus A bore cell must be solid");
            openA.add(new StarbeamBrickEngine.BlockEdit(h[0], h[1], h[2], false));
            closeA.add(new StarbeamBrickEngine.BlockEdit(h[0], h[1], h[2], true));
        }
        for (int[] h : bHoles) {
            check(e.isSolid(h[0], h[1], h[2]), "linked-torus B bore cell must be solid");
            openB.add(new StarbeamBrickEngine.BlockEdit(h[0], h[1], h[2], false));
            closeB.add(new StarbeamBrickEngine.BlockEdit(h[0], h[1], h[2], true));
        }
        check(e.sealedComponentCount() == 2, "two linked hollow tori should give two separate cavities");
        checkSeeds(e, seeds, 0, 2, true);
        checkDistinct(o, seeds);
        BrickSelfTest.checkAgainstOracle(e, o, false);

        e.setBlocks(openA);
        apply(o, openA);
        check(e.sealedComponentCount() == 1, "breach of torus A should leave torus B sealed");
        checkSeeds(e, seeds, 0, 1, false);
        checkSeeds(e, seeds, 1, 2, true);
        BrickSelfTest.checkAgainstOracle(e, o, false);
        e.setBlocks(closeA);
        apply(o, closeA);

        e.setBlocks(openB);
        apply(o, openB);
        check(e.sealedComponentCount() == 1, "breach of torus B should leave torus A sealed");
        checkSeeds(e, seeds, 0, 1, true);
        checkSeeds(e, seeds, 1, 2, false);
        BrickSelfTest.checkAgainstOracle(e, o, false);
        e.setBlocks(closeB);
        apply(o, closeB);

        List<StarbeamBrickEngine.BlockEdit> destroy = new ArrayList<>(openA);
        destroy.addAll(openB);
        StarbeamBrickEngine.BatchResult r = e.setBlocks(destroy);
        apply(o, destroy);
        check(r.changedCells == 6 && e.sealedComponentCount() == 0,
                "breaking both linked tori atomically should destroy both sealed cavities");
        BrickSelfTest.checkAgainstOracle(e, o, false);
        List<StarbeamBrickEngine.BlockEdit> repair = new ArrayList<>(closeA);
        repair.addAll(closeB);
        e.setBlocks(repair);
        apply(o, repair);
        check(e.sealedComponentCount() == 2, "repair both linked tori should restore two cavities");
        checkDistinct(o, seeds);
        BrickSelfTest.checkAgainstOracle(e, o, false);
        BrickSelfTest.log(verbose, "linked hollow tori: Hopf-link topology keeps two cavities distinct");
    }

    static void mortiseTenon(boolean verbose) {
        BrickSelfTest.scenarios++;
        StarbeamBrickEngine e = StarbeamBrickEngine.create(128, 16, b -> {
            ComplexShapes.hollowBox(b, 16, 32, 32, 64, 96, 96, 6);
            ComplexShapes.hollowBox(b, 64, 32, 32, 112, 96, 96, 6);
            ComplexShapes.solidBox(b, 58, 56, 56, 76, 72, 72);
        });
        FullCellOracle o = oracleFrom(e);
        int[][] seeds = {{40, 64, 64}, {88, 64, 64}};
        List<StarbeamBrickEngine.BlockEdit> removeTenon = boxEdits(false, 58, 56, 56, 76, 72, 72);
        check(removeTenon.size() == 4608, "tenon batch should be 4608 cells");
        check(e.sealedComponentCount() == 2, "two hollow boxes before removing tenon");
        checkSeeds(e, seeds, 0, 2, true);
        checkDistinct(o, seeds);
        BrickSelfTest.checkAgainstOracle(e, o, false);

        StarbeamBrickEngine.BatchResult removed = e.setBlocks(removeTenon);
        apply(o, removeTenon);
        check(removed.changedCells == 4608 && removed.affectedBricks == 8,
                "tenon removal should be one 4608-cell transaction over 8 bricks: " + removed.changedCells
                        + "/" + removed.affectedBricks);
        check(e.sealedComponentCount() == 1, "removing the tenon must merge the two sealed chambers");
        checkSeeds(e, seeds, 0, 2, true);
        check(!labelsDiffer(o, seeds[0], seeds[1]), "merged chambers should share one oracle label");
        BrickSelfTest.checkAgainstOracle(e, o, false);

        List<StarbeamBrickEngine.BlockEdit> insertTenon = boxEdits(true, 58, 56, 56, 76, 72, 72);
        StarbeamBrickEngine.BatchResult inserted = e.setBlocks(insertTenon);
        apply(o, insertTenon);
        check(inserted.changedCells == 4608 && e.sealedComponentCount() == 2,
                "re-inserting the tenon must split the merged chamber into two");
        checkDistinct(o, seeds);
        BrickSelfTest.checkAgainstOracle(e, o, false);

        List<StarbeamBrickEngine.BlockEdit> roofBore = boxEdits(false, 40, 64, 90, 41, 65, 96);
        List<StarbeamBrickEngine.BlockEdit> roofRepair = boxEdits(true, 40, 64, 90, 41, 65, 96);
        check(roofBore.size() == 6, "box roof bore should be six cells thick");
        for (StarbeamBrickEngine.BlockEdit edit : roofBore) {
            check(e.isSolid(edit.x(), edit.y(), edit.z()), "first box top wall should be solid");
        }
        StarbeamBrickEngine.BatchResult roofOpened = e.setBlocks(roofBore);
        apply(o, roofBore);
        check(roofOpened.changedCells == 6, "roof bore should change six cells");
        check(e.sealedComponentCount() == 1, "opening box A should leave only box B sealed");
        checkSeeds(e, seeds, 0, 1, false);
        checkSeeds(e, seeds, 1, 2, true);
        BrickSelfTest.checkAgainstOracle(e, o, false);
        e.setBlocks(roofRepair);
        apply(o, roofRepair);
        check(e.sealedComponentCount() == 2, "repairing box A should restore its separate cavity");
        BrickSelfTest.checkAgainstOracle(e, o, false);
        BrickSelfTest.log(verbose, "mortise/tenon boxes: 4608-cell tenon removal merges 2 cavities, insertion splits");
    }

    static void socketPillar(boolean verbose) {
        BrickSelfTest.scenarios++;
        StarbeamBrickEngine e = StarbeamBrickEngine.create(128, 16, b -> {
            ComplexShapes.hollowBox(b, 16, 16, 16, 112, 112, 112, 6);
            ComplexShapes.hollowSphere(b, 46, 64, 64, 14, 2);
            ComplexShapes.hollowSphere(b, 82, 64, 64, 14, 2);
            for (int x = 42; x <= 86; x++) {
                for (int dy = -4; dy <= 4; dy++) {
                    for (int dz = -4; dz <= 4; dz++) {
                        if (dy * dy + dz * dz <= 16) {
                            b.set(x, 64 + dy, 64 + dz, true);
                        }
                    }
                }
            }
        });
        FullCellOracle o = oracleFrom(e);
        int[][] seeds = {{64, 70, 70}, {46, 70, 64}, {82, 70, 64}};
        List<StarbeamBrickEngine.BlockEdit> removePillar = pillarEdits(false);
        List<StarbeamBrickEngine.BlockEdit> insertPillar = pillarEdits(true);
        check(e.sealedComponentCount() == 3,
                "box with two ball sockets and a pillar starts with three cavities");
        checkSeeds(e, seeds, 0, 3, true);
        checkDistinct(o, seeds);
        BrickSelfTest.checkAgainstOracle(e, o, false);

        StarbeamBrickEngine.BatchResult removed = e.setBlocks(removePillar);
        apply(o, removePillar);
        check(removed.changedCells == removePillar.size() && e.sealedComponentCount() == 1,
                "removing the pillar should merge all three sealed regions");
        checkSeeds(e, seeds, 0, 3, true);
        check(!labelsDiffer(o, seeds[0], seeds[1]) && !labelsDiffer(o, seeds[1], seeds[2]),
                "all three sockets should be one oracle component after pillar removal");
        BrickSelfTest.checkAgainstOracle(e, o, false);

        List<StarbeamBrickEngine.BlockEdit> roofBore = boxEdits(false, 64, 64, 106, 65, 65, 112);
        List<StarbeamBrickEngine.BlockEdit> roofRepair = boxEdits(true, 64, 64, 106, 65, 65, 112);
        check(roofBore.size() == 6, "socket box roof bore should be six cells thick");
        for (StarbeamBrickEngine.BlockEdit edit : roofBore) {
            check(e.isSolid(edit.x(), edit.y(), edit.z()), "box roof breach cell should be solid");
        }
        StarbeamBrickEngine.BatchResult roofOpened = e.setBlocks(roofBore);
        apply(o, roofBore);
        check(roofOpened.changedCells == 6, "socket roof bore should change six cells");
        check(e.sealedComponentCount() == 0, "opening the merged box should leak the whole component");
        BrickSelfTest.checkAgainstOracle(e, o, false);
        e.setBlocks(roofRepair);
        apply(o, roofRepair);
        check(e.sealedComponentCount() == 1, "closing the roof should reseal the merged component");
        StarbeamBrickEngine.BatchResult inserted = e.setBlocks(insertPillar);
        apply(o, insertPillar);
        check(inserted.changedCells == insertPillar.size() && e.sealedComponentCount() == 3,
                "re-inserting the pillar should split the merged cavity into three");
        checkDistinct(o, seeds);
        BrickSelfTest.checkAgainstOracle(e, o, false);

        e.setBlocks(roofBore);
        apply(o, roofBore);
        check(e.sealedComponentCount() == 2,
                "opening only the outer box should leave both socket cavities sealed");
        checkSeeds(e, seeds, 0, 1, false);
        checkSeeds(e, seeds, 1, 3, true);
        BrickSelfTest.checkAgainstOracle(e, o, false);
        e.setBlocks(roofRepair);
        apply(o, roofRepair);
        check(e.sealedComponentCount() == 3, "roof repair should restore all three sealed components");
        BrickSelfTest.checkAgainstOracle(e, o, false);
        BrickSelfTest.log(verbose, "ball sockets + pillar: 3 -> 1 -> 0 -> 1 -> 3, then 3 -> 2 -> 3");
    }

    static void manySmallSpheres(boolean verbose) {
        BrickSelfTest.scenarios++;
        int side = 128;
        int[][] seeds = new int[125][3];
        int idx = 0;
        for (int i = 0; i < 5; i++) {
            for (int j = 0; j < 5; j++) {
                for (int k = 0; k < 5; k++) {
                    seeds[idx][0] = 34 + i * 14;
                    seeds[idx][1] = 34 + j * 14;
                    seeds[idx][2] = 34 + k * 14;
                    idx++;
                }
            }
        }
        StarbeamBrickEngine e = StarbeamBrickEngine.create(side, 32, b -> {
            for (int[] seed : seeds) {
                ComplexShapes.hollowSphere(b, seed[0], seed[1], seed[2], 6, 2);
            }
        });
        FullCellOracle o = oracleFrom(e);
        check(e.sealedComponentCount() == 125, "5x5x5 hollow spheres should give 125 sealed cavities");
        checkSeeds(e, seeds, 0, 125, true);
        checkDistinct(o, seeds);
        BrickSelfTest.checkAgainstOracle(e, o, false);

        List<StarbeamBrickEngine.BlockEdit> break50 = new ArrayList<>();
        for (int i = 0; i < 50; i++) {
            break50.add(new StarbeamBrickEngine.BlockEdit(seeds[i][0] + 5, seeds[i][1], seeds[i][2], false));
            break50.add(new StarbeamBrickEngine.BlockEdit(seeds[i][0] + 6, seeds[i][1], seeds[i][2], false));
        }
        StarbeamBrickEngine.BatchResult massDestroy = e.setBlocks(break50);
        apply(o, break50);
        check(massDestroy.changedCells == 100 && e.sealedComponentCount() == 75,
                "destroying 50 spheres with a 100-cell batch should leave 75 sealed components");
        checkSeeds(e, seeds, 0, 50, false);
        checkSeeds(e, seeds, 50, 125, true);
        BrickSelfTest.checkAgainstOracle(e, o, false);

        List<StarbeamBrickEngine.BlockEdit> repair50 = new ArrayList<>();
        for (int i = 0; i < 50; i++) {
            repair50.add(new StarbeamBrickEngine.BlockEdit(seeds[i][0] + 5, seeds[i][1], seeds[i][2], true));
            repair50.add(new StarbeamBrickEngine.BlockEdit(seeds[i][0] + 6, seeds[i][1], seeds[i][2], true));
        }
        StarbeamBrickEngine.BatchResult massRepair = e.setBlocks(repair50);
        apply(o, repair50);
        check(massRepair.changedCells == 100 && e.sealedComponentCount() == 125,
                "repairing 50 spheres in one batch should restore 125 sealed components");
        BrickSelfTest.checkAgainstOracle(e, o, false);

        List<StarbeamBrickEngine.BlockEdit> breakAll = new ArrayList<>(250);
        for (int[] seed : seeds) {
            breakAll.add(new StarbeamBrickEngine.BlockEdit(seed[0] + 5, seed[1], seed[2], false));
            breakAll.add(new StarbeamBrickEngine.BlockEdit(seed[0] + 6, seed[1], seed[2], false));
        }
        StarbeamBrickEngine.BatchResult allDestroyed = e.setBlocks(breakAll);
        apply(o, breakAll);
        check(allDestroyed.changedCells == 250 && e.sealedComponentCount() == 0 && !e.isAnyAirtight(),
                "destroying all 125 spheres atomically should yield zero sealed components");
        BrickSelfTest.checkAgainstOracle(e, o, false);
        List<StarbeamBrickEngine.BlockEdit> repairAll = new ArrayList<>(250);
        for (int[] seed : seeds) {
            repairAll.add(new StarbeamBrickEngine.BlockEdit(seed[0] + 5, seed[1], seed[2], true));
            repairAll.add(new StarbeamBrickEngine.BlockEdit(seed[0] + 6, seed[1], seed[2], true));
        }
        e.setBlocks(repairAll);
        apply(o, repairAll);
        check(e.sealedComponentCount() == 125, "repairing all 125 spheres should restore 125 cavities");
        checkDistinct(o, seeds);
        BrickSelfTest.checkAgainstOracle(e, o, false);
        BrickSelfTest.log(verbose, "125 small spheres: 100-cell mass destroy leaves 75, 250-cell destroy leaves 0");
    }

    static void gallery(boolean verbose) {
        BrickSelfTest.scenarios++;
        final int side = 256;
        final int[] xs = {48, 112, 176};
        final int[] ys = {48, 112, 176};
        final int[] zs = {80, 176};
        final int[][] seeds = new int[13][];
        StarbeamBrickEngine e = StarbeamBrickEngine.create(side, 32, b -> {
            int i = 0;
            int cx = xs[i % 3], cy = ys[(i / 3) % 3], cz = zs[i / 9];
            i++;
            ComplexShapes.hollowBox(b, cx - 22, cy - 22, cz - 22, cx + 22, cy + 22, cz + 22, 3);
            seeds[0] = new int[]{cx, cy, cz};
            cx = xs[i % 3]; cy = ys[(i / 3) % 3]; cz = zs[i / 9]; i++;
            ComplexShapes.hollowBox(b, cx - 28, cy - 18, cz - 16, cx + 28, cy + 18, cz + 16, 3);
            seeds[1] = new int[]{cx, cy, cz};
            cx = xs[i % 3]; cy = ys[(i / 3) % 3]; cz = zs[i / 9]; i++;
            ComplexShapes.hollowSphere(b, cx, cy, cz, 24, 2);
            seeds[2] = new int[]{cx, cy, cz};
            cx = xs[i % 3]; cy = ys[(i / 3) % 3]; cz = zs[i / 9]; i++;
            ComplexShapes.hollowEllipsoid(b, cx, cy, cz, 27, 17, 13, 2);
            seeds[3] = new int[]{cx, cy, cz};
            cx = xs[i % 3]; cy = ys[(i / 3) % 3]; cz = zs[i / 9]; i++;
            ComplexShapes.hollowTorus(b, cx, cy, cz, 18, 9, 2, ComplexShapes.TorusAxis.Z);
            seeds[4] = new int[]{cx + 18, cy, cz};
            cx = xs[i % 3]; cy = ys[(i / 3) % 3]; cz = zs[i / 9]; i++;
            ComplexShapes.hollowSquareRing(b, cx, cy, cz, 24, 13, 8, 2);
            seeds[5] = new int[]{cx + 18, cy, cz};
            ComplexShapes.PolyType[] types = {
                    ComplexShapes.PolyType.TETRAHEDRON, ComplexShapes.PolyType.OCTAHEDRON,
                    ComplexShapes.PolyType.DODECAHEDRON, ComplexShapes.PolyType.ICOSAHEDRON};
            for (int p = 0; p < 4; p++) {
                cx = xs[i % 3]; cy = ys[(i / 3) % 3]; cz = zs[i / 9]; i++;
                ComplexShapes.hollowPolyhedronByVoxelDilation(b, types[p], cx, cy, cz, 22, 2);
                seeds[6 + p] = new int[]{cx, cy, cz};
            }
            // dumbbell: two large lobes, a tapered chain of balls, voxel-dilated shell
            cx = xs[i % 3]; cy = ys[(i / 3) % 3]; cz = zs[i / 9]; i++;
            int[] off = {-15, -8, -4, 0, 4, 8, 15};
            double[] ax = new double[off.length], ay = new double[off.length];
            double[] az = new double[off.length], ar = new double[off.length];
            for (int q = 0; q < off.length; q++) {
                ax[q] = cx + off[q]; ay[q] = cy; az[q] = cz;
                ar[q] = (q == 0 || q == 6) ? 9 : 5;
            }
            ComplexShapes.unionOfBallsShell(b, ax, ay, az, ar, 2);
            seeds[10] = new int[]{cx, cy, cz};
            // curved chili/pepper pod
            cx = xs[i % 3]; cy = ys[(i / 3) % 3]; cz = zs[i / 9]; i++;
            double[][] path = ComplexShapes.podCentersAndRadii(32, 38, 12, 8, 4);
            double[] px = new double[path.length], py = new double[path.length];
            double[] pz = new double[path.length], pr = new double[path.length];
            for (int q = 0; q < path.length; q++) {
                px[q] = cx + path[q][0]; py[q] = cy + path[q][1]; pz[q] = cz; pr[q] = path[q][3];
            }
            ComplexShapes.unionOfBallsShell(b, px, py, pz, pr, 2);
            seeds[11] = new int[]{cx - 18, cy, cz};
            // fused grape cluster: eight overlapping lobes with one connected cavity
            cx = xs[i % 3]; cy = ys[(i / 3) % 3]; cz = zs[i / 9]; i++;
            double[] gx = new double[8], gy = new double[8], gz = new double[8], gr = new double[8];
            int q = 0;
            for (int sx = -1; sx <= 1; sx += 2) {
                for (int sy = -1; sy <= 1; sy += 2) {
                    for (int sz = -1; sz <= 1; sz += 2) {
                        gx[q] = cx + sx * 5; gy[q] = cy + sy * 5; gz[q] = cz + sz * 5; gr[q] = 8; q++;
                    }
                }
            }
            ComplexShapes.unionOfBallsShell(b, gx, gy, gz, gr, 2);
            seeds[12] = new int[]{cx + 5, cy + 5, cz + 5};
            if (i != 13) {
                throw new IllegalStateException("gallery shape count mismatch");
            }
        });
        FullCellOracle o = oracleFrom(e);
        check(e.sealedComponentCount() == 13, "13-shape gallery should expose 13 sealed cavities");
        checkSeeds(e, seeds, 0, seeds.length, true);
        checkDistinct(o, seeds);
        BrickSelfTest.checkAgainstOracle(e, o, false);

        int bx = 176, by = 48, bz = 80; // the sphere is shape #2 at slot (176,48,80)
        List<StarbeamBrickEngine.BlockEdit> sphereBore = List.of(
                new StarbeamBrickEngine.BlockEdit(bx + 23, by, bz, false),
                new StarbeamBrickEngine.BlockEdit(bx + 24, by, bz, false));
        List<StarbeamBrickEngine.BlockEdit> sphereRepair = List.of(
                new StarbeamBrickEngine.BlockEdit(bx + 23, by, bz, true),
                new StarbeamBrickEngine.BlockEdit(bx + 24, by, bz, true));
        for (StarbeamBrickEngine.BlockEdit edit : sphereBore) {
            check(e.isSolid(edit.x(), edit.y(), edit.z()), "gallery sphere shell cells should be solid");
        }
        StarbeamBrickEngine.BatchResult bore = e.setBlocks(sphereBore);
        apply(o, sphereBore);
        check(bore.changedCells == 2, "gallery sphere wall bore should change two cells");
        check(e.sealedComponentCount() == 12, "breaching the gallery sphere should leave 12 sealed shapes");
        BrickSelfTest.checkAgainstOracle(e, o, false);
        e.setBlocks(sphereRepair);
        apply(o, sphereRepair);
        check(e.sealedComponentCount() == 13, "repairing the gallery sphere should restore 13 cavities");
        BrickSelfTest.checkAgainstOracle(e, o, false);
        BrickSelfTest.log(verbose, "gallery: cube, cuboid, sphere, ellipsoid, torus, square ring, tetra/octa/dodeca/icosa, dumbbell, chili, fused grapes (13 sealed)");
    }

    static void randomBatches(boolean verbose) {
        BrickSelfTest.scenarios++;
        int side = 32;
        int brick = 8;
        Random rng = new Random(0xB47C4E5L);
        FullCellOracle oracle = new FullCellOracle(side);
        StarbeamBrickEngine e = StarbeamBrickEngine.create(side, brick, b -> {
            for (int z = 0; z < side; z++) {
                for (int y = 0; y < side; y++) {
                    for (int x = 0; x < side; x++) {
                        if (rng.nextDouble() < 0.43) {
                            b.set(x, y, z, true);
                            oracle.setBlock(x, y, z, true);
                        }
                    }
                }
            }
        });
        BrickSelfTest.checkAgainstOracle(e, oracle, false);
        long emptyVersion = e.version();
        StarbeamBrickEngine.BatchResult emptyBatch = e.setBlocks(List.of());
        BrickSelfTest.check(emptyBatch.changedCells == 0 && emptyBatch.version == emptyVersion
                        && e.version() == emptyVersion,
                "an empty batch must be a version-preserving no-op");
        int[] sizes = {125, 216, 343, 512, 729, 1024};
        int maxAffected = 0;
        for (int size : sizes) {
            List<StarbeamBrickEngine.BlockEdit> edits = new ArrayList<>(size);
            for (int k = 0; k < size; k++) {
                edits.add(new StarbeamBrickEngine.BlockEdit(rng.nextInt(side), rng.nextInt(side),
                        rng.nextInt(side), rng.nextBoolean()));
            }
            long before = e.version();
            StarbeamBrickEngine.BatchResult r = e.setBlocks(edits);
            apply(oracle, edits);
            if (r.changedCells > 0) {
                BrickSelfTest.check(e.version() == before + 1,
                        "one batch should bump the version exactly once");
                BrickSelfTest.check(r.version == e.version(), "batch version mismatch");
            } else {
                BrickSelfTest.check(e.version() == before, "no-op batch must not bump version");
            }
            maxAffected = Math.max(maxAffected, r.affectedBricks);
            BrickSelfTest.check(r.affectedBricks <= r.changedCells || r.changedCells == 0,
                    "affected brick count cannot exceed changed cells");
            BrickSelfTest.checkAgainstOracle(e, oracle, true);
        }
        BrickSelfTest.log(verbose, "random batches of 125..1024 changes across 8^3 bricks: every step matches exhaustive oracle; max affected bricks=" + maxAffected);
    }

    private static FullCellOracle oracleFrom(StarbeamBrickEngine e) {
        FullCellOracle oracle = new FullCellOracle(e.side());
        for (int z = 0; z < e.side(); z++) {
            for (int y = 0; y < e.side(); y++) {
                for (int x = 0; x < e.side(); x++) {
                    if (e.isSolid(x, y, z)) {
                        oracle.setBlock(x, y, z, true);
                    }
                }
            }
        }
        return oracle;
    }

    private static void apply(FullCellOracle oracle, List<StarbeamBrickEngine.BlockEdit> edits) {
        for (StarbeamBrickEngine.BlockEdit edit : edits) {
            oracle.setBlock(edit.x(), edit.y(), edit.z(), edit.solid());
        }
    }

    private static List<StarbeamBrickEngine.BlockEdit> boxEdits(boolean solid,
                                                          int x0, int y0, int z0,
                                                          int x1, int y1, int z1) {
        List<StarbeamBrickEngine.BlockEdit> edits = new ArrayList<>();
        for (int z = z0; z < z1; z++) {
            for (int y = y0; y < y1; y++) {
                for (int x = x0; x < x1; x++) {
                    edits.add(new StarbeamBrickEngine.BlockEdit(x, y, z, solid));
                }
            }
        }
        return edits;
    }

    private static List<StarbeamBrickEngine.BlockEdit> pillarEdits(boolean solid) {
        List<StarbeamBrickEngine.BlockEdit> edits = new ArrayList<>();
        for (int x = 42; x <= 86; x++) {
            for (int dy = -4; dy <= 4; dy++) {
                for (int dz = -4; dz <= 4; dz++) {
                    if (dy * dy + dz * dz <= 16) {
                        edits.add(new StarbeamBrickEngine.BlockEdit(x, 64 + dy, 64 + dz, solid));
                    }
                }
            }
        }
        return edits;
    }

    private static void checkSeeds(StarbeamBrickEngine e, int[][] seeds, int from, int to,
                                   boolean expectedAirtight) {
        for (int i = from; i < to; i++) {
            boolean actual = e.isCellAirtight(seeds[i][0], seeds[i][1], seeds[i][2]);
            BrickSelfTest.check(actual == expectedAirtight,
                    "seed " + i + " airtight=" + actual + " expected=" + expectedAirtight);
        }
    }

    private static void checkDistinct(FullCellOracle oracle, int[][] seeds) {
        FullCellOracle.Snapshot snap = oracle.analyze();
        Set<Integer> labels = new HashSet<>();
        for (int[] seed : seeds) {
            int x = seed[0], y = seed[1], z = seed[2];
            int idx = x + snap.side * (y + snap.side * z);
            int label = snap.labels[idx];
            BrickSelfTest.check(label >= 0 && !snap.exterior[label], "seed must lie in a sealed oracle component");
            BrickSelfTest.check(labels.add(label), "seeds must belong to distinct sealed oracle components");
        }
    }

    private static boolean labelsDiffer(FullCellOracle oracle, int[] a, int[] b) {
        FullCellOracle.Snapshot snap = oracle.analyze();
        int side = snap.side;
        int la = snap.labels[a[0] + side * (a[1] + side * a[2])];
        int lb = snap.labels[b[0] + side * (b[1] + side * b[2])];
        return la != lb;
    }
}
