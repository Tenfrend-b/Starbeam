package dev.starbeam.engine;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;

/** Prototype: official Geometry placement + independent oracle + timing on official shell200 (208^3). */
public final class Probe2 {

    // ---------------- geometry (copied definitions from benchmark-suite harness Geometry.java) ----------------
    static final int PAD = 2;
    static final int[] DX = {1, -1, 0, 0, 0, 0};
    static final int[] DY = {0, 0, 1, -1, 0, 0};
    static final int[] DZ = {0, 0, 0, 0, 1, -1};

    static long dk(int x, int y, int z) { return ((long) x << 42) | ((long) z << 21) | (long) y; }
    static int dkx(long k) { return (int) (k >>> 42); }
    static int dky(long k) { return (int) (k & 0x1FFFFFL); }
    static int dkz(long k) { return (int) ((k >>> 21) & 0x1FFFFFL); }

    static int roundUp16(int v) { int r = ((v + 15) >> 4) << 4; return Math.max(16, r); }

    static final class Geom {
        final String name, kind, definition, label;
        final int sx, sy, sz, n;
        final int regMinX, regMinY, regMinZ, regDimX, regDimY, regDimZ;
        final int ox, oy, oz;
        final boolean[] interior, plug, barrier0;
        final int[] aCells, barrierCells;
        final int aCount;
        final boolean hasWall;
        final int[] wallCells;      // engine idx
        final int wallDoor;         // engine idx
        final int breakCell;        // engine idx (face-centre skin barrier)
        final int breakDx, breakDy, breakDz; // inward direction
        final int[] shadowCells;    // engine idx of A cells lost when breakCell is removed
        final int interiorCell;     // engine idx for A-1/A+1
        Geom(String name, String kind, String definition, java.util.Set<Long> inSet, java.util.Set<Long> plugSet,
             int srcX, int srcY, int srcZ, List<int[]> wallDesign, int[] doorDesign,
             int[] breakDesign, int[] breakDir, int[] interiorDesign) {
            this.name = name; this.kind = kind; this.definition = definition;
            int minX = Integer.MAX_VALUE, minY = Integer.MAX_VALUE, minZ = Integer.MAX_VALUE;
            int maxX = Integer.MIN_VALUE, maxY = Integer.MIN_VALUE, maxZ = Integer.MIN_VALUE;
            for (long k : inSet) {
                int x = dkx(k), y = dky(k), z = dkz(k);
                minX = Math.min(minX, x); minY = Math.min(minY, y); minZ = Math.min(minZ, z);
                maxX = Math.max(maxX, x); maxY = Math.max(maxY, y); maxZ = Math.max(maxZ, z);
            }
            int dMinX = minX - 1, dMinY = minY - 1, dMinZ = minZ - 1;
            int rw = (maxX - minX + 1) + 2, rh = (maxY - minY + 1) + 2, rd = (maxZ - minZ + 1) + 2;
            this.regDimX = rw; this.regDimY = rh; this.regDimZ = rd;
            this.regMinX = PAD; this.regMinY = PAD; this.regMinZ = PAD;
            this.sx = roundUp16(rw + 2 * PAD); this.sy = roundUp16(rh + 2 * PAD); this.sz = roundUp16(rd + 2 * PAD);
            this.n = sx * sy * sz;
            this.ox = PAD - dMinX; this.oy = PAD - dMinY; this.oz = PAD - dMinZ;
            this.interior = new boolean[n]; this.plug = new boolean[n]; this.barrier0 = new boolean[n];
            for (long k : inSet) interior[idx(dkx(k) + ox, dky(k) + oy, dkz(k) + oz)] = true;
            for (long k : plugSet) plug[idx(dkx(k) + ox, dky(k) + oy, dkz(k) + oz)] = true;
            boolean[] skin = new boolean[n];
            for (int i = 0; i < n; i++) {
                if (!interior[i]) continue;
                int x = i % sx, z = (i / sx) % sz, y = (i / sx) / sz;
                for (int d = 0; d < 6; d++) {
                    int nx = x + DX[d], ny = y + DY[d], nz = z + DZ[d];
                    if ((nx | ny | nz) < 0 || nx >= sx || ny >= sy || nz >= sz) continue;
                    int ni = idx(nx, ny, nz);
                    if (!interior[ni]) skin[ni] = true;
                }
            }
            int ac = 0, bc = 0;
            for (int i = 0; i < n; i++) {
                if (skin[i]) barrier0[i] = true;
                if (plug[i]) barrier0[i] = true;
                if (interior[i] && !plug[i]) ac++;
                if (barrier0[i]) bc++;
            }
            this.aCount = ac;
            this.aCells = new int[ac]; this.barrierCells = new int[bc];
            int ai = 0, bi = 0;
            for (int i = 0; i < n; i++) {
                if (interior[i] && !plug[i]) aCells[ai++] = i;
                if (barrier0[i]) barrierCells[bi++] = i;
            }
            // wall (design coords -> engine idx)
            this.hasWall = wallDesign != null;
            if (hasWall) {
                this.wallCells = new int[wallDesign.size()];
                for (int j = 0; j < wallCells.length; j++) {
                    int[] c = wallDesign.get(j);
                    int ix = idx(c[0] + ox, c[1] + oy, c[2] + oz);
                    wallCells[j] = ix;
                    if (!interior[ix] || plug[ix]) throw new IllegalStateException(name + " wall cell not A: " + Arrays.toString(c));
                }
                this.wallDoor = idx(doorDesign[0] + ox, doorDesign[1] + oy, doorDesign[2] + oz);
            } else { this.wallCells = new int[0]; this.wallDoor = -1; }
            this.breakCell = idx(breakDesign[0] + ox, breakDesign[1] + oy, breakDesign[2] + oz);
            if (!barrier0[breakCell]) throw new IllegalStateException(name + " break cell not barrier at design " + Arrays.toString(breakDesign));
            this.breakDx = breakDir[0]; this.breakDy = breakDir[1]; this.breakDz = breakDir[2];
            // shadow = consecutive interior non-plug cells inward from the break cell
            List<Integer> sh = new ArrayList<>();
            int x = breakDesign[0] + breakDx, y = breakDesign[1] + breakDy, z = breakDesign[2] + breakDz;
            while (x >= minX && x <= maxX && y >= minY && y <= maxY && z >= minZ && z <= maxZ) {
                int ix = idx(x + ox, y + oy, z + oz);
                if (!interior[ix] || plug[ix]) break;
                sh.add(ix); x += breakDx; y += breakDy; z += breakDz;
            }
            this.shadowCells = sh.stream().mapToInt(Integer::intValue).toArray();
            this.interiorCell = idx(interiorDesign[0] + ox, interiorDesign[1] + oy, interiorDesign[2] + oz);
            if (!interior[interiorCell] || plug[interiorCell]) throw new IllegalStateException(name + " interior cell not A");
            this.label = name + "@" + sx + "x" + sy + "x" + sz;
        }
        int idx(int x, int y, int z) { return (y * sz + z) * sx + x; }
        int x(int i) { return i % sx; }
        int y(int i) { return (i / sx) / sz; }
        int z(int i) { return (i / sx) % sz; }
    }

    static List<Geom> buildGeoms() {
        List<Geom> out = new ArrayList<>();
        for (int n : new int[]{5, 8, 10, 12, 16, 18, 32}) out.add(box(n));
        out.add(shell(64)); out.add(shell(128)); out.add(shell(200));
        out.add(hall("hall_x", 63, 7, 7, 0)); out.add(hall("hall_y", 7, 63, 7, 1)); out.add(hall("hall_z", 7, 7, 63, 2));
        out.add(sphere9()); out.add(utube()); out.add(net4()); out.add(dumbbell());
        return out;
    }

    static Geom box(int n) {
        java.util.Set<Long> in = new java.util.HashSet<>();
        for (int x = 1; x <= n; x++) for (int y = 1; y <= n; y++) for (int z = 1; z <= n; z++) in.add(dk(x, y, z));
        int c = (n + 1) / 2;
        List<int[]> wall = new ArrayList<>();
        for (int y = 1; y <= n; y++) for (int z = 1; z <= n; z++) wall.add(new int[]{c, y, z});
        return new Geom("box" + n, "box", "interior 1.." + n + " cubed", in, java.util.Set.of(), c, c, c,
                wall, new int[]{c, c, c}, new int[]{0, c, c}, new int[]{1, 0, 0}, new int[]{c, c, c});
    }

    static Geom shell(int n) {
        java.util.Set<Long> in = new java.util.HashSet<>();
        for (int x = 1; x <= n - 2; x++) for (int y = 1; y <= n - 2; y++) for (int z = 1; z <= n - 2; z++) in.add(dk(x, y, z));
        int c = n / 2;
        List<int[]> wall = new ArrayList<>();
        for (int y = 1; y <= n - 2; y++) for (int z = 1; z <= n - 2; z++) wall.add(new int[]{c, y, z});
        return new Geom("shell" + n, "shell", "outer region " + n + " cubed, interior 1.." + (n - 2) + " cubed", in, java.util.Set.of(), c, c, c,
                wall, new int[]{c, c, c}, new int[]{0, c, c}, new int[]{1, 0, 0}, new int[]{c, c, c});
    }

    static Geom hall(String name, int dx, int dy, int dz, int axis) {
        java.util.Set<Long> in = new java.util.HashSet<>();
        for (int x = 1; x <= dx; x++) for (int y = 1; y <= dy; y++) for (int z = 1; z <= dz; z++) in.add(dk(x, y, z));
        int cx = (dx + 1) / 2, cy = (dy + 1) / 2, cz = (dz + 1) / 2;
        List<int[]> wall = new ArrayList<>();
        int[] door, brk, dir, inner;
        if (axis == 0) {
            for (int y = 1; y <= dy; y++) for (int z = 1; z <= dz; z++) wall.add(new int[]{cx, y, z});
            door = new int[]{cx, cy, cz}; brk = new int[]{0, cy, cz}; dir = new int[]{1, 0, 0}; inner = new int[]{cx, cy, cz};
        } else if (axis == 1) {
            for (int x = 1; x <= dx; x++) for (int z = 1; z <= dz; z++) wall.add(new int[]{x, cy, z});
            door = new int[]{cx, cy, cz}; brk = new int[]{cx, 0, cz}; dir = new int[]{0, 1, 0}; inner = new int[]{cx, cy, cz};
        } else {
            for (int x = 1; x <= dx; x++) for (int y = 1; y <= dy; y++) wall.add(new int[]{x, y, cz});
            door = new int[]{cx, cy, cz}; brk = new int[]{cx, cy, 0}; dir = new int[]{0, 0, 1}; inner = new int[]{cx, cy, cz};
        }
        return new Geom(name, "hall", "interior 1.." + dx + " x 1.." + dy + " x 1.." + dz, in, java.util.Set.of(), cx, cy, cz,
                wall, door, brk, dir, inner);
    }

    static Geom sphere9() {
        java.util.Set<Long> in = new java.util.HashSet<>();
        for (int x = 0; x <= 20; x++) for (int y = 0; y <= 20; y++) for (int z = 0; z <= 20; z++) {
            int a = x - 10, b = y - 10, c = z - 10;
            if (a * a + b * b + c * c <= 81) in.add(dk(x, y, z));
        }
        List<int[]> wall = new ArrayList<>();
        for (int y = 0; y <= 20; y++) for (int z = 0; z <= 20; z++) {
            int a = y - 10, b = z - 10;
            if (a * a + b * b <= 81) wall.add(new int[]{10, y, z});
        }
        return new Geom("sphere9", "sphere", "cells in 0..20 within radius 9 of (10,10,10)", in, java.util.Set.of(), 10, 10, 10,
                wall, new int[]{10, 10, 10}, new int[]{0, 10, 10}, new int[]{1, 0, 0}, new int[]{10, 10, 10});
    }

    static Geom utube() {
        java.util.Set<Long> in = new java.util.HashSet<>();
        for (int x = 4; x <= 6; x++) for (int y = 4; y <= 30; y++) for (int z = 8; z <= 10; z++) in.add(dk(x, y, z));
        for (int x = 4; x <= 30; x++) for (int y = 4; y <= 6; y++) for (int z = 8; z <= 10; z++) in.add(dk(x, y, z));
        for (int x = 4; x <= 30; x++) for (int y = 28; y <= 30; y++) for (int z = 8; z <= 10; z++) in.add(dk(x, y, z));
        List<int[]> wall = new ArrayList<>();
        for (int y = 4; y <= 6; y++) for (int z = 8; z <= 10; z++) wall.add(new int[]{17, y, z});
        return new Geom("utube", "utube", "sideways U, 3x3 section, three 27-long runs", in, java.util.Set.of(), 5, 17, 9,
                wall, new int[]{17, 5, 9}, new int[]{3, 17, 9}, new int[]{1, 0, 0}, new int[]{20, 5, 9});
    }

    static Geom net4() {
        java.util.Set<Long> in = new java.util.HashSet<>();
        for (int cx : new int[]{8, 32}) for (int cz : new int[]{8, 32})
            for (int x = cx - 4; x <= cx + 4; x++) for (int y = 5; y <= 11; y++) for (int z = cz - 4; z <= cz + 4; z++) in.add(dk(x, y, z));
        for (int x = 13; x <= 27; x++) for (int y = 7; y <= 9; y++) for (int z = 7; z <= 9; z++) in.add(dk(x, y, z));
        for (int z = 13; z <= 27; z++) for (int y = 7; y <= 9; y++) for (int x = 31; x <= 33; x++) in.add(dk(x, y, z));
        for (int x = 13; x <= 27; x++) for (int y = 7; y <= 9; y++) for (int z = 31; z <= 33; z++) in.add(dk(x, y, z));
        for (int z = 13; z <= 27; z++) for (int y = 7; y <= 9; y++) for (int x = 7; x <= 9; x++) in.add(dk(x, y, z));
        List<int[]> wall = new ArrayList<>();
        for (int y = 7; y <= 9; y++) for (int z = 7; z <= 9; z++) wall.add(new int[]{20, y, z});
        for (int x = 7; x <= 9; x++) for (int y = 7; y <= 9; y++) wall.add(new int[]{x, y, 20});
        return new Geom("net4", "net4", "four 9x7x9 rooms joined in a ring by 3x3 corridors", in, java.util.Set.of(), 8, 8, 8,
                wall, new int[]{20, 8, 8}, new int[]{3, 8, 8}, new int[]{1, 0, 0}, new int[]{20, 8, 8});
    }

    static Geom dumbbell() {
        java.util.Set<Long> in = new java.util.HashSet<>();
        for (int x = 4; x <= 14; x++) for (int y = 5; y <= 11; y++) for (int z = 4; z <= 14; z++) in.add(dk(x, y, z));
        for (int x = 26; x <= 36; x++) for (int y = 5; y <= 11; y++) for (int z = 4; z <= 14; z++) in.add(dk(x, y, z));
        for (int x = 15; x <= 25; x++) for (int y = 7; y <= 9; y++) for (int z = 7; z <= 9; z++) in.add(dk(x, y, z));
        java.util.Set<Long> plugs = new java.util.HashSet<>();
        for (int y = 7; y <= 9; y++) for (int z = 7; z <= 9; z++) plugs.add(dk(20, y, z));
        List<int[]> wall = new ArrayList<>();
        for (int y = 5; y <= 11; y++) for (int z = 4; z <= 14; z++) wall.add(new int[]{9, y, z});
        return new Geom("dumbbell", "dumbbell", "two 11x7x11 rooms + 3x3 corridor with 9-cell plug at x=20", in, plugs, 9, 8, 9,
                wall, new int[]{9, 8, 9}, new int[]{3, 8, 8}, new int[]{1, 0, 0}, new int[]{9, 8, 9});
    }

    // ---------------- independent oracle: A = passable & six-direction HIT; groups = 6-connected components ----------------
    static final class Oracle {
        final Geom g;
        final boolean[] barrier;
        final boolean[] a;
        final int[] queue;
        Oracle(Geom g, boolean baseline) {
            this.g = g; this.barrier = new boolean[g.n]; this.a = new boolean[g.n]; this.queue = new int[g.n];
            if (baseline) System.arraycopy(g.barrier0, 0, barrier, 0, g.n);
        }
        void resetToBaseline() { System.arraycopy(g.barrier0, 0, barrier, 0, g.n); }
        void resetAllPassable() { Arrays.fill(barrier, false); }
        void set(int idx, boolean b) { barrier[idx] = b; }
        int[] evalSizes() {
            final int sx = g.sx, sy = g.sy, sz = g.sz, n = g.n;
            boolean[] a = this.a;
            Arrays.fill(a, false);
            for (int i = 0; i < n; i++) a[i] = !barrier[i];
            // x lines
            int plane = sx * sz;
            for (int y = 0; y < sy; y++) for (int z = 0; z < sz; z++) {
                int base = y * plane + z * sx;
                boolean seen = false;
                for (int x = 0; x < sx; x++) { int i = base + x; if (barrier[i]) seen = true; else if (!seen) a[i] = false; }
                seen = false;
                for (int x = sx - 1; x >= 0; x--) { int i = base + x; if (barrier[i]) seen = true; else if (!seen) a[i] = false; }
            }
            // y lines
            for (int z = 0; z < sz; z++) for (int x = 0; x < sx; x++) {
                boolean seen = false;
                for (int y = 0; y < sy; y++) { int i = y * plane + z * sx + x; if (barrier[i]) seen = true; else if (!seen) a[i] = false; }
                seen = false;
                for (int y = sy - 1; y >= 0; y--) { int i = y * plane + z * sx + x; if (barrier[i]) seen = true; else if (!seen) a[i] = false; }
            }
            // z lines
            for (int y = 0; y < sy; y++) for (int x = 0; x < sx; x++) {
                int base = y * plane + x;
                boolean seen = false;
                for (int z = 0; z < sz; z++) { int i = base + z * sx; if (barrier[i]) seen = true; else if (!seen) a[i] = false; }
                seen = false;
                for (int z = sz - 1; z >= 0; z--) { int i = base + z * sx; if (barrier[i]) seen = true; else if (!seen) a[i] = false; }
            }
            int[] q = queue;
            int[] sizes = new int[16]; int sc = 0;
            for (int s = 0; s < n; s++) {
                if (!a[s]) continue;
                int head = 0, tail = 0; q[tail++] = s; a[s] = false;
                while (head < tail) {
                    int i = q[head++];
                    int x = i % sx, z = (i / sx) % sz, y = (i / sx) / sz;
                    if (x > 0) { int j = i - 1; if (a[j]) { a[j] = false; q[tail++] = j; } }
                    if (x < sx - 1) { int j = i + 1; if (a[j]) { a[j] = false; q[tail++] = j; } }
                    if (z > 0) { int j = i - sx; if (a[j]) { a[j] = false; q[tail++] = j; } }
                    if (z < sz - 1) { int j = i + sx; if (a[j]) { a[j] = false; q[tail++] = j; } }
                    if (y > 0) { int j = i - plane; if (a[j]) { a[j] = false; q[tail++] = j; } }
                    if (y < sy - 1) { int j = i + plane; if (a[j]) { a[j] = false; q[tail++] = j; } }
                }
                if (sc == sizes.length) sizes = Arrays.copyOf(sizes, sizes.length * 2);
                sizes[sc++] = tail;
            }
            return Arrays.copyOf(sizes, sc);
        }
        int aCount() { int c = 0; for (boolean b : a) if (b) c++; return c; }
    }

    static BinaryStarMap mapOf(Geom g, boolean baseline) {
        BinaryStarMap m = new BinaryStarMap(g.sx, g.sy, g.sz);
        m.resetAllPassable();
        if (baseline) for (int idx : g.barrierCells) m.setBarrier(g.x(idx), g.y(idx), g.z(idx), true);
        return m;
    }

    static int[] sorted(int[] a) { int[] c = a.clone(); Arrays.sort(c); return c; }

    public static void main(String[] args) {
        String what = args.length > 0 ? args[0] : "all";
        List<Geom> gs = buildGeoms();
        if (what.equals("all") || what.equals("check")) {
            for (Geom g : gs) {
                long t0 = System.nanoTime();
                BinaryStarMap m = mapOf(g, true);
                SealEngine e = new SealEngine(m);
                e.rebuildIndexFromMap();
                long t1 = System.nanoTime();
                Oracle o = new Oracle(g, true);
                long o0 = System.nanoTime();
                int[] sizes = sorted(o.evalSizes());
                long o1 = System.nanoTime();
                int[] got = e.groupIds().stream().mapToInt(e::sizeOf).sorted().toArray();
                boolean ok = Arrays.equals(sizes, got) && e.aCount() == g.aCount && Arrays.stream(sizes).sum() == g.aCount;
                System.out.printf("%-9s %-11s A=%d barrier=%d groups=%s build=%.2fms oracle=%.1fms match=%s%n",
                        g.name, g.label, g.aCount, g.barrierCells.length, Arrays.toString(sizes), (t1 - t0) / 1e6,
                        (o1 - o0) / 1e6, ok);
                if (!ok) System.out.println("   ENGINE sizes=" + Arrays.toString(got) + " A=" + e.aCount());
            }
        }
        if (what.equals("all") || what.equals("200")) {
            Geom g = null;
            for (Geom x : gs) if (x.name.equals("shell200")) g = x;
            for (int rep = 0; rep < 3; rep++) {
                long t0 = System.nanoTime();
                BinaryStarMap m = mapOf(g, true);
                SealEngine e = new SealEngine(m);
                e.rebuildIndexFromMap();
                long t1 = System.nanoTime();
                System.out.printf("shell200 baseline rep=%d build=%.1fms A=%d groups=%d%n", rep, (t1 - t0) / 1e6, e.aCount(), e.activeGroups());
                if (rep == 0) {
                    long v0 = System.nanoTime(); SealEngine.Verification v = e.verify(); long v1 = System.nanoTime();
                    long c0 = System.nanoTime(); long[] cur = e.currentPartition(); long c1 = System.nanoTime();
                    long o0 = System.nanoTime(); long[] orc = e.oraclePartition(); long o1 = System.nanoTime();
                    long oo0 = System.nanoTime(); Oracle or = new Oracle(g, true); int[] os = sorted(or.evalSizes()); long oo1 = System.nanoTime();
                    System.out.printf("  verify=%s/%.0fms current=%.0fms oracleMatch=%s/%.0fms oracle2=%.0fms sizesMatch=%s%n",
                            v.ok, (v1 - v0) / 1e6, (c1 - c0) / 1e6, Arrays.equals(cur, orc), (o1 - o0) / 1e6, (oo1 - oo0) / 1e6,
                            Arrays.equals(os, e.groupIds().stream().mapToInt(id -> e.sizeOf(id)).sorted().toArray()));
                    // per-block wall build ordered
                    Oracle or2 = new Oracle(g, true);
                    List<Integer> wall = new ArrayList<>();
                    for (int idx : g.wallCells) wall.add(idx);
                    long total = 0; long max = 0; int n = 0;
                    for (int rep2 = 0; rep2 < 2; rep2++) { // fresh baseline each
                        BinaryStarMap m2 = mapOf(g, true); SealEngine e2 = new SealEngine(m2); e2.rebuildIndexFromMap();
                        long tt = 0, mx = 0; long splits = 0, floods = 0;
                        for (int wi : wall) {
                            long a0 = System.nanoTime();
                            SealEngine.BatchResult br = e2.applyChanges(List.of(SealEngine.EngineChange.barrier(g.x(wi), g.y(wi), g.z(wi))));
                            long d = System.nanoTime() - a0;
                            tt += d; if (d > mx) mx = d; splits += br.splits; floods += br.floodRuns;
                        }
                        System.out.printf("  shell200 wall per-block rep=%d steps=%d total=%.1fms mean=%.3fms max=%.2fms A=%d groups=%d splits=%d floods=%d%n",
                                rep2, wall.size(), tt / 1e6, tt / 1e6 / wall.size(), mx / 1e6, e2.aCount(), e2.activeGroups(), splits, floods);
                        if (rep2 == 1) {
                            long vv0 = System.nanoTime(); SealEngine.Verification vv = e2.verify(); long vv1 = System.nanoTime();
                            System.out.printf("    split verify=%s/%.0fms groups=%s%n", vv.ok, (vv1 - vv0) / 1e6,
                                    Arrays.toString(e2.groupIds().stream().mapToInt(e2::sizeOf).sorted().toArray()));
                        }
                    }
                    // rows build
                    for (int rep2 = 0; rep2 < 2; rep2++) {
                        BinaryStarMap m2 = mapOf(g, true); SealEngine e2 = new SealEngine(m2); e2.rebuildIndexFromMap();
                        long tt = 0, mx = 0; int cnt = 0;
                        for (int yi = 0; yi < 198; yi++) {
                            List<SealEngine.EngineChange> row = new ArrayList<>();
                            for (int zi = 0; zi < 198; zi++) {
                                int idx = g.idx(102, 3 + yi, 3 + zi);
                                row.add(SealEngine.EngineChange.barrier(g.x(idx), g.y(idx), g.z(idx)));
                            }
                            long a0 = System.nanoTime();
                            SealEngine.BatchResult br = e2.applyChanges(row);
                            long d = System.nanoTime() - a0;
                            tt += d; if (d > mx) mx = d; cnt++;
                        }
                        System.out.printf("  shell200 wall rows rep=%d ops=%d total=%.1fms max=%.2fms A=%d groups=%d%n", rep2, cnt, tt / 1e6, mx / 1e6, e2.aCount(), e2.activeGroups());
                    }
                }
            }
        }
    }
}
