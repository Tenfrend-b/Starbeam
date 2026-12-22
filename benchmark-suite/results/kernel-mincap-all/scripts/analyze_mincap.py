#!/usr/bin/env python3
"""Aggregate minimal-cap mod results under results/kernel-mincap-all/.

Reads every summary/summary_*.csv (formal per-run rows), builds:
  - ../mincap_all.csv          one row per (engine, geometry, scenario, param): median/range + flags
  - ../mincap_all_runs.csv     every formal run (all original summary columns + tag, cap)
  - tables/baseline_17x4.csv   baseline long table (median)
  - tables/baseline_matrix_main_ms.csv   pivot geometry x engine (main_total_ms)
  - tables/baseline_existing_compare.csv fresh vs existing results/kernel-raised/mincap/mincap_table.csv
  - tables/edit_matrix_main_ms.csv       pivot (geometry,scenario,param) x engine
  - tables/edit_matrix_total_ms.csv      same for total_ms (main + settle)
  - tables/edit_matrix_flags.csv         sealed/completed/converged/ticks/cells per combo x engine
  - tables/edit_tick_stats.csv           per phase active-tick stats from raw/
  - tables/skips.csv                     planned-but-not-run combos and why
  - ../tables/MINCAP_TABLES.md           markdown tables for the report

Deterministic; no timings are invented.
"""
import csv
import glob
import os
import re
import statistics
import sys
from collections import defaultdict

HERE = os.path.dirname(os.path.abspath(__file__))
ROOT = os.path.dirname(HERE)
SUITE = os.path.dirname(os.path.dirname(ROOT))

ENGINES = ["gc5", "northstar", "adastra", "beyondoxygen"]
GEOS = ["box5", "box8", "box10", "box12", "box16", "box18", "box32", "shell64", "shell128",
        "shell200", "hall_x", "hall_y", "hall_z", "sphere9", "utube", "net4", "dumbbell"]
SMALL14 = [g for g in GEOS if g not in ("shell64", "shell128", "shell200")]
SCEN_ORDER = [("baseline", ""), ("idle_1s", ""), ("toggle_1", ""), ("batch_wall", "K=64"),
              ("batch_wall", "K=256"), ("batch_same_class", "K=64"), ("rate_sweep", "r=1"),
              ("rate_sweep", "r=4"), ("dumbbell_plug", "20cycles")]


def fnum(x):
    try:
        return float(x)
    except (TypeError, ValueError):
        return None


def read_summaries():
    runs = []
    for path in sorted(glob.glob(os.path.join(ROOT, "summary", "*.csv"))):
        tag = os.path.basename(path)[:-len(".csv")]
        if "smoke" in tag:
            continue
        with open(path, newline="", encoding="utf-8") as fh:
            for row in csv.DictReader(fh):
                row["_tag"] = tag
                runs.append(row)
    return runs


def choose_tag(tags, geo, scenario):
    """Prefer the warm shell64 baseline JVM pass when available (JIT-warm, matches existing mincap run order)."""
    tags = sorted(set(tags))
    if scenario == "baseline":
        if geo in ("shell64", "shell128", "shell200"):
            for t in tags:
                if "shellwarm" in t:
                    return t
        else:
            for t in tags:
                if "small_r5" in t:
                    return t
    return tags[0]


def aggregate(runs):
    bykey = defaultdict(list)
    for r in runs:
        key = (r["engine"], r["geometry"], r["scenario"], r["param"])
        bykey[key].append(r)
    agg = {}
    for key, rs in bykey.items():
        engine, geo, scenario, param = key
        tags = {r["_tag"] for r in rs}
        tag = choose_tag(tags, geo, scenario)
        rs = sorted([r for r in rs if r["_tag"] == tag], key=lambda r: int(r["run"]))
        main = [float(r["main_total_ms"]) for r in rs]
        tot = [float(r["total_ms"]) for r in rs]
        settle = [float(r["settle_total_ms"]) for r in rs]
        # representative run = the run whose main_total_ms is closest to the median
        med_main = statistics.median(main)
        rep = min(rs, key=lambda r: abs(float(r["main_total_ms"]) - med_main))
        def same(col):
            vals = sorted({r[col] for r in rs})
            return vals[0] if len(vals) == 1 else "mixed(" + "/".join(vals) + ")"
        a = {
            "engine": engine, "geometry": geo, "scenario": scenario, "param": param,
            "cap": rep["limit"], "main_total_ms": round(med_main, 6),
            "main_ticks": rep["main_ticks"],
            "settle_total_ms": round(statistics.median(settle), 6),
            "total_ms": round(statistics.median(tot), 6),
            "settle_ticks": rep["settle_ticks"], "edits_total": rep["edits_total"],
            "runs": len(rs), "warmups": rep["warmups"], "reps": rep["reps"],
            "main_total_ms_min": round(min(main), 6), "main_total_ms_max": round(max(main), 6),
            "total_ms_min": round(min(tot), 6), "total_ms_max": round(max(tot), 6),
            "sealed": same("sealed_end"), "completed": same("completed_end"),
            "converged": same("converged"), "rounds": same("rounds"),
            "cells_end": rep["cells_end"], "setup_ms": round(statistics.median([float(r["setup_ms"]) for r in rs]), 3),
            "notes": rep["note"], "_tag": tag, "_rep_run": rep["run"],
            "_main_runs": ";".join(r["main_total_ms"] for r in rs),
        }
        agg[key] = a
    return agg


def sort_key(key):
    engine, geo, scenario, param = key
    try:
        gi = GEOS.index(geo)
    except ValueError:
        gi = 99
    try:
        si = SCEN_ORDER.index((scenario, param))
    except ValueError:
        si = 99
    return (gi, si, ENGINES.index(engine) if engine in ENGINES else 9)


def write_csv(path, cols, rows):
    with open(path, "w", newline="", encoding="utf-8") as fh:
        w = csv.DictWriter(fh, fieldnames=cols, extrasaction="ignore")
        w.writeheader()
        for r in rows:
            w.writerow(r)


def md_table(headers, rows):
    out = ["| " + " | ".join(headers) + " |", "|" + "|".join(["---"] * len(headers)) + "|"]
    for r in rows:
        out.append("| " + " | ".join(str(x) for x in r) + " |")
    return "\n".join(out)


def fmt(v, nd=3):
    if v is None or v == "":
        return ""
    try:
        return f"{float(v):,.{nd}f}"
    except (TypeError, ValueError):
        return str(v)


def main():
    runs = read_summaries()
    agg = aggregate(runs)
    keys = sorted(agg, key=sort_key)

    # ---------- mincap_all.csv ----------
    all_cols = ["engine", "geometry", "scenario", "param", "cap", "main_total_ms", "main_ticks",
                "settle_total_ms", "total_ms", "settle_ticks", "edits_total", "runs", "warmups", "reps",
                "main_total_ms_min", "main_total_ms_max", "total_ms_min", "total_ms_max",
                "sealed", "completed", "converged", "rounds", "cells_end", "setup_ms", "notes"]
    rows = [dict(agg[k]) for k in keys]
    write_csv(os.path.join(ROOT, "mincap_all.csv"), all_cols, rows)

    # ---------- mincap_all_runs.csv ----------
    run_cols = ["tag", "engine", "geometry", "scenario", "param", "cap", "run", "warmups", "reps",
                "main_ticks", "settle_ticks", "edits_total", "init_ms", "setup_ms", "main_total_ms",
                "settle_total_ms", "total_ms", "main_mean_tick_ms", "main_p50_tick_ms", "main_p95_tick_ms",
                "main_p99_tick_ms", "main_max_tick_ms", "active_ticks", "rounds", "sealed_main_end",
                "sealed_end", "completed_end", "leak_end", "cells_end", "limit", "converged", "note"]
    run_rows = []
    for r in runs:
        d = {c: r.get(c, "") for c in run_cols}
        d["tag"] = r["_tag"]
        d["cap"] = r.get("limit", "")
        run_rows.append(d)
    run_rows.sort(key=lambda d: (sort_key((d["engine"], d["geometry"], d["scenario"], d["param"])), d["tag"], int(d["run"])))
    write_csv(os.path.join(ROOT, "mincap_all_runs.csv"), run_cols, run_rows)

    tables_dir = os.path.join(ROOT, "tables")
    os.makedirs(tables_dir, exist_ok=True)

    # ---------- baseline long + pivot ----------
    base = [agg[k] for k in keys if agg[k]["scenario"] == "baseline"]
    write_csv(os.path.join(tables_dir, "baseline_17x4.csv"),
              ["engine", "geometry", "cap", "main_total_ms", "main_ticks", "main_total_ms_min",
               "main_total_ms_max", "runs", "sealed", "completed", "cells_end", "notes"], base)

    pivot = {}
    for a in base:
        pivot.setdefault(a["geometry"], {})[a["engine"]] = a
    bm_rows = []
    for g in GEOS:
        d = pivot.get(g, {})
        if not d:
            continue
        bm_rows.append({
            "geometry": g,
            "gc5_ms": d.get("gc5", {}).get("main_total_ms", ""),
            "northstar_ms": d.get("northstar", {}).get("main_total_ms", ""),
            "northstar_ticks": d.get("northstar", {}).get("main_ticks", ""),
            "adastra_ms": d.get("adastra", {}).get("main_total_ms", ""),
            "beyondoxygen_ms": d.get("beyondoxygen", {}).get("main_total_ms", ""),
            "gc5_cap": d.get("gc5", {}).get("cap", ""),
            "northstar_cap": d.get("northstar", {}).get("cap", ""),
            "adastra_cap": d.get("adastra", {}).get("cap", ""),
            "beyondoxygen_cap": d.get("beyondoxygen", {}).get("cap", ""),
            "sealed_all": "1" if all(d.get(e, {}).get("sealed", "0") == "1" for e in ENGINES) else "see flags",
            "runs": ";".join(f"{e}:{d.get(e, {}).get('runs', '?')}" for e in ENGINES),
        })
    write_csv(os.path.join(tables_dir, "baseline_matrix_main_ms.csv"),
              ["geometry", "gc5_ms", "northstar_ms", "northstar_ticks", "adastra_ms", "beyondoxygen_ms",
               "gc5_cap", "northstar_cap", "adastra_cap", "beyondoxygen_cap", "sealed_all", "runs"], bm_rows)

    # ---------- compare fresh vs existing mincap six ----------
    existing = {}
    expath = os.path.join(SUITE, "results", "kernel-raised", "mincap", "mincap_table.csv")
    if os.path.exists(expath):
        with open(expath, newline="", encoding="utf-8-sig") as fh:
            for r in csv.DictReader(fh):
                existing[(r["engine"], r["geometry"])] = r
    ec_rows = []
    for g in ["box10", "net4", "box16", "shell64", "shell128", "shell200"]:
        for e in ENGINES:
            old = existing.get((e, g))
            new = agg.get((e, g, "baseline", ""))
            if not old or not new:
                continue
            o = float(old["main_total_ms"]); n = float(new["main_total_ms"])
            ec_rows.append({"engine": e, "geometry": g, "existing_ms": old["main_total_ms"],
                            "fresh_ms": new["main_total_ms"], "ratio_fresh_over_existing": round(n / o, 3),
                            "existing_ticks": old["main_ticks"], "fresh_ticks": new["main_ticks"],
                            "existing_source": old["source"], "fresh_tag": new["_tag"]})
    write_csv(os.path.join(tables_dir, "baseline_existing_compare.csv"),
              ["engine", "geometry", "existing_ms", "fresh_ms", "ratio_fresh_over_existing",
               "existing_ticks", "fresh_ticks", "existing_source", "fresh_tag"], ec_rows)

    # ---------- edit pivots ----------
    edits = [agg[k] for k in keys if agg[k]["scenario"] != "baseline"]
    # effective K parse
    def keff(a):
        m = re.search(r"effective (\d+) of (\d+)", a["notes"])
        if m:
            return m.group(1) + "/" + m.group(2)
        if a["scenario"] == "batch_same_class":
            return a["edits_total"]
        return ""
    ep = {}
    for a in edits:
        ep.setdefault((a["geometry"], a["scenario"], a["param"]), {})[a["engine"]] = a
    em_rows, et_rows, ef_rows = [], [], []
    for (g, sc, pa), d in sorted(ep.items(), key=lambda kv: (GEOS.index(kv[0][0]) if kv[0][0] in GEOS else 99,
                                                             SCEN_ORDER.index((kv[0][1], kv[0][2])) if (kv[0][1], kv[0][2]) in SCEN_ORDER else 99)):
        rep = next(iter(d.values()))
        em_rows.append({"geometry": g, "scenario": sc, "param": pa, "edits_total": rep["edits_total"],
                        "k_eff": keff(rep),
                        **{f"{e}_ms": d[e]["main_total_ms"] if e in d else "" for e in ENGINES}})
        et_rows.append({"geometry": g, "scenario": sc, "param": pa, "edits_total": rep["edits_total"],
                        "k_eff": keff(rep),
                        **{f"{e}_ms": d[e]["total_ms"] if e in d else "" for e in ENGINES}})
        for e in ENGINES:
            if e in d:
                a = d[e]
                ef_rows.append({"engine": e, "geometry": g, "scenario": sc, "param": pa,
                                "cap": a["cap"], "sealed": a["sealed"], "completed": a["completed"],
                                "converged": a["converged"], "rounds": a["rounds"],
                                "main_ticks": a["main_ticks"], "settle_ticks": a["settle_ticks"],
                                "main_total_ms": a["main_total_ms"], "settle_total_ms": a["settle_total_ms"],
                                "total_ms": a["total_ms"], "edits_total": a["edits_total"],
                                "cells_end": a["cells_end"], "runs": a["runs"]})
    write_csv(os.path.join(tables_dir, "edit_matrix_main_ms.csv"),
              ["geometry", "scenario", "param", "edits_total", "k_eff"] + [f"{e}_ms" for e in ENGINES], em_rows)
    write_csv(os.path.join(tables_dir, "edit_matrix_total_ms.csv"),
              ["geometry", "scenario", "param", "edits_total", "k_eff"] + [f"{e}_ms" for e in ENGINES], et_rows)
    write_csv(os.path.join(tables_dir, "edit_matrix_flags.csv"),
              ["engine", "geometry", "scenario", "param", "cap", "sealed", "completed", "converged", "rounds",
               "main_ticks", "settle_ticks", "main_total_ms", "settle_total_ms", "total_ms", "edits_total",
               "cells_end", "runs"], ef_rows)

    # ---------- tick stats from raw/ ----------
    tick_stats = []
    for path in sorted(glob.glob(os.path.join(ROOT, "raw", "edits_*.csv"))):
        tag = os.path.basename(path)[:-len(".csv")]
        groups = defaultdict(list)
        with open(path, newline="", encoding="utf-8") as fh:
            for r in csv.DictReader(fh):
                if not r["run"].lstrip("-").isdigit() or int(r["run"]) < 1:
                    continue  # formal runs only (raw includes warmups as run<=0)
                key = (r["engine"], r["geometry"], r["scenario"], r["param"], int(r["run"]), r["phase"])
                groups[key].append(r)
        for key, rs in groups.items():
            rs.sort(key=lambda x: int(x["tick"]))
            ms = [(int(x["tick"]), float(x["compute_ms"]), x["work"], x["note"]) for x in rs]
            act = [m for m in ms if m[1] > 0]
            works = defaultdict(int)
            for m in act:
                works[m[2]] += 1
            mx = max(ms, key=lambda m: m[1]) if ms else (0, 0, "", "")
            tick_stats.append({
                "tag": tag, "engine": key[0], "geometry": key[1], "scenario": key[2], "param": key[3],
                "run": key[4], "phase": key[5], "ticks": len(ms), "active_ticks": len(act),
                "sum_ms": round(sum(m[1] for m in ms), 6),
                "first_active_tick_ms": round(next((m[1] for m in act), 0.0), 6),
                "last_active_tick_ms": round(next((m[1] for m in reversed(act)), 0.0), 6),
                "max_tick_ms": round(mx[1], 6), "max_tick": mx[0], "max_work": mx[2], "max_note": mx[3][:220],
                "works": ",".join(f"{k}:{v}" for k, v in sorted(works.items())),
                "state": ",".join(sorted({f"{x['sealed']}/{x['completed']}" for x in rs})),
            })
    tick_stats.sort(key=lambda d: (sort_key((d["engine"], d["geometry"], d["scenario"], d["param"])), d["run"], 0 if d["phase"] == "main" else 1))
    write_csv(os.path.join(tables_dir, "edit_tick_stats.csv"),
              ["tag", "engine", "geometry", "scenario", "param", "run", "phase", "ticks", "active_ticks",
               "sum_ms", "first_active_tick_ms", "last_active_tick_ms", "max_tick_ms", "max_tick", "max_work",
               "max_note", "works", "state"], tick_stats)

    # ---------- shell per-phase breakdown (leak scan vs sealed scan / bakes / rounds) ----------
    byphase = defaultdict(list)
    for r in tick_stats:
        if r["geometry"] in ("shell64", "shell128", "shell200"):
            byphase[(r["geometry"], r["scenario"], r["param"], r["engine"], r["phase"])].append(r)
    brk = []
    for (g, sc, pa, e, ph), rs in byphase.items():
        brk.append({"geometry": g, "scenario": sc, "param": pa, "engine": e, "phase": ph,
                    "runs": len(rs), "ticks": rs[0]["ticks"], "active_ticks": rs[0]["active_ticks"],
                    "sum_ms_mean": round(statistics.mean(float(x["sum_ms"]) for x in rs), 3),
                    "sum_ms_min": round(min(float(x["sum_ms"]) for x in rs), 3),
                    "sum_ms_max": round(max(float(x["sum_ms"]) for x in rs), 3),
                    "max_tick_ms": round(max(float(x["max_tick_ms"]) for x in rs), 3),
                    "max_work": rs[0]["max_work"],
                    "states_seen": ",".join(sorted({x["state"] for x in rs}))})
    brk.sort(key=lambda d: (GEOS.index(d["geometry"]), SCEN_ORDER.index((d["scenario"], d["param"])),
                            ENGINES.index(d["engine"]), 0 if d["phase"] == "main" else 1))
    write_csv(os.path.join(tables_dir, "shell_phase_breakdown.csv"),
              ["geometry", "scenario", "param", "engine", "phase", "runs", "ticks", "active_ticks",
               "sum_ms_mean", "sum_ms_min", "sum_ms_max", "max_tick_ms", "max_work", "states_seen"], brk)

    # ---------- dumbbell_plug per-tick cells (shows the 2-group / 1-group merge from the source side) ----------
    db_rows = []
    for path in sorted(glob.glob(os.path.join(ROOT, "raw", "edits_small_*.csv"))):
        with open(path, newline="", encoding="utf-8") as fh:
            for r in csv.DictReader(fh):
                if r["geometry"] == "dumbbell" and r["scenario"] == "dumbbell_plug" and r["run"] == "1" and r["phase"] == "main":
                    t = int(r["tick"])
                    if t <= 4 or t in (19, 20, 21, 38, 39):
                        db_rows.append({"engine": r["engine"], "tick": t, "compute_ms": r["compute_ms"],
                                        "sealed": r["sealed"], "completed": r["completed"], "cells": r["cells"],
                                        "rounds": r["rounds"],
                                        "note": r["note"].split(" | ")[0][:160]})
    db_rows.sort(key=lambda d: (ENGINES.index(d["engine"]), d["tick"]))
    write_csv(os.path.join(tables_dir, "dumbbell_plug_ticks.csv"),
              ["engine", "tick", "compute_ms", "sealed", "completed", "cells", "rounds", "note"], db_rows)

    # ---------- skips / not-run ----------
    skip_path = os.path.join(tables_dir, "skips.csv")
    if os.path.exists(skip_path):
        pass  # authored separately; keep as is

    # ---------- markdown tables ----------
    md = []
    md.append("# Minimal-cap mod tables (auto-generated by scripts/analyze_mincap.py)\n")
    md.append("All values are medians of formal runs (W=1,R=2 for the 14 small/medium shapes and shell64 edit "
              "runs; W=0,R=1 cold single pass for shell128/shell200). `--caps minimal`: cap = "
              "max(default, N+4096). `main_total_ms` = sum of compute over main ticks (leak scans where the "
              "edit opens the top skin); `total_ms` also includes settle ticks.\n")
    md.append("## A. Baseline, all 17 geometries x 4 mod ports (main_total_ms, ms)\n")
    heads = ["geometry", "GC5", "Northstar", "Northstar ticks", "AdAstra", "beyond-oxygen", "cap GC5 / N / AdA / beyond"]
    trows = []
    for r in bm_rows:
        trows.append([f"`{r['geometry']}`", fmt(r["gc5_ms"]), fmt(r["northstar_ms"]), r["northstar_ticks"],
                      fmt(r["adastra_ms"]), fmt(r["beyondoxygen_ms"]),
                      f"{r['gc5_cap']} / {r['northstar_cap']} / {r['adastra_cap']} / {r['beyondoxygen_cap']}"])
    md.append(md_table(heads, trows))
    md.append("\n* AdAstra has no sealed boolean (always `sealed=0`), `completed=1` means its queue ran dry "
              "(natural exhaustion, `< cap`); GC5/Northstar/beyond all `sealed=1, completed=1`.\n")
    md.append("\n## B. Edit scenarios: main_total_ms (ms) by geometry / action\n")
    md.append("Scenarios: `toggle_1` = top-centre skin cell removed on even ticks, restored on odd ticks "
              "(T=100 ticks for the 14 non-shell shapes, T=20 for shell64/128/200); `batch_wall K=64/256` = "
              "K nearest topSkin cells removed then restored, 3 cycles (6 ticks; K truncated to topSkin count); "
              "`batch_same_class K=64` = one batch of 64 same-class re-types, bitmap unchanged; "
              "`dumbbell_plug` = 9 plug cells toggled, 40 ticks; `rate_sweep r=1/4` = r topSkin cells toggled "
              "per tick for 20 ticks.\n")
    eheads = ["geometry", "scenario", "param", "k_eff", "GC5", "Northstar", "AdAStra", "beyond-oxygen"]
    md.append(md_table(eheads, [[f"`{r['geometry']}`", r["scenario"], r["param"], r["k_eff"],
                                 fmt(r["gc5_ms"]), fmt(r["northstar_ms"]), fmt(r["adastra_ms"]),
                                 fmt(r["beyondoxygen_ms"])] for r in em_rows]))
    md.append("\n### B2. Edit scenarios: total_ms (main + settle)\n")
    md.append(md_table(eheads, [[f"`{r['geometry']}`", r["scenario"], r["param"], r["k_eff"],
                                 fmt(r["gc5_ms"]), fmt(r["northstar_ms"]), fmt(r["adastra_ms"]),
                                 fmt(r["beyondoxygen_ms"])] for r in et_rows]))
    md.append("\n### B3. Edit flags (sealed / completed / converged; settle ticks)\n")
    fheads = ["geometry", "scenario", "param", "engine", "sealed", "completed", "converged", "rounds",
              "main/settle ticks", "cells_end"]
    md.append(md_table(fheads, [[f"`{r['geometry']}`", r["scenario"], r["param"], r["engine"], r["sealed"],
                                 r["completed"], r["converged"], r["rounds"],
                                 f"{r['main_ticks']}/{r['settle_ticks']}", r["cells_end"]] for r in ef_rows]))
    with open(os.path.join(tables_dir, "MINCAP_TABLES.md"), "w", encoding="utf-8") as fh:
        fh.write("\n".join(md) + "\n")
    print("wrote", len(rows), "aggregate rows,", len(run_rows), "formal run rows,", len(tick_stats), "tick stats")
    print("tags:", ", ".join(sorted({r['_tag'] for r in runs})))


if __name__ == "__main__":
    main()
