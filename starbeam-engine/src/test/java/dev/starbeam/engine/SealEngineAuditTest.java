package dev.starbeam.engine;

import org.junit.jupiter.api.Test;

import java.lang.reflect.Field;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;

import static org.junit.jupiter.api.Assertions.*;

/**
 * Tests for the independent D-05 oracle. These tests deliberately include states that the
 * engine's consistency-only verify() used to accept: the D-01 dense-page boundary edit, direct
 * map writes that bypass the index, a corrupted verdict flag, and a corrupted c(p) cache.
 */
class SealEngineAuditTest {

    // ------------------------------------------------------------------
    // helpers
    // ------------------------------------------------------------------

    private static long p(int x, int y, int z) {
        return BinaryStarMap.pack(x, y, z);
    }

    private static void carve(BinaryStarMap map, int x0, int y0, int z0, int nx, int ny, int nz) {
        for (int x = x0; x < x0 + nx; x++) {
            for (int y = y0; y < y0 + ny; y++) {
                for (int z = z0; z < z0 + nz; z++) {
                    map.setBarrier(x, y, z, false);
                }
            }
        }
    }

    private static void shell(BinaryStarMap map, int x0, int y0, int z0, int nx, int ny, int nz) {
        for (int x = x0; x < x0 + nx; x++) {
            for (int y = y0; y < y0 + ny; y++) {
                for (int z = z0; z < z0 + nz; z++) {
                    boolean outer = x == x0 || x == x0 + nx - 1
                            || y == y0 || y == y0 + ny - 1
                            || z == z0 || z == z0 + nz - 1;
                    if (outer) {
                        map.setBarrier(x, y, z, true);
                    }
                }
            }
        }
    }

    private static SealEngine engineOf(BinaryStarMap map) {
        SealEngine e = new SealEngine(map);
        e.rebuildIndexFromMap();
        return e;
    }

    private static SealEngineAudit.AuditResult assertAuditOk(SealEngine e) {
        SealEngineAudit.AuditResult a = SealEngineAudit.audit(e);
        assertTrue(a.ok, () -> "audit expected OK but failed:\n" + a);
        assertTrue(Arrays.equals(a.oracle.partition, e.currentPartition()),
                () -> "oraclePartition vs currentPartition mismatch:\n" + a);
        assertTrue(Arrays.equals(SealEngineAudit.oraclePartition(e), e.currentPartition()),
                "static oraclePartition(SealEngine) must equal currentPartition()");
        assertTrue(a.verdictMismatches == 0, () -> a.toString());
        assertTrue(a.cachedVerdictMismatches == 0, () -> a.toString());
        assertTrue(a.contribCacheMismatches == 0, () -> a.toString());
        return a;
    }

    private static Object field(Object target, String name) throws Exception {
        Class<?> c = target.getClass();
        while (c != null) {
            try {
                Field f = c.getDeclaredField(name);
                f.setAccessible(true);
                return f.get(target);
            } catch (NoSuchFieldException e) {
                c = c.getSuperclass();
            }
        }
        throw new NoSuchFieldException(name);
    }

    private static BinaryStarMap closedCavityMap() {
        BinaryStarMap map = new BinaryStarMap(16, 16, 16);
        map.resetAllBarrier();
        carve(map, 5, 5, 5, 3, 3, 3); // 3x3x3 air pocket: interior A = 27, one SEALED group
        return map;
    }

    private static SealEngine closedCavityEngine() {
        return engineOf(closedCavityMap());
    }

    /** All-barrier 16^3 with one star-closed cell (1,5,5) adjacent to an open non-A channel. */
    private static SealEngine openGroupEngine() {
        BinaryStarMap map = new BinaryStarMap(16, 16, 16);
        map.resetAllBarrier();
        map.setBarrier(1, 5, 5, false); // p: star-closed (all six rays hit a barrier)
        map.setBarrier(2, 5, 5, false); // q: adjacent passable cell, open along +Y to the boundary
        carve(map, 2, 6, 5, 1, 10, 1);  // tunnel (2,6..15,5), leaves the domain at y=15
        return engineOf(map);
    }

    // ------------------------------------------------------------------
    // baseline shape coverage
    // ------------------------------------------------------------------

    @Test
    void allBarrierMapIsEmptyAndAuditsOk() {
        // Deliberately use the default constructor without rebuilding summaries (D-03 state):
        // raw pages are all barriers, so the independent truth must still be A=0.
        BinaryStarMap map = new BinaryStarMap(16, 16, 16);
        SealEngine e = engineOf(map);
        SealEngineAudit.AuditResult a = assertAuditOk(e);
        assertEquals(0, a.oracleACount);
        assertEquals(0, a.oracleGroupCount);
        assertEquals(0, a.engineACount);
        assertEquals(0, a.engineGroupCount);
        assertEquals(0, a.enginePartitionLength);
        assertEquals(0, a.oraclePartitionLength);
        assertEquals(0, a.oracle.openGroups);
        assertEquals(0, a.oracle.sealedGroups);
    }

    @Test
    void allPassableMapIsEmptyAndAuditsOk() {
        BinaryStarMap map = new BinaryStarMap(16, 16, 32);
        map.resetAllPassable();
        SealEngine e = engineOf(map);
        SealEngineAudit.AuditResult a = assertAuditOk(e);
        assertEquals(0, a.oracleACount);
        assertEquals(0, a.oracleGroupCount);
        assertEquals(0, a.engineACount);
        assertEquals(0, a.engineGroupCount);
        assertEquals(0, a.oracle.openGroups);
        assertEquals(0, a.oracle.sealedGroups);
        assertEquals(16L * 16 * 32, a.oracle.passableCells);
        assertEquals(0L, a.oracle.barrierCells);
    }

    @Test
    void closedGroupIsSealedAndAuditsOk() {
        SealEngine e = closedCavityEngine();
        SealEngineAudit.AuditResult a = assertAuditOk(e);
        assertEquals(27, a.oracleACount);
        assertEquals(1, a.oracleGroupCount);
        assertEquals(1, a.oracleSealedGroups);
        assertEquals(0, a.oracleOpenGroups);
        assertEquals(27, a.oracle.sealedCells);
        assertEquals(27, a.engineACount);
        assertEquals(1, a.engineActiveGroups);

        SealEngineAudit.Oracle o = a.oracle;
        assertTrue(o.isA(p(5, 5, 5)));
        assertTrue(o.isA(p(6, 6, 6)));
        assertTrue(o.isA(p(7, 7, 7)));
        assertFalse(o.isA(p(4, 6, 6)));
        int og = o.groupOf(p(6, 6, 6));
        assertEquals(27, o.sizeOf(og));
        assertFalse(o.isOpen(og));
        assertEquals(27, o.members(og).length);

        int eg = e.groupOf(p(6, 6, 6));
        assertTrue(eg >= 0);
        assertEquals(27, e.sizeOf(eg));
        assertFalse(e.isOpen(eg));
        assertTrue(a.currentPartitionEqual);
    }

    @Test
    void openGroupIsOpenAndAuditsOk() {
        SealEngine e = openGroupEngine();
        SealEngineAudit.AuditResult a = assertAuditOk(e);
        assertEquals(1, a.oracleACount);
        assertEquals(1, a.oracleGroupCount);
        assertEquals(1, a.oracleOpenGroups);
        assertEquals(0, a.oracleSealedGroups);
        assertEquals(1, a.oracle.openCells);

        SealEngineAudit.Oracle o = a.oracle;
        assertTrue(o.isA(p(1, 5, 5)));
        assertFalse(o.isA(p(2, 5, 5)), "the tunnel cell q must not be star-closed");
        assertTrue(o.isPassable(p(2, 5, 5)));
        int og = o.groupOf(p(1, 5, 5));
        assertEquals(1, o.sizeOf(og));
        assertTrue(o.isOpen(og), "B_G contains the passable non-A neighbour (2,5,5)");

        int eg = e.groupOf(p(1, 5, 5));
        assertTrue(eg >= 0);
        assertTrue(e.isOpen(eg), "engine must report the same OPEN verdict");
        assertEquals(0, a.verdictMismatches);
    }

    @Test
    void multipleGroupsWithMixedVerdictsAuditOk() {
        BinaryStarMap map = new BinaryStarMap(32, 32, 32);
        map.resetAllBarrier();
        carve(map, 4, 4, 4, 3, 3, 3);    // sealed group S1 = 27
        carve(map, 20, 20, 20, 3, 3, 3); // sealed group S2 = 27
        map.setBarrier(1, 10, 10, false); // p: star-closed
        map.setBarrier(2, 10, 10, false); // q: non-A passable neighbour of p
        carve(map, 2, 11, 10, 1, 21, 1);  // tunnel q -> open boundary at y=31
        map.rebuildSummariesFromPages();

        SealEngine e = engineOf(map);
        SealEngineAudit.AuditResult a = assertAuditOk(e);
        assertEquals(55, a.oracleACount);
        assertEquals(3, a.oracleGroupCount);
        assertEquals(1, a.oracleOpenGroups);
        assertEquals(2, a.oracleSealedGroups);
        assertEquals(55, a.engineACount);
        assertEquals(3, a.engineActiveGroups);
        assertEquals(3, e.groupIds().size());

        SealEngineAudit.Oracle o = a.oracle;
        assertFalse(o.isOpen(o.groupOf(p(5, 5, 5))));
        assertFalse(o.isOpen(o.groupOf(p(21, 21, 21))));
        assertTrue(o.isOpen(o.groupOf(p(1, 10, 10))));
        assertTrue(e.isOpen(e.groupOf(p(1, 10, 10))));
        assertFalse(e.isOpen(e.groupOf(p(5, 5, 5))));
        assertFalse(e.isOpen(e.groupOf(p(21, 21, 21))));

        // Canonical encoding: the one-cell OPEN group sorts first, then two 27-cell groups.
        long[] oracle = a.oracle.partition;
        assertEquals(1, oracle[0]);
        assertEquals(p(1, 10, 10), oracle[1]);
        assertArrayEquals(oracle, e.currentPartition());
        assertArrayEquals(oracle, SealEngineAudit.oraclePartition(e));
    }

    @Test
    void incrementalAddsAndRemovesAuditOk() {
        BinaryStarMap map = new BinaryStarMap(16, 16, 16);
        map.resetAllBarrier();
        SealEngine e = engineOf(map);
        assertAuditOk(e);

        // A+ : carve a 3x3x3 closed cavity through the engine's incremental path.
        List<SealEngine.EngineChange> add = new ArrayList<>();
        for (int x = 5; x <= 7; x++) {
            for (int y = 5; y <= 7; y++) {
                for (int z = 5; z <= 7; z++) {
                    add.add(SealEngine.EngineChange.passable(x, y, z));
                }
            }
        }
        SealEngine.BatchResult r1 = e.applyChanges(add);
        assertEquals(27, r1.actualToggles);
        SealEngineAudit.AuditResult a1 = assertAuditOk(e);
        assertEquals(27, a1.oracleACount);
        assertEquals(1, a1.oracleSealedGroups);

        // A- : punch a barrier hole in the middle; the remaining 26 cells stay one SEALED group.
        SealEngine.BatchResult r2 = e.applyChanges(List.of(SealEngine.EngineChange.barrier(6, 6, 6)));
        assertEquals(1, r2.actualToggles);
        SealEngineAudit.AuditResult a2 = assertAuditOk(e);
        assertEquals(26, a2.oracleACount);
        assertEquals(1, a2.oracleGroupCount);
        assertEquals(1, a2.oracleSealedGroups);
        assertFalse(a2.oracle.isA(p(6, 6, 6)));

        // A+ again: restore the missing cell.
        e.applyChanges(List.of(SealEngine.EngineChange.passable(6, 6, 6)));
        SealEngineAudit.AuditResult a3 = assertAuditOk(e);
        assertEquals(27, a3.oracleACount);
        assertEquals(1, a3.oracleSealedGroups);

        // Remove A cells by opening a tunnel from the cavity to the x=0 boundary.
        List<SealEngine.EngineChange> tunnel = new ArrayList<>();
        for (int x = 0; x <= 4; x++) {
            tunnel.add(SealEngine.EngineChange.passable(x, 6, 6));
        }
        e.applyChanges(tunnel);
        SealEngineAudit.AuditResult a4 = assertAuditOk(e);
        assertTrue(a4.oracleACount < 27, "opening the boundary must remove star-closed cells");
        assertTrue(a4.oracleOpenGroups >= 1, "the surviving cavity group must now be OPEN");
        assertEquals(0, a4.verdictMismatches);
    }

    @Test
    void nonCubicDomainAuditsOk() {
        BinaryStarMap map = new BinaryStarMap(48, 32, 64);
        map.resetAllBarrier();
        // 5^3 closed room crossing the x=16, y=16 and z=16 page boundaries.
        carve(map, 14, 14, 14, 5, 5, 5);
        carve(map, 30, 10, 40, 3, 3, 3);
        // One OPEN group: p is star-closed, q is its passable non-A neighbour, tunnel to z=63.
        map.setBarrier(1, 20, 20, false);
        map.setBarrier(2, 20, 20, false);
        carve(map, 2, 20, 21, 1, 1, 43);
        map.rebuildSummariesFromPages();

        SealEngine e = engineOf(map);
        assertEquals(48, e.map().sizeX());
        assertEquals(32, e.map().sizeY());
        assertEquals(64, e.map().sizeZ());
        SealEngineAudit.AuditResult a = assertAuditOk(e);
        assertEquals(125 + 27 + 1, a.oracleACount);
        assertEquals(3, a.oracleGroupCount);
        assertEquals(1, a.oracleOpenGroups);
        assertEquals(2, a.oracleSealedGroups);
        assertEquals(153, a.engineACount);
        assertEquals(3, a.engineActiveGroups);
        SealEngineAudit.Oracle o = a.oracle;
        assertTrue(o.isA(p(16, 16, 16)));
        assertEquals(125, o.sizeOf(o.groupOf(p(16, 16, 16))));
        assertFalse(o.isOpen(o.groupOf(p(16, 16, 16))));
        assertTrue(o.isOpen(o.groupOf(p(1, 20, 20))));
        assertArrayEquals(o.partition, e.currentPartition());
    }

    @Test
    void thirtyTwoCubedOpenInteriorSurroundingClosedSmallGroupsAuditsOk() {
        // 32^3 open background (all PASSABLE) with two small barrier boxes; their interiors are
        // the only star-closed cells and stay SEALED even though open air surrounds them.
        BinaryStarMap map = new BinaryStarMap(32, 32, 32);
        map.resetAllPassable();
        shell(map, 6, 6, 6, 9, 9, 9);   // interior 7..13: 7^3 = 343 A cells, SEALED
        shell(map, 20, 20, 20, 3, 3, 3); // interior 21,21,21: 1 A cell, SEALED

        SealEngine e = engineOf(map);
        SealEngineAudit.AuditResult a = assertAuditOk(e);
        assertEquals(344, a.oracleACount);
        assertEquals(2, a.oracleGroupCount);
        assertEquals(0, a.oracleOpenGroups);
        assertEquals(2, a.oracleSealedGroups);
        assertEquals(344, a.oracle.sealedCells);
        assertEquals(0, a.oracle.openCells);
        assertEquals(344, a.engineACount);
        assertEquals(2, a.engineActiveGroups);

        SealEngineAudit.Oracle o = a.oracle;
        assertTrue(o.isA(p(10, 10, 10)));
        assertTrue(o.isA(p(21, 21, 21)));
        assertFalse(o.isA(p(5, 10, 10)), "open background cells are passable but not star-closed");
        assertFalse(o.isA(p(0, 0, 0)));
        assertFalse(o.isOpen(o.groupOf(p(10, 10, 10))));
        assertFalse(o.isOpen(o.groupOf(p(21, 21, 21))));
        assertEquals(343, o.sizeOf(o.groupOf(p(10, 10, 10))));
        assertEquals(1, o.sizeOf(o.groupOf(p(21, 21, 21))));
        assertArrayEquals(o.partition, e.currentPartition());
    }

    // ------------------------------------------------------------------
    // D-01 counterexample and independence from derived summaries
    // ------------------------------------------------------------------

    @Test
    void d01BoundaryOpeningCounterexampleIsCaughtOrFixedButNeverSilentlyAccepted() {
        // D-01: 16^3 default-barrier page; w=(1,13,10), u=(1,13,11); an unrelated 3^3 air block
        // promotes the page past AIndex.PROMOTE_THRESHOLD=24. Then open the domain face at
        // (0,13,11) through the engine: w -> u -> (0,13,11) -> outside is an air path.
        BinaryStarMap map = new BinaryStarMap(16, 16, 16);
        map.setBarrier(1, 13, 10, false); // w
        map.setBarrier(1, 13, 11, false); // u
        for (int y = 4; y <= 6; y++) {
            for (int z = 4; z <= 6; z++) {
                for (int x = 4; x <= 6; x++) {
                    map.setBarrier(x, y, z, false);
                }
            }
        }
        map.rebuildSummariesFromPages();
        SealEngine e = engineOf(map);
        SealEngineAudit.AuditResult baseline = assertAuditOk(e);
        assertEquals(29, baseline.oracleACount);
        assertEquals(2, baseline.oracleGroupCount);
        assertEquals(2, baseline.oracle.sizeOf(baseline.oracle.groupOf(p(1, 13, 10))));
        assertFalse(baseline.oracle.isOpen(baseline.oracle.groupOf(p(1, 13, 10))));

        SealEngine.BatchResult r = e.applyChanges(List.of(SealEngine.EngineChange.passable(0, 13, 11)));
        assertEquals(1, r.actualToggles);

        SealEngineAudit.AuditResult after = SealEngineAudit.audit(e);
        SealEngineAudit.Oracle truth = after.oracle;
        // Independent truth after the edit: u is no longer star-closed, w remains A (size 1)
        // and its only air neighbour u is a passable non-A cell, so the group is OPEN.
        assertFalse(truth.isA(p(1, 13, 11)), "u lost its -X barrier ray and must leave A");
        assertTrue(truth.isA(p(1, 13, 10)), "w keeps a barrier on all six rays");
        int tong = truth.groupOf(p(1, 13, 10));
        assertEquals(1, truth.sizeOf(tong));
        assertTrue(truth.isOpen(tong), "independent BFS must call w's group OPEN");
        assertEquals(28, truth.aCount);
        assertEquals(2, truth.groupCount);
        assertEquals(1, truth.openGroups);
        assertEquals(1, truth.sealedGroups);
        assertEquals(28, after.oracleACount);
        assertEquals(1, after.oracleOpenGroups);

        boolean engineAgrees = e.isA(p(1, 13, 10))
                && e.groupOf(p(1, 13, 10)) >= 0
                && e.isOpen(e.groupOf(p(1, 13, 10))) == truth.isOpen(tong);
        if (engineAgrees) {
            // D-01 fixed: the audit must pass on the corrected engine.
            assertTrue(after.ok, () -> "engine agrees with oracle, audit should pass:\n" + after);
            assertEquals(0, after.verdictMismatches, () -> after.toString());
            assertEquals(0, after.cachedVerdictMismatches, () -> after.toString());
        } else {
            // D-01 not fixed: a consistency-only verify() would accept this state, but the
            // independent audit must reject it and name the wrong verdict/cache.
            assertFalse(after.ok, () -> "audit must fail while engine.isOpen disagrees with BFS:\n" + after);
            assertTrue(after.verdictMismatches >= 1 || after.cachedVerdictMismatches >= 1
                    || after.missingACells >= 1 || after.extraACells >= 1, () -> after.toString());
            assertTrue(after.problems.stream().anyMatch(s -> s.contains("isOpen") || s.contains("openFlag")
                    || s.contains("oracle A")), () -> after.toString());
        }
    }

    @Test
    void oracleIgnoresUninitializedLineSummaries() {
        // D-03-state map: default constructor leaves line summaries empty; carving a 3^3 cavity
        // only touches page bits. The oracle must still derive A=27 from raw pages.
        BinaryStarMap map = new BinaryStarMap(16, 16, 16);
        carve(map, 5, 5, 5, 3, 3, 3);

        SealEngineAudit.Oracle truth = SealEngineAudit.oracle(map);
        assertEquals(27, truth.aCount);
        assertEquals(1, truth.groupCount);
        assertEquals(1, truth.sealedGroups);
        assertTrue(truth.isA(p(6, 6, 6)));
        assertFalse(truth.isOpen(truth.groupOf(p(6, 6, 6))));

        SealEngine e = engineOf(map);
        SealEngineAudit.AuditResult a = SealEngineAudit.audit(e);
        boolean engineAgrees = e.aCount() == 27
                && Arrays.equals(e.currentPartition(), truth.partition)
                && e.groupOf(p(6, 6, 6)) >= 0
                && !e.isOpen(e.groupOf(p(6, 6, 6)));
        if (engineAgrees) {
            assertTrue(a.ok, () -> "engine agrees with raw-page oracle:\n" + a);
        } else {
            assertFalse(a.ok, () -> "engine misses A cells visible in raw page bits:\n" + a);
            assertTrue(a.missingACells > 0, () -> a.toString());
        }
    }

    @Test
    void oracleIgnoresCorruptedDerivedLineSummaries() throws Exception {
        // Build a correct engine first, then poison every derived line summary / ray summary in
        // BinaryStarMap (the D-03 data family). The oracle must keep using the raw page bits.
        BinaryStarMap map = closedCavityMap();
        map.rebuildSummariesFromPages();
        SealEngine e = engineOf(map);
        assertAuditOk(e);

        Arrays.fill((short[]) field(map, "minX"), (short) 1024);
        Arrays.fill((short[]) field(map, "maxX"), (short) -1);
        Arrays.fill((short[]) field(map, "minY"), (short) 1024);
        Arrays.fill((short[]) field(map, "maxY"), (short) -1);
        Arrays.fill((short[]) field(map, "minZ"), (short) 1024);
        Arrays.fill((short[]) field(map, "maxZ"), (short) -1);

        // With empty summaries the derived map predicates are wrong; raw page bits are untouched.
        SealEngineAudit.Oracle truth = SealEngineAudit.oracle(e);
        assertEquals(27, truth.aCount);
        assertEquals(1, truth.groupCount);
        assertEquals(1, truth.sealedGroups);
        assertTrue(truth.isA(p(6, 6, 6)));
        assertFalse(truth.isOpen(truth.groupOf(p(6, 6, 6))));

        SealEngineAudit.AuditResult a = SealEngineAudit.audit(e);
        assertTrue(a.ok, () -> "audit must not depend on derived map summaries:\n" + a);
        assertEquals(0, a.missingACells, () -> a.toString());
        assertEquals(0, a.extraACells, () -> a.toString());
        assertEquals(27, a.oracleACount);
        assertEquals(27, a.engineACount);
    }

    // ------------------------------------------------------------------
    // deliberately corrupted engine state / bypassed index
    // ------------------------------------------------------------------

    @Test
    void tamperedOpenFlagIsDetectedForSealedAndOpenGroups() throws Exception {
        // Sealed group: corrupt its valid SEALED cache into OPEN.
        SealEngine sealed = closedCavityEngine();
        int sg = sealed.groupIds().get(0);
        assertFalse(sealed.isOpen(sg));
        boolean[] valid = (boolean[]) field(sealed, "openValid");
        boolean[] flag = (boolean[]) field(sealed, "openFlag");
        assertTrue(valid[sg], "baseline group must have a valid cached verdict");
        assertFalse(flag[sg]);
        flag[sg] = true;

        SealEngineAudit.AuditResult sa = SealEngineAudit.audit(sealed);
        assertFalse(sa.ok, () -> "corrupted openFlag must be caught:\n" + sa);
        assertTrue(sa.cachedVerdictMismatches >= 1, () -> sa.toString());
        assertTrue(sa.verdictMismatches >= 1, () -> sa.toString());
        assertTrue(sa.problems.stream().anyMatch(s -> s.contains("openFlag")), () -> sa.toString());

        // Open group: corrupt its valid OPEN cache into SEALED.
        SealEngine open = openGroupEngine();
        int og = open.groupIds().get(0);
        assertTrue(open.isOpen(og));
        boolean[] valid2 = (boolean[]) field(open, "openValid");
        boolean[] flag2 = (boolean[]) field(open, "openFlag");
        assertTrue(valid2[og]);
        assertTrue(flag2[og]);
        flag2[og] = false;

        SealEngineAudit.AuditResult oa = SealEngineAudit.audit(open);
        assertFalse(oa.ok, () -> "corrupted openFlag must be caught:\n" + oa);
        assertTrue(oa.cachedVerdictMismatches >= 1, () -> oa.toString());
        assertTrue(oa.verdictMismatches >= 1, () -> oa.toString());
        assertTrue(oa.problems.stream().anyMatch(s -> s.contains("openFlag")), () -> oa.toString());
    }

    @Test
    void tamperedContributionCacheIsDetectedEvenWhileVerdictCacheStillSaysSealed() throws Exception {
        SealEngine e = closedCavityEngine();
        int g = e.groupIds().get(0);
        assertFalse(e.isOpen(g)); // caches the (correct) SEALED verdict
        AIndex idx = (AIndex) field(e, "a");
        long cell = p(6, 6, 6);
        assertTrue(idx.hasContribCache(idx.pageOf(cell)),
                "27 A cells in one page must promote to the dense c(p) cache");
        // isOpen lazily computes only some c(p) entries; setContrib works whether the slot was
        // known (0) or still unknown (-1), so the corruption does not depend on lazy state.

        // Corrupt only the c(p) cache; leave openValid/openFlag and block counters untouched.
        idx.setContrib(cell, 2);

        SealEngineAudit.AuditResult a = SealEngineAudit.audit(e);
        assertFalse(a.ok, () -> "stale c(p) cache must be caught even if isOpen still returns SEALED:\n" + a);
        assertTrue(a.contribCacheMismatches >= 1, () -> a.toString());
        assertTrue(a.problems.stream().anyMatch(s -> s.contains("c(p)")), () -> a.toString());
        // The verdict cache itself is still self-consistent, proving this came from the c(p) check.
        assertEquals(0, a.verdictMismatches, () -> a.toString());
        assertEquals(0, a.cachedVerdictMismatches, () -> a.toString());
    }

    @Test
    void directMapMutationBypassingIndexIsDetected() {
        // --- removing a barrier from the map behind the index's back: A must shrink ---
        BinaryStarMap map = new BinaryStarMap(16, 16, 16);
        map.resetAllBarrier();
        map.setBarrier(1, 5, 5, false); // single star-closed cell
        map.rebuildSummariesFromPages();
        SealEngine e = engineOf(map);
        SealEngineAudit.AuditResult base = assertAuditOk(e);
        assertEquals(1, base.oracleACount);
        assertTrue(base.oracle.isA(p(1, 5, 5)));

        map.setBarrier(0, 5, 5, false); // direct map write: bypasses applyChanges and AIndex
        SealEngineAudit.AuditResult afterRemove = SealEngineAudit.audit(e);
        assertFalse(afterRemove.ok, () -> "direct map edit must be detected:\n" + afterRemove);
        assertEquals(0, afterRemove.oracleACount);
        assertEquals(1, afterRemove.engineACount);
        assertTrue(afterRemove.extraACells >= 1, () -> afterRemove.toString());
        assertTrue(afterRemove.extraEngineGroups >= 1, () -> afterRemove.toString());
        assertFalse(afterRemove.currentPartitionEqual, () -> afterRemove.toString());
        assertTrue(afterRemove.verdictMismatches >= 1 || afterRemove.cachedVerdictMismatches >= 1,
                () -> "oracle should also see that the old A cell is now OPEN:\n" + afterRemove);

        // --- adding passable cells directly to the map: A must grow ---
        BinaryStarMap map2 = new BinaryStarMap(16, 16, 16);
        map2.resetAllBarrier();
        SealEngine e2 = engineOf(map2);
        assertAuditOk(e2);

        carve(map2, 5, 5, 5, 3, 3, 3); // direct map writes, no rebuildIndexFromMap/applyChanges
        map2.rebuildSummariesFromPages();

        SealEngineAudit.AuditResult afterAdd = SealEngineAudit.audit(e2);
        assertFalse(afterAdd.ok, () -> "direct map edit adding A must be detected:\n" + afterAdd);
        assertEquals(27, afterAdd.oracleACount);
        assertEquals(0, afterAdd.engineACount);
        assertEquals(27, afterAdd.missingACells);
        assertTrue(afterAdd.missingOracleGroups >= 1, () -> afterAdd.toString());
        assertFalse(afterAdd.currentPartitionEqual, () -> afterAdd.toString());
    }
}
