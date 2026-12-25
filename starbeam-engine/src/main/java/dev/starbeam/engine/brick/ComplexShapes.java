package dev.starbeam.engine.brick;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;

/**
 * Procedural solid/hollow primitives for the stress suite.
 *
 * <p>Shapes are painted as voxel shells before an engine is built. A "hollow shape" is a
 * watertight solid shell around one cavity; none of these methods uses the engine under test.</p>
 */
public final class ComplexShapes {
    private static final double PHI = (1.0 + Math.sqrt(5.0)) / 2.0;
    private static final double SQRT3 = Math.sqrt(3.0);
    private static final double GOLDEN_NORM = Math.sqrt(1.0 + PHI * PHI);

    public enum PolyType {
        TETRAHEDRON,
        OCTAHEDRON,
        DODECAHEDRON,
        ICOSAHEDRON
    }

    public enum TorusAxis {
        Z,
        Y
    }

    private ComplexShapes() {
    }

    public static void solidBox(SolidBitmap bitmap, int x0, int y0, int z0,
                                int x1, int y1, int z1) {
        bitmap.fillBox(x0, y0, z0, x1, y1, z1);
    }

    /** Axis-aligned rectangular shell; bounds are half-open. */
    public static void hollowBox(SolidBitmap bitmap, int x0, int y0, int z0,
                                 int x1, int y1, int z1, int wall) {
        if (x1 - x0 <= 2 * wall || y1 - y0 <= 2 * wall || z1 - z0 <= 2 * wall) {
            throw new IllegalArgumentException("hollowBox has no positive cavity");
        }
        for (int z = z0; z < z1; z++) {
            for (int y = y0; y < y1; y++) {
                for (int x = x0; x < x1; x++) {
                    if (x < x0 + wall || x >= x1 - wall || y < y0 + wall || y >= y1 - wall
                            || z < z0 + wall || z >= z1 - wall) {
                        bitmap.set(x, y, z, true);
                    }
                }
            }
        }
    }

    /** Hollow ellipsoid; half-axes a,b,c describe the outside, wall is subtracted from each. */
    public static void hollowEllipsoid(SolidBitmap bitmap, double cx, double cy, double cz,
                                       double a, double b, double c, double wall) {
        if (a <= wall || b <= wall || c <= wall) {
            throw new IllegalArgumentException("Ellipsoid wall too thick");
        }
        double ia = a - wall;
        double ib = b - wall;
        double ic = c - wall;
        int x0 = (int) Math.floor(cx - a);
        int x1 = (int) Math.ceil(cx + a);
        int y0 = (int) Math.floor(cy - b);
        int y1 = (int) Math.ceil(cy + b);
        int z0 = (int) Math.floor(cz - c);
        int z1 = (int) Math.ceil(cz + c);
        for (int z = z0; z <= z1; z++) {
            double dz = z - cz;
            for (int y = y0; y <= y1; y++) {
                double dy = y - cy;
                for (int x = x0; x <= x1; x++) {
                    double dx = x - cx;
                    boolean outer = sq(dx / a) + sq(dy / b) + sq(dz / c) <= 1.0;
                    boolean inner = sq(dx / ia) + sq(dy / ib) + sq(dz / ic) <= 1.0;
                    if (outer && !inner) {
                        bitmap.set(x, y, z, true);
                    }
                }
            }
        }
    }

    public static void hollowSphere(SolidBitmap bitmap, double cx, double cy, double cz,
                                    double outerRadius, double wall) {
        hollowEllipsoid(bitmap, cx, cy, cz, outerRadius, outerRadius, outerRadius, wall);
    }

    public static void hollowTorus(SolidBitmap bitmap, double cx, double cy, double cz,
                                   double majorRadius, double tubeOuter, double wall,
                                   TorusAxis axis) {
        double tubeInner = tubeOuter - wall;
        if (tubeInner <= 0.0) {
            throw new IllegalArgumentException("Torus wall too thick");
        }
        double extentR = majorRadius + tubeOuter;
        int x0 = (int) Math.floor(cx - extentR);
        int x1 = (int) Math.ceil(cx + extentR);
        int y0 = (int) Math.floor(cy - extentR);
        int y1 = (int) Math.ceil(cy + extentR);
        int z0 = (int) Math.floor(cz - extentR);
        int z1 = (int) Math.ceil(cz + extentR);
        for (int z = z0; z <= z1; z++) {
            double dz = z - cz;
            for (int y = y0; y <= y1; y++) {
                double dy = y - cy;
                for (int x = x0; x <= x1; x++) {
                    double dx = x - cx;
                    double radial;
                    double lateral;
                    if (axis == TorusAxis.Z) {
                        radial = Math.sqrt(dx * dx + dy * dy);
                        lateral = dz;
                    } else {
                        radial = Math.sqrt(dx * dx + dz * dz);
                        lateral = dy;
                    }
                    double tubeDistance = Math.sqrt(sq(radial - majorRadius) + sq(lateral));
                    if (tubeDistance <= tubeOuter && tubeDistance > tubeInner) {
                        bitmap.set(x, y, z, true);
                    }
                }
            }
        }
    }

    /**
     * Hollow square ring: outer square cross-section half-size outerHalf, square centre hole
     * half-size holeHalf, and half slab thickness halfThickness.
     */
    public static void hollowSquareRing(SolidBitmap bitmap, double cx, double cy, double cz,
                                        double outerHalf, double holeHalf, double halfThickness,
                                        double wall) {
        if (outerHalf <= holeHalf || outerHalf - wall <= holeHalf + wall
                || halfThickness <= wall) {
            throw new IllegalArgumentException("Square ring wall too thick");
        }
        int extentXY = (int) Math.ceil(outerHalf);
        int extentZ = (int) Math.ceil(halfThickness);
        for (int dz = -extentZ; dz <= extentZ; dz++) {
            double z = cz + dz;
            for (int dy = -extentXY; dy <= extentXY; dy++) {
                double y = cy + dy;
                for (int dx = -extentXY; dx <= extentXY; dx++) {
                    double x = cx + dx;
                    boolean outer = squareRingInside(x - cx, y - cy, z - cz,
                            outerHalf, holeHalf, halfThickness);
                    boolean inner = squareRingInside(x - cx, y - cy, z - cz,
                            outerHalf - wall, holeHalf + wall, halfThickness - wall);
                    if (outer && !inner) {
                        bitmap.set((int) x, (int) y, (int) z, true);
                    }
                }
            }
        }
    }

    private static boolean squareRingInside(double x, double y, double z,
                                            double outer, double hole, double halfThickness) {
        double ax = Math.abs(x);
        double ay = Math.abs(y);
        double az = Math.abs(z);
        return az <= halfThickness && ax <= outer && ay <= outer
                && (ax > hole || ay > hole);
    }

    /** A solid or hollow regular convex polyhedron. R is the circumradius. */
    public static void convexPolyhedron(SolidBitmap bitmap, PolyType type,
                                       double cx, double cy, double cz, double R, double wall) {
        PolySpec spec = spec(type);
        int extent = (int) Math.ceil(R);
        for (int dz = -extent; dz <= extent; dz++) {
            for (int dy = -extent; dy <= extent; dy++) {
                for (int dx = -extent; dx <= extent; dx++) {
                    boolean outer = polyInside(spec, dx, dy, dz, R, 0.0);
                    boolean inner = wall > 0.0 && polyInside(spec, dx, dy, dz, R, wall);
                    if (outer && !inner) {
                        bitmap.set((int) Math.round(cx) + dx, (int) Math.round(cy) + dy,
                                (int) Math.round(cz) + dz, true);
                    }
                }
            }
        }
    }

    public static void solidPolyhedron(SolidBitmap bitmap, PolyType type,
                                       double cx, double cy, double cz, double R) {
        convexPolyhedron(bitmap, type, cx, cy, cz, R, 0.0);
    }

    public static void hollowPolyhedron(SolidBitmap bitmap, PolyType type,
                                        double cx, double cy, double cz, double R, double wall) {
        convexPolyhedron(bitmap, type, cx, cy, cz, R, wall);
    }

    /**
     * Alternative to the analytic outer/inner half-space shell. The cavity is the exact convex
     * regular polyhedron of circumradius cavityRadius; the solid is the Chebyshev voxel dilation
     * of that cavity by wall. This avoids the one-cell stair-step pockets that a sharp tetrahedron
     * vertex can otherwise leave in a voxel lattice.
     */
    public static void hollowPolyhedronByVoxelDilation(SolidBitmap bitmap, PolyType type,
                                                       double cx, double cy, double cz,
                                                       double cavityRadius, int wall) {
        if (wall <= 0) {
            throw new IllegalArgumentException("wall must be positive");
        }
        PolySpec spec = spec(type);
        int centerX = (int) Math.round(cx);
        int centerY = (int) Math.round(cy);
        int centerZ = (int) Math.round(cz);
        int extent = (int) Math.ceil(cavityRadius) + wall + 1;
        int sx = extent * 2 + 1;
        boolean[] cavity = new boolean[sx * sx * sx];
        for (int dz = -extent; dz <= extent; dz++) {
            for (int dy = -extent; dy <= extent; dy++) {
                for (int dx = -extent; dx <= extent; dx++) {
                    if (polyInside(spec, dx, dy, dz, cavityRadius, 0.0)) {
                        cavity[(dx + extent) + sx * ((dy + extent) + sx * (dz + extent))] = true;
                    }
                }
            }
        }
        // At a sharp tetrahedron vertex the sampled half-space can contain isolated one-cell
        // islands. Keep only the face-connected component containing the central cavity cell.
        int[] queue = new int[cavity.length];
        int centerIndex = extent + sx * (extent + sx * extent);
        if (!cavity[centerIndex]) {
            throw new IllegalStateException("Polyhedron cavity center should be inside");
        }
        cavity[centerIndex] = false;
        queue[0] = centerIndex;
        int head = 0;
        int tail = 1;
        while (head < tail) {
            int cur = queue[head++];
            int cx0 = cur % sx;
            int cy0 = (cur / sx) % sx;
            int cz0 = cur / (sx * sx);
            for (int dir = 0; dir < 6; dir++) {
                int qx = cx0 + (dir == 0 ? -1 : dir == 1 ? 1 : 0);
                int qy = cy0 + (dir == 2 ? -1 : dir == 3 ? 1 : 0);
                int qz = cz0 + (dir == 4 ? -1 : dir == 5 ? 1 : 0);
                if (qx < 0 || qy < 0 || qz < 0 || qx >= sx || qy >= sx || qz >= sx) {
                    continue;
                }
                int next = qx + sx * (qy + sx * qz);
                if (cavity[next]) {
                    cavity[next] = false;
                    queue[tail++] = next;
                }
            }
        }
        Arrays.fill(cavity, false);
        for (int i = 0; i < tail; i++) {
            cavity[queue[i]] = true;
        }
        for (int dz = -extent; dz <= extent; dz++) {
            for (int dy = -extent; dy <= extent; dy++) {
                for (int dx = -extent; dx <= extent; dx++) {
                    int idx = (dx + extent) + sx * ((dy + extent) + sx * (dz + extent));
                    if (cavity[idx]) {
                        continue;
                    }
                    boolean near = false;
                    for (int oz = -wall; oz <= wall && !near; oz++) {
                        for (int oy = -wall; oy <= wall && !near; oy++) {
                            for (int ox = -wall; ox <= wall; ox++) {
                                int qx = dx + ox + extent;
                                int qy = dy + oy + extent;
                                int qz = dz + oz + extent;
                                if (qx >= 0 && qx < sx && qy >= 0 && qy < sx && qz >= 0 && qz < sx
                                        && cavity[qx + sx * (qy + sx * qz)]) {
                                    near = true;
                                    break;
                                }
                            }
                        }
                    }
                    if (near) {
                        bitmap.set(centerX + dx, centerY + dy, centerZ + dz, true);
                    }
                }
            }
        }
    }

    /**
     * Paints a watertight shell by voxel-dilating a cavity made from a union of spheres.
     * The cavity cells are left air; every non-cavity cell within Chebyshev distance wall of a
     * cavity cell becomes solid.
     *
     * <p>Returns one cavity seed (the center of the largest supplied ball).</p>
     */
    public static int[] unionOfBallsShell(SolidBitmap bitmap, double[] cx, double[] cy,
                                          double[] cz, double[] radius, int wall) {
        if (cx.length == 0 || cx.length != cy.length || cx.length != cz.length
                || cx.length != radius.length) {
            throw new IllegalArgumentException("Ball arrays must be non-empty and parallel");
        }
        double minX = Double.POSITIVE_INFINITY;
        double minY = Double.POSITIVE_INFINITY;
        double minZ = Double.POSITIVE_INFINITY;
        double maxX = Double.NEGATIVE_INFINITY;
        double maxY = Double.NEGATIVE_INFINITY;
        double maxZ = Double.NEGATIVE_INFINITY;
        int best = 0;
        for (int i = 0; i < cx.length; i++) {
            minX = Math.min(minX, cx[i] - radius[i]);
            maxX = Math.max(maxX, cx[i] + radius[i]);
            minY = Math.min(minY, cy[i] - radius[i]);
            maxY = Math.max(maxY, cy[i] + radius[i]);
            minZ = Math.min(minZ, cz[i] - radius[i]);
            maxZ = Math.max(maxZ, cz[i] + radius[i]);
            if (radius[i] > radius[best]) {
                best = i;
            }
        }
        int bx0 = (int) Math.floor(minX);
        int by0 = (int) Math.floor(minY);
        int bz0 = (int) Math.floor(minZ);
        int bx1 = (int) Math.ceil(maxX);
        int by1 = (int) Math.ceil(maxY);
        int bz1 = (int) Math.ceil(maxZ);
        // Make a wall-thick border available around the cavity bounding box.
        int x0 = Math.max(0, bx0 - wall);
        int y0 = Math.max(0, by0 - wall);
        int z0 = Math.max(0, bz0 - wall);
        int x1 = Math.min(bitmap.side - 1, bx1 + wall);
        int y1 = Math.min(bitmap.side - 1, by1 + wall);
        int z1 = Math.min(bitmap.side - 1, bz1 + wall);
        int sx = x1 - x0 + 1;
        int sy = y1 - y0 + 1;
        int sz = z1 - z0 + 1;
        boolean[] cavity = new boolean[sx * sy * sz];
        for (int i = 0; i < cx.length; i++) {
            int lx0 = Math.max(x0, (int) Math.floor(cx[i] - radius[i]));
            int lx1 = Math.min(x1, (int) Math.ceil(cx[i] + radius[i]));
            int ly0 = Math.max(y0, (int) Math.floor(cy[i] - radius[i]));
            int ly1 = Math.min(y1, (int) Math.ceil(cy[i] + radius[i]));
            int lz0 = Math.max(z0, (int) Math.floor(cz[i] - radius[i]));
            int lz1 = Math.min(z1, (int) Math.ceil(cz[i] + radius[i]));
            double r2 = radius[i] * radius[i];
            for (int z = lz0; z <= lz1; z++) {
                double dz = z - cz[i];
                for (int y = ly0; y <= ly1; y++) {
                    double dy = y - cy[i];
                    for (int x = lx0; x <= lx1; x++) {
                        double dx = x - cx[i];
                        if (dx * dx + dy * dy + dz * dz <= r2) {
                            cavity[(x - x0) + sx * ((y - y0) + sy * (z - z0))] = true;
                        }
                    }
                }
            }
        }
        int px = sx + 1;
        int py = sy + 1;
        int pz = sz + 1;
        int[] prefix = new int[px * py * pz];
        int zStride = px * py;
        for (int z = 1; z <= sz; z++) {
            for (int y = 1; y <= sy; y++) {
                for (int x = 1; x <= sx; x++) {
                    int idx = x + px * y + zStride * z;
                    int inside = cavity[(x - 1) + sx * ((y - 1) + sy * (z - 1))] ? 1 : 0;
                    prefix[idx] = inside + prefix[idx - 1] + prefix[idx - px] + prefix[idx - zStride]
                            - prefix[idx - 1 - px] - prefix[idx - zStride - 1]
                            - prefix[idx - zStride - px]
                            + prefix[idx - zStride - px - 1];
                }
            }
        }
        for (int z = 0; z < sz; z++) {
            for (int y = 0; y < sy; y++) {
                for (int x = 0; x < sx; x++) {
                    if (cavity[x + sx * (y + sy * z)]) {
                        continue;
                    }
                    int ax = Math.max(0, x - wall);
                    int bx = Math.min(sx - 1, x + wall);
                    int ay = Math.max(0, y - wall);
                    int by = Math.min(sy - 1, y + wall);
                    int az = Math.max(0, z - wall);
                    int bz = Math.min(sz - 1, z + wall);
                    int count = boxCount(prefix, px, py, ax, bx, ay, by, az, bz);
                    if (count > 0) {
                        bitmap.set(x0 + x, y0 + y, z0 + z, true);
                    }
                }
            }
        }
        return new int[]{(int) Math.round(cx[best]), (int) Math.round(cy[best]),
                (int) Math.round(cz[best])};
    }

    private static int boxCount(int[] p, int px, int py,
                                int x0, int x1, int y0, int y1, int z0, int z1) {
        int x2 = x1 + 1, y2 = y1 + 1, z2 = z1 + 1;
        return p[x2 + px * (y2 + py * z2)] - p[x0 + px * (y2 + py * z2)]
                - p[x2 + px * (y0 + py * z2)] - p[x2 + px * (y2 + py * z0)]
                + p[x0 + px * (y0 + py * z2)] + p[x0 + px * (y2 + py * z0)]
                + p[x2 + px * (y0 + py * z0)] - p[x0 + px * (y0 + py * z0)];
    }

    /** Centers of a curved, tapered pod (chili-like) along a quadratic Bezier curve. */
    public static double[][] podCentersAndRadii(int samples, double length, double bend,
                                                double startRadius, double endRadius) {
        double[][] result = new double[samples][4];
        for (int i = 0; i < samples; i++) {
            double t = i / (double) (samples - 1);
            double x = -length * 0.5 + length * t;
            double y = bend * (4.0 * t * (1.0 - t));
            double r = startRadius + (endRadius - startRadius) * t;
            result[i] = new double[]{x, y, 0.0, r};
        }
        return result;
    }

    // ---------------------------------------------------------------------------------------------
    // Polyhedra: unit-circumradius vertices, unit face normals, and support constants h so that
    // a point p is inside iff dot(n_i,p) <= R*h_i. Erosion by wall subtracts wall from every h_i.
    // ---------------------------------------------------------------------------------------------

    private static final class PolySpec {
        final double[][] normals;
        final double[] supports;

        PolySpec(double[][] normals, double[] supports) {
            this.normals = normals;
            this.supports = supports;
        }
    }

    private static final PolySpec TETRA_SPEC = buildTetra();
    private static final PolySpec OCTA_SPEC = buildOcta();
    private static final PolySpec DODECA_SPEC = buildDodeca();
    private static final PolySpec ICOSA_SPEC = buildIcosa();

    private static PolySpec spec(PolyType type) {
        return switch (type) {
            case TETRAHEDRON -> TETRA_SPEC;
            case OCTAHEDRON -> OCTA_SPEC;
            case DODECAHEDRON -> DODECA_SPEC;
            case ICOSAHEDRON -> ICOSA_SPEC;
        };
    }

    private static boolean polyInside(PolySpec spec, double x, double y, double z,
                                      double circumradius, double erosion) {
        for (int i = 0; i < spec.normals.length; i++) {
            double[] n = spec.normals[i];
            double rhs = circumradius * spec.supports[i] - erosion;
            if (n[0] * x + n[1] * y + n[2] * z > rhs + 1e-9) {
                return false;
            }
        }
        return true;
    }

    private static PolySpec buildTetra() {
        double[][] vertices = {
                normalize(1, 1, 1), normalize(1, -1, -1),
                normalize(-1, 1, -1), normalize(-1, -1, 1)
        };
        double[][] normals = new double[4][];
        for (int i = 0; i < 4; i++) {
            normals[i] = negate(vertices[i]);
        }
        return new PolySpec(normals, supports(normals, vertices));
    }

    private static PolySpec buildOcta() {
        double[][] normals = new double[8][];
        int k = 0;
        for (int sx = -1; sx <= 1; sx += 2) {
            for (int sy = -1; sy <= 1; sy += 2) {
                for (int sz = -1; sz <= 1; sz += 2) {
                    normals[k++] = normalize(sx, sy, sz);
                }
            }
        }
        double[][] vertices = {
                {1, 0, 0}, {-1, 0, 0}, {0, 1, 0}, {0, -1, 0}, {0, 0, 1}, {0, 0, -1}
        };
        return new PolySpec(normals, supports(normals, vertices));
    }

    private static PolySpec buildDodeca() {
        double[][] vertices = dodecaVertices();
        double[][] normalsRaw = icosaVertices();
        double[][] normals = normalizeAll(normalsRaw);
        return new PolySpec(normals, supports(normals, vertices));
    }

    private static PolySpec buildIcosa() {
        double[][] vertices = icosaVertices();
        double[][] normalsRaw = dodecaVertices();
        double[][] normals = normalizeAll(normalsRaw);
        return new PolySpec(normals, supports(normals, vertices));
    }

    private static double[][] dodecaVertices() {
        List<double[]> out = new ArrayList<>();
        for (int sx = -1; sx <= 1; sx += 2) {
            for (int sy = -1; sy <= 1; sy += 2) {
                for (int sz = -1; sz <= 1; sz += 2) {
                    out.add(new double[]{sx, sy, sz});
                }
            }
        }
        for (int s1 = -1; s1 <= 1; s1 += 2) {
            for (int s2 = -1; s2 <= 1; s2 += 2) {
                out.add(new double[]{0, s1 / PHI, s2 * PHI});
                out.add(new double[]{s1 / PHI, s2 * PHI, 0});
                out.add(new double[]{s1 * PHI, 0, s2 / PHI});
            }
        }
        return normalizeAll(out.toArray(new double[0][]));
    }

    private static double[][] icosaVertices() {
        List<double[]> out = new ArrayList<>();
        for (int s1 = -1; s1 <= 1; s1 += 2) {
            for (int s2 = -1; s2 <= 1; s2 += 2) {
                // This orientation is the dual of the dodecahedron vertex list above:
                // all face normals then have the same support (inradius/circumradius).
                out.add(new double[]{0, s1 * PHI, s2});
                out.add(new double[]{s1 * PHI, s2, 0});
                out.add(new double[]{s1, 0, s2 * PHI});
            }
        }
        return normalizeAll(out.toArray(new double[0][]));
    }

    private static double[][] normalizeAll(double[][] values) {
        double[][] out = new double[values.length][];
        for (int i = 0; i < values.length; i++) {
            out[i] = normalize(values[i][0], values[i][1], values[i][2]);
        }
        return out;
    }

    private static double[] normalize(double x, double y, double z) {
        double len = Math.sqrt(x * x + y * y + z * z);
        return new double[]{x / len, y / len, z / len};
    }

    private static double[] negate(double[] v) {
        return new double[]{-v[0], -v[1], -v[2]};
    }

    private static double[] supports(double[][] normals, double[][] vertices) {
        double[] h = new double[normals.length];
        for (int i = 0; i < normals.length; i++) {
            double best = Double.NEGATIVE_INFINITY;
            for (double[] v : vertices) {
                best = Math.max(best, normals[i][0] * v[0]
                        + normals[i][1] * v[1] + normals[i][2] * v[2]);
            }
            h[i] = best;
        }
        return h;
    }

    private static double sq(double x) {
        return x * x;
    }
}
