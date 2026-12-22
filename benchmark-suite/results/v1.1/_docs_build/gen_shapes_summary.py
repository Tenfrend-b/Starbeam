# -*- coding: utf-8 -*-
"""Compact summary table for the Round-2 new shapes (SCENARIOS §1.2).

Reads bench-round2/round2_shapes_new_percentiles.csv (final engine) and/or
round2_shapes_percentiles.csv (old 1.1-final baseline) and writes
tables/new_shapes.md. Full tables live in bench-round2/ROUND2_SHAPES.md.
"""
import csv
import os

HERE = os.path.dirname(os.path.abspath(__file__))
V11 = os.path.dirname(HERE)
BR = os.path.join(V11, "bench-round2")
OUT = os.path.join(HERE, "tables", "new_shapes.md")


def read(path):
    if not os.path.exists(path):
        return {}
    out = {}
    with open(path, "r", encoding="utf-8-sig", newline="") as f:
        for r in csv.DictReader(f):
            out[r["series_id"]] = r
    return out


def f(r, key, digits=3):
    if not r:
        return "—"
    v = r.get(key)
    if v in (None, ""):
        return "—"
    x = float(v)
    if x >= 1000:
        return f"{x:,.0f}"
    if x >= 100:
        return f"{x:,.1f}"
    if x >= 10:
        return f"{x:,.2f}"
    if x >= 1:
        return f"{x:,.3f}" if digits >= 3 else f"{x:,.2f}"
    if x >= 0.01:
        return f"{x:.4f}"
    return f"{x:.5f}"


def cnt(r, key):
    if not r:
        return "—"
    v = r.get(key)
    return f"{int(float(v)):,}" if v not in (None, "") else "—"


def pair(old, new, key, digits=3):
    """old→new when both available and distinct; else whichever exists."""
    a, b = f(old, key, digits), f(new, key, digits)
    if old and new and old is not new:
        return f"{a} → {b}"
    return b if new else a


def main():
    old = read(os.path.join(BR, "round2_shapes_percentiles.csv"))
    new = read(os.path.join(BR, "round2_shapes_new_percentiles.csv"))
    have_new = bool(new)
    primary = new if have_new else old
    if not primary:
        print("no shape CSVs yet")
        return
    shapes = sorted(set(sid.split("/", 1)[1] for sid in primary if "/" in sid))
    order = ["sphere16", "sphere32", "sphere64", "sphere128", "sphere200"]
    combos = [(16, 2), (32, 2), (32, 4), (64, 2), (64, 4), (64, 8), (128, 4), (128, 8), (128, 16), (200, 8), (200, 16), (200, 32)]
    order += [f"torus_{d}_r{r}" for d, r in combos] + [f"sqring_{d}_r{r}" for d, r in combos]
    order = [s for s in order if s in shapes]

    out = []
    src = "新引擎（`round2_shapes_new_percentiles.csv`）" if have_new else "旧 1.1-final 基线（`round2_shapes_percentiles.csv`；新引擎 shapes 尚未落盘）"
    out.append(f"> 数据来源：{src}。完整表（定义、A/群/barrier、逐块分位、各动作）见 [`bench-round2/ROUND2_SHAPES.md`](bench-round2/ROUND2_SHAPES.md)。")
    out.append("")
    if have_new:
        out.append("**球 / 圆环 / 方环（旧 1.1-final → 新引擎；p50 / 总耗时单位 ms）：**")
    else:
        out.append("**球 / 圆环 / 方环（旧 1.1-final 基线；新引擎数据落盘后更新；ms）：**")
    out.append("")
    hdr = ["形状", "A0", "基线 p50", "逐块墙 n", "逐块墙 总计", "逐块墙 p50", "逐块墙 p95", "逐块墙 p99", "逐块墙 max", "门开 p50", "门关 p50", "整批切 p50", "整批还原 p50"]
    out.append("| " + " | ".join(hdr) + " |")
    out.append("|" + "|".join(["---"] * len(hdr)) + "|")
    for s in order:
        b = primary.get(f"baseline_build/{s}")
        w = primary.get(f"wall_perblock_build/{s}")
        ow = old.get(f"wall_perblock_build/{s}")
        do = primary.get(f"door_open/{s}")
        dc = primary.get(f"door_close/{s}")
        wb = primary.get(f"wall_batch_build/{s}")
        wk = primary.get(f"wall_batch_break/{s}")
        row = [f"`{s}`", cnt(b, "aAfter"), pair(old.get(f"baseline_build/{s}"), b, "p50_ms"),
               cnt(w, "n"),
               pair(ow, w, "total_ms"), pair(ow, w, "p50_ms"), pair(ow, w, "p95_ms"),
               pair(ow, w, "p99_ms"), pair(ow, w, "max_ms"),
               pair(old.get(f"door_open/{s}"), do, "p50_ms"), pair(old.get(f"door_close/{s}"), dc, "p50_ms"),
               pair(old.get(f"wall_batch_build/{s}"), wb, "p50_ms"), pair(old.get(f"wall_batch_break/{s}"), wk, "p50_ms")]
        out.append("| " + " | ".join(row) + " |")
    out.append("")
    out.append("**葡萄形（`grape_medium` 512³ / `grape_large` 768³；旧 → 新，n 见括号）：**")
    out.append("")
    ghdr = ["指标", "grape_medium", "grape_large"]
    out.append("| " + " | ".join(ghdr) + " |")
    out.append("|---|---|---|")
    specs = [
        ("A0 / 基线群", lambda g: f"{cnt(primary.get(f'baseline_build/{g}'), 'aAfter')} / {cnt(primary.get(f'baseline_build/{g}'), 'groupsAfter')}"),
        ("基线重建 p50 ms", lambda g: pair(old.get(f"baseline_build/{g}"), primary.get(f"baseline_build/{g}"), "p50_ms")),
        ("颈部整批切 p50 ms（W=29）", lambda g: pair(old.get(f"necksplit_batch_cut/{g}"), primary.get(f"necksplit_batch_cut/{g}"), "p50_ms")),
        ("颈部整批还原 p50 ms", lambda g: pair(old.get(f"necksplit_batch_restore/{g}"), primary.get(f"necksplit_batch_restore/{g}"), "p50_ms")),
        ("颈部逐块切：n / total / p50 / p99 / max ms", lambda g: f"{cnt(primary.get(f'necksplit_perblock_cut/{g}'), 'n')} / " + pair(old.get(f"necksplit_perblock_cut/{g}"), primary.get(f"necksplit_perblock_cut/{g}"), "total_ms") + " / " + pair(old.get(f"necksplit_perblock_cut/{g}"), primary.get(f"necksplit_perblock_cut/{g}"), "p50_ms") + " / " + pair(old.get(f"necksplit_perblock_cut/{g}"), primary.get(f"necksplit_perblock_cut/{g}"), "p99_ms") + " / " + pair(old.get(f"necksplit_perblock_cut/{g}"), primary.get(f"necksplit_perblock_cut/{g}"), "max_ms")),
        ("颈部 1 格门：开 / 关 p50 ms", lambda g: pair(old.get(f"neck_door_open/{g}"), primary.get(f"neck_door_open/{g}"), "p50_ms") + " / " + pair(old.get(f"neck_door_close/{g}"), primary.get(f"neck_door_close/{g}"), "p50_ms")),
        ("逐格雕一颗葡萄 build：n / total / p50 / p99 / max ms", lambda g: f"{cnt(primary.get(f'grape_ball_build/{g}'), 'n')} / " + pair(old.get(f"grape_ball_build/{g}"), primary.get(f"grape_ball_build/{g}"), "total_ms") + " / " + pair(old.get(f"grape_ball_build/{g}"), primary.get(f"grape_ball_build/{g}"), "p50_ms") + " / " + pair(old.get(f"grape_ball_build/{g}"), primary.get(f"grape_ball_build/{g}"), "p99_ms") + " / " + pair(old.get(f"grape_ball_build/{g}"), primary.get(f"grape_ball_build/{g}"), "max_ms")),
        ("逐格回填一颗葡萄 destroy：total / p50 / p99 / max ms", lambda g: pair(old.get(f"grape_ball_destroy/{g}"), primary.get(f"grape_ball_destroy/{g}"), "total_ms") + " / " + pair(old.get(f"grape_ball_destroy/{g}"), primary.get(f"grape_ball_destroy/{g}"), "p50_ms") + " / " + pair(old.get(f"grape_ball_destroy/{g}"), primary.get(f"grape_ball_destroy/{g}"), "p99_ms") + " / " + pair(old.get(f"grape_ball_destroy/{g}"), primary.get(f"grape_ball_destroy/{g}"), "max_ms")),
    ]
    for label, fn in specs:
        out.append("| " + " | ".join([label, fn("grape_medium"), fn("grape_large")]) + " |")
    out.append("")
    out.append("> 葡萄基线重建在全 BARRIER 的 512³/768³ 域上较贵（`grape_large` 约 13.7 s：全图 barrier 扫描 + 重建），这是**重建代价**，不是颈部切断成本；切断/门/逐格动作的耗时见上表。`shell_perblock_*` 仅 D≤32 的 6 个形状跑了（见 ROUND2_SHAPES.md）；`sphere200` 无逐块外壳。`A0` 与群数由 oracle 校验；`wall_perblock_build` 的 max 是最后一块真分裂。")
    os.makedirs(os.path.dirname(OUT), exist_ok=True)
    with open(OUT, "w", encoding="utf-8", newline="\n") as fh:
        fh.write("\n".join(out) + "\n")
    print("wrote", OUT, "source=", "new" if have_new else "old", "shapes:", len(order))


if __name__ == "__main__":
    main()
