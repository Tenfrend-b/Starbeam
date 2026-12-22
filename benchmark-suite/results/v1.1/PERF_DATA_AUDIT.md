**简体中文** | [English](PERF_DATA_AUDIT.en.md)

# Starbeam 1.1 性能数据可靠性审计

> 审计日期：2026-12-22。范围：`README.md`、`README.en.md` 及 `benchmark-suite/results/v1.1/` 的最终引擎（`SealEngine.java` SHA256 `31E58568…D206`）性能数字、标签与来源。
> 方法：把报告/README 中的数值与最终/旧/初版 CSV 及日志逐项对照；对页拓扑、检查计数、测试数、构建产物与哈希独立重算。没有修改原始测量数据，只修正错误的标签、口径与过时的元数据。

## 1. 结论

- **没有发现编造的计时数据。** README 的五张性能表共 29 行时序数值，按表内精度四舍五入后全部能在 `round2_new_percentiles.csv`、`shell200_lifecycle.csv`、standalone CSV 中复现。`ROUND2_PERF_SUMMARY.md` 的 53 行表格（909 个数值单元）与 `SCENARIOS.md` §3–§5、§3.8 的 2,054 个数值/29 行也通过机器核对，0 个数值不匹配。
- **发现并修正的主要问题不是数值本身，而是标签、统计口径与版本归属**：把分裂态的 2,366 个 bulk 分量当成基线块数；把 `door_close/manifold_cut3` 的 0.184 ms 写成“单管截面切断”；把逐块拆墙的 A+ 合并长尾写成“大群分裂”；把旧 1024³ 摆放的 1.76 ms / 0.591 ms / 438.9 ms 与官方 208³ 摆放的最终数字混排；把 `round2_new_6b9f58f5` 的初版结果标成“新引擎全量”。
- **数值口径已明确到“系列 + n + 统计量”**：门关官方 p50 2.85 ms（n=9）与重复压力 p50 1.35 ms（n=10）、旧摆放 `TwoLevelBench` 1.76 ms 是四组不同实验，不能互换。
- 当前反应堆自动测试 **213 个全部通过**（本次审计实际运行 `mvn -o -q test`：core 9 + reference 12 + engine 107 + bridge 20 + standalone 20 + paper 12 + platform 33，0 failure/error）。

## 2. 复核通过的核心数字

最终引擎 = A+ 修复版 `31E58568…D206`；最终全量 = `new-aplusfix-31e58568`（`round2_new_perf.csv` 21,066 数据行、`round2_new_steps.csv` 517,100 步、0 failure）。

| 数字 | 来源/系列 | 核对结果 |
|---|---|---|
| `shell200` A=7,762,392，208³ 域，2,197 页 | `round2_new_percentiles.csv` `baseline_build/shell200`；`PAGE_TOPOLOGY.md` §1 | 通过 |
| 基线块数 **2,197**（每页一个单腔分量） | `PAGE_TOPOLOGY.md`、`DEGRADATION.md` §10 | 通过；**2,366 只是真分裂态的 `floodBulkComponents`**（2,028 单腔页 + 169 双分量页 ×2） |
| 逐块有序砌墙 39,204 步：总 1,578.78 ms；p50/p95/p99 0.0259/0.0524/0.1112 ms；max 253.91 ms | `wall_perblock_build/shell200` | 通过；快否定命中 39,035/39,204（99.57%），169 次 flood |
| 逐块有序拆墙 39,204 步：总 526.60 ms；p50/p95/p99 0.0079/0.0144/0.0527 ms；max 124.38 ms | `wall_perblock_destroy/shell200` | 通过；`splits=0`、`flood=0`、`merges=39,205`，是 A+ 合并/块重归属长尾，不是分裂 |
| 整面隔墙一批砌：p50 1,227.38 ms，总 5,640.89 ms，n=5 | `wall_batch_build/shell200` | 通过；单次 634.15–1,329.76 ms，受同机负载影响；同轮重复压力 p50 429.95 ms（n=6） |
| 整面隔墙一批拆：p50 68.42 ms，总 448.26 ms，n=6 | `wall_batch_break/shell200` | 通过 |
| 门关（官方隔离）：p50 2.847 ms，n=9；门开 0.108 ms，n=9 | `door_close/shell200`、`door_open/shell200` | 通过 |
| 门关（重复压力 ×10）：p50 1.349 ms，n=10；门开 0.032 ms，n=10 | `stress_shell200_door_close`、`stress_shell200_door_open` | 通过；仅用于压力系列，不替代官方隔离结果 |
| 门关（旧 1024³ 摆放 `TwoLevelBench`）：1.76 ms（三轮 3.40/1.76/1.48） | `bench-round2/pathb/PATHB_REPORT.md` | 通过；仅作旧摆放对照 |
| 室内单格 A−1 / A+1 p50 0.043 / 0.011 ms（n=3）；外壳破/补 1.61 / 0.198 ms（n=3） | `round2_new_percentiles.csv` | 通过 |
| 单管 3×3 截面整批切断（压力 ×40）：p50 0.116 ms，n=40 | `stress_manifold_cut3_cut` | 通过；**0.184 ms 是 `door_close/manifold_cut3`（堵 1×1 门洞，n=38），不是截面切断** |
| `shell200` 一次性初始创建 p50 662.40 ms（n=2；空闲复测 520.88 ms，n=3） | `shell200_lifecycle.csv` / `round2_new_percentiles.csv` | 通过；主值受负载影响 |
| 逐格初始创建 235,224 步总 5,590.00 ms；逐格拆除 235,224 步总 111,875.11 ms | `shell200_lifecycle.csv` | 通过（纯 `applyChanges` wall 合计；`verify`/oracle/map_fill 不计入） |
| 最终全量：247.9 s、21,066 行、517,100 步、3,753 条检查；verify 833、引擎 oracle 138、独立 oracle 3,746；0 failure | `round2-new-aplusfix.log`、`round2_new_perf.csv`、`round2_new_steps.csv` | 通过（`result` 行的 `perfRows=20588` 是追加 477 条 agg 前的旧计数；CSV 实际 21,066 行；`ROUND2_NEW_TABLES.md` 已加注） |
| 17 官方形状：3,137 非空页，3,136 单腔页（99.968% 页、99.994% A）；30.73% A 在部分/边缘页 | `PAGE_TOPOLOGY.md` / 外部 `page_topology.csv`、`pages.csv` | 通过；1,435 个部分/边缘页中 1,434 个单腔（唯一例外：dumbbell 双分量页 611 A） |
| `shell200` 页图：2,197 节点、6,084 条去重页图边；原始跨页 A–A 邻接 1,411,344 对 | `PAGE_TOPOLOGY.md` §2 | 通过；探测摆放为**官方 208³**，不是旧 1024³ |

## 3. 本次修正的错标/过时内容

1. **基线 ownership block 2,366 → 2,197**（中英文 README 的规模段落）：2,366 是分裂态 `floodBulkComponents` 的遍历量，不是 208³ 完整空壳的块数。已在正文改正并保留 2,366 的正确解释。
2. **`manifold_cut3` 0.184 ms 的标签**：从“单管截面切断”改为“截面处关闭 1×1 门洞（A− 真分裂）”；真正的整批 3×3 截面切断是 0.116 ms（压力 ×40；隔离批量 1.197 ms、n=12）。修正了 `SCENARIOS.md` §3.8 对照行、`README*` 的相关句子和 `docs/starbeam-performance-origins.md` 表格，并同步了 `_docs_build` 模板/表。
3. **逐块拆墙 526.6 ms 的归因**：由“大群分裂步骤主导”改为 A+ 合并/块重归属长尾（`splits=0`、`flood=0`、`merges=39,205`；max 124.4 ms；最慢 10 步 153.4 ms，占 29%）。
4. **门关/整墙数字的摆放与统计口径**：`TwoLevelBench`（旧 1024³）的 438.9 ms、1.76 ms、0.591 ms 与官方 208³ 最终全量（1,227 ms、2.85 ms、0.116 ms）分开标注；补充 1.35 ms 压力关门的 n=10 与 2.85 ms 隔离关门的 n=9。同步修正了 `DEGRADATION.md`、`MAINTAINING.md`、`ROUND2_BENCH.md` 中未标注旧摆放的句子。
5. **页拓扑归属**：`README*` 与 `docs/starbeam-performance-origins.md` 的“旧 1024³ 摆放”改为官方 208³；6,084 明确为去重页图边（非原始 A–A 邻接）。
6. **`SCENARIOS.md` §3 的随机拆墙**：原把随机**砌墙**的 4,382 ms 写成随机逆序拆墙；随机拆墙实际为 369.1 ms（旧 117.6，3.14× 慢）。已拆分为“随机砌墙 4,382 ms”和“随机拆墙 369.1 ms”。
7. **其他数字修正**：`SCENARIOS.md` 的 128³ 压力门值 → p50 0.014/0.498 ms；`shell200` 逐块有序砌墙 max 227 → 253.9 ms；基线 p50 的“2.1×”改为 p50 1.58× / 总耗时 2.1×；`docs/starbeam-performance-origins.md` 快否定关闭耗时 18.5 s → 23,190.9 ms；`ROUND2_BENCH.md` §9.1 的“新引擎全量 336.6 s / 21,066 行”明确为初版 6B（最终全量在 §9.5，247.9 s），并把该报告门/压力段的倍数统一按总耗时重算（例如压力关门 165×→170×、压力开门 737×→1,105×；`door_close/shell200` 同时给出 p50 116× 与总量 127×）。
8. **文字口径**：删除“每一次操作都极快”“洪水始终在稳定预算内”“全面优于”等绝对化表述，改为“局部单格引擎时间、真分裂/批处理另计”，并说明 A+ 并非全面反超；补充运行时间不含服务器 tick/事件桥/网络；1.0 历史数字（玻璃房 A≈2,280、花/哑铃/管道群数）标注为 1.0 历史数据。
9. **非计时元数据**：README 的当前发布 jar 改为实际的 422,399 B / `68C26293…`；说明 Paper 高负载压测在 395,288 B / `F910CD9E…` 构建上做、当前 jar 未重跑；测试数统一为 213；模块数 7 → 8（含 `starbeam-platform`）。

## 4. 数据可用性与证据等级

> **2026-12-22 补充导入**：本次审计原先只在本地 `benchmark-suite` 工作副本中的 raw 证据，现已提交到本仓库。入口与校验方式见 [`../RAW_DATA.zh-CN.md`](../RAW_DATA.zh-CN.md) 和 [`../RAW_DATA_MANIFEST.csv`](../RAW_DATA_MANIFEST.csv)；大型 CSV 以 `.csv.gz` 无损压缩，共 1,060 个导入文件（约 1.03 GB 原始数据，压缩后约 160 MB）。本节保留审计当时的证据分级，并标明导入后的位置。

**仓库内可直接复核（聚合表）：**

- `round2_new_percentiles.csv`（最终引擎每系列 n、total、mean、min、p70/p80/p95/p99、max 与计数器合计）
- `round2_percentiles.csv`（旧 1.1-final 基线，对应 A/B）
- `bench-round2/shell200_lifecycle.csv`（创建/拆除摘要）
- `perf.csv`（旧 1024³ 摆放，第一轮；`2,366` 分裂态计数与旧 1.76 ms 等历史值可在其中核对）
- `starbeam-standalone/results/*.csv`、`stress-live/comparison-paper-vs-standalone.csv`、`kernel-mincap-all/*.csv`

**raw 证据（2026-12-22 起均在本仓库，路径相对于 `benchmark-suite/`）：**

- `results/v1.1/round2_new_perf.csv.gz`（原 7.69 MB；21,066 行完整计数与所有 check/verify/oracle 标志）、`round2_new_steps.csv.gz`（原 85.7 MB；517,100 条逐块记录）、`round2_new_fn_off_*`、`round2_new_6b9f58f5_*`
- `results/v1.1/page_topology.csv`、`pages.csv`；`bench-round2/Round2Bench.java`、`run-round2.ps1`、`analyze-round2.py`、`round2-*.log`；`round2_shapes_new_*`
- `results/v1.1/stress-live/{csv,logs,scripts,standalone}` 与 Paper 压测环境记录；`results/v1.1/live-smoke/` 的 smoke 原始记录
- `results/kernel-mincap-all/raw/` 的 17 形状 × 4 模组 port 原始 run、`logs/`、`summary/`、`validation/`、`tables/`；`kernel-raised/` 与 `kernel/` 的 raw；`harness/src/` 与复跑脚本

**因此，clone 仓库后即可核对本文所列表格并重算原始样本。** 原先下列“报告/外部 raw 支持”的项目现在均有仓库内原始行；引用时仍按各自报告口径理解，审计当时没有对每一项再写独立重算脚本：

- 3,137/3,136/99.968%/99.994%/30.73% 与 6,084 页图边：`results/v1.1/page_topology.csv`、`pages.csv`、`bench-round2/` 探针源码
- 逐格创建/拆除的 A@25/50/75% 的值、834M 访问量、1.85–2.30 s 房间准备时间：`results/v1.1/round2_new_steps.csv.gz` 与生命周期 CSV
- `TwoLevelBench` 的 438.9 ms 分解（旧摆放 `pathb` 报告）、161 MB 堆参考：`results/v1.1/bench-round2/pathb/`
- Paper 实机 `24.4 s / 19.4 s / 39,203 pending / 0-of-1024 queue / +25 batches / 0 watchdog`：`results/v1.1/stress-live/` 的 CSV 与日志
- 新形状 `sphere200/torus_200_r32/sqring_200_r32/grape_medium`：`results/v1.1/round2_shapes_new_*` 与 `bench-round2/` 原始行

数据导入规则、未导入的第三方二进制/服务端目录、凭据脱敏以及逐文件 SHA-256 见 [`../RAW_DATA.zh-CN.md`](../RAW_DATA.zh-CN.md) 与 [`../RAW_DATA_MANIFEST.csv`](../RAW_DATA_MANIFEST.csv)。本次审计的结论不变：核心计时数值未发现编造；标签与口径修正、以及各项测量限制仍按 §3 与 §5 执行。

## 5. 仍需保留的测量限制

- **共享机器**：最终全量 19:31–19:35 同机有 standalone/R512 等任务；`wall_batch_build/shell200` p50 1,227 ms（n=5，最快 634 ms）与同轮压力 p50 430 ms（n=6）差异明显，不能当成安静环境的稳态值。旧基线轮负载 60–70%，新旧负载不对称。
- **小样本**：基线 n=2、室内/外壳单格 n=3、整批砌 n=5、批量拆/整墙恢复 n=6、门 n=9；这些 p95/p99 与 max 相同或接近，只能作量级参考。逐块表 n 为数百到 39,204，统计意义更强。
- **测量边界**：所有 p50/p95/p99 是纯 Java 探针中 `applyChanges`/`rebuildIndexFromMap` 的 wall 计时；不含服务器 tick 调度、事件桥、合并窗口、网络、磁盘。README 已明确标注；Paper 实机数字另列且使用 395,288 B 构建。
- **未测**：`shell200` 逐块外壳拆、长细 1 格通道、分散多洞、2 GB 堆下的整墙真分裂内存、真实玩家客户端延迟；不得从已有数字外推为已测结论。

## 6. 复现入口

```powershell
# 在仓库根目录
mvn -o -q test        # 213 tests, 0 failures/errors
```

若只需核对本审计引用的最终聚合值：直接读 `round2_new_percentiles.csv`（`series_id` = 文中的 `phase/shape`）与 `shell200_lifecycle.csv`；基线对比读 `round2_percentiles.csv`。Paper 实机、拓扑探针、new-shape 与 per-step 原始数据的复跑命令见各自报告的“复跑/入口”章节；需要相应 raw 文件（见 §4）。
