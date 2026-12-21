# 00 · 需求提炼、术语与设计决策

> **1.1 状态（2026-12-21）— 历史文档：** 本文中与树相关的决策（D-06/D-28/D-29、Q-08 树方案、ADR-009 等）已被 [ADR-010](adr/ADR-010-tree-free-flood-v1.1.md) 与 [docs/10](10-v1.1-architecture.md) **取代**，仅作 1.0 历史保留；现行实现见 [IMPLEMENTATION.md](../IMPLEMENTATION.md)。A/B/SEALED 语义与 Q-01…Q-07、Q-09…Q-13 仍有效。1.1 新术语：小群（16³ 页）、小群分量、`SINGLE`/`MULTI`/`COMPLEX`/`UNBUILT`、单腔页（含部分/边缘页）、高级洪水、群存档 v2（不兼容 v1）。

> 项目：**Starbeam / 星芒气密引擎**  
> 文档状态：第一轮设计基线（v0.1，2026-12-18）；第二/三轮澄清；**第四轮（2026-12-19）二值修订 + 用户 Q-01…Q-13 答复 + Q-08 树驱动分裂方案**（[ADR-006](adr/ADR-006-binary-whole-set.md)、[ADR-007](adr/ADR-007-group-archive.md)、[ADR-008](adr/ADR-008-resident-domain.md)、[ADR-009](adr/ADR-009-tree-driven-split.md)）。凡旧文提及 UNKNOWN/三值/LEAK-UNRESOLVED/逐块 B，均以第四轮为准；**树/分裂以 Q-08/ADR-009 为准，旧 R0 多源 BFS 降为兜底/校验**；用户答复详见 [07](07-open-questions.md)。**实现现状（2026-12-19 晚）：MVP 已落地并通过 Jupiter 实机自测，见 [IMPLEMENTATION.md](../IMPLEMENTATION.md)；本文/其他设计文档中“无实现/无实测”的表述为写作时点状态。**  
> 范围：需求归纳、术语、架构决策、对原始设想的保留与修正。**本轮不包含生产实现，也不包含任何已测得的性能结论。**  
> 关联：[设计简报](_brief.md) · [形式化规格](01-formal-spec.md) · [星芒地图与 Column](02-starmap-and-column.md) · [气密群与动态维护](03-seal-groups.md) · [并发与集成](04-concurrency-and-integration.md) · [性能与验证](05-performance-and-validation.md) · [技术调研](06-technology-research.md) · [待确认问题](07-open-questions.md)

## 1. 先给结论

这套需求可以收敛成一个清晰、可实现的系统：

1. **星芒地图（StarMap）** 是一个独立于原版存档的、两级分层的体素存在性结构：细页 `16×16×16`，大方格 `64×64×64`（暂定，见 D-01），全图 `1024³`。它用“原始存在性位图 + 每轴柱体摘要 + 全空/全满隐式状态”回答六向 Column 查询，并支持稀疏、压缩和独立归档。
2. **Column 查询**：给定格子 `p`，沿 ±X、±Y、±Z **六个方向**，从 `p` 的相邻格开始（**不含 `p` 自身**）到地图边界，回答每个方向是否命中屏障。每个方块返回**六个 HIT/MISS 对象**（六位 hitMask），**没有 unknownMask**。内部可按轴压缩：沿同一轴被整格/整段穿过的方格只需要该轴的存在位/极值，不必每格保存六个独立对象；对外仍必须六向。
3. **星封空气**（star-closed）是 PASSABLE 且六向 HIT。**A 集合**是星封空气坐标；**B 集合**是 `A` 的所有外侧 6 邻接格（`N6(A)\A`），记录坐标、二值分类（BARRIER/PASSABLE）与运行期可得的 type（持久化 B 类型在独立群存档）；**气密群**是 A 的 6-连通分量。**二值完备世界**中 `SEALED(G) ⇔ B_G 全为 BARRIER`，否则 `OPEN`；没有 `UNKNOWN` 群判定。
4. **二值、无 UNKNOWN；领域 StarMap 全量常驻**：StarMap 每个坐标只有 `BARRIER` 或 `PASSABLE`；`SealPolicy` 只列 PASSABLE 列表（当前默认仅空气），其余默认 BARRIER。UNKNOWN/unknownMask/LEAK-UNRESOLVED 三态/未知页/未知位图全部删除；旧 S6、T13 随之废止。**用户 Q6：单个 1024³ domain 在判定前整张 StarMap 加载到内存，域内没有未加载块**；StarMap 加载与游戏存档/区块加载分离，游戏区块卸载不使 StarMap 变为未就绪/未知；实际变动经同步机制进入 StarMap。`PENDING` 只来自整域初始化未完成、更新落后/fence/resync/故障，**不是逐格未知**。B 中存在 PASSABLE 格 ⇒ 确认漏气 ⇒ OPEN；`passableBoundaryCount>0 ⇔ OPEN`。B 类型与群数据归独立群存档（D-25/ADR-007）。
5. **Q-08 树方案已确认（[ADR-009](adr/ADR-009-tree-driven-split.md)）**：用户提出并确认以带活塞臂朝向的 A 树为主结构——每 A 格 `armDir∈D6`，稳定群恰一个根指向 B 锚点，其余指向父 A；树子节点被切即触发分裂尝试，假分裂由 `B∩A` 接触合并 + 逐边翻转 reroot 修复；新树先建后并；A 用 `A_set`（集合/位图，算 B、B∩A）与 `A_tree`（切分/合并）双视图。**群的真值仍是 A 的 6-连通分量**；树是主触发/组织结构，旧 R0 多源 BFS 降为兜底/校验/oracle。合并上临时群 `B∩A` 仍是正确邻接检测（MP0），归一化群 `B_G∩A=∅`（MP1）；每个合并操作保留 A/B 两条代码路径，初始默认 `SPLIT_GATE`→A、`ADDITION`→A，路径 B 仍为替代/批量/重建，装配期按整次操作实测路由。**第四轮/ADR-006 修正仍有效**：B 始终整组生成、不逐块/逐格；树切/新树候选群可整群临时生成 B 仅用于 `B∩A` 接触，最终群整组 B 用于计数/判定（D-22/D-23/D-28/D-29、[01 §4.2/§4.4](01-formal-spec.md)、[03 §5–6](03-seal-groups.md)）。
6. 用户设想的“只检查更新方块周围的 6 个空气格”**不成立**。按长程 Column 语义，一次放/破方块会影响共轴的整段射线上的空气格，而不只是 6 个面邻居；精确受影响集合与批量更新算法见 [01 §7](01-formal-spec.md) 与 [03](03-seal-groups.md)。另外，在单次改动下 A 只会单向变化（只增或只减）：语义上单次不会既真分裂又真合并；树方案的单次改变可能先触发树的“假分裂尝试”再由 B∩A 合并修复回原群，不改变 A 单向性；批处理才可能既真分裂又真合并（[01 §7.5](01-formal-spec.md)、[03 §5.7](03-seal-groups.md)）。
7. 性能目标必须拆开：**主线程不能做重活**是硬约束；用户期望的“200 跨度建筑，每次更新 < 20 ms”是后续后台目标/待验证 SLO，而不是已达成事实。**用户 Q-07/Q-13：先实现功能，先不计较性能，之后再检测/优化**；这些目标不作为当前功能阶段的阻塞验收门槛。详见 [05](05-performance-and-validation.md)。

如果只记一句话：**“全封闭空气 + 外表面全实体”是有条件成立的气密判据，不是一句无需证明的口号；这个条件恰好可以通过精确维护 A/B 来检查。**

## 2. 用户真正要什么

| 目标 | 原始表达（归纳） | 我们的规范化 | 状态 |
|---|---|---|---|
| 规模 | 支持 `1024×1024×1024` 地图 | 一个逻辑 sector 为 `[0,1024)³`；适配层可配置世界窗口原点；多 domain 预留 | 采用；映射见 04 / D-19 |
| 存储 | 独立于原版存档、两层、可压缩解压 | 两级体素存在性结构 + 冷/热分离 + 自定义归档格式 | 采用；层级读法见 D-01 |
| Column | 给定坐标，极快返回六根柱子的有无 | 每个方块 `columnAt(p)` 返回六向 HIT/MISS 对象；内部按轴/整格压缩，无 unknownMask | 采用并形式化（D-24） |
| 气密 | 全封闭空气组成的群，外表面全为实体则气密 | A = 星封空气分量；B = 外邻接边界；B 全屏障 ⇒ SEALED | 采用并给出 proof/counterexample |
| 动态 | 所有方块变更都要被记录；放/破后更新并合并/分裂群 | 事务性 delta → StarMap → A/B/群/认证；批量更新 | 采用；修正受影响集合 |
| 树 | 每个空气格“面向”父节点/墙，树根唯一；翻转路径来重定根；优先级防环 | 有根生成树 + 重定根 + 稳定锚点；**不作为精确分裂的唯一依据** | 部分采用，见 03 |
| 性能 | 200 跨度建筑每次更新 <20 ms，不卡主线程 | 主线程 p99 入队预算 + 后台收敛目标；必须异步 | 指标化，待验证 |
| 并行 | CPU 多核、线程优化；可接受原生、GPU、第三方库 | 主线程→单写者 worker→快照；多 sector 并行；原生/GPU 实测后再上 | 采用分层策略 |
| 压缩 | 空区域压缩，复杂区块才提高分辨率；Bitset；存档远低于 256 MB | 二值 StarMap：只存 PASSABLE 集合/位图，其余默认 BARRIER；隐式全 PASSABLE/全 BARRIER 页 + 混合页位图 + 分层摘要；冷热分离 | 采用；见 02 内存账本（第四轮二值重算） |
| 类型元数据 | B 不仅要坐标还要方块类型 | StarMap 只存二值存在性；`BlockStateView`/世界镜像是**运行期** type 来源；**B 类型按群持久化在独立群存档**（A 坐标/朝向、B 坐标/类型），不放进 StarMap 存档 | 采用；见 D-18/D-25、ADR-007、Q-09 |

**非目标（本轮明确不做）：**

- 不实现完整的 1024³ 生产引擎；本轮只交付设计文档、可编译骨架、契约测试与参考 oracle。
- 不发布任何编造的吞吐、延迟、压缩率数字。所有性能数字要么是用户原始目标，要么明确标注为“工程建议 / 待测”。
- 不实现 Paper/Spigot/Forge 适配器，不依赖某个服务器核心；服务器本身尚不存在。我们定义权威变更 SPI，并把适配器作为下一阶段。
- 不定义“外壳质量 / 漏气指数”的公式；本轮只在 B 中保留方块类型与密封分类冗余，供未来计算。
- 不把 GPU/NPU、原生代码、离线执行 service 作为首版前提。它们的收益必须由 profile 证明。
- 不修改用户工作区中的其他项目；项目自包含在 `starbeam/`。

## 3. 术语表

| 中文 | English / 标识符 | 定义 |
|---|---|---|
| 星芒地图 / 星芒存档 | StarMap | 体素屏障存在性结构，负责 Column 查询、持久化（[02](02-starmap-and-column.md)） |
| 小方格 / 细页 | fine page | `16×16×16` 方块，对齐到 16 的倍数；对应原版 subchunk 的尺寸 |
| 大方格 / 粗格 | coarse cell | `64×64×64` 方块 = `4×4×4` 个细页（暂定，见 D-01）；全图 `16³ = 4096` 个 |
| sector / domain | sector / logical domain | 逻辑坐标 `[0,1024)³` 的地图窗口；适配层用可配置世界窗口原点 `O` 做 `world→local = world-O` 映射（如 `O_y=-64` 覆盖主世界高度）；本设计默认单 domain，多个独立 domain 可并行，跨 domain 结构首版不合并 |
| 屏障 | `BARRIER` | `SealPolicy` 判定能够阻断气密的方块；**当前默认：PASSABLE 列表仅空气，其余全部 BARRIER（Q-04 已答）** |
| 可通行格 | `PASSABLE` | 显式列出的可通行/不构成屏障的格；A 的候选。未列入 PASSABLE 的格默认 `BARRIER` |
| 星芒查询 | Column / `columnAt` | 对每个方块返回六条轴向射线的 HIT/MISS（六个对象；无 unknownMask）；内部可按轴压缩（[01 §2](01-formal-spec.md)、D-24） |
| 星封 | star-closed | `PASSABLE` 且六个方向射线都命中 BARRIER 的格 |
| A 集合 | `A` | 一个气密群内所有星封空气坐标 |
| B 集合 | `B` | 一个群的边界：`B_G=(⋃_{d∈D6}(A_G+d))\A_G`，整体集合运算；每格是 BARRIER 或 PASSABLE，记录坐标/二值分类与运行期类型（持久化类型归群存档）；不为候选块逐块构造 |
| 气密群 | seal group | A 的一个 6-连通分量；群必须连续 |
| 临时群 / 工作群 | provisional group | A 的非空 6-连通子集；更新过程中的划分块，不要求极大，允许与别的临时群相邻待合并 |
| 归一化群 | normalized / published group | A 的极大 6-连通分量；发布快照里的正式“群” |
| 合并路径 / 默认路由 | MergePath / MergeRouteProfile | 路径 A `provisional-contact`（整组接触验证/合并，不逐块建 B）是树方案主路径，主用于分裂验证/树切候选与新增新树的 B∩A 合并；路径 B `normalized-delta-union` 是替代/批量/重建实现。每个合并操作保留两条代码路径；**初始默认 `SPLIT_GATE`→A、`ADDITION`→A**（ADR-009 取代旧 ADDITION→B）；装配期按整次合并操作实测成本路由（ADR-005/006/009、D-20/D-21/D-23） |
| 分裂验证 | split gate（MP2）/ B∩A | 树切候选由 B∩A 接触合并/验证；对整组 A 与候选标签做一次跨标签邻接扫描 `E_cross(P)`：为空则保留；有跨块边则不保留并按接触闭包合并。`B_{P_i}∩A_{P_j}` 仅为等价判据，不逐块物化；旧 R0 多源 BFS 为兜底/校验 |
| 气密 | `SEALED` | 就绪快照中群 `G` 的 B_G 全为 BARRIER；否则 OPEN。无 UNKNOWN 群值；未就绪由 PENDING 层处理 |
| 漏气 | `OPEN` | 存在 B 格为 PASSABLE（二值完备世界中该格必不星封、必有 MISS 方向）；`passableBoundaryCount>0 ⇔ OPEN` |
| 待定 / 未就绪 | `PENDING` | 快照未就绪/落后/在 resync/fence 未满足；是生命周期/可见性状态，不是逐格未知，也不是群三值真值 |
| 运行期类型视图 | `BlockStateView` | 与快照同 revision 的只读方块状态源；运行期为 B 条目/变更提供 state id；持久化 B 类型在独立群存档；占用图不存全量类型 |
| 面向 / 空气树 | `armDir` / A_tree | **Q-08 主结构**：每 A 格带活塞臂朝向 `armDir`，构成 A 上的有向生成树：恰一个根指向 B 锚点，其他节点指向同群父 A；用于树切分裂、B∩A 接触后的 reroot/合并、根/锚点；A 邻接图真值不变，旧 R0 BFS 为兜底 |
| 活塞臂朝向 | `armDir` | 每 A 格的六个朝向之一（`±X/±Y/±Z`，3 bit）；`target(a)=a+delta(armDir)`；是用户“活塞臂”比喻的正式字段（“臂”不是“壁”）；非根指父 A，根指 B 锚点 |
| A 双视图 | `A_set` / `A_tree` / `B_set` | `A_set`：每群 A 的集合/位图（六向 shift/union/diff、B_G、B∩A、计数）；`A_tree`：`armDir`+根/锚（切枝/reroot/合并）；`B_set` 只从 A_set 推导。同一 A 的两个索引，原子同步、互相校验；最小 A_tree=3 bit/A 朝向+根/锚；Euler tour 为后续可选优化 |
| 稳定锚点 | anchor | 被选作树根的格子；倾向“老、久未触及、离近期玩家操作远”，是启发式，不是物理规律 |
| 修订 | `revision` | 每批变更递增的逻辑版本，不是 Minecraft tick；用于快照与可见性 |

**必须区分的三组词：**

- **全空**（没有屏障到位图 0）≠ **全实**（位图 1）≠ **混合**。
- **星封**（单格六向有屏障）≠ **气密**（群级 B 全屏障）。星封是 A 的入会条件，不是气密结论。
- **物理上紧邻墙的 A 格很多** ≠ **树里只有一个根**。后者是我们选择的有根树不变量；A 可以有多个面邻接 B 的格子。

## 4. 关键设计决策登记

状态：`采纳` = 本轮按此设计；`暂定` = 采用一个明确默认值，等待用户确认；`待实验` = 下一轮用基准/原型决定；`修正` = 原设想有误，已改为更严谨版本。

| ID | 决策 | 状态 | 依据 / 影响 |
|---|---|---|---|
| D-01 | 两级：细页 16³，粗格 64³ 方块；内部再加 1024³ 根摘要。**不是**“64³ 个 16³ 子区块作为一个大格”。 | **已确认（Q-01）** | 用户 Q-01 确认沿用 A；见 [02 §2](02-starmap-and-column.md) |
| D-02 | Column 方向从 `p` 的相邻格开始，不含 `p`；六向均指到地图边界；**每方块六向结果**，长程射线；内部轴向压缩不改变对外六向。 | **已确认（Q-02；第四轮二值）** | 若只看 6 个紧邻格，Column 与存储摘要失去必要性；见 01 §2、02 |
| D-03 | 域边界视为开放（越界没有屏障）；1024³ 为单个探测窗口；域内 StarMap 全量常驻，无未加载块；`PENDING` 只来自初始化/更新落后/fence/resync/故障。 | **已确认（Q-05/Q-06；第四轮修订）** | 见 D-26、ADR-008；地图边界不能当墙。 |
| D-04 | B 定义为 `N6(A) \ A` 的外邻接边界格，包含 BARRIER/PASSABLE 所有外邻格；整体生成，不逐块构造。 | 采纳（与用户“六向平移并起来减 A”一致；第四轮整体运算） | 若 B 仅记实体壳，漏气永远不会出现在 B 中；B 必须是整组集合对象（D-23）。 |
| D-05 | 群 = A 的 6-连通分量；就绪快照中 SEALED ⇔ B_G 全 BARRIER，否则 OPEN（无 UNKNOWN）。 | 采纳（第四轮二值） | 在开放边界下对有限 6-连通空腔 sound 且 complete；证明见 [01 §4–5](01-formal-spec.md) |
| D-06 | **树是主结构（Q-08/ADR-009）**：每 A 格带活塞臂朝向 `armDir`，构成有向生成树；分裂由“被删 A 格的树子节点被切”触发，假分裂由 B∩A 合并修复；旧 R0 多源 BFS 保留为兜底/校验，不再主叙述。 | **已确认并采纳（Q-08；ADR-009）** | 2×2×2 空腔的非树边由 B∩A 接触合并处理；见 [03](03-seal-groups.md)、D-28/D-29 |
| D-07 | 优先级/年龄只用于根/锚点选择和确定性破平；不宣称“按年龄挂父节点就自动防环/可任意 reroot”；树的合法性由 `armDir`/根锚/无环不变量维护。 | **树结构已确认（Q-08）；锚点/优先级启发式仍非正确性** | 严格堆序与任意路径翻转冲突；见 ADR-009 §6、03 §6 |
| D-08 | 更新候选 ≠ 6 个面邻居，而是共轴射线段；批量更新取旧态/新态射线段并集，再按新态重算。 | 修正（重要） | 例：5×5×5 房打破一个墙格，沿轴整列 3 个空气格同时失去星封；见 [01 §7](01-formal-spec.md) |
| D-09 | 冷存档与热索引分离：冷存档紧凑、可压缩、可派生摘要；热索引可重建、可丢弃、有内存预算。 | 采纳 | 原始 1024³ 位图 = 128 MiB；加全量索引会增加内存，不能把“位图 <256 MB”当作总内存证明 |
| D-10 | 主线程只入队不可变 delta；结构 worker 单写者处理；发布不可变、带 revision 的快照；未就绪/落后不得报 SEALED（PENDING）。 | 采纳 | 不卡 tick 是硬要求；主线程开销与后台收敛延迟分别设 SLO |
| D-11 | 首版纯 Java 21、Maven 多模块、零运行时第三方依赖；optional native/GPU 只作为实测后的加速模块候选。 | 采纳 | 离线环境可构建；核心是分支密集、低延迟、指针/位运算型工作负载，GPU 很可能不划算，需证据 |
| D-12 | **用户 Q-04：PASSABLE 列表只有空气（air/cave_air/void_air 等空气状态）；其余全部默认为 BARRIER**——水/岩浆、玻璃、树叶、冰、半砖、楼梯、栅栏/墙、门/活板门、火、植物、火把、按钮、地毯、传送门、未识别方块等都保持 BARRIER。`SealPolicy` 可整体配置，但当前默认即 air-only；未列出默认 BARRIER 已接受。 | **已确认（Q-04；第四轮二值）** | 之前“水/岩浆默认可通行、玻璃/门可配置 PASSABLE”的示例作废；见 07 Q-04、01/02/03/04 |
| D-13 | “3 位等于 8”改为规范位编码：6 方向全命中 = `0b111111` = 63；压缩为 3 个轴封闭位时 = `0b111` = 7。 | 修正 | 3 位最大值为 7；8 不可能。若用户另有 4 位编码意图需说明 |
| D-14 | 200 跨度 <20 ms、后台收敛、吞吐等是用户期望的目标；**用户 Q-07/Q-13：先不计较性能，先实现功能，再检测/优化**；这些不作当前功能阶段阻塞验收门槛，保留为后续目标。 | **目标暂缓（Q-07/Q-13；未测）** | 不编造数据；后续基准见 05 |
| D-15 | **已废止（第四轮，见 D-22/ADR-006）**：旧三值规则“PASSABLE 边界不一定 OPEN，需 MISS，否则 UNKNOWN”；S6/T13 随 UNKNOWN 删除。 | **已废止** | 二值完备世界中 `passableBoundaryCount>0 ⇔ OPEN`；PENDING 只来自就绪/版本。旧文仅作历史。 |
| D-16 | **合并触发（第二轮澄清，第四轮修订实现）**：自身 6-连通的临时群上 `B_X∩A_Y≠∅ ⇔` A-A 邻接（MP0）；归一化群上 `B_G∩A=∅`（MP1）；归一化增量由 `ΔA+` 邻接连接（MP1）。**B 为整体集合对象，不逐块构造**；分裂验证用整组跨标签邻接扫描（MP2），见 D-23。 | **已澄清（第二轮）；第四轮修订** | 临时群：`B_G∩A_H≠∅ ⇔` A-A 邻接（MP0）；归一化群：若 `x∈A` 邻接 A_G 则必在 A_G，故 B_G∩A=∅（MP1）；MP2/E_cross 见 01 §4.2。 |
| D-17 | 单次二值方块改变只会让 A 单向变化（只增或只减）；单次不会既分裂又合并，批量才可能混合。 | 修正 / 新引理 | 详细证明见 [01 §7.5](01-formal-spec.md)；算法可据此简化批内顺序/合并路径 |
| D-18 | `StarMap` 只存**二值**分类（PASSABLE 集合/位图，其余默认 BARRIER）与 Column，不存全量 block-state id、B 类型或群数据；`BlockStateView`/世界镜像是**运行期**类型来源。**B 类型与群数据归独立群存档（D-25/ADR-007）**；不再有 `Unknown` B 项。 | 采纳（第四轮；Q-09 改为群存档独立） | StarMap 归档保持小而快；B 类型 per-group 存群存档；见 ADR-007、02/03/04 |
| D-19 | 世界坐标通过可配置窗口原点映射到逻辑 sector：`local = world - O`；sector/domain 在逻辑坐标中 1024 对齐。 | 采纳 | 例如主世界高度 `[-64,320)` 取 `O_y=-64`，避免跨 y=0 撕裂；`WorldPos` 是 sector-local。见 [04](04-concurrency-and-integration.md) |
| D-20 | **合并双路径的场景分工（第三轮；第四轮修订；Q-08 树方案修订默认）**：路径 A（`provisional-contact`，整组接触验证/合并）主用于**分裂验证与树方案**（树切候选/B∩A 合并；MP2 `E_cross(P)=∅` 等价于无 B∩A 接触）。路径 B（归一化 + `ΔA+` 并集）仍是新增/批量/重建的合法替代实现；按 ADR-009，树方案下 **`ADDITION` 初始默认改走路径 A**（新树先建 → B∩A 接触合并），路径 B 作为替代/批量/实测路由。两条路径同一语义，分区/B/判定一致。 | **采纳（第三轮；第四轮修订；ADR-009 调整默认）** | 分裂验证 MP2（01 §4.2）、场景与算法（03 §5.8）、ADR-005/006/009；不改变 A/B/群/SEALED 语义 |
| D-21 | **每个合并操作两条代码路径 + 装配期按实测路由（第三轮；ADR-009 调整初始默认）**：`SPLIT_GATE` 与 `ADDITION`（local/bulk/mixed/rebuild）都提供 A、B 两条可行实现，共用请求/结果/前后处理与一致性测试；成品装配时用版本化 `MergeRouteProfile` 为每个 `(site, scenario)` 选默认路径，依据是**整次合并操作**实测成本（整组平移/扫描、切树/reroot、B∩A 接触、最终整组 B、重标号、判定；**不含逐块 B**），不在每次操作中现场测速。**无实测前初始默认：`SPLIT_GATE`→A、`ADDITION`→A（树方案；ADR-009 取代 ADR-006 的 ADDITION→B）**；路径 B 仍可被实测 profile 选中；无实测不宣称最优；路由不改变语义。 | **采纳方向；默认 A；性能/路由【待实测】** | [ADR-005](adr/ADR-005-dual-merge-paths.md)、[ADR-006](adr/ADR-006-binary-whole-set.md)、[ADR-009](adr/ADR-009-tree-driven-split.md)、03 §5.8、05 §5.12/§8 B9；无生产实现、无基准数字 |
| D-22 | **二值语义、删除 UNKNOWN（第四轮）**：`SealClass` 只有 PASSABLE/BARRIER；`SealPolicy` 只列 PASSABLE 列表，其余默认 BARRIER；StarMap 每格二值、只显式记录 PASSABLE 集合/位图；删除 unknown 位图/页/计数/极值、unknownMask、UNKNOWN 群判定、LEAK/UNRESOLVED 三态、S6/T13 现行规则。就绪快照群值只有 SEALED/OPEN；未加载/未同步/重建是 PENDING/readiness（需完整二值基线），不是逐格未知。 | **采纳（第四轮）** | [ADR-006](adr/ADR-006-binary-whole-set.md)、01 §2–4、02（二值重写）、04（就绪/PENDING）；旧 15/三值内容废止；无实现。 |
| D-23 | **B 整体运算；不逐块建 B（第四轮；Q-08 细化）**：`B_G=(⋃_{d∈D6}(A_G+d))\A_G`，一次整组平移—并集—差集；不逐 A 格、不逐候选块构造。分裂验证用整组 A 与标签的一次跨标签邻接扫描 `E_cross(P)`；接触闭包合并。**B 始终按整组生成：最终归一化群用于计数/判定；树切/新树候选群可整群临时生成 B，仅用于 `B∩A` 接触检测；绝不为每个 `P_i` 单独建 B。** `B_{P_i}∩A_{P_j}` 仅作等价判据。路径 A 改名 `provisional-contact`；路径 B/路由保留。 | **采纳（第四轮；ADR-009 细化候选整群 B）** | 用户第四轮修正；[ADR-006](adr/ADR-006-binary-whole-set.md) §5–6、[ADR-009](adr/ADR-009-tree-driven-split.md) §7、01 §4.2；取代 ADR-005 逐块 B 实现。 |
| D-24 | **Column 六向结果 + 轴向压缩（第四轮）**：每个方块 `columnAt(p)` 返回六向 HIT/MISS（六个对象、六位 hitMask），无 unknownMask；完整穿过的同轴整格/整段只需该轴存在位/极值（根线仅 min/max barrier；粗格/页只留屏障存在位），内部三轴压缩不是 API。 | **采纳（第四轮）** | 用户第四轮 Column 说明；[ADR-006](adr/ADR-006-binary-whole-set.md) §7、01 §2；02 二值重写。 |
| D-25 | **群存档独立于 StarMap 存档（用户 Q9+Q8）**：StarMap 存档只存 domain 二值存在性/Column/摘要，不含 A/B、朝向、B 类型或群数据；群存档是独立于 StarMap 与游戏存档的外置数据库/其他数据形式，**按群**保存 **A 每项 `(坐标, 活塞臂朝向 armDir)`**、根 A 与 B 锚点、B 坐标与每格 B 方块类型（必有）。 | **已确认（Q-09/Q-08）** | [ADR-007](adr/ADR-007-group-archive.md)、[ADR-009](adr/ADR-009-tree-driven-split.md)、07 Q-09；02/03/04/05 修订；未实现 |
| D-26 | **Domain StarMap 全量常驻（用户 Q6）**：单个 1024³ domain 的 StarMap 在判定前整张加载到内存；域内**没有未加载块/未加载格**；StarMap 加载与游戏存档/区块加载解耦；游戏 chunk 卸载不使 StarMap 变为 UNKNOWN/未就绪；有机制将实际世界变动同步进 StarMap。`PENDING` 仅初始化未完成/更新落后/fence/resync/故障，不来自区块未加载。 | **已确认（Q-06）** | [ADR-008](adr/ADR-008-resident-domain.md)、07 Q-06；04 修订；未实现 |
| D-27 | **先功能后性能/体积/质量指数（Q7/Q10/Q12/Q13）**：漏气指数/外壳质量暂不实现（仅保留存储冗余）；存档体积暂不作门槛；20 ms/吞吐等性能目标暂缓，不作当前功能阶段阻塞验收，先实现功能再检测/优化。 | **已确认（Q-07/Q-10/Q-12/Q-13）** | 07；05/02 仅保留计划与设计估算；不作验收承诺 |
| D-28 | **A 的有向树与双视图（Q-08/ADR-009）**：每个 A 格存活塞臂朝向 `armDir∈D6`；稳定群恰一个根，根的 `armDir` 指向 B 锚点，其余 A 指向同群父 A；沿朝向到根→B，无环；子节点由六邻格+朝向现算。A 同时维护 `A_set`（每群集合/位图：六向 shift/union/diff、B_G、B∩A、计数）与 `A_tree`（`armDir`+根/锚；切枝/reroot/合并）；`B_set` 只从 `A_set` 推导。二者同属一个 A、原子同步、互相校验；最小 `A_tree` 为每 A 3 bit 朝向 + 根/锚，不要求第二份坐标/完整指针树；Euler tour/implicit treap 为后续可选优化。群存档 A 记 `(坐标, armDir)`+根锚。 | **已确认（Q-08；ADR-009）** | 07 Q-08、[ADR-009](adr/ADR-009-tree-driven-split.md)、[ADR-007](adr/ADR-007-group-archive.md)、03 §6/§10.6；未实现/待基准 |
| D-29 | **树驱动分裂/合并（Q-08/ADR-009）**：对**每一个**从 A 消失的格 x（所有 ΔA−，不止放置格；含破壳影列失封），凡 A 邻居 y 的活塞臂指向 x 的，y 的子树被切为候选新群；x 不在 A 即为 y 的 B 锚点，y 的朝向无需改。**只要有子节点被切就触发分裂尝试**（即使非树边仍连通），假分裂/小波动由 **B∩A 相交合并**修复；无子节点（叶）不触发；x 是根时其各子树成为候选根再合并/选主树；大面积 ΔA− 用一次批量树切（不逐格 fixpoint）。合并取任意接触 `x∈A_X∩B_Y`、`y∈A_Y` 相邻；路径 `v0=旧根→…→vm=y` 按**逐边规则**：`i<m` 时 `armDir'(v_i)=−armDir(v_{i+1})`（旧子节点朝向反向，非自身取反）、`y` 指向接触点 `x`、旧根旧锚丢弃、路径外不变；直段似 180°，拐角必须用旧子方向，统一处理全部拐角。新 A **先成新树/候选群，再按 B∩A 判定独立或合并**；"扩大旧群"是"新树+合并"，非独立语义。**树方案为主；旧 R0 多源 BFS 保留为兜底/校验/oracle**；双路径保留，初始默认 `SPLIT_GATE`→A、`ADDITION`→A（路径 B 替代/批量/实测）；no per-block B。 | **已确认（Q-08；ADR-009）** | 07 Q-08、[ADR-009](adr/ADR-009-tree-driven-split.md)、01 §4.4、03 §5/§6；用户逐点确认根/拐角/根被删/批量/新树先建/双视图；未实现/待基准 |

## 5. 原始设想：哪些保留，哪些必须修正

### 5.1 保留并强化的想法

- **分层压缩空区域**：正确且关键。二值化后做成“细页状态（全 PASSABLE/全 BARRIER/混合）+ PASSABLE 位图 + 每轴屏障存在摘要 + 高层摘要”，全 PASSABLE/全 BARRIER 不分配原始数据。
- **Column 作为一等公民**：正确。它既是星封判定的原语，也是动态更新时找受影响射线段、找最近屏障的原语。我们给 Column 设计统一 API 和分层快路径，而不是只做普通方块读取。
- **位图/位集**：正确。对 1024³ 存在性，原始位图 128 MiB 是朴素上界；我们比较了用户“连续求和”的朴素做法，选择 word 位运算 + 分层摘要（见 02）。
- **A/B 双集合**：正确且有用。A 描述内部空气候选，B 描述外壳边界并保留类型，认证=检查 B 全屏障。
- **合并/分裂高频成对、切割尽量低频**：正确的工程直觉。合并比分裂便宜；我们设计快速合并路径和精确分裂重建，并把锚点远离活跃编辑区作为启发式。
- **优先级/年龄/骨干保护**：合理的内核。作为根选择、确定性 tie-break 与锚点稳定性策略保留；但不把它当作未经证明的连通性算法。
- **不卡主线程、异步、多核、原生/GPU 可尝试**：完全采纳为架构原则；具体取舍由 profile/benchmark 决定，GPU 不预设为答案。
- **独立存档、压缩、可恢复**：采纳；格式见 02。

### 5.2 需要修正或澄清的想法

| 原始想法 | 问题 | 规范化结果 |
|---|---|---|
| “三个位组成数字，等于 8 才是全封闭” | 3 位最大 7 | 6 个方向位全 1 = 63；3 个轴位全 1 = 7（D-13） |
| “只探测更新方块 6 个方向上的 6 个空气格” | 长程射线受影响范围远大于 6 个面邻居 | 6 条轴射线直到最近屏障的整段；批量取旧/新段并集（D-08, 01 §7） |
| “全封闭空气的外表面必然全是实体” | 不是恒真；若 B 只记实体，则判据是重言式 | B = `N6(A)\A`（二值下含 PASSABLE 外邻格），全屏障是**待验证条件**；星封≠气密（01 §5） |
| “B 集合全是实体就气密” | B 若只记实体或只记坐标，会漏检；二值完备世界中 PASSABLE 边界格必为确认漏气 | B 必含所有外邻格；SEALED 查 B 全部 BARRIER，否则 OPEN；`passableBoundaryCount>0 ⇔ OPEN`（D-22） |
| “B 与另一群的 A 有交集就合并” | 第一轮只按“已归一化的极大群”推导 `B∩A=∅`，误称原话永不成立 | 临时群上该条件**正确且完备**（MP0；交集⇔A-A 邻接⇒必须合并）；归一化快照中 `B∩A=∅` 只是已合完，增量合并由 ΔA+ 邻接触发；第四轮改为整组接触扫描、不逐块建 B（D-16/D-23） |
| “前者用于分裂验证；后者用途由你设计；每个合并操作两条代码路径，装配时按实测分选” | 若把两种实现当作二选一或只实现一条，会丢失分裂验证能力/性能选择空间 | 路径 A（`provisional-contact` 整组接触验证）主用于**分裂验证**（MP2）；路径 B（归一化+ΔA+ 并集）主用于**新增/批量/混合/重建**；每个合并操作 A/B 两路径统一契约；装配期按整次合并操作实测路由（D-20/D-21、ADR-005/006） |
| “每次切割群通常都带着合并 / 单次改动既分又合” | known→known 单次改动 A 单向变化；只有批量才可能同时增删 | 合并只在 A 增长时，分裂只在 A 缩减时；批处理统一按 A_old/A_new 求连通分量（D-17, 01 §7.5） |
| “只要 B 里有空气格就是漏气（OPEN）” | 旧三值世界中该空气格可能被 UNKNOWN 挡住；第四轮删除 UNKNOWN 后不再成立为反例 | **二值完备世界中该说法为真**：PASSABLE B 格必不星封、必有一向 MISS ⇒ OPEN。旧 D-15/S6 废止（D-22）。 |
| “只要最终都面向根，树能直接处理分裂” | 生成树丢非树边；环导致切树≠切图 | 保留树做索引；连通分量精确重算；动态连通性作为后续优化（03） |
| “父节点优先级严格高于/老于子节点”同时允许任意 reroot | 路径翻转会破坏单调堆序；年龄方向原话也不唯一 | 优先级只做锚点与 tie-break；树无环由显式 parent/children 维护（D-07） |
| “一个群只能有一个空气面向墙，其他必须面向空气” | 物理上多个 A 格邻墙；这是人为树不变量，不是物理事实 | 改为：每群一棵生成树，恰一个根指向相邻 B 格；其他节点指向父 A 格；邻墙格数不限（03） |
| “每个空气格都必须全封闭才进群” | 若 A 只取星封格，A 可能不覆盖整个封闭空腔？ | 对有限、6-连通、开放边界下的封闭空腔，**所有**空气格都星封，所以覆盖完整；证明见 01 命题 2。若边界/拓扑不同需重验 |
| “整条柱体一个 bit 就能做六向 Column” | 中心点另一侧方块也会置位；整线 bit 无法区分方向 | 分层摘要只回答“整段是否有屏障”；起始细页/粗格用局部扫描或下钻区分前后（02） |
| “1024³ 位图 128 MiB，所以存档肯定远低于 256 MB” | 128 MiB 只是原始存在性下界；全混合随机数据不可压，加索引会更大 | 分冷/热账本；128 MiB 是稠密最坏，典型稀疏远低；不保证所有分布都远低（02） |
| “非空气 = 实体 = 屏障” | 二值策略下默认 PASSABLE 只有空气，实际效果接近“非空气=屏障”，但仍通过可配置 PASSABLE 列表定义，而不是硬编码；未识别方块默认 BARRIER（Q-04 已答）。B 类型按群存群存档（Q-09） | 见 D-12、D-25、ADR-007 |
| “监听放置/破坏方块事件就够了” | 爆炸、活塞、实体、流体、命令、WorldEdit、生成等都会改方块 | 权威变更来源 SPI + 事件补充 + 加载对账；见 04 |
| “20ms 内算法完成”与“绝不能卡主线程”混为一谈 | 二者不是同一指标；异步可能 >20ms | 主线程 p99/p99.9 与后台收敛分别设 SLO；结果带 revision/PENDING（05） |
| “用 GPU 会更快” | 分支密集、稀疏、逐方块低延迟、PCIe/JNI 开销可能远大于收益 | 首版 CPU/Java；批量离线/大重建才考虑原生/GPU；先 profile（06） |

## 6. 架构总览（本轮骨架对应）

```mermaid
flowchart LR
    subgraph Main["Minecraft 主线程 / 适配层"]
        A["方块变更事件 / 存储事务"] --> B["形成不可变 ChangeBatch<br/>分配逻辑 revision"]
    end
    SIDE[("BlockStateView（运行期 type）<br/>独立群存档：A/朝向/B/B 类型")] --> W
    B -->|"非阻塞提交；有界队列"| Q[("变更队列 / mailbox")]
    Q --> W["Structure Worker<br/>（唯一写者 / 分区）"]
    W --> S["StarMap<br/>二值 PASSABLE 位图/状态 + 分层 Column 摘要"]
    W --> G["SealEngine<br/>A/B、气密群、树、认证"]
    S --> W
    G --> P["不可变 SealSnapshot<br/>revision + 群/气密状态"]
    P --> R["游戏逻辑 / 查询线程"]
```

- **StarMap** 持有“世界此刻是什么”的存在性事实，负责 Column；**SealEngine** 持有由 A/B 派生的气密群与认证。二者由同一个 worker 串行更新，因此不存在“星芒已更新、群还是旧状态”的并发窗口；对外只发布完整快照。
- **StarMap 只存二值分类**（PASSABLE 集合/位图，其余默认 BARRIER；无 UNKNOWN），不存全量 block-state id、B 类型或群数据；**BlockStateView/世界镜像**只在运行期被 worker 读取以更新 B type；B 类型按群持久化到独立群存档（D-18/D-25、ADR-007），查询/StarMap 归档不依赖它。
- 查询允许读到“比世界旧”的快照；`SealSnapshot.revision()` 与当前世界 revision 的差距必须可见。需要即时判定的玩法应把“未收敛”当 `PENDING`，不能拿旧 `SEALED` 冒险（见 04）。
- 本轮代码骨架模块：`starbeam-core`（几何/Column/变更/SPI 契约）、`starbeam-seal`（群与气密 API 契约）、`starbeam-reference`（只用于规格验证的朴素 oracle，**不是生产实现**）。生产实现的 `StarMap`/`SealEngine` 尚未编写，文档会明确标注。

## 7. 需求可追溯表

| 用户诉求（大意） | 落在哪里 | 当前处理 |
|---|---|---|
| 支持 1024³ | [01 §1](01-formal-spec.md#1-域与基本记号), [02 §2](02-starmap-and-column.md) | 定义、坐标、内存账本 |
| 两层小方格/大方格 | [02 §2–3](02-starmap-and-column.md) | 细页/粗格/根摘要；Q-01 已确认采用 A |
| 快速 Column，六向 1/0 | [01 §2](01-formal-spec.md), [02 §4–5](02-starmap-and-column.md) | 每个方块六向 HIT/MISS；内部轴向压缩；无 unknownMask；待实现/基准（D-24） |
| 全空跳过、复杂区块提高分辨率 | [02 §4–5](02-starmap-and-column.md) | 二值页（全 PASSABLE/全 BARRIER/混合）+ 层级摘要 |
| 位图/位集、连续求和比较 | [02 §4](02-starmap-and-column.md) | 位图位运算 vs 求和取舍；性能待测 |
| 独立存档、压缩/解压、<256 MB | [02 §6–7](02-starmap-and-column.md) | StarMap 二值 `.sbm` v2 与独立群存档（Q-09）；体积先不作门槛（Q-12） |
| 所有方块变化事件要更新 | [04](04-concurrency-and-integration.md) | 权威变更 SPI、事件覆盖与对账 |
| 全封闭空气、A/B、群、气密 | [01 §3–5](01-formal-spec.md), [03](03-seal-groups.md) | 形式化、证明、反例；Q-02/Q-03 已确认 |
| 合并、分裂、树、面向、重定根 | [03](03-seal-groups.md)、[ADR-009](adr/ADR-009-tree-driven-split.md) | **Q-08 树方案已确认**：带 `armDir` 的 A 树为主；树子节点被切触发分裂尝试，B∩A 合并 + 逐边翻转 reroot；旧 R0 BFS 为兜底/校验；双路径保留、ADDITION 默认 A |
| A 双视图：`A_set` 算 B、`A_tree` 切分/合并；群存档 A 带朝向 | [ADR-009](adr/ADR-009-tree-driven-split.md)、[01 §4.4](01-formal-spec.md)、[03](03-seal-groups.md)、[ADR-007](adr/ADR-007-group-archive.md) | 每 A 格 3 bit `armDir` + 每群根/锚；`A_set` 位图/坐标集算 B、B∩A；`B_set` 只从 A_set；一致性与回退；群存档 A `(坐标,armDir)`+根锚；待实现/基准 |
| 每个合并操作两条代码路径；成品装配按情境实测选路 | [ADR-005](adr/ADR-005-dual-merge-paths.md)、[ADR-009](adr/ADR-009-tree-driven-split.md)、[03 §5.8](03-seal-groups.md)、[05 §5.12](05-performance-and-validation.md) | 树方案主路径 A（树切/新树 + B∩A 合并）；初始默认 `SPLIT_GATE`→A、`ADDITION`→A；路径 B 仍为替代/批量/重建；双路径契约与 profile；基准/路由待测 |
| 删除 UNKNOWN、只留 BARRIER/PASSABLE；PASSABLE 仅空气、其余默认 BARRIER（Q-04） | [ADR-006](adr/ADR-006-binary-whole-set.md)、[01](01-formal-spec.md)、[02](02-starmap-and-column.md)、[04](04-concurrency-and-integration.md)、[05](05-performance-and-validation.md) | 二值分类/StarMap/Column；默认 PASSABLE=空气；旧三值内容废止；待实现 |
| Domain StarMap 全量常驻；无未加载块；游戏区块加载解耦；实际变动同步（Q-06） | [ADR-008](adr/ADR-008-resident-domain.md)、[01 §4.3](01-formal-spec.md)、[04](04-concurrency-and-integration.md)、[05](05-performance-and-validation.md) | 整域加载完成后判定；`PENDING` 仅初始化/更新落后/fence/resync/故障；chunk 卸载不改变 StarMap |
| 群存档独立；按群存 A `(坐标, armDir)`+根锚、B 坐标/类型；StarMap 存档不存 B 类型（Q-09/Q-08） | [ADR-007](adr/ADR-007-group-archive.md)、[02](02-starmap-and-column.md)、[03](03-seal-groups.md)、[04](04-concurrency-and-integration.md)、[05](05-performance-and-validation.md) | 两种存档分离；群存档外置数据库/数据形式；A 朝向必有、加载重建 A_set/A_tree；B 类型必有、不拖累 StarMap；待实现 |
| B 整体运算；不逐块建 B；分裂验证用整组接触扫描 | [ADR-006](adr/ADR-006-binary-whole-set.md)、[ADR-009](adr/ADR-009-tree-driven-split.md)、[01 §4.2](01-formal-spec.md)、[03 §5.8](03-seal-groups.md) | 整组平移—并集—差集；`E_cross(P)`/`B∩A` 整组接触；最终群整组 B 用于计数/判定，候选群整组 B 仅用于接触检测；不逐块；路径 A/B 保留 |
| Column 六向结果；同轴整格/整段可压缩 | [01 §2](01-formal-spec.md)、[02](02-starmap-and-column.md)、[ADR-006](adr/ADR-006-binary-whole-set.md) | API 六向；内部轴向存在位/极值；根线只存 min/max barrier |
| 优先级、年龄、远离玩家 | [03](03-seal-groups.md)、[ADR-009](adr/ADR-009-tree-driven-split.md) | 仅根/锚点选择/tie-break 启发式；树合法性由 `armDir`/唯一根/无环保证；不承诺自动防环 |
| 200 跨度 <20 ms、不卡主线程 | [04](04-concurrency-and-integration.md), [05](05-performance-and-validation.md) | 先功能后性能（Q-07/Q-13）：SLO/基准计划保留但不作当前阻塞门槛；1000³ 巨型仍为压力/研究 |
| 多线程/多核 | [04](04-concurrency-and-integration.md), [05](05-performance-and-validation.md) | 分区与单写者；扩展路径 |
| Rust/C++/Kotlin/Scala/JVM、原生、GPU、库 | [06](06-technology-research.md), [ADR-003](adr/ADR-003-java-native-gpu.md) | 调研结论：首版 Java 21；原生/GPU 后置 |
| “不要让我再解释不清楚的地方” | [07](07-open-questions.md) | Q-01…Q-13 已由用户答复并记录；Q-08 树方案已详细论述并确认（ADR-009）；剩余为实现/调参项 |

## 8. 本轮可执行产物与“未完成”边界

本轮交付：

- `docs/`：本套设计与 ADR（[ADR-001](adr/ADR-001-java-maven-modular-monolith.md)、[ADR-002](adr/ADR-002-a-b-semantics.md)、[ADR-003](adr/ADR-003-java-native-gpu.md)、[ADR-004](adr/ADR-004-dynamic-connectivity-mvp.md)、[ADR-005](adr/ADR-005-dual-merge-paths.md)、[ADR-006](adr/ADR-006-binary-whole-set.md)）。
- `starbeam-core`：常量、坐标/方向/Column 位掩码与射线区间值类型、`StarMapSnapshot`/`BlockStateView` 读契约、变更批次与 `SealPolicy` 契约。
- `starbeam-seal`：`SealState`、`SealGroupView`、`SealSnapshot`、`BoundaryCell`、`GroupId` 等公共读 API 契约。`StructureEngine`/`SubmitResult`/`SealQueryService`/`PublishedState` 等完整集成接口是 [04 §9](04-concurrency-and-integration.md) 的下一轮提案，**不在当前代码骨架中**。
- `starbeam-reference`：**测试用暴力参考模型**，可直接计算小图的 Column、射线段、A、B、群、SEALED，作为后续实现的第一把标尺；不面向 1024³，不用于生产。
- **旧参考实现/测试是历史版本**：`starbeam-core`/`starbeam-seal`/`starbeam-reference` 与当前 21 个测试仍按 v0.1 三值/UNKNOWN/unknownMask 实现，**尚未迁移到第四轮二值语义**；`mvn -o test` 通过只说明旧版本自洽，不能作为新语义验收。生产与参考代码的删 UNKNOWN、二值 StarMap/Column、整体 B、整组接触验证和测试重写属于后续实现任务。
- **规模与性能（Q-13/Q-07）**：1024³ 全图存储/Column/归档是设计目标；200 跨度是性能想法的参考规模，但**先实现功能，再检测/优化**；1000³ 巨型内部为压力/研究，不承诺实时精确分裂或 20 ms。Q-12 体积暂不作门槛。

尚未完成、下一轮再做：

- 生产级 `StarMap`（位图/摘要/序列化/压缩/并发安全读）。
- 删除 UNKNOWN/三值模型：二值 StarMap/Column、整体 B 与整组接触验证、参考 oracle/测试重写（第四轮新增待办）。
- 生产级 `SealEngine`（增量更新、局部重建、树、快照、worker）。
- 基准测试（JMH/自研 harness）、200 跨度实测、优化（原生/GPU 与否）。
- Paper/服务端适配器与真实事件对接。
- 外壳质量/漏气指数公式。

## 9. 与用户沟通的基调

用户的原始表达信息量大，而且很多判断（连续求和、树形分裂、优先级）是带着良好直觉的草稿，不是不可质疑的规格。我们的职责是：

1. **认真听懂目标**：要的是能在太空生存服务器里实时判定气密结构、支撑巨大区域、够快、不卡主线程；不是论文表演。
2. **不照单全收，也不轻易否定**：保留树/优先级/合并分裂的合理内核，明确指出需要补强的精确定义与反例。
3. **每个高影响取舍都给默认值、影响和确认入口**：见 [07](07-open-questions.md)。用户可以只回答“用默认”，或指出某个语义不对。
4. **用可执行证据说话**：参考 oracle、测试、基准计划优先；本轮没有实测就不报数字。
