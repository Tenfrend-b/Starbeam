package dev.starbeam.engine;

import org.junit.jupiter.api.Test;

import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.List;
import java.util.Random;

import static org.junit.jupiter.api.Assertions.*;

/**
 * Internal stress differential after the developer feedback: boundary-biased and A-adjacent
 * toggles, duplicate/contradictory entries, and cavities spanning page/domain boundaries, on
 * cubic and non-cubic maps. Every batch is compared with a direct raw-map star-closure scan and
 * an independent air-BFS verdict, in addition to {@link SealEngine#verify()}.
 */
class SealEngineBoundaryDifferentialTest {
    private static long p(int x, int y, int z) {
        return BinaryStarMap.pack(x, y, z);
    }

    private static boolean bfsSealed(BinaryStarMap m, int sx, int sy, int sz) {
        if (m.isBarrier(sx, sy, sz)) {
            return true;
        }
        int nx = m.sizeX(), ny = m.sizeY(), nz = m.sizeZ();
        boolean[] seen = new boolean[nx * ny * nz];
        ArrayDeque<int[]> q = new ArrayDeque<>();
        q.add(new int[]{sx, sy, sz});
        int[] dx = {1, -1, 0, 0, 0, 0}, dy = {0, 0, 1, -1, 0, 0}, dz = {0, 0, 0, 0, 1, -1};
        while (!q.isEmpty()) {
            int[] v = q.removeFirst();
            int x = v[0], y = v[1], z = v[2];
            int id = (y * nz + z) * nx + x;
            if (seen[id]) {
                continue;
            }
            seen[id] = true;
            if (x == 0 || y == 0 || z == 0 || x == nx - 1 || y == ny - 1 || z == nz - 1) {
                return false;
            }
            for (int d = 0; d < 6; d++) {
                int ax = x + dx[d], ay = y + dy[d], az = z + dz[d];
                if (m.isPassable(ax, ay, az)) {
                    q.addLast(new int[]{ax, ay, az});
                }
            }
        }
        return true;
    }

    /** Direct independent star-closure scan using only map.isBarrier and the six rays. */
    private static int independentACount(BinaryStarMap m) {
        int nx = m.sizeX(), ny = m.sizeY(), nz = m.sizeZ();
        int[][] dirs = {{1, 0, 0}, {-1, 0, 0}, {0, 1, 0}, {0, -1, 0}, {0, 0, 1}, {0, 0, -1}};
        int count = 0;
        for (int y = 0; y < ny; y++) {
            for (int z = 0; z < nz; z++) {
                for (int x = 0; x < nx; x++) {
                    if (m.isBarrier(x, y, z)) {
                        continue;
                    }
                    boolean closed = true;
                    for (int[] d : dirs) {
                        int cx = x + d[0], cy = y + d[1], cz = z + d[2];
                        boolean hit = false;
                        while (cx >= 0 && cy >= 0 && cz >= 0 && cx < nx && cy < ny && cz < nz) {
                            if (m.isBarrier(cx, cy, cz)) {
                                hit = true;
                                break;
                            }
                            cx += d[0];
                            cy += d[1];
                            cz += d[2];
                        }
                        if (!hit) {
                            closed = false;
                            break;
                        }
                    }
                    if (closed) {
                        count++;
                    }
                }
            }
        }
        return count;
    }

    private static void checkAll(SealEngine e, BinaryStarMap m, String context) {
        assertEquals(independentACount(m), e.aCount(), context + ": A count");
        for (int g : e.groupIds()) {
            long first = e.firstCellOf(g);
            assertTrue(first >= 0, context + ": group " + g + " has no first cell");
            boolean bfs = bfsSealed(m, (int) (first & 1023L),
                    (int) ((first >>> 20) & 1023L), (int) ((first >>> 10) & 1023L));
            assertEquals(!bfs, e.isOpen(g), context + ": verdict of group " + g);
        }
        SealEngine.Verification v = e.verify();
        assertTrue(v.ok, context + ": verify failed: " + v);
        assertTrue(v.independentAuditOk, context + ": independent audit did not run ok");
    }

    @Test
    void boundaryInteriorAndDuplicateMixedEditsMatchIndependentOracle() {
        int[][] dims = {{16, 16, 16}, {32, 32, 32}, {16, 32, 48}};
        for (int di = 0; di < dims.length; di++) {
            int sx = dims[di][0], sy = dims[di][1], sz = dims[di][2];
            for (int seed = 0; seed < 2; seed++) {
                Random r = new Random(0xBEEF0000L + di * 100L + seed);
                BinaryStarMap m = new BinaryStarMap(sx, sy, sz);
                // Structured starting world: carved air blobs plus a boundary tunnel sometimes.
                for (int k = 0; k < 6; k++) {
                    int cx = r.nextInt(sx), cy = r.nextInt(sy), cz = r.nextInt(sz);
                    int rad = 1 + r.nextInt(Math.min(6, Math.min(sx, Math.min(sy, sz)) / 3));
                    for (int y = Math.max(0, cy - rad); y <= Math.min(sy - 1, cy + rad); y++) {
                        for (int z = Math.max(0, cz - rad); z <= Math.min(sz - 1, cz + rad); z++) {
                            for (int x = Math.max(0, cx - rad); x <= Math.min(sx - 1, cx + rad); x++) {
                                if (r.nextDouble() < 0.72) {
                                    m.setBarrier(x, y, z, false);
                                }
                            }
                        }
                    }
                }
                if ((seed & 1) == 0) {
                    int y = r.nextInt(sy), z = r.nextInt(sz);
                    for (int x = 0; x < sx; x++) {
                        if (r.nextDouble() < 0.7) {
                            m.setBarrier(x, y, z, false);
                        }
                    }
                }
                m.rebuildSummariesFromPages();
                SealEngine e = new SealEngine(m);
                e.rebuildIndexFromMap();
                checkAll(e, m, "dims=" + sx + "x" + sy + "x" + sz + " seed=" + seed + " baseline");

                int[] dx = {1, -1, 0, 0, 0, 0}, dy = {0, 0, 1, -1, 0, 0}, dz = {0, 0, 0, 0, 1, -1};
                for (int step = 0; step < 45; step++) {
                    int bn = 1 + r.nextInt(4);
                    List<SealEngine.EngineChange> batch = new ArrayList<>();
                    for (int j = 0; j < bn; j++) {
                        int mode = r.nextInt(5);
                        int x, y, z;
                        if (mode == 0 || mode == 1) {
                            // domain boundary face
                            x = 0; y = 0; z = 0;
                            int side = r.nextInt(6);
                            if (side == 0) x = 0;
                            else if (side == 1) x = sx - 1;
                            else if (side == 2) y = 0;
                            else if (side == 3) y = sy - 1;
                            else if (side == 4) z = 0;
                            else z = sz - 1;
                            if (side < 2) { y = r.nextInt(sy); z = r.nextInt(sz); }
                            else if (side < 4) { x = r.nextInt(sx); z = r.nextInt(sz); }
                            else { x = r.nextInt(sx); y = r.nextInt(sy); }
                        } else if (mode == 2) {
                            // an A cell itself
                            long found = -1;
                            for (int tries = 0; tries < 40; tries++) {
                                int tx = r.nextInt(sx), ty = r.nextInt(sy), tz = r.nextInt(sz);
                                if (e.isA(p(tx, ty, tz))) {
                                    found = p(tx, ty, tz);
                                    break;
                                }
                            }
                            if (found >= 0) {
                                x = BinaryStarMap.px(found); y = BinaryStarMap.py(found); z = BinaryStarMap.pz(found);
                            } else {
                                x = r.nextInt(sx); y = r.nextInt(sy); z = r.nextInt(sz);
                            }
                        } else if (mode == 3) {
                            // neighbour of an A cell (open boundary / cavity wall)
                            x = r.nextInt(sx); y = r.nextInt(sy); z = r.nextInt(sz);
                            for (int tries = 0; tries < 30; tries++) {
                                int d = r.nextInt(6);
                                int nx = x + dx[d], ny = y + dy[d], nz = z + dz[d];
                                if (nx >= 0 && ny >= 0 && nz >= 0 && nx < sx && ny < sy && nz < sz
                                        && e.isA(p(nx, ny, nz))) {
                                    x = nx; y = ny; z = nz;
                                    break;
                                }
                                x = r.nextInt(sx); y = r.nextInt(sy); z = r.nextInt(sz);
                            }
                        } else {
                            x = r.nextInt(sx); y = r.nextInt(sy); z = r.nextInt(sz);
                        }
                        boolean targetBarrier = r.nextBoolean();
                        batch.add(new SealEngine.EngineChange(x, y, z, targetBarrier));
                    }
                    // occasional duplicate / contradictory entry at the same coordinate
                    if (bn >= 2 && r.nextInt(3) == 0) {
                        SealEngine.EngineChange first = batch.get(0);
                        batch.add(new SealEngine.EngineChange(first.x, first.y, first.z, !first.barrier));
                        batch.add(first);
                    }
                    SealEngine.BatchResult res = e.applyChanges(batch);
                    assertFalse(res.fallbackUsed, "fallback at dims=" + sx + "x" + sy + "x" + sz
                            + " seed=" + seed + " step=" + step + " reason=" + res.fallbackReason);
                    checkAll(e, m, "dims=" + sx + "x" + sy + "x" + sz + " seed=" + seed + " step=" + step);
                }
            }
        }
    }
}
