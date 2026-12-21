# ADR-010 · 无树洪水：1.1 以 16³ 小群分量图取代 A 树

> 状态：**已采纳（用户 1.1 方向 + root 细化，2026-12-21），1.1 实施中；本文是设计决策，不是实测结论。**  
> 本文**取代** [ADR-009](ADR-009-tree-driven-split.md)（A 树/armDir/根锚/树切/reroot/B∩A 合并）与 [ADR-005](ADR-005-dual-merge-paths.md) 的双合并路径；**修订** [ADR-007](ADR-007-group-archive.md) 的群存档字段（不再有朝向/根锚，改为页拓扑 + 可选 B 段）；[ADR-006](ADR-006-binary-whole-set.md) 的二值语义/整体 B 判据与 [ADR-008](ADR-008-resident-domain.md) 的常驻域保持不变。  
> 相关：架构细节 [10](../10-v1.1-architecture.md)、迁移清单 [11](../11-v1.1-migration-and-plan.md)、几何探针 [PAGE_TOPOLOGY.md](../../../benchmark-suite/results/v1.1/PAGE_TOPOLOGY.md)（仓库外 `benchmark-suite/`）、[00](../00-requirements-and-decisions.md)、[01](../01-formal-spec.md)、[03](../03-seal-groups.md)、[04](../04-concurrency-and-integration.md)、[05](../05-performance-and-validation.md)、[IMPLEMENTATION](../../IMPLEMENTATION.md)。

## 背景

1. **1.0 的树代价不可接受**。ADR-009 让每个 A 存 `armDir`，每群一根指向 B 锚点，删格切子树，假分裂靠整组 `B∩A` 接触合并 + 逐边翻转 reroot 修复；根被删时还要整树重建。用户 1.1 明确：树概念（`A_tree`、`armDir`、根/锚、父子树、子树切、根重建、reroot）全部移除，"假分裂开销不可接受"。1.0 实测（独立 JVM，i5-1340P，[IMPLEMENTATION](../../IMPLEMENTATION.md) §2.2/§5）：200³ 壳面破壳（198 格失封、根被删）首轮约 350 ms、热态约 160–170 ms，其中约 140 ms 是 7.7M 格页内 DFS 的全量遍历；baseline 0.79–0.94 s。用户要求 1.1 把性能推到支持的上限、以实测找瓶颈，允许在正确性不变下做空间/时间缓存。
2. **A/群的语义不需要树**：群始终是 A 的 6-连通分量（Q-03）。树只是 1.0 选的分裂/合并索引；它带来的假分裂（删点后树片段 ≠ 真分量）与根锚维护是额外成本。
3. **16³ 页是现成的空间结构**：StarMap/AIndex 已按 16³ 页对齐（`AIndex` 的页局部 dense/稀疏布局）。页内局部 A 分量（"小群分量"）天然给出一个比逐格更粗的图；几何探针（baseline，17 官方 + 4 合成，非引擎性能）显示：官方 17 几何 3,136/3,137 个非空页为单腔（99.968% 页、99.994% A 格），partial 页 1,435 个中 1,434 个单腔（贡献 30.73% A）；200³ 壳 A=7,762,392 的分量图仅 2,197 节点/6,084 边（3,533× 压缩）。但 **dumbbell 有一个 2 分量页：页级节点 BFS 会吞远端房（1,784 格 vs 真实 892 格）**，所以不能用页级图，必须用分量图；合成 3×3 管每页 9 分量、1×1 管 16、薄壁 64，说明阈值 8 与跳过策略必须明确并有退化路径。
4. **B 不应与分裂耦合**：1.0 的候选/合并需要整组 B 或接触，分裂路径被迫读边界。用户 1.1 要求 B 解耦、可延迟：A/群分裂优先；可以先落定拓扑，再决定/计算 OPEN/SEALED；绝不把旧 SEALED 当 Current。

## 决策

### D1 · 删除树，群无根

1. 不再有 `A_tree`、`armDir`、根 `r_G`、B 锚点、`parent`/`children`、子树、子树切、reroot、根重建、页级生成树、`centroidFaceRoot`。
2. 不在分裂路径使用 `B∩A`/`E_cross` 门/整组 B；合并依据是 A–A 6-邻接（同一事实，但无需构造 B）。
3. 群仍是 A 的极大 6-连通分量；群 id 不保证跨 revision 稳定（Q-11）。任何数据结构/存档/API 都不再出现根/锚/朝向字段。

### D2 · 小群（16³ 页）与页内局部分量

1. **小群 = 16×16×16 页**，与 StarMap/`AIndex` 的页同索引、同对齐；不引入新网格或替代页尺寸。
2. **小群分量** = 页内仅走页内 6 邻的 A 连通分量；页拓扑按**页内全部 A**计算、与群无关（分量标签不含 `gid`；干净分量所属群由其中任一格的 `(group, memberIndex)` 推出）。
3. 页状态：`UNBUILT`（无拓扑/脏，懒重建）、`SINGLE`（`k=1`）、`MULTI`（`2≤k≤8`，保留每格标签 + 每分量格列表/大小）、`COMPLEX`（`k≥9`，不保留标签/格列表/节点，只记标志与 A 数）；存档另有 `SKIPPED`（该页全部 A 属 tiny/跳过群）与 `DIRTY`（未维护，懒重建）。**跨页邻接不单独存储**：高级洪水扩展干净分量时从两页标签/格现算，因此失效严格页局部（编辑页 P 不必重标邻页）。**"单腔页"= 页内 A 恰一个局部分量，包含部分/边缘页（1..4095 格）与满页**；不得只对满页启用整页/整分量优化。
4. 页内分量数到 9 即置 `COMPLEX`；后续 A− 使其回落到 ≤8 时重算并恢复 `SINGLE`/`MULTI`。

### D3 · 成员归属与批量填充

1. `AIndex` 每格保留 `(group, memberIndex)`（沿用 1.0 的 16³ dense/稀疏混合布局，删除 `armDir` 位）；群成员表 `LongList` 支持 `O(1)` swap-remove 与 `infoIndex`。合并时只重标被吸收群的格；分裂时重标该分裂群的全部存留格并重建成员表。
2. 页内分量是**与群无关**的局部标签 + 每分量格列表/大小；干净分量整块参与洪水：**洪水访问分量节点时按已存格列表/大小批量并入结果桶/计数，不在搜索过程中逐格写 AIndex**；只有最终分组确定后才做必要的逐格重标。
3. 复杂页/跳过群的格没有可用分量节点；其洪水按格进行（逐格图/BFS）。

### D4 · 跳过（tiny group）

1. **群级启发式**：`|A_G| < TINY_GROUP_CELLS`（**最终默认 `TINY_GROUP_CELLS=512`**，可用 `-Dstarbeam.engine.tinyGroupCells=N` 覆盖；初版为 4096，最终基准后降到 512）→ 跳过群：只存成员位置，不为其维护/使用页拓扑；分裂走**群内逐格 BFS**。
2. 不单列"页跨度 ≤1"判据：`<512` 的群（如 thinwall 每群 27 A）走逐格；box10/net4/sphere9/box16/dumbbell/pipegrid 等 ≥512 的群均走页拓扑/高级洪水（dumbbell 892→MULTI 分量图 `fallback=0, bulk=4`；pipegrid 558→COMPLEX；box16 4,096 走拓扑，A−1 0.033–0.061 ms）。**4k 阈值悬崖**（box16 在 4096 时 A−1 4.89–6.23 ms）由 512 解决；`box8`（512→A−1 后 511）边界未在 probe 中，预计 ~0.1–0.3 ms；root 初始建议中的 `A<4096 或 span≤1` 已被最终实测替代；span/滞回仍可选后置。
3. **跳过之后只能逐格/群内 BFS，绝不退回页级节点图**：dumbbell（2 页，页级 1,784 vs 892）、合成管网（4 页错 16×/9×）、thinwall（1 页错 64×）证明页级会混群；跳过按"群"整体退化，不看页。

### D5 · 分裂 = 移除 → 低层洪水 → 高级洪水（多源，带早停）

1. 批次先应用 **A−**：按旧 `memberIndex` swap-remove 成员、从 `AIndex` 删除、把涉及页标脏。
2. 对需要且失效的页运行**低层（页内）拓扑检测性洪水**：按页内 6 邻重算局部分量/状态（`SINGLE`/`MULTI`/`COMPLEX`）、标签与每分量格列表；**不存跨页边**——高级洪水扩展分量时从两页标签/格现算邻接，邻页干净分量的标签保持稳定。
3. 对每个受 A− 影响的旧群运行**群内高级洪水**：种子 = 被删格在 `A_new` 中的 6 邻且旧 `gid` 等于该群者；每个种子一个 UF 类，在局部分量节点（复杂页为单格叶节点）上多源 BFS，干净分量按存储格列表整块入桶/计数；复杂页退化为页内逐格图（只走同群 A 格），出页接回分量节点；跳过群走逐格 BFS。子页 `UNBUILT` 时先按需重建（计入 `pagesRebuilt`）。
4. **早停即证书**：每个结果分量必含至少一个种子（旧群连通、删集为 R，每个剩余分量必有邻接 R 的格）。因此**所有种子 UF 类已合并为一类**即可判定原群未分裂并停止（不必访问整群）；此时只更新被删格/计数。否则在洪水穷尽后按 UF 类**精确分桶**：重标该旧群的全部存留格、重建成员表与群记录。无单独的"无分裂证书"步骤；早停条件就是充分必要条件。
5. 1.1 实现采用**多源**（种子 UF 类）；单源 BFS 只作可选对照/未来性能选项，不得作为语义前提。种子序与 UF 合并序不影响最终划分（测试对拍）。
6. 不变量/异常（脏页未重算、边不一致、版本过期）→ 不发布，回退逐格 oracle/重建，绝不 UNKNOWN。

### D6 · 合并/创建与混合批次（两阶段）

1. **A+**：新 A 先按页内/跨页 6 邻接形成新连通块，再与 6-邻接的旧群做并查集合并；新格加入成员表，旧群合并按小并大重标被吸收群、搬成员；含新格的页只经 PageListener 标脏（`UNBUILT`），**不立即重建页拓扑/边、不触发洪水**；tiny 判定按合并后大小（增长到 ≥512 自动离开跳过路径），复杂/跳过页状态在后续按需重建时重新分类。**最终快照的纯 opening 大 batch 走 `purePassableBatch` 快路径**（line `min/max` 摘要 O(1) escape，只扫 toggle 旧射线，不构造整墙候选集），placement 批 `barrierAhead` O(1) + 跳过旧 A。不读 B、不算 `B∩A`。
2. **混合批次 = 同一同步 apply 内两阶段**：先全部 A−（分裂/洪水/重标），再全部 A+（新格/合并/重标）；中间态不发布，最终 A 与群划分精确。若同格先删后加，最终 A 为准。
3. 纯 A−/纯 A+ 是两阶段的特例；不存在"先应用全部最终 A 再统一洪水"的另一种主算法（该表述仅作正确性等价说明）。

### D7 · B 解耦、惰性精确与 PENDING 归属

1. **引擎层不做 eager B、不在 apply 中扫描 B**：`apply` 只失效受影响的 `c(p)`/`openValid`、把相关旧群与分裂新群计入 `BatchResult.bDirtyGroups`，不计算/不更新边界贡献；`bDirtyGroups` 不表示需要 eager 落盘。
2. `isOpen(g)` **始终精确**：每 A 格贡献 `c(p)=|{q∈N6(p): q 越界（域外开放真空）或 (q∉A ∧ κ(q)=PASSABLE)}|`；缓存 `c(p)`（dense 页 `byte[4096]`）与群 `openValid/openFlag`；`openValid` 时 O(1) 返回，否则遍历成员按需算 `c(p)`，任一 `c(p)>0` 即 OPEN，全 0 即 SEALED，并回填缓存。`verdictCached(g)` 是信息性钩子（供自行建模 Pending/Current 的调用方）；完整 B 边界只在 `boundaryOf(g)`/存档/审计按需物化，不常驻。
3. **引擎没有 `PENDING`/`Current` 状态**：引擎的 `isOpen` 永远给出精确 SEALED/OPEN。`PENDING` 是运行时层的生命周期/可见性状态（1.0 `SealQueryResult` 的 Current/Pending/Unavailable 保留在 runtime/API）：当前 runtime 沿用 `Pending(STALE_REVISION)`（已接受变更未落定/非 RUNNING）；1.1 语义上 `TOPOLOGY_PENDING` 是可选更细原因名，尚未加入；结构发布后默认直接惰性 `isOpen` 再返回 Current；若运行选择"结构先发布、B 留后台"，可对 `verdictCached(g)==false` 的群用 `Pending(BOUNDARY_PENDING)`（建议名，尚未启用）。**任何策略下，Current(SEALED) 必须对当前结构的 A 与当前 κ 精确成立；绝不返回旧 revision 的 SEALED。**
4. 分裂/合并/洪水路径不得读取 B 判定；B 不能影响 A/群的划分与 group id。

### D8 · 脏集合、延迟与合并

1. A− 标脏页/脏群；脏集合幂等、可跨批累积；页拓扑懒重建（A+ 不重建）。高负载时插件层（`StarbeamListener` + `SyncCoalescer`，已实现）对非 quiescent 区域保留 pending 位置、同坐标合并、最终世界只读一次并提交一个 diff；不要求逐编辑收敛时延，最终划分与判定必须精确（不对非 quiescent map 做 diff，避免 ABA）。
2. 未落定/非 RUNNING 期间，运行时对受影响查询按既有 freshness gate 返回 `Pending(STALE_REVISION)`；不返回陈旧 Current。结构按 revision 发布；epoch/policy/resync/fence 语义沿用 00/04。是否在插件 pending 未提交时也返回 Pending 是运行时/产品待冻结项。

### D9 · 群存档 v2（与 1.0 `v1` 不兼容）

1. 新格式 `#STARBEAM-GROUP-ARCHIVE v2`（引擎格式 1.1）；**不读 v1**（magic 不匹配即拒绝；`armDir`/根/锚/树不再存在）；迁移见 11（可选离线工具，不是运行时双读）。
2. 内容：头（`#STARBEAM-GROUP-ARCHIVE v2`、`#engine 1.1 format 1.1 topology pages16`、world/origin/revision/epoch/policy/domain/island）；`GROUP <id> size <n> bsize <m>` + `A x y z`（+ 可选 `B x y z P|B type`，仅当提供 `BTypeLookup`）+ `END`；`PAGE <page> SINGLE|MULTI|COMPLEX|SKIPPED|DIRTY <aCount>`（`MULTI` 带 `k`、各分量大小与 `C <comp> <localIdx>...` 行）；规范 `EDGE <pageA> <compA> <pageB> <compB>`（无向、`pageA<pageB`、仅干净 `SINGLE`/`MULTI` 分量；`COMPLEX`/`SKIPPED`/`DIRTY` 无节点无边）。`<page>` 为 AIndex 页索引；`<localIdx>` 为 12-bit 页内索引 `x|z<<4|y<<8`（不是页 A 列表下标）。无根/锚/朝向/树。
3. API：`GroupArchive.export(SealEngine[, BTypeLookup])`、`format`、`parse`、`loadInto(engine, ar)`、`verifyAgainst(engine, ar)`；`SealEngine.exportArchive(types)`/`importArchive(ar)`/`verifyArchiveAgainst(ar)`。导出为所有含非 tiny 群 A 的页预热拓扑（整页全 tiny → `SKIPPED`；`DIRTY` 仅表示未维护、正常导出不应出现）。加载先用临时索引完成全部校验（群/拓扑/`EDGE` 精确集合对拍/可选 B），再原子替换；失败不改 live 状态。
4. B 独立于拓扑：可选 B 段/类型缺失不影响 A/拓扑加载；加载后惰性判定缓存保持无效，`isOpen` 按需精确重算；不由存档字段/头直接声称 SEALED 或 Current。

### D10 · 初始阈值与待实测项

- 页尺寸 16³（固定）；复杂页阈值 `MAX_MULTI_COMPONENTS=8`（`k≥9` → `COMPLEX`，用户确认）；跳过 `TINY_GROUP_CELLS=512`（**最终默认**，`-Dstarbeam.engine.tinyGroupCells=N` 可覆盖；不单列 span）；多源洪水 + 种子 UF 类 + 早停为 1.1 实现；不设独立 no-split 证书；运行时合并窗口/积压策略 `SyncCoalescer` + `FlushPolicy`（退避 1→2→5→10 tick）。
- **已由最终实测裁决**：`TINY_GROUP_CELLS=512` 采用（4k 阈值悬崖消除；box16 A−1 0.033–0.061 ms）；多源洪水保留；A+ 纯 opening 快路径使整墙恢复 6.4–6.8 s → 86 ms；placement 候选优化使整墙分裂 1.85–2.42 s → 0.60–0.83 s；shell128 基线回退候选消失（123–151 ms）；真实剩余大项为真分裂 O(|G|) 重标/flood 与 placement 候选（~0.4–0.56 s）。
- **仍待实测/可调**：是否加 `span≤1`/滞回；9–16 分量页是否提升阈值到 16 或维护 9–16 分量图（合成 3×3 管/ manifold 显示有价值，但并非 1.1 默认）；单源对照/种子序；合并窗口与批大小；运行时是否使用 `BOUNDARY_PENDING`；200³ 基线波动复测、batch256 repair。

## 后果

**正面**
- 假分裂、子树切、reroot、根/锚失效与根重建全部消失；分裂检查从整群 `O(|G|)` 降到"脏页低层洪水 + 被访问分量节点/边"（几何探针：200³ 壳 2,197 节点/6,084 边 vs 7.76M 格；dumbbell 4 节点/2 边）。**最终实测**（PERF.md，最终 `SealEngine.java` `8234971C…`）：200³ 面心 198 格影子列失封 **2.68 ms** 中位（稳态 1.41–3.60；vis 45,299 cells / 13 页 / bulk 12）vs 1.0 136–167 ms（约 50–62× 低）；真墙分裂 0.60–0.83 s；整墙恢复 86 ms（原 6.4–6.8 s）；94 checks 全 verifyOk；最终全仓 135 tests 绿；live smoke 见 REPORT.md。
- 合并/创建走 A 邻接并查集快路径，不依赖 B；B 惰性精确、按需物化，apply 不扫描边界；运行时可用 Pending 把结构与判定时延解耦。
- 单腔页（含 partial）覆盖官方 17 的 99.97% 页 / 99.99% A 格，整分量批量填充适用面广；页拓扑与 AIndex 对齐，便于缓存与并行。
- 数据模型更贴近真值（A 图连通分量），无生成树/朝向这类人为结构。

**负面/风险**
- 新增页拓扑生命周期（懒失效/按需重建、单腔/多分量/复杂判定、tiny 提升/降级）与不变量；需要严格的版本/校验/oracle 对拍（架构 10 §13）。
- 复杂页（≥9 分量）与跳过群退化为逐格，最坏 `O(|A|)` 与 1.0 同阶；密集管网/微房间场景可能大量触发（合成探针），阈值 8/9–16 需按实测取舍。
- 词表/API/存档破坏性变更：`GroupInfo`/`SealQueryResult.Current` 的 root/anchor 字段移除；1.0 群存档不能直接加载；旧 docs/tests/benchmarks 需迁移（docs/11）。
- 运行时若选择在结构发布后、B 未完成时返回结果，会暴露 `BOUNDARY_PENDING` 窗口；必须严格保证不返回旧 SEALED（由 runtime 语义与测试约束）。

**取代/保留**
- ADR-009 全部被取代（树、armDir、根锚、树切、reroot、B∩A 合并、双视图、A_tree 存档字段）。
- ADR-005 的双合并路径（A `provisional-contact` / B `normalized-delta-union`）与 `MergeRouteProfile` 退役，由 A 邻接并查集 + 两阶段 apply 取代。
- ADR-007 的"独立群存档 + B 类型持久化"保留；字段改为 1.1 的 A/页拓扑/边 + 可选 B 段（无 armDir/根锚）。
- ADR-006（二值语义、整体 B 判据、PENDING 仅生命周期）与 ADR-008（常驻域）保留；R0 逐格 BFS 作为 oracle/兜底保留（不再主叙述）。
- 1.0 的 `.sbm` v2、StarMap/Column、AIndex 16³ 页局部布局、射线受影响集合、单写者发布/freshness/epoch/policy 保留或沿用。

## 备选方案与否决理由

| 备选 | 结论 | 理由 |
|---|---|---|
| 修补树（更少假分裂/更快 reroot/ETT） | 否决 | 用户 1.1 明确去树；假分裂、根锚、重定根与 B 耦合是结构性的；ETT/link-cut 只解决树问题，不解决非树边 |
| 每批逐格 R0 BFS | 仅 oracle/兜底 | 200³ 壳 7.76M 格全量扫描是 1.0 的 ~140 ms 主要成本；不能作主路径 |
| 页级节点图 | 否决 | 2..8 分量页会混群（dumbbell 1,784 vs 892；合成 16×/9×、64×）；仅当每页 1 分量时与分量图同构 |
| 跳过后用页级洪水 | 否决 | 同上；skip 必须整群退化逐格/群内 BFS |
| 全页/全群维护拓扑 | 否决 | 小群/小跨度拓扑维护 > 收益；用 `TINY_GROUP_CELLS` 跳过（值待实测） |
| 持久化复杂页拓扑 | 否决（1.1 默认） | 用户/root 明确 ≥9 不持久化、不暴露节点；9–16 支持作后续可调项 |
| 分裂路径顺带维护 B / `B∩A` 合并 | 否决 | B 解耦、可延迟；A–A 邻接即合并依据；B 不进 apply |
| 常驻完整 B 边界 | 否决 | 用每格 c(p)/群 open 缓存，完整 B 按需物化 |
| 1.0 群存档双读/兼容 | 否决 | 语义/结构不同；v2 新格式 + 可选离线迁移；magic 拒绝 v1 |
| 统一"最终 A 先应用全部 Δ 再洪水" | 不采用为实现主路径 | 1.1 实现为 A− 先分裂、A+ 后合并的两阶段；最终划分等价，实现更直接（A+ 只需合并） |

## 状态与复审条件

- **状态**：已采纳（1.1 设计基线）并**已实现/冻结**：最终 `SealEngine.java` SHA256 `8234971C…E17E1F7`；clean build `mvn -o -q clean package`（13:46）通过；**135** tests 全绿（core 9 + reference 12 + engine 93 + paper 21）；最终 [PERF.md](../../../benchmark-suite/results/v1.1/PERF.md)（`perf.csv` 925 行、0 failures、57.2 s）与实机 [live-smoke/REPORT.md](../../../benchmark-suite/results/v1.1/live-smoke/REPORT.md) 已出；`dist/Starbeam-1.1.jar` 379,063 B（SHA256 `846359A1…B929`）；`v1.1` tag/commit 已更新到第二轮最终提交。1.0 数字来自 IMPLEMENTATION/SHAPE_BENCH，几何统计来自 PAGE_TOPOLOGY 探针（baseline）。
- **复审触发**：(a) FloodBench 数据齐全后冻结 `TINY_GROUP_CELLS`、多源/单源、合并窗口、B 策略；(b) 若实际内容中复杂页占比高/性能不达标，评估阈值 16 或 9–16 分量图，必要时新 ADR/修订；(c) 若运行时 PENDING 语义/API 字段最终确定，同步 10/11 与 04/05；(d) 若实现发现页拓扑/早停条件在特定形状不 sound，立即以逐格 oracle 为准修正并更新本 ADR。
