# Kernel benchmark — key findings（kernel-harness 视角；2026-12-20）

数据：`results/kernel/{raw,summary,validation,matrix}.csv`、`summary.md`（§0 为完整版）；本文件是给 root 写最终报告用的精简版。所有数字是中位 `total_ms`（main + settle），来源见对应表；机器共租、小样本，**不要对 <5–10% 的差异下结论**。这是纯 Java 算法核，不是模组 jar 端到端。

## 1. 一句话
Starbeam 的常驻全局索引在**小/中等房间与低频编辑**上比受限 BFS/naive 更贵；在**最大规模（shell200）**上才开始反超 naive（toggle_1 1,413 vs 3,362 ms；batch_wall K=256 527 vs 979 ms），但大群**开洞（remove）是 O(|G|)**：shell200 单次 remove 中位 136 ms，补回仅 0.21 ms。GC5/Northstar/AdAstra/beyond 在各自 cap 以下很便宜；一旦超过体积上限就失败/截断——它们的低耗时不能当作“能密封同体积”的成本。没有单一赢家。

## 2. 冷启动（baseline，`summary.md` §1）
- **naive 在全部 17 个几何上最快**：box10 0.039、box16 0.022、net4 0.020、box32 0.104、shell64 0.804、shell128 16.95、shell200 162.0 ms。
- Starbeam `rebuildIndexFromMap`：box10 0.45、box16 1.73、box18 0.76、box32 2.97、net4 1.67、shell64 64.1、shell128 168.1、shell200 **747.3** ms（与 lead 独立探针 922 ms 同量级；SerialGC+run 间 GC 规则下）。它建的是全局 A/群/树索引（A=7,762,392 on shell200，verify OK，内存 ~190 MB 级），不是一次可达性遍历——所以比 naive 慢 ~4.6–12× 是可解释的，不是 bug。
- 模组 baseline 的低数字 = 被 cap 截断的工作量：GC5 0.046–0.25 ms、Northstar 0.20–0.52 ms、AdAstra 0.057–0.84 ms、beyond 0.051–1.0 ms。它们都按设计在 1024/4096/6000/2048 停止；失败的扫描仍计入耗时（cells 可见 1025/3392/6000/2051）。

## 3. 谁真正 sealed/completed（baseline，`summary.md` §1 + `raw.csv`）
- **Starbeam：17/17 sealed**，包括 shell200 7.76M 格（无体积 cap）。
- **GC5（单 sealer，cap 1024）**：sealed 仅 box5/8/10、utube、dumbbell（源点一侧 892 格）。box12 起 `blocks=1025 > 1024` → 提前 break、queue 非空 → sealed=0/completed=0。**超限即失败是源码语义，不是超时**。
- **Northstar（RPM=256 → cap 4096）**：sealed 于 box5/8/10/12、hall_x/y/z、sphere9、utube、net4、dumbbell。**box16（恰好 4096 格）也失败**：`visited=4034` 时 `visited+queue ≥ 4096`，L173 的 `visited+queue < maximumSealed` 不再成立 → 提前 `onSealComplete`，queue 非空 → `hasLeak=true`（cells=4034，note 标 `[early-out: queue non-empty and visited+queue>=cap]`）。box18/32/shell* 同样失败（cells=3684/3392 等）。审计里的“源码疑点”被本移植原样复现；**不是**“4096 格刚好能封”。
- **Ad Astra（limit 6000）**：`completed=1` 于 box5..box18、halls、sphere9、utube、net4、dumbbell（≤5832）；box32/shell64/128/200 在 6000 截断 → `completed=0`；`sealed` 恒 0（算法没有密封布尔）。
- **beyond-oxygen（limit 2048；newBlocks 不含中心 vent）**：sealed 于 box5/8/10/12、utube、dumbbell（1727/999 等）；box16 起失败（newBlocks 2050 等）。
- **naive（无 cap）**：17/17 sealed；泄漏时在 padded domain 内淹完 PAD 环才 sealed=0（有界近似，见 README）。

## 4. idle_1s（20 tick；`summary.md` §2）
- Starbeam / beyondoxygen / naive = 0（无编辑不做工作）。GC5 每 20 tick 1 次：0.05–0.19 ms（含 cap 失败）。Northstar 每轮 0.10–0.50 ms（每 20+ tick 一轮；本轮完成/失败）。Ad Astra 每 100 tick 1 次：20-tick 窗口含 1 次扫描 0.05–0.62 ms——`steady20` 是“窗口内实际值”，平稳摊销需 ÷5（每 100 tick 1 次）；不要把它理解成“每 20 tick 都付这么多”。

## 5. toggle_1（1 格拆/补；`summary.md` §3）—— 小房间 Starbeam 不占优
- box10：naive 0.62、gc5 0.78、northstar 1.14、adastra 1.60、**starbeam 2.67**、beyond 10.02 ms。
- box16：gc5 0.34、adastra 1.06、northstar 1.15、naive 1.29、**starbeam 3.98**、beyond 8.71。
- net4：adastra 0.83、gc5 1.61、naive 2.18、**starbeam 6.39**；dumbbell：adastra 0.64、gc5 0.72、naive 0.78、**starbeam 3.66**。
- 大几何：shell64 starbeam 63.3 vs naive 15.9；shell128 391.0 vs naive 326.7；**shell200 1,412.8 vs naive 3,361.7（Starbeam 快 2.4×）**。GC5/Northstar/AdAstra/beyond 在 shell* 全部 cap 失败（0.10–1.63 ms），**这些比较无效**（它们没封住，不能拿来和能封住的 Starbeam/naive 比“谁便宜”）。
- **Starbeam 大规模拆解（重要反直觉）**：shell200 remove 中位 **136.1 ms/次**（10 次；127.0–181.0），restore 中位 **0.21 ms/次**；shell128 remove 38.4 / restore 0.14；shell64 remove 6.25 / restore 0.12。`SealEngine` 对 ≥100k 的大群在 **D≥24 或根被删**时走 `tryFastReconnect`（R0 连通性 + 换根 + 整群页级/分量级重定向，O(|G|)；只有 R0 证明真分裂才走 `exactSplitGroup`），补回 198 格 A 只是新建小树并 B∩A 合并。因此“大房间上 1 格编辑 Starbeam 很便宜”只对**补/加**成立；**拆**接近整群重定向成本。拆解见 `results/root-deletion-analysis/ANALYSIS.md`。

## 6. rate_sweep / batch_wall（`summary.md` §4–5）
- **批处理效应真实**：shell200 starbeam r=1 3,043.8 ms/20 edits（152 µs/edit）→ r=4 3,362.2 ms/80 edits（42 µs/edit）；box16 r=1 17.27 → r=64 27.95 ms（0.86→0.022 ms/edit）。naive 每个有编辑的 tick 只重扫一次（不乘 r）；GC5/AdAstra/Northstar 扫描频率与 r 无关；beyond 每编辑 tick 后下一 tick bake 一次（20 次）。
- **batch_wall 大几何 Starbeam 反超**：shell200 K=64 451.5 vs naive 1,042.6；K=256 526.8 vs naive 979.4；shell128 K=256 171.6 vs naive 96.9（naive 仍略快）；shell64 K=64 24.7 vs naive 5.1；小几何 naive 仍最便宜（box10 0.02–0.04、box16 0.08–0.18 ms；starbeam 0.54–5.15 / 1.13–11.17 ms）。
- shell200 Starbeam 逐 tick：K=64 remove ~143–147 ms、restore ~5 ms；K=256 remove ~152–155 ms、restore ~20–24 ms → 删除侧 O(|G|) 几乎与 K 无关，补回侧随新增 A 格数（12,672 vs 50,688）增长。
- 口径：`rate_sweep` 是逐格翻转（r=1 20 tick 累积 20 个洞 → sealed_end=0 预期）；r=64 在 100 格 topSkin 上循环，末态由奇偶决定（如 box16 r=64 全 256 格各翻 5 次 → A=0/groups=0）。不同 r 的 sealed_end 不可横比。

## 7. batch_same_class（`summary.md` §6）
- **Starbeam 全部组合 compute 恰为 0.000000 ms**（diff 后不调用引擎，rounds=0）。
- beyond-oxygen：任何编辑都 dirty → 下一 tick 重烤：0.08–0.20 ms（小几何与 shell200 均是 cap 级成本，视体积是否触发 limit）；naive：任何变化都重扫 → box10 0.003、box16 0.014、net4 0.013、shell128 14.75、shell200 **155.66** ms；GC5/AdAstra/Northstar 只付各自周期扫描 0.05–0.98 ms（与 K 无关）。该工况与 DESIGN 预期一致：差分跳过 > 事件重烤 > 全量重扫（大房间）。

## 8. dumbbell_plug（`summary.md` §7）
- Starbeam 6.06 ms（360 edits / 40 tick；groups 2→1→2、A 1784→1793→1784；tick 0 拆后 A=1793/1 群、tick 1 补回 A=1784/2 群；`verify`+独立 oracle 通过）。其余：gc5 0.19、adastra 0.18、naive 0.40、northstar 0.51、beyond 3.34 ms。
- **关键口径**：除 Starbeam 外都只有一个中心源，baseline 时 plug 把它们挡在源点一侧（cells=892/891），它们从未扫描/维护远端房间；dumbbell_plug 对它们只是反复重扫 892 格。Starbeam 是唯一实际处理 1793 格并群/拆群的 runner——不能把 0.18–0.51 ms 解读为“模组更会处理多房并拆群”。

## 9. 校验（`validation.csv` / `summary.md` §10）
- 162 行、**0 失败**：`engine.verify()` 136/136（完整行）；`currentPartition==oraclePartition` 136/136；独立 oracle 对拍 162/162（完整行含 canonical partition 逐元素相等；shell128/200 的 26 行为轻量计数对拍，未跑 verify/partition）。
- 17/17 几何的独立 BFS 校验通过（`geometries/geometries.json` `all_validated=true`）：baseline 源点分量封闭、所有 passable interior 都在封闭分量（dumbbell=2 群）、无泄漏、开 topCenter 必漏、拆 plug 合 1 群 1793 格无泄漏。
- 语义注意：net4 拆 256 个顶面 skin 后 A 2808→1456（5 群），其中 **+14 个 former skin 格**变成 A（如 (12,8,6)）；**引擎与独立 oracle 完全一致**——Starbeam 的 A 是 star-closure 集合，不是“几何 interior 标签”，这不是 bug。Northstar 跨 tick 读实时世界，toggle_1 每 tick 翻转时会看到中间/泄漏态（box5 一轮扫到 3402 格才 early-out），也是原算法行为。

## 10. shell200 大批量 add 探针（`results/kernel/probes/`）
- 独立 `bench.Shell200BatchProbe`（224×320×224 域、200³ 外壁 **237,608 barrier 一次 applyChanges**，默认 G1，独立 JVM）：
  - `-Xmx2g`：**本次成功** 11,735 ms，toggles=237,608、A=7,762,392、groups=1、verify OK、fallback=false、heapUsed ~150 MB（**未复现实机 2G OOM**）。
  - `-Xmx4g`：11,761 ms，同上；`-Xmx4g baseline`：813 ms（A 同上、verify OK、heapUsed ~186 MB）。
- 实机报告：2G OOM（~23 s，`LongList.<init>`←`addA`），4G 25.3 s 成功；与本次独立探针的成功/更快只能由**进程当时已有堆占用与 GC 状态**（以及实机额外世界/事件开销、共租）解释，不能得出“2G 必然 OOM”或“4G 必然 25 s”。日志：`results/kernel/probes/shell200_batch_probe_{2g,4g}.log`、`shell200_baseline_probe_4g.log`。
- Kernel 矩阵本身在 `-Xmx4g` + run 间 GC 下无 OOM/超时；矩阵里没有 237,608 一次加 barrier，最大单次编辑是 shell200 `batch_wall K=256`（恢复 256 个 barrier → 50,688 个 A 格，最慢 tick ~155 ms remove、~24 ms restore；6 tick 共 ~527 ms）。

## 11. 哪些比较有效 / 无效（写报告时请照此措辞）
- **有效**：同 runner、同几何、同 workload 的绝对 compute 成本；Starbeam vs naive（两者都能在全部 17 几何 sealed、无体积 cap）在小/中/大几何上的交叉；batch 内 per-edit 摊销；remove vs restore 分解；baseline/稳态(idle)/编辑分开看；同分类编辑跳过 vs 重烤 vs 重扫。
- **无效/需标注**：
  - 拿 GC5/Northstar/AdAstra/beyond 在超 cap 几何（box12+ for GC5、box16+ for Northstar/beyond、box32+ for AdAstra、shell* for 全部模组）的低耗时，与能封住的 Starbeam/naive 比较“谁更便宜/更快”——它们**没有完成密封判定**（sealed=0/completed=0/截断），是 abort 成本。
  - AdAstra 的 `sealed=0` 不是“判定不密封”，而是“没有密封布尔”；只能看 completed/cells。
  - 把 Starbeam 在 shell* 的 toggle_1 当成 O(1 格编辑) 成本——remove 是 O(|G|) 的 exact split；restore 才是接近局部。
  - 用 dumbbell_plug 说“模组并群更便宜”——它们只扫源点一侧 892 格，没有维护第二间房。
  - 把不同 r / 不同 K 的 sealed_end 横比（rate_sweep 末态由翻转奇偶决定；batch_wall 末态 restored）。
  - 把不同 JVM/GC 规则（如 G1 默认 vs SerialGC）的数字混在一起；或把 <5–10% 的差异当结论（共租/小样本；`range` 见 summary.md）。
- **边界**：单机、单线程、整格近似（对逐面模组偏有利）、无世界/调度/网络/存档、单 sealer/vent、naive 的 padded-domain 近似、shell128/200 轻量校验（26 行 light）、shell200 非 baseline 仅 1 个正式样本；`-Xmx4g -XX:+UseSerialGC` + 每 run 后 GC 是 harness 明确规则（否则 shell200 baseline 在 G1 下 2.5–3.8 s）。详见 `harness/README.md` §10。

## 12. 文件索引
- `results/kernel/summary.md`（§0 关键观察全版；§1–9 自动表；§10 校验）
- `results/kernel/raw.csv`（62,962 行）、`summary.csv`（1,722 行）、`validation.csv`（162 行）、`matrix.csv`（636 组合）
- `results/kernel/probes/*.log`、`results/kernel/parts/`、`results/kernel/logs/`
- `geometries/geometries.json`（all_validated=true）、`workloads/workloads.json`
- `harness/README.md`、`harness/run.ps1`、`harness/src/main/java/bench/*.java`
