# Starbeam 气密算法实机 / 内核基准套件

> **1.1 新结果（2026-12-21）**：无树 1.1 引擎的专项实测请看 [`results/v1.1/PERF.md`](results/v1.1/PERF.md)、**场景说明：形状、改动范围与模组对照** [`results/v1.1/SCENARIOS.md`](results/v1.1/SCENARIOS.md)、**退化/边界分析** [`results/v1.1/DEGRADATION.md`](results/v1.1/DEGRADATION.md)、16³ 页拓扑几何探针 [`results/v1.1/PAGE_TOPOLOGY.md`](results/v1.1/PAGE_TOPOLOGY.md)、Paper 实机冒烟 [`results/v1.1/live-smoke/REPORT.md`](results/v1.1/live-smoke/REPORT.md)。关键变化：200³ 影子列失封 **2.68 ms 中位**（1.0 136–167 ms）；整墙真分裂 0.60–0.83 s；整墙恢复 A+ 39,204 格 **85.9 ms**（1.0 相关旧路径不在同一口径）；**1.1 在 2 GB Paper 堆下 shell200 实机成功**（1.0 同配置 UNAVAILABLE）。本文件下面保留的是 **2026-12-20 的 1.0 对照基线**（历史，非同条件 A/B），1.0 数值仍是理解“为什么 1.1 改”的重要背景。

## 1.1 第二轮（Round 2，2026-12-21 晚，仍是 1.1）

第二轮把 1.1 引擎换为 **路径 B 两级归属 + 快否定**（`SealEngine.java` SHA256 `6B9F58F5…F8D1A6`），抽出 `starbeam-bridge` 与 `starbeam-standalone`，并补齐场景基准。**入口**：

- **性能速查（只列表/数字）**：[`results/v1.1/ROUND2_PERF_SUMMARY.md`](results/v1.1/ROUND2_PERF_SUMMARY.md)（规则/异构/新形状/合成/模组；每形状基线重建 + 逐块/整批构建 + 逐块/整批拆除）。
- **主报告**：[`results/v1.1/ROUND2_BENCH.md`](results/v1.1/ROUND2_BENCH.md)（17 形状全动作、逐块分位、快速批、压力、A/B、局限）。
- **场景说明**：[`results/v1.1/SCENARIOS.md`](results/v1.1/SCENARIOS.md)（群 vs 空气团术语；17 形状 + 葡萄形/方环/圆环/球/R512；逐块施工/拆除全分位；模组最小上限 17×4 全量；Paper 压测；standalone vs coupled）。
- **退化分析**：[`results/v1.1/DEGRADATION.md`](results/v1.1/DEGRADATION.md)（Path B 后真分裂的剩余成本：放置扫描、miss 路径、复杂/稀疏/小群、冷页、随机逐块拆外壳）。
- **算法**：[`../docs/12-round2-algorithms.md`](../docs/12-round2-algorithms.md)（Path A vs Path B vs 混合、快否定规则、动态策略、计数器）。
- **第二轮原始数据/源码/冻结 jar/全量表**：[`results/v1.1/bench-round2/`](results/v1.1/bench-round2/)（`Round2Bench.java`、`run-round2.ps1`、`analyze-round2.py`、`ROUND2_TABLES.md`、`lib/`）；Path B 同 bench A/B 与独立复核：[`bench-round2/pathb/`](results/v1.1/bench-round2/pathb/)（`PATHB_REPORT.md`、`pathb-bench-new.txt`、`pathb-bench-old.txt`、`pathb-bench-old-pure11.txt`）。
- **新引擎/旧基线 CSV**：`results/v1.1/round2_{perf,steps,percentiles}.csv`（旧 1.1-final 基线，517,100 步）、`round2_new_*`（最终引擎同场景）、`round2_new_fn_off_*`（快否定开/关）、`round2_ab_{legacy,stream,parallel,auto}_*`（路径 A 策略 A/B）；落盘状态以 `bench-round2/` 与 ROUND2_BENCH §9 为准。
- **模组最小上限全量（17 形状 × 4 模组 + edit 场景）**：[`results/kernel-mincap-all/REPORT.md`](results/kernel-mincap-all/REPORT.md)（`mincap_all.csv`、`mincap_all_runs.csv`、`tables/`）。**仍有诚实缺口**：模组 harness 没有室内单格编辑、整墙、门洞负载；`batch_wall` 是“最近 K 个 top-skin 格”而**不是连续 16×16**；部分 shells `rate_sweep`/beyond `toggle_1` 因时间盒跳过（REPORT §5.1）。
- **Paper 最终版高负载压测**：[`results/v1.1/stress-live/REPORT.md`](results/v1.1/stress-live/REPORT.md)（backlog/pending/queue、长墙逐块、pause+resume、oracle/audit、无 watchdog；standalone vs coupled CSV）。
- **无服务端 standalone**：[`../starbeam-standalone/README.md`](../starbeam-standalone/README.md) 与 `starbeam-standalone/results/`（17 形状 `geometries`、`bench`、R512 圆环）。

**关键 A/B（同 bench，旧 1024³/base0 摆放；纯 1.1 → flat+快否定 → 路径 B+快否定）**：200³ 门关 690.2 → 59.5 → **1.76 ms**（历史 PERF 216–264）；开门合并 130.4 → 52.0 → **0.100 ms**；整墙恢复 192.7 → 141.0 → **30.7 ms**；整墙分裂 1,506.4 → 757.4 → **438.9 ms**（其中约 328 ms 是放置扫描）；`manifold` 单管切断 41.57 → 17.88 → **0.591 ms**；200³ 逐块砌墙 **441.8 ms** vs 纯 1.1 3,771.4 ms（39,035/39,204 快否定命中；关快否定 18.5 s）。**放置扫描是当前最大剩余项。** 路径 A（STREAM/PARALLEL/AUTO）未进最终，只作对照。

> 2026-12-20 · 在本机 i5-1340P（12C/16T、15.7 GB RAM、Windows 11）实跑  
> 比较：**Starbeam 1.0**（真实 engine + 真实 Paper 插件） vs **Galacticraft 5、Northstar Redux、Ad Astra、beyond-oxygen**（算法保真移植） vs **naive BFS**（自写“最朴素洪水”参照）  
> **完整结论、数字、反思与限制：请读 [`results/summary.md`](results/summary.md)。** 本 README 只做入口与速览。

## 一分钟结论

- **不是“全面碾压”。** Starbeam 只在最大体积（`shell200`，A≈776 万）的**有编辑/批量重建**工况赢过 naive：`toggle_1` 1.41 s vs 3.36 s；`batch_wall K=64` 451 vs 1,043 ms、K=256 527 vs 979 ms。  
- **小/中房间 Starbeam 不占优。** `box10` toggle：Starbeam 2.3–2.7 ms，naive 0.35–0.62、GC5 0.68–0.78、Northstar 0.79–1.14 ms；`box10` 冷启动 baseline：Starbeam 0.45–0.52 ms，naive 0.03–0.04、beyond 0.09、Northstar 0.20、GC5 0.25 ms。  
- **最大反直觉：超大群“拆 1 格”不是局部成本。** `shell200` 顶部中心 1 格 barrier 拆除中位 **136 ms/次**（≥100k 且影子列 D≥24/根被删 → `tryFastReconnect`：R0 连通性+换根+整群页级重定向 O(|G|)；只有 R0 证真分裂才走 `exactSplitGroup`）；补回仅 **0.21 ms/次**。`shell128` 38.4 / 0.14 ms，`shell64` 6.25 / 0.12 ms。不能把大几何 `toggle_1` 当“1 格编辑 0.25 ms”。详见 [`results/root-deletion-analysis/ANALYSIS.md`](results/root-deletion-analysis/ANALYSIS.md)。  
- **模组“超 cap 的低耗时”是 abort 成本**：GC5 单 sealer cap 1024；Northstar RPM=256 cap 4096（恰好 4096 的 `box16` 也因 early-out 失败）；beyond cap 2048；Ad Astra 6000 且无密封布尔。它们 cap 内更便宜，cap 外不能完成判定。  
- **最干净的优势是“同分类批量替换”**：barrier 位图不变时 Starbeam 跳过引擎（kernel **0.000 ms**）；beyond 下一 tick 重烤 0.08–0.20 ms；naive 大房间重扫 shell200 155.7 ms。多群并拆（dumbbell 2→1→2）与实机 API/freshness 也由 Starbeam 独有覆盖。  
- **实机发现两条坏路径/风险**：Paper 下 2 GB 堆一次性 notify 237,608 个 barrier 建 200³ 壳失败（`status=FAILED`，17.4 s）；2 GB 探针曾 OOM，4 GB 成功后 25.3 s；而直接 `rebuildIndexFromMap` 只需 0.75–0.92 s。大批量增量路径需自适应重建/分批。  
- **实机 GC5**：4 个 10³ 房间 / 4 个活跃 sealer，20 TPS 保持；Spark tick p95 0.6 ms / max 4.0 ms，全部 blocked 时 0.4 / 1.5 ms。**Northstar** 服务端启动/TPS 正常，但本轮未取得活跃扫描数据；Ad Astra、beyond 只做 kernel。

> 为什么（以及什么时候）插件比朴素洪水慢/快：见 [`results/summary.md`](results/summary.md) §4 的“反思”。核心原因是：naive 是单源布尔查询的紧凑数组 BFS（无全局索引），而 Starbeam 为 A/群/树/任意位置查询/多群/freshness 付常驻成本；大群拆根又落入 O(|G|) 的 R0 路径；只有到 shell200 级别才反超。  
> 完整版数据：kernel 6 runner × 17 几何 × 636 组合 = **1,722 次正式 run、62,962 行 raw**；校验 162 行 0 失败。

## 2026-12-20 第二轮补测：触发时机 / 阈值放松 / 正常玩家 1 分钟 CPU

新增报告：[`results/cpu-minute-model.md`](results/cpu-minute-model.md)（模型 CSV：[`results/cpu-minute-model.csv`](results/cpu-minute-model.csv)）；新数据：[`results/kernel-raised/`](results/kernel-raised/)（`summary.md`、`KEY_FINDINGS.md`、`cadence.csv`、`mincap/`）。

- **正常交互锚点**：真实玻璃房 33.22 min、2,048 次放置 → **61.7  edits/min、61.7 个编辑 tick/min**；Starbeam 实际 engine **6.60 ms/min**（放置）/ **9.96 ms/min**（全部 batch），主线程 sync 22.0 ms/min。小房间所有算法 **< ~0.25% 单核**，算法不是瓶颈。
- **触发时机**：Starbeam/naive/beyond 是**编辑驱动**（空闲 0）；GC5 **每 20 tick（60 次/分）整块全扫**；AdAstra **每 100 tick（5 s，12 次/分）整块洪泛**；Northstar **每 tick 128 格渐进扫 + 20 tick 冷却**，轮次/分=box10 43、net4 29、box16 23、shell64 0.64、shell128 0.077、shell200 0.0198；后三者空闲也扫。
- **阈值**：新增 `--caps relaxed`（四模组统一 **8,000,000**，Northstar 仍 128/tick+20 cooldown）与 `--caps minimal`（每几何 `max(默认, N+4096)`，刚好够比较）。放宽后四模组 baseline 在 10 几何全部完成（AdAstra 仅 completed）。**Ad Astra 8M 预分配**会让 1000 格房间单扫从 ~1 ms 变成 ~100 ms；CPU 模型用 minimal。**GC5 实际 jar 不能配置到 8M**（`MAX_SEALER_VOLUME` static final；`maxSealingPower` 是死配置）；Northstar 实际配置已把 `blocksPerRpm` 改 31250（8M@256RPM；备份见 `notes/thresholds.md`）；AdAstra/beyond 有配置项但未实机。**抬 cap 后任何漏气会淹到 cap 级**：GC5 35.6–71.4 s、AdAstra 20.8–45.9 s、beyond 29.4–72.5 s/次、Northstar 60k tick；因此 raised 矩阵里模组的 `toggle_1`/`batch_wall` 跳过（`skipped.csv`）。
- **正常 60 edits/min 的 CPU/min（minimal cap）**：box10–box16 所有 runner **≤ ~0.25% 单核**；shell64：Starbeam **62 ms/min**、naive 45 ms/min、GC5 **6.3–19.0 s/min**、Northstar 57–87 ms/min（但一轮 94 s）、AdAstra 1.15–4.46 s/min、beyond 5.2–15.0 s/min；**shell200**：Starbeam **1.23 s/min（2.05% 核）**、naive **9.83 s/min（16.4%）**、GC5 **36–71 核分钟**、AdAstra **4.2–9.2 核**、beyond **29–73 核**、Northstar 68–152 ms/min（一轮 **50.6 min**）。Starbeam 在正常建造（85% 放/15% 拆）下最低，但**拆根 136 ms**、单大批量 2 GB 风险仍在；50/50 顶面 toggle 时为 4.07 s/min。

## 目录结构

```text
benchmark-suite/
├── DESIGN.md                      # 最初设计（几何/工况/runner 语义/公平原则）
├── README.md                      # 本文件
├── geometries/
│   └── geometries.json            # 17 个几何 + 校验（all_validated=true）
├── workloads/
│   └── workloads.json             # 工况定义
├── harness/                       # 纯 Java kernel harness（可重跑）
│   ├── README.md                  # 语义/近似/GC 规则/限制/复跑
│   ├── run.ps1
│   ├── src/main/java/bench/*.java
│   ├── lib/fastutil-8.5.9.jar
│   └── out/                       # 编译产物
├── results/
│   ├── summary.md                 # ★ 最终综合（结论、表、反思、建议）
│   ├── cpu-minute-model.md        # ★ 第二轮：触发时机/频率、阈值放松、正常 1 分钟 CPU 模型
│   ├── cpu-minute-model.csv       # 36 行 CPU/min 模型（每次成本、调用数、% 核、延迟）
│   ├── kernel/
│   │   ├── KEY_FINDINGS.md        # kernel 精简发现
│   │   ├── summary.md             # 自动生成全表 + §0 全版观察
│   │   ├── raw.csv / summary.csv / validation.csv / matrix.csv
│   │   ├── probes/                # shell200 2G/4G 探针日志
│   │   ├── parts/ logs/           # 分 runner 中间产物
│   │   └── base/ smoke/           # 早期基线/冒烟
│   ├── kernel-raised/             # 第二轮：uniform 8M + minimal cap + cadence 实测
│   ├── kernel-mincap-all/         # 1.1 第二轮：模组最小上限全量（17 形状 × 4 模组 + edit 场景；REPORT.md/CSV/raw）
│   ├── v1.1/                      # 1.1 专项实测：PERF/SCENARIOS/DEGRADATION/ROUND2_BENCH + bench-round2 + 新引擎/A-B CSV
│   │   ├── bench-round2/          # Round2Bench 源码/复跑/全量表/冻结 jar/pathb A/B
│   │   ├── stress-live/           # Paper 最终版高负载压测（REPORT.md/csv/logs/scripts/standalone）
│   │   ├── live-smoke/            # 第一轮 Paper 实机 smoke
│   │   └── PAGE_TOPOLOGY.md       # 页内空气分布（几何探针）
│   └── live/
│       ├── LIVE_FINDINGS.md       # ★ 实机结果与边界
│       ├── paper-live-run1.csv/.log
│       ├── gc5-live.log, gc5-spark-profile.sparkprofile, gc5-jfr-30s.jfr
│       ├── northstar-live.log
│       └── live-setup.md          # 实机准备/触发记录（同 notes/live-setup.md）
├── downloads/                     # 本地 jar + MANIFEST.md（来源/版本/SHA256/许可）
├── servers/                       # 三个服务端目录（Paper、Fabric GC5、Forge Northstar）
├── notes/
│   └── live-setup.md              # 实机操作、RCON、GC5/Northstar 触发配方与坑
└── scripts/
    ├── analyze-kernel.py          # 从 summary.csv 打印中位表
    ├── Shell200Probe.java         # 200³ baseline / 单大批次 OOM/4G 探针
    └── ...
```

## 怎么复跑

**Kernel（主比较；约 3–4 分钟）**

```powershell
cd "C:\Users\tenfr\Documents\deepseek-harness\第四工作区\starbeam-project\benchmark-suite"
powershell -NoProfile -ExecutionPolicy Bypass -File harness\run.ps1
# 单 runner（隔离 JIT/GC）：
powershell -NoProfile -ExecutionPolicy Bypass -File harness\run.ps1 -Engines starbeam -SkipMerge
```

- 需要 JDK 17+（agent 用 Java 21.0.4）；`-Xmx4g -XX:+UseSerialGC`、每 run 后计时外 GC；两个 Starbeam jar 在 `../starbeam-{core,engine}/target/`；fastutil 在 `harness/lib/`。  
- `results/kernel/summary.md` 可用 `bench.Main --mode merge --parts-dir results\kernel\parts` 从分片重建。  
- Windows PowerShell 5.1 需 `-ExecutionPolicy Bypass`；详细参数/runner 语义/近似见 [`harness/README.md`](harness/README.md)。

**Paper + Starbeam live**

- 目录 `servers/paper-starbeam`：`paper-1.20.1-196.jar`、`plugins/Starbeam-1.0.jar`、`plugins/SBBench.jar`、`plugins/Starbeam/config.yml`（区域 `bench` 224×320×224、`barrier-list: [GLASS]`）。启动（JDK 17）：`java -Xms1G -Xmx2G -jar paper-1.20.1-196.jar nogui`。RCON 25578 / `starbeam-bench-paper`。  
- RCON `sbbench run box5,box10,box16,box18,net4,dumbbell,hall_x,hall_y,hall_z,shell64,shell128,shell200`。SBBench 源码在 `servers/paper-starbeam/bridge-src/`；结果写 `plugins/SBBench/live-results.csv`（已复制到 `results/live/paper-live-run1.csv`）。  
- 注意：`shell200` 在本环境 2 GB 下失败；详见 LIVE_FINDINGS。

**Fabric GC5 live**

- 目录 `servers/fabric-gc5`（Fabric Loader 0.16.14、Fabric API 0.116.19、GC5 5.0.0-prealpha+733、Spark；JDK 21）。`java -Xms1G -Xmx2G -jar fabric-server.jar nogui`；游戏端口 25569，RCON 25576 / `starbeam-bench-gc5`。  
- 4 个 sealer 能量/氧气 NBT 填法、`forceload` 与重载步骤见 `notes/live-setup.md` §3 / `results/live/LIVE_FINDINGS.md` §2。测试完记得 `stop`。  
- 2026-12-20 收尾时全部服务端已停止，`Get-Process java` 为空。

**Forge Northstar live**

- 目录 `servers/forge-northstar`：`powershell -ExecutionPolicy Bypass -File .\start-forge.ps1`（Forge 47.4.0 + Create 6.0.8 + GeckoLib 4.8.6 + Northstar 0.6.6 + Spark；JDK 17；游戏 25567 / RCON 25577 / `starbeam-bench-northstar`）。  
- sealer 触发配方与 `forceload`/`data merge` 坑见 `notes/live-setup.md` §4。本轮未取得活跃扫描数据。

## 校验与诚实边界（必须一起引用）

- Kernel 校验：17 几何全部独立 BFS 校验通过；162 行校验 0 失败（`verify()` 136/136、engine oracle 136/136、独立 oracle 162/162；shell128/200 的 26 行为 light 计数对拍，未跑完整 partition）。  
- **Kernel 是纯 Java 算法核**：不含世界读取、Bukkit 事件、调度、网络、存档、GC 注册；模组用整格 BARRIER/PASSABLE 近似逐面/部分方块形状（对逐面模组偏有利，真实成本只会更高）；单 sealer/vent；naive 用有界 padded domain；大几何样本 1–2 个，小几何 3 个；共租环境，<5–10% 差异不应当结论。  
- **Live 是真实服务端**，但 SBBench 走外部 notify 路径而非玩家事件；wait 含 tick 粒度；单样本；GC5 只 4 个 sealer/单一房间尺寸/短采样；Northstar 未测到扫描；Ad Astra/beyond 未实机。  
- **不要混口径**：kernel 的 `Starbeam shell200 toggle=1.41s` 是纯 engine（20 次编辑、每次拆/补分别约 136/0.21 ms），不是插件端到端；live 的 wait 含 tick。也不要把模组超 cap 的“失败扫描”时间与能 sealed 的成本比较。  
- 本基准由 Starbeam 作者一侧的 AI 编码代理在本机执行；**不是独立第三方评测**。原始 CSV/JFR/Spark profile 已保留，欢迎复跑/挑错。

## 最重要的后续行动（给作者）

1. **修大增量路径**：大批 barrier 加入时改走 `rebuildIndexFromMap` 或分块/限额，避免 2 GB OOM / 25 s；目标 200³ 壳一批 ≤2 s。  
2. **修大群拆根 O(|G|)**：单格/极少 A 删除命中根时，先局部判连通/局部定向，只有疑似分裂或候选大才 R0；同时重新评估根位置。  
3. **修正性能口径**：README 的“200³ 单格 0.25–0.49 ms”不是所有单格；顶面中心/拆根 ≈136 ms/次（补回 0.21 ms）。公开材料优先写：大体积编辑/批量、同分类跳过、多群/任意位置查询；不要写“全面快于模组/洪水”。  
4. **补实机**：Northstar（按 notes 配方）活跃扫描、Ad Astra、beyond；统一房间大小/tick 窗口，避免 GC5 4-sealer 与 kernel 混比。  
5. 传播素材（`outreach/`）中关于“200³ 单格 0.25–0.55 ms”“整面破壳 158 ms”的表述，建议同步补上“拆根 ≈136 ms”和“200³ 单大批次 2 GB 风险”的限定；至少不能再把它们当作普遍数字。
