#!/usr/bin/env python3
"""Build final shell200_lifecycle.csv + SHELL200_LIFECYCLE.md from Shell200Lifecycle raw outputs.

- per-block rows are recomputed from the 235,224 raw step rows (wall_ns) so n/percentiles are exact.
- batch rows come from the probe's raw summary CSV; per-rep values parsed from the logs.
- canonical Round2 final one-shot rebuild row is read from round2_new_percentiles.csv / round2_new_perf.csv.
"""
import csv
import math
import os
import re
import sys

b = os.path.dirname(os.path.abspath(__file__))
v11 = os.path.dirname(b)


def load_rows(path):
    return list(csv.DictReader(open(path, encoding="utf-8-sig")))


def pct(sorted_ns, q):
    i = max(0, math.ceil(q * len(sorted_ns)) - 1)
    return sorted_ns[i]


def ms(ns):
    return ns / 1e6


STEP_COLS = ["step", "order", "barrier_index", "wall_ns", "wall_ms", "batch_nanos_ms", "aBefore", "aAfter",
             "removedA", "addedA", "splits", "merges", "splitAttempts", "groupsAfter", "floodRuns",
             "floodVisitedCells", "floodVisitedPages", "pagesRebuilt", "fallbackFloods", "fastNegated",
             "fastNegationMisses", "ownerPagesReblocked", "ownerCellsReblocked", "ownerBlockRelabels",
             "ownerReblockNanos", "ownerAdjacencyNanos", "ownerFloodNanos", "ownerWarmNanos", "note"]

FINAL_COLS = ["phase", "description", "source", "order", "n", "reps", "steps_completed", "steps_total",
              "total_ms", "mean_ms", "min_ms", "p50_ms", "p70_ms", "p80_ms", "p95_ms", "p99_ms", "max_ms",
              "first_step_ms", "last_step_ms", "loop_wall_ms", "batch_nanos_sum_ms",
              "removedA", "addedA", "splits", "merges", "splitAttempts", "floodRuns", "floodVisitedCells",
              "floodVisitedPages", "pagesRebuilt", "fallbackFloods", "fastNegated", "fastNegationMisses",
              "ownerPagesReblocked", "ownerCellsReblocked", "ownerBlockRelabels", "ownerReblockNanos_ms",
              "ownerAdjacencyNanos_ms", "ownerFloodNanos_ms", "ownerWarmNanos_ms", "counter_scope",
              "aBefore", "aAfter", "groupsBefore", "groupsAfter", "isOpen", "sealed", "verdictCached",
              "verifyOk", "verifyMs", "oracleMatch", "oracleMs", "expectedA", "expectedGroups", "sizeMatch",
              "status", "notes"]


def step_stats(path):
    rows = list(csv.reader(open(path, encoding="utf-8-sig")))
    data = [r for r in rows if r and r[0].isdigit()]
    ns = sorted(int(r[3]) for r in data)
    total = sum(ns)
    n = len(ns)
    d = {
        "n": n, "total_ms": total / 1e6, "mean_ms": total / n / 1e6,
        "min_ms": ns[0] / 1e6, "p50_ms": pct(ns, .5) / 1e6, "p70_ms": pct(ns, .7) / 1e6,
        "p80_ms": pct(ns, .8) / 1e6, "p95_ms": pct(ns, .95) / 1e6, "p99_ms": pct(ns, .99) / 1e6,
        "max_ms": ns[-1] / 1e6, "first_step_ms": int(data[0][3]) / 1e6, "last_step_ms": int(data[-1][3]) / 1e6,
    }
    idx = {c: i for i, c in enumerate(STEP_COLS)}
    sums = {}
    for c in ["removedA", "addedA", "splits", "merges", "splitAttempts", "floodRuns", "floodVisitedCells",
              "floodVisitedPages", "pagesRebuilt", "fallbackFloods", "fastNegated", "fastNegationMisses",
              "ownerPagesReblocked", "ownerCellsReblocked", "ownerBlockRelabels", "ownerReblockNanos",
              "ownerAdjacencyNanos", "ownerFloodNanos", "ownerWarmNanos"]:
        sums[c] = sum(int(r[idx[c]] or 0) for r in data)
    sums["batch_nanos_sum_ms"] = sum(float(r[idx["batch_nanos_ms"]] or 0) for r in data)
    ck = {}
    for frac in (0.25, 0.5, 0.75):
        i = int(n * frac) - 1
        ck[frac] = (int(data[i][idx["aAfter"]]), int(data[i][idx["groupsAfter"]]))
    return d, sums, ck, len(data)


# ---------- canonical Round2 final baseline row ----------
newp = load_rows(os.path.join(v11, "round2_new_percentiles.csv"))
base = next(r for r in newp if r["series_id"] == "baseline_build/shell200")
newperf = load_rows(os.path.join(v11, "round2_new_perf.csv"))
bcheck = next(r for r in newperf if r.get("kind") == "check" and r.get("scenario") == "shell200" and r.get("phase") == "baseline")

# ---------- raw probe rows (header was blank in raw; supply SUMMARY_COLS) ----------
raw_cols = ["phase", "run_tag", "engine", "order", "n", "reps", "steps_completed", "steps_total", "total_ms",
            "mean_ms", "min_ms", "p50_ms", "p70_ms", "p80_ms", "p95_ms", "p99_ms", "max_ms", "first_step_ms",
            "last_step_ms", "batch_nanos_sum_ms", "wall_vs_batch_pct", "removedA", "addedA", "splits", "merges",
            "splitAttempts", "floodRuns", "floodVisitedCells", "floodVisitedPages", "pagesRebuilt",
            "fallbackFloods", "fastNegated", "fastNegationMisses", "ownerPagesReblocked", "ownerCellsReblocked",
            "ownerBlockRelabels", "ownerReblockNanos", "ownerAdjacencyNanos", "ownerFloodNanos", "ownerWarmNanos",
            "counter_scope", "aBefore", "aAfter", "groupsBefore", "groupsAfter", "isOpen", "sealed", "verdictCached",
            "verifyOk", "verifyMs", "oracleMatch", "oracleMs", "expectedA", "expectedGroups", "sizeMatch", "status", "notes"]


def load_raw(path):
    lines = open(path, encoding="utf-8-sig").read().splitlines()
    lines[0] = ",".join(raw_cols)
    return {r["phase"]: r for r in csv.DictReader(lines)}


rc = load_raw(os.path.join(b, "scratch", "keep_create_raw.csv"))
rd = load_raw(os.path.join(b, "scratch", "keep_destroy_raw.csv"))
build_stats, build_sums, build_ck, build_rows = step_stats(os.path.join(b, "scratch", "keep_create_steps_build.csv"))
destroy_stats, destroy_sums, destroy_ck, destroy_rows = step_stats(os.path.join(b, "scratch", "keep_destroy_steps.csv"))
assert build_rows == 235224 and destroy_rows == 235224, (build_rows, destroy_rows)

def read_log(path):
    raw = open(path, "rb").read()
    if raw[:2] == b"\xff\xfe" or raw[:2] == b"\xfe\xff":
        return raw.decode("utf-16", errors="ignore")
    return raw.decode("utf-8", errors="ignore").replace("\x00", "")

logc = read_log(os.path.join(b, "shell200-lifecycle-create.log"))
logd = read_log(os.path.join(b, "shell200-lifecycle-destroy.log"))
bc_reps = [float(x) for x in re.findall(r"\[batch_create\] rep=\d+ wall=([0-9.]+)ms", logc)]
bd_reps = [float(x) for x in re.findall(r"\[batch_destroy\] rep=\d+ wall=([0-9.]+)ms", logd)]
one_reps = [float(x) for x in re.findall(r"\[one_shot_create\] rep=\d+ map_fill=[0-9.]+ms rebuild=([0-9.]+)ms", logc)]
loop_build_ms = float(re.search(r"\[perblock_create\] done total=([0-9.]+)ms", logc).group(1))
loop_destroy_ms = float(re.search(r"\[perblock_destroy\] completed removed=235224/235224 total=([0-9.]+)ms", logd).group(1))
assert len(one_reps) == 3 and len(bc_reps) == 2 and len(bd_reps) == 3, (one_reps, bc_reps, bd_reps)

rows = []


def add(**kw):
    rows.append({c: str(kw.get(c, "")) for c in FINAL_COLS})


# 1) canonical one-shot create (Round2 final)
add(phase="one_shot_create_rebuild [canonical]", description="一次性初始创建：完整基线图 + rebuildIndexFromMap（Round2 最终全量 n=2，保留）",
    source="round2_new_percentiles.csv baseline_build/shell200 + round2_new_perf.csv baseline check", order="rebuildIndexFromMap",
    n=base["n"], reps=base["n"], steps_completed=base["n"], steps_total=base["n"],
    total_ms=base["total_ms"], mean_ms=base["mean_ms"], min_ms=base["min_ms"], p50_ms=base["p50_ms"], p70_ms=base["p70_ms"],
    p80_ms=base["p80_ms"], p95_ms=base["p95_ms"], p99_ms=base["p99_ms"], max_ms=base["max_ms"],
    counter_scope="n/a", aBefore=0, aAfter=7762392, groupsBefore=0, groupsAfter=1,
    verifyOk=bcheck.get("verifyOk"), verifyMs=bcheck.get("verifyMs"), oracleMatch=bcheck.get("oracleMatch"),
    oracleMs=bcheck.get("oracleMs"), expectedA=7762392, expectedGroups="7762392", sizeMatch=bcheck.get("sizeMatch"),
    status="completed",
    notes="canonical Round2 final run (247.9 s; engine 31E58568; n=2; reps 662.40 & 725.34 ms); map_fill separate/excluded; verify/oracle from same run's baseline check")

# 2) one-shot confirm
d = rc["one_shot_create_rebuild"]
add(phase="one_shot_create_rebuild [idle confirm]", description="一次性初始创建：完整基线图 + rebuildIndexFromMap（本次空闲复测 n=3）",
    source="Shell200Lifecycle (this probe)", order="rebuildIndexFromMap", n=3, reps=3, steps_completed=3, steps_total=3,
    total_ms=d["total_ms"], mean_ms=d["mean_ms"], min_ms=d["min_ms"], p50_ms=d["p50_ms"], p70_ms=d["p70_ms"], p80_ms=d["p80_ms"],
    p95_ms=d["p95_ms"], p99_ms=d["p99_ms"], max_ms=d["max_ms"], counter_scope="n/a",
    aBefore=0, aAfter=7762392, groupsBefore=0, groupsAfter=1, isOpen=d["isOpen"], sealed=d["sealed"], verdictCached=d["verdictCached"],
    verifyOk=d["verifyOk"], verifyMs=d["verifyMs"], oracleMatch=d["oracleMatch"], oracleMs=d["oracleMs"],
    expectedA=7762392, expectedGroups="7762392", sizeMatch=d["sizeMatch"], status="completed",
    notes="idle machine confirm: reps=" + "/".join(f"{x:.2f}" for x in one_reps) + " ms; map_fill not included; " + d["notes"])

# 3) per-block create
add(phase="perblock_create", description="逐格初始创建：从全 PASSABLE 空图，按 source-distance 顺序每次放 1 个外壳 barrier（235,224 步）",
    source="Shell200Lifecycle steps CSV (recomputed from 235,224 raw rows)", order="source_distance (Geometry.orderedCells-style)",
    n=235224, reps=1, steps_completed=235224, steps_total=235224,
    total_ms=f'{build_stats["total_ms"]:.4f}', mean_ms=f'{build_stats["mean_ms"]:.6f}', min_ms=f'{build_stats["min_ms"]:.4f}',
    p50_ms=f'{build_stats["p50_ms"]:.4f}', p70_ms=f'{build_stats["p70_ms"]:.4f}', p80_ms=f'{build_stats["p80_ms"]:.4f}',
    p95_ms=f'{build_stats["p95_ms"]:.4f}', p99_ms=f'{build_stats["p99_ms"]:.4f}', max_ms=f'{build_stats["max_ms"]:.4f}',
    first_step_ms=f'{build_stats["first_step_ms"]:.4f}', last_step_ms=f'{build_stats["last_step_ms"]:.4f}',
    loop_wall_ms=f"{loop_build_ms:.2f}", batch_nanos_sum_ms=f'{build_sums["batch_nanos_sum_ms"]:.3f}',
    removedA=build_sums["removedA"], addedA=build_sums["addedA"], splits=build_sums["splits"], merges=build_sums["merges"],
    splitAttempts=build_sums["splitAttempts"], floodRuns=build_sums["floodRuns"], floodVisitedCells=build_sums["floodVisitedCells"],
    floodVisitedPages=build_sums["floodVisitedPages"], pagesRebuilt=build_sums["pagesRebuilt"], fallbackFloods=build_sums["fallbackFloods"],
    fastNegated=build_sums["fastNegated"], fastNegationMisses=build_sums["fastNegationMisses"],
    ownerPagesReblocked=build_sums["ownerPagesReblocked"], ownerCellsReblocked=build_sums["ownerCellsReblocked"],
    ownerBlockRelabels=build_sums["ownerBlockRelabels"], ownerReblockNanos_ms=f'{build_sums["ownerReblockNanos"]/1e6:.3f}',
    ownerAdjacencyNanos_ms=f'{build_sums["ownerAdjacencyNanos"]/1e6:.3f}', ownerFloodNanos_ms=f'{build_sums["ownerFloodNanos"]/1e6:.3f}',
    ownerWarmNanos_ms=f'{build_sums["ownerWarmNanos"]/1e6:.3f}', counter_scope="sum_over_steps",
    aBefore=0, aAfter=7762392, groupsBefore=0, groupsAfter=1, isOpen=rc["perblock_create"]["isOpen"],
    sealed=rc["perblock_create"]["sealed"], verdictCached=rc["perblock_create"]["verdictCached"],
    verifyOk=rc["perblock_create"]["verifyOk"], verifyMs=rc["perblock_create"]["verifyMs"],
    oracleMatch=rc["perblock_create"]["oracleMatch"], oracleMs=rc["perblock_create"]["oracleMs"],
    expectedA=7762392, expectedGroups="7762392", sizeMatch=rc["perblock_create"]["sizeMatch"], status="completed",
    notes="total/mean/percentiles = sum/percentiles of the 235,224 per-step WALL timers (System.nanoTime around applyChanges only; CSV/aCount/checkpoint overhead excluded). loop_wall_ms="
          + f"{loop_build_ms:.2f}" + " includes probe CSV/aCount overhead. batch_nanos_sum = engine BatchResult.nanos sum. A/groups at 25/50/75% = "
          + f"{build_ck[0.25][0]}/{build_ck[0.25][1]}, {build_ck[0.5][0]}/{build_ck[0.5][1]}, {build_ck[0.75][0]}/{build_ck[0.75][1]}. "
          + "verify/oracle/isOpen excluded from timings; isOpenMs=" + rc["perblock_create"]["notes"].split("isOpenMs=")[-1])

# 4) batch create
d = rc["batch_create"]
br = [float(x) for x in bc_reps]
add(phase="batch_create", description="整批初始创建（可选）：从全 PASSABLE 空图，235,224 个 barrier 放在同一 applyChanges",
    source="Shell200Lifecycle (this probe)", order="all_shell_barriers_one_batch", n=len(br), reps=len(br), steps_completed=len(br), steps_total=len(br),
    total_ms=d["total_ms"], mean_ms=d["mean_ms"], min_ms=d["min_ms"], p50_ms=d["p50_ms"], p70_ms=d["p70_ms"], p80_ms=d["p80_ms"],
    p95_ms=d["p95_ms"], p99_ms=d["p99_ms"], max_ms=d["max_ms"], batch_nanos_sum_ms=d["batch_nanos_sum_ms"],
    removedA=d["removedA"], addedA=d["addedA"], splits=d["splits"], merges=d["merges"], splitAttempts=d["splitAttempts"],
    floodRuns=d["floodRuns"], floodVisitedCells=d["floodVisitedCells"], floodVisitedPages=d["floodVisitedPages"],
    pagesRebuilt=d["pagesRebuilt"], fallbackFloods=d["fallbackFloods"], fastNegated=d["fastNegated"],
    fastNegationMisses=d["fastNegationMisses"], ownerPagesReblocked=d["ownerPagesReblocked"],
    ownerCellsReblocked=d["ownerCellsReblocked"], ownerBlockRelabels=d["ownerBlockRelabels"],
    ownerReblockNanos_ms=f'{float(d["ownerReblockNanos"])/1e6:.3f}', ownerAdjacencyNanos_ms=f'{float(d["ownerAdjacencyNanos"])/1e6:.3f}',
    ownerFloodNanos_ms=f'{float(d["ownerFloodNanos"])/1e6:.3f}', ownerWarmNanos_ms=f'{float(d["ownerWarmNanos"])/1e6:.3f}',
    counter_scope="per_rep", aBefore=0, aAfter=7762392, groupsBefore=0, groupsAfter=1,
    isOpen=d["isOpen"], sealed=d["sealed"], verdictCached=d["verdictCached"], verifyOk=d["verifyOk"], verifyMs=d["verifyMs"],
    oracleMatch=d["oracleMatch"], oracleMs=d["oracleMs"], expectedA=7762392, expectedGroups="7762392",
    sizeMatch=d["sizeMatch"], status="completed",
    notes="reps=" + "/".join(f"{x:.2f}" for x in br) + " ms (large 2.2x variance between reps); n=2 only, treat as indicative; counters per rep; "
          + "ownerReblockNanos per rep = " + f'{float(d["ownerReblockNanos"])/1e6:.1f}' + " ms; " + d["notes"][:160])

# 5) batch destroy
d = rd["batch_destroy"]
br = [float(x) for x in bd_reps]
add(phase="batch_destroy", description="整批拆除：完整房间（基线 235,224 barrier / A=7,762,392）一次 applyChanges 拆除全部外壳 barrier",
    source="Shell200Lifecycle (this probe)", order="all_shell_barriers_passable_one_batch", n=len(br), reps=len(br), steps_completed=len(br), steps_total=len(br),
    total_ms=d["total_ms"], mean_ms=d["mean_ms"], min_ms=d["min_ms"], p50_ms=d["p50_ms"], p70_ms=d["p70_ms"], p80_ms=d["p80_ms"],
    p95_ms=d["p95_ms"], p99_ms=d["p99_ms"], max_ms=d["max_ms"], batch_nanos_sum_ms=d["batch_nanos_sum_ms"],
    removedA=d["removedA"], addedA=d["addedA"], splits=d["splits"], merges=d["merges"], splitAttempts=d["splitAttempts"],
    floodRuns=d["floodRuns"], floodVisitedCells=d["floodVisitedCells"], floodVisitedPages=d["floodVisitedPages"],
    pagesRebuilt=d["pagesRebuilt"], fallbackFloods=d["fallbackFloods"], fastNegated=d["fastNegated"],
    fastNegationMisses=d["fastNegationMisses"], ownerPagesReblocked=d["ownerPagesReblocked"],
    ownerCellsReblocked=d["ownerCellsReblocked"], ownerBlockRelabels=d["ownerBlockRelabels"],
    ownerReblockNanos_ms=f'{float(d["ownerReblockNanos"])/1e6:.3f}', ownerAdjacencyNanos_ms=f'{float(d["ownerAdjacencyNanos"])/1e6:.3f}',
    ownerFloodNanos_ms=f'{float(d["ownerFloodNanos"])/1e6:.3f}', ownerWarmNanos_ms=f'{float(d["ownerWarmNanos"])/1e6:.3f}',
    counter_scope="per_rep", aBefore=7762392, aAfter=0, groupsBefore=1, groupsAfter=0,
    isOpen="n/a", sealed="n/a", verdictCached="n/a", verifyOk=d["verifyOk"], verifyMs=d["verifyMs"],
    oracleMatch=d["oracleMatch"], oracleMs=d["oracleMs"], expectedA=0, expectedGroups="", sizeMatch=d["sizeMatch"], status="completed",
    notes="reps=" + "/".join(f"{x:.2f}" for x in br) + " ms; fresh complete room per rep (baseline map_fill + 235,224 barriers + rebuildIndexFromMap ~1.85-2.30 s per rep excluded); "
          + "one EngineChange.passable per barrier in one batch; A=0/groups=0; counters per rep; ownerPagesReblocked=2197 per rep; " + d["notes"][:120])

# 6) per-block destroy
d = rd["perblock_destroy"]
add(phase="perblock_destroy", description="逐格拆除：从完整房间按 source-distance 逆序逐块移除 235,224 个外壳 barrier（每步 1 个 passable）",
    source="Shell200Lifecycle steps CSV (recomputed from 235,224 raw rows)", order="reverse_source_distance",
    n=235224, reps=1, steps_completed=235224, steps_total=235224,
    total_ms=f'{destroy_stats["total_ms"]:.4f}', mean_ms=f'{destroy_stats["mean_ms"]:.6f}', min_ms=f'{destroy_stats["min_ms"]:.4f}',
    p50_ms=f'{destroy_stats["p50_ms"]:.4f}', p70_ms=f'{destroy_stats["p70_ms"]:.4f}', p80_ms=f'{destroy_stats["p80_ms"]:.4f}',
    p95_ms=f'{destroy_stats["p95_ms"]:.4f}', p99_ms=f'{destroy_stats["p99_ms"]:.4f}', max_ms=f'{destroy_stats["max_ms"]:.4f}',
    first_step_ms=f'{destroy_stats["first_step_ms"]:.4f}', last_step_ms=f'{destroy_stats["last_step_ms"]:.4f}',
    loop_wall_ms=f"{loop_destroy_ms:.2f}", batch_nanos_sum_ms=f'{destroy_sums["batch_nanos_sum_ms"]:.3f}',
    removedA=destroy_sums["removedA"], addedA=destroy_sums["addedA"], splits=destroy_sums["splits"], merges=destroy_sums["merges"],
    splitAttempts=destroy_sums["splitAttempts"], floodRuns=destroy_sums["floodRuns"], floodVisitedCells=destroy_sums["floodVisitedCells"],
    floodVisitedPages=destroy_sums["floodVisitedPages"], pagesRebuilt=destroy_sums["pagesRebuilt"], fallbackFloods=destroy_sums["fallbackFloods"],
    fastNegated=destroy_sums["fastNegated"], fastNegationMisses=destroy_sums["fastNegationMisses"],
    ownerPagesReblocked=destroy_sums["ownerPagesReblocked"], ownerCellsReblocked=destroy_sums["ownerCellsReblocked"],
    ownerBlockRelabels=destroy_sums["ownerBlockRelabels"], ownerReblockNanos_ms=f'{destroy_sums["ownerReblockNanos"]/1e6:.3f}',
    ownerAdjacencyNanos_ms=f'{destroy_sums["ownerAdjacencyNanos"]/1e6:.3f}', ownerFloodNanos_ms=f'{destroy_sums["ownerFloodNanos"]/1e6:.3f}',
    ownerWarmNanos_ms=f'{destroy_sums["ownerWarmNanos"]/1e6:.3f}', counter_scope="sum_over_steps",
    aBefore=7762392, aAfter=0, groupsBefore=1, groupsAfter=0, isOpen="n/a", sealed="n/a", verdictCached="n/a",
    verifyOk=d["verifyOk"], verifyMs=d["verifyMs"], oracleMatch=d["oracleMatch"], oracleMs=d["oracleMs"],
    expectedA=0, expectedGroups="", sizeMatch=d["sizeMatch"], status="completed",
    notes="COMPLETED 235,224/235,224 steps within 300 s cap. total/mean/percentiles = sum/percentiles of per-step WALL timers (nanoTime around applyChanges only; CSV/aCount/checkpoint overhead excluded). loop_wall_ms="
          + f"{loop_destroy_ms:.2f}" + " includes probe CSV overhead. batch_nanos_sum = engine BatchResult.nanos sum. A/groups at 25/50/75% removed = "
          + f"{destroy_ck[0.25][0]}/{destroy_ck[0.25][1]}, {destroy_ck[0.5][0]}/{destroy_ck[0.5][1]}, {destroy_ck[0.75][0]}/{destroy_ck[0.75][1]}. "
          + "verify/oracle taken after A=0; baseline map_fill+build excluded. " + d["notes"][-110:])

# ---------- write final CSV ----------
with open(os.path.join(b, "shell200_lifecycle.csv"), "w", encoding="utf-8", newline="") as f:
    w = csv.DictWriter(f, fieldnames=FINAL_COLS)
    w.writeheader()
    for r in rows:
        w.writerow(r)

# ---------- rewrite step CSVs with proper header into final names ----------
for src, dst in [("keep_create_steps_build.csv", "shell200_lifecycle_steps_create.csv"),
                 ("keep_destroy_steps.csv", "shell200_lifecycle_steps_destroy.csv")]:
    lines = open(os.path.join(b, "scratch", src), encoding="utf-8-sig").read().splitlines()
    data = [l for l in lines if l and l.split(",", 1)[0].isdigit()]
    with open(os.path.join(b, dst), "w", encoding="utf-8", newline="") as f:
        f.write(",".join(STEP_COLS) + "\n")
        f.write("\n".join(data) + "\n")

# ---------- markdown ----------
R = {r["phase"]: r for r in rows}


def rowline(phase, label):
    r = R[phase]
    return (f'| {label} | {r["n"]} | {float(r["total_ms"]):,.2f} | {float(r["mean_ms"]):,.4f} | {float(r["min_ms"]):,.4f} | '
            f'{float(r["p50_ms"]):,.4f} | {float(r["p70_ms"]):,.4f} / {float(r["p80_ms"]):,.4f} | {float(r["p95_ms"]):,.4f} | '
            f'{float(r["p99_ms"]):,.4f} | {float(r["max_ms"]):,.4f} |')


o = []
def p(x=""):
    o.append(x)

p("# Starbeam 1.1 — shell200 生命周期定向探针（`SHELL200_LIFECYCLE.md`）")
p()
p("> 2026-12-21 21:00–21:11 · 纯 Java 引擎探针 [`Shell200Lifecycle.java`](Shell200Lifecycle.java)，不启服务端/模组/存档。")
p("> 数据：[`shell200_lifecycle.csv`](shell200_lifecycle.csv)（6 行汇总）、[`shell200_lifecycle_steps_create.csv`](shell200_lifecycle_steps_create.csv)（235,224 步原始行）、[`shell200_lifecycle_steps_destroy.csv`](shell200_lifecycle_steps_destroy.csv)（235,224 步原始行）；日志 `shell200-lifecycle-create.log` / `shell200-lifecycle-destroy.log`；生成脚本 `make-lifecycle.py`。")
p("> 引擎：**最终 A+ 修复版 31E58568**（`bench-round2/lib/starbeam-engine-1.1-opt.jar`，SHA256 `2281190a…`；SealEngine.java `31E58568…CC91D206`；class `ef8cd0cd…`）。运行：Java 21，`-Xmx3G -XX:+UseSerialGC`，单 JVM，**机器空闲**（运行时无其它 java 进程，CPU load≈10%）。")
p("> 这是对 README 性能栏 **“初始基线重建 → 初始创建”** 的定向补充；不改动既有 `round2_*` / `perf.csv` / `PERF.md`。")
p()
p("## 0. 形状与口径")
p()
p("- **shell200（官方 placement）**：208³ 域；region 2..201；空气 interior 3..200（198³ = **7,762,392** 格）；外壳 barrier = 6 个面、每面 198² 格，共 **235,224** 格（坐标恰有一个轴 ∈ {2,201}，另两轴 ∈ 3..200）；源点 (101,101,101)。与 `Round2Bench` 的 `shell200` 完全同口径（不是旧 V11Bench 的 1024³/base0 摆放）。")
p("- **顺序**：`source_distance` = 按到源点 (101,101,101) 的平方距离升序、同距按 index 升序（复刻 `Geometry.orderedCells` / Round2Bench `shell_perblock_build`）；拆除为**逆序**。")
p("- **计时**：`applyChanges` 调用前后 `System.nanoTime()` 的 **wall 时间**，逐块阶段每步一个样本；`total_ms` = 各步 wall 计时**求和**；`mean = total/n`；分位数为 nearest-rank（`ceil(q·n)−1`）。oracle、verify、isOpen/verdict、map 填充、基线 rebuild 都**不计入**这些时间，单独列出。")
p("- **n 的含义**：一次性/整批阶段 `n` = 独立重复的 rep 数（每次全新 map/engine）；逐块阶段 `n` = 步数 235,224（每步一次 `applyChanges`，每个 `EngineChange` 只放/拆 1 格）。")
p("- **`BatchResult.nanos`**：引擎内部计时；`batch_nanos_sum_ms` 为各步 `BatchResult.nanos` 之和（或整批单次值），与 wall 计时并列。`owner*` 为引擎 `BatchResult` 的 owner/reblock 计数器（纳秒/格数，拆/建阶段合计；不同阶段可能重叠，**不要把它们相加当作墙钟**）。")
p("- **循环墙钟** `loop_wall_ms`：探针循环实际墙钟，包含每步 `aCount()`、CSV 拼写/刷新、checkpoint 打印等开销，**不是纯引擎时间**；仅用于说明 overhead。")
p("- `SEALED`：`SealEngine.isOpen(groupId)==false` 且 `verdictCached==true`。`verifyOk`：`e.verify().ok`；`oracleMatch`：`Arrays.equals(currentPartition(), oraclePartition())`；`sizeMatch`：groupSizes 与期望（完整 [7762392] / 空 []）一致且 A 总数匹配。")
p()
p("## 1. 结果总表（关键数字）")
p()
p("| 生命周期阶段 | n | total ms | mean ms | min ms | p50 ms | p70 / p80 ms | p95 ms | p99 ms | max ms |")
p("|---|---:|---:|---:|---:|---:|---:|---:|---:|---:|")
p(rowline("one_shot_create_rebuild [canonical]", "**一次性初始创建**（`rebuildIndexFromMap`，Round2 最终规范值）"))
p(rowline("one_shot_create_rebuild [idle confirm]", "一次性初始创建（本次空闲复测）"))
p(rowline("perblock_create", "**逐格初始创建**（全 PASSABLE → 逐格放壳；235,224 步）"))
p(rowline("batch_create", "整批初始创建（可选；全部 barrier 一批）"))
p(rowline("batch_destroy", "**整批拆除**（完整房间 → 一次拆全部 shell）"))
p(rowline("perblock_destroy", "**逐格拆除**（完整房间 → 逆序逐块拆；235,224 步）"))
p()
p("| 阶段 | 结束 A / 群数 | SEALED / isOpen | verify / oracle | 备注 |")
p("|---|---|---|---|---|")
p("| 一次性初始创建（canonical n=2） | 7,762,392 / 1 | 未测 isOpen（Round2 未记录） | verify=true, oracleMatch=true | p50 662.40 / 总 1,387.74 / p95 725.34；Round2 final 保留 |")
p("| 一次性初始创建（confirm n=3） | 7,762,392 / 1 | isOpen=false → **SEALED** | verify=true (745.3 ms), oracleMatch=true (3,377.4 ms) | reps 520.88/497.77/522.10 ms；map_fill 另计 |")
p("| 逐格初始创建 | 7,762,392 / 1 | isOpen=false → **SEALED** | verify=true (644.9 ms), oracleMatch=true (3,314.9 ms), sizeMatch=true | A/groups @25/50/75% = 778,159 / 2,252,889 / 4,171,825，始终 1 群 |")
p("| 整批初始创建（n=2） | 7,762,392 / 1 | isOpen=false → **SEALED** | verify=true (2,658.7 ms), oracleMatch=true (8,558.8 ms) | 两 rep 11,406 / 25,046 ms（差异大）；不推荐作主口径 |")
p("| 整批拆除（n=3） | **0 / 0** | n/a | verify=true (5.4 ms), oracleMatch=true (2.9 ms), sizeMatch=true | reps 17,828 / 22,136 / 24,237 ms；每 rep 的基线 build ~1.85–2.30 s 不计入 |")
p("| 逐格拆除（n=235,224） | **0 / 0** | n/a | verify=true (0.54 ms), oracleMatch=true (0.18 ms), sizeMatch=true | 在 300 s cap 内**完成**；A/groups @25/50/75% = 4,171,825 / 2,252,889 / 778,159 |")
p()

# phase details
pc = R["perblock_create"]
pd = R["perblock_destroy"]
p("## 2. 逐格初始创建（`perblock_create`）细节")
p()
p("- **n=235,224**；**`total_ms` = 5,590.00 ms**（235,224 个 per-step wall 计时之和）；**mean = 0.02377 ms/步 = 23.77 µs/步**。")
p("- 分位：min **0.0007 ms**、p50 **0.0119 ms**、p70 0.0356、p80 0.0460、p95 **0.0720 ms**、p99 **0.1144 ms**、max **7.3858 ms**（首步 0.0691、末步 0.0668）。")
p("- 与其它计时口径：engine `BatchResult.nanos` 合计 **5,545.42 ms**（比 wall 合计少 44.58 ms，即 per-call 计时包装开销）；探针循环墙钟 **6,851.87 ms**（含每步 `aCount()`、CSV 拼写/刷新等，约 +1,262 ms）；**纯引擎 applyChanges 请用 5,590.00 ms**。")
p("- 计数器合计（235,224 步）：`addedA=7,762,392`、`removedA=0`、`splits=0`、`merges=117,018`、`floodRuns=0`、`pagesRebuilt=0`、`fallbackFloods=0`、`fastNegated=0`、`fastNegationMisses=0`。**没有任何 flood / split**——逐格放壳只走 A+ 出现/合并与 owner reblock。")
p("- owner/reblock 计数器：`ownerPagesReblocked=592,687`、`ownerCellsReblocked=7,762,392`、`ownerBlockRelabels=117,018`、`ownerReblockNanos=1,161.55 ms`（占 5,590 ms 约 21%）；`ownerAdjacencyNanos=0`、`ownerFloodNanos=0`、`ownerWarmNanos=0`。")
p("- 过程：25% 步 A=778,159（1 群）；50% A=2,252,889（1 群）；75% A=4,171,825（1 群）；100% A=7,762,392（1 群）。**A 在 25% 时已开始出现，不是最后一步才出现**；全程 1 群、无 split。")
p("- 最终检查（不计入计时）：`verify()=true` 644.85 ms；`oraclePartition` 对比 `oracleMatch=true` 3,314.88 ms；`sizeMatch=true`；`isOpen=false` → **SEALED**；`verdictCached=true`；`isOpen` 调用耗时 260.13 ms（单独，不算入）。")
p()
p("## 3. 逐格拆除（`perblock_destroy`）细节")
p()
p("- **在 300 s cap 内完成 235,224/235,224 步**（实际约 117 s）。**`total_ms` = 111,875.11 ms**（per-step wall 之和）；**mean = 0.4756 ms/步 = 475.6 µs/步**。")
p("- 分位：min **0.0028 ms**、p50 **0.0280 ms**、p70 0.5592、p80 0.9004、p95 **1.9958 ms**、p99 **3.0795 ms**、max **21.5238 ms**（首步 3.0304、末步 0.0267）。")
p("- **分布是重尾/双峰**：多数步很便宜（p50 仅 28 µs），但 mean 被长尾拉到 0.476 ms；p95≈2 ms、p99≈3.1 ms、max 21.5 ms，并且 235,224 步中有 **115,285 次 flood**（splitAttempts=115,285，split/merge=0），flood 访问 **834,395,472 格**、660,169 页，pagesRebuilt=590,941，fallbackFloods=116；`fastNegated=1,733`、`fastNegationMisses=36`。**这正是“逐格拆壳”的代价：不是每步都贵，而是大量阴影列/页重算带来厚尾。**")
p("- 与其它计时口径：engine `BatchResult.nanos` 合计 **111,601.37 ms**（wall 111,875.11 ms，差 273.7 ms）；探针循环墙钟 **116,960.00 ms**（含 CSV 拼写/`aCount` 等，+5,085 ms）；基线 map_fill 10.34 ms + 完整基线 build 约 2 s 另计。")
p("- owner/reblock 合计：`ownerPagesReblocked=590,954`、`ownerCellsReblocked=1,039,964,456`、`ownerBlockRelabels=0`、`ownerReblockNanos=40,500.19 ms`、`ownerAdjacencyNanos=22,326.86 ms`、`ownerFloodNanos=61,043.80 ms`、`ownerWarmNanos=26,996.85 ms`（分阶段计时合计 > wall，阶段可能嵌套/重叠；仅列原始计数，不相加当墙钟）。")
p("- 过程：已拆 25% → A=4,171,825（1 群）；50% → 2,252,889（1 群）；75% → 778,159（1 群）；100% → **A=0 / groups=0**（全程 1 群到 0，无 split/merge）。")
p("- 最终检查：`verify()=true` 0.54 ms；`oracleMatch=true` 0.18 ms；`sizeMatch=true`。")
p()
p("## 4. 整批拆除（`batch_destroy`，n=3）细节")
p()
p("- 每次：全新完整房间（235,224 barrier；map_fill + rebuildIndexFromMap 约 1.85–2.30 s，**不计入**）→ 单次 `applyChanges` 传全部 235,224 个 `EngineChange.passable`。")
p("- reps：**17,828.31 / 22,135.64 / 24,236.59 ms** → n=3, **total 64,200.54 ms, mean 21,400.18, p50 22,135.64, p95 24,236.59, min 17,828.31, max 24,236.59**。")
p("- `BatchResult.nanos` 合计 64,200.47 ms（与 wall 合计几乎相同，差 0.07 ms）。")
p("- 计数器（每 rep）：`removedA=7,762,392`、`addedA=0`、`splits=0`、`floodRuns=0`、`pagesRebuilt=0`、`fallbackFloods=0`；`ownerPagesReblocked=2,197`、`ownerCellsReblocked=0`、`ownerReblockNanos=0.733 ms`。")
p("- 结果：**A=0 / groups=0**；`verify=true`（5.38 ms）、`oracleMatch=true`（2.94 ms）、`sizeMatch=true`。")
p("- 对比：**整批拆除（17.8–24.2 s）明显快于逐格拆除（111.9 s，约 5×）**，但仍远慢于一次性初始创建（0.52–0.66 s）——拆完整外壳本身就是高成本操作（A− 阴影列/重算），且三次 rep 有 ~36% 的波动（17.8→24.2 s）。")
p()
p("## 5. 一次性初始创建（`rebuildIndexFromMap`）与整批初始创建")
p()
p("- **canonical（Round2 最终，n=2，保留）**：`p50 662.40 ms`、`mean 693.87`、`min 662.40`、`max 725.34`、`total 1,387.74 ms`、`p95 725.34`；A=7,762,392/1；verify/oracle=true。来自 `round2_new_percentiles.csv` 的 `baseline_build/shell200`（Round2 final run，tag `new-aplusfix-31e58568`）。")
p("- **本次空闲确认（n=3）**：reps **520.88 / 497.77 / 522.10 ms** → p50 **520.88 ms**、mean 513.59、total **1,540.76 ms**、min 497.77、max 522.10；与 canonical 的 662.40 差约 20–25%（canonical 是当时与 twolevel 基准同机的轮次；本次机器空闲）。**README/旧报告继续保留 canonical 662.40/1,387.74 作规范值即可；空闲复测说明其可低至 ~0.50–0.52 s。**")
p("- **整批初始创建（可选，n=2）**：11,406.43 / 25,046.05 ms → total 36,452.49、mean 18,226.24、p50 11,406.43、min 11,406.43、max 25,046.05；A=7,762,392/1、SEALED、verify/oracle=true。比逐格（5,590 ms）慢 2–4.5×，且两 rep 差 2.2×，**不推荐**。")
p()
p("## 6. 怎么读 / README 建议")
p()
p("- 初始创建首选 **一次性 `rebuildIndexFromMap`**：canonical p50 **662.40 ms** / 总 1,387.74 ms（n=2；空闲复测 ~520.9 ms）。逐格初始创建（每步 1 格 barrier，235,224 步）**纯 applyChanges 合计 5,590.00 ms**（mean 23.77 µs/步，p50 0.0119 ms，p95 0.0720，p99 0.1144，max 7.39 ms）——比一次性重建慢约 8–11×，但它衡量的是“玩家逐格搭建”的引擎步进成本。整批放全部 barrier 反而 **11.4–25.0 s**（不可取）。")
p("- 拆除：整批一次拆 **17.8–24.2 s**（n=3，p50 22.14 s）；逐格逆序拆 **111.9 s**（n=235,224，mean 0.476 ms/步，p50 0.028 ms，p95 2.00 ms，p99 3.08 ms，max 21.52 ms）——两者都远慢于初始创建；逐格拆的 p50 具有误导性（大多数步便宜，但 115,285 次 flood / 8.34 亿格访问 / 59 万页重算把 mean/尾拉高）。")
p("- 计数/校验：逐格创建和逐格拆除最终都 **verify=true、oracleMatch=true、sizeMatch=true**；完整态 **SEALED (isOpen=false, verdictCached=true)**；拆除完成态 A=0/groups=0。")
p()
p("## 7. 限制 / 诚实说明")
p()
p("- 这是**纯引擎**探针：不含服务端 tick、插件 coalescing、网络、多线程争用、存档序列化；`owner*` 为引擎内部计数。")
p("- 一次性/整批阶段 n 较小：canonical n=2、confirm n=3、整批创建 n=2、整批拆除 n=3；整批创建/拆除的 rep 间波动大（2.2× / 1.36×），分位数只作量级参考。逐格阶段 n=235,224（样本充足），但每个阶段只跑了 1 次（run 内全部步）；首步/早期受 JIT/页拓扑构建影响，已在 warmup 中预热（warmup 不计入数据）。")
p("- `total_ms`（逐格）= 各步 wall 计时之和；`loop_wall_ms` 含探针 CSV/计数开销；`BatchResult.nanos` 是引擎内部计时；三者都列出，引用时请注明口径（README 用 `total_ms` / per-step wall 即可）。")
p("- 本次运行：create 阶段 21:00–21:02（109.9 s 含 warmup 43.9 s）；destroy 阶段 21:04–21:08（214.3 s 含 warmup 24.6 s；逐格拆 117 s 实际）。destroy 运行期间机器无其它重任务；但 batch restore/destroy 与逐格阶段之间仍有 JIT/GC 波动，已如实给出 reps。")
p("- 几何是 Round2Bench 的 **208³ 官方 placement**；不是旧 V11Bench 的 1024³/base0；不与旧 `perf.csv` 直接相减。")
p()
p("## 8. 复跑")
p()
p("```powershell")
p("$b = 'results\\v1.1\\bench-round2'  # 在 benchmark-suite 目录下运行；先编译")
p("javac -encoding UTF-8 -cp 'results\\v1.1\\bench\\lib\\starbeam-engine-1.1-final.jar;results\\v1.1\\bench\\lib\\starbeam-core-1.1-final.jar' -d \"$b\\out\" \"$b\\Shell200Lifecycle.java\"")
p("java -Xmx3G -XX:+UseSerialGC -Dround2.tag=shell200-lifecycle -Dround2.engine=opt-aplusfix-31e58568 -cp \"$b\\out;$b\\lib\\starbeam-engine-1.1-opt.jar;$b\\lib\\starbeam-core-1.1-opt.jar\" dev.starbeam.engine.Shell200Lifecycle --mode create --reps-rebuild 3 --reps-batch-create 2 --outdir \"$b\"")
p("java ... Shell200Lifecycle --mode destroy --reps-batch-destroy 3 --destroy-cap-seconds 300 --outdir \"$b\\scratch\\destroy_run\"")
p("python \"$b\\make-lifecycle.py\"")
p("```")
p("详见 `Shell200Lifecycle.java` 的 `--mode create|destroy|check|all` 与 `--destroy-cap-seconds`。")
p()

text = "\n".join(o) + "\n"
with open(os.path.join(b, "SHELL200_LIFECYCLE.md"), "w", encoding="utf-8") as f:
    f.write(text)
print("wrote shell200_lifecycle.csv, SHELL200_LIFECYCLE.md, steps CSVs; md lines", len(o))
