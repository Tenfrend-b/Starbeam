**简体中文** | [English](README.en.md)

# Starbeam / 星芒气密引擎

[![License: GPL v3](https://img.shields.io/badge/License-GPLv3-blue.svg)](LICENSE)
[![Paper](https://img.shields.io/badge/Paper-1.20.1-2b6cb0.svg)](https://papermc.io/)
[![Java](https://img.shields.io/badge/Java-17-orange.svg)](https://adoptium.net/)
[![Version](https://img.shields.io/badge/version-1.0-2f855a.svg)](CHANGELOG.md)

---

## 作者的话

> 还记得2020年，我最常游玩的mc服务器是一个叫做“钻石星球”的服务器，钻石星球是一个融合了RPG、钻石大陆、空岛、淬炼等多种玩法的服务器，非常的好玩，可惜现在已经关服了。钻石星球的子玩法中有一个玩法叫空间站，其实就是根据宇宙背景特化的空岛世界。空间站的所有房间都必须是密封的，不然就会受到真空伤害，那是年幼的我第一次直到什么叫“气密性”。
> 
> 空间站有一个至今仍让我无法忘怀的缺憾，一个气密舱的容积不能超过100格，100格，简直是蜗居啊。当然我理解在那个没有ai的年代，跳出洪水算法的思维计算建筑气密性是极其困难的，过大的容积上限会导致服务器性能严重下降，我理解腐竹的取舍。但我不甘心，从那以后我就总是有意无意的思考气密性这个概念，思考如何实现一个高性能的气密性算法，如何支撑数百格、数千格乃至百万级别的容器气密性判定。
> 
> 感谢ai让我5年来的直觉积淀成了一套可行的高性能算法，感谢DeepSeek 4.1 flash 1214让我在有生之年亲眼见证自己的智力结晶化形在眼前，感谢千问开放平台为大学生提供的300元免费额度，我站在巨人的肩膀上，是时代的洪流让我有了实现梦想的机会。
>
> 你可以阅读[《Starbeam 高性能的实现来源》](docs/starbeam-performance-origins.md)初步了解这套高性能算法的实现原理，这套原理中“星封空气”、“群”、“空气树”等概念最初是由我提供的，其实基于我原始想法的第一版算法实现并没有展现出如此出色的性能，但ai以惊人的直觉与速率深度挖掘了算法雏形的潜力，将算法的性能优化到了无以复加的地步。在此我再次感谢一次深度求索公司，没有DeepSeek，就不会有如此触手可及的智能，就不会有Starbeam.
> 
> 我永远是一个忠实的Minecraft玩家，欢迎各位腐竹使用此气密性引擎承载高级的太空玩法，如果你正准备架设这种玩法的服务器，请务必通知我，我一定会成为你的服务器最忠实的玩家！

---

Starbeam 是 Paper 1.20.1 的实时气密判定引擎：用**驻留星图 + 动态空气群**，以单格增量更新维护整片世界区域，回答**任意坐标的空气是否完全密封**，并为其他插件提供查询、区域管理、接管分类、可视化、审计与性能追踪能力。

它面向的问题不是“某台制氧机周围能灌多少氧气”，而是“**这片区域里，哪些空气属于哪个密封群，这个群现在是否严密**”。建筑可以逐格建造、开窗、炸洞、拆墙、替换内饰；Starbeam 持续维护这份索引，并给出带新鲜度语义的答案。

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
3. 单格修改只处理受影响的候选与局部群树，而不是重新扫描整间房；超大群删除使用多源 BFS 证书、页级/局部连通分量级并行定向，出现不一致时回退到整域重建。
4. 每个区域一个单写者 worker 与有界队列；事件、CoreProtect 和外部 `notifyBlockChanged(s)` 都走“读取真实世界 → 与星图比较 → 只提交分类翻转”的路径。查询带 revision/epoch 新鲜度检查，`PENDING` 不会被当作 `SEALED`。
5. 区域是**世界坐标盒**，X/Y/Z 可独立设置（16–1024，16 格页粒度）。`regions.mode: islands` 时为每个存活的 BentoBox/BSkyBlock 岛建立独立星图；群、worker、归档相互隔离。

## 适用场景：星图大部分为空的世界

从星图的角度看，Starbeam 最理想的环境是**区域里绝大部分格子都是 `PASSABLE`，屏障与 A 格都很稀疏**的世界。现实世界里一片空无一物的地图（例如空岛类世界、在开放空气中搭建的基地或太空舱）是最直接的表现形式；但这不是唯一形式。一个有稳定地表的世界（例如月球）如果把地表上最主要的方块都配置或声明为 `PASSABLE`（通过 `barrier-list`、`passable-list` 或 `BlockStateOracle`），那么地表与空气在这张星图里同样是可通行格，星图整体仍处于“大部分为空”的状态。对这种星图中大部分为空的场景，插件的稀疏页/页级处理、候选射线剪枝、页级或局部连通分量定向、树路径与局部合并是专门优化的；因此即使世界有稳定地形，只要星图以可通行格为主、屏障稀疏，也可以获得接近空岛场景的性能表现。

起决定作用的是**星图自身的分布**，而不是现实世界看起来是否像空岛：只要大多数方块为 `PASSABLE`、屏障很少，现实中的地表是空无一物的虚空、水面，还是被归为可通行的月面岩土，对这些算法前提没有区别。Jupiter 的玻璃房数据与 19 类形状基准都属于这类环境。

反过来，如果行星地表上的绝大多数方块被归为 `BARRIER`，或者星图中大片区域是密集屏障与混合页，那么同一套判定仍然可以工作——它只依赖 `PASSABLE`/`BARRIER` 二值图与星封定义，地形可由策略分类，也可由 `BlockStateOracle` 决定——但性能特征会变化，理论上多个针对稀疏/大部分为空场景的优化会退化：

- 初始地图不再接近全空，基线扫描要处理大片已有地形、混合页与屏障极值；冷启动、`.sbm` 体积、内存与 chunk 加载成本都会上升；
- 地形可能形成大量预存的屏障/可通行结构、洞穴、凹地与悬垂，A 格、群以及候选射线不再只由玩家建筑产生；群数量、并群/分群与缓存失效模式可能与空岛不同；
- 候选射线剪枝、页级快速路径、稀疏/稠密页阈值与“小范围改动”假设在密集屏障地形下可能退化；每次修改的代价更依赖地形预先形成的星封与连通结构；
- 退化幅度与触发阈值需要在密集屏障地形上单独测量。当前项目的数据来自空岛类世界与玻璃房场景，没有密集屏障地形的实测基准。

在密集屏障地形上使用前，先以 `/starbeam perf`、`/starbeam glass`（或等价审计）和区域日志测量实际开销，再按需要缩小区域、选择懒加载/预加载策略或预生成 chunk，并通过策略/oracle 明确地形应被视为屏障还是可通行。

---

## 功能

### 对服务器与玩家

- **查询状态**：`SEALED` / `OPEN` / `PENDING` / `UNAVAILABLE`。`PENDING` 表示数据未就绪，不构成安全结论。
- **按岛独立星图**：`regions.mode: islands` 自动为每个存活的 BentoBox 岛建立区域；`multi` 与 `regions.list` 可定义显式区域。方块按世界坐标路由；`owner` / `islandId` 只用于绑定、查询和加载策略，算法不读取“是谁改的”。
- **可调大小**：每个区域 X/Y/Z 可独立收缩到 16 的倍数，最大 1024。`auto-size` 按 BentoBox 保护范围（`center ± protectionRange`）扩展，越贴近实际可用区域，扫描与内存开销越小。
- **区域布局校验**：启动以及 BentoBox `CREATED / RESETTED / RANGE_CHANGE` 后校验：每个岛图完整包含保护范围，所有区域两两不重叠。违反时输出 `Starbeam FATAL` 及原因，并关闭服务器。
- **按需加载与卸载**：`preload` 加载全部；`preload-owners` 在 `preload:false` 时按岛主 UUID 预载指定岛（如活跃岛）；其余保持 UNLOADED，在命令/API 需要时加载。`unload` 会先保存 `.sbm` 与群存档，再释放 map/engine/群/worker；UNLOADED 区域跳过事件，下次加载时从真实世界重建。
- **策略模式**：`passable-list` 为旧行为（空气与 `extra-passable` 可通行，其余为屏障）；`barrier-list` 只在列表内材料是屏障，其余全部可通行，例如 `[GLASS]` 只认整块无色玻璃，玻璃板与染色玻璃不算。
- **同类替换**：PASSABLE→PASSABLE 或 BARRIER→BARRIER 不提交运行时批次，不触发群更新。逐次追踪中记为 `same-class`，引擎耗时为 0。
- **接管模式**：注册 `BlockStateOracle` 后，Starbeam 不再使用本地材料策略；事件同步、命令/API 编辑以及基线重扫都会把世界坐标与当前材质交给 oracle，由它返回 `BARRIER` 或 `PASSABLE`。返回相同分类时零引擎更新；注册/注销后已加载区域重扫。
- **群可视化**：`/starbeam viz [radius] [seconds] [ghost]` 在 A 格**方块中心**生成单个稳定的白色 `END_ROD` 粒子（与 AirRide 玻璃回弹相同的粒子与参数：`count=1, offset=0, speed=0`），每 3 秒刷新一次，只发给附近拥有 `starbeam.admin` 权限的玩家。`ghost` 模式用红色 `REDSTONE` 标出物理封闭但非 A 的幽灵空气。
- **玻璃房审计**：`/starbeam glass [radius]` 用独立 flood fill 计算玻璃包围盒内的物理封闭内部，并逐格与 A 集比较，报告幽灵空气、A 但非物理封闭的格子与样本坐标。
- **逐次性能追踪**：`diagnostics.track-player` 逐次记录目标玩家的放置与拆除，包括主线程 `sync_ms`、worker `engine_ms`、toggles、A、群数、fallback；提供滚动 p50/p95/p99、慢点告警与 CSV 导出。
- **多语言**：`zh-CN`、`zh-TW`、`en` 三份可编辑语言文件；优先级为 `STARBEAM_LANG` 环境变量 > `-Dstarbeam.lang` > config `language`。

### 对插件开发者

- **公共 API**：`StarbeamAPI` 通过 Bukkit ServicesManager 注册，提供 `query/verdict/isSealed/groupAt/groups/regions/regionAt/regionsOwnedBy/loadRegion/unloadRegion/registerBlockStateOracle*/notifyBlockChanged(s)/awaitCurrent/requestResync`。
- **归档**：`.sbm` v2 二进制星图归档与独立群存档，绑定 epoch、policy、world、origin 与尺寸；原子写、严格校验、warm-load；关服自动保存；支持可变 X/Y/Z 尺寸。
- **事件输入**：Bukkit 方块事件、CoreProtect pre-log 桥与外部通知；FAWE/WorldEdit、异步批处理或自定义机制修改世界后，可用 `notifyBlockChanged(s)` 提交受影响坐标。
- **文档与测试**：[GUIDE.md](GUIDE.md) 按玩家 → 管理员 → 开发者组织；[IMPLEMENTATION.md](IMPLEMENTATION.md) 记录算法与性能；[MAINTAINING.md](MAINTAINING.md) 记录不变量、模块地图与发版流程；自动测试 103 个。

---

## 快速开始

### 安装

1. 下载 [dist/Starbeam-1.0.jar](dist/Starbeam-1.0.jar)（或从 Releases 获取，或自行构建）。
2. 放入 Paper 1.20.1 服务器的 `plugins/`，删除旧的 `Starbeam-*.jar`。
3. 启动一次，生成 `plugins/Starbeam/config.yml` 与 `plugins/Starbeam/lang/{zh-CN,zh-TW,en}.yml`。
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

`selftest` 假定测试区位于已加载区域，且开始时测试区基线 `A=0, groups=0`；在已有玻璃房的区域运行会因基线不为 0 而失败。现场验收可用 `/starbeam glass`、`/starbeam viz`、`/starbeam at` 与 `/starbeam groups`。

---

## 典型性能数据

数据来自作者的一台 i5-1340P 笔记本（服务器 Java 17，独立基准 Java 21）。原始数据与复现命令见 [benchmarks/](benchmarks/README.md)；报告见 [SHAPE_BENCH.md](SHAPE_BENCH.md)、[GLASS_HOUSE_AUDIT.md](GLASS_HOUSE_AUDIT.md) 与 [IMPLEMENTATION.md](IMPLEMENTATION.md)。

### 逐格建造：19 类形状 + 并群（`ShapeBench`）

| 项目 | 数据 |
|---|---|
| 形状 | 长方体、立方体、球、椭球、卵形、岛、蛇、树、哑铃、花、放射、管道网格、蛇形管、球+框+管、正四/八/十二/二十面体、十二+二十面体组合、双房并群 |
| 规模 | 空气 240–49,092 格；约 9.8 万次带 oracle 校验的逐格编辑 |
| 整轮 | **41.5 s**；全部 `verify=OK`；`fallback=0` |
| 逐格放置 | **p50 0.010–0.051 ms/块**，p95 0.024–0.179 ms |
| 逐格截断/开顶 | **p50 0.081–0.322 ms/块**，p95 0.099–0.509 ms |
| 逐格拆除全部 | **p50 0.089–0.322 ms/块**，p95 0.107–0.500 ms |
| 并群（双房 3×3 塞子逐格拆） | 9 格 0.61 ms；群 2→1 |

### 大空间（`EngineBench`）

| 场景 | 数据 |
|---|---|
| 200³ 实心壳（A=7,762,392）baseline | 821 ms |
| 单格编辑 | 0.25–0.49 ms |
| 整面破壳（198 格影子列失封、根被删） | 377 ms 冷 / 158 ms 热（worker 异步，期间查询 `PENDING`） |
| 操作后 JVM used heap | 约 232 MB |

### 玻璃房真实建造（Jupiter 测试服，2,116 次放置 + 约 384 个拆除/其他迁移批次）

| 指标 | p50 | p95 | p99 | max | 备注 |
|---|---:|---:|---:|---:|---|
| 逐次放置 sync（主线程，含诊断与日志） | 0.333 ms | 0.606 | 0.767 | 1.424 ms | 另有首次冷启动 10.063 ms |
| 逐次放置 engine（worker） | 0.067 ms | 0.306 | 0.607 | 1.920 ms | 另有首次冷启动 5.651 ms |
| 所有迁移批次 engine（2,473 个，含拆除） | 0.085 ms | 0.372 | 0.766 | 5.682 ms | >5 ms 仅首个冷批次；>10 ms 0 批 |

- 26 次内饰替换（`AIR→BIRCH_STAIRS` 19 次、`AIR→END_ROD` 7 次）记为 `same-class`，engine 耗时为 0，未提交运行时批次。
- 所有迁移批次中 `>1 ms` 16 批、`>2 ms` 4 批、`>5 ms` 1 批；没有 fallback，也没有 engine 慢告警。
- 玻璃房审计：1,693 块 GLASS；物理封闭内部 2,227 格（2,204 格实际空气 + 23 格其他可通行内饰）；2,227/2,227 属于 A；物理封闭内部幽灵空气为 0；另有 16 格 A 属于 `OPEN` 群（星封视线闭合但 flood fill 可通外部，不属于物理封闭内部）。
- 冷启动与恢复：192×256×192 区域冷扫 8.5–10.7 s（主线程 chunk 加载；超过 10 s 时会触发 Paper early-warning thread dump）；256³ 岛（A=2666）的 `.sbm` 归档恢复约 27 ms；A=0 的 192 区域在 chunk 已热时扫描约 1–2 s。

> 测量说明：`sync_ms` 包含逐次追踪与 `Queued event batch` 日志；生产环境可关闭 `debug.log-batches` 与 tracking 做 A/B。数据来自单个开发环境，绝对值会随硬件、服务器负载、GC 与 chunk 缓存变化。

---

## 与太空模组的气密与氧气算法对比

依据：[docs/space-mod-algorithm-audit.md](docs/space-mod-algorithm-audit.md)（对 Galacticraft GTNH、Ad Astra、Create: Northstar Redux 与 Starbeam 1.0 的源码/架构静态审计）。该审计没有在同一服务器内运行模组对比基准，模组侧的数字来自源码中的上限与设计，不是同条件实测速度比。

### 问题定义

| | 太空模组 | Starbeam |
|---|---|---|
| 核心问题 | 从制氧机/排气口出发，哪些可呼吸格能被灌到氧气 | 在整域地图里，任意位置属于哪个密封群，该群是否严密 |
| 触发 | 机器周期重扫或分 tick 重扫房间 | 事件驱动增量维护；worker 发布新 revision |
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

- **增量维护替代周期全量 BFS**：单格编辑只处理受影响的候选与局部树/接触闭包；实机玻璃房逐次 engine p50 0.067 ms。模组在下一次周期里重扫服务体积。
- **全区域、任意位置、多群**：不依赖制氧机；同一区域可有任意多个互不相连的房间/管道/夹层；`groups()` 列出全部群。模组通常需要机器，且每个机器只覆盖自己的服务体积。
- **大体积**：200³ 壳 A=7.76M，单格 0.25–0.49 ms、整面破壳热态 158 ms、约 232 MB heap；模组侧服务体积上限通常在千格级。
- **及时性与明确状态**：revision/epoch freshness gate；`PENDING` 明确表示未追上最新改动。模组在周期内改洞时，结果可能滞后一个刷新周期。
- **可编程与可扩展**：Paper 插件 API、多区域、归档、接管 oracle、可视化、审计与逐次追踪；不局限于氧气机器。
- **空闲成本**：没有改动时不做周期扫描。

### Starbeam 没有做到、或不如模组的地方

- **几何精度**：Starbeam 一格一个 `PASSABLE`/`BARRIER`，不能按面区分半砖、楼梯、门、栅栏、树叶或模组方块；模组可以逐面判断。这是最明确的功能差异。
- **玩法语义**：不提供氧气、温度、重力、压力、宇航服、耗氧、破封气流等；这些需要其他玩法插件或基于 Starbeam API 实现。
- **事件覆盖依赖**：模组周期全扫天然看到最新世界；Starbeam 需要 Bukkit 事件、CoreProtect 或 `notifyBlockChanged(s)`。绕过所有通知的修改会在重扫/加载时才被看见。
- **冷启动**：首次加载区域需要完整世界扫描（192×256×192 为 8.5–10.7 s）；大区域可能触发 Paper Watchdog。`.sbm` warm-load（256³ 岛约 27 ms）与懒加载/卸载可以缓解，但冷启动仍比模组重。
- **内存**：Starbeam 用常驻内存换取更新速度；小房间/少量机器时模组更省。200³ 壳操作后约 232 MB；1024³ 稠密页的理论上限约 9 GiB，不能保证任意 1024³ 高密度形状都在 2 GB heap 内运行。
- **平台与活动结构**：Paper 插件，不是 Forge/NeoForge 模组；面向固定世界坐标区域，不跟随 Create 移动 contraption。
- **星封与物理封闭的语义差异**：星封按六向视线定义，不保证 flood fill 封闭；可能出现在 A 中但 flood 可通外部的 OPEN 格（本次玻璃房审计有 16 格）。需要严格物理封闭时，可结合 `/starbeam glass` 的 flood 审计。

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

下表列出不同气密性结构在当前实现中的主要难点、已经采取的处理以及实测表现。数据来自 [SHAPE_BENCH.md](SHAPE_BENCH.md)、[GLASS_HOUSE_AUDIT.md](GLASS_HOUSE_AUDIT.md) 与 [IMPLEMENTATION.md](IMPLEMENTATION.md)。

| 结构特点 | 判定难点 | 当前处理与实测 |
|---|---|---|
| 曲面/异形大空间（球、椭球、卵、岛、多面体） | 边界页 A 稀疏；破壳后 16³ 页内可能被影子列切成多个局部连通块，页级定向失效会触发整域重建 | 按需 `forceDense`；局部连通分量级并行定向（页内标号 → 跨页块图 → 逐块 DFS）；先页级、后分量级。19 形状 `fallback=0`；曲面 truncate/delete 从秒级降到 0.13–1.8 s 总耗时 |
| 巨型整壳/深树（200³，A=7.76M） | 根被删或大面积失封需要重连；DFS 父指针链很深；整面破壳涉及 198 条影子列 | R0 多源 BFS 证书 + 页并行/分量级定向；实体页优先单趟页级；`verify` 使用 O(N) 记忆化路径压缩。baseline 821 ms，单格 0.25–0.49 ms，整面破壳 377 ms 冷 / 158 ms 热 |
| 大群持续增长（玻璃房 A≈2,280） | 封顶、接入新 A 会触发并群、根选择与接触闭包；A 增长后计算量上升 | 2k 级走树路径（`fast reconnect` 下限为 100k A）；候选射线已剪枝；同类替换零更新。A>2000 时 engine p95 0.767 ms（A 501–2000 为 0.20–0.38 ms），热态最大 1.92 ms |
| 大量小群与碎片化（花峰值 110 群、哑铃 64、管道 66；小群 4–17 阶段） | 逐格封顶频繁建群/并群；每群固定成本与边界检查 | 主大群阶段 engine p50 0.059 ms；4–17 小群阶段 p50 0.13–0.24 ms，p95 0.24–0.60 ms；全部 oracle 校验通过 |
| 薄壳、弯曲通道、多腔室（管道网格、蛇形管、花、双房） | 星封为六向视线，弯曲路径可能绕出；管道屏障间会自然围出额外小气穴（管道网格最终 A=7,536、群=21 属真实几何）；OPEN 与 SEALED 群混杂 | 以群边界判定 SEALED/OPEN；`groups()` 列出全部群；`/starbeam glass` 做独立 flood 审计；并群测试 9 格 0.61 ms |
| 开放/半开放结构；星封与物理封闭差异 | 六向星封不保证 flood 封闭；Jupiter 玻璃房审计发现 16 格 A 属于 OPEN 群、不在物理封闭内部；整格模型无法表达半砖等逐面规则 | `/starbeam glass` 报告物理内部、幽灵空气与 A-not-enclosed；`/starbeam viz ghost` 用红点标幽灵空气；OPEN A 仍显示白点。逐面几何需要外部玩法层配合 |
| 冷启动/大区域 | 基线扫描在主线程加载 chunk 并遍历区域；192×256×192 冷扫 8.5–10.7 s；800×256×800 曾触发 Watchdog 终止；map 页随区域增长 | `preload:false`、`preload-owners`、区域可缩小、`.sbm` warm-load（256³/A=2666 恢复 27 ms）、卸载释放内存 |
| 内存与 1024³ 上限 | 1024³ 稠密页理论约 9 GiB；200³ 壳操作后约 232 MB；小房间时比模组占更多内存 | 16³ 页局部稠密/稀疏（少于 24 A 用 hash）；根线按实际尺寸分配；区域可收缩；卸载释放 map/engine/群/worker；AIndex 页局部 |
| 主线程同步 | 事件分类、读取世界、与 map 比较、提交与日志都在主线程；单格批次占 2,473/2,474 | 候选剪枝后 build 0.01–0.05 ms；同类替换零提交；sync p95 0.606 ms；tracking 可关闭 |
| 事件覆盖与一致性 | 依赖 Bukkit 事件、CoreProtect 或通知；FAWE/异步/直接改文件可能绕过；多格事件与重复事件 | `notifyBlockChanged(s)` 幂等；事件下一 tick 读取真实世界比较；UNLOADED 跳过并在加载时扫描；接管模式要求 fresh world scan |

这些问题中，进一步降低大群增长时的 p95、把基线扫描改为异步/分片、减少主线程同步与诊断开销、在更大区域上控制内存，以及更精细的逐面几何，是目前实现仍可改善的方向。相关讨论和改进需要更合适的算法或工程实现。

---

## 当前限制与没有覆盖的地方

- 方块模型是整格二值；不区分半砖、楼梯、门、栅栏、树叶或模组方块的逐面密封。
- 不提供氧气、温度、重力、压力、宇航服、耗氧、破封气流等玩法；这些需要其他插件实现。
- 不跟随 Create 等模组的移动 contraption；区域固定在世界坐标。
- 需要事件/通知覆盖；绕过所有通道的方块改动不会被实时感知。
- 冷启动在主线程同步扫描；大区域会带来明显的启动停顿，并可能触发 Paper Watchdog 告警。
- 1024³ 是单图尺寸上限；稠密页理论内存约 9 GiB，实际可承载的 A 密度受 JVM heap 与形状影响。
- 每区域只有一个写者 worker；多区域可以并行，单区域内部串行。
- 跨区域边界的连通空间不会合并到同一群。
- 没有在同一环境中与太空模组做同条件基准对比；现有模组对比为源码与架构静态审计。
- `selftest` 依赖测试区基线为 0；在有 A 群的区域或测试区不在已加载区域时不适用。
- 接管模式下 `sbm-load` 与 `archiveload` 被禁用，需要 fresh world scan；这是策略与归档绑定的结果。

---

## 仓库结构、构建与测试

```text
starbeam/
├── README.md / README.en.md                       # 简体中文 / English
├── GUIDE.md / MAINTAINING.md / CHANGELOG.md / IMPLEMENTATION.md
├── GLASS_HOUSE_AUDIT.md / SHAPE_BENCH.md          # 实测与审计报告
├── LICENSE / THIRD_PARTY_NOTICES.md
├── benchmarks/                                    # 原始数据与复现说明
├── dist/Starbeam-1.0.jar + SHA256SUMS.txt         # 发布用插件
├── docs/                                          # 设计/ADR、太空模组算法对比
├── tools/rcon.py                                  # 本地 RCON 工具（凭据仅从环境变量读取）
├── starbeam-engine/                               # 纯 Java 17 引擎、归档、运行时、基准
├── starbeam-paper/                                # Paper 插件：区域/事件/API/可视化/审计/追踪/i18n
├── starbeam-core/ starbeam-seal/ starbeam-reference/   # 早期契约与参考实现（legacy）
└── pom.xml
```

```bash
# 需要 JDK 17 与 Maven；首次构建会从公开仓库下载依赖
mvn test                                              # 103 tests: engine 82 + legacy 21
mvn -pl starbeam-paper -am package -DskipTests        # -> starbeam-paper/target/Starbeam-1.0.jar
# 依赖已缓存时可离线：mvn -o test / mvn -o -pl starbeam-paper -am package -DskipTests
```

独立基准（Windows classpath 用 `;`，Linux/macOS 用 `:`）：

```bash
java -Xmx2G -cp 'starbeam-engine/target/classes:starbeam-core/target/classes' dev.starbeam.engine.bench.EngineBench 200 3
java -Xmx3G -cp 'starbeam-engine/target/classes:starbeam-core/target/classes' dev.starbeam.engine.bench.ShapeBench benchmarks/shape-bench.csv
```

- 版本：**1.0**（2026-12-20；多语言属于 1.0）。下一开发版本从 **1.1** 开始。
- 发布与版本流程见 [MAINTAINING.md](MAINTAINING.md)；变更记录见 [CHANGELOG.md](CHANGELOG.md)。
- 贡献指南 [CONTRIBUTING.md](CONTRIBUTING.md)；安全问题 [SECURITY.md](SECURITY.md)。
- CI：`.github/workflows/ci.yml` 在 push/PR 上运行 `mvn -B test`，并上传构建出的插件 jar。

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
- 项目作者：Tenfrend_b。当前版本 1.0，2026-12-20。
