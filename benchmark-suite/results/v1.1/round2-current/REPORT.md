# 当前引擎全量 Round-2 重测、旧微调版对比与图形内存开销（2026-12-25）

## 0. 本轮做了什么

按 `ROUND2_TABLES.md`（删树后 Round-2 大表）的**表格格式与全部测试项**，用当前
`starbeam-engine-1.1.jar`（SHA256 `da1e943f93eca2cd1d99a54573f6d0b1754d0bc6f4b9c0c6d49c4cf452b5de83`）
重新跑了整套大表：

- **主表 477 个 series / 20,588 条 perf 行**：`official`（17 官方形状）、`synthetic`（5 合成形状）、
  `archive`、`incremental`、`stress`；`-Xmx3G -XX:+UseSerialGC`，耗时 **707.7 s**，`--steps none`，失败 0。
- **新形状表 378 个 series / 2,709 条 perf 行**：球、圆环、方环、葡萄（`shapes` section），耗时 **82.9 s**，失败 0。
- **逐形状内存探针**：17 官方 + 5 合成 + 31 新形状，共 53 个图形；每个图形从空白重建 map + 引擎 +
  `rebuildIndexFromMap`，GC 后测量堆增量与 bytes/A。

对比项说明：

- **不使用 `ROUND2_TABLES.md` 里 8234971C 旧基线的原始数据**；旧表只提供格式与测试项。
- 主表对比列 = **上一轮同口径微调优化快照** `round2_new_percentiles.csv`（engine `opt-aplusfix-31e58568`，
  477 series）；新形状对比列 = `bench-round2/round2_shapes_new_percentiles.csv`（同 31E58568，378 series）。
  这是删树之后最后一套**同 harness 全量微调数据**。最新 `isopen-opt` 的 14 个用例口径不同（不同命令、不同
  sample 数），没有混入逐行对比。
- 旧冻结 `8234971C` 仅用于同机校准（`shape_memory_oldfinal.csv` / 子集探针），不作主对比列。

## 1. 结论摘要

- **正确性**：主表 check **3753**、`verify()` **833/833 true**、引擎 `oraclePartition` **138/138**、独立 oracle
  **3746/3746**、`sizeMatch` **3753/3753**、失败 **0**。新形状表 check **1371**、verify **464/464**、
  oracle **16/16**、sizeMatch **1371/1371**、失败 **0**。
- **主表对比 31E58568**：477 个 series 中 p50 更快 **73**、更慢 **401**、tie **3**；所有 series 的
  `total_ms` 加总由 **125,465.1 ms** 变为 **174,613.2 ms**（**+39.2%**）。
- **新形状对比 31E58568**：378 个 series 中 p50 更快 **249**、更慢 **120**、tie **9**；新形状总耗时
  为上一轮的 **28.1%**（total 约 -71.9%），整体大幅更快。
- **内存**：大形状实测增量约 **18–26 B/A**；shell200（7.76M A）增量 **137.1 MiB**、shell128 **40.5 MiB**、
  shell64 **6.0 MiB**、box32 **1.36 MiB**；与 8234971C 同机校准相比，shell200 137.1 vs 147.5 MiB、
  shell128 40.5 vs 45.9 MiB（内存略低）。
- 本轮主表显示当前引擎在 **applyChanges 密集**的 official/synthetic 项上相对上一轮微调快照有广泛回退
  （见 §3）；同时在 `shell200` 的大批量/门操作、`stress` 的一部分项上明显更快。下一轮性能工作应优先处理
  这些回退项；本报告给出全部逐项数据与定位线索。

## 2. 交付文件

| 文件 | 内容 |
|---|---|
| [ROUND2_CURRENT_TABLES.md](ROUND2_CURRENT_TABLES.md) | 当前引擎 477 series 大表，沿用 `ROUND2_TABLES.md` 格式（59 KB） |
| [ROUND2_CURRENT_SHAPES_TABLES.md](ROUND2_CURRENT_SHAPES_TABLES.md) | 当前引擎 378 series 新形状大表，沿用 `ROUND2_SHAPES.md` 格式 |
| [ROUND2_CURRENT_VS_PREV.md](ROUND2_CURRENT_VS_PREV.md) | **总对比表**：477 series 逐项 current vs 31E58568，含 p50/p70/p80/p95/p99/mean/total 与每行内存列 |
| [compare_all_series.csv](compare_all_series.csv) | 上述 477 series 的可计算版本（CSV） |
| [ROUND2_CURRENT_SHAPES_VS_PREV.md](ROUND2_CURRENT_SHAPES_VS_PREV.md) | 378 series 新形状逐项对比（当前 vs 31E58568，含内存列） |
| [compare_shapes.csv](compare_shapes.csv) | 新形状对比 CSV |
| [SHAPE_MEMORY.md](SHAPE_MEMORY.md) / [shape_memory_current.csv](shape_memory_current.csv) | 53 个图形的内存开销明细（方法、A、组、MiB、bytes/A、GC 前瞬时堆、build ms） |
| `round2_current_perf.csv` / `round2_current_percentiles.csv` | 主表原始 perf / 汇总分位数据 |
| `round2_current_shapes_perf.csv` / `round2_current_shapes_percentiles.csv` | 新形状原始数据 |
| `round2-current.log` / `round2-current-shapes.log` | 完整控制台日志 |
| `shape_memory_oldfinal.csv` | 8234971C 同机内存/建图校准（仅校准，不作主对比） |
| [command.txt](command.txt) / [run-current-round2.ps1](run-current-round2.ps1) | 精确复跑命令与 PowerShell 脚本 |

## 3. 主表对比（当前 vs 31E58568）

### 3.1 按 section 汇总（按 p50，±1% 内为 tie）

| section | series | p50 更快 | p50 更慢 | tie | 上一轮 total ms | 当前 total ms | total 变化 |
|---|---:|---:|---:|---:|---:|---:|---:|
| official | 339 | 43 | 295 | 1 | 105,004.4 | 126,855.5 | +20.8% |
| synthetic | 75 | 12 | 62 | 1 | 1,883.6 | 3,333.8 | +77.0% |
| archive | 18 | 0 | 18 | 0 | 51.8 | 179.8 | +247.2% |
| incremental | 18 | 4 | 14 | 0 | 13,940.9 | 36,962.6 | +165.1% |
| stress | 27 | 14 | 12 | 1 | 4,584.5 | 7,281.5 | +58.8% |

### 3.2 仍然明显更快的项目（p50 更快；mean/total 见总表）

| series | 上一轮 mean | 当前 mean | mean 变化 | 上一轮 p50 | 当前 p50 |
|---|---:|---:|---:|---:|---:|
| wall_rows_build/shell200 | 19.423 ms | 10.366 ms | **-46.6%** | 11.080 ms | 9.413 ms |
| door_close/shell200 | 2.654 ms | 2.117 ms | -20.2% | 2.847 ms | 2.095 ms |
| door_open/shell200 | 0.219 ms | 0.141 ms | -35.4% | 0.108 ms | 0.112 ms |
| wall_perblock_destroy/shell200 | 0.0134 ms | 0.0072 ms | -46.3% | 0.0079 ms | 0.0071 ms |
| wall_perblock_build/dumbbell | 0.011 ms | 0.009 ms | -19.1% | 0.008 ms | 0.004 ms |
| interior_put/dumbbell | 0.0287 ms | 0.0133 ms | -53.7% | 0.0209 ms | 0.0101 ms |
| shadow_break/box12 | 0.336 ms | 0.162 ms | -52.0% | 0.390 ms | 0.140 ms |

`wall_rows_build/shell200` 的 p99 也从 **300.35 ms** 降到 **13.83 ms**，长尾显著下降。

### 3.3 主要回退项（p50 / mean）

| series | 上一轮 | 当前 | 变化 | 备注 |
|---|---:|---:|---:|---|
| baseline_build/shell200 | 662.4 ms p50 | 1,885.1 ms p50 | +185% | 同机独立内存探针为 623 ms（见 §4） |
| baseline_build/shell64 | 14.05 ms p50 | 56.46 ms p50 | +302% | 同机独立内存探针 26 ms |
| shell_perblock_destroy/shell64 | mean 0.0324 ms | 0.1383 ms | +327% | p50 0.0016 → 0.0071 ms |
| interior_put/shell200 | mean 0.0486 ms | 0.1097 ms | +126% | p50 0.0426 → 0.0993 ms |
| interior_remove/shell200 | mean 0.0140 ms | 0.0524 ms | +274% | p50 0.0106 → 0.0558 ms |
| shadow_break/shell200 | mean 1.849 ms | 3.953 ms | +114% | p50 1.609 → 4.408 ms |
| shadow_repair/shell200 | mean 0.200 ms | 0.506 ms | +154% | p50 0.198 → 0.499 ms |
| archive_roomA baseline | mean 0.539 ms | 6.107 ms | +1033% | p50 0.447 → 5.985 ms |
| incr_perblock_destroy/shell64 | mean 0.177 ms | 0.405 ms | +129% | p50 反而 -51%，均值受长尾影响 |

完整 477 行见 [ROUND2_CURRENT_VS_PREV.md](ROUND2_CURRENT_VS_PREV.md)（含 p70/p80/p95/p99、mean、total、
max 与每行内存列）。一些单项的 p50 是 0.002–0.02 ms 量级，受 JIT/GC 与跨日运行影响较大；表中同时给出
mean/total 供判断。

### 3.4 归因线索（不是把回退归给机器）

- 同机、同 JVM、同 `Round2Bench` 的 `box5 + shell64 official` 子集校准（`sub_*_pct.csv`，`--no-warmup`）：
  当前引擎 **25.2 s**，ce475d9（0571bc9 之前的引擎快照）**15.4 s**，冻结 8234971C **12.6 s**。当前引擎在这个
  apply-heavy 子集上的回退是可复现的，不是单纯跨日 CPU 差异。
- 另一方面，当前 `--memory` 独立探针中 `shell200` 的 baseline build 为 **623 ms**（8234971C 为 1341 ms），
  说明全量运行中 `baseline_build/shell200` 的 1885 ms 被长 GC/JIT 状态显著放大；当前引擎的 apply 路径
  （如 c-summary / block 记账相关改动）更可能是官方/synthetic 项普遍变慢的主因。
- 下一步应优先做：对 current vs 31E58568 做同一 JVM 的 A/B 轮换、按 `op` 类型拆分 apply vs isOpen 时间；
  这些回退项的完整列表已经在 `compare_all_series.csv` 中按 p50/mean 排序。

## 4. 图形内存开销

完整 53 行见 [SHAPE_MEMORY.md](SHAPE_MEMORY.md)。方法：每形状新建 `BinaryStarMap` + `SealEngine`，
`rebuildIndexFromMap()` 后多次 `System.gc()`，读取 `Runtime.totalMemory - freeMemory`；`heap_delta` = 建图后
GC 堆 − 建图前 GC 堆；`bytes/A = heap_delta / A`。固定环境底噪约 **215 MiB**（JVM、类加载、基准形状定义数组），
所以 1,000–10,000 A 的小形状 delta 只有 0.2–1.4 MiB，bytes/A 仅存档，不作线性解释。

### 4.1 官方 17 形状

| shape | A | groups | heap_delta MiB | bytes/A | heap after build（GC 前）MiB |
|---|---:|---:|---:|---:|---:|
| box5 | 125 | 1 | <0.1 | — | 220.8 |
| box8 | 512 | 1 | 0.19 | 398* | 224.0 |
| box10 | 1,000 | 1 | 0.20 | 208* | 221.1 |
| box16 | 4,096 | 1 | 0.47 | 120* | 221.1 |
| box18 | 5,832 | 1 | 0.48 | 87* | 221.1 |
| box32 | 32,768 | 1 | 1.36 | 43.5 | 221.2 |
| shell64 | 238,328 | 1 | 5.96 | 26.2 | 233.2 |
| shell128 | 2,000,376 | 1 | **40.53** | **21.2** | 363.4 |
| shell200 | 7,762,392 | 1 | **137.07** | **18.5** | 563.0 |
| hall_x / hall_y / hall_z | 3,087 each | 1 | 0.36 each | 120.7* | 221.1 |
| sphere9 | 3,071 | 1 | 0.43 | 145.5* | 221.1 |
| utube | 675 | 1 | 0.30 | 468.8* | 221.1 |
| net4 | 2,808 | 1 | 0.49 | 184.6* | 221.1 |
| dumbbell | 1,784 | 2 | 0.27 | 161.5* | 221.1 |

`*` 小形状的 bytes/A 受固定 ~215 MiB 底噪与 GC 取整影响，仅用于记录；大形状按实测 bytes/A 看。

### 4.2 合成形状与部分新形状

| shape | A | groups | heap_delta MiB | bytes/A |
|---|---:|---:|---:|---:|
| pipegrid / pipegrid_z16 | 80,352 | 1 | 3.06 | 40.0 |
| manifold / manifold_cut3 | 85,968 | 1 | 3.10 | 37.8 |
| thinwall | 13,824 | 1 | 1.26 | 95.7* |
| sphere64 | 124,800 | 1 | 3.3 | 28.0 |
| sphere128 | 1,048,368 | 1 | 22.5 | 22.5 |
| sphere200 | 4,065,048 | 1 | 78.1 | 20.1 |
| torus_128_r16 | 238,088 | 1 | 7.3 | 32.0 |
| torus_200_r32 | 1,355,280 | 1 | 30.5 | 23.6 |
| sqring_200_r32 | 1,691,944 | 1 | 37.5 | 23.2 |
| grape_medium | 314,239 | 1 | 11.8 | 39.3 |
| grape_large | 440,178 | 6 | 18.1 | 43.2 |

与 8234971C 同机校准（`shape_memory_oldfinal.csv`）：box32 1.38 → 1.36 MiB、shell64 5.87 → 5.96 MiB、
shell128 45.85 → 40.53 MiB、shell200 147.53 → 137.07 MiB；当前引擎大形状内存略低，独立探针的
shell200 baseline build 也由 1341 ms 降到 623 ms（与 §3.4 的全量运行 GC 状态不同）。

## 5. 复跑

- 全量命令与参数：[command.txt](command.txt)、[run-current-round2.ps1](run-current-round2.ps1)。
- 原始输出：[round2_current_perf.csv](round2_current_perf.csv)、
  [round2_current_percentiles.csv](round2_current_percentiles.csv)、
  [round2_current_shapes_perf.csv](round2_current_shapes_perf.csv)、
  [round2_current_shapes_percentiles.csv](round2_current_shapes_percentiles.csv)。
- 全 reactor 回归：当前引擎代码（b932dfc）此前 `mvn -o -q test` **369 tests / 0 failures / 0 errors**；
  本轮只改了基准 harness 与结果数据，未改引擎源码。
