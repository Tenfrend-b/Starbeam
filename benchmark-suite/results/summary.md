# Starbeam 1.0 vs 太空/氧气模组：气密判定算法基准——最终综合

> 2026-12-20 · 本机实跑 · 非第三方认证  
> 机器：i5-1340P（12 核 / 16 逻辑线程）、15.7 GB RAM、Windows 11；Java 17（Paper 1.20.1 / Forge 1.20.1）与 Java 21（Fabric 1.21.1 / kernel harness）。  
> 证据线：**Kernel benchmark**（真实 Starbeam 1.0 `SealEngine` vs 4 个模组的保真纯 Java 移植 + naive，同几何/同流程/同 JVM 规则）与 **Live benchmark**（真实 Paper、Fabric GC5、Forge Northstar 专用服务端）。两条线口径不同，不能混算。

## 0. 结论（先看这一段）

1. **没有“全面优势”。** Starbeam 只在**最大体积（shell200，A≈776 万）的有编辑/批量重建工况**上明显快于最朴素的洪水：`toggle_1`（1 格拆/补各 10 次）1.41 s vs naive 3.36 s；`batch_wall` K=64 451 ms vs 1,043 ms、K=256 527 ms vs 979 ms。  
   在**小/中房间**（box5–box32、net4、dumbbell、halls、sphere、utube）和**冷启动 baseline**上，naive 更快；GC5/Northstar/beyond 在其体积上限以内也常常更便宜。  
2. **最反直觉的发现：Starbeam 在超大群上“拆 1 格”不是局部成本。** shell200 顶部中心 1 格 barrier 拆除的中位成本约 **136 ms/次**，补回仅 **0.21 ms/次**；shell128 为 38.4 / 0.14 ms，shell64 为 6.25 / 0.12 ms。原因是超过 10 万 A 的群在影子列 D≥24 或根被删时走 `tryFastReconnect`（R0 连通性 + 换根 + 整群页级/分量级重定向，O(|G|)）；补回则只是新建小树并与大群合并。**不能把大几何 `toggle_1` 说成“1 格编辑的局部成本”。** 更正与拆解见 [`root-deletion-analysis/ANALYSIS.md`](root-deletion-analysis/ANALYSIS.md)。  
3. **模组在超限时的“低耗时”是 abort 成本，不是能密封同体积的成本。** GC5 单 sealer cap=1024（box12 起直接 1025 块时失败）；Northstar RPM=256 cap=4096，**连恰好 4096 格的 box16 也会因 `visited+queue≥4096` 的 early-out 失败**；beyond-oxygen cap=2048；Ad Astra 6000 上限且没有密封布尔（只算可达服务体积）。在这些 cap 之内，它们很便宜；越过 cap，`sealed=0/completed=0`，不能拿它们 0.1–1 ms 的“扫描”与能封住的 Starbeam/naive 比“谁快”。  
4. **同类材质批量替换是 Starbeam 最干净的优势**：barrier 位图不变时 diff 直接跳过引擎，kernel 计 **0.000 ms**；beyond-oxygen 因任何改动都标脏，下一 tick 重烤 0.08–0.20 ms；naive 若“任何改动都重扫”，shell200 要 155.7 ms，GC5/Northstar/AdAstra 只付各自周期扫描。  
5. **`dumbbell_plug` 不能用来证明模组“更会并群”**：它们只有单源，plug 关着时只扫源点一侧的 892 格，从未处理另一间房；Starbeam 是唯一实际维护两间房（A 1784→1793→1784、groups 2→1→2）的 runner，6.06 ms。  
6. **实机补充了三个重要事实：**  
   - Paper 插件在 2 GB 堆下一次性 `notifyBlocksChanged` **237,608 个 barrier 建 200³ 壳**时失败（`status=FAILED`，lastApply 17.4 s）；独立 2 GB 探针曾 OOM（~23 s，`LongList`←`addA`），4 GB 成功但耗时 25.3 s；同一壳直接 `rebuildIndexFromMap` 只需 **0.75–0.92 s**。该批次内存/GC 敏感、并非每次必 OOM（kernel 的 fresh-JVM 2 GB 探针成功 11.7 s），但属于高风险坏路径。  
   - Paper 小/中几何端到端 toggle 中位约 15–16 ms（调度主导）；shell64 17.4 ms、shell128 66.4 ms；shell128 一次性 build+notify 端到端约 9.0 s。  
   - Fabric GC5 实际 4 个 10³ 房间/4 个活跃 sealer：20 TPS 保持；Spark tick 时长（最近 10 s）p95 **0.6 ms**、max **4.0 ms**，全部 blocked 不扫时为 p95 **0.4 ms**、max **1.5 ms**。Northstar 服务端启动/加载/TPS 正常，但本轮未取得“正在扫描”的实机数据；Ad Astra/beyond 未做实机。  

> 所以：**这不是“星芒被模组吊打”或“星芒全面碾压”的故事。** 更准确的结论是：  
> **Starbeam 在“大体积、整格、高编辑率、需要任意位置/多群/当前性查询”的区域里才有结构性优势；在小中房间、低频或一次性扫描、以及拆到群根的单格编辑上，它比紧凑数组的 BFS 更贵。模组在自己的 cap 内更便宜，但 cap 外不能完成判定。** 这个结论与插件 README 中“适合星图大部分为空、密集屏障未测”的定位基本一致，但补上了“小/中房间并不占优”和“大群拆根 O(|G|)”两个重要边界。

---

## 1. 跑了什么

| 线 | 对象 | 规模 |
|---|---|---|
| **Kernel** | 真实 Starbeam 1.0 `BinaryStarMap`+`SealEngine`；`gc5`、`northstar`、`adastra`、`beyondoxygen` 的保真纯 Java 移植；`naive` | **6 runner × 17 几何 × 636 组合 = 1,722 次正式 run、62,962 行每 tick 原始记录**；每 runner 独立 JVM，`-Xmx4g -XX:+UseSerialGC`，run 间 GC；162 行校验 0 失败（verify 136/136、engine oracle 136/136、独立 oracle 162/162） |
| **Live Paper** | Paper 1.20.1-196 + Starbeam 1.0（`Starbeam-1.0.jar`）+ `SBBench` 桥（Bukkit API 改世界 → `notifyBlocksChanged` → fresh query） | 12 个几何：box5/10/16/18、net4、dumbbell、hall_x/y/z、shell64/128/200；区域 224×320×224，2 GB 堆；shell200 批量建图失败 |
| **Live GC5** | Fabric 1.21.1 + Fabric API 0.116.19 + GC5 5.0.0-prealpha+733 + Spark；4×（12³ 外壳/10³ 房间）、4 个活跃 sealer | 4 个 sealer 扫描 active vs blocked 的 Spark tick 采样；JFR 30 s；1 房间/4 房间 CPU 差分（噪声大） |
| **Live Northstar** | Forge 1.20.1-47.4.0 + Create 6.0.8 + GeckoLib 4.8.6 + Northstar 0.6.6+1.20.1 + Spark 1.10.53 | 启动成功、20 TPS、RCON 正常；sealer/马达/forceload 机制确认；**未取得活跃扫描数据** |
| **未实机** | Ad Astra 1.16.26（NeoForge）、beyond-oxygen | 只做 kernel；实机 jar 已下载但未装/未驱动 |

详细：
- Kernel：[`kernel/KEY_FINDINGS.md`](kernel/KEY_FINDINGS.md)、[`kernel/summary.md`](kernel/summary.md)（§0 全部关键观察；§1–9 自动表；§10 校验）、[`kernel/raw.csv`](kernel/raw.csv)、[`kernel/summary.csv`](kernel/summary.csv)、[`kernel/validation.csv`](kernel/validation.csv)、[`kernel/matrix.csv`](kernel/matrix.csv)；实现/复跑见 [`../harness/README.md`](../harness/README.md)。
- Live：[`live/LIVE_FINDINGS.md`](live/LIVE_FINDINGS.md)、[`live/paper-live-run1.csv`](live/paper-live-run1.csv)、[`live/live-setup.md`](live/live-setup.md)、[`../notes/live-setup.md`](../notes/live-setup.md)、[`../downloads/MANIFEST.md`](../downloads/MANIFEST.md)。
- 几何/工作负载：[`../geometries/geometries.json`](../geometries/geometries.json)、[`../workloads/workloads.json`](../workloads/workloads.json)。

---

## 2. 几何与工况回顾（详见 DESIGN / harness README）

- **17 个几何**：`box5/8/10/12/16/18/32`（立方空腔，1000→32,768 格）、`shell64/128/200`（外层 64³/128³/200³，内部 62³/126³/198³）、`hall_x/y/z`（同体积 3,087，跨 63 格 X/Y/Z）、`sphere9`（曲面）、`utube`（3×3 弯管）、`net4`（四房环网，2,880 格）、`dumbbell`（两房 + 3×3 plug，1,838 格）。全部经独立 BFS oracle 校验（无泄漏、topCenter 开洞必漏、dumbbell 拆 plug 合 1 群 1,793 格）。  
- **工况**：`baseline`（冷启动/首次完整扫描）、`idle_1s`（20 tick 无编辑）、`toggle_1`（1 格拆/补）、`rate_sweep`（每 tick 1/4/16/64 格翻转）、`batch_wall`（K=1/8/64/256 一次拆/补）、`batch_same_class`（K=64/1024，barrier 位图不变）、`dumbbell_plug`（9 格 plug ×20 循环）、`extreme`（shell64/128/200 子集）。  
- **口径**：`total_ms` = main + settle 的 compute 之和的中位数；`baseline` 是首次完整扫描；`idle_1s` 为 20 tick 窗口；`steady20` 对 Ad Astra 是“窗口内 1 次扫描”，摊平要 ÷5。时间单位 ms；小几何为 3 runs、大几何 1–2 runs，共租环境/小样本，**<5–10% 的差异不要当结论**。完整表在 `kernel/summary.md`。

---

## 3. Kernel 结果

### 3.1 冷启动 / baseline（首次建索引 vs 首次扫描）

| 几何（interior） | Starbeam `rebuildIndexFromMap` | naive BFS | GC5（cap 1024） | Northstar（cap 4096） | beyond（cap 2048） | Ad Astra（limit 6000） |
|---|---:|---:|---:|---:|---:|---:|
| box5 (125) | 0.35–0.41 | **0.04** | 0.29 | 0.35 | 0.14 | 0.39 |
| box10 (1,000) | 0.45–0.52 | **0.03–0.04** | 0.25 | 0.20 | 0.09 | 0.30 |
| box12 (1,728) | 0.32–0.38 | **0.01** | 0.08（失败） | 0.26 | 0.15 | 0.12 |
| box16 (4,096) | 1.69–1.73 | **0.02** | 0.07（失败） | 0.47（**early-out 失败**） | 0.12（失败） | 0.41（无 sealed） |
| box18 (5,832) | 0.57–0.76 | **0.02** | 0.07（失败） | 0.44（失败） | 0.11（失败） | 0.59（无 sealed） |
| box32 (32,768) | 2.97 | **0.10** | 0.07（失败） | 0.39（失败） | 0.10（失败） | 0.84（截断） |
| shell64 (238,328) | 64.1 | **0.80** | 0.07（失败） | 0.37（失败） | 0.10（失败） | 0.57（截断） |
| shell128 (2,000,376) | 168.1 | **16.95** | 0.09（失败） | 0.32（失败） | 0.13（失败） | 0.58（截断） |
| shell200 (7,762,392) | **747.3** | 162.0 | 0.07（失败） | 0.38（失败） | 0.12（失败） | 0.57（截断） |

- **naive 冷启动在所有 17 个几何上最快**；Starbeam 约慢 4.6–12×。这是合理的：naive 只做“从源点能不能走通”的一次数组 BFS；Starbeam 要建 776 万 A 的完整 A 集、群、父子树、边界/开放计数、页索引等（verify OK）。**baseline 不是同一种输出。**
- 模组 baseline 的低数字多数是 cap 截断。只有 **Starbeam 在 17/17 几何上 sealed**；naive 在 17/17 上 sealed（有界 PAD 近似）；GC5 仅 box5/8/10/utube/dumbbell；Northstar 仅至 box12/halls/sphere/utube/net4/dumbbell（box16 恰好 4096 也失败）；beyond 仅至 box12/utube/dumbbell；Ad Astra 到 box18 completed，但**无密封布尔**。
- 同一 200³ 壳的独立探针 `rebuildIndexFromMap`：813–922 ms，`A=7,762,392`，`verify=OK`，used heap ~185–232 MB；与 kernel 747 ms 同量级。

### 3.2 单格 toggle（1 格拆/补交替；小几何 100 tick，大几何 20 tick；中位 total_ms）

| 几何 | Starbeam | naive | GC5 | Northstar | Ad Astra | beyond | 谁有效？ |
|---|---:|---:|---:|---:|---:|---:|---|
| box5 | 2.78 | **0.18** | 1.15 | 3.69 | 1.12 | 14.0 | 全部 sealed（Ad Astra 无 sealed）→ naive 最快 |
| box10 | 2.31–2.67 | **0.35–0.62** | 0.68–0.78 | 0.79–1.14 | 1.49–1.60 | 9.7–10.0 | 全部 sealed 有效 → Starbeam 慢于 naive/GC5/Northstar/AdAstra |
| box16 | 3.37–3.98 | 1.20–1.29 | 0.27–0.34（失败） | 1.11–1.15（失败） | 0.93–1.06（无 sealed） | 8.70–8.71（失败） | **仅 Starbeam/naive 真正 sealed** → naive 快约 3× |
| box32 | 7.47 | **2.01** | 0.09（失败） | 0.29（失败） | 1.05（截断） | 1.49（失败） | 仅 Starbeam/naive → naive 快 |
| shell64 | 63.3 | **15.9** | 失败 | 失败 | 截断 | 失败 | 仅 Starbeam/naive → naive 快约 4× |
| shell128 | 391.0 | **326.7** | 失败 | 失败 | 截断 | 失败 | 仅 Starbeam/naive → naive 略快 |
| **shell200** | **1,412.8** | 3,361.7 | 失败 | 失败 | 截断 | 失败 | 仅 Starbeam/naive → **Starbeam 快约 2.4×** |
| net4 | 6.09–6.39 | 1.19–2.18 | 失败 | **1.86**（sealed） | 0.78–0.83（无 sealed） | 失败 | Starbeam 慢于 Northstar/naive；Northstar 有效且更快 |
| dumbbell | 2.63–3.66 | **0.76–0.78** | 0.34–0.72（sealed） | 0.51–0.81（sealed） | 0.62–0.64（无 sealed） | 9.1–9.1 | Starbeam 慢于 naive/GC5/Northstar |

> dumbbell 行中 GC5/Northstar/beyond 都只有源点一侧的 892 格工作集，未扫描远端房间；它们标 sealed 只代表“源所在那一间”，不是完整的两房判定。只有 Starbeam 同时维护两间房/两个群；需要看并拆群时以 §3.5 为准。

**拆 vs 补（Starbeam 内部分解，重要）**

| 几何（A） | 拆 1 格中位 | 补 1 格中位 | 说明 |
|---|---:|---:|---|
| shell200（7.76M） | **136.1 ms** | **0.21 ms** | 拆到 root/影子列 D=198 → `tryFastReconnect`（R0 O(|G|)）；补回 198 A 走局部合并 |
| shell128（2.00M） | 38.4 ms | 0.14 ms | 同上 |
| shell64（238k） | 6.25 ms | 0.12 ms | 同上 |
| box16（4,096） | 远小于 1 ms（3.37–3.98ms/100 次总） | — | 未触达大群删除路径 |

- 因此 `toggle_1` 的大几何数字不是“一次局部单格修改”，而是 **root removal（O(|G|)）** 的成本；这是本基准最重要的意外发现，也直接解释了“为什么大群拆洞不比朴素洪水快多少”。
- 对 box5–box32：naive 只扫 125–32k 格、数组/队列无分配，单次约 1.8–100 µs；Starbeam 每次 `applyChanges` 走候选/树/群缓存，单次约 20–370 µs。**小房间没有 Starbeam 的用武之地**。

### 3.3 批量墙（batch_wall：顶部中心 K 格一次拆/补；中位 total_ms）

| 几何 | K | Starbeam | naive | GC5 | Northstar | beyond | 有效比较 |
|---|---:|---:|---:|---:|---:|---:|---|
| box10 | 64 | 3.94 | **0.024** | 0.14（sealed） | 0.48（sealed） | 0.58（sealed） | 全部有效（Ad Astra 无 sealed）；naive 最快 |
| box16 | 256 | 11.17 | **0.18** | 失败 | 失败 | 失败 | 仅 Starbeam/naive；naive 快约 60× |
| net4 | 256 | 10.06 | **0.085** | 0.26（失败） | 0.60（sealed） | 0.86（失败） | 有效：naive 最快、Northstar 次之；Ad Astra 无 sealed；Starbeam 最慢 |
| dumbbell | 256 | 6.39 | 0.056* | 0.145* | 0.447* | 0.587* | *这些 runner 只扫源侧 892 格（GC5/Northstar 标 sealed 但仅一侧）；**只有 Starbeam 真正处理两房/2 群**，不能横比 |
| shell128 | 256 | 171.6 | **96.9** | 失败 | 失败 | 失败 | 仅 Starbeam/naive；naive 略快 |
| **shell200** | 64 | **451.5** | 1,042.6 | 失败 | 失败 | 失败 | 仅 Starbeam/naive；Starbeam 快 2.3× |
| **shell200** | 256 | **526.8** | 979.4 | 失败 | 失败 | 失败 | 仅 Starbeam/naive；Starbeam 快 1.86× |

- shell200 拆 K=256：remove ~152–155 ms（几乎与 K 无关，O(|G|)），restore ~20–24 ms（随新增 A 格 50,688 增长）；K=64：remove 143–147 ms、restore ~5 ms。  
- 小/中房间批量：naive 仍最便宜；Starbeam 的每批次成本随 K 增大，但起点是 0.54–1.13 ms（K=1）→ 5–11 ms（K=256），常数高于紧凑 BFS。  
- `rate_sweep`（每 tick r 个翻转）：同结论。box10 `r=1`：Starbeam 2.94 ms vs naive 0.16 ms；`r=64`：Starbeam 10.25 ms vs naive 0.13 ms vs GC5 0.13（GC5 因 cap 失败/周期性低）。box16 r=1 Starbeam 17.27 ms vs naive?（naive 每 tick 重扫 4096 格；远低）。shell200 r=1 Starbeam 3,043.8 ms/20 edits（152 µs/edit）vs naive 3,335 ms；r=4 Starbeam 3,362 ms/80 edits 42 µs/edit vs naive 3,891 ms。**批量效应真实，但只在 shell200 上 Starbeam 略胜 naive。**

### 3.4 同类材质批量改动（batch_same_class）

| runner | 行为 | 成本（K=64 或 1024） |
|---|---|---:|
| Starbeam | diff 后 barrier 位图不变 → 不调用引擎 | **0.000000 ms**（全部 17 几何、K=64/1024） |
| beyond-oxygen | 任何方块改动标 dirty；下一 tick 重烤 | 0.08–0.20 ms |
| naive | 任何改动都重扫 | box10 0.003、box16 0.014、net4 0.013、shell128 14.75、shell200 **155.66 ms** |
| GC5 / Northstar / Ad Astra | 只付周期扫描（与 K 无关） | 0.05–0.98 ms |

**这是 Starbeam 唯一在“全尺度”上明确胜出的工况**：它做的是分类 diff，而不是重新扫描。注意：live 插件的外部 `notify` 路径还需 O(K) 的坐标传递/读世界/比较，kernel 的 0 只代表“不进入引擎”；实际端到端仍会随 K 增长，但不会触发群/树计算。

### 3.5 dumbbell_plug（9 格 plug 拆/补 ×20；中位 total_ms）

| Starbeam | naive | GC5 | Northstar | Ad Astra | beyond |
|---:|---:|---:|---:|---:|---:|
| 6.06（真正 groups 2→1→2，A 1784→1793→1784） | 0.40 | 0.19 | 0.51 | 0.18 | 3.34 |
| 维护两间房、并/拆群 | 仅源侧 892 格 | 仅源侧 892 格 | 仅源侧 892 格 | 仅源侧 892 格（无 sealed） | 仅 892 格 |

→ 其他 runner 从未扫描/知晓远端房间，不能据此说“模组更会并群”；**有效比较只有 Starbeam 自己**。它的小时延来自 2→1→2 的群树维护，绝对量 6 ms 对 360 次编辑（~17 µs/edit）。

---

## 4. 为什么“比最朴素的洪水还慢”？——反思

这是本次最重要的“人”的问题。分三层回答：

### 4.1 先确认比较对象：naive 不是普通模组，也不是带完整语义的引擎

- 本基准的 naive 是**专门为单一问题（从源点能否 flood 通）写的紧凑数组 BFS**：padded byte grid、预分配 `int[]` 队列、无对象分配、无哈希、无世界读取；它不维护 A 集、群、父子树、群边界缓存、任意位置查询、多群列表、freshness。  
- Starbeam 的 `applyChanges` 要维护一份**可持续查询的全局索引**：A/群/树/开放计数、页级 dense/sparse、群状态缓存、带修订的发布。它的 baseline 在 shell200 上 747 ms vs naive 162 ms（4.6×），正是“建索引”相对“一次遍历”的成本。  
- 因此把 Starbeam 的 `applyChanges` 与 naive 单次 BFS 的毫秒数直接对比，结论只能是“**为更多能力付了多少常数/结构性成本**”，不是“同一个函数谁实现得差”。  
- 即使只看“能不能密封”这个子问题，**naive 在小/中房间也确实更快**：box5–box32、net4、dumbbell、hall：baseline 快 5–50×；toggle 快 2–6×；batch 快 10–60×。这不能归因于“测错了”：`verify`、独立 BFS oracle 和 `sealed` 全部通过，且 `range` 的离散度不足以解释这些倍数。  
- 到 shell200 才反转：naive 每次编辑要重扫 776 万 A（160 ms 级），Starbeam 的顶层 `applyChanges` 约 70 ms/edit（拆）和 0.2 ms（补）；所以**交叉点在数百万 A 级**。shell128 时两者接近（391 vs 327 ms/20 edits），shell64 时 naive 明显更快（15.9 vs 63.3 ms）。

### 4.2 真正的结构性问题：大群“拆根”走 O(|G|) 的 R0 路径

- `SealEngine` 对 ≥10 万 A 的群，若 **D≥24** 或**删根**，走 `tryFastReconnect`：先 R0 判连通；连通则 detach D、换根、重新做页内/分量级定向整群；仅当真分裂时才走 `exactSplitGroup`。`shell200 toggle_1` 的顶部中心格造成 198 格影子列 A 失封（D=198≥24）→ 每次 remove 约 **136 ms**，接近一次整群重定向；restore 只需 198 个 A 的新建与合并 → **0.21 ms**。  
- 这解释了：  
  - 为什么 shell64/128 的 toggle_1 比 naive 慢/接近（它们同样触发 R0，但 naive 只扫 0.24M/2M 格）；  
  - 为什么 shell200 只赢 ~2.4×（naive 想重扫 7.76M 格；R0 也要扫 7.76M 格做定向）；  
  - 为什么 `batch_wall` 的 remove 成本几乎不随 K 变化（143–155 ms）而 restore 随新增 A 数增长（5→24 ms）。  
- **根选择/benchmark 设计影响极大**：不是说所有单格编辑都 136 ms。按项目文档，内部/角落普通编辑 0.25–0.55 ms；但**命中大群根的 1 格墙洞**会落入最慢路径。`toggle_1` 的顶部中心格是刻意/恰好命中，因此是**最坏情形**；若用户真实编辑在远离根的墙角/内饰，成本可能低两个数量级。**需要在报告中同时给出两者，不能用“单格编辑 = 0.25 ms”覆盖“拆根 = 136 ms”。**  
- 若目标是让“拆任何 1 格”都快：可考虑  
  - 避免删除命中根时立刻整群 R0：维护多根/动态根，或只重建受影响的父方向子树；  
  - 用更便宜的局部重连（候选子树 + 接触边）替代整群定向，只有在确有分裂或子树很大时才 R0；  
  - 把“根位置”选在低编辑概率处/自适应换根，或测试时避免把根放在顶面中心；  
  - 对“拆根”单格至少做“候选子树小 + 组大”判断：若删后仍连通（可用局部 BFS 早停/有限深度），可以只重定向候选子树而非整群。  
  （这些是改进方向，不是本轮已实现。）

### 4.3 常数因子与小房间

- 按操作分解：`applyChanges` 收集候选、处理 `EngineChange`、走树/接触闭包、清/更新群缓存；`BinaryStarMap`/`AIndex` 的页数组访问在 1k–32k 格房间中并不比 naive 数组 BFS 便宜。naive 1000 格一次约 3.5–26 µs；Starbeam 100 次 toggle 约 2.3 ms（23 µs/edit）——看起来同量级，但 naive 的“每次”是整间重扫，Starbeam 的“每次”是带索引维护的局部更新；naive 仍然更快。  
- 模组（GC5/Northstar 等）在 1,000 格以内也快：它们只做受限局部 BFS，不做全局索引；GC5 每秒一次扫 1000 格；Northstar 128 格/tick。它们在 cap 内比 Starbeam baseline/toggle 便宜很正常。  
- **“比 naive 还低”若出现**，要先查：(1) 是否把 baseline 与增量/批量混比；(2) 是否同一组 edits 被合并、被 cap 截断/失败；(3) 是否只计时 engine 而没算世界/事件/调度；(4) 是否命中了局部路径而 naive 假设了重扫；(5) GC/JIT/共租。**本基准中没有出现“Starbeam 全方位比 naive 低”**：只在 shell200 的 edits/batch 与“同分类跳过”里更低；baseline 和中小房间都更高。  

---

## 5. 模组的真实位置（cap 语义，不能只看毫秒）

| runner | cap / 语义 | 超过后 | 原生实机最接近的对象 |
|---|---|---|---|
| GC5 | 单 sealer 1024 格；周期性每 20 tick 整块 BFS | `blocks>1024` 立刻 break，queue 非空 → not sealed；不尝试完成 | GC5 5.0.0-prealpha（1.21.1 Fabric） |
| Northstar | `16×RPM=4096`（RPM=256）；每 tick 最多 128 格，完成后等 20 tick | `visited+queue≥cap` 会 early-out；**box16=4096 格也失败**（源码疑点被复现）；跨 tick 读实时世界 | Northstar 0.6.6（1.20.1 Forge） |
| Ad Astra | 6000 格/100 tick；无密封布尔 | 到 6000 截断，仍 `setOxygen`；不证明密封；只能看 completed | Ad Astra 1.16.26（NeoForge 1.21.1） |
| beyond-oxygen | `max(2048, ventRange)`；每次 dirty 整间重烤 | ≥2048 就失败；**任何材质改动都 dirty**（包括同分类）→ 重烤 | beyond-oxygen（Forge 1.20.1 GPL） |
| naive | 无 cap；有界 padded domain | 泄漏时淹没 PAD 环，最终 sealed=0；无“体积上限”但成本随体积 | 自写参照（不是模组） |
| Starbeam | 无物理 volume cap；每区域 16–1024/轴；全区域 A/群索引 | 不因体积“失败”；内存/冷启动/大批量内存峰值是边界 | Paper 1.20.1 插件 |

- 模组在 cap 内的成本非常低（GC5 box10 baseline ~0.25 ms、Northstar ~0.20 ms、beyond ~0.09 ms），因为它们只为“有制氧机的服务体积”做一次小 BFS；一旦超 cap，它们不做完整判定。**这是设计选择，不是缺陷**；它们的玩法还带逐面形状、氧气消耗、温度、设备网络等本 kernel 未计入的成本。  
- kernel 用**整格**近似逐面形状，对 GC5 较接近（块级 tag），对 Northstar/beyond 是**偏有利**的简化；真实模组还要做 shape/face/方向检查，成本更高。  
- 所以公平结论只能写成：**在它们能封住的体积内，它们比 Starbeam 便宜；在它们封不住的体积上，Starbeam（和 naive）是唯一给出 sealed 的（naive 仅单源布尔）。**

---

## 6. 实机补充与插件自身的问题

### 6.1 Paper live（详见 `live/LIVE_FINDINGS.md`）

- 小/中几何 end-to-end toggle ~15–16 ms（tick 调度主导）；shell64 17.4 ms、shell128 66.4 ms；shell128 一次 build+notify ~9 s；这些不是 engine compute。  
- **shell200 单一批次失败**：2 GB Paper 下 237,608 barrier 一次 notify → status FAILED（17.4 s last apply）；独立 2 GB 探针 OOM（23 s），4 GB 25.3 s 成功；kernel 2 GB 新进程探针成功 11.7 s；直接 `rebuildIndexFromMap` 0.75–0.92 s。→ 需要自适应重建/分批，不能假设“全量通知必成功”。  
- 冷启动：空 flat 224×320×224（16.06M 格）2.8–5.2 s；Jupiter 有内容世界 9.4M 是 8.5–10.7 s——世界内容/chunk 状态不同，不要混。  
- live 的墙钟/等待与 kernel 口径不同，不能直接除；但方向一致：shell128 拆/批量的大头来自 R0/大增量；shell200 单批更脆弱。

### 6.2 GC5 live

- 4 个活跃 sealer（4×1000 格房间）→ Spark tick p95 0.6 ms、max 4.0 ms；全部 blocked → 0.4/1.5 ms；TPS 20.0。  
- 说明 GC5 在小体积常规使用下**非常轻**；“每 20 tick 重扫 1000 格”的开销在 tick 尾部是可观测但不影响 TPS 的量级。Starbeam 在相同 1000 格场景（kernel box10）也比 naive 慢；所以在**小房间**里它也没有优势。  
- 仅 4 个 sealer、一个房间尺寸、短采样；JFR 采样不足；CPU 差分不可靠；不要把该 tick 差当成 GC5 的精确每次扫描时间。  

### 6.3 Northstar live

- 服务端可启动、20 TPS、sealer/车载电机/forceload 机制确认；但本轮未取得活跃扫描数据；Northstar 定量只用 kernel。  

---

## 7. 对 Starbeam 的具体建议（按优先级）

1. **先修“大增量”路径（最高优先）**：  
   - 当一次 diff 的 barrier 增加量/预计 A 增量很大时（如 shell200 的 237k barrier），不要走逐批 `applyChanges`；在应用前/后从更新后的星图 `rebuildIndexFromMap`（0.75–0.92 s），或按 chunk/页分批并限制单批候选 A；至少把 OOM 变成可预期的分块/降级。  
   - 目标：200³ 壳一次建成 ≤2 s（现 11–25 s，2 GB 可能 OOM）；内存峰值从“瞬时全量 A 分配”降到与 baseline 同级（~190 MB）。  
   - 在 Paper live 层：对超大 `notifyBlocksChanged` 自动分批/异步重建，并在 `status` 中把失败原因（lastFailure）暴露到 `/starbeam status`/日志（当前 live 只看到 `status=FAILED`，lastFailure 未打印）。  
2. **修/优化大群“拆根”O(|G|) 路径**：  
   - 单格/极少 A 删除命中根（或 D≥24 的影子列）时，避免立刻走 `tryFastReconnect` 的整群重定向；评估局部早停/局部重定根/更快页级算法；只有疑似分裂或候选大时才走完整 R0。  
   - 重新评估根选择策略（质心面心 vs 高编辑概率位置）；基准/文档同时给出“普通单格”和“拆根单格”两组数字。  
3. **修正对外/对内口径**：  
   - README/GUIDE 的“200³ 单格编辑 0.25–0.49 ms”只适用于非根/内部/角落/放置；`shell200` 顶面中心/拆根约 136 ms（+ restore 0.21 ms）。把这一边界写进 README/性能报告，避免读者按“任意 1 格都 0.25 ms”预期。  
   - 不要再说“全面快于模组/洪水”；改为分场景：小中房间/冷启动 naive 或模组更便宜；大体积编辑/批量/同分类跳过 Starbeam 有优势；模组超 cap 的毫秒是 abort 成本。  
4. **如果目标是小房间/低延迟**：考虑为小群提供更轻的路径（或直接建议小房间用 BFS）；在插件策略里按 A 规模分流（小群/小区域用轻量 rescan；大群才维护完整索引）；但当前引擎不是这样。  
5. **补齐实机**：Northstar 用 `forceload` 与 merge 顺序（见 notes）重新做一次活跃扫描；Ad Astra/beyond 需要各自服务端；实机对比要固定基线（同一 10³/16³/64³ 房间）与同一 tick 窗口，而不是混用我们的 GC5 4 sealer 与 kernel。  
6. **保留已有强项**：同分类批量替换跳过（0 engine）、多群/并拆群（dumbbell 2→1→2）、shell200 大批量编辑比 naive 快 2×，这些是真实且可复现的卖点；对外传播应聚焦这些 + 大体积/多群/API，而不是“所有场景最快”。

---

## 8. 有效与无效比较 / 局限（请与数字一起引用）

**有效**：
- 同 runner、同几何、同 workload 的绝对 compute 成本；Starbeam vs naive（二者 17/17 几何都能 sealed、无体积 cap）在 baseline/toggle/batch 的交叉；remove vs restore 分解；同分类跳过 vs 重烤 vs 重扫；baseline/idle/edit 分开看；batch 内 per-edit 摊销。  
- 模组在**cap 内且 sealed/completed** 的工况（如 GC5 box10、Northstar box12、beyond box12）与 Starbeam 的对比——但仍然只是单 sealer/整格近似的下界。

**无效/需标注**：
- 拿 GC5/Northstar/AdAstra/beyond 在超 cap 几何的低耗时当作“能处理同体积的成本”；它们是 abort/truncate，不是完成。  
- Ad Astra 的 `sealed=0` 不是“不密封”，它没有密封布尔。  
- 把 Starbeam shell* 的 `toggle_1` 当作 O(1 格) 成本（remove 是 O(|G|) R0）。  
- 用 dumbbell_plug 说模组并群更快（它们只扫源侧 892 格）。  
- `<5–10%` 的小差异：共租环境、小样本、JIT/GC 噪声（见 `summary.md` 的 range）；shell200 非 baseline 仅 1 个正式样本，shell128/64/box32 2 个，小几何 3 个。  
- 跨 JVM/GC 规则（G1 vs SerialGC）混数字；本轮 kernel 用 `-Xmx4g -XX:+UseSerialGC`、每 run 后 GC（否则 shell200 baseline 在 G1 下 2.5–3.8 s）。  
- 把 GC5 live 的 tick p95 0.6 vs 0.4 ms 当作精确扫描耗时（4 个 sealer、tick 组成复杂、短采样、JFR 不足）。  

**边界**：单机、单线程、整格二值、无世界/调度/网络/存档/GC 注册；单 sealer/vent；GC5 未做多 sealer 合并；Northstar 无 LargeFan extension；beyond 单 vent；Ad Astra 单 distributor；naive 是 padded-domain 近似且成本随 PAD 大小。实验在 15.7GB 本机存在共租（Paper/GC5/Forge/探针曾并行），正式复跑建议独占机器并固定 GC/堆。  

---

## 9. 证据索引

- Kernel：`results/kernel/KEY_FINDINGS.md`（精简）、`summary.md`（§0 全版 + 自动表）、`raw.csv`（62,962 行）、`summary.csv`（1,722 行）、`validation.csv`（162 行）、`matrix.csv`（636 组合）、`probes/`。  
- Live：`results/live/LIVE_FINDINGS.md`、`paper-live-run1.csv`、`paper-live-run1.log`、`gc5-live.log`、`gc5-spark-profile.sparkprofile`、`gc5-jfr-30s.jfr`、`northstar-live.log`、`live-setup.md`；`notes/live-setup.md`；`downloads/MANIFEST.md`。  
- 代码/定义：`harness/`、`harness/README.md`、`geometries/geometries.json`、`workloads/workloads.json`、`DESIGN.md`、`servers/paper-starbeam/bridge-src/`、`scripts/Shell200Probe.java`、`servers/forge-northstar/start-forge.ps1`。  
- 复跑：kernel `powershell -ExecutionPolicy Bypass -File harness\run.ps1`（约 3–4 分钟全矩阵；Windows PowerShell 5.1 需 Bypass）；Paper：启动 `servers/paper-starbeam` 后 RCON `sbbench run ...`（见 LIVE_FINDINGS）；GC5：`servers/fabric-gc5` 启动脚本/配方见 live-setup；Forge：`servers/forge-northstar/start-forge.ps1`。  

---

## 10. 第二轮补测（2026-12-20 19:0x）：触发时机 / 频率、阈值放松、正常 1 分钟 CPU

完整报告：[`cpu-minute-model.md`](cpu-minute-model.md)（模型 CSV：[`cpu-minute-model.csv`](cpu-minute-model.csv)）；数据：[`kernel-raised/`](kernel-raised/)（`KEY_FINDINGS.md`、`summary.md`、`cadence.csv`、`mincap/mincap_table.csv`）。要点：

- **正常交互锚点**：真实玻璃房 33.22 min / 2,048 次放置 → **61.7 edits/min、61.7 edit ticks/min**；Starbeam 实际 engine 6.60 ms/min（放置）/ 9.96 ms/min（全部 batch），主线程 sync 22.0 ms/min；正常小基地的算法 CPU 均 <~0.25% 单核。
- **触发时机/频率**：Starbeam/naive/beyond 编辑驱动（idle=0）；GC5 **60 次/分**（每 20 tick 全扫）；AdAstra **12 次/分**（每 100 tick）；Northstar **渐进 128 格/tick + 20 tick 冷却**，轮次/分 = box10 43、net4 29、box16 23、shell64 0.64、shell128 0.077、shell200 0.0198；周期型 idle 仍扫。
- **阈值**：`--caps relaxed`（模组 cap→8,000,000）与 `--caps minimal`（max(默认, N+4096)）；四模组 baseline 在 10 几何全部完成（AdAstra 仅 completed）。**AdAstra 8M 预分配**把 1000 格单扫从 ~1 ms 扭曲成 ~100 ms；模型用 minimal。**GC5 实际 jar 不能配置到 8M**（static final；`maxSealingPower` 死配置）；Northstar 实际配置已改 `blocksPerRpm=31250`（8M@256RPM）；AdAstra/beyond 有配置项未实机。**抬 cap 后任何漏气会淹到 cap 级**：GC5 35.6–71.4 s、AdAstra 20.8–45.9 s、beyond 29.4–72.5 s/次、Northstar 60k tick → raised 矩阵中模组 `toggle_1`/`batch_wall` 跳过（`skipped.csv`）。
- **正常 60 edits/min、sealed、minimal cap 的 CPU/min**：box10–box16 全员 ≤~0.25% 单核；shell64 — Starbeam **62 ms/min**、naive 45 ms/min、GC5 **6.3–19.0 s/min**、Northstar 57–87 ms/min（一轮 94 s）、AdAstra 1.15–4.46 s/min、beyond 5.2–15.0 s/min；**shell200** — Starbeam **1.23 s/min（2.05% 核）**、naive **9.83 s/min（16.4%）**、GC5 **36–71 核分钟**、AdAstra **4.2–9.2 核**、beyond **29–73 核**、Northstar 68–152 ms/min（一轮 **50.6 min**）。
- **Starbeam 敏感性**：正常建造 85% 放/15% 拆 = shell200 1.23 s/min；50/50 顶面 toggle = 4.07 s/min；全拆 = 8.14 s/min；补回 0.21 ms vs 拆根 135.6 ms 是两条路径，不能只报其一。**单次破墙/漏气**（shell200）：Starbeam 136 ms、naive 164 ms、GC5 36–71 s、AdAstra 21–46 s、beyond 29–73 s、Northstar leak 轮 ~50 min。
- **噪声**：raised 矩阵期间主机有其他负载，绝对值比原矩阵慢 2–4×（Starbeam box10 baseline 0.45→6.71 ms、shell200 747→3135 ms；GC5 shell200 60.5→71.4→minimal 35.6 s）；Starbeam/naive 模型用原 `results/kernel/`；模组用 minimal/探针范围；大几何 ±~2×。`cpu_model_inputs.csv` 的 linear 列是按 uniform baseline 算的；本报告与 CSV 已用 minimal 重算，naive 用 warm 成本（不是冷 baseline）。

> 本基准由 Starbeam 作者一侧的 AI 编码代理在其本机执行；不是独立第三方评测。所有原始 CSV/JFR/Spark profile 已保留，欢迎复跑/挑错。
