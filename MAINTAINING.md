# Starbeam 维护手册（给未来的自己）

版本 **1.0**（2026-12-20 发布）。下一开发版本从 **1.1** 开始。  
面向维护者/贡献者；玩家与管理员先读 [GUIDE.md](GUIDE.md)，内部算法细节读 [IMPLEMENTATION.md](IMPLEMENTATION.md)。

## 1. 先记住五条不变量

1. **PASSABLE/BARRIER 是唯一底层语义**：`BinaryStarMap` 只存二值；A 集（空气群）是“PASSABLE 且六向星封”的派生集合，永远可由地图重建；群、树只是加速结构，校验失败可整体 `rebuildIndexFromMap()`。
2. **组/树的正确性优先于任何 fast path**：fast path（`tryFastReconnect` 等）失败/不满足条件时必须回退到 exact 路径（`splitGroup`/`exactSplitGroup`/整域重建）；`auditDeep` 用 BFS oracle 验证分区。任何新优化必须保留这条回退与 oracle 对拍。
3. **区域路由只看世界坐标**：`StarbeamService.regionAt(World,x,y,z)`；owner/islandId 只作绑定元数据/加载策略/查询，不参与算法判定。一个区域 = 独立 `BinaryStarMap + SealEngine + StarbeamRuntime + .sbm + 群存档`。
4. **单写者/发布**：`StarbeamRuntime` 的 worker 是唯一写者；主线程只提交有界命令；查询读已发布状态并做 revision/epoch freshness gate，`PENDING`/`UNAVAILABLE` 绝不当作 `SEALED`。
5. **策略/归档必须绑定**：`DomainConfig.policyVersion()`（含 barrier-list、`+takeover`）与 `worldKey/origin/size` 进入 `.sbm`/群存档校验；改策略或尺寸后旧归档被安全拒绝并回退世界扫描；不要让不兼容状态被 warm-load。

## 2. 模块地图

| 模块 | 职责 | 从哪里读起 |
|---|---|---|
| `starbeam-core` | 共享基础类型/几何/旧契约 | `src/main/java/dev/starbeam/core/` |
| `starbeam-engine` | **主要算法**：`BinaryStarMap`（可变尺寸 1024 max 域）、`AIndex`（页局部稀疏/稠密 A 集）、`SealEngine`（A 群、树、查询缓存、fast paths、R0/fast reconnect、verify/oracle）、`archive/`（`.sbm` v2 读写/校验/压缩/原子写）、`runtime/`（单写者运行时/seal query freshness）、`GroupArchive`、bench（`EngineBench`、`ShapeBench`） | `SealEngine.java`（约 3.5k 行，按“索引/变更管线→fast reconnect→候选/树→查询/校验/归档接口”分区；改动前先看 `IMPLEMENTATION.md` §2–§7） |
| `starbeam-paper` | Paper 插件：配置、区域管理、事件桥、BentoBox/CoreProtect 接入、可视化/审计/性能追踪、命令、公共 API | `StarbeamService`（区域门面）→ `RegionService`（单区域逻辑）→ `StarbeamListener` / `BentoBoxEvents` / `StarbeamApiImpl` / `StarbeamCommand` |
| `starbeam-seal` / `starbeam-reference` | 旧三值 API/参考实现（保留，21 个 legacy 测试） | 不要与新引擎混用；新功能加在 `starbeam-engine`/`starbeam-paper`。 |

### 2.1 `starbeam-paper` 关键类（按职责）

- `StarbeamPlugin`：生命周期；`saveDefaultConfig`、`DomainConfig.load`、构建 `StarbeamService`、注册监听器/API、延迟初始化（BentoBox 世界晚于插件启用）、`shutdown`。
- `StarbeamService`：多区域门面。拥有 `LinkedHashMap<String,Region>`、`BlockStateOracleRegistry`、`PlacementPerfTracker`。关键方法：`init()`（显式区域+活岛绑定+`validateRegionLayoutOrCrash()`+preload）、`regionAt`、`loadRegion/unloadRegion`、`syncWorldLocations`、`auditGlass`、`registerBlockStateOracle*`、归档/报告门面。`Region` 保存边界/尺寸/owner/islandId/policy/protectionRange/islandCenter。
- `RegionService`：**单张星图**的全部世界侧逻辑：`init`（warm-load 或 baseline）、`rebuildBaseline`、`syncWorldLocations`、`applyWorldEdits`（命令/测试）、`notifyWorldChange`、`auditGlassEnclosure`、`fingerprint/sbmMetadata`、归档路径与保存/加载。`original` 单域时代的类名保留为 `RegionService`。
- `StarbeamListener`：Bukkit 事件 → 去重坐标集合 → 下一 tick `flush` → `service.syncWorldLocations`；同时向 tracker 报 `BlockPlaceEvent`/`BlockBreakEvent`（仅目标玩家）。
- `CoreProtectBridge` / `BentoBoxEvents`：可选集成；CoreProtect 只把 pre-log 坐标当触发器，真正状态仍读世界；BentoBox 事件驱动 `onBentoIslandEvent(reason,world,islandUniqueId)`。
- `DomainConfig`：一次性快照 + `copyForSingle()/copyForRegion()`；`policyVersion()` 是策略身份的唯一来源；新增配置项要同时改 `load`、`copyForSingle`、`describe`、`config.yml`、GUIDE 配置表。
- `BlockStateOracleRegistry` + `api/BlockStateOracle` + `api/BlockClassification`：接管模式。`RegionService.desiredBarrierAt()` 是唯一分类入口；新路径必须经过它，否则接管模式会失效。
- `PlacementPerfTracker`：逐次 PLACE/BREAK 样本；`sync_ms`（主线程，含测量/日志）+ `engine_ms`（worker BatchResult.nanos）。`RegionService.syncWorldLocations` 只有在 tracking 开启时才用 `submitChangesWithFuture`；普通路径不分配 future。
- `GroupVisualizer`：`/starbeam viz`；A 格中心白色 `END_ROD`（count=1/offset=0/speed=0，与 AirRide `SlopeService$ParticleBatch` 同款），60 tick=3 秒刷新；ghost 红 `REDSTONE`。默认 24 格/30 秒，最大 32 格/120 秒。
- `StarbeamCommand` / `SelfTest`：管理员命令与自测；加命令记得 `SUBS`、help、tab（如有）、GUIDE 命令表。
- `Messages` + `resources/lang/{zh-CN,zh-TW,en}.yml`：提示文本本地化。`Messages.init` 在 `StarbeamPlugin.onEnable` 中紧随 `DomainConfig.load` 调用；语言优先级 `STARBEAM_LANG` 环境变量 > `-Dstarbeam.lang` > config `language`（默认 zh-CN）；首次启动把三份预设复制到 `plugins/Starbeam/lang/`，之后可在 data 目录覆盖。`tr(key,args...)` 用 `{0}` 占位符；缺失键先回退英文再回退键名；`lines(key)` 读取 YAML 列表（如 `help.lines`）。
- `api/`：唯一对外契约（`StarbeamAPI`、`SealQueryResult`、`GroupInfo`、`RegionInfo`、`BlockStateOracle`、`BlockClassification`）；改动尽量只加不改字段语义，必要时 `CHANGELOG` + 版本 minor 升级。

## 3. 常见改动怎么做

### 3.1 改算法（放置/删除/A 群）
1. 在 `EngineBench`（200³ 壳）与 `ShapeBench`（19 形状逐格）跑基线；`ShapeBench` 必须全 `verify=OK`、`fallback=0`。
2. 理解 `SealEngine` 入口：`applyChanges` → `collectCandidates` → 计算 plus/minus → `addA/removeA` → `splitGroup/tryFastReconnect` → 重根/接触闭包/并群 → `onBatchApplied`→缓存失效/重建。
3. 任何 fast path 只在“有把握”时触发；不满足就回退。`runFastReconnect` 的页面/局部块图代码有两阶段：每页局部标号（`compCid`）→ 跨页块图生成树（真实 entry/parent cell）→ 逐块 DFS 定向；改动时保持“visited == gSize”与 `fallbackReason` 诊断。
4. 用 `mvn -o test`（103 tests） + 独立 jvm 的 `EngineBench` + `ShapeBench` 对比；Jupiter 上跑 selftest/auditdeep/sbm-verify。绝不以单次时间下结论（JIT/GC/服务器负载）。

### 3.2 加/改一个配置项
`DomainConfig.load/copyForSingle/describe` → `resources/config.yml` → GUIDE 配置表 → Jupiter 测试配置。若是策略相关，纳入 `policyVersion()`。

### 3.3 加一个事件路径
所有世界改动最终应走 `syncWorldLocations`（批量、读当前世界、与 map 比较、仅提交 diff）；命令/测试直接改世界后用 `applyWorldEdits`；不要在事件回调里直接分析旧/新材料（事件顺序、取消、多格事件很复杂）。接管模式始终经 `desiredBarrierAt()`。

### 3.4 加一个区域/加载策略
绑定创建在 `StarbeamService.addRegionBinding/addIslandBinding`；加载/卸载在 `loadRegionInternal/unloadRegion`；每区域 cfg 用 `copyForRegion`。布局校验在 `validateRegionLayoutOrCrash()`，违反必须 `fatalRegionLayout()`（日志 `Starbeam FATAL...` + `Server.shutdown()` + 抛 `RegionLayoutException`；调用点包括 init、onBentoIslandEvent、createRegion）。加地区来源时同步检查：deleted 岛跳过、保护范围包含、3D 不重叠、归档路径不冲突、preload/preload-owners。

### 3.5 加一个 API
在 `api/` 定义接口/record（不可变），实现放 `StarbeamApiImpl`（路由到 `StarbeamService`），保持 `StarbeamAPI.get()` 通过 ServicesManager；更新 GUIDE API 表与示例。加 oracle 必须走 `BlockStateOracleRegistry`（线程=主线程、priority、异常/空值降级、统计）。

### 3.6 加一个管理员命令
`StarbeamCommand`（SUBS/switch/help）→ 若涉及地图/区域/物理状态，放 `StarbeamService`/`RegionService`，不要直接操作 `BinaryStarMap` 字段（优先 `SealEngine` 公共方法或新加方法并同步/校验）。可视化类命令只在主线程调 Bukkit API。

### 3.7 改 `.sbm`/群存档
`SbmV2Format/SbmHeader/Writer/Reader` 与 `ArchiveMetadata`、`ArchiveSummaryVerifier`；改格式必须 `formatVersion` bump、旧档明确拒绝/迁移、`SbmV2*Test` 全套 + 变量域测试 + Jupiter `sbm-save/sbm-verify/sbm-load`。`BinaryStarMap` 页顺序：`((yPage)*pagesZ + zPage)*pagesX + xPage`（1024³ 下与原 `y<<12|z<<6|x` 等价）。

### 3.8 加/改一条提示文本（i18n）
1. 在 `starbeam-paper/src/main/resources/lang/zh-CN.yml`、`zh-TW.yml`、`en.yml` 同时加同名 key（三份必须 key 对齐；用 `%s` 容易踩转义，统一用 `{0}`、`{1}`）。
2. 代码中 `import static dev.starbeam.paper.Messages.tr;` 后写 `tr("your.key", arg0, arg1)`；列表用 `Messages.get().lines("your.list")`。命令类用 `send(sender, tr(...))`。
3. 已本地化范围：`StarbeamCommand` 全部提示/帮助/用法、`StarbeamService` 的区域生命周期与致命布局返回、`StarbeamPlugin` ready/fatal、`GroupVisualizer` 全部提示。技术报告（`audit`/`auditdeep`/`selftest`/`perf report`/`glass` 审计行/`status` 指标）与底层日志保持英文技术字段，不要求逐字翻译；若要扩到它们，先决定“字段名是否作为 API 稳定”，再按 §3.8 三语同步。
4. 验收：`pyyaml` 校验三份 key 集合一致；Jupiter 上分别用 `STARBEAM_LANG=en` 与默认（zh-CN）启动，`/starbeam help`、`/starbeam oracle status` 文案正确；`plugins/Starbeam/lang/*.yml` 已生成可编辑副本。

## 4. 构建、测试、验收

```powershell
cd <clone-dir>
mvn -o test                      # 103 tests: engine 82 + legacy 21
mvn -o -pl starbeam-paper -am package -DskipTests   # -> dist/Starbeam-1.0.jar
# 引擎基准（独立 JVM）：
java -Xmx2G -cp 'starbeam-engine/target/classes;starbeam-core/target/classes' dev.starbeam.engine.bench.EngineBench 200 3
java -Xmx3G -cp 'starbeam-engine/target/classes;starbeam-core/target/classes' dev.starbeam.engine.bench.ShapeBench benchmarks/shape-bench.csv
```

本地测试服示例：Paper 1.20.1-196 + Java 17；`java -Xms1G -Xmx2G -jar paper-1.20.1-196.jar nogui`（**workdir 必须是服务器目录**）。RCON 工具 `tools/rcon.py` 从 `STARBEAM_RCON_HOST/PORT/PASSWORD` 环境变量读取凭据，仓库不保存密码。

每次发布前的最低验收：
1. `mvn -o test` 全绿；
2. 构建 jar，复制 `starbeam-paper/target/Starbeam-1.0.jar` 到 `<server>/plugins/`（删除旧 `Starbeam-*.jar`，避免双载）；
3. 启动 → 查日志 `Starbeam ready` / `Region ... loaded` / 无 `FATAL`、无 Watchdog（冷启动见 §5）；
4. `/starbeam regions`、`/starbeam at <点>`、`/starbeam selftest`（仅当测试区基线 A=0；当前 Jupiter 的 test center 300,160,800 不在 192 区域，selftest 会提示无区域/不可用；不要把它当故障。可临时加显式 test 区域或直接用 `/starbeam glass`/`at` 验证）、`/starbeam sbm-verify`、`/starbeam archivecheck`、`/starbeam api`；
5. 关服 `stop`，确认服务器 Java 进程退出；备份被改动区域的 `starmap/regions/<id>/domain.sbm` 与 `group-archive/regions/<id>/latest.tsv`。

## 5. 已知设计约束 / 维护陷阱

- **冷启动同步扫描**：`rebuildBaseline` 在主线程顺序加载 chunk + 扫描；192×256×192 冷启动约 8–15 s，800³/320² 会触发 Paper 10s watchdog early-warning（800 有一次被 watchdog 终止）。Jupiter 取 192；大图需要预热/分批异步扫描（尚未实现——要做就做“异步 chunk 预加载 + 分 tick 扫描”，不要简单加大 map）。`preload-owners` 可只载活跃岛，减少启动负担。
- **selftest 假定测试区基线 A=0/groups=0**；在已有空气群区域执行会全 FAIL（是测试假设，不是引擎错误）。Jupiter 当前无显式 test 区域，selftest 不可用；用 `glass`/`at`/`groups` 或临时加 `regions.list` test 区域。
- **`regions.mode: islands` 只管理 `domain.world`**（当前 bskyblock_world）；AcidIsland 等其他世界的岛不建绑定。`deleted=true` 的 BentoBox 记录跳过。
- **接管模式**：oracle 在主线程被调用（含 baseline 全扫），必须快；返回 null/异常降级到下一个 oracle/本地策略；oracle 激活时禁用 `sbm-load/archiveload`（要求 fresh scan），`.sbm` policy 带 `+takeover`；注册/注销会下一 tick 重扫已加载区域。
- **性能追踪本身有开销**：`sync_ms` 包含 tracker 与 `Queued event batch` 日志；要评估生产算法，先 `debug.log-batches: false` 且 `/starbeam perf off` 做 A/B。CSV 是环形缓冲（最近 2048 条）；关服写最终摘要+CSV。旧数据（GLASS_HOUSE_AUDIT）仅逐次放置，新构建逐次 PLACE/BREAK。
- **布局校验**：`validateRegionLayoutOrCrash()` 依据 `protectionRange`（非 `range`）；`size` 要 `>= 2*(protection+margin+1)` 才能覆盖保护范围（origin=center-size/2 偶数尺寸）；`auto-size` 只扩到满足保护范围，不会为了覆盖整个岛 range 而扩。改这些规则要同时改 `addIslandBinding` 和错误提示/文档。
- **Jupiter 当前最终配置**（经手时对照）：`regions.mode: islands`, `size 192/256/192`, `auto-size: true`, `preload: false`, `preload-owners: [<owners>]`, `policy.mode: barrier-list`, `barrier-list: [GLASS]`, `diagnostics.track-player: Tenfrend_b`，无 `regions.list`；玻璃房 A=2243/groups=3（测试数据见 `benchmarks/`）。恢复现场：先备份 `starmap/regions` 与 `group-archive/regions`；实验后放回配置/归档再重启。
- **变量域 `verify()` 是 O(N)**（记忆化路径压缩）；不要改回逐节点回溯（80³ 深树会分钟级）。
- 修改 `BinaryStarMap` 的页/线索引或 `AIndex.pageOf` 时二者必须一致（`pageIndex`/`pageOf` 都按紧凑 `((y>>4)*pagesZ+(z>>4))*pagesX+(x>>4)`）；`ArchiveSummaryVerifier` 已按尺寸动态。
- 历史文档（`docs/00–07`、ADR）保留设计讨论原貌；若与当前实现冲突，以 GUIDE/IMPLEMENTATION/源码为准，并在修改时留一句“superseded by …”。

## 6. 版本与发布流程

- 当前 **1.0**（含 i18n 多语言；按用户决定，多语言仍属 1.0 范畴）；下一个功能版本 **1.1**（随后 1.2、…）。修 bug 可发 1.0.1/1.1.1 若需要；对外版本保持 `major.minor[.patch]`。
- 发版时：更新 `pom.xml` 全部模块（父+5 子）`<version>`、`starbeam-paper/src/main/resources/plugin.yml` `version`、`CHANGELOG.md`、README/GUIDE 的 jar 文件名（`Starbeam-<version>.jar`；paper pom `finalName` 自动生成）、IMPLEMENTATION 顶部版本/日期、本手册的“当前版本”，随后构建、测试、验收、复制到 Jupiter（清旧 jar）。
- 版本变更绝不影响 `.sbm`/群存档格式策略；若必须改格式/策略语义，写清兼容/拒绝路径与恢复步骤。
- 本文档与 `CHANGELOG.md` 是维护入口；新增文件/命令/API/配置项时顺手在此加一行，避免未来自己考古。

## 7. 发布到 GitHub

仓库已初始化为本地 Git 仓库（分支 `main`，tag `v1.0`），可直接推送到 GitHub：

```bash
# 在 GitHub 新建空仓库（不要初始化 README/LICENSE），然后：
git remote add origin https://github.com/<you>/starbeam.git
git push -u origin main --tags
```

- `main` 分支包含源码、文档、`dist/Starbeam-1.0.jar` + `SHA256SUMS.txt`、`benchmarks/` 原始数据、CI workflow；**不包含** `target/`、`libs/`、测试服日志/存档、RCON 密码或本地机器路径（`.gitignore` 已覆盖）。
- `.github/workflows/ci.yml` 在 push/PR 上运行 `mvn -B test` 并上传构建出的插件 artifact；首次构建由 Maven 从公开仓库解析依赖。
- 推荐在 GitHub 新建 Release（tag `v1.0`），附上 `dist/Starbeam-1.0.jar`、`dist/SHA256SUMS.txt`，并把 README 的下载节/徽章中的仓库链接替换为实际地址；GitHub 会自动展示 README 与许可证（GPL-3.0-or-later）。
- 可选：开启 Discussions（玩法/集成展示）、Issues（bug/性能案例）、Security Advisories（见 `SECURITY.md`）；在仓库 About 中填写描述、Topics：`paper`, `minecraft`, `skyblock`, `bentobox`, `airtightness`, `oxygen`, `spatial-index`, `java`。
- 若之后发 1.1：更新版本（§6），把新 jar 改名 `dist/Starbeam-1.1.jar`（或保留历史 dist 并按 Release 管理）、更新 `SHA256SUMS.txt`，提交并打 `v1.1` tag；`CHANGELOG.md` 增加 1.1 条目。
