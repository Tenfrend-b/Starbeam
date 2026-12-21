# 触发时机 / 频率、阈值放松与“正常玩家 1 分钟”CPU 开销模型

> 2026-12-20 第二轮补测 · 紧接 [`summary.md`](summary.md) 与 [`kernel/KEY_FINDINGS.md`](kernel/KEY_FINDINGS.md)  
> 数据：`results/kernel-raised/`（uniform 8,000,000 与 minimal-cap baseline）、`cadence.csv`（1200 tick 实测 1 个正常分钟）、`results/kernel/`（原默认 cap 的 Starbeam/naive 基线）与真实玻璃房 33.2 分钟日志。  
> 机器 i5-1340P（12C/16T、15.7 GB）、Windows 11；kernel 仍是**纯 Java 算法核**，不是实机端到端。  
> 完整数据：[`cpu-minute-model.csv`](cpu-minute-model.csv)（36 行模型）、[`kernel-raised/`](kernel-raised/)、[`kernel-raised/summary.md`](kernel-raised/summary.md)、[`kernel-raised/KEY_FINDINGS.md`](kernel-raised/KEY_FINDINGS.md)、[`kernel-raised/mincap/mincap_table.csv`](kernel-raised/mincap/mincap_table.csv)、[`../notes/thresholds.md`](../notes/thresholds.md)。

## 0. 先看结论

1. **“正常玩家交互”已有一个实测锚点**：真实玻璃房建造 33.22 分钟、2,048 次 `BlockPlaceEvent` → **61.7 次/分钟、61.7 个编辑 tick/分钟（每 tick 至多 1 次）**；Starbeam 实际 engine **6.60 ms/min**（只看放置）/ **9.96 ms/min**（含全部 2,474 个 transition batch）；主线程同步 22.0 ms/min。**正常小基地里所有算法的 CPU 开销都远小于 1% 个核心；算法不是瓶颈。**
2. **在 60 次/分钟、正常建造（85% 放 / 15% 拆）的模型下**：小/中房间（box10/net4/box16）所有 runner 的 CPU/min 都低于约 **0.25% 单核**；差别只有几毫秒到几十毫秒每分钟。**Starbeam 在小房间没有 CPU 优势**（box10：Starbeam 0.82 ms/min vs naive 0.20；gC5 24–50、Northstar 35–66、AdAstra 9–20、beyond 40–97 ms/min）。
3. **到 shell64（23.8 万格）开始分化**：Starbeam 62 ms/min、naive 45 ms/min（naive 略低）；GC5 6.3–19.0 s/min、beyond 5.2–15.0 s/min、AdAstra 1.15–4.46 s/min——**它们为了“能完成同一体积”把 cap 提高后，单次全扫变成 0.1–0.37 s，每分钟的扫描 CPU 比 Starbeam 高 2–3 个数量级**；Northstar 只要 57–87 ms/min，但每轮要 **94 秒** 才更新结果。
4. **shell200（776 万格）**：Starbeam 正常建造 **1.23 s/min（2.05% 单核）**；naive **9.83 s/min（16.4%）**；GC5 **36–71 个核心小计**、AdAstra **4.2–9.2 个核心**、beyond **29–73 个核心**（每分钟 CPU 已超过 20 TPS 单核的全部 60 s）；Northstar 只要 68–152 ms/min，但一轮 **50.6 分钟**，完全不能满足 1 分钟内的交互反馈。  
5. **阈值必须“刚好够”而不是一律拉满**：把四个模组统一抬到 8,000,000 后，`baseline` 在全部 10 个几何上终于都能完成（`sealed/completed=1`），但 (a) **Ad Astra 把 cap 当预分配容量**：8M cap 让 1,000 格的 box10 单扫从 ~0.3 ms 变成 **84–119 ms**（unfair）；改用**最小比较 cap = max(默认, N+4096)** 后，box10 回到 ~0.8–1.7 ms、net4 ~0.3–1.4 ms、shell64 96 ms、shell128 2.45 s、shell200 20.8 s；(b) 模组在 cap 放大后，**任何漏气会淹没整个 cap 大小的外部空间**，GC5 ~36–71 s/次、AdAstra ~21–46 s、beyond ~29–73 s、Northstar ~3.5–7.7 s（60k ticks）；所以 raised 矩阵中模组的 `toggle_1`/`batch_wall`（带破洞）被跳过并记在 `skipped.csv`——这不是偷懒，是 cap 放大后的真实不可行。  
6. **触发时机**：Starbeam、naive、beyond 是**编辑驱动**（无编辑=0）；GC5 **固定 1 Hz 全量扫**；AdAstra **固定 5 s 全量洪泛**；Northstar **每 tick 128 格渐进扫 + 20 tick 冷却**（连续，轮次频率随体积下降）。周期型模组**即使玩家不动也在算**（idle=正常）；Starbeam/naive/beyond 空闲为 0。
7. **一次破墙（漏气）的代价（shell200，minimal cap）**：Starbeam 拆根约 **136 ms**（补回 0.21 ms）；naive 一次扫描 **164 ms**；GC5 一次 leak scan **36–71 s**；AdAstra **21–46 s**；beyond **29–73 s**；Northstar leak 一轮约 **50 分钟**。若洞未补，GC5 每秒、AdAstra 每 5 秒继续重扫 → CPU/min 更不可行。  
8. **所以**：本轮把“模组更便宜”的真相分成两层：**在它们 cap 内/小房间，确实便宜且 CPU 极低；把 cap 抬到能处理同一大体积后，它们要么 CPU 爆炸（GC5/AdAstra/beyond），要么结果过期（Northstar）**。Starbeam 的代价是 **大群拆根 O(|G|)** 和 **单大批量内存风险**；正常建造里的大部分是放置，Starbeam 的 1.23 s/min 是有效比较里最低的，但它不是“任何单格编辑都便宜”。

---

## 1. “正常玩家交互”的实测定义

来源：`starbeam/benchmarks/glass-house-placements.csv`、`glass-house-batches.csv`（真实 Jupiter 玻璃房建造；2,227 个 interior A 格、1,693 块玻璃；作者实测记录，不是本基准新跑）。

| 指标 | 实测值 |
|---|---:|
| 记录时间跨度 | 1,993 s = **33.22 min** |
| `BlockPlaceEvent`（最近 2,048 次） | **61.7 次/min**（1.03/s）；全部 2,048 次落在 **2,048 个不同 tick**，**每 edit tick 恰好 1 次** |
| 全部 transition batch | 2,474 次 / 33.22 min = **74.5 次/min** |
| 操作混合 | 2,116 次放置 vs ~384 次拆除/其他 transition → 约 **85% 放置 / 15% 拆/其他** |
| 活跃秒 | 792 / 1,993 = 39.7%；活跃秒内均值 2.59、p95 5、最大 7 次/秒；间隔中位 0.30 s、p95 2.10 s |
| Starbeam 实际 engine CPU | **6.60 ms/min**（2,048 次放置）/ **9.96 ms/min**（全部 batch 的 engine 合计） |
| Starbeam 主线程 event-sync | **22.0 ms/min**（含 diagnostics/tracker；生产应更低） |
| 相对 1 核 | engine 0.011–0.017%，sync 0.037% |

- 我们取**一个真实 60 s 窗口**（从 02:52:46.8 起：60 次放置、60 个编辑 tick、每 tick 1 次），存为 `workloads/normal-minute-ticks.txt`（1200 个 tick，60 个 1）；用于 cadence 实测。  
- 该“正常一分钟”平均每秒 1 次编辑；真实建造是突发的（39.7% 秒活跃、峰值 7 次/秒），本模型用**每分钟 60 次、60 个 edit tick** 的平均率，偏平稳；突发峰值可在同一 tick 合并（Starbeam/beyond 更省；naive 每次编辑 tick 重扫）；GC5/AdAstra/Northstar 的周期扫描**不受编辑次数影响**（除非漏气，见 §6）。  
- Starbeam 真实 33.2 分钟的 9.96 ms/min 比 kernel 模型（net4 3.8 ms/min 或 box16 1.05 ms/min）高约 3–10×；差异来自更大房间（2,227 vs 1k–4k）、真实插件事件路径、诊断与测量口径；**真实锚点是 6.6–10 ms/min，不是模型值**。  

---

## 2. 工作时机（什么时候算）与触发频率

### 2.1 触发规则

| 实现 | 何时触发判定 | 一分钟的触发次数（正常 60 edits/min） | 工作如何分摊 | 无编辑（idle）/无机器时 | 结果新鲜度（sealed 房间） |
|---|---|---:|---|---|---|
| **Starbeam** | **编辑驱动**：只有 barrier 分类改变才进引擎；同一 tick 的改动合并；外部 notify / 玩家事件后由 worker 应用 | **60 次/分**（=edit ticks；idle 0） | 每次 `applyChanges` 在该批编辑上；大群拆根会落到 O(\|G\|) 的 R0 | **0**（无编辑不扫） | 下一 tick / worker；查询 `PENDING` 直到 revision 前进 |
| **naive** | **编辑驱动**：有编辑的 tick 重扫整间 | **60 次/分**（idle 0） | 每次同步全量 BFS | **0** | 本 tick（扫描耗时就是延迟） |
| **GC5** | **周期**：`SealerManager.updateSealedBlocks()` 每 20 tick；只对 `hasEnergy && hasOxygen && !isBlocked` 的 sealer | **60 次/分**（=1200/20；idle 也 60） | **全部集中在一个 tick**（同步整块 BFS） | idle **同样 60 次**；只有无 sealer/无能量/无氧/被堵时 0 | ≤1 s 名义；但 raised 后单扫本身 0.1–71 s，**会超过周期** |
| **Northstar** | **连续渐进**：`processSeal` 每 tick 都调用；128 cells/tick；一轮完成后再等 20 tick | **轮次/分** = 1200/(`main_ticks`+20)：box10 **43**、net4 **29**、box16 **23**、shell64 **0.637**、shell128 **0.0767**、shell200 **0.0198** | 扫描轮内**每 tick 128 格**；扫描完成后 20 tick 空窗 | idle 仍持续扫描；0 转速/被堵才不扫 | = 一轮时间：**1.45 s / 2.15 s / 2.6 s / 94 s / 13.0 min / 50.6 min** |
| **Ad Astra** | **周期**：`distributionRefreshRate=100` tick（5 s）一次 FloodFill3D | **12 次/分**（idle 也 12） | **全部集中在一个 tick** | idle **同样 12 次** | ≤5 s 名义；单扫 0.1–46 s 时实际更长 |
| **beyond-oxygen** | **脏驱动**：玩家/邻居改变（任何方块改动）→ mark dirty；**下一 tick** bake | **60 次/分**（每 edit tick 一次；同一 tick 多次合并） | 一次同步整间 BFS bake | **0**（不 dirty 不烤） | 下一 tick；bake 本身 0.09–73 s |
| **OxygenSystem（插件）** | 手动/激活 + 边界破坏触发 | 未纳入本轮 kernel | 同步 BFS | 0 | — |

> “触发次数”与“工作量”要分开：Northstar 每分钟 43 轮但每轮只扫 8 tick（box10），工作量小；GC5 每分钟 60 次但每次 1000 格；两者不能只比次数。  
> 周期型的共同点：**玩家不动也照扫**；事件型的共同点：**无编辑=0**，编辑率决定 CPU。  

### 2.2 Cadence 实测（1200 tick = 1 个正常分钟；60 个编辑 tick；interior 邻源格翻转，保持密封）

文件：[`kernel-raised/cadence.csv`](kernel-raised/cadence.csv)、[`cadence_ticks.csv`](kernel-raised/cadence_ticks.csv)。这一轮在**同一 JVM、relaxed 8M cap** 下依次跑各 engine/几何，用于计数/工作时机；早期几何有 JIT/共享开销，**per-call 绝对值以 §4 的隔离 JVM baseline 为准**。

| 实现 | 几何 | rounds/calls | 有 compute 的 tick 数 | 工作 tick 模式（实测） | 该分钟总 compute（共享 JVM 观测） | 每轮/每次 ms | 最大 tick ms | 备注 |
|---|---|---:|---:|---|---:|---:|---:|---|
| Starbeam | box10 | 60 | 60 | `edit-ticks-only`（与编辑 tick 完全一致，first=387） | 28.1 | 0.468 | 17.4 | 首轮 JIT 冷；net4 8.3 / box16 5.8 / shell64 12.2 ms（后三者更接近暖机） |
| Starbeam | net4 / box16 / shell64 | 60 | 60 | 同上 | 8.3 / 5.8 / 12.2 | 0.139 / 0.097 / 0.203 | 0.43 / 0.42 / 1.36 | 内部邻源格翻转；shell64 比 box10 还便宜 |
| GC5 | box10 / net4 / box16 / shell64 | 60 | 60 | **every 20 ticks（0,20,…,1180）** | 49.6 / 135.8 / 122.2 / **18,985** | 0.83 / 2.26 / 2.04 / **316.4** | 4.7 / 6.2 / 11.4 / **412.5** | 60 次/分；单 tick 全部完成；shell64 单次 0.1–0.4 s |
| Northstar | box10 | **43** | 387 | 每轮 9 个连续 tick + ~19 空窗；`progressive` | 65.9 | 1.53/轮 | 3.85 | 43 轮完成，covered=999 |
| Northstar | net4 | **29** | 667 | 每轮 23 tick + 空窗 | 77.6 | 2.67/轮 | 2.17 | 29 轮 |
| Northstar | box16 | **23** | 763 | 每轮 33 tick + 空窗 | 55.8 | 2.43/轮 | 1.46 | 23 轮 + 1 轮进行中（covered=592） |
| Northstar | shell64 | **0** | **1200** | **每 tick（0..1199）连续**，无空窗 | 56.6 | —（未完成） | 1.52 | 一分钟只覆盖 **158,910 / 238,328** 格（约 2/3），**没有 sealed 判定** |
| AdAstra | box10 / net4 / box16 / shell64 | 12 | 12 | **every 100 ticks（0,100,…,1100）** | 3,468 / 2,169 / 2,092 / 4,948 | 289 / 181 / 174 / 412 | 306 / 333 / 286 / 490 | **uniform 8M cap**：小房间也 ~100–300 ms/次（预分配） |
| beyond | box10 / net4 / box16 / shell64 | 60 | 60 | **edit ticks + 1**（延迟一 tick；first=388） | 96.8 / 39.7 / 57.1 / 5,188 | 1.61 / 0.66 / 0.95 / 86.5 | 3.32 / 0.92 / 10.0 / 268.5 | 每次 edit 触发一次完整 bake；box10 首轮 JIT 冷 |
| naive | box10 / net4 / box16 / shell64 | 60 | 60 | `edit-ticks-only`（first=387） | 4.47 / 4.60 / 1.02 / 52.5 | 0.074 / 0.077 / 0.017 / 0.875 | 0.127 / 0.134 / 0.119 / 2.01 | 共享 JVM/JIT 使 box10/net4 偏大；模型用原隔离 raw 的 warm 0.0034/0.010/0.012 ms |

**工作时机读法**：  
- `box10` 的 60 次编辑在 tick 387…1182 之间（非等间隔；真实编辑节奏）；Starbeam/naive 恰好在这 60 个 tick 工作；beyond 晚 1 tick；GC5 无视编辑，固定每 20 tick；AdAstra 固定每 100 tick；Northstar 在 box10 上 43 轮、约 1.4 s 一轮。  
- **Northstar 的轮次频率是体积的函数**：体积越大，轮次越少；shell64 一轮 94 s，1 分钟连一轮都完不成；shell200 一轮 50.6 min。  
- **GC5/AdAstra 的每次工作都集中在一个 tick**：shell64 上 GC5 单次 0.10–0.32 s、AdAstra 0.10–0.37 s，若在主线程同步执行，**单 tick 就超过 50 ms**；即使 CPU/min 看起来只占 10–30%，TPS 也会被单次尖峰打穿。Northstar 每 tick 约 0.06–0.17 ms，不会打穿单个 tick，但结果很旧。  

---

## 3. 阈值放松：默认 cap → uniform 8M → minimal cap

### 3.1 做了什么

- 新增 `--caps relaxed`：**仅**把四个模组端口的体积上限设为 **8,000,000**（覆盖 shell200 的 7,762,392 格）；Starbeam/naive 不变；Northstar 仍 **128 dequeued cells/tick**、max 4096 checks/tick、`checkDelay=20`，只提高 `maximumSealed`。  
- 新增 `--caps minimal`：**每个几何**用 `cap = max(默认 cap, N + 4096)`，只跑 baseline；用于“刚好够比较”的成本，避免统一 8M 对 AdAstra 造成的预分配扭曲。  
- 结果：`results/kernel-raised/`（uniform 8M 的 baseline/idle/同分类/plug + cadence）、`results/kernel-raised/mincap/`（minimal baseline）。  
- **全部四个模组在两种放松下 baseline 都能在 10 个几何上完成**（GC5/Northstar/beyond `sealed=1`；Ad Astra `completed=1`，仍无 sealed 布尔）。默认 cap 的原始结果保留在 `results/kernel/` 作对照。  
- Starbeam/naive 的 `kernel-raised` 结果受本轮主机负载/JIT 影响明显偏慢（Starbeam shell200 baseline 3.1 s vs 原始 0.75 s），所以 **Starbeam/naive 的模型使用原 `results/kernel/` 的隔离结果**；模组的“刚好够”成本用 `mincap`；另外给出 uniform 8M / 早先探针的实测范围。  

### 3.2 为什么“刚好够”的 cap 很重要：Ad Astra 把 limit 当预分配大小

`AdAstraRunner` 按上游行为：`new LongLinkedOpenHashSet(limit)`、`new LongArrayFIFOQueue(limit)`——**limit 既是截断阈值，也是初始容量**。统一 8M 让 1,000 格的房间每次先分配/零化 8M 容量：

| 几何 | 默认/最小 cap | uniform 8M（baseline） | minimal cap（baseline） |
|---|---:|---:|---:|
| box10（1,000） | 6,000 | **84–119 ms** | 0.78–24.8 ms（W=0 首次 24.8；small 0.78–1.69 为暖机/重复） |
| net4（2,880） | 6,904 | **80.5–171.0 ms** | 0.27–1.38 ms |
| box16（4,096） | 8,192 | **112.6–116.2 ms** | 0.72–3.16 ms |
| shell64（238,328） | 242,424 | 355–389 ms | **96.2 ms** |
| shell128（2,000,376） | 2,004,472 | 5.16–6.92 s | **2.45 s** |
| shell200（7,762,392） | 7,766,488 | 45.9 s | **20.8 s**（与 8M 同一量级；负载波动大） |

→ 对小/中房间，用 8M 报 AdAstra 的“正常 CPU”会高估 ~100×；**模型用 minimal cap**。对 GC5/Northstar/beyond，cap 不作为分配大小，minimal 与 8M 的单次成本同量级（差异主要来自本轮负载/JIT；见 `mincap` 与 `raised` 的 range）。这也是一条直接给模组开发者的建议：**别把“允许扫描的体积上限”当集合初始容量**；按实际需要动态扩容。

### 3.3 漏气：抬 cap 后模组的最大风险

在默认 cap 下，模组把一个洞的 BFS 截断在 1024/4096/6000/2048 格（失败得很快）；**抬到 8M 后，一旦房间不密封，BFS 会一路淹到 cap 大小的外部空间**。实测一轮 leak：

| 实现 | shell64 一次 leak scan/bake | shell128 | shell200 | 说明 |
|---|---:|---:|---:|---|
| Starbeam | 拆根 6.2 ms（补回 0.12 ms） | 38.3 ms（0.14 ms） | 135.6 ms（0.21 ms） | O(\|G\|) R0；补回很便宜 |
| naive | 0.75 ms | 15.7 ms | 164 ms | 有界 PAD 近似 |
| GC5 | 105–316 ms | 4.0–10.2 s | **35.6–71.4 s** | 每 1 s 一次；洞不补就持续重扫 |
| Northstar | ~0.09–0.14 s CPU / 1.9k tick / **~95 s 墙钟**（minimal cap 242k；8M cap 时 ~3.5 s / 60k tick / 50 min） | ~0.74–1.55 s CPU / 15.7k tick / **~13 min 墙钟**（minimal cap 2.0M；8M 时 ~3.5 s / 50 min） | **3.5–7.7 s CPU / 60k tick ≈ 50.6 min 墙钟** | 128 cells/tick；leak 轮等不到 1 分钟内的 verdict；未单独跑 leak 轮，按 cap/128 tick 推出 |
| AdAstra | 96–372 ms | 2.45–6.0 s | **21–46 s** | 每 5 s 一次 |
| beyond | 88–250 ms | 3.3–8.7 s | **29–73 s** | 下一次 dirty bake |

- 因此 `toggle_1`（每 tick 拆/补顶面）与 `batch_wall`（一次拆 K 个顶面）在 raised 矩阵里**对四个模组全部跳过**（`skipped.csv`；原因写入说明）：不是不想跑，而是在 shell200 上一个 leak 就是 36–73 s 的单次洪水（shell64 上也是 0.1–0.4 s/次）；Starbeam/naive 的有界/增量路径仍跑完。  
- 这解释了为什么“正常玩家交互”如果包含**拆墙/开洞**，抬 cap 后的模组可能比默认 cap 更糟：默认 cap 至少“快速失败”，抬 cap 后用 CPU 换一个仍然 leak 的结果（GC5/AdAstra/beyond）。  
- Northstar 的情况不同：它不会在 1 分钟内淹完，但会在 **约 50 分钟**里持续扫；CPU/min 看起来低，却完全失去实时性。  

### 3.4 真实模组侧的可调项与现状（不是 kernel 端口）

详见 [`notes/thresholds.md`](../notes/thresholds.md)；要点：

| 模组 | 默认生效 cap | 真实可调性 | 本轮实际改动 |
|---|---|---|---|
| GC5 5.0.0-prealpha+733 | 单 sealer **1024**；同空间合并 = 1024×sealer 数 | `maxSealingPower` 是**死配置**；`MAX_SEALER_VOLUME` 是 `static final`；要 8M 需改源码重建（或 ~7,579 个 sealer 合并，不现实） | **未改实际 GC5 jar**；只有 kernel 端口 relaxed/minimal；live 仍默认 cap |
| Northstar Redux 0.6.6 | `16×\|speed\|`；256 RPM→4096 | `blocksPerRpm` 可配；`world/serverconfig/northstar-server.toml` | 已把 `blocksPerRpm` 改 **31250**（256 RPM→8,000,000；备份 `.bak-before-8m-20261220`）；`baseCheckBlocksPerTick` 仍 128 → 8M 轮 ~62,500 ticks≈52 min；要快需同时抬 baseCheck/maxChecked（吞吐语义改变，未改） |
| Ad Astra 1.16.26 | **6000** | `config/ad_astra.jsonc` → `maxDistributionBlocks`（int 无范围校验）；`distributionRefreshRate=100` | 未启动 NeoForge；未改实际配置；kernel 用 minimal/uniform 8M |
| beyond-oxygen 0.12.6 | `LIMIT=max(2048, ventRange)` = 2048 | `config/beyond_oxygen-common.toml` → `ventRange`（需 8000001 才能让恰好 8M 格通过；我们 7.76M 用 8000000 够） | 未实机；kernel 用 minimal/uniform 8M |

> **口径声明**：`results/kernel-raised/` 是**算法端口**的阈值放松，不是四个已发布模组 jar 的实机重跑。真实 GC5 不能靠配置到 8M；真实 Northstar 只改了配置值，没有重跑活跃测量。下一轮若要做实机，应分别重建/配置，并记录配置改动对吞吐语义的影响。  

---

## 4. 单次调用成本（minimal cap；隔离 JVM 基线 + 早先探针范围）

单位 ms。Starbeam/naive 用原始 `results/kernel/summary.csv`（baseline 中位；`range` 见原表）；模组用 `mincap`/`raised`/scratch 的实测范围。**本轮主机在 18:40 后明显变慢（同一 Starbeam baseline 从 0.52→4–9 ms），所以大几何用范围、不要用单点；结论只依赖数量级。**

| 几何（N） | Starbeam baseline（原） | naive baseline（原） | GC5 minimal | Northstar minimal（per round） | AdAstra minimal | beyond minimal |
|---|---:|---:|---:|---:|---:|---:|
| box10（1,000） | 0.45–0.52 | 0.026–0.039 | 0.4–0.8 | 0.82–1.53 | 0.78–1.69 | 0.73–1.61 |
| net4（2,880） | 1.37–1.92 | 0.017–0.024 | 0.48–2.3 | 0.91–2.67 | 0.27–1.38 | 0.66–1.38 |
| box16（4,096） | 1.57–1.94 | 0.015–0.033 | 1.6–2.0 | 2.4–3.27 | 0.72–3.16 | 0.84–2.1 |
| shell64（238,328） | 18.7–109（中位 64） | 0.77–0.84 | 105–316 | 89–136 | 96–372 | 88–250 |
| shell128（2,000,376） | 162–174 | 16.4–17.6 | **4,016–10,207** | 742–1,545 | **1,892–2,452** | **3,294–8,682** |
| shell200（7,762,392） | 722–773 | 160.6–163.4 | **35,624–71,376** | 3,459–7,674 | **20,829–45,934** | **29,371–72,522** |

- Starbeam 的 baseline 是建 A/群/树索引（A=全部 interior），不是一次 BFS；naive baseline 是单源 BFS；两者不是同一输出。  
- GC5/AdAstra/beyond 的**单次完整扫描**在 shell128 已到 2–10 s、shell200 到 21–72 s；Northstar 因为 128 格/tick 把一个扫描摊到 1.5 万–6 万 tick，单轮 0.74–7.67 s，CPU 被摊薄但**延迟极长**。  
- 对比默认 cap 的“低耗时”（例：GC5 shell200 0.075 ms、AdAstra 0.57 ms、beyond 0.12 ms）是 abort/truncate 成本，不是单次完整判定成本。  

**Starbeam 自身拆/补（原始 toggle raw 中位，ms）**：

| 几何 | 拆 1 格（remove） | 补 1 格（restore/add） |
|---|---:|---:|
| box10 | 0.0056 | 0.0151 |
| net4 | 0.0187 | 0.0711 |
| box16 | 0.0063 | 0.0194 |
| shell64 | **6.226** | 0.122 |
| shell128 | **38.27** | 0.136 |
| shell200 | **135.60** | 0.206 |

（大群拆根 O(\|G\|) 的 R0；补回只是小树/合并。`edit_cost_decomposition.csv` 有 mean/min/max。）

---

## 5. “正常玩家 1 分钟”CPU 开销模型

### 5.1 公式与假设

- 观测窗口 1 min = **1200 ticks**，1 个玩家、1 个活跃区域/sealer/vent/分发器；正常 **60 edits/min，60 个 edit tick，每 tick 1 次**；真实建造混合取 **85% 放置 / 15% 拆/其他**。  
- `CPU_min = Σ 每分钟调用次数 × 单次成本`；单位 ms/min；`% of 1 core = CPU_min / 60,000 ms/min × 100%`。超过 60,000 ms/min 表示该算法单独已超过一整个核心的 1 分钟容量；单次 >50 ms 表示若同步在主线程执行，单 tick 超过 20 TPS 的 50 ms 预算。  
- **Starbeam**：`60 × (0.85 × c_restore + 0.15 × c_remove)`；50/50 顶面 toggle 与全拆/全放作为敏感性另列。  
- **naive**：`60 × c_scan`（每次编辑 tick 重扫）；用隔离 JVM 的 warm per-scan（原 `toggle_1` raw 中位：box10 0.0034 ms 等）。`baseline` 的 0.026–0.039 ms 是冷启动/JIT 成本；`cpu_model_inputs.csv` 的 naive 线性列用的是 baseline（偏大），本报告用 warm 值。cadence 的 naive 总量也受首跑 JIT 影响（box10 4.47 ms/min vs 模型 0.2 ms/min），仅作经验上界。  
- **GC5**：`60 × c_scan`（每 20 tick 扫一次；与编辑无关）；idle 同值。  
- **Northstar**：`rounds/min × c_round`；`rounds/min = 1200/(main_ticks+20)`；实测前三个几何用 cadence 的 43/29/23 轮；shell64+ 用 0.637/0.0767/0.0198；`c_round` 用 minimal baseline 范围；**latency = (main_ticks+20)/20 s**。  
- **AdAstra**：`12 × c_scan`；idle 同值；用 minimal cap（非 8M）避免预分配偏差。  
- **beyond**：`60 × c_bake`；每次 edit tick 一次，下一 tick 执行；idle 0。  
- **正常模型假设房间始终密封**（没有破洞）。一次破墙/漏气的成本见 §6；如果玩家在 1 分钟内拆墙，周期型模组的成本可能远高于此表。  
- 单次成本取 measured 范围（见 §4）；表中 CPU 范围是**低–高**，不是置信区间；主机共租、JIT/GC 波动使大几何范围可达 2×。  
- **不是** 实机端到端：不含 vanilla tick、world 读写、事件系统、网络、GC 注册；但 Starbeam 的真实玻璃房锚点（§1）可作为实机量级交叉检查。  

### 5.2 结果表（sealed，正常 60 edits/min；Starbeam 85/15；mods minimal cap）

（完整 36 行 CSV：[`cpu-minute-model.csv`](cpu-minute-model.csv)，含每次成本、调用次数、% 单核、延迟。）

| 几何 | runner | 调用/分 | CPU ms/min | 占 1 核 | 新鲜度/延迟 |
|---|---|---:|---:|---:|---|
| **box10** | Starbeam | 60 | **0.8** | 0.0014% | 下一 tick/worker |
| | naive | 60 | **0.2** | 0.0003% | <1 tick |
| | GC5 | 60 | 24–50 | 0.04–0.08% | ≤1 s |
| | Northstar | 43 | 35–66 | 0.06–0.11% | 1.45 s/轮 |
| | AdAstra | 12 | 9–20 | 0.015–0.033% | ≤5 s |
| | beyond | 60 | 40–97 | 0.07–0.16% | 下一 tick |
| **net4** | Starbeam | 60 | **3.8** | 0.006% | 下一 tick |
| | naive | 60 | **0.6** | 0.001% | <1 tick |
| | GC5 | 60 | 30–136 | 0.05–0.23% | ≤1 s |
| | Northstar | 29 | 26–77 | 0.04–0.13% | 2.15 s/轮 |
| | AdAstra | 12 | 12–17 | 0.02–0.03% | ≤5 s |
| | beyond | 60 | 40–77 | 0.07–0.13% | 下一 tick |
| **box16** | Starbeam | 60 | **1.1** | 0.002% | 下一 tick |
| | naive | 60 | **0.7** | 0.001% | <1 tick |
| | GC5 | 60 | 97–122 | 0.16–0.20% | ≤1 s |
| | Northstar | 23 | 56–75 | 0.09–0.13% | 2.6 s/轮 |
| | AdAstra | 12 | 9–20 | 0.015–0.033% | ≤5 s |
| | beyond | 60 | 56–107 | 0.09–0.18% | 下一 tick |
| **shell64** | Starbeam | 60 | **62.3** | 0.10% | 下一 tick；拆根 6.2 ms |
| | naive | 60 | **45.2** | 0.075% | <1 tick（0.75 ms） |
| | GC5 | 60 | **6,300–18,985** | 10.5–31.6% | 单扫 0.1–0.32 s（>50 ms tick） |
| | Northstar | 0.637 | 57–87 | 0.095–0.145% | **94 s/轮** |
| | AdAstra | 12 | **1,150–4,460** | 1.9–7.4% | 单扫 0.10–0.37 s |
| | beyond | 60 | **5,188–14,972** | 8.6–25.0% | 单 bake 0.09–0.25 s |
| **shell128** | Starbeam | 60 | **351** | 0.59% | 下一 tick；拆根 38.3 ms |
| | naive | 60 | **939** | 1.57% | 扫描 15.7 ms |
| | GC5 | 60 | **241,000–612,000** | **4.0–10.2 核** | 单扫 4–10 s |
| | Northstar | 0.0767 | 57–119 | 0.095–0.20% | **13.0 min/轮** |
| | AdAstra | 12 | **22,700–29,400** | 0.38–0.49 核 | 单扫 2.5–6 s |
| | beyond | 60 | **197,600–521,000** | **3.3–8.7 核** | 单 bake 3.3–8.7 s |
| **shell200** | Starbeam | 60 | **1,231** | **2.05%** | 下一 tick；拆根 135.6 ms |
| | naive | 60 | **9,828** | **16.4%** | 扫描 164 ms（>50 ms tick） |
| | GC5 | 60 | **2,136,000–4,283,000** | **36–71 核** | 单扫 36–71 s |
| | Northstar | 0.0198 | 68–152 | 0.11–0.25% | **50.6 min/轮** |
| | AdAstra | 12 | **250,000–551,000** | **4.2–9.2 核** | 单扫 21–46 s |
| | beyond | 60 | **1,762,000–4,351,000** | **29–73 核** | 单 bake 29–73 s |

> 表中“核”= 该算法自己的总 CPU 时间相当于多少个整核的 1 分钟；>1 表示单线程 20 TPS 不可能持续（若不是所有工作都在 server thread，还会挤占其他线程/CPU）。GC5/AdAstra/beyond 每次扫描全部集中在一个 tick，shell64 起单次 >50 ms，**峰值 tick 会直接掉 TPS**；Northstar 单 tick 小、不炸 tick，但结果延迟到 1.4 s–50.6 min。  

### 5.3 真实玻璃房 1 分钟（实测锚点，不依赖模型）

| 项 | 实测（33.22 min 平均/折算 1 min） |
|---|---:|
| Starbeam engine（2,048 placements） | 219.17 ms / 33.22 min → **6.60 ms/min**（0.011% 核） |
| Starbeam engine（全部 2,474 transition batches） | 330.8 ms / 33.22 → **9.96 ms/min**（0.017%） |
| 主线程 sync（含 diagnostics/tracker） | 731.25 ms / 33.22 → **22.02 ms/min**（0.037%） |
| 每 batch engine（全部） | mean 0.134 ms、median 0.0845 ms；引擎 p50/p95/p99/max 见 `starbeam/benchmarks/README.md` |

→ 对**真实的小基地正常交互**，Starbeam 的算法 CPU 约 **0.01–0.04% 单核**；同规模模型下 GC5/Northstar/AdAstra/beyond 也只有 **几 ms 到 ~100 ms/min**（≤0.2% 核）。**任何算法在这里都不是性能问题。** 争论只在“大体积/多群/高编辑率”时才有意义。  

### 5.4 Starbeam 的敏感性：正常建造 vs 顶面 toggle vs 全拆

| 几何 | 85/15 正常（ms/min） | 50/50 顶面 toggle（ms/min） | 全拆（ms/min） | 全放（ms/min） |
|---|---:|---:|---:|---:|
| box10 | 0.82 | 0.62 | 0.34 | 0.91 |
| net4 | 3.79 | 2.69 | 1.12 | 4.26 |
| box16 | 1.05 | 0.77 | 0.38 | 1.16 |
| shell64 | 62.3 | 190.5 | 373.6 | 7.34 |
| shell128 | 351 | 1,152 | 2,296 | 8.16 |
| shell200 | **1,231** | **4,074** | **8,136** | 12.3 |

- 正常建造（放置为主）时，大房间的新增/补回很便宜，Starbeam 1.23 s/min；一旦经常拆到**群根/顶面中心**，shell200 每分钟可到 8.1 s（全拆）——这正好与 `toggle_1` 的 1.41 s/20 次（半拆半补）一致。  
- **不能只报 “0.21 ms 的补回” 或 “136 ms 的拆根” 之一**；两者是同一算法的不同操作路径，正常建造与拆墙的比例决定实际 CPU。  
- naive 全量重扫不受拆/补位置影响；shell200 1 分钟 60 次 = 9.83 s；在顶层拆/补的混合下，Starbeam 介于 12 ms（全放）和 8.1 s（全拆）之间；normal 85/15 时 Starbeam 1.23 s 明显低于 naive 9.83 s（约 8×）。  

---

## 6. 一次破墙/漏气对“正常 1 分钟”的影响

上面 §5 假设房间始终密封。正常建造 15% 的拆除中只要有一个是顶面/承重屏障并让房间**漏气**，周期型模组的成本就转成 §3.3 的 cap 洪水：

| shell200（minimal cap） | 一次破墙/ leak 的成本 | 若破洞保持/后续扫描 |
|---|---:|---|
| Starbeam（拆根） | **136 ms**（补回 0.21 ms） | 只拆那一次；补回便宜 |
| naive | **164 ms**（一次扫描） | 后续每个 edit tick 再 164 ms；60 次/分 → 9.83 s/min |
| GC5 | **36–71 s** / 次 | 每 1 s 再扫 → 约 36–71 核分钟（实际不可维持） |
| Northstar | leak 轮约 **50 min**（60k ticks）/ 3.5–7.7 s CPU | 连续 128 格/tick；1 分钟内无 leak 结论 |
| AdAstra | **21–46 s** / 次 | 每 5 s 再 FloodFill → 约 4–9 核分钟 |
| beyond | **29–73 s** / 次 | 下一次 dirty bake → 同量级；若持续改动，每 edit tick 一次 |

- 这就是 `kernel-raised` 把模组的 `toggle_1` / `batch_wall` 全部跳过并记录在 `skipped.csv` 的原因：**抬 cap 后，带洞比较项对 GC5/AdAstra/beyond 不可行；对 Northstar 则是 60k-tick 轮次不可在当前预算内完成**。  
- 如果按“正常玩家一分钟内 15% 的拆/其他”直接线性外推，会把模组的 leak 成本算得极高；更准确的说法是：**只要一分钟内发生一次导致未密封的拆除，GC5/AdAstra/beyond 在 shell64+ 就不能在 1 分钟预算内保持 20 TPS；Northstar 在 shell64+ 不能在该分钟内给出新结论**。Starbeam 136 ms / naive 164 ms 是唯一能在秒级内消化的（但 Starbeam 是 worker，naive 若是主线程 164 ms 也会掉 tick）。  

---

## 7. 怎么读这些数字（给作者/读者的结论）

- **“触发频率”不能只看次数**：GC5 60 次/分 × 1000 格 = 6 万格/分，成本 25–50 ms/min；Northstar 43 轮/分 × 1000 格 = 4.3 万格/分，成本 35–66 ms/min；两者差不多。但 Northstar 到 238k 时降到 0.64 轮/分（94 s 延迟），GC5 仍是 60 次/分，单次 0.1–0.32 s → 10–32% 核。**频率 × 单次成本 × 体积** 才是 CPU。  
- **小房间没有赢家/也是全员低负载**：box10–box16 所有算法 CPU/min <~0.25% 核；Starbeam 0.8–1.1 ms/min、naive 0.2–0.7 ms/min 最低；GC5 24–122 ms/min；Northstar 35–75 ms/min；AdAstra 9–20 ms/min；beyond 40–107 ms/min。真实玻璃房 Starbeam 6.6–10 ms/min。**如果只玩小基地，性能不是选型理由。**  
- **大房间（shell64+）且 cap 抬到能完成判定后**：  
  - **GC5/AdAstra/beyond**：完整 BFS/烘焙的常数太大（对象/HashSet/Boxed Pos、每 tick 或每 5 s 重做），到 shell64 每分钟已需数秒到十几秒 CPU、且单 tick 超 50 ms；shell128/200 完全不可行（多个整核分钟）。  
  - **Northstar**：CPU/min 低（因为它很慢），但 shell64 一轮 94 s、shell128 13 min、shell200 50.6 min；**不是低 CPU 的赢家，而是低吞吐/高延迟**。  
  - **naive**：在 shell64 仍最低（45 ms/min vs Starbeam 62 ms/min），shell128 939 ms vs Starbeam 351 ms，shell200 9.83 s vs Starbeam 1.23 s；它赢在“任何单格都同价、无 R0、无批量风险”，但 shell200 每次 164 ms 同步会掉 tick。  
  - **Starbeam**：正常建造（85/15）在 shell128/200 是“能保持当前结果”的算法里 CPU/min 最低的（0.35/1.23 s/min）；但它对**拆根**（136 ms）与**单大批量加 23.7 万 barrier**（2 GB 风险、11–25 s）仍然差；补丁应优先修这两条。  
- **口径**：所有模组 raised 数字是**纯 Java 端口**、整格近似；**默认玩法 cap** 下它们根本不做同体积完整判定。Northstar 的 `completed`/`sealed` 在 raised shell200 已通过（visited=7,762,392、limit=8M），但耗 60k tick；Ad Astra 始终没有密封布尔，不能把 `completed=1` 当“密封”。  
- **CPU/min 是理论模型**，不是 live 端到端测量；真实 Paper/GC5 实机只给了小房间（GC5 4×10³）与 Starbeam 玻璃房/插件端到端。模型最可靠的是数量级和“是否超过 1 核/50 ms tick”的判断，别把 2× 的主机波动当算法差异。  

---

## 8. 建议（接上一轮）

1. **阈值不要一律拉到 8M**：按“刚好够本房间”的 cap（N+余量）做对比；AdAstra 尤其不要把 cap 当预分配容量（改成按实际需要扩容；或至少按房间规模设 cap）。  
2. **暴露 cap 与延迟的耦合**：Northstar 抬 cap 而不抬 `baseCheckBlocksPerTick` → 一轮 50 min；若抬 per-tick 预算 → CPU/min 上升但延迟下降；应清楚标出“CPU/延迟/新鲜度”三角。  
3. **GC5/AdAstra/beyond 在大体积/leak 上不适合与 Starbeam 做“可完成同体积”的公平比较**：它们的 cap 内玩法成本低是事实；抬 cap 后 shell64+ 的完整扫描/烘焙成本（0.1–72 s/次）和 leak 洪水是不可接受的。若面向大基地，建议改用限制/分区/增量；否则保持小 cap。  
4. **Starbeam**：① 单大批次自适应重建（避免 2 GB OOM/11–25 s）；② 大群拆根 R0 优化；③ 公开材料同时给 normal 85/15 与 toggle 50/50、全拆/全放，避免“0.2 ms 万能”。  
5. **下一步实机**：Northstar 已把 `blocksPerRpm` 设 31250；若要 live 比大房间，还需设 `baseCheckBlocksPerTick`/`maxCheckedBlocksPerTick`（例如 4096/8192）、提高堆并记录；GC5 实际 jar 无法配置到 8M（需重建）；Ad Astra/beyond 需各自服务端。  

---

## 9. 文件与复跑

| 文件 | 内容 |
|---|---|
| [`cpu-minute-model.csv`](cpu-minute-model.csv) | 36 行模型：每 geometry/engine 的调用数、每次成本 low/high、CPU ms/min、% 单核、延迟 |
| [`kernel-raised/summary.md`](kernel-raised/summary.md) | raised 8M 全部表 + cadence 表 + 说明（自动生成） |
| [`kernel-raised/KEY_FINDINGS.md`](kernel-raised/KEY_FINDINGS.md) | agent 精简发现（含 cap 语义、raised 跳过、cadence、CPU 输入；其 §6 的 Northstar shell128/200 两行有换算笔误，应取本报告 §5.2 的 57–119 / 68–152 ms/min） |
| [`kernel-raised/mincap/mincap_table.csv`](kernel-raised/mincap/mincap_table.csv) / [`mincap/README.md`](kernel-raised/mincap/README.md) | minimal cap baseline（四模组 × 6 几何；小几何 warm、大几何 cold 单次）+ 说明 |
| [`kernel-raised/cadence.csv`](kernel-raised/cadence.csv) / `cadence_ticks.csv` | 1200 tick 正常分钟（60 edits）实测工作模式；含每 tick compute |
| [`kernel-raised/cpu_model_inputs.csv`](kernel-raised/cpu_model_inputs.csv) / `edit_cost_decomposition.csv` | 自动导出的 per-call/频率输入；Starbeam/naive 拆/补成本 |
| [`kernel-raised/skipped.csv`](kernel-raised/skipped.csv) | 被跳过的 raised 组合及原因（模组 leak 洪水） |
| [`../workloads/normal-minute-ticks.txt`](../workloads/normal-minute-ticks.txt) | 真实玻璃房 60 s 编辑 tick 轨迹（1200 个 0/1，60 个 1） |
| [`../notes/thresholds.md`](../notes/thresholds.md) | 真实模组 cap/配置源码核对（GC5 static final、Northstar 配置、AdAstra/ beyond 配置） |
| [`../scripts/cpu-minute-model.py`](../scripts/cpu-minute-model.py) | 生成模型 CSV 的脚本（输入值来自上述实测） |
| [`../harness/run-raised.ps1`](../harness/run-raised.ps1) | 复跑 raised 矩阵 + cadence + insights；mincap 入口见 harness README/日志 |

**复跑**（在 `benchmark-suite/` 下）：
```powershell
# 本轮新增（会写 results/kernel-raised；约 10+ 分钟，取决于主机）
powershell -NoProfile -ExecutionPolicy Bypass -File harness\run-raised.ps1
# 只生成模型 CSV（读取已有结果）
python scripts\cpu-minute-model.py
```
> 本轮实际执行细节：`run-raised.ps1` 产生 raised 8M + cadence + insights；mincap 由 agent 另行 `--caps minimal --preset baseline-only --warmups 0 --reps 1` 跑出（`results/kernel-raised/mincap/`），`small_*` 为暖机 baseline。  
> Starbeam/naive 的 baseline 使用 `results/kernel/` 原始数据；raised 中它们的数字因主机负载/JIT 偏高，不用于模型（见 §3.1）。  
