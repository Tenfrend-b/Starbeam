**简体中文** | [English](README.md)

# Starbeam 1.1 Standalone（无头宿主）

**无需 Minecraft/Paper 服务器**即可运行 Starbeam 的关键插件逻辑：纯 Java 虚拟体素世界 + 多区域运行时 + 与 Paper 监听器所用的*同一套*合并编辑桥状态机 + 归档保存/加载 + 可脚本化的 CLI 与基准测试。版本仍为 **1.1**；classpath 与 shaded jar 中均不含任何 Minecraft 类型。

> **✅ 状态 —— 最终版、已修复 A+ 的冻结引擎。** 本 README 与 `results/` 中的所有产物和数字均来自 **SealEngine.java 19:21:11, 181,346 B，SHA-256 `31E585687CEB82BD69CDE2E840C839E3CF665F5AB06F458DFB472CE5CC91D206`**（路径 B + 快否定 + 两级 A+ 增量块修复），由 lead 于 19:31:24 打包为所测的 standalone jar **`C85D464C5EEBAF8449BE631A9711D4A0642B6304D445EDB744264A9C5E909747`**（381,733 B，19:31:21；副本保留在 `target/Starbeam-1.1-standalone.C85D464C.jar`）。A+ 回归已修复（engine-opt 探针：shadow_repair 0.59–0.89 ms，修复前为 1.1–2.7 ms；interior A+1 恢复 0.024–0.113 ms，修复前为 0.08–0.27 ms）。`results/` 中所有 smoke/bench/geometries/R512 结果均已于 19:32–19:37 在该 jar 上重跑。**已被取代的 A+ 修复前快照：** jar `BFC37F78…`（19:17:40）、geometries CSV 19:19:45、bench 19:17:53、R512 19:20–19:22（引擎 `6B9F58F5…`）—— 请勿将它们作为最终结果引用。

```
starbeam-core (pure)  <-  starbeam-engine (pure)  <-  starbeam-standalone (pure)
                                   ^
starbeam-bridge (pure: SyncCoalescer / FlushPolicy / WorldKey)  <-  starbeam-paper
                                   ^
                         starbeam-standalone
```

## 模块与改动内容

| 模块 | 作用 |
|---|---|
| `starbeam-bridge` **（新增，纯 Java）** | 从 Paper 插件中抽取的宿主无关桥接原语：`SyncCoalescer`（待处理位置账本、重试/合并统计）、`FlushPolicy`（立即刷新与延迟重试、1→2→5→10 tick 退避）、`WorldKey`（原先为 `StarbeamListener` 私有的 26/26/12 位世界坐标键打包）。行为不变；可见性放宽为 `public`。测试随类迁移，现以 `dev.starbeam.bridge.*` 运行（20 项测试）。 |
| `starbeam-paper` **（仅 import 与打包改动）** | `StarbeamListener` 现改为 import `dev.starbeam.bridge.{SyncCoalescer,FlushPolicy,WorldKey}`，`pom.xml` 依赖 `starbeam-bridge`；两份本地副本及其测试已删除。Paper 的 shade `<includes>` 现同时打包 `dev.starbeam:starbeam-bridge`（运行时必需：缺少它，插件会为桥接类抛出 `NoClassDefFoundError`）。未改动任何其他 Paper 文件。`Starbeam-1.1.jar` 可重新构建（lead 的最终干净打包：395,288 B，19:31:24，SHA-256 `F910CD9E…C33DEF4`），包含 `dev/starbeam/bridge/{SyncCoalescer,FlushPolicy,WorldKey}.class` 与监听器；其 4 项测试通过。 |
| `starbeam-standalone` **（新增，纯 Java）** | `VirtualWorld`（常规的 passable-default 与 barrier-default 两种模式）、`StandaloneRegion`、`StandaloneService`、`HeadlessBridge`、`StandaloneShell`、`Smoke`、`Bench`、`GeometryCatalog`/`GeometryBench`、`R512Torus`/`ExtremeBench`（R512 极端场景）、`StandaloneMain`；可执行 shaded jar `target/Starbeam-1.1-standalone.jar`。仅依赖 `starbeam-engine`（→ `starbeam-core`）与 `starbeam-bridge`。 |
| 根 `pom.xml` | 仅新增两个模块及一条 `starbeam-bridge` 的 `dependencyManagement` 条目；版本不变（1.1）。 |

**共享与重复：** 合并账本、刷新/退避策略与世界坐标键打包是*共享*的（`starbeam-bridge` 中的单一实现，Paper 与 standalone 共用）。宿主粘合代码则*因必要而重复*：`StarbeamListener.flushBody` ↔ `HeadlessBridge.flushBody`，以及 `StarbeamService`/`RegionService` 的同步/quiescence 拆分 ↔ `StandaloneService`/`StandaloneRegion`，它们针对不同的宿主类型（Bukkit 调度器/世界 vs tick 时钟/虚拟世界）承载相同逻辑。standalone 副本规模很小，并逐类配有说明；若桥接契约发生变化，两个 flush body 必须一起修改。未移植（宿主专属）：Bukkit 事件监听器与 Material→BARRIER 策略、BentoBox/CoreProtect 钩子、命令/消息/i18n、可视化、PlacementPerfTracker、权限/归属，以及超出 standalone 策略范围的 `.sbm` 热加载策略检查。

## 构建、测试与运行

```powershell
cd starbeam-project\starbeam
mvn -o -q -pl starbeam-standalone -am package          # builds + tests engine/core/bridge/standalone, shades the jar
mvn -o -q test                                         # full reactor (core, seal, reference, engine, bridge, standalone, paper)
java -jar starbeam-standalone\target\Starbeam-1.1-standalone.jar smoke
java -jar starbeam-standalone\target\Starbeam-1.1-standalone.jar bench   --out bench.csv
java -jar starbeam-standalone\target\Starbeam-1.1-standalone.jar geometries --toggles 10 --out geometries.csv
java -Xmx4g -jar starbeam-standalone\target\Starbeam-1.1-standalone.jar extreme --world both --out results\r512-openworld-extreme.csv --md results\r512-extreme.md --solid-out results\r512-solidrock-extreme.csv --solid-md results\r512-solidrock-extreme.md
java -jar starbeam-standalone\target\Starbeam-1.1-standalone.jar serve --grid 64 --regions 2,1,2
java -jar starbeam-standalone\target\Starbeam-1.1-standalone.jar run starbeam-standalone\examples\scenario.txt
```

**最终产物（A+ 已修复的冻结引擎；2026-12-21 19:31:21，lead 干净打包 19:31:24）：** `starbeam-standalone/target/Starbeam-1.1-standalone.jar`，**381,733 字节，SHA-256 `C85D464C5EEBAF8449BE631A9711D4A0642B6304D445EDB744264A9C5E909747`**（逐字节一致的备份保留在 `target/Starbeam-1.1-standalone.C85D464C.jar`；最终重跑使用该副本）。已 shade：engine（最终路径 B + 快否定 + A+ 增量块修复）+ core + bridge + standalone；`Main-Class: dev.starbeam.standalone.StandaloneMain`；包含 `ExtremeBench`/`R512Torus`/`PageBlocks`，不含任何 `org/bukkit`/`io/papermc` 类。构建自 **SealEngine.java 19:21:11, 181,346 B，SHA-256 `31E585687CEB82BD69CDE2E840C839E3CF665F5AB06F458DFB472CE5CC91D206`**（+ `PageBlocks.java`）。它取代了 A+ 修复前的快照 `FFE82EAB…`（19:00:25）与 `BFC37F78…`（19:17:40）。`results/` 中的所有 CSV/MD 数字与日志均由 `C85D464C…` jar 于 19:32–19:37 生成（只有 `full-test-final2.log` 是更早的修复前 171 项测试日志，作为历史保留；最终引擎的测试证据是下文 engine-opt 的 172 项测试运行）。如果你需要这个确切的哈希，请勿重跑 `mvn package` —— jar 条目的时间戳会让每次构建的 SHA 变化。CLI 选项由 `java -jar ... help` 列出。脚本示例位于 `examples/scenario.txt`（已验证：0 错误）。

最终验证（A+ 已修复的引擎 `31E58568…`）：lead 于 19:31:24 的干净打包退出码为 0；engine-opt 在主仓的 **`mvn -o test` → 172 项测试，0 失败**（core 9、reference 12、engine 107（含新增的 A+ 归属测试）、bridge 20、standalone 20（含 5 项 `R512TorusTest`）、paper 4）。在最终 `C85D464C…` jar 上：`smoke` → **SMOKE PASS: 38 passed, 0 failed**（`results/smoke-final.log`）；`bench`（19:32:07）、`geometries --toggles 10`（179 行、0 错误、17/17 OK、19:34:04）与 `extreme --world both`（6 个阶段 × 2 种变体，所有 verify/oracle/sample 均为 1，19:34:38–19:35:43）均退出码 0，结果位于 `results/` 下。Paper 的 `Starbeam-1.1.jar`（lead 的最终构建：395,288 B，19:31:24，SHA-256 `F910CD9EA8AD80F20DCD57CA6A4016E6BCE6383ABF1C9F6CDD76A8173C33DEF4`）包含桥接类，其 4 项测试通过。最终重跑期间机器仍与其他 agent 共享（bench-expand/paper-stress 正在完成各自的矩阵）：绝对耗时有噪声 —— 尤其最终 geometry 一轮中若干几何出现约 15 ms 的 `toggle_baseline` p50 平台期（引擎时间总计仍为 2–100 ms），以及一个 shell200 批次撞上默认的 30 s 等待超时（该行 `engine_ms=0`；见下文）—— 请比较同一轮内/结构性差异，而非跨轮差值。

## Standalone 架构（与插件的对应关系）

| Paper（宿主耦合） | Standalone（无头） |
|---|---|
| `StarbeamService`（区域、direct/sync 拆分、`SyncReport`、`QuiescenceSplit`） | `StandaloneService`（相同的 `SyncReport`/`QuiescenceSplit` 结构、`DirectReport`、区域网格） |
| `RegionService`（map/engine/runtime、`quiescent()`、`syncWorldLocations`、直接编辑、归档） | `StandaloneRegion`（相同的 quiescence 谓词、`SyncOutcome`、直接编辑、`.sbm`/群归档） |
| `StarbeamListener`（`SyncCoalescer`、`FlushPolicy`、`flushBody`、下一 tick / 延迟重试） | `HeadlessBridge`（共享 `SyncCoalescer`/`FlushPolicy`/`WorldKey`；tick 模拟调度器；相同的 flush body） |
| Bukkit `World` + Materials | `VirtualWorld`（密集 BARRIER/PASSABLE 网格，每轴 16..1024，须为 16 的倍数；B 元数据使用方块名 `stone`/`air`） |
| `Bukkit.getScheduler().runTask/runTaskLater` | `HeadlessBridge.tick()`：每个 tick 至多执行一次到期刷新；`runTask` → 在 `tick+1` 到期，`runTaskLater(d)` → 在 `tick+d` 到期；延迟重试期间的外部工作会将其提前到 `tick+1` 并重置退避 |
| 每区域一个插件 worker 线程（`StarbeamRuntime`） | 不变：`StandaloneRegion` 为每个区域持有一个真实的 `StarbeamRuntime` worker 线程；归档操作与插件一样会暂停/恢复它 |

### Quiescence / 延迟编辑契约（与 Paper 1.1 完全一致）

* **Quiescent** = `RUNNING && acceptedRevision == appliedRevision && queueSize == 0 && published.engine == engine && published.revision == appliedRevision`。
* 事件式编辑（`place`/`break`/`notify`，或 `enqueueWorldLocations`）只修改世界 / 向 pending 集合添加一个 `WorldKey`；星图由稍后的刷新更新。
* 刷新**从不读取/比较非 quiescent 区域**。若所有已加载区域都有积压（`quiescent == 0` 且并非全部处于终态），则调用 `SyncCoalescer.deferIdleTick` 并安排延迟重试（1→2→5→10 tick），同时保留每个 pending 位置。若部分区域 quiescent，则仅对它们进行 diff/提交；其他区域的位置保持 pending。
* 只有某个位置的 diff 被接受/无变化，或所在区域被卸载/终态失败（此后由下一次基线扫描接管世界）时，该位置才会从 pending 集合中移除。被拒绝的提交（fence/OVERLOADED）会保留已翻转的位置为 pending；`recover`（重扫世界 + `runtime.resync`）是在队列满 fence 之后执行 `/starbeam reload` 的 standalone 等价物。
* **绝不返回陈旧的 SEALED：** 当 `accepted != applied` 时，API 查询返回 `Pending(STALE_REVISION)`（绝不返回 `Current`）；被延迟的位置若之后在世界中恢复，也只会在区域追上后才进行 diff（smoke 与 `HeadlessBridgeTest.coalescesBurst...` 断言最终世界/星图一致且房间确实密封）。
* 直接编辑（`set`、`room`、`destroy`、`clear`、`batch`）同步修改世界，并按区域提交一个 diff 批次，随后等待 worker；若区域正忙，则拒绝执行（抛出 `IllegalStateException` / CLI `ERROR`）。与 Paper 一样，直接编辑之后会调用 `bridge.wake()`。

### 场景壳（`serve` / `run <file>`）

每行一条命令，`#` 为注释，忽略空行；坐标为世界坐标；`side` 是奇数房间外壳边长（默认 9 → 壳 9³、内部 7³、A=343、386 次外壳翻转，外加 2 格空气缓冲区）。`room <cx> <cy> <cz> <side>` 自底向上放置外壳；`break`/`place` 为事件式（仅世界 + pending），`set`/`room`/`destroy`/`clear`/`batch` 为直接批处理。

```
room 32 32 32 9            # direct batch build
query 32 32 32             # Current SEALED, group size 343
break 32 32 36             # event: world air + pending position (flush due next tick)
tick                       # flush: diff world vs map, submit passable toggle
drain                      # wait until pending empty + regions quiescent
query 32 32 32             # Current OPEN
groups                     # group list: id, size, verdict, first cell
place 32 32 36             # restore wall through the bridge
tick
drain
verify                     # engine.verify() + oracle partition comparison
pause r0                   # pause runtime worker -> accepted!=applied
break 28 32 32
tick                       # accepted, queued behind paused worker -> API queries are PENDING
drain 1200                 # DRAIN TIMEOUT is expected while the worker is paused
resume r0                  # resume + wake; retry backoff reset, flush expedited
tick
drain
save                       # groups.tsv + world.sbm under --work-dir (or save <dir>)
destroy 32 32 32 9
load                       # load .sbm, then group archive; world re-derived from map
stepbuild 32 32 32 9       # per-block direct build (timed p50/p95/p99/max)
stepdestroy 32 32 32 9
batch 500 7                # 500 random direct edits in one batch
stress 200 3               # 200 random event toggles + ticks, then drain
quit
```

`--grid N|X,Y,Z`、`--regions nx,ny,nz`（每个区域拥有自己的 map/engine/runtime；默认单区域 `r0`，多区域命名为 `r<ix>_<iy>_<iz>`）、`--queue`、`--window-ms`、`--timeout-ms`、`--work-dir`。`save`/`load` 对单区域使用 `groups.tsv`+`world.sbm`（多区域使用 `groups-<id>.tsv` / `world-<id>.sbm`）。`load` 恢复星图快照与群拓扑，并从加载的星图重新推导虚拟世界分类，因此是一次自洽的 standalone 恢复；在 Paper 中，归档只在既有基线上恢复群。

快速快照是自包含的（原始 map 页 + 完整 A/群/block 布局，冷加载不调用 `rebuildIndexFromMap`）：`savefast [dir] [region]` 非破坏性地写 hot 原始 `<regionId>.sbsnap`（区域保持 loaded/quiescent；用户 pause、排队及待处理编辑均保留）；`savefastdual [dir] [region]` 在同一冻结窗口写 hot `.sbsnap` 与 gzip 归档 `.sbsnap.gz`（先暂存、成对提交、失败回滚）；`loadfast [dir] [region]` 冷加载 hot 文件，hot 被删除后自动回退到 `.sbsnap.gz`（引擎自动识别 gzip）；`unload [region]` 是纯释放（关闭 runtime、释放 engine/map 引用；不保存、不写盘、保留虚拟世界）。两种快照形式可直接互转：`FastSnapshot.gunzipFile(gz, raw)` 逐字节还原原始 `.sbsnap`，`FastSnapshot.gzipFile(raw, gz)` 生成归档。`.sbsnap` 用于及时冷加载，`.sbsnap.gz` 用于压缩归档（这些形状下通常为 raw 的 ~1–13%）。旧的 `groups.tsv` + `world.sbm` 归档仍兼容（`save`/`load`）；FastSnapshot ↔ SBM v2 + GroupArchive v2 的双向转换由引擎 `FastSnapshotTest` 覆盖。

### 虚拟世界与几何目录

`VirtualWorld` 是一个密集分类网格（每个 Y 层一个 `BitSet`；支持完整的 1024³ 上限；稀疏例外保持稀疏）。两种存储约定共用同一个例外位集：**passable-default**（常规房间/基准，以及 R512 open-world 主口径：置位表示屏障 —— 对 open-world R512，只有 524,544 格的 1 格厚外壳是屏障）与 **barrier-default**（`VirtualWorld.barrierCube`，用于 R512 solid-rock 对照以及 R512³：置位表示一个可通行的 A 例外 —— 一个含 ~9.69M 个 A 格的 1024³ 世界只分配包含 A 的 64 个 Y 层，≈8 MB）。区域基线扫描 `forEachException`，因此两种约定都不会遍历全部 1024³ 格。对于 barrier-default 星图，`StandaloneRegion.buildBaseline` 在切出可通行格后调用一次 `BinaryStarMap.rebuildSummariesFromPages()`：全新的 ALL_BARRIER 星图带有哨兵 X 线屏障摘要（`min=1024, max=-1`），而 `setBarrier(false)` 不会收缩它们，因此 `rebuildIndexFromMap()` 否则找不到任何星封候选并报告 A=0（已在 `R512TorusTest.barrierDefaultVirtualWorld...` 中复现并修复）。

`GeometryCatalog` 在域坐标中复现 17 个标准基准套件几何（box5/8/10/12/16/18/32、shell64/128/200、hall_x/y/z、sphere9、utube、net4、dumbbell），来源于 `benchmark-suite/harness/src/main/java/bench/Geometry.java`，并在每次运行时自检已发布的 barrier/interior/topSkin 计数。新的用户形状 **grape / square-ring / circular-ring / sphere(D16–200)** 由基准套件的 `Round2Bench`（bench-expand）覆盖，此处不做重复；R512 通过 `extreme`（见下文）单独提供，不在这份 17 几何 CSV 中。

## 基准测试

所有数字均为纯 Java 宿主的**进程内墙钟时间**，不包含 Bukkit 调度器、事件分发、区块/世界访问、插件命令/网络开销（与 Paper 耦合口径的数字对比时请考虑这一点）。输出：人类可读表格 + CSV。**最终测量**来自冻结的 **A+ 已修复**引擎（`SealEngine.java` 19:21:11，SHA-256 `31E58568…D206`）与最终 jar `C85D464C…9747`（19:31:21），于 2026-12-21 19:32–19:37 在 16 逻辑 CPU 的 Windows 11 / Zulu 21.0.4 机器上运行，使用默认 JVM 堆（4 GB）。当时机器仍与其他正在完成矩阵的 agent 共享：`bench` 一轮干净；对 `geometries`，19:34 使用默认超时的首轮遇到了停顿与一个 shell200 `WAIT_TIMEOUT`（30 s）伪影，因此**在 19:37:05 以 `--timeout-ms 180000` 进行的干净重跑**才是已发布的 `standalone-geometries.csv`（`--timeout-ms` 只延长等待；不是引擎参数）。如需最终性能结论，请在空闲机器上重跑。全文版本均为 1.1。

### `bench`（单区域、居中房间，默认配置：小型 64³ room9 toggles100；大型 256³ room17 toggles300）

`starbeam-standalone/results/standalone-bench.csv`（25 行）。要点（ms）：

| 范围 | 阶段 | ops | total_ms | p50_ms | p95_ms | engine_ms | batches |
|---|---|---:|---:|---:|---:|---:|---:|
| 小型（64³） | boot/baseline | – | 0.87 | – | – | – | – |
| 小型 | build_batch（386 次翻转 → A=343、1 个群、SEALED） | 1 | 7.73 | – | – | 4.76 | 1 |
| 小型 | build_step（逐块） | 386 | 59.48 | 0.120 | 0.261 | 18.82 | 386 |
| 小型 | destroy_step（逐块） | 386 | 38.81 | 0.056 | 0.391 | 18.26 | 386 |
| 小型 | direct_toggle（经 `setBlock` 执行 break+place） | 200 | 39.19 | 0.187 | 0.377 | 24.54 | 200 |
| 小型 | bridge_toggle_baseline（每次 event+flush+drain） | 200 | 278.56 | 1.437 | 2.073 | 31.08 | 200 |
| 小型 | bridge_toggle_coalesced（持有 worker；201 次事件 → 2 个批次） | 201 | 2.77 | – | – | – | 2 |
| 小型 | query（`tryCurrent`，Current SEALED） | 2000 | 4.52 | 0.001 | 0.004 | – | – |
| 小型 | verify（engine.verify + oracle 划分） | 1 | 1.34 | – | – | – | – |
| 小型 | archive_save / archive_load | 2 | 86.63 / 113.94 | – | – | – | – |
| 大型（256³） | boot/baseline | – | 4.64 | – | – | – | – |
| 大型 | build_batch（1538 次翻转 → A=3375、1 个群、SEALED） | 1 | 13.68 | – | – | 7.89 | 1 |
| 大型 | build_step | 1538 | 130.61 | 0.070 | 0.133 | 28.76 | 1538 |
| 大型 | destroy_step | 1538 | 193.86 | 0.077 | 0.332 | 89.99 | 1538 |
| 大型 | direct_toggle | 600 | 120.33 | 0.144 | 0.514 | 75.34 | 600 |
| 大型 | bridge_toggle_baseline | 600 | 834.75 | 1.236 | 2.255 | 98.42 | 600 |
| 大型 | bridge_toggle_coalesced（601 次事件 → 2 个批次） | 601 | 1.37 | – | – | – | 2 |
| 大型 | query | 2000 | 0.93 | <0.001 | 0.001 | – | – |
| 大型 | verify | 1 | 12.50 | – | – | – | – |
| 大型 | archive_save / archive_load | 2 | 21.84 / 381.62 | – | – | – | – |

读法：进程内单次事件桥延迟的 p50 约为 1.24–1.44 ms（主要来自两次 tick 边界 + 等待 worker 排空），直接翻转 p50 约为 0.14–0.19 ms；对同一批格子合并的 201/601 次事件突发在约 1.4–2.8 ms 内闭合，产生 2 个被接受批次（预热 + 最终 diff），且 `coalescedSubmits=1`、`duplicates=100/300`、`peakPending=100/300`。`drain()` 用短暂休眠来安排 tick 边界，使退避被演练到贴近现实的次数（而不是成千上万次空转 tick）；它是一个便利驱动器，不是 20-TPS 墙钟模拟器。归档文件（`groups.tsv`+`world.sbm`）对这些房间来说很小；`archive_load` 包含从加载的星图重新推导虚拟世界。

### `geometries`（17 个标准几何，`--toggles 10`，`--query-ops 1000`）

`starbeam-standalone/results/standalone-geometries.csv`（179 行，0 错误）：每个 geometry/phase 一行，列为 `geometry,phase,ops,total_ms,ops_per_s,p50_ms,p95_ms,p99_ms,max_ms,engine_ms,batches,toggles,a_cells,groups,sealed,verify_ok,note`。阶段：`boot`，可选的 `build_step`（屏障 ≤ 20k 格），`destroy_batch`，`build_batch`，`verify`（内部 ≤ 500k；shell128/200 的 `verify_ok=-1`），`query`，`toggle_baseline`（10 轮循环 = 20 次事件操作，每次在下一 tick 刷新并排空），`toggle_coalesced`（持有 worker，20 次事件 + 1 次预热 → 2 个批次），`archive_save`，`archive_load`，`destroy_final`。

`build_batch`（将全部基线屏障格作为一次直接批处理；`A`、`groups`、`sealed` 均与基准套件表格一致）。单独的 `verify` 阶段对所有几何报告 `verify_ok=1`，但 shell128/200 例外并被跳过（`verify_ok=-1`；内部 > 500k）—— 在较早的行中，`verify_ok` 列在该阶段执行前为 `-1`：

| 几何 | 屏障格数 | total_ms | engine_ms | A | groups |
|---|---:|---:|---:|---:|---:|
| box5 | 150 | 1.13 | 0.88 | 125 | 1 |
| box8 | 384 | 3.31 | 2.92 | 512 | 1 |
| box10 | 600 | 3.13 | 2.59 | 1000 | 1 |
| box12 | 864 | 3.79 | 2.85 | 1728 | 1 |
| box16 | 1536 | 6.53 | 5.56 | 4096 | 1 |
| box18 | 1944 | 17.16 | 14.65 | 5832 | 1 |
| box32 | 6144 | 199.92 | 188.90 | 32768 | 1 |
| shell64 | 23064 | 1268.25 | 1254.33 | 238328 | 1 |
| shell128 | 95256 | 3550.24 | 3529.18 | 2000376 | 1 |
| shell200 | 235224 | 13483.42 | 13425.57 | 7762392 | 1 |
| hall_x / y / z | 1862 | 1.95 / 1.93 / 2.00 | 1.77 / 1.78 / 1.79 | 3087 | 1 |
| sphere9 | 918 | 5.05 | 4.88 | 3071 | 1 |
| utube | 912 | 2.54 | 2.27 | 675 | 1 |
| net4 | 2208 | 10.66 | 5.26 | 2808 | 1 |
| dumbbell | 1199 | 2.20 | 2.02 | 1784 | 2 |

`toggle_baseline`（20 次事件操作：topSkin[c%N] break+place，无积压）：所有形状均干净 —— 每个几何总耗时 26.3–56.5 ms，p50 1.02–2.44 ms，p95 2.0–5.6 ms，引擎时间总计 1.3–35.6 ms；`batches=20`，基线状态恢复，`sealed=1`，执行处 `verify_ok=1`（`shell128`/`shell200` 跳过 verify，内部 > 500k）。`shell128` p50 2.05 / p95 4.41 ms；`shell200` p50 2.44 / p95 4.76 ms。`toggle_coalesced`：21 次事件 → 2 个批次，总耗时 1.94–11.73 ms，基线恢复，sealed。完整的逐几何行位于 `results/standalone-geometries.csv`。`shell200` 是重负载用例（整轮运行 40.1 s；build_batch 13.48 s；archive/verify 如前所述跳过）。这是 A+ 已修复 jar 上的 **19:37:05 重跑**（`--toggles 10 --timeout-ms 180000`）：19:34:04 使用默认 30 s 等待的首轮撞上了共享机器停顿（若干形状的 toggle p50 出现约 15 ms 的平台期）与 shell200 `WAIT_TIMEOUT` 伪影（该轮 `engine_ms=0`）；重跑干净，README/CSV 引用的就是该轮结果。这仍是在共享的 16-CPU 机器上的单次运行 —— 如需最终性能结论，请在空闲环境重跑。

### R512 圆环极端测试（`extreme`，仅 standalone；1024³，圆管半径 32，外半径 512）—— open-world 主口径 + solid-rock 对照

文件：`results/r512-extreme.md`（合并主报告：两种表示 + 完整表格）、`results/r512-openworld-extreme.csv/.md`（**主口径**，open-world 薄壳）、`results/r512-solidrock-extreme.csv/.md`（对照，实心岩石）、`results/r512-extreme.csv`（open-world 主口径 CSV 的副本）、`results/r512-extreme.log`（控制台）。运行：`java -Xmx4g -jar Starbeam-1.1-standalone.jar extreme --world both --samples 20000 --out results/r512-openworld-extreme.csv --md results/r512-extreme.md --solid-out results/r512-solidrock-extreme.csv --solid-md results/r512-solidrock-extreme.md [--provenance …]`（`--world open|solid|both`，默认 both）；不涉及 Minecraft/Paper。

> **2026-12-24 更新 —— 圆管半径 32 / 中心线 479 / false-split / R512³。**
> R512 几何现在使用 **R=479, r=32**（外半径 512 = 479+32+1）；`extreme` 阶段新增
> `false_split_wall`/`restore_wall`（仅外侧 z=511 截面，3,228 格 → 仍 1 群，`splits=0`）。新命令
> `extreme-cube` 运行 R512³（三个正交圆环、6 个交点、**28,016,376 A**，barrier-default 实心岩石；解析 1 格外壳 1,483,392 仅供参照）。
> 当前精确计数：**A=9,689,320**、shell=**524,544**、`z=511` 两截面 cut=**6,456**（3,228 内 + 3,228 外）、
> 带单格 A− 的切割后群 **[4,838,203, 4,844,660]**。**下面的实测表格与耗时分析是历史 r=16 运行
> （jar `C85D464C…`，引擎 `31E58568…`，19:34:38–19:35:43）；r=32 重跑仍待完成，请勿把旧耗时当作
> 新几何的结果。** `R512TorusTest` 现有 7 项测试（含 48³ 真实引擎小环，验证 false-split 墙与真实两截面
> 切割）；`R512TripleTorusTest` 2 项解析测试。

**几何约定（当前：圆管半径 32，外半径 512）。** 完整 `1024^3` 域，格中心位于整数坐标，连续中心为 `(511.5, 511.5, 511.5)`。环位于 `y=511.5` 的 XZ 平面；**中心线半径 479**，圆管**半径 32**；格为 A 当且仅当 `(sqrt((x-511.5)^2+(z-511.5)^2) - 479)^2 + (y-511.5)^2 <= 32^2`。A 的径向范围为 447..511（格中心 rho 447.006..510.996）；加上 1 格厚外壳后，外半径为 **512**。**解释说明：** 如果“大环半径 512”指的是*中心线*半径且 r=32，圆管将覆盖径向 480..544；x=1023（rho=511.5）的径向偏移为 -0.5，该域边界格会成为 A，外壳丢失。因此采用**外半径 512** 的约定（479 + 32 + 1）；R=480 已经会让 A 碰到边界。

**两种世界表示，同一个圆环 A 集：**

- **Open-world / 薄壳 —— 主口径。** 世界默认可通行（开放空气）；屏障仅存在于 1 格厚的外壳中 = 与 A 6 邻接的 **524,544** 个非 A 格（`isShell`）；其余 **1,063,527,960** 格均为可通行的开放空气。
- **Solid rock / barrier-default —— 对照。** 世界默认是屏障；只有圆环 A 可通行，因此有 **1,064,052,504** 个屏障格。

**计数（当前 r=32）。** A = **9,689,320** 格（两次独立枚举，与世界例外计数一致）；**false-split 墙** = 仅外侧 z=511 截面（`x>512`）= **3,228** 格：阻挡后 A=9,686,092，**仍 1 群**，`splits=0`（墙两侧经环的另一侧连通）；cut = 平面 `z=511` 上的每个 A 格：**6,456** 格 = 两个圆管截面（内交点 x≈32.5 处 3,228 格，x=1..64；外交点 x≈990.5 处 3,228 格，x=959..1022）。切割在两个截面处截断圆管 → 两个密封弧；带单格 A− 时排序后大小为 **[4,838,203, 4,844,660]**（合计 9,682,863 = A − 1 个单格 − 6,456 个 cut）；恢复该厚板后合并为 9,689,319 格的一群；修复单格 `(1006,511,510)` 后恢复为 9,689,320。源/查询格 `(511,511,1006)`。可选“单格桥”near-split：除 `(34,511,511)` 外阻挡所有 z=511 的 A 格（6,455 格）→ A=9,682,865，仍 1 群，`splits=0`。

**历史 r=16 运行（引擎 `31E58568…`，jar `C85D464C…`，`-Xmx4g`，共享机器，19:34:38–19:35:43）；仅作参考，r=32 重跑待完成：**

| 阶段 | ops | total_ms | engine_ms | verify_ms | A | groups | 群大小 | open/ver/orc/samp | 堆 MB |
|---|---:|---:|---:|---:|---:|---:|---|---|---:|
| **open-world** baseline（完整重建） | 0 | **1,215.95** | – | 2,489 | 2,506,256 | 1 | [2506256] | 1/1/1 | 115 |
| open single_a_minus | 1 | 20.95 | 8.12 | 3,935 | 2,506,255 | 1 | [2506255] | 1/1/1 | 115 |
| open cut_two_sections | 1,624 | 281.48 | 269.16 | 3,146 | 2,504,631 | 2 | [1251503, 1253128] | 1/1/1 | 115 |
| open restore_cuts（合并） | 1,624 | 37.60 | 28.39 | 3,496 | 2,506,255 | 1 | [2506255] | 1/1/1 | 115 |
| open heal_single | 1 | 0.56 | 0.21 | 4,157 | 2,506,256 | 1 | [2506256] | 1/1/1 | 115 |
| open resync_full | 0 | **2,657.66** | – | 3,225 | 2,506,256 | 1 | [2506256] | 1/1/1 | 115 |
| **solid-rock** baseline（完整重建） | 0 | **38,152.55** | – | 1,518 | 2,506,256 | 1 | [2506256] | 1/1/1 | 115 |
| solid single_a_minus | 1 | 0.54 | 0.29 | 1,649 | 2,506,255 | 1 | [2506255] | 1/1/1 | 115 |
| solid cut_two_sections | 1,624 | 221.40 | 218.30 | 3,042 | 2,504,631 | 2 | [1251503, 1253128] | 1/1/1 | 115 |
| solid restore_cuts（合并） | 1,624 | 21.52 | 16.35 | 1,553 | 2,506,255 | 1 | [2506255] | 1/1/1 | 115 |
| solid heal_single | 1 | 0.47 | 0.11 | 1,726 | 2,506,256 | 1 | [2506256] | 1/1/1 | 115 |
| solid resync_full | 0 | **14,153.77** | – | 1,408 | 2,506,256 | 1 | [2506256] | 1/1/1 | 115 |

`open/ver/orc/samp` = openGroups=0 / verifyOk / oraclePartitionEqual / sampleOk；所有群 `!isOpen`，源查询为 `Current SEALED` 且群大小符合预期。open-world 整轮运行 27,008 ms（存活堆 114–115 MB，最大 4,096 MB）；solid-rock 总计 64,968 ms。`worldBuildMs` = 360 ms（open：解析圆环 + 外壳写入 passable-default 世界）/ 285 ms（solid：barrier-default 世界 + A）。

**基线差异（两种变体的意义所在）。** Open-world 基线 **1,215.95 ms** vs solid-rock **38,152.55 ms** —— **低约 31×**，因为 solid 世界迫使引擎在几乎全屏障的 1024³ 星图上重建基线索引：open 的分解为 `mapCarveMs=37.15`、`summariesMs=0`、`engineRebuildIndexMs=1,165.45`、`runtimeStart=7.16`；solid 为 `mapCarveMs=154.73`、`summariesMs=1,166.75`、`engineRebuildIndexMs=36,830.60`、`runtimeStart=0.42`。`resync_full`：open **2,657.66 ms**（`mapCarveMs=44.84`、`engineRebuildIndexMs=2,612.28`）vs solid **14,153.77 ms**（`mapCarveMs=84.98`、`summariesMs=634.39`、`engineRebuildIndexMs=13,434.27`）—— open-world 低约 5.3×。圆环编辑成本在两者中处于同一量级：cut 1,624 格为 269 ms 引擎 / 281 ms 墙钟（open）以及 218 / 221 ms（solid）；restore/merge 为 28.4 / 37.6 ms（open）以及 16.4 / 21.5 ms（solid）；heal single 引擎耗时 0.21 ms（open）/ 0.11 ms（solid）；单格 A− 引擎耗时 8.1 ms（open）vs 0.29 ms（solid）（墙钟 20.95 vs 0.54 ms —— 小操作在共享机器上噪声较大，按实测记录）。open-world 的 `resync_full` 高于基线（2.66 s vs 1.22 s），而 solid-rock 的 resync（14.15 s）比初始基线（38.15 s）快约 2.7× —— 按实测记录（引擎状态/JIT/GC/共享负载）；比较恢复成本时不要掩盖这些不对称。

**每个阶段的独立验证（两种变体；`--samples 20000`，seed 42）：** (a) `engine.aCount()` = 公式计数减去阶段编辑；(b) `activeGroups()` 与每个 `sizeOf(g)` = 预期大小（切割后的弧大小）；(c) 所有群 `!isOpen`，源查询为 `Current SEALED` 且大小符合预期；(d) `SealEngine.verify()` OK **且** `currentPartition == oraclePartition`；(e) 公式采样：20,000 个均匀域格 + 20,000 个蓄水池抽样的 A 格（每个也按纯公式星封：每条轴向射线都必须到达屏障 —— open-world 中为外壳/阶段屏障，solid 中为任意非 A 格）+ 18 个显式探针格（single/cut/域名边缘/孔洞/开放空气）+ 切割平面格（cut 时全部 1,624 格，否则抽样 64 格）；**普通阶段每阶段 60,148 项检查，cut 阶段 63,244 项，`isA` 与屏障分类均为 0 不一致**，两种变体皆是如此。`R512TorusTest`（5 项测试，约 0.8 s）重跑公式计数/cut 弧/外壳计数/星封闭合采样，以及 barrier-default 基线与 open-world（薄壳 + 开放空气）基线在小型真实引擎实例上的运行。`verify` 每阶段耗时约 1.4–4.2 s，与编辑/重建时间分开报告。

**注意事项。** 仅限 standalone；在共享的 16-CPU 机器上的单次运行（其他 agent 同时活动）；请将绝对耗时视为数量级参考（open 与 solid 的基线差距是结构性的：524,544 vs 1,064,052,504 个屏障格，而非噪声）。R512 不使用归档（9.69M-A 的群归档会非常大）；群归档/`.sbm` 路径仍由其他基准/测试覆盖。Grape / square-ring / circular-ring / sphere(D16–200) 是 bench-expand 的 `Round2Bench` 形状，不在 standalone 中重复。

### R512³ extreme-cube（`extreme-cube` / `r512-cube`，仅 standalone；1024³，圆管半径 32，barrier-default 实心岩石）

`extreme-cube` 运行三个正交圆环（XY、XZ、YZ 平面），同一中心 `(511.5, 511.5, 511.5)`，`R=479`、`r=32`。等半径是同一中心两两中心线相交的必要条件；六个中心线交点为 `(c±R,c,c)`、`(c,c±R,c)`、`(c,c,c±R)`。精确计数（解析枚举 + 独立 BFS，`R512TripleTorusTest`）：

- 每个圆环 A = 9,689,320；两两重叠各 **350,528** 格（mask 3/5/6）；**三重交集 = 0**；并集 **A = 28,016,376** = 3×9,689,320 − 3×350,528；基线 1 个密封群；解析 1 格外壳 1,483,392。
- **世界表示：barrier-default 实心岩石**（passable 例外恰为 A，因此引擎 A = 并集 A = 28,016,376；其余 1,045,725,448 个非 A 格全为屏障）。若使用 passable-default 薄壳，引擎 A 会变成 **39,167,712**（并集 + 11,151,336 个被三个正交圆环挡住六向射线的额外星封格），因此 R512³ 必须采用实心岩石才能保持 28,016,376 的 A 计数与精确的 junction/cut 预期。
- `z=511` cut 格 = **192,580**（XY-only 179,668 + XY∩XZ 6,456 + XY∩YZ 6,456，全部属于 T_XY）；带单格 A− 时全部阻挡 → A=27,823,795，**2 群 [13,815,608, 14,008,187]**，`splits=1`。
- 源/查询 `(850,850,520)`，单格 A− `(850,850,521)`（均为 XY-only，z>511）。
- **junction false-split：** 移除所有 `XY∩XZ` 重叠格（350,528）只去掉 K3 的一条边，并集仍为 **1 群**（经 YZ 连通），`splits=0`；恢复后回到 1 群。
- 可选深层探针（默认不运行）：移除全部两两重叠格（1,051,584）→ 12 个大小均为 2,247,066 的群；隔离 XY（701,056 格）→ 6 群（4×2,247,066 + 2×9,163,528）。

运行：`java -Xmx6g -jar Starbeam-1.1-standalone.jar extreme-cube --out results/r512-cube-extreme.csv --md results/r512-cube-extreme.md [--samples 20000 --timeout-ms 600000]`。阶段：baseline → single A− → junction_false_split → restore_junction → cut_plane_z511 → restore_cut → heal_single → resync_full。28M A + 1.045B 屏障的完整运行预计需数分钟（尚未测量）；单元测试覆盖精确计数与小环 48³ 上的真实引擎 false-split/true-split 路径。
