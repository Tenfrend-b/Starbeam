# -*- coding: utf-8 -*-
"""Generate ROUND2_PERF_SUMMARY.md (list/table-only quick reference, final engine)."""
import csv, os

ROOT = r"C:\Users\tenfr\Documents\deepseek-harness\第四工作区\starbeam-project"
V11 = os.path.join(ROOT, "benchmark-suite", "results", "v1.1")
BR = os.path.join(V11, "bench-round2")
MC = os.path.join(ROOT, "benchmark-suite", "results", "kernel-mincap-all")


def read(path):
    with open(path, "r", encoding="utf-8-sig", newline="") as f:
        return list(csv.DictReader(f))


def idx(rows):
    return {r["series_id"]: r for r in rows}


def ft(v):
    x = float(v)
    if x >= 1000:
        return f"{x:,.0f}"
    if x >= 100:
        return f"{x:,.1f}"
    if x >= 10:
        return f"{x:,.2f}"
    if x >= 1:
        return f"{x:.3f}".rstrip("0").rstrip(".")
    if x >= 0.01:
        return f"{x:.4f}".rstrip("0").rstrip(".")
    return f"{x:.5f}".rstrip("0").rstrip(".")


def cell(r):
    if not r:
        return "—"
    return f"{ft(r['total_ms'])}（{ft(r['p50_ms'])} / {ft(r['p95_ms'])} / {ft(r['p99_ms'])}）"


def action_table(data, shapes):
    out = ["| 形状 | 基线重建 p50 | 逐块构建：总（p50 / p95 / p99） | 整批构建：总（p50 / p95 / p99） | 逐块拆除：总（p50 / p95 / p99） | 整批拆除：总（p50 / p95 / p99） |",
           "|---|---:|---|---|---|---|"]
    for s in shapes:
        b = data.get(f"baseline_build/{s}")
        out.append("| `" + s + "` | " + (ft(b["p50_ms"]) if b else "—") + " | " +
                   cell(data.get(f"wall_perblock_build/{s}")) + " | " +
                   cell(data.get(f"wall_batch_build/{s}")) + " | " +
                   cell(data.get(f"wall_perblock_destroy/{s}")) + " | " +
                   cell(data.get(f"wall_batch_break/{s}")) + " |")
    return out


def main():
    new = idx(read(os.path.join(V11, "round2_new_percentiles.csv")))
    shapes_new = idx(read(os.path.join(BR, "round2_shapes_new_percentiles.csv")))
    bm = read(os.path.join(MC, "tables", "baseline_matrix_main_ms.csv"))

    regular = ["box5", "box8", "box10", "box12", "box16", "box18", "box32", "shell64", "shell128", "shell200"]
    irregular = ["hall_x", "hall_y", "hall_z", "sphere9", "utube", "net4", "dumbbell"]
    synthetic = ["pipegrid", "pipegrid_z16", "manifold", "manifold_cut3", "thinwall"]
    spheres = ["sphere16", "sphere32", "sphere64", "sphere128", "sphere200"]
    combos = [(16, 2), (32, 2), (32, 4), (64, 2), (64, 4), (64, 8), (128, 4), (128, 8), (128, 16), (200, 8), (200, 16), (200, 32)]
    tori = [f"torus_{d}_r{r}" for d, r in combos]
    sqrings = [f"sqring_{d}_r{r}" for d, r in combos]

    o = []
    o.append("# Starbeam 1.1 第二轮性能速查（最终 A+ 修复版 `31E58568`）")
    o.append("")
    o.append("一句话：最终引擎（Path B 两级归属 + 快否定 + A+ 增量 block 修复）在 `shell200` 上：基线重建 662 ms、有序逐块砌墙 1,579 ms（p50 0.026 ms）、整面一批砌 1,227 ms、整面一批拆 68.4 ms、逐块拆墙 527 ms、开门 0.108 ms、关门 2.85 ms；单格 A+1 0.011 ms。下表均为**最终引擎**实测，单位 ms，`总（p50 / p95 / p99）`；旧版对照与残余项放在脚注。")
    o.append("")
    o.append("- 数据：`round2_new_{perf,steps,percentiles}.csv`（最终引擎 `opt-aplusfix-31e58568`，247.9 s，0 failure，517,100 步，3,753 checks 全过）、`bench-round2/round2_shapes_new_*`（最终，19:36）、`kernel-mincap-all/tables/baseline_matrix_main_ms.csv`。")
    o.append("- 口径：官方 `Geometry.java` 摆放（`shell200` 208³/base2）；逐块 = 每步 1 个 `applyChanges`（有序 = 行主序，拆除 = 逆序）；整批 = 整面隔墙一次 `applyChanges`；基线重建 = `rebuildIndexFromMap`（不含地图填充）。不含 oracle/verify。完整 n、p70/p80、min/max、旧→新对照见 [`ROUND2_NEW_TABLES.md`](bench-round2/ROUND2_NEW_TABLES.md)、[`ROUND2_BENCH.md`](ROUND2_BENCH.md) §9.5、[`SCENARIOS.md`](SCENARIOS.md) §3。")
    o.append("- 注意：最终全量重跑（19:31–19:35）时同机有 shapes/R512/standalone 并发，整批/整行绝对数偏高（如 `shell200` 整面砌 1,227 ms；初版低负载轮曾 510 ms）；基线与旧轮负载不对称。逐块拆墙 `shell200` 仍有 ~4.7× 残余；`shell128` 单格 A+1、`shadow_repair/shell128`、`shell_perblock_build/shell128` 1.57× 等残余见 ROUND2_BENCH §9.5。")
    o.append("")

    o.append("## 1. 规则几何体（方盒 + 方形空房；10 个）")
    o.append("")
    o.extend(action_table(new, regular))
    o.append("")
    o.append("## 2. 异构几何体（长厅 / 球 / U 形管 / 四房环廊 / 哑铃；7 个）")
    o.append("")
    o.extend(action_table(new, irregular))
    o.append("")
    o.append("## 3. 新形状（球 / 圆环 / 方环；29 个；旧→最终见 `ROUND2_SHAPES.md` §6）")
    o.append("")
    o.extend(action_table(shapes_new, spheres + tori + sqrings))
    o.append("")
    o.append("**葡萄形（2 个；全 BARRIER 世界雕刻；颈部切面 W=29；单颗葡萄逐格 build/destroy 为随机顺序）**")
    o.append("")
    o.append("| 形状 | A0 / 基线群 | 基线重建 p50 | 颈部逐块切：总（p50 / p95 / p99） | 颈部整批切：总（p50 / p95 / p99） | 颈部整批还原：总（p50 / p95 / p99） | 单颗葡萄逐格挖空：总（p50 / p95 / p99） | 单颗葡萄逐格回填：总（p50 / p95 / p99） |")
    o.append("|---|---:|---:|---|---|---|---|---|")
    for g in ["grape_medium", "grape_large"]:
        b = shapes_new.get(f"baseline_build/{g}")
        bb = shapes_new.get(f"grape_ball_build/{g}")
        bd = shapes_new.get(f"grape_ball_destroy/{g}")
        o.append("| `" + g + "` | " + (f"{int(float(b['aAfter'])):,} / {int(float(b['groupsAfter']))}" if b else "—") + " | " +
                 (ft(b["p50_ms"]) if b else "—") + " | " + cell(shapes_new.get(f"necksplit_perblock_cut/{g}")) + " | " +
                 cell(shapes_new.get(f"necksplit_batch_cut/{g}")) + " | " + cell(shapes_new.get(f"necksplit_batch_restore/{g}")) + " | " +
                 cell(bb) + " | " + cell(bd) + " |")
    o.append("")
    o.append("**R512 圆环（standalone-only，不占 Paper；1024³、外半径 512 含壳、中心线 495、截面 16、A=2,506,256；最终 standalone jar `C85D464C…`）**")
    o.append("")
    o.append("| 阶段/动作 | 引擎 ms | 端到端 ms | 备注 |")
    o.append("|---|---:|---:|---|")
    o.append("| 基线重建（open-world 薄壳主结果；273,688 barrier） | 1,165.5 | **1,216.0** | solid-rock 对照基线 38,152.6 ms（≈31×，差在 barrier 数量/世界表示） |")
    o.append("| 两处截面切断（z=511，1,624 格 → 2 群） | **269.2** | 281.5 | 群 `[1,251,503, 1,253,128]`；solid-rock 221.4 |")
    o.append("| 还原两处截面（合并） | **28.4** | 37.6 | 回到 1 群 2,506,255 |")
    o.append("| 单格 A− / 补回单格 | 8.12 / 0.21 | 20.95 / 0.56 | 非分裂 |")
    o.append("| 全量 resync | 2,623 | 2,657.7 | 含世界重扫+重建 |")
    o.append("")
    o.append("> R512 完整阶段、验证（60,148 检查/阶段，0 mismatch）与 solid-rock 对照见 [`../../../starbeam/starbeam-standalone/results/r512-extreme.md`](../../../starbeam/starbeam-standalone/results/r512-extreme.md) 与 [`../../../starbeam/starbeam-standalone/README.md`](../../../starbeam/starbeam-standalone/README.md)。")
    o.append("")
    o.append("## 4. 合成 / 极端形状（5 个）")
    o.append("")
    o.extend(action_table(new, synthetic))
    o.append("")
    o.append("> 合成形状的其它动作（单管切/整面切/还原/门/压力/长跑）见 [`SCENARIOS.md`](SCENARIOS.md) §2.3、§5 与 [`ROUND2_BENCH.md`](ROUND2_BENCH.md) §5、§8。压力：`pipegrid` 整面切 ×100 p50 2.71 ms、`manifold_cut3` 单管切 ×40 p50 0.116 ms、200³ 关门 ×10 p50 1.35 ms、长跑 32³ 1,500 步 7.28 ms / 64³ 600 步 6.19 ms。")
    o.append("")
    o.append("## 5. 模组对照（最小上限 `max(默认, N+4096)`；17 形状 × 4 模组；**整房首扫 `main_total_ms`**，不是 Starbeam 引擎口径）")
    o.append("")
    o.append("| 形状 | 上限 GC5 / Northstar / AdAstra / beyond | GC5 ms | Northstar ms / 游戏刻 | AdAstra ms（无密封布尔） | beyond-oxygen ms |")
    o.append("|---|---|---:|---|---:|---:|")
    for r in bm:
        o.append("| `" + r["geometry"] + "` | " + f"{r['gc5_cap']} / {r['northstar_cap']} / {r['adastra_cap']} / {r['beyondoxygen_cap']}" + " | " +
                 f"{float(r['gc5_ms']):,.2f}" + " | " + f"{float(r['northstar_ms']):,.2f} / {r['northstar_ticks']}" + " | " +
                 f"{float(r['adastra_ms']):,.2f}" + " | " + f"{float(r['beyondoxygen_ms']):,.2f}" + " |")
    o.append("")
    o.append("> 模组是**整房首扫**（含自身队列/预分配），与上表“单次墙体构建/拆除”不是同一段程序，只作量级对照；模组 harness 可表达的编辑场景（顶面 `toggle_1`、`batch_wall` K=64/256、`same_class`、`idle_1s`、`rate_sweep`、`dumbbell_plug`）与全部 skips/缺口见 [`../kernel-mincap-all/REPORT.md`](../kernel-mincap-all/REPORT.md)；**室内单格、整墙、门洞在模组侧没有 harness 场景（未测）**。`dumbbell` 模组为单源扫描，基线只到源侧 892 格（不是完整 1,784）。")
    o.append("")
    o.append("## 6. 入口与脚注")
    o.append("")
    o.append("- 完整报告：[`ROUND2_BENCH.md`](ROUND2_BENCH.md)（§9.5 为最终 A+ 修复版全量；§9.3/§9.4 为初版 6B 对照）· 场景说明：[`SCENARIOS.md`](SCENARIOS.md) · 优势边界：[`DEGRADATION.md`](DEGRADATION.md) · 算法：[`../../../starbeam/docs/12-round2-algorithms.md`](../../../starbeam/docs/12-round2-algorithms.md) · 原始数据：[`bench-round2/`](bench-round2/)（`round2_new_*`、`round2_shapes_new_*`、`round2_new_6b9f58f5_*` 初版留档）、`round2_*`（旧 1.1-final 基线）。")
    o.append("- **脚注（残余与旧→新对照）**：旧 1.1-final 与最终引擎的逐项对照见 [`ROUND2_BENCH.md`](ROUND2_BENCH.md) §9.5、[`ROUND2_TABLES.md`](bench-round2/ROUND2_TABLES.md)；初版 Path B（`6B9F58F5`）的 A+ 回退（如 `shell200` 逐块拆墙 4,970 ms）已由 A+ 增量 block 修复版（`31E58568`）修掉大部分，**不在主表**（初版对照见 ROUND2_BENCH §9.3、[`DEGRADATION.md`](DEGRADATION.md) §二.9）。最终仍存的较慢项：`shell200` 逐块拆墙 527 ms（旧 111 ms，约 4.7×）、`shell128` 单格 A+1 0.43 ms（旧 0.038 ms，约 11×）、`shadow_repair/shell128` 1.37 ms（旧 0.29 ms，约 4.7×）、`shell_perblock_build/shell128` 2,324 ms（旧 1,478 ms，1.57×）；`shell200` 整行批砌 7,692 ms、随机批砌 18,707 ms、整面砌 p50 1,227 ms（本轮同机并发高，稳态可参考 ROUND2_BENCH §9.5 的说明）。")
    o.append("- standalone 17 形状 `build_batch`（最终版）：`shell200` 13,483 ms、`shell128` 3,550 ms、`shell64` 1,268 ms；`toggle_baseline` p50 1.02–2.44 ms；桥 baseline p50 1.44（小）/1.24 ms（大），coalesced 201/601 events→2 batches 2.77/1.37 ms。见 [`../../../starbeam/starbeam-standalone/README.md`](../../../starbeam/starbeam-standalone/README.md)。")
    o.append("- Paper 最终版高负载压测（[`stress-live/REPORT.md`](stress-live/REPORT.md)，20:08 定稿）：A 版长矩阵 28 个 case 完成（17/17 bench-all、step 17、kbatch、heavy、180 s flood、pauseflood、repair/clear；shell64 62×62 长墙 3,844 块完成，shell128 126×126 跑到 1,154/15,876 块主动停止记为未完成）；B 版 `F910CD9E…` 仅诊断差异，验证 auditdeep ack 4.5 ms、280 次 status 轮询 max 5.9 ms、0 watchdog。核心：`shell200` 基线 24.4 s、flood 3,617 ops / 1,851,904 edits / drain 18.4 s / oracle OK / 0 watchdog；`shell128` 基线 5.54 s、`shell64` 0.77 s；详见 [`SCENARIOS.md`](SCENARIOS.md) §6.1。")
    o.append("")

    out = os.path.join(V11, "ROUND2_PERF_SUMMARY.md")
    open(out, "w", encoding="utf-8", newline="\n").write("\n".join(o) + "\n")
    print("wrote", out, len(o), "lines")


if __name__ == "__main__":
    main()
