# Starbeam 维护手册（给未来的自己）

版本 **1.1**（2026-12-21，开发中；1.0 于 2026-12-20 发布，tag `v1.0`）。  
面向维护者/贡献者；玩家与管理员先读 [GUIDE.md](GUIDE.md)，架构/不变量读 [docs/10](docs/10-v1.1-architecture.md)、[ADR-010](docs/adr/ADR-010-tree-free-flood-v1.1.md)，实现/性能记录读 [IMPLEMENTATION.md](IMPLEMENTATION.md)，迁移/待实测登记读 [docs/11](docs/11-v1.1-migration-and-plan.md)。

## 1. 先记住六条不变量

1. **PASSABLE/BARRIER 是唯一底层语义**：`BinaryStarMap` 只存二值；A 集（星封空气）是“PASSABLE 且六向星封”的派生集合，永远可由地图重建；**群 = A 的 6-连通分量，没有根/锚/朝向/树**。`AIndex`、`PageTopology`、`gMembers`、B 缓存都只是加速结构，校验失败可整体重建。
2. **正确性优先于任何 fast path**：1.1 没有树切/假分裂修复。A− 的精确性来自“种子 = 被删格的存留 A 邻格；每个结果分量必含种子；所有种子 UF 类合并即未分裂，否则穷尽后分桶重标”；A+ 来自“新格连通块 + 邻接旧群并查集”；混合批两阶段。任何异常/不一致走 `fallbackUsed/fallbackReason` → `rebuildIndexFromMap()` 或 Pending/Unavailable；改动后必须用 `verify()` 与 `oraclePartition()` 对拍。
3. **区域路由只看世界坐标**：`StarbeamService.regionAt(World,x,y,z)`；owner/islandId 只作绑定元数据/加载策略/查询，不参与算法判定。一个区域 = 独立 `BinaryStarMap + SealEngine + StarbeamRuntime + .sbm + 群存档(v2)`。
4. **单写者/发布/新鲜度**：`StarbeamRuntime` 的 worker 是唯一写者；主线程只提交有界命令；查询读已发布状态并做 revision/epoch freshness gate，`PENDING`/`UNAVAILABLE` 绝不当作 `SEALED`。**1.1 的 `isOpen` 在引擎层始终精确（惰性）**；运行时 PENDING 目前仍只有既有 `STALE_REVISION` 等原因，不新增 `TOPOLOGY_PENDING`/`BOUNDARY_PENDING`（未决，见 docs/11 O1）。
5. **B 与 A/群解耦**：`applyChanges` 不扫描 B、不构造边界、不判 `B∩A`；判定只用每格 `c(p)` + 群 `openValid/openFlag` 惰性计算，`bDirtyGroups` 暴露失效/新群，`boundaryOf(g)` 按需物化完整 B。**不要把 B 重新引入分裂/合并路径**；不要把 `verdictCached==false` 当成“答案错误”——`isOpen` 仍会精确重算。
6. **策略/归档必须绑定**：`DomainConfig.policyVersion()`（含 barrier-list、`+takeover`）与 `worldKey/origin/size` 进入 `.sbm`/群存档校验；改策略或尺寸后旧归档被安全拒绝并回退世界扫描。**1.1 群存档是 v2（`#STARBEAM-GROUP-ARCHIVE v2`），不兼容 1.0 v1（明确拒绝）；`.sbm` v2 不变。** 不要让不兼容状态被 warm-load。

## 2. 模块地图

| 模块 | 职责 | 从哪里读起 |
|---|---|---|
| `starbeam-core` | 共享基础类型/几何/旧契约 | `src/main/java/dev/starbeam/core/`（legacy） |
| `starbeam-engine` | **主要算法（1.1）**：`BinaryStarMap`（可变尺寸 1024 max 域）、`AIndex`（`(group<<32)\|memberIndex`，16³ 页 dense/稀疏，`c(p)` 缓存）、**`PageTopology`**（`UNBUILT`/`SINGLE`/`MULTI`/`COMPLEX`；页内局部分量；无持久化边）、`SealEngine`（A− 群内多源洪水/UF/早停/分桶重标、`floodPlain` tiny 逐格、A+ 并查集合并、两阶段 apply、惰性 `isOpen`/`verdictCached`/`boundaryOf`、`verify`/`oraclePartition`）、`GroupArchive` v2、`archive/`（`.sbm` v2）、`runtime/`（单写者/freshness）、bench（`EngineBench`、`ShapeBench`；1.1 指标） | `SealEngine.java`（约 3k 行；先读类头 Javadoc 与 docs/10 §3–§8）；`PageTopology.java`；参考 [IMPLEMENTATION.md](IMPLEMENTATION.md) §2 |
| `starbeam-paper` | Paper 插件：配置、区域管理、事件桥/合并、BentoBox/CoreProtect 接入、可视化/审计/性能追踪、命令、公共 API、i18n | `StarbeamService`（区域门面）→ `RegionService`（单区域逻辑）→ `StarbeamListener` + `SyncCoalescer` / `BentoBoxEvents` / `StarbeamApiImpl` / `StarbeamCommand` |
| `starbeam-seal` / `starbeam-reference` | 旧三值 API/参考实现（保留，legacy 21 测试：core 9 + reference 12） | 不要与新引擎混用；新功能加在 `starbeam-engine`/`starbeam-paper`。 |

### 2.1 `starbeam-paper` 关键类（按职责）

- `StarbeamPlugin`：生命周期；`saveDefaultConfig`、`DomainConfig.load`、构建 `StarbeamService`、注册监听器/API、延迟初始化（BentoBox 世界晚于插件启用）、`shutdown`。
- `StarbeamService`：多区域门面。拥有区域表、`BlockStateOracleRegistry`、`PlacementPerfTracker`。关键：`init()`（显式区域+活岛绑定+`validateRegionLayoutOrCrash()`+preload）、`regionAt`、`loadRegion/unloadRegion`、`syncWorldLocations`、`queueWorldSync`、`auditGlass`、`registerBlockStateOracle*`、归档/报告门面、`syncBridge()`/`syncBacklog()`。
- `RegionService`：**单张星图**的世界侧逻辑：`init`（warm-load 或 baseline）、`rebuildBaseline`、`syncWorldLocations`、`applyWorldEdits`、`notifyWorldChange`、`auditGlassEnclosure`、`fingerprint/sbmMetadata`、归档路径与保存/加载。区域只有 quiescent（`RUNNING` 且 accepted==applied）时才允许事件桥做世界 diff。
- `StarbeamListener` + **`SyncCoalescer`（1.1 新增）**：Bukkit 事件 → pending world 坐标集合 → 下一 tick flush；**只对 quiescent 区域**读世界→diff→提交；非 quiescent 区域保留 pending、同坐标合并，恢复后只读一次最终世界提交一个 diff（不对落后 map 做 diff，避免 ABA）。`runtime.coalesce-window-ms`（默认 250）是软窗口/告警，不丢不截断；`OVERLOADED`/未就绪拒绝保留重试；区域卸载/终态失败才丢弃。`SyncCoalescer` 是纯 Java、可单测（`SyncCoalescerTest` 10 项）。同时向 tracker 报 `BlockPlaceEvent`/`BlockBreakEvent`。
- `CoreProtectBridge` / `BentoBoxEvents`：可选集成；CoreProtect 只把 pre-log 坐标当触发器，真正状态仍读世界；BentoBox 事件驱动 `onBentoIslandEvent(reason,world,islandUniqueId)`。
- `DomainConfig`：一次性快照 + `copyForSingle()/copyForRegion()`；`policyVersion()` 是策略身份的唯一来源；新增配置项要同时改 `load`、`copyForSingle`、`describe`、`config.yml`、GUIDE 配置表。1.1 新 key：`runtime.coalesce-window-ms`。
- `BlockStateOracleRegistry` + `api/BlockStateOracle` + `api/BlockClassification`：接管模式。`RegionService.desiredBarrierAt()` 是唯一分类入口；新路径必须经过它，否则接管模式会失效。
- `PlacementPerfTracker`：逐次 PLACE/BREAK 样本；`sync_ms`（主线程，含测量/日志）+ `engine_ms`（worker `BatchResult.nanos`）。1.1 可在追踪/日志中看到 `splits/merges/floodRuns/floodVisitedCells/floodVisitedPages/pagesRebuilt/bDirtyGroups` 等；`RegionService.syncWorldLocations` 只在 tracking 开启时用 `submitChangesWithFuture`。
- **`FlushPolicy`（最终快照新增）**：`StarbeamListener` 的 flush 被延后时用 `runTaskLater ≥1 tick`（退避 1→2→5→10）而不是在 `flush()` 内 0-delay `runTask`（会同一 tick 无限递归；13:06 jar 实机 `deferredTicks=52820` <1 s → watchdog）；`FlushPolicyTest` 7 项覆盖，最终 jar 实机 pause+notify PASS（`deferredTicks` 5→14→22→36、无 watchdog/递归、resume 后 pending=0/`coalescedSubmits=1`）。
- `GroupVisualizer`：`/starbeam viz`；A 格中心白色 `END_ROD`（count=1/offset=0/speed=0，与 AirRide `SlopeService$ParticleBatch` 同款），60 tick=3 秒刷新；ghost 红 `REDSTONE`。默认 24 格/30 秒，最大 32 格/120 秒。
- `StarbeamCommand` / `SelfTest`：管理员命令与自测；加命令记得 `SUBS`、help、tab（如有）、GUIDE 命令表。1.1：status 的 last batch 用新 key `cmd.status.last_batch_v11`；`groups`/`at` 不显示根/锚（`at` 显示 `firstCell`）；`runtime` 显示 coalesce 行；`selftest` 用“群成员落在测试立方体内”判据（无根）。
- `Messages` + `resources/lang/{zh-CN,zh-TW,en}.yml`：提示文本本地化。`Messages.init` 紧随 `DomainConfig.load`；语言优先级 `STARBEAM_LANG` 环境变量 > `-Dstarbeam.lang` > config `language`（默认 zh-CN）；首次启动把三份预设复制到 `plugins/Starbeam/lang/`，之后可在 data 目录覆盖。`tr(key,args...)` 用 `{0}` 占位符；缺失键先回退英文再回退键名；`lines(key)` 读取 YAML 列表。1.1 新增 `cmd.status.last_batch_v11` 等 key（三语同步）。
- `api/`：唯一对外契约（`StarbeamAPI`、`SealQueryResult`、`GroupInfo`、`RegionInfo`、`BlockStateOracle`、`BlockClassification`）。**1.1 破坏性变更**：`GroupInfo` 字段 `regionId,id,verdict,size`；Paper `SealQueryResult` 移除 root/anchor 坐标、增加 `groupsTouching`（非 A 可通行格的接触群）；引擎 `SealQueryResult.Current` 用 `firstCell` 取代 `root`/`anchor`。`ApiSurfaceTest` 守住字段集合。

## 3. 常见改动怎么做

### 3.1 改算法（放置/删除/A 群）
1. 先读 [docs/10](docs/10-v1.1-architecture.md) §3–§8 与 `SealEngine` 类头 Javadoc；**不要再引入 `armDir`/根/锚/树/树切/reroot/`B∩A` 合并**。
2. 入口：`applyChanges`（同步）→ κ 更新/射线重算 → **先 A−**：swap-remove → 页标脏 → `floodAdvanced`（种子 UF 类、多源、整分量入桶、早停）或 tiny `floodPlain`；真分裂 `splitGroup` 分桶重标 → **后 A+**：新格连通块 + 邻接旧群 contact union-find → 合并成员 → 返回 `BatchResult`。页拓扑在 `ensureTopology` 中按需重建，A+ 不重建。**最终快照的 fast path**：纯 opening 批 `purePassableBatch`（line min/max 摘要 O(1) escape，只扫 toggle 旧射线，不构造整墙候选集）；placement/混合批 `barrierAhead` O(1) 摘要 + placement 跳过旧 A；变量域 `neighbor()` 带 `map.contains`（19 处替换静态 `offset`）。
3. 阈值常量：`SealEngine.TINY_GROUP_CELLS=512`（默认；`-Dstarbeam.engine.tinyGroupCells=N` 覆盖；`|A_G|<512` → 群内逐格）、`MAX_MULTI_COMPONENTS=8`（`k≥9` → `COMPLEX`）。最终实测采用 512（原 4096）；改阈值只影响性能/缓存策略，必须保证任意阈值下 oracle 对拍一致；9–16 与 span/滞回仍为待实测项（docs/11 O2/O3）。
4. 任何 fast path 只在“有把握”时触发；不满足/异常就回退（`fallbackUsed` → `rebuildIndexFromMap()`），不得发布错误划分。`verify()` 校验 1.1 不变量（AIndex/群/成员/页拓扑/标签）；`oraclePartition()` 是逐格 BFS 分区对拍。
5. 用 `mvn -o test`（**135** tests） + `EngineBench`/`ShapeBench` + 1.1 `benchmark-suite`（PERF.md / `V11Bench`）对比；绝不以单次时间下结论（JIT/GC/服务器负载）。1.1 关键观测：`splitAttempts/splits/merges/floodRuns/floodVisitedCells/floodVisitedPages/floodBulkComponents/floodBulkPages/floodComplexPages/pagesRebuilt/bDirtyGroups/fallbackFloods/nanos`。

### 3.2 加/改一个配置项
`DomainConfig.load/copyForSingle/describe` → `resources/config.yml` → GUIDE 配置表 → Jupiter 测试配置。若是策略相关，纳入 `policyVersion()`。1.1 已加 `runtime.coalesce-window-ms`（默认 250；0 关闭告警/指标）。

### 3.3 加一个事件路径
所有世界改动最终应走 `syncWorldLocations`（批量、读当前世界、与 map 比较、仅提交 diff）；命令/测试直接改世界后用 `applyWorldEdits`；不要在事件回调里直接分析旧/新材料。**积压/未就绪时不得对落后星图做 diff**：新事件路径应入 `StarbeamListener`/`SyncCoalescer` 的 pending 集合（`queueWorldSync`），由 quiescence gate 统一 flush；否则会丢先放后破（ABA）。接管模式始终经 `desiredBarrierAt()`。

### 3.4 加一个区域/加载策略
绑定创建在 `StarbeamService.addRegionBinding/addIslandBinding`；加载/卸载在 `loadRegionInternal/unloadRegion`；每区域 cfg 用 `copyForRegion`。布局校验在 `validateRegionLayoutOrCrash()`，违反必须 `fatalRegionLayout()`（日志 `Starbeam FATAL...` + `Server.shutdown()` + 抛 `RegionLayoutException`；调用点包括 init、onBentoIslandEvent、createRegion）。加地区来源时同步检查：deleted 岛跳过、保护范围包含、3D 不重叠、归档路径不冲突、preload/preload-owners。

### 3.5 加一个 API
在 `api/` 定义接口/record（不可变），实现放 `StarbeamApiImpl`（路由到 `StarbeamService`），保持 `StarbeamAPI.get()` 通过 ServicesManager；更新 GUIDE API 表与示例。1.1 已移除 root/anchor 字段——不要再把它们加回；需要群的代表位置用 `firstCell`（不透明，不承诺稳定）。加 oracle 必须走 `BlockStateOracleRegistry`（线程=主线程、priority、异常/空值降级、统计）。

### 3.6 加一个管理员命令
`StarbeamCommand`（SUBS/switch/help）→ 若涉及地图/区域/物理状态，放 `StarbeamService`/`RegionService`，不要直接操作 `BinaryStarMap` 字段（优先 `SealEngine` 公共方法或新加方法并同步/校验）。可视化类命令只在主线程调 Bukkit API。state 输出优先用 `BatchResult` 1.1 字段，不要打印根/锚。

### 3.7 改 `.sbm` / 群存档
- **`.sbm` v2**：`SbmV2Format/SbmHeader/Writer/Reader` 与 `ArchiveMetadata`、`ArchiveSummaryVerifier`；改格式必须 `formatVersion` bump、旧档明确拒绝/迁移、`SbmV2*Test` 全套 + 变量域测试 + Jupiter `sbm-save/sbm-verify/sbm-load`。页顺序 `((yPage)*pagesZ + zPage)*pagesX + xPage`。
- **群存档 v2（1.1）**：`GroupArchive`（`MAGIC "#STARBEAM-GROUP-ARCHIVE v2"`、`format/parse/export/loadInto/verifyAgainst`；引擎 `exportArchive/importArchive/verifyArchiveAgainst`）。改动时保持：无 `armDir`/根/锚/树；`GROUP` 记录 A 成员 + `bsize` + 可选 B 行；`PAGE` 状态 `SINGLE`/`MULTI`+`C`/`COMPLEX`/`SKIPPED`/`DIRTY`；`EDGE` 规范 `pageA<pageB`、仅干净分量、与拓扑精确对拍；加载 fail-closed（临时索引校验后原子替换）；**v1 必须继续被拒绝**；`GroupArchiveTest` + round-trip + `verifyAgainst` 对拍。v1→v2 离线迁移工具尚未实现（docs/11 §4）。

### 3.8 加/改一条提示文本（i18n）
1. 在 `resources/lang/zh-CN.yml`、`zh-TW.yml`、`en.yml` 同时加同名 key（三份必须 key 对齐；统一用 `{0}`、`{1}`，注意 `%s` 与转义）。
2. 代码中 `import static dev.starbeam.paper.Messages.tr;` 后写 `tr("your.key", arg0, arg1)`；列表用 `Messages.get().lines("your.list")`；命令类用 `send(sender, tr(...))`。
3. 已本地化范围：`StarbeamCommand` 全部提示/帮助/用法、`StarbeamService` 区域生命周期与致命布局返回、`StarbeamPlugin` ready/fatal、`GroupVisualizer` 全部提示。技术报告（`audit`/`auditdeep`/`selftest`/`perf report`/`glass` 审计行/`status` 指标）与底层日志保持英文技术字段；1.1 的 `cmd.status.last_batch_v11` 等新 key 已加入三语。
4. 验收：`pyyaml` 校验三份 key 集合一致；Jupiter 上分别用 `STARBEAM_LANG=en` 与默认（zh-CN）启动，`/starbeam help`、`/starbeam oracle status` 文案正确；`plugins/Starbeam/lang/*.yml` 已生成可编辑副本。

## 4. 构建、测试、验收

```powershell
cd <clone-dir>
mvn -o test                      # 135 tests: core 9 + reference 12 + engine 93 + paper 21
mvn -o -q clean package          # clean build（13:46 通过）-> starbeam-paper/target/Starbeam-1.1.jar；dist/Starbeam-1.1.jar 已发布
# 引擎基准（独立 JVM）：
java -Xmx2G -cp 'starbeam-engine/target/classes;starbeam-core/target/classes' dev.starbeam.engine.bench.EngineBench 200 3
java -Xmx3G -cp 'starbeam-engine/target/classes;starbeam-core/target/classes' dev.starbeam.engine.bench.ShapeBench benchmarks/shape-bench.csv
```

- 1.1 的 `EngineBench` 输出 `baselineIndexMs`、`heapUsedMB`、各操作 `ms` 与 `BatchResult` 行（`splitAttempts/splits/merges/floodRuns/floodVisitedCells/floodVisitedPages/floodBulkComponents/floodBulkPages/floodComplexPages/pagesRebuilt/bDirtyGroups` 等）；`ShapeBench` 用法 `[outCsv] [--no-delete] [--only=name1,name2]` 不变，仓库中 `benchmarks/shape-bench.*` 仍是 1.0 数据。
- 1.1 最终基准：同级工作区 `benchmark-suite/results/v1.1/PERF.md`（2026-12-21；最终源码 `SealEngine.java` SHA256 `8234971C…E17E1F7`；`perf.csv` **925 行、0 failures**、57.2 s；单次全量运行/共享机器，与 1.0 非同条件 A/B）；实机 `live-smoke/REPORT.md`；几何探针 `PAGE_TOPOLOGY.md`；原始 `perf.csv`/日志/探针在 `benchmark-suite/results/v1.1/`。修改引擎后须重跑（`run-v11-bench.ps1`/重新冻结快照）；不要把旧 smoke 或估计写成发布结论。
- 说明：`target/surefire-reports` 可能残留已删除的 `SealEngineR0Test` 或 probe 报告；统计当前测试数请以当前测试源码/最近一次 `mvn -o test` 为准（当前 **135**：core 9 + reference 12 + engine 93 + paper 21）。

本地测试服示例：Paper 1.20.1-196 + Java 17；`java -Xms1G -Xmx2G -jar paper-1.20.1-196.jar nogui`（**workdir 必须是服务器目录**）。RCON 工具 `tools/rcon.py` 从 `STARBEAM_RCON_HOST/PORT/PASSWORD` 环境变量读取凭据，仓库不保存密码。

每次发布前的最低验收：
1. `mvn -o test` / `mvn -o -q clean package` 全绿（1.1 当前 **135**；最终 clean build 13:46 exit 0）；
2. 构建/复制 jar 到 `<server>/plugins/`（删除旧 `Starbeam-*.jar`，避免双载）；发布产物为 `dist/Starbeam-1.1.jar`（379,063 B，SHA256 `846359A1…B929`；同源 clean 重建 hash 可能因时间戳不同）；**先备份/迁移 1.0 群存档 v1（1.1 不加载）**；
3. 启动 → 查日志 `Starbeam ready` / `Region ... loaded` / 无 `FATAL`、无 Watchdog（冷启动见 §5）；
4. `/starbeam regions`、`/starbeam at <点>`、`/starbeam groups`（无根/锚）、`/starbeam selftest`（仅当测试区基线 A=0；`barrier-list` 需含 STONE 或改 passable-list，测试中心 `test.center-*` 在区域内）、`/starbeam sbm-verify`、`/starbeam archivecheck`（v2）、`/starbeam api`；1.1 还需：`/starbeam runtime` 看 coalesce 统计、积压期间查询 PENDING 且恢复后精确、`runtime pause`+`notify` 无 watchdog（`deferredTicks` 退避）、archive v2 round-trip、`auditdeep`/`verify`、接管/多语言/mini 场景复跑；**最终 jar 已过：selftest 8/8、auditdeep、pause+notify、box10；较早 13:06 jar 已过 shell200/128/64 与 archive v2/SBM**；剩余：shell200 最终 jar 重跑、archive 冷重启、v1 拒绝实机、1.0 常规玻璃房/按岛/接管/i18n 全量复跑；
5. 关服 `stop`，确认服务器 Java 进程退出；备份被改动区域的 `starmap/regions/<id>/domain.sbm` 与 `group-archive/regions/<id>/latest.tsv`（v2）。

## 5. 已知设计约束 / 维护陷阱

- **1.1 无树**：不要复活 `armDir`/根/锚/树切/reroot/`B∩A`；`docs/00–07`、ADR-009 是 1.0 历史，冲突时以 docs/10、IMPLEMENTATION、源码为准。
- **冷启动同步扫描**：`rebuildBaseline` 在主线程顺序加载 chunk + 扫描；192×256×192 冷启动约 8–15 s，大图会触发 Paper 10s watchdog early-warning（1.0 记录 800 有一次被 watchdog 终止）。1.1 未改基线扫描模型；`preload-owners` 可只载活跃岛。
- **`selftest` 假定测试区基线 A=0/groups=0**；1.1 的自测用“群成员落在测试立方体内”判据（无根）；在已有空气群区域执行会失败（是测试假设，不是引擎错误）。
- **`regions.mode: islands` 只管理 `domain.world`**；AcidIsland 等其他世界的岛不建绑定；`deleted=true` 的 BentoBox 记录跳过。
- **接管模式**：oracle 在主线程被调用（含 baseline 全扫），必须快；返回 null/异常降级；oracle 激活时禁用 `sbm-load/archiveload`（要求 fresh scan），`.sbm` policy 带 `+takeover`；注册/注销会下一 tick 重扫已加载区域。
- **性能追踪本身有开销**：`sync_ms` 包含 tracker 与 `Queued event batch` 日志；评估生产算法先 `debug.log-batches: false` 且 `/starbeam perf off` 做 A/B。CSV 环形缓冲（最近 2048 条）；关服写最终摘要+CSV。旧数据（GLASS_HOUSE_AUDIT）是 1.0 逐次放置；新构建逐次 PLACE/BREAK。
- **布局校验**：`validateRegionLayoutOrCrash()` 依据 `protectionRange`（非 `range`）；`size` 要 `>= 2*(protection+margin+1)`；`auto-size` 只扩到满足保护范围；改规则要同步 `addIslandBinding` 与错误提示/文档。
- **1.1 剩余性能热点（PERF.md §8，最终 8234971C 快照）**：**真分裂/placement 批**——整墙 0.60–0.83 s（中位 0.71 s；其中约 0.38–0.56 s 是 39,204 个 placement toggle 的候选/星闭包扫描）、关门单格 0.22–0.26 s（纯全群 flood+重标 O(|G|)）；200³ 基线本次 517–708 ms（中位 653；仍快于 1.0 参考，波动大，建议干净进程复测）；batch256 repair 约 21 ms；`boundaryOf` 按需 0.24–0.27 s；`isOpen` 首调 0.894 ms。**已解决/不再是热点**：A+ 整墙恢复 86 ms（原 6.4–6.8 s）、tiny 阈值悬崖（box16 A−1 0.033–0.061 ms）、shell128 基线（123–151 ms vs 1.0 168.1）。优化时不得牺牲 oracle 对拍与 `verify()`，改后重跑 PERF。
- **页拓扑/阈值**：`MAX_MULTI_COMPONENTS=8`（`k≥9` → `COMPLEX`，无标签/格列表、不持久化）；`TINY_GROUP_CELLS=512`（默认，可 `-Dstarbeam.engine.tinyGroupCells=N` 覆盖；`|A_G|<512` → 群内逐格 BFS，**不退回页级节点**；≥512 的群如 box10/net4/sphere9/box16/dumbbell/pipegrid 走 advanced flood；仅 thinwall 27 等 `<512` 群仍逐格）。`box8`（512→A−1 后 511）边界未在 probe 中、预计 ~0.1–0.3 ms；9–16 策略/span/滞回仍待实测（docs/11 O2/O3），改后跑 dumbbell、9/16/64 分量合成、box16/18、阈值上下测试。
- **变量域/邻接边界**：`BinaryStarMap` 的邻接统一走 `neighbor()`（带 `map.contains` 的边界检查；19 处替换静态 1024 有界的 `offset`）。改回静态 offset 会在紧凑域（如 224×320×224）触发 AIOOBE（13:24 的 4010/3920 回归）；`VariableDomainTest` 4 项含该回归；新增边界路径必须保留 `contains`。
- **`AIndex`/`PageTopology` 不变量**：A 增删必须触发 `PageListener` 置脏页；只改 `memberIndex`/`gid` 不失效；`SINGLE`/`MULTI` 的 `labels`/`cells` 必须覆盖该页全部 A 且每分量同一 `gid`；`COMPLEX` 不保留标签/格列表；`EDGE` 与拓扑精确对拍。`verify()`/oracle 对拍别绕过。
- **B 缓存**：`apply` 只失效 `openValid`/`c(p)` 邻域，不扫描 B；`isOpen` 遇 `openValid` 直接返回，否则逐成员按需算；`verdictCached` 只是信息钩子；`boundaryOf` 不进判定路径。`allBarrierToggles` 的 SEALED 复用保持正确。
- **合并/积压**：`SyncCoalescer` 只在区域 quiescent 时做世界 diff；不要在 backlog 时直接读世界比较 map（会 ABA）。`runtime.coalesce-window-ms` 是软窗口，不是超时丢弃；`OVERLOADED` 拒绝保留 pending 重试。**延后 flush 必须走 `FlushPolicy`/`runTaskLater ≥1 tick` 退避（1→2→5→10）**——禁止在 `flush()` 内 0-delay `runTask`（13:06 jar 实机同 tick 递归 `deferredTicks=52820` <1 s → Paper watchdog；`FlushPolicyTest` 7 项 + 实机 pause+notify 回归）。
- **Jupiter 当前配置（1.0 现场，1.1 需复核）**：`regions.mode: islands`, `size 192/256/192`, `auto-size: true`, `preload: false`, `preload-owners: [<owners>]`, `policy.mode: barrier-list`, `barrier-list: [GLASS]`, `diagnostics.track-player: Tenfrend_b`；1.1 新增 `runtime.coalesce-window-ms: 250`（默认）。玻璃房 1.0 审计数据见 `benchmarks/`（历史）。
- **`verify()` 已是 1.1 版**（校验 AIndex/群/成员/页拓扑/标签；`oraclePartition()` 逐格 BFS）；不要改回 1.0 树路径/根可达检查。
- 修改 `BinaryStarMap` 页/线索引或 `AIndex.pageOf` 时二者必须一致（`pageIndex`/`pageOf` 都按紧凑 `((y>>4)*pagesZ+(z>>4))*pagesX+(x>>4)`）；`PageTopology` 的局部索引 `x|z<<4|y<<8` 与 dump/archive 一致；`ArchiveSummaryVerifier` 已按尺寸动态。
- **版本/产物**：`plugin.yml` 与全部 pom 模块已 `1.1`；**`dist/Starbeam-1.1.jar` 已发布**（379,063 B，SHA256 `846359a1c0918cf4ee2d899b99d0c861f2890c0c4e469670031b53860449b929`；`dist/Starbeam-1.0.jar` 保留为历史 1.0；`SHA256SUMS.txt` 已含二者）；`v1.1` tag/commit 待 lead。
- 历史文档（`docs/00–07`、ADR-005/007/009）保留设计讨论原貌并带 1.1 状态横幅；若与当前实现冲突，以 docs/10、GUIDE/IMPLEMENTATION/源码为准，并在修改时留一句“superseded by …”。

## 6. 版本与发布流程

- 当前 **1.1**（2026-12-21；引擎已冻结、全测通过、最终 PERF 与 live smoke 已完成；1.0 是上一发布，tag `v1.0`）。后续功能版本 1.2、…；修 bug 可发 1.1.1；对外版本保持 `major.minor[.patch]`。
- **发版状态**：`pom.xml` 全部模块与 `plugin.yml` 已 1.1；`dist/Starbeam-1.1.jar`（SHA256 `846359A1…B929`）与 `SHA256SUMS.txt` 已就绪；`CHANGELOG.md`/README*/GUIDE/IMPLEMENTATION/本手册已同步。**剩余**：`v1.1` tag/commit（lead）；如再构建，同源 clean rebuild 的 jar hash 可能因时间戳不同，以 `SHA256SUMS.txt` 为准；Jupiter 最终 jar 的 shell200 重跑、archive 冷重启、v1 拒绝实机、1.0 常规玻璃房/按岛/接管/i18n 全量复跑未做（live 已过：最终 jar selftest 8/8、auditdeep、pause+notify、box10；较早 jar shell200/128/64、archive v2/SBM）。
- **格式/兼容**：`.sbm` v2 不变；群存档 v2 是 1.1 新格式，v1 明确拒绝。若再改群存档格式，必须 bump magic/format、给出 v1/v2 拒绝或迁移路径；旧档不得被静默误用。
- 本文档与 `CHANGELOG.md` 是维护入口；新增文件/命令/API/配置项时顺手在此加一行，避免未来自己考古。

## 7. 发布到 GitHub

仓库已初始化为本地 Git 仓库（1.0 时分支 `main`、tag `v1.0`；1.1 工作分支 `1.1`），可直接推送到 GitHub：

```bash
# 在 GitHub 新建空仓库（不要初始化 README/LICENSE），然后：
git remote add origin https://github.com/<you>/starbeam.git
git push -u origin main --tags
```

- `main` 分支包含源码、文档、`dist/Starbeam-1.1.jar` + `SHA256SUMS.txt`、`benchmarks/` 原始数据、CI workflow；**不包含** `target/`、`libs/`、测试服日志/存档、RCON 密码或本地机器路径（`.gitignore` 已覆盖）。
- `.github/workflows/ci.yml` 在 push/PR 上运行 `mvn -B test` 并上传构建出的插件 artifact；首次构建由 Maven 从公开仓库解析依赖。
- 推荐在 GitHub 新建 Release（tag `v1.1`），附上 `dist/Starbeam-1.1.jar`、`dist/SHA256SUMS.txt`，并把 README 的下载节/徽章中的仓库链接替换为实际地址；GitHub 会自动展示 README 与许可证（GPL-3.0-or-later）。
- 可选：开启 Discussions（玩法/集成展示）、Issues（bug/性能案例）、Security Advisories（见 `SECURITY.md`）；在仓库 About 中填写描述、Topics：`paper`, `minecraft`, `skyblock`, `bentobox`, `airtightness`, `oxygen`, `spatial-index`, `java`。
- 1.1 的 `benchmark-suite/results/v1.1/`（PERF.md、perf.csv、live-smoke/REPORT.md、PAGE_TOPOLOGY.md、bench/）位于同级工作区；如需随仓库发布，可复制到 `benchmarks/v1.1/` 并在 README/IMPLEMENTATION 更新链接（当前为仓库外相对链接）。
