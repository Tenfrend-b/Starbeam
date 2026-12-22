**简体中文** | [English](README.en.md)

# Starbeam / 星芒气密引擎

[![License: GPL v3](https://img.shields.io/badge/License-GPLv3-blue.svg)](LICENSE)
[![Paper](https://img.shields.io/badge/Paper-1.20.1-2b6cb0.svg)](https://papermc.io/)
[![Java](https://img.shields.io/badge/Java-17-orange.svg)](https://adoptium.net/)
[![Version](https://img.shields.io/badge/version-1.1-2f855a.svg)](CHANGELOG.zh-CN.md)

**面向超大跨度气密结构的实时维护与判定引擎**

---

Starbeam 是面向 Minecraft 生态的**超大跨度气密结构**实时维护与判定引擎，以 Paper 为主要目标平台：用**驻留星图 + 动态空气群**，以单格增量更新维护整片世界区域，回答**任意坐标的空气是否完全密封**，并为其他插件提供查询、区域管理、接管分类、可视化、审计与性能追踪能力。它同时追求大跨度与高性能：一个边长 200 格的正立方体空壳有 7,762,392 格密封空气，只需要 2,197 个 16³ 页与 2,197 个页内局部块来维护。

**玩家对气密建筑的局部单格操作，会在引擎侧以毫秒到亚毫秒级完成增量解析。** 放置或破坏一格方块后，事件桥在下一 tick 将变化同步给增量引擎；引擎只更新受影响的页内 ownership block 与群，重算相关群的成员、开放边界判定与 `SEALED` / `OPEN` 状态，而无需等待全量重扫。`shell200` 纯引擎探针中，室内单格放置/拆除的 p50 为 0.043 / 0.011 ms，门洞关闭引起大群分裂的 p50 为 2.85 ms（n=9，p95 3.57 ms；重复压力 10 次为 1.35 ms）。以上为引擎处理时间，不含服务器 tick 调度、事件桥合并与网络；真分裂、大合并和批量操作的成本见下文。查询通过 revision/epoch 新鲜度门读取最新已发布结果；尚未追上时明确返回 `PENDING`，不会把过期的状态当作 `SEALED`。

它面向的问题是“**这片区域里，哪些空气属于哪个密封群，这个群现在是否严密**”。建筑可以逐格建造、开窗、炸洞、拆墙、替换内饰；Starbeam 持续维护这份索引，并给出带新鲜度语义的答案。

Starbeam 的核心思路是**维护一个气密性结构**：先找出可能成为气密结构的区域，再在这些区域上做气密性验证与长期维护，把判定成本分摊到每一次对结构的修改上，让上一次计算的结果被后续操作复用与继承。当前 1.1 的引擎以 16³ 页、页内局部块与块图洪水维护群，单格非分裂删除先走快速判定，密封空气的新增与合并按页内块增量更新；开放边界按需计算，较重计算由每区域单写者 worker 执行，事件桥在积压时合并位置、恢复后提交一次最终 diff。

## 目录

- [工作原理](#工作原理)
- [适用场景：星图大部分为空的世界](#适用场景星图大部分为空的世界)
- [功能](#功能)
- [快速开始](#快速开始)
- [大跨度与高性能实测](#大跨度与高性能实测)
- [与太空模组的气密与氧气算法对比](#与太空模组的气密与氧气算法对比)
- [Paper 生态中的互补玩法](#paper-生态中的互补玩法)
- [不同结构的特点与判定难点](#不同结构的特点与判定难点)
- [当前限制与边界](#当前限制与边界)
- [更新日志](#更新日志)
- [仓库结构、构建与测试](#仓库结构构建与测试)
- [文档地图](#文档地图)
- [许可与第三方声明](#许可与第三方声明)
- [反馈与交流](#反馈与交流)
- [作者的话](#作者的话)
- [鸣谢](#鸣谢)

---

## 工作原理

空岛、太空舱、潜水艇等玩法中，“这间屋子是否密封”是一个持续变化的全局连通性问题：玩家逐格改动方块，每次改动都可能改变一片空气的归属；一个区域里可以有很多互不相连的房间、管道、夹层；服务器需要任意位置、任意时刻的答案。

Starbeam 的核心思路是**维护一个气密性结构**。先找出可能成为气密结构的区域，再在这些区域上做气密性验证与长期维护；判定成本分摊到每一次对结构的修改上，上一次计算的结果被后续操作复用与继承。

### 为什么是大跨度

一个边长 200 格的正立方体空壳有 7,762,392 格密封空气。按 16³ 页组织，它只需要 2,197 个页与 2,197 个页内局部块（每页一个单腔分量）：页内局部连通块作为归属单位，块指向群，群拥有一组块。玩家在室内放一格或拿走一格，单次操作 p50 为 0.043 ms 与 0.011 ms；门洞关闭引起大群分裂，p50 为 2.85 ms。大跨度结构可以常驻内存；非分裂单格编辑只更新局部页与块，真分裂/大合并则重分区受影响页并遍历整群块图。整片区域的答案随 revision 一起发布。

Starbeam 的判定与维护流程：

1. **分类**：每个方块是 `PASSABLE` 或 `BARRIER`。分类由服务器策略决定，也可以由外部 `BlockStateOracle` 接管。
2. **星封、群与边界**：一个可通行格如果在 **±X、±Y、±Z 六个方向**都遇到屏障，称为 **A 格**，也叫**星封空气**。A 格的六邻接连通块组成**群**。与群内任意 A 格面相邻、但自身不在群内的格子，称为这个群的 **B 格**，也就是群的边界格；B 格可能是屏障，也可能是可通行格。群的所有 B 格都是屏障时为 **SEALED**，只要存在一个可通行的 B 格就是 **OPEN**。
3. **16³ 页与 ownership block**：区域切成与星图、`AIndex` 对齐的 16³ 页。每个非空页内的 A 按页内 6 邻接划成 **ownership block**，也就是页内局部连通分量。A 格指向块，块指向群，群拥有块列表；小群少于 512 格时走精确逐格 BFS。
4. **A−：大群分裂**：先摘除被删格。单格删除且群非空时，先以 26 邻域的 3×3×3 壳做非分裂见证，也就是**快否定**；见证成立就跳过页重分区与块图 flood。见证失败或删除多格时，只对失去 A 的页做页内重分区，随后从挨着被删格的幸存块出发做**块图 flood**：所有种子在块图上连通即早停；否则按块图连通分量分桶，逐个块重指 owner。系统属性 `-Dstarbeam.engine.fastNegation=false` 可以关闭快否定，默认开启。
5. **A+ 合并与新增**：新 A 格在页内按增量并查集扩展或合并 ownership block，新块建群或并入相邻旧群；群合并只拼接块列表并重指被吸收块的 owner。混合批在同一同步 `apply` 内先处理全部 A−，再处理全部 A+；最终划分等于最终 A 的 6-连通分量，并与逐格 BFS oracle 对拍。
6. **B 惰性精确**：A−、A+ 都不扫描 B、不构造边界。判定由每个 A 格对开放边界的贡献 `c(p)` 与群级 `openValid/openFlag` 缓存给出；`apply` 只使相关缓存失效并返回 `bDirtyGroups`。完整 B 只在 `boundaryOf(g)`、存档或审计时按需物化。
7. **单写者与延迟合并**：每个区域有一个单写者 worker 与有界队列。事件、CoreProtect 和外部通知都走“下一 tick 读取真实世界、与星图比较、只提交分类翻转”的路径。区域处于积压或重建时，事件桥把受影响位置留在 `SyncCoalescer`，同坐标合并；区域恢复 quiescent 后只读一次最终世界并提交一个最终 diff。查询带 revision/epoch 新鲜度检查，`PENDING` 不会被当作 `SEALED`。
8. **区域**：区域是世界坐标盒，X/Y/Z 可独立设置，范围 16–1024。`regions.mode: islands` 时为每个存活的 BentoBox/BSkyBlock 岛建立独立星图；群、worker、归档相互隔离。

---

## 适用场景：星图大部分为空的世界

从星图的角度看，Starbeam 最理想的环境是**区域里绝大部分格子都是 `PASSABLE`，屏障与 A 格都很稀疏**的世界。空岛类世界、在开放空气中搭建的基地或太空舱是最直接的表现形式；一个有稳定地表的世界如果通过 `barrier-list`、`passable-list` 或 `BlockStateOracle` 把地表主要方块归为 `PASSABLE`，星图整体同样处于“大部分为空”的状态，也能获得接近空岛场景的性能。

起决定作用的是**星图自身的分布**：只要大多数方块为 `PASSABLE`、屏障很少，现实中的地表是虚空、水面还是被归为可通行的月面岩土，对算法的局部性前提没有区别。几何探针覆盖官方 17 个基准几何：非空页 3,137 个，其中单腔页 3,136 个，占 99.968% 页、99.994% A 格；1,435 个部分/边缘页中有 1,434 个是单腔页（唯一例外是 dumbbell 的 1 个双分量页，611 个 A 格），它们合计贡献 30.73% 的 A 格。在官方 208³ 摆放的页拓扑探针中，边长 200 格的正立方体空壳把 7,762,392 个 A 格压缩为 2,197 个页级分量节点与 6,084 条页图邻接边（按页对去重；原始跨页 A–A 邻接为 1,411,344 对）。详见 [PAGE_TOPOLOGY.md](benchmark-suite/results/v1.1/PAGE_TOPOLOGY.md)。

如果行星地表上的绝大多数方块被归为 `BARRIER`，或者星图中大片区域是密集屏障与混合页，这套判定仍然可以工作，但性能特征会变化：

- 初始地图不再接近全空，初始扫描要处理大片已有地形、混合页与屏障极值；冷启动、`.sbm` 体积、内存与 chunk 加载成本都会上升；
- 地形可能形成大量预存的屏障与可通行结构、洞穴、凹地与悬垂，A 格、群以及候选射线由地形与建筑共同产生，群数量与缓存失效模式会变化；
- 候选射线剪枝、页级快速路径与局部性假设在密集屏障地形下收益下降；每页局部分量超过 8 个的复杂页会把块图规模推向格数，每次修改的代价更依赖地形预先形成的星封与连通结构；
- 当前项目的数据来自空岛类世界与几何基准，密集屏障地形尚没有独立实测基准。

在密集屏障地形上使用前，先以 `/starbeam perf`、`/starbeam glass` 或等价审计与区域日志测量实际开销，再按需要缩小区域、选择懒加载或预加载策略、预生成 chunk，并通过策略或 oracle 明确地形应被视为屏障还是可通行。

---

## 功能

### 对服务器与玩家

- **超大跨度结构**：区域每轴可设 16–1024；单个群可包含数百万 A 格。边长 200 格的正立方体空壳有 7,762,392 个 A 格，由 16³ 页、ownership block 与块图增量维护；逐格建造、拆改、开洞与整批变化都走同一套维护路径。
- **查询状态**：`SEALED` / `OPEN` / `PENDING` / `UNAVAILABLE`。`PENDING` 表示数据未就绪，不构成安全结论。`PENDING` 是运行时生命周期状态；引擎的 `isOpen` 始终是精确的 SEALED/OPEN。
- **按岛独立星图**：`regions.mode: islands` 自动为每个存活的 BentoBox 岛建立区域；`multi` 与 `regions.list` 可定义显式区域。方块按世界坐标路由；`owner` / `islandId` 只用于绑定、查询和加载策略，算法不读取“是谁改的”。
- **可调大小**：每个区域 X/Y/Z 可独立收缩到 16 的倍数，最大 1024。`auto-size` 按 BentoBox 保护范围扩展，越贴近实际可用区域，扫描与内存开销越小。
- **区域布局校验**：启动以及 BentoBox `CREATED / RESETTED / RANGE_CHANGE` 后校验：每个岛图完整包含保护范围，所有区域两两不重叠。违反时输出 `Starbeam FATAL` 及原因，并关闭服务器。
- **按需加载与卸载**：`preload` 加载全部；`preload-owners` 在 `preload:false` 时按岛主 UUID 预载指定岛；其余保持 UNLOADED，在命令或 API 需要时加载。`unload` 会先保存 `.sbm` 与群存档，再释放 map、engine、群与 worker；UNLOADED 区域跳过事件，下次加载时从真实世界重建。
- **策略模式**：`passable-list` 以空气与 `extra-passable` 为可通行，其余为屏障；`barrier-list` 只在列表内材料是屏障，其余全部可通行，例如 `[GLASS]` 只认整块无色玻璃。
- **同类替换**：PASSABLE→PASSABLE 或 BARRIER→BARRIER 不提交运行时批次，不触发群更新。逐次追踪中记为 `same-class`，引擎耗时为 0。
- **接管模式**：注册 `BlockStateOracle` 后，Starbeam 把事件同步、命令/API 编辑以及全量重扫的每个世界坐标与当前材质交给 oracle，由它返回 `BARRIER` 或 `PASSABLE`。返回相同分类时零引擎更新；注册或注销后已加载区域重扫。
- **延迟合并与一致性**：worker 积压或未就绪时，事件桥把受影响位置保留在 `SyncCoalescer`，同坐标的新事件合并进去；区域恢复 quiescent 后只读一次最终世界并提交一个最终 diff。`runtime.coalesce-window-ms` 默认 250 ms，是软窗口与诊断阈值，不丢位置、不强制陈旧 diff；pending 只在区域卸载或终态失败时丢弃，被拒绝的提交下一 tick 重试。延迟刷新由 `FlushPolicy` 调度，至少延迟 1 tick，并按 1→2→5→10 tick 退避。
- **安全的诊断命令**：`/starbeam status` 与 `/starbeam regions` 在 worker 繁忙时不抢引擎锁，返回快照并延后引擎统计；`/starbeam audit` 与 `auditdeep` 异步执行，不占用主线程。高频监控使用 `/starbeam runtime`。
- **群可视化**：`/starbeam viz [radius] [seconds] [ghost]` 在 A 格**方块中心**生成稳定的白色 `END_ROD` 粒子，每 3 秒刷新一次，只发给附近拥有 `starbeam.admin` 权限的玩家。`ghost` 模式用红色 `REDSTONE` 标出物理封闭但非 A 的幽灵空气。
- **玻璃房审计**：`/starbeam glass [radius]` 用独立 flood fill 计算玻璃包围盒内的物理封闭内部，并逐格与 A 集比较，报告幽灵空气、A 但非物理封闭的格子与样本坐标。
- **逐次性能追踪**：`diagnostics.track-player` 逐次记录目标玩家的放置与拆除，包括主线程 `sync_ms`、worker `engine_ms`、toggles、A、群数、`fastNegated`/`fastNegationMisses`、`owner*` 块重归属计数、`scanNanos`/`mutateNanos`、`splits/merges/floodRuns/floodVisitedCells/pagesRebuilt/bDirtyGroups` 等；提供滚动 p50/p95/p99、慢点告警与 CSV 导出。`/starbeam runtime` 同时显示合并统计。
- **多语言**：`zh-CN`、`zh-TW`、`en` 三份可编辑语言文件；优先级为 `STARBEAM_LANG` 环境变量 > `-Dstarbeam.lang` > config `language`。

### 对插件开发者

- **公共 API**：`StarbeamAPI` 通过 Bukkit ServicesManager 注册，提供 `query/verdict/isSealed/groupAt/groups/regions/regionAt/regionsOwnedBy/loadRegion/unloadRegion/registerBlockStateOracle*/notifyBlockChanged(s)/awaitCurrent/requestResync`。
- **查询数据**：`GroupInfo(regionId, id, verdict, size)`；`SealQueryResult` 提供 `groupsTouching`，表示非 A 可通行格接触的群 id；引擎 `SealQueryResult.Current` 用不透明代表格 `firstCell` 标识群。`PENDING` reason 为既有集合，如 `STALE_REVISION`；`TOPOLOGY_PENDING` 与 `BOUNDARY_PENDING` 是未启用的设计选项。
- **归档**：`.sbm` v2 二进制星图归档与独立群存档 **v2**，格式为 `#STARBEAM-GROUP-ARCHIVE v2`。群存档保存 A 成员、页拓扑记录、规范 `EDGE` 与可选 B 段，绑定 epoch、policy、world、origin 与尺寸；原子写、严格校验、warm-load、关服自动保存，支持可变 X/Y/Z 尺寸。
- **事件输入**：Bukkit 方块事件、CoreProtect pre-log 桥与外部通知；FAWE/WorldEdit、异步批处理或自定义机制修改世界后，可用 `notifyBlockChanged(s)` 提交受影响坐标。
- **共享桥模块**：`starbeam-bridge` 提供 `SyncCoalescer`、`FlushPolicy`、`WorldKey`，由 Paper 插件、无服务端宿主 `starbeam-standalone` 与各平台适配器共用同一份实现。
- **共享服务层与多平台**：`starbeam-platform` 提供多区域与路由、区域配置、完整方块事件桥、接管 oracle、完整命令服务、群存档 v2 与 `.sbm`、审计、逐次性能追踪、i18n、玻璃房审计与可视化数据；Sponge、Fabric、Forge、NeoForge 适配器完整接入，Bukkit 系由 Paper 插件提供同等功能与 API。外部模组/插件通过各平台的 `StarbeamAPI` 或平台 API 注册接管者、查询、通知与接管状态。
- **文档与测试**：架构见 [docs/10](docs/10-v1.1-architecture.md)、[docs/12](docs/12-round2-algorithms.md)、[ADR-010](docs/adr/ADR-010-tree-free-flood-v1.1.md)；使用与集成见 [GUIDE.md](GUIDE.md)；实现记录见 [IMPLEMENTATION.md](IMPLEMENTATION.md)；维护与发版见 [MAINTAINING.md](MAINTAINING.md)。仓库共 **213** 个自动测试。

---

## 快速开始

### 安装

1. 下载 [dist/Starbeam-1.1.jar](dist/Starbeam-1.1.jar)，大小 **422,399 B**，SHA256 `68C26293018AEC5240709F4DAACE26B4DF84FEE5ED94EFACCAA2B2F3D39DFB8D`；也可从 Releases 获取或自行构建。`dist/SHA256SUMS.txt` 列出发布产物。
2. 放入 Paper 1.20.1 服务器的 `plugins/`，删除旧的 `Starbeam-*.jar`，避免同时加载多个版本。
3. 启动一次，生成 `plugins/Starbeam/config.yml` 与 `plugins/Starbeam/lang/{zh-CN,zh-TW,en}.yml`。`runtime.coalesce-window-ms` 默认 250，位于 `config.yml` 的 `runtime:` 段。
4. 用 `/starbeam regions`、`/starbeam at <x y z>`、`/starbeam api` 检查运行状态；完整命令见 [GUIDE.md](GUIDE.md)。

升级前备份 `plugins/Starbeam/starmap/` 与 `plugins/Starbeam/group-archive/`。当前群存档格式为 v2，`.sbm` v2 星图归档保持可加载；旧版群存档 v1 需要从 `.sbm` 或真实世界重建。完整兼容说明见 [GUIDE.md](GUIDE.md)。

### 最小配置示例

空岛、每岛一图、仅整块玻璃是屏障：

```yaml
language: zh-CN
regions:
  mode: islands
  size-x: 256
  size-y: 256
  size-z: 256
  auto-size: true
  preload: false
  preload-owners: []        # 可填岛主 UUID，启动时预加载
runtime:
  coalesce-window-ms: 250   # 软窗口与诊断阈值；不丢 pending、不强制陈旧 diff
policy:
  mode: barrier-list
  barrier-list: [GLASS]
```

### 管理员命令

```text
/starbeam status | groups [limit] | at <x> <y> <z>
/starbeam set <x> <y> <z> <material> | break <x> <y> <z>
/starbeam build <room5|room9|two|s1|clear> | selftest
/starbeam audit | auditdeep | reload
/starbeam runtime [pause|resume]
/starbeam regions | region list|info|load|unload|reload|loadall|unloadall|create|remove ...
/starbeam oracle [status|stats|demo on|demo off|clear]
/starbeam notify <x> <y> <z>
/starbeam perf [report|csv|reset|on|off|track <player>]
/starbeam viz [radius] [seconds] [ghost] | viz stop
/starbeam glass [radius] | glass <x> <y> <z> [radius]
/starbeam save | archivecheck | archiveload | sbm-save | sbm-verify | sbm-load | sbm-info
/starbeam api [x y z] | island | bench [side] [cycles] | help
```

`selftest` 假定测试区位于已加载区域，且开始时测试区 `A=0, groups=0`；在已有玻璃房的区域运行会因初始 A 不为 0 而失败。`status` 与 `regions` 可随时调用；`audit` 与 `auditdeep` 异步返回。`set`、`break`、`build`、`clear` 是管理员测试工具。现场验收可用 `/starbeam glass`、`/starbeam viz`、`/starbeam at` 与 `/starbeam groups`。

### 环境与兼容性

- **主目标平台**：Paper，当前版本 **1.1**；Paper 1.20.1 为主要验证基准，Java 17。
- **Bukkit 系分发**：同一个 Bukkit 系通用 jar 按 MC 版本覆盖 Paper、Spigot、Bukkit、Purpur、Folia；Folia 的 world 读写按坐标路由到 owning region thread，已实机验证完整流程。
- **其他平台分发**：Sponge、Fabric、Forge、NeoForge 提供独立适配器，与 Paper 共用纯 Java 引擎与 `starbeam-platform` 完整服务层，支持多区域、完整命令集、群存档与 `.sbm`、审计、逐次性能追踪、接管模式与可视化；平台差异只在世界读写、事件、调度、命令发送与粒子等宿主层。Paper 生态专属的 BentoBox/CoreProtect/`island` 集成不适用于其他平台。
- **MC 版本**：支持 1.20.1、1.20.4、1.20.6、26.1.x（以 26.1.2 构建）、26.2、26.3；1.21.x 暂不支持。Java 要求：1.20.1/1.20.4 为 17，1.20.6 为 21，26.x 为 25。各平台实际覆盖的版本、对应 jar 与验证范围见 [dist/PLATFORMS.md](dist/PLATFORMS.md)。
- 可选集成：BentoBox/BSkyBlock 按岛绑定，CoreProtect CE 补充事件源；两者以 `provided` 方式编译，不随 jar 分发。
- 归档：群存档 v2 与 `.sbm` v2 为当前格式；旧版 v1 群存档被明确拒绝，需要从 `.sbm` 或真实世界重建，暂无离线 v1→v2 迁移工具。群 id 在变更后重新分配，不保证跨 revision 稳定。
- 区域为轴对齐世界坐标盒；跨区域边界的连通空间不会合并到同一群。
- **实机验证范围**：Paper 1.20.1、Folia 1.20.1、Sponge 1.20.6、Fabric 1.20.1、Forge 1.20.1 与 NeoForge 6 个版本已完成实机验证；其余平台/版本完成编译、单测与结构校验，详见 [dist/PLATFORMS.md](dist/PLATFORMS.md)。

---

## 大跨度与高性能实测

> 最新速查：[ROUND2_PERF_SUMMARY.md](benchmark-suite/results/v1.1/ROUND2_PERF_SUMMARY.md)。完整报告：[ROUND2_BENCH.md](benchmark-suite/results/v1.1/ROUND2_BENCH.md) 与 [SCENARIOS.md](benchmark-suite/results/v1.1/SCENARIOS.md)。能力边界：[DEGRADATION.md](benchmark-suite/results/v1.1/DEGRADATION.md)。算法：[docs/12-round2-algorithms.md](docs/12-round2-algorithms.md)。**数据可靠性审计（数值核对、口径与来源，2026-12-22）：[PERF_DATA_AUDIT.md](benchmark-suite/results/v1.1/PERF_DATA_AUDIT.md)。**

**读数方式**：表中 **p50 / p95 / p99 是单次玩家放置或破坏方块的操作耗时**，单位 ms；**总耗时是 n 次操作累计的流程时间，不是一次卡顿**。逐块流程的每次平均等于总耗时除以 n。整批操作单独标明，一行是一次完整批次的耗时；总耗时对应 n 批或 n 步。以下数据来自最终引擎 `SealEngine.java` SHA256 `31E58568…D206` 的纯 Java 探针，官方 17 形状摆放；`shell200` 是边长 200 格的正立方体空壳，使用 208³ 域、2,197 页与 2,197 个页内局部块（每页一个单腔分量），A=7,762,392，1 群。数据在共享机器上采集，样本数与负载见报告；`verify` 与 oracle 不计入耗时。

### 规模与单次操作

一个边长 200 格的正立方体空壳拥有 7,762,392 个 A 格。Starbeam 用 2,197 个 16³ 页与 2,197 个 ownership block 来维护它：页内局部连通块作为一个归属单位，块指向群，群拥有一组块。玩家在室内的普通单格操作，单次操作 p50 为 0.043 ms 与 0.011 ms；门洞关闭引起大群分裂，单次操作 p50 为 2.85 ms（n=9；重复压力 10 次为 1.35 ms）；单管 3×3 截面整批切断（压力 ×40）p50 为 0.116 ms，`manifold_cut3` 截面处关闭 1×1 门洞 p50 为 0.184 ms。非分裂单格编辑只更新局部页与块；真分裂/大合并会重分区受影响页并遍历整群块图（`shell200` 关门一次约遍历 772 万格、2,197 页），之前计算的结果仍被复用与继承。真分裂时块图 flood 遍历的分裂态 `floodBulkComponents` 为 2,366（2,028 个单腔页 + 169 个双分量页 ×2），这是遍历量，不是基线 ownership block 数。

### 每次玩家操作

下面每行是玩家单次放置或破坏方块的操作耗时；逐块流程的 n 是总步数，p50/p95/p99 是单步耗时，总耗时是整段流程累计。

| 操作 | n | 单次操作 p50 / p95 / p99 | 总耗时 |
|---|---:|---|---:|
| 室内放 1 格方块，A−1 | 3 | **0.043 / 0.085 / 0.085 ms** | 0.146 ms |
| 室内拿走 1 格方块，A+1 | 3 | **0.011 / 0.028 / 0.028 ms** | 0.042 ms |
| 在外壳上挖一个方块 | 3 | **1.61 / 2.45 / 2.45 ms** | 5.55 ms |
| 把挖掉的方块补回 | 3 | **0.198 / 0.214 / 0.214 ms** | 0.60 ms |
| 门洞关闭，1 格 A− 引起大群分裂 | 9 | **2.85 / 3.57 / 3.57 ms** | 23.88 ms |
| 门洞打开，1 格 A+ 引起两个大群合并 | 9 | **0.108 / 1.09 / 1.09 ms** | 1.97 ms |
| 整面隔墙逐块砌，39,204 步 | 39,204 | **0.0259 / 0.0524 / 0.1112 ms** | 1,579 ms |
| 整面隔墙逐块拆，39,204 步 | 39,204 | **0.0079 / 0.0144 / 0.0527 ms** | 526.6 ms |
| 在群中随机放置方块：32³ 方盒 1,500 步 | 1,500 | **0.0036 / 0.0124 / 0.0207 ms** | 7.28 ms |
| 在群中随机放置方块：64³ 空壳 600 步 | 600 | **0.0083 / 0.0168 / 0.0279 ms** | 6.19 ms |
| 逐块外壳搭 `shell64`，23,064 步 | 23,064 | **0.0032 / 0.0232 / 0.0343 ms** | 135.8 ms |
| 逐块外壳拆 `shell64`，23,064 步 | 23,064 | **0.0016 / 0.2267 / 0.3340 ms** | 748.4 ms |

说明：整面隔墙逐块砌/拆的 39,204 步对应边长 200 格的正立方体空壳的一面隔墙；有序砌墙中快否定命中 39,035/39,204，触发 169 次块图 flood。“在群中随机放置方块”是在已形成的群内随机反复放置与拿走单格。逐块外壳搭/拆使用 `shell64` 现有数据；边长 200 格空壳的逐格创建与拆除见下一节。

### 整批操作

整批是一行一个完整批次的操作；下表的 p50/p95/p99 是一次批次的耗时，总耗时是 n 批累计。

| 操作 | n | 单次批次 p50 / p95 / p99 | 总耗时 |
|---|---:|---|---:|
| 整面隔墙一批砌，39,204 格 | 5 | 1,227 / 1,330 / 1,330 ms | 5,641 ms |
| 整面隔墙一批拆，39,204 格 | 6 | 68.4 / 106.2 / 106.2 ms | 448.3 ms |
| 整墙恢复，A+39,204 合并 | 6 | 30.2 / 37.1 / 37.1 ms | 190.1 ms |
| 单管 3×3 截面切断 `manifold_cut3` | 40 | **0.116 / 0.223 / 1.16 ms** | 6.04 ms |
| 管道阵整面切 ×100 | 100 | **2.71 / 5.28 / 6.06 ms** | 321.8 ms |

说明：整面隔墙一批砌/拆与整墙恢复使用边长 200 格空壳的数据。官方摆放全量运行时同机有其它基准并发，整面隔墙一批砌 1,227 ms 的 p50 偏高；逐形状分位与口径以 `bench-round2/ROUND2_NEW_TABLES.md` 为准。单管截面切断与管道阵整面切是 `manifold_cut3` 与 `pipegrid` 的压力重复测量。

### 创建与拆除

| 流程 | n | 单次操作 p50 / p95 / p99 | 总耗时 | 结果与校验 |
|---|---:|---|---:|---|
| 一次性初始创建：从完整世界或地图一次建立全部索引，`rebuildIndexFromMap` | 2 | **662.40 / 725.34 / 725.34 ms** | 1,387.74 ms | A=7,762,392，1 群；`verify` 与 oracle 均通过 |
| 逐格初始创建：从全 PASSABLE 空图逐格放置 235,224 个屏障方块 | 235,224 | **0.0119 / 0.0720 / 0.1144 ms** | 5,590.00 ms | A=7,762,392，1 群；`verify` 与 oracle 均通过；0 次 flood、0 次 split、117,018 次合并 |
| 整批拆除：一次移除整个空壳的 235,224 个屏障方块 | 3 | 22,135.64 / 24,236.59 / 24,236.59 ms | 64,200.54 ms | A=0，0 群；`verify` 与 oracle 均通过；0 次 flood |
| 逐格拆除：逐格移除空壳的 235,224 个屏障方块 | 235,224 | **0.0280 / 1.9958 / 3.0795 ms** | 111,875.11 ms | A=0，0 群；`verify` 与 oracle 均通过；115,285 次 flood、590,941 个页重建 |

说明：总耗时是各步或各次 `applyChanges` 的时间之和，单次操作 p50/p95/p99 才是玩家单次体感；一次性初始创建衡量从已有完整地图建立索引，逐格初始创建衡量从空图逐格搭建；整批拆除是一次大操作，不能按单格体感看。创建与拆除的耗时口径为纯引擎 `applyChanges` wall 计时，不含 `verify`、oracle、`map_fill` 与完整房间准备，与 Paper 实机全流程不同。详尽来源：[SHELL200_LIFECYCLE.md](benchmark-suite/results/v1.1/bench-round2/SHELL200_LIFECYCLE.md)。

- 一次性初始创建主行取 Round 2 最终规范值 n=2（受同机负载影响）；本轮空闲复测 n=3 为 p50 520.88 ms、总 1,540.76 ms，差异来自同机负载。两种口径均通过 `verify` 与 oracle。
- 逐格初始创建的单步均值为 23.77 µs，最小 0.0007 ms、最大 7.3858 ms；过程 25% / 50% / 75% 处 A 分别为 778,159 / 2,252,889 / 4,171,825。5,590.00 ms 为纯 `applyChanges` wall 合计，`BatchResult.nanos` 合计 5,545.42 ms；含探针每步 CSV 与 `aCount` 开销的循环墙钟 6,851.87 ms 不当作引擎时间。
- 整批拆除的三次分别为 17,828.31 / 22,135.64 / 24,236.59 ms，每次从完整房间开始，完整房间准备约 1.85–2.30 s 不计入；它是一次高成本整批操作，明显快于逐格拆除，但仍远慢于初始创建。
- 逐格拆除的单步均值为 0.4756 ms，最小 0.0028 ms、最大 21.5238 ms；每步都是玩家单次拆方块，重尾来自 115,285 次 flood，访问约 8.34 亿格、重建 590,941 个页。111,875.11 ms 为纯 `applyChanges` wall 合计，`BatchResult.nanos` 合计 111,601.37 ms；含探针开销的循环墙钟 116,960.00 ms 未采用。总体耗时高，是因为需要把 7,762,392 个 A 格逐块放空。
- 补充：整批初始创建从全 PASSABLE 空图一次 `applyChanges` 放入全部 235,224 个屏障方块，n=2，两次 11,406.43 / 25,046.05 ms，总 36,452.49 ms，波动 2.2 倍；它远慢于逐格创建，不推荐，因此初始创建的主口径为一次性初始创建与逐格初始创建。

### 其它形状与无服务端宿主

| 场景 | 实测结果 |
|---|---|
| 一次性初始创建 `shell64` / `shell128` | p50 **14.05 / 120.4 ms**；总 28.5 / 246.2 ms，n=2 |
| `sphere200` 逐块砌 | 总 **619.3 ms** |
| `torus_200_r32` 逐块砌 | 总 **136.8 ms** |
| `sqring_200_r32` 逐块砌 | 总 **86.9 ms** |
| `grape_medium` 颈部逐块切 | 总 **12.37 ms** |
| standalone R512 圆环，open-world 薄壳一次性初始创建 | 端到端 **1,216 ms** |
| standalone R512 两处截面切断 / 还原 | 引擎 **269.2 / 28.4 ms** |
| standalone 17 形状 `build_batch`：`shell64 / 128 / 200` | 端到端 **1,268 / 3,550 / 13,483 ms** |

### 读法

- **单次玩家操作**进入毫秒与亚毫秒区间（以下除注明外为 `shell200` 官方 208³ 摆放）：室内单格放置 p50 0.043 ms、拿走 0.011 ms、门洞关闭（1 格 A− 真分裂）2.85 ms（n=9，p95 3.57 ms；重复压力 10 次为 1.35 ms）、整面隔墙逐块砌单步 p50 0.026 ms（n=39,204）。快否定覆盖了 `shell200` 有序逐块砌墙的 39,035/39,204 步（99.57%），其余 169 步由块图洪水精确处理；随机顺序命中率为 34,234/39,204（87.32%）。
- **整面隔墙一批砌**是一次批次操作，包含 39,204 次改动的逐一登记与判定。Path B 的 `TwoLevelBench`（旧 1024³ 摆放，非官方 208³ 数据）给出 438.9 ms 中位耗时（三轮 514/439/367 ms），其中约 328 ms 是放置扫描、约 38 ms 是状态变更，块图 flood 约 20 ms；**放置扫描是整墙路径的主要成本**。官方 208³ 摆放的最终全量中，整面隔墙一批砌 p50 为 1,227 ms（n=5，本轮同机有并发，单次最快 634 ms；同轮重复压力 p50 430 ms），整面隔墙逐块砌累计 1,579 ms、单步 p50 0.026 ms。
- **A+ 路径**的合并与整墙恢复便宜：门洞打开 0.108 ms、整墙恢复 30.2 ms（`stress_shell200_wall_restore`，n=6）、单格 A+1 0.011 ms。`shell200` 逐块拆墙累计 526.6 ms，但 39,204 步全程 `splits=0`、`flood=0`（全部是 A+1/合并）；耗时来自少量 A+ 合并长尾：最大单步 124.4 ms，最慢 10 步合计 153.4 ms（占累计 29%），单步 p50 只有 0.0079 ms。`shell128` 单格 A+1 与外壳破口补回仍有残余，绝对值在亚毫秒到毫秒级。
- **在群中随机放置方块**：32³ 方盒 1,500 步总 7.28 ms、单步 p50 0.0036 ms；64³ 空壳 600 步总 6.19 ms、单步 p50 0.0083 ms。
- **代价随结构变化**：小群、碎片页、长细通道与随机逐块拆外壳更贵；`shell200` 逐块外壳拆、长细 1 格通道与分散多洞尚无正式测量。详见 [DEGRADATION.md](benchmark-suite/results/v1.1/DEGRADATION.md)。
- **Paper 实机**的数字是另一套口径，包含搭房、事件、调度与等待。第二轮高负载压测（Paper 1.20.1 / JDK 17 / 2 GB heap）在 395,288 B / `F910CD9E…` 构建上完成；该构建与当前发布 jar 的 `SealEngine` 源码同为 `31E58568…`，但当前 422,399 B 发布 jar 未重跑该压测。详见 [stress-live/REPORT.md](benchmark-suite/results/v1.1/stress-live/REPORT.zh-CN.md)：17 个形状全部通过；边长 200 格空壳整房建立与清空约 24.4 s 与 19.4 s；180 秒每 tick 高频编辑共 3,617 次操作 / 1,851,904 次改动，pending 峰值 39,203（队列保持 0/1024，accepted 仅新增 25 批，drain 18.4 s），0 watchdog、oracle 全部通过。第一轮 live smoke 见 [live-smoke/REPORT.md](benchmark-suite/results/v1.1/live-smoke/REPORT.zh-CN.md)。
- **独立复核**：最终引擎全量 247.9 s，21,066 行 CSV 记录（16,668 条操作、3,753 条检查、477 条汇总及 144 条基线与 24 条环境行）、517,100 个逐块步骤、3,753 条检查记录；`verify()` 833 次全部通过，引擎 oracle 138 次全部一致，独立 oracle 3,746 次全部一致，0 failure。

---

## 与太空模组的气密与氧气算法对比

完整模组数据与最小上限矩阵见 [kernel-mincap-all/REPORT.md](benchmark-suite/results/kernel-mincap-all/REPORT.zh-CN.md)。

### 工作原理的区别

| | 多数太空模组 | Starbeam |
|---|---|---|
| 核心问题 | 从制氧机或排气口出发，哪些可呼吸格能被灌到氧气 | 先找出可能成为气密结构的区域，再验证并长期维护每个密封群与任意坐标的严密性 |
| 起点 | 机器或气源；从气源向外做洪水探测 | 星封候选 A 格与群；在候选区域上做气密性验证与增量维护 |
| 触发 | 机器周期重扫或分 tick 重扫房间 | 事件驱动增量维护；worker 发布新 revision；积压时合并 pending、最终世界一次 diff |
| 范围 | 由机器与模组配置决定，通常有服务体积上限 | 每区域每轴 16–1024；可多区域、多岛；一个区域可含多个群和数百万 A 格 |
| 几何 | 按方块面或碰撞形状；半砖、楼梯、门、栅栏、树叶、模组标签可逐面判定 | 整格二值 `PASSABLE` / `BARRIER`；六向星封 + 群边界 |
| 玩法 | 氧气生产与消耗、温度、重力、宇航服、破封气流等一体化 | 只做密封几何与索引/API；不产氧、不耗氧 |

Starbeam 的工作原理与其他插件不同：它先**寻找可能成为气密结构的区域**，再在这些区域上做气密性验证并长期维护。多数太空模组直接从机器或气源出发做洪水探测。Starbeam 在部分情况下也使用与模组相似的洪水算法；洪水只发生在候选区域、受影响的页或群内，成本随幸存群/页规模增长，而不是全图扫描。本插件使用洪水算法时会优先对一个页内的连通块进行拓扑探测。如果一个页内只含有一个空腔，就会使用**高级洪水**：向四周一次性传播，相当于整个空腔的洪水。官方 17 形状的几何探针中，99.968% 的非空页只含有一个空腔，覆盖 99.994% 的星封空气；边长 200 格的正立方体空壳把 7,762,392 格星封空气归约为 2,197 个页。该探针没有单独做“高级洪水 vs 逐格”的 A/B；同轮可核对的是 Path B + 快否定相对旧引擎的整墙/门洞耗时（见上）。

### Starbeam 的特点

- **面向超大跨度结构**：边长 200 格的正立方体空壳有 7.76M A 格，由 16³ 页内的 ownership block 与块图维护；整面隔墙逐块砌 39,204 步总 1.58 s，有序快否定命中 99.57%；室内单格 A−1 p50 0.043 ms、门洞关闭 2.85 ms（n=9）、单管 3×3 截面整批切断 0.116 ms（压力 ×40）。
- **全区域、任意位置、多群**：不依赖制氧机；同一区域可有任意多个互不相连的房间、管道、夹层；`groups()` 列出全部群。
- **及时性与明确状态**：revision/epoch 新鲜度门；`PENDING` 明确表示未追上最新改动；积压时合并到最终状态，不用陈旧星图做 diff。
- **可编程与可扩展**：Paper 插件 API、平台宿主 API、多区域、归档、接管 oracle、可视化、审计与逐次追踪；不局限于氧气机器。
- **空闲成本**：设计上没有改动时不安排周期重扫；本轮未单独测空闲 CPU，不能据此给出空闲开销数字。星图、群索引与页内结构常驻内存，会增大内存占用。

模组侧数据与完整对照见 [kernel-mincap-all/REPORT.md](benchmark-suite/results/kernel-mincap-all/REPORT.zh-CN.md)。

### 边界与模组更直接的地方

- **几何精度**：Starbeam 一格一个 `PASSABLE`/`BARRIER`，不能按面区分半砖、楼梯、门、栅栏、树叶或模组方块；模组可以逐面判断。这是最明确的功能差异。
- **玩法语义**：不提供氧气、温度、重力、压力、宇航服、耗氧、破封气流等；这些需要其他玩法插件或基于 Starbeam API 实现。
- **事件覆盖依赖**：模组周期全扫天然看到最新世界；Starbeam 需要 Bukkit 事件、CoreProtect 或 `notifyBlockChanged(s)`。绕过所有通知的修改在重扫或加载时才被看见。
- **冷启动**：首次加载区域需要完整世界扫描；大区域可能触发 Paper Watchdog。`.sbm` warm-load 与懒加载、卸载可以缓解，冷启动仍比模组重。
- **内存**：Starbeam 用常驻内存换取更新速度；小房间、少量机器时模组更省。1024³ 稠密页的理论上限约 9 GiB，不能保证任意 1024³ 高密度形状都在 2 GB heap 内运行。
- **平台覆盖与活动结构**：以 Paper 为主要目标，同时提供 Bukkit 系通用 jar 与 Sponge、Fabric、Forge、NeoForge 适配器；各平台共享同一套引擎与完整服务层功能，均面向固定世界坐标区域，不跟随 Create 移动 contraption。Paper 专属的 BentoBox/CoreProtect/`island` 集成不适用于其他平台。
- **星封与物理封闭的语义差异**：星封按六向视线定义，不保证 flood fill 封闭；可能出现在 A 中但 flood 可通外部的 OPEN 格。需要严格物理封闭时，可结合 `/starbeam glass` 的 flood 审计。

Starbeam 与太空模组各有职责：模组通常解决带机器、带玩法上限的局部氧气服务；Starbeam 解决整片区域的实时增量密封索引与可编程查询。它在持续编辑的大空间、多房间、多岛和 API 场景中提供不同能力；在逐面几何、氧气玩法、零冷启动与整合包平台方面，模组方案更直接。

---

## Paper 生态中的互补玩法

下表区分代码中已实现的内置集成与通过 API 可以衔接的玩法。除 BentoBox 与 CoreProtect 外，其余插件不是 Starbeam 的依赖，也没有随仓库分发。

| 插件 / 玩法 | 关系 | 衔接方式 |
|---|---|---|
| **BentoBox + BSkyBlock / AcidIsland** | 内置可选集成 | `regions.mode: islands` 自动为存活岛建独立星图，监听岛屿创建、重置、范围变化、删除；按保护范围和不重叠规则校验布局；支持 `preload-owners`。BentoBox 的 Level、Challenges、Bank、Upgrades、Greenhouses 等 addon 可与气密判定组合成玩法。 |
| **CoreProtect (CE)** | 内置可选集成 | 使用 `CoreProtectPreLogEvent` 作为补充触发源：异步事件只提供坐标，下一 tick 读取真实世界同步，与 Bukkit 事件幂等。 |
| **FastAsyncWorldEdit / WorldEdit** | API 层 | 批量粘贴、替换、删除后，调用 `notifyBlocksChanged(受影响坐标)`；大批量操作可分批通知或触发重扫。 |
| **Oxygen System / Cosmonautics 等太空玩法** | API 层 | 由这类插件处理氧气生产、储量、消耗、温度、重力与破封伤害；用 `query`/`awaitCurrent` 判断舱室是否气密，用 `groups()` 按舱室计费或分配氧气。 |
| **PlaceholderAPI** | API 层 | 可基于 `StarbeamAPI` 编写 expansion，把气密状态、群大小、区域状态暴露给计分板、Tab 或聊天；核心未内置该 expansion。 |
| **LuckPerms / Vault** | 权限/经济 | 以 `query`/`awaitCurrent` 作为权限、通行或扣费条件；`starbeam.admin` 控制管理命令。 |
| **Towny / GriefPrevention / Lands / Residence** | API 层 | 这些插件管理领地或区域；Starbeam 的区域是纯世界坐标盒，可通过 `regions.list` 或外部插件按领地边界创建、加载、卸载星图。当前自动绑定只针对 BentoBox。 |
| **Slimefun / 家具与装饰类插件** | 接管模式 / 策略 | 这类插件大量使用“固体但应可通行”的内饰与机器方块；可用 `barrier-list` 精确列出外壳材料，或用 `BlockStateOracle` 决定外壳与内饰，内饰替换不产生引擎更新。 |
| **Chunky / spark** | 运维 | 大区域首次扫描依赖 chunk 加载；Chunky 可用于预生成或常住 chunk；spark 可 profile 主线程与 worker，配合 `/starbeam perf` 的逐次数据定位慢点。 |
| **EssentialsX** | 基础管理 | 传送、家、出生点、权限；与 Starbeam 无硬耦合，可组合气密基地传送门或安全区玩法。 |

---

## 不同结构的特点与判定难点

下表列出不同气密性结构在 1.1 中的主要难点、处理与证据。几何探针见 [PAGE_TOPOLOGY.md](benchmark-suite/results/v1.1/PAGE_TOPOLOGY.md)，实测见 [ROUND2_PERF_SUMMARY.md](benchmark-suite/results/v1.1/ROUND2_PERF_SUMMARY.md)、[ROUND2_BENCH.md](benchmark-suite/results/v1.1/ROUND2_BENCH.md) 与 [SCENARIOS.md](benchmark-suite/results/v1.1/SCENARIOS.md)。

| 结构特点 | 判定难点 | 处理与证据 |
|---|---|---|
| 曲面与异形大空间：球、椭球、卵、岛、多面体 | 边界页 A 稀疏；破壳后 16³ 页内可能分成多个局部分量 | 页内按 6 邻接划 ownership block；单腔页整块入图；复杂页局部块同样是块图节点。官方 17 几何探针：单腔 99.968% 页、99.994% A；部分/边缘页贡献 30.73% A。`sphere200` 逐块砌 619.3 ms、`torus_200_r32` 136.8 ms。 |
| 超大跨度整壳：边长 200 格的正立方体空壳，A=7.76M | 大面积失封或分裂时，逐格重写整群代价高 | 两级归属：大群分裂只重指 ownership block 的 owner。门洞关闭，1 格 A− 引起大群分裂 p50 2.85 ms；整墙逐块砌 1,579 ms，快否定命中 99.57%；整墙恢复 p50 30.2 ms。剩余大项是整墙放置扫描与逐块拆墙的 526.6 ms 累计重尾。 |
| 大群持续增长：1.0 实测玻璃房 A 约 2,280（历史数据，非 1.1 基准） | 封顶、接入新 A 会并群；A 增长后计算量上升 | A+ 增量页内 block 更新，新块并入或合并相邻群，块列表拼接；整墙恢复 p50 30.2 ms，门洞打开 p50 0.108 ms。单格 A+1 p50 0.011 ms；`shell128` 单格 A+1 与外壳破口补回仍有残余。 |
| 大量小群与碎片化：1.0 历史 ShapeBench 花峰值 110 群、哑铃 64、管道 66（1.1 的 `dumbbell` 基线为 2 群、`pipegrid` 为 144 群） | 封顶频繁建群、并群；碎片页会让块数接近格数 | 群级阈值 `TINY_GROUP_CELLS=512`，可用 `-Dstarbeam.engine.tinyGroupCells` 覆盖；少于 512 格的群走精确逐格 BFS。2–8 分量页与复杂页的局部块都进入块图。`dumbbell`、`pipegrid`、`manifold` 全部与 oracle 一致。 |
| 薄壳、弯曲通道、多腔室：管道网格、蛇形管、花、双房 | 星封为六向视线，弯曲路径可能绕出；管道屏障间会自然围出额外小气穴；OPEN 与 SEALED 群混杂 | 以群边界判定 SEALED/OPEN；`groups()` 列出全部群；`/starbeam glass` 做独立 flood 审计。`manifold_cut3` 单管 3×3 截面整批切（压力 ×40）p50 0.116 ms，同形截面处关门（1 格）p50 0.184 ms（n=38）；管道阵整面切 ×100 p50 2.71 ms；`thinwall` 逐块砌整面墙总耗时 3.07 ms（n=576，p50 0.0037 ms）。 |
| 开放与半开放结构；星封与物理封闭差异 | 六向星封不保证 flood 封闭；整格模型无法表达半砖等逐面规则 | `/starbeam glass` 报告物理内部、幽灵空气与 A-not-enclosed；`/starbeam viz ghost` 用红点标幽灵空气；OPEN A 仍显示白点。逐面几何由外部玩法层配合。 |
| 冷启动与大区域 | 初始扫描在主线程加载 chunk 并遍历区域；大区域会带来启动停顿 | `preload:false`、`preload-owners`、缩小区域、`.sbm` warm-load、卸载释放内存。边长 200 格空壳一次性初始创建 p50 为 662.4 ms，空闲复测为 520.9 ms，随同机负载变化；实际服务器初始扫描还包含 chunk 加载与主线程开销，需按区域实测。 |
| 内存与 1024³ 上限 | 稠密页的理论内存需求高；块结构还有固定开销 | 16³ 页局部稀疏存储；ownership block 与页拓扑按需维护；在 `TwoLevelBench`（旧 1024³ 摆放）中，边长 200 格空壳 `System.gc()` 后堆使用约 161 MB，属于数量级参考，不是 footprint 测量；区域可收缩、卸载释放。 |
| 主线程同步与积压 | 事件分类、读取世界、比较与提交在主线程；积压时旧 diff 可能丢先放后破 | 候选剪枝；同类替换零提交；`SyncCoalescer` + `FlushPolicy` 只在区域 quiescent 时 diff，积压时保留并合并 pending，恢复后一次最终 diff。`/starbeam status` 与 `regions` 在 worker 繁忙时不抢引擎锁，`audit` 与 `auditdeep` 异步执行。 |
| 事件覆盖与一致性 | 依赖 Bukkit 事件、CoreProtect 或通知；FAWE、异步、直接改文件可能绕过；多格事件与重复事件 | `notifyBlockChanged(s)` 幂等；事件下一 tick 读取真实世界比较；UNLOADED 跳过并在加载时扫描；接管模式要求 fresh world scan；积压期间不做陈旧 diff。 |
| 存档兼容 | 群存档 v2 保存成员、页拓扑记录与规范边；旧版 v1 结构不同 | 当前只读 `#STARBEAM-GROUP-ARCHIVE v2`；旧版 v1 被明确拒绝；`.sbm` 可加载并从 A 重建群与页拓扑。升级前备份，详见 [GUIDE.md](GUIDE.md)。 |

---

## 当前限制与边界

- 方块模型是整格二值；不区分半砖、楼梯、门、栅栏、树叶或模组方块的逐面密封。
- 不提供氧气、温度、重力、压力、宇航服、耗氧、破封气流等玩法；这些需要其他插件实现。
- 不跟随 Create 等模组的移动 contraption；区域固定在世界坐标。
- 需要事件与通知覆盖；绕过所有通道的方块改动不会被实时感知。积压或合并窗口内，查询以最新已发布 revision 为准；`PENDING` 只反映已接受但未落定的变更。
- 冷启动在主线程同步扫描；大区域会带来启动停顿，并可能触发 Paper Watchdog 告警。
- 1024³ 是单图尺寸上限；稠密页理论内存约 9 GiB，块结构还有额外开销，实际可承载的 A 密度受 JVM heap 与形状影响。
- 每区域只有一个写者 worker；多区域可以并行，单区域内部串行。
- 跨区域边界的连通空间不会合并到同一群。
- **剩余性能成本**：整墙批量构建由放置扫描主导；`shell200` 逐块拆墙累计 526.6 ms，重尾来自少量 A+ 合并/块重归属步骤（max 124.4 ms；`splits=0`、`flood=0`、`merges=39,205`）；`shell128` 单格 A+1、外壳破口补回与逐块外壳搭仍有残余；整面、整行与随机批砌墙在并发运行中绝对数偏高；碎片页、小群、长细通道与随机逐块拆外壳更贵。`shell200` 逐块外壳拆、长细 1 格通道、分散多洞与 2 GB 下整墙大群分裂内存尚无正式测量。详见 [DEGRADATION.md](benchmark-suite/results/v1.1/DEGRADATION.md) 与 [ROUND2_BENCH.md](benchmark-suite/results/v1.1/ROUND2_BENCH.md) §11。
- **验证范围**：当前反应堆自动测试 213 个全部通过（core 9 + reference 12 + engine 107 + bridge 20 + standalone 20 + paper 12 + platform 33）；standalone smoke 38/38、17 几何与 R512 均由最终引擎重跑；Paper 第一轮 live smoke 通过 selftest 8/8、auditdeep 与 pause+notify 合并测试；第二轮高负载压测在 395,288 B / `F910CD9E…` 构建（19:55，Paper 诊断修复版）上完成，详见 [stress-live/REPORT.md](benchmark-suite/results/v1.1/stress-live/REPORT.zh-CN.md)。该构建与当前发布 jar（422,399 B / `68C26293…`）的 `SealEngine` 源码同为 `31E58568…`；当前 jar 未重跑该 Paper 压测。
- **尚未覆盖**：v1→v2 群存档离线迁移工具未实现；`TOPOLOGY_PENDING` 与 `BOUNDARY_PENDING` 未启用；1×1 细管阵列耗时仅做页统计；模组侧室内单格、整墙与门洞没有 harness 场景。
- **多语言与界面**：`zh-CN`、`zh-TW`、`en` 三份预设；底层调试、基准、`selftest`、`audit`、`glass` 的技术输出保持英文技术字段。
- `PENDING` 原因名仍为既有集合，如 `STALE_REVISION`；插件尚未提交的世界改动不在 accepted revision 内；查询按已发布 revision 返回。
- 复杂页阈值当前固定为 `k≥9`，由 `MAX_MULTI_COMPONENTS=8` 决定；9–16 分量页按复杂页处理。阈值与滞回按实测后置。
- `selftest` 依赖测试区初始 A=0；在有 A 群的区域或测试区不在已加载区域时不适用。
- 接管模式下 `sbm-load` 与 `archiveload` 被禁用，要求 fresh world scan；这是策略与归档绑定的结果。
- `starbeam-core`、`starbeam-seal`、`starbeam-reference` 为早期契约与参考实现；当前引擎在 `starbeam-engine`。

---

## 更新日志

版本历史、每轮变更与升级提示见 [CHANGELOG.zh-CN.md](CHANGELOG.zh-CN.md)。

---

## 仓库结构、构建与测试

```text
starbeam/
├── README.md / README.en.md                       # 简体中文 / English
├── GUIDE.md / GUIDE.en.md；MAINTAINING.md / MAINTAINING.en.md；IMPLEMENTATION.md / IMPLEMENTATION.en.md（中英双语）
├── GLASS_HOUSE_AUDIT.md / .en.md；SHAPE_BENCH.md / .en.md   # 中英双语，1.0 时期实测与审计记录
├── CHANGELOG.zh-CN.md + CHANGELOG.en.md（CHANGELOG.md 为语言索引）
├── CONTRIBUTING.md / .zh-CN.md；SECURITY.md / .zh-CN.md；THIRD_PARTY_NOTICES.md / .zh-CN.md
├── LICENSE
├── benchmarks/                                    # 1.0 原始数据与复现说明（中英双语 README）
├── benchmark-suite/                               # 第二轮报告、聚合表、完整原始数据/日志/探针源码（入口 results/RAW_DATA.zh-CN.md）与复跑脚本
├── dist/Starbeam-1.1.jar + Starbeam-1.1-standalone.jar + Starbeam-1.0.jar + SHA256SUMS.txt
├── docs/                                          # 设计、算法与审计：10、11、12、ADR-010；00–07 为早期设计记录
├── tools/rcon.py                                  # 本地 RCON 工具，凭据仅从环境变量读取
├── starbeam-engine/                               # 纯 Java 17 引擎：星图、ownership block 块图、快否定、存档、runtime、bench
├── starbeam-bridge/                               # 纯 Java 共享桥：SyncCoalescer / FlushPolicy / WorldKey
├── starbeam-standalone/                           # 无服务端宿主、虚拟世界、CLI、bench、geometries、extreme
├── starbeam-paper/                                # Paper 插件：区域、事件、API、可视化、审计、追踪、i18n
├── starbeam-platform/                             # 平台无关宿主 API、tick 驱动运行时、接管 oracle 与本地桥
├── platforms/                                     # Sponge / Fabric / Forge / NeoForge 适配器源码与构建脚本
├── starbeam-core/ starbeam-seal/ starbeam-reference/   # 早期契约与参考实现
└── pom.xml
```

```bash
# 需要 JDK 17 与 Maven；首次构建会从公开仓库下载依赖
mvn -o test                                    # 213 tests：core 9 + reference 12 + engine 107 + bridge 20 + standalone 20 + paper 12 + platform 33
mvn -o -q clean package                        # clean build；产物 target/ 与 dist/ 同源，构建时间戳可能造成 hash 不同
```

- **当前版本 1.1**：`plugin.yml` 与全部 pom 模块为 1.1；引擎源码 `SealEngine.java` SHA256 `31E585687CEB82BD69CDE2E840C839E3CF665F5AB06F458DFB472CE5CC91D206`。
- **发布产物**：`dist/Starbeam-1.1.jar`，422,399 B，SHA256 `68C26293018AEC5240709F4DAACE26B4DF84FEE5ED94EFACCAA2B2F3D39DFB8D`；无服务端宿主 [dist/Starbeam-1.1-standalone.jar](dist/Starbeam-1.1-standalone.jar)，381,733 B，SHA256 `C85D464C5EEBAF8449BE631A9711D4A0642B6304D445EDB744264A9C5E909747`。构建产物位于各自 `target/`，与 `dist/` 同源；`dist/SHA256SUMS.txt` 列出校验值，`dist/Starbeam-1.0.jar` 为历史归档。
- **模块共 8 个**：`starbeam-core`、`starbeam-seal`、`starbeam-reference`、`starbeam-engine`、`starbeam-bridge`、`starbeam-standalone`、`starbeam-paper`、`starbeam-platform`。
- **无服务端宿主**：`java -jar dist/Starbeam-1.1-standalone.jar smoke|bench|geometries|extreme|serve|run`。`serve` 提供交互式场景命令；`run` 执行脚本；`extreme` 运行 R512 圆环，仅在 standalone 中提供。详见 [starbeam-standalone/README.md](starbeam-standalone/README.zh-CN.md)。
- **基准入口**：`dev.starbeam.engine.bench.EngineBench`、`ShapeBench`；第二轮报告、逐系列聚合/生命周期数据与探针入口说明在 `benchmark-suite/results/v1.1/`。探针源码、逐操作/逐步骤 raw CSV、运行日志与脚本现已随仓库提交（大型 CSV 无损压缩为 `.csv.gz`）；逐文件清单、SHA-256 与校验/还原方法见 [RAW_DATA.zh-CN.md](benchmark-suite/results/RAW_DATA.zh-CN.md)，可运行 `python benchmark-suite/results/verify_raw_data.py` 校验。来源边界与审计口径见 [PERF_DATA_AUDIT.md](benchmark-suite/results/v1.1/PERF_DATA_AUDIT.md) §4。结果速查见 [ROUND2_PERF_SUMMARY.md](benchmark-suite/results/v1.1/ROUND2_PERF_SUMMARY.md)，逐形状分位见 `bench-round2/ROUND2_NEW_TABLES.md`。
- 发布与版本流程见 [MAINTAINING.md](MAINTAINING.md)；变更记录见 [CHANGELOG.zh-CN.md](CHANGELOG.zh-CN.md)；贡献指南见 [CONTRIBUTING.md](CONTRIBUTING.zh-CN.md)；安全问题见 [SECURITY.md](SECURITY.zh-CN.md)。CI 在 push/PR 上运行 `mvn -B test` 并上传插件 jar。

---

## 文档地图

下表与正文直接引用的文档均提供中文版和英文版；每篇顶部可切换语言，各语言版本的链接指向同语言的子文档。多数文档以 `*.md` 为中文、`*.en.md` 为英文；原文为英文的报告以 `*.md` 为英文、`*.zh-CN.md` 为中文。

| 想了解 | 读这里 |
|---|---|
| 原始基准数据、逐文件 SHA-256、校验/还原脚本与运行日志 | [RAW_DATA.zh-CN.md](benchmark-suite/results/RAW_DATA.zh-CN.md) |
| 当前版本速查与大跨度性能数据 | [ROUND2_PERF_SUMMARY.md](benchmark-suite/results/v1.1/ROUND2_PERF_SUMMARY.md) |
| 第二轮完整基准、A/B、逐块分位与限制 | [ROUND2_BENCH.md](benchmark-suite/results/v1.1/ROUND2_BENCH.md)、[SCENARIOS.md](benchmark-suite/results/v1.1/SCENARIOS.md)、[DEGRADATION.md](benchmark-suite/results/v1.1/DEGRADATION.md) |
| 玩家、服主、开发者使用说明 | [GUIDE.md](GUIDE.md) |
| 大跨度结构为什么快与成本边界 | [docs/starbeam-performance-origins.md](docs/starbeam-performance-origins.md) |
| 1.1 架构与决策 | [docs/10-v1.1-architecture.md](docs/10-v1.1-architecture.md)、[ADR-010](docs/adr/ADR-010-tree-free-flood-v1.1.md) |
| 第二轮算法：路径 B、快否定、A+ 增量更新 | [docs/12-round2-algorithms.md](docs/12-round2-algorithms.md) |
| 迁移、兼容与待实测登记 | [docs/11-v1.1-migration-and-plan.md](docs/11-v1.1-migration-and-plan.md) |
| 实现、不变量与维护流程 | [IMPLEMENTATION.md](IMPLEMENTATION.md)、[MAINTAINING.md](MAINTAINING.md) |
| 无服务端宿主、R512、场景命令 | [starbeam-standalone/README.md](starbeam-standalone/README.zh-CN.md)、`starbeam-standalone/results/` |
| 模组最小上限矩阵 17×4 | [kernel-mincap-all/REPORT.md](benchmark-suite/results/kernel-mincap-all/REPORT.zh-CN.md) |
| 几何探针与页拓扑统计 | [PAGE_TOPOLOGY.md](benchmark-suite/results/v1.1/PAGE_TOPOLOGY.md) |
| Paper 实机记录 | [live-smoke/REPORT.md](benchmark-suite/results/v1.1/live-smoke/REPORT.zh-CN.md)、[stress-live/REPORT.md](benchmark-suite/results/v1.1/stress-live/REPORT.zh-CN.md) |
| 版本历史与升级提示 | [CHANGELOG.zh-CN.md](CHANGELOG.zh-CN.md) |
| 太空模组对比的审计记录 | [docs/space-mod-algorithm-audit.md](docs/space-mod-algorithm-audit.md) |
| 1.0 时期历史记录 | [SHAPE_BENCH.md](SHAPE_BENCH.md)、[GLASS_HOUSE_AUDIT.md](GLASS_HOUSE_AUDIT.md)、[benchmarks/](benchmarks/README.zh-CN.md) |

---

## 许可与第三方声明

- Starbeam 源码与文档采用 **GNU GPL v3.0 or later**，即 `GPL-3.0-or-later`；见 [LICENSE](LICENSE)。Copyright (C) 2026 Tenfrend_b and Starbeam contributors。
- 选择该许可的背景：Paper 与 Paper API 为 GPL-3.0；CoreProtect 为 Artistic-2.0，BentoBox 为 EPL-2.0。后两者以编译期 `provided`、不打包、不修改的方式可选集成，符合 GPL-3.0-or-later 的使用方式。
- 仓库不包含第三方 jar。Maven 从 [PaperMC](https://repo.papermc.io/repository/maven-public/)、[CodeMC BentoBox](https://repo.codemc.io/repository/bentoboxworld/) 与 [PlayPro CoreProtect](https://maven.playpro.com) 解析依赖。
- 完整的第三方组件、许可证链接与太空模组审计引用见 [THIRD_PARTY_NOTICES.md](THIRD_PARTY_NOTICES.zh-CN.md)。BentoBox、BSkyBlock、CoreProtect、Paper、FAWE、WorldEdit、PlaceholderAPI、LuckPerms、Vault、EssentialsX、Chunky、spark、Oxygen System、Cosmonautics、Towny、GriefPrevention、Lands、Residence、Slimefun 等名称属于各自作者或项目；Starbeam 与它们没有隶属或背书关系。
- 太空模组对比基于各项目公开源码的静态审计；未复制或再许可其代码。固定 commit 与源码引用见 [docs/space-mod-algorithm-audit.md](docs/space-mod-algorithm-audit.md)。

---

## 反馈与交流

- 使用中遇到的问题、可复现的配置与日志、文档修正或代码改动，可以通过 Issue 或 Pull Request 提出；提交前请阅读 [CONTRIBUTING.md](CONTRIBUTING.zh-CN.md)。
- 安全相关问题请按 [SECURITY.md](SECURITY.zh-CN.md) 私下报告，不要公开包含利用细节的 Issue。
- 项目作者：Tenfrend_b。当前版本 **1.1**。

---

## 作者的话

> 还记得2020年，我最常游玩的mc服务器是一个叫做“钻石星球”的服务器，钻石星球是一个融合了RPG、钻石大陆、空岛、淬炼等多种玩法的服务器，非常的好玩，可惜现在已经关服了。钻石星球的子玩法中有一个玩法叫空间站，其实就是根据宇宙背景特化的空岛世界。空间站的所有房间都必须是密封的，不然就会受到真空伤害，那是年幼的我第一次直到什么叫“气密性”。
>
> 空间站有一个至今仍让我无法忘怀的缺憾，一个气密舱的容积不能超过100格，100格，简直是蜗居啊。当然我理解在那个没有ai的年代，跳出洪水算法的思维计算建筑气密性是极其困难的，过大的容积上限会导致服务器性能严重下降，我理解腐竹的取舍。但我不甘心，从那以后我就总是有意无意的思考气密性这个概念，思考如何实现一个大跨度与高性能的气密性算法，如何支撑数百格、数千格乃至百万级别的容器气密性判定。
>
> 感谢ai让我5年来的直觉积淀成了一套可行的大跨度与高性能算法，感谢DeepSeek 4.1 flash 1214让我在有生之年亲眼见证自己的智力结晶化形在眼前，感谢千问开放平台为大学生提供的300元免费额度，我站在巨人的肩膀上，是时代的洪流让我有了实现梦想的机会。
>
> 你可以阅读[《Starbeam 大跨度气密结构的实现来源》](docs/starbeam-performance-origins.md)初步了解这套大跨度与高性能算法的实现原理，这套原理中“星封空气”、“群”等概念最初是由我提供的，其实基于我原始想法的第一版算法实现并没有展现出如此出色的性能，但ai以惊人的直觉与速率深度挖掘了算法雏形的潜力，将算法的性能优化到了无以复加的地步。在此我再次感谢一次深度求索公司，没有DeepSeek，就不会有如此触手可及的智能，就不会有Starbeam.
>
> 我永远是一个忠实的Minecraft玩家，欢迎各位腐竹使用此气密性引擎承载高级的太空玩法，如果你正准备架设这种玩法的服务器，请务必通知我，我一定会成为你的服务器最忠实的玩家！

---

## 鸣谢

> 感谢星光模组团队，以及他们开发的 Starlight 星光。Starlight 让我意识到，天空光照的性能开销可以做到非常小。由此我联想到，沿 X、Y、Z 三个轴的六个面，其实都可以看作一种奇特的“天空”。正是这一点指引我提出了**星封空气**的概念。从星封空气出发，我逐步构建了群、边界树、页等概念；其中边界树等早期结构因性能实现不够理想，已不再沿用到新版本。但正是 Starlight 让这个项目在最初获得了前进的方向。衷心感谢星光团队以及他们的付出：是他们的劳动成果为我激发了最初的灵感。没有星光，也就没有现在的星芒。
