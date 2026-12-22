#!/usr/bin/env python3
"""Generate ROUND2_SHAPES.md from bench-round2/round2_shapes_*.csv (new shapes addendum)."""
import argparse
import csv
import os
import sys


def read_csv(path):
    if not os.path.exists(path):
        return []
    with open(path, newline="", encoding="utf-8-sig") as f:
        return list(csv.DictReader(f))


def by_id(rows):
    return {r["series_id"]: r for r in rows}


def fnum(v, nd=3):
    try:
        return f"{float(v):,.{nd}f}"
    except (TypeError, ValueError):
        return "—"


def inum(v):
    try:
        return f"{int(float(v)):,}"
    except (TypeError, ValueError):
        return "—"


def table(hdr, rows):
    out = ["| " + " | ".join(hdr) + " |", "|" + "|".join(["---"] * len(hdr)) + "|"]
    for r in rows:
        out.append("| " + " | ".join(str(c) for c in r) + " |")
    return "\n".join(out)


def main():
    ap = argparse.ArgumentParser()
    ap.add_argument("--dir", default=os.path.dirname(os.path.abspath(__file__)))
    ap.add_argument("--out", default="")
    args = ap.parse_args()
    d = args.dir
    old = by_id(read_csv(os.path.join(d, "round2_shapes_percentiles.csv")))
    new = by_id(read_csv(os.path.join(d, "round2_shapes_new_percentiles.csv")))
    o = []
    def p(x=""):
        o.append(x)
    p("# Starbeam 1.1 Round-2 新形状基准（`ROUND2_SHAPES.md`）")
    p()
    p("> 2026-12-21 · 纯 Java 引擎探针（`Round2Bench` 的 `shapes` section）· 旧基线 = 冻结 1.1-final（8234971C…）；新引擎 = **最终 A+ 修复版**（`lib/starbeam-engine-1.1-opt.jar`，源 `SealEngine.java` SHA `31E58568…CC91D206`，class `ef8cd0cd…`）；初版 Path B（6B9F58F5）的新形状数据留档在 `round2_shapes_new_6b9f58f5_*`。")
    p("> 数据：`round2_shapes_{perf,steps,percentiles}.csv`（旧基线）、`round2_shapes_new_{perf,steps,percentiles}.csv`（最终优化引擎，46.0 s / 0 fail / 231,676 步）；生成脚本 `analyze-shapes.py`。全量旧形状表见 `ROUND2_TABLES.md` / `ROUND2_BENCH.md`。")
    p()
    p("## 0. 定义与口径（外径含 1 格壳）")
    p()
    p("- 所有新形状都在**官方 placement 风格**下构建：design 坐标 0..D-1，region = interior bbox 各扩 1，四周再留 `PAD=2`，按 16 对齐到域（D=16→32³, 32→48³, 64→80³, 128→144³, 200→208³）。")
    p("- **球 `sphereD`**：外径 D（含 1 格壳）。空气 = 球心 (D−1)/2、半径 (D−2)/2 的球（cell-centre 判定：`(2x−(D−1))²+(2y−(D−1))²+(2z−(D−1))² ≤ (D−2)²`）；壳 = 与空气 6 邻接非空气格（skin）。切面 = x=D/2 的整圆盘，门/室内单格 = (D/2,D/2,D/2)；阴影破 = 敲掉 (0,D/2,D/2) 外壳（阴影长 D−2）。")
    p("- **圆环（torus）`torus_D<D>_r<r>`**：外径 D 含 1 格壳；中心线圆半径 `R_major = D/2 − r − 1`，管空气半径 r（cell-centre 到中心线距离 ≤ r）；外半径 = R_major+r+1 = D/2；中心孔半径 = R_major−r−1（须 ≥1 才是真正的环）。合法条件 `D > 4r+4`；本轮覆盖 r=2,4,8,16,32 的组合（见矩阵）。切断操作 = 取 `x=floor(c+R_major)` 与 `x=ceil(c−R_major)` 两个平面上的全部 A 格（c=(D−1)/2；平面穿过 ±x 端，弯管与平面相交成大片斜截面，W 大于 2πr²，见各形状 W）。补上后环被切成 **3 群**：两个端帽 + 中间大段（如 `torus_200_r32`: 145992/145992/1047136）；门 = `+x` 端帽截面中心 1 格 → 开门后 **2 群**（端帽并入中段），关门回 **3 群**，全拆回 1 群。")
    p("- **方环 `sqring_D<D>_r<r>`**：外径 D 含 1 格壳；中心线 = xz 平面内半边长 `h = D/2 − r − 1` 的方形（轴对齐、尖角）回路，管空气半径 r（cell-centre 到方形回路的距离 ≤ r；角部为到角点的欧氏距离）。外半径 = h+r+1 = D/2；中心方孔半边长 = h−r−1（须 ≥1）。合法条件 `D > 4r+6`；切面 = z=floor((D−1)/2) 平面上的左右两处管截面（同一平面同时切左右两段），补上 → 2 群；门 = 右侧截面中心 1 格。")
    p("- **葡萄 `grape_medium` / `grape_large`**：**全 BARRIER 世界**（`BinaryStarMap(dim,dim,dim)` + `resetAllBarrier()`），把“葡萄”雕刻成 PASSABLE：每颗葡萄 = 半径 r=12 的球，同囊内球心间距 14（2×2×2 或 3×2×2 网格，强重叠 → 接触处打通）；囊与囊之间用**截面积半径 3 的细颈圆柱**（沿 x 轴，从囊心到囊心）连接。A = 被雕刻的 PASSABLE 格（全 BARRIER 世界中它们六向必命中 barrier），群 = 这些格的 6 连通分量。")
    p("  - `grape_medium`：512³ 域；64 球 = 8 囊 × 8 球（2×2×2，球心偏移 ±7），囊心 x=64,112,…,400，y=z=256；相邻囊用 7 条细颈串成一条链 → 基线 **1 群**（A=314,239）。颈部切面 x=232（第 3–4 囊之间，W=29），切断 → 2 群；门=(232,256,256)。")
    p("  - `grape_large`：**768³** 域；216 球 = 18 囊 × 12 球（3×2×2，球心偏移 x∈{−8,0,8}, y,z∈{−5,5}；r=10），6 条链 × 每链 3 囊；链心 x=180,240,300，y=384，z=200+70g（g=0..5）；链间不相连 → 基线 **6 群**（每群 A=73,363，总 A=440,178）。颈部切面 x=270（链 g=2 的第 1–2 囊之间，W=29），切断 → **7 群**（24,309 + 49,025 + 73,363×5）；门=(270,384,340) 开门 → 6 群（73,335 + 73,363×5）；关门回 7 群；恢复 6 群。")
    p("- **R512 圆环不做**：外半径 512 含 1 格壳、中心线 495、截面 16、装入 1024³ 的 `torus_R512` 由 `standalone-core` 独立运行（本探针不包含，避免超出域/重复口径）。")
    p("- 逐格建拆（葡萄）：**一颗葡萄**（r=12 球，7,153 格；r=10 球，4,169 格）从全 BARRIER 逐格改 PASSABLE（随机顺序）→ 逐格改回 BARRIER（逆序）；均为 `applyChanges` 单格一步。整颗葡萄串的 31 万/65 万格不做逐格（运行时间不可接受），逐块墙/颈切面覆盖整串的切断与恢复。")
    p("- 球/环的“逐格建拆”：`wall_perblock_build/destroy`（隔墙/截面逐块砌/拆）；D≤32 的球与环另外做 `shell_perblock_build/destroy`（从全 PASSABLE 按到源点距离逐块放基线 barrier / 逆序拆）。分位数为 nearest-rank；每形状 n 见各表（W 小则多周期，W 大则 1–2 周期）。重形状（D≥128 或 A≥1M）的 checkpoint 减为 W−1/W/恢复点，verify 只在首周期关键点；独立 oracle 在每次 checkpoint 校验 A 与群大小。")
    p()
    # correctness
    perf = read_csv(os.path.join(d, "round2_shapes_perf.csv"))
    if perf:
        checks = [r for r in perf if r.get("kind") == "check"]
        env = {r.get("op"): r.get("notes") for r in perf if r.get("kind") == "env"}
        ver = [c for c in checks if c.get("verifyOk") not in ("", "skipped")]
        o2 = [c for c in checks if c.get("oracle2A", "") != ""]
        bad = [c for c in checks if c.get("verifyOk") == "false" or c.get("sizeMatch") == "false"]
        p("## 1. 正确性（旧基线 run）")
        p()
        p(f"- check 行 **{len(checks)}**；verify() **{len(ver)}** 次（ok={sum(1 for c in ver if c['verifyOk']=='true')}）；独立 oracle 校验 **{len(o2)}** 次（sizeMatch true={sum(1 for c in o2 if c['sizeMatch']=='true')}）；失败 **{len(bad)}**。")
        p(f"- result env: `{env.get('result','(missing)')}`")
        p()
    # helpers
    def row_stats(tbl, prefix, name, cols=("n", "total_ms", "p50_ms", "p70_ms", "p80_ms", "p95_ms", "p99_ms", "max_ms")):
        r = tbl.get(f"{prefix}/{name}")
        if not r:
            return ["—"] * len(cols)
        out = []
        for c in cols:
            if c == "n":
                out.append(inum(r["n"]))
            elif c in ("splits", "floodRuns", "fastNegated", "fastNegationMisses"):
                out.append(inum(r.get(c, "")))
            else:
                out.append(fnum(r.get(c, ""), 3 if c in ("total_ms",) else 4))
        return out

    def shape_row(tbl, name):
        b = tbl.get(f"baseline_build/{name}", {})
        w = tbl.get(f"wall_perblock_build/{name}", {})
        return b, w

    def block_stats(name, prefix="wall_perblock_build"):
        r = old.get(f"{prefix}/{name}")
        if not r:
            return "—"
        return (f"n={inum(r['n'])}; total {fnum(r['total_ms'],2)} ms; p50 {fnum(r['p50_ms'],4)}; p70 {fnum(r['p70_ms'],4)}; "
                f"p80 {fnum(r['p80_ms'],4)}; p95 {fnum(r['p95_ms'],4)}; p99 {fnum(r['p99_ms'],4)}; max {fnum(r['max_ms'],4)} ms")

    # ---- spheres ----
    spheres = ["sphere16", "sphere32", "sphere64", "sphere128", "sphere200"]
    p("## 2. 球（外径含 1 格壳）")
    p()
    hdr = ["shape", "域", "A0", "基线群", "barrier", "W", "墙后群", "分裂后大小", "baseline rebuild ms", "逐块墙 ordered (n/total/p50/p70/p80/p95/p99/max)", "门开 p50", "门关 p50", "整批切 p50", "整批还原 p50", "逐块外壳 build/destroy ms"]
    rows = []
    for n in spheres:
        b = old.get(f"baseline_build/{n}", {})
        w = old.get(f"wall_perblock_build/{n}", {})
        ch = [r for r in perf if r.get("kind") == "check" and r.get("scenario") == n and r.get("phase") == "wall_perblock_build" and r.get("expectedGroups", "") != ""]
        split = ch[-1]["expectedGroups"] if ch else "—"
        # baseline groups from a check row with phase baseline
        bc = [r for r in perf if r.get("kind") == "check" and r.get("scenario") == n and r.get("phase") == "baseline"]
        bg = (sum(1 for x in bc[0]["groupSizes"].split("/") if x) if bc and bc[0].get("groupSizes") else "—")
        shell = old.get(f"shell_perblock_build/{n}")
        shtxt = "—"
        if shell:
            sd = old.get(f"shell_perblock_destroy/{n}")
            shtxt = f"{fnum(shell['total_ms'],2)} / {fnum(sd['total_ms'],2) if sd else '—'}"
        a0v = int(float(b.get("aAfter") or 0)); wv = a0v - int(float(w.get("aAfter") or 0)) if w else 0
        rows.append([n, "208³" if n == "sphere200" else ("144³" if n == "sphere128" else ("80³" if n == "sphere64" else ("48³" if n == "sphere32" else "32³"))),
                     inum(b.get("aAfter")), bg, inum(shell["n"] if shell else ""), inum(wv), inum(w.get("groupsAfter")), split,
                     fnum(b.get("total_ms"), 2), block_stats(n), fnum(old.get(f"door_open/{n}", {}).get("p50_ms"), 4),
                     fnum(old.get(f"door_close/{n}", {}).get("p50_ms"), 4), fnum(old.get(f"wall_batch_build/{n}", {}).get("p50_ms"), 4),
                     fnum(old.get(f"wall_batch_break/{n}", {}).get("p50_ms"), 4), shtxt])
    p(table(hdr, rows))
    p()
    p("（`barrier` 列取自 `shell_perblock_build` 的步数；`shell200` 无逐块外壳，显示 —。`墙后群`=W 全部砌好后的群数；`分裂后大小` 来自该 checkpoint 的独立 oracle。`门开`=门格 A+1，`门关`=门格 A−1 再分裂；整批切/还原 = `wall_batch_build/break`。）")
    p()
    # ---- torus ----
    combos = [(16, 2), (32, 2), (32, 4), (64, 2), (64, 4), (64, 8), (128, 4), (128, 8), (128, 16), (200, 8), (200, 16), (200, 32)]
    p("## 3. 圆环（torus，方形/圆形中心线；外径 D 含 1 格壳）")
    p()
    hdr = ["shape", "D", "r", "R_major", "中心孔半径", "A0", "基线群", "barrier", "W", "墙后群", "分裂后大小", "baseline ms", "逐块墙 ordered (n; total; p50/p70/p80/p95/p99/max)", "门开 p50", "门关 p50", "整批切 p50", "整批还原 p50", "逐块外壳 build/destroy ms"]
    rows = []
    for (D, r) in combos:
        n = f"torus_{D}_r{r}"
        b = old.get(f"baseline_build/{n}", {})
        w = old.get(f"wall_perblock_build/{n}", {})
        ch = [x for x in perf if x.get("kind") == "check" and x.get("scenario") == n and x.get("phase") == "wall_perblock_build" and x.get("expectedGroups", "") != ""]
        split = ch[-1]["expectedGroups"] if ch else "—"
        bc = [x for x in perf if x.get("kind") == "check" and x.get("scenario") == n and x.get("phase") == "baseline"]
        bg = (sum(1 for x in bc[0]["groupSizes"].split("/") if x) if bc and bc[0].get("groupSizes") else "—")
        shell = old.get(f"shell_perblock_build/{n}")
        shtxt = "—"
        if shell:
            sd = old.get(f"shell_perblock_destroy/{n}")
            shtxt = f"{fnum(shell['total_ms'],2)} / {fnum(sd['total_ms'],2) if sd else '—'}"
        Rm = D // 2 - r - 1
        a0v = int(float(b.get("aAfter") or 0)); wv = a0v - int(float(w.get("aAfter") or 0)) if w else 0
        rows.append([n, D, r, Rm, Rm - r - 1, inum(b.get("aAfter")), bg, inum(shell["n"] if shell else ""), inum(wv), inum(w.get("groupsAfter")), split,
                     fnum(b.get("total_ms"), 2), block_stats(n), fnum(old.get(f"door_open/{n}", {}).get("p50_ms"), 4),
                     fnum(old.get(f"door_close/{n}", {}).get("p50_ms"), 4), fnum(old.get(f"wall_batch_build/{n}", {}).get("p50_ms"), 4),
                     fnum(old.get(f"wall_batch_break/{n}", {}).get("p50_ms"), 4), shtxt])
    p(table(hdr, rows))
    p()
    # ---- square ring ----
    p("## 4. 方环（方形中心线 + 圆截面管；外径 D 含 1 格壳）")
    p()
    hdr = ["shape", "D", "r", "h(中心线半边长)", "中心方孔半边长", "A0", "基线群", "barrier", "W", "墙后群", "分裂后大小", "baseline ms", "逐块墙 ordered (n; total; p50/p70/p80/p95/p99/max)", "门开 p50", "门关 p50", "整批切 p50", "整批还原 p50", "逐块外壳 build/destroy ms"]
    rows = []
    for (D, r) in combos:
        n = f"sqring_{D}_r{r}"
        b = old.get(f"baseline_build/{n}", {})
        w = old.get(f"wall_perblock_build/{n}", {})
        ch = [x for x in perf if x.get("kind") == "check" and x.get("scenario") == n and x.get("phase") == "wall_perblock_build" and x.get("expectedGroups", "") != ""]
        split = ch[-1]["expectedGroups"] if ch else "—"
        bc = [x for x in perf if x.get("kind") == "check" and x.get("scenario") == n and x.get("phase") == "baseline"]
        bg = (sum(1 for x in bc[0]["groupSizes"].split("/") if x) if bc and bc[0].get("groupSizes") else "—")
        shell = old.get(f"shell_perblock_build/{n}")
        shtxt = "—"
        if shell:
            sd = old.get(f"shell_perblock_destroy/{n}")
            shtxt = f"{fnum(shell['total_ms'],2)} / {fnum(sd['total_ms'],2) if sd else '—'}"
        h = D // 2 - r - 1
        a0v = int(float(b.get("aAfter") or 0)); wv = a0v - int(float(w.get("aAfter") or 0)) if w else 0
        rows.append([n, D, r, h, h - r - 1, inum(b.get("aAfter")), bg, inum(shell["n"] if shell else ""), inum(wv), inum(w.get("groupsAfter")), split,
                     fnum(b.get("total_ms"), 2), block_stats(n), fnum(old.get(f"door_open/{n}", {}).get("p50_ms"), 4),
                     fnum(old.get(f"door_close/{n}", {}).get("p50_ms"), 4), fnum(old.get(f"wall_batch_build/{n}", {}).get("p50_ms"), 4),
                     fnum(old.get(f"wall_batch_break/{n}", {}).get("p50_ms"), 4), shtxt])
    p(table(hdr, rows))
    p()
    # ---- grapes ----
    p("## 5. 葡萄形（全 BARRIER 世界雕刻；r=12 球，接触处重叠打通，细颈 r=3）")
    p()
    hdr = ["指标", "grape_medium（512³, 64 球, 8 囊, 1 链）", "grape_large（768³, 216 球, 18 囊, 6 链）"]
    def g(name, prefix, col="p50_ms"):
        r = old.get(f"{prefix}/{name}")
        return fnum(r.get(col, ""), 4) if r else "—"
    def gt(name, prefix, col="total_ms"):
        r = old.get(f"{prefix}/{name}")
        return fnum(r.get(col, ""), 2) if r else "—"
    def gn(name, prefix):
        r = old.get(f"{prefix}/{name}")
        return inum(r["n"]) if r else "—"
    gm, gl = "grape_medium", "grape_large"
    rows = [
        ["A0（空气格）", inum(old.get(f"baseline_build/{gm}", {}).get("aAfter")), inum(old.get(f"baseline_build/{gl}", {}).get("aAfter"))],
        ["基线群数", inum(old.get(f"baseline_build/{gm}", {}).get("groupsAfter")), inum(old.get(f"baseline_build/{gl}", {}).get("groupsAfter"))],
        ["baseline rebuild（ms, 单次）", gt(gm, "baseline_build"), gt(gl, "baseline_build")],
        ["map_fill（ms, all-BARRIER+雕刻）", fnum([r for r in perf if r.get("kind") == "baseline" and r.get("scenario") == gm and r.get("phase") == "map_fill"][0]["ms"], 2) if perf else "—",
         fnum([r for r in perf if r.get("kind") == "baseline" and r.get("scenario") == gl and r.get("phase") == "map_fill"][0]["ms"], 2) if perf else "—"],
        ["室内单格 A−1 p50（球心；n=2）", g(gm, "interior_put"), g(gl, "interior_put")],
        ["室内单格 A+1 p50", g(gm, "interior_remove"), g(gl, "interior_remove")],
        ["颈部切面 W", "29", "29"],
        ["颈部逐块切 ordered n / total ms / p50 / p95 / p99 / max", f"{gn(gm,'necksplit_perblock_cut')} / {gt(gm,'necksplit_perblock_cut')} / {g(gm,'necksplit_perblock_cut')} / {g(gm,'necksplit_perblock_cut','p95_ms')} / {g(gm,'necksplit_perblock_cut','p99_ms')} / {g(gm,'necksplit_perblock_cut','max_ms')}",
         f"{gn(gl,'necksplit_perblock_cut')} / {gt(gl,'necksplit_perblock_cut')} / {g(gl,'necksplit_perblock_cut')} / {g(gl,'necksplit_perblock_cut','p95_ms')} / {g(gl,'necksplit_perblock_cut','p99_ms')} / {g(gl,'necksplit_perblock_cut','max_ms')}"],
        ["切断后 / 开门 / 关门 / 恢复 的 oracle 群大小", "2 群 157105/157105；开 1 群 314211；关 2 群；恢复 1 群 314239", "7 群 24309/49025/73363×5；开 6 群 73335/73363×5；关 7 群；恢复 6×73363"],
        ["颈部逐块恢复 ordered n / total ms / p50", f"{gn(gm,'necksplit_perblock_restore')} / {gt(gm,'necksplit_perblock_restore')} / {g(gm,'necksplit_perblock_restore')}", f"{gn(gl,'necksplit_perblock_restore')} / {gt(gl,'necksplit_perblock_restore')} / {g(gl,'necksplit_perblock_restore')}"],
        ["颈部门开 p50（6 次）", g(gm, "neck_door_open"), g(gl, "neck_door_open")],
        ["颈部门关 p50（6 次）", g(gm, "neck_door_close"), g(gl, "neck_door_close")],
        ["颈部整批切 p50 / 恢复 p50", f"{g(gm,'necksplit_batch_cut')} / {g(gm,'necksplit_batch_restore')}", f"{g(gl,'necksplit_batch_cut')} / {g(gl,'necksplit_batch_restore')}"],
        ["逐格雕一颗葡萄（r=12→7,153 格；r=10→4,169 格）build n / total / p50 / p95 / p99 / max", f"{gn(gm,'grape_ball_build')} / {gt(gm,'grape_ball_build')} / {g(gm,'grape_ball_build')} / {g(gm,'grape_ball_build','p95_ms')} / {g(gm,'grape_ball_build','p99_ms')} / {g(gm,'grape_ball_build','max_ms')}",
         f"{gn(gl,'grape_ball_build')} / {gt(gl,'grape_ball_build')} / {g(gl,'grape_ball_build')} / {g(gl,'grape_ball_build','p95_ms')} / {g(gl,'grape_ball_build','p99_ms')} / {g(gl,'grape_ball_build','max_ms')}"],
        ["逐格回填一颗葡萄 destroy n / total / p50 / p95 / p99 / max", f"{gn(gm,'grape_ball_destroy')} / {gt(gm,'grape_ball_destroy')} / {g(gm,'grape_ball_destroy')} / {g(gm,'grape_ball_destroy','p95_ms')} / {g(gm,'grape_ball_destroy','p99_ms')} / {g(gm,'grape_ball_destroy','max_ms')}",
         f"{gn(gl,'grape_ball_destroy')} / {gt(gl,'grape_ball_destroy')} / {g(gl,'grape_ball_destroy')} / {g(gl,'grape_ball_destroy','p95_ms')} / {g(gl,'grape_ball_destroy','p99_ms')} / {g(gl,'grape_ball_destroy','max_ms')}"],
    ]
    p(table(hdr, rows))
    p()
    # split groups from checks for grapes
    for name in (gm, gl):
        ch = [x for x in perf if x.get("kind") == "check" and x.get("scenario") == name and x.get("phase") in ("baseline", "necksplit_perblock_cut", "neck_door_open", "neck_door_close", "necksplit_perblock_restore")]
        if ch:
            p(f"- **{name}** oracle 群大小：")
            seen = set()
            for x in ch:
                key = (x["phase"], x["expectedGroups"])
                if key in seen:
                    continue
                seen.add(key)
                p(f"  - {x['phase']}: `{x['expectedGroups']}`（A={x.get('oracle2A')}）")
    p()
    # fast negation old vs new on new shapes
    if new:
        p("## 6. 新形状上的 fast negation（旧 8234971C vs 最终 A+ 修复版 31E58568）")
        p()
        p("同场景、同参数；旧/新均是 `wall_perblock_build` 有序逐块（其他周期参数一致）。")
        p()
        hdr = ["shape", "旧 n", "旧 total", "旧 p50", "旧 p95", "旧 p99", "旧 floods", "新 n", "新 total", "新 p50", "新 p95", "新 p99", "新 floods", "fastNegated", "fastNegationMisses", "total 加速", "p50 加速"]
        rows = []
        names = spheres + [f"torus_{D}_r{r}" for (D, r) in combos] + [f"sqring_{D}_r{r}" for (D, r) in combos]
        for n in names:
            a = old.get(f"wall_perblock_build/{n}")
            b = new.get(f"wall_perblock_build/{n}")
            if not a or not b:
                continue
            ot, nt = float(a["total_ms"]), float(b["total_ms"])
            op, np_ = float(a["p50_ms"]), float(b["p50_ms"])
            rows.append([n, inum(a["n"]), fnum(ot, 2), fnum(op, 4), fnum(a["p95_ms"], 4), fnum(a["p99_ms"], 4), inum(a.get("floodRuns", "")),
                         inum(b["n"]), fnum(nt, 2), fnum(np_, 4), fnum(b["p95_ms"], 4), fnum(b["p99_ms"], 4), inum(b.get("floodRuns", "")),
                         inum(b.get("fastNegated", "")), inum(b.get("fastNegationMisses", "")),
                         fnum(ot / nt if nt else 0, 2), fnum(op / np_ if np_ else 0, 2)])
        p(table(hdr, rows))
        p()
        rows = []
        for n in (gm, gl):
            a = old.get(f"necksplit_perblock_cut/{n}")
            b = new.get(f"necksplit_perblock_cut/{n}")
            if a and b:
                rows.append([n, inum(a["n"]), fnum(a["total_ms"], 2), fnum(a["p50_ms"], 4), fnum(a["p99_ms"], 4), inum(a.get("floodRuns", "")),
                             inum(b["n"]), fnum(b["total_ms"], 2), fnum(b["p50_ms"], 4), fnum(b["p99_ms"], 4), inum(b.get("floodRuns", "")),
                             inum(b.get("fastNegated", "")), inum(b.get("fastNegationMisses", ""))])
        if rows:
            p("葡萄颈部逐块切（`necksplit_perblock_cut`）：")
            p()
            p(table(["grape", "旧 n", "旧 total", "旧 p50", "旧 p99", "旧 floods", "新 n", "新 total", "新 p50", "新 p99", "新 floods", "fastNegated", "fastNegationMisses"], rows))
            p()
    # ---- definitions / limitations ----
    p("## 7. 观察与限制")
    p()
    p("- 球/环的 `wall_perblock_build` 每步 `removedA=1`；除关门块外每步是 A−1 的局部判定，最后一块触发真分裂（max 值），`p70/p80/p95/p99` 见各表；旧引擎每步 `floodRuns=1`，新引擎 fast negation 把绝大多数步跳过（见 §6 的 hits/misses）。球切出 2 群（如 sphere200: 2001732/2032524）；方环切出 2 群（如 sqring_200_r32: 839516/845972）；torus 切出 3 群（两个端帽 + 中段，见 §3）。")
    p("- 逐块 `wall_perblock_destroy` 每步 `addedA=1`、无 flood：球/方环第一步把两半/两段合回 1 群；torus 从 3 群经拆头两格合并端帽（3→2→1）；逐块外壳 `shell_perblock_*` 仅 D≤32 的 6 个形状（sphere16/32、torus_16_r2、torus_32_r4、sqring_16_r2、sqring_32_r4）；D≥64 的逐格建拆由截面墙覆盖。")
    p("- 葡萄的基线重建（`rebuildIndexFromMap`）在全 BARRIER 的 512³/768³ 域上很贵（见 §5 的 baseline rebuild；768³ 约数十秒量级），这是引擎重建代价而不是切颈代价；因此葡萄的周期复用同一引擎（颈切/恢复回到基线状态），没有每周期重建。`grape_large` 取 768³ 域、216 球（200–400 球要求内）以控制运行时间；`grape_medium` 为 512³/64 球。")
    p("- 葡萄的“逐格建造/拆除”是**单颗葡萄**（r=12 的 7,153 格 / r=10 的 4,169 格）从全 BARRIER 逐格挖空/回填，不是整串 31 万/65 万格；整串的切断/恢复由 29 格颈部截面覆盖。颈切面 W=29 = 半径 3 的圆盘格数。")
    p("- 葡萄单颗逐格挖空采用**随机顺序**：全 BARRIER 世界里每个刚挖出的空格立即是 A，随机挖会先出现大量 1 格小群，随后逐步合并；oracle 在每个 25/50/75/100% 检查点逐一匹配（`grape_ball_build` 的 checkpoint 群列表可能很长，见 `round2_shapes_perf.csv` 的 `expectedGroups`）；填回逆序同理。最终 build=一颗球的 7,153/4,169 格、1 群；destroy=0。")
    p("- 新形状的 n 较小项：baseline n=1（每个形状一次构建）；interior A−1/A+1 n=2；门开/关 n=6（葡萄）/每形状 `wall_perblock` 周期数（球/环小形状最多 6 周期；大形状 1 周期）；`wall_batch_*` n=2–4。分位数样本量见 n；大形状着重看 p50/p95/p99 与 max（关门块）。")
    p("- 独立 oracle 为 `Round2Bench` 内 star-closure+6 连通实现；球/环用全域名 dense oracle（208³ 最大），葡萄用 bbox 稀疏 oracle（全 BARRIER 世界 A=雕刻格）。`verify()` 只在关键 checkpoint 调用（重形状只在首周期首/尾），其耗时单列 `verifyMs`，不计入 applyChanges 时间。")
    p("- 未包含：R512 圆环（由 standalone-core 独立测）、模组对照、Paper 实机、standalone bridge 队列积压；D=200 的 `shell_perblock` 未做；葡萄整串逐格建拆未做（单颗葡萄代替）。")
    p("- 机器与旧 `round2_*` 相同（共享机器，可能有并发 JVM）；绝对时间仅供量级参考；同轮内旧 vs 新/策略相对值更可靠。")
    p()
    text = "\n".join(o) + "\n"
    if args.out:
        with open(args.out, "w", encoding="utf-8") as f:
            f.write(text)
        print(f"wrote {args.out} ({len(o)} lines)")
    else:
        sys.stdout.write(text)


if __name__ == "__main__":
    main()
