#!/usr/bin/env python3
"""Build the old/new comparison table for the isOpen optimization round.

Primary old values are the previous-turn clean baseline: ../isopen-split/summary_all_wide.csv,
measured with the old engine on the same machine in a comparable fast window. A paired
old-jar recheck from the slower mid-day window is kept under baseline/ for drift evidence; it
is not the primary denominator because the machine slowed by 2-3x during that window.
"""
from __future__ import annotations

import csv
import glob
import os
from pathlib import Path

ROOT = Path(__file__).resolve().parent
BASE = ROOT / "baseline" / "summary"
ORIG = ROOT.parent / "isopen-split" / "summary_all_wide.csv"


def main():
    old = {}
    with open(ORIG, encoding="utf-8-sig", newline="") as fh:
        for r in csv.DictReader(fh):
            for m in ("apply", "isopen", "total"):
                old[(r["shape"], r["op"], m)] = (
                    float(r[f"{m}_p50_ms"]), float(r[f"{m}_total_ms"]), "previous-clean"
                )

    out_rows = []
    with open(ROOT / "summary_all_wide.csv", encoding="utf-8-sig", newline="") as fh:
        for r in csv.DictReader(fh):
            for m in ("apply", "isopen", "total"):
                o = old.get((r["shape"], r["op"], m))
                if o is None:
                    continue
                op50, otot, src = o
                np50 = float(r[f"{m}_p50_ms"])
                ntot = float(r[f"{m}_total_ms"])
                out_rows.append({
                    "shape": r["shape"], "op": r["op"], "metric": m,
                    "old_p50_ms": f"{op50:.6f}", "new_p50_ms": f"{np50:.6f}",
                    "old_total_ms": f"{otot:.6f}", "new_total_ms": f"{ntot:.6f}",
                    "p50_speedup": f"{op50 / np50:.2f}" if np50 > 0 else "",
                    "total_speedup": f"{otot / ntot:.2f}" if ntot > 0 else "",
                    "old_source": src,
                })
    cols = ["shape", "op", "metric", "old_p50_ms", "new_p50_ms", "old_total_ms", "new_total_ms",
            "p50_speedup", "total_speedup", "old_source"]
    with open(ROOT / "comparison.csv", "w", encoding="utf-8", newline="") as fh:
        w = csv.DictWriter(fh, fieldnames=cols)
        w.writeheader()
        w.writerows(out_rows)

    by = {}
    for r in out_rows:
        by.setdefault((r["shape"], r["op"]), {})[r["metric"]] = r
    order = [
        ("shell200", "interior_put"), ("shell200", "interior_remove"),
        ("shell200", "shadow_break"), ("shell200", "shadow_repair"),
        ("shell200", "door_close"), ("shell200", "door_open"),
        ("shell200", "wall_perblock_build"), ("shell200", "wall_perblock_destroy"),
        ("box32", "random_place"), ("shell64", "random_place"),
        ("shell64", "shell_perblock_build"), ("shell64", "shell_perblock_destroy"),
        ("shell200", "wall_batch_build"), ("shell200", "wall_batch_break"),
    ]
    lines = [
        "| 操作 | 旧 apply p50 → 新 p50 (ms) | 旧 isOpen p50 → 新 p50 (ms) | 旧 total p50 → 新 p50 (ms) | 旧 total 总计 → 新总计 (ms) | total 倍率 | isOpen 总计倍率 |",
        "|---|---:|---:|---:|---:|---:|---:|",
    ]
    for key in order:
        d = by.get(key)
        if not d:
            continue
        a, i, t = d["apply"], d["isopen"], d["total"]
        old_t = float(t["old_total_ms"]); new_t = float(t["new_total_ms"])
        old_i = float(i["old_total_ms"]); new_i = float(i["new_total_ms"])
        lines.append(
            f"| {key[0]} {key[1]} | {float(a['old_p50_ms']):.4f} → {float(a['new_p50_ms']):.4f} | "
            f"{float(i['old_p50_ms']):.4f} → {float(i['new_p50_ms']):.4f} | "
            f"{float(t['old_p50_ms']):.4f} → {float(t['new_p50_ms']):.4f} | "
            f"{old_t:,.1f} → {new_t:,.1f} | **{old_t / new_t:.2f}×** | **{old_i / new_i:.1f}×** |"
        )
    (ROOT / "COMPARE.md").write_text("\n".join(lines) + "\n", encoding="utf-8")
    print("WROTE comparison.csv COMPARE.md")


if __name__ == "__main__":
    main()
