# “只计算 A 坐标变动”的现有记录、并发性与批合并评估

> 2026-12-20 · 只读源码/数据评估；不改 starbeam 代码。  
> 数据：`EngineBench 200 3`（`results/root-deletion-analysis/enginebench-200.txt`）、`results/kernel/summary.csv`（rate_sweep）、`EditCost...`、`SHAPE_BENCH.md`、`results/root-deletion-analysis/ANALYSIS.md`、`high-frequency-analysis.md`。  
> 以下“A-only”指 `applyChanges` 里 **候选射线收集 + 对候选做 `isStarClosed` 分类得到 ΔA(+/-) 坐标**；不含后续 `removeA/addA` 树切/并群/R0，也不含 CPU 频率折算。

## 0. 结论

1. **没有专门隔离记录“A-only”耗时。** `BatchResult` 有 `addedA/removedA` 数量、`lastFlaggedRays` 候选数（无 getter/未打入 CSV）、总 `nanos`，以及后续阶段 `splitCut/contactScan/merge/addition`，但**没有 `candidateNanos` / `starClosureNanos` / `deltaANanos` 计时点**。现有所有基准的 `engine_ms`/`compute_ms`/`main_total_ms` 都是**一次完整 applyChanges**。  
2. **只能从“总耗时 − 已计时阶段”得到 A-only 的上界/残差**：  
   - 200³ 面破壳：总 146–167 ms，`splitCut` 145.9–166.6 ms ≈ 99.9% → **候选+A 分类+缓存/其它合计 ≤ ~0.2–0.3 ms**；  
   - 200³ 内部单格：总 0.433–0.512 ms，`splitCut` 0.1 + contact 0 + merge 0.1 → **残差 0.23–0.31 ms**（包含候选射线、`isStarClosed`、A 索引更新、缓存失效、anchor 修复等；A-only 只是其中一部分）；  
   - 200³ 补回 198 A：总 0.74–0.96 ms，`addBuild` 0.5–0.7 ms → 残差 ~0.2–0.3 ms；  
   - `ShapeBench` build p50 0.010–0.051 ms/块、玻璃房 engine p50 0.067 ms/放置，都是整次 apply；无 A-only 拆分。  
   → **没有“A-only 毫秒数”可直接引用**；只能给上界与“残差里含 A-only”。要精确数字需在 `applyChanges` 里加两个 `System.nanoTime()`（候选结束、分类结束）并导出。  
3. **A 坐标变动的“计算”原则上可并发，但不是当前实现，也不总是划算。** 候选射线按 toggle 独立、`isStarClosed` 只读 map；可分片并行、每线程局部 plus/minus 后合并。但后续 `removeA/addA`、树/群/根/合并是共享可变状态，单 region 内必须串行（大 R0 已有页级并行 `orientPool` ≤4 线程）。  
4. **合并多事件后一次计算，确实比逐次提交省——现有同 tick 批合并的数据已显示**；跨 tick 合并当前没有，需要新机制。收益在“重复/重叠编辑、根/影子列抖动、批量顶面格”上最大；小房间单次 0.4 ms 时收益有限；代价是引入聚合窗口延迟与 ABA 防护。  

## 1. 源码里 A 的计算在哪一段？哪些有计时？

`SealEngine.applyChanges`（`SealEngine.java`）：
- L726 `t0`；`result.nanos` 到 L869 才写总时长；**中间没有候选/分类计时**。
- L736–745 过滤真实 toggle；
- L754–765 **候选收集**：`collectCandidates(...)` 对每个 toggle 的 6 条轴射线（placement 有“前方无 barrier 则跳过”剪枝，removal 保留全射线；L893–935）；旧态与新态各一次，写入 `LongSet candidates`（去重并集）；L759–761 更新 `map.setBarrier`；
- L767–778 **ΔA 分类**：`candidates.forEach(p -> { oldA=a.containsKey(p); newA=map.isStarClosed(p); plus/minus ... })`；`isStarClosed` = `isPassable && allSixHit`，`allSixHit` 读 `min/max` 根线摘要（O(1)，`BinaryStarMap.java:columnMask/allSixHit`），没有射线扫描；仍是 **单线程 `LongSet.forEach`**；
- L781 `lastFlaggedRays += candidates.size()`：只有**候选数量**，不是时间；`lastAddedA/lastRemovedA` 也只有计数；
- L811–825 open 缓存失效围绕 toggles/plus/minus 的 6 邻域；L829–835 `removeA(minus)` / `addA(plus)`；L838 anchor 修复；这些都在 `result.nanos` 内，但只有后段有 `splitCut/contactScan/merge/addition` 细分。
- `BatchResult`（L699–724）无 `candidateNanos/deltaNanos`；`lastFlaggedRays` 无 public getter；`SealEngine.statsLine()` 也无候选数/候选时间。

**所以现有记录不是“A-only”**：`EngineBench`/`ShapeBench`/glass-house/kernel raw 的总数都包含后续树/群/重建。能给出的只有上界/残差（见 §0）。

## 2. 从残差看 A-only 的量级（上界）

| 操作（200³，热态） | 总耗时 | 已计时阶段 | 未细分残差（含候选+A分类+缓存+其他） | A-only 上界 |
|---|---:|---|---:|---:|
| 面中心拆 1 格（A−198，R0 fast reconnect） | 146–167 ms | splitCut 145.9–166.6；contact/merge=0 | **~0.2–0.3 ms** | **≤0.3 ms（~0.2%）** |
| 内部中心放 1 格（A−1，split+merge） | 0.433–0.512 ms | splitCut 0.1 + merge 0.1 + contact 0 | **0.23–0.31 ms** | **≤0.3 ms（≤60%）** |
| 内部角放 1 格（A−1，小/无子树） | 0.262–0.292 ms | 各阶段 0.0 | 0.26–0.29 ms | ≤0.29 ms（≤100% 残差） |
| 补回 198 A（shell-repair-face） | 0.74–0.96 ms | addBuild 0.5–0.7；merge/contact=0 | ~0.2–0.3 ms | ≤0.3 ms |
| 连续 1 格 build（19 形状，ShapeBench） | p50 0.010–0.051 ms/块 | 整次 apply；无拆分 | — | 不能单列；整次已很小 |
| 玻璃房真实放置 | engine p50 0.067 ms/批 | 整次 apply；无拆分 | — | 不能单列 |

- **重要结论（仅从上界）**：200³ 面破壳的 136–167 ms 里 A-only 最多 ~0.2–0.3 ms（≤0.2%），**即便把 A 计算并行到 0 也救不了它**；它的成本是 fast reconnect 的整群重定向。  
- 在**小单格**（0.43–0.51 ms）里残差 0.23–0.31 ms 是显著部分，A-only 可能是其中一半量级；但绝对量只有 ~0.1–0.2 ms，线程切换/任务投递开销也在同一量级。  
- 大 batch（K=256 shell200 remove 152–155 ms；restore 20–24 ms）没有阶段拆分；**不能**把 restore 的 20–24 ms 当作 A-only；其中含 A+ 索引/树/群/合并、缓存等。  
- `rate_sweep` 的 per-edit 摊销是**整次 apply**的收益，不是 A-only 单独测得。  

## 3. A 坐标变动能否并发？

**可并发的部分（理论/可行）：**
- **候选射线收集**：每个 toggle 独立；可以按 toggle 分区，每线程产出局部候选集合，再合并去重。数据互相只读（`map` 已固定为新态后、toggle 列表不可变）；`collectCandidates` 只读 map。  
- **`isStarClosed` 分类**：`map` 只读；每个候选独立；每线程局部 `plus/minus` 后合并。  
- 这属于“embarrassingly parallel”的读阶段；适合候选数**很大**的批量（K 大、射线重叠少）时用阈值触发（如候选 > X 才并行；小批不并行）。  

**不能/不好并发的部分：**
- `removeA(minus)`：`splitGroup` 切树、收集候选子树、`createGroup`、`a.put` 重标、`mergeByEdges`/`attachGroup` 都是共享 `AIndex`、`gRoot/gSize/gMembers`、并查集、根/锚；同一 region 内是单写者，互相依赖，不能把多个 group 的 split/merge 并行。  
- `addA(plus)` 同样共享群/树；`exactSplitGroup` 的每分量 `a.put`/`bfsOrientDense` 共享 AIndex 写入；`tryFastReconnect` 的页级并行是特例（`orientPool`，每引擎最多 4 线程，且已只覆盖“整群定向”这一步）。  
- 因此**当前只有“跨 region 的粗粒度并行”与“大 R0 的页级并行”**；普通 A 分类/ΔA 计算是单线程。即使并行 A 分类，后续 remove/add/merge 串行，Amdahl 上限受残差占比约束。  

**判断**：  
- 对 **shell200 根/面破洞**：A-only ≤0.3 ms / 146–167 ms；并行 A 分类 **收益≈0**（<0.2%）；该优化不是这个热点的解。  
- 对 **小单格（0.43–0.51 ms）**：A-only 残差 0.23–0.31 ms（含其它），并行理论上可削一部分；但绝对节省 ≤0.2 ms，线程池 overhead 可能抵消；且 p50 已 sub-ms。除非要针对“大量 K 的批量请求”，否则优先级低。  
- 对 **大 K 批量**（如 batch_wall K=256、一次 50,688 A）：候选/分类/重标可能是 20–24 ms 的一部分；需要先加 `candidateNanos`/`deltaNanos` 计时才能判断值不值得并行。  

## 4. 合并积压事件再一次提交：现在能做什么、能不能更快？

**当前已有的合并：**
- 同一 tick 内：Listener 的 `pending` 集合 + 下一 tick flush 读真实世界；所有事件合为**一个 batch**，一次 `applyChanges`；同坐标去重；同 tick 拆后补回、最终与 map 相同 → 无 batch；same-class 0 成本。  
- 因此玩家**同一 tick 内的多次操作不是逐个付单次成本**；`rate_sweep` 已验证 batch 内摊销：  
  - box16：r=1 → 0.864 ms/edit；r=4 → 0.334；r=16 → 0.068；r=64 → **0.022 ms/edit**（1280 edits/20 tick 总 28.0 ms）；  
  - net4：0.376 → 0.169 → 0.029 → 0.018 ms/edit；  
  - shell200：r=1 152 ms/tick（1 edit）→ r=4 **168 ms/tick（4 edits）**，每编辑从 152→42 ms；总成本只增 10% 却处理 4× 编辑；  
  - shell200 `batch_wall K=256`：一次 R0 remove **152–155 ms**，而 256 个单格根洞逐个提交按 135.6 ms/次 ≈ **34.7 s**；一个 batch 把 256× 的 R0 合成一次；  
  - `K=256` restore 50,688 A：20–24 ms（一次 batch） vs 256 次小批也会重复群/树维护（单次 restore 0.21 ms ×256≈54 ms；批量仍有优势）。  

**跨 tick/积压的合并：当前没有。**
- 队列里已有 `Cmd.Apply` 是各自 tick 的差异；worker 一次取一个，不合并。  
- 但**可以设计**：当 backlog 超过阈值或到达率高时，把“待处理世界变化”合并为一个**最终世界差异**批次（而不是把 toggle 简单并集）：  
  - 在 flush 时用最新真实世界 vs 已发布/已应用 map 计算最终 diff（或先把旧队列 fence 掉，再用权威最终态 diff 一次）；  
  - 中间态（拆→补、连续改同一格）可直接抵消：最终 sealed 则整个窗口 ΔA=0；最终 open 则只算一次 ΔA/R0；  
  - 对 A 来说，ΔA 是最终 map 的纯函数；只提交一次最终 diff 与逐个中间 diff 的最终结果相同（顺序执行的所有 intermediate + final 的合成 = final diff），但省掉了中间 transient 的候选/分类/树/R0。  
  - **这还会顺带消除上一轮提到的 ABA stale-diff 窗口**（因为只对最终世界做一次 diff，不存在旧批后来覆盖新态）。  
  - 代价：引入 coalescing window（如 100–250 ms）→ 正常玩家体感延迟增加；必须自适应（只在 backlog/速率高时合并，空闲时保持每 tick 及时应用）；`accepted/applied/revision`、PENDING、队列 fence、命令/查询的语义要改。  
  - 不能简单把已有 Apply 的 toggle **并集**：同格“拆后补”应抵消；需要按最终 world class 生成 diff（或 per-coordinate last-write）。  

**收益判断（基于已有数据）：**
- **高收益**：多个 tick 内的根/影子列抖动、反复拆补、批量顶面编辑——它们各自触发 ~136–168 ms R0；合并为一个最终 diff 后：窗口最终 sealed → **0 次 R0**；最终 open → **1 次 R0**（而非 N 次）。例：20 次根洞（r=1 20 tick）当前 3.04 s CPU；若同一窗口最终 sealed/或一次最终 open，最多约 1 次 R0（~0.14–0.17 s）→ 数量级下降；256 次顶面拆 vs 1 个 batch 的 152–155 ms 也显示同样摊销。  
- **中等收益**：大量互不重叠的小编辑；候选集合/`isStarClosed` 只算最终并集一次；但单次本来 0.1–0.5 ms，主要是省重复候选/群维护；A-only 部分收益不如 R0 明显。  
- **低收益/不划算**：稀疏正常建造（1/s、玻璃房）；每 tick 已能跟上；等窗口只会增加延迟；并行 A 分类也不值得。  
- **“合并后能否并行算 ΔA”**：大 K 最终 diff 下，候选收集/分类可以按 toggle/candidate 分片并行；但之后 remove/add/merge 仍串行；需先测 A-only 占比。目前最有效的并行仍是**多 region 各自 worker** 与**大 R0 的页级 orientPool**；单 region 内并行 ΔA 不是首要杠杆。  

## 5. 建议下一步（若要做）

1. **先加计时**：`applyChanges` 内加 `candidateNanos`（两次 collectCandidates）、`classifyNanos`（candidates.forEach）、`deltaANanos`；`BatchResult` 导出；跑 shell200 面破洞、center、batch_wall K=256、box16 r=1/64；才知道 A-only 精确占比。  
2. **分开评估两条优化**：  
   - **合并跨 tick 事件为最终 diff**：针对根/影子列/高频抖动；收益大、可修 ABA；实现/语义成本高，需自适应窗口 + fence。  
   - **并行 ΔA 候选/分类**：仅在大候选批（阈值化）可能有收益；对小编辑和 root R0 收益小；需要线程池/合并局部集合、保证确定性。  
3. 不建议把“并行 A 分类”作为解决 136–167 ms 根破洞的首要手段：已证明该路径 99.9% 是 fast reconnect（splitCut），A-only 上界 ≤0.3 ms。  
