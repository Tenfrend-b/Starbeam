# Kernel benchmark harness — Starbeam vs 太空/氧气模组气密算法（纯 Java 保真移植）

本目录是 `benchmark-suite/DESIGN.md` §1-A 的 **Kernel benchmark** 实现：在同一个 JVM/同一几何位图/同一操作序列下，用**真实 Starbeam 1.0 `SealEngine`** 对比 5 个模组密封判定核心循环的**保真纯 Java 移植**（GC5、Northstar Redux、Ad Astra、beyond-oxygen）与一个**朴素全量洪水**参照（naive），测量纯计算耗时。

> 这是**算法核基准**，不是模组 jar 端到端，也不是第三方认证。所有模组都以整格 BARRIER/PASSABLE 近似逐面/体素形状（对逐面模组偏有利）；不含 Minecraft 世界读取、BlockEntity/事件调度、网络、渲染、存档、GC 注册、线程切换。实机结果见 `results/live/` 与最终报告，两条证据线要分开写。

---

## 1. 快速开始

前置：`java` / `javac` 为 **Java 21**（PATH 上；实测 Zulu 21.0.4）。真实 `starbeam-core-1.0.jar` 是 class-file version 65，Java 17 无法加载；harness 自身只用 Java 17 语法，但实际用 21 编译/运行。

依赖（均已就位，无需联网）：
- `starbeam-project/starbeam/starbeam-core/target/starbeam-core-1.0.jar`
- `starbeam-project/starbeam/starbeam-engine/target/starbeam-engine-1.0.jar`
- `harness/lib/fastutil-8.5.9.jar`（Maven Central 在本网络下载 8.5.15 失败，从 `servers/paper-starbeam/libraries/it/unimi/dsi/fastutil/8.5.9/` 复制；Northstar/Ad Astra 只用 long 集合/FIFO 等稳定 API）

在 `benchmark-suite` 目录运行：

```powershell
# 全矩阵：编译 → 导出 geometries/workloads JSON → 6 个 engine 各自独立 JVM → merge + summary.md + matrix.csv
powershell -NoProfile -ExecutionPolicy Bypass -File harness\run.ps1

# 只跑一个 engine（隔离 JIT/GC），其余 part 保留，再 merge
powershell -NoProfile -ExecutionPolicy Bypass -File harness\run.ps1 -Engines starbeam -SkipMerge
powershell -NoProfile -ExecutionPolicy Bypass -File harness\run.ps1 -Engines starbeam -SkipCompile -SkipExport -SkipMerge

# 小矩阵 / 过滤（透传给 bench.Main）
powershell -NoProfile -ExecutionPolicy Bypass -File harness\run.ps1 -Engines gc5 -Preset quick -MainArgs '--geometries box10,box16 --warmups 1 --reps 1'
```

> Windows PowerShell 5.1 默认执行策略会拦截 `.ps1`，故需要 `-ExecutionPolicy Bypass`；若装了 PowerShell 7 可 `pwsh -File ...`。直接 `java` 调用不需要脚本策略，例如：

```powershell
java -Xmx4g -XX:+UseSerialGC -cp "harness\out;..\starbeam\starbeam-core\target\starbeam-core-1.0.jar;..\starbeam\starbeam-engine\target\starbeam-engine-1.0.jar;harness\lib\fastutil-8.5.9.jar" `
  bench.Main --mode run --engine starbeam --preset full `
  --out results\kernel\parts\raw_starbeam.csv --summary-out results\kernel\parts\summary_starbeam.csv --validation-out results\kernel\parts\validation_starbeam.csv
```

`run.ps1` 的 JVM 规则（6 个 engine 完全一致）：`-Xmx4g -XX:+UseSerialGC`，并且**每次 run 之后在计时区外 `System.gc()`**（`--gc-between-runs` 默认开；`--no-gc-between-runs` 可关）。

### 为什么是 SerialGC + run 间 GC

`SealEngine.rebuildIndexFromMap()` 在 shell200 会分配多个 60 MB 级 `long[]`（A 成员表、BFS 队列等，属于 G1 的 humongous region）。同机实测：默认 G1 + `-Xmx4g`、同一个 harness 进程连续跑多个几何后，shell200 baseline 的 `rebuildIndexFromMap` 为 **2.4–3.8 s**；去掉前面几何的旧生代垃圾影响/换用 SerialGC 后为 **0.68–0.89 s**，与独立探针 `Shell200Probe`（0.80–1.00 s，lead 实机探针 922 ms）一致。SerialGC 对 6 个 runner 采用相同规则，避免把 G1 humongous 的 GC 抖动误记成算法时间；它也改变常数因子，属于 harness 的实验规则而非"自然"结果。`--gc-between-runs` 在每个 run 结束后（含 warmup）于计时区外触发一次 `System.gc()`。

### 共租噪声

本次运行期间同机还有其他 agent 的实机 Paper/模组服务器与探针进程（16 逻辑 CPU）。大重建对内存带宽/GC 仍敏感：例如 shell64 baseline 两个正式样本 18.7 / 109.4 ms，starbeam shell200 rate_sweep 只有 1 个正式样本。`summary.csv` 保留每次 run，`summary.md` 的 `range` 给出 total 的 min~max；**不要对 <5–10% 的差异下结论**。若要更干净的数字，可在机器空闲时 `-Engines starbeam -SkipMerge` 重跑并用 merge 重新生成表（脚本会覆盖 parts）。

---

## 2. 目录与产物

```
benchmark-suite/
  harness/
    src/main/java/bench/*.java       # 全部 harness 源码（无外部构建工具，javac 直接编译）
    lib/fastutil-8.5.9.jar
    out/                              # javac 输出（run.ps1 生成）
    run.ps1                           # 编译 + 导出 + 分 engine 运行 + merge
    README.md                         # 本文件
  geometries/geometries.json          # 17 个几何的坐标/计数/source/topSkin/oracle 校验结果
  workloads/workloads.json            # 每个几何的工况、tick 数、编辑数、参数说明
  results/kernel/
    raw.csv                           # 每 run 每 tick 原始记录（62,962 行）
    summary.csv                       # 每次正式 run 一行（1,722 行）
    summary.md                        # 自动生成表 + 人工核对的关键观察（§0）
    KEY_FINDINGS.md                   # 精简版 key findings（给最终报告用：有效/无效比较、shell200 探针结论）
    validation.csv                    # Starbeam 对拍（162 行）
    matrix.csv                        # 实际执行的 (engine,geometry,scenario,param) 组合（636 行）
    parts/                            # 分 engine 原始 part（raw_/summary_/validation_<engine>.csv）
    logs/run_<engine>.log             # 每个 engine 的运行日志
    probes/shell200_*.log             # shell200 大批量 add / baseline 独立探针日志
```

源码文件：

| 文件 | 作用 |
|---|---|
| `Geometry.java` | 17 个几何的定义、domain/region 映射、interior/skin/plug 位图、source、topCenter、topSkin 排序、`passableInteriorCells`/`barrierCells` 列表 |
| `Oracle.java` | 独立 oracle：几何 baseline BFS 校验；Starbeam 状态 oracle（A = passable 且六向均有 barrier、6 连通群、sealed、canonical partition）——**不调用 engine** |
| `World.java` / `Edit.java` | 模组/naive 共享的二进制世界；一次编辑（target barrier + `sameClass` 标记） |
| `Runner.java` | runner 抽象与 tick 协议 |
| `StarbeamRunner.java` | 真实 `BinaryStarMap` + `SealEngine`（rebuild / applyChanges / 查询） |
| `Gc5Runner.java` | TeamGalacticraft GC5 `SealerManager` 移植 |
| `NorthstarRunner.java` | Northstar `ProgressiveBlockSealer` 移植（fastutil） |
| `AdAstraRunner.java` | Ad Astra `FloodFill3D.run` 移植（fastutil + 装箱） |
| `BeyondOxygenRunner.java` | beyond-oxygen `HermeticArea.bake` 移植 |
| `NaiveRunner.java` | 自写紧凑数组/队列全量洪水参照 |
| `Scenario.java` | 工况/编辑序列/执行矩阵/`workloads.json` 导出 |
| `Summary.java` | merge parts、matrix、自动生成 `summary.md` |
| `Shell200BatchProbe.java` | 独立探针：复现实机 shell200 237,608 barrier 一次 batch（不属矩阵） |
| `Main.java` | CLI、tick 循环、计时、raw/summary/validation 写出、校验 |

`--mode export-geometries` 会重算并写出 `geometries/geometries.json`（含独立 oracle 校验）与 `workloads/workloads.json`。

---

## 3. 几何（DESIGN §2 的精确实现）

统一约定（`Geometry.java`）：

- 设计坐标中定义 `interior`（含 plug）与 `plugs`；`region` = interior 包围盒向每侧扩 1（皮肤贴着每个面）。
- `skin` = 在 interior 外、与 interior **6 邻**的格（**只含面邻接，不含棱/角**）；`barrier0 = skin ∪ plugs`；`interior` 中除 plug 外为 passable。
- 映射到 domain：`global = design - regionMin + (2,2,2)`；即 region 从 `(2,2,2)` 开始，每侧至少 `PAD=2` 的 passable 真空；domain 每轴 = `roundUp16(regionDim + 4)`（16 的倍数，16–1024）。
- **因此 shell 的 barrier 数不是"外立方减内立方"**：shell200 的 barrier = 235,224（face skin），而 `200³−198³ = 237,608`（含棱/角）。`scripts/Shell200Probe.java` 的实机近似用完整 200³ 外壳（237,608）；两者 A 都是 7,762,392。DESIGN §2 明确 barrier 是"面相邻蒙皮 ∪ plugs"，本 harness 按此实现并在 JSON 记录实际计数。
- `source` 是显式选定的 passable interior 格；`topCenter` = 距 source 的 xz 距离最近的 top-facing skin 格（其下方是 interior）；`topSkin` = 全部 top-facing skin 格按（xz 距离², x, z, y）升序。
- 所有 JSON 坐标均为 **domain 坐标**；`definition` 字段用设计坐标描述形状。

| 名称 | domain dims | region dims | interior | passable interior | barrier (skin+plugs) | source (domain) | topCenter | topSkin 数 | baseline oracle |
|---|---|---:|---:|---:|---:|---|---|---:|---|
| box5 | 16×16×16 | 7³ | 125 | 125 | 150 | (5,5,5) | (5,8,5) | 25 | 1 群 sealed |
| box8 | 16×16×16 | 10³ | 512 | 512 | 384 | (6,6,6) | (6,11,6) | 64 | 1 群 sealed |
| box10 | 16×16×16 | 12³ | 1000 | 1000 | 600 | (7,7,7) | (7,13,7) | 100 | 1 群 sealed |
| box12 | 32×32×32 | 14³ | 1728 | 1728 | 864 | (8,8,8) | (8,15,8) | 144 | 1 群 sealed |
| box16 | 32×32×32 | 18³ | 4096 | 4096 | 1536 | (10,10,10) | (10,19,10) | 256 | 1 群 sealed |
| box18 | 32×32×32 | 20³ | 5832 | 5832 | 1944 | (11,11,11) | (11,21,11) | 324 | 1 群 sealed |
| box32 | 48×48×48 | 34³ | 32768 | 32768 | 6144 | (18,18,18) | (18,35,18) | 1024 | 1 群 sealed |
| shell64 | 80×80×80 | 64³ | 238328 | 238328 | 23064 | (33,33,33) | (33,65,33) | 3844 | 1 群 sealed |
| shell128 | 144×144×144 | 128³ | 2000376 | 2000376 | 95256 | (65,65,65) | (65,129,65) | 15876 | 1 群 sealed |
| shell200 | 208×208×208 | 200³ | 7762392 | 7762392 | 235224 | (101,101,101) | (101,201,101) | 39204 | 1 群 sealed |
| hall_x | 80×16×16 | 65×9×9 | 3087 | 3087 | 1862 | (34,6,6) | (34,10,6) | 441 | 1 群 sealed |
| hall_y | 16×80×16 | 9×65×9 | 3087 | 3087 | 1862 | (6,34,6) | (6,66,6) | 49 | 1 群 sealed |
| hall_z | 16×16×80 | 9×9×65 | 3087 | 3087 | 1862 | (6,6,34) | (6,10,34) | 441 | 1 群 sealed |
| sphere9 | 32×32×32 | 21³ | 3071 | 3071 | 918 | (12,12,12) | (12,22,12) | 253 | 1 群 sealed |
| utube | 48×48×16 | 29×29×5 | 675 | 675 | 912 | (4,16,4) | (4,30,4) | 153 | 1 群 sealed |
| net4 | 48×16×48 | 35×9×35 | 2808 | 2808 | 2208 | (7,6,7) | (7,10,7) | 504 | 1 群 sealed |
| dumbbell | 48×16×32 | 35×9×13 | 1793 | 1784 | 1199 (skin 1190 + plug 9) | (8,6,8) | (8,10,8) | 275 | **2 群** sealed；拆 plug 合 1 群 1793 格、无泄漏；恢复 2 群 1784 格 |

设计坐标形状定义（完整描述见 `geometries.json` 的 `definition`）：

- **boxN**：interior `1..N`³；region `0..N+1`；source `((N+1)/2)`³。
- **shellN**：region `0..N-1`，interior `1..N-2`³；source `((N-1)/2)`³。
- **hall_A**：interior `1..dx × 1..dy × 1..dz`（63×7×7 或其置换）；source 为各轴 `(d+1)/2`。
- **sphere9**：`x,y,z ∈ 0..20` 且 `(x-10)²+(y-10)²+(z-10)² ≤ 81`（格心到设计中心 `(10.5,10.5,10.5)` 的欧氏距离 ≤ 9 的格；落在边界上含等号）；source `(10,10,10)`。
- **utube**：横放的 U（开口 +x），3×3 截面，三段各 27 长：竖管 `x=4..6,y=4..30,z=8..10`；下横管 `x=4..30,y=4..6,z=8..10`；上横管 `x=4..30,y=28..30,z=8..10`（两处拐角重叠 3³，interior=675）；source `(5,17,9)` 在竖管中部。
- **net4**：四间 9×7×9 房间（中心 `(8,8,8),(32,8,8),(8,8,32),(32,8,32)`，即 `x,z∈{4..12,28..36}, y=5..11`）用 3×3 走廊首尾成环：A-B `x=13..27,y=7..9,z=7..9`；B-D `x=31..33,y=7..9,z=13..27`；D-C `x=13..27,y=7..9,z=31..33`；C-A `x=7..9,y=7..9,z=13..27`；source = 房间 A 中心 `(8,8,8)`。
- **dumbbell**：房间 A `x=4..14,y=5..11,z=4..14`、B `x=26..36,y=5..11,z=4..14`；走廊 `x=15..25,y=7..9,z=7..9`；plug = 走廊中点断面 `x=20,y=7..9,z=7..9`（9 格）；source = 房间 A 中心 `(9,8,9)`。

### 独立 BFS oracle 校验（`--mode export-geometries` 自动执行）

对每个几何，`Oracle.validateGeometry()`（不调用 engine）检查：

1. baseline 从 source 在 padded domain 上对非 barrier 格做 6 邻 BFS：源点分量 + 其余 passable interior 分量；所有 passable interior 都落在某个分量内；任何分量都不触及 region 之外（PAD 环）→ 无泄漏。无 plug 的几何源点分量 = 全部 passable interior（1 群）；dumbbell 是 2 个封闭分量（源点一侧 892 + 另一侧 892 = 1784），这是 DESIGN 的预期。
2. 打开 `topCenter` 一个 skin 格后，从 source 的 BFS 必须到达 region 外（`hole_leak_cells_outside_region > 0`）——证明顶面中心确实是"蒙皮"，能被打开。
3. baseline 的 star-closure A（独立行扫描）格数与群数 = passable interior 的格数与分量数。
4. dumbbell 额外：把 9 个 plug 全设为 passable 后，从 source BFS 必须到达全部 1793 格 interior、1 个分量、无泄漏。

结果：`geometries/geometries.json` 的 `all_validated = true`，17/17 `validation.ok=true`；`hole_top_center_leaks=true` 全部成立；`dumbbell` 的 `plug_removed_groups=1`、`plug_removed_reachable_cells=1793`、`plug_removed_leaks=false`。

---

## 4. Tick 协议、setup 相位与指标

`Main.runOne` 的每个 tick `g`（global tick 从 0 递增）：

```
runner.resetTick()
runner.preTick(g)                  // 仅 beyond-oxygen 用：若 dirty，则在此 bake（看到的是 tick g-1 编辑后的世界）
world.apply(edits[g])              // 共享二进制世界（不计时）
runner.onEdits(g, edits)           // Starbeam: applyChanges（计时）；beyond: 任何编辑（含 sameClass）标 dirty
runner.tick(g, edits.size())       // GC5 每 20 tick 扫；AdAstra 每 100 tick 扫；Northstar processSeal 每 tick；naive 有编辑的 tick 扫
capture: compute_ms / sealed / completed / leak / a_cells / groups / cells / rounds / work / note
```

- Starbeam 的计时 = `rebuildIndexFromMap()`（baseline 或非 baseline 的 setup）或 `applyChanges(batch)`（每次 onEdits）；`world.apply` 对 Starbeam 无作用（它有自己的 `BinaryStarMap`，由 applyChanges 修改）。
- 模组 runner 的 `compute` = 本次 tick 内实际扫描/bake 的 `System.nanoTime` 包裹（含新集合分配）；空 tick=0。
- 每场景**先 warmup**（不计入 CSV），再记录正式 runs。每个正式 run 重建全新 runner/世界/map（Starbeam 重新建 map+engine），不复用上一 run 状态。

### 非 baseline 场景的 setup（不计入 compute，但计入总墙钟）

为了让 main tick 0 对每个定时 runner 都恰好是"调度/扫描 tick"，每个 runner 在正式 main 前跑若干**不计时** tick：

| runner | setup 内容（不计入 raw/summary） | main tick 0 的 global tick |
|---|---|---:|
| starbeam | init 建 `BinaryStarMap`（从位图 setBarrier）+ `new SealEngine`；setup 调 `rebuildIndexFromMap()` | 0 |
| gc5 | 跑 global 0..19：tick 0 做 baseline 全扫，其余空转 | 20（20%20==0，扫） |
| northstar | 从 global 0 跑到 baseline 轮完成（`onSealComplete`，设 C），再跑完 20-tick cooldown 至 `checkCooldown=1`；共 C+20 tick | C+20（新一轮 `beginSeal`） |
| adastra | 跑 global 0..99：tick 0 做 baseline 扫 | 100（100%100==0，扫） |
| beyondoxygen | 跑 global tick 0：`preTick(0)` bake 初始 dirty 的 baseline | 1 |
| naive | 跑 global tick 0：初始全量扫描 | 1 |

**baseline 场景**没有 setup：从 global 0 直接记录。Starbeam/GC5/AdAstra/beyond/naive 记录 1 tick（tick 0 做完整冷启动工作）；Northstar 从 global 0 的 `beginSeal` 开始，逐 tick 记录，直到首次 `onSealComplete`（`baselineDone`），所以它的 `main_ticks` 是 2–32 不等（如 box5=2、box10=9、box12=15、box16=32、box18=26、net4=23、shell200=22）——**baseline 的 total_ms 是整轮首次扫描之和**，与其他 runner 的单 tick 等价比较。

### 结算（settle）窗口

main 之后，若 runner 尚未"观测到最终世界状态"，继续跑**无编辑** tick 直到满足条件或达到上限 110 tick（记入 raw 的 `phase=settle`、`tick=T+k`；`global_tick` 连续）。`settled(lastEditTick)`：

| runner | 收敛条件 |
|---|---|
| starbeam | 永远 true（applyChanges 当 tick 生效）→ 0 settle ticks |
| gc5 | 最近一次扫描的 global tick ≥ 最后一次编辑的 tick（下一次 20 的倍数） |
| adastra | 最近一次 FloodFill 的 tick ≥ 最后一次编辑的 tick（下一次 100 的倍数） |
| northstar | 有一轮**开始 tick > lastEditTick** 的扫描完成且队列空（可能要先等进行中的轮完成 + 20 tick cooldown） |
| beyondoxygen | 一次 bake 发生在 lastEditTick 之后（即下一 tick 的 preTick） |
| naive | 最近扫描 tick ≥ lastEditTick（编辑当 tick 已重扫） |

`lastEditTick = -1` 表示场景无编辑。`sealed_main_end` 是 main 最后一 tick 的判定（周期性 runner 可能滞后/处于扫描中 → 可能为空），`sealed_end` 是 run 结束（含 settle）后的判定；`settle_ticks` 是实际追加的 tick 数，`converged` 表示是否在上限内收敛。`idle_1s` 中若 Northstar 在 main 20 tick 内未完成一轮，也会追加 1–2 个 settle tick 直到完成，因此其 `total_ms` 是一整轮成本。

### 指标定义（`summary.csv`）

- `compute_ms`：每 tick，`System.nanoTime()/1e6`，**6 位小数**（≥4 位有效小数；<1 ns 记 0）。`raw.csv` 每行。
- `main_total_ms` = main tick 的 compute 之和；`settle_total_ms` = settle tick 之和；`total_ms` = 二者之和。同一组合多次 run 的中位数在 `summary.md` 展示，`range` = total 的 min~max。
- `per_edit_main_ms` = main_total / edits_total；`per_edit_total_ms` = total / edits_total（**settle 里的追赶扫描也摊到 edits 上**；batch_same_class 的 beyond-oxygen 唯一一次 bake 在 settle，故其 per-edit 用 total 才非零；表中 `per_edit` 列 = `per_edit_total_ms`）。
- `main_mean_tick_ms`、`main_p50_tick_ms`、`main_p95_tick_ms`、`main_p99_tick_ms`、`main_max_tick_ms`：对 main ticks 的 compute 列表（**含 0**）做 nearest-rank 百分位；多 run 时各 run 的百分位再取中位数。`active_ticks` = main 中 compute>0 的 tick 数。
- `steady20_ms` = main_total / main_ticks × 20（main 窗口的 20-tick 等效成本；不含 settle；对 AdAstra 这个 20-tick 窗口只含 1 次扫描，不能当"每 20 tick 平均"）。
- `rounds`：starbeam = setup 之后的 `applyChanges` 实际调用次数 + rebuild 次数（baseline=1；same-class 批次不计，因为引擎未调用）；gc5/adastra/naive = 扫描次数；northstar = 完成的 `onSealComplete` 轮数；beyondoxygen = bake 次数。
- `sealed`：1/0/-1(空)。starbeam = 源点格是 A 且所在群 `!isOpen`（源点非 A 视为 0）；gc5 = 扫描结束时 queue 为空（`willSealSucceed`）；northstar = `!(queue 非空 || visited>cap)`（仅在完成轮后给出，进行中为空）；beyondoxygen = `hermetic`；naive = 访问集全部落在原始 interior 内；**adastra 恒 0**（无密封布尔）。
- `completed`：starbeam 恒 1；gc5 = queue 空（自然完成）；northstar = 最近一轮完成且队列空；adastra = BFS 自然耗尽 queue（未达 6000 上限）；beyondoxygen = bake 成功（hermetic）；naive 恒 1。
- `leak`：starbeam = !sealed；gc5/northstar/beyond/naive = !sealed；adastra 留空（不适用）。
- `a_cells`/`groups`：仅 starbeam（engine.aCount()/activeGroups()，每 tick 结束后的值）。其他 runner 留空；`cells_end` = 最近一次扫描的工作集大小（gc5 blocksToSeal、northstar visited、adastra filled、beyond newBlocks、naive visited、starbeam A 或本次改动 A 数）。
- `init_ms` = `Runner.init()` 墙钟（starbeam = `BinaryStarMap` 构建 + engine 构造；其他近 0）；`setup_ms` = `Runner.setup()` 墙钟（starbeam = 未计时的 baseline `rebuildIndexFromMap`；其他 = baseline 扫描 + 相位对齐合计）。
- `limit` = 体积上限（gc5 1024 / northstar 4096 / adastra 6000 / beyond 2048 / starbeam -1 / naive -1）。
- `note` = runner 最近一次工作摘要 + 场景说明（CSV 原始 note 未截断，MD 表截断 ~120 字符）。

`raw.csv` 列：`engine,geometry,scenario,param,phase,run,tick,global_tick,edits,compute_ms,sealed,completed,leak,a_cells,groups,cells,rounds,work,note`。`phase ∈ {main, settle}`；`tick` 是场景内局部编号（main 0..T-1，settle 从 T 起）；`global_tick` 是含 setup 的绝对 tick。`work` = `rebuildIndexFromMap / applyChanges / skip_same_class / scan / bake / beginSeal / updateSeal / idle / idle_cooldown / …`。

---

## 5. Runner 语义与保真移植（逐条）

来源版本：TeamGalacticraft/Galacticraft `b9f02c4`、Northstar-Redux `5c32a58`、Ad-Astra `45abf0e`、beyond-oxygen `8678f0f`；快照在 `%TEMP%\starbeam-outreach-research\`（只读参考；harness 不含/不复制模组源码，只实现算法）。所有模组都按整格 BARRIER/PASSABLE 替换逐面/体素形状判断。

### 5.1 `starbeam`（真实 Starbeam 1.0）

- `init`: `new BinaryStarMap(sx,sy,sz)` → `resetAllPassable()` → 对 `barrier0` 逐格 `setBarrier(x,y,z,true)` → `new SealEngine(map)`。
- `baseline`: tick 0 调 `rebuildIndexFromMap()`（计时）。
- 编辑：`applyChanges(List<EngineChange>)` 一个 tick 的整批一次调用（计时）。`sameClass` 批次：harness 先 diff，若没有任何 BARRIER/PASSABLE 分类变化，**完全不调用引擎**（compute=0、rounds=0、work=`skip_same_class`）。
- 判定（在计时之外）：`grp = engine.groupOf(pack(source))`；`grp<0` → sealed=0（源点 passable 但不是 star-closed，暴露于开放真空）；否则 `sealed = !engine.isOpen(grp)`。`a_cells=engine.aCount()`、`groups=engine.activeGroups()`。
- **不**把查询（`groupOf/isOpen/aCount/activeGroups`）、`verify()`、oracle、map 构建、engine 构造算入 compute；`init_ms/setup_ms` 单列。
- 语义注意：Starbeam 的 A = "passable 且沿 X/Y/Z 每轴两侧都能 hit 到 barrier" 的 star-closed 格，**不等同于**几何的 interior 标签。baseline 对所有 17 个几何 A 恰为 passable interior（dumbbell 1784/2 群）；但编辑后可能有 former skin 格变成 A（见 §7 的 net4 +A=14 例），也可能整列 interior 失去 A。`EngineChange` 的候选集只沿被编辑格的三轴射线收集，与本模型一致。
- 真实引擎对 ≥100k 的大群在 D≥24/根被删时走 `tryFastReconnect`（R0 连通性 + 换根 + 整群页级重定向；只有 R0 证明真分裂才走 `exactSplitGroup`），对小改动走 tree-cut/merge；本 harness 直接测真实代码路径，所以 shell* 的 remove 是 O(|G|) 级别（见 §0 与 raw tick note；拆解见 `results/root-deletion-analysis/ANALYSIS.md`）。

### 5.2 `gc5` — TeamGalacticraft GC5 `SealerManager.updateSealedBlocks`

来源 `SealerManager.java`（L64–149），单 sealer（一个 `SpaceToSeal`）。每 20 tick（`SEAL_CHECK_TIME=20`，`tick()` 里 `gameTime % 20 == 0`）对 sealer 做全量 FIFO BFS。

- sealer 位于 source 下方；`SpaceToSeal` 的队列初始 `sealer.getBlockPos().offset(0,1,0)` = **source**。
- 数据结构：`HashSet<Pos> blocksToSeal` + `ArrayDeque<Pos> floodFillQueue`；`Pos` 为不可变 `(x,y,z)`、缓存 `(y+z*31)*31+x` 哈希（对应 `BlockPos` 的 hash/equals 语义，不装箱坐标）。
- 循环：`pollFirst()`；`blocksToSeal.contains(pos)` → 跳过；世界为 barrier（整格模型下"完整碰撞且非 UNSEALABLE" / 非 SEALABLE）→ 跳过；否则加入 `blocksToSeal`，**无条件 six-neighbour `addLast`**（墙和重复格也入队，与原实现一致）；然后 `if (blocks.size() > sealers.size()*1024) break`。`sealers.size()=1` → 超过 **1024** 即停。`willSealSucceed() = floodFillQueue.isEmpty()`。
- 计时包含每轮新建的 `HashSet`/`ArrayDeque`/`Pos` 分配与所有 poll/add；不含能量/氧气/`isBlocked` 检查、`setSealed`、`setBreathable`/脏 section、网络。
- 记录：`sealed=completed=(queue 空)`；`cells=blocksToSeal.size()`（失败时 1025）；`limit=1024`。
- **未实现/近似**：只有 1 个 sealer → 未启用多 sealer 合并、`blocksToSeal.addAll(otherSpace)`、`#626` 的 `willAlreadySeal` 队列清空逻辑（因此 cap 恒 1024 而非 1024×N）；外部世界无限空气（除 barrier 外均可走）；整格 tag 模型（真实 `SEALABLE`/`UNSEALABLE`/collision shape 未建模）。

### 5.3 `northstar` — Northstar-Redux `ProgressiveBlockSealer`

来源 `ProgressiveBlockSealer.java` L65–240；默认配置 `ServerConfig`：`baseCheckBlocksPerTick=128`、`maxCheckedBlocksPerTick=4096`、`checkDelay=20`、`oxygenSealerBlocksPerRpm=16`，RPM=256 → `maximumSealed=4096`。`OxygenSealerBlockEntity.tick()` 每 tick 调 `sealer.processSeal(level, worldPosition, Direction.UP, getMaximumSealedBlocks())`。

- 数据结构（fastutil）：`Long2LongOpenHashMap visited`（`defaultReturnValue(Long.MIN_VALUE)=START_MARKER`，值=父指针）、`LongArrayFIFOQueue queue`、`LongArrayList leakPath/updatedBlocks`、`LongOpenHashSet sealedBlocks`。位置用 `Pos.pack`（BlockPos.asLong 布局：x(26)|z(26)|y(12)）。
- source = sealer 上方那格（origin=source.below(), originDirection=UP；`isFaceOccluded(source, DOWN)` 恒 false，因为 source 是 passable interior）。
- `processSeal` 忠实移植：若 `queue` 非空 → `updateSeal`；否则 `--checkCooldown <= 0` → `checkCooldown=20; beginSeal(...)`（**beginSeal 当 tick 只入队 source，不 dequeue；第一次 updateSeal 在下一 tick**）；否则空转。
- `updateSeal`：`maximumChecked = min(128 + extraCheckedPerTick(0), 4096)`；`while (!queue.isEmpty() && checked++ < maximumChecked && visited.size() <= maximumSealed)`：出队 parent，6 向：`visited.containsKey` 跳过；`isAirOccluded`（整格近似 = 邻格是 barrier）跳过；否则 `visited.put(packed,parent)`、`updatedBlocks` 记账、`queue.enqueue(packed)`、`lastChecked=packed`。**保留** L173 的 early-out：`if (!queue.isEmpty() && visited.size()+queue.size() < maximumSealed) return false(继续)`；否则 `onSealComplete`。
- `onSealComplete`：`hasLeak = !queue.isEmpty() || visited.size() > maximumSealed`；失败时沿父指针走 `leakPath`、`updatedBlocks.clear(); addAll(sealedBlocks); sealedBlocks.clear()`；成功时遍历旧 `sealedBlocks` 做差量、`sealedBlocks.clear(); addAll(visited.keySet())`；`queue.clear(); visited.clear()`。**这些簿记全部在计时区**（与源码一样）。`rounds` 记完成的轮数；`cells` = 最近一轮 `visited.size()`（进行中亦更新）。
- 判定：`sealed=!(hasLeak)`（仅当 `completedOnce && queue.isEmpty()`，否则 raw 留空）；`completed=(completedOnce && queue.isEmpty())`。
- **early-out 的实际影响（重要）**：box16 恰好 4096 格，baseline 在 `visited=4034` 时 `visited+queue ≥ 4096` → L173 判定"不继续"→ `onSealComplete` 看到 queue 非空 → `hasLeak=true`（completed=1, sealed=0, cells=4034）。这正是审计里标注的源码疑点，本移植原样保留并在 raw `note` 标 `[early-out: queue non-empty and visited+queue>=cap]`。box18/32/shell* 也因 cap/early-out 失败（cells=3392/3684 等）。box12（1728）正常 sealed。
- 实时读取：progressive scan 跨 tick 每次 probe 都读当前世界，所以 toggle_1 这种每 tick 翻转的工况会看到中间状态/泄漏；例如 box5 一轮在 tick 42 才结束，visited=3402（房间只有 125 格）→ leak。这是算法真实行为，不是 harness 注入脏数据。
- **未实现/近似**：单 sealer、单 SealingMode；无 LargeFan `SealerExtensionSource`（`extraCheckedVolume/extraCheckedPerTick=0`）；无 `SealerDebugVisualizer`（NOOP）；`isAirOccluded/isFaceOccluded` 用整格 barrier 代替逐面 shape/`SealableBlock`/`AIR_PASSES_THROUGH`；不收集 `sealedBlocks` 给氧气系统/不计算 passive drain；不模拟 contraption 局部坐标/TransformProvider。

### 5.4 `adastra` — Ad-Astra `FloodFill3D.run` / `OxygenDistributorBlockEntity.tickOxygen`

来源 `FloodFill3D.java` L55–84、`OxygenDistributorBlockEntity.java` L115–181；`MachineConfig` 默认 `maxDistributionBlocks=6000`、`distributionRefreshRate=100`。

- 每 100 tick（`time % 100 == 0`）：从 distributor 上方一格（= source）调用 `FloodFill3D.run(level, start, 6000, TEST_FULL_SEAL, retainOrder=true)`。
- 数据结构：`LongLinkedOpenHashSet positions = new LongLinkedOpenHashSet(6000)`、`LongArrayFIFOQueue queue = new LongArrayFIFOQueue(6000)`，初始 `queue.enqueue(pack(source))`。
- `while (!queue.isEmpty() && positions.size() < 6000)`：出队；`positions.contains` 跳过；`positions.add`；6 向：整格 passable → 入队（`TEST_FULL_SEAL` 的 air/可穿标签为 true，满碰撞为 false；我们不建模半砖/滑动门/partial shape）。到 6000 停止。
- 计时包含最后把 long 集合**装箱成 `LinkedHashSet<Pos>`**（源码 L77–80 在 run() 内），不含 `OxygenApi.setOxygen`、温度写入、`resetLastDistributedBlocks`、客户端同步。
- **判定**：没有 sealed 概念；`sealed` 恒 0。`completed = queue.isEmpty()`（自然耗尽，即 `<6000` 格全部可达）；`cells = positions.size()`（≤6000；成功时 = 可达格数）。外部无限空气，泄漏时冲到 6000 截断 → completed=0。
- **未实现/近似**：单 distributor、固定朝向 UP；整格形状；无 AirVortex/客户端 overlay/持久化。

### 5.5 `beyondoxygen` — beyond-oxygen `HermeticArea.bake`

来源 `HermeticArea.java` L123–215、`VentBlockEntity.tick()` L163–164（中心 vent 且 dirty → bake）；`LIMIT = max(2048, ventRange)` 取 **2048**。

- 状态：`dirty=true`（初始）；`blocks`、`boundaryBlocks` 为 `HashSet<Pos>` 字段；`hermetic=false`。**任何编辑**（包括 `sameClass` 的 PASSABLE→PASSABLE / BARRIER→BARRIER 重新定型）都 `dirty=true`（`onEdits` 里无条件）；`preTick(g)`：若 dirty 则 `bake(g)`；即 tick t 的编辑在 **tick t+1 的 preTick** 被 bake（看到的是 tick t 编辑后的世界）。baseline 在 tick 0 的 preTick 对初始 dirty bake。
- `bake` 忠实移植：`dirty=false`；`newBlocks/newBoundary = HashSet<Pos>`；`centerVent=source`；`blocks.add(centerVent)`；`ArrayDeque<AirBlockData> queue`，`AirBlockData` 存 `(x,y,z,sourceDir)`（`sourceDir = opposite(进入方向)`；展开时 `if (current.sourceDir==dir) continue` 跳过回头路）。
- 初始 6 邻：`hermeticCheck = (dir != ventFacing=UP) && world.isBarrier(neighbor)`（UP 面永不视作 hermetic，与源码 ventFacing 逻辑一致）；`!hermeticCheck` → `newBlocks.add; queue.add(new AirBlockData(..., opposite(dir)))`；否则 `newBoundary.add`。
- 循环：`while(!queue.isEmpty()) { if (newBlocks.size() >= 2048) { fail; clear; return false; } current=poll; for 6 dirs: if sourceDir skip; if newBlocks.contains skip; hermeticWall = barrier(neighbor); canFlow = !hermeticWall (整格模型; isVent=false，无其他 vent); if canFlow → add+enqueue; else if hermeticWall → newBoundary.add }`。
- 成功（queue 空）：`blocks.clear(); blocks.addAll(newBlocks); boundaryBlocks.clear(); addAll(newBoundary); hermetic=true`。失败（`newBlocks.size()>=2048` 在 poll 顶部检查）：`blocks.clear(); boundaryBlocks.clear(); hermetic=false; return false`。
- `cells = newBlocks.size()`（**不含中心 vent**：与源码一致——初始邻居都跳过朝向 vent 的回边，中心 vent 虽在 `blocks` 里但不会进入 `newBlocks`；因此 box10 成功 cells=999、box12=1727、dumbbell=891）。`sealed=completed=hermetic`；`leak=!hermetic`；`limit=2048`。
- 计时包含所有集合/队列/AirBlockData 分配、newBlocks/newBoundary 构建、结尾 set 复制；不含 `recalcBounds/recalcTemperatureRegulator/indexArea/syncToClients/clearAndNotifyPlayers` 的后续动作。
- **未实现/近似**：单 area、单中心 vent，无多 vent 合并 (`mergeFrom`/`tiebreaker`)；`isHermetic/canFlowTrough` 用整格 barrier 代替逐面/VoxelShape；无 `dormant`、温度调节器、实体/水/客户端同步。

### 5.6 `naive` — 朴素全量洪水参照（自写，非模组）

- 固定数组：padded 网格 `(sx+2)*(sy+2)*(sz+2)`，1 格 border 墙；`byte[] blocked`（当前世界 barrier；`onEdits` 时同步更新，等价于方块状态缓存读取，不计时）、`byte[] zone`（1=原始 interior）、`boolean[] visited`（每次扫描 `Arrays.fill`，计入耗时）、`int[] queue`（容量 = padded 总格数）。6 邻探针为 `±1, ±strideZ, ±strideY`。
- 触发：初始/`setup` tick 0 一次；之后每个 `edits>0` 的 tick 从 source 重扫（**没有上限**）；无编辑的 tick 0 成本。`sameClass` 编辑也算"有变化"→重扫。
- 世界：与 Starbeam 同款 padded domain；**域边界视作墙**（否则无限外部空气下无上限洪水不会终止）。`sealed = 访问集中没有任何格落在原始 interior 之外`；若打开蒙皮洞，BFS 会进入洞格/PAD 环并探索到队列空，`leaked=true` → sealed=0；dumbbell 拆 plug 时访问仍全在 interior 内 → sealed=1（合群）。`limit=-1`，`completed=1`。
- 这个 bounded-domain 解释使 naive 在泄漏时的工作量 = interior + PAD 环（约 +1–13%）；README/结果需明确这是 naive 的近似，而不是"无限空气"。

---

## 6. Workloads（`Scenario.java`；导出 `workloads/workloads.json`）

- `baseline`：无编辑；见 §4。默认每几何每 engine：Starbeam/GC5/AdAstra/beyond/naive 1 tick，Northstar 到首次扫描结束。
- `idle_1s`：20 tick 无编辑；每 runner 已 setup 对齐。
- `toggle_1`：`topCenter` 一格；偶数 tick 拆（barrier=false）、奇数 tick 补（true）；**小几何 100 tick，大几何（`interiorCount ≥ 32768`：box32、shell64、shell128、shell200）20 tick**。每 tick 1 编辑，共 T 编辑。
- `rate_sweep`：`r ∈ {1,4,16,64}`，20 tick；每个 topSkin 格的状态数组初值 **true（baseline 都是 barrier）**；tick t 的第 j 个编辑：`index = (t*r + j) % topSkinCount`，`state[index] = !state[index]`，编辑到该格的新状态。因 `r ≤ topSkinCount`，同一 tick 内 r 个格互不相同；跨 tick 会循环访问同一格（被访问偶数次 = 恢复 barrier，奇数次 = 洞）。因此末态由奇偶决定，r 不同不可直接比较 sealed_end；`edits_total = 20*r`。`--params r=1,...` 可过滤。若 `r > topSkinCount` 该参数会生成 `SKIPPED` 并在 run 时跳过（不会发生在本矩阵）。
- `batch_wall`：`K ∈ {1,8,64,256}`；`K_eff = min(K, topSkinCount)`（note 记录 effective；`edits` 列显示实际每 tick 编辑数）。6 tick：循环 3 次，`tick 2c` 一次拆 topSkin[0..K_eff-1]，`tick 2c+1` 一次补回同一批。每 tick `K_eff` 编辑；总 `edits_total = 6*K_eff`。`K=256` 在 box10（topSkin 100）截断为 100；box16 恰 256；net4 256/504；dumbbell 256/275；shell* 不截断。
- `batch_same_class`：`K ∈ {64,1024}`，**单 tick 一批共 K 个编辑**：`ceil(K/2)` 个 interior 的 PASSABLE→另一 PASSABLE（target barrier=false，当前也是 passable） + `floor(K/2)` 个 barrier 的 BARRIER→另一 BARRIER（target=true）。选格：`passableInteriorCells` / `barrierCells` 按到 source 的距离²升序取前 N 个。`barrier` 位图完全不变；`Edit.sameClass=true`。K=1024 在 box10：512 passable（共 1000 可用）+ 512 barrier（共 600 可用）→ 可行。**为什么不各 K 个**：box10 只有 600 个 barrier 格、1000 个 passable 格，无法各取 1024；DESIGN 的 "K 个 interior 的…、K 个 BARRIER 的…" 按"一批总 K 个、两类混合"实现，并在 `workloads.json` 记录实际拆分（`effective_k`）。
- `dumbbell_plug`（仅 dumbbell）：40 tick，20 循环；偶数 tick 一次把 9 个 plug 全设 passable，奇数 tick 全设 barrier；每 tick 9 编辑（360 编辑）。
- `extreme` 子集：不是独立 scenario 名，而是 shell128/shell200 上的 baseline + idle_1s + toggle_1(20) + rate_sweep r=1,4 + batch_wall K=64,256 + batch_same_class K=64；`summary.md` §8 集中列。

执行矩阵（`preset=full`）：

| 几何 | 额外工况 |
|---|---|
| 全部 17 | baseline, idle_1s, toggle_1 |
| box10, box16, net4, dumbbell（core） | + rate_sweep r=1,4,16,64；batch_wall K=1,8,64,256；batch_same_class K=64,1024 |
| dumbbell | + dumbbell_plug |
| shell64 | + rate_sweep r=1,4；batch_wall K=64；batch_same_class K=64 |
| shell128, shell200（extreme） | + rate_sweep r=1,4；batch_wall K=64,256；batch_same_class K=64 |

`preset=quick`：全部 17 的 baseline/idle_1s/toggle_1；core 4 另加 rate_sweep r=1,64、batch_wall K=1,256、batch_same_class K=64；dumbbell 加 dumbbell_plug。`preset=baseline-only` 只跑 baseline。

默认 warmup / 正式 reps：

| 几何 | warmups | reps |
|---|---:|---|
| box5..box18, hall_x/y/z, sphere9, utube, net4, dumbbell | 2 | 3 |
| box32, shell64, shell128 | 1 | 2 |
| shell200 | 1 | baseline/idle_1s/toggle_1 = 2；其余 = 1 |

`--warmups N --reps N` 覆盖所有；`--geometries a,b`、`--scenarios baseline,toggle_1`、`--params r=1,K=64` 过滤。实际执行的组合与 runs 在 `matrix.csv`。

> 每个 warmup/formal run 都是"全新 runner + 全新世界/索引"（不是接着上一个 run 的状态），因此每个场景的 setup 成本（Starbeam rebuild、模组 baseline 扫描）每 run 都付一次，但不计入 compute。这也是为什么 `init_ms/setup_ms` 单列。

---

## 7. 校验（`validation.csv`；`--no-validation` 可关）

只有 `starbeam` engine 有校验（其他 runner 与 oracle 对拍的是语义结果，不是结构）。在正式 run 1 的指定 tick 之后（不计时）记录：

| stage | 触发 | 校验内容 |
|---|---|---|
| `baseline` | baseline 结束 | verify + engine oracle + 独立 oracle |
| `open` | toggle_1 main tick 0（拆后） | 同上（oracle 的 barrier 状态取自 `world.barrier`） |
| `open_batch` | rate_sweep / batch_wall main tick 0 | 同上 |
| `same_class_edit` | batch_same_class tick 0 | 确认跳过引擎后状态仍等于 baseline oracle |
| `plugs_removed` / `plugs_restored` | dumbbell_plug tick 0 / tick 1 | 合群（1 群 1793）与拆群（2 群 1784） |
| `main_end` | main+settle 结束 | 同上（restore/末态） |

每个校验行记录：`verify_ok`（`SealEngine.verify().ok`；`verify_ms`）、`engine_oracle_ok`（`Arrays.equals(engine.currentPartition(), engine.oraclePartition())` 且 verify ok）、`independent_ok`（我们独立 `Oracle.analyze`：A/groups/sealed 计数相等，且完整行时 canonical partition 逐元素相等）、`oracle_a/groups/sealed` vs `engine_a/groups/sealed`、`note`。

- 判定"full"：`geo.interiorCount ≤ 500_000`（即除 shell128/200 外的 15 个几何）；这些行跑 `verify()` + 两个 partition 对拍。`shell64`（238,328）也跑完整校验（verify ~0.4 s）。`box32` verify ~28 ms。
- `shell128/200`（2.0M / 7.76M）：**light validation** — 独立 oracle 的 A/groups/sealed 计数必须与 engine 相等（oracle 同样 O(domain) 重建 A + BFS）；不跑 `verify()` 与 partition（verify 会为每个成员建 `LongSet(memberCount*2)`，7.76M 格内存/时间很大）。`--verify-huge` 可在这些几何上强制 full；本次最终矩阵未启用（轻量校验覆盖了 6 个 stage/几何：baseline、open、open_batch×2、main_end×4、same_class_edit → 26 行）。
- **本次结果**：`validation.csv` 162 行，0 失败。`verify()` 136/136（完整行）；`engine_oracle_ok` 136/136；`independent_ok` 162/162。按 stage：baseline 17/17（15 full）、open 17/17（15 full）、main_end 72/72（60 full）、open_batch 43/43（35 full）、same_class_edit 11/11（9 full）、plugs_removed 1/1、plugs_restored 1/1。
- 独立几何校验：`geometries/geometries.json` 的 `all_validated=true`。
- 校验揭示的语义点（不是失败）：(1) net4 拆 256 个顶面 skin 后，A 从 2808 变为 1456（5 群），其中 **+14 个 former skin 格**变成 A（如 `(12,8,6)`；独立 oracle 与 engine 完全一致）。Starbeam 的 A 不是"几何 interior"的标签，而是 star-closure 结果；(2) `batch_same_class` 后 engine 未调用且状态等于 baseline；(3) shell* 轻量行的 A/群/sealed 在每个阶段都与独立 oracle 逐项相等；(4) dumbbell_plug 的每 tick `a_cells/groups` 在 raw 中可见 2→1→2 循环（tick 0: A=1793/1；tick 1: A=1784/2）。

---

## 8. shell200 大批量 add 探针（与实机发现对照）

实机（Paper）benchmark 报告：把 200³ shell 作为**一次 237,608 格 barrier 通知批**加入时，2G 堆 OOM（~23 s，`LongList.<init>` ← `addA`），4G 需 ~25.3 s。为在纯 Java 中对照，`bench.Shell200BatchProbe` 复刻 `scripts/Shell200Probe.java` 的布局（224×320×224 domain、200³ 外壁含棱角 237,608 格）：

| 探针（本次独立 JVM，默认 G1） | 结果 | 日志 |
|---|---|---|
| `-Xmx2g batch` | **成功**：11,735 ms，toggles=237,608，A=7,762,392，groups=1，verify OK，fallback=false，heapUsed ~150 MB | `results/kernel/probes/shell200_batch_probe_2g.log` |
| `-Xmx4g batch` | 11,761 ms，同上 | `results/kernel/probes/shell200_batch_probe_4g.log` |
| `-Xmx4g baseline` | `new SealEngine + rebuildIndexFromMap` 813 ms，A=7,762,392，verify OK，heapUsed ~186 MB | `results/kernel/probes/shell200_baseline_probe_4g.log` |

结论：**本次独立进程未复现 2G OOM**；OOM 取决于进程当时已有堆占用/GC 状态（实机服进程 + 事件/世界对象），而非该 batch 必然要求 >2G 存活堆。4G 下 11.8 s 与实机 25.3 s 的差异包含实机 `applyChanges` 以外的世界/事件开销与机器共租。本 harness 矩阵用 `-Xmx4g`，没有 OOM/超时；矩阵里没有 237,608 一次加 barrier 的工况，最大是 shell200 `batch_wall K=256`：256 个 barrier 恢复 → 50,688 个 A 格，实测 remove ~152–155 ms、restore ~20–24 ms（6 tick 共 ~527 ms）。

复跑探针（默认 G1，不用 SerialGC，以贴近实机）：

```powershell
java -Xmx2g -cp "harness\out;..\starbeam\starbeam-core\target\starbeam-core-1.0.jar;..\starbeam\starbeam-engine\target\starbeam-engine-1.0.jar;harness\lib\fastutil-8.5.9.jar" bench.Shell200BatchProbe batch
java -Xmx4g -cp "harness\out;..\starbeam\starbeam-core\target\starbeam-core-1.0.jar;..\starbeam\starbeam-engine\target\starbeam-engine-1.0.jar;harness\lib\fastutil-8.5.9.jar" bench.Shell200BatchProbe baseline
```

---

## 9. 结果入口与关键结论（摘自 `results/kernel/summary.md` §0）

- `results/kernel/summary.md` 的 §0 有完整的人工核对版关键观察（含逐项数字与解释）；§1–§9 是自动表；§10 校验自动摘要。
- 核心事实（本次 2026-12-20 运行）：小房间（box10/16、net4、dumbbell）上 naive/GC5/Northstar/AdAstra 的受限/全量 BFS 比 Starbeam 的常驻索引更便宜（toggle_1：box10 gc5 0.78 / naive 0.62 / starbeam 2.67 ms）；Starbeam 的冷启动重建也明显慢于 naive（shell200 747 vs 162 ms）。只有在最大规模（shell200）上 Starbeam 才比 naive 快：toggle_1 1,413 vs 3,362 ms（2.4×），rate_sweep r=1 3,044 vs 3,335、r=4 3,362 vs 3,891，batch_wall K=64 451 vs 1,043、K=256 527 vs 979 ms；而 shell64/shell128 上 naive 仍更快（toggle_1 15.9 vs 63.3 / 326.7 vs 391.0）。大群开洞的 remove 成本是 O(|G|) 的约 136 ms/次（shell200），补洞/补块仅 0.2–24 ms。各模组受各自 cap 限制，在 >4096/2048/1024/6000 格的房间上失败或截断；GC5/Northstar/AdAstra/beyond 对 dumbbell 只跟踪源点一侧 892 格。同分类批量编辑时 Starbeam 恰为 0，beyond 重烤、naive 全扫。
- 完整 CSV：`raw.csv`（62,962 行）、`summary.csv`（1,722 行 = 正式 runs）、`validation.csv`（162 行）、`matrix.csv`（636 组合）。

---

## 10. 已知限制 / 诚实边界（汇总）

1. **不是端到端**：无 Bukkit/Forge/Fabric 事件、世界/区块读、调度线程、网络同步、渲染、存档；模组只测核心循环（GC5 的 `setBreathable`/脏位图、AdAstra 的逐格 setOxygen/温度、beyond 的边界/温度/同步、Northstar 的氧气消费/温度双扫/多 sealer 重复扫描均未计）。实际模组只会比这里更贵。
2. **整格近似**：所有模组把逐面/`VoxelShape`/碰撞形状简化为 BARRIER/PASSABLE；对 Northstar/AdAstra/beyond 的逐面判断偏有利。GC5 本来就是块级 tag，最接近。
3. **单 sealer / 单 vent / 单 distributor / 单 area**：多 sealer 的空间合并（GC5 1024×N、`#626`）、Northstar 多 sealer 各自扫描、AdAstra 多 distributor、beyond 多 vent 合并均未实现；beyond 的 `extraVolume` 等扩展未建模。
4. **naive 的有界世界**：无上限洪水在无限外部空气下不终止，故限制在 Starbeam 同款 padded domain（域边界=墙）；泄漏时多淹 PAD 环；与模组的"无限外部空气"不同（后者由 cap 截断）。
5. **JVM 规则改变常数因子**：`-Xmx4g -XX:+UseSerialGC` + 每 run 间 `System.gc()`（计时外）。G1 默认下 shell200 baseline 会到 2.5–3.8 s（humongous GC），与本表不同；任何跨基准对比都要用相同规则。机器共租 + 小几何亚毫秒噪声；看 range/样本数，不要对 <5–10% 的差异下结论。
6. **样本数**：小几何 W=2/R=3；box32/shell64/shell128 W=1/R=2；shell200 baseline/idle/toggle W=1/R=2，其余 W=1/R=1（只有 1 个正式样本）。重复运行会因 JIT/GC/共租产生波动（见 summary.csv 每次 run）。
7. **rate_sweep / batch_same_class 的定义**：见 §6；如果按不同解释（如"每 tick 拆 r 个再补 r 个"或"K 个 passable + K 个 barrier"）数字会不同，但 `workloads.json` + `raw.csv` 可逐 tick 复核我们的精确定义。
8. **Starbeam A 语义**：A 是 star-closure 的 passable 格集合，不是几何 interior 标签；baseline 相等，编辑后可能新增 former skin 格（net4 +14）或整列失 A。引擎的 `isOpen/isA` 按 A 定义工作；oracle 对拍的是同一数学定义，因此通过不表示"几何上仍密封"之外的额外承诺。`isOpen` 查询按 DESIGN 不计入 compute（它可能是大群 O(|G|) 的扫描）；报告只把它当查询/判定。
9. **验证范围**：`verify()` + partition 对拍只对 15 个非 huge 几何 + shell64；shell128/200 只做独立 oracle 的 A/groups/sealed 计数（26 行 light），未跑 `verify()`/partition；`--verify-huge` 可强制但本次未跑（时间/内存）。未做随机 fuzz workload；rate_sweep 的末态与 batch_wall 的中间态通过独立 oracle 逐阶段对拍（`open_batch`/`main_end`）。
10. **shell200 大批量**：独立 2G 探针本次成功（11.7 s），未复现实机 2G OOM；实机 OOM 依赖进程堆状态，已如实记录两处结果与日志。harness 没有做 237,608 一次 add 的矩阵工况（只有 batch_wall K=256 → 50,688 A）；`Shell200BatchProbe` 单独覆盖它。
11. **机器/日期**：2026-12-20，同一台机器（16 逻辑 CPU，Zulu 21.0.4，Windows）；单次运行，不是第三方认证；其他 agent 的实机服/探针同时运行（共租）。

---

## 11. 本次重跑/修改指引

- 新增 runner：实现 `Runner` 并在 `Main.createRunner` 注册、`Main.ENGINES` 加名；`run.ps1 -Engines` 传入。
- 新增几何：在 `Geometry.all()` 的 catalogue 加 builder；`Oracle.validateGeometry` 会自动校验并在 export 时写入 JSON；`Summary` 顺序从 `Geometry.all()` 读取。
- 新增工况：在 `Scenario.forGeometry` 加；`Scenario.describe` 自动写 `workloads.json`；`Summary.SCENARIO_ORDER` 与相应 md 表需要加。
- 只重算表：`java -cp ... bench.Main --mode merge --parts-dir results\kernel\parts`（不会重跑 bench；会覆盖 `raw.csv/summary.csv/validation.csv/matrix.csv/summary.md`）。
- 只重跑某几何某场景：`--geometries box10 --scenarios toggle_1 --warmups 1 --reps 3 --out ...`；若只要更新部分结果，注意 parts 是整 engine 覆盖写（`--out` 指向临时文件再手工合并更安全）。
- 导出几何/工况元数据：`java -cp ... bench.Main --mode export-geometries`（需要 `-Xmx2g`；会构建 17 个几何并跑独立 oracle，约几秒）。

---

## 12. Round 2：relaxed / minimal caps 与 cadence（`results/kernel-raised/`，不改 `results/kernel/`）

第二轮为回答“把模组继续阈值提高后能否完成 + 触发频率/正常 1 分钟成本”而增加。数据全部在 `results/kernel-raised/`（`raw.csv`、`summary.csv`、`validation.csv`、`matrix.csv`、`skipped.csv`、`summary.md`、`KEY_FINDINGS.md`、`cadence.csv`、`cadence_ticks.csv`、`cpu_model_inputs.csv`、`edit_cost_decomposition.csv`、`mincap/`）。

### 12.1 三种 cap 模式（`--caps default|relaxed|minimal`，`Caps.java`）

- `default`：原玩法值（GC5 1024 / Northstar 4096 / AdAstra 6000 / beyond 2048）——`results/kernel` 的口径。
- `relaxed`：四个模组 runner 统一 **8,000,000**（覆盖 shell200 的 N=7,762,392）；**Northstar 仍 128 dequeued cells/tick、max 4096 checks/tick、checkDelay=20**（只把 `maximumSealed` 提高到 8M，不加速 per-tick 预算）；Starbeam/naive 不变。`run-raised.ps1` 的默认矩阵用这个。
- `minimal`：每个 geometry：`cap = max(default, N + 4096)`，`N = geometry.interiorCount`（含 plug）。GC5/Northstar/beyond/AdAstra 同规则；box16 Northstar 4096→8192、box10 GC5 1024→5096、shell200→7,766,488（接近 8M；大几何仍必须这么大）。用于“刚好够对比”，避免 uniform 8M 的 **AdAstra 预分配扭曲**（AdAstra 用 cap 预分配 fastutil 集合/队列：uniform 8M 下 box10 baseline ~101–119 ms，minimal 6000 下 ~1.2 ms；见 `mincap/README.md`）。

### 12.2 第二轮实际执行与可行性规则（`Main.runEngine` 内）

- raised 矩阵几何：`box5,box10,box16,box18,box32,net4,dumbbell,shell64,shell128,shell200`；场景：`baseline`、`idle_1s`、`toggle_1`（大几何 20 tick）、`batch_wall K=256`、`batch_same_class K=64`、`dumbbell_plug`（仅 dumbbell）；rate_sweep 本轮未跑（可选，原 `results/kernel` 有默认 cap 的 r 扫描）。preset=`raised`（`Scenario.forGeometry`），warmup=1、baseline 2 formal reps、其他 1；`--warmups/--reps` 可覆盖。
- **泄漏 = 8M 外部洪水**：模组把房间外当无限空气；默认 cap 下开一个顶面洞只淹到旧 cap 就失败，relaxed 后会一直淹到 8,000,000 格。实测一次泄漏扫描/烘焙 ≈ 一次完整大通过：GC5 35.6–71.4 s、AdAstra 20.8–45.9 s、beyond 29.4–72.5 s；Northstar 一轮泄漏 ~60k tick（~3.6 s+harness），且 settle 需两轮、每 run 约 12 万行 raw。因此在 raised 矩阵中：**GC5/Northstar/AdAstra/beyond 的 `toggle_1` 与 `batch_wall` 全部跳过**（`skipped.csv` 逐条记录）；**shell200 的模组非 baseline 场景也跳过**（一次完整通过 20–72 s；Northstar 还需两轮 settle）；shell200 baseline 只跑一次（GC5/AdAstra/beyond：`W=0,R=1` 省掉 40–70 s 的 warmup；Northstar `W=1,R=1`）。**Starbeam 与 naive 跑完整 raised 场景集**（naive 的泄漏在其有界 padded domain 内，不爆）。shell128 的模组非 baseline 可行场景为 W=1,R=1（baseline R=2）。
- 结果：274 次正式 run（starbeam 61、naive 61、其余各 38）、218 组合、153,118 行 raw、`skipped.csv` 91 行；全部 run `completed=1`，除 AdAstra（无密封布尔）外全部 `sealed=1`；Starbeam 校验 73 行 0 失败（verify 59/59、独立 oracle 73/73）。
- **噪声告警**：raised 矩阵运行时同机有其他负载，绝对毫秒比 17:24 原矩阵/18:38 独立探针慢约 2–4×（Starbeam box10 baseline 0.45→6.71 ms，shell200 747→3135 ms；GC5 shell200 单扫 60.5 s→71.4 s→minimal 35.6 s）。不要拿 raised 绝对值与原 `results/kernel` 直接横比；CPU/min 单次成本用 `mincap` 表并留不确定度。

### 12.3 cadence 探针（`CadenceProbe.java`，`--mode cadence`；`cadence.csv` + `cadence_ticks.csv`）

- 读 `workloads/normal-minute-ticks.txt`（真实玻璃房 1 分钟：1200 tick、60 个编辑 tick、每 tick 1 编辑；首 edit 387、末 1182）。`--caps relaxed`；几何 `box10,net4,box16,shell64`（shell200 未跑）；setup 不计时；单 JVM 按 engine 顺序、几何从小到大跑（后续几何 JIT 已热）。逐 tick 记录在 `cadence_ticks.csv`。
- **编辑格**：源点旁 interior 格 `(source.x+1, source.y, source.z)`，每次编辑在 PASSABLE↔BARRIER 间翻转。这样同样触发全部 runner 的完整工作（Starbeam applyChanges；GC5/AdAstra/naive 全扫；Northstar 新轮；beyond 下一 tick bake），但**不会向外部无限空气泄漏**，因此 60 tick 内 60 次编辑可行。**为什么不用 top-skin**：relaxed cap 下 top-skin 洞会让 GC5/AdAstra/beyond 每次扫描/烘焙冲到 8M（20–72 s），60 tick 窗口数十次泄漏 → 数十分钟不可行（见 12.2）；这是 relaxed cap 的重要代价，已写入 KEY_FINDINGS。cadence 测的是触发/时序与 1200 tick 内实测成本，不是分类翻转 per-edit 成本（后者用原 toggle_1 的 add/remove 分解 `edit_cost_decomposition.csv`）。
- 实测调用次数：Starbeam 60 applyChanges；GC5 60 扫描（每 20 tick：0..1180）；AdAstra 12 FloodFill（每 100 tick：0..1100）；beyond 60 bake（编辑 tick+1，延迟下一 tick）；naive 60 重扫（仅编辑 tick）；**Northstar 按轮**：box10 43 轮（round 9 tick + 20 cooldown → 29 tick 周期）、net4 29（23+20）、box16 23（33+20）；**shell64 在 1200 tick 内未完成一轮**（round_ticks≈1863 + 20 → 预计 ~0.64 轮/min；实测 in_progress=1、covered=158,910/238,328、queue=5,438、56.64 ms compute、1200/1200 tick 有 compute）。
- `cadence.csv` 列：`rounds`（=calls/min）、`work_ticks`、`total_compute_ms`、`per_round_ms`、`max_tick_ms`、`first_work_tick/last_work_tick`、`work_pattern`（`edit-ticks-only` / `every 20 ticks` / `edit-ticks+1 (deferred bake)` / `progressive`）、`work_tick_list`（≤80 时列出）、Northstar `round_ticks_median/min/max`、`northstar_in_progress`、`covered_cells_end`、`sealed_end/completed_end`、`note`。

### 12.4 运行方式

```powershell
# raised 矩阵 + cadence + insights + merge（写到 results/kernel-raised/，不碰 results/kernel/）
powershell -NoProfile -ExecutionPolicy Bypass -File harness\run-raised.ps1
# 只跑某个 engine / 只重算表
powershell -NoProfile -ExecutionPolicy Bypass -File harness\run-raised.ps1 -Engines starbeam,gc5 -SkipCadence -SkipInsights -SkipMerge
java -Xmx4g -cp "harness\out;..\starbeam\starbeam-core\target\starbeam-core-1.0.jar;..\starbeam\starbeam-engine\target\starbeam-engine-1.0.jar;harness\lib\fastutil-8.5.9.jar" bench.Main --mode merge --caps relaxed --out-dir results\kernel-raised --parts-dir results\kernel-raised\parts
# cadence 单独跑（全 engine，约 5 分钟；AdAstra relaxed 8M 预分配与 GC5/beyond shell64 全扫占大头）
java -Xmx4g -XX:+UseSerialGC -cp "..." bench.Main --mode cadence --caps relaxed --out-dir results\kernel-raised
# CPU/min 派生表（读 raised summary+cadence+原 results/kernel/raw.csv 只读）
java -Xmx2g -cp "..." bench.RaisedInsights results\kernel-raised
```
`run-raised.ps1` 的 `-Engines` 支持逗号分隔（脚本内已 split）。`--mode cadence` 亦可 `--engines`/`--geometries` 过滤。**minimal** baseline 单独见 `results/kernel-raised/mincap/README.md`（`--caps minimal --preset baseline-only --geometries box10,net4,box16,shell64,shell128,shell200`；小几何 warm W=1/R=2，大几何 W=0/R=1；Starbeam/naive 用原结果）。

### 12.5 第二轮新增/修改的源码

`Caps.java`（三模式；`configure(mode, geometry)`）、`CadenceProbe.java`、`RaisedInsights.java`（`cpu_model_inputs.csv`、`edit_cost_decomposition.csv`）、`run-raised.ps1`；`Gc5Runner`/`NorthstarRunner`/`AdAstraRunner`/`BeyondOxygenRunner` 的 cap 改为 `Caps.*()`（Northstar 只改 `maximumSealed`）；`Main.java` 新增 `--caps`、`--engines`、`--out-dir`、`--mode cadence`、preset `raised` 的 W/R 与泄漏/大几何跳过规则、`skipped_<engine>.csv`；`Scenario.forGeometry("raised")`；`Summary.merge` 支持 `--out-dir`/raised 自动生成 `summary.md`（含 cadence、cpu_model_inputs、校验摘要）。原 `--caps default` 行为与原 `results/kernel` 完全不变（默认 still `results/kernel`）。

**结论细节、minimal 表、CPU/min 公式与注意事项见 `results/kernel-raised/KEY_FINDINGS.md` 与 `results/kernel-raised/mincap/README.md`。**

---

## 13. Round 3：Starbeam 1.1 预备探测 — 16³ 页拓扑（`results/v1.1/`）

只读几何的纯统计，不实现 1.1 引擎、不跑模组/服务端。源码 `PageTopologyProbe.java`，脚本 `run-page-topology.ps1`（`powershell -NoProfile -ExecutionPolicy Bypass -File harness\run-page-topology.ps1`，约 11 s，输出到 `results/v1.1/`）。使用 `Geometry.all()` + `Oracle.computeA`（baseline A = passable interior；程序断言）；另加 4 个合成压力形状（`kind=synthetic`，非官方 17）：1×1 管道栅格、每页 9 根 3×3 管道、3×3 管道+header 平板、薄壁 3³ 微房间阵列。

- 统计：16³ 页分类（empty / full / single-partial / multi 2..8 / multi ≥9，单空腔=full+partial）、A 格占比、avg/max 局部组件数；页图（非空页为节点、跨页 A-A 邻接为边）与分量图（页内局部 A 分量为节点）；原始跨页 A-A 邻接边（x/y/z）；从源点出发的页级 flood vs 分量级 flood vs 真实 A 群；源群页数/页跨度。
- 输出：`results/v1.1/page_topology.csv`（21 行 × 52 列）、`results/v1.1/pages.csv`（3,352 页逐页：a_cells/local_components/page_type）、`results/v1.1/PAGE_TOPOLOGY.md`（简表 + 阈值判读）。
- 关键事实：官方 17 合计 3,152 页（3,137 非空：1,702 full + 1,434 single-partial + 1 multi_2_8 + 0 multi_ge9）；单空腔覆盖 **99.968% 页 / 99.994% A 格**；唯一例外是 dumbbell 的 1 个 2 分量页（611 格 = 其 A 的 34.25%）；max 局部组件数 = 2。页级/分量级节点压缩：shell200 2,197 vs 7,762,392（3,533×）；shell128 2,744×；shell64 1,907×。dumbbell 页级 flood 会多吞远端房间（3 页/1,784 格 vs 分量级 2 组件/892 格）。合成：每页 9 根 3×3 管道正好触发 ≥9 阈值（64/64 页复杂）；1×1 pitch4=16 分量/页；薄壁微房间=64 分量/页、页级 flood 错 64×；manifold 48/64 页 ≥9 但 448 节点分量图即可连通全部 91,344 格。
- 结论：8 分量阈值对官方 17 是宽松/不触发的（0 页 ≥9）；单空腔（含部分/边缘页）优化覆盖几乎全部；2..8 拓扑必须保留（dumbbell）。若目标内容含密集并行管道/小舱阵列，8 阈值会把这些常规页全判复杂，可考虑 16 或维护 9–16 分量图。小跨度跳过必须退化为逐格/群内 flood，否则 dumbbell/pipe/thinwall 都会错。