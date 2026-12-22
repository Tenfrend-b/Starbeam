**简体中文** | [English](PERF.en.md)

# Starbeam 1.1 性能实测：无树 flood / 页拓扑 / A+ / 延迟 B（第一轮）

> **这是第一轮（1.1-final，8234971C…，`V11Bench` 旧摆放：`shell200` 1024³/base0）的详细实测，保留作历史对照。**
> **第二轮（2026-12-21 下午/晚间，Path B 两级归属 + fast negation，官方 `Geometry.java` 摆放：`shell200` 208³/base2）请看：**
> - [`ROUND2_BENCH.md`](ROUND2_BENCH.md)（第二轮主报告：17 形状全动作、逐块分位、快速批、压力、优化引擎 A/B；全部数字的入口）
> - [`SCENARIOS.md`](SCENARIOS.md)（场景说明：17 形状 + 葡萄形/方环/圆环/球/R512 + 模组最小上限全量 + Paper 压测 + standalone）
> - [`DEGRADATION.md`](DEGRADATION.md)（第二轮更新：路径 B 后真分裂的剩余成本、放置扫描、复杂页/小群边界）
> - [`../../../docs/12-round2-algorithms.md`](../../../docs/12-round2-algorithms.md)（路径 A/B/混合、快否定规则与动态策略）
> - 数据：`round2_perf.csv` / `round2_steps.csv` / `round2_percentiles.csv`（旧 1.1-final 基线）、`round2_new_*`（最终引擎同场景）、`round2_new_fn_off_*`（快否定开/关）、`round2_ab_*`（split 策略 A/B）；全部在 `bench-round2/` 生成。
> **两轮摆放不同，绝对数字不能直接相减**；本文第一轮的 200³ 数字（2.68 ms 拆壳、596–827 ms 整墙、216–264 ms 门关等）与新一版数字只作量级/机制对照。第一轮结论与文件保持不变，文末只追加了第二轮索引与关键变化。

> 2026-12-21 · 纯 Java 引擎探针（`SealEngine` + `BinaryStarMap`；不启服务端/模组，不碰存档）  
> **场景说明（形状、玩家动作、受影响方块、模组对照与待补表）**：[`SCENARIOS.md`](SCENARIOS.md)。  
> **什么时候省不了/可能更慢**：[`DEGRADATION.md`](DEGRADATION.md)。  
> **最终引擎快照**：`SealEngine.java` SHA256 `8234971C37DD6EC333AA3520C4401F1383AB641ABFA120F38A805A1A6E17E1F7`（mtime 2026-12-21 13:32:20）；对应 `bench/lib/starbeam-engine-1.1-final.jar`（SHA256 `25403D29E1D797F3DED6E4E1E8173F53FC313EEF91A0C6460AC37A8ACA601DCC`，13:39:21 构建）。  
> 数据：[`perf.csv`](perf.csv)（**925 数据行**，全部为最终快照的原始逐次记录；本次全量运行 13:40:29 写完、57.2 s、`failures=0`）；探针与复跑：[`bench/V11Bench.java`](bench/V11Bench.java)、[`bench/run-v11-bench.ps1`](bench/run-v11-bench.ps1)、[`bench/update-v11-bench.ps1`](bench/update-v11-bench.ps1)、[`bench/README.md`](bench/README.md)、[`bench/v11-bench.log`](bench/v11-bench.log)、[`bench/engine-tests.log`](bench/engine-tests.log)。  
> 1.0 参考值来自同机此前运行（[`../root-deletion-analysis/ANALYSIS.md`](../root-deletion-analysis/ANALYSIS.md)、[`../kernel/KEY_FINDINGS.md`](../kernel/KEY_FINDINGS.md)、历史 `EngineBench 200 3` 输出与任务 brief），**是不同时间/不同探针/不同域摆放的参考，不是同条件 A/B**；下文逐项标注。页拓扑几何事实来自 [`PAGE_TOPOLOGY.md`](PAGE_TOPOLOGY.md)（纯几何统计，本轮未改该文件）。

> **本轮相对上一版报告（8A7B 快照）的引擎变化**（engine-core 优化，本报告只反映最终 8234971C 快照的实测）：① `TINY_GROUP_CELLS` 默认 **4096 → 512**（可用 `-Dstarbeam.engine.tinyGroupCells=N` 覆盖）；box10=1000、net4=2808、sphere9=3071、box16=4096、dumbbell=892、pipegrid=558 现在都维护页拓扑 / 走 advanced flood，只有 <512 的群（thinwall 27、box5 125、box8 512→A−1 后 504/511）仍走逐格 fallback。② A+ **纯开门批**新增 fast path（`applyChanges` 里 `purePassableBatch`：用 line min/max 摘要做 O(1) escape 判定，只沿 toggle 旧射线找失封旧 A，不再为整墙恢复构造 7.7M 候选集、不再逐格 `isStarClosed`）；整墙恢复从 6.4–6.8 s 降到 68–104 ms。③ placement/混合批的候选射线用 O(1) line 摘要做 barrierAhead、placement 射线跳过旧 A；整墙分裂从 1.85–2.42 s 降到 0.60–0.83 s。④ 变量域修复（`neighbor()` 做 `map.contains` 检查，替换静态 1024 有界的 offset；Paper 224×320×224 S1 回归已修）。⑤ 多种 O(A) 查询/重建常数明显下降（shell128 基线 355–467→123–151 ms，`boundaryOf` 200³ 293–330→269–270 ms、拆后 1.04 s→0.24–0.26 s，verify/oracle 也更快）。API/计数器未变。

## 0. 结论摘要（先看这里）

1. **200³ 面心拆壳（影子列 198 A）**：稳态 4 次 **1.41–3.60 ms**（另有 rep0 2.68、fresh-engine 6.02 / 17.52；7 次中位 **2.68 ms**），对比 1.0 的 136–167 ms **约低 50–62×（中位）/ 38–118×（稳态 4 次）**；即使 fresh-engine 首拆 17.52 ms 也低 7.8–9.5×。成本仍是 13 页局部 flood：`floodVisitedCells=45,299`（12 个单空腔分量 bulk 展开 + early-stop；13 页 A 合计约 50,490，按几何推算；45,299 仅为整群 7.76M 的 0.58%）、`floodVisitedPages=13`、`floodBulkComponents=12`、`pagesRebuilt=13`、`splits=0`、`fallback=0`。
2. **200³ 真分裂 / 整墙恢复（本轮最大变化）**：整墙分离面（x=100，39,204 barrier 一次 placement 批）**596–827 ms**（warmup 780 ms；原 1.85–2.42 s）；**单格关门**（1 个 barrier，同一 7.72M 真分裂）**216–264 ms**（warmup 222；原 581–786）；**门开 1 格 A+ 桥接两巨群 34–60 ms**（warmup 48；原 121–190）；**整墙恢复 A+39,204 68–104 ms**（warmup 123；原 6,380–6,760 ms，**约 60–100×、中位 ~76× 更快**）。整墙分裂 − 单格关门 ≈ **0.38–0.56 s**（39,204 个 placement toggle 的候选/星闭包扫描）；分裂态上诊断性 `rebuildIndexFromMap` 为 460 ms，即**整墙真分裂 ≈ 1.3–1.8× 一次全量重建**，而整墙 A+ 恢复仅 ≈ 0.19× 重建。真分裂仍是 200³ 唯一的 O(|G|) 大项（~0.09 µs/A；门关 0.031 µs/A）。
3. **常规热路径**：200³ 基线 `rebuildIndexFromMap` 本次 4 次构建 **517–708 ms**（200 段 597.6/598.5/707.7；batch256 独立基线 517.3；中位 653，n=2 measured；**波动大**；上一版 8A7B 快照为 466–469，1.0 参考 747–922 / EngineBench 858 → 本次仍快约 1.1–1.8×）。A+ 补回 198 格 **0.30–1.99 ms**（中位 0.58；1.0 0.2–0.96 → 相当）；单格内部 A−1 **0.12–0.32 ms**（中位 0.20；1.0 0.43–0.51 → **2.2–2.6× 快**）；A+1 **0.02–0.08 ms**（1.0 0.21–0.60 → 7–20× 快）；256 顶面批删除 **20.5–35.5 ms**（中位 28.0；1.0 152–155 → **4.3–7.6× 快**）；256 格 A+ 恢复 **20.1–22.9 ms**（中位 21.5；1.0 20–24 → **持平**）。
4. **shell64 / shell128**：影子删除中位 **0.469 / 0.642 ms** vs 1.0 6.226 / 38.27 → **13.3× / 59.6× 快**（稳态范围：64 0.35–0.82；128 0.48–1.26）；基线 **10.8–12.6 / 123–151 ms** vs 1.0 64.1 / 168.1 → **5.3× / 1.2× 快**；上一版的“shell128 基线回退候选”在本快照消失（上一版 355–467 应为当时运行/GC 噪声或旧实现常数）。补回 0.075 / 0.074 ms（1.0 0.122 / 0.136）；真分裂 25.0 / 131.6 ms；关门 5.75 / 54.1 ms；墙恢复 2.75 / 18.5 ms。
5. **`TINY_GROUP_CELLS` 4096→512 的效果**：box16 影子删除 **0.043–0.145 ms**（原 4.41–8.04，**~85× 快**）、A−1 **0.033–0.061 ms**（原 4.89–6.23）；box10 影子 0.021–0.184、A−1 0.020–0.040；net4 A−1 0.026–0.112（原 0.76–7.49）；sphere9 A−1 0.61–0.89（本次全量运行；E651 子集为 0.08–0.17，见 §9 波动说明）；dumbbell 插回 plug 0.104–0.345 ms 且 `fallback=0`、`vis=1,784`、`bulk=4`、`topo 3/2/1/0`（真正走了 2 分量 MULTI 页的本地分量图）；pipegrid A−1 0.086–0.938 ms，`vis=4`、`complexPages=1`、`topo 1/0/0/1`，整 3×3 截面切断 1.303 ms、`complexPages=4`、`topo 4/0/0/4`。**probed 形状里已无 4k 阈值悬崖**；仅 thinwall（群 27）仍走 tiny fallback（0.06–0.31 ms 量级）。
6. **复杂页路径工作正常**：manifold（A=85,968，1 群，64 页 = 16 单空腔 + 48 个 9 分量 COMPLEX 页）基线 5.3–6.7 ms；单格 A−1（复杂页）0.05–0.31 ms、`vis=4` 即 early-stop、`complexPages=1`、`topo 1/0/0/1`；整 3×3 截面切断强制全群 flood：**15.6–31.3 ms**（首次 rebuilt=64；第二次 rebuilt=1；原 42.7–89.8），`vis=85,959`、`visPages=64`、`bulk=16`、`bulkPages=16`、`complexPages=48`、`topo 64/16/0/48`；恢复 0.11–0.82 ms。`archive_stress`：MULTI 0.11–0.32 ms（`vis=3,148` 首次 / `2,119` 后续、`bulk=2`、4 页），COMPLEX 0.02–0.31 ms（`vis=6`、`complexPages=1`），混合批 2.69 ms（`removedA=16, addedA=1, groups=12`、`fallback=1`、`topo 8/6/1/1`）；全部 oracle 一致。
7. **A+ 快路径成立且已足够快**：所有 A+（补壳、256 批恢复、门开、整墙恢复、增量建房的每一批）都是 `floodRuns=0, pagesRebuilt=0, splits=0`。增量建房（全 PASSABLE → 壳 barrier，每批 64 个）：32³ 共 103 批 **p50 0.456 / p95 1.426 ms**、合计 65.4 ms；64³ 共 373 批 **p50 0.484 / p95 2.769 ms**、合计 330.1 ms（原 134.6 / 744.1 ms）；`removedA=0, pagesRebuilt=0`，A+ 后 `topoBuilt=0, dirty=0`（从未构建的页保持 UNBUILT），首次拆壳才建 3/5 页。
8. **B 延迟**：`applyChanges` 不扫 B；拆壳后 `bDirtyGroups=1`，首次 `isOpen` **0.894 ms**（之后 1 µs 缓存）；`boundaryOf` 基线 **269.4 / 269.9 ms**、拆壳后 **260.2 / 242.2 ms**（1.0 参考 608–612 ms → **约 2.3–2.5× 快**；上一版的 1.04 s 首调尖刺本次未出现）；shell64 9.4–11.6 ms、shell128 57–74 ms。诊断性 `boundaryOf` 仍比一次影子拆壳慢 ~90–100×。
9. **正确性**：**94 个 check 行全部 `verifyOk=true`；其中 82 个 `oraclePartition == currentPartition`（12 个中间状态 `oracle=skipped`，仍 verify+size）；94/94 组大小与期望一致；无 `CHECK_FAIL`**。同一源码状态 `mvn -o -pl starbeam-engine -am test`：**93 tests, 0 failures, 0 errors**（`SealEngineFloodTest` 14 个含 200³ smoke；`VariableDomainTest` 4 个含 224×320×224 回归；`bench/engine-tests.log`，13:42:37 BUILD SUCCESS）。engine-core 报告全仓 `mvn -o -q test` 绿（engine 93 + Paper 21）。

---

## 1. 方法与环境

### 1.1 探针做什么

`bench/V11Bench.java`（package `dev.starbeam.engine`，只用 public API + `statsLine()`；`TINY_GROUP_CELLS` 通过反射读取，fallback 期望随引擎阈值自动调整）在单个 JVM 内顺序执行 16 个 section；每个场景：

- **构造**：用 `BinaryStarMap` 直接建 A 形状（`resetAllPassable`+壳 barrier 得房间；或 `aShape(predicate)`：`resetAllBarrier` 后把谓词内 cell 设 PASSABLE、其余 BARRIER，保证每格 star-closed），再 `new SealEngine(map)`。
- **基线**：计时 `e.rebuildIndexFromMap()`；`map_fill` 单独计时、不计入 build。
- **编辑**：`System.nanoTime()` 只包住 `e.applyChanges(List<EngineChange>)`；同时记录 `BatchResult` 全部计数器与 `statsLine()` 的 `topo[...]` 计数；A+ 批次额外断言 `removedA=0 / floodRuns=0 / pagesRebuilt=0` 等。
- **查询**：`isOpen`（冷/缓存）、`boundaryOf`（基线、拆壳后 repeat）、`verify()`、`currentPartition()`、`oraclePartition()` 单独计时，不混入编辑时间。
- **热态**：基线/拆补/编辑 3–4 次 warmup 或稳态循环；`warmup=true` 行不计入汇总。真分裂/整墙恢复：1 次 warmup 周期 + 1–2 次 measured 周期（200³ 2 次，shell64 2 次，shell128 1 次，box32 2 次）。小形状 3 次基线 + 3 次编辑。
- **检查**：`verify()` 检查 A 索引/成员表/组内连通/无跨组相邻/死组残留；`oraclePartition()` 对当前 A 做独立 BFS + 规范编码，与 `currentPartition()` 逐元素比较；`groupSizes` 升序与期望数组比较。失败会写 `CHECK_FAIL` 并让探针非 0 退出——本次 `failures=0`。
- **内存-ish**：每个形状基线后 `System.gc()`，记录 `Runtime.totalMemory()-freeMemory()`（`heapUsedMB`），仅作数量级参考，不是 footprint。

场景说明见 [`bench/README.md`](bench/README.md) 与 `perf.csv` 的 `section/scenario/op`。

### 1.2 运行环境与快照

| 项 | 值 |
|---|---|
| 时间 | 2026-12-21；最终全量运行写完 `perf.csv` 于 **13:40:29**（+08:00），耗时 **57.2 s**（925 数据行，0 failures）；同日 13:39:21 打包 engine jar、13:42:37 engine 测试 BUILD SUCCESS |
| 机器 | Windows 11 10.0 amd64；16 逻辑 CPU（共享机器；全量运行前后 engine-core 的测试/打包均已完成，运行窗口内未并发其他重 JVM） |
| JVM | OpenJDK 64-Bit Server VM 21.0.4+7-LTS（Azul Zulu 21.0.4） |
| JVM 参数 | `java -Xmx3G -XX:+UseSerialGC -cp "bench/out;<engine>;<core>" dev.starbeam.engine.V11Bench --out perf.csv --sections all` |
| GC | SerialGC：Copy + MarkSweepCompact（`max_heap_mb=2969`，`cpus=16`） |
| Engine 快照 | `bench/lib/starbeam-engine-1.1-final.jar`，SHA256 `25403D29E1D797F3DED6E4E1E8173F53FC313EEF91A0C6460AC37A8ACA601DCC`（190,796 bytes，13:39:21 构建；`SealEngine.class` 与 `target/classes` 哈希一致）；来源 `starbeam-engine/target/starbeam-engine-1.1.jar`（**1.1 的产物名是 `-1.1.jar`，不是旧的 `-1.0.jar`**） |
| 源码 | `starbeam-engine/src/main/java/dev/starbeam/engine/SealEngine.java`，mtime 13:32:20，SHA256 `8234971C37DD6EC333AA3520C4401F1383AB641ABFA120F38A805A1A6E17E1F7`；全量运行结束后复核仍为 `8234971C…`（运行期间未再改） |
| Core 快照 | `bench/lib/starbeam-core-1.1-final.jar`，SHA256 `562A6CBDD0BE8A39B96F531A645B0609C912F0B8CFA82FFF29EBE05F3D669145`（13:06:40） |
| 阈值/常量 | `TINY_GROUP_CELLS_DEFAULT = 512`（`Integer.getInteger("starbeam.engine.tinyGroupCells", 512)`）；`MAX_MULTI_COMPONENTS = 8` |
| 引擎单测 | 13:42:37 `mvn -o -pl starbeam-engine -am test`：**Tests run: 93, Failures: 0, Errors: 0, Skipped: 0**（FloodTest 14、VariableDomainTest 4 等；`bench/engine-tests.log`）。engine-core 报告全仓 `mvn -o -q test` 绿（engine 93、Paper 21） |

> **快照历史（只保留最终结果）**：12:49 首快照（`AEB005…`）→ 13:03 旧 jar（`00871D…`/`8A7B…`，上一版报告的数字）→ 13:24 E651（含变量域 AIOOBE，未用于最终数据）→ **13:32 最终 `8234971C…`**（变量域修复、TINY=512、A+ fast path 等；最终 `perf.csv` 只对应它）。`bench/lib` 中只有 final 两个 jar；`perf.csv` 的 925 行全部来自 8234971C。

### 1.3 规模与形状对照

200³ 用默认 **1024³** 域、壳放在 base 0（与 `EngineTestSupport.roomMap(200,0)`、`SealEngineFloodTest` 一致；**不是** 1.0 `EngineBench` 的居中 412 摆放）。其余形状用 `BinaryStarMap(sx,sy,sz)` 紧凑域，页尺寸与 `PAGE_TOPOLOGY.md` 的页数对齐：

| shape | 域/摆放 | A | 群（初始） | 页数（非空） | 备注（TINY=512 下） |
|---|---|---:|---:|---:|---|
| shell200 | 1024³, base 0 | 7,762,392 | 1 | 2,197 | 与 1.0 EngineBench A 相同 |
| shell64 | 80³, base 8 | 238,328 | 1 | 125 | 27 full + 98 partial |
| shell128 | 144³, base 8 | 2,000,376 | 1 | 729 | 343 full + 386 partial |
| box32 | 48³, base 0, 外壳 34 | 32,768 | 1 | 27 | 1 full + 26 partial |
| box10 | 16³, base 0, 外壳 12 | 1,000 | 1 | 1 | **新增**；1 页；1.0 基线 0.45 ms |
| box16 | 32³, base 0, 外壳 18 | 4,096 | 1 | 8 | 现在 4,080/4,095 都 ≥512 → advanced |
| net4 | 48×16×48 | 2,808 | 1 | 9 | 2,807 ≥512 → advanced |
| dumbbell | 48×16×32 | 1,784 | 2×892 | 3（1 个 2 分量 MULTI 页） | plug 9 格；892 ≥512 → MULTI 页被 advanced 走到 |
| sphere9 | 32³ | 3,071 | 1 | 8 | 3,070 ≥512 → advanced |
| pipegrid | 64³ | 80,352 | 144×558 | 64（每页 9 分量 COMPLEX） | z=0/63 barrier 帽；558 ≥512 → 页拓扑/COMPLEX 页被走到 |
| manifold | 64³ | 85,968 | 1 | 64 = 16 单空腔 + 48 COMPLEX | 3×3 管 + z=40..42 头板 |
| thinwall | 48³, base 8 | 13,824 | 512×27 | 27（局部 8/64 分量几何） | 27 <512 → 仍 tiny fallback，拓扑不建 |
| archive_stress | 1024³ | 11,474 | 11 | 惰性：5 已建（3 single+1 multi+1 complex） | Room A/B/C + 8 singleton；Room C 27 <512 fallback |

> 合成形状（pipegrid/manifold/thinwall）不是官方 17 几何，也不是合法密封房间。pipegrid 的 A=80,352 与 `PAGE_TOPOLOGY.md` 的 82,944 差在 z=0/63 两层的 barrier 帽；群数与每页 9 分量结构相同。box10 的域/外壳与 `PAGE_TOPOLOGY.md` 的 box10 一致（A=1,000，1 页）。

---

## 2. 200³ 外壳房：核心结果

所有 200³ 行的 `shape=shell200@1024^3(base0)`。时间为单次 `applyChanges`（或对应调用）的 wall-clock，`warmup=false`（另有说明除外）；原始逐次值在 `perf.csv` 过滤 `section=200_shell` / `batch256`。

### 2.1 与 1.0 参考对照（总表）

| 操作 | 1.0 参考（ms） | 1.1 实测（ms，8234971C） | n | 1.1 关键计数器 | 判读 |
|---|---:|---:|---:|---|---|
| 基线 `rebuildIndexFromMap`（7,762,392 A） | 747–922；EngineBench 858（kernel 747.3） | **598.5 / 707.7**（中位 653.1；同 run 另有 597.6 warmup、517.3 独立构建） | 2 | A=7,762,392；groups=1；topo built=0；heap-ish 179 MB | 仍快于 1.0（~1.1–1.8×），但**本次波动大**；上一版 8A7B 为 466–469 |
| 面心拆壳 `passable(0,100,100)` → 丢 198 A | 136–167（EngineBench 146–167；kernel 中位 135.6；root-cover 137.4–142.4） | **1.41–3.60**（稳态 4 次；中位 2.68 含全部 7 次；fresh 6.02 / 17.52） | 7 | rem=198；splits=0；floodRuns=1；visCells=45,299；visPages=13；bulk=12；bulkPages=12；rebuilt=13；fallback=0；topo 13/13/0/0；bDirty=1 | **约 50–62× 快（中位）**；稳态 38–118×；fresh 首拆仍低 7.8–9.5× |
| 补回面心 `barrier(0,100,100)` → A+198 | 0.2–0.96（EngineBench 0.74–0.96；kernel 中位 0.206） | **0.304–1.987**（中位 0.577） | 7 | addedA=198；merges=1；floodRuns=0；pagesRebuilt=0；groups=1；bDirty=2；dirty=13 | 与 1.0 相当（中位 0.58） |
| 单格内部 A−1 `barrier(100,100,100)` | 0.43–0.51（EngineBench 0.433–0.512） | **0.120–0.324**（中位 0.199） | 3 | rem=1；splits=0；floodRuns=1；visCells=0；visPages=1；rebuilt=1；fallback=0 | **约 2.2–2.6× 快** |
| 单格内部 A+1 `passable(100,100,100)` | 0.21–0.60 | **0.020–0.080**（中位 0.030） | 3 | addedA=1；merges=1；floodRuns=0；rebuilt=0 | 7–20× 快 |
| 256 顶面壳格批删除（=batch_wall K=256 remove） | 152–155 | **20.50–35.53**（中位 28.0；warmup 30.49） | 2 | removedA=50,688；splits=0；visCells=56,085（首测 56,899）；visPages=52；bulk=26；bulkPages=26；rebuilt=52；topo 52/52/0/0 | **4.3–7.6× 快** |
| 256 顶面格批恢复（A+50,688） | 20–24 | **20.10–22.89**（中位 21.49；warmup 42.68） | 2 | addedA=50,688；merges=1；floodRuns=0；rebuilt=0；groups=1 | **持平**（1.0 20–24） |
| 真分裂：整墙 39,204 barrier 一次批 | 未实测（`ANALYSIS.md` 明确） | **596.36 / 826.97**（中位 711.66；warmup 780.42） | 2 | rem=39,204；splits=1；groups=2（3,841,992 / 3,881,196）；visCells=7,723,188；visPages=2,197；bulk=2,366；bulkPages=2,028；rebuilt=169（warmup 2,197）；topo 2197/2028/169/0 | 首次实测；**≈ 1.3–1.8× 诊断重建（460 ms）** |
| 真分裂：关门 1 格 A−1（同一 7.72M 群） | 未实测 | **215.92 / 264.19**（中位 240.06；warmup 222.19） | 2 | rem=1；splits=1；groups=2；visCells=7,723,188；visPages=2,197；bulk=2,366；bulkPages=2,028；rebuilt=1（rep1=2,197） | 纯 flood+重标主导；≈ 0.031 µs/A |
| 门开：1 格 A+ 桥接两巨群 | 未实测 | **33.67 / 60.15**（中位 46.91；warmup 47.59） | 2 | addedA=1；merges=2；groups=1；floodRuns=0；rebuilt=0 | 合并 2×~3.9M 群的代价 |
| 整墙恢复：A+39,204 合并两巨群 | 未实测 | **68.04 / 103.86**（中位 85.95；warmup 122.82） | 2 | addedA=39,204；merges=2；groups=1；floodRuns=0；rebuilt=0；dirty=169 | **原 6.4–6.8 s → 68–104 ms（~60–100×）** |
| `boundaryOf`（全群 B） | 608–612 @7.76M | 基线 269.4 / 269.9；拆壳后 **260.2 / 242.2** | 1/1 | 基线 size=235,224（barrier 235,224）；拆后 size=235,420（barrier 235,222，passable 198） | **约 2.3–2.5× 快**；拆后尖刺消失 |
| `isOpen`（缓存/首调） | 未单列 | 基线 0.054 / 0.003；拆后 **0.894** / 0.001 | 1/1 | 基线 `open=false, cached=true`；拆后 `open=true, cached=true` | 懒判定 0.89 ms 一次性 |
| 诊断：分裂态上 `rebuildIndexFromMap` | — | **460.06**（单次，计时前 `System.gc()`；紧跟两次 oracle） | 1 | A=7,723,188；groups=2；topo built=0 | 仅诊断；整墙分裂 ≈ 1.3–1.8× 它；墙恢复 ≈ 0.19× |

基线注：200 段 3 次构建 = 597.6（warmup rep0）、598.5、707.7 ms；batch256 段的独立基线 517.3 ms（warmup）。同 run 4 次构建 517.3–707.7 ms，差异主要来自 GC/堆状态（`-Xmx3G`，SerialGC；heap-ish 179 MB）。上一版 8A7B 为 466–469 ms（n=2）。**建议 engine-core 在干净进程单独复测 200³ 基线**，本报告只如实给范围并注明波动。

拆壳 7 次逐值（ms，按 CSV 顺序）：`17.521`（fresh rep1）、`6.017`（fresh rep2）、`2.679`（rep0，基线 verify/oracle/boundary 之后）、`1.875`、`3.596`、`2.634`、`1.412`（4 轮稳态循环）。补回 7 次：`1.987 / 0.392 / 0.393 / 0.304 / 0.651 / 0.640 / 0.577` ms。

### 2.2 读法：影子列删除为什么快了 ~20–60×

- 1.0 的 136–167 ms 是 `tryFastReconnect`（R0 连通性 → detach → 选根 → 整群 7.76M 重定向），与编辑格数无关，~17–26 ns/A。1.1 只在**受影响的 13 个页**（x 页 0..12，y/z 页 6）上做页拓扑 flood：12 个局部单空腔分量被整块展开（`bulk=12`、`bulkPages=12`），union-find 在全部 seed 连通后 early-stop，因此在最后一个分量展开中途就停了——实际 `floodVisitedCells=45,299`，而 13 页 A 合计约为 50,490（11 个满页 ×4,080 + 边界页 3,825 + 1,785，按几何推算）；无论哪个口径都远小于整群 7.76M。
- 修复（A+198）不再构造候选集：`floodRuns=0, pagesRebuilt=0, merges=1`；只把 13 页标 dirty（`dirtyTopology=13`），留给下一次需要它们的 flood 重建——这也解释了单格内部 A−1 会重建 1 个 dirty 页（`pagesRebuilt=1`，0.12–0.32 ms）。
- 256 顶面批删除：52 页重建（x 页 3..4 × z 页 3..4 × y 页 0..12），26 个 bulk 分量（26 个页各 1 个；另 26 页为含洞/边界的局部处理），visCells=56,085（首测 56,899）；20.5–35.5 ms 对比 1.0 152–155 ms。
- 256 批恢复（A+50,688）：`purePassableBatch` fast path 直接走旧射线+escape 判定，20.1–22.9 ms（1.0 20–24，持平）；`pagesRebuilt=0, floodRuns=0, merges=1`。

### 2.3 真分裂 / 门 / 整墙恢复的时间拆解（关键）

| 步骤（200³，1 群 7,762,392 A） | 操作规模 | 实测（ms，warmup 除外） | 关键计数 | 解读 |
|---|---|---:|---|---|
| 整墙分裂 `true_split_wall` | 39,204 barrier 一次批（x=100 平面） | 826.97 / 596.36（中位 711.66；warmup 780.42） | split=1；vis=7,723,188；visPages=2,197；bulk=2,366（2,028 单页 + 169 MULTI×2）；rebuilt=169（warmup 2,197）；topo 2197/2028/169/0 | 全群 2 分量；169 个被墙穿过的页为 MULTI，2,028 单空腔页 bulk |
| 关门 `door_close_split` | 1 barrier | 264.19（rebuilt=2,197）/ 215.92（rebuilt=1）；warmup 222.19 | split=1；vis=7,723,188；visPages=2,197；bulk=2,366；bulkPages=2,028 | 纯“单格 A−1 真分裂” ≈ 0.031 µs/visited cell |
| 整墙分裂 − 关门 | — | **~0.38–0.56 s** | 同 flood 结果（vis 完全相同） | 39,204 toggles 的 placement 候选扫描/星闭包检查/批处理成本 |
| 墙恢复 `wall_restore_merge` | 39,204 A 一次批（PASSABLE） | 103.86 / 68.04（中位 85.95；warmup 122.82） | add=39,204；merges=2；floodRuns=0；rebuilt=0；dirty=169 | `purePassableBatch` fast path；≈ 0.011 µs/全群 A（换算 2.19 µs/墙 cell）；约为门开 merge 的 1.8×（86 vs 47 ms） |
| 门开 `door_open_merge` | 1 A 一格门 | 60.15 / 33.67（中位 46.91；warmup 47.59） | add=1；merges=2；floodRuns=0；rebuilt=0 | 两巨群合并本身 ≈ 0.034–0.060 s（搬 ~3.9M 成员 + 重索引） |
| 墙恢复 − 门开 | — | **~0.03–0.07 s** | 无 flood、无页重建 | 39,204 个 passable toggles 的额外成本已很小（fast path 生效） |
| 诊断：分裂态 `rebuildIndexFromMap` | 7.72M A（2 群） | 460.06 | groups=2；topo built=0 | 单次诊断（同 JVM 两次 oracle 后；计时前 GC）。真分裂（0.60–0.83 s）≈ 1.3–1.8× 它；墙恢复 86 ms ≈ 0.19× |

**缩放（同一套协议，见 §3）**：

| shape | A（分裂后） | 整墙分裂中位（ms） | µs/幸存 A | 关门单格真分裂中位（ms） | µs/幸存 A | 墙恢复 A+ 中位（ms） | µs/全群 A（= µs/墙 cell） | 门开 1 格合并中位（ms） |
|---|---:|---:|---:|---:|---:|---:|---:|---:|
| shell64 | 234,484 | 24.99 | 0.107 | 5.75 | 0.0245 | 2.75 | 0.0117（0.716） | 0.891 |
| shell128 | 1,984,500 | 131.56 | 0.066 | 54.12 | 0.0273 | 18.50 | 0.0093（1.165） | 7.202 |
| shell200 | 7,723,188 | 711.66 | 0.092 | 240.06 | 0.0311 | 85.95 | 0.0111（2.192） | 46.910 |

- 整墙分裂 ≈ **0.07–0.11 µs/幸存 A**（含 flood + 重建 + 39k placement 候选）；关门单格 ≈ **0.025–0.031 µs/A**（纯全群 flood+重标）；墙恢复 ≈ **0.009–0.012 µs/全群 A**（换算 0.72/1.17/2.19 µs 每个被恢复的墙 cell：3,844/15,876/39,204 个 toggle，每个 toggle 的旧射线 walk 长度 O(side)，总耗时随房间规模近似线性）；1 格门合并 ≈ **0.007–0.012 µs/被搬 A**。
- 与基线重建比：200³ 基线本次 0.067–0.091 µs/A（517–708 ms / 7.76M）；**整墙真分裂 ≈ 1.0–1.6× 一次全量重建**（诊断重建 460 ms 的 1.3–1.8×），墙恢复 ≈ 0.12–0.20× 重建。也就是说 A+ 已不是问题，**真分裂的 O(|G|) 重标/flood 是 200³ 仅剩的大项**（§8.1）。

---

## 3. shell64 / shell128（含缩放）

表内为 `warmup=false` 的 n / 中位 / 范围（ms）。1.0 参考：`toggle_1` remove 中位 shell64 **6.226**、shell128 **38.27**；restore 中位 0.122 / 0.136；`RootCoverProbe` 根覆盖 shell64 4.82–21.31、shell128 31.79–33.50、shell200 137.41–142.41（3 轮）；基线 kernel 64.1 / 168.1 / 747.3。

| 操作 | shell64（A=238,328，125 页） | shell128（A=2,000,376，729 页） | 1.0 参考 |
|---|---:|---:|---|
| 基线 build（首跑 / 范围） | 12.58 首跑；**10.80–12.39**（中位 11.60） | 123.09 首跑；**126.59–150.78**（中位 138.69） | 64.1 / 168.1 |
| 影子拆壳（去掉 62 / 126 A） | **0.348–0.822**（中位 0.469；7 次） | **0.484–1.264**（中位 0.642；6 次） | 6.226 / 38.27 |
| 补回（A+62 / A+126） | 0.040–0.305（中位 0.075） | 0.043–0.124（中位 0.074） | 0.122 / 0.136 |
| 内部 A−1（中心） | 0.047–0.106（中位 0.103） | 0.056–0.124（中位 0.056） | 未单列 |
| 内部 A+1 | 0.009–0.049（中位 0.019） | 0.003–0.032（中位 0.029） | 未单列 |
| 拆壳计数 | rem=62；vis=10,626；visPages=5；bulk=4；rebuilt=5；splits=0；fallback=0 | rem=126；vis=26,946；visPages=9；bulk=8；rebuilt=9；splits=0；fallback=0 | — |
| 整墙真分裂（62²/126² barrier） | **24.38–25.59**（中位 24.99；warmup 28.88 rebuilt=125）；vis=234,484；bulk=150（100 单页+25 MULTI×2）；topo 125/100/25/0 | **131.56**（warmup 220.21 rebuilt=729）；vis=1,984,500；bulk=810（648 单页+81×2）；topo 729/648/81/0 | 未测 |
| 关门单格真分裂 | 5.07–6.43（中位 5.75） | 54.12（warmup 63.80） | 未测 |
| 1 格门开合并 | 0.887–0.894（中位 0.891） | 7.202（warmup 13.69） | 未测 |
| 整墙恢复 A+ | 2.39–3.11（中位 2.75；warmup 3.86） | 18.50（warmup 15.63） | 未测 |
| `boundaryOf`（基线 / 拆后） | 10.03–11.58 / 9.45–9.62 | 67.54–73.73 / 56.96–61.91 | 未单列 |
| `isOpen` 拆后首调 / 缓存 | 0.088 / <0.001 | 0.239 / <0.001 | 未单列 |
| heap-ish（基线后 GC） | 13 MB | 50 MB | — |

判读：

- 影子拆壳相对 1.0 的 6.226 / 38.27 ms：**13.3× / 59.6× 快**（按中位）；范围上 shell64 7.6–17.9×、shell128 30.3–79.1×。shadow break 不随 |G| 线性（200³ 的 A 比 shell128 大 3.9×，时间只大 ~4×；都是 O(页数×页内分量) 的局部 flood，vis 10,626 / 26,946 / 45,299）。
- **基线**：shell64 10.8–12.6 ms（1.0 64.1 → 5.3× 快）；shell128 123–151 ms（1.0 168.1 → 1.2× 快）——上一版 8A7B 的 355–467 ms 回退候选在本快照已消失（同机同 harness，最终 8234971C 的 O(A) 查询/重建常数更低）；不再列为回退点。
- 200³ 相对 shell128 的 shadow break 仍只慢 ~4×（2.68 vs 0.64 ms），而 A 大 3.9×，体现“局部 flood 不随整群线性”。
- heap-ish：shell64 13 MB vs shell128 50 MB；200³ 179 MB；不是 footprint。

---

## 4. 规则/不规则形状、混合批与复杂页

全部 `warmup=false`；每个形状基线 `verify + oracle` 通过（§7）。

### 4.1 小型规则/不规则形状（TINY=512）

| shape（A / 群） | 基线 build（ms） | 基线 1.0 参考 | 编辑（ms） | 关键计数 / 判读 |
|---|---:|---:|---|---|
| box32（32,768 / 1，27 页） | 2.45–4.04（首跑 4.77） | 2.97 | 影子拆壳 0.100–0.249（中位 0.158）；A−1 0.033–0.051；A+1 0.002–0.024；整墙分裂 3.36–4.94（warmup 7.90）；关门 1.58–2.06；门开 0.66–0.73；墙恢复 1.37–1.55 | 拆壳 rem=32；vis=4,493；visPages=3；bulk=2；rebuilt=3；topo 3/3/0/0；分裂 vis=31,744；bulk=36（18 单页+9 MULTI×2）；topo 27/18/9/0；fallback=0 |
| box10（1,000 / 1，1 页） | 0.063–0.085（首跑 0.120） | 0.45 | 影子拆壳 0.021–0.184（中位 0.039）；A−1 0.020–0.040（中位 0.022）；A+1 0.008–0.036（中位 0.012）；补回 0.011–0.061 | rem=10；splits=0；groups=1；**fallback=0**；vis=0（seed 同局部 comp early-stop）；visPages=1；bulk=0；rebuilt=1；topo 1/1/0/0；A−1 同（rem=1：999 ≥512 → advanced） |
| box16（4,096 / 1，8 页） | 0.217–0.306（首跑 0.265） | 1.73 | 影子拆壳 **0.043–0.145**（中位 0.073）；A−1 **0.033–0.061**（中位 0.035）；A+1 0.004–0.012；补回 0.012–0.051 | rem=16 → 4,080；**fallback=0**；vis=561；visPages=2；bulk=1；bulkPages=1；rebuilt=2；topo 2/2/0/0；A−1：rem=1 → 4,095，vis=0，visPages=1，rebuilt=1，topo 1/1/0/0 |
| net4（2,808 / 1，9 页） | 0.416–0.613（首跑 0.483） | 1.67 | 走廊 A−1 0.026–0.112（中位 0.055）；A+1 0.008–0.184（中位 0.040） | 2,807 ≥512 → **fallback=0**；vis=0；visPages=1；rebuilt=1；topo 1/1/0/0；splits=0；groups=1 |
| dumbbell（1,784 / 2×892，1 个 MULTI 页） | 0.557–0.604（首跑 2.73） | `dumbbell_plug` 20 轮合计 6.06 ms（约 0.15 ms/编辑） | 拔 plug（A+9）0.017–0.092（中位 0.033）；插回（A−9）0.104–0.345（中位 0.118） | 拔 plug：add=9、merges=2、groups 2→1、floodRuns=0、rebuilt=0；插回：rem=9、splits=1、groups 1→2（892/892）、**fallback=0**、floodRuns=1、**vis=1,784**、visPages=3、**bulk=4、bulkPages=2**、complexPages=0、rebuilt=3（首次）/1、topo **3/2/1/0** → 2 分量 MULTI 页经本地分量图被真正遍历 |
| sphere9（3,071 / 1，8 页） | 1.066–1.367（首跑 2.52） | —（1.0 未列出） | 球心 A−1 0.612–0.889（中位 0.633）；A+1 0.059–0.123 | 3,070 ≥512 → **fallback=0**；vis=0；visPages=1；rebuilt=1；topo 1/1/0/0；splits=0；groups=1（本次全量运行偏慢，见 §9 波动；E651 子集 0.077–0.171） |
| pipegrid（80,352 / 144×558，64 页） | 9.57–12.67（首跑 12.23） | —（1.0 未列出） | A−1 0.086–0.938（中位 0.227）；A+1 0.029–0.076；整 3×3 截面切断 **1.303**；恢复 0.047 | 558 ≥512 → 页拓扑维护；A−1：rem=1、splits=0、groups=144、**fallback=0**、**vis=4**、visPages=1、**complexPages=1**、rebuilt=1、**topo 1/0/0/1**；截面切断：rem=9、splits=1、groups 144→145（36/513 + 143×558）、**vis=549、visPages=4、complexPages=4、rebuilt=4、topo 4/0/0/4**、fallback=0；恢复：add=9、merges=2、floodRuns=0、rebuilt=0、topo 3/0/0/3、dirty=1 |
| thinwall（13,824 / 512×27，27 页） | 1.916–2.353（首跑 4.30） | —（1.0 未列出） | 单格 A−1 0.059–0.305（中位 0.139）；A+1 0.010–0.037；5 房间混合批 0.181；恢复 0.030 | 27 <512 → 仍 tiny fallback：A−1 rem=1、vis=26、visPages=1、**fallback=1**、rebuilt/ topo 不建；5 房间批：rem=5、fallback=5、vis=130、visPages=5、groups=512、rebuilt=0；恢复 add=5、merges=5、floodRuns=0 |

**阈值 512 的效果**：box10（1,000）、box16（4,096→4,080/4,095）、net4（2,807）、sphere9（3,070）、dumbbell（892）、pipegrid（557/549）全部从逐格 `floodPlain` 切换为页拓扑/advanced flood，实测回落 1–2 个数量级（如 box16 影子 4.4–8.0 → 0.04–0.15 ms；A−1 4.9–6.2 → 0.03–0.06 ms；net4 A−1 0.76–7.49 → 0.03–0.11 ms；pipegrid 截面切断从 tiny fallback 0.17 ms 变为 COMPLEX 页 flood 1.30 ms，但这是**正确走页图**的代价，仍远小于整群逐格）。仍走逐格 fallback 的只有 <512 的小群：thinwall 27（0.06–0.31 ms，vis 26）、Room C 27、`box8`（512→A−1 后 504/511；**未在本 probe 中，engine-core 注释指出仍 fallback**）与 `box5`（125）。在这些规模下逐格 BFS 本身很小（26 个 cell 量级），不再构成 box16 那种 4k 群的悬崖。注意：**`box8` 的 512 边界（A=512→A−1 后 511）未实测**，如在意可加测。

> 说明：`PAGE_TOPOLOGY.md` 的 `dumbbell` 有 1 个 `multi_2_8` 页（611 A）；TINY=512 下该 MULTI 页现在真正被 advanced flood 走到（`vis=1,784`、`bulk=4`、`topo 3/2/1/0`）。MULTI 路径另由 `archive_stress` Room A 页 (0,0,0) 覆盖；COMPLEX 路径由 pipegrid（64 页全 COMPLEX）、manifold（48 COMPLEX）与 archive_stress（页 (1,1,1)）覆盖。

### 4.2 archive_stress：MULTI / COMPLEX / 混合批（1024³，11 群，A=11,474）

基线 build 4.60–11.90 ms（首跑 3.46；波动大）；11 群 sizes = `1×8, 27, 5607, 5832`；基线 check 通过。页拓扑惰性构建；`settleTopology` 后 `topoBuilt=5`（3 single + 1 multi + 1 complex）。

| 操作（n=3，除混合批 n=1） | 时间（ms） | 关键计数（最终快照） | 说明 |
|---|---:|---|---|
| MULTI 页：同批 `barrier(3,3,3)` + `barrier(12,3,3)` | 0.113 / 0.239 / 0.320（中位 0.239） | rem=2；splits=0；groups=11；floodRuns=1；**vis=3,148（首次；后续 2,119）**；visPages=4；**bulk=2**；bulkPages=0；complexPages=0；rebuilt=4（首次）/1；topo 4/3/1/0 | 两个 seed 落在墙 x=8 两侧的不同局部 comp → 必须走本地分量图（经其它页绕行连通）；不是 early-stop |
| MULTI 恢复 `passable(3,3,3)+passable(12,3,3)` | 0.019–0.071（中位 0.037） | add=2；merges=2；floodRuns=0；rebuilt=0；groups=11；dirty=1；topo 3/3/0/0 | A+ 只使 MULTI 页 dirty；下次 flood 重建它 |
| COMPLEX 页 `barrier(17,17,17)` | 0.022 / 0.050 / 0.313（中位 0.050） | rem=1；splits=0；groups=11；floodRuns=1；**vis=6**；visPages=1；**complexPages=1**；bulk=0；rebuilt=1；topo 4/3/0/1（首次；之后 5/3/1/1） | 复杂页无本地分量节点 → 每格遍历；seed 很快在同一局部区域连通（vis=6），未扩散到 Room B/8 singletons |
| COMPLEX 恢复 `passable(17,17,17)` | 0.007–0.028（中位 0.007） | add=1；merges=1；floodRuns=0；rebuilt=0；dirty=1 | |
| `settleTopology`（在 multipage+complex 各一次后） | 0.104 | rebuiltDirtyPages=1；topo **5/3/1/1**；dirty=0 | 惰性构建：3 single + 1 multi（页 (0,0,0)）+ 1 complex（页 (1,1,1)） |
| 混合批（1 次，warmup 在另一 fresh 引擎） | 2.692 | rem=16；add=1；splits=0；groups=12；floodRuns=3；vis=3,463；visPages=10；bulk=3；bulkPages=1；complexPages=2；rebuilt=5；fallback=1；bDirty=4；topo 8/6/1/1；sizes `1×9, 26, 5598, 5826` | 最终 verify+oracle 通过（warmup 1.160 ms：rem=16、add=1、groups=12、vis=3,475、rebuilt=8，同结果） |

### 4.3 混合批的语义细节（实测，未随引擎变更）

批（12 个 change，全部生效）：`passable(0,5,5)`（Room A 壳洞，墙 x=8 截断影子 → x=1..7，7 A 失封）；`barrier(12,3,3)`；`barrier(17,17,17)`（复杂页）；`passable(24,30,30)`（Room B 壳洞）；`barrier(49,49,49)`（Room C）；`barrier(30,30,30)`（Room B 内部）；新 1 格密封房中心 (70,70,70) 的 6 个邻居 barrier（中心保持 PASSABLE）。

结果 **removedA=16、addedA=1**（不是朴素相加的 29/1）：同一批里 `barrier(30,30,30)` 在 post-toggle 状态先落在 Room B 的影子里，并把 `passable(24,30,30)` 本应产生的 x=31..42 影子截断 → Room B 只丢 x=25..29（5）+ (30,30,30)（1）；Room A 丢 7+1+1；Room C 丢 1；合计 16。新中心 (70,70,70) 成为 A（6 邻 barrier）→ addedA=1。最终 12 群：Room A 5,598；Room B 5,826；Room C 26；8 个 singleton；新 1。`verify` 与 `oraclePartition` 完全一致，验证了“混合批在 post-toggle A 状态上处理”的语义。

### 4.4 manifold：复杂页 + 大群的合成压力形状（64³，A=85,968，1 群）

| 操作 | 时间（ms） | 关键计数 |
|---|---:|---|
| 基线 build（3 次，首跑 5.06） | 5.31–6.69（中位 6.00） | A=85,968；groups=1；topo built=0（惰性） |
| 单格 A−1（复杂页 (0,0,0) 内） | 0.051 / 0.217 / 0.314（中位 0.217） | rem=1；splits=0；groups=1；fallback=0；**vis=4**；visPages=1；**complexPages=1**；bulk=0；rebuilt=1；topo 1/0/0/1 |
| 单格 A+1 | 0.006–0.032（中位 0.017） | add=1；merges=1；floodRuns=0；rebuilt=0 |
| 整 3×3 截面切断（强制全群 flood） | 31.27（首次，rebuilt=64）/ 15.63（第二次，rebuilt=1）；中位 23.45 | rem=9；splits=1；groups=2（36 / 85,923）；fallback=0；**vis=85,959**；visPages=64；bulk=16；bulkPages=16；**complexPages=48**；rebuilt=64 / 1；topo **64/16/0/48** |
| 截面恢复 A+9 | 0.824 / 0.112（中位 0.468） | add=9；merges=2（9 格桥接 stub+main）；floodRuns=0；rebuilt=0；groups=1；A=85,968；dirty=1；topo 63/16/0/47 |

- 真正用大群走到复杂页路径：基线 64 页中 48 页每页 9 个局部 A 分量（COMPLEX，无 labels/cells），16 页头板页为单空腔。单格 A−1 在复杂页只访问 4 个 cell 就 early-stop（0.05–0.31 ms）；截面切断无法 early-stop，flood 访问全部 85,959 幸存 cell（48 个复杂页逐格 + 16 个单空腔页 bulk），15.6–31.3 ms（约 0.18–0.36 µs/cell；首次含 64 页重建，第二次只重建 1 页）。
- **pipegrid 在 TINY=512 下也走同一复杂页路径**（每页 9 分量）：单格 A−1 只访问 4 个 cell / 1 个复杂页（0.09–0.94 ms）；截面切断 1.30 ms、4 个复杂页、`vis=549`。`PAGE_TOPOLOGY.md` 的阈值讨论（8 → 16）仍成立：阈值 8 对官方 17 足够，但常规 3×3 管网会落入 COMPLEX。

---

## 5. 页 / flood 统计与 B 延迟

### 5.1 几何事实（引自 `PAGE_TOPOLOGY.md`，本轮未重测）

- 官方 17 几何：3,152 页 = 15 empty + 3,137 non-empty；其中 **1,702 full（54.2%）+ 1,434 single_partial（45.7%）+ 1 个 `multi_2_8`（dumbbell 的 611 A 页）+ 0 个 `multi_ge9`**。  
  **单空腔（SC）覆盖率：3,136/3,137 = 99.968% 页；A 格 99.994%**。full 页 6,971,392 A（69.27%）、single_partial 3,092,753（30.73%）、multi_2_8 611（0.0061%）、multi_ge9 0。
- shell64/128/200：125 / 729 / 2,197 页，全部 single-cavity（full+partial 分别为 27+98、343+386、1,331+866）；shell200 page graph 6,084 边、分量图同构；A=7,762,392；页级节点 2,197 vs 逐格 7.76M（3,533× 压缩）。
- 合成形状（仅几何）：`syn_pipe_grid_3x3_perpage9` 64 页全为 9 分量 `multi_ge9`（A=82,944，144 群）；`syn_pipe_grid_1x1_p4` 16 分量/页；`syn_thinwall_micro_rooms` 64 分量/页、512 群（几何域 32³ 下 8 页）；`syn_pipe_manifold_3x3_header` 48 页 9 分量 + 16 页单空腔、1 群。`PAGE_TOPOLOGY.md` 据此提示：阈值 8 对官方房间/壳/走廊足够，但常规 3×3 管网/薄壁会落入复杂页；可考虑阈值 16 或维护 9–16 分量的分量图。
- 编辑态分布不在 `PAGE_TOPOLOGY.md` 内；本轮探针的 `topo*` 列给了部分编辑态实证（下表）。

### 5.2 引擎实测的页/flood 计数（最终快照）

| 状态/操作 | floodVisitedCells | A（操作后） | 占比 | floodVisitedPages | bulk comps / bulk pages | complex pages | pagesRebuilt | 构建后 topo（built/single/multi/complex） |
|---|---:|---:|---:|---:|---|---:|---:|---|
| 200³ 影子拆壳（稳态） | 45,299 | 7,762,194 | 0.58% | 13 | 12 / 12 | 0 | 13 | 13/13/0/0 |
| 200³ 内部 A−1（中心） | 0（early stop） | 7,762,391 | 0% | 1 | 0 / 0 | 0 | 1 | 1/1/0/0（只建该页） |
| 200³ 256 顶面批删除 | 56,085（首测 56,899） | 7,711,704 | 0.73% | 52 | 26 / 26 | 0 | 52 | 52/52/0/0 |
| 200³ 整墙真分裂 | 7,723,188 | 7,723,188 | 100% | 2,197 | 2,366 / 2,028 | 0 | 169（warmup 2,197） | 2197/2028/169/0 |
| 200³ 关门单格真分裂 | 7,723,188 | 7,723,188 | 100% | 2,197 | 2,366 / 2,028 | 0 | 1（首测 2,197） | 2197/2028/169/0 |
| shell64 影子拆壳 | 10,626 | 238,266 | 4.46% | 5 | 4 / 4 | 0 | 5 | 5/5/0/0 |
| shell128 影子拆壳 | 26,946 | 2,000,250 | 1.35% | 9 | 8 / 8 | 0 | 9 | 9/9/0/0 |
| shell64 整墙分裂 | 234,484 | 234,484 | 100% | 125 | 150 / 100 | 0 | 25（warmup 125） | 125/100/25/0 |
| shell128 整墙分裂 | 1,984,500 | 1,984,500 | 100% | 729 | 810 / 648 | 0 | 81（warmup 729） | 729/648/81/0 |
| box32 影子拆壳 | 4,493 | 32,736 | 13.7% | 3 | 2 / 2 | 0 | 3 | 3/3/0/0 |
| box32 整墙分裂 | 31,744 | 31,744 | 100% | 27 | 36 / 18 | 0 | 9（warmup 27） | 27/18/9/0 |
| box10 影子拆壳 | 0 | 990 | 0% | 1 | 0 / 0 | 0 | 1 | 1/1/0/0 |
| box16 影子拆壳 | 561 | 4,080 | 13.7% | 2 | 1 / 1 | 0 | 2 | 2/2/0/0 |
| dumbbell 插回 plug | 1,784 | 1,784 | 100% | 3 | 4 / 2 | 0 | 3（首次）/1 | 3/2/1/0 |
| pipegrid 单格 A−1 | 4 | 80,351 | 0.005% | 1 | 0 / 0 | 1 | 1 | 1/0/0/1 |
| pipegrid 整截面切断 | 549 | 80,343 | 100% 群 | 4 | 0 / 0 | 4 | 4 | 4/0/0/4 |
| manifold 单格 A−1（复杂页） | 4 | 85,967 | 0.005% | 1 | 0 / 0 | 1 | 1 | 1/0/0/1（只建该复杂页） |
| manifold 整截面切断（全群） | 85,959 | 85,959 | 100% | 64 | 16 / 16 | **48** | 64（首次）/1 | **64/16/0/48** |
| manifold 恢复后 | — | 85,968 | — | — | — | — | 0 | 63/16/0/47（A+ 使 1 页 dirty） |
| archive_stress MULTI 编辑 | 3,148（首测）/2,119 | 11,472 | 27.4% 群量 | 4 | 2 / 0 | 0 | 4（首测）/1 | 4/3/1/0 |
| archive_stress COMPLEX 编辑 | 6 | 11,473 | — | 1 | 0 / 0 | 1 | 1 | 4/3/0/1（首测；之后 5/3/1/1） |
| archive_stress 混合批 | 3,463 | 11,459 | — | 10 | 3 / 1 | 2 | 5 | 8/6/1/1 |
| thinwall 5 房间批 | 130 | 13,819 | — | 5 | 0 / 0 | 0 | 0 | 0/0/0/0（tiny fallback，拓扑不建） |

要点：

- **页级压缩在“局部编辑”上生效**：200³ 影子拆壳只访问 13/2,197 页、45,299/7.76M cells；256 批只访问 52 页、56,085 cells；而**真分裂/全群 flood 是 O(|G|)**：7.72M cells、2,197 页、2,366 个 bulk 分量（2,028 单空腔页 + 169 个被墙穿过的 MULTI 页×2）。
- **复杂页（≥9 局部 comps）** 在大群跨复杂页时走每格：manifold 全群 flood 48 个复杂页×每格 + 16 个单空腔页 bulk（每页 4,096 cells），合计 85,959 cells，15.6–31.3 ms（~0.18–0.36 µs/cell）；pipegrid（TINY=512）同样走 COMPLEX 页（每页 9 分量），单格 A−1 只访问 4 cells（early-stop），截面切断访问 549 cells / 4 复杂页（1.30 ms）。群 <512 时（thinwall 27）仍为 tiny fallback、不建拓扑。
- 页构建/重建：200³ 影子拆壳 13 页；256 批 52 页 ~20–36 ms（vis 56,085）；整墙分裂 warmup 重建 2,197 页（780 ms）vs 稳态 169 页（596–827 ms）→ 全页重建约 0.2–0.5 s 量级（含 GC/分配）。

### 5.3 延迟 B：`isOpen` / `boundaryOf` / `bDirtyGroups`

| 调用 | 200³ 结果 | 说明 |
|---|---|---|
| `applyChanges`（拆壳） | 1.41–3.60 ms（稳态）；`bDirtyGroups=1` | 不扫 B；只失效受影响群 verdict 与邻域 contribution |
| `isOpen` 基线首调 / 缓存 | 0.054 ms / 0.003 ms | rebuild 时已按每格 open 贡献播种 sealed 结论（`verdictCached=true`） |
| `isOpen` 拆壳后首调 / 缓存 | **0.894 ms** / 0.001 ms | 判定失效才扫成员表，直到第一个贡献 >0 的边界 cell；之后缓存 |
| `boundaryOf(g)` 基线 | **269.4 / 269.9 ms**（size=235,224；barrier=235,224） | 全群 O(A) 诊断；1.0 参考 608–612 ms → **约 2.3–2.5× 快** |
| `boundaryOf(g)` 拆壳后 | **260.2 ms（首）/ 242.2 ms（repeat）**（size=235,420；barrier=235,222；passable=198） | 上一版 1.04 s 首调尖刺本次未出现（引擎常数/分配改善；同 run 稳定） |
| shell64 / shell128 `boundaryOf` | 9.4–11.6 ms / 56.96–73.73 ms（拆后） | 与 A 近似线性 |
| 拆壳 vs `boundaryOf` | 2.68 ms vs 269–270 ms（基线）/ 242–260 ms（拆后） | 拆壳时若顺带全量求 B 会慢 ~90–100×，所以 `applyChanges` 不碰 B 是对的 |

- `isOpen` 的 0.89 ms 一次性成本是扫成员表到第一个 open 贡献；均摊可忽略；缓存后 1 µs 级。
- `boundaryOf` 仍是“诊断/归档校验”级别（O(A) + 分配边界集合），不应作热路径（例如 UI 每次编辑都求 B 会重现 0.24–0.27 s 开销）；本轮它已比 1.0 快 2.3–2.5×。
- 1.0 的 R0 1–4 ms 在 1.1 中不存在（无树/R0）；这里最接近的是拆壳后的 `isOpen` 首调 0.89 ms。

---

## 6. 增量建房 / A+ 快路径

从全 PASSABLE（`A=0, groups=0`）开始，把房间壳 barrier 以固定种子随机顺序、每批 64 个 `EngineChange.barrier` 放进去；每个批次只测 `applyChanges`。

| 场景 | 批数（每批 64） | shell barriers | 最终 A / 群 | 每批 p50 / p95 / min / max（ms） | 批时间合计（ms） | 总 merges | A+ 计数 | 首次拆壳（之后） |
|---|---:|---:|---|---:|---:|---:|---|---|
| incremental32（32³ 房，外壳 34，48³ 域） | 103 | 6,536 | 32,768 / 1 | **0.456 / 1.426 / 0.131 / 1.877** | 65.39 | 11,924 | 全部批 `removedA=0, floodRuns=0, pagesRebuilt=0`；结束时 `topoBuilt=0, dirty=0` | 影子拆壳 0.489 ms（rem=32；vis=4,493；rebuilt=3；topo 3/3/0/0）；补回 0.046 ms |
| incremental64（64³ 房，外壳 64，80³ 域；与 shell64 同形） | 373 | 23,816 | 238,328 / 1 | **0.484 / 2.769 / 0.070 / 5.956** | 330.05 | 93,705 | 全部批 `removedA=0, floodRuns=0, pagesRebuilt=0`；结束时 `topoBuilt=0, dirty=0` | 影子拆壳 0.495 ms（rem=62；vis=8,161；rebuilt=5；topo 5/5/0/0）；补回 0.298 ms |

读法：

- **A+ 不走 flood、不重建页拓扑** 在每一个 A+ 批次都被 `expect` 验证通过：200³ 补 198（0.30–1.99 ms）、256 批恢复 50,688（20.1–22.9 ms）、门开 1 格（33.7–60.2 ms，合并两巨群）、整墙恢复 39,204（68.0–103.9 ms，无 flood/页重建；`purePassableBatch` fast path）。`bDirtyGroups` 在纯 A+ 后为 2–3（受影响的旧群 verdict 失效/合并后新群），不是 B 全扫。
- 增量建房总计：32³ **65.4 ms**（103 批）、64³ **330.1 ms**（373 批）；同形直接 `rebuildIndexFromMap` 是 10.8–12.6 ms（64³，即 shell64 形状）→ 增量方式比一次性重建慢 ~26×（上一版 ~20×；批数多、每批 64 个 barrier + 大量合并），但每批 p95 仅 1.43/2.77 ms、max 1.88/5.96 ms，没有 >6 ms 的尖刺；按 tick 合并批次时交互延迟可接受。**1.0 的“纯构建 p50 0.010–0.051 ms/block”是基线构建按块摊薄的口径，不能与 1.1 每批 64 个 barrier 的 `applyChanges` 直接比**；1.0 基线 shell64 是 64.1 ms，1.1 增量 64³ 是 330.1 ms。
- 增量结束时 `topoBuilt=0`、`dirty=0`：A+ 只对已构建页标 dirty；从未构建页保持 UNBUILT，`settleTopology` 重建 0 页（0.002–0.003 ms）。第一次 flood（拆壳）才惰性建页（3/5 页单空腔）。
- 增量 64³ 的批时间随进度上升（p50 0.48 ms、p95 2.77 ms、max 5.96 ms）：后半段 A 变大、候选射线与合并变多。

---

## 7. 正确性检查

- **探针自检**：94 个 `*_check` 行 → `verifyOk=true` 94/94；`oracleMatch=true` 82/82（另有 12 个 `skipped`）；`sizeMatch=true` 94/94；`CHECK_FAIL` 0；探针退出码 0（`bench/v11-bench.log` 末行 `wrote ..\perf.csv rows=925 failures=0`）。
- **oracle 覆盖的关键状态**：
  - 200³：基线（A=7,762,392，1 群）；拆壳后（7,762,194，1 群）；补回后（7,762,392）；整墙真分裂后（A=7,723,188，2 群：3,841,992 / 3,881,196）；关门单格真分裂后（同上）；整墙恢复后（7,762,392，1 群）。verify 覆盖每个中间状态（含内部 A−1/A+1、门开、第二次 split/restore）。
  - batch256：拆后 A=7,711,704（1 群）、恢复后 7,762,392（1 群）均 verify+size 通过（oracle skipped）。
  - shell64/shell128：基线、拆、补、A−1、A+1、首次整墙 split、关门 split、最终 restore 全部 oracle=true（sizes：64：115,320/119,164；128：984,312/1,000,188）。
  - box32：9 个状态 oracle=true（sizes：15,360/16,384）；box10/box16：全部 oracle=true。
  - net4、dumbbell（plug 拔/插）、sphere9、pipegrid（含 36/513/558…）、manifold（36/85,923、恢复 85,968）、thinwall（26/27、5 房 26/27、恢复）、archive_stress（11 群、multipage、complex、混合批 12 群）全部 oracle=true。
  - incremental32/64：最终（32,768 / 238,328，1 群）、settle 后、拆壳后全部 oracle=true。
- **期望计数器断言**（全部通过）：200³ 拆壳 `removedA=198, splits=0, groups=1, floodRuns=1, fallback=0`；真分裂 `removedA=39,204, splitAttempts=1, splits=1, groups=2`；门开 `addedA=1, merges=2, groups=1, floodRuns=0, pagesRebuilt=0`；门关 `removedA=1, splits=1, groups=2`；墙恢复 `addedA=39,204, groups=1, floodRuns=0, pagesRebuilt=0`；A+ 批次 `pagesRebuilt=0, floodRuns=0`；box10/box16/net4/sphere9 的 `fallbackFloods=0`（TINY=512）；dumbbell 插回 `fallbackFloods=0, bulk=4, topoMulti=1`；pipegrid `fallbackFloods=0, floodComplexPages>=1`；MULTI 用例 `floodBulkComponents>=2, floodComplexPages=0`；混合批 `removedA=16, addedA=1, groups=12`。
- **引擎单测（同一源码状态）**：`mvn -o -pl starbeam-engine -am test` 输出 `Tests run: 93, Failures: 0, Errors: 0, Skipped: 0`（`bench/engine-tests.log`，13:42:37 BUILD SUCCESS）。其中 `SealEngineFloodTest` 14 个（含 200³ smoke：baseline 1664.2 ms 冷、break 8.882 ms、repair 0.822 ms、verify 2108.9 ms；计数与探针一致）；`VariableDomainTest` 4 个（含 224×320×224 回归）。engine-core 报告全仓 `mvn -o -q test` 绿（engine 93 + Paper 21）。
- **检查成本**（不计入编辑时间，但占探针墙钟约 68%）：200³ 单次 `verify` 0.52–0.80 s、`oraclePartition` 2.97–3.66 s；shell128 verify 0.12–0.18 s、oracle 0.73–0.93 s；shell64 verify 0.012–0.027 s、oracle 0.058–0.072 s；小形状通常 <0.1 s；全部 check 的 verify 合计 11.1 s、oracle 合计 27.8 s（总计 38.9 s / 57.2 s）。生产不应把 `verify`/`oraclePartition` 挂到编辑路径。

---

## 8. 观察到的瓶颈与优化建议

> 以最终 8234971C 快照实测为依据；本轮没有修改 engine 源码。上一版报告的两个最大热点（A+ 整墙恢复 6.5 s、placement 候选 1.85 s）已被 engine-core 解决/大幅缓解，下面按剩余收益排序。

### 8.1 【剩余最大项】真分裂 / placement 批：整墙 596–827 ms（门关 216–264 ms）

- **证据**：整墙分裂 39,204 个 barrier toggle → 0.60–0.83 s（中位 0.71 s），`splits=1`、`vis=7,723,188`、`bulk=2,366`（2,028 单空腔 + 169 MULTI×2）、`rebuilt=169`。同状态下**单格关门**（1 个 barrier）同样 7.72M 真分裂，只要 0.22–0.26 s；两者差 **~0.38–0.56 s** 全部来自 39,204 个 placement toggle 的候选/星闭包/批量处理。分裂态诊断重建 460 ms → 整墙分裂 ≈ 1.3–1.8× 一次全量重建；关门 ≈ 0.5×。
- **现状**（源码 1017–1050 行）：placement/混合批仍构造候选集：map 更新前后各对每个 toggle 调 `collectCandidates`（placement 模式已跳过旧 A、barrierAhead 用 O(1) line 摘要，但仍按 toggle 逐条射线扫描）；对整墙：更新前每格 y/z 射线可贯穿整段房间（~197 格/方向），更新后 x 射线 ~197 格，39,204×~数百 ≈ 千万级 `LongSet.add`（去重后仍为整房间 ~7.7M）。然后对 candidates 做一次 `forEach`（a.containsKey / isBarrier / isStarClosed）+ `invalidateContribAround` 等。200³ 上候选构造成本已经比上一版（两遍全量 + 逐格 isStarClosed）小很多，但仍是 split 的 ~0.4–0.6 s。
- **建议（按预计收益）**：
  1. **placement 批的候选也按 line 区间合并**：对每个轴，把 toggle 坐标排序/合并成区间；对受影响的每条 `(y,z)`/`(x,z)`/`(x,y)` line 用 `minX/maxX/...` 摘要直接算出“可能改变 star-closure 的旧 A 区间”和“toggle 本身”，一次性按区间入集/处理——把 `O(K × ray)` 的射线扫描降为 `O(#affected lines × 1)`。整墙 x 向只需 198×198 条 line 各算一次区间，而不是 39,204 次逐格扫；y/z 同理。预计把 0.4–0.6 s 的 placement 开销降到几十–百 ms 量级（估算，需实测）。
  2. **整群大分裂的重标/flood 常数**：关门 0.22–0.26 s、诊断重建 0.46 s。`processRemovalGroup` 对每个分量逐 cell `a.put`（7.72M 次）、flood 对 2,028 个单空腔页逐 cell `out.add`（`expandComp` 逐 cell 追加 LongList），可以改为：单空腔页整页批量追加/复制（页 `cells[]` 批量 `addAll`）并直接写 dense AIndex 页；对 169 个 MULTI 页只做两次局部 BFS；这样全群 flood+重标可望接近 rebuild 的 0.06 µs/A 或更低。预计 0.22–0.26 s → 0.12–0.18 s（估算）。
  3. 页重建：warmup（2,197 页）780 ms vs 稳态（169 页）596–827 ms——稳态数值受 GC/分配影响；页构建可复用 scratch/减少 `byte[4096]`/`int[4096]` 分配。
- 备注：整墙分裂 0.60–0.83 s 已是 1.0 fast-reconnect（影子列 136–167 ms）的 ~4–5×，但这是**真正分成 2 个 3.9M 群**的代价（1.0 该场景未实测、且 1.0 需要 O(|G|) 重连）；若产品对“整墙一次拆”有 p99 要求，可按上面前两条优化。

### 8.2 A+ 路径：已基本到位，无需再作为热点

- 整墙恢复 39,204 A：68–104 ms（中位 86 ms；`purePassableBatch` fast path，无 flood、无页重建）；1.0 同规模 A+ 恢复 50,688 A 是 20–24 ms，1.1 的 256 批恢复 20.1–22.9 ms（持平）；A+1 门开合并两巨群 34–60 ms（`merges=2` 搬 ~3.9M 成员，估 ~0.012 µs/被搬 A）。
- 200³ 补 198：0.30–1.99 ms（中位 0.58；1.0 0.2–0.96）；增量 32³/64³ p50 0.46/0.48 ms、p95 1.43/2.77 ms。
- 可选小改进：增量建房比直接 rebuild 慢 ~26×（330 vs 12 ms @64³），若实时建房是主场景，可增大插件层合并批大小（64→256）、或按面/块顺序放 barrier 以缩短候选射线；`batch256` repair 20–23 ms 已与 1.0 持平，无需动。注意 engine-core 在另一探针里测到 batch256 repair 47–59 ms / break 44–55 ms（跨探针/GC 状态差异），本报告以 V11Bench 的 20.1–35.5 ms 为准并标注波动。

### 8.3 小/中群：TINY=512 已消除 4k 悬崖，只剩 <512 的 cell fallback

- box10（1,000）、box16（4,096）、net4（2,808）、sphere9（3,071）、dumbbell（892）、pipegrid（558）现在 path 都走页拓扑：实测 box16 影子 0.04–0.15 ms、A−1 0.03–0.06 ms；box10 0.02–0.18/0.02–0.04；net4 0.03–0.11；dumbbell 0.10–0.35；pipegrid 0.09–0.94 ms。
- 仍走 `floodPlain` 的只有 <512 群：thinwall 27（0.06–0.31 ms，vis 26）、Room C 27、box8（512→504/511，未实测）、box5（125）。这些群很小，逐格 BFS 成本低；`box8` 的边界值得补测（阈值从 512 起，A−1 后 511 会退回逐格；预计 ~0.1–0.3 ms 量级，未见风险）。
- 若未来仍在意：可把 `floodPlain` 对 ≥2 页的群也走页图，或把阈值降到 256（让 box5 也走页拓扑），但当前没有证据显示 512 以下构成瓶颈。

### 8.4 基线构建：200³ 波动大（517–708 ms），其余形状稳定改善

- 200³：本次 4 次构建 517.3–707.7 ms（200 段 597.6/598.5/707.7；batch256 独立 517.3）；上一版 8A7B 为 466–469 ms；1.0 参考 747–922 / EngineBench 858。**仍快于 1.0，但波动大**；建议在干净进程（无其他 agent、空堆）单独复测 200³（`-Sections 200`），排除 GC 影响；若确实回退到 ~650 ms，检查 `neighbor()` 边界检查在 `buildComponent`/`floodPlain` 的热循环里的开销（变量域修复引入）是否可只在页跨边界时走慢路径。
- 其余基线（本次）：shell64 10.8–12.6、shell128 123–151、box32 2.45–4.77、box10 0.063–0.120、box16 0.217–0.306、net4 0.416–0.613、dumbbell 0.557–0.604、sphere9 1.066–1.367、pipegrid 9.57–12.67、manifold 5.06–6.69、thinwall 1.92–4.30、archive 3.46–11.90（噪声）。**上一版 shell128 的回退候选已消失**（本次 123–151 vs 1.0 168.1，快 1.1–1.4×）；shell64 快 5–6×；box16 快 5.7–8×；net4 快 2.7–4×。
- 内存-ish：200³ 179 MB、shell128 50 MB、shell64 13 MB（上一版 34 MB；常数下降/GC 差异）、archive_stress 26 MB、incremental64 25 MB、thinwall 8 MB、pipegrid 7 MB、manifold 6 MB、box32 5 MB、dumbbell 4 MB、box10/box16/net4/sphere9 3 MB。仅量级参考。

### 8.5 `boundaryOf` / B 查询

- `boundaryOf` 200³ 0.24–0.27 s（基线 269–270 ms、拆后 242–260 ms；1.0 608–612 ms → 2.3–2.5× 快；上一版 1.04 s 首调尖刺消失）；shell128 57–74 ms；shell64 9.4–11.6 ms；~0.03–0.04 µs/A。仍是 O(A)+`LongSet` 分配，只适合按需/诊断；若 UI 高频使用，建议对 dirty 群增量维护或复用 scratch（单写者前提下）。
- `isOpen`：拆后首调 0.894 ms（扫 7.76M 成员直到第一个 open 贡献），缓存后 1 µs；基线 verdict 已播种（0.054 ms）。可接受；若想更快，可记录“首个 open 边界 cell”或按页缓存贡献（本轮未改 API）。
- `applyChanges` 不扫 B、`bDirtyGroups=1`（拆壳）保持成立；拆壳 2.68 ms vs `boundaryOf` 0.24–0.27 s，懒 B 仍是 ~90–100× 的优势。

### 8.6 已确认不需要担心的

- **A+ 页拓扑不重建**：所有 A+ 批（含增量 373 批）`pagesRebuilt=0`、`floodRuns=0`；页只标 dirty/UNBUILT；首次拆壳后仅 3/5 页 lazy 重建。
- **影子拆壳不再 O(|G|)**：200³ 2.68 ms（13 页 / 45.3k cells）；shell64 0.47 ms；shell128 0.64 ms。
- **false split**：影子列拆壳在 200³/shell64/shell128/box32/box10/box16 上 `splits=0`、`groups=1`，oracle 确认；`floodBulkComponents` 正确（200³ 12；256 批 26；shell64 4；shell128 8；box32 2；box16 1；box10 0 因 early-stop）。
- **复杂页/ MULTI 页**：pipegrid（COMPLEX）、manifold（48 COMPLEX）、archive_stress（MULTI+COMPLEX）、dumbbell（MULTI）都走到了对应路径，计数与 oracle 一致。

---

## 9. 诚实的局限

1. **单次全量运行、共享机器**：`perf.csv` 是一次 57.2 s 的 JVM 运行（2026-12-21 13:39:30–13:40:29），每 op n=1–7。Windows 11 共享机器；虽然运行窗口内没有并发重 JVM，仍有 OS/后台进程、CPU 频率、GC 时机与 JIT 差异。波动例子：200³ 基线 517–708 ms（上一版 466–469）；200³ 影子 fresh 首拆 17.52 ms vs 稳态 1.41–3.60 ms；256 批恢复 warmup 42.7 vs measured 20.1–22.9 ms；sphere9 A−1 本次全量 0.61–0.89 ms，而 E651 子集（13:33 左右，同代码路径、更早 heap 状态）为 0.077–0.171 ms；archive 基线 4.6–11.9 ms。结论用中位/范围与多轮稳态，单次值仅作参考。
2. **与 1.0 不是同条件 A/B**：1.0 参考来自 2026-12-20 的 `EngineBench 200`（1024³ 居中 412 摆放、含树/根）、kernel 矩阵（其 harness 几何/域）与 `RootCoverProbe`（root cell）；1.1 本轮 200³ 在 base 0（与 1.1 测试一致）、shell64/128 在 80³/144³ 紧凑域。1.0 的 `rebuild` 是含树/根的索引；1.1 无树。1.0↔1.1 倍数只作量级参考。
3. **引擎在本任务期间多次修改**：12:49 首快照（`AEB005…`）→ 13:03 旧 jar（`00871D…` / `8A7B…`，上一版报告）→ 13:24 E651（含变量域 AIOOBE，未用于最终数据；其 A+ 优化数值与 8234971C 接近）→ 13:32 最终 `8234971C…`（变量域修复；TINY=512；A+ fast path）。最终 `perf.csv` 的 925 行**全部**来自 8234971C，运行结束后复核源码 SHA 未变。若之后引擎再改，需要重新冻结并重跑（`run-v11-bench.ps1 -UseCurrentBuild` 或重新 copy jar）。`E651` 子集数据（box10/box16/net4/sphere9/dumbbell/pipegrid 等）仅用于验证 probe 对 TINY=512 的断言，不在 `perf.csv`。
4. **`verify`/`oracle` 的覆盖不是每个中间状态**：94 个 check 中 82 个 oracle=true、12 个 skipped（仅 verify+size）：`oracle=skipped` 的 12 个是 200³ 的 interior A−1/A+1、door_open、split rep2、door_close rep2、restore rep1、diagnostic rebuild，batch256 的 break/restore，shell64/shell128/box32 的 door_open 中间态。关键状态（基线、拆、补、首次真分裂、door-close 真分裂、最终 restore、所有较小形状）都做了 oracle 全等；verify 在每个 check 状态运行（94/94 通过）。
5. **200³ 的 `verify`/`oracle` 与 `boundaryOf` 是诊断，不是生产路径**：`oraclePartition` 3.0–3.7 s、`verify` 0.52–0.80 s、`boundaryOf` 0.24–0.27 s；verify+oracle 合计 38.9 s / 57.2 s ≈ 68% 墙钟，并会影响后续诊断调用的堆/GC 状态（`diagnostic rebuild` 460 ms 是同一 JVM、两次 oracle 之后、计时前 `System.gc()` 的单次值，不是干净基线）。编辑时间本身在计时窗口内不含这些。
6. **200³ 基线波动未定因**：本次 517–708 ms vs 上一版 466–469 ms；仍快于 1.0 的 747–922，但无法排除 GC/机器噪声或 `neighbor()` 边界检查在热循环的成本。建议干净进程单独复测。
7. **合成形状的边界**：`pipegrid`/`manifold` 的 A 是 `resetAllBarrier` + 谓词 cell 设 PASSABLE（所有非 A 都是 barrier），不是合法密封房间；`pipegrid` 的 z=0/63 端帽与 z=1..62 的 A 与 `PAGE_TOPOLOGY.md` 的 64³ 管道（z=0..63）A 数差 2 层，但“9 分量/页”结构相同；`thinwall` 嵌入 48³/base8 后是 27 页而不是 `PAGE_TOPOLOGY.md` 的 32³/8 页；`archive_stress` 的 Room A/B 在 1024³ 域中（非紧凑域）。
8. **`TINY_GROUP_CELLS`/`MAX_MULTI_COMPONENTS` 是源码常量**（当前默认 512/8，TINY 可 `-D` 覆盖）；报告基于最终快照。`box8`（512→A−1 后 504/511）与 `box5`（125）未在本 probe 中；阈值 512 下它们仍 fallback（engine-core 注释/说明）。
9. **只测单线程、同步调用、无插件层**：不覆盖 Paper 服务端 tick、插件 `SyncCoalescer`/高频合并、多线程读争用、存档加载/归档、`boundaryOf` 在 UI 中的节流、GC 压力下的 p99；`synchronized` 只表现为单线程锁开销。Paper 224×320×224 的 S1 回归由 engine-core/Paper 测试覆盖（`VariableDomainTest` 4 个含回归；全仓 test 绿），不在本 probe 的引擎计数里。
10. **1.0 参考值出处**：kernel `KEY_FINDINGS.md`（基线 747.3/64.1/168.1/2.97/1.73/1.67 ms、box10 0.45 等）、`ANALYSIS.md`（EngineBench 146–167/0.74–0.96、kernel remove 135.6/6.226/38.27、restore 0.206/0.122/0.136、batch_wall 152–155/20–24、dumbbell_plug 6.06 ms/20 轮、RootCoverProbe 表、R0 1–4 ms）、任务 brief（boundaryOf 608–612 ms、纯构建 p50 0.010–0.051 ms/block）。这些是既有资料中的数字，本轮未重跑 1.0。
11. **跨探针差异**：engine-core 的独立探针在 8234971C 上报告 wall_restore 53–65 ms、wall_split 0.83–0.94 s、door_open 33–48 ms、door_close 203–211 ms、batch256 repair 47–59 ms / break 44–55 ms；V11Bench 本次为 wall_restore 68–104、wall_split 596–827、door_open 34–60、door_close 216–264、batch256 break 20.5–35.5 / repair 20.1–22.9 ms。量级一致，差异来自探针（几何摆放/热态/GC/批前后顺序）；本报告表格只用 V11Bench 的 `perf.csv` 原始值。

---

## 10. 产物与复跑

- [`perf.csv`](perf.csv)：**925 数据行 × 50 列**（SHA256 `E945DB5CBF249756AD92E4C255F8DE434CEDE2EE80D06BB4FC88569B3EB84387`，192,484 bytes，mtime 13:40:29）；`bench/summarize.py perf.csv` 可打印汇总。
- [`bench/V11Bench.java`](bench/V11Bench.java)（SHA256 `E29E87D696DF001A669A823A95B704CB873D3463E281E3963AFF80215ACCD496`；新增 `box10`、TINY 反射自适应、pipegrid COMPLEX advanced 分支）、[`bench/run-v11-bench.ps1`](bench/run-v11-bench.ps1)、[`bench/update-v11-bench.ps1`](bench/update-v11-bench.ps1)、[`bench/merge-perf.py`](bench/merge-perf.py)、[`bench/summarize.py`](bench/summarize.py)、[`bench/README.md`](bench/README.md)、[`bench/v11-bench.log`](bench/v11-bench.log)、[`bench/engine-tests.log`](bench/engine-tests.log)。
- 冻结快照：`bench/lib/starbeam-engine-1.1-final.jar`（`25403D29…`，13:39:21）、`bench/lib/starbeam-core-1.1-final.jar`（`562A6C…`，13:06:40）。
- 既有文件未改：`page_topology.csv`、`pages.csv`、`PAGE_TOPOLOGY.md`、`../kernel/*`、`../root-deletion-analysis/*`，以及 `starbeam` 源码/文档。
- 复跑：`powershell -NoProfile -ExecutionPolicy Bypass -File results\v1.1\bench\run-v11-bench.ps1`（本次 57 s；会覆盖 `results/v1.1/perf.csv` 与 `bench/v11-bench.log`）。分段/定向更新与合并见 `bench/README.md`。

---

## 第二轮（Round 2）索引与关键变化（不改本文第一轮数据）

第二轮由 `bench-round2/Round2Bench.java` 在**官方 `Geometry.java` 摆放**（`shell200` 208³/base2、`shell64` 80³/base2、`box32` 48³/base2）下重跑全部 17 形状 + 合成/增量/archive/压力场景；旧 1.1-final 基线写入 `round2_*`，最终优化引擎（路径 B 两级归属 + fast negation）同场景写入 `round2_new_*`，快否定开/关写入 `round2_new_fn_off_*`，split 策略 A/B 写入 `round2_ab_*`。**主报告：[`ROUND2_BENCH.md`](ROUND2_BENCH.md)**；完整分位表：[`bench-round2/ROUND2_TABLES.md`](bench-round2/ROUND2_TABLES.md)；场景与模组/standalone 对照：[`SCENARIOS.md`](SCENARIOS.md)。

相对本文第一轮（8234971C，旧摆放）的关键变化（细节与 A/B 数字以 ROUND2_BENCH §9 为准）：

1. **真分裂不再逐格重写整群**：路径 B（两级归属）把“幸存空气逐格改所属群”换成“块图遍历 + 重指块 owner + 只重分区受影响页”。`TwoLevelBench`（旧摆放）实测：`shell200` 门关（单格真分裂）**1.76 ms**（第一轮 216–264 ms）、整墙恢复 **30.7 ms**（第一轮 68–104 ms）、开门合并 **0.100 ms**（第一轮 34–60 ms）、`manifold` 单管切断 **0.591 ms**（第一轮 23.4 ms）、`pipegrid` 单管切断 **0.117 ms**（第一轮 1.30 ms）；整墙分裂仍约 **439 ms**，其中约 **328 ms 是放置扫描**（39,204 个改动的 A− 判定/登记），路径 B 没有动它。
2. **快否定（fast negation）**：单格 A− 先用 26 邻域 3×3×3 壳证明“不分裂”，成功则跳过 split flood 与页重分区；`shell200` 室内放 1 格 **0.014 ms**、`shell64` **0.010 ms**（第一轮约 0.10–0.20 ms）。逐块砌墙 48³ 2,116 步中 2,107 命中 / 9 未命中（99.57%）；但关门块/最后一块仍是真分裂（`max` 长尾不消失）。
3. **逐块砌墙/拆墙、快速批、门与压力全部补齐**：17 形状逐块隔墙有序+随机、逐块外壳、快速整行/随机批/整批、门开/关、重复开关门/整墙、长跑随机单格；每步 `min/p50/p70/p80/p95/p99/max` 见 SCENARIOS §3 与 `round2_percentiles.csv`。
4. **口径提醒**：本文第一轮是旧摆放；第二轮是官方摆放（`shell200` 208³/base2、2,197 非空页）。**两轮绝对值不能直接相减**；同轮旧/新、FN 开/关、策略之间的相对差才可靠。
5. **新形状**：葡萄形、方环/圆环/球（直径 16–200）、R512 圆环（standalone 独立）见 [`SCENARIOS.md`](SCENARIOS.md) §1.2；Paper 最终版高负载压测见 [`stress-live/REPORT.md`](stress-live/REPORT.zh-CN.md)；无服务端 standalone 见 [`../../../starbeam-standalone/README.md`](../../../starbeam-standalone/README.zh-CN.md)。

> **最终状态（19:31:24）**：`SealEngine` `31E58568…D206`（Path B + 快否定 + **A+ 增量 block 修复**），172 tests；官方摆放全量 `round2_new_*` 与旧→最终对照见 [`ROUND2_BENCH.md`](ROUND2_BENCH.md) §9.5；只列数字的速查表见 [`ROUND2_PERF_SUMMARY.md`](ROUND2_PERF_SUMMARY.md)。上面第 2–4 条的“TwoLevelBench / 初版”数字是 A+ 修复前的同 bench 结果；A+ 修复后逐块拆墙等已回到旧量级（`shell200` 逐块拆墙 526.6 ms、单格 A+1 0.011 ms；详见 §9.5）。
