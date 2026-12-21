package dev.starbeam.standalone;

import java.util.ArrayList;
import java.util.BitSet;
import java.util.Comparator;
import java.util.List;

/**
 * The 17 standard Starbeam benchmark geometries (box5..box32, shell64/128/200, hall_x/y/z,
 * sphere9, utube, net4, dumbbell), reproduced from
 * {@code starbeam-project/benchmark-suite/harness/src/main/java/bench/Geometry.java} in
 * <b>domain coordinates</b> so the standalone geometry run is directly comparable with the
 * benchmark-suite / coupled Paper runs.
 *
 * <p>Conventions: {@code interior} is the designed air set (including {@code plugs});
 * {@code skin} = in-domain 6-neighbours of interior that are not interior; baseline barrier set =
 * skin &cup; plugs. The region is the interior bbox expanded by 1 per axis; the domain is the
 * region padded by 2 passable cells per side and rounded up to 16 (so region origin is always
 * (2,2,2)). Generation is self-checked against the published barrier/interior counts.</p>
 */
public final class GeometryCatalog {
    public static final int PAD = 2;

    private GeometryCatalog() {
    }

    /** One geometry in domain coordinates; arrays are flat {@code [x,y,z,...]} triples. */
    public static final class GeometryDef {
        public final String name;
        public final String kind;
        public final int sx;
        public final int sy;
        public final int sz;
        public final int sourceX;
        public final int sourceY;
        public final int sourceZ;
        public final int topCenterX;
        public final int topCenterY;
        public final int topCenterZ;
        /** Baseline barrier cells (skin + plugs), ordered bottom-up (y, z, x) for stepwise builds. */
        public final int[][] barrierCells;
        /** Top-facing skin cells ordered by xz distance to source, then x, z, y. */
        public final int[][] topSkin;
        public final int interiorCount;
        public final int passableInteriorCount;
        public final int plugCount;
        public final int barrierCount;
        /** Expected number of sealed baseline groups (2 for dumbbell, otherwise 1). */
        public final int expectedGroups;
        /** Expected baseline A count (passable interior; dumbbell = 1784). */
        public final int expectedA;

        GeometryDef(String name, String kind, int sx, int sy, int sz, int sourceX, int sourceY, int sourceZ,
                    int topCenterX, int topCenterY, int topCenterZ, int[][] barrierCells, int[][] topSkin,
                    int interiorCount, int passableInteriorCount, int plugCount, int barrierCount,
                    int expectedGroups, int expectedA) {
            this.name = name;
            this.kind = kind;
            this.sx = sx;
            this.sy = sy;
            this.sz = sz;
            this.sourceX = sourceX;
            this.sourceY = sourceY;
            this.sourceZ = sourceZ;
            this.topCenterX = topCenterX;
            this.topCenterY = topCenterY;
            this.topCenterZ = topCenterZ;
            this.barrierCells = barrierCells;
            this.topSkin = topSkin;
            this.interiorCount = interiorCount;
            this.passableInteriorCount = passableInteriorCount;
            this.plugCount = plugCount;
            this.barrierCount = barrierCount;
            this.expectedGroups = expectedGroups;
            this.expectedA = expectedA;
        }
    }

    // design-coordinate packing: x[23:16] | z[15:8] | y[7:0] (all design coords are < 256)
    private static int dk(int x, int y, int z) {
        return (x << 16) | (z << 8) | y;
    }

    private static final class Builder {
        final String name;
        final String kind;
        final BitSet in = new BitSet(1 << 24);
        final BitSet plugs = new BitSet(1 << 24);
        int minX = Integer.MAX_VALUE, minY = Integer.MAX_VALUE, minZ = Integer.MAX_VALUE;
        int maxX = Integer.MIN_VALUE, maxY = Integer.MIN_VALUE, maxZ = Integer.MIN_VALUE;
        final int srcX, srcY, srcZ;

        Builder(String name, String kind, int srcX, int srcY, int srcZ) {
            this.name = name;
            this.kind = kind;
            this.srcX = srcX;
            this.srcY = srcY;
            this.srcZ = srcZ;
        }

        void add(int x, int y, int z) {
            in.set(dk(x, y, z));
            if (x < minX) minX = x;
            if (y < minY) minY = y;
            if (z < minZ) minZ = z;
            if (x > maxX) maxX = x;
            if (y > maxY) maxY = y;
            if (z > maxZ) maxZ = z;
        }

        void addBox(int x0, int x1, int y0, int y1, int z0, int z1) {
            for (int x = x0; x <= x1; x++) {
                for (int y = y0; y <= y1; y++) {
                    for (int z = z0; z <= z1; z++) {
                        add(x, y, z);
                    }
                }
            }
        }

        void plug(int x, int y, int z) {
            plugs.set(dk(x, y, z));
        }
    }

    private static List<GeometryDef> ALL;

    /** All 17 standard geometries in the benchmark-suite order (generated once, cached). */
    public static synchronized List<GeometryDef> all() {
        if (ALL == null) {
            ALL = buildAll();
        }
        return ALL;
    }

    private static List<GeometryDef> buildAll() {
        List<GeometryDef> out = new ArrayList<>();
        for (int n : new int[]{5, 8, 10, 12, 16, 18, 32}) {
            out.add(box(n));
        }
        out.add(shell(64));
        out.add(shell(128));
        out.add(shell(200));
        out.add(hall("hall_x", 63, 7, 7));
        out.add(hall("hall_y", 7, 63, 7));
        out.add(hall("hall_z", 7, 7, 63));
        out.add(sphere9());
        out.add(utube());
        out.add(net4());
        out.add(dumbbell());
        for (GeometryDef g : out) {
            checkCounts(g);
        }
        return out;
    }

    public static GeometryDef byName(String name) {
        for (GeometryDef g : all()) {
            if (g.name.equals(name)) {
                return g;
            }
        }
        throw new IllegalArgumentException("unknown geometry: " + name);
    }

    public static List<String> names() {
        List<String> out = new ArrayList<>();
        for (GeometryDef g : all()) {
            out.add(g.name);
        }
        return out;
    }

    private static GeometryDef box(int n) {
        Builder b = new Builder("box" + n, "box", (n + 1) / 2, (n + 1) / 2, (n + 1) / 2);
        b.addBox(1, n, 1, n, 1, n);
        return build(b, 1, n * n * n);
    }

    private static GeometryDef shell(int n) {
        Builder b = new Builder("shell" + n, "shell", (n - 1) / 2, (n - 1) / 2, (n - 1) / 2);
        b.addBox(1, n - 2, 1, n - 2, 1, n - 2);
        return build(b, 1, (n - 2) * (n - 2) * (n - 2));
    }

    private static GeometryDef hall(String name, int dx, int dy, int dz) {
        Builder b = new Builder(name, "hall", (dx + 1) / 2, (dy + 1) / 2, (dz + 1) / 2);
        b.addBox(1, dx, 1, dy, 1, dz);
        return build(b, 1, dx * dy * dz);
    }

    private static GeometryDef sphere9() {
        Builder b = new Builder("sphere9", "sphere", 10, 10, 10);
        for (int x = 0; x <= 20; x++) {
            for (int y = 0; y <= 20; y++) {
                for (int z = 0; z <= 20; z++) {
                    int ddx = x - 10, ddy = y - 10, ddz = z - 10;
                    if (ddx * ddx + ddy * ddy + ddz * ddz <= 81) {
                        b.add(x, y, z);
                    }
                }
            }
        }
        return build(b, 1, 0);
    }

    private static GeometryDef utube() {
        Builder b = new Builder("utube", "utube", 5, 17, 9);
        b.addBox(4, 6, 4, 30, 8, 10);   // vertical
        b.addBox(4, 30, 4, 6, 8, 10);   // bottom horizontal
        b.addBox(4, 30, 28, 30, 8, 10); // top horizontal
        return build(b, 1, 0);
    }

    private static GeometryDef net4() {
        Builder b = new Builder("net4", "net4", 8, 8, 8);
        for (int cx : new int[]{8, 32}) {
            for (int cz : new int[]{8, 32}) {
                b.addBox(cx - 4, cx + 4, 5, 11, cz - 4, cz + 4);
            }
        }
        b.addBox(13, 27, 7, 9, 7, 9);   // A-B
        b.addBox(31, 33, 7, 9, 13, 27); // B-D
        b.addBox(13, 27, 7, 9, 31, 33); // D-C
        b.addBox(7, 9, 7, 9, 13, 27);   // C-A
        return build(b, 1, 0);
    }

    private static GeometryDef dumbbell() {
        Builder b = new Builder("dumbbell", "dumbbell", 9, 8, 9);
        b.addBox(4, 14, 5, 11, 4, 14);  // room A
        b.addBox(26, 36, 5, 11, 4, 14); // room B
        b.addBox(15, 25, 7, 9, 7, 9);   // corridor
        for (int y = 7; y <= 9; y++) {
            for (int z = 7; z <= 9; z++) {
                b.plug(20, y, z);       // x=20 cross-section, 9 cells
            }
        }
        return build(b, 2, 1784);
    }

    private static GeometryDef build(Builder b, int expectedGroups, int knownA) {
        int dMinX = b.minX - 1, dMinY = b.minY - 1, dMinZ = b.minZ - 1;
        int rw = (b.maxX - b.minX + 1) + 2;
        int rh = (b.maxY - b.minY + 1) + 2;
        int rd = (b.maxZ - b.minZ + 1) + 2;
        int sx = roundUp16(rw + 2 * PAD);
        int sy = roundUp16(rh + 2 * PAD);
        int sz = roundUp16(rd + 2 * PAD);
        int ox = PAD - dMinX, oy = PAD - dMinY, oz = PAD - dMinZ;
        int n = sx * sy * sz;
        boolean[] interior = new boolean[n];
        boolean[] barrier = new boolean[n];
        int interiorCount = 0;
        for (int k = b.in.nextSetBit(0); k >= 0; k = b.in.nextSetBit(k + 1)) {
            int y = k & 0xFF;
            int z = (k >>> 8) & 0xFF;
            int x = k >>> 16;
            int i = idx(x + ox, y + oy, z + oz, sx, sz);
            interior[i] = true;
            interiorCount++;
        }
        int plugCount = 0;
        for (int k = b.plugs.nextSetBit(0); k >= 0; k = b.plugs.nextSetBit(k + 1)) {
            int y = k & 0xFF;
            int z = (k >>> 8) & 0xFF;
            int x = k >>> 16;
            int i = idx(x + ox, y + oy, z + oz, sx, sz);
            if (!interior[i]) {
                throw new IllegalStateException(b.name + ": plug outside interior");
            }
            barrier[i] = true;
            plugCount++;
        }
        // skin = in-domain 6-neighbours of interior that are not interior
        final int[] DX = {1, -1, 0, 0, 0, 0};
        final int[] DY = {0, 0, 1, -1, 0, 0};
        final int[] DZ = {0, 0, 0, 0, 1, -1};
        for (int i = 0; i < n; i++) {
            if (!interior[i]) {
                continue;
            }
            int x = i % sx;
            int rest = i / sx;
            int z = rest % sz;
            int y = rest / sz;
            for (int d = 0; d < 6; d++) {
                int nx = x + DX[d], ny = y + DY[d], nz = z + DZ[d];
                if (nx < 0 || ny < 0 || nz < 0 || nx >= sx || ny >= sy || nz >= sz) {
                    continue;
                }
                int ni = idx(nx, ny, nz, sx, sz);
                if (!interior[ni]) {
                    barrier[ni] = true;
                }
            }
        }
        List<int[]> cells = new ArrayList<>();
        List<int[]> top = new ArrayList<>();
        int barrierCount = 0;
        int sx0 = b.srcX + ox, sy0 = b.srcY + oy, sz0 = b.srcZ + oz;
        for (int i = 0; i < n; i++) {
            if (!barrier[i]) {
                continue;
            }
            int x = i % sx;
            int rest = i / sx;
            int z = rest % sz;
            int y = rest / sz;
            cells.add(new int[]{x, y, z});
            barrierCount++;
            // Top-facing *skin* cells only: plugs are barrier cells inside the interior and are not skin.
            if (y > 0 && !interior[i] && interior[idx(x, y - 1, z, sx, sz)]) {
                top.add(new int[]{x, y, z});
            }
        }
        cells.sort(Comparator.<int[]>comparingInt(p -> p[1]).thenComparingInt(p -> p[2]).thenComparingInt(p -> p[0]));
        top.sort(Comparator.<int[]>comparingInt(p -> {
                    int dx = p[0] - sx0, dz = p[2] - sz0;
                    return dx * dx + dz * dz;
                }).thenComparingInt(p -> p[0]).thenComparingInt(p -> p[2]).thenComparingInt(p -> p[1]));
        if (top.isEmpty()) {
            throw new IllegalStateException(b.name + ": no top-facing skin cell");
        }
        int[] tc = top.get(0);
        int passable = interiorCount - plugCount;
        int expectA = knownA != 0 ? knownA : passable;
        return new GeometryDef(b.name, b.kind, sx, sy, sz, sx0, sy0, sz0, tc[0], tc[1], tc[2],
                cells.toArray(new int[0][]), top.toArray(new int[0][]), interiorCount, passable, plugCount,
                barrierCount, expectedGroups, expectA);
    }

    private static int idx(int x, int y, int z, int sx, int sz) {
        return (y * sz + z) * sx + x;
    }

    private static int roundUp16(int v) {
        int r = ((v + 15) >> 4) << 4;
        if (r < 16) r = 16;
        if (r > 1024) {
            throw new IllegalStateException("domain axis exceeds 1024: " + v);
        }
        return r;
    }

    /** Self-checks generated counts against the published benchmark-suite geometry table. */
    private static void checkCounts(GeometryDef g) {
        int[] expected; // {sx,sy,sz,interior,barrier,topSkin}
        switch (g.name) {
            case "box5" -> expected = new int[]{16, 16, 16, 125, 150, 25};
            case "box8" -> expected = new int[]{16, 16, 16, 512, 384, 64};
            case "box10" -> expected = new int[]{16, 16, 16, 1000, 600, 100};
            case "box12" -> expected = new int[]{32, 32, 32, 1728, 864, 144};
            case "box16" -> expected = new int[]{32, 32, 32, 4096, 1536, 256};
            case "box18" -> expected = new int[]{32, 32, 32, 5832, 1944, 324};
            case "box32" -> expected = new int[]{48, 48, 48, 32768, 6144, 1024};
            case "shell64" -> expected = new int[]{80, 80, 80, 238328, 23064, 3844};
            case "shell128" -> expected = new int[]{144, 144, 144, 2000376, 95256, 15876};
            case "shell200" -> expected = new int[]{208, 208, 208, 7762392, 235224, 39204};
            case "hall_x" -> expected = new int[]{80, 16, 16, 3087, 1862, 441};
            case "hall_y" -> expected = new int[]{16, 80, 16, 3087, 1862, 49};
            case "hall_z" -> expected = new int[]{16, 16, 80, 3087, 1862, 441};
            case "sphere9" -> expected = new int[]{32, 32, 32, 3071, 918, 253};
            case "utube" -> expected = new int[]{48, 48, 16, 675, 912, 153};
            case "net4" -> expected = new int[]{48, 16, 48, 2808, 2208, 504};
            case "dumbbell" -> expected = new int[]{48, 16, 32, 1793, 1199, 275};
            default -> throw new IllegalStateException("no expected counts for " + g.name);
        }
        int[] actual = {g.sx, g.sy, g.sz, g.interiorCount, g.barrierCount, g.topSkin.length};
        for (int i = 0; i < expected.length; i++) {
            if (expected[i] != actual[i]) {
                throw new IllegalStateException("geometry catalogue drift for " + g.name + " field#" + i
                        + ": expected " + expected[i] + " got " + actual[i]);
            }
        }
    }
}
