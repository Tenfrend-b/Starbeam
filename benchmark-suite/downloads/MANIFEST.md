# 下载清单（MANIFEST）

> Starbeam vs 太空模组 benchmark · 模组端实机依赖 · 收集日期 **2026-12-20**（本机时钟，Asia/Shanghai）
> 采集者：`mod-fetch`（子 agent）。
> 位置：`benchmark-suite/downloads/`。**jar 仅限本机 benchmark 使用，不要再分发**；各文件的许可列仅供合规辨认。
> 所有 SHA-256 均由本机对落盘文件重新计算，原始记录见 `downloads/_meta/download-log.jsonl`（每行含 URL、字节数、sha256/sha512/sha1）。
> Modrinth 文件同时核对过 Modrinth API 返回的 `sha512`/`sha1`；Forge installer 的 `sha1` 与官方 maven 的 `.sha1`（`b73203963ea70aee0c38dc58de1f6d16a766605b`）一致；GC5 jar 为既有本地文件，仅补算 sha256。

## A. Fabric 1.21.1 + Galacticraft 5

| 文件（相对 `downloads/`） | 版本 / 说明 | 来源 URL | 字节数 | SHA-256 | 许可 |
|---|---|---|---:|---|---|
| `galacticraft5/Galacticraft-5.0.0-prealpha+733.jar` | Galacticraft 5.0.0-prealpha+733（Fabric 1.21.1；**既有文件**，非本次下载） | 未记录（本地既有；项目页 https://modrinth.com/project/galacticraft ，源码 https://github.com/TeamGalacticraft/Galacticraft/ ） | 67,110,231 | `9b5391abbeb83409a30422892b9020aa8d77ee4cbd64489828f551f5412bd7ee` | MIT（jar 内 `fabric.mod.json`） |
| `galacticraft5/Galacticraft.zip` | 既有压缩包，解压后即上表同名 jar（1 个 entry，字节相同）；**非独立版本** | 本地既有 | 65,724,925 | `d07c7021fe531e31bbb0bc830a65bea8a5f653d3ca3f3aa5161d175f9346dc6b` | 同 GC5（MIT） |
| `fabric/fabric-server-mc.1.21.1-loader.0.16.14-launcher.1.1.2.jar` | Fabric Loader **0.16.14** + 安装器 launcher **1.1.2** 的 server launcher（`servers/fabric-gc5/fabric-server.jar` 即此文件改名；首次启动时由它下载 vanilla 1.21.1 server 与 libraries 到 `.fabric/`、`libraries/`、`versions/`） | https://meta.fabricmc.net/v2/versions/loader/1.21.1/0.16.14/1.1.2/server/jar | 181,841 | `b3b9936ad679d7a175555124a893b34790b6c1af377073cad5ced083af8eab2a` | Apache-2.0（Fabric Loader） |
| `fabric/fabric-api-0.116.19+1.21.1.jar` | Fabric API 0.116.19+1.21.1（满足 GC5 `fabric.mod.json` 的 `fabric-api >=0.116.17+1.21.1`） | https://cdn.modrinth.com/data/P7dR8mSH/versions/xAFIszFy/fabric-api-0.116.19%2B1.21.1.jar | 2,453,994 | `45eaea339da225d036151f1781566fd57359679f565e4677e040e448617db86d` | Apache-2.0 |
| `spark/spark-1.10.109-fabric.jar` | spark 1.10.109（Fabric 1.21.1；Modrinth 上 1.21.1 最新版） | https://cdn.modrinth.com/data/l6YH9Als/versions/cALUj9l1/spark-1.10.109-fabric.jar | 3,609,981 | `fafc121ac53dab1c32e74b7a1cae47d54435ba4cbeeda1180dc96675a7757047` | GPL-3.0（jar 内 LICENSE / fabric.mod.json） |

补充：GC5 jar 内已 jar-in-jar 自带 `badpackets-fabric-0.8.2`、`dynamicdimensions-fabric-0.9.1+34`、`machinelib-0.7.1+159`、`obj-0.4.0`，无需另下；`fabric.mod.json` 的必需依赖只有 minecraft 1.21.1、fabric-api、fabricloader（>=0.15.3）。注：Fabric 服务端目录由 root 搭建并启动，本 agent 没有向 `servers/fabric-gc5` 写入或修改任何文件。

## B. Forge 1.20.1 + Create + GeckoLib + Northstar Redux

| 文件（相对 `downloads/`） | 版本 / 说明 | 来源 URL | 字节数 | SHA-256 | 许可 |
|---|---|---|---:|---|---|
| `forge/forge-1.20.1-47.4.0-installer.jar` | Forge 1.20.1 **47.4.0** installer（`--installServer` 用） | 官方路径 https://maven.minecraftforge.net/net/minecraftforge/forge/1.20.1-47.4.0/forge-1.20.1-47.4.0-installer.jar ；实际字节取自 BMCLAPI 镜像 https://bmclapi2.bangbang93.com/maven/net/minecraftforge/forge/1.20.1-47.4.0/forge-1.20.1-47.4.0-installer.jar （因本机到官方 maven 极慢/超时），sha1 已与官方 `.sha1` 核对 | 6,056,587 | `f3f57465e2cbdc328193f77ba7f0c94cb64405f31ed556753d9275e8bdc06e2c` | LGPL-2.1-only（jar 内 `LICENSE.txt`；Forge 项目） |
| `northstar/create-1.20.1-6.0.8.jar` | Create **6.0.8** for 1.20.1（Modrinth version `8amzvn9x`；jar-in-jar 自带 Flywheel 1.0.5、Ponder 1.0.91、Registrate 1.3.3、MixinExtras 0.4.1，满足 mods.toml 的 flywheel `[1.0.0,2.0)` / ponder `[0.8,)`，无需另下 Flywheel） | https://cdn.modrinth.com/data/LNytGWDc/versions/8amzvn9x/create-1.20.1-6.0.8.jar | 19,170,905 | `6fbb910c367dbce8e4fc7e5bf64b6edd4de980906ed00af8e47e4af843c0d9b0` | MIT（mods.toml） |
| `northstar/geckolib-forge-1.20.1-4.8.6.jar` | GeckoLib **4.8.6** Forge 1.20.1（Modrinth version `l8N3pwg6`；抓取时 1.20.1 Forge 最新） | https://cdn.modrinth.com/data/8BmcQJ2H/versions/l8N3pwg6/geckolib-forge-1.20.1-4.8.6.jar | 1,045,192 | `6a7b96faf47ff6f925a0934795a3a61fca098fb82881f5be5b48bb6e18ab4019` | MIT（mods.toml） |
| `northstar/Northstar-0.6.6+1.20.1.jar` | **Northstar Redux 0.6.6+1.20.1**（Create 6 变体，Modrinth version `EdDubVYd`；mods.toml：forge `[47.4,)`、create `[6.0,)`、geckolib `[4.7,5.0)`） | https://cdn.modrinth.com/data/UZiq3QVW/versions/EdDubVYd/Northstar-0.6.6%2B1.20.1.jar | 11,662,149 | `a0a4bad316c3d0fe4100c0963f885629f4207adb6bb438217bee654a564345d6` | MIT（mods.toml） |
| `northstar/Northstar-0.6.6+1.20.1-sources.jar` | 同版本官方 sources（**仅作源码证据**，不放入 mods）：确认 0.6.6 的 `OxygenSealerBlockEntity.tick()` 顺序与配置默认值 | https://cdn.modrinth.com/data/UZiq3QVW/versions/EdDubVYd/Northstar-0.6.6%2B1.20.1-sources.jar | 9,995,020 | `bf38027376659c8b4edd9390722207f3d6688e799a7033277c296010295ae29a` | MIT |
| `spark/spark-1.10.53-forge.jar` | spark 1.10.53（Forge 1.20.1；Modrinth 上 1.20.1 Forge 最新版；已装入 `servers/forge-northstar/mods`，启动日志确认加载） | https://cdn.modrinth.com/data/l6YH9Als/versions/4FXHDE9F/spark-1.10.53-forge.jar | 3,114,590 | `eba275ba9bb0cb5b542913c3138c6eeff6a752898266d63d125d185f26ac99ed` | GPL-3.0（jar 内 `META-INF/LICENSE`） |

Forge 服务端运行期还需要 `servers/forge-northstar/libraries/` 与 vanilla server（由 installer 在 2026-12-20 17:31:33 安装，104 个文件 / 158.6 MB；不含在此表，避免逐条列 100+ 库；完整来源为 Forge installer 的 maven 坐标）。安装日志：`servers/forge-northstar/install.log`。

## C. 其他下载（不阻塞 1/2）

| 文件（相对 `downloads/`） | 版本 / 说明 | 来源 URL | 字节数 | SHA-256 | 许可 |
|---|---|---|---:|---|---|
| `harness-lib/fastutil-8.5.15.jar` | `it.unimi.dsi:fastutil:8.5.15`；另已复制到 `benchmark-suite/harness/lib/fastutil-8.5.15.jar`（原 `harness/lib` 只有 `fastutil-8.5.9.jar`，未删除旧版） | https://repo1.maven.org/maven2/it/unimi/dsi/fastutil/8.5.15/fastutil-8.5.15.jar | 23,730,770 | `cffeb6673bdf1e6e4377d684df2f55ac359cf5cf6df613e05e62deeea500936a` | Apache-2.0 |
| `adastra/adastra-1.21.1-1.16.26-neoforge.jar` | Ad Astra **1.16.26** NeoForge 1.21.1（Modrinth `3ufwT9JF`，version `9pnKHdCG`） | https://cdn.modrinth.com/data/3ufwT9JF/versions/9pnKHdCG/adastra-1.21.1-1.16.26-neoforge.jar | 7,301,791 | `b8d1441e284db2e1e8ce5ffe739452633c90725312e476db8d8a0a4b64126856` | **Terrarium License**（mods.toml；非标准 SPDX，使用前看 jar 内条款） |
| `adastra/resourcefullib-neoforge-1.21-3.0.12.jar` | Resourceful Lib 3.0.12（Ad Astra **必需**依赖 `G1hIVOrD`，mods.toml 要求 resourcefullib `[3.0.0,)`） | https://cdn.modrinth.com/data/G1hIVOrD/versions/x99nCLTm/resourcefullib-neoforge-1.21-3.0.12.jar | 484,332 | `5e36f2c69de008dc5795f730c84ab767688f15c810944b585485349a0c911261` | MIT |
| `adastra/common-storage-lib-neoforge-1.21.1-0.0.10.jar` | Common Storage Lib 0.0.10（Ad Astra **必需**依赖 `RgLrNK7l`，要求 `[0.0.10,)`） | https://cdn.modrinth.com/data/RgLrNK7l/versions/SCkdlli6/common-storage-lib-neoforge-1.21.1-0.0.10.jar | 309,860 | `921bd8d255a65b5e21a5c74aa661d1ea4ed034febcfbb5939da054ce08f9d109` | MIT |
| `adastra/resourcefulconfig-neoforge-1.21-3.0.11.jar` | Resourceful Config 3.0.11（Ad Astra **必需**依赖 `M1953qlQ`，要求 `[3.0.0,)`） | https://cdn.modrinth.com/data/M1953qlQ/versions/lSbyRD6v/resourcefulconfig-neoforge-1.21-3.0.11.jar | 341,009 | `25b4f3502d25c535004acd4a9420272fff01d2f1e2df352239fec93fdab005d4` | MIT |
| `adastra/athena-neoforge-1.21.1-4.0.6.jar` | Athena 4.0.6（Modrinth 标为 Ad Astra **可选**依赖 `b1ZV3DIJ`；一并下载备用，非必需） | https://cdn.modrinth.com/data/b1ZV3DIJ/versions/dJgL278E/athena-neoforge-1.21.1-4.0.6.jar | 99,944 | `43699885bbce3343916d4c5c4940cf0e3f9f6f02fdeb46e8655e121b42282ec5` | MIT |

### Ad Astra 依赖结论（仅解析 Modrinth + jar 内 `neoforge.mods.toml`，未装服务端）
- 必装：Ad Astra 1.16.26、Resourceful Lib 3.0.12、Resourceful Config 3.0.11、Common Storage Lib 0.0.10。**NeoForge 1.21.1 本体 installer 尚未下载**（时间原因，按要求不深挖）。
- 可选：Athena 4.0.6（已下）；Odyssey Allies `bb2EpKpx`、Odyssey Claims `fEWKxVzh`（Modrinth 标为 optional，未下载）。
- 许可注意：Ad Astra 是自定义 **Terrarium License**，与 GC5/Northstar/Create 的 MIT 不同。

## D. 元数据 / 证据文件（非待分发 jar，一并保留）
- `downloads/_meta/*.json`：Modrinth / Fabric meta API 原始响应（`fabric-api.json`、`create.json`、`geckolib.json`、`northstar.json`、`adastra.json`、`dep-*.json`、`spark-*.json`、`fabric-choice.json`）。
- `downloads/_meta/download-log.jsonl`、`fetch-run.log`：下载与校验记录。
- `downloads/_meta/mirror-proxy.py` → 实际在 `downloads/_tools/mirror_proxy.py`；`mirror-proxy.log` 记录 Forge installer 取到的每个库（经 BMCLAPI/中央仓库/官方 maven 依次回退）。
- `downloads/_meta/ns066-*.java`、`create608-*.java`：从官方 sources / Create 6.0.8 对应 git commit 提取的源码证据（见 `notes/live-setup.md`）。
- `downloads/_meta/gc5-src/`（GC5 GitHub `b9f02c4793` 的 SealerManager/Config 等源码）、`downloads/_meta/ns066-src/`（Northstar 0.6.6 sources 摘录）、`downloads/_meta/beyond-oxygen-src/beyond-oxygen-8678f0f/` + `beyond-oxygen-8678f0f.tar.gz`（beyond-oxygen 8678f0f 源码）：阈值核对用的源码证据，见 `notes/thresholds.md`（非待分发 jar）。
- `downloads/_tools/fetch.py`、`mirror_proxy.py`：可复现的下载/镜像脚本（Python 3.14；不依赖 `%TEMP%` 或 AppData 缓存）。
