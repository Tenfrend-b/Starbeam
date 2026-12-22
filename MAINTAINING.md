**简体中文** | [English](MAINTAINING.en.md)

# Starbeam 维护手册（给未来的自己）

版本 **1.1**（2026-12-21，第二轮最终；1.0 于 2026-12-20 发布，tag `v1.0`）。  
面向维护者/贡献者；玩家与管理员先读 [GUIDE.md](GUIDE.md)，架构/不变量读 [docs/10](docs/10-v1.1-architecture.md)、[ADR-010](docs/adr/ADR-010-tree-free-flood-v1.1.md)，实现/性能记录读 [IMPLEMENTATION.md](IMPLEMENTATION.md)，迁移/待实测登记读 [docs/11](docs/11-v1.1-migration-and-plan.md)。

> **第二轮（2026-12-21 晚，最终，仍是 1.1）**：最终引擎是 **路径 B 两级归属 + 快否定**（`SealEngine.java` SHA256 `31E58568…D206`）；新增 `starbeam-bridge` 与 `starbeam-standalone`。**下面 §0 是第二轮新增/变化的部分；§1–§7 中第一轮的“AIndex=(group<<32)|memberIndex”“gMembers 成员表”“COMPLEX 逐格 leaf”“135 tests”“最终 SHA 8234971C”“dist jar 379,063 B”等表述已被 §0 取代**（历史细节仍可读）。算法细节：[docs/12](docs/12-round2-algorithms.md)；实测：[ROUND2_BENCH.md](benchmark-suite/results/v1.1/ROUND2_BENCH.md)、[PATHB_REPORT.md](benchmark-suite/results/v1.1/bench-round2/pathb/PATHB_REPORT.md)、[SCENARIOS.md](benchmark-suite/results/v1.1/SCENARIOS.md)、[DEGRADATION.md](benchmark-suite/results/v1.1/DEGRADATION.md)。

## 0. 第二轮（最终）维护须知

### 0.1 数据布局变了：别再按 `gMembers` 想问题

- `AIndex` 值 = **`(blockId << 32) | indexInBlock`**（不是 `(group<<32)|memberIndex`）；`groupOf(p)` 要经块：`ownerOfValue(a.get(p))`。
- 每个非空 16³ 页有 `PageBlocks`（块 id 数组、`aCount`、页内块划分）；`blockPage[b]`、`blockOwner[b]`；群持有块链表（头/尾），每块持有自己的格数组。**群的成员 = 块格数组的拼接**；没有整群 `gMembers` 连续数组可重写。
- 改任何 A−/A+ 代码，保持四条不变量（`verify()` + `TwoLevelOwnershipTest` 会抓）：① 块只属于一页、只属于一个群；② 每块有 owner；③ 群块链表头尾一致；④ 页内块划分 == 该页 A 的 6 连通分量，且不存在跨群 A-A 接触。
- **A− 顺序**：摘格（块内 swap-remove、`gSize--`、`PageBlocks.aCount--`、标脏邻接）→（仅单格）**快否定** `fastNegates`：命中则**直接返回**（不重分区、不块图 flood）→ 未命中/多格：`reblockPages(失去 A 的页)` → 块图 flood（`floodBlockGraph`；种子=挨着被删格的幸存块；种子全连通早停；否则按精确分量 `blockOwner` 重指）。**不要把整群幸存格重写或成员表重建加回来**；不要跳过 `reblockPages` 后还按旧块做 flood。
- **A+**：新格连通块建临时块 → 与 6 邻旧群并查集 → 只重分区新增 A 的页 → 临时块释放；合并 = 块链表拼接 + 被吸收块 owner 重指；不要为合并重扫整群。
- **快否定**：只在 `removed.size()==1` 且删后 `gSize[g] > 0` 时尝试；在页重分区**之前**、删格后的 A 状态上判定（壳上格用 `ownerOfValue` 查同群）。`fastNegates` 规则见 docs/12 §3.1；`F_in` 非空且 26 邻接连通、每个 `F_out` 连回 `F_in` 才算命中。**见证失败必须当未分裂处理会出错**——只能回退精确路径，不许把 miss 当 hit。多格删除不走快否定（不计 miss）。开关 `-Dstarbeam.engine.fastNegation=false`（默认 true）/`setFastNegationEnabled`；计数只在启用时累加。
- **COMPLEX 页**：路径 B 下它们只是“页内分量很多的页”，局部块仍是块图普通节点；`PageTopology`（`UNBUILT`/`SINGLE`/`MULTI`/`COMPLEX`）保留给存档/诊断，flood 只在访问页数 ≤128（`-Dstarbeam.engine.warmTopologyPages`）时预热拓扑；全量大分裂不再重建拓扑（`pagesRebuilt=0`）。`TINY_GROUP_CELLS=512` 仍决定小群逐格 DFS（`floodTiny`）。
- **没有 `SplitStrategy`/`STREAM`/`PARALLEL`**：那是 engine-opt 的路径 A 对照分支（`round2_ab_*`）；不要把它当最终 API 或写进新文档。
- **新计数器/查询**：`ownerPagesReblocked`、`ownerCellsReblocked`（只计重分区页内格数，不是整群）、`ownerBlockRelabels`、`ownerReblockNanos`、`ownerAdjacencyNanos`、`ownerFloodNanos`、`ownerWarmNanos`、`scanNanos`、`mutateNanos`、`fastNegated`、`fastNegationMisses`；`ownerBlocks()`、`ownerPages()`；`statsLine()` 末尾 `owners[blocks=…,blockHigh=…,adjDirty=…]`。旧引擎没有这些列（CSV 为空，不是 0）。

### 0.2 模块地图新增

| 模块 | 职责 | 从哪里读起 |
|---|---|---|
| `starbeam-engine`（变） | `SealEngine` 路径 B：`PageBlocks`（新）、`reblockPages`、`floodBlockGraph`、`fastNegates`/`shellFlood`；`PageTopology` 退为惰性/诊断；`AIndex` 值改块编码；`TwoLevelBench`（`src/test`，独立运行）与 `TwoLevelOwnershipTest` 6、`SealEngineFastNegationTest` 7 | `SealEngine.java` 类头 Javadoc（Path B 摘要）；docs/12；本手册 §0.1 |
| `starbeam-bridge`（新，纯 Java） | `SyncCoalescer`、`FlushPolicy`、`WorldKey`；Paper 与 standalone **共用同一实现**；20 tests（`FlushPolicyTest` 7、`SyncCoalescerTest` 10、`WorldKeyTest` 3 左右，以源码为准） | `dev.starbeam.bridge.*` |
| `starbeam-standalone`（新，纯 Java） | `VirtualWorld`、`StandaloneRegion`、`StandaloneService`、`HeadlessBridge`、`StandaloneShell`、`Smoke`、`Bench`、`GeometryCatalog`/`GeometryBench`、`StandaloneMain`、`R512Torus`/`ExtremeBench`；20 tests（含 R512TorusTest 5）；可执行 shaded jar | [starbeam-standalone/README.md](starbeam-standalone/README.zh-CN.md)；`examples/scenario.txt` |
| `starbeam-paper`（变） | `StarbeamListener` 改为 import `dev.starbeam.bridge.{SyncCoalescer,FlushPolicy,WorldKey}`；pom 依赖 bridge 并在 shade `<includes>` 里打包 `dev.starbeam:starbeam-bridge`（否则运行期 `NoClassDefFoundError`）；原本地两份类/测试删除；paper 测试剩 4（`RuntimeQuiescenceContractTest` 2、`ApiSurfaceTest` 2） | `starbeam-paper/pom.xml`、`StarbeamListener` |

**共享 vs 宿主胶水**：core/engine/bridge 是共享代码；`starbeam-paper` 与 `starbeam-standalone` 各自保留宿主胶水（`StarbeamListener.flushBody` ↔ `HeadlessBridge.flushBody`，`StarbeamService`/`RegionService` ↔ `StandaloneService`/`StandaloneRegion`）。**改合并台账/退避/`flushBody` 契约时，两边必须一起改并跑两边测试**。Paper 专属（Bukkit 事件、Material→BARRIER、BentoBox/CoreProtect、命令/i18n、可视化、权限、`PlacementPerfTracker`）未移植到 standalone。

### 0.3 构建、测试、验收（最终值）

```powershell
cd starbeam-project\starbeam
mvn -o -q clean package        # 19:31:24 exit 0（最终构建）；-> starbeam-paper/target/Starbeam-1.1.jar（395,288 B / F910CD9E…33DEF4）
mvn -o test                    # 172 tests: core 9 + reference 12 + engine 107 + bridge 20 + standalone 20（含 R512TorusTest 5）+ paper 4
java -jar starbeam-standalone\target\Starbeam-1.1-standalone.jar smoke        # 38 passed, 0 failed（standalone-core 复验）
java -jar starbeam-standalone\target\Starbeam-1.1-standalone.jar geometries --out geometries.csv
```

- 最终构建/哈希：plugin jar `395,288 B` `F910CD9EA8AD80F20DCD57CA6A4016E6BCE6383ABF1C9F6CDD76A8173C33DEF4`；standalone jar `381,733 B` `C85D464C5EEBAF8449BE631A9711D4A0642B6304D445EDB744264A9C5E909747`；`dist/` 与 `SHA256SUMS.txt` 已同步最终构建。
- 改引擎后：至少跑 `SealEngineFloodTest`、`SealEngineFastNegationTest`、`TwoLevelOwnershipTest`、`SealEngineRandomTest`、`VariableDomainTest`；重跑 A/B（`bench-round2/pathb/`，同 bench 纯 1.1 / flat+FN / 新引擎）与 `run-round2.ps1 -Profile new`；快否定开关对照用 `-Dstarbeam.engine.fastNegation=false`。**不要拿旧摆放和官方摆放的数字相减**；同轮同 bench 的相对值才可靠。
- 改 `PageBlocks`/`reblockPages`/`floodBlockGraph`/`fastNegates`：先读 docs/12 §2–§3 与 `PATHB_REPORT.md` §2；`verify()`/oracle/随机对拍与 `SealEngineFastNegationTest` 的 F_in/F_out 边界用例必须全绿；不要为了少一次 miss 放松见证条件。
- 改 bridge/standalone：`mvn -o -q test`（或 `-pl starbeam-bridge,starbeam-standalone -am`）并跑 `smoke` + `examples/scenario.txt`；Paper 侧 `Starbeam-1.1.jar` 重新打包后确认含 `dev/starbeam/bridge/*.class`。
- 验收/实机：最终版 Paper 高负载压测见 [stress-live/REPORT.md](benchmark-suite/results/v1.1/stress-live/REPORT.zh-CN.md)（含 17 形状、长墙逐块、pause+resume、auditdeep、无 watchdog）；模组最小上限全量见 [kernel-mincap-all/REPORT.md](benchmark-suite/results/kernel-mincap-all/REPORT.zh-CN.md)。旧 `live-smoke/` 为第一轮记录。

### 0.4 仍然要记住的坑（更新）

- **放置扫描是剩余最大项**：`shell200` 整墙 439 ms 里约 328 ms 是 39,204 个改动的逐个 A− 判定/登记（`scanNanos`）；路径 B 只改洪水/重归属，没动它；要做的是改登记/候选判定，不是再改块图。
- **快否定 miss 的代价**：miss 会先重分区受影响页、再块图 flood；48³ 逐块墙 9 次 miss 各约 1 ms，所以 Path B 的逐块墙（20–32 ms）反而比 flat+FN（10.6–15.3 ms）慢。若优化 miss 路径，先保证正确性再降本。
- **小形状基线成本**：每个非空页多一次页内分区：`shell64` +2.7 ms、`manifold` +4.6 ms。旧摆放 `TwoLevelBench` 的“A+ 小恢复”回退没有复现（shell64 restore 2.56 vs 2.53 ms），但**官方摆放全量暴露 A+ 回退**：A+ 对每个新增 A 的页整页 `reblockPages` → 单格 A+1 `shell200` 0.0087→0.168 ms、逐块拆墙 111→4,970 ms（45×）、逐块外壳搭 `shell128` 1.48→13.04 s；`shell64` 基线、`manifold` 基线也各多约几 ms。整批合并/开门仍便宜。lead 已安排 A+ 增量 block 修复（不整页重 block），最终以 ROUND2_BENCH §9 / SCENARIOS §3.8 为准。
- **快否定关掉**：200³ 逐块墙退化到 18.5 s（hit=0，39,204 flood），说明开关有效且快否定对路径 B 是必需的；发布/基准别默认关它。
- **未测/未做**：长细 1 格通道、分散多洞、2 GB 整墙真分裂内存、`shell200` 逐块外壳拆、`shell128` 逐块外壳拆进 CSV、1×1 管阵耗时、连续 16×16 模组负载；模组室内/整墙/门洞无 harness 场景。都写在 SCENARIOS §8 与 ROUND2_BENCH §11。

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
- `GroupVisualizer`：`/starbeam viz`；A 格中心白色 `END_ROD`（count=1/offset=0/speed=0），60 tick=3 秒刷新；ghost 红 `REDSTONE`。默认 24 格/30 秒，最大 32 格/120 秒。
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
mvn -o test                      # 172 tests: core 9 + reference 12 + engine 107 + bridge 20 + standalone 20（含 R512TorusTest 5）+ paper 4
mvn -o -q clean package          # clean build（最终 19:31:24 通过）-> starbeam-paper/target/Starbeam-1.1.jar（395,288 B / F910CD9E…33DEF4）；standalone 见下
java -jar starbeam-standalone\target\Starbeam-1.1-standalone.jar smoke   # 38 passed, 0 failed
# 引擎基准（独立 JVM）：
java -Xmx2G -cp 'starbeam-engine/target/classes;starbeam-core/target/classes' dev.starbeam.engine.bench.EngineBench 200 3
java -Xmx3G -cp 'starbeam-engine/target/classes;starbeam-core/target/classes' dev.starbeam.engine.bench.ShapeBench benchmarks/shape-bench.csv
```

- 1.1 的 `EngineBench` 输出 `baselineIndexMs`、`heapUsedMB`、各操作 `ms` 与 `BatchResult` 行（`splitAttempts/splits/merges/floodRuns/floodVisitedCells/floodVisitedPages/floodBulkComponents/floodBulkPages/floodComplexPages/pagesRebuilt/bDirtyGroups` 等）；`ShapeBench` 用法 `[outCsv] [--no-delete] [--only=name1,name2]` 不变，仓库中 `benchmarks/shape-bench.*` 仍是 1.0 数据。
- 1.1 最终基准：仓库内 `benchmark-suite/results/v1.1/PERF.md`（2026-12-21；最终源码 `SealEngine.java` SHA256 `8234971C…E17E1F7`；`perf.csv` **925 行、0 failures**、57.2 s；单次全量运行/共享机器，与 1.0 非同条件 A/B）；实机 `live-smoke/REPORT.md`；几何探针 `PAGE_TOPOLOGY.md`；原始 `perf.csv`/日志/探针在 `benchmark-suite/results/v1.1/`（原始数据入口见 [RAW_DATA.zh-CN.md](benchmark-suite/results/RAW_DATA.zh-CN.md)）。修改引擎后须重跑（`run-v11-bench.ps1`/重新冻结快照）；不要把旧 smoke 或估计写成发布结论。
- 说明：`target/surefire-reports` 可能残留已删除的 `SealEngineR0Test` 或 probe 报告；统计当前测试数请以当前测试源码/最近一次 `mvn -o test` 为准（最终 **172**：core 9 + reference 12 + engine 107 + bridge 20 + standalone 20（含 R512TorusTest 5）+ paper 4）。

本地测试服示例：Paper 1.20.1-196 + Java 17；`java -Xms1G -Xmx2G -jar paper-1.20.1-196.jar nogui`（**workdir 必须是服务器目录**）。RCON 工具 `tools/rcon.py` 从 `STARBEAM_RCON_HOST/PORT/PASSWORD` 环境变量读取凭据，仓库不保存密码。

每次发布前的最低验收：
1. `mvn -o test` / `mvn -o -q clean package` 全绿（最终 **172**；clean build 19:31:24 exit 0，standalone full tests 172 全绿）；
2. 构建/复制 jar 到 `<server>/plugins/`（删除旧 `Starbeam-*.jar`，避免双载）；最终构建 `starbeam-paper/target/Starbeam-1.1.jar`（395,288 B，SHA256 `F910CD9E…33DEF4`，19:31:24 最终构建）或同步后的 `dist/Starbeam-1.1.jar`（同源 clean 重建 hash 可能因时间戳不同）；**先备份/迁移 1.0 群存档 v1（1.1 不加载）**；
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
- **1.1 剩余性能热点（第二轮最终：路径 B + 快否定）**：**整墙砌墙的放置扫描**——旧 1024³ 摆放的 `TwoLevelBench` 中 `shell200` 439 ms 里约 328 ms 是 39,204 个改动的逐个判定/登记（`scanNanos`），路径 B 没动它；该旧摆放整墙真分裂中位 439 ms（三轮 514/439/367 ms；同 bench 独立探针 349–439 ms）。**关门单格**：官方 208³ 最终全量 p50 **2.85 ms**（n=9；重复压力 10 次 p50 **1.35 ms**）；旧摆放 `TwoLevelBench` 1.76 ms（`shell128` 0.6–1.6、`shell64` 0.31–1.35 也是旧摆放）。**单管 3×3 截面整批切断**：官方压力 ×40 p50 **0.116 ms**（旧摆放 `TwoLevelBench` 0.591 ms）。旧摆放大群合并/开门 0.10–0.21 ms、整墙恢复 30.7–44.5 ms；官方最终全量整墙恢复 p50 30.2 ms（`stress_shell200_wall_restore`，n=6）。**有序逐块砌墙**：官方最终全量 39,204 步总 **1,579 ms**、p50 0.0259 ms（39,035/39,204 命中，169 miss = 168 回滚 + 1 分裂）；**逐块拆墙**：官方最终全量总 **526.6 ms**、p50 0.0079 ms（`splits=0`、`flood=0`、`merges=39,205`，重尾来自 A+ 合并/块重归属，max 124.4 ms）。**基线**：官方 208³ 摆放 p50 **662.4 ms**（n=2；空闲复测 520.9 ms，n=3）；旧摆放 200³ 633 ms / 128 116 ms / 64 14.2 ms / manifold 11.9 ms（噪声大；64³ +2.7 ms、manifold +4.6 ms 是页内分区开销）。**未解决**：复杂/稀疏/小群、随机逐块拆外壳（64³ 23,064 步 49 s，1.0/早期测量）、`boundaryOf` 诊断、batch256 相关（第一轮数据见 PERF.md）。优化时不得牺牲 oracle 对拍与 `verify()`，改后重跑 `round2_new_*` 与 `PATHB_REPORT` 的同 bench A/B。
- **页拓扑/阈值**：`MAX_MULTI_COMPONENTS=8`（`k≥9` → `COMPLEX`，无标签/格列表、不持久化）；`TINY_GROUP_CELLS=512`（默认，可 `-Dstarbeam.engine.tinyGroupCells=N` 覆盖；`|A_G|<512` → 群内逐格 BFS，**不退回页级节点**；≥512 的群如 box10/net4/sphere9/box16/dumbbell/pipegrid 走 advanced flood；仅 thinwall 27 等 `<512` 群仍逐格）。`box8`（512→A−1 后 511）边界未在 probe 中、预计 ~0.1–0.3 ms；9–16 策略/span/滞回仍待实测（docs/11 O2/O3），改后跑 dumbbell、9/16/64 分量合成、box16/18、阈值上下测试。
- **变量域/邻接边界**：`BinaryStarMap` 的邻接统一走 `neighbor()`（带 `map.contains` 的边界检查；19 处替换静态 1024 有界的 `offset`）。改回静态 offset 会在紧凑域（如 224×320×224）触发 AIOOBE（13:24 的 4010/3920 回归）；`VariableDomainTest` 4 项含该回归；新增边界路径必须保留 `contains`。
- **`AIndex`/`PageTopology` 不变量**：A 增删必须触发 `PageListener` 置脏页；只改 `memberIndex`/`gid` 不失效；`SINGLE`/`MULTI` 的 `labels`/`cells` 必须覆盖该页全部 A 且每分量同一 `gid`；`COMPLEX` 不保留标签/格列表；`EDGE` 与拓扑精确对拍。`verify()`/oracle 对拍别绕过。
- **B 缓存**：`apply` 只失效 `openValid`/`c(p)` 邻域，不扫描 B；`isOpen` 遇 `openValid` 直接返回，否则逐成员按需算；`verdictCached` 只是信息钩子；`boundaryOf` 不进判定路径。`allBarrierToggles` 的 SEALED 复用保持正确。
- **合并/积压**：`SyncCoalescer` 只在区域 quiescent 时做世界 diff；不要在 backlog 时直接读世界比较 map（会 ABA）。`runtime.coalesce-window-ms` 是软窗口，不是超时丢弃；`OVERLOADED` 拒绝保留 pending 重试。**延后 flush 必须走 `FlushPolicy`/`runTaskLater ≥1 tick` 退避（1→2→5→10）**——禁止在 `flush()` 内 0-delay `runTask`（13:06 jar 实机同 tick 递归 `deferredTicks=52820` <1 s → Paper watchdog；`FlushPolicyTest` 7 项 + 实机 pause+notify 回归）。
- **Jupiter 当前配置（1.0 现场，1.1 需复核）**：`regions.mode: islands`, `size 192/256/192`, `auto-size: true`, `preload: false`, `preload-owners: [<owners>]`, `policy.mode: barrier-list`, `barrier-list: [GLASS]`, `diagnostics.track-player: Tenfrend_b`；1.1 新增 `runtime.coalesce-window-ms: 250`（默认）。玻璃房 1.0 审计数据见 `benchmarks/`（历史）。
- **`verify()` 已是 1.1 版**（校验 AIndex/群/成员/页拓扑/标签；`oraclePartition()` 逐格 BFS）；不要改回 1.0 树路径/根可达检查。
- 修改 `BinaryStarMap` 页/线索引或 `AIndex.pageOf` 时二者必须一致（`pageIndex`/`pageOf` 都按紧凑 `((y>>4)*pagesZ+(z>>4))*pagesX+(x>>4)`）；`PageTopology` 的局部索引 `x|z<<4|y<<8` 与 dump/archive 一致；`ArchiveSummaryVerifier` 已按尺寸动态。
- **版本/产物**：`plugin.yml` 与全部 pom 模块已 `1.1`；当前发布产物 `dist/Starbeam-1.1.jar`（422,399 B，SHA256 `68C26293018AEC5240709F4DAACE26B4DF84FEE5ED94EFACCAA2B2F3D39DFB8D`）与 `dist/Starbeam-1.1-standalone.jar`（381,733 B，`C85D464C…9747`）；Paper 高负载压测使用的 395,288 B / `F910CD9E…` 与 19:31 的 395,017 B / `3A958206…` 是历史测量构建，不是当前 dist；`dist/Starbeam-1.0.jar` 保留为历史 1.0；`v1.1` tag/commit 已更新到第二轮最终提交。
- 历史文档（`docs/00–07`、ADR-005/007/009）保留设计讨论原貌并带 1.1 状态横幅；若与当前实现冲突，以 docs/10、GUIDE/IMPLEMENTATION/源码为准，并在修改时留一句“superseded by …”。

## 6. 版本与发布流程

- 当前 **1.1**（2026-12-21；引擎已冻结、全测通过、最终 PERF 与 live smoke 已完成；1.0 是上一发布，tag `v1.0`）。后续功能版本 1.2、…；修 bug 可发 1.1.1；对外版本保持 `major.minor[.patch]`。
- **发版状态（第二轮，仍是 1.1；2026-12-22 审计更新）**：`pom.xml` 全部模块与 `plugin.yml` 已 1.1；测量时反应堆 172 tests、当前发布反应堆 213 tests（本次审计运行 `mvn -o -q test` 全绿）；当前发布产物见上一条，历史 19:31/19:55 测量构建为 395,017 B / `3A958206…` 与 395,288 B / `F910CD9E…`；`dist/` 与 `SHA256SUMS.txt` 一致；`CHANGELOG.md`/README*/IMPLEMENTATION/本手册/docs/12 已记录第二轮数据。**剩余**：Jupiter 常规 1.0 流程（玻璃房/按岛/接管/i18n）全量复跑、archive 冷重启、v1 拒绝实机等第一轮遗留项仍未做。
- **格式/兼容**：`.sbm` v2 不变；群存档 v2 是 1.1 新格式，v1 明确拒绝。若再改群存档格式，必须 bump magic/format、给出 v1/v2 拒绝或迁移路径；旧档不得被静默误用。
- 本文档与 `CHANGELOG.md` 是维护入口；新增文件/命令/API/配置项时顺手在此加一行，避免未来自己考古。

## 7. 发布到 GitHub

仓库已初始化为本地 Git 仓库（1.0 时分支 `main`、tag `v1.0`；1.1 工作分支 `1.1`），可直接推送到 GitHub：

```bash
# 在 GitHub 新建空仓库（不要初始化 README/LICENSE），然后：
git remote add origin https://github.com/<you>/starbeam.git
git push -u origin main --tags
```

- `main` 分支包含源码、文档、`dist/Starbeam-1.1.jar` + `SHA256SUMS.txt`、`benchmarks/` 原始数据、`benchmark-suite/` 原始性能数据（大型 CSV 为 `.csv.gz`）、日志、探针源码与复跑脚本，以及 CI workflow；**不包含** `target/`、第三方库 `libs/`、下载/服务端运行目录（`downloads/`、`servers/`）、RCON 密码（本地测试密码已脱敏）或第三方工具二进制。原始数据的范围、压缩与脱敏规则见 [RAW_DATA.zh-CN.md](benchmark-suite/results/RAW_DATA.zh-CN.md)。
- `.github/workflows/ci.yml` 在 push/PR 上运行 `mvn -B test` 并上传构建出的插件 artifact；首次构建由 Maven 从公开仓库解析依赖。
- 推荐在 GitHub 新建 Release（tag `v1.1`），附上 `dist/Starbeam-1.1.jar`、`dist/SHA256SUMS.txt`，并把 README 的下载节/徽章中的仓库链接替换为实际地址；GitHub 会自动展示 README 与许可证（GPL-3.0-or-later）。
- 可选：开启 Discussions（玩法/集成展示）、Issues（bug/性能案例）、Security Advisories（见 `SECURITY.md`）；在仓库 About 中填写描述、Topics：`paper`, `minecraft`, `skyblock`, `bentobox`, `airtightness`, `oxygen`, `spatial-index`, `java`。
- 1.1 的 `benchmark-suite/results/v1.1/`（PERF.md、perf.csv、live-smoke/REPORT.md、PAGE_TOPOLOGY.md、bench/ 及全部 raw CSV/日志/探针）现已随本仓库提交；逐文件清单、SHA-256 与校验/还原方法见 [RAW_DATA.zh-CN.md](benchmark-suite/results/RAW_DATA.zh-CN.md) 与 [RAW_DATA_MANIFEST.csv](benchmark-suite/results/RAW_DATA_MANIFEST.csv)。
