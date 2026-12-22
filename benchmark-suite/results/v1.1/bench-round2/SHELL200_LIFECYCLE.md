**简体中文** | [English](SHELL200_LIFECYCLE.en.md)

# Starbeam 1.1 — shell200 生命周期定向探针（`SHELL200_LIFECYCLE.md`）

> 2026-12-21 21:00–21:11 · 纯 Java 引擎探针 [`Shell200Lifecycle.java`](Shell200Lifecycle.java)，不启服务端/模组/存档。
> 数据：[`shell200_lifecycle.csv`](shell200_lifecycle.csv)（6 行汇总）、[`shell200_lifecycle_steps_create.csv`](shell200_lifecycle_steps_create.csv.gz)（235,224 步原始行）、[`shell200_lifecycle_steps_destroy.csv`](shell200_lifecycle_steps_destroy.csv.gz)（235,224 步原始行）；日志 `shell200-lifecycle-create.log` / `shell200-lifecycle-destroy.log`；生成脚本 `make-lifecycle.py`。
> 引擎：**最终 A+ 修复版 31E58568**（`bench-round2/lib/starbeam-engine-1.1-opt.jar`，SHA256 `2281190a…`；SealEngine.java `31E58568…CC91D206`；class `ef8cd0cd…`）。运行：Java 21，`-Xmx3G -XX:+UseSerialGC`，单 JVM，**机器空闲**（运行时无其它 java 进程，CPU load≈10%）。
> 这是对 README 性能栏 **“初始基线重建 → 初始创建”** 的定向补充；不改动既有 `round2_*` / `perf.csv` / `PERF.md`。

## 0. 形状与口径

- **shell200（官方 placement）**：208³ 域；region 2..201；空气 interior 3..200（198³ = **7,762,392** 格）；外壳 barrier = 6 个面、每面 198² 格，共 **235,224** 格（坐标恰有一个轴 ∈ {2,201}，另两轴 ∈ 3..200）；源点 (101,101,101)。与 `Round2Bench` 的 `shell200` 完全同口径（不是旧 V11Bench 的 1024³/base0 摆放）。
- **顺序**：`source_distance` = 按到源点 (101,101,101) 的平方距离升序、同距按 index 升序（复刻 `Geometry.orderedCells` / Round2Bench `shell_perblock_build`）；拆除为**逆序**。
- **计时**：`applyChanges` 调用前后 `System.nanoTime()` 的 **wall 时间**，逐块阶段每步一个样本；`total_ms` = 各步 wall 计时**求和**；`mean = total/n`；分位数为 nearest-rank（`ceil(q·n)−1`）。oracle、verify、isOpen/verdict、map 填充、基线 rebuild 都**不计入**这些时间，单独列出。
- **n 的含义**：一次性/整批阶段 `n` = 独立重复的 rep 数（每次全新 map/engine）；逐块阶段 `n` = 步数 235,224（每步一次 `applyChanges`，每个 `EngineChange` 只放/拆 1 格）。
- **`BatchResult.nanos`**：引擎内部计时；`batch_nanos_sum_ms` 为各步 `BatchResult.nanos` 之和（或整批单次值），与 wall 计时并列。`owner*` 为引擎 `BatchResult` 的 owner/reblock 计数器（纳秒/格数，拆/建阶段合计；不同阶段可能重叠，**不要把它们相加当作墙钟**）。
- **循环墙钟** `loop_wall_ms`：探针循环实际墙钟，包含每步 `aCount()`、CSV 拼写/刷新、checkpoint 打印等开销，**不是纯引擎时间**；仅用于说明 overhead。
- `SEALED`：`SealEngine.isOpen(groupId)==false` 且 `verdictCached==true`。`verifyOk`：`e.verify().ok`；`oracleMatch`：`Arrays.equals(currentPartition(), oraclePartition())`；`sizeMatch`：groupSizes 与期望（完整 [7762392] / 空 []）一致且 A 总数匹配。

## 1. 结果总表（关键数字）

| 生命周期阶段 | n | total ms | mean ms | min ms | p50 ms | p70 / p80 ms | p95 ms | p99 ms | max ms |
|---|---:|---:|---:|---:|---:|---:|---:|---:|---:|
| **一次性初始创建**（`rebuildIndexFromMap`，Round2 最终规范值） | 2 | 1,387.74 | 693.8705 | 662.4047 | 662.4047 | 725.3363 / 725.3363 | 725.3363 | 725.3363 | 725.3363 |
| 一次性初始创建（本次空闲复测） | 3 | 1,540.76 | 513.5859 | 497.7731 | 520.8804 | 522.1042 / 522.1042 | 522.1042 | 522.1042 | 522.1042 |
| **逐格初始创建**（全 PASSABLE → 逐格放壳；235,224 步） | 235224 | 5,590.00 | 0.0238 | 0.0007 | 0.0119 | 0.0356 / 0.0460 | 0.0720 | 0.1144 | 7.3858 |
| 整批初始创建（可选；全部 barrier 一批） | 2 | 36,452.49 | 18,226.2434 | 11,406.4329 | 11,406.4329 | 25,046.0538 / 25,046.0538 | 25,046.0538 | 25,046.0538 | 25,046.0538 |
| **整批拆除**（完整房间 → 一次拆全部 shell） | 3 | 64,200.54 | 21,400.1803 | 17,828.3102 | 22,135.6377 | 24,236.5931 / 24,236.5931 | 24,236.5931 | 24,236.5931 | 24,236.5931 |
| **逐格拆除**（完整房间 → 逆序逐块拆；235,224 步） | 235224 | 111,875.11 | 0.4756 | 0.0028 | 0.0280 | 0.5592 / 0.9004 | 1.9958 | 3.0795 | 21.5238 |

| 阶段 | 结束 A / 群数 | SEALED / isOpen | verify / oracle | 备注 |
|---|---|---|---|---|
| 一次性初始创建（canonical n=2） | 7,762,392 / 1 | 未测 isOpen（Round2 未记录） | verify=true, oracleMatch=true | p50 662.40 / 总 1,387.74 / p95 725.34；Round2 final 保留 |
| 一次性初始创建（confirm n=3） | 7,762,392 / 1 | isOpen=false → **SEALED** | verify=true (745.3 ms), oracleMatch=true (3,377.4 ms) | reps 520.88/497.77/522.10 ms；map_fill 另计 |
| 逐格初始创建 | 7,762,392 / 1 | isOpen=false → **SEALED** | verify=true (644.9 ms), oracleMatch=true (3,314.9 ms), sizeMatch=true | A/groups @25/50/75% = 778,159 / 2,252,889 / 4,171,825，始终 1 群 |
| 整批初始创建（n=2） | 7,762,392 / 1 | isOpen=false → **SEALED** | verify=true (2,658.7 ms), oracleMatch=true (8,558.8 ms) | 两 rep 11,406 / 25,046 ms（差异大）；不推荐作主口径 |
| 整批拆除（n=3） | **0 / 0** | n/a | verify=true (5.4 ms), oracleMatch=true (2.9 ms), sizeMatch=true | reps 17,828 / 22,136 / 24,237 ms；每 rep 的基线 build ~1.85–2.30 s 不计入 |
| 逐格拆除（n=235,224） | **0 / 0** | n/a | verify=true (0.54 ms), oracleMatch=true (0.18 ms), sizeMatch=true | 在 300 s cap 内**完成**；A/groups @25/50/75% = 4,171,825 / 2,252,889 / 778,159 |

## 2. 逐格初始创建（`perblock_create`）细节

- **n=235,224**；**`total_ms` = 5,590.00 ms**（235,224 个 per-step wall 计时之和）；**mean = 0.02377 ms/步 = 23.77 µs/步**。
- 分位：min **0.0007 ms**、p50 **0.0119 ms**、p70 0.0356、p80 0.0460、p95 **0.0720 ms**、p99 **0.1144 ms**、max **7.3858 ms**（首步 0.0691、末步 0.0668）。
- 与其它计时口径：engine `BatchResult.nanos` 合计 **5,545.42 ms**（比 wall 合计少 44.58 ms，即 per-call 计时包装开销）；探针循环墙钟 **6,851.87 ms**（含每步 `aCount()`、CSV 拼写/刷新等，约 +1,262 ms）；**纯引擎 applyChanges 请用 5,590.00 ms**。
- 计数器合计（235,224 步）：`addedA=7,762,392`、`removedA=0`、`splits=0`、`merges=117,018`、`floodRuns=0`、`pagesRebuilt=0`、`fallbackFloods=0`、`fastNegated=0`、`fastNegationMisses=0`。**没有任何 flood / split**——逐格放壳只走 A+ 出现/合并与 owner reblock。
- owner/reblock 计数器：`ownerPagesReblocked=592,687`、`ownerCellsReblocked=7,762,392`、`ownerBlockRelabels=117,018`、`ownerReblockNanos=1,161.55 ms`（占 5,590 ms 约 21%）；`ownerAdjacencyNanos=0`、`ownerFloodNanos=0`、`ownerWarmNanos=0`。
- 过程：25% 步 A=778,159（1 群）；50% A=2,252,889（1 群）；75% A=4,171,825（1 群）；100% A=7,762,392（1 群）。**A 在 25% 时已开始出现，不是最后一步才出现**；全程 1 群、无 split。
- 最终检查（不计入计时）：`verify()=true` 644.85 ms；`oraclePartition` 对比 `oracleMatch=true` 3,314.88 ms；`sizeMatch=true`；`isOpen=false` → **SEALED**；`verdictCached=true`；`isOpen` 调用耗时 260.13 ms（单独，不算入）。

## 3. 逐格拆除（`perblock_destroy`）细节

- **在 300 s cap 内完成 235,224/235,224 步**（实际约 117 s）。**`total_ms` = 111,875.11 ms**（per-step wall 之和）；**mean = 0.4756 ms/步 = 475.6 µs/步**。
- 分位：min **0.0028 ms**、p50 **0.0280 ms**、p70 0.5592、p80 0.9004、p95 **1.9958 ms**、p99 **3.0795 ms**、max **21.5238 ms**（首步 3.0304、末步 0.0267）。
- **分布是重尾/双峰**：多数步很便宜（p50 仅 28 µs），但 mean 被长尾拉到 0.476 ms；p95≈2 ms、p99≈3.1 ms、max 21.5 ms，并且 235,224 步中有 **115,285 次 flood**（splitAttempts=115,285，split/merge=0），flood 访问 **834,395,472 格**、660,169 页，pagesRebuilt=590,941，fallbackFloods=116；`fastNegated=1,733`、`fastNegationMisses=36`。**这正是“逐格拆壳”的代价：不是每步都贵，而是大量阴影列/页重算带来厚尾。**
- 与其它计时口径：engine `BatchResult.nanos` 合计 **111,601.37 ms**（wall 111,875.11 ms，差 273.7 ms）；探针循环墙钟 **116,960.00 ms**（含 CSV 拼写/`aCount` 等，+5,085 ms）；基线 map_fill 10.34 ms + 完整基线 build 约 2 s 另计。
- owner/reblock 合计：`ownerPagesReblocked=590,954`、`ownerCellsReblocked=1,039,964,456`、`ownerBlockRelabels=0`、`ownerReblockNanos=40,500.19 ms`、`ownerAdjacencyNanos=22,326.86 ms`、`ownerFloodNanos=61,043.80 ms`、`ownerWarmNanos=26,996.85 ms`（分阶段计时合计 > wall，阶段可能嵌套/重叠；仅列原始计数，不相加当墙钟）。
- 过程：已拆 25% → A=4,171,825（1 群）；50% → 2,252,889（1 群）；75% → 778,159（1 群）；100% → **A=0 / groups=0**（全程 1 群到 0，无 split/merge）。
- 最终检查：`verify()=true` 0.54 ms；`oracleMatch=true` 0.18 ms；`sizeMatch=true`。

## 4. 整批拆除（`batch_destroy`，n=3）细节

- 每次：全新完整房间（235,224 barrier；map_fill + rebuildIndexFromMap 约 1.85–2.30 s，**不计入**）→ 单次 `applyChanges` 传全部 235,224 个 `EngineChange.passable`。
- reps：**17,828.31 / 22,135.64 / 24,236.59 ms** → n=3, **total 64,200.54 ms, mean 21,400.18, p50 22,135.64, p95 24,236.59, min 17,828.31, max 24,236.59**。
- `BatchResult.nanos` 合计 64,200.47 ms（与 wall 合计几乎相同，差 0.07 ms）。
- 计数器（每 rep）：`removedA=7,762,392`、`addedA=0`、`splits=0`、`floodRuns=0`、`pagesRebuilt=0`、`fallbackFloods=0`；`ownerPagesReblocked=2,197`、`ownerCellsReblocked=0`、`ownerReblockNanos=0.733 ms`。
- 结果：**A=0 / groups=0**；`verify=true`（5.38 ms）、`oracleMatch=true`（2.94 ms）、`sizeMatch=true`。
- 对比：**整批拆除（17.8–24.2 s）明显快于逐格拆除（111.9 s，约 5×）**，但仍远慢于一次性初始创建（0.52–0.66 s）——拆完整外壳本身就是高成本操作（A− 阴影列/重算），且三次 rep 有 ~36% 的波动（17.8→24.2 s）。

## 5. 一次性初始创建（`rebuildIndexFromMap`）与整批初始创建

- **canonical（Round2 最终，n=2，保留）**：`p50 662.40 ms`、`mean 693.87`、`min 662.40`、`max 725.34`、`total 1,387.74 ms`、`p95 725.34`；A=7,762,392/1；verify/oracle=true。来自 `round2_new_percentiles.csv` 的 `baseline_build/shell200`（Round2 final run，tag `new-aplusfix-31e58568`）。
- **本次空闲确认（n=3）**：reps **520.88 / 497.77 / 522.10 ms** → p50 **520.88 ms**、mean 513.59、total **1,540.76 ms**、min 497.77、max 522.10；与 canonical 的 662.40 差约 20–25%（canonical 是当时与 twolevel 基准同机的轮次；本次机器空闲）。**README/旧报告继续保留 canonical 662.40/1,387.74 作规范值即可；空闲复测说明其可低至 ~0.50–0.52 s。**
- **整批初始创建（可选，n=2）**：11,406.43 / 25,046.05 ms → total 36,452.49、mean 18,226.24、p50 11,406.43、min 11,406.43、max 25,046.05；A=7,762,392/1、SEALED、verify/oracle=true。比逐格（5,590 ms）慢 2–4.5×，且两 rep 差 2.2×，**不推荐**。

## 6. 怎么读 / README 建议

- 初始创建首选 **一次性 `rebuildIndexFromMap`**：canonical p50 **662.40 ms** / 总 1,387.74 ms（n=2；空闲复测 ~520.9 ms）。逐格初始创建（每步 1 格 barrier，235,224 步）**纯 applyChanges 合计 5,590.00 ms**（mean 23.77 µs/步，p50 0.0119 ms，p95 0.0720，p99 0.1144，max 7.39 ms）——比一次性重建慢约 8–11×，但它衡量的是“玩家逐格搭建”的引擎步进成本。整批放全部 barrier 反而 **11.4–25.0 s**（不可取）。
- 拆除：整批一次拆 **17.8–24.2 s**（n=3，p50 22.14 s）；逐格逆序拆 **111.9 s**（n=235,224，mean 0.476 ms/步，p50 0.028 ms，p95 2.00 ms，p99 3.08 ms，max 21.52 ms）——两者都远慢于初始创建；逐格拆的 p50 具有误导性（大多数步便宜，但 115,285 次 flood / 8.34 亿格访问 / 59 万页重算把 mean/尾拉高）。
- 计数/校验：逐格创建和逐格拆除最终都 **verify=true、oracleMatch=true、sizeMatch=true**；完整态 **SEALED (isOpen=false, verdictCached=true)**；拆除完成态 A=0/groups=0。

## 7. 限制 / 诚实说明

- 这是**纯引擎**探针：不含服务端 tick、插件 coalescing、网络、多线程争用、存档序列化；`owner*` 为引擎内部计数。
- 一次性/整批阶段 n 较小：canonical n=2、confirm n=3、整批创建 n=2、整批拆除 n=3；整批创建/拆除的 rep 间波动大（2.2× / 1.36×），分位数只作量级参考。逐格阶段 n=235,224（样本充足），但每个阶段只跑了 1 次（run 内全部步）；首步/早期受 JIT/页拓扑构建影响，已在 warmup 中预热（warmup 不计入数据）。
- `total_ms`（逐格）= 各步 wall 计时之和；`loop_wall_ms` 含探针 CSV/计数开销；`BatchResult.nanos` 是引擎内部计时；三者都列出，引用时请注明口径（README 用 `total_ms` / per-step wall 即可）。
- 本次运行：create 阶段 21:00–21:02（109.9 s 含 warmup 43.9 s）；destroy 阶段 21:04–21:08（214.3 s 含 warmup 24.6 s；逐格拆 117 s 实际）。destroy 运行期间机器无其它重任务；但 batch restore/destroy 与逐格阶段之间仍有 JIT/GC 波动，已如实给出 reps。
- 几何是 Round2Bench 的 **208³ 官方 placement**；不是旧 V11Bench 的 1024³/base0；不与旧 `perf.csv` 直接相减。

## 8. 复跑

```powershell
$b = 'results\v1.1\bench-round2'  # 在 benchmark-suite 目录下运行；先编译
javac -encoding UTF-8 -cp 'results\v1.1\bench\lib\starbeam-engine-1.1-final.jar;results\v1.1\bench\lib\starbeam-core-1.1-final.jar' -d "$b\out" "$b\Shell200Lifecycle.java"
java -Xmx3G -XX:+UseSerialGC -Dround2.tag=shell200-lifecycle -Dround2.engine=opt-aplusfix-31e58568 -cp "$b\out;$b\lib\starbeam-engine-1.1-opt.jar;$b\lib\starbeam-core-1.1-opt.jar" dev.starbeam.engine.Shell200Lifecycle --mode create --reps-rebuild 3 --reps-batch-create 2 --outdir "$b"
java ... Shell200Lifecycle --mode destroy --reps-batch-destroy 3 --destroy-cap-seconds 300 --outdir "$b\scratch\destroy_run"
python "$b\make-lifecycle.py"
```
详见 `Shell200Lifecycle.java` 的 `--mode create|destroy|check|all` 与 `--destroy-cap-seconds`。

