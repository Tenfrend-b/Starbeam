# 12 · Starbeam 1.1 第二轮：路径 A / 路径 B / 混合方案与快否定

> 版本仍是 **1.1**。本文记录 2026-12-21 第二轮（Round 2）对 1.1 引擎的三条优化路线、最终取舍、动态策略与实测。
> 配套：[`10-v1.1-architecture.md`](10-v1.1-architecture.md)（第一轮架构）、[`../benchmarks/README.md`](../benchmarks/README.md)、[`../benchmark-suite/results/v1.1/ROUND2_BENCH.md`](../benchmark-suite/results/v1.1/ROUND2_BENCH.md)（A/B 数字与全量分位）、[`../benchmark-suite/results/v1.1/DEGRADATION.md`](../benchmark-suite/results/v1.1/DEGRADATION.md)（剩余成本）。

## 0. 一页结论

第一轮 1.1 已经把“大群 + 局部改动 + 没隔开”的 A− 从整群 flood 降到页内/分量图早停，但**真分裂**（门关、整墙、窄颈切断）仍要做两件贵事：

1. 把幸存空气全部走一遍、分桶（`O(A)` 的遍历 + 结果收集）；
2. 把每个幸存空气格的“所属群”重写一遍（`O(A)` 的归属重写 + 成员数组/列表重建）。

第二轮试了三条路：

| 路线 | 做了什么 | 结果 | 是否进入最终引擎 |
|---|---|---|---|
| **路径 A**：结果流式/并行收集 | 把真分裂的“结果收集/写回”改成流式直接填充（`STREAM`）或大分裂时并行填充/重标（`PARALLEL`），`AUTO` 按体积动态选 | 只省掉结果收集/回写里的一部分常数；`O(A)` 的成员归属重写还在；lead 汇总的 engine-opt 主仓量级只到约 **41–44 ms**，没有量级改善（精确值以 `round2_ab_*` CSV 与 ROUND2_BENCH §9 为准） | **否**（保留作对照与回退；`SplitStrategy`/`STREAM`/`PARALLEL`/`AUTO` 只在 engine-opt 分支和 A/B CSV 中） |
| **路径 B**：两级归属（two-level ownership） | 每个 A 格指向**页内局部连通块**（`(blockId << 32) | indexInBlock`），块再指向全局群；真分裂 = 块图遍历 + **重指块的归属**，不再逐格重写幸存成员 | 200³ 门关：纯 1.1 同 bench 690 ms（历史 PERF 216–264 ms）→ engine-opt flat+快否定 59.5 ms → **路径 B+快否定 1.76 ms**；整墙恢复 141→30.7 ms、开门合并 52.0→0.100 ms；**整墙砌的放置扫描**仍是主要成本（439 ms 里 328 ms） | **是**（作为最终引擎的基座） |
| **快否定**（fast negation） | 对“单格 A− 且群非空”的情况先用 26 邻域 3×3×3 壳做非分裂见证；成立就跳过 split flood 和页重分区 | 逐块砌墙 99.57% 的步骤被跳过（48³ 2,116 步里 2,107 命中、9 未命中）；单格室内 A− 0.010–0.014 ms | **是**（移植到路径 B 之上；默认开，可关） |

**最终引擎 = 路径 B（两级归属）+ 快否定 + A+ 增量 block 修复**，版本仍是 **1.1**，源码 SHA256 `31E58568…D206`（`SealEngine.java`，2026-12-21 19:21:11 冻结；初版 `6B9F58F5…` 18:49:32；最终源在 worktree `starbeam-twolevel`，由 lead 拷回主仓并重建 jar）。路径 A 的实验保留在 engine-opt 分支的 `starbeam.engine.splitStrategy`（`LEGACY/STREAM/PARALLEL/AUTO`）与 `round2_ab_*` CSV 中，用于对照；**路径 B 没有 `SplitStrategy`/`STREAM`/`PARALLEL`**：大群走块图 flood，幸存者 < 512 的小群走精确逐格 DFS（`floodTiny`）。

> **A/B 引用口径**（`PATHB_REPORT.md` §4/§4b，同一 bench、同一 JVM flags、同机）：
> - **final vs pure 1.1**：`pathb-bench-old-pure11.txt`（主仓 HEAD `9a1346b` 纯 1.1 源码，同 bench）；
> - **final vs engine-opt alternative**：`pathb-bench-old.txt`（主仓当时 target/classes，已是 flat 1.1 + 快否定；两者都有快否定，差别只在路径 B）；
> - pure 1.1 的 7.7M 逐格重标在 SerialGC 下方差很大（同 bench 690 ms，历史 PERF 216–264 ms；earlier runs 45–267 ms），所以**同 bench 与历史 PERF 区间都列**，不要把单一绝对值当定论。

---

## 1. 路径 A：真分裂的结果收集（STREAM / PARALLEL / AUTO）

### 1.1 问题

第一轮真分裂结束时，flood 把每个访问到的空气格写进一个全局 `out` 列表，然后按分量分桶、再复制成每群精确大小的数组，最后写成员索引。这里有两份 `O(A)` 的分配和拷贝。

### 1.2 三条策略

| 策略 | 做法 |
|---|---|
| `LEGACY` | 原始：全局 `out` 列表 + bucket/scatter，再复制到各分量 |
| `STREAM` | 只记录展开的图节点；在遍历过程中**直接流式填**每个分量精确大小的数组，省掉全局 `out` 与二次拷贝 |
| `PARALLEL` | 在 `STREAM` 之上，对大于阈值（`starbeam.engine.parallelMinCells`，默认 **500,000** 格）的收集/重标用 helper 线程池并行填充 |
| `AUTO`（engine-opt 默认） | 默认走 `STREAM`；收集到的格数 ≥ `starbeam.engine.autoParallelMinCells`（默认 **1,000,000**）时升级为 `PARALLEL`。小分裂不付线程池开销 |

系统属性：`-Dstarbeam.engine.splitStrategy=LEGACY|STREAM|PARALLEL|AUTO`（大小写不敏感，未知值回退 `AUTO`）；实例可用 `setSplitStrategy(...)` 覆盖。相关计数器：`legacySplits` / `streamSplits` / `parallelSplits`、`streamCells`、`parallelTasks` / `parallelCells`（旧引擎没有这些字段，CSV 中为空）。

### 1.3 为什么没有采用

`STREAM`/`PARALLEL` 只改变“结果怎么收集、成员索引怎么写”的一部分常数成本；**真分裂仍要把每个幸存格重新写一遍归属**（`O(A)`）。在门关这个单格真分裂场景，纯 1.1 同 bench 690 ms（历史 PERF 216–264 ms），路径 A 在 engine-opt 主仓只到约 **41–44 ms**（lead 汇总；精确值以 `round2_ab_*` 为准），没有量级变化；之后 flat + 快否定的同 bench 是 **59.5 ms**，而路径 B + 快否定是 **1.76 ms**。整墙砌墙则更明显：放置扫描（39,204 个改动逐个判定 A−）本来就占大头，收集策略省不到它。

所以路径 A 的代码留在 engine-opt 分支与 `round2_ab_*` 数据里：

- `round2_ab_legacy_{perf,percentiles}.csv`
- `round2_ab_stream_{perf,percentiles}.csv`
- `round2_ab_parallel_{perf,percentiles}.csv`
- `round2_ab_auto_{perf,percentiles}.csv`

**看 A/B 的正确方式**：四个策略在同一轮连续跑、同一批 `strategy` 场景；看同一个 shape/action 的相对差，不要跨窗口拿绝对值。结果汇总见 [`ROUND2_BENCH.md`](../benchmark-suite/results/v1.1/ROUND2_BENCH.md) §9。

---

## 2. 路径 B：两级归属（two-level ownership）

### 2.1 数据模型

```
A 格 (AIndex value) = (blockId << 32) | indexInBlock
block (页内局部连通块) ── blockOwner[b] ──> 全局群 gid
群 gid ──> 块列表（按 gid 串起）──> 每块持有自己的 A 格数组
```

- 每个 16³ 页的 A 集按 **6 连通页内分量** 划成若干 **ownership block**（`PageBlocks`）；一个块只属于一页、只属于一个群。
- 群不再维护连续的“成员数组 + 成员索引”；群的成员 = 它拥有的所有块的格数组拼接。对外 API（`groupMembers`、`sizeOf`、`firstCellOf`、`forEachMember`、`groupOf`）语义与第一轮完全一致，`groupOf(p)` 通过 `ownerOfValue(a.get(p))` 找到块再读 `blockOwner`。
- `PageTopology`（第一轮的惰性页内拓扑）仍然保留，用于 flood 的页级视图与存档/诊断；**归属块始终为每个非空页维护**，不依赖 `PageTopology` 是否已建。

### 2.2 A−：删格 → 只重分区受影响的页 → 块图判分裂

1. **摘格**：`a.remove(p)` + 所在块的格数组 O(1) swap-remove；`gSize--`。不再整群重写。
2. **页内重分区**（只针对失去 A 格的页）：`reblockPages(pages)` 对该页 A 集重新做 6 连通划分（每页最多 4,096 格）；新块的 owner 从该块任一旧格的块继承。**不属于该页的幸存格一个都不碰**。
3. **真分裂**：对每个被删格影响的群，以“挨着被删格的幸存块”为多源种子做**块图 flood**：
   - 节点 = ownership block，边 = 跨页 A-A 接触（惰性重建每页邻接，`ownerAdjacencyNanos`）；
   - 块图上的 union-find 早停：所有种子已经连通 → 未分裂，结束（`ownerFloodNanos`）；
   - 否则把访问到的块按精确分量分桶，**逐个块改 `blockOwner`**（`ownerBlockRelabels` / `ownerPagesReblocked` / `ownerCellsReblocked`），不重写块内任何 A 格的值。
4. 小群（< `TINY_GROUP_CELLS=512`）仍走精确的逐格 BFS 兜底（`fallbackFloods`），因为给 27 格小房间维护块不划算。

**收益**：真分裂的幸存者只做“块归属重指”（块数约等于非空页数 × 每页分量数，远小于 A 格数）；不再有每格写回和成员列表重建。**代价**：块图遍历 + 页重分区 + 邻接重建仍随受影响页/块数增长；**放置扫描**（把 39,204 个方块改动变成 A−/A+ 判定）完全不在这一层，路径 B 也没有动它。

### 2.3 A+ / 合并

- 新出现的 A 格先在页内找连通块；每块建群或并入已有群；扫新格 6 邻的 A-A 接触做并查集；`merge`（合并两群）把被吸收群的**块列表拼接**、把它的块 `blockOwner` 重指，再把群 id 释放。
- **合并非常便宜**：不需要遍历幸存空气，只碰两边的块列表头/尾和块的 owner。200³ 开门（合并 380 万+380 万两个大群）在 Path B 下约 **0.100 ms**（`TwoLevelBench`；旧引擎约 57 ms 量级）。
- **A+ 小恢复 / 基线构建有小幅回退**（lead 汇总；以最终同 bench A/B 为准）：小形状的页块维护与基线建表多了一层块结构；大形状的合并收益远大于这点固定成本。

### 2.4 新计数器与 API

`SealEngine.BatchResult` 新增（`owner*` 为本轮 Path B 计数器）：

| 字段 | 含义 |
|---|---|
| `ownerPagesReblocked` | 本次 A− 中页内重分区的页数 |
| `ownerCellsReblocked` | 重分区时重写的 A 格数（每页 ≤ 4,096） |
| `ownerBlockRelabels` | 真分裂/重分区中被改了 owner 的块数 |
| `ownerReblockNanos` | 页内重分区耗时 |
| `ownerAdjacencyNanos` | 跨页邻接重建耗时 |
| `ownerFloodNanos` | 块图 flood 耗时 |
| `ownerWarmNanos` | flood 后预热页拓扑（`PageTopology`）耗时 |
| `scanNanos` / `mutateNanos` | 批内“改动登记/扫描”与“引擎状态变更”耗时（`scanNanos` 旧引擎为 0） |
| `fastNegated` / `fastNegationMisses` | 快否定命中 / 未命中次数（见 §3） |

公开查询：`ownerBlocks()`（当前活跃块数）、`ownerPages()`（非空归属页数）、`setFastNegationEnabled(boolean)` / `fastNegationEnabled()`、`hasDirtyTopology()` / `dirtyTopologyPages()` / `settleTopology()`、`columnMask(p)` / `nearestBarrierDistance(p, dir)` / `raySegments(p)`（射线/柱查询辅助，供 standalone/基准使用）。`statsLine()` 里会打印 `owners[blocks=...,blockHigh=...,adjDirty=...]`。

### 2.5 实测（`TwoLevelBench` A/B，2026-12-21 18:53–18:57，**旧 1024³/base0 摆放**）

> 口径：`TwoLevelBench.roomMap` 对 200³ 用默认 1024³ 域/base0（第一轮 `V11Bench` 摆放）；`Round2Bench` 的官方摆放是 208³/base2。A/群/墙格数相同，页对齐不同。下表三列来自同一 bench、同 JVM flags、同机：**路径 B + 快否定（最终）**、**engine-opt flat + 快否定**（替代方案，旧 `target/classes`）、**纯 1.1 HEAD**（主仓 `9a1346b` 源码，同 bench）。原始日志在 `bench-round2/pathb/{PATHB_REPORT.md,pathb-bench-new.txt,pathb-bench-old.txt,pathb-bench-old-pure11.txt}`。

| 场景 | 纯 1.1 HEAD 同 bench | engine-opt flat + 快否定 | **路径 B + 快否定（最终）** | 备注 |
|---|---:|---:|---:|---|
| 200³ 门关（1 格真分裂） | 690.2 ms（历史 PERF 216–264） | 59.5 | **1.76** | `fast=0 miss=1`；1 页 / 3,840 格重分区、1,183 块重指；flood≈1.35 |
| 200³ 开门（1 格合并） | 130.4 | 52.0 | **0.100** | 1 页 / 3,841 格、1,184 块重指；无 flood |
| 200³ 整墙分裂（39,204 格，含放置扫描） | 1,506.4（历史 596–827） | 757.4 | **438.9** | scan≈328 + mutate≈38；169 页 / 588,060 格、1,183 块；flood≈20.5、reblock≈7.4、adj≈14.6 |
| 200³ 整墙恢复（合并） | 192.7 | 141.0 | **30.7** | 169 页 / 627,264 格、1,184 块 |
| shell128 门关 / 开门 | 183.1 / 29.4 | 12.38 / 8.61 | **0.607 / 0.084** | 1 页 / 3,840 格；405–406 块 |
| shell128 整墙分裂 / 恢复 | 456.3 / 75.9 | 299.7 / 30.0 | **78.4 / 24.3** | 81 页 / 238,140 格；405–406 块 |
| shell64 门关 / 开门 | 21.1 / 4.17 | 3.58 / 1.023 | **0.310 / 0.107** | 1 页 / 3,840 格；75 块 |
| shell64 整墙分裂 / 恢复 | 58.8 / 8.35 | 13.33 / 2.53 | **13.35 / 2.56** | 25 页 / 57,660 格；75 块；与 flat 持平 |
| pipegrid 单管切 / 还原 | 0.931 / 0.073 | 0.335 / 0.161 | **0.117 / 0.053** | 549 格 flood、4 页；1 页 / 1,206 格、1 块 |
| manifold 单管切 / 还原 | 41.57 / 0.271 | 17.88 / 0.138 | **0.591 / 0.062** | 85,959 格 flood、64 页；1 页 / 1,206 格、1 块；flood≈0.34 |
| 48³ 逐块墙（2,116 次放置） | 269.0–275.1（fast=0，2,116 flood） | 10.6–15.3 | **20.0–32.4** | 三列都 fast=2,107 / miss=9（99.57%）；Path B 的 9 次 miss 各约 1 ms（先重分区再块图 flood） |
| 室内 A−1（非分裂）shell64 / shell200 | 0.238 / 0.154 | 0.059 / 0.013 | **0.010 / 0.014** | 快否定命中；floodRuns=0、pagesRebuilt=0 |
| 基线构建 200³ / 128 / 64 / manifold | 606 / 426 / 45.6 / 21.0 | 885 / 225 / 11.5 / 7.3 | **633 / 116 / 14.2 / 11.9** | 噪声大；64³ +2.7 ms、manifold +4.6 ms（每个非空页多一次分区） |
| 堆占用（`System.gc()` 后 `used`，**不是** footprint 测量） | 170 / 48 / 7 / 4 MB | 170 / 48 / 7 / 4 MB | **161 / 43 / 7 / 4 MB** | shell200 / 128 / 64 / manifold |

**结论**：

- 路径 B 把“真分裂的逐格重写”变成“块归属重指”：200³ 门关 **1.76 ms**（同 bench 纯 1.1 690 ms；flat+快否定 59.5 ms）、单管切断 **0.591 ms**（flat 17.88 ms；纯 1.1 41.57 ms）、大群合并 **0.100 ms**（flat 52.0 ms；纯 1.1 130.4 ms）。
- 整墙砌墙仍约 **439 ms**，其中约 **328 ms 是放置扫描**（39,204 个改动逐个判定、登记 A−），**路径 B 没有动这部分**；`flood` 只约 20 ms、重分区约 7 ms。这正是 [DEGRADATION.md](../benchmark-suite/results/v1.1/DEGRADATION.md) 里“剩余成本”的第一项。
- **路径 B 的代价**：逐块墙里 9 次快否定 miss 每次约 1 ms（先页重分区再块图 flood），所以 48³ 逐块墙 20–32 ms 比 flat 的 10.6–15.3 ms 慢；`shell64` 基线 +2.7 ms、`manifold` 基线 +4.6 ms（每个非空页多一次页内分区）。**原型轮报告的“A+ 小恢复回退（shell64 restore 6.15 vs 3.24 ms）”在最终 clean A/B 没有复现**（shell64 restore 2.56 vs 2.53 ms、shell128 24.3 vs 30.0、200³ 30.7 vs 141.0）。没有再加启发式（正确性优先）。
- **A+ 回退与修复（Path B 初版 `6B9F58F5` → A+ 增量 block 修复版 `31E58568`）**：`TwoLevelBench` 没测单格 A+1 与逐块拆墙；`Round2Bench` 全量显示 Path B 初版对“往已有 A 的大页逐批加 A”显著回退——单格 A+1 `shell200` 0.0087→**0.168 ms**（16×）、补回阴影 0.125→**1.87 ms**、逐块拆墙 `shell200` 111→**4,970 ms**（45×；`shell128` 29→2,473，84×）、随机 64 块一批拆 157→**5,591 ms**、逐块外壳搭 `shell64` 379→1,689 / `shell128` 1,478→13,036 ms。根因是 A+ 对每个新增 A 的页调用 `reblockPages` 整页重分区（≤4,096 格/页，0.1–0.3 ms/页）。**修复版**把 `addA` 改为 `incrementalPageAdd`（页内 DSU 只合并/扩展受影响的块，只重写被吸收块与新格的索引）：同 bench（`PATHB_REPORT_A_PLUS.md`）逐块拆墙 `shell200` **177.9–209 ms**（纯 1.1 129.4；初版 4,970）、`shell128` **46.8 ms**（纯 46.4）、`shell64` **14.9–28.3 ms**（纯 16.1）；随机批拆 `shell200` **85.5 ms**（纯 184.3）、`shell128` 32.1（纯 52.1）；单格 A+1 **0.005–0.08 ms**；`ownerCells` 200³ 逐块拆墙 **196,020**（初版 148,015,152；旧整页重写）。**剩余**：补回阴影 0.25–1.67 ms（纯 0.29/0.19/0.93，改进有限、噪声大）；逐块拆墙 shell64/shell200 仍约 1–1.6× 纯 1.1；`shell_perblock_destroy` 64³ 1,464 ms 是 A− 主导（3,843 次 flood），非 A+ 问题；A+ 整墙恢复/开门未单独重计时（ownerCells 200³ 627,264→196,020，测试全绿）。官方摆放全量重跑见 ROUND2_BENCH §9.5；修复前数据保留在 `SCENARIOS.md` §3.8 / `DEGRADATION.md` §二.9。
- 官方摆放（208³/base2）下的全量数字见 [ROUND2_BENCH.md](../benchmark-suite/results/v1.1/ROUND2_BENCH.md) §9 与 `round2_new_percentiles.csv`；上表是旧摆放，量级一致、不可逐项相减。

---

## 3. 快否定（fast negation）：单格 A− 的非分裂见证

### 3.1 规则（逐字对应 `SealEngine.fastNegates`）

只对满足“**本次批中该群恰好被删 1 格 A、且删后群非空**”的删除尝试；在**删格后的 A 状态**上、页重分区之前判定（此时块归属仍是旧的，所以壳上的格能按 `ownerOfValue` 查明是否同群）：

1. 取被删格 `v` 周围 **3×3×3 = 27 格壳**（不含中心），只保留**同一群**且仍是 A 的格，记为 `shellMask`。
2. `F_in` = 壳上属于**同一页**的 6 个面邻居（`SHELL_FACE_BITS`）；必须有 `F_in ≠ ∅`，否则失败。
3. 在页内的 26 邻接壳里，`F_in` 必须**全部互相连通**（`shellFlood`，从其中一个面邻居开始）。
4. `F_out` = 壳上**跨页**的面邻居；对每个 `F_out`，必须在整个 3×3×3 壳（允许跨页邻接）里通过 A 格连回 `F_in`。
5. 全部通过 → **证明删除后该群仍连通**：**同时跳过页内重分区与块图 flood**；只保留摘格、块表/索引更新、`gSize--`、`PageBlocks.aCount--`，并把相关页的跨页邻接标脏（删格可能删掉跨页接触）。失败 → `fastNegationMisses++`：先重分区受影响的页，再走块图 flood（或 tiny 逐格兜底）。

**为什么成立**：若 `v` 的每个 6 邻域幸存 A 邻居（跨页的也在内）都能在 `v` 周围的 26 邻域里互相连回 `F_in`，则删除 `v` 不会把群切成两块；而 26 邻域之外的部分只可能通过这 6 个面邻居与 `v` 相连。这是纯局部见证，不取代精确性：见证失败时一定回退到完整 flood。

**开关与计数**：`-Dstarbeam.engine.fastNegation=false`（默认 **true**）或 `setFastNegationEnabled(false)`；计数器 `fastNegated` / `fastNegationMisses` 仅在启用时统计（关掉时 miss 为 0，不要误读成“全部命中”）。关闭 JSON/CSV 中该列为空是旧引擎没有该字段，不是 0。

### 3.2 什么时候命中、什么时候不命中

| 场景 | 结果 | 原因 |
|---|---|---|
| 室内放 1 格方块（四面都是空气，非分裂） | **命中** | 6 个面邻居都在同一页且互相连通 |
| 逐块砌墙中间步骤（占 1 格 A，没切断） | **命中**（48³：2,107 / 2,116） | 面邻居仍在页内/跨页连回 |
| 逐块砌墙的**门洞最后一块** / 墙封闭的“最后一格” | **未命中** | 壳上面邻居被分成两边 → `F_in` 不连通或 `F_out` 连不回 → 走精确真分裂 |
| 48³ 逐块砌墙的 9 个 miss | 未命中 | 日志 `missAt` 列出 9 个坐标：`(15,15) (15,31) (15,46) (31,15) (31,31) (31,46) (46,15) (46,31) (46,46)`；删格时面邻居分属不同局部块，见证不成立，回退到精确 flood |
| 一道窄门/1×1 门洞被堵 | **未命中** | 正是真分裂，`fastNegationMisses=1`；`shell200` 门关仍 1.76 ms（块图 flood） |
| 一次删多格（整面墙批、管道截面 9 格） | 不走快否定 | 规则只限 `removed.size()==1` |
| A+（拿方块/拆墙/合并） | 不适用 | 只增不减，走 A+ 路径 |

**命中率参考**：`TwoLevelBench` 48³ 逐块砌墙 2,116 步：`fast=2,107, miss=9, hitRate=99.57%`，9 次 flood（含 1 次真分裂），总耗时 20.0–32.4 ms（约 9–15 µs/步）。同 bench 纯 1.1 是 2,116 次 flood / 269–275 ms；engine-opt flat+快否定是 10.6–15.3 ms。**命中路径两者差不多快；路径 B 的 9 次 miss 各约 1 ms（先重分区再块图 flood），所以逐块墙总耗比 flat 高。** 第一轮 1.1-final 上同样 48³ 逐块墙每一步都 flood。**这就是第二轮逐块砌墙中位降到 0.01–0.03 ms 量级的原因**；但 `max` 仍是关门块的真分裂。

**边界**：快否定只省“单格、非分裂”的 A−。它不会让真分裂变便宜（那靠路径 B），也不会减少放置扫描（那不在引擎的 flood 里）；对多格批、真分裂/窄颈无命中。它也不改变任何结果——所有命中和未命中都由独立 oracle/verify 逐步校验（`ROUND2_TABLES` 与 `round2_new_steps.csv` 的计数器）。

---

## 4. 一次 A− 到底走哪条路：动态策略

```
批量改动
  ├─ 阶段 0：κ/A 更新（放/敲方块 → 候选 A−/A+ 登记；scanNanos）
  ├─ 阶段 1：A−（先做；同一同步批次内）
  │     ├─ 单个 A−，快否定开 → 26 邻域见证成功？ ── 是 → 跳过重分区与块图 flood（fastNegated）
  │     │                                        └─ 否 → fastNegationMisses++ → 走下面的精确路径
  │     ├─ 只剩 < 512 格的群 → 逐格 BFS 兜底（tiny fallback）
  │     ├─ 否则 → 页内重分区（受影响页 ≤ 4,096 格）→ 块图 flood
  │     │        ├─ 种子在块图上提前全连通 → 未分裂，结束（early stop）
  │     │        └─ 否则 → 精确分量分桶 → 按块重指 owner（不逐格重写）
  │     └─ 复杂页（>8 个页内分量）的局部块同样是块图节点（不再逐格 leaf）；PageTopology 只作惰性存档/诊断视图
  └─ 阶段 2：A+（后做；新格连通块 → 建群/并入/合并；块列表拼接）
```

**动态选择点**：

- **快否定**（默认开）：`single A−` ∧ `见证成立` → 最短路径；否则自动退回精确路径。不是一个全局“开/关模式”，而是每个 removal group 独立判定。
- **TINY=512**：小群用逐格，避免为 27 格小房建页/块结构。
- **早停**：块图 flood 在种子连通时立即退出；代价与“改动周围的局部图”相关，而不是整群。
- **`COMPLEX` 页（>8 个局部分量）**：在路径 B 里它们的局部块**就是**块图节点（`PageTopology` 的 COMPLEX 标记只影响惰性拓扑/存档视图），所以 `manifold` 单管切断从 17.88 ms 降到 0.591 ms；但页内越碎，块数越接近格数，块图本身越大。
- **路径 A 的 AUTO（仅 engine-opt 对照分支）**：`STREAM` 默认；收集 ≥ 1,000,000 格才升级 `PARALLEL`；显式 `PARALLEL` 阈值 500,000。最终引擎不以它作为基座，故这里只作设计记录。

---

## 5. A/B 与验证（放哪看）

- **A/B**：Path B vs flat+FN vs 纯 1.1 的同 bench 对照在 `bench-round2/pathb/PATHB_REPORT.md`（§4/§4b）与 §2.5；路径 A 四策略在 `round2_ab_*`；快否定开/关在 `round2_new_fn_off_*`；最终引擎全量重跑在 `round2_new_*`；汇总见 `ROUND2_BENCH.md` §9。
- **正确性**：`Round2Bench` 全量 3,753 checkpoint / 517,100 逐步步骤；独立 oracle、引擎 `verify()`、`oraclePartition()` 三层校验；`SealEngineFastNegationTest`（7 tests）与 `TwoLevelOwnershipTest`（6 tests）覆盖快否定真/假见证、页内/跨页、边界、随机对拍。`starbeam-twolevel` 上 `mvn -o -q clean test`：**149 tests，0 failures，0 errors**（engine 107 = 原 93 + 7 快否定 + 6 两级归属；core+paper+reference 42）。
- **独立复核（engine-opt，只读，同一 SHA）**：`PATHB_REPORT.md` §4c。独立探针对 baseline 8234971C jar：200³ 门关 **1.05 / 1.41 ms** vs 184.84 ms；整墙分裂 **348.7 / 357.5 ms** vs 573.2 ms；整墙恢复 38.2 / 44.5 vs 68.4 / 91.6 ms；`shell128` 门关 0.94–1.60 vs 49.3–49.9 ms；`manifold` 0.46–0.50 vs 23.2–28.2 ms；**200³ 逐块砌墙 441.8 ms（p50 0.007、p95 0.015、p99 0.028、max 59.5 = 最后真分裂；39,035/39,204 命中，169 miss = 168 回滚 + 1 分裂）vs baseline 3,771.4 ms**；快否定关掉后退化到 **18.5 s**（命中 0），说明开关生效且快否定对 Path B 的逐块墙是必需的。绝对数因探针/热态/GC 与 `TwoLevelBench` 略有差别，量级一致。
- **已知代价**：逐块墙的 9 次快否定 miss 各约 1 ms（20–32 ms vs flat 10.6–15.3 ms）；`shell64` 基线 +2.7 ms、`manifold` 基线 +4.6 ms；原型轮的 A+ 小恢复回退在最终 clean A/B 未复现。`shell200` 逐块外壳拆未跑；旧摆放与官方摆放的绝对数不可混比——都写在 `ROUND2_BENCH.md` §11 与 `SCENARIOS.md` §八。
- **已知代价（官方摆放全量，Path B 初版）**：A+ 往已有大页加 A 的回退（单格 A+1 16×、逐块拆墙 45×、逐块外壳搭 shell128 8.8×）——见 §2.5 与 `SCENARIOS.md` §3.8；A+ 增量 block 修复版（`31E58568…`）已把回退基本拉回（见上）；其他代价（fast-negation miss、小基线）同上。

## 6. 维护提示

- 改 `PageBlocks`/`blockOwner`/`reblockPages` 时，必须保持“**块只属于一页、只属于一个群；每块有一个 owner；群块列表头尾一致**”三条不变量；`verify()` 与 `TwoLevelOwnershipTest` 会抓不一致。
- 改 `fastNegates` 时，规则 2–4 的 `F_in`/`F_out`/26 邻接与 `SHELL_FACE_BITS` 是正确性核心；**不允许把“见证失败”当成“未分裂”**。
- 新计数器只增不改语义；`fastNegated`/`fastNegationMisses` 在旧引擎为空、关闭快否定时均为 0。
- 路径 A 的 `SplitStrategy`/`STREAM`/`PARALLEL`/`AUTO` 只在 engine-opt 对照分支与 A/B CSV 里；最终引擎没有它们，不要在新文档里写成默认行为。

---

*数据：`benchmark-suite/results/v1.1/bench-round2/pathb/`（`PATHB_REPORT_A_PLUS.md` + `PATHB_REPORT.md`、`pathb-aplus-{new,prefix,pure11}.txt`、`pathb-bench-{new,old,old-pure11}.txt`；`TwoLevelBench` 旧 1024³/base0 摆放）；`round2_*` CSV；代码：`starbeam-twolevel/starbeam-engine/src/main/java/dev/starbeam/engine/SealEngine.java`（最终 A+ 修复版 SHA256 `31E58568…D206`；初版 `6B9F58F5…`）、`PageBlocks.java`。绝对数字为共享机器运行，量级参考；最终 A/B 以 `PATHB_REPORT_A_PLUS.md` 与 ROUND2_BENCH §9 为准。*
