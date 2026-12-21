# Starbeam 平台与 MC 版本矩阵

当前版本 **1.1**。**Paper 是最主要的目标平台与验证基准**；其他平台属于同源分发适配，不保证全部功能与实机验证。本文列出目标覆盖范围、分发目录与验证边界。具体文件以 `dist/platforms/` 下的二进制与 `SHA256SUMS.txt` 为准。

## 1. 覆盖目标

| 平台族 | 加载器 / 服务端 | 目标 MC 版本 | 分发形式 |
|---|---|---|---|
| Bukkit 系 | Paper、Spigot、Bukkit、Purpur、Folia | 1.20.1、1.20.4、1.20.6、26.1.x、26.2、26.3 | 每个 MC 版本一个通用 jar，同时覆盖 5 个 Bukkit 系平台 |
| Sponge | SpongeAPI | 1.20.1、1.20.4、1.20.6、26.1.x、26.2、26.3 | 独立 Sponge 插件 jar |
| Fabric | Fabric Loader + Fabric API | 1.20.1、1.20.4、1.20.6、26.1.x、26.2、26.3 | 独立 Fabric mod jar |
| Forge | Forge | 1.20.1、1.20.4、1.20.6、26.1.x、26.2、26.3 | 独立 Forge mod jar |
| NeoForge | NeoForge | 1.20.1、1.20.4、1.20.6、26.1.x、26.2、26.3 | 独立 NeoForge mod jar |

- **不包含 1.21.x**。
- `26.1.x` 以平台实际可用的 26.1 线构建为准；Paper 当前取 `26.1.2`，Bukkit 系 jar 以 `mc26.1.2` 标记。
- Java 要求：1.20.1 / 1.20.4 为 Java 17，1.20.6 为 Java 21，26.x 为 Java 25。

## 2. Bukkit 系通用 jar

同一个 jar 在同一 MC 版本下覆盖 Paper、Spigot、Bukkit/CraftBukkit、Purpur 与 Folia。Folia 通过反射调度适配器使用 GlobalRegionScheduler / AsyncScheduler；属于尽力支持，不等同于完整的区域线程重构。

| MC 版本 | 文件 |
|---|---|
| 1.20.1 | `dist/platforms/bukkit/Starbeam-1.1-bukkit-mc1.20.1.jar`，也是根目录 `dist/Starbeam-1.1.jar` |
| 1.20.4 | `dist/platforms/bukkit/Starbeam-1.1-bukkit-mc1.20.4.jar` |
| 1.20.6 | `dist/platforms/bukkit/Starbeam-1.1-bukkit-mc1.20.6.jar` |
| 26.1.2 | `dist/platforms/bukkit/Starbeam-1.1-bukkit-mc26.1.2.jar` |
| 26.2 | `dist/platforms/bukkit/Starbeam-1.1-bukkit-mc26.2.jar` |
| 26.3 | `dist/platforms/bukkit/Starbeam-1.1-bukkit-mc26.3.jar` |

**验证范围**：Paper 1.20.1 实机冒烟通过。其余 MC 版本完成编译与静态适配；未逐个启动 Paper/Spigot/Bukkit/Purpur/Folia 服务端验证。Paper 生态可选集成 BentoBox/CoreProtect 仅在 Bukkit 系可用。

## 3. Sponge、Fabric、Forge、NeoForge 适配器

适配器由纯 Java `starbeam-engine` 与 `starbeam-platform` 宿主 API 构成，并各自提供该平台的加载入口、世界读取、方块变化事件、服务器 tick 与 `StarbeamPlatformAPI`。接管模式（`BlockStateOracle`）在所有适配器中均可用；外部模组可通过平台 API 的 `notifyBlockChanged(s)`、查询与接管接口接入。对于事件覆盖不完整的修改，使用通知 API 或本地桥接。

- 分发文件位于 `dist/platforms/sponge/`、`dist/platforms/fabric/`、`dist/platforms/forge/`、`dist/platforms/neoforge/`。
- 各目录中点名的 MC 版本即本轮实际构建出的版本；未提供的版本不要视为已支持。
- 这些适配器属于**非 Paper 分发版本**，不保证 Paper 版本的全部功能（多区域、群存档、完整命令、可视化、审计等），未进行实机全量验证。Paper 仍是功能与性能的基准。

## 4. 验证边界摘要

| 项目 | 状态 |
|---|---|
| Paper 1.20.1 | 完整功能，实机冒烟与自动测试通过 |
| Bukkit 系其他 MC 版本 | 同源通用 jar，编译通过；未逐版本实机验证 |
| Spigot / Bukkit / Purpur | 与 Paper 共用同版本 jar，按 Spigot API 编译；未逐平台实机验证 |
| Folia | 调度层反射适配；未实机验证，属于尽力支持 |
| Sponge / Fabric / Forge / NeoForge | 提供适配器与独立 jar；编译与结构检查；未逐一实机全量验证 |
| 无服务端宿主 | `dist/Starbeam-1.1-standalone.jar`，已有 17 形状与 R512 实测 |

## 5. 平台差异与限制

- Paper 插件保留完整命令、区域管理、群存档、`.sbm`、可视化、审计、逐次追踪、BentoBox/CoreProtect 集成。
- 非 Paper 适配器当前定位为**桥接级宿主**：单区域、tick 驱动、初始全量扫描；不包含 Paper 的多区域路由、群存档、完整命令系统与可视化。可接管分类、查询、群列表与通知。
- 所有平台共用同一套引擎、A/B/SEALED 语义与 B 格定义；跨平台差异只在宿主适配层。
