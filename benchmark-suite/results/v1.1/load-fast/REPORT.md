# v1.1 星图冷加载加速与保存/卸载分离（2026-12-24）

## 0. 结果

本任务已完成并落地到引擎、Paper、Platform、Standalone 四个宿主：

- **10/10 代表性场景冷加载 < 3 秒**：从 16³ 到 1024³；最大 R512³（1024³，28,016,376 A，solid-rock）两次完整基准分别为 **1.425 s / 1.850 s**；512³ 为 **0.552 s**；shell200 为 **0.269 s**；最小 16³ 为 **0.005 s**。
- **保存（save-only / 保存终止）非破坏、不卸载**：写入 `.sbsnap` 的同时保持同一 engine/map/runtime、仍 loaded、可查询、可继续编辑；保存期间引用计数冻结 worker，已接受编辑留在队列，保存结束后自动应用；用户主动 pause 及其 depth 完整保留。
- **纯卸载与保存彻底分离**：`unloadRegion` / `unload` 只关闭 runtime、释放 map/engine/runtime，不写任何快照、SBM 或群存档；实测 **0.05–9 ms**（R512³ 0.15–4.1 ms），显著快于保存（37–549 ms）。
- **快照路径不调用 `rebuildIndexFromMap`**：直接安装 map 页面、线摘要、完整 A/群/页内 block 布局；拓扑与邻接按需懒重建；CRC32C 与结构计数校验；不匹配/损坏自动回退既有 warm-load / baseline。
- **冷加载相对首次基线构建的巨大差距**：R512³ baseline 构建 85.9–90.2 s → 冷加载 **1.42–1.85 s（约 46–63×）**；512³ baseline 5.33 s → 0.55 s（约 9.6×）；shell200 baseline 2.32 s → 0.27 s（约 8.6×）。
- 原有 `.sbm` warm-load、GroupArchive、文本群存档、`/starbeam reload`、takeover oracle 重扫等路径全部保留，并在加载/保存成功后刷新 `.sbsnap`；损坏或策略不匹配的快照回退既有基线路径。

完整原始数据：[cold-load-bench.csv](cold-load-bench.csv)（全部列）、[cold-load-bench.md](cold-load-bench.md)（环境/主表）、[cold-load-bench.log](cold-load-bench.log)（完整控制台输出）、[run-cold-load.ps1](run-cold-load.ps1)、[command.txt](command.txt)。

## 1. 冷加载基准（Standalone 宿主，10/10 PASS）

口径：**load 仅计时 `StandaloneRegion.loadFastSnapshot` 墙钟**（metadata 校验 + 完整读入/CRC/结构校验/无索引重建安装 engine + runtime 启动 + VirtualWorld 分类同步 + 旧 runtime close）；world 构建、baseline 构建、GC 不计入。每个场景校验 A/groups/revision、129–193 个抽样查询（A/barrier/passable-non-A、group 代表）、一次 A→barrier 编辑（toggles=1，A 恰好 −1）、再次保存；16³–128³ 额外完整 `verify()` + oracle 分区比较。

| Case | Domain | Shape | A | Groups | Save ms | Save MB | Unload ms | Load ms | meta / engine / worldSync ms | <3s | Result |
|---|---|---|---:|---:|---:|---:|---:|---:|---|---:|:---:|---|
| 16cube | 16³ | room shell 5³ in 16³ | 27 | 1 | 37.38 | 0.004 | 8.99 | 5.38 | 2.49 / 2.68 / 0.06 | YES | PASS |
| 32cube | 32³ | room shell 9³ in 32³ | 343 | 1 | 10.48 | 0.017 | 0.20 | 4.52 | 0.80 / 2.96 / 0.36 | YES | PASS |
| 48cube | 48³ | room shell 15³ in 48³ | 2,197 | 1 | 12.99 | 0.031 | 0.15 | 4.86 | 1.81 / 2.65 / 0.16 | YES | PASS |
| 64cube | 64³ | room shell 31³ in 64³ | 24,389 | 1 | 15.79 | 0.098 | 0.28 | 10.97 | 0.86 / 8.84 / 0.83 | YES | PASS |
| 128cube | 128³ | room shell 63³ in 128³ | 226,981 | 1 | 23.39 | 0.650 | 0.30 | 24.05 | 1.51 / 18.76 / 3.36 | YES | PASS |
| shell200 | 208³ | room shell 200³ in 208³ | 7,762,392 | 1 | 252.53 | 15.771 | 0.33 | 268.65 | 1.34 / 254.29 / 12.58 | YES | PASS |
| 256cube | 256³ | room shell 127³ in 256³ | 1,953,125 | 1 | 32.70 | 4.635 | 0.34 | 71.73 | 2.05 / 67.59 / 1.64 | YES | PASS |
| 512cube | 512³ | room shell 255³ in 512³ | 16,194,277 | 1 | 214.07 | 34.663 | 0.11 | 552.25 | 1.83 / 507.11 / 42.89 | YES | PASS |
| r512-open | 1024³ | R512 torus open-world thin shell | 9,689,320 | 1 | 154.93 | 32.581 | 0.45 | 567.20 | 1.20 / 544.03 / 21.18 | YES | PASS |
| r512-cube | 1024³ | R512³ triple torus solid-rock | 28,016,376 | 1 | 548.56 | 69.870 | 4.12 | **1850.05** | 1.14 / 1414.20 / 433.09 | YES | PASS |

同一会话较早一次 R512³ 完整冷加载为 **1424.96 ms**（save 379.22 ms、unload 0.15 ms）；正式全量运行 1850.05 ms。两次均 <3 秒；差异来自共享机器 CPU 状态。

### 基线构建 vs 冷加载（不计入冷加载计时）

| Case | baseline build ms | 其中 rebuildIndexFromMap ms | 冷加载 ms |
|---|---:|---:|---:|
| 64cube | 72.2 | 69.9 | 11.0 |
| 128cube | 166.7 | 162.8 | 24.1 |
| shell200 | 2,321.8 | 2,303.2 | 268.7 |
| 256cube | 697.0 | 675.4 | 71.7 |
| 512cube | 5,329.2 | 5,306.1 | 552.2 |
| r512-open | 7,296.4 | 7,175.1 | 567.2 |
| r512-cube | 85,940.4 | 81,855.5 | 1,850.0 |

## 2. FastSnapshot：自包含的星图 + 群结构快照

新增 `dev.starbeam.engine.FastSnapshot` 与 `SealEngine` 的导出/导入 API：

- `FastSnapshot.Meta`：world、origin、domain、revision、epoch、policy、island、A/group/block 计数。
- `SealEngine.exportFastSnapshot(Path, FastSnapshot.Meta)`：同步导出，temp + 原子 rename；不修改 engine/map；包含：
  - map 页状态 + MIXED 页 passable 位图 + 六组根线摘要（min/max X/Y/Z）；
  - 完整页内 block 布局（page、owner group、每 block 的局部索引序列）与 group 列表；
  - 头部元数据、CRC32C 尾部校验。
- `SealEngine.readFastSnapshotMeta(Path)`：只读头部；
- `SealEngine.readFastSnapshot(Path)` → `FastSnapshot.Loaded(engine, meta)`：读入 + 校验 CRC/结构/计数、`installPagesWithSummaries` 安装 map、直接填充 AIndex 的 dense/sparse 页、block/group 链表与 `PageBlocks`；**不调用 `rebuildIndexFromMap`**；`pageTopo` 与 `blockAdj` 懒重建，`c(p)`/verdict cache 懒计算；拓扑/邻接首次访问自动重建。
- 文件大小：R512³ 73.26 MB（69.87 MiB）；512³ 34.66 MB；shell200 15.77 MB；16³ 3.8 KB。
- `AIndex.installDensePage` 直接安装整页 dense 索引；`BinaryStarMap.installPagesWithSummaries` / `copyLineSummaries` 直接复用快照摘要，避免加载时的全图线摘要扫描。

冷加载分项实测（R512³ 1.85 s）：元数据 1.14 ms / engine 读入+CRC+安装 1414 ms / runtime 启动 ~1 ms / VirtualWorld 同步 433 ms。`VirtualWorld.replaceRegionFromMap` 改为按 map 页批量重建异常位图，替代 1024³ 逐格 `isBarrier` 查询；全量切片按层替换，子区 origin 非对齐也精确支持。

## 3. 保存、保存终止与纯卸载

### 3.1 保存是“保存终止（save-only）”，不是卸载

Paper `StarbeamService.saveRegion(id)` / `saveAllRegions()` / `saveRegionsOwnedBy(owner)`，Platform `PlatformService.saveRegion(id)` / `saveAllRegions()`，Standalone `StandaloneRegion.saveFastSnapshot(Path)` / `StandaloneService.saveSnapshot(...)` 都执行同一条语义：

1. 对 runtime 做引用计数 `pauseWorker()`（不清除用户 pause，depth 恢复）；
2. 等待已经进入 apply 的在途批次完成，读取一致的 `PublishedState`（engine、applied revision、epoch、policy）；
3. 调用 `exportFastSnapshot` 原子写 `.sbsnap`；
4. `finally resumeWorker()`：保存后的新编辑/保存期间排队的编辑继续应用；region 保持 loaded、quiescent、可查询、可编辑、可再次保存。

保存期间引擎/map/revision/epoch 不变；快照记录的是保存点的一致状态。队列中的编辑不被丢弃，保存结束后按序应用。

### 3.2 纯卸载

- Paper `StarbeamService.unloadRegion(id)` / `unloadAllRegions()`：只 `runtime.close()` 并清空 `r.service`，不写 `.sbsnap`、`.sbm`、group archive 或任何文件；实测开销为关闭 worker/释放引用的毫秒级。
- Platform `PlatformService.unloadRegion(id)`：`unloadInternal(false)`，不保存，纯释放；`unloadAllRegions()` 同样。
- Standalone `StandaloneRegion.unload()` / `StandaloneService.unload(...)`：关闭 runtime、释放 engine/map 引用，不写盘、不改 world、保留 epoch 与暂停 depth；幂等。
- 旧组合行为保留为独立方法：`saveAndUnloadRegion` / `saveAndUnloadAllRegions`（Paper、Platform）、`saveFastSnapshotAndUnload`（Standalone）、以及 Standalone `saveSnapshotAndUnload`。旧调用方按需选择；玩家的“保存终止”路径不需要卸载。

### 3.3 宿主集成与 API

| 宿主 | 冷加载入口 | 保存 API | 纯卸载 API | 快照文件 |
|---|---|---|---|---|
| Engine | `SealEngine.readFastSnapshot` / `readFastSnapshotMeta` | `exportFastSnapshot` | — | `.sbsnap` |
| Paper | `RegionService.init()` 优先 `tryFastSnapshotLoad()` | `RegionService.saveFastSnapshot()`；`StarbeamService.saveRegion/saveAllRegions/saveRegionsOwnedBy` | `StarbeamService.unloadRegion/unloadAllRegions`；`saveAndUnloadRegion` 兼容 | 与 `.sbm` 同目录同名换后缀；单区 `starmap/domain.sbsnap`，多区按 region 子目录唯一 |
| Platform | `PlatformHost.start()` 优先 `.sbsnap` | `PlatformHost.exportFastSnapshot`、`PlatformRegion.saveFastSnapshot()`、`PlatformService.saveRegion/saveAllRegions` | `PlatformService.unloadRegion` 纯释放；`saveAndUnloadRegion` 旧语义 | `<dataDir>/regions/<id>/starmap/domain.sbsnap` |
| Standalone | `StandaloneRegion.loadFastSnapshot(Path)` / `StandaloneService.loadSnapshot` | `StandaloneRegion.saveFastSnapshot(Path)` / `StandaloneService.saveSnapshot` | `StandaloneRegion.unload()` / `StandaloneService.unload` | `<dir>/<regionId>.sbsnap` |

Paper 命令新增：`/starbeam saveregion [id]`、`/starbeam saveall`，`region save`、`region saveall`、`region saveunload`、`region saveunloadall`；原 `region unload/unloadall` 为纯卸载；三语 help/usage/lang 已同步。`StarbeamAPI` 增加 `saveRegion`、`saveAllRegions`、`saveRegionsOwnedBy`。

Standalone shell 新增 `savefast [dir] [region]`、`loadfast [dir] [region]`、`unload [region]`；`ColdLoadBench` 随 shaded jar 发布。

### 3.4 一致性与回退

- 冷加载前校验 meta 的 world/origin/domain/policy/island 及 revision/epoch 合法性；不匹配、CRC 错误、截断、结构计数不一致时拒绝，且不改变当前 engine/world/runtime（standalone 先构建新 world 位图再原子替换；失败保留旧状态）。
- Paper/Platform 快照失败或损坏时回退既有 `.sbm` warm-load / archive / baseline scan；`trySbmWarmLoad`、`loadSbm`、`loadArchive` 成功后可刷新 `.sbsnap`。
- takeover oracle 激活时跳过 fast snapshot，按 oracle 重新扫描，避免 oracle 集合变化后误用旧分类。
- epoch 严格不倒退：冷加载新 epoch = `max(snapshot.epoch, previousEpoch + 1)`（Standalone）或 `max(1, snapshot.epoch)`（新 host）；revision 取快照 revision，后续编辑递增。
- 保存/卸载/加载在宿主服务层同步化；卸载后再次 loadRegion 直接走 `.sbsnap`，无需重建；`saveAndUnload` 先完成保存再释放。

## 4. 测试与性能证据

### 4.1 全量回归

`mvn -o -q test`：**全 reactor 通过，348 tests / 0 failures / 0 errors**：

| 模块 | tests | failures/errors |
|---|---:|---:|
| starbeam-core | 9 | 0 |
| starbeam-reference | 12 | 0 |
| starbeam-engine | 191 | 0 |
| starbeam-bridge | 20 | 0 |
| starbeam-standalone | 40 | 0 |
| starbeam-paper | 29 | 0 |
| starbeam-platform | 47 | 0 |
| **合计** | **348** | **0** |

engine 含 `FastSnapshotTest` 4 项、`SealEngineAuditTest` 14 项等；Paper 新增 `RegionFastLifecycleTest` 13、`StarbeamServiceLifecycleTest` 3、`FastSnapshotScaleTest`；Platform 新增 `PlatformFastSnapshotTest` 11；Standalone 新增 `StandaloneFastSnapshotTest` 9、`VirtualWorldMapSyncTest` 3。

- Engine FastSnapshot：随机/结构化地图往返、A/群/block/partition 比较、加载后 60 步随机 A+/A−/split/merge 与未保存 control 完全一致、第二次往返、坏 CRC/截断拒绝；`verify()` 深校验通过。
- Paper 29 项 focused：保存非破坏、保存期间编辑排队且在 resume 后应用、用户 pause 保持、保存失败回滚、保存后拆/合群、纯卸载不写盘、save→unload→fast load、`.sbm`/archive 兼容、命令/HUD/语言、R512³ 16 rooms（A=476,656）与 R1024³ 8 rooms（A=238,328）`RegionService.init` 冷加载 <3s。
- Platform 47 项（全模块）：同上语义 + `PlatformHost.start` 元数据校验/回退、takeover 跳过、`PlatformFastSnapshotBench`（shell200 in 512³：baseline 489 s → save 233 ms → unload 1 ms → fast load 378 ms）、`PlatformServiceTest` 旧 unload 断言改为纯卸载。
- Standalone 40 项 focused：`StandaloneFastSnapshotTest` 9、`VirtualWorldMapSyncTest` 3、`StandaloneCoreTest` 9、`HeadlessBridgeTest` 6、`R512TorusTest` 7、`R512TripleTorusTest` 2、`GeometryCatalogTest` 4；`ColdLoadBench` 10/10 PASS。

### 4.2 宿主侧冷加载实测

| 宿主/场景 | 规模 | 结果 |
|---|---|---|
| Paper 512³（16 rooms，A=476,656） | `RegionService.init` 全耗时 | 102–182 ms；直接 read 89–158 ms；文件 4.19 MB |
| Paper 1024³（8 rooms，A=238,328） | `RegionService.init` 全耗时 | 76–162 ms；直接 read 482–586 ms（首次含 13.35 MB 文件读入） |
| Platform 32³ 小图 | unload→loadRegion | 3–4 ms |
| Platform 128³（A=238,328） | unload→loadRegion | 29–58 ms；baseline 1.9–2.6 s；save 18–65 ms |
| Platform shell200 in 512³（A=7,762,392） | unload→loadRegion | **378 ms**（host start 377 ms）；baseline 489.1 s；save 233 ms；unload 1 ms |
| Standalone 10 尺寸 | `loadFastSnapshot` | 全部 <3s（见 §1，R512³ 1.42–1.85 s） |

### 4.3 历史正确性证据延续

上一轮反馈修复的 303 项全量测试、`SealEngineAudit` 独立 map oracle、Deep verify、FuzzContinue 9,720 批、DupFuzz 3,000 等证据继续位于 `../bugfix-20261224/`；本轮快照加载后已通过 `FastSnapshotTest`（60 步随机编辑与 control 一致）及 Paper/Platform/Standalone 的拆群/合群/编辑回归。

## 5. 交付物与复跑

- 冷加载基准：[run-cold-load.ps1](run-cold-load.ps1) / [command.txt](command.txt)；结果 [cold-load-bench.csv](cold-load-bench.csv)、[cold-load-bench.md](cold-load-bench.md)、[cold-load-bench.log](cold-load-bench.log)。
- 实现文件：
  - engine：`FastSnapshot.java`、`SealEngine.java`（export/read/import 快照）、`AIndex.java`（installDensePage）、`BinaryStarMap.java`（installPagesWithSummaries/copyLineSummaries）。
  - standalone：`StandaloneRegion.java`、`StandaloneService.java`、`StandaloneShell.java`、`VirtualWorld.java`、`ColdLoadBench.java`。
  - paper：`RegionService.java`、`StarbeamService.java`、`StarbeamCommand.java`、`StarbeamAPI.java`、`StarbeamApiImpl.java`、三语 lang。
  - platform：`PlatformHost.java`、`PlatformRegion.java`、`PlatformService.java`、`PlatformConfig.java`。
- 修复后 standalone JAR：`starbeam-standalone/target/Starbeam-1.1-standalone.jar`，**492,240 B**，SHA-256 `3D20DE17D165CE4D6FE5CD982E913E4851E6D1B364C6668655BC273BD9B96FFF`；`smoke` **38 passed / 0 failed**；副本 [Starbeam-1.1-standalone-fastload.jar](Starbeam-1.1-standalone-fastload.jar)。含 `ColdLoadBench`、`savefast`/`loadfast`/`unload`、FastSnapshot engine 与所有宿主修复。
- 上一轮反馈修复报告：`../bugfix-20261224/REPORT.md`；本轮新增/修改均在本地工作区，**未 push**。
