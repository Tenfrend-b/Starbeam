**简体中文** | [English](THIRD_PARTY_NOTICES.md)

# 第三方声明与许可选择

Starbeam 自身的源代码与文档以 **GNU GPL v3.0 或更高版本**（`GPL-3.0-or-later`）许可；见 [LICENSE](LICENSE)。  
Copyright (C) 2026 Tenfrend_b and Starbeam contributors.

## 为什么选择 GPL-3.0-or-later？

Starbeam 是一个 Paper 插件。Paper/Paper API 采用 GPL-3.0，因此采用 GPL-3.0-or-later 的插件与主要平台毫无疑义地兼容，并使项目留在作者能够接受的最开放的 copyleft 生态中。可选集成是编译期 `provided` 依赖，**不会打包**进 Starbeam jar。它们的许可与以 GPL-3.0-or-later 发布 Starbeam 兼容：

| 组件 | 关系 | 许可 | 源码 / 许可参考 |
|---|---|---|---|
| Paper API 1.20.1 | 编译期 `provided`；运行时由 Paper 服务器提供 | GPL-3.0 | <https://github.com/PaperMC/Paper> · <https://github.com/PaperMC/Paper/blob/master/LICENSE.md> |
| BentoBox 2.4.0 (`world.bentobox:bentobox`) | 可选编译期 `provided`；仅在安装 BentoBox 时加载 | EPL-2.0 | <https://github.com/BentoBoxWorld/BentoBox> · <https://github.com/BentoBoxWorld/BentoBox/blob/master/LICENSE> |
| BSkyBlock | 可选服务器插件（BentoBox 游戏模式）；代码中不链接 | EPL-2.0 | <https://github.com/BentoBoxWorld/BSkyBlock> |
| CoreProtect 25.0 (`net.coreprotect:coreprotect`) | 可选编译期 `provided`；仅在安装 CoreProtect 时加载 | Artistic-2.0 | <https://modrinth.com/plugin/coreprotect> · <https://github.com/PlayPro/CoreProtect> |
| JUnit Jupiter 5.12.2 | 仅测试（`test` 作用域）；不分发 | EPL-2.0 | <https://github.com/junit-team/junit5> |
| Maven 插件（compiler/surefire/shade/jar/resources） | 仅构建期；不分发 | Apache-2.0（大部分） | <https://maven.apache.org/> |

本仓库不再分发任何第三方 jar 文件。原先本地用于离线构建的 `libs/` 目录（BentoBox/CoreProtect jar）已从公开树中移除；Maven 会从 [`starbeam-paper/pom.xml`](starbeam-paper/pom.xml) 中声明的仓库解析这些构件：

- PaperMC：<https://repo.papermc.io/repository/maven-public/>
- BentoBoxWorld（通过 CodeMC）：<https://repo.codemc.io/repository/bentoboxworld/>
- CoreProtect (PlayPro)：<https://maven.playpro.com>

如果你 fork 并重新分发修改过的 Starbeam jar，你仍需自行负责遵守 GPL-3.0-or-later（提供源码、保留声明）以及你所链接的任何可选插件的许可。对 GPL-3.0 Paper API 的链接是作为可选、非打包的服务器插件集成进行的。

## 算法对比来源（未复制代码）

[README.md](README.md) 与 [docs/space-mod-algorithm-audit.md](docs/space-mod-algorithm-audit.md) 中对太空模组的对比，是对各自独立开源项目的静态源码/架构审计。它们的源码未在此打包或重新许可。固定 commit 与文件级引用见审计附录：

- Galacticraft (GTNH)：<https://github.com/GTNewHorizons/Galacticraft>
- Ad Astra：<https://github.com/terrarium-earth/Ad-Astra>
- Create: Northstar Redux：<https://github.com/Astronauts-of-Create/Northstar-Redux>

它们的许可适用于它们自己的代码，不因本对比而改变。如果你从这些项目复制任何代码，请先检查其许可。

## 生态名称

BentoBox、BSkyBlock、CoreProtect、Paper、FastAsyncWorldEdit、WorldEdit、PlaceholderAPI、LuckPerms、Vault、EssentialsX、Chunky、spark、Towny、GriefPrevention、Lands、Residence、Slimefun、Oxygen System、Cosmonautics 及其他名称是其各自项目/作者的商标。Starbeam 提及它们仅用于描述可选集成与互补玩法；除非另有说明，Starbeam 与它们没有关联，也未获其认可。
