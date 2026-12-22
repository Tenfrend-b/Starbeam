**简体中文** | [English](REPORT.md)

# 最小上限模组覆盖——全部 17 个形状与编辑场景

**Starbeam 1.1 场景对照 · 模组（`gc5`、`northstar`、`adastra`、`beyondoxygen`）最小上限缺口**  
运行：2026-12-21 18:09:22–18:47:18（Asia/Shanghai），`benchmark-suite`，主机与其他 agent 共享。总墙钟 ≈ 38 min（基线冷启动 4 min；编辑小形状 0.5 min；shell64+128 6 min；基线预热 5 min；小形状 r5 0.5 min；shell200 northstar+adastra+gc5 15 min；shell200 beyond 5 min）。  
数据：[`mincap_all.csv`](mincap_all.csv)（每个引擎 × 形状 × 场景一行）、[`mincap_all_runs.csv`](mincap_all_runs.csv)（每次正式运行）、[`tables/`](tables/)、原始日志 [`raw/`](raw/)、[`summary/`](summary/)、[`logs/`](logs/)。  
本次运行**没有**触碰 Paper、任何服务器、`results/kernel/`、`results/kernel-raised/`、`results/v1.1/`，也没有改 Starbeam 仓库/文档。所有新文件都位于 `results/kernel-mincap-all/` 下（另有一个增量 harness 辅助文件，见 §1）。

**覆盖范围：** 446 个引擎 × 形状 × 场景/参数组合（68 个基线 + 378 个编辑），1138 次正式运行（416 次基线 + 722 次编辑），外加 warmup（不写入 summary/raw）。所有运行均已完成；**无超时、无 OOM**；每个非 `rate_sweep` 运行都收敛（`converged=1`）并以密封结束（AdAstra 没有 sealed 布尔量：设计上 `sealed=0`，`completed=1` = 队列跑干）。`rate_sweep` 有意以泄漏的奇偶状态结束（见 §4）。

## 1. 方法与运行配置

### 1.1 上限（`--caps minimal`）

`cap = max(default, N + 4096)`，`N = geometry.interiorCount`（包含 `dumbbell` 的 9 格插板格）：GC5 默认 1024，Northstar 4096，AdAstra 6000，beyond-oxygen 2048；Starbeam/naive 未改动（本次未运行）。Northstar 保持每 tick 出队 128 格、每 tick 最多检查 4096 次、20 tick 冷却（只有 `maximumSealed` 会上升）。各形状的上限见基线表（§2）以及 `mincap_all.csv` 的 `cap` 列。

### 1.2 Harness、辅助文件与 classpath

- Runner 类 + tick 协议/计时/CSV：未改动的 `bench.Main`（`harness/out`，编译于 2026-12-21 12:25）以及四个模组 port（`Gc5Runner`、`NorthstarRunner`、`AdAstraRunner`、`BeyondOxygenRunner`）。
- **唯一新增的 harness 文件：** [`harness/src/main/java/bench/MinCapExtra.java`](../../harness/src/main/java/bench/MinCapExtra.java)（编译到 `harness/out/bench/MinCapExtra.class`）。原因：现有预设只为四个核心形状和壳实例化 `batch_wall` / `batch_same_class` / `rate_sweep`，所以新覆盖的 11 个形状只能通过 `--preset full` 拿到 `idle_1s`/`toggle_1`。`MinCapExtra` 用同一批包内可见的 `Scenario.idle()/toggle()/batchWall(64,256)/batchSameClass(64)/rateSweep(1,4)/dumbbellPlug()` 构建器生成场景菜单，并**原样调用 `Main.runOne(...)`**（同样的 raw/summary/validation 写入器，同样的计时）。`Main.java`、`Scenario.java`、`Caps.java`、各 runner 和所有旧结果均未修改。
- **Jar 包：** 运行时 `starbeam/starbeam-core/target` 与 `starbeam/starbeam-engine/target` 中只有 `starbeam-core-1.1.jar` / `starbeam-engine-1.1.jar`（2026-12-20 用过的 1.0 jar 已不存在）。因此 classpath 使用 1.1 的 jar。这些运行**只**调用模组 port（`--engine gc5|northstar|adastra|beyondoxygen`）；Starbeam 引擎和 `validate()` 从未被调用（validation CSV 只有表头），所以模组 port 的代码路径与 2026-12-20/21 的运行相同。不要用这些运行来取 Starbeam 数字。
- **JVM：** 每个 JVM 一个引擎，`-Xmx4g -XX:+UseSerialGC`，运行之间做 `System.gc()`（默认 `--gc-between-runs`），`--caps minimal`，所有编辑运行使用 `--settle-cap 300000`（因为 Northstar 的一次 settle 可能需要两整轮推进；默认值 110 会在 shell64/128/200 上截断它）。

### 1.3 Warmup / 重复次数（以及壳基线为何有两轮）

| 分组 | 正式运行（W/R） | 运行次数 | 说明 |
|---|---|---|---|
| 基线，14 个小/中型形状 | W=2, R=5（5 次取中位数） | 5 | `baseline_small_r5_<engine>`；首轮 W=1,R=2 保留为 `baseline_small_<engine>` |
| 基线，shell64/128/200 | W=1, R=1（1 次 warmup 后的正式运行） | 1 | `baseline_shellwarm_<engine>`；首次冷启动 W=0,R=1 轮保留为 `baseline_shell_<engine>` |
| 编辑，14 个小/中型形状 | W=1, R=2（2 次取中位数） | 2 | `edits_small_<engine>` |
| 编辑，shell64 | W=1, R=2（2 次取中位数） | 2 | `edits_shell64_<engine>` |
| 编辑，shell128 / shell200 | W=0, R=1（冷启动单轮；同一 JVM 中前面的形状已把 JIT 预热） | 1 | `edits_shell128_*`、`edits_shell200_*` |

**为什么壳基线要跑两轮：** 第一轮中每个引擎的 JVM 以 W=0,R=1 依次运行 `shell64 → shell128 → shell200`；全新 JVM 中的第一次扫描要付出 C2 JIT + 堆增长的成本（例如 GC5 shell64 **冷启动 545 ms**，而一次 warmup 后为 **89.5 ms**；shell200 **冷启动约 74,315 ms**，预热后 **43,317 ms**）。第二轮 `shellwarm` 为每个形状增加一次 warmup 运行，得到 §2 报告的 JIT 预热值。对 shell128/shell200 来说，即便冷启动轮也被前面的形状部分预热了，所以同一轮比预热数字高约 1.5–2×。对 14 个小形状，首轮 W=1,R=2 在低于 5 ms 的尺度上呈现很大的逐次离散；§2 报告的是 W=2,R=5 这一轮（W=1,R=2 的值仍留在 `summary/baseline_small_*.csv` 中）。

### 1.4 这些数字对模组 port 意味着什么

- `main_total_ms` = 场景**主 tick**（main ticks）上的计时计算之和（harness 的 `main_total_ms` 列）。`settle_total_ms` = main 之后无编辑的 settle tick 的计时计算；`total_ms` = 两者之和。`setup_ms`（不计时的基线扫描 / 相位对齐）和 `init_ms` 是单独的列——模组的 setup 可能与一次完整扫描一样昂贵，且**不计入** `main_total_ms`/`total_ms`。
- 模组把房间外的区域当作无限空气。在 `minimal` 下，在顶面外壳上开一个洞会让扫描/bake 一路跑到 `cap`（≈ N+4096，即大约一整间房的扫描量）；随后 GC5 报告 `not sealed`（blocks=cap+1），AdAstra 在该 tick 为 `completed=0`，beyond-oxygen 为失败的 bake（`newBlocks=cap`），Northstar 为一轮泄漏扫描（在 `visited+queue >= cap` 时提前退出）。编辑恢复之后，下一次预定的扫描/bake/轮次才是正常的**密封**轮。因此 `main_total_ms` 与 `settle_total_ms` 通常描述的是一次**泄漏轮**和一次**密封轮**，而不是单格的边际成本。§4 的分阶段拆解说明哪个 tick 做了什么（原始 CSV 含每个 tick）。
- 周期性 runner 不会对每个 tick 都作出反应：GC5 在全局 tick `%20==0` 扫描，AdAstra 在 `%100==0` 扫描；它们的主 tick 0 由不计时的 setup 对齐到某个扫描 tick。因此对大形状的 `toggle_1`（20 个主 tick），主窗口只包含**一次** GC5/AdAstra 扫描（tick 0 的移除/泄漏状态）；恢复/密封扫描落在 settle 中。对 `batch_wall`（6 tick），整个 3 轮循环在它们看来就是一次移除状态扫描 + 一次恢复状态扫描。
- beyond-oxygen 在每次编辑**之后**的那个 tick 做 bake（toggle 期间每个 tick 都会 bake）；Northstar 是渐进式的（128 格/tick，20 tick 冷却），它的泄漏/密封轮需要 `≈ cap/128` 个 tick；Northstar 的 `converged=1` 表示在最后一次编辑之后才开始的一轮以空队列完成——settle 中往往是两整轮。

## 2. 基线——全部 17 个形状 × 4 个模组 port（最小上限）

`main_total_ms`（中位数），`--caps minimal`；14 个小/中型形状 = W=2,R=5；shell64/128/200 = JIT 预热后的 W=1,R=1。Northstar 的 `main_ticks` 是其首扫的 tick 数（其他所有 runner：1 tick）。格数/密封：`cells_end` 是 runner 结束时的工作集（beyond 不含排气格；`dumbbell` 只有源点一侧，见注意事项）。

| 形状 | 上限 GC5 / Northstar / AdAstra / beyond | GC5 ms | Northstar ms / tick | AdAstra ms | beyond ms | sealed G/N/Ad/B | completed G/N/Ad/B | 运行次数 G/N/Ad/B |
|---|---|---|---|---|---|---|---|---|
| `box5` | 4221 / 4221 / 6000 / 4221 | 0.41 | 0.58 / 2 | 0.32 | 0.46 | 1/1/0/1 | 1/1/1/1 | 5/5/5/5 |
| `box8` | 4608 / 4608 / 6000 / 4608 | 0.83 | 0.99 / 5 | 1.24 | 1.10 | 1/1/0/1 | 1/1/1/1 | 5/5/5/5 |
| `box10` | 5096 / 5096 / 6000 / 5096 | 1.43 | 2.18 / 9 | 0.71 | 1.74 | 1/1/0/1 | 1/1/1/1 | 5/5/5/5 |
| `box12` | 5824 / 5824 / 6000 / 5824 | 1.08 | 1.42 / 15 | 0.81 | 0.75 | 1/1/0/1 | 1/1/1/1 | 5/5/5/5 |
| `box16` | 8192 / 8192 / 8192 / 8192 | 1.71 | 3.22 / 33 | 1.92 | 1.69 | 1/1/0/1 | 1/1/1/1 | 5/5/5/5 |
| `box18` | 9928 / 9928 / 9928 / 9928 | 1.57 | 2.60 / 47 | 1.89 | 1.52 | 1/1/0/1 | 1/1/1/1 | 5/5/5/5 |
| `box32` | 36864 / 36864 / 36864 / 36864 | 9.35 | 14.05 / 257 | 7.56 | 5.97 | 1/1/0/1 | 1/1/1/1 | 5/5/5/5 |
| `shell64` | 242424 / 242424 / 242424 / 242424 | 89.51 | 183.82 / 1863 | 158.13 | 65.80 | 1/1/0/1 | 1/1/1/1 | 1/1/1/1 |
| `shell128` | 2004472 / 2004472 / 2004472 / 2004472 | 3,867.56 | 1,210.08 / 15629 | 4,968.97 | 3,232.21 | 1/1/0/1 | 1/1/1/1 | 1/1/1/1 |
| `shell200` | 7766488 / 7766488 / 7766488 / 7766488 | 43,316.63 | 4,511.01 / 60645 | 22,177.46 | 39,027.16 | 1/1/0/1 | 1/1/1/1 | 1/1/1/1 |
| `hall_x` | 7183 / 7183 / 7183 / 7183 | 0.73 | 1.14 / 26 | 0.63 | 0.99 | 1/1/0/1 | 1/1/1/1 | 5/5/5/5 |
| `hall_y` | 7183 / 7183 / 7183 / 7183 | 0.78 | 1.23 / 26 | 0.70 | 1.15 | 1/1/0/1 | 1/1/1/1 | 5/5/5/5 |
| `hall_z` | 7183 / 7183 / 7183 / 7183 | 0.54 | 1.45 / 26 | 0.39 | 0.69 | 1/1/0/1 | 1/1/1/1 | 5/5/5/5 |
| `sphere9` | 7167 / 7167 / 7167 / 7167 | 0.71 | 1.22 / 25 | 0.64 | 0.71 | 1/1/0/1 | 1/1/1/1 | 5/5/5/5 |
| `utube` | 4771 / 4771 / 6000 / 4771 | 0.13 | 0.27 / 7 | 0.17 | 0.17 | 1/1/0/1 | 1/1/1/1 | 5/5/5/5 |
| `net4` | 6904 / 6904 / 6904 / 6904 | 0.64 | 0.98 / 23 | 0.61 | 0.69 | 1/1/0/1 | 1/1/1/1 | 5/5/5/5 |
| `dumbbell` | 5889 / 5889 / 6000 / 5889 | 0.26 | 0.39 / 8 | 0.21 | 0.23 | 1/1/0/1 | 1/1/1/1 | 5/5/5/5 |

**基线说明**

- 所有 GC5/Northstar/beyond-oxygen 基线都以 `sealed=1, completed=1` 结束；AdAstra 始终报告 `sealed=0`（它没有密封判定），但在全部 17 个形状上都是 `completed=1` = 队列在上限之下自然耗尽。每条基线都在最小上限内完成——没有截断。
- **Northstar `box16`**：cap 8192 → **33 tick，sealed=1**（4096 默认上限下的提前退出失败消失了）。`box18` 47 tick，`box32` 257 tick，`shell64` 1,863，`shell128` 15,629，`shell200` 60,645。
- **`dumbbell` 注意事项（引用该行时必须一并说明）：** 四个模组都是单源洪水，基线时它们只到达**源点一侧、基数为 892 的连通分量**——GC5 `blocks=892`，Northstar `visited=892`，AdAstra `filled=892`，beyond `newBlocks=891`（beyond 不含排气格）。该形状有 1,784 个可通行内部格，分为**两个**不相连的群（892+892）；基线时第二个房间从未被扫描。原因不是上限（5,889 / 6,000 绰绰有余），而是单 sealer/单源语义。不能与整房 1,784 格扫描相提并论；合并/拆分行为见 `dumbbell_plug`（§4.6）。
- `shell200` 的绝对秒数对共享主机很敏感（当时还有其他 agent 的 JVM 在跑）。冷启动轮之间逐次漂移最高约 2×；与 2026-12-20 `mincap` 六个形状的重叠对照见 §2.1。

### 2.1 与已有六个形状的重叠（`results/kernel-raised/mincap/mincap_table.csv`）

本轮新测（预热）与已有 mincap 表的对照。比值 >1 表示本轮更慢；六个已有值就是 `SCENARIOS.md` §3.2 中已引用的那些值，**未**被覆盖。

| 引擎 | 形状 | 已有 ms | 本轮预热 ms | 本轮 / 已有 |
|---|---|---|---|---|
| GC5 | `box10` | 0.64 | 1.43 | 2.24× |
| Northstar | `box10` | 0.86 | 2.18 | 2.54× |
| AdAstra | `box10` | 1.24 | 0.71 | 0.57× |
| beyond-oxygen | `box10` | 0.86 | 1.74 | 2.03× |
| GC5 | `net4` | 2.06 | 0.64 | 0.31× |
| Northstar | `net4` | 1.29 | 0.98 | 0.76× |
| AdAstra | `net4` | 1.21 | 0.61 | 0.50× |
| beyond-oxygen | `net4` | 1.22 | 0.69 | 0.57× |
| GC5 | `box16` | 1.83 | 1.71 | 0.93× |
| Northstar | `box16` | 2.97 | 3.22 | 1.09× |
| AdAstra | `box16` | 1.18 | 1.92 | 1.63× |
| beyond-oxygen | `box16` | 1.47 | 1.69 | 1.15× |
| GC5 | `shell64` | 105.00 | 89.51 | 0.85× |
| Northstar | `shell64` | 89.24 | 183.82 | 2.06× |
| AdAstra | `shell64` | 96.16 | 158.13 | 1.64× |
| beyond-oxygen | `shell64` | 87.90 | 65.80 | 0.75× |
| GC5 | `shell128` | 4,015.70 | 3,867.56 | 0.96× |
| Northstar | `shell128` | 741.56 | 1,210.08 | 1.63× |
| AdAstra | `shell128` | 2,451.59 | 4,968.97 | 2.03× |
| beyond-oxygen | `shell128` | 3,293.52 | 3,232.21 | 0.98× |
| GC5 | `shell200` | 35,623.94 | 43,316.63 | 1.22× |
| Northstar | `shell200` | 3,458.91 | 4,511.01 | 1.30× |
| AdAstra | `shell200` | 20,829.28 | 22,177.46 | 1.06× |
| beyond-oxygen | `shell200` | 29,371.35 | 39,027.16 | 1.33× |

解读——六个壳形状行：GC5 0.85–1.22×，beyond-oxygen 0.75–1.33×，AdAstra shell128/200 0.96–1.06×（≈ 已有值）；Northstar 高 1.30–2.06×，AdAstra shell64 高 1.64×。低于 5 ms 的小形状在已有值上下两个方向散落 0.31–2.54×（同机租户 CPU + JIT；GC5 box10 2.2×，net4 0.31×）。**不要跨轮比较小形状的 ms，也不要从 <5 ms 的差异推断趋势。** 对 11 个新形状，§2 的表内部自洽（同一轮、同样的 W/R、同样的主机状态）；量级结论和上限/规模结论是可靠的。

## 3. 编辑场景——最小上限下可用的 harness 工作负载

### 3.1 与 `SCENARIOS.md` §3.3 动作的对应（这些工作负载是什么 / 不是什么）

| SCENARIOS.md 动作 | 此处使用的 harness 场景 | 实际编辑的内容 | 文档注意事项 |
|---|---|---|---|
| 敲 1 格外墙 / 补回 1 格外墙 | `toggle_1` | xz 平面上距源点最近的顶面外壳格（`topCenter`）：偶数 tick 移除，奇数 tick 恢复；14 个小/中型形状为 100 tick，壳为 20 tick | 方向是**顶面**，不是 §2.1 中 Starbeam 1.1 使用的 x-min 面中心。一次动作 = 横跨该 tick 节拍的一次移除+恢复对；模组的泄漏轮在 `main_total_ms` 中，密封轮在 `settle_total_ms` 中（周期 runner），或分散在多个 tick 中（beyond/Northstar）。 |
| 一次敲 16×16 外壳 / 补回 | `batch_wall K=64` / `K=256` | 最近的 K 个 topSkin 格（按到源点的 xz 距离排序，再按 x,z,y）：tick 0 批量移除，tick 1 恢复，3 个循环 = 6 tick；`K_eff=min(K, topSkinCount)` | **不是连续的 16×16 面片**；只是最近的 256 个顶面外壳格（K=256）/ 最近的 64 个。K 在 box5/box8（25、64）、box10（100）、hall_y（49）、utube（153）、sphere9（253）、dumbbell（275）上被截断。见 `k_eff` 列。 |
| 室内放/拿 1 格方块 | —（无 harness 场景） | 未对模组测量 | harness 没有室内方块编辑工作负载；只有顶面外壳编辑和 dumbbell 插板 |
| 砌一整面隔墙 / 开 1×1 门洞 / 堵门洞 / 拆整墙 | —（无 harness 场景） | 未对模组测量 | harness 没有隔墙/门洞工作负载；无法填这些行 |
| 拔掉 / 插回 9 格插板 | `dumbbell_plug`（仅 dumbbell） | 全部 9 个插板格在偶数 tick 移除、奇数 tick 恢复；40 tick = 20 个循环 | 无泄漏；展示模组在源点一侧的可达范围 892 ↔ 1,793（见 §4.6） |
| （不在 §3.3 中）同分类批量改型 | `batch_same_class K=64` | 单个 tick，32 个 PASSABLE→PASSABLE + 32 个 BARRIER→BARRIER（同分类），位图不变 | GC5/AdAstra：无特殊反应（只等下一次预定扫描）；beyond：标脏 → 下一 tick bake；Northstar：开新一轮。只有 Starbeam 会跳过引擎。 |
| （不在 §3.3 中）空闲周期成本 | `idle_1s` | 20 个 tick 无编辑 | GC5：一次扫描；AdAstra：一次扫描；Northstar：一轮（+ settle）；beyond：计时计算为 **0**（由编辑驱动） |
| （不在 §3.3 中）速率扫描 | `rate_sweep r=1,4` | 最近的 r 个 topSkin 格在 20 个 tick 中每个 tick 翻转；最终状态取决于奇偶性 | 在 shell64 上对全部 4 个模组运行，另跑 box10/box16/net4/dumbbell；**末态按构造就是泄漏的**（`sealed=0`），不是失败 |

### 3.2 覆盖矩阵（实际运行了什么）

| 场景 | 参数 | 14 个小/中型形状（共 14×4） | 3 个壳形状（共 3×4） |
|---|---|---|---|
| `idle_1s` |  | 56/56 组合（14 个形状，4 个引擎） | 10/12 组合（3 个形状，4 个引擎） |
| `toggle_1` |  | 56/56 组合（14 个形状，4 个引擎） | 11/12 组合（3 个形状，4 个引擎） |
| `batch_wall` | K=64 | 56/56 组合（14 个形状，4 个引擎） | 11/12 组合（3 个形状，4 个引擎） |
| `batch_wall` | K=256 | 56/56 组合（14 个形状，4 个引擎） | 12/12 组合（3 个形状，4 个引擎） |
| `batch_same_class` | K=64 | 56/56 组合（14 个形状，4 个引擎） | 10/12 组合（3 个形状，4 个引擎） |
| `rate_sweep` | r=1 | 16/56 组合（4 个形状，4 个引擎） | 4/12 组合（1 个形状，4 个引擎） |
| `rate_sweep` | r=4 | 16/56 组合（4 个形状，4 个引擎） | 4/12 组合（1 个形状，4 个引擎） |
| `dumbbell_plug` | 20cycles | 4/56 组合（1 个形状，4 个引擎） | 0/12 组合（0 个形状，0 个引擎） |

列出的每个小/中型组合都运行了全部 4 个模组引擎。`rate_sweep` 小形状 = 仅 box10、box16、net4、dumbbell（4 个核心形状）；`dumbbell_plug` = 仅 dumbbell。shell200 有意只做部分：Northstar 和 AdAstra 有 idle_1s/toggle_1/batch_wall/batch_same_class；GC5 有 toggle_1 + batch_wall K=64/K=256；beyond-oxygen 只有 batch_wall K=256。缺失的壳组合在 §5.1 中逐条列出。

## 4. 编辑结果

### 4.1 小/中型形状（14 个）——`main_total_ms`（ms），最小上限

中位数（W=1,R=2）。`edits` = 主窗口内的编辑事件总数；`k_eff` = 批量场景的有效 K。`total_ms`（main+settle）见 §4.3；标志位见 §4.4；分阶段拆解见 §4.5。

| 形状 | 场景 | 参数 | 编辑数 | k_eff | GC5 | Northstar | AdAstra | beyond-oxygen |
|---|---|---|---|---|---|---|---|---|
| `box5` | idle_1s |  | 0 |  | 0.11 | 0.17 | 0.17 | 0.00 |
| `box5` | toggle_1 |  | 100 |  | 3.87 | 2.99 | 1.95 | 16.42 |
| `box5` | batch_wall | K=64 | 150 | 25/25 | 1.28 | 0.07 | 1.19 | 0.62 |
| `box5` | batch_wall | K=256 | 150 | 25/25 | 0.90 | 0.05 | 1.10 | 0.70 |
| `box5` | batch_same_class | K=64 | 64 | 64 | 0.04 | 0.00 | 0.04 | 0.00 |
| `box8` | idle_1s |  | 0 |  | 0.27 | 0.22 | 0.10 | 0.00 |
| `box8` | toggle_1 |  | 100 |  | 2.37 | 0.62 | 0.96 | 13.51 |
| `box8` | batch_wall | K=64 | 384 | 64/64 | 0.64 | 0.13 | 1.02 | 0.78 |
| `box8` | batch_wall | K=256 | 384 | 64/64 | 0.30 | 0.08 | 0.88 | 1.01 |
| `box8` | batch_same_class | K=64 | 64 | 64 | 0.07 | 0.00 | 0.10 | 0.00 |
| `box10` | idle_1s |  | 0 |  | 0.14 | 0.24 | 0.10 | 0.00 |
| `box10` | toggle_1 |  | 100 |  | 1.99 | 0.99 | 0.81 | 18.68 |
| `box10` | batch_wall | K=64 | 384 | 64/100 | 0.37 | 0.07 | 0.91 | 0.99 |
| `box10` | batch_wall | K=256 | 600 | 100/100 | 0.51 | 0.05 | 0.77 | 0.92 |
| `box10` | batch_same_class | K=64 | 64 | 64 | 0.10 | 0.00 | 0.14 | 0.00 |
| `box10` | rate_sweep | r=1 | 20 |  | 4.38 | 3.23 | 3.03 | 22.89 |
| `box10` | rate_sweep | r=4 | 80 |  | 2.79 | 1.26 | 2.56 | 14.09 |
| `box12` | idle_1s |  | 0 |  | 0.17 | 0.28 | 0.23 | 0.00 |
| `box12` | toggle_1 |  | 100 |  | 4.23 | 0.68 | 0.66 | 21.97 |
| `box12` | batch_wall | K=64 | 384 | 64/144 | 0.96 | 0.05 | 0.65 | 1.13 |
| `box12` | batch_wall | K=256 | 864 | 144/144 | 0.54 | 0.04 | 0.59 | 1.15 |
| `box12` | batch_same_class | K=64 | 64 | 64 | 0.40 | 0.00 | 0.15 | 0.00 |
| `box16` | idle_1s |  | 0 |  | 0.28 | 0.27 | 0.36 | 0.00 |
| `box16` | toggle_1 |  | 100 |  | 5.58 | 1.40 | 0.82 | 33.98 |
| `box16` | batch_wall | K=64 | 384 | 64/256 | 1.68 | 0.04 | 0.72 | 1.86 |
| `box16` | batch_wall | K=256 | 1536 | 256/256 | 0.50 | 0.05 | 0.73 | 1.62 |
| `box16` | batch_same_class | K=64 | 64 | 64 | 0.25 | 0.00 | 0.36 | 0.00 |
| `box16` | rate_sweep | r=1 | 20 |  | 2.47 | 1.33 | 1.64 | 29.34 |
| `box16` | rate_sweep | r=4 | 80 |  | 3.08 | 1.48 | 2.46 | 16.59 |
| `box18` | idle_1s |  | 0 |  | 0.35 | 0.20 | 0.67 | 0.00 |
| `box18` | toggle_1 |  | 100 |  | 3.64 | 1.50 | 0.92 | 42.89 |
| `box18` | batch_wall | K=64 | 384 | 64/324 | 0.55 | 0.13 | 1.04 | 2.28 |
| `box18` | batch_wall | K=256 | 1536 | 256/324 | 0.53 | 0.04 | 1.15 | 2.12 |
| `box18` | batch_same_class | K=64 | 64 | 64 | 0.46 | 0.00 | 0.52 | 0.00 |
| `box32` | idle_1s |  | 0 |  | 3.35 | 0.17 | 3.79 | 0.00 |
| `box32` | toggle_1 |  | 20 |  | 2.71 | 0.29 | 4.18 | 43.87 |
| `box32` | batch_wall | K=64 | 384 | 64/1024 | 2.33 | 0.06 | 4.27 | 9.11 |
| `box32` | batch_wall | K=256 | 1536 | 256/1024 | 2.64 | 0.05 | 4.37 | 8.71 |
| `box32` | batch_same_class | K=64 | 64 | 64 | 2.51 | 0.00 | 3.64 | 0.00 |
| `hall_x` | idle_1s |  | 0 |  | 0.21 | 0.15 | 0.22 | 0.00 |
| `hall_x` | toggle_1 |  | 100 |  | 2.34 | 1.00 | 0.69 | 29.72 |
| `hall_x` | batch_wall | K=64 | 384 | 64/441 | 0.59 | 0.04 | 0.59 | 1.43 |
| `hall_x` | batch_wall | K=256 | 1536 | 256/441 | 0.40 | 0.04 | 0.59 | 1.63 |
| `hall_x` | batch_same_class | K=64 | 64 | 64 | 0.21 | 0.00 | 0.34 | 0.00 |
| `hall_y` | idle_1s |  | 0 |  | 0.32 | 0.19 | 0.22 | 0.00 |
| `hall_y` | toggle_1 |  | 100 |  | 2.80 | 0.88 | 0.63 | 38.22 |
| `hall_y` | batch_wall | K=64 | 294 | 49/49 | 0.60 | 0.03 | 0.60 | 1.86 |
| `hall_y` | batch_wall | K=256 | 294 | 49/49 | 0.49 | 0.06 | 0.85 | 1.89 |
| `hall_y` | batch_same_class | K=64 | 64 | 64 | 0.84 | 0.00 | 0.42 | 0.00 |
| `hall_z` | idle_1s |  | 0 |  | 0.26 | 0.21 | 0.22 | 0.00 |
| `hall_z` | toggle_1 |  | 100 |  | 2.19 | 1.19 | 0.63 | 37.24 |
| `hall_z` | batch_wall | K=64 | 384 | 64/441 | 0.45 | 0.04 | 0.56 | 1.53 |
| `hall_z` | batch_wall | K=256 | 1536 | 256/441 | 0.42 | 0.05 | 0.59 | 1.44 |
| `hall_z` | batch_same_class | K=64 | 64 | 64 | 0.17 | 0.00 | 0.22 | 0.00 |
| `sphere9` | idle_1s |  | 0 |  | 0.25 | 0.25 | 0.21 | 0.00 |
| `sphere9` | toggle_1 |  | 100 |  | 2.22 | 0.90 | 0.64 | 31.80 |
| `sphere9` | batch_wall | K=64 | 384 | 64/253 | 0.48 | 0.04 | 0.59 | 1.59 |
| `sphere9` | batch_wall | K=256 | 1518 | 253/253 | 0.46 | 0.04 | 0.55 | 2.03 |
| `sphere9` | batch_same_class | K=64 | 64 | 64 | 0.19 | 0.00 | 0.23 | 0.00 |
| `utube` | idle_1s |  | 0 |  | 0.05 | 0.09 | 0.08 | 0.00 |
| `utube` | toggle_1 |  | 100 |  | 1.47 | 0.69 | 0.59 | 15.21 |
| `utube` | batch_wall | K=64 | 384 | 64/153 | 0.38 | 0.10 | 0.59 | 0.91 |
| `utube` | batch_wall | K=256 | 918 | 153/153 | 0.38 | 0.09 | 0.68 | 0.92 |
| `utube` | batch_same_class | K=64 | 64 | 64 | 0.07 | 0.00 | 0.07 | 0.00 |
| `net4` | idle_1s |  | 0 |  | 0.38 | 0.27 | 0.21 | 0.00 |
| `net4` | toggle_1 |  | 100 |  | 2.33 | 0.88 | 0.67 | 31.22 |
| `net4` | batch_wall | K=64 | 384 | 64/504 | 0.57 | 0.06 | 0.51 | 2.39 |
| `net4` | batch_wall | K=256 | 1536 | 256/504 | 0.62 | 0.05 | 0.55 | 1.80 |
| `net4` | batch_same_class | K=64 | 64 | 64 | 0.28 | 0.00 | 0.21 | 0.00 |
| `net4` | rate_sweep | r=1 | 20 |  | 3.04 | 1.17 | 1.33 | 23.11 |
| `net4` | rate_sweep | r=4 | 80 |  | 1.85 | 0.92 | 1.59 | 20.50 |
| `dumbbell` | idle_1s |  | 0 |  | 0.07 | 0.09 | 0.08 | 0.00 |
| `dumbbell` | toggle_1 |  | 100 |  | 1.64 | 0.92 | 0.57 | 18.71 |
| `dumbbell` | batch_wall | K=64 | 384 | 64/275 | 0.36 | 0.05 | 0.62 | 0.99 |
| `dumbbell` | batch_wall | K=256 | 1536 | 256/275 | 0.36 | 0.05 | 0.54 | 0.98 |
| `dumbbell` | batch_same_class | K=64 | 64 | 64 | 0.11 | 0.00 | 0.07 | 0.00 |
| `dumbbell` | rate_sweep | r=1 | 20 |  | 1.48 | 0.90 | 1.51 | 10.44 |
| `dumbbell` | rate_sweep | r=4 | 80 |  | 1.80 | 0.91 | 1.44 | 10.54 |
| `dumbbell` | dumbbell_plug | 20cycles | 360 |  | 0.23 | 0.30 | 0.12 | 3.61 |

### 4.2 壳形状（shell64、shell128、shell200）——`main_total_ms`（ms）

| 形状 | 场景 | 参数 | 编辑数 | k_eff | GC5 | Northstar | AdAstra | beyond-oxygen |
|---|---|---|---|---|---|---|---|---|
| `shell64` | idle_1s |  | 0 |  | 80.47 | 0.68 | 69.38 | 0.00 |
| `shell64` | toggle_1 |  | 20 |  | 91.27 | 0.38 | 66.80 | 1,867.80 |
| `shell64` | batch_wall | K=64 | 384 | 64/3844 | 88.81 | 0.11 | 75.80 | 373.53 |
| `shell64` | batch_wall | K=256 | 1536 | 256/3844 | 109.85 | 0.18 | 72.34 | 371.30 |
| `shell64` | batch_same_class | K=64 | 64 | 64 | 78.65 | 0.02 | 73.95 | 0.00 |
| `shell64` | rate_sweep | r=1 | 20 |  | 95.13 | 0.39 | 88.44 | 1,699.57 |
| `shell64` | rate_sweep | r=4 | 80 |  | 94.30 | 0.35 | 69.85 | 2,108.90 |
| `shell128` | idle_1s |  | 0 |  | 3,993.26 | 2.88 | 2,603.13 | 0.00 |
| `shell128` | toggle_1 |  | 20 |  | 4,204.95 | 0.84 | 3,176.63 | 71,346.53 |
| `shell128` | batch_wall | K=64 | 384 | 64/15876 | 4,852.79 | 0.30 | 2,362.70 | 17,805.14 |
| `shell128` | batch_wall | K=256 | 1536 | 256/15876 | 4,027.84 | 0.22 | 2,915.68 | 21,437.84 |
| `shell128` | batch_same_class | K=64 | 64 | 64 | 4,247.62 | 0.03 | 3,181.55 | 0.00 |
| `shell200` | idle_1s |  | 0 |  |  | 4.60 | 32,247.06 |  |
| `shell200` | toggle_1 |  | 20 |  | 50,149.94 | 0.91 | 25,157.17 |  |
| `shell200` | batch_wall | K=64 | 384 | 64/39204 | 57,192.82 | 0.38 | 22,588.66 |  |
| `shell200` | batch_wall | K=256 | 1536 | 256/39204 | 60,815.21 | 0.51 | 28,769.53 | 186,857.28 |
| `shell200` | batch_same_class | K=64 | 64 | 64 |  | 0.03 | 24,956.46 |  |

### 4.3 `total_ms` = main + settle（ms），全部形状

对周期性 runner，恢复/密封轮发生在 settle 中，所以只看 `main_total_ms` 会低估完整的移除→恢复循环。Northstar 的 main 通常 <1 ms；其成本几乎全在 settle。beyond 的 main 已包含多次 bake；settle 再加一次。AdAstra 的 settle 还包含直到下一次 `%100` 扫描之前的空闲 tick（settle 的 tick 并非都活跃——见 §4.5）。

#### 小/中型

| 形状 | 场景 | 参数 | 编辑数 | k_eff | GC5 | Northstar | AdAstra | beyond-oxygen |
|---|---|---|---|---|---|---|---|---|
| `box5` | idle_1s |  | 0 |  | 0.11 | 0.17 | 0.17 | 0.00 |
| `box5` | toggle_1 |  | 100 |  | 3.92 | 3.13 | 2.09 | 16.43 |
| `box5` | batch_wall | K=64 | 150 | 25/25 | 1.33 | 0.14 | 1.24 | 0.64 |
| `box5` | batch_wall | K=256 | 150 | 25/25 | 0.93 | 0.13 | 1.14 | 0.72 |
| `box5` | batch_same_class | K=64 | 64 | 64 | 0.04 | 0.17 | 0.04 | 0.02 |
| `box8` | idle_1s |  | 0 |  | 0.27 | 0.22 | 0.10 | 0.00 |
| `box8` | toggle_1 |  | 100 |  | 2.42 | 0.83 | 1.08 | 13.55 |
| `box8` | batch_wall | K=64 | 384 | 64/64 | 0.72 | 0.91 | 1.15 | 0.83 |
| `box8` | batch_wall | K=256 | 384 | 64/64 | 0.36 | 0.81 | 0.97 | 1.08 |
| `box8` | batch_same_class | K=64 | 64 | 64 | 0.07 | 0.28 | 0.10 | 0.05 |
| `box10` | idle_1s |  | 0 |  | 0.14 | 0.24 | 0.10 | 0.00 |
| `box10` | toggle_1 |  | 100 |  | 2.10 | 1.10 | 0.95 | 18.76 |
| `box10` | batch_wall | K=64 | 384 | 64/100 | 0.48 | 0.79 | 1.04 | 1.08 |
| `box10` | batch_wall | K=256 | 600 | 100/100 | 0.64 | 0.63 | 0.90 | 1.01 |
| `box10` | batch_same_class | K=64 | 64 | 64 | 0.10 | 0.25 | 0.14 | 0.08 |
| `box10` | rate_sweep | r=1 | 20 |  | 7.32 | 8.62 | 6.01 | 24.15 |
| `box10` | rate_sweep | r=4 | 80 |  | 5.57 | 4.20 | 4.74 | 14.79 |
| `box12` | idle_1s |  | 0 |  | 0.17 | 0.28 | 0.23 | 0.00 |
| `box12` | toggle_1 |  | 100 |  | 4.48 | 0.98 | 0.82 | 22.10 |
| `box12` | batch_wall | K=64 | 384 | 64/144 | 1.39 | 0.74 | 0.83 | 1.27 |
| `box12` | batch_wall | K=256 | 864 | 144/144 | 0.87 | 0.80 | 0.74 | 1.29 |
| `box12` | batch_same_class | K=64 | 64 | 64 | 0.40 | 0.70 | 0.15 | 0.14 |
| `box16` | idle_1s |  | 0 |  | 0.28 | 0.69 | 0.36 | 0.00 |
| `box16` | toggle_1 |  | 100 |  | 6.03 | 2.07 | 1.29 | 34.33 |
| `box16` | batch_wall | K=64 | 384 | 64/256 | 2.27 | 1.15 | 1.05 | 2.09 |
| `box16` | batch_wall | K=256 | 1536 | 256/256 | 0.76 | 1.21 | 1.07 | 1.83 |
| `box16` | batch_same_class | K=64 | 64 | 64 | 0.25 | 0.95 | 0.36 | 0.22 |
| `box16` | rate_sweep | r=1 | 20 |  | 4.62 | 9.43 | 3.85 | 30.70 |
| `box16` | rate_sweep | r=4 | 80 |  | 7.61 | 8.64 | 4.31 | 17.55 |
| `box18` | idle_1s |  | 0 |  | 0.35 | 1.54 | 0.67 | 0.00 |
| `box18` | toggle_1 |  | 100 |  | 3.99 | 2.97 | 1.71 | 43.20 |
| `box18` | batch_wall | K=64 | 384 | 64/324 | 0.94 | 3.06 | 1.69 | 2.58 |
| `box18` | batch_wall | K=256 | 1536 | 256/324 | 0.85 | 1.72 | 1.70 | 2.72 |
| `box18` | batch_same_class | K=64 | 64 | 64 | 0.46 | 1.83 | 0.52 | 0.30 |
| `box32` | idle_1s |  | 0 |  | 3.35 | 3.86 | 3.79 | 0.00 |
| `box32` | toggle_1 |  | 20 |  | 4.85 | 10.64 | 8.00 | 45.81 |
| `box32` | batch_wall | K=64 | 384 | 64/1024 | 4.52 | 9.11 | 8.00 | 10.72 |
| `box32` | batch_wall | K=256 | 1536 | 256/1024 | 5.04 | 8.18 | 9.18 | 10.44 |
| `box32` | batch_same_class | K=64 | 64 | 64 | 2.51 | 8.33 | 3.64 | 1.61 |
| `hall_x` | idle_1s |  | 0 |  | 0.21 | 0.30 | 0.22 | 0.00 |
| `hall_x` | toggle_1 |  | 100 |  | 2.55 | 1.20 | 0.91 | 29.93 |
| `hall_x` | batch_wall | K=64 | 384 | 64/441 | 0.85 | 1.01 | 0.82 | 1.61 |
| `hall_x` | batch_wall | K=256 | 1536 | 256/441 | 0.62 | 1.02 | 0.87 | 1.83 |
| `hall_x` | batch_same_class | K=64 | 64 | 64 | 0.21 | 0.63 | 0.34 | 0.20 |
| `hall_y` | idle_1s |  | 0 |  | 0.32 | 0.41 | 0.22 | 0.00 |
| `hall_y` | toggle_1 |  | 100 |  | 3.07 | 1.10 | 1.05 | 38.48 |
| `hall_y` | batch_wall | K=64 | 294 | 49/49 | 0.87 | 0.52 | 0.84 | 2.12 |
| `hall_y` | batch_wall | K=256 | 294 | 49/49 | 0.76 | 0.65 | 1.11 | 2.17 |
| `hall_y` | batch_same_class | K=64 | 64 | 64 | 0.84 | 0.56 | 0.42 | 0.32 |
| `hall_z` | idle_1s |  | 0 |  | 0.26 | 0.42 | 0.22 | 0.00 |
| `hall_z` | toggle_1 |  | 100 |  | 2.38 | 1.43 | 0.86 | 37.68 |
| `hall_z` | batch_wall | K=64 | 384 | 64/441 | 0.65 | 0.82 | 0.82 | 1.73 |
| `hall_z` | batch_wall | K=256 | 1536 | 256/441 | 0.61 | 1.11 | 0.85 | 1.64 |
| `hall_z` | batch_same_class | K=64 | 64 | 64 | 0.17 | 0.54 | 0.22 | 0.24 |
| `sphere9` | idle_1s |  | 0 |  | 0.25 | 0.43 | 0.21 | 0.00 |
| `sphere9` | toggle_1 |  | 100 |  | 2.43 | 1.58 | 0.90 | 32.04 |
| `sphere9` | batch_wall | K=64 | 384 | 64/253 | 0.68 | 0.77 | 0.87 | 1.78 |
| `sphere9` | batch_wall | K=256 | 1518 | 253/253 | 0.64 | 0.77 | 0.76 | 2.23 |
| `sphere9` | batch_same_class | K=64 | 64 | 64 | 0.19 | 0.81 | 0.23 | 0.24 |
| `utube` | idle_1s |  | 0 |  | 0.05 | 0.09 | 0.08 | 0.00 |
| `utube` | toggle_1 |  | 100 |  | 1.53 | 0.89 | 0.65 | 15.26 |
| `utube` | batch_wall | K=64 | 384 | 64/153 | 0.43 | 0.54 | 0.65 | 0.95 |
| `utube` | batch_wall | K=256 | 918 | 153/153 | 0.43 | 0.48 | 0.74 | 0.96 |
| `utube` | batch_same_class | K=64 | 64 | 64 | 0.07 | 0.16 | 0.07 | 0.05 |
| `net4` | idle_1s |  | 0 |  | 0.38 | 0.40 | 0.21 | 0.00 |
| `net4` | toggle_1 |  | 100 |  | 2.54 | 1.42 | 0.90 | 31.44 |
| `net4` | batch_wall | K=64 | 384 | 64/504 | 0.84 | 0.96 | 0.71 | 2.66 |
| `net4` | batch_wall | K=256 | 1536 | 256/504 | 0.89 | 0.95 | 0.76 | 2.02 |
| `net4` | batch_same_class | K=64 | 64 | 64 | 0.28 | 0.75 | 0.21 | 0.23 |
| `net4` | rate_sweep | r=1 | 20 |  | 5.96 | 15.46 | 2.90 | 24.78 |
| `net4` | rate_sweep | r=4 | 80 |  | 5.52 | 4.99 | 2.98 | 21.35 |
| `dumbbell` | idle_1s |  | 0 |  | 0.07 | 0.09 | 0.08 | 0.00 |
| `dumbbell` | toggle_1 |  | 100 |  | 1.70 | 1.21 | 0.65 | 18.78 |
| `dumbbell` | batch_wall | K=64 | 384 | 64/275 | 0.44 | 0.59 | 0.71 | 1.06 |
| `dumbbell` | batch_wall | K=256 | 1536 | 256/275 | 0.44 | 0.60 | 0.62 | 1.06 |
| `dumbbell` | batch_same_class | K=64 | 64 | 64 | 0.11 | 0.17 | 0.07 | 0.07 |
| `dumbbell` | rate_sweep | r=1 | 20 |  | 3.50 | 3.18 | 2.85 | 11.33 |
| `dumbbell` | rate_sweep | r=4 | 80 |  | 3.52 | 3.08 | 3.38 | 11.36 |
| `dumbbell` | dumbbell_plug | 20cycles | 360 |  | 0.29 | 0.61 | 0.19 | 3.66 |

#### 壳

| 形状 | 场景 | 参数 | 编辑数 | k_eff | GC5 | Northstar | AdAstra | beyond-oxygen |
|---|---|---|---|---|---|---|---|---|
| `shell64` | idle_1s |  | 0 |  | 80.47 | 59.90 | 69.38 | 0.00 |
| `shell64` | toggle_1 |  | 20 |  | 186.46 | 119.55 | 134.42 | 1,929.86 |
| `shell64` | batch_wall | K=64 | 384 | 64/3844 | 174.68 | 125.98 | 145.61 | 454.85 |
| `shell64` | batch_wall | K=256 | 1536 | 256/3844 | 192.06 | 103.53 | 141.01 | 451.76 |
| `shell64` | batch_same_class | K=64 | 64 | 64 | 78.65 | 107.73 | 73.95 | 66.69 |
| `shell64` | rate_sweep | r=1 | 20 |  | 190.43 | 90.61 | 171.97 | 1,775.13 |
| `shell64` | rate_sweep | r=4 | 80 |  | 194.03 | 94.11 | 143.83 | 2,215.44 |
| `shell128` | idle_1s |  | 0 |  | 3,993.26 | 806.40 | 2,603.13 | 0.00 |
| `shell128` | toggle_1 |  | 20 |  | 8,001.23 | 1,521.89 | 8,299.57 | 75,063.38 |
| `shell128` | batch_wall | K=64 | 384 | 64/15876 | 9,325.58 | 1,238.83 | 5,990.01 | 21,246.25 |
| `shell128` | batch_wall | K=256 | 1536 | 256/15876 | 8,422.31 | 1,198.17 | 8,000.54 | 28,388.96 |
| `shell128` | batch_same_class | K=64 | 64 | 64 | 4,247.62 | 1,223.65 | 3,181.55 | 3,327.55 |
| `shell200` | idle_1s |  | 0 |  |  | 5,327.51 | 32,247.06 |  |
| `shell200` | toggle_1 |  | 20 |  | 90,548.71 | 7,639.72 | 45,390.65 |  |
| `shell200` | batch_wall | K=64 | 384 | 64/39204 | 117,486.50 | 12,346.81 | 50,757.68 |  |
| `shell200` | batch_wall | K=256 | 1536 | 256/39204 | 114,152.07 | 11,111.84 | 46,719.95 | 219,654.99 |
| `shell200` | batch_same_class | K=64 | 64 | 64 |  | 8,348.56 | 24,956.46 |  |

### 4.4 末态标志位与收敛

- **每个非 `rate_sweep` 的编辑运行**（338 个引擎×形状×场景组合）：`completed=1`、`converged=1`，结束时 GC5/Northstar/beyond 为 `sealed=1`，AdAstra 为 `sealed=0`（没有该布尔量）。例外：**0**。
- **`rate_sweep`（r=1、r=4，shell64 全部 4 个引擎 + 4 个核心小形状）：** 末态有奇数个顶面外壳格被翻转 → 结束时处于泄漏状态：`sealed=0`；GC5/AdAstra/beyond 以 `completed=0` 结束；Northstar 以提前退出的泄漏轮结束（`visited+queue >= cap`）。这是 harness 的既有行为（末态取决于奇偶性），不是挂起。所有 `rate_sweep` 运行仍为 `converged=1`。
- **无超时 / 无 OOM：** 最长的一次 settle 是 Northstar shell200 的 121,308 tick（2 轮），远低于 300,000 上限。`setup_ms` 最高约 8.3 s（Northstar shell200），是不计时的基线工作。`runstate/*/skipped_*.csv` 文件只有空表头，因为 `bench.Main` 的 raised/relaxed 跳过逻辑不适用于 `minimal`/`MinCapExtra`。

### 4.5 壳分阶段拆解——哪个 tick 付了什么成本（由原始数据推导）

对正式运行的 `edit_tick_stats` 求和后取均值（shell64：2 次运行；shell128/200：1 次运行）。`main` = 泄漏/编辑阶段；`settle` = 无编辑的收敛阶段。`active` = compute>0 的 tick。`max work` 是最重的单个 tick 的工作标签。

| 形状 | 场景 | 参数 | 引擎 | main（active/ticks，总和） | settle（active/ticks，总和） | 最大 tick ms | 状态 main→settle |
|---|---|---|---|---|---|---|---|
| `shell64` | idle_1s |  | GC5 | 1/20 ticks, 80.47 ms | — | 83.26 | 1/1 |
| `shell64` | idle_1s |  | Northstar | 20/20 ticks, 0.68 ms | 1843/1843 ticks, 59.22 ms | 9.05 | /0 → /0,1/1 |
| `shell64` | idle_1s |  | AdAstra | 1/20 ticks, 69.38 ms | — | 69.76 | 0/1 |
| `shell64` | idle_1s |  | beyond-oxygen | 0/20 ticks, 0.00 ms | — | 0.00 | 1/1 |
| `shell64` | toggle_1 |  | GC5 | 1/20 ticks, 91.27 ms | 1/1 ticks, 95.18 ms | 102.38 | 0/0 → 1/1 |
| `shell64` | toggle_1 |  | Northstar | 20/20 ticks, 0.38 ms | 3706/3725 ticks, 119.17 ms | 7.98 | /0 → /0,1/1 |
| `shell64` | toggle_1 |  | AdAstra | 1/20 ticks, 66.80 ms | 1/81 ticks, 67.62 ms | 72.13 | 0/0 → 0/0,0/1 |
| `shell64` | toggle_1 |  | beyond-oxygen | 19/20 ticks, 1,867.80 ms | 1/1 ticks, 62.06 ms | 171.01 | 0/0,1/1 → 1/1 |
| `shell64` | batch_wall | K=64 | GC5 | 1/6 ticks, 88.81 ms | 1/15 ticks, 85.86 ms | 91.11 | 0/0 → 0/0,1/1 |
| `shell64` | batch_wall | K=64 | Northstar | 6/6 ticks, 0.10 ms | 3720/3739 ticks, 125.88 ms | 9.11 | /0 → /0,1/1 |
| `shell64` | batch_wall | K=64 | AdAstra | 1/6 ticks, 75.80 ms | 1/95 ticks, 69.82 ms | 76.93 | 0/0 → 0/0,0/1 |
| `shell64` | batch_wall | K=64 | beyond-oxygen | 5/6 ticks, 373.53 ms | 1/1 ticks, 81.32 ms | 97.56 | 0/0,1/1 → 1/1 |
| `shell64` | batch_wall | K=256 | GC5 | 1/6 ticks, 109.85 ms | 1/15 ticks, 82.21 ms | 129.63 | 0/0 → 0/0,1/1 |
| `shell64` | batch_wall | K=256 | Northstar | 6/6 ticks, 0.18 ms | 3720/3739 ticks, 103.36 ms | 7.83 | /0 → /0,1/1 |
| `shell64` | batch_wall | K=256 | AdAstra | 1/6 ticks, 72.34 ms | 1/95 ticks, 68.67 ms | 74.87 | 0/0 → 0/0,0/1 |
| `shell64` | batch_wall | K=256 | beyond-oxygen | 5/6 ticks, 371.30 ms | 1/1 ticks, 80.47 ms | 96.39 | 0/0,1/1 → 1/1 |
| `shell64` | batch_same_class | K=64 | GC5 | 1/1 ticks, 78.65 ms | — | 80.91 | 1/1 |
| `shell64` | batch_same_class | K=64 | Northstar | 1/1 ticks, 0.02 ms | 3725/3744 ticks, 107.71 ms | 7.47 | /0 → /0,1/1 |
| `shell64` | batch_same_class | K=64 | AdAstra | 1/1 ticks, 73.95 ms | — | 75.26 | 0/1 |
| `shell64` | batch_same_class | K=64 | beyond-oxygen | 0/1 ticks, 0.00 ms | 1/1 ticks, 66.69 ms | 68.52 | 1/1 → 1/1 |
| `shell128` | idle_1s |  | GC5 | 1/20 ticks, 3,993.26 ms | — | 3,993.26 | 1/1 |
| `shell128` | idle_1s |  | Northstar | 20/20 ticks, 2.88 ms | 15609/15609 ticks, 803.52 ms | 84.37 | /0 → /0,1/1 |
| `shell128` | idle_1s |  | AdAstra | 1/20 ticks, 2,603.13 ms | — | 2,603.13 | 0/1 |
| `shell128` | idle_1s |  | beyond-oxygen | 0/20 ticks, 0.00 ms | — | 0.00 | 1/1 |
| `shell128` | toggle_1 |  | GC5 | 1/20 ticks, 4,204.94 ms | 1/1 ticks, 3,796.28 ms | 4,204.94 | 0/0 → 1/1 |
| `shell128` | toggle_1 |  | Northstar | 20/20 ticks, 0.83 ms | 31238/31257 ticks, 1,521.06 ms | 99.30 | /0 → /0,1/1 |
| `shell128` | toggle_1 |  | AdAstra | 1/20 ticks, 3,176.63 ms | 1/81 ticks, 5,122.94 ms | 5,122.94 | 0/0 → 0/0,0/1 |
| `shell128` | toggle_1 |  | beyond-oxygen | 19/20 ticks, 71,346.53 ms | 1/1 ticks, 3,716.86 ms | 6,071.79 | 0/0,1/1 → 1/1 |
| `shell128` | batch_wall | K=64 | GC5 | 1/6 ticks, 4,852.79 ms | 1/15 ticks, 4,472.80 ms | 4,852.79 | 0/0 → 0/0,1/1 |
| `shell128` | batch_wall | K=64 | Northstar | 6/6 ticks, 0.30 ms | 31252/31271 ticks, 1,238.53 ms | 64.08 | /0 → /0,1/1 |
| `shell128` | batch_wall | K=64 | AdAstra | 1/6 ticks, 2,362.70 ms | 1/95 ticks, 3,627.31 ms | 3,627.31 | 0/0 → 0/0,0/1 |
| `shell128` | batch_wall | K=64 | beyond-oxygen | 5/6 ticks, 17,805.14 ms | 1/1 ticks, 3,441.11 ms | 4,172.85 | 0/0,1/1 → 1/1 |
| `shell128` | batch_wall | K=256 | GC5 | 1/6 ticks, 4,027.84 ms | 1/15 ticks, 4,394.47 ms | 4,394.47 | 0/0 → 0/0,1/1 |
| `shell128` | batch_wall | K=256 | Northstar | 6/6 ticks, 0.22 ms | 31252/31271 ticks, 1,197.95 ms | 64.08 | /0 → /0,1/1 |
| `shell128` | batch_wall | K=256 | AdAstra | 1/6 ticks, 2,915.68 ms | 1/95 ticks, 5,084.86 ms | 5,084.86 | 0/0 → 0/0,0/1 |
| `shell128` | batch_wall | K=256 | beyond-oxygen | 5/6 ticks, 21,437.84 ms | 1/1 ticks, 6,951.12 ms | 6,951.12 | 0/0,1/1 → 1/1 |
| `shell128` | batch_same_class | K=64 | GC5 | 1/1 ticks, 4,247.62 ms | — | 4,247.62 | 1/1 |
| `shell128` | batch_same_class | K=64 | Northstar | 1/1 ticks, 0.03 ms | 31257/31276 ticks, 1,223.62 ms | 64.43 | /0 → /0,1/1 |
| `shell128` | batch_same_class | K=64 | AdAstra | 1/1 ticks, 3,181.55 ms | — | 3,181.55 | 0/1 |
| `shell128` | batch_same_class | K=64 | beyond-oxygen | 0/1 ticks, 0.00 ms | 1/1 ticks, 3,327.55 ms | 3,327.55 | 1/1 → 1/1 |
| `shell200` | idle_1s |  | Northstar | 20/20 ticks, 4.60 ms | 60625/60625 ticks, 5,322.90 ms | 257.09 | /0 → /0,1/1 |
| `shell200` | idle_1s |  | AdAstra | 1/20 ticks, 32,247.06 ms | — | 32,247.06 | 0/1 |
| `shell200` | toggle_1 |  | GC5 | 1/20 ticks, 50,149.94 ms | 1/1 ticks, 40,398.77 ms | 50,149.94 | 0/0 → 1/1 |
| `shell200` | toggle_1 |  | Northstar | 20/20 ticks, 0.91 ms | 121270/121289 ticks, 7,638.81 ms | 411.08 | /0 → /0,1/1 |
| `shell200` | toggle_1 |  | AdAstra | 1/20 ticks, 25,157.17 ms | 1/81 ticks, 20,233.48 ms | 25,157.17 | 0/0 → 0/0,0/1 |
| `shell200` | batch_wall | K=64 | GC5 | 1/6 ticks, 57,192.82 ms | 1/15 ticks, 60,293.68 ms | 60,293.68 | 0/0 → 0/0,1/1 |
| `shell200` | batch_wall | K=64 | Northstar | 6/6 ticks, 0.38 ms | 121284/121303 ticks, 12,346.43 ms | 608.20 | /0 → /0,1/1 |
| `shell200` | batch_wall | K=64 | AdAstra | 1/6 ticks, 22,588.66 ms | 1/95 ticks, 28,169.03 ms | 28,169.03 | 0/0 → 0/0,0/1 |
| `shell200` | batch_wall | K=256 | GC5 | 1/6 ticks, 60,815.21 ms | 1/15 ticks, 53,336.86 ms | 60,815.21 | 0/0 → 0/0,1/1 |
| `shell200` | batch_wall | K=256 | Northstar | 6/6 ticks, 0.51 ms | 121284/121303 ticks, 11,111.32 ms | 543.55 | /0 → /0,1/1 |
| `shell200` | batch_wall | K=256 | AdAstra | 1/6 ticks, 28,769.53 ms | 1/95 ticks, 17,950.42 ms | 28,769.53 | 0/0 → 0/0,0/1 |
| `shell200` | batch_wall | K=256 | beyond-oxygen | 5/6 ticks, 186,857.28 ms | 1/1 ticks, 32,797.71 ms | 49,226.46 | 0/0,1/1 → 1/1 |
| `shell200` | batch_same_class | K=64 | Northstar | 1/1 ticks, 0.03 ms | 121289/121308 ticks, 8,348.53 ms | 443.93 | /0 → /0,1/1 |
| `shell200` | batch_same_class | K=64 | AdAstra | 1/1 ticks, 24,956.46 ms | — | 24,956.46 | 0/1 |

如何阅读（本次运行的 shell200 示例）：

- **GC5** `toggle_1`：main = tick 0 的一次泄漏扫描（50.1 s，`blocks=cap+1`，`not sealed`）；settle = 恢复状态上的一次密封完整扫描（40.4 s）。`batch_wall` 是同一模式（main 泄漏 57–61 s，settle 密封 53–60 s；20 tick 的节拍只看到 tick 0 的移除状态）。shell128：main 4.0–4.9 s / settle 3.8–4.5 s；shell64：每次扫描约 80–110 ms。对小形状（T=100），GC5 在 main 中扫描五个偶数 tick（5 次泄漏扫描）+ settle 中一次密封扫描；对 shell64/128（T=20）则是一次 + 一次。GC5 `idle_1s`/`batch_same_class` = 一次预定的密封扫描（shell64 78–80 ms，shell128 4.0–4.25 s；shell200 未运行，成本与 settle 扫描相同）。
- **AdAstra** `toggle_1`/`batch_wall`：main = tick 0 的一次泄漏 FloodFill（shell200 22.6–28.8 s，`completed=0`）；settle = 到下一个 `%100` tick 之前的空闲 tick + 一次密封扫描（shell200 18.0–28.2 s）。shell128：main 2.4–3.2 s / settle 3.6–5.1 s；shell64：main 67–76 ms / settle 68–70 ms。`idle_1s`/`same_class` = 一次密封扫描（shell200 25.0–32.2 s）。小形状：main = 泄漏扫描，settle = 密封扫描；对 box5–box18，AdAstra 的上限就是它自己的默认值 6000，所以泄漏为 `filled=6000`。
- **beyond-oxygen**：每次编辑之后的每个 tick 都会 bake。`toggle_1` shell200 会是 21 次 bake（setup 1 + main 19 + settle 1）≈ 14 min/次运行 → 跳过（§5.1）；shell128 实测 21 次 bake ≈ 总共 75 s（main 71.3 s + settle 3.7 s）。`batch_wall` = 每次运行 7 次 bake（setup 1 + main 5 + settle 1）：shell128 K=64 为 main 17.8 s + settle 3.4 s，K=256 为 21.4 s + 7.0 s；shell200 K=256 的 main 5 次 bake = 186.9 s（3 次泄漏 36–49 s + 2 次密封 31–34 s），settle 1 次密封 bake = 32.8 s，setup bake 50.5 s → 计时总计 219.7 s。对小形状 toggle_1 T=100 = 100 次 bake（main 99 + settle 1）→ 15–46 ms，尽管每次 bake 都是亚毫秒级。
- **Northstar**：main 只有 beginSeal + 前 19/5/1 次更新（亚毫秒级）；settle 承担其余轮次。shell200 `toggle_1`：main 0.91 ms，settle 7.64 s，跨 121,289 tick（2 轮）；`batch_wall`：settle 11.1–12.3 s，跨 121,303 tick；`idle_1s`：5.32 s，跨 60,625 tick；`batch_same_class`：8.35 s，跨 121,308 tick。settle 包含进行中的一轮（泄漏，在 cap 处提前退出），以及最后一次编辑之后新开始的密封轮。Northstar 的 tick 数才是与墙钟相关的数字（128 格/tick，20 tick 冷却）；它在 shell200 上每轮的计算只有几秒。

### 4.6 `dumbbell_plug`——各模组眼中的 2 群 ↔ 1 群合并（仅源点一侧）

原始逐 tick 格数（第 1 次运行，main）：tick 0 = 插板移除，tick 1 = 插板恢复，交替进行。`cells` 是 runner 的工作集：GC5 `blocksToSeal`，Northstar `visited`，AdAstra `positions`，beyond `newBlocks`（不含排气格）。

| 引擎 | tick 0 格数 | tick 1 格数 | tick 2 格数 | tick 20 格数 | tick 39 格数 | cells_end | sealed_end | total_ms |
|---|---|---|---|---|---|---|---|---|
| GC5 | 1793 | 1793 | 1793 | 1793 | 1793 | 892 | 1 | 0.2883 |
| Northstar | 892 | 892 | 892 | 1793 | 1793 | 892 | 1 | 0.61135 |
| AdAstra | 1793 | 1793 | 1793 | 1793 | 1793 | 892 | 0 | 0.19145 |
| beyond-oxygen | 891 | 1792 | 891 | 891 | 1792 | 891 | 1 | 3.6571 |

- **GC5** 在本地 tick 0 和 20 扫描 → 两次都是插板*已移除* → `blocks=1793`（一个群，密封）。恢复状态只能被下一次预定扫描看到，即 settle 中的 g=60 → `cells_end=892`（仅源点一侧）。总成本 0.29 ms。
- **AdAstra** 在全局 `%100` 扫描：只有 tick 0（插板移除）→ `filled=1793`；恢复状态由 settle 中的下一次扫描捕获 → `cells_end=892`（就它所能判断的是 2 个群——它始终只从源点洪泛）。总计 0.19 ms。
- **beyond-oxygen** 每个 tick 都 bake：tick 0 的 bake 发生在第一次编辑*之前*，所以看到的是基线（插板在位 → 891）；tick 1 看到插板已移除 → 1792；tick 2 → 891；…；main 的最后一个 tick 39 看到移除 → 1792，settle 在恢复后 bake → 891。40 次 bake 总计 3.66 ms。
- **Northstar** 在插板翻转期间跨 tick 推进：进行中的那一轮在插板打开时达到 `visited=1793`（在 tick 38/39 可见），随后编辑后的新一轮看到恢复状态 → `cells_end=892`。40 个 tick + settle 总计 0.61 ms。
- 结论：当插板在四个模组扫描期间被移除时，它们都能*跟上*这次合并（源点到达 1,793 格 / 1,792 个新方块），但在基线及静止状态下，它们始终只跟踪 892 格的源点分量。1,784 格的两群整房状态从未被任何模组 port 表示；不要把它们的基线 `cells` 与 Starbeam 的 1,784/2 群结果相比较。

## 5. 跳过项、缺口与未测量的动作

### 5.1 有意未运行的组合

| 引擎 | 形状 | 场景 | 参数 | 状态 | 原因 |
|---|---|---|---|---|---|
| beyondoxygen | shell200 | toggle_1 |  | skipped | 每次运行 21 次满上限 bake（setup 1 + main 19 + settle 1）。实测 200^3 bake 成本为 31-49 s（shell200 batch_wall K=256：5 次 main bake 用 186.9 s = 约 37 s/bake，settle bake 32.8 s，setup bake 50.5 s）=> toggle_1 每次运行约 13-16 min；因时间盒限制未跑。shell200 batch_wall K=256（7 次 bake，计时 219.7 s）和 shell128 toggle_1（21 次 bake，计时 75 s）覆盖了 beyond 的顶面外壳编辑行为。 |
| beyondoxygen | shell200 | batch_wall | K=64 | skipped | 与 K=256 相同的 7 次 bake 模式（计时约 3.7 min / 墙钟约 4.5 min）；beyond 以 K=256 作为 200^3 批量编辑的代表性测量。 |
| beyondoxygen | shell200 | batch_same_class | K=64 | skipped | 每次运行 2 次完整 bake（setup + 编辑后的延迟 bake）约 80 s；本轮未在 shell200 上运行（同分类编辑已在 shell64、shell128 和全部小形状上测量）。 |
| beyondoxygen | shell200 | idle_1s |  | skipped | beyond 由编辑驱动：每个已测形状的空闲计时计算都是 0.000 ms（setup bake 不计时）；在 shell200 上没有新信息。 |
| beyondoxygen | shell200 | rate_sweep | r=1 | skipped | 所有引擎都没有在壳上运行该场景；对 beyond，rate_sweep 会每个 tick 都 bake（每次运行约 21 次 bake，类似 toggle_1，约 14 min/次）；shell64 的 rate_sweep 已对全部 4 个模组测量。 |
| beyondoxygen | shell200 | rate_sweep | r=4 | skipped | 所有引擎都没有在壳上运行该场景（与 r=1 相同的每 tick 完整 bake 模式）；shell64 的 rate_sweep 已测量。 |
| gc5 | shell200 | idle_1s |  | not_run | 可选；shell200 的 GC5 因时间盒只跑了 toggle_1 + batch_wall K=64/K=256。GC5 空闲 = 一次预定的密封扫描，成本与 toggle_1/batch_wall 中测得的 GC5 settle 扫描相同（每次运行 setup 约 40-50 s + main 扫描约 40-50 s）。 |
| gc5 | shell200 | batch_same_class | K=64 | not_run | 可选；GC5 的同分类编辑不会触发任何特殊行为：下一次预定扫描（g=20）就是首次扫描，成本与空闲/settle 扫描相同（约 40-60 s；toggle_1 settle 扫描 40.4 s，预热基线 43.3 s）。 |
| gc5 | shell200 | rate_sweep | r=1 | not_run | 所有引擎都没有在壳上运行该场景；对 GC5 的行为类似 toggle_1（在预定 tick 做泄漏扫描）。shell64 的 rate_sweep 已测量。 |
| gc5 | shell200 | rate_sweep | r=4 | not_run | 所有引擎都没有在壳上运行该场景；对 GC5 的行为类似 toggle_1。shell64 的 rate_sweep 已测量。 |
| adastra | shell200 | rate_sweep | r=1 | not_run | 所有引擎都没有在壳上运行该场景；对 AdAstra 的行为类似 toggle_1（在预定 tick 做泄漏 FloodFill）。shell64 的 rate_sweep 已测量。 |
| adastra | shell200 | rate_sweep | r=4 | not_run | 所有引擎都没有在壳上运行该场景；对 AdAstra 的行为类似 toggle_1。shell64 的 rate_sweep 已测量。 |
| northstar | shell200 | rate_sweep | r=1 | not_run | 所有引擎都没有在壳上运行该场景；已测量 shell64 rate_sweep r=1/r=4（总计 90.6 / 94.1 ms）。 |
| northstar | shell200 | rate_sweep | r=4 | not_run | 所有引擎都没有在壳上运行该场景；shell64 的 rate_sweep 已测量。 |
| 全部 | shell128 | rate_sweep | r=1 | not_run | shell128 未运行（时间盒限制）；已测量 shell64 上全部 4 个模组的 rate_sweep，以及 box10/box16/net4/dumbbell 的 rate_sweep。 |
| 全部 | shell128 | rate_sweep | r=4 | not_run | shell128 未运行（时间盒限制）；已测量 shell64 + 4 个核心小形状的 rate_sweep。 |
| 全部 | box5,box8,box12,box18,box32,hall_x,hall_y,hall_z,sphere9,utube | rate_sweep | r=1 | not_run | 这 10 个形状不在 rate_sweep 现有的 quick/full 矩阵中；rate_sweep 已在 shell64（全部 4 个模组）和 box10/box16/net4/dumbbell 上测量。 |
| 全部 | box5,box8,box12,box18,box32,hall_x,hall_y,hall_z,sphere9,utube | rate_sweep | r=4 | not_run | 这 10 个形状不在 rate_sweep 现有的 quick/full 矩阵中；rate_sweep 已在 shell64 和 box10/box16/net4/dumbbell 上测量。 |
| 全部 | 全部 | interior_place_remove_1 |  | no_harness_scenario | SCENARIOS.md 3.3 的行“室内放/拿 1 格方块”：harness 没有室内格编辑工作负载（只有顶面外壳格和 dumbbell 插板）。需要新场景；不能通过重跑旧矩阵补齐。 |
| 全部 | 全部 | full_wall_build |  | no_harness_scenario | SCENARIOS.md 3.3 的行“砌一整面隔墙”/“开门洞”/“堵门洞”/“拆整墙”：harness 中不存在隔墙/门洞工作负载。未对任何模组测量。 |
| 全部 | 全部 | doorway_open_close |  | no_harness_scenario | harness 中没有隔墙/门洞工作负载；未对模组测量。 |
| 全部 | 全部 | full_wall_remove |  | no_harness_scenario | harness 中没有隔墙/门洞工作负载；未对模组测量。 |
| 全部 | 全部 | contiguous_16x16_shell_batch |  | no_harness_scenario | batch_wall K=256 编辑的是最近的 256 个顶面外壳格，而非连续的 16x16 面片；仅是最接近的可用代理。 |
| 全部 | 全部 | x_min_face_center_1_cell |  | no_harness_scenario | toggle_1 编辑 topCenter（顶面）；SCENARIOS.md 2.1 的单洞示例使用的是 x-min 面中心。方块/壳是对称的；hall_*/utube 不是。 |

### 5.2 本 harness 无法表达的 `SCENARIOS.md` §3.3 动作

这些行仍保持 **还没测 / 对模组未测** —— 它们需要新的 harness 工作负载（或另一套测试装置），而不是重跑旧矩阵：

- 室内放/拿 1 格方块（interior place/remove）：没有任何 harness 场景会编辑室内的可通行格。
- 砌一整面 198×198 隔墙 / 开 1×1 门洞 / 堵门洞 / 拆整面隔墙：没有任何 harness 场景会建造/拆除隔墙。
- 一次敲/补 16×16 连续外壳：`batch_wall K=256` 是最近的 256 个顶面外壳格，不是连续面片；`batch_wall` 是最接近的可用代理，并已如此标注。
- `toggle_1` 的方向是顶面（`topCenter`），不是 §2.1 中 Starbeam 1.1 使用的 x-min 面；对方块/壳形状几何是对称的，但对 `hall_*`/`utube` 顶面是另一个面。
- `SCENARIOS.md` 中 Starbeam 1.1 的逐个动作数字是仅引擎的单动作耗时；这里的模组数字是按各模组真实节拍统计的 harness main/settle tick 总和（周期性 20/100 tick 扫描、渐进式 128 格轮次、延迟 bake）。不要直接相减或求比值；比较量级与机制即可。

## 6. 对照说明（数据说明了什么）

1. **在最小上限内，每个模组最终都能密封每一条基线（17/17）。** 没有基线在 `max(default, N+4096)` 处失败/截断。AdAstra 只说 `completed=1`，没有密封判定。
2. **对每个模组来说，一次泄漏的成本约等于一整间房的扫描量。** 在 cap ≈ N+4096 下，打开一格顶面外壳就会让 GC5 `blocks=cap+1`（shell200 的 main 扫描：toggle_1 为 50.1 s，batch_wall 为 57–61 s；预热密封基线 43.3 s），AdAstra `filled=cap`（shell200 22.6–28.8 s），beyond `newBlocks=cap`（shell200 每次泄漏 bake 31–49 s），Northstar 为一轮约 60.6k tick 的泄漏（shell200 上计算约 4.5–7 s）——而正常密封轮是同一量级（§4.5）。所以对 GC5/AdAstra 在 shell64/128/200 上，`toggle_1` 的成本 ≈ 1 次泄漏轮 + 1 次密封轮（外加不计时的 setup）；单格编辑对任何模组都不是局部的。
3. **节拍决定了模组能看到什么。** GC5（每 20 tick）和 AdAstra（每 100 tick）不会对逐次编辑作出反应。在 20 tick 的大形状 `toggle_1` 中，main 恰好包含一次扫描；在 6 tick 的 `batch_wall` 中，整个 3 轮批处理被压缩为 main 中一次泄漏状态扫描 + settle 中一次密封扫描。在 100 tick 的小形状 `toggle_1` 中，GC5 在 main 里做 5 次泄漏扫描，而 AdAstra 做 1 次。`idle_1s` 对 GC5/AdAstra/Northstar 是一次扫描/一轮的成本，对 beyond 为 0。
4. **beyond-oxygen 是重复顶面外壳编辑中最贵的模组**，因为它在*每次*编辑后的那个 tick 重新 bake：100 tick 的小形状 `toggle_1` 要 100 次 bake（15–46 ms），20 tick 的壳 `toggle_1` 要 21 次 bake（shell64 总计约 1.93 s，shell128 总计约 75 s，shell200 约 13–16 min/次运行 → 跳过），`batch_wall` 要 7 次 bake（shell64 约 0.45 s，shell128 约 21–28 s，shell200 K=256 计时 219.7 s / 墙钟约 4.7 min）。
5. **Northstar 计算便宜但 tick 上很慢**：shell200 上 main 为 0.2–0.9 ms，每个编辑场景在 60.6k–121.3k tick 上总计 7.6–12.3 s。按 20 TPS，一轮约 50 min（60,645 tick）；121k tick 的 settle 意味着最后一次编辑后还有两轮，即若观察到密封结论，约 100 min 的游戏时间。它在 shell200 上的 `idle_1s` 即使没有编辑也是一整轮（计算约 5.3 s / 60.6k tick）。
6. **同分类编辑：** GC5/AdAstra 只做下一次预定扫描（对编辑无反应）；beyond 因脏标志重新 bake（`batch_same_class` shell200：2 次 bake ≈ 80 s）；Northstar 开新一轮；只有 Starbeam 跳过。在小形状上，四者成本都 <1 ms。
7. **`dumbbell` / `dumbbell_plug`：** 基线只有源点一侧的 892 格；拔掉插板的那一轮，GC5/AdAstra/Northstar 达到 1,793 格，beyond 达到 1,792 个新方块，恢复后回到 892/891。基线时没有任何模组跟踪第二个 892 格的房间。
8. **`rate_sweep`：** r=1/r=4 时每个 tick 都翻转顶面外壳格，所以末态是泄漏的，成本由泄漏轮主导；shell64：GC5 190–194 ms，AdAstra 144–172 ms，beyond 1.78–2.22 s，Northstar 91–94 ms（`total_ms`）。这是编辑速率压力测试，不是密封末态。
9. **不要与 Starbeam 1.1 数字混用**（仅引擎、单动作、不含 tick 节拍/settle/setup），也不要与 `default`/`relaxed` 上限结果混用。`default` 上限结果在 `results/kernel/`；relaxed 上限结果在 `results/kernel-raised/`（那里跳过了模组的顶面外壳编辑，因为 8M 的泄漏每次要花 20–72 s）。

## 7. 复现

在 `benchmark-suite/` 下执行（Windows PowerShell 5.1；使用 `powershell -NoProfile -ExecutionPolicy Bypass -File ...`；本机 PATH 上没有 `pwsh`）。所有脚本都在 [`scripts/`](scripts/) 中。

```powershell
# 1) baseline, all 17 x 4 mods (cold pass W=1,R=2 small / W=0,R=1 shells)
powershell -NoProfile -ExecutionPolicy Bypass -File results\kernel-mincap-all\scripts\run_baseline.ps1
# 2) warm shell baselines (W=1,R=1) + higher-rep small baselines (W=2,R=5)
powershell -NoProfile -ExecutionPolicy Bypass -File results\kernel-mincap-all\scripts\run_baseline_warm.ps1
powershell -NoProfile -ExecutionPolicy Bypass -File results\kernel-mincap-all\scripts\run_baseline_small_r5.ps1
# 3) edit scenarios, mod ports only (MinCapExtra; same Main.runOne)
powershell -NoProfile -ExecutionPolicy Bypass -File results\kernel-mincap-all\scripts\run_edits.ps1 -Stages small
powershell -NoProfile -ExecutionPolicy Bypass -File results\kernel-mincap-all\scripts\run_edits.ps1 -Stages rate_small
powershell -NoProfile -ExecutionPolicy Bypass -File results\kernel-mincap-all\scripts\run_edits.ps1 -Stages shell64,shell128
powershell -NoProfile -ExecutionPolicy Bypass -File results\kernel-mincap-all\scripts\run_edits.ps1 -Stages shell200_northstar,shell200_adastra,shell200_gc5,shell200_beyond
# 4) aggregate + rebuild REPORT.md
python results\kernel-mincap-all\scripts\analyze_mincap.py
python results\kernel-mincap-all\scripts\build_report.py
```

底层的直接调用模式（classpath 需要两个当前的 Starbeam jar，因为 `bench.Main` 导入了 `SealEngine`；仅模组的运行从不触及它）：

```powershell
$cp = "harness\out;..\starbeam\starbeam-core\target\starbeam-core-1.1.jar;..\starbeam\starbeam-engine\target\starbeam-engine-1.1.jar;harness\lib\fastutil-8.5.9.jar"
java -Xmx4g -XX:+UseSerialGC -cp $cp bench.Main --mode run --engine gc5 --caps minimal --preset baseline-only `
  --geometries box5,... --warmups 2 --reps 5 --out ... --summary-out ... --validation-out ... --out-dir ...
java -Xmx4g -XX:+UseSerialGC -cp $cp bench.MinCapExtra --mode run --engine northstar --caps minimal `
  --geometries shell200 --scenarios idle_1s,toggle_1,batch_wall,batch_same_class --warmups 0 --reps 1 --settle-cap 300000 ...
```

本轮使用的一次性 shell200 调用（在批量脚本之后）：`shell200_northstar` = idle_1s,toggle_1,batch_wall,batch_same_class；`shell200_adastra` = idle_1s,toggle_1,batch_wall,batch_same_class；`shell200_gc5` = toggle_1,batch_wall；`shell200_beyond` = batch_wall，带 `--params K=256`。准确的开始/结束时间与每个场景的耗时可查看 `logs/driver_*.log`。

## 8. 文件索引

- [`mincap_all.csv`](mincap_all.csv) —— 按引擎 × 形状 × 场景 × 参数聚合（中位数/范围）：`cap, main_total_ms, main_ticks, settle_total_ms, total_ms, settle_ticks, edits_total, runs, ... sealed, completed, converged, rounds, cells_end, notes`。
- [`mincap_all_runs.csv`](mincap_all_runs.csv) —— 每条正式运行，含原始 harness summary 列 + `tag`、`cap`。
- [`tables/MINCAP_TABLES.md`](tables/MINCAP_TABLES.md) —— 自动生成的完整表格（与 §2/§4 相同的纯 Markdown）。
- `tables/baseline_17x4.csv`, `baseline_matrix_main_ms.csv`, `baseline_existing_compare.csv`, `edit_matrix_main_ms.csv`, `edit_matrix_total_ms.csv`, `edit_matrix_flags.csv`, `edit_tick_stats.csv`, `shell_phase_breakdown.csv`, `dumbbell_plug_ticks.csv`, `skips.csv`.
- `raw/<tag>.csv` —— 逐 tick 原始数据（包含 `run<=0` 的 warmup 运行）；`summary/<tag>.csv` —— 每条正式运行一行；`validation/<tag>.csv` —— 只有表头（模组运行不做校验）；`runstate/<tag>/skipped_<engine>.csv` —— 空表头；`logs/` —— 完整的 java stdout + `driver_*.log`。
- `scripts/` —— `run_baseline.ps1`、`run_baseline_warm.ps1`、`run_baseline_small_r5.ps1`、`run_edits.ps1`、`analyze_mincap.py`、`build_report.py`，以及 `peek_*.py` 辅助脚本。

---
*所有数字均来自本次运行（2026-12-21，共享主机）。没有任何结果是编造的；每次运行的值和范围在 `mincap_all_runs.csv` / `summary/` 中。AdAstra 的 `sealed=0` 是设计如此（没有 sealed 布尔量）；四个模组的 dumbbell 均仅有源点一侧。*

