**简体中文** | [English](README.en.md)

# Starbeam / 星芒气密引擎

[![License: GPL v3](https://img.shields.io/badge/License-GPLv3-blue.svg)](LICENSE)
[![Paper](https://img.shields.io/badge/Paper-1.20.1-2b6cb0.svg)](https://papermc.io/)
[![Java](https://img.shields.io/badge/Java-17-orange.svg)](https://adoptium.net/)
[![Version](https://img.shields.io/badge/version-1.1-2f855a.svg)](CHANGELOG.zh-CN.md)

**面向超大跨度气密结构的实时维护与判定引擎**

---

Starbeam 是 Minecraft 生态的气密性判定引擎，以 Paper 为主要平台。它持续维护一片世界区域里的密封空气索引，回答**任意坐标的空气属于哪个密封群、是否严密**，并为其他插件提供查询、区域管理、接管分类、可视化与审计能力。

玩家每放或拆一格方块，引擎只做局部增量更新：室内单格操作 p50 为 0.0086 / 0.0017 ms，门洞关闭引发大群分裂 p50 为 0.585 ms。大跨度结构常驻内存——边长 200 格的正立方体空壳有 7,762,392 格密封空气，只由 2,197 个 16³ 页维护。查询时会附带 revision 时效性：滞后时返回 `PENDING`，不会被当作 `SEALED`。

Starbeam 的核心思路是先找出可能成为气密结构的区域（**星封空气 A 格**：六个方向都遇到屏障的可通行格；A 格六邻接连通成**群**），再在这些区域上做验证与长期维护，把判定成本分摊到每一次修改上。原理与实现见 [docs/10](docs/10-v1.1-architecture.md)、[docs/12](docs/12-round2-algorithms.md)、[ADR-010](docs/adr/ADR-010-tree-free-flood-v1.1.md)。

Starbeam 的气密性探测相较于常规的洪水探测在响应玩家操作上具有无可比拟的及时性，几乎总能在 5 ms 之内响应玩家操作对气密性结构的改造，能充分胜任气密性结构的动态维护，并基于超高性能承载上层玩法。

## 目录

- [快速开始](#快速开始)
- [功能](#功能)
- [适用场景](#适用场景)
- [性能速览](#性能速览)
- [与太空模组的气密与氧气算法对比](#与太空模组的气密与氧气算法对比)
- [Paper 生态中的互补玩法](#paper-生态中的互补玩法)
- [当前限制与边界](#当前限制与边界)
- [仓库结构、构建与测试](#仓库结构构建与测试)
- [文档地图](#文档地图)
- [更新日志](#更新日志)
- [许可与第三方声明](#许可与第三方声明)
- [反馈与交流](#反馈与交流)
- [作者的话](#作者的话)
- [鸣谢](#鸣谢)

---

## 快速开始

### 安装

1. 下载 [dist/Starbeam-1.1.jar](dist/Starbeam-1.1.jar)，大小 422,399 B，SHA256 `68C26293018AEC5240709F4DAACE26B4DF84FEE5ED94EFACCAA2B2F3D39DFB8D`；也可从 Releases 获取或自行构建。`dist/SHA256SUMS.txt` 列出发布产物。
2. 放入 Paper 1.20.1 服务器的 `plugins/`，删除旧的 `Starbeam-*.jar`，避免同时加载多个版本。
3. 启动一次，生成 `plugins/Starbeam/config.yml` 与 `plugins/Starbeam/lang/{zh-CN,zh-TW,en}.yml`。
4. 用 `/starbeam regions`、`/starbeam at <x y z>`、`/starbeam api` 检查运行状态；完整命令见 [GUIDE.md](GUIDE.md)。

升级前备份 `plugins/Starbeam/starmap/` 与 `plugins/Starbeam/group-archive/`。群存档当前为 v2，`.sbm` v2 保持可加载；旧版群存档 v1 需从 `.sbm` 或真实世界重建。兼容说明见 [GUIDE.md](GUIDE.md)。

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

`selftest` 假定测试区位于已加载区域且初始 `A=0`；`status` 与 `regions` 可随时调用；`audit` 与 `auditdeep` 异步返回。现场验收可用 `/starbeam glass`、`/starbeam viz`、`/starbeam at` 与 `/starbeam groups`。

### 环境与兼容性

- **平台**：主目标 Paper 1.20.1（Java 17）；同一 Bukkit 系 jar 覆盖 Spigot、Bukkit、Purpur、Folia。Sponge、Fabric、Forge、NeoForge 有独立适配器，共享同一引擎与 `starbeam-platform` 服务层。
- **MC 版本**：1.20.1 / 1.20.4 / 1.20.6 / 26.1.x–26.3；1.21.x 暂不支持。Java 要求随版本为 17 / 21 / 25。各平台覆盖与验证范围见 [dist/PLATFORMS.md](dist/PLATFORMS.md)。
- **可选集成**：BentoBox/BSkyBlock 按岛绑定、CoreProtect CE 补充事件源；均以 `provided` 编译，不随 jar 分发。Paper 生态专属的 BentoBox/CoreProtect/`island` 集成不适用于其他平台。
- **实机验证**：Paper 1.20.1、Folia 1.20.1、Sponge 1.20.6、Fabric 1.20.1、Forge 1.20.1、NeoForge 已实机验证；其余平台完成编译、单测与结构校验。

---

## 功能

### 对服务器与玩家

- **超大跨度**：区域每轴 16–1024；单个群可含数百万 A 格。逐格建造、拆改、开洞与整批变化走同一维护路径。
- **状态语义**：`SEALED` / `OPEN` / `PENDING` / `UNAVAILABLE`；`PENDING` 表示数据未就绪，不构成安全结论。
- **按岛独立星图**：`regions.mode: islands` 自动为每个存活的 BentoBox 岛建区域；`multi` + `regions.list` 定义显式区域。
- **布局校验**：启动及 BentoBox 创建/重置/改范围后校验岛图完整覆盖保护范围、区域两两不重叠；违反时输出 `Starbeam FATAL` 并关闭服务器。
- **按需加载与卸载**：`preload` 全载；`preload-owners` 按岛主 UUID 预载；其余保持 UNLOADED，需要时加载。`unload` 先保存 `.sbm` 与群存档再释放。
- **策略与接管**：`passable-list` / `barrier-list` 两种分类策略；注册 `BlockStateOracle` 后由 oracle 接管每个坐标的分类。同类替换（PASSABLE→PASSABLE 等）零引擎更新。
- **延迟合并**：worker 积压时事件按坐标合并（`SyncCoalescer`），区域恢复 quiescent 后只读一次最终世界、提交一个最终 diff；不丢位置、不用陈旧状态做 diff。
- **诊断与可视化**：`/starbeam status|regions` 不抢引擎锁，`audit` 与 `auditdeep` 异步执行；`viz` 用粒子显示 A 格与幽灵空气；`glass` 用独立 flood fill 审计物理封闭。
- **逐次性能追踪**：`diagnostics.track-player` 逐次记录放置/拆除，提供 p50/p95/p99、慢点告警与 CSV 导出。
- **多语言**：zh-CN / zh-TW / en；优先级 `STARBEAM_LANG` > `-Dstarbeam.lang` > config `language`。

### 对插件开发者

- **公共 API**：`StarbeamAPI`（Bukkit ServicesManager）：`query` / `verdict` / `isSealed` / `groupAt` / `groups` / `regions` / `regionAt` / `loadRegion` / `unloadRegion` / `registerBlockStateOracle*` / `notifyBlockChanged(s)` / `awaitCurrent` / `requestResync`。
- **归档**：`.sbm` v2 星图与群存档 v2（原子写、严格校验、warm-load、关服自动保存）。
- **事件输入**：Bukkit 方块事件、CoreProtect pre-log 桥与外部通知；FAWE/WorldEdit 等批量修改后调用 `notifyBlockChanged(s)`。
- **多平台**：`starbeam-platform` 提供多区域路由、事件桥、接管 oracle、命令服务、归档、审计与 i18n；共享桥模块 `starbeam-bridge` 提供 `SyncCoalescer` / `FlushPolicy` / `WorldKey`。
- **文档与测试**：架构见 [docs/10](docs/10-v1.1-architecture.md)、[docs/12](docs/12-round2-algorithms.md)、[ADR-010](docs/adr/ADR-010-tree-free-flood-v1.1.md)；使用与集成见 [GUIDE.md](GUIDE.md)；维护与发版见 [MAINTAINING.md](MAINTAINING.md)。仓库共 213 个自动测试。

---

## 适用场景

Starbeam 最理想的环境是**星图大部分为空**的世界：区域里绝大部分格子是 `PASSABLE`、屏障稀疏——空岛、开放空气中的基地、太空舱。起决定作用的是星图分布本身：只要大多数方块可通行，地表是虚空、水面还是被归为可通行的岩土，对算法没有区别。

如果绝大多数方块被归为 `BARRIER`（比如把整个地表归为屏障），判定仍然工作，但冷启动、内存与每页复杂度都会上升，且当前数据全部来自空岛类世界与几何基准，密集屏障地形尚无独立实测。使用前先以 `/starbeam perf`、`/starbeam glass` 实测开销，再决定区域大小、加载策略与分类策略。

---

## 性能速览

> 完整数据与口径：[ROUND2_PERF_SUMMARY.md](benchmark-suite/results/v1.1/ROUND2_PERF_SUMMARY.md)、[ROUND2_BENCH.md](benchmark-suite/results/v1.1/ROUND2_BENCH.md)、[SCENARIOS.md](benchmark-suite/results/v1.1/SCENARIOS.md)。能力边界：[DEGRADATION.md](benchmark-suite/results/v1.1/DEGRADATION.md)。数据可靠性审计（数值核对、口径与来源，2026-12-22）：[PERF_DATA_AUDIT.md](benchmark-suite/results/v1.1/PERF_DATA_AUDIT.md)。单格操作 n=1000 补充样本与协议：[n1000_samples.csv](benchmark-suite/results/v1.1/round2_n1000_supplement/n1000_samples.csv)、[protocol.txt](benchmark-suite/results/v1.1/round2_n1000_supplement/protocol.txt)。

一个边长 200 格的正立方体空壳拥有 7,762,392 个 A 格。Starbeam 用 2,197 个 16³ 页与 2,197 个 ownership block 来维护它

以下为纯引擎探针耗时，不含 tick 调度、事件桥与网络；p50/p95/p99 是单次操作耗时，总耗时是整段流程累计。

| 操作 | n | 单次操作 p50 / p95 / p99 | 总耗时 |
|---|---:|---|---:|
| 室内放 1 格方块，A−1 | 1000 | **0.0086 / 0.0162 / 0.0400 ms** | 10.60 ms |
| 室内拿走 1 格方块，A+1 | 1000 | **0.0017 / 0.0033 / 0.0088 ms** | 2.14 ms |
| 在外壳上挖一个方块 | 1000 | **1.22 / 2.25 / 3.35 ms** | 1,417 ms |
| 把挖掉的方块补回 | 1000 | **0.150 / 0.298 / 0.458 ms** | 169.2 ms |
| 门洞关闭，1 格 A− 引起大群分裂 | 1000 | **0.585 / 1.29 / 1.84 ms** | 695.0 ms |
| 门洞打开，1 格 A+ 引起两个大群合并 | 1000 | **0.0178 / 0.0385 / 0.0773 ms** | 21.75 ms |
| 整面隔墙逐块砌，39,204 步 | 39,204 | **0.0259 / 0.0524 / 0.1112 ms** | 1,579 ms |
| 整面隔墙逐块拆，39,204 步 | 39,204 | **0.0079 / 0.0144 / 0.0527 ms** | 526.6 ms |
| 在群中随机放置方块：32³ 方盒 1,500 步 | 1,500 | **0.0036 / 0.0124 / 0.0207 ms** | 7.28 ms |
| 在群中随机放置方块：64³ 空壳 600 步 | 600 | **0.0083 / 0.0168 / 0.0279 ms** | 6.19 ms |
| 逐块外壳搭 `shell64`，23,064 步 | 23,064 | **0.0032 / 0.0232 / 0.0343 ms** | 135.8 ms |
| 逐块外壳拆 `shell64`，23,064 步 | 23,064 | **0.0016 / 0.2267 / 0.3340 ms** | 748.4 ms |

- **单格操作**进入亚毫秒：室内放/拆一格 p50 0.0086 / 0.0017 ms；门洞关闭引发 `shell200` 大群分裂 p50 0.585 ms（n=1000）。
- **整批操作**：整面隔墙（39,204 格）一批砌 p50 1,227 ms、一批拆 p50 68.4 ms；单管 3×3 截面整批切断 p50 0.116 ms（压力 ×40）。
- **生命周期**（`shell200`，A=7,762,392）：一次性建索引 p50 662 ms；逐格创建 235,224 格共 5.59 s；整批拆除 22.1 s；逐格拆除 111.9 s（重尾来自 flood 与页重建）。
- **Paper 实机**（1.20.1 / JDK 17 / 2 GB heap）：180 秒每 tick 高频编辑共 3,617 次操作、1,851,904 次改动，pending 峰值 39,203，0 watchdog、oracle 全部通过；详见 [stress-live/REPORT.md](benchmark-suite/results/v1.1/stress-live/REPORT.zh-CN.md)。
- **独立复核**：最终引擎全量 247.9 s，21,066 行 CSV 记录；`verify()` 833 次全部通过，引擎 oracle 138 次与独立 oracle 3,746 次全部一致。

### Brick-HDT 判定核心（v1.1 融合）

2026-12-25 起，`starbeam-engine` 新增紧凑的 Brick-HDT airtightness 判定后端（`dev.starbeam.engine.brick`）：
32³ brick 端口摘要 + 全动态 HDT 连通性，并在其上加入 **懒 16³ 子砖两级摘要、热路径无分配合并、混合世界并行初建**。
在同机配对基准中，512³/1024³ 单格更新 mean 分别 **0.244 / 0.242 ms**（airtight-engine 0.341 / 0.361 ms），
9 个批量场景 mean 全部领先，初始堆占用 68 / 212 MiB 与 airtight 持平；独立逐格对照 **803,198 项检查通过**，
全 reactor **369 tests / 0 fail**。报告与复跑命令见
[benchmark-suite/results/v1.1/brick-hdt/REPORT.md](benchmark-suite/results/v1.1/brick-hdt/REPORT.md)。
既有 `SealEngine` 的 A/群/边界/归档与双存档能力保持不变；Brick-HDT 核心作为大世界 airtightness-only 判定后端
一并提供（standalone 命令 `brickbench`、`brickbatch`、`brickselftest`）。

---

## 与太空模组的气密与氧气算法对比

| | 多数太空模组 | Starbeam |
|---|---|---|
| 起点 | 从制氧机或气源向外做洪水探测 | 先找出星封候选区域，再验证并长期维护 |
| 触发 | 机器周期重扫或分 tick 重扫 | 事件驱动增量维护；积压时合并 pending，恢复后一次最终 diff |
| 范围 | 由机器与配置决定，通常有服务上限 | 每区域每轴 16–1024，可多区域多岛；单群可达数百万 A 格 |
| 几何 | 按面判定，半砖、楼梯、门、栅栏、树叶可逐面处理 | 整格二值 `PASSABLE` / `BARRIER` |
| 玩法 | 氧气、温度、重力、宇航服等一体化 | 只做密封几何与索引/API；不产氧、不耗氧 |

Starbeam 的空闲成本：没有改动时不安排周期重扫，但星图、群索引与页结构常驻内存，会增大内存占用。完整模组数据与最小上限矩阵见 [kernel-mincap-all/REPORT.md](benchmark-suite/results/kernel-mincap-all/REPORT.zh-CN.md)。

职责划分：模组解决带机器、带玩法上限的局部氧气服务；Starbeam 解决整片区域的实时增量密封索引与可编程查询。逐面几何、氧气玩法与零冷启动上模组更直接；持续编辑的大空间、多房间、多岛与 API 场景是 Starbeam 的强项。

---

## Paper 生态中的互补玩法

除 BentoBox 与 CoreProtect 外，其余插件不是 Starbeam 的依赖，也没有随仓库分发。

| 插件 / 玩法 | 衔接方式 |
|---|---|
| **BentoBox + BSkyBlock / AcidIsland** | 内置可选集成：`regions.mode: islands` 自动为存活岛建独立星图，监听创建/重置/范围变化，支持 `preload-owners` |
| **CoreProtect (CE)** | 内置可选集成：`CoreProtectPreLogEvent` 作为补充触发源，下一 tick 读真实世界同步，与 Bukkit 事件幂等 |
| **FastAsyncWorldEdit / WorldEdit** | API 层：批量粘贴/替换/删除后调用 `notifyBlockChanged(s)` |
| **Oxygen System / Cosmonautics 等太空玩法** | API 层：处理氧气、温度、重力与破封伤害；用 `query` / `awaitCurrent` 判断气密，用 `groups()` 按舱室分配 |
| **PlaceholderAPI** | API 层：基于 `StarbeamAPI` 自写 expansion，把状态暴露给计分板、Tab 或聊天 |
| **LuckPerms / Vault** | 以 `query` / `awaitCurrent` 作为权限或扣费条件；`starbeam.admin` 控制管理命令 |
| **Towny / GriefPrevention / Lands / Residence** | API 层：按领地边界创建/加载/卸载星图；当前自动绑定只针对 BentoBox |
| **Slimefun / 家具与装饰类插件** | 用 `barrier-list` 精确列出外壳材料，或用 `BlockStateOracle` 区分外壳与内饰（内饰替换零引擎更新） |
| **Chunky / spark** | 运维：Chunky 预生成 chunk；spark profile 主线程与 worker，配合 `/starbeam perf` 定位慢点 |
| **EssentialsX** | 无硬耦合，可组合气密基地传送门或安全区玩法 |

---

## 当前限制与边界

- 方块模型是整格二值；不区分半砖、楼梯、门、栅栏、树叶或模组方块的逐面密封。
- 不提供氧气、温度、重力、压力、宇航服、耗氧、破封气流等玩法；这些需要其他插件基于 API 实现。
- 不跟随 Create 等模组的移动 contraption；区域固定在世界坐标。
- 依赖事件与通知覆盖；绕过所有通道的改动不会实时感知。`PENDING` 只反映已接受但未落定的变更。
- 星封按六向视线定义，不保证 flood fill 封闭；需要严格物理封闭时可结合 `/starbeam glass` 的 flood 审计。
- 冷启动在主线程同步扫描；大区域会带来启动停顿，可能触发 Paper Watchdog 告警。
- 1024³ 是单图上限；稠密页理论内存约 9 GiB，实际可承载的 A 密度受 JVM heap 与形状影响。
- 每区域只有一个写者 worker；多区域可并行，单区域内部串行。跨区域边界的连通空间不会合并到同一群。
- 群存档 v1 无离线迁移工具；`TOPOLOGY_PENDING` 与 `BOUNDARY_PENDING` 未启用。验证范围与剩余性能成本详见 [DEGRADATION.md](benchmark-suite/results/v1.1/DEGRADATION.md) 与 [ROUND2_BENCH.md](benchmark-suite/results/v1.1/ROUND2_BENCH.md) §11。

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
mvn -o -q clean package                        # clean build；产物 target/ 与 dist/ 同源
```

- 当前版本 1.1；引擎源码 `SealEngine.java` SHA256 `31E585687CEB82BD69CDE2E840C839E3CF665F5AB06F458DFB472CE5CC91D206`。
- 无服务端宿主：`java -jar dist/Starbeam-1.1-standalone.jar smoke|bench|geometries|extreme|serve|run`，详见 [starbeam-standalone/README.zh-CN.md](starbeam-standalone/README.zh-CN.md)。
- 基准数据与校验：`benchmark-suite/results/v1.1/`；逐文件 SHA-256 与校验/还原方法见 [RAW_DATA.zh-CN.md](benchmark-suite/results/RAW_DATA.zh-CN.md)。CI 在 push/PR 上运行 `mvn -B test` 并上传插件 jar。

---

## 文档地图

下表与正文直接引用的文档均提供中文版和英文版；每篇顶部可切换语言。多数文档以 `*.md` 为中文、`*.en.md` 为英文；原文为英文的报告以 `*.md` 为英文、`*.zh-CN.md` 为中文。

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
| 无服务端宿主、R512、场景命令 | [starbeam-standalone/README.zh-CN.md](starbeam-standalone/README.zh-CN.md)、`starbeam-standalone/results/` |
| 模组最小上限矩阵 17×4 | [kernel-mincap-all/REPORT.md](benchmark-suite/results/kernel-mincap-all/REPORT.zh-CN.md) |
| 几何探针与页拓扑统计 | [PAGE_TOPOLOGY.md](benchmark-suite/results/v1.1/PAGE_TOPOLOGY.md) |
| 不同结构的特点与判定难点 | [PAGE_TOPOLOGY.md](benchmark-suite/results/v1.1/PAGE_TOPOLOGY.md)、[ROUND2_PERF_SUMMARY.md](benchmark-suite/results/v1.1/ROUND2_PERF_SUMMARY.md)、[SCENARIOS.md](benchmark-suite/results/v1.1/SCENARIOS.md) |
| Paper 实机记录 | [live-smoke/REPORT.md](benchmark-suite/results/v1.1/live-smoke/REPORT.zh-CN.md)、[stress-live/REPORT.md](benchmark-suite/results/v1.1/stress-live/REPORT.zh-CN.md) |
| 版本历史与升级提示 | [CHANGELOG.zh-CN.md](CHANGELOG.zh-CN.md) |
| 太空模组对比的审计记录 | [docs/space-mod-algorithm-audit.md](docs/space-mod-algorithm-audit.md) |
| 1.0 时期历史记录 | [SHAPE_BENCH.md](SHAPE_BENCH.md)、[GLASS_HOUSE_AUDIT.md](GLASS_HOUSE_AUDIT.md)、[benchmarks/README.zh-CN.md](benchmarks/README.zh-CN.md) |

---

## 更新日志

版本历史、每轮变更与升级提示见 [CHANGELOG.zh-CN.md](CHANGELOG.zh-CN.md)。

---

## 许可与第三方声明

- Starbeam 源码与文档采用 **GNU GPL v3.0 or later**（`GPL-3.0-or-later`）；见 [LICENSE](LICENSE)。Copyright (C) 2026 Tenfrend_b and Starbeam contributors。
- 仓库不包含第三方 jar；Maven 从 PaperMC、CodeMC（BentoBox）与 PlayPro（CoreProtect）解析依赖。BentoBox 与 CoreProtect 以编译期 `provided` 方式可选集成。完整第三方组件与许可证见 [THIRD_PARTY_NOTICES.zh-CN.md](THIRD_PARTY_NOTICES.zh-CN.md)。
- 太空模组对比基于各项目公开源码的静态审计，未复制或再许可其代码；固定 commit 与引用见 [docs/space-mod-algorithm-audit.md](docs/space-mod-algorithm-audit.md)。

---

## 反馈与交流

- 使用问题、可复现的配置与日志、文档修正或代码改动，可以通过 Issue 或 Pull Request 提出；提交前请阅读 [CONTRIBUTING.zh-CN.md](CONTRIBUTING.zh-CN.md)。
- 安全相关问题请按 [SECURITY.zh-CN.md](SECURITY.zh-CN.md) 私下报告，不要公开包含利用细节的 Issue。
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
