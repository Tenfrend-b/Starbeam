**简体中文** | [English](README.en.md)

# Starbeam / 星芒气密引擎

[![License: GPL v3](https://img.shields.io/badge/License-GPLv3-blue.svg)](LICENSE)
[![Paper](https://img.shields.io/badge/Paper-1.20.1-2b6cb0.svg)](https://papermc.io/)
[![Java](https://img.shields.io/badge/Java-17-orange.svg)](https://adoptium.net/)
[![Version](https://img.shields.io/badge/version-1.1-2f855a.svg)](CHANGELOG.md)

---

## 作者的话

> 还记得2020年，我最常游玩的mc服务器是一个叫做“钻石星球”的服务器，钻石星球是一个融合了RPG、钻石大陆、空岛、淬炼等多种玩法的服务器，非常的好玩，可惜现在已经关服了。钻石星球的子玩法中有一个玩法叫空间站，其实就是根据宇宙背景特化的空岛世界。空间站的所有房间都必须是密封的，不然就会受到真空伤害，那是年幼的我第一次直到什么叫“气密性”。
> 
> 空间站有一个至今仍让我无法忘怀的缺憾，一个气密舱的容积不能超过100格，100格，简直是蜗居啊。当然我理解在那个没有ai的年代，跳出洪水算法的思维计算建筑气密性是极其困难的，过大的容积上限会导致服务器性能严重下降，我理解腐竹的取舍。但我不甘心，从那以后我就总是有意无意的思考气密性这个概念，思考如何实现一个高性能的气密性算法，如何支撑数百格、数千格乃至百万级别的容器气密性判定。
> 
> 感谢ai让我5年来的直觉积淀成了一套可行的高性能算法，感谢DeepSeek 4.1 flash 1214让我在有生之年亲眼见证自己的智力结晶化形在眼前，感谢千问开放平台为大学生提供的300元免费额度，我站在巨人的肩膀上，是时代的洪流让我有了实现梦想的机会。
>
> 你可以阅读[《Starbeam 高性能的实现来源》](docs/starbeam-performance-origins.md)初步了解这套高性能算法的实现原理，这套原理中“星封空气”、“群”等概念最初是由我提供的，其实基于我原始想法的第一版算法实现并没有展现出如此出色的性能，但ai以惊人的直觉与速率深度挖掘了算法雏形的潜力，将算法的性能优化到了无以复加的地步。在此我再次感谢一次深度求索公司，没有DeepSeek，就不会有如此触手可及的智能，就不会有Starbeam.
>
> **1.1 说明**：1.0 曾采用带活塞臂朝向的空气树；1.1 已按用户方向彻底移除树，改为 16³ 小群（页）上的局部分量图与洪水（见 [docs/10](docs/10-v1.1-architecture.md)、[ADR-010](docs/adr/ADR-010-tree-free-flood-v1.1.md)）。[《Starbeam 高性能的实现来源》](docs/starbeam-performance-origins.md) 属于 1.0 时代的历史说明。
> 
> 我永远是一个忠实的Minecraft玩家，欢迎各位腐竹使用此气密性引擎承载高级的太空玩法，如果你正准备架设这种玩法的服务器，请务必通知我，我一定会成为你的服务器最忠实的玩家！

---

Starbeam 是 Paper 1.20.1 的实时气密判定引擎：用**驻留星图 + 动态空气群**，以单格增量更新维护整片世界区域，回答**任意坐标的空气是否完全密封**，并为其他插件提供查询、区域管理、接管分类、可视化、审计与性能追踪能力。

它面向的问题不是“某台制氧机周围能灌多少氧气”，而是“**这片区域里，哪些空气属于哪个密封群，这个群现在是否严密**”。建筑可以逐格建造、开窗、炸洞、拆墙、替换内饰；Starbeam 持续维护这份索引，并给出带新鲜度语义的答案。

### 1.1 更新摘要（2026-12-21）

- **无树**：删除 `A_tree`、`armDir`（活塞臂朝向）、根/锚点、父子树、子树切、reroot、根重建与 `B∩A` 合并；群仍是 A 的 6-连通分量，但**没有根**。假分裂及其修复开销随树一起消失。
- **小群（16³ 页）与分量图**：页内局部 A 分量是图的节点；页状态 `UNBUILT`/`SINGLE`（单腔，**含部分/边缘页**）/`MULTI`（2..8 分量）/`COMPLEX`（≥9 分量，退化逐页逐格）；跨页邻接在洪水遍历时从两页标签现算，不再持久化边表。
- **高级洪水**：A− 先按成员索引 O(1) 移除；对被删格所在旧群做**群内多源洪水**——种子 = 被删格的存留 A 邻格，每个种子一个 UF 类，干净分量整块并入；**所有种子类合并即早停**（未分裂）；否则穷尽后按 UF 类精确分桶并重标。复杂页按单格叶节点逐格、跳过群（`A<512`，`TINY_GROUP_CELLS` 默认 512、可用 `-Dstarbeam.engine.tinyGroupCells` 覆盖）群内逐格 BFS；**跳过后绝不退回页级节点图**。
- **A+ 快路径**：新 A 连通块与 6 邻接旧群做并查集合并；纯 opening（passable）大批走 `purePassableBatch` 快路径（line min/max 摘要 O(1) 判定，不再构造 7.7M 候选集）；**混合批 = 同一同步 `apply` 内两阶段**（A− 先、A+ 后）。A+ 只标脏页，不重建页拓扑、不触发洪水。
- **B 解耦**：`apply` 不扫描 B；`isOpen` 由每格贡献 `c(p)` 与群 `openValid/openFlag` 缓存**惰性精确**计算；`BatchResult.bDirtyGroups` 暴露判定缓存失效/新建的群；完整 B 边界只在 `boundaryOf(g)`/存档/审计按需物化。
- **延迟合并**：插件 `StarbeamListener` + `SyncCoalescer` 在区域非 quiescent 时保留 pending 位置、同坐标合并，恢复后只读一次最终世界提交一个 diff；`runtime.coalesce-window-ms`（默认 250）是软窗口/诊断界（不丢位置、不强制陈旧 diff）；`FlushPolicy` 用 ≥1 tick 退避（1→2→5→10）避免同 tick 递归。
- **群存档 v2（不兼容 1.0）**：`#STARBEAM-GROUP-ARCHIVE v2` 保存 A 成员、页拓扑（`SINGLE`/`MULTI`+`C`/`COMPLEX`/`SKIPPED`/`DIRTY`）、规范 `EDGE` 与可选 B 段；无 `armDir`/根/锚/树；v1 存档被明确拒绝。`.sbm` v2 星图归档不变。
- **API 破坏性变更**：`GroupInfo` 移除 root/anchor；`SealQueryResult.Current` 用 `firstCell` 取代 `root`/`anchor`；Paper `SealQueryResult` 移除 root/anchor 坐标、增加 `groupsTouching`。
- **最终实现要点**：`TINY_GROUP_CELLS` 默认 512 消除 4k 阈值悬崖；A+ 纯 opening 快路径把整墙恢复从 6.4–6.8 s 降到 86 ms，placement `barrierBeyond` O(1) 把整墙分裂从 1.85–2.42 s 降到 0.60–0.83 s；修复 variable-domain `BinaryStarMap.offset` 越界（全部 19 处换带 `map.contains` 的 `neighbor`；新增 224×320×224 SelfTest/S1 回归）；修复 `SyncCoalescer` 暂停时 0-delay 递归（`FlushPolicy` + `runTaskLater ≥1 tick`）。
- **证据**：全仓 **135** 自动测试全绿（clean build `mvn -o -q clean package` 通过；core 9 + reference 12 + engine 93 + paper 21）；1.1 最终引擎实测 [PERF.md](../benchmark-suite/results/v1.1/PERF.md)（200³ 影子列失封 **2.68 ms** 中位 vs 1.0 136–167 ms；真墙分裂 0.60–0.83 s；整墙恢复 **86 ms**；94 checks 全 verifyOk）、实机 smoke [REPORT.md](../benchmark-suite/results/v1.1/live-smoke/REPORT.md)（最终 jar selftest 8/8、pause+notify 无 watchdog、shell200 在 2GB 成功）、页拓扑探针 [PAGE_TOPOLOGY.md](../benchmark-suite/results/v1.1/PAGE_TOPOLOGY.md) 见 [典型性能数据](#典型性能数据)；设计/决策见 [docs/10](docs/10-v1.1-architecture.md)、[ADR-010](docs/adr/ADR-010-tree-free-flood-v1.1.md)、[docs/11](docs/11-v1.1-migration-and-plan.md)。

---

## 目录

- [作者的话](#作者的话)
- [设计思路](#设计思路)
- [适用场景：星图大部分为空的世界](#适用场景星图大部分为空的世界)
- [功能](#功能)
- [快速开始](#快速开始)
- [典型性能数据](#典型性能数据)
- [与太空模组的气密与氧气算法对比](#与太空模组的气密与氧气算法对比)
- [Paper 生态中的互补玩法](#paper-生态中的互补玩法)
- [不同结构的特点与判定难点](#不同结构的特点与判定难点)
- [当前限制与没有覆盖的地方](#当前限制与没有覆盖的地方)
- [仓库结构、构建与测试](#仓库结构构建与测试)
- [许可与第三方声明](#许可与第三方声明)
- [反馈与交流](#反馈与交流)

---

## 设计思路

空岛、太空舱、潜水艇等玩法中，“这间屋子是否密封”是一个持续变化的全局连通性问题：玩家逐格改动方块，每次改动都可能改变一片空气的归属；一个区域里可以有很多互不相连的房间、管道、夹层；服务器需要任意位置、任意时刻的答案，而不是某个机器周围每几秒重扫一次的服务范围。

Starbeam 的做法：

1. 每个方块是 `PASSABLE` 或 `BARRIER`。分类由策略决定，也可以由外部 `BlockStateOracle` 接管。
2. 一个可通行格如果在 **±X、±Y、±Z 六个方向**都遇到屏障，称为 **A 格**。A 格的六邻接连通块组成**群**。群内没有可通行边界格时为 **SEALED**，否则为 **OPEN**。
3. **1.1 无树维护**：把区域切成与星图/AIndex 对齐的 **16³ 小群（页）**。页内只走页内 6 邻得到**小群分量**。单腔/多分量页的分量是高级洪水的节点；≥9 分量的复杂页不建节点、退化逐格；少于 512 个 A 的小群走群内逐格 BFS。
   - **分裂（A−）**：先按旧成员索引 O(1) 摘除被删格并失效所在页拓扑；对被删格所在的旧群，以“被删格的存留 A 邻格”为种子做多源洪水（每种子一个 UF 类）；干净分量按已存格列表整块入桶；所有种子类合并即判定未分裂并早停，否则穷尽后按 UF 类精确分桶、重标该旧群存留格。**没有树切、假分裂、根重建或 reroot**。
   - **合并/创建（A+）**：新 A 连通块与 6 邻接旧群并查集合并，按小并大搬成员；只把含新格的页标脏，不立即重建拓扑。
   - **混合批**：同一同步 `apply` 内两阶段，先全部 A−，再全部 A+；最终划分等于最终 A 的 6-连通分量（与逐格 BFS oracle 对拍）。
4. 每个区域一个单写者 worker 与有界队列；事件、CoreProtect 和外部 `notifyBlockChanged(s)` 都走“读取真实世界 → 与星图比较 → 只提交分类翻转”的路径。查询带 revision/epoch 新鲜度检查，`PENDING` 不会被当作 `SEALED`。1.1 新增插件层合并：区域非 quiescent（`RUNNING` 且 accepted==applied）时保留 pending 位置、同坐标合并；恢复后只读一次最终世界并提交一个 diff。
5. **B 解耦**：分裂/合并路径不读 B、不构造边界。判定由每 A 格贡献 `c(p)`（域外开放真空或非 A 的 PASSABLE 邻格）与群 `openValid/openFlag` 缓存惰性精确计算；`apply` 只失效相关缓存并返回 `bDirtyGroups`。完整 B 只在 `boundaryOf(g)`/存档/审计时物化。
6. 区域是**世界坐标盒**，X/Y/Z 可独立设置（16–1024，16 格页粒度）。`regions.mode: islands` 时为每个存活的 BentoBox/BSkyBlock 岛建立独立星图；群、worker、归档相互隔离。

## 适用场景：星图大部分为空的世界

从星图的角度看，Starbeam 最理想的环境是**区域里绝大部分格子都是 `PASSABLE`，屏障与 A 格都很稀疏**的世界。现实世界里一片空无一物的地图（例如空岛类世界、在开放空气中搭建的基地或太空舱）是最直接的表现形式；但这不是唯一形式。一个有稳定地表的世界（例如月球）如果把地表上最主要的方块都配置或声明为 `PASSABLE`（通过 `barrier-list`、`passable-list` 或 `BlockStateOracle`），那么地表与空气在这张星图里同样是可通行格，星图整体仍处于“大部分为空”的状态。对这种星图中大部分为空的场景，插件的稀疏页/页级处理、候选射线剪枝、**16³ 页内局部分量、分量图洪水与局部合并**是专门优化的；因此即使世界有稳定地形，只要星图以可通行格为主、屏障稀疏，也可以获得接近空岛场景的性能表现。

起决定作用的是**星图自身的分布**，而不是现实世界看起来是否像空岛：只要大多数方块为 `PASSABLE`、屏障很少，现实中的地表是空无一物的虚空、水面，还是被归为可通行的月面岩土，对这些算法前提没有区别。1.1 的几何探针（官方 17 个基准几何，baseline）显示：非空页中 **99.968% 是单腔页**（按 A 格 99.994%），其中 45.7% 的非空页是包含 30.73% A 格的**部分/边缘页**；200³ 壳的 A 格从 7,762,392 压缩为 2,197 个分量节点 / 6,084 条跨页边。详见 [PAGE_TOPOLOGY.md](../benchmark-suite/results/v1.1/PAGE_TOPOLOGY.md)（同级 `benchmark-suite/` 工作区，仓库外）。

反过来，如果行星地表上的绝大多数方块被归为 `BARRIER`，或者星图中大片区域是密集屏障与混合页，那么同一套判定仍然可以工作——它只依赖 `PASSABLE`/`BARRIER` 二值图与星封定义，地形可由策略分类，也可由 `BlockStateOracle` 决定——但性能特征会变化，理论上多个针对稀疏/大部分为空场景的优化会退化：

- 初始地图不再接近全空，基线扫描要处理大片已有地形、混合页与屏障极值；冷启动、`.sbm` 体积、内存与 chunk 加载成本都会上升；
- 地形可能形成大量预存的屏障/可通行结构、洞穴、凹地与悬垂，A 格、群以及候选射线不再只由玩家建筑产生；群数量、并群/分群与缓存失效模式可能与空岛不同；
- 候选射线剪枝、页级快速路径、稀疏/稠密页阈值与“小范围改动”假设在密集屏障地形下可能退化；每页局部分量 ≥9 的复杂页会退化逐格，候选射线/页内分量图不再提供压缩收益；每次修改的代价更依赖地形预先形成的星封与连通结构；
- 退化幅度与触发阈值需要在密集屏障地形上单独测量。当前项目的数据来自空岛类世界与几何基准，没有密集屏障地形的实测基准。

在密集屏障地形上使用前，先以 `/starbeam perf`、`/starbeam glass`（或等价审计）和区域日志测量实际开销，再按需要缩小区域、选择懒加载/预加载策略或预生成 chunk，并通过策略/oracle 明确地形应被视为屏障还是可通行。

---

## 功能

### 对服务器与玩家

- **查询状态**：`SEALED` / `OPEN` / `PENDING` / `UNAVAILABLE`。`PENDING` 表示数据未就绪，不构成安全结论。`PENDING` 是运行时生命周期状态；引擎的 `isOpen` 始终是精确的 SEALED/OPEN。
- **按岛独立星图**：`regions.mode: islands` 自动为每个存活的 BentoBox 岛建立区域；`multi` 与 `regions.list` 可定义显式区域。方块按世界坐标路由；`owner` / `islandId` 只用于绑定、查询和加载策略，算法不读取“是谁改的”。
- **可调大小**：每个区域 X/Y/Z 可独立收缩到 16 的倍数，最大 1024。`auto-size` 按 BentoBox 保护范围（`center ± protectionRange`）扩展，越贴近实际可用区域，扫描与内存开销越小。
- **区域布局校验**：启动以及 BentoBox `CREATED / RESETTED / RANGE_CHANGE` 后校验：每个岛图完整包含保护范围，所有区域两两不重叠。违反时输出 `Starbeam FATAL` 及原因，并关闭服务器。
- **按需加载与卸载**：`preload` 加载全部；`preload-owners` 在 `preload:false` 时按岛主 UUID 预载指定岛（如活跃岛）；其余保持 UNLOADED，在命令/API 需要时加载。`unload` 会先保存 `.sbm` 与群存档，再释放 map/engine/群/worker；UNLOADED 区域跳过事件，下次加载时从真实世界重建。
- **策略模式**：`passable-list` 为旧行为（空气与 `extra-passable` 可通行，其余为屏障）；`barrier-list` 只在列表内材料是屏障，其余全部可通行，例如 `[GLASS]` 只认整块无色玻璃，玻璃板与染色玻璃不算。
- **同类替换**：PASSABLE→PASSABLE 或 BARRIER→BARRIER 不提交运行时批次，不触发群更新。逐次追踪中记为 `same-class`，引擎耗时为 0。
- **接管模式**：注册 `BlockStateOracle` 后，Starbeam 不再使用本地材料策略；事件同步、命令/API 编辑以及基线重扫都会把世界坐标与当前材质交给 oracle，由它返回 `BARRIER` 或 `PASSABLE`。返回相同分类时零引擎更新；注册/注销后已加载区域重扫。
- **延迟合并（1.1）**：worker 积压/未就绪时，事件桥不再对落后的星图做 diff；受影响位置保留在 `SyncCoalescer`，同一坐标的新事件合并进去；区域恢复 quiescent 后只读一次最终世界并提交一个最终 diff。`runtime.coalesce-window-ms`（默认 250 ms）只是软窗口/告警阈值，不丢位置、不强制陈旧 diff；pending 只在区域卸载或终态失败时丢弃，被拒绝的提交下一 tick 重试。
- **群可视化**：`/starbeam viz [radius] [seconds] [ghost]` 在 A 格**方块中心**生成单个稳定的白色 `END_ROD` 粒子（与 AirRide 玻璃回弹相同的粒子与参数：`count=1, offset=0, speed=0`），每 3 秒刷新一次，只发给附近拥有 `starbeam.admin` 权限的玩家。`ghost` 模式用红色 `REDSTONE` 标出物理封闭但非 A 的幽灵空气。
- **玻璃房审计**：`/starbeam glass [radius]` 用独立 flood fill 计算玻璃包围盒内的物理封闭内部，并逐格与 A 集比较，报告幽灵空气、A 但非物理封闭的格子与样本坐标。
- **逐次性能追踪**：`diagnostics.track-player` 逐次记录目标玩家的放置与拆除，包括主线程 `sync_ms`、worker `engine_ms`、toggles、A、群数、fallback、1.1 洪水指标（`splits/merges/floodRuns/floodVisitedCells/floodVisitedPages/pagesRebuilt/bDirtyGroups/...`）；提供滚动 p50/p95/p99、慢点告警与 CSV 导出。`/starbeam runtime` 同时显示合并统计。
- **多语言**：`zh-CN`、`zh-TW`、`en` 三份可编辑语言文件；优先级为 `STARBEAM_LANG` 环境变量 > `-Dstarbeam.lang` > config `language`。1.1 的命令提示/状态行已更新（不再显示根/锚）。

### 对插件开发者

- **公共 API**：`StarbeamAPI` 通过 Bukkit ServicesManager 注册，提供 `query/verdict/isSealed/groupAt/groups/regions/regionAt/regionsOwnedBy/loadRegion/unloadRegion/registerBlockStateOracle*/notifyBlockChanged(s)/awaitCurrent/requestResync`。
- **1.1 API 字段**：`GroupInfo(regionId,id,verdict,size)`；`SealQueryResult` 不再有 `rootX/Y/Z`、`anchorX/Y/Z`，新增 `groupsTouching`（非 A 可通行格接触的群 id）；引擎 `SealQueryResult.Current` 用 `firstCell`（不透明代表格）取代 root/anchor。`PENDING` reason 仍为既有集合（`STALE_REVISION` 等）；`TOPOLOGY_PENDING`/`BOUNDARY_PENDING` 目前未启用。
- **归档**：`.sbm` v2 二进制星图归档（不变）与独立群存档 **v2**（`#STARBEAM-GROUP-ARCHIVE v2`；A 成员 + 页拓扑 `SINGLE`/`MULTI`+`C`/`COMPLEX`/`SKIPPED`/`DIRTY` + 规范 `EDGE` + 可选 B 段；**不兼容 1.0 v1 存档**；v1 需用 `.sbm`/世界重建，或可选离线迁移）；绑定 epoch、policy、world、origin 与尺寸；原子写、严格校验、warm-load；关服自动保存；支持可变 X/Y/Z 尺寸。
- **事件输入**：Bukkit 方块事件、CoreProtect pre-log 桥与外部通知；FAWE/WorldEdit、异步批处理或自定义机制修改世界后，可用 `notifyBlockChanged(s)` 提交受影响坐标。
- **文档与测试**：[docs/10](docs/10-v1.1-architecture.md)（1.1 架构）、[ADR-010](docs/adr/ADR-010-tree-free-flood-v1.1.md)（决策）、[docs/11](docs/11-v1.1-migration-and-plan.md)（迁移/待实测）；[GUIDE.md](GUIDE.md) 按玩家 → 管理员 → 开发者组织；[IMPLEMENTATION.md](IMPLEMENTATION.md) 记录实现与性能；[MAINTAINING.md](MAINTAINING.md) 记录不变量、模块地图与发版流程；自动测试 **135** 个（`mvn -o test`：core 9 + reference 12 + engine 93 + paper 21，含 `FlushPolicyTest` 7 与 `SealEngineFloodTest` 14）。

---

## 快速开始

### 安装

1. 下载 [dist/Starbeam-1.1.jar](dist/Starbeam-1.1.jar)（379,063 B；SHA256 `846359a1c0918cf4ee2d899b99d0c861f2890c0c4e469670031b53860449b929`；`dist/Starbeam-1.0.jar` 保留为历史 1.0），也可从 Releases 获取或自行构建。
2. 放入 Paper 1.20.1 服务器的 `plugins/`，删除旧的 `Starbeam-*.jar`；**1.0 的群存档 v1 不能由 1.1 加载**（`.sbm` 仍可加载并从 A 重建群；详见 [GUIDE.md](GUIDE.md) 与 [docs/11](docs/11-v1.1-migration-and-plan.md) §4）。
3. 启动一次，生成 `plugins/Starbeam/config.yml` 与 `plugins/Starbeam/lang/{zh-CN,zh-TW,en}.yml`；`runtime.coalesce-window-ms`（默认 250）在 `config.yml` 的 `runtime:` 段。
4. `/starbeam regions`、`/starbeam at <x y z>`、`/starbeam api` 可用于检查运行状态；完整命令见 [GUIDE.md](GUIDE.md)。

### 最小配置示例（空岛、每岛一图、仅整块玻璃是屏障）

```yaml
language: zh-CN
regions:
  mode: islands
  size-x: 256
  size-y: 256
  size-z: 256
  auto-size: true
  preload: false
  preload-owners: []     # 可填岛主 UUID，启动时预加载
runtime:
  coalesce-window-ms: 250  # 软窗口/诊断；不丢 pending、不强制陈旧 diff
policy:
  mode: barrier-list
  barrier-list: [GLASS]
```

更多配置项、按岛布局规则、加载/卸载、归档、BentoBox/CoreProtect 行为与排障见 [GUIDE.md](GUIDE.md)。

### 管理员命令

```text
/starbeam status | groups [limit] | at <x y z>
/starbeam regions | region list|info|load|unload|reload|loadall|unloadall
/starbeam oracle [status|stats|demo on|demo off|clear]
/starbeam perf [report|csv|reset|on|off|track <player>]
/starbeam viz [radius] [seconds] [ghost] | viz stop
/starbeam glass [radius] | glass <x y z> [radius]
/starbeam save | archivecheck | archiveload | sbm-save | sbm-verify | sbm-load | sbm-info
/starbeam audit | auditdeep | reload | selftest | bench [side] [cycles] | api [x y z]
/starbeam help
```

`selftest` 假定测试区位于已加载区域，且开始时测试区基线 `A=0, groups=0`；在已有玻璃房的区域运行会因基线不为 0 而失败。1.1 的 `groups`/`at` 不再显示根/锚；`at` 显示群 id/大小、A/屏障、六向掩码与 `firstCell`。现场验收可用 `/starbeam glass`、`/starbeam viz`、`/starbeam at` 与 `/starbeam groups`。

---

## 典型性能数据

> **1.1 最终实测（引擎）**：[PERF.md](../benchmark-suite/results/v1.1/PERF.md)（2026-12-21；最终源码 `SealEngine.java` SHA256 `8234971C…E17E1F7`、mtime 13:32:20；`V11Bench`；`perf.csv` **925 行、0 failures**、57.2 s；Windows 11 / 16 逻辑 CPU / Java 21.0.4 / `-Xmx3G -XX:+UseSerialGC`；200³ 壳在 1024³ 域 base 0，**不是** 1.0 `EngineBench` 的居中摆放）。**场景说明**：[SCENARIOS.md](../benchmark-suite/results/v1.1/SCENARIOS.md)（房间、改动与体积：每一种形状是什么、玩家做什么动作、受影响方块与空气体积前后、模组对照与待补表）。**1.1 实机 smoke**：[live-smoke/REPORT.md](../benchmark-suite/results/v1.1/live-smoke/REPORT.md)（Paper 1.20.1；最终 jar 13:40:34）。几何统计见 [PAGE_TOPOLOGY.md](../benchmark-suite/results/v1.1/PAGE_TOPOLOGY.md)。**1.0 数字来自不同时间/探针/域摆放，仅作量级参考，不是同条件 A/B。** 完整表格、逐次值、计数器、方法与局限以 PERF.md 为准；下面是摘要。

### 200³ 壳（A=7,762,392；1 群）— 与 1.0 参考的量级对照

| 操作 | 1.0 参考（ms） | 1.1 最终实测（ms，中位 / 范围） | 判读 |
|---|---:|---:|---|
| 基线 `rebuildIndexFromMap` | 747–922（EngineBench 858） | **653**（598.5 / 707.7；同 run 4 次 517–708，波动大） | 仍快约 1.1–1.8×（非同条件） |
| 面心 198 格影子列失封（`splits=0`；vis=45,299 cells / 13 页 / bulk 12） | 136–167 | **2.68**（稳态 4 次 1.41–3.60；全部 7 次 1.41–17.52） | **约 50–62× 低**（不再整群 7.76M 重连） |
| 影子列补回 A+198 | 0.2–0.96 | 0.58（0.30–1.99） | 相当；A+ 不 flood、不重建页 |
| 单格内部 A−1 | 0.43–0.51 | 0.20（0.12–0.32） | 2.2–2.6× 快 |
| 单格内部 A+1 | 0.21–0.60 | 0.03（0.02–0.08） | 7–20× 快 |
| 256 顶面壳格批删除（A−50,688） | 152–155 | **28.0**（20.5–35.5） | 4.3–7.6× 快 |
| 256 顶面格批恢复（A+50,688） | 20–24 | 21.5（20.1–22.9） | 持平 |
| 真分裂：整墙 39,204 barrier（`splits=1`；flood 7.72M cells / 2,197 页） | 未实测 | **711.7**（596.4–827.0） | 首次实测；约 0.09 µs/幸存 A；约 1.3–1.8× 诊断重建（460 ms） |
| 真分裂：关门 1 格（同一 7.72M 群） | 未实测 | 240.1（215.9–264.2） | 纯全群 flood+重标；约 0.031 µs/A |
| 门开：1 格 A+ 桥接两巨群 | 未实测 | 46.9（33.7–60.2） | 合并 2×~3.9M 群 |
| 整墙恢复：A+39,204 合并两巨群 | 未实测 | **86.0**（68.0–103.9） | 上一版 6.4–6.8 s → **约 60–100× 更低**（纯 opening 快路径；`floodRuns=0, pagesRebuilt=0`） |
| `boundaryOf` 完整 B | 608–612 | 基线 269–270；拆后 242–260 | 约 2.3–2.5× 快；按需诊断，不在编辑/判定路径 |
| `isOpen` 首调 / 缓存 | 未单列 | 拆后 0.894 / 0.001 | 懒判定一次性；`apply` 不扫 B |
| 操作后 heap（`System.gc()` 后，仅数量级） | 约 232 MB | **179 MB** | 含 AIndex+成员+页拓扑；非 footprint |

- **shell64 / shell128**：影子删除中位 **0.469 / 0.642 ms**，对比 1.0 参考 6.23 / 38.27 ms（约 13× / 60× 低）；基线 10.8–12.6 / 123–151 ms vs 1.0 64.1 / 168.1（约 5.3× / 1.2× 快；上一版 shell128 回退候选已消失）；真分裂 25.0 / 131.6 ms；墙恢复 2.75 / 18.5 ms；门开合并 0.89 / 7.20 ms。
- **tiny 阈值**：`TINY_GROUP_CELLS` 默认 **512**（可用 `-Dstarbeam.engine.tinyGroupCells=N` 覆盖；上一版 4096）。box16 A−1 **0.033–0.061 ms**（原 4.89–6.23）、影子删除 0.043–0.145 ms；box10 A−1 0.020–0.040；net4 0.026–0.112；dumbbell 插回 plug 0.104–0.345 ms 且 `fallback=0, bulk=4, topoMulti=1`（真正走 MULTI 分量图）；pipegrid 走 COMPLEX 页（A−1 0.086–0.938 ms，整 3×3 截面切断 1.303 ms）。仅 `<512` 的群（thinwall 27 等）走逐格 fallback（0.06–0.31 ms 量级）。**4k 阈值悬崖已消除。**
- **复杂页 / 混合批**：manifold（A=85,968，64 页 = 16 单腔 + 48 COMPLEX）：复杂页内 A−1 0.05–0.31 ms（vis=4 早停）；切断整 3×3 截面强制全群 flood **15.6–31.3 ms**（85,959 cells / 64 页 / 48 复杂页逐格）；`archive_stress` MULTI 0.11–0.32 ms（vis=3,148 首次 / 2,119 后续、4 页、bulk 2）、COMPLEX 0.02–0.31 ms（vis=6）、混合批 2.69 ms；全部 verify/oracle 一致。
- **A+ 快路径**：所有 A+ 批（修壳、256 格恢复、门开、整墙恢复、增量建房）均 `floodRuns=0, pagesRebuilt=0, splits=0`；增量建房 32³ 103 批 p50 0.456 ms / p95 1.426 ms（合计 65.4 ms），64³ 373 批 p50 0.484 ms / p95 2.769 ms（合计 330.1 ms）。
- **正确性**：94 个 check 行全部 `verifyOk=true`；82 个 oracle 对拍（另 12 个中间态 `oracle=skipped`，仅 verify+size）；94/94 组大小匹配；0 `CHECK_FAIL`；同快照 engine `mvn -o -pl starbeam-engine -am test` 93 tests 全绿。最终 clean build `mvn -o -q clean package`（13:46 左右）通过；全仓 **135 tests** 全绿（core 9 + reference 12 + engine 93 + paper 21）。
- **实机 smoke（[REPORT.md](../benchmark-suite/results/v1.1/live-smoke/REPORT.md)）**：最终 jar（`dist/Starbeam-1.1.jar`，13:40:34 构建，SHA256 `846359A1…B929`）`selftest` **PASS 8/8**（含 S1 open/cleanup）、`auditdeep` OK/MATCH；`runtime pause` + `notify`：无 watchdog/无递归，`deferredTicks` 5→14→22→36（backoff），resume 后 pending=0、`coalescedSubmits=1`、A=24 OPEN → 补回 27 SEALED、auditdeep MATCH；`box10` DONE。较早 13:06 jar 的 SBBench：**shell200 在 1.1 / 2GB 下成功**（1.0 超时 UNAVAILABLE；baseline wait 22.9 s，整几何 66 s wall，clear 批约 38.8 s，工作集约 1.88 GB）；shell128 基线 total 5002 vs 9089 ms（−45%）、shell64 689 vs 848 ms（−19%）；小形状与 1.0 持平（tick 调度/预热主导）；archive v2 save/check/load 与 SBM save/verify PASS。**未验证/限制**：shell200 未在最终 jar 重跑；archive 冷重启未测；live 中没有 v1 档可测拒绝；SBBench 实机数字是 tick 墙钟，不与引擎探针混用。
- **读法 / 局限**：PERF.md 为单次全量运行、共享机器、n=1–7；与 1.0 非同条件；`verify`/`oracle`/`boundaryOf` 为诊断而非生产路径；`PERF.md` 的 1.1 数字全部来自最终 `8234971C…` 快照。**剩余限制**：真分裂重标 O(|G|)（整墙 0.60–0.83 s、关门 0.22–0.26 s）、batch256 repair 约 21 ms、`boundaryOf` 诊断 0.24–0.27 s、B 为惰性精确而非 PENDING、9–16 阈值可调未开、auto-resync 未加。详见 PERF.md §8/§9 与 REPORT.md §7。

### 几何探针（baseline 统计，不是引擎性能）

[PAGE_TOPOLOGY.md](../benchmark-suite/results/v1.1/PAGE_TOPOLOGY.md)（`benchmark-suite` 同级工作区，2026-12-21；17 官方 + 4 合成几何，3,352 页）：

- 官方 17 几何：非空页 3,137 个，**单腔 3,136 个（99.968% 页；99.994% A 格）**；其中 full 1,702、single-partial 1,434；dumbbell 唯一 1 个 2 分量页（611 格，占其 A 的 34.25%）。**部分/边缘页贡献 30.73% 的 A 格** → 单腔优化必须包含 partial 页。
- **dumbbell 反例**：页级 BFS 会把远端房吞进来（1,784 格），分量级 BFS 只访问 2 节点/892 格（真实源群）→ 2..8 分量页必须走分量图。
- **压缩比**：shell200 A=7,762,392 → 分量图 2,197 节点 / 6,084 边（约 3,533×）；shell128 729/1,944；shell64 125/300；dumbbell 4 节点/2 边；manifold 448 节点/456 边。
- **合成压力**：3×3 管每页 9 分量（64 页全 complex）；1×1 管每页 16；薄壁微房间每页 64 群（单页 64 群；页级 BFS 错 64×）；这些是复杂页/跳过路径的边界用例，说明跳过/复杂后**必须逐格或群内 BFS**，不能用页级节点。

### 1.0 历史数据（树实现，已由 1.1 取代；仅作对比 baseline）

- **ShapeBench（1.0，19 形状 + 并群）**：约 9.8 万次逐格编辑，整轮 41.5 s，全部 `verify=OK`、`fallback=0`；build p50 0.010–0.051 ms/块、p95 0.024–0.179 ms；truncate p50 0.081–0.322 ms/块；delete p50 0.089–0.322 ms/块；并群 9 格 0.61 ms（群 2→1）。详见 [SHAPE_BENCH.md](SHAPE_BENCH.md)（1.0 历史）。
- **EngineBench（1.0，200³ 壳）**：baseline 821 ms；单格编辑 0.25–0.49 ms；整面破壳 377 ms 冷 / 158 ms 热；操作后 heap 约 232 MB。
- **玻璃房实机（1.0，Jupiter）**：放置 engine p50 0.067 / p95 0.306 / p99 0.607 / max 1.920 ms；全部迁移批次 engine p50 0.085 / p95 0.372 / p99 0.766 / max 5.682 ms；主线程 sync p50 0.333 / p95 0.606 ms；26 次内饰替换 `same-class`（engine=0）；无 fallback。审计：1,693 块玻璃、物理封闭内部 2,227 格全部在 A 中、幽灵空气 0、16 格 OPEN A。详见 [GLASS_HOUSE_AUDIT.md](GLASS_HOUSE_AUDIT.md)（1.0 历史）。
- 1.0 的 i5-1340P 测试环境与原始数据见 [benchmarks/](benchmarks/README.md)（标注为 1.0）；1.1 的原始数据在 `benchmark-suite/results/v1.1/perf.csv` 与 `live-smoke/`（仓库外同级工作区）。

---

## 与太空模组的气密与氧气算法对比

依据：[docs/space-mod-algorithm-audit.md](docs/space-mod-algorithm-audit.md)（对 Galacticraft GTNH、Ad Astra、Create: Northstar Redux 与 Starbeam 1.0 的源码/架构静态审计；1.1 只替换引擎内部组织方式，不改变 A/B/SEALED 语义）。该审计没有在同一服务器内运行模组对比基准，模组侧的数字来自源码中的上限与设计，不是同条件实测速度比。

### 问题定义

| | 太空模组 | Starbeam |
|---|---|---|
| 核心问题 | 从制氧机/排气口出发，哪些可呼吸格能被灌到氧气 | 在整域地图里，任意位置属于哪个密封群，该群是否严密 |
| 触发 | 机器周期重扫或分 tick 重扫房间 | 事件驱动增量维护；worker 发布新 revision；积压时合并 pending、最终世界一次 diff |
| 范围上限 | Ad Astra 默认 6,000 格；Northstar 16×RPM、移动装置 4,096；Galacticraft 约 1,250 次检查/轮 | 每区域每轴 16–1024；可多区域/多岛；一个区域可含多个群和数百万 A 格 |
| 几何 | 按方块面/碰撞形状；半砖、楼梯、门、栅栏、树叶、模组标签可逐面判定 | 整格二值 `PASSABLE` / `BARRIER`；六向星封 + 群边界 |
| 玩法 | 氧气生产/消耗、温度、重力、宇航服、破封气流等一体化 | 只做密封几何与索引/API；不产氧、不耗氧 |

### 三个模组的源码要点

| 项目 | 做法 | 特点 |
|---|---|---|
| Galacticraft (GTNH) `ThreadFindSeal` | sealer 冷却后从排气口逐层 BFS；单 sealer 约 1,250 次检查预算，遇到同空间 sealer 合并预算；密封后把空气替换为可呼吸方块 | 按面判断精细；成熟太空玩法；每次重查重新遍历；没有全局索引；`Thread` 类名当前是同步 `check()` |
| Ad Astra `FloodFill3D` | 每 100 tick（5 s）从机器洪泛，`maxDistributionBlocks=6000`；写入 `PlanetHandler` 的 `HashMap<BlockPos, PlanetData>` 与 `lastDistributedBlocks` | 简单、周期重扫天然看到最新世界；按当前源码即使达到上限也调用 `setOxygen(true)`，得到的是可达服务体积而非严格 SEALED 证明；每格多个对象 |
| Create: Northstar Redux `ProgressiveBlockSealer` | 每 tick 分片 BFS（默认 128 格/tick，上限 4,096/tick），记录父指针画漏气路径；`hasLeak = !queue.isEmpty() \|\| visited.size() > max`；成功后保存 `sealedBlocks`；支持 Create 移动 contraption | 严格“完整遍历且不超上限才算密封”；时间平滑；活动装置支持；每个 sealer 各存一份 sealed，多 sealer/大区域会重复扫描与存储 |

### Starbeam 在哪些方面有优势

- **增量维护替代周期全量 BFS**：单格编辑只处理受影响的候选与局部分量/洪水；1.0 实机玻璃房逐次 engine p50 0.067 ms（1.0 历史），1.1 用无树页拓扑/洪水进一步去掉假分裂与根重建。模组在下一次周期里重扫服务体积。
- **全区域、任意位置、多群**：不依赖制氧机；同一区域可有任意多个互不相连的房间/管道/夹层；`groups()` 列出全部群。模组通常需要机器，且每个机器只覆盖自己的服务体积。
- **大体积**：200³ 壳 A=7.76M，1.1 无树分量图仅 2,197 节点/6,084 边；1.1 面心影子列失封中位 **2.68 ms**（稳态 1.41–3.60 ms；1.0 为 136–167 ms，约 50–62× 低），真墙分裂 0.60–0.83 s，整墙恢复 86 ms（见 [PERF.md](../benchmark-suite/results/v1.1/PERF.md)）；模组侧服务体积上限通常在千格级。
- **及时性与明确状态**：revision/epoch freshness gate；`PENDING` 明确表示未追上最新改动；积压时合并到最终状态，不会用陈旧星图做 diff 丢掉先放后破。模组在周期内改洞时，结果可能滞后一个刷新周期。
- **可编程与可扩展**：Paper 插件 API、多区域、归档、接管 oracle、可视化、审计与逐次追踪；不局限于氧气机器。
- **空闲成本**：没有改动时不做周期扫描。

### Starbeam 没有做到、或不如模组的地方

- **几何精度**：Starbeam 一格一个 `PASSABLE`/`BARRIER`，不能按面区分半砖、楼梯、门、栅栏、树叶或模组方块；模组可以逐面判断。这是最明确的功能差异。
- **玩法语义**：不提供氧气、温度、重力、压力、宇航服、耗氧、破封气流等；这些需要其他玩法插件或基于 Starbeam API 实现。
- **事件覆盖依赖**：模组周期全扫天然看到最新世界；Starbeam 需要 Bukkit 事件、CoreProtect 或 `notifyBlockChanged(s)`。绕过所有通知的修改会在重扫/加载时才被看见。
- **冷启动**：首次加载区域需要完整世界扫描（1.0 实测 192×256×192 为 8.5–10.7 s）；大区域可能触发 Paper Watchdog。`.sbm` warm-load 与懒加载/卸载可以缓解，但冷启动仍比模组重。
- **内存**：Starbeam 用常驻内存换取更新速度；小房间/少量机器时模组更省。1.0 200³ 壳操作后约 232 MB（GC 后）；1.1 200³ 壳基线后 `System.gc()` 约 **179 MB**（含 AIndex+成员+页拓扑；数量级，非 footprint）；1024³ 稠密页的理论上限约 9 GiB，不能保证任意 1024³ 高密度形状都在 2 GB heap 内运行。实机 1.1 的 200³ shell 在 2 GB 服务器 heap 下完成（工作集约 1.88 GB），1.0 在该配置超时。
- **平台与活动结构**：Paper 插件，不是 Forge/NeoForge 模组；面向固定世界坐标区域，不跟随 Create 移动 contraption。
- **星封与物理封闭的语义差异**：星封按六向视线定义，不保证 flood fill 封闭；可能出现在 A 中但 flood 可通外部的 OPEN 格（1.0 玻璃房审计有 16 格）。需要严格物理封闭时，可结合 `/starbeam glass` 的 flood 审计。

因此，Starbeam 与太空模组并不是同一职责的替代关系：模组通常解决带机器、带玩法上限的局部氧气服务；Starbeam 解决整片区域的实时增量密封索引与可编程查询。它在持续编辑的大空间、多房间、多岛和 API 场景中提供不同的能力；在逐面几何、氧气玩法、零冷启动与整合包平台方面，模组方案更直接。

---

## Paper 生态中的互补玩法

下表区分“代码中已实现的内置集成”和“通过 API 可以衔接的玩法”。除 BentoBox 与 CoreProtect 外，其余插件不是 Starbeam 的依赖，也没有随仓库分发。

| 插件 / 玩法 | 关系 | 衔接方式 |
|---|---|---|
| **BentoBox + BSkyBlock / AcidIsland** | 内置可选集成 | `regions.mode: islands` 自动为存活岛建独立星图，监听岛屿创建/重置/范围变化/删除；按保护范围和不重叠规则校验布局；支持 `preload-owners`。BentoBox 的 Level、Challenges、Bank、Upgrades、Greenhouses 等 addon 可与气密判定组合成玩法。 |
| **CoreProtect (CE)** | 内置可选集成 | 使用 `CoreProtectPreLogEvent` 作为补充触发源：异步事件只提供坐标，下一 tick 读取真实世界同步，与 Bukkit 事件幂等。 |
| **FastAsyncWorldEdit / WorldEdit** | API 层 | 批量粘贴/替换/删除后，调用 `notifyBlocksChanged(受影响坐标)`；大批量操作可分批通知或触发重扫。 |
| **Oxygen System / Cosmonautics 等太空玩法** | API 层 | 由这类插件处理氧气生产、储量、消耗、温度、重力与破封伤害；用 `query`/`awaitCurrent` 判断舱室是否气密，用 `groups()` 按舱室计费或分配氧气。 |
| **AirRide（同作者）** | 作者自有插件，未捆绑 | 可调用 `StarbeamAPI` 查询所在舱室气密性；Starbeam 的 `/starbeam viz` 使用与 AirRide 玻璃回弹相同的稳定 `END_ROD` 单点粒子。 |
| **PlaceholderAPI** | API 层 | 可基于 `StarbeamAPI` 编写 expansion，把气密状态、群大小、区域状态暴露给计分板/Tab/聊天；核心未内置该 expansion。 |
| **LuckPerms / Vault** | 权限/经济 | 以 `query`/`awaitCurrent` 作为权限、通行或扣费条件；`starbeam.admin` 控制管理命令。 |
| **Towny / GriefPrevention / Lands / Residence** | API 层 | 这些插件管理领地/区域；Starbeam 的区域是纯世界坐标盒，可通过 `regions.list` 或外部插件按领地边界创建/加载/卸载星图。当前自动绑定只针对 BentoBox。 |
| **Slimefun / 家具与装饰类插件** | 接管模式 / 策略 | 这类插件大量使用“固体但应可通行”的内饰与机器方块；可用 `barrier-list` 精确列出外壳材料，或用 `BlockStateOracle` 决定外壳与内饰，内饰替换不产生引擎更新。 |
| **Chunky / spark** | 运维 | 大区域首次扫描依赖 chunk 加载；Chunky 可用于预生成/常住 chunk；spark 可 profile 主线程与 worker，配合 `/starbeam perf` 的逐次数据定位慢点。 |
| **EssentialsX** | 基础管理 | 传送/家/出生点/权限；与 Starbeam 无硬耦合，可组合气密基地传送门或安全区玩法。 |

---

## 不同结构的特点与判定难点

下表列出不同气密性结构在 **1.1** 中的主要难点、已采取的处理与性能证据。1.0 时代的详细形状数据见 [SHAPE_BENCH.md](SHAPE_BENCH.md)（历史）；1.1 的探针见 [PAGE_TOPOLOGY.md](../benchmark-suite/results/v1.1/PAGE_TOPOLOGY.md)；1.1 最终实测见 [PERF.md](../benchmark-suite/results/v1.1/PERF.md)。

| 结构特点 | 判定难点 | 1.1 处理与证据 |
|---|---|---|
| 曲面/异形大空间（球、椭球、卵、岛、多面体） | 边界页 A 稀疏；破壳后 16³ 页内可能分成多个局部分量 | 页内拓扑按需重建；单腔页整分量入桶；2..8 分量页走分量图；≥9 退化逐格。官方 17 几何探针：单腔 99.968% 页、99.994% A；partial 页 30.73% A 贡献 |
| 巨型整壳（200³，A=7.76M） | 大面积失封/分裂时不能整群逐格重扫 | 无树；200³ 壳分量图 2,197 节点/6,084 边（约 3,533× 压缩）；198 格影子列失封中位 **2.68 ms**（稳态 1.41–3.60；1.0 136–167 ms），保持 1 群（vis=45,299 cells / 13 页重建）；真墙分裂 **0.60–0.83 s**（中位 0.71 s）；整墙恢复 **86 ms**（原 6.4–6.8 s，约 60–100× 低）。**剩余大项是真分裂的 O(\|G\|) 重标/flood 与约 0.4–0.56 s 的 placement 候选扫描** |
| 大群持续增长（玻璃房 A≈2,280） | 封顶、接入新 A 会并群；A 增长后计算量上升 | A+ 走新格连通块 + 邻接旧群并查集合并，按小并大搬成员；纯 opening 大 batch 走 `purePassableBatch` 快路径；只标脏页、不重建拓扑；增量建房 64³ 373 批 p50 0.484 ms / p95 2.769 ms；1 格门桥接两 3.9M 群 34–60 ms；1.0 历史：A>2000 时 engine p95 0.767 ms |
| 大量小群与碎片化（花峰值 110 群、哑铃 64、管道 66） | 逐格封顶频繁建群/并群；小于 512 A 的群若维护拓扑可能不划算 | 群级 tiny 阈值 `TINY_GROUP_CELLS=512`（`-Dstarbeam.engine.tinyGroupCells` 可覆盖）：`<512` 的群走群内逐格 BFS；**不能退回页级节点**（thinwall 单页 64 群会错 64×）；TINY 从 4096 降到 512 后 box16 A−1 为 **0.033–0.061 ms**（原 4.89–6.23）、box10 0.020–0.040、net4 0.026–0.112；dumbbell 走 MULTI 分量图（`fallback=0, bulk=4`）；pipegrid 走 COMPLEX 页（截面切断 1.303 ms）。**4k 阈值悬崖已消除**；仅 thinwall 27 等 `<512` 群仍逐格（0.06–0.31 ms） |
| 薄壳、弯曲通道、多腔室（管道网格、蛇形管、花、双房） | 星封为六向视线，弯曲路径可能绕出；管道屏障间会自然围出额外小气穴；OPEN 与 SEALED 群混杂 | 以群边界判定 SEALED/OPEN；`groups()` 列出全部群；`/starbeam glass` 做独立 flood 审计。dumbbell 的 2 分量页（611 格）与合成管网（每页 9/16/64 分量）说明 2..8 分量必须走分量图；跳过/复杂必须逐格 |
| 开放/半开放结构；星封与物理封闭差异 | 六向星封不保证 flood 封闭；1.0 Jupiter 玻璃房审计发现 16 格 A 属于 OPEN 群、不在物理封闭内部；整格模型无法表达半砖等逐面规则 | `/starbeam glass` 报告物理内部、幽灵空气与 A-not-enclosed；`/starbeam viz ghost` 用红点标幽灵空气；OPEN A 仍显示白点。逐面几何需要外部玩法层配合 |
| 冷启动/大区域 | 基线扫描在主线程加载 chunk 并遍历区域；1.0 实测 192×256×192 冷扫 8.5–10.7 s；800×256×800 曾触发 Watchdog 终止 | `preload:false`、`preload-owners`、区域可缩小、`.sbm` warm-load（1.0 实测 256³/A=2666 恢复约 27 ms）、卸载释放内存；1.1 未改基线扫描模型 |
| 内存与 1024³ 上限 | 1024³ 稠密页理论约 9 GiB；1.1 另需页拓扑（`labels`+`cells`） | 16³ 页局部稠密/稀疏（少于 24 A 用 hash）；页拓扑懒构建、`COMPLEX` 不存标签/格列表；200³ 壳 1.1 基线后 `System.gc()` 约 **179 MB**（含 AIndex+成员+页拓扑；数量级）；区域可收缩、卸载释放 |
| 主线程同步 | 事件分类、读取世界、与 map 比较、提交与日志都在主线程；积压时旧 diff 可能丢先放后破 | 候选剪枝；同类替换零提交；1.1 `SyncCoalescer` + `FlushPolicy`（≥1 tick 退避 1→2→5→10）只在区域 quiescent 时 diff，积压时保留 pending、同坐标合并，恢复后一次最终 diff；实机 pause+notify 无 watchdog/递归（`deferredTicks` 5→14→22→36）；1.0 glass house sync p95 0.606 ms（历史） |
| 事件覆盖与一致性 | 依赖 Bukkit 事件、CoreProtect 或通知；FAWE/异步/直接改文件可能绕过；多格事件与重复事件 | `notifyBlockChanged(s)` 幂等；事件下一 tick 读取真实世界比较；UNLOADED 跳过并在加载时扫描；接管模式要求 fresh world scan；积压期间不做陈旧 diff（避免 ABA） |
| 存档兼容 | 1.0 群存档 v1 保存 `(坐标, armDir)` + 根/锚/树；1.1 无树 | 1.1 只读 `#STARBEAM-GROUP-ARCHIVE v2`；v1 被明确拒绝；`.sbm` 可加载并从 A 重建群/页拓扑；可选离线迁移见 docs/11 §4 |

这些问题中，A+ 候选扫描、tiny 阈值与 shell128 回退已在本轮解决；**剩余主要方向**是真分裂的 O(|G|) 重标/flood 与整墙 placement 候选扫描（0.60–0.83 s）、200³ 基线波动复测、控制页拓扑内存、评估复杂页阈值（9–16 分量），以及更精细的逐面几何（详见 [PERF.md](../benchmark-suite/results/v1.1/PERF.md) §8）。

---

## 当前限制与没有覆盖的地方

- 方块模型是整格二值；不区分半砖、楼梯、门、栅栏、树叶或模组方块的逐面密封。
- 不提供氧气、温度、重力、压力、宇航服、耗氧、破封气流等玩法；这些需要其他插件实现。
- 不跟随 Create 等模组的移动 contraption；区域固定在世界坐标。
- 需要事件/通知覆盖；绕过所有通道的方块改动不会被实时感知。积压/合并窗口内，查询仍以最新已发布 revision 为准；`PENDING` 只反映已接受但未落定的变更（`STALE_REVISION` 等）。
- 冷启动在主线程同步扫描；大区域会带来明显的启动停顿，并可能触发 Paper Watchdog 告警（1.1 未改基线扫描模型）。
- 1024³ 是单图尺寸上限；稠密页理论内存约 9 GiB，1.1 页拓扑还增加 `labels`+`cells`，实际可承载的 A 密度受 JVM heap 与形状影响。
- 每区域只有一个写者 worker；多区域可以并行，单区域内部串行。
- 跨区域边界的连通空间不会合并到同一群。
- **1.1 剩余性能限制**（最终实测见 [PERF.md](../benchmark-suite/results/v1.1/PERF.md)）：真分裂重标是 O(|G|)（整墙 0.60–0.83 s、单格关门 0.22–0.26 s；约 1.3–1.8× 一次全量重建）、batch256 repair 约 21 ms、`boundaryOf` 诊断 0.24–0.27 s；B 为惰性精确而非 PENDING 状态；9–16 阈值可调未开；auto-resync 未加；200³ 基线本次波动 517–708 ms（仍快于 1.0 参考，建议干净进程复测）。`PERF.md` 是单次全量运行（共享机器、n=1–7）、与 1.0 非同条件 A/B。
- **1.1 实机验证范围**：最终 jar 通过 `selftest` 8/8、`auditdeep` OK/MATCH、pause+notify 合并/ABA（无 watchdog）、`box10`；较早 13:06 jar 完成 shell200（2 GB）/shell128/shell64 实机与 archive v2/SBM 流程。**未验证**：shell200 未在最终 jar 重跑；archive 冷重启未测；live 中无 v1 档可测拒绝；`archiveload` 为进程内加载。详见 [REPORT.md](../benchmark-suite/results/v1.1/live-smoke/REPORT.md) §7。
- **1.1 尚未覆盖的常规项**：Jupiter 上当前 1.0 玻璃房/按岛/接管/多语言流程未在最终 1.1 jar 全量复跑（1.0 记录见 [GLASS_HOUSE_AUDIT.md](GLASS_HOUSE_AUDIT.md) 历史）；v1→v2 离线迁移工具未实现；`TOPOLOGY_PENDING`/`BOUNDARY_PENDING` 未启用。
- **1.1 尚未完成 Jupiter 实机全量验收**（`selftest`/`auditdeep`/`archive v2` 实机流程/多区域/接管/多语言需在 1.1 构建上复跑；1.0 记录见历史报告）。
- **存档不兼容**：1.0 群存档 v1 不能在 1.1 加载；`.sbm` 兼容；离线 v1→v2 迁移工具未实现（可从 `.sbm`/世界重建）。`groups` 变更导致 1.0 的群 id 不保证延续。
- `PENDING` 原因名仍为既有集合（`STALE_REVISION` 等）；`TOPOLOGY_PENDING`/`BOUNDARY_PENDING` 只是设计中的可选细化，当前未启用。插件 pending（尚未提交的世界改动）不在 accepted revision 内；查询按已发布 revision 返回（1.0 契约）。
- 复杂页阈值当前固定为 `k≥9`（`MAX_MULTI_COMPONENTS=8`）；`9–16` 分量页（如 3×3 管网）会退化为逐格，可能失去图压缩；阈值/滞回按实测后置。
- `selftest` 依赖测试区基线为 0；在有 A 群的区域或测试区不在已加载区域时不适用。
- 接管模式下 `sbm-load` 与 `archiveload` 被禁用，需要 fresh world scan；这是策略与归档绑定的结果。
- `starbeam-core`/`starbeam-seal`/`starbeam-reference` 仍为早期契约/参考实现（legacy 21 测试）；1.1 引擎在 `starbeam-engine`。

---

## 仓库结构、构建与测试

```text
starbeam/
├── README.md / README.en.md                       # 简体中文 / English
├── GUIDE.md / MAINTAINING.md / CHANGELOG.md / IMPLEMENTATION.md
├── GLASS_HOUSE_AUDIT.md / SHAPE_BENCH.md          # 1.0 实测与审计报告（历史）
├── LICENSE / THIRD_PARTY_NOTICES.md
├── benchmarks/                                    # 1.0 原始数据与复现说明；1.1 数据见同级 benchmark-suite/results/v1.1
├── dist/Starbeam-1.1.jar + Starbeam-1.0.jar(历史) + SHA256SUMS.txt  # 1.1 发布 jar（379,063 B；SHA256 846359A1…B929）
├── docs/                                          # 设计/ADR：10 (1.1 架构)、11 (迁移/计划)、ADR-010；00–07 为 1.0 时代历史
├── tools/rcon.py                                  # 本地 RCON 工具（凭据仅从环境变量读取）
├── starbeam-engine/                               # 纯 Java 17 引擎（1.1 无树页拓扑/洪水、archive、runtime、bench）
├── starbeam-paper/                                # Paper 插件：区域/事件/API/可视化/审计/追踪/i18n/SyncCoalescer
├── starbeam-core/ starbeam-seal/ starbeam-reference/   # 早期契约与参考实现（legacy）
└── pom.xml
```

```bash
# 需要 JDK 17 与 Maven；首次构建会从公开仓库下载依赖
mvn -o test                                    # 135 tests: core 9 + reference 12 + engine 93 + paper 21
mvn -o -q clean package                        # clean build；-> dist/Starbeam-1.1.jar（与发布 jar 同源；构建时间戳可能造成 hash 不同）
```

- **当前版本 1.1**（2026-12-21；`plugin.yml` 与全部 pom 模块 = 1.1；`dist/Starbeam-1.1.jar` 379,063 B，SHA256 `846359a1c0918cf4ee2d899b99d0c861f2890c0c4e469670031b53860449b929`；`dist/Starbeam-1.0.jar` 保留为历史 1.0；`SHA256SUMS.txt` 已含二者）。
- 设计/迁移/实测登记：[docs/10](docs/10-v1.1-architecture.md)、[ADR-010](docs/adr/ADR-010-tree-free-flood-v1.1.md)、[docs/11](docs/11-v1.1-migration-and-plan.md)；1.1 引擎实测 [PERF.md](../benchmark-suite/results/v1.1/PERF.md)、实机 [REPORT.md](../benchmark-suite/results/v1.1/live-smoke/REPORT.md)、几何 [PAGE_TOPOLOGY.md](../benchmark-suite/results/v1.1/PAGE_TOPOLOGY.md)（同级 `benchmark-suite/`，仓库外）。
- 发布与版本流程见 [MAINTAINING.md](MAINTAINING.md)；变更记录见 [CHANGELOG.md](CHANGELOG.md)。
- 贡献指南 [CONTRIBUTING.md](CONTRIBUTING.md)；安全问题 [SECURITY.md](SECURITY.md)。
- CI：`.github/workflows/ci.yml` 在 push/PR 上运行 `mvn -B test`，并上传构建出的插件 jar。

独立基准（Windows classpath 用 `;`，Linux/macOS 用 `:`）：

```bash
java -Xmx2G -cp 'starbeam-engine/target/classes:starbeam-core/target/classes' dev.starbeam.engine.bench.EngineBench 200 3
java -Xmx3G -cp 'starbeam-engine/target/classes:starbeam-core/target/classes' dev.starbeam.engine.bench.ShapeBench benchmarks/shape-bench.csv
```

1.1 的 `EngineBench` 输出已含 `splitAttempts/splits/merges/floodRuns/floodVisitedCells/floodVisitedPages/floodBulkComponents/pagesRebuilt/bDirtyGroups` 等指标；`ShapeBench` 仍为 19 形状 + 并群逐格流程（1.1 代码可复跑；仓库中 `benchmarks/shape-bench.*` 仍是 1.0 数据）。

---

## 许可与第三方声明

- Starbeam 源码与文档采用 **GNU GPL v3.0 or later**（`GPL-3.0-or-later`）；见 [LICENSE](LICENSE)。Copyright (C) 2026 Tenfrend_b and Starbeam contributors。
- 选择该许可的背景：Paper / Paper API 为 GPL-3.0；CoreProtect 为 Artistic-2.0，BentoBox 为 EPL-2.0。后两者以编译期 `provided`、不打包、不修改的方式可选集成，符合 GPL-3.0-or-later 的使用方式。
- 仓库不包含第三方 jar。Maven 从 [PaperMC](https://repo.papermc.io/repository/maven-public/)、[CodeMC BentoBox](https://repo.codemc.io/repository/bentoboxworld/) 与 [PlayPro CoreProtect](https://maven.playpro.com) 解析依赖。
- 完整的第三方组件、许可证链接、AirRide 粒子约定与太空模组审计引用见 [THIRD_PARTY_NOTICES.md](THIRD_PARTY_NOTICES.md)。BentoBox、BSkyBlock、CoreProtect、Paper、FAWE、WorldEdit、PlaceholderAPI、LuckPerms、Vault、EssentialsX、Chunky、spark、Oxygen System、Cosmonautics、Towny、GriefPrevention、Lands、Residence、Slimefun、AirRide 等名称属于各自作者或项目；Starbeam 与它们没有隶属或背书关系。
- 太空模组对比基于各项目公开源码的静态审计；未复制或再许可其代码。固定 commit 与源码引用见 [docs/space-mod-algorithm-audit.md](docs/space-mod-algorithm-audit.md)。

---

## 反馈与交流

- 使用中遇到的问题、可复现的配置与日志、文档修正或代码改动，可以通过 Issue 或 Pull Request 提出；提交前请阅读 [CONTRIBUTING.md](CONTRIBUTING.md)。
- 安全相关问题请按 [SECURITY.md](SECURITY.md) 私下报告，不要公开包含利用细节的 Issue。
- 项目作者：Tenfrend_b。当前版本 **1.1**（2026-12-21）。
