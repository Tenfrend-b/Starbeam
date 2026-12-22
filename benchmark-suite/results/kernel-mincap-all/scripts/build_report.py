#!/usr/bin/env python3
"""Build REPORT.md for results/kernel-mincap-all/ from the aggregated CSVs.

Run after analyze_mincap.py. All numeric tables are generated from the CSVs; narrative text
is fixed. Nothing here invents or edits a measurement.
"""
import csv
import os
from collections import defaultdict

HERE = os.path.dirname(os.path.abspath(__file__))
ROOT = os.path.dirname(HERE)
TAB = os.path.join(ROOT, "tables")
ENGINES = ["gc5", "northstar", "adastra", "beyondoxygen"]
EN = {"gc5": "GC5", "northstar": "Northstar", "adastra": "AdAstra", "beyondoxygen": "beyond-oxygen"}
GEOS = ["box5", "box8", "box10", "box12", "box16", "box18", "box32", "shell64", "shell128",
        "shell200", "hall_x", "hall_y", "hall_z", "sphere9", "utube", "net4", "dumbbell"]
SMALL14 = [g for g in GEOS if g not in ("shell64", "shell128", "shell200")]
SHELLS = ["shell64", "shell128", "shell200"]


def read(name):
    with open(os.path.join(TAB, name), newline="", encoding="utf-8-sig") as fh:
        return list(csv.DictReader(fh))


def read_root(name):
    with open(os.path.join(ROOT, name), newline="", encoding="utf-8") as fh:
        return list(csv.DictReader(fh))


def f(x, nd=2):
    if x in (None, ""):
        return ""
    return f"{float(x):,.{nd}f}"


def md_table(headers, rows):
    out = ["| " + " | ".join(headers) + " |", "|" + "|".join(["---"] * len(headers)) + "|"]
    for r in rows:
        out.append("| " + " | ".join(str(x).replace("|", "\\|") for x in r) + " |")
    return "\n".join(out)


def main():
    agg = read_root("mincap_all.csv")
    runs = read_root("mincap_all_runs.csv")
    base = read("baseline_17x4.csv")
    bm = read("baseline_matrix_main_ms.csv")
    ec = read("baseline_existing_compare.csv")
    em = read("edit_matrix_main_ms.csv")
    et = read("edit_matrix_total_ms.csv")
    ef = read("edit_matrix_flags.csv")
    brk = read("shell_phase_breakdown.csv")
    dbt = read("dumbbell_plug_ticks.csv")
    skips = read("skips.csv") if os.path.exists(os.path.join(TAB, "skips.csv")) else []

    A = {(r["engine"], r["geometry"], r["scenario"], r["param"]): r for r in agg}
    n_runs = len(runs)
    n_combos = len(agg)
    n_base_combos = sum(1 for r in agg if r["scenario"] == "baseline")
    n_edit_combos = n_combos - n_base_combos
    n_base_runs = sum(1 for r in runs if r["scenario"] == "baseline")
    n_edit_runs = n_runs - n_base_runs

    L = []
    W = L.append

    W("# Minimal-cap mod coverage — all 17 geometries and edit scenarios")
    W("")
    W("**Starbeam 1.1 scenario comparison · mod (`gc5`, `northstar`, `adastra`, `beyondoxygen`) minimal-cap gaps**  ")
    W("Run: 2026-12-21 18:09:22–18:47:18 (Asia/Shanghai), `benchmark-suite`, host shared with other agents. Total wall ≈ 38 min "
      "(baseline cold 4 min; edit small 0.5 min; shell64+128 6 min; baseline warm 5 min; small r5 0.5 min; shell200 "
      "northstar+adastra+gc5 15 min; shell200 beyond 5 min).  ")
    W("Data: [`mincap_all.csv`](mincap_all.csv) (one row per engine × geometry × scenario), "
      "[`mincap_all_runs.csv`](mincap_all_runs.csv) (every formal run), [`tables/`](tables/), "
      "raw logs [`raw/`](raw/), [`summary/`](summary/), [`logs/`](logs/).  ")
    W("This run did **not** touch Paper, any server, `results/kernel/`, `results/kernel-raised/`, "
      "`results/v1.1/`, or the Starbeam repo/docs. All new files live under `results/kernel-mincap-all/` "
      "(plus one additive harness helper, see §1).")
    W("")
    W(f"**Coverage:** {n_combos} engine × geometry × scenario/param combinations ({n_base_combos} baseline + "
      f"{n_edit_combos} edit), {n_runs} formal runs ({n_base_runs} baseline + {n_edit_runs} edit), plus warmups "
      "(not written to summary/raw). Every run finished; **no timeouts and no OOM**; every non-`rate_sweep` run "
      "converged (`converged=1`) and ended sealed (AdAstra has no sealed boolean: `sealed=0` by design, "
      "`completed=1` = queue ran dry). `rate_sweep` deliberately ends in the leaky parity state (see §4).")
    W("")

    # ---------------- 1. Method ----------------
    W("## 1. Method and run configuration")
    W("")
    W("### 1.1 Caps (`--caps minimal`)")
    W("")
    W("`cap = max(default, N + 4096)`, `N = geometry.interiorCount` (includes dumbbell's 9 plug cells): "
      "GC5 default 1024, Northstar 4096, AdAstra 6000, beyond-oxygen 2048; Starbeam/naive untouched (not run here). "
      "Northstar keeps 128 dequeued cells/tick, max 4096 checks/tick, 20-tick cooldown (only `maximumSealed` rises). "
      "Caps per shape are in the baseline table (§2) and in the `cap` column of `mincap_all.csv`.")
    W("")
    W("### 1.2 Harness, helper, classpath")
    W("")
    W("- Runner classes + tick protocol/timing/CSV: unchanged `bench.Main` (`harness/out`, compiled 2026-12-21 12:25) "
      "and the four mod ports (`Gc5Runner`, `NorthstarRunner`, `AdAstraRunner`, `BeyondOxygenRunner`).")
    W("- **Only new harness file:** [`harness/src/main/java/bench/MinCapExtra.java`](../../harness/src/main/java/bench/MinCapExtra.java) "
      "(compiled into `harness/out/bench/MinCapExtra.class`). Why: the existing presets only instantiate "
      "`batch_wall` / `batch_same_class` / `rate_sweep` for the four core shapes and the shells, so the 11 newly covered "
      "shapes could only get `idle_1s`/`toggle_1` via `--preset full`. `MinCapExtra` builds the scenario menu from the "
      "same package-private `Scenario.idle()/toggle()/batchWall(64,256)/batchSameClass(64)/rateSweep(1,4)/dumbbellPlug()` "
      "builders and calls **`Main.runOne(...)` unchanged** (same raw/summary/validation writers, same timing). "
      "`Main.java`, `Scenario.java`, `Caps.java`, the runners and all old results are unmodified.")
    W("- **Jars:** at run time `starbeam/starbeam-core/target` and `starbeam/starbeam-engine/target` only contained "
      "`starbeam-core-1.1.jar` / `starbeam-engine-1.1.jar` (the 1.0 jars used on 2026-12-20 were no longer present). "
      "The classpath therefore used the 1.1 jars. These runs invoke **only** the mod ports (`--engine gc5|northstar|adastra|beyondoxygen`); "
      "the Starbeam engine and `validate()` are never called (validation CSV is header-only), so the mod-port code paths are "
      "identical to the 2026-12-20/21 runs. Do not use these runs for Starbeam numbers.")
    W("- **JVM:** one engine per JVM, `-Xmx4g -XX:+UseSerialGC`, `System.gc()` between runs (default `--gc-between-runs`), "
      "`--caps minimal`, `--settle-cap 300000` for all edit runs (needed because a Northstar settle can require two full "
      "progress rounds; default 110 would truncate it at shell64/128/200).")
    W("")
    W("### 1.3 Warmups / repeats (and why the shell baselines have two passes)")
    W("")
    W(md_table(["group", "formal runs (W/R)", "runs", "note"], [
        ["baseline, 14 small/medium shapes", "W=2, R=5 (median of 5)", "5", "`baseline_small_r5_<engine>`; first W=1,R=2 pass kept as `baseline_small_<engine>`"],
        ["baseline, shell64/128/200", "W=1, R=1 (formal run after 1 warmup)", "1", "`baseline_shellwarm_<engine>`; first cold W=0,R=1 pass kept as `baseline_shell_<engine>`"],
        ["edit, 14 small/medium shapes", "W=1, R=2 (median of 2)", "2", "`edits_small_<engine>`"],
        ["edit, shell64", "W=1, R=2 (median of 2)", "2", "`edits_shell64_<engine>`"],
        ["edit, shell128 / shell200", "W=0, R=1 (cold single pass; JIT already warmed by earlier shapes in the same JVM)", "1", "`edits_shell128_*`, `edits_shell200_*`"],
    ]))
    W("")
    W("**Why two baseline passes for the shells:** on the first pass each engine's JVM ran `shell64 → shell128 → shell200` "
      "with W=0,R=1; the first scan in a fresh JVM pays C2 JIT + heap-growth costs (e.g. GC5 shell64 **545 ms cold** vs "
      "**89.5 ms** after one warmup, shell200 **74,315 ms cold-ish** vs **43,317 ms** warmed). The second `shellwarm` pass "
      "adds one warmup run per shape, giving the JIT-warm value reported in §2. For shell128/shell200 even the cold pass "
      "was partly warmed by the preceding shapes, which is why the same pass is ~1.5–2× above the warm numbers. "
      "For the 14 small shapes the first W=1,R=2 pass showed large run-to-run scatter at sub-5 ms scale; the W=2,R=5 pass "
      "is the one reported in §2 (W=1,R=2 values remain in `summary/baseline_small_*.csv`).")
    W("")
    W("### 1.4 What the numbers mean for mod ports")
    W("")
    W("- `main_total_ms` = sum of timed compute over the scenario's **main ticks** (the `main_total_ms` column of the harness). "
      "`settle_total_ms` = timed compute of the unedited settle ticks after main; `total_ms` = both. "
      "`setup_ms` (untimed baseline pass / phase alignment) and `init_ms` are separate columns — the mods' setup can be as "
      "expensive as a full scan and is **not** in `main_total_ms`/`total_ms`.")
    W("- The mods treat the area outside the room as infinite air. Under `minimal`, opening a top-skin hole lets a scan/bake "
      "run to `cap` (≈ N+4096, i.e. about one full-room pass); GC5 then reports `not sealed` (blocks=cap+1), AdAstra "
      "`completed=0` at that tick, beyond-oxygen a failed bake (`newBlocks=cap`), Northstar a leak round (early-out at "
      "`visited+queue >= cap`). After the edit is restored the next scheduled scan/bake/round is a normal **sealed** pass. "
      "So `main_total_ms` and `settle_total_ms` usually describe a **leak pass** and a **sealed pass**, not the marginal "
      "cost of one block. The per-phase breakdown in §4 shows which tick did what (raw CSVs have every tick).")
    W("- Periodic runners do not react to every tick: GC5 scans at global ticks `%20==0`, AdAstra `%100==0`; their main tick 0 "
      "is aligned to a scan tick by untimed setup. For large-shape `toggle_1` (20 main ticks) the main window therefore "
      "contains only **one** GC5/AdAstra scan (the remove/leak state at tick 0); the restore/sealed scan lands in settle. "
      "For `batch_wall` (6 ticks) the whole 3-cycle batch looks like one remove-state scan + one restore-state scan to them.")
    W("- beyond-oxygen bakes on the tick **after** every edit (and bakes every tick while toggling); Northstar is progressive "
      "(128 cells/tick, 20-tick cooldown) and its leak/sealed rounds take `≈ cap/128` ticks; `converged=1` for Northstar means "
      "a round that started strictly after the last edit completed with an empty queue — often two full rounds in settle.")
    W("")

    # ---------------- 2. Baseline ----------------
    W("## 2. Baseline — all 17 geometries × 4 mod ports (minimal cap)")
    W("")
    W("`main_total_ms` (median), `--caps minimal`; 14 small/medium = W=2,R=5; shell64/128/200 = JIT-warm W=1,R=1. "
      "Northstar's `main_ticks` is its first-scan ticks (all other runners: 1 tick). Cells/sealed: `cells_end` is the "
      "runner's work-set at end (beyond excludes the vent cell; dumbbell is source-side only, see caveat).")
    W("")
    bmap = {r["geometry"]: r for r in bm}
    rows = []
    for g in GEOS:
        r = bmap[g]
        caps = f"{r['gc5_cap']} / {r['northstar_cap']} / {r['adastra_cap']} / {r['beyondoxygen_cap']}"
        sealed = "/".join(A[(e, g, "baseline", "")]["sealed"] for e in ENGINES)
        comp = "/".join(A[(e, g, "baseline", "")]["completed"] for e in ENGINES)
        runs_s = "/".join(A[(e, g, "baseline", "")]["runs"] for e in ENGINES)
        rows.append([f"`{g}`", caps, f(r["gc5_ms"]), f'{f(r["northstar_ms"])} / {r["northstar_ticks"]}',
                     f(r["adastra_ms"]), f(r["beyondoxygen_ms"]), sealed, comp, runs_s])
    W(md_table(["geometry", "cap GC5 / Northstar / AdAstra / beyond", "GC5 ms", "Northstar ms / ticks",
                "AdAstra ms", "beyond ms", "sealed G/N/Ad/B", "completed G/N/Ad/B", "runs G/N/Ad/B"], rows))
    W("")
    W("**Baseline notes**")
    W("")
    W("- All GC5/Northstar/beyond-oxygen baselines end `sealed=1, completed=1`; AdAstra always reports `sealed=0` "
      "(it has no sealed verdict) but `completed=1` in all 17 shapes = its queue exhausted naturally below the cap. "
      "Every baseline completed inside the minimal cap — no truncation.")
    W("- **Northstar `box16`**: cap 8192 → **33 ticks, sealed=1** (the default-cap early-out failure at 4096 disappears). "
      "`box18` 47 ticks, `box32` 257 ticks, `shell64` 1,863, `shell128` 15,629, `shell200` 60,645.")
    W("- **`dumbbell` caveat (must be quoted with the row):** all four mods are single-source floods and at baseline they "
      "only reach the **source-side 892-cardinality component** — GC5 `blocks=892`, Northstar `visited=892`, AdAstra "
      "`filled=892`, beyond `newBlocks=891` (beyond excludes the vent). The geometry has 1,784 passable interior cells in "
      "**two** disconnected groups (892+892); the second room is never scanned at baseline. The cap is not the reason "
      "(5,889 / 6,000 is plenty); it is single-sealer/source semantics. Not comparable to a full-room 1,784-cell scan; "
      "see `dumbbell_plug` (§4.6) for the merge/split behaviour.")
    W("- `shell200` absolute seconds are shared-host sensitive (other agents' JVMs were running). Repeat-to-repeat drift "
      "was up to ~2× on cold passes; see §2.1 for the overlap comparison with the 2026-12-20 `mincap` six.")
    W("")
    W("### 2.1 Overlap with the existing six shapes (`results/kernel-raised/mincap/mincap_table.csv`)")
    W("")
    W("Fresh (warm) vs existing mincap table. Ratios >1 mean this round was slower; the six existing values are the "
      "ones already quoted in `SCENARIOS.md` §3.2 and are **not** overwritten.")
    W("")
    W(md_table(["engine", "geometry", "existing ms", "fresh warm ms", "fresh / existing"],
               [[EN[r["engine"]], f"`{r['geometry']}`", f(r["existing_ms"]), f(r["fresh_ms"]),
                 f'{float(r["ratio_fresh_over_existing"]):.2f}×'] for r in ec]))
    W("")
    W("Reading — the six shell rows: GC5 0.85–1.22×, beyond-oxygen 0.75–1.33×, AdAstra shell128/200 0.96–1.06× (≈ existing); "
      "Northstar 1.30–2.06× and AdAstra shell64 1.64× higher. The sub-5 ms small shapes scatter 0.31–2.54× above/below "
      "existing in both directions (co-tenant CPU + JIT; GC5 box10 2.2×, net4 0.31×). **Do not compare small-shape ms "
      "across rounds or infer a trend from <5 ms differences.** For the 11 new shapes the §2 table is internally consistent "
      "(same round, same W/R, same host state); order-of-magnitude and cap/scale conclusions are safe.")
    W("")

    # ---------------- 3. Edit scenarios ----------------
    W("## 3. Edit scenarios — available harness workloads at minimal cap")
    W("")
    W("### 3.1 Mapping to `SCENARIOS.md` §3.3 actions (what these workloads are / are not)")
    W("")
    W(md_table(["SCENARIOS.md action", "harness scenario used here", "what it actually edits", "caveat for the doc"], [
        ["敲 1 格外墙 / 补回 1 格外墙", "`toggle_1`", "top-face skin cell nearest to source in xz (`topCenter`): removed on even ticks, restored on odd ticks; 100 ticks for the 14 small/medium shapes, 20 ticks for shells",
         "orientation is the **top face**, not the x-min face centre used for Starbeam 1.1 in §2.1. One action = remove+restore pair spanning the tick cadence; mods' leak pass is in `main_total_ms`, sealed pass in `settle_total_ms` (periodic runners) or spread over ticks (beyond/Northstar)."],
        ["一次敲 16×16 外壳 / 补回", "`batch_wall K=64` / `K=256`", "K nearest topSkin cells (sorted by xz distance to source, then x,z,y): removed batch on tick 0, restored tick 1, 3 cycles = 6 ticks; `K_eff=min(K, topSkinCount)`",
         "**not a contiguous 16×16 patch**; only the 256-nearest top-skin cells (K=256) / 64-nearest. K is truncated on box5/box8 (25, 64), box10 (100), hall_y (49), utube (153), sphere9 (253), dumbbell (275). See `k_eff` column."],
        ["室内放/拿 1 格方块", "— (no harness scenario)", "not measured for mods", "harness has no interior-block edit workload; only top-skin edits and dumbbell plugs"],
        ["砌一整面隔墙 / 开 1×1 门洞 / 堵门洞 / 拆整墙", "— (no harness scenario)", "not measured for mods", "harness has no wall/door workloads; cannot fill these rows"],
        ["拔掉 / 插回 9 格插板", "`dumbbell_plug` (dumbbell only)", "all 9 plug cells removed on even ticks, restored on odd ticks; 40 ticks = 20 cycles", "no leak; shows source-side reach 892 ↔ 1,793 for the mods (see §4.6)"],
        ["(not in §3.3) same-class bulk re-type", "`batch_same_class K=64`", "one tick, 32 PASSABLE→PASSABLE + 32 BARRIER→BARRIER (same class), bitmap unchanged", "GC5/AdAstra: no special reaction (next scheduled scan only); beyond: dirty → next-tick bake; Northstar: new round. Only Starbeam skips the engine."],
        ["(not in §3.3) idle periodic cost", "`idle_1s`", "20 ticks with no edits", "GC5: one scan; AdAstra: one scan; Northstar: one round (+ settle); beyond: **0** timed compute (edit-driven)"],
        ["(not in §3.3) rate sweep", "`rate_sweep r=1,4`", "r nearest topSkin cells toggled every tick for 20 ticks; final state depends on parity", "run for all 4 mods on shell64 and for box10/box16/net4/dumbbell; **end state is leaky by construction** (`sealed=0`), not a failure"],
    ]))
    W("")
    W("### 3.2 Coverage matrix (what was run)")
    W("")
    cov = []
    for sc, pa in [("idle_1s", ""), ("toggle_1", ""), ("batch_wall", "K=64"), ("batch_wall", "K=256"),
                   ("batch_same_class", "K=64"), ("rate_sweep", "r=1"), ("rate_sweep", "r=4"),
                   ("dumbbell_plug", "20cycles")]:
        def covtxt(geos):
            es = [A[(e, g, sc, pa)]["engine"] for e in ENGINES for g in geos if (e, g, sc, pa) in A]
            n_eng = len([e for e in ENGINES if any((e, g, sc, pa) in A for g in geos)])
            gs = sorted({g for e in ENGINES for g in geos if (e, g, sc, pa) in A}, key=GEOS.index)
            return f"{len(es)}/{len(geos)*4} combos ({len(gs)} shapes, {n_eng} engines)"
        cov.append([f"`{sc}`", pa, covtxt(SMALL14), covtxt(SHELLS)])
    W(md_table(["scenario", "param", "14 small/medium shapes (out of 14×4)", "3 shell shapes (out of 3×4)"], cov))
    W("")
    W("All 4 mod engines were run for every small/medium combination listed. `rate_sweep` small = only box10, box16, net4, "
      "dumbbell (4 core shapes); `dumbbell_plug` = dumbbell only. Shell200 is partial by design: Northstar & AdAstra have "
      "idle_1s/toggle_1/batch_wall/batch_same_class; GC5 has toggle_1 + batch_wall K=64/K=256; beyond-oxygen has "
      "batch_wall K=256 only. Missing shell combos are itemised in §5.1.")
    W("")

    # --- 3.3 small/medium main table ---
    W("## 4. Edit results")
    W("")
    W("### 4.1 Small/medium shapes (14) — `main_total_ms` (ms), minimal cap")
    W("")
    W("Medians (W=1,R=2). `edits` = total edit events in the main window; `k_eff` = effective K for batch scenarios. "
      "`total_ms` (main+settle) is in §4.3; flags in §4.4; per-phase breakdown in §4.5.")
    W("")

    def edit_rows(matrix, geos):
        rr = []
        for r in matrix:
            if r["geometry"] in geos:
                rr.append([f"`{r['geometry']}`", r["scenario"], r["param"], r["edits_total"], r["k_eff"],
                           f(r["gc5_ms"]), f(r["northstar_ms"]), f(r["adastra_ms"]), f(r["beyondoxygen_ms"])])
        return rr

    heads = ["geometry", "scenario", "param", "edits", "k_eff", "GC5", "Northstar", "AdAstra", "beyond-oxygen"]
    W(md_table(heads, edit_rows(em, SMALL14)))
    W("")
    W("### 4.2 Shell shapes (shell64, shell128, shell200) — `main_total_ms` (ms)")
    W("")
    W(md_table(heads, edit_rows(em, SHELLS)))
    W("")
    W("### 4.3 `total_ms` = main + settle (ms), all geometries")
    W("")
    W("For periodic runners the restore/sealed pass happens in settle, so `main_total_ms` alone understates the full "
      "remove→restore cycle. Northstar's main is usually <1 ms; its cost is almost entirely in settle. beyond's main "
      "already contains many bakes; settle adds one more. AdAstra settle also contains the idle ticks up to its next "
      "`%100` scan (settle ticks are not all active — see §4.5).")
    W("")
    W("#### Small/medium")
    W("")
    W(md_table(heads, edit_rows(et, SMALL14)))
    W("")
    W("#### Shells")
    W("")
    W(md_table(heads, edit_rows(et, SHELLS)))
    W("")

    # --- 4.4 flags ---
    W("### 4.4 End-state flags and convergence")
    W("")
    n_bad = 0
    bad_rows = []
    for r in ef:
        if r["scenario"] == "rate_sweep":
            continue
        exp_sealed = "0" if r["engine"] == "adastra" else "1"
        if r["sealed"] != exp_sealed or r["completed"] != "1" or r["converged"] != "1":
            n_bad += 1
            bad_rows.append(r)
    W(f"- **Every non-`rate_sweep` edit run** ({sum(1 for r in ef if r['scenario'] != 'rate_sweep')} engine×geometry×scenario "
      f"combinations): `completed=1`, `converged=1`, end `sealed=1` for GC5/Northstar/beyond and `sealed=0` for AdAstra "
      f"(no boolean). Exceptions: **{n_bad}**.")
    if bad_rows:
        W(md_table(["engine", "geometry", "scenario", "param", "sealed", "completed", "converged"],
                   [[r["engine"], r["geometry"], r["scenario"], r["param"], r["sealed"], r["completed"], r["converged"]] for r in bad_rows]))
    rs_bad = [r for r in ef if r["scenario"] == "rate_sweep"]
    W(f"- **`rate_sweep` (r=1, r=4, shell64 all 4 engines + 4 core small shapes):** the final state has an odd number of "
      f"top-skin cells toggled → leaky at the end: `sealed=0`; GC5/AdAstra/beyond end `completed=0`; Northstar ends "
      f"with an early-out leak (`visited+queue >= cap`). This is the documented harness behaviour (final state depends on "
      f"parity), not a hang. All `rate_sweep` runs still `converged=1`.")
    W("- **No timeouts / OOM:** the longest settle was Northstar shell200 at 121,308 ticks (2 rounds), far below the "
      "300,000 cap. `setup_ms` up to ~8.3 s (Northstar shell200) is untimed baseline work. The `runstate/*/skipped_*.csv` "
      "files are empty headers because `bench.Main`'s raised/relaxed skip logic does not apply to `minimal`/`MinCapExtra`.")
    W("")

    # --- 4.5 shell phase breakdown ---
    W("### 4.5 Shell phase breakdown — which tick paid for what (raw-derived)")
    W("")
    W("Mean over formal runs of `edit_tick_stats` sums (shell64: 2 runs; shell128/200: 1 run). `main` = leak/edit phase; "
      "`settle` = unedited convergence phase. `active` = ticks with compute>0. `max work` is the heaviest single tick's work tag.")
    W("")
    bd = {}
    for r in brk:
        bd.setdefault((r["geometry"], r["scenario"], r["param"], r["engine"]), {})[r["phase"]] = r
    b_rows = []
    for (g, sc, pa, e), d in bd.items():
        m = d.get("main"); s = d.get("settle")
        if sc not in ("idle_1s", "toggle_1", "batch_wall", "batch_same_class"):
            continue
        b_rows.append([f"`{g}`", sc, pa, EN[e],
                       f"{m['active_ticks']}/{m['ticks']} ticks, {f(m['sum_ms_mean'])} ms" if m else "",
                       f"{s['active_ticks']}/{s['ticks']} ticks, {f(s['sum_ms_mean'])} ms" if s else "—",
                       f((m["max_tick_ms"] if m else "") or "") if not s else f(max(float(m["max_tick_ms"]) if m else 0, float(s["max_tick_ms"]))),
                       (m["states_seen"] if m else "") + (" → " + s["states_seen"] if s else "")])
    W(md_table(["geometry", "scenario", "param", "engine", "main (active/ticks, sum)", "settle (active/ticks, sum)",
                "max tick ms", "states main→settle"], b_rows))
    W("")
    W("How to read (shell200 examples, this run):")
    W("")
    W("- **GC5** `toggle_1`: main = one leak scan at tick 0 (50.1 s, `blocks=cap+1`, `not sealed`); settle = one sealed "
      "full scan (40.4 s) on the restored state. `batch_wall` is the same pattern (main leak 57–61 s, settle sealed 53–60 s; "
      "the 20-tick cadence only sees tick 0's removed state). shell128: main 4.0–4.9 s / settle 3.8–4.5 s; shell64: "
      "~80–110 ms per scan. For small shapes (T=100) GC5 scans five even ticks (5 leak scans) in main + one sealed in "
      "settle; for shell64/128 (T=20) it is one + one. GC5 `idle_1s`/`batch_same_class` = one scheduled sealed scan "
      "(shell64 78–80 ms, shell128 4.0–4.25 s; shell200 not run, same cost as the settle scan).")
    W("- **AdAstra** `toggle_1`/`batch_wall`: main = one leak FloodFill at tick 0 (shell200 22.6–28.8 s, `completed=0`); "
      "settle = idle ticks up to the next `%100` tick + one sealed scan (shell200 18.0–28.2 s). shell128: 2.4–3.2 s main / "
      "3.6–5.1 s settle; shell64: 67–76 ms main / 68–70 ms settle. `idle_1s`/`same_class` = one sealed scan (shell200 "
      "25.0–32.2 s). Small shapes: main = leak scan, settle = sealed scan; for box5–box18 AdAstra's cap is its own "
      "default 6000 so the leak is `filled=6000`.")
    W("- **beyond-oxygen**: every tick after an edit bakes. `toggle_1` shell200 would be 21 bakes (setup 1 + main 19 + "
      "settle 1) ≈ 14 min/run → skipped (§5.1); shell128 measured 21 bakes ≈ 75 s total (main 71.3 s + settle 3.7 s). "
      "`batch_wall` = 7 bakes/run (setup 1 + main 5 + settle 1): shell128 K=64 17.8 s main + 3.4 s settle, K=256 "
      "21.4 s + 7.0 s; shell200 K=256 main 5 bakes = 186.9 s (3 leak 36–49 s + 2 sealed 31–34 s), settle 1 sealed "
      "bake = 32.8 s, setup bake 50.5 s → total 219.7 s timed. For small shapes toggle_1 T=100 = 100 bakes (main 99 + "
      "settle 1) → 15–46 ms even though each bake is sub-ms.")
    W("- **Northstar**: main is only the beginSeal + first 19/5/1 updates (sub-ms); settle holds the rest of the rounds. "
      "shell200 `toggle_1`: main 0.91 ms, settle 7.64 s over 121,289 ticks (2 rounds); `batch_wall`: 11.1–12.3 s settle "
      "over 121,303 ticks; `idle_1s`: 5.32 s over 60,625 ticks; `batch_same_class`: 8.35 s over 121,308 ticks. The settle "
      "is the in-progress round (leaky, early-out at cap) followed by a fresh sealed round started after the last edit. "
      "Northstar ticks are the wall-clock-relevant number (128 cells/tick, 20-tick cooldown); its compute is a few "
      "seconds per round at shell200.")
    W("")

    # --- 4.6 dumbbell ---
    W("### 4.6 `dumbbell_plug` — the 2-group ↔ 1-group merge as seen by each mod (source side only)")
    W("")
    W("Raw tick cells (run 1, main): tick 0 = plugs removed, tick 1 = plugs restored, alternating. `cells` is the runner's "
      "work-set: GC5 `blocksToSeal`, Northstar `visited`, AdAstra `positions`, beyond `newBlocks` (vent excluded).")
    W("")
    db_by = defaultdict(dict)
    for r in dbt:
        db_by[r["engine"]][int(r["tick"])] = r
    db_rows = []
    for e in ENGINES:
        d = db_by.get(e, {})
        s = A[(e, "dumbbell", "dumbbell_plug", "20cycles")]
        db_rows.append([EN[e], d.get(0, {}).get("cells", ""), d.get(1, {}).get("cells", ""),
                        d.get(2, {}).get("cells", ""), d.get(20, {}).get("cells", ""),
                        d.get(39, {}).get("cells", ""), s["cells_end"], s["sealed"], s["total_ms"]])
    W(md_table(["engine", "tick 0 cells", "tick 1 cells", "tick 2 cells", "tick 20 cells", "tick 39 cells",
                "cells_end", "sealed_end", "total_ms"], db_rows))
    W("")
    W("- **GC5** scans at local ticks 0 and 20 → both times the plugs are *removed* → `blocks=1793` (one group, sealed). "
      "The restored state is only seen by the next scheduled scan, at g=60 in settle → `cells_end=892` (source side only). "
      "Cost total 0.29 ms.")
    W("- **AdAstra** scans at global `%100`: only tick 0 (plugs removed) → `filled=1793`; the restore is picked up by the "
      "next scan in settle → `cells_end=892` (2 groups as far as it can tell — it only ever floods from the source). "
      "Total 0.19 ms.")
    W("- **beyond-oxygen** bakes every tick: tick 0's bake happens *before* the first edit so it sees the baseline "
      "(plugs present → 891); tick 1 sees plugs removed → 1792; tick 2 → 891; …; last main tick 39 sees removed → 1792, "
      "settle bakes restored → 891. Total 3.66 ms over 40 bakes.")
    W("- **Northstar** progresses across ticks while the plugs flip: the round in progress reaches `visited=1793` while "
      "the plugs are open (visible at tick 38/39), then the post-edit round sees the restored state → `cells_end=892`. "
      "Total 0.61 ms over 40 ticks + settle.")
    W("- Takeaway: all four mods can *follow* the merge when the plug is removed while they are scanning (the source reaches "
      "1,793 cells / 1,792 new blocks), but at baseline and at rest they only ever track the 892-cell source component. "
      "The 1,784 two-group full-room state is never represented by any mod port; do not compare their baseline `cells` "
      "with Starbeam's 1,784/2-group result.")
    W("")

    # ---------------- 5. Skips ----------------
    W("## 5. Skips, gaps and non-measured actions")
    W("")
    W("### 5.1 Combos deliberately not run")
    W("")
    if skips:
        W(md_table(["engine", "geometry", "scenario", "param", "status", "reason"],
                   [[s["engine"], s["geometry"], s["scenario"], s["param"], s["status"], s["reason"]] for s in skips]))
    W("")
    W("### 5.2 `SCENARIOS.md` §3.3 actions that this harness cannot express")
    W("")
    W("These rows stay **还没测 / not measured for mods** — they need new harness workloads (or a different test rig), not a "
      "re-run of the old matrix:")
    W("")
    W("- 室内放/拿 1 格方块 (interior place/remove): no harness scenario edits an interior passable cell.")
    W("- 砌一整面 198×198 隔墙 / 开 1×1 门洞 / 堵门洞 / 拆整面隔墙: no harness scenario builds/removes a wall.")
    W("- 一次敲/补 16×16 contiguous 外壳: `batch_wall K=256` is 256 nearest top-skin cells, not a contiguous patch; `batch_wall` is the "
      "closest available proxy and is labelled as such.")
    W("- The `toggle_1` orientation is the top face (`topCenter`), not the x-min face used for Starbeam 1.1 in §2.1; for the "
      "box/shell shapes the geometry is symmetric but for `hall_*`/`utube` the top face is a different face.")
    W("- Starbeam 1.1 per-action numbers in `SCENARIOS.md` are engine-only single-action timings; the mod numbers here are "
      "harness main/settle tick sums at each mod's real cadence (periodic 20/100-tick scans, progressive 128-cell rounds, "
      "deferred bakes). Do not subtract or ratio them directly; compare order of magnitude and the mechanism.")
    W("")

    # ---------------- 6. Comparison notes ----------------
    W("## 6. Comparison notes (what the data says)")
    W("")
    W("1. **Within minimal cap, every mod can eventually seal every baseline (17/17).** No baseline fails/truncates at "
      "`max(default, N+4096)`. AdAstra only says `completed=1`, no sealed verdict.")
    W("2. **A leak costs about one full-room pass for every mod.** With cap ≈ N+4096, one opened top-skin cell makes GC5 "
      "`blocks=cap+1` (shell200 main scan 50.1 s for toggle_1, 57–61 s for batch_wall; warm sealed baseline 43.3 s), "
      "AdAstra `filled=cap` (shell200 22.6–28.8 s), beyond `newBlocks=cap` (shell200 31–49 s per leak bake), Northstar a "
      "leak round of ~60.6k ticks (~4.5–7 s compute at shell200) — vs a normal sealed pass of the same order "
      "(§4.5). So `toggle_1` costs ≈ 1 leak pass + 1 sealed pass (+ setup untimed) for GC5/AdAstra at shell64/128/200; "
      "the single-cell edit is not local for any mod.")
    W("3. **Cadence decides what the mods see.** GC5 (every 20 ticks) and AdAstra (every 100 ticks) do not react per edit. "
      "On the 20-tick large-shape `toggle_1` main holds exactly one scan; on the 6-tick `batch_wall` whole 3-cycle batch is "
      "collapsed to one leak-state scan in main + one sealed scan in settle. On the 100-tick small-shape `toggle_1` GC5 "
      "does 5 leak scans in main while AdAstra does 1. `idle_1s` costs one scan/round for GC5/AdAstra/Northstar, 0 for beyond.")
    W("4. **beyond-oxygen is the most expensive mod for repeated top-skin edits** because it re-bakes on the tick after "
      "*every* edit: 100 bakes for a 100-tick small `toggle_1` (15–46 ms), 21 bakes for a 20-tick shell `toggle_1` "
      "(shell64 ~1.93 s total, shell128 ~75 s total, shell200 ≈ 13–16 min/run → skipped), 7 bakes for `batch_wall` "
      "(shell64 ~0.45 s, shell128 ~21–28 s, shell200 K=256 219.7 s timed / ~4.7 min wall).")
    W("5. **Northstar is cheap in compute but slow in ticks**: 0.2–0.9 ms main at shell200, total 7.6–12.3 s over 60.6k–121.3k "
      "ticks per edit scenario. At 20 TPS one round is ~50 min (60,645 ticks); the 121k-tick settle means two rounds after "
      "the last edit, i.e. ~100 min of game time if observed to a sealed conclusion. Its `idle_1s` at shell200 is one full "
      "round (~5.3 s compute / 60.6k ticks) even with no edits.")
    W("6. **Same-class edits:** GC5/AdAstra only do their next scheduled scan (no reaction to the edit); beyond re-bakes "
      "due to the dirty flag (`batch_same_class` shell200: 2 bakes ≈ 80 s); Northstar starts a new round; only Starbeam "
      "skips. On small shapes all four cost <1 ms.")
    W("7. **`dumbbell` / `dumbbell_plug`:** baseline source-side 892 only; the plug-removal round reaches 1,793 cells for "
      "GC5/AdAstra/Northstar and 1,792 new blocks for beyond, then returns to 892/891 after restore. No mod tracks the "
      "second 892-cell room at baseline.")
    W("8. **`rate_sweep`:** with r=1/r=4 every tick toggles top-skin cells, so the end state leaks and costs are dominated by "
      "leak passes; shell64: GC5 190–194 ms, AdAstra 144–172 ms, beyond 1.78–2.22 s, Northstar 91–94 ms (`total_ms`). It "
      "is an edit-rate stress, not a sealed end-state.")
    W("9. **Do not mix with Starbeam 1.1 numbers** (engine-only, single action, includes no tick cadence/settle/setup) or "
      "with `default`/`relaxed` cap results. `default` cap results are in `results/kernel/`; relaxed-cap results in "
      "`results/kernel-raised/` (where the mod top-skin edits were skipped because 8M leaks cost 20–72 s each).")
    W("")

    # ---------------- 7. Reproduction ----------------
    W("## 7. Reproduction")
    W("")
    W("From `benchmark-suite/` (Windows PowerShell 5.1; use `powershell -NoProfile -ExecutionPolicy Bypass -File ...`; "
      "`pwsh` is not on PATH on this host). All scripts are in [`scripts/`](scripts/).")
    W("")
    W("```powershell")
    W("# 1) baseline, all 17 x 4 mods (cold pass W=1,R=2 small / W=0,R=1 shells)")
    W("powershell -NoProfile -ExecutionPolicy Bypass -File results\\kernel-mincap-all\\scripts\\run_baseline.ps1")
    W("# 2) warm shell baselines (W=1,R=1) + higher-rep small baselines (W=2,R=5)")
    W("powershell -NoProfile -ExecutionPolicy Bypass -File results\\kernel-mincap-all\\scripts\\run_baseline_warm.ps1")
    W("powershell -NoProfile -ExecutionPolicy Bypass -File results\\kernel-mincap-all\\scripts\\run_baseline_small_r5.ps1")
    W("# 3) edit scenarios, mod ports only (MinCapExtra; same Main.runOne)")
    W("powershell -NoProfile -ExecutionPolicy Bypass -File results\\kernel-mincap-all\\scripts\\run_edits.ps1 -Stages small")
    W("powershell -NoProfile -ExecutionPolicy Bypass -File results\\kernel-mincap-all\\scripts\\run_edits.ps1 -Stages rate_small")
    W("powershell -NoProfile -ExecutionPolicy Bypass -File results\\kernel-mincap-all\\scripts\\run_edits.ps1 -Stages shell64,shell128")
    W("powershell -NoProfile -ExecutionPolicy Bypass -File results\\kernel-mincap-all\\scripts\\run_edits.ps1 -Stages shell200_northstar,shell200_adastra,shell200_gc5,shell200_beyond")
    W("# 4) aggregate + rebuild REPORT.md")
    W("python results\\kernel-mincap-all\\scripts\\analyze_mincap.py")
    W("python results\\kernel-mincap-all\\scripts\\build_report.py")
    W("```")
    W("")
    W("Underlying direct invocation pattern (classpath needs the two current Starbeam jars because `bench.Main` imports "
      "`SealEngine`; mod-only runs never touch it):")
    W("")
    W("```powershell")
    W('$cp = "harness\\out;..\\starbeam\\starbeam-core\\target\\starbeam-core-1.1.jar;..\\starbeam\\starbeam-engine\\target\\starbeam-engine-1.1.jar;harness\\lib\\fastutil-8.5.9.jar"')
    W("java -Xmx4g -XX:+UseSerialGC -cp $cp bench.Main --mode run --engine gc5 --caps minimal --preset baseline-only `")
    W("  --geometries box5,... --warmups 2 --reps 5 --out ... --summary-out ... --validation-out ... --out-dir ...")
    W("java -Xmx4g -XX:+UseSerialGC -cp $cp bench.MinCapExtra --mode run --engine northstar --caps minimal `")
    W("  --geometries shell200 --scenarios idle_1s,toggle_1,batch_wall,batch_same_class --warmups 0 --reps 1 --settle-cap 300000 ...")
    W("```")
    W("")
    W("The one-off shell200 invocations used in this round (after the batch scripts): "
      "`shell200_northstar` = idle_1s,toggle_1,batch_wall,batch_same_class; `shell200_adastra` = idle_1s,toggle_1,batch_wall,batch_same_class; "
      "`shell200_gc5` = toggle_1,batch_wall; `shell200_beyond` = batch_wall with `--params K=256`. "
      "See `logs/driver_*.log` for exact start/end times and per-scenario elapsed.")
    W("")
    W("## 8. File index")
    W("")
    W("- [`mincap_all.csv`](mincap_all.csv) — aggregate (median/range) per engine × geometry × scenario × param: "
      "`cap, main_total_ms, main_ticks, settle_total_ms, total_ms, settle_ticks, edits_total, runs, ... sealed, completed, converged, rounds, cells_end, notes`.")
    W("- [`mincap_all_runs.csv`](mincap_all_runs.csv) — every formal run with the original harness summary columns + `tag`, `cap`.")
    W("- [`tables/MINCAP_TABLES.md`](tables/MINCAP_TABLES.md) — auto-generated full tables (same as §2/§4 plain markdown).")
    W("- `tables/baseline_17x4.csv`, `baseline_matrix_main_ms.csv`, `baseline_existing_compare.csv`, "
      "`edit_matrix_main_ms.csv`, `edit_matrix_total_ms.csv`, `edit_matrix_flags.csv`, `edit_tick_stats.csv`, "
      "`shell_phase_breakdown.csv`, `dumbbell_plug_ticks.csv`, `skips.csv`.")
    W("- `raw/<tag>.csv` — per-tick raw (includes warmup runs with `run<=0`); `summary/<tag>.csv` — formal per-run rows; "
      "`validation/<tag>.csv` — header-only (mod runs do not validate); `runstate/<tag>/skipped_<engine>.csv` — empty headers; "
      "`logs/` — full java stdout + `driver_*.log`.")
    W("- `scripts/` — `run_baseline.ps1`, `run_baseline_warm.ps1`, `run_baseline_small_r5.ps1`, `run_edits.ps1`, "
      "`analyze_mincap.py`, `build_report.py`, plus `peek_*.py` helpers.")
    W("")
    W("---")
    W("*All numbers are from this run (2026-12-21, shared host). No result was fabricated; per-run values and ranges are "
      "in `mincap_all_runs.csv` / `summary/`. AdAstra `sealed=0` is by design (no sealed boolean); dumbbell is source-side "
      "only for all four mods.*")
    W("")

    out = "\n".join(L) + "\n"
    with open(os.path.join(ROOT, "REPORT.md"), "w", encoding="utf-8") as fh:
        fh.write(out)
    print("wrote REPORT.md", len(out), "chars,", len(L), "lines")


if __name__ == "__main__":
    main()
