# 高频玩家编辑下的事件合并、队列、延迟与正确性窗口（源码 + 已有数据；未改代码）

> 2026-12-20 · 只读分析；证据：`StarbeamListener.java`、`RegionService.java`、`StarbeamRuntime.java`、`StarbeamApiImpl.java`、`DomainConfig.java`；`results/kernel/raw.csv`、`kernel/summary.csv`（rate_sweep）、`results/live/paper-live-run1.csv`、`results/root-deletion-analysis/`。  
> 本轮**没有**实机高频压测/ABA 复现；下列“源码级风险”明确标注，不当作已实测结论。单次/累计均为算法核或源码推演，不混 CPU/min。

## 1. 事件到引擎：哪里有合并？

**同一 server tick 内：合并。** `StarbeamListener`（L31–37, 55–109）：
- 每个事件只把受影响坐标加入 `pending`（`LinkedHashSet`，去重），若尚未调度则 `runTask` 到**下一 tick** 的 `flush`。
- `flush` 把这一 tick 累积的**所有位置**一次交给 `service.syncWorldLocations(locs)`；`RegionService.syncWorldLocations`（L638–691）逐个读**当前真实世界**、与 `map` 比较、把所有分类变化合成**一个 `List<EngineChange>`**，然后 `runtime.submitChanges(cs)` → **一个 `applyChanges` 批次**。
- 同一 tick 内同坐标多次事件只算一次；`PASSABLE→PASSABLE` 装饰、`BARRIER→BARRIER` 换材质会被 same-class 忽略（0 引擎批次）；`BlockMultiPlace/爆炸/活塞` 也统一走“下一 tick 读最终世界再 diff”，不依赖事件顺序。
- 所以：**不是“每个操作都单独调一次引擎”**；同一 tick 的 1 次或 64 次编辑是**1 个 batch**；batch 内可以做候选并集/一次树切/一次 R0，单次成本可能被摊销（见 §2）。

**跨 tick：不合并。** `StarbeamRuntime` 的队列是 `ArrayBlockingQueue<Cmd>`（默认容量 `runtime.queue-capacity = 1024`，`DomainConfig.java`）；`submit` 每个 tick 投一个 `Cmd.Apply`；worker（L318–414）**FIFO 一次取一个**，`applyChanges` → 发布 `published` → 下一个。
- 队列里已排队的 tick 批次**不会合并、不会被新世界快照替换**；没有“把 1 秒内所有变化再合成一个 batch”的机制。
- 每个 region 每 tick 最多一个 batch；多 region 各自一个。
- 因此稳定跟进时：**总耗时 ≈ 各 tick 的 batch 成本之和**（不是“每个方块 × 单格成本”简单相加；batch 内可摊销）；worker 落后时是**FIFO 积压**。

## 2. 单次 batch 成本与“能否跟上”

来自既有 kernel（`rate_sweep`：每 tick 翻转 r 个不同顶面 skin 格；20 tick；Starbeam 中位）：

| 几何 | r=1（1 编辑/tick，20 edits） | r=4（4 编辑/tick，80 edits） | 说明 |
|---|---:|---:|---|
| box16 | 17.3 ms / 20 tick → **0.9 ms/tick**；0.864 ms/edit | 26.7 ms → **1.3 ms/tick**；0.334 ms/edit | 小房间远低于 50 ms |
| net4 | 7.5 ms → 0.4 ms/tick | 13.6 ms → 0.7 ms/tick | 同上 |
| shell64 | 200.6 ms → **10.0 ms/tick**；10.0 ms/edit | 139.2 ms → **7.0 ms/tick**；1.74 ms/edit | 1 批 ~10 ms，可 20 批/s |
| shell128 | 948.9 ms → **47.4 ms/tick**；47.4 ms/edit | 831.2 ms → **41.6 ms/tick**；10.4 ms/edit | 1 批 ~42–47 ms，接近 50 ms tick |
| shell200 | 3,043.8 ms → **152.2 ms/tick**；152 ms/edit | 3,362.2 ms → **168.1 ms/tick**；42 ms/edit | 1 批 152–168 ms，远大于 50 ms |

其他单次事实（见 `root-deletion-analysis/ANALYSIS.md`）：
- 200³ 内部单格（A−1，小候选子树）：**0.43–0.51 ms**；普通小/中形状典型 0.1–0.3 ms/编辑；这类 20/s 完全跟得上。
- 大群“根/影子列”破洞：**shell64 6.2–12 ms、shell128 38–45 ms、shell200 136–167 ms / 一次**。`batch_wall K=256` 在 shell200 的 remove 一次约 152–155 ms（restore 20–24 ms）——**256 个编辑在一批里也只付一次 R0**（摊销），但**这一批本身仍是 150 ms 级**。
- 200³ 单大批次加入 237,608 barrier 曾 2 GB 失败/4 GB 25.3 s（另一条路径）；高频大爆炸/WorldEdit 也要防这类 batch。

**服务率（单 worker，串行）与 20 batch/s 的到达率：**

| 场景 | 每批成本 | 单 worker 可持续批/秒 | 20 批/s（每 tick 1 批）能否跟上 |
|---|---:|---:|---|
| 小/中普通编辑 | 0.1–1 ms | 1,000–10,000/s | 轻松 |
| shell64 根/影列 | 6–12 ms | 80–160/s | 轻松（但每批 6–12ms） |
| shell128 根/影列 | 38–47 ms | 21–26/s | **勉强**（1 批/tick，worker 占 76–94%） |
| shell200 内部单格 | 0.43–0.51 ms | ~2,000/s | 轻松 |
| shell200 根/影列（每批 1 个或一批 256 个顶面格） | 136–168 ms | **6–7.4/s** | **不能**（差 ~3×） |
| shell200 正常 1 次/秒（20 tick 间隔） | 136–168 ms/批 | 需要 1/s | 可（worker 占 14–17%） |

→ **“单次变化处理效率”只在特定情形成为瓶颈**：小/中房间与普通编辑完全足够；shell64 也够；shell128 处于边缘；**shell200 的根/影子列破洞每 50ms 一个批次时，服务率只有 6–7/s，持续 20/s 必定积压**。正常玩家玻璃房速率 **1.03 次/s**（61.7/min）不会触发。  

**注意**：上表是纯 worker 的 `applyChanges`；主线程还要在 `flush` 里做 O(位置数) 世界读取 + 构建 `cs`（`syncWorldLocations` 是 main thread）。每 tick 1–4 个位置可忽略；单次爆炸/WorldEdit 数万位置的主线程读世界成本未在本轮测量。

## 3. 跟不上时会发生什么：PENDING / 积压 / 过载

`StarbeamRuntime`：
- `acceptedRevision` 在 `submit` 入队时 +1；`appliedRevision` 在 worker 完成 apply 并发布时推进。
- **两者不相等时** `tryCurrent` 返回 `Pending(STALE_REVISION)`（L429–460）。`StarbeamApiImpl` 把它转为 `SealVerdict.PENDING`；`isSealed()` 对 PENDING 返回 **false**。  
  → 旧 revision 的 SEALED/OPEN **不会作为 Current 返回**；但若调用方只看 `isSealed()`，PENDING 看起来像“没封住”（false negative；应看 `query().verdict()` 区分 PENDING/OPEN）。  
- **队列满（默认 1024 批）**：`submit` 返回 `OVERLOADED(QUEUE_FULL)`；`generation++`、`acceptedRevision` 推进但**无 delta**、`queue.clear()`、状态 `RESYNCING`（L244–253）。之后所有 query 返回 `Pending(RESYNC_REQUIRED)`；listener 的 `service.ready()` 为 false（`ready()` 只在 RUNNING 时 true），新事件**不再入队**（dropped, ready gate）。
- **恢复**：源码中只在 `/starbeam` 命令、API `requestResync()`、oracle 变更等调用 `rebuildBaseline()` → `runtime.resync(...)`；**`syncWorldLocations` 收到 OVERLOADED 只 log warning，没有自动 resync**。→ 若无人手动重建，PENDING 可持续到操作员动作；这是 fail-closed，不是自动恢复。（`debug.auto-audit=true` 只是 `engine.verify()`，不比对世界，不修 ABA。）
- **worker 抛异常/OOM**：`APPLY_FAILED` → status FAILED，queue.clear，`Unavailable(ENGINE_FAILED)`；同样需手动重建。200³ 单大批次已实测 FAILED/OOM 风险。

### 最大延迟

没有固定的小上限；分 regime：

1. **worker 不积压（正常）**：`T ≈ 下一 tick flush 等待（0–50ms，平均 25ms） + 队列里已有批次（通常 0） + 当前 batch apply + publish`。  
   - live Paper 的“直接 notify + 等 fresh revision”（含 tick 调度，非玩家事件；但量级参考）：小/中 toggle 中位 **15–16 ms**；shell64 **17 ms**；shell128 **66 ms**；  
   - 按 kernel：200³ 内部单格加 0.4–0.5ms；200³ 根/影列一次 **+136–167ms** → 体感 **~0.15–0.25 s**（单次、worker 空闲）；shell128 根/影列 ~+38–45ms（live 66ms）；  
   - 若前面已有 1 个 200³ R0 批，再加 ~136–167ms → ~0.3 s；  
   - 内建事件路径还要等下一 tick 的 `flush` 读世界 + diff；与 live bridge 的 notify 路径同量级。
2. **持续高到达但未满**：延迟 = 前面批次数 × 批成本；例如 shell200 根洞 20 批/s、服务 6–7/s，净积压 ~13 批/s：  
   - 10 s 后积压 ~130 批 → 等待 ~130×0.14–0.17 ≈ **18–22 s**；  
   - 队列满理论需 ~1024/13 ≈ **80 s**（每批 136–168ms 时，满载等待约 1024×0.14–0.17 ≈ **2.3–2.9 min**，但在这之前就会先满/先过载）；  
   - 玩家停止后，按 6–7 批/s 排空；停止前积压越久，最后“成品被识别”的延迟越长。  
3. **过载（队列满）**：**没有有限上限**；PENDING(RESYNC_REQUIRED)，需人工/API rebuild；重建期间 PENDING；重建完成才 Current（且以重建时完整世界为准）。若无人 rebuild，可无限停在 PENDING（不是错误 SEALED，但也不是正确识别）。  
4. 因此：**“最大延迟”只能给正常 regime 的量级；持续高过载时算法/队列不保证有界延迟。** 若产品要有界，需要自动 resync + 缩短/降低队列，或对高成本批次做合并/限流（下一轮优化方向）。

**总耗时是叠加还是合并？**  
- 同一 tick 内：**合并为一个 batch，一次计算**（去重；batch 内一次树切/R0；`rate_sweep` 显示 amortization）。  
- 跨 tick：**不合并**；每 tick 一个 batch 入 FIFO；总 worker 成本 ≈ Σ batch 成本，不是 Σ 单格独立成本；队列积压后再按 FIFO 逐个算。  
- 所以“玩家每操作成本叠加”**不准确**，但“跨 tick 的批次会逐个排队”是准确的；**没有一个把多 tick 合成一个的机制**。

## 4. 可能导致“与事实不符”的风险（重要，源码级、待实测）

### 4.1 ABA / stale-diff 窗口（可能发布错误 Current）

`syncWorldLocations` L651–662 是拿**当前世界**直接与**当前 `map`**比较（`map.isBarrier(local)`），然后提交 diff；它**没有把“已提交但尚未应用”的批次纳入对照 overlay**。worker 落后时：
- tick0：地图 sealed；玩家拆根 → 世界 open；flush 算 desired open vs map sealed → 提交 batch1（136ms R0）；
- tick1（50ms 后，batch1 未应用）：玩家把根补回 → 世界 sealed；`map` 仍是 sealed → 比较相等 → **不产生 batch2**；
- worker 应用 batch1 → map open；accepted==applied；查询 `Current` 却报 **OPEN**，而真实世界是 sealed。  
- 例：快速拆了又补、误操作撤销、WorldEdit undo、脚本回滚；只要旧批未应用且世界回到 `map` 当前值，后一次变化不会补偿。  
- 目前源码中未看到 pending-world overlay；`autoAudit` 只做 engine 内部 `verify()`，不比对世界。**这是当前最直接的“Current 与实际不符”窗口**；未在本轮实机/基准复现（现有 live 是“等 fresh 再下一步”，没有并发回退），建议专门 ABA 压测并修。  
- 即使不 ABA，worker 落后期间旧 `Current` 不会返回（`accepted != applied` → PENDING）；唯一的错误 Current 窗口是上面“后一次 diff 被跳过、旧批仍应用”的情况。

### 4.2 过载后不自动恢复

队列满 → RESYNCING 且当前代码无自动 rebuild；玩家继续编辑也不会被 listener 追踪（ready=false）；如果没人手动 `/starbeam`/API `requestResync`，状态长期 PENDING；`isSealed()` 返回 false；不是假 SEALED，但“成品识别”无限延迟。

### 4.3 `isSealed=false` 的语义

PENDING/Unavailable 时 `isSealed()` 也返回 false；如果下游把它当 OPEN，就会“看起来与事实不符”；应使用 `query().verdict()`（PENDING/OPEN/SEALED/Unavailable）。

### 4.4 大 batch / OOM

WorldEdit/爆炸/大量 notify 一个批次数万–数百万变化时，单批内存/时间可超限（200³ 237,608 barrier：2 GB FAILED / 4 GB 25.3 s；`APPLY_FAILED` 后 FAILED）；高频率大工具操作属于高风险输入。

## 5. 一句话回答

- **有同 tick 合并**：一个 tick 内所有相关事件 → 下一 tick 读真实世界去重、合成**一个 batch**（同 tick 多格/多次合算一次；batch 内可摊销：box16 r=1→64：0.864→0.022 ms/edit；shell200 r=1→4：152→42 ms/edit；K=256 的 remove 一次 R0 152–155ms）。  
- **没有跨 tick 合并**：每 tick 一个 batch 入 FIFO 单 worker 队列（默认 1024）；积压时延迟增长，查询 PENDING；队列满 → RESYNCING（当前无自动恢复）。  
- **跟上吗**：小/中房间与普通编辑轻松；shell64 根/影列 6–12ms/批，也轻松；shell128 根/影列 38–47ms/批，20 批/s 边缘；**shell200 根/影列 136–168ms/批，20 批/s 只能服务 6–7 批/s，会积压/过载**；正常玻璃房 1/s 则 worker 只占 14–17%，没问题。  
- **延迟**：正常不积压 ≈ 1 tick 调度 + batch 成本：小/中 15–16ms（live 量级）、shell64 17ms、shell128 66ms、200³ 根洞单次 ~0.15–0.2s；积压后按队列乘批成本（可到秒/分钟）；队列满后 PENDING **无固定上限**，需手动 rebuild。  
- **与事实不符**：正常 worker 落后时旧 Current 被 PENDING 挡住；但**源码存在 ABA stale-diff 窗口**：拆后快速补回，旧批仍应用、后一次 diff 被跳过，地图可能停错且 accepted==applied 后返回错误 Current；另有队列满不自动恢复、`isSealed=false` 语义、大 batch OOM 三条风险。前两条需要专门压测/修复。
