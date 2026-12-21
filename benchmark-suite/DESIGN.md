# Starbeam vs 太空模组气密算法：基准设计（v1 工作稿）

> 2026-12-20。目标：在同一台机器、同一套几何与同一流程下，比较 Starbeam 的增量气密群索引与太空/氧气模组的密封判定算法；同时保留实机 Paper/模组服务端的验证。  
> 原则：公平、可复现、可反驳。**不预设赢家**；若模组更省，如实记录并分析原因。数字必须来自本机 `harness` 与 `servers`；性能自测不是独立第三方认证。

## 1. 两条证据线

### A. Kernel benchmark（主比较，纯计算、同 JVM 规则）
把每个模组的“密封判定核心循环”按其公开源码语义做成 **faithful pure-Java port**（保真移植），与**真实 Starbeam engine** 在同一个进程/同一几何/同一操作序列上运行，排除 Minecraft 世界读取、网络、渲染、实体、内存分配等共同噪声。  
- 每个 runner 使用其原实现的数据结构与预算/调度语义（注明哪些是近似：所有模组都以整格 BARRIER/PASSABLE 代替逐面形状，因此该基准对逐面模组是**偏有利**的简化；真实模组只会更贵，不会更便宜）。
- 同步产生 `results/kernel/*.csv` 与 `results/summary-kernel.md`；报告必须标注“算法核基准，不是模组 jar 端到端”。
- 同时跑 **Naive BFS**（每编辑从源点重扫、无上限）作为“最朴素洪水算法”参照，用来回答“Starbeam 是否真的比朴素洪水快/慢、为什么”。

### B. Live benchmark（实机端到端验证）
- **Starbeam 插件**：Paper 1.20.1 测试服 + Starbeam 1.0 插件 + 基准驱动插件（或 Spark/内置 perf）；至少验证冷启动、结构生成、一次/多次编辑、查询与内存。
- **模组服务端**：优先 **Galacticraft 5（Fabric 1.21.1）** 与 **Northstar Redux（Forge 1.20.1）**；如时间允许加入 **Ad Astra（NeoForge 1.21.1）** 或 beyond-oxygen。  
- 实机只测模组真正会付出的成本（tick 总时间/方法 CPU 采样/扫描执行时间），并在报告里与 kernel 互相对照；实机设置、模组版本、mods 列表、世界、命令、原始日志都保留。
- 如果某模组无法在本机启动/驱动，诚实列出原因；不能用“没跑”的数据替代“跑过”的数据。

## 2. 几何基准（由 harness 程序生成；JSON 元数据由 harness 导出）

统一约定：`interior` 是可通行格集合（含 plug 位置）；`plugs` 是原本属于 interior、但作为 BARRIER 的格子；`barrier` = 在 interior 外、与 interior 面相邻（6 邻）的“蒙皮”格 ∪ plugs。`region` = interior+barrier 的轴对齐包围盒；Starbeam 的星图再向每侧加 `PAD=2` 的 passable 空间（便于表现泄漏到外部）。模组 runner 的外部世界视为无限空气（除 barrier 集合外都可通行），因此开洞后它们会真的冲到自己的预算上限再失败——这与真实游戏一致。

| 名称 | interior 定义 | 说明 / 目的 |
|---|---|---|
| `box5` | 5×5×5（125 格） | 极小房间，最低开销 |
| `box8` | 8×8×8（512） | 小房间 |
| `box10` | 10×10×10（1,000） | 接近 GC5 单 sealer 1024 上限 |
| `box12` | 12×12×12（1,728） | 接近 beyond-oxygen 2048 |
| `box16` | 16×16×16（4,096） | 接近 Northstar 4096 |
| `box18` | 18×18×18（5,832） | 接近 Ad Astra 6000 |
| `box32` | 32×32×32（32,768） | 超过所有模组默认上限，Starbeam 规模层 |
| `shell64` | 外层 64³、内部 62³（238,328） | 大规模；Starbeam/O(1M) 级测试 |
| `shell128` | 外层 128³、内部 126³（2,000,376） | 极端体积 |
| `shell200` | 外层 200³、内部 198³（7,762,392） | 用户“极限”场景；Starbeam 可承载，模组会超限 |
| `hall_x` / `hall_y` / `hall_z` | 63×7×7 / 7×63×7 / 7×7×63（3,087） | 同体积，跨 X/Y/Z 三轴各 63 格；测跨度/各向异性 |
| `sphere9` | 半径 9 的球内格（中心 10.5,10.5,10.5） | 曲面；A/群与 BFS 的差异 |
| `utube` | 3×3 截面的 U 形管（两段 27 长横管 + 一段 27 高竖管） | 弯曲长管、细长结构 |
| `net4` | 四间 9×7×9 房间（中心 (8,8,8)/(32,8,8)/(8,8,32)/(32,8,32) 附近）由 3×3 走廊首尾连成环 | 多房网络；一源封全网；测群与合并 |
| `dumbbell` | 两间 11×7×11 房间，3×3 走廊连接；走廊中点 3×3 断面为 plug | 闭 plug → 两个独立 SEALED 群；拆 plug → 并群；恢复 → 拆群 |

（`net4`、`dumbbell`、`utube` 的精确坐标由 harness 按 `GeometrySpec` 生成；生成后必须用独立 BFS oracle 校验：所有可通行 interior（除 plug）都在源点所在分量内、且该分量不接触区域边界；baseline 报告 interior 格数、barrier 格数、群数/A 数。）

## 3. 模组算法保真移植（kernel）

以 2026-12-20 的源码快照为准（详见 `benchmark-suite/notes/` 或 `outreach/research/raw/`）。所有 runner 输出每 tick 的 `computeMs`、`sealedAtEnd`、`completed`、`note` 等字段。

| runner | 来源 / 版本 | 调度 | 预算/截止 | 移植要点 |
|---|---|---|---|---|
| `starbeam` | Starbeam 1.0 实际 `SealEngine`（`starbeam-project/starbeam`） | 每次编辑立即 `applyChanges`（worker 语义不在 kernel 里；live 另测） | 区域每轴 ≤1024；无物理体积 cap | 用真实 `BinaryStarMap` + `SealEngine`；`applyChanges` 计时；`rebuildIndexFromMap` 计时 baseline；`verify()` 校验 |
| `gc5` | TeamGalacticraft/Galacticraft `b9f02c4` `SealerManager` | 每 20 tick；对每个 sealer 全量 FIFO BFS | 1024 格/sealer；同空间 sealer 预算相加 | 需移植 sealer 合并/预算；整格 tag 模型与 Starbeam 最接近；使用 `O(n)` 队列/visited（原实现为 `ArrayDeque<BlockPos>` + `HashSet<BlockPos>`；移植时使用等价 hash 键） |
| `northstar` | Northstar-Redux `5c32a58` `ProgressiveBlockSealer` | 每 tick 至多 `128` 格（可到 4096）；完成后再等 20 tick；RPM=256 → cap 4096 | `16×RPM=4096` | 逐面遮挡近似为整格；保留分片、visited 父指针、完成判定、每 sealer 独立；idle 也持续扫描 |
| `adastra` | Ad-Astra `45abf0e` `FloodFill3D/OxygenDistributorBlockEntity` | 每 100 tick 一次 | 6000 格 | 六向 BFS；达到 6000 即停；**不是密封证明**，只记录 scan completed；不把“超限”叫 sealed |
| `beyondoxygen` | beyond-oxygen `8678f0f` `HermeticArea.bake` | 有编辑/脏标记 → 下一 tick 整间重 BFS；vent 合并、`LIMIT=max(2048, ventRange)` | 2048 | 逐面/`VoxelShape` 近似整格；一源（中心 vent）；任何方块改动会标脏（因此同材质改动也会重烤）；记录这与 GC5/Ad Astra 的差别 |
| `naive` | 朴素全量洪水（自写参照，非某模组） | 每次有编辑的 tick 从源点重扫；无上限 | 无 | 数组/队列的紧凑实现；作为“最朴素洪水”参照 |
| `oxygensystem`（可选） | OxygenSystem `fab1024` `SealedRoomCalculator` | 手动/边界破坏时；±45、`vis[100]^3`、10,000 上限 | 10,000 | 若时间允许；重点看手动 BFS 代价，不作为主要模组对比 |

**调度/计时的公平口径**
- 若某 runner 在 20 tick 内不扫描（例如 GC5 只在 tick%20==0 扫、Ad Astra 每 100 tick），这些 tick 的 compute=0；但必须在“每 20 tick 稳态成本”或平均每 tick 成本里体现它的周期扫描。
- Starbeam 在空 tick 的 compute=0（没有编辑时不提交）；但 baseline 建索引与内存成本单列。
- 失败/超限的扫描仍计入 compute（例如 GC5 扫描到 1024×sealers 后中止、Ad Astra 走到 6000、Northstar 超过 cap 后报 leak）；记录 completed/leak/sealed 状态。
- 同一几何可对不同 runner 有不同 `sealed` 结果（cap 导致）；不能把“abort/leak”当作“sealed”。

## 4. 工况（workload）

| 工况 | 定义 | 目的 |
|---|---|---|
| `baseline` | 建好几何后，无编辑；Starbeam `rebuildIndexFromMap`；模组各自首次完整扫描/首次 tick 扫描；记录时间、A/groups、interior/barrier 格数 | 冷启动/基线成本；不能只看改动成本 |
| `idle_1s` | 20 tick 无编辑；记录各 runner 的 compute（Starbeam 0；模组按周期扫） | 空闲/稳态成本 |
| `toggle_1` | 顶部中心一个蒙皮格：第 0 tick 拆 → 第 1 tick 补 → 循环；每 tick 1 次编辑；100 tick（大几何 20 tick） | 单格高频、放置/破坏交替；测每编辑代价/延迟 |
| `rate_sweep` | 每 tick r 次不同顶部蒙皮格的 toggle，r ∈ {1,4,16,64}；20 tick 一组；记录总/每 tick/p50/p95 | 高频操作速率变化：低频 vs 高频、批处理合并效应 |
| `batch_wall` | 顶部中心 K 个蒙皮格一次性拆掉（一个 tick），下一 tick 一次性补回；循环 3 次；K ∈ {1,8,64,256}（按可用顶面格截断） | 批处理/大批量破坏；R0/预算耗尽/并拆群 |
| `batch_same_class`（单列） | K 个 interior 的 PASSABLE→另一 PASSABLE、K 个 BARRIER→另一 BARRIER（barrier 位图不变）；K ∈ {64,1024}；单 tick 一批 | “批量改方块类型但不改气密分类”；Starbeam 应跳过引擎；beyond-oxygen 会因事件标脏重烤；GC5/Ad Astra/Northstar 周期扫描不受此影响；naive 若按“任何变化都重扫”会付出 O(room) |
| `dumbbell_plug`（仅 dumbbell） | 一次拆 9 格 plug（并群）→ 下一 tick 补回（拆群）；循环 20 次；另记 Starbeam groups 变化 | 网络的开关/并拆群；A/群/树维护 vs flood |
| `extreme`（shell128/200） | baseline + `toggle_1` 20 tick + `batch_wall` K=64/256（大几何） | 极限体积下的 scaling；模组超限/abort 行为 |

具体执行矩阵：`baseline`/`idle_1s`/`toggle_1` 对所有几何；`rate_sweep`、`batch_wall`、`batch_same_class` 至少对 `box10`、`box16`、`net4`、`dumbbell`，以及 `shell128`/`shell200` 的有限子集；`dumbbell_plug` 仅对 `dumbbell`。harness 可参数化；最终 `results/matrix.csv` 记录实际执行了哪些组合。

## 5. 指标与输出

每个 runner/geometry/workload 至少输出：
- `compute_ms`: 该 tick 内 Starbeam `applyChanges(...)` 耗时或模组扫描/算法耗时（`System.nanoTime`，不含世界访问；GC5 live 除外）；
- `tick`: tick 序号；`edits`: 本 tick 编辑数；`scenario`, `param`（r/K/etc.）；
- `sealed` / `completed` / `leak`：最终状态语义；
- `interior_cells`, `barrier_cells`, `a_cells`, `groups`（Starbeam/all 可算）；`heap_used_mb`（可选）；
- 汇总：总时间、每 edit 平均、p50/p95/p99 tick、扫描次数、每次完整扫描平均、20-tick 稳态成本、convergence latency（若可测）。

结果文件：
```
results/kernel/raw.csv        # 每 run 每 tick 的原始记录
results/kernel/summary.csv    # 每 run 汇总
results/kernel/summary.md     # 自动生成的表（加人工分析）
results/live/*.log, *.csv
results/summary.md            # 最终中文报告（root 写）
```

## 6. 验证与诚实边界

- 几何必须经独立 BFS oracle 校验“baseline 时源点分量封闭、interior 都在该分量”；Starbeam 要对每个几何调用 `engine.verify()`（或在关键阶段）；随机 workload 后做 oracle 对照。
- 每个 runner 先跑 warmup（至少 1–2 次完整轮次），正式记录多次（默认 5 次；大几何 3 次），报告样本数与离散度；同一 JVM 内按 runner 顺序可能受 JIT 影响，最终宜用 `--engine` 分 JVM 重跑（脚本说明）。
- 逐面模组的整格近似会**低估**模组成本；因此若 Starbeam 仍不占优，要如实报告。
- Kernel 不含 Bukkit 事件、世界读取、调度、GC 注册、线程切换、网络、保存等；Live 也不保证完全同条件；两条线结论要分开写。
- 如果星芒在“小房间 + 低频编辑”比模组慢：很可能因为模组只做有限预算的局部 BFS，而 Starbeam 维护常驻全局索引/固定区域并有冷启动成本；报告必须解释，而不是隐藏。
- 如果“最朴素 BFS”比 Starbeam 还快：检查测的是基线重建还是增量编辑，是否把编辑合并/批量、是否包含 JIT/GC、是否漏计数组分配；把差异拆成 algorithmic work vs constant factors。

## 7. 待办（root + teammates）

- [ ] harness 实现 + 几何/工作负载/CSV（root/agent）
- [ ] GC5/Northstar/Ad Astra 等 jar 与依赖下载、服务端目录（agent）
- [ ] Paper/Starbeam live + Fabric GC5 live + Forge Northstar live（root; 视可行性）
- [ ] 跑 kernel 矩阵、多次采样（root）
- [ ] 写 `results/summary.md` 与 `README.md`；更新 `starbeam-project/README.md`
