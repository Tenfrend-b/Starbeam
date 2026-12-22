**简体中文** | [English](PLATFORMS.en.md)

# Starbeam 平台与 MC 版本矩阵

当前版本 **1.1**。**Paper 是最主要的目标平台与验证基准**；Paper 的完整功能由平台无关的 `starbeam-platform` 服务层承载，并同等提供给 Bukkit 系与 Sponge、Fabric、Forge、NeoForge 适配器：多区域与路由、区域加载/卸载、完整方块事件桥与延迟合并、接管模式 `BlockStateOracle` 全链路、查询/群/新鲜度、群存档 v2 与 `.sbm` v2、审计、逐次性能追踪、管理员命令集、i18n、玻璃房审计与可视化。各平台差异仅在宿主胶水层：世界读写、事件、调度、命令发送、粒子、配置目录。Paper 生态特有的 BentoBox/CoreProtect/`island` 集成不适用于其他平台，其余核心功能对等。

本表与实际二进制以 `dist/platforms/` 和 `dist/SHA256SUMS.txt` 为准；各平台详细功能/限制/实机证据见 `platforms/<family>/README.md` 与 `SMOKE-RESULTS.md`。

## 1. 总矩阵

| 平台族 | 加载器 / 服务端 | MC 1.20.1 | 1.20.4 | 1.20.6 | 26.1.2 | 26.2 | 26.3 |
|---|---|---|---|---|---|---|---|
| Bukkit 系 | Paper、Spigot、Bukkit、Purpur、Folia | ✅ 实机 Paper + Folia | ✅ 编译 | ✅ 编译 | ✅ 编译 | ✅ 编译 | ✅ 编译 |
| Sponge | SpongeAPI / SpongeVanilla | ✅ 编译+单测 | ✅ 编译+单测 | ✅ 实机完整命令 | ✅ 编译+单测 | ✅ 编译+单测 | ✅ 编译+单测 |
| Fabric | Fabric Loader + Fabric API | ✅ 实机 runServer 30/30 | ✅ 编译 | ✅ 编译 | ✅ 编译 | ✅ 编译 | ✅ 编译 |
| Forge | Forge | ✅ 实机 51 PASS | ✅ 编译 | ✅ 编译 | ✅ 编译 | ✅ 编译* | ✅ 编译 |
| NeoForge | NeoForge | ✅ 实机完整 | ✅ 实机 quick | ✅ 实机 quick | ✅ 实机 quick | ✅ 实机 quick | ✅ 实机完整 |

- **不包含 1.21.x**。
- `26.1.x` 使用 `26.1.2` 构建；没有提供 26.1.0/26.1.1 单独包。
- Java 要求：1.20.1、1.20.4 为 Java 17；1.20.6 为 Java 21；26.x 为 Java 25（运行服务端）。Bukkit 系 26.x 的 Spigot API 工件为 Java 17 字节码，可在 JDK 21 编译。
- 实机 = 真正启动对应服务端并跑命令/事件/查询/审计/关闭验证。编译 = 编译打包并通过 jar 结构/版本/资源静态校验；不等于完整实机验证。Paper 1.20.1 是主基准。
- `*` Forge 26.2：本机官方安装器两次在下载处卡住，使用镜像/同版官方类与 26.2 universal 编译打包，标为 compile-only；其余 5 个 Forge 版本用各自安装工具链。

## 2. 分发文件

- **Bukkit 系**，每个 MC 版本同一个 jar 覆盖 Paper、Spigot、Bukkit/CraftBukkit、Purpur、Folia：
  - `dist/platforms/bukkit/Starbeam-1.1-bukkit-mc1.20.1.jar`（与 `dist/Starbeam-1.1.jar` 相同）
  - `...-mc1.20.4.jar`、`...-mc1.20.6.jar`、`...-mc26.1.2.jar`、`...-mc26.2.jar`、`...-mc26.3.jar`
- **Sponge**：`dist/platforms/sponge/Starbeam-1.1-sponge-mc<version>.jar`，6 个版本。
- **Fabric**：`dist/platforms/fabric/Starbeam-1.1-fabric-mc<version>.jar`，6 个版本。
- **Forge**：`dist/platforms/forge/Starbeam-1.1-forge-mc<version>.jar`，6 个版本。
- **NeoForge**：`dist/platforms/neoforge/Starbeam-1.1-neoforge-mc<version>.jar`，6 个版本。
- **无服务端宿主**：`dist/Starbeam-1.1-standalone.jar`。

共 30 个平台/版本专用 jar，加上 Paper 主 jar 与 standalone 宿主；`dist/SHA256SUMS.txt` 列出全部校验值。

## 3. 各平台验证与实现要点

### Bukkit 系（Paper / Spigot / Bukkit / Purpur / Folia）

- `starbeam-paper` 只编译依赖 Spigot/Bukkit API，`io.papermc` 类引用为 0；`plugin.yml` 含 `folia-supported: true`，各版本 `api-version` 精确匹配。
- 完整 Paper 功能保留：多区域、群存档 v2、`.sbm`、可视化、审计、逐次追踪、BentoBox/CoreProtect 可选集成、完整命令集。
- **Folia 实机通过**：world 读写按坐标路由到 owning region thread；`RegionScheduler` 加载 chunk 后扫描/编辑，global 线程汇总与提交；事件队列 + global flush；命令/可视化/审计/存档/关服预保存均已适配。真实 Folia 1.20.1 上 baseline 扫描、selftest 8/8、room9、at、auditdeep、区域线程事件同步、save、glass、notify、stop 全部通过。
- 实机：Paper 1.20.1 与 Folia 1.20.1。Spigot/Bukkit/Purpur 与其余 MC 版本只做编译/静态验证；未逐平台启动。
- 限制：Folia 仅单 region、无真实玩家客户端的 viz 路径实测；BentoBox/CoreProtect 未在 Folia 验证。

### Sponge

- 6 个版本全部编译+16 项单测通过；1.20.6 在真实 SpongeVanilla 11.0.0 上跑通 57 条命令：多区域、`build`/`set`/`break`、`selftest` 8/0、oracle demo（epoch 3→4→5、同一世界状态因接管分类变更而 OPEN/SEALED 切换）、存档 v2、`.sbm`、`audit`/`auditdeep`、`glass`、perf CSV、viz sink、pause/resume、reload、stop 优雅退出。
- 完整接入 `PlatformService`；`ChangeBlockEvent.Post` 覆盖全部 transaction receipt；Sponge 粒子 sink；Paper 兼容 config.yml（`islands` 只支持显式 `multi`，无 BentoBox 自动发现与 `island` 命令，CoreProtect 不适用）。
- 实机：仅 1.20.6；其余 5 版本编译/单测/结构检查。26.x 对应 SpongeAPI 19/20/21 SNAPSHOT（记录解析版本）。

### Fabric

- 6 个版本全部构建；1.20.1 在真实 Fabric dev server 上 30/30 smoke 通过：启动扫描、Mixin 对 `LevelChunk.setBlockState` 的全服务端写入监听（RCON `setblock` 3ms 内被查询到，无需玩家事件）、完整 `/starbeam` 命令、多区域、oracle demo、群存档、`.sbm` 367B、perf、glass、viz、audit、stop。
- 星图与屏障类型均可用 `config/starbeam-fabric.properties` 设置：`starbeam.fabric.regions` / `region.<id>.*` 声明独立星图；`starbeam.fabric.policy.mode` 为 `passable-list`（默认，空气 + `extra-passable` 可通行，其余屏障）或 `barrier-list`（仅 `barrier-list` 中列出的方块是屏障），两个名单均为逗号分隔的注册名，对全部区域生效。8 项策略/配置单测通过；1.20.1 实机 `barrier-list=glass,white_stained_glass,tinted_glass,glass_pane` 下玻璃壳内 SEALED、石头壳内 OPEN，`oracle demo on/off` 可覆盖并恢复。
- 1.20.x 重映射为 intermediary；26.x 使用官方 Mojang 映射、Loom 非 remap 插件（MC 26.x 已去混淆）。完整共享服务层内嵌。
- 实机：1.20.1；其余 5 版本编译+jar 静态校验。无真实玩家客户端/粒子目视验证；玩家事件覆盖依赖 Mixin + 事件 + watcher 组合。

### Forge

- 6 个版本全部构建；1.20.1 在真实 Forge 47.4.0 上 51 PASS / 0 FAIL：事件路径（fill/破顶/补回/放石/恢复）、命令、群存档、`.sbm` load/verify、oracle demo on/off（epoch 变化）、selftest 8/0、perf、glass、viz、audit/auditdeep、stop。
- 1.20.1/1.20.4 使用 SRG 名；1.20.6/26.x 使用 Mojang 名（26.x 单独源码集：EventBus 7、Identifier、PermissionSet 等）；`BreakEvent`/`EntityPlaceEvent`/`NeighborNotifyEvent`/`FluidPlaceBlockEvent`/`Explosion.Detonate`/`Piston.Post`，并带轮询兜底。完整共享服务层内嵌。
- 实机：1.20.1；1.20.4、1.20.6、26.1.2、26.3 编译；26.2 compile-only（见矩阵 `*`）。

### NeoForge

- **6/6 全部在真实 NeoForge 专用服务端启动、加载、运行完整命令并优雅关闭**：1.20.1（legacy Forge-47 fork/SRG）、1.20.4、1.20.6、26.1.2、26.2、26.3。
- 完整共享层：多区域、完整 Brigadier `/starbeam` 命令、事件 Break/Place/NeighborNotify/Explosion + 轮询兜底（已验证 `events=false` + `/fill` 的 poll 检出）、oracle demo（同一世界不同分类 OPEN/SEALED 与 epoch 切换）、群存档 v2、`.sbm` load/verify、断墙 `archiveload` fail-closed、失败基线拒绝、玻璃房审计、viz 粒子（1.20.1 无映射时回退数据）、perf CSV、i18n、selftest、audit/auditdeep。
- 限制：仅主世界；真实玩家事件/粒子目视未实测（headless）；`viz` 每次命令发一次粒子；poll 默认关。

## 4. 共同引擎与平台边界

- **同一套引擎**：`starbeam-engine` 的星图、A/B/SEALED 语义、页/块图/快否定/两级归属、群存档 v2、`.sbm` v2 在所有平台共享。
- **同一套服务层**：`starbeam-platform` 提供多区域、事件桥、接管 oracle、命令、存档、审计、perf、i18n、玻璃房审计与可视化数据；各适配器已全部接入，不再有单区域/无命令/无存档的桥接级分发。
- **接管模式语义统一**：世界事件 → 星图接收并维护候选结构 → 星图通过 `BlockStateOracle` API 询问该位置应记为 `PASSABLE` 还是 `BARRIER`；注册/注销触发所有已加载区域重扫与 epoch 变化，查询在重扫完成前返回 `PENDING`，绝不返回陈旧 `SEALED`。API 入口：Bukkit `StarbeamAPI`，Sponge `StarbeamSponge.api()/service()`，Fabric `StarbeamFabric.api()/service()`，Forge `StarbeamForge.api()/service()`，NeoForge `StarbeamNeoForge.api()/service()`。
- **Paper 专属集成**：BentoBox/BSkyBlock 自动按岛绑定、CoreProtect CE 事件源、`/starbeam island`、完整 Folia 已有；其他平台没有对应插件生态时不强行伪造，但核心功能、命令、接管与存档接口对等。
- **验证范围**：Paper 1.20.1、Folia 1.20.1、Sponge 1.20.6、Fabric 1.20.1、Forge 1.20.1、NeoForge 6/6 已完成实机；其余为编译/单测/结构验证，未逐一启动实机。所有平台与版本均未包含 1.21.x。
