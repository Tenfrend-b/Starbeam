# v1.1 双档快照（hot `.sbsnap` + compressed `.sbsnap.gz`）与冷加载/保存/卸载（2026-12-24）

## 0. 结论

双存档格式已落地：**hot `.sbsnap` 负责即时冷加载，压缩归档 `.sbsnap.gz` 负责存储/备份**；两者同一份快照，可逐字节互转；同时保留与旧 **SBM v2 + GroupArchive v2** 的双向转换。

- **10/10 场景 PASS**：hot `.sbsnap` 与压缩 `.sbsnap.gz` 冷加载**全部 < 3 秒**。R512³（1024³，28,016,376 A，solid-rock）本次 hot 514 ms / gz 523 ms；512³ hot 211 ms / gz 255 ms；shell200 hot 77 ms / gz 90 ms；16³ hot 4.5 ms / gz 1.8 ms。
- **压缩归档**：R512³ hot 69.87 MB → **7.17 MB（10.26%）**；512³ 34.66 MB → 0.35 MB；shell200 15.77 MB → 0.24 MB；全部场景 `gunzip(.sbsnap.gz)` 与 hot `.sbsnap` **逐字节相同**（`dual_gunzip_equal=1`）。
- **双档保存非破坏、保持 loaded**：一次 worker 冻结窗口内导出 hot + gzip archive，成对提交并带回滚；保存后同一 engine/revision/epoch、quiescent、可查询、可继续编辑；队列编辑与用户 pause 保持。R512³ 双档保存 1.02 s（raw 156 ms + gzip 845 ms + commit）；纯卸载 0.13 ms，不写任何文件。
- **旧档互转**：FastSnapshot ↔ SBM v2 + GroupArchive v2 双向转换通过引擎测试；Paper/Platform 的 `.sbm`/archive 兼容路径成功后会刷新双档；Standalone `saveSbm`/`loadSbm`/`saveGroupArchive`/`loadGroupArchive` 保留。
- **全 reactor：368 tests / 0 failures / 0 errors**（engine 193、standalone 46、paper 38、platform 50、bridge 20、reference 12、core 9）。
- 修复后 standalone JAR：**506,201 字节**，SHA-256 `5F1908DF0A6280CC2FF4ABBA29AA82102B6094097C522BB27A11C2889E7B1105`；`smoke` 38/38。**本地提交，未推送**。

## 1. 双档快照格式与直接互转

### 1.1 两种即时/存储形式

| 形式 | 用途 | 结构 | 读取 |
|---|---|---|---|
| `.sbsnap`（hot） | 玩家上线/冷加载，要求极速 | map 页状态 + MIXED 位图 + 六组线摘要 + 完整 A 索引/页内 block/群结构 + 元数据 + CRC32C | `SealEngine.readFastSnapshot`：直接安装，**不调用 `rebuildIndexFromMap`**；拓扑/邻接/verdict 懒重建 |
| `.sbsnap.gz`（compressed archive） | 磁盘归档、备份、传输 | 同一份 `.sbsnap` 的 gzip 流 | `readFastSnapshot` 自动识别 gzip magic，直接冷加载；也可 `FastSnapshot.gunzipFile(gz, raw)` 恢复 hot；`FastSnapshot.gzipFile(raw, gz)` 反向生成 |
| SBM v2 `.sbm`（legacy map） | 兼容现有 StarMap 存档/独立工具 | 压缩/Deflate 的 map 页面 | `SbmV2Reader.read`（只含 map） |
| GroupArchive v2 `.tsv`（legacy group） | 兼容现有群存档/B 材料元数据 | 群 A/页拓扑/跨页边/可选 B 材料 | `GroupArchive.loadInto` / `SealEngine.importArchive` |

文件大小：R512³ hot 69.87 MB / gz 7.17 MB；512³ 34.66 / 0.35 MB；shell200 15.77 / 0.24 MB；16³ 3.8 KB / 0.3 KB。gzip 使用 JDK GZIP（默认 level 6），R512³ gzip 845 ms；gz 冷加载一次实测 523 ms（含解压+CRC+安装+worldSync）。

### 1.2 FastSnapshot ↔ SBM v2 + GroupArchive v2

**可以互转，已由 `FastSnapshotTest` 两项测试证明：**

1. `compressedArchiveRoundTripAndBothFormatsLoad`：hot `.sbsnap` ↔ `.sbsnap.gz` 读取、meta/A/群一致、`gunzip` 后字节相同。
2. `fastSnapshotConvertsBothWaysWithLegacySbmAndGroupArchive`：
   - **FastSnapshot → legacy**：从 `.sbsnap` 恢复的 engine 取出 `map()` 写 `SbmV2Writer`（SBM v2），用 `GroupArchive.export(engine, BTypeLookup)` 写 GroupArchive v2；可选 B 材料类型由 `BTypeLookup` 提供。
   - **legacy → FastSnapshot**：`SbmV2Reader.read(sbm)` 得到 map → `new SealEngine(map)` → `GroupArchive.loadInto(engine, archive)`（**不调用 `rebuildIndexFromMap`**）→ `exportFastSnapshot` 写 `.sbsnap`；测试对 control 比较 A/群/partition/verdict，并二次冷加载通过。
3. **宿主自动刷新**：Paper `trySbmWarmLoad`、`loadSbm`、`loadArchive` 与 Platform 的对应 legacy 路径成功后都会写双档 fast snapshot；Standalone `loadSbm`/`loadGroupArchive` 后可 `saveFastSnapshot`/`saveFastSnapshotDual` 生成双档。legacy 路径仍保持原有世界/origin/domain/policy 校验和回退语义。

**边界说明（格式语义）**：`FastSnapshot` 只保存 map + A/群/block 气密结构，不携带 B 方块的**材料类型**（B 的 passable/barrier 分类仍可由 map 推导）；B 材料类型继续由 GroupArchive v2 的 B 段保存/读取。仅 SBM map 没有群结构，从纯 SBM 生成 FastSnapshot 需同时提供 GroupArchive 或走 `rebuildIndexFromMap` 重建。群 id/顺序是诊断信息，转换后按 engine 规则重新编号；partition（群成员集合）一致。

### 1.3 默认双档保存与加载顺序

- **保存**（Paper `RegionService.saveFastSnapshotDual`、Platform `PlatformHost.saveFastSnapshotDual`、Standalone `StandaloneRegion.saveFastSnapshotDual`）：同一 worker 冻结窗口 → hot staging → gzip staging → 成对提交（旧档备份/回滚，失败保留旧 raw+gz）→ resume；返回 raw/gz 字节与 raw/gzip/commit 分项耗时。
- **高层保存默认双档**：
  - Paper：`StarbeamService.saveRegion(id)` / `saveAllRegions` / `saveRegionsOwnedBy`；命令 `/starbeam saveregion`、`saveall`、`region save|saveall|saveunload`；
  - Platform：`PlatformService.saveRegion` / `saveAllRegions` / `PlatformRegion.saveFastSnapshotDual`；
  - Standalone：`StandaloneService.saveDual` / `saveSnapshotDual`、shell `savefastdual`。
- **hot-only 兼容路径**：Paper `StarbeamService.saveRegionHotOnly` / `RegionService.saveFastSnapshot`、Platform/Standalone `saveFastSnapshot` 保留，只写 `.sbsnap`；混用边界为：hot-only 不更新已有 `.gz`，默认高层路径始终成对写。
- **冷加载优先级**：hot `.sbsnap` → `.sbsnap.gz` → legacy `.sbm`/archive → baseline。Paper/Platform 从 gzip 成功后会把 hot 物化回 `.sbsnap`（best-effort），之后即时读取 hot；Standalone `loadSnapshot` 自动 raw→gz 回退。
- **纯卸载**：Paper/Platform/Standalone `unloadRegion`/`unload` 只关闭 runtime、释放 map/engine/runtime，不写 `.sbsnap`、`.sbsnap.gz`、`.sbm` 或群存档；`saveAndUnloadRegion`/`saveFastSnapshotDualAndUnload` 保留“先保存后释放”的兼容路径。

## 2. 双档冷加载基准（Standalone，10/10 PASS）

口径：`ColdLoadBench --dual`，每场景：hot-only save → dual save（raw+gz）→ pure unload → hot 冷加载 → pure unload → **删除 hot `.sbsnap`** → gz 冷加载；两条加载均校验 A/群/revision/epoch、129–193 抽样探针、一次 A→barrier 编辑、再次保存；16³–128³ 额外完整 `verify()`+oracle。`load` 计时含 meta 校验、读入/解压/CRC/安装、runtime 启动、worldSync、旧 runtime close；不含 baseline/world 构建。

| Case | Domain | A | Groups | Hot save ms | Dual save ms | Hot MB | GZ MB | GZ/raw | Unload ms | Hot load ms | GZ load ms | Hot/GZ <3s | Result |
|---|---|---|---:|---:|---:|---:|---:|---:|---:|---:|---:|:---:|---|
| 16cube | 16³ | 27 | 1 | 13.09 | 15.70 | 0.004 | 0.000 | 6.4% | 1.82 | 4.46 | 1.80 | YES | PASS |
| 32cube | 32³ | 343 | 1 | 4.92 | 14.56 | 0.017 | 0.001 | 5.2% | 0.09 | 4.00 | 1.58 | YES | PASS |
| 48cube | 48³ | 2,197 | 1 | 5.98 | 13.55 | 0.031 | 0.004 | 12.5% | 0.08 | 1.61 | 2.08 | YES | PASS |
| 64cube | 64³ | 24,389 | 1 | 6.68 | 15.96 | 0.098 | 0.012 | 12.2% | 0.16 | 3.60 | 2.86 | YES | PASS |
| 128cube | 128³ | 226,981 | 1 | 9.76 | 23.80 | 0.650 | 0.024 | 3.7% | 0.14 | 7.20 | 9.75 | YES | PASS |
| shell200 | 208³ | 7,762,392 | 1 | 53.01 | 146.68 | 15.771 | 0.235 | 1.5% | 0.14 | 77.33 | 89.56 | YES | PASS |
| 256cube | 256³ | 1,953,125 | 1 | 15.51 | 57.54 | 4.635 | 0.077 | 1.7% | 0.16 | 22.44 | 25.10 | YES | PASS |
| 512cube | 512³ | 16,194,277 | 1 | 85.72 | 237.53 | 34.663 | 0.350 | 1.0% | 0.09 | 210.82 | 255.03 | YES | PASS |
| r512-open | 1024³ | 9,689,320 | 1 | 94.79 | 470.94 | 32.581 | 2.707 | 8.3% | 0.11 | 216.39 | 199.69 | YES | PASS |
| r512-cube | 1024³ | 28,016,376 | 1 | 163.45 | 1,017.45 | 69.870 | 7.169 | 10.3% | 0.13 | **514.45** | **522.94** | YES | PASS |

原始全列：[cold-load-bench.csv](cold-load-bench.csv)、[cold-load-bench.md](cold-load-bench.md)、[cold-load-bench.log](cold-load-bench.log)。热档存档历史对照：[cold-load-bench-hotonly.md](cold-load-bench-hotonly.md)、[REPORT-hotonly.md](REPORT-hotonly.md)。R512³ gzip 分项：raw export 156.29 ms + gzip 844.97 ms + commit；512³ raw 61.27 ms + gzip 160.27 ms。此前 hot-only 基准 R512³ 冷加载 1.42–1.85 s；本次机器状态下 hot/gz 均约 0.5 s，全部远低于 3 s。

## 3. 宿主集成与实测

### 3.1 引擎

- 新增 `FastSnapshot`（Meta/Loaded、`gzipFile`/`gunzipFile`/`open`、`COMPRESSED_SUFFIX=".gz"`）；`SealEngine.exportFastSnapshot`/`readFastSnapshot`/`readFastSnapshotMeta`；`AIndex.installDensePage`；`BinaryStarMap.installPagesWithSummaries`/`copyLineSummaries`。
- `readFastSnapshot`/`readFastSnapshotMeta` 通过 magic 自动识别 raw/gzip；gzip 归档可直接冷加载，不需先解压到磁盘。
- `FastSnapshotTest` 6/6：随机/结构化往返、加载后 60 步随机 A+/A−/split/merge 与 control 完全一致、二次往返、坏 CRC/截断拒绝、gzip 往返、SBM+GroupArchive 双向转换。

### 3.2 Paper

- `RegionService.init()`：hot `.sbsnap` → `.sbsnap.gz` → `.sbm` warm-load → baseline；gzip 成功后物化 hot；`fastLoadSource()` 记录 `raw`/`gzip`。
- `RegionService.saveFastSnapshotDual()`（两档事务 + 回滚）；`StarbeamService.saveRegion/saveAllRegions/saveRegionsOwnedBy` 默认双档；`saveRegionHotOnly` 保留 hot-only；`unloadRegion` 纯释放；`saveAndUnloadRegion` 写双档+旧 `.sbm`/group archive 再释放。
- 命令 `saveregion`/`saveall` 与 `region save|saveall|saveunload` 走双档；`region unload` 纯卸载；三语 help/usage/lang 已同步；`StarbeamAPI` 文档改为双档。
- 实测：512³ 16 rooms（A=476,656，groups=16）：raw 4,192,299 B → gz **45,883 B（1.1%）**；raw export 15 ms，gzip 20 ms，双档 save 41 ms；hot init 41 ms，gzip init 28 ms。1024³ 8 rooms（A=238,328，groups=8）：raw 13,352,027 B → gz **38,668 B（0.3%）**；raw 48 ms + gzip 67 ms = 双档 121 ms；hot init 60 ms，gzip init 48 ms。均 <3 s。
- Paper 测试 38（`RegionFastLifecycleTest` 21、`StarbeamServiceLifecycleTest` 4、`FastSnapshotScaleTest` 1、既有 12），覆盖双档事务/回滚、用户 pause、队列冻结、删 hot 后 gzip 冷加载、hot 损坏用 gz 修复、legacy 路径刷新双档、R512³/R1024³ scale。

### 3.3 Platform

- `PlatformHost.start()`：hot → gz → world/oracle baseline；gz 成功后物化 hot；takeover oracle 仍强制重扫。`exportFastSnapshotDual`/`saveFastSnapshotDual`；`PlatformRegion.saveFastSnapshotDual`；`PlatformService.saveRegion/saveAllRegions` 默认双档，`saveRegionDual` 别名，`saveAndUnloadRegion` 保留旧组合，`unloadRegion` 纯卸载。
- 实测：32³ hot 13,214 B → gz 437 B，gz 冷加载 4 ms；128³（A=238,328）hot 704,091 B → gz 24,744 B，双档 save 19 ms，hot 8 ms / gz 17 ms；shell200 in 512³（A=7,762,392）hot 19,282,563 B → gz **255,019 B（1.3%）**，双档 save 194 ms，hot 72 ms / gz 冷加载 **137 ms**（同一轮 baseline 146,312 ms、pure unload 0 ms）。
- Platform 测试 50（`PlatformFastSnapshotTest` 14 + 既有 36），覆盖双档、hot 缺失/损坏用 gz、双坏回退 baseline、失败回滚、关闭时双档、pure unload 不写盘、takeover 跳过。

### 3.4 Standalone

- `StandaloneRegion.saveFastSnapshotDual(Path)` / `saveFastSnapshot`（hot-only）/ `loadFastSnapshot`（自动 raw/gzip）/ `unload`（纯释放）/ `saveFastSnapshotDualAndUnload`；`StandaloneService.saveDual`/`saveSnapshotDual`/`saveSnapshotAndUnloadDual`/`loadSnapshot`（raw→gz 回退）；shell `savefastdual`、`loadfast`、`unload`；`ColdLoadBench --dual`。
- `VirtualWorld.replaceRegionFromMap` 按页批量同步，避免 1024³ 逐格查询（R512³ worldSync 87.6 ms 本轮；早前 433 ms，机器/JIT 波动）。
- Standalone 测试 46（`StandaloneDualSnapshotTest` 6、`StandaloneFastSnapshotTest` 9、`VirtualWorldMapSyncTest` 3、既有 28）；ColdLoadBench 10/10 PASS。

## 4. 保存终止（save-only）与纯卸载

- **保存终止**：`saveRegion`/`saveAllRegions`/`saveRegionsOwnedBy`（Paper、Platform）、`saveSnapshot`/`saveDual`（Standalone）在保存完成后保持 region loaded、同一 engine/revision/epoch、可查询、可编辑、可再次保存；默认双档；保存期间队列冻结、保存后自动恢复，用户 pause 保持；失败保留旧 raw/gz 与内存状态。
- **纯卸载**：`unloadRegion`/`unloadAllRegions`/`unload` 只 close runtime、释放 map/engine/runtime，不写任何文件；实测 0.08–4.1 ms；显著快于双档保存（R512³ 1.02 s、512³ 0.24 s、shell200 0.15 s）。
- **兼容组合**：`saveAndUnloadRegion`/`saveAndUnloadAllRegions`/`saveFastSnapshotDualAndUnload` 先双档保存（Paper/Platform 再按 `archiveEnabled` 写旧 `.sbm`+GroupArchive）再纯卸载；仍可供旧调用方使用。玩家再次上线时，热 `.sbsnap` 直接冷加载；若只保留 `.sbsnap.gz`，同样自动从压缩归档冷加载并物化 hot。

## 5. 全量测试与交付

`mvn -o -q test`：**368 tests / 0 failures / 0 errors**：

| 模块 | tests | failures/errors |
|---|---:|---:|
| core | 9 | 0 |
| reference | 12 | 0 |
| engine | 193 | 0 |
| bridge | 20 | 0 |
| standalone | 46 | 0 |
| paper | 38 | 0 |
| platform | 50 | 0 |
| **合计** | **368** | **0** |

证据：[evidence/test-counts-dual.txt](evidence/test-counts-dual.txt)、[evidence/full-reactor-dual.log](evidence/full-reactor-dual.log)、[evidence/smoke-dual.log](evidence/smoke-dual.log)。

交付物：

- [cold-load-bench.csv](cold-load-bench.csv) / [cold-load-bench.md](cold-load-bench.md) / [cold-load-bench.log](cold-load-bench.log)：双档基准原始数据。
- [README.md](README.md)：双档格式说明与复跑；[command.txt](command.txt)、[run-cold-load.ps1](run-cold-load.ps1)（`-Dual`）。
- `starbeam-standalone/target/Starbeam-1.1-standalone.jar`：**506,201 字节**，SHA-256 `5F1908DF0A6280CC2FF4ABBA29AA82102B6094097C522BB27A11C2889E7B1105`；副本 [Starbeam-1.1-standalone-fastload.jar](Starbeam-1.1-standalone-fastload.jar)；`smoke` 38 passed / 0 failed。
- 全部改动在本地工作区并已本地提交，**未 push**。
