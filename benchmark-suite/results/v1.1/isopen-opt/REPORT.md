# `isOpen` / 分裂 / 破块快否定优化实测（2026-12-24，本地）

> 纯 Java `SealEngine`（standalone；无 Paper / 服务端 / tick）；本地改动，**未推送**。
> 基准：同一 `IsOpenSplitBench` / `Round2Bench` 场景定义与 n；旧 jar `C85D464C…9747` 对比新引擎 `starbeam-engine/target/classes`。

## 0. 结果速览

对比上一轮干净基线（旧引擎 `C85D464C…9747`，本机较快窗口；完整表见 [COMPARE.md](COMPARE.md) 与 [comparison.csv](comparison.csv)）：

| 操作 | 旧 total 总计 (ms) | 新 total 总计 (ms) | **total 倍率** | 旧 isOpen p50 → 新 p50 (ms) | isOpen 总计倍率 |
|---|---:|---:|---:|---:|---:|
| shell200 室内放 1 格 A−1 | 48.7 | 12.8 | **3.80×** | 0.0002 → 0.0001 | 2.3× |
| shell200 室内拿走 1 格 A+1 | 25,132.7 | **5.3** | **4,727.3×** | 25.1887 → **0.0001** | **327,115×** |
| shell200 外壳挖 1 格（阴影 198 A−） | 25,030.4 | **1,381.7** | **18.12×** | 23.6590 → **0.0077** | **872.7×** |
| shell200 外壳补回（阴影 198 A+） | 24,349.8 | **357.9** | **68.03×** | 24.2294 → **0.1909** | **115×** |
| shell200 门洞关闭（大群分裂） | 26,833.2 | **511.3** | **52.48×** | 25.4860 → **0.0002** | **54,700×** |
| shell200 门洞打开（大群合并） | 25,625.1 | **20.9** | **1,224.1×** | 25.4641 → **0.0001** | **220,586×** |
| shell200 整面隔墙逐块砌 (39,204 步) | 543.6 | 547.2 | 0.99× | 0.0000 → 0.0000 | 16.5× |
| shell200 整面隔墙逐块拆 (39,204 步) | 1,224,538.7 | **185.5** | **6,602.9×** | 27.1367 → **0.0001** | **439,499×** |
| box32 随机改动 (1,500 步) | 29.2 | **15.0** | 1.95× | 0.0001 → 0.0002 | 19.0× |
| shell64 随机改动 (600 步) | 9.7 | 11.6 | 0.84× | 0.0003 → 0.0004 | 0.7× |
| shell64 逐块外壳搭 (23,064 步) | 1,630.8 | **683.3** | **2.39×** | 0.0000 → 0.0001 | 30.8× |
| shell64 逐块外壳拆 (23,064 步) | 2,227.3 | **1,535.5** | **1.45×** | 0.0000 → 0.0000 | 182× |
| shell200 整面隔墙整批砌 (30 轮) | 11,011.7 | 10,696.7 | 1.03× | 28.6387 → **0.0059** | **4,444×** |
| shell200 整面隔墙整批拆 (30 轮) | 1,580.2 | **803.7** | **1.97×** | 29.7275 → **0.0061** | **4,461×** |

**最重要的变化**：原先由冷 `isOpen` 主导的大群操作，`isOpen` 从 23–27 ms/次（上一轮干净基线）降到 **亚微秒到毫秒级**；`total` 最大改善 **6,603×**，`shell200` 室内 A+1 改善 **4,727×**，外壳破/补 **18× / 68×**，门关/开 **52× / 1,224×**。逐块砌/整批砌、`shell64` 随机等原先 `isOpen` 很小或 apply 扫描主导的项，total 改善较小或基本持平（0.84–2.39×）；其中 `shell64 随机` 的 16% 回退与 `wall_perblock_build` 的 1% 回退是 apply 侧小开销或测量窗口噪声，详见 §4、§7。

> **关于窗口与交叉验证**：2026-12-24 中段机器曾整体慢 2–3×（同一旧 jar 的 wall build apply p50 从 0.024 升到 0.038 ms、full suite 变慢约 3×），随后恢复。主表取**恢复后窗口**新引擎完整套件（`summary_all_wide.csv`）对比**上一轮干净基线**（`../isopen-split/summary_all_wide.csv`，同机旧引擎）。另外保留了一份慢窗口中**旧 jar 与新引擎逐项 paired** 的复测（`baseline/`；未计入主表）：paired 下 `interior_remove` 5,319×、`shadow_break` 19.6×、`door_close` 54.7×、`door_open` 1,255×、`wall_perblock_destroy` 2,337×、`wall_batch_build` 2.46×、`wall_batch_break` 5.37×，方向与主表一致。`wall_perblock_destroy` 旧版 20+ 分钟未重跑，旧值即上一轮干净基线。全量证据：[summary_all_wide.csv](summary_all_wide.csv)、[baseline/](baseline/)、[AUDIT.txt](AUDIT.txt)、[comparison.csv](comparison.csv)。

## 1. 本轮改了什么

核心文件（仅本地）：

- `starbeam-engine/.../AIndex.java`：新增 `hasContribCache(page)`（区分 dense 页有 c(p) 缓存 / sparse 页无缓存）。
- `starbeam-engine/.../SealEngine.java`：
  - 每 block 的 c(p) 汇总：`blockOpenKnown[b]`（已知正贡献 A 格数）、`blockUnknown[b]`（c(p) 未知的 A 格数）；重写 `isOpen(g)` 的快/慢两层扫描；维护点覆盖 baseline rebuild、页面 reblock、A+ incremental add、A− detach、c(p) 失效。
  - A+（barrier→air，“破坏方块”）单格快否定 `preservesSealedOnBreak` + `fastBreakSealed`，以及多格批量版本 `fastBatchBreakSealed`；配套跳过被证明 c(p) 不变的失效扫描。
  - 纯 A−（把 A 格放成 barrier、无新 A）时跳过 7 格邻域的 c(p) 失效，只从 block 汇总中扣掉被删格。
  - barrier-only 放置（`placementBatch`，即使 elsewhere 产生新 A）时，旧 SEALED 群即使分裂/缩小也继承/保留 SEALED verdict cache。
  - 单格 A− 真实分裂的两路短路：`floodBlockGraphSingleCell` + `commitTwoWaySplit` + `twoWayShortCircuits` 计数器。
- `starbeam-standalone/.../R512Torus.java`、新 `R512TripleTorus.java`、`ExtremeBench.java`、`StandaloneMain.java`、相关测试/README：R512 全部改用管半径 32（R=479），新增环内隔墙假分裂、R512³。
- 新增回归测试：`SealEngineOpenSummaryTest`、`SealEngineBreakFastPathTest`、`SealEngineSplitShortCircuitTest`、`SealEngineBatchBreakFastPathTest`；更新 `SealEngineFloodTest` 的短路后 visited 期望（详见 §5）。

## 2. 每 block 的 c(p) 汇总（页/边界思想）

**为什么不是单纯 per-page 计数**：一个 16³ 页可同时包含多个群（不同 ownership block）；如果页上某群的 open 贡献使页总和 >0，仅凭页汇总会把同页的 SEALED 群误判为 OPEN。页总和只能当剪枝提示，**正确的归属单位是页内局部连通块（block）**。本轮因此实现 block 级汇总；群的 block 链表本身就是它的“边界块列表”，汇总为零的块被整体跳过。

字段与语义：

- `blockOpenKnown[b]`：该 block 中 c(p)>0 且已缓存的 A 格数（存在正贡献 ⇒ 该群必 OPEN）。
- `blockUnknown[b]`：该 block 中 c(p) 尚未知（-1，或 sparse 页没有 per-cell cache）的 A 格数。
- 两者都为 0 ⇒ 该 block 的 c(p) 全为已知 0，**证明无开放贡献**，isOpen 不读任何单元格。
- `isOpen(g)`：先看是否缓存；然后第一遍只扫 block 计数，有 `blockOpenKnown>0` 立即 OPEN；否则第二遍只进入 `blockUnknown>0` 的 block，逐格算 `contribution(p)`，dense 页回填 c(p) 并同步减 unknown/加 known；全为 0 才返回 SEALED。sparse 页（<24 A 格的页）保持 unknown，每次按原路径重算（规模有界）。

维护（均已实现并测试）：

- baseline `rebuildIndexFromMap` / archive import：reblock 后按页建立汇总。
- `invalidateContribCell`：旧的已知 c≥0 变未知时，已知正贡献减 `blockOpenKnown`、`blockUnknown++`；已未知不重复计数；非 A / sparse 无影响。
- `dropCellContribution`：A− detach 前按旧 c 状态扣减所在 block。
- `reblockPages`：重新分区时在创建新 block 的同一次遍历内直接汇总 c(p)（无二次扫描）；`incrementalPageAdd` 时按被并入的旧 block 汇总相加，新 A 格计 unknown（不需要重扫整页），这是之后 A+ 场景 apply 不再回退的关键。
- 任何 split/merge 只搬 block，汇总随 block 走，无需转移或重算。

**实测**：`shell200` 大群冷 `isOpen` 从旧 80–100 ms（本轮窗口）降到：

- 已缓存：0.0002–0.002 ms（O(1)）。
- 失效但只需少量 block resolve（shadow break / repair、batch）：p50 0.02–0.8 ms。
- 极少数 cold residue：如 `door_close` 为 0.0018 ms（缓存继承，不再扫）。

## 3. 破坏方块（A+）的快否定、放置分裂继承与纯 A− 优化

### 3.1 破坏方块（barrier→air，A+）单格快否定

充分条件：被破坏格 v 的 6 个面邻格**全部在域内**，且每个邻格要么是 barrier，要么属于一个 `openValid && !openFlag`（已缓存 SEALED）的群；至少一个邻格是 A 格。在该条件下：

- v 破坏后必然成为 star-closed A（各方向要么邻 barrier，要么穿过 SEALED 群最终碰 barrier）；
- 所有旧 A 格的 c(p) 不变（barrier 与 A 邻格对 c(p) 的贡献都是 0）；
- 相邻的 SEALED 群合并后仍 SEALED；
- 经 `plus=={v}, minus==empty` 的候选评估确认后，直接恢复 `openValid=true, openFlag=false`，并计数 `fastBreakSealed`。

非条件（OUT / 邻域有 passable non-A / 邻群 OPEN 或缓存无效 / 无 A 邻格 / 多格混合）一律走原精确路径；`setFastNegationEnabled(false)` 只关闭原 A− 26-shell 快否定，不影响此 A+ 路径（测试已覆盖）。

### 3.2 多格批量破坏

纯 passable 批（barrier→air）中若**每个 toggle 都成为 A**（plus.size==toggles）、`minus` 为空，且每个新 A 的 6 邻格都是 barrier（含被 toggle 的）或已缓存 SEALED 群的 A，则整批只填内部空腔/合并 SEALED 群，所有含新 A 的群仍 SEALED。落盘后将这些群置为 SEALED-cached，计数 `fastBatchBreakSealed`。它覆盖了整面隔墙整批拆（39,204 格），使 `isOpen` 从约 100 ms/轮降到约 0.007 ms/轮。

### 3.3 纯 A− 移除 / 放置的无效 c(p) 失效跳过

若本批全部 toggle 都作用在旧 A 格上（`plus` 空、`minus` 覆盖所有 toggle）：把 A 格换成 barrier 不会改变任何幸存 A 格的 c(p)（旧 A 邻格与新 barrier 邻格都是 0 贡献）。因此跳过 7 格邻域的 `invalidateContribAround`，只需在 detach 时对 removed 格做 `dropCellContribution`。这一条让纯放屏障路径（室内放块、逐块砌墙、随机室内放置）的 apply 也变快。

### 3.4 barrier 放置导致的分裂继承 SEALED

`placementBatch`（全部 toggle 都是 barrier 放置）中，旧 A 只可能缩小/分裂，不会新增 passable 边界；旧 SEALED 群的每个分裂子群仍 SEALED。实现上不再只对“规模不变”的群复用缓存：

- invalidation 阶段对 `wasOpenValid && !wasOpenFlag` 的旧群保留缓存；
- `floodBlockGraphSingleCell` / `floodBlockGraph` / `floodTiny` 的 split 子群以及 `commitTwoWaySplit` 都继承 `keepSealed`（同时也保留一个修复：`placementBatch` 即使 elsewhere 产生了新 A 也成立；新 A 不可能邻接旧 SEALED 群）。

`wall_perblock_build` 最后合拢步、`door_close`、`wall_batch_build` 的 `isOpen` 冷扫描因此消失（0.0001–0.0018 ms 级）。

### 3.5 当前引擎里 A+ 的拓扑路径

当前 Path B 引擎的 A+（破坏方块）本来就不跑 flood：`addA` 只做新格连通分量、相邻群 union、`incrementalPageAdd` 页内 union-find/块追加，分裂不会在 A+ 发生。原先 A+ 的 25 ms 成本完全来自 `isOpen` 的 c(p) 扫描，而不是拓扑洪水；本轮把这点从“每步必付”变成缓存/快否定 O(1)。A− 放置的快否定（26 邻域充分条件）沿用原 `fastNegates`，本轮未改其数学条件。

## 4. 单格两路分裂短路（SS-CR）

实现 `floodBlockGraphSingleCell`：

1. 收集被删格 v 的存活面邻格所属 block 作为 seeds（≤6，去重）；每个剩余连通分量必含至少一个 seed。
2. 从最小的 seed block 出发，单源完整探索分量 C1；若途中发现全部 seeds，则无分裂（early stop）。
3. 若 C1 完整后剩余 seed 数 `|U|==1`，则剩余部分必为一个分量 ⇒ **恰好 2 个分量**，直接短路，不探索对侧。
4. 若 `|U|>=2`，只对 U 作多源 block 图 DSU；一旦 U 全部连通（CRC）同样短路为两路；若 U 探索耗尽仍为多类，则按完整分区返回多路结果（十字/四路/多房场景不会被误短路）。
5. `commitTwoWaySplit` 只搬 block，不重写格子/邻接；最大侧保留旧 gid（平局保留 C1）；保留 `keepSealed` 继承。

测试覆盖：四向十字（4 群、`twoWayShortCircuits=0`）、页角十字、小帐篷（短路径 C1 仅 18 格）、多剩余 seed 的 CRC、等大两瓣（`keepC1` 分支）、重复关/开门、无分裂 fast-negation miss 回滚、tiny 精确路径。`SealEngineFloodTest` 的 `door_close` 由 5,508 visited 变为 **2,592**（只探索 2,592 侧；余 2,916 侧隐式视为整体），并断言 `twoWayShortCircuits=1`。

实测：`shell200` 门洞关闭 apply p50 2.676 → **1.637 ms**（本轮窗口），total 91.96 → 1.68 s；整批/逐块墙与其它 split 场景见 §0。

## 5. 正确性证据

- **完整 Maven reactor**：`mvn -o -q test` 通过；surefire 合计 **218 tests，0 failures/errors**：
  - core 9、reference 12、**engine 141**、bridge 20、standalone 24、paper 12。
  - engine 新增：`SealEngineOpenSummaryTest` 8、`SealEngineBreakFastPathTest` 15、`SealEngineSplitShortCircuitTest` 9、`SealEngineBatchBreakFastPathTest` 2；原 `SealEngineFloodTest` 14（更新短路 visited 断言）；R512 测试 9。
- `SealEngineOpenSummaryTest` 在每个随机步骤对比每个 live group 的 `isOpen` 与 `boundaryOf(g).passable>0`，并用反射校验 `blockOpenKnown/blockUnknown` 与实际 c(p) 缓存；含混合 owner 页、A+/A−/shadow、全屏障分裂缓存继承。
- `SealEngineBreakFastPathTest`：15 项快否定对抗测试 + 随机差分（fastNegation on/off）；额外 out-of-repo fuzz（~300 maps × 120–180 mixed edits）无不一致。
- `SealEngineSplitShortCircuitTest`：四路、页角、小帐篷、CRC、等大两瓣、no-split rollback、tiny；每个 checkpoint `verify()` + `oraclePartition()` 相等。
- **独立 isOpen 对拍**（[logs/open_audit_boundary.log](logs/open_audit_boundary.log)、[logs/open_audit_shell64.log](logs/open_audit_shell64.log)）：
  - shell200 9 个代表态 ×3 reps：`isOpen` 与 `boundaryOf.passable>0` 27/27 一致；完整 B 物化仍约 490–550 ms（当前慢窗口），而冷 `isOpen` 多数 0.003–0.06 ms（shadow break/repair 在“无预热 fresh state”约 60 ms，因为首次 resolve 初始 unknown；工作负载中 warm 后 p50 0.02/0.8 ms）。
  - shell64 逐块生命周期：build 3,844 有群状态、destroy 3,843 有群状态，累计 7,687 次边界对拍，**0 mismatch**，verify 两次 true。
- 基准 raw 审计：132,696 条（10 个 case 的 14 个操作），`AUDIT.txt` 全量重算 summary 匹配、时间恒等、cache 后全部 group 有 verdict、固定期望 0 失败；最终 `verify()` 全部通过。

## 6. R512（半径 32 / 假分裂 / R512³）

### 6.1 单环：`R=479, r=32`，outer=512（保留 1 格壳）

- A = **9,689,320**；open-world 壳 barrier = **524,544**；z=511 切割面 = **6,456**（内 x=1..64 3,228 + 外 x=959..1022 3,228）。
- **假分裂（环内隔墙）**：外截面 `z=511, x>512` 3,228 格 → 墙的两端经环另一侧连通：A=9,686,092，**1 群、splits=0**；engine 256.86 ms / wall 267.07 ms；恢复 3,228 格 10.72 ms。所有 verify/oracle/sample 通过，heap ~262 MB。
- **真分裂**（z=511 全截面 6,456 格）：A=9,682,863，**2 群 [4,838,203, 4,844,660]、splits=1**；engine 66.34 ms / wall 69.05 ms；恢复 26.20 ms。单格 A− 0.268 ms，单格 A+ 0.255 ms。
- 结果文件：[r512/r512-open-test.csv](r512/r512-open-test.csv)、[r512/r512-open-test.md](r512/r512-open-test.md)、[r512/r512-open-test.log](r512/r512-open-test.log)。

### 6.2 R512³（三正交环）

- 三个环 XY/XZ/YZ，同中心 (511.5,511.5,511.5)，R=479/r=32；每个 9,689,320 A，两两交叠 350,528，三重交叠 0，并集 **28,016,376 A**；6 个交点。
- **必须使用 barrier-default solid-rock**：open-world 薄壳（passable-default + 1-cell shell）会让三环之间 11,151,336 个开放空气格被星闭包误纳入 A，得到 39,167,712，分支/切割预期不再对应 28.0M 环并集；因此 `extreme-cube` 用 solid-rock（仅并集 A 为 passable）。该修正已写入设计/README。
- **junction 假分裂**：去掉全部 XY∩XZ 交叠 350,528 格 → A=27,665,847，**1 群、splits=0**（经 YZ 环连通）；engine 2,625.9 ms / wall 2,777.5 ms；恢复 596.9 ms。
- **真切割 z=511**：192,580 格 → A=27,823,795，**2 群 [13,815,608, 14,008,187]、splits=1**；engine 1,347.8 ms / wall 1,419.5 ms；恢复 268.9 ms；单格 A− 1.49 ms，单格 A+ 0.26 ms。
- baseline A=28,016,376、1 群；engine rebuild 23.35 s / wall 24.27 s；heap ~780–803 MB（-Xmx5g）。完整 7 阶段：verify/oracle/sample 全部通过。
- 结果文件：[r512/r512-cube-test.csv](r512/r512-cube-test.csv)、[r512/r512-cube-test.md](r512/r512-cube-test.md)、[r512/r512-cube-test.log](r512/r512-cube-test.log)。

> 说明：R512 数据是 agent 在 standalone jar 重建后跑的 bounded runs（ring `--samples 2000` 37.14 s；cube `--samples 200` 129.17 s）。未重跑 full 20k-sample/resync/both-world；`starbeam-standalone/results/r512-*` 仍是历史 r=16 文件，README 已标 historical。R512³ 分析/小引擎测试已验证 12 群（全 pair 交叠 1,051,584 去掉）与 6 群（isolate XY 701,056 去掉）等深探针，未接 CLI。

## 7. 仍然值得继续的方向（按收益排序）

1. **`shell200` 整面隔墙整批砌**：分段 show `scan` 约 1,000 ms/轮、`ownerFlood` 约 80 ms、`reblock` 约 35 ms、isOpen 已 0.007 ms；整批 build 总耗时仍由 39,204 个 placement toggle 的候选扫描主导。下一刀是候选扫描（本次未改）；split/isOpen 已经不是该场景瓶颈。
2. **`shell64` 逐块外壳拆 / 随机放置**：前者 total 1.45×（apply p50 0.0024→0.0031 ms），后者 total 0.84×（apply 0.0116→0.0135 ms）；都是 apply 侧 c(p) 汇总维护的少量代价。可把 A−/reblock 路径的 counters 进一步增量化，让这些已无大 `isOpen` 收益的项至少回到 baseline。
3. **`bDirtyGroups` 计数语义**：目前仍把“cache 被保留/继承”的群计入 dirty（为兼容旧测试/文档）；`verdictCached` 才是权威。可把该指标改成真正需要重算的群数，减少诊断误导。
4. **R512**：full 20k-sample、resync 与 near-split CLI 阶段；R512³ 深探针（12/6 群）可作为可选测试阶段。
5. **可选**：group 级 `openBlockCount/unknownBlockCount` 或 dirty block 列表，把 `isOpen` 的 O(#blocks) 初扫再降到 O(1)（当前已是微秒级，收益有限）。

## 8. 复跑与文件

- 对比表与生成脚本：[COMPARE.md](COMPARE.md)、[comparison.csv](comparison.csv)、[compare.py](compare.py)
- 新引擎全量汇总：[summary_all_wide.csv](summary_all_wide.csv)、[summary_all_long.csv](summary_all_long.csv)、[TABLES.md](TABLES.md)、[AUDIT.txt](AUDIT.txt)、[raw/](raw/)、[summary/](summary/)、[logs/](logs/)
- 同窗口旧基线：[baseline/summary/](baseline/summary/)、[baseline/raw/](baseline/raw/)、[baseline/logs/](baseline/logs/)（`wall_perblock_destroy` 旧值来自 `../isopen-split/`）
- R512：[r512/](r512/)
- 设计推导（本地留档）：[design/fastneg.md](design/fastneg.md)、[design/page-boundary.md](design/page-boundary.md)、[design/split-short.md](design/split-short.md)、[design/r512.md](design/r512.md)
- 运行命令：[PROTOCOL.md](PROTOCOL.md)
- 基准脚本：[run-case.ps1](run-case.ps1)、[run-baseline-case.ps1](run-baseline-case.ps1)、[analyze.py](analyze.py)；源码副本/依赖同 `isopen-split/src` 与 `bench-round2/Round2Bench.java`

**环境**：Windows 11，i5-1340P / 16 logical CPUs，OpenJDK 21.0.4 Zulu，`-Xmx1g -XX:+UseSerialGC`（R512 另行 `-Xmx4g/-Xmx5g`）。2026-12-24 机器状态波动明显（同旧 jar 的绝对时间可差 2–3×）；paired A/B 与相对倍率是本报告的主要依据，绝对值与复跑时间请一起看。
