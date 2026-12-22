# -*- coding: utf-8 -*-
"""Generate compact markdown tables for SCENARIOS.md from the round-2 CSVs.

Docs-only helper (no engine/test/source touched). Usage:
    python gen_tables.py [--v11 DIR] [--mincap DIR] [--out DIR] [--source new|baseline]
Prefers round2_new_percentiles.csv (final engine) and falls back to
round2_percentiles.csv (old 1.1-final baseline). Writes tables/*.md and
tables/_meta.json (which source was used, data timestamps).
"""
import argparse
import csv
import json
import os
import sys
import time

HERE = os.path.dirname(os.path.abspath(__file__))
V11_DEFAULT = os.path.dirname(HERE)
MISSING = "—"


def read_csv(path):
    with open(path, "r", encoding="utf-8-sig", newline="") as f:
        return list(csv.DictReader(f))


def num(row, key, fallback=MISSING):
    v = row.get(key)
    if v is None or v == "":
        return fallback
    return v


def fnum(row, key, digits=4):
    v = row.get(key)
    if v is None or v == "":
        return MISSING
    try:
        x = float(v)
    except ValueError:
        return v
    return f"{x:,.{digits}f}".rstrip("0").rstrip(".") if digits else f"{x:,.0f}"


def i(row, key):
    v = row.get(key)
    if v is None or v == "":
        return MISSING
    try:
        return f"{int(float(v)):,}"
    except ValueError:
        return str(v)


def ms(row, key, digits=3):
    """Format a ms value; large values get fewer decimals."""
    v = row.get(key)
    if v is None or v == "":
        return MISSING
    x = float(v)
    if x >= 1000:
        return f"{x:,.0f}"
    if x >= 100:
        return f"{x:,.1f}"
    if x >= 10:
        return f"{x:,.2f}"
    if x >= 1:
        return f"{x:,.2f}"
    if x >= 0.01:
        return f"{x:.3f}"
    return f"{x:.4f}"


def pct(series, extra=None):
    """Build a markdown table of full percentile stats for a series prefix."""
    rows = [r for r in series if r["series_id"].startswith(("wall_", "shell_", "incr_")) and "/" in r["series_id"]]
    return rows


def table(header, rows):
    out = ["| " + " | ".join(header) + " |", "|" + "|".join(["---"] * len(header)) + "|"]
    for r in rows:
        out.append("| " + " | ".join(r) + " |")
    return "\n".join(out) + "\n"


def index_shape(rows):
    """Map shape key -> row for a series prefix (rows with '/' only).

    The key is the part of series_id after the first '/', NOT shape.split('@')[0]:
    synthetic shapes share a shape column prefix (e.g. manifold_cut3 has shape
    'manifold@64^3(cut3x3_z5)'), so deriving the key from shape silently merged
    manifold / manifold_cut3 and pipegrid / pipegrid_z16.
    """
    d = {}
    for r in rows:
        sid = r["series_id"]
        if "/" not in sid:
            continue
        d[sid.split("/", 1)[1]] = r
    return d


def by_prefix(rows, prefix):
    """Rows whose series_id is prefix or prefix/...; prefer exact shape rows."""
    return [r for r in rows if r["series_id"] == prefix or r["series_id"].startswith(prefix + "/")]


def sort_shapes(shapes):
    order = ["box5", "box8", "box10", "box12", "box16", "box18", "box32",
             "shell64", "shell128", "shell200", "hall_x", "hall_y", "hall_z",
             "sphere9", "utube", "net4", "dumbbell",
             "pipegrid", "pipegrid_z16", "manifold", "manifold_cut3", "thinwall"]
    return sorted(shapes, key=lambda s: order.index(s) if s in order else 999)


def main():
    ap = argparse.ArgumentParser()
    ap.add_argument("--v11", default=V11_DEFAULT)
    ap.add_argument("--mincap", default=os.path.join(os.path.dirname(V11_DEFAULT), "kernel-mincap-all"))
    ap.add_argument("--out", default=os.path.join(HERE, "tables"))
    ap.add_argument("--source", default="auto", choices=["auto", "new", "baseline"])
    args = ap.parse_args()
    os.makedirs(args.out, exist_ok=True)

    new_csv = os.path.join(args.v11, "round2_new_percentiles.csv")
    base_csv = os.path.join(args.v11, "round2_percentiles.csv")
    if args.source == "new" or (args.source == "auto" and os.path.exists(new_csv)):
        src = new_csv
        src_tag = "new"
    else:
        src = base_csv
        src_tag = "baseline"
    pct_rows = read_csv(src)
    # Only keep shape-level rows (series_id contains '/') and the non-shape stress rows.
    by_series = {r["series_id"]: r for r in pct_rows}
    prefixes = sorted(set(r["series_id"].split("/")[0] for r in pct_rows))
    shapes_all = sort_shapes(set(r["shape"].split("@")[0] for r in pct_rows if "/" in r["series_id"]))

    eng_label = "最终优化版 1.1（Path B + fast negation）" if src_tag == "new" else "上一轮 1.1-final 基线"
    meta = {
        "source": src_tag,
        "engine_label": eng_label,
        "source_file": os.path.basename(src),
        "source_mtime": time.strftime("%Y-%m-%d %H:%M:%S", time.localtime(os.path.getmtime(src))),
        "generated": time.strftime("%Y-%m-%d %H:%M:%S"),
        "shapes": shapes_all,
        "prefixes": prefixes,
    }
    json.dump(meta, open(os.path.join(args.out, "_meta.json"), "w", encoding="utf-8"), ensure_ascii=False, indent=1)

    def write(name, text):
        with open(os.path.join(args.out, name + ".md"), "w", encoding="utf-8") as f:
            f.write(text)

    # ---------- baseline build ----------
    d = index_shape(by_prefix(pct_rows, "baseline_build"))
    rows = []
    for s in sort_shapes([k for k in d if k not in ("archive_stress", "archive_RoomA", "pipegrid", "manifold", "thinwall", "pipegrid_z16", "manifold_cut3")]):
        r = d[s]
        rows.append([f"`{s}`", i(r, "n"), ms(r, "total_ms"), ms(r, "mean_ms"), ms(r, "min_ms"), ms(r, "p50_ms"),
                     ms(r, "p70_ms"), ms(r, "p80_ms"), ms(r, "p95_ms"), ms(r, "p99_ms"), ms(r, "max_ms")])
    write("baseline_build", table(["形状", "n", "总计 ms", "平均", "最小", "p50（中位）", "p70", "p80", "p95", "p99", "最大"], rows))

    # ---------- single ops (interior put/remove, shadow break/repair) ----------
    ops = {}
    for pref in ["interior_put", "interior_remove", "shadow_break", "shadow_repair"]:
        ops[pref] = index_shape(by_prefix(pct_rows, pref))
    rows = []
    for s in sort_shapes([k for k in ops["interior_put"] if k in ("box5", "box8", "box10", "box12", "box16", "box18", "box32", "shell64", "shell128", "shell200", "hall_x", "hall_y", "hall_z", "sphere9", "utube", "net4", "dumbbell")]):
        cells = [f"`{s}`", i(ops["interior_put"][s], "n")]
        for pref in ["interior_put", "interior_remove", "shadow_break", "shadow_repair"]:
            r = ops[pref].get(s)
            if r is None:
                cells.append(MISSING)
            else:
                cells.append(f"{ms(r, 'p50_ms')}（{ms(r, 'min_ms')}–{ms(r, 'max_ms')}）")
        rows.append(cells)
    write("single_ops", table(["形状", "n", "室内放 1 格（A−1）", "拿走 1 格（A+1）", "阴影破（敲外壳）", "阴影补（补外壳）"], rows))

    # ---------- per-block wall / shell: full percentile stats ----------
    hdr = ["形状", "n", "总计 ms", "平均", "最小", "p50（中位）", "p70", "p80", "p95", "p99", "最大"]
    spec = [("wall_perblock_build", "wall_build_ordered", "逐块砌墙·有序"),
            ("wall_perblock_destroy", "wall_destroy_ordered", "逐块拆墙·有序（逆序）"),
            ("wall_perblock_build_rand", "wall_build_rand", "逐块砌墙·随机"),
            ("wall_perblock_destroy_rand", "wall_destroy_rand", "逐块拆墙·随机（逆序）"),
            ("shell_perblock_build", "shell_build", "逐块外壳搭建"),
            ("shell_perblock_destroy", "shell_destroy", "逐块外壳拆除")]
    for pref, name, title in spec:
        dd = index_shape(by_prefix(pct_rows, pref))
        rows = []
        for s in sort_shapes([k for k in dd if not k.startswith("archive")]):
            r = dd[s]
            rows.append([f"`{s}`", i(r, "n"), ms(r, "total_ms"), ms(r, "mean_ms"), ms(r, "min_ms"), ms(r, "p50_ms"),
                         ms(r, "p70_ms"), ms(r, "p80_ms"), ms(r, "p95_ms"), ms(r, "p99_ms"), ms(r, "max_ms")])
        write(name, table(hdr, rows))

    # ---------- synthetic shapes: per-block ordered/random ----------
    syn = ["pipegrid", "pipegrid_z16", "manifold", "manifold_cut3", "thinwall"]
    for pref, name, title in spec:
        dd = index_shape(by_prefix(pct_rows, pref))
        rows = []
        for s in syn:
            if s in dd:
                r = dd[s]
                rows.append([f"`{s}`", i(r, "n"), ms(r, "total_ms"), ms(r, "mean_ms"), ms(r, "min_ms"), ms(r, "p50_ms"),
                             ms(r, "p70_ms"), ms(r, "p80_ms"), ms(r, "p95_ms"), ms(r, "p99_ms"), ms(r, "max_ms")])
        if rows:
            write("syn_" + name, table(hdr, rows))

    # ---------- fast wall build / break (total ms, p50 in parentheses) ----------
    build_prefs = [("wall_rows_build", "整行一批"), ("wall_randbatch_build", "随机批"),
                   ("wall_batch_build", "整面一批"), ("wall_perblock_build", "逐块（有序）")]
    brk_prefs = [("wall_batch_break", "整面一批拆"), ("wall_rows_break", "整行拆"),
                 ("wall_randbatch_break", "随机批拆"), ("wall_perblock_destroy", "逐块拆")]
    for prefs, name, title in [(build_prefs, "fast_wall_build", "砌墙"), (brk_prefs, "fast_wall_break", "拆墙")]:
        ds = {p: index_shape(by_prefix(pct_rows, p)) for p, _ in prefs}
        rows = []
        for s in sort_shapes([k for k in ds[prefs[0][0]] if not k.startswith("archive")]):
            cells = [f"`{s}`"]
            for p, _ in prefs:
                r = ds[p].get(s)
                cells.append(MISSING if r is None else f"{ms(r, 'total_ms')}（{ms(r, 'p50_ms')}）")
            rows.append(cells)
        write(name, table(["形状"] + [t for _, t in prefs], rows))

    # ---------- doors ----------
    do = index_shape(by_prefix(pct_rows, "door_open"))
    dc = index_shape(by_prefix(pct_rows, "door_close"))
    rows = []
    for s in sort_shapes([k for k in do if not k.startswith("archive")]):
        a, b = do[s], dc.get(s)
        rows.append([f"`{s}`", i(a, "n"),
                     f"{ms(a, 'p50_ms')} / {ms(a, 'p95_ms')} / {ms(a, 'max_ms')}",
                     (MISSING if b is None else f"{ms(b, 'p50_ms')} / {ms(b, 'p95_ms')} / {ms(b, 'max_ms')}")])
    write("doors", table(["形状", "n", "开门（A+1 合并）：p50 / p95 / max", "关门（A−1 分裂）：p50 / p95 / max"], rows))

    # ---------- stress / longrun ----------
    rows = []
    for r in pct_rows:
        if "/" in r["series_id"] and not r["series_id"].startswith("longrun_ops"):
            continue
        if r["series_id"].startswith("stress_") or r["series_id"].startswith("longrun_ops"):
            rows.append([f"`{r['series_id']}`", i(r, "n"), ms(r, "total_ms"), ms(r, "mean_ms"), ms(r, "p50_ms"),
                         ms(r, "p95_ms"), ms(r, "p99_ms"), ms(r, "max_ms"), i(r, "floodRuns"),
                         i(r, "fastNegated"), i(r, "fastNegationMisses")])
    write("stress", table(["series", "n", "总计 ms", "平均", "p50", "p95", "p99", "最大", "floodRuns", "fastNegated", "fastNegationMisses"], rows))

    # ---------- incremental ----------
    inc_prefs = ["incr_perblock_build", "incr_perblock_destroy", "incr_batch64_build", "incr_batch64_destroy"]
    inc = {p: index_shape(by_prefix(pct_rows, p)) for p in inc_prefs}
    rows = []
    for s in ["box32", "shell64"]:
        cells = [f"`{s}`"]
        for p in inc_prefs:
            r = inc[p].get(s)
            if r is None:
                cells.append(MISSING)
            else:
                cells.append(f"{ms(r, 'total_ms')}（p50 {ms(r, 'p50_ms')}；p95 {ms(r, 'p95_ms')}；max {ms(r, 'max_ms')}）")
        rows.append(cells)
    write("incremental", table(["形状", "逐块搭（随机）", "逐块拆（逆序）", "64 块一批搭", "64 块一批拆"], rows))

    # ---------- archive ----------
    rows = []
    for r in pct_rows:
        if r["series_id"].startswith("archive_") and "/" not in r["series_id"]:
            rows.append([f"`{r['series_id']}`", i(r, "n"), ms(r, "total_ms"), ms(r, "p50_ms"), ms(r, "p95_ms"), ms(r, "max_ms")])
    for r in pct_rows:
        if "/" in r["series_id"] and r["series_id"].split("/")[0].startswith("archive_"):
            rows.append([f"`{r['series_id']}`", i(r, "n"), ms(r, "total_ms"), ms(r, "p50_ms"), ms(r, "p95_ms"), ms(r, "max_ms")])
    write("archive", table(["series", "n", "总计 ms", "p50", "p95", "最大"], rows))

    # ---------- mod mincap baseline ----------
    bm_path = os.path.join(args.mincap, "tables", "baseline_matrix_main_ms.csv")
    if os.path.exists(bm_path):
        bm = read_csv(bm_path)
        rows = []
        for r in bm:
            rows.append([f"`{r['geometry']}`", f"{r['gc5_cap']} / {r['northstar_cap']} / {r['adastra_cap']} / {r['beyondoxygen_cap']}",
                         f"{float(r['gc5_ms']):,.2f}", f"{float(r['northstar_ms']):,.2f} / {r['northstar_ticks']}",
                         f"{float(r['adastra_ms']):,.2f}", f"{float(r['beyondoxygen_ms']):,.2f}"])
        write("mod_baseline", table(["形状", "上限 GC5 / Northstar / AdAstra / beyond", "GC5 ms", "Northstar ms / 游戏刻", "AdAstra ms", "beyond ms"], rows))

    em_path = os.path.join(args.mincap, "tables", "edit_matrix_main_ms.csv")
    et_path = os.path.join(args.mincap, "tables", "edit_matrix_total_ms.csv")
    if os.path.exists(em_path) and os.path.exists(et_path):
        em = {(r["geometry"], r["scenario"], r["param"]): r for r in read_csv(em_path)}
        et = {(r["geometry"], r["scenario"], r["param"]): r for r in read_csv(et_path)}
        geoms = ["box5", "box8", "box10", "box12", "box16", "box18", "box32", "shell64", "shell128", "shell200",
                 "hall_x", "hall_y", "hall_z", "sphere9", "utube", "net4", "dumbbell"]

        def edit_rows(scenario, param):
            out = []
            for g in geoms:
                k = (g, scenario, param)
                if k not in em:
                    continue
                m, t = em[k], et[k]
                out.append([f"`{g}`", m["edits_total"], m["k_eff"] or MISSING,
                            f"{float(m['gc5_ms']):,.2f} / {float(t['gc5_ms']):,.2f}" if m["gc5_ms"] else MISSING,
                            f"{float(m['northstar_ms']):,.2f} / {float(t['northstar_ms']):,.2f}",
                            f"{float(m['adastra_ms']):,.2f} / {float(t['adastra_ms']):,.2f}",
                            f"{float(m['beyondoxygen_ms']):,.2f} / {float(t['beyondoxygen_ms']):,.2f}" if m["beyondoxygen_ms"] else MISSING])
            return out

        hdr_mod = ["形状", "改动次数", "K 实际", "GC5 main / total", "Northstar main / total", "AdAstra main / total", "beyond main / total"]
        write("mod_toggle", table(hdr_mod, edit_rows("toggle_1", "")))
        write("mod_batch256", table(hdr_mod, edit_rows("batch_wall", "K=256")))
        write("mod_batch64", table(hdr_mod, edit_rows("batch_wall", "K=64")))
        rows = []
        for g in ["box10", "box16", "net4", "dumbbell", "shell64"]:
            for sc, pa in [("rate_sweep", "r=1"), ("rate_sweep", "r=4"), ("idle_1s", ""), ("batch_same_class", "K=64")]:
                k = (g, sc, pa)
                if k not in em:
                    continue
                m, t = em[k], et[k]
                rows.append([f"`{g}`", f"`{sc}`" + (f" {pa}" if pa else ""), m["edits_total"],
                             f"{float(m['gc5_ms']):,.2f} / {float(t['gc5_ms']):,.2f}" if m["gc5_ms"] else MISSING,
                             f"{float(m['northstar_ms']):,.2f} / {float(t['northstar_ms']):,.2f}",
                             f"{float(m['adastra_ms']):,.2f} / {float(t['adastra_ms']):,.2f}",
                             f"{float(m['beyondoxygen_ms']):,.2f} / {float(t['beyondoxygen_ms']):,.2f}" if m["beyondoxygen_ms"] else MISSING])
        write("mod_other", table(["形状", "场景", "改动次数", "GC5 main / total", "Northstar main / total", "AdAstra main / total", "beyond main / total"], rows))
        rows = []
        k = ("dumbbell", "dumbbell_plug", "20cycles")
        if k in em:
            m, t = em[k], et[k]
            rows.append(["`dumbbell`", m["edits_total"],
                         f"{float(m['gc5_ms']):,.2f} / {float(t['gc5_ms']):,.2f}",
                         f"{float(m['northstar_ms']):,.2f} / {float(t['northstar_ms']):,.2f}",
                         f"{float(m['adastra_ms']):,.2f} / {float(t['adastra_ms']):,.2f}",
                         f"{float(m['beyondoxygen_ms']):,.2f} / {float(t['beyondoxygen_ms']):,.2f}"])
        write("mod_plug", table(["形状", "改动次数", "GC5 main / total", "Northstar main / total", "AdAstra main / total", "beyond main / total"], rows))

    # ---------- 200^3 key actions (shell200): p50 / p70 / p95 / p99 / max ----------
    shell200_rows = []
    for pref, label in [("baseline_build", "初始完整检查（rebuildIndexFromMap）"),
                        ("shadow_break", "敲 1 格外墙（面心，阴影列）"),
                        ("shadow_repair", "补回那 1 格外墙"),
                        ("interior_put", "室内放 1 格方块（A−1）"),
                        ("interior_remove", "拿走那 1 格方块（A+1）"),
                        ("wall_batch_build", "砌整面 198×198 隔墙（整批 39,204 格）"),
                        ("door_open", "隔墙开 1×1 门洞（A+1，两群合并）"),
                        ("door_close", "堵上 1×1 门洞（A−1，真分裂）"),
                        ("wall_batch_break", "拆掉整面隔墙（整批）")]:
        r = by_series.get(pref + "/shell200")
        if r:
            shell200_rows.append([label, i(r, "n"), ms(r, "p50_ms"), ms(r, "p70_ms"), ms(r, "p95_ms"), ms(r, "p99_ms"), ms(r, "max_ms")])
    write("key_shell200", table(["动作", "n", "p50（中位）", "p70", "p95", "p99", "最大"], shell200_rows))

    # ---------- size matrix: p50 by action for box10/16/32 + shells ----------
    actions = [("baseline_build", "初始完整检查"), ("shadow_break", "敲 1 格外墙"), ("shadow_repair", "补回 1 格外墙"),
               ("interior_put", "室内放 1 格"), ("interior_remove", "拿走 1 格"),
               ("wall_batch_build", "砌整面隔墙（整批）"), ("door_open", "开 1×1 门洞"),
               ("door_close", "堵 1×1 门洞"), ("wall_batch_break", "拆整面隔墙（整批）")]
    cols = ["box10", "box16", "box32", "shell64", "shell128", "shell200"]
    rows = []
    for pref, label in actions:
        dd = index_shape(by_prefix(pct_rows, pref))
        cells = [label]
        for s in cols:
            r = dd.get(s)
            cells.append(MISSING if r is None else ms(r, "p50_ms"))
        rows.append(cells)
    write("size_matrix", table([f"动作（{eng_label} p50 ms）"] + [f"`{s}`" for s in cols], rows))

    # ---------- irregular shapes: single ops & wall/door ----------
    irr = ["hall_x", "hall_y", "hall_z", "sphere9", "utube", "net4", "dumbbell"]
    dd = {p: index_shape(by_prefix(pct_rows, p)) for p in ["baseline_build", "interior_put", "interior_remove", "shadow_break", "shadow_repair"]}
    rows = []
    for s in irr:
        cells = [f"`{s}`"]
        for p in ["baseline_build", "interior_put", "interior_remove", "shadow_break", "shadow_repair"]:
            r = dd[p].get(s)
            cells.append(MISSING if r is None else ms(r, "p50_ms"))
        rows.append(cells)
    write("irregular_single", table(["形状", "基线", "室内放 1 格", "拿走 1 格", "阴影破", "阴影补"], rows))

    dd = {p: index_shape(by_prefix(pct_rows, p)) for p in ["wall_batch_build", "door_open", "door_close", "wall_batch_break"]}
    rows = []
    for s in irr:
        cells = [f"`{s}`"]
        for p in ["wall_batch_build", "door_open", "door_close", "wall_batch_break"]:
            r = dd[p].get(s)
            cells.append(MISSING if r is None else ms(r, "p50_ms"))
        rows.append(cells)
    write("irregular_wall", table(["形状", "砌整面隔墙（整批）", "开门洞", "堵门洞", "拆整面隔墙（整批）"], rows))

    # ---------- synthetic actions (p50 ms) ----------
    dd = {p: index_shape(by_prefix(pct_rows, p)) for p in ["baseline_build", "interior_put", "interior_remove", "wall_batch_build", "door_open", "door_close", "wall_batch_break"]}
    rows = []
    for s in syn:
        cells = [f"`{s}`"]
        for p in ["baseline_build", "interior_put", "interior_remove", "wall_batch_build", "door_open", "door_close", "wall_batch_break"]:
            r = dd[p].get(s)
            cells.append(MISSING if r is None else ms(r, "p50_ms"))
        rows.append(cells)
    write("synthetic_actions", table(["形状", "基线", "室内放 1 格", "拿走 1 格", "整面切（整批）", "开门洞", "堵门洞", "整面还原（整批）"], rows))

    # ---------- old 1.1-final vs final engine (official placement, round2 baseline CSV vs new CSV) ----------
    old_csv = os.path.join(args.v11, "round2_percentiles.csv")
    if src_tag == "new" and os.path.exists(old_csv):
        old_rows = {r["series_id"]: r for r in read_csv(old_csv)}
        key_series = [
            ("baseline_build/shell200", "初始完整检查 shell200"),
            ("interior_put/shell200", "室内放 1 格（A−1）shell200"),
            ("interior_remove/shell200", "拿走 1 格（A+1）shell200"),
            ("shadow_break/shell200", "敲面心外壳（阴影列）shell200"),
            ("shadow_repair/shell200", "补回外壳（A+）shell200"),
            ("door_open/shell200", "开门（A+ 合并）shell200"),
            ("door_close/shell200", "关门（A− 真分裂）shell200"),
            ("wall_batch_build/shell200", "整墙一批砌 shell200"),
            ("wall_batch_break/shell200", "整墙一批拆 shell200"),
            ("wall_rows_build/shell200", "整行一批砌 shell200"),
            ("wall_randbatch_build/shell200", "随机 64 块一批砌 shell200"),
            ("wall_perblock_build/shell200", "逐块砌墙·有序 shell200"),
            ("wall_perblock_build_rand/shell200", "逐块砌墙·随机 shell200"),
            ("wall_perblock_destroy/shell200", "逐块拆墙·有序 shell200"),
            ("wall_randbatch_break/shell200", "随机 64 块一批拆 shell200"),
            ("shell_perblock_build/shell64", "逐块外壳搭 shell64"),
            ("shell_perblock_destroy/shell64", "逐块外壳拆 shell64"),
            ("incr_perblock_build/shell64", "增量逐块搭壳 shell64"),
            ("incr_perblock_destroy/shell64", "增量逐块拆壳 shell64"),
            ("incr_batch64_build/shell64", "增量 64 块一批搭壳 shell64"),
            ("incr_batch64_destroy/shell64", "增量 64 块一批拆壳 shell64"),
            ("door_close/manifold_cut3", "单管切断 manifold_cut3"),
            ("wall_perblock_build/manifold", "逐块砌整面墙 manifold"),
            ("wall_perblock_build/pipegrid", "逐块砌整面墙 pipegrid"),
            ("stress_shell200_door_close", "压力：200³ 关门 ×10"),
            ("stress_pipegrid_cut", "压力：管道阵整面切 ×100"),
            ("stress_manifold_cut3_cut", "压力：集管板单管切 ×40"),
            ("longrun_ops/box32", "长跑 32³ 随机单格 ×1500"),
            ("longrun_ops/shell64", "长跑 64³ 随机单格 ×600"),
        ]

        def ratio_cell(a, b):
            try:
                ta, tb = float(a), float(b)
                if ta <= 0:
                    return "—"
                x = tb / ta
                if x >= 10:
                    return f"**慢 {x:,.0f}×**"
                if x >= 1.05:
                    return f"慢 {x:.1f}×"
                if x <= 0.95:
                    inv = 1.0 / x
                    return f"**快 {inv:,.0f}×**" if inv >= 10 else f"快 {inv:.1f}×"
                return "≈1×"
            except Exception:
                return "—"

        rows = []
        for sid, label in key_series:
            a, b = old_rows.get(sid), by_series.get(sid)
            if not a or not b:
                continue
            rows.append([label, ms(a, "total_ms"), ms(b, "total_ms"),
                         f"{ms(a, 'p50_ms')} → {ms(b, 'p50_ms')}",
                         f"{ms(a, 'p95_ms')} → {ms(b, 'p95_ms')}",
                         ratio_cell(a.get("total_ms"), b.get("total_ms"))])
        write("old_vs_new_key", table(["动作（官方摆放）", "旧总 ms", "新总 ms", "p50：旧→新 ms", "p95：旧→新 ms", "新 vs 旧（总耗时）"], rows))

    # ---------- Paper vs standalone quick comparison (provisional until stress-live final) ----------
    cmp_path = os.path.join(args.v11, "stress-live", "comparison-paper-vs-standalone.csv")
    if os.path.exists(cmp_path):
        rows = []
        for r in read_csv(cmp_path):
            rows.append([f"`{r['geometry']}`",
                         ms(r, "paper_base_total_ms"), ms(r, "paper_base_wait_ms"),
                         f"{ms(r, 'standalone_build_batch_total_ms')} / {ms(r, 'standalone_build_batch_engine_ms')}",
                         f"{ms(r, 'standalone_toggle_baseline_p50_ms')} / {ms(r, 'standalone_toggle_baseline_p95_ms')}",
                         f"{ms(r, 'paper_toggle_open_p50_ms')} / {ms(r, 'paper_toggle_close_p50_ms')}",
                         ms(r, "paper_batchOpen_wait_ms") + " / " + ms(r, "paper_batchRestore_wait_ms")])
        write("paper_vs_standalone", table(["形状", "Paper 基线总 ms", "Paper 基线等待 ms", "Standalone 建批 总/引擎 ms", "Standalone toggle p50 / p95", "Paper 开/关门 p50", "Paper 批开/批补 等待 ms"], rows))

    # ---------- new shapes (grape / torus / sphere diameters / R512) if present ----------
    new_shapes_dir = os.path.join(args.out, "..", "new-shapes")
    new_tbl = os.path.join(args.out, "new_shapes.md")
    if os.path.exists(os.path.join(new_shapes_dir, "NEW_SHAPES.md")):
        # generated by bench-expand / standalone-core; copied verbatim into the doc slot
        with open(os.path.join(new_shapes_dir, "NEW_SHAPES.md"), "r", encoding="utf-8") as f:
            write("new_shapes", f.read())
    elif os.path.exists(new_tbl):
        pass

    print("generated tables from", src, "->", args.out)
    print("meta:", json.dumps({k: meta[k] for k in ("source", "source_file", "source_mtime")}, ensure_ascii=False))


if __name__ == "__main__":
    main()
