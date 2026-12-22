# Kernel benchmark — raised caps / minimal caps / cadence (round 2) — KEY FINDINGS

数据：`results/kernel-raised/{raw,summary,validation,matrix,skipped}.csv`、`summary.md`、`cadence.csv`、`cadence_ticks.csv`、`cadence_ticks.csv`、`cpu_model_inputs.csv`、`edit_cost_decomposition.csv`、`mincap/`。**原始 `results/kernel/` 未被修改。** 运行日期 2026-12-20 18:46–19:06，JVM 规则同原矩阵：每 engine 独立 JVM、`-Xmx4g -XX:+UseSerialGC`、每次 run 后计时区外 `System.gc()`（cadence 为单 JVM 共享，见 §4）。

> **重要噪声告警（先读）**：raised 矩阵运行期间同机有其他 agent 的实机/探针负载，整体比 17:24 的原矩阵与 18:38 的独立探针慢约 2–4×（例：Starbeam 原 baseline box10 0.45 ms → raised 里 6.71 ms；shell200 baseline 747 ms → 3135 ms；GC5 shell200 全扫 60.5 s 独立探针 → raised 71.4 s、19:05 的 minimal 运行 35.6 s）。**不要拿 raised 的绝对毫秒去和原 results/kernel 的绝对值横向比**；在同一轮 raised/mincap 运行内部比较更可靠，且 core 结论（AdAstra 8M 预分配扭曲、Northstar box16 修复、各 runner 何时完成）不受影响。单次调用成本用于 CPU/min 模型时请用 §2 的 **minimal** 表（并加噪声余量），不要用 uniform 8M 的小房间 AdAstra 数。

## 1. 三种 cap 语义（`Caps.java`，`--caps default|relaxed|minimal`）

| 模式 | GC5 | Northstar | AdAstra | beyond-oxygen | 说明 |
|---|---:|---:|---:|---:|---|
| `default`（玩法原值） | 1024/sealer | 4096 (RPM 256) | 6000 | 2048 | 原 `results/kernel` 的语义；超限即失败/截断 |
| `relaxed`（统一最大值） | 8,000,000 | 8,000,000（**仍 128 dequeued cells/tick、max 4096 checks/tick、checkDelay=20**） | 8,000,000 | 8,000,000 | 覆盖 shell200 N=7,762,392；但 AdAstra 用 cap 预分配 fastutil 表，小房间也被 8M 预分配拖慢 |
| `minimal`（刚好够） | `max(1024, N+4096)` | `max(4096, N+4096)` | `max(6000, N+4096)` | `max(2048, N+4096)` | **N = geometry.interiorCount**（含 plug；dumbbell 1793）。小房间不再被 8M 预分配扭曲；大几何仍接近 8M |

minimal cap 实际取值：box10 GC5/Northstar/beyond 5096、AdAstra 6000；net4 6904（四者）；box16 8192；shell64 242424；shell128 2004472；shell200 7766488。（按规则 box12 GC5=5824、box16 Northstar=8192；box12 不在本轮 6 几何 mincap 表内，未重跑；raised 统一 8M 表里 GC5 box10/16/18/32 已全部 sealed。）Starbeam/naive 无体积 cap，三种模式都不变。

## 2. minimal cap baseline（**推荐用于 CPU/min 的单次调用成本**）— `mincap/mincap_table.csv`

`main_total_ms`：小几何（box10/net4/box16）为 W=1,R=2 的 warm 中位数；大几何（shell64/128/200）为 W=0,R=1 的单次完整通过（full pass）。`main_ticks`：Northstar = begin→onSealComplete 的 tick 数；其余 1（一次同步调用）。`sealed/completed`：AdAstra 无密封布尔，`sealed=0` 恒成立，只读 `completed=1`。

| geometry | cap | GC5 ms (sealed) | Northstar ms / ticks (sealed) | beyond ms (sealed) | AdAstra ms (completed) |
|---|---:|---:|---:|---:|---:|
| box10 | 5096/6000 | 0.639 | 0.860 / 9 | 0.857 | 1.237 |
| net4 | 6904 | 2.057 | 1.292 / 23 | 1.215 | 1.210 |
| box16 | 8192 | 1.826 | 2.970 / 33 | 1.468 | 1.179 |
| shell64 | 242424 | 104.998 | 89.242 / 1863 | 87.904 | 96.161 |
| shell128 | 2004472 | 4015.702 | 741.557 / 15629 | 3293.519 | 2451.591 |
| shell200 | 7766488 | 35623.940 | 3458.911 / 60645 | 29371.352 | 20829.278 |

- **全部 completed=1；除 AdAstra 外全部 sealed=1**（minimal 下这 4 个 runner 在 6 个几何上终于都完成；box16 Northstar 从默认 4096 的 early-out 失败 → cap 8192 时 33 tick/2.97 ms 正常 sealed）。
- **AdAstra 的 uniform-8M 预分配扭曲（lead 的发现，本测复现）**：uniform 8M baseline `box5 114.0 / box10 101.2 / box16 114.4 / box18 106.4 / box32 129.1 / net4 125.8 / dumbbell 137.6 ms`，而 minimal `box10 1.24 / net4 1.21 / box16 1.18 ms`（小房间约 **80–110×** 差）；`shell64 372.4 → 96.2 ms`、`shell128 6038 → 2452 ms`、`shell200 45.93 s → 20.83 s`（大几何差距部分来自本轮负载/噪声，cap 只差 3%；小房间差距是 cap 预分配的结构性成本）。cadence 中 uniform 8M 下 AdAstra box10 12 次扫描 = **3468 ms/min**；用 minimal per-call 成本则约 `12 × 1.24 ≈ 15 ms/min`。
- 独立探针（18:38，较安静）与 minimal 对比：uniform-8M shell200 单次 GC5 60.5 s / AdAstra 38.5 s / beyond 64.5 s；minimal（19:05）35.6 / 20.8 / 29.4 s；同一代码只差 cap 3%，差异应主要是同机负载（约 1.7×）。**绝对单次成本请带 ±2× 不确定度**，或选机器空闲时复跑 `mincap`。

## 3. raised（uniform 8M）矩阵：实际执行 / 跳过 / 完成情况

执行：**274 次正式 run**（starbeam 61、naive 61、gc5/northstar/adastra/beyond 各 38）、218 个 (engine,geometry,scenario,param) 组合、153,118 行 raw、`skipped.csv` 91 行（含少量 W/R 说明行）。校验：starbeam 73 行，0 失败（verify 59/59 完整行、独立 oracle 73/73）。

| 场景 | starbeam | naive | gc5 | northstar | adastra | beyondoxygen |
|---|---|---|---|---|---|---|
| baseline（10 几何） | ✅ 全 | ✅ 全 | ✅ 全（含 shell200） | ✅ 全（含 shell200，60,645 tick） | ⚠️ sealed 恒 0；completed 全 | ✅ 全 |
| idle_1s（10 几何） | ✅ 全 | ✅ 全 | ✅ 9（shell200 跳过） | ✅ 9（shell200 跳过） | ✅ 9（shell200 跳过） | ✅ 9（shell200 跳过） |
| batch_same_class K=64 | ✅ 全 | ✅ 全 | ✅ 9 | ✅ 9 | ✅ 9 | ✅ 9 |
| dumbbell_plug | ✅ | ✅ | ✅ | ✅ | ✅ | ✅ |
| toggle_1 | ✅ 10（sealed_end=1） | ✅ 10 | ⛔ 跳过 | ⛔ 跳过 | ⛔ 跳过 | ⛔ 跳过 |
| batch_wall K=256 | ✅ 10（sealed_end=1） | ✅ 10 | ⛔ 跳过 | ⛔ 跳过 | ⛔ 跳过 | ⛔ 跳过 |

- **为什么跳过（关键发现）**：模组把房间外当无限空气。默认 cap 下开一个顶面洞只会淹到 1024/4096/6000/2048 就失败；**relaxed 后任何泄漏都会淹到 8,000,000 格**。实测单次泄漏规模成本 ≈ 单次完整通过：GC5 35.6–71.4 s、AdAstra 20.8–45.9 s、beyond 29.4–72.5 s；Northstar 一轮泄漏 ~60k tick（~3.6 s+harness，且 settle 需要两轮、每 run 约 12 万行 raw）。因此 `toggle_1`/`batch_wall`（顶面 skin 洞）对 4 个模组在 20–30 min 预算内不可行，已跳过并在 `skipped.csv` 逐条写明；**Starbeam 与 naive（naive 有界 domain）照常跑完**。这本身是 raised cap 的重要代价：**提高 cap 修好了“大密封房间全量扫描”，却让“破洞/泄漏”从毫秒级变成数十秒级**。CPU/min 若一分钟内有蒙皮洞，需要按“每次泄漏扫描 ≈ 一次完整 8M 级通过”计，而不是按房间体积。
- baseline uniform 8M（全部完成；括号 main_ms）：shell200 — Starbeam 3135.6、GC5 71376.1、Northstar 7673.5、AdAstra 45933.9（completed）、beyond 72522.3、naive 418.0；box10 — 6.71 / 0.53 / 4.16 / 101.20 / 2.70 / 0.08；box16 — 4.42 / 1.69 / 5.11 / 114.41 / 1.78 / 0.35；net4 — 1.96 / 0.67 / 1.14 / 125.76 / 0.88 / 0.07；shell64 — 98.21 / 256.29 / 135.90 / 372.35 / 249.53 / 3.22；shell128 — 670.3 / 9865.8 / 1545.3 / 6038.1 / 8682.4 / 42.2。⚠️ 绝对值受共租拖慢（见顶部告警）；只用于“全部完成 + 量级”。
- 全部 274 run 的 `completed_end=1`；除 AdAstra（sealed 恒 0）外全部 `sealed_end=1`。Skipped 明细：`skipped.csv`（91 行，其中 76 条为模组 toggle/batch 跳过，其余为 shell200 non-baseline / baseline-only W=0 说明）。

## 4. Cadence 实测（1200 tick / 60 编辑 tick / 60 edits；relaxed 8M；`cadence.csv` + `cadence_ticks.csv`）

- 编辑来自 `workloads/normal-minute-ticks.txt`（真实玻璃房轨迹：1200 tick 中 60 个 1-edit tick，首 edit 387、末 1182）；每 edit 把**源点旁的 interior 格** `(source.x+1, source.y, source.z)` 在 PASSABLE↔BARRIER 间翻转（第 1 次放 barrier、第 2 次恢复，…，60 次后恢复）。**为什么不是 top-skin**：top-skin 洞在 relaxed cap 下会让 GC5/AdAstra/beyond 每次都冲到 8M（38–65 s）→ 60 tick 窗口里数十次泄漏扫描，>30 min 不可行（见 §3）；interior 单格 toggle 同样触发全部 runner 的完整工作（Starbeam applyChanges；GC5/AdAstra/naive 全扫；Northstar 新轮；beyond 下一 tick bake），但无外部泄漏（全程 sealed=1，除 AdAstra sealed 恒 0/completed=1）。**cadence 测的是触发/时序与 1200 tick 内的实测成本，不是分类翻转的 per-edit 成本**；后者用 §5 的原 toggle_1 分解。
- cadence 在**单 JVM** 内按 engine 顺序、几何从小到大跑（前面的 engine/几何已暖 JIT）；与 baseline（独立 JVM）的单次成本可能有差异（例：GC5 shell64 cadence 316 ms/scan vs minimal baseline 105 ms；beyond shell64 cadence 86 ms vs baseline 88 ms；AdAstra 因 8M 预分配+共享 JVM，box10 单次 289 ms vs minimal 1.24 ms）。**CPU/min 建模优先用 minimal baseline 单次成本 × cadence 实测调用次数**，cadence 的 total 作为经验上界/对照。

| geometry | engine | calls/min (实测) | work ticks | total ms/min (cadence) | per-round ms | max tick ms | 工作 tick 概要 | sealed/completed 结束 |
|---|---|---:|---:|---:|---:|---:|---|---|
| box10 | starbeam | 60 applyChanges | 60 | 28.07 | 0.468 | 17.45* | 仅编辑 tick | 1/1 |
| box10 | gc5 | 60 scans | 60 | 49.58 | 0.826 | 4.70 | 每 20 tick（0..1180） | 1/1 |
| box10 | northstar | 43 rounds | 387 | 65.92 | 1.533 | 3.85 | 渐进轮；round_ticks 9 | 1/1 |
| box10 | adastra | 12 FloodFills | 12 | 3467.90 | 288.99 | 306.08 | 每 100 tick（0..1100） | 0/1 |
| box10 | beyondoxygen | 60 bakes | 60 | 96.85 | 1.614 | 3.32 | 编辑 tick+1（下一 tick bake） | 1/1 |
| box10 | naive | 60 rescans | 60 | 4.47 | 0.074 | 0.127 | 仅编辑 tick | 1/1 |
| net4 | starbeam | 60 | 60 | 8.33 | 0.139 | 0.430 | 仅编辑 tick | 1/1 |
| net4 | gc5 | 60 | 60 | 135.78 | 2.263 | 6.22 | 每 20 tick | 1/1 |
| net4 | northstar | 29 | 667 | 77.56 | 2.675 | 2.17 | 渐进轮；round_ticks 23 | 1/1 |
| net4 | adastra | 12 | 12 | 2169.47 | 180.79 | 332.85 | 每 100 tick | 0/1 |
| net4 | beyondoxygen | 60 | 60 | 39.67 | 0.661 | 0.924 | 编辑 tick+1 | 1/1 |
| net4 | naive | 60 | 60 | 4.60 | 0.077 | 0.134 | 仅编辑 tick | 1/1 |
| box16 | starbeam | 60 | 60 | 5.81 | 0.097 | 0.423 | 仅编辑 tick | 1/1 |
| box16 | gc5 | 60 | 60 | 122.20 | 2.037 | 11.44 | 每 20 tick | 1/1 |
| box16 | northstar | 23 | 763 | 55.80 | 2.426 | 1.46 | 渐进轮；round_ticks 33 | 1/1 |
| box16 | adastra | 12 | 12 | 2092.15 | 174.35 | 285.57 | 每 100 tick | 0/1 |
| box16 | beyondoxygen | 60 | 60 | 57.05 | 0.951 | 10.03 | 编辑 tick+1 | 1/1 |
| box16 | naive | 60 | 60 | 1.02 | 0.017 | 0.119 | 仅编辑 tick | 1/1 |
| shell64 | starbeam | 60 | 60 | 12.15 | 0.203 | 1.363 | 仅编辑 tick | 1/1 |
| shell64 | gc5 | 60 | 60 | **18,985.47** | 316.42 | 412.52 | 每 20 tick | 1/1 |
| shell64 | northstar | **0（未完成一轮）** | 1200 | 56.64 | — | 1.522 | 渐进单轮进行中（in_progress=1） | 空/0；covered=158,910 |
| shell64 | adastra | 12 | 12 | 4948.14 | 412.34 | 490.17 | 每 100 tick | 0/1 |
| shell64 | beyondoxygen | 60 | 60 | 5187.99 | 86.47 | 268.53 | 编辑 tick+1 | 1/1 |
| shell64 | naive | 60 | 60 | 52.52 | 0.875 | 2.014 | 仅编辑 tick | 1/1 |

`*` Starbeam box10 的 max=17.45 ms 是第一条编辑的 JIT 首跑离群值（总 28.07 里占 17.45）；升温后的 per-edit 成本见 §5。
- **实测验证了预期的调用次数**：Starbeam 60 applyChanges、GC5 60 scans（每 20 tick）、AdAstra 12 FloodFills（每 100 tick）、beyond 60 bakes（编辑 tick+1，延迟下一 tick）、naive 60 rescans（仅编辑 tick）。**Northstar 不是固定次数**：60 s 内 box10 完成 43 轮（每轮 9 tick + 20 tick cooldown，周期 29 tick → 1200/29≈41.4；实测 43），net4 29 轮（23+20=43 tick 周期），box16 23 轮（33+20=53 tick 周期），**shell64 在 1200 tick 内未完成一轮**（round_ticks≈1863 + 20 cooldown → 预计 0.64 轮/min；实测 covered=158,910 / 238,328 格、queue=5438、56.64 ms compute、in_progress=1）。
- shell64 上有 compute 的 tick：Northstar 1200/1200；其余：GC5/Starbeam/beyond/naive 60，AdAstra 12。cadence 的 GC5/beyond shell64 总耗时高的原因是每 20 tick / 每编辑 tick 都做 238k–242k 格**完整室内全扫**（cap relaxed 后不再提前停）；AdAstra shell64 为 12 次完整 238k 扫。

## 5. Starbeam / naive per-edit add vs remove（原 `results/kernel/raw.csv` 的 toggle_1 分解；`edit_cost_decomposition.csv`）

原 toggle_1：偶数 tick = 拆 topCenter（remove/open），奇数 tick = 补回（restore/add）；中位 ms 跨所有 run/tick（小几何 150 个 remove/150 restore，大几何 20/20）。naive 的 remove/open 扫描是“泄漏到 PAD 环”的有界扫描，restore 是正常全扫；其差异很小（有界 domain）。

| geometry | Starbeam remove | Starbeam restore | naive remove | naive restore |
|---|---:|---:|---:|---:|
| box10 | 0.0056 | 0.0151 | 0.0034 | 0.0034 |
| box16 | 0.0063 | 0.0194 | 0.0120 | 0.0120 |
| net4 | 0.0187 | 0.0711 | 0.0102 | 0.0103 |
| dumbbell | 0.0126 | 0.0413 | 0.0073 | 0.0072 |
| shell64 | **6.226** | 0.122 | 0.758 | 0.753 |
| shell128 | **38.27** | 0.136 | 15.80 | 15.65 |
| shell200 | **135.60** | 0.206 | 163.33 | 164.77 |

- Starbeam 大群 remove 是 O(|G|) 的整群重建，restore 接近局部合并；把 1 分钟编辑成本写成 `n_remove × remove_ms + n_restore × restore_ms`。小房间两者都是几十 µs。
- naive 的 remove/restore 成本基本相同（≈ 一次整间/带 PAD 全扫）；shell200 上 ~164 ms/次。
- 其余几何（box5/8/12/18/32/halls/sphere9/utube）见 CSV。

## 6. CPU/min 模型：可直接相乘的表 + 公式

**输入表**：`cpu_model_inputs.csv`（每 geometry×engine 一行：baseline_main_ms / baseline_main_ticks / cadence rounds per min / cadence total / per-round / max tick / Northstar implied rounds/min / linear_model_ms_per_min / note）。其中 `linear_model_ms_per_min` 已按以下规则算好：
- GC5 / beyondoxygen / naive：`cadence rounds/min × baseline_main_ms`（用 cadence 实测次数；单次成本**请用 minimal 表**，`cpu_model_inputs.csv` 里另给出 uniform-8M 的 baseline；推荐按 minimal 重算，见下）。
- AdAstra：`12 × minimal baseline`（**不要**用 uniform-8M 的 101–138 ms 小房间数）。
- Northstar：`rounds/min × baseline round 成本`；cadence 未完成时用 `1200/(baseline main_ticks + 20) × baseline main_ms` 作为 implied rounds/min 与每分钟成本。
- Starbeam：`30 × remove_median + 30 × restore_median`（60 编辑/分钟、拆补交替；若真实一分钟拆/补比例不同，用该比例加权）。

**推荐 CPU/min 输入（minimal 单次成本 × cadence 实测频率）**：
| geometry | Starbeam /min | GC5 /min | Northstar /min | AdAstra /min | beyond /min | naive /min |
|---|---:|---:|---:|---:|---:|---:|
| box10 | 30×0.0056 + 30×0.0151 ≈ **0.62 ms**（实测 cadence 28.1 ms 含首跑 JIT） | 60×0.639 ≈ **38.3 ms**（cadence 49.6） | 43×0.860 ≈ **37.0 ms**（cadence 65.9） | 12×1.237 ≈ **14.8 ms** | 60×0.857 ≈ **51.4 ms**（cadence 96.9） | 60×0.080 ≈ **4.8 ms**（cadence 4.47） |
| net4 | 30×0.0187+30×0.0711 ≈ **2.69 ms** | 60×2.057 ≈ **123.4 ms** | 29×1.292 ≈ **37.5 ms** | 12×1.210 ≈ **14.5 ms** | 60×1.215 ≈ **72.9 ms** | 60×0.067 ≈ **4.0 ms** |
| box16 | 30×0.0063+30×0.0194 ≈ **0.77 ms** | 60×1.826 ≈ **109.6 ms** | 23×2.970 ≈ **68.3 ms** | 12×1.179 ≈ **14.1 ms** | 60×1.468 ≈ **88.1 ms** | 60×0.351 ≈ **21.0 ms** |
| shell64 | 30×6.226+30×0.122 ≈ **190 ms** | 60×104.998 ≈ **6,300 ms** | 0.637×89.24 ≈ **56.8 ms** | 12×96.16 ≈ **1,154 ms** | 60×87.90 ≈ **5,274 ms** | 60×3.218 ≈ **193 ms** |
| shell128 | 30×38.27+30×0.136 ≈ **1,152 ms** | 60×4016 ≈ **241 s** | 0.0767×742 ≈ **57 ms**（范围 57–119） | 12×2452 ≈ **29.4 s** | 60×3294 ≈ **198 s** | 60×42.18 ≈ **2,531 ms** |
| shell200 | 30×135.6+30×0.206 ≈ **4,075 ms** | 60×35.6 s ≈ **2,138 s** | 0.0198×3459 ≈ **68 ms**（范围 68–152） | 12×20.83 s ≈ **250 s** | 60×29.37 s ≈ **1,762 s** | 60×0.418 ≈ **25.1 s** |

`linear_model_ms_per_min` 列（CSV）目前用 uniform-8M baseline 值计算，因此 AdAstra 小房间那几行偏大；**请按上表用 minimal 数替换**（本表即替换后的结果；Cadence 实测 total 列作经验对照/上界）。另外：这些是**算法核**成本，不含世界读/对象/调度/网络/存档；真实模组还会多出 GC5 的 setBreathable/脏位图、AdAstra 的逐格 setOxygen/温度、Northstar 的多 sealer/氧气消费/温度双扫、beyond 的边界/同步；整格近似对逐面模组偏有利。**若一分钟内有蒙皮洞/泄漏**：GC5/AdAstra/beyond 的单次泄漏扫描 ≈ 一次 8M 级完整通过（minimal 实测 35.6/20.8/29.4 s；uniform 实测 60.5/38.5/64.5 s；带共租 ±2×）；Northstar 一轮泄漏 ~60k tick（3.6 s+），因此 real 有洞分钟的成本会高几个数量级，不能用上表 in-room 数字。  

> 更正/口径：本表 naive 列用 baseline（冷/JIT）单次成本，偏大；稳态 warm per-scan 见 §5（box10 0.0034 ms→0.20 ms/min；shell64 0.753 ms→45.2 ms/min）。Northstar shell128/200 两行最初按错误轮次/分换算，已改为 0.0767 / 0.0198 轮/分（57 ms / 68 ms 起，范围见 `results/cpu-minute-model.md` §5.2）。  

## 7. 结论（给最终报告的一句话清单）
1. **cap 语义三选一**：默认 cap = 玩法/超限失败；uniform 8M = 统一最大、但 AdAstra 预分配把 box10 baseline 从 ~1 ms 扭曲到 ~100 ms；**minimal = N+4096 刚好够**，小房间不再扭曲、大几何接近 8M，是 CPU/min 单次成本的首选口径。
2. **minimal/raised 下 4 个模组在 6 个几何（box10..shell200）baseline 全部完成**（box16 Northstar 由 early-out 失败 → 8192 cap 下 33 tick/2.97 ms 正常 sealed）；GC5、beyond、Northstar 在 shell200 也 sealed；AdAstra 只 completed。
3. **提高 cap 的代价是泄漏扫描从 cap 旧值（1k–6k）变成 8M 级**：单次 20–72 s（按负载）；因此 raised 矩阵里模组的 toggle_1/batch_wall 被跳过（`skipped.csv`），这本身就是重要结论（大密封房终于能扫完，但破洞变得极贵）。
4. **cadence 实测验证触发次数**：Starbeam 60 次 applyChanges；GC5 60 次扫描（每 20 tick）；AdAstra 12 次（每 100 tick）；beyond 60 次 bake（编辑 tick+1）；naive 60 次重扫；Northstar 按轮（box10 43、net4 29、box16 23；shell64 1200 tick 未完成一轮，covered 158,910/238,328，预计 ~0.64 轮/min）。
5. **正常 1 分钟（in-room）的算法核成本量级**：按 minimal 成本 × cadence 频率，小房间（box10/net4/box16）里 Starbeam 0.6–2.7 ms/min、naive 4–21 ms/min、AdAstra 14–15 ms/min、GC5 38–123 ms/min、Northstar 37–68 ms/min、beyond 51–88 ms/min；shell64 上 Starbeam ~190 ms/min、Northstar ~57 ms/min、naive ~193 ms/min、AdAstra ~1.15 s/min、beyond ~5.3 s/min、GC5 ~6.3 s/min；shell128/200 按表数量级上升（GC5/AdAstra/beyond 达 10²–10³ s/min）。**没有单一赢家**：小房间 Starbeam（常驻索引）最便宜，beyond/GC5/AdAstra 各自有明显常数成本；大房间 GC5/AdAstra/beyond 的整间全扫代价极高。
6. **不可靠处**：raised 矩阵共租导致绝对毫秒偏慢 2–4×（见顶部）；minimal 大几何为 W=0/R=1 单次冷跑、小几何 warm；cadence 单 JVM 共享、无独立 warmup；Northstar cadence 用累计 rounds；`cpu_model_inputs.csv` 的 linear 列用 uniform baseline（AdAstra 小房间需按 §6 表替换）；无真实服务器/世界开销。原始 `results/kernel/` 保持未改。
