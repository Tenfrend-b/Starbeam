package dev.starbeam.paper;

import dev.starbeam.engine.SealEngine;
import org.bukkit.Material;

import java.util.ArrayList;
import java.util.List;

/**
 * In-world functional self-test (world edits -> event-equivalent engine batches -> assertions).
 * It exercises the same batch/engine path used by commands and the event bridge.
 */
public final class SelfTest {
    private final StarbeamService service;
    private final List<String> lines = new ArrayList<>();
    private int pass;
    private int fail;
    private int baseA;
    private int baseGroups;
    private int baseRevision;

    public SelfTest(StarbeamService service) {
        this.service = service;
    }

    public List<String> run() {
        int cx = service.testX();
        int cy = service.testY();
        int cz = service.testZ();
        baseA = service.engine().aCount();
        baseGroups = service.engine().groupIds().size();
        service.awaitQuiescent(5000);
        baseA = service.engine().aCount();
        baseGroups = service.engine().groupIds().size();
        lines.add("Starbeam in-world self-test at " + cx + "," + cy + "," + cz + " (baseline A=" + baseA
                + " groups=" + baseGroups + "; test-area delta assertions)");
        section("clean");
        try {
            service.clearArea(cx, cy, cz, 8);
            expectA(0, "empty test area");
            expectGroups(0, "empty test area");
            pass("clean area has no test-area A/groups");
        } catch (Throwable t) {
            fail("clean", t);
        }

        section("room5");
        try {
            service.buildRoom5(cx, cy, cz);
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
            service.setSingleBlock(cx + 2, cy, cz, Material.AIR);
            expectA(24, "5^3 room with wall hole");
            expectGroups(1, "5^3 room with wall hole");
            expectSealed(false, "5^3 room with wall hole");
            SealEngine.Boundary b = service.engine().boundaryOf(testAreaGroups().get(0));
            check(b.passable == 3, "broken room should have 3 PASSABLE B cells, got " + b.passable);
            check(b.barrier == 52, "broken room should have 52 BARRIER B cells, got " + b.barrier);
            checkAudit("room5-break-wall");
            pass("room5 break: A=24, OPEN, 3 PASSABLE boundary cells (shadow column)");
        } catch (Throwable t) {
            fail("room5-break-wall", t);
        }

        section("room5-repair");
        try {
            service.setSingleBlock(cx + 2, cy, cz, Material.STONE);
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
            service.buildTwoRooms(cx, cy, cz);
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
            service.setSingleBlock(cx, cy, cz, Material.AIR);
            // Opening the wall centre creates a new A cell that bridges both rooms.
            expectA(19, "door opening");
            expectGroups(1, "door opening");
            checkAudit("two-rooms-door");
            pass("door: A=19 and the two rooms merge into one group");
        } catch (Throwable t) {
            fail("two-rooms-door", t);
        }

        section("s1-open");
        try {
            service.buildS1(cx, cy, cz);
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
            service.clearArea(cx, cy, cz, 8);
            expectA(0, "cleanup");
            pass("cleanup: A=0");
        } catch (Throwable t) {
            fail("cleanup", t);
        }
        lines.add("SELFTEST " + (fail == 0 ? "PASS" : "FAIL") + " passed=" + pass + " failed=" + fail);
        return lines;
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

    private void check(boolean cond, String msg) {
        if (!cond) {
            throw new AssertionError(msg);
        }
    }

    private void expectA(int n, String what) {
        int actual = service.engine().aCount();
        check(actual == baseA + n, what + ": A=" + actual + " expected baseline " + baseA + " + " + n);
    }

    private void expectGroups(int n, String what) {
        int actual = service.engine().groupIds().size();
        check(actual == baseGroups + n, what + ": groups=" + actual + " expected baseline " + baseGroups + " + " + n);
        int area = testAreaGroups().size();
        check(area == n, what + ": test-area groups=" + area + " expected " + n);
    }

    private void expectSealed(boolean sealed, String what) {
        java.util.List<Integer> area = testAreaGroups();
        check(!area.isEmpty() || sealed, what + ": expected test-area groups");
        for (int g : area) {
            boolean open = service.engine().isOpen(g);
            check(open != sealed, what + ": group g" + g + " open=" + open + " expected sealed=" + sealed);
        }
    }

    /**
     * Groups with at least one member cell in the cleaned test cube (radius 8 around the test
     * centre; every test structure is built inside radius 5 of it). Starbeam 1.1 is tree-free:
     * there is no root to test, so membership is the criterion. The cube is fully cleared by the
     * test setup, so baseline island groups cannot have cells inside it.
     */
    private java.util.List<Integer> testAreaGroups() {
        java.util.List<Integer> out = new ArrayList<>();
        int cx = service.testX(), cy = service.testY(), cz = service.testZ();
        for (int g : service.engine().groupIds()) {
            boolean[] inArea = {false};
            service.engine().forEachMember(g, p -> {
                int[] w = service.worldOf(p);
                if (Math.abs(w[0] - cx) <= 8 && Math.abs(w[1] - cy) <= 8 && Math.abs(w[2] - cz) <= 8) {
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
        SealEngine.Verification v = service.engine().verify();
        check(v.ok, step + ": verify failed: " + v);
        long[] cur = service.engine().currentPartition();
        long[] oracle = service.engine().oraclePartition();
        check(java.util.Arrays.equals(cur, oracle), step + ": partition differs from BFS oracle");
    }
}
