package dev.starbeam.engine;

import dev.starbeam.engine.SealEngine.EngineChange;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;

/** Control: the old apply-only flow (no isOpen queries) for the six README rows + wall perblock build. */
public final class ApplyControl {
    static long p50(long[] v) { long[] c = v.clone(); Arrays.sort(c); return c[c.length / 2]; }
    static long p95(long[] v) { long[] c = v.clone(); Arrays.sort(c); return c[(int) Math.ceil(0.95 * c.length) - 1]; }
    static long sum(long[] v) { long s = 0; for (long x : v) s += x; return s; }
    static Round2Bench.Shape shape(String name) {
        Round2Bench.Geom g = Round2Bench.buildGeoms().stream().filter(x -> x.name.equals(name)).findFirst().orElseThrow();
        return Round2Bench.fromGeom(g);
    }
    static long ap(SealEngine e, Round2Bench.Shape sh, int cell, boolean barrier) {
        long t = System.nanoTime();
        e.applyChanges(List.of(barrier
                ? EngineChange.barrier(Round2Bench.xof(sh, cell), Round2Bench.yof(sh, cell), Round2Bench.zof(sh, cell))
                : EngineChange.passable(Round2Bench.xof(sh, cell), Round2Bench.yof(sh, cell), Round2Bench.zof(sh, cell))));
        return System.nanoTime() - t;
    }
    static void report(String op, String label, long[] v) {
        if (v == null || v.length == 0) return;
        System.out.printf("%s %s n=%d p50=%.4f p95=%.4f p99=%.4f total=%.3f ms%n",
                op, label, v.length, p50(v) / 1e6, p95(v) / 1e6, v[(int) Math.ceil(0.99 * v.length) - 1] / 1e6, sum(v) / 1e6);
    }
    public static void main(String[] args) {
        Round2Bench.warmup();
        Round2Bench.Shape sh = shape("shell200");
        int c = sh.interiorCell, b = sh.breakCell, d = sh.door;
        // interior: old apply-only flow, 300 unrecorded cycles then fresh baseline
        SealEngine e = Round2Bench.baselineEngine(sh);
        for (int i = 0; i < 300; i++) { ap(e, sh, c, true); ap(e, sh, c, false); }
        e = Round2Bench.baselineEngine(sh);
        long[] put = new long[1000], rem = new long[1000];
        for (int i = 0; i < 1000; i++) { put[i] = ap(e, sh, c, true); rem[i] = ap(e, sh, c, false); }
        report("interior_put", "A-1", put); report("interior_remove", "A+1", rem);
        // shadow
        e = Round2Bench.baselineEngine(sh);
        for (int i = 0; i < 300; i++) { ap(e, sh, b, false); ap(e, sh, b, true); }
        e = Round2Bench.baselineEngine(sh);
        long[] brk = new long[1000], rep = new long[1000];
        for (int i = 0; i < 1000; i++) { brk[i] = ap(e, sh, b, false); rep[i] = ap(e, sh, b, true); }
        report("shadow_break", "A-", brk); report("shadow_repair", "A+", rep);
        // door
        e = Round2Bench.baselineEngine(sh);
        List<EngineChange> wall = new ArrayList<>();
        for (int wc : sh.wall) wall.add(EngineChange.barrier(Round2Bench.xof(sh, wc), Round2Bench.yof(sh, wc), Round2Bench.zof(sh, wc)));
        e.applyChanges(wall);
        for (int i = 0; i < 300; i++) { ap(e, sh, d, false); ap(e, sh, d, true); }
        e = Round2Bench.baselineEngine(sh);
        e.applyChanges(wall);
        long[] open = new long[1000], close = new long[1000];
        for (int i = 0; i < 1000; i++) { open[i] = ap(e, sh, d, false); close[i] = ap(e, sh, d, true); }
        report("door_open", "A+", open); report("door_close", "A-", close);
        // wall perblock build only, no isOpen
        e = Round2Bench.baselineEngine(sh);
        long w0 = System.nanoTime();
        for (int wc : sh.wall) ap(e, sh, wc, true);
        System.out.printf("wall_perblock_build n=%d total=%.3f ms%n", sh.wall.length, (System.nanoTime() - w0) / 1e6);
        // wall batch build & break no isOpen
        long[] bb = new long[30], bk = new long[30];
        e = Round2Bench.baselineEngine(sh);
        for (int i = 0; i < 33; i++) {
            long t0 = System.nanoTime(); e.applyChanges(wall); long v = System.nanoTime() - t0;
            if (i >= 3) bb[i - 3] = v;
            List<EngineChange> off = new ArrayList<>();
            for (int wc : sh.wall) off.add(EngineChange.passable(Round2Bench.xof(sh, wc), Round2Bench.yof(sh, wc), Round2Bench.zof(sh, wc)));
            t0 = System.nanoTime(); e.applyChanges(off); v = System.nanoTime() - t0;
            if (i >= 3) bk[i - 3] = v;
        }
        report("wall_batch_build", "batch", bb); report("wall_batch_break", "batch", bk);
    }
}
