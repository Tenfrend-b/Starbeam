package bench;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * One (geometry-specific) workload instance. Edit lists are immutable after construction.
 * All edit coordinates are domain/global coordinates.
 */
final class Scenario {
    final String name;
    final String param;
    final boolean baseline;
    final int ticks;
    final List<List<Edit>> edits;
    final int totalEdits;
    final int effectiveK;
    final int topSkinCount;
    final String note;

    Scenario(String name, String param, boolean baseline, int ticks, List<List<Edit>> edits,
             int effectiveK, int topSkinCount, String note) {
        this.name = name;
        this.param = param;
        this.baseline = baseline;
        this.ticks = ticks;
        this.edits = edits;
        this.effectiveK = effectiveK;
        this.topSkinCount = topSkinCount;
        this.note = note == null ? "" : note;
        int n = 0;
        for (List<Edit> l : edits) n += l.size();
        this.totalEdits = n;
    }

    static Scenario baseline() {
        return new Scenario("baseline", "", true, 0, List.of(), 0, 0, "initial index build / first full scan");
    }

    static Scenario idle() {
        return new Scenario("idle_1s", "", false, 20, emptyEdits(20), 0, 0, "20 idle ticks, no edits");
    }

    static Scenario toggle(Geometry g) {
        int T = isLarge(g) ? 20 : 100;
        List<List<Edit>> e = new ArrayList<>(T);
        for (int t = 0; t < T; t++) {
            boolean remove = (t % 2 == 0);
            e.add(List.of(Edit.toggleTo(g.topCenterX, g.topCenterY, g.topCenterZ, !remove)));
        }
        return new Scenario("toggle_1", "", false, T, e, 0, 0,
                "top-centre skin cell: remove on even ticks, restore on odd ticks; " + T + " ticks");
    }

    static List<Scenario> rateSweep(Geometry g, int[] rs) {
        List<Scenario> out = new ArrayList<>();
        int count = g.topSkin.length;
        for (int r : rs) {
            if (r > count) {
                out.add(new Scenario("rate_sweep", "r=" + r, false, 20, emptyEdits(20), 0, count,
                        "SKIPPED: r=" + r + " > top-facing skin cells " + count));
                continue;
            }
            // baseline: every top skin cell is a BARRIER (true); each visit toggles it
            boolean[] state = new boolean[count];
            java.util.Arrays.fill(state, true);
            List<List<Edit>> e = new ArrayList<>(20);
            for (int t = 0; t < 20; t++) {
                List<Edit> row = new ArrayList<>(r);
                for (int j = 0; j < r; j++) {
                    int index = (t * r + j) % count;
                    state[index] = !state[index];
                    int i = g.topSkin[index];
                    row.add(Edit.toggleTo(g.px(i), g.py(i), g.pz(i), state[index]));
                }
                e.add(row);
            }
            out.add(new Scenario("rate_sweep", "r=" + r, false, 20, e, 0, count,
                    "r=" + r + " distinct top skin cells toggled per tick; 20 ticks; topSkin=" + count));
        }
        return out;
    }

    static List<Scenario> batchWall(Geometry g, int[] ks) {
        List<Scenario> out = new ArrayList<>();
        int count = g.topSkin.length;
        for (int k : ks) {
            int keff = Math.min(k, count);
            List<List<Edit>> e = new ArrayList<>(6);
            for (int cycle = 0; cycle < 3; cycle++) {
                List<Edit> remove = new ArrayList<>(keff);
                for (int i = 0; i < keff; i++) {
                    int idx = g.topSkin[i];
                    remove.add(Edit.toggleTo(g.px(idx), g.py(idx), g.pz(idx), false));
                }
                e.add(remove);
                List<Edit> restore = new ArrayList<>(keff);
                for (int i = 0; i < keff; i++) {
                    int idx = g.topSkin[i];
                    restore.add(Edit.toggleTo(g.px(idx), g.py(idx), g.pz(idx), true));
                }
                e.add(restore);
            }
            out.add(new Scenario("batch_wall", "K=" + k, false, 6, e, keff, count,
                    "K=" + k + " (effective " + keff + " of " + count + " top skin cells): remove batch on even ticks, restore on odd ticks, 3 cycles (6 ticks)"));
        }
        return out;
    }

    static List<Scenario> batchSameClass(Geometry g, int[] ks) {
        List<Scenario> out = new ArrayList<>();
        for (int k : ks) {
            int nPass = Math.min((k + 1) / 2, g.passableInteriorCells.length);
            int nBar = Math.min(k / 2, g.barrierCells.length);
            // if one half is short, try to fill from the other side up to K
            if (nPass + nBar < k) {
                nPass = Math.min(g.passableInteriorCells.length, k - nBar);
            }
            if (nPass + nBar < k) {
                nBar = Math.min(g.barrierCells.length, k - nPass);
            }
            List<Edit> row = new ArrayList<>(nPass + nBar);
            for (int i = 0; i < nPass; i++) {
                int idx = g.passableInteriorCells[i];
                row.add(Edit.sameClass(g.px(idx), g.py(idx), g.pz(idx), false));
            }
            for (int i = 0; i < nBar; i++) {
                int idx = g.barrierCells[i];
                row.add(Edit.sameClass(g.px(idx), g.py(idx), g.pz(idx), true));
            }
            List<List<Edit>> e = new ArrayList<>(1);
            e.add(row);
            int keff = row.size();
            out.add(new Scenario("batch_same_class", "K=" + k, false, 1, e, keff, 0,
                    "K=" + k + " same-class edits in one tick: " + nPass + " PASSABLE->PASSABLE + " + nBar
                            + " BARRIER->BARRIER (effective " + keff + "); barrier bitmap unchanged"));
        }
        return out;
    }

    static Scenario dumbbellPlug(Geometry g) {
        if (g.plugCount == 0) return null;
        List<List<Edit>> e = new ArrayList<>(40);
        for (int t = 0; t < 40; t++) {
            boolean remove = (t % 2 == 0);
            List<Edit> row = new ArrayList<>(g.plugCount);
            for (int j = 0; j < g.plugCount; j++) {
                row.add(Edit.toggleTo(g.plugCoords[j * 3], g.plugCoords[j * 3 + 1], g.plugCoords[j * 3 + 2], !remove));
            }
            e.add(row);
        }
        return new Scenario("dumbbell_plug", "20cycles", false, 40, e, g.plugCount, 0,
                "all 9 plug cells removed on even ticks, restored on odd ticks; 20 cycles (40 ticks)");
    }

    static List<List<Edit>> emptyEdits(int n) {
        List<List<Edit>> e = new ArrayList<>(n);
        for (int i = 0; i < n; i++) e.add(List.of());
        return e;
    }

    static boolean isLarge(Geometry g) {
        return g.interiorCount >= 32768; // box32, shell64, shell128, shell200
    }

    // ------------------------------------------------------------------
    // matrix
    // ------------------------------------------------------------------

    /**
     * @param preset "full", "quick" or "baseline-only"
     */
    static List<Scenario> forGeometry(Geometry g, String preset) {
        List<Scenario> out = new ArrayList<>();
        out.add(baseline());
        if (preset.equals("baseline-only")) return out;
        out.add(idle());
        out.add(toggle(g));
        if (preset.equals("raised")) {
            // relaxed-cap matrix: baseline, idle_1s, toggle_1, batch_wall K=256, batch_same_class K=64, dumbbell_plug
            out.addAll(batchWall(g, new int[]{256}));
            out.addAll(batchSameClass(g, new int[]{64}));
            if (g.name.equals("dumbbell")) out.add(dumbbellPlug(g));
            return out;
        }
        if (preset.equals("quick")) {
            if (g.name.equals("box10") || g.name.equals("box16") || g.name.equals("net4") || g.name.equals("dumbbell")) {
                out.addAll(rateSweep(g, new int[]{1, 64}));
                out.addAll(batchWall(g, new int[]{1, 256}));
                out.addAll(batchSameClass(g, new int[]{64}));
            }
            if (g.name.equals("dumbbell")) out.add(dumbbellPlug(g));
            return out;
        }
        // full matrix
        boolean core = g.name.equals("box10") || g.name.equals("box16") || g.name.equals("net4") || g.name.equals("dumbbell");
        boolean extreme = g.name.equals("shell128") || g.name.equals("shell200");
        if (core) {
            out.addAll(rateSweep(g, new int[]{1, 4, 16, 64}));
            out.addAll(batchWall(g, new int[]{1, 8, 64, 256}));
            out.addAll(batchSameClass(g, new int[]{64, 1024}));
        } else if (extreme) {
            out.addAll(rateSweep(g, new int[]{1, 4}));
            out.addAll(batchWall(g, new int[]{64, 256}));
            out.addAll(batchSameClass(g, new int[]{64}));
        } else if (g.name.equals("shell64")) {
            out.addAll(rateSweep(g, new int[]{1, 4}));
            out.addAll(batchWall(g, new int[]{64}));
            out.addAll(batchSameClass(g, new int[]{64}));
        }
        if (g.name.equals("dumbbell")) out.add(dumbbellPlug(g));
        return out;
    }

    /** Workload definitions exported to workloads/workloads.json. */
    static Map<String, Object> describe(Geometry g, String preset) {
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("geometry", g.name);
        m.put("preset", preset);
        List<Object> list = new ArrayList<>();
        for (Scenario s : forGeometry(g, preset)) {
            Map<String, Object> sm = new LinkedHashMap<>();
            sm.put("scenario", s.name);
            sm.put("param", s.param);
            sm.put("main_ticks", s.baseline ? -1 : s.ticks);
            sm.put("baseline_ticks", s.baseline ? "until first Northstar scan completes (cap 40; actually dynamic)" : 0);
            sm.put("edits_total", s.totalEdits);
            sm.put("edits_per_tick", editsPerTick(s));
            sm.put("effective_k", s.effectiveK);
            sm.put("top_skin_cells", g.topSkin.length);
            sm.put("note", s.note);
            list.add(sm);
        }
        m.put("workloads", list);
        return m;
    }

    private static String editsPerTick(Scenario s) {
        if (s.edits.isEmpty()) return "0";
        int min = Integer.MAX_VALUE, max = 0;
        for (List<Edit> l : s.edits) {
            min = Math.min(min, l.size());
            max = Math.max(max, l.size());
        }
        return min == max ? String.valueOf(max) : (min + ".." + max);
    }
}
