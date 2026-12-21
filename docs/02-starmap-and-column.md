# 02 · 星芒地图与 Column 存储设计（StarMap，二值修订版）

> **1.1 状态（2026-12-21）— 历史文档：** `.sbm` v2 与 StarMap/Column 存储**不变**；文中 A 朝向/`armDir`/`A_set`/`A_tree`/ADR-009/群存档 v1 的边界说明已被 [ADR-010](adr/ADR-010-tree-free-flood-v1.1.md) 取代——1.1 无树、群存档为 v2（页拓扑+可选 B 段）。现行见 [docs/10](10-v1.1-architecture.md)、[IMPLEMENTATION.md](../IMPLEMENTATION.md) §2.6。

> **实现现状（2026-12-19 深夜，第二轮性能优化后）：** `BinaryStarMap` + `.sbm` v2（47 测试）已落地；引擎侧新增 `AIndex` 页局部 dense/稀疏混合索引与 c 缓存（详见 [IMPLEMENTATION.md](../IMPLEMENTATION.md) §2），`.sbm` 格式本身不变；A_set/A_tree 不在 `.sbm`。


> 项目：**Starbeam / 星芒气密引擎**
> 文档状态：**第四轮二值修订（2026-12-19）**；**本轮用户答复对齐（2026-12-19，Q-01…Q-13）与 Q-08 树方案采纳（[ADR-009](adr/ADR-009-tree-driven-split.md)）**：按 [ADR-008](adr/ADR-008-resident-domain.md) 领域 StarMap 全量常驻、与游戏 chunk/存档加载解耦；按 [ADR-007](adr/ADR-007-group-archive.md)/[ADR-009](adr/ADR-009-tree-driven-split.md) 明确 **StarMap 存档（`.sbm` v2，仅二值存在性/Column/摘要/绑定元数据）与独立群存档（A 每项 `(坐标, armDir)`+根锚、B 每项 `(坐标, 类型)`）分离**；**A 朝向/`armDir`/`A_set`/`A_tree` 属 03/04 群维护/集成层，不是 StarMap 存储/归档内容**；默认 PASSABLE=空气 only；性能/体积后置。第一轮设计基线 v0.1、第二/三轮中与本文冲突的三值条款全部废止。
> 权威决策：[ADR-006 二值语义、整体 B 与无 UNKNOWN 的 StarMap](adr/ADR-006-binary-whole-set.md)、[ADR-007 群存档独立](adr/ADR-007-group-archive.md)、[ADR-008 领域常驻](adr/ADR-008-resident-domain.md)、[ADR-009 树驱动分裂/合并](adr/ADR-009-tree-driven-split.md)、[01 形式化规格（二值修订版）](01-formal-spec.md)。本文只负责**StarMap 存储层**，并把 ADR-006 §2/§7 的存储与 Column 决策、ADR-007 §5/ADR-008 对 StarMap/归档的边界落到可实现的布局、伪代码、`.sbm` 二值 v2 格式与账本。**群存档的 schema/持久化不在 `.sbm` 内，也不在本文定义**（见 03/04 与 ADR-007）；`.sbm` 不承担 A/B、A 朝向、B 类型或群数据。**Q-08 树驱动（A 双视图 `A_set`/`A_tree`、`armDir`、树切/B∩A 合并）由 [ADR-009](adr/ADR-009-tree-driven-split.md) 确认；这些属于 03/04 群维护/集成结构，不在 StarMap 存储/归档范围内。**
> 范围：`StarMap` 的层级、PASSABLE/屏障位图与摘要布局、`Column` 查询、更新路径、独立 StarMap 归档 `.sbm` v2、内存账本（仅设计信息）、快照与并发边界、对外 API 草案、存储侧验证关注点。
> **实现状态（必读）：** 截至本轮修订，`starbeam-core`、`starbeam-reference` 与现有 21 个测试**仍按 v0.1 三值语义实现**（`UNKNOWN`、`unknownMask`、三值 `ColumnResult`、三态 B 与三值 `raySegments`）。它们是 **legacy、尚未迁移**，**不能验证本文的新二值设计**；旧测试通过只说明旧版本自洽，不能作为新语义验收。生产 `StarMap`/`StarMapArchive`/群存档均未编写。**本文没有任何生产实现，也没有任何实测性能数字。**
> **口径：** 所有延迟、体积、内存数字要么是算术事实，要么明确标为“设计估算/设计选择”，不是 benchmark。**用户 Q-07/Q-12/Q-13 已明确：先做功能、性能/体积后看；Q-10：漏气/质量指数暂不实现。** 因此本文的冷/热内存与 `.sbm` 体积数字只作**设计信息/后续优化参考，不是当前功能验收门槛**；不写“已压测/实测 X ms”。
> 关联：[00 需求与决策](00-requirements-and-decisions.md) · [01 形式化规格](01-formal-spec.md) · [03 气密群与动态维护](03-seal-groups.md) · [04 并发与集成](04-concurrency-and-integration.md) · [05 性能与验证](05-performance-and-validation.md) · [06 技术调研](06-technology-research.md) · [07 问题答复](07-open-questions.md) · [ADR-007](adr/ADR-007-group-archive.md) · [ADR-008](adr/ADR-008-resident-domain.md) · [ADR-009](adr/ADR-009-tree-driven-split.md)

**阅读指南：** 只看结论与数字看 §1、§2、§7；§3 解释“为什么整条柱体 1 bit 不够、二值下为什么只要两个极值”；§4–§5 是位运算、分层摘要、Column/raySegments 与更新伪代码；§6 是 **StarMap 存档 `.sbm` v2**（**不含 B 类型/群数据**）及与独立群存档的边界；§8 是 COW/并发；§9 是 API 草案；§10 是存储侧测试/RT 计划；§11 是已关闭/剩余项与回执。全文 `【事实】`、`【设计选择】`、`【推断】`、`【待确认】`、`【估算】` 是证据等级，见 §1.3。

---

## 1. 结论、范围与证据口径

### 1.1 先给结论（TL;DR）

1. **二值、无 UNKNOWN、默认屏障、默认空气 only。** 每个格 `c∈W` 只有两种对象：`PASSABLE`与 `BARRIER`（[ADR-006 §1](adr/ADR-006-binary-whole-set.md)）。逻辑上**只显式维护 PASSABLE 集合 `P`**：`c∈P ⇔ κ(c)=PASSABLE`，`c∉P ⇒ κ(c)=BARRIER`。`SealPolicy` 是二值全覆盖判定：只列 PASSABLE 状态/方块，未列出的一律默认 BARRIER；没有“无法判断”。**用户 Q-04 已确认当前默认 PASSABLE 列表 = 空气 only（`air`/`cave_air`/`void_air` 等空气状态）；水/岩浆/气泡柱/火/植物/火把/按钮/地毯/玻璃/染色玻璃/树叶/冰/半砖/楼梯/栅栏/墙/打开或关闭的门/活板门/栅栏门/传送门/未识别方块全部 BARRIER**；策略可整体替换，但改变列表属于策略变更并需整域重建。`StarMap` 每格二值、无未知格、无未知位图、无未知计数、无未知页状态、无未知摘要；`ColumnResult` 只有六位 `hitMask`，没有 `unknownMask`。
2. **页状态只有三种，缺省即 ALL_BARRIER。** 细页 `16×16×16` 的物理状态为 `ALL_BARRIER`（**缺省/空目录项即此态**）、`ALL_PASSABLE`、`MIXED`；`MIXED` 页存 **512 B 的 PASSABLE 位图**（4³ brick 布局的 64 个 `long`，**1=PASSABLE**），不存 unknown 位图、不存 `pageFlags`，**没有逐格对象**。全 PASSABLE/全 BARRIER 页不分配位图；缺省（未出现的）页按 ALL_BARRIER 解释。屏障位在查询时取反得到（`barrierMask = ~passMask & 0xFFFF`）。
3. **三层摘要（均只含屏障存在性，可派生）：** ① 粗格 `64³` 的**柱体存在位**：每粗格每轴 4096 根 64 格柱体各 1 bit“柱体中是否有 BLOCKING 屏障”，每粗格 `3×64 long = 1.5 KiB`，全图 `4,096×1.5 KiB = 6 MiB` 满配；② 根线 `1024` 的**两个极值** `minBarrier/maxBarrier`：3 轴 × 1024² 条线，每条一个 **32-bit 记录**（2×11 bit + 余量），满配 `12 MiB`；③ 细页位图（原始占用）。粗格/页只保留屏障存在位与二值位图，**没有 unknown 柱体位、minU/maxU、四极值**。
4. **Column 是六向结果，三轴压缩只在内部。** `columnAt(p)` 必须返回六个方向 `±X/±Y/±Z` 的 HIT/MISS；六位 `hitMask`，六位全 1 = `0b111111 = 63`。三轴各自“两侧都命中”压成 3 位（全 1 = `0b111 = 7`）只能作内部存储/摘要，不是 API 结果；**没有 `unknownMask`**。中心 `p` 自身不计入六条射线；越界方向为空射线 = MISS；`p∉W` 非法（拒绝，不能当全 MISS）。
5. **二值 Column 的精确规则：** `HIT ⇔ 射线上存在至少一个 BARRIER`，否则 `MISS`；没有第三类、没有 HIT/UNKNOWN 优先级。对一条 1024 格根线 `L` 与点 `p`（该轴坐标 `p_a`）：
   `+a HIT ⇔ maxBarrier(L) > p_a`，`−a HIT ⇔ minBarrier(L) < p_a`，否则 MISS。
   因此每条根线只需 **2 个极值**，是该线对六向 Column 的精确充分统计量。`columnAt(p)` 读 3 条根线记录（每轴 1 条）即可返回六向 `hitMask`，**不访问细页或粗格**；全空/全满/全混合都是同一 O(1) 记录路径。`starClosed(p) ⇔ sealClassAt(p)==PASSABLE ∧ columnAt(p).allSixHit()`。
6. **整线 1 bit 不够。** 反例：`y=z=0` 的 X 线上只有 `x=0` 是屏障；在 `p=(8,0,0)`，`+X` 为 MISS、`−X` 为 HIT。整线“有屏障”位是 1，却无法区分两侧；必须存方向内信息（两个极值）或能下钻的区间摘要（§3.1）。
7. **只有“定位首个屏障”才下钻。** `nearestBarrierDistance(p,d)` 先用根线极值预判有无屏障：有则先扫起始粗格内至多 4 个细页，再在后续粗格中查柱体位（至多 15 个粗格），找到首个含屏障的粗格后下钻其至多 4 个细页；每方向最坏 **≤8 次细页探查**。`raySegments(p)` 用 6 次 `nearestBarrier`，最坏 ≤48 次细页探查。根线极值只回答“该方向有没有屏障”，不负责“屏障在哪”；位置由粗格/页逐层定位。
8. **轴向压缩 ↔ 二值 Column 的对应（用户第四轮修正）。** 一条射线在某一轴上“整格/整段穿过”的粗格柱体，只需该轴上的**存在位**（`coarseBarrier` 1 bit）；被整根穿过的根线只需两个极值；只有**包含起点**或**首个屏障边界**的局部单元（起始粗格的 ≤4 页、目标粗格的 ≤4 页）需要下钻到 16-bit 行掩码。对外始终是六向 `hitMask`；内部三轴/整柱体存在摘要不等于对外省略方向。
9. **`raySegments` 是二值的。** 每方向返回从 `p+d` 起、到（**不含**）第一个 BARRIER 为止、无屏障则到边界的最大区间；**段内全部是 PASSABLE**，不存在 UNKNOWN 格，也不需要“UNKNOWN 不截断”的特殊规则。单点分类改变时 `Cand = D ∪ ⋃(Segments_old ∪ Segments_new)`；每轴两侧段互斥，故单点 `|Cand| ≤ 3×1023 + 1 = 3070`。`starClosed(p)` 的存储侧等价式见 §2.3。
10. **更新不是全图重算。** 单格二值分类改变只触碰：1 个细页的 1 个 `long` 字（PASSABLE 位）与 1 个计数；每轴 1 个粗格柱体位（共 ≤3 个，各由 4 页行掩码重算）；每轴 1 条根线（共 ≤3 条，每条重算 2 个极值）。摘要都是**派生数据**，可由页重建、可丢弃、加载时重建。批次按脏集合去重，超过阈值走整粗格/整轴/全量重建（§5.7）。COW 快照 + 唯一写者 + 单原子发布（§8）。
11. **内存账本（设计估算，不是实测；Q-12/Q-13 后置，仅设计信息/非当前验收门槛）。** 原始 PASSABLE 位图最坏 **128 MiB**（全 MIXED 页 = `262,144×512 B`）；满配摘要 = 根线 **12 MiB** + 粗格柱体位 **6 MiB**。全 MIXED 热快照逻辑估算约 **156–157 MiB**（128 位图 + ≤8 页元数据 + 约 8.1–9.1 粗格 bucket/粗摘要 + 12 根摘要）；典型 200 跨度薄壳约 **1–2 MiB**；全 BARRIER 或全 PASSABLE 的均匀域在哨兵/隐式状态设计下约 **<0.1 MiB** 顶层（不物化摘要）。**旧三值 303 MiB 热最坏、260/261 MiB 冷最坏作废。** 冷 `.sbm` v2 最坏（50% 随机二值）约 **133 MiB（RAW 不可压帧）～137 MiB（含 zstd 帧开销）**，记作 **约 133–140 MiB 量级**；128 MiB 仍是信息论下界，不能称“远低”。**这些数字只作设计信息；用户已明确先做功能、体积/性能后看，不设当前体积/内存验收门槛（Q-12/Q-13）。**
12. **归档：`.sbm` v2（StarMap 存档，仅二值存在性/Column/摘要），取代 v1 三值草案。** 320 B 头 + 页目录帧 + 逐页压缩帧 + 16 B footer；magic `SBM2`、`formatVersion=2`；页目录 `262,144×u32`：`state=0 ALL_BARRIER / 1 ALL_PASSABLE / 2 MIXED / 3 保留`（全 0 目录项 = ALL_BARRIER）；MIXED 页帧解压载荷**恰好 512 B PASSABLE 位图**（无 `pageFlags`、无 unknown 位图）；帧头 16 B（codec、flags、reserved、rawLen、storedLen、CRC32C），默认 `RAW`/`DEFLATE`，`ZSTD`/`LZ4` 可选 SPI；`requiredFeatures` 只含 codec 位（bit0=ZSTD、bit1=LZ4），不再有 unknown/trit 位。原子写 = 临时文件 + fsync + 原子 rename + 旧代保留；载入校验 CRC/摘要/版本/policyHash/mappingHash/绑定字段，失败即拒绝并重建；**v1 三值归档作废，不自动映射 UNKNOWN**（必须从权威世界按二值策略重建）。**ADR-007/Q-09 + ADR-009/Q-08：`.sbm` v2 不存 A/B 集合、A 朝向/`armDir`、`A_set`/`A_tree`、B 方块类型、群树/锚点；没有 `.sbt`、B 类型 sidecar/“可选 B 类型表”，也不附带群记录。** 这些属于**独立群存档**（外置数据库或其他数据形式；按群保存 A 每项 `(坐标, armDir)`+根 A/B 锚点、B 每项 `(坐标, 类型)` 必有；`A_set` 位图不要求持久化；见 03/04 与 ADR-007/ADR-009），不是 StarMap 归档的一部分。
13. **并发、接口与领域常驻（与 04/03 对齐）。** 结构 worker 是唯一写者；写者用 COW 构造新的不可变 `StarMapSnapshot`（只克隆脏粗格 bucket、脏细页、脏根线 chunk 与顶层引用），与 `SealSnapshot` 一起经 `PublishedState` 的单一原子引用发布；读者无锁、单次查询 revision 一致；旧快照在读者持有期间有效。`StarMap extends ColumnOracle`：`sealClassAt → PASSABLE | BARRIER`、`revision()`、`sealPolicy()`、`columnAt → 六位 hitMask`；`StarMapSnapshot` 另有 `nearestBarrierDistance` / `raySegments`；**不存全量 block-state id**（16-bit 全图约 2 GiB）。**ADR-007/Q-09：** `BlockStateView` 是**运行期类型视图**（同 revision 读取），**不是 StarMap 的持久化 sidecar**；运行期无 type 时 B 项暂为 `Classified(pos, sealClass)`（仅运行期临时态），**没有 `Unknown` B 项**；**持久化 B 类型（每 B 格必有）由独立群存档保存**，StarMap 归档不承担。**ADR-008/Q-06：领域 StarMap 全量常驻**——整域加载/构建完成后域内每格都有二值分类，**没有未加载块/未加载格**；游戏 chunk 未加载/卸载不改变 StarMap 的常驻/就绪/分类；`PENDING` 只来自整域初始化/恢复未完成、更新落后/fence/resync/故障，不是逐格/逐 chunk 状态。
14. **不越界。** 本文不设计气密群、A 双视图（`A_set`/`A_tree`）、树驱动分裂/合并、A/B 维护、优先级、SEALED/OPEN 判定或其计数（[03](03-seal-groups.md) 职责），也不定义生命周期/队列/发布状态机（[04](04-concurrency-and-integration.md) 职责）；只提供 `seal` 需要的只读原语与受影响射线段，并定义 storage ↔ core/integration 的边界。**群存档（A 每项 `(坐标, armDir)`、根 A/B 锚点、B 每项 `(坐标, 类型)`）的 schema 与持久化由 03/04 定义；本文只声明 `.sbm` 不含这些、二者独立。** 本文不实现生产代码、不跑/不报告 benchmark。**Q-08 树方案已由 [ADR-009](adr/ADR-009-tree-driven-split.md) 确认：`A_set`/`A_tree`、`armDir`、树切/B∩A 合并是群维护/集成结构（03/04），不是 StarMap 存储/归档内容；`.sbm` 不存朝向/树；本文不设计它们。**

### 1.2 范围与非目标

**本文负责：**

- 域/坐标/层级与二值分类的存储侧定义；A1 歧义；开放边界；缺省 BARRIER 与隐式页状态；readiness 对存储的约束（细节归 04）；
- 细页 PASSABLE 位图布局与位序、16-bit 行掩码提取、屏障掩码的取反、更新位运算；
- 粗格 `3×4096` 柱体屏障存在位、`1024³` 根线双极值摘要（根摘要）、`Column`/`nearestBarrier`/`raySegments` 的精确算法、最坏探查界；
- 单格/批量分类变化时位图、粗摘要、根摘要的失效与重建；与 `seal` 的受影响射线段接口；
- 独立 **StarMap 存档 `.sbm` v2 二值**格式、原子写入/加载/校验、多 domain；**不含 B 类型/A/B/朝向 `armDir`/`A_set`/`A_tree`/群数据，无 `.sbt`/sidecar**；v1 三值草案的废止与迁移边界；与独立群存档的职责边界（含 A 朝向/`A_set`/`A_tree` 归 03/04 群维护、不入 `.sbm`）；
- 冷/热内存账本、压缩策略、信息论下界与最坏情况（设计估算；**Q-12/Q-13 后置，仅设计信息/非当前验收门槛**）；
- COW 快照、无锁发布安全读、线程边界；
- 对外 API 草案（二值迁移目标）、存储侧测试/RT 验证关注点、风险、待确认项。

**非目标（不在本文）：**

- A/B/群/`A_set`/`A_tree`/树驱动分裂合并/优先级/SEALED/OPEN 判定与计数（[03](03-seal-groups.md)）；B 的整体集合运算与接触扫描（01/03）；A 朝向/根锚/树的运行时维护与群存档 schema（03/04，ADR-009）；
- 加载/卸载/重同步/策略切换的 epoch、staging、fence、队列、背压、`PublishedState` 状态机、`PENDING` 的对外呈现（[04](04-concurrency-and-integration.md)）；
- 基准数字、SLO 门槛、测试执行结果（[05](05-performance-and-validation.md)；**性能/体积后置，当前先功能**）；
- 群存档的 schema/数据库/事务/备份/恢复与 B 类型持久化（[03](03-seal-groups.md)/[04](04-concurrency-and-integration.md)、ADR-007）；
- 第三方库/原生/GPU 的选型结论（[06](06-technology-research.md)）；
- 生产代码、Maven 骨架实现、Paper 适配器、UI。

### 1.3 证据等级标记

| 标记 | 含义 | 类型示例 |
|---|---|---|
| `【事实】` | 由定义/算术直接推出，或来自 00/01/ADR-006/lead 的既定约束；可验证 | 1024³ = 1,073,741,824 格；PASSABLE 位图 128 MiB；根摘要 12 MiB；HIT 当且仅当射线上存在 BARRIER |
| `【设计选择】` | 为实现做的取舍，可替换；改变会影响性能/格式，但不改变语义 | 4³ brick 布局；PASSABLE 位图极性；根记录 32-bit/线、全 0=极值记录 `(min=0,max=1023)`；chunk 大小；逐页压缩帧；COW 粒度；哨兵/共享单例 |
| `【推断】` | 由现有约束推得、但尚未经用户确认/实测的影响判断 | 200 跨度典型壳体热快照约 1–2 MiB；哨兵能压低均匀域占用；某方案更合适 |
| `【待确认】` | 需要用户/lead/04/05 决定；本文给出默认值并继续 | 群存档具体 DB/schema（03/04）；codec 插件；性能/体积/热预算后置（Q-07/Q-12/Q-13）；树方案实现/调参（A_set 表示/阈值、ETT 等；ADR-009/07 §2；不属本文） |
| `【估算】` | **不是实测**的字节数/延迟量级；仅设计信息/后续实测参考，**当前功能阶段不作验收门槛（Q-12/Q-13）** | 冷存档约 133–140 MiB 量级；热快照最坏约 156–157 MiB；≤8 次细页探查是算法上界，不是纳秒数 |

> **本文所有 `【估算】` 都不是 benchmark。** `starbeam-core` 当前只有契约与参考 oracle，生产 `StarMap` 尚未编写；现有参考实现/测试仍是 v0.1 三值 legacy（见文首状态说明）。

### 1.4 存储决策登记（第四轮二值 + Q-08 树方案边界；与 [00 D-01…D-29](00-requirements-and-decisions.md) 及 [ADR-006](adr/ADR-006-binary-whole-set.md)/[ADR-009](adr/ADR-009-tree-driven-split.md) 对齐）

| ID | 决策 | 状态 | 影响 |
|---|---|---|---|
| S-01 | 层级：细页 16³；粗格 64³ 方块 = 4³ 细页；空间根摘要 1024³。**不是**“64³ 个细页作为一个粗格”；后者被根摘要覆盖（§2.4） | **已确认（Q-01，A）** | 摘要尺寸、内存账本、更新路径 |
| S-02 | Column 采用 01 §2 二值：`HIT` 当且仅当射线上存在 BARRIER；对外六向 `hitMask`（0b111111=63）；无 unknownMask；不含中心；越界方向为空=MISS；三轴 3 位压缩仅内部 | 采纳（第四轮，ADR-006 §7 / 01 §2） | 所有摘要只需屏障存在性；根线双极值足够 |
| S-03 | 细页仅 `ALL_BARRIER`/`ALL_PASSABLE`/`MIXED`；`MIXED` 用 4³ brick 的 64×u64 = 512 B **PASSABLE 位图**（1=PASSABLE）；缺省页 = ALL_BARRIER；屏障位取反得到；无 unknown 位图、无 pageFlags | 采纳（第四轮）；实现/基准待迁移 | 页载荷最坏 128 MiB；页内三轴行掩码各 4 次字读取；更新 1 个字 |
| S-04 | `Column` 快路径用根线双极值（32-bit/线，12 MiB 满配，派生）；粗格柱体屏障存在位（1.5 KiB/粗格，6 MiB 满配，派生）只用于下钻定位与更新；细页位图是唯一持久占用载荷 | 采纳（第四轮） | Column 3 条记录；nearestBarrier ≤8 页探查；更新 O(脏) |
| S-05 | **已废止**：`UNKNOWN` 第三类、unknown 位图/未知页/未知计数/未知极值、`unknownMask`、三态 B、HIT 优先于 UNKNOWN 的规则 | **废止（第四轮，ADR-006 §8）** | 旧三值查询/账本/格式全部不再适用；见 S-14 |
| S-06 | 冷归档只存二值占用 + 页目录 + revision/policy 绑定；粗/根摘要、bucket、计数均可派生、可丢弃、不落盘 | 采纳 | 冷存档体积、加载重建 |
| S-07 | 独立 `.sbm` **v2 二值**；逐页压缩帧；CRC32C + payload SHA-256；默认 RAW/DEFLATE；ZSTD/LZ4 可选 SPI；原子写 | 采纳（第四轮）；codec 选型待 06/05 | 兼容性、依赖、压缩比 |
| S-08 | **`.sbm` v2 = StarMap 存档，只存二值存在性/Column/摘要/绑定**；不存全量 blockStateId、A/B、A 朝向/`armDir`、`A_set`/`A_tree`、B 类型、群数据；无 `.sbt`/sidecar。**独立群存档**（外置 DB/其他数据形式）按群存 **A 每项 `(坐标, armDir)`、根 A 与 B 锚点、B 每项 `(坐标, 类型)`（必有）**；运行期 `BlockStateView` 仅类型来源；`A_set` 位图不要求持久化 | **已确认（ADR-007 / Q-09 / ADR-009 / Q-08）** | StarMap 加载/压缩独立；B 类型按群恢复/质量冗余；A 朝向/根锚在群存档；群存档非附属 |
| S-09 | 写者唯一；COW 快照；`StarMapStore` 为 worker 内部对象；读者通过 `PublishedState`/`SealSnapshot` 的同一原子引用同时拿到 StarMap 与 seal | 采纳（与 04 对齐） | 无锁读、无混合 revision |
| S-10 | 单 engine = 一个逻辑 1024³ domain = 唯一写者；多 domain 多 engine；跨 domain 不合并群；默认开放边界；`DomainKey(worldKey, origin)`；世界窗口原点可配置（overworld `O_y=-64`） | **已确认（Q-05：单探测窗口/开放边界）**；多 domain 后续可选 | 多 sector、Y 负坐标、跨边界建筑 |
| S-11 | 原始存储初值：`ALL_BARRIER`（默认；空 PASSABLE 集合）或 `ALL_PASSABLE`（部署方显式确认整域可通行）。**没有 ALL_UNKNOWN**；缺省 BARRIER 只是表示，不是“已确认的完整基线”。**领域 StarMap 全量常驻**：整域加载/校验完成才可发布 SEALED（ADR-008；readiness gate 归 04）；游戏 chunk 加载/卸载不改变 StarMap 常驻/就绪 | **已确认（Q-06/ADR-008；默认 BARRIER 为设计选择）** | 冷启动语义、整域加载对账 |
| S-12 | 不复用 Anvil/原版区块格式；16³ 仅与原版 subchunk 尺寸对齐，由适配器提交分类 delta | 采纳 | 独立性、策略耦合、版本迁移 |
| S-13 | 内存摘要采用“隐式/哨兵”表示：粗格 `null`=整粗格 ALL_BARRIER、全 PASSABLE 用共享单例；根 chunk `null`=全部根线 FULL_RECORD（缺省全屏障线）、`EMPTY_CHUNK`=全部 EMPTY_RECORD、分配数组时全 0 记录=极值 `(0,1023)`；粗格/根摘要惰性分配 | 设计选择（第四轮） | 均匀域与稀疏域的热占用；COW 物化规则 |
| S-14 | `.sbm` v1 三值草案作废；新格式只有 v2 二值。v1 文件**不自动迁移**（UNKNOWN 不能静默映射为 BARRIER/PASSABLE）；必须从权威世界按二值策略重建 | 采纳（第四轮） | 兼容性、加载拒绝/重建路径 |
| S-15 | **领域 StarMap 全量常驻**：整域加载/构建完成前不对外判定；域内无未加载块/未加载格；游戏 chunk 加载/卸载不改变 StarMap；`PENDING` 只来自整域初始化/恢复/重建、更新落后/fence/resync/故障 | **已确认（ADR-008 / Q-06）** | 加载/恢复/就绪、内存常驻、与游戏 chunk 解耦；非逐格/逐 chunk |
| S-16 | **两种存档独立**：`.sbm` v2 仅 StarMap；独立群存档（A 每项 `(坐标, armDir)`+根锚、B 每项 `(坐标, 类型)` 必有）为外置 DB/其他数据形式，不作为 `.sbm` sidecar；运行期 `BlockStateView` 仅类型来源；`A_set`/`A_tree` 为 03/04 群维护/集成结构，不入 `.sbm` | **已确认（ADR-007 / Q-09 / ADR-009 / Q-08）** | 归档格式/加载/测试拆分；B 类型不拖慢 StarMap；A 朝向/根锚按群恢复 |
| S-17 | **A 双视图/树与 StarMap 存储归属（Q-08/ADR-009）**：`A_set`（成员集合/位图；`B_G`/B∩A 只用它）与 `A_tree`（`armDir`+根锚；切枝/reroot/合并）是 03/04 的群维护/集成结构，**不是 StarMap 存储/归档内容**；`.sbm` 不存 `armDir`/根锚/`A_tree`/A 集合；A 朝向/根锚写入独立群存档；加载由 A 坐标重建 `A_set`、由 `armDir`+根锚重建 `A_tree` 并校验 | **已确认（ADR-009 / Q-08）** | 02 不维护树；StarMap 仍只提供二值占用/Column；群存档需 `(coord, armDir)`+根锚 |

### 1.5 与其他文档的边界

- **00/01：** 定义二值语义、A/B、星封/气密判据、证明与测试向量。本文只负责把 `01 §2` 的六向 Column 与 `01 §7` 的二值 Segment 做成存储可执行的查询/更新，并保持“对外六向、内部轴压缩”。
- **03：** A/B/群、`A_set`/`A_tree`、树驱动分裂/合并与受影响集合的枚举/重评由 seal/群维护负责（ADR-009）。存储提供 `sealClassAt/columnAt/nearestBarrierDistance/raySegments`；seal 不直接读位图或摘要；`B_G` 是整体集合对象、只由 `A_set` 推导，不逐块 B（ADR-006 §5）；`B∩A` 接触走 `A_set`，切枝/reroot 走 `A_tree`，R0 多源 BFS 仅兜底/校验/oracle。**群存档（A 每项 `(坐标, armDir)`、根 A/B 锚点、B 每项 `(坐标, 类型)`、每 B 格类型必有）schema/持久化与 B 类型来源由 03/04 定义；02 不把群数据/A 朝向/树放进 `.sbm`。** Q-08 树方案已确认（[ADR-009](adr/ADR-009-tree-driven-split.md)）；`A_set`/`A_tree` 是 03/04 群维护/集成结构，不属 StarMap 存储/归档。
- **04：** **领域 StarMap 全量常驻**、整域初始加载/恢复/重建、同步/fence/resync、epoch、`PENDING` 呈现、warm-load、独立群存档持久化边界与恢复状态机。本文只说明存储侧“整域常驻完整二值基线、缺不得发布、chunk 不改变 StarMap、`.sbm` 不含 B 类型/A 朝向/树”；最终状态机与恢复矩阵**以 04 为准**。
- **05：** 把本文 `【估算】` 在后续阶段变成实测，定义工作负载/正确性 oracle/后续性能计划；删除/替换旧 UNKNOWN/三态门禁；**按用户 Q-07/Q-12/Q-13 性能/体积后置，当前功能阶段不以这些估算/门槛作阻塞**。本文只列存储关注点与风险。
- **06：** zstd-jni、lz4-java、内存布局、SIMD/原生/GPU 的调研与许可证。本文只给可插拔接口与“先纯 Java、后按 profile 优化”的路线。
- **07：** 用户已答复 Q-01…Q-13（见 07 答复记录）：Q-01 A、Q-02 长程六向、Q-03 6-邻接/B、**Q-04 PASSABLE=空气 only**、Q-05 单 1024³ 窗口/开放边界、**Q-06 领域常驻**、Q-07 性能后置、**Q-08 树方案已确认（ADR-009：A 双视图/`armDir`/树切+B∩A 合并/R0 BFS 兜底；A 朝向/树属 03/04，不入 `.sbm`）**、**Q-09 群存档独立**、Q-10 只保留存储冗余不做质量指数、Q-11 默认 GroupId、Q-12 体积后置、Q-13 规模/性能后置。本文补充存储相关剩余项（§11），不重复已决问题。

---

## 2. 域、Column 语义与层级（含 A1）

### 2.1 坐标、域与开放边界

- `【事实】` 一个 domain/sector 的逻辑空间为 `W = { (x,y,z) ∈ Z³ | 0 ≤ x,y,z < 1024 }`，共 `2^30 = 1,073,741,824` 格。局部坐标以三元组 `(x,y,z)` 为准；`WorldPos` 的打包顺序是 `x` 最快、其次 `z`、最后 `y`（`x + 1024·(z + 1024·y)`），内存与归档布局沿用这一顺序（[01 §1](01-formal-spec.md#1-域与基本记号)、`Geometry`）。
- `【事实】` 细页（fine page）为 `16×16×16`；粗格（coarse cell）为 `64×64×64` 方块 = `4×4×4` 细页；全图 `64³=262,144` 细页、`16³=4,096` 粗格。
- `【事实】` **开放边界：** `W` 之外不构成屏障；从边界格向外的射线直接结束。若 `p+d ∉ W`，该方向为 `MISS`（空射线）——不是 `UNKNOWN`，也不是墙。地图边界不是墙；贴边建筑不可能六向全 HIT（至少一向为空射线 MISS），因而不会进入 A，不会被误报气密。若玩法要把边界当墙，必须显式加屏障格或改语义（[00 D-03](00-requirements-and-decisions.md)、Q-05）。
- `【设计选择】` 世界坐标与逻辑坐标分离：适配层配置世界窗口原点 `O`（本 domain 的 local (0,0,0) 对应的世界坐标），`local = world − O`；一个 engine/domain 负责一个逻辑 `1024³`。overworld 高度 `[-64,320)` 推荐 `O_y=-64`，使 `world y=-64 ↔ local y=0`，整栋跨 y=0 的建筑留在同一 domain。**不可**按世界坐标 1024 对齐把负 Y 硬切到 `sy=-1`（会把建筑在 y=0 处切裂）。详见 §6.8 与 04。
- `【已确认】` **Q-05**：1024³ 是**单个探测窗口**，边缘开放真空；默认单 domain；多 sector/多 domain/跨 domain 建筑首版不支持（后续可选）；见 §6.8。若世界高度或范围超过 1024，需要多个逻辑 domain（后续）。

### 2.2 二值分类、`SealPolicy` 与默认 BARRIER

- `【事实】` 对每个格 `c∈W`，`κ(c) ∈ {BARRIER, PASSABLE}`，**没有 `UNKNOWN`**（ADR-006 §1、01 §1）。`BARRIER` 阻断气密；`PASSABLE`是 A 的候选。`UNKNOWN` 既不是空气也不是实体，已从分类、存储、Column、B 与判定中全部删除。
- `【事实】` `SealPolicy` 是一个**二值、全覆盖**的判定：用户/服务器只给出 **PASSABLE 列表**（允许通过的方块状态/方块）；任何未列入该列表的方块状态**默认 BARRIER**。策略不再返回“无法判断”；未知/未列出的模组方块默认是屏障。**用户 Q-04 已确认：当前默认 PASSABLE 列表 = 空气 only（`air`/`cave_air`/`void_air` 等空气状态）；水/岩浆/气泡柱/火/植物/火把/按钮/地毯/玻璃/染色玻璃/树叶/冰/半砖/楼梯/栅栏/墙/打开或关闭的门/活板门/栅栏门/传送门/未识别方块全部 BARRIER。** 策略可整体替换/配置，但改变 PASSABLE 列表 = `policyHash` 变 = 整域重建；不再有“水/岩浆默认 PASSABLE”“玻璃/门可配置为默认 PASSABLE”的当前示例。`type`/`stateId` 的运行期来源是 `BlockStateView`（不是持久化 sidecar）；**持久化 B 类型归独立群存档（每 B 格必有；ADR-007）**。
- `【设计选择】` 存储显式记录可通行集合 `P ⊆ W`：`κ(c)=PASSABLE ⇔ c∈P`；`c∉P ⇒ κ(c)=BARRIER` 是默认规则，不为每个屏障格单独存 0。物理上仍是分层的二值位图/状态（不是逐格对象）：`MIXED` 页存 PASSABLE 位图（1=PASSABLE），全 PASSABLE/全 BARRIER 用隐式页状态（§4.1）。
- `【事实】` **缺省不是“未知”，也不是“已确认基线”。** 空构造/缺省页按 `ALL_BARRIER` 解释；这只是一份二值存储的原始缺省值。正式 A/B/群/列计算与发布前，快照必须具有该 domain 的**完整二值基线**（所有格都已按权威世界或权威分类构造为 PASSABLE/BARRIER）。整域未加载完成/未同步/重载/策略切换期间的快照**不就绪**；engine 不计算/不发布，服务层返回 `PENDING`/不可用（04）。**不得**把“所有未初始化格默认 BARRIER”当成 SEALED 的证明；readiness gate 必须挡住。
- `【已确认/设计选择】` 原始存储的显式初值：`ALL_BARRIER`（默认；空 PASSABLE 集合）与 `ALL_PASSABLE`（仅当部署方明确知道整个 domain 都是可通行空气，如空岛虚空）。旧 `ALL_UNKNOWN` 删除。二者都只是原始表示；**整域加载/对账/重建完成并达到 04 的 ready 条件前不得发布 SEALED**。
- `【事实】` 未同步、重载、恢复、策略切换不再产生逐格 `UNKNOWN` 状态：它们属于**版本/就绪层**（生命周期），由 04 的整域加载/重建/epoch/replace 流程处理；**领域 StarMap 全量常驻，域内没有“未加载块/未加载格”，游戏 chunk 加载/卸载不是 StarMap 就绪/覆盖/基线切换信号（ADR-008）**。语义见 §2.5、§5.7.1、§8.4。
- `【事实】` **类型变化 ≠ 分类变化。** 同一 `stateId` 的方块类型/状态变化（或运行期 `BlockStateView` 的 type 变化）不改变 `P`/屏障位图；若分类不变，占用几何与 Column 不变（仅影响 B 的运行期 type/独立群存档中的 B 类型；revision 仍应按 04/01 推进）。若某 state 从 POLICY 的 PASSABLE 列表移出/加入，则是**策略变化**：整域重新分类/重建，不走普通单格 delta（§5.7.1、§8.4）。

### 2.3 Column 六向定义（不含中心；`hitMask`）

`【事实】` 记 `D6 = {+X, -X, +Y, -Y, +Z, -Z}`，位序为 `Direction` 的 ordinal：`+X=bit0, -X=bit1, +Y=bit2, -Y=bit3, +Z=bit4, -Z=bit5`；六位全 1 为 `0b111111 = 63`；三轴各两向全命中压成 3 位为 `0b111 = 7`（不是 8；00 D-13），仅作内部摘要/压缩表示。

对 `p ∈ W`、`d ∈ D6`：

```
Ray(p, d) = ( p + d, p + 2d, … ) ∩ W
```

- **起点 `p+d`；不含 `p` 自身；终点到边界。** 因此 `p` 无论是 PASSABLE 还是 BARRIER，都不影响 `columnAt(p)` 的六条射线；`p` 自身的分类只影响 `starClosed(p)` 的 `PASSABLE` 前提。
- 若 `p+d ∉ W`（`p` 在相应边界），该方向射线为空 → `MISS`。

`【事实】` 单方向二值规则（[01 §2](01-formal-spec.md#2-column-六向射线)）：

| 结果 | 条件 | 位 |
|---|---|---|
| `HIT` | `Ray(p,d)` 中**存在至少一个 `BARRIER`** | 置入 `hitMask` |
| `MISS` | `Ray(p,d)` 中没有任何 `BARRIER`（全部为 PASSABLE，或射线为空） | 不置位 |

- 没有 `UNKNOWN`、没有 `unknownMask`、没有“HIT 优先于 UNKNOWN”的优先级；每个方向只有 HIT/MISS 两种结果。`ColumnResult` 只含六位 `hitMask`（§9.2）；`clearMask = 63 & ~hitMask` 只是派生量，不另存。
- `【事实】` **查询与扫描顺序无关。** HIT 只取决于射线上是否存在屏障；不需要“最近事件”或“首个屏障是否被遮挡”的信息。这使根线双极值成为精确充分统计量（§3.2、§5.2），也使 B 中 PASSABLE 格必为确认漏气（01 §4.1）。
- `【事实】` `ColumnResult` 是**某一快照/revision** 的事实；查询必须绑定到快照（§8、§9）；它不包含方块类型，也不判断中心是否 PASSABLE。
- `【事实】` `starClosed(p)` 的存储侧等价式：

```
starClosed(p)  ⇔  sealClassAt(p) == PASSABLE  ∧  columnAt(p).allSixHit()
allSixHit()    ⇔  hitMask == 0b111111 == 63
```

- `【事实】` 边界推论：若 `p` 在 `W` 的任一面上，至少有一个方向 `p+d ∉ W` → 该方向 `MISS` → `p` 不星封、不进入 A。内部封闭空腔的格才可能六向 HIT。
- `【事实】` 查询 `p` 越界（`p∉W`）是非法输入；`ColumnOracle` 实现应抛 `IllegalArgumentException`，不能把越界当全方向 `MISS`。§5 的伪代码先校验 `p∈W`。
- `【事实】` **整条柱体 1 bit 不够**（§3.1）；二值化并不改变这一点：方向与位置仍需两个极值或等价分层摘要。

**小例子（与 01 S1/T3 一致，仅看 Column）：** 世界其余全 PASSABLE，仅六个屏障在 `(8,10,10),(12,10,10),(10,8,10),(10,12,10),(10,10,8),(10,10,12)`。在 `p=(10,10,10)`，六条射线都在距离 2 处遇到屏障 → `hitMask=0b111111=63`，`starClosed(p)=true`；但这不表示气密（B 的六邻是 PASSABLE，群 OPEN；A/B/群判定是 03 的事）。

### 2.4 层级歧义 A1（必须显著标注）

`【已确认 · Q-01】` 用户已确认**沿用 A**：一个大格是 `64×64×64` **方块**（不是 64³ 个子区块）。原话“以子区块为基本单元的 `64×64×64` 的网络”的两种读法记录如下，A 为现行：

| 读法 | 细页 | “64×64×64” | 全图 | 本设计 |
|---|---|---|---|---|
| **A（本文采用，00 D-01）** | 16³ 方块 | **64³ 方块** = 4×4×4 细页 = 一个粗格 | 16×16×16 = 4,096 个粗格；64³ 个细页 | 细页 → 粗格 → 1024³ 根线双极值；本文全部尺寸按此 |
| **B（另一种可能）** | 16³ 方块 | **64³ 个细页**（每轴 64 个细页 = 1024 方块） | 就是整个 1024³ 图 | 本设计的“根摘要/根线极值”恰好就是 B 的整车级摘要；中间的 64³ 方块粗格只是额外 LOD，可以不向用户暴露 |

- `【事实】` 两种读法都覆盖 `1024³`，因为本设计额外有 `1024³` 根线极值摘要。若用户原意是 B，则不需要“4096 个粗格”这一级来查询 Column；粗格摘要仍可作为定位下钻的中间层，但用户心智中的“两个层级”应改为“细页 vs 全图”。
- `【已确认】` **Q-01 已答：采用 A**（粗格 = 64³ 方块 = 4³ 细页）。每粗格 4096 柱体；全部数字与伪代码按 A 写；`Geometry.COARSE_*` 与粗格层保留。B 读法仅作历史/备选，不再待确认。
- `【推断】` 从性能看，A 是更合理的工程默认：A 的粗格柱体位（6 MiB）让定位首个屏障的粗格扫描最多 15 次；B 若没有这层，就需要在 1024 长线上用根极值 + 细页结构自行选择步长。A 也让 16³ 页与 64³ 块的缓存局部性自然分层。但这是推断，不是用户事实；必须确认。

### 2.5 初始状态、整域常驻与就绪：生命周期不是格子状态

- `【事实】` 一个细页在存储中只有三种状态：`ALL_PASSABLE`（全 PASSABLE，**无屏障**）、`ALL_BARRIER`（全 BARRIER，**无 PASSABLE**）、`MIXED`（既有 PASSABLE 又有 BARRIER，存 512 B PASSABLE 位图）。**没有 `UNKNOWN` 页状态、没有 unknown 位图、没有 unknown 计数。** 缺省/未出现的页按 `ALL_BARRIER` 解释（不是“未加载”，只是二值缺省）。
- `【事实】` 粗格摘要与根线极值都是**屏障存在性**派生索引：粗格柱体位 = 该 64 格柱体中是否有屏障；根线极值 = 该 1024 格线上屏障的最小/最大坐标。它们不是“第二份真相”，必须始终与细页位图一致（附录 A）；可由页重建，加载时重建，更新时按脏集合重建。
- `【事实】` **领域 StarMap 全量常驻（ADR-008 / Q-06）：** 整域加载/构建完成前不对外判定；`RUNNING` 时 W 内每格都有确定二值分类，**域内没有未加载块/未加载格**。未同步/重载/恢复/重建中不是逐格 `UNKNOWN`，而是整域就绪层：正式 A/B/群/判定只接受**整域完整二值基线**；快照不就绪时 engine 不计算/不发布，服务层返回 `PENDING`/不可用（04）。**游戏 chunk 加载/卸载、玩家视野、原版存档读取不改变 StarMap 的常驻/就绪/分类**；chunk 加载/生成若带来实际变化，由同步机制作为 delta 或缺口处理。整域初始加载/恢复/重载/策略切换 = 构造、校验并**原子切换整域完整二值基线/新 epoch**，或整域重建；不存在 `UNKNOWN→KNOWN` 的逐格/逐 chunk 增量语义。
- `【设计选择】` 整域加载若只能经游戏读取，chunk 级读取只属于**适配层/整域 Builder 的 staging**：在 staging 中拼出整个 domain 的 PASSABLE 集合（整域常驻），完成后再交给 worker `replace` 新基线；不得把“未加载”带进正式二值计算，也不得让读者看到半构建快照（04）。**chunk 生命周期本身不是覆盖/就绪/基线切换命令**（ADR-008）。
- `【事实】` 整域加载/重建/策略变化对 A 的影响范围可能是全局的（穿过该区域的射线、群、B），不能用单格 `Cand`（≤3070）路径处理；存储提供批量/替换路径保证占用与摘要正确（§5.7.5、§8.4），seal/04 负责重建/就绪。**游戏 chunk 卸载不改变任何格，也不需要替换/重建 StarMap。**
- `【事实】` 旧版“受信任缓存/保留旧位图用于候选”的 `UNKNOWN` 语义随 UNKNOWN 删除：旧快照可由 04 只读保留但标 stale，不能参与当前发布或 `SEALED` 门禁；是否保留旧代由 04 决定。本存储不提供 `unknown` 位/页。
- `【事实】` 对已就绪快照的任意 `p∈W`，`sealClassAt(p)` 只能返回 `PASSABLE` 或 `BARRIER`；没有“第三态”。`PENDING` 属于服务/版本层，不是 `SealClass`、不是群的真值，也不是 `ColumnResult` 的取值。

---

## 3. 为什么“整条柱体只存 1 bit”不够；二值方案总览

### 3.1 反例：整线 1 bit 无法回答任意中心点的方向射线

`【事实】` 取 `y=z=0` 的 X 线（坐标 `x=0…1023`），其余世界全 PASSABLE：

| 屏障集合 | 整线“有屏障”位 | 查询点 `p` | 真实 `+X` | 真实 `−X` | 1-bit 摘要会说什么 |
|---|---|---|---|---|---|
| `{x=0}` | 1 | `(8,0,0)` | `MISS`（`x=9…1023` 无屏障） | `HIT`（`x=7…0` 中有 x=0） | 只有“有屏障”=1，无法同时得到 MISS 与 HIT |
| `{x=0}` | 1 | `(2,0,0)` | `MISS` | `HIT` | 同上 |
| `{x=5}` | 1 | `(8,0,0)` | `MISS` | `HIT` | 同上 |
| `{x=0, x=4}` | 1 | `(8,0,0)` | `MISS` | `HIT` | 与上一行同摘要、不同答案 |
| `{x=0}` | 1 | `(0,0,0)` | `MISS` | `MISS`（中心排除） | 摘要 1 但两向皆空 |
| `{x=10}` | 1 | `(10,0,0)` | `MISS`（中心排除） | `MISS`（中心排除） | 摘要 1 但两向皆空 |

`【事实】` 同一条线、同一个 1-bit 摘要，对不同的 `p` 与方向给出不同答案；失败原因是整线位丢失了**位置与方向**。即使给每条线存 6 个“静态方向位”也无济于事，因为方向性的答案依赖 `p` 在线上的位置（`p=2` 与 `p=8` 对同一屏障集合答案不同）。必须存**按坐标的区间存在性**，或能下钻到局部坐标。二值化没有消除这个反例；它只是让方向结果从 HIT/UNKNOWN/MISS 变成 HIT/MISS。

### 3.2 到底需要什么：方向存在性，以及根线双极值为何足够

`【事实】` 在 01 §2 的二值语义下，对固定轴 `a` 的任意根线 `L`（1024 格）与点 `p`（该轴坐标 `p_a`）：

- `+a` 方向 `HIT` ⇔ `∃` 屏障格 `c∈L` 且 `c_a > p_a` ⇔ `maxBarrier(L) > p_a`；
- `−a` 方向 `HIT` ⇔ `∃` 屏障格 `c∈L` 且 `c_a < p_a` ⇔ `minBarrier(L) < p_a`；
- 否则 `MISS`。不再有 `minUnknown/maxUnknown`、也没有“未知不截断”的问题。

因此 **两个极值 `(minBarrier, maxBarrier)` 是该线全部 1024 个格对六向 Column 的精确充分统计量**。这不是近似，也不是“整线 1 bit”；它恰好利用了“任意处存在屏障即 HIT”的语义（顺序无关）。若语义是“遇到首个事件/最近屏障决定”，就需要区间内首个事件的位置与次序，两个极值不够；本设计明确**不采用**该语义（01 §2、§5、ADR-006 §7）。

`【设计选择】` 据此，本文把用户设想的“每轴整线摘要/局部射线索引”具体化为三层次（**对外六向不变**）：

- **根线双极值摘要（root line-extreme summary，轴向压缩第 1 层）：** 对 3 轴 × 1024² 条根线，各存 `minBarrier/maxBarrier` 两个 11-bit 极值，压进 1 个 **32-bit 记录**（`12 MiB` 满配；分块、惰性、可哨兵）。它是 `columnAt` 的主路径，也是 `nearestBarrier` 的 O(1) 有无预判。它是“方向内是否存在屏障 + 屏障在两端的最远位置”的摘要；对每个方向，一个极值已经足够回答 HIT/MISS。
- **粗格柱体屏障存在位（coarse pillar summary，轴向压缩第 2 层）：** 每粗格每轴 4096 根 64 格柱体各 1 bit“有屏障”；用于 `nearestBarrier` 在根线内快速跳过 64 格粗块、找到首个含屏障的粗格并下钻；也用于更新时验证极值与加载重建。共 `6 MiB` 满配。**被射线整根穿过的粗格柱体只需这一位**；只有起点所在粗格与目标粗格需要下钻。
- **细页 PASSABLE 位图（16³，4³ brick，第 3 层）：** 1024 格根线由 64 个 16³ 页组成；页内用 4³ brick 布局把任一轴的 16-bit 行掩码在 4 次 64-bit 读取内取出，用于定位首个屏障（`nearestBarrier`/`raySegments`）与更新摘要。只有包含起点或首个屏障边界的页才读行掩码。
- **页/粗格隐式状态（ALL_BARRIER / ALL_PASSABLE / MIXED）：** 全屏障（默认）立即命中、全可通行跳过；不触碰位图。它们不改变语义，只降低常数。

> **为什么不在起始粗格里直接用粗格 1-bit 柱体摘要？** 因为 `p` 可能在该粗格内部，柱体上的屏障可能在 `p` 的反侧；粗格 1 bit 只对“从粗格面进入、覆盖整条 64 格柱体”的射线成立。根线极值已经解决了任意 `p` 的方向问题；粗格摘要只用于 `p` 所在粗格之外的整柱体跳过，以及定位下钻（§5.4–5.5）。这个“整柱体才可用 1 bit”的条件是正确性关键，必须写进实现注释与测试。

`【设计选择】` **极值编码的两个细节（§5.2 展开）：** ① 记为每线 `u32`（2×11 bit + 10 bit 保留），而不是 64-bit 四极值；理论上可压到 22 bit/线（约 8.25 MiB），但 32-bit 对齐、可原子读写、COW 简单，满配 12 MiB，默认采用。② **全 0 记录代表缺省极值 `(minBarrier=0, maxBarrier=1023)`**（全屏障线与“仅两端有屏障”的线都得到此记录；极值记录不等于占用位图），与二值缺省 BARRIER 一致：未物化的根 chunk 按全屏障线解释、读作全 0；全 PASSABLE 线用常量 `EMPTY_RECORD`（每线 `lo=1024, hiGap=1024`）。这样“默认 BARRIER”与惰性零值自洽，不需要预填满表。

### 3.3 方案族与取舍（摘要）

| 方案 | 每轴/全图内存（原始设计估算） | 单点查询 | 点更新 | 二值方向/位置能力 | 结论 |
|---|---|---|---|---|---|
| 整线 1 bit | 3×1024² bits ≈ 0.4 MiB | O(1) 但**方向错误** | 需重算线 | 不能区分方向/位置 | **不可行**（§3.1 反例） |
| 整线 2 极值（本文根摘要） | **12 MiB** 满配（u32/线；22-bit 打包约 8.25 MiB 可作备选），按 chunk/哨兵惰性 | **O(1)：3 条记录**（每轴 1 条） | 极值加/删；删极值需找次极值或按脏线重建；删/重建按脏线 | 六向 + 位置预判（有/无） | **采用**（+粗格/页做定位） |
| 细页位图 + 起始粗格页扫描 + 根 presence 位 | 粗格 6 MiB + 根 presence 6 MiB + 页 | 每方向 ≤4 页 + 根 O(1) | 较简单（presence 位 OR） | 六向，但 Column 最坏 24 页探查（§5.4 对比） | 备选；**无根极值**，省 6 MiB 根摘要但多页访问 |
| 每线前缀和（`uint16`/`int`） | 1024²×1025×2B×3 ≈ 6.0 GiB | O(1) 区间和，但找最近需二分 | 点更新 O(1024)（或 Fenwick O(log)） | 可，但极重 | **不可行**（§4.6） |
| 每线字节数组 + 连续求和 | 1024²×1024×1B×3 ≈ 3.0 GiB | O(1024) 逐格/求和 | O(1) | 可但慢 | 不可行；无位图压缩 |
| 每线 Fenwick | 1024²×1024×4B×3 = 12 GiB | O(log 1024) 求和/查找 | O(log) | 可 | 不可行；常数与内存都差 |
| 每页/每线 first-last 索引（无根极值） | 每页 3 轴×256 行×2 B ≈ 1.5 KiB/页（全页 384 MiB） | 页内 O(1)，跨页仍需摘要 | 删首/尾需重建 | 可 | 较 brick 位图更占内存；**不采用**；根极值已承担全图 first-last |
| Roaring/压缩整数集 | 取决于分布，稀疏时小；稠密时接近位图+容器开销 | 需要按线范围查询；实现复杂 | 增删较贵 | 需自行组合 | 不推荐作为主索引；把压缩交给页帧 codec |
| 八叉树/稀疏体素 DAG | 节点开销大、最坏混合退化 | 方向射线需逐层下钻，深度 10 或 3 层 | 路径复制 | 可 | 不采用；固定 16/64/1024 分层缓存友好、可预测 |
| RLE 页载荷（替代位图） | 规则长条时很小；随机差 | 需解码整页 | 改 RLE 较贵 | 可 | 可选页编码/交给 zstd；默认 brick 位图（§4.6、§6） |

> 上表内存与工程判断多为 `【设计选择】/【推断】`；128 MiB、12 MiB、6 MiB、6.0 GiB、12 GiB 等算术为 `【事实】`。详细比较与推导见 §4.6；`docs/research/starmap-notes.md` 仍是旧三值推导，**只作历史参考**，其三值/24 MiB/12 MiB/260 MiB 数字不再引用。

### 3.4 数据金字塔与冷/热边界（Mermaid 图 1）

```mermaid
flowchart TD
    subgraph COLD["冷存档 .sbm v2（落盘；压缩；必须可独立恢复二值占用/Column）"]
        H["Header 320 B：magic SBM2 / formatVersion=2 / sector / worldOrigin /<br/>policyHash / blockStateMappingHash / revision / generation / requiredFeatures"]
        D["页目录 262,144 × u32：<br/>ALL_BARRIER(0，缺省) / ALL_PASSABLE(1) / MIXED(2) + MIXED frame offset"]
        PF["MIXED 页帧：512 B PASSABLE 位图（1=PASSABLE）<br/>codec + CRC32C；无 pageFlags、无 unknown 位图；隐式页不落负载"]
        H --> D --> PF
    end
    subgraph HOT["热快照 StarMapSnapshot（可从冷存档+页重建；可丢弃）"]
        LE["根线双极值摘要 1024³：3 轴 × 1024² × u32 = 12 MiB<br/>minBarrier / maxBarrier（32×32 线/chunk = 4 KiB；null=全屏障，EMPTY_CHUNK=全空）"]
        CB["粗格柱体屏障存在位 64³ × 4096：3 轴 × 4096 × 1 bit = 1.5 KiB/粗格 = 6 MiB<br/>+ 粗格状态 ALL_BARRIER/ALL_PASSABLE/MIXED（null=全屏障，单例=全 PASSABLE）"]
        FP["细页 16³ PASSABLE brick 位图 64×u64 = 512 B/MIXED 页<br/>+ ALL_BARRIER/ALL_PASSABLE 隐式状态；缺省页=ALL_BARRIER"]
        LE -->|"columnAt：3 次记录读取，O(1)"| Q["ColumnQuery：六位 hitMask"]
        LE -->|"有无屏障预判"| NB["nearestBarrier / raySegments"]
        CB -->|"跳过 64 格块并定位"| NB
        FP -->|"16-bit 行掩码 / 首个屏障"| NB
        FP -.->|"加载或重建"| CB
        CB -.->|"加载或重建"| LE
    end
    COLD -->|"载入：校验 → 重建摘要 → 发布"| HOT
```

- `【设计选择】` 冷存档**不**持久化粗格/根摘要（可选 cache 也不默认保存）：它们是派生数据，若算法/格式版本变化可安全重建。必须落盘的是：页状态目录、MIXED 页的 PASSABLE 位图、revision、policyHash、mappingHash、格式/尺寸、摘要/校验和。
- `【设计选择】` 粗格摘要与根线极值可**惰性分配**：缺省粗格（`null`）= 整粗格 ALL_BARRIER；全 PASSABLE 粗格引用共享单例；根 chunk `null` = 全部根线全 0 记录（全屏障），`EMPTY_CHUNK` 哨兵 = 全部 `EMPTY_RECORD`（无屏障）；只有“非均匀/被屏障触及”的粗格与根 chunk 需要分配。满配数字是上界；均匀域（全 BARRIER 或全 PASSABLE）与典型稀疏域远低（§7）。
- `【待确认】` 若 04 选择“把粗/根摘要作为可重建 cache 存进 `.sbm` 以加速启动”，需要额外校验版本、哈希与一致性，并明确损坏时丢弃 cache 退回重建；本文默认不存，优先简单正确。

### 3.5 全空 / 全满 / 混合的准确含义（二值）

> 术语对齐 01 §1：“全空”= 无屏障（全 PASSABLE）；“全满/全实”= 全 BARRIER；“混合”= 两者都有。存储/格式用 `ALL_PASSABLE` / `ALL_BARRIER` / `MIXED`。

- **全 PASSABLE 跳过（无屏障）：** 一条全 PASSABLE 根线的记录是 `EMPTY_RECORD`（`lo=1024, hiGap=1024`）；`columnAt` 两向都 MISS；`nearestBarrier` 由根极值预判无屏障，O(1) 返回空，不读任何页；`raySegments` 直接得到整段到边界。页状态 `ALL_PASSABLE` 不分配位图；整粗格全 PASSABLE 可用共享单例；全空根 chunk 可用 `EMPTY_CHUNK` 哨兵，不物化 4 KiB。
- **全 BARRIER 立即命中（默认）：** 一条全 BARRIER 根线的记录为全 0（`lo=0, hiGap=0`，即 min=0,max=1023）；对任意内部 `p`，两侧只要方向非空就 HIT（边界方向仍 MISS）。`columnAt` 不需要读位图；`nearestBarrier` 在起始页/粗格为 ALL_BARRIER 时直接返回 `p+d`（距离 1，若该方向在 W 内）；全 BARRIER 页的屏障行掩码恒为 `0xFFFF`。**缺省（`null`）粗格/根 chunk 就是这种全屏障默认**，整域全 BARRIER 不需要任何粗摘要/根数组。
- **混合下钻：** 只有根极值表明该方向存在屏障、且需要**位置**（`nearestBarrier`/`raySegments`）或更新摘要时，才下钻到粗格柱体位与细页行掩码。`columnAt` 的 `hitMask` 永不下钻（因为双极值已是精确的充分统计量）。下钻的最坏页探查上界见 §5.4。

---

## 4. 位图、位序与细页布局；与“连续求和”等方案比较

### 4.1 细页状态模型与载荷

每个细页 4096 格。字段/不变量（`【设计选择】`，语义由 §2.5 固定）：

| 页状态 | 条件 | 载荷 | PASSABLE 行掩码 | BARRIER 行掩码 |
|---|---|---|---|---|
| `ALL_BARRIER`（缺省/未出现页） | `passableCount=0` | 无 | `0x0000` | `0xFFFF` |
| `ALL_PASSABLE` | `passableCount=4096` | 无 | `0xFFFF` | `0x0000` |
| `MIXED` | `1 ≤ passableCount ≤ 4095` | 512 B **PASSABLE 位图**（`64×u64`，1=PASSABLE） | 由 brick 位图提取 | `(~passableMask) & 0xFFFF` |

- `【事实】` 一个页只需一个计数：`passableCount = Σ popcount(passableWords[i])`（可由位图派生；`barrierCount = 4096 − passableCount`）。**没有 unknownCount、没有 barrierCount 与 unknownCount 的互斥检查**；位图是 PASSABLE 集合的成员位，`BARRIER` 是补集。
- `【设计选择】` **PASSABLE 极性（1=PASSABLE）** 由 ADR-006 §2 固定：显式记录 PASSABLE 集合，其余默认 BARRIER；`1` 表示“在 PASSABLE 列表中”。查询需要的屏障行掩码由 `~passMask & 0xFFFF` 取得；对 `ALL_PASSABLE` 页为 0，对 `ALL_BARRIER` 页为 `0xFFFF`——与全空跳过/全满立即命中的直觉一致。旧 v1 的 barrier 位图与 unknown 位图作废。
- `【事实】` `MIXED` 页的 canonical 条件：`1 ≤ passableCount ≤ 4095`（至少一个 PASSABLE、至少一个 BARRIER）。`passableCount=0` 必须折叠为 `ALL_BARRIER`；`passableCount=4096` 必须折叠为 `ALL_PASSABLE`；已发布快照中不存在非 canonical `MIXED`。`ALL_BARRIER`/`ALL_PASSABLE` 页无位图、无页帧。缺省页 = `ALL_BARRIER`。
- `【设计选择】` `MIXED` 页的元数据目标 ≤32 B（状态/引用/计数/标志；实现可用并行原始数组/arena 避免每页对象头开销）。账本按 32 B/混合页计入（§7）。**没有逐格对象**；全 PASSABLE/全 BARRIER 区域不分配位图。
- `【事实】` 一个格只有两种对象（PASSABLE / BARRIER）；位图 1 bit/格只是 `P ⊆ W` 的成员位，不是三值编码，也没有逐格列表项。
- `【事实】` 页载荷只有一种形状：MIXED 的 512 B PASSABLE 位图。v2 不需要 `pageFlags`（旧 `hasBarrierBitmap`/`hasUnknownBitmap` 删除），也不需要 unknown 位图；全隐式页零载荷。

### 4.2 4³ brick 位图：布局、位序与公式

`【设计选择】` 一个 `MIXED` 页的 **PASSABLE 位图**存为 `long[64]`（512 B），1=PASSABLE。把 16³ 页分成 **4×4×4 = 64 个 4³ 微块（brick）**，每个 micro-block 恰好一个 64-bit word。令页内坐标为 `x,y,z ∈ [0,16)`：

```
bx = x >> 2,  by = y >> 2,  bz = z >> 2        // 微块坐标（0..3）
wordIndex = bx | (bz << 2) | (by << 4)         // 0..63
bitInWord = (x & 3) | ((z & 3) << 2) | ((y & 3) << 4)   // 0..63
bit = 1L << bitInWord
```

- 于是每个 4³ 微块中：`x&3` 是最低 2 位（连续 4 位 = 一条沿 X 的 4 格小段）；`z&3` 占 bit 2–3；`y&3` 占 bit 4–5。`wordIndex` 中 `bx` 最快，其次 `bz`，再 `by`。
- `【事实】` 设 PASSABLE 位图 `long[] w`，页内格 `(x,y,z)` 为 PASSABLE 当且仅当 `(w[wordIndex] & bit) != 0`；为 BARRIER 当且仅当该位为 0。置位/清位只改**一个 word**：`w[wordIndex] |= bit` / `&= ~bit`。**没有第二个 unknown 位图**，同一坐标不会同时出现在两套位图里。
- `【事实】` 位序在内存中为 word 内 bit 0..63；落盘按 64-bit little-endian 写（§6.3）。Java 的 `long` 位操作与 `Long.numberOfTrailingZeros` 等无需关心字节序；跨语言读盘需按 little-endian 解析。
- **验证状态：** 上述 `wordIndex/bitInWord` 公式与行掩码推导来自第一轮研究脚本（当时验证的是“屏障位图 + 未知位图”三值布局），**不是生产测试**。几何/位序公式不变；极性改为 PASSABLE 后，迁移实现**必须重跑**随机页与逐格暴力对照（§10.1 A），旧脚本结果不验证二值文档。

**例子（页内 `(5,2,7)` 为 PASSABLE，其余 BARRIER）：** `bx=1, by=0, bz=1` → `wordIndex = 1 | (1<<2) | 0 = 5`；`bitInWord = 1 | (3<<2) | (2<<4) = 1+12+32 = 45`。只置这一位时，`w[5] = 1L<<45 = 0x0000_2000_0000_0000`；三条轴的 PASSABLE 行掩码各自只含对应坐标的 1 位：X 线（`y=2,z=7`，局部 x=5）→ `0x0020`；Y 线（`x=5,z=7`，局部 y=2）→ `0x0004`；Z 线（`x=5,y=2`，局部 z=7）→ `0x0080`。对应的 **BARRIER 行掩码** 是各自取反：`0xFFDF`、`0xFFFB`、`0xFF7F`（`~mask & 0xFFFF`）。这些值由下面的提取公式直接得到。

### 4.3 从 brick 位图提取 16-bit 行掩码（三轴各 4 次字读取）

记 `u,v` 为轴上两垂直局部坐标（与 §5.1 的表一致：X 轴 `(u,v)=(y,z)`；Y 轴 `(u,v)=(x,z)`；Z 轴 `(u,v)=(x,y)`）；`passMask` 的 bit `t` 表示该页内 `t` 位置（0..15）为 PASSABLE。所有 `w` 是 PASSABLE 位图的 `long`。**BARRIER 行掩码为 `barrierMask = (~passMask) & 0xFFFF`。**

**X 线（固定 `u=y, v=z`，`t=x`）：**

```
base = ((z >> 2) << 2) | ((y >> 2) << 4)     // = (bz<<2)|(by<<4)
o    = ((y & 3) << 4) | ((z & 3) << 2)
mask = 0
for bx in 0..3: mask |= (int)((w[base + bx] >>> o) & 0xFL) << (4*bx)
```

`base+0..3` 是连续 4 个 word（`bx` 在低 2 位）。4 次读取 + 移位/或。

**Y 线（固定 `u=x, v=z`，`t=y`）：**

```
bx = x >> 2; bz = z >> 2; o = (x & 3) | ((z & 3) << 2)
mask = 0
for by in 0..3:
    ww = w[bx | (bz << 2) | (by << 4)]            // 步长 16 words
    t  = (ww >>> o) & 0x0001_0001_0001_0001L       // y&3 的 4 位位于 o+16*(y&3)
    nib = (int)((t | (t >>> 15) | (t >>> 30) | (t >>> 45)) & 0xFL)
    mask |= nib << (4*by)
```

**Z 线（固定 `u=x, v=y`，`t=z`）：**

```
bx = x >> 2; by = y >> 2; o = (x & 3) | ((y & 3) << 4)
mask = 0
for bz in 0..3:
    ww = w[bx | (bz << 2) | (by << 4)]            // 步长 4 words
    t  = (ww >>> o) & 0x1111L                       // z&3 的 4 位位于 o+4*(z&3)
    nib = (int)((t | (t >>> 3) | (t >>> 6) | (t >>> 9)) & 0xFL)
    mask |= nib << (4*bz)
```

- `【事实】` 三轴都只需 **4 次 64-bit word 读取**与常数次移位/掩码/或；不需要遍历 16³ 格，也不需要对整页转置。
- `【事实】` 函数 `passLineMask(page, axis, uLocal, vLocal)` 对 `ALL_PASSABLE` 直接返回 `0xFFFF`、对 `ALL_BARRIER` 返回 `0x0000`、对 `MIXED` 才按上述公式读位图；`barrierLineMask = (~passLineMask) & 0xFFFF`。`uLocal,vLocal ∈ [0,16)` 是页内局部坐标（全局坐标 `& 15`），不是块坐标。
- `【推断】` 对 `MIXED` 页的每次行查询，X 线最便宜（连续 4 word，可用一次 256-bit 向量载入）；Y/Z 需 ALU 压缩，但都是常数；具体每条指令的常数应在 05 的基准中比对各布局（§4.4）。
- 若同一页要连续提取同一轴的多条线（例如批量更新/校验），可整页按轴转置一次（256 条线，3×512 B），但这是可选优化；单次 Column 查询**不需要**页内行掩码（§5.3），所以不需要为查询做整页转置。
- 没有 unknown 位图；`barrierMask` 的补集关系由上面的 `~passMask` 直接给出；不分配/不读取第二套位图。

### 4.4 为什么选 4³ brick，而不是 plain x-fastest 或三轴副本

| 布局 | 每混合页内存 | 沿 X 取 16-bit 行掩码 | 沿 Y | 沿 Z | 更新 1 格 | 说明 |
|---|---|---|---|---|---|---|
| plain x-fastest（`x` 为低 4 位） | 512 B | 1 次 word 读 + 移位 | 16 次 word 读（步长 4 word，1 位/word） | 4 次 word 读 + 压缩 | 1 个字 | X 极快，Y 慢；三轴不平衡，Y 需 16 次 gather |
| 三轴各存一份位图（X/Y/Z 各 512 B） | 1,536 B（3×） | 1 次 | 1 次 | 1 次 | 3 个字（三份） | 查询最快但内存/冷存档 3×；非本设计 |
| **4³ brick（本文）** | **512 B** | **4 次连续 word** | **4 次（步长 16）+ 压缩** | **4 次（步长 4）+ 压缩** | **1 个字** | 三轴平衡，无冗余存储；Y/Z 多几条 ALU 指令 |
| 逐线 first/last 数组（每页 3×256 项） | ≥1.5 KiB（索引） | O(1) 查询但删极值需扫 | 同 | 同 | 需要维护首尾 | 内存大于位图；只适合做派生 cache（未采用） |

- `【设计选择】` 4³ brick 在“三轴都要查、单页可更新、内存/冷存档要小”之间最平衡：每轴固定 4 次字读取，位图体积不膨胀，点更新只改 1 个 word。plain x-fastest 会把 Y 变成 16 次分散读，在 Column 的主路径（`nearestBarrier`）里偏向一个轴并不合理；三轴副本让冷存档/热内存直接 ×3，而且写放大 3 倍。
- `【推断】` 如果实测显示 Y/Z 的压缩指令成为常数瓶颈，可选的后续优化是：(a) 仅对热页缓存按轴转置的 16-bit 行掩码；(b) 使用带 BMI2 `PEXT` 的原生/向量实现（06 调研；首版不依赖）；(c) 重新评估三轴副本在热区（不是全部页）的局部使用。**当前不在基线中**。
- 二值化后每混合页仍 512 B（只有一个 PASSABLE 位图）；旧三值“可选第二套 512 B unknown 位图”消失，最坏页载荷减半（§7）。

### 4.5 16-bit 行内区间测试：`above` / `below` + 前导/尾随零

在起始/跨页的页内射线查询中，需要判断 **BARRIER 行掩码** `m`（16 位，bit `t` 对应局部坐标 `t`）在给定方向、给定“上一格局部坐标” `t` 之后是否有置位，并可能求最近置位下标：

```
// t ∈ [-1, 15]；t=-1 表示从页外正向进入（整个行都在射线内）
above(m, t) = m & ((0xFFFF << (t + 1)) & 0xFFFF)          // 严格大于 t 的位
// t ∈ [0, 16]；t=16 表示从页外负向进入（整个行都在射线内）
below(m, t) = m & ((1 << t) - 1)                          // 严格小于 t 的位
```

- 正向（`+a`）：`cand = above(m,t)`；`cand != 0` → 该页内存在屏障；最近局部坐标 `idx = Integer.numberOfTrailingZeros(cand)`（`tzcnt`）；距离 = `idx - t`。进入页时参数 `t=-1` 得整行 `cand=m`；若 `m=0` 无命中。
- 负向（`−a`）：`cand = below(m,t)`；`cand != 0` → 存在屏障；最近局部坐标 `idx = 31 - Integer.numberOfLeadingZeros(cand)`（`msb` / `lzcnt`）；距离 = `t - idx`。进入页时 `t=16`。
- `【事实】` `t` 的有效范围保证 Java `int` 移位安全：`t+1 ∈ [0,16]`；`(0xFFFF << 16) & 0xFFFF = 0`；`(0xFFFF << 0) & 0xFFFF = 0xFFFF`；`(1<<16)-1 = 0xFFFF`。没有任何 32 位移位溢出（Java 只取低 5 位，`1<<16` 仍在 int 内）。
- `【事实】` 首/末置位测试就是“前导零/尾随零”指令的应用：`numberOfTrailingZeros` 得到最小的置位下标（正向前缀的终点），`numberOfLeadingZeros` 得到最大置位下标（负向）。不需要“连续求和”或逐位循环。
- `【事实】` 对于 `pageState=ALL_BARRIER` 的页，屏障行掩码直接按 `0xFFFF` 处理，无需读位图；`ALL_PASSABLE` 页屏障行掩码为 `0x0000`；只有 `MIXED` 才需要 §4.3 的 PASSABLE 提取再取反。这把“全满立即命中/全空跳过”变成算术上的整行掩码，不需要特判每个坐标；也不再有 unknown 页的 `0xFFFF` 特例。
- `【事实】` 同一页内多个不同行（固定不同的 u,v）共享 word 数据；提取函数必须按 `(axis,u,v)` 正确选择公式，且 `u,v` 是**页内**局部坐标 `0..15`（全局坐标 `& 15`），不是块坐标。常见 off-by-one 风险点列在 §10 与研究笔记。

### 4.6 与用户设想的“连续求和”、前缀和及相关方案比较（对应 00 引用 §4）

用户曾设想：沿射线把屏障值放在连续数组里，遇到全空区块直接跳过、用求和判断是否全空；复杂区块才提高分辨率。这个直觉是**正确的分层射线求交**，但要落成 1024³ 存储，需要比较“怎么表示一条线/一个块”的成本。下面把相关方案放一起：

**(a) 连续数组求和 / 计数：**

- 若每条根线用 `byte[1024]` 存 0/1 并每次 `sum` 或 `any`：查询 O(1024) 逐格读；全图 3 轴若各存一份为 `3 × 1024² × 1024 B = 3.0 GiB`（`【事实】`）。即使只存一轴，也 1 GiB，且只能回答该轴；查询慢 128 倍于 1-bit 位图（按位宽）。
- “求和为 0 ⇒ 全空”在数值上正确，但用 64-bit word 的 `== 0`/`OR` 一次即可判断 64 格；用 `sum` 还要防溢出、逐元素读取。对**存在性**问题，位运算严格优于算术求和：全空 = `word == 0`；全满 = `word == ~0L`；区间 = 掩码后 `!= 0`；最近 = `tzcnt/lzcnt`。
- 连续求和的唯一优势是可做“计数/密度”查询；本项目的 Column 与 seal 语义只关心存在性，不关心密度（外壳质量公式是以后另定，Q-10）。因此**不建议**把求和放进查询关键路径。

**(b) 前缀和（prefix sum）：**

- 每条根线存 1025 个 `uint16` 前缀和：`1024² × 1025 × 2 B × 3 轴 ≈ 6.0 GiB`（`【事实】`）；`int` 则 12 GiB。单点更新要让该线其后所有前缀项 +1/-1，O(1024)（或引入 Fenwick 变 O(log)）；查询区间 O(1) 但**找最近屏障**仍需二分查找（每方向 O(log²) 或 O(log) 的 Fenwick find）。二值化后不再需要为 unknown 另存两套结构，但内存、更新、常数仍全面劣于紧凑位图+极值。**不可行**作为全图索引。
- “前缀和”思想在**分层**里可以用：粗格/根的 1-bit 存在性摘要就是“整段是否有”的近似前缀信息；根线极值进一步把整线的存在性压缩为 2 个值。但它们不是逐格前缀和，而是针对本题二值存在性语义的充分统计量。

**(c) Fenwick / 每线树状数组：**

- 每根线 1024 个 `int`：`1024² × 1024 × 4 B × 3 = 12 GiB`；单点 O(log 1024)=10 次；查询区间 O(log)，定位需额外二分。与 `【事实】` 的 128 MiB 原始 PASSABLE 位图相比高 96 倍；查询比 4 次字读取的 brick 位图慢。**不建议**。

**(d) 前缀/后缀极值（本文根线极值）：**

- 只存 `min/max`（**仅屏障一对**），每线 2×11 bit → 32-bit 记录 → 3 轴 12 MiB；查询整线方向存在性 O(1)；更新：加格 O(1) 更新极值，删到极值需找次极值（用粗格摘要+细页下钻，最坏 ≤16 个粗格位 + ≤8 页），或按脏线重建。**这是本文采用方案**；它本质上是“为存在性语义定制的、非逐格的前缀/后缀极值摘要”，不是普通前缀和。
- 优点：Column `hitMask` 只需 3 条记录；缺点：比“仅 root presence（6 MiB）”多 6 MiB 和更新维护；收益是消除 Column 的页探查。详见 §5.2、§5.7 与热账本 §7。
- 理论上 22 bit/线可再省约 3.75 MiB（8.25 MiB），但 32-bit 对齐/COW/原子读写更简单；默认 32-bit。

**(e) 每线 first/last 的“首尾索引”替代 bitmaps：**

- 若只存每线首尾（而不存格位图），可以回答 Column 的 HIT/MISS（同根极值），但**无法**回答“首个屏障的确切位置”“受影响段长度”“区间内还有没有第二个屏障”以及更新后继/前驱搜索；仍需位图/行掩码。故位图是必需的，首尾极值只是派生摘要。

**(f) RoaringBitmap / 压缩整数集合 / 八叉树 / RLE：**

- Roaring 面向稀疏整数集合，适合“有哪些屏障坐标”的集合查询；但按射线做区间存在性/首个位置需要 `floor/ceiling` 或按线分组，1024³ 的三维坐标集合本身很大且访问模式随机；容器开销在混合/稠密时接近位图，不能带来简单性。**不推荐作为主存储**；页帧压缩（zstd）已能获得大部分实际空间收益（06 可进一步评估）。
- 八叉树/稀疏 DAG 在空区域压缩上很好，但方向射线要逐层下钻、节点对象开销与最坏混合退化；本设计固定 16³/64³/1024³ 分层 + 隐式状态，更易预测与缓存友好，且与 MC subchunk 对齐。
- RLE 对规则长条（例如整面墙）友好；但对随机/半随机分布退化，解码需整页；可用作**页载荷的可选编码**（在 zstd 之外/之内），默认位图简单；是否值得由 05/06 的压缩实验决定（§7.6）。
- **结论：** PASSABLE 位图（brick，1=PASSABLE；屏障取反）+ 根线双极值 + 粗格 1-bit 屏障摘要；以位运算/前导零替代连续求和；不采用逐格前缀和/Fenwick；压缩交给页帧 codec。

### 4.7 原生、向量化与内存布局的机会（先测量后使用）

- `【设计选择】` 基线**纯 Java 21、零运行时第三方依赖**（与 00 D-11 一致）：`long[]`/原始数组、`int[]`（根记录 u32）、`Integer.numberOfTrailingZeros/numberOfLeadingZeros`、`Long.bitCount`、`CRC32C`、`MessageDigest`、`Deflater/Inflater`、`ServiceLoader` 都在 JDK 内。
- `【推断】` 可能值得做的优化（均待 05 profile 决定）：
  1. **平面化/arena：** 细页 PASSABLE 位图放在连续 `long[]` 或分块页池；根线记录 3 个 `int[]`（或分块数组，12 MiB 满配）；粗格 3×64 个 `long` 连续（1.5 KiB/粗格）；避免每页/每粗格 Java 对象头与指针追逐。读取热路径无分配（除 `ColumnResult`/`ColumnMask` 小值对象，JIT 可能标量替换）。
  2. **整页整轴行掩码提取：** 批量更新/校验时，把页的 X/Y/Z 三轴行掩码一次生成（3×256×u16=1.5 KiB 临时），比逐行调用省重复读取；但 Column 不读页，收益只在更新/加载/射线段批量查询。
  3. **向量化/SIMD：** 批量“找下一个屏障/下钻”时，对多个页/多条线做 256/512-bit 并行 `OR`/位扫描；或用原生 `PEXT` 加速 Y/Z 行掩码。收益需以真实调用分布证明；单次 `columnAt` 已是 3 次 load，SIMD 无可乘之机；`nearestBarrier` 的每方向 ≤8 页探查也未必摊得回 JNI/FFM 开销。
  4. **原生压缩：** zstd-jni / lz4-java 仅通过可选 SPI；只影响保存/加载，不在查询路径。安全问题、许可证、离线可用性由 06 调研；核心必须无原生依赖也能构建与运行（`RAW`/`DEFLATE` 回退）。
  5. **GPU：** 单次 Column/更新是小粒度、分支/指针密集型；GPU 很可能不划算。仅大规模全量重建、批量压缩、离线校验才可能评估；首版不考虑（06 详细评估）。
  6. **内存序/对齐：** `long[]` 自然 8 B 对齐；根记录按 u32/4 B 对齐、chunk 4 KiB；粗格 1.5 KiB 摘要 + 页引用可按 cache line 对齐；页位图 512 B 对齐到 64 B。不必为这些提前复杂化；列入 benchmark 变量。
  7. **更小的根 chunk：** 当前 32×32 线/chunk = 4 KiB；若 COW/GC 需要，可改 16×16 线/chunk = 1 KiB（单格最多 3×1 KiB 复制，但顶层引用 4×）；或 22-bit 紧凑打包（8.25 MiB，代价：跨字读写、不能单 u32 原子写、COW 复杂）。均为候选，不在基线。

> 以上是“可尝试的机会”，**不是**已测结论。06 负责第三方库/原生/GPU 的可行性、许可证与实测建议；05 负责基准设计。若 profile 显示 Column 已经主导于 seal 的其他开销，就不应对存储做复杂向量化。

---

## 5. 分层摘要、Column 查询、最近屏障与受影响射线段

### 5.1 细页 → 粗格：只保留屏障存在位（轴向压缩第 2 层）

`【设计选择】` 粗格（coarse cell）为 `64³` 方块。对每个粗格、每条轴，固定另外两轴后，从粗格一个面穿到对面面是一条 **64 格柱体（pillar）**；每轴有 `64×64 = 4096` 条柱体。粗格摘要对每轴每柱体只存 **1 个屏障存在位**（没有 unknown 位）：

- `coarseBarrier[coarseId][axis][pillar]`：该 64 格柱体中至少有 1 个 `BARRIER`。
- **没有 `coarseUnknown`、没有未知柱体位**；屏障存在位的补集（整根柱体全 PASSABLE）不需要另存 unknown。

编码：每粗格每轴 4096 bit = 64 个 `long`；3 轴共 `3×64 = 192` 个 `long` = `1,536 B = 1.5 KiB`/粗格。全图 4096 个粗格满配 `4,096×1,536 B = 6,291,456 B = 6 MiB`（`【事实】`）。索引：

- 轴与垂直坐标：`X: u=y, v=z`；`Y: u=x, v=z`；`Z: u=x, v=y`；
- 粗格内的局部柱体编号：`pillar = (u & 63) | ((v & 63) << 6) ∈ [0,4096)`；
- 位地址：`word = pillar >>> 6`（0..63），`bit = pillar & 63`；`coarseBarrier[coarseId][axis][word]` 的第 `bit` 位；
- 粗格坐标：`X: (cx,cy,cz) = (c, u>>6, v>>6)`；`Y: (u>>6, c, v>>6)`；`Z: (u>>6, v>>6, c)`；`coarseId = cx | (cz << 4) | (cy << 8)`（与 `Geometry.coarseCellIndex` 一致）。

`【事实】` 不变量：`coarseBarrier[coarseId][axis][pillar] = 1` 当且仅当沿该轴该粗格的 4 个细页中，至少一个页的 **BARRIER 行掩码**（对同一 `(u&15,v&15)` 局部线）非零；等价地，4 个页的 PASSABLE 行掩码不全为 `0xFFFF`（因为行是全 PASSABLE 当且仅当 PASSABLE 掩码 16 位全 1）。它是 4 个页对应行掩码的 OR 是否非零。这个摘要只回答**整根 64 格柱体**是否存在屏障。

**隐式粗格与哨兵（`【设计选择】`）：** 每粗格的状态由 64 个页状态聚合而成：`ALL_BARRIER`（64 页全 ALL_BARRIER）、`ALL_PASSABLE`（64 页全 ALL_PASSABLE）、`MIXED`（其他）。

- `coarseTop[4096]` 为 `null` ⇒ 该粗格为 `ALL_BARRIER`（缺省），其 `coarseBarrier` 的 `3×64` 个 `long`（12,288 位）全部按 1 解释；不分配 bucket，不占 1.5 KiB。
- 全 `ALL_PASSABLE` 粗格可引用一个**共享的 `ALL_PASSABLE` 粗格单例**（64 页皆 ALL_PASSABLE，`coarseBarrier` 全部为 0）；不逐粗格分配 1.5 KiB。
- 其余（`MIXED`）粗格分配 `CoarseBucket`：64 个页槽（状态 + MIXED 页引用）+ `3×64` 个 `long` 屏障位 + 计数/标志，按 §7 估算 `1,536 + (544..800) = 2,080–2,336 B`/桶；满配 4096 个桶约 `8.1–9.1 MiB`（含 6 MiB 粗摘要）。
- 写入/COW 时：从 `null` 或共享单例“物化”为可写 bucket（复制 64 页槽、初始化/重算 1.5 KiB 位图）；一个粗格变为均匀状态后可选折叠回 `null`/单例（正确性只要求桶内位与页一致，不强制即时折叠）。

> **重要限制（正确性关键）：** 粗格 1-bit 柱体摘要不能用于以粗格内部某点 `p` 为起点的“该点之后”的方向判断：屏障可能在 `p` 的反侧。它只对以下两种用途成立：  
> (a) `p` 所在粗格**之外**的粗格：射线从面进入、穿过整条 64 格柱体；  
> (b) 粗格被当作整体跳过/定位（从粗格面进入）时的下钻。  
> `columnAt` 甚至不需要它（根线极值已经精确回答方向问题）；`nearestBarrier` 用它跳过后续粗格并定位第一个含屏障粗格。把 1-bit 摘要直接当 Column 的方向位是 §3.1 反例的粗格版本，必须避免。

`【设计选择】` 可选加速：另存根层 16-bit **屏障存在 mask**（每轴每条根线 16 个粗格位，每线 2 B；`3×1024²×2 B = 6 MiB`），让 `nearestBarrier` 的“后续粗格扫描”从 ≤15 次柱体位检查变为 O(1) 的 `ctz` 定位。**默认不存**：根线极值已能判定“有没有屏障”；定位时扫 15 个粗格位是很小的常数。是否加这 6 MiB 由 benchmark 决定（§7.1、研究笔记）；旧“根 presence 12 MiB”是“barrier+unknown 各 2 B/线”，二值化后减半。

- `【设计选择】` 粗格状态（`ALL_BARRIER`/`ALL_PASSABLE`/`MIXED`）是由 64 个页状态派生的快捷方式/表示；查询与下钻的最终正确性以页状态与位图为准。`null`/单例/分配桶三种表示都必须满足同一不变量。
- `【事实】` 摘要位与页位数必须保持一致；测试用“从全部页重建摘要”的参考函数与增量维护结果对比（§10、附录 A）。

### 5.2 根线双极值摘要（1024³ 根摘要；`columnAt` 的 O(1) 主路径）

**定义。** 对轴 `a∈{X,Y,Z}` 与垂直坐标 `(u,v)`（`X: u=y,v=z`；`Y: u=x,v=z`；`Z: u=x,v=y`），根线 `L(u,v)` 是坐标 `a ∈ [0,1024)` 的全部 1024 格。定义（不存在屏障时用哨兵）：

```
lo(L)      = min { c_a | κ(c)=BARRIER }，不存在则 1024
maxBarrier = max { c_a | κ(c)=BARRIER }，不存在则 NONE
hiGap(L)   = 1023 − maxBarrier(L)，不存在则 1024
```

**方向判定（`【事实】`，由 §3.2 推导）：**

| 方向 | `HIT` 当且仅当 | 等价的编码比较 |
|---|---|---|
| `+a` | `maxBarrier(L) > p_a` | `hiGap < 1023 − p_a` |
| `−a` | `minBarrier(L) < p_a` | `lo < p_a` |
| 否则 | `MISS` | — |

- 比较都是严格不等式：中心 `p` 自身被自动排除；`p_a = 0` 时 `−a` 的 `lo < 0` 永假；`p_a = 1023` 时 `+a` 的 `hiGap < 0` 永假（空射线 = MISS）。空线 `lo=hiGap=1024` 对任何 `p_a` 都不满足 HIT。
- 没有第三态，也没有“先判 HIT 再判 UNKNOWN”：每个方向由对应极值直接 HIT/MISS。
- `starClosed` 的纯摘要形式：`sealClassAt(p)==PASSABLE` 且对三轴都有 `lo(L) < p_a && hiGap(L) < 1023 − p_a`（即两向都 HIT）。这把“六向 HIT”化简为三次轴条件；`ColumnResult` 仍逐向给出六位 `hitMask`。

**32-bit 记录编码（`【设计选择】`；可实现细节可调，但语义必须等价）。** 摘要语义上仍只是 `(minBarrier, maxBarrier)` 两个极值；`hiGap` 是 `maxBarrier` 的等价编码，用于让“全 0 = 缺省极值 `(0,1023)`（全屏障线的摘要）”成立（§5.2 末）：

| 位 | 字段 | 编码 |
|---|---|---|
| 0..10（11 bit） | `lo` | `minBarrier` 坐标 0..1023；`1024` = 不存在屏障 |
| 11..21（11 bit） | `hiGap` | `1023 − maxBarrier`（0..1023）；`1024` = 不存在屏障 |
| 22..31（10 bit） | 保留 | 必须为 0（v2 写入 0；读取忽略） |

- **全 0 记录 = 缺省极值 `(0, 1023)`（`FULL_RECORD`）：** `0x0000_0000` 解码为 `minBarrier=0, maxBarrier=1023`。全屏障线得到此记录；“只在 0 与 1023 有屏障”的线也得到同一极值记录——**极值记录只编码 `(min,max)`，不能反推整线全屏障**。它与“只记录 PASSABLE、其余默认 BARRIER”的二值缺省一致：**未物化的根 chunk 按全屏障线解释、读作全 0 记录**，不需要预填或特殊标记。**`FULL_RECORD = 0x0000_0000`。**
- **空线记录：** `lo=1024, hiGap=1024` → `EMPTY_RECORD = 1024 | (1024 << 11) = 0x0020_0400`（`【事实】`）。全 PASSABLE 线/无屏障线使用它。
- 读字段：`lo = rec & 0x7FF`；`hiGap = (rec >>> 11) & 0x7FF`；`maxBarrier = (hiGap == 1024) ? NONE : 1023 − hiGap`。写入时确保保留位为 0。
- 为什么用 `hiGap = 1023 − maxBarrier` 而不是 `maxBarrier+1`：使“全 0”天然表示缺省全屏障线的极值 `(0,1023)`，而空线/无屏障用非零哨兵 `EMPTY_RECORD`。这使惰性零 chunk、默认 BARRIER、COW 物化三者自洽（S-13）。注意零记录仍只编码极值，不代表位图全屏障。

**根线表与分块：**

- 根线表：每轴一个 `int[]`/u32 数组，逻辑长度 `1024×1024 = 1,048,576`；索引 `lineId = (u << 10) | v`。三轴满配 `3×1,048,576×4 B = 12,582,912 B = 12 MiB`（`【事实】`）。
- **chunk（32×32 根线）：** `chunkId = ((u >> 5) << 5) | (v >> 5)`（0..1023），`offset = ((u & 31) << 5) | (v & 31)`（0..1023）；每块 `1024×4 B = 4 KiB`，每轴 1024 块，三轴共 3072 块。
- **哨兵与惰性（S-13）：** `rootTop[axis][chunkId]` 为 `null` ⇒ 该 chunk 的 1024 条线按缺省全屏障线解释、读出 `FULL_RECORD`（全 0）；为共享 `EMPTY_CHUNK` 哨兵 ⇒ 1024 条线全为 `EMPTY_RECORD`（全无屏障）；否则为已分配 `int[1024]`，其中全 0 项 = `FULL_RECORD`（`min=0,max=1023`；可能来自整线全屏障，也可能仅两端有屏障）。未触及的 chunk 不分配（读时按哨兵/默认解释）；全 PASSABLE 域可用 `EMPTY_CHUNK` 而不物化 12 MiB；全 BARRIER 域全部 `null`。满配 12 MiB；更新时只克隆受影响的 chunk（§8）。
- 判读函数：

```
int readRootRecord(axis, u, v):
    chunk = rootTop[axis][((u >> 5) << 5) | (v >> 5)]
    if chunk == null:        return 0x0000_0000        // 全屏障线
    if chunk == EMPTY_CHUNK: return 0x0020_0400        // 无屏障线
    return chunk[((u & 31) << 5) | (v & 31)]           // 全 0 项 = FULL_RECORD（min=0,max=1023）
```

- `【设计选择】` 根记录按 4 B/线直接存（32-bit），而非 22-bit 紧凑打包（约 8.25 MiB）：满配多约 3.75 MiB，但 4 B 对齐、单 `u32` 原子读写、chunk 4 KiB、COW 简单；在基准证明值得前不压。若 hot 内存/带宽吃紧，可比较 22-bit 打包或 16×16 线/chunk（1 KiB）。
- `【推断】` 根线双极值比“根 presence + 起始粗格页扫描”更强：后者 `columnAt` 最坏需 24 次页探查/六向，且需要页状态处理；极值版本把 Column 主路径降为 3 条记录读取。其代价是根摘要 12 MiB（比根 presence 6 MiB 多 6 MiB）、更新时要重建脏线极值（§5.7）以及更高的实现复杂度。对于“运行性能优先”的需求，这个取舍合理；若实测 hot 内存吃紧，可把根极值替换为根 presence（6 MiB）退回层次扫描（§5.4 备选列）。
- `【事实】` 记录的 2 个极值是对该线全部格子的**精确**摘要（证明即 §3.2 的等价条件）；空线/全屏障线的哨兵由编码定义。它们不会因查询点变化而失效，也不会像“整线 1 bit”那样丢失方向。

**例子（一维根线；`p` 为查询点，箭头上文已给编码条件）：**

| 线的屏障集合 | `lo` | `hiGap` | 记录（示例） | `p` | `+` 结果 | `−` 结果 |
|---|---:|---:|---|---:|---|---|
| 仅 `{x=0}` | 0 | 1023 | `0x001F_F800` | 8 | `hiGap=1023 < 1015`? 否 → `MISS` | `lo=0 < 8` → `HIT` |
| 仅 `{x=0}` | 0 | 1023 | `0x001F_F800` | 2 | `1023 < 1021`? 否 → `MISS` | `0 < 2` → `HIT` |
| 仅 `{x=0}` | 0 | 1023 | `0x001F_F800` | 0 | `1023 < 1023`? 否 → `MISS` | `0 < 0`? 否 → `MISS`（中心排除/边界） |
| 屏障 `{x=0, x=4}` | 0 | 1019 | `0x001F_D800` | 8 | `1019 < 1015`? 否 → `MISS` | `0 < 8` → `HIT` |
| 屏障 `{x=0, x=4}` | 0 | 1019 | `0x001F_D800` | 2 | `1019 < 1021` → `HIT` | `0 < 2` → `HIT` |
| 仅 `{x=20}` | 20 | 1003 | `0x001F_5814` | 3 | `1003 < 1020` → `HIT` | `20 < 3`? 否 → `MISS` |
| 仅 `{x=10}` | 10 | 1013 | `0x001F_A80A` | 10 | `1013 < 1013`? 否 → `MISS` | `10 < 10`? 否 → `MISS`（中心排除） |
| 全屏障（无 PASSABLE） | 0 | 0 | `0x0000_0000` | 10 | `0 < 1013` → `HIT` | `0 < 10` → `HIT` |
| 全屏障 | 0 | 0 | `0x0000_0000` | 0 | `0 < 1023` → `HIT` | `0 < 0`? 否 → `MISS`（−X 空射线） |
| 全屏障 | 0 | 0 | `0x0000_0000` | 1023 | `0 < 0`? 否 → `MISS`（+X 空射线） | `0 < 1023` → `HIT` |
| 空（全 PASSABLE） | 1024 | 1024 | `0x0020_0400` | 10 | `1024 < 1013`? 否 → `MISS` | `1024 < 10`? 否 → `MISS` |

- 表中记录值只用于核对编码；实现应先 `lo/hiGap` 解码或直接比较字段。全屏障 `p=0`/`p=1023` 的 MISS 来自空射线，而非“中心是屏障”。

### 5.3 `columnAt`：O(1) 快速路径与伪代码（二值）

**不变量（实现必须满足）：** `rootTop`/根记录与当前页内容在同一快照内一致：每条线的 `lo/hiGap` 是该线全部 1024 格的精确极值；`ColumnResult` 由这些记录按 §5.2 表计算。

```
ColumnResult columnAt(WorldPos p):
    require p in W                         // 越界抛 IllegalArgumentException，不能当全 MISS
    int hitBits = 0

    for axis a in {X, Y, Z}:
        (u, v) = perpendicular(p, a)       // X:(y,z) Y:(x,z) Z:(x,y)
        int rec = readRootRecord(a, u, v)  // null=全屏障线；EMPTY_CHUNK=空线；否则 chunk[offset]
        int pa = coordinate(p, a)
        int lo    = rec & 0x7FF
        int hiGap = (rec >>> 11) & 0x7FF
        // + 方向：maxBarrier > pa  ⇔  hiGap < 1023 - pa
        if (hiGap < 1023 - pa):
            hitBits |= bitOf(a, +1)
        // - 方向：minBarrier < pa  ⇔  lo < pa
        if (lo < pa):
            hitBits |= bitOf(a, -1)

    return new ColumnResult(new ColumnMask(hitBits))
```

- `bitOf(X,+1)=1<<0`，`bitOf(X,−1)=1<<1`，`bitOf(Y,+1)=1<<2`，`bitOf(Y,−1)=1<<3`，`bitOf(Z,+1)=1<<4`，`bitOf(Z,−1)=1<<5`（`Direction.bit()`）。
- `【事实】` 复杂度：**3 次根记录读取（每轴 1 次，外加顶层引用）+ 约 6 次比较/位运算；不读页、不读粗格、不依赖射线长度/占用分布。** 六向全部在每轴一次记录内完成。全屏障（0 记录）、无屏障（`EMPTY_RECORD`）、混合（任意 `lo/hiGap`）走同一常数阶代码路径；没有任何“遇到全空块才跳”的循环。这是**算法上界**，不是已测纳秒数。
- `【事实】` 越界 `p` 在 `require p in W` 抛出 `IllegalArgumentException`；`p+d ∉ W` 的方向由严格比较自然得到 `MISS`（§5.2）。
- `【事实】` 该实现与 01 §2 的二值规则一致：`HIT` 当且仅当射线上存在 BARRIER；没有 UNKNOWN/优先级分支（旧三值伪代码与其 `unknown` 位已删除）。
- `【事实】` 公开返回值只有六位 `hitMask`；`allSixHit() ⇔ hitMask == 63`。三轴内部的“两向都 HIT 压成 1 bit”只是根记录/摘要的派生结果，不改变 API 六向结果。
- `【推断】` 若未来修改 01 的语义为“最近事件决定 HIT/UNKNOWN”或重新引入第三类，根线双极值不再充分，需要首个事件/前缀索引；格式版本必须随语义升版（§6.10）。当前 v2 只绑定本二值语义。

**备选（未采用，用于 benchmark 对比）：** “层次-only”版本不存根线极值，只用根 presence 位（每轴每根线 16-bit 屏障粗格掩码 = 2 B/线，6 MiB）+ 粗格柱体位（6 MiB）+ 细页：`columnAt` 每方向先扫起始粗格（至多 4 页），再用根 presence 判后续粗格；最坏每方向 4 页、六向 24 页探查。它比极值版少 6 MiB（根 presence 6 MiB vs 根极值 12 MiB；粗格 6 MiB 两者都有）但查询常数/页访存更差。本文默认极值版；若 hot 内存上限硬性要求，可切换为备选（语义不变；API 不变；只是内部实现差异，需同步测试）。详见 §5.4 表与研究笔记。

### 5.4 复杂度、最坏情况与“全空/全满/混合”的真实成本

**5.4.1 每个操作的最坏探查界（`【事实】`/算法上界，不是 benchmark）**

| 操作 | 根线记录读取 | 粗格柱体位读取 | 细页探查（行掩码/页状态） | 说明 |
|---|---|---|---|---|
| `columnAt(p)` | 3 | 0 | **0** | 6 方向由 3 条记录直接得出；最坏 = 3 次根记录读取 + O(1) 位运算 |
| `nearestBarrierDistance(p,d)`，方向有屏障 | 1 | ≤15（后续粗格扫描） | **≤8**：起始粗格 ≤4 + 目标粗格 ≤4 | 若起始/目标粗格为 ALL_BARRIER 可提前；有可选根 presence 时粗格扫描可降至 O(1) |
| 同上，方向无屏障 | 1 | 0 | 0 | 根极值直接返回 `OptionalInt.empty()` |
| `raySegments(p)` | 6 | ≤90 | **≤48** | 6 个方向各一次 `nearestBarrier`；无屏障方向 O(1) |
| 单格 `apply`（分类变化） | 脏根线 ≤3（每条重算 2 个极值） | 脏柱体 ≤3（每柱体重算 1 bit；每个由 4 页行掩码 OR） | 位图改 1 word；≤3 个粗格柱体重算（≤12 页行掩码）；≤3 条根线重建（每极值扫 ≤16 粗格位、下钻 ≤4 页）→ 粗算最坏约 **≤96 次粗格位读取 + ≤36 次页行掩码/状态读取**（含重复访问的保守计数；实际通常更少） | 不清空/不重建未受影响的线；大批次按脏集合去重；见 §5.7 |
| 加载并重建摘要 | — | 全量 6 MiB | 遍历全部混合页/行 | 由页重建粗摘要与根极值；O(页数/载荷 + 摘要大小)，见 §6.7、§7 |

- **为什么 `nearestBarrier` 最多 8 次页探查：** 起始粗格内沿射线方向最多 4 个细页（页号沿轴从 `p` 所在页到该粗格边界）；若这 4 页都无屏障，而根极值说后续有屏障，则后续 15 个粗格中必有一个含屏障；从起始粗格之后开始扫描粗格位（≤15 次读）找到第一个，在其 4 个细页内必能找到首个屏障。故 ≤4 + 4 = 8。若 `p` 在起始粗格边界且无页内后续格，起始扫描可为 0；全屏障/全可通行状态会进一步减少。**这个界不随建筑大小或射线长度增长。**
- **为什么 `columnAt` 没有任何页探查：** 根线双极值是全线的精确充分统计量；HIT 只需判断“是否存在”而不需位置（§3.2）。全空、全满、全混合的 `columnAt` 都是同一 O(1) 代码路径；全空是 `EMPTY_RECORD`，全屏障线的摘要是全 0 记录，混合按极值计算。
- **“全满立即命中”的准确含义：** 对 `columnAt`，全屏障线/页在根记录上直接命中（全屏障线为全 0 记录）；对 `nearestBarrier`，全屏障起始粗格/页直接返回 `p+d`（距离 1，若该方向在 W 内），全屏障目标粗格直接返回进入格，全屏障页直接返回该页第一个格；对 `raySegments`，相邻屏障使段长度为 0（`endsAtBarrier=true`）。**定位操作仍然要判断目标粗格/页，只是不逐格扫描。**
- **“全空跳过”的准确含义：** 对 `columnAt`，空线记录 `EMPTY_RECORD` 直接给出 MISS（无“跳过”循环）；对 `nearestBarrier`，空线根极值直接 NONE；对 `raySegments`，空线直接得到到边界的整段长度；对更新，全 PASSABLE 粗格可共享单例/根 chunk 用 `EMPTY_CHUNK` 哨兵，重建极值时直接 NONE 或跳过。没有任何“每遇到一个空粗格还要继续走”的 O(1024) 逐格循环；最多 15 次粗格位检查。
- **“混合下钻”的准确含义：** 仅在 `nearestBarrier`/`raySegments`/更新重建极值/加载校验时，进入粗格 → 细页 → 行掩码；`columnAt` 不下钻。最坏混合场景是全图 50% 随机（所有页 MIXED）：`columnAt` 仍是 3 次记录读取；`nearestBarrier` 仍 ≤8 页；`apply` 的单格成本仍与地图大小无关（只与固定规模摘要有关），但最坏 batch 的脏线/脏柱体数量可很大（§5.7）。
- **根极值 vs 层次-only 备选：** 若去掉根极值、仅用根 presence 位（6 MiB）：
  - `columnAt` 每方向：起始粗格 ≤4 页 + root presence O(1)；六向最坏 24 次页探查（仍为 O(1) 常数，但比 3 条记录读取贵）。
  - 好处：少 6 MiB 根摘要、更新不需要维护 min/max（只需 OR 位）；坏处：Column 主路径要读页并处理 3 种页状态、缓存 miss 更多。按“运行性能最优先”的用户目标，本文选根极值；若 hot 内存或更新复杂度成为瓶颈，可切换。
- **不承诺：** 这些是算法复杂度/探查上界；200 跨度建筑“<20 ms 后台收敛”是整体 SLO（包含 Column、A 重评、`A_set`/`A_tree` 双视图与群维护、快照、可能的 IO），**不是** 02 单独能保证的。05 负责以真实负载测 p50/p99/p99.9。

**5.4.2 查询流程图（Mermaid 图 2）**

```mermaid
flowchart TD
    subgraph MASK["columnAt：每轴 O(1)，不访问页/粗格"]
        A["读当前轴根线记录：lo / hiGap<br/>（null=全屏障线，EMPTY_CHUNK=无屏障线）"] --> B{"+a HIT？ hiGap < 1023 − p_a"}
        B -->|"是"| H1["+a 置入 hitMask"]
        B -->|"否"| M1["+a MISS"]
        A --> C{"−a HIT？ lo < p_a"}
        C -->|"是"| H2["−a 置入 hitMask"]
        C -->|"否"| M2["−a MISS"]
    end
    subgraph LOC["nearestBarrierDistance / raySegments：只有需要位置时才下钻"]
        E["根线记录预判：该方向有屏障？"] -->|"否"| N["NONE；段直接到边界"]
        E -->|"是"| F["起始粗格：沿轴至多 4 个细页的 barrier 行掩码<br/>（= ~passMask & 0xFFFF；ALL_BARRIER=0xFFFF）"]
        F -->|"找到首个屏障"| R["返回位置/距离；段长度 = 距离 − 1"]
        F -->|"起始粗格内无"| G["扫描后续粗格柱体位（至多 15 个粗格；null 桶视为全 1）"]
        G --> I["首个含屏障粗格：沿轴至多 4 个细页行掩码"]
        I --> R
    end
```

### 5.5 `nearestBarrierDistance` 与 `raySegments`：定位首个屏障

**语义定义（`【事实】`）：**

```
nearestBarrierDistance(p, d) = min { t ≥ 1 | p + t·d ∈ W ∧ sealClassAt(p + t·d) == BARRIER }
                               不存在则为空（OptionalInt.empty()）
```

- 它找的是**首个 `BARRIER`**；二值存储中“首个非 PASSABLE 格”就是首个屏障，没有 UNKNOWN 需要跳过。这与 01 §2 的 HIT（任意处存在屏障）一致：HIT ⇔ 首个屏障存在；也保证段内全部 PASSABLE。
- `raySegments(p)` 每方向返回一个 `RaySegment`，与 01 §7 的 `Segment_s(p,d)` 完全一致：

```
RaySegment(d):
    rayLength = 该方向从 p+d 到边界的格数 = (d 为正) ? 1023 − p_a : p_a
    k = nearestBarrierDistance(p, d)
    if k 存在: length = k − 1; endsAtBarrier = true
    else:      length = rayLength; endsAtBarrier = false
    startInclusive = p + d   // 若 rayLength=0，可能不在 W 内；length=0 时不枚举
```

- 段内格：`startInclusive + i·d`，`i = 0 … length−1`。**段内没有 BARRIER；二值下段内全部是 PASSABLE**（不再有 UNKNOWN）。若 `k=1`（相邻格就是屏障），`length=0`、`endsAtBarrier=true`（空段，紧邻屏障）。若 `p` 在边界（`rayLength=0`），`length=0`、`endsAtBarrier=false`（空段，到边界）。若 `length == rayLength` 且 `endsAtBarrier=false`，整条射线无屏障（全 PASSABLE）。
- 建议类型（名称待 API 冻结，§9）：

```java
public record RaySegment(Direction direction, WorldPos startInclusive,
                         int length, int rayLength, boolean endsAtBarrier) {
    public boolean isEmpty() { return length == 0; }
    // endExclusive = startInclusive.offset(direction.dx * length, ...)；可能越界（length==rayLength 到边界）
}
public record RaySegments(List<RaySegment> inDirectionOrder) { /* 恰 6 项，按 Direction.ordinal 排列 */ }
```

- `【推断】` 该返回包含 seal 需要的全部信息：`startInclusive` + `length` 可逐格枚举并入 Cand；`rayLength`/`endsAtBarrier` 区分“空段因相邻屏障/极点”与“到边界”；`length==rayLength` 可判定整条射线是否无屏障。seal 不需要存储暴露格集合或去重结构。
- **版本钉住：** 这些方法都是 `StarMapSnapshot` 实例方法，读的是该快照绑定的 revision；调用 `oldSnapshot.raySegments(p)` 与 `newSnapshot.raySegments(p)` 互不影响。旧快照在批次期间保持有效（GC/COW）。worker 可先取 old 段（或 apply 后再取 old，只要还持有旧快照）；建议按 03 的顺序。`columnAt`/`sealClassAt` 同理是 per-snapshot 的。
- `nearestBarrier` 的伪代码（`【设计选择】` 实现；公式 `【事实】`）：

```
OptionalInt nearestBarrierDistance(WorldPos p, Direction d):
    require p in W
    a = d.axis; pa = coordinate(p, a)
    (u, v) = perpendicular(p, a)
    rec = readRootRecord(a, u, v)                  // 哨兵/分配数组语义见 §5.2
    if d is positive:
        if hiGap(rec) >= 1023 - pa: return OptionalInt.empty()   // 无屏障（含 p_a=1023）
    else:
        if lo(rec) >= pa: return OptionalInt.empty()             // 无屏障（含 p_a=0）

    c0 = pa >> 6
    // 1) 起始粗格：沿轴从 p 所在细页到该粗格边缘（包含 p 所在页，排除 p 本身）
    firstPage = (pa >> 4) & 3
    for pageSlot along axis from firstPage to 3 (positive) or to 0 (negative):
        page = pageAt(c0, a, u, v, pageSlot)       // 可能为隐式 ALL_BARRIER/ALL_PASSABLE 或 MIXED
        t = (pageSlot == firstPage) ? (pa & 15) : (positive ? -1 : 16)
        m = barrierLineMask(page, a, u & 15, v & 15) // ALL_BARRIER=>0xFFFF; ALL_PASSABLE=>0; MIXED=>(~passMask)&0xFFFF
        cand = (positive ? above(m, t) : below(m, t))
        if cand != 0:
            idx = positive ? numberOfTrailingZeros(cand) : 31 - numberOfLeadingZeros(cand)
            coord = (c0 << 6) + (pageSlot << 4) + idx
            return OptionalInt.of(abs(coord - pa))
    // 2) 后续粗格（严格在 c0 之后）：扫粗格柱体位（至多 15 个）
    for c in (positive ? c0+1 .. 15 : c0-1 .. 0):
        if coarseBarrierBit(a, c, u, v) == 1:       // null 桶=>1；ALL_PASSABLE 单例=>0；MIXED=>桶内位
            // 3) 进入该粗格：整页 barrier 行掩码；从入口侧页开始
            for pageSlot in (positive ? 0..3 : 3..0):
                m = barrierLineMask(pageOf(c, a, u, v, pageSlot), a, u & 15, v & 15)
                if m != 0:
                    idx = positive ? numberOfTrailingZeros(m) : 31 - numberOfLeadingZeros(m)
                    coord = (c << 6) + (pageSlot << 4) + idx
                    return OptionalInt.of(abs(coord - pa))
            // 摘要不变量保证不会到这里；防御性断言/抛错（见下）
    // 极值预判说有屏障但未找到 = 摘要与页不一致；生产应 fail-fast，测试应校验不变量
    throw new IllegalStateException("star map summary inconsistent")
```

- 上述循环中的“页”由 `a` 决定 `pageSlot = lx | (lz<<2) | (ly<<4)`；沿轴的页号：X 轴为 `lx`，Y 轴为 `ly`，Z 轴为 `lz`；固定的另外两个局部页号由 `u,v` 的 `>>4` 得出。`pageBaseAlongAxis = c*64 + pageSlotAlong*16`。完整表见 §5.5：

| 轴 | `u,v` | 固定的粗格内页号 | 沿轴变化页号 | 该页内固定行坐标 |
|---|---|---|---|---|
| X | `u=y, v=z` | `ly=(u>>4)&3, lz=(v>>4)&3` | `lx=(x>>4)&3` | `y&15=u&15, z&15=v&15` |
| Y | `u=x, v=z` | `lx=(u>>4)&3, lz=(v>>4)&3` | `ly=(y>>4)&3` | `x&15=u&15, z&15=v&15` |
| Z | `u=x, v=y` | `lx=(u>>4)&3, ly=(v>>4)&3` | `lz=(z>>4)&3` | `x&15=u&15, y&15=v&15` |

- `【事实】` 若摘要一致，则 `nearestBarrierDistance` 必在步骤 3 找到首个屏障；找不到只可能是 bug/损坏，应 fail-fast（`IllegalStateException`）并依赖 05 的不变量校验。绝不能在“摘要说存在但没找到”时静默返回空（那会把 HIT 变 MISS）。反向不一致（摘要说无屏障、页里却有屏障）由“整线重建/全量对比”测试捕获。
- `raySegments(p)` 的伪代码：

```
RaySegments raySegments(WorldPos p):
    require p in W
    out = []
    for d in Direction.all():
        (u,v) = perpendicular(p, d.axis)
        rayLength = d.positive ? (1023 − coordinate(p,d.axis)) : coordinate(p,d.axis)
        opt = nearestBarrierDistance(p, d)
        if opt.isPresent():
            k = opt.getAsInt(); length = k − 1; endsAtBarrier = true
        else:
            length = rayLength; endsAtBarrier = false
        out.add(new RaySegment(d, p.offset(d), length, rayLength, endsAtBarrier))
    return new RaySegments(List.copyOf(out))
```

- `【事实】` 每方向 `nearestBarrier` ≤8 页探查；`raySegments` 最坏 ≤48 页探查。常见情况下若有相邻屏障（`k=1`），起始页一次行掩码即可；若方向无屏障，极值预判直接返回，段长度直接由坐标得到。**具体时延待 05 测。**
- `【事实】` `nearestBarrierDistance` 与 `columnAt` 的 HIT 一致：某方向 `columnAt` 为 HIT ⇔ 该方向 `nearestBarrierDistance` 存在（二值完备、根摘要与页一致）；`RaySegment.length` 即首个屏障前可通行格数。

### 5.6 受影响射线段：为什么不是 6 个邻居，以及存储给 seal 的接口

- `【事实】` 按 01 §7，一次改变发生在 `p`（旧/新分类不同）时，定义 `Segment_s(p,d)` 为从 `p+d` 起、沿 `d` 直到（不含）首个 `BARRIER` 为止、无屏障则到边界的格序列。**二值下段内全部是 `PASSABLE`；没有 UNKNOWN 被包含、没有“UNKNOWN 不截断”的特例。** 令 `D` 为批内发生变化的坐标集合，`Cand = D ∪ ⋃_{p∈D}⋃_{d∈D6} (Segment_old(p,d) ∪ Segment_new(p,d))`。01 §7 的命题证明：`q ∉ Cand` 时，`q` 的星封状态/A 资格在批前后相同。
- `【事实】` **存储提供的 `raySegments(p)` 返回的正是 `Segment_s(p,d)` 的 6 个区间（对调用的快照）**；批量时分别对 old/new 快照调用。单点变更时 old/new 除 `p` 外相同，段相同；为统一仍可取并集。候选集由 seal/core 计算与去重（见 03/04）。
- `【事实】` **不是 6 个面邻居（二值例）：** X 线 `x=0…9`，只有 `x=9` 是屏障，其余 PASSABLE。删除 `x=9` 的屏障：对 `q=(1..8,0,0)`，`+X` 射线从 HIT（命中 x=9）变成 MISS（直到边界无屏障）；`Segment_old(9,−X) = {x=8,…,0}` 必须包含这些 q。只查 `(9,0,0)` 的 6 个邻居（x=8 只是其中一个）会漏掉 x=1..7。若这 8 格其余五向已有屏障，它们会因失去唯一的 `+X` 屏障而不再星封（A 变化），Cand 必须覆盖它们。01 S2 的 5³ 房破洞例（内部同列 3 格失去星封）同理。
- `【事实】` **候选数上界（比 6×1023 更紧）：** 对一个改变点 `p`，对每个轴 `a`，两侧的 Segment 互不相交且都是除 `p` 外的 1023 个坐标的子集（若某侧被屏障/边界截断则更短），故每轴两侧总长 ≤1023；三轴合计 ≤3×1023 = 3069 个不同格；加上 `p` 自身为 3070。`6×1023 = 6138` 是正确但松的上界。批量 `|Cand|` 是所有改变点段的并集，可能更大（最大至全图），由 03/05 的批量策略处理。
- `【事实】` 只有 `Cand` 中 `PASSABLE` 的格可能改变 A 资格（`BARRIER` 非空）。`q∈Cand∩PASSABLE` 的新 `starClosed = columnAt_new(q).allSixHit()`（`sealClassAt_new(q)==PASSABLE` 已满足）；与旧快照的 A 成员比较即可。对 `Cand` 中原来的 A 格，若新 `columnAt` 不再 HIT/或被屏障化，要移出 A；`p` 自身从 PASSABLE 变 BARRIER 时直接移出 A，从 BARRIER 变 PASSABLE 时按新 Column 判断是否加入 A（`columnAt(p)` 本身因中心排除在 p 变类前后不变；但 `sealClassAt` 变了）。
- `【设计选择】` 存储不逐格枚举 `Cand`：`raySegments` 只返回区间；由 seal 按需遍历（`length` 最大 1023/方向；单点最坏 3069 个不同格）。`columnAt` 是 O(1)；逐格重评的代价主要是 `starClosed` 六向判定与 `A_set`/`A_tree` 双视图/群维护，属 03/05 的 SLO 设计。存储不会在 `apply` 里自动维护 A/B/群/`A_set`/`A_tree`，也不会自动重算全部候选。
- **存储原语小结（给 seal）：**
  - `sealClassAt(p)`：`PASSABLE` 或 `BARRIER`（二值）；就绪快照无第三态。
  - `columnAt(q)`：六位 `hitMask`（无 `unknownMask`）；`allSixHit()`；用于 `starClosed` 与诊断。
  - `seal` 判定 OPEN：B 中只要存在 PASSABLE 格，二值完备世界中它必不星封、必有某个 MISS 方向 ⇒ OPEN；`passableBoundaryCount()>0 ⇔ OPEN`（01 §4.1、ADR-006 §4）。不需要“LEAK/UNRESOLVED 三态”或 MISS 预计算。`columnAt` 可作为独立验证（若 B 为 PASSABLE 而 `columnAt` 全 HIT 则违反定理/实现有错）。
  - `seal` 枚举受影响段：`oldSnapshot.raySegments(p)`、`newSnapshot.raySegments(p)`（或先算 old 再 apply）；`nearestBarrierDistance` 可用于需要“首个屏障位置”的场合（如群/B 更新、诊断）。
  - `revision()` / `sealPolicy()`：绑定结论的 revision/策略（freshness 由 04 gate）。
  - **旧 core 说明（不验证新文档）：** 目前 `starbeam-core` 的 `ColumnResult` 仍是 `(hits, unknown)` 两掩码，`RaySegment`/`raySegments` 仍按“UNKNOWN 不截断”实现；迁移时必须改为二值 `hitMask`、段内仅 PASSABLE。本文的 `raySegments` 语义是迁移目标，不是对现有源码的描述。
  - 实现可另提供 `barriersOnRay(p,d)` 之类的多屏障枚举（非本轮必要；若做，二值语义下就是依次枚举屏障位置）；本文不要求该 API。

### 5.7 更新路径：`setBlock` 后位图、粗摘要与根极值如何失效/重建

**5.7.1 输入与规范化（`【事实】`/依赖 04）**

- `ChangeBatch` 来自 core，包含 `BlockChange(pos, beforeStateId, afterStateId)`；不带 revision，由 engine 分配（[04](04-concurrency-and-integration.md)）。`StarMapStore.apply` 只由 worker 调用，目标 revision 由 engine 给出（`target = base.revision.next()` 或 resync 时的新基线 revision）。
- Worker/存储对批做**规范化**：按坐标合并重复项（保留最早的 `beforeStateId` 与最后的 `afterStateId`；`ChangeBatch` 文档规定同坐标以最后一次为准，engine 通常先合并）；丢弃 `before==after` 的 no-op；对每项：

```
oldClass = policy.classify(beforeStateId)      // PASSABLE 或 BARRIER，二值全覆盖
newClass = policy.classify(afterStateId)
if oldClass != base.sealClassAt(pos): throw StarMapConsistencyException
```

  若快照分类与 `beforeStateId` 不符，说明 delta 基准不一致/乱序/重复或缺失事件；**fail-closed**：整批拒绝，旧快照不变，由 engine 走对账/重建（04）。不能猜“以快照为准”或“以 delta 为准”继续。`SealPolicy` 永不返回 UNKNOWN；未列 PASSABLE 的 state 即 BARRIER。
- **仅类型变化（oldClass==newClass）**：占用图/摘要不动，但仍属于新 revision（B 的运行期 type/密封属性可能变化，由 seal + 运行期 `BlockStateView` 刷新；持久化 B 类型写独立群存档；01 §7.3）。`StarMapStore.apply` 返回 `occupancyChanged=false` 的新 revision 快照（或复用不可变占用结构，只换 revision 包装；§9）。`ChangeBatch` 的 B type 变化必须推进 revision（04/01）。
- **没有“UNKNOWN→已知/已知→UNKNOWN”的普通分类变化。** 分类变化只有 `PASSABLE→BARRIER` 与 `BARRIER→PASSABLE`；策略是二值全覆盖，任何 state 都给出 PASSABLE/BARRIER。加载/卸载/重同步/策略切换不是普通 delta：整页/整域状态变化必须走 `replace`/重建/全量重分类（§8.4），因为它们会改变大量格及穿过这些格的射线；不得用单格 Cand 的局部路径假装只影响几格。
- **策略变更 / 映射变更**：不能原地改；必须从权威世界重新分类/重建（或只改非语义配置并证明等价）。`policyHash`/`blockStateMappingHash` 不匹配旧归档时拒绝载入（§6.6、§6.10）。策略变化可能导致大范围 PASSABLE↔BARRIER 翻转，走全量重建（04/01 §7.4）。

**5.7.2 失效/重建映射（单格分类变化 `p: oldClass → newClass`）**

| 变化 | 位图/页 | 粗格摘要（每轴 1 个柱体） | 根线极值（每轴 1 条线） |
|---|---|---|---|
| `PASSABLE → BARRIER` | 清 PASSABLE 位；`passableCount--`；若变 0 → `ALL_BARRIER` 并释放 512 B 位图（若原为 `ALL_PASSABLE`，先物化全 1 的 PASSABLE 位图再清位 → `MIXED`）；屏障位由补集隐含置 1 | 3 个柱体的 `coarseBarrier` 位重算（由 4 页 barrier 行掩码 OR；可能 0→1） | 3 条根线的 `lo/hiGap` 重算（加入新屏障可能扩展 min/max） |
| `BARRIER → PASSABLE` | 置 PASSABLE 位；`passableCount++`；若页原为 `ALL_BARRIER`（缺省）→ 物化 512 B 全 0 的 PASSABLE 位图并置位 → `MIXED`；若变 4096 → `ALL_PASSABLE` 并释放位图 | 3 个柱体的 `coarseBarrier` 位重算（可能 1→0） | 3 条根线的 `lo/hiGap` 重算（若删掉极值，得到次极值/无屏障） |
| 仅类型变（同 class） | 不变 | 不变 | 不变（revision 仍推进；B 运行期 type 由 seal/运行时视图更新，持久化类型归群存档） |
| 整页/整域隐式状态改变（加载/重建/策略切换） | 页状态与位图整体改变（批量 `replace`/重建） | 该页所在粗格的所有相关柱体 + 根线都受影响 | 同上；按脏区域/全量重建，不用单格 Cand 逻辑 |

- `【事实】` 对单格 `p`，无论 `p` 在页/粗格/根线的哪个局部位置，受影响的粗格柱体恰为穿过 `p` 的 3 个（每轴 1 个），受影响根线恰为 3 条（每轴 1 条）；其他摘要值不变（前提：只改 `p` 一个格，且旧摘要正确）。没有 unknown 条目需要维护。
- `【事实】` 根线极值不能仅由粗格 1-bit 摘要恢复出精确坐标：粗格摘要只告诉你“这 64 格有屏障”，还需下钻到细页行掩码取首个/末个位。重建根线极值必须访问细页；这正是粗格摘要 + 细页位图的分工。
- `【设计选择】` MVP 采用**按脏线整条重建**（而不是复杂的“删极值后找次极值”增量维护）：简单、可验证、不会累积漂移。加格可以 O(1) 更新极值（优化），但 MVP 对任何分类变化都重算脏线的 2 个极值；其代价是每条约 ≤2×(16 粗格位 + 4 页)，属小常数（§5.4）。大批次/全量重建阈值见 5.7.5。

**5.7.3 `apply` 主流程伪代码**

```
StarMapApplyResult apply(StarMapSnapshot base, ChangeBatch batch,
                         Revision targetRevision, SealPolicy policy):
    validate base/policy; normalize batch → changes (coalesced; no-ops removed)
    classify & validate oldClass == base.sealClassAt(pos) for every change
    D = { pos | oldClass != newClass }            // 真正改变占用分类的格；二值
    // COW: 克隆顶层数组、受影响 bucket、受影响页、受影响 root chunk；旧快照不变（§8）
    draft = base.copyOnWriteFor(D, old/new lines)
    for p in D:
        draft.setClass(p, oldClass, newClass)     // PASSABLE 位、计数、页状态；ALL_BARRIER/ALL_PASSABLE 按需物化
    // 收集脏集合（按坐标 p）：
    dirtyPillars = { (coarseId(p), axis, pillar(p,axis)) | p∈D, axis∈{X,Y,Z} }
    dirtyLines   = { (axis, lineId(p,axis))            | p∈D, axis∈{X,Y,Z} }
    // 1) 重算粗格柱体位（1 bit；由该粗格沿轴 4 个页的 barrier 行掩码 OR）
    for (coarseId, axis, pillar) in dirtyPillars:
        revise or rebuild; recompute bit with pageBarrierLineMask
    for coarseId in dirtyCoarseCells: recompute/refresh coarse state (ALL_BARRIER/ALL_PASSABLE/MIXED)
    // 2) 重算根线极值（在粗格摘要更新之后）
    for (axis, lineId) in dirtyLines:
        rec = rebuildRootRecord(axis, u, v)       // lo/hiGap，见 5.7.4
        draft.writeRootRecord(axis, u, v, rec)    // 哨兵感知：null/EMPTY_CHUNK 物化或折叠
    return new StarMapApplyResult(draft.snapshot(targetRevision), !D.isEmpty(), D)
```

- 顺序关键：**先页，再粗格摘要，再根极值**。根极值重建依赖粗格摘要（用来跳过无屏障的 64 格柱体）与页行掩码（用来取准确坐标）；若先重建极值再更新粗格位，可能得到错误的首个坐标。
- 若 `D` 为空（仅类型变/no-op），不触碰占用结构，只产生新 revision 的快照包装（或返回旧结构 + 新 revision；由 API 决定，§9）。
- 失败（校验失败、越界、策略异常、内存不足）：丢弃 draft；`base` 仍是当前已应用快照；engine 不得发布；由 04 走错误/重试/resync。不能部分写入已发布快照。

**5.7.4 根线极值重建（`rebuildRootRecord`）**

```
int rebuildRootRecord(axis, u, v):
    int lo    = firstBarrier(axis, u, v, +)          // 无则 1024
    int maxB  = firstBarrier(axis, u, v, −)          // 无则 1024
    int hiGap = (maxB == 1024) ? 1024 : 1023 − maxB
    return lo | (hiGap << 11)                        // 保留位 22..31 为 0

int firstBarrier(axis, u, v, dir):
    // 从粗格 0..15（dir=+，取最小）或 15..0（dir=−，取最大）扫描；对含屏障的粗格下钻 4 页
    for c in (dir=+ ? 0..15 : 15..0):
        if coarseBarrierBit(axis, c, u, v) == 0: continue
        for pageSlot in (dir=+ ? 0..3 : 3..0):
            m = barrierLineMask(pageOf(c, axis, u, v, pageSlot), axis, u&15, v&15)
            if m != 0:
                idx = dir=+ ? numberOfTrailingZeros(m) : 31 - numberOfLeadingZeros(m)
                return c*64 + pageSlot*16 + idx
        // 粗格位为 1 但 4 页都无屏障 = 摘要不一致（测试/防御）
    return 1024                                      // 无屏障
```

- `firstBarrier` 读取/下钻与 `nearestBarrier` 的步骤 3 完全同构，只是从根线端点而不是从 `p` 起步；每轴每线最多两个方向各一次扫描。`coarseBarrierBit` 索引使用 §5.1 的 `pillar=(u&63)|((v&63)<<6)`、粗格坐标公式；`null` 桶读作 1、共享 `ALL_PASSABLE` 单例读作 0；页定位用 §5.5 的表。
- `encode`：`lo` 直接用最小坐标（0..1023）或 `1024` 表示无屏障；`hiGap = 1023 − maxBarrier`（0..1023）或 `1024` 表示无屏障；两者都无 → `EMPTY_RECORD=0x0020_0400`；`lo=0,hiGap=0` → `FULL_RECORD=0`（极值 `(0,1023)`；全屏障线、仅两端有屏障的线均为此值）。注意 `firstBarrier(dir=−)` 从高端扫描并用 `msb`，得到全局最大坐标 `maxB`；`dir=+` 用 `tzcnt` 得到最小坐标 `minB`。
- **哨兵感知写入：** 若目标 chunk 为 `null`（全屏障）：新记录非 0 时才需分配（物化一个全 0 的 4 KiB 数组，写入脏项；若所有脏项仍为 0 可保持 `null`）；若为 `EMPTY_CHUNK`（全空）：首次写入时分配并填 `EMPTY_RECORD` 后写脏项；若为已分配数组：COW 克隆后写。**写入不能直接把 `null` 当成错误或把全 0 当空线。** 批次结束后可选折叠：全 0 数组可折叠回 `null`、全 `EMPTY_RECORD` 可折叠回 `EMPTY_CHUNK`（非必需，正确性只需读出的记录正确）。
- **正确性条件：** 粗格摘要位必须已按新页内容更新；若 `firstBarrier` 在某粗格位为 1 却找不到页内位，说明摘要脏/损坏——测试应报错，生产可 fail-fast 或 `rebuild` 全量修复。若位为 0 但页里有屏障，则由整线/全量对比测试捕获。
- **增量优化（非 MVP）：** 对“加格”可以直接更新 `lo=min(lo,c)`、`hiGap` 对应更新 O(1)；仅在“删除的格恰好是当前极值”时需要找次极值。批量中同线多改需按“最终页状态 + 最终极值”顺序处理，容易出边界 bug；MVP 用整线重建，验证正确后再按 benchmark 决定是否采用。**没有未知极值需要维护**（旧 `firstOnLine(UNKNOWN,...)` 删除）。

**5.7.5 批次、阈值与全量重建**

- 设 `|D| = k` 个分类变化格；`dirtyLines` 是至多 `min(3k, 3×1024²)` 个不同根线（很多格可共享线）；`dirtyPillars` 至多 `3k` 个不同 `(粗格, 轴, 柱体)`（每个格 3 个；同一粗格内最多触及 `3×4096` 个柱体）。按脏集合去重后逐个重算，避免重复。
- `【设计选择】` 阈值策略（具体数值由 05 基准定，本文不硬编码“魔法数”）：
  - 若某粗格被触及的柱体数超过其总柱体的一半（或整批脏粗格很多），直接重建该粗格的全部 `3×4096` 位摘要（由 64 页行掩码生成），避免逐个柱体零散重算；
  - 若 `dirtyLines` 超过总根线的一个小比例阈值，或整批是“大范围/全量变化”，直接重建全部/受影响轴的根极值（可按根线逐条 `rebuildRootRecord`，或遍历所有页生成行掩码并更新极值）；全量重建与加载重建共用一套代码。
  - 若 `D` 超过某规模，seal 侧可能也走脏区域/全量重建（03/04）；存储仍保证占用与摘要一致。
- `【事实】` 全量重建的最坏复杂度：重建粗摘要需要处理所有非空页的 3 轴行掩码（6×256 行/页，或每页 3 轴转置）；重建根极值需要处理 3×1024² 根线 × 2 个极值搜索（每个可能扫 16 粗格 + 4 页）；满配写出 6 MiB 粗摘要 + 12 MiB 根摘要。这是 O(全图页数 + 摘要) 的一次性工作，只能在后台/离线，不得在主线程或单 tick 热路径做；05 需为冷启动/全量重建单独设 SLO。
- `【推断】` 对“200 跨度单点放置/破坏”的典型场景，`D` 大小 1，脏线 3 条，重建 6 个极值；相对上限（约 ≤96 次粗格位 + ≤36 次页读取）是固定的，不随建筑大小增长。是否 <20 ms 后台端到端取决于 seal 的 3069 候选重评、`A_set`/`A_tree` 双视图/群维护（树切/B∩A 合并）和快照/发布；存储侧只保证自己这段是小常数。**未见实测前不报时间。**

**5.7.6 与 seal/core 的调用时序（职责边界）**

1. engine 从队列取批，确定 `base = lastApplied`、`target = nextRevision`；保留 `base` 引用（旧快照）。
2. 需要 old Segment 时，seal 可在 apply 前调用 `base.raySegments(p)`（或 apply 后仍持有 base 再调；两者等价，因为旧快照不可变）。
3. `StarMapStore.apply(base, batch, target, policy)` → 新的不可变 `StarMapSnapshot S'`（未发布）；校验失败则旧状态不变。
4. `Cand = D ∪ ⋃_{p∈D} (segments_old(p) ∪ segments_new(p))`（new 用 `S'.raySegments(p)`）；seal 重评 `Cand` 中 PASSABLE 格（`S'.columnAt(q).allSixHit()`），更新 A/B/群/`A_set`/`A_tree`/认证（树切候选与 B∩A 合并以 ADR-009 为准）。
5. engine 把 `S'` 与 seal 结果组装进 `SealSnapshot`/`PublishedState`（同 revision），**一次原子发布**；游戏查询只从该发布对象读取。发布前须满足 04 的 readiness/freshness；否则查询呈现 `PENDING`/不可用，不发布 SEALED。
6. 可选：持久化从 `S'`（不可变快照）流式写，不阻塞后续批次；04 决定 checkpoint/WAL 策略。

- 此顺序中存储**不**持有群/`A_set`/`A_tree`（A 朝向/树不在 StarMap/`.sbm`）；seal **不**调用存储写方法；core/engine 是唯一编排者。若 seal 失败/超时，不能发布 `S'`（否则出现 StarMap 新、Seal 旧/缺）；整批失败或重试/重建，旧发布保持（查询按 04 可能返回 PENDING）。这保证“StarMap 与 Seal 同 revision”的原子性。详细异常/重试/epoch 见 04。

---

## 6. 独立归档格式 `.sbm` v2（二值；取代三值 v1 草案）

> 本节定义**第四轮二值格式草案 v2**，用于下一轮实现 `StarMapArchive`。**本轮不写序列化代码，也不声称已做 round-trip 实测**；字段偏移是“建议冻结”的草案，最终以 API/格式评审为准。所有整数小端（little-endian）。**ADR-007/Q-09 + ADR-009/Q-08：`.sbm` v2 是 StarMap 存档，只承载 domain 二值存在性/Column/摘要/绑定元数据；不含 A/B 集合、A 朝向/`armDir`、`A_set`/`A_tree`、B 类型、群树/锚点，没有 `.sbt`、B 类型 sidecar 或“可选 B 类型表”。群存档（A 每项 `(坐标, armDir)`+根锚、B 每项 `(坐标, 类型)`）为独立外置资产（03/04 定义）；不要把它或 A 朝向/树塞进本节格式。**
> **v1 三值草案作废：** 旧 `SBM1`/`formatVersion=1` 的 unknown 位图、unknown flags、未知计数、`minU/maxU`、trit 编码等全部不再定义；旧 v1 文件**不得**按 v2 读取，也**不自动迁移**（§6.6、§6.10）。本节所有内容只描述 **v2 二值**。
> 本节只定义 **StarMap 存档**（二值存在性 + Column/摘要 + 绑定）；**B 的 block type 完全不属于 `.sbm`**，由独立群存档按群保存（§6.9、ADR-007）；`.sbt`/sidecar 已退役。

### 6.1 为什么独立于原版存档；与 Minecraft 的 16³ / Y 范围如何对齐

`【事实】` 原版存档（Anvil/region/chunk 格式）以 Minecraft 的区块/区段和方块状态 palette 为中心，包含光照、实体、计划刻、生物群系等与气密无关的数据；其版本、注册表与 mod 状态耦合，且**不提供**“六向存在性/首个屏障”的查询布局。直接复用会带来：

1. **体积与类型：** 原版保存的是完整方块状态，不是二值分类。1024³ 全量 16-bit block-state id 原始即 `2 GiB`；即使只存 1 B/格也 1 GiB。StarMap 的占用只需每格 1 bit 的 PASSABLE/BARRIER 成员位（二值位图最坏 128 MiB）；B 的类型仅存在于**独立群存档**（每 B 格必有）与运行期 `BlockStateView` 中，不写入 `.sbm`、不作为其 sidecar（§6.9）。
2. **策略独立性：** 同一方块在“水是否可通行/玻璃是否可通行/门是否可通行”的不同玩法下分类可能不同——但**当前默认（Q-04）PASSABLE=空气 only；水/岩浆/玻璃/门等全部是 BARRIER**；策略可整体替换，替换后 `policyHash` 必须绑定归档，否则旧分类会被错误复用。原版格式没有这个概念。`blockStateMappingHash` 在 `.sbm` 中只是**分类语义的版本绑定标签**（`.sbm` 不存 type）；**群存档 B 类型所需的 mapping 版本由群存档自身携带**。策略是**二值全覆盖**：未列 PASSABLE 即 BARRIER。
3. **查询布局：** 原版没有按轴柱体/根线的屏障存在性摘要；Column 若从原版格式读，要么每次扫描/解码方块状态，要么另建索引——不如直接存二值位图 + 摘要。
4. **默认 BARRIER、开放边界、领域常驻与就绪：** StarMap 的存储缺省是全 BARRIER（“只显式记录 PASSABLE”）；**整域加载完成前/未同步/重建不是格子状态，而是 04 的整域 readiness/PENDING；域内无未加载块（ADR-008）**。**v2 不做 UNKNOWN 页/位图/字段**；归档只保存经过校验的完整二值占用；开放边界（域外无屏障）是 domain 语义，不是原版存档的语义。
5. **原子性/校验/压缩可插拔：** 自定义格式可做头/帧 CRC、payload SHA-256、逐页 codec、原子写、版本迁移、按页随机加载；不必受 region 文件 4 KiB sector、zlib 区块、NBT 版本迁移的约束。
6. **独立存在：** 用户明确要求星芒地图独立于原版存档，可压缩/解压/序列化，并且是**派生加速**；世界存档仍是权威（04）。自定义格式让“从世界重建”与“从 `.sbm` warm-load 验证”可以分开。

**与 MC 尺寸/坐标的对齐（`【设计选择】`）：**

- `16³` 细页与 Minecraft 的 section/subchunk 尺寸（16×16×16）一致；适配层可把一个 section 的**二值分类**映射为一个细页（具体版本/维度的高度与 section 切分以适配器实测为准，06 可核对）。
- `64³` 粗格 = `4×4×4` 个细页 = 4×4×4 个 section；`1024³` domain 每轴 = 64 个 section = 16 个粗格；一个 chunk（16×16 水平）的一列 section 落在同一 finePage 的 x/z 列上。`1024` 不是原版 region 尺寸（512）；我们**不**把 region/chunk 边界当作存储边界；adapter 负责在 staging 中拼出**整域完整二值基线**（整域读取/加载只属于整域基线构建；游戏 chunk 加载/卸载不产生逐格 UNKNOWN、不改变 StarMap 常驻/就绪、不切换基线；ADR-008；04）。
- **Y 范围：** 逻辑 domain 坐标始终 `[0,1024)³`。世界坐标经窗口原点 `O` 映射：`local = world − O`。overworld 高度 `[-64, 320)` 推荐 `O_y=-64`，使 `world y=-64 → local 0`；整段高度在同一 domain，**不**在世界 y=0 处被 1024 对齐切断。若世界高度 >1024，需多个 domain（不同 `worldOrigin`），各自独立 engine；跨 domain 结构首版不支持（04）。`worldOrigin` 以世界坐标记入 `.sbm` 头；`sectorX/Y/Z` 是逻辑分片标签（0,0,0 起），**不是**世界坐标的 1024 对齐切分。

### 6.2 文件总体布局与 320 B 头（v2）

```
offset 0                 offset 320                     ...                 payloadEndOffset   +16
+-----------------------+------------------------------+---------------------+-------------------+
| Header (320 B)        | PageDirectory frame (codec)  | Page frames ...     | Footer (16 B)     |
+-----------------------+------------------------------+---------------------+-------------------+
```

- `【事实】` Header 320 B；footer 16 B；所有偏移从文件头起算；所有多字节整数 little-endian。
- `【设计选择】` v2 只支持逻辑尺寸 `1024×1024×1024`，`finePageLog2=4`（16），`coarseCellLog2=6`（64）；读到不符合的值 → `UnsupportedFeatureException`（未来版本再泛化尺寸）。`pageCount` 固定 `64³ = 262,144`。
- `【设计选择】` 目录帧默认从偏移 320 开始；页帧紧随其后（默认布局）；帧偏移由 header/目录记录，**不要求对齐**（reader 按字节偏移读取；若未来用 mmap/对齐优化，writer 可 pad 并在目录记录实际偏移）。所有帧头 16 B（§6.4）。

**Header（320 B）字段表（草案 v2）：**

| 偏移 | 大小 | 字段 | 说明 |
|---:|---:|---|---|
| 0 | 8 | `magic` | 8 字节：`53 42 4D 32 0D 0A 1A 0A`（ASCII `SBM2` + CR LF SUB LF），防文本误判。**不再是 `SBM1`** |
| 8 | 2 | `formatVersion` | `2`（u16）；v2 **只接受 2**；1（三值旧草案）与其他值拒绝（§6.6、§6.10） |
| 10 | 2 | `headerBytes` | `320`（u16） |
| 12 | 4 | `headerFlags` | bit0：`payloadSha256` 存在（v2 恒为 1）；其余位必须 0，读方遇未知置位拒绝 |
| 16 | 4 | `headerCrc32c` | CRC-32C（Castagnoli，JDK `CRC32C`）覆盖 bytes `[0,320)`，计算时本字段置 0 |
| 20 | 4 | `sectorX` | i32；逻辑分片标签，默认 0；**不是**世界坐标 |
| 24 | 4 | `sectorY` | i32；逻辑分片标签，默认 0 |
| 28 | 4 | `sectorZ` | i32；逻辑分片标签，默认 0 |
| 32 | 4 | `sizeX` | u32；必须 `1024` |
| 36 | 4 | `sizeY` | u32；必须 `1024` |
| 40 | 4 | `sizeZ` | u32；必须 `1024` |
| 44 | 1 | `finePageLog2` | u8；必须 `4`（16） |
| 45 | 1 | `coarseCellLog2` | u8；必须 `6`（64） |
| 46 | 2 | `reserved0` | 必须 0 |
| 48 | 8 | `revision` | u64；本快照逻辑 revision（不是 tick；可由 `Revision.value` 0 起） |
| 56 | 8 | `generation` | u64；同一 domain 的保存代次，单调递增；选最新有效代用；非 revision |
| 64 | 32 | `policyHash` | SHA-256；由 core/集成计算并与 `PolicyFingerprint` 匹配（存储不解析策略）；绑定二值 PASSABLE 列表语义 |
| 96 | 32 | `blockStateMappingHash` | SHA-256；state id ↔ 方块状态语义映射版本；在 `.sbm` 中仅作分类语义/版本绑定标签（**`.sbm` 不存 B 类型**；群存档 B 类型的 mapping 版本由群存档携带） |
| 128 | 24 | `worldOrigin` | i64×3：本 domain 的 local `(0,0,0)` 对应世界坐标；如 `(0,-64,0)` |
| 152 | 16 | `worldKey` | 16 B 不透明世界/维度标识（如 UUID 或 128-bit 摘要）；全 0 = 未设置 |
| 168 | 8 | `writerSessionId` | u64；保存者会话/进程实例 ID；即 04 的 `EpochId` 来源；重启/重载后不得复用（04） |
| 176 | 16 | `worldDurableToken` | 16 B 不透明 token；权威世界已持久化点的标识/摘要；0 = 不可得 |
| 192 | 8 | `worldDurableSequence` | u64；权威世界持久化序号/事务号；0 = 不可得 |
| 200 | 8 | `pageDirectoryOffset` | u64；目录帧绝对偏移；v2 期望 `320` |
| 208 | 8 | `payloadEndOffset` | u64；footer 起始偏移（即目录帧 + 所有页帧的结束） |
| 216 | 4 | `pageDirectoryRawBytes` | u32；`1,048,576`（262,144×4） |
| 220 | 4 | `pageCount` | u32；`262,144` |
| 224 | 4 | `mixedPageCount` | u32；`MIXED` 页数量（诊断/快速预检；须等于目录中 `state=2` 的条目数）。**只统计 MIXED**，不含 ALL_BARRIER/ALL_PASSABLE |
| 228 | 4 | `requiredFeatures` | u32；**bit0=文件含 ZSTD 编码帧；bit1=文件含 LZ4 编码帧；bit2..31 保留必须 0**；读方遇未知置位必须拒绝。**不再有 unknown 位图位、trit 页编码位** |
| 232 | 4 | `reserved1` | 必须 0 |
| 236 | 4 | `reserved2` | 必须 0 |
| 240 | 32 | `payloadSha256` | SHA-256，覆盖 `[pageDirectoryOffset, payloadEndOffset)`（目录帧 + 所有页帧，含各自帧头） |
| 272 | 32 | `writerBuildHash` | 诊断用（如实现/格式构建描述摘要）；不参与语义；可为 0 |
| 304 | 16 | `reserved3` | 必须 0 |

**Footer（16 B，位于 `payloadEndOffset`）：**

| 偏移 | 大小 | 字段 | 说明 |
|---:|---:|---|---|
| 0 | 8 | `endMagic` | `53 42 4D 32 45 4E 44 0A`（ASCII `SBM2END\n`）；**不再是 `SBM1END\n`** |
| 8 | 8 | `totalFileBytes` | u64；必须等于实际文件长度 = `payloadEndOffset + 16` |

- `【事实】` 320 B header 的头 CRC、payload SHA-256、16 B footer 三者共同覆盖：头部完整性、载荷完整性与截断；页帧/目录帧各自另有 CRC32C（§6.4）。`payloadEndOffset` 之前的内容不含 header；header 由 `headerCrc32c` 保护。攻击者可改 header 并重算 CRC（无签名），故校验和用于**损坏检测**，不是抗恶意篡改/认证；若要防篡改需外部签名/只读存储（06 安全评估）。
- `【设计选择】` `worldKey`/`worldOrigin`/`worldDurableToken`/`writerSessionId` 用于 **warm-load 绑定**（04）：只有 `.sbm` 与权威世界存储同一已持久化点（token/sequence 匹配、policy/mapping 匹配、format v2、校验通过）才可 warm-load；否则对账/重建。`.sbm` 是派生加速，**不从它直接报 SEALED**；最终以权威世界快照/提交日志 + 本 session 验证为准（04）。
- **v2 头不再包含任何 unknown 相关字段/位：** 无 unknown 计数、无 unknown 位图标志、无 unknown 摘要、无 `unknownPolicy`、无 trit 位；`requiredFeatures` 只含两个 codec 位；`mixedPageCount` 只计 MIXED。旧 v1 头字段表中与 unknown 有关的语义全部作废。
- `【待确认】` `writerSessionId`/`worldDurableToken` 的具体生成与比较规则由 04 定；若 04 需要更多恢复字段，可利用 `reserved*` 或升 version 增加。**v2 中未使用的位/字段写 0，读方必须忽略非语义保留位**（不把未知保留位当错误）；但 `requiredFeatures` 的未知置位必须拒绝。

### 6.3 页目录与页帧（v2 二值）

**页目录（page directory）：** 恰好 `pageCount = 262,144` 个 u32（1,048,576 B 原始），按 `Geometry.finePageIndex(x,y,z)` 排列（`pageId = ((x>>>4)&63) | (((z>>>4)&63)<<6) | (((y>>>4)&63)<<12)`，x 最快、z、y；与 core 一致）。每个 u32：

```
bits 0..1  state: 0=ALL_BARRIER, 1=ALL_PASSABLE, 2=MIXED, 3=reserved (invalid)
bits 2..31 for MIXED: absolute byte offset of the page frame (30 bits; < 1 GiB)
           for ALL_BARRIER / ALL_PASSABLE: must be 0
```

- `【事实】` **全 0 目录项 = `ALL_BARRIER`**。因此“缺省/未出现的页 = ALL_BARRIER”在归档中自然成立，全 BARRIER 域的目录全为 0（压缩后极小）。旧 v1 的 `state=0` 是 EMPTY（全可通行），**极性已翻转**；v1 与 v2 的目录**不兼容**，不能按旧枚举读取。
- `【事实】` `ALL_BARRIER`/`ALL_PASSABLE` 页没有页帧；`MIXED` 页在 bits 2..31 存页帧绝对偏移。`state=3` 为保留/非法；`mixedPageCount` 必须等于 `state=2` 的条目数；`pageCount` 必须 262,144。
- **fail-closed 注意：** 因为全 0 目录项是合法的 ALL_BARRIER，reader 必须**先**校验目录帧（帧头/长度/CRC/解压）与全部条目的状态/偏移，再把缺省项当 ALL_BARRIER；**损坏/截断/CRC 失败的目录不能被当作全 0，更不能被当成全 BARRIER 默认**。损坏 → 抛错/拒绝/重建（04 呈现 PENDING/不可用，绝不 SEALED）。
- 页目录本身作为一个 **frame** 存在 `pageDirectoryOffset`（默认 320）：帧头 16 B + 编码后的 1,048,576 B 原始目录。`rawLen` 必须等于 1,048,576；可压缩（`DEFLATE`/`ZSTD`/`LZ4`/`RAW`）。`pageDirectoryRawBytes` 字段与帧的 `rawLen` 双重校验。
- `【设计选择】` 30-bit 文件偏移限制 v2 文件 <1 GiB。理论最大载荷：所有页 MIXED（每页 512 B PASSABLE 位图）且不可压 → 约 133–137 MiB（§7），目录 1 MiB，帧头等 <10 MiB，仍 <1 GiB；因此 v2 足够。若未来页载荷编码更大/尺寸扩展，升格式版本并用 u64 偏移。
- 页目录中的 MIXED 偏移必须落在 `[pageDirectoryOffset + 16, payloadEndOffset)` 内、指向一个合法页帧；非 MIXED 偏移必须为 0；读取时校验。目录条目的偏移重复/越界/指向头部或 footer → `ArchiveCorruptedException`；指向另一页的偏移（共享帧）也不允许（会破坏“一致性/独立页”假设）。
- 页目录是随机访问页的索引；加载时可整表读入（解压 1 MiB 原始）并顺序读取 MIXED 帧，或按需懒读（未来多 domain）。首版建议**整 domain 加载**：建页表、计数、粗摘要、根双极值，然后发布；不做查询期磁盘 IO。

**页帧（page frame）：** 对每个 MIXED 页，按页目录中的绝对偏移存放一个 frame（§6.4）。其解压后的原始载荷**只有一种形状**：

| 偏移 | 大小 | 字段 | 说明 |
|---:|---:|---|---|
| 0 | 512 | `passableWords[64]` | 4³ brick 布局的 **PASSABLE 位图**，64 个 little-endian u64；**1=PASSABLE**；与内存布局相同 |
| — | — | `rawLen` | **必须恰好 `512`** |

- **v2 取消 `pageFlags`、取消 `hasBarrierBitmap`/`hasUnknownBitmap`、取消 unknown 位图与未知载荷：** MIXED 页只有一种载荷形状（512 B PASSABLE 位图），因此不需要页级 flags；未来扩展用 `frameFlags`/格式版本。旧 v1 的 513/1025 B 载荷与 flags 作废。
- `ALL_BARRIER`/`ALL_PASSABLE` 页没有页帧；其状态只在页目录中（共 2 bit）。全 BARRIER（缺省）/全 PASSABLE 页零载荷。
- `【事实】` 由位图可导出的计数：`passableCount = Σ popcount(passableWords[i])`；`barrierCount = 4096 − passableCount`（屏障位 = 补集）。加载时校验：`state=MIXED` 时 `1 ≤ passableCount ≤ 4095`（canonical MIXED）；若 `passableCount==0` 或 `4096`，不是 canonical MIXED，writer 不应产生；reader 可作为损坏拒绝（或 canonicalize，但不能把非 canonical 当普通页）；非 MIXED 页不得有帧。**没有 unknownCount，也没有 `barrier & unknown == 0` 这类检查。**
- `【设计选择】` 页帧压缩针对 512 B 载荷（稀疏 PASSABLE 位图/规则墙能压到很小；随机不可压时回退 RAW；见 §7）。**帧粒度是单页**，便于随机读/惰性加载；每页 16 B 帧头在小页上的开销在 §7 计入。若 05 实测发现大图逐页帧开销/压缩率不理想，可将多页分组为 block 帧（格式升版或可选 feature）；v2 不强制。
- 全 MIXED 的最坏页帧原始大小 `16 + 512 = 528 B`（旧 529 B，因为删除了 1 B `pageFlags`）；小计 §7.3。

### 6.4 通用压缩帧、CRC32C、SHA-256 与 codec SPI

**Frame 格式（目录帧与每个页帧共用；16 B 头 + stored 字节）：**

| 偏移 | 大小 | 字段 | 说明 |
|---:|---:|---|---|
| 0 | 1 | `codecId` | 0=RAW，1=DEFLATE（zlib/RFC 1950），2=ZSTD（可选插件），3=LZ4（可选插件）；其他值 → `UnsupportedCodecException` |
| 1 | 1 | `frameFlags` | v2 必须 0；读方遇非 0 拒绝（防歧义） |
| 2 | 2 | `reserved` | 必须 0 |
| 4 | 4 | `rawLen` | u32；解压后字节数；目录帧必须 1,048,576；页帧必须 **512**（无 flags、无未知位图） |
| 8 | 4 | `storedLen` | u32；后随编码字节数；必须 ≤ 上限（防解压炸弹；目录 ≤2 MiB、页 ≤4 KiB；writer 选最小 codec 且不存膨胀结果，正常页 ≤512） |
| 12 | 4 | `rawCrc32c` | CRC-32C 覆盖解压后的 `rawLen` 字节；解压后校验 |
| 16 | storedLen | `stored` | codec 码流：RAW=原始字节；DEFLATE=zlib；ZSTD=zstd frame；LZ4=LZ4 frame（具体码流由对应 codec 实现/06 冻结） |

- `【设计选择】` `codecId=0` 与 `1` 是 v2 核心必须实现的（JDK `Deflater`/`Inflater`）；`2/3` 只在注册了对应 `CompressionCodec` SPI 实现（`ServiceLoader`）时可用。压缩只影响存储，不影响语义/查询；未注册的 codec 遇到时必须**拒绝**（`UnsupportedCodecException`），不能把页当空/全 BARRIER/未知。`requiredFeatures` 的 bit0/bit1 让加载器在开始解析前就能给出明确错误。
- `【设计选择】` 编码策略（建议，非规范）：写每个帧时按配置的优先级尝试 codec（例如若有 zstd：ZSTD → RAW；否则 RAW；可选 DEFLATE），取 `storedLen` 最小者；若压缩不比 RAW 小，选 RAW。压缩级别、窗口大小属于 `SaveOptions`，不写入格式语义（只写实际 codec）。对稀疏位图可试 DEFLATE/zstd；对随机数据会自动回退 RAW。05 需用真实语料测各 codec 的存储/加载时间。
- `【事实】` 校验层次：
  1. `headerCrc32c`：header 完整性/字段损坏；
  2. 目录帧 `rawCrc32c` + 解压后 `rawLen==1,048,576`：目录完整性；
  3. 每页帧 `rawCrc32c` + 解压后 `rawLen==512`：页位图完整性；页帧长度/状态/偏移一致性；canonical MIXED；
  4. `payloadSha256`：目录+所有帧（含帧头）整体完整性；
  5. footer `endMagic` + `totalFileBytes`：截断/尾部损坏；
  6. `policyHash`/`blockStateMappingHash`：策略/映射绑定；`formatVersion`/`requiredFeatures`：兼容性；`worldKey/origin/token/sequence`：warm-load 绑定（04 规则）。
  CRC32C 不是密码学 MAC；SHA-256 也不是签名。对恶意篡改需外部认证/只读文档；05 的 corrupt 测试应覆盖 header/目录/页/负载/截断/位翻转。
- `【事实】` `payloadSha256` 覆盖 `[pageDirectoryOffset, payloadEndOffset)`；`footer` 不纳入（由 `totalFileBytes` + `endMagic` 校验）。加载时先检查 footer 长度/文件长度，再算 payload digest。
- `【设计选择】` 是否默认做全量 SHA-256：`LoadOptions.verify = FULL`（默认；启动慢但安全）或 `HEADER_AND_FRAMES`（跳过整体 SHA-256 以省时间，仅用于可信存储；仍校验 CRC/footer）。无论哪种，`PolicyMismatch` 与格式校验都必做。FULL 时 SHA-256 在后台加载阶段做，不阻塞主线程。
- `【设计选择】` 未来可选页编码：`RLE`、分组页帧、稀疏列表等，可用 `requiredFeatures` 新位 + 页面帧 flags 扩展；**v2 不实现**。**trit 打包/未知编码不再列入路线**（UNKNOWN 已删除，二值下每格 1 bit）。本轮格式目标：简单、可验证、可压缩、覆盖二值最坏。

### 6.5 原子写入与崩溃一致性

`【设计选择】` 保存 API 只接受**已发布/完整的不可变 `StarMapSnapshot`**（或至少是其内部一致副本）；保存期间 writer 可继续 apply 新批次（快照不可变，互不影响）；持久化不阻塞主线程，也不阻塞新的 apply 批次（除磁盘/内存资源竞争）。同一 domain 的保存应由单一持久化线程/锁串行化，`generation` 递增要原子分配。

**写入步骤（建议，v2）：**

1. 在目标同目录创建临时文件：`.<finalName>.<pid>.<random>.tmp`（同卷，确保 rename 原子）；独占打开。
2. 先在内存构建页目录（每项 `state` + 每 MIXED 页帧绝对偏移），并压缩目录帧得到其总长度（v2 默认目录帧在 320，页帧起始 = 320 + 目录帧总长）。写 320 B 占位 header（全 0）→ 写目录帧 → 按 `pageId` 顺序写所有 MIXED 页帧（每帧 `rawLen=512` 的 PASSABLE 位图）。帧不要求对齐；`pageDirectoryOffset=320`、`payloadEndOffset` 记录目录帧+页帧的结束位置。
3. 计算 `payloadSha256`（覆盖目录帧+页帧）、`mixedPageCount`、`payloadEndOffset`；写 footer；回到文件头写最终 header（含 CRC、digest、offsets、`generation`、`revision`、会话字段、`requiredFeatures`）；`force(true)`（内容+元数据）并关闭。
4. **原子 rename**：`Files.move(tmp, final, ATOMIC_MOVE, REPLACE_EXISTING)`（同卷支持时）；Windows/网络 FS 若不支持，回退方案：写 `final.<generation>` 新文件 + 写小 manifest（含 generation/校验）原子 rename，或 `final`→`.prev` 再新→`final` 并借助 generation 选择；绝不能覆盖唯一旧文件而留下半成品。对目录做 fsync（若平台/JDK 支持；Windows 可记录限制），并在启动时扫描 `.tmp` 忽略、读 manifest/generation 选择最高有效代。
5. 成功后旧文件可保留为 `.prev`/上一代（用于回滚/崩溃恢复）；清理策略由 04/部署配置决定。失败或崩溃 → 未 rename 的 temp 文件被忽略；最终文件要么旧版完整，要么新版完整。rename 后旧 inode 仍被已打开读者使用（POSIX）；Windows 上若旧文件被打开，rename 可能失败，需串行化/重试/确保没有持有旧句柄（04/实现细节）。
6. **多文件（多 domain）保存**：各 domain 独立原子写；若要 checkpoint 一致性，写全部 `.sbm` 后再原子更新 manifest（列出各 domain 文件、generation、revision、worldKey/origin）；manifest 是提交点；加载缺失/不匹配的 domain 时**不得**把它当作完整基线，也不产生逐格 UNKNOWN——engine 保持未就绪/PENDING（04），直到补齐完整二值基线。详见 §6.8。

- `【待确认】` 是否需要 WAL/journal、checkpoint 频率、是否把 `.sbm` 作为唯一持久化（世界存档仍是权威）。04 给恢复矩阵；02 只保证单文件原子写入与校验字段。`worldDurableToken/Sequence` 若不可得写 0；warm-load 规则由 04 定。
- `【设计选择】` `generation`：同一 domain 每次成功保存 +1（u64）；不与 revision 绑定（一个 revision 可存多次；一次保存覆盖多个 revision 时取快照 revision）。启动选择“最高 generation 且通过校验”的文件；`revision` 用于绑定快照/发布。
- `【事实】` 保存所需额外内存：不应复制整个快照；流式压缩每页；目录 1 MiB + 单页缓冲；SHA-256 增量更新。磁盘所需 = 归档大小 + 临时文件（保存期间新旧共存）；`SaveOptions` 可设“保留旧代数量”。
- `【事实】` 保存不改变 revision，也不发布新快照；保存的 `.sbm` 的 revision 是快照的 revision。若在保存期间发布了新 revision，文件仍是旧快照的一致点；下一次保存再写新代。

### 6.6 加载、校验、策略不匹配与迁移

**加载（`StarMapArchive.load`，建议签名见 §9）：**

1. 只读打开；读 320 B；校验 `magic`（`SBM2`）、`headerBytes=320`、`headerCrc32c`、`formatVersion==2`、`sizeX/Y/Z`、`finePageLog2/coarseCellLog2`、`requiredFeatures ⊆ 本实现支持`、`headerFlags`、`sectorX/Y/Z`（仅记录）、`worldKey/worldOrigin`（返回 metadata）。**`formatVersion=1`（三值旧草案）或任何非 2 值 → 明确拒绝（`UnsupportedFormatVersionException`/迁移说明），不得尝试按 v2 解析。**
2. `PolicyFingerprint` 校验：`header.policyHash == fingerprint.policyHash` 且 `header.blockStateMappingHash == fingerprint.blockStateMappingHash`；否则 **`PolicyMismatchException`**。**不能**带着不匹配的分类继续加载为当前快照；由 core 从权威世界重新分类/重建（或走离线新建 v2 的流程）。策略是二值全覆盖；不匹配不是“需要 unknown 状态”。
3. 文件长度/offset 边界：`pageDirectoryOffset ≥ 320` 且在文件内（v2 期望 320）；`payloadEndOffset + 16 == 文件长度`；footer `endMagic`、`totalFileBytes` 校验；`pageDirectoryOffset + 16 ≤ payloadEndOffset`。
4. 可选先算 `payloadSha256`（`LoadOptions.verify=FULL` 默认）；不匹配 → `ArchiveCorruptedException`。
5. 读目录帧：帧头、`codecId` 支持、`rawLen==1,048,576`、`storedLen` 上限、解压、`rawCrc32c`；解成 262,144 个 u32；校验 `mixedPageCount`、`pageCount`；校验每个条目的 state（0/1/2；3 非法）与 offset 范围；非 MIXED 条目 offset 必须 0；MIXED 条目 offset 必须指向合法页帧。**在完成这些校验前，不能把全 0/缺省项当 ALL_BARRIER。**
6. 读每个 MIXED 页帧：帧头（codec/len/CRC）→ 解压 → `rawLen==512` → 64 个 u64 PASSABLE 位图 → `passableCount=popcount` → 校验 `1 ≤ passableCount ≤ 4095`（canonical MIXED）；`ALL_BARRIER`/`ALL_PASSABLE` 条目不得带帧；构造页数组；`passableCount`/状态从目录与位图核对。**无 unknown 位图/互斥检查。**
7. 重建派生索引：`CoarseBucket` 摘要（从页 barrier 行掩码 OR）、粗格状态/哨兵、根线 `lo/hiGap`（从粗格摘要+页）；校验不变量（可选 `verifySummaries`）：全 0 记录=极值 `(0,1023)`（缺省/全屏障线）、全屏障粗格 `null`、全 PASSABLE 共享单例、`EMPTY_CHUNK` 等表示与页一致。重建时遍历页/摘要，**不读 unknown**。
8. 返回 `LoadedSector(snapshot, ArchiveMetadata)`；`snapshot.revision` 来自 header；`ArchiveMetadata` 含 formatVersion/generation/worldKey/worldOrigin/sector labels/writerSessionId/worldDurableToken/worldDurableSequence/payload digest 等，供 04 warm-load 判定。**`LoadedSector` 是“完整二值基线的加载产物”，不是部分/带覆盖标记的正式 StarMap；没有逐页 KNOWN/UNKNOWN coverage。存储层不自行发布/不自行报 SEALED**；engine 需按 04 的 freshness/token/readiness 规则决定是否接受并重建 seal 状态。
9. 任何校验失败 → 抛明确异常（`ArchiveFormatException` 格式/版本/不变量；`ArchiveCorruptedException` CRC/摘要/截断/越界；`PolicyMismatchException`；`UnsupportedCodecException`；`UnsupportedFeatureException`/`UnsupportedFormatVersionException`），不返回半加载快照、不安装到当前状态；由 04 决定回退到重建/PENDING/不可用。

- `【事实】` `.sbm` v2 不含 B 类型（也没有 sidecar）。仅加载 `.sbm` 时占用/B 几何/判定可恢复（重算 A/B 后）：运行期 B 项为 `BoundaryCell.Classified(pos, sealClass)`（分类已知、type 运行期暂不可得）；**不再有 `BoundaryCell.Unknown`**。**持久化 B 类型（`Known`）必须从独立群存档读取（每 B 格必有、绑定校验）或在运行期由 `BlockStateView`/世界镜像补齐后写入群存档（ADR-007）**；不能声称仅凭 `.sbm` 恢复了 B 类型/质量数据。
- `【事实】` 加载后可丢弃的派生数据：粗/根摘要（若未持久化时重建）、页计数、bucket 对象、任何缓存；持久化的只有目录+页 PASSABLE 位图（`StarMap` 侧）。若 `verifySummaries` 失败：拒绝或重建；绝不能带错摘要发布。**群存档的 A 每项 `(坐标, armDir)`+根锚、B 每项 `(坐标, 类型)` 不在 `.sbm` 中，独立加载/校验（§6.9）；`A_set`/`A_tree` 由群维护层重建/校验。**
- **迁移（migration）：**
  - `formatVersion` 是二进制格式版本；`policyHash`/`mappingHash` 是语义/策略绑定；两者独立。格式升级：reader 支持旧版 → 读入内存 → 写新版（如未来 `StarMapMigrator` v2→v3）；不原地修改旧文件；保留旧代直到新版校验通过。
  - **v1 三值 → v2 二值不是迁移，是重建。** v1 的 `UNKNOWN` 不能静默映射为 BARRIER 或 PASSABLE（两者都会改变语义/可能误报）；v1 的 unknown 位图与屏障位图也没有“权威二值答案”。因此 v2 reader 明确拒绝 `formatVersion=1`；要从 v1 的占用语义得到 v2，只能从权威世界/回放日志按二值 `SealPolicy` 重新分类、生成完整基线，写新的 v2 文件。旧 v1 文件可离线保留作历史，不进入加载/门禁。
  - 策略/映射变化：不是“格式迁移”，而是分类语义变化；v2 里的 PASSABLE 位不再有效；必须从权威世界/回放日志重建（或重新分类全部占用，需要原始方块状态；通常重建更简单）。若部署方能证明 policy 变化对已存分类无影响，可显式声明/新 `policyHash` 重写，但不做自动猜测。
  - 旧版 reader 遇新 `formatVersion` → 明确 `UnsupportedFormatVersionException`，不尝试猜测；v2 reader 遇 v1 → 明确“v1 三值已废止，请从权威世界重建”；`requiredFeatures` 未知位必须拒绝；保留位写 0、读忽略。
- `【待确认】` 是否需要“只加载某页/懒加载”：v2 全体加载（后台）；多 domain 时可按需加载未使用 domain（每个仍是完整基线）；多 domain/大世界由 04/后续版本评估。

### 6.7 保存/加载时间线（与发布/并发的关系）

- `【设计选择】` 保存读取一个**不可变** `StarMapSnapshot`；writer 可同时 apply 后续批次生成新快照（COW 不修改旧快照）。因此保存不阻塞主线程，也不必冻结 writer；保存的 revision 是快照的 revision；`.sbm` 是某个一致点。
- 持久化的时机（每批/定期/关闭时）与 WAL/checkpoint 由 04 定。若每批都保存，注意 I/O/CPU 预算在 worker 之外或低优先级线程；**性能/体积后置（Q-07/Q-12/Q-13），当前先功能；不能拖慢功能路径**，后续再测收敛目标与保存时长/磁盘大小。
- 载入完成后，seal 的 A/B/群必须重算（或与 04 的 checkpoint/WAL 结合恢复）；`.sbm` 不含 A 朝向/`armDir`/根锚/`A_set`/`A_tree`/B 类型/群/树/A/B 元数据；**群数据（A `(坐标, armDir)`+根锚）、A 朝向与 B 类型按 ADR-007/ADR-009 由独立群存档持久化**（03/04 范围）；`A_set`/`A_tree` 由群维护层重建/校验。`.sbm` 加载后只提供二值占用真相 + 摘要；未达到 04 的 ready/warm-load 条件前不发布 SEALED（PENDING/不可用）。
- **群存档（若有）**：03/04 将群 A 每项 `(坐标, armDir)`+根锚、B 每项 `(坐标, 类型)` 与 domain/world/epoch/revision/policy/mapping 绑定校验；`A_set`/`A_tree` 由 A 坐标/`armDir`+根锚重建并校验；02 只要求 `.sbm` 的 policy/mapping 与当前一致；B 类型/A 朝向不改变分类或判定，群存档不是 `.sbm` 的附件。**群存档不参与 `.sbm` 的格式/体积/加载账本。**

### 6.8 domain / 多 sector / Y 窗口（与 04 对齐）

- `【设计选择】` **一个 engine = 一个逻辑 `1024³` domain = 唯一写者 = 一个 `.sbm` 文件链**。`DomainKey = (worldKey, origin)`，其中 `origin` 是本 domain 的 local `(0,0,0)` 的世界坐标（`worldOrigin`）；逻辑坐标恒 `[0,1024)³`。文件头记录 `worldKey`、`worldOrigin`、`sectorX/Y/Z`（逻辑分片标签）。
- **多 domain：** 多 engine、多文件独立运行；可并行；默认不跨 domain 合并气密群（03/04）。跨 domain 建筑首版不支持：开放边界下，任一 domain 内的 A 格在越界方向会 `MISS`，不会被误报为 SEALED；但完整跨域结构需要把逻辑 domain 扩大（单个 1024³ 不够则下一轮支持更大的逻辑坐标/多域统一 owner），而不是双写/双合并。
- **缺失邻居 / 未就绪 domain：** 对于后续多 domain 路由场景，邻 domain 尚未整域加载完成/未登记时，**没有逐格 UNKNOWN**；它是“该 domain 的完整二值基线尚不可用”，由 04 的整域 readiness 层处理（路由查询返回 PENDING/不可用，或按 04 定义的保守策略），不能默认空气，也不能默认屏障后继续报 SEALED。**游戏 chunk 未加载/卸载不是此处的“未就绪”。**当前单 domain 的边界仍按开放真空（`MISS`）——这是两个不同配置：单 domain 的“域外”= 真空；多 domain 中“邻域存在但未加载”= 不就绪（PENDING，非格子状态）。集成层需要明确配置；存储单 domain 不做跨域路由。
- **Y 范围：** `worldOrigin` 可配置；overworld 推荐 `(0,-64,0)`；映射 `local = world − origin`；world y∈[-64,320) → local y∈[0,384)（同一 domain）。若世界高度 >1024，按 origin 分多 domain（每 domain 独立）；跨 domain 建筑不支持。`sectorX/Y/Z` 是逻辑标签，不与世界坐标做 1024 对齐，**不要**用世界 y=0 切分。
- **文件命名（建议）：** `<root>/<worldKeyHex>/domain_<originX>_<originY>_<originZ>.sbm`；`worldKey` 可为空→`default`；每 domain 可有 `.prev`。可选 `manifest`（由 04 定义，可为 JSON 或 `manifest.sbm`）：列出 `{worldKey, origin, sector labels, file, generation, revision, payloadSha256}`，写完全部 domain 文件后原子更新 manifest；加载时按 manifest 校验；缺失/不匹配 domain 的 engine 保持未就绪/PENDING（04），不把缺失 domain 当完整基线，也不产生逐格 UNKNOWN。02 不强制 manifest 布局，只建议字段。
- `【已确认/待定】` **Q-05 已确认：单个 1024³ 探测窗口、开放边界、默认单 domain**；多 sector/跨 domain 建筑/多 domain 为后续可选，不承诺跨域群；`worldKey` 生成规则由 04/实现定。群存档不按 domain 全图存储（按群；见 ADR-007/03），`.sbm` 仍按 domain 一份。

### 6.9 StarMap 存档与独立群存档的边界（原“可选边界类型 sidecar”节退役；ADR-007 / Q-09 / ADR-009 / Q-08）

**ADR-007 的结论（已确认）**：**两种存档，职责分离**。

| | **StarMap 存档 = `.sbm` v2**（本文负责格式） | **群存档**（独立持久化资产；03/04 定义 schema/落地） |
|---|---|---|
| 对象 | 一个 domain 的二值存在性/Column/摘要/绑定元数据 | 单个气密群（可含多条群记录） |
| 内容 | PASSABLE 位图/隐式页状态、页目录、根摘要/粗摘要（派生）、revision/generation、policyHash/mappingHash、world/durable 绑定、校验 | 群标识与 domain/world/epoch/revision/policy/mapping 绑定；**A 每项 `(坐标, armDir)`**（`armDir`=活塞臂朝向）；**根 A 与 B 锚点**；**B 每项 `(坐标, 方块类型)`**（类型必有）；可选判定/计数/校验和/冗余数据（为将来质量分析保留冗余）；**不要求持久化 `A_set` 位图**（由坐标重建；`A_tree` 由 `armDir`+根锚重建并校验） |
| 不含 | **A/B 集合、A 朝向/`armDir`、`A_set`/`A_tree`、B 类型、群树/锚点、群记录** | 全图存在性位图/Column/摘要（不以群存档充当 StarMap） |
| 形式 | 自定义二值 `.sbm` v2（§6.2–6.5） | **外置数据库或其他数据形式**（独立于 StarMap 存档与游戏存档）；**不规定为 `.sbm`、不是 sidecar、不使用 `.sbt`** |
| 读取 | 可单独加载/校验/压缩；**不依赖群存档** | 可按群按需读取/更新；**不拖慢 StarMap 加载/压缩**；恢复后需与当前 StarMap 二值分类/版本校验 |

**因此（取代旧 sidecar 设计）**：

- **`.sbm` v2 不存 B 类型**：没有第二个“边界类型 sidecar”文件、没有 `.sbt`、没有“可选 B 类型表”、也不把群记录作为 `.sbm` 的附件；`header`/`payload`/`footer` 中均无 B 类型字段/类型调色板。旧 `SBT1`/`SBT2`/“两种冷启动模式 A/B”全部退役。
- **运行期 `BlockStateView` 仅类型来源、不是持久化 sidecar**：与快照同 revision，供 worker 在应用变更/刷新 B 时读取 `stateId`；不写入 `.sbm`、不进入归档账本；缺条目只使运行期 B 项暂为 `Classified`（不影响二值分类/判定），**不是** UNKNOWN，也不代表群存档完整。
- **持久化 B 类型归群存档**：每个 B 格必须有类型（`blockStateId` 或 canonical state 字符串经稳定映射后的类型，及解释所需 mapping 版本）；缺任一 B 类型 = 群存档不完整，须从运行期世界镜像补齐/重建后重写，不能把 `Classified` 写入群存档后声称满足 ADR-007。群存档不是 `.sbm` 的 sidecar，独立版本化/迁移/备份。
- **A 朝向/`A_set`/`A_tree` 不属 StarMap 存储/归档（A 朝向/根锚在独立群存档；`A_set`/`A_tree` 是 03/04 群维护/集成结构）**：A 每项存 `(坐标, armDir)` 与根 A/B 锚点，属于独立群存档（Q-08/ADR-009）；`A_set`（成员集合/位图；`B_G`/B∩A 只用它）与 `A_tree`（`armDir`+根锚；切枝/reroot/合并）是 03/04 的群维护/集成结构，**不写入 `.sbm`**，也**不要求持久化 `A_set` 位图**；加载时由 A 坐标重建 `A_set`、由 `armDir`+根锚重建 `A_tree` 并校验。`.sbm` v2 格式/字节布局不因树方案改变（仍只存二值存在性/Column/摘要/绑定）。
- **冷启动两种能力**（不是 `.sbm` 的两种格式模式）：
  - *仅加载 StarMap 存档*：`.sbm` v2 → 完整二值占用/摘要 → 重算 A/B/几何与判定；`A_set` 由 A 成员重建；`A_tree` 由群维护层以当前 A/B 生成一棵合法树（根/锚/朝向重建，不沿用旧记录；A 朝向不是 StarMap 的真相）；B 类型运行期暂为 `Classified`（type 不可得）；判定/Column/群几何可恢复；**不代表群存档完成**。
  - *StarMap 存档 + 独立群存档*：按群恢复 A `(坐标, armDir)`、根锚、B `(坐标, 类型)`；校验绑定/完整性、与当前 StarMap 重算的 A/B 一致性，并由 A 坐标重建 `A_set`、由 `armDir`+根锚重建 `A_tree` 并校验（keys==bits、唯一根/锚、无环）；缺类型/`armDir`/根锚或不一致 → 不以旧群存档报 SEALED，重建/补齐（运行期视图可补类型后重写群存档；无效树可按当前 A/B 重建合法树）。
- **与 StarMap 加载/压缩的关系**：`.sbm` 小而快、压缩友好；B 类型/群数据/A 朝向（`armDir`）与根锚的开销只在独立群存档按群读写，**不计入 `.sbm` 冷账本/格式**。StarMap 加载不等待群存档；群存档加载/校验失败不改变 StarMap 二值判定（但影响 B 类型/群数据的持久化完整性）。
- **质量/漏气指数（Q-10）**：暂不实现、不定义公式/单位/权重；只在群存档保留 B 坐标与类型、A `(坐标, armDir)`、根锚等冗余数据供将来使用；不要让质量分析进入当前运行期热点或验收项。
- **验证绑定**：StarMap 存档与群存档都绑定同一 domain 身份/版本语义（world/epoch/revision/policy/mapping）；各自校验。**二者独立不等于无校验**；绑定不一致/缺字段时不复用旧数据、不报 SEALED。
- **本文不定义群存档二进制/DB schema**；逻辑 schema 与 round-trip 要求见 [03](03-seal-groups.md)、[04](04-concurrency-and-integration.md)（§6.9 CI-21/CI-29、§7.7）与 05 的 RT 计划。**`.sbm` 存档测试不得再包含 B 类型 sidecar 用例，也不得包含 `armDir`/`A_tree`/根锚字段。**

### 6.10 版本化、兼容与安全

- `formatVersion=2` 绑定：本文的 320 B 头、页目录状态枚举（0=ALL_BARRIER、1=ALL_PASSABLE、2=MIXED）、帧格式、MIXED 512 B **PASSABLE 位图**、brick 位序、二值 Column 语义、`requiredFeatures` 位定义。**若未来改变 Column 语义（例如改成“首个事件决定”）或砖位序/摘要定义，必须升级 `formatVersion` 或至少 `requiredFeatures` 并拒绝旧 reader 误读**；不能静默变语义。
- **v1 三值草案作废：** `formatVersion=1`、`SBM1`/`SBM1END`、unknown 位图/flags、未知计数、`unknownPolicy`、trit 页编码全部不进入 v2；reader 对 v1 明确拒绝/提示从权威世界重建（§6.6）；不得把 UNKNOWN 当 BARRIER/PASSABLE 迁移。
- `policyHash`/`blockStateMappingHash` 变化不是格式版本，而是拒绝自动加载的语义不兼容（§6.6）。策略是二值全覆盖；未列 PASSABLE 的 state 默认 BARRIER。
- `requiredFeatures`：只有 bit0=ZSTD、bit1=LZ4；未知置位拒绝；已定义位按版本推进；保留位 writer 写 0、reader 忽略。`headerFlags` 未知位拒绝（v2 只 bit0）。
- 文件大小/偏移：30-bit 页帧偏移限制；帧 `rawLen`/`storedLen` 有上限（目录 1,048,576 / ≤2 MiB stored；页 512 / ≤4 KiB stored）；解压前检查，防内存炸弹/恶意文件；`LoadOptions` 限制最大文件大小/页数。读取时不对不可信输入做无界分配；在后台加载。
- **损坏与默认 BARRIER 的红线：** 全 0 目录项/缺省页是合法的 ALL_BARRIER，因此绝不能在校验目录帧 CRC/长度/条目合法性之前把损坏数据当“全 BARRIER 默认”。损坏/不完整/校验失败 → 拒绝加载、不返回半快照、不发布 SEALED；由 04 呈现 PENDING/不可用/重建。**“缺省 BARRIER”是存储表示，不是对损坏文件的容错。**
- 校验是完整性不是认证：若 `.sbm` 来自不可信来源，需沙箱/权限/只读/签名，06 评估；**不要盲目信任独立群存档或运行期视图的 stateId**（需 mapping/绑定校验）；`.sbm` 不含 stateId/类型。
- 不把 zstd/lz4 作为构建必需依赖：核心 `pom` 不引第三方；codec 插件可选；无插件时归档仍可读写（RAW/DEFLATE）；但若读到的文件用 ZSTD/LZ4 且插件缺失 → 明确拒读，不能把页当空/全 BARRIER。

---

## 7. 内存账本、压缩与冷热预算（二值重算）

> **用户 Q-07/Q-10/Q-12/Q-13：性能/体积/质量指数后置（先功能，再测量/优化）**；本节所有字节数是 **`【估算】` / 设计账本**，除算术/信息论下界为 `【事实】`；尚未实测，**只作设计信息/后续优化参考，不是当前功能验收门槛**。JVM 对象头、数组头、对齐、GC 元数据、分配器碎片、旧快照并存、seal 侧数据结构都会额外占用；下一轮必须用 `Runtime`/JFR/`jcmd`/Native Memory Tracking 与基准实测验证。  
> 本节把 **冷存档（落盘）**、**热快照（运行期，可派生）**、**草稿/旧快照瞬态** 分开；三者不是同一个 256 MiB 预算。  
> **第四轮变化：** 数字按二值模型重算；旧的 24 MiB 根 / 12 MiB 粗 / 175 MiB 热 / 303 MiB 热 / 260–261 MiB 冷 / 202.9 MiB 三值熵下界全部作废，不再作为预算引用。二值最坏原始载荷回到 **128 MiB**。

### 7.1 记号和“什么必须落盘、什么可派生”

令（均指容量上界）：

- `F = 64³ = 262,144` 细页；`C = 16³ = 4,096` 粗格；`N = 1024³ = 2^30` 格。
- `m` = `MIXED` 页数；`b` = `MIXED` 页中 PASSABLE 位图（每页必有一张，因为 canonical MIXED 至少一个 PASSABLE）；`u` **不再定义**。全 MIXED 最坏 `m=262,144`。`c` = 被分配的粗格 bucket 数（`MIXED` 粗格；全 BARRIER 用 `null`，全 PASSABLE 用共享单例，不分配 1.5 KiB）。
- `T` = 数据结构的“目标逻辑字节”；实际 JVM 常驻内存通常更高（对象头/引用/数组头；建议后续用 flat 数组/arena，见 §4.7）。

| 类别 | 必须落盘？ | 可派生/可丢弃？ | 说明 |
|---|---|---|---|
| 页状态目录（ALL_BARRIER/ALL_PASSABLE/MIXED + MIXED 帧偏移） | **是** | 不能（除非重建整个占用） | 归档 `1,048,576 B` 原始 + 帧头；决定每页语义与定位；全 0 项=ALL_BARRIER |
| 混合页 PASSABLE 位图 | **是** | 不能（由权威世界重建除外） | `512 B × m`；ALL_BARRIER/ALL_PASSABLE 页无位图、无帧 |
| ~~unknown 位图~~ | — | — | **已删除**：无 unknown 位图、无未知计数/载荷 |
| `policyHash` / `blockStateMappingHash` / `formatVersion` / `revision` / `generation` / 尺寸 / world 绑定 / 恢复 token 字段 | **是** | 不能 | 决定二值分类语义、恢复与兼容性 |
| 粗格柱体屏障存在位（`coarseBarrier`） | 否（默认不存） | 可 | 从页重建；`1.5 KiB`/MIXED 粗格；满配 **6 MiB** |
| 根线双极值摘要（`lo/hiGap`） | 否（默认不存） | 可 | 从页/粗格重建；`u32/线`；满配 **12 MiB**；chunk 4 KiB；哨兵/惰性 |
| 粗格状态、bucket 对象、页计数、引用、页目录内存结构、临时数组、COW 旧快照 | 否 | 可 | 加载/构建后存在；GC/引用计数回收 |
| 可选根层屏障 presence mask（16 bit/线，6 MiB） | 否 | 可 | benchmark-gated 加速，不是默认 |
| 运行期 `BlockStateView` 类型视图（非持久化） | 否 | 可（同 revision 世界镜像/缓存） | 仅供 worker 刷新 B 的运行期 type；不进入 `.sbm` 账本；缺失只使运行期 B 暂为 `Classified` |
| **独立群存档**（A 每项 `(坐标, armDir)`+根锚、B 每项 `(坐标, 类型)`） | 不属 `.sbm`；独立持久化 | 不可由 StarMap 占用恢复类型或 A 朝向 | **不是 `.sbm` 账本/sidecar**；按群读写；绑定 revision/policy/mapping；见 §6.9、03/04、ADR-007/ADR-009；缺类型=不完整；A 朝向/根锚可重建/校验 `A_set`/`A_tree` |
| 全量 block-state id | **否** | 不存 | 16-bit 全图 = 2 GiB；仅权威世界/运行期 `BlockStateView`/独立群存档（B 格）持有 |

- `【事实】` **冷存档的最小语义载荷** = 页目录 + MIXED 页的 PASSABLE 位图 + header/footer/校验；`【设计选择】` 粗/根摘要不落盘，加载时派生。若 04 选择附带摘要 cache，需按“可选、可重建、校验一致”处理，不计入必需账本。
- `【事实】` 摘要可丢弃的前提：页 PASSABLE 位图完整且校验通过；丢弃后可由 §5.7.4 的算法重建。加载重建的耗时需 05 测。
- `【事实】` 需要落盘的内容比旧三值设计少一套 unknown 位图/unknown 状态；`barrier` 位不单独落盘（PASSABLE 位的补集）。PASSABLE 集合是显式记录，缺省（未写的 0 位/全 0 页）= BARRIER。

### 7.2 热快照账本（运行期，含派生索引；满配/典型）

| 组件 | 粒度/公式 | 满配最坏（全 MIXED） | 备注 |
|---|---|---:|---|
| PASSABLE 位图 | `512 B × m` | **128 MiB** | 全部 262,144 页 MIXED；1=PASSABLE |
| 页元数据/计数/状态/引用 | `≤32 B × m`（目标） | ≤8 MiB | 对象实现可能更高；建议 flat/arena；计数可由 popcount 派生；无 unknown 计数；与 bucket 页槽为保守分项，实际实现可合并/降低 |
| 粗格 bucket：摘要 + 页引用/tag/状态 | `1,536 B`（3×64 longs 屏障位）+ `544–800 B`（64 页槽/引用/状态等） = `2,080–2,336 B` × 非均匀粗格；满配 4,096 个 | **≈8.1–9.1 MiB**（含 6 MiB 粗摘要） | `null`=整粗格 ALL_BARRIER、全 PASSABLE 共享单例（不分配）；仅 MIXED 粗格分配 |
| 根线双极值表 | `3×1024²×4 B = 12 MiB`；chunk `4 KiB × 3,072` | **12 MiB** | 32×32 线/chunk；`null`=全屏障 chunk、`EMPTY_CHUNK`=全空 chunk；按 chunk 惰性；更新克隆脏 chunk |
| 可选根层屏障 presence mask | `3×1024²×2 B = 6 MiB` 满配 | （默认 0；启用 +6 MiB） | 见 §5.1；不默认 |
| 顶层引用/根 chunk 目录 | `bucketTop` 4096 refs + `rootTop` 3×1024 refs ≈ 16–48 KiB | <0.1 MiB | 每快照复制；COW |
| 查询临时对象 | `ColumnResult`/`ColumnMask` 小值对象（六位）；`RaySegments` 6 项 | 视实现/JIT；不纳入长期 | 可做无分配查询 fast-path；基准验证 |
| **稳态合计（逻辑估算）** | — | **≈156–157 MiB**（128 + ≤8 + 约 8.1–9.1 + 12） | 不含 JVM/对象开销、旧快照、seal 结构；见下 |
| 典型 200 跨度空心壳 | 约 **1–2 MiB** | — | 见 §7.5 |
| 均匀域（全 BARRIER / 全 PASSABLE） | 顶层引用 **<0.1 MiB**（不物化摘要；可选页状态数组另计） | — | 依赖哨兵/共享单例；若不用哨兵而满配物化则全 PASSABLE +约 18 MiB（12 根 + 6 粗） |

- `【估算】` 满配稳态二值 ≈ **156–157 MiB**（逻辑字节；JVM 实际可能更高，必须实测）。**热快照不受“冷存档 <256 MiB”约束**；若部署要求热内存也 <256 MiB，可在最坏全 MIXED 数据下调整（关闭根极值退回层次-only 可省 6 MiB、flat 布局、卸载冷页、分片等），需要与用户确认预算（§11）。
- `【设计选择】` **隐式/哨兵让二值默认 BARRIER 不牺牲均匀域与稀疏域的热占用。** 全 BARRIER（缺省）域：`bucketTop` 全 `null`、`rootTop` 全 `null`，不分配位图/摘要；全 PASSABLE 域：`bucketTop` 全指向共享 `ALL_PASSABLE` 单例、`rootTop` 全指向 `EMPTY_CHUNK`，不物化 12 MiB 根表；根 chunk 为 `null` 时读作全 0（全屏障线），`EMPTY_CHUNK` 时读作 `EMPTY_RECORD`（全空线），已分配 chunk 中 0 项=全屏障线。**实现必须保持惰性**，不能构造时 new 满 12 MiB/6 MiB 表（否则空图也 ~18 MiB，违背稀疏/均匀域初衷）。
- `【估算】` **为什么“全 PASSABLE”不再是 0 摘要成本：** 若实现不用 `EMPTY_CHUNK` 哨兵而把每条全空线写成 `EMPTY_RECORD`，则全 PASSABLE 域要物化 12 MiB 根表（零 chunk 是“全屏障”默认，不是“全空”）；粗格也需共享单例或 6 MiB。本文要求哨兵/单例，因此均匀域只占顶层引用；这是第四轮为“默认 BARRIER”极性补上的表示设计（S-13）。若 05 实测哨兵/单例的查询或更新成本不可接受，再评估替代隐式表示（ADR-006 复审条件；二值语义不变）。
- `【估算】` **COW 单批瞬态：**
  - 单格变化：新页 512 B（MIXED；若页从/到隐式状态可能不分配/释放）、新 bucket 约 2.1–2.3 KiB、至多 3 个根 chunk × 4 KiB = 12 KiB、顶层数组约 0.05–0.1 MiB → 约 **<0.15 MiB** 额外（估算；不含旧对象 GC 延迟）。
  - 一批触及 `k` 个页：新页 `~k×512 B`、新 bucket/根 chunk 按脏数量；最坏一批触及全图 → 新快照可能再分配一份约 140–160 MiB 的占用结构，同时旧快照仍被读者/旧引用持有 → **峰值可达约 2×～3×**；这种全图批次只能在后台/离线处理（05 的批量/重建场景），不应出现在 200 跨度单点路径上。
  - GC 回收旧快照/旧 chunk 的时机由 JVM 决定；高更新率下需测分配速率/GC 停顿；off-heap/引用计数是后续选项。不要在没有实测的情况下宣称“无 GC 压力”。
- `【事实】` bucket 摘要（6 MiB）+ 根极值表（12 MiB）= 18 MiB 是**满配**；稀疏/均匀时未触及/哨兵 chunk 不分配（根 4 KiB/chunk、bucket 1.5 KiB + 页槽/粗格）。典型 200 跨度约 1–2 MiB（§7.5），均匀域顶层 <0.1 MiB。
- `【事实】` 旧“全 FULL 热 ≈40–51 MiB”不再成立：二值下全 BARRIER 是缺省，可在 `null` 表示下接近 0；全 PASSABLE 用单例/`EMPTY_CHUNK` 哨兵也接近 0。**全混合**才是 156–157 MiB 的最坏。

### 7.3 冷存档账本（落盘，压缩后）

**公式（RAW 最坏；压缩只会减少存储载荷，但帧头不消失）：**

```
coldBytes ≈ 320 + 16 + dirFrameBytes + Σ_{i ∈ MIXED pages} (16 + storedBitmap_i)
dirFrameBytes = 16 + storedDirBytes（storedDirBytes ≤ 1,048,576；RAW 时 = 1,048,592 B）
rawBitmap_i = 512                                  // 只有 PASSABLE 位图；无 flags、无 unknown 位图
storedBitmap_i = min over codecs(encoded 512 B)（不可压时 = 512，RAW）
```

- `【事实】` 页目录帧（RAW 最坏）`16 + 1,048,576 = 1,048,592 B ≈ 1.0 MiB`；header/footer 336 B；未压缩/不可压帧下：`storedBitmap_i = 512`。
- `【估算】` **最坏二值、全已知、50% 随机（所有页 MIXED）：** `m=262,144`；每页原始载荷 `512 B` → 帧 `16 + 512 = 528 B`；总页帧 `262,144 × 528 = 138,412,032 B = 132.0 MiB`；加目录帧 RAW `1,048,592 B ≈ 1.0 MiB` + header/footer 336 B → `139,460,960 B ≈ 133.0 MiB`。若用 zstd 且不可压，每页 zstd 帧开销约 10–15 B → 额外约 2.5–3.75 MiB → 约 `135.5–136.8 MiB`。**设计估算：约 133 MiB（RAW 不可压）～137 MiB（含 zstd 帧开销）；对外记作“约 133–140 MiB 量级”。** 不是实测；低于 256 MiB，但**不是“远低”**。
- `【事实】` **旧三值最坏（~260–261 MiB、202.9 MiB 熵下界）已随 UNKNOWN 删除，不再存在。** 二值 PASSABLE 位图最坏就是 128 MiB（不可压时），没有第二套 unknown 位图；归档最坏由页帧+目录+帧头决定，约 133–140 MiB 量级。
- `【估算】` **空/稀疏 domain 的目录可压缩性：** 1 MiB 原始目录绝大多数条目是 `ALL_BARRIER`（`0x00000000`）或 `ALL_PASSABLE`（`0x00000001`），压缩后很小；空/全 BARRIER/全 PASSABLE domain 无 MIXED 页 → 无页帧，主要是 header/footer + 压缩目录，**估算“数 KiB–数十 KiB 量级”**（需实测）；200 跨度稀疏壳的目录/页帧同样显著小于最坏。
- `【估算】` **全 ALL_BARRIER / 全 ALL_PASSABLE domain：** `m=0` → 无页帧；仅目录帧（压缩后很小）+ header/footer；冷存档极小（可能 <数十 KiB）；热快照在哨兵/单例下只占顶层引用（<0.1 MiB）。**冷小/热也小**（全 PASSABLE 若不使用 `EMPTY_CHUNK` 哨兵则热 +12 MiB 根表；要求实现使用哨兵）。
- `【事实】` 冷存档必须包含：页目录、全部 MIXED 页 PASSABLE 位图、header/policy/mapping 绑定、校验；粗/根摘要不落盘（默认）。整页 ALL_BARRIER/ALL_PASSABLE 只占目录 2 bit/页，无页帧；没有“逐格 unknown 才占 512 B”的第三类。

### 7.4 信息论下界：为什么不能把“随机 50%”说成可压到远低

`【事实】` 对独立同分布、**屏障密度** `p` 的二值占用（PASSABLE 概率 `1−p`），香农熵下界为 `N · H₂(p)` bit，`H₂(p) = −p log₂p − (1−p)log₂(1−p)`；任何无损压缩后的载荷不小于该熵（对随机数据以高概率不能低多少；固定长度编码的期望长度 ≥ 熵）。其中 N=2^30。**记 `p` 为 BARRIER 占比**；把 PASSABLE 当“1”不改变熵（`H₂(p)=H₂(1−p)`），所以“只显式存 PASSABLE 集合”不会降低随机最坏下界。

| 屏障密度 p | H₂(p)（bit/格） | 全图熵下界 | 说明 |
|---:|---:|---:|---|
| 50% | 1.000 | **128.0 MiB** | 不可压；最坏二值的下界就是原始位图 128 MiB |
| 10% | 0.469 | 60.0 MiB | 仍然很大，随机稀疏压缩不到“远低” |
| 1% | 0.0808 | 10.3 MiB | 概率均匀分散时仍远高于典型建筑 |
| 0.1% | 0.0114 | 1.46 MiB | — |
| 0.01% | 0.00147 | 0.19 MiB | 200 跨度壳的屏障密度约 0.022% → iid 下界约 0.4 MiB；真实结构更聚集，可进一步压低 |

- `【事实】` 所以：**全图 50% 独立随机屏障的冷载荷 ≈ 128 MiB 是不可压缩的**；任何声称“压缩后几十 MiB”的说法对这种输入都错。我们的最坏估算约 133–137 MiB（133–140 MiB 量级）是“128 MiB 载荷 + 帧/目录开销”，而不是“压缩奇迹”。
- `【事实】` 为什么典型建筑远低：建筑是**聚集的**（大部分细页 ALL_BARRIER 或 ALL_PASSABLE，不分配；MIXED 页的位图很稀疏且相关性强），压缩器 + 隐式页状态 + 稀疏/哨兵摘要共同把典型冷存档压到很小。空岛/太空建筑尤其是“大片真空（PASSABLE）中的薄壳（BARRIER）”。但这是数据分布性质，**不是最坏保证**。
- `【事实】` 旧三值均匀随机（BARRIER/UNKNOWN/PASSABLE 各 1/3，熵 `log₂3 = 1.585 bit/格` → 202.9 MiB；双位图原始 256 MiB、含帧约 260–261 MiB）**已随 UNKNOWN 删除**；本设计不定义第三类，不再有对应的最坏/下界/`trit` 编码讨论。任何旧的 260/261/202.9 数字不再引用。
- `【推断】` 实际 zstd/deflate 在稀疏位图上的表现会优于 iid 上表（结构聚集），但不会推翻上述随机下界；05 必须同时测“真实建筑语料”和“随机最坏”，不能只报均值/典型压缩率。

### 7.5 典型与最坏场景账本（全部为设计估算，待实测）

| 场景（假设） | 细页情况（假设） | 冷存档 `.sbm` v2 估算 | 热快照估算（逻辑） | 备注 |
|---|---|---|---|---|
| 全 BARRIER（缺省）domain | m=0；目录全 0 | 无页帧；目录压缩后极小 + header/footer；**数 KiB–数十 KiB 量级** | `bucketTop`/`rootTop` 全 `null`；顶层引用 **<0.1 MiB** | 默认 ALL_BARRIER；不物化摘要 |
| 全 PASSABLE domain | m=0；目录全 `ALL_PASSABLE` | 无页帧；目录压缩后极小 + header/footer；**数 KiB–数十 KiB 量级** | 共享 `ALL_PASSABLE` 单例 + `EMPTY_CHUNK` 根哨兵；顶层 **<0.1 MiB**（若不用哨兵物化：根 12 MiB + 粗 6 MiB） | 依赖 S-13；冷小/热小 |
| 200 跨度空心壳（约 240k 屏障、1 格厚；`O=(0,-64,0)`；其余 PASSABLE） | 约 1,014 个 MIXED 页（表面）；其余 ALL_PASSABLE/BARRIER | 原始页帧 `1,014×528 B ≈ 0.51 MiB`；压缩后 **约 0.2–0.6 MiB**；目录压缩后小 | 位图 ~0.5 MiB + 页元数据 ~0.03 MiB + 粗格 bucket（约 56–125 个×2.1–2.3 KiB）≈0.12–0.28 MiB + 根 chunk（约 147 个×4 KiB）≈0.6 MiB + 顶层 → **约 1–2 MiB** | 若内部有地板/家具/更多混合页，按页数线性增；壳跨粗格/根 chunk 时取上限；哨兵/单例不物化其余均匀区域 |
| 200³ 内完全随机 50% 屏障（约 2,197 页） | 13³=2,197 MIXED；屏障 ~1.1 MiB raw | 页帧 `2,197×528 B ≈ 1.11 MiB`；目录/头（压缩后）；**约 1.2–1.5 MiB** | 位图 ~1.07 MiB + 页元数据 ~0.07 + 粗格 bucket ~0.13–0.2 + 根约 0.6 + 顶层 ~0.05 → **约 2 MiB（1.5–2.5 MiB 量级）** | 较 200 壳更密；无压缩收益（随机） |
| 全图 50% 随机二值（最坏常规） | m=262,144（全 MIXED） | **约 133–137 MiB**（RAW 133.0；含 zstd 帧开销约 135.5–136.8；对外 133–140 量级） | **约 156–157 MiB**（128 + ≤8 + 约 8.1–9.1 + 12；逻辑） | 不可压；仍 <256 MiB 冷，但非“远低”；热另算；无 unknown/三值行 |
| 全图 MIXED 但所有页极稀疏/可压（对照，非承诺） | m=262,144；位图高度可压 | 视 codec/语料；可能显著小于 133 MiB | 仍约 156–157 MiB（热不压缩；位图 128 MiB 在内存中是固定 512 B/页） | 冷热分离；热按页位图计 |
| 典型服务器（多个 200 跨度壳体 + 少量机器） | 数千 MIXED 页 | 约 **1–5 MiB 量级**（需真实语料） | 约 **3–8 MiB 量级**（估算） | 仍是稀疏；实际取决于混合页/根 chunk 分布 |

- `【事实】` 行内算术：200³ 的 `13³=2197` 页；1014 页 ≈ `6×13×13` 个面页（粗略，角/重叠会少一些）；`1014×528 B ≈ 0.51 MiB` 页帧；200 粗格触及约 4³=64 个粗格（表面约 56 个 MIXED），根 chunk 约 `3×7×7 = 147` 个（每轴 7×7，共 3 轴）→ 约 0.6 MiB。所有“约”数受真实建筑形状、坐标对齐、codec、哨兵是否命中（均匀 chunk）等影响，必须 05 实测。
- `【推断】` 对用户“冷存档 <256 MiB 且尽量远低”的期望：**典型建筑远低可以争取；随机最坏二值约 133–137 MiB（不保证远低）；不再有“任意三值随机超 256 MiB”的问题，因为 UNKNOWN 已删除。** 这是必须如实告知的边界，而不是用“位图 128 MiB”糊弄过去。
- `【待确认】` 热内存预算能否容纳最坏 ~157 MiB 逻辑 + seal 结构 + JVM/GC？若不能，需要 off-heap/分片/降低热索引（如关闭根极值，改用层次-only 6 MiB 根 presence；或 22-bit 根打包）或更多内存；这是部署预算问题（§11 U-03）。冷 256 MiB 与热预算分开。

### 7.6 稀疏分配、隐式状态、压缩策略与最坏体积

**稀疏与隐式（`【设计选择】`）：**

- 细页：`ALL_BARRIER`（缺省）/`ALL_PASSABLE` 零载荷；只有 `MIXED` 分配 512 B PASSABLE 位图。空岛/太空建筑绝大多数页为 ALL_PASSABLE（空气）或 ALL_BARRIER（实心），不分配；全实区域/未触及区域（默认 BARRIER）零页帧。
- 粗摘要/根极值：按粗格/根 chunk 惰性；`null`=全屏障（默认）、共享单例=全 PASSABLE 粗格、`EMPTY_CHUNK`=全空根 chunk；空/均匀区域不占 6/12 MiB 满表。加载时只构建存在内容的条目；全 BARRIER/全 PASSABLE 域不需要满配摘要数组。
- 根记录：全 0 = `FULL_RECORD`（极值 `(min=0,max=1023)`；缺省全屏障线即此值，仅两端有屏障的线也是此值；**记录不能反推整线全屏障**）；`EMPTY_RECORD=0x0020_0400`=无屏障线。**不要把“全 0 chunk”误解为“空线”**：在默认 BARRIER 模型下未分配/零 chunk 是缺省全屏障线；空线用 `EMPTY_RECORD`/`EMPTY_CHUNK` 哨兵。旧 v0.1 把未分配 chunk 读作 `EMPTY_RECORD`（零值=空线）；本设计反过来——未分配为零值=缺省全屏障线、空线用非零哨兵——以匹配“只显式记录 PASSABLE、其余默认 BARRIER”。
- 页 bucket 为 `null` 表示全 BARRIER 粗格；全 PASSABLE 用共享单例；非均匀粗格才分配 bucket/摘要。更新/加载时按需物化；折叠可选。
- 没有 unknown 页/unknown 位图/unknown 计数；缺省是二值默认，不是第三态。

**压缩（`【设计选择】`；选型/实测归 06/05）：**

| 层 | 策略 | 说明 |
|---|---|---|
| 页帧 | per-page codec：RAW / DEFLATE（核心）；ZSTD/LZ4（可选 SPI）；选最小 | 随机数据回退 RAW；稀疏 PASSABLE 位图可压缩；每页 16 B 帧头 + codec 开销；不虚称压缩率 |
| 目录帧 | 同 codec（RAW/DEFLATE/ZSTD/LZ4），整 1 MiB | 空/稀疏/均匀时压缩显著；最坏随机目录接近 1 MiB |
| 粗/根摘要 | 不落盘；可选 cache | 派生；不参与压缩账本 |
| 可选页编码 | RLE、分组帧（多页一帧） | v2 不实现；先确认需求与基准；**trit 编码不再考虑（UNKNOWN 已删除）** |
| 分组帧 | 多页一组压缩（降低 16 B/页帧开销、提高压缩率） | 未来优化；v2 逐页；若 05 测出帧开销/压缩率问题再升 feature |
| 原生 zstd/lz4 | 通过 `ServiceLoader` 可选；未注册时核心仍能读写 RAW/DEFLATE | 安全性/离线可用性/许可证见 06；核心不含 native 依赖（00 D-11） |

- `【事实】` 压缩只能减少 `storedBitmap`，不能消除每页 16 B 帧头（或每帧 codec 自身开销）、目录/头/footer；最坏随机二值下 128 MiB 载荷不可压。
- `【设计选择】` 不建议把“随机 50% 可压到远低”写进任何承诺；05 的压缩验收应分别给出：空、全 PASSABLE、全 BARRIER、壳、典型服务器、全 MIXED 随机 50%、200³ 随机等语料的归档字节数与压缩后/原始比。**不再有三值随机语料门槛**（旧 ARC-9、旧 C-11 等 UNKNOWN 用例退役；C-32/W13 等以 05 第四轮二值重写版为准，§10.1）。
- `【推断】` 对典型薄壳，目录压缩 + 稀疏位图压缩通常使归档显著小于页帧 RAW 和；但若只存几百个页，逐页帧头（16 B/页）本身相对页载荷不可忽略；分组帧可作为后续优化。

### 7.7 预算结论（给用户/lead 的一页话）

1. **冷存档（落盘，压缩后；仅 StarMap `.sbm`，不含独立群存档；Q-12/Q-13 后置，仅设计信息/非当前验收门槛）：** 典型空岛/太空薄壳“远低 256 MiB”是合理目标（设计估算 0.2–0.6 MiB/200 跨度壳；数千混合页约数 MiB 量级）；**最坏全图 50% 随机二值约 133–137 MiB（133–140 MiB 量级）**：<256 MiB，但非“远低”；128 MiB 是信息论下界。**三值/UNKNOWN 的 260–261 MiB 最坏与 202.9 MiB 下界已作废。**
2. **热快照（运行期）：** 满配摘要 + 全 MIXED 二值约 **156–157 MiB 逻辑估算**（JVM 实际更高）；典型 200 跨度约 **1–2 MiB**；200³ 随机约 **2 MiB**；均匀域（全 BARRIER/全 PASSABLE）在哨兵/单例下顶层 **<0.1 MiB**；全 PASSABLE 若不使用哨兵则根摘要 +12 MiB（要求使用 `EMPTY_CHUNK`）。热内存与冷存档预算分开；JVM 堆/GC/旧快照峰值需 05 实测并确认部署内存。
3. **必须落盘：** 页状态目录 + MIXED 的 PASSABLE 位图 + 绑定/版本/校验/恢复元数据；**可派生：** 粗格柱体位（6 MiB）、根双极值（12 MiB）、bucket、页计数、任何 cache。没有 unknown 位图/未知计数/未知摘要。
4. **不要混淆：** “128 MiB 原始 PASSABLE 位图”只是二值随机数据的下界；不是总内存，也不是压缩承诺；不要把“存了 128 MiB 位图”当成“冷存档 <256 MiB 自动成立”，也不要忽略帧/目录/摘要/瞬态/热开销。也不要再引用旧 24/12/175/303/260 MiB 数字。
5. **已确认/后置：** A1=Q-01 A（已确认）、Q-05 单 domain/开放边界（已确认）、**Q-09 群存档独立且含 B 类型（已确认；`.sbm` 无 B 类型/sidecar）**、**Q-06 领域常驻（已确认）**；**热内存/体积/性能后置（Q-07/Q-12/Q-13，仅设计信息）**；剩余 codec/native（U-05）、群存档 DB/schema（见 03/04）等见 §11。

---

## 8. 动态更新、COW 快照与并发边界

> 本节给出存储层的写者/读者模型与 COW 结构；`PublishedState`/fence/epoch/恢复状态机、`EngineStatus`、`PENDING`/`UNAVAILABLE` 等以 [04](04-concurrency-and-integration.md) 为准。存储层不自行发布游戏状态，也不实现队列/背压/readiness 判定。

### 8.1 所有权、发布与读者可见性

`【设计选择】`（与 lead 裁决、04 对齐）：

- **唯一写者：** 每个 domain 的 `StarMapStore` 只由 structure worker 独占访问；没有并发 `apply`。engine 在 worker 上串行处理批次并分配 revision。
- **可变的只有草稿：** `apply` 从当前 `StarMapSnapshot base` 出发，通过 COW 构造全新的不可变 `StarMapSnapshot S'`；草稿中未被共享的页/bucket/root chunk 可以先改，已发布对象一律不改。成功后才把 `S'` 交给 engine。
- **一次原子发布：** engine 把 `S'` 与同 revision 的 seal 结果放进 `PublishedState`（04：`PublishedState(EpochId epoch, PolicyVersion policyVersion, Revision revision, StarMapSnapshot starMap, SealSnapshot seal)`，字段名/最终结构以 04 为准），通过一个 `AtomicReference<PublishedState>`（或等价同步方式）发布。**读者只从同一个 `PublishedState` 对象取 `starMap` 与 `seal`**；禁止 `StarMap(r)+Seal(r−1)` 混读。存储不再另设“读者可见 current”入口；`StarMapStore` 是 worker 内部对象，不进游戏查询 API。
- **读者：** 查询线程/其他 worker 读取已发布快照的 `columnAt`、`sealClassAt`、`nearestBarrierDistance`、`raySegments` 等只读方法；获取快照引用一次后整次查询用同一快照；无锁、无写者阻塞、无半构建状态。快照是不可变对象：字段 final、数组在发布后不再修改、无读路径惰性初始化（惰性分配/哨兵物化只发生在加载/apply 的构建阶段）。
- **旧快照：** 批次期间 engine/seal 持有 `base` 以计算 old segments；读者也可能仍持有旧 `PublishedState`。旧快照必须保持完全可用直到最后一个引用释放；在 JVM 堆上由 GC 回收。若未来把位图放到 off-heap/原生内存，需要引用计数/epoch 回收（如 `Arena`/`MemorySegment` 的生命周期管理）；本轮不设计，也不在首版使用。
- **可见性/revision：** `StarMapSnapshot.revision()` = 该快照占用状态的 revision；`SealSnapshot.revision()` 必须相同；`PublishedState.revision()` 是发布点。查询到的结果只对“该快照的 revision”是事实；世界可能有更新的 accepted revision 未发布；freshness/readiness gate（epoch、accepted==applied、未 resync、完整基线等）由 04 的查询层判断，未收敛时返回 `PENDING`/`UNAVAILABLE`（04），不得把旧快照当当前发布 SEALED。存储不判断 freshness，也不自行声明 SEALED。
- **失败语义：** 若 `apply` 校验失败/OOM/异常，草稿丢弃，`base` 仍是 store 的 lastApplied，engine 不发布 `S'`；不会出现占用已改但 seal 未改的发布对象。若 seal 更新失败，engine 同样不能发布 `S'`（否则出现 StarMap 新、Seal 旧/缺）；由 04 决定重试/回退/进入 RESYNC。旧发布对象可继续供历史/展示读取，但按 04 的 freshness gate 不得当作 current 报 SEALED；accepted 已推进时查询返回 PENDING。 
- **存储不发布：** 存储只能交出完整二值基线的不可变快照；是否就绪、能否发布、`PENDING`/`UNAVAILABLE` 的呈现完全由 04 的 engine 状态/readiness gate 决定。原始缺省 ALL_BARRIER 不是“已确认基线”。

### 8.2 COW 粒度、复制路径与成本

`【设计选择】` 快照采用以下结构（逻辑布局；实现可为并行原始数组/arena，避免逐页对象）：

| 结构 | 满配规模 | 发布后是否可变 | COW 时克隆什么 |
|---|---:|---|---|
| `bucketTop`：`CoarseBucket[4096]` | 16–32 KiB | 否（数组与新 bucket） | 每快照复制顶层数组；只新建/替换脏粗格的 bucket；`null`=全 BARRIER，共享 `ALL_PASSABLE` 单例 |
| `CoarseBucket`：64 页槽（状态 + MIXED 页引用）+ `3×64 long` 粗摘要 + 状态 | 约 2.1–2.3 KiB/非均匀粗格（含 1.5 KiB 摘要） | 否 | 每个脏粗格复制一个 bucket（含其 64 页槽与 1.5 KiB 屏障位）；未脏粗格共享旧 bucket；从 `null`/单例物化时新建 |
| `FinePage`（MIXED）：状态/计数/flag + `long[64]` PASSABLE 位图 | 约 0.5 KiB + 头（512 B 位图） | 否 | 每个脏页复制一份 512 B 位图与计数；未脏页共享；隐式 ALL_BARRIER/ALL_PASSABLE 不分配对象 |
| 根极值 chunk：`int[1024]`（4 KiB） | 12 MiB 满配 | 否 | 只复制含脏根线的 chunk（单格最多 3 个 chunk：每轴各一条根线所在的 32×32 块）；`null`/`EMPTY_CHUNK` 哨兵按需物化为新数组 |
| `rootTop`：每轴 `RootChunk[1024]` 或 `int[3072][]` | 约 12–24 KiB | 否（顶层数组） | 每快照复制 chunk 引用顶层数组；未脏 chunk 共享 |
| 其余（states、counts、可选根 presence cache） | — | 否 | 若实现则同样按脏块复制/重建 |

- `【估算】` **单格分类变化的 COW 复制量：** 1 个 bucket（≈2.1–2.3 KiB）+ 1 个页（≈0.5 KiB；若页状态在隐式/显式间切换可能为 0 或 512 B）+ 至多 3 个 root chunk（3×4 KiB = 12 KiB）+ 顶层数组（约 0.05–0.1 MiB 的引用复制；若顶层用“写时替换的小数组”可更少）→ **约 <0.15 MiB 级**（设计估算，不含对象头/GC）。加上 §5.7 的摘要重建（约 ≤96 次粗格位检查 + ≤36 次页行掩码/状态读取的保守上界）是单格 apply 的工作量；**不是**全图复制。
- `【估算】` **批量：** 每个触及的粗格/页/根 chunk 各复制一次；去重后与脏数量成比例。最坏一批触及全图 → 新快照可能包含整套新页/bucket/chunk，约再分配满配规模（约 140–160 MiB），旧快照仍然被持有 → 峰值可达 2×～3×；大范围变更（全图 fill、加载/重建、策略变化）只能在后台/离线，并按 04/05 的批处理/重建路径处理，不承诺 20 ms 后台收敛。
- `【事实】` **不能就地改共享对象：** 只要 draft 中某页/bucket/chunk 仍引用旧快照的对象，就必须先克隆再改；clone-on-write 的第一次写入口统一（例如 `draft.pageForWrite(p)`、`draft.bucketForWrite(c)`、`draft.rootChunkForWrite(a,u,v)`）。旧快照的 `long[]`/`int[]` 数组在发布后绝不再写；共享的 `ALL_PASSABLE` 单例/`EMPTY_CHUNK` 哨兵也绝不能被原地修改。测试需比较旧快照在 apply 前后的 `columnAt`/摘要哈希（§10）。
- `【设计选择】` 页位图用 `long[]` 复制（512 B）很快；若后续页池/arena 改成槽位复用，必须用引用计数或 epoch 保证旧快照不看到被复用的槽。首版用不可变对象/数组 + GC 最简单正确。
- `【设计选择】` 根极值 chunk 的 4 KiB 复制对单格是 `12 KiB`，占单次 apply 分配的大头；若 benchmark 显示 GC/分配成为瓶颈，可：(a) 把根极值拆成更小 chunk（16×16 线 = 1 KiB，但 1 条线仍在一个 chunk；单次最多 3×1 KiB=3 KiB；顶层数组/索引更多）；(b) 对根极值做少量可变的“双缓冲/分代”；(c) 退回层次-only（少 6 MiB 根表，但 Column 更慢）；(d) 22-bit 紧凑打包（8.25 MiB）。这些是后续优化选项；**当前默认** 32×32 线/chunk，因为单格 12 KiB 在后台 worker 上不大且实现简单。
- `【事实】` COW 的根 chunk 映射：一条根线 `(u,v)` 属于 `chunk=((u>>5)<<5)|(v>>5)`；一个改变点 `p` 对每个轴只产生一条根线 → 每轴至多 1 个脏 chunk → 至多 3 个。若同一 batch 多个改变点落在不同 chunk，则逐个克隆（去重）。
- `【设计选择】` 顶层引用数组每快照复制一份（4096 个 bucket 引用 + 3×1024 个 chunk 引用），约 30–50 KiB；这是保证“发布后顶层不可变”的最简单方式。若将来优化，可用持久化向量/分块顶层，但收益相对页/摘要较小，先不做。
- `【设计选择】` 哨兵物化：写脏线/chunk 前若引用 `null`（全屏障）或 `EMPTY_CHUNK`（全空）或共享 `ALL_PASSABLE` 单例，先在 draft 中物化为可写对象再改；旧快照仍指向原哨兵/单例。未受影响的 chunk 保持共享。

### 8.3 `apply` 的原子性与校验（结合 §5.7）

- `【设计选择】` `StarMapStore.apply(batch, targetRevision, policy)` 是 worker-only、非阻塞查询的；它先校验、后构建；任何失败不得泄露半成品。校验清单：
  1. `targetRevision` 与当前 store 的 lastApplied 关系合法（正常 `>`；不跳号/冲突由 04 的 engine 保证；存储拒绝回退到 ≤ 当前 revision）；`policy` 与快照的 `sealPolicy` 兼容（同一二值策略/同一 fingerprint；若策略变了，必须走重建/`replace` 新基线，不走普通 apply）。 
  2. 对每个（合并后的）`BlockChange`：`policy.classify(beforeStateId) == base.sealClassAt(pos)`；`before/after` 链一致；`pos∈W`；同坐标重复合并规则；no-op 跳过；分类结果只能是 PASSABLE/BARRIER（二值全覆盖，无 UNKNOWN）。若不一致 → `StarMapConsistencyException`，整批拒绝。 
  3. 若 `newClass != oldClass`：按 §5.7 更新（PASSABLE↔BARRIER）；若仅类型变：不触碰占用结构，但 `occupancyChanged=false`，revision 仍推进。 
  4. 写入后摘要重建；可选 `verifySummaries`（开发/测试默认开；生产可抽检/后台校验）检查脏线/粗格/哨兵物化；发现不一致 fail-fast。
  5. 成功返回 `StarMapApplyResult(snapshot, occupancyChanged, D)`；engine 检查 readiness 后发布。
- `【事实】` 校验失败时旧快照完全不变；worker 的 lastApplied 也不变；engine 不发布；由 04 的 `SubmitResult`/RESYNC 流程恢复（04）。 
- `【设计选择】` 不要在 `apply` 中做 I/O/序列化/发布；序列化由独立保存路径读快照（§6.5/§6.7），不阻塞 apply。 

### 8.4 加载、卸载、策略变化与全量重建（不是普通 delta）

- `【事实】` 以下不是“单格分类变化”，不得用 `apply` 的局部候选/局部摘要路径假装处理：
  - 整域从缺省/旧状态变为完整二值基线（整域初始加载、恢复、重建、resync）；
  - 整域失效或重新同步（旧基线不再当前；**不是游戏 chunk 卸载**）；
  - 全量重建、策略/映射变化、全图 fill/替换、跨 domain 合并/拆分（首版不支持后者）。
  原因：加载/卸载/策略变化会改变大量格的分类及所有穿过这些区域的射线与大量 A/B/群；影响面是全局候选，不是局部 3070 上限（01 §7.4、03/04）。
- `【事实】` 没有 `UNKNOWN` 转移：没有 `UNKNOWN→BARRIER/PASSABLE` 的普通 delta；也没有 `UNKNOWN→KNOWN` 的逐 chunk 增量语义。策略是二值全覆盖，state 永远映射到 PASSABLE/BARRIER；**整域加载/恢复/重建 = 二值基线整体替换；游戏 chunk 卸载不改变 StarMap（ADR-008）**；策略变化 = 全量重新分类/重建。
- `【设计选择】` 存储为这些操作提供两条路径（API 见 §9）：
  1. **新基线替换：** 由 core 从权威整域世界/完整基线源（`WorldSnapshotSource`，04；不依赖游戏 chunk 加载）重新分类，构造**整域**完整 `StarMapSnapshot`（可经批量构造/加载/归档载入），worker 用 `StarMapStore.replace(newSnapshot)` 切到新基线；engine 在 seal 重建/就绪后发布同 revision 的 `SealSnapshot`；期间按 04 返回 `Pending`/`Unavailable`（`EngineStatus`: STARTING/REBUILDING/RESYNCING ⇒ `Pending`；FAILED/CLOSED ⇒ `Unavailable`），不发布 SEALED。
  2. **批量二值分类变化：** 若 core 能提供完整的逐格**二值**变化（PASSABLE↔BARRIER，例如大范围 fill）且批次不是加载/策略切换，存储可按 §5.7 的通用批量 apply 更新页/摘要（正确性仍成立：摘要由页重建）；但 seal 的候选集/群维护不能只用普通 Cand——需 03/04 的脏区重建逻辑。是否走 apply 还是 replace 由 04 按变更规模/语义决定。
- `【事实】` 加载/卸载/策略变化后，旧 `PublishedState` 可能仍被读者持有，但它对应旧 epoch/revision；04 的 freshness/readiness gate 必须阻止把它当 current 报 SEALED。存储不负责 gate，只保证快照不可变与 revision/元数据正确。
- `【设计选择】` 启动流程建议（细节 04）：`StarMapArchive.load` 校验 v2 → 校验 `PolicyFingerprint`、`worldKey/worldOrigin`、token/durable 点 → 重建摘要 → 若权威世界与 `.sbm` 同一已持久化点且 seal 可重算/恢复则使用；否则从权威世界构建整域完整二值基线；任何不确定 → `Pending`/`Unavailable`，不直接 SEALED。`.sbm` 是派生加速，不是权威。**独立群存档**单独加载/校验 A `(坐标, armDir)`、根 A/B 锚点、B `(坐标, 类型)` 与绑定；由 A 坐标重建 `A_set`、由 `armDir`+根锚重建 `A_tree` 并校验；不一致/缺类型/错朝向/非法根锚 → 不以旧群存档报 SEALED，按当前 StarMap 重算/补齐（无效树则重建合法树；§6.9、04/03）。
- `【事实】` 04 的 engine 契约**移除** `Coverage`（KNOWN/UNKNOWN 页）、`markUnknown`/`UnknownReason`；**领域 StarMap 全量常驻**；整域加载读取/分片只在适配层/staging/Builder；游戏 chunk 生命周期不是覆盖/就绪/基线切换信号。本文的 `LoadedSector` 是整域完整二值基线的加载产物，不是带逐页已知性标记的部分 StarMap。
- `【待确认】` 是否需要增量 checkpoint/WAL（04）与 `.sbm` 保存频率；02 只提供格式与单文件原子写。

### 8.5 线程边界速查

| 角色/线程 | 允许做什么 | 禁止做什么 |
|---|---|---|
| Minecraft 主线程 / 适配层 | 捕获/规范化方块变化，构造不可变 `ChangeBatch`，有界入队；读取已发布 `PublishedState` 做轻量玩法判定（若需要）；在 staging 中按区域读取以构造整域完整基线（若只能经游戏读取）；同步/对账提示 | 任何 Column 长扫描、摘要重建、压缩/解压、磁盘 IO、等待写者锁、复制大数组；把游戏 chunk 加载/卸载当 StarMap 就绪/覆盖/基线切换；把部分加载当正式快照计算 |
| Structure worker（唯一写者） | 取批、校验、`StarMapStore.apply`（COW/摘要）、驱动 seal 更新（`A_set`/`A_tree` 原子更新；树切/B∩A 合并/reroot；整域构建/重建时生成并校验初始树）、组装 `PublishedState`、可选触发保存；读取运行期 `BlockStateView` 刷新 B 类型；在整域就绪后发布；把群数据（A `(坐标, armDir)`+根锚、B `(坐标, 类型)`）/B 类型交独立群存档持久化 | 多个 worker 同时写同一 domain；在读/写路径使用未同步的可变共享状态；阻塞主线程；未就绪时发布 SEALED；把 B 类型/群数据/A 朝向/`A_tree` 写进 `.sbm`；在 `A_set`/`A_tree` 不一致时发布 |
| Seal engine（03） | 读取 old/new `StarMapSnapshot` 的只读方法，算 Cand、更新 A/B/群/`A_set`/`A_tree`/认证（树切候选、B∩A 合并、逐边 reroot、新树先建后并；B 只由 `A_set` 整组推导）；只读运行期 `BlockStateView` 为 B 取运行期 type；产出群数据供独立群存档持久化 | 直接改 StarMap 位图/摘要；假设所有 6 个邻居足够；把未就绪快照当当前；把 BARRIER 忽略；逐块构造 B（ADR-006 §5）；把群数据/A 朝向/`A_tree` 写入 `.sbm`；`A_set`/`A_tree` 不一致仍发布 |
| 查询线程（游戏逻辑/诊断） | 读取同一 `PublishedState` 的 starMap+seal；调用 `columnAt`/`nearestBarrier`/`raySegments` 只读；未就绪时按 04 返回 `PENDING`/`UNAVAILABLE` | 读 `StarMapStore.current()`/lastApplied 作为游戏判定；混读不同 revision 的 starMap 与 seal；写任何快照对象；把缺省 ALL_BARRIER 当已确认基线 |
| 保存线程（可独立） | 从不可变 `StarMapSnapshot` 流式读、压缩、写临时文件、原子 rename；同一 domain 的保存串行化；写 `.sbm` v2（仅 StarMap）；**独立群存档**由单独持久化路径/外置 DB 按群写（A `(坐标, armDir)`+根锚、B `(坐标, 类型)`） | 修改快照/占用；与另一保存并发写同一目标；声称保存=已发布；写 v1 三值格式；把 B 类型/群数据/A 朝向/`A_tree` 写进 `.sbm` |
| 加载/重建线程 | 读 `.sbm` v2、校验、重建摘要、构造整域完整二值基线；交给 worker `replace`；读 v1 时明确拒绝并走权威重建；独立群存档按群加载/校验（不阻塞 StarMap 加载） | 直接替换已发布引用或让读者看到半构建快照；跳过 policy/hash/格式校验；把损坏目录当全 BARRIER 默认；把 v1 的 UNKNOWN 猜成 BARRIER/PASSABLE；让 StarMap 加载依赖群存档 |

- `【事实】` 多人读、单人写；读者之间无锁；`Column` 的只读路径不获取写锁。唯一可能的竞争是“发布引用”的原子读写（`AtomicReference`/volatile），以及 GC/引用计数生命周期；没有细粒度锁。 
- `【推断】` 多核并行在 MVP 中的自然落点是：多个 domain 各自 engine（独立写者/线程）、seal 的并行/分区（03/04）、加载/全量重建的分块并行；单个 domain 的写者保持单线程以保证顺序/摘要一致。是否对单 domain 内部再分区并行，需要 03/04/05 评估一致性与收益；存储不预先设计分区写者。 
- `【设计选择】` `ColumnResult`/`RaySegments` 等返回值是不可变值对象；`raySegments` 每次返回 6 元素列表（小分配）。若 05 发现分配/GC 对热路径有影响，可提供无分配回调/复用缓冲的变体；**先保持 API 简单、语义清晰**。 

---

## 9. 职责边界与对外 API 草案（二值迁移目标）

> **重要状态说明：** 现有 `starbeam-core`/`starbeam-reference` 的 `ColumnResult`（hits+unknown）、`SealClass.UNKNOWN`、`BoundaryCell.Unknown`、`raySegments`（UNKNOWN 不截断）等仍是 **v0.1 三值 legacy**；它们不是本文二值契约的实现，不能用来验证本文。下面的接口是**第四轮迁移目标/建议**；已由 lead 裁决的语义（六位 hitMask、二值 SealClass、无 unknownMask、B 两类）以 ADR-006/01 为准，具体 Java 名称/访问器可在迁移时微调。`StarMapStore`/`StarMapArchive`/`PolicyFingerprint` 等生产 API 仍为建议、待下一轮冻结。
> 04 对齐：`SealState = {SEALED, OPEN}`；`PENDING`/`UNAVAILABLE` 是查询/生命周期结果，不是 `SealState`、不写进 `SealGroupView.state()`；`BoundaryCell` 只有 `Known`/`Classified`；`Coverage`/`markUnknown`/`UnknownReason` 从 engine 契约移除。

### 9.1 职责矩阵（存储 ↔ core/integration ↔ seal）

| 责任 | StarMap（占用/Column/归档） | core / integration（04） | seal（03） |
|---|---|---|---|
| 分类真相 | `sealClassAt`、二值 PASSABLE 位图/摘要；`columnAt`；`nearestBarrier`/`raySegments` | 用二值全覆盖 `SealPolicy` 把 stateId→`PASSABLE` 或 `BARRIER`；决定完整基线来源/加载对账；不重算位图 | 依赖 `sealClassAt` 与 `columnAt`；不直接读位图/摘要 |
| 事件/批次 | `StarMapStore.apply` 接受已由 engine 分配的 revision 与规范化 `ChangeBatch`；worker-only | 捕获所有权威方块变更、队列、合并、fence、重试、发布 `PublishedState`、恢复 | 在 worker 上消费 old/new snapshot，更新 A/B/群/`A_set`/`A_tree`/认证（树切/B∩A 合并） |
| A/B/群/`A_set`/`A_tree` | 不维护；不持久化 A 朝向/树（群存档 A `(坐标, armDir)`+根锚由 03/04 写入/读取） | 编排（worker 串行调用、原子发布、失败回退、群存档持久化边界）；不实现群算法 | **全部**：A、B（整体集合，只由 `A_set` 推导）、群、`A_set`（集合视图）、`A_tree`（`armDir`+根锚；切枝/reroot/合并）、优先级（锚点/tie-break 启发式，非正确性）、`SEALED/OPEN`、B 的二值分类（BARRIER/PASSABLE） |
| 受影响候选 | `raySegments`（=01 §7 二值 Segment）；`nearestBarrierDistance` | 传 old/new 快照与 Cand 给 seal；不自行解释位图 | 计算 Cand、去重、仅重评 PASSABLE∩Cand；过滤/更新 |
| 边界类型 / 群存档 | `.sbm` **不存 B 类型/A/B/朝向 `armDir`/`A_set`/`A_tree`/群数据**（§6.9）；全量 state id 不存；运行期 `BlockStateView` 仅类型来源 | 维护同 revision 的运行期类型视图；**独立群存档**（A 每项 `(坐标, armDir)`、根 A/B 锚点、B 每项 `(坐标, 类型)` 必有；外置 DB/其他形式；非 sidecar）的持久化/校验/恢复（03/04、ADR-007/ADR-009）；`A_set` 位图不要求持久化 | 运行期 B 项用 `BlockStateView` 取 type；无 type → 运行期暂为 `Classified(pos, sealClass)`（不影响 verdict）；A 朝向/根锚/`A_set`/`A_tree` 由群维护层持有；持久化 B 类型与 A 朝向归群存档；缺类型=群存档不完整 |
| 快照/发布 | 构造不可变 `StarMapSnapshot`；不发布游戏状态；不自行声明 SEALED | `PublishedState`/`SealSnapshot` 单原子发布；freshness/readiness gate；`EngineStatus`；`PENDING`/`UNAVAILABLE` | 产出同 revision 的 `SealSnapshot` 内容；不发布 |
| 持久化 | **`.sbm` v2 仅 StarMap** 定义/保存/加载/校验/原子写；v1 拒绝；不含 B 类型/A 朝向/`A_tree`/群数据 | 何时保存、checkpoint/WAL、warm-load 判定、世界权威、恢复；**独立群存档**的持久化边界/绑定/一致校验 | 群存档 A `(坐标, armDir)`+根锚、B `(坐标, 类型)`、群/树持久化（03/04、ADR-007/ADR-009）；不是 `.sbm` 附件 |
| 初始/加载/卸载/策略变 | `replace` 新基线/批量二值分类更新；整页状态；摘要重建；无 UNKNOWN | 决定脏区/全量重建；策略 fingerprint；`PENDING`/`UNAVAILABLE` 呈现；完整基线 | 重建 A/B/群/`A_set`/`A_tree`/认证；加载后重算，读群存档重建/校验 `A_set`/`A_tree` |
| 主线程 | 无主线程 API；不在主线程调用 | 主线程只入队；异步 worker | 不在主线程重算 |

### 9.2 只读 API（二值迁移目标）

```java
// ===== 目标（第四轮二值）；现有 core 仍为三值 legacy，待迁移 =====

public interface ColumnOracle {
    ColumnResult columnAt(WorldPos pos);            // 六向 HIT/MISS；中心排除；p∉W 抛 IllegalArgumentException
    default ColumnResult columnAt(int x, int y, int z);
}
public record ColumnResult(ColumnMask hitMask) {    // 只有六位 hitMask；无 unknownMask
    public int hitMaskBits() { return hitMask.bits(); }
    public boolean allSixHit() { return hitMask.bits() == 0b111111; }
}
public record ColumnMask(int bits) { ... }           // 6 位；+X=bit0, -X=bit1, +Y=bit2, -Y=bit3, +Z=bit4, -Z=bit5；63=六向全 HIT

public interface StarMap extends ColumnOracle {
    Revision revision();
    SealPolicy sealPolicy();
    SealClass sealClassAt(WorldPos pos);             // PASSABLE | BARRIER；没有 UNKNOWN
}
public enum SealClass { PASSABLE, BARRIER }          // 二值；无 UNKNOWN
public enum SealState { SEALED, OPEN }               // 就绪快照群值；Pending/Unavailable（PENDING/UNAVAILABLE）是 04 的生命周期/查询结果
```

- `ColumnResult` 的字段/访问器名称（`hitMask`/`hits`）以 core 迁移冻结为准；**语义只有六位 `hitMask`**；`clearMask = 63 & ~hitMask` 只是派生，不存。`allSixHit() ⇔ hitMask == 63`。旧 `ColumnResult(hits, unknown)`、`unknownMask` 删除。
- `starClosed` 不做 API；由 seal 用 `sealClassAt(p)==PASSABLE && columnAt(p).allSixHit()`（或三轴摘要条件）判定。
- `SealPolicy` 是二值全覆盖：`classify(stateId)` 永不返回 UNKNOWN，未列 PASSABLE 即 BARRIER；或用等价的 `isPassable(stateId)`/显式 PASSABLE 列表（具体方法名以 core 迁移为准）。
- `BlockStateView`（**运行期类型视图**，不是持久化 sidecar；与 04 对齐）：**`OptionalInt blockStateAt(WorldPos)`** —— 缺条目只表示该坐标的 **state id/type 运行期不可得**（B 项运行期暂为 `Classified`），**不是格子分类未知**、不代表 UNKNOWN、不影响 SEALED/OPEN。它不提供逐格分类覆盖；分类始终由 StarMap 的二值位图给出。**持久化 B 类型由独立群存档保证（每 B 格必有；ADR-007）**；`.sbm` 不存 B 类型，也不存 A 朝向/`armDir`/根锚/`A_tree`（A 朝向/树由群维护层与群存档负责）。04 移除 engine 的 `Coverage`/`markUnknown`/`UnknownReason`；旧 `isKnown`（逐格/逐页已知性）语义退役，不作为分类/覆盖依据。

```java
public interface BlockStateView {
    OptionalInt blockStateAt(WorldPos pos);          // 仅 type/stateId；空 = type 不可得，不是分类未知
}
```

  缺失 type → 运行期 B 暂用 `BoundaryCell.Classified(pos, sealClass)`，分类仍是二值；type 缺失不改变 SEALED/OPEN。`BlockStateView` 的覆盖/就绪与 StarMap 的整域 readiness 无关（它只是运行期类型来源）；**存储不读 sidecar；`.sbm` 不存 type**。**独立群存档**缺任一 B 类型 = 不完整，需从运行期视图/世界镜像补齐后重写或重建（03/04、ADR-007）；A `(坐标, armDir)`/根锚缺失或非法 → 拒绝或重建 `A_set`/`A_tree`（无效树按当前 A/B 重建合法树），不以旧群存档报 SEALED（ADR-009）。

**快照读接口（目标；core 已存在 `StarMapSnapshot` 但 ray 语义待迁移为二值）：**

```java
public interface StarMapSnapshot extends StarMap {   // 不可变只读快照；由 store/archive 返回
    OptionalInt nearestBarrierDistance(WorldPos origin, Direction direction);
    RaySegments raySegments(WorldPos origin);         // 6 段，按 Direction.ordinal 顺序
    // 继承：columnAt, sealClassAt, revision, sealPolicy
}

public record RaySegment(Direction direction, WorldPos startInclusive,
                         int length, int rayLength, boolean endsAtBarrier) { ... }
public record RaySegments(List<RaySegment> inDirectionOrder) { ... } // size==6；forDirection(Direction)
```

- **`nearestBarrierDistance(p,d)`：** 定义与语义见 §5.5；二值下返回首个 `BARRIER` 的距离（`p+d` 为 1）；无屏障返回 `OptionalInt.empty()`。`p∉W` 抛 `IllegalArgumentException`；`p` 在边界且该方向无格 → empty。没有“跳过 UNKNOWN”。
- **`raySegments(p)`：** 返回 `Segment_s(p,d)`（01 §7 二值版），`length` 为从 `p+d` 起、到（不含）首个 BARRIER 的格数；无屏障则 `length=rayLength`；`endsAtBarrier = (length < rayLength)`；**段内全部 PASSABLE、无 BARRIER，也没有 UNKNOWN**。`startInclusive = p+d`；当 `rayLength=0`（边界）时可能越界，`length=0` 时不得枚举；调用方/实现需检查。`RaySegments` 恰 6 项、按 `Direction.ordinal` 排列，`forDirection(d)` 取对应段；`RaySegment` 构造器强制 `0≤length≤rayLength` 且 `endsAtBarrier == (length<rayLength)`。现有 core 的“UNKNOWN 不截断”测试/实现属 legacy，必须改为二值断言语义。
- **`BoundaryCell`（seal 侧类型；与 04 对齐）：** 只有 `Known(pos, stateId, sealClass)` 与 `Classified(pos, sealClass)` 两种；`sealClass ∈ {BARRIER, PASSABLE}`；`Unknown` 删除。运行期缺 type → `Classified`（临时）；有 type → `Known`；判定只看 `sealClass`。`Known` 不表示持久化已保存；群存档必须为每个 B 格保存类型。
- **读方法必须是快照实例方法：** 同一对象内的 `columnAt`、`sealClassAt`、`raySegments`、`nearestBarrierDistance` 来自同一 revision 的同一不可变状态；不允许静态全局可变表/隐式“当前快照”。这满足 seal “old 段先取、new 段后取”的版本钉住需求（03 已确认）。
- 不提供（本轮不需要）：按任意区间批量 `columnAt`、`barriersOnRay` 多屏障枚举、写方法、`blockStateAt`（在 `BlockStateView` 上）。若后续需要，保持二值语义并单独评审。
- **A 双视图/树/朝向**（`A_set`/`A_tree`/`armDir`/根锚）属于 03/04 群维护/集成内部状态，不属于 StarMap 只读 API/`SealSnapshot` 公开查询契约；持久化与恢复走独立群存档（A `(坐标, armDir)`+根锚）。`StarMap`/`Column`/判定语义不依赖树。

### 9.3 写侧与归档 API（建议，待冻结）

```java
// worker-only；每个 domain 一个，不进游戏查询 API
public interface StarMapStore extends AutoCloseable {
    StarMapSnapshot lastApplied();                  // worker/诊断；不是读者入口
    StarMapApplyResult apply(ChangeBatch batch, Revision targetRevision, SealPolicy policy);
    void replace(StarMapSnapshot replacement);      // load/rebuild/resync/policy 新基线；worker-only
    @Override void close();
}

public record StarMapApplyResult(StarMapSnapshot snapshot,
                                 boolean occupancyChanged, int changedCellCount) { ... }

// 独立归档入口（可独立于 Store；只接受不可变、完整的二值快照）
public interface StarMapArchive {
    ArchiveMetadata save(StarMapSnapshot snapshot, Path target, SaveOptions options) throws IOException;
    LoadedSector load(Path source, SealPolicy policy, PolicyFingerprint fingerprint,
                      LoadOptions options) throws IOException;
}
public record LoadedSector(StarMapSnapshot snapshot, ArchiveMetadata metadata) { ... } // 整域完整二值基线的加载产物；不含 B 类型/群数据

public record PolicyFingerprint(byte[] policyHash, byte[] blockStateMappingHash) { ... }
public record ArchiveMetadata(int formatVersion, long revision, long generation,
        int sectorX, int sectorY, int sectorZ,
        long worldOriginX, long worldOriginY, long worldOriginZ,
        byte[] worldKey, long writerSessionId, byte[] worldDurableToken,
        long worldDurableSequence, int requiredFeatures, byte[] payloadSha256) { ... }

public enum InitialState { ALL_BARRIER, ALL_PASSABLE }   // 原始初值；默认 ALL_BARRIER；无 ALL_UNKNOWN
// 初始化：例如 StarMapSnapshots.initial(policy, fingerprint, InitialState) → StarMapSnapshot（原始存储；不是可发布完整基线）
// 压缩 SPI：ServiceLoader<CompressionCodec>；id 0 RAW / 1 DEFLATE 为核心，2 ZSTD / 3 LZ4 可选
public interface CompressionCodec {
    int id();
    byte[] encode(byte[] raw, int level);
    byte[] decode(byte[] stored, int rawLength);
}
public record SaveOptions(List<Integer> codecPreference, int compressionLevel,
                          boolean fsync, int keepPreviousGenerations) { ... }
public record LoadOptions(boolean verifyFullDigest, boolean verifySummaries) { ... } // 具体字段待 05/04；`.sbm` 无 B 类型/sidecar、无 `armDir`/`A_tree`，故无 type sidecar/朝向开关
```

- `apply` 的语义/校验见 §8.3：`base` 为 store 的 lastApplied；`targetRevision` 由 engine 分配（正常为下一 revision；具体跳号/epoch 由 04）；`policy` 必须与当前快照的二值策略兼容（fingerprint 相同；否则要求 `replace` 新基线/重建）；返回的 `snapshot` 尚未发布，engine 在与 seal 结果一起满足 readiness 后发布。`add` 的 `oldClass != newClass` 只可能是 P↔B。
- `replace` 用于加载/重建/策略变化后的新基线（必须是完整二值基线）；worker-only；engine 负责让 `SealSnapshot` 同 revision 重建/发布；期间按 04 可能 `PENDING`/`UNAVAILABLE`。**`replace` 不是“把未同步/未就绪区域标成 UNKNOWN”的入口**；域内无未加载块，没有增量 unknown 更新。
- `save` 不修改快照/store；可从任意仍存活的不可变、完整快照保存；写 **v2** 原子归档（§6.5）；`load` 校验/重建/返回 metadata，不自动发布、不声明 fresh/SEALED。`PolicyFingerprint` 的 hash 由 core/集成计算（不是 lambda 的 hash）；存储只做字节比较。`formatVersion` 在 v2 恒为 2。
- `InitialState`：`ALL_BARRIER` 为原始缺省（空 PASSABLE 集合）；`ALL_PASSABLE` 仅当部署方确认整个 domain 是空气时使用。**二者都不是“已完成基线”的证明**：engine 必须依据权威世界/完整基线源与 04 的 readiness 规则才可发布；原始缺省不能被直接用来报 SEALED（S-11、§2.5）。
- `StarMapStore` 的初始构造如何携带 policy/fingerprint 与 `InitialState` 由下一轮 API 细化。
- 错误语义（建议）：非法坐标 → `IllegalArgumentException`；`apply` 的旧态/重复冲突 → `StarMapConsistencyException`；revision 回退/冲突 → `RevisionConflictException`；归档错误 → `ArchiveFormatException` / `ArchiveCorruptedException` / `PolicyMismatchException` / `UnsupportedFeatureException` / `UnsupportedFormatVersionException` / `UnsupportedCodecException`；IO → `IOException`。加载失败不得返回部分快照。

### 9.4 与 04 的 `PublishedState`/`SealSnapshot` 集成（引用 04）

- 04 的提案：**`PublishedState(EpochId epoch, PolicyVersion policyVersion, Revision revision, StarMapSnapshot starMap, SealSnapshot seal)`** 通过单一 `AtomicReference<PublishedState>` 原子发布；`EpochId(long writerSessionId)`，`PolicyVersion(String policyId, PolicyFingerprint fingerprint)`；`SealState` 只有 `SEALED/OPEN`。`PENDING`/`UNAVAILABLE`（04 查询结果名 `Pending`/`Unavailable`）不在 `SealState`/`SealGroupView.state()` 中，由 04 的 `EngineStatus`/查询结果表达：STARTING/REBUILDING/RESYNCING ⇒ `Pending`（PENDING）；FAILED/CLOSED/身份不匹配 ⇒ `Unavailable`。本文按 04 最终提案引用。
- 本文的 `.sbm` v2 头 `writerSessionId` 即 04 的 `EpochId` 来源（重启/世界重载后不得复用）；`PolicyFingerprint` = header 的 `policyHash`+`blockStateMappingHash`；`PolicyVersion.policyId` 是上层语义标识，不在 `.sbm` 中另行解释（若 04 需要写入，可用保留字段/升版）。`formatVersion=2` 是 04 的 warm-load 门控条件之一；v1 文件直接不支持/需从权威世界重建。
- 查询/Column 只从同一 `PublishedState`/`SealSnapshot` 取 starMap 与 seal；禁止 `StarMapStore.lastApplied()` 或 `StarMap(r)+Seal(r−1)` 混读。未达到 04 的 fresh/ready 条件时，`tryCurrent` 返回 `PENDING`/`UNAVAILABLE`，不得因旧快照里有 SEALED 而返回 SEALED。
- Worker 流程：取批 → 校验/分配 revision →（可选先取 old segments）→ `StarMapStore.apply` → 得 `S'` → 计算 new segments/Cand → seal 更新（`A_set`/`A_tree` 原子更新：批量树切/新树 → 整组 B → B∩A 合并/reroot → B/群/判定）→ 组装 `SealSnapshot`/`PublishedState`（同 revision/epoch/policyVersion）→ 原子发布；同批次可另触发持久化。失败/重试/resync 见 04。
- `ChangeBatch` 仍不带 revision；engine 接受时分配（含 `Accepted`/`Overloaded` fence；fence 不产生 delta、不调用 `StarMapStore.apply`；fence 后 resync barrier 期间不跳号 apply；详见 04）。存储只接受实际 apply 的 revision；`StarMapSnapshot.revision == PublishedState.revision == SealSnapshot.revision`。
- **完整基线来源：** 04 的 `WorldSnapshotSource` 向适配层/基线构建器索取一个完整 domain 的二值基线；区块/区域读取可在适配层/staging 中发生，但送入正式 `StarMap`/seal 计算的必须是完整二值基线；没有逐页 `Coverage`/`UNKNOWN`。`LoadedSector` 是这种完整基线的归档加载产物。

### 9.5 与 seal 的接口边界（总结）

seal（03）从存储只需要：

1. `sealClassAt(p)`：中心是否 PASSABLE、B 格的二值分类（BARRIER/PASSABLE）；**无 UNKNOWN**。
2. `columnAt(p)`：六位 `hitMask`；`allSixHit()` 用于 `starClosed` 与候选重评；无 `unknownMask`。二值完备世界中 `starClosed(p) ⇔ sealClassAt(p)==PASSABLE && allSixHit()`。
3. `nearestBarrierDistance(p,d)` / `raySegments(p)`：受影响候选（old/new Segment）、最近屏障/段边界；按快照版本钉住。返回 `RaySegments`（6 个 `RaySegment(direction,startInclusive,length,rayLength,endsAtBarrier)`，按 `Direction` 顺序，`forDirection` 取段）；**二值下段内仅 PASSABLE、到首个 BARRIER 前为止，无 UNKNOWN**；与 §5.5/§5.6/§9.2 一致。
4. `revision()` / `sealPolicy()`：绑定结论的 revision/策略；不用于直接判 SEALED（freshness/readiness 由 04 gate）。
5. 不可变快照 + 唯一写者 + 单原子发布保证：seal 不会读到“半更新”的摘要或新旧混合。

不归存储：A/B/群/`A_set`/`A_tree`（B 为整体集合、只由 `A_set` 推导，ADR-006 §5；树驱动/朝向/根锚以 ADR-009 为准）、优先级、认证/verdict/计数、`SEALED/OPEN` 判定、`PENDING`/`UNAVAILABLE` 的呈现、**运行期 `BlockStateView` 类型视图与独立群存档（A `(坐标, armDir)`+根锚、B `(坐标, 类型)`）的生成、持久化、刷新与校验**（seal/03/04、ADR-007/ADR-009）、批次队列/背压/fence/epoch/readiness、世界权威与 warm-load 判定。存储不自动维护任何 seal 派生结构；`apply` 后是否需要重算全局 A/B 由 03/04 决定。**群存档不归 `.sbm`/StarMapArchive 管；`A_set`/`A_tree`/`armDir` 也不在 `.sbm` 中。**

---

## 10. 验证、性能验证关注点与风险

> 本轮不运行生产 benchmark，以下数字/目标为验证计划，不是结果。测试细节、工作负载与 SLO 由 [05](05-performance-and-validation.md) 展开；这里给出**存储特有的** oracle、测试向量、RT 计划与失败模式。  
> **旧测试退役声明（ADR-006 §8）：** 旧三值/UNKNOWN 测试（`UNKNOWN` 页、unknown 位图、`unknownMask`、`barrier&unknown` 互斥、三态 B、`LEAK/UNRESOLVED`、`passableBoundaryCount>0` 不等于 OPEN、S6/T13 反例、`UNKNOWN→KNOWN` 加载增量、trit 编码、三值随机 ARC-9 等）**全部退役**，不得作为新二值实现/新文档的测试门禁。05 旧版中依赖 UNKNOWN 的用例（如旧 C-11/C-23/C-27、旧 W13 的 unknown→known、旧 G1/G9、旧 ARC-9、旧 RT-01 的 UNKNOWN 部分；C-32/W13 等已有二值重写版本，以 05 第四轮为准）须删除/替换；仍在门禁中引用旧三值断言的，视为未完成迁移。

### 10.1 正确性 oracle 与测试清单

**测试向量：01 §10 的 T1–T12（二值）保留；T13/S6 退役。**

| ID | 屏障集合 / 改动（开放边界 1024³；表外全 PASSABLE） | 01 预期（二值） | 存储/Column 侧检查 |
|---|---|---|---|
| T1 空世界 | 无屏障 | A=∅；无群；六向 MISS；无 SEALED | 全页 ALL_PASSABLE；根摘要 `EMPTY_RECORD`/`EMPTY_CHUNK`；`columnAt(p).hitMask=0`；`nearestBarrier` 为空；`raySegments` 整段到边界 |
| T2 单格密封舱 | p 六邻为 BARRIER，其余空 | A={p}；1 群；B=六 BARRIER；SEALED；Column(p)=63 | p 邻域页为 MIXED（PASSABLE 位图含 p）；六个 B 格 `sealClassAt=BARRIER`；`hitMask=63`；`raySegments(p)` 六向 `length=0, endsAtBarrier=true` |
| T3 星封但漏气（S1） | p 六轴 ±2 处各一屏障，其余空 | A={p}；B=六邻 PASSABLE；OPEN；Column=63 不能推 SEALED | `hitMask=63`；六邻 `sealClassAt=PASSABLE`；B 六项均为 PASSABLE；不应有任何 unknown 分支/状态 |
| T4 完整 5³ 房 | `[0,4]³` 外壳 BARRIER、内部空气 | A=27；1 群；SEALED | 内部/外壳页状态 MIXED/隐式；`columnAt` 对每个内部 A 格 `hitMask=63`；`raySegments` 在壳处截断 |
| T5 破洞 5³ 房 | T4 去掉 `(0,2,2)` | A=24（内部去掉同轴 3 格）；1 群；B 含 3 PASSABLE；OPEN | 3 个同轴 PASSABLE 格 `columnAt.hitMask != 63`（该方向 MISS）；B 含 3 PASSABLE；不靠 UNKNOWN |
| T6 补洞 | T5 补回 `(0,2,2)` | A=27；SEALED；候选含 3 同列格+改动点 | 候选 `Cand` 含 3 个同轴格 + 改动点；old/new `raySegments` 覆盖；新快照与全量重放一致 |
| T7 2×2×2 空腔（S4） | `[0,3]³` 全实，内部 `{1,2}³` 空 | A=8；1 群；SEALED；邻接图有环 | 8 个 A 格全 `hitMask=63`；环/邻接是 seal 侧，存储只给一致摘要 |
| T8 两个隔间 | 5³ 房中间整面实心隔墙 | 2 个 SEALED 群；隔墙格分别为两群 B；不合并 | 隔墙任意格的 `sealClassAt=BARRIER`；Column 六向一致；无 unknown 页 |
| T9 连通两房 | 两个 T4 房共用一墙、墙中央 1 格门洞 | 门洞使空气 6-连通时一个群；由 oracle 判 SEALED/OPEN；共享 B 可重叠 | 门洞 `sealClassAt=PASSABLE`；Column 与 oracle 一致；存储不判群 |
| T10 开放边界 | 只把 p 六向围到地图边缘/边界空腔 | 边界空气不星封；不产生 SEALED 外侧大群；越界方向 MISS | `columnAt` 在 `x=0/1023` 等边界的方向 MISS（`lo`/`hiGap` 严格比较）；`rayLength=0` 的段 `length=0, endsAtBarrier=false`；`p∉W` 拒绝 |
| T11 斜向连接 | 两个 1×1 密舱只棱相邻、面被隔开 | 6-邻接下两组不合并（26-邻接是另一模型） | 存储无 26-邻接影响；各格二值分类/Column 正确 |
| T12 类型变化 | T2 把一紧邻墙换成 PASSABLE 类型（按策略） | 若策略判 PASSABLE：p 失星封/B 出现漏气；类型/分类二值变化按规则重评；不能只看空气↔非空气 | 策略只列 PASSABLE：若该状态在列表 → P→B 翻转生效，`columnAt(p)` 相应方向 MISS；若不在列表 → 仍 BARRIER（type 变、占用不变，`occupancyChanged=false`）；无 UNKNOWN |

> **T13/S6 退役：** 旧 T13（UNKNOWN/LEAK 三值）与 S6（PASSABLE 仅被 UNKNOWN 挡住、不能判 OPEN）只在三值模型成立；二值完备世界中 B 中任何 PASSABLE 格必为确认漏气（`passableBoundaryCount>0 ⇔ OPEN`）。按 ADR-006 §8、01 §5.7，它们**不再进入现行规格、实现、测试门禁**；保留为历史说明。`PENDING` 只来自 04 的版本/就绪层，不来自逐格未知。

**A. 位图与位序（细页级；可穷举）**

- [ ] 对页内每个格 `(x,y,z)`（4096 个）置单位：检查 `wordIndex∈[0,63]`、`bit∈[0,63]`；置 PASSABLE 位后 3 条轴的 PASSABLE 行掩码各自恰好只含对应坐标位；BARRIER 行掩码是其补集；整页逐格 `getPassable` 与 `long[]` 位运算一致。
- [ ] 随机页（屏障密度 0/1%/50%/99%/全满）+ 三轴 × 256 行：brick 行掩码（PASSABLE 与 BARRIER 两种视图）与逐格暴力构造一致（验证 §4.3 的 3 个公式、`above/below`、`tzcnt/msb`）；对 16-bit `m` 的所有 `t∈[-1,15]`（及负向 `[0,16]`）验证 `above/below` 边界：`t=-1` 全行、`t=15` 正向空、`t=0` 负向空、`t=16` 全行；`numberOfTrailingZeros/LeadingZeros` 不越界。
- [ ] `ALL_BARRIER`/`ALL_PASSABLE`/`MIXED` 三态的行掩码常量：ALL_BARRIER 的 PASSABLE=0x0000、BARRIER=0xFFFF；ALL_PASSABLE 的 PASSABLE=0xFFFF、BARRIER=0x0000；MIXED 由位图提取并取反。**不再有 UNKNOWN 页/unknown 位图/`barrier&unknown` 检查。** MIXED 的 `passableCount ∈ [1,4095]`（canonical）；全 0/全 1 位图不是合法 MIXED。
- [ ] 位序落盘/读回：64-bit little-endian word round-trip；与内存布局一致；非 2 的幂/边界坐标正确；`x,y,z` 顺序与 `WorldPos.packed`/`Geometry.finePageIndex` 一致；**全 0 目录项解码为 ALL_BARRIER**；`ALL_PASSABLE` 页状态往返。
- [ ] 极性专项：单 PASSABLE 格例子 `(5,2,7)` 的三轴 PASSABLE/BARRIER 掩码（`0x0020/0xFFDF`、`0x0004/0xFFFB`、`0x0080/0xFF7F`）；全 0 页（ALL_BARRIER）与全 1 页（ALL_PASSABLE）不是 MIXED。

**B. 根线极值与 `columnAt`（独立 oracle）**

- [ ] 1D 穷举/随机二值线（全空/全屏障/单屏障/首尾屏障/50% 随机/多段），编码 `lo/hiGap`；对随机/全部 `p` 比较 `columnAt` 六向与直接逐格扫描的二值语义（存在屏障=HIT；中心排除；边界 MISS）；至少包含 §5.2 所有例子与 §3.1 反例。
- [ ] 记录编码：`FULL_RECORD=0`（极值 `min=0,max=1023`；`lo=0, hiGap=0`；全屏障线及仅两端有屏障的线均为该记录，不能反推全屏障）；`EMPTY_RECORD=0x0020_0400`（`lo=1024, hiGap=1024`）；`lo=minBarrier`/`hiGap=1023−maxBarrier`；保留位 22..31 为 0；`p_a=0/1023` 不产生误判；未分配/全 0 chunk 按缺省全屏障线读作 `FULL_RECORD`，`EMPTY_CHUNK` 读作全空线。
- [ ] 3D 随机稀疏：在 `1024³` 放随机稀疏屏障（例如 10^3–10^5 格；其余 PASSABLE），抽样/全查询点与独立暴力扫描的 `ColumnResult`（仅六位 `hitMask`）比较；重点：中心是屏障/可通行、边界点、全空/全满方向、只有一侧有屏障、相邻屏障；**没有 unknown 用例**。
- [ ] `starClosed` 的两种等价判据（`allSixHit ⇔ hitMask==63` 与三轴 `lo < p_a ∧ hiGap < 1023−p_a`）一致性；中心为 BARRIER 时不星封；`!allSixHit` 时至少一个方向 MISS。
- [ ] 返回值只有六位 `hitMask`（`0..63`）；`allSixHit`；`clearMask` 为派生；不存在 `unknownMask`/第三态位；越界 `p` 拒绝。

**C. 摘要不变量与更新**

- [ ] 每次 `apply` 后（单格/批量/随机序列）：由页全量重建 `coarseBarrier` 与根记录 `lo/hiGap`，与增量结果**逐位/逐条**相等（至少校验脏线全量 + 随机抽样）；不变量见附录 A。
- [ ] 页计数/状态：`passableCount=popcount(passable)`；`barrierCount=4096−passableCount`；canonical 折叠：`passableCount=0 → ALL_BARRIER`、`4096 → ALL_PASSABLE`；**无 unknown 计数/状态**。状态转换：ALL_PASSABLE 遇首个 BARRIER → MIXED（物化全 1 PASSABLE 位图再清位）；MIXED 去掉最后一个 BARRIER → ALL_PASSABLE；ALL_BARRIER 遇首个 PASSABLE → MIXED（物化全 0 位图再置位）；MIXED 去掉最后一个 PASSABLE → ALL_BARRIER。
- [ ] `apply` 前后旧快照的 `columnAt`/`raySegments`/摘要哈希不变（COW 隔离）；新快照与“从旧快照+批重放后的全量重建”一致；共享 `ALL_PASSABLE` 单例/`EMPTY_CHUNK` 哨兵未被改写。
- [ ] `apply` 的边界用例：同坐标多次变化合并、no-op、仅类型变（occupancyChanged=false，revision 推进）、旧态与快照不一致 → 异常且旧状态不变、空批、越界、**策略未列状态 → BARRIER**、`SealPolicy` 永不返回 UNKNOWN、无 `UNKNOWN` 分类输入。加载/卸载/策略变化走 `replace`/重建（不在此普通 apply 用例中）。
- [ ] 批次顺序：单格逐次 vs 同批合并结果一致；跨粗格/跨根线；同一根线多改（覆盖极值重建的批量正确性，尤其“删除多个极值/同时新增”序列，与全量重建对比）；同页多改；根 chunk 哨兵转换：`null → allocated → null`、`EMPTY_CHUNK → allocated → EMPTY_CHUNK`（若实现折叠）；粗格 `null`/单例 → 分配 bucket → 折叠。
- [ ] 大 batch/触发阈值路径：整粗格重建、整轴/全量重建，与逐格增量/全量参考一致。
- [ ] 原始初值：`ALL_BARRIER` 全 0/缺省页全 BARRIER；`ALL_PASSABLE` 全 1；二者都不能单独作为“完整基线已就绪”的证明（readiness 由 04 测）。

**D. `nearestBarrier`、`raySegments` 与 Cand**

- [ ] 每方向：无屏障（含边界/空线）；相邻屏障（`k=1`，空段、`endsAtBarrier=true`）；中间屏障；屏障在最后格；目标粗格为 `null`（ALL_BARRIER）/ALL_PASSABLE 单例/MIXED；起始粗格/页边界；`p` 在粗格最后格、页最后格；返回距离与暴力一致。**没有 UNKNOWN 目标态**。
- [ ] `raySegments` 不变量：6 项按 ordinal；`0≤length≤rayLength≤1023`；`length==rayLength ⇔ !endsAtBarrier`；**段内无 BARRIER（二值下即全 PASSABLE）**；若 `length<rayLength`，下一格是首个 BARRIER；与 01 §7 二值 `Segment` 对 old/new 快照一致。
- [ ] Cand 覆盖：随机世界 + 随机改变（仅 PASSABLE↔BARRIER），对改变线附近/全部 PASSABLE 格做旧/新 `starClosed` 差分，验证任何变化格都在 `Cand` 中；`Cand` 中未变化的格允许；单点上界 ≤3070；二值例子：X 线屏障 x=9 被删，q=1..8 的 +X 由 HIT 变 MISS，`Segment_old(9,−X)={8..0}` 覆盖它们；S1/S2/S5 等（与 01/03 共享向量）。
- [ ] 一致性：某方向 `columnAt` 为 HIT ⇔ `nearestBarrierDistance` 存在；`raySegments` 段长与 `nearestBarrierDistance` 对应；`allSixHit` 与六向 `nearestBarrier` 全存在一致。**不再测“UNKNOWN 不截断”“HIT 优先于 UNKNOWN”。**
- [ ] 边界：`p` 在边界 `rayLength=0` 时 `length=0, endsAtBarrier=false`；`startInclusive` 可能越界但 `length=0` 不枚举；旧/新快照并集与全量 oracle 一致。

**E. 快照/并发/恢复**

- [ ] 旧快照被读者循环读取的同时 writer 发布多个新快照：每次查询结果只对应其快照的 revision；无 torn read/`ConcurrentModificationException`；新快照不与旧对象共享可变数组写。
- [ ] `PublishedState` 内 `starMap.revision == seal.revision`；无 `StarMap(r)+Seal(r−1)` 组合可被读者取得（结构上测试/审查）；`PENDING`/`UNAVAILABLE` 由 04 的 `EngineStatus`/freshness gate 给出，不是 `SealState`。
- [ ] COW 分配：单格 apply 复制的页/bucket/chunk 数量符合设计（≤3 root chunks×4 KiB 等）；未脏对象引用复用（identity 检查）；哨兵物化不污染旧快照；批处理后旧快照完整。
- [ ] 失败注入：校验异常、OOM 模拟、seal 失败、发布前崩溃 → 旧快照/旧发布不被污染；存储不自行发布。
- [ ] 加载/卸载/策略变化走 `replace`/重建路径：旧发布不冒充 current；查询 readiness/freshness 按 04（集成测试）；**未完成完整基线时不得发布 SEALED（PENDING/不可用）**；不再有“UNKNOWN 页卸载/加载”的逐格用例。

**F. 归档格式 v2**

- [ ] Round-trip：全 ALL_BARRIER、全 ALL_PASSABLE、单格、200 跨度壳、200³ 随机、稀疏/全 MIXED 随机 50%；原始内存快照 vs 重载快照：`columnAt` 全量/抽样穷举、摘要重建后一致；`revision`/meta 一致；`mixedPageCount`、`passableCount` 等校验；**无 UNKNOWN/unknown 位图/flags**。
- [ ] 页状态/canonical：全 0 目录=全 BARRIER；ALL_PASSABLE 页无帧；MIXED 512 B；非 canonical MIXED（popcount 0/4096）拒绝或规范折叠；非 MIXED 带帧/偏移拒绝；`state=3` 拒绝。
- [ ] Codec：RAW、DEFLATE 必测；可选 ZSTD/LZ4 在存在实现时测；未注册时读到对应 codec → 明确异常；压缩后不小于原始时回退 RAW（writer 策略）；`rawLen` 页=512、目录=1,048,576。
- [ ] 损坏检测：header 每个字段位翻转（CRC）；目录帧/页帧 raw 位翻转、stored 位翻转（CRC/解压失败）；截断在不同偏移（小归档**每个字节长度**）；尾部追加；footer 破坏；错误偏移/重叠/指向头部；非法 state（3）/flags/长度；非 canonical MIXED；保留位；`requiredFeatures` 未知位；`formatVersion` 1/3；`policyHash`/`mappingHash` 不匹配；payload digest 不匹配。**核心断言：损坏的目录/页永远不能被当作全 0/全 BARRIER 默认；拒绝且不返回部分快照；不产生 SEALED。**
- [ ] 原子写：在写 temp 中/rename 前/后 kill；留下 `.tmp`；旧代保留；用 generation/manifest 选最新有效；rename 失败回退；重复保存同 revision 不同 generation；读取 `.prev`。在 Windows/NTFS 与目标 FS 上各测（04/05 环境）。
- [ ] 迁移/兼容：**v1 三值归档 → 明确拒绝/仅从权威世界重建，不自动映射 UNKNOWN**；v2 保留位写 0、读忽略；`requiredFeatures` 严格；`worldOrigin`/`worldKey`/`sector` 往返；`worldDurableToken`/`writerSessionId` 往返；未来 v3 的迁移模式预留。
- [ ] **`.sbm` v2 独立于 B 类型/群数据/A 朝向**：归档中没有任何 B 类型/A/B/朝向 `armDir`/`A_set`/`A_tree`/根锚/群树/锚点字段或类型调色板；无 `.sbt`/sidecar。仅加载 `.sbm` → 重算 A/B/几何/判定（`A_set` 由 A 成员重建；`A_tree` 以当前 A/B 生成合法树）；运行期 B 可暂为 `Classified`（二值分类已知）；**持久化 A `(坐标, armDir)`+根锚与 B 类型由独立群存档验证（A `(坐标, armDir)`+根锚、B `(坐标, 类型)` 往返、缺类型/错 `armDir`/非法根锚=不完整或重建、绑定/不一致→不以旧群存档报 SEALED、加载重建 `A_set`/`A_tree` 校验）；该测试在 03/04/05 的群存档 RT 中，不混入 `.sbm` RT**；无 `Unknown` B、无 UNKNOWN 分类。

**G. 与参考 oracle / seal / 04 的集成**

- [ ] `starbeam-reference` 的 `ReferenceWorld` 目前是 v0.1 三值 legacy，**必须先迁移为二值 oracle**（六位 `hitMask`、二值 `SealClass`、二值 `raySegments`、`BoundaryCell` 去 Unknown），才能做差分；旧三值测试不得作为新门禁。迁移后：01 的 T1–T12、S1–S5（二值）与 03 的受影响集合测试做存储+seal 集成；断言“Column 与 A/B 定义一致”“Cand 覆盖”“`allSixHit` 与二值 `starClosed` 一致”“B 中 PASSABLE ⇒ OPEN”“`passableBoundaryCount>0 ⇔ OPEN`”。**S6/T13 不再出现。**
- [ ] 参考 oracle 只用于小图/抽样差分；不要把 reference 的全扫描带入生产路径；若存储参数化尺寸，可用 16³/64³ 小尺度测试，或在 1024³ 上抽样与暴力线扫比较。
- [ ] 04 集成：完整基线/readiness/`PENDING`/`UNAVAILABLE`、`EngineStatus`、fence→PENDING、warm-load 绑定、v1 拒绝/重建；存储快照不能自发布/自报 SEALED；旧快照不冒充 current。旧版的三值 W13/C-11 等被“完整基线替换 + PENDING”测试替代。

**RT 计划（与 05 §4.7 对齐；RT-01…RT-13 标签保留，全部改为二值 v2 语义）：**

| ID | 测试 | 断言（必须自动断言，不靠人工看） |
|---|---|---|
| RT-01 | 页状态 round-trip：`ALL_BARRIER` / `ALL_PASSABLE` / `MIXED`（边界位图：单个 1、单个 0、棋盘、随机）；全 BARRIER/全 PASSABLE 隐式 | encode→decode→语义摘要（Column 抽样、A/B/群、SEALED/OPEN、计数、revision、policyHash）与编码前一致；状态/位图/计数 canonical；**无 UNKNOWN/unknown 位图**；**`.sbm` 不含 B 类型/A/B/朝向 `armDir`/`A_set`/`A_tree`/根锚/群数据（无 sidecar；B 类型/A 朝向不在本 RT 断言中）**；重算后 B 二值分类/几何/判定一致；运行期视图缺失只使 B 暂为 `Classified` |
| RT-02 | **StarMap 归档独立性 + 独立群存档拆分**：仅 `.sbm`（无 B 类型/无 `.sbt`/无 `armDir`/无 `A_tree`）vs `.sbm` + 独立群存档（A `(坐标, armDir)`+根锚、B `(坐标, 类型)`）；群存档缺项/部分可用/不匹配 | `.sbm` 无 B 类型/群数据/A 朝向/树，可单独加载/重算判定（`A_set` 由 A 成员重建、`A_tree` 以当前 A/B 生成合法树）；群存档按群 A `(坐标, armDir)`+根锚、B `(坐标, 类型)` round-trip，每 B 格类型必有，缺 type=群存档不完整（不得声称完成）；加载重建 `A_set`/`A_tree` 并校验；类型冲突不改变占用分类/verdict；群存档与 `.sbm` 不跨 revision 混用；群存档不是 `.sbm` sidecar、不参与 `.sbm` 字节布局。**具体群存档往返/缺失/绑定/`armDir` 重建用例见 03/04/05 的群存档 RT（04 CI-29）；本文只断言 `.sbm` 侧不含这些数据 + 与独立群存档的边界** |
| RT-03 | 版本/绑定拒绝：错 magic、`formatVersion=1`（旧三值）/3+、未知 `requiredFeatures`、错 sector/worldOrigin、错 policyHash、错 mappingHash、writerSessionId/durable token/sequence 不匹配 | 返回明确 typed error；不加载为 current；不沿用旧分类；**v1 不自动映射 UNKNOWN**，只从权威世界重建；`policyHash` 变化走重建；warm-load 不匹配 → PENDING/rebuild，不是 SEALED |
| RT-04 | 截断/追加/翻转：小归档在**每个字节长度**截断；大归档抽样截断；每个头字段翻转；抽样 payload 位翻转；追加尾随垃圾；目录偏移/长度溢出；声明页数不符；全 0 目录损坏 | CRC32C/SHA-256/长度/状态校验全部能发现；任一失败必须 **fail-closed**：不返回部分/空页，不把损坏目录当全 BARRIER 默认，不把损坏页当 ALL_BARRIER，不报 SEALED；状态 FAILED/REBUILDING → PENDING/UNAVAILABLE（04）；错误含字段/偏移 |
| RT-05 | 解压炸弹/资源攻击：声明超大解压长度、压缩比异常、未知 codec、未知标志位、循环坏流 | 有上限与超时/长度校验；拒绝而非 OOM/挂死；原始异常被包装为格式错误；失败后状态不 fresh；目录/页 `rawLen` 严格（1,048,576 / 512） |
| RT-06 | 原子写与代际：写到一半崩溃；写完临时文件未 rename；rename 后未删旧代；旧代/新代并存；并发读旧代 | 重启后仅见完整旧代或完整新代，不混页；`.tmp` 被忽略/清理；旧代保留策略符合 02；不会用半代报 fresh |
| RT-07 | 持久化/权威绑定：world 已前进但 `.sbm` 旧；worldDurableToken 不匹配；journal 缺尾/有洞；`.sbm`+journal 正常前缀 | 不匹配绝不直接 fresh；以权威 `WorldSnapshotSource` 重建/resync 为 PENDING，完成后才 fresh；正确前缀应恢复出与权威世界一致的语义摘要；v2 archive 写入来自完整基线；恢复契约见 04 |
| RT-08 | codec：RAW 与 DEFLATE 默认离线可用；可选 ZSTD/LZ4（若引入）存在时；可选缺失时回退/拒绝 | 相同语义；压缩/解压后 CRC 校验；坏流拒绝；解压输出有上限；记录各 codec 的字节数与耗时（不比较未经同条件测量的速度）；**无 trit/unknown 编码** |
| RT-09 | 往返后继续编辑：随机操作序列 → 检查点 encode/decode（或 save/load）→ 继续随机操作；与不中断的 oracle 比较 | 语义摘要、A/B/群、verdict、Column 抽样一致；revision 正确延续；无“解码后 A 变小/变大/变空”的伪影；哨兵/默认 BARRIER 行为一致 |
| RT-10 | 确定性与规范性：同状态重复 encode；同输入同 codec 再 encode；页顺序/目录顺序 | 若 02 规定 canonical，则字节相同（writer 全 0 目录项、MIXED 规范、页顺序按 pageId、帧顺序/偏移可复现）；否则至少页面集合/语义一致、无重复/遗漏帧；排序/哈希不依赖 `HashMap` 迭代序 |
| RT-11 | 黄金夹具：v2 每页状态/每种 codec 的小归档 + 期望摘要（十六进制）；v1 三值夹具只作“必须拒绝”负例 | 随格式版本冻结；升级需评审；夹具损坏应被检测（回归 CRC/SHA）；**v1 黄金夹具不再作为 round-trip 正例** |
| RT-12 | 体积统计准确：头、目录、帧、压缩分开计数（**仅 StarMap `.sbm`，不含独立群存档**）；空/全 PASSABLE/全 BARRIER/薄壳/200³ 随机/全图 50% 随机 | 与 05 ARC-* 对比（**体积后置：Q-12/Q-13，仅设计信息/非当前验收门槛**）；报告“仅 `.sbm`，不含群存档”；不得把原始位图 128 MiB 与冷存档混为一谈；不得再报 260/261 MiB 三值最坏；设计估算与实测分开 |
| RT-13 | 内存上限：加载声明尺寸/页目录/解压缓冲；全 MIXED 热账本与 COW 峰值 | 不超过配置上限；异常输入被拒；OOM/拒绝都不得留下 fresh 的半加载状态；报告逻辑账本 vs heap/RSS；哨兵/惰性分配效果（**性能/内存后置，仅设计信息/后续测量**） |
| RT-14 | **独立群存档（ADR-007/ADR-009；由 03/04/05 的群存档测试承接，此处列边界断言）**：按群 A 每项 `(坐标, armDir)`、根 A 与 B 锚点、B 每项 `(坐标, 类型)`、绑定/校验；缺类型/错 `armDir`/非法根锚/错绑定/A-B 与 StarMap 不一致 | 群存档独立存储/读取（外置 DB/其他数据形式；非 `.sbm`、非 sidecar）；每 B 格类型必有；缺任一类型 = 不完整 → 补齐/重建；加载由 A 坐标重建 `A_set`、由 `armDir`+根锚重建 `A_tree` 并校验（keys==bits、唯一根/锚、无环）；缺/错 `armDir`、根锚、多根/环或与 StarMap 重算不一致 → 不以旧群存档报 SEALED、拒绝或重建/补齐（无效树按当前 A/B 重建合法树）；`A_set` 位图不要求持久化；StarMap 加载不依赖群存档；群存档不进入 `.sbm` 字节/体积/加载账本 |

### 10.2 性能验证关注点（由 05 主导；此处列存储变量；**Q-07/Q-12/Q-13：性能/体积后置，以下为后续计划，不是当前功能验收门槛**）

- **不要用算法上界冒充时延：** 本文的 3 条根记录/≤8 页/≤48 页/≤15 粗格位是**探查数上界**；实际 ns 取决于 cache miss、JIT、GC、页/bucket 布局、并发。05 需分别报告全空/全 PASSABLE/全 BARRIER/稀疏/混合/全 MIXED 随机的 p50/p90/p99/p99.9，热缓存与冷缓存（先用随机访问冲刷 cache 再测），并把 200 跨度/1000 跨度/全图作为工作负载。**不再有三值/UNKNOWN 工作负载。**
- **必测的存储变量：**
  1. `columnAt` 单次成本（根极值路径）vs 层次-only 备选；根表 12 MiB 随机访问的 cache miss 影响；`ColumnResult` 分配/逃逸分析（六位 only）。
  2. `nearestBarrier` 的成本随距离/目标粗格/页状态/哨兵变化；`raySegments` 批量；Cand 枚举/`starClosed` 的单点总成本（与 seal 的 3069 候选量、03 的重建成本一起看）。
  3. 单格 `apply`（含摘要重建）与批量 `apply`（1/16/256/4096/16000 格，连续 vs 分散）；脏线/脏粗格数量、阈值触发、哨兵物化/折叠、重建摘要的成本；200 跨度建筑单次变更是否满足 20 ms 后台目标（整体，不是存储单独）。
  4. 内存：逻辑账本 vs 实测 heap/RSS；bucket/页/根 chunk 惰性分配与哨兵/单例效果；全 MIXED 最坏、全 PASSABLE/全 BARRIER 均匀域、典型壳；旧快照+COW 峰值；GC 次数/停顿/分配速率；`root` 12 MiB 是否值得；22-bit 打包/1 KiB chunk 的取舍。 
  5. 归档：空/全 PASSABLE/全 BARRIER/壳/200³ 随机/全图 50% 随机/全图 MIXED 可压 的 `.sbm` 字节数（vs 原始 128 MiB 与信息论下界）；zstd/deflate/RAW 的存储比与加载时间；逐页帧开销；目录压缩；分组帧/root cache 的收益（若尝试）。**无 trit/unknown 语料。**
  6. 载入/重建：从 `.sbm` v2 载入 + 摘要重建时间；全量重建（从权威世界分类）时间；与 04 的启动/warm-load/readiness 门控配合；v1 拒绝/重建路径。
  7. 并发：多读者吞吐；发布延迟；旧快照保持的内存；保存线程与 apply 并发的影响。
- **方法要求（05，后续阶段）：** 预热、计量分位而非单次纳秒、避免死代码消除、独立 oracle 校验结果、固定 JVM/硬件/堆配置、记录 GC/内存；不得把“主线程入队 0.1 ms”写成“算法 20 ms 完成”。可用 JMH（若环境可获取）或等价 harness；本轮不编造数字。**用户已明确先功能、性能后看；当前不阻塞于这些测量/门槛。**
- **存储侧可能优化（仅在 profile 证明后）：** flat 数组/arena 减少对象头与指针追逐；页位图连续池；根极值 chunk 变小（4 KiB → 1 KiB 或 22-bit 打包）；可选根 presence mask（6 MiB）加速下钻；增量极值维护替代整线重建；分组页帧减少帧开销/提升压缩；原生/向量化（06）；哨兵/单例物化路径的快速处理。**不要**在正确性/不变量未稳定前先上这些。

### 10.3 风险与缓解

| ID | 风险 | 影响 | 缓解 |
|---|---|---|---|
| R1 | 根极值/粗摘要与页不一致（更新/加载/哨兵物化 bug）→ Column 错答 | 正确性（最严重） | 脏线整线重建（MVP）；页→粗→根顺序；不变量测试/全量重建对比；`verifySummaries`；摘要异常 fail-fast；禁止静默忽略找不到的屏障；哨兵物化专项测试 |
| R2 | 读/写共享对象或哨兵/单例被就地修改 → 旧快照/并发读污染 | 正确性/并发 | 不可变快照；COW 先克隆/物化；旧对象与共享单例/哨兵不写；并发压力测试；final 发布；无读路径惰性初始化 |
| R3 | 冷存档 50% 随机二值约 133–137 MiB，非“远低”；实际数据不可压 | 承诺/体积 | 如实账本；128 MiB 下界；05 用真实语料+随机最坏测；不虚称压缩；不再引用 260 MiB 三值最坏；典型 vs 最坏分档披露 |
| R4 | 热快照最坏 ~156–157 MiB + 旧快照瞬态，超过部署内存 | OOM/GC | 惰性摘要与哨兵；flat/arena；可选关闭根极值退回层次-only（少 6 MiB）；22-bit 根打包；调堆/off-heap/分片；确认预算；实测 RSS/GC |
| R5 | 单点更新重建摘要/COW 的常数比预期大，后续性能目标未达（Q-07/Q-13 后置） | 性能（后续） | 后续基准定位；脏集合去重；批量阈值/整粗格重建；增量极值/小 chunk；seal 侧优化；SLO 由 05 后续定义；不牺牲正确性；当前不报未测时间；不阻塞功能 |
| R6 | 策略/映射变化或旧 `.sbm` 被错误复用；默认 BARRIER 把未知模组空气当墙；误把水/岩浆/玻璃/门当 PASSABLE | 错误分类/SEALED/产品语义 | **Q-04 已确认默认 air-only PASSABLE；水/岩浆/玻璃/门/植物/火把等全部 BARRIER；未列出/未映射默认 BARRIER**；策略可整体替换但 policyHash/mappingHash 强制匹配、变化即整域重建；v1 拒绝且不猜 UNKNOWN；测试；04 warm-load 门控 |
| R7 | **就绪/生命周期混淆**：把缺省 ALL_BARRIER 当“已确认完整基线”，把未同步/旧快照当 current 发布 SEALED；把游戏 chunk 加载/卸载当 StarMap 就绪/覆盖/基线切换 | 误报 SEALED（E0）/语义错误 | **领域常驻（ADR-008）**：整域完整二值基线；04 的整域 readiness/EngineStatus/freshness gate（STARTING/REBUILDING/RESYNCING ⇒ PENDING；FAILED/CLOSED ⇒ UNAVAILABLE）；存储不自行发布；整域加载/恢复走 replace/重建；**chunk 加载/卸载不改变 StarMap、不触发 PENDING/基线切换**；删除 Coverage/UNKNOWN；PENDING 优先测试 |
| R8 | 层级 A1 误读 / Y 窗口/多 domain 错 | 尺寸/账本/跨边界错误 | **Q-01 已确认 A（64³ 方块粗格）**；`worldOrigin` 字段；逻辑 domain；Q-05 单 domain；04 对齐；测试 Y=-64/跨 y=0 |
| R9 | Anvil/坐标对齐或适配器 state id 误用 | 数据不合/体积爆炸 | 独立格式；`.sbm` 不存全量 state/B 类型；运行期 `BlockStateView` 仅类型来源；独立群存档保存 B 类型；16³ 对齐；`blockStateMappingHash`/mapping 版本；明确测试 |
| R10 | 逐页帧/压缩 overhead 对稀疏小图不划算；zstd 依赖/许可/安全 | 体积/部署 | RAW/DEFLATE 核心；可选 SPI；05 对比分组帧；06 调研许可证/离线/安全；未注册 codec 明确拒绝；无 trit |
| R11 | Windows 原子 rename/fsync 行为、被杀/断电导致半文件 | 恢复 | temp+fsync+原子 rename；generation/manifest 回退；`.prev`；启动校验；在目标 FS 上测；04 WAL/checkpoint 策略 |
| R12 | 大 batch/整域重建在后台超出后续性能目标或阻塞 | 后续 SLO/体验 | 04 的 PENDING/背压/resync；**性能后置（Q-07/Q-13）**；后续最坏负载基准；存储批处理阈值/并行重建（后续）；当前不承诺 20 ms |
| R13 | 旧 `BlockView`/`StarMap`/三值 API 混淆；legacy 代码/测试被当作新基线 | 接口/验收 | 文首实现状态；核心迁移清单（二值 `ColumnResult`、`SealClass`、`raySegments`、`BoundaryCell`、`BlockStateView`）；旧测试退役；T1–T12 二值向量；文档/评审 |
| R14 | `.sbm` 被当作权威直接报 SEALED（世界回滚/不一致） | 错误气密 | `.sbm` 派生加速；v2 只能从完整基线写；token/sequence/epoch/format v2 门控（04）；不确定 → 重建/PENDING/UNAVAILABLE；不直接从 `.sbm` 报 SEALED |
| R15 | 校验和不是认证；恶意文件/解压炸弹；损坏目录被当全 0/全 BARRIER 默认 | 安全/正确性 | 输入大小/长度上限；解压前检查；**先校验目录帧与条目再解释缺省**；fail-closed；沙箱/只读/签名由 06/部署；不信任运行期视图/群存档的 stateId（需 mapping/绑定校验）；`.sbm` 本身无 stateId |
| R16 | 文档与实现漂移（格式字段/位序/极性/语义/旧数字） | 兼容性 | 格式版本 2；v2 黄金向量；旧三值/旧数字显式退役清单；研究笔记标注历史；附录 B 速查；测试双向断言；跨文档评审（05/03/04/07 同步）；旧测试不入门禁 |
| R17 | **默认 BARRIER 极性使典型“大片空气/全 PASSABLE”世界物化摘要**（若哨兵/单例未实现或失效）→ 热内存 +12/18 MiB、加载变慢 | 典型场景体验/内存 | 必须实现 `EMPTY_CHUNK`/`null`/共享 `ALL_PASSABLE` 单例（S-13）；05 测典型全 PASSABLE/200 跨度场景的冷加载与热内存；若仍显著变差，按 ADR-006 复审条件比较替代隐式表示（语义不变） |

### 10.4 建议实现顺序（下一轮；每步有可验证出口）

1. **核心契约二值迁移（先于存储实现）：** 把 `SealClass`（两值）、`ColumnResult`（仅六位 `hitMask`）、`SealPolicy`（二值全覆盖）、`BoundaryCell`（Known/Classified）、`raySegments`/`nearestBarrier`（二值段）迁为第四轮语义；`BlockStateView` 目标为 `OptionalInt blockStateAt(WorldPos)`（缺条目=type 不可得，非分类未知；旧 `isKnown` 覆盖语义退役）；删除 `UNKNOWN`/`unknownMask`/`Unknown`；**重写现有 21 个 legacy 测试**，以 T1–T12 二值向量、Column 六向、Cand、`allSixHit` 为出口。旧测试通过不再作为门禁。
2. **细页状态 + PASSABLE brick 位图 + 行掩码/取反/区间测试：** 无摘要；单元/穷举测试通过（A、B 部分）。
3. **粗格柱体位 + 根线双极值 + 哨兵/单例 + 全量重建 + `columnAt`/`nearestBarrier`/`raySegments`：** 静态查询/暴力差分通过（B、D 静态部分）；全 0=缺省极值记录 `(0,1023)`、`EMPTY_RECORD`/`EMPTY_CHUNK` 语义校验。
4. **更新路径（脏线重建）+ COW 快照：** 不变量/旧快照隔离/哨兵物化/随机差分通过（C、E）。
5. **归档 v2 RAW + 原子写 + 加载校验：** round-trip/损坏/崩溃测试（F、RT）；再加 DEFLATE；可选 codec 插件延后；**v1 只作拒绝/重建负例**。
6. **与 seal/04 集成：** old/new segments、Cand 覆盖、二值 A/B、`passableBoundaryCount>0 ⇔ OPEN`；整域完整基线/readiness/PENDING/UNAVAILABLE；运行期类型视图仅类型；**独立群存档按群持久化 A `(坐标, armDir)`+根锚、B `(坐标, 类型)`（ADR-007/ADR-009）**；`A_set`/`A_tree` 由群维护层重建/校验（不来自 `.sbm`）；删除旧 Coverage/unknown/sidecar 路径。
7. **基准与优化决策（后续；Q-07/Q-12/Q-13 后置）：** 根极值 vs 层次-only、chunk 大小（4 KiB/1 KiB）、22-bit 打包、增量极值、root presence 6 MiB、分组帧、flat/arena/原生（05/06）；哨兵/单例典型的冷加载；**先功能、先证明再优化**。
8. **多 domain/群存档/恢复：** 多 domain 按 04/用户后续确认推进；不在首版承诺跨 domain 群；**独立群存档按 ADR-007/ADR-009 由 03/04 落地（具体 DB/schema 后续）**；不恢复 v1 三值。

---

## 11. 待确认项、推断与给 lead 的汇总

### 11.1 存储相关项（用户答复对齐；与 07/04/05 对齐）

| ID | 问题 | 当前默认/结论（本文） | 影响/请谁确认 |
|---|---|---|---|
| U-01 | 逐格 UNKNOWN 是否随冷存档持久化？ | **已关闭/废止（ADR-006）**：无 UNKNOWN 存储、无 unknown 位图/页/计数/极值；冷存档只存二值占用 PASSABLE 集合（其余默认 BARRIER）。未加载/未同步是 04 的 readiness/PENDING，不是格子状态。 | 旧问题归档；不再需要未知持久化策略 |
| U-02 | 是否要求“任意三元随机最坏”<256 MiB？ | **已关闭**：三值/UNKNOWN 删除，无三元最坏；二值最坏（50% 随机）冷约 133–137 MiB（133–140 量级）；128 MiB 仍是信息论下界。 | 对外承诺按二值最坏披露；不引用 260/202.9 |
| U-03 | **热内存预算**（JVM 堆/常驻）多少？ | **Q-12/Q-13 后置：先功能、不设当前硬预算/验收门槛。** 设计信息：满配全 MIXED 约 **156–157 MiB** 逻辑（JVM 实际更高），典型 200 跨度约 1–2 MiB，均匀域顶层 <0.1 MiB（哨兵/单例）；整域 StarMap 全量常驻（ADR-008）意味着这份内存是运行期成本；后续实测后再定部署预算/优化（层次-only、22-bit 根、分片、off-heap 等）。 | 后续实现/基准/部署复盘；当前不阻塞功能 |
| U-04 | 冷存档是否附带 **B 类型 sidecar**（Q-09）？ | **已确认（ADR-007 / Q-09 / ADR-009 / Q-08）：不附 sidecar。** `.sbm` v2 只存 StarMap（二值存在性/Column/摘要/绑定），**不存 B 类型/A/B/朝向 `armDir`/`A_set`/`A_tree`/群数据**；**独立群存档**（外置 DB/其他数据形式）按群保存 **A 每项 `(坐标, armDir)`、根 A 与 B 锚点、B 每项 `(坐标, 类型)`（必有）**；`A_set` 位图不要求持久化，加载由 A 坐标重建 `A_set`、由 `armDir`+根锚重建 `A_tree` 并校验；运行期 `BlockStateView` 仅类型来源；缺 type 的运行期 `Classified` 只是临时态，不写进群存档后声称完成。**具体 DB/schema/事务/备份由后续实现（07 §2、03/04）**。 | StarMap 加载/压缩独立；B 类型/质量冗余按群持久化；A 朝向/树不入 `.sbm`；群存档实现待后续 |
| U-05 | 是否允许可选 **zstd/lz4 原生插件**？ | 核心纯 Java RAW/DEFLATE；zstd/lz4 可选 SPI；缺插件仍可读写核心归档（但读不了用了这些 codec 的归档）；`requiredFeatures` 提前报错。 | 压缩比/速度/依赖/安全/许可证；06/05 |
| U-06 | 原始初值用 `ALL_BARRIER` 还是 `ALL_PASSABLE`？ | 原始默认 `ALL_BARRIER`（空 PASSABLE 集合）；`ALL_PASSABLE` 仅在部署方确认整域可通行时显式使用；**没有 `ALL_UNKNOWN`**；二者都不是“已完成基线”，发布前必须满足 04 的完整基线/readiness（缺省 BARRIER 不得被用来报 SEALED）。 | 冷启动语义、与 04 `EngineStatus`/完整基线源的衔接；用户/04 |
| U-07 | 多 domain/跨 sector、跨边界建筑、Y 窗口原点配置；Q-05。 | **Q-05 已确认：单个 1024³ 探测窗口、开放边界、默认单 domain**；`worldOrigin` 可配（overworld 推荐 `(0,-64,0)`）；多 domain = 独立 engine（后续可选）；跨 domain 不合并群；首版不支持跨域建筑；邻 domain 未整域就绪 = 未就绪/PENDING（04），不是 UNKNOWN 格，也不是 chunk 未加载。 | 架构/文件命名/恢复；多 domain 后续可选 |
| U-08 | A1：粗格是 64³ 方块还是 64³ 个细页？ | **Q-01 已确认 A（64³ 方块 = 4³ 细页）**；根极值覆盖 B 的 1024³ 摘要；本文全部数字按 A。 | 层级/账本/API；已确认 |
| U-09 | 首版是否只按页粒度 known / 是否需要逐页/逐 chunk 覆盖？ | **已关闭/退役（ADR-008 / Q-06）**：没有逐格、逐页或逐 chunk KNOWN/UNKNOWN 覆盖；**领域 StarMap 全量常驻，域内无未加载块**；正式计算只接受整域完整二值基线；游戏 chunk 加载/卸载不改变 StarMap 就绪/基线；整域读取/加载仅属适配层/staging/整域 Builder（04 移除 Coverage）；策略是二值全覆盖。 | 不再需要；Q-06 已答；chunk 生命周期退役 |
| U-10 | 逐页帧 vs 分组帧；根层 presence 6 MiB；增量极值 vs 整线重建；22-bit 根/1 KiB chunk；是否还做 trit？ | v2 逐页帧；无根 presence（benchmark 可加 6 MiB）；MVP 整线重建；32-bit 根/4 KiB chunk 默认；**trit 不再考虑**；均由 05/06 benchmark 决定。 | 体积/速度/复杂度；05/06 |
| U-11 | 二值 API 冻结/迁移：`ColumnResult`/`SealClass`/`SealPolicy`/`BoundaryCell`/`BlockStateView`/`StarMapSnapshot` 的成员名；`SealSnapshot` 可选字段；群存档端口 | 语义已定（六位 hitMask、二值 SealClass、Known/Classified、无 UNKNOWN；`BlockStateView` 运行期 only）；具体 Java 名称/访问器以 core 迁移为准；`SealState` = SEALED/OPEN；`PENDING`/`UNAVAILABLE` 由 04 的 `EngineStatus` 表达；`SealSnapshot` 可选字段由 04 定；**群存档端口/schema 由 03/04 定，不在 `.sbm`/StarMap API 中**。 | API 冻结/03/04；lead/04 |
| U-12 | 是否把粗/根摘要作为可选 cache 写入 `.sbm` 加速启动？ | 默认不存；若需要，需版本化/校验/损坏丢弃重建；v2 不包含摘要 cache。 | 启动时间/格式复杂度；05/lead |
| U-13 | 大 batch/全图重建的阈值与 SLO；`apply` 单批最大尺寸；是否需要异步分块重建 | 本文只给阈值策略，不给具体数值；由 05 实测/04 状态机定；期间 PENDING/背压（04）。 | 性能/实现；05/04 |
| U-14 | 默认 BARRIER 极性下，典型大片空气世界的表示与性能是否可接受？ | 用 `EMPTY_CHUNK`/`null`/共享 `ALL_PASSABLE` 单例保持均匀域低占用（S-13）；**性能/内存后置（Q-07/Q-12/Q-13）**，后续实测；若典型加载/热内存显著变差，按 ADR-006 复审条件比较替代隐式表示/极性编码（二值语义不变，不能把 UNKNOWN 带回）。 | 后续实测；当前不阻塞功能 |

**与 07 的对应（用户已答 Q-01…Q-13）：** Q-01 A、Q-02 长程六向、Q-03 6-邻接/B、**Q-04 air-only PASSABLE**、Q-05 单 1024³ 窗口/开放边界、**Q-06 领域 StarMap 全量常驻**、Q-07 性能后置、**Q-08 树方案已确认（ADR-009：A 双视图/`armDir`/树切+B∩A 合并/R0 BFS 兜底；A 朝向/树不入 `.sbm`）**、**Q-09 群存档独立且含 B 类型**、Q-10 只保留存储冗余不做质量指数、Q-11 默认 GroupId、Q-12 体积后置、Q-13 规模/性能后置。**当前剩余**：U-03 热预算（后置）、U-05 codec 插件、U-11 API 迁移、U-12 摘要 cache、群存档具体 DB/schema（03/04、07 §2）；**不再有 U-04 sidecar/U-08 A1 等待确认项**。`07` 的 Q-13（1000³ 巨型连通空腔 20 ms 范围）不在本文承诺内；本文的 `columnAt` 3 条记录与 200 跨度估算不构成对 1000³ 巨型 A/B/群的性能承诺（03/05 负责）。

### 11.2 本文的关键推断/设计选择（不是用户事实）

1. `【已确认】` **Q-01 采用 A**（粗格 = 64³ 方块 = 4³ 细页）；B 读法仅历史/备选，不再待确认。
2. `【设计选择】` 采用“根线双极值（32-bit/线，12 MiB）+ 粗格 1-bit 屏障柱体（6 MiB）+ 细页 PASSABLE brick 位图”作为实现；相比“根 presence（6 MiB）+ 起始粗格页扫描”，Column 只需 3 条记录而非最坏 24 页，但根摘要多 6 MiB、更新多极值重建；按“运行性能优先”取舍；若热预算紧或基准反向，可切换备选（语义/API 不变）。
3. `【设计选择】` 根记录 `lo=minBarrier`（无则 1024）、`hiGap=1023−maxBarrier`（无则 1024）；**全 0 = 缺省极值记录 `(0,1023)`**（全屏障线/仅两端有屏障的线；默认 BARRIER 的全屏障线即此值；记录不能反推整线全屏障）；`EMPTY_RECORD=0x0020_0400`；`FULL_RECORD=0`；32×32 线/chunk=4 KiB；`null`/`EMPTY_CHUNK` 哨兵；粗格 `null`/共享 `ALL_PASSABLE` 单例；MIXED 粗格 bucket 约 2.1–2.3 KiB。理论上 22-bit/线（8.25 MiB）可省约 3.75 MiB，但默认 u32 对齐/原子/COW 简单；32-bit 与 22-bit 均为设计选择。
4. `【设计选择】` 细页 PASSABLE 位图 1=PASSABLE（ADR-006）；屏障位=补集；ALL_BARRIER/ALL_PASSABLE 隐式；MIXED 仅 512 B、无 pageFlags；旧 barrier+unknown 双位图/260 MiB 作废。
5. `【推断】` 200 跨度壳冷存档 0.2–0.6 MiB、热约 1–2 MiB；200³ 随机冷约 1.2–1.5 MiB、热约 2 MiB；全图 50% 随机冷约 133–137 MiB（133–140 量级）、热约 156–157 MiB；全 BARRIER/全 PASSABLE 均匀域顶层 <0.1 MiB（哨兵/单例）；均为设计估算，待 05 实测。哨兵是否真正避免物化决定均匀域/典型数字。
6. `【设计选择】` 5-trit 页编码/未知位图/未知极值/四极值/24 MiB 根/12 MiB 粗/175 MiB 热/303 MiB 热/260 MiB 冷/202.9 MiB 三值下界全部退役；分组帧/增量极值/root presence 6 MiB/22-bit 根/1 KiB chunk 列为优化候选，不在 MVP。
7. `【已确认/设计选择】` **Q-09/ADR-007 + Q-08/ADR-009**：`.sbm` v2 仅 StarMap（无 B 类型/sidecar/`armDir`/`A_tree`）；B 类型/群数据保存于**独立群存档**（外置 DB/其他数据形式，按群 A 每项 `(坐标, armDir)`+根锚、B 每项 `(坐标, 类型)` 必有），不拖慢 StarMap 加载/压缩；A 朝向/根锚/树不入 `.sbm`；`A_set` 位图不要求持久化；质量指数暂不实现（Q-10），仅保留冗余；群存档具体 DB/schema 后续（03/04/07 §2）。v1 三值不能迁移为二值，只能从权威世界重建。
8. `【推断】` 默认 BARRIER 极性 + 哨兵/单例可以在不引入 UNKNOWN 的前提下保持典型稀疏/均匀域低内存；**性能/内存后置（Q-12/Q-13）**，后续若实测典型“大片空气”变差，应调整隐式表示/极性编码（ADR-006 复审条件），而不是恢复第三态。

### 11.3 给 lead 的回执（摘要）

- **本轮（2026-12-19，用户答复对齐；只改 `docs/02-starmap-and-column.md`）：** 
  1. **Q-04 air-only：** 全文明确默认 `SealPolicy` PASSABLE = 空气 only（`air`/`cave_air`/`void_air`）；水/岩浆/气泡柱/玻璃/树叶/冰/半砖/楼梯/栅栏/门（开或关）/活板门/火/植物/火把/按钮/地毯/传送门/未识别全部 BARRIER；删除/限定旧“水/岩浆默认可通行、玻璃/门可配置 PASSABLE”的示例；策略可整体替换但变更需整域重建。
  2. **Q-06 / ADR-008 领域常驻：** StarMap 整域加载/构建完成后才判定；域内无未加载块/未加载格；游戏 chunk 加载/卸载/玩家视野/原版存档读取不改变 StarMap 常驻/就绪/分类；`PENDING` 只来自整域初始化/恢复/重建、更新落后/fence/resync/故障；删除“按 chunk 覆盖/逐页已知”的存储语义。
  3. **Q-09 / ADR-007 两种存档分离：** 新增 §6.9（原 sidecar 节退役）；`.sbm` v2 只存 StarMap（二值存在性/Column/摘要/绑定元数据），**无 B 类型/A/B/朝向/`armDir`/`A_set`/`A_tree`/群数据、无 `.sbt`/sidecar/可选 B 类型表**；**独立群存档**（外置 DB/其他数据形式）按群保存 **A 每项 `(坐标, armDir)`+根 A/B 锚点、B 每项 `(坐标, 类型)`、每 B 格类型（必有）**；`A_set` 位图不要求持久化；运行期 `BlockStateView` 仅类型来源；`.sbm` 与群存档独立校验/绑定，群存档不拖慢 StarMap 加载/压缩；冷启动仅加载 `.sbm` 时运行期 B 暂为 `Classified`（非完整群存档），不声称已恢复 B 类型。
  4. **后置项：** Q-07/Q-12/Q-13 性能/体积/内存/启动时间全部后置，估算仅设计信息/非当前验收门槛；Q-10 漏气/质量指数不实现、不定义公式，仅保留群存档冗余；Q-08 树方案已确认（ADR-009；A 双视图/`armDir`/树切+B∩A 合并/R0 BFS 兜底；A 朝向/树/`A_set`/`A_tree` 属 03/04，不入 `.sbm`）。
  5. **其它确认：** Q-01 A、Q-05 单 domain/开放边界、Q-11 默认 GroupId 在存储侧标注为已确认；Q-02/Q-03 无变化。
- **测试/RT：** `.sbm` RT-01/RT-02/RT-12 不含 B 类型/sidecar/`armDir`/`A_tree` 断言；RT-14 更新为群存档独立往返（A `(坐标, armDir)`+根锚、B `(坐标, 类型)`）/缺类型/缺错 `armDir`/非法根锚/绑定/加载重建 `A_set`/`A_tree` 校验（由 03/04/05 群存档测试承接；04 CI-21/CI-29）；RT-01…RT-13 标签保留；T1–T12 二值向量保留；S6/T13/UNKNOWN/三值测试继续退役；性能/体积相关测试后置为后续测量计划。
- **未决/需协同：** ① 群存档具体外置 DB/schema/事务/备份/恢复/迁移（Q-09 已定职责与字段；03/04/07 §2 待后续）；② U-05 codec 插件；③ U-11 API 冻结/迁移；④ 现有 core/reference 与 21 个 legacy 测试的迁移（含 `ColumnResult`、`SealClass`、`SealPolicy`、`BoundaryCell`、`BlockStateView`、`raySegments`）；⑤ 哨兵/单例表示是典型冷/热数字成立的前提，后续实现与实测验证；⑥ 所有估算待后续真实语料/随机最坏实测（当前不阻塞功能）。
- **跨文档：** 本文只改 02；已与 04（整域常驻/群存档/`.sbm` 无 B 类型/A 朝向/树；A_set/A_tree 属群维护/集成）、03（树驱动/群存档 schema，已按 ADR-009 重写）、05（RT 拆分/后置）对齐；00/01/07/ADR 由 lead 同步。**本文只对 02 内容负责。**
- **变更记录：** 见 §11.4（新增本轮条目）。

### 11.4 变更记录

- **树方案对齐轮（2026-12-19，Q-08/ADR-009）：** 按 ADR-009 明确 A 双视图（`A_set`/`A_tree`）与 `armDir`/根锚属于 03/04 群维护/集成层，**不是 StarMap 存储/归档内容**；`.sbm` v2 不存 A 朝向/`A_tree`/根锚；独立群存档 A 记为 `(坐标, armDir)`+根 A/B 锚点、B 记为 `(坐标, 类型)`，加载由 A 坐标重建 `A_set`、由 `armDir`+根锚重建 `A_tree` 并校验，`A_set` 位图不要求持久化；更新 §1.4（S-08/S-16/S-17）、§1.5、§6.9、§7.1、§8.4–8.5、§9 职责矩阵/API 边界、RT-01/RT-02/RT-14、§10.4、§11 与文首状态；Q-08 不再“待用户详述/草案”，R0 多源 BFS 仅为 03/04 兜底/校验/oracle（02 不涉及分裂算法）；StarMap 仍只存二值存在性/Column/摘要/绑定，Q6/Q9/Q4/Q7/Q10/Q12/Q13 口径不变。
- **答复对齐轮（2026-12-19）：** 按用户 Q-01…Q-13 与 ADR-007/ADR-008 对齐：Q-04 默认 PASSABLE=空气 only（水/岩浆/玻璃/门等全部 BARRIER）；领域 StarMap 全量常驻（无未加载块；游戏 chunk 加载/卸载不改变 StarMap）；`.sbm` v2 仅 StarMap（移除/退役 `.sbt`/可选 B 类型 sidecar 章节，§6.9 重写为 StarMap 存档与独立群存档边界）；独立群存档按群保存 A/朝向/B/每 B 格类型（必有；非 sidecar）；`BlockStateView` 仅运行期类型来源；性能/体积/质量指数后置、估算仅为设计信息；测试/RT 拆分（`.sbm` 不测 B 类型；新增 RT-14 边界）；Q-01/Q-05/Q-06/Q-09 等标注已确认；Q-08 树方案已确认（ADR-009）；A 朝向/树/`A_set`/`A_tree` 属 03/04、不入 `.sbm`（详见树方案对齐轮）。
- **第四轮（2026-12-19）：** 二值重写（ADR-006/01）：删除 UNKNOWN 与全部三值/未知结构；PASSABLE 位图 + 隐式状态 + 默认 BARRIER；Column 六向 hitMask + 根线双极值（2/线，32-bit，12 MiB）+ 粗格屏障存在位（6 MiB）；`.sbm` v2 二值（取代三值 v1）；账本重算（最坏热 ~156–157 MiB、冷 ~133–140 MiB 量级；128 MiB 下界）；T1–T12 保留、T13/S6 退役；旧测试/参考实现标为 legacy 待迁移；新增“完整二值基线/就绪 PENDING”与“哨兵/单例”说明。
- **第一轮（2026-12-18）：** v0.1 初稿（三值/UNKNOWN/四极值/`.sbm` v1/24 MiB 根/12 MiB 粗/175 MiB 热/260 MiB 冷）——其中与第四轮冲突的内容**仅作历史，全部废止**。

---

## 附录 A：存储不变量清单（实现/测试必须检查）

对每个已发布 `StarMapSnapshot`（同一 revision，且满足 04 的完整二值基线/就绪条件）：

| 编号 | 不变量 |
|---|---|
| S-I1 | `sealClassAt(p)` 与页状态/位图一致：`ALL_BARRIER`→全 BARRIER；`ALL_PASSABLE`→全 PASSABLE；`MIXED`→PASSABLE 位图位 1=PASSABLE、0=BARRIER；**只有两种分类、没有 UNKNOWN**。`passableCount=popcount`；`barrierCount=4096−passableCount`；无 unknown 计数/状态。 |
| S-I2 | 页 canonical：`ALL_BARRIER`/`ALL_PASSABLE` 无位图、无页帧、offset 0；`MIXED` 恰 512 B PASSABLE 位图且 `1≤popcount≤4095`；缺省/未出现页 = `ALL_BARRIER`；无 unknown 位图、无 pageFlags、无非 canonical MIXED。 |
| S-I3 | brick 位序与 `wordIndex/bitInWord` 公式一致；任意轴的 PASSABLE 行掩码 = 该页该行 16 格 PASSABLE 位的逐格 OR；BARRIER 行掩码 = `~passMask & 0xFFFF`；`above/below` 区间测试与逐位定义一致。 |
| S-I4 | `coarseBarrier` 位 = 对应 64 格柱体是否存在 BARRIER（由 4 页 BARRIER 行掩码 OR；等价于 4 页 PASSABLE 行掩码不全为 0xFFFF）；粗格状态（ALL_BARRIER/ALL_PASSABLE/MIXED）与 64 页状态一致；`null` 桶=全 BARRIER（位全 1）、共享 `ALL_PASSABLE` 单例=全 PASSABLE（位全 0）；**无 unknown 柱体位**。 |
| S-I5 | 根记录 `lo=minBarrier`（无则 1024）、`hiGap=1023−maxBarrier`（无则 1024）精确等于该根线全部 1024 格的极值；`FULL_RECORD=0`（极值 `(0,1023)`；全屏障线及仅两端有屏障的线）；`EMPTY_RECORD=0x0020_0400`（无屏障）；保留位 22..31 为 0；`null` chunk=全 `FULL_RECORD`（缺省全屏障线）、`EMPTY_CHUNK`=全 `EMPTY_RECORD`、已分配 chunk 的全 0 项=`FULL_RECORD`；**无 minU/maxU/unknown 极值**。 |
| S-I6 | 对任意 `p∈W`：`columnAt(p)` 的每方向结果 = 01 §2 二值语义（射线上存在 BARRIER→HIT；否则 MISS），中心 `p` 被严格排除；越界方向为 MISS；`p∉W` 拒绝；**无 UNKNOWN/unknownMask/第三态**；返回只有六位 `hitMask`。 |
| S-I7 | `hitMask` 六位（0..63）；`allSixHit() ⇔ hitMask==63`；`starClosed(p) ⇔ sealClassAt(p)==PASSABLE ∧ allSixHit`；`allSixHit` 等价于三轴 `lo<p_a ∧ hiGap<1023−p_a`。 |
| S-I8 | `nearestBarrierDistance(p,d)` = 射线首个 BARRIER 的距离；无则 empty；与 `columnAt` 的 HIT 存在性一致（HIT ⇔ 存在首个屏障）；段内仅 PASSABLE；无 UNKNOWN 需要跳过。 |
| S-I9 | `raySegments(p)` 六项符合 §5.5 不变量；`0≤length≤rayLength≤1023`；段内无 BARRIER（即全 PASSABLE）；`length<rayLength` 时下一格是首个 BARRIER；`length==rayLength ⇔ !endsAtBarrier`；单点 Cand 上界 3070（01 §7）；无 UNKNOWN。 |
| S-I10 | 快照不可变：发布后任何对象/数组不被写；旧快照的 `columnAt`/`raySegments`/摘要不变；COW 后新旧共享的未脏对象 identity 保持；共享 `ALL_PASSABLE` 单例/`EMPTY_CHUNK` 哨兵不被改写。 |
| S-I11 | `StarMapSnapshot.revision == PublishedState.revision == SealSnapshot.revision`；`sealPolicy` 与 seal 使用的二值策略一致；`PublishedState` 单原子引用发布；发布前满足 04 的完整基线/readiness；`PENDING`/`UNAVAILABLE` 不是 `SealState`；存储不自行发布/不自行声明 SEALED；原始缺省 ALL_BARRIER 不是完整基线的证明。 |
| S-I12 | 归档 v2：`magic=SBM2`、`formatVersion=2`、header CRC、页目录/帧 CRC、payload SHA-256、footer 长度全部通过才返回快照；policyHash/mappingHash 与 `PolicyFingerprint` 一致；状态/偏移/canonical MIXED/`mixedPageCount` 校验；**损坏目录不得退回全 0/全 BARRIER 默认**；v1 拒绝且不自动映射 UNKNOWN；坏文件不产生半加载/已发布状态。 |
| S-I13 | 加载重建的摘要与“逐页重建”一致；增量 apply 后的摘要与“从页全量重建”一致；脏线/脏粗格（可抽全量）通过校验；哨兵/单例/分配表示与页一致。 |
| S-I14 | 失败原子性：`apply`/`load` 失败后 lastApplied/已发布快照不变；无部分输出；`save` 中断后最终文件要么旧完整、要么新完整（temp 不成为最终）；未就绪/加载不完整不发布 SEALED。 |
| S-I15 | 策略二值全覆盖：每个 `stateId` 分类为 PASSABLE 或 BARRIER（未列 PASSABLE 即 BARRIER），永不返回 UNKNOWN；仅类型变化不改变占用分类/几何；策略/PASSABLE 列表变化走整域重建/重新分类，不产生逐格未知状态。 |

## 附录 B：坐标/索引/编码速查（实现时贴在代码旁）

```
域： [0,1024)^3；cell: (x,y,z)；开放边界；PASSABLE 集合显式，其余默认 BARRIER（无 UNKNOWN）
页（16³）： px=x>>4, py=y>>4, pz=z>>4； pageId = px | (pz<<6) | (py<<12) = Geometry.finePageIndex
页状态： ALL_BARRIER（缺省/空目录项）| ALL_PASSABLE | MIXED（512 B PASSABLE 位图，1=PASSABLE；~pass = barrier）
粗格（64³）： cx=x>>6, cy=y>>6, cz=z>>6； coarseId = cx | (cz<<4) | (cy<<8) = Geometry.coarseCellIndex
粗格内页局部： lx=(x>>4)&3, ly=(y>>4)&3, lz=(z>>4)&3； pageSlot = lx | (lz<<2) | (ly<<4)

轴表：
  axis X: u=y, v=z, c=x； 根线记录索引 lineId=(u<<10)|v；粗格柱体 pillar=(u&63)|((v&63)<<6)
  axis Y: u=x, v=z, c=y； 同上公式
  axis Z: u=x, v=y, c=z； 同上公式
粗格坐标： X: (c, u>>6, v>>6) → (cx,cy,cz)； Y: (u>>6, c, v>>6)； Z: (u>>6, v>>6, c)

粗格柱体位： 1 bit “该 64 格柱体有 BARRIER”；每粗格每轴 64 个 long；3×64 long = 1.5 KiB；全 4,096 粗格 = 6 MiB 满配
         null 桶 => 全 BARRIER（位=1）；共享 ALL_PASSABLE 单例 => 全 PASSABLE（位=0）；MIXED => 桶内 3×64 long
         位=1 iff 4 页 BARRIER 行掩码 OR != 0（等价：4 页 PASSABLE 掩码不全为 0xFFFF）

根极值（每线 2 个，32-bit 记录；3 轴×1024²×4 B = 12 MiB 满配）：
  bits 0..10  lo    = minBarrier（0..1023）或 1024=无
  bits 11..21 hiGap = 1023−maxBarrier（0..1023）或 1024=无
  bits 22..31 保留 = 0
FULL_RECORD  = 0x0000_0000  （lo=0, hiGap=0 → min=0,max=1023；缺省/全屏障线的极值；仅两端有屏障的线也是此值，不能反推整线全屏障）
  EMPTY_RECORD = 0x0020_0400  （lo=1024, hiGap=1024；无屏障）
  +a HIT ⇔ hiGap < 1023 − p_a（⇔ maxBarrier > p_a）
  −a HIT ⇔ lo < p_a（⇔ minBarrier < p_a）
  allSixHit（每轴）⇔ lo < p_a && hiGap < 1023 − p_a
  根 chunk： chunkId=((u>>5)<<5)|(v>>5)（0..1023，每轴 1024 块）；offset=((u&31)<<5)|(v&31)；int[1024] = 4 KiB
         null=全 FULL_RECORD；EMPTY_CHUNK=全 EMPTY_RECORD；已分配数组的全 0 项=FULL_RECORD
  备选：根层 presence mask 16 bit/线 ×2 B = 6 MiB（不默认）；22-bit 打包根 ≈8.25 MiB（不默认）

brick（页内 x,y,z∈[0,16)；PASSABLE 位图 long[64]，1=PASSABLE）：
  bx=x>>2, by=y>>2, bz=z>>2； wordIndex = bx | (bz<<2) | (by<<4)； bit = (x&3)|((z&3)<<2)|((y&3)<<4)
  X 行： base=((z>>2)<<2)|((y>>2)<<4)； o=((y&3)<<4)|((z&3)<<2)； nibble(bx)=(w[base+bx]>>>o)&0xF； mask |= nibble<<(4*bx)
  Y 行： bx=x>>2,bz=z>>2,o=(x&3)|((z&3)<<2)； for by: ww=w[bx|(bz<<2)|(by<<4)]； t=(ww>>>o)&0x0001000100010001L；
         nib=(t|t>>>15|t>>>30|t>>>45)&0xF； mask |= nib<<(4*by)
  Z 行： bx=x>>2,by=y>>2,o=(x&3)|((y&3)<<4)； for bz: ww=w[bx|(bz<<2)|(by<<4)]； t=(ww>>>o)&0x1111L；
         nib=(t|t>>>3|t>>>6|t>>>9)&0xF； mask |= nib<<(4*bz)
  PASSABLE 行掩码 = 上式；BARRIER 行掩码 = (~passMask) & 0xFFFF
  页状态常量： ALL_BARRIER pass=0x0000 / barrier=0xFFFF； ALL_PASSABLE pass=0xFFFF / barrier=0x0000

区间（16-bit BARRIER 行掩码 m；t=上一格局部坐标；进入页时 t=-1(正)/16(负)）：
  正向 cand = m & ((0xFFFF << (t+1)) & 0xFFFF)； idx=tzcnt(cand)
  负向 cand = m & ((1 << t) - 1)；              idx=msb(cand)=31-numberOfLeadingZeros(cand)

页帧 raw： passableWords[64]（64×u64 little-endian，1=PASSABLE）；rawLen=512；无 flags、无 unknown 位图
页目录 u32： state[1:0]（0 ALL_BARRIER, 1 ALL_PASSABLE, 2 MIXED, 3 reserved）| offset[31:2]（MIXED 的页帧绝对偏移；其余 0）
        全 0 目录项 = ALL_BARRIER；损坏目录不得当全 0（先校验）
帧： codec u8(0 RAW,1 DEFLATE,2 ZSTD,3 LZ4) | frameFlags u8(0) | reserved u16 | rawLen u32 | storedLen u32 | rawCrc32c u32 | stored bytes
        rawLen： 目录帧=1,048,576；页帧=512；storedLen 上限：目录 ≤2 MiB、页 ≤4 KiB
头： 320 B；magic "SBM2\r\n\x1A\n"（53 42 4D 32 0D 0A 1A 0A）；formatVersion=2；footer 16 B "SBM2END\n"（53 42 4D 32 45 4E 44 0A）+ totalBytes；全部 little-endian
        requiredFeatures： bit0=ZSTD，bit1=LZ4；无 unknown/trit 位；headerFlags bit0=payloadSha256
```

---

*本文为第四轮二值修订（2026-12-19）并经**用户答复对齐轮（2026-12-19，Q-01…Q-13）与 Q-08 树方案对齐轮（ADR-009）**：按 ADR-008 领域 StarMap 全量常驻（域内无未加载块；chunk 加载/卸载不改变 StarMap）；按 ADR-007/ADR-009 明确 `.sbm` v2 仅 StarMap（无 B 类型/A/B/朝向 `armDir`/`A_set`/`A_tree`/群、无 `.sbt`/sidecar）与独立群存档（按群 A 每项 `(坐标, armDir)`+根锚、B 每项 `(坐标, 类型)` 必有；外置 DB/其他数据形式；非 sidecar；`A_set` 位图不要求持久化）；`A_set`/`A_tree`/树驱动分裂合并属 03/04 群维护/集成层（ADR-009），StarMap/`.sbm` 不存朝向/树；默认 `SealPolicy` PASSABLE=空气 only、其余全部 BARRIER；性能/体积/质量指数后置（Q-07/Q-10/Q-12/Q-13），估算仅设计信息/非当前验收门槛。所有 `【估算】` 留待后续阶段实测；剩余 `【待确认】` 由 07/04/03 与 lead 汇总（群存档 DB/schema、A_set 表示/阈值、ETT 等）。文首“实现状态”仍然有效：现有参考代码/21 个测试是 v0.1 三值 legacy、待迁移，不能验证本二值文档。*
