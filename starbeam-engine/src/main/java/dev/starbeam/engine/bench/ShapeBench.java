package dev.starbeam.engine.bench;

import dev.starbeam.engine.BinaryStarMap;
import dev.starbeam.engine.SealEngine;
import dev.starbeam.engine.SealEngine.EngineChange;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Comparator;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;

/**
 * Broad shape / realistic-construction benchmark.
 *
 * <p>Every shape is an arbitrary set of air cells far from the domain boundary; its barrier is
 * exactly the 6-neighbour boundary of that air set. Placing all barrier cells therefore seals
 * exactly the air set (the engine computes A itself; none of the expected cells are injected).
 * Shapes are built one barrier block at a time, bottom-up (a realistic player order), then a top
 * cap is removed one block at a time (truncate), rebuilt (repair), and the whole shell is broken
 * one block at a time (delete). A separate two-chamber scenario opens a doorway block-by-block to
 * exercise group merging. All phases run through the same {@link SealEngine#applyChanges} path as
 * the Paper plugin's worker.</p>
 *
 * <p>Run: {@code java -Xmx3G -cp 'starbeam-engine/target/classes;starbeam-core/target/classes'
 * dev.starbeam.engine.bench.ShapeBench [outCsv] [--no-delete] [--only=name1,name2]}</p>
 */
public final class ShapeBench {
    private ShapeBench() {
    }

    private static final int CX = 512, CY = 512, CZ = 512;

    static final class Shape {
        String name;
        HashSet<Long> air = new HashSet<>();
        List<long[]> barriers = new ArrayList<>(); // {packed}
        List<long[]> doorway = new ArrayList<>();
    }

    static final class Phase {
        final String shape;
        final String name;
        final List<Long> samples = new ArrayList<>();
        long totalNs;
        long maxNs;
        int maxIndex = -1;
        long maxAdded;
        long maxRemoved;
        int maxA;
        int maxGroups;
        int endA;
        int endGroups;
        int fallback;
        int fast;
        final java.util.Map<String, Integer> fallbackReasons = new java.util.TreeMap<>();
        int verified; // 1 ok, 0 fail, -1 not checked
        String slowAt = "";
        String note = "";
        int ops() { return samples.size(); }

        Phase(String shape, String name) {
            this.shape = shape;
            this.name = name;
        }

        void add(long ns, SealEngine e, SealEngine.BatchResult br, String at) {
            samples.add(ns);
            totalNs += ns;
            if (ns > maxNs) {
                maxNs = ns;
                maxIndex = samples.size() - 1;
                slowAt = at;
                maxAdded = br.addedA;
                maxRemoved = br.removedA;
            }
            if (br.fallbackUsed) {
                fallback++;
                String r = br.fallbackReason == null ? "unknown" : br.fallbackReason;
                int cut = r.indexOf(':');
                if (cut > 0) r = r.substring(0, cut);
                fallbackReasons.merge(r, 1, Integer::sum);
            }
            if (br.debugFastOrientNanos > 0 || br.debugFastRootNanos > 0) fast++;
            maxA = Math.max(maxA, e.aCount());
            maxGroups = Math.max(maxGroups, e.activeGroups());
        }

        double pct(double p) {
            if (samples.isEmpty()) return 0;
            List<Long> c = new ArrayList<>(samples);
            c.sort(Long::compareTo);
            int idx = (int) Math.ceil(p * c.size()) - 1;
            idx = Math.max(0, Math.min(c.size() - 1, idx));
            return c.get(idx) / 1_000_000.0;
        }
    }

    // ------------------------------------------------------------------
    // generators
    // ------------------------------------------------------------------
    private static long at(int x, int y, int z) {
        return BinaryStarMap.pack(CX + x, CY + y, CZ + z);
    }

    private static void addAir(HashSet<Long> air, int x, int y, int z) {
        if (x > -400 && x < 400 && y > -400 && y < 400 && z > -400 && z < 400) {
            air.add(at(x, y, z));
        }
    }

    private static void addBall(HashSet<Long> air, double cx, double cy, double cz, double r) {
        int R = (int) Math.ceil(r);
        double r2 = r * r;
        for (int x = (int) Math.floor(cx - r); x <= (int) Math.ceil(cx + r); x++) {
            for (int y = (int) Math.floor(cy - r); y <= (int) Math.ceil(cy + r); y++) {
                for (int z = (int) Math.floor(cz - r); z <= (int) Math.ceil(cz + r); z++) {
                    double dx = x - cx, dy = y - cy, dz = z - cz;
                    if (dx * dx + dy * dy + dz * dz <= r2) addAir(air, x, y, z);
                }
            }
        }
    }

    /** Capsule from a to b with radius r; samples densely so union is a solid tube. */
    private static void addCapsule(HashSet<Long> air, double x1, double y1, double z1,
                                   double x2, double y2, double z2, double r) {
        double dx = x2 - x1, dy = y2 - y1, dz = z2 - z1;
        double len = Math.sqrt(dx * dx + dy * dy + dz * dz);
        int steps = Math.max(2, (int) Math.ceil(len / 0.45));
        for (int i = 0; i <= steps; i++) {
            double t = i / (double) steps;
            addBall(air, x1 + dx * t, y1 + dy * t, z1 + dz * t, r);
        }
    }

    private static Shape shape(String name, HashSet<Long> air) {
        Shape s = new Shape();
        s.name = name;
        s.air = air;
        HashSet<Long> barrier = new HashSet<>();
        for (long p : air) {
            for (int d = 0; d < 6; d++) {
                long q = BinaryStarMap.offset(p, d);
                if (BinaryStarMap.inBounds(q) && !air.contains(q)) {
                    barrier.add(q);
                }
            }
        }
        s.barriers = new ArrayList<>(barrier.size());
        for (long p : barrier) {
            s.barriers.add(new long[]{p});
        }
        // bottom-up layer order, then z/x; deterministic and realistic for building walls.
        s.barriers.sort(Comparator.<long[]>comparingInt(p -> BinaryStarMap.py(p[0]))
                .thenComparingInt(p -> BinaryStarMap.pz(p[0]))
                .thenComparingInt(p -> BinaryStarMap.px(p[0])));
        return s;
    }

    private static Shape cuboid(String name, int hx, int hy, int hz) {
        HashSet<Long> air = new HashSet<>();
        for (int x = -hx; x <= hx; x++)
            for (int y = -hy; y <= hy; y++)
                for (int z = -hz; z <= hz; z++) addAir(air, x, y, z);
        return shape(name, air);
    }

    private static Shape sphere(String name, double r) {
        HashSet<Long> air = new HashSet<>();
        addBall(air, 0, 0, 0, r);
        return shape(name, air);
    }

    private static Shape ellipsoid(String name, double rx, double ry, double rz) {
        HashSet<Long> air = new HashSet<>();
        for (int x = (int) -Math.ceil(rx); x <= Math.ceil(rx); x++)
            for (int y = (int) -Math.ceil(ry); y <= Math.ceil(ry); y++)
                for (int z = (int) -Math.ceil(rz); z <= Math.ceil(rz); z++) {
                    double a = x / rx, b = y / ry, c = z / rz;
                    if (a * a + b * b + c * c <= 1.0) addAir(air, x, y, z);
                }
        return shape(name, air);
    }

    private static Shape egg(String name, double rx, double ry) {
        HashSet<Long> air = new HashSet<>();
        for (int y = (int) -Math.ceil(ry); y <= Math.ceil(ry); y++) {
            double t = y / ry;
            double hr = rx * Math.sqrt(Math.max(0, 1 - t * t)) * (1 - 0.28 * t);
            for (int x = (int) -Math.ceil(hr); x <= Math.ceil(hr); x++)
                for (int z = (int) -Math.ceil(hr); z <= Math.ceil(hr); z++) {
                    if (x * x + z * z <= hr * hr) addAir(air, x, y, z);
                }
        }
        return shape(name, air);
    }

    private static Shape island(String name, int radius, int height) {
        HashSet<Long> air = new HashSet<>();
        for (int x = -radius; x <= radius; x++) {
            for (int z = -radius; z <= radius; z++) {
                double d = Math.sqrt(x * x + z * z) / radius;
                if (d > 1.0) continue;
                int top = (int) Math.round(height * Math.pow(1 - d * d, 0.55)
                        + 2.0 * Math.sin(x * 0.45) * Math.cos(z * 0.38));
                int bottom = -height / 2 + (int) Math.round(3 * Math.sin((x + z) * 0.25));
                for (int y = bottom; y <= top; y++) addAir(air, x, y, z);
            }
        }
        return shape(name, air);
    }

    private static Shape snake(String name) {
        HashSet<Long> air = new HashSet<>();
        // one continuous winding tube through 3D; path parameter sampled densely.
        for (int i = 0; i <= 220; i++) {
            double t = i / 220.0;
            double x = 30 * Math.sin(t * Math.PI * 3.0);
            double y = 18 * Math.sin(t * Math.PI * 4.0 + 0.7);
            double z = 34 * Math.cos(t * Math.PI * 3.0) - 34 + 34 * (t - 0.5);
            addBall(air, x, y, z, 3.2);
        }
        return shape(name, air);
    }

    private static Shape tree(String name) {
        HashSet<Long> air = new HashSet<>();
        // trunk and recursive branches as capsules; solid branching air network.
        addCapsule(air, 0, -26, 0, 0, 4, 0, 3.0);
        addCapsule(air, 0, 4, 0, -18, 20, 4, 2.4);
        addCapsule(air, 0, 4, 0, 19, 19, -5, 2.4);
        addCapsule(air, 0, 10, 0, -9, 30, -5, 2.0);
        addCapsule(air, 0, 10, 0, 10, 31, 5, 2.0);
        addCapsule(air, -18, 20, 4, -26, 28, 8, 1.8);
        addCapsule(air, -18, 20, 4, -14, 29, -4, 1.6);
        addCapsule(air, 19, 19, -5, 27, 27, -9, 1.8);
        addCapsule(air, 19, 19, -5, 24, 28, 2, 1.6);
        addCapsule(air, -9, 30, -5, -14, 36, -9, 1.4);
        addCapsule(air, 10, 31, 5, 15, 37, 9, 1.4);
        return shape(name, air);
    }

    private static Shape dumbbell(String name) {
        HashSet<Long> air = new HashSet<>();
        addBall(air, -28, 0, 0, 13);
        addBall(air, 28, 0, 0, 13);
        addCapsule(air, -22, 0, 0, 22, 0, 0, 3.2);
        return shape(name, air);
    }

    private static Shape flower(String name) {
        HashSet<Long> air = new HashSet<>();
        addBall(air, 0, 0, 0, 10);
        for (int k = 0; k < 6; k++) {
            double a = k * Math.PI * 2 / 6;
            double px = 28 * Math.cos(a), pz = 28 * Math.sin(a);
            addBall(air, px, 0, pz, 8);
            addCapsule(air, 6 * Math.cos(a), 0, 6 * Math.sin(a), px, 0, pz, 2.2);
        }
        return shape(name, air);
    }

    private static Shape radial(String name) {
        HashSet<Long> air = new HashSet<>();
        addBall(air, 0, 0, 0, 8);
        int[][] dirs = {
                {1, 0, 0}, {-1, 0, 0}, {0, 1, 0}, {0, -1, 0}, {0, 0, 1}, {0, 0, -1},
                {1, 1, 1}, {-1, -1, -1}, {1, -1, 1}, {-1, 1, -1}
        };
        for (int[] d : dirs) {
            addCapsule(air, 4 * d[0], 4 * d[1], 4 * d[2],
                    26 * d[0], 26 * d[1], 26 * d[2], 2.2);
            addBall(air, 28 * d[0], 28 * d[1], 28 * d[2], 4.5);
        }
        return shape(name, air);
    }

    private static Shape pipeMesh(String name) {
        HashSet<Long> air = new HashSet<>();
        int[] nodes = {-18, 18};
        for (int x : nodes) for (int y : nodes) for (int z : nodes) addBall(air, x, y, z, 5.0);
        // x edges
        for (int y : nodes) for (int z : nodes) addCapsule(air, -18, y, z, 18, y, z, 1.8);
        for (int x : nodes) for (int z : nodes) addCapsule(air, x, -18, z, x, 18, z, 1.8);
        for (int x : nodes) for (int y : nodes) addCapsule(air, x, y, -18, x, y, 18, 1.8);
        return shape(name, air);
    }

    private static Shape pipeSerpentine(String name) {
        HashSet<Long> air = new HashSet<>();
        for (int i = 0; i < 80; i++) {
            addAir(air, i - 40, -10 + (i / 16) * 4, ((i / 16) % 2 == 0 ? 1 : -1) * ((i % 16) - 8));
            addAir(air, i - 40, -9 + (i / 16) * 4, ((i / 16) % 2 == 0 ? 1 : -1) * ((i % 16) - 8));
            addAir(air, i - 40, -10 + (i / 16) * 4, ((i / 16) % 2 == 0 ? 1 : -1) * ((i % 16) - 8) + 1);
        }
        return shape(name, air);
    }

    private static Shape combo(String name) {
        HashSet<Long> air = new HashSet<>();
        addBall(air, -32, 0, 0, 14);
        for (int x = 24; x <= 46; x++)
            for (int y = -9; y <= 9; y++)
                for (int z = -11; z <= 11; z++) addAir(air, x, y, z);
        addCapsule(air, -20, 0, 0, 28, 0, 0, 3.0);
        return shape(name, air);
    }

    private static Shape convexPoly(String name, double[][] normals, double radius) {
        return shape(name, convexSet(normals, radius, 0, 0, 0));
    }

    private static HashSet<Long> convexSet(double[][] normals, double radius, double ox, double oy, double oz) {
        HashSet<Long> air = new HashSet<>();
        int R = (int) Math.ceil(radius);
        for (int x = (int) Math.floor(-radius + ox); x <= Math.ceil(radius + ox); x++)
            for (int y = (int) Math.floor(-radius + oy); y <= Math.ceil(radius + oy); y++)
                for (int z = (int) Math.floor(-radius + oz); z <= Math.ceil(radius + oz); z++) {
                    boolean in = true;
                    double lx = x - ox, ly = y - oy, lz = z - oz;
                    for (double[] n : normals) {
                        if (n[0] * lx + n[1] * ly + n[2] * lz > radius) {
                            in = false;
                            break;
                        }
                    }
                    if (in) addAir(air, x, y, z);
                }
        return air;
    }

    private static double[][] unitNormals(double[][] raw) {
        double[][] out = new double[raw.length][];
        for (int i = 0; i < raw.length; i++) {
            double l = Math.sqrt(raw[i][0] * raw[i][0] + raw[i][1] * raw[i][1] + raw[i][2] * raw[i][2]);
            out[i] = new double[]{raw[i][0] / l, raw[i][1] / l, raw[i][2] / l};
        }
        return out;
    }

    private static double PHI = (1 + Math.sqrt(5)) / 2;

    private static Shape tetra() {
        double[][] n = unitNormals(new double[][]{{-1, -1, -1}, {-1, 1, 1}, {1, -1, 1}, {1, 1, -1}});
        return convexPoly("poly_tetrahedron", n, 13.5);
    }

    private static Shape octa() {
        double[][] n = unitNormals(new double[][]{{1, 1, 1}, {1, 1, -1}, {1, -1, 1}, {1, -1, -1},
                {-1, 1, 1}, {-1, 1, -1}, {-1, -1, 1}, {-1, -1, -1}});
        return convexPoly("poly_octahedron", n, 13.0);
    }

    private static Shape dodeca() {
        return convexPoly("poly_dodecahedron", dodecaNormals(), 11.0);
    }

    private static double[][] dodecaNormals() {
        List<double[]> raw = new ArrayList<>();
        double[] p = {0, 1, PHI};
        for (int sx : new int[]{1, -1}) for (int sy : new int[]{1, -1})
            raw.add(new double[]{sx * p[0], sy * p[1], p[2]});
        for (int sx : new int[]{1, -1}) for (int sy : new int[]{1, -1})
            raw.add(new double[]{sx * p[1], p[2], sy * p[0]});
        for (int sx : new int[]{1, -1}) for (int sy : new int[]{1, -1})
            raw.add(new double[]{sx * p[0], sy * p[1], -p[2]});
        for (int sx : new int[]{1, -1}) for (int sy : new int[]{1, -1})
            raw.add(new double[]{sx * p[1], -p[2], sy * p[0]});
        return unitNormals(raw.toArray(new double[0][]));
    }

    private static Shape icosa() {
        return convexPoly("poly_icosahedron", icosaNormals(), 10.5);
    }

    private static double[][] icosaNormals() {
        double ip = 1 / PHI;
        List<double[]> raw = new ArrayList<>();
        for (int sx : new int[]{1, -1}) for (int sy : new int[]{1, -1}) for (int sz : new int[]{1, -1}) {
            raw.add(new double[]{sx * p(1), sy * p(1), sz * p(1)});
        }
        for (int s1 : new int[]{1, -1}) for (int s2 : new int[]{1, -1}) {
            raw.add(new double[]{0, s1 * ip, s2 * PHI});
            raw.add(new double[]{s1 * ip, s2 * PHI, 0});
            raw.add(new double[]{s1 * PHI, 0, s2 * ip});
        }
        return unitNormals(raw.toArray(new double[0][]));
    }

    private static Shape polyCombo() {
        HashSet<Long> air = new HashSet<>();
        air.addAll(convexSet(dodecaNormals(), 9.5, -27, 0, 0));
        air.addAll(convexSet(icosaNormals(), 9.5, 27, 0, 0));
        addCapsule(air, -20, 0, 0, 20, 0, 0, 3.0);
        return shape("poly_combo_dodeca_icosa", air);
    }

    private static double p(double v) {
        return v;
    }

    private static Shape twoChambers() {
        Shape s = new Shape();
        s.name = "merge_two_chambers";
        for (int x = -34; x <= -15; x++)
            for (int y = -8; y <= 8; y++)
                for (int z = -9; z <= 9; z++) addAir(s.air, x, y, z);
        for (int x = 15; x <= 34; x++)
            for (int y = -8; y <= 8; y++)
                for (int z = -9; z <= 9; z++) addAir(s.air, x, y, z);
        // a tunnel connecting the two rooms; its shell is part of the barrier, plus a removable
        // 3x3 plug in the middle that keeps the two groups separate until the merge phase.
        for (int x = -14; x <= 14; x++)
            for (int y = -1; y <= 1; y++)
                for (int z = -1; z <= 1; z++) addAir(s.air, x, y, z);
        HashSet<Long> barrier = new HashSet<>();
        for (long p : s.air) {
            for (int d = 0; d < 6; d++) {
                long q = BinaryStarMap.offset(p, d);
                if (BinaryStarMap.inBounds(q) && !s.air.contains(q)) barrier.add(q);
            }
        }
        s.barriers = new ArrayList<>();
        // plug: the tunnel cross-section at x=0; after building, break these one block at a time.
        for (int y = -1; y <= 1; y++) for (int z = -1; z <= 1; z++) {
            long q = at(0, y, z);
            barrier.add(q);
            s.doorway.add(new long[]{q});
        }
        for (long p : barrier) s.barriers.add(new long[]{p});
        s.barriers.sort(Comparator.<long[]>comparingInt(p -> BinaryStarMap.py(p[0]))
                .thenComparingInt(p -> BinaryStarMap.pz(p[0])).thenComparingInt(p -> BinaryStarMap.px(p[0])));
        return s;
    }

    // ------------------------------------------------------------------
    // runner
    // ------------------------------------------------------------------
    private static int runPhase(ShapeBench.Phase ph, SealEngine e, List<long[]> cells, boolean barrier, boolean checkOracle) {
        for (int i = 0; i < cells.size(); i++) {
            long p = cells.get(i)[0];
            int x = BinaryStarMap.px(p), y = BinaryStarMap.py(p), z = BinaryStarMap.pz(p);
            EngineChange change = barrier
                    ? EngineChange.barrier(x, y, z)
                    : EngineChange.passable(x, y, z);
            long t = System.nanoTime();
            SealEngine.BatchResult br = e.applyChanges(List.of(change));
            long ns = System.nanoTime() - t;
            ph.add(ns, e, br, (barrier ? "place " : "break ") + (x - CX) + "," + (y - CY) + "," + (z - CZ)
                    + " A+" + br.addedA + " A-" + br.removedA);
        }
        boolean ok = e.verify().ok;
        if (checkOracle) {
            ok = ok && Arrays.equals(e.currentPartition(), e.oraclePartition());
        }
        ph.verified = ok ? 1 : 0;
        return ok ? 0 : 1;
    }

    private static void printPhase(Phase p, StringBuilder csv, StringBuilder out) {
        int n = p.ops();
        String fb = p.fallbackReasons.isEmpty() ? "" : " fb=" + p.fallbackReasons;
        String line = String.format(Locale.ROOT,
                "%-20s %-9s ops=%5d total=%8.2fms p50=%7.3f p95=%8.3f p99=%8.3f max=%8.3f A=%d groups=%d peakGroups=%d fast=%d fallback=%d%s verify=%s",
                p.shape, p.name, n, p.totalNs / 1e6, p.pct(0.50), p.pct(0.95), p.pct(0.99), p.maxNs / 1e6,
                p.endA, p.endGroups, p.maxGroups, p.fast, p.fallback, fb,
                p.verified == 1 ? "OK" : (p.verified == 0 ? "FAIL" : "-"));
        out.append(line).append('\n');
        if (n > 0) {
            out.append(String.format(Locale.ROOT, "  slowest #%d %.3fms %s (A+%d A-%d) %s%n",
                    p.maxIndex, p.maxNs / 1e6, p.slowAt, p.maxAdded, p.maxRemoved,
                    p.note == null ? "" : p.note));
        }
        csv.append(String.format(Locale.ROOT,
                "%s,%s,%d,%.3f,%.3f,%.3f,%.3f,%.3f,%d,%d,%d,%d,%d,\"%s\"%n",
                p.shape, p.name, n, p.totalNs / 1e6, p.pct(0.50), p.pct(0.95), p.pct(0.99),
                p.maxNs / 1e6, p.maxA, p.maxGroups, p.fast, p.fallback, p.verified,
                (p.slowAt == null ? "" : p.slowAt.replace("\"", "'"))));
    }

    private static void runShape(Shape s, boolean doDelete, boolean onlyMerge, StringBuilder csv, StringBuilder out) {
        if (onlyMerge && !s.name.startsWith("merge_")) return;
        if (!onlyMerge && s.name.startsWith("merge_")) return;
        BinaryStarMap map = new BinaryStarMap();
        map.resetAllPassable();
        SealEngine e = new SealEngine(map);
        e.rebuildIndexFromMap();
        int failures = 0;

        Phase build = new Phase(s.name, "build");
        failures += runPhase(build, e, s.barriers, true, false);
        build.endA = e.aCount();
        build.endGroups = e.activeGroups();
        build.verified = e.verify().ok && Arrays.equals(e.currentPartition(), e.oraclePartition()) ? 1 : 0;
        printPhase(build, csv, out);

        // top 25% by y => truncate cap; break in reverse build order (realistic top-down demolition)
        int cut = Math.max(1, s.barriers.size() / 4);
        List<long[]> cap = new ArrayList<>(s.barriers.subList(s.barriers.size() - cut, s.barriers.size()));
        List<long[]> capRev = new ArrayList<>(cap);
        java.util.Collections.reverse(capRev);
        Phase trunc = new Phase(s.name, "truncate");
        failures += runPhase(trunc, e, capRev, false, false);
        trunc.endA = e.aCount();
        trunc.endGroups = e.activeGroups();
        trunc.verified = e.verify().ok && Arrays.equals(e.currentPartition(), e.oraclePartition()) ? 1 : 0;
        printPhase(trunc, csv, out);

        Phase repair = new Phase(s.name, "repair");
        failures += runPhase(repair, e, cap, true, false);
        repair.endA = e.aCount();
        repair.endGroups = e.activeGroups();
        repair.verified = e.verify().ok && Arrays.equals(e.currentPartition(), e.oraclePartition()) ? 1 : 0;
        printPhase(repair, csv, out);

        if (doDelete) {
            List<long[]> allRev = new ArrayList<>(s.barriers);
            java.util.Collections.reverse(allRev);
            Phase del = new Phase(s.name, "delete");
            failures += runPhase(del, e, allRev, false, false);
            del.endA = e.aCount();
            del.endGroups = e.activeGroups();
            del.verified = e.aCount() == 0 && e.activeGroups() == 0 ? 1 : 0;
            printPhase(del, csv, out);
        }
        if (failures > 0) {
            out.append("  !!! VERIFY FAILURES for ").append(s.name).append(": ").append(failures).append('\n');
        }
        e = null;
        map = null;
    }

    private static void runMerge(StringBuilder csv, StringBuilder out) {
        Shape s = twoChambers();
        BinaryStarMap map = new BinaryStarMap();
        map.resetAllPassable();
        SealEngine e = new SealEngine(map);
        e.rebuildIndexFromMap();
        Phase build = new Phase(s.name, "build");
        runPhase(build, e, s.barriers, true, false);
        build.endA = e.aCount();
        build.endGroups = e.activeGroups();
        build.verified = e.verify().ok && Arrays.equals(e.currentPartition(), e.oraclePartition()) ? 1 : 0;
        printPhase(build, csv, out);
        int groupsBefore = e.activeGroups();
        int aBefore = e.aCount();
        // break doorway cells one at a time; 3x3x3 hole is much larger than a 1x2 doorway but
        // reliably merges the two rooms; use x=0 plane 3x3 first then depth.
        s.doorway.sort(Comparator.<long[]>comparingInt(p -> BinaryStarMap.px(p[0]))
                .thenComparingInt(p -> BinaryStarMap.py(p[0])).thenComparingInt(p -> BinaryStarMap.pz(p[0])));
        Phase merge = new Phase(s.name, "merge_open");
        runPhase(merge, e, s.doorway, false, false);
        merge.endA = e.aCount();
        merge.endGroups = e.activeGroups();
        merge.verified = e.verify().ok && Arrays.equals(e.currentPartition(), e.oraclePartition()) ? 1 : 0;
        merge.note = "groups " + groupsBefore + "->" + e.activeGroups() + ", A " + aBefore + "->" + e.aCount();
        printPhase(merge, csv, out);
    }

    private static Phase warmup() {
        BinaryStarMap map = new BinaryStarMap();
        map.resetAllPassable();
        SealEngine e = new SealEngine(map);
        e.rebuildIndexFromMap();
        Shape s = cuboid("warmup", 8, 6, 7);
        Phase p = new Phase("warmup", "build");
        runPhase(p, e, s.barriers, true, false);
        return p;
    }

    public static void main(String[] args) throws IOException {
        String outPath = "shape-bench.csv";
        boolean doDelete = true;
        boolean onlyMerge = false;
        String onlyNames = null;
        for (String a : args) {
            if (a.equals("--no-delete")) doDelete = false;
            else if (a.equals("--merge-only")) onlyMerge = true;
            else if (a.startsWith("--only=")) onlyNames = a.substring("--only=".length());
            else if (!a.startsWith("--")) outPath = a;
        }
        for (int i = 0; i < 2; i++) {
            long t = System.nanoTime();
            warmup();
            System.out.println("warmup " + i + " " + (System.nanoTime() - t) / 1_000_000 + " ms");
        }
        List<Shape> shapes = new ArrayList<>();
        shapes.add(cuboid("cuboid", 22, 14, 16));
        shapes.add(cuboid("poly_cube", 13, 13, 13));
        shapes.add(sphere("sphere", 22));
        shapes.add(ellipsoid("ellipsoid", 28, 18, 14));
        shapes.add(egg("egg", 19, 24));
        shapes.add(island("island", 28, 17));
        shapes.add(snake("snake"));
        shapes.add(tree("tree"));
        shapes.add(dumbbell("dumbbell"));
        shapes.add(flower("flower"));
        shapes.add(radial("radial"));
        shapes.add(pipeMesh("pipe_mesh"));
        shapes.add(pipeSerpentine("pipe_serpentine"));
        shapes.add(combo("combo_sphere_box_pipe"));
        shapes.add(tetra());
        shapes.add(octa());
        shapes.add(dodeca());
        shapes.add(icosa());
        shapes.add(polyCombo());
        shapes.add(twoChambers());
        StringBuilder csv = new StringBuilder("shape,phase,ops,total_ms,p50_ms,p95_ms,p99_ms,max_ms,maxA,maxGroups,fastOps,fallback,verified,slowest\n");
        StringBuilder out = new StringBuilder();
        out.append("Shape benchmark: build (bottom-up, one block at a time), truncate (top 25% cap), repair, delete (one block at a time)\n");
        out.append("Geometry: air set + 6-neighbour barrier boundary; A/verdict computed by SealEngine.\n\n");
        long tAll = System.nanoTime();
        int idx = 0;
        for (Shape s : shapes) {
            if (s.name.startsWith("merge_")) continue;
            if (onlyNames != null && !java.util.Arrays.asList(onlyNames.split(",")).contains(s.name)) continue;
            long t0 = System.nanoTime();
            int g = s.barriers.size();
            out.append("=== ").append(s.name).append(" air=").append(s.air.size())
                    .append(" barrier=").append(g).append(" ===\n");
            runShape(s, doDelete, onlyMerge, csv, out);
            out.append(String.format(Locale.ROOT, "  [shape total %.1f s]%n%n", (System.nanoTime() - t0) / 1e9));
            idx++;
        }
        out.append("=== merge scenario ===\n");
        runMerge(csv, out);
        out.append(String.format(Locale.ROOT, "\nALL SHAPES total %.1f s%n", (System.nanoTime() - tAll) / 1e9));
        Files.writeString(Path.of(outPath), csv.toString(), StandardCharsets.UTF_8);
        Files.writeString(Path.of(outPath.replace(".csv", ".txt")), out.toString(), StandardCharsets.UTF_8);
        System.out.print(out);
        System.out.println("CSV: " + Path.of(outPath).toAbsolutePath());
    }
}
