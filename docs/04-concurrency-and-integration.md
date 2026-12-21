# 04 · 并发管线、快照一致性与 Minecraft 接入（二值修订版）

> **1.1 状态（2026-12-21）— 历史文档：** 本文 §2.5 的 A 双视图/树驱动群维护、基于树/根锚的 worker 描述已被 [ADR-010](adr/ADR-010-tree-free-flood-v1.1.md) 与 [docs/10](10-v1.1-architecture.md) 取代。**仍有效**：单写者/有界队列/发布与 freshness/epoch/policy/resync、区域模型、事件覆盖与注入、PENDING=生命周期（非真值）。**1.1 更新**：无树页拓扑/群内多源洪水、B 惰性精确（`isOpen` 在引擎层无 PENDING）、`SyncCoalescer` 延迟合并（非 quiescent 不做陈旧 diff）、`BatchResult` 1.1 指标；运行时当前未新增 `TOPOLOGY_PENDING`/`BOUNDARY_PENDING`。现行见 [IMPLEMENTATION.md](../IMPLEMENTATION.md)、[GUIDE.md](../GUIDE.md)、[docs/10](10-v1.1-architecture.md) §8/§10/§12。

> **实现现状（2026-12-19 深夜，第二轮性能优化后）：** `StarbeamRuntime`、CoreProtect/BentoBox 桥、warm-load、公共 `StarbeamAPI` 已实现并实机验证；读一致性为 engine 锁内校验 published 引用/revision（不是深 COW 历史快照）；详见 [IMPLEMENTATION.md](../IMPLEMENTATION.md)。


> 状态：第一轮设计基线（v0.1，2026-12-18）；第二、三轮补充；**第四轮（2026-12-19）二值修订**；**本轮（2026-12-19）用户答复对齐（Q-01…Q-13）与 Q-08 树方案采纳（[ADR-009](adr/ADR-009-tree-driven-split.md)）**：按 [ADR-008](adr/ADR-008-resident-domain.md) 确立**领域 StarMap 全量常驻、与游戏 chunk/存档加载解耦**；按 [ADR-007](adr/ADR-007-group-archive.md)/[ADR-009](adr/ADR-009-tree-driven-split.md) 确立 **StarMap 存档（仅二值存在性/Column，无 A 朝向/`A_tree`）与独立群存档（A `(坐标, armDir)`+根锚、B `(坐标, 类型)`）分离**；`SealPolicy` 默认 PASSABLE 列表 = 空气 only（水/岩浆/玻璃/门/植物等全部 BARRIER）；性能/体积/质量指数按用户 Q-07/Q-10/Q-12/Q-13 后置。本版仍按 [ADR-006](adr/ADR-006-binary-whole-set.md) 与 [01 形式化规格](01-formal-spec.md) 删除逐格 `UNKNOWN`、`unknownMask`、`GOOD/LEAK/UNRESOLVED` 三态与 S6/T13 现行反例；StarMap、Column、B 与判定均为二值；`SealState ∈ {SEALED, OPEN}`；`PENDING` 只来自整域初始化/恢复未完成、更新未消化/落后、fence/resync、故障恢复。**本轮没有生产实现，也没有任何实测吞吐/延迟数据；文中的接口是草案，不是已实现 API。** **Q-08 树方案已详细论述并确认：树驱动分裂/合并为主设计（A 双视图 `A_set`/`A_tree`；树切候选 → B∩A 合并；`ADDITION` 初始默认 A；旧 R0 多源 BFS 降为兜底/校验/oracle）；A 朝向/根锚/树/合并结果均未实现、无实测。**
> 范围：主线程/适配层 → 不可变 `ChangeBatch` → 有界队列 → 单写者结构 worker → 二值 `StarMap`（整域常驻）+ `SealEngine` → 不可变 `SealSnapshot` → 查询/游戏逻辑；以及 **ADR-009 树驱动群维护（A 双视图 `A_set`/`A_tree`、树切候选、B∩A 合并/reroot、新树先建后并、R0 BFS 兜底）**、权威 delta 与同步、整域初始/恢复加载、版本一致性、对账、恢复、运维、独立群存档的持久化边界与未来 Paper 适配草图。**游戏 chunk 生命周期不属于 StarMap 的就绪/覆盖/基线切换语义。**
> 证据约定：**[定义]** 术语/契约；**[已证明]** 在文中假设下由定义推出；**[设计选择]** 本轮采用的工程取舍；**[待验证]** 需要基准/原型；**[待确认]** 需产品/用户决定；**[外部事实 E1/E2/E3]** 官方文档/源码/社区旁证，见 [research/integration-notes.md](research/integration-notes.md)。检索日期 2026-12-18，Paper API 基线 1.21.8；服务器尚未建成，**事件触发矩阵均未在真实服务端实测**。
> 关联：[00 需求与决策](00-requirements-and-decisions.md) · [01 形式化规格](01-formal-spec.md) · [02 存储与 Column](02-starmap-and-column.md) · [03 气密群动态维护](03-seal-groups.md) · [05 性能与验证](05-performance-and-validation.md) · [06 技术调研](06-technology-research.md) · [07 问题答复](07-open-questions.md) · [ADR-005 双路径合并](adr/ADR-005-dual-merge-paths.md) · [ADR-006 二值/整体 B](adr/ADR-006-binary-whole-set.md) · [ADR-007 群存档独立](adr/ADR-007-group-archive.md) · [ADR-008 领域常驻](adr/ADR-008-resident-domain.md) · [ADR-009 树驱动分裂/合并](adr/ADR-009-tree-driven-split.md) · [集成调研笔记](research/integration-notes.md)
> **迁移状态**：`starbeam-core`/`starbeam-reference`/`starbeam-seal` 的参考实现与现有测试仍是 v0.1 三值语义，尚未迁移；旧测试通过只说明旧版本自洽，不能作为新语义验收（ADR-006 §后果）。02（`.sbm` v2 格式）、03（群算法/群存档 schema）、05（验证计划）的本轮配套修订以各自文档为准；凡与 ADR-006/ADR-007/ADR-008/ADR-009/01 冲突的旧三值、UNKNOWN、LEAK/UNRESOLVED、chunk 生命周期就绪、StarMap sidecar 段落均视为已废止，不得作为实现或测试门禁。**ADR-009 的 A 双视图（`A_set`/`A_tree`）、`armDir`、树驱动分裂/合并、树切候选、B∩A 合并/reroot 与群存档 `(坐标, armDir)` 均未实现/未迁移；03 本轮修订（重写中）的树驱动/群存档内容以 ADR-009 与 03 最终文本为准；旧 03 §6 “树仅可选/草案、树不决定分裂、split gate 否决树切候选”等表述由 ADR-009 取代。**


## 0. 结论摘要（先读这里）

1. **Core 不依赖任何服务端。** `Starbeam runtime` 只看到“局部坐标 + 不透明 state id + `SealPolicy` + 权威世界快照/变更流”；不认识 Bukkit、Paper、NMS 或某个世界对象。Minecraft 适配层是未来工作，放在 core 之外，通过 SPI 接入；服务器尚未建成，本轮只定义 SPI 与伪代码。测试可用合成 delta/快照驱动同一个 engine，不启动 Minecraft。
2. **主线程只做最小工作**：拷贝坐标与 state id、同坐标合并、封批、非阻塞 `submit`；不读 Column、不做群/树切/reroot/B∩A 合并/精确 BFS、不压缩、不序列化、不写盘、不等 worker。`submit` 在批次拷贝完成后的实现路径应接近常数；主线程开销与后台收敛是**两套独立指标**（§3.5）。
3. **端到端发布点只有一个，且只发布完整二值基线**：每 domain 一个 `Structure Worker`（单写者）串行更新 `StarMap` 与 A 双视图 `A_set`/`A_tree`、B/群/判定（同一批原子更新；B 只由 `A_set` 推导；树切/reroot/B∩A 合并见 §2.5），成功后把 `StarMapSnapshot` 与 `SealSnapshot` 一起放进同一个 `PublishedState`，经**一个原子引用**发布。读者只读已发布对象；`StarMap` 与 `SealSnapshot` 必须同 revision、同 epoch、同 policy，不能混读（§2、§6）。**不存在“部分发布”的 `PublishedState`**：进入 A/B/群计算与发布的前提是该 domain 的完整二值分类基线；**领域 StarMap 全量常驻**——整域加载/构建完成后，W 内每个格都有确定二值分类，**域内没有未加载块/未加载格**；构建中间数据只在适配层/Builder 的 staging 中，不进入正式 `StarMap`。
4. **revision 在提交边界由 engine 分配**（按当前骨架 `ChangeBatch` 不带 revision）：`acceptedRevision()` 是“已接受/已 fence 的水位”，`appliedRevision()` 等于 `snapshot().revision()`。正常时二者相等；**不相等就意味着有 PENDING**。队列满/缺口/基线失效产生 **fence revision**：它没有 delta，`accepted` 前进而 `applied` 不动，直到用一份完整二值基线完成 resync barrier（§3、§5）。
5. **“当前答案”必须过 freshness gate**：`status == RUNNING`、`epoch`/`policy` 匹配、`acceptedRevision == appliedRevision == snapshot.revision()`、无未完成 resync，且快照来自已整域加载/校验的完整二值基线，才可把结果判为当前。满足时给出 `Current(SEALED 或 OPEN)`；否则为 `Pending`（可恢复：整域加载/重建/追赶/等待超时）或 `Unavailable`（失败/关闭/身份不匹配/越界/内部不一致）。**没有 `UNKNOWN` verdict**。提交后立刻查询必然先得到 `PENDING`；需要立即判定的玩法在非主线程 `awaitCurrent`，超时仍为 `PENDING`，默认不拿旧 `SEALED` 冒险（§3.4、§6.4）。
6. **判定是二值的，且只依赖完整基线**：`SEALED(G) ⇔ ∀q∈B_G: κ(q)=BARRIER`；否则 `OPEN`。在二值完备世界中 `passableBoundaryCount()>0 ⇔ OPEN`：B 中任一 PASSABLE 格必不星封，是确认漏气口。**运行期** B 项记录坐标、二值 `SealClass`，并由同 revision 的 `BlockStateView` 提供 `type`/`stateId`（缺失时运行期暂为 `Classified`）；**持久化的 B 方块类型属于独立群存档（ADR-007），每个 B 格必有类型，不是 StarMap 的可选 sidecar**。没有 `Unknown`、`GOOD/LEAK/UNRESOLVED` 三态，也没有 `unknownBoundaryCount`/`unresolvedBoundaryCount`/`leakBoundaryCount`。**旧的 S6/T13 只在三值模型成立，现随 UNKNOWN 删除，仅作历史，不得进入实现/测试门禁。** `SealState` 只有 `SEALED/OPEN`；`PENDING` 是查询/生命周期状态，不是群真值，也不会写入已发布快照的 `state()`。
7. **背压不阻塞 tick，也绝不静默丢批次**：队列满时 `submit` 返回 `Overloaded(fenceRevision, cause)`；engine 进入 `RESYNCING`，fence 后的普通 `submit` 一律被拒绝/要求重试，**不允许跳过缺口应用后续 batch**；所有 current 查询 `PENDING`，直到用权威整域快照完成**完整二值基线**的 resync barrier。适配层先在 tick 内合并同坐标变更以减少压力；超大 WorldEdit/爆炸走事务 fence + 重建/整域基线（§4、§5）。
8. **批 = 一个提交事务/一个 tick 的最终状态，是原子可见单元**。批内同坐标多次修改按“首次 before、最后 after”合并，中间态对读者不可见，也不逐个回放；A/B/群/判定按批前/批后完整状态重算（01 §7.2；01 §7.5）。旧值校验失败（重复/乱序/漏报）在严格模式下触发 fence+resync；回滚/撤销是新的已提交 delta，世界整体恢复/替换是**新 epoch + 整域重建**（§4、§7.7）。
9. **并发策略：先正确，后并行**。MVP 一个 engine = 一个逻辑 `DomainKey`（1024³）= 唯一写者；多 domain/多世界 = 多个彼此独立的 engine（天然并行、无共享可变状态）。**跨 domain 不合并群**；开放边界下跨越 domain 的空气/建筑不会被误报 SEALED（只会无群或 OPEN），跨边界建筑首版不支持，必须由更大的逻辑 domain 覆盖。domain 内并行只允许“只读预计算/整域基线的分片构建 + 单写者合并”；不得让两个 worker 同时写同一 `StarMap`/群/`SealSnapshot`。何时扩展、如何避免死锁/双写见 §6.7。
10. **权威变更来源 = 服务器存储/事务提交后的 delta + 能覆盖整个 domain 的权威整域数据与同步机制**。真实 before/after state id 由提交层发出；同时必须有机制把游戏世界中的**实际变动**同步进 StarMap（同步延迟产生更新滞后）。**StarMap 的加载与游戏存档/区块加载分离**：游戏 chunk 加载/卸载、玩家视野、原版存档读取不决定 StarMap 的常驻/就绪状态；游戏 chunk 卸载**不**把 StarMap 区域变为 UNKNOWN、不卸载/不失效 StarMap、不触发 PENDING/基线切换。**Paper/Bukkit 事件只是提示**：它们是 pre/intent/cancellable 语义，且覆盖不全；`BlockPhysicsEvent` 官方明说邻接变化可能没有逐格事件，`BlockDestroyEvent` 明说不覆盖 set-to-air/落叶/活塞回缩；命令、插件 API、WorldEdit `rawSetBlock`、结构模板等没有完整的逐格提交事件。只监听 `BlockPlaceEvent`/`BlockBreakEvent` 会漏掉墙体被活塞/爆炸/命令/WorldEdit 移除等情形，引擎可能继续报旧 `SEALED`。**事件-only 的 Paper 适配只能算 best-effort，不能作为气密门禁的 sound 依据**；必须做事件后区域对账，或使用提交层 hook（§7）。
11. **未加载/未同步/未就绪不是格子状态，域内也没有“未加载块”。** 按 ADR-008：正式 A/B/群/判定与发布只接受**整域加载/构建完成的完整二值 domain 基线**。`STARTING`/`REBUILDING`（整域初始加载/恢复/重建）与 `RESYNCING`（更新缺口/失效重建）期间服务层返回 `PENDING`（或不可用）；**PENDING 只来自整域初始化未完成、更新未消化/落后 accepted、fence/resync/重建、故障恢复**，不来自游戏 chunk 未加载/卸载。原始存储的缺省 BARRIER（`ALL_BARRIER` 空 PASSABLE 集）只是表示，不是“已确认基线”，**不得**据此发布 SEALED。加载/恢复/策略切换是整域构造并原子切换完整二值基线/新 epoch，或整域重建；**不是**逐格 `unknown→known`，也**不是**按 chunk 覆盖/基线切换。**旧“默认未知页/受信任缓存模式”二选一、以及“chunk 加载→known / 卸载→UNKNOWN 或基线切换”全部退役**（§7.4）。
12. **两种存档独立：世界存档是权威；`.sbm` v2 与群存档都是派生的独立资产。** 世界存档/存储事务日志是权威。**StarMap 存档 = `.sbm` v2，只承载 domain 的二值存在性/Column/摘要与绑定/校验元数据**：不含 A/B 集合、A 朝向/`armDir`、`A_set`/`A_tree`、B 类型、群树/锚点，**没有 `.sbt`/B 类型 sidecar/可选 B 类型表**。**群存档 = 独立于 StarMap 存档与游戏存档的外置数据库或其他数据形式**：按群保存 **A 每项 `(坐标, armDir)`**（活塞臂朝向，3 bit 六向之一）、**根 A 与 B 锚点**、**B 每项 `(坐标, 方块类型)`（类型必有字段）**及绑定/校验元数据；**不要求持久化 `A_set` 位图**；加载时由 A 坐标重建 `A_set`、由 `armDir`+根锚重建 `A_tree` 并校验（ADR-009）；不是 `.sbm` 的附件。运行期 `BlockStateView`/世界镜像只为更新提供类型；持久化 B 类型写群存档。warm-load `.sbm` v2 仅当 `formatVersion=2`、`writerSessionId`、`worldDurableToken/worldDurableSequence`、policy/mapping hash、state schema 与权威世界持久化点匹配且完整性校验通过；warm-load 后仍须重算 A/B/群/判定、重建/校验 `A_set`/`A_tree` 并 verify；**不能从磁盘直接恢复出“当前 SEALED”**。群存档恢复需单独绑定校验并与当前 StarMap 二值分类/A/B 一致；`A_set`/`A_tree` 重建校验失败或缺失 → 拒绝该记录/按当前 A 重建合法树，不以旧群存档直接报 SEALED（§7.6、§7.7、§8、03）。
13. **性能/体积/质量指数后置（用户 Q-07/Q-10/Q-12/Q-13）。** 用户明确“先做功能，再检测/优化”；**20 ms、后台收敛、吞吐、冷/热内存、存档体积、漏气/外壳质量指数都不是当前功能阶段的阻塞验收门槛**。20 ms 等仅作为用户原始期望/后续测量与优化目标保留在 [05](05-performance-and-validation.md)，不承诺、不虚报；**漏气/质量指数本轮不实现、不定义公式**，只在群存档保留 B 类型等冗余数据；存档体积估算只作设计参考。**本轮不编造任何性能数字/基准结果**；主线程“不卡 tick、不做重活”仍是功能架构要求（§3、§10）。
14. **Q-08 已答复并采纳：树驱动分裂/合并为主设计（[ADR-009](adr/ADR-009-tree-driven-split.md)）。** A 是同一集合的两个视图：**`A_set`**（每群 A 成员的集合/自适应位图或有序坐标集；六向 `shift`/并集/差集/交/计数；**B 只从 `A_set` 推导**）与 **`A_tree`**（每 A 的 `armDir`（活塞臂朝向）+ 每群根/锚；切枝/reroot/合并；最小版只存 3 bit/A 朝向与根锚，`parent`/`children` 由六邻格+朝向现算），二者同批原子更新、相互校验；`B_set` 是可缓存派生视图。每个从 A 消失的格 `x`（**全部 ΔA−**，含破壳导致影列失封的 A 格，不只是放置格）若使 A 邻居 `y` 的 `armDir(y)` 指向 `x`，则 `y→x` 树边被切、`y` 的子树成为候选群并**触发分裂尝试**（即使 A 邻接图仍连通；叶被删不触发；根被删则各子树成为候选根；大面积 ΔA− 用一次批量树切）。候选/主群按 **B∩A 接触**合并（reroot 按逐边规则，旧根锚丢弃）；无接触才是独立群；新 A **先成新树，再按 B∩A 判定独立或合并**（“扩大到旧群”= 新树 + 合并，不是独立语义）。旧 R0 多源 BFS 降为**兜底/校验/oracle**，不再是主叙述。
15. **合并双路径与路由（ADR-009 修订初始默认）。** 路径 A（`provisional-contact`：临时群 + 整组 B∩A 接触合并）与路径 B（`normalized-delta-union`：归一化 + ΔA+ 并集）都保留；`SPLIT_GATE`→A；**`ADDITION`（local/bulk/mixed/rebuild）初始默认改为 A（树优先 + B∩A 合并）**；路径 B 仍是替代/批量/重建方案，可由装配期 `MergeRouteProfile` 按实测选择。无实测前不宣称 A/B 谁最优；不逐块构造 B；split gate 的 `E_cross(P)`/B∩A 等价保留为验证/合并含义。

**本轮采用的取舍（一句话版）**：单 domain 单写者、**树驱动群维护（`A_set`/`A_tree` 双视图；树切/B∩A 合并；R0 BFS 兜底）**、**领域 StarMap 全量常驻**、整域完整二值基线才可计算/发布、不可变快照原子发布、revision 水位 + freshness gate、fence + resync barrier、事件只作提示、权威提交日志 + 同步机制 + 权威整域基线、整域未就绪即 PENDING/不可用、二值判定（PASSABLE 边界即 OPEN）、失败即关闭（绝不从残缺基线报 SEALED）、先正确后并行、StarMap 存档与群存档分离。

---

## 1. 范围、角色、假设与术语

### 1.1 组件与职责边界

| 层 | 归属/状态 | 负责 | 不负责 |
|---|---|---|---|
| **Starbeam core/contracts** | 本轮骨架已有：`starbeam-core`、`starbeam-seal` 的契约；**其参考实现/测试仍为旧三值，待迁移** | `WorldPos`、`Revision`、`BlockChange`、`ChangeBatch`、二值 `SealPolicy`/`SealClass`、`StarMap`/`BlockStateView` 读契约、`ColumnResult`（六位 `hitMask`）、`SealSnapshot`/`SealGroupView`/`SealState{SEALED,OPEN}`/`BoundaryCell`（`Known`/`Classified`）/`GroupId`、群存档端口（A `(坐标, armDir)`、根锚、B `(坐标, 类型)`；ADR-007/ADR-009） | 不依赖 Bukkit/Paper/NMS；不读世界；不写存档；不保存未知格/未知位图；不把群数据塞进 StarMap |
| **Starbeam runtime** | **本轮只是设计**（生产 `StarMapStore`/`SealEngine`/worker 未实现） | 单写者 worker、有界队列/控制流、整域完整二值基线的安装与 COW 应用、A 双视图 `A_set`/`A_tree`、B/群/判定（树切、B∩A 合并/reroot）、`PublishedState` 原子发布、resync/rebuild、checkpoint/journal、指标；在稳定/发布点把群数据交给独立群存档 | 不直接监听 MC 事件；不拥有世界存档；不依赖游戏 chunk 加载；不发布残缺基线；不把 `.sbm` 当群存档 |
| **适配层（未来）** | 设计 + SPI；**本轮不实现** | 世界窗口/维度映射、state id 表、提交层 delta 或事件提示、tick 封批、**运行期同步/对账**、整域初始/恢复基线加载编排、server 重启/epoch、把权威整域基线交给 engine、把运行期 B 类型提供给 worker | 不把游戏 chunk 加载/卸载当作 StarMap 就绪/覆盖/基线切换；不在主线程做算法；不用事件猜测最终状态当权威；不直接写 engine 内部结构；不把未同步/未对账当逐格 UNKNOWN |
| **服务器存储 / 世界镜像（未来）** | 未来服务器设计约束；**服务器尚未建成** | 在事务提交后发出完整 delta（真实 before/after）；提供**不依赖游戏 chunk 加载**、与 revision 一致的权威**整域完整二值基线/世界快照**（来自保存/镜像/提交日志）；提供 world durable token/sequence；保存 `.sbm` v2 与独立群存档（或由持久化层写） | 不依赖 Starbeam 才能正确存世界；Starbeam 只是派生消费者；不能以“chunk 未加载”为由缺整域基线 |
| **游戏逻辑 / 气闸** | 使用方 | 通过 `SealQueryService` 取得 `Current` 结果；`Pending`/`Unavailable` 时延迟/拒绝/提示；超时策略由产品定 | 不直接读 `StarMapStore`、不绕过 freshness gate 使用旧快照、不把 `PENDING`/历史快照当 SEALED |
| **持久化：`.sbm` v2 / 独立群存档 / 可选 journal** | 02 + 03 + 04 约定 | `.sbm` v2 只存 StarMap（二值占用/Column/摘要 + 绑定/校验元数据）；**独立群存档**（外置 DB 或其他数据形式，**不是 `.sbm` sidecar**）按群存 **A 每项 `(坐标, armDir)`、根 A 与 B 锚点、B 每项 `(坐标, 方块类型)`（类型必有）** 与绑定/校验；`A_set` 位图不要求持久化；可选 journal 加速恢复 | 不是最终世界权威；不能越过世界存档的持久化点声称当前 SEALED；群存档不拖慢 StarMap 加载/压缩；`.sbm` 不承担 B 类型；v1 三值归档不被当作当前基线 |

> **两种存档独立（ADR-007 / Q-09）**：StarMap 存档可单独用于存在性/Column 查询与重建；群存档可按群读取/恢复 A `(坐标, armDir)`+根锚、B `(坐标, 类型)`，加载时由坐标重建 `A_set`、由 `armDir`+根锚重建 `A_tree` 并校验；不依赖 `.sbm` 的内部格式，也不作为其附件。二者都绑定同一 domain 身份/版本语义（domain/world/epoch/revision/policy/mapping），恢复时各自校验；不能把群存档内容写进 `.sbm`，也不能让 StarMap 加载依赖群存档。


**Core 独立运行 [设计选择]**：`StructureEngine` 的输入只有 `ChangeBatch`、基线/重建命令、权威快照源；输出只有状态与 `SealSnapshot`。它不需要 Minecraft 才能测试：`starbeam-reference` 的 oracle 可直接驱动参考实现（**待迁移到二值**）；未来可用合成/回放日志做并发与崩溃测试。适配层和 Paper 类型不进入 `starbeam-core`/`starbeam-seal` 的公开契约。

**部署形态**：首版目标为**同 JVM 内嵌**（engine 在服务端进程内，独立线程；适配层在主线程）。离线/旁路进程（sidecar）不在本轮范围；若未来采用，`EpochId`、durable token、有序 delta 流与重启协议仍然适用，但网络分区/重连需要另行设计。GPU/原生加速（06）不改变本管线；只可能替换 worker 内部的纯计算段。

### 1.2 正确性所依赖的假设（A1–A8）

> 下面每条都是**契约/假设**。违反它的后果与检测方式写在一起；这是 04 中“sound”结论的边界。

| 编号 | 假设 | 若违反 | 检测/兜底 |
|---|---|---|---|
| **A1 单写者提交** | 一个 domain 的已提交世界批次由唯一适配层序列按提交顺序交给 engine；`revision` 顺序 = 权威世界提交顺序；不并发绕过 engine 改世界（Paper 主线程模型为基线；多区域线程/Folia 需另设 sequencer，不在本轮） | 乱序/并发写 → 旧值校验失败或静默分歧 | engine 校验连续 revision 与 old-state；失配 → fence/resync；多线程服务端需先实现提交排序 |
| **A2 完整性（最关键）** | 每个影响 domain 的方块状态变化，要么被提交（或在 resync 完整基线内），要么适配层调用 `reportGap`；不存在未报告的 mutation；且适配层/存储能在任何需要 current 结论的时刻提供覆盖整个 domain 的完整二值基线（**独立于游戏 chunk 是否加载**）或明确报告基线失效 | **引擎无法凭自身发现**：可能保留旧 SEALED；或把残缺地图当作完整基线 | 权威提交层 delta + 整域完整基线/同步机制是唯一硬来源；事件-only 必须对账并标为 best-effort；周期性 verify/抽样 diff；`reportGap`/`invalidateBaseline` |
| **A3 真实值与二值策略** | `beforeStateId`/`afterStateId` 是该提交点真实旧/新状态；state 映射与 `SealPolicy`/state schema 一致；`SealPolicy` 是**二值全覆盖**（PASSABLE 白名单；未列入/未映射 → BARRIER），不返回“无法判断”；同一 `PolicyVersion` 下分类确定 | 错误状态 → 错误分类/群；用旧策略分类新状态 | state schema 绑定；旧值/分类校验；policy 版本 hash；不匹配 → 重建/重新分类；未映射状态计数（默认 BARRIER，仅诊断） |
| **A4 原子批语义** | 一个 `ChangeBatch` 是同一 tick/事务的最终状态集合；批内中间态不对读者可见、不逐个回放；同坐标 last-wins | 中间态错误地用于群判定 → 虚假 SEALED/OPEN | 适配层 tick 封批；engine 按集合合并；批前/批后重算；测试验证顺序无关性 |
| **A5 主线程与读者纪律** | 主线程不阻塞、不篡改已提交 batch/快照；读者只用不可变快照/`PublishedState`，不读 worker 内部对象；不把历史快照当 current | 撕裂读/旧结论误用 | 不可变+原子引用；`PublishedState` 一体发布；freshness gate；API 不暴露 `StarMapStore.current()` |
| **A6 版本/身份** | 每次世界实例加载/重启/全量重建按策略分配新的 `EpochId`；`PolicyVersion`/状态 schema 固定；世界窗口/domain 映射固定；升级走完整重建/迁移 | 旧快照/旧策略/旧坐标混用 | epoch/policy 匹配；升级重建；`DomainKey` 校验；旧快照拒绝为 current |
| **A7 失败即关闭** | worker 异常、OOM、损坏、验证失败、resync 失败 → 停止发布新鲜结果；查询降级为 `Pending`（可恢复处理中）或 `Unavailable`（失败/关闭/身份不匹配），**绝不 SEALED** | 带病继续 → 错误结论 | 状态机 FAILED/DEGRADED；freshness gate 查 status；从权威世界完整重建；fail-stop |
| **A8 全量常驻、二值完备与就绪** | 正式计算/发布的输入是**整域常驻**的完整二值基线：W 内每格只有 BARRIER/PASSABLE，**域内没有未加载块/未加载格**；游戏 chunk 加载/卸载、玩家视野、原版存档读取不改变 StarMap 的常驻/就绪/分类（ADR-008）。未同步/更新落后/未就绪是**快照/epoch 的 readiness**，不是格子状态；整域初始加载/恢复/重建走完整基线构建、原子切换或整域重建 | 把未同步变动当已确认；把游戏 chunk 未加载/卸载当 StarMap 未就绪；把残缺基线当完整基线 → 虚假 SEALED；把默认 BARRIER 当已确认 | 整域就绪 gate（非 RUNNING 不发布/不返回 Current）；`StarMapSnapshot` 只能由整域完整基线 Builder 产生；raw 默认 BARRIER 不是基线；同步缺口 → `reportGap`/`invalidateBaseline`；测试/verify 覆盖“残缺基线不得发布”“chunk 生命周期不改变 StarMap”；`PENDING`/不可用优先 |

> **重要边界**：engine 能保证的是“**在它收到的完整二值基线与完整输入上**，SEALED/OPEN 的判定 sound，且未就绪、未收敛、基线失效或失败时不报 SEALED”。它**不能**独自证明 A2（世界没有漏报、基线覆盖全域）。A2 由服务器的提交层设计、权威存储、适配层对账与测试矩阵保证；这也是为什么 04 不把 Paper 事件监听当作权威来源。
>
> **二值策略的语义取舍**：未列入 PASSABLE 列表的状态默认 BARRIER，可能把未知模组空气当成墙；这是用户已采纳的二值取舍（ADR-006 §后果）。若玩法需要“部分已知/保守未知”，必须另建显式外部覆盖层，不能作为 StarMap 的第三类格；本管线不提供逐格未知回退。

### 1.3 术语（与 00/01/02/03 对齐）

| 术语 | 含义 |
|---|---|
| 逻辑坐标 / sector | `WorldPos` 的 `[0,1024)³` 是**逻辑坐标**。适配层配置世界窗口原点 `O`，`local = world − O`；例如 overworld `O = (0,−64,0)` 让 `world y=−64 ↔ local y=0`，整段 `[−64,320)` 在同一逻辑 domain。世界高度/负 Y 不直接当 sector 坐标（00 D-19）。 |
| `DomainKey(worldKey, origin)` | 一个逻辑 1024³ domain：`worldKey` 标识世界实例（维度 key + world UID/不透明 ID），`origin` 是本 domain 的 `local (0,0,0)` 对应的世界坐标。`SectorKey` 仅作逻辑分片标签；`StarMap`/`SealSnapshot` 的 `WorldPos` 始终是 domain 局部坐标。 |
| `EpochId` | 一次世界实例/engine 生命周期（加载、重启、重建）的唯一标识；用于拒绝旧世界/旧 engine 的快照与延迟消息。本轮骨架未含；集成层提案（§9）。 |
| `PolicyVersion` / `PolicyFingerprint` | 二值 `SealPolicy` 的语义版本/指纹（`policyHash`、`blockStateMappingHash`；见 02/§7.6）。policy 或 state 映射变化会改变 A/B/群/判定，必须整域重建/重分类；没有 unknown policy。 |
| `Revision` | 逻辑版本，**不是 Minecraft tick**。由 engine 在提交边界分配；单调、连续（每个被接受的版本化输入占一个 revision）。 |
| `acceptedRevision()` | engine 已接受/已 fence 的最高 revision（含 `Overloaded`、`reportGap`、`invalidateBaseline` 的 fence）。 |
| `appliedRevision()` | 已完整应用并发布的最高 revision，恒等于 `snapshot().revision()`；`acceptedRevision >= appliedRevision`。 |
| `PublishedState` | 一次原子发布的完整只读组：`revision + epoch + policyVersion + StarMapSnapshot + SealSnapshot`。由构造保证来自**完整二值 domain 基线**；不存在 partial PublishedState。读者从同一个对象取 Column 与群/判定结论。 |
| `ChangeBatch` / `BlockChange` | 不可变、有序的已提交变更集合；`BlockChange(pos, beforeStateId, afterStateId)`（provenance 目前挂 `ChangeBatch.origin`；若未来下沉到单条，语义不变）。 |
| `BlockStateView`（运行期类型视图） | 与快照同 revision 的**运行期类型源**（02 §9.2：`OptionalInt blockStateAt(WorldPos)`）；**不是 StarMap sidecar、不是持久化存档的一部分**。缺条目只表示该坐标的 **state id/type 运行期不可得**（B 项暂降为 `Classified`），**不是**格子分类未知、不代表 UNKNOWN、不影响 SEALED/OPEN 判定；**持久化 B 类型必须由独立群存档保证（每个 B 格必有类型）**，运行期缺失不能写成满足 ADR-007 的群存档。只供 worker 在应用变更/刷新 B 时读，不是游戏查询入口。 |
| 完整二值基线（complete binary baseline） | 对 domain 内每个格都有明确 `BARRIER`/`PASSABLE` 分类的一份权威快照，来自某个提交点/持久化点并绑定 epoch/policy/revision；**整域常驻于内存后才对外判定**（ADR-008）；可附带运行期 `BlockStateView`（类型可选，仅运行期）。只有整域完整基线可进入正式 A/B/群/判定与发布。**readiness 是整域/快照/epoch 的一次性属性，不是逐格/逐 chunk 属性。** |
| 基线失效 / `invalidateBaseline` | 适配层/engine 判定当前整域基线不再有权威保证（同步机制发现的缺口/无法覆盖的实际变动、对账不一致、来源丢失、基线/摘要损坏、verify 失败）；engine 进入 `RESYNCING`，查询 `PENDING`、旧快照 stale；**不把任何格改成 UNKNOWN**，也**不是**由游戏 chunk 加载/卸载触发；恢复方式是整域重建完整二值基线。 |
| `SEALED` / `OPEN` / `PENDING` / `Unavailable` | `SealState = {SEALED, OPEN}` 是已发布就绪快照内每个群的二值判定（`SEALED ⇔ B 全 BARRIER`；否则 `OPEN`）。`PENDING` 是查询/生命周期结果（整域初始化/恢复加载未完成、更新落后/未消化、fence/resync、超时……），`Unavailable` 是失败/关闭/身份不匹配/越界/内部不一致；二者都不是 `SealState`、不写入群视图。**`PENDING` 不来自游戏 chunk 未加载/卸载。** 点查询语义见 §6.4，查询结果类型见 §9.4。 |
| fence revision / resync barrier | 队列满/缺口/基线失效/同步缺口/报告故障时分配的无 delta revision；它使 `accepted > applied`，阻止 fresh；之后普通提交被拒绝，必须用权威整域完整二值基线完成 resync/rebuild，并发布覆盖该 fence 的完整快照后才恢复 `RUNNING`。 |
| `.sbm` v2（StarMap 存档） | **只承载 domain 二值存在性/Column/摘要**的归档格式（02 §6）。取代三值 v1：无 unknown 位图/flag/页状态/unknown policy，页状态为 `ALL_BARRIER`/`ALL_PASSABLE`/`MIXED`（仅 PASSABLE 位图）；**不含 A/B 集合、A 朝向/`armDir`、`A_set`/`A_tree`、B 类型、群树/锚点，也没有 `.sbt`/B 类型 sidecar**。是派生加速，不是世界权威；B 类型持久化在独立群存档。 |
| 群存档（group archive，ADR-007） | **独立于 StarMap 存档与游戏存档的外置数据库或其他数据形式**（不是 `.sbm` 的附属/附件）。按群保存：群标识与 domain/world/epoch/revision/policy 绑定；**A 每项 `(坐标, armDir)`**（`armDir∈D6`，活塞臂朝向；`parent`/`children` 由朝向+六邻格现算）；**根 A 与 B 锚点**；**B 每项 `(坐标, 方块类型)`**（类型必有，含 mapping 版本）；**不要求持久化 `A_set` 位图**（由坐标重建；`A_tree` 由 `armDir`+根锚重建并校验）。可含可选群级判定/计数/冗余数据；不承担全图存在性/Column。恢复时与当前 StarMap 二值分类/版本一致性校验。 |
| `armDir` / 活塞臂朝向 | 每个 A 格的六向朝向（`D6={±X,±Y,±Z}`，3 bit）；`target(a)=a+delta(armDir(a))`。稳定群中根的 `target` 是 B 锚点，其他 A 的 `target` 是同群相邻父 A；`armDir` 是树算法引入的人为数据，原版空气无朝向。 |
| `A_set`（集合/成员视图） | 每群 A 成员的集合表示（按规模自适应：分块稀疏位图或有序坐标集/小集合）；支持六向 `shift`、并集、差集、计数/判空、交、任取元素。`B_G=(⋃_{d∈D6} shift(A_G,d))\A_G` 与 `B∩A` 接触**只**在此计算。属于群维护/集成层（SealEngine/03/04），**不是 StarMap/`.sbm` 内容**；可由群记录 A 坐标重建。 |
| `A_tree`（树视图） | 每 A 的 `armDir` + 每群根/锚；负责找子节点、切枝、根/锚、reroot/合并、树不变量；不做六向集合运算/B。最小版只存 3 bit/A 的 `armDir` + 根/锚，`parent`/`children` 由六邻格+朝向现算（不要求第二份坐标列表/指针数组）；可选 Euler tour/implicit treap 是后续优化。属于群维护/集成层，**不是 StarMap/`.sbm` 内容**；可由 `(坐标, armDir)`+根锚重建。 |
| `B_set`（B 视图，可缓存） | 候选/最终群的整组 B；**只从 `A_set`** 按 `B_G=(⋃ shift(A_G,d))\A_G` 推导，不逐块构造；用于 B∩A 接触、`passableBoundaryCount`、判定。 |
| 树切候选 / 根 / 锚点 | 删 `x∈ΔA−` 时凡 `y∈A` 且 `target(y)=x` 的子树成为候选新群（`y` 成为根，`x` 是其 B 锚点）；`B∩A` 接触合并时 reroot 并挂到接触点；旧根旧锚点丢弃。 |
| 合并双路径（路径 A / 路径 B） | 路径 A=`provisional-contact`（临时群/候选群整组 B∩A 接触合并）；路径 B=`normalized-delta-union`（归一化旧原子+ΔA+ 并集）。`SPLIT_GATE` 与 `ADDITION` 初始默认均走 A；B 仍为替代/批量/重建/实测路由；两条路径同一语义。 |
| `LEAK`（仅历史用语） | 旧三值模型中 B 的第三态。新模型中不再有 `LEAK` 状态/计数/判定分支；口语中“漏气边界”仅指 **PASSABLE 的 B 格**，它直接使群 `OPEN`。S6/T13 已退役。 |

### 1.4 与 00/01/02/03 的关系及第四轮口径

- **语义权威**：二值分类、`SEALED ⇔ B 全 BARRIER`、`passableBoundaryCount>0 ⇔ OPEN`、无 `UNKNOWN`/无 `LEAK/UNRESOLVED` 三态、整体 B、Column 六向（无 `unknownMask`）以 [ADR-006](adr/ADR-006-binary-whole-set.md) 与 [01](01-formal-spec.md) 为准；**领域 StarMap 全量常驻、与游戏 chunk 解耦**以 [ADR-008](adr/ADR-008-resident-domain.md)（D-26）为准；**StarMap 存档/群存档分离、B 类型按群持久化**以 [ADR-007](adr/ADR-007-group-archive.md)（D-25）为准；默认 `SealPolicy` PASSABLE = 空气 only 以 [00 D-12](00-requirements-and-decisions.md)/[07 Q-04](07-open-questions.md) 为准；**树驱动群维护、A 双视图、`armDir`/根锚与群存档 `(坐标, armDir)` 以 [ADR-009](adr/ADR-009-tree-driven-split.md) 为准（00 D-06/D-20/D-21/D-28/D-29 同向）**。00 的 D-22（二值/删除 UNKNOWN）、D-23（整体 B）、D-25/D-26 同向（旧 D-15 已标注废止）。本文不再引用旧 D-15 作为规则。
- **01**：01 §2 的六向二值 Column、§4.1/§5.3 的群判定与 soundness/complete、§4.3 的“旧 UNKNOWN 规则废止、领域常驻与就绪层”、§4.4 的树驱动分裂与合并（`A_set`/`A_tree`、`armDir`、树切/B∩A 合并、R0 BFS 兜底）、§7 的受影响集合与二值单向性、§8 的 I1–I12、§10 的 T1–T12 是 04 的语义输入。04 不重新推导算法，只规定批语义、发布顺序、就绪/一致性与并发边界。**S6/T13 以及“PASSABLE 边界不一定是 OPEN”的旧反例已随 UNKNOWN 删除**（01 §5.7）；旧 01 §4.3 的 UNKNOWN 锚点已不存在。
- **02**：`StarMapStore` 是 **worker 内部对象**，不是查询入口；02 §6 的 `.sbm` **v2** 是 **StarMap 存档的唯一格式**（仅二值存在性/Column/摘要；无 B 类型、无群数据、无 sidecar）；其 raw 页的 `ALL_BARRIER` 默认**不等于**可发布基线。`StarMapSnapshot` 由整域完整基线 Builder 产生；engine 在 worker 内把新 `StarMapSnapshot` 与 `SealSnapshot` 封装为 `PublishedState` 后统一发布。02 中旧 v1 三值格式/unknown 位图/unknown policy/`.sbt` sidecar 段落已被取代；细节以 02 本轮修订为准；**`A_set`/`A_tree`/`armDir` 是群维护/集成结构（03/04），不属于 StarMap 存储/`.sbm`；StarMap 存档仍只承载二值存在性/Column/摘要/绑定。**
- **03**：群/树/合并分裂算法（含 ADR-006 修订后的整组 B 与整组接触扫描，不逐块建 B）与**独立群存档 schema**（A 每项 `(坐标, armDir)`、根锚、B 每项 `(坐标, 类型)` 必有；ADR-007/ADR-009）以 03 本轮修订为准；04 只定义它们被串行调用、原子发布、失败丢弃、快照读取以及群存档持久化边界。03 中旧 UNKNOWN/LEAK/三态 B 缓存/“B type 为 StarMap 可选 sidecar”的段落已废止。**Q-08 树方案已由 [ADR-009](adr/ADR-009-tree-driven-split.md) 采纳为主设计**：03 本轮修订以树驱动分裂/合并、A 双视图（`A_set`/`A_tree`）、逐边 reroot、新树先建后并、`(坐标, armDir)`+根锚群存档为准；旧 03 §6 “树仅可选/草案、树不决定分裂、split gate 否决树切候选”等表述被 ADR-009 取代。04 只定义树维护被 worker 串行调用、原子更新、失败回退与持久化边界。
- **05**：性能/验证口径以 05 本轮修订为准；05 已把旧三值/S6/T13/旧 W13 “unknown→known” 场景退役，W13 重写为**整域完整基线加载/重载/epoch 切换**；性能/体积验收按用户答复后置，保留为后续测量/优化计划，不阻塞当前功能阶段；若仍有残留的旧三值门禁条目，以二值基线、ADR-007/008 和本文 §6.9 的回归矩阵替换。04 不给出任何实测数字；树/A 双视图/群存档 `(coord, armDir)` 的验证与后续基准由 05 本轮修订与本文 §6.9/§10.2 承接（用例标签以 05 为准）。
- **00**：D-18（运行期 `BlockStateView`；持久化 B 类型归群存档）、D-19（世界窗口映射）、D-10（主线程/发布/未收敛不报 SEALED 的架构原则）、D-12（PASSABLE=空气 only）、D-14（20 ms 是目标非实测、现后置）、D-22（二值/删除 UNKNOWN/就绪）、D-23（整体 B）、D-25（群存档独立）、D-26（领域常驻）、**D-06（树是主结构）、D-20/D-21（双路径与 ADDITION 初始默认 A、装配期路由）、D-28/D-29（A 双视图、`armDir`、树驱动分裂/合并、R0 BFS 兜底）**在本文适用；旧 D-15 已标注废止，以 D-22/ADR-006 为准。

---

## 2. 端到端架构

### 2.1 总览图（Mermaid）

```mermaid
flowchart LR
    subgraph SERVER["Minecraft 服务端 / 存储（尚未建成；适配层是未来工作）"]
        direction TB
        W["世界与存储提交<br/>玩家、活塞、爆炸、实体、流体、命令、WorldEdit、生成"]
        W --> LOG["权威提交日志 / world mirror<br/>post-commit delta：before/after stateId"]
        W --> BASE["权威整域基线源<br/>完整 domain 快照（来自保存/镜像/日志；不依赖游戏 chunk 加载）"]
        EV["Bukkit/Paper 事件（仅提示）<br/>pre / intent / 可取消"] -.-> HINT["候选坐标 / 区域对账"]
        LOG --> BATCH["tick/事务封批 + 同坐标合并<br/>不可变 ChangeBatch"]
        HINT -.-> RECON["区域对账 / 验证"]
        CH["游戏 chunk 加载/卸载/populate<br/>仅游戏侧生命周期；不改变 StarMap 常驻/就绪"] -.-> HINT
        CH -.-> EV
    end
    subgraph INGRESS["Engine 入口（core 之外）"]
        BATCH -->|"submit：非阻塞"| Q[("有界 FIFO 队列 + 控制邮箱")]
        RECON -->|"reportGap / invalidateBaseline（同一有序流）"| Q
    end
    subgraph RUNTIME["Starbeam runtime（纯 Java；可无服务端独立运行）"]
        Q --> WK["Structure Worker（每 domain 单写者）<br/>validate → coalesce → StarMap apply → A_set/A_tree 原子更新（树切/新树/B∩A 合并/reroot）→ verify"]
        WK --> ST["StarMapStore（worker-only）<br/>COW 新 Snapshot；整域常驻完整二值基线"]
        ST --> SM["StarMapSnapshot<br/>二值分类 + Column 摘要（无 UNKNOWN、无 B 类型）"]
        TYPES[("BlockStateView（运行期类型视图）<br/>同 revision 读取；缺 type → 运行期暂为 Classified<br/>持久化 B 类型在群存档")] -.-> WK
        WK --> SE["SealEngine / 群维护<br/>A_set（集合）+ A_tree（armDir/根锚）<br/>B（仅由 A_set 推导）/ 群 / 二值判定"]
        SM --> SE
        WK --> PS["PublishedState<br/>revision + epoch + policy + StarMap + SealSnapshot"]
        PS -.->|"原子引用发布"| REF["AtomicReference"]
        BASE -.->|"初始/恢复/resync：整域完整二值基线（后台）"| WK
    end
    subgraph READ["查询 / 游戏逻辑（任意线程）"]
        REF --> GATE["SealQueryService<br/>freshness gate + 整域就绪"]
        GATE -->|"Current：SEALED / OPEN"| GAME["气闸 / 氧气 / UI / 命令"]
        GATE -->|"Pending / Unavailable"| GAME
        GAME -.->|"awaitCurrent（off-main）"| GATE
    end
    PS -.-> PERS[("StarMap 存档：.sbm v2 + 可选 journal<br/>仅二值存在性/Column/摘要；由不可变快照流式写")]
    WK -.->|"按群持久化 A (coord, armDir) + 根锚、B (coord, type)"| GRP[("独立群存档（外置 DB 或其他数据形式）<br/>非 .sbm sidecar；独立于 StarMap 与游戏存档")]
```

图的读法：

- **实线**是权威/主路径；**虚线**是提示、旁路或异步。
- `W → LOG → BATCH → submit → Q → WK` 是“世界已提交 → 引擎最终看到”的唯一权威路径。`EV/HINT/RECON` 是**辅助**；事件-only 适配器没有完整 `LOG`，只能走提示+对账，且必须有完整基线才能发布，必须接受“不能 hard-guarantee”的后果。
- `BASE` 提供**整域完整二值 domain 基线**（初始加载、resync、策略切换、恢复），来源为权威世界存储/镜像/日志，**不依赖游戏 chunk 是否加载**。**基线不是“按页/按 chunk 补 known”的流式覆盖命令**：Builder 可以分块读取/暂存，但必须在内存中完成整域加载/校验，进入 `StarMapStore`/`PublishedState` 的必须是整域完整二值基线；未完成前查询 `PENDING`。
- `WK` 是**唯一**同时写 `StarMapStore` 与 `SealEngine` 的执行者；`PS` 是唯一对外发布点；`GATE` 是唯一允许把快照当“当前结论”的入口。
- **A 双视图（ADR-009）**：`A_set` 与 `A_tree` 是同一 A 的两个索引；worker 在同一批/同一发布事务中原子更新并互相校验。`B_G` 只从 `A_set` 整组推导（`B_set` 可缓存）；B∩A 接触/合并走集合视图，切枝/根/锚/reroot 走树视图；树切候选是主分裂路径，R0 多源 BFS 仅兜底/校验/oracle。`A_set`/`A_tree`/`B_set` 属于 SealEngine/群维护内部状态，**不是 `StarMap`/`.sbm` 的内容**（§2.5）。
- `BlockStateView` 是**运行期类型视图**（不是 StarMap sidecar、不是持久化格式）：只在 worker 应用/刷新 B 时被读取；发布后的 `SealSnapshot` 中 B 可带运行期 `blockStateId`（`Known`）或仅有二值分类（`Classified`，仅运行期临时态），读路径不再访问它；持久化 B 类型按群写入**独立群存档**（每个 B 格必有类型）。`StarMap` 只暴露二值 `sealClassAt` 与六向 Column。详见 §7.6。
- 持久化由 worker/独立的持久化执行器从**已发布或刚构建的不可变快照**流式写，不阻塞下一批：`.sbm` v2（StarMap 存档）与**独立群存档**是两份互不附属的派生资产；前者不含 B 类型/A 朝向/`A_tree`，后者按群存 A `(坐标, armDir)`+根锚、B `(坐标, 类型)`（§7.7、§8）。
- **游戏 chunk 加载/卸载/populate 只出现在游戏侧（`CH`）**：它们是同步/对账的提示来源，不进入 `StarMapStore` 的就绪/覆盖/基线切换；StarMap 在 `RUNNING` 期间整域常驻，chunk 卸载不改变它。

### 2.2 一次增量变更与查询的时序（Mermaid）

```mermaid
sequenceDiagram
    autonumber
    participant P as 玩家 / 游戏逻辑
    participant A as 适配层（主线程）
    participant E as StructureEngine
    participant W as Structure Worker
    participant S as PublishedState
    P->>A: 放/破方块（世界提交）
    A->>A: 捕获真实 before/after，合并同 tick 坐标
    A->>E: submit(ChangeBatch)（非阻塞）
    E-->>A: Accepted(r)；acceptedRevision = r
    A-->>P: 操作完成（不等待算法）
    P->>E: tryCurrent(pos)（立刻查询）
    E-->>P: Pending(STALE_REVISION)（applied = r-1）
    E->>W: 出队，处理 revision r
    W->>W: 旧值校验 → StarMap COW → A_set/A_tree 原子更新（树切候选/B∩A 合并/reroot）→ B/群/判定 → verify
    W->>S: 原子发布 PublishedState(r)
    P->>E: awaitCurrent(pos, timeout)（off-main）
    E-->>P: 仅当 fresh 才返回 Current(SEALED / OPEN)
```

**“跨 tick”同理**：若玩家在第 T tick 提交、第 T+1 tick 查询，而 worker 尚未发布包含该提交的快照，`tryCurrent` 仍是 `Pending(STALE_REVISION)`；只有 `appliedRevision == acceptedRevision`、状态 `RUNNING`、epoch/policy 匹配且快照为完整基线，才可能返回 `Current(SEALED/OPEN)`。若期间又有新提交，`accepted` 又前进，仍然 `PENDING` 或由 `awaitCurrent` 继续等待。硬件快慢、批合并、GC 停顿只影响等待多久，不改变规则。

**基线未就绪时**：在 `STARTING`/`REBUILDING`/`RESYNCING` 下，即使旧 `PublishedState` 仍可读，`tryCurrent` 返回 `Pending(BASELINE_NOT_READY 或 RESYNC_REQUIRED)`；`FAILED`/`CLOSED`/epoch/policy 不匹配返回 `Unavailable`。永远不返回 `Current(SEALED)`。

### 2.3 主要流程

| 流程 | 触发 | 输入 | 可见性 | 退出条件 |
|---|---|---|---|---|
| **增量** | 权威提交层产生已提交变更 | `ChangeBatch`（可能含同 tick 多块） | `accepted` 前进 → 应用 → 发布 → `Current` | 正常发布；异常/满 → fence；旧值失配 → fence |
| **整域初始加载 / 重建** | 启动无完整基线、policy/schema 升级、损坏、恢复、人工 | 权威**整域完整二值 domain 基线**（`WorldSnapshotSource`；来源不依赖游戏 chunk 加载；可含分片读取的 staging，但最终必须覆盖全域并整域常驻） | 全过程 `Pending(BASELINE_NOT_READY / RESYNC_REQUIRED)`，**绝不 SEALED** | 整域加载、校验通过并原子发布；按 `RUNNING` 处理后续 delta |
| **基线 resync / 失效恢复** | 队列满/缺口 fence、`reportGap`、`invalidateBaseline`、对账不一致、同步机制无法覆盖实际变动、周期 verify 失败、人工 resync | 整域完整二值基线 + base revision；region 仅作诊断/规划提示；**不是由 chunk 加载/卸载触发** | 受影响 domain `Pending(RESYNC_REQUIRED)`；旧结果不得作为 current SEALED | 发布覆盖 fence 的整域完整基线；之后 delta 从新 revision 续接 |
| **计划性整域切换** | 世界/维度整域重载、策略/映射/state schema 变更、新 epoch、恢复 | 新 epoch/新 policy 下的整域完整二值基线 | 重建期间 `Pending(BASELINE_NOT_READY)`；旧快照 stale | 整域完整基线发布；旧 epoch/policy 快照永久不作为 current |

> **树驱动群维护适用于整域构建/重建与每个增量批（ADR-009）**：整域初始/重建时必须建立并校验 `A_set`/`A_tree`（初始 `armDir`/根锚由重建器生成；不沿用旧群存档直接发布）；每个增量批按 §2.5 的流程串行更新二者并 verify；不存在只有 `A_set` 没有合法 `A_tree` 的可发布状态。

> **不再存在“区域/chunk 覆盖更新”作为独立主流程**（ADR-008）：游戏 chunk 加载/populate/卸载**不是** StarMap 的覆盖/就绪/基线切换信号。运行期 StarMap 整域常驻；chunk 加载只提供同步/对账提示，实际方块变化按普通 delta 或同步缺口处理；**chunk 卸载不触发任何 PENDING、不卸载/失效 StarMap、不切换基线**。整域初始加载/恢复/重载/策略切换才是完整基线构建/切换（期间 PENDING）。详见 §7.4。

### 2.4 “不依赖具体服务端实现”与 core 独立运行

- **输入抽象**：engine 只需要 `WorldPos`（局部域）、state id（不透明 int）、二值 `SealPolicy`、`BlockStateView`、`ChangeBatch`、完整基线快照源。它不调用 `World#getBlockAt`、不读 NBT、不认识 `Material`/`BlockData`。适配层负责 state id ↔ BlockData、世界窗口映射、维度/世界身份、游戏 chunk 生命周期（游戏侧，仅作同步/对账提示）与整域基线加载编排。
- **本轮骨架 vs 生产 runtime**：本轮已有 `starbeam-core`/`starbeam-seal` 的契约，但参考实现/测试仍为旧三值（`UNKNOWN` 分类、`unknownMask`、三态 B、`BoundaryCell.Unknown`、逐块 B 等）。生产 `StarMapStore`/`SealEngine`/worker 与适配器均**未实现**。§9 的 `StructureEngine` 等是下一轮接口提案；`SealState`、B、Column、判定均按二值修订。
- **可独立测试**：用二值 oracle 或回放日志构造 `WorldSnapshotSource`、同步 delta 流与游戏 chunk 生命周期事件，即可在无 Minecraft 的情况下测试：整域加载/切换、批合并/旧值校验、fence+resync、同步缺口→重建、chunk 生命周期不改变 StarMap、群存档独立读写、freshness gate、并发读、快照不可变、崩溃恢复、内存账本。真正的 Minecraft 集成测试属于下一轮（需目标 Paper 版本）。
- **不把服务端事件结构泄漏到 core**：`ChangeOrigin` 只作诊断/计量，不参与气密语义；适配层把机制映射为 origin（`PLAYER/EXPLOSION/PISTON/...`）即可。世界/维度身份、tick、事务号等属于适配层元数据，不进入 `WorldPos`/`SealPolicy`。

---

### 2.5 A 双视图与树驱动群维护：数据流、worker 职责与不变量（ADR-009 / Q-08）

> 本节是 ADR-009 在 04 的落地：**树是群维护的主结构**；A 不能只存成树（B 的六向平移—并集—差集在树上不好做），因此 A 以两个视图维护。旧“树仅作可选索引/懒树、分裂只由 R0 多源 BFS 决定、树切候选须被 split gate 否决、`ADDITION` 初始默认 B”的表述由 ADR-009 取代；R0 多源 BFS 降为兜底/校验/oracle。详细主算法/不变量/回退/群存档逻辑 schema 以 [03](03-seal-groups.md) 本轮修订为准；04 只规定它们在 worker/批次/发布/恢复中的位置与边界。

**（1）三个对象与归属**

| 对象 | 内容 | 负责的运算 | 归属/生命周期 | 是否进 `.sbm`/StarMap 归档 |
|---|---|---|---|---|
| `A_set` | 每群 A 成员集合（自适应：分块稀疏位图/位图；小群可用有序坐标集或小集合；具体表示/阈值待基准） | 六向 `shift`、并集、差集、`==`/计数/判空、`∩`、任取元素；**只在这里**算 `B_G = (⋃_{d∈D6} shift(A_G,d)) \ A_G` 与 `contact(G,H)=B_G∩A_H`（或对称式） | 群维护/SealEngine 内部状态；随群状态在同一批/发布事务中更新；可从 A 坐标重建 | **否**；`A_set` 位图不要求持久化 |
| `A_tree` | 每 A 的 `armDir∈D6`（**最小 3 bit/A**）+ 每群根/锚点；`parent`/`children` 可由 `a+delta(armDir)` 与六邻格现算（最小版不存第二份坐标列表、不存 parent/children 指针数组） | 找子节点、切枝、根/锚、reroot/合并、树不变量；不做六向集合运算/B | 同上；可由 `(坐标, armDir)`+根锚重建（加载时校验） | **否**；`.sbm` 不存 `armDir`/根锚/树 |
| `B_set`（可选缓存） | 候选/最终群的整组 B | 只从 `A_set` 推导；用于 B∩A 接触、`passableBoundaryCount`、判定 | 派生、可丢弃/重算；不逐块构造 | 否（B 类型在独立群存档） |

- **同一 A 的两个索引，不是两份独立真相**：`keys(A_tree) == bits(A_set)`；二者必须在同一批/同一发布事务中一起更新。读 `A_set`/`B_set` 做判定与接触；读 `A_tree` 做切枝/合并/朝向。任何不一致都不得发布结论（处理见（4））。**发布态不得是“懒树/未物化树/`treeDirty`”**：`A_tree` 必须在发布前完整有效；`treeDirty` 只允许作为批内临时状态（03 G6 同义）。
- `A_set`/`A_tree`/`B_set` 属于 **SealEngine/群维护**（03）与 worker 编排（04）的内部状态，**不是 `StarMap`/`StarMapSnapshot`/`.sbm` 的内容**；`StarMap` 只提供二值占用与 Column/`raySegments` 原语。`A_set`/`A_tree` 也不进入 `SealQueryService` 的公开查询结果；查询/Column/判定语义不依赖 `armDir`。
- **可选第二层优化（不是第一版正确性前提）**：若高频切分/合并时“枚举被切子树以更新 `A_set`”或子树移动成为瓶颈，可在 `A_tree` 上增加 Euler tour 动态序列（implicit treap / Euler Tour Tree）：子树为连续区间，切/接/换根 O(log n)。它增加 O(|A|) 序列指针，是否第一版实现按 Q12/Q13 后置实测决定；不实现 ETT 时仍须通过全部树语义/一致性 CI。

**（2）worker 在一个批内的主流程（增量；顺序是逻辑阶段，具体合并/批处理可优化）**

1. **批校验与 StarMap 更新**：worker 校验旧值/分类，按 §4 的批语义应用 `StarMap` COW；得到 `A_old`/`A_new`（按新态重算 A，含受影响的影列格）。`ΔA+ = A_new \ A_old`，`ΔA− = A_old \ A_new`（**全部从 A 消失的格**，不只放置/破坏的那一格）。纯类型变化不改变 A，不进入树切/新树流程（但仍推进 revision、刷新 B 类型）。
2. **批量树切（ΔA−≠∅ 时）**：对每个旧群，取 `D_G = A_G ∩ ΔA−`；一次扫描 `D_G` 及六邻格：凡 `y∈A_rem` 且 `target(y)∈D_G`，切断 `y→target(y)`；`y` 的整个子树成为候选群，`y` 成为其根、其锚点为被删父格（`x∉A` 后就是 B 邻格；`y` 的 `armDir` 原本就指向 `x`，无需改写）。若 `x` 是旧根，则它的全部子节点都失去父节点，各自成为候选根（无老主根）。没有任何子节点被切的删格（树叶子）不产生候选。**不逐格 fixpoint、不逐格“分裂→合并”**；一个批/一次破壳的 `D_G` 一次处理完。
3. **新树先建（ΔA+≠∅ 时）**：新 A 先组成新树/候选新群（选根、长枝；每个新 A 的 `armDir` 指向相邻新/旧 A，根的锚点指向相邻 B 或旧群 A）；每个新树先建 `A_set`、整组 B。若根锚指向旧群 A，则对该临时新群它是 B ⇒ `B_new∩A_old≠∅`。
4. **A_set 更新与候选群形成**：从 `A_set` 删除 `D_G`、加入 `ΔA+`；`A_tree` 中删除 `D_G` 后剩余节点形成若干候选子树（`T−D_G` 的连通分量）；加上第 3 步的新树。候选数/子树的成员可从 `A_set`/切枝结果直接得到；不需要为每个被删格维护中间群。
5. **整组 B 与接触判定（只走集合视图）**：对各候选/主群按 `A_set` 计算整组 `B_G`（候选整组 B 可临时物化/缓存；不逐块 B）；接触 = `B_X∩A_Y ≠ ∅`（等价 A-A 邻接），取任意接触 `x∈A_X∩B_Y` 与相邻 `y∈A_Y`（或对称取 `y∈A_Y∩B_X`）。
6. **合并闭包（reroot 走树视图）**：对接触图做闭包/并查集；把 `Y` 挂到主树 `X`：取 `Y` 当前根 `r_Y`、接触端点 `y`，沿 `A_tree` 的 parent 取路径 `v0=r_Y,…,vm=y`；按逐边规则翻转（见（3））；`y` 的新 parent 为接触点 `x`；旧根锚点删除；`A_set` 合并为 `A_X∪A_Y`；合并后的整组 B 由新 `A_set` 重新推导；重复到无接触。无接触的候选即独立群。
7. **原子发布**：`A_set`/`A_tree`/B/群/判定在同一 `PublishedState` 发布之前一起完成并 verify；`SealSnapshot` 内的群状态/边界计数/B 二值分类由最终 `A_set` 与当前 StarMap 决定。任何中间候选森林、未完成 reroot、未合并的临时群都不得发布。
8. **回退/失败关闭**：若 `A_set`/`A_tree` 不一致、父指针/环/根/锚点非法、候选不合法，或批量超过阈值：**不得发布**；以 `A_set` 成员为准重建 `A_tree`（或回退精确 R0 多源 BFS/整域重建），期间查询 `Pending`/`Unavailable`，绝不 `UNKNOWN`、绝不错误 `SEALED`（§10.3、§6.9 CI-27）。

**（3）合并的逐边 reroot 规则（树视图；ADR-009 §5）**

- 路径 `v0=r_Y(旧根) → v1 → … → vm=y`，旧 `parent(v_i)=v_{i-1}`（i≥1）。对 `i=0..m−1`：`armDir'(v_i)=从 v_i 指向 v_{i+1}=−armDir(v_{i+1})`（**旧子节点朝向的反向**，不是 `v_i` 自己旧朝向取反）；`armDir'(y)=从 y 指向接触点 x`。
- 旧根 `v0` 的旧 B 锚点方向丢弃；路径外节点（含侧向子分支）与 `X` 中原有节点朝向不变；`x` 不改为指向 `y`（`y` 是 `x` 的新子节点）。
- 直段上新旧朝向恰好相反（180°）；**拐角处必须按旧子节点朝向反向**，可能与旧朝向成 90°；该统一规则覆盖直段/单拐角/连续拐角/3D 路径，无需枚举角点类型。
- 合并后：`X∪Y` 恰一个根（`X` 的根）与一个 B 锚点，`Y` 的旧根/旧锚点不再存在；无跨群 parent、无环、全部可达根；`A_set` 与 `A_tree` 一致。

**（4）一致性、回退与精确 oracle**

- 不变量（实现/测试必须检查）：`keys(A_tree)==bits(A_set)`；每群恰一个根；根 `target` 是 B 锚点（临时群可为旧群 A）；非根 `target` 是同群 A；沿 `target` 有限步到根→B；无环、无跨群 parent；`children(x)` 由六邻格+`armDir` 现算且 `|children(x)|≤6`；`B_G` 只由 `A_set` 整组推导。**旧根锚被 ΔA+ 占用**：若新增 A 格恰是旧根的 B 锚点，合并后须校验 `target(root)∈B_G`；失效时在最终 A 上重定根到有效锚或局部重建 `A_tree`（见 [03](03-seal-groups.md) 的根锚失效修复），不得发布根 `target∈A`/环的树。
- 读 `A_set`/`B_set` 做判定/接触；读 `A_tree` 做切枝/合并/朝向；两视图不一致时**不得发布结论**：以集合成员为准重建树（选根/生成树/朝向/锚点并校验），或回退**精确 R0 多源 BFS/整域重建**并全量校验；状态为 `PENDING`/`Unavailable`，绝不 `UNKNOWN`。
- 旧 R0 多源 BFS 精确算法（[03](03-seal-groups.md) 的 R0 多源 BFS 兜底/校验章节）保留为**兜底/校验/oracle**：树数据损坏、候选树不合法、批量超过阈值、或对拍测试时回退/校验；它不再参与初始路由/主叙述。
- `E_cross(P)=∅` 与候选间无 `B∩A` 接触等价仍成立；路径 A `provisional-contact` 保留为分裂验证/接触合并的实现名称；`B_{P_i}` 仅作数学 oracle，不逐块物化 B。
- 树方案与 A 图连通性等价的前提：**所有 `D_G` 被处理、B∩A 合并跑到无接触**。候选子树自身沿树边连通；不同候选间的非树边恰表现为 `B_Y∩A_X≠∅`，由合并闭包接回；若 `D_G` 中没有任何子节点被切，`T−D_G` 仍是覆盖剩余 A 的生成树，剩余必连通。

**（5）路由与测试口径**

- `MergeRouteProfile`（装配期、版本化；校准方法见 [05](05-performance-and-validation.md) §5.12）：未测前 `SPLIT_GATE→A`、`ADDITION→A`（树优先 + B∩A 合并）；`ADDITION.bulk/rebuild` 等路径 B 仍为合法替代，profile 可按整次操作实测成本选择；路径 A/B 都必须能对 `(site, scenario)` 运行（`CONFORMANCE`）；无实测不称最优、不在每次操作现场计时。
- A/B 两路径的一致性口径：**规范分区、`A_set`、B、群判定、边界计数**必须一致；`A_tree` 的根/锚/`armDir` 具体值可因路径/接触选择/历史而异（`GroupId` 同理），但都必须满足（4）的不变量并覆盖同一 A；测试对 `A_tree` 校验合法性而非逐位等于 oracle。
- 树切/合并的语义与旧 R0 BFS oracle 做随机差分（含假分裂、根被删、批量删除、混合批、新树）；不声称已实现/已测（§6.9 CI-23..CI-29）。

---

## 3. 主线程硬约束、提交契约与新鲜度

### 3.1 主线程白名单与黑名单

**允许（每事件/每 tick 的轻量工作）[设计选择]**：

1. 从权威来源/事件中读取该次已提交变化的 `(worldPos, beforeStateId, afterStateId)`；坐标/ID 是整数，不构造 `BlockData` 字符串、不解析属性、不查标签。
2. 解析 state id：命中适配层预计算的 `BlockStateTable`/缓存（O(1)）；**不在主线程调用 `SealPolicy.classify`**（分类在 worker 做）。
3. 同 tick/同事务内按坐标合并到轻量缓冲（open-addressed primitive map 或排序数组；保留首次 before、最后 after；相同 before==after 的 no-op 丢弃）；合并规模要有上限。
4. 封批：拷贝成不可变 `ChangeBatch`（`List.copyOf`/primitive 批结构），把所有权交给 engine；调用一次 `submit`。
5. 记录 receipt（revision、outcome）、必要的 tick/时间戳/来源标签；若 `Overloaded`，转入“停止普通提交、准备 resync”的适配层状态。
6. 更新必要的版本/水位（由 engine 返回的 revision）；**不自行计算 revision 编号**（当前骨架语义）。
7. 其他轻量状态：`ChunkLoadEvent`/`ChunkUnloadEvent`/`ChunkPopulateEvent` 等只登记游戏侧事件/坐标、转交后台同步/对账；**它们不改变 StarMap 的常驻/就绪/分类**：不把 chunk 标成 known/unknown、不卸载/失效 StarMap、不触发 PENDING 或基线切换。必要的调度（如整域初始加载/同步/对账）是 O(1) 入队。

**禁止（主线程绝不能做）**：

- Column/射线查询、六向扫描、BFS（含兜底精确 BFS）、并查集、群合并/分裂、树切/reroot/A 双视图维护、整组 B 运算、任何 A/B 候选或判定重算。
- 读取/扫描整 chunk、逐格枚举大区域、`getChunkSnapshot` 全量拷贝（除非已单独预算并测量）、对 WorldEdit 大编辑逐格遍历。
- `SealPolicy` 分类（尤其标签/字符串查找）、`BlockData#getAsString()` 拼接、哈希/压缩/序列化/反序列化、校验和、写 journal/fsync、checkpoint、日志大字符串。
- 等待 worker/队列空位/`CompletableFuture.join`/`Future.get`/锁竞争；在队列满时自旋重试或“先拿锁再提交”。
- 直接调用 `StarMapStore`/`SealEngine` 内部对象；直接改已发布快照；从旧快照推断当前结果。
- 在主线程同步读取/加载游戏 chunk 来拼基线、对账或“补全”判定；整域初始加载/恢复、同步与对账由适配层/存储层在后台完成（§7.4）。

> **“必要版本”**：主线程只需拿到 `submit` 返回的 `Revision`（或 `fenceRevision`）并发布给查询门控；不需要也不应该自己维护第二套 revision。若适配层用 tick 序号/事务号做诊断，它们只是元数据，不参与 revision 连续性。

### 3.2 为什么这些工作都不能放主线程（硬约束的量化含义）

- 用户要求“**绝不能卡主线程**”；Minecraft 20 TPS 的时间预算固定（约 50 ms/tick，且已被世界 tick/实体/网络占用）。哪怕单次只多 1–2 ms，高并发或批量事件也会积累成 tick overrun。
- 算法本身的最坏情况不确定：一次放/破方块理论上可影响所有过 `p` 的轴线（三条轴、六个方向的射线段并集），最坏 `|Cand| ≤ 3×1023 + 1 = 3070` 个候选格（01 §7；六条射线只覆盖过 `p` 的三条轴线与 `p` 本身）；爆炸/WorldEdit/大群合并/分裂可能触发远大于单块的候选或重建；基线构建/完整重建还可能遍历或暂存整个 domain；GC 停顿、存储 IO、压缩耗时都不可控。把这些放到主线程等于把不可控延迟带入 tick。
- **主线程只做 O(k) 拷贝（k=本批净变化数）+ O(1) 入队**；超预算的批量（k 很大）不能靠“主线程多干一点”解决，只能走异步事务/resync/完整基线重建（§4、§5、§7.4）。

### 3.3 `submit` 契约、结果与水位

按当前骨架：`ChangeBatch` 不带 revision；**engine 在 `submit` 接受时分配下一个 revision**（00 §6 图示中的“分配逻辑 revision”可理解为提交入口处由 engine/ingress 分配；若未来改为适配层预分配，只需保持“提交顺序=revision 顺序”与相同水位规则，不影响本节的可见性结论）。

```
SubmitResult submit(ChangeBatch batch);        // 非阻塞；主线程可调用；不等待 worker
```

**`SubmitResult`（下一轮接口提案；sealed）**：

| 结果 | 语义 | `acceptedRevision` | `appliedRevision` | 调用方义务 |
|---|---|---|---|---|
| `Accepted(Revision r)` | 批次已入队，按序应用；`r = acceptedRevision` | 前进到 r | 不变（仍 ≤ r−1），直到发布 | 记录 receipt；可继续下一批；不等待 |
| `Overloaded(Revision fence, OverloadCause cause)` | **没有入队**，但 engine 记录了 fence revision；进入 `RESYNCING`；该批以及 fence 后所有普通提交都不能被跳过缺口直接应用 | 前进到 `fence` | 不变（< fence） | **停止普通提交**；按 §5.4 准备权威完整基线 resync；不要重试同一批并期待接受；查询在恢复前 PENDING |
| `Rejected(RejectReason reason)` | 纯拒绝：`STALE_EPOCH`、`ILLEGAL_POSITION`、`INVALID_BATCH`、`ENGINE_CLOSED`、`ENGINE_FAILED`、`BASELINE_NOT_READY` 等；不改变水位 | 不变 | 不变 | 修 bug/重同步；**若世界已经发生变更但提交被拒，必须调用 `reportGap`**（或确保变化进入后续完整基线/resync），否则违反 A2；适配层应把“提交抛异常”也转成 `reportGap` |

**`Overloaded` 的 fence 是 fail-closed 的关键 [设计选择]**：如果队列满时只是拒绝且不推进水位，旧快照仍会满足 `accepted == applied`，查询就可能把旧 `SEALED` 当当前结论；这是不可接受的。fence revision 没有对应的 delta，但使 `accepted > applied`；**freshness gate 只承认相等**，因此所有 current 查询变为 `PENDING`。`appliedRevision` 停在缺口前，直到用完整二值基线完成 resync。

**`reportGap(GapCause cause, Region region)`（提案）**：适配层发现“世界已变但引擎没收到/可能漏收”（提交抛异常、旧值链断裂、同步机制发现缺口、事件-only 对账不一致、无法构造完整批等）时调用。engine 分配一个 fence、进入 `RESYNCING`（或至少设置 resync 必需标记），此后查询 PENDING；不允许继续假装 fresh。`GapCause` 例：`SUBMIT_FAILED`、`OLD_STATE_MISMATCH`、`UNREPORTED_MUTATION`、`RECONCILE_MISMATCH`、`BATCH_TOO_LARGE`、`BASELINE_INVALIDATED`、`INTERNAL_VERIFY_FAILED`、`SOURCE_UNAVAILABLE`。

**`invalidateBaseline(BaselineInvalidation invalidation)`（提案，取代旧 `markUnknown`）**：适配层/engine 判定当前整域基线不再有权威保证（例如同步机制无法覆盖某些实际变动、来源丢失、对账不一致、基线/摘要损坏、verify 失败）时调用。它**不改变任何格的分类**（没有逐格 UNKNOWN），也**不是**游戏 chunk 卸载/未加载的信号；而是分配 fence、进入 `RESYNCING`、令查询 `PENDING`、旧快照 stale；恢复必须构造并发布新的**整域**完整二值基线。`regionHint` 只用于日志/规划，**就绪是 domain 级属性**：不能只把某个区域标成未知后继续用其余地图发布 SEALED（§7.4）。

**resync barrier 的硬规则 [定义/设计选择]**：

1. fence 后，engine `status = RESYNCING`；`acceptedRevision` 停在 fence；普通 `submit` 一律返回 `Overloaded(RESYNC_IN_PROGRESS)`，**不分配新 revision、不应用后续 batch**。适配层必须停止提交并进入 resync 协议。
2. resync 只能来自权威世界的**整域完整二值 domain 基线**/`WorldSnapshotSource`（来源独立于游戏 chunk 加载）；它必须覆盖 **fence 时的全部世界状态**（或更晚的完整状态并配合后续 delta 重放）。完成后 engine 发布一个 revision ≥ fence 的完整 `PublishedState`；`acceptedRevision = appliedRevision = r_resync`，状态回到 `RUNNING`；之后的新提交从 `r_resync + 1` 开始。
3. fence 与 resync 完成之间，**不允许**用任何普通 batch 填补/跳号；不允许把旧快照继续标 fresh。resync 失败 → `FAILED`（§8）；查询 `Unavailable`，不 SEALED。
4. resync 期间世界仍可能变化：适配层必须把 resync 基线之后的变化纳入后续 delta（或重新捕获基线）；若不能在有限缓冲内容纳 → 重新 resync 或在权威快照上对齐，不得默默丢。细节由适配层与 `WorldSnapshotSource` 的 base revision 协议保证（§5.4）。

> `Overloaded` 是**正常背压路径**，不是异常：“队列满”不应该变成抛异常/崩溃，也不应该静默丢弃；它把系统切换到“停止新鲜判定、用完整二值基线重建”的保守状态。

### 3.4 Freshness gate：何时可以把快照当“当前结论”

**定义（[设计选择]，与 05 §1.4 的 `requiredRevision` 兼容）**：`SealQueryService.tryCurrent(pos)` 只有在下列条件**全部**成立时，才返回 `Current(SEALED 或 OPEN)`：

1. `status == RUNNING`（不是 STARTING/REBUILDING/RESYNCING/FAILED/CLOSED）；**`RUNNING` 蕴含一份整域常驻、已加载并校验的完整二值 domain 基线已安装**；
2. `epoch` 与当前世界实例一致（不是旧世界/旧 engine 的迟到快照），`policyVersion` 与当前策略一致；
3. `acceptedRevision == appliedRevision == snapshot.revision()`；
4. 没有未完成的 resync/fence（可并入 2/3，但作为显式状态检查更清楚；fence 后 accepted > applied）；
5. 快照通过发布前不变量校验（发布前 verify；若运行期发现损坏 → 已是 FAILED/RESYNCING，不 fresh）。

> **整域就绪不是“条件 6”，而是 `RUNNING` 的前提和 `PublishedState` 的构造前提**：`STARTING`/`REBUILDING`（整域初始加载/重建）与 `RESYNCING` 没有可用的 current 基线，一律 `Pending`；`FAILED`/`CLOSED`/身份不匹配一律 `Unavailable`。**不存在“部分基线 + 按格判断”的路径**；也不存在“未加载格/未加载 chunk 按 UNKNOWN 参与计算”的路径；游戏 chunk 生命周期不改变这些条件。

**实现（无锁读）**：

```java
SealQueryResult tryCurrent(WorldPos pos) {
    if (!inDomain(pos)) return unavailable(OUT_OF_DOMAIN, ...);
    long a1 = engine.acceptedRevision();
    PublishedState pub = engine.published();        // 一个 PublishedState 内的完整只读组
    long a2 = engine.acceptedRevision();
    EngineStatus st = engine.status();
    if (st == FAILED) return unavailable(ENGINE_FAILED, ...);
    if (st == CLOSED) return unavailable(ENGINE_CLOSED, ...);
    if (st != RUNNING) {                            // STARTING / REBUILDING / RESYNCING
        return pending(st == RESYNCING ? RESYNC_REQUIRED : BASELINE_NOT_READY, ...);
    }
    if (!epochMatches(pub) || !policyMatches(pub)) {
        return unavailable(epochMatches(pub) ? POLICY_MISMATCH : EPOCH_MISMATCH, ...);
    }
    if (a1 != a2 || pub.revision().value() != a2) return pending(STALE_REVISION, ...);
    // 正常路径：PublishedState 仅由完整二值基线 Builder 构造（I-B1/I-B2）；
    // 若内部校验失败，engine 已转 FAILED/RESYNCING，不会走到这里。
    return evaluateFresh(pub, pos);                 // 只可能 Current(SEALED / OPEN)；不变量失败 → Unavailable
}
```

- 读 `a1 → snapshot → a2` 两次水位是为了避免“读快照的瞬间 accepted 又前进”的撕裂：若中途有提交，则 `a1 != a2` 或 `snap.revision != a2`，保守返回 `Pending(STALE_REVISION)`。`acceptedRevision`/发布引用必须用正确的内存语义（volatile/AtomicReference/acquire-release）。
- `awaitCurrent(pos, timeout)`：在**非主线程**等待；当 `RUNNING` 且 `accepted == applied`（发布者/条件变量唤醒）时再做一次 `tryCurrent`；超时返回 `Pending(TIMEOUT)`。等待者不持锁、不阻塞 worker；主线程绝不调用 `awaitCurrent` 的阻塞版本。
- `snapshotOnly(snapshot, pos)`（旧名/别名 `atSnapshot`）/ UI 展示：只读某一快照，返回 `HistoricalVerdict{verdict, revision, epoch, fresh=false}`（`fresh` 恒为 false，按类型与字段双重标明历史）；不得被气闸/氧气等安全逻辑当作当前结论。若产品允许“展示上次结论”，只能用于 HUD 并明确显示“last verified @ r / 非当前”。05 §4.9 的 `snapshotOnly` 即此方法。
- **不返回 `SEALED` 的优先级**：`tryCurrent` 在任何不满足 fresh 的情况下都不会返回 `Current(SEALED)`（即使旧快照里是 SEALED）。`Pending`/`Unavailable` 都不等于“暂时假设安全”；默认门禁在二者下拒绝/延迟（见 §10 产品问题）。**没有 `UNKNOWN` verdict 可供调用方误当作“第三种安全态”。**
- **整域未就绪的查询**：域内坐标不返回逐格“未知”；整个 domain 的查询都是 `Pending`（整域加载/恢复/重建中）或 `Unavailable`（失败/关闭/不匹配）。域内没有“这个区域尚未加载”的 StarMap 状态；适配层/UI 可显示“整域加载/校验中/同步落后”，那只是**适配层/运维的进度提示**，不是 `SealState`/`StarMap` 的分类，也不能被门禁当作 OPEN/SEALED 之外的安全结论。

**异步等待/超时与主线程**：需要即时判定的玩法（如开门前）应由非主线程的查询服务等待收敛，或由事件触发后在下一次安全检查/延迟 tick 复查；主线程只提交、更新 UI 状态“校验中”，**不能** `Thread.sleep`/`join` 等待。超时 → `Pending(TIMEOUT)`，交由产品决定“拒绝/继续等待/提示”；默认拒绝（保守）。

### 3.5 主线程开销 vs 后台收敛：指标必须分开

以下口径与 [05 §1.4](05-performance-and-validation.md) 保持一致；**按用户 Q-07/Q-13，20 ms、吞吐、内存等性能目标已后置，不是当前功能阶段的阻塞验收门槛**；以下仅保留为后续测量/优化口径，**不是本设计声称的实测值，也不是绝对承诺**。

| 指标 | 定义/观测点 | 目的 | 备注 |
|---|---|---|---|
| **主线程提交延迟** `submit_latency` | `t_submit_done − t_submit_start`，在适配层/独立观测者测量；按批与按净变化分别统计；p50/p99/p99.9、最大值 | 证明不卡 tick | 必须含 batch 构造/事件处理中与提交相关的同步部分（另列 batch-build 时间）；不得只报入队一个空调用 |
| **主线程 tick 超限** | 提交所在 tick 的 `ServerTickEndEvent#getTickDuration()`/自测 tick 时长超过 50 ms 的次数；提交路径的停顿注入（worker 暂停/GC） | 验证“不等待 worker” | 需注入 worker 停顿/队列满/大 GC 的测试（05 MT-*） |
| **tick 内批构造/合并** | 事件→封批的适配层主线程耗时；按工作量（事件数、净变化数、候选区域）分层 | 判断 O(k) 的 k 上限与封批策略 | 包括 state id 查找；不包括算法/IO/基线构建 |
| **队列深度/等待** `queue_delay` | 队列中批数/字节数、最老等待时间、`accepted − applied` | 容量与吞吐调优 | 不能把 queue delay 算成 worker 服务时间或隐藏 |
| **worker 服务** `worker_service` | `t_publish − t_apply_start`（批级），按阶段拆分 | 优化算法/定位瓶颈 | 只是分解项，**不得冒充端到端收敛** |
| **端到端收敛** `convergence` | `t_visible(e) − t_capture(e)`（独立观测者首次可见正确快照）；p50/p99/p99.9；按场景/批量/是否含基线重建分层 | 用户真正感知的延迟；对照待测目标 | 含提交、排队、批合并、计算、发布、观测轮询；不含服务端网络/渲染（另行披露） |
| **待定/不可用比例** | 查询 `Pending`/`Unavailable` 的占比与持续时间；按原因、场景分 | 产品体验与可用性 | 整域初始加载/重建/同步落后/fence 可能使 PENDING 比例升高（§10 风险）；**chunk 加载/卸载不产生 PENDING**；不再有 UNKNOWN 比例 |
| **整域加载/重建** | 整域完整基线加载/切换时长、处理页数/方块数/域内格数、staging 峰值内存、期间 PENDING 时长、失败率 | 启动/恢复/运维与 SLO 降级 | 与常规增量分开报告（§5.6、§8.7）；**不是 chunk 流式加载指标** |
| **吞吐/吞吐拐点** | 已提交事件/批/方块数每秒与 p99 收敛 | 容量规划 | 不用单次纳秒数；预热、分位数、黑洞、固定场景 |
| **内存/GC** | queue/pending/snapshot 保留量、运行期类型视图、群存档写缓冲、staging、checkpoint、堆外（若未来）、GC 停顿分位 | 预算与尾延迟 | 旧快照被读者长期持有会放大内存；整域常驻 StarMap 的基线内存由 02 账本给出（设计估算）；基线 staging 另计 |
| **恢复/重建** | full build/resync 时长、处理页/方块数、期间 PENDING 时长、失败率 | 运维与 SLO 降级 | 与常规增量分开报告 |

**不做的宣传**：不能把“主线程入队耗时”当作“算法完成时间”；不能把 `worker_service` 当作 `convergence`；不能拿单次测量/未预热/未含观测开销的数字声称满足 20 ms；不能在批量/重建/高负载场景用平均值掩盖长尾。05 的验收口径为准。

---

## 4. 批处理：边界、合并、旧值与批量场景

### 4.1 什么是一个批（原子可见单元）

- **一个 `ChangeBatch` = 一个提交事务/一个 tick 的最终状态集合**。[设计选择] 对 Paper 主线程基线，在 tick 结束（`ServerTickEndEvent`，见 §7.8；版本可用性待核）把该 tick 内已提交的变化封成一个批；没有 tick 钩子时退化为“按事务/事件组封批”，但必须保证同一批是原子可见单元。
- **批内中间态不对读者可见**：读者只能看到批前 `S_{r−1}` 或批后 `S_r`；不能看到部分应用。`SealSnapshot` 只在一个完整批应用、verify、发布之后才出现。
- **可以一个 tick 有多个批**（例如：大编辑分片、重放）；它们按提交顺序占用连续 revision，但**对读者仍按批原子**，不会看到某个批内部的中间状态。若一个逻辑事务被拆成多个批，必须在第一个批之前建立**事务 fence**（`accepted` 前进但查询 PENDING，或用一个 `transactionOpen` 标记），直到最后一个批发布后才解除；否则中间 revision 可能暴露“世界实际不存在”的中间态，产生瞬时错误 `SEALED`（§4.6）。
- **批不应跨越 world 状态不确定的边界**：例如世界重载/epoch 切换/策略切换/基线失效（`invalidateBaseline`）/resync 期间，不得把旧 epoch/旧 policy/残缺基线上的变化混进普通批；这些边界走控制命令/fence，不走普通 delta。
- **空批**：`ChangeBatch.empty()` 不必分配 revision（可直接忽略）；不要为了“刷新”制造无意义 revision；完整基线构建/重建用单独的控制路径（占 revision，见 §5.4），**不是**普通批。
- **批的边界由适配层决定，但“世界提交点”是权威**：事件发生 ≠ 提交完成；pre 事件（放置/破坏/爆炸/活塞）不能作为批的最终状态。批内容必须反映提交点之后、下一个提交点之前的净变化（§7）。

### 4.2 同坐标合并、批内顺序与“最终状态集合”

**骨架契约**：`ChangeBatch` 是“一批从批前状态到批后状态的变更集合”；同坐标出现多次时最后一次是最终状态；引擎通常应先合并；批内变更不对读者单独可见（见 `ChangeBatch` Javadoc）。据此 04 规定：

1. **适配层先合并（强烈建议）**：同 tick/同事务内，对每个 `WorldPos` 记录首次出现的 `before` 与最后一次出现的 `after`；中间值不提交（可留在诊断/审计侧，不进入 engine）。若 `firstBefore == lastAfter`，净效果为 no-op，可从批中移除（但若期间 `SealPolicy` 分类曾变化？最终状态相同即无变化；若是 type-only 变化且 state id 不同，则不能丢，见 §4.5）。
2. **engine 仍必须容错**：收到重复坐标时按同样规则取“首次 before、最后 after”；忽略中间 `(before, after)`；**不顺序回放中间态**。`BlockChange.isNoOp()`（同一 state id）直接忽略。
3. **批语义是集合语义、顺序无关**：`S_after = apply(S_before, {pos → lastAfter})`；批内坐标的排列不应影响最终分类、A 集合/分区（`A_set` 成员）、B/群/判定（`A_tree` 的根/朝向可依历史而异，但须合法且覆盖同一 A）。引擎必须按 01 §7.2 的批处理流程（保留旧态信息 → 应用整批 → 用旧/新段并集求候选 → 按新态重算 A（`ΔA+`/`ΔA−`）→ 一次批量树切/新树 + `A_set`/`A_tree` 原子更新 → B∩A 合并闭包 → B/群/判定 → 发布）实现，而不是把每个变化当作“独立单次变化”顺序增量；否则可能出现 01 §7.5 所述“批量可同时增删 A”的错误。验证：同一批的不同排列、不同分片方式得到同一最终状态与同一 seal 结论（revision 可不同）。
4. **不要把 `before/after` 链当作提交历史**：批内 `c2.before` 可能不同于 `c1.after`（适配层只保证最终值）；engine 只校验“首次 before 与自身 shadow 一致”和“最后 after 合法”；中间链只作适配层诊断。若适配层能保证链一致，更好，但不是 engine 的必需假设。
5. **净变化计数与预算**：队列/计量按“净坐标数”和字节数估算，不按原始事件条数；大批（爆炸/WorldEdit）合并后的净变化可能仍很大（§4.6）。

**为什么不能顺序回放 [已证明的推论]**：若批内先增后删（或先删后增）并逐个发布，读者会看到并非任何已提交世界状态的中间态；而且单次分类确定的变化 A 单向（01 §7.5），批内混合才可能同时增/减，逐个回放会走错合并/分裂路径。原子批 + 最终集合是唯一与“tick 末世界状态”一致的口径。

### 4.3 旧值校验、重复、乱序、回滚

**前提：`RUNNING` 意味着整域常驻的完整二值基线**。因此 domain 内每个坐标都有一个已确认的当前二值分类（`sealClassAt`）；旧值校验不再有“该页/该 chunk 未加载”的分支。engine 在应用批前校验：

- **分类一致性（始终执行）**：`SealPolicy.classify(beforeStateId)` 必须等于当前 `StarMap.sealClassAt(pos)`；`afterStateId` 用同一 policy 分类。分类不一致 → 缺口/失配 → fence/resync。
- **精确旧值（整域基线状态视图/运行期 `BlockStateView` 可提供 state id 时执行）**：`shadow[pos]`（上一已应用 revision 的权威 stateId，由整域基线与已应用批维护）应与首次 `beforeStateId` 一致；`shadow[pos] == after` 且 `before != shadow` 视为重复投递；其余不等视为漏报/乱序/旧值错误。**type 不可得时缺的是精确 stateId 证据，不是分类**；分类校验仍执行，绝不把该格降级为 UNKNOWN。
- **基线不就绪（引擎非 `RUNNING`）**：不应用任何普通 delta。`STARTING`/`REBUILDING`/`RESYNCING` 下的 `submit` 被拒绝（`Rejected(BASELINE_NOT_READY)` / `Overloaded(RESYNC_IN_PROGRESS)`）；适配层把变化纳入完整基线，或等待基线发布后重提；有遗漏则 `reportGap`。**不存在“单格 delta 补全未知页”的路径。**

| 情况 | 判定 | 处理（默认 = 严格 fail-closed） | 备注 |
|---|---|---|---|
| `shadow[pos] == before` | 正常 | 应用 `after`，分类用 `SealPolicy.classify(after)`；更新 shadow 与运行期 B 类型（持久化 B 类型由群存档按发布点写入） | 若 `before == after` no-op 忽略 |
| `shadow[pos] == after` 且 `before != shadow` | 疑似**重复投递**（同一变更被上报两次），或引擎已应用过该变化 | **不能静默忽略对其它坐标的可能缺口**：默认 `reportGap`/fence → resync；记录 `stale_or_duplicate_delta` 指标 | 若未来 `ChangeBatch` 带 `batchId/clientSeq`，可用已应用 ID 窗口做幂等去重；当前骨架无批 ID，严格对账是安全默认 |
| `shadow[pos] != before` 且 `shadow[pos] != after` | 漏报/乱序/旧值错误/状态映射不一致 | fence + resync；本批不发布 | 任何旧值失配都可能是 A2 被违反的信号；不能只“按 after 覆盖”并继续 SEALED |
| 仅分类 shadow（type/state id 运行期不可得） | 精确 stateId 校验不可用；分类校验可用 | 仍校验 `classify(before)==sealClassAt(pos)` 与 `after` 分类；记录 `exact_old_state_unavailable`；不一致 → fence/resync | 缺 type 不影响分类/判定，不得降级为 UNKNOWN；该格若为 B，群存档仍需补全其类型（不得把 `Classified` 当完整群存档）；精确重复检测依赖 A1/A2 权威序列 |
| 基线不就绪 / 引擎非 `RUNNING` | 无完整基线；**没有“页未知”这种逐格状态** | 不应用；`Rejected(BASELINE_NOT_READY)` 或 `Overloaded(RESYNC_IN_PROGRESS)`；适配层等待完整基线后重提或纳入 resync；期间查询 `Pending` | 不得把单格 delta 当作“补全未知页”；不得用 raw 默认 BARRIER 继续发布 |
| 坐标在 domain 外 | `ILLEGAL_POSITION`（`BlockChange` 构造已 `requireInSector`） | 适配层过滤；若建筑越界，记录 `OUT_OF_DOMAIN`；不改变 domain 内结论 | 见 §7.5；查询越界 → `Unavailable(OUT_OF_DOMAIN)`，不是 UNKNOWN 格 |
| 同批坐标重复 | 按 §4.2 合并 | 不触发旧值失配（只校验首次 before）；适配层应尽量先合并 | 中间态不发布 |
| 事件被取消/事务回滚（从未提交） | 不应产生 delta | 适配层不要提交猜测值；提交层 delta 天然只在 commit 后产生 | 若事件-only 适配已按事件预提交 → 错误；所以事件不能当权威 |
| 已提交后的撤销/回滚（undo、世界编辑） | 是新的已提交变化 | 作为新批（before/after 为真实当前值）正常应用 | 资源消耗与普通批相同 |
| 世界存档恢复/替换/重启 | 不是 delta | **新 `EpochId`**；丢弃旧 engine 状态/快照；从权威世界构建**整域完整二值基线**（或经校验的 v2 warm-load）；群存档独立校验/重建 | 旧 epoch 快照/迟到消息一律拒绝或视为不可用（§7.7）；旧群存档不一致/缺 B 类型 → 不以旧群存档报 SEALED |

**乱序/重复的边界**：当前 `ChangeBatch` 无 `batchId`、无 revision，engine 无法可靠区分“重复批”与“漏了中间变化”。因此 04 默认采用**严格旧值校验 + fence/resync**；重复/乱序在正常情况下应由适配层序列化避免（单一 sequencer、tick 末批、提交层日志有序）。若希望低成本的幂等重试，下一轮可给 `ChangeBatch` 增加可选 `BatchTag`（`epoch + clientSeq` 或 `transactionId`），engine 保存最近若干已应用 tag；但**即使有 tag，旧值/基线完整性仍需严格检测**，不能只靠去重。

**回滚语义**：
- 事务/事件在**提交前**被取消：世界没有变化，不应有 delta；事件-only 适配器绝不能把 pre 事件直接当 delta。
- 提交后撤销/回滚（插件 undo、管理员恢复编辑）：世界产生新状态，作为**新批**；旧值 = 当前真实值。
- 整世界回档/备份恢复/重启并加载旧世界：**新 epoch + 完整基线重建**；不要试图用 delta 回放“倒带”，因为引擎不知道世界存档回到了哪个点（§7.7）。

### 4.4 批量场景矩阵

| 场景 | 推荐提交内容（权威） | 批/原子性 | 事件-only 适配的注意点 |
|---|---|---|---|
| 玩家单块放/破 | 提交层给出真实 `before/after`（含方块属性）；通常一个 tick 一两个坐标 | 同 tick 合并；可单批 | 事件是 pre/intent；tick 末需重新读取最终状态并对账；不要用 `BlockPlaceEvent` 的“将放置”当 after |
| 门/床/活塞头等多格放置 | 所有受影响格的 before/after；`BlockMultiPlaceEvent` 只是提示 | 同 tick 原子；不让读者看到半扇门 | 多格可能由物理/其他插件继续改动；需提交层或 post-tick 对账 |
| 爆炸（TNT/苦力怕/床/重生锚） | 提交层最终 delta（被毁方块、火、流体、落方块的最终状态）；大批量 | 一个 tick 的爆炸可为一个批；极大的可事务 fence + 分片但不可见中间态 | `BlockExplodeEvent`/`EntityExplodeEvent` 的 `blockList` 是意图/混合语义且可取消；另有火/掉落/物理；图快照→事件后对账，不要直接信任 list |
| 活塞推/拉 | 提交后所有移动格的 before/after（含活塞头、被推方块、被破坏格、粘性回收） | 同 tick 最终状态；通常几十格 | 事件的 `getBlocks()` 是移动前列表、不完整；`BlockDestroyEvent` 不覆盖回缩移动；对包围盒+方向做对账或提交层 hook |
| 流体流动/桶/发射器 | 提交层最终流体等级/方块状态；批量常跨多 tick | 每个 tick 一批；连续变化各自 revision | `BlockFromToEvent`/`FluidLevelChangeEvent`/桶/发射器事件只覆盖部分且 pre；长距离流需持续对账 |
| 火/作物/树叶/雪冰/铜等自然变化 | 提交层 delta；许多是随机 tick 的零散变化 | 按 tick 合并；可多批 | 有 `BlockSpreadEvent`/`BlockGrowEvent`/`BlockFormEvent`/`BlockFadeEvent`/`LeavesDecayEvent` 等，但覆盖不完整/可取消；不能依赖穷尽 |
| 门/活板门/栅栏门开关、红石元件、含水、耕地 | 提交层 delta（属性级 state id） | 按 tick 合并 | **没有统一逐格事件**；玩家交互、红石、方块更新均可能无事件；必须提交层/对账（默认策略下门/活板门/栅栏门无论开/关都属 BARRIER；若自定义策略把某状态列为 PASSABLE，漏报仍会误判 SEALED） |
| `/setblock`、`/fill`、`/clone`、`/place`、`/structure`、命令方块 | 提交层 delta（命令执行事务最终状态） | 同事务/同 tick 合并；大 `fill` 可分片 + 事务 fence | 不假设逐格 Bukkit 事件；`BlockDestroyEvent` 只对某些直接 destroy 触发；必须提交层/管理员操作后对账 |
| 插件 API（`Block#setBlockData`、`breakNaturally`、`World#generateTree`、`createExplosion` 等） | 提交层 hook 或插件网关；至少事后对账 | 并入提交事务 | 通常无逐格事件；`breakNaturally` 可能有掉落/连锁；不能靠监听事件补全 |
| WorldEdit / FAWE 批量编辑 | 首选：编辑完成后由提交层给出最终 delta；可先用 `EditSessionEvent` extent/`ChangeSet` 作提示/候选 | 大编辑不应拆成读者可见的中间态：事务 fence + 分片提交，或整段编辑完成后一次完整基线 resync | `rawSetBlock` 跳过自定义 extent、`SideEffectExtent` 会再改邻格、可能异步；extent 记录 ≠ 最终世界；需提交后对账（§7.8） |
| 结构方块/模板、自然结构生成 | 由提交层/完整基线对账；`ChunkPopulateEvent` 等作提示 | 不产生稀疏 delta 时走完整基线构建/重建；运行期以对账触发 | 没有逐格模板放置事件保证；生成可能跨 chunk；等 populate 完成再对账（§7.4） |
| 区块加载/populate（游戏侧生命周期） | **不是 block delta、不是 StarMap 覆盖命令、不改变 StarMap 常驻/就绪**；chunk 加载/生成若带来**实际方块变化**，由同步机制作为普通 delta 交出，或触发对账/缺口；若只是把已存在的世界读进游戏，StarMap 无变化 | 不占 revision、不触发 PENDING/基线切换；不把 chunk 标 known、不逐格改状态；实际变化按普通批同步 | `ChunkLoadEvent`/`ChunkPopulateEvent` 仅游戏侧提示/同步触发；新生成块的最终状态由同步/对账确认；`ChunkSnapshot` 捕获成本待测（性能后置） |
| 区块卸载（游戏侧生命周期） | **不是 block delta、不是覆盖变化、不是 StarMap 失效/卸载/基线切换信号（ADR-008）**；StarMap 整域常驻，游戏可卸载 chunk 以省资源 | **不产生任何 StarMap 变化；不占 revision、不触发 PENDING、不卸载/失效 StarMap、不切换基线/epoch**；freshness 满足时继续 `Current` | 卸载后 StarMap 仍完整可用；不把未加载当 UNKNOWN；若同步机制本身无法观察卸载期间的实际变化，属于同步可靠性缺口 → `reportGap`/`invalidateBaseline` → 整域重建（不是“chunk 卸载导致未加载”） |
| 世界保存/重启/升级 | 无 delta；epoch 变更 + 整域完整基线重建 / v2 warm-load；群存档独立校验/恢复 | 整域 | 世界存档权威；`.sbm` v2 只在 durable token/sequence 等匹配时加速且不含 B 类型；B 类型来自独立群存档（§7.7、ADR-007） |
| 玩家掉线/离线编辑、外部工具改 region 文件 | 服务器不知道/引擎不知道 | 重启后完整基线重建/对账；不做假设 | 离线编辑必须让服务器重新加载并全量对账；不能只靠旧 `.sbm` |

### 4.5 同分类变化、B 类型与判定的 revision 语义

- `BlockChange.isNoOp()` 只按 `beforeStateId == afterStateId` 判定；**不是按 `SealClass` 相同判定**。同一分类内 state id 改变（例如石头→圆石、关着的橡木门→关着的云杉木门、玻璃→染色玻璃）仍必须进入批并推进 revision：它可能改变 B 的 `blockStateId`/type 证据；若 policy 未来把其中一个改判，则影响更大。`ChangeOrigin` 仅诊断，不参与过滤。
- **判定是二值的、由当前世界直接决定**：`SEALED(G) ⇔ ∀q∈B_G: κ(q)=BARRIER`；`OPEN` 当且仅当 B 中存在 PASSABLE 格。**树的朝向/根/锚点不参与 SEALED/OPEN 判定**；判定只用 A 集合与 B 的二值分类；B 只由 `A_set` 整组推导（不逐块 B；`A_tree` 不做 B 运算）。因此任何影响 A 集合、B 成员或任一 B 格二值 `κ` 的变化，都必须进入同一 revision 的 A/B/群/判定重算与 verify。**不再有“B 成员/分类不变但远处 LEAK 证据改变”的额外失效链**（LEAK 及其射线证据已随 UNKNOWN 删除）；`SEALED`/`OPEN` 不需要单独的“已知 MISS 射线”证明步骤。01 §7 的候选/受影响集合与 03 的整组 B 维护保证该重算完整。
- B 的 `blockStateId` 刷新来源：批内变化的 `afterStateId` 直接可得；未变化但成为/保留为 B 的格由 revision-pinned 运行期 `BlockStateView` 查询。若视图缺该格 → 运行期 `BoundaryCell.Classified(pos, sealClass)`（分类来自 StarMap，判定不变；**仅为运行期临时态**）；**不存在 `BoundaryCell.Unknown`**，**不得因为缺 type 就把 BARRIER/PASSABLE 降级为 UNKNOWN，也不得伪造 stateId**。B 项的二值分类永远来自 `StarMap`；type 是证据/质量元数据。**持久化的群存档必须为每个 B 格保存类型（ADR-007）；缺类型的群存档不完整，须补全/重建，不得把运行期 `Classified` 写进群存档后声称满足 ADR-007。** 冷启动/恢复见 §7.6、§7.7、Q-09。
- 修订是否推进：`sealClassAt` 分类改变、A/B 成员改变、B 类型改变、整域基线切换/失效、策略/映射版本变化，均以新 revision/新快照体现（持久化的 B 类型同时进入群存档的更新点）；不对“仅类型变化”做跳过发布的优化（可在快照内部复用未变化结构）。**游戏 chunk 加载/populate/卸载本身不是 StarMap 变化，也不占 revision**：只有它们带来的实际方块变化才经同步机制进入批（或触发缺口/重建）；不是把某页置 unknown→known 的 revision，也不触发 PENDING/基线切换（ADR-008）。

### 4.6 批量大小、分片与“大事务”

- **大小预算**：`ChangeBatch` 的净变化数/字节数有上限（由队列内存与批处理预算决定，待 benchmark）。适配层在构造批之前应能判断“这批太大无法在主线程安全封批/入队”（例如 WorldEdit 大选区、爆炸连锁、`/fill` 百万格）：此时**不要逐格枚举**，直接走大事务/resync/完整基线重构路径。
- **大事务 fence（推荐用于必须原子的大编辑）**：适配层在编辑开始前/首个分片前建立 `transactionOpen` 语义（使查询 PENDING，直到事务关闭）；把变化分成多个内部批提交（每批有界），engine 可应用中间态但不发布给游戏逻辑的“current”查询，或仅发布标 `transactional`/非 fresh 的中间 revision；最后一个批发布并关闭 fence 后，`accepted == applied` 才恢复 fresh。这样避免百万格一次性入队，也不让读者看到半成品。**本轮不要求在骨架实现该原语**；MVP 可先采用“大操作 → 完整基线重建/重建后对齐”：不提交逐格 delta，事务结束后用权威快照做完整基线 resync。两种都必须保证：中间态绝不作为 current `SEALED`。
- **不建议把大事务随便拆成普通批**：如果拆了却让读者看到中间 revision 且 `accepted == applied`，就可能暴露“门还没装好/墙拆了一半”的瞬时 SEALED。要么保持原子（大 fence/一次完整基线 resync），要么把查询门控在事务期间置 `PENDING`。
- **大面积 A 消失（破壳/批量拆除/大编辑）**：ADR-009 规定对一个批内的全部 `D_G` 做**一次批量树切**（不逐格 fixpoint/逐格“分裂→合并”），再对候选/主群做整组 B 与 B∩A 合并闭包；若删除/候选规模超过阈值，按 §2.5（4）回退精确重建/全量校验（语义不变）。不要因为“树是主路径”就假设分裂尝试少：每次树子节点被切都会触发尝试（可能高频），假分裂由 B∩A 合并在同一批内修复；成本由批量/结构设计与后续 benchmark 承担（Q12/Q13 后置）。
- **WorldEdit 大编辑**：首选提交层最终 delta；若只能通过 WorldEdit 适配，`EditSessionEvent` 的 extent 可记录变更，但不要在主线程把全部块构造成 `ChangeBatch`；可在编辑完成后由后台从权威快照生成完整基线，或用事务 fence + 流式批次。`rawSetBlock`/副作用/异步 FAWE 需单独测试（§7.8、research notes §6）。
- **爆炸/大群变更**：一个 tick 的爆炸一般规模有限（相对 WorldEdit），但仍应以提交层最终状态为准；若净变化数超过单个批预算 → 事务 fence/完整基线 resync；不要为了“塞进队列”而少算或拆成可被读者看到中间态的批。

---

## 5. 背压、队列满与降级

### 5.1 队列与内存预算（设计）

- **入口队列**：每个 engine 一个**有界 FIFO**（单生产者主线程 + 单消费者 worker 的 MPSC/SPSC 视适配层模型；多个提交线程必须先由适配层 sequencer 串行化，或使用线程安全 MPSC 但保持提交顺序与 revision 一致）。容量以 **批数 + 字节估算**双阈值限制；`submit` 只做 `offer`，**满即返回 `Overloaded`**，绝不 `put`/睡眠/自旋等待/抛阻塞异常。
- **控制邮箱**：resync/rebuild/`reportGap`/`invalidateBaseline` 等控制命令必须有保留容量（不能因为数据批占满而无法登记 fence/resync）；控制命令要么与数据批共用**同一有序 FIFO**（保证相对顺序）并预留小配额，要么用独立但带顺序栅栏的邮箱（更复杂，不推荐 MVP）。fence 记录本身 O(1)，不依赖队列空位。
- **批的所有权**：适配层在 `submit` 后不得修改 `ChangeBatch`/`List`/`BlockChange`（不可变）；engine 持有引用直到应用完成后释放。`submit` 不应在内部再复制整个大列表（主线程 O(k) 构造成本之外不要再 O(k) 复制；若实现需要 offset/segmented batch，可用批内分页，但 API 层保持不可变）。队列预算把批对象计入，防止“已入队但内存无账”。
- **整域基线加载不占入口队列**：整域完整基线加载/重建由 worker 的 `RESYNCING`/`REBUILDING` 阶段通过 `WorldSnapshotSource` 驱动，输入是权威整域快照（不依赖游戏 chunk 加载）；适配层/Builder 可在后台分片读取/拼装（staging），但**不得**把游戏 chunk 页作为“覆盖更新命令”逐页塞进入口队列，也不得按 chunk 逐个把 StarMap 标为就绪。只有整域加载/校验完成后才一次安装；内存峰值另设预算（staging + 构建态）；失败/取消时释放，旧发布不污染。
- **批量上限**：单批净变化数/字节上限来自 benchmark（§10）；事件-only 适配层另设每 tick 候选上限；超过上限不提交（走 §4.6）。
- **优先级/饥饿**：MVP 单一 FIFO，不为“气密关键更新”开优先队列——优先级会打乱 revision 顺序，造成同一坐标顺序/批原子性问题。若未来需要，必须使用“带 revision 的顺序队列 + 受控抢占”并重新证明；本轮不做。公平性由 FIFO 保证；resync 控制消息不排在无限数据后面（可用预留控制槽/在 fence 时清空数据批，见下）。

### 5.2 过载阶梯（必须逐级 fail-closed）

| 级别 | 条件 | 动作 | 对查询/玩法 | 恢复 |
|---|---|---|---|---|
| **L0 正常** | 队列有空位；批在预算内；完整基线已就绪 | 接收；按序应用；发布 | fresh 时 `Current(SEALED/OPEN)` | — |
| **L1 高压** | 队列深度/字节超 high-water，但未满 | 指标告警；适配层加强同 tick 合并；降低非关键日志/遥测；可选延后非关键对账/verify | 仍 fresh（在基线就绪前提下）；延迟可能上升 | 队列回落 |
| **L2 满/单批超预算** | `offer` 失败，或批超过最大预算 | 适配层**不提交**该批；调用 `Overloaded(fence, QUEUE_FULL/BATCH_TOO_LARGE)` 路径（或 engine 直接返回）；engine 清空/不再接受普通数据、进入 `RESYNCING`；分配 fence revision；查询 PENDING | 所有 current 查询 `Pending`；**绝不 SEALED** | 权威完整基线 resync/rebuild 完成 → fresh |
| **L3 对账/重建中** | fence/resync/基线失效重建执行中 | 不接受普通 batch；从 `WorldSnapshotSource` 读取**完整 domain 基线**；重建 StarMap/SealEngine；verify；发布 ≥ fence 的完整快照 | `Pending(RESYNC_REQUIRED)`（失败则 `Unavailable`） | 发布后 `RUNNING`；后续 delta 从新 revision 开始 |
| **L4 故障** | resync 失败/worker 异常/OOM/损坏/verify 反复失败/无法取得完整基线 | `FAILED`；不发布新鲜结果；释放/隔离；告警；受控重启/重建（见 §8） | `Unavailable`（`ENGINE_FAILED` 等）；旧快照仅历史/展示 | 运维/自动重启 + 完整基线重建；新 epoch/新基线 |
| **L5 持续过载** | 频繁 L2/L3 | 限流非关键来源（可选）、容量规划、优化/并行（§6.7）；若仍不可承受 → 降级产品功能（如仅做 display，不做门禁）并显式声明 | 不静默丢、不报假 SEALED；不把 PENDING 当“无风险” | 需要产品/工程决策 |

**关键点**：L2 必须让 `accepted > applied`（fence），否则旧快照仍会通过 `accepted == applied` 被当 fresh。**“清空队列”只能在 fence 之后作为 resync 的一部分**；不能悄悄清空并继续用旧快照。**PENDING 不是一种格子/群的保守值**：它是“当前没有可用结论”的明确信号；恢复只能靠完整二值基线。

### 5.3 备选策略与后果（为什么不是“直接丢”或“阻塞”）

| 选项 | 做法 | 后果 | 结论 |
|---|---|---|---|
| A. 阻塞 `put`/等待队列空位 | 主线程等 worker 腾位置 | 直接卡 tick；worker 慢/GC/大重建时最坏无界 | **禁止** |
| B. 丢弃并继续 | 满时丢掉该批，旧快照继续 fresh | 引擎与世界永久分歧；旧 `SEALED` 可能被当当前 → 安全事故 | **禁止** |
| C. 丢弃 + 标记脏 + 完整基线 resync（本设计 L2–L3） | fence；PENDING；权威完整基线重建 | 短时不可用/需重建成本；但保守正确 | **采用（默认）** |
| D. 同 tick 合并/合并排队批 | 适配层先合并；未来 engine 可合并**相邻 pending 批** | 减少队列压力；但跨 revision 合并需改水位/批边界/审计；不能丢掉“最终可见”的语义 | 适配层合并**采用**；engine 合并留待以后严格定义 |
| E. 溢出到磁盘/临时日志后异步重放 | 把队列写到 WAL/临时文件，worker 慢慢消化 | 需要额外 IO/格式/恢复/校验；磁盘满/损坏又引入故障；大延迟仍让查询 PENDING | 可作未来过载扩展（非 MVP）；不改变“PENDING 直到验证” |
| F. 降级为事件-only 对账/不保证 | 不 fence，靠周期扫描“大概补上” | 窗口内旧 SEALED；无法 sound | 只能作为**显式产品降级**（不做门禁），不能默认 |
| G. 限制世界修改/停止玩家编辑 | 反压到游戏层 | 保 tick 但伤玩法；可由产品选择（如大编辑排队/冷却） | 产品策略；引擎仍须 fail-closed |

**适配层侧的首选减压**：同 tick 同坐标合并；避免把 pre 事件直接入队；大操作不逐格；`stateId` 查找预计算。**引擎侧**：批处理合并、COW 只复制脏页、快照发布可合并相邻已应用 revision（只要 `snapshot.revision` 是最新已完整应用的；不能跳过未应用 revision 来“看起来 fresh”）。**不要做的事**：为了吞吐删掉旧值校验、把未完成/残缺的基线当作完整基线发布、把 raw 默认 BARRIER 当“已确认”、跳过 B/判定重算、把“当前”语义偷偷改成“上次结果”。

### 5.4 fence 与 resync barrier 协议（详细）

**目标**：队列满/缺口/基线失效时，不阻塞主线程、不静默丢、不让旧 `SEALED` 继续当 current；世界继续运行；恢复后从一致的新完整基线继续。

**协议（概念；实现可调整，但安全性质不可少）**：

1. **触发**：`submit` 无法接收（队满/单批过大），或 `reportGap`（提交异常/旧值失配/无法对账），或 `invalidateBaseline`（基线不再完整/权威不可得），或 engine 内部 verify 失败。engine 分配 `fenceRevision = acceptedRevision + 1`（不产生 delta；不调用 `StarMapStore.apply`），`acceptedRevision = fenceRevision`，`status = RESYNCING`，拒绝后续普通 `submit`（返回 `Overloaded(RESYNC_IN_PROGRESS)`）。
2. **适配层停止普通提交**；不再把世界变化送入普通队列。世界仍在运行；适配层开始准备权威**完整基线**。**不得**继续把 fence 后的变更当普通 batch 直接塞给 engine 期待“补上”；这些变更只能进入 resync 基线或作为 resync 后的新 delta。旧 `markUnknown`/逐页覆盖命令不存在。
3. **捕获基线**：适配层与 engine 通过 `requestResync(ResyncRequest)`/`WorldSnapshotSource.readBaseline` 确定一个基线点 `baseRevision`（可以就是 fence 或更新的逻辑点）与**覆盖整个 domain 的完整二值状态**：
   - 首选：存储层/WAL/世界镜像提供**与逻辑提交点一致**的整域完整 domain 快照（不需要主线程逐格；可分片读取后拼装/校验；**不依赖游戏 chunk 是否加载**）。
   - Paper 事件-only 兜底：只能从权威存储/整域可核验数据（必要时在后台把整域数据读齐）构造完整 domain 基线；**同步不到的实际变动不能保持 UNKNOWN 后继续发布**。若无法取得整域完整基线，resync 不能完成：保持 `RESYNCING`/`PENDING`，有界重试后 `FAILED`/不可用；**绝不发布部分基线/SEALED**。这是二值完备世界 + 领域常驻的直接后果（§7.4）。
   - 捕获期间世界继续变化：新变化要么包含在基线里（基线取更晚的提交点），要么被缓冲为 resync 后的 delta；缓冲有界，溢出 → 重新取基线或保持 `RESYNCING`/FAILED（不静默丢）。
4. **重建**：engine 在 worker（可并行只读预计算 + 单写者合并，§6.7）从**整域完整二值基线**构建 `StarMapSnapshot` + `SealEngine` 状态（A/B/群/树/判定）+ 运行期 B 类型（`BlockStateView` 可得的类型；持久化 B 类型由独立群存档补全/更新）；此过程不发布中间态；查询 `PENDING`。校验不变量（A/B/群/二值判定/摘要/Column 抽样/I1–I12/I-R*）；失败 → `FAILED`。
5. **发布**：发布 `PublishedState`，revision = 基线 revision（≥ fence，单调，不能小于已 fence 的 accepted）；`acceptedRevision = appliedRevision = r_resync`；状态回 `RUNNING`；之后适配层从 `r_resync + 1` 继续提交（如果基线已包含 fence 后的部分变化，则那些变化不再重复提交；适配层负责对齐）。
6. **不跳缺口**：resync 完成前，engine 不应用任何普通 batch；fence 后的 revision 序列只由 resync 产生。fence 前已 accepted 但未应用的批次（若队列里还有）要么被 resync 基线包含，要么在进入 RESYNCING 时丢弃并在基线中体现（适配层必须确保基线覆盖它们或重新捕获）；**不能保留旧批在 fence 后“补应用”**，否则会与基线重复/乱序。实现建议：fence 时清空数据队列（数据已由权威基线覆盖；丢弃的是内存中的批，不是丢弃“已提交世界变化”——基线负责补回），记录丢弃计数。
7. **失败**：resync 不可用/失败/校验失败/无法取得完整基线 → 重试（有界）后 `FAILED`；查询 `Unavailable`；旧快照仅历史；告警/运维或新 epoch 重建（§8）。
8. **计划性整域重建/基线切换（非 fence 触发）**：世界/维度整域重载、策略/映射/state schema 升级、恢复走 `REBUILDING`（或新 epoch 的新 engine）；全过程 `PENDING`；旧快照 stale、永不作为 current。**游戏 chunk 加载/populate/卸载既不是覆盖命令，也不是基线切换/失效信号**：它们只提供同步/对账提示；实际方块变化经普通 delta 或 `reportGap`/`invalidateBaseline` 处理，StarMap 不因 chunk 卸载而失效/变更。对账发现无法对齐的差异升级为 fence/resync。MVP 不存在“只重建某区域后发布”的路径。

**“world 继续变化而 engine RESYNCING”的产品体验**：查询 `PENDING`。若恢复慢，门禁不可用；这是 fail-closed 的代价，必须通过容量/告警降低发生频率（性能优化后置，§10 假设）。不能为可用性把旧 `SEALED` 放回去；若产品选择可用性优先，需要显式降级模式（例如门禁改用冗余直接扫描，或允许“上次结果”并承担风险），不在本轮默认。

### 5.5 基线失效/重建的范围

- **默认安全范围 = 整个 domain**：fence/队列满/缺口/基线失效/verify 失败 → 全 domain `RESYNCING`，查询全部 `Pending`；重建全 domain 的完整二值基线。原因：一次变化的受影响集合可能沿射线/群传播到很大范围（01 §7 最坏 `|Cand| ≤ 3×1023 + 1 = 3070` 格；群/整组 B 还可跨更大范围）；若只把某区域“降级为未知”而其余照常发布，等于把未知藏进局部，违背完整基线原则，且旧群/判定可能在区域外仍被误用。MVP 不值得为局部恢复冒 soundness 风险。
- **区域信息只作提示**：`BaselineInvalidation.regionHint`/`ResyncRequest.regionHint` 可用于日志、预估、并行分片读取/对账；**不产生区域级“已知/未知”状态**，不改变“整域完整基线才能发布”的规则。全量基线构建可在内部按区域并行读取/计算并合并，但对外发布点只有一个、内容必须是完整 domain。
- **重建范围升级**：任何区域对账不一致/无法对齐 → 全量重建；不允许只替换该区域 `StarMap` 而不更新 A/B/群/判定；不允许发布“部分重建”的快照为 fresh。若未来要做区域级 partial baseline（例如分片 domain 或区域所有权），必须单独设计归属/一致性协议并重新证明（§6.7.4），不得复用旧三值“局部 known/UNKNOWN”模型。
- **“只丢弃候选/只重算不发布”**：允许内部优化；对外只有在完整性与 verify 通过后才发布。不得发布不完整/未校验快照为 current。

### 5.6 过载相关指标（与 §3.5 合并观察）

`queue_depth`、`queue_bytes`、`queue_high_water`、`overload_count`、`fence_count`、`fence_cause`、`dropped_queued_batches`（fence 清空计数，需与 resync 配对解释）、`resync_duration`、`resync_total{reason}`、`resync_failure_count`、`baseline_invalidations_total{cause}`、`sync_lag`（accepted/已观察到的世界提交点与已同步点的差）、`sync_gap_total`、`pending_duration`、`pending_query_ratio`、`accepted_minus_applied_lag`、`max_batch_changes`、`oversized_batch_count`、`worker_restart_count`、`group_archive_write_total`/`group_archive_failure_total`。所有计数不得在主线程做重活/阻塞日志；用异步汇总/原子计数。

---

## 6. 版本、一致性、快照发布与查询

### 6.1 版本模型与不变量

**版本维度**：

| 维度 | 标识 | 何时改变 | 作用 |
|---|---|---|---|
| 世界实例 / 生命周期 | `EpochId`（新世界加载、engine 重启（策略选择）、世界替换、整域重建） | 重启/整域重载/世界替换/重建策略；新 epoch 不复用旧快照；旧 epoch 的迟到消息一律拒绝；**单个 chunk 加载/卸载不是 epoch 事件** | 拒绝旧世界/旧 engine 的迟到快照与批次；`.sbm` 记录 `writerSessionId`/epoch；世界重载/回滚即新 epoch |
| 语义策略 | `PolicyVersion`/`PolicyFingerprint`（policyHash + blockStateMappingHash） | 二值 `SealPolicy`（PASSABLE 列表；**默认仅空气**）或 state 映射变化 | policy 变了，A/B/群/判定都可能变；**必须整域重建/重分类**；旧快照/旧 `.sbm`/旧群存档不匹配即拒用/重建；没有 unknown policy |
| 状态模式 | `StateSchemaId`（`minecraftDataVersion` + state table version） | MC/映射表升级 | state id 只在 schema 内有意义；跨 schema 用 canonical state 重新映射/重建 |
| 逻辑版本 | `Revision`（单调、连续） | 每次被接受的版本化输入（delta 批、fence 占位、整域完整基线加载/resync/重建完成） | 快照身份、freshness、顺序与审计；**chunk 加载/卸载不占 revision** |

**水位与就绪不变量（必须始终成立）**：

- `I-R1`：`appliedRevision == snapshot().revision()`（`PublishedState` 内一致）。
- `I-R2`：`acceptedRevision >= appliedRevision`；等于时若 `status == RUNNING`、epoch/policy 匹配且完整基线已安装才可 `Current`；大于时必为 `Pending`（有未应用输入或 fence）。
- `I-R3`：所有被应用的 revision 构成从基线 `r0` 开始的连续前缀；**不跳号、不重放**。fence 占用一个 revision 但不对应 delta；resync 用完整基线发布覆盖它；`r_resync ≥ fence`。
- `I-R4`：一个 `PublishedState` 内的 `revision/epoch/policy/StarMap/SealSnapshot` 必须来自同一构建；读者不能混用不同 `PublishedState` 的对象。`StarMapStore` 是 worker 内部对象，不进入查询 API。
- `I-R5`：`SealSnapshot.groupAt` 返回的群必须属于该快照；`GroupId` 只在快照内有效（00/07 Q-11），不能跨 revision 持久绑定。
- `I-R6`：运行期 `BlockStateView` 与所在 revision 的 `StarMap`/批一致；发布后 `SealSnapshot` 的 B 元数据不再依赖该视图；旧视图不能被新 revision 复用。视图缺条目只表示 **运行期 type/state id 不可得**（B 项暂为 `Classified`），不改变二值分类/判定；**持久化 B 类型由独立群存档保证，每个 B 格必有类型（ADR-007）**；星图存档 `.sbm` v2 不含 B 类型。
- `I-R7`：`fence` 之后、resync 完成之前，不应用任何普通 batch；不发布“跳过 fence”的快照；查询 `Pending`。
- `I-R8`：新 `EpochId` 后，旧 epoch 的 `PublishedState`/迟到 batch/`BlockStateView` 一律拒绝或视为不可用；查询返回 `Unavailable(EPOCH_MISMATCH)`/`Pending`，不 SEALED。
- `I-R9`（整域常驻与基线就绪）：每个 `PublishedState` 都是**整域常驻的完整二值 domain 基线**上的发布态；`RUNNING` 蕴含整域已加载/校验并安装（域内无未加载块/未加载格）；`STARTING/REBUILDING/RESYNCING` 不提供 current 基线（`Pending`）；`FAILED/CLOSED` 不可用。**残缺基线/未完成 staging 永不进入正式 StarMap、不参与 A/B/群、不发布 SEALED**；raw 存储的缺省 `ALL_BARRIER` 不是完整基线；未同步/更新落后不是逐格状态；**游戏 chunk 加载/卸载不改变本不变量**。
- `I-R10`（二值 B/判定与类型）：已发布就绪快照内，每个群 `state()` 只有 `SEALED` 或 `OPEN`；`SEALED ⇔ 所有 B 格 BARRIER`；`OPEN ⇔ passableBoundaryCount > 0`；`boundaryCount = barrierBoundaryCount + passableBoundaryCount`；**B 只由 `A_set` 整组推导（`B_G=(⋃ shift A_G)\A_G`），不逐块 B；`armDir`/根/锚点不参与判定**；运行期 B 项只有 `Known`/`Classified`（均带二值 `SealClass`）；无 `Unknown`、无 leak/unresolved/unknown 计数。**群存档（若有）对每个 B 格必须有类型；运行期 `Classified` 不是完整群存档。**
- `I-R11`（A 双视图与树/朝向，ADR-009）：每个群 A 以 `A_set`（成员集合）与 `A_tree`（`armDir`+根/锚）两个视图维护，**同批/同发布事务原子更新**；`keys(A_tree)==bits(A_set)`；每群恰一个根；根 `target` 是 B 锚点（临时群可为旧群 A），非根 `target` 为同群 A 且沿 `target` 可达根→B、无环、无跨群 parent；`children` 由六邻格+`armDir` 现算；两视图不一致或树损坏时不得发布（以集合成员为准重建树，或回退精确 R0 BFS/整域重建；`Pending`/`Unavailable`，绝不 `UNKNOWN`）。整域构建/resync 也必须建立并校验 `A_set`/`A_tree`（初始树由重建器生成）；不存在只有 `A_set` 没有合法 `A_tree` 的可发布状态。

**revision 分配点**：当前骨架 `ChangeBatch` 不带 revision → engine `submit` 接受时分配；fence 也由 engine 分配。适配层的 tick/事务号只作诊断。**若未来把 allocation 移到适配层**，必须保持：提交顺序 = revision 顺序、连续、仅 engine 可发布 `applied`；本节其余规则不变。

**整域加载与就绪变化也是版本化输入**：整域完整基线加载/重建/resync 完成、`reportGap`/`invalidateBaseline` 的 fence，都是版本化/有序控制事件，必然体现为新 revision 或 `accepted > applied`。`accepted == applied` 不只是“方块 delta 都处理完”，也意味着**没有未完成的整域加载/resync/失效控制**。**旧 `markUnknown`、逐页 known/UNKNOWN 覆盖命令、chunk load 标 known、chunk unload 标 UNKNOWN 或触发基线切换/失效全部取消（ADR-008）**：游戏 chunk 加载/populate/卸载本身不占 revision、不逐格改变状态、不改变 StarMap 常驻/就绪、不触发 PENDING 或基线切换；它们只提供同步/对账提示，实际变动经普通 delta 或 `reportGap`/`invalidateBaseline` 处理；不存在逐格 UNKNOWN 或按 chunk 覆盖命令。

### 6.2 发布安全：不可变、COW、原子引用与回收

**推荐模型 [设计选择]**：**不可变快照 + 写时复制 + 单原子引用发布**。

1. **不可变**：`PublishedState`、`StarMapSnapshot`、`SealSnapshot`、`SealGroupView`、`BoundaryCell`、`BlockStateView`（对被读取的 revision 而言）在发布后不再修改。worker 不修改旧快照中的任何对象；新 state 要么指向共享的未变不可变对象（COW 共享），要么是新分配对象。群/树/判定更新不得就地改旧 `SealGroupView`；`A_set`/`A_tree`/`B_set` 草稿同样不得就地改旧快照可见的结构。
2. **COW**：`StarMapStore.apply` 从旧 `StarMapSnapshot` 克隆/重建脏 coarse bucket/细页/root 摘要（02 第四轮二值布局）；SealEngine 为受影响的 A/B/群构建新视图（03）；未变化部分共享旧不可变对象。失败的 apply 丢弃新对象，旧快照内容不受影响（但注意：**旧快照不再 fresh**，因为 accepted 已前进；见 §3.4）。**完整基线构建/resync 不是 COW 增量**：在 staging 中构造完整二值 `StarMapSnapshot`/`SealEngine` 状态，校验后一次性发布；staging 对象不暴露给读者，也不出现在查询 API。
3. **单原子引用**：worker 在最后一步 `published.set(new PublishedState(...))`（release 语义）；读者 `published.get()`（acquire）一次取完整组。**不要用两个独立原子变量**分别发布 StarMap 与 SealSnapshot——那会让读者读到 `StarMap(r)` + `Seal(r−1)`。**查询路径只读这一个引用**（或 `SealSnapshot` 自带 `starMap()` 的同一对象）。
4. **不要可变双缓冲**：两个可变 buffer 轮换 + 读者无 pin 会产生“读者还在读 buffer A，writer 已复用 A”的撕裂；需要读者 pin/RCU 宽限期才能安全。Java 堆内 MVP 用不可变 COW + GC 回收旧对象即可，避免双缓冲复杂度。若未来把页/native 内存放堆外，则必须引入引用计数/epoch-based reclamation：`PublishedState`/查询持有 pin 时页不得释放；旧快照回收等待所有读者退出（quiescent state）；`BlockStateView`/`.sbm` 映射同理。
5. **旧快照生命周期**：查询在调用期间持有 `PublishedState` 引用；返回的结果不应引用会被释放的临时对象（若返回 B 列表/群视图，它们属于该快照，调用方持有则保活）。长生命周期缓存（例如 UI 缓存整张快照）会阻止回收/放大内存；建议缓存 `(epoch, revision, verdict)` 或短时 pin，不要长期持有大 `SealSnapshot`。发布新快照不要求旧快照立即释放；GC 回收即可；off-heap 用 pin/RCU。保留历史快照环（用于历史查询）不是 MVP 需求；若要，需单独内存预算。
6. **发布失败**：构建新快照 OOM/异常/verify 失败 → 不改变 `published`；`accepted` 已前进（或按失败路径 fence）→ 查询 `Pending`/`Unavailable`；engine 进入失败/重建路径（§8）。不能因为“旧快照还在”就把它标 fresh；也不能发布部分构建结果。基线构建失败不得把旧 epoch/旧 policy 快照重新当作 current。
7. **可见性顺序**：`appliedRevision`/snapshot 发布之间不能出现“快照可见但 applied 未更新”或反之导致 gate 误判。gate 同时读两次 accepted 与 snapshot；发布者应保证快照对象内 revision 与发布同步。`awaitCurrent` 在发布后唤醒等待者（条件变量/队列）；不要忙等。
8. **运行期类型视图与群存档的一致性**：运行期 `BlockStateView` 的 revision 与 `StarMap`/批对应（由适配层 pin/COW，worker 读取期间不得被推进/复用）。视图缺条目只使运行期 B 项为 `Classified`，不影响二值分类/SEALED/OPEN；type 缺失不是 UNKNOWN。发布后 `SealSnapshot` 的 B 已内嵌运行期 stateId 或 `Classified`，不再需要该视图；旧 revision 视图可释放。**持久化 B 类型不来自 `.sbm`、不是 StarMap sidecar**：由独立群存档按群保存每个 B 格类型（含 mapping 版本），写入点绑定群/domain/epoch/revision/policy；恢复时独立校验；不得把运行期 `Classified`/旧群存档当完整类型数据（§7.6、§7.7、03）。
9. **`SealSnapshot` 最小字段建议**：下一轮建议加 `StarMap starMap()`（或 `PublishedState` 统一持有）、`EpochId epoch()`、`PolicyVersion policyVersion()`；本轮不改骨架。若暂不加，`SealQueryService` 必须持有并核对 epoch/policy（来自 engine/适配层），不能只靠 `Revision`（不同世界/重启后 revision 可能都从 0 开始）。

### 6.3 单写者、读者与顺序

- **唯一写者**：每个 domain 的 `StarMapStore`、`SealEngine`、`A_set`/`A_tree`、B/群/树、基线就绪状态、快照发布全部由同一个 worker 线程（单写者 actor）串行修改。**任何其他线程不得调用内部 mutate API**；`StarMapStore` 不暴露给查询/适配层；`invalidateBaseline`/`requestResync` 等由适配层经有序入口提交，由 worker 处理。
- **顺序**：worker 按 FIFO 顺序处理输入；一个批的 `StarMap` 更新、`A_set`/`A_tree` 原子更新（树切/新树/B∩A 合并/reroot）、B/群/判定更新、verify、发布是一个原子阶段（对读者不可分割）；失败时丢弃未发布的 COW 结果（并 fence/失败）。批内按集合语义（§4.2），批间严格按 revision。完整基线重建在 `RESYNCING`/`REBUILDING` 中串行构建，不与其他 apply 交错；发布是唯一可见点。
- **读者无锁**：读者读取 `published` 的不可变对象，不加写者锁、不阻塞 worker；多个读者可并行。`SealSnapshot.groupAt`/群查询、Column 查询都只读同一 `PublishedState` 内的对象。
- **不变量校验**：发布前（至少 debug/采样/可配置）检查 I1–I12（01 §8）、I-R*、二值 B/判定一致性（I-R10）与 A 双视图/树不变量（I-R11：keys/单根/无环/锚点/原子更新）；`verify` 成本可在生产采样/后台，但**任何失败必须 fail-closed**（不发布/转 FAILED），不能只记日志继续。测试/基准里可做全量 oracle 对比；生产用采样 + 结构不变量。整域加载/基线发布前至少检查“整域已加载、每个格已分类、A/B/群/判定自洽、`A_set`/`A_tree` 一致”；群存档持久化前检查“每个 B 格有类型、每 A 有 `armDir`、根/锚点存在且可重建校验 `A_tree`”。
- **`awaitCurrent` 同步**：等待者在 `published` 变化/条件通知时醒来；不持写者锁；超时返回 `Pending(TIMEOUT)`。等待者数量/时长进指标；不要把 `awaitCurrent` 放在主线程。
- **读者读取多个结果的一致性**：一次业务判断必须固定同一个 `SealSnapshot`（或同一个 `PublishedState`）读 `groupAt`、`state`、B/证据、Column；不要先 `snapshot()` 读群、再 `snapshot()` 读 B 或 Column（可能跨 revision）。`SealQueryService` 封装这一点；直接使用 `SealSnapshot` 的调用方需自行保证。

### 6.4 判定与可见性：二值判定、点查询与保守语义

> 本节取代旧三值版 §6.4。旧 `GOOD/LEAK/UNRESOLVED` 表、`LEAK 需 MISS` 规则、`UNKNOWN` 群判定、`UNKNOWN/PENDING` 组合、`requireFullCoverage` 严格模式全部退役（ADR-006 §4/§8、01 §4.1/§5.7）。在完整二值基线上，每个群只有 `SEALED` 或 `OPEN`，且不存在“等待补全的未知”。

**（1）群级判定（二值，完整基线）**

对群 `G` 的边界 `B_G`，每个 B 格只有两种分类：

| B 格二值分类 | 对判定的作用 |
|---|---|
| `BARRIER` | 该 B 格提供屏障；全部 B 格如此时为 `SEALED` |
| `PASSABLE` | 该 B 格是确认的漏气口（见下）；只要存在一个，群就是 `OPEN` |

群判定（仅对已发布、就绪快照中的群）：

| 条件 | 结论 |
|---|---|
| 所有 `q∈B_G` 满足 `κ(q)=BARRIER`（`passableBoundaryCount == 0`） | `SEALED` |
| 存在 `q∈B_G` 满足 `κ(q)=PASSABLE`（`passableBoundaryCount > 0`） | `OPEN` |

- **`passableBoundaryCount()>0 ⇔ OPEN`**；`SEALED ⇔ passableBoundaryCount == 0`。没有 `leakBoundaryCount()`、`unknownBoundaryCount()`、`unresolvedBoundaryCount()`；`boundaryCount = barrierBoundaryCount + passableBoundaryCount`。`BoundaryCell` 只有 `Known(pos, stateId, sealClass)` 与 `Classified(pos, sealClass)`，`sealClass ∈ {BARRIER, PASSABLE}`；**没有 `Unknown`、没有 UNRESOLVED 边界状态**。（与 [03](03-seal-groups.md) 对齐：若旧 API 暂时保留 `leakBoundaryCount()`，它只能是 `passableBoundaryCount()` 的纯别名，不得再按 MISS 计算，且不进入新 API。）
- **为什么 PASSABLE B 格一定是确认漏气（不需要 MISS 预计算）**：设 `q∈B_G` 且 `κ(q)=PASSABLE`。若 `q` 星封，则 `q∈A`；又 `q∈B_G=N6(A_G)\A_G`，故 `q` 与某 `a∈A_G` 6-邻接；`q,a∈A` 且邻接 ⇒ 同属 A 的一个 6-连通分量；`G` 是极大分量 ⇒ `q∈A_G`，与 `q∉A_G` 矛盾。所以 `q` 不星封；在**完整二值**世界中，`q` 必存在某方向无屏障（MISS），是已确认的漏气口。∎
- **`OPEN` 不需要 MISS 预计算/未知遮蔽判断**：二值且完备下，“B 中有 PASSABLE 邻格”本身就是确认漏气。旧“仅 PASSABLE 不能判 OPEN”的修正（S6/T13）只在三值/UNKNOWN 假设下成立，现仅作历史（01 §5.7）。
- **`SealGroupView.state()` 只返回 `SEALED` 或 `OPEN`**；`PENDING` 由查询层 freshness gate 产生，**不写入已发布快照的群状态**；也不存在 `UNKNOWN` 群状态。实现上若构建快照时某群校验未完成，不得发布该快照（应重建/失败）；不得发布“未就绪的群”让调用方自行判断。`SealState` 类型本身只有 `SEALED/OPEN` 两个值。
- **`SEALED` 的 soundness（二值完备世界）**：`Current(SEALED)` 只可能来自 fresh 的完整基线快照。设 pos∈A 且其群 G 的 B 全为 BARRIER。由 01 P1/P3，A_G 是 A 的最大 6-连通分量，且是被 BARRIER 完全包围的极大封闭空腔（不与开放边界相邻）。因为基线完整，不存在“未知补全后改变结论”的可能；A_G 的每个格是 PASSABLE 且六向 HIT，B 是 A 的全部直接外邻格，全部为 BARRIER。因此该空腔在 revision r 的权威世界中气密。若期间世界已提交变化但未被提交/报告（违反 A2），或状态映射/policy 不一致（违反 A3），或 epoch 不匹配（A6），或基线不再完整（`invalidateBaseline` 未被处理），则前提不成立——这些正是 04 要求适配层/存储层/运维必须保证的边界，且必须通过 `reportGap`/`invalidateBaseline`/fence 使 current 查询变为 `PENDING`/`Unavailable`。**引擎自身绝不把 `Pending`/`Unavailable`/失败/旧 epoch/不完整基线的结果改写成 SEALED。**
- **`OPEN` 的 soundness**：存在 PASSABLE B 格 q ⇒ q 非星封且邻接 A_G ⇒ A_G 不是完整的 PASSABLE 分量 ⇒ 群不气密。该结论不依赖任何 UNKNOWN 补全或 MISS 预计算。点查询的 `OPEN` 有更宽含义（见下）；群级 `OPEN` 始终由 `passableBoundaryCount>0` 支撑。
- **基线是前提，不是可选项**：完整基线未就绪（`STARTING`/`REBUILDING`/`RESYNCING`）时没有 current 群判定，只有 `Pending`；`FAILED`/`CLOSED` 为 `Unavailable`。**不存在“接受部分已知基线、把缺格当 UNKNOWN，然后只对部分群给 SEALED/UNKNOWN”的模式**；旧 `requireFullCoverage` 取舍随之取消（完整基线本来就是发布前提）。raw 存储缺省 `ALL_BARRIER` 不得绕过 readiness gate。

**（2）点查询 `tryCurrent(pos)` 的派生语义（`SealQueryService`）**

`SealSnapshot.groupAt(pos)` 只返回 `pos∈A` 的群；点查询是“**pos 是否位于某个 SEALED 群的 A 中**”的成员查询。它不改变群级判定的定义；`Current(OPEN)` 在点查询里的含义是“已确认：pos 不在任何 SEALED 群的 A 中”，并由 `reason` 区分具体原因。**群级 `OPEN` 仍是“B 有 PASSABLE 格”**；点查询对 `BARRIER`/非星封格返回 `OPEN` 不是“这些格是漏气边界”的声明。

在 fresh、完整二值基线的快照内（`SealQueryResult.Current` 或 `Unavailable`；无 `UNKNOWN` verdict）：

| 情形（pos 的状态） | 结果 | `reason` | 说明 |
|---|---|---|---|
| `pos ∈ A`，所在群 `SEALED` | `Current(SEALED)` | `SEALED_CONFIRMED` | 唯一返回 SEALED 的情形 |
| `pos ∈ A`，所在群 `OPEN` | `Current(OPEN)` | `BOUNDARY_OPEN` | 该群 B 存在 PASSABLE 格（`passableBoundaryCount>0`）；不再有 UNKNOWN 分支 |
| `pos ∉ A`，`κ(pos)=BARRIER` | `Current(OPEN)` | `TARGET_NOT_PASSABLE` | 不是可通行空气格，确认不属于 SEALED 空气腔；**不是**“检测到某个漏气边界” |
| `pos ∉ A`，`κ(pos)=PASSABLE` | `Current(OPEN)` | `NOT_STAR_CLOSED` | 完整二值世界中，不在 A 的 PASSABLE 格必非星封（至少一向 MISS）⇒ 确定不在 A，故不在任何 SEALED 群 |
| `pos ∉ A`，`κ(pos)=PASSABLE`，但 six-direction HIT（按定义应属 A） | `Unavailable` | `INCONSISTENT_SNAPSHOT` | 违反 I1/I5，说明引擎不变量/实现错误；fail-closed、不返回 SEALED；engine 应转 FAILED/重建 |
| `pos ∉ domain` | `Unavailable` | `OUT_OF_DOMAIN` | 超出可判定范围；不是空气/实体/未知格；适配层应提示“超出可判定区域” |
| 不 fresh / 基线未就绪 / 正在重建 / 事务 fence / 超时 | `Pending` | `STALE_REVISION` / `BASELINE_NOT_READY` / `RESYNC_REQUIRED` / `TIMEOUT` | 优先于以上；**不返回任何 verdict**；基线未就绪是整个 domain 的 Pending，不是逐格 UNKNOWN |
| `FAILED` / `CLOSED` / epoch、policy 不匹配 | `Unavailable` | `ENGINE_FAILED` / `ENGINE_CLOSED` / `EPOCH_MISMATCH` / `POLICY_MISMATCH` | 不返回 SEALED/OPEN verdict；旧快照仅历史 |

- **fresh 下点查询没有 `UNKNOWN` 分支**：完整二值基线使每个格要么确定在 A（然后其群非 SEALED 即 OPEN），要么确定不在 A（BARRIER 或 PASSABLE 非星封，均为 OPEN 的成员判定）；只有“不变量被破坏”“越界”“引擎失败/不匹配”用 `Unavailable` 表达，恢复中/落后用 `Pending` 表达。旧的 `BOUNDARY_UNRESOLVED`、`STAR_STATUS_UNKNOWN`、`TARGET_UNKNOWN` 全部删除。
- **`TARGET_NOT_PASSABLE` 的语义提示**：对气密玩法，通常应把“目标不是空气格”当作“没有可居住的密封空气”；用 `reason` 给用户更准确的信息（“这里不是空气格” vs “这里漏气”），不要一律显示“漏气”。`OPEN` 的点查询原因不是群级漏气证据；要定位漏气 B 格，请读 `SealGroupView` 的 B 列表/PASSABLE B 格或 `passableBoundaryCount`。
- **若需要“整栋建筑/一个区域是否都气密”**，不要用单点 query 代替区域判定：需逐一检查目标 A/房间的群（或由上层定义建筑与目标群）；本设计不定义“建筑”实体，只定义 A 群与点成员关系。产品可在 A 群上绑定房间/气闸语义（07 Q-11）。
- **基线未就绪不产生逐格结果**：没有“这个坐标暂时未知，但别的坐标可以查”的模式；整个 domain 的 `tryCurrent` 都是 `Pending`/`Unavailable`。适配层若要展示进度，可另行暴露“基线构建进度/哪些 chunk 尚未读取”，但这不是 `StarMap`/`SealState` 的第三类值，也不能被门禁消费。

**（3）可见性规则小结**

| 想得到 | 可以返回 `Current(SEALED)` 的条件 | 否则 |
|---|---|---|
| 群级（某个 `SealGroupView`，fresh） | `status==RUNNING`、完整基线、epoch/policy 匹配、accepted==applied==revision、无 fence；且该群 B 全 BARRIER | `Pending`（不 fresh/重建中）；`Current(OPEN)`（B 含 PASSABLE） |
| 点查询（fresh） | `pos∈A` 且所在群 `SEALED` | `Current(OPEN)`（已确认不在 SEALED 群）；`Unavailable`（越界/不变量失败/失败） |
| 旧快照展示 | **永不**标 current SEALED | `HistoricalVerdict`，带 revision/epoch，`fresh=false`；UI 必须显示非当前 |
| 失败/关闭/epoch、policy 不匹配 | **永不** | `Unavailable`；恢复中为 `Pending` |
| 基线未就绪/不完整/正在重建 | 不可凭任何格/任何旧快照判 SEALED | `Pending`（可恢复）或 `Unavailable`（失败）；**不产生 UNKNOWN 格** |
| 越界/超出 domain | **永不** | `Unavailable(OUT_OF_DOMAIN)`；适配层提示不可判定 |

**`SEALED` 的保守性证明（在 A1–A8 下）**：假设 `tryCurrent(pos)` 返回 `Current(SEALED)`。则由 §3.4，`status==RUNNING`、快照是完整二值基线且 fresh：`accepted == applied == r`、epoch/policy 匹配、无 fence/pending。由点表，`pos∈A` 且其群 G 的 B 全为 BARRIER。由 A2、A3，在 revision r 的权威世界中，基线的二值分类与快照一致（任何未报告变化/基线失效必须已使 current 变为 PENDING/Unavailable）；由 01 P1/P3，A_G 是完整的 PASSABLE 分量且 B 全 BARRIER，因此该空气腔被屏障完全包围、不与开放边界连通，气密。完整基线不存在待补全的未知格，“远端未知绕过 B”的问题不再存在；若仍有未报告变化、策略不一致、基线不完整或 epoch 不匹配，则违反 A2/A3/A6/A8——这些正是 04 要求适配层/存储层/运维必须保证并由 `reportGap`/`invalidateBaseline`/fence 暴露的边界。**引擎自身绝不把 `Pending`/`Unavailable`/失败/旧 epoch/残缺基线的结果改写成 SEALED。**

> **产品语义提醒**：用户 Q-04 已确认**当前默认 PASSABLE 列表 = 空气 only（`air`/`cave_air`/`void_air` 等空气状态）；其余一切方块状态默认 BARRIER**——水/岩浆/气泡柱、玻璃/染色玻璃、树叶、冰、半砖、楼梯、栅栏/墙、打开或关闭的门/活板门/栅栏门、火、植物、火把、按钮、地毯、传送门、未识别模组方块全部是 BARRIER。玻璃/门等不再有“默认可通行”的配置；策略可整体替换，但改变 PASSABLE 列表属于策略变更并需整域重建。默认 BARRIER 可能把未知模组空气当作墙（ADR-006 §后果）；若需要保守的“部分已知”，必须另建显式外部覆盖层（不能作为 StarMap 第三类格），且不能放在本管线热点中。`SealState` 的 `OPEN` 表示“已判定不气密或目标不在 SEALED 腔中（点查询）”，不是“暂未判定”；“暂未判定”只由 `Pending`/`Unavailable` 表达。

### 6.5 典型竞态与结果

| 场景 | 观察 | 结果 | 说明 |
|---|---|---|---|
| 提交后立刻查询（同 tick） | `accepted=r`，`applied=r−1` | `Pending(STALE_REVISION)` | 正常；不是错误；用 `awaitCurrent`（off-main）等待 |
| 下一 tick 查询，worker 仍未处理 | 同上 | `Pending` | 与 tick 数无关；只看水位/状态 |
| worker 正在应用批 r | 快照仍是 r−1；`accepted=r` | `Pending` | 读者看不到部分应用；COW 未发布 |
| worker 刚发布 r | `accepted=applied=r`，`RUNNING`，epoch/policy 匹配，完整基线 | `Current(SEALED/OPEN)`（按快照） | fresh；一次取同一 `PublishedState` |
| 发布后又有新提交 r+1 | `accepted=r+1`，`applied=r` | `Pending`（即使 r 快照是 SEALED） | 不能拿旧 r 的 SEALED 当当前；`await` 等 r+1 或新的 current |
| 慢读者持有 r 快照，世界已到 r+5 | 读者对象仍是 r（历史） | 对象内结果仅对 r 有效；`snapshotOnly` 强制非当前 | 必须用 revision/epoch 标注；安全逻辑不得用旧对象；不影响 fresh gate |
| 查询读快照时恰有新提交 | `a1 != a2` 或 `snap.rev != a2` | `Pending(STALE_REVISION)`（重试/等待） | 无锁 seqlock 式检查；线性化点明确 |
| 队列满，`Overloaded(fence)` | `accepted=fence`，`applied<fence` | `Pending(RESYNC_REQUIRED)`；`RESYNCING` | 不重试旧批；进入完整基线 resync；不跳缺口 |
| 旧值失配/重复批 | 触发 `reportGap`/fence | `Pending` → resync；期间无 Current(SEALED) | 严格模式；重复/缺口不能静默 |
| 基线构建中（启动/初始构建） | `STARTING`/`REBUILDING`，无 current 基线 | `Pending(BASELINE_NOT_READY)` | 不是逐格 UNKNOWN；raw 默认 BARRIER 不被当作基线发布 |
| 世界重载/重启（旧快照仍在内存） | epoch 不匹配或新 engine `STARTING` | `Pending`（新 engine 构建中）/`Unavailable(EPOCH_MISMATCH)`（旧 engine） | 新完整基线发布后才可能 Current(SEALED)；旧 epoch 永久失效 |
| 策略/映射升级（policy hash 变） | 旧 policy 快照不匹配；engine 进入 `REBUILDING` | 重建期间 `Pending(BASELINE_NOT_READY)`；旧快照 stale；旧 `.sbm`/旧群存档不匹配；新 policy 整域完整基线发布后 Current | 没有 unknown policy/LEAK 证据沿用；整域重建；默认策略 air-only |
| 计划性整域完整基线切换（policy/schema/新 epoch/整域重载） | 旧快照 stale，engine `REBUILDING` | `Pending`；完成后 `Current` | 不是逐格 unknown→known，也不是 chunk 切换；旧快照仅历史 |
| 群存档缺失/不完整/不匹配（B 类型缺、`armDir`/根锚缺或非法、A/朝向/B 不一致、绑定不符） | 独立群存档/`A_set`-`A_tree` 重建校验失败；**不影响 StarMap 常驻/就绪与二值判定** | 不以旧群存档报 SEALED；从当前 StarMap 重算 A/B/群与 `A_set`；有效群存档则重建 `A_tree`，否则按当前 A/B 重建合法树；B 类型用运行期视图补齐并重写群存档；缺类型且无视图 → 群存档不完整（须补全/重建） | 不把群存档当 StarMap 附属；运行期 `Classified` 不等于完整群存档；StarMap 存档加载不依赖群存档；A 朝向/树不在 `.sbm` |
| 运行期 chunk 加载/populate（StarMap 已常驻） | **不逐格改变 StarMap、不标 known、不占 revision、不触发 PENDING/基线切换**；仅同步/对账提示；若加载/生成带来实际方块变化 → 由同步机制作为普通 delta 提交或触发对账缺口 | 无实际变化/同步一致 → 原 `Current`；实际变化随批发布；同步无法覆盖/不一致 → `reportGap`/`invalidateBaseline` → 整域 resync | 不把 chunk load 当 known；不产生逐格 known/unknown；不因 chunk 加载切换基线 |
| chunk 卸载（游戏侧） | **StarMap 整域常驻；不卸载/不失效/不降级/不触发 PENDING/基线切换/epoch 切换**；不占 revision；游戏卸载 chunk 只是游戏侧内存管理 | freshness 满足时仍 `Current`（StarMap 内容不变）；不因卸载产生 `Pending`/`Unavailable` | 不把 chunk 卸载当 UNKNOWN/未加载；不切换基线；若同步机制自身无法覆盖卸载期间的实际变化 → 属同步缺口，按 `reportGap`/`invalidateBaseline` 处理（不是卸载的 StarMap 语义） |
| worker 异常/OOM | `status=FAILED` | `Unavailable(ENGINE_FAILED)` | 旧快照仅历史；重建/重启；不自动当 fresh |
| 基线不能构建（无完整来源/重试耗尽） | `status=FAILED` | `Unavailable` | 不发布部分基线、不报 SEALED；产品明确不可用 |
| B 单元格子：PASSABLE B vs 全 BARRIER B | 按 §6.4（1） | 存在 PASSABLE B → `OPEN`；全 BARRIER → `SEALED` | 不再有“UNKNOWN 与 OPEN 共存/UNKNOWN 优先于 SEALED”的组合；`PENDING` 只由版本/就绪层决定，优先于一切 |
| 不变量校验失败（I1–I12/I-R*，含 B/判定不一致） | verify 失败 → `FAILED`/`RESYNCING` | `Unavailable` 或中断期间 `Pending`；绝不 `Current(SEALED)` | fail-closed；不得仅告警继续 |

### 6.6 查询 API 草案（语义；签名见 §9）

- **`SealSnapshot`**（现有骨架，二值修订）：`revision()`、`groups()`、`groupAt(pos)`、`SealGroupView.state()`/`boundaryCount()`/`barrierBoundaryCount()`/`passableBoundaryCount()`/B 列表；快照内一致，**不自动代表 current**；群状态只 `SEALED/OPEN`；B 项二值 `Known`/`Classified`（运行期类型视图可得时 `Known`，否则运行期暂为 `Classified`；持久化群存档必须为每个 B 格保存类型）。
- **`SealQueryService`**（集成层提案，下一轮）：绑定当前 engine/epoch/policy；`tryCurrent(pos)` 非阻塞，返回 `SealQueryResult`（`Current(SEALED/OPEN)` / `Pending` / `Unavailable`）；`awaitCurrent(pos, timeout)` 仅非主线程；`snapshotOnly(snapshot, pos)` 返回 `HistoricalVerdict`（仅历史/展示，`fresh=false`）；`columnAt(pos)` 过同一 freshness gate，返回与 `SealSnapshot` 同 `PublishedState` 的六向 `ColumnResult`（或 `Pending`/`Unavailable`）。`awaitGroup`/`tryGroup` 可后续按需。
- **`StructureEngine.columnAt(pos)`（如保留）：** Column 查询应读与 `SealSnapshot` 同 revision 的 `StarMapSnapshot`；建议通过 `SealSnapshot.starMap()`/`PublishedState` 一起取，或用 `SealQueryService.columnAt(pos)`（先过 freshness 或显式标历史 revision）。不要从 `StarMapStore` 直接读。返回的 `ColumnResult.hitMask` 是六位二值结果（`0..63`）；**没有 `unknownMask`**；`p` 自身不计入六条射线；`p∉W` 拒绝。
- **`requiredRevision`**：调用方在请求时记录 `required = engine.acceptedRevision()`（或在世界提交后取最新）；`tryCurrent` 隐含要求 `applied == accepted`；`awaitCurrent` 等到达 current。若调用方只要“至少包含我提交的那批 r”，在存在后续 pending 时仍建议等待 current（安全逻辑）或明确用 `snapshotOnly`（历史，不用于门禁）。05 的 `requiredRevision` 语义与此兼容：不能对覆盖未发布事件的查询返回 SEALED。
- **超时**：`awaitCurrent(timeout)` 超时 → `Pending(TIMEOUT)`；是否允许继续等待/改用更保守策略由产品定；默认拒绝而不是回退到旧 SEALED。
- **结果与新鲜度**：`Current` 仅在 fresh 时返回；`Pending`/`Unavailable` 不携带 verdict，调用方必须按“无当前结论”处理（默认拒绝/延迟）。`snapshotOnly` 的 `HistoricalVerdict` 永不用于门禁；UI 必须显示“last verified @ r / 非当前”。

### 6.7 多 sector / 多 domain / 分区并行

#### 6.7.1 拓扑与命名

- **`DomainKey(worldKey, origin)`**：一个逻辑 1024³ domain；`origin` 是 domain `local(0,0,0)` 对应的**世界坐标**（i64×3），即 `local = world − origin`。`worldKey` 标识世界实例（维度 key + world UID/不透明 16B 等；02 `.sbm` v2 头有 `worldKey`）。`SectorKey` 可作逻辑分片标签（`sectorX/Y/Z` i32；逻辑坐标 1024 对齐）；一个 domain 至少对应一个 sector，多个 domain 可平铺。
- **默认部署**：一个逻辑 domain 覆盖一个 1024³ 窗口；`worldOrigin` 例如 overworld `(0,−64,0)`，使世界高度 `[−64,320)` 完整落在 local `y∈[0,384)`；**不在世界坐标上按 1024 切 Y**（否则跨 y=0 建筑被切裂；00 D-19、07 Q-05）。水平方向若目标地图 1024×1024，取一个窗口即可；多个 1024³ 窗口 = 多个 domain。
- **多世界/多维度**：每个世界（维度）至少一个独立 engine/domain；世界 key 不同 → 永不合并群/共享状态；快照按 world/domain 查询。传送门等只是方块，按其 state 分类；跨维度不构成同一气腔（除非产品另行定义魔法连接，不在本轮）。世界/维度**整域**卸载、关闭、重载或替换 → 对应 domain 的 epoch 切换/整域完整基线重建；期间 `Pending` 或不可用。**单个游戏 chunk 加载/卸载不改变 StarMap/epoch/就绪**（ADR-008；§7.4）。
- **查询路由**：适配层/服务把 `(world, worldPos)` 映射到 domain（`worldPos − origin ∈ [0,1024)³`）；不在任何 domain → `Unavailable(OUT_OF_DOMAIN)`；不是空气，也不是 UNKNOWN 格；UI 显示“超出可判定区域”。跨 domain 的结构不能仅靠各 domain 的分片判定（§6.7.2）。

#### 6.7.2 跨 domain 的群：MVP 不支持，但不会误报 SEALED

**MVP 规则 [设计选择]**：群/判定只在单个 domain 内计算；**跨 domain 不合并群**；domain 边界为开放真空（默认）。跨边界建筑首版**不支持**判定为气密；查询返回无群或 `OPEN`（或越界/未就绪的 `Unavailable`/`Pending`）；不得把多个 domain 的局部 SEALED 拼接成全局 SEALED。

**为什么开放边界下跨边界结构不会被误报 SEALED（[已证明]，二值修订）**：设某 domain D 内按开放边界计算得到群 `G`，且快照就绪、`G` 为 `SEALED`（即 `B_G` 全为 BARRIER）。则：

1. 由定义，`A_G` 中每个格在 D 内六向都命中 BARRIER（否则不星封，不可能在 A）；也就是说 A 格的任何射线都没有穿出 D 的开放边界——穿出即 MISS。特别地，A 格不可能位于 D 的边界上（边界格向外射线为空、立即 MISS）。
2. 若 `G` 邻近 D 的边界：取与 A 相邻的边界外邻格（仍在 D 内）。若它为 PASSABLE，则它不星封（边界空气不星封），故它属于 `B_G` 且为 PASSABLE ⇒ `G` 应为 `OPEN`，与 `SEALED` 矛盾；所以与 A 相邻的边界格只能是 BARRIER。因此 `G` 的 A 集合被 D 内的 BARRIER 完全封闭，不存在经由 D 边界的空气通路。
3. 因此 `G` 在完整世界中也真正封闭：D 外的空气/屏障无法通过 D 内 BARRIER 与它连通；若结构延伸到 D 外，D 内部分在开放边界下只能表现为 `OPEN`/无群，不会被判 `SEALED`。**结论：按 domain 独立计算 + 开放边界 + 完整二值基线是 fail-closed 的：跨 domain 结构最多得到“不气密（OPEN）/无群”，不会得到虚假 SEALED；未就绪时则是 Pending/Unavailable，同样不报 SEALED。**

- 注意前提：**边界必须开放**。如果在多 domain/多 sector 部署中把边界配置成“墙/封闭”（closed boundary），则跨边界建筑会被两个 domain 各自当成“被边界墙封住”而可能分别报 SEALED（或整体被错误判定）；**closed boundary 只允许单 domain 的封闭测试世界使用**，不能与多 domain 混用。默认严格 open。
- 跨边界建筑的可玩性：玩家可能把基地建在 domain 边界上；产品必须配置 domain/window 使其完整覆盖建筑，或明确告知“超出可判定范围”（07 Q-05）。适配层应在建筑/查询越界时返回 `OUT_OF_DOMAIN`/`Unavailable`，UI 显示“超出可判定区域”，而不是“漏气/密封”。可未来把逻辑 domain 扩大（如 2048³，仍单 owner）或做重叠 halo 的跨 domain 协同（复杂，非本轮）。
- **完整基线是按 domain 定义的**：每个 domain 的 `PublishedState` 只对其 W 内的完整二值分类负责；跨 domain 不共享基线/纪元。一个 domain 的基线失效（`RESYNCING`）不影响其他 domain 的 current 结果。

#### 6.7.3 多 domain 并行 vs 单 domain 内并行

| 阶段 | MVP | 可并行？ | 说明 |
|---|---|---|---|
| 主线程捕获/合批/提交 | 每世界主线程/sequencer | 不同 domain 可各自并行（不同世界） | 每 domain 维持自身提交顺序；跨 domain 无全局 revision 需求 |
| 队列/worker | 每 domain 一个单写者 | 多 domain 并行 | 独立队列/快照/epoch/基线；无共享可变状态；一个 domain 故障不污染另一个 |
| 单批 apply（StarMap/SealEngine/A 双视图/快照） | 单 worker 串行 | **不并行写** | 共享 `A_set`/`A_tree`/群/B 元数据；树切/新树/reroot/B∩A 合并/发布不并行；锁拆分风险高 |
| 全量基线构建 / 大重建 | 单 worker 主导 | **可只读并行**：分片扫描、候选星封计算、局部统计 → 单写者合并/校验/发布 | 读同一权威完整基线；分区不跨未定边界；边界群由 owner 合并；`A_set` 的只读候选/成员计算可分片，**`A_tree` 的初始根/朝向与 reroot/合并由单写者构建/校验**（树不得由并发写者各自挂接）；**中间结果不发布**；最终必须得到完整 domain 基线与一致且校验通过的 `A_set`/`A_tree` |
| 运行期对账/局部重算（优化） | 单 worker | 可只读并行计算**互不相交**区域；单写者合并；共享群/`A_tree`/边界不并行 | 仅内部优化；输出仍必须通过完整基线/完整 A/B/群更新，不得仅替换区域 StarMap 后发布；区域不能单独“降级为未知” |
| 查询/Column | 无锁并行读者 | 是 | 只读不可变 `PublishedState`；读者多无锁；不读 `StarMapStore` |
| 持久化（`.sbm` v2 / 独立群存档 / journal） | 从不可变快照/群状态流式写（独立 IO 线程/任务或外置 DB） | 可与下一批并行 | 不阻塞 worker 的发布路径；写入的是已发布/已冻结 revision；慢 IO 不反压主线程（有独立缓冲/降级策略）；`.sbm` v2 仅 StarMap；群存档独立按群写；二者均非世界权威 |
| 指标聚合 | 异步 | 是 | 不阻塞主线程/发布 |
| 多 domain 的 seal 判定 | 各 domain 独立 | 是 | 无共享群；跨 domain 不合并；各自完整基线 |

**什么时候才扩展并行 [待验证]**：先测单写者。若 200 跨度典型增量的端到端 p99 达不到目标，先 profile 阶段（StarMap COW vs 射线/候选 vs 整组 B/群/判定重算 vs 快照发布 vs 排队/GC）；若瓶颈是**可并行的只读计算**（完整基线构建/大重建/多个互不相交区域的内部重算），引入“fork 只读子任务 → 单写者合并/校验/发布完整基线”；若瓶颈是单 domain 吞吐且独立 domain 多，靠多 engine 横向扩展；若必须让单个超大 domain/群并行写，才考虑分区所有权（下节），且必须重新证明一致性。**不要为了用满多核而先拆群。**

#### 6.7.4 若未来分区/跨区协同：所有权协议（避免死锁/双写）

若未来需要把一个 domain 拆成多个可变分区或支持跨 domain 群，必须先满足以下规则（本轮不实现，只给约束）：

1. **唯一 owner**：每个可变状态单元（页/群/脏区/快照版本/完整基线片段）在任意 revision 只有一个写者；非 owner 只读或发消息，绝不直接写。所有权由确定性规则（如 domain/区域 hash 或单写者协调器分配），并带 epoch/term。
2. **消息传递，不跨分区持锁**：partition worker 之间不嵌套获取彼此锁；不阻塞等待另一分区（同步 RPC 可能死锁）；用有界邮箱/异步请求 + 超时；全序由协调者或确定的分区顺序保证（避免环）。
3. **群归属**：跨分区群只能有一个 owner；其他分区只提供边界/射线/候选数据。群合并/分裂导致跨区时，需通过“quiesce → 在 revision r 冻结 → 发布快照 → 移交所有权/term+1 → 新 owner 从 r+1 继续”的 handoff；旧 owner 之后带旧 term 的写入一律拒绝。按空间/域分区 + 显式 handoff 更可控；按组 hash 在合并/分裂时归属频繁变更，不推荐。
4. **一致性栅栏与完整基线**：跨分区提交必须在同一 revision/快照语义下线性化（coordinator 分配 revision；或分段 revision 合并为全局快照）；不能出现分区 A 已发布 r 而分区 B 仍 r−1 却拼成一个“快照”。每个分区/全局快照仍须是完整二值基线；若不能提供全局一致基线，查询必须返回各分区 revision 并拒绝跨区 SEALED（或只对单分区内结论负责）；**不得用“某分区未就绪=逐格 UNKNOWN”掩盖不一致**。
5. **双写禁止**：任何“为降低延迟两处都写，再对账”的设计都需要冲突解决/回滚/防止读者看到中间态；在没有严格协议前不做。宁可慢/不可用，不可错误 SEALED。
6. **失败处理**：owner 失联/基线不可用 → 该分区 `Pending`/`Unavailable`；新 owner 只能在权威完整基线/新 epoch 上重建；旧 owner 的迟到写入被 term/epoch 拒绝。
7. **扩展门槛**：单写者 + 多 domain 横向 + 只读并行仍达不到目标；有基准与 profile 证据；能承担 handoff/一致性的复杂度与测试成本；产品确实需要跨区建筑/单超大 domain。否则保持单写者。

**Folia/区域多线程**：本设计基线是 Paper 主线程（单提交者）。Folia 等区域线程模型下，不同区域线程可能并发改世界；适配层必须引入全局或按 world 的 sequencer 把“已提交变化”排成单序列，并保证同一 tick/事务的批语义/旧值链；否则只能按 domain 拆给不同 engine 且接受跨区域不判定/无法保证完整基线。无法观测的实际世界写入/同步缺口会使基线不再有权威保证 → `reportGap`/`invalidateBaseline` → `Pending`，而不是逐格 UNKNOWN；也不是把 chunk 未加载当 StarMap 未加载。该适配不在本轮范围，必须单独立项设计/测试（research notes 未核实）。

### 6.8 并发阶段总表（供实现/测试对照）

| 步骤 | 线程/角色 | 可变状态 | 可见性 |
|---|---|---|---|
| 捕获/合批 | 适配层主线程/sequencer | 适配层本地缓冲 | 不可见 |
| `submit` | 主线程（engine 入口） | 队列、acceptedRevision、fence（原子/锁自由小临界区） | 推进 accepted；不发布状态 |
| 出队/apply | worker 单写者 | `StarMapStore` COW、SealEngine/群维护构建、`A_set`/`A_tree` 原子更新（树切/新树/B∩A 合并/reroot）、B/群/判定 | 未发布前不可见 |
| A 双视图校验/回退 | worker 单写者 | `A_set`/`A_tree` 校验；不一致/损坏 → 以集合成员为准重建树 / 回退精确 BFS 或整域重建 | 不一致不发布；`Pending`/`Unavailable`，绝不 `UNKNOWN` |
| verify/publish | worker | 不可变 `PublishedState`、原子引用、条件通知 | 发布后可见；`applied` 更新；仅完整基线可发布 |
| 查询 | 任意读者线程 | 只读同一 `PublishedState` | fresh → `Current(SEALED/OPEN)`；否则 `Pending`/`Unavailable`；历史快照仅 `HistoricalVerdict` |
| 整域完整基线加载/resync | worker + 只读并行任务 + `WorldSnapshotSource`/同步源 | staging 整域基线、新 `StarMap/Seal` 状态（含重建 `A_set`/`A_tree` 与校验）；旧发布不动；群存档独立校验/更新 | 期间 `Pending`；整域完成后原子发布；无逐格 UNKNOWN；chunk 生命周期不参与 |
| 基线失效/fence（同步缺口、对账不一致、来源/校验失败） | 适配层控制入口 + worker | `accepted` 前进（fence）、`RESYNCING`、队列清空计数 | 立即 `Pending`；旧快照 stale；**不因 chunk 卸载触发** |
| 持久化 | 持久化线程/任务 + 群存档外置存储 | `.sbm` v2 / 独立群存档 / journal | 只写派生数据；不改变 fresh 语义；v1 不作为当前基线；群存档不是 `.sbm` sidecar |
| 游戏 chunk 生命周期 | 适配层（游戏侧） | 无 StarMap 状态变化 | **不改变 StarMap/快照/revision/就绪**；仅作同步/对账提示 |
| 指标 | 异步 | 计数器/直方图 | 不影响正确性 |

### 6.9 并发/集成回归矩阵（二值；旧三值用例退役）

> 以下为 **04 口径的并发/集成测试要求**，供 05 与实现测试对照；不声称已实现或已测量。参考实现/现有测试仍为旧三值，迁移前旧测试通过不代表满足本矩阵。完整 oracle/黄金向量以 01 §10（T1–T12）与 05 第四轮为准；树驱动/A 双视图/群存档 `(coord, armDir)` 的 04 口径见 §2.5 与 CI-23..CI-29。05 §4.9 的 T-C1–T15 与本矩阵互补：`snapshotOnly`/`HistoricalVerdict.fresh=false`、`PENDING`/`Unavailable`、fence/epoch/基线切换等命名已按 §3.4/§9.4 对齐；05 中 `T-C15` 的基线原子切换对应本文 CI-06/CI-08/CI-10/CI-19。

**测试钩子/故障注入（仅测试/诊断构建；05 §4.9 的注入点，生产不暴露后门）**：

- `pauseWorker()/resumeWorker()`：在 apply/publish 前阻塞，验证主线程不等待、查询 `Pending`、`Overloaded` 可发生（CI-01/02/04）。
- `blockQueue()/fillQueue(n)`：填满队列触发 `Overloaded(fence)`，验证不跳缺口、不分配新 revision、fence 后普通提交被拒（CI-04）。
- `advanceAcceptedWithoutPublish()`：人为制造 `accepted > applied` 窗口，验证 `a1/a2` 与 freshness gate（CI-01/11）。
- `failNextApply()/failNextPublish()/failNextVerify()`：失败不污染旧快照、不发布、转 `FAILED`/`RESYNCING`（CI-12/15）。
- `delayBaseline()/withholdBaseline()/partialSource()`（`WorldSnapshotSource` 注入）：整域基线缺失/迟到/只读到部分区域，验证 `Pending`/`Unavailable`、不发布部分基线（CI-06/07）。
- `injectSyncGap(cause)/simulateUnobservableChanges(regionHint)`：模拟同步机制无法覆盖实际世界变动（**不是 chunk 未加载/卸载**）；适配层应 `reportGap`/`invalidateBaseline` → 整域 `RESYNCING`/`Pending` → 整域完整基线 resync（CI-07/10/18）。
- `driveChunkLifecycle(load/unload/populate, optionalChanges)`：驱动游戏侧 chunk 生命周期（可带“加载时产生的实际变化”）；断言 StarMap 常驻/就绪/分类不变、不产生 PENDING/基线切换/UNKNOWN；若带实际变化则只能经普通 delta 同步或同步缺口处理（CI-09/10）。
- `holdSnapshot()`：读者长期持有旧快照，验证不可变/回收/旧快照不 current（§6.2、05 T-C11）。
- `forcePolicyChange()/reopenEpoch()`：切换 policy/epoch，验证旧快照 stale、整域重建期间 `Pending`、旧 epoch 提交/发布被拒（CI-08/12/22）。
- `corruptDualView()/forceTreeInconsistency()`：注入 `A_set`/`A_tree` 不一致或树损坏（漏键、错 `armDir`、成环、双根、非法锚点、旧根锚残留、parent 跨群），验证不发布、按集合成员重建树或回退精确 BFS/整域重建、期间 `Pending`/`Unavailable`、绝不 `UNKNOWN`/错误 SEALED（CI-27）。
- `failGroupArchive()/withholdGroupArchive()/corruptGroupArchive()`：独立群存档写失败/缺失/损坏/缺 B 类型/缺或错 `armDir`/根锚非法/绑定不符，验证不影响 StarMap 加载与二值判定、不以旧群存档报 SEALED、能补齐/重建（含 `A_set`/`A_tree` 重建校验；CI-16/21/29）。
- `injectOOM()/corruptArchive()/corruptJournal()`：失败关闭/重建；不得从坏归档/残缺基线发布 SEALED（§8.8、CI-16）。

钩子只允许改变调度/注入失败/观测时序，不得改变正常路径语义；所有钩子必须有对应 CI 用例，并能在生产装配中完全关闭（不导出内部对象/后门）。

| 编号 | 场景 | 期望（ADR-007/ADR-008 对齐） |
|---|---|---|
| **CI-01** | 提交后立刻 `tryCurrent`；worker 尚未处理 | `Pending(STALE_REVISION)`；不返回 SEALED；发布后按快照得到 `Current(SEALED/OPEN)` |
| **CI-02** | worker 正在应用批 r | 读者看到 r−1 完整快照；`Pending`；看不到部分应用/批内中间态；verify 失败不发布 |
| **CI-03** | 发布 r 后立刻提交 r+1 并查询 | `Pending`；不得返回 r 的 `SEALED` 作为 current；`snapshotOnly(r, pos)` 仅 `HistoricalVerdict`，`fresh=false` |
| **CI-04** | `Overloaded` fence；fence 后继续普通提交 | `accepted=fence > applied`；后续 `submit` 返回 `Overloaded(RESYNC_IN_PROGRESS)`，不分配 revision、不应用；查询 `Pending`；整域完整基线 resync 发布 `r≥fence` 后恢复 `Current`；不跳缺口 |
| **CI-05** | 旧值失配/重复/漏报/提交异常/同步缺口 | `reportGap`/fence → `RESYNCING`；`Pending`；整域完整基线恢复；全过程无 `Current(SEALED)`；旧快照不被当 current |
| **CI-06** | 整域初始加载/恢复/重建，整域未完成（`STARTING`/`REBUILDING`） | 所有 current 查询 `Pending(BASELINE_NOT_READY)`；**域内没有未加载格**；Builder 内部分片/暂存不进入正式 StarMap；无逐格 UNKNOWN；raw `ALL_BARRIER` 默认不被当作基线发布 SEALED；**整域加载、校验并安装完成**后才 `Current` |
| **CI-07** | 无法取得整域完整基线（来源不可用/整域读取失败/校验反复失败/整域不可达） | 有界重试后 `FAILED` → `Unavailable`；绝不发布部分基线/SEALED；不把未读取到的格当 BARRIER/PASSABLE；**不把“chunk 未加载”当原因，也不因此把域内格视作未加载** |
| **CI-08** | 整域切换：policy/映射变化、新 epoch、世界/维度整域重载、计划重建、恢复 | 旧快照 stale/不再 current；重建期间 `Pending`；新整域完整基线发布后 `Current`；**无逐格 unknown→known 路径**；旧 `.sbm`/旧群存档不匹配即重建/补齐 |
| **CI-09** | 运行期游戏 chunk 加载/populate（StarMap 已常驻） | StarMap 不逐格改变、不标 known、不占 revision、不触发 PENDING/基线切换；仅作同步/对账提示；若加载/生成带来实际方块变化 → 由同步机制按普通 delta 提交，或无法覆盖时 `reportGap`/`invalidateBaseline` → 整域 resync；无逐 chunk 基线切换 |
| **CI-10** | 游戏 chunk 卸载（StarMap 已整域常驻） | **不卸载/不失效/不降级 StarMap；不产生 UNKNOWN/PENDING；不切换基线/epoch；不占 revision**；freshness 满足时仍 `Current`；游戏侧可继续卸载 chunk；只有同步缺口/失效/对账不一致才会触发 `reportGap`/`invalidateBaseline` → 整域 resync，且不是“卸载导致未加载” |
| **CI-11** | 读快照时恰有提交（`a1!=a2`）；一次业务读多结果 | `Pending`；同一业务判断固定一个 `PublishedState`；`StarMap`/`SealSnapshot` 不混 revision、不混 epoch/policy |
| **CI-12** | worker 异常/OOM/verify 失败/`CLOSED` | `Unavailable(ENGINE_FAILED/ENGINE_CLOSED)`；旧快照仅历史；恢复/整域重建后完整基线才可能 `Current` |
| **CI-13** | B/群判定二值与类型 | B 全 BARRIER → `SEALED`；存在 PASSABLE B → `OPEN`；`passableBoundaryCount>0 ⇔ OPEN`；`boundaryCount = barrierBoundaryCount + passableBoundaryCount`；**B 只由 `A_set` 整组推导（`B_G=(⋃ shift A_G)\A_G`），不逐块 B**；树/朝向/根锚不参与判定；无 leak/unresolved/unknown 计数；运行期 `BoundaryCell` 仅 `Known`/`Classified`（均带 BARRIER/PASSABLE）；群存档（若有）每个 B 格带类型，缺类型不得声称为完整群存档 |
| **CI-14** | 点查询与 Column（fresh/非 fresh） | 点查询只产生 §6.4（2）表的 `Current(SEALED/OPEN)` 或 `Unavailable(INCONSISTENT/OUT_OF_DOMAIN)` 或 `Pending`；无 UNKNOWN；Column 返回六向 `hitMask∈[0,63]`、无 `unknownMask`、中心不计；非 fresh 不返回 Column；Column 与群判定读同一 `PublishedState`；**查询/Column 只读 StarMap 与已发布群判定，不暴露/不依赖 `A_tree`/`armDir`**（树/朝向变化不改变点查询/Column 语义） |
| **CI-15** | 事务 fence/大编辑分片 | 中间 revision 不暴露 current SEALED；完成或整域完整基线恢复后 `Current`；失败 fail-closed；不把半成品当 current；**同一事务内的批量树切/新树/B∩A 合并/reroot 只在最终批发布；中间候选森林/未完成树不发布** |
| **CI-16** | StarMap 存档 `.sbm` v2 / warm-load | v2 round-trip 后二值分类/摘要/Column 一致、重算 A/B/群/判定一致；**`.sbm` 不含 B 类型/A/B/朝向 `armDir`/`A_tree`/群数据，无 `.sbt`/sidecar**；v1 三值归档拒绝作为当前基线并重建；warm-load 不直接 fresh；durable/policy/mapping/schema/校验不匹配 → 重建；群存档不参与 `.sbm` 格式且不拖慢其加载；**warm-load 后的 `A_set`/`A_tree` 由当前 A 重建/校验（或由独立群存档恢复），不从 `.sbm` 读取朝向** |
| **CI-17** | 多 domain / 开放边界跨 domain | 单 domain 单写者；独立队列/快照/epoch/基线；跨 domain 不合并群；开放边界下跨 domain 结构最多 `OPEN`/无群，不得到 SEALED；closed boundary 仅单 domain 测试；越界 → `Unavailable(OUT_OF_DOMAIN)` |
| **CI-18** | 基线加载/重建/同步缺口/失效的观测与告警 | 指标覆盖整域加载/重建、`baseline_invalidations`、同步缺口、`Pending` 时长；不把 `Pending` 计作 SEALED/OPEN；chunk 加载/卸载不计为 Pending 来源；告警不改变 sound 语义 |
| **CI-19** | 整域基线加载的只读并行 + 单写者合并 | 分片结果不发布；合并/校验/整域安装后发布的 `PublishedState` 与单线程 oracle 一致；无部分基线泄漏；失败整体不发布；**`A_set` 的只读候选/成员计算可并行，`A_tree` 的根/朝向/reroot/合并由单写者构建并校验；发布前 `A_set`/`A_tree` 一致** |
| **CI-20** | 批顺序无关与原子可见 | 同批不同排列/分片得到相同最终 A 集合（`A_set` 成员）/分区/B/群/判定，读者只看到批前或批后，批内中间态不产生瞬时 SEALED；**`A_tree` 的根/朝向可依处理历史而异，但必须合法且覆盖同一 A；分区/A_set/B/判定与顺序无关** |
| **CI-21** | **群存档独立性与 round-trip（ADR-007 / ADR-009）** | 群存档独立存放/读取（外置 DB/其他数据形式；非 `.sbm`、非其附件、非游戏存档内嵌表）：按群往返 **A 每项 `(坐标, armDir)`**、**根 A 与 B 锚点**、B 每项 `(坐标, 方块类型)`、绑定/校验元数据；**不要求持久化 `A_set` 位图**；加载由 A 坐标重建 `A_set`、由 `armDir`+根锚重建 `A_tree` 并校验（CI-29）；**缺任一 B 类型 = 群存档不完整**（补全/重建，不得声称满足 ADR-007）；A/朝向/B 与当前 StarMap 重算结果不一致或绑定不符 → 不以旧群存档报 SEALED，重建/补齐；群存档可按群恢复而不重写 StarMap 压缩格式；StarMap 可单独加载/重建而不依赖群存档；**`armDir`/`A_tree` 不在 `.sbm`** |
| **CI-22** | **默认 `SealPolicy`（Q-04）** | 默认 PASSABLE 仅 `air`/`cave_air`/`void_air` 等空气状态；水/岩浆/气泡柱/火/植物/火把/按钮/地毯/玻璃/染色玻璃/树叶/冰/半砖/楼梯/栅栏/墙/打开或关闭的门/活板门/栅栏门/传送门/未识别状态全部 BARRIER；未列出/未映射默认 BARRIER；策略可整体配置但改变 PASSABLE 列表 → policyHash 变化 → 整域重建/重分类；不得把水/岩浆/玻璃/门当默认 PASSABLE |
| **CI-23** | **树切触发（子节点被切/叶/根/全部 ΔA−）** | 对每个 `x∈ΔA−`（**全部从 A 消失的格**：含破壳导致影列失封的 A 格，不只放置/破坏格；被删格可以是 BARRIER 或失封后不再为 A 的格）：六邻 A 格 `y` 中 `target(y)=x` 的，切 `y→x`，`y` 子树为候选、`y` 成根、`x` 为 B 锚点（`armDir(y)` 无需改写）；**即使 A 邻接图仍连通也触发分裂尝试**；叶被删（无子节点）不触发；根被删 → 各子节点各自成为候选根/群（无老主根）；假分裂/小波动由 `B∩A` 合并修复（CI-25）；纯 `ΔA+` 不触发 |
| **CI-24** | **批量树切（大面积 ΔA−）** | 一个批/一次破壳/批量拆除的 `D_G` **一次批量树切**：一次扫描 `D_G`+六邻切断全部 `y→target(y)∈D_G`，不逐格 fixpoint/逐格“分裂→合并”；`T−D_G` 的候选分量 + 新树一次建 `A_set`、整组 B 与 B∩A 接触闭包到无接触；`D_G` 无子节点被切时只缩小原群；候选间非树边由 B∩A 合并接回；超阈值 → 回退精确重建/全量校验（语义不变）；最终分区与逐格 oracle/精确 BFS 一致 |
| **CI-25** | **B∩A 接触合并 + 逐边 reroot** | 取任意接触 `x∈A_X∩B_Y`、相邻 `y∈A_Y`（或对称取 `y∈A_Y∩B_X`）；路径 `v0=旧根→…→vm=y`：`armDir'(v_i)=−armDir(v_{i+1})`（i<m，**旧子节点朝向反向，非自身取反**），`armDir'(y)` 指向 `x`；**直段、单拐角、连续拐角、3D 路径**均正确；旧根旧 B 锚点丢弃；路径外/侧枝与 `X` 原有朝向不变；`x` 不改向；合并后 `X∪Y` 恰一根/锚；重复/多群接触做闭包到无接触；`A_set` 并集、B 整组重算；侧枝/非树边不逐块 B |
| **CI-26** | **新树先建后并（新 A，ΔA+）** | 新 A 先组成新树/候选新群（根、`armDir`、根锚合法：锚可指向相邻 B 或旧群 A；指向旧 A 时对该临时群它是 B ⇒ `B_new∩A_old≠∅`）；先建 `A_set`、整组 B；无任何 B∩A 接触 → 独立新群；有接触 → 按 CI-25 reroot 合并（单群/多群传递闭包）；**无“扩大到旧群”独立语义/分支**（等价于新树+合并）；若 ΔA+ 占用旧根锚（`target(root)∈A`）→ 合并后按根锚失效修复（重定根/重建树），不得带环/根 target∈A 发布；结果与路径 B/精确 BFS oracle 一致 |
| **CI-27** | **A_set/A_tree 双视图一致性、原子更新与回退** | 同批/同发布事务更新；`keys(A_tree)==bits(A_set)`；每群恰一根/锚；非根 `target` 为同群 A、根 `target` 为 B（临时群可为旧群 A）；无环/无跨群 parent/全可达根；`children` 由六邻格+`armDir` 现算；B 只由 `A_set` 整组推导；**注入不一致/损坏**（漏键、错 `armDir`、环、双根、非法锚点、旧根锚残留、parent 跨群）→ 不发布；以集合成员为准重建树，或回退精确 BFS/整域重建；`Pending`/`Unavailable`，绝不 `UNKNOWN`/错误 SEALED；若实现可选 ETT/implicit treap，另须通过子树区间/切/接/换根/不变量测试（非首版前提） |
| **CI-28** | **路由默认 A、B 替代与精确 BFS oracle** | 未测前 `MergeRouteProfile`：`SPLIT_GATE→A`、`ADDITION→A`（树优先 + B∩A 合并）、`ADDITION.bulk/rebuild` 等路径 B 仍可选/可强制；每个正式 `(site,scenario)` 两路径都可运行（`CONFORMANCE`）；A/B 两路径输出相同 `A_set`/规范分区/B/群判定/计数（`GroupId`、`A_tree` 的根/锚/`armDir` 可不同但必须合法）；随机差分 + **旧 R0 多源 BFS oracle** 对拍（假分裂、根被删、批量删除、混合批、新树、多群接触）；切换路由不改变语义；不声称已选最优、无实测数字 |
| **CI-29** | **群存档 A `(coord, armDir)` + 根锚 round-trip 与重建校验** | 独立群存档按群保存 A 每项 `(坐标, armDir)`、根 A+B 锚点、B 每项 `(坐标, 类型)`（必有）与绑定；**不要求持久化 `A_set` 位图**；加载由 A 坐标重建 `A_set`、由 `armDir`+根锚重建 `A_tree` 并校验（keys==bits、每群恰一根/锚、parent 合法/无环、根 target=锚点）；缺/错 `armDir`、非法朝向、多根、环、锚点不匹配、缺 B 类型 → 拒绝或按当前 StarMap 重建/补齐；不以旧群存档报 SEALED；`A_tree` 不来自 `.sbm`；`.sbm` 无 armDir/群数据 |

**已退役的旧语义/用例（不得作为新门禁；05/实现需删除或标 retired）**：

| 旧项 | 处理 | 替代 |
|---|---|---|
| 逐格 `UNKNOWN`、`unknownMask`、UNKNOWN 页/`ALL_UNKNOWN`、unknown 位图/flags、`minUnknown/maxUnknown`、unknown policy | **退役/删除**（ADR-006 §8） | 整域常驻完整二值基线 + readiness；CI-06..CI-10、CI-16 |
| `GOOD/LEAK/UNRESOLVED` 三态 B、`LEAK` 需 MISS、`passableBoundaryCount>0` 不等于 OPEN、`leakBoundaryCount`/`unresolvedBoundaryCount`/`unknownBoundaryCount` | **退役/删除** | B 二值；`passableBoundaryCount>0 ⇔ OPEN`；CI-13 |
| **S6 / T13**（“PASSABLE 边界可能只是被 UNKNOWN 挡住，不能判 OPEN”；旧 `LEAK` 规则反例） | **退役**（ADR-006 §4/§8、01 §5.7；仅在旧三值模型成立） | 01 §10 T2/T3/T5/T6 二值向量 + CI-13；不再作为现行规格/实现/测试门禁 |
| **W13 “chunk 流式加载 unknown→known”** 作为正式增量语义/性能场景 | **作为三值语义场景退役**；05 本轮已把 W13 重写为**整域完整基线加载/重载/epoch 切换** | 整域加载/切换：CI-06（整域未完成 PENDING）、CI-08（切换）、CI-16（warm-load） |
| `BoundaryCell.Unknown`、`SealGroupView.state()` 含 `UNKNOWN/PENDING`、`UNKNOWN` 群判定、`UNKNOWN/PENDING` 组合优先级、`requireFullCoverage` 严格模式 | **退役/删除** | `BoundaryCell` 仅 `Known/Classified`；群状态仅 `SEALED/OPEN`；`Pending`/`Unavailable` 仅查询结果；CI-13/CI-14 |
| `markUnknown`/`UnknownReason`、逐页 known/UNKNOWN 覆盖命令、chunk unload→UNKNOWN、chunk load→known | **退役/删除** | `invalidateBaseline` + 整域完整基线重建；**chunk 加载/卸载不是 StarMap 覆盖/失效/就绪信号**；CI-09/CI-10 |
| **chunk 加载→known / chunk 卸载→UNKNOWN 或整域失效/基线切换/epoch 切换** | **退役（ADR-008 / Q-06）** | 领域 StarMap 全量常驻；chunk 生命周期仅游戏侧/同步提示；CI-09/CI-10 |
| **“未加载区域/未加载块”作为计算前提**、按未加载区域的覆盖/受信任缓存二选一、`invalidateBaseline(UNACCOUNTED_REGION)` 指“未加载区域” | **退役（ADR-008）** | 域内无未加载块；PENDING 只来自整域初始化/恢复未完成、更新落后/fence/resync/故障；`invalidateBaseline` 用于同步缺口/失效/对账失败/校验失败；CI-06/07/10/18 |
| **`.sbm` 的 `.sbt`/B 类型 sidecar/“可选 B 类型表”/冷启动“无 type 即 `Classified` 即完整”/`Known` 依赖 sidecar** | **退役（ADR-007 / Q-09）** | `.sbm` v2 仅 StarMap（无 B 类型/A/B/朝向/`armDir`/`A_set`/`A_tree`）；独立群存档按群保存 A `(坐标, armDir)`+根锚、B `(坐标, 类型)`（必有）；运行期 `BlockStateView` 仅类型来源；CI-16/CI-21/CI-29 |
| 三值 `.sbm` v1、unknown 位图/flag、`unknownPolicy`、旧 unknown 迁移映射 | **退役**；v1 不再作为当前基线加载 | `.sbm` v2（02 §6）；只能从权威世界重建/重分类；CI-16 |
| “逐块 B 构造/逐块重算 B”与基于它的性能/测试门禁 | **退役**（ADR-006 §5；ADR-005 相应段落被修订） | 整组 B（`B_G=(⋃ shift A_G)\A_G`）与整组跨标签接触扫描；性能口径见 05（性能后置） |
| **“树仅可选/懒索引、树不决定分裂、树切候选必须被 split gate 否决、`ADDITION` 初始默认 B、Q-08 待用户详述/草案”** | **退役（ADR-009 / Q-08 已确认）** | 树为主结构（`A_set` + `A_tree`）；树子节点被切即分裂尝试，假分裂由 B∩A 合并修复；`SPLIT_GATE→A`、`ADDITION→A` 初始默认；路径 B 仍为替代/批量/重建/实测路由；CI-23..CI-28 |
| **旧 R0 多源 BFS 作为唯一/主分裂叙述、split gate 以逐块 B 验证树切候选** | **降级/退役**：R0 BFS 保留为兜底/校验/oracle；B 整组、不逐块 | 树切候选 + B∩A 合并闭包；R0 BFS 用于对拍/回退/重建；CI-28；仍不逐块 B |
| 旧三值参考实现/现有 21 个测试作为新语义验收 | **不认可**；仅证明旧版本自洽 | 迁移后以二值 oracle/本矩阵/05 本轮为准；迁移完成前明确标注 legacy |

---

## 7. 方块变更来源与 Minecraft 接入

### 7.0 这一节的硬结论

1. **权威来源 = 服务器存储/事务提交后的 delta + 权威整域完整基线 + 实际变动同步机制**：每个影响 domain 的已提交方块变化（含真实 before/after state id）由提交层发出；同时，权威存储/世界镜像必须能在整域初始加载/重建/resync 时提供覆盖整个 domain 的**完整二值基线**（**独立于游戏 chunk 是否加载**），或明确报告无法提供；运行期由同步/对账机制把游戏世界中的实际变动送进 StarMap。二者是 Starbeam 判定“世界此刻是什么”的唯一 hard 依据。**游戏 chunk 加载/卸载不改变 StarMap 常驻/就绪/分类，也不是基线/覆盖信号（ADR-008）。**
2. **事件是提示，不是事实**：Bukkit/Paper 的方块事件（含 `BlockPlaceEvent`/`BlockBreakEvent` 及各类专门事件）普遍是 **pre/intent/cancellable**，且**覆盖不完整**；只监听放置/破坏会漏掉大量改变方块的机制，可能让引擎保留旧 `SEALED`。事件只能作低延迟 hint、候选区域、诊断/审计；必须配事件后对账或提交层 hook。**二值策略“未列 PASSABLE 默认 BARRIER”不会让漏报变得安全**：漏掉墙体移除仍会让旧快照保留 SEALED。
3. **服务器尚未建成 → 本轮给未来服务器的存储层需求 + 适配层 SPI 草案**；不实现 Paper 适配器，不写生产代码。下面的类名/事件名均经 Paper API 1.21.8 Javadoc 核对（2026-12-18；详见 [research/integration-notes.md](research/integration-notes.md)）；实际触发矩阵/线程/版本差异**未实测**，必须进入下一轮测试矩阵。

### 7.1 为什么只监听 `BlockPlaceEvent` / `BlockBreakEvent` 会漏

**一个足以否定 soundness 的场景**：玩家造了一个密封舱（引擎快照 `SEALED`）。随后：
- 活塞把一面墙上的方块拉走；或
- TNT/苦力怕炸开 / `/setblock` 把墙替换成空气 / 插件用 `Block#setBlockData` 移除 / WorldEdit 把墙切掉 / 结构方块放置覆盖 / 末影人搬走一块 / 水把火把冲掉（当前默认火把是 BARRIER）/ 门被红石打开（当前默认打开的门仍是 BARRIER；若自定义策略将其列为 PASSABLE，则同样必须同步）……

如果这些变化没有进入权威 delta，engine 的 StarMap 仍认为墙在，快照仍可能 `SEALED`，玩家/气密门禁就会得到错误结论。**只要漏一个变化，“绝不应误报 SEALED”就失效**；这不是靠扩大事件监听列表能彻底解决的，因为：

1. **事件语义是“将要/意图”而非“已提交最终值”**（E1）：
   - `BlockPlaceEvent`：“If this event is cancelled, the block will not be placed”；`BlockMultiPlaceEvent` 说明返回的 block 是“only affected a single block”时**会存在**的位置（would exist）；`BlockBreakEvent` 同理“取消则不破坏”。
   - `BlockExplodeEvent`/`EntityExplodeEvent` 的 `blockList()`：“would have been removed **or were removed**”；可取消/可改列表；后续火、流体、其他插件、物理仍可改变世界。
   - `BlockPistonExtendEvent`/`BlockPistonRetractEvent` 的 `getBlocks()` 是“**will be moved**”的不可变列表；不完整描述最终世界。
   - `EntityChangeBlockEvent`：“Called when any Entity changes a block **and a more specific event is not available**”；`getBlockData()` 是“would be changed into”；可取消。
2. **官方明确承认逐格事件不完整**（E1）：
   - `BlockPhysicsEvent`（Bukkit/Spigot Javadoc）：“…may only called for the ‘root’ block of physics updates… Physics updates that cause other blocks to change their state **may not result in an event for each of those blocks**… you should check adjacent blocks yourself.” —— 它连邻接都可能漏，更不用说 01 §7 的长程射线影响。
   - `BlockDestroyEvent`（Paper，`com.destroystokyo.paper.event.block`）：“**does not fire anytime a block is set to air**, but only with more direct triggers…”；“Events such as **leaves decaying**, **pistons retracting** (where the block is moving), **does NOT fire** this event.”
3. **很多写路径没有逐格提交事件**（E1 + 归纳 + E3 旁证，需实测矩阵）：
   - `/setblock`、`/fill`、`/clone`、`/place`、`/structure` 等命令；`Block#setType`、`Block#setBlockData`、`World#spawnFallingBlock`、`World#generateTree`、`World#createExplosion` 等服务端/插件 API。`Block#setType/setBlockData` 的 Javadoc 只描述行为与 `applyPhysics` 风险，**没有承诺**触发方块事件；社区长期报告通常不触发（E3，旁证）。
   - WorldEdit/FAWE 的批量编辑：官方文档推荐用 `EditSessionEvent` hook；源码中 `rawSetBlock` 会**跳过**自定义 extent，`SideEffectExtent` 还会施加邻接副作用；历史/`ChangeSet` 是编辑器的意图变更，不等于最终世界状态（E2）。`EditSession#getChangeSet()` 的 `BlockChange(BlockVector3, BaseBlock previous, BaseBlock current)` 是 WorldEdit 自己的历史记录，不是服务器提交日志。
   - 结构方块/模板放置、自然结构生成、世界生成：没有可依赖的逐格放置事件；`ChunkPopulateEvent` 只表示新生成 chunk 完成 populate；结构/生成可能跨 chunk。
   - 门/活板门/栅栏门的 `open`、红石元件状态、含水、耕地湿度、音符盒等**方块属性变化**：Paper 1.21.8 的 block/world 事件清单没有统一逐格事件；红石驱动的门可以完全没有玩家交互（E1 包清单 + 归纳）。`BlockRedstoneEvent` 只报告 current 变化，不是 BlockData 最终状态；`BlockFadeEvent`/`BlockGrowEvent` 等只覆盖特定机制。
4. **只有“提交后”的权威事实才可判定**：`BlockPlaceEvent` 在提交前触发，其他插件可以在更高/更低优先级改写、取消、触发物理；`EventPriority.MONITOR` 也不能保证“之后没有变化”。若用 pre 事件预测 after，就必须假设最终状态等于预测——这正是各种漏报/错报的来源。
5. **“监听所有事件”仍不闭合**：即使把已知事件全加上，仍存在没有事件的路径（API/命令/属性/物理邻接/WorldEdit 副作用/未来新机制）；维护一个“完备事件清单”本身不可靠，且版本迁移会静默破坏覆盖。**权威来源必须是写路径的提交层，而不是事件列表。**

> 结论：**Paper/Bukkit 事件只能作为 hint/补充；事件-only 适配器只能定位为 best-effort（不可支撑 sound 的气密门禁）**。若目标服务器暂时只能插件级接入，必须：
> - 对每个事件维护候选区域，在事件/ tick 后**从权威世界状态重新读取并 diff**（不是信事件给出的 after）；
> - 对没有事件的机制做**周期性/触发式区域对账**（chunk snapshot/重读方块）；
> - 明确其对“当前 SEALED”的保证边界（存在未对账窗口）；关键门禁应等待对账/使用提交层 hook，或降级为不做自动门禁。**本设计不把事件-only 当作与提交层同等的权威模式。**
> - 二值模型下，**没有“未对账区域保持 UNKNOWN 仍可发布其余部分”的退路**：若事件-only 无法建立/维持完整基线，该 domain 只能保持 `Pending`/`Unavailable`（不发布 SEALED），或仅用于非门禁展示；见 §7.4。

### 7.2 权威 delta SPI（推荐来源）

**分层来源**：

| 层 | 来源 | 能力 | 定位 |
|---|---|---|---|
| **L1 权威提交日志 / world mirror + 整域基线 + 同步机制** | 服务器存储层、世界写路径 hook（自有服务端/存储 API）、事务提交日志、可重放 delta、权威世界/存储快照、实际变动同步 | 每个提交点的真实 before/after state id、world/dimension、事务/序列；覆盖整个 domain 的完整二值基线（**不依赖游戏 chunk 加载**）；把游戏世界实际变动同步进 StarMap；基线/同步完整性/失效信号；与权威快照同一 revision 对齐 | **唯一 hard 来源**；Starbeam 的首选接入 |
| **L2 事件提示** | Bukkit/Paper 事件、WorldEdit `EditSessionEvent`/`ChangeSet`、结构/生成提示 | 低延迟、低成本提示“哪里可能变了”；可能 pre/不完整/可取消 | 仅用于加速发现变化、缩小对账范围、审计/诊断；**不单独决定 after，也不建立完整基线** |
| **L3 对账/验证** | 权威区域/全量快照、`ChunkSnapshot`/存储读、周期抽样 diff、verify | 发现 L2 漏报/错报，提供验证/重建基线；修复 | 必须存在；L1 下用于验证/兜底；L2-only 下是唯一补救（但仍有窗口，且不能把缺失数据变成逐格 UNKNOWN） |

**未来服务器的存储层需求（建议写进服务端设计约束）**：

- **提交后 delta**：所有改变方块状态的路径（玩家、实体、爆炸、活塞、流体、火、命令、插件/API、WorldEdit/批量、结构/模板、生成、加载/保存修复等）最终都经过一个统一提交点；在提交点之后发出 delta，带**真实 beforeStateId / afterStateId**。若 server 内部有事务/批，按事务/ tick 分组发；不允许“先发事件后提交”的猜测值。
- **有序**：delta 有单调的提交序列/事务号（可与 engine revision 对齐）；同一 revision 内坐标集合/最终状态确定；重放同一序列得到同一世界状态。
- **完整性/可检测**：delta 不应静默丢失；发送失败/队列满/序列缺口要能被适配层发现并触发 resync；journal/提交日志持久化策略需明确（见 §7.7）。
- **整域完整二值基线（不依赖游戏 chunk 加载）**：能提供覆盖整个 domain 的权威二值分类快照及 `baseRevision`/持久化点；数据来自权威存储/世界镜像/提交日志/整域读取，**不要求游戏 chunk 处于加载状态**；否则须明确报告“当前无法提供完整基线”。**不存在“哪些页/哪些 chunk known/unknown”的控制流**；基线要么整域完整可用，要么不可用（`Pending`/不可用）。
- **基线与同步完整性信号**：世界/维度整域重载、存档替换、恢复/回滚、外部编辑、同步机制无法覆盖实际变动等，必须作为基线/同步事件或失效信号提供（或由适配层从权威快照对账得到）。不能让 engine 猜测完整性；**不得用 chunk 加载/卸载当逐格 known/unknown 或基线切换事件**（ADR-008）；同步缺口按 `reportGap`/`invalidateBaseline` 处理。
- **一致性快照**：能为整域初始加载/重建/resync 提供**与逻辑提交点一致**的完整世界/域快照（不需要主线程逐格）；带 `baseRevision`/持久化点标识；与后续 delta 的衔接清晰。分片读取只用于并行拼装，最终结果必须覆盖全域并整域常驻。
- **durable token/sequence**：世界存档已持久化点的标识（02 `.sbm` v2 头 `worldDurableToken`/`worldDurableSequence`）；供 warm-load 校验（§7.7）。
- **state 映射**：提交层可给 state id（内部注册表 id 即可，只要在同一 `StateSchemaId` 内稳定），或 canonical state 字符串（`BlockData#getAsString(false)` 类）由适配层映射；不要要求 Starbeam 理解 NMS 类型。
- **性能**：delta 通道不能在主线程做重活；允许异步/批量；背压契约要清晰（例如主线程只入有界通道，满则通知适配层停发/resync，绝不阻塞 tick）；完整基线读取/构建在后台/存储侧进行，不得由主线程逐格读取或触发同步加载；详见 §5、§7.4。

**SPI 草案（概念代码见 §9.3）**：

```
BlockDeltaSource (server/adapter side) ──attach──▶ DeltaSink { submit(ChangeBatch); reportGap(...) }
WorldSnapshotSource (adapter/storage side)  ◀──readBaseline(...)── engine（构建/resync；完整二值 domain）
```

- **模式 A（推荐，L1）**：服务器存储/写路径直接调用 `DeltaSink.submit`（或把 delta 放入适配层的有序通道，由 tick/事务封批后提交）；engine 通过 `WorldSnapshotSource.readBaseline` 在启动/resync 时读**整域完整二值 domain 基线**；整域数据由 world mirror/存储/日志/整域读取覆盖（不依赖游戏 chunk 加载）。事件监听器可以保留，但只用于诊断/低延迟触发验证，**不参与判定**。
- **模式 B（过渡，L2+L3）**：只有 Paper API。事件 → 候选区域 → tick 末/稍后从世界状态重新读取并 diff → 构造真实 delta（如果适配层有可靠的 `before` 影子）或触发完整基线 resync；周期抽样/全 chunk 对账。**必须标注“事件-only/best-effort”**；存在未对账窗口时，门禁不能声称 sound SEALED（可等待对账、或关闭门禁）。**关键限制**：模式 B 也必须先取得一份覆盖全域的整域完整基线（从权威存储/存档/整域读取；必要时在后台把整域数据读齐，用户已接受先加载整个 domain）；如果只能读取当前已加载的部分 chunk，就不能安装为 current，必须继续整域加载（`Pending`）或不可用，**不能只发布部分地图**。一旦整域常驻，游戏 chunk 的加载/卸载不改变 StarMap；实际变化由同步/对账补齐。**不得**把未同步/未对账区域当作 UNKNOWN 后发布其余部分的 SEALED。
  - 若用事件中的旧状态（如 `BlockPlaceEvent#getBlockReplacedState()`）作为 `before`，只能在“适配层自己的影子与事件链一致且无漏报”时成立；只要有一次漏报，旧值校验就会失配 → fence/resync。**不推荐**把它当长期权威。
- **模式 C（仅离线/测试）**：回放日志/合成脚本直接驱动 engine；适合本轮契约测试/崩溃恢复/并发测试；不含 Minecraft 事件。基线由完整合成世界或回放快照提供。

**为什么不在 core 里放 Paper 事件适配**：core 必须独立；事件类型/线程/版本属于适配层知识；把事件名写进 core 会让接口承诺不稳定（Paper 版本/事件覆盖变化）。core 只接受已提交 delta 与权威完整基线。

### 7.3 事件映射表（Paper API 1.21.8；E1，访问 2026-12-18；覆盖/线程以实测为准）

> 下表用于未来适配器的“提示层/对账候选”映射，**不是**权威 delta 来源。完整 URL/原文见 [research/integration-notes.md](research/integration-notes.md) §2–§3。“pre/意图”= 事件给出的是将要发生的动作/意图，不保证最终状态；“可取消”= 其他插件可阻止/改变结果。

| 机制 | 真实 API 名称（1.21.8 核实） | 语义/给出的信息 | 作为 delta 的缺口 | 04 角色 |
|---|---|---|---|---|
| 玩家放置 | `BlockPlaceEvent`、`BlockMultiPlaceEvent`（`getReplacedBlockStates()`） | pre/意图；“取消则不放置”；多格给出 would exist 的位置 | 最终状态可能被物理/其他插件/后续修改改变；多格/门/床状态复杂 | hint + tick 末/事后对账；不作权威 |
| 玩家破坏 | `BlockBreakEvent`（`BlockDropItemEvent` 仅掉落） | pre/意图；“取消则不破坏” | 只覆盖玩家；物理/自然/API 破坏不走它 | hint + 对账 |
| 方块爆炸 | `BlockExplodeEvent`、`EntityExplodeEvent`（`blockList()`；`getExplosionResult()`） | pre/意图；“would have been removed or were removed”；可取消；`EntityExplodeEvent` 在 `GameRule.MOB_GRIEFING` 关闭时不触发（`BlockExplodeEvent` 同条件以目标版本实测为准） | 火、流体、掉落、落方块、其他插件后续变化 | hint + 爆炸区域对账（候选包围盒） |
| 活塞 | `BlockPistonExtendEvent`、`BlockPistonRetractEvent`（`getBlocks()`、`getDirection()`、`isSticky()`） | pre/意图；“will be moved”的不可变列表；可取消 | 不完整（活塞头、破坏、粘性回收、后续）；`BlockDestroyEvent` 不覆盖回缩移动 | hint + 活塞区域（含方向/长度/邻接）对账 |
| 实体改方块 | `EntityChangeBlockEvent`（`getBlock()`/`getTo()`/`getBlockData()`；`EntityBreakDoorEvent` 子类） | “any Entity changes a block and a more specific event is not available”；would be changed into；可取消 | 覆盖不穷尽；具体实体/落沙/凋灵等需实测；非最终 | hint + 周围区域对账 |
| 方块物理/连锁 | `BlockPhysicsEvent`（Bukkit/Spigot Javadoc） | “physics check”；官方警告可能只给 root，邻接变化可无逐格事件 | **不是 delta**；连官方都让自行检查邻接；更不覆盖长程射线 | 仅作为高频对账触发器/诊断；不逐格信任 |
| `destroy` 意图 | `BlockDestroyEvent`（Paper，`com.destroystokyo...block`；`getNewState()`/`willDrop()`） | 部分直接 destroy（物理/活塞/实体/命令 Destroy 等）；可取消 | 明文不覆盖 set-to-air、落叶、活塞回缩；是意图 | hint；不能当权威 |
| 流体/桶/发射器 | `BlockFromToEvent`（液体/龙蛋）、`FluidLevelChangeEvent`、`PlayerBucketEmptyEvent`、`PlayerBucketFillEvent`、`BlockDispenseEvent`（及 `BlockDispenseArmorEvent` 等） | 多数 pre/可取消；`FluidLevelChangeEvent` 给 `getNewData/setNewData` | 只覆盖部分机制；水/岩浆 tick、桶、发射器、含水、流动链不完整 | hint + 区域对账；提交层优先 |
| 火 | `BlockIgniteEvent`、`BlockBurnEvent`、`BlockSpreadEvent`（火/蘑菇）、`BlockFadeEvent`（火熄灭等） | pre/可取消/部分 | 覆盖不完整；火/烟/邻接变化需对账 | hint + 区域对账 |
| 自然生长/形成/消退 | `BlockGrowEvent`、`BlockFormEvent`、`BlockSpreadEvent`、`BlockFadeEvent`、`EntityBlockFormEvent`（雪人/冰霜行者）、`BlockFertilizeEvent`（`getBlocks()`）、`LeavesDecayEvent`、`MoistureChangeEvent` 等 | 多数 pre/可取消；部分给 `getNewState()` | 覆盖不完整/机制特定；骨粉/树/雪/冰/铜等需实测 | hint + 对账；不能假称穷尽 |
| 红石/门/活板门/栅栏门/含水/耕地等状态 | 无统一逐格状态事件；`BlockRedstoneEvent` 只给 current；`PlayerInteractEvent` 只覆盖玩家交互 | 事件清单无通用“属性提交后”；红石可无玩家 | 属性变化（open/waterlogged/powered…）可能完全无对应事件；影响 `SealPolicy` 判定 | **必须提交层 delta 或周期/触发对账**；不能靠事件清单 |
| 命令/服务端 API/插件 | `/setblock`、`/fill`、`/clone`、`/place`、`/structure`；`Block#setType`、`Block#setBlockData`、`breakNaturally`、`World#spawnFallingBlock`、`World#generateTree`、`World#createExplosion` 等 | 没有逐格提交后事件保证（E1 文档缺口 + E3 旁证）；`BlockDestroyEvent` 仅部分 | 完全可能无事件；命令/插件可改任意范围 | 提交层 hook/插件网关；否则事后区域对账；不能默认无变化 |
| WorldEdit / FAWE | `EditSessionEvent`（`Stage.BEFORE_CHANGE/BEFORE_REORDER/BEFORE_HISTORY`）、extent 栈、`EditSession#getChangeSet()`、`com.sk89q.worldedit.history.change.BlockChange`（previous/current） | 官方推荐 hook；记录的是编辑器意图/历史；`rawSetBlock` 跳过自定义 extent；`SideEffectExtent` 可再改邻格；可能异步（FAWE） | 不等于最终世界；侧效应/raw/其他插件/物理未覆盖；版本/平台差异 | hint/候选批；大编辑用事务 fence/完整基线 resync；提交层优先 |
| 结构/模板/世界生成 | `ChunkLoadEvent`、`ChunkPopulateEvent`；`StructureGrowEvent`（有机结构生长）；Paper `AsyncStructureGenerateEvent`（较新版本存在，1.21.8 未逐页核实） | 生命周期/生成提示；`ChunkPopulateEvent`：“newly generated chunk has finished being populated” | 没有逐格模板放置事件保证；生成跨 chunk/异步/延迟 | 基线构建/对账；等 populate 后验证；不依赖逐格事件 |
| 区块加载/卸载 | `ChunkLoadEvent`（`isNewChunk`）、`ChunkUnloadEvent`（`isSaveChunk`）、`ChunkPopulateEvent`、`WorldInitEvent`/`WorldLoadEvent`/`WorldUnloadEvent`/`WorldSaveEvent`、`Chunk#getChunkSnapshot`、`World#getChunkAtAsync`/`getChunkAtAsyncUrgently`、`Chunk#addPluginChunkTicket`/`World#addPluginChunkTicket`、`World#isChunkLoaded` | 游戏侧生命周期提示；`ChunkSnapshot` 线程安全只读快照；异步加载不保证速度/回调稍后；`getChunkAtAsyncUrgently` 的 Future 在主线程执行（1.21.8 签名待核）；事件线程以 `Event#isAsynchronous()`/实测为准 | `ChunkLoadEvent` 不等于“已同步/已对账”；加载/生成若带来实际方块变化，其最终状态需由同步/对账确认；卸载/加载与 delta 的先后需排队；快照捕获成本待测（性能后置） | **仅游戏侧生命周期/同步提示，不是 StarMap 的就绪/覆盖/基线切换事件（ADR-008）**：StarMap 整域常驻；加载/populate 不标 known、不占 revision；卸载不置 UNKNOWN、不卸载/失效 StarMap、不触发 PENDING/基线切换；实际变化由同步机制按 delta 或缺口处理；见 §7.4 |

**事件覆盖的直觉验证（必须进测试矩阵）**：建一个密闭房间，分别用以下方式各开一个洞/补一个洞，观察仅事件监听是否能 100% 得到最终状态：镐子破坏、TNT、苦力怕、活塞推/拉、末影人搬方块、羊吃草、水/岩浆、火、`/setblock`、`/fill`、插件 `setBlockData`、WorldEdit `//set`、`//replace`、`//cut`、结构方块、红石打开门、发射器放水、沙落、世界生成/加载。预期：事件-only 必然出现漏报/错报；必须提交层或对账兜底。测试用例应包含“漏一个变化后引擎不得继续报旧 SEALED”，以及“发现漏报/无法维持完整基线后必须进入 PENDING/重建而不是保留旧 SEALED”。

### 7.4 领域 StarMap 全量常驻、整域就绪与游戏 chunk 解耦（取代旧“覆盖/区块生命周期”模型）

> 本节按 [ADR-008](adr/ADR-008-resident-domain.md) 与用户 Q-06 重写。**旧模型全部退役**：未加载/未对账页 = `UNKNOWN`；`ChunkUnloadEvent` → 页降级 `UNKNOWN`；`ChunkLoadEvent` → 对账后标 `KNOWN`；B 含未知 → `UNRESOLVED`；“受信任缓存模式”保留 known；“chunk 加载/卸载→完整基线/epoch 切换/失效”。二值修订后，**domain StarMap 全量常驻，域内没有未加载块/未加载格**；游戏 chunk 生命周期不再是 StarMap 的 readiness/覆盖/基线切换信号。

**（1）硬规则**

- 正式计算与发布只接受**覆盖整个 domain W、并已整域常驻内存**的完整二值基线：每个格都已按当前 `PolicyVersion` 分类为 `BARRIER` 或 `PASSABLE`；没有未知页、未知位图、unknown flag、unknown policy、`minUnknown/maxUnknown`。`StarMapSnapshot`/`PublishedState` 只能由整域完整基线 Builder 产生；未完成构建的 staging 页不是正式 StarMap。
- **全量常驻**：`RUNNING` 的 domain StarMap 在内存中包含 W 内全部格的二值分类；**域内不存在“某个 chunk/区域未加载”的 StarMap 状态**。`sealClassAt`/`columnAt` 对 W 内任意坐标都有确定的二值分类/六向 HIT/MISS；玩家视野是否覆盖、游戏 chunk 是否加载都不影响。
- **就绪是整域一次性属性**：`STARTING`/`REBUILDING`（整域初始加载/恢复/重建）与 `RESYNCING`（更新缺口/失效重建）没有 current 基线，查询 `Pending`；`FAILED`/`CLOSED` 为 `Unavailable`。`RUNNING` 蕴含整域 StarMap 已加载/校验并安装。
- **`PENDING` 来源收窄**：只来自整域初始加载/恢复/重建未完成、更新未消化/落后 `accepted`（含同步延迟/队列积压）、fence/resync、故障恢复。**不因游戏 chunk 未加载、chunk 卸载、玩家视野变化或原版存档读取而 PENDING**（ADR-008 §决策 6）。
- **raw 存储缺省 `ALL_BARRIER`（空 PASSABLE 集）只是表示，不是已确认基线**；不得用来绕过整域加载/校验 gate 发布 SEALED。
- 整域加载/恢复/重建不是逐格 `unknown→known`，也不是逐 chunk known；chunk 级读取即使作为实现细节（例如只能经游戏世界读取数据时），只属于**整域 Builder 的 staging**，不进入正式 `StarMap`/A/B/群/判定。
- **同步机制**：适配层/存储层把实际世界变动（post-commit delta）同步进 StarMap；启动/恢复/修复时从权威世界/存储构造整域完整基线。同步延迟/队列积压属于**更新滞后**（影响 freshness 时 `PENDING`），不是“存在未加载块”。

**（2）整域初始加载/恢复（staging 只在 Builder 内部）**

- 初始 attach、启动、恢复、resync、策略切换时，由适配层/存储层通过 `WorldSnapshotSource`（可内部并行/分片读取）组装**整域完整 domain 基线**。来源是权威世界存储/world mirror/完整提交日志/整域读取，**独立于游戏 chunk 是否加载**。若部署只能经游戏读取数据，适配层在后台把**整域**数据读齐（用户接受“先加载整个 domain 的 StarMap 再判断”）；Builder 可以按区域/页/批次内部读取、并行拼装，但这些都是 staging：不是 `PublishedState`、不可查询、不参与判定；其进度（页/区域计数）不是 `SealState`。
- **新生成 chunk / 加载时产生的实际变化**不是“自动变为 known”：它从一开始就在常驻 StarMap 中有二值分类（由整域权威基线预置，例如未生成区域为空气/按权威世界定义）；生成/加载产生的真实方块变化必须由同步机制作为 delta 进入，或在无法覆盖时触发对账/缺口。**不得把“chunk 已加载”当作分类依据。**
- 构建校验：整域已加载（无缺失格/未读取格）、每格二值、policy 全定义（未列入 PASSABLE 默认 BARRIER）、`StarMap` 摘要/Column 自洽；然后 engine 在 worker 内构建 A/B/群/树/判定并 verify（I1–I12、I-R*、I-R10）。任一失败 → 不发布，重试有界后 `FAILED`/`Unavailable`。
- 发布是**全有或全无**：整域基线对应一个提交点 `baseRevision`（或持久化点 + 后续 delta 对齐），发布 `PublishedState(r0)` 后 `RUNNING`。在此之前所有 current 查询 `Pending(BASELINE_NOT_READY)`；旧快照（若有）仅历史。**不允许“先发布已加载区域，其余当 UNKNOWN/以后补”**；也不允许用默认 BARRIER 填充未读取区域后发布。
- 若无法在合理时间内取得/校验整域完整基线（来源不可用/超时/校验失败），保持 `Pending` 或按策略失败为 `Unavailable`，**绝不发布部分基线/SEALED**；域内没有“未加载格”，只有“整域尚未就绪”。
- 若产品需要向玩家展示进度，可由适配层暴露“整域加载/校验中：x/y 页/区域”等**非语义**信息；它不是逐格可查询性，也不是门禁可消费的 verdict。

**（3）运行期游戏 chunk 加载/populate（StarMap 已整域常驻）**

- `RUNNING` 下，`ChunkLoadEvent`/`ChunkPopulateEvent`/`ChunkUnloadEvent` **本身不改变 StarMap 的正式状态**：不把任何格标 known、不改变分类/Column、不产生 per-cell 状态、不占 revision、不触发 `PENDING`、不卸载/失效 StarMap、不切换基线/epoch（ADR-008）。
- 它们对正式状态只有两种可能影响：
  1. **同步/对账提示**：若加载/生成带来**实际方块变化**（例如生成、加载时的修正、外部编辑被发现），适配层/同步机制按普通 `ChangeBatch` 提交真实 before/after；若发现与 StarMap 不一致且无法在 `baseRevision` 对齐 → `reportGap`/`invalidateBaseline` → fence/`RESYNCING` → 整域完整基线重建。
  2. **无实际变化**（只是把已存在的权威世界读进游戏，或同步源已覆盖这些变化）：不产生任何 revision/状态变化，当前快照继续有效。
- 游戏 chunk 加载/populate 不是“覆盖命令”，不进入入口数据队列，不触发“完整基线/epoch 原子切换”；**新 chunk 不会从“未加载”变“已加载”**——它一直在常驻 StarMap 中；只是其内容由同步/对账保证与游戏世界一致。后台对账/同步的资源与频率预算另定（性能后置）。
- 若 domain 当前不处于 `RUNNING`（整域初始加载/重建/失效恢复中），chunk 加载只是游戏侧/同步提示，不能使部分地图变为可查询；查询仍是 `Pending`/`Unavailable`；整域加载完成才 `RUNNING`。

**（4）游戏 chunk 卸载**

**规则（ADR-008）**：chunk 卸载是游戏侧内存管理，**不是 StarMap 事件**：不卸载/不失效/不降级 StarMap，不把任何格/页变 UNKNOWN，不触发 `PENDING`，不触发基线/epoch 切换，不调用 `invalidateBaseline`，不占 revision。

1. StarMap 全量常驻：游戏可以卸载 chunk 以省服务器内存/CPU；StarMap 中该域二值分类仍完整可用；查询在 freshness 满足时继续 `Current`。
2. 旧位图/旧快照不会因卸载变 stale；不是“能用已卸载 chunk 的旧快照凑合”，而是 StarMap 本来就是独立的常驻结构。
3. 若适配层的同步机制在 chunk 卸载期间无法观察某些实际变化（实现/部署局限，例如只能靠已加载 chunk 对账），那是**同步可靠性缺口（A2）**，不是“StarMap 有未加载块”：一旦发现或不能排除漏报，应 `reportGap`/`invalidateBaseline` → 整域 resync/重建；默认目标应是让同步不依赖游戏 chunk 保持加载。**不得把卸载本身当作失效/`PENDING` 的理由**（ADR-008 §后果/复审条件）。
4. `invalidateBaseline` 的作用域是**整个 domain 的基线就绪**：`regionHint` 只帮助日志/规划/优先重建；不能只把某区域降级后继续用其他区域发布。这样避免“局部 UNKNOWN”重新进入正式计算与查询。

**（5）重载、策略切换与新 epoch**

- **世界/维度整域重载/重启/替换**：旧 engine/旧 epoch 的快照永久不作为 current（旧世界可能已回滚/替换）；新 engine 以新 `EpochId` 从权威世界整域加载/构建完整基线，期间 `Pending`；完成后才可能 `Current(SEALED/OPEN)`。旧快照可保留只读用于诊断/历史，但 `tryCurrent` 不返回它。**单个 chunk 卸载/重载不触发此流程。**
- **策略/映射/state schema 切换**（例如 PASSABLE 白名单改动、`SealPolicy` 语义升级、state 映射/`StateSchemaId` 变更）：旧分类失效；必须按新 `PolicyVersion` **整域重建/重分类**（不逐格 unknown 转移，不沿用旧 `.sbm`/旧群存档/旧快照）。重建期间查询 `Pending(BASELINE_NOT_READY)`、旧快照 stale（若查询服务已绑定新 policy 而 engine 仍以旧 policy `RUNNING`，则为 `Unavailable(POLICY_MISMATCH)`，适配层应避免该窗口）；新整域完整基线发布后恢复 `Current`。**默认策略为 air-only（Q-04）；水/岩浆/玻璃/门等均为 BARRIER。**
- **卸载整个世界/关闭 domain**：engine 进入 `CLOSED` 或失效；查询 `Unavailable`/`Pending`（按生命周期）；重新加载即新 epoch + 整域完整基线重建。没有“页保持 UNKNOWN 等待加载”的中间正式状态。

**（6）旧“受信任缓存 / 默认未知”二选一取消**

- 旧设计允许产品在“默认把未加载页当 UNKNOWN”与“受信任缓存保留 known”之间选择。二值 + 领域常驻模型下**二者合并为一条硬规则**：只有整域加载/构建完成、校验通过的完整基线才能进入 `RUNNING`。**能否提供整域权威数据是部署的整域加载能力**（存储/日志/镜像/整域读取），不是查询时的三值开关，也不是按 chunk 的覆盖状态。
- 若部署不能提供整域基线：不是“查询时返回 UNKNOWN 并继续发布其他群”，而是该 domain **没有 current 基线** → `Pending`/`Unavailable`，不发布 current SEALED。产品可选择：接入 L1 存储基线/日志；或只对已整域就绪的时段/世界提供判定；或降级为不做门禁的展示模式（并显式声明）。**不得**把未加载/未同步当作第三类格，也不得用 `ALL_BARRIER` 默认把缺口填成墙后报 SEALED。
- `BlockStateView` 的旧“已知页/known”含义一并取消：它只是**运行期类型视图**（`blockStateAt` 缺条目 → 运行期 B 项暂为 `Classified`），与“覆盖/就绪/是否可判定”无关；旧 `isKnown` 标志不再作为分类/覆盖依据（02 §9.2 目标接口只保留 `OptionalInt blockStateAt`）；`StarMap` 不暴露覆盖集合，也没有 `UNKNOWN` 页。持久化 B 类型归独立群存档（ADR-007）。

**（7）整域加载来源与自动加载**

- 默认：从权威存储/world mirror/完整提交日志读取整域二值基线；**不要求游戏 chunk 已加载**。若只能靠加载游戏世界才能取得整域数据：允许适配层（不是 worker 直接调 Bukkit API）在后台做**整域**加载/读取，`gen=false` 避免为了判定生成新地形（是否允许生成由产品决定）；加载/读齐全域并校验后一次安装；期间查询 `Pending`。这是**初始/恢复流程**，不是运行期每 chunk 判定的前置。
- 运行期判定不触发 chunk 加载：StarMap 已整域常驻，判定所需数据都在内存；同步机制负责与实际世界保持一致。**不为“补全某个未加载区块”触发同步加载**——不存在这种格/区块。
- **事件-only 模式**：必须能建立/维持整域 StarMap（从权威存储/整域读取）并同步/对账实际变化；无法覆盖则没有 current 基线，只能保持 `Pending`/`Unavailable` 或仅用于非门禁展示。**不能把未加载页/未同步变动当 UNKNOWN 后对已加载区域报 SEALED**。这是旧“默认未知 + 局部可判定”在二值完备 + 领域常驻模型下的直接后果。

**（8）与旧覆盖概念/测试的对应**

- 删除：`Coverage`（KNOWN/UNKNOWN 页集合）、`RegionSnapshot.coverage`、`markUnknown`/`UnknownReason`、`UnknownReason.UNLOADED/EVICTED/...`、`ChunkUnloadEvent → 页 UNKNOWN`、`ChunkLoadEvent → known`、`B 的 UNRESOLVED/UNKNOWN`、受信任缓存开关、`requireFullCoverage`、“chunk 卸载→基线/epoch 切换”的流程。替换为：整域完整基线 Builder、`invalidateBaseline`、`RESYNCING`/`REBUILDING`、`Pending`/`Unavailable`（§9）、同步/对账机制。
- 测试：旧 W13“chunk 流式 unknown→known”作为三值场景退役；W13 改为“整域加载/重载/epoch/策略切换”（§6.9 CI-06、CI-08、CI-16；05 本轮 W13 已改）。旧“卸载→UNKNOWN、加载→known、涉及未知的群 UNKNOWN、卸载→基线切换”用例全部退役；新的断言是“**chunk 加载/卸载不改变 StarMap 常驻/就绪/分类/判定，不产生 PENDING/UNKNOWN/基线切换**；同步缺口/失效 → `reportGap`/`invalidateBaseline`；整域未完成 → `Pending`；整域就绪才 `Current`”。

### 7.5 世界窗口、维度、高度、越界与边界语义

**映射（00 D-19，07 Q-05）**：适配层配置 `DomainKey(worldKey, origin)`；`local = world − origin`；`worldPos` 只在 `[0,1024)³` 内有效。`worldOrigin` 例：overworld `(0,−64,0)` → `local y = world y + 64`，`[−64,320)` 完整落在 local `[0,384)`。`.sbm` v2 头记录 `worldOrigin`、`worldKey`、`sectorX/Y/Z`（02 §6）；**不要**把世界 `y=−64` 直接映到另一个逻辑 sector 的 local 960（会跨 y=0 撕裂建筑）。多个 1024³ 窗口由上层按 `origin` 步长 1024 平铺；每个窗口是独立 `DomainKey`/engine。

- **世界高度**：`World#getMinHeight()`/`getMaxHeight()`（`WorldInfo`，E1）决定真实可存在方块的 `[minY,maxY)`；适配层据此选 `origin.y` 并确保 `maxY−minY ≤ 1024`（若某自定义世界高度 >1024，需拆 domain 或改变逻辑尺寸，本轮不支持单 domain >1024）。
- **domain 内但真实世界高度之外的格**：没有方块 → 不构成屏障 → 在二值模型中按开放/无屏障处理，即 `κ=PASSABLE`（不是第三类，不是 `OUT_OF_WORLD` 特殊格）。它们不会星封（向上/下射线穿出世界/域边界无屏障 → MISS）→ 不在 A，不会使任何群 SEALED；点查询按 §6.4 返回 `Current(OPEN, NOT_STAR_CLOSED)`。产品/适配层可在 UI 层另以 `OUT_OF_WORLD` 表示“不适用”，但不得作为第三种格进入 StarMap/判定。结构若六向都在真实世界内被屏障挡住，仍可 SEALED；若射线穿过世界外/域边界才结束 → MISS → 不会 SEALED。
- **世界边界 vs 域边界**：世界边界（world border）是玩法限制，不自动等于屏障；本设计的域边界默认**开放真空**。若世界本身在 Y 顶/底之外没有方块，按“无屏障”处理（与开放一致）；若产品要“边界=墙”，必须显式配置并重验所有边界结论（类似 closed boundary，见下）。
- **开放边界与贴边建筑**：
  - 边界上的**空气格**不可能星封（向外的射线立即 MISS）→ 不在 A；若它与 A 相邻，它是 B 且为 PASSABLE → **群 OPEN**（`passableBoundaryCount>0`；不再需要/不存在 LEAK 判定）。因此开放式贴边空腔不会 SEALED（01 T10、Q-05：贴边结构不能仅凭当前 sector 判气密）。
  - **墙在边界上**（例如外壳占满 `x=0`，内部空气从 `x=1` 开始）：内部空气的 −X 射线在 `x=0` 命中屏障 → 可以星封；若整圈闭合，可以 SEALED。这是合法的“外壳贴边”而非“空气贴边”；文档/UI 应区分。
  - 若结构**延伸出 domain**：domain 内部分不能代表整体；射线在域边界结束 → 缺失外部屏障 → 不会 SEALED（保守）；适配层应返回 `OUT_OF_DOMAIN`/`Unavailable` 提示“超出可判定范围”，不要把“越界”显示成“漏气”或“密封”。首版不支持跨 domain 建筑；需要时调整 `origin`/扩大逻辑 domain（单 owner）或不做判定。
  - `closed boundary`（把域边界当墙）仅用于**单 domain 的封闭测试/特殊玩法**，默认关闭；它可能把边界空气/外部空气误判为封闭；多 domain 下禁止使用（§6.7.2）。
- **跨维度**：每个世界/维度独立 `worldKey` + domain + engine + epoch + 快照/完整基线；不共享群/判定/Column；传送门等仅是方块，按 policy 分类；不会因为“传送门连通”而合并两维度的空气。查询须带 domain/world。**世界/维度整域卸载、关闭或替换** → 该 domain engine 关闭/基线失效；重新加载 → 新 epoch + 整域完整基线构建（期间 `Pending`/不可用；不能沿用旧 world 实例状态；`WorldUnloadEvent` 可取消，应按实际生命周期处理）。**单个游戏 chunk 的卸载不关闭/不失效 StarMap，不触发 PENDING/基线切换（ADR-008；§7.4）。**
- **世界实例身份**：`worldKey` 至少包含世界 NamespacedKey + 稳定实例 ID（如 `World#getUID()`；E1）；仅用名字/index 不够（世界被替换/重建可能同名）；`.sbm` v2 绑定 `worldKey`，不匹配不能 warm-load。

### 7.6 方块状态 ID、`SealPolicy`（默认 air-only）、运行期类型与群存档 B 类型

**分层（用户答复对齐）**：

1. **state id（适配层）**：适配层把当前服务器方块状态映射为一个不透明非负 int。实现建议：在同一 `StateSchemaId` 内使用服务器内部 state 注册表 id（如 NMS `Block.BLOCK_STATE_REGISTRY` 的 id，E2：是 wire/调色板 id，**不是磁盘持久身份**）；或对 `BlockData#getAsString(false)`（canonical 状态串，含 `open`/`waterlogged` 等属性；E1）做 interning 得到密集 id。**核心不解释 state id 的位**。
2. **`SealPolicy.classify(int stateId)`**：适配层提供的策略把 state id → `{PASSABLE, BARRIER}`，是**二值、全覆盖、确定性**的判定：用户/服务器给出 **PASSABLE 列表**；任何未列入的状态/方块类型**默认 BARRIER**。策略不返回“无法判断”，没有 UNKNOWN 分支、没有 `UnknownPolicy`。面向用户可配置为按方块类型/属性/标签/完整方块/自定义 tag 分类；**必须区分属性状态**（`oak_door[open=false]` vs `[open=true]`；`waterlogged`；slab 的 type 等）；仅用 `Material` 会丢失属性 → 错误。`BlockData#getAsString(false)` 给出完整状态；`getAsString(true)` 省略未指定状态，不适合做身份。
   - **当前默认（用户 Q-04，已确认）= 空气 only PASSABLE**：PASSABLE 列表仅含 Minecraft 空气状态（`air`、`cave_air`、`void_air` 等，以实际 state 表为准）。
   - **其余全部默认 BARRIER**：水、岩浆、气泡柱、火、植物、火把、按钮、地毯、玻璃/染色玻璃、树叶、冰、半砖、楼梯、栅栏/墙、**关闭或打开的门/活板门/栅栏门**、传送门、未识别方块等，都不在默认 PASSABLE 列表，因此是 BARRIER。**不再有“水/岩浆默认可通行”或“玻璃/门可配置为默认 PASSABLE”的示例**；策略可整体替换/配置，但改变 PASSABLE 列表属于策略变更（`policyHash` 变）并需整域重建/重分类。
   - 默认 BARRIER 可能把未识别的模组空气当墙（ADR-006 §后果）；可用 `unmapped_state_total` 诊断计数提醒维护者补列表，但**默认分类仍必须是二值 BARRIER**，不能临时当 UNKNOWN。
3. **`PolicyVersion` / `PolicyFingerprint`**：包含策略身份 + `policyHash` + `blockStateMappingHash`（02）；与快照/`.sbm` v2 头/**群存档**/运行期类型解释绑定。**改变策略/映射必须：**停止/拒绝旧快照为 fresh；按新策略**整域重建/重分类**；重新计算 A/B/群/判定；发布新 policyVersion 快照；旧 `.sbm`/旧群存档不匹配即拒绝/重建（可重映射后重分类，但必须验证）；群存档里的 B 类型按 mapping 版本解释，mapping 不匹配不得复用旧类型。不能只换 policy 对象而沿用旧群；也没有“只把未映射状态标 UNKNOWN”的路径。`StarMapSnapshot.sealPolicy()` 与快照 policy 一致。
4. **`SealPolicy` 分类变化与状态切换**：若某 state id 从 BARRIER 改判 PASSABLE（或反之），A/B/群/判定会大范围变化；这是语义变更，不是单点 delta → **整域重建/重分类**（MVP：全量 rebuild；以后可按被改判的 state 集合求受影响区域优化内部计算，但发布仍须整域完整基线/完整 A/B/群更新）。策略升级期间查询 `Pending`（重建中）或 `Unavailable`（旧 policy 不匹配），绝不沿用旧 SEALED。没有“state 未映射 → UNKNOWN → B UNRESOLVED → 群 UNKNOWN”的链路：未映射默认 BARRIER，相关结论按二值世界计算；若这是错的策略，由策略维护/升级修正。
5. **运行期类型视图 `BlockStateView`（不是 StarMap sidecar）与群存档 B 类型（ADR-007）**：
   - 适配层/世界镜像为每个 revision 提供 revision-pinned 的**运行期** `BlockStateView`（`OptionalInt blockStateAt(WorldPos)`；缺条目 = 运行期 type/state id 不可得），与同 revision 的 `StarMap`/批一致；可 COW/快照/按需解析，但**不能混用不同 revision**。它不是持久化格式、不是 `.sbm` 的附件。
   - worker 只在应用批/刷新 B 时读取：对批内变化的格用 `afterStateId`；对未变化但为/成为 B 的格用 `BlockStateView` 查 state id；分类始终由 `StarMap.sealClassAt`（二值 policy 结果）提供。缺条目只表示该格运行期 type 不可得，**不是格子分类未知**，也不提供逐格 known/UNKNOWN 覆盖。
   - 运行期视图缺页/缺格 → `BoundaryCell.Classified(pos, sealClass)`（分类已知、type 运行期不可得；**仅为运行期临时态**）；不影响 verdict。**没有 `BoundaryCell.Unknown`/UNKNOWN 分类分支**。B 的判定只需要二值分类；type 是证据/类型数据；**不得因为缺 type 就把 BARRIER/PASSABLE 降级为 UNKNOWN，也不得伪造 stateId**。
   - 发布后：B 条目内嵌运行期 `blockStateId`（`Known`）或 `Classified`；`SealSnapshot` 读路径不再访问该视图；旧 revision 视图可以释放。`BlockStateView` 不是查询 API，也不能被游戏逻辑用来绕过 `StarMap` 分类。
   - **A 记录与朝向（Q-08/ADR-009；必有）**：群存档的 A 不只存坐标：按群保存 **A 每项 `(坐标, armDir)`**（`armDir∈D6` 活塞臂朝向）、**根 A 与 B 锚点**；B 每项 `(坐标, 方块类型)`。`A_set` 位图不要求持久化（由 A 坐标重建）；`A_tree` 由 `armDir`+根锚重建并校验（父/子/唯一根/无环/与 `A_set` 一致）。`A_set`/`A_tree` 是群维护/集成结构（SealEngine/worker；03/04），**不是 StarMap/`.sbm` 内容**；`.sbm` 不存 `armDir`/根锚/树。
   - **持久化 B 类型（必有）**：按 ADR-007，**独立群存档**（外置数据库或其他数据形式；不是 `.sbm` sidecar）按群保存 **A 每项 `(坐标, armDir)`**、根 A+B 锚点、**B 每项 `(坐标, 方块类型)`**（及解释所需的 mapping/策略版本与绑定/校验元数据）。写群存档时若某 B 格运行期 type 不可得，该群存档**不完整**：必须从世界镜像补齐或重建/重写，不能把 `Classified` 当作满足 ADR-007 的持久数据；若暂时无法补齐，只能保持运行期临时态，并明确该群存档未完成。群存档不拖慢 StarMap 加载/压缩。
   - **冷启动/恢复**：`.sbm` v2 必选二值占用/分类 → 可恢复完整二值占用，重算 A/B/几何与判定、构建 `A_set`；**A 朝向/根锚与 B 类型从独立群存档按群读取并校验**：由 A 坐标重建 `A_set`，由 `(坐标, armDir)`+根锚重建 `A_tree` 并校验（绑定/完整性/与当前 StarMap 重算的 A/B 一致）；无有效群存档时 `A_tree` 由群维护层以当前 A/B 重新生成一棵合法树（根/锚/朝向重建，不沿用旧记录）并校验；B 类型从群存档读取，或在运行期由 `BlockStateView` 补齐后写入群存档。无群存档/群存档缺类型：运行期可先以 `Classified` 展示/诊断，但该群存档不完整 → 必须补齐/重建后才能声称满足 ADR-007；**判定/几何仍可计算（树不依赖 type）**。旧 `.sbt`/旧三值 sidecar 不兼容、不再定义。
   - 读取成本/内存：运行期视图只按需提供 B/变更状态（不要求全量常驻）；实现可为 world mirror 快照/缓存/按需解析；成本待后续测量。群存档按群读写；体积/性能不是当前验收门槛。
6. **state id 的持久/升级**：不要把原始 NMS 数字 id 当跨 MC 版本/跨存档的稳定身份（E2：注册表 id 只是运行时 wire/palette；磁盘是 name+properties）。`.sbm` v2 用 `blockStateMappingHash`/`stateSchemaId` 做绑定校验（**只是版本标签；`.sbm` 不存类型**）；**群存档保存每个 B 类型及其 mapping 版本**（stateId 或 canonical state 字符串，按群存档 schema）；升级时用 canonical state 字符串（`BlockData#getAsString(false)`）重建映射/重分类；无法映射的状态按新二值策略默认 BARRIER/重建；policy/mapping hash 不匹配 → 拒绝 warm-load/重建；群存档 mapping 不匹配 → 其 B 类型不可直接使用，须重建/补齐。

### 7.7 服务端重启、崩溃恢复与存档

**权威关系（必须写进运维/存储设计）**：

> **世界存档/存储事务日志 = 权威；Starbeam 的 `.sbm` v2（StarMap 存档）、独立群存档（A `(坐标, armDir)`+根锚、B `(坐标, 类型)`）、SealEngine 状态、journal 都是派生数据。** 世界可能：回滚到旧备份、丢弃未保存的变更、从崩溃恢复到最后一个世界保存点、被管理员替换/恢复。**引擎自己的 WAL 不能覆盖/推翻世界存档**：若引擎 journal 记了“被移除的墙”，但世界存档回到有墙的版本，重放 journal 会产生错误。恢复必须从**权威世界的已持久化状态**开始，再叠加权威提交层在持久化点之后的 delta（若有），而不是从引擎自己的日志“倒推世界”。

**两种恢复路线**：

| 路线 | 做法 | 优点 | 代价/风险 | 建议 |
|---|---|---|---|---|
| **F 全量重建（MVP 默认，最可靠）** | 启动时从权威世界保存点/存储快照读取整个 domain（或按 domain 范围）；从零构建完整二值 StarMap/SealEngine/快照；后续 delta 接入 | 不依赖 `.sbm` 的格式/一致性；世界回滚/升级/损坏都自然正确；实现简单 | 冷启动/重建时间 O(世界/域大小)；1024³ 扫描成本待测；期间 PENDING | **首版默认**；若全量读取时间不可接受，再引入 checkpoint 加速 |
| **C checkpoint + journal（优化）** | `.sbm` **v2 二值归档**（仅二值占用/Column/摘要）**+ 独立群存档（按群 A `(坐标, armDir)`+根锚、B `(坐标, 类型)`）** + 可选 journal（自 checkpoint 起的已提交 delta）恢复；与权威 world durable token/sequence 对齐；校验后重放/对账；必要时重建 | 启动快（加载整域二值基线 + 少量重放）；warm-load 后重算 A/B/群/判定并重建/校验 `A_set`/`A_tree`；群存档可恢复 A `(坐标, armDir)`+根锚、B `(坐标, 类型)`（校验后）；**群存档不是 `.sbm` 的附件或 sidecar** | 需要格式版本/校验/持久点对齐/回滚检测；journal 不完整/损坏/世界回滚 → 必须回到重建；群存档不一致/缺类型/错 `armDir`/根锚 → 重建/补齐；实现复杂；v1 三值归档不能直接用 | 在功能完成、后续基准证明全量重建成本不可接受、且世界存储能提供 durable token/sequence 后引入；**永远保留 F 作为兜底** |

**warm-load 的必要条件（全部满足；v2 二值归档）**：

1. `.sbm` 的 `formatVersion == 2`（当前二值 v2；**v1 三值归档不是可 warm-load 的当前基线**）、`engineVersion` 兼容；`policyHash`/`blockStateMappingHash`/`StateSchemaId` 与当前一致（否则重建/重分类）。
2. `worldKey`、`worldOrigin`、domain 尺寸一致；`worldDurableToken`/`worldDurableSequence` 非 0 且与**权威世界存储当前的已持久化点**匹配（02 §6 头字段；`writerSessionId` 用于识别会话/防旧文件误用）；epoch/会话关系符合当前 engine 生命周期。
3. 文件完整：magic/header/checksum/页校验/索引/目录/摘要通过；没有截断/损坏；**归档是完整二值基线**（无 unknown 位图/flags/页状态/unknown policy；覆盖整个 domain，所有页为 `ALL_BARRIER`/`ALL_PASSABLE`/`MIXED` 二值态）；revision 与 journal 连续（若使用 journal）。
4. **独立群存档（若用于恢复群/B 类型/朝向；ADR-007/ADR-009）**：必须按群包含 **A 每项 `(坐标, armDir)`、根 A 与 B 锚点、B 每项 `(坐标, 方块类型)`**，并绑定 domain/world/epoch/revision/policyHash/mapping；与权威世界/当前 StarMap 校验。**不要求持久化 `A_set` 位图**：加载由 A 坐标重建 `A_set`、由 `armDir`+根锚重建 `A_tree` 并校验（keys==bits、每群恰一根/锚、parent 合法/无环、根 target=锚点）；`A_set`/`A_tree` 不一致或 `armDir`/根锚非法 → 不以旧群存档直接报 SEALED，按当前 StarMap 重建群/树或拒绝该记录。**缺任一 B 类型 = 群存档不完整**，不能把旧群存档当完整数据；A/B/朝向与 StarMap 重算不一致或绑定不符 → 不以旧群存档报 SEALED；重建群/从运行期视图补齐 B 类型后重写群存档。群存档缺失/不匹配**不影响 `.sbm` 二值基线加载与判定重算**（B 类型可运行期暂为 `Classified`，但群存档须补全/重建）；`Classified` 不写入持久群存档后声称完成。
5. 载入后**重算 A/B/群并重建/校验 `A_set`/`A_tree`/判定**（`.sbm` 只提供二值占用/摘要，不含 A/B/朝向/根锚/B 类型/群/树/判定）：按 01/03 从整域二值基线重算 A/B/群；`A_set` 由当前 A 成员得到；若独立群存档的 `(坐标, armDir)`+根锚+绑定校验通过且与当前 A/B 一致，则据此重建 `A_tree`，否则以当前 A/B 重建一棵合法树（或回退精确 BFS/整域重建）；verify I1–I12、I-R*、I-R10、I-R11（`keys(A_tree)==bits(A_set)`、单根/无环/锚点）；B 类型从校验通过的独立群存档恢复，或在运行期由 `BlockStateView` 补齐（持久化群存档须每个 B 格有类型）；拒绝/不使用归档内任何旧三值/LEAK 缓存。**载入成功不等于 fresh**：只有整域完整基线校验通过、`RUNNING`、`accepted == applied`、epoch/policy 匹配后，查询才可能 `Current`。
6. 若使用 journal：从 checkpoint revision 到世界持久化点/最新已提交点的 delta 完整、连续、校验通过；重放后与权威世界对账（至少抽样/摘要/必要时全量）。

**任一 `.sbm`/整域基线条件不满足 → 放弃 warm-load，走 F 全量重建**；无法重建/无法取得整域完整基线 → `FAILED`，查询 `Unavailable`。**群存档条件不满足**：不放弃 `.sbm` 二值基线（若其本身满足）；重算 A/B/群、`A_set`/`A_tree` 与判定后，B 类型从运行期视图补齐并重写群存档；`A_tree` 按当前 A/B 重建合法树并校验（有效群存档则据 `(coord,armDir)`+根锚重建并校验）；**不得用旧群存档直接报当前 SEALED**。**绝不从 `.sbm` 直接“恢复”为 fresh SEALED。** 发布首个 fresh 快照前必须 `RUNNING` + `accepted == applied` + epoch/policy 匹配 + 整域完整基线校验通过（§3.4）。v1 三值归档的处理见 §8.6：只能从权威世界重建/重分类后写 v2，不把旧 UNKNOWN 映射成 PASSABLE/BARRIER。

**崩溃/重启场景矩阵**：

| 场景 | 世界状态 | 引擎可能状态 | 恢复 |
|---|---|---|---|
| 正常关闭 | 世界保存到 durable 点；引擎先 flush + checkpoint 对齐 | 一致 | warm-load（满足 v2 条件）或重建 |
| 进程崩溃，世界有未保存变更丢失 | 世界回到上次保存点（可能比引擎 journal 旧） | 引擎 journal 可能含未持久化变化 | **不能只重放 journal**；从世界持久点完整基线重建/对账；丢弃 journal 中超出世界持久点的部分（或按 durable token 判断） |
| 崩溃，世界保存成功但引擎没写完 journal | 世界比引擎 checkpoint/journal 新 | 引擎落后 | 从世界完整基线重建；或 checkpoint + 从世界补齐差异；不能认为旧 `.sbm` 即当前 → `Pending`/重建 |
| `.sbm` 损坏/截断/版本不匹配（含旧 v1 三值归档） | 世界正常 | checkpoint 不可用/不可作当前基线 | 丢弃/隔离该归档，整域全量重建；保留旧文件用于诊断（不要静默覆盖）；v1 归档不可加载为当前基线，只能重建/重分类后写 v2；群存档不修正 `.sbm` 损坏 |
| 群存档缺失/损坏/缺 B 类型/`armDir` 或根锚缺失/非法/绑定或 A-朝向-B 与当前 StarMap 不一致 | 世界正常 | `.sbm`/StarMap 可正常加载；群存档不完整或过期 | StarMap 仍从整域完整基线重算 A/B/群/判定；**不以旧群存档报 SEALED**；由 A 坐标重建 `A_set`、由有效 `(coord,armDir)`+根锚重建 `A_tree`；无效/缺失时按当前 A/B 重建合法树；B 类型从运行期视图补齐后重写群存档；缺类型且无视图 → 保持“群存档不完整”，不得声称 ADR-007 完成；不影响二值判定 |
| 世界回档/备份恢复/替换 | 世界变成更旧/不同内容 | 旧 epoch 快照失效 | 新 `EpochId`；拒绝旧快照/迟到消息；从权威世界完整基线重建；旧 `.sbm` 不匹配即不用 |
| 策略/状态映射升级 | 世界不变 | 旧分类/群/判定失效 | policyVersion 变；拒绝旧快照/旧 `.sbm`/旧群存档；整域重建/重分类（`A_set`/`A_tree` 按新 A 重建）；B 类型按新 mapping 重新解释/写入群存档；期间 `Pending` |
| 运行时 worker 异常/OOM | 世界正常 | 内存状态可能部分/不可信 | 丢弃未发布 COW/staging；`FAILED`；重启 worker + 从权威世界完整基线重建（同 epoch 或新 epoch 由策略）；期间 `Pending`/`Unavailable` |
| 运行时 `.sbm` / 群存档保存失败（磁盘满/DB 不可写） | 世界正常 | 内存引擎仍正确；checkpoint/群存档旧 | 检查点/群存档变旧/缺 `armDir`/根锚/告警；若权威 delta 与整域完整基线不受影响，当前内存判定可继续（二值判定不依赖群存档）；重启时回到旧 checkpoint+resync/重建，群存档补全/重建（A 朝向/根锚、B 类型与 `A_set`/`A_tree` 校验）；不可把旧 checkpoint/旧群存档当当前 |
| 运行时基线失效（同步缺口/同步来源丢失/对账不一致/verify 失败） | 世界正常（变化未被同步覆盖） | 当前基线不再有权威保证 | `invalidateBaseline` → `RESYNCING` → `Pending`；旧快照 stale；从权威世界整域完整基线重建后才 `Current`；无逐格 UNKNOWN；**不是 chunk 卸载导致，也不把 chunk 卸载当失效** |

**journal/WAL 触发（若启用，优化路线）**：
- 只记录**已接受/已应用**的版本化输入（delta 净变化 + base revision + epoch + 校验）；由 worker/持久化线程写，主线程不写盘；fsync 策略可配（性能 vs 耐久，待 benchmark）。
- 触发/截断：checkpoint 成功后截断旧 journal；batch 追加；写失败 → 告警，标记 checkpoint 落后；若 journal 是“完整基线/恢复连续性”的前提，失败则不能假定基线可恢复：需重建/降级为不可用（不能继续声称当前 SEALED）。
- 崩溃恢复：扫描 journal → 校验（magic/length/CRC/revision 连续）→ 丢弃不完整尾部 → 从 checkpoint + journal 恢复到最后一个有效点 → 与权威世界 durable 点对账；不足 → 完整基线重建。
- journal 不能代替权威世界存档；世界回滚必须通过 durable token/sequence 检测（若不可得 → 不做 warm-load）。
- 群存档有独立的写入/校验流程（按群、独立于 `.sbm`/journal）：在群状态稳定/发布后的持久化点写入；写失败不改变二值判定/StarMap，但群存档不完整/过期，须重试/重建并告警；恢复群时以当前 StarMap 重算与 revision/policy 绑定为准，不以旧群存档覆盖当前判定。

**graceful shutdown 顺序（建议）**：
1. 适配层停止接受/产生新的世界变更（或进入保存屏障）；把最后一个 tick/事务的 delta 提交并取得 receipt。
2. 等待 engine 排空（有界超时，不无限阻塞主线程/关服）；期间查询 `Pending`/`Unavailable`，不 SEALED。
3. 若使用 checkpoint/journal 且要加速下次启动：先让世界存档到达 durable 点（`World#save`/存储 flush，E1 `WorldSaveEvent` 可作提示；实际保存语义待核），再让 engine 从对应 revision 的不可变**整域完整基线**快照写 `.sbm` **v2** + 写 checkpoint/journal 尾；**独立群存档**按群从同一稳定 revision 的群状态写出（含 A 每项 `(坐标, armDir)`+根锚、每个 B 格类型、B `(坐标, 类型)`、绑定/校验；不与 `.sbm` 合并）；对齐 durable token/sequence；最后关闭。
4. 超时/未对齐：放弃 checkpoint 标记该 `.sbm` 不可 warm-load（或删除/标 stale）；群存档同样标 stale/待重写；下次重建；**不得把未与 durable 世界对齐的快照/群存档当可恢复的 fresh 状态**。
5. worker 关闭：中断只在安全点；释放 queue/staging/资源；关闭持久化；写关闭指标。

### 7.8 未来 Paper 适配草图（伪代码，不实现）

> 服务器尚未建成；以下仅展示“事件提示 + 提交层权威 + 完整基线”的关系与未来接口位置。**事件-only 适配器不满足权威要求**；若未来只能用 Paper API，按 §7.1 标注 best-effort，并配套对账、完整基线与产品降级。

```java
// 伪代码：仅示意分层；不是本轮代码，不进入 core。
final class PaperStarbeamAdapter implements Listener, AutoCloseable {
    private final StructureRuntime runtime;   // 持有 StructureEngine、SealQueryService、state 表、world mirror
    private final TickBatcher tick;           // 主线程：候选/已提交 delta 的轻量合并
    private final ChunkReconciler chunks;     // 异步：完整基线构建的 staging / 运行期验证
    private final BlockDeltaSource source;    // 首选：接入服务器提交日志/world mirror（含完整基线）

    // 1) 首选路径：提交层 delta 直接进入有序通道/封批（不在事件里猜最终状态）
    //    source.attach(delta -> tick.onCommittedDelta(delta));  // 或由 tick 末统一 submit
    //    attach 前/同步期间：通过 WorldSnapshotSource 构建完整二值 domain 基线；未完成前查询 PENDING

    // 2) Paper 事件：仅登记“可能变了”的提示（低优先级/MONITOR；不在此处读取/构造最终 delta）
    @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = true)
    public void onPlace(BlockPlaceEvent e) { hints.mark(e.getBlock()); }
    @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = true)
    public void onBreak(BlockBreakEvent e) { hints.mark(e.getBlock()); }
    @EventHandler(priority = EventPriority.MONITOR)
    public void onExplode(EntityExplodeEvent e) { hints.markRegion(e.getLocation(), e.blockList()); }
    // 其他事件同理：活塞、实体改方块、流体、火、生长、桶/发射器……都只做 hint
    // 重点：没有事件的状态变化（红石/门/命令/API/WorldEdit 副作用）不在此覆盖 → 靠提交层或对账

    // 3) tick 末：合并/封批；只 submit，不等待
    @EventHandler(priority = EventPriority.MONITOR)
    public void onTickEnd(ServerTickEndEvent e) {
        // 若事件-only：这里也只提交“已由权威重新读取确认”的 delta；否则只登记对账区域
        tick.flushTo(runtime.engine());   // Accepted -> 记录；Overloaded -> 停止普通提交，进入完整基线 resync
    }

    // 4) 游戏 chunk 生命周期（ADR-008）：只作同步/对账提示；不改变 StarMap 常驻/就绪/分类，不触发 PENDING/基线切换
    @EventHandler
    public void onChunkLoad(ChunkLoadEvent e) {
        // 不标 known、不占 revision、不把 StarMap 区域从“未加载”变“已加载”；StarMap 整域常驻。
        // 若加载/生成带来实际方块变化：交给同步/对账按普通 delta 提交，或发现缺口时 reportGap/invalidateBaseline。
        sync.onChunkLoaded(e.getChunk(), e.isNewChunk());   // 仅提示/对账；不调用 onChunkUnloaded 式基线重建
    }
    @EventHandler
    public void onChunkUnload(ChunkUnloadEvent e) {
        // 游戏侧可卸载 chunk 以省资源；StarMap 不卸载/不失效/不降级、不触发 PENDING、不切换基线/epoch、不占 revision。
        // 不调用 invalidateBaseline；若同步机制自身无法覆盖卸载期间的实际变化（同步缺口），按 reportGap/invalidateBaseline 处理，
        // 但这不是“chunk 卸载→StarMap 未加载/失效”的语义。
        sync.onChunkUnloaded(e.getChunk());   // 仅记录游戏侧生命周期/同步提示
    }
    @EventHandler
    public void onChunkPopulate(ChunkPopulateEvent e) {
        sync.onPopulated(e.getChunk());   // 同步/对账提示；不是 known 命令、不切换基线
    }
    // WorldLoad/Unload/Save：epoch/完整基线重建/checkpoint 提示（实际以适配层生命周期为准）
}
```

**WorldEdit 适配**：可用 `EditSessionEvent` 在 `Stage.BEFORE_CHANGE` 包装 delegate extent 记录 `BlockChange` 候选（`EditSession.Event` 官方推荐 hook；E2），或编辑完成后读取 `EditSession#getChangeSet()` 的 `BlockChange(previous,current)`（E2）。注意：`rawSetBlock` 会跳过自定义 extent、`SideEffectExtent` 会再改邻格、编辑可能异步/版本差异；这些记录是**编辑意图/历史**，不等于提交后的最终世界。因此：
- 作为**hint/候选** → 编辑后对受影响区域做一次权威对账；或
- 若服务器提交层能在每次 WorldEdit 写入后发 delta，则以提交层为准，WorldEdit 事件只辅助；
- 大编辑：不要在事件/extent 回调里主线程构造百万格批；采用事务 fence + 分片（不可见中间态）或编辑后完整基线 resync；期间查询 PENDING；绝不让半成品成为 fresh SEALED。

**Paper tick 边界**：`ServerTickEndEvent`（`com.destroystokyo.paper.event.server`，E1：“Called when the server has finished ticking the main loop”；`getTickDuration()` 等）可作 tick 末封批点；**是否存在于目标 Paper 版本、是否实验性，待核**。无此事件时可用调度器/事件优先级/下一个 tick 开始 hook 近似；**正确性不依赖具体事件**：关键是 batch 的原子性与“提交后才发布”。`ServerTickStartEvent` 亦在 Paper 版本树中存在（未逐页核实）。

**线程**：不要假设 `ChunkLoadEvent`/`ChunkUnloadEvent` 一定在 Paper 主线程（不同实现/版本/Folia 可能不同）；入口检查 `Event#isAsynchronous()`（Bukkit Event API）或线程，必要时转线程安全队列/调度到主线程；不要把 `ChunkSnapshot` 遍历/对账/整域基线拼装放在主线程。**这些事件只作同步/对账提示，不触发 StarMap 卸载/失效/基线切换或 PENDING。**`getChunkAtAsync` 的 Future 在 Paper 文档中通常在主线程执行（待核版本），只做调度/登记，不做算法。

**适配层状态机（简述）**：`ATTACHED`（等待整域加载/构建完整基线）→ `RUNNING`（接收已提交 delta，正常 submit）→ `RESYNCING`（收到 Overloaded/reportGap/invalidateBaseline 后停止普通提交，取权威整域完整基线，调用 resync）→ `RUNNING`；计划性整域重建/重载 → `REBUILDING`（期间 `Pending`）；失败 → `FAILED`（告警/重启/重建）。`attach` 时 engine 必须已在恢复/加载中；**在整域完整二值基线发布前不接受任何 SEALED 查询，也不把部分加载区域/已加载 chunk 当 known**。**chunk 加载/卸载不改变该状态机；只有整域初始化/恢复/重建、同步缺口/fence/resync/故障才会产生 PENDING。**

### 7.9 对账与验证（event-only 与提交层都要有）

- **启动/整域加载对账**：整域权威基线读取（不依赖游戏 chunk 加载）；按完整二值基线校验（整域覆盖、二值分类、policy 一致、摘要/Column/A/B/群/判定自洽）；与已有 `.sbm` v2/内存影子 diff；记录 mismatch（分类/state/类型）；不一致 → 整域完整基线重建/应用已验证修正。群存档独立校验（A `(坐标, armDir)`+根锚、B `(坐标, 类型)`/每 B 格类型/绑定），并由 A 坐标重建 `A_set`、由 `armDir`+根锚重建 `A_tree` 并校验；不一致 → 不以旧群存档报 SEALED，按当前 StarMap 重算/补齐。**不做“known 页/UNKNOWN 页”或“按 chunk 覆盖”对账**：要么整域完整基线通过，要么不发布。
- **周期 verify**：抽样/分桶读取权威世界状态，与当前快照的 `StarMap` 二值分类、Column（六向 `hitMask`）、A/B/群二值判定、B 类型对比；只读、后台、有预算；差异 → `reportGap`/`invalidateBaseline`/完整基线 resync；指标 `verify_checked_pages`、`verify_mismatch_pages`、`verify_failure_total`。没有 LEAK/UNKNOWN 计数。
- **事件-only 额外对账**：每个事件候选区域（含邻接/方向扩展）在 tick 后/短延迟重读最终状态；全 chunk 周期重扫（分桶、限速）；chunk load/populate 作同步/对账提示，chunk unload **不**作为未加载/失效/基线切换信号；关键操作（门禁前）显式触发区域核对。对账差异/无法在窗口内核对 → `reportGap`/`invalidateBaseline` → 整域 resync；不返回 fresh SEALED（`Pending`/`Unavailable`），即“门禁不等对账就不放行”的保守策略；或关闭自动门禁。**事件-only 且无法维持整域完整基线时，不得发布 SEALED。**
- **测试矩阵**：§7.1 的每个机制都要有“最终状态是否正确进入引擎/是否被对账发现”的测试；故障注入（漏报、重复、乱序、旧值错、崩溃、世界回滚、policy 变更、**chunk 加载/卸载（不改变 StarMap）**、同步缺口、整域基线不可得、群存档缺失/不匹配）必须证明“未就绪/缺口/失效时不会误报 SEALED；恢复后只从整域完整基线得出 Current(SEALED/OPEN)”（05 本轮、本文 §6.9）。
- **不要用抽样证明 sound**：抽样只能发现已发生的错误；soundness 依赖 L1 权威来源 + 权威完整基线 + 完整性假设（A2）+ 失败关闭 + 测试验证。

---

## 8. 生命周期与运维

### 8.1 状态机与查询行为

```mermaid
stateDiagram-v2
    [*] --> STARTING
    STARTING --> REBUILDING: 无完整基线 / warm-load 不可用或校验失败
    STARTING --> RUNNING: v2 warm-load + 完整基线校验通过并发布
    REBUILDING --> RUNNING: 完整二值基线发布 r0
    RUNNING --> RESYNCING: Overloaded fence / reportGap / invalidateBaseline（同步缺口/来源失效/对账失败）/ 人工 resync
    RESYNCING --> RUNNING: 完整二值基线 resync 完成并发布
    RUNNING --> REBUILDING: 策略/映射/schema 切换 / 计划重建
    RUNNING --> FAILED: worker 异常 / OOM / 校验失败 / 损坏
    REBUILDING --> FAILED: 完整基线构建失败
    RESYNCING --> FAILED: 对账/完整基线重建失败
    FAILED --> REBUILDING: 受控重启/重建（新 epoch 或同 epoch）
    RUNNING --> CLOSED: close()
    FAILED --> CLOSED: close()
    STARTING --> CLOSED: close()
    REBUILDING --> CLOSED: close()
    RESYNCING --> CLOSED: close()
```

| 状态 | 查询 current 的结果 | 是否接受普通 `submit` | 说明/退出 |
|---|---|---|---|
| `STARTING` | `Pending(BASELINE_NOT_READY)` | 否：`Rejected(BASELINE_NOT_READY)`（无 current 基线前不应用/不发布 SEALED） | **整域**初始加载（权威整域基线 / v2 warm-load + 群存档独立校验）/校验；→ REBUILDING 或 RUNNING |
| `REBUILDING` | `Pending(BASELINE_NOT_READY)` | 否：`Rejected(BASELINE_NOT_READY)`；适配层缓冲或把变化纳入基线/等待后重提 | 读取权威**整域**完整基线、构建/verify；成功→RUNNING；失败→FAILED（期间无逐格 UNKNOWN，旧快照仅历史；**chunk 生命周期不参与**） |
| `RUNNING` | 仅当 `accepted==applied`、epoch/policy 匹配、整域完整基线已常驻、无 fence 时 `Current(SEALED/OPEN)`；`accepted > applied` 时 `Pending(STALE_REVISION)`；身份不匹配（epoch/policy）→ `Unavailable` | 是（队满→Overloaded；`accepted > applied` 时为 Pending） | 正常；异常→RESYNCING/FAILED；策略切换/整域重载→REBUILDING；**游戏 chunk 加载/卸载不改变 RUNNING** |
| `RESYNCING` | `Pending(RESYNC_REQUIRED)` | 否：返回 `Overloaded(RESYNC_IN_PROGRESS)`；不跳缺口 | 从权威世界构建**整域**完整二值基线；成功→RUNNING；失败→FAILED；**不由 chunk 卸载触发** |
| `FAILED` | `Unavailable(ENGINE_FAILED)` | 否（返回 `Rejected`；适配层停止/重启） | 告警/外部监督；重建需从权威世界完整基线（新 epoch 或同 epoch）；旧快照仅历史 |
| `CLOSED` | `Unavailable(ENGINE_CLOSED)` | 否 | 资源释放；不得再发布 |

> 查询层必须先看状态与 freshness：**即使 `snapshot()` 仍非空、仍写着 SEALED，在 STARTING/REBUILDING/RESYNCING/FAILED/CLOSED 下都不会返回 `Current(SEALED)`**。状态与快照发布之间的次序由 engine 的同步/可见性保证；`tryCurrent` 用 `a1/a2` 检查 + status 读。**任何状态下都不存在 `UNKNOWN` 逐格/逐群 verdict；非 current 的结果只有 `Pending` 或 `Unavailable`。** **游戏 chunk 加载/卸载不是状态机事件：不改变 `EngineStatus`，不触发 `Pending`，不触发 `RESYNCING`/`REBUILDING`/`FAILED`。**

### 8.2 启动与全量构建

1. 适配层解析 `worldKey`、`DomainKey`（世界窗口 origin）、state schema、二值 policy（含 hash；默认 PASSABLE=空气 only）、`EpochId`（new）；初始化整域加载源 `WorldSnapshotSource`、运行期 `BlockStateView`、可选 `.sbm` v2 与独立群存档元数据。
2. engine `STARTING`：若允许 warm-load，读 `.sbm` **v2**/journal + 校验（§7.7 条件）；否则 `REBUILDING`。
3. **整域加载/构建**：从权威**整域**完整基线（世界存档/存储快照/world mirror/整域读取；**不依赖游戏 chunk 加载**；Paper 事件-only 也必须在后台把整域数据读齐/加载）读取；按页构建**二值**分类/StarMap/摘要（无 unknown 页/位图/极值/策略）；构建 SealEngine/群维护状态（A/B/群/树/判定，二值；`A_set` 由 A 成员构建，`A_tree` 的初始根/朝向/锚点由重建器生成并校验）；构造运行期 B 类型（`BlockStateView` 可得的 type；运行期缺失暂为 `Classified`）；**verify**（不变量 I1–I12、I-R*、I-R10、I-R11（`A_set`/`A_tree` 一致、单根/无环/锚点）、抽样 oracle、Column 一致性、B/判定自检、整域覆盖校验）。**持久化 A `(坐标, armDir)`+根锚、B 类型（每 B 格必有）由独立群存档写出/补齐，不写入 `.sbm`；`A_set` 位图不要求持久化。**
4. 并行化（可选）：整域基线的只读扫描/候选计算/局部统计分片并行，单写者合并；**中间结果不发布**；最终必须组装整域常驻的完整 domain 基线。
5. 发布首份完整 `PublishedState`（r0）；`status = RUNNING`；适配层从 r0 之后的已提交变化开始提交（启动期间世界变化必须被缓冲或纳入基线；不得漏，见 A2；基线未覆盖的变更须 `reportGap`/重新 resync）。
6. 若在合理时间内无法读完/验证/无权威完整基线：保持 `REBUILDING`/`Pending`（或失败 → `FAILED`/`Unavailable`）；**绝不以部分世界发布 SEALED**；可先暴露已完成的构建进度（只读、非语义、非 SEALED）。
7. **事件-only Paper 启动**：只有整域加载/校验完成的完整二值基线才能进入 `RUNNING`；仅部分已加载/可读 chunk 不构成基线，不能声称全域可判定，也不存在“已加载页 known、其余 UNKNOWN”的发布态。可在后台把**整域**读取/加载完成（用户接受先加载整个 domain）；若无法整域加载，保持 `Pending`/不可用或仅展示。**游戏 chunk 后续加载/卸载不改变该结论。**

### 8.3 增量运行

- 正常：适配层主线程封批 → `submit`（O(1) 排队）/ `Accepted(r)` → worker apply → verify → publish → `applied=r`；查询 fresh → `Current(SEALED/OPEN)`。所有指标见 §3.5/§8.7。
- 异常：见 §5.2/§5.4/§8.8。基线失效/来源丢失 → `invalidateBaseline` → `RESYNCING` → 完整基线重建。
- 定期维护：checkpoint/journal 截断、群存档校验/重写（`(坐标, armDir)`+根锚、`A_set`/`A_tree` 重建校验）、A 双视图/树不变量校验、快照/索引验证、抽样对账、指标/日志轮转；都在后台，不阻塞主线程/当前 apply（持久化从不可变快照读）。运行期游戏 chunk 加载/populate/卸载只作游戏侧生命周期/同步/对账提示，**不改变 StarMap 常驻/就绪/分类、不触发 PENDING/基线切换**（§7.4）；实际变化按普通 delta 或同步缺口处理，不是逐格覆盖变化。

### 8.4 快照

- 每次成功 apply 发布一次（或合并相邻已应用 revision，发布最新完整 revision；不可跳过未应用 revision）。快照不可变、带 revision/epoch/policy；`StarMap` 与 `SealSnapshot` 同一 `PublishedState`，且必然来自完整二值基线。
- 旧快照：读者持有则保活（GC/引用计数）；不要求立即释放；不提供长期历史环（非 MVP）；UI/缓存用 `(epoch, revision, verdict)` 小对象或短时 pin。旧快照只作历史，不自动 current（freshness gate 决定）。
- 快照可复用于持久化：从不可变快照流式写 `.sbm` **v2**（**仅 StarMap：二值存在性/Column/摘要/绑定元数据；不含 B 类型/A/B/朝向/群数据**）；持久化线程的慢 IO 不反压主线程/worker 发布（有界队列/最新快照合并；丢弃旧待写快照时记录指标；checkpoint 只需写最新完整 revision，但必须与 durable token 对齐）。只有整域完整二值基线快照可写入 v2 归档；staging/不完整状态不可保存为正式 `.sbm`。
- **独立群存档**从稳定/发布后的群状态按群写入（**A 每项 `(坐标, armDir)`**、根 A+B 锚点、B 每项 `(坐标, 类型)` 必有、绑定/校验；不要求持久化 `A_set` 位图），由独立持久化路径/外置 DB 负责；不与 `.sbm` 合并、不作为其 sidecar、不要求与 `.sbm` 原子同文件；恢复时各自校验、按当前 StarMap 对齐（ADR-007；03）。

### 8.5 优雅关闭

- 适配层停止产生新变更；提交最后一个 tick/事务批；engine 停止接受新普通提交（`CLOSED` 前），按有界超时排空队列/apply/publish；期间查询 `Pending`/`Unavailable`，不 SEALED。
- 若启用持久化：等待世界存档到 durable 点（或确认当前 durable sequence），再让 engine 从对齐的不可变整域完整基线快照写 `.sbm` v2 + journal 尾 + 元数据（原子替换：temp+fsync+rename；checksum）；**独立群存档**按群写 A `(坐标, armDir)`+根锚、B `(坐标, 类型)`/绑定（可与 `.sbm` 分步，非同一文件/事务）；失败/超时 → 标 stale/放弃加速，下次重建；**绝不把未对齐快照/不完整群存档留作“可恢复 fresh”**。
- 关闭 worker/线程池/资源；释放运行期类型视图/队列/staging/资源；记录关闭报告（最终 revision、队列是否清空、checkpoint 状态、错误、基线是否完整）。关闭时间有界；不能无限等待 worker/IO。紧急关闭：直接 fail-stop；下次从权威世界完整基线重建。

### 8.6 WAL / 持久化触发与升级迁移

- **触发**（若启用 journal/checkpoint）：每批应用后 journal 追加（异步）；每 N revisions / 时间 / 字节 / 世界保存事件 → checkpoint；关闭前；收到显式管理命令。fsync/批写策略可配（性能 vs 耐久）；持久化失败告警并影响 warm-load 资格（§7.7）。
- **`.sbm` v2 与 v1 三值归档**：v2 是当前 **StarMap 存档**格式（02 §6；**只存二值存在性/Column/摘要，不含 B 类型/群数据**）；v1 三值归档**不能作为当前基线加载**（不兼容，不做原地语义转换）。若提供迁移工具，只能从**权威世界/提交日志重新推导**二值分类并按当前策略重分类后写 v2；**不能把 v1 的 UNKNOWN 映射为 PASSABLE 或 BARRIER 后假装完整基线**；无权威来源/无法迁移 → 全量重建。迁移期间旧文件保留用于回滚/诊断；先写新文件（临时名）再原子替换；不要原地破坏旧文件。
- **格式/版本升级（v2 内部/未来版本）**：`formatVersion`/`engineVersion` 与当前不兼容 → 不加载；有迁移器则离线迁移并验证（迁移后必须重算/校验摘要/不变量；不能只改版本号）；无迁移器/迁移失败 → 全量重建。`requiredFeatures`/未知特性位按 02 规则拒绝，不带病加载。
- **策略/状态模式升级**：policyHash/mappingHash/stateSchema 变化 → 不 warm-load；按新二值策略整域重建/重分类（`A_set`/`A_tree` 按新 A 重建）；旧快照不 fresh；升级期间查询 `Pending`（重建中）或 `Unavailable`（旧 policy 不匹配）；新完整基线 verify 后才 `RUNNING`。没有 unknown policy/三值迁移。
- **群存档版本/迁移（ADR-007/ADR-009）**：群存档是独立持久化资产（外置 DB 或其他数据形式），有独立的格式/数据库 schema/版本与迁移策略；必须保留 **A 每项 `(坐标, armDir)`、根 A 与 B 锚点、B 每项 `(坐标, 类型)`（及 mapping 版本）与绑定/校验**；`A_set` 位图不要求持久化，加载由 A 坐标重建 `A_set`、由 `armDir`+根锚重建 `A_tree` 并校验。schema/映射不兼容或字段缺失（含缺/错 `armDir`、根锚/环/多根）→ 不以旧群存档报 SEALED；按当前 StarMap 重算 A/B/群/`A_set`，并由有效群存档重建 `A_tree` 或按当前 A/B 重建合法树；B 类型从运行期类型视图补齐后重写；无法补齐 → 明确“群存档不完整/重建中”。群存档迁移不改变 `.sbm` 格式，也不要求 `.sbm` 迁移；反之亦然。
- **版本发布/回滚**：新 engine 版本可读 v2 或重建；回滚旧版本可能不认新格式 → 保留旧 checkpoint/世界权威可重建；不做跨版本混跑。`EpochId`/writerSessionId 防旧文件/旧会话误用。

### 8.7 可观测性（指标、日志、健康）

**必须分主线程/后台/端到端**（与 §3.5、05 对齐）；建议命名如下（不是强制 API）：

- **主线程/提交**：`submit_latency_ns{batch|change}` 直方图（p50/p99/p99.9/max）、`batch_build_ns`、`batches_per_tick`、`changes_per_batch`、`tick_overrun_total`（>50 ms）、`submit_overload_total`、`submit_rejected_total{reason}`、`fence_total{cause}`、`txn_fence_total`。
- **队列/水位**：`queue_depth`、`queue_bytes`、`queue_high_water`、`accepted_minus_applied`（lag 直方图/当前）、`queue_delay_ns`、`dropped_queued_batches_total`、`resync_duration_ns`、`resync_total{reason}`、`resync_failure_total`。
- **worker/算法**：`worker_service_ns{stage}`（validate/coalesce/apply/starmap/seal/verify/publish）、`dirty_pages`、`dirty_groups`、`affected_candidates`、`candidate_max`（是否接近 3070 上界）、`groups_merged`、`groups_split`、`a_cells`、`b_cells`、`b_passable_cells`、`passable_boundary_cells`、`groups_sealed`、`groups_open`、`tree_cuts`、`tree_candidates`、`batch_tree_cuts`、`reroot_path_len`（直/拐/3D 路径长度）、`bna_contacts`、`contact_merge_rounds`、`a_set_shift_ops`、`a_tree_rebuilds`、`dual_view_inconsistent_total`、`exact_bfs_fallbacks_total`、`verify_failures_total`、`worker_restart_total`、`engine_state`（状态变更时间线）。**不再有 `leak_boundary_checked`/unknown 计数。**
- **端到端**：`convergence_ns{scenario}`（capture→visible；p50/p99/p99.9）、`queue_delay`/`worker_service` 分解、`visible_revision_lag`、`pending_duration_ns`、`pending_query_ratio`、`unavailable_query_ratio{reason}`、`timeout_total`。
- **查询**：`query_latency_ns{try|await}`、`query_outcome{CURRENT_SEALED|CURRENT_OPEN|PENDING|UNAVAILABLE}`、`fresh_gate_fail_total{reason}`、`snapshot_age_ns`、`snapshot_retained_count`（近似）、`await_timeout_total`。
- **基线/就绪**：`baseline_build_duration_ns`、`baseline_build_pages`、`baseline_build_failures_total`、`baseline_ready`（gauge）、`baseline_invalidations_total{cause}`、`baseline_switch_total`、`published_revision`、`resync_reason`、`staging_bytes`。构建/切换时长与 PENDING 时长单独报告。
- **接入/对账/同步**：`delta_source_lag`、`event_hints_total{type}`、`reconcile_total{reason}`、`reconcile_mismatch_cells`、`reconcile_duration_ns`、`reconcile_queue_depth`、`old_state_mismatch_total`、`duplicate_delta_total`、`unreported_gap_total`、`sync_lag`、`sync_gap_total`、`sync_source_failure_total`、`chunk_load_total`、`chunk_unload_total`、`chunk_populate_total`、`chunk_change_observed_total`（加载/生成带来的实际变化，须经同步/对账）、`chunk_reconcile_pending`、`async_load_requested_total`、`async_load_timeout_total`、`loaded_ticket_count`、`canonical_state_cache_miss`、`unmapped_state_total`（默认 BARRIER 的未映射状态；诊断用，不是 UNKNOWN 格）。**chunk 加载/卸载总数只是游戏侧观测，不表示 PENDING/基线切换；不得作为 readiness 指标。**
- **持久化/资源**：`checkpoint_duration_ns`、`checkpoint_bytes`、`journal_bytes`、`journal_fsync_ns`、`checkpoint_failures_total`、`group_archive_write_total`、`group_archive_failure_total`、`group_archive_bytes`、`group_archive_missing_type_total`、`group_archive_armdir_invalid_total`、`group_archive_rebuild_total`、`group_archive_restore_total`、`warm_load_success_total`、`warm_load_rejected_total{reason}`、`full_rebuild_duration_ns`、`full_rebuild_pages`、heap/off-heap 用量、`gc_pause_ns`（若可得）、`snapshot_memory_estimate`、`queue_memory_estimate`、`staging_memory_estimate`、`type_view_memory_estimate`。
- **日志/追踪**：一次业务链可用 `(epoch, revision, batchId(未来), tick, origin)` 关联；主线程不写大日志/同步 appender；日志采样；指标用无锁计数/异步汇总；直方图避免高基数标签（不要把坐标/group id 作为 metric label）。`await` 观测与并发读不持有写者锁。
- **健康/告警阈值**（待 05/运维确定，不编造数字）：持续 `accepted>applied`、队列高水位、fence/resync 频率、`baseline_invalidations` 频率、同步缺口/同步滞后、verify failure >0（立即）、worker FAILED、checkpoint/群存档写失败或 B 类型缺失、warm-load 被拒、pending 比例过高、reconcile mismatch、OOM 风险、GC 停顿。**chunk 加载/卸载不是告警/PENDING 原因**；**告警不改变 sound 语义**，只是运维信号。

### 8.8 故障降级与恢复（绝不误报 SEALED）

| 故障 | 检测 | 立即行为 | 查询表现 | 恢复 |
|---|---|---|---|---|
| `A_set`/`A_tree` 不一致/树损坏（环、双根、非法父/锚点、keys 不符） | 发布前 verify/树不变量（I-R11）/群存档加载重建校验 | 不发布；以集合成员为准重建树或回退精确 BFS/整域重建；告警 | 期间 `Pending`/`Unavailable`；绝不 `UNKNOWN`/错误 SEALED | 重建 `A_set`/`A_tree` 后 verify；反复失败 → 人工排查/FAILED |
| worker 未捕获异常（批处理/SealEngine/publish 前） | 捕获并记录；不吞 `Error` 类致命错误；COW/staging 丢弃 | 当前批不发布；`status=FAILED`/进入受控重建；旧发布保留但非 fresh；告警 | `Unavailable(ENGINE_FAILED)`（重试中可 `Pending`）；**不 SEALED** | 重启 worker → 从权威世界完整基线/checkpoint 重建；新 epoch 视策略；验证通过后 RUNNING |
| OOM（Java heap/native） | JVM 告警/`OutOfMemoryError`；内存预算/监控 | **不捕获后继续提供判定**：fail-stop 该 domain（必要时进程退出）；不发布；释放 staging/资源；外部监督重启 | `Unavailable`/不可用；旧快照仅历史 | 重启进程；调预算/拒绝过大批/降低保留快照/分 domain；完整基线重建；期间无 SEALED |
| 快照/边界/StarMap 校验失败（I1–I12/I-R*/I-R10） | 发布前 verify/后台 verify/抽样 | 不发布/立即 `FAILED`/`RESYNCING`；记录证据（最小化） | `Pending`/`Unavailable`；不 SEALED | 从权威世界完整基线重建；若反复失败 → 停止自动重试，人工排查（实现 bug 或输入坏） |
| 完整基线缺页/无法覆盖全域/来源不可用 | 构建校验/来源异常/读回缺失/无法对齐 | 不发布；有界重试；失败 → `FAILED`；旧快照 stale | `Pending`（构建/重试中）或 `Unavailable`；**不产生 UNKNOWN 格**，不发布部分基线 | 恢复权威来源/完整存储基线后重建；期间无 SEALED |
| `.sbm`/journal 损坏/截断/校验失败 | 加载校验/CRC/摘要/长度/版本 | 拒绝 warm-load；隔离坏文件；不发布 SEALED | STARTING/REBUILDING → `Pending` | 从权威世界整域完整基线重建；临时文件原子替换；旧坏文件挪走诊断 |
| 群存档缺失/损坏/缺 B 类型/`armDir` 或根锚非法/绑定或 A-朝向-B 不一致 | 群存档独立校验/完整性检查/与当前 StarMap 重算比对/`A_set`-`A_tree` 重建校验 | 不影响 StarMap 加载与二值判定；不以旧群存档报 SEALED；告警 | 判定可继续（若 StarMap fresh）；群存档标记不完整/过期；不因此伪报 SEALED | 从当前 StarMap 重算 A/B 与 `A_set`；有效群存档则重建 `A_tree`，否则按当前 A/B 重建合法树；B 类型从运行期 `BlockStateView` 补齐并重写群存档；无视图则保持不完整待补 |
| `.sbm` 为旧 v1 三值格式 / 版本不兼容 | `formatVersion`/特性位/布局校验 | 拒绝作为当前基线；不把 UNKNOWN 映射成二值；不发布 | `Pending`/`Unavailable` | 从权威世界重建/重分类并按 v2 重写；无权威来源 → 不可用 |
| `.sbm` 与权威世界不匹配/回滚 | durable token/sequence 不匹配；抽样 diff | 拒绝 warm-load；新 epoch；完整基线重建 | `Pending` → 重建后按真实状态 | 重建；旧快照不 fresh |
| 旧值失配/重复/漏报/提交异常 | engine 校验；适配层 `reportGap` | fence → RESYNCING；停止应用；不发布 | `Pending`；恢复后按新完整基线 | 完整基线 resync；若来自部署 bug → 修适配层/提交层；反复 → 降级/告警 |
| resync 失败/无权威完整基线/超时 | resync 任务异常/超时/校验失败/来源无法覆盖全域 | 重试有界 → `FAILED`；旧快照不 fresh | `Unavailable`（`ENGINE_FAILED`）；期间 `Pending` | 运维/新 epoch/修复存储后完整基线重建；不得回退旧 SEALED；不得发布部分基线 |
| 基线失效（同步缺口/来源丢失/对账不一致/verify 失败；**不是 chunk 卸载**） | `reportGap`/`invalidateBaseline`/对账/verify | fence → `RESYNCING`；旧快照 stale；清空/不应用普通批 | `Pending(RESYNC_REQUIRED)`；**无 UNKNOWN 页** | 取得整域完整二值基线并 verify 后 `RUNNING`；否则保持 Pending/Failed；**chunk 卸载本身不触发本行** |
| 持久化写失败（磁盘满/IO 错） | IO 异常/校验/监控 | 当前内存判定可继续（若权威 delta 与完整基线不受影响）；标 checkpoint stale/告警；若 journal 是恢复/完整性前提 → 重建/降级不可用 | 若仅 checkpoint：fresh 可继续但重启须重建；若基线/恢复完整性受影响：`Pending`/`Unavailable` 保守 | 修复磁盘/换路径；重写 checkpoint；重启后重建 |
| 事件-only 漏报/无法维持整域完整基线 | 周期对账/verify 发现；旧值失配；同步无法覆盖实际变化 | `reportGap`/`invalidateBaseline` → 整域完整基线重建；不信任旧 SEALED；**不把 chunk 未加载当原因** | 窗口内若未对账可能旧结果——**因此不把事件-only 用于门禁**；发现后 `Pending`/重建；若无法维持整域完整基线则无 current | 接提交层/权威整域完整基线 + 同步机制；或缩小对账窗口 + 门禁等待；产品降级/仅展示 |
| policy/状态映射变更；未映射状态大量出现 | policy hash/state 表；`unmapped_state_total` | 拒绝旧快照为 fresh；按新二值策略**整域重建/重分类**；未映射状态默认 BARRIER（不是 UNKNOWN；只是可能把模组空气当墙） | 重建期间 `Pending`；旧 policy 快照 stale（若被错误查询则 `Unavailable(POLICY_MISMATCH)`）；不 SEALED | 更新策略/映射；完整基线重建；verify；告警提示补 PASSABLE 列表 |
| 快照/内存泄漏/读者长期持有 | 内存指标/保留计数 | 告警；不影响正确性；必要时限流/拒绝新请求？ | 可能延迟/内存压力；仍不 SEALED without fresh | 修复持有者/缩短 pin；调整预算；重启重建 |
| 时钟/指标异常 | 单调时钟；不一致告警 | 不影响判定（时间不参与正确性） | 不影响 | 修监控 |

**总原则**：**任何未就绪/不确定/失败 → `Pending`（可恢复/处理中）或 `Unavailable`（无法判断/失败/关闭/身份不匹配），绝不 SEALED。** 没有 `UNKNOWN` verdict 可回退；没有“逐格未知但仍发布其余部分”的退路；旧快照只作历史/展示，不得作为 current。自动恢复可以重试，但每次恢复都要走完整二值基线/验证；反复失败停止自动重试并告警，不让“无限重试”变成“似乎可用”。

---

## 9. 接口草案（集成层/适配层提案）

> **定位**：本轮骨架已有的契约（`starbeam-core`/`starbeam-seal`）不在此修改，且其参考实现/测试仍为旧三值、待迁移；以下 `StructureEngine`、`SubmitResult`、`EngineStatus`、`SealQueryService`、`SealQueryResult`、`EpochId`、`PolicyVersion`、`PublishedState`、`WorldSnapshotSource`、`BlockDeltaSource` 等是**下一轮接口提案/集成层类型**，尚未实现，命名以 lead/02/03 最终定稿为准。二值修订后的现有/目标关键类型：`Revision`、`WorldPos`、`BlockChange(WorldPos, int beforeStateId, int afterStateId)`、`ChangeBatch(List<BlockChange>, ChangeOrigin)`、二值 `SealPolicy`、`SealClass{BARRIER,PASSABLE}`、`StarMap`（二值 `sealClassAt`/六向 Column/`revision`/`sealPolicy`）、`ColumnResult`（六位 `hitMask`，无 `unknownMask`）、`BlockStateView`（可选类型源：`OptionalInt blockStateAt(WorldPos)`；缺条目仅 type 不可得，无逐格 known/UNKNOWN 覆盖）、`SealSnapshot`、`SealGroupView`（`state()` 仅 `SEALED/OPEN`；`boundaryCount`/`barrierBoundaryCount`/`passableBoundaryCount`）、`BoundaryCell.Known`/`BoundaryCell.Classified`（均带二值 `sealClass`；`Known` 的运行期 type 来自 `BlockStateView`；无 `Unknown`）、`GroupId`、`SealState{SEALED,OPEN}`；**独立群存档端口 `GroupArchiveStore`/`StoredGroup`（A 每项 `(坐标, armDir)`、根 A+B 锚点、B 每项 `(坐标, 类型)` 必有；ADR-007/ADR-009；03 定义 schema）不属于 `PublishedState`，也不是 `.sbm` 附件**；`A_set`/`A_tree`/`B_set` 是群维护/SealEngine 内部状态，不是公开查询契约，不进 `StarMap`/`.sbm`。**旧 `BoundaryCell.Unknown`、`UNKNOWN` 群状态、`unknownMask`、`markUnknown`、`UnknownReason`、`coverage KNOWN/UNKNOWN`、`isKnown` 覆盖语义、`.sbt`/B sidecar 不再是接口的一部分。**

### 9.1 `StructureEngine` 与生命周期/结果类型（提案）

```java
// 提案（下一轮），不是本轮代码；方法可最小实现，语义以 04 为准。
public interface StructureEngine extends AutoCloseable {
    EngineStatus status();                         // 见 EngineStatus；RUNNING 蕴含完整二值基线已安装
    EpochId epoch();                               // 本次世界实例/生命周期
    PolicyVersion policyVersion();                 // 当前二值策略/映射指纹

    /** 非阻塞、主线程安全；由适配层唯一 sequencer 调用。接受时分配下一个 revision；非 RUNNING/基线未就绪时拒绝。 */
    SubmitResult submit(ChangeBatch batch);

    /** 已接受/已 fence 的最高 revision（含 Overloaded、reportGap、invalidateBaseline 的 fence）；>= appliedRevision()。 */
    Revision acceptedRevision();
    /** 已完整应用并发布的最新 revision；== snapshot().revision()。 */
    Revision appliedRevision();

    /** 最近一次完整发布的不可变组（永远来自完整二值基线）；非 RUNNING 时仅供历史/展示，不得作为 current。 */
    PublishedState published();
    /** == published().seal()；保留兼容。历史/展示必须走 SealQueryService.snapshotOnly，不得自行当 current。 */
    SealSnapshot snapshot();

    /** 请求整域完整二值基线 resync/rebuild；与 delta 同一有序流。RUNNING 时建立 fence→RESYNCING；Region 仅提示，不产生区域级覆盖状态；不是由 chunk 卸载触发。 */
    void requestResync(ResyncRequest request);

    /**
     * 适配层发现“世界已变但 engine 没有收到/可能漏收”时调用；fail-closed：
     * 分配 fence revision、进入 RESYNCING、拒绝后续普通 submit，直到完整二值基线 resync barrier 完成。
     * 返回 fence revision（= 新的 acceptedRevision）。
     */
    Revision reportGap(GapCause cause, Region region);

    /**
     * 替代旧 markUnknown：声明当前整域基线不再有权威保证（如同步机制无法覆盖实际变动/同步缺口、来源丢失、对账不一致、校验失败）。
     * 不改变任何格的分类（没有逐格 UNKNOWN），不发布部分地图；分配 fence、进入 RESYNCING、查询 PENDING、旧快照 stale；
     * 恢复必须构造并发布新的整域完整二值 domain 基线。regionHint 仅诊断/规划；就绪是 domain 级；**不是 chunk 卸载/未加载信号**。
     * 若引擎已不在 RUNNING，则幂等：确保 RESYNCING/REBUILDING 并返回当前 fence/accepted。
     */
    Revision invalidateBaseline(BaselineInvalidation invalidation);

    /** 优雅关闭：有界等待排空/持久化；不阻塞主线程。 */
    @Override void close();

    EngineMetrics metrics();                       // 只读快照/增量；实现可异步聚合
}
```

```java
public enum EngineStatus { STARTING, REBUILDING, RUNNING, RESYNCING, FAILED, CLOSED }

public sealed interface SubmitResult
        permits SubmitResult.Accepted, SubmitResult.Overloaded, SubmitResult.Rejected {
    /** 批次已入队；r = 分配到的 revision = 新 acceptedRevision。 */
    record Accepted(Revision revision) implements SubmitResult {}
    /** 队列满/批过大/正在 RESYNCING：未入队；fence revision 已计入 accepted；之后普通 submit 均拒绝直到完整基线 resync 完成。 */
    record Overloaded(Revision fenceRevision, OverloadCause cause) implements SubmitResult {}
    /** 不改变水位的纯拒绝（适配层 bug/epoch 过期/非法坐标/关闭/失败/整域基线未就绪）；若世界已变，调用方必须 reportGap 或纳入完整基线。 */
    record Rejected(RejectReason reason) implements SubmitResult {}
}

public enum OverloadCause {
    QUEUE_FULL,          // 数据队列满
    BATCH_TOO_LARGE,     // 单批超预算（未入队）
    RESYNC_IN_PROGRESS   // fence 后 RESYNCING 期间的普通提交
}
public enum RejectReason { STALE_EPOCH, ILLEGAL_POSITION, INVALID_BATCH, ENGINE_CLOSED, ENGINE_FAILED, BASELINE_NOT_READY }
public enum GapCause {
    SUBMIT_FAILED, OLD_STATE_MISMATCH, UNREPORTED_MUTATION, RECONCILE_MISMATCH,
    BATCH_TOO_LARGE, BASELINE_INVALIDATED, INTERNAL_VERIFY_FAILED, SOURCE_UNAVAILABLE
}
public enum InvalidationCause {
    SYNC_COVERAGE_GAP,    // 同步机制无法覆盖实际世界变动（不是 chunk 未加载/卸载）
    STORAGE_UNAVAILABLE,  // 权威整域基线/存储暂时或永久不可用
    RECONCILE_MISMATCH,   // 对账发现无法对齐/解释的差异
    UNREPORTED_MUTATION,  // 发现未报告的世界变化
    VERIFY_FAILED,        // 周期/发布 verify 失败
    SOURCE_GAP            // 提交日志/同步来源缺口
}
public record BaselineInvalidation(InvalidationCause cause, Region regionHint) {}

public record ResyncRequest(Region regionHint, ResyncReason reason, Revision baseRevisionHint /*可为 null*/) {}
public enum ResyncReason {
    INITIAL_BUILD, GAP, OVERLOAD, VERIFY_FAILED, EVENT_RECONCILE,
    BASELINE_INVALIDATED, BASELINE_SWITCH, MANUAL, POLICY_CHANGE, SCHEMA_CHANGE, RECOVERY
}
```

**说明（二值修订）**：
- `acceptedRevision()` 含 `Accepted` + `Overloaded` fence + `reportGap`/`invalidateBaseline` fence；`appliedRevision()` = `snapshot().revision()`；`accepted >= applied`。`Rejected` 不改水位；适配层若在拒绝后世界已变化，必须 `reportGap`（或确保变化进入后续完整基线/resync），否则违反 A2。
- `Overloaded` 之后 engine 进入 `RESYNCING`：**后续普通 `submit` 返回 `Overloaded(RESYNC_IN_PROGRESS, 当前 fence)`**；不分配新 revision、不应用、不跳缺口。resync 完成前 `accepted > applied` → 所有 current 查询 `Pending`。resync 发布覆盖 fence 的完整基线（revision ≥ fence）后恢复 `RUNNING`；后续新批从新 revision 继续。
- `reportGap` 返回 fence revision；调用后 engine 立即进入 `RESYNCING`/设置 `resyncRequired`，查询 `Pending`。
- **`invalidateBaseline` 取代 `markUnknown`**：不逐格改变任何分类，不产生 UNKNOWN 页/格；只声明基线就绪失效并触发完整基线重建（§7.4）。`UnknownReason` 枚举删除。`GapCause.COVERAGE_INCONSISTENT` 改名/并入 `BASELINE_INVALIDATED`；不再有 coverage 命令。
- `requestResync(ResyncRequest)`：对 `RUNNING` 引擎请求整域重建时按 fence 处理（→`RESYNCING`；等价于一次受控 resync），`Pending` 直到发布整域完整基线；`STARTING`/`REBUILDING` 下重复请求可合并/忽略；`RESYNCING` 下合并。计划性切换若由适配层走停机/新 epoch，则新 engine 从 `STARTING`/`REBUILDING` 开始（同为 `Pending`），语义与 fence/整域完整基线要求相同。`ResyncReason` 不含 `CHUNK_LOAD`/`CHUNK_POPULATE`/`CHUNK_UNLOAD`（**chunk 生命周期本身不触发 StarMap 语义变更、不切换基线**）；`BASELINE_SWITCH` 仅用于计划性整域重建/新 epoch/恢复，不用于 chunk 加载/卸载；同步缺口/失效用 `BASELINE_INVALIDATED`，仅对账发现不可对齐差异才 `EVENT_RECONCILE`/`BASELINE_INVALIDATED`。`Region`/`regionHint` 仅诊断/规划：**发布目标始终是整域完整 domain 基线**，不存在区域级/chunk 级 known/unknown 覆盖。
- `RejectReason.BASELINE_NOT_READY`：`STARTING`/`REBUILDING` 下普通提交被拒；适配层必须把变化纳入整域完整基线或等待基线发布后重提，否则 `reportGap`。`Closed`/`Failed` 后任何提交拒绝。
- `close()`：优雅关闭；有界；`CLOSED` 后查询 `Unavailable(ENGINE_CLOSED)`、submit 拒绝。可加 `close(CloseOptions)` 未来。
- **没有 `markUnknown(Region, UnknownReason)`、没有 `UnknownReason`、没有 `coverage` 查询字段、没有 `requireFullCoverage` 开关**：完整基线是发布前提；查询只有 `Current`/`Pending`/`Unavailable`（§9.4）。

### 9.2 `WorldSnapshotSource` / `PublishedState` / 版本类型（提案）

```java
/** 权威完整基线/对账来源；由适配层/存储层实现；engine 只在 worker/后台调用，不在主线程逐格读世界。 */
public interface WorldSnapshotSource {
    /**
     * 读取与 baseRevisionHint 对齐的、覆盖整个 domain 的整域完整二值基线（可含运行期 BlockStateView；来源不依赖游戏 chunk 加载）。
     * 若无法提供整域覆盖/与 baseRevision 一致/可信的完整基线（落后/超前/部分读取/不可用/不完整），
     * 抛 SnapshotUnavailableException；engine 保持 PENDING 或有界重试后 FAILED/不可用。
     * 绝不返回“部分已知当完整基线”的假基线（没有 Coverage/known 页集合）。
     */
    BaselineSnapshot readBaseline(Revision baseRevisionHint) throws SnapshotUnavailableException;
    /** 可选：权威世界已持久化点；empty 表示不可得（则禁止 warm-load）。 */
    java.util.OptionalLong durableWorldSequence();
}

/** 完整二值 domain 基线（只由完整基线 Builder 构造）。分片读取在适配层/Builder 内部完成，不暴露给 engine。 */
public record BaselineSnapshot(
    EpochId epoch, PolicyVersion policyVersion, Revision baseRevision,
    StarMapSnapshot starMap,               // 必须覆盖整个 domain、每个格 BARRIER/PASSABLE；无 unknown 页/位图/flags
    BlockStateView blockStateViewOrNull    // 运行期类型视图：缺失 → B 项暂为 Classified；不影响二值分类/判定；持久化 B 类型由独立群存档（ADR-007）
) {}

/** 一次原子发布的完整只读组；永远来自完整二值基线。 */
public record PublishedState(
    EpochId epoch, PolicyVersion policyVersion, Revision revision,
    StarMapSnapshot starMap,      // 02 的二值不可变读视图；同时提供 raySegments/nearestBarrierDistance 给 SealEngine
    SealSnapshot seal
) {}

/** 世界实例/生命周期标识；值来自 .sbm writerSessionId（u64）；重启/世界重载后不得复用。 */
public record EpochId(long writerSessionId) {}

/**
 * 语义/校验用的策略版本：policyId + 02 的 PolicyFingerprint(byte[] policyHash, byte[] blockStateMappingHash)。
 * fingerprint 用于 .sbm v2/群存档 绑定；PolicyVersion 是引擎/快照的语义版本（两者一一对应，升级时同变）。
 */
public record PolicyVersion(String policyId, PolicyFingerprint fingerprint) {}
```

> 与 02 第四轮对齐：`.sbm` **v2** 是二值归档（02 §6）；`PublishedState.starMap` 的运行时具体类型建议用 `StarMapSnapshot`（从而 SealEngine 可调用 `raySegments`/`nearestBarrierDistance`）；若 lead 最终把静态类型保持为 `StarMap`，则把 ray 原语并入 `StarMap` 或让 SealEngine 依赖 `StarMapSnapshot`。`PolicyFingerprint` 的构造/字节比较由 02/存储负责；`PolicyVersion` 的 `policyId` 与 fingerprint 由适配层/集成层生成并随 epoch/`.sbm` v2 与群存档记录。`SealSnapshot` 当前骨架接口没有 epoch/policy；若不加字段，`SealQueryService` 必须绑定 engine 的 `EpochId`/`PolicyVersion` 并在门控中核对（§9.4）。

- **`SealSnapshot` 最小新增建议（下一轮，可选）**：`StarMap starMap()`、`EpochId epoch()`、`PolicyVersion policyVersion()`；若不想改 `SealSnapshot`，则由 `PublishedState`/`StructureEngine.published()` 统一提供，`SealQueryService` 持有 engine 的 epoch/policy 并校验（本轮骨架不改）。无论哪种，**不能只靠 Revision 区分不同世界/不同 policy**。
- **`SealGroupView`（目标二值语义）**：`state()` 仅 `SEALED/OPEN`；`boundaryCount()`、`barrierBoundaryCount()`、`passableBoundaryCount()`；`passableBoundaryCount() > 0 ⇔ OPEN`；B 列表元素为 `Known`/`Classified`，均带 `sealClass ∈ {BARRIER, PASSABLE}`。**无 `UNKNOWN`/`PENDING` 状态、无 `leakBoundaryCount`/`unknownBoundaryCount`/`unresolvedBoundaryCount`、无 `BoundaryCell.Unknown`**。`PENDING` 只由查询层产生；校验未完成的群不得发布（应重建/失败）。
- **A 双视图/树/朝向不是公开查询契约**：`A_set`/`A_tree`/`armDir`/根锚属于 SealEngine/群维护内部状态（03/04）；`SealSnapshot`/`SealGroupView`/`SealQueryService` 不要求暴露树；持久化与恢复走独立群存档（A `(坐标, armDir)`+根锚、B `(坐标, 类型)`）。
- **`Coverage`/`Region`/`GroupArchive`**：`Coverage`（KNOWN/UNKNOWN 页集合）从 engine 契约删除；`Region`/`regionHint` 仅作日志/规划/分片读取提示，不表达逐格已知性，也不是 chunk 覆盖。`BlockStateView` 是**运行期**类型视图（`OptionalInt blockStateAt(WorldPos)`）；缺条目仅表示运行期 type/state id 不可得（`Classified`），不代表 UNKNOWN 格；旧 `isKnown` 覆盖语义删除。`.sbm` v2 由 02 §6 定义（**仅 StarMap，无 B 类型/群数据/`.sbt` sidecar**）；独立群存档由 03/ADR-007/ADR-009 定义（A `(坐标, armDir)`+根锚、B `(坐标, 类型)` 必有；`A_set` 位图不要求持久化；加载重建 `A_set`/`A_tree` 并校验）；v1 三值归档/旧 sidecar 不兼容。
- **`BlockStateView` 与旧值校验**：`shadow` 的分类部分始终由整域完整二值基线/已应用批提供；精确 stateId 影子在整域基线状态视图/运行期 `BlockStateView` 提供时可用；缺 type 只使精确 stateId 校验不可用（`exact_old_state_unavailable`），不回退为逐格 UNKNOWN。旧“页未知→不把 delta 当整页已知”的规则由“非 RUNNING 不接受普通 delta”取代（§4.3）。群存档不用于旧值校验。

### 9.3 适配层 SPI（提案）

```java
/** 权威/提示 delta 来源（适配层/存储层实现；core 不依赖其具体类型）。 */
public interface BlockDeltaSource {
    /** 绑定一个 sink：已提交的批次按序 submit；发现缺口/无法构造时 reportGap；无法继续覆盖基线时调用 invalidateBaseline。 */
    void attach(DeltaSink sink);
    void close();
}

public interface DeltaSink {
    SubmitResult submit(ChangeBatch batch);
    Revision reportGap(GapCause cause, Region region);
    Revision invalidateBaseline(BaselineInvalidation invalidation);
}

/** 适配层本地：把世界坐标 → 局部坐标、state 映射、policy/epoch 组装成 ChangeBatch；并负责完整基线构建/失效信号。 */
public interface BlockStateTable {              // 适配层概念（core 不引用 MC 类型）
    int idOfCurrentState(WorldPos localPos);    // 事件后/快照读取时；O(1) 预计算/缓存
    int idOfCanonical(String stateDescriptor);  // 启动/升级时构建；如 "minecraft:oak_door[...]"（BlockData#getAsString(false)）
    SealPolicy policy();                        // 二值全覆盖：默认 PASSABLE=空气 only（air/cave_air/void_air）；未列入/未映射 → BARRIER（非 UNKNOWN）
    PolicyVersion version();                    // policyHash + blockStateMappingHash
}
```

**适配层 `submit` 调用规范（伪代码）**：

```java
// 主线程；tick/事务边界；不在主线程做任何算法/IO/策略判断/基线构建。
final class TickBatcher {
    private final OpenAddressingMap<Long, StatePair> pending;  // 上限；键 = 局部坐标 packed
    void onCommitted(BlockChange c) { pending.merge(c.pos(), keepFirstBeforeAndLastAfter(c)); }
    void flushTo(StructureEngine engine) {
        if (pending.isEmpty()) return;
        ChangeBatch batch = materializeImmutable(pending);   // O(k)；
        pending.clear();
        SubmitResult r = engine.submit(batch);               // 非阻塞；O(1)/有界
        switch (r) {
            case SubmitResult.Accepted a -> adapter.recordAccepted(a.revision());
            case SubmitResult.Overloaded o -> adapter.enterResync(o.fenceRevision(), o.cause()); // 停止普通提交，完整基线 resync
            case SubmitResult.Rejected rej -> adapter.handleReject(rej); // 若世界已变：engine.reportGap(...) 或纳入完整基线
        }
    }
}
```

- 适配层应把“提交异常/无法构造批/同步缺口/事件-only 对账不一致/来源丢失/整域基线不可得”转成 `reportGap` 或 `invalidateBaseline`（fail-closed），不能吞掉后继续。`submit` 的 `Overloaded` 不是异常；适配层进入完整基线 resync 流程。`Rejected(BASELINE_NOT_READY)` 时不得假定变化已应用；等待完整基线发布后重提或纳入基线，否则 `reportGap`。
- 多线程/多世界：每 domain 一个 sequencer；不要从多个线程同时调 `submit` 而期望顺序；若引擎允许多生产者，必须内部串行并保持 revision 顺序（以 lead 最终 API 为准）。
- 主线程**不**调 `engine.snapshot()` 做业务判断；查询走 `SealQueryService`；如需展示，读快照但用 `snapshotOnly`/显式标历史。
- **没有 `markUnknown`/`markKnown` 的适配层调用**：chunk 加载/populate/卸载**不是** StarMap 覆盖/就绪/基线切换命令；它们只作游戏侧生命周期/同步提示。实际变动由同步机制按普通 delta 或同步缺口处理；整域加载/恢复/重建通过控制路径，不进入逐格 delta 队列（§7.4）。
- **独立群存档端口（ADR-007/ADR-009；建议）**：适配层/持久化层通过独立 `GroupArchiveStore`（外置 DB/其他数据形式）按群 `save`/`load` **A 每项 `(坐标, armDir)`、根 A 与 B 锚点、B 每项 `(坐标, 类型)`（必有）** 与绑定/校验；**不要求持久化 `A_set` 位图**；加载由 A 坐标重建 `A_set`、由 `armDir`+根锚重建 `A_tree` 并校验，无效则拒绝/按当前 StarMap 重建，不以旧群存档报 SEALED；**不是 `.sbm` sidecar、不进 `PublishedState`、不由 `StarMapArchive` 读写**。运行期 `BlockStateView` 仅提供类型；群存档写失败不改变二值判定但须重试/补齐，缺类型不得声称完成（逻辑 schema 以 [03](03-seal-groups.md) 本轮修订为准）。

### 9.4 `SealQueryService` / `SealQueryResult` / `QueryReason`（提案）

```java
public final class SealQueryService {
    public SealQueryService(StructureEngine engine, EpochId currentEpoch, PolicyVersion currentPolicy) { ... }

    /** 非阻塞、任意线程可调（主线程可调，但只做门控/读快照）；只可能返回 Current(SEALED/OPEN)、Pending 或 Unavailable。 */
    public SealQueryResult tryCurrent(WorldPos pos);

    /** 仅非主线程：等待到 fresh（或超时）；超时返回 Pending(TIMEOUT)。不持写者锁、不影响 worker。 */
    public SealQueryResult awaitCurrent(WorldPos pos, java.time.Duration timeout) throws InterruptedException;

    /** 历史/展示：只对指定快照评估，返回 HistoricalVerdict（fresh 恒 false）；不得用于门禁/当前结论。旧名 atSnapshot 为纯别名。 */
    public HistoricalVerdict snapshotOnly(SealSnapshot snapshot, WorldPos pos);
    // 旧名 atSnapshot 仅作纯别名转发 snapshotOnly(...)；不得改变“历史/非当前”语义。

    /** 可选：当前 fresh 下的 Column（同一 PublishedState 的 StarMap）；过同一 freshness gate；仅 Current 时返回六向 ColumnResult。 */
    // public ColumnQueryResult columnAt(WorldPos pos);
}

/** 查询结果三分：Current 才有 verdict；Pending/Unavailable 不携带 SealState，绝不被当作“安全”。 */
public sealed interface SealQueryResult
        permits SealQueryResult.Current, SealQueryResult.Pending, SealQueryResult.Unavailable {
    record Current(SealState verdict,               // 仅 SEALED / OPEN
                   QueryReason reason,
                   Revision observedRevision,
                   Revision requiredRevision,
                   EpochId epoch,
                   java.util.Optional<GroupId> groupId) implements SealQueryResult {}
    record Pending(QueryReason reason,
                   java.util.Optional<Revision> observedRevision,  // 最近已发布 revision；尚无快照时为空
                   Revision requiredRevision,
                   EpochId epoch) implements SealQueryResult {}
    record Unavailable(QueryReason reason,
                       java.util.Optional<Revision> observedRevision,
                       Revision requiredRevision,
                       EpochId epoch) implements SealQueryResult {}
}

/** 历史/展示结果：永不用于门禁；不作为 current。fresh 恒为 false（保留字段以显式标注 stale，便于旧调用方/测试）。 */
public record HistoricalVerdict(SealState verdict, Revision revision, EpochId epoch, boolean fresh) {}

public enum QueryReason {
    // Current 的原因（verdict 只能是 SEALED/OPEN）
    SEALED_CONFIRMED,                 // pos∈A，所在群 SEALED
    BOUNDARY_OPEN,                    // pos∈A，所在群 OPEN（B 有 PASSABLE 格）
    TARGET_NOT_PASSABLE,              // pos∉A，κ(pos)=BARRIER（点查询 OPEN；不是群级漏气声明）
    NOT_STAR_CLOSED,                  // pos∉A，κ(pos)=PASSABLE（完整二值下必非星封）
    // Pending 的原因
    STALE_REVISION, BASELINE_NOT_READY, RESYNC_REQUIRED, TIMEOUT,
    // Unavailable 的原因
    ENGINE_FAILED, ENGINE_CLOSED, EPOCH_MISMATCH, POLICY_MISMATCH,
    OUT_OF_DOMAIN, INCONSISTENT_SNAPSHOT
}
```

**freshness gate 语义（与 §3.4/§6.4 一致）**：

| 观察 | 结果 |
|---|---|
| `status == STARTING` 或 `REBUILDING`（无 current 完整基线） | `Pending(BASELINE_NOT_READY)` |
| `status == RESYNCING`（fence/失效/重建中） | `Pending(RESYNC_REQUIRED)` |
| `status == RUNNING`，但 `accepted != applied`、读快照期间 `a1 != a2`、`snap.rev != a2` | `Pending(STALE_REVISION)` |
| `awaitCurrent` 超时 | `Pending(TIMEOUT)` |
| `status == FAILED` | `Unavailable(ENGINE_FAILED)` |
| `status == CLOSED` | `Unavailable(ENGINE_CLOSED)` |
| epoch 不匹配 | `Unavailable(EPOCH_MISMATCH)` |
| policy 不匹配 | `Unavailable(POLICY_MISMATCH)` |
| `pos ∉ domain` | `Unavailable(OUT_OF_DOMAIN)` |
| 不变量/I-R10 校验失败（如 pos∉A 的 PASSABLE 却六向 HIT） | `Unavailable(INCONSISTENT_SNAPSHOT)`（fail-closed；engine 应转 FAILED/重建） |
| fresh、完整基线、`pos∈A`、群 SEALED | `Current(SEALED, SEALED_CONFIRMED)` |
| fresh、`pos∈A`、群 OPEN | `Current(OPEN, BOUNDARY_OPEN)` |
| fresh、`pos∉A`、`κ(pos)=BARRIER` | `Current(OPEN, TARGET_NOT_PASSABLE)` |
| fresh、`pos∉A`、`κ(pos)=PASSABLE` | `Current(OPEN, NOT_STAR_CLOSED)` |

- **`Current` 蕴含 fresh**（`RUNNING` + epoch/policy 匹配 + `accepted == applied == revision` + 完整基线 + verify 通过）；仅 `Current` 携带 `SealState`，且只可能是 `SEALED` 或 `OPEN`。**`Pending`/`Unavailable` 不是 `SealState`**；`SealState` 类型只有 `SEALED/OPEN` 两个值。**没有 `UNKNOWN` verdict；查询结果 `SealQueryResult` 没有 `fresh` 布尔字段可被误读为“非 fresh 的 SEALED 仍可用”**（类型上就不存在；`HistoricalVerdict.fresh` 恒 false，仅历史/展示）。
- **`PENDING` 与快照内 `state()` 的关系**：快照内群只有 `SEALED/OPEN`；查询层把“快照内 SEALED 但当前不 fresh”转换为 `Pending`；把失败/不匹配/越界/不变量失败转换为 `Unavailable`；把“完整基线尚未构建”转换为 `Pending(BASELINE_NOT_READY)`。调用方**只信 `Current(SEALED)`**（即 `tryCurrent`/`awaitCurrent` 返回的 fresh 结果）；`snapshotOnly` 永不用于门禁。
- **`Pending`/`Unavailable` 的产品处理**：默认门禁拒绝/延迟/提示；不得当“安全”，不得回退旧 SEALED；“暂未判定”没有第三种 verdict。`Unavailable` 通常表示不可用/需要运维或重建；`Pending` 表示恢复/构建/追赶中。等待/超时：`awaitCurrent` 不保证一定返回 SEALED；超时 `Pending(TIMEOUT)`；主线程不能阻塞等待；等待队列/时长进指标。
- **身份不匹配 vs 就绪中**：`Pending` 用于可恢复的未就绪（整域加载/重建 `STARTING`/`REBUILDING`、同步/fence/重建 `RESYNCING`、落后、超时）；**chunk 未加载/卸载不产生 Pending**；`Unavailable` 用于失败/关闭/身份不匹配/越界/内部不一致。policy 切换应先把 engine 转入 `REBUILDING`（或新 epoch），此时 current 查询为 `Pending`（对齐 05 §4.9 T-C10）；若查询服务已绑定新 policy 而 engine 仍以旧 policy `RUNNING`，那是身份不匹配，返回 `Unavailable(POLICY_MISMATCH)`（适配层应避免该窗口；绝不能返回旧快照的 SEALED）。`EPOCH_MISMATCH` 同理（旧 engine/旧世界快照）。
- **Column**：`SealQueryService.columnAt(pos)` 过同一 gate；仅 `Current` 时返回同一 `PublishedState` 的 `ColumnResult`（六向 `hitMask∈[0,63]`，无 `unknownMask`）；`Pending`/`Unavailable` 时不返回 Column。`snapshotOnly` 不做当前 Column（或显式带 revision 的历史查询，仅展示）。

### 9.5 未来 Paper 适配器骨架（仅示意；不实现）

```java
// 未来工作，不属于本轮骨架；事件只作 hint/触发，提交层 delta + 权威完整基线才是权威。
final class PaperAdapter implements Listener, AutoCloseable {
    PaperAdapter(StructureRuntime rt, BlockDeltaSource authoritative, WorldSnapshotSource snapshots) { ... }
    @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = true)
    public void hintPlace(BlockPlaceEvent e) { hints.mark(e.getBlock()); }       // 仅 hint
    @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = true)
    public void hintBreak(BlockBreakEvent e) { hints.mark(e.getBlock()); }
    @EventHandler(priority = EventPriority.MONITOR)
    public void hintExplode(EntityExplodeEvent e) { hints.mark(e); }             // 记录区域，事后对账
    // ... BlockPiston*/EntityChangeBlock/BlockFromTo/BlockSpread/... 同样只登记候选
    @EventHandler(priority = EventPriority.MONITOR)
    public void tickEnd(ServerTickEndEvent e) { tick.flushTo(runtime.engine()); } // 权威 delta 已进 tick
    @EventHandler public void chunkLoad(ChunkLoadEvent e) { sync.onChunkLoaded(e); }       // 仅同步/对账提示；不标 known、不改变 StarMap、不占 revision
    @EventHandler public void chunkUnload(ChunkUnloadEvent e) { sync.onChunkUnloaded(e); } // 仅游戏侧生命周期/同步提示；不卸载/失效 StarMap、不触发 PENDING/基线切换；不产生 UNKNOWN
    @EventHandler public void chunkPopulate(ChunkPopulateEvent e) { sync.onPopulated(e); } // 仅同步/对账提示；不是 known 命令、不切换基线
    @EventHandler public void worldUnload(WorldUnloadEvent e) { runtime.onWorldUnload(e); } // epoch 失效；重建完整基线
    // EditSessionEvent (WorldEdit) -> hint/候选；编辑后权威对账；不在此枚举大编辑
}
```

### 9.6 实现/测试需要钉死的语义清单

1. `submit` 返回后 `acceptedRevision` 立即可见；`accepted >= applied`；`Rejected` 不推进；`BASELINE_NOT_READY` 下不应用任何批次。
2. `Overloaded`/`reportGap`/`invalidateBaseline` fence 后：普通 submit 不分配 revision、不应用、不跳缺口；`accepted` 停在 fence；完整基线 resync 发布后恢复；期间 `tryCurrent` 必为 `Pending`。
3. `appliedRevision() == snapshot().revision()`；`PublishedState` 内 StarMap/SealSnapshot 同 revision/epoch/policy；禁止混读；**每个 `PublishedState` 都是完整二值 domain 基线**（无 partial published state、无 unknown 页/unknown 格）。
4. 批：同坐标 first-before/last-after；中间态不可见；集合顺序无关；旧值/分类失配 → fence；`isNoOp` 只按 state id；同分类类型变化仍推进/刷新 B；非 RUNNING 无“补全未知页”路径。
5. 失败/身份：`FAILED`/`CLOSED` → `Unavailable`；epoch/policy 不匹配 → `Unavailable`；从未 ready 的完整基线 → `Pending`/`Unavailable`；**任何情况下不返回 `Current(SEALED)`**；旧快照仅历史。
6. 快照内 `SealGroupView.state()` 仅 `SEALED/OPEN`；`PENDING` 只由查询层产生；`SEALED ⇔ B 全 BARRIER`；`passableBoundaryCount>0 ⇔ OPEN`；无 `UNKNOWN` 群状态，无 leak/unresolved/unknown 计数，无 `BoundaryCell.Unknown`。
7. 点查询按 §6.4（2）表：`pos∈A` → 群 SEALED/OPEN；`pos∉A` BARRIER → `Current(OPEN, TARGET_NOT_PASSABLE)`；`pos∉A` PASSABLE → `Current(OPEN, NOT_STAR_CLOSED)`；不变量冲突 → `Unavailable(INCONSISTENT_SNAPSHOT)`；越界 → `Unavailable(OUT_OF_DOMAIN)`；无 UNKNOWN；唯一 SEALED = 在 SEALED 群的 A 中且 fresh。
8. 主线程只做 O(k) 拷贝 + 非阻塞 submit；不调用 Column/群/策略分类/IO/基线构建；`await` 仅非主线程；测试用停顿注入验证。
9. 运行期 `BlockStateView` 同 revision；`blockStateAt` 缺条目仅 type/state id 运行期不可得 → 运行期 `Classified`；不伪造 stateId；不影响 SEALED/OPEN；缺 type 不是 UNKNOWN；无逐格 known/UNKNOWN 覆盖。**持久化 B 类型不来自 `.sbm`/运行期视图**：独立群存档按群保存 A `(坐标, armDir)`+根锚、B `(坐标, 类型)`（必有）；缺类型/错 `armDir`/非法根锚=群存档不完整或需重建；不得把 `Classified` 写入群存档后声称完成；`A_set`/`A_tree` 由群维护层重建/校验；群存档与 `.sbm` 互不附属（ADR-007/ADR-009）。
10. 整域/基线就绪：整域初始加载/恢复/重建/策略切换、同步缺口/失效 → 整域 `Pending`/`Unavailable` 或整域完整基线重建；**不产生逐格 UNKNOWN、不发布部分基线、不把 raw 默认 BARRIER 当完整基线**；**域内没有未加载块/未加载格，PENDING 不来自游戏 chunk 未加载/卸载**；`.sbm` v2 仅 StarMap 存档（无 B 类型/群数据），v1 三值归档拒绝为当前基线；warm-load 不直接 fresh。
11. **游戏 chunk 加载/populate/卸载只作游戏侧生命周期/同步提示**：不逐格改变 StarMap、不标 known、不占 revision、不触发 PENDING/基线切换/epoch 切换、不卸载/失效 StarMap（ADR-008）。加载/生成带来的实际方块变化按普通 delta 或同步缺口处理；同步缺口/对账不一致 → `reportGap`/`invalidateBaseline` → 整域 resync。**chunk 卸载后 StarMap 仍常驻，freshness 满足即继续 Current。**
12. 多 domain 不合并群、无跨 domain 快照/全局 revision 假设；单 engine 单写者；只读并行 + 单写者合并整域完整基线；跨 domain 边界开放；`DomainKey` 校验；越界 `OUT_OF_DOMAIN`。
13. 任何未就绪/损坏/缺口/过载/失败 → `Pending` 或 `Unavailable`，**绝不 SEALED**；旧结果只能历史/展示；`snapshotOnly` 返回的 `HistoricalVerdict` 按类型/`fresh=false` 即非当前。
14. **两种存档独立**：`.sbm` v2 只存 StarMap（无 B 类型/A/B/朝向/`armDir`/`A_set`/`A_tree`/群）；群存档独立外置（A `(坐标, armDir)`+根锚、B `(坐标, 类型)` 必有；`A_set` 位图不要求持久化；加载重建 `A_set`/`A_tree` 并校验）；`BlockStateView` 运行期 only；群存档不匹配/缺类型/错 `armDir` 不以旧群存档报 SEALED；StarMap 加载/判定不依赖群存档。
15. **默认策略 air-only**：air/cave_air/void_air PASSABLE；其余（含水/岩浆/玻璃/树叶/冰/半砖/楼梯/栅栏/门/活板门/火/植物/火把/传送门等）全部 BARRIER；未列出/未识别 BARRIER；策略变更整域重建。
16. **A 双视图（I-R11）**：`A_set` 与 `A_tree` 是同一 A 的两个索引，同批/同发布事务原子更新；`keys(A_tree)==bits(A_set)`；每群恰一根/锚、无环、parent 合法；`B_G` 只由 `A_set` 整组推导；`armDir`/根/锚点不参与 SEALED/OPEN。`A_set` 表示/阈值、ETT/implicit treap 是否第一版、批量阈值、接触启发式均属实现/调参项（Q12/Q13 后置），不改变语义。
17. **树切触发**：全部 `ΔA−`（含破壳影列失封）都处理；子节点被切即触发分裂尝试（即使图仍连通）；叶被删不触发；根被删 → 各子树成为候选根；大面积消失 = 一次批量树切；候选/主群按整组 B∩A 合并闭包到无接触；无接触才是独立群。
18. **合并/新树**：B∩A 接触任取 `(x,y)`；reroot 用逐边规则 `armDir'(v_i)=−armDir(v_{i+1})`（直/拐/3D 统一）；旧根锚丢弃、路径外不变；新 A 先成新树再按 B∩A 独立/合并；无“扩大到旧群”独立语义。
19. **一致性与回退**：两视图/树不一致、候选不合法或批量超阈值 → 不发布；以集合成员为准重建树，或回退**精确 R0 多源 BFS/整域重建**；`Pending`/`Unavailable`，绝不 `UNKNOWN`。
20. **路由**：`SPLIT_GATE→A`、`ADDITION→A` 为未测前初始默认；路径 B 对 `local/bulk/mixed/rebuild` 仍可行/可强制；A/B 一致性只要求 `A_set`/分区/B/判定/计数一致，`A_tree` 合法即可（不逐位比 `armDir`）；`MergeRouteProfile` 由实测选择，无实测不称最优；R0 BFS 只作兜底/校验/oracle。
21. **群存档**：A `(坐标, armDir)` + 根 A/B 锚点 + B `(坐标, 类型)` 必有；`A_set` 位图不要求持久化；加载重建 `A_set`/`A_tree` 并校验；缺/坏/不一致 → 拒绝或按当前 StarMap 重建/补齐，不以旧群存档报 SEALED；`.sbm` 无 `armDir`/树/群数据。

---

## 10. 待确认问题与必须 benchmark 的假设

### 10.1 产品/部署决策与用户已答复项（与 07 对齐）

> **用户已答复 Q-01…Q-13（2026-12-19）**：Q-01 层级 A；Q-02 长程六向、六向结果；Q-03 6-邻接/B 定义；**Q-04 PASSABLE = 空气 only，其余全部 BARRIER**；Q-05 单个 1024³ 探测窗口、开放边界；**Q-06 领域 StarMap 全量常驻、域内无未加载块、与游戏 chunk/存档加载解耦**；**Q-07/Q-13 性能后置、先功能**；**Q-08 树方案已详细论述并确认（ADR-009）：树为主设计，A 双视图 `A_set`/`A_tree`，树切候选 + B∩A 合并，`ADDITION` 初始默认 A，R0 BFS 兜底/校验**；**Q-09 StarMap 存档与独立群存档分离、群存档含 B 类型**；**Q-10 漏气/质量指数暂不实现、只保留存储冗余**；Q-11 默认 GroupId/按位置查询；**Q-12 存档体积后置、先功能**。以下只列仍需产品/部署/后续确认的事项；已答复项不再重复询问。

| 编号 | 问题 | 04 当前默认 | 影响 |
|---|---|---|---|
| P-01 | 玩家操作后未收敛时玩法怎么办？允许等待多久？允许把“上次结论”继续用于门禁吗？ | 默认不把旧 SEALED 当 current；`Pending`/`Unavailable` 时保守拒绝/延迟；临界门禁可 `awaitCurrent`（off-main）等收敛；是否允许“上次结果”**需产品确认**（建议不允许用于气密门禁，仅 UI 可显示 last verified，且明确非当前）。**性能目标后置，但正确性/freshness 语义不变。** | 决定 UI/门禁/超时/降级；影响可用性与安全 |
| P-02 | **整域加载/恢复**：初始/恢复时如何加载整个 domain、是否允许后台自动整域加载/生成策略？ | **已确认方向（Q-06）**：域内没有未加载块/未加载格；StarMap 整域常驻；加载/恢复时整域读齐、校验后才 `RUNNING`，期间 `Pending`。默认不擅自生成新地形；若整域数据只能靠读取/加载游戏世界取得，适配层后台做**整域**加载/读取（`gen=false` 默认，是否允许生成由产品定）。**游戏 chunk 加载/卸载不触发 PENDING/重建**；只有整域初始化/恢复/重建/同步缺口/fence/故障才 PENDING（ADR-008） | 影响初始加载时长/资源、生成副作用、部署可行性；**不再是“未加载→UNKNOWN”问题** |
| P-03 | 部署能否提供**不依赖游戏 chunk 加载**的权威整域完整二值基线，并用同步机制覆盖所有实际写入？ | 默认要求 L1 能力 + 同步；不能则无 current 基线：只能事件-only best-effort、`Pending`/不可用或显式降级为不做门禁的展示。**“整域加载/同步能力”是部署属性，不是按 chunk 的覆盖开关或查询时三值开关** | 决定能否有 hard 门禁保证；最高影响之一 |
| P-04 | 是否要求跨 domain/跨 sector 建筑判定？ | Q-05 已确认：**单个 1024³ 探测窗口、开放边界**；多 sector/跨 domain 建筑首版不支持；多 domain 作为后续可选、各自独立 engine、不合并群；跨边界建筑不 SEALED；需要时扩大逻辑 domain/单 owner | 决定 domain 配置/扩展路线/是否需更复杂分区 |
| P-05 | 世界窗口/原点/世界高度与 1024 逻辑窗口的配置；实际世界高度/是否负 Y；是否多维度？ | 逻辑 domain + 可配置 worldOrigin（如 overworld `(0,-64,0)`）；单 domain 一个 1024³ 窗口；多世界独立 engine；世界高度 >1024 或跨 domain 需调整；真实世界高度之外的域内格按开放 PASSABLE 处理（不是第三类） | 坐标映射/domain 规划；Q-05 |
| P-06 | 尚未建成的服务器存储层能否提供权威提交后 delta、**独立于 chunk 加载的整域完整二值基线**、一致快照、durable token/sequence、同步/失效信号？是否允许改世界写路径？ | 04 把 L1 + 同步作为目标架构与 hard 保证前提；若不能，只能事件-only best-effort + 对账，且没有整域完整基线就没有 current；sound 门禁受限 | **最高影响之一**：决定能否有 hard SEALED 保证 |
| P-07 | 如果只能用 Paper 事件（无提交层 hook），接受 best-effort 吗？门禁是否可等待对账/关闭？ | 默认不把事件-only 的 SEALED 当门禁依据；需对账、整域完整基线、必要产品降级；若产品接受风险需显式声明。**事件-only 不能把未同步/未对账区域当 UNKNOWN 局部可判定**；chunk 生命周期不是就绪/基线信号 | 影响能否在纯插件环境落地 |
| P-08 | 是否接受 `PENDING`/不可用为全 domain 门控？是否需要按区域/按群细化 pending？ | 用户已接受“先加载整个 domain 再判断”；MVP 整域门控（简单、保守）；整域 1024³ 常驻；按区域/按群 pending 需独立一致性与整域完整基线证明，不得退化为逐格 UNKNOWN 后继续发布。**chunk 流不再使整域 PENDING** | 连续建造/同步缺口/整域重建下可用性体验 |
| P-09 | **（Q-07/Q-13 后置）** 整域加载/重建较慢时的产品预期与降级：可接受多久 `Pending`？是否允许仅历史展示？ | 默认 `Pending`/`Unavailable`，不发布部分基线/不返回旧 SEALED；可展示“加载/重建中/上次已验证（非当前）”；**20 ms 等性能门槛不作为当前功能阶段阻塞条件**，后续测量/优化；旧“全 domain 无 UNKNOWN 才能 SEALED”已随 UNKNOWN 废止 | 可用性 vs 保守度；产品/运维 SLA（后续） |
| P-10 | policy 策略/状态映射由谁维护、何时升级？升级是否允许停机重建？ | **Q-04 已确认默认：PASSABLE 仅空气（air/cave_air/void_air）；水/岩浆/玻璃/树叶/冰/半砖/楼梯/栅栏/门/活板门/火/植物/火把/传送门/未识别全部 BARRIER**。策略可整体配置但改变列表=policyHash 变化→整域重建/重分类；升级期间 Pending/不可用；默认 BARRIER 可能把模组空气当墙；`unmapped_state_total` 诊断 | policy 生命周期/维护窗口/升级体验；不再等 Q-04 |
| P-11 | 世界存档/回滚/备份恢复语义；是否允许 warm-load 加速；**StarMap 存档与群存档的独立持久化**；旧 v1 `.sbm` 如何处置？ | 世界权威；**`.sbm` v2 仅 StarMap（二值存在性/Column/摘要 + 绑定），不含 B 类型/A/B/朝向 `armDir`/`A_tree`/群；独立群存档（外置 DB/其他数据形式，按群 A 每项 `(坐标, armDir)`+根锚、B 每项 `(坐标, 类型)` 必有）按 ADR-007/ADR-009 单独存储/校验/恢复，不是 `.sbm` sidecar**；warm-load 需 durable/policy/mapping/format 匹配；v1 三值归档不可作为当前基线；群存档缺失/缺类型/错 `armDir`/根锚不阻止 StarMap 判定，但加载需重建 `A_set`/`A_tree` 并校验，不以旧群存档报 SEALED；需补齐/重建 | 启动/恢复/持久化设计；群存档 schema/DB 选型（07 §2 待后续）；旧数据迁移 |
| P-12 | 是否允许为整域初始加载/恢复使用 chunk ticket、加载范围/配额；是否允许生成新 chunk？ | 默认不自动生成；仅在整域数据只能经游戏读取时，由适配层在后台做**整域**读取/加载（`gen=false` 默认、配额/防刷）；整域校验完成才 `RUNNING`；失败/超时/无法取得 → `Pending`/不可用。**运行期判定不触发 chunk 加载**（StarMap 已常驻）；chunk ticket/加载范围不影响运行期就绪 | 服务器性能/生成副作用/初始加载体验 |
| P-13 | 快照/群 ID 是否需要跨 revision 稳定（门锁绑定房间）？ | **Q-11 已确认默认**：不需要稳定 ID（按位置查询；GroupId 仅快照/存档内诊断，不保证跨 revision 稳定）；07 Q-11 | 若未来需要稳定 ID 另设计生命周期事件 |
| P-14 | 告警/降级 SLA：多久 `Pending`/不可用可接受？多久无结果要告警/回退？是否允许“无完整基线时仅展示/关闭门禁”？**漏气/质量指数是否要做？** | 不编造数字；需产品/运维按场景定；默认保守；降级模式必须显式声明且不得再声称 SEALED 门禁。**Q-10：漏气/外壳质量指数暂不实现、不定义公式/应用；仅在群存档保留 B 类型等冗余** | 运维可用性目标；质量指数未来需求 |
| P-15 | **群存档的具体持久化形态/数据库/schema、事务/备份/恢复、版本迁移**（ADR-007/ADR-009 只定职责与字段） | 默认：独立外置 DB 或其他数据形式；每群必须含 **A 每项 `(坐标, armDir)`、根 A+B 锚点、B 每项 `(坐标, 类型)`**、domain/world/epoch/revision/policy/mapping 绑定/校验；**不要求持久化 `A_set` 位图**；加载由 A 坐标重建 `A_set`、由 `armDir`+根锚重建 `A_tree` 并校验；具体技术选型与事务/备份方案待后续实现（03 给逻辑 schema，非冻结 DDL）；不放进 `.sbm`、不作为 sidecar | 影响实现/运维/恢复流程；后续与用户/lead 定 |
| P-16 | **树方案的实现/调参项（ADR-009 §10；Q-08 已确认）** | **已确认**：树为主结构；A 双视图 `A_set`（自适应集合/位图）+ `A_tree`（`armDir`+根锚）；树切候选 + B∩A 合并；逐边 reroot；新树先建后并；`(坐标, armDir)`+根锚入群存档；R0 BFS 兜底/校验；`SPLIT_GATE→A`、`ADDITION→A` 初始默认。**未定/后置**：A_set 分块/小群表示与阈值；ETT/implicit treap 是否第一版；批量删除阈值/回退策略；接触端点启发式；A_tree 是否显式存 parent/children（最小版只存 `armDir`+根锚）；群存档 DB/schema；性能/基准（Q12/Q13 后置） | 影响实现/调参/性能，不是待用户确认；不设 20 ms/体积门槛 |


### 10.2 必须 benchmark / 实验验证的假设（不编造数值）

> **按用户 Q-07/Q-12/Q-13：以下均为功能完成后的测量/优化计划，不是当前功能阶段的阻塞验收门槛。** 保留以指导后续基准；当前先实现并保证功能/正确性。

| 编号 | 假设/待测问题 | 为什么关键 | 建议测量/决策 |
|---|---|---|---|
| H1 | 主线程封批/`submit` 的 O(k) 成本（含 state id 查找、列表拷贝、队列入队、receipt）在目标 tick 预算内；p99/p99.9 与长尾 | “不卡 tick”硬约束；k 上限与批策略 | 固定场景的不同 k（1、10、100、1k、10k、更大）+ 停顿注入（worker 暂停/GC）；不含算法/基线构建；定 k 上限/超限转 resync |
| H2 | 队列容量/内存预算与常见突发（爆炸/WorldEdit/同步突发）匹配；fence 触发频率 | 过载会转 PENDING/整域完整基线重建，影响可用性 | 压测不同容量/批大小/到达率；测 queue high-water、fence/resync 次数、pending 时长；找拐点 |
| H3 | **（Q-07/Q-13 后置，非当前门槛）** 200 跨度典型单块编辑（05 W03–W08）的端到端 `convergence` 是否达到用户期望（<20 ms 为后续候选目标，非承诺）；各阶段分解 | 后续优化/并行决策；当前先功能 | 后续 05 场景 + 预热；测 convergence p50/p99/p99.9、queue_delay、各 worker 阶段；不达标的优化条件按 05 |
| H4 | 候选集合 `Cand` 的实际上界与受影响集合计算成本（最坏 3070；A/B/群/判定重算；**整组 B 运算与整组接触扫描**，不是逐块 B）；大群/多群/全空/稠密场景 | 决定单写者吞吐、是否需要并行/新结构 | 最坏几何（长射线、巨型空腔、500+ 隔间、棋盘/随机）；profile；看是否需分阶段优化（03/05 第四轮）；不沿用旧“逐块 B/LEAK 重算”口径 |
| H5 | COW 快照构建/发布成本与内存保留（旧快照被读者持有、群视图/B 列表大小）；完整基线 staging/构建态峰值内存 | 影响尾延迟、GC、内存与 snapshot 发布 | 不同读者 pin 时长/旧快照保留；测发布耗时、分配速率、GC、内存；决定 copy/共享/refcount 策略；基线构建峰值单独报告 |
| H6 | 运行期 `BlockStateView` 类型视图的查询成本/内存/缺失率；B 元数据构建成本；**独立群存档**按群读写 A `(坐标, armDir)`+根锚、B `(坐标, 类型)`/每 B 格类型、校验、加载重建 `A_set`/`A_tree`、缺类型/错朝向补齐的成本 | 类型视图在 B 每次刷新时用；持久化 B 类型与 A 朝向归群存档（ADR-007/ADR-009）；缺失只影响运行期 type/群存档完整性 | 测类型视图命中/开销、B 内嵌/缓存；独立群存档写入/读取/校验/补齐成本；确保不影响二值判定；缺 type 不应导致 UNKNOWN/阻塞 SEALED；不能把运行期 `Classified` 写入群存档后声称完成 |
| H7 | **整域**完整基线加载/重建（1024³ 权威整域读取/加载 + 二值 StarMap + A/B/群/判定 + verify）的时间与资源；PENDING 持续时长 | 启动/恢复/过载/策略切换体验；是否必须做 checkpoint/warm-load；整域常驻的内存成本 | 05 W01/W02/W03/全图；测 wall-clock、页/批吞吐、staging/内存峰值；决定 F vs C 路线与整域加载预算；不得用旧三值 W13 代替 |
| H8 | 若整域数据只能经游戏读取：Paper `ChunkSnapshot` 捕获/遍历成本、`getChunkAtAsync` 延迟/回调线程、`getChunkAtAsyncUrgently` 签名/可用性；整域加载 staging 的读取/暂存成本 | 决定整域初始加载/恢复是否可行、是否卡主线程；**运行期游戏 chunk 生命周期不参与判定** | 目标 Paper 版本实测（chunk 大小/高度/区域大小）；测主线程捕获耗时、后台遍历、加载排队；不满足 → 优先用权威存储/整域基线，仍不行则 Pending/不可用 |
| H9 | 事件-only 对账窗口与漏报率：周期扫描/候选重读能否发现常见机制；窗口内旧 SEALED 风险；同步无法覆盖实际变动时的失效行为 | 若只能用 Paper，决定能否门禁/需什么限制 | 实现测试矩阵逐机制注入；测对账差异发现时间/漏报；验证“同步缺口/无法维持整域完整基线 → reportGap/invalidateBaseline → PENDING”；结论：不把事件-only 当 hard 保证（预期） |
| H10 | 权威提交层 hook 的可行性/开销（自有服务端或 fork；`LevelChunk#setBlockState` 等内部点）：对世界 tick 的影响、版本迁移成本；完整基线/覆盖信号的实现成本 | L1 是 hard 保证前提；若不可行需改方案 | 原型/实测写路径 hook 开销、覆盖矩阵、版本差异；评估维护风险（本题服务器未建 → 设计接口优先） |
| H11 | 持久化：`.sbm` **v2**（仅 StarMap）写/读、v1 拒绝/重建路径、**独立群存档** A `(坐标, armDir)`+根锚 / B `(坐标, 类型)` round-trip/校验/缺类型或错朝向补齐/加载重建 `A_set`/`A_tree`/迁移、checkpoint+journal fsync、warm-load 校验/对账、崩溃注入恢复时间 | 启动/恢复/运维；journal 是否值得；两种存档独立性的验证 | 测 v2 checkpoint/journal 与群存档读写耗时、大小、不同 fsync；崩溃注入（kill/截断/世界回滚/v1 归档/校验失败/群存档缺类型）验证恢复正确性与时长；决定 C 是否上线 |
| H12 | 不同硬件/世界高度/世界规模下主线程/worker/GC 尾延迟；内存预算（queue/snapshot/运行期类型视图/群存档缓冲/staging/整域常驻 StarMap/缓存） | 05 基线机非目标硬件；不可跨机承诺 | 记录环境；同场景多机；内存账本实测；避免把开发机结果当部署承诺；性能/体积后置（Q-07/Q-12/Q-13） |
| H13 | 多 domain 并行与单 domain 内只读并行/完整基线分片并行：收益/一致性/复杂度的拐点 | 决定何时扩展并行（§6.7） | 先单写者；再对比多 engine/只读分片/未来分区；测吞吐/尾延迟/CPU；只有证据支持才做 |
| H14 | `awaitCurrent` 等待/通知、观测轮询、查询负载对收敛测量与尾延迟的影响 | 05 定义 `t_visible` 是独立观测者；等待策略影响体验 | 测不同等待/轮询频率/并发查询下的延迟/吞吐；避免把观测开销算进或漏算；报告口径 |
| H15 | 批量/事务 fence 与分片协议（大编辑/WorldEdit）的可用性/内存/延迟 | 大编辑是用户常见操作；不能卡/不能假 SEALED | 模拟大编辑流式/事务 fence/整段完整基线 resync 三种；测 PENDING 时长、内存、队列；决定 MVP 的大操作策略 |
| H16 | **整域**完整基线的加载/切换：分片并行读取/暂存、若只能经游戏读取时的整域 staging、原子安装耗时、失败/取消释放、重建期间 `Pending` 比例 | 领域常驻后整域就绪成为发布前提；决定启动/重载/策略切换体验与内存预算 | 模拟整域加载（存储读取/回放/整域读取）；测加载耗时、峰值内存、原子安装窗口、PENDING 时长、失败重试；验证任何时刻都不发布部分基线；**chunk 生命周期不参与** |
| H17 | **树驱动群维护成本（Q-08/ADR-009；后置）**：A_set 自适应表示（分块位图 vs 有序坐标集/小集合）与六向 shift/union/diff/∩ 成本；单格/批量树切、候选数、reroot 路径（直/拐/3D）长度、B∩A 接触轮数、整组 B 次数；高频假分裂→合并修复；ETT/implicit treap 是否值得（子树枚举/移动成本）；与 R0 BFS oracle 差分 | 决定 A_set 表示/阈值、ETT 是否第一版、批量回退阈值、接触端点启发式；树方案以高频分裂尝试为前提，不能假设分裂次数少 | 后续 [05](05-performance-and-validation.md) §5.12 / 03 基准：不同群规模/树形/批量大小/删除比例/接触拓扑；测切/并/reroot/整组 B/分配/内存；无实测前不选型、不报数字；不作为当前功能门槛 |

**不做的事**：不写“保证 20 ms”；不写“吞吐 X 万格/秒”“p99 = Y ms”“内存 = Z MB”等未经测量的数值；不拿小图/单线程/未预热/单次数据外推。所有数字由 05 的基准与目标机产生，并区分“用户目标 / 工程建议 / 实测”。**当前功能阶段不以 20 ms/吞吐/冷热内存/存档体积作为阻塞门槛（用户 Q-07/Q-12/Q-13）；漏气/质量指数不实现、不定义公式（Q-10）。** 旧三值/260 MiB 三值最坏值/LEAK 计数等不再作为本设计的预算或验收口径（内存/压缩按 02 本轮重算）。

### 10.3 未决风险与需要回退设计的问题

1. **A2、整域基线与同步的可实现性（最大风险）**：未来服务器能否提供覆盖所有写路径的提交层 delta，**并且**提供**不依赖游戏 chunk 加载**的权威整域完整二值基线及同步/完整性信号？若不能，就没有可发布的 current 基线：只能事件-only best-effort、`Pending`/不可用或仅展示；需要产品接受降级或改服务器设计。领域常驻把缺口从“逐格 UNKNOWN”变成“整域不就绪 + 同步缺口”，不会自动消失。
2. **整域 PENDING 的可用性**：current 只来自整域常驻完整基线；整域初始加载、重载、策略切换、同步缺口/失效、fence/resync 等会使整个 domain `Pending`/不可用。**游戏 chunk 加载/卸载不再触发 PENDING**（ADR-008）；连续大编辑若造成同步缺口/fence，仍可能使玩家看到“校验中”。后续需测量 PENDING 比例与重建频率；必要时投入 L1 同步/整域加载能力/优化构建/调整产品范围，而不是退回逐格 UNKNOWN。
3. **全量重建/启动时间**：1024³ 读取/构建可能很长；若 warm-load 需要 durable 对齐而世界存储不能提供 token/sequence，则每次重启完整重建；需测 05 W01/W02 并设计 v2 checkpoint+journal。
4. **单写者吞吐**：若 200 跨度典型增量/大群场景达不到目标，需按 05 决定优化/并行/放弃条件；不能为速度牺牲 sound；二值删 UNKNOWN/LEAK 分支与整体 B 的结构性收益需实测，不得预先当性能结论。
5. **整域加载/构建成本**：整域读取/加载可能带来显著暂存内存/读取开销；若只能经游戏读取，事件-only 下捕获整域数据可能本身卡主线程；必须替代/优化（权威存储基线/异步整域读取/分片并行）。性能后置；若加载慢到不可用，是部署/产品问题，不应把 UNKNOWN 带回正式计算，也不应把 chunk 未加载当 StarMap 未就绪。
6. **状态映射/policy 维护**：**Q-04 已确认默认 air-only PASSABLE**：水/岩浆/玻璃/树叶/冰/半砖/楼梯/栅栏/门/活板门/火/植物/火把/传送门等全部 BARRIER；未映射/未识别默认 BARRIER 可能把模组空气当墙（二值取舍）；策略可整体配置但变更需整域重建；`unmapped_state_total` 需运维关注。**不再有“未映射→UNKNOWN”的保守回退，也没有“水/岩浆/玻璃/门默认可通行”的旧示例。**
7. **跨 domain/跨 y=0**：需要配置世界窗口/domain 使建筑完整落入；配置错误会让建筑“不气密/超出范围”；需要在 UI/管理员侧提示，避免用户误以为算法错。
8. **Folia/多区域线程/其他服务端**：本设计只覆盖单提交序列；多线程写世界的排序/批语义/同步完整性未解决，需单独立项。无法观测的实际写入/同步缺口必须导致 `reportGap`/基线失效，而不是逐格 UNKNOWN；也不是把 chunk 未加载当未就绪。
9. **重复/乱序/幂等**：骨架无 batchId，严格模式可能把重复上报变成 resync；若适配层不可靠/网络化，需要下一轮 batchId/tag 设计；当前应把适配层做好序列化；缺 type 时精确 stateId 重复检测有限，依赖 A1/A2。
10. **`SealSnapshot` epoch/policy 字段**：若下一轮不加，集成层必须严格核对 engine 身份/epoch/policy；只在 Revision 上比较不足以防跨世界混淆（尤其重启后 revision 从 0 重来）。建议最小新增三字段（§9.2）。
11. **`PENDING`/`Unavailable` 与 `SealState` 的 API 边界**：04 明确 `SealState` 仅 `SEALED/OPEN`，`Pending`/`Unavailable` 是查询结果，不写入快照；骨架 Javadoc/旧代码若保留“PENDING/UNKNOWN 在群状态里”需下一轮清理，避免实现者混用。调用方必须适配三分结果（`Current`/`Pending`/`Unavailable`），不存在 `verdict=UNKNOWN` 可兼容。
12. **文档/实现迁移未闭环**：02（`.sbm` v2 仅 StarMap）、03（树驱动/二值群算法/独立群存档 schema，已按 ADR-009 重写）、05（二值验证/基准，性能后置）已按各自本轮修订（以最终文本为准）；**参考实现/现有测试仍为旧三值，尚未迁移**；群存档/整域常驻/A 双视图/树驱动分裂合并也未实现。任何仍以 `UNKNOWN`、`unknownMask`、`LEAK/UNRESOLVED`、S6/T13、W13 unknown→known、逐块 B、`.sbt`/B sidecar、chunk 加载/卸载就绪/基线切换为现行门禁，或仍以“树仅可选/懒索引、树不决定分裂、树切候选须被 split gate 否决、Q-08 待详述/草案、`ADDITION` 初始默认 B、R0 多源 BFS 为唯一主分裂叙述”为现行表述的文档/代码/测试均视为未完成迁移（ADR-009 取代）；迁移前不得以旧测试通过声称新语义验收。
13. **v1 三值归档/旧数据的兼容性**：`.sbm` v1 不能作为当前基线加载；只能从权威世界重建/重分类后写 v2。若无法访问权威世界/提交日志，旧归档中的 UNKNOWN 不能被“猜”成 PASSABLE/BARRIER 以生成完整基线；此时只能不可用或回到未迁移的旧版本（不属于本设计）。产品需明确旧归档处置/重建窗口。
14. **整域加载/原子安装与失败回滚**：Builder/worker 失败、OOM、取消时，旧 `PublishedState` 仍是历史但绝不能重新 current；staging 必须整体丢弃/释放。若整域加载窗口长或频繁失败，可用性受损；需要告警/受控重建（§8.8）与后续性能优化。不得为缩短 PENDING 发布部分结果。
15. **群存档持久化落地（ADR-007/ADR-009）**：具体外置 DB/数据形式、schema/事务/备份/恢复/迁移、B 类型 mapping 升级、缺类型补齐、A `(坐标, armDir)`+根锚的写入/校验、加载重建 `A_set`/`A_tree`、与 StarMap revision/epoch 对齐尚未实现；当前 03 给逻辑 schema，04 给持久化边界；后续实现须保持“独立、按群、A `(坐标, armDir)`+根锚、B `(坐标, 类型)` 必有、非 sidecar”的底线，且不得让群存档拖慢 StarMap 加载/压缩。
16. **性能/体积/质量指数后置（Q-07/Q-10/Q-12/Q-13）**：20 ms、吞吐、整域常驻内存、冷存档体积均未实测，不作当前功能阻塞门槛；漏气/质量指数不实现、不定义公式；本轮不报告任何基准结果。
17. **树方案实现/调参（Q-08 已确认，ADR-009；非待确认）**：A_set 自适应表示/阈值、ETT/implicit treap 是否第一版、批量删除阈值/回退策略、接触端点启发式、A_tree 是否显式存 parent/children（最小版只存 `armDir`+根锚）、群存档 DB/schema 均待实现/基准；树方案在高频分裂尝试下的成本（A_set 更新、切/并/reroot、B∩A 接触）是后续优化重点；若实现/测试发现树方案在特定场景不可行，保留精确 R0 BFS 作为兜底；不设 20 ms/体积门槛。
18. **A 双视图/树数据损坏或不一致**：`A_set` 与 `A_tree` 可能因实现 bug/加载坏群存档而不一致；必须 fail-closed（不发布、按集合成员重建树或回退精确 BFS/整域重建），不能以“树只是索引”继续发布错误结论；测试注入见 CI-27/CI-29；`A_set`/`A_tree` 修复/重建失败不得退化为 `UNKNOWN` 或错误 SEALED。

---

## 11. 一页式验收清单（给下一轮实现/测试）

> 用户 Q-07/Q-12/Q-13 已把性能/体积后置：下列**功能/正确性/一致性**条目是当前阶段验收重点；标注“后续测量”的性能项不属于当前阻塞门槛。Q-08 树方案已确认（ADR-009）；树/朝向/A 双视图/群存档 `(坐标, armDir)` 条目纳入当前功能验收范围；A_set 表示/阈值、ETT、批量/接触启发式与基准仍后置。

**架构与主线程**
- [ ] core 运行时零 Minecraft/Bukkit/Paper 类型依赖；可用合成/回放驱动完整流程。
- [ ] 主线程路径只有 O(k) 拷贝 + 非阻塞 `submit`；无 Column/群/树切/reroot/B∩A 合并/BFS（含兜底）/策略分类/压缩/IO/等待/整域加载；停顿注入下不阻塞（性能阈值后置，结构要求保留）。
- [ ] 主线程指标与后台端到端 `convergence` 分开（后续测量）；不把入队时间当算法时间。
- [ ] `Overloaded`/`reportGap`/`invalidateBaseline` 后：不跳缺口应用后续 batch；`accepted > applied`；查询 `Pending`；整域完整基线 resync 完成后恢复；无逐格 UNKNOWN 替代路径。

**一致性与发布**
- [ ] `PublishedState` 单原子发布；StarMap 与 SealSnapshot 同 revision/epoch/policy；读者不读 `StarMapStore`；无混读；发布态必然来自**整域常驻的完整二值 domain 基线**（无 partial published state、域内无未加载格）。
- [ ] 快照不可变/COW；旧快照安全可读；失败不污染旧快照且不被当 fresh；staging 失败整体丢弃。
- [ ] `appliedRevision == snapshot.revision`；revision 连续、无跳号；fence 占位；resync 后 revision ≥ fence（不倒退）。
- [ ] 批：first-before/last-after；内序无关；中间态不可见；旧值/分类失配/重复 → 严格 fail-closed；回滚=新批；重启=新 epoch；非 RUNNING 不接受普通 delta。
- [ ] 快照内群状态只 `SEALED/OPEN`；`PENDING` 仅查询层；`SEALED ⇔ B 全 BARRIER`；`passableBoundaryCount>0 ⇔ OPEN`；无 `LEAK/UNRESOLVED/UNKNOWN` 计数/状态/`BoundaryCell.Unknown`；点查询按 §6.4。
- [ ] fresh gate：epoch/policy/status/accepted==applied/无 resync/整域完整基线；旧快照 SEALED 在 pending/failed/重建时绝不 current；`awaitCurrent` 超时 `Pending`；`snapshotOnly` 永不门禁。
- [ ] 查询结果为三分：`Current(SEALED/OPEN)` / `Pending` / `Unavailable`；没有 `UNKNOWN` verdict，没有把 `PENDING` 写入快照群状态。

**领域常驻、基线就绪、接入与恢复**
- [ ] **领域 StarMap 全量常驻**：`RUNNING` 时 W 内每格有 BARRIER/PASSABLE，域内无未加载块/未加载格；`STARTING`/`REBUILDING`/`RESYNCING` 整域未就绪 → `Pending`/`Unavailable`；不产生未知页/未知格；raw 默认 `ALL_BARRIER` 不被当作完整基线发布 SEALED。
- [ ] **游戏 chunk 加载/populate/卸载不改变 StarMap 常驻/就绪/分类/判定**：不标 known、不置 UNKNOWN、不卸载/失效 StarMap、不占 revision、不触发 PENDING/基线切换/epoch 切换；freshness 满足时 chunk 卸载后仍 `Current`；`ChunkLoadEvent`/`ChunkPopulateEvent`/`ChunkUnloadEvent` 仅同步/对账提示（ADR-008；CI-09/CI-10）。
- [ ] 整域初始加载/恢复/整域重载/策略切换：整域读取/加载齐、校验通过后才 `RUNNING`；无逐格 unknown→known；不发布部分基线；PENDING 只来自整域加载/重建/同步缺口/fence/故障。
- [ ] 同步机制把实际世界变动送入 StarMap；同步延迟/积压是更新滞后；同步缺口/失效 → `reportGap`/`invalidateBaseline` → 整域 resync；**不把 chunk 未加载/卸载当未加载/失效**。
- [ ] 整域加载/切换/失效/重建占用有序控制路径/revision；不覆盖更新的 delta、不吞同区间 delta；失败 fail-closed，不发布部分基线；`Pending`/不可用期间无 Current(SEALED)。
- [ ] 事件-only 明确标注 best-effort；事件映射/对账矩阵覆盖 §7.1 机制；提交层 delta + 整域基线 + 同步 SPI 设计完备；无法建立/维持整域完整基线时不得发布 SEALED。
- [ ] state id/policy 版本绑定；**默认 `SealPolicy` = air-only PASSABLE（air/cave_air/void_air）；水/岩浆/玻璃/树叶/冰/半砖/楼梯/栅栏/门/活板门/火/植物/火把/传送门/未识别全部 BARRIER；未列出/未映射默认 BARRIER**；policy/mapping 变更整域重建；state schema 升级不沿用旧 id；未映射状态默认 BARRIER 并计数（CI-22）。
- [ ] 世界窗口/高度/维度/越界/贴边语义按 §7.5；`DomainKey`/epoch 校验；`.sbm` v2 warm-load 必要条件（不含 B 类型）；v1 三值归档拒绝为当前基线/只能重建；不确定→整域重建；`.sbm` 从不直接 fresh。
- [ ] 失败矩阵（worker 异常/OOM/损坏/verify 失败/持久化失败/事件漏报/同步缺口/整域基线不可得/群存档缺失缺类型）均有测试，证明不误报 SEALED。

**两种存档独立（ADR-007 / Q-09）**
- [ ] **StarMap 存档 `.sbm` v2 只承载二值存在性/Column/摘要/绑定**：不含 A/B 集合、A 朝向/`armDir`、`A_set`/`A_tree`、B 类型、群树/锚点；**无 `.sbt`/B 类型 sidecar/可选 B 类型表/群记录附件**；round-trip 不测试 B 类型/A 朝向（CI-16）。
- [ ] **独立群存档**（外置 DB/其他数据形式，独立于 StarMap 与游戏存档；不是 `.sbm` sidecar）：按群往返 **A 每项 `(坐标, armDir)`**、**根 A 与 B 锚点**、B 每项 `(坐标, 方块类型)`（必有）、群标识与 domain/world/epoch/revision/policy/mapping 绑定/校验；**不要求持久化 `A_set` 位图**；加载由坐标重建 `A_set`、由 `armDir`+根锚重建 `A_tree` 并校验（CI-21/CI-29）。
- [ ] 群存档缺任一 B 类型 = 不完整：从运行期 `BlockStateView`/世界镜像补齐后重写，或重建；不把运行期 `Classified` 持久化为“完整”；缺/错 `armDir`、非法根锚/多根/环 → 拒绝或重建 `A_set`/`A_tree`；旧群存档与当前 StarMap 不一致/绑定不符 → 不以旧群存档报 SEALED；A/B/`A_set`/`A_tree` 按当前 StarMap 重算/重建（合法树）。
- [ ] 群存档与 StarMap 存档可分别加载/恢复/迁移/校验；StarMap 加载与二值判定不依赖群存档；群存档不拖慢 StarMap 加载/压缩；运行期 `BlockStateView` 仅类型来源、不是持久化 sidecar；无 `BoundaryCell.Unknown`。
- [ ] 群存档具体 DB/schema/事务/备份/恢复由后续实现/用户确认（P-15）；A 朝向/树表示已由 ADR-009 冻结为 `(坐标, armDir)` + 根 A/B 锚点、`A_set`/`A_tree` 双视图，A 朝向/根锚写入群存档；A_set 表示/阈值、ETT 是否第一版、批量/接触阈值仍属实现调参（P-16）。

**树驱动群维护（ADR-009 / Q-08）**
- [ ] 树为主结构：每个 A 格有 `armDir∈D6`（活塞臂朝向）；稳定群恰一根（根 `target`=B 锚点），其余 A `target`=同群父 A；沿 `target` 到根→B、无环；`children` 由六邻格+`armDir` 现算（不要求第二份坐标列表/parent/children 数组）；树不决定 SEALED/OPEN。
- [ ] A 双视图：`A_set`（成员集合/自适应表示；六向 shift/并集/差集/交/计数）与 `A_tree`（朝向/根/锚；切枝/reroot/合并）是同一 A 的两个索引；同批/同发布事务原子更新；`keys(A_tree)==bits(A_set)`；`B_G` 只由 `A_set` 整组推导（`B_set` 可选缓存）；B∩A 接触走集合视图，reroot 走树视图；`A_set`/`A_tree` 不是 StarMap/`.sbm` 内容。
- [ ] 分裂触发：全部 `ΔA−`（含破壳影列失封）逐格检查 `y→x` 子节点被切；有子节点即触发尝试（即使图连通）；叶被删不触发；根被删 → 各子节点成为候选根；假分裂由 B∩A 合并修复；一次批量树切处理整个 `D_G`，不逐格 fixpoint；超阈值回退精确重建/全量校验。
- [ ] 合并/reroot：B∩A 接触任取相邻 `(x,y)`；`armDir'(v_i)=−armDir(v_{i+1})`（旧子节点朝向反向，非自身取反）、`armDir'(y)` 指向 `x`；直段/单拐角/连续拐角/3D 路径；旧根旧锚丢弃、路径外不变；多群接触闭包到无接触；无接触才是独立群。
- [ ] 新 A：先成新树/候选群（根/朝向/锚合法；锚可指旧 A）→ 整组 B → B∩A 无接触则独立、有接触则合并；无“扩大到旧群”独立语义/分支；若新增 A 占用旧根锚（`target(root)∈A`）→ 合并后重定根/重建树修复，不得带环/根 target∈A 发布。
- [ ] 一致性与回退：两视图/树不一致、候选不合法或批量超阈值 → 不发布；以集合成员为准重建树，或回退精确 R0 BFS/整域重建；`Pending`/`Unavailable`，绝不 `UNKNOWN`/错误 SEALED；不回退三值/UNKNOWN。
- [ ] 路由：`SPLIT_GATE→A`、`ADDITION→A` 初始默认；路径 B 对 `local/bulk/mixed/rebuild` 仍可行/可强制；A/B 两路径 `A_set`/分区/B/判定/计数一致（`A_tree` 合法即可，不逐位比 `armDir`）；`MergeRouteProfile` 按整次操作实测选择；旧 R0 BFS 仅兜底/校验/oracle；无实测不称最优。
- [ ] 群存档：A 每项 `(坐标, armDir)`、根 A+B 锚点、B 每项 `(坐标, 类型)` 必有；不要求持久化 `A_set` 位图；加载由 A 坐标重建 `A_set`、由 `armDir`+根锚重建 `A_tree` 并校验；缺/错/不一致 → 拒绝或重建/补齐，不以旧群存档报 SEALED；`.sbm` 无 `armDir`/`A_tree`/群数据（CI-29）。
- [ ] A_set 自适应表示/阈值、ETT/implicit treap 是否第一版、批量阈值、接触启发式、群存档 DB/schema 属实现/调参/后续（P-16）；不设 20 ms/体积/内存门槛（Q-07/Q-10/Q-12/Q-13）；不编造基准。

**并发扩展与运维**
- [ ] 单 domain 单写者；多 domain 独立并行；无跨 domain 群/快照/全局 revision 假设；开放边界下跨 domain 不误报 SEALED（单测证明）；越界 `OUT_OF_DOMAIN`。
- [ ] 只读并行/分片构建仅在不相交且单写者合并/校验下使用；输出仍是整域完整基线；无锁跨分区；所有权/术语/双写禁止规则记录在案；扩展有后续 benchmark 门槛。
- [ ] 指标（§8.7）覆盖主线程/队列/worker/端到端/查询/整域加载与失效/同步/对账/持久化/资源；告警不改变 sound 语义；无 UNKNOWN/LEAK 指标残留；chunk 加载/卸载不列为 PENDING 原因/readiness 指标。
- [ ] 所有 04 结论与 00/01/02/03/05/ADR-006/007/008/009 术语一致（二值 `SealClass`/`SealState`、B 全 BARRIER ⇔ SEALED、`passableBoundaryCount>0 ⇔ OPEN`、`PENDING` 仅查询/就绪层、`|Cand| ≤ 3070`、D-18 运行期类型/群存档、D-19 世界窗口、D-25 群存档独立、D-26 领域常驻、D-28/D-29 树驱动/A 双视图/`armDir`、D-20/D-21 路由、整体 B、`.sbm` v2 仅 StarMap、默认 air-only）；待确认项已回链 07。

**旧语义退役与迁移**
- [ ] 全仓库文档/测试中旧 `UNKNOWN` 格/`unknownMask`/UNKNOWN 页/`GOOD/LEAK/UNRESOLVED`/S6/T13/W13 unknown→known/`BoundaryCell.Unknown`/`markUnknown`/`leakBoundaryCount`/`unknownBoundaryCount`/`unresolvedBoundaryCount` 已删除或明确标 retired；不再作为门禁。
- [ ] 退役的 chunk 生命周期语义（chunk 加载→known、卸载→UNKNOWN/StarMap 失效/基线切换/epoch 切换）、`.sbt`/B 类型 sidecar/“可选 B 类型表”/StarMap 存档携带群数据、按未加载区域的覆盖/受信任缓存二选一，均不得再作为门禁/实现依据。
- [ ] 旧表述“树仅可选/懒索引、树不决定分裂、树切候选须被 split gate 否决、`ADDITION` 初始默认 B、Q-08 待详述/草案、R0 多源 BFS 为唯一主分裂叙述”已退役/改写（ADR-009）；旧 03 §6 树草案、旧逐块 B 门禁不再作为依据；树切候选由 B∩A 合并修复，R0 BFS 仅兜底/校验/oracle。
- [ ] 参考实现/现有测试标明 legacy 三值；迁移到二值 StarMap/Column/整体 B/B 二值/二值判定/整域常驻/独立群存档后，按本清单与 05 本轮重新验收；旧测试通过不构成新语义验收。
- [ ] `.sbm` v2 往返/损坏/策略不匹配/v1 拒绝测试（**无 B 类型/无 `armDir`/无 `A_tree` 测试**）；独立群存档 **A `(坐标, armDir)` + 根锚** / B `(坐标, 类型)` 往返、缺类型/错 `armDir`/多根/成环/锚点不匹配/绑定测试、加载重建 `A_set`/`A_tree` 校验（CI-21/CI-29）；warm-load 不直接 fresh；旧 v1 三值归档处置（重建/重写）有明确流程与测试；性能/体积基准只在后续阶段执行与报告。

---

*本文为第一轮设计基线（2026-12-18）；第二、三轮补充；**第四轮（2026-12-19）二值修订**；**本轮用户答复对齐（2026-12-19，Q-01…Q-13）与 Q-08 树方案采纳（ADR-009）**：按 ADR-008 改为领域 StarMap 全量常驻、整域就绪、与游戏 chunk/存档加载解耦（无未加载块；chunk 加载/卸载不触发 UNKNOWN/PENDING/基线切换）；按 ADR-007 分离 StarMap 存档（`.sbm` v2 仅二值存在性/Column，无 B 类型/A 朝向/`A_tree`）与独立群存档（按群 A 每项 `(坐标, armDir)`、根 A+B 锚点、B 每项 `(坐标, 类型)` 必有，非 sidecar；`A_set` 位图不要求持久化）；按 ADR-009 确立树为主结构：A 双视图 `A_set`/`A_tree`、树切候选、B∩A 接触合并 + 逐边 reroot、新树先建后并、`ADDITION` 初始默认 A、R0 多源 BFS 降为兜底/校验/oracle；默认 `SealPolicy` PASSABLE=空气 only（其余全部 BARRIER）；性能/体积/质量指数后置（Q-07/Q-10/Q-12/Q-13），不阻塞当前功能阶段；A_set 表示/阈值、ETT、批量/接触阈值与基准待后续实现/实测。所有性能数值、事件触发覆盖、Paper 线程语义与版本接口均需后续在目标环境实测/核实；A 双视图/树驱动分裂合并/群存档 `(坐标, armDir)` 尚未实现；参考代码/测试仍为旧三值，待迁移。权威来源、引用 URL 与核实等级见 [research/integration-notes.md](research/integration-notes.md)。*
