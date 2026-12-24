#!/usr/bin/env python3
"""Summarize the bugfix-round performance evidence (P-01, P-02, isOpen retention)."""
from __future__ import annotations
import csv, re
from pathlib import Path

HERE = Path(__file__).resolve().parent


def load_summary(path: Path):
    out = {}
    with open(path, encoding="utf-8-sig", newline="") as fh:
        for r in csv.DictReader(fh):
            out[(r["case_id"], r["op"], r["metric"])] = r
    return out


def solid(path: Path):
    rows = []
    for line in path.read_text(encoding="utf-8", errors="replace").splitlines():
        if line.startswith("solid,"):
            p = line.split(",")
            rows.append((int(p[1]), float(p[3]), float(p[4]), int(p[5]), int(p[6])))
    # last run wins
    d = {}
    for n, sm, rb, a, g in rows:
        d[n] = (sm, rb, a, g)
    return d


def detail(path: Path):
    out = {}
    build = None
    for line in path.read_text(encoding="utf-8", errors="replace").splitlines():
        if line.startswith("detail N="):
            build = float(line.split("buildMs=")[1])
        elif line.startswith("detail barrier->passable"):
            out["barrier->passable"] = float(line.split("avg=")[1].split()[0])
        elif line.startswith("detail passable->barrier"):
            out["passable->barrier"] = float(line.split("avg=")[1].split()[0])
    return build, out


def main():
    lines = []
    lines.append("## P-01 / P-02 feedback probes: old F5F9 jar vs fixed engine\n")
    so, sn = solid(HERE / "perf-solid-old.log"), solid(HERE / "perf-solid-new.log")
    lines.append("| 全实心 N | 旧 summary+rebuild (ms) | 新 summary+rebuild (ms) | 旧→新 |")
    lines.append("|---:|---:|---:|---:|")
    for n in (256, 512, 768, 1024):
        if n in so and n in sn:
            o = so[n][0] + so[n][1]
            nn = sn[n][0] + sn[n][1]
            lines.append(f"| {n} | {o:.2f} | {nn:.2f} | **{o/nn:.1f}×** |")
    bo, do = detail(HERE / "perf-manydetail-old-same-window.log")
    bn, dn = detail(HERE / "perf-manydetail-after2.log")
    lines.append("\nP-02 manydetail（N=256, A=groups=2,048,383；同一反馈探针，旧 jar 与本轮同一窗口先后运行）：\n")
    lines.append("| 操作 | 旧 avg (ms) | 新 avg (ms) | 倍率 |")
    lines.append("|---|---:|---:|---:|")
    for k in ("barrier->passable", "passable->barrier"):
        lines.append(f"| {k} | {do[k]:.3f} | {dn[k]:.3f} | **{do[k]/dn[k]:.0f}×** |")
    lines.append(f"\n构建：旧 {bo:.1f} ms → 新 {bn:.1f} ms（同量级；编辑延迟是主要修复目标）。\n")

    lines.append("## isOpen 场景保持情况：旧 F5F9 vs 修复后（同一台机器，旧/新成对）\n")
    cases = [
        ("old/shell200_interior_cycle.csv", "new/shell200_interior_cycle.csv"),
        ("old/shell200_shadow_cycle.csv", "new/shell200_shadow_cycle.csv"),
        ("old/shell200_door_cycle.csv", "new/shell200_door_cycle.csv"),
        ("recheck_old2_wall.csv", "recheck_new2_wall.csv"),
        ("recheck_old2_wall_batch.csv", "recheck_new2_wall_batch.csv"),
        ("old/shell64_shell_perblock_build.csv", "new/shell64_shell_perblock_build.csv"),
    ]
    lines.append("| case / op | 旧 total (ms) | 新 total (ms) | total 旧/新 | 旧→新 isOpen p50 (ms) | 旧→新 apply p50 (ms) |")
    lines.append("|---|---:|---:|---:|---:|---:|")
    out_rows = []
    for old_rel, new_rel in cases:
        opath = HERE / old_rel
        npath = HERE / new_rel
        if not opath.exists() or not npath.exists():
            continue
        o, n = load_summary(opath), load_summary(npath)
        for (c, op, m) in sorted(o):
            if m != "total" or (c, op, m) not in n:
                continue
            ot, nt = float(o[(c, op, m)]["total_ms"]), float(n[(c, op, m)]["total_ms"])
            oi, ni = o.get((c, op, "isopen")), n.get((c, op, "isopen"))
            oa, na = o.get((c, op, "apply")), n.get((c, op, "apply"))
            lines.append(
                f"| {op} | {ot:,.1f} | {nt:,.1f} | {ot/nt:.2f}× | "
                f"{oi['p50_ms']} → {ni['p50_ms']} | {oa['p50_ms']} → {na['p50_ms']} |"
            )
            out_rows.append((c, op, ot, nt, ot/nt, oi["p50_ms"], ni["p50_ms"]))
    # wall destroy: only fixed engine run (old baseline is the 20-minute case in the previous report)
    wd = load_summary(HERE / "new" / "shell200_wall_perblock_destroy.csv")
    if wd:
        for (c, op, m), r in sorted(wd.items()):
            if m == "total":
                oi = wd[(c, op, "isopen")]
                lines.append(f"| {op} (新引擎单独复测) | — | {float(r['total_ms']):,.1f} | — | — → {oi['p50_ms']} | — |")
    (HERE / "SUMMARY.md").write_text("\n".join(lines) + "\n", encoding="utf-8")
    print("\n".join(lines))


if __name__ == "__main__":
    main()
