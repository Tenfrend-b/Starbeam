# 架构决策记录（ADR）

> 第一轮设计基线，2026-12-18；第二/三轮补充；**第四轮二值修订、用户 Q-01…Q-13 答复与 Q-08 树驱动分裂（2026-12-19）**。状态约定：`已采纳`（按此设计）、`部分取代`（与后续 ADR 冲突部分以新 ADR 为准）、`待实验`（由下一轮基准/原型裁决）。

| ADR | 决策 | 状态 | 关联 |
|---|---|---|---|
| [ADR-001](ADR-001-java-maven-modular-monolith.md) | 首版 Java 21 + Maven 多模块、模块化单体、零运行时第三方依赖；不绑定服务端 | 已采纳 | [00](../00-requirements-and-decisions.md)、[06](../06-technology-research.md) |
| [ADR-002](ADR-002-a-b-semantics.md) | A/B/群/SEALED 语义；B 含所有外邻格；MP0/MP1 合并语义；单次变化单向。**UNKNOWN/LEAK 三态部分已被 ADR-006 取代** | 部分取代（其余采纳；Q-02/Q-03/Q-04 已确认） | [01](../01-formal-spec.md)、[03](../03-seal-groups.md)、[ADR-006](ADR-006-binary-whole-set.md) |
| [ADR-003](ADR-003-java-native-gpu.md) | 首版纯 Java 21，不用 preview/incubator；原生/Vector/GPU/三方库后置、需 profile 证据 | 已采纳 | [06](../06-technology-research.md)、[05](../05-performance-and-validation.md) |
| [ADR-004](ADR-004-dynamic-connectivity-mvp.md) | A 邻接图是真值；增量合并用 ΔA+ 并查集；分裂精确局部 BFS；优先级不做正确性依据；合并路径分工见 ADR-005 | **部分被 ADR-009 取代**（生成树不再只是可选索引：树为主结构；分裂改为树子节点切 + B∩A 合并；精确 BFS 降为兜底/校验）；UNKNOWN 假设由 ADR-006 取代 | [03](../03-seal-groups.md)、[05](../05-performance-and-validation.md)、[ADR-006](ADR-006-binary-whole-set.md)、[ADR-009](ADR-009-tree-driven-split.md) |
| [ADR-005](ADR-005-dual-merge-paths.md) | **合并双路径**：路径 A（整组接触验证/合并）；路径 B（归一化 + `ΔA+` 并集）；每个合并操作两条可行代码路径；装配期按整次合并操作实测成本路由 | 方向已采纳；**路径 A 的逐块 B 实现被 ADR-006 取代**；**初始默认被 ADR-009 调整：`ADDITION`→A**；路由待实验 | [01](../01-formal-spec.md)、[03](../03-seal-groups.md)、[05](../05-performance-and-validation.md)、[ADR-006](ADR-006-binary-whole-set.md)、[ADR-009](ADR-009-tree-driven-split.md) |
| [ADR-006](ADR-006-binary-whole-set.md) | **第四轮二值修订**：删除 UNKNOWN（只有 BARRIER/PASSABLE；PASSABLE 列表，其余默认 BARRIER）；StarMap/Column 二值、六向查询/轴向压缩；B 整体平移-并集-差集；分裂验证用整组跨标签邻接扫描，不逐块建 B；未就绪=PENDING 生命周期 | **已采纳（当前语义基线）**；参考实现/基准待迁移 | [01](../01-formal-spec.md)、[02](../02-starmap-and-column.md)、[03](../03-seal-groups.md)、[04](../04-concurrency-and-integration.md)、[05](../05-performance-and-validation.md) |
| [ADR-007](ADR-007-group-archive.md) | **群存档独立于 StarMap 存档**：StarMap 存档只存 domain 二值存在性/Column；群存档为独立外置数据库/数据形式，按群保存 **A 每项 `(坐标, 活塞臂朝向 armDir)`**、根/B 锚、B 坐标与 B 方块类型；B 类型只属群存档，不拖累 StarMap | **已采纳（Q9/Q8 答复）**；未实现 | [00 D-25](../00-requirements-and-decisions.md)、[02](../02-starmap-and-column.md)、[03](../03-seal-groups.md)、[04](../04-concurrency-and-integration.md)、[05](../05-performance-and-validation.md) |
| [ADR-008](ADR-008-resident-domain.md) | **Domain StarMap 全量常驻**：单个 1024³ domain 的 StarMap 在判定前整张加载到内存，无未加载块/逐块 UNKNOWN；StarMap 加载与游戏区块/存档加载解耦；实际变动经同步机制进入 StarMap | **已采纳（Q6 答复）**；未实现 | [00 D-26](../00-requirements-and-decisions.md)、[01 §4.3](../01-formal-spec.md)、[02](../02-starmap-and-column.md)、[04](../04-concurrency-and-integration.md)、[05](../05-performance-and-validation.md) |
| [ADR-009](ADR-009-tree-driven-split.md) | **树驱动分裂为主**：每 A 格 `armDir`；稳定群唯一根指向 B 锚；树子节点被切即触发分裂尝试（所有 ΔA−；批量树切）；假分裂由 B∩A 合并 + 逐边翻转 reroot 修复；新树先建后并；A 双视图 `A_set`/`A_tree`（B 只从 A_set 算）；旧 R0 BFS 降为兜底/校验；`SPLIT_GATE`/`ADDITION` 初始默认 A | **已采纳（Q8 详细论述并确认）**；未实现/待基准 | [00 D-28/D-29](../00-requirements-and-decisions.md)、[01 §4.4](../01-formal-spec.md)、[03](../03-seal-groups.md)、[04](../04-concurrency-and-integration.md)、[05](../05-performance-and-validation.md)、[ADR-007](ADR-007-group-archive.md) |

## 未单独立 ADR、但已由主文档/决策冻结的选择（第四轮）

- **Column 六向二值语义、每方块六向结果、内部轴向压缩（根线 min/max barrier）** — [01 §2](../01-formal-spec.md)、[02](../02-starmap-and-column.md)、[ADR-006](ADR-006-binary-whole-set.md)、[00 D-24](../00-requirements-and-decisions.md)。
- **细页 4³ brick PASSABLE 位图布局、`.sbm` v2 二值格式** — [02](../02-starmap-and-column.md)。
- **`StarMap` 只存二值存在性/Column；不存 A/B、朝向、B 类型；B 类型按群存独立群存档** — [00 D-18/D-25](../00-requirements-and-decisions.md)、[02](../02-starmap-and-column.md)、[ADR-007](ADR-007-group-archive.md)。
- **Domain StarMap 全量常驻、无未加载块、与游戏区块加载解耦** — [00 D-26](../00-requirements-and-decisions.md)、[ADR-008](ADR-008-resident-domain.md)、[04](../04-concurrency-and-integration.md)。
- **异步单写者 + 不可变 COW 快照 + 单一原子发布 + revision/fence/resync/freshness gate** — [04](../04-concurrency-and-integration.md)。
- **逻辑 sector + 可配置世界窗口原点（overworld `O_y=-64`）；单 1024³ 探测窗口/开放边界** — [00 D-03/D-19](../00-requirements-and-decisions.md)、[04](../04-concurrency-and-integration.md)。
- **Q4 默认 PASSABLE=空气 only；Q7/Q10/Q12/Q13 先功能后性能/体积/质量指数** — [00 D-12/D-27](../00-requirements-and-decisions.md)、[07](../07-open-questions.md)。

若后续基准或用户回答推翻上述任一选择，应新增/修订 ADR，并同步 00/01 与受影响文档；已测结果与未测假设不得混写。
