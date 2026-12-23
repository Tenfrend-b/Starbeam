package dev.starbeam.engine;

import dev.starbeam.engine.SealEngine.EngineChange;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Locale;

/**
 * Auxiliary audit for IsOpenSplitBench.
 *
 * <p>{@code --mode boundary}: rebuild representative shell200 states and compare the real cold
 * {@code isOpen} sweep with a full {@code boundaryOf} materialisation; prints timings, B sizes and
 * passable counts. This quantifies the difference between "actual isOpen call" and "materialise
 * B_G first", which are distinct paths in the current engine (the former does not build B).</p>
 *
 * <p>{@code --mode shell64}: replay the complete shell64 per-block build + reverse destroy and
 * cross-check every {@code isOpen(g)} result against {@code boundaryOf(g).passable > 0}, i.e. an
 * oracle path independent of the per-cell c(p) cache. Also records A/groups and runs verify().</p>
 */
public final class OpenAudit {
    static Round2Bench.Shape shape(String name) {
        Round2Bench.Geom g = Round2Bench.buildGeoms().stream().filter(x -> x.name.equals(name)).findFirst().orElseThrow();
        return Round2Bench.fromGeom(g);
    }

    static void buildWall(SealEngine e, Round2Bench.Shape sh) {
        List<EngineChange> all = new ArrayList<>(sh.wall.length);
        for (int wc : sh.wall) all.add(IsOpenSplitBench.change(sh, wc, true));
        e.applyChanges(all);
    }

    static SealEngine state(String state, Round2Bench.Shape sh) {
        SealEngine e = Round2Bench.baselineEngine(sh);
        int c = sh.interiorCell, b = sh.breakCell, d = sh.door;
        switch (state) {
            case "baseline":
                break;
            case "interior_put":
                e.applyChanges(List.of(IsOpenSplitBench.change(sh, c, true)));
                break;
            case "interior_remove":
                e.applyChanges(List.of(IsOpenSplitBench.change(sh, c, true)));
                e.applyChanges(List.of(IsOpenSplitBench.change(sh, c, false)));
                break;
            case "shadow_break":
                e.applyChanges(List.of(IsOpenSplitBench.change(sh, b, false)));
                break;
            case "shadow_repair":
                e.applyChanges(List.of(IsOpenSplitBench.change(sh, b, false)));
                e.applyChanges(List.of(IsOpenSplitBench.change(sh, b, true)));
                break;
            case "door_open":
                buildWall(e, sh);
                e.applyChanges(List.of(IsOpenSplitBench.change(sh, d, false)));
                break;
            case "door_close":
                buildWall(e, sh);
                e.applyChanges(List.of(IsOpenSplitBench.change(sh, d, false)));
                e.applyChanges(List.of(IsOpenSplitBench.change(sh, d, true)));
                break;
            case "wall_build":
                buildWall(e, sh);
                break;
            case "wall_break":
                buildWall(e, sh);
                List<EngineChange> all = new ArrayList<>(sh.wall.length);
                for (int wc : sh.wall) all.add(IsOpenSplitBench.change(sh, wc, false));
                e.applyChanges(all);
                break;
            default:
                throw new IllegalArgumentException(state);
        }
        return e;
    }

    static void boundaryMode() {
        Round2Bench.Shape sh = shape("shell200");
        String[] states = {"baseline", "interior_put", "interior_remove", "shadow_break", "shadow_repair",
                "door_open", "door_close", "wall_build", "wall_break"};
        int reps = 3;
        System.out.println("state,rep,groups,A,B,passable,isopen_cold_ms,boundary_ms,isopen_result,oracle_match");
        for (String st : states) {
            long[] io = new long[reps], bo = new long[reps];
            int lastGroups = 0, lastB = 0, lastPass = 0, lastA = 0;
            boolean allMatch = true;
            for (int r = 0; r < reps; r++) {
                SealEngine e = state(st, sh);
                List<Integer> gs = e.groupIds();
                boolean[] open = new boolean[gs.size()];
                long t0 = System.nanoTime();
                int openCount = 0;
                for (int i = 0; i < gs.size(); i++) {
                    open[i] = e.isOpen(gs.get(i));
                    if (open[i]) openCount++;
                }
                long t1 = System.nanoTime();
                int bsize = 0, passable = 0;
                boolean rowMatch = true;
                for (int i = 0; i < gs.size(); i++) {
                    SealEngine.Boundary b = e.boundaryOf(gs.get(i));
                    bsize += b.size;
                    passable += b.passable;
                    if (open[i] != (b.passable > 0)) {
                        allMatch = false;
                        rowMatch = false;
                    }
                }
                long t2 = System.nanoTime();
                io[r] = t1 - t0;
                bo[r] = t2 - t1;
                lastGroups = gs.size();
                lastA = e.aCount();
                lastB = bsize;
                lastPass = passable;
                System.out.printf(Locale.ROOT, "%s,%d,%d,%d,%d,%d,%.3f,%.3f,%s,%s%n",
                        st, r, gs.size(), lastA, bsize, passable, io[r] / 1e6, bo[r] / 1e6,
                        openCount > 0 ? "OPEN" : "SEALED", rowMatch);
            }
            Arrays.sort(io);
            Arrays.sort(bo);
            System.out.printf(Locale.ROOT, "SUMMARY %s reps=%d groups=%d A=%d B=%d passable=%d isopen_cold_p50=%.3fms boundary_p50=%.3fms oracle_all_match=%s%n",
                    st, reps, lastGroups, lastA, lastB, lastPass, io[reps / 2] / 1e6, bo[reps / 2] / 1e6, allMatch);
        }
    }

    static void shell64Mode() {
        Round2Bench.Shape sh = shape("shell64");
        BinaryStarMap m = new BinaryStarMap(sh.sx, sh.sy, sh.sz);
        m.resetAllPassable();
        SealEngine e = new SealEngine(m);
        e.rebuildIndexFromMap();
        long totalStates = 0, totalCalls = 0, mismatches = 0, openStates = 0;
        long tStart = System.nanoTime();
        int total = sh.barriers.length;
        for (int k = 0; k < total; k++) {
            e.applyChanges(List.of(IsOpenSplitBench.change(sh, sh.barriers[k], true)));
            List<Integer> gs = e.groupIds();
            if (!gs.isEmpty()) totalStates++;
            boolean anyOpen = false;
            for (int g : gs) {
                boolean isOpen = e.isOpen(g);
                boolean oracle = e.boundaryOf(g).passable > 0;
                totalCalls++;
                if (isOpen != oracle) {
                    mismatches++;
                    if (mismatches <= 10) System.out.printf("MISMATCH build step=%d group=%d isOpen=%s oracle=%s%n", k, g, isOpen, oracle);
                }
                if (isOpen) anyOpen = true;
            }
            if (anyOpen) openStates++;
            if (k > 0 && k % 5000 == 0) System.out.printf("[%s] build audit %d/%d states=%d calls=%d mismatches=%d elapsed=%.1fs%n",
                    IsOpenSplitBench.ts(), k, total, totalStates, totalCalls, mismatches, (System.nanoTime() - tStart) / 1e9);
        }
        SealEngine.Verification vb = e.verify();
        System.out.printf("SHELL64 build: steps=%d statesWithGroups=%d openStates=%d boundaryCalls=%d mismatches=%d verify=%s A=%d groups=%d elapsed=%.1fs%n",
                total, totalStates, openStates, totalCalls, mismatches, vb.ok, e.aCount(), e.activeGroups(), (System.nanoTime() - tStart) / 1e9);
        long tD = System.nanoTime();
        for (int k = total - 1; k >= 0; k--) {
            e.applyChanges(List.of(IsOpenSplitBench.change(sh, sh.barriers[k], false)));
            List<Integer> gs = e.groupIds();
            if (!gs.isEmpty()) totalStates++;
            boolean anyOpen = false;
            for (int g : gs) {
                boolean isOpen = e.isOpen(g);
                boolean oracle = e.boundaryOf(g).passable > 0;
                totalCalls++;
                if (isOpen != oracle) {
                    mismatches++;
                    if (mismatches <= 10) System.out.printf("MISMATCH destroy step=%d group=%d isOpen=%s oracle=%s%n", k, g, isOpen, oracle);
                }
                if (isOpen) anyOpen = true;
            }
            if (anyOpen) openStates++;
            int done = total - k;
            if (done > 0 && done % 5000 == 0) System.out.printf("[%s] destroy audit %d/%d states=%d calls=%d mismatches=%d elapsed=%.1fs%n",
                    IsOpenSplitBench.ts(), done, total, totalStates, totalCalls, mismatches, (System.nanoTime() - tD) / 1e9);
        }
        SealEngine.Verification vd = e.verify();
        System.out.printf("SHELL64 destroy: statesTotal=%d openStates=%d boundaryCalls=%d mismatches=%d verify=%s A=%d groups=%d elapsed=%.1fs%n",
                totalStates, openStates, totalCalls, mismatches, vd.ok, e.aCount(), e.activeGroups(), (System.nanoTime() - tStart) / 1e9);
        if (mismatches != 0 || !vb.ok || !vd.ok) System.exit(2);
    }

    public static void main(String[] args) {
        String mode = "";
        for (int i = 0; i < args.length; i++) if ("--mode".equals(args[i])) mode = args[++i];
        Round2Bench.warmup();
        if ("boundary".equals(mode)) boundaryMode();
        else if ("shell64".equals(mode)) shell64Mode();
        else throw new IllegalArgumentException("--mode boundary|shell64");
    }
}
