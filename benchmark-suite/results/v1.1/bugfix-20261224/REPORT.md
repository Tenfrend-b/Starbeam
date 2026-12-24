# Starbeam 1.1 开发者反馈修复报告（2026-12-24）

> 审计对象：`Starbeam-1.1-standalone.jar`，406,895 字节，SHA-256
> `F5F9DF23E539F2AC89E90BD0DE38E4B9B2F6230514AE6DD347E700D9FAFA2B70`（即上一轮打包的 standalone）。
> 修复后本地 jar：`BFD81F0F29E45A289716108DBB96171D4E2DE43CD887EF10588AA1D7E9A6D34C`，
> 445,870 字节。所有改动只在本地工作区，**未 push**。

## 0. 总览

| 编号 | 反馈问题 | 处理 | 独立验证 |
|---|---|---|---|
| D-01 | 稠密页打开边界后错误 SEALED | **已修复**：保留两条快路径；A− 失效豁免加严格门控（不再用数量相等单独判等），A+ 快否定保留 | 反馈 `CounterexampleClean` → NOT REPRODUCED（fastNegation on/off）；9,720 批 FuzzContinue 0 失败；32³ 内/边界/开放邻域测试 |
| D-02 | 跨 region 切分改变判定 | 按评审意见不纳入本轮（单星图气密性语义）；region 行为保持原样 | 未作为本轮验收项 |
| D-03 | 默认 `BinaryStarMap` 摘要未初始化 | **已修复**：构造/重置统一全 barrier 摘要；`installPages` 先校验后写入；均匀域 summary 快路径 | `MapApiProbe`：默认构造 `columnMask=63`、直接挖 3³ 腔 A=27 SEALED；14 项摘要测试 |
| D-04 | 队列满后永久 RESYNCING / future 悬挂 | **已修复（方案 B）**：溢出后自动全量重建；被丢弃 future 异常完成；期间提交入队、上层 warning | `RuntimeOverflowProbe`：自动恢复 RUNNING、accepted=applied=3、后续提交 ACCEPTED；10 项 runtime 测试 |
| D-05 | verify/oracle 是自洽检查 | **已修复**：新增独立 `SealEngineAudit`，从 raw map 重算 A→群→OPEN/SEALED/cache/partition；`verify()` 与 `oraclePartition()` 接入 | 14 项审计测试；旧 HEAD 反例旧 verify=true 而 audit=false；修复后 audit ok=true |
| D-06 | `isA/groupOf` 越界别名/抛异常 | **已修复**：公共坐标入口统一 `map.contains`；越界返回 false/-1 | `BoundsProbe`：1029、-1、高位、valid|2³² 全部安全；8 项回归 |
| D-07 | 重复/矛盾批编辑不归并、计数重复 | **已修复**：批内 last-write-wins，去重后与初始 map 比较；`actualToggles` 为 distinct 实际改变数 | `DupChangeProbe`：`actualToggles=1`、`changes=3`、final 按 last-write；`DupFuzz` 20×150 全过；回归测试 |
| D-08 | 保存/加载恢复用户暂停的 worker | **已修复**：pause 改引用计数 depth；save/load 内部嵌套暂停；`loadSbm` 重放 depth | `PauseSaveProbe` 三项均保持 paused=true；Web 探针通过 |
| P-01 | 全实心 1024³ 预处理 O(体积) | **已修复**：零结果 fast path、稀疏 passable 页枚举、均匀域 summary fast path | 1024³ 全实心 summary+rebuild **3,176 ms → 4.26 ms（746×）** |
| P-02 | 每批复制历史 `nextGroupId` 规模数组 | **已修复**：受影响 group 用 generation stamp 收集，仅对受影响 group 快照；不再按历史高水位分配 | manydetail N=256、A=2,048,383：**barrier→passable 9.804→0.018 ms（545×）**、**passable→barrier 21.301→0.027 ms（789×）** |
| L-01 | 能力边界 | 源码文档已有，按评审意见不纳入修改 | — |

完整复跑数据：[evidence/](evidence/)、[perf/](perf/)。测试矩阵与复跑命令见 [TEST_MATRIX.md](TEST_MATRIX.md)。

## 1. D-01：保留高频快路径并修正失效门控

### 根因

旧代码的 `pureARemoval` 用 `plus.isEmpty() && minus.size()==toggles.size()` 决定跳过邻域 `c(p)` 失效。这个数量判据在两个层面不成立：

1. **toggle 不一定是旧 A 格**。反例中 toggle 是边界 barrier `(0,13,11)` 变成空气（`barrier=false`），离开 A 的是另一个格子 `(1,13,11)`；两者数量都是 1，但坐标完全不同。
2. **passable toggle 导致的 A 移除会改变存活邻居的贡献**。旧 A 格变成可通行非 A 后，存活邻居的 `c(p)` 从 0 变 1；跳过失效会保留旧 0，`isOpen` 返回假 SEALED。

### 修复

保留两条独立快路径，并收紧各自条件：

- **放块 A− 快失效路径**：仅当 `placementBatch`（所有 toggle 都是 barrier=true）、`plus` 为空、`minus` 非空且 `minus.size()==toggles.size()`。批内重复已先去重（D-07），且 placement 候选只能把“被 toggle 的旧 A 格”放入 minus，因此无需昂贵集合比较，数量相等即保证 `minus` 与 `toggles` 坐标相同。满足时把 A 格变 barrier，存活邻居的 c(p) 不变（A 和 barrier 对 c(p) 都是 0），只 drop 被删格贡献。该路径保留 `interior_put`、逐块砌墙、随机放块等高频场景的收益。
- **破坏方块 A+ 快否定**：原 `fastBreakSingle` / `fastBatchBreak` 保留；六邻域全 barrier/已缓存 SEALED A 且 plus/minus 精确匹配时才声明 SEALED。面对域边界或内部开放区域时不命中，走完整失效。
- 任何含 passable toggle 导致 minus 的批次都不再进入失效豁免；D-01 反例因此走完整失效。

### 测试（32³、非边界、内部开放区域、边界）

- 反馈 `CounterexampleClean`（fastNegation 开/关）：`COUNTEREXAMPLE NOT REPRODUCED`，`engineSealed=false`、`bfsSealed=false`、`builtinVerify.ok=true`。
- `d01InteriorRemovalFacingInternalOpenTunnelIsNotFastSealed`：32³ 中墙格 `(13,10,10)` 不在域边界，但 +X 侧面是通向边界的内部隧道；破坏后 `fastBreakSealed=0`、群 OPEN、独立空气 BFS OPEN、verify 通过。
- `d01InteriorEnclosedBreakStillUsesFastSealedVerdict`：32³ 内部封闭空腔中的屏障柱被破坏，`fastBreakSealed=1`、SEALED、A=125；证明快否定正常生效。
- `placementOnNonATunnelCellStillInvalidatesSurvivingNeighbourCache`：仅“所有 toggle 都是 barrier=true”仍不够——在非 A 通道格放块会关闭旧 A 格的开放边界，测试要求 c(p) 1→0 生效、房间重新 SEALED；说明保留了 `minus.size()==toggles.size()` 条件的必要性。
- 32³ 嵌套场景、16³ 反例、16/32/48 及非立方体随机边界差分全部通过（见 §3）。

### 快路径性能

见 §2：修复后 `interior_put` apply p50 0.0387→0.0287 ms、`wall_perblock_build` 1,859→1,768 ms（1.05×，配对复测），A+ 快否定仍触发；`door_close` 1.16×、`shell64` 逐块外壳搭 1.54×。没有为修复 D-01 移除快路径。

## 2. D-05：verify 升级为独立 raw-map oracle

新增 `starbeam-engine/.../SealEngineAudit.java`：

- 只读取 `BinaryStarMap` 的 page states 与 MIXED 页 PASSABLE 位图；**不读 AIndex、群表、c(p)、openValid/openFlag、minX/maxX/allSixHit/isStarClosed 等任何派生状态**。
- 自行重算三条轴的 barrier min/max，得到 `A = passable ∧ 三轴被 barrier 夹住`；自建 6 邻接 BFS 得群、成员、群大小与 canonical partition；由 passable 非 A 邻居及域外独立判定每组 OPEN/SEALED。
- `audit(engine)` 对比 A 成员、群拆分/缺失/额外、成员与大小、`currentPartition()`、逐群 `isOpen`、调用前 verdict cache 快照、`verdictCached`、AIndex 成员、dense 页 c(p) 及非 A 槽位残留、map counters；反射不可用时 fail-closed。
- `SealEngine.verify()` 保留原结构自洽检查，并在末尾强制运行 `SealEngineAudit.audit`；`oraclePartition()` 改为独立 map→A→BFS 的真值编码。

**独立对照证据**：用 git HEAD 的旧 `SealEngine` 跑同一 D-01 场景，旧 `verify()` 返回 `ok=true`，而 `SealEngineAudit.audit` 返回 `ok=false`，明确报告：

```text
engine.isOpen(g=1)=false but independent BFS says OPEN
stale c(p) contribution cache at (1,13,10): cached=0 expected=1
```

修复后同一场景 `audit.ok=true`，`isOpen=true`。`SealEngineAuditTest` 14 项覆盖：全 barrier/全 passable、封闭/开放/多群、32³ 开放背景包围封闭小群、非立方体 48×32×64 跨页群、A+/A− 增量、D-01 反例、空/损坏摘要独立性、篡改 `openFlag`、篡改 c(p)、绕过索引直接改 map。

**性能口径**：按评审意见，verify 低频、准确性优先，未做缓存。深校验 O(体积)+O(A) 内存；200³/7.76M A 一次 verify 约 5–17 s（随机器/堆变化）；调试/CI 时给足堆（7.76M A 建议 ≥2g；R512 使用 4–6g）。深度 verify 不在热路径，性能表中的 apply/total **不含 verify**。

## 3. 其余缺陷与性能修复

### D-03 BinaryStarMap 摘要

`fillAllBarrierSummary()` 统一用于构造与 `resetAllBarrier()`：全 barrier 时每条线 min=0、max=size-1；`resetAllPassable()` 与 `rebuildSummariesFromPages()` 共用 no-barrier 摘要。`rebuildSummariesFromPages()` 对全 barrier/全 passable 直接 O(lines) 返回。`installPages` 改为先完整校验后写入，非法归档不会留下部分安装。`MapApiProbe` 默认构造即 `columnMask=63`、`allSixHit=true`，直接挖 3³ 腔（不调用 `rebuildSummariesFromPages`）A=27、SEALED。

### D-04 溢出自动全量重建（方案 B）

**队列长度**：`StarbeamRuntime` 使用 `ArrayBlockingQueue(queueCapacity)`，默认 **64/region**（`--queue n`、构造参数可调），另加一个 worker 正在处理的 in-flight 批次；1024 是单地图每轴最大尺寸。容量 1 仅用于反馈探针。

实现：
- 溢出：`OVERLOADED` + `QUEUE_FULL`；fence generation/revision；被清队列、已取走未提交的 Apply、以及触发溢出的提交，future 以 `RuntimeFailureException` 异常完成（`causeCode=QUEUE_FULL` 等），不悬挂。
- 自动全量重建：可注入 `RecoveryBaselineSource`；Standalone 注入 `VirtualWorld` 当前状态重建；PlatformHost 注入 world/oracle 重建；无 source 时使用当前 map 深拷贝回退并给出 `recoveryWarning()`。重建在独立恢复线程执行，不持 runtime lock，带超时；失败/超时转 `FAILED` 并暴露 `AUTO_RESYNC_FAILED/TIMEOUT`，仅允许显式 resync/recover 兜底。
- 重建期间 `RESYNCING`：查询 `Pending(RESYNC_REQUIRED)`；上层可查 `resyncingRegionIds()`、`recoveryWarnings()`、`statusLines()`；新提交在容量允许时排入 Resync 之后的队列，重建完成后按序应用；队列再满返回 `OVERLOADED(QUEUE_FULL_DURING_RESYNC)` 并继续一次恢复；只有一次在途重建，避免重试风暴。
- 用户暂停期间自动重建延后到 resume，手动 resync/recover 仍可在暂停时处理；显式 `resync`/`recover` 保留兜底。

反馈 `RuntimeOverflowProbe` 输出（容量 1）：

```text
submit1=ACCEPTED rev=1 cause=null
submit2=OVERLOADED rev=2 cause=QUEUE_FULL
submit3=ACCEPTED rev=3 cause=null
after overload: status=RESYNCING accepted=3 applied=0 queue=1 overloads=1
300ms after resume: status=RUNNING accepted=3 applied=3 queue=0
next submit: ACCEPTED; query after resume: Current[... epoch=2 ...]
```

`StarbeamRuntimeTest` 10 项（容量 1/2、暂停/运行中溢出、future 异常、重建期间入队、再次溢出、注入 source/fallback、失败/超时、显式 resync 抢占、暂停 depth）；`HeadlessBridgeTest` 6、`StandaloneCoreTest` 9、`PlatformHostTest` 13 等全部通过。

### D-06 / D-07 / D-08

- **D-06**：`isA(long/int)`、`groupOf(long/int)`、`groupsTouching` 先 `map.contains`；越界返回 `false/-1/空数组`，禁止 10 位掩码别名与 AIOOBE。
- **D-07**：`applyChanges` 先按坐标 last-write-wins 归一化（单 change 走无 map 快路径，批量用 LinkedHashMap 按最后出现排序），再过滤与初始状态相同的项；`actualToggles` 为 distinct 实际改变格数，`changes` 保持输入条数。反馈探针列表最后一项是 `barrier`，因此按 last-write-wins 正确 final 为 `barrier=true`，而旧值 `actualToggles=2` 已降为 1（探针第 16/18 行标签写 `last=passable` 与其输入列表不符）；另用 `[barrier, passable]` 验证 last=passable → final passable、actualToggles=0。`DupFuzz` 20×150 全过。
- **D-08**：`pauseWorker()/resumeWorker()` 改引用计数 depth（保留 `paused` 字段兼容反射），新增 `isWorkerPaused()/workerPauseDepth()`。`saveGroupArchive/saveSbm/loadGroupArchive` 内部嵌套暂停；`loadSbm` 替换 runtime 时重放原 depth；`buildBaseline` 重建 runtime 时同样重放。`PauseSaveProbe` 三项均 `paused=true`。

### P-01 / P-02

- P-01：`rebuildIndexFromMap` 对 `passableCount==0` 或 `barrierCount==0` 立即返回；稀疏 passable（≤3M）按页/bitmap 枚举；全实心 1024³ `summary+rebuild` **3,176 ms → 4.26 ms（746×）**。同时 `rebuildSummariesFromPages` 均匀域快速返回（旧 ~0.9s → <1ms）。
- P-02：仅收集受影响的旧 group（generation stamp），只对这些 group 快照 `wasOpenValid/wasOpenFlag/oldSizeSnapshot/minusCount`；不再复制与历史 `nextGroupId` 同阶的 5 个数组。manydetail N=256（2,048,383 个单格 A/群）：**barrier→passable 9.804→0.018 ms（545×）**、**passable→barrier 21.301→0.027 ms（789×）**；构建 862.8→900.4 ms 同量级。

性能复测总表见 [perf/SUMMARY.md](perf/SUMMARY.md)、原始数据 [perf/](perf/)。

本轮 isOpen 表的对照是上一轮已优化的 F5F9（相对初始基线的 25 ms→亚毫秒收益见上一份 `isopen-opt/REPORT.md`）；修复 D-01 后这些收益保持：`isOpen` p50 仍为 0.0001–0.02 ms，`interior_put`/逐块砌墙等快路径仍在，`shell64` 逐块外壳搭 1.54×、`shadow_break`/`shadow_repair` 1.06×/1.18×、`door_close` 1.16×。`wall_batch_build` 的 ±6% 波动来自 apply 的候选扫描与机器波动（两次配对 1.02× / 0.94×），其 isOpen 仍为 0.01 ms。

## 4. 内部压力测试（在反馈之外）

新增测试与外部探针总计：

| 测试 | 内容 | 结果 |
|---|---|---|
| `SealEngineBoundaryDifferentialTest` | 16³ / 32³ / 16×32×48，边界强化、A 邻格、重复矛盾、结构化空腔；每批独立 A 全扫描 + 空气 BFS + 深 verify | 通过 |
| `SealEngineNestedCavityStressTest` | 48³ shell200 风格大盒 + 边界隧道开放 → 开放群内造 7³ 屏障盒/5³ 闭合腔；破坏内壁（合并开放）、重封（split）、腔内放块、双闭合腔独立判定 | 通过 |
| `SealEngineFeedbackRegressionTest` | D-01 反例、32³ 边界/内部开放隧道、内部封闭快否定、放块关闭开放通道、D-06、D-07、P-01、P-02 | 通过 |
| `SealEngineAuditTest` | raw-map oracle 独立性与 14 类负向/正向校验 | 14/14 |
| `BinaryStarMapSummaryTest` | 默认/重置/安装/非立方体/随机摘要一致性 | 14/14 |
| `SealEngineBoundary...` 等 engine 套件 | 全部 26 个测试类 | **187 tests, 0 failures** |
| 全 reactor | core 9、reference 12、engine 187、bridge 20、standalone 28、paper 12、platform 35 | **303 tests, 0 failures/errors** |
| 反馈探针 | CounterexampleClean、MapApiProbe、BoundsProbe、DupChangeProbe、RuntimeOverflowProbe、PauseSaveProbe | 全部按修复后语义通过（Dup 标签说明见 D-07） |
| FuzzContinue | default 3,000 + tinyGroupCells=1 1,440 + =1e8 1,440 + default 800，加修复后早期 3,040 批 | **9,720 批，0 failures** |
| DupFuzz / ArchiveFuzz / FuzzOracle | DupFuzz 20×150；ArchiveFuzz 820 次归档往返；FuzzOracle 8×100 | 全部通过 |

> 嵌套场景说明：R512³ 的圆心在 open-world 中是“六向被三环挡住”的额外星闭格；其“开放大群包围内部闭合小群”的拓扑与 48³ shell200 风格大盒完全同构。48³ 测试按同一动机构造并覆盖破坏/放置/重封全过程；不需要在单元测试中实际物化 28M A 的 R512³。R512 的 r=32、假分裂、R512³ 既有测试与实现保持不变并通过。

## 5. 交付与复跑

- 修复后 standalone：`starbeam-standalone/target/Starbeam-1.1-standalone.jar`（445,870 B，SHA-256 `BFD81F0F29E45A289716108DBB96171D4E2DE43CD887EF10588AA1D7E9A6D34C`）；`smoke` 38/38 通过。
- 本地回执副本：[Starbeam-1.1-standalone-fixed.jar](Starbeam-1.1-standalone-fixed.jar)。
- 复跑命令与文件说明：[TEST_MATRIX.md](TEST_MATRIX.md)。
