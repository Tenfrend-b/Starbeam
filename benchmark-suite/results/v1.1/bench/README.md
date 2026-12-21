# Starbeam 1.1 bench 目录（`results/v1.1/bench/`）

本目录是 1.1 性能/正确性探针的源码、复跑脚本、冻结的引擎快照与运行日志。**纯 Java 引擎探针**：不启服务端、不装模组、不碰存档，直接构造 `BinaryStarMap` 并用 `SealEngine.rebuildIndexFromMap()` / `applyChanges()` / query 测单次调用时间与引擎计数器。
主报告见 [`../PERF.md`](../PERF.md)，原始数据见 [`../perf.csv`](../perf.csv)。本轮没有修改 `starbeam` 源码/文档，也没有改已有的 `page_topology.csv` / `pages.csv` / `PAGE_TOPOLOGY.md`。

## 文件

| 文件 | 说明 |
|---|---|
| `V11Bench.java` | 探针源码（单文件，package `dev.starbeam.engine`，只用 public API + `statsLine()`；`TINY_GROUP_CELLS` 通过反射读取，fallback 期望随阈值自动调整）；SHA256 `E29E87D696DF001A669A823A95B704CB873D3463E281E3963AFF80215ACCD496` |
| `run-v11-bench.ps1` | 编译并运行探针（默认用 `lib/` 冻结快照、`-Xmx3G -XX:+UseSerialGC`，写 `results/v1.1/perf.csv` 与 `bench/v11-bench.log`）；`-UseCurrentBuild` 现在指向 1.1 产物 `starbeam-engine/target/starbeam-engine-1.1.jar` / `starbeam-core-1.1.jar` |
| `update-v11-bench.ps1` + `merge-perf.py` | 定向重跑：只跑选定的 section（默认 `200,batch256,box10,box16,net4,sphere9,dumbbell,pipegrid,thinwall,archive,incremental`）到 `bench/out/update.csv`，并把对应 section 的行替换进 `perf.csv`（保留其它 section 与 environment 行）；`-SkipMerge` 只写 update 文件 |
| `summarize.py` | 可选小工具：从 `perf.csv` 打印每个 op 的 n/中位/范围与关键计数器；不参与生成数据 |
| `lib/starbeam-engine-1.1-final.jar` | 本次测量使用的引擎快照；SHA256 `25403D29E1D797F3DED6E4E1E8173F53FC313EEF91A0C6460AC37A8ACA601DCC`（190,796 bytes，13:39:21 构建，来源 `starbeam-engine/target/starbeam-engine-1.1.jar`）；对应 `SealEngine.java` mtime 13:32:20、SHA256 `8234971C37DD6EC333AA3520C4401F1383AB641ABFA120F38A805A1A6E17E1F7` |
| `lib/starbeam-core-1.1-final.jar` | 对应 core 快照；SHA256 `562A6CBDD0BE8A39B96F531A645B0609C912F0B8CFA82FFF29EBE05F3D669145`（13:06:40） |
| `v11-bench.log` | 最终一次全量运行的 stdout（**925 数据行、0 failures、57.2 s**，perf.csv mtime 13:40:29） |
| `engine-tests.log` | 同一源码状态下 `mvn -o -pl starbeam-engine -am test` 的完整输出（13:42:37 BUILD SUCCESS：**93 tests, 0 failures, 0 errors**；含 14 个 `SealEngineFloodTest`、4 个 `VariableDomainTest`，后者含 224×320×224 回归） |
| `Repro.java` | engine-core 放在本目录的 224×320×224 变量域回归复现（13:31 创建；非本探针产物，保留未改；`VariableDomainTest` 已覆盖该回归） |

> **快照历史**：12:49 首快照（`AEB005…`）→ 13:03（`00871D…`/`8A7B…`，上一版报告）→ 13:24 E651（含变量域 AIOOBE，未用于最终数据）→ **13:32 最终 `8234971C…`**（变量域修复、TINY=512、A+ fast path 等）。`perf.csv` 中**只保留最终 8234971C 快照**的 925 行；`lib/` 只保留 final jar。最终运行结束后复核 `SealEngine.java` SHA256 仍为 `8234971C…`。之后若引擎再改，需要重跑（`run-v11-bench.ps1 -UseCurrentBuild`，或重新冻结 jar）。
> **产物名提醒**：工程版本已是 1.1，Maven 产物是 `starbeam-engine-1.1.jar` / `starbeam-core-1.1.jar`；`-1.0.jar` 是旧文件，`mvn package` 不会更新它。包装/快照时请核对 `SealEngine.class` 与 `target/classes` 的哈希一致（本轮已核对：`76128C80…`）。

## 复跑

```powershell
# 在任意目录（脚本内部会 cd 到 benchmark-suite）：
powershell -NoProfile -ExecutionPolicy Bypass -File results\v1.1\bench\run-v11-bench.ps1

# 只跑某几段（调试用；会覆盖 OutCsv/Log，注意别覆盖 perf.csv）：
powershell -NoProfile -ExecutionPolicy Bypass -File results\v1.1\bench\run-v11-bench.ps1 -Sections 200,batch256 -OutCsv results/v1.1/bench/out/part.csv -Log results/v1.1/bench/out/part.log

# 用当前 target 里的 1.1 jar（不推荐用于正式对比，除非重新冻结）：
powershell -NoProfile -ExecutionPolicy Bypass -File results\v1.1\bench\run-v11-bench.ps1 -UseCurrentBuild

# 定向更新（例如引擎只改了阈值/A+ 路径时）：跑选定 section 并替换 perf.csv 中对应 section
powershell -NoProfile -ExecutionPolicy Bypass -File results\v1.1\bench\update-v11-bench.ps1
```

`-Sections` 可取：`all`、`200`、`batch256`、`shell64`、`shell128`、`box32`、`box10`、`box16`、`net4`、`dumbbell`、`sphere9`、`pipegrid`、`manifold`、`thinwall`、`archive`、`incremental`。全量 57 s（本机，`-Xmx3G -XX:+UseSerialGC`，单个 JVM 顺序跑；**不要并发跑多个重 JVM**）。探针内的 `expect(...)` 若失败会写入 `notes` 的 `CHECK_FAIL: …`、打印 `FAIL: …` 并以非 0 退出；本次全量运行 `failures=0`。

## 探针场景（与 `perf.csv` 的 `section` 对应）

- `200_shell`：1024³ 域、base 0 的 200³ 外壳房（A=7,762,392，与 `EngineTestSupport.roomMap(200,0)` / `SealEngineFloodTest` 一致；不是 1.0 EngineBench 的居中 412 摆放）。3 次基线构建（rep0 冷=warmup，rep1/2 计入）、`isOpen`、`boundaryOf`、`verify/oracle`、面心拆壳（198 A 影子列）＋补回、4 轮稳态拆/补、中心单格 A−1/A+1 ×3、整墙真分裂（x=100 平面 39,204 barrier）＋1 格门（开门合并/关门再分裂）＋整墙恢复 ×(1 warmup + 2 measured)、分裂态上的 `rebuildIndexFromMap` 诊断。
- `batch256`：另起 200³ 基线；顶面 16×16（x=50..65,z=50..65,y=0）的 **256 个壳 barrier 一次改 PASSABLE**（=1.0 `batch_wall K=256 remove` 语义；256 条 198 格影子列 → 50,688 A 丢失），再一次改回 BARRIER（A+50,688）；1 warmup + 2 measured。
- `shell64` / `shell128`：80³/base8（A=238,328，125 页）与 144³/base8（A=2,000,376，729 页），与 `PAGE_TOPOLOGY.md` 的 shell64/shell128 页数一致；基线×3、拆壳/补回×7、A−1/A+1、整墙真分裂+门+恢复（1 warmup + 2/1 measured）、`boundaryOf`。
- `box32`：48³/base0 外壳 34（A=32,768，27 页）；拆壳、A−1/A+1、整墙真分裂（x=16，1,024 barrier → 15,360 + 16,384）。
- `box10`：16³/base0 外壳 12（A=1,000，1 页；1.0 基线 0.45 ms）；拆壳（丢 10 A → 990）、A−1（999）、A+1、补回、`boundaryOf`/`isOpen`。TINY=512 下 990/999 ≥512 → **advanced flood**（fallback=0，topo 1 页），不再是逐格 fallback。
- `box16`：32³/base0 外壳 18（A=4,096，8 页）；拆壳后 4,080、A−1 后 4,095。TINY=512 下均 ≥512 → advanced/flood 页拓扑（`fallback=0`，vis=561/0，topo 2/2 或 1/1），不再是 4k 阈值 fallback。
- `net4`：48×16×48，A=2,808，1 群/9 页；走廊 A−1（2,807 ≥512 → advanced；fallback=0，vis=0，topo 1/1）。
- `dumbbell`：48×16×32，2 个 892 群 + 9 格 plug；拔 plug（A+9，merges=2）/插回（A−9，splits=1，groups→2）。TINY=512 下 892/1,784 ≥512 → advanced：插回 `fallback=0`、`vis=1,784`、`bulk=4`、`bulkPages=2`、`topo 3/2/1/0`（页 (1,0,0) 是 2 分量 MULTI 页，经本地分量图被走到）。
- `sphere9`：32³，球内 A=3,071；球心 A−1（3,070 ≥512 → advanced，fallback=0，vis=0，topo 1/1）。
- `pipegrid`：64³ 合成 3×3 管道（每页 9 个局部 A 分量，144 管×558 A=80,352，144 群），z=0/63 为 barrier 帽；TINY=512 下 558 ≥512 → 维护页拓扑（每页都是 9 分量 **COMPLEX**）。A−1：`fallback=0`、`vis=4`、`complexPages=1`、`rebuilt=1`、`topo 1/0/0/1`；整 3×3 截面切断：`splits=1`、groups 144→145（36/513 + 143×558）、`vis=549`、`visPages=4`、`complexPages=4`、`rebuilt=4`、`topo 4/0/0/4`；恢复 A+9 merges=2。
- `manifold`：64³ 3×3 管道 + z=40..42 的十字条带头板（`pipeBand(x)||pipeBand(y)` 且 1..62；保持 star-closed），A=85,968、1 群；48 页每页 9 个局部 A 分量（COMPLEX）+ 16 页头板页单空腔。单格 A−1（复杂页每格遍历、early stop）、整 3×3 截面切断（强制全群 flood：85,959 cells / 64 页 / 48 复杂页；15.6–31.3 ms）。
- `thinwall`：48³/base8 的 3³ 微房间阵列（3×3×3 房间、1 格墙、pitch 4）：512 群×27 A=13,824（每页局部 8/64 分量，但群 27 <512 → 拓扑从不构建，全部 tiny fallback）；单格 A−1、5 房间混合批。
- `archive_stress`：`EngineTestSupport.archiveStressMap()`（1024³；Room A 20³+内墙、Room B 20³+8 个孤立 singleton、Room C 5³；11 群）。Room A 页 (0,0,0) 是 MULTI（2 局部 comps），页 (1,1,1) 是 COMPLEX（10 局部 comps）。
  - MULTI 用例：同一批在 x=3 与 x=12 各删 1 格（两个局部 comp 都有 seed）→ 必须走本地分量图（vis=3,148 首次 / 2,119 后续，4 页，bulk=2）。
  - COMPLEX 用例：(17,17,17) 删除 → 该页每格遍历（vis=6，complexPages=1）。
  - 混合批（1 次）：Room A 壳洞 (0,5,5)（被墙截断影子 x=1..7）、Room A 内 (12,3,3)、复杂页 (17,17,17)、Room B 壳洞 (24,30,30)＋(30,30,30) 屏障（把影子截断为 x=25..29）、Room C (49,49,49)、新 1 格密封房 (70,70,70)（6 邻 barrier）→ 实测 removedA=16、addedA=1、12 群（sizes `1×9,26,5598,5826`；oracle 相等）。
- `incremental32` / `incremental64`：从全 PASSABLE（A=0）开始，把 32³（外壳 34，6,536 barriers）/64³（外壳 64，23,816 barriers）的壳 barrier 以固定种子随机顺序、每批 64 个 `EngineChange.barrier` 增量放入（103 / 373 批）；每批都是 A+（或 no-op），检查 `removedA=0`、`floodRuns=0`、`pagesRebuilt=0`。之后做一次面心拆壳（首次触发页拓扑重建）与补回。

所有 `*_check` 行调用 `verify()`（A 索引/成员表/连通性一致性）、`currentPartition()`，多数再调用 `oraclePartition()` 并比较；`groupSizes`（升序 `/` 分隔）与期望值比较，`sizeMatch` 记录。`oracleMatch=skipped` 表示该状态只做了 verify+size（200³/batch256 的中间状态以控制运行时间；200³ 的 baseline、break、repair、split、door-close、最终 restore 均有 oracle=true）。`fallbackFloods`/`fallbackUsed`/`fallbackReason` 直接来自 `BatchResult`。`TINY_GROUP_CELLS` 由 `tinyCells()` 反射读取（未知字段时回退 4096），所以升级阈值后 fallback 断言与说明会自动跟随。

## `perf.csv` 列说明（50 列）

- 标识：`section, scenario, shape, op, rep, warmup`。`warmup=true` 的行**不计入**报告中的中位数/范围；`rep=agg` 是批量序列的汇总行（`samples, median_ms, p50_ms, p95_ms, min_ms, max_ms`，`ms` 为空）；`*_check` 行的 `ms` 为空，时间在 `verifyMs/oracleMs/currentPartitionMs`。
- 计时：`ns`（`System.nanoTime` 原值）、`ms`=ns/1e6（3 位小数）。单次编辑只包住 `e.applyChanges(changes)`（含 synchronized），不含候选构造/期望检查/verify；`baseline_build` 只包住 `e.rebuildIndexFromMap()`；`map_fill` 是构造 map 的时间（单独列、不计入 build）。
- `BatchResult` 计数：`changes`（传入 list 大小）、`actualToggles`、`aBefore/aAfter`、`removedA/addedA`、`splitAttempts/splits/merges`、`groupsAfter`、`floodRuns`、`floodVisitedCells`、`floodVisitedPages`、`floodBulkComponents`、`floodBulkPages`、`floodComplexPages`、`pagesRebuilt`、`bDirtyGroups`、`fallbackFloods`、`fallbackUsed`、`fallbackReason`。
- 拓扑（取自 `statsLine()` 的 `topo[built=…,single=…,multi=…,complex=…,dirty=…]`）：`topoBuilt/topoSingle/topoMulti/topoComplex/dirtyTopology`。注意这些是**该时刻已惰性构建**的页；未触碰的页不在 `built` 里（如 shell200 面心拆后只有 13 页 built，整墙分裂后才 2197 页全 built）。
- 正确性：`verifyOk, verifyMs, oracleMatch, oracleMs, currentPartitionMs, groupSizes, sizeMatch`。
- `notes`：场景说明、`open=…`、`size=…`、`CHECK_FAIL`、诊断说明等；`heapUsedMB` 仅 `heap_after_gc` 行有（`System.gc()` 后 `Runtime.totalMemory()-freeMemory()`，**memory-ish**，不是 footprint/对象大小测量）。

## 口径与限制（详见 `../PERF.md` §8/§9）

- 单机、单 JVM、单次全量运行（57.2 s，925 行，0 failures）；Windows 11、16 逻辑 CPU、Java 21.0.4 (Zulu)、`-Xmx3G -XX:+UseSerialGC`（SerialGC 的 Copy + MarkSweepCompact）。机器同时可能被其他任务使用，时间有抖动；所有数字带 n 与原始逐次值（在 CSV）。显著波动：200³ 基线 517–708 ms（上一版 466–469）；sphere9 A−1 本次 0.61–0.89 ms（13:33 E651 子集 0.08–0.17 ms）；256 批恢复 warmup 42.7 vs measured 20.1–22.9 ms。
- 1.0 参考数字来自不同时间/不同探针/不同域摆放（如 1.0 EngineBench 壳居中、`kernel` 用其 harness 几何），只作量级对照，不是同条件 A/B。
- 200³ 的 `boundaryOf` 与 `diagnostic/rebuild_index_on_split_state`（460 ms）是诊断调用，不是编辑路径；后者在两次 oracle 之后、计时前 `System.gc()`，不是干净进程基线。
- 引擎在任务期间改过多轮：12:49（AEB）→ 13:03（00871D/8A7B，上一版报告）→ 13:24 E651（含变量域 AIOOBE，未用于最终 perf.csv）→ **13:32 最终 8234971C**（TINY 默认 512、A+ pure-passable fast path、placement 候选 line 摘要、`neighbor()` 变量域修复）。`perf.csv` 只对应 8234971C；`engine-tests.log` 是 8234971C 下 93 tests 全绿（13:42:37）。
- `TINY_GROUP_CELLS` 默认 512（`-Dstarbeam.engine.tinyGroupCells=N` 可覆盖）；box10/box16/net4/sphere9/dumbbell/pipegrid 走页拓扑；<512 的群（thinwall 27、box5 125、box8 512→504/511）仍走逐格 `floodPlain`（box8 未在本 probe 中）。`pipegrid` 在 TINY=512 下页拓扑为 COMPLEX（每页 9 分量），由 advanced flood 每格遍历；`manifold`（48 COMPLEX 页）与 `archive_stress` 同样覆盖复杂页。
- 探针不测插件层的高频/coalescing、不测多线程竞争/`synchronized` 争用、不测 Paper 服务端或真实存档加载；A 形状均为确定性构造。Paper 224×320×224 S1 回归由 `VariableDomainTest`（4 个，含新回归）与 engine-core/Paper 测试覆盖，不在本 probe 的引擎计数里。
