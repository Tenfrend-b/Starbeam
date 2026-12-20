# ADR-006 · 二值语义、整体 B 与无 UNKNOWN 的 StarMap（第四轮修订）

> 状态：**已采纳（第四轮，2026-12-19）；Q-08 树驱动分裂由 [ADR-009](ADR-009-tree-driven-split.md) 补充/修订**——本 ADR 的语义（二值、整体 B、无 UNKNOWN、Column）保持有效；**初始 `ADDITION` 默认路径改为 A、树为主结构、A 双视图** 以 ADR-009 为准。本 ADR 取代第一至三轮中与它冲突的所有三值/UNKNOWN/逐块 B 条款。**没有生产实现，也没有任何实测性能数字。**
> 相关：[01 形式化规格](../01-formal-spec.md)、[02 StarMap/Column](../02-starmap-and-column.md)、[03 气密群](../03-seal-groups.md)、[04 并发/集成](../04-concurrency-and-integration.md)、[05 验证计划](../05-performance-and-validation.md)、[ADR-005](ADR-005-dual-merge-paths.md)（合并双路径与装配路由保留，路径 A 的实现按本 ADR 修订）、[ADR-009](ADR-009-tree-driven-split.md)（树方案；调整树/分裂默认与 A 双视图）

## 背景与用户修正

1. **B 不能逐块/逐 A 格建。** B 是集合级运算：`B_G = (⋃_{d∈D6} shift(A_G, d)) \ A_G`，即“A 六向平移的并集，再减去 A”。对分裂候选逐块构造 `B_{P_i}`（更糟的是逐 A 格循环）会产生大量独立运算；B 应针对一个组/一次整体操作得出。第三轮文档里“逐块重算完整 B 做 split gate”的写法必须撤销。
2. **UNKNOWN 必须从正式计算中移除。** 用户指出：`UNKNOWN` 既不是空气也不是实体；放入热点要么几乎不影响，要么让 JIT 后的热路径突然退化。StarMap 的每个坐标只有两种对象：`BARRIER` 与 `PASSABLE`；只显式记录 PASSABLE 集合，其余默认视为 BARRIER。三值/未知位图/未知极值全部不进入正式计算。
3. **Column 是每个方块的六向结果，但可按轴压缩。** 每个方块查询要返回 ±X/±Y/±Z 六个方向。对沿同一轴被整格/整段穿过的方格，不需要每格保存六个对象；该轴方向只需一个“这段有没有屏障”的存在位/极值。只有包含起点或屏障边界的局部单元需要下钻。查询结果仍必须是六向；三轴压缩只是内部存储/摘要，不是对外省略方向。

## 决策

### 1. 二值分类：只有 BARRIER 与 PASSABLE

- `SealClass = { PASSABLE, BARRIER }`，**没有 `UNKNOWN`**。
- `SealPolicy` 是一个**二值、全覆盖的判定**：用户/服务器给出 **PASSABLE 列表**；任何未列入该列表的方块状态都默认为 **BARRIER**。策略不再返回“无法判断”；未识别方块默认屏障。**用户 Q-04：当前默认 PASSABLE 列表只有空气（air/cave_air/void_air 等）；水/岩浆、玻璃、树叶、冰、半砖、楼梯、栅栏、门/活板门、火、植物、火把、按钮、地毯、传送门、未识别方块等全部默认 BARRIER**；策略可整体配置，但默认如此。运行期 `BlockStateView`/世界镜像只提供 B type；持久化 B 类型归独立群存档（ADR-007），不进 StarMap 归档。
- `StarMap` 的每个格只有两种对象，不再有未知格、未知位图、未知计数、未知页状态或未知摘要。读接口为二元 `sealClassAt(p) → PASSABLE | BARRIER`；`ColumnResult` 只有六位 `hitMask`，没有 `unknownMask`。

### 2. StarMap 存储：记录 PASSABLE 集合，其余默认 BARRIER

- 逻辑上只显式维护 **PASSABLE 集合 `P`**；`c∉P ⇒ κ(c)=BARRIER` 是默认规则，不需要为每个屏障格存 `0`。
- 物理上仍是分层的**二值位图/状态**，不是逐格对象：页状态为 `ALL_BARRIER`（默认，空目录项即此态）、`ALL_PASSABLE`、`MIXED`；`MIXED` 页存 **PASSABLE 位图**（1=PASSABLE）。全空/全屏障/全可通行区域用隐式状态，不为每个 PASSABLE 格分配对象或列表项。
- 旧设计中的三值位图、`.sbm` 的 unknown 位图/flags、`UNKNOWN` 页状态、粗格 unknown 柱体位、根线 `minU/maxU`、`unknownMask` 全部删除。`B` 的类型/分类只有二元；不再有 `BoundaryCell.Unknown` / `UNRESOLVED` 边界状态。
- 存储/归档格式在二进制模型下需按 [02](../02-starmap-and-column.md) 的第四轮版本实现；旧 v1 三值格式作废。

### 3. 领域 StarMap 全量常驻（Q-06/ADR-008）：没有“未加载块”

- **用户 Q-06 已明确**：单个 1024³ domain 的 StarMap 在判定前**整张加载到内存**；域内**没有未加载块/未加载格**；不接受把“域内未加载区域”当作正式计算前提。StarMap 加载与游戏存档/区块加载**解耦**；游戏 chunk 卸载不使 StarMap 变为 UNKNOWN/未就绪；有机制把实际世界变动同步进 StarMap。详见 [ADR-008](ADR-008-resident-domain.md)。
- **正式计算只接受全量常驻的完整二值 domain**：进入 A/B/群/判定/发布前，整个 domain 的 StarMap 已加载/校验完成（全部 PASSABLE/BARRIER）；这是**整域一次性 readiness**，不是逐区块 state。
- 整域初始化/恢复未完成、或更新落后/fence/resync/故障时：engine 不处于可发布状态，服务层返回 `PENDING`/不可用；`PENDING` 不来自“区块未加载”。原 `UNKNOWN` 判定不再存在。
- **恢复/策略切换**是整域加载/重建或 epoch 切换；不是逐格 `UNKNOWN→KNOWN`，也不存在 `chunk unknown→known` / `chunk unload→UNKNOWN` 的正式语义。游戏侧 chunk/存档加载/卸载由适配层处理，同步给 StarMap 的是实际变动/delta；StarMap 全量常驻。
- 「未初始化格默认 BARRIER」只是原始二值存储的缺省；**不得**在整域未就绪/校验失败的 StarMap 上计算/发布 SEALED。整域 readiness gate 必须挡住。
- **B 类型与群数据**不随 StarMap 常驻加载；按群持久化在独立群存档（[ADR-007](ADR-007-group-archive.md)）。

### 4. 群判定：二值、无 LEAK/UNRESOLVED 三分

- A 仍为“PASSABLE 且六向 HIT”的格子；群仍是 A 的 6-连通分量；`B_G = N6(A_G) \ A_G`，每个 B 格是 BARRIER 或 PASSABLE 之一。
- **定理（二值完备世界）**：`SEALED(G) ⇔ ∀q∈B_G: κ(q)=BARRIER`；否则 `OPEN`。
  - 证明（⇒）：若 B 中有 PASSABLE 的 q，q∉A_G 但邻接 A_G；若 q 星封，q∈A，且与 A_G 邻接 ⇒ q∈A_G，矛盾。故 q 非星封；q 是 PASSABLE 且完备二值世界中某方向必无屏障（MISS）；q 是确认漏气口。∎
- 所以二值世界中 **`passableBoundaryCount()>0 ⇔ OPEN`**；不存在“PASSABLE 但无法确认漏气”的状态。`LEAK` 可保留为“PASSABLE 边界格”的别名，但不再存在 `GOOD/LEAK/UNRESOLVED` 三态缓存、`unknownBoundaryCount`、`unresolvedBoundaryCount`。
- 旧反例 S6、T13、“仅 PASSABLE 不能判 OPEN”的修正，是在三值/UNKNOWN 假设下成立的；**在二值语义下不再适用，作为历史记录保留，不得进入新实现/新测试门禁**。`PENDING` 仍可优先于 SEALED/OPEN（版本层）。
- `UNKNOWN` 不作为 `SealState`/群判定值。`OPEN` 不需要 MISS 预计算或未知遮蔽判断；二值且完备下“边界有 PASSABLE 邻格”本身就是确认漏气。

### 5. B 是整体集合运算；不为候选块逐块建 B

- 对任一 A 组（最终群或临时群）：

```
B_G = ( ⋃_{d∈D6} (A_G + d) ) \ A_G
```

这是对整组 A 的**一次整体**平移—并集—差集运算（位图实现可对整张位图/整组位图按轴做 shift/OR/AND-NOT，不逐 A 格循环；也不对 k 个候选块分别重复）。B 是集合对象，不逐 A 格构造。
- **分裂验证不逐块构造 B。** 第三轮 Path A 的判定“候选块间有无接触”仍然正确，但实现改为**一次整体跨标签邻接扫描**：对目标整组 A 及其候选标签，检查是否存在相邻的 A 格 `x,y` 且 `label(x)≠label(y)`（可复用整组平移/并集结果或六向位图整行/整组运算）。有跨块边 ⇒ 不保留该分裂，按接触闭包合并标签并重复；无跨块边 ⇒ 保留。每次只做整组级运算，**不为每个 `P_i` 单独生成 B**。
- **为什么不能只看整组的外边界 B：** 整组 `A_target` 的 `B=(⋃shifts A_target)\A_target` 只含外邻格，块与块之间的 A-A 接触被差集减掉，在 B 里不可见。分裂验证必须看“整组内部但跨标签”的 A-A 邻接；它复用整组平移/并集结果，但不是把 `B_{P_i}` 逐块算出来。B 仍只对最终归一化群整体生成，并用于之后的 SEALED/OPEN 判定。
- 等价性：`B_{P_i}∩A_{P_j}≠∅` ⇔ 存在跨块 A-A 邻接；该等价只作为判据/证明使用，**不作为生产实现逐块物化 B 的理由**。`B_{P_i}` 不再出现在算法步骤或性能模型中（仅数学记号）。
- B **始终按整组生成**：归一化后的最终群整体生成（每个最终群一次集合操作）用于计数/判定；**Q-08/ADR-009 的树切/新树候选群也可整群临时生成 B，仅用于 `B∩A` 接触检测**；绝不为每个候选块 `P_i` 单独构造。树的 reroot/锚点可用接触边，但接触边来自整组扫描。

### 6. 路径 A/B 与装配期路由（保留 ADR-005，修订 A 的运算）

- **路径 A（`provisional-contact`，临时群接触验证；原 `provisional-boundary` 的修订）**：对候选块/临时群做**整组跨标签邻接扫描**（不逐块 B）；有接触就合并闭包，无接触就保留。主要场景仍是**分裂验证**（“是否保留分裂状态”）。
- **路径 B（`normalized-delta-union`）**：归一化旧原子 + `ΔA+` 并查集；用于新增/批量/混合/重建（同 ADR-005）。
- **每个合并操作仍保留 A/B 两条可行代码路径**；A 的初始临时划分（ADDITION）仍由 `baseAtoms + 每个 ΔA+ 单格` 构成；`CONFORMANCE` 强制两路径。两路径最终规范分区/B/判定一致；GroupId 可异。
- 装配期 `MergeRouteProfile` 仍按**整次合并操作**的实测成本选默认路径。**ADR-009 调整初始默认：`SPLIT_GATE`→A、`ADDITION`→A（树方案：新树先建 + B∩A 接触合并；取代本 ADR 原写的 ADDITION→B）**；路径 B 仍为替代/批量/重建路径，可由实测 profile 选择；无实测不称最优。**基准成本模型删除“逐块 B”项**，只计整组平移/并集、扫描、合并、重算最终 B、重标号、判定等。ADR-005 中要求“逐块完整 B”的段落由本 ADR 取代；树/分裂/R0 BFS 仅兜底等以 ADR-009 为准。

### 7. Column：六向结果 + 轴向压缩

- 对每个方块 `p`，`columnAt(p)` 必须返回 **6 个方向**的结果：`+X/−X/+Y/−Y/+Z/−Z` 各自 HIT 或 MISS（二值，没有 UNKNOWN）。六位 `hitMask`（`0b111111=63`）是公开语义；三轴压缩（3 位、7）只能作为内部存储/摘要，不是 API 结果。
- **不保存每格的六个独立对象。** 一条射线在某一轴上穿过若干个完整小/大方格时，对这些被整段穿过的格子只需该轴方向上的**存在位/极值**：是否有屏障（HIT）、在何处遇到首个屏障；到边界仍无则是 MISS。`02` 的根线 / 粗格 / 细页轴线摘要就是这种“同轴 column 压缩”；本 ADR 把 Column 语义明确为：
  - 起点所在/边界截断的局部单元需要局部位图下钻；
  - 同轴整格/整段穿过的单元只用轴上的存在摘要（根线极值或粗/页位）；
  - 起点 `p` 自身不计入六条射线。
- 二值化后根线只保留 `minBarrier/maxBarrier` 两个极值（不再有 `minUnknown/maxUnknown`）；粗格/页只保留屏障存在位与二值位图；根摘要可进一步压到 32-bit/线（2×11-bit+余量）而不是旧的 4×11-bit 64-bit，具体内存数值由 02 第四轮重算。
- 本 ADR 不改变“整条柱体 1 bit 不足以回答方向”这一事实：方向内最小/最大屏障（或等价的方向存在摘要）是必须的；用户所说“整格穿过只留一 bit / 同轴压缩”与分层根线/粗格/细页压缩一致。

### 8. 旧语义的废止清单

以下第一至三轮内容**作废或仅作历史**，不得作为新实现/新测试依据：三值 `SealClass`/`UNKNOWN` 页/unknown 位图/`unknownMask`；`GOOD/LEAK/UNRESOLVED` 三态 B 缓存；S6/T13 的 UNKNOWN 反例；“PASSABLE 边界不一定 OPEN”；`UNKNOWN` 群判定；加载/卸载的 unknown→known 增量语义；`BoundaryCell.Unknown`；三值 `.sbm` v1；逐块 `B_{P_i}` 构造/性能模型。相关旧文档段落应删除或明确标为 retired；新的二值定义以本 ADR 与 [01](../01-formal-spec.md) 为准。

## 后果

- **更快/更省的结构性理由**：无 UNKNOWN 分支、无 unknown mask 提取/更新、无未知极值、无 LEAK 预计算/三态缓存；B 只整体生成；Column 只二值摘要。以上是结构判断，**不是实测性能数字**。
- **内存/格式**：二值位图最坏原始载荷回到 128 MiB 量级；未知位图/未知页/未知极值全部消失；冷/热账本按 02 第四轮重算。不能再引用旧的 260 MiB 三值最坏值作为本设计预算。
- **语义取舍**：策略未列出的方块默认 BARRIER（可能把未知模组空气当墙）；未加载/未同步不进入正式计算，必须等完整二值基线。若需要流式加载体验，只能在基线/适配层解决，不得把 UNKNOWN 带回热点。
- **参考实现状态**：`starbeam-core`/`starbeam-reference` 及现有 21 个测试仍按 v0.1 三值语义实现，尚未迁移；它们**不再代表本 ADR 的新基线**。生产/参考代码的删 UNKNOWN、二值 StarMap/Column、整体 B 与测试重写属于后续实现任务；当前只有文档修订。旧测试通过仅说明旧版本自洽，不能作为新语义验收。
- 第三轮双路径与装配期路由保留；路径 A 的“逐块 B”实现删除，改为整组接触扫描；P-SplitGate/MP2 等测试需按二值、整体扫描重写。

## 复审条件

- 用户要求保留未知/部分已知时，需另建显式外部覆盖层（不能作为 StarMap 的第三类格）；本 ADR 不覆盖该需求。
- 若后续测试证明整组接触扫描在巨型群上仍是瓶颈，可优化为位图 word 级/分块扫描，但不得退回逐块 B 物化。
- 若“只记录 PASSABLE、其余默认 BARRIER”导致典型世界内存/加载变差，应在 02 重新比较极性/隐式页表示；**二值语义不变**。
- 任何文档/测试仍以 S6、T13、UNKNOWN、unknownMask、GOOD/LEAK/UNRESOLVED 三态为当前门禁的，视为未完成迁移，需修正后再冻结基线。
