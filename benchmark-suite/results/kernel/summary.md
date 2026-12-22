# Kernel benchmark — 自动生成汇总表（Starbeam vs 太空/氧气模组保真纯 Java 移植）

> 由 `bench.Main --mode merge` 从 `results/kernel/summary.csv` 自动生成；原始每 tick 数据在 `results/kernel/raw.csv`，逐次校验在 `results/kernel/validation.csv`，执行矩阵在 `results/kernel/matrix.csv`，精简版结论在 `results/kernel/KEY_FINDINGS.md`。  
> 生成时间：2026-12-20 17:41:14；Java 21.0.4（Azul Systems, Inc.），OS Windows 11 amd64，逻辑 CPU 16，merge JVM maxHeap 4096 MB（benchmark JVM 为 -Xmx4g）。  
> **口径**：这是纯 Java 算法核基准（同一进程内、同一几何位图、同一操作序列），**不是**模组 jar 的实机端到端成本；所有模组都以整格 BARRIER/PASSABLE 近似逐面/体素形状，因此对逐面模组是**偏有利**的简化。时间单位 ms。  
> **JVM 规则**：每个 runner 一个独立 JVM：`-Xmx4g -XX:+UseSerialGC`；每次 run 结束后在计时区外 `System.gc()`（`--gc-between-runs` 默认开）。不这样做的 shell200 baseline 会因 G1 humongous `long[]` 分配/GC 从 ~0.7–1.0 s 膨胀到 2.5–3.0 s（见 README 的 GC 说明）。  
> **共租噪声**：本次运行时同机还有实机服务器/其他探针进程，单线程大重建对小几何外的噪声敏感；小几何采样 3 次、大几何 1–2 次，表的 `range` 给出离散度；请把 <0.01 ms 的差异视为噪声。

## 0. 关键观察与诚实边界（人工归纳；数字均为本次运行的中位 total_ms，详见各表）

**跑了什么。** 6 个 runner（starbeam / gc5 / northstar / adastra / beyondoxygen / naive）× 17 个几何 × 636 个 (engine,geometry,scenario,param) 组合，共 1,722 次正式 run、62,962 行每 tick 原始记录（另有 warmup 与校验不计入）。全 runner 的 baseline/idle_1s/toggle_1 覆盖全部 17 个几何；box10/box16/net4/dumbbell 跑全量 rate_sweep r∈{1,4,16,64}、batch_wall K∈{1,8,64,256}、batch_same_class K∈{64,1024}；shell64 与 shell128/200 跑有限子集（extreme 表）；dumbbell_plug 仅 dumbbell。

**冷启动（baseline）。** naive 固定数组洪水在所有 17 个几何上都是最便宜的：box10 0.039、box16 0.022、net4 0.020、box32 0.104、shell64 0.804、shell128 16.95、shell200 162.0 ms。Starbeam 的 `rebuildIndexFromMap` 明显更贵：box5 0.41、box10 0.45、box16 1.73、box18 0.76、box32 2.97、net4 1.67、shell64 64.1、shell128 168.1、shell200 747.3 ms（约为 naive 的 4.6–12 倍）；它建的是全局群/树索引（A=全部 interior，含 7,762,392 格），不是只做一次可达性遍历。GC5 0.046–0.25 ms、Northstar 0.20–0.52 ms、AdAstra 0.057–0.84 ms、beyond-oxygen 0.051–1.0 ms 的“低基线”是因为它们在 1024/4096/6000/2048 上限处被截断（失败的扫描也算时间，只是工作量被 cap 住），并不代表能处理同样体积。

**谁能真正封住（baseline sealed/completed）。**
- Starbeam：17/17 全部 sealed（包括 shell200 7,762,392 格；每轴域 ≤1024，无体积 cap）。
- GC5（单 sealer，cap 1024）：sealed 仅在 box5/box8/box10/utube/dumbbell（cube ≤1024；dumbbell 只覆盖源点一侧 892 格）；box12 起失败（blocks=1025 → queue 非空）。
- Northstar（RPM=256 cap 4096）：baseline sealed 于 box5/8/10/12、hall_x/y/z、sphere9、utube、net4、dumbbell；**box16（恰好 4096 格）也失败**：`visited=4034` 时 `visited+queue≥4096` 触发 L173 的 early-out，队列尚未清空 → `hasLeak=true`（源码疑点被本移植复现）。box18/32/shell* 失败。
- Ad Astra（limit 6000）：`completed=1`（BFS 自然耗尽）于 box5/8/10/12/16/18、hall_x/y/z、sphere9、utube、net4、dumbbell；box32 起在 6000 处截断 `completed=0`。它没有密封布尔，`sealed` 恒为 0，仅表示“把可达格都充了氧/温度”。
- beyond-oxygen（limit 2048；newBlocks 不计中心 vent）：sealed 于 box5/8/10/12、utube、dumbbell（1727/891 等）；box16 起 `newBlocks≥2048` 失败。
- naive（无 cap）：17/17 sealed（泄漏时在有限 padded domain 内淹没 PAD 环后队列耗尽）。

**idle_1s（20 tick 无编辑；按 runner 对齐相位后）。** Starbeam、beyond-oxygen、naive 为 0（不是“扫描了 0 次”，而是没有编辑就不做工作；beyond-oxygen 只在 dirty 时 bake）。GC5 每 20 tick 扫一次：0.05–0.19 ms（含到达 cap 的失败）。Northstar 每轮 0.10–0.50 ms（大几何在 4096 处 early-out；本窗口内完成 1 轮）。Ad Astra 每 100 tick 扫一次：20 tick 窗口里含 1 次扫描 0.05–0.62 ms，其平稳摊销要把该值 ÷5（或每 100 tick 计 1 次）；`steady20` 列对它是“窗口内实际值”，不是“每 20 tick 平均”。

**toggle_1（顶部中心 1 格拆/补；小几何 100 tick、大几何 20 tick）。** 小房间上 Starbeam 不占优：box10 starbeam 2.67 vs naive 0.62 / gc5 0.78 / northstar 1.14 / adastra 1.60 / beyond 10.02 ms；box16 3.98 vs gc5 0.34 / adastra 1.06 / northstar 1.15 / naive 1.29 / beyond 8.71；net4 6.39 vs gc5 1.61 / adastra 0.83 / naive 2.18；dumbbell 3.66 vs adastra 0.64 / gc5 0.72 / naive 0.78。Starbeam 的 per-edit 成本来自常驻索引/树维护，而不是一次局部洪水；小房间下模组只做受限 BFS，通常更便宜。大几何：shell64 starbeam 63.3 vs naive 15.9；shell128 starbeam 391.0 vs naive 326.7；shell200 starbeam 1,412.8 vs naive 3,361.7（Starbeam 只在 shell200 比 naive 快约 2.4 倍）。而 GC5/AdAstra/Northstar/beyond 在 shell* 全部因 cap 失败（0.10–1.63 ms），它们的 total 不能当作“能密封该体积”的成本来比较。
- Starbeam 大群编辑拆解：shell200 remove（tick 0,2,…,18）中位 **136.1 ms/次**（127.0–181.0），restore（tick 1,3,…,19）中位 **0.21 ms/次**；shell128 remove 38.4 / restore 0.14；shell64 remove 6.25 / restore 0.12。原因是 `SealEngine` 对 ≥100k 的大群删除走 exact R0 + 整群重定向（O(|G|)），而补回 198 格 A 只需新建小树并与大群做 B∩A 合并。也就是说，在“超大已密封群上开洞”这一工况，Starbeam 的增量并非 O(改动格数)，而是接近一次整群重建；补洞很便宜。这是本次最重要的反直觉发现，报告不应把 toggle_1 的大几何成本说成“只与 1 格编辑成正比”。

**rate_sweep（每 tick r 个不同顶部格 toggle，20 tick）。** 批处理效应：shell200 starbeam r=1 3,043.8 ms / 20 edits（152 µs/edit）→ r=4 3,362.2 ms / 80 edits（42 µs/edit）；box16 r=1 17.27 ms → r=64 27.95 ms（每 edit 0.86→0.022 ms）。naive 每个 edit tick 只重扫一次（r=64 不乘 64）。GC5/AdAstra/Northstar 的扫描频率与 r 无关，beyond 每个编辑 tick 后下一 tick bake 一次（20 次 bake，r 不影响次数，仅影响是否越界）。注意本工况的“toggle”是逐格翻转：r=1 的 20 tick 会累积 20 个不同洞，最后房间是开的，因此 sealed_end=0 是预期；r=64 时同一格可能被访问多次（100 格 topSkin 循环），末态由奇偶决定（如 box16 r=64 全部 256 格各被翻 5 次 → A=0, groups=0）。不同 r 的 sealed_end 不可直接横比。

**batch_wall（一次拆 K 个、下一 tick 补回、3 循环）。** 小房间上 naive 最便宜（box10 0.02–0.04 ms，box16 0.08–0.18 ms），beyond 0.5–0.6 ms、GC5 0.1–0.26 ms、AdAstra 0.6–1.5 ms、Northstar 0.3–0.9 ms；Starbeam box10 0.54–5.15 ms、box16 1.13–11.17 ms（随 K 增长，但仍慢于 naive）。大几何上 Starbeam 反超：shell200 K=64 451.5 vs naive 1,042.6；K=256 526.8 vs naive 979.4；shell128 K=256 171.6 vs naive 96.9（naive 仍略快）；shell64 K=64 24.7 vs naive 5.1。Starbeam shell200 batch_wall 逐 tick：K=64 remove ~143–147 ms、restore ~5 ms；K=256 remove ~152–155 ms、restore ~20–24 ms。也就是说打开/关闭整块顶面时，删除侧的 O(|G|) 成本几乎与 K 无关，补回的 B∩A 成本随新增 A 格数（12,672 vs 50,688）增长。beyond-oxygen 的 bake 在编辑后的下一 tick（preTick）执行，所以其 6 次 bake 全在 main+settle 中，per-edit 与 total 都计入。

**batch_same_class（单 tick 一批同分类编辑，barrier 位图不变）。** Starbeam 做 diff 后完全跳过引擎：全部组合 compute 恰为 **0.000000 ms**（rounds=0）。beyond-oxygen 因“任何方块改动都标 dirty”而在下一 tick 重烤：0.08–0.20 ms（box10/shell200 量级，视 cap 是否触发而定）；naive 按“任何变化都重扫”付出整间成本：box10 0.003 ms、box16 0.014 ms、net4 0.013 ms、shell128 14.75 ms、shell200 155.66 ms（K=64）；GC5/AdAstra/Northstar 只付各自周期扫描（0.05–0.98 ms），与 K 无关。这与 DESIGN 的预期一致：同分类改块时，全局索引/差分模型（Starbeam）最优；事件驱动重烤（beyond）次之；最朴素重扫（naive）在大房间最差。

**dumbbell_plug（9 格 plug 拆/补 ×20 循环 = 40 tick）。** Starbeam 6.06 ms（360 edits；每组 2→1→2 群、A 1784→1793→1784；tick 0 拆后 A=1793/1 群，tick 1 补回 A=1784/2 群，独立 oracle 与 verify 均通过）。其余：gc5 0.19、adastra 0.18、naive 0.40、northstar 0.51、beyond 3.34 ms。**关键口径**：除 Starbeam 外所有 runner 都只有一个中心源，baseline 时 plug 把它们挡在源点一侧（cells=892/891），它们从未处理/知晓远端房间；dumbbell_plug 对它们只是反复重扫 892 格的一侧，所以“便宜”并不表示它们维护了两间房的合并/拆分。Starbeam 是唯一实际执行 1793 格并群/拆群的 runner。beyond 的 40 次 bake 在 892/1793 格间切换（均 <2048，始终 hermetic）。

**校验。** 见 §10：162 行、0 失败；`verify()` 136/136（完整行）、`currentPartition==oraclePartition` 136/136、独立 oracle（含 partition 逐元素相等）162/162。shell128/200 的 26 行为轻量行（只对 A/groups/sealed 计数，不跑 verify/partition；`--verify-huge` 可强制完整校验）。17 个几何的独立 BFS 校验全部通过（`geometries.json` 的 `all_validated=true`）。值得记录的两个语义细节：(1) Starbeam 的 A 是“passable 且三轴两侧都有 barrier”，不等同于“原始 interior”：net4 一次拆掉 256 个顶面 skin 格后，有 14 个原本的 skin 格（如 (12,8,6)）反而变成 A 并形成新群（引擎与独立 oracle 完全一致，这是定义使然，不是 bug）；(2) Northstar 的 progressive scan 跨 tick 读取实时世界，在 toggle_1 这种每 tick 都翻转的工况会看到中间/泄漏状态（如 box5 一轮扫到 visited=3402 才因 cap early-out），这是原算法的实时语义，不是 harness 伪造的序列。

**shell200 大批量 add 探针（与实机发现对照）。** 独立探针 `bench.Shell200BatchProbe`（与 `scripts/Shell200Probe.java` 同布局：224×320×224 域、200³ 外壁 237,608 个 barrier 一次 `applyChanges`）：本次 `-Xmx2g` 默认 G1 下 **成功** 11,735 ms（A=7,762,392, groups=1, verify OK, fallback=false, heapUsed ~150 MB）；`-Xmx4g` 11,761 ms；baseline 探针 813 ms。**没有在本独立进程复现 lead 报告的 2G OOM**（实机 2G OOM、4G 25.3 s）。差异只能来自进程原有堆占用/GC 状态与运行时机（本机当时还有实机进程共租）：该 batch 的最终存活堆约 150–200 MB，但瞬时分配/晋升峰值可使已占用较多的 2G 进程 OOM。日志在 `results/kernel/probes/shell200_batch_probe_{2g,4g}.log`。本 harness 的矩阵在 `-Xmx4g`、每 run 间 GC 下没有任何 OOM/超时；最大单次编辑是 shell200 的 batch_wall K=256（256 个 barrier 恢复 → 50,688 个 A 格），实测最慢 tick ~155 ms（删除侧），补回 ~24 ms。

**不可靠处/边界。**
- 这是单机、单进程、单线程的算法核基准，不是第三方认证，也不是模组 jar 端到端。不含世界读、BlockPos 分配以外的 MC 对象、调度、网络、渲染、存档、GC 注册；整格近似对逐面模组偏有利（真实成本只会更高）。
- JVM 选择（SerialGC + 每次 run 后 GC）是 harness 的明确规则；它会改变常数因子（尤其大堆分配），对 6 个 runner 一致适用。G1 默认下的大几何数字会差 2–4 倍且更抖。
- 共租环境（同机实机服/探针）；小几何的 sub-0.1 ms 数字受 JIT/计时噪声影响，表中 `range` 可见离散度；shell200 非 baseline 工况只有 1 个正式样本，shell128/shell64/box32 为 2 个，小几何 3 个。不要对 <5–10% 的差异下结论。
- 自适应上限：GC5 为单 sealer（未启多 sealer 合并/`#626` 逻辑，故 cap 恒 1024 而非 1024×N）；Northstar 固定 RPM=256（cap 4096）、无 LargeFan extension；beyond 单 vent 单 area、无 vent 合并；AdAstra 单 distributor；它们都未含真实模组的多个 sealer 重复扫描/能量/氧气/阻塞检查。
- naive 的“无上限”在无限外部空气下不会终止：我们把它限制在 Starbeam 同款 padded domain（域边界=墙），泄漏时它会淹没 PAD 环再结束，sealed=0；其成本会随 PAD 大小变化，这是 naive 参照的近似。
- rate_sweep 的 toggle 模式、batch_same_class 的 K 对半拆分（box10 只有 600 个 barrier 格，无法“K 个 passable + K 个 barrier”各 1024）均为本 harness 的精确定义（见 README）；若按别的解释复跑，数字会变，但可在 `workloads.json` 与 `raw.csv` 里逐 tick 复核。
- 全量输出在 `results/kernel/raw.csv`（62,962 行）、`summary.csv`（1,722 行）、`validation.csv`（162 行）、`matrix.csv`（636 组合）；`harness/README.md` 记录每个 runner 的逐条语义与近似。

## 读表说明

- 每个 runner 在独立 JVM 中运行（`--engine <name>`），同机顺序执行；每场景先做 warmup（小几何 2 轮、大几何 1 轮；`reps` 列给出正式样本数），表中为**正式 runs 的中位数**（`range` 为 total 的最小~最大）。
- `main` 窗口 = 工况定义的 tick 数（`toggle_1`：小几何 100 tick、大几何 20 tick；`rate_sweep` 20 tick；`batch_wall` 6 tick；`batch_same_class` 1 tick；`dumbbell_plug` 40 tick；`idle_1s` 20 tick；`baseline` 到首次完整扫描结束/1 tick）。
- `settle` 窗口 = main 之后的无编辑 tick：直到该 runner 有一次**在最后一次编辑之后开始**的完整观测（GC5 下一次 20-tick 扫描、Ad Astra 下一次 100-tick 扫描、Northstar 下一轮从 begin 到 onSealComplete、beyond-oxygen 下一 tick 的 bake；Starbeam/naive 当 tick 已收敛）。上限 110 tick。
- `total_ms` = main + settle 的 compute 之和（中位数）；`main_ms` = 仅 main；`per_edit` = total_ms / edits_total；`p50/p95` = 每 tick compute（含 0）的 p50/p95 在各 run 的中位数；`steady20` = main_total / main_ticks × 20。`init_ms` = 未计时初始化（Starbeam: 几何位图→BinaryStarMap + new SealEngine；其他 runner 结构分配）；`setup_ms` = 未计时的 setup（Starbeam: rebuildIndexFromMap；模组: 首次完整扫描 + 相位对齐空闲 tick）。
- `sealed_end` / `completed_end` = run 结束（main+settle）时 runner 的判定；`sealed_main` 是 main 最后一 tick 的判定（反映周期性滞后）。Starbeam: sealed = 源点所在群存在且 `!isOpen`；GC5: queue 空；Northstar: `!(queue 非空 || visited>cap)`；beyond-oxygen: hermetic；naive: 未泄漏。**Ad Astra 不返回密封布尔：`sealed` 恒为 0，只看 `completed`（BFS 自然耗尽 = 1，达 6000 上限截断 = 0）。**
- `rounds` 语义：Starbeam = rebuild + 实际 `applyChanges` 调用次数（same-class 批次跳过引擎，不计）；GC5 = 扫描次数；Northstar = 完成的扫描轮数；Ad Astra = FloodFill 次数；beyond-oxygen = bake 次数；naive = 全量扫描次数。`limit` 为各 runner 体积上限（Starbeam 无体积 cap，仅区域每轴 ≤1024；naive 无 cap）。
- 外部世界：模组 runner 把域外视为无限空气（除 barrier 外可通行），泄漏后冲到各自预算上限；naive 无上限，为可终止使用与 Starbeam 相同的 padded domain，域边界视作墙，泄漏时淹没 PAD 环后队列耗尽并报告 sealed=0。详见 `harness/README.md`。

## 1. baseline（冷启动 / 首次完整扫描）

`main_ms` = 首次构建/扫描耗时（Starbeam `rebuildIndexFromMap`；GC5/AdAstra/beyond/naive 首次扫描；Northstar 从 begin 到首次 onSealComplete 的逐 tick 之和）。`init_ms` 单列（Starbeam 的 BinaryStarMap 构建）。`A`/`groups` 仅 Starbeam；`cells` = 最近扫描的工作集大小（GC5 blocksToSeal / Northstar visited / AdAstra filled / beyond newBlocks / naive visited / Starbeam A）。

| geometry | engine | runs | init_ms | main_ms | range | rounds | sealed | completed | cells | A | groups | cap | note |
|---|---|---|---|---|---|---|---|---|---|---|---|---|---|
| box5 | starbeam | 3 | 0.1479 | 0.3490 | 0.3143~0.5778 | 1 | 1 | 1 | 125 | 125 | 1 | -1 | A=125 groups=1 / initial index build / first full scan |
| box5 | gc5 | 3 | 0.0006 | 0.2942 | 0.0984~0.3263 | 1 | 1 | 1 | 125 |  |  | 1024 | sealed: blocks=125 <= cap 1024 / initial index build / first full scan |
| box5 | northstar | 3 | 0.0026 | 0.3489 | 0.2429~0.7196 | 1 | 1 | 1 | 125 |  |  | 4096 | sealed: visited=125 <= cap 4096 / initial index build / first full scan |
| box5 | adastra | 3 | 0.0004 | 0.3897 | 0.1499~0.3973 | 1 | 0 | 1 | 125 |  |  | 6000 | queue exhausted; filled=125 (< limit 6000); no sealed verdict / initial index build / first full scan |
| box5 | beyondoxygen | 3 | 0.0001 | 0.1374 | 0.1285~0.4878 | 1 | 1 | 1 | 124 |  |  | 2048 | bake ok: newBlocks=124 (< LIMIT 2048); hermetic=true / initial index build / first full scan |
| box5 | naive | 3 | 0.0004 | 0.0396 | 0.0378~0.0398 | 1 | 1 | 1 | 125 |  |  | -1 | sealed: visited=125 cells, all inside original interior / initial index build / first full scan |
| box8 | starbeam | 3 | 0.2143 | 0.5920 | 0.5736~0.6540 | 1 | 1 | 1 | 512 | 512 | 1 | -1 | A=512 groups=1 / initial index build / first full scan |
| box8 | gc5 | 3 | 0.0004 | 0.1162 | 0.1009~0.2275 | 1 | 1 | 1 | 512 |  |  | 1024 | sealed: blocks=512 <= cap 1024 / initial index build / first full scan |
| box8 | northstar | 3 | 0.0017 | 0.4270 | 0.3601~0.5053 | 1 | 1 | 1 | 512 |  |  | 4096 | sealed: visited=512 <= cap 4096 / initial index build / first full scan |
| box8 | adastra | 3 | 0.0005 | 0.2517 | 0.1464~0.2781 | 1 | 0 | 1 | 512 |  |  | 6000 | queue exhausted; filled=512 (< limit 6000); no sealed verdict / initial index build / first full scan |
| box8 | beyondoxygen | 3 | 0.0004 | 0.1489 | 0.1345~0.2244 | 1 | 1 | 1 | 511 |  |  | 2048 | bake ok: newBlocks=511 (< LIMIT 2048); hermetic=true / initial index build / first full scan |
| box8 | naive | 3 | 0.0010 | 0.0163 | 0.0093~0.0183 | 1 | 1 | 1 | 512 |  |  | -1 | sealed: visited=512 cells, all inside original interior / initial index build / first full scan |
| box10 | starbeam | 3 | 0.1001 | 0.5232 | 0.3049~0.5238 | 1 | 1 | 1 | 1000 | 1000 | 1 | -1 | A=1000 groups=1 / initial index build / first full scan |
| box10 | gc5 | 3 | 0.0004 | 0.2480 | 0.1597~0.3392 | 1 | 1 | 1 | 1000 |  |  | 1024 | sealed: blocks=1000 <= cap 1024 / initial index build / first full scan |
| box10 | northstar | 3 | 0.0012 | 0.1991 | 0.1971~0.2159 | 1 | 1 | 1 | 1000 |  |  | 4096 | sealed: visited=1000 <= cap 4096 / initial index build / first full scan |
| box10 | adastra | 3 | 0.0004 | 0.2988 | 0.2157~0.3292 | 1 | 0 | 1 | 1000 |  |  | 6000 | queue exhausted; filled=1000 (< limit 6000); no sealed verdict / initial index build / first full scan |
| box10 | beyondoxygen | 3 | 0.0001 | 0.0882 | 0.0736~0.0997 | 1 | 1 | 1 | 999 |  |  | 2048 | bake ok: newBlocks=999 (< LIMIT 2048); hermetic=true / initial index build / first full scan |
| box10 | naive | 3 | 0.0005 | 0.0264 | 0.0118~0.0796 | 1 | 1 | 1 | 1000 |  |  | -1 | sealed: visited=1000 cells, all inside original interior / initial index build / first full scan |
| box12 | starbeam | 3 | 0.1031 | 0.3159 | 0.2957~0.4097 | 1 | 1 | 1 | 1728 | 1728 | 1 | -1 | A=1728 groups=1 / initial index build / first full scan |
| box12 | gc5 | 3 | 0.0002 | 0.0799 | 0.0757~0.0884 | 1 | 0 | 0 | 1025 |  |  | 1024 | not sealed: blocks=1025 > cap 1024; queue non-empty / initial index build / first full scan |
| box12 | northstar | 3 | 0.0011 | 0.2623 | 0.2593~0.2837 | 1 | 1 | 1 | 1728 |  |  | 4096 | sealed: visited=1728 <= cap 4096 / initial index build / first full scan |
| box12 | adastra | 3 | 0.0001 | 0.1205 | 0.1165~0.1583 | 1 | 0 | 1 | 1728 |  |  | 6000 | queue exhausted; filled=1728 (< limit 6000); no sealed verdict / initial index build / first full scan |
| box12 | beyondoxygen | 3 | 0.0002 | 0.1473 | 0.1465~0.1537 | 1 | 1 | 1 | 1727 |  |  | 2048 | bake ok: newBlocks=1727 (< LIMIT 2048); hermetic=true / initial index build / first full scan |
| box12 | naive | 3 | 0.0005 | 0.0075 | 0.0069~0.0094 | 1 | 1 | 1 | 1728 |  |  | -1 | sealed: visited=1728 cells, all inside original interior / initial index build / first full scan |
| box16 | starbeam | 3 | 0.1047 | 1.6862 | 1.5655~1.9395 | 1 | 1 | 1 | 4096 | 4096 | 1 | -1 | A=4096 groups=1 / initial index build / first full scan |
| box16 | gc5 | 3 | 0.0001 | 0.0650 | 0.0648~0.0660 | 1 | 0 | 0 | 1025 |  |  | 1024 | not sealed: blocks=1025 > cap 1024; queue non-empty / initial index build / first full scan |
| box16 | northstar | 3 | 0.0012 | 0.4668 | 0.4493~0.4943 | 1 | 0 | 1 | 4034 |  |  | 4096 | leak: visited=4034 queueLeft=66 cap=4096 [early-out: queue non-empty and visited+queue>=cap] / initial index build / first full scan |
| box16 | adastra | 3 | 0.0002 | 0.4089 | 0.3658~0.4382 | 1 | 0 | 1 | 4096 |  |  | 6000 | queue exhausted; filled=4096 (< limit 6000); no sealed verdict / initial index build / first full scan |
| box16 | beyondoxygen | 3 | 0.0001 | 0.1222 | 0.1159~0.1342 | 1 | 0 | 0 | 2050 |  |  | 2048 | bake failed: newBlocks=2050 >= LIMIT 2048; hermetic=false / initial index build / first full scan |
| box16 | naive | 3 | 0.0003 | 0.0168 | 0.0153~0.0332 | 1 | 1 | 1 | 4096 |  |  | -1 | sealed: visited=4096 cells, all inside original interior / initial index build / first full scan |
| box18 | starbeam | 3 | 0.0832 | 0.5651 | 0.5403~1.1869 | 1 | 1 | 1 | 5832 | 5832 | 1 | -1 | A=5832 groups=1 / initial index build / first full scan |
| box18 | gc5 | 3 | 0.0001 | 0.0665 | 0.0644~0.0708 | 1 | 0 | 0 | 1025 |  |  | 1024 | not sealed: blocks=1025 > cap 1024; queue non-empty / initial index build / first full scan |
| box18 | northstar | 3 | 0.0028 | 0.4357 | 0.4266~0.4391 | 1 | 0 | 1 | 3684 |  |  | 4096 | leak: visited=3684 queueLeft=484 cap=4096 [early-out: queue non-empty and visited+queue>=cap] / initial index build / first full scan |
| box18 | adastra | 3 | 0.0001 | 0.5914 | 0.5755~0.6293 | 1 | 0 | 1 | 5832 |  |  | 6000 | queue exhausted; filled=5832 (< limit 6000); no sealed verdict / initial index build / first full scan |
| box18 | beyondoxygen | 3 | 0.0001 | 0.1136 | 0.1126~0.1277 | 1 | 0 | 0 | 2048 |  |  | 2048 | bake failed: newBlocks=2048 >= LIMIT 2048; hermetic=false / initial index build / first full scan |
| box18 | naive | 3 | 0.0005 | 0.0224 | 0.0215~0.0237 | 1 | 1 | 1 | 5832 |  |  | -1 | sealed: visited=5832 cells, all inside original interior / initial index build / first full scan |
| box32 | starbeam | 2 | 0.2646 | 2.9686 | 2.7564~3.1808 | 1 | 1 | 1 | 32768 | 32768 | 1 | -1 | A=32768 groups=1 / initial index build / first full scan |
| box32 | gc5 | 2 | 0.0002 | 0.0684 | 0.0683~0.0685 | 1 | 0 | 0 | 1025 |  |  | 1024 | not sealed: blocks=1025 > cap 1024; queue non-empty / initial index build / first full scan |
| box32 | northstar | 2 | 0.0021 | 0.3933 | 0.3700~0.4166 | 1 | 0 | 1 | 3392 |  |  | 4096 | leak: visited=3392 queueLeft=704 cap=4096 [early-out: queue non-empty and visited+queue>=cap] / initial index build / first full scan |
| box32 | adastra | 2 | 0.0003 | 0.8353 | 0.6238~1.0467 | 1 | 0 | 0 | 6000 |  |  | 6000 | limit 6000 reached; scan truncated; no sealed verdict / initial index build / first full scan |
| box32 | beyondoxygen | 2 | 0.0001 | 0.1038 | 0.0967~0.1108 | 1 | 0 | 0 | 2051 |  |  | 2048 | bake failed: newBlocks=2051 >= LIMIT 2048; hermetic=false / initial index build / first full scan |
| box32 | naive | 2 | 0.0005 | 0.1042 | 0.0994~0.1090 | 1 | 1 | 1 | 32768 |  |  | -1 | sealed: visited=32768 cells, all inside original interior / initial index build / first full scan |
| shell64 | starbeam | 2 | 0.6768 | 64.0737 | 18.7290~109.4184 | 1 | 1 | 1 | 238328 | 238328 | 1 | -1 | A=238328 groups=1 / initial index build / first full scan |
| shell64 | gc5 | 2 | 0.0002 | 0.0660 | 0.0656~0.0664 | 1 | 0 | 0 | 1025 |  |  | 1024 | not sealed: blocks=1025 > cap 1024; queue non-empty / initial index build / first full scan |
| shell64 | northstar | 2 | 0.0022 | 0.3715 | 0.3577~0.3852 | 1 | 0 | 1 | 3392 |  |  | 4096 | leak: visited=3392 queueLeft=704 cap=4096 [early-out: queue non-empty and visited+queue>=cap] / initial index build / first full scan |
| shell64 | adastra | 2 | 0.0003 | 0.5711 | 0.5537~0.5884 | 1 | 0 | 0 | 6000 |  |  | 6000 | limit 6000 reached; scan truncated; no sealed verdict / initial index build / first full scan |
| shell64 | beyondoxygen | 2 | 0.0002 | 0.1025 | 0.0934~0.1116 | 1 | 0 | 0 | 2051 |  |  | 2048 | bake failed: newBlocks=2051 >= LIMIT 2048; hermetic=false / initial index build / first full scan |
| shell64 | naive | 2 | 0.0008 | 0.8045 | 0.7743~0.8347 | 1 | 1 | 1 | 238328 |  |  | -1 | sealed: visited=238328 cells, all inside original interior / initial index build / first full scan |
| shell128 | starbeam | 2 | 1.7660 | 168.0725 | 162.0742~174.0708 | 1 | 1 | 1 | 2000376 | 2000376 | 1 | -1 | A=2000376 groups=1 / initial index build / first full scan |
| shell128 | gc5 | 2 | 0.0002 | 0.0861 | 0.0793~0.0929 | 1 | 0 | 0 | 1025 |  |  | 1024 | not sealed: blocks=1025 > cap 1024; queue non-empty / initial index build / first full scan |
| shell128 | northstar | 2 | 0.0021 | 0.3245 | 0.3171~0.3319 | 1 | 0 | 1 | 3392 |  |  | 4096 | leak: visited=3392 queueLeft=704 cap=4096 [early-out: queue non-empty and visited+queue>=cap] / initial index build / first full scan |
| shell128 | adastra | 2 | 0.0003 | 0.5771 | 0.5716~0.5826 | 1 | 0 | 0 | 6000 |  |  | 6000 | limit 6000 reached; scan truncated; no sealed verdict / initial index build / first full scan |
| shell128 | beyondoxygen | 2 | 0.0003 | 0.1263 | 0.1227~0.1299 | 1 | 0 | 0 | 2051 |  |  | 2048 | bake failed: newBlocks=2051 >= LIMIT 2048; hermetic=false / initial index build / first full scan |
| shell128 | naive | 2 | 0.0016 | 16.9535 | 16.3559~17.5511 | 1 | 1 | 1 | 2000376 |  |  | -1 | sealed: visited=2000376 cells, all inside original interior / initial index build / first full scan |
| shell200 | starbeam | 2 | 5.1582 | 747.3250 | 722.0151~772.6350 | 1 | 1 | 1 | 7762392 | 7762392 | 1 | -1 | A=7762392 groups=1 / initial index build / first full scan |
| shell200 | gc5 | 2 | 0.0004 | 0.0746 | 0.0709~0.0782 | 1 | 0 | 0 | 1025 |  |  | 1024 | not sealed: blocks=1025 > cap 1024; queue non-empty / initial index build / first full scan |
| shell200 | northstar | 2 | 0.0028 | 0.3788 | 0.3690~0.3885 | 1 | 0 | 1 | 3392 |  |  | 4096 | leak: visited=3392 queueLeft=704 cap=4096 [early-out: queue non-empty and visited+queue>=cap] / initial index build / first full scan |
| shell200 | adastra | 2 | 0.0006 | 0.5663 | 0.5302~0.6024 | 1 | 0 | 0 | 6000 |  |  | 6000 | limit 6000 reached; scan truncated; no sealed verdict / initial index build / first full scan |
| shell200 | beyondoxygen | 2 | 0.0002 | 0.1216 | 0.1208~0.1223 | 1 | 0 | 0 | 2051 |  |  | 2048 | bake failed: newBlocks=2051 >= LIMIT 2048; hermetic=false / initial index build / first full scan |
| shell200 | naive | 2 | 0.0019 | 162.0200 | 160.6432~163.3967 | 1 | 1 | 1 | 7762392 |  |  | -1 | sealed: visited=7762392 cells, all inside original interior / initial index build / first full scan |
| hall_x | starbeam | 3 | 0.0806 | 0.5260 | 0.3061~0.6167 | 1 | 1 | 1 | 3087 | 3087 | 1 | -1 | A=3087 groups=1 / initial index build / first full scan |
| hall_x | gc5 | 3 | 0.0008 | 0.0760 | 0.0700~0.1189 | 1 | 0 | 0 | 1025 |  |  | 1024 | not sealed: blocks=1025 > cap 1024; queue non-empty / initial index build / first full scan |
| hall_x | northstar | 3 | 0.0008 | 0.4414 | 0.4142~0.5157 | 1 | 1 | 1 | 3087 |  |  | 4096 | sealed: visited=3087 <= cap 4096 / initial index build / first full scan |
| hall_x | adastra | 3 | 0.0006 | 0.3283 | 0.2823~0.3794 | 1 | 0 | 1 | 3087 |  |  | 6000 | queue exhausted; filled=3087 (< limit 6000); no sealed verdict / initial index build / first full scan |
| hall_x | beyondoxygen | 3 | 0.0005 | 0.9428 | 0.7835~1.0385 | 1 | 0 | 0 | 2048 |  |  | 2048 | bake failed: newBlocks=2048 >= LIMIT 2048; hermetic=false / initial index build / first full scan |
| hall_x | naive | 3 | 0.0008 | 0.0125 | 0.0125~0.0324 | 1 | 1 | 1 | 3087 |  |  | -1 | sealed: visited=3087 cells, all inside original interior / initial index build / first full scan |
| hall_y | starbeam | 3 | 0.1651 | 0.6850 | 0.3369~0.9974 | 1 | 1 | 1 | 3087 | 3087 | 1 | -1 | A=3087 groups=1 / initial index build / first full scan |
| hall_y | gc5 | 3 | 0.0006 | 0.0874 | 0.0684~0.1214 | 1 | 0 | 0 | 1025 |  |  | 1024 | not sealed: blocks=1025 > cap 1024; queue non-empty / initial index build / first full scan |
| hall_y | northstar | 3 | 0.0011 | 0.5220 | 0.5056~0.5370 | 1 | 1 | 1 | 3087 |  |  | 4096 | sealed: visited=3087 <= cap 4096 / initial index build / first full scan |
| hall_y | adastra | 3 | 0.0005 | 0.2498 | 0.2365~0.2709 | 1 | 0 | 1 | 3087 |  |  | 6000 | queue exhausted; filled=3087 (< limit 6000); no sealed verdict / initial index build / first full scan |
| hall_y | beyondoxygen | 3 | 0.0009 | 0.3207 | 0.1971~0.4399 | 1 | 0 | 0 | 2048 |  |  | 2048 | bake failed: newBlocks=2048 >= LIMIT 2048; hermetic=false / initial index build / first full scan |
| hall_y | naive | 3 | 0.0019 | 0.0166 | 0.0127~0.0343 | 1 | 1 | 1 | 3087 |  |  | -1 | sealed: visited=3087 cells, all inside original interior / initial index build / first full scan |
| hall_z | starbeam | 3 | 0.0853 | 0.3493 | 0.3360~0.4014 | 1 | 1 | 1 | 3087 | 3087 | 1 | -1 | A=3087 groups=1 / initial index build / first full scan |
| hall_z | gc5 | 3 | 0.0012 | 0.1247 | 0.1214~0.1289 | 1 | 0 | 0 | 1025 |  |  | 1024 | not sealed: blocks=1025 > cap 1024; queue non-empty / initial index build / first full scan |
| hall_z | northstar | 3 | 0.0009 | 0.5028 | 0.4967~0.5220 | 1 | 1 | 1 | 3087 |  |  | 4096 | sealed: visited=3087 <= cap 4096 / initial index build / first full scan |
| hall_z | adastra | 3 | 0.0005 | 0.2820 | 0.2661~0.5614 | 1 | 0 | 1 | 3087 |  |  | 6000 | queue exhausted; filled=3087 (< limit 6000); no sealed verdict / initial index build / first full scan |
| hall_z | beyondoxygen | 3 | 0.0006 | 0.1810 | 0.1302~0.2155 | 1 | 0 | 0 | 2048 |  |  | 2048 | bake failed: newBlocks=2048 >= LIMIT 2048; hermetic=false / initial index build / first full scan |
| hall_z | naive | 3 | 0.0005 | 0.0100 | 0.0096~0.0101 | 1 | 1 | 1 | 3087 |  |  | -1 | sealed: visited=3087 cells, all inside original interior / initial index build / first full scan |
| sphere9 | starbeam | 3 | 0.1602 | 1.3914 | 1.3683~1.9986 | 1 | 1 | 1 | 3071 | 3071 | 1 | -1 | A=3071 groups=1 / initial index build / first full scan |
| sphere9 | gc5 | 3 | 0.0006 | 0.0646 | 0.0593~0.0691 | 1 | 0 | 0 | 1025 |  |  | 1024 | not sealed: blocks=1025 > cap 1024; queue non-empty / initial index build / first full scan |
| sphere9 | northstar | 3 | 0.0010 | 0.4629 | 0.4581~0.4655 | 1 | 1 | 1 | 3071 |  |  | 4096 | sealed: visited=3071 <= cap 4096 / initial index build / first full scan |
| sphere9 | adastra | 3 | 0.0006 | 0.2578 | 0.2405~0.2863 | 1 | 0 | 1 | 3071 |  |  | 6000 | queue exhausted; filled=3071 (< limit 6000); no sealed verdict / initial index build / first full scan |
| sphere9 | beyondoxygen | 3 | 0.0005 | 0.1233 | 0.1077~0.1334 | 1 | 0 | 0 | 2048 |  |  | 2048 | bake failed: newBlocks=2048 >= LIMIT 2048; hermetic=false / initial index build / first full scan |
| sphere9 | naive | 3 | 0.0004 | 0.0132 | 0.0116~0.0155 | 1 | 1 | 1 | 3071 |  |  | -1 | sealed: visited=3071 cells, all inside original interior / initial index build / first full scan |
| utube | starbeam | 3 | 0.1369 | 0.4363 | 0.3878~0.6175 | 1 | 1 | 1 | 675 | 675 | 1 | -1 | A=675 groups=1 / initial index build / first full scan |
| utube | gc5 | 3 | 0.0005 | 0.0433 | 0.0419~0.0525 | 1 | 1 | 1 | 675 |  |  | 1024 | sealed: blocks=675 <= cap 1024 / initial index build / first full scan |
| utube | northstar | 3 | 0.0009 | 0.1953 | 0.1777~0.2296 | 1 | 1 | 1 | 675 |  |  | 4096 | sealed: visited=675 <= cap 4096 / initial index build / first full scan |
| utube | adastra | 3 | 0.0004 | 0.0538 | 0.0524~0.0638 | 1 | 0 | 1 | 675 |  |  | 6000 | queue exhausted; filled=675 (< limit 6000); no sealed verdict / initial index build / first full scan |
| utube | beyondoxygen | 3 | 0.0005 | 0.0507 | 0.0495~0.0523 | 1 | 1 | 1 | 674 |  |  | 2048 | bake ok: newBlocks=674 (< LIMIT 2048); hermetic=true / initial index build / first full scan |
| utube | naive | 3 | 0.0007 | 0.0046 | 0.0035~0.0053 | 1 | 1 | 1 | 675 |  |  | -1 | sealed: visited=675 cells, all inside original interior / initial index build / first full scan |
| net4 | starbeam | 3 | 0.1742 | 1.7221 | 1.3678~1.9233 | 1 | 1 | 1 | 2808 | 2808 | 1 | -1 | A=2808 groups=1 / initial index build / first full scan |
| net4 | gc5 | 3 | 0.0005 | 0.1626 | 0.1474~0.2310 | 1 | 0 | 0 | 1025 |  |  | 1024 | not sealed: blocks=1025 > cap 1024; queue non-empty / initial index build / first full scan |
| net4 | northstar | 3 | 0.0009 | 0.4629 | 0.4209~0.4907 | 1 | 1 | 1 | 2808 |  |  | 4096 | sealed: visited=2808 <= cap 4096 / initial index build / first full scan |
| net4 | adastra | 3 | 0.0005 | 0.2730 | 0.2134~0.2989 | 1 | 0 | 1 | 2808 |  |  | 6000 | queue exhausted; filled=2808 (< limit 6000); no sealed verdict / initial index build / first full scan |
| net4 | beyondoxygen | 3 | 0.0004 | 0.1599 | 0.1594~0.1749 | 1 | 0 | 0 | 2048 |  |  | 2048 | bake failed: newBlocks=2048 >= LIMIT 2048; hermetic=false / initial index build / first full scan |
| net4 | naive | 3 | 0.0007 | 0.0185 | 0.0169~0.0241 | 1 | 1 | 1 | 2808 |  |  | -1 | sealed: visited=2808 cells, all inside original interior / initial index build / first full scan |
| dumbbell | starbeam | 3 | 0.1232 | 0.3718 | 0.3618~0.4076 | 1 | 1 | 1 | 1784 | 1784 | 2 | -1 | A=1784 groups=2 / initial index build / first full scan |
| dumbbell | gc5 | 3 | 0.0006 | 0.0880 | 0.0592~0.1754 | 1 | 1 | 1 | 892 |  |  | 1024 | sealed: blocks=892 <= cap 1024 / initial index build / first full scan |
| dumbbell | northstar | 3 | 0.0013 | 0.1484 | 0.1407~0.1779 | 1 | 1 | 1 | 892 |  |  | 4096 | sealed: visited=892 <= cap 4096 / initial index build / first full scan |
| dumbbell | adastra | 3 | 0.0005 | 0.0746 | 0.0726~0.1267 | 1 | 0 | 1 | 892 |  |  | 6000 | queue exhausted; filled=892 (< limit 6000); no sealed verdict / initial index build / first full scan |
| dumbbell | beyondoxygen | 3 | 0.0000 | 0.0786 | 0.0732~0.0866 | 1 | 1 | 1 | 891 |  |  | 2048 | bake ok: newBlocks=891 (< LIMIT 2048); hermetic=true / initial index build / first full scan |
| dumbbell | naive | 3 | 0.0019 | 0.0112 | 0.0082~0.0142 | 1 | 1 | 1 | 892 |  |  | -1 | sealed: visited=892 cells, all inside original interior / initial index build / first full scan |

## 2. idle_1s（20 tick 无编辑，稳态）

Setup 已把每个 runner 对齐到自己的调度相位（GC5/AdAstra main tick 0 是扫描 tick；Northstar main tick 0 开始新一轮）。`total_ms` 为这 20 tick 的 compute 之和；Ad Astra 每 100 tick 才扫一次，因此 20 tick 窗口里只含 1 次扫描（`rounds` 显示），其“每 20 tick 摊销”需看 `total_ms`×5 或平均每 tick。

| geometry | engine | runs | total_ms | range | rounds | steady20_ms | settle_ticks | sealed_end | completed_end | note |
|---|---|---|---|---|---|---|---|---|---|---|
| box5 | starbeam | 3 | 0.0000 | 0.0000~0.0000 | 0 | 0.0000 | 0 | 1 | 1 | baseline index built (unrecorded setup) / 20 idle ticks, no edits |
| box5 | gc5 | 3 | 0.0984 | 0.0842~0.1473 | 1 | 0.0984 | 0 | 1 | 1 | sealed: blocks=125 <= cap 1024 / 20 idle ticks, no edits |
| box5 | northstar | 3 | 0.1058 | 0.1026~0.1490 | 1 | 0.1058 | 0 | 1 | 1 | sealed: visited=125 <= cap 4096 / 20 idle ticks, no edits |
| box5 | adastra | 3 | 0.0487 | 0.0419~0.1244 | 1 | 0.0487 | 0 | 0 | 1 | queue exhausted; filled=125 (< limit 6000); no sealed verdict / 20 idle ticks, no edits |
| box5 | beyondoxygen | 3 | 0.0000 | 0.0000~0.0000 | 0 | 0.0000 | 0 | 1 | 1 | bake ok: newBlocks=124 (< LIMIT 2048); hermetic=true / 20 idle ticks, no edits |
| box5 | naive | 3 | 0.0000 | 0.0000~0.0000 | 0 | 0.0000 | 0 | 1 | 1 | sealed: visited=125 cells, all inside original interior / 20 idle ticks, no edits |
| box8 | starbeam | 3 | 0.0000 | 0.0000~0.0000 | 0 | 0.0000 | 0 | 1 | 1 | baseline index built (unrecorded setup) / 20 idle ticks, no edits |
| box8 | gc5 | 3 | 0.1385 | 0.0941~0.3118 | 1 | 0.1385 | 0 | 1 | 1 | sealed: blocks=512 <= cap 1024 / 20 idle ticks, no edits |
| box8 | northstar | 3 | 0.0985 | 0.0966~0.1070 | 1 | 0.0985 | 0 | 1 | 1 | sealed: visited=512 <= cap 4096 / 20 idle ticks, no edits |
| box8 | adastra | 3 | 0.0741 | 0.0641~0.1381 | 1 | 0.0741 | 0 | 0 | 1 | queue exhausted; filled=512 (< limit 6000); no sealed verdict / 20 idle ticks, no edits |
| box8 | beyondoxygen | 3 | 0.0000 | 0.0000~0.0000 | 0 | 0.0000 | 0 | 1 | 1 | bake ok: newBlocks=511 (< LIMIT 2048); hermetic=true / 20 idle ticks, no edits |
| box8 | naive | 3 | 0.0000 | 0.0000~0.0000 | 0 | 0.0000 | 0 | 1 | 1 | sealed: visited=512 cells, all inside original interior / 20 idle ticks, no edits |
| box10 | starbeam | 3 | 0.0000 | 0.0000~0.0000 | 0 | 0.0000 | 0 | 1 | 1 | baseline index built (unrecorded setup) / 20 idle ticks, no edits |
| box10 | gc5 | 3 | 0.1899 | 0.1609~0.2338 | 1 | 0.1899 | 0 | 1 | 1 | sealed: blocks=1000 <= cap 1024 / 20 idle ticks, no edits |
| box10 | northstar | 3 | 0.1870 | 0.1715~0.3737 | 1 | 0.1870 | 0 | 1 | 1 | sealed: visited=1000 <= cap 4096 / 20 idle ticks, no edits |
| box10 | adastra | 3 | 0.1717 | 0.1694~0.2735 | 1 | 0.1717 | 0 | 0 | 1 | queue exhausted; filled=1000 (< limit 6000); no sealed verdict / 20 idle ticks, no edits |
| box10 | beyondoxygen | 3 | 0.0000 | 0.0000~0.0000 | 0 | 0.0000 | 0 | 1 | 1 | bake ok: newBlocks=999 (< LIMIT 2048); hermetic=true / 20 idle ticks, no edits |
| box10 | naive | 3 | 0.0000 | 0.0000~0.0000 | 0 | 0.0000 | 0 | 1 | 1 | sealed: visited=1000 cells, all inside original interior / 20 idle ticks, no edits |
| box12 | starbeam | 3 | 0.0000 | 0.0000~0.0000 | 0 | 0.0000 | 0 | 1 | 1 | baseline index built (unrecorded setup) / 20 idle ticks, no edits |
| box12 | gc5 | 3 | 0.0668 | 0.0576~0.1154 | 1 | 0.0668 | 0 | 0 | 0 | not sealed: blocks=1025 > cap 1024; queue non-empty / 20 idle ticks, no edits |
| box12 | northstar | 3 | 0.1826 | 0.1774~0.1943 | 1 | 0.1826 | 0 | 1 | 1 | sealed: visited=1728 <= cap 4096 / 20 idle ticks, no edits |
| box12 | adastra | 3 | 0.1147 | 0.1102~0.1178 | 1 | 0.1147 | 0 | 0 | 1 | queue exhausted; filled=1728 (< limit 6000); no sealed verdict / 20 idle ticks, no edits |
| box12 | beyondoxygen | 3 | 0.0000 | 0.0000~0.0000 | 0 | 0.0000 | 0 | 1 | 1 | bake ok: newBlocks=1727 (< LIMIT 2048); hermetic=true / 20 idle ticks, no edits |
| box12 | naive | 3 | 0.0000 | 0.0000~0.0000 | 0 | 0.0000 | 0 | 1 | 1 | sealed: visited=1728 cells, all inside original interior / 20 idle ticks, no edits |
| box16 | starbeam | 3 | 0.0000 | 0.0000~0.0000 | 0 | 0.0000 | 0 | 1 | 1 | baseline index built (unrecorded setup) / 20 idle ticks, no edits |
| box16 | gc5 | 3 | 0.0929 | 0.0485~0.1166 | 1 | 0.0929 | 0 | 0 | 0 | not sealed: blocks=1025 > cap 1024; queue non-empty / 20 idle ticks, no edits |
| box16 | northstar | 3 | 0.2622 | 0.2452~0.2735 | 1 | 0.1219 | 12 | 0 | 1 | leak: visited=4034 queueLeft=66 cap=4096 [early-out: queue non-empty and visited+queue>=cap] / 20 idle ticks, no edits |
| box16 | adastra | 3 | 0.3395 | 0.3256~0.3458 | 1 | 0.3395 | 0 | 0 | 1 | queue exhausted; filled=4096 (< limit 6000); no sealed verdict / 20 idle ticks, no edits |
| box16 | beyondoxygen | 3 | 0.0000 | 0.0000~0.0000 | 0 | 0.0000 | 0 | 0 | 0 | bake failed: newBlocks=2050 >= LIMIT 2048; hermetic=false / 20 idle ticks, no edits |
| box16 | naive | 3 | 0.0000 | 0.0000~0.0000 | 0 | 0.0000 | 0 | 1 | 1 | sealed: visited=4096 cells, all inside original interior / 20 idle ticks, no edits |
| box18 | starbeam | 3 | 0.0000 | 0.0000~0.0000 | 0 | 0.0000 | 0 | 1 | 1 | baseline index built (unrecorded setup) / 20 idle ticks, no edits |
| box18 | gc5 | 3 | 0.0498 | 0.0486~0.0530 | 1 | 0.0498 | 0 | 0 | 0 | not sealed: blocks=1025 > cap 1024; queue non-empty / 20 idle ticks, no edits |
| box18 | northstar | 3 | 0.1910 | 0.1872~0.2131 | 1 | 0.1244 | 6 | 0 | 1 | leak: visited=3684 queueLeft=484 cap=4096 [early-out: queue non-empty and visited+queue>=cap] / 20 idle ticks, no edits |
| box18 | adastra | 3 | 0.5734 | 0.5655~0.6010 | 1 | 0.5734 | 0 | 0 | 1 | queue exhausted; filled=5832 (< limit 6000); no sealed verdict / 20 idle ticks, no edits |
| box18 | beyondoxygen | 3 | 0.0000 | 0.0000~0.0000 | 0 | 0.0000 | 0 | 0 | 0 | bake failed: newBlocks=2048 >= LIMIT 2048; hermetic=false / 20 idle ticks, no edits |
| box18 | naive | 3 | 0.0000 | 0.0000~0.0000 | 0 | 0.0000 | 0 | 1 | 1 | sealed: visited=5832 cells, all inside original interior / 20 idle ticks, no edits |
| box32 | starbeam | 2 | 0.0000 | 0.0000~0.0000 | 0 | 0.0000 | 0 | 1 | 1 | baseline index built (unrecorded setup) / 20 idle ticks, no edits |
| box32 | gc5 | 2 | 0.0498 | 0.0485~0.0511 | 1 | 0.0498 | 0 | 0 | 0 | not sealed: blocks=1025 > cap 1024; queue non-empty / 20 idle ticks, no edits |
| box32 | northstar | 2 | 0.1505 | 0.1385~0.1624 | 1 | 0.1286 | 2 | 0 | 1 | leak: visited=3392 queueLeft=704 cap=4096 [early-out: queue non-empty and visited+queue>=cap] / 20 idle ticks, no edits |
| box32 | adastra | 2 | 0.7376 | 0.5473~0.9279 | 1 | 0.7376 | 0 | 0 | 0 | limit 6000 reached; scan truncated; no sealed verdict / 20 idle ticks, no edits |
| box32 | beyondoxygen | 2 | 0.0000 | 0.0000~0.0000 | 0 | 0.0000 | 0 | 0 | 0 | bake failed: newBlocks=2051 >= LIMIT 2048; hermetic=false / 20 idle ticks, no edits |
| box32 | naive | 2 | 0.0000 | 0.0000~0.0000 | 0 | 0.0000 | 0 | 1 | 1 | sealed: visited=32768 cells, all inside original interior / 20 idle ticks, no edits |
| shell64 | starbeam | 2 | 0.0000 | 0.0000~0.0000 | 0 | 0.0000 | 0 | 1 | 1 | baseline index built (unrecorded setup) / 20 idle ticks, no edits |
| shell64 | gc5 | 2 | 0.0497 | 0.0492~0.0502 | 1 | 0.0497 | 0 | 0 | 0 | not sealed: blocks=1025 > cap 1024; queue non-empty / 20 idle ticks, no edits |
| shell64 | northstar | 2 | 0.1368 | 0.1355~0.1381 | 1 | 0.1112 | 2 | 0 | 1 | leak: visited=3392 queueLeft=704 cap=4096 [early-out: queue non-empty and visited+queue>=cap] / 20 idle ticks, no edits |
| shell64 | adastra | 2 | 0.5275 | 0.5271~0.5278 | 1 | 0.5275 | 0 | 0 | 0 | limit 6000 reached; scan truncated; no sealed verdict / 20 idle ticks, no edits |
| shell64 | beyondoxygen | 2 | 0.0000 | 0.0000~0.0000 | 0 | 0.0000 | 0 | 0 | 0 | bake failed: newBlocks=2051 >= LIMIT 2048; hermetic=false / 20 idle ticks, no edits |
| shell64 | naive | 2 | 0.0000 | 0.0000~0.0000 | 0 | 0.0000 | 0 | 1 | 1 | sealed: visited=238328 cells, all inside original interior / 20 idle ticks, no edits |
| shell128 | starbeam | 2 | 0.0000 | 0.0000~0.0000 | 0 | 0.0000 | 0 | 1 | 1 | baseline index built (unrecorded setup) / 20 idle ticks, no edits |
| shell128 | gc5 | 2 | 0.0543 | 0.0538~0.0547 | 1 | 0.0543 | 0 | 0 | 0 | not sealed: blocks=1025 > cap 1024; queue non-empty / 20 idle ticks, no edits |
| shell128 | northstar | 2 | 0.1426 | 0.1343~0.1509 | 1 | 0.1214 | 2 | 0 | 1 | leak: visited=3392 queueLeft=704 cap=4096 [early-out: queue non-empty and visited+queue>=cap] / 20 idle ticks, no edits |
| shell128 | adastra | 2 | 0.6217 | 0.5615~0.6818 | 1 | 0.6217 | 0 | 0 | 0 | limit 6000 reached; scan truncated; no sealed verdict / 20 idle ticks, no edits |
| shell128 | beyondoxygen | 2 | 0.0000 | 0.0000~0.0000 | 0 | 0.0000 | 0 | 0 | 0 | bake failed: newBlocks=2051 >= LIMIT 2048; hermetic=false / 20 idle ticks, no edits |
| shell128 | naive | 2 | 0.0000 | 0.0000~0.0000 | 0 | 0.0000 | 0 | 1 | 1 | sealed: visited=2000376 cells, all inside original interior / 20 idle ticks, no edits |
| shell200 | starbeam | 2 | 0.0000 | 0.0000~0.0000 | 0 | 0.0000 | 0 | 1 | 1 | baseline index built (unrecorded setup) / 20 idle ticks, no edits |
| shell200 | gc5 | 2 | 0.0510 | 0.0495~0.0524 | 1 | 0.0510 | 0 | 0 | 0 | not sealed: blocks=1025 > cap 1024; queue non-empty / 20 idle ticks, no edits |
| shell200 | northstar | 2 | 0.1629 | 0.1407~0.1851 | 1 | 0.1335 | 2 | 0 | 1 | leak: visited=3392 queueLeft=704 cap=4096 [early-out: queue non-empty and visited+queue>=cap] / 20 idle ticks, no edits |
| shell200 | adastra | 2 | 0.5409 | 0.5140~0.5677 | 1 | 0.5409 | 0 | 0 | 0 | limit 6000 reached; scan truncated; no sealed verdict / 20 idle ticks, no edits |
| shell200 | beyondoxygen | 2 | 0.0000 | 0.0000~0.0000 | 0 | 0.0000 | 0 | 0 | 0 | bake failed: newBlocks=2051 >= LIMIT 2048; hermetic=false / 20 idle ticks, no edits |
| shell200 | naive | 2 | 0.0000 | 0.0000~0.0000 | 0 | 0.0000 | 0 | 1 | 1 | sealed: visited=7762392 cells, all inside original interior / 20 idle ticks, no edits |
| hall_x | starbeam | 3 | 0.0000 | 0.0000~0.0000 | 0 | 0.0000 | 0 | 1 | 1 | baseline index built (unrecorded setup) / 20 idle ticks, no edits |
| hall_x | gc5 | 3 | 0.0466 | 0.0461~0.0467 | 1 | 0.0466 | 0 | 0 | 0 | not sealed: blocks=1025 > cap 1024; queue non-empty / 20 idle ticks, no edits |
| hall_x | northstar | 3 | 0.2987 | 0.2796~0.5191 | 1 | 0.1487 | 6 | 1 | 1 | sealed: visited=3087 <= cap 4096 / 20 idle ticks, no edits |
| hall_x | adastra | 3 | 0.2049 | 0.1893~0.2163 | 1 | 0.2049 | 0 | 0 | 1 | queue exhausted; filled=3087 (< limit 6000); no sealed verdict / 20 idle ticks, no edits |
| hall_x | beyondoxygen | 3 | 0.0000 | 0.0000~0.0000 | 0 | 0.0000 | 0 | 0 | 0 | bake failed: newBlocks=2048 >= LIMIT 2048; hermetic=false / 20 idle ticks, no edits |
| hall_x | naive | 3 | 0.0000 | 0.0000~0.0000 | 0 | 0.0000 | 0 | 1 | 1 | sealed: visited=3087 cells, all inside original interior / 20 idle ticks, no edits |
| hall_y | starbeam | 3 | 0.0000 | 0.0000~0.0000 | 0 | 0.0000 | 0 | 1 | 1 | baseline index built (unrecorded setup) / 20 idle ticks, no edits |
| hall_y | gc5 | 3 | 0.0748 | 0.0631~0.0900 | 1 | 0.0748 | 0 | 0 | 0 | not sealed: blocks=1025 > cap 1024; queue non-empty / 20 idle ticks, no edits |
| hall_y | northstar | 3 | 0.2985 | 0.2773~0.3937 | 1 | 0.1438 | 6 | 1 | 1 | sealed: visited=3087 <= cap 4096 / 20 idle ticks, no edits |
| hall_y | adastra | 3 | 0.2178 | 0.2087~0.2394 | 1 | 0.2178 | 0 | 0 | 1 | queue exhausted; filled=3087 (< limit 6000); no sealed verdict / 20 idle ticks, no edits |
| hall_y | beyondoxygen | 3 | 0.0000 | 0.0000~0.0000 | 0 | 0.0000 | 0 | 0 | 0 | bake failed: newBlocks=2048 >= LIMIT 2048; hermetic=false / 20 idle ticks, no edits |
| hall_y | naive | 3 | 0.0000 | 0.0000~0.0000 | 0 | 0.0000 | 0 | 1 | 1 | sealed: visited=3087 cells, all inside original interior / 20 idle ticks, no edits |
| hall_z | starbeam | 3 | 0.0000 | 0.0000~0.0000 | 0 | 0.0000 | 0 | 1 | 1 | baseline index built (unrecorded setup) / 20 idle ticks, no edits |
| hall_z | gc5 | 3 | 0.0550 | 0.0537~0.0574 | 1 | 0.0550 | 0 | 0 | 0 | not sealed: blocks=1025 > cap 1024; queue non-empty / 20 idle ticks, no edits |
| hall_z | northstar | 3 | 0.2937 | 0.2888~0.3027 | 1 | 0.1461 | 6 | 1 | 1 | sealed: visited=3087 <= cap 4096 / 20 idle ticks, no edits |
| hall_z | adastra | 3 | 0.2286 | 0.2250~0.2455 | 1 | 0.2286 | 0 | 0 | 1 | queue exhausted; filled=3087 (< limit 6000); no sealed verdict / 20 idle ticks, no edits |
| hall_z | beyondoxygen | 3 | 0.0000 | 0.0000~0.0000 | 0 | 0.0000 | 0 | 0 | 0 | bake failed: newBlocks=2048 >= LIMIT 2048; hermetic=false / 20 idle ticks, no edits |
| hall_z | naive | 3 | 0.0000 | 0.0000~0.0000 | 0 | 0.0000 | 0 | 1 | 1 | sealed: visited=3087 cells, all inside original interior / 20 idle ticks, no edits |
| sphere9 | starbeam | 3 | 0.0000 | 0.0000~0.0000 | 0 | 0.0000 | 0 | 1 | 1 | baseline index built (unrecorded setup) / 20 idle ticks, no edits |
| sphere9 | gc5 | 3 | 0.0518 | 0.0489~0.0541 | 1 | 0.0518 | 0 | 0 | 0 | not sealed: blocks=1025 > cap 1024; queue non-empty / 20 idle ticks, no edits |
| sphere9 | northstar | 3 | 0.3907 | 0.3897~0.3910 | 1 | 0.2174 | 5 | 1 | 1 | sealed: visited=3071 <= cap 4096 / 20 idle ticks, no edits |
| sphere9 | adastra | 3 | 0.2157 | 0.2057~0.2248 | 1 | 0.2157 | 0 | 0 | 1 | queue exhausted; filled=3071 (< limit 6000); no sealed verdict / 20 idle ticks, no edits |
| sphere9 | beyondoxygen | 3 | 0.0000 | 0.0000~0.0000 | 0 | 0.0000 | 0 | 0 | 0 | bake failed: newBlocks=2048 >= LIMIT 2048; hermetic=false / 20 idle ticks, no edits |
| sphere9 | naive | 3 | 0.0000 | 0.0000~0.0000 | 0 | 0.0000 | 0 | 1 | 1 | sealed: visited=3071 cells, all inside original interior / 20 idle ticks, no edits |
| utube | starbeam | 3 | 0.0000 | 0.0000~0.0000 | 0 | 0.0000 | 0 | 1 | 1 | baseline index built (unrecorded setup) / 20 idle ticks, no edits |
| utube | gc5 | 3 | 0.0316 | 0.0306~0.0320 | 1 | 0.0316 | 0 | 1 | 1 | sealed: blocks=675 <= cap 1024 / 20 idle ticks, no edits |
| utube | northstar | 3 | 0.2233 | 0.1393~0.2392 | 1 | 0.2233 | 0 | 1 | 1 | sealed: visited=675 <= cap 4096 / 20 idle ticks, no edits |
| utube | adastra | 3 | 0.0471 | 0.0461~0.0542 | 1 | 0.0471 | 0 | 0 | 1 | queue exhausted; filled=675 (< limit 6000); no sealed verdict / 20 idle ticks, no edits |
| utube | beyondoxygen | 3 | 0.0000 | 0.0000~0.0000 | 0 | 0.0000 | 0 | 1 | 1 | bake ok: newBlocks=674 (< LIMIT 2048); hermetic=true / 20 idle ticks, no edits |
| utube | naive | 3 | 0.0000 | 0.0000~0.0000 | 0 | 0.0000 | 0 | 1 | 1 | sealed: visited=675 cells, all inside original interior / 20 idle ticks, no edits |
| net4 | starbeam | 3 | 0.0000 | 0.0000~0.0000 | 0 | 0.0000 | 0 | 1 | 1 | baseline index built (unrecorded setup) / 20 idle ticks, no edits |
| net4 | gc5 | 3 | 0.1349 | 0.1324~0.2436 | 1 | 0.1349 | 0 | 0 | 0 | not sealed: blocks=1025 > cap 1024; queue non-empty / 20 idle ticks, no edits |
| net4 | northstar | 3 | 0.4189 | 0.4133~0.4303 | 1 | 0.2220 | 3 | 1 | 1 | sealed: visited=2808 <= cap 4096 / 20 idle ticks, no edits |
| net4 | adastra | 3 | 0.2004 | 0.1923~0.2013 | 1 | 0.2004 | 0 | 0 | 1 | queue exhausted; filled=2808 (< limit 6000); no sealed verdict / 20 idle ticks, no edits |
| net4 | beyondoxygen | 3 | 0.0000 | 0.0000~0.0000 | 0 | 0.0000 | 0 | 0 | 0 | bake failed: newBlocks=2048 >= LIMIT 2048; hermetic=false / 20 idle ticks, no edits |
| net4 | naive | 3 | 0.0000 | 0.0000~0.0000 | 0 | 0.0000 | 0 | 1 | 1 | sealed: visited=2808 cells, all inside original interior / 20 idle ticks, no edits |
| dumbbell | starbeam | 3 | 0.0000 | 0.0000~0.0000 | 0 | 0.0000 | 0 | 1 | 1 | baseline index built (unrecorded setup) / 20 idle ticks, no edits |
| dumbbell | gc5 | 3 | 0.0666 | 0.0576~0.1163 | 1 | 0.0666 | 0 | 1 | 1 | sealed: blocks=892 <= cap 1024 / 20 idle ticks, no edits |
| dumbbell | northstar | 3 | 0.0954 | 0.0920~0.0955 | 1 | 0.0954 | 0 | 1 | 1 | sealed: visited=892 <= cap 4096 / 20 idle ticks, no edits |
| dumbbell | adastra | 3 | 0.0716 | 0.0664~0.0861 | 1 | 0.0716 | 0 | 0 | 1 | queue exhausted; filled=892 (< limit 6000); no sealed verdict / 20 idle ticks, no edits |
| dumbbell | beyondoxygen | 3 | 0.0000 | 0.0000~0.0000 | 0 | 0.0000 | 0 | 1 | 1 | bake ok: newBlocks=891 (< LIMIT 2048); hermetic=true / 20 idle ticks, no edits |
| dumbbell | naive | 3 | 0.0000 | 0.0000~0.0000 | 0 | 0.0000 | 0 | 1 | 1 | sealed: visited=892 cells, all inside original interior / 20 idle ticks, no edits |

## 3. toggle_1（顶部中心蒙皮格：拆→补→循环；每 tick 1 编辑）

小几何 100 tick、大几何（box32/shell64/shell128/shell200）20 tick。`sealed_main` 是 main 最后 tick 的判定（周期性 runner 会有滞后），`sealed_end` 是 settle 后的判定。`per_edit` 用 total_ms / edits_total（含 settle 中的追赶扫描）。

| geometry | engine | runs | total_ms | range | main_ms | per_edit | p50 | p95 | steady20 | sealed_main | sealed_end | completed_end | rounds | settle_ticks | note |
|---|---|---|---|---|---|---|---|---|---|---|---|---|---|---|---|
| box5 | starbeam | 3 | 2.7791 | 1.9637~4.2163 | 2.7791 | 0.0278 | 0.0142 | 0.1146 | 0.5558 | 1 | 1 | 1 | 100 | 0 | toggles=1 +A=5 -A=0 groups=1 fallback=false / top-centre skin cell: remove on even ticks, restore on odd ticks; 100 tic… |
| box5 | gc5 | 3 | 1.1486 | 0.9819~1.2554 | 1.0994 | 0.0115 | 0.0000 | 0.0000 | 0.2199 | 0 | 1 | 1 | 6 | 1 | sealed: blocks=125 <= cap 1024 / top-centre skin cell: remove on even ticks, restore on odd ticks; 100 ticks |
| box5 | northstar | 3 | 3.6918 | 2.7897~4.6610 | 3.2308 | 0.0369 | 0.0000 | 0.1235 | 0.6462 |  | 1 | 1 | 5 | 26 | sealed: visited=125 <= cap 4096 / top-centre skin cell: remove on even ticks, restore on odd ticks; 100 ticks |
| box5 | adastra | 3 | 1.1156 | 1.0859~1.4425 | 1.0164 | 0.0112 | 0.0000 | 0.0000 | 0.2033 | 0 | 0 | 1 | 2 | 1 | queue exhausted; filled=125 (< limit 6000); no sealed verdict / top-centre skin cell: remove on even ticks, restore on … |
| box5 | beyondoxygen | 3 | 14.0027 | 11.1158~14.6947 | 13.9447 | 0.1400 | 0.1224 | 0.2781 | 2.7889 | 0 | 1 | 1 | 100 | 1 | bake ok: newBlocks=124 (< LIMIT 2048); hermetic=true / top-centre skin cell: remove on even ticks, restore on odd ticks… |
| box5 | naive | 3 | 0.1756 | 0.1462~0.9999 | 0.1756 | 0.0018 | 0.0012 | 0.0043 | 0.0351 | 1 | 1 | 1 | 100 | 0 | sealed: visited=125 cells, all inside original interior / top-centre skin cell: remove on even ticks, restore on odd ti… |
| box8 | starbeam | 3 | 1.0945 | 1.0889~1.1262 | 1.0945 | 0.0109 | 0.0102 | 0.0151 | 0.2189 | 1 | 1 | 1 | 100 | 0 | toggles=1 +A=8 -A=0 groups=1 fallback=false / top-centre skin cell: remove on even ticks, restore on odd ticks; 100 tic… |
| box8 | gc5 | 3 | 1.8443 | 0.9847~2.0238 | 1.7464 | 0.0184 | 0.0000 | 0.0000 | 0.3493 | 0 | 1 | 1 | 6 | 1 | sealed: blocks=512 <= cap 1024 / top-centre skin cell: remove on even ticks, restore on odd ticks; 100 ticks |
| box8 | northstar | 3 | 0.4708 | 0.4638~0.8048 | 0.3561 | 0.0047 | 0.0000 | 0.0099 | 0.0712 |  | 1 | 1 | 6 | 25 | sealed: visited=512 <= cap 4096 / top-centre skin cell: remove on even ticks, restore on odd ticks; 100 ticks |
| box8 | adastra | 3 | 1.1157 | 1.0520~1.1169 | 0.9250 | 0.0112 | 0.0000 | 0.0000 | 0.1850 | 0 | 0 | 1 | 2 | 1 | queue exhausted; filled=512 (< limit 6000); no sealed verdict / top-centre skin cell: remove on even ticks, restore on … |
| box8 | beyondoxygen | 3 | 7.5049 | 7.3288~8.3385 | 7.4631 | 0.0750 | 0.0670 | 0.1353 | 1.4926 | 0 | 1 | 1 | 100 | 1 | bake ok: newBlocks=511 (< LIMIT 2048); hermetic=true / top-centre skin cell: remove on even ticks, restore on odd ticks… |
| box8 | naive | 3 | 1.4236 | 0.3995~1.5519 | 1.4236 | 0.0142 | 0.0099 | 0.0274 | 0.2847 | 1 | 1 | 1 | 100 | 0 | sealed: visited=512 cells, all inside original interior / top-centre skin cell: remove on even ticks, restore on odd ti… |
| box10 | starbeam | 3 | 2.3063 | 2.2442~2.6711 | 2.3063 | 0.0231 | 0.0126 | 0.0493 | 0.4613 | 1 | 1 | 1 | 100 | 0 | toggles=1 +A=10 -A=0 groups=1 fallback=false / top-centre skin cell: remove on even ticks, restore on odd ticks; 100 ti… |
| box10 | gc5 | 3 | 0.6848 | 0.4040~0.7790 | 0.5385 | 0.0068 | 0.0000 | 0.0000 | 0.1077 | 0 | 1 | 1 | 6 | 1 | sealed: blocks=1000 <= cap 1024 / top-centre skin cell: remove on even ticks, restore on odd ticks; 100 ticks |
| box10 | northstar | 3 | 0.7867 | 0.7024~1.1381 | 0.6215 | 0.0079 | 0.0000 | 0.0226 | 0.1243 |  | 1 | 1 | 5 | 36 | sealed: visited=1000 <= cap 4096 / top-centre skin cell: remove on even ticks, restore on odd ticks; 100 ticks |
| box10 | adastra | 3 | 1.4863 | 1.4151~1.5993 | 1.1706 | 0.0149 | 0.0000 | 0.0000 | 0.2341 | 0 | 0 | 1 | 2 | 1 | queue exhausted; filled=1000 (< limit 6000); no sealed verdict / top-centre skin cell: remove on even ticks, restore on… |
| box10 | beyondoxygen | 3 | 9.7345 | 9.6807~10.0206 | 9.6187 | 0.0973 | 0.1018 | 0.1522 | 1.9237 | 0 | 1 | 1 | 100 | 1 | bake ok: newBlocks=999 (< LIMIT 2048); hermetic=true / top-centre skin cell: remove on even ticks, restore on odd ticks… |
| box10 | naive | 3 | 0.3545 | 0.3150~0.6150 | 0.3545 | 0.0035 | 0.0034 | 0.0036 | 0.0709 | 1 | 1 | 1 | 100 | 0 | sealed: visited=1000 cells, all inside original interior / top-centre skin cell: remove on even ticks, restore on odd t… |
| box12 | starbeam | 3 | 2.8302 | 2.3254~3.0438 | 2.8302 | 0.0283 | 0.0187 | 0.0480 | 0.5660 | 1 | 1 | 1 | 100 | 0 | toggles=1 +A=12 -A=0 groups=1 fallback=false / top-centre skin cell: remove on even ticks, restore on odd ticks; 100 ti… |
| box12 | gc5 | 3 | 0.3573 | 0.2961~0.3773 | 0.2665 | 0.0036 | 0.0000 | 0.0000 | 0.0533 | 0 | 0 | 0 | 6 | 1 | not sealed: blocks=1025 > cap 1024; queue non-empty / top-centre skin cell: remove on even ticks, restore on odd ticks;… |
| box12 | northstar | 3 | 0.7743 | 0.7101~0.7797 | 0.5944 | 0.0077 | 0.0000 | 0.0135 | 0.1189 | 1 | 1 | 1 | 4 | 17 | sealed: visited=1728 <= cap 4096 / top-centre skin cell: remove on even ticks, restore on odd ticks; 100 ticks |
| box12 | adastra | 3 | 0.7847 | 0.6768~0.9169 | 0.6583 | 0.0078 | 0.0000 | 0.0000 | 0.1317 | 0 | 0 | 1 | 2 | 1 | queue exhausted; filled=1728 (< limit 6000); no sealed verdict / top-centre skin cell: remove on even ticks, restore on… |
| box12 | beyondoxygen | 3 | 11.3998 | 10.8966~12.3640 | 11.2829 | 0.1140 | 0.1066 | 0.1502 | 2.2566 | 0 | 1 | 1 | 100 | 1 | bake ok: newBlocks=1727 (< LIMIT 2048); hermetic=true / top-centre skin cell: remove on even ticks, restore on odd tick… |
| box12 | naive | 3 | 0.5994 | 0.5638~0.6135 | 0.5994 | 0.0060 | 0.0057 | 0.0063 | 0.1199 | 1 | 1 | 1 | 100 | 0 | sealed: visited=1728 cells, all inside original interior / top-centre skin cell: remove on even ticks, restore on odd t… |
| box16 | starbeam | 3 | 3.3652 | 3.3252~3.9812 | 3.3652 | 0.0337 | 0.0186 | 0.0525 | 0.6730 | 1 | 1 | 1 | 100 | 0 | toggles=1 +A=16 -A=0 groups=1 fallback=false / top-centre skin cell: remove on even ticks, restore on odd ticks; 100 ti… |
| box16 | gc5 | 3 | 0.2658 | 0.2527~0.3391 | 0.2173 | 0.0027 | 0.0000 | 0.0000 | 0.0435 | 0 | 0 | 0 | 6 | 1 | not sealed: blocks=1025 > cap 1024; queue non-empty / top-centre skin cell: remove on even ticks, restore on odd ticks;… |
| box16 | northstar | 3 | 1.1117 | 1.0300~1.1527 | 0.5073 | 0.0111 | 0.0054 | 0.0134 | 0.1015 |  | 0 | 1 | 4 | 81 | leak: visited=4034 queueLeft=66 cap=4096 [early-out: queue non-empty and visited+queue>=cap] / top-centre skin cell: re… |
| box16 | adastra | 3 | 0.9291 | 0.8740~1.0609 | 0.5672 | 0.0093 | 0.0000 | 0.0000 | 0.1134 | 0 | 0 | 1 | 2 | 1 | queue exhausted; filled=4096 (< limit 6000); no sealed verdict / top-centre skin cell: remove on even ticks, restore on… |
| box16 | beyondoxygen | 3 | 8.6996 | 7.7651~8.7108 | 8.6305 | 0.0870 | 0.0743 | 0.1655 | 1.7261 | 0 | 0 | 0 | 100 | 1 | bake failed: newBlocks=2050 >= LIMIT 2048; hermetic=false / top-centre skin cell: remove on even ticks, restore on odd … |
| box16 | naive | 3 | 1.2036 | 1.1986~1.2925 | 1.2036 | 0.0120 | 0.0119 | 0.0128 | 0.2407 | 1 | 1 | 1 | 100 | 0 | sealed: visited=4096 cells, all inside original interior / top-centre skin cell: remove on even ticks, restore on odd t… |
| box18 | starbeam | 3 | 4.2437 | 2.6318~5.8315 | 4.2437 | 0.0424 | 0.0188 | 0.0490 | 0.8487 | 1 | 1 | 1 | 100 | 0 | toggles=1 +A=18 -A=0 groups=1 fallback=false / top-centre skin cell: remove on even ticks, restore on odd ticks; 100 ti… |
| box18 | gc5 | 3 | 0.2618 | 0.2614~0.4268 | 0.2240 | 0.0026 | 0.0000 | 0.0000 | 0.0448 | 0 | 0 | 0 | 6 | 1 | not sealed: blocks=1025 > cap 1024; queue non-empty / top-centre skin cell: remove on even ticks, restore on odd ticks;… |
| box18 | northstar | 3 | 0.7464 | 0.6769~0.7925 | 0.3954 | 0.0075 | 0.0041 | 0.0108 | 0.0791 |  | 0 | 1 | 4 | 59 | leak: visited=3684 queueLeft=484 cap=4096 [early-out: queue non-empty and visited+queue>=cap] / top-centre skin cell: r… |
| box18 | adastra | 3 | 1.2261 | 1.1603~1.5554 | 0.6045 | 0.0123 | 0.0000 | 0.0000 | 0.1209 | 0 | 0 | 1 | 2 | 1 | queue exhausted; filled=5832 (< limit 6000); no sealed verdict / top-centre skin cell: remove on even ticks, restore on… |
| box18 | beyondoxygen | 3 | 7.7666 | 7.5185~8.5421 | 7.7014 | 0.0777 | 0.0682 | 0.1267 | 1.5403 | 0 | 0 | 0 | 100 | 1 | bake failed: newBlocks=2048 >= LIMIT 2048; hermetic=false / top-centre skin cell: remove on even ticks, restore on odd … |
| box18 | naive | 3 | 1.7598 | 1.7034~1.7755 | 1.7598 | 0.0176 | 0.0174 | 0.0190 | 0.3520 | 1 | 1 | 1 | 100 | 0 | sealed: visited=5832 cells, all inside original interior / top-centre skin cell: remove on even ticks, restore on odd t… |
| box32 | starbeam | 2 | 7.4712 | 4.7548~10.1877 | 7.4712 | 0.3736 | 0.0250 | 0.0726 | 7.4712 | 1 | 1 | 1 | 20 | 0 | toggles=1 +A=32 -A=0 groups=1 fallback=false / top-centre skin cell: remove on even ticks, restore on odd ticks; 20 tic… |
| box32 | gc5 | 2 | 0.0922 | 0.0909~0.0934 | 0.0482 | 0.0046 | 0.0000 | 0.0000 | 0.0482 | 0 | 0 | 0 | 2 | 1 | not sealed: blocks=1025 > cap 1024; queue non-empty / top-centre skin cell: remove on even ticks, restore on odd ticks;… |
| box32 | northstar | 2 | 0.2882 | 0.2535~0.3228 | 0.1272 | 0.0144 | 0.0058 | 0.0102 | 0.1272 |  | 0 | 1 | 2 | 43 | leak: visited=3392 queueLeft=704 cap=4096 [early-out: queue non-empty and visited+queue>=cap] / top-centre skin cell: r… |
| box32 | adastra | 2 | 1.0509 | 1.0108~1.0910 | 0.5204 | 0.0525 | 0.0000 | 0.0000 | 0.5204 | 0 | 0 | 0 | 2 | 81 | limit 6000 reached; scan truncated; no sealed verdict / top-centre skin cell: remove on even ticks, restore on odd tick… |
| box32 | beyondoxygen | 2 | 1.4855 | 1.3866~1.5844 | 1.3932 | 0.0743 | 0.0671 | 0.0960 | 1.3932 | 0 | 0 | 0 | 20 | 1 | bake failed: newBlocks=2051 >= LIMIT 2048; hermetic=false / top-centre skin cell: remove on even ticks, restore on odd … |
| box32 | naive | 2 | 2.0092 | 1.9525~2.0658 | 2.0092 | 0.1005 | 0.0985 | 0.1073 | 2.0092 | 1 | 1 | 1 | 20 | 0 | sealed: visited=32768 cells, all inside original interior / top-centre skin cell: remove on even ticks, restore on odd … |
| shell64 | starbeam | 2 | 63.2657 | 60.6244~65.9070 | 63.2657 | 3.1633 | 0.2272 | 6.6720 | 63.2657 | 1 | 1 | 1 | 20 | 0 | toggles=1 +A=62 -A=0 groups=1 fallback=false / top-centre skin cell: remove on even ticks, restore on odd ticks; 20 tic… |
| shell64 | gc5 | 2 | 0.0973 | 0.0961~0.0985 | 0.0507 | 0.0049 | 0.0000 | 0.0000 | 0.0507 | 0 | 0 | 0 | 2 | 1 | not sealed: blocks=1025 > cap 1024; queue non-empty / top-centre skin cell: remove on even ticks, restore on odd ticks;… |
| shell64 | northstar | 2 | 0.2750 | 0.2529~0.2970 | 0.1234 | 0.0137 | 0.0060 | 0.0087 | 0.1234 |  | 0 | 1 | 2 | 43 | leak: visited=3392 queueLeft=704 cap=4096 [early-out: queue non-empty and visited+queue>=cap] / top-centre skin cell: r… |
| shell64 | adastra | 2 | 1.1367 | 1.0606~1.2128 | 0.5884 | 0.0568 | 0.0000 | 0.0000 | 0.5884 | 0 | 0 | 0 | 2 | 81 | limit 6000 reached; scan truncated; no sealed verdict / top-centre skin cell: remove on even ticks, restore on odd tick… |
| shell64 | beyondoxygen | 2 | 1.6281 | 1.5017~1.7545 | 1.5522 | 0.0814 | 0.0725 | 0.1282 | 1.5522 | 0 | 0 | 0 | 20 | 1 | bake failed: newBlocks=2051 >= LIMIT 2048; hermetic=false / top-centre skin cell: remove on even ticks, restore on odd … |
| shell64 | naive | 2 | 15.8615 | 15.6378~16.0851 | 15.8615 | 0.7931 | 0.7532 | 1.0100 | 15.8615 | 1 | 1 | 1 | 20 | 0 | sealed: visited=238328 cells, all inside original interior / top-centre skin cell: remove on even ticks, restore on odd… |
| shell128 | starbeam | 2 | 390.9629 | 385.9256~396.0001 | 390.9629 | 19.5481 | 0.2835 | 41.0866 | 390.9629 | 1 | 1 | 1 | 20 | 0 | toggles=1 +A=126 -A=0 groups=1 fallback=false / top-centre skin cell: remove on even ticks, restore on odd ticks; 20 ti… |
| shell128 | gc5 | 2 | 0.1018 | 0.0989~0.1047 | 0.0532 | 0.0051 | 0.0000 | 0.0000 | 0.0532 | 0 | 0 | 0 | 2 | 1 | not sealed: blocks=1025 > cap 1024; queue non-empty / top-centre skin cell: remove on even ticks, restore on odd ticks;… |
| shell128 | northstar | 2 | 0.2658 | 0.2653~0.2662 | 0.1062 | 0.0133 | 0.0052 | 0.0077 | 0.1062 |  | 0 | 1 | 2 | 43 | leak: visited=3392 queueLeft=704 cap=4096 [early-out: queue non-empty and visited+queue>=cap] / top-centre skin cell: r… |
| shell128 | adastra | 2 | 1.0633 | 1.0371~1.0896 | 0.5212 | 0.0532 | 0.0000 | 0.0000 | 0.5212 | 0 | 0 | 0 | 2 | 81 | limit 6000 reached; scan truncated; no sealed verdict / top-centre skin cell: remove on even ticks, restore on odd tick… |
| shell128 | beyondoxygen | 2 | 1.4694 | 1.4090~1.5298 | 1.4028 | 0.0735 | 0.0665 | 0.0978 | 1.4028 | 0 | 0 | 0 | 20 | 1 | bake failed: newBlocks=2051 >= LIMIT 2048; hermetic=false / top-centre skin cell: remove on even ticks, restore on odd … |
| shell128 | naive | 2 | 326.7118 | 316.4263~336.9972 | 326.7118 | 16.3356 | 15.8936 | 18.4731 | 326.7118 | 1 | 1 | 1 | 20 | 0 | sealed: visited=2000376 cells, all inside original interior / top-centre skin cell: remove on even ticks, restore on od… |
| shell200 | starbeam | 2 | 1412.7678 | 1337.8927~1487.6428 | 1412.7678 | 70.6384 | 0.5885 | 147.5182 | 1412.7678 | 1 | 1 | 1 | 20 | 0 | toggles=1 +A=198 -A=0 groups=1 fallback=false / top-centre skin cell: remove on even ticks, restore on odd ticks; 20 ti… |
| shell200 | gc5 | 2 | 0.1423 | 0.0984~0.1862 | 0.0733 | 0.0071 | 0.0000 | 0.0000 | 0.0733 | 0 | 0 | 0 | 2 | 1 | not sealed: blocks=1025 > cap 1024; queue non-empty / top-centre skin cell: remove on even ticks, restore on odd ticks;… |
| shell200 | northstar | 2 | 0.2853 | 0.2821~0.2884 | 0.1228 | 0.0143 | 0.0058 | 0.0088 | 0.1228 |  | 0 | 1 | 2 | 43 | leak: visited=3392 queueLeft=704 cap=4096 [early-out: queue non-empty and visited+queue>=cap] / top-centre skin cell: r… |
| shell200 | adastra | 2 | 1.0683 | 1.0555~1.0811 | 0.5445 | 0.0534 | 0.0000 | 0.0000 | 0.5445 | 0 | 0 | 0 | 2 | 81 | limit 6000 reached; scan truncated; no sealed verdict / top-centre skin cell: remove on even ticks, restore on odd tick… |
| shell200 | beyondoxygen | 2 | 1.5000 | 1.4557~1.5444 | 1.4368 | 0.0750 | 0.0698 | 0.1062 | 1.4368 | 0 | 0 | 0 | 20 | 1 | bake failed: newBlocks=2051 >= LIMIT 2048; hermetic=false / top-centre skin cell: remove on even ticks, restore on odd … |
| shell200 | naive | 2 | 3361.7247 | 3359.2130~3364.2363 | 3361.7247 | 168.0862 | 163.3289 | 181.1723 | 3361.7247 | 1 | 1 | 1 | 20 | 0 | sealed: visited=7762392 cells, all inside original interior / top-centre skin cell: remove on even ticks, restore on od… |
| hall_x | starbeam | 3 | 9.9102 | 9.0471~13.4925 | 9.9102 | 0.0991 | 0.0717 | 0.2054 | 1.9820 | 1 | 1 | 1 | 100 | 0 | toggles=1 +A=7 -A=0 groups=1 fallback=false / top-centre skin cell: remove on even ticks, restore on odd ticks; 100 tic… |
| hall_x | gc5 | 3 | 0.2823 | 0.2809~0.5652 | 0.2402 | 0.0028 | 0.0000 | 0.0000 | 0.0480 | 0 | 0 | 0 | 6 | 1 | not sealed: blocks=1025 > cap 1024; queue non-empty / top-centre skin cell: remove on even ticks, restore on odd ticks;… |
| hall_x | northstar | 3 | 1.0941 | 1.0309~1.4412 | 0.6779 | 0.0109 | 0.0056 | 0.0145 | 0.1356 |  | 1 | 1 | 4 | 59 | sealed: visited=3087 <= cap 4096 / top-centre skin cell: remove on even ticks, restore on odd ticks; 100 ticks |
| hall_x | adastra | 3 | 0.9020 | 0.8477~1.0171 | 0.6296 | 0.0090 | 0.0000 | 0.0000 | 0.1259 | 0 | 0 | 1 | 2 | 1 | queue exhausted; filled=3087 (< limit 6000); no sealed verdict / top-centre skin cell: remove on even ticks, restore on… |
| hall_x | beyondoxygen | 3 | 40.5373 | 36.8974~44.7270 | 40.3282 | 0.4054 | 0.4541 | 0.6475 | 8.0656 | 0 | 0 | 0 | 100 | 1 | bake failed: newBlocks=2048 >= LIMIT 2048; hermetic=false / top-centre skin cell: remove on even ticks, restore on odd … |
| hall_x | naive | 3 | 1.0614 | 1.0017~1.4624 | 1.0614 | 0.0106 | 0.0100 | 0.0124 | 0.2123 | 1 | 1 | 1 | 100 | 0 | sealed: visited=3087 cells, all inside original interior / top-centre skin cell: remove on even ticks, restore on odd t… |
| hall_y | starbeam | 3 | 23.9473 | 18.0321~26.7013 | 23.9473 | 0.2395 | 0.2152 | 0.4033 | 4.7895 | 1 | 1 | 1 | 100 | 0 | toggles=1 +A=63 -A=0 groups=1 fallback=false / top-centre skin cell: remove on even ticks, restore on odd ticks; 100 ti… |
| hall_y | gc5 | 3 | 0.4565 | 0.3383~0.5351 | 0.4091 | 0.0046 | 0.0000 | 0.0000 | 0.0818 | 0 | 0 | 0 | 6 | 1 | not sealed: blocks=1025 > cap 1024; queue non-empty / top-centre skin cell: remove on even ticks, restore on odd ticks;… |
| hall_y | northstar | 3 | 1.1155 | 1.0004~1.7377 | 0.6211 | 0.0112 | 0.0059 | 0.0145 | 0.1242 |  | 1 | 1 | 4 | 65 | sealed: visited=3087 <= cap 4096 / top-centre skin cell: remove on even ticks, restore on odd ticks; 100 ticks |
| hall_y | adastra | 3 | 0.8036 | 0.8014~0.8054 | 0.5598 | 0.0080 | 0.0000 | 0.0000 | 0.1120 | 0 | 0 | 1 | 2 | 1 | queue exhausted; filled=3087 (< limit 6000); no sealed verdict / top-centre skin cell: remove on even ticks, restore on… |
| hall_y | beyondoxygen | 3 | 12.2158 | 11.4258~14.7230 | 12.1009 | 0.1222 | 0.1109 | 0.1799 | 2.4202 | 0 | 0 | 0 | 100 | 1 | bake failed: newBlocks=2048 >= LIMIT 2048; hermetic=false / top-centre skin cell: remove on even ticks, restore on odd … |
| hall_y | naive | 3 | 1.4981 | 0.9012~2.0032 | 1.4981 | 0.0150 | 0.0092 | 0.0222 | 0.2996 | 1 | 1 | 1 | 100 | 0 | sealed: visited=3087 cells, all inside original interior / top-centre skin cell: remove on even ticks, restore on odd t… |
| hall_z | starbeam | 3 | 7.6536 | 6.8352~8.3270 | 7.6536 | 0.0765 | 0.0399 | 0.1125 | 1.5307 | 1 | 1 | 1 | 100 | 0 | toggles=1 +A=7 -A=0 groups=1 fallback=false / top-centre skin cell: remove on even ticks, restore on odd ticks; 100 tic… |
| hall_z | gc5 | 3 | 0.4215 | 0.3369~0.7247 | 0.3590 | 0.0042 | 0.0000 | 0.0000 | 0.0718 | 0 | 0 | 0 | 6 | 1 | not sealed: blocks=1025 > cap 1024; queue non-empty / top-centre skin cell: remove on even ticks, restore on odd ticks;… |
| hall_z | northstar | 3 | 0.9954 | 0.9583~1.0882 | 0.6104 | 0.0100 | 0.0056 | 0.0130 | 0.1221 |  | 1 | 1 | 4 | 59 | sealed: visited=3087 <= cap 4096 / top-centre skin cell: remove on even ticks, restore on odd ticks; 100 ticks |
| hall_z | adastra | 3 | 0.8400 | 0.8089~0.8486 | 0.5908 | 0.0084 | 0.0000 | 0.0000 | 0.1182 | 0 | 0 | 1 | 2 | 1 | queue exhausted; filled=3087 (< limit 6000); no sealed verdict / top-centre skin cell: remove on even ticks, restore on… |
| hall_z | beyondoxygen | 3 | 10.6896 | 10.3455~10.9676 | 10.5964 | 0.1069 | 0.1035 | 0.1256 | 2.1193 | 0 | 0 | 0 | 100 | 1 | bake failed: newBlocks=2048 >= LIMIT 2048; hermetic=false / top-centre skin cell: remove on even ticks, restore on odd … |
| hall_z | naive | 3 | 1.9688 | 1.9653~2.1346 | 1.9688 | 0.0197 | 0.0215 | 0.0229 | 0.3938 | 1 | 1 | 1 | 100 | 0 | sealed: visited=3087 cells, all inside original interior / top-centre skin cell: remove on even ticks, restore on odd t… |
| sphere9 | starbeam | 3 | 9.7454 | 5.4136~13.7420 | 9.7454 | 0.0975 | 0.0570 | 0.2086 | 1.9491 | 1 | 1 | 1 | 100 | 0 | toggles=1 +A=19 -A=0 groups=1 fallback=false / top-centre skin cell: remove on even ticks, restore on odd ticks; 100 ti… |
| sphere9 | gc5 | 3 | 0.2778 | 0.2609~0.6099 | 0.2401 | 0.0028 | 0.0000 | 0.0000 | 0.0480 | 0 | 0 | 0 | 6 | 1 | not sealed: blocks=1025 > cap 1024; queue non-empty / top-centre skin cell: remove on even ticks, restore on odd ticks;… |
| sphere9 | northstar | 3 | 1.5310 | 1.4478~1.5951 | 0.8649 | 0.0153 | 0.0086 | 0.0185 | 0.1730 |  | 1 | 1 | 4 | 57 | sealed: visited=3071 <= cap 4096 / top-centre skin cell: remove on even ticks, restore on odd ticks; 100 ticks |
| sphere9 | adastra | 3 | 0.7831 | 0.7749~0.8010 | 0.5572 | 0.0078 | 0.0000 | 0.0000 | 0.1114 | 0 | 0 | 1 | 2 | 1 | queue exhausted; filled=3071 (< limit 6000); no sealed verdict / top-centre skin cell: remove on even ticks, restore on… |
| sphere9 | beyondoxygen | 3 | 7.2002 | 6.5049~7.4999 | 7.1335 | 0.0720 | 0.0636 | 0.1034 | 1.4267 | 0 | 0 | 0 | 100 | 1 | bake failed: newBlocks=2048 >= LIMIT 2048; hermetic=false / top-centre skin cell: remove on even ticks, restore on odd … |
| sphere9 | naive | 3 | 0.9414 | 0.9249~1.9526 | 0.9414 | 0.0094 | 0.0092 | 0.0107 | 0.1883 | 1 | 1 | 1 | 100 | 0 | sealed: visited=3071 cells, all inside original interior / top-centre skin cell: remove on even ticks, restore on odd t… |
| utube | starbeam | 3 | 9.2946 | 8.6970~11.3921 | 9.2946 | 0.0929 | 0.0708 | 0.2350 | 1.8589 | 1 | 1 | 1 | 100 | 0 | toggles=1 +A=27 -A=0 groups=1 fallback=false / top-centre skin cell: remove on even ticks, restore on odd ticks; 100 ti… |
| utube | gc5 | 3 | 0.8126 | 0.7093~1.3979 | 0.7314 | 0.0081 | 0.0000 | 0.0000 | 0.1463 | 0 | 1 | 1 | 6 | 1 | sealed: blocks=675 <= cap 1024 / top-centre skin cell: remove on even ticks, restore on odd ticks; 100 ticks |
| utube | northstar | 3 | 0.8485 | 0.8024~0.8943 | 0.7057 | 0.0085 | 0.0061 | 0.0232 | 0.1411 |  | 1 | 1 | 4 | 33 | sealed: visited=675 <= cap 4096 / top-centre skin cell: remove on even ticks, restore on odd ticks; 100 ticks |
| utube | adastra | 3 | 0.6510 | 0.6399~0.6686 | 0.5924 | 0.0065 | 0.0000 | 0.0000 | 0.1185 | 0 | 0 | 1 | 2 | 1 | queue exhausted; filled=675 (< limit 6000); no sealed verdict / top-centre skin cell: remove on even ticks, restore on … |
| utube | beyondoxygen | 3 | 7.6802 | 7.4666~7.7574 | 7.6395 | 0.0768 | 0.0599 | 0.1402 | 1.5279 | 0 | 1 | 1 | 100 | 1 | bake ok: newBlocks=674 (< LIMIT 2048); hermetic=true / top-centre skin cell: remove on even ticks, restore on odd ticks… |
| utube | naive | 3 | 0.3016 | 0.2916~0.4569 | 0.3016 | 0.0030 | 0.0029 | 0.0033 | 0.0603 | 1 | 1 | 1 | 100 | 0 | sealed: visited=675 cells, all inside original interior / top-centre skin cell: remove on even ticks, restore on odd ti… |
| net4 | starbeam | 3 | 6.0869 | 5.0722~6.3920 | 6.0869 | 0.0609 | 0.0285 | 0.0974 | 1.2174 | 1 | 1 | 1 | 100 | 0 | toggles=1 +A=7 -A=0 groups=1 fallback=false / top-centre skin cell: remove on even ticks, restore on odd ticks; 100 tic… |
| net4 | gc5 | 3 | 0.9681 | 0.8154~1.6118 | 0.8334 | 0.0097 | 0.0000 | 0.0000 | 0.1667 | 0 | 0 | 0 | 6 | 1 | not sealed: blocks=1025 > cap 1024; queue non-empty / top-centre skin cell: remove on even ticks, restore on odd ticks;… |
| net4 | northstar | 3 | 1.8619 | 1.3876~2.1191 | 1.0059 | 0.0186 | 0.0089 | 0.0167 | 0.2012 |  | 1 | 1 | 4 | 49 | sealed: visited=2808 <= cap 4096 / top-centre skin cell: remove on even ticks, restore on odd ticks; 100 ticks |
| net4 | adastra | 3 | 0.7835 | 0.7516~0.8278 | 0.5594 | 0.0078 | 0.0000 | 0.0000 | 0.1119 | 0 | 0 | 1 | 2 | 1 | queue exhausted; filled=2808 (< limit 6000); no sealed verdict / top-centre skin cell: remove on even ticks, restore on… |
| net4 | beyondoxygen | 3 | 14.5991 | 13.7574~15.1629 | 14.4738 | 0.1460 | 0.1362 | 0.1943 | 2.8948 | 0 | 0 | 0 | 100 | 1 | bake failed: newBlocks=2048 >= LIMIT 2048; hermetic=false / top-centre skin cell: remove on even ticks, restore on odd … |
| net4 | naive | 3 | 1.1948 | 0.9588~2.1825 | 1.1948 | 0.0119 | 0.0101 | 0.0251 | 0.2390 | 1 | 1 | 1 | 100 | 0 | sealed: visited=2808 cells, all inside original interior / top-centre skin cell: remove on even ticks, restore on odd t… |
| dumbbell | starbeam | 3 | 2.6250 | 2.3964~3.6588 | 2.6250 | 0.0263 | 0.0167 | 0.0558 | 0.5250 | 1 | 1 | 1 | 100 | 0 | toggles=1 +A=7 -A=0 groups=2 fallback=false / top-centre skin cell: remove on even ticks, restore on odd ticks; 100 tic… |
| dumbbell | gc5 | 3 | 0.3420 | 0.3077~0.7216 | 0.2926 | 0.0034 | 0.0000 | 0.0000 | 0.0585 | 0 | 1 | 1 | 6 | 1 | sealed: blocks=892 <= cap 1024 / top-centre skin cell: remove on even ticks, restore on odd ticks; 100 ticks |
| dumbbell | northstar | 3 | 0.8096 | 0.7919~0.8425 | 0.5388 | 0.0081 | 0.0000 | 0.0216 | 0.1078 |  | 1 | 1 | 5 | 48 | sealed: visited=892 <= cap 4096 / top-centre skin cell: remove on even ticks, restore on odd ticks; 100 ticks |
| dumbbell | adastra | 3 | 0.6234 | 0.6108~0.6415 | 0.5577 | 0.0062 | 0.0000 | 0.0000 | 0.1115 | 0 | 0 | 1 | 2 | 1 | queue exhausted; filled=892 (< limit 6000); no sealed verdict / top-centre skin cell: remove on even ticks, restore on … |
| dumbbell | beyondoxygen | 3 | 9.1401 | 8.9721~9.3014 | 9.0857 | 0.0914 | 0.1002 | 0.1427 | 1.8171 | 0 | 1 | 1 | 100 | 1 | bake ok: newBlocks=891 (< LIMIT 2048); hermetic=true / top-centre skin cell: remove on even ticks, restore on odd ticks… |
| dumbbell | naive | 3 | 0.7569 | 0.3286~0.7788 | 0.7569 | 0.0076 | 0.0073 | 0.0083 | 0.1514 | 1 | 1 | 1 | 100 | 0 | sealed: visited=892 cells, all inside original interior / top-centre skin cell: remove on even ticks, restore on odd ti… |

## 4. rate_sweep（每 tick r 个不同顶部蒙皮格 toggle；20 tick）

格子按 topSkin 顺序循环取（同 tick 内 r 个互不相同；跨 tick 循环复用）。`r=64` 时 Starbeam 一次 applyChanges 批处理；naive 每 edit tick 只重扫一次（不是 r 次）。

| geometry | param | engine | runs | total_ms | range | per_edit | p95 | rounds | sealed_end | completed_end | settle_ticks | note |
|---|---|---|---|---|---|---|---|---|---|---|---|---|
| box10 | r=1 | starbeam | 3 | 2.9437 | 2.4921~3.9853 | 0.1472 | 0.3780 | 20 | 0 | 1 | 0 | toggles=1 +A=0 -A=10 groups=1 fallback=false / r=1 distinct top skin cells toggled per tick; 20 ticks; topSkin=100 |
| box10 | r=1 | gc5 | 3 | 0.1856 | 0.1526~0.3010 | 0.0093 | 0.0000 | 2 | 0 | 0 | 1 | not sealed: blocks=1025 > cap 1024; queue non-empty / r=1 distinct top skin cells toggled per tick; 20 ticks; topSkin=100 |
| box10 | r=1 | northstar | 3 | 0.6525 | 0.6311~0.6926 | 0.0326 | 0.0228 | 2 | 0 | 1 | 49 | leak: visited=3670 queueLeft=598 cap=4096 [early-out: queue non-empty and visited+queue>=cap] / r=1 distinct top skin cells toggl… |
| box10 | r=1 | adastra | 3 | 2.0632 | 1.5875~2.4699 | 0.1032 | 0.0000 | 2 | 0 | 0 | 81 | limit 6000 reached; scan truncated; no sealed verdict / r=1 distinct top skin cells toggled per tick; 20 ticks; topSkin=100 |
| box10 | r=1 | beyondoxygen | 3 | 2.3066 | 2.2975~2.5806 | 0.1153 | 0.1440 | 20 | 0 | 0 | 1 | bake failed: newBlocks=2048 >= LIMIT 2048; hermetic=false / r=1 distinct top skin cells toggled per tick; 20 ticks; topSkin=100 |
| box10 | r=1 | naive | 3 | 0.1622 | 0.0737~0.1742 | 0.0081 | 0.0084 | 20 | 0 | 1 | 0 | leak: visited=1020 cells incl. outside original interior / PAD ring / r=1 distinct top skin cells toggled per tick; 20 ticks; top… |
| box10 | r=4 | starbeam | 3 | 4.8838 | 3.6595~6.1748 | 0.0610 | 0.5059 | 20 | 0 | 1 | 0 | toggles=4 +A=0 -A=40 groups=4 fallback=false / r=4 distinct top skin cells toggled per tick; 20 ticks; topSkin=100 |
| box10 | r=4 | gc5 | 3 | 0.2491 | 0.1901~0.3522 | 0.0031 | 0.0000 | 2 | 0 | 0 | 1 | not sealed: blocks=1025 > cap 1024; queue non-empty / r=4 distinct top skin cells toggled per tick; 20 ticks; topSkin=100 |
| box10 | r=4 | northstar | 3 | 0.5809 | 0.5798~0.6156 | 0.0073 | 0.0222 | 2 | 0 | 1 | 48 | leak: visited=3528 queueLeft=584 cap=4096 [early-out: queue non-empty and visited+queue>=cap] / r=4 distinct top skin cells toggl… |
| box10 | r=4 | adastra | 3 | 1.2356 | 1.1033~2.0384 | 0.0154 | 0.0000 | 2 | 0 | 0 | 81 | limit 6000 reached; scan truncated; no sealed verdict / r=4 distinct top skin cells toggled per tick; 20 ticks; topSkin=100 |
| box10 | r=4 | beyondoxygen | 3 | 2.2220 | 2.1976~2.5060 | 0.0278 | 0.1370 | 20 | 0 | 0 | 1 | bake failed: newBlocks=2048 >= LIMIT 2048; hermetic=false / r=4 distinct top skin cells toggled per tick; 20 ticks; topSkin=100 |
| box10 | r=4 | naive | 3 | 0.1599 | 0.1577~0.2363 | 0.0020 | 0.0155 | 20 | 0 | 1 | 0 | leak: visited=1080 cells incl. outside original interior / PAD ring / r=4 distinct top skin cells toggled per tick; 20 ticks; top… |
| box10 | r=16 | starbeam | 3 | 8.3294 | 7.4283~8.9201 | 0.0260 | 0.7712 | 20 | 0 | 1 | 0 | toggles=16 +A=160 -A=0 groups=1 fallback=false / r=16 distinct top skin cells toggled per tick; 20 ticks; topSkin=100 |
| box10 | r=16 | gc5 | 3 | 0.1388 | 0.1243~0.1462 | 0.0004 | 0.0000 | 2 | 0 | 0 | 1 | not sealed: blocks=1025 > cap 1024; queue non-empty / r=16 distinct top skin cells toggled per tick; 20 ticks; topSkin=100 |
| box10 | r=16 | northstar | 3 | 0.6495 | 0.6000~0.6756 | 0.0020 | 0.0225 | 2 | 0 | 1 | 47 | leak: visited=3546 queueLeft=602 cap=4096 [early-out: queue non-empty and visited+queue>=cap] / r=16 distinct top skin cells togg… |
| box10 | r=16 | adastra | 3 | 1.1727 | 1.1422~1.2123 | 0.0037 | 0.0000 | 2 | 0 | 0 | 81 | limit 6000 reached; scan truncated; no sealed verdict / r=16 distinct top skin cells toggled per tick; 20 ticks; topSkin=100 |
| box10 | r=16 | beyondoxygen | 3 | 2.5626 | 2.5308~2.6991 | 0.0080 | 0.1503 | 20 | 0 | 0 | 1 | bake failed: newBlocks=2048 >= LIMIT 2048; hermetic=false / r=16 distinct top skin cells toggled per tick; 20 ticks; topSkin=100 |
| box10 | r=16 | naive | 3 | 0.1818 | 0.0844~0.1878 | 0.0006 | 0.0101 | 20 | 0 | 1 | 0 | leak: visited=1080 cells incl. outside original interior / PAD ring / r=16 distinct top skin cells toggled per tick; 20 ticks; to… |
| box10 | r=64 | starbeam | 3 | 10.2532 | 9.6416~15.6158 | 0.0080 | 0.7505 | 20 | 0 | 1 | 0 | toggles=64 +A=0 -A=640 groups=4 fallback=false / r=64 distinct top skin cells toggled per tick; 20 ticks; topSkin=100 |
| box10 | r=64 | gc5 | 3 | 0.1263 | 0.1195~0.1872 | 0.0001 | 0.0000 | 2 | 0 | 0 | 1 | not sealed: blocks=1025 > cap 1024; queue non-empty / r=64 distinct top skin cells toggled per tick; 20 ticks; topSkin=100 |
| box10 | r=64 | northstar | 3 | 0.6600 | 0.6078~0.6742 | 0.0005 | 0.0231 | 2 | 0 | 1 | 47 | leak: visited=3528 queueLeft=584 cap=4096 [early-out: queue non-empty and visited+queue>=cap] / r=64 distinct top skin cells togg… |
| box10 | r=64 | adastra | 3 | 1.1836 | 1.1201~1.2606 | 0.0009 | 0.0000 | 2 | 0 | 0 | 81 | limit 6000 reached; scan truncated; no sealed verdict / r=64 distinct top skin cells toggled per tick; 20 ticks; topSkin=100 |
| box10 | r=64 | beyondoxygen | 3 | 2.6155 | 2.5568~2.8984 | 0.0020 | 0.1453 | 20 | 0 | 0 | 1 | bake failed: newBlocks=2048 >= LIMIT 2048; hermetic=false / r=64 distinct top skin cells toggled per tick; 20 ticks; topSkin=100 |
| box10 | r=64 | naive | 3 | 0.1558 | 0.0860~0.1765 | 0.0001 | 0.0081 | 20 | 0 | 1 | 0 | leak: visited=1080 cells incl. outside original interior / PAD ring / r=64 distinct top skin cells toggled per tick; 20 ticks; to… |
| box16 | r=1 | starbeam | 3 | 17.2733 | 15.1103~18.6938 | 0.8637 | 1.9287 | 20 | 0 | 1 | 0 | toggles=1 +A=0 -A=16 groups=1 fallback=false / r=1 distinct top skin cells toggled per tick; 20 ticks; topSkin=256 |
| box16 | r=1 | gc5 | 3 | 0.1016 | 0.0912~0.1090 | 0.0051 | 0.0000 | 2 | 0 | 0 | 1 | not sealed: blocks=1025 > cap 1024; queue non-empty / r=1 distinct top skin cells toggled per tick; 20 ticks; topSkin=256 |
| box16 | r=1 | northstar | 3 | 0.4598 | 0.4475~0.6204 | 0.0230 | 0.0093 | 2 | 0 | 1 | 55 | leak: visited=3796 queueLeft=340 cap=4096 [early-out: queue non-empty and visited+queue>=cap] / r=1 distinct top skin cells toggl… |
| box16 | r=1 | adastra | 3 | 1.3247 | 1.2341~1.3446 | 0.0662 | 0.0000 | 2 | 0 | 0 | 81 | limit 6000 reached; scan truncated; no sealed verdict / r=1 distinct top skin cells toggled per tick; 20 ticks; topSkin=256 |
| box16 | r=1 | beyondoxygen | 3 | 1.6533 | 1.6429~1.9133 | 0.0827 | 0.1087 | 20 | 0 | 0 | 1 | bake failed: newBlocks=2048 >= LIMIT 2048; hermetic=false / r=1 distinct top skin cells toggled per tick; 20 ticks; topSkin=256 |
| box16 | r=1 | naive | 3 | 0.3497 | 0.2694~0.6844 | 0.0175 | 0.0295 | 20 | 0 | 1 | 0 | leak: visited=4116 cells incl. outside original interior / PAD ring / r=1 distinct top skin cells toggled per tick; 20 ticks; top… |
| box16 | r=4 | starbeam | 3 | 26.6935 | 21.8433~28.3852 | 0.3337 | 2.0049 | 20 | 0 | 1 | 0 | toggles=4 +A=0 -A=64 groups=1 fallback=false / r=4 distinct top skin cells toggled per tick; 20 ticks; topSkin=256 |
| box16 | r=4 | gc5 | 3 | 0.1825 | 0.1723~0.2229 | 0.0023 | 0.0000 | 2 | 0 | 0 | 1 | not sealed: blocks=1025 > cap 1024; queue non-empty / r=4 distinct top skin cells toggled per tick; 20 ticks; topSkin=256 |
| box16 | r=4 | northstar | 3 | 0.4567 | 0.4523~0.4926 | 0.0057 | 0.0099 | 2 | 0 | 1 | 55 | leak: visited=3809 queueLeft=353 cap=4096 [early-out: queue non-empty and visited+queue>=cap] / r=4 distinct top skin cells toggl… |
| box16 | r=4 | adastra | 3 | 1.2620 | 1.2350~1.5055 | 0.0158 | 0.0000 | 2 | 0 | 0 | 81 | limit 6000 reached; scan truncated; no sealed verdict / r=4 distinct top skin cells toggled per tick; 20 ticks; topSkin=256 |
| box16 | r=4 | beyondoxygen | 3 | 1.6440 | 1.6324~1.9869 | 0.0206 | 0.1157 | 20 | 0 | 0 | 1 | bake failed: newBlocks=2048 >= LIMIT 2048; hermetic=false / r=4 distinct top skin cells toggled per tick; 20 ticks; topSkin=256 |
| box16 | r=4 | naive | 3 | 0.3075 | 0.2725~0.5643 | 0.0038 | 0.0166 | 20 | 0 | 1 | 0 | leak: visited=4176 cells incl. outside original interior / PAD ring / r=4 distinct top skin cells toggled per tick; 20 ticks; top… |
| box16 | r=16 | starbeam | 3 | 21.7303 | 19.7680~26.2058 | 0.0679 | 2.5774 | 20 | 0 | 1 | 0 | toggles=16 +A=256 -A=0 groups=1 fallback=false / r=16 distinct top skin cells toggled per tick; 20 ticks; topSkin=256 |
| box16 | r=16 | gc5 | 3 | 0.0975 | 0.0916~0.0987 | 0.0003 | 0.0000 | 2 | 0 | 0 | 1 | not sealed: blocks=1025 > cap 1024; queue non-empty / r=16 distinct top skin cells toggled per tick; 20 ticks; topSkin=256 |
| box16 | r=16 | northstar | 3 | 0.4414 | 0.4254~0.4610 | 0.0014 | 0.0088 | 2 | 0 | 1 | 56 | leak: visited=3882 queueLeft=298 cap=4096 [early-out: queue non-empty and visited+queue>=cap] / r=16 distinct top skin cells togg… |
| box16 | r=16 | adastra | 3 | 1.1570 | 1.1418~1.1570 | 0.0036 | 0.0000 | 2 | 0 | 0 | 81 | limit 6000 reached; scan truncated; no sealed verdict / r=16 distinct top skin cells toggled per tick; 20 ticks; topSkin=256 |
| box16 | r=16 | beyondoxygen | 3 | 1.5632 | 1.5140~1.7538 | 0.0049 | 0.0903 | 20 | 0 | 0 | 1 | bake failed: newBlocks=2050 >= LIMIT 2048; hermetic=false / r=16 distinct top skin cells toggled per tick; 20 ticks; topSkin=256 |
| box16 | r=16 | naive | 3 | 0.2782 | 0.2776~0.2901 | 0.0009 | 0.0152 | 20 | 0 | 1 | 0 | leak: visited=4288 cells incl. outside original interior / PAD ring / r=16 distinct top skin cells toggled per tick; 20 ticks; to… |
| box16 | r=64 | starbeam | 3 | 27.9548 | 21.0774~28.5716 | 0.0218 | 2.4199 | 20 | 0 | 1 | 0 | toggles=64 +A=0 -A=1024 groups=0 fallback=false / r=64 distinct top skin cells toggled per tick; 20 ticks; topSkin=256 |
| box16 | r=64 | gc5 | 3 | 0.1972 | 0.1814~0.2060 | 0.0002 | 0.0000 | 2 | 0 | 0 | 1 | not sealed: blocks=1025 > cap 1024; queue non-empty / r=64 distinct top skin cells toggled per tick; 20 ticks; topSkin=256 |
| box16 | r=64 | northstar | 3 | 0.4268 | 0.4031~0.4587 | 0.0003 | 0.0099 | 2 | 0 | 1 | 55 | leak: visited=3829 queueLeft=373 cap=4096 [early-out: queue non-empty and visited+queue>=cap] / r=64 distinct top skin cells togg… |
| box16 | r=64 | adastra | 3 | 1.2163 | 1.2046~1.5125 | 0.0010 | 0.0000 | 2 | 0 | 0 | 81 | limit 6000 reached; scan truncated; no sealed verdict / r=64 distinct top skin cells toggled per tick; 20 ticks; topSkin=256 |
| box16 | r=64 | beyondoxygen | 3 | 1.6100 | 1.5700~1.7275 | 0.0013 | 0.0921 | 20 | 0 | 0 | 1 | bake failed: newBlocks=2048 >= LIMIT 2048; hermetic=false / r=64 distinct top skin cells toggled per tick; 20 ticks; topSkin=256 |
| box16 | r=64 | naive | 3 | 0.2810 | 0.2737~0.7764 | 0.0002 | 0.0161 | 20 | 0 | 1 | 0 | leak: visited=4352 cells incl. outside original interior / PAD ring / r=64 distinct top skin cells toggled per tick; 20 ticks; to… |
| shell64 | r=1 | starbeam | 2 | 200.6102 | 125.1922~276.0281 | 10.0305 | 14.9857 | 20 | 0 | 1 | 0 | toggles=1 +A=0 -A=62 groups=1 fallback=false / r=1 distinct top skin cells toggled per tick; 20 ticks; topSkin=3844 |
| shell64 | r=1 | gc5 | 2 | 0.1950 | 0.0984~0.2916 | 0.0098 | 0.0000 | 2 | 0 | 0 | 1 | not sealed: blocks=1025 > cap 1024; queue non-empty / r=1 distinct top skin cells toggled per tick; 20 ticks; topSkin=3844 |
| shell64 | r=1 | northstar | 2 | 0.3859 | 0.2545~0.5173 | 0.0193 | 0.0240 | 2 | 0 | 1 | 43 | leak: visited=3392 queueLeft=704 cap=4096 [early-out: queue non-empty and visited+queue>=cap] / r=1 distinct top skin cells toggl… |
| shell64 | r=1 | adastra | 2 | 1.1039 | 1.0459~1.1618 | 0.0552 | 0.0000 | 2 | 0 | 0 | 81 | limit 6000 reached; scan truncated; no sealed verdict / r=1 distinct top skin cells toggled per tick; 20 ticks; topSkin=3844 |
| shell64 | r=1 | beyondoxygen | 2 | 1.4864 | 1.3503~1.6225 | 0.0743 | 0.0987 | 20 | 0 | 0 | 1 | bake failed: newBlocks=2051 >= LIMIT 2048; hermetic=false / r=1 distinct top skin cells toggled per tick; 20 ticks; topSkin=3844 |
| shell64 | r=1 | naive | 2 | 15.6602 | 15.3856~15.9348 | 0.7830 | 0.8623 | 20 | 0 | 1 | 0 | leak: visited=238348 cells incl. outside original interior / PAD ring / r=1 distinct top skin cells toggled per tick; 20 ticks; t… |
| shell64 | r=4 | starbeam | 2 | 139.1746 | 131.7562~146.5931 | 1.7397 | 8.4547 | 20 | 0 | 1 | 0 | toggles=4 +A=0 -A=248 groups=1 fallback=false / r=4 distinct top skin cells toggled per tick; 20 ticks; topSkin=3844 |
| shell64 | r=4 | gc5 | 2 | 0.0990 | 0.0950~0.1030 | 0.0012 | 0.0000 | 2 | 0 | 0 | 1 | not sealed: blocks=1025 > cap 1024; queue non-empty / r=4 distinct top skin cells toggled per tick; 20 ticks; topSkin=3844 |
| shell64 | r=4 | northstar | 2 | 0.2685 | 0.2390~0.2981 | 0.0034 | 0.0085 | 2 | 0 | 1 | 43 | leak: visited=3392 queueLeft=704 cap=4096 [early-out: queue non-empty and visited+queue>=cap] / r=4 distinct top skin cells toggl… |
| shell64 | r=4 | adastra | 2 | 1.0683 | 1.0188~1.1177 | 0.0134 | 0.0000 | 2 | 0 | 0 | 81 | limit 6000 reached; scan truncated; no sealed verdict / r=4 distinct top skin cells toggled per tick; 20 ticks; topSkin=3844 |
| shell64 | r=4 | beyondoxygen | 2 | 1.4270 | 1.4004~1.4536 | 0.0178 | 0.0982 | 20 | 0 | 0 | 1 | bake failed: newBlocks=2051 >= LIMIT 2048; hermetic=false / r=4 distinct top skin cells toggled per tick; 20 ticks; topSkin=3844 |
| shell64 | r=4 | naive | 2 | 18.0315 | 15.8465~20.2165 | 0.2254 | 1.4464 | 20 | 0 | 1 | 0 | leak: visited=238408 cells incl. outside original interior / PAD ring / r=4 distinct top skin cells toggled per tick; 20 ticks; t… |
| shell128 | r=1 | starbeam | 2 | 948.8732 | 922.5280~975.2183 | 47.4437 | 96.7298 | 20 | 0 | 1 | 0 | toggles=1 +A=0 -A=126 groups=1 fallback=false / r=1 distinct top skin cells toggled per tick; 20 ticks; topSkin=15876 |
| shell128 | r=1 | gc5 | 2 | 0.1116 | 0.1082~0.1150 | 0.0056 | 0.0000 | 2 | 0 | 0 | 1 | not sealed: blocks=1025 > cap 1024; queue non-empty / r=1 distinct top skin cells toggled per tick; 20 ticks; topSkin=15876 |
| shell128 | r=1 | northstar | 2 | 0.2931 | 0.2858~0.3004 | 0.0147 | 0.0096 | 2 | 0 | 1 | 43 | leak: visited=3392 queueLeft=704 cap=4096 [early-out: queue non-empty and visited+queue>=cap] / r=1 distinct top skin cells toggl… |
| shell128 | r=1 | adastra | 2 | 1.0513 | 1.0479~1.0547 | 0.0526 | 0.0000 | 2 | 0 | 0 | 81 | limit 6000 reached; scan truncated; no sealed verdict / r=1 distinct top skin cells toggled per tick; 20 ticks; topSkin=15876 |
| shell128 | r=1 | beyondoxygen | 2 | 1.7367 | 1.5825~1.8909 | 0.0868 | 0.1194 | 20 | 0 | 0 | 1 | bake failed: newBlocks=2051 >= LIMIT 2048; hermetic=false / r=1 distinct top skin cells toggled per tick; 20 ticks; topSkin=15876 |
| shell128 | r=1 | naive | 2 | 322.5311 | 304.0591~341.0031 | 16.1266 | 18.6269 | 20 | 0 | 1 | 0 | leak: visited=2000396 cells incl. outside original interior / PAD ring / r=1 distinct top skin cells toggled per tick; 20 ticks; … |
| shell128 | r=4 | starbeam | 2 | 831.2428 | 801.5159~860.9697 | 10.3905 | 44.9519 | 20 | 0 | 1 | 0 | toggles=4 +A=0 -A=504 groups=1 fallback=false / r=4 distinct top skin cells toggled per tick; 20 ticks; topSkin=15876 |
| shell128 | r=4 | gc5 | 2 | 0.1235 | 0.1166~0.1303 | 0.0015 | 0.0000 | 2 | 0 | 0 | 1 | not sealed: blocks=1025 > cap 1024; queue non-empty / r=4 distinct top skin cells toggled per tick; 20 ticks; topSkin=15876 |
| shell128 | r=4 | northstar | 2 | 0.2486 | 0.2265~0.2706 | 0.0031 | 0.0080 | 2 | 0 | 1 | 43 | leak: visited=3392 queueLeft=704 cap=4096 [early-out: queue non-empty and visited+queue>=cap] / r=4 distinct top skin cells toggl… |
| shell128 | r=4 | adastra | 2 | 1.0626 | 1.0596~1.0656 | 0.0133 | 0.0000 | 2 | 0 | 0 | 81 | limit 6000 reached; scan truncated; no sealed verdict / r=4 distinct top skin cells toggled per tick; 20 ticks; topSkin=15876 |
| shell128 | r=4 | beyondoxygen | 2 | 1.6043 | 1.4168~1.7917 | 0.0201 | 0.1177 | 20 | 0 | 0 | 1 | bake failed: newBlocks=2051 >= LIMIT 2048; hermetic=false / r=4 distinct top skin cells toggled per tick; 20 ticks; topSkin=15876 |
| shell128 | r=4 | naive | 2 | 309.5639 | 305.9307~313.1971 | 3.8695 | 17.2632 | 20 | 0 | 1 | 0 | leak: visited=2000456 cells incl. outside original interior / PAD ring / r=4 distinct top skin cells toggled per tick; 20 ticks; … |
| shell200 | r=1 | starbeam | 1 | 3043.7738 | 3043.7738~3043.7738 | 152.1887 | 195.6816 | 20 | 0 | 1 | 0 | toggles=1 +A=0 -A=198 groups=1 fallback=false / r=1 distinct top skin cells toggled per tick; 20 ticks; topSkin=39204 |
| shell200 | r=1 | gc5 | 1 | 0.1144 | 0.1144~0.1144 | 0.0057 | 0.0000 | 2 | 0 | 0 | 1 | not sealed: blocks=1025 > cap 1024; queue non-empty / r=1 distinct top skin cells toggled per tick; 20 ticks; topSkin=39204 |
| shell200 | r=1 | northstar | 1 | 0.2981 | 0.2981~0.2981 | 0.0149 | 0.0090 | 2 | 0 | 1 | 43 | leak: visited=3392 queueLeft=704 cap=4096 [early-out: queue non-empty and visited+queue>=cap] / r=1 distinct top skin cells toggl… |
| shell200 | r=1 | adastra | 1 | 1.1558 | 1.1558~1.1558 | 0.0578 | 0.0000 | 2 | 0 | 0 | 81 | limit 6000 reached; scan truncated; no sealed verdict / r=1 distinct top skin cells toggled per tick; 20 ticks; topSkin=39204 |
| shell200 | r=1 | beyondoxygen | 1 | 1.3740 | 1.3740~1.3740 | 0.0687 | 0.0924 | 20 | 0 | 0 | 1 | bake failed: newBlocks=2051 >= LIMIT 2048; hermetic=false / r=1 distinct top skin cells toggled per tick; 20 ticks; topSkin=39204 |
| shell200 | r=1 | naive | 1 | 3335.0753 | 3335.0753~3335.0753 | 166.7538 | 196.1341 | 20 | 0 | 1 | 0 | leak: visited=7762412 cells incl. outside original interior / PAD ring / r=1 distinct top skin cells toggled per tick; 20 ticks; … |
| shell200 | r=4 | starbeam | 1 | 3362.2375 | 3362.2375~3362.2375 | 42.0280 | 349.1561 | 20 | 0 | 1 | 0 | toggles=4 +A=0 -A=792 groups=1 fallback=false / r=4 distinct top skin cells toggled per tick; 20 ticks; topSkin=39204 |
| shell200 | r=4 | gc5 | 1 | 0.0977 | 0.0977~0.0977 | 0.0012 | 0.0000 | 2 | 0 | 0 | 1 | not sealed: blocks=1025 > cap 1024; queue non-empty / r=4 distinct top skin cells toggled per tick; 20 ticks; topSkin=39204 |
| shell200 | r=4 | northstar | 1 | 0.5448 | 0.5448~0.5448 | 0.0068 | 0.0168 | 2 | 0 | 1 | 43 | leak: visited=3392 queueLeft=704 cap=4096 [early-out: queue non-empty and visited+queue>=cap] / r=4 distinct top skin cells toggl… |
| shell200 | r=4 | adastra | 1 | 1.0414 | 1.0414~1.0414 | 0.0130 | 0.0000 | 2 | 0 | 0 | 81 | limit 6000 reached; scan truncated; no sealed verdict / r=4 distinct top skin cells toggled per tick; 20 ticks; topSkin=39204 |
| shell200 | r=4 | beyondoxygen | 1 | 1.4285 | 1.4285~1.4285 | 0.0179 | 0.0941 | 20 | 0 | 0 | 1 | bake failed: newBlocks=2051 >= LIMIT 2048; hermetic=false / r=4 distinct top skin cells toggled per tick; 20 ticks; topSkin=39204 |
| shell200 | r=4 | naive | 1 | 3891.0101 | 3891.0101~3891.0101 | 48.6376 | 217.3382 | 20 | 0 | 1 | 0 | leak: visited=7762472 cells incl. outside original interior / PAD ring / r=4 distinct top skin cells toggled per tick; 20 ticks; … |
| net4 | r=1 | starbeam | 3 | 7.5175 | 6.5477~17.5112 | 0.3759 | 0.7288 | 20 | 0 | 1 | 0 | toggles=1 +A=0 -A=7 groups=1 fallback=false / r=1 distinct top skin cells toggled per tick; 20 ticks; topSkin=504 |
| net4 | r=1 | gc5 | 3 | 0.5140 | 0.2786~0.5821 | 0.0257 | 0.0000 | 2 | 0 | 0 | 1 | not sealed: blocks=1025 > cap 1024; queue non-empty / r=1 distinct top skin cells toggled per tick; 20 ticks; topSkin=504 |
| net4 | r=1 | northstar | 3 | 0.7379 | 0.6134~0.7575 | 0.0369 | 0.0206 | 2 | 0 | 1 | 47 | leak: visited=3560 queueLeft=616 cap=4096 [early-out: queue non-empty and visited+queue>=cap] / r=1 distinct top skin cells toggl… |
| net4 | r=1 | adastra | 3 | 1.1352 | 1.0956~1.1529 | 0.0568 | 0.0000 | 2 | 0 | 0 | 81 | limit 6000 reached; scan truncated; no sealed verdict / r=1 distinct top skin cells toggled per tick; 20 ticks; topSkin=504 |
| net4 | r=1 | beyondoxygen | 3 | 2.7002 | 2.4615~2.9255 | 0.1350 | 0.2136 | 20 | 0 | 0 | 1 | bake failed: newBlocks=2048 >= LIMIT 2048; hermetic=false / r=1 distinct top skin cells toggled per tick; 20 ticks; topSkin=504 |
| net4 | r=1 | naive | 3 | 0.4427 | 0.1979~0.8227 | 0.0221 | 0.0250 | 20 | 0 | 1 | 0 | leak: visited=2828 cells incl. outside original interior / PAD ring / r=1 distinct top skin cells toggled per tick; 20 ticks; top… |
| net4 | r=4 | starbeam | 3 | 13.5545 | 10.4044~16.2776 | 0.1694 | 1.4938 | 20 | 0 | 1 | 0 | toggles=4 +A=2 -A=14 groups=5 fallback=false / r=4 distinct top skin cells toggled per tick; 20 ticks; topSkin=504 |
| net4 | r=4 | gc5 | 3 | 0.3649 | 0.3354~0.6695 | 0.0046 | 0.0000 | 2 | 0 | 0 | 1 | not sealed: blocks=1025 > cap 1024; queue non-empty / r=4 distinct top skin cells toggled per tick; 20 ticks; topSkin=504 |
| net4 | r=4 | northstar | 3 | 0.5726 | 0.5284~0.6029 | 0.0072 | 0.0205 | 2 | 0 | 1 | 47 | leak: visited=3567 queueLeft=623 cap=4096 [early-out: queue non-empty and visited+queue>=cap] / r=4 distinct top skin cells toggl… |
| net4 | r=4 | adastra | 3 | 1.0908 | 1.0653~1.1711 | 0.0136 | 0.0000 | 2 | 0 | 0 | 81 | limit 6000 reached; scan truncated; no sealed verdict / r=4 distinct top skin cells toggled per tick; 20 ticks; topSkin=504 |
| net4 | r=4 | beyondoxygen | 3 | 2.3261 | 2.2735~2.3303 | 0.0291 | 0.1474 | 20 | 0 | 0 | 1 | bake failed: newBlocks=2048 >= LIMIT 2048; hermetic=false / r=4 distinct top skin cells toggled per tick; 20 ticks; topSkin=504 |
| net4 | r=4 | naive | 3 | 0.2073 | 0.1952~0.2080 | 0.0026 | 0.0109 | 20 | 0 | 1 | 0 | leak: visited=2888 cells incl. outside original interior / PAD ring / r=4 distinct top skin cells toggled per tick; 20 ticks; top… |
| net4 | r=16 | starbeam | 3 | 9.3944 | 8.0701~10.2503 | 0.0294 | 1.1429 | 20 | 0 | 1 | 0 | toggles=16 +A=0 -A=76 groups=9 fallback=false / r=16 distinct top skin cells toggled per tick; 20 ticks; topSkin=504 |
| net4 | r=16 | gc5 | 3 | 0.6384 | 0.3325~0.6563 | 0.0020 | 0.0000 | 2 | 0 | 0 | 1 | not sealed: blocks=1025 > cap 1024; queue non-empty / r=16 distinct top skin cells toggled per tick; 20 ticks; topSkin=504 |
| net4 | r=16 | northstar | 3 | 0.5893 | 0.5722~0.7993 | 0.0018 | 0.0203 | 2 | 0 | 1 | 47 | leak: visited=3608 queueLeft=664 cap=4096 [early-out: queue non-empty and visited+queue>=cap] / r=16 distinct top skin cells togg… |
| net4 | r=16 | adastra | 3 | 1.0932 | 1.0716~1.2101 | 0.0034 | 0.0000 | 2 | 0 | 0 | 81 | limit 6000 reached; scan truncated; no sealed verdict / r=16 distinct top skin cells toggled per tick; 20 ticks; topSkin=504 |
| net4 | r=16 | beyondoxygen | 3 | 2.3959 | 2.2561~2.9792 | 0.0075 | 0.1831 | 20 | 0 | 0 | 1 | bake failed: newBlocks=2048 >= LIMIT 2048; hermetic=false / r=16 distinct top skin cells toggled per tick; 20 ticks; topSkin=504 |
| net4 | r=16 | naive | 3 | 0.2283 | 0.2234~0.5304 | 0.0007 | 0.0126 | 20 | 0 | 1 | 0 | leak: visited=3128 cells incl. outside original interior / PAD ring / r=16 distinct top skin cells toggled per tick; 20 ticks; to… |
| net4 | r=64 | starbeam | 3 | 23.0696 | 16.7073~25.7315 | 0.0180 | 1.6223 | 20 | 0 | 1 | 0 | toggles=64 +A=4 -A=392 groups=5 fallback=false / r=64 distinct top skin cells toggled per tick; 20 ticks; topSkin=504 |
| net4 | r=64 | gc5 | 3 | 0.3642 | 0.3218~0.6944 | 0.0003 | 0.0000 | 2 | 0 | 0 | 1 | not sealed: blocks=1025 > cap 1024; queue non-empty / r=64 distinct top skin cells toggled per tick; 20 ticks; topSkin=504 |
| net4 | r=64 | northstar | 3 | 0.5811 | 0.5760~0.6915 | 0.0005 | 0.0210 | 2 | 0 | 1 | 46 | leak: visited=3608 queueLeft=664 cap=4096 [early-out: queue non-empty and visited+queue>=cap] / r=64 distinct top skin cells togg… |
| net4 | r=64 | adastra | 3 | 1.2095 | 1.1221~1.2195 | 0.0009 | 0.0000 | 2 | 0 | 0 | 81 | limit 6000 reached; scan truncated; no sealed verdict / r=64 distinct top skin cells toggled per tick; 20 ticks; topSkin=504 |
| net4 | r=64 | beyondoxygen | 3 | 3.1173 | 2.5482~3.2401 | 0.0024 | 0.2398 | 20 | 0 | 0 | 1 | bake failed: newBlocks=2048 >= LIMIT 2048; hermetic=false / r=64 distinct top skin cells toggled per tick; 20 ticks; topSkin=504 |
| net4 | r=64 | naive | 3 | 0.4372 | 0.4003~0.6346 | 0.0003 | 0.0422 | 20 | 0 | 1 | 0 | leak: visited=3080 cells incl. outside original interior / PAD ring / r=64 distinct top skin cells toggled per tick; 20 ticks; to… |
| dumbbell | r=1 | starbeam | 3 | 1.3332 | 1.3285~1.4169 | 0.0667 | 0.2099 | 20 | 0 | 1 | 0 | toggles=1 +A=0 -A=7 groups=2 fallback=false / r=1 distinct top skin cells toggled per tick; 20 ticks; topSkin=275 |
| dumbbell | r=1 | gc5 | 3 | 0.1387 | 0.1180~0.1415 | 0.0069 | 0.0000 | 2 | 0 | 0 | 1 | not sealed: blocks=1025 > cap 1024; queue non-empty / r=1 distinct top skin cells toggled per tick; 20 ticks; topSkin=275 |
| dumbbell | r=1 | northstar | 3 | 0.5568 | 0.5371~0.6536 | 0.0278 | 0.0271 | 2 | 0 | 1 | 47 | leak: visited=3521 queueLeft=577 cap=4096 [early-out: queue non-empty and visited+queue>=cap] / r=1 distinct top skin cells toggl… |
| dumbbell | r=1 | adastra | 3 | 1.1090 | 1.0728~1.1292 | 0.0555 | 0.0000 | 2 | 0 | 0 | 81 | limit 6000 reached; scan truncated; no sealed verdict / r=1 distinct top skin cells toggled per tick; 20 ticks; topSkin=275 |
| dumbbell | r=1 | beyondoxygen | 3 | 2.3979 | 2.3116~2.4374 | 0.1199 | 0.1482 | 20 | 0 | 0 | 1 | bake failed: newBlocks=2050 >= LIMIT 2048; hermetic=false / r=1 distinct top skin cells toggled per tick; 20 ticks; topSkin=275 |
| dumbbell | r=1 | naive | 3 | 0.0730 | 0.0708~0.2012 | 0.0037 | 0.0040 | 20 | 0 | 1 | 0 | leak: visited=912 cells incl. outside original interior / PAD ring / r=1 distinct top skin cells toggled per tick; 20 ticks; topS… |
| dumbbell | r=4 | starbeam | 3 | 3.9043 | 2.4708~4.8909 | 0.0488 | 0.3276 | 20 | 0 | 1 | 0 | toggles=4 +A=0 -A=28 groups=4 fallback=false / r=4 distinct top skin cells toggled per tick; 20 ticks; topSkin=275 |
| dumbbell | r=4 | gc5 | 3 | 0.1175 | 0.1030~0.1466 | 0.0015 | 0.0000 | 2 | 0 | 0 | 1 | not sealed: blocks=1025 > cap 1024; queue non-empty / r=4 distinct top skin cells toggled per tick; 20 ticks; topSkin=275 |
| dumbbell | r=4 | northstar | 3 | 0.5993 | 0.5518~0.6108 | 0.0075 | 0.0225 | 2 | 0 | 1 | 47 | leak: visited=3530 queueLeft=586 cap=4096 [early-out: queue non-empty and visited+queue>=cap] / r=4 distinct top skin cells toggl… |
| dumbbell | r=4 | adastra | 3 | 1.1062 | 1.0681~1.1175 | 0.0138 | 0.0000 | 2 | 0 | 0 | 81 | limit 6000 reached; scan truncated; no sealed verdict / r=4 distinct top skin cells toggled per tick; 20 ticks; topSkin=275 |
| dumbbell | r=4 | beyondoxygen | 3 | 2.5069 | 2.3396~2.7036 | 0.0313 | 0.1662 | 20 | 0 | 0 | 1 | bake failed: newBlocks=2048 >= LIMIT 2048; hermetic=false / r=4 distinct top skin cells toggled per tick; 20 ticks; topSkin=275 |
| dumbbell | r=4 | naive | 3 | 0.1726 | 0.1556~0.1864 | 0.0022 | 0.0091 | 20 | 0 | 1 | 0 | leak: visited=972 cells incl. outside original interior / PAD ring / r=4 distinct top skin cells toggled per tick; 20 ticks; topS… |
| dumbbell | r=16 | starbeam | 3 | 4.2665 | 3.1643~4.6264 | 0.0133 | 0.3973 | 20 | 0 | 1 | 0 | toggles=16 +A=112 -A=0 groups=3 fallback=false / r=16 distinct top skin cells toggled per tick; 20 ticks; topSkin=275 |
| dumbbell | r=16 | gc5 | 3 | 0.1199 | 0.1141~0.1351 | 0.0004 | 0.0000 | 2 | 0 | 0 | 1 | not sealed: blocks=1025 > cap 1024; queue non-empty / r=16 distinct top skin cells toggled per tick; 20 ticks; topSkin=275 |
| dumbbell | r=16 | northstar | 3 | 0.5227 | 0.5076~0.5334 | 0.0016 | 0.0203 | 2 | 0 | 1 | 47 | leak: visited=3601 queueLeft=657 cap=4096 [early-out: queue non-empty and visited+queue>=cap] / r=16 distinct top skin cells togg… |
| dumbbell | r=16 | adastra | 3 | 1.1740 | 1.0971~1.2173 | 0.0037 | 0.0000 | 2 | 0 | 0 | 81 | limit 6000 reached; scan truncated; no sealed verdict / r=16 distinct top skin cells toggled per tick; 20 ticks; topSkin=275 |
| dumbbell | r=16 | beyondoxygen | 3 | 2.1490 | 2.0983~2.1919 | 0.0067 | 0.1351 | 20 | 0 | 0 | 1 | bake failed: newBlocks=2050 >= LIMIT 2048; hermetic=false / r=16 distinct top skin cells toggled per tick; 20 ticks; topSkin=275 |
| dumbbell | r=16 | naive | 3 | 0.1363 | 0.1356~0.3187 | 0.0004 | 0.0106 | 20 | 0 | 1 | 0 | leak: visited=2014 cells incl. outside original interior / PAD ring / r=16 distinct top skin cells toggled per tick; 20 ticks; to… |
| dumbbell | r=64 | starbeam | 3 | 10.9348 | 9.3967~12.6038 | 0.0085 | 0.9486 | 20 | 0 | 1 | 0 | toggles=64 +A=3 -A=310 groups=3 fallback=false / r=64 distinct top skin cells toggled per tick; 20 ticks; topSkin=275 |
| dumbbell | r=64 | gc5 | 3 | 0.2351 | 0.2254~0.2462 | 0.0002 | 0.0000 | 2 | 0 | 0 | 1 | not sealed: blocks=1025 > cap 1024; queue non-empty / r=64 distinct top skin cells toggled per tick; 20 ticks; topSkin=275 |
| dumbbell | r=64 | northstar | 3 | 0.5560 | 0.5117~0.5743 | 0.0004 | 0.0211 | 2 | 0 | 1 | 47 | leak: visited=3555 queueLeft=611 cap=4096 [early-out: queue non-empty and visited+queue>=cap] / r=64 distinct top skin cells togg… |
| dumbbell | r=64 | adastra | 3 | 1.0737 | 1.0322~1.1324 | 0.0008 | 0.0000 | 2 | 0 | 0 | 81 | limit 6000 reached; scan truncated; no sealed verdict / r=64 distinct top skin cells toggled per tick; 20 ticks; topSkin=275 |
| dumbbell | r=64 | beyondoxygen | 3 | 2.1975 | 2.1568~2.3490 | 0.0017 | 0.1459 | 20 | 0 | 0 | 1 | bake failed: newBlocks=2048 >= LIMIT 2048; hermetic=false / r=64 distinct top skin cells toggled per tick; 20 ticks; topSkin=275 |
| dumbbell | r=64 | naive | 3 | 0.2706 | 0.2644~0.3165 | 0.0002 | 0.0185 | 20 | 0 | 1 | 0 | leak: visited=1964 cells incl. outside original interior / PAD ring / r=64 distinct top skin cells toggled per tick; 20 ticks; to… |

## 5. batch_wall（顶部中心 K 个蒙皮格一次拆 / 下一 tick 一次补；3 循环 = 6 tick）

`K` 超过可用顶面蒙皮格时按 topSkin 数截断（`note` 里的 effective）。beyond-oxygen 的 bake 在编辑后的下一 tick（preTick）执行；单独一 tick 的编辑成本在 `settle` 的 total 中。

| geometry | param | engine | runs | total_ms | range | per_edit | p95 | rounds | sealed_end | completed_end | settle_ticks | note |
|---|---|---|---|---|---|---|---|---|---|---|---|---|
| box10 | K=1 | starbeam | 3 | 0.5428 | 0.3464~0.5851 | 0.0905 | 0.4050 | 6 | 1 | 1 | 0 | toggles=1 +A=10 -A=0 groups=1 fallback=false / K=1 (effective 1 of 100 top skin cells): remove batch on even ticks, restore on od… |
| box10 | K=1 | gc5 | 3 | 0.2740 | 0.1827~0.2999 | 0.0457 | 0.1344 | 2 | 1 | 1 | 15 | sealed: blocks=1000 <= cap 1024 / K=1 (effective 1 of 100 top skin cells): remove batch on even ticks, restore on odd ticks, 3 cy… |
| box10 | K=1 | northstar | 3 | 0.5660 | 0.4912~0.5808 | 0.0943 | 0.0125 | 2 | 1 | 1 | 46 | sealed: visited=1000 <= cap 4096 / K=1 (effective 1 of 100 top skin cells): remove batch on even ticks, restore on odd ticks, 3 c… |
| box10 | K=1 | adastra | 3 | 0.6825 | 0.6414~0.7932 | 0.1138 | 0.6047 | 2 | 0 | 1 | 95 | queue exhausted; filled=1000 (< limit 6000); no sealed verdict / K=1 (effective 1 of 100 top skin cells): remove batch on even ti… |
| box10 | K=1 | beyondoxygen | 3 | 0.6156 | 0.5657~0.6345 | 0.1026 | 0.1397 | 6 | 1 | 1 | 1 | bake ok: newBlocks=999 (< LIMIT 2048); hermetic=true / K=1 (effective 1 of 100 top skin cells): remove batch on even ticks, resto… |
| box10 | K=1 | naive | 3 | 0.0197 | 0.0185~0.0200 | 0.0033 | 0.0034 | 6 | 1 | 1 | 0 | sealed: visited=1000 cells, all inside original interior / K=1 (effective 1 of 100 top skin cells): remove batch on even ticks, r… |
| box10 | K=8 | starbeam | 3 | 1.3292 | 1.0403~1.3767 | 0.0277 | 0.6041 | 6 | 1 | 1 | 0 | toggles=8 +A=80 -A=0 groups=1 fallback=false / K=8 (effective 8 of 100 top skin cells): remove batch on even ticks, restore on od… |
| box10 | K=8 | gc5 | 3 | 0.2546 | 0.2306~0.2936 | 0.0053 | 0.1229 | 2 | 1 | 1 | 15 | sealed: blocks=1000 <= cap 1024 / K=8 (effective 8 of 100 top skin cells): remove batch on even ticks, restore on odd ticks, 3 cy… |
| box10 | K=8 | northstar | 3 | 0.5069 | 0.4869~0.5371 | 0.0106 | 0.0115 | 2 | 1 | 1 | 47 | sealed: visited=1000 <= cap 4096 / K=8 (effective 8 of 100 top skin cells): remove batch on even ticks, restore on odd ticks, 3 c… |
| box10 | K=8 | adastra | 3 | 0.6577 | 0.6496~0.6689 | 0.0137 | 0.5705 | 2 | 0 | 1 | 95 | queue exhausted; filled=1000 (< limit 6000); no sealed verdict / K=8 (effective 8 of 100 top skin cells): remove batch on even ti… |
| box10 | K=8 | beyondoxygen | 3 | 0.6072 | 0.5936~0.6429 | 0.0127 | 0.1471 | 6 | 1 | 1 | 1 | bake ok: newBlocks=999 (< LIMIT 2048); hermetic=true / K=8 (effective 8 of 100 top skin cells): remove batch on even ticks, resto… |
| box10 | K=8 | naive | 3 | 0.0446 | 0.0417~0.0500 | 0.0009 | 0.0076 | 6 | 1 | 1 | 0 | sealed: visited=1000 cells, all inside original interior / K=8 (effective 8 of 100 top skin cells): remove batch on even ticks, r… |
| box10 | K=64 | starbeam | 3 | 3.9423 | 2.4933~3.9961 | 0.0103 | 0.9025 | 6 | 1 | 1 | 0 | toggles=64 +A=640 -A=0 groups=1 fallback=false / K=64 (effective 64 of 100 top skin cells): remove batch on even ticks, restore o… |
| box10 | K=64 | gc5 | 3 | 0.1414 | 0.1384~0.2702 | 0.0004 | 0.0730 | 2 | 1 | 1 | 15 | sealed: blocks=1000 <= cap 1024 / K=64 (effective 64 of 100 top skin cells): remove batch on even ticks, restore on odd ticks, 3 … |
| box10 | K=64 | northstar | 3 | 0.4807 | 0.4590~0.5169 | 0.0013 | 0.0144 | 2 | 1 | 1 | 46 | sealed: visited=1000 <= cap 4096 / K=64 (effective 64 of 100 top skin cells): remove batch on even ticks, restore on odd ticks, 3… |
| box10 | K=64 | adastra | 3 | 0.6678 | 0.6072~0.7404 | 0.0017 | 0.5576 | 2 | 0 | 1 | 95 | queue exhausted; filled=1000 (< limit 6000); no sealed verdict / K=64 (effective 64 of 100 top skin cells): remove batch on even … |
| box10 | K=64 | beyondoxygen | 3 | 0.5845 | 0.5549~0.6201 | 0.0015 | 0.1349 | 6 | 1 | 1 | 1 | bake ok: newBlocks=999 (< LIMIT 2048); hermetic=true / K=64 (effective 64 of 100 top skin cells): remove batch on even ticks, res… |
| box10 | K=64 | naive | 3 | 0.0245 | 0.0201~0.0624 | 0.0001 | 0.0062 | 6 | 1 | 1 | 0 | sealed: visited=1000 cells, all inside original interior / K=64 (effective 64 of 100 top skin cells): remove batch on even ticks,… |
| box10 | K=256 | starbeam | 3 | 5.1503 | 3.7211~6.3470 | 0.0086 | 1.0571 | 6 | 1 | 1 | 0 | toggles=100 +A=1000 -A=0 groups=1 fallback=false / K=256 (effective 100 of 100 top skin cells): remove batch on even ticks, resto… |
| box10 | K=256 | gc5 | 3 | 0.1557 | 0.1355~0.1865 | 0.0003 | 0.0702 | 2 | 1 | 1 | 15 | sealed: blocks=1000 <= cap 1024 / K=256 (effective 100 of 100 top skin cells): remove batch on even ticks, restore on odd ticks, … |
| box10 | K=256 | northstar | 3 | 0.4870 | 0.4572~0.5651 | 0.0008 | 0.0117 | 2 | 1 | 1 | 46 | sealed: visited=1000 <= cap 4096 / K=256 (effective 100 of 100 top skin cells): remove batch on even ticks, restore on odd ticks,… |
| box10 | K=256 | adastra | 3 | 0.6366 | 0.6206~0.6470 | 0.0011 | 0.5617 | 2 | 0 | 1 | 95 | queue exhausted; filled=1000 (< limit 6000); no sealed verdict / K=256 (effective 100 of 100 top skin cells): remove batch on eve… |
| box10 | K=256 | beyondoxygen | 3 | 0.5187 | 0.5025~0.6382 | 0.0009 | 0.1113 | 6 | 1 | 1 | 1 | bake ok: newBlocks=999 (< LIMIT 2048); hermetic=true / K=256 (effective 100 of 100 top skin cells): remove batch on even ticks, r… |
| box10 | K=256 | naive | 3 | 0.0267 | 0.0236~0.0271 | 0.0000 | 0.0061 | 6 | 1 | 1 | 0 | sealed: visited=1000 cells, all inside original interior / K=256 (effective 100 of 100 top skin cells): remove batch on even tick… |
| box16 | K=1 | starbeam | 3 | 1.1320 | 1.1312~1.2518 | 0.1887 | 1.0013 | 6 | 1 | 1 | 0 | toggles=1 +A=16 -A=0 groups=1 fallback=false / K=1 (effective 1 of 256 top skin cells): remove batch on even ticks, restore on od… |
| box16 | K=1 | gc5 | 3 | 0.0925 | 0.0921~0.0965 | 0.0154 | 0.0482 | 2 | 0 | 0 | 15 | not sealed: blocks=1025 > cap 1024; queue non-empty / K=1 (effective 1 of 256 top skin cells): remove batch on even ticks, restor… |
| box16 | K=1 | northstar | 3 | 0.6064 | 0.5473~0.9098 | 0.1011 | 0.0056 | 2 | 0 | 1 | 77 | leak: visited=4034 queueLeft=66 cap=4096 [early-out: queue non-empty and visited+queue>=cap] / K=1 (effective 1 of 256 top skin c… |
| box16 | K=1 | adastra | 3 | 1.4965 | 1.0802~1.9378 | 0.2494 | 0.9791 | 2 | 0 | 1 | 95 | queue exhausted; filled=4096 (< limit 6000); no sealed verdict / K=1 (effective 1 of 256 top skin cells): remove batch on even ti… |
| box16 | K=1 | beyondoxygen | 3 | 0.5616 | 0.5280~0.5849 | 0.0936 | 0.1091 | 6 | 0 | 0 | 1 | bake failed: newBlocks=2050 >= LIMIT 2048; hermetic=false / K=1 (effective 1 of 256 top skin cells): remove batch on even ticks, … |
| box16 | K=1 | naive | 3 | 0.0838 | 0.0768~0.1674 | 0.0140 | 0.0149 | 6 | 1 | 1 | 0 | sealed: visited=4096 cells, all inside original interior / K=1 (effective 1 of 256 top skin cells): remove batch on even ticks, r… |
| box16 | K=8 | starbeam | 3 | 1.3918 | 1.3861~2.1047 | 0.0290 | 0.9666 | 6 | 1 | 1 | 0 | toggles=8 +A=128 -A=0 groups=1 fallback=false / K=8 (effective 8 of 256 top skin cells): remove batch on even ticks, restore on o… |
| box16 | K=8 | gc5 | 3 | 0.0978 | 0.0921~0.1120 | 0.0020 | 0.0510 | 2 | 0 | 0 | 15 | not sealed: blocks=1025 > cap 1024; queue non-empty / K=8 (effective 8 of 256 top skin cells): remove batch on even ticks, restor… |
| box16 | K=8 | northstar | 3 | 0.8601 | 0.6215~0.9018 | 0.0179 | 0.0121 | 2 | 0 | 1 | 77 | leak: visited=4034 queueLeft=66 cap=4096 [early-out: queue non-empty and visited+queue>=cap] / K=8 (effective 8 of 256 top skin c… |
| box16 | K=8 | adastra | 3 | 1.0102 | 0.9869~1.1251 | 0.0210 | 0.6341 | 2 | 0 | 1 | 95 | queue exhausted; filled=4096 (< limit 6000); no sealed verdict / K=8 (effective 8 of 256 top skin cells): remove batch on even ti… |
| box16 | K=8 | beyondoxygen | 3 | 0.5330 | 0.5225~0.5440 | 0.0111 | 0.1044 | 6 | 0 | 0 | 1 | bake failed: newBlocks=2050 >= LIMIT 2048; hermetic=false / K=8 (effective 8 of 256 top skin cells): remove batch on even ticks, … |
| box16 | K=8 | naive | 3 | 0.1090 | 0.1076~0.1205 | 0.0023 | 0.0222 | 6 | 1 | 1 | 0 | sealed: visited=4096 cells, all inside original interior / K=8 (effective 8 of 256 top skin cells): remove batch on even ticks, r… |
| box16 | K=64 | starbeam | 3 | 5.8359 | 3.4808~5.9718 | 0.0152 | 1.2553 | 6 | 1 | 1 | 0 | toggles=64 +A=1024 -A=0 groups=1 fallback=false / K=64 (effective 64 of 256 top skin cells): remove batch on even ticks, restore … |
| box16 | K=64 | gc5 | 3 | 0.1018 | 0.0980~0.1140 | 0.0003 | 0.0482 | 2 | 0 | 0 | 15 | not sealed: blocks=1025 > cap 1024; queue non-empty / K=64 (effective 64 of 256 top skin cells): remove batch on even ticks, rest… |
| box16 | K=64 | northstar | 3 | 0.6173 | 0.5712~0.7127 | 0.0016 | 0.0070 | 2 | 0 | 1 | 77 | leak: visited=4034 queueLeft=66 cap=4096 [early-out: queue non-empty and visited+queue>=cap] / K=64 (effective 64 of 256 top skin… |
| box16 | K=64 | adastra | 3 | 1.1054 | 1.0027~1.3117 | 0.0029 | 0.6691 | 2 | 0 | 1 | 95 | queue exhausted; filled=4096 (< limit 6000); no sealed verdict / K=64 (effective 64 of 256 top skin cells): remove batch on even … |
| box16 | K=64 | beyondoxygen | 3 | 0.5832 | 0.5475~0.7556 | 0.0015 | 0.1190 | 6 | 0 | 0 | 1 | bake failed: newBlocks=2050 >= LIMIT 2048; hermetic=false / K=64 (effective 64 of 256 top skin cells): remove batch on even ticks… |
| box16 | K=64 | naive | 3 | 0.0949 | 0.0831~0.1065 | 0.0002 | 0.0189 | 6 | 1 | 1 | 0 | sealed: visited=4096 cells, all inside original interior / K=64 (effective 64 of 256 top skin cells): remove batch on even ticks,… |
| box16 | K=256 | starbeam | 3 | 11.1666 | 11.0695~18.6380 | 0.0073 | 2.5809 | 6 | 1 | 1 | 0 | toggles=256 +A=4096 -A=0 groups=1 fallback=false / K=256 (effective 256 of 256 top skin cells): remove batch on even ticks, resto… |
| box16 | K=256 | gc5 | 3 | 0.0958 | 0.0932~0.2320 | 0.0001 | 0.0499 | 2 | 0 | 0 | 15 | not sealed: blocks=1025 > cap 1024; queue non-empty / K=256 (effective 256 of 256 top skin cells): remove batch on even ticks, re… |
| box16 | K=256 | northstar | 3 | 0.8384 | 0.7686~0.9149 | 0.0005 | 0.0105 | 2 | 0 | 1 | 77 | leak: visited=4034 queueLeft=66 cap=4096 [early-out: queue non-empty and visited+queue>=cap] / K=256 (effective 256 of 256 top sk… |
| box16 | K=256 | adastra | 3 | 0.9804 | 0.9651~1.0845 | 0.0006 | 0.6249 | 2 | 0 | 1 | 95 | queue exhausted; filled=4096 (< limit 6000); no sealed verdict / K=256 (effective 256 of 256 top skin cells): remove batch on eve… |
| box16 | K=256 | beyondoxygen | 3 | 0.5356 | 0.5303~0.5614 | 0.0003 | 0.1002 | 6 | 0 | 0 | 1 | bake failed: newBlocks=2050 >= LIMIT 2048; hermetic=false / K=256 (effective 256 of 256 top skin cells): remove batch on even tic… |
| box16 | K=256 | naive | 3 | 0.1787 | 0.1778~0.2155 | 0.0001 | 0.0323 | 6 | 1 | 1 | 0 | sealed: visited=4096 cells, all inside original interior / K=256 (effective 256 of 256 top skin cells): remove batch on even tick… |
| shell64 | K=64 | starbeam | 2 | 24.7141 | 23.5088~25.9194 | 0.0644 | 7.2518 | 6 | 1 | 1 | 0 | toggles=64 +A=3968 -A=0 groups=1 fallback=false / K=64 (effective 64 of 3844 top skin cells): remove batch on even ticks, restore… |
| shell64 | K=64 | gc5 | 2 | 0.1220 | 0.1202~0.1237 | 0.0003 | 0.0568 | 2 | 0 | 0 | 15 | not sealed: blocks=1025 > cap 1024; queue non-empty / K=64 (effective 64 of 3844 top skin cells): remove batch on even ticks, res… |
| shell64 | K=64 | northstar | 2 | 0.2797 | 0.2695~0.2898 | 0.0007 | 0.0068 | 2 | 0 | 1 | 57 | leak: visited=3392 queueLeft=704 cap=4096 [early-out: queue non-empty and visited+queue>=cap] / K=64 (effective 64 of 3844 top sk… |
| shell64 | K=64 | adastra | 2 | 1.0484 | 1.0181~1.0788 | 0.0027 | 0.5375 | 2 | 0 | 0 | 95 | limit 6000 reached; scan truncated; no sealed verdict / K=64 (effective 64 of 3844 top skin cells): remove batch on even ticks, r… |
| shell64 | K=64 | beyondoxygen | 2 | 0.4641 | 0.4469~0.4813 | 0.0012 | 0.0943 | 6 | 0 | 0 | 1 | bake failed: newBlocks=2051 >= LIMIT 2048; hermetic=false / K=64 (effective 64 of 3844 top skin cells): remove batch on even tick… |
| shell64 | K=64 | naive | 2 | 5.0832 | 4.9124~5.2540 | 0.0132 | 0.9357 | 6 | 1 | 1 | 0 | sealed: visited=238328 cells, all inside original interior / K=64 (effective 64 of 3844 top skin cells): remove batch on even tic… |
| shell128 | K=64 | starbeam | 2 | 126.6541 | 124.2198~129.0884 | 0.3298 | 41.2364 | 6 | 1 | 1 | 0 | toggles=64 +A=8064 -A=0 groups=1 fallback=false / K=64 (effective 64 of 15876 top skin cells): remove batch on even ticks, restor… |
| shell128 | K=64 | gc5 | 2 | 0.1233 | 0.1032~0.1435 | 0.0003 | 0.0568 | 2 | 0 | 0 | 15 | not sealed: blocks=1025 > cap 1024; queue non-empty / K=64 (effective 64 of 15876 top skin cells): remove batch on even ticks, re… |
| shell128 | K=64 | northstar | 2 | 0.2819 | 0.2410~0.3228 | 0.0007 | 0.0061 | 2 | 0 | 1 | 57 | leak: visited=3392 queueLeft=704 cap=4096 [early-out: queue non-empty and visited+queue>=cap] / K=64 (effective 64 of 15876 top s… |
| shell128 | K=64 | adastra | 2 | 1.0518 | 1.0243~1.0792 | 0.0027 | 0.5383 | 2 | 0 | 0 | 95 | limit 6000 reached; scan truncated; no sealed verdict / K=64 (effective 64 of 15876 top skin cells): remove batch on even ticks, … |
| shell128 | K=64 | beyondoxygen | 2 | 0.5966 | 0.5389~0.6542 | 0.0016 | 0.1214 | 6 | 0 | 0 | 1 | bake failed: newBlocks=2051 >= LIMIT 2048; hermetic=false / K=64 (effective 64 of 15876 top skin cells): remove batch on even tic… |
| shell128 | K=64 | naive | 2 | 95.7005 | 92.7401~98.6609 | 0.2492 | 18.6403 | 6 | 1 | 1 | 0 | sealed: visited=2000376 cells, all inside original interior / K=64 (effective 64 of 15876 top skin cells): remove batch on even t… |
| shell128 | K=256 | starbeam | 2 | 171.6416 | 167.8788~175.4043 | 0.1117 | 44.8099 | 6 | 1 | 1 | 0 | toggles=256 +A=32256 -A=0 groups=1 fallback=false / K=256 (effective 256 of 15876 top skin cells): remove batch on even ticks, re… |
| shell128 | K=256 | gc5 | 2 | 0.1522 | 0.1064~0.1980 | 0.0001 | 0.0782 | 2 | 0 | 0 | 15 | not sealed: blocks=1025 > cap 1024; queue non-empty / K=256 (effective 256 of 15876 top skin cells): remove batch on even ticks, … |
| shell128 | K=256 | northstar | 2 | 0.2740 | 0.2574~0.2905 | 0.0002 | 0.0147 | 2 | 0 | 1 | 57 | leak: visited=3392 queueLeft=704 cap=4096 [early-out: queue non-empty and visited+queue>=cap] / K=256 (effective 256 of 15876 top… |
| shell128 | K=256 | adastra | 2 | 1.0475 | 1.0349~1.0601 | 0.0007 | 0.5175 | 2 | 0 | 0 | 95 | limit 6000 reached; scan truncated; no sealed verdict / K=256 (effective 256 of 15876 top skin cells): remove batch on even ticks… |
| shell128 | K=256 | beyondoxygen | 2 | 0.5053 | 0.4900~0.5205 | 0.0003 | 0.0942 | 6 | 0 | 0 | 1 | bake failed: newBlocks=2051 >= LIMIT 2048; hermetic=false / K=256 (effective 256 of 15876 top skin cells): remove batch on even t… |
| shell128 | K=256 | naive | 2 | 96.8675 | 89.9649~103.7701 | 0.0631 | 17.2756 | 6 | 1 | 1 | 0 | sealed: visited=2000376 cells, all inside original interior / K=256 (effective 256 of 15876 top skin cells): remove batch on even… |
| shell200 | K=64 | starbeam | 1 | 451.4845 | 451.4845~451.4845 | 1.1757 | 146.9336 | 6 | 1 | 1 | 0 | toggles=64 +A=12672 -A=0 groups=1 fallback=false / K=64 (effective 64 of 39204 top skin cells): remove batch on even ticks, resto… |
| shell200 | K=64 | gc5 | 1 | 0.0857 | 0.0857~0.0857 | 0.0002 | 0.0416 | 2 | 0 | 0 | 15 | not sealed: blocks=1025 > cap 1024; queue non-empty / K=64 (effective 64 of 39204 top skin cells): remove batch on even ticks, re… |
| shell200 | K=64 | northstar | 1 | 0.2933 | 0.2933~0.2933 | 0.0008 | 0.0059 | 2 | 0 | 1 | 57 | leak: visited=3392 queueLeft=704 cap=4096 [early-out: queue non-empty and visited+queue>=cap] / K=64 (effective 64 of 39204 top s… |
| shell200 | K=64 | adastra | 1 | 1.0697 | 1.0697~1.0697 | 0.0028 | 0.5267 | 2 | 0 | 0 | 95 | limit 6000 reached; scan truncated; no sealed verdict / K=64 (effective 64 of 39204 top skin cells): remove batch on even ticks, … |
| shell200 | K=64 | beyondoxygen | 1 | 0.4263 | 0.4263~0.4263 | 0.0011 | 0.0800 | 6 | 0 | 0 | 1 | bake failed: newBlocks=2051 >= LIMIT 2048; hermetic=false / K=64 (effective 64 of 39204 top skin cells): remove batch on even tic… |
| shell200 | K=64 | naive | 1 | 1042.5768 | 1042.5768~1042.5768 | 2.7150 | 183.8661 | 6 | 1 | 1 | 0 | sealed: visited=7762392 cells, all inside original interior / K=64 (effective 64 of 39204 top skin cells): remove batch on even t… |
| shell200 | K=256 | starbeam | 1 | 526.8240 | 526.8240~526.8240 | 0.3430 | 155.3954 | 6 | 1 | 1 | 0 | toggles=256 +A=50688 -A=0 groups=1 fallback=false / K=256 (effective 256 of 39204 top skin cells): remove batch on even ticks, re… |
| shell200 | K=256 | gc5 | 1 | 0.1844 | 0.1844~0.1844 | 0.0001 | 0.0578 | 2 | 0 | 0 | 15 | not sealed: blocks=1025 > cap 1024; queue non-empty / K=256 (effective 256 of 39204 top skin cells): remove batch on even ticks, … |
| shell200 | K=256 | northstar | 1 | 0.2810 | 0.2810~0.2810 | 0.0002 | 0.0082 | 2 | 0 | 1 | 57 | leak: visited=3392 queueLeft=704 cap=4096 [early-out: queue non-empty and visited+queue>=cap] / K=256 (effective 256 of 39204 top… |
| shell200 | K=256 | adastra | 1 | 1.0776 | 1.0776~1.0776 | 0.0007 | 0.5280 | 2 | 0 | 0 | 95 | limit 6000 reached; scan truncated; no sealed verdict / K=256 (effective 256 of 39204 top skin cells): remove batch on even ticks… |
| shell200 | K=256 | beyondoxygen | 1 | 0.5534 | 0.5534~0.5534 | 0.0004 | 0.1266 | 6 | 0 | 0 | 1 | bake failed: newBlocks=2051 >= LIMIT 2048; hermetic=false / K=256 (effective 256 of 39204 top skin cells): remove batch on even t… |
| shell200 | K=256 | naive | 1 | 979.3568 | 979.3568~979.3568 | 0.6376 | 168.2222 | 6 | 1 | 1 | 0 | sealed: visited=7762392 cells, all inside original interior / K=256 (effective 256 of 39204 top skin cells): remove batch on even… |
| net4 | K=1 | starbeam | 3 | 0.7896 | 0.5939~1.3569 | 0.1316 | 0.4940 | 6 | 1 | 1 | 0 | toggles=1 +A=7 -A=0 groups=1 fallback=false / K=1 (effective 1 of 504 top skin cells): remove batch on even ticks, restore on odd… |
| net4 | K=1 | gc5 | 3 | 0.4401 | 0.2860~0.8620 | 0.0734 | 0.3182 | 2 | 0 | 0 | 15 | not sealed: blocks=1025 > cap 1024; queue non-empty / K=1 (effective 1 of 504 top skin cells): remove batch on even ticks, restor… |
| net4 | K=1 | northstar | 3 | 0.7033 | 0.6987~0.7312 | 0.1172 | 0.0091 | 2 | 1 | 1 | 59 | sealed: visited=2808 <= cap 4096 / K=1 (effective 1 of 504 top skin cells): remove batch on even ticks, restore on odd ticks, 3 c… |
| net4 | K=1 | adastra | 3 | 0.7591 | 0.7588~0.7775 | 0.1265 | 0.5524 | 2 | 0 | 1 | 95 | queue exhausted; filled=2808 (< limit 6000); no sealed verdict / K=1 (effective 1 of 504 top skin cells): remove batch on even ti… |
| net4 | K=1 | beyondoxygen | 3 | 0.8560 | 0.8452~1.7794 | 0.1427 | 0.1526 | 6 | 0 | 0 | 1 | bake failed: newBlocks=2048 >= LIMIT 2048; hermetic=false / K=1 (effective 1 of 504 top skin cells): remove batch on even ticks, … |
| net4 | K=1 | naive | 3 | 0.0595 | 0.0544~0.0624 | 0.0099 | 0.0118 | 6 | 1 | 1 | 0 | sealed: visited=2808 cells, all inside original interior / K=1 (effective 1 of 504 top skin cells): remove batch on even ticks, r… |
| net4 | K=8 | starbeam | 3 | 1.5066 | 1.0906~2.7669 | 0.0314 | 0.7779 | 6 | 1 | 1 | 0 | toggles=8 +A=56 -A=0 groups=1 fallback=false / K=8 (effective 8 of 504 top skin cells): remove batch on even ticks, restore on od… |
| net4 | K=8 | gc5 | 3 | 0.2514 | 0.2419~0.2681 | 0.0052 | 0.1331 | 2 | 0 | 0 | 15 | not sealed: blocks=1025 > cap 1024; queue non-empty / K=8 (effective 8 of 504 top skin cells): remove batch on even ticks, restor… |
| net4 | K=8 | northstar | 3 | 0.6155 | 0.5982~0.6266 | 0.0128 | 0.0143 | 2 | 1 | 1 | 60 | sealed: visited=2808 <= cap 4096 / K=8 (effective 8 of 504 top skin cells): remove batch on even ticks, restore on odd ticks, 3 c… |
| net4 | K=8 | adastra | 3 | 0.7592 | 0.7550~0.7734 | 0.0158 | 0.5382 | 2 | 0 | 1 | 95 | queue exhausted; filled=2808 (< limit 6000); no sealed verdict / K=8 (effective 8 of 504 top skin cells): remove batch on even ti… |
| net4 | K=8 | beyondoxygen | 3 | 0.8861 | 0.8647~1.5001 | 0.0185 | 0.1549 | 6 | 0 | 0 | 1 | bake failed: newBlocks=2048 >= LIMIT 2048; hermetic=false / K=8 (effective 8 of 504 top skin cells): remove batch on even ticks, … |
| net4 | K=8 | naive | 3 | 0.0650 | 0.0625~0.0674 | 0.0014 | 0.0133 | 6 | 1 | 1 | 0 | sealed: visited=2808 cells, all inside original interior / K=8 (effective 8 of 504 top skin cells): remove batch on even ticks, r… |
| net4 | K=64 | starbeam | 3 | 4.7354 | 3.3935~5.3343 | 0.0123 | 1.4448 | 6 | 1 | 1 | 0 | toggles=64 +A=448 -A=0 groups=1 fallback=false / K=64 (effective 64 of 504 top skin cells): remove batch on even ticks, restore o… |
| net4 | K=64 | gc5 | 3 | 0.1430 | 0.1374~0.1437 | 0.0004 | 0.0783 | 2 | 0 | 0 | 15 | not sealed: blocks=1025 > cap 1024; queue non-empty / K=64 (effective 64 of 504 top skin cells): remove batch on even ticks, rest… |
| net4 | K=64 | northstar | 3 | 0.5935 | 0.5931~0.5973 | 0.0015 | 0.0107 | 2 | 1 | 1 | 60 | sealed: visited=2808 <= cap 4096 / K=64 (effective 64 of 504 top skin cells): remove batch on even ticks, restore on odd ticks, 3… |
| net4 | K=64 | adastra | 3 | 0.7895 | 0.7454~1.0842 | 0.0021 | 0.5581 | 2 | 0 | 1 | 95 | queue exhausted; filled=2808 (< limit 6000); no sealed verdict / K=64 (effective 64 of 504 top skin cells): remove batch on even … |
| net4 | K=64 | beyondoxygen | 3 | 0.8825 | 0.8639~1.4679 | 0.0023 | 0.1648 | 6 | 0 | 0 | 1 | bake failed: newBlocks=2048 >= LIMIT 2048; hermetic=false / K=64 (effective 64 of 504 top skin cells): remove batch on even ticks… |
| net4 | K=64 | naive | 3 | 0.0646 | 0.0629~0.0650 | 0.0002 | 0.0140 | 6 | 1 | 1 | 0 | sealed: visited=2808 cells, all inside original interior / K=64 (effective 64 of 504 top skin cells): remove batch on even ticks,… |
| net4 | K=256 | starbeam | 3 | 10.0581 | 9.3985~14.4874 | 0.0065 | 2.5353 | 6 | 1 | 1 | 0 | toggles=256 +A=1366 -A=14 groups=1 fallback=false / K=256 (effective 256 of 504 top skin cells): remove batch on even ticks, rest… |
| net4 | K=256 | gc5 | 3 | 0.2614 | 0.2099~0.2664 | 0.0002 | 0.1391 | 2 | 0 | 0 | 15 | not sealed: blocks=1025 > cap 1024; queue non-empty / K=256 (effective 256 of 504 top skin cells): remove batch on even ticks, re… |
| net4 | K=256 | northstar | 3 | 0.5991 | 0.5794~0.6315 | 0.0004 | 0.0110 | 2 | 1 | 1 | 59 | sealed: visited=2808 <= cap 4096 / K=256 (effective 256 of 504 top skin cells): remove batch on even ticks, restore on odd ticks,… |
| net4 | K=256 | adastra | 3 | 0.7953 | 0.7418~0.8442 | 0.0005 | 0.5678 | 2 | 0 | 1 | 95 | queue exhausted; filled=2808 (< limit 6000); no sealed verdict / K=256 (effective 256 of 504 top skin cells): remove batch on eve… |
| net4 | K=256 | beyondoxygen | 3 | 0.8630 | 0.8211~0.8852 | 0.0006 | 0.1623 | 6 | 0 | 0 | 1 | bake failed: newBlocks=2048 >= LIMIT 2048; hermetic=false / K=256 (effective 256 of 504 top skin cells): remove batch on even tic… |
| net4 | K=256 | naive | 3 | 0.0847 | 0.0752~0.1955 | 0.0001 | 0.0192 | 6 | 1 | 1 | 0 | sealed: visited=2808 cells, all inside original interior / K=256 (effective 256 of 504 top skin cells): remove batch on even tick… |
| dumbbell | K=1 | starbeam | 3 | 0.3678 | 0.3051~0.6108 | 0.0613 | 0.1756 | 6 | 1 | 1 | 0 | toggles=1 +A=7 -A=0 groups=2 fallback=false / K=1 (effective 1 of 275 top skin cells): remove batch on even ticks, restore on odd… |
| dumbbell | K=1 | gc5 | 3 | 0.1137 | 0.0955~0.1305 | 0.0190 | 0.0623 | 2 | 1 | 1 | 15 | sealed: blocks=892 <= cap 1024 / K=1 (effective 1 of 275 top skin cells): remove batch on even ticks, restore on odd ticks, 3 cyc… |
| dumbbell | K=1 | northstar | 3 | 0.1715 | 0.1621~0.1779 | 0.0286 | 0.0102 | 2 | 1 | 1 | 29 | sealed: visited=892 <= cap 4096 / K=1 (effective 1 of 275 top skin cells): remove batch on even ticks, restore on odd ticks, 3 cy… |
| dumbbell | K=1 | adastra | 3 | 0.6322 | 0.6167~0.6914 | 0.1054 | 0.5660 | 2 | 0 | 1 | 95 | queue exhausted; filled=892 (< limit 6000); no sealed verdict / K=1 (effective 1 of 275 top skin cells): remove batch on even tic… |
| dumbbell | K=1 | beyondoxygen | 3 | 0.6417 | 0.6070~0.8914 | 0.1070 | 0.1528 | 6 | 1 | 1 | 1 | bake ok: newBlocks=891 (< LIMIT 2048); hermetic=true / K=1 (effective 1 of 275 top skin cells): remove batch on even ticks, resto… |
| dumbbell | K=1 | naive | 3 | 0.0483 | 0.0217~0.0500 | 0.0081 | 0.0087 | 6 | 1 | 1 | 0 | sealed: visited=892 cells, all inside original interior / K=1 (effective 1 of 275 top skin cells): remove batch on even ticks, re… |
| dumbbell | K=8 | starbeam | 3 | 1.0918 | 0.7410~1.2261 | 0.0227 | 0.3439 | 6 | 1 | 1 | 0 | toggles=8 +A=56 -A=0 groups=2 fallback=false / K=8 (effective 8 of 275 top skin cells): remove batch on even ticks, restore on od… |
| dumbbell | K=8 | gc5 | 3 | 0.0930 | 0.0879~0.1022 | 0.0019 | 0.0516 | 2 | 1 | 1 | 15 | sealed: blocks=892 <= cap 1024 / K=8 (effective 8 of 275 top skin cells): remove batch on even ticks, restore on odd ticks, 3 cyc… |
| dumbbell | K=8 | northstar | 3 | 0.3957 | 0.3914~0.4243 | 0.0082 | 0.0114 | 2 | 1 | 1 | 45 | sealed: visited=892 <= cap 4096 / K=8 (effective 8 of 275 top skin cells): remove batch on even ticks, restore on odd ticks, 3 cy… |
| dumbbell | K=8 | adastra | 3 | 0.6149 | 0.6027~0.6244 | 0.0128 | 0.5513 | 2 | 0 | 1 | 95 | queue exhausted; filled=892 (< limit 6000); no sealed verdict / K=8 (effective 8 of 275 top skin cells): remove batch on even tic… |
| dumbbell | K=8 | beyondoxygen | 3 | 0.6109 | 0.5774~0.6956 | 0.0127 | 0.1465 | 6 | 1 | 1 | 1 | bake ok: newBlocks=891 (< LIMIT 2048); hermetic=true / K=8 (effective 8 of 275 top skin cells): remove batch on even ticks, resto… |
| dumbbell | K=8 | naive | 3 | 0.0226 | 0.0215~0.0262 | 0.0005 | 0.0048 | 6 | 1 | 1 | 0 | sealed: visited=892 cells, all inside original interior / K=8 (effective 8 of 275 top skin cells): remove batch on even ticks, re… |
| dumbbell | K=64 | starbeam | 3 | 1.8657 | 1.6663~1.9677 | 0.0049 | 0.5278 | 6 | 1 | 1 | 0 | toggles=64 +A=448 -A=0 groups=2 fallback=false / K=64 (effective 64 of 275 top skin cells): remove batch on even ticks, restore o… |
| dumbbell | K=64 | gc5 | 3 | 0.1307 | 0.1242~0.3032 | 0.0003 | 0.0734 | 2 | 1 | 1 | 15 | sealed: blocks=892 <= cap 1024 / K=64 (effective 64 of 275 top skin cells): remove batch on even ticks, restore on odd ticks, 3 c… |
| dumbbell | K=64 | northstar | 3 | 0.4567 | 0.4364~0.8614 | 0.0012 | 0.0122 | 2 | 1 | 1 | 45 | sealed: visited=892 <= cap 4096 / K=64 (effective 64 of 275 top skin cells): remove batch on even ticks, restore on odd ticks, 3 … |
| dumbbell | K=64 | adastra | 3 | 0.6084 | 0.5822~0.6315 | 0.0016 | 0.5350 | 2 | 0 | 1 | 95 | queue exhausted; filled=892 (< limit 6000); no sealed verdict / K=64 (effective 64 of 275 top skin cells): remove batch on even t… |
| dumbbell | K=64 | beyondoxygen | 3 | 0.6075 | 0.5626~0.9704 | 0.0016 | 0.1531 | 6 | 1 | 1 | 1 | bake ok: newBlocks=891 (< LIMIT 2048); hermetic=true / K=64 (effective 64 of 275 top skin cells): remove batch on even ticks, res… |
| dumbbell | K=64 | naive | 3 | 0.0226 | 0.0202~0.0572 | 0.0001 | 0.0046 | 6 | 1 | 1 | 0 | sealed: visited=892 cells, all inside original interior / K=64 (effective 64 of 275 top skin cells): remove batch on even ticks, … |
| dumbbell | K=256 | starbeam | 3 | 6.3884 | 5.5091~7.5806 | 0.0042 | 1.3998 | 6 | 1 | 1 | 0 | toggles=256 +A=1633 -A=6 groups=2 fallback=false / K=256 (effective 256 of 275 top skin cells): remove batch on even ticks, resto… |
| dumbbell | K=256 | gc5 | 3 | 0.1450 | 0.1414~0.1486 | 0.0001 | 0.0720 | 2 | 1 | 1 | 15 | sealed: blocks=892 <= cap 1024 / K=256 (effective 256 of 275 top skin cells): remove batch on even ticks, restore on odd ticks, 3… |
| dumbbell | K=256 | northstar | 3 | 0.4469 | 0.4183~0.4497 | 0.0003 | 0.0123 | 2 | 1 | 1 | 45 | sealed: visited=892 <= cap 4096 / K=256 (effective 256 of 275 top skin cells): remove batch on even ticks, restore on odd ticks, … |
| dumbbell | K=256 | adastra | 3 | 0.6079 | 0.5864~0.6411 | 0.0004 | 0.5455 | 2 | 0 | 1 | 95 | queue exhausted; filled=892 (< limit 6000); no sealed verdict / K=256 (effective 256 of 275 top skin cells): remove batch on even… |
| dumbbell | K=256 | beyondoxygen | 3 | 0.5871 | 0.5762~0.6166 | 0.0004 | 0.1638 | 6 | 1 | 1 | 1 | bake ok: newBlocks=891 (< LIMIT 2048); hermetic=true / K=256 (effective 256 of 275 top skin cells): remove batch on even ticks, r… |
| dumbbell | K=256 | naive | 3 | 0.0564 | 0.0481~0.1012 | 0.0000 | 0.0155 | 6 | 1 | 1 | 0 | sealed: visited=892 cells, all inside original interior / K=256 (effective 256 of 275 top skin cells): remove batch on even ticks… |

## 6. batch_same_class（单 tick 一批同分类编辑：barrier 位图不变）

K = 一批的总编辑数：ceil(K/2) 个 PASSABLE→另一 PASSABLE + floor(K/2) 个 BARRIER→另一 BARRIER（box10 只有 600 个 barrier 格，无法各 K 个，故按总 K 对半；见 README）。Starbeam 做 diff 后**跳过引擎**（compute=0）；beyond-oxygen 因任何方块改动都标 dirty 而重烤；naive 按“任何变化都重扫”付出整间 BFS；GC5/AdAstra/Northstar 的周期扫描不受编辑影响（但主窗口对齐使其在 tick 0 恰好扫描）。

| geometry | param | engine | runs | total_ms | range | per_edit | p95 | rounds | sealed_end | completed_end | settle_ticks | note |
|---|---|---|---|---|---|---|---|---|---|---|---|---|
| box10 | K=64 | starbeam | 3 | 0.0000 | 0.0000~0.0000 | 0.0000 | 0.0000 | 0 | 1 | 1 | 0 | diff: barrier class unchanged; engine not called / K=64 same-class edits in one tick: 32 PASSABLE->PASSABLE + 32 BARRIER->BARRIER… |
| box10 | K=64 | gc5 | 3 | 0.0789 | 0.0750~0.0869 | 0.0012 | 0.0789 | 1 | 1 | 1 | 0 | sealed: blocks=1000 <= cap 1024 / K=64 same-class edits in one tick: 32 PASSABLE->PASSABLE + 32 BARRIER->BARRIER (effective 64); … |
| box10 | K=64 | northstar | 3 | 0.2156 | 0.2147~0.2940 | 0.0034 | 0.0012 | 2 | 1 | 1 | 36 | sealed: visited=1000 <= cap 4096 / K=64 same-class edits in one tick: 32 PASSABLE->PASSABLE + 32 BARRIER->BARRIER (effective 64);… |
| box10 | K=64 | adastra | 3 | 0.0639 | 0.0551~0.0942 | 0.0010 | 0.0639 | 1 | 0 | 1 | 0 | queue exhausted; filled=1000 (< limit 6000); no sealed verdict / K=64 same-class edits in one tick: 32 PASSABLE->PASSABLE + 32 BA… |
| box10 | K=64 | beyondoxygen | 3 | 0.1298 | 0.0777~0.1978 | 0.0020 | 0.0000 | 1 | 1 | 1 | 1 | bake ok: newBlocks=999 (< LIMIT 2048); hermetic=true / K=64 same-class edits in one tick: 32 PASSABLE->PASSABLE + 32 BARRIER->BAR… |
| box10 | K=64 | naive | 3 | 0.0034 | 0.0033~0.0035 | 0.0001 | 0.0034 | 1 | 1 | 1 | 0 | sealed: visited=1000 cells, all inside original interior / K=64 same-class edits in one tick: 32 PASSABLE->PASSABLE + 32 BARRIER-… |
| box10 | K=1024 | starbeam | 3 | 0.0000 | 0.0000~0.0000 | 0.0000 | 0.0000 | 0 | 1 | 1 | 0 | diff: barrier class unchanged; engine not called / K=1024 same-class edits in one tick: 512 PASSABLE->PASSABLE + 512 BARRIER->BAR… |
| box10 | K=1024 | gc5 | 3 | 0.0913 | 0.0802~0.0971 | 0.0001 | 0.0913 | 1 | 1 | 1 | 0 | sealed: blocks=1000 <= cap 1024 / K=1024 same-class edits in one tick: 512 PASSABLE->PASSABLE + 512 BARRIER->BARRIER (effective 1… |
| box10 | K=1024 | northstar | 3 | 0.2044 | 0.1917~0.2233 | 0.0002 | 0.0002 | 2 | 1 | 1 | 36 | sealed: visited=1000 <= cap 4096 / K=1024 same-class edits in one tick: 512 PASSABLE->PASSABLE + 512 BARRIER->BARRIER (effective … |
| box10 | K=1024 | adastra | 3 | 0.0777 | 0.0735~0.1026 | 0.0001 | 0.0777 | 1 | 0 | 1 | 0 | queue exhausted; filled=1000 (< limit 6000); no sealed verdict / K=1024 same-class edits in one tick: 512 PASSABLE->PASSABLE + 51… |
| box10 | K=1024 | beyondoxygen | 3 | 0.0846 | 0.0823~0.0856 | 0.0001 | 0.0000 | 1 | 1 | 1 | 1 | bake ok: newBlocks=999 (< LIMIT 2048); hermetic=true / K=1024 same-class edits in one tick: 512 PASSABLE->PASSABLE + 512 BARRIER-… |
| box10 | K=1024 | naive | 3 | 0.0033 | 0.0033~0.0037 | 0.0000 | 0.0033 | 1 | 1 | 1 | 0 | sealed: visited=1000 cells, all inside original interior / K=1024 same-class edits in one tick: 512 PASSABLE->PASSABLE + 512 BARR… |
| box16 | K=64 | starbeam | 3 | 0.0000 | 0.0000~0.0000 | 0.0000 | 0.0000 | 0 | 1 | 1 | 0 | diff: barrier class unchanged; engine not called / K=64 same-class edits in one tick: 32 PASSABLE->PASSABLE + 32 BARRIER->BARRIER… |
| box16 | K=64 | gc5 | 3 | 0.0480 | 0.0479~0.0509 | 0.0008 | 0.0480 | 1 | 0 | 0 | 0 | not sealed: blocks=1025 > cap 1024; queue non-empty / K=64 same-class edits in one tick: 32 PASSABLE->PASSABLE + 32 BARRIER->BARR… |
| box16 | K=64 | northstar | 3 | 0.5365 | 0.5305~0.5846 | 0.0084 | 0.0003 | 2 | 0 | 1 | 82 | leak: visited=4034 queueLeft=66 cap=4096 [early-out: queue non-empty and visited+queue>=cap] / K=64 same-class edits in one tick:… |
| box16 | K=64 | adastra | 3 | 0.3352 | 0.3326~0.3501 | 0.0052 | 0.3352 | 1 | 0 | 1 | 0 | queue exhausted; filled=4096 (< limit 6000); no sealed verdict / K=64 same-class edits in one tick: 32 PASSABLE->PASSABLE + 32 BA… |
| box16 | K=64 | beyondoxygen | 3 | 0.1155 | 0.0994~0.1191 | 0.0018 | 0.0000 | 1 | 0 | 0 | 1 | bake failed: newBlocks=2050 >= LIMIT 2048; hermetic=false / K=64 same-class edits in one tick: 32 PASSABLE->PASSABLE + 32 BARRIER… |
| box16 | K=64 | naive | 3 | 0.0148 | 0.0140~0.0151 | 0.0002 | 0.0148 | 1 | 1 | 1 | 0 | sealed: visited=4096 cells, all inside original interior / K=64 same-class edits in one tick: 32 PASSABLE->PASSABLE + 32 BARRIER-… |
| box16 | K=1024 | starbeam | 3 | 0.0000 | 0.0000~0.0000 | 0.0000 | 0.0000 | 0 | 1 | 1 | 0 | diff: barrier class unchanged; engine not called / K=1024 same-class edits in one tick: 512 PASSABLE->PASSABLE + 512 BARRIER->BAR… |
| box16 | K=1024 | gc5 | 3 | 0.0482 | 0.0476~0.0630 | 0.0000 | 0.0482 | 1 | 0 | 0 | 0 | not sealed: blocks=1025 > cap 1024; queue non-empty / K=1024 same-class edits in one tick: 512 PASSABLE->PASSABLE + 512 BARRIER->… |
| box16 | K=1024 | northstar | 3 | 0.5489 | 0.5279~0.9802 | 0.0005 | 0.0005 | 2 | 0 | 1 | 82 | leak: visited=4034 queueLeft=66 cap=4096 [early-out: queue non-empty and visited+queue>=cap] / K=1024 same-class edits in one tic… |
| box16 | K=1024 | adastra | 3 | 0.3491 | 0.3388~0.3505 | 0.0003 | 0.3491 | 1 | 0 | 1 | 0 | queue exhausted; filled=4096 (< limit 6000); no sealed verdict / K=1024 same-class edits in one tick: 512 PASSABLE->PASSABLE + 51… |
| box16 | K=1024 | beyondoxygen | 3 | 0.1035 | 0.0968~0.1249 | 0.0001 | 0.0000 | 1 | 0 | 0 | 1 | bake failed: newBlocks=2050 >= LIMIT 2048; hermetic=false / K=1024 same-class edits in one tick: 512 PASSABLE->PASSABLE + 512 BAR… |
| box16 | K=1024 | naive | 3 | 0.0139 | 0.0136~0.0146 | 0.0000 | 0.0139 | 1 | 1 | 1 | 0 | sealed: visited=4096 cells, all inside original interior / K=1024 same-class edits in one tick: 512 PASSABLE->PASSABLE + 512 BARR… |
| shell64 | K=64 | starbeam | 2 | 0.0000 | 0.0000~0.0000 | 0.0000 | 0.0000 | 0 | 1 | 1 | 0 | diff: barrier class unchanged; engine not called / K=64 same-class edits in one tick: 32 PASSABLE->PASSABLE + 32 BARRIER->BARRIER… |
| shell64 | K=64 | gc5 | 2 | 0.0502 | 0.0473~0.0530 | 0.0008 | 0.0502 | 1 | 0 | 0 | 0 | not sealed: blocks=1025 > cap 1024; queue non-empty / K=64 same-class edits in one tick: 32 PASSABLE->PASSABLE + 32 BARRIER->BARR… |
| shell64 | K=64 | northstar | 2 | 0.2567 | 0.2537~0.2596 | 0.0040 | 0.0002 | 2 | 0 | 1 | 62 | leak: visited=3392 queueLeft=704 cap=4096 [early-out: queue non-empty and visited+queue>=cap] / K=64 same-class edits in one tick… |
| shell64 | K=64 | adastra | 2 | 0.4986 | 0.4906~0.5066 | 0.0078 | 0.4986 | 1 | 0 | 0 | 0 | limit 6000 reached; scan truncated; no sealed verdict / K=64 same-class edits in one tick: 32 PASSABLE->PASSABLE + 32 BARRIER->BA… |
| shell64 | K=64 | beyondoxygen | 2 | 0.0981 | 0.0927~0.1034 | 0.0015 | 0.0000 | 1 | 0 | 0 | 1 | bake failed: newBlocks=2051 >= LIMIT 2048; hermetic=false / K=64 same-class edits in one tick: 32 PASSABLE->PASSABLE + 32 BARRIER… |
| shell64 | K=64 | naive | 2 | 0.7732 | 0.7700~0.7764 | 0.0121 | 0.7732 | 1 | 1 | 1 | 0 | sealed: visited=238328 cells, all inside original interior / K=64 same-class edits in one tick: 32 PASSABLE->PASSABLE + 32 BARRIE… |
| shell128 | K=64 | starbeam | 2 | 0.0000 | 0.0000~0.0000 | 0.0000 | 0.0000 | 0 | 1 | 1 | 0 | diff: barrier class unchanged; engine not called / K=64 same-class edits in one tick: 32 PASSABLE->PASSABLE + 32 BARRIER->BARRIER… |
| shell128 | K=64 | gc5 | 2 | 0.0821 | 0.0524~0.1118 | 0.0013 | 0.0821 | 1 | 0 | 0 | 0 | not sealed: blocks=1025 > cap 1024; queue non-empty / K=64 same-class edits in one tick: 32 PASSABLE->PASSABLE + 32 BARRIER->BARR… |
| shell128 | K=64 | northstar | 2 | 0.3242 | 0.2618~0.3865 | 0.0051 | 0.0004 | 2 | 0 | 1 | 62 | leak: visited=3392 queueLeft=704 cap=4096 [early-out: queue non-empty and visited+queue>=cap] / K=64 same-class edits in one tick… |
| shell128 | K=64 | adastra | 2 | 0.6231 | 0.5158~0.7304 | 0.0097 | 0.6231 | 1 | 0 | 0 | 0 | limit 6000 reached; scan truncated; no sealed verdict / K=64 same-class edits in one tick: 32 PASSABLE->PASSABLE + 32 BARRIER->BA… |
| shell128 | K=64 | beyondoxygen | 2 | 0.0992 | 0.0978~0.1006 | 0.0016 | 0.0000 | 1 | 0 | 0 | 1 | bake failed: newBlocks=2051 >= LIMIT 2048; hermetic=false / K=64 same-class edits in one tick: 32 PASSABLE->PASSABLE + 32 BARRIER… |
| shell128 | K=64 | naive | 2 | 14.7544 | 14.6345~14.8744 | 0.2305 | 14.7544 | 1 | 1 | 1 | 0 | sealed: visited=2000376 cells, all inside original interior / K=64 same-class edits in one tick: 32 PASSABLE->PASSABLE + 32 BARRI… |
| shell200 | K=64 | starbeam | 1 | 0.0000 | 0.0000~0.0000 | 0.0000 | 0.0000 | 0 | 1 | 1 | 0 | diff: barrier class unchanged; engine not called / K=64 same-class edits in one tick: 32 PASSABLE->PASSABLE + 32 BARRIER->BARRIER… |
| shell200 | K=64 | gc5 | 1 | 0.0988 | 0.0988~0.0988 | 0.0015 | 0.0988 | 1 | 0 | 0 | 0 | not sealed: blocks=1025 > cap 1024; queue non-empty / K=64 same-class edits in one tick: 32 PASSABLE->PASSABLE + 32 BARRIER->BARR… |
| shell200 | K=64 | northstar | 1 | 0.3149 | 0.3149~0.3149 | 0.0049 | 0.0003 | 2 | 0 | 1 | 62 | leak: visited=3392 queueLeft=704 cap=4096 [early-out: queue non-empty and visited+queue>=cap] / K=64 same-class edits in one tick… |
| shell200 | K=64 | adastra | 1 | 0.5394 | 0.5394~0.5394 | 0.0084 | 0.5394 | 1 | 0 | 0 | 0 | limit 6000 reached; scan truncated; no sealed verdict / K=64 same-class edits in one tick: 32 PASSABLE->PASSABLE + 32 BARRIER->BA… |
| shell200 | K=64 | beyondoxygen | 1 | 0.2002 | 0.2002~0.2002 | 0.0031 | 0.0000 | 1 | 0 | 0 | 1 | bake failed: newBlocks=2051 >= LIMIT 2048; hermetic=false / K=64 same-class edits in one tick: 32 PASSABLE->PASSABLE + 32 BARRIER… |
| shell200 | K=64 | naive | 1 | 155.6606 | 155.6606~155.6606 | 2.4322 | 155.6606 | 1 | 1 | 1 | 0 | sealed: visited=7762392 cells, all inside original interior / K=64 same-class edits in one tick: 32 PASSABLE->PASSABLE + 32 BARRI… |
| net4 | K=64 | starbeam | 3 | 0.0000 | 0.0000~0.0000 | 0.0000 | 0.0000 | 0 | 1 | 1 | 0 | diff: barrier class unchanged; engine not called / K=64 same-class edits in one tick: 32 PASSABLE->PASSABLE + 32 BARRIER->BARRIER… |
| net4 | K=64 | gc5 | 3 | 0.0512 | 0.0493~0.0652 | 0.0008 | 0.0512 | 1 | 0 | 0 | 0 | not sealed: blocks=1025 > cap 1024; queue non-empty / K=64 same-class edits in one tick: 32 PASSABLE->PASSABLE + 32 BARRIER->BARR… |
| net4 | K=64 | northstar | 3 | 0.7130 | 0.7014~0.7265 | 0.0111 | 0.0003 | 2 | 1 | 1 | 64 | sealed: visited=2808 <= cap 4096 / K=64 same-class edits in one tick: 32 PASSABLE->PASSABLE + 32 BARRIER->BARRIER (effective 64);… |
| net4 | K=64 | adastra | 3 | 0.2021 | 0.2004~0.2055 | 0.0032 | 0.2021 | 1 | 0 | 1 | 0 | queue exhausted; filled=2808 (< limit 6000); no sealed verdict / K=64 same-class edits in one tick: 32 PASSABLE->PASSABLE + 32 BA… |
| net4 | K=64 | beyondoxygen | 3 | 0.1328 | 0.1265~0.1501 | 0.0021 | 0.0000 | 1 | 0 | 0 | 1 | bake failed: newBlocks=2048 >= LIMIT 2048; hermetic=false / K=64 same-class edits in one tick: 32 PASSABLE->PASSABLE + 32 BARRIER… |
| net4 | K=64 | naive | 3 | 0.0139 | 0.0113~0.0268 | 0.0002 | 0.0139 | 1 | 1 | 1 | 0 | sealed: visited=2808 cells, all inside original interior / K=64 same-class edits in one tick: 32 PASSABLE->PASSABLE + 32 BARRIER-… |
| net4 | K=1024 | starbeam | 3 | 0.0000 | 0.0000~0.0000 | 0.0000 | 0.0000 | 0 | 1 | 1 | 0 | diff: barrier class unchanged; engine not called / K=1024 same-class edits in one tick: 512 PASSABLE->PASSABLE + 512 BARRIER->BAR… |
| net4 | K=1024 | gc5 | 3 | 0.0675 | 0.0673~0.1437 | 0.0001 | 0.0675 | 1 | 0 | 0 | 0 | not sealed: blocks=1025 > cap 1024; queue non-empty / K=1024 same-class edits in one tick: 512 PASSABLE->PASSABLE + 512 BARRIER->… |
| net4 | K=1024 | northstar | 3 | 0.6769 | 0.6694~0.6880 | 0.0007 | 0.0002 | 2 | 1 | 1 | 64 | sealed: visited=2808 <= cap 4096 / K=1024 same-class edits in one tick: 512 PASSABLE->PASSABLE + 512 BARRIER->BARRIER (effective … |
| net4 | K=1024 | adastra | 3 | 0.2016 | 0.1993~0.2103 | 0.0002 | 0.2016 | 1 | 0 | 1 | 0 | queue exhausted; filled=2808 (< limit 6000); no sealed verdict / K=1024 same-class edits in one tick: 512 PASSABLE->PASSABLE + 51… |
| net4 | K=1024 | beyondoxygen | 3 | 0.1750 | 0.1483~0.1935 | 0.0002 | 0.0000 | 1 | 0 | 0 | 1 | bake failed: newBlocks=2048 >= LIMIT 2048; hermetic=false / K=1024 same-class edits in one tick: 512 PASSABLE->PASSABLE + 512 BAR… |
| net4 | K=1024 | naive | 3 | 0.0124 | 0.0111~0.0136 | 0.0000 | 0.0124 | 1 | 1 | 1 | 0 | sealed: visited=2808 cells, all inside original interior / K=1024 same-class edits in one tick: 512 PASSABLE->PASSABLE + 512 BARR… |
| dumbbell | K=64 | starbeam | 3 | 0.0000 | 0.0000~0.0000 | 0.0000 | 0.0000 | 0 | 1 | 1 | 0 | diff: barrier class unchanged; engine not called / K=64 same-class edits in one tick: 32 PASSABLE->PASSABLE + 32 BARRIER->BARRIER… |
| dumbbell | K=64 | gc5 | 3 | 0.0586 | 0.0562~0.0628 | 0.0009 | 0.0586 | 1 | 1 | 1 | 0 | sealed: blocks=892 <= cap 1024 / K=64 same-class edits in one tick: 32 PASSABLE->PASSABLE + 32 BARRIER->BARRIER (effective 64); b… |
| dumbbell | K=64 | northstar | 3 | 0.1571 | 0.1560~0.1743 | 0.0025 | 0.0002 | 2 | 1 | 1 | 34 | sealed: visited=892 <= cap 4096 / K=64 same-class edits in one tick: 32 PASSABLE->PASSABLE + 32 BARRIER->BARRIER (effective 64); … |
| dumbbell | K=64 | adastra | 3 | 0.0601 | 0.0512~0.0622 | 0.0009 | 0.0601 | 1 | 0 | 1 | 0 | queue exhausted; filled=892 (< limit 6000); no sealed verdict / K=64 same-class edits in one tick: 32 PASSABLE->PASSABLE + 32 BAR… |
| dumbbell | K=64 | beyondoxygen | 3 | 0.0916 | 0.0707~0.0979 | 0.0014 | 0.0000 | 1 | 1 | 1 | 1 | bake ok: newBlocks=891 (< LIMIT 2048); hermetic=true / K=64 same-class edits in one tick: 32 PASSABLE->PASSABLE + 32 BARRIER->BAR… |
| dumbbell | K=64 | naive | 3 | 0.0033 | 0.0032~0.0044 | 0.0001 | 0.0033 | 1 | 1 | 1 | 0 | sealed: visited=892 cells, all inside original interior / K=64 same-class edits in one tick: 32 PASSABLE->PASSABLE + 32 BARRIER->… |
| dumbbell | K=1024 | starbeam | 3 | 0.0000 | 0.0000~0.0000 | 0.0000 | 0.0000 | 0 | 1 | 1 | 0 | diff: barrier class unchanged; engine not called / K=1024 same-class edits in one tick: 512 PASSABLE->PASSABLE + 512 BARRIER->BAR… |
| dumbbell | K=1024 | gc5 | 3 | 0.0526 | 0.0511~0.0604 | 0.0001 | 0.0526 | 1 | 1 | 1 | 0 | sealed: blocks=892 <= cap 1024 / K=1024 same-class edits in one tick: 512 PASSABLE->PASSABLE + 512 BARRIER->BARRIER (effective 10… |
| dumbbell | K=1024 | northstar | 3 | 0.1774 | 0.1747~0.1774 | 0.0002 | 0.0004 | 2 | 1 | 1 | 34 | sealed: visited=892 <= cap 4096 / K=1024 same-class edits in one tick: 512 PASSABLE->PASSABLE + 512 BARRIER->BARRIER (effective 1… |
| dumbbell | K=1024 | adastra | 3 | 0.0612 | 0.0573~0.0682 | 0.0001 | 0.0612 | 1 | 0 | 1 | 0 | queue exhausted; filled=892 (< limit 6000); no sealed verdict / K=1024 same-class edits in one tick: 512 PASSABLE->PASSABLE + 512… |
| dumbbell | K=1024 | beyondoxygen | 3 | 0.0823 | 0.0649~0.0916 | 0.0001 | 0.0000 | 1 | 1 | 1 | 1 | bake ok: newBlocks=891 (< LIMIT 2048); hermetic=true / K=1024 same-class edits in one tick: 512 PASSABLE->PASSABLE + 512 BARRIER-… |
| dumbbell | K=1024 | naive | 3 | 0.0090 | 0.0038~0.0091 | 0.0000 | 0.0090 | 1 | 1 | 1 | 0 | sealed: visited=892 cells, all inside original interior / K=1024 same-class edits in one tick: 512 PASSABLE->PASSABLE + 512 BARRI… |

## 7. dumbbell_plug（9 格 plug：一次拆→下一 tick 补回；20 循环 = 40 tick）

Starbeam 预期群数 2（拆后 1，补回 2）；Starbeam `A`/`groups` 取自 tick 结束时的引擎状态（raw.csv 每 tick 有记录）。其他 runner 的 `sealed_end` 是 settle 后的判定。

| geometry | engine | runs | total_ms | range | per_edit | p50 | p95 | rounds | sealed_end | completed_end | settle_ticks | A_end | groups_end | note |
|---|---|---|---|---|---|---|---|---|---|---|---|---|---|---|
| dumbbell | starbeam | 3 | 6.0584 | 5.5170~8.3878 | 0.0168 | 0.1800 | 0.2680 | 40 | 1 | 1 | 0 | 1784 | 2 | toggles=9 +A=0 -A=9 groups=2 fallback=false / all 9 plug cells removed on even ticks, restored on odd ticks; 20 cycles (40 ticks) |
| dumbbell | gc5 | 3 | 0.1898 | 0.1562~0.2317 | 0.0005 | 0.0000 | 0.0000 | 3 | 1 | 1 | 1 |  |  | sealed: blocks=892 <= cap 1024 / all 9 plug cells removed on even ticks, restored on odd ticks; 20 cycles (40 ticks) |
| dumbbell | northstar | 3 | 0.5082 | 0.4658~0.5764 | 0.0014 | 0.0001 | 0.0176 | 3 | 1 | 1 | 30 |  |  | sealed: visited=892 <= cap 4096 / all 9 plug cells removed on even ticks, restored on odd ticks; 20 cycles (40 ticks) |
| dumbbell | adastra | 3 | 0.1763 | 0.1705~0.3082 | 0.0005 | 0.0000 | 0.0000 | 2 | 0 | 1 | 61 |  |  | queue exhausted; filled=892 (< limit 6000); no sealed verdict / all 9 plug cells removed on even ticks, restored on odd ticks; 20 cycles (4… |
| dumbbell | beyondoxygen | 3 | 3.3441 | 2.9188~4.0319 | 0.0093 | 0.0870 | 0.1242 | 40 | 1 | 1 | 1 |  |  | bake ok: newBlocks=891 (< LIMIT 2048); hermetic=true / all 9 plug cells removed on even ticks, restored on odd ticks; 20 cycles (40 ticks) |
| dumbbell | naive | 3 | 0.4003 | 0.3899~0.4084 | 0.0011 | 0.0075 | 0.0131 | 40 | 1 | 1 | 0 |  |  | sealed: visited=892 cells, all inside original interior / all 9 plug cells removed on even ticks, restored on odd ticks; 20 cycles (40 tick… |

## 8. extreme 子集（shell128 / shell200：baseline + idle_1s + toggle_1 20 tick + rate_sweep r=1,4 + batch_wall K=64,256 + batch_same_class K=64）

与前面各表重复，这里按几何集中展示极限规模下的结果。大几何的校验为轻量 oracle（A/groups/sealed 计数；verify/partition 对 >500k 内部格默认跳过，见 validation.csv 的 note）。

| geometry | scenario | param | engine | runs | total_ms | range | per_edit | p95 | steady20 | sealed_end | completed_end | rounds | settle_ticks | converged | note |
|---|---|---|---|---|---|---|---|---|---|---|---|---|---|---|---|
| shell128 | baseline |  | starbeam | 2 | 168.0725 | 162.0742~174.0708 |  | 168.0725 | 3361.4500 | 1 | 1 | 1 | 0 | 1 | A=2000376 groups=1 / initial index build / first full scan |
| shell128 | baseline |  | gc5 | 2 | 0.0861 | 0.0793~0.0929 |  | 0.0861 | 1.7220 | 0 | 0 | 1 | 0 | 1 | not sealed: blocks=1025 > cap 1024; queue non-empty / initial index build / first full scan |
| shell128 | baseline |  | northstar | 2 | 0.3245 | 0.3171~0.3319 |  | 0.0263 | 0.2950 | 0 | 1 | 1 | 0 | 1 | leak: visited=3392 queueLeft=704 cap=4096 [early-out: queue non-empty and visited+queue>=cap] / ini… |
| shell128 | baseline |  | adastra | 2 | 0.5771 | 0.5716~0.5826 |  | 0.5771 | 11.5420 | 0 | 0 | 1 | 0 | 1 | limit 6000 reached; scan truncated; no sealed verdict / initial index build / first full scan |
| shell128 | baseline |  | beyondoxygen | 2 | 0.1263 | 0.1227~0.1299 |  | 0.1263 | 2.5260 | 0 | 0 | 1 | 0 | 1 | bake failed: newBlocks=2051 >= LIMIT 2048; hermetic=false / initial index build / first full scan |
| shell128 | baseline |  | naive | 2 | 16.9535 | 16.3559~17.5511 |  | 16.9535 | 339.0700 | 1 | 1 | 1 | 0 | 1 | sealed: visited=2000376 cells, all inside original interior / initial index build / first full scan |
| shell128 | idle_1s |  | starbeam | 2 | 0.0000 | 0.0000~0.0000 |  | 0.0000 | 0.0000 | 1 | 1 | 0 | 0 | 1 | baseline index built (unrecorded setup) / 20 idle ticks, no edits |
| shell128 | idle_1s |  | gc5 | 2 | 0.0543 | 0.0538~0.0547 |  | 0.0000 | 0.0543 | 0 | 0 | 1 | 0 | 1 | not sealed: blocks=1025 > cap 1024; queue non-empty / 20 idle ticks, no edits |
| shell128 | idle_1s |  | northstar | 2 | 0.1426 | 0.1343~0.1509 |  | 0.0087 | 0.1214 | 0 | 1 | 1 | 2 | 1 | leak: visited=3392 queueLeft=704 cap=4096 [early-out: queue non-empty and visited+queue>=cap] / 20 … |
| shell128 | idle_1s |  | adastra | 2 | 0.6217 | 0.5615~0.6818 |  | 0.0000 | 0.6217 | 0 | 0 | 1 | 0 | 1 | limit 6000 reached; scan truncated; no sealed verdict / 20 idle ticks, no edits |
| shell128 | idle_1s |  | beyondoxygen | 2 | 0.0000 | 0.0000~0.0000 |  | 0.0000 | 0.0000 | 0 | 0 | 0 | 0 | 1 | bake failed: newBlocks=2051 >= LIMIT 2048; hermetic=false / 20 idle ticks, no edits |
| shell128 | idle_1s |  | naive | 2 | 0.0000 | 0.0000~0.0000 |  | 0.0000 | 0.0000 | 1 | 1 | 0 | 0 | 1 | sealed: visited=2000376 cells, all inside original interior / 20 idle ticks, no edits |
| shell128 | toggle_1 |  | starbeam | 2 | 390.9629 | 385.9256~396.0001 | 19.5481 | 41.0866 | 390.9629 | 1 | 1 | 20 | 0 | 1 | toggles=1 +A=126 -A=0 groups=1 fallback=false / top-centre skin cell: remove on even ticks, restore… |
| shell128 | toggle_1 |  | gc5 | 2 | 0.1018 | 0.0989~0.1047 | 0.0051 | 0.0000 | 0.0532 | 0 | 0 | 2 | 1 | 1 | not sealed: blocks=1025 > cap 1024; queue non-empty / top-centre skin cell: remove on even ticks, r… |
| shell128 | toggle_1 |  | northstar | 2 | 0.2658 | 0.2653~0.2662 | 0.0133 | 0.0077 | 0.1062 | 0 | 1 | 2 | 43 | 1 | leak: visited=3392 queueLeft=704 cap=4096 [early-out: queue non-empty and visited+queue>=cap] / top… |
| shell128 | toggle_1 |  | adastra | 2 | 1.0633 | 1.0371~1.0896 | 0.0532 | 0.0000 | 0.5212 | 0 | 0 | 2 | 81 | 1 | limit 6000 reached; scan truncated; no sealed verdict / top-centre skin cell: remove on even ticks,… |
| shell128 | toggle_1 |  | beyondoxygen | 2 | 1.4694 | 1.4090~1.5298 | 0.0735 | 0.0978 | 1.4028 | 0 | 0 | 20 | 1 | 1 | bake failed: newBlocks=2051 >= LIMIT 2048; hermetic=false / top-centre skin cell: remove on even ti… |
| shell128 | toggle_1 |  | naive | 2 | 326.7118 | 316.4263~336.9972 | 16.3356 | 18.4731 | 326.7118 | 1 | 1 | 20 | 0 | 1 | sealed: visited=2000376 cells, all inside original interior / top-centre skin cell: remove on even … |
| shell128 | rate_sweep | r=1 | starbeam | 2 | 948.8732 | 922.5280~975.2183 | 47.4437 | 96.7298 | 948.8732 | 0 | 1 | 20 | 0 | 1 | toggles=1 +A=0 -A=126 groups=1 fallback=false / r=1 distinct top skin cells toggled per tick; 20 ti… |
| shell128 | rate_sweep | r=1 | gc5 | 2 | 0.1116 | 0.1082~0.1150 | 0.0056 | 0.0000 | 0.0579 | 0 | 0 | 2 | 1 | 1 | not sealed: blocks=1025 > cap 1024; queue non-empty / r=1 distinct top skin cells toggled per tick;… |
| shell128 | rate_sweep | r=1 | northstar | 2 | 0.2931 | 0.2858~0.3004 | 0.0147 | 0.0096 | 0.1291 | 0 | 1 | 2 | 43 | 1 | leak: visited=3392 queueLeft=704 cap=4096 [early-out: queue non-empty and visited+queue>=cap] / r=1… |
| shell128 | rate_sweep | r=1 | adastra | 2 | 1.0513 | 1.0479~1.0547 | 0.0526 | 0.0000 | 0.5108 | 0 | 0 | 2 | 81 | 1 | limit 6000 reached; scan truncated; no sealed verdict / r=1 distinct top skin cells toggled per tic… |
| shell128 | rate_sweep | r=1 | beyondoxygen | 2 | 1.7367 | 1.5825~1.8909 | 0.0868 | 0.1194 | 1.6715 | 0 | 0 | 20 | 1 | 1 | bake failed: newBlocks=2051 >= LIMIT 2048; hermetic=false / r=1 distinct top skin cells toggled per… |
| shell128 | rate_sweep | r=1 | naive | 2 | 322.5311 | 304.0591~341.0031 | 16.1266 | 18.6269 | 322.5311 | 0 | 1 | 20 | 0 | 1 | leak: visited=2000396 cells incl. outside original interior / PAD ring / r=1 distinct top skin cell… |
| shell128 | rate_sweep | r=4 | starbeam | 2 | 831.2428 | 801.5159~860.9697 | 10.3905 | 44.9519 | 831.2428 | 0 | 1 | 20 | 0 | 1 | toggles=4 +A=0 -A=504 groups=1 fallback=false / r=4 distinct top skin cells toggled per tick; 20 ti… |
| shell128 | rate_sweep | r=4 | gc5 | 2 | 0.1235 | 0.1166~0.1303 | 0.0015 | 0.0000 | 0.0557 | 0 | 0 | 2 | 1 | 1 | not sealed: blocks=1025 > cap 1024; queue non-empty / r=4 distinct top skin cells toggled per tick;… |
| shell128 | rate_sweep | r=4 | northstar | 2 | 0.2486 | 0.2265~0.2706 | 0.0031 | 0.0080 | 0.1085 | 0 | 1 | 2 | 43 | 1 | leak: visited=3392 queueLeft=704 cap=4096 [early-out: queue non-empty and visited+queue>=cap] / r=4… |
| shell128 | rate_sweep | r=4 | adastra | 2 | 1.0626 | 1.0596~1.0656 | 0.0133 | 0.0000 | 0.5292 | 0 | 0 | 2 | 81 | 1 | limit 6000 reached; scan truncated; no sealed verdict / r=4 distinct top skin cells toggled per tic… |
| shell128 | rate_sweep | r=4 | beyondoxygen | 2 | 1.6043 | 1.4168~1.7917 | 0.0201 | 0.1177 | 1.5389 | 0 | 0 | 20 | 1 | 1 | bake failed: newBlocks=2051 >= LIMIT 2048; hermetic=false / r=4 distinct top skin cells toggled per… |
| shell128 | rate_sweep | r=4 | naive | 2 | 309.5639 | 305.9307~313.1971 | 3.8695 | 17.2632 | 309.5639 | 0 | 1 | 20 | 0 | 1 | leak: visited=2000456 cells incl. outside original interior / PAD ring / r=4 distinct top skin cell… |
| shell128 | batch_wall | K=64 | starbeam | 2 | 126.6541 | 124.2198~129.0884 | 0.3298 | 41.2364 | 422.1803 | 1 | 1 | 6 | 0 | 1 | toggles=64 +A=8064 -A=0 groups=1 fallback=false / K=64 (effective 64 of 15876 top skin cells): remo… |
| shell128 | batch_wall | K=64 | gc5 | 2 | 0.1233 | 0.1032~0.1435 | 0.0003 | 0.0568 | 0.1893 | 0 | 0 | 2 | 15 | 1 | not sealed: blocks=1025 > cap 1024; queue non-empty / K=64 (effective 64 of 15876 top skin cells): … |
| shell128 | batch_wall | K=64 | northstar | 2 | 0.2819 | 0.2410~0.3228 | 0.0007 | 0.0061 | 0.0823 | 0 | 1 | 2 | 57 | 1 | leak: visited=3392 queueLeft=704 cap=4096 [early-out: queue non-empty and visited+queue>=cap] / K=6… |
| shell128 | batch_wall | K=64 | adastra | 2 | 1.0518 | 1.0243~1.0792 | 0.0027 | 0.5383 | 1.7943 | 0 | 0 | 2 | 95 | 1 | limit 6000 reached; scan truncated; no sealed verdict / K=64 (effective 64 of 15876 top skin cells)… |
| shell128 | batch_wall | K=64 | beyondoxygen | 2 | 0.5966 | 0.5389~0.6542 | 0.0016 | 0.1214 | 1.7147 | 0 | 0 | 6 | 1 | 1 | bake failed: newBlocks=2051 >= LIMIT 2048; hermetic=false / K=64 (effective 64 of 15876 top skin ce… |
| shell128 | batch_wall | K=64 | naive | 2 | 95.7005 | 92.7401~98.6609 | 0.2492 | 18.6403 | 319.0017 | 1 | 1 | 6 | 0 | 1 | sealed: visited=2000376 cells, all inside original interior / K=64 (effective 64 of 15876 top skin … |
| shell128 | batch_wall | K=256 | starbeam | 2 | 171.6416 | 167.8788~175.4043 | 0.1117 | 44.8099 | 572.1385 | 1 | 1 | 6 | 0 | 1 | toggles=256 +A=32256 -A=0 groups=1 fallback=false / K=256 (effective 256 of 15876 top skin cells): … |
| shell128 | batch_wall | K=256 | gc5 | 2 | 0.1522 | 0.1064~0.1980 | 0.0001 | 0.0782 | 0.2605 | 0 | 0 | 2 | 15 | 1 | not sealed: blocks=1025 > cap 1024; queue non-empty / K=256 (effective 256 of 15876 top skin cells)… |
| shell128 | batch_wall | K=256 | northstar | 2 | 0.2740 | 0.2574~0.2905 | 0.0002 | 0.0147 | 0.1152 | 0 | 1 | 2 | 57 | 1 | leak: visited=3392 queueLeft=704 cap=4096 [early-out: queue non-empty and visited+queue>=cap] / K=2… |
| shell128 | batch_wall | K=256 | adastra | 2 | 1.0475 | 1.0349~1.0601 | 0.0007 | 0.5175 | 1.7250 | 0 | 0 | 2 | 95 | 1 | limit 6000 reached; scan truncated; no sealed verdict / K=256 (effective 256 of 15876 top skin cell… |
| shell128 | batch_wall | K=256 | beyondoxygen | 2 | 0.5053 | 0.4900~0.5205 | 0.0003 | 0.0942 | 1.3688 | 0 | 0 | 6 | 1 | 1 | bake failed: newBlocks=2051 >= LIMIT 2048; hermetic=false / K=256 (effective 256 of 15876 top skin … |
| shell128 | batch_wall | K=256 | naive | 2 | 96.8675 | 89.9649~103.7701 | 0.0631 | 17.2756 | 322.8917 | 1 | 1 | 6 | 0 | 1 | sealed: visited=2000376 cells, all inside original interior / K=256 (effective 256 of 15876 top ski… |
| shell128 | batch_same_class | K=64 | starbeam | 2 | 0.0000 | 0.0000~0.0000 | 0.0000 | 0.0000 | 0.0000 | 1 | 1 | 0 | 0 | 1 | diff: barrier class unchanged; engine not called / K=64 same-class edits in one tick: 32 PASSABLE->… |
| shell128 | batch_same_class | K=64 | gc5 | 2 | 0.0821 | 0.0524~0.1118 | 0.0013 | 0.0821 | 1.6420 | 0 | 0 | 1 | 0 | 1 | not sealed: blocks=1025 > cap 1024; queue non-empty / K=64 same-class edits in one tick: 32 PASSABL… |
| shell128 | batch_same_class | K=64 | northstar | 2 | 0.3242 | 0.2618~0.3865 | 0.0051 | 0.0004 | 0.0070 | 0 | 1 | 2 | 62 | 1 | leak: visited=3392 queueLeft=704 cap=4096 [early-out: queue non-empty and visited+queue>=cap] / K=6… |
| shell128 | batch_same_class | K=64 | adastra | 2 | 0.6231 | 0.5158~0.7304 | 0.0097 | 0.6231 | 12.4620 | 0 | 0 | 1 | 0 | 1 | limit 6000 reached; scan truncated; no sealed verdict / K=64 same-class edits in one tick: 32 PASSA… |
| shell128 | batch_same_class | K=64 | beyondoxygen | 2 | 0.0992 | 0.0978~0.1006 | 0.0016 | 0.0000 | 0.0000 | 0 | 0 | 1 | 1 | 1 | bake failed: newBlocks=2051 >= LIMIT 2048; hermetic=false / K=64 same-class edits in one tick: 32 P… |
| shell128 | batch_same_class | K=64 | naive | 2 | 14.7544 | 14.6345~14.8744 | 0.2305 | 14.7544 | 295.0890 | 1 | 1 | 1 | 0 | 1 | sealed: visited=2000376 cells, all inside original interior / K=64 same-class edits in one tick: 32… |
| shell200 | baseline |  | starbeam | 2 | 747.3250 | 722.0151~772.6350 |  | 747.3250 | 14946.5010 | 1 | 1 | 1 | 0 | 1 | A=7762392 groups=1 / initial index build / first full scan |
| shell200 | baseline |  | gc5 | 2 | 0.0746 | 0.0709~0.0782 |  | 0.0746 | 1.4910 | 0 | 0 | 1 | 0 | 1 | not sealed: blocks=1025 > cap 1024; queue non-empty / initial index build / first full scan |
| shell200 | baseline |  | northstar | 2 | 0.3788 | 0.3690~0.3885 |  | 0.0333 | 0.3443 | 0 | 1 | 1 | 0 | 1 | leak: visited=3392 queueLeft=704 cap=4096 [early-out: queue non-empty and visited+queue>=cap] / ini… |
| shell200 | baseline |  | adastra | 2 | 0.5663 | 0.5302~0.6024 |  | 0.5663 | 11.3260 | 0 | 0 | 1 | 0 | 1 | limit 6000 reached; scan truncated; no sealed verdict / initial index build / first full scan |
| shell200 | baseline |  | beyondoxygen | 2 | 0.1216 | 0.1208~0.1223 |  | 0.1216 | 2.4310 | 0 | 0 | 1 | 0 | 1 | bake failed: newBlocks=2051 >= LIMIT 2048; hermetic=false / initial index build / first full scan |
| shell200 | baseline |  | naive | 2 | 162.0200 | 160.6432~163.3967 |  | 162.0200 | 3240.3990 | 1 | 1 | 1 | 0 | 1 | sealed: visited=7762392 cells, all inside original interior / initial index build / first full scan |
| shell200 | idle_1s |  | starbeam | 2 | 0.0000 | 0.0000~0.0000 |  | 0.0000 | 0.0000 | 1 | 1 | 0 | 0 | 1 | baseline index built (unrecorded setup) / 20 idle ticks, no edits |
| shell200 | idle_1s |  | gc5 | 2 | 0.0510 | 0.0495~0.0524 |  | 0.0000 | 0.0510 | 0 | 0 | 1 | 0 | 1 | not sealed: blocks=1025 > cap 1024; queue non-empty / 20 idle ticks, no edits |
| shell200 | idle_1s |  | northstar | 2 | 0.1629 | 0.1407~0.1851 |  | 0.0090 | 0.1335 | 0 | 1 | 1 | 2 | 1 | leak: visited=3392 queueLeft=704 cap=4096 [early-out: queue non-empty and visited+queue>=cap] / 20 … |
| shell200 | idle_1s |  | adastra | 2 | 0.5409 | 0.5140~0.5677 |  | 0.0000 | 0.5409 | 0 | 0 | 1 | 0 | 1 | limit 6000 reached; scan truncated; no sealed verdict / 20 idle ticks, no edits |
| shell200 | idle_1s |  | beyondoxygen | 2 | 0.0000 | 0.0000~0.0000 |  | 0.0000 | 0.0000 | 0 | 0 | 0 | 0 | 1 | bake failed: newBlocks=2051 >= LIMIT 2048; hermetic=false / 20 idle ticks, no edits |
| shell200 | idle_1s |  | naive | 2 | 0.0000 | 0.0000~0.0000 |  | 0.0000 | 0.0000 | 1 | 1 | 0 | 0 | 1 | sealed: visited=7762392 cells, all inside original interior / 20 idle ticks, no edits |
| shell200 | toggle_1 |  | starbeam | 2 | 1412.7678 | 1337.8927~1487.6428 | 70.6384 | 147.5182 | 1412.7678 | 1 | 1 | 20 | 0 | 1 | toggles=1 +A=198 -A=0 groups=1 fallback=false / top-centre skin cell: remove on even ticks, restore… |
| shell200 | toggle_1 |  | gc5 | 2 | 0.1423 | 0.0984~0.1862 | 0.0071 | 0.0000 | 0.0733 | 0 | 0 | 2 | 1 | 1 | not sealed: blocks=1025 > cap 1024; queue non-empty / top-centre skin cell: remove on even ticks, r… |
| shell200 | toggle_1 |  | northstar | 2 | 0.2853 | 0.2821~0.2884 | 0.0143 | 0.0088 | 0.1228 | 0 | 1 | 2 | 43 | 1 | leak: visited=3392 queueLeft=704 cap=4096 [early-out: queue non-empty and visited+queue>=cap] / top… |
| shell200 | toggle_1 |  | adastra | 2 | 1.0683 | 1.0555~1.0811 | 0.0534 | 0.0000 | 0.5445 | 0 | 0 | 2 | 81 | 1 | limit 6000 reached; scan truncated; no sealed verdict / top-centre skin cell: remove on even ticks,… |
| shell200 | toggle_1 |  | beyondoxygen | 2 | 1.5000 | 1.4557~1.5444 | 0.0750 | 0.1062 | 1.4368 | 0 | 0 | 20 | 1 | 1 | bake failed: newBlocks=2051 >= LIMIT 2048; hermetic=false / top-centre skin cell: remove on even ti… |
| shell200 | toggle_1 |  | naive | 2 | 3361.7247 | 3359.2130~3364.2363 | 168.0862 | 181.1723 | 3361.7247 | 1 | 1 | 20 | 0 | 1 | sealed: visited=7762392 cells, all inside original interior / top-centre skin cell: remove on even … |
| shell200 | rate_sweep | r=1 | starbeam | 1 | 3043.7738 | 3043.7738~3043.7738 | 152.1887 | 195.6816 | 3043.7738 | 0 | 1 | 20 | 0 | 1 | toggles=1 +A=0 -A=198 groups=1 fallback=false / r=1 distinct top skin cells toggled per tick; 20 ti… |
| shell200 | rate_sweep | r=1 | gc5 | 1 | 0.1144 | 0.1144~0.1144 | 0.0057 | 0.0000 | 0.0529 | 0 | 0 | 2 | 1 | 1 | not sealed: blocks=1025 > cap 1024; queue non-empty / r=1 distinct top skin cells toggled per tick;… |
| shell200 | rate_sweep | r=1 | northstar | 1 | 0.2981 | 0.2981~0.2981 | 0.0149 | 0.0090 | 0.1306 | 0 | 1 | 2 | 43 | 1 | leak: visited=3392 queueLeft=704 cap=4096 [early-out: queue non-empty and visited+queue>=cap] / r=1… |
| shell200 | rate_sweep | r=1 | adastra | 1 | 1.1558 | 1.1558~1.1558 | 0.0578 | 0.0000 | 0.5349 | 0 | 0 | 2 | 81 | 1 | limit 6000 reached; scan truncated; no sealed verdict / r=1 distinct top skin cells toggled per tic… |
| shell200 | rate_sweep | r=1 | beyondoxygen | 1 | 1.3740 | 1.3740~1.3740 | 0.0687 | 0.0924 | 1.3139 | 0 | 0 | 20 | 1 | 1 | bake failed: newBlocks=2051 >= LIMIT 2048; hermetic=false / r=1 distinct top skin cells toggled per… |
| shell200 | rate_sweep | r=1 | naive | 1 | 3335.0753 | 3335.0753~3335.0753 | 166.7538 | 196.1341 | 3335.0753 | 0 | 1 | 20 | 0 | 1 | leak: visited=7762412 cells incl. outside original interior / PAD ring / r=1 distinct top skin cell… |
| shell200 | rate_sweep | r=4 | starbeam | 1 | 3362.2375 | 3362.2375~3362.2375 | 42.0280 | 349.1561 | 3362.2375 | 0 | 1 | 20 | 0 | 1 | toggles=4 +A=0 -A=792 groups=1 fallback=false / r=4 distinct top skin cells toggled per tick; 20 ti… |
| shell200 | rate_sweep | r=4 | gc5 | 1 | 0.0977 | 0.0977~0.0977 | 0.0012 | 0.0000 | 0.0456 | 0 | 0 | 2 | 1 | 1 | not sealed: blocks=1025 > cap 1024; queue non-empty / r=4 distinct top skin cells toggled per tick;… |
| shell200 | rate_sweep | r=4 | northstar | 1 | 0.5448 | 0.5448~0.5448 | 0.0068 | 0.0168 | 0.2653 | 0 | 1 | 2 | 43 | 1 | leak: visited=3392 queueLeft=704 cap=4096 [early-out: queue non-empty and visited+queue>=cap] / r=4… |
| shell200 | rate_sweep | r=4 | adastra | 1 | 1.0414 | 1.0414~1.0414 | 0.0130 | 0.0000 | 0.5104 | 0 | 0 | 2 | 81 | 1 | limit 6000 reached; scan truncated; no sealed verdict / r=4 distinct top skin cells toggled per tic… |
| shell200 | rate_sweep | r=4 | beyondoxygen | 1 | 1.4285 | 1.4285~1.4285 | 0.0179 | 0.0941 | 1.3629 | 0 | 0 | 20 | 1 | 1 | bake failed: newBlocks=2051 >= LIMIT 2048; hermetic=false / r=4 distinct top skin cells toggled per… |
| shell200 | rate_sweep | r=4 | naive | 1 | 3891.0101 | 3891.0101~3891.0101 | 48.6376 | 217.3382 | 3891.0101 | 0 | 1 | 20 | 0 | 1 | leak: visited=7762472 cells incl. outside original interior / PAD ring / r=4 distinct top skin cell… |
| shell200 | batch_wall | K=64 | starbeam | 1 | 451.4845 | 451.4845~451.4845 | 1.1757 | 146.9336 | 1504.9483 | 1 | 1 | 6 | 0 | 1 | toggles=64 +A=12672 -A=0 groups=1 fallback=false / K=64 (effective 64 of 39204 top skin cells): rem… |
| shell200 | batch_wall | K=64 | gc5 | 1 | 0.0857 | 0.0857~0.0857 | 0.0002 | 0.0416 | 0.1387 | 0 | 0 | 2 | 15 | 1 | not sealed: blocks=1025 > cap 1024; queue non-empty / K=64 (effective 64 of 39204 top skin cells): … |
| shell200 | batch_wall | K=64 | northstar | 1 | 0.2933 | 0.2933~0.2933 | 0.0008 | 0.0059 | 0.0850 | 0 | 1 | 2 | 57 | 1 | leak: visited=3392 queueLeft=704 cap=4096 [early-out: queue non-empty and visited+queue>=cap] / K=6… |
| shell200 | batch_wall | K=64 | adastra | 1 | 1.0697 | 1.0697~1.0697 | 0.0028 | 0.5267 | 1.7557 | 0 | 0 | 2 | 95 | 1 | limit 6000 reached; scan truncated; no sealed verdict / K=64 (effective 64 of 39204 top skin cells)… |
| shell200 | batch_wall | K=64 | beyondoxygen | 1 | 0.4263 | 0.4263~0.4263 | 0.0011 | 0.0800 | 1.2067 | 0 | 0 | 6 | 1 | 1 | bake failed: newBlocks=2051 >= LIMIT 2048; hermetic=false / K=64 (effective 64 of 39204 top skin ce… |
| shell200 | batch_wall | K=64 | naive | 1 | 1042.5768 | 1042.5768~1042.5768 | 2.7150 | 183.8661 | 3475.2560 | 1 | 1 | 6 | 0 | 1 | sealed: visited=7762392 cells, all inside original interior / K=64 (effective 64 of 39204 top skin … |
| shell200 | batch_wall | K=256 | starbeam | 1 | 526.8240 | 526.8240~526.8240 | 0.3430 | 155.3954 | 1756.0800 | 1 | 1 | 6 | 0 | 1 | toggles=256 +A=50688 -A=0 groups=1 fallback=false / K=256 (effective 256 of 39204 top skin cells): … |
| shell200 | batch_wall | K=256 | gc5 | 1 | 0.1844 | 0.1844~0.1844 | 0.0001 | 0.0578 | 0.1927 | 0 | 0 | 2 | 15 | 1 | not sealed: blocks=1025 > cap 1024; queue non-empty / K=256 (effective 256 of 39204 top skin cells)… |
| shell200 | batch_wall | K=256 | northstar | 1 | 0.2810 | 0.2810~0.2810 | 0.0002 | 0.0082 | 0.0953 | 0 | 1 | 2 | 57 | 1 | leak: visited=3392 queueLeft=704 cap=4096 [early-out: queue non-empty and visited+queue>=cap] / K=2… |
| shell200 | batch_wall | K=256 | adastra | 1 | 1.0776 | 1.0776~1.0776 | 0.0007 | 0.5280 | 1.7600 | 0 | 0 | 2 | 95 | 1 | limit 6000 reached; scan truncated; no sealed verdict / K=256 (effective 256 of 39204 top skin cell… |
| shell200 | batch_wall | K=256 | beyondoxygen | 1 | 0.5534 | 0.5534~0.5534 | 0.0004 | 0.1266 | 1.5980 | 0 | 0 | 6 | 1 | 1 | bake failed: newBlocks=2051 >= LIMIT 2048; hermetic=false / K=256 (effective 256 of 39204 top skin … |
| shell200 | batch_wall | K=256 | naive | 1 | 979.3568 | 979.3568~979.3568 | 0.6376 | 168.2222 | 3264.5227 | 1 | 1 | 6 | 0 | 1 | sealed: visited=7762392 cells, all inside original interior / K=256 (effective 256 of 39204 top ski… |
| shell200 | batch_same_class | K=64 | starbeam | 1 | 0.0000 | 0.0000~0.0000 | 0.0000 | 0.0000 | 0.0000 | 1 | 1 | 0 | 0 | 1 | diff: barrier class unchanged; engine not called / K=64 same-class edits in one tick: 32 PASSABLE->… |
| shell200 | batch_same_class | K=64 | gc5 | 1 | 0.0988 | 0.0988~0.0988 | 0.0015 | 0.0988 | 1.9760 | 0 | 0 | 1 | 0 | 1 | not sealed: blocks=1025 > cap 1024; queue non-empty / K=64 same-class edits in one tick: 32 PASSABL… |
| shell200 | batch_same_class | K=64 | northstar | 1 | 0.3149 | 0.3149~0.3149 | 0.0049 | 0.0003 | 0.0060 | 0 | 1 | 2 | 62 | 1 | leak: visited=3392 queueLeft=704 cap=4096 [early-out: queue non-empty and visited+queue>=cap] / K=6… |
| shell200 | batch_same_class | K=64 | adastra | 1 | 0.5394 | 0.5394~0.5394 | 0.0084 | 0.5394 | 10.7880 | 0 | 0 | 1 | 0 | 1 | limit 6000 reached; scan truncated; no sealed verdict / K=64 same-class edits in one tick: 32 PASSA… |
| shell200 | batch_same_class | K=64 | beyondoxygen | 1 | 0.2002 | 0.2002~0.2002 | 0.0031 | 0.0000 | 0.0000 | 0 | 0 | 1 | 1 | 1 | bake failed: newBlocks=2051 >= LIMIT 2048; hermetic=false / K=64 same-class edits in one tick: 32 P… |
| shell200 | batch_same_class | K=64 | naive | 1 | 155.6606 | 155.6606~155.6606 | 2.4322 | 155.6606 | 3113.2120 | 1 | 1 | 1 | 0 | 1 | sealed: visited=7762392 cells, all inside original interior / K=64 same-class edits in one tick: 32… |

## 9. 自动视图：每个 (几何, 工况, param) 中位 total_ms 最低的 runner

**仅按 total_ms 排序，不构成结论**：各 runner 的 `sealed/completed` 语义和体积上限不同（例如 GC5 超过 1024 格直接失败因而更便宜；Ad Astra 不证明密封；beyond-oxygen 含下一 tick 的 bake 在 total 中）。必须同时看 sealed/completed/rounds/note。`starbeam_ms` 与 `starbeam_sealed` 供参照。

| geometry | scenario | param | fastest | fastest_total_ms | starbeam_total_ms | starbeam_end_sealed | fastest_end_sealed | fastest_completed | runs |
|---|---|---|---|---|---|---|---|---|---|
| box5 | baseline |  | naive | 0.0396 | 0.3490 | 1 | 1 | 1 | 3 |
| box5 | idle_1s |  | starbeam | 0.0000 | 0.0000 | 1 | 1 | 1 | 3 |
| box5 | toggle_1 |  | naive | 0.1756 | 2.7791 | 1 | 1 | 1 | 3 |
| box8 | baseline |  | naive | 0.0163 | 0.5920 | 1 | 1 | 1 | 3 |
| box8 | idle_1s |  | starbeam | 0.0000 | 0.0000 | 1 | 1 | 1 | 3 |
| box8 | toggle_1 |  | northstar | 0.4708 | 1.0945 | 1 | 1 | 1 | 3 |
| box10 | baseline |  | naive | 0.0264 | 0.5232 | 1 | 1 | 1 | 3 |
| box10 | idle_1s |  | starbeam | 0.0000 | 0.0000 | 1 | 1 | 1 | 3 |
| box10 | toggle_1 |  | naive | 0.3545 | 2.3063 | 1 | 1 | 1 | 3 |
| box10 | rate_sweep | r=1 | naive | 0.1622 | 2.9437 | 0 | 0 | 1 | 3 |
| box10 | rate_sweep | r=4 | naive | 0.1599 | 4.8838 | 0 | 0 | 1 | 3 |
| box10 | rate_sweep | r=16 | gc5 | 0.1388 | 8.3294 | 0 | 0 | 0 | 3 |
| box10 | rate_sweep | r=64 | gc5 | 0.1263 | 10.2532 | 0 | 0 | 0 | 3 |
| box10 | batch_wall | K=1 | naive | 0.0197 | 0.5428 | 1 | 1 | 1 | 3 |
| box10 | batch_wall | K=8 | naive | 0.0446 | 1.3292 | 1 | 1 | 1 | 3 |
| box10 | batch_wall | K=64 | naive | 0.0245 | 3.9423 | 1 | 1 | 1 | 3 |
| box10 | batch_wall | K=256 | naive | 0.0267 | 5.1503 | 1 | 1 | 1 | 3 |
| box10 | batch_same_class | K=64 | starbeam | 0.0000 | 0.0000 | 1 | 1 | 1 | 3 |
| box10 | batch_same_class | K=1024 | starbeam | 0.0000 | 0.0000 | 1 | 1 | 1 | 3 |
| box12 | baseline |  | naive | 0.0075 | 0.3159 | 1 | 1 | 1 | 3 |
| box12 | idle_1s |  | starbeam | 0.0000 | 0.0000 | 1 | 1 | 1 | 3 |
| box12 | toggle_1 |  | gc5 | 0.3573 | 2.8302 | 1 | 0 | 0 | 3 |
| box16 | baseline |  | naive | 0.0168 | 1.6862 | 1 | 1 | 1 | 3 |
| box16 | idle_1s |  | starbeam | 0.0000 | 0.0000 | 1 | 1 | 1 | 3 |
| box16 | toggle_1 |  | gc5 | 0.2658 | 3.3652 | 1 | 0 | 0 | 3 |
| box16 | rate_sweep | r=1 | gc5 | 0.1016 | 17.2733 | 0 | 0 | 0 | 3 |
| box16 | rate_sweep | r=4 | gc5 | 0.1825 | 26.6935 | 0 | 0 | 0 | 3 |
| box16 | rate_sweep | r=16 | gc5 | 0.0975 | 21.7303 | 0 | 0 | 0 | 3 |
| box16 | rate_sweep | r=64 | gc5 | 0.1972 | 27.9548 | 0 | 0 | 0 | 3 |
| box16 | batch_wall | K=1 | naive | 0.0838 | 1.1320 | 1 | 1 | 1 | 3 |
| box16 | batch_wall | K=8 | gc5 | 0.0978 | 1.3918 | 1 | 0 | 0 | 3 |
| box16 | batch_wall | K=64 | naive | 0.0949 | 5.8359 | 1 | 1 | 1 | 3 |
| box16 | batch_wall | K=256 | gc5 | 0.0958 | 11.1666 | 1 | 0 | 0 | 3 |
| box16 | batch_same_class | K=64 | starbeam | 0.0000 | 0.0000 | 1 | 1 | 1 | 3 |
| box16 | batch_same_class | K=1024 | starbeam | 0.0000 | 0.0000 | 1 | 1 | 1 | 3 |
| box18 | baseline |  | naive | 0.0224 | 0.5651 | 1 | 1 | 1 | 3 |
| box18 | idle_1s |  | starbeam | 0.0000 | 0.0000 | 1 | 1 | 1 | 3 |
| box18 | toggle_1 |  | gc5 | 0.2618 | 4.2437 | 1 | 0 | 0 | 3 |
| box32 | baseline |  | gc5 | 0.0684 | 2.9686 | 1 | 0 | 0 | 2 |
| box32 | idle_1s |  | starbeam | 0.0000 | 0.0000 | 1 | 1 | 1 | 2 |
| box32 | toggle_1 |  | gc5 | 0.0922 | 7.4712 | 1 | 0 | 0 | 2 |
| shell64 | baseline |  | gc5 | 0.0660 | 64.0737 | 1 | 0 | 0 | 2 |
| shell64 | idle_1s |  | starbeam | 0.0000 | 0.0000 | 1 | 1 | 1 | 2 |
| shell64 | toggle_1 |  | gc5 | 0.0973 | 63.2657 | 1 | 0 | 0 | 2 |
| shell64 | rate_sweep | r=1 | gc5 | 0.1950 | 200.6102 | 0 | 0 | 0 | 2 |
| shell64 | rate_sweep | r=4 | gc5 | 0.0990 | 139.1746 | 0 | 0 | 0 | 2 |
| shell64 | batch_wall | K=64 | gc5 | 0.1220 | 24.7141 | 1 | 0 | 0 | 2 |
| shell64 | batch_same_class | K=64 | starbeam | 0.0000 | 0.0000 | 1 | 1 | 1 | 2 |
| shell128 | baseline |  | gc5 | 0.0861 | 168.0725 | 1 | 0 | 0 | 2 |
| shell128 | idle_1s |  | starbeam | 0.0000 | 0.0000 | 1 | 1 | 1 | 2 |
| shell128 | toggle_1 |  | gc5 | 0.1018 | 390.9629 | 1 | 0 | 0 | 2 |
| shell128 | rate_sweep | r=1 | gc5 | 0.1116 | 948.8732 | 0 | 0 | 0 | 2 |
| shell128 | rate_sweep | r=4 | gc5 | 0.1235 | 831.2428 | 0 | 0 | 0 | 2 |
| shell128 | batch_wall | K=64 | gc5 | 0.1233 | 126.6541 | 1 | 0 | 0 | 2 |
| shell128 | batch_wall | K=256 | gc5 | 0.1522 | 171.6416 | 1 | 0 | 0 | 2 |
| shell128 | batch_same_class | K=64 | starbeam | 0.0000 | 0.0000 | 1 | 1 | 1 | 2 |
| shell200 | baseline |  | gc5 | 0.0746 | 747.3250 | 1 | 0 | 0 | 2 |
| shell200 | idle_1s |  | starbeam | 0.0000 | 0.0000 | 1 | 1 | 1 | 2 |
| shell200 | toggle_1 |  | gc5 | 0.1423 | 1412.7678 | 1 | 0 | 0 | 2 |
| shell200 | rate_sweep | r=1 | gc5 | 0.1144 | 3043.7738 | 0 | 0 | 0 | 1 |
| shell200 | rate_sweep | r=4 | gc5 | 0.0977 | 3362.2375 | 0 | 0 | 0 | 1 |
| shell200 | batch_wall | K=64 | gc5 | 0.0857 | 451.4845 | 1 | 0 | 0 | 1 |
| shell200 | batch_wall | K=256 | gc5 | 0.1844 | 526.8240 | 1 | 0 | 0 | 1 |
| shell200 | batch_same_class | K=64 | starbeam | 0.0000 | 0.0000 | 1 | 1 | 1 | 1 |
| hall_x | baseline |  | naive | 0.0125 | 0.5260 | 1 | 1 | 1 | 3 |
| hall_x | idle_1s |  | starbeam | 0.0000 | 0.0000 | 1 | 1 | 1 | 3 |
| hall_x | toggle_1 |  | gc5 | 0.2823 | 9.9102 | 1 | 0 | 0 | 3 |
| hall_y | baseline |  | naive | 0.0166 | 0.6850 | 1 | 1 | 1 | 3 |
| hall_y | idle_1s |  | starbeam | 0.0000 | 0.0000 | 1 | 1 | 1 | 3 |
| hall_y | toggle_1 |  | gc5 | 0.4565 | 23.9473 | 1 | 0 | 0 | 3 |
| hall_z | baseline |  | naive | 0.0100 | 0.3493 | 1 | 1 | 1 | 3 |
| hall_z | idle_1s |  | starbeam | 0.0000 | 0.0000 | 1 | 1 | 1 | 3 |
| hall_z | toggle_1 |  | gc5 | 0.4215 | 7.6536 | 1 | 0 | 0 | 3 |
| sphere9 | baseline |  | naive | 0.0132 | 1.3914 | 1 | 1 | 1 | 3 |
| sphere9 | idle_1s |  | starbeam | 0.0000 | 0.0000 | 1 | 1 | 1 | 3 |
| sphere9 | toggle_1 |  | gc5 | 0.2778 | 9.7454 | 1 | 0 | 0 | 3 |
| utube | baseline |  | naive | 0.0046 | 0.4363 | 1 | 1 | 1 | 3 |
| utube | idle_1s |  | starbeam | 0.0000 | 0.0000 | 1 | 1 | 1 | 3 |
| utube | toggle_1 |  | naive | 0.3016 | 9.2946 | 1 | 1 | 1 | 3 |
| net4 | baseline |  | naive | 0.0185 | 1.7221 | 1 | 1 | 1 | 3 |
| net4 | idle_1s |  | starbeam | 0.0000 | 0.0000 | 1 | 1 | 1 | 3 |
| net4 | toggle_1 |  | adastra | 0.7835 | 6.0869 | 1 | 0 | 1 | 3 |
| net4 | rate_sweep | r=1 | naive | 0.4427 | 7.5175 | 0 | 0 | 1 | 3 |
| net4 | rate_sweep | r=4 | naive | 0.2073 | 13.5545 | 0 | 0 | 1 | 3 |
| net4 | rate_sweep | r=16 | naive | 0.2283 | 9.3944 | 0 | 0 | 1 | 3 |
| net4 | rate_sweep | r=64 | gc5 | 0.3642 | 23.0696 | 0 | 0 | 0 | 3 |
| net4 | batch_wall | K=1 | naive | 0.0595 | 0.7896 | 1 | 1 | 1 | 3 |
| net4 | batch_wall | K=8 | naive | 0.0650 | 1.5066 | 1 | 1 | 1 | 3 |
| net4 | batch_wall | K=64 | naive | 0.0646 | 4.7354 | 1 | 1 | 1 | 3 |
| net4 | batch_wall | K=256 | naive | 0.0847 | 10.0581 | 1 | 1 | 1 | 3 |
| net4 | batch_same_class | K=64 | starbeam | 0.0000 | 0.0000 | 1 | 1 | 1 | 3 |
| net4 | batch_same_class | K=1024 | starbeam | 0.0000 | 0.0000 | 1 | 1 | 1 | 3 |
| dumbbell | baseline |  | naive | 0.0112 | 0.3718 | 1 | 1 | 1 | 3 |
| dumbbell | idle_1s |  | starbeam | 0.0000 | 0.0000 | 1 | 1 | 1 | 3 |
| dumbbell | toggle_1 |  | gc5 | 0.3420 | 2.6250 | 1 | 1 | 1 | 3 |
| dumbbell | rate_sweep | r=1 | naive | 0.0730 | 1.3332 | 0 | 0 | 1 | 3 |
| dumbbell | rate_sweep | r=4 | gc5 | 0.1175 | 3.9043 | 0 | 0 | 0 | 3 |
| dumbbell | rate_sweep | r=16 | gc5 | 0.1199 | 4.2665 | 0 | 0 | 0 | 3 |
| dumbbell | rate_sweep | r=64 | gc5 | 0.2351 | 10.9348 | 0 | 0 | 0 | 3 |
| dumbbell | batch_wall | K=1 | naive | 0.0483 | 0.3678 | 1 | 1 | 1 | 3 |
| dumbbell | batch_wall | K=8 | naive | 0.0226 | 1.0918 | 1 | 1 | 1 | 3 |
| dumbbell | batch_wall | K=64 | naive | 0.0226 | 1.8657 | 1 | 1 | 1 | 3 |
| dumbbell | batch_wall | K=256 | naive | 0.0564 | 6.3884 | 1 | 1 | 1 | 3 |
| dumbbell | batch_same_class | K=64 | starbeam | 0.0000 | 0.0000 | 1 | 1 | 1 | 3 |
| dumbbell | batch_same_class | K=1024 | starbeam | 0.0000 | 0.0000 | 1 | 1 | 1 | 3 |
| dumbbell | dumbbell_plug | 20cycles | adastra | 0.1763 | 6.0584 | 1 | 0 | 1 | 3 |

## 10. 校验（自动摘要）

- 校验行数：162；stages：[baseline, open, main_end, open_batch, same_class_edit, plugs_removed, plugs_restored]。
- `engine.verify()`：136/136 通过（仅完整校验行；大几何轻量行跳过）。
- `currentPartition == oraclePartition`（引擎自带 oracle）：136/136。
- 独立 oracle 对照（A/groups/sealed 计数，且完整校验时 partition 逐元素相等）：162/162。
- 独立几何校验：见 `geometries/geometries.json` 的 `all_validated` 与每个几何的 `validation` 字段。

| stage | rows | independent_ok | full_rows | verify_ok |
|---|---|---|---|---|
| baseline | 17 | 17/17 | 15 | 15/15 |
| open | 17 | 17/17 | 15 | 15/15 |
| main_end | 72 | 72/72 | 60 | 60/60 |
| open_batch | 43 | 43/43 | 35 | 35/35 |
| same_class_edit | 11 | 11/11 | 9 | 9/9 |
| plugs_removed | 1 | 1/1 | 1 | 1/1 |
| plugs_restored | 1 | 1/1 | 1 | 1/1 |

所有校验行均通过（完整校验行 verify+两个 oracle 对照；轻量行独立 oracle 计数对照）。

## 11. 复现

```powershell
# 在 benchmark-suite 目录；需要 PATH 上的 Java 21（starbeam-core-1.0.jar 是 class 65）与 harness/lib/fastutil-8.5.9.jar
# Windows PowerShell 5.1 默认执行策略会拦截 .ps1，需要 Bypass；有 pwsh 7 可直接 pwsh -File。
powershell -NoProfile -ExecutionPolicy Bypass -File harness\run.ps1
# 单个 runner（独立 JVM，隔离 JIT/GC）；--warmups/--reps 可覆盖默认，--geometries/--scenarios/--params 可过滤：
java -Xmx4g -XX:+UseSerialGC -cp "harness\out;..\starbeam\starbeam-core\target\starbeam-core-1.0.jar;..\starbeam\starbeam-engine\target\starbeam-engine-1.0.jar;harness\lib\fastutil-8.5.9.jar" bench.Main --mode run --engine starbeam --preset full --out results\kernel\parts\raw_starbeam.csv --summary-out results\kernel\parts\summary_starbeam.csv --validation-out results\kernel\parts\validation_starbeam.csv
# 只重算汇总表（从 results/kernel/parts 合并 + 重新生成 summary.md）：
java -Xmx2g -cp "harness\out;..\starbeam\starbeam-core\target\starbeam-core-1.0.jar;..\starbeam\starbeam-engine\target\starbeam-engine-1.0.jar;harness\lib\fastutil-8.5.9.jar" bench.Main --mode merge --parts-dir results\kernel\parts
```

详见 `harness/README.md`（runner 语义/近似、几何与工况定义、已知限制）。
