# Starbeam 实现与性能工程记录（内部/维护者版）· v1.0

> 玩家与插件接入方请看 [GUIDE.md](GUIDE.md)。本文件记录当前实现结构、性能优化依据、实测数据与技术边界。

## 1. 当前交付

| 项 | 位置/数字 |
|---|---|
| 版本 | **1.0**（2026-12-20 定版；下一开发版本 1.1） |
| 引擎（纯 Java 17，无第三方运行时依赖） | [starbeam-engine](starbeam-engine/) |
| Paper 1.20.1 插件（shade engine+core） | [Starbeam-1.0.jar](dist/Starbeam-1.0.jar)（Jupiter 已安装同 hash） |
| 公共 API | `dev.starbeam.paper.api.StarbeamAPI` / `SealQueryResult` / `Verdict` / `GroupInfo` |
| 测试 | `mvn -o test`：**103/103**（engine 82 + 旧 legacy 21） |
| 用户指南 | [GUIDE.md](GUIDE.md) |
| 维护手册 / 变更记录 | [MAINTAINING.md](MAINTAINING.md) / [CHANGELOG.md](CHANGELOG.md) |

## 2. 数据布局（性能核心）

### 2.1 `AIndex`：分层、页局部、缓存友好
旧实现用全局开放寻址 `LongLongMap` 存 A（position→group/dir/index）。对 7.7M A 的 200³ 壳：
- JFR 中 ~70% CPU 在 `LongLongMap.get`（每次邻居检查随机探测 256 MB 表）。
- 现 `AIndex`：
  - 16³ 页内局部 **dense `long[4096]`**（32 KiB/页）：用于 A 密度达到 24 格的页；`1024³` 的 2744 个活跃页约 70 MB，替代 ~256 MB 全局表，邻居检查变为一次数组访问。
  - 低密度页保留原始 `LongLongMap` 稀疏条目（岛/小结构只有几十个 A 时不会为整页分配 32 KiB）。
  - 同一 64-bit `group<<35 | armDir<<32 | memberIndex` 语义不变；`clear/promote/remove/forEach` 与旧 API 对齐。
  - 稀疏表清空时清除 tombstone（避免空表却长探测链）；依据 JFR 的 `AIndex.put` 热点。
- 群成员仍用 `LongList`（O(1) swap-remove + `infoIndex`）。exact 重建的 R0 早停路径 **原地压缩旧成员表**，不再每轮拷贝 62 MB（此前每 break 产生 ~60 MB 垃圾，连续 break 后 GC/吞吐明显恶化）。

### 2.2 页局部 DFS + 并行整树重建
大批量删除（`|D|≥24` 或大群根被删）走 R0：
1. **`r0ConnectivityOnly`**：只测种子是否同属一个连通分量（早停证书）；实测 1–4 ms。
2. **`tryFastReconnect`**（连通时）：
   - 保留旧群 id/成员，只对 D 做 O(1) swap-remove，不再重标 7.7M 个 A；不分配第二份成员表。
   - **根选择 `centroidFaceRoot`**：取包围盒六个面中心中首个 A 且边界可及者（200³ 壳落在 (512,610,511) 这类面中心，而非角/洞边）。根选择对后续单格编辑成本至关重要：DFS 树从面中心出发时一次内部/角落删除只切 1–2 棵小子树；从角/洞边出发会切出 5–6 棵巨子树（实测单格编辑从 ~0.2–0.5 ms 恶化到 1–5 s）。
   - **页图**：只扫每页 6 个边界面的 6×256 格找跨页同群边，建立页级生成树（记录子页 entry cell 与父页边）。这一步是 O(pages×boundary)，而非 O(N×6)。
   - **并行页内 DFS**：每页在独立 16³ dense 局部数组上从 entry 做 DFS（`int[4096]` 栈，ThreadLocal 复用），写回最终 `armDir/index`；跨页边只用于 open 贡献统计。专用 `ForkJoinPool(min(4, cores/2))`（不占服务器 common pool）。页内 DFS 未覆盖全部同群格（异形局部不连通）→ 整域 rebuild 兜底；正常实体/壳体页全连通。
   - 同一遍统计 `c(p)`（open 贡献）并缓存，设置群 SEALED/OPEN 缓存。实测（i5-1340P，16 线程，独立 JVM 2G）：
     - 200³ 面破壳（198 格影子列 A 失封、根被删）：**首轮 ~350 ms，热态 ~160–170 ms**（早期版本 4.4–11.8 s，初版 14–15 s）。
     - R0 连通性 1–4 ms；根选择 10–35 ms（扫 7.7M 成员算 bbox/质心）；其余为页 DFS/内存带宽。
   - 真实分裂（R0 证明多个分量）：保留原 `exactSplitGroup` 全量重建（R0 分量 + 逐分量新群/树，`bfsOrientDense` 复用栈、直接数组访问），并做 c/open 统计。
3. **R0 失败/树不一致**：`applyChanges` 捕获异常 → `rebuildIndexFromMap()` 从精确 StarMap 重建；发布前 auto-audit 再 verify。exact 早停的 `gMembers` 原地复用逻辑见 `r0AfterRemoval(..., reuseMembers=true)`。

### 2.3 baseline 构建优化
`rebuildIndexFromMap()`：候选 X 线枚举 → `buildComponent`：
- 第一遍 DFS 用页内局部邻居 + 直接 `arr` 检测，不再每邻居 offset/hash；同时统计 `c(p)` 与群 OPEN 标志。
- 根选择：一次扫描算质心/bbox 最近格 → 向六个轴走出来（或 `centroidFaceRoot` 面心）→ 自外向内 DFS；避免对每个候选格做 6 邻接边界探测（JFR 热点）。
- 第二遍定向 DFS 同样页内局部数组（LIFO 保持长路径树形）；访问数==组成员数时跳过防御性全表扫描（原 JFR `exactSplitGroup` 行 948 占大量采样）。
- 200³ 壳：**~0.79–0.94 s 独立 JVM**（早期 8–17.8 s）；Jupiter 含服务器负载 ~2.6 s。warm-load 启动跳过此扫描。
- 仍为单线程初始化；并行化候选/建树可进一步降低启动时间（收益一次性）。

### 2.4 查询：`isOpen` 从 O(6|G|) 到 O(1) 缓存
旧 `isOpen(g)` 逐 A 格检查六邻接；7.7M 的 SEALED 群单次查询实测 **240–410 ms**（隐藏的主线程阻塞源）。
- `AIndex.contribDense`：每 dense 页 4 KiB `byte[4096]` 缓存 `c(p)`（0..6 = 外部/非 A PASSABLE 邻居数），baseline/exact/fast 构建时一并填充。
- 群级 `openValid/openFlag`：批处理使相关 c 失效（toggles/plus/minus 及 6 邻域）并清群缓存；
  - baseline/exact/fast 直接给出精确计数/标志 → **<0.01 ms**。
  - 失效后 `isOpen` 扫成员读缓存 c（不再做邻居 hash），SEALED 7.7M 约 **20 ms**，之后命中缓存。
  - **SEALED 保持优化**：纯“加屏障、无新 A”的批次（如内部/角落放置）不可能新开漏气口；若旧群 id 保留且 `size == oldSize - removedInGroup`，沿用 SEALED 缓存 → 查询 0.02 ms。OPEN 群/加 A 的批次仍走缓存扫描或 exact 精确统计。
- `groupsTouching` 仅局部 → 微秒级；`columnMask`/`raySegments`/`nearestBarrier` 为根线 O(1)–O(长度)。

### 2.5 Runtime 与 `.sbm`
- `StarbeamRuntime`（单写者、有界队列、fence/resync、PENDING/Current/Unavailable、awaitCurrent）见 GUIDE/§4；插件事件统一入队，命令同步等待。
- **`.sbm` v2**：28 个 main 文件 + 47 测试；严格头/目录/页帧/CRC32C/SHA-256/策略/feature/非 canonical MIXED 校验，fail-closed；原子 temp+fsync+`.prev`；RAW/DEFLATE + ZSTD/LZ4 SPI（真实 provider 未随附）；稀疏档目录固定点不收敛时退回 1 MiB RAW 目录（200³ 壳稀疏归档 ~2.9 KB；测试区有房间后 ~1.05 MB）。
- 群存档：文本 `#STARBEAM-GROUP-ARCHIVE v1`；header 带 world/origin/revision/**epoch/policy**/island；加载前完整验证并重建树；失败不改索引；加载后 resync 发布新 revision。

## 3. 插件与 API

- `StarbeamService`：baseline 扫描、事件 batch 合并/net overlay、archive/SBM 保存加载（暂停 worker 保证一致）、runtime 接入、warm-load（`sbm-warm-load`；校验 worldKey/origin/generation/policy）。
- `StarbeamListener`：下一 tick 读真实世界 → 差异批次（幂等）；覆盖放置/多格/破坏/实体变化/爆炸/活塞/消退/生成/蔓延/燃烧/落叶。
- `CoreProtectBridge`：异步 pre-log 仅作“位置触发”，调度主线程 sync（不信任可能过期的 target material）；Jupiter CoreProtect CE 25.0 实测水流事件入队。
- `BentoBoxHook`/`BentoBoxEvents`：岛中心→origin；`IslandEvent` CREATED/RESETTED/DELETED/UNREGISTERED/RANGE_CHANGE → 40 tick 后整域 rebuild。
- 公共 API `StarbeamAPI`（Bukkit ServicesManager）：`query/verdict/isSealed/groupAt/groups/revision/epoch/status/notifyBlockChanged(s)/requestResync/awaitCurrent`；`/starbeam api [x y z]` 自检。
- 命令见 GUIDE §3；`/starbeam runtime pause|resume` 用于实测 PENDING。

## 4. 验证

- `mvn -o test`：**103/103**：
  - engine 82：archive 49（roundtrip/layout/header-policy-corruption/frame-corruption/atomic-write/codec/optional-codec）；runtime 3；R0 6；边界 5、VariableDomain 3；random 2（25×80+15×60 随机翻转，每步 verify + BFS 分区 oracle）；basic 12；群存档 2。
  - legacy core 9 + reference 12。
- Jupiter 实机（最终构建）：`selftest` 8/8 PASS；`auditdeep` verify OK + oracle MATCH；`sbm-save/verify/load`、`save/archivecheck/archiveload`、warm-load 通过；`/starbeam api` 服务注册并返回正确 query；`runtime pause` + 水流/CoreProtect → `Pending(STALE_REVISION)` → resume → `Current(OPEN, TARGET_NOT_PASSABLE)`；`/starbeam api 300 160 800` 在 clean 区返回 `OPEN NOT_STAR_CLOSED`。
- 测试区清理、forceload 移除、baseline A=2666/groups=12；`.sbm` 2,861 B（rev0 gen6 warm-load 链）与群存档 12 群保存校验；服务器已优雅停止。

## 5. 性能（最新实测；单次样本，i5-1340P，16 逻辑线程）

| 场景 | 独立 JVM（`-Xmx2G`/`3G`） | Jupiter（2G heap，含服务器/插件负载） |
|---|---|---|
| 200³ 壳 baseline（A=7,762,392） | **0.79–0.94 s**（原 8–17.8 s） | **2.58 s**（原 8.3 s） |
| 200³ 面破壳（198 A 失封、根被删） | **首轮 0.35 s；热态 0.16–0.17 s**（原 4.4–11.8 s，初版 14–15 s） | bench p95 **1.60 s**（原 2.83 s；受服务器 GC/负载影响；独立 JVM 为首选） |
| 200³ 内部中心放置（单格） | 首轮热 JIT 5.8 ms；热态 **0.43–0.55 ms** | p50 **0.18 ms** |
| 200³ 角落放置/移除 | **0.23–0.36 ms** | 同上 |
| 200³ 面修复（+198 A） | **0.78–1.0 ms**（原 2–6 ms） | — |
| 100³ 壳 baseline / 面破壳 | baseline ~0.23 s；面破壳 ~0.11 s | baseline 1.13 s；bench p95 1.33 s（含冷启动） |
| SEALED 群查询（缓存命中） | **~0.0003–0.01 ms**（原 240–410 ms） | — |
| 查询缓存失效后首次（7.7M 群） | **~20–22 ms**（之后命中缓存） | — |
| 200³ 壳 JVM used heap（操作后） | **~233–241 MB**（原 ~349–361 MB） | bench heap ~753–923 MB（服务器整体） |

说明：Jupiter 的 benchmark 运行在服务器 Java 进程内，受 2G heap、其他插件线程与 GC 影响，绝对值高于独立 JVM；p50 反映热态典型编辑，p95 由大破壳主导。基准代码：`dev.starbeam.engine.bench.EngineBench main <side> <cycles>` 或 `/starbeam bench`。

## 6. 技术边界与后续可挖方向（内部记录）

- **查询模型**：单写者 + 发布引用/锁内一致视图 + freshness gate；没有为每 revision 深拷 map/A/群的 COW 快照，`snapshotOnly`/历史查询未实现。当前 API 的 `Current` 只在 accepted==applied==published.revision 时给出。
- **性能剩余天花板**：200³ 面破壳 ~160 ms 热态中约 140 ms 为 7.7M 格页内 DFS 的访存/邻居扫描（~18 ns/格）。若要再降一个数量级需要避免全量遍历：如旧树片段 + 局部重连（需高效的子树/欧拉区间标签）、ETT/link-cut tree 维护动态连通性、或仅对大群维护页级压缩邻接/边界图。当前页局部 dense + 并行页 DFS 是已实测稳定路径，未继续赌更复杂动态树。
- A_set 用页局部 dense/稀疏混合而非按位分页位图；B 由 A 成员 6 邻接扫描，无 B 缓存；无 ETT/implicit treap、无显式 parent/children 数组；多 domain 并行未实现（单插件实例单 domain）。
- `.sbm` 真实 ZSTD/LZ4 provider 未随附（SPI/feature bit/测试注入已覆盖）；单 `.prev`/无 manifest；目录压缩固定点可能退回 1 MiB RAW。
- 真实玩家客户端交互未做自动化验证（Bukkit/CP/API 链路、引擎 batch、selftest 已测）；BentoBox 岛屿事件逻辑已注册，未实际触发岛创建/删除/重置。
- 05 的 W/C/E2E 完整编号矩阵未全部自动化；已覆盖核心语义、树/R0/随机差分、archive 47、runtime、baseline/破壳/修复基准和 Jupiter 实机。
- 旧 `starbeam-core`/`starbeam-seal`/`starbeam-reference` 三值 API 与 21 测试保留未迁移。

## 7. 多形状 / 逐格建造探测（2026-12-19 深夜追加）

工具：`dev.starbeam.engine.bench.ShapeBench`；完整报告 [SHAPE_BENCH.md](SHAPE_BENCH.md)，原始数据 [benchmarks/shape-bench.txt](benchmarks/shape-bench.txt) / [benchmarks/shape-bench.csv](benchmarks/shape-bench.csv)。

**覆盖**：长方体、立方体、球、椭球、卵形、岛形、蛇形、树形、哑铃、花型、放射型、管道网格、蛇形管道、球+长方体+管道组合、正四面体、正八面体、正十二面体、正二十面体、正十二/二十面体+管道组合（19 形状）+ 两房间门洞并群场景；空气量 240–49,092 格、屏障 590–7,494 格；约 9.8 万次逐格编辑。

**方法**：air set + 6-邻居屏障边界；从空地图开始自下而上**逐格放置**屏障（真实砌墙/封顶）；顶部 25% 屏障反向逐格拆（truncate/开顶）；逐格放回（repair）；全部屏障反向逐格拆（delete）；另建两房间+连廊+3×3 塞子，逐格拆塞子并群。每个阶段 `verify()`，build/truncate/repair 与独立 BFS oracle 对比，delete 检查 `A=0/groups=0`。

**本轮由探测驱动的三次修复**：
1. **开放射线候选剪枝**：放置屏障（旧/新目标 BARRIER）时先确认该方向在到域边界前存在屏障，才收集候选；拆屏障保留全射线。build p50 **0.25–0.36 ms → 0.010–0.051 ms/块**；build 总耗时降 4–15 倍；整轮 152 s → 41.5 s。
2. **曲面/异形 fast path**：`AIndex.forceDense(page)` 按需提升低密度页；新增局部连通分量级并行定向（页内局部块标号 → 页边界跨页边建块图生成树 → 并行块内 DFS/定向/open 统计）；先尝试页级单趟快速算法，仅当页内局部不连通时升级到分量级（不再整域 rebuild）。曲面形状 truncate/delete `fallback=0`；island truncate 15.9 s → 0.47 s，egg 9.2 s → 0.31 s，sphere 7.7 s → 0.43 s。
3. **fast path 触发阈值 2,048 → 100,000**：中等规模形状逐格削顶/拆墙走树切/接触闭包/锚修复（本地候选），避免每次 break 做 O(|G|) 重建；cuboid truncate 1.23 s → 0.21 s、delete 3.67 s → 0.67 s；200³（7.7M）仍走 R0+页并行；再加“页级单趟优先”混合策略，200³ 面破壳恢复 **377 ms 首轮 / 158 ms 热态**，baseline 821 ms，典型单格 0.25–0.49 ms，堆 232 MB。

**最终形状探测结果**（`-Xmx3G`、i5-1340P、单次；完整表见 SHAPE_BENCH.md）：
- 全部 19 形状 + merge：`verify=OK`、`fallback=0`、oracle 一致；整轮 **41.5 s**。
- build p50 0.010–0.051 ms/块、p95 0.024–0.179 ms；单形状 build 总耗时 22–385 ms（590–7,494 块）。
- truncate p50 0.081–0.322 ms/块、p95 0.099–0.509 ms；repair 总耗时 5.5–158 ms；delete p50 0.223–0.322 ms/块（小树 0.089）。
- 峰值活跃群：flower 110、dumbbell/pipe_mesh 64–66、radial 59、island 50、egg/sphere 49 —— 逐格封顶的高频建群/并群/接触闭包仍保持 sub-ms p50。
- 并群：两房间 build 为 2 群 A=13172；3×3 塞子逐格拆 9 格耗时 0.61 ms，群 2→1、A=13181。
- 单次最慢约 10.3 ms（cuboid build 冷态）；热态 p95 ≤0.55 ms（拆除类）/≤0.18 ms（放置类）。`pipe_mesh`/`pipe_serpentine` 最终群 21/5 为屏障边界自然围出的管间气穴，oracle 与 verify 一致。

## 8. 多星图 / 按岛区域与加载卸载（2026-12-20）

### 8.1 可变尺寸星图（引擎）
- `BinaryStarMap(sizeX, sizeY, sizeZ)`：每轴 16–1024、按 16 格页向上取整（X/Y/Z 独立）；旧 `new BinaryStarMap()` 仍为 1024³。页使用紧凑页号 `((yPage)*pagesZ + zPage)*pagesX + xPage`；页数组、混合位图、根线 min/max 数组（`sizeY*sizeZ` / `sizeX*sizeZ` / `sizeX*sizeY`）、计数均按实际尺寸分配；小图不再付 12 MB 根线 + 2 MB 页引用。
- `AIndex(map)` 按实际 `pagesTotal` 分配；`SealEngine` 全部边界/扫描/页基址改为每图 `contains`/`pagesX/Y/Z`；`verify()` 的“到根可达”检查改为 **O(N) 记忆化 + 路径压缩**（80³ 实心群的 DFS 路径深度约 47 万，旧逐节点回溯为 O(N*depth)，单次 verify 可拖到分钟级；现 80³ 全部 3 个变量域测试含 oracle 共 0.74 s）。
- `.sbm` v2 动态尺寸：header 的 `sizeX/Y/Z` 来自 map，`pageCount = (sx/16)*(sy/16)*(sz/16)`，`pageDirectoryRawBytes = pageCount*4`；writer/reader 的目录帧、页帧引用、摘要核验、元数据全部动态化；旧 1024³ 档字节布局不变（页号顺序在 64³ 时与原 `y<<12|z<<6|x` 等价）。新增 `SbmV2VariableDomainTest`：32×48×64（24 页，96 B 目录）与 16³（1 页，4 B 目录）roundtrip + FULL 摘要校验。
- 新测试：`VariableDomainTest`（64×48×32 房间/边界射线；48×32×64 sealed room；80³/47.4 万 A 实心壳走 exact fast path + oracle）、`SbmV2VariableDomainTest` 2 个；engine 测试 77→82，总 98→103。

### 8.2 插件：区域绑定、路由与生命周期
- `StarbeamService` 重构为**多区域门面**；原单域逻辑保留为 `RegionService`（独立 map/engine/runtime/archives/warm-load），每个 `Region` 拥有边界 `[origin, origin+size)`、尺寸、`owner`、`islandId`、`loaded` 状态。
- `regions.mode: single|islands|multi`：`single` 兼容旧行为（auto-origin、1024³/可配 `domain.size-*`）；`islands` 自动对 `BentoBoxHook.islands(world)` 建绑定；`multi` 加显式 `regions.list`。显式区域优先，BentoBox 绑定随后；区域可重叠配置时按列表顺序路由。`regions.auto-size` 按 `2*(range+margin)` 扩 X/Z；Y 为 `size-y`；岛区域 Y 下界 `centerY - sizeY/2`；显式区域直接 origin/size。
- **路由只看世界坐标**：`regionAt(world,x,y,z)`；Bukkit/CoreProtect 事件经 `syncWorldLocations` 按区域分组后分别调用对应 `RegionService.syncWorldLocations`；卸载区域直接跳过（加载时扫真实世界/`.sbm` 校验，状态自然补齐）。BentoBox owner/island UUID 仅作绑定/查询/策略元数据。
- **懒加载/卸载**：`regions.preload` 控制启动是否全载；默认 false，命令/API 触碰时 `ensureLoaded`。`loadRegion(id)` 扫描世界或校验 `.sbm` warm-load；`unloadRegion(id)` 先保存 `.sbm`+群存档，再 `runtime.close()` 并置空 service（释放 map/AIndex/群/worker）；`loadall/unloadall` 批量。实测 Jupiter：256³ 岛图打包含 A=2666/groups=12，归档 1,857 B；unload 后 `regions` 显示 UNLOADED，`query` 返回 `PENDING(REGION_NOT_LOADED)`；reload 27 ms 恢复 A=2666/groups=12。128³ 测试区 unload/reload 30 ms，热归档 378 B；selftest 8/8 在测试区独立运行，期间岛区数据不变（独立群）。
- **每区域独立归档**：`starmap/regions/<id>/domain.sbm`、`group-archive/regions/<id>/latest.tsv`；`save/archivecheck/sbm-*` 支持可选 `[id]`，无 id 时保存/校验全部已加载区域。
- **命令**：`/starbeam regions`、`region load|unload|reload|info|loadall|unloadall|create|remove`。**API**：`StarbeamAPI.regions/regionAt/regionsOwnedBy/loadRegion/unloadRegion/awaitCurrent`，`GroupInfo.regionId`，`RegionInfo`；`query` 按坐标路由，未加载返回 `PENDING(REGION_NOT_LOADED)`、区域外 `OUT_OF_DOMAIN`；`notifyBlockChanged(s)` 路由已加载区域，`requestResync` 重载所有已加载区域。
- BentoBox 事件：`BentoBoxEvents` → `onBentoIslandEvent(reason, world, islandUniqueId)`：CREATED 建绑定/preload 加载；RESETTED/RANGE_CHANGE 重建；DELETED/UNREGISTERED 保存卸载并移除；id 统一 `sanitizeId("island-"+uniqueId)` 小写化（避免原 UUID 大小写不一致）。

### 8.3 验证与边界
- 引擎测试：`mvn -o test` 103/103；Jupiter 多区域实机：3 个绑定（显式 `test` 128³；两个 BentoBox 岛区域 256³，其中真实岛 A=2666/groups=12，另一个空岛 A=0），`selftest` 8/8、`region unload/load`、`regions`、`at`、`api` 路由、warm-load、每区域 sbm/群存档均通过。
- 架构边界：区域是轴对齐世界坐标盒；跨区域连通（同一气密空间横跨两个星图）不合并，需把该建筑放进同一区域或扩大/合并区域。管理器为单 JVM 进程内多星图（每区域独立 worker 线程，天然多核并行）；区域大范围扫描仍在加载线程执行。`regions.create` 是内存绑定，重启后仍需写入 `regions.list` 或由 BentoBox/外部插件重建。

## 9. Barrier 白名单、同类替换零更新与接管模式（2026-12-20 上午）

### 9.1 `policy.mode: barrier-list`
- `DomainConfig` 新增 `policyMode`（`passable-list` 默认 / `barrier-list`）与 `barrierList`（材质集合）。`barrier-list` 下 `isPassable(m) = !barrierList.contains(m)`：空气不自动为 barrier、未列出的固体/装饰全为 passable、空列表=全 passable；`extra-passable` 仅旧模式生效。
- `policyVersion()`：旧模式保持 `air-only-v1[+extras]`（旧 `.sbm`/群存档继续兼容）；新模式 `barrier-list-v1[SORTED_NAMES...]`，策略变更导致 policyHash/群存档 policy 不匹配，warm-load 自动拒绝并回退世界扫描（Jupiter 实测日志可见 `PolicyMismatchException` → 重建）。
- 实机：`barrier-list: [STONE, COBBLESTONE, GLASS, IRON_BLOCK, OBSIDIAN]`：`selftest` 8/8；STONE 房 A=27/SEALED；室内放 DIRT（列表外）→ toggles=0、A=27/SEALED；放 GLASS（列表内）→ toggles=1、A=26/OPEN。

### 9.2 同类替换零引擎/群开销
- 路径统一为“读世界当前材质 → 分类 → 与 `map.isBarrier(local)` 比较”；相同则只计入 `syncSameClassIgnored`，不构造 `EngineChange`、不调用 `runtime.submitChanges`、不产生 worker batch，revision/群/树/根锚完全不变。
- `syncWorldLocations`（事件 + `notifyBlockChanged` + `notify` 诊断）：新增 `syncEvents/syncLocations/syncSameClassIgnored/syncToggles/syncBatches`，写入 `statusLine()` 的 `sync:` 段。
- `applyWorldEdits`（命令/测试搭建）：本地模式按旧/新材料 `isPassable` 比较；接管模式按 map 旧状态 vs oracle 最终世界状态比较；相同即 `changes.isEmpty()` 返回 `actualToggles=0`，不提交 worker。
- `notifyWorldChange`：接管模式下直接用 map 状态 vs 当前世界坐标 oracle 结果；相同返回 null。
- 实机（demo oracle，房间内 AIR→WHITE_WOOL→BROWN_WOOL）：两次 `sameClassIgnored`、`toggles=0`、`batches=0`，`accepted` 保持 26、A=27/SEALED；再放 STONE：`toggles=1, batches=1`，`accepted=27`、A=26/OPEN。oracle 调用次数每次事件 +1（接管模式必须询问分类）。

### 9.3 接管模式 `BlockStateOracle`
- 新公共 API：`BlockStateOracle.classify(World, int x, int y, int z, Material)` + `priority()`（默认 0）；`BlockClassification { PASSABLE, BARRIER }`；`StarbeamAPI.registerBlockStateOracle(oracle[, priority])`、`unregisterBlockStateOracle`、`blockStateOracles()`、`isTakeoverMode()`。
- `BlockStateOracleRegistry`：`CopyOnWriteArrayList` + volatile 快照，按 priority 降序/注册顺序调用；`calls/deferred/errors/oracleMs` 统计；异常限流告警并降级；null 继续下一个 oracle / 本地策略。所有调用在主线程（事件 flush、baseline/resync、API 编辑）。
- `RegionService.desiredBarrierAt(wx,wy,wz,material)`：oracle active 时询问并直接采用结果；否则 `!cfg.isPassable(material)`。接入点：`rebuildBaseline`（全扫描每格）、`syncWorldLocations`（事件坐标）、`applyWorldEdits`（编辑后最终材质）、`notifyWorldChange`。
- 生效 oracle 集合变化 → `StarbeamService.scheduleOracleRescan()` 下一 tick 对所有 LOADED 区域 `rebuildBaseline`；UNLOADED 区域在后续 load 时经 oracle 扫描。有效 policy = `cfg.policyVersion() + "+takeover"`（写入 runtime、fingerprint、`.sbm` policyHash、群存档、`awaitCurrent`），因此接管态归档与本地态隔离；接管期间 `trySbmWarmLoad`/`loadSbm`/`loadArchive` 禁用（要求 fresh scan），`save`/`sbm-verify`/`archivecheck` 正常；注销后重扫回本地策略。
- 内置验收 oracle：`DemoBarrierOracle`（仅 STONE=BARRIER，其余 PASSABLE），命令 `/starbeam oracle [status|stats|demo on|demo off|clear]`；`/starbeam notify <x y z>` 将已改世界坐标走事件同步路径（用于验证事件/同类替换计数）。
- 实机：demo oracle on → 3 区域重扫共 **35,651,584 次 classify**、oracleMs **935.8**、deferred=0/errors=0；island A=47/groups=9（仅 STONE 为 barrier）；off → 重扫回本地 A=2666/groups=12；两种状态下 `selftest` 均 8/8。完整 API/配置/验收见 GUIDE §3.2/§3.3/§4.5。
- 测试：引擎测试仍 103/103（新增行为为插件层 + Jupiter 实机验证；`mvn -o test` 通过）；文档相对链接 470+ 全部有效。

## 10. 按岛星图布局校验、预加载指定岛主与逐格放置性能追踪（2026-12-20 下午）

### 10.1 布局语义与启动/运行时校验
- `BentoBoxHook.IslandInfo` 增加 `deleted`（反射 `Island.isDeleted()`）；`deleted=true` 的历史岛记录不建绑定（Jupiter 的 `BSkyBlock3a45...` 即被跳过）。
- 岛图尺寸规则修正：`auto-size` 以 **protectionRange** 为基准，`minSx/minSz = pageRound(2*(protectionRange + margin + 1))`，`sx = max(regions.size-x, minSx)`；Y 仍为 `regions.size-y`，区域中心 = 岛中心，`origin = center - size/2`。`regions.size-x/z` 可大于保护范围需求（如 Jupiter 设 320 以覆盖岛中心 ±160 的测试区域）。
- 新增 `StarbeamService.validateRegionLayoutOrCrash()`：
  1. 每个岛区域必须完整包含 `center±protectionRange`（X/Z 四角与中心、Y 中心）；
  2. 所有 Region（岛 + 显式）3D 盒两两不重叠（interval overlap on X/Y/Z）。
  违反时打印多行 `Starbeam FATAL: INVALID ISLAND / STAR-MAP REGION CONFIGURATION -- SERVER WILL SHUT DOWN. <具体区域/所需尺寸/修复建议>` 并 `Server.shutdown()`，随后抛 `RegionLayoutException`；`StarbeamPlugin.delayedInit` 与 `BentoBoxEvents` 均捕获并确保 shutdown。`onBentoIslandEvent` 在 CREATED/RESETTED/RANGE_CHANGE 时按最新 IslandInfo 重新计算/重建绑定并再次校验；`createRegion` 也校验并在失败时回滚（避免管理员命令留下坏区域）。
  实机：`auto-size:false, size-x/z:64` → `island region ... 64x256x64 does NOT fully contain its protection range center=(0,80,800) +/- 50` → `Stopping server`；添加重叠显式区域 `overlap-test` → `star-map regions OVERLAP: 'overlap-test' ... and 'island-bskyblock80...'` → `Stopping server`。日志均先出现 `Starbeam FATAL` 完整原因。
- `regions.preload-owners`（UUID 列表）：`preload=false` 时仍加载指定 owner 的岛图；Jupiter 配置 `[4768a2f3-9a9f-35e5-bff7-ba911d88f931]`（Tenfrend_b），启动时仅加载该岛图，其他岛若存在则保留 UNLOADED 绑定。
- Jupiter 最终配置：`regions.mode: islands`、`size 192/256/192`、`auto-size: true`、`preload: false`、`preload-owners: [Tenfrend_b owner]`、无显式测试区域；唯一 live 岛 `island-bskyblock80c...` 区域 `[-96..95, -48..207, 704..895]`（192×256×192），`policy.mode: barrier-list`、`barrier-list: [GLASS]`（只整块无色 `GLASS`，不含玻璃板/染色玻璃）；启动扫描 9,437,184 块，冷 chunk 启动 **8.55 s**（无 watchdog 告警），A=0/groups=0；`Starbeam ready: regions=1 loaded=1 policy=barrier-list-v1[GLASS,]`。尺寸取舍实机记录：800×256×800（164M 块）冷 chunk 等待触发 Paper 10s watchdog（一次 8.8s 成功、一次被 watchdog 终止）；320×256×320 冷扫描 14.6s 触发 watchdog early-warning（会话存活但日志出现 ERROR）；192×256×192 冷扫描 8.55s 无告警。大图 baseline 同步扫描仍会阻塞主线程，属于当前运行时特性，已在文档提示大图成本。

### 10.2 PlacementPerfTracker（逐格放置性能追踪）
- 新类 `PlacementPerfTracker`：配置 `diagnostics.track-player`（Jupiter=`Tenfrend_b`）、`track-log-every`（25）、`track-slow-sync-ms`（5）、`track-slow-engine-ms`（25）；`/starbeam perf report|csv|reset|on|off|track <player>`。
- Listener `onPlace`（仅目标玩家的 BlockPlaceEvent）记录 world/x/y/z/placed/replaced/time；flush 时 `beginSync(locs)` → `syncWorldLocations` → `endSync(dt)`：主线程 sync 耗时均摊到本次 flush 的 tracked placements。
- `RegionService.syncWorldLocations` 在 tracking 开启时用新 `StarbeamRuntime.submitChangesWithFuture(cs)` 获取 `CompletableFuture<BatchResult>`（未追踪路径仍用 `submitChanges`，无额外分配）；将 `cs` 转为世界坐标集合，`tracker.onRegionSync(locations, toggledKeys, sr)`：未产生迁移的坐标 → `batch=same-class, engine_ms=0`；有迁移 → `whenComplete` 取 `BatchResult.nanos/actualToggles/aAfter/groupsAfter/fallbackReason`，按本批 tracked toggles 均摊 engine_ms。`await` 不阻塞主线程。
- 样本环形缓冲 2048；输出滚动 p50/p95/p99/max（sync/engine）、avg、sameClass 数、slow 计数；慢点/fallback 即时 `PlacementPerf SLOW/OUTLIER` 告警；每 25 条输出 `PlacementPerf ...` 摘要；关服输出最终摘要并写 `plugins/Starbeam/perf/placements-<player>.csv`（含坐标、材质、sync_ms、engine_ms、batchToggles、A、groups、fallback、batch）。
- 实机（Jupiter，`/starbeam notify` 走同一 sync/tracker 路径模拟目标玩家放置，坐标 (0,180,800)）：`AIR→GLASS` sync 2.826ms/engine 1.452ms/toggles=1；`GLASS→STONE` sync 0.273ms/engine 0.998ms/toggles=1；`STONE→DIRT` sync 0.034ms/engine 0/same-class；`DIRT→AIR` sync 0.032ms/engine 0/same-class；`perf report` 显示 8 样本、sameClass 6、openPending 0，慢点按总耗时排序正确。测试后 `perf reset` 清空，最终配置重启后 tracker 计数从 0 开始。

## 11. 玻璃房内部审计、粒子可视化与实测性能分析（2026-12-20 中午）

完整报告与数据见 [GLASS_HOUSE_AUDIT.md](GLASS_HOUSE_AUDIT.md)，原始数据 [benchmarks/glass-house-placements.csv](benchmarks/glass-house-placements.csv)、[benchmarks/glass-house-batches.csv](benchmarks/glass-house-batches.csv)。

### 11.1 独立 flood fill 审计（`/starbeam glass [radius]`）
- `RegionService.auditGlassEnclosure(cx,cy,cz,radius)`：ChunkSnapshot 取半径盒（默认 48）；玻璃包围盒外扩 pad=3；从盒边界对 PASSABLE 格（`!cfg.isPassable`）做 6 邻域 BFS；到不了的 PASSABLE 格 = 物理封闭内部。逐格与 `engine.isA(local)` 比较；收集 enclosedGhostAir/Other、A-not-flood-enclosed、bbox 统计与分群计数。
- Jupiter 实测（Tenfrend_b 岛，`barrier-list [GLASS]`）：玻璃 1,693 块，bbox `[-37..4, 78..91, 773..793]`；**物理封闭内部 2,227 格（AIR 2,204 + 其他可通行内饰 23），enclosedA=2,227，幽灵空气 0**；群 g0 SEALED 2179 + g1 SEALED 48 = 2,227；另有 **A 但非 flood-enclosed 16 格 = g2 OPEN**（x=-18,y=87..90,z=780..786；星封线视线闭合但通外部，引擎未误标 SEALED）。bbox 内非 A 空气 8,412 为房子形状之外的普通空气（矩形 bbox 含外部），不构成幽灵空气；命令输出已明确标注 “only flood-enclosed is physical interior”。
- 结论：玻璃房内部 **所有实际空气（2,204 格）与 23 格可通行内饰全部在 A 群内，无漏判、无幽灵空气**；唯一“不一致”是 16 格 OPEN 群的开放 A（反向差异），已单列。

### 11.2 粒子可视化（`/starbeam viz`）
- `GroupVisualizer`：遍历所有已加载区域、所有群 `forEachMember`，按在线管理员位置过滤 radius；每 60 tick（3 秒）用 `Player.spawnParticle(Particle.END_ROD, x+0.5,y+0.5,z+0.5,1,0,0,0,0)` 仅向该管理员发包（白点= A 格中心；与 AirRide `SlopeService` 玻璃回弹标记完全相同的 END_ROD 单点粒子，count=1/offset=0/speed=0）；`ghost` 模式额外对 `audit.ghostAir` 用红色 `REDSTONE`；`/starbeam viz stop` 取消；默认 24 格/20 秒，最大 32/120 秒，单管理员上限 20,000 格；控制台无在线管理员时提示需以管理员玩家执行。命令已注册并通过控制台路径验证；粒子为客户端显示，需管理员玩家执行。

### 11.3 实测性能结论（详见报告 §2）
- 逐次放置：2,116 次（最后 2,048 条 CSV）——sync p50 0.333 / p95 0.606 / p99 0.767 / max 1.424 ms（另冷启动 #7 10.063 ms）；engine p50 0.067 / p95 0.306 / p99 0.607 / max 1.920 ms（另冷启动 5.651 ms）；avg 0.357 / 0.107 ms；`sameClass=26`（BIRCH_STAIRS×19、END_ROD×7，engine=0、不提交批次）；`fallback=0`、`slowEngine=0`、`slowSync=1`（仅 #7）。
- 所有产生迁移的 2,474 个事件批次（含约 384 个拆除/其他批次；最终玻璃 1,693 块 vs 放置约 2,090 块）：engine p50 0.085 / p95 0.372 / p99 0.766 / max 5.682 ms（仅首个冷批次）；>1ms 16 批、>2ms 4 批、>5ms 1 批、>10ms 0 批。
- 规模趋势：sync 随 A 基本持平（p95 0.54–0.74 ms）；engine 在 A 501–2000 p95 0.20–0.24 ms，**A>2000 时 p95 0.767 ms / max 1.920 ms**（#2019 等大群增长点），是最值得继续做细粒度计时的区域；小群数 4–17 阶段 p50 0.13–0.24 ms（主大群阶段 0.059 ms），提示建群/并群固定成本，但绝对量小。
- 主线程 sync 平均高于 engine（0.357 vs 0.107 ms）：当前 sync 包含诊断追踪（HashMap/CompletableFuture/样本记录）与 `Queued event batch ... statsLine()` 日志；生产可关 `debug.log-batches`/tracking 做 A/B，并减少单格批次的集合分配；冷启动可加 warmup。当前数据中无显著性能退化，唯一大值来自冷启动和大 A 群孤立点（均为 1–2 ms 热态）。
- 追踪扩展：`PlacementPerfTracker` 现同时记录 `BlockPlaceEvent` 与 `BlockBreakEvent`（`op=PLACE/BREAK`，CSV `op` 列，report `place/break` 计数）；旧运行（本报告数据）逐次仅覆盖放置，拆除性能来自 2,474 批次统计；新构建（hash `091B2AB4…D37453`）在 Jupiter 运行并已清零 tracker，供后续放置/拆除逐次对照。

## 12. 多语言（i18n）与 1.0 定版（2026-12-20）

- 版本定为 **1.0**（`pom.xml` 父+5 子模块、`plugin.yml`、jar `Starbeam-1.0.jar`）；i18n 按用户决定计入 1.0，下一开发线从 **1.1** 开始。发布说明见 [CHANGELOG.md](CHANGELOG.md)，维护策略见 [MAINTAINING.md](MAINTAINING.md)。
- `Messages` + `resources/lang/{zh-CN,zh-TW,en}.yml`（三份各 87 条 key、逐 key 对齐；Bukkit 标量键加载计数 85，含 `help.lines` 等列表）：`STARBEAM_LANG` 环境变量 > `-Dstarbeam.lang` > `config.yml` `language`（默认 `zh-CN`）；代码 `tr(key, {0}…)` + `lines(key)`；缺失回退英文再回退 key；启动时把三份预设复制到 `plugins/Starbeam/lang/` 可编辑（jar 资源为底，data 目录覆盖）。`Messages.init` 紧随 `DomainConfig.load`，语言归一化 `zh/zh_CN/zh-Hans→zh-CN`、`zh_TW/zh_Hant/tw/hk→zh-TW`、`en*→en`。
- 本地化范围：`StarbeamCommand` 全部帮助/用法/返回/错误提示；`StarbeamService` 区域生命周期、`fatal.layout/coverage/too_large/overlap`（含中文致命布局提示）；`StarbeamPlugin` ready/fatal；`GroupVisualizer` 全部提示。技术报告行（status/audit/selftest/perf/glass 审计行）与底层调试/基准日志保留英文，文档已说明边界。
- 验收：`pyyaml` 校验三语 key 集合一致；Jupiter 用 `STARBEAM_LANG=en` 启动日志 `Language=en (keys=85 …)`，`/starbeam help`/`/starbeam oracle status` 返回英文；随后默认 `zh-CN` 启动，中文提示/帮助生效；三份 `plugins/Starbeam/lang/*.yml` 已生成；`Starbeam-1.0.jar` 单 jar 安装（旧 `Starbeam-0.1.0-SNAPSHOT.jar` 已移除）；测试 103/103 通过。GUIDE.md 按“玩家 → 管理员 → 开发者”的阅读顺序重写，详见 GUIDE 自身；CHANGELOG/MAINTAINING 作为维护入口。
