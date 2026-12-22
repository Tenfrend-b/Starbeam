#!/usr/bin/env python3
"""Tabulate Starbeam 1.1 Round-2 benchmark outputs (round2_*.csv) for the report.

Usage:
  python analyze-round2.py [--v11 <results/v1.1 dir>] [--tables <out.md>]

Reads round2_percentiles.csv (baseline), round2_new_percentiles.csv, round2_ab_*_percentiles.csv,
round2_perf.csv (for checks/env). Prints markdown tables and optionally writes them to a file.
No third-party dependencies (csv/glob/argparse only).
"""
import argparse
import csv
import glob
import os
import sys


def read_csv(path):
    if not os.path.exists(path):
        return []
    with open(path, newline="", encoding="utf-8-sig") as f:
        return list(csv.DictReader(f))


def as_float(v, default=0.0):
    try:
        return float(v)
    except (TypeError, ValueError):
        return default


def as_int(v, default=0):
    try:
        return int(float(v))
    except (TypeError, ValueError):
        return default


def fnum(v, nd=3):
    try:
        x = float(v)
    except (TypeError, ValueError):
        return "-"
    return f"{x:,.{nd}f}"


def by_id(rows):
    return {r["series_id"]: r for r in rows}


def table(headers, rows, aligns=None):
    out = ["| " + " | ".join(headers) + " |"]
    out.append("|" + "|".join(["---"] * len(headers)) + "|")
    for row in rows:
        out.append("| " + " | ".join(str(c) for c in row) + " |")
    return "\n".join(out)


def load_checks(v11, name="round2_perf.csv"):
    rows = read_csv(os.path.join(v11, name))
    checks = [r for r in rows if r.get("kind") == "check"]
    env = {r.get("op"): r.get("notes") for r in rows if r.get("kind") == "env"}
    return checks, env


def main():
    ap = argparse.ArgumentParser()
    ap.add_argument("--v11", default=os.path.join(os.path.dirname(os.path.dirname(os.path.abspath(__file__)))))
    ap.add_argument("--tables", default="")
    args = ap.parse_args()
    v11 = args.v11
    out = []

    def p(s=""):
        out.append(s)

    base = by_id(read_csv(os.path.join(v11, "round2_percentiles.csv")))
    newp = by_id(read_csv(os.path.join(v11, "round2_new_percentiles.csv")))
    fn_off = by_id(read_csv(os.path.join(v11, "round2_new_fn_off_percentiles.csv")))
    ab = {}
    for path in sorted(glob.glob(os.path.join(v11, "round2_ab_*_percentiles.csv"))):
        s = os.path.basename(path)[len("round2_ab_"):-len("_percentiles.csv")]
        ab[s] = by_id(read_csv(path))

    shapes = ["box5", "box8", "box10", "box12", "box16", "box18", "box32", "shell64", "shell128", "shell200",
              "hall_x", "hall_y", "hall_z", "sphere9", "utube", "net4", "dumbbell"]
    syn = ["pipegrid", "pipegrid_z16", "manifold", "manifold_cut3", "thinwall"]

    def row_for(tbl, prefix, shape, cols):
        r = tbl.get(f"{prefix}/{shape}")
        if not r:
            return None
        return [r.get(c, "") for c in cols]

    # ---------------- correctness ----------------
    checks, env = load_checks(v11)
    p("## Correctness (baseline run)")
    p()
    if checks:
        ver = [c for c in checks if c.get("verifyOk") not in ("", "skipped")]
        eng_or = [c for c in checks if c.get("oracleMatch") not in ("", "skipped")]
        o2 = [c for c in checks if c.get("oracle2A", "") != ""]
        p(f"- check rows: **{len(checks)}**; verify() calls: **{len(ver)}** "
          f"(ok={sum(1 for c in ver if c['verifyOk']=='true')}); engine oraclePartition comparisons: **{len(eng_or)}** "
          f"(match={sum(1 for c in eng_or if c['oracleMatch']=='true')}); independent-oracle comparisons: **{len(o2)}** "
          f"(sizeMatch true={sum(1 for c in o2 if c['sizeMatch']=='true')}).")
        bad = [c for c in checks if c.get("verifyOk") == "false" or c.get("oracleMatch") == "false"
               or c.get("sizeMatch") == "false"]
        p(f"- failing check rows: **{len(bad)}**")
        if bad:
            for c in bad[:20]:
                p(f"  - {c.get('scenario')}/{c.get('phase')}/{c.get('op')} sizes={c.get('groupSizes')} exp={c.get('expectedGroups')}")
    else:
        p("- (no round2_perf.csv found)")
    p(f"- result env: {env.get('result','(missing)')}")
    p()

    # ---------------- geometry / action summary ----------------
    perf_rows = read_csv(os.path.join(v11, "round2_perf.csv"))
    split_groups = {}
    for r in perf_rows:
        if r.get("kind") != "check" or r.get("phase") != "wall_perblock_build":
            continue
        notes = r.get("notes", "")
        if "order=ordered placed=" in notes and r.get("expectedGroups", "") != "":
            # keep the latest checkpoint for a given shape/cycle (largest placed); cycle 0 wins
            if r.get("cycle") == "0":
                key = r.get("scenario")
                prev = split_groups.get(key)
                if prev is None or r.get("expectedGroups") != prev:
                    split_groups[key] = r.get("expectedGroups")
    p("## Official 17 geometry & action summary")
    p()
    hdr = ["shape", "dims", "A0", "baseline groups", "barrier cells", "wall cells W", "A after wall", "groups after wall", "wall split sizes", "shadow length"]
    rows = []
    for s in shapes:
        b = base.get(f"baseline_build/{s}")
        w = base.get(f"wall_perblock_build/{s}")
        sh = base.get(f"shadow_break/{s}")
        shb = base.get(f"shell_perblock_build/{s}")
        if not b:
            continue
        a0 = as_int(b.get("aAfter"))
        base_groups = as_int(b.get("groupsAfter"))
        wall_w = (a0 - as_int(w.get("aAfter"))) if w else 0
        wall_a = as_int(w.get("aAfter")) if w else 0
        wall_g = as_int(w.get("groupsAfter")) if w else 0
        shadow_len = (a0 - as_int(sh.get("aAfter"))) if sh else 0
        barrier_cells = shb["n"] if shb else "-"
        dims = ""
        rows.append([s, dims, a0, base_groups, barrier_cells, wall_w, wall_a, wall_g, split_groups.get(s, "-"), shadow_len])
    p(table(hdr, rows))
    p()

    # ---------------- baseline build ----------------
    p("## Baseline build: rebuildIndexFromMap per official shape")
    p()
    hdr = ["shape", "n", "total ms", "mean ms", "p50 ms", "min ms", "max ms"]
    rows = []
    for s in shapes:
        r = base.get(f"baseline_build/{s}")
        if r:
            rows.append([s, r["n"], fnum(r["total_ms"]), fnum(r["mean_ms"]), fnum(r["p50_ms"]), fnum(r["min_ms"]), fnum(r["max_ms"])])
    p(table(hdr, rows))
    p()

    # ---------------- wall per-block build/destroy ----------------
    def pct_table(tbl, prefix, label, shapes_list, extra_cols=(), note=""):
        hdr = ["shape", "n", "total ms", "mean ms", "p50 ms", "p70 ms", "p80 ms", "p95 ms", "p99 ms", "max ms"] + list(extra_cols)
        rows = []
        for s in shapes_list:
            r = tbl.get(f"{prefix}/{s}")
            if not r:
                continue
            row = [s, r["n"], fnum(r["total_ms"]), fnum(r["mean_ms"], 4), fnum(r["p50_ms"], 4), fnum(r["p70_ms"], 4),
                   fnum(r["p80_ms"], 4), fnum(r["p95_ms"], 4), fnum(r["p99_ms"], 4), fnum(r["max_ms"], 4)]
            for c in extra_cols:
                row.append(r.get(c, ""))
            rows.append(row)
        p(f"### {label}")
        if note:
            p()
            p(note)
        p()
        if rows:
            p(table(hdr, rows))
        else:
            p("(no rows)")
        p()
        return rows

    p("## Per-block wall construction & destruction (all 17 official shapes)")
    p()
    pct_table(base, "wall_perblock_build", "Per-block wall build, ORDERED (row-major y/z)", shapes,
              ["splits", "floodRuns"])
    pct_table(base, "wall_perblock_destroy", "Per-block wall destroy, ordered (reverse build order)", shapes,
              ["splits", "floodRuns"])
    pct_table(base, "wall_perblock_build_rand", "Per-block wall build, RANDOM order", shapes, ["splits", "floodRuns"])
    pct_table(base, "wall_perblock_destroy_rand", "Per-block wall destroy, random order (reverse of random build order)", shapes,
              ["splits", "floodRuns"])

    # ---------------- shell per-block ----------------
    p("## Per-block shell construction & destruction (from all-passable, one block per op)")
    p()
    pct_table(base, "shell_perblock_build", "Per-block shell build (source-distance order)", shapes, ["removedA", "addedA", "floodRuns"])
    pct_table(base, "shell_perblock_destroy", "Per-block shell destroy (reverse source-distance order)", shapes,
              ["removedA", "addedA", "splits", "floodRuns"])

    # ---------------- fast wall ----------------
    p("## Fast wall build / break (batch operations)")
    p()
    pct_table(base, "wall_rows_build", "Fast wall build, ROW-BY-ROW (one y-row per batch)", shapes, ["splits", "floodRuns"])
    pct_table(base, "wall_randbatch_build", "Fast wall build, RANDOM batches (small shapes adaptive batch, big shapes 64)", shapes,
              ["splits", "floodRuns"])
    pct_table(base, "wall_batch_build", "Fast wall build, WHOLE WALL in one batch", shapes, ["splits", "floodRuns"])
    pct_table(base, "wall_batch_break", "Fast wall break, WHOLE WALL in one batch (after rows/randbatch/batch cycles)", shapes,
              ["splits", "floodRuns"])
    pct_table(base, "wall_rows_break", "Fast wall break, ROW-BY-ROW (after batch build)", shapes, ["splits", "floodRuns"])
    pct_table(base, "door_open", "Door open (1-cell A+1 in centre of full wall)", shapes, ["splits", "merges", "floodRuns"])
    pct_table(base, "door_close", "Door close (1-cell A-1 -> re-split)", shapes, ["splits", "merges", "floodRuns"])

    # rollups
    p("### Rollup (all shapes pooled)")
    p()
    hdr = ["series", "n", "total ms", "mean ms", "p50 ms", "p70 ms", "p80 ms", "p95 ms", "p99 ms", "max ms", "splits", "floodRuns", "fastNegated", "fastNegationMisses"]
    roll = []
    for prefix in ["wall_perblock_build", "wall_perblock_destroy", "wall_perblock_build_rand", "wall_perblock_destroy_rand", "shell_perblock_build", "shell_perblock_destroy",
                   "wall_rows_build", "wall_randbatch_build", "wall_batch_build", "wall_batch_break", "wall_rows_break",
                   "door_open", "door_close", "interior_put", "interior_remove", "shadow_break", "shadow_repair"]:
        r = base.get(f"{prefix}/*")
        if r:
            roll.append([prefix, r["n"], fnum(r["total_ms"]), fnum(r["mean_ms"], 4), fnum(r["p50_ms"], 4), fnum(r["p70_ms"], 4),
                         fnum(r["p80_ms"], 4), fnum(r["p95_ms"], 4), fnum(r["p99_ms"], 4), fnum(r["max_ms"], 4),
                         r.get("splits", ""), r.get("floodRuns", ""), r.get("fastNegated", ""), r.get("fastNegationMisses", "")])
    p(table(hdr, roll))
    p()

    # ---------------- interior / shadow ----------------
    p("## Interior A-1 / A+1 and shadow break / repair (single ops, reps pooled per shape)")
    p()
    for prefix, label in [("interior_put", "interior A-1 (put block at centre)"), ("interior_remove", "interior A+1 (remove block)"),
                          ("shadow_break", "shadow break (remove face-centre shell / wall cell)"),
                          ("shadow_repair", "shadow repair (restore barrier)")]:
        pct_table(base, prefix, label, shapes)

    # ---------------- synthetic ----------------
    p("## Synthetic shapes")
    p()
    pct_table(base, "baseline_build", "baseline build (synthetic)", syn)
    pct_table(base, "wall_perblock_build", "per-block wall build ordered (synthetic)", syn, ["splits", "floodRuns"])
    pct_table(base, "wall_perblock_destroy", "per-block wall destroy ordered (synthetic)", syn, ["splits", "floodRuns"])
    pct_table(base, "wall_perblock_build_rand", "per-block wall build random (synthetic)", syn, ["splits", "floodRuns"])
    pct_table(base, "wall_perblock_destroy_rand", "per-block wall destroy random (synthetic)", syn, ["splits", "floodRuns"])
    pct_table(base, "wall_rows_build", "row-batch wall build (synthetic)", syn, ["splits", "floodRuns"])
    pct_table(base, "wall_randbatch_build", "random-batch wall build (synthetic)", syn, ["splits", "floodRuns"])
    pct_table(base, "wall_batch_build", "whole-wall batch build (synthetic)", syn, ["splits", "floodRuns"])
    pct_table(base, "wall_batch_break", "whole-wall batch break (synthetic)", syn, ["splits", "floodRuns"])
    pct_table(base, "wall_rows_break", "row-by-row break (synthetic)", syn, ["splits", "floodRuns"])
    pct_table(base, "door_open", "door open (synthetic)", syn, ["splits", "merges", "floodRuns"])
    pct_table(base, "door_close", "door close (synthetic)", syn, ["splits", "merges", "floodRuns"])
    pct_table(base, "interior_put", "interior A-1 (synthetic)", syn)
    pct_table(base, "interior_remove", "interior A+1 (synthetic)", syn)

    # ---------------- incremental ----------------
    p("## Incremental rooms (from all-passable empty world, 32^3 box32 / 64^3 shell64)")
    p()
    for prefix, label in [("incr_perblock_build", "per-block random build"), ("incr_perblock_destroy", "per-block random destroy (reverse)"),
                          ("incr_batch64_build", "batch-64 random build"), ("incr_batch64_destroy", "batch-64 random destroy")]:
        pct_table(base, prefix, label, ["box32", "shell64"], ["removedA", "addedA", "splits", "floodRuns", "fallbackFloods"])

    # ---------------- stress ----------------
    p("## Stress (repeated high-cost ops & long-run)")
    p()
    hdr = ["series", "n", "total ms", "mean ms", "p50 ms", "p70 ms", "p80 ms", "p95 ms", "p99 ms", "max ms", "splits", "floodRuns", "fastNeg", "fastMiss"]
    rows = []
    for sid in sorted(base):
        if sid.startswith("stress_") or sid.startswith("longrun_ops/"):
            r = base[sid]
            rows.append([sid, r["n"], fnum(r["total_ms"]), fnum(r["mean_ms"], 3), fnum(r["p50_ms"], 3), fnum(r["p70_ms"], 3),
                         fnum(r["p80_ms"], 3), fnum(r["p95_ms"], 3), fnum(r["p99_ms"], 3), fnum(r["max_ms"], 3),
                         r.get("splits", ""), r.get("floodRuns", ""), r.get("fastNegated", ""), r.get("fastNegationMisses", "")])
    p(table(hdr, rows))
    p()

    # ---------------- archive / archive_roomA ----------------
    p("## Archive stress")
    p()
    pct_table(base, "baseline_build", "baseline build (archive_stress 1024^3 + archive_roomA 64^3)", ["archive_stress", "archive_roomA"])
    pct_table(base, "archive_multipage_cut", "archive multipage A-1 (2 cells)", ["archive_stress"], ["removedA", "floodRuns"])
    pct_table(base, "archive_complex_cut", "archive complex-page A-1", ["archive_stress"], ["removedA", "floodRuns"])
    pct_table(base, "archive_mixed", "archive mixed batch", ["archive_stress"], ["removedA", "addedA", "splits", "floodRuns", "fallbackFloods"])
    pct_table(base, "shell_perblock_build", "archive Room A per-block build (2393 barriers: shell + inner wall)", ["archive_roomA"], ["removedA", "addedA", "splits", "floodRuns"])
    pct_table(base, "shell_perblock_destroy", "archive Room A per-block destroy", ["archive_roomA"], ["removedA", "addedA", "splits", "floodRuns"])

    # ---------------- fast negation summary ----------------
    if newp:
        p("## Fast negation / strategy counters: old vs new (per-block wall build ordered)")
        p()
        hdr = ["shape", "old n", "old p50", "old p95", "old p99", "old total", "old floods",
               "new n", "new p50", "new p95", "new p99", "new total", "new floods", "fastNegated", "fastNegationMisses",
               "speedup p50", "speedup total"]
        rows = []
        for s in shapes + syn:
            o = base.get(f"wall_perblock_build/{s}")
            n = newp.get(f"wall_perblock_build/{s}")
            if not o or not n:
                continue
            op50, np50 = as_float(o["p50_ms"]), as_float(n["p50_ms"])
            ot, nt = as_float(o["total_ms"]), as_float(n["total_ms"])
            rows.append([s, o["n"], fnum(o["p50_ms"], 4), fnum(o["p95_ms"], 4), fnum(o["p99_ms"], 4), fnum(o["total_ms"]),
                         o.get("floodRuns", ""), n["n"], fnum(n["p50_ms"], 4), fnum(n["p95_ms"], 4), fnum(n["p99_ms"], 4),
                         fnum(n["total_ms"]), n.get("floodRuns", ""), n.get("fastNegated", ""), n.get("fastNegationMisses", ""),
                         fnum(op50 / np50 if np50 else 0, 2), fnum(ot / nt if nt else 0, 2)])
        p(table(hdr, rows))
        p()
        p("### Ordered vs random per-block wall build, new build (pooled all shapes)")
        p()
        hdr = ["series", "n", "total ms", "p50 ms", "p95 ms", "p99 ms", "max ms", "floodRuns", "fastNegated", "fastNegationMisses"]
        rows = []
        for prefix in ["wall_perblock_build", "wall_perblock_build_rand", "wall_perblock_destroy",
                       "wall_perblock_destroy_rand", "shell_perblock_build", "shell_perblock_destroy"]:
            for label, tbl in [("old", base), ("new", newp)]:
                r = tbl.get(f"{prefix}/*")
                if r:
                    rows.append([f"{prefix} [{label}]", r["n"], fnum(r["total_ms"]), fnum(r["p50_ms"], 4), fnum(r["p95_ms"], 4),
                                 fnum(r["p99_ms"], 4), fnum(r["max_ms"], 4), r.get("floodRuns", ""),
                                 r.get("fastNegated", ""), r.get("fastNegationMisses", "")])
        p(table(hdr, rows))
        p()
        p("### Fast-negation hit/miss by order + step tag (per-block wall build steps)")
        p()
        for name, stepsfile in [("old 8234971C", "round2_steps.csv"), ("new (FN default/on)", "round2_new_steps.csv"),
                                ("new FN off", "round2_new_fn_off_steps.csv")]:
            steps = read_csv(os.path.join(v11, stepsfile))
            if not steps:
                continue
            agg = {}
            for r in steps:
                if r.get("phase") != "wall_perblock_build":
                    continue
                tag = (r.get("order") or "?") + "/" + (r.get("tag") or "(none)")
                a = agg.setdefault(tag, {"n": 0, "fastNeg": 0, "fastMiss": 0, "floods": 0, "sum_ms": 0.0})
                a["n"] += 1
                a["fastNeg"] += as_int(r.get("fastNegated"))
                a["fastMiss"] += as_int(r.get("fastNegationMisses"))
                a["floods"] += as_int(r.get("floodRuns"))
                a["sum_ms"] += as_float(r.get("ms"))
            p(f"- **{name}**:")
            for tag in sorted(agg):
                a = agg[tag]
                p(f"  - `{tag}`: n={a['n']}, fastNegated={a['fastNeg']}, fastNegationMisses={a['fastMiss']}, "
                  f"floodRuns={a['floods']}, total={a['sum_ms']:.2f} ms")
        p()

    if newp and fn_off:
        p("## Isolated fast-negation delta: new build FN on (default) vs FN off")
        p()
        hdr = ["shape", "series", "FN on n", "FN on p50", "FN on p95", "FN on p99", "FN on total", "FN on floods", "FN on hits/misses",
               "FN off p50", "FN off p95", "FN off p99", "FN off total", "FN off floods", "p50 speedup", "total speedup"]
        rows = []
        for prefix, label in [("wall_perblock_build", "ordered wall build"), ("wall_perblock_build_rand", "random wall build"),
                              ("wall_perblock_destroy", "ordered wall destroy"), ("shell_perblock_destroy", "shell destroy"),
                              ("interior_put", "interior A-1")]:
            for s in shapes + syn:
                o = newp.get(f"{prefix}/{s}")
                f = fn_off.get(f"{prefix}/{s}")
                if not o or not f:
                    continue
                op50, fp50 = as_float(o["p50_ms"]), as_float(f["p50_ms"])
                ot, ft = as_float(o["total_ms"]), as_float(f["total_ms"])
                rows.append([s, label, o["n"], fnum(o["p50_ms"], 4), fnum(o["p95_ms"], 4), fnum(o["p99_ms"], 4), fnum(o["total_ms"]),
                             o.get("floodRuns", ""), f"{o.get('fastNegated','')}/{o.get('fastNegationMisses','')}",
                             fnum(f["p50_ms"], 4), fnum(f["p95_ms"], 4), fnum(f["p99_ms"], 4), fnum(f["total_ms"]), f.get("floodRuns", ""),
                             fnum(op50 / fp50 if fp50 else 0, 2), fnum(ot / ft if ft else 0, 2)])
        p(table(hdr, rows))
        p()

    # ---------------- A/B strategies ----------------
    if ab:
        p("## Strategy A/B (per-block wall build p50/p95/p99 + door close + batch wall)")
        p()
        strategies = list(ab.keys())
        for prefix, label in [("wall_perblock_build", "Per-block wall build (ordered)"),
                              ("wall_perblock_build_rand", "Per-block wall build (random)"),
                              ("door_close", "door close (single A-1 re-split)"),
                              ("door_open", "door open"),
                              ("wall_batch_build", "whole-wall batch build"),
                              ("wall_batch_break", "whole-wall batch break"),
                              ("wall_rows_build", "row-batch build"),
                              ("wall_randbatch_build", "random-batch build"),
                              ("shell_perblock_build", "per-block shell build"),
                              ("interior_put", "interior A-1")]:
            p(f"### {label}")
            p()
            hdr = ["shape"] + [f"{s} p50/p95/p99 (n)" for s in strategies] + ["fastNeg(Miss) " + s for s in strategies]
            rows = []
            allshapes = shapes + syn
            for sh in allshapes:
                row = [sh]
                anyrow = False
                for s in strategies:
                    r = ab[s].get(f"{prefix}/{sh}")
                    if r:
                        row.append(f"{fnum(r['p50_ms'],4)}/{fnum(r['p95_ms'],4)}/{fnum(r['p99_ms'],4)} ({r['n']})")
                        anyrow = True
                    else:
                        row.append("-")
                if anyrow:
                    for s in strategies:
                        r = ab[s].get(f"{prefix}/{sh}")
                        if r and r.get("fastNegated", "") != "":
                            row.append(f"{r.get('fastNegated','0')}({r.get('fastNegationMisses','0')})")
                        else:
                            row.append("-")
                    rows.append(row)
            p(table(hdr, rows))
            p()
        # rollup comparisons
        p("### Rollup summary per strategy")
        p()
        hdr = ["series", "strategy", "n", "p50 ms", "p95 ms", "p99 ms", "total ms", "splits", "floodRuns", "fastNeg", "fastMiss"]
        rows = []
        for prefix in ["baseline_build", "wall_perblock_build", "wall_perblock_build_rand", "wall_perblock_destroy", "shell_perblock_build",
                       "door_close", "wall_batch_build", "wall_batch_break", "wall_rows_build", "wall_randbatch_build"]:
            for s in strategies:
                r = ab[s].get(f"{prefix}/*")
                if r:
                    rows.append([prefix, s, r["n"], fnum(r["p50_ms"], 4), fnum(r["p95_ms"], 4), fnum(r["p99_ms"], 4),
                                 fnum(r["total_ms"]), r.get("splits", ""), r.get("floodRuns", ""),
                                 r.get("fastNegated", ""), r.get("fastNegationMisses", "")])
        p(table(hdr, rows))
        p()

    text = "\n".join(out) + "\n"
    if args.tables:
        with open(args.tables, "w", encoding="utf-8") as f:
            f.write(text)
        print(f"wrote {args.tables} ({len(out)} lines)")
    else:
        sys.stdout.write(text)


if __name__ == "__main__":
    main()
