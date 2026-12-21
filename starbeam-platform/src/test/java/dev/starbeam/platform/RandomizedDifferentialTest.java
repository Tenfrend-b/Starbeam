package dev.starbeam.platform;

import dev.starbeam.engine.SealEngine;
import dev.starbeam.platform.PlatformHarness.FakeWorld;
import dev.starbeam.platform.api.PlatformGroupInfo;
import dev.starbeam.platform.api.PlatformQueryResult;
import dev.starbeam.platform.api.PlatformVerdict;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Random;
import java.util.Set;
import java.util.TreeSet;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Differential test: after arbitrary coalesced edit rounds, every host query/groups answer must match
 * an independent brute-force reference computed from the live fake world (star-closed A cells,
 * 6-connected components, open iff a component boundary touches a passable non-A cell or exits the
 * domain — the same definition as the engine, re-implemented here from scratch). The engine is also
 * checked with its own {@code verify()} and pure-BFS {@code oraclePartition()} oracle.
 */
class RandomizedDifferentialTest {
    private static final int SIZE = 32;

    @Test
    void randomEditsAroundSealedBoxMatchBruteForceReference() {
        Random rnd = new Random(0x5EA1EDL);
        FakeWorld w = PlatformHarness.sealedBoxWorld();
        PlatformHost h = PlatformHarness.startedHost(w);
        try {
            Coverage coverage = new Coverage();
            assertReference(w, h, coverage);
            for (int round = 0; round < 8; round++) {
                applyRandomEdits(rnd, w, h, round, true);
                assertTrue(h.flushNow(15000), h.stats());
                assertTrue(h.isQuiescent(), h.stats());
                assertReference(w, h, coverage);
            }
            assertTrue(coverage.sealed > 0, "expected at least one fresh SEALED answer during the run");
            assertTrue(coverage.openA > 0, "expected at least one fresh OPEN A-cell answer during the run");
            assertTrue(coverage.nonA > 0, "expected at least one passable non-A answer during the run");
        } finally {
            h.close();
        }
    }

    @Test
    void barrierHeavyWorldWithCarvedPocketsMatchesBruteForceReference() {
        Random rnd = new Random(0xB0B0B0L);
        FakeWorld w = new FakeWorld("dense", SIZE, SIZE, SIZE);
        // Start nearly solid, carve a few random pockets, then let random edits churn it.
        for (int y = 0; y < SIZE; y++) {
            for (int z = 0; z < SIZE; z++) {
                for (int x = 0; x < SIZE; x++) {
                    w.setPassable(x, y, z, rnd.nextInt(100) < 8);
                }
            }
        }
        for (int i = 0; i < 5; i++) {
            int cx = 6 + rnd.nextInt(20);
            int cy = 6 + rnd.nextInt(20);
            int cz = 6 + rnd.nextInt(20);
            int r = 2 + rnd.nextInt(3);
            for (int y = cy - r; y <= cy + r; y++) {
                for (int z = cz - r; z <= cz + r; z++) {
                    for (int x = cx - r; x <= cx + r; x++) {
                        w.setPassable(x, y, z, true);
                    }
                }
            }
            // a one-cell doorway to the outside makes some pockets OPEN while deeper ones stay SEALED
            w.setPassable(cx, cy, cz, true);
        }
        PlatformHost h = PlatformHarness.startedHost(w);
        try {
            Coverage coverage = new Coverage();
            assertReference(w, h, coverage);
            for (int round = 0; round < 6; round++) {
                applyRandomEdits(rnd, w, h, round, false);
                assertTrue(h.flushNow(15000), h.stats());
                assertTrue(h.isQuiescent(), h.stats());
                assertReference(w, h, coverage);
            }
            assertTrue(coverage.openA + coverage.sealed > 0, "expected A-cell answers in the dense world");
            assertTrue(coverage.verdicts.contains(PlatformVerdict.OPEN), "expected OPEN answers");
        } finally {
            h.close();
        }
    }

    // ------------------------------------------------------------------
    // edit generation
    // ------------------------------------------------------------------

    private static void applyRandomEdits(Random rnd, FakeWorld w, PlatformHost h, int round, boolean aroundBox) {
        int n = 12 + rnd.nextInt(18);
        List<int[]> notify = new ArrayList<>(n + 4);
        Set<Integer> touched = new LinkedHashSet<>();
        for (int i = 0; i < n; i++) {
            int x;
            int y;
            int z;
            if (aroundBox && rnd.nextInt(100) < 70) {
                // Focus on the box neighbourhood so sealed/OPEN group structure keeps changing.
                x = 1 + rnd.nextInt(9);
                y = 1 + rnd.nextInt(9);
                z = 1 + rnd.nextInt(9);
            } else {
                x = rnd.nextInt(SIZE);
                y = rnd.nextInt(SIZE);
                z = rnd.nextInt(SIZE);
            }
            boolean makeBarrier = rnd.nextInt(100) < (aroundBox ? 60 : 75);
            w.setPassable(x, y, z, !makeBarrier);
            int key = (y * SIZE + z) * SIZE + x;
            notify.add(new int[]{x, y, z});
            touched.add(key);
            if (rnd.nextInt(100) < 20) {
                notify.add(new int[]{x, y, z}); // deliberate duplicate
            }
        }
        // Mix in notifications for positions that were not actually edited (no-op / same-class).
        for (int i = 0; i < 3; i++) {
            int x = rnd.nextInt(SIZE);
            int y = rnd.nextInt(SIZE);
            int z = rnd.nextInt(SIZE);
            int key = (y * SIZE + z) * SIZE + x;
            if (touched.add(key)) {
                notify.add(new int[]{x, y, z});
            }
        }
        // Shuffle so the batch is not in scan order.
        java.util.Collections.shuffle(notify, rnd);
        h.notifyBlocksChanged(notify);
        assertEquals(touched.size(), h.pendingCount(), "pending set is exactly the deduped notified positions");
        // While anything is pending the host must be PENDING, never fresh SEALED/OPEN.
        PlatformQueryResult probe = h.query(5, 5, 5);
        if (!probe.isUnavailable()) {
            assertFalse(probe.isFresh(), "round " + round + ": pending notifications must suppress fresh answers");
        }
        assertTrue(h.groups().isEmpty(), "groups are empty while notifications are pending");
    }

    // ------------------------------------------------------------------
    // reference model
    // ------------------------------------------------------------------

    private static final class Coverage {
        int sealed;
        int openA;
        int nonA;
        int barrier;
        final Set<PlatformVerdict> verdicts = new LinkedHashSet<>();
    }

    private static final class Reference {
        int mx;
        int my;
        int mz;
        boolean[] passable;
        boolean[] allSix;
        int[] columnMask;
        boolean[] starClosed;
        int[] groupOf;
        int[] groupSize;
        boolean[] groupOpen;
        int groupCount;
        int[][] touching;
    }

    /**
     * Independent brute-force model. Reads the live fake world, treats the 16-aligned padding as
     * barrier, computes the six-direction barrier hits and the star-closed set by explicit scans,
     * then flood-fills components and decides open/SEALED from each component's boundary.
     */
    private static Reference computeReference(FakeWorld w) {
        int mx = ((w.sizeX() + 15) >>> 4) << 4;
        int my = ((w.sizeY() + 15) >>> 4) << 4;
        int mz = ((w.sizeZ() + 15) >>> 4) << 4;
        int n = mx * my * mz;
        Reference r = new Reference();
        r.mx = mx;
        r.my = my;
        r.mz = mz;
        boolean[] passable = new boolean[n];
        for (int y = 0; y < my; y++) {
            for (int z = 0; z < mz; z++) {
                for (int x = 0; x < mx; x++) {
                    if (x < w.sizeX() && y < w.sizeY() && z < w.sizeZ()) {
                        passable[idx(mx, mz, x, y, z)] = w.isPassable(x, y, z);
                    }
                }
            }
        }
        r.passable = passable;
        boolean[] allSix = new boolean[n];
        int[] cm = new int[n];
        for (int y = 0; y < my; y++) {
            for (int z = 0; z < mz; z++) {
                for (int x = 0; x < mx; x++) {
                    boolean xm = false;
                    boolean xp = false;
                    boolean ym = false;
                    boolean yp = false;
                    boolean zm = false;
                    boolean zp = false;
                    for (int xx = x - 1; xx >= 0 && !xm; xx--) {
                        if (!passable[idx(mx, mz, xx, y, z)]) {
                            xm = true;
                        }
                    }
                    for (int xx = x + 1; xx < mx && !xp; xx++) {
                        if (!passable[idx(mx, mz, xx, y, z)]) {
                            xp = true;
                        }
                    }
                    for (int yy = y - 1; yy >= 0 && !ym; yy--) {
                        if (!passable[idx(mx, mz, x, yy, z)]) {
                            ym = true;
                        }
                    }
                    for (int yy = y + 1; yy < my && !yp; yy++) {
                        if (!passable[idx(mx, mz, x, yy, z)]) {
                            yp = true;
                        }
                    }
                    for (int zz = z - 1; zz >= 0 && !zm; zz--) {
                        if (!passable[idx(mx, mz, x, y, zz)]) {
                            zm = true;
                        }
                    }
                    for (int zz = z + 1; zz < mz && !zp; zz++) {
                        if (!passable[idx(mx, mz, x, y, zz)]) {
                            zp = true;
                        }
                    }
                    int i = idx(mx, mz, x, y, z);
                    allSix[i] = xm && xp && ym && yp && zm && zp;
                    int mask = 0;
                    if (xp) mask |= 1;
                    if (xm) mask |= 2;
                    if (yp) mask |= 4;
                    if (ym) mask |= 8;
                    if (zp) mask |= 16;
                    if (zm) mask |= 32;
                    cm[i] = mask;
                }
            }
        }
        r.allSix = allSix;
        r.columnMask = cm;
        boolean[] star = new boolean[n];
        for (int i = 0; i < n; i++) {
            star[i] = passable[i] && allSix[i];
        }
        r.starClosed = star;
        int[] groupOf = new int[n];
        Arrays.fill(groupOf, -1);
        List<Integer> sizes = new ArrayList<>();
        List<Boolean> opens = new ArrayList<>();
        int[] queue = new int[n];
        final int[] dx = {1, -1, 0, 0, 0, 0};
        final int[] dy = {0, 0, 1, -1, 0, 0};
        final int[] dz = {0, 0, 0, 0, 1, -1};
        for (int y = 0; y < my; y++) {
            for (int z = 0; z < mz; z++) {
                for (int x = 0; x < mx; x++) {
                    int start = idx(mx, mz, x, y, z);
                    if (!star[start] || groupOf[start] != -1) {
                        continue;
                    }
                    int comp = sizes.size();
                    int head = 0;
                    int tail = 0;
                    queue[tail++] = start;
                    groupOf[start] = comp;
                    boolean open = false;
                    while (head < tail) {
                        int cur = queue[head++];
                        int cx = cur % mx;
                        int cz = (cur / mx) % mz;
                        int cy = cur / (mx * mz);
                        for (int d = 0; d < 6; d++) {
                            int nx = cx + dx[d];
                            int ny = cy + dy[d];
                            int nz = cz + dz[d];
                            if (nx < 0 || ny < 0 || nz < 0 || nx >= mx || ny >= my || nz >= mz) {
                                open = true; // open vacuum outside the domain
                                continue;
                            }
                            int ni = idx(mx, mz, nx, ny, nz);
                            if (star[ni]) {
                                if (groupOf[ni] == -1) {
                                    groupOf[ni] = comp;
                                    queue[tail++] = ni;
                                } else if (groupOf[ni] != comp) {
                                    throw new IllegalStateException("BFS logic error: adjacent components");
                                }
                            } else if (passable[ni]) {
                                open = true; // boundary touches a passable non-A cell
                            }
                        }
                    }
                    sizes.add(tail);
                    opens.add(open);
                }
            }
        }
        r.groupOf = groupOf;
        r.groupCount = sizes.size();
        r.groupSize = new int[r.groupCount];
        r.groupOpen = new boolean[r.groupCount];
        for (int g = 0; g < r.groupCount; g++) {
            r.groupSize[g] = sizes.get(g);
            r.groupOpen[g] = opens.get(g);
        }
        // For every non-A cell (barrier or passable): the sorted unique ids of adjacent star-closed
        // components. The runtime exposes groupsTouching for barrier cells too (6-adjacent A groups).
        int[][] touching = new int[n][];
        for (int y = 0; y < my; y++) {
            for (int z = 0; z < mz; z++) {
                for (int x = 0; x < mx; x++) {
                    int i = idx(mx, mz, x, y, z);
                    if (star[i]) {
                        touching[i] = new int[0];
                        continue;
                    }
                    TreeSet<Integer> set = new TreeSet<>();
                    for (int d = 0; d < 6; d++) {
                        int nx = x + dx[d];
                        int ny = y + dy[d];
                        int nz = z + dz[d];
                        if (nx < 0 || ny < 0 || nz < 0 || nx >= mx || ny >= my || nz >= mz) {
                            continue;
                        }
                        int ni = idx(mx, mz, nx, ny, nz);
                        if (star[ni]) {
                            set.add(groupOf[ni]);
                        }
                    }
                    int[] arr = new int[set.size()];
                    int k = 0;
                    for (int gid : set) {
                        arr[k++] = gid;
                    }
                    touching[i] = arr;
                }
            }
        }
        r.touching = touching;
        return r;
    }

    private static int idx(int mx, int mz, int x, int y, int z) {
        return (y * mz + z) * mx + x;
    }

    // ------------------------------------------------------------------
    // comparison
    // ------------------------------------------------------------------

    private static void assertReference(FakeWorld w, PlatformHost h, Coverage coverage) {
        Reference r = computeReference(w);
        assertEquals(r.mx, h.appliedMap().sizeX());
        assertEquals(r.my, h.appliedMap().sizeY());
        assertEquals(r.mz, h.appliedMap().sizeZ());
        long rev = h.revision();
        long ep = h.epoch();
        PlatformQueryResult[] results = new PlatformQueryResult[r.mx * r.my * r.mz];
        Map<Integer, Integer> refGroupToHostId = new HashMap<>();
        Map<Integer, int[]> hostIdToRefGroup = new HashMap<>();
        // Pass 1: query every cell once and learn the reference-component -> host-group-id mapping.
        // A separate pass is needed because a barrier cell early in scan order may touch an A
        // component whose cells are only visited later.
        for (int y = 0; y < r.my; y++) {
            for (int z = 0; z < r.mz; z++) {
                for (int x = 0; x < r.mx; x++) {
                    if (x >= w.sizeX() || y >= w.sizeY() || z >= w.sizeZ()) {
                        continue;
                    }
                    int i = idx(r.mx, r.mz, x, y, z);
                    PlatformQueryResult q = h.query(x, y, z);
                    results[i] = q;
                    if (r.starClosed[i]) {
                        String where = " at " + x + "," + y + "," + z;
                        int refGroup = r.groupOf[i];
                        assertTrue(q.groupId() >= 0, "groupId" + where);
                        Integer mapped = refGroupToHostId.get(refGroup);
                        if (mapped == null) {
                            refGroupToHostId.put(refGroup, q.groupId());
                            assertFalse(hostIdToRefGroup.containsKey(q.groupId()),
                                    "two reference components map to the same host group" + where);
                            hostIdToRefGroup.put(q.groupId(), new int[]{refGroup});
                        } else {
                            assertEquals(mapped.intValue(), q.groupId(),
                                    "cells of one reference component share a host group" + where);
                        }
                    }
                }
            }
        }
        // Pass 2: full per-cell comparison of verdicts, A/barrier flags, masks and touching groups.
        for (int y = 0; y < r.my; y++) {
            for (int z = 0; z < r.mz; z++) {
                for (int x = 0; x < r.mx; x++) {
                    if (x >= w.sizeX() || y >= w.sizeY() || z >= w.sizeZ()) {
                        continue;
                    }
                    int i = idx(r.mx, r.mz, x, y, z);
                    String where = " at " + x + "," + y + "," + z + " (round state)";
                    PlatformQueryResult q = results[i];
                    coverage.verdicts.add(q.verdict());
                    boolean passable = r.passable[i];
                    boolean star = r.starClosed[i];
                    PlatformVerdict expected;
                    if (!passable) {
                        expected = PlatformVerdict.OPEN;
                        coverage.barrier++;
                    } else if (star) {
                        expected = r.groupOpen[r.groupOf[i]] ? PlatformVerdict.OPEN : PlatformVerdict.SEALED;
                        if (expected == PlatformVerdict.SEALED) {
                            coverage.sealed++;
                        } else {
                            coverage.openA++;
                        }
                    } else {
                        expected = PlatformVerdict.OPEN;
                        coverage.nonA++;
                    }
                    assertEquals(expected, q.verdict(), "verdict" + where + " " + h.stats());
                    assertEquals(!passable, q.barrier(), "barrier" + where);
                    assertEquals(star, q.a(), "a" + where);
                    assertEquals(r.allSix[i], q.allSixHit(), "allSixHit" + where);
                    assertEquals(r.columnMask[i], q.columnHitMask(), "columnHitMask" + where);
                    assertTrue(q.isFresh(), "reference check runs on a quiescent host" + where);
                    assertEquals(rev, q.revision(), "revision" + where);
                    assertEquals(ep, q.epoch(), "epoch" + where);
                    assertEquals(rev, q.observedRevision(), "observedRevision" + where);
                    assertEquals(rev, q.requiredRevision(), "requiredRevision" + where);
                    if (!passable) {
                        assertEquals("TARGET_NOT_PASSABLE", q.reason(), "reason" + where);
                        assertEquals(-1, q.groupId(), "groupId" + where);
                        assertEquals(0, q.groupSize(), "groupSize" + where);
                        assertTouching(r, i, q, refGroupToHostId, where);
                    } else if (star) {
                        assertEquals(null, q.reason(), "reason" + where);
                        int refGroup = r.groupOf[i];
                        assertTrue(q.groupId() >= 0, "groupId" + where);
                        assertEquals(r.groupSize[refGroup], q.groupSize(), "groupSize" + where);
                        assertEquals(0, q.groupsTouching().length, "groupsTouching" + where);
                    } else {
                        assertEquals("NOT_STAR_CLOSED", q.reason(), "reason" + where);
                        assertEquals(-1, q.groupId(), "groupId" + where);
                        assertEquals(0, q.groupSize(), "groupSize" + where);
                        assertTouching(r, i, q, refGroupToHostId, where);
                    }
                }
            }
        }
        // groups() must list exactly the reference components with matching size and verdict.
        List<PlatformGroupInfo> groups = h.groups();
        assertEquals(r.groupCount, groups.size(), "number of live groups");
        for (PlatformGroupInfo g : groups) {
            assertEquals("test-region", g.regionId());
            int[] ref = hostIdToRefGroup.get(g.id());
            assertNotNull(ref, "groups() returned unknown group id " + g.id());
            int refGroup = ref[0];
            assertEquals(r.groupSize[refGroup], g.size(), "group size for id " + g.id());
            assertEquals(r.groupOpen[refGroup] ? PlatformVerdict.OPEN : PlatformVerdict.SEALED, g.verdict(),
                    "group verdict for id " + g.id());
        }
        assertEquals(r.groupCount, refGroupToHostId.size(),
                "every reference component was observed through a query");
        // Engine self-checks: structural verification and pure-BFS partition oracle.
        SealEngine e = h.engine();
        SealEngine.Verification v = e.verify();
        assertTrue(v.ok, "engine.verify: " + v);
        assertArrayEquals(e.oraclePartition(), e.currentPartition(),
                "engine groups equal the pure-BFS oracle partition");
        long oracleA = 0;
        for (boolean b : r.starClosed) {
            if (b) {
                oracleA++;
            }
        }
        assertEquals(oracleA, e.aCount(), "A count matches the brute-force star-closed set");
    }

    private static void assertTouching(Reference r, int cell, PlatformQueryResult q,
                                       Map<Integer, Integer> refGroupToHostId, String where) {
        int[] got = q.groupsTouching();
        int[] sorted = got.clone();
        Arrays.sort(sorted);
        int[] expected = new int[r.touching[cell].length];
        for (int k = 0; k < expected.length; k++) {
            Integer hid = refGroupToHostId.get(r.touching[cell][k]);
            assertNotNull(hid, "touching component was visited earlier in scan order" + where);
            expected[k] = hid;
        }
        Arrays.sort(expected);
        assertArrayEquals(expected, sorted, "groupsTouching ids (as host group ids)" + where);
    }
}
