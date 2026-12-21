package dev.starbeam.platform.audit;

import dev.starbeam.engine.BinaryStarMap;
import dev.starbeam.engine.SealEngine;
import dev.starbeam.platform.PlatformRegion;
import dev.starbeam.platform.api.PlatformWorld;

import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;

/**
 * Loader-neutral glass-house interior audit: the data/business half of Paper's
 * {@code RegionService.auditGlassEnclosure}. It compares two independent views of a region:
 *
 * <ol>
 *   <li>a flood fill from the boundary of an expanded glass bounding box through PASSABLE cells
 *       (using {@link PlatformWorld#isPassable}); cells not reached are "geometrically enclosed";</li>
 *   <li>the engine's star-closed A set per group.</li>
 * </ol>
 *
 * <p>Any enclosed PASSABLE cell that is not A is reported as ghost air; non-A air inside the glass
 * bounding box is listed as a gap candidate; A cells inside the box that are not flood-enclosed are
 * listed (line-of-sight star closure vs physical enclosure). The classification used for the flood
 * fill is the world default ({@link PlatformWorld#isPassable}); takeover-oracle overrides are an
 * engine-level concept and are not consulted here (same as Paper, which uses its configured policy).</p>
 *
 * <p>Glass detection uses {@link PlatformWorld#isGlass}; air detection uses
 * {@link PlatformWorld#blockType} ({@code air}, {@code minecraft:air}, etc.). All coordinates in the
 * result are <b>world coordinates</b>. The result is pure data plus human-readable {@link Result#lines};
 * rendering (particles etc.) is a platform hook ({@link VisualizationSink}).</p>
 */
public final class GlassHouseAudit {
    private GlassHouseAudit() {
    }

    /** Data + text of one audit; field names mirror Paper's {@code RegionService.GlassAudit}. */
    public static final class Result {
        public boolean foundGlass;
        public boolean fullyEnclosed;
        public int glassBlocks;
        public int[] glassMin = new int[]{0, 0, 0};
        public int[] glassMax = new int[]{0, 0, 0};
        public int enclosedPassable;
        public int enclosedAir;
        public int enclosedOther;
        public int enclosedA;
        public int enclosedGhostAir;
        public int enclosedGhostOther;
        public int bboxPassable;
        public int bboxA;
        public int bboxNonA;
        public int bboxNonAAir;
        public int bboxNonAOther;
        public int aInBbox;
        public int aNotEnclosed;
        public final List<int[]> ghostAir = new ArrayList<>();
        public final List<int[]> nonAAirInBbox = new ArrayList<>();
        public final List<int[]> aNotEnclosedSamples = new ArrayList<>();
        public final List<String> groupSummary = new ArrayList<>();
        public final List<String> lines = new ArrayList<>();
        /** World coordinates of the audit volume actually scanned (clamped to the region). */
        public int minX, minY, minZ, maxX, maxY, maxZ;
    }

    /**
     * Runs the audit around world point {@code (cx,cy,cz)} with the given radius (clamped 4..64 and
     * to the region box). Returns null when the region is not loaded/ready.
     */
    public static Result audit(PlatformRegion region, int cx, int cy, int cz, int radius) {
        if (region == null || !region.isLoaded()) {
            return null;
        }
        Result out = new Result();
        PlatformWorld world = region.world();
        int ox = region.spec().originX();
        int oy = region.spec().originY();
        int oz = region.spec().originZ();
        int sx = region.spec().sizeX();
        int sy = region.spec().sizeY();
        int sz = region.spec().sizeZ();
        int r = Math.max(4, Math.min(64, radius));
        int x0 = Math.max(ox, cx - r);
        int x1 = Math.min(ox + sx - 1, cx + r);
        int y0 = Math.max(oy, cy - r);
        int y1 = Math.min(oy + sy - 1, cy + r);
        int z0 = Math.max(oz, cz - r);
        int z1 = Math.min(oz + sz - 1, cz + r);
        out.minX = x0;
        out.minY = y0;
        out.minZ = z0;
        out.maxX = x1;
        out.maxY = y1;
        out.maxZ = z1;
        int dx = x1 - x0 + 1;
        int dy = y1 - y0 + 1;
        int dz = z1 - z0 + 1;
        boolean[] passable = new boolean[dx * dy * dz];
        boolean[] glass = new boolean[dx * dy * dz];
        boolean[] air = new boolean[dx * dy * dz];
        for (int y = y0; y <= y1; y++) {
            for (int z = z0; z <= z1; z++) {
                for (int x = x0; x <= x1; x++) {
                    int lx = x - ox;
                    int ly = y - oy;
                    int lz = z - oz;
                    int i = index(x - x0, y - y0, z - z0, dx, dy);
                    passable[i] = world.isPassable(lx, ly, lz);
                    glass[i] = world.isGlass(lx, ly, lz);
                    air[i] = passable[i] && isAir(world.blockType(lx, ly, lz));
                }
            }
        }
        int gMinX = Integer.MAX_VALUE, gMinY = Integer.MAX_VALUE, gMinZ = Integer.MAX_VALUE;
        int gMaxX = Integer.MIN_VALUE, gMaxY = Integer.MIN_VALUE, gMaxZ = Integer.MIN_VALUE;
        int glassCount = 0;
        for (int y = y0; y <= y1; y++) {
            for (int z = z0; z <= z1; z++) {
                for (int x = x0; x <= x1; x++) {
                    if (glass[index(x - x0, y - y0, z - z0, dx, dy)]) {
                        glassCount++;
                        gMinX = Math.min(gMinX, x);
                        gMinY = Math.min(gMinY, y);
                        gMinZ = Math.min(gMinZ, z);
                        gMaxX = Math.max(gMaxX, x);
                        gMaxY = Math.max(gMaxY, y);
                        gMaxZ = Math.max(gMaxZ, z);
                    }
                }
            }
        }
        out.glassBlocks = glassCount;
        if (glassCount == 0) {
            out.lines.add("glass audit: no glass blocks in [" + x0 + ".." + x1 + ", " + y0 + ".." + y1 + ", "
                    + z0 + ".." + z1 + "]");
            return out;
        }
        out.foundGlass = true;
        out.glassMin = new int[]{gMinX, gMinY, gMinZ};
        out.glassMax = new int[]{gMaxX, gMaxY, gMaxZ};
        int pad = 3;
        int bx0 = Math.max(x0, gMinX - pad);
        int bx1 = Math.min(x1, gMaxX + pad);
        int by0 = Math.max(y0, gMinY - pad);
        int by1 = Math.min(y1, gMaxY + pad);
        int bz0 = Math.max(z0, gMinZ - pad);
        int bz1 = Math.min(z1, gMaxZ + pad);
        int bx = bx1 - bx0 + 1;
        int by = by1 - by0 + 1;
        int bz = bz1 - bz0 + 1;
        boolean[] barrier = new boolean[bx * by * bz];
        for (int y = by0; y <= by1; y++) {
            for (int z = bz0; z <= bz1; z++) {
                for (int x = bx0; x <= bx1; x++) {
                    int si = index(x - x0, y - y0, z - z0, dx, dy);
                    barrier[bindex(x - bx0, y - by0, z - bz0, bx, by)] = !passable[si];
                }
            }
        }
        boolean[] outside = new boolean[bx * by * bz];
        int[] q = new int[bx * by * bz];
        int head = 0;
        int tail = 0;
        for (int y = by0; y <= by1; y++) {
            for (int z = bz0; z <= bz1; z++) {
                for (int x = bx0; x <= bx1; x++) {
                    if (x != bx0 && x != bx1 && y != by0 && y != by1 && z != bz0 && z != bz1) {
                        continue;
                    }
                    int bi = bindex(x - bx0, y - by0, z - bz0, bx, by);
                    if (!barrier[bi] && !outside[bi]) {
                        outside[bi] = true;
                        q[tail++] = bi;
                    }
                }
            }
        }
        final int[] dd = {1, -1, 0, 0, 0, 0, 0, 0, 1, -1, 0, 0, 0, 0, 1, -1};
        // 6-neighbour offsets encoded explicitly (dx,dy,dz per direction)
        final int[] ddx = {1, -1, 0, 0, 0, 0};
        final int[] ddy = {0, 0, 1, -1, 0, 0};
        final int[] ddz = {0, 0, 0, 0, 1, -1};
        while (head < tail) {
            int bi = q[head++];
            int lx = bi % bx;
            int t = bi / bx;
            int ly = t % by;
            int lz = t / by;
            for (int d = 0; d < 6; d++) {
                int nx = lx + ddx[d];
                int ny = ly + ddy[d];
                int nz = lz + ddz[d];
                if (nx < 0 || ny < 0 || nz < 0 || nx >= bx || ny >= by || nz >= bz) {
                    continue;
                }
                int ni = bindex(nx, ny, nz, bx, by);
                if (!barrier[ni] && !outside[ni]) {
                    outside[ni] = true;
                    q[tail++] = ni;
                }
            }
        }
        out.lines.add("glass audit: center=(" + cx + "," + cy + "," + cz + ") radius=" + r
                + " glassBlocks=" + glassCount + " glassBBox=[" + gMinX + ".." + gMaxX + ", " + gMinY + ".."
                + gMaxY + ", " + gMinZ + ".." + gMaxZ + "]");
        SealEngine engine = region.engine();
        HashSet<Long> aInBox = new HashSet<>();
        final int fMinX = gMinX, fMaxX = gMaxX, fMinY = gMinY, fMaxY = gMaxY, fMinZ = gMinZ, fMaxZ = gMaxZ;
        if (engine != null) {
            synchronized (engine) {
                for (int g : engine.groupIds()) {
                    final int[] cnt = new int[]{0};
                    engine.forEachMember(g, p -> {
                        int wx = BinaryStarMap.px(p) + ox;
                        int wy = BinaryStarMap.py(p) + oy;
                        int wz = BinaryStarMap.pz(p) + oz;
                        if (wx >= fMinX && wx <= fMaxX && wy >= fMinY && wy <= fMaxY
                                && wz >= fMinZ && wz <= fMaxZ) {
                            cnt[0]++;
                            aInBox.add(p);
                        }
                        return true;
                    });
                    if (cnt[0] > 0) {
                        out.groupSummary.add("g" + g + " " + (engine.isOpen(g) ? "OPEN" : "SEALED")
                                + " size=" + engine.sizeOf(g) + " A-in-glass-bbox=" + cnt[0]);
                    }
                }
            }
        }
        out.aInBbox = aInBox.size();
        for (int y = gMinY; y <= gMaxY; y++) {
            for (int z = gMinZ; z <= gMaxZ; z++) {
                for (int x = gMinX; x <= gMaxX; x++) {
                    int si = index(x - x0, y - y0, z - z0, dx, dy);
                    if (!passable[si]) {
                        continue;
                    }
                    out.bboxPassable++;
                    boolean isAir = air[si];
                    if (isAir) {
                        out.bboxNonAAir++;
                    } else {
                        out.bboxNonAOther++;
                    }
                    long local = BinaryStarMap.pack(x - ox, y - oy, z - oz);
                    boolean isA = engine != null && engine.isA(local);
                    if (isA) {
                        out.bboxA++;
                    } else {
                        out.bboxNonA++;
                        if (isAir && out.nonAAirInBbox.size() < 200) {
                            out.nonAAirInBbox.add(new int[]{x, y, z});
                        }
                    }
                    int bi = bindex(x - bx0, y - by0, z - bz0, bx, by);
                    if (!outside[bi]) {
                        out.enclosedPassable++;
                        if (isAir) {
                            out.enclosedAir++;
                        } else {
                            out.enclosedOther++;
                        }
                        if (isA) {
                            out.enclosedA++;
                        } else if (isAir) {
                            out.enclosedGhostAir++;
                            if (out.ghostAir.size() < 200) {
                                out.ghostAir.add(new int[]{x, y, z});
                            }
                        } else {
                            out.enclosedGhostOther++;
                        }
                    }
                }
            }
        }
        out.fullyEnclosed = out.enclosedPassable > 0;
        for (long p : aInBox) {
            int wx = BinaryStarMap.px(p) + ox;
            int wy = BinaryStarMap.py(p) + oy;
            int wz = BinaryStarMap.pz(p) + oz;
            int bi = bindex(wx - bx0, wy - by0, wz - bz0, bx, by);
            if (bi >= 0 && bi < outside.length && outside[bi]) {
                out.aNotEnclosed++;
                if (out.aNotEnclosedSamples.size() < 30) {
                    out.aNotEnclosedSamples.add(new int[]{wx, wy, wz});
                }
            }
        }
        out.lines.add("groups with A inside glass bbox: "
                + (out.groupSummary.isEmpty() ? "none" : String.join("; ", out.groupSummary)));
        out.lines.add("flood fill: physical interior (flood-enclosed passable)=" + out.enclosedPassable
                + " (AIR=" + out.enclosedAir + ", other passable=" + out.enclosedOther + ")"
                + " | enclosedA=" + out.enclosedA + " enclosedGhostAir=" + out.enclosedGhostAir
                + " enclosedGhostOther=" + out.enclosedGhostOther);
        out.lines.add("glass-bbox totals (include exterior void inside the rectangular bbox; informational): passable="
                + out.bboxPassable + " (AIR=" + out.bboxNonAAir + ", other=" + out.bboxNonAOther + ") A="
                + out.bboxA + " nonA=" + out.bboxNonA + " | A-in-glass-bbox=" + out.aInBbox
                + " ANotFloodEnclosed=" + out.aNotEnclosed
                + (out.fullyEnclosed ? "" : " | NOTE: no fully enclosed passable cells found: shell has an opening,"
                + " or the glass region is not a closed volume; groups may still be star-closed by line of sight"));
        if (!out.ghostAir.isEmpty()) {
            out.lines.add("GHOST enclosed AIR samples (not in A): " + sample(out.ghostAir, 12));
        }
        if (!out.aNotEnclosedSamples.isEmpty()) {
            out.lines.add("A cells not flood-enclosed samples: " + sample(out.aNotEnclosedSamples, 12));
        }
        return out;
    }

    private static int index(int lx, int ly, int lz, int dx, int dy) {
        return ((lz * dy) + ly) * dx + lx;
    }

    private static int bindex(int lx, int ly, int lz, int bx, int by) {
        return ((lz * by) + ly) * bx + lx;
    }

    /** True for air-like block identifiers ("AIR", "minecraft:air", "CAVE_AIR", ...). */
    public static boolean isAir(String blockType) {
        if (blockType == null) {
            return false;
        }
        String s = blockType.trim().toLowerCase(Locale.ROOT);
        int colon = s.indexOf(':');
        if (colon >= 0) {
            s = s.substring(colon + 1);
        }
        return s.equals("air") || s.equals("cave_air") || s.equals("void_air");
    }

    private static String sample(List<int[]> cells, int n) {
        StringBuilder sb = new StringBuilder();
        for (int i = 0; i < Math.min(n, cells.size()); i++) {
            int[] c = cells.get(i);
            if (i > 0) {
                sb.append(", ");
            }
            sb.append('(').append(c[0]).append(',').append(c[1]).append(',').append(c[2]).append(')');
        }
        if (cells.size() > n) {
            sb.append(", ...");
        }
        return sb.toString();
    }
}
