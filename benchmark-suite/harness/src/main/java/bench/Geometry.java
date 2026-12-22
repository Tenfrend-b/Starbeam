package bench;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashSet;
import java.util.List;
import java.util.Set;

/**
 * Immutable description of one benchmark geometry.
 *
 * <p>All coordinates stored in this class are <b>domain/global</b> coordinates:
 * the region's axis-aligned bounding box starts at (PAD,PAD,PAD) = (2,2,2) and the
 * Starbeam domain is the region padded by at least PAD=2 passable cells on every side,
 * rounded up to a multiple of 16 (BinaryStarMap page granularity).</p>
 *
 * <p>Conventions from DESIGN.md section 2:
 * <ul>
 *   <li>{@code interior}: passable cells of the shape, including plug positions.</li>
 *   <li>{@code plug}: cells that belong to interior but are BARRIER in the baseline.</li>
 *   <li>{@code skin}: cells outside interior that are 6-adjacent to an interior cell.</li>
 *   <li>{@code barrier0} = skin + plug.</li>
 *   <li>region bbox = interior bbox expanded by 1 in every axis (the skin touches every face).</li>
 * </ul>
 * The geometry definitions live in {@link #all()} and are documented in harness/README.md.
 */
public final class Geometry {
    public static final int PAD = 2;

    public final String name;
    public final String kind;
    public final String definition;

    /** Starbeam domain dimensions (multiples of 16, 16..1024). */
    public final int sx, sy, sz;
    /** Region dimensions and global region origin (always PAD,PAD,PAD). */
    public final int regDimX, regDimY, regDimZ;
    public final int regMinX = PAD, regMinY = PAD, regMinZ = PAD;

    public final boolean[] interior;
    public final boolean[] barrier0;
    public final boolean[] plug;
    public final boolean[] skin;

    public final int sourceX, sourceY, sourceZ;
    public final int topCenterX, topCenterY, topCenterZ;
    /** Domain indices of top-facing skin cells, ordered by xz distance to source then x,z,y. */
    public final int[] topSkin;

    public final int interiorCount;
    public final int passableInteriorCount;
    public final int plugCount;
    public final int skinCount;
    public final int barrierCount;

    /** Domain indices of passable interior cells, ordered by distance to source (then index). */
    public final int[] passableInteriorCells;
    /** Domain indices of baseline barrier cells, ordered by distance to source (then index). */
    public final int[] barrierCells;
    /** Flat x,y,z triples of plugs (baseline barrier cells that are inside interior). */
    public final int[] plugCoords;

    private Geometry(String name, String kind, String definition,
                     Set<Long> inSet, Set<Long> plugSet, int srcX, int srcY, int srcZ) {
        this.name = name;
        this.kind = kind;
        this.definition = definition;

        int minX = Integer.MAX_VALUE, minY = Integer.MAX_VALUE, minZ = Integer.MAX_VALUE;
        int maxX = Integer.MIN_VALUE, maxY = Integer.MIN_VALUE, maxZ = Integer.MIN_VALUE;
        for (long k : inSet) {
            int x = dx(k), y = dy(k), z = dz(k);
            if (x < minX) minX = x;
            if (y < minY) minY = y;
            if (z < minZ) minZ = z;
            if (x > maxX) maxX = x;
            if (y > maxY) maxY = y;
            if (z > maxZ) maxZ = z;
        }
        // region = interior bbox expanded by 1 on every side
        int dMinX = minX - 1, dMinY = minY - 1, dMinZ = minZ - 1;
        int rw = (maxX - minX + 1) + 2;
        int rh = (maxY - minY + 1) + 2;
        int rd = (maxZ - minZ + 1) + 2;
        this.regDimX = rw;
        this.regDimY = rh;
        this.regDimZ = rd;
        this.sx = roundUp16(rw + 2 * PAD);
        this.sy = roundUp16(rh + 2 * PAD);
        this.sz = roundUp16(rd + 2 * PAD);
        int ox = PAD - dMinX, oy = PAD - dMinY, oz = PAD - dMinZ;

        int n = sx * sy * sz;
        this.interior = new boolean[n];
        this.plug = new boolean[n];
        this.barrier0 = new boolean[n];
        this.skin = new boolean[n];

        for (long k : inSet) {
            int x = dx(k) + ox, y = dy(k) + oy, z = dz(k) + oz;
            interior[idx(x, y, z)] = true;
        }
        int plugCnt = 0;
        List<Integer> plugIdx = new ArrayList<>();
        for (long k : plugSet) {
            int x = dx(k) + ox, y = dy(k) + oy, z = dz(k) + oz;
            int i = idx(x, y, z);
            if (!interior[i]) {
                throw new IllegalStateException(name + ": plug outside interior");
            }
            plug[i] = true;
            plugIdx.add(i);
            plugCnt++;
        }
        this.plugCoords = new int[plugCnt * 3];
        for (int j = 0; j < plugCnt; j++) {
            int i = plugIdx.get(j);
            plugCoords[j * 3] = px(i);
            plugCoords[j * 3 + 1] = py(i);
            plugCoords[j * 3 + 2] = pz(i);
        }

        // skin = in-domain 6-neighbours of interior that are not interior
        for (int i = 0; i < n; i++) {
            if (!interior[i]) continue;
            int x = px(i), y = py(i), z = pz(i);
            for (int d = 0; d < 6; d++) {
                int nx = x + DX[d], ny = y + DY[d], nz = z + DZ[d];
                if (!inDomain(nx, ny, nz)) continue;
                int ni = idx(nx, ny, nz);
                if (!interior[ni]) skin[ni] = true;
            }
        }
        int sc = 0;
        for (int i = 0; i < n; i++) {
            if (skin[i]) {
                sc++;
                barrier0[i] = true;
            }
            if (plug[i]) barrier0[i] = true;
        }
        this.skinCount = sc;
        this.interiorCount = inSet.size();
        this.plugCount = plugCnt;
        this.passableInteriorCount = interiorCount - plugCnt;
        this.barrierCount = sc + plugCnt;

        // source / plug checks
        int si = idx(srcX + ox, srcY + oy, srcZ + oz);
        if (!interior[si] || plug[si]) {
            throw new IllegalStateException(name + ": source is not a passable interior cell");
        }
        this.sourceX = srcX + ox;
        this.sourceY = srcY + oy;
        this.sourceZ = srcZ + oz;

        // top-facing skin cells ordered by xz distance to source, then x,z,y
        long[] keys = new long[sc];
        int kk = 0;
        for (int i = 0; i < n; i++) {
            if (!skin[i]) continue;
            int x = px(i), y = py(i), z = pz(i);
            if (y == 0 || !interior[idx(x, y - 1, z)]) continue;
            long dxs = x - sourceX, dzs = z - sourceZ;
            long dist2 = dxs * dxs + dzs * dzs;
            keys[kk++] = (dist2 << 30) | ((long) x << 20) | ((long) z << 10) | y;
        }
        keys = Arrays.copyOf(keys, kk);
        Arrays.sort(keys);
        this.topSkin = new int[kk];
        for (int j = 0; j < kk; j++) {
            long key = keys[j];
            int y = (int) (key & 1023L);
            int z = (int) ((key >>> 10) & 1023L);
            int x = (int) ((key >>> 20) & 1023L);
            topSkin[j] = idx(x, y, z);
        }
        if (kk == 0) {
            throw new IllegalStateException(name + ": no top-facing skin cell");
        }
        int tc = topSkin[0];
        this.topCenterX = px(tc);
        this.topCenterY = py(tc);
        this.topCenterZ = pz(tc);
        if (!skin[tc] || py(tc) == 0 || !interior[idx(px(tc), py(tc) - 1, pz(tc))]) {
            throw new IllegalStateException(name + ": bad top center");
        }

        // ordered lists for same-class edits
        this.passableInteriorCells = orderedCells(n, i -> interior[i] && !plug[i]);
        this.barrierCells = orderedCells(n, i -> barrier0[i]);
    }

    private int[] orderedCells(int n, java.util.function.IntPredicate pred) {
        long[] keys = new long[256];
        int k = 0;
        for (int i = 0; i < n; i++) {
            if (!pred.test(i)) continue;
            if (k == keys.length) keys = Arrays.copyOf(keys, keys.length * 2);
            long dxs = px(i) - sourceX, dys = py(i) - sourceY, dzs = pz(i) - sourceZ;
            long dist2 = dxs * dxs + dys * dys + dzs * dzs;
            keys[k++] = (dist2 << 32) | (long) i;
        }
        keys = Arrays.copyOf(keys, k);
        Arrays.sort(keys);
        int[] out = new int[k];
        for (int j = 0; j < k; j++) out[j] = (int) (keys[j] & 0xFFFFFFFFL);
        return out;
    }

    public int idx(int x, int y, int z) {
        return (y * sz + z) * sx + x;
    }

    public int px(int i) {
        return i % sx;
    }

    public int py(int i) {
        return (i / sx) / sz;
    }

    public int pz(int i) {
        return (i / sx) % sz;
    }

    public boolean inDomain(int x, int y, int z) {
        return (x | y | z) >= 0 && x < sx && y < sy && z < sz;
    }

    /** Inside the baseline region bbox (interior + skin), i.e. not in the PAD ring. */
    public boolean inRegion(int x, int y, int z) {
        return x >= regMinX && x < regMinX + regDimX
                && y >= regMinY && y < regMinY + regDimY
                && z >= regMinZ && z < regMinZ + regDimZ;
    }

    public long enginePack(int x, int y, int z) {
        return dev.starbeam.engine.BinaryStarMap.pack(x, y, z);
    }

    public int sourceIdx() {
        return idx(sourceX, sourceY, sourceZ);
    }

    public int topCenterIdx() {
        return idx(topCenterX, topCenterY, topCenterZ);
    }

    public String xyz(int i) {
        return px(i) + "," + py(i) + "," + pz(i);
    }

    private static int roundUp16(int v) {
        int r = ((v + 15) >> 4) << 4;
        if (r < 16) r = 16;
        if (r > 1024) throw new IllegalStateException("domain axis exceeds 1024: " + v);
        return r;
    }

    // design-coordinate packing (non-negative, <= 2^21-1 per axis)
    private static long dk(int x, int y, int z) {
        return ((long) x << 42) | ((long) z << 21) | (long) y;
    }

    private static int dx(long k) {
        return (int) (k >>> 42);
    }

    private static int dy(long k) {
        return (int) (k & 0x1FFFFFL);
    }

    private static int dz(long k) {
        return (int) ((k >>> 21) & 0x1FFFFFL);
    }

    private static final int[] DX = {1, -1, 0, 0, 0, 0};
    private static final int[] DY = {0, 0, 1, -1, 0, 0};
    private static final int[] DZ = {0, 0, 0, 0, 1, -1};

    // ------------------------------------------------------------------
    // geometry catalogue
    // ------------------------------------------------------------------

    public static List<Geometry> all() {
        List<Geometry> out = new ArrayList<>();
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
        return out;
    }

    public static Geometry byName(String name) {
        for (Geometry g : all()) {
            if (g.name.equals(name)) return g;
        }
        throw new IllegalArgumentException("unknown geometry: " + name);
    }

    /** boxN: interior 1..N in each design axis; region 0..N+1. */
    private static Geometry box(int n) {
        Set<Long> in = new HashSet<>();
        for (int x = 1; x <= n; x++)
            for (int y = 1; y <= n; y++)
                for (int z = 1; z <= n; z++) in.add(dk(x, y, z));
        int c = (n + 1) / 2;
        return new Geometry("box" + n, "box", "interior 1.." + n + " cubed (design coords); region 0.." + (n + 1),
                in, Set.of(), c, c, c);
    }

    /** shellN: outer region N^3, interior 1..N-2 cubed; region 0..N-1. */
    private static Geometry shell(int n) {
        Set<Long> in = new HashSet<>();
        for (int x = 1; x <= n - 2; x++)
            for (int y = 1; y <= n - 2; y++)
                for (int z = 1; z <= n - 2; z++) in.add(dk(x, y, z));
        int c = (n - 1) / 2;
        return new Geometry("shell" + n, "shell",
                "outer region " + n + " cubed, interior 1.." + (n - 2) + " cubed (skin thickness 1); region 0.." + (n - 1),
                in, Set.of(), c, c, c);
    }

    /** hall_A: interior 1..dx x 1..dy x 1..dz; region 0..d+1. */
    private static Geometry hall(String name, int dx, int dy, int dz) {
        Set<Long> in = new HashSet<>();
        for (int x = 1; x <= dx; x++)
            for (int y = 1; y <= dy; y++)
                for (int z = 1; z <= dz; z++) in.add(dk(x, y, z));
        int cx = (dx + 1) / 2, cy = (dy + 1) / 2, cz = (dz + 1) / 2;
        return new Geometry(name, "hall", "interior 1.." + dx + " x 1.." + dy + " x 1.." + dz + " design coords",
                in, Set.of(), cx, cy, cz);
    }

    /** sphere9: cells in 0..20 whose centre is within radius 9 of design (10.5,10.5,10.5). */
    private static Geometry sphere9() {
        Set<Long> in = new HashSet<>();
        for (int x = 0; x <= 20; x++)
            for (int y = 0; y <= 20; y++)
                for (int z = 0; z <= 20; z++) {
                    int ddx = x - 10, ddy = y - 10, ddz = z - 10;
                    if (ddx * ddx + ddy * ddy + ddz * ddz <= 81) in.add(dk(x, y, z));
                }
        return new Geometry("sphere9", "sphere",
                "cells (x,y,z) in 0..20 with (x-10)^2+(y-10)^2+(z-10)^2 <= 81; sphere centre at design (10.5,10.5,10.5) (cell-centre test); radius 9",
                in, Set.of(), 10, 10, 10);
    }

    /**
     * utube: sideways U (open to +x) of 3x3 cross-section, three 27-long runs:
     * vertical at x=4..6, y=4..30, z=8..10; bottom horizontal x=4..30, y=4..6, z=8..10;
     * top horizontal x=4..30, y=28..30, z=8..10.
     */
    private static Geometry utube() {
        Set<Long> in = new HashSet<>();
        for (int x = 4; x <= 6; x++)
            for (int y = 4; y <= 30; y++)
                for (int z = 8; z <= 10; z++) in.add(dk(x, y, z));
        for (int x = 4; x <= 30; x++)
            for (int y = 4; y <= 6; y++)
                for (int z = 8; z <= 10; z++) in.add(dk(x, y, z));
        for (int x = 4; x <= 30; x++)
            for (int y = 28; y <= 30; y++)
                for (int z = 8; z <= 10; z++) in.add(dk(x, y, z));
        return new Geometry("utube", "utube",
                "sideways U (open +x), 3x3 section, three 27-long runs: vertical x=4..6,y=4..30,z=8..10; bottom horizontal x=4..30,y=4..6,z=8..10; top horizontal x=4..30,y=28..30,z=8..10 (design coords); source in the vertical tube",
                in, Set.of(), 5, 17, 9);
    }

    /**
     * net4: four 9x7x9 rooms centred at (8,8,8),(32,8,8),(8,8,32),(32,8,32), joined by
     * 3x3 corridors into a ring:
     *   A-B: x=13..27, y=7..9, z=7..9
     *   B-D: x=31..33, y=7..9, z=13..27
     *   D-C: x=13..27, y=7..9, z=31..33
     *   C-A: x=7..9,   y=7..9, z=13..27
     * rooms: x in {4..12,28..36}, y=5..11, z in {4..12,28..36}.
     */
    private static Geometry net4() {
        Set<Long> in = new HashSet<>();
        for (int cx : new int[]{8, 32}) {
            for (int cz : new int[]{8, 32}) {
                for (int x = cx - 4; x <= cx + 4; x++)
                    for (int y = 5; y <= 11; y++)
                        for (int z = cz - 4; z <= cz + 4; z++) in.add(dk(x, y, z));
            }
        }
        for (int x = 13; x <= 27; x++)
            for (int y = 7; y <= 9; y++)
                for (int z = 7; z <= 9; z++) in.add(dk(x, y, z));
        for (int z = 13; z <= 27; z++)
            for (int y = 7; y <= 9; y++)
                for (int x = 31; x <= 33; x++) in.add(dk(x, y, z));
        for (int x = 13; x <= 27; x++)
            for (int y = 7; y <= 9; y++)
                for (int z = 31; z <= 33; z++) in.add(dk(x, y, z));
        for (int z = 13; z <= 27; z++)
            for (int y = 7; y <= 9; y++)
                for (int x = 7; x <= 9; x++) in.add(dk(x, y, z));
        return new Geometry("net4", "net4",
                "four 9x7x9 rooms (x,z in {4..12,28..36}, y=5..11) joined in a ring by 3x3 corridors (y=7..9): A-B x=13..27,z=7..9; B-D x=31..33,z=13..27; D-C x=13..27,z=31..33; C-A x=7..9,z=13..27 (design coords); source = room A centre",
                in, Set.of(), 8, 8, 8);
    }

    /**
     * dumbbell: room A x=4..14,y=5..11,z=4..14; room B x=26..36,y=5..11,z=4..14;
     * corridor x=15..25,y=7..9,z=7..9; plug cross-section at x=20, y=7..9, z=7..9 (9 cells).
     */
    private static Geometry dumbbell() {
        Set<Long> in = new HashSet<>();
        for (int x = 4; x <= 14; x++)
            for (int y = 5; y <= 11; y++)
                for (int z = 4; z <= 14; z++) in.add(dk(x, y, z));
        for (int x = 26; x <= 36; x++)
            for (int y = 5; y <= 11; y++)
                for (int z = 4; z <= 14; z++) in.add(dk(x, y, z));
        for (int x = 15; x <= 25; x++)
            for (int y = 7; y <= 9; y++)
                for (int z = 7; z <= 9; z++) in.add(dk(x, y, z));
        Set<Long> plugs = new HashSet<>();
        for (int y = 7; y <= 9; y++)
            for (int z = 7; z <= 9; z++) plugs.add(dk(20, y, z));
        return new Geometry("dumbbell", "dumbbell",
                "two 11x7x11 rooms (A x=4..14, B x=26..36, y=5..11, z=4..14) joined by a 3x3 corridor x=15..25,y=7..9,z=7..9; the x=20, y=7..9, z=7..9 cross-section (9 cells) is the plug; source = room A centre",
                in, plugs, 9, 8, 9);
    }
}
