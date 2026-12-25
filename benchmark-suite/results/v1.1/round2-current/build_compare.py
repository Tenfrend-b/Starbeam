#!/usr/bin/env python3
"""Build the current-vs-prior comparison CSV/Markdown files for the Round-2 rerun."""
import csv
import os
from collections import defaultdict

ROOT = os.path.dirname(os.path.abspath(__file__))
BASE = os.path.dirname(ROOT)


def load(path):
    with open(path, newline="", encoding="utf-8-sig") as f:
        return {r["series_id"]: r for r in csv.DictReader(f)}


def f(v):
    try:
        return float(v)
    except (TypeError, ValueError):
        return None


def pct(cur, prev):
    if cur is None or prev is None or prev == 0:
        return ""
    return f"{(cur / prev - 1) * 100:+.1f}%"


def fmt(v, nd=3):
    x = f(v)
    return "—" if x is None else f"{x:,.{nd}f}"


def build(prev_path, cur_path, mem_path, csv_out, md_out, title, note, col_keys):
    prev = load(prev_path)
    now = load(cur_path)
    mem = {}
    if mem_path and os.path.exists(mem_path):
        with open(mem_path, newline="", encoding="utf-8-sig") as fh:
            mem = {r["shape"]: r for r in csv.DictReader(fh)}
    sec = defaultdict(lambda: [0, 0, 0, 0, 0.0, 0.0])
    rows = []
    for sid, a in prev.items():
        b = now.get(sid)
        if not b:
            continue
        pa, pb = f(a.get("p50_ms")), f(b.get("p50_ms"))
        st = "tie"
        if pa is not None and pb is not None:
            if pb < pa * 0.99:
                st = "faster"
            elif pb > pa * 1.01:
                st = "slower"
        s = sec[a.get("section", "?")]
        s[0] += 1
        s[{"faster": 1, "slower": 2, "tie": 3}[st]] += 1
        s[4] += f(a.get("total_ms")) or 0
        s[5] += f(b.get("total_ms")) or 0
        m = mem.get(a.get("scenario", ""), {})
        rows.append({
            "section": a.get("section", ""), "scenario": a.get("scenario", ""),
            "shape": a.get("shape", ""), "phase": a.get("phase", ""), "order": a.get("order", ""),
            "n": a.get("n", ""),
            "prev_p50": a.get("p50_ms", ""), "cur_p50": b.get("p50_ms", ""), "p50_delta": pct(pb, pa),
            "prev_p70": a.get("p70_ms", ""), "cur_p70": b.get("p70_ms", ""),
            "p70_delta": pct(f(b.get("p70_ms")), f(a.get("p70_ms"))),
            "prev_p80": a.get("p80_ms", ""), "cur_p80": b.get("p80_ms", ""),
            "p80_delta": pct(f(b.get("p80_ms")), f(a.get("p80_ms"))),
            "prev_p95": a.get("p95_ms", ""), "cur_p95": b.get("p95_ms", ""),
            "p95_delta": pct(f(b.get("p95_ms")), f(a.get("p95_ms"))),
            "prev_p99": a.get("p99_ms", ""), "cur_p99": b.get("p99_ms", ""),
            "p99_delta": pct(f(b.get("p99_ms")), f(a.get("p99_ms"))),
            "prev_mean": a.get("mean_ms", ""), "cur_mean": b.get("mean_ms", ""),
            "mean_delta": pct(f(b.get("mean_ms")), f(a.get("mean_ms"))),
            "prev_total": a.get("total_ms", ""), "cur_total": b.get("total_ms", ""),
            "total_delta": pct(f(b.get("total_ms")), f(a.get("total_ms"))),
            "prev_max": a.get("max_ms", ""), "cur_max": b.get("max_ms", ""),
            "mem_mb": m.get("heap_delta_mb", ""), "bytes_per_a": m.get("bytes_per_a", ""),
            "status": st,
        })
    with open(csv_out, "w", newline="", encoding="utf-8-sig") as w:
        wr = csv.DictWriter(w, fieldnames=list(rows[0].keys()))
        wr.writeheader()
        wr.writerows(rows)
    total_prev = sum(v[4] for v in sec.values())
    total_now = sum(v[5] for v in sec.values())
    L = [title, "", note, ""]
    L += ["## 按 section 汇总（p50 ±1% 内为 tie）", "",
          "| section | series | p50 更快 | p50 更慢 | tie | 上一轮 total ms | 当前 total ms | total 变化 |",
          "|---|---:|---:|---:|---:|---:|---:|---:|"]
    for k in sorted(sec):
        v = sec[k]
        L.append(f"| {k} | {v[0]} | {v[1]} | {v[2]} | {v[3]} | {v[4]:,.1f} | {v[5]:,.1f} | {(v[5]/v[4]-1)*100:+.1f}% |")
    faster = sum(v[1] for v in sec.values())
    slower = sum(v[2] for v in sec.values())
    tie = sum(v[3] for v in sec.values())
    L += ["", f"- 合计：p50 更快 **{faster}**、更慢 **{slower}**、tie **{tie}**（共 {len(rows)} series）；"
              f"total {total_prev:,.1f} → {total_now:,.1f} ms（{(total_now/total_prev-1)*100:+.1f}%）。", ""]
    # p50 top gains / regressions (require p50 > 0)
    ranked = []
    for r in rows:
        pa, pb = f(r["prev_p50"]), f(r["cur_p50"])
        if pa and pb and pa > 0:
            ranked.append((pb / pa, r))
    L += ["## p50 改善最大 / 变慢最大的 12 项", "",
          "### 更快（当前 / 上一轮）", "",
          "| series | prev p50 | cur p50 | p50 变化 | prev mean | cur mean | mean 变化 |",
          "|---|---:|---:|---:|---:|---:|---:|"]
    for _, r in sorted(ranked, key=lambda x: x[0])[:12]:
        L.append(f"| {r['scenario']}/{r['phase']} | {fmt(r['prev_p50'])} | {fmt(r['cur_p50'])} | {r['p50_delta']} | {fmt(r['prev_mean'])} | {fmt(r['cur_mean'])} | {r['mean_delta']} |")
    L += ["", "### 更慢（当前 / 上一轮）", "",
          "| series | prev p50 | cur p50 | p50 变化 | prev mean | cur mean | mean 变化 |",
          "|---|---:|---:|---:|---:|---:|---:|"]
    for _, r in sorted(ranked, key=lambda x: x[0], reverse=True)[:12]:
        L.append(f"| {r['scenario']}/{r['phase']} | {fmt(r['prev_p50'])} | {fmt(r['cur_p50'])} | {r['p50_delta']} | {fmt(r['prev_mean'])} | {fmt(r['cur_mean'])} | {r['mean_delta']} |")
    L += ["", f"## 全量逐项对比（{len(rows)} series）", "",
          "| " + " | ".join(col_keys) + " |", "|" + "|".join(["---"] * len(col_keys)) + "|"]
    for r in rows:
        L.append("| " + " | ".join(str(r[k]) for k in col_keys) + " |")
    with open(md_out, "w", encoding="utf-8") as fh:
        fh.write("\n".join(L) + "\n")
    print(f"wrote {csv_out} / {md_out}: {len(rows)} rows; p50 faster={faster} slower={slower} tie={tie}; total ratio={total_now/total_prev:.3f}")


COLS = ["section", "scenario", "shape", "phase", "order", "n", "prev_p50", "cur_p50", "p50_delta",
        "prev_p70", "cur_p70", "p70_delta", "prev_p80", "cur_p80", "p80_delta",
        "prev_p95", "cur_p95", "p95_delta", "prev_p99", "cur_p99", "p99_delta",
        "prev_mean", "cur_mean", "mean_delta", "prev_total", "cur_total", "total_delta",
        "mem_mb", "bytes_per_a"]

build(
    os.path.join(BASE, "round2_new_percentiles.csv"),
    os.path.join(ROOT, "round2_current_percentiles.csv"),
    os.path.join(ROOT, "shape_memory_current.csv"),
    os.path.join(ROOT, "compare_all_series.csv"),
    os.path.join(ROOT, "ROUND2_CURRENT_VS_PREV.md"),
    "# Round2 全量大表：当前引擎 vs 上一轮微调优化引擎（477 series）",
    "> 当前引擎 `da1e943f93ec...5de83`（run `current-da1e943f93ec`，2026-12-25，`-Xmx3G -XX:+UseSerialGC`，elapsed 707.7 s，perfRows 20,588，`--steps none`，失败 0）vs 上一轮同口径微调优化快照 `round2_new_percentiles.csv`（`opt-aplusfix-31e58568`，2026-12-22）。**不使用 8234971C 旧基线表的原始数据作为对比**。`p50_delta` 负数表示当前更快；`mem_mb`/`bytes_per_a` 为该形状实测增量堆（见 `SHAPE_MEMORY.md`，小形状受固定 ~215 MiB 底噪影响）。",
    COLS)

build(
    os.path.join(BASE, "bench-round2", "round2_shapes_new_percentiles.csv"),
    os.path.join(ROOT, "round2_current_shapes_percentiles.csv"),
    os.path.join(ROOT, "shape_memory_current.csv"),
    os.path.join(ROOT, "compare_shapes.csv"),
    os.path.join(ROOT, "ROUND2_CURRENT_SHAPES_VS_PREV.md"),
    "# Round2 新形状大表：当前引擎 vs 上一轮微调优化引擎（378 series）",
    "> 当前引擎 `da1e943f93ec...5de83`（run `current-da1e943f93ec`，elapsed 82.9 s，perfRows 2,709，失败 0）vs 上一轮同口径优化快照 `round2_shapes_new_percentiles.csv`（`opt-aplusfix-31e58568`）。当前形状表见 `ROUND2_CURRENT_SHAPES_TABLES.md`。",
    COLS)
