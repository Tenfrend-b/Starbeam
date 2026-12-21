package dev.starbeam.platform.command;

import dev.starbeam.engine.SealEngine;
import dev.starbeam.platform.PlatformRegion;
import dev.starbeam.platform.PlatformService;
import dev.starbeam.platform.api.BlockKinds;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;

/**
 * In-world functional self-test (world edits → engine batches → assertions), the loader-neutral port
 * of Paper's {@code SelfTest}. It exercises the same edit/notify/runtime path used by commands and
 * the event bridge through the active region's adapter {@link dev.starbeam.platform.api.PlatformWorldEditor}:
 * clean area → room5 (A=27, one SEALED group) → break wall (A=24, OPEN, 3 passable boundary cells)
 * → repair → two rooms (A=18, 2 SEALED groups) → door (A=19, one merged group) → S1 (A=1, OPEN) →
 * cleanup (A=0). Each step is also checked with {@code engine.verify()} and the BFS partition oracle.
 *
 * <p>Run via {@code /starbeam selftest}. The test modifies the test area around the region's test
 * centre (default region centre ±8) and cleans it at the end; use a staging region. Requires a
 * writable world ({@code PlatformWorldEditor}).</p>
 */
public final class PlatformSelfTest {
    private final PlatformService service;
    private final List<String> lines = new ArrayList<>();
    private PlatformRegion region;
    private int pass;
    private int fail;
    private int baseA;
    private int baseGroups;
    private int cx;
    private int cy;
    private int cz;

    public PlatformSelfTest(PlatformService service) {
        if (service == null) {
            throw new IllegalArgumentException("service");
        }
        this.service = service;
    }

    public List<String> run() {
        return run(service.config().defaultWorld());
    }

    /** Runs against the test region of the given world (or the primary region). */
    public List<String> run(String world) {
        lines.clear();
        pass = 0;
        fail = 0;
        region = service.testRegion(world);
        if (region == null) {
            lines.add("SELFTEST FAIL no region binding for world " + world);
            return lines;
        }
        String w = region.worldName();
        if (!region.isLoaded()) {
            String res = service.loadRegion(region.id());
            if (!region.isLoaded()) {
                lines.add("SELFTEST FAIL region " + region.id() + " could not be loaded: " + res);
                return lines;
            }
        }
        if (!region.isWritable()) {
            lines.add("SELFTEST FAIL region " + region.id()
                    + " is not writable (adapter world must implement PlatformWorldEditor)");
            return lines;
        }
        cx = region.spec().testX();
        cy = region.spec().testY();
        cz = region.spec().testZ();
        try {
            service.flushNow(10000L);
        } catch (Throwable ignored) {
        }

        section("clean");
        try {
            // Clean the test cube FIRST, then take the baseline. Any structure left in the test area
            // by an earlier build/selftest is removed by the clean step and therefore excluded from
            // baseA/baseGroups, so selftest is repeatable even when the test centre already has A.
            region.clearArea(cx, cy, cz, 8);
            SealEngine e = region.engine();
            baseA = e.aCount();
            baseGroups = e.groupIds().size();
            lines.add("Starbeam in-world self-test at " + cx + "," + cy + "," + cz + " region=" + region.id()
                    + " (baseline after clean: A=" + baseA + " groups=" + baseGroups + "; test-area delta assertions)");
            expectA(0, "empty test area");
            expectGroups(0, "empty test area");
            pass("clean area has no test-area A/groups");
        } catch (Throwable t) {
            fail("clean", t);
        }

        section("room5");
        try {
            region.buildRoom5(cx, cy, cz);
            expectA(27, "5^3 room");
            expectGroups(1, "5^3 room");
            expectSealed(true, "5^3 room");
            checkAudit("room5");
            pass("room5: A=27, one SEALED group");
        } catch (Throwable t) {
            fail("room5", t);
        }

        section("room5-break-wall");
        try {
            region.setSingleBlock(cx + 2, cy, cz, BlockKinds.AIR);
            expectA(24, "5^3 room with wall hole");
            expectGroups(1, "5^3 room with wall hole");
            expectSealed(false, "5^3 room with wall hole");
            List<Integer> area = testAreaGroups();
            SealEngine.Boundary b = region.engine().boundaryOf(area.get(0));
            check(b.passable == 3, "broken room should have 3 PASSABLE B cells, got " + b.passable);
            check(b.barrier == 52, "broken room should have 52 BARRIER B cells, got " + b.barrier);
            checkAudit("room5-break-wall");
            pass("room5 break: A=24, OPEN, 3 PASSABLE boundary cells (shadow column)");
        } catch (Throwable t) {
            fail("room5-break-wall", t);
        }

        section("room5-repair");
        try {
            region.setSingleBlock(cx + 2, cy, cz, BlockKinds.STONE);
            expectA(27, "repaired room");
            expectGroups(1, "repaired room");
            expectSealed(true, "repaired room");
            checkAudit("room5-repair");
            pass("room5 repair: A=27, SEALED again");
        } catch (Throwable t) {
            fail("room5-repair", t);
        }

        section("two-rooms");
        try {
            region.buildTwoRooms(cx, cy, cz);
            expectA(18, "two rooms");
            expectGroups(2, "two rooms");
            expectSealed(true, "two rooms");
            checkAudit("two-rooms");
            pass("two rooms: A=18, 2 SEALED groups");
        } catch (Throwable t) {
            fail("two-rooms", t);
        }

        section("two-rooms-door");
        try {
            region.setSingleBlock(cx, cy, cz, BlockKinds.AIR);
            expectA(19, "door opening");
            expectGroups(1, "door opening");
            checkAudit("two-rooms-door");
            pass("door: A=19 and the two rooms merge into one group");
        } catch (Throwable t) {
            fail("two-rooms-door", t);
        }

        section("s1-open");
        try {
            region.buildS1(cx, cy, cz);
            expectA(1, "S1 six distant barriers");
            expectGroups(1, "S1 six distant barriers");
            expectSealed(false, "S1 six distant barriers");
            checkAudit("s1-open");
            pass("S1: A=1, OPEN with six PASSABLE neighbours; Column=63 is not SEALED");
        } catch (Throwable t) {
            fail("s1-open", t);
        }

        section("cleanup");
        try {
            region.clearArea(cx, cy, cz, 8);
            expectA(0, "cleanup");
            pass("cleanup: A=0");
        } catch (Throwable t) {
            fail("cleanup", t);
        }
        lines.add("SELFTEST " + (fail == 0 ? "PASS" : "FAIL") + " passed=" + pass + " failed=" + fail
                + " region=" + region.id());
        return new ArrayList<>(lines);
    }

    private void section(String s) {
        lines.add("-- " + s);
    }

    private void pass(String s) {
        pass++;
        lines.add("  PASS " + s);
    }

    private void fail(String s, Throwable t) {
        fail++;
        lines.add("  FAIL " + s + ": " + t);
    }

    private static void check(boolean cond, String msg) {
        if (!cond) {
            throw new AssertionError(msg);
        }
    }

    private void expectA(int n, String what) {
        int actual = region.engine().aCount();
        check(actual == baseA + n, what + ": A=" + actual + " expected baseline " + baseA + " + " + n);
    }

    private void expectGroups(int n, String what) {
        int actual = region.engine().groupIds().size();
        check(actual == baseGroups + n, what + ": groups=" + actual + " expected baseline " + baseGroups
                + " + " + n);
        int area = testAreaGroups().size();
        check(area == n, what + ": test-area groups=" + area + " expected " + n);
    }

    private void expectSealed(boolean sealed, String what) {
        List<Integer> area = testAreaGroups();
        check(!area.isEmpty() || sealed, what + ": expected test-area groups");
        for (int g : area) {
            boolean open = region.engine().isOpen(g);
            check(open != sealed, what + ": group g" + g + " open=" + open + " expected sealed=" + sealed);
        }
    }

    /** Groups with at least one member cell in the cleaned test cube (radius 8 around the test centre). */
    private List<Integer> testAreaGroups() {
        List<Integer> out = new ArrayList<>();
        SealEngine e = region.engine();
        int ox = region.spec().originX();
        int oy = region.spec().originY();
        int oz = region.spec().originZ();
        for (int g : e.groupIds()) {
            boolean[] inArea = {false};
            e.forEachMember(g, p -> {
                int wx = dev.starbeam.engine.BinaryStarMap.px(p) + ox;
                int wy = dev.starbeam.engine.BinaryStarMap.py(p) + oy;
                int wz = dev.starbeam.engine.BinaryStarMap.pz(p) + oz;
                if (Math.abs(wx - cx) <= 8 && Math.abs(wy - cy) <= 8 && Math.abs(wz - cz) <= 8) {
                    inArea[0] = true;
                    return false;
                }
                return true;
            });
            if (inArea[0]) {
                out.add(g);
            }
        }
        return out;
    }

    private void checkAudit(String step) {
        SealEngine e = region.engine();
        SealEngine.Verification v = e.verify();
        check(v.ok, step + ": verify failed: " + v);
        long[] cur = e.currentPartition();
        long[] oracle = e.oraclePartition();
        check(Arrays.equals(cur, oracle), step + ": partition differs from BFS oracle");
    }
}
