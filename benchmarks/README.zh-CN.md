**简体中文** | [English](README.md)

# 基准与证据

为 fork 者与评审者整理的原始数据。报告：[SHAPE_BENCH.md](../SHAPE_BENCH.md)、[GLASS_HOUSE_AUDIT.md](../GLASS_HOUSE_AUDIT.md)、[IMPLEMENTATION.md](../IMPLEMENTATION.md)。

> **1.0 与 1.1**：本目录中的每个文件都是 **1.0 树实现时期的数据（历史基线）**。1.1（无树页拓扑 / 高级洪水 / 归档 v2 / `TINY_GROUP_CELLS=512`）的证据位于 `benchmark-suite/results/v1.1/`，现随仓库提交：
> - [PERF.md](../benchmark-suite/results/v1.1/PERF.md) — 最终引擎测量（2026-12-21；`V11Bench`；`perf.csv` **925 行、0 失败**，57.2 s；最终 `SealEngine.java` SHA256 `8234971C…E17E1F7`；200³ 阴影列破坏中位数 2.68 ms，真整墙分裂 0.60–0.83 s，整墙恢复 86 ms；94 个检查全部 verifyOk）；
> - [live-smoke/REPORT.md](../benchmark-suite/results/v1.1/live-smoke/REPORT.zh-CN.md) — 在最终 `dist/Starbeam-1.1.jar` 上的 Paper 1.20.1 实机 smoke（selftest 8/8、auditdeep OK/MATCH、pause+notify 无 watchdog、box10；较早的 13:06 jar：2 GB 下的 shell200、shell128 −45%、shell64 −19%、archive v2/SBM；限制见 §7）；
> - [PAGE_TOPOLOGY.md](../benchmark-suite/results/v1.1/PAGE_TOPOLOGY.md) — 基线几何统计（不是引擎性能）；
> - 原始 `perf.csv`、`bench/`（探针、运行器、冻结快照、日志）、`live-smoke/` 的 CSV/日志。
>
> 1.1 几何/基准工具：`benchmark-suite` 运行器 + `EngineBench`/`ShapeBench`（1.1 指标位于 `BatchResult`）。不要把 1.0 的数字当作 1.1 结果引用；PERF.md 中的 1.0 参考来自不同日期/探针/摆放（不是同条件 A/B）。

## 1.0 历史原始数据

| 文件 | 内容 | 如何重新生成 |
|---|---|---|
| `shape-bench.csv` / `shape-bench.txt` | 19 种形状 + 合并场景；独立引擎（`ShapeBench`）上一次一块地 build / truncate / repair / delete 的分阶段耗时。文本含各阶段 p50/p95/p99/max、峰值群数、verify/oracle 结果。CSV 是同一数据的机器可读版本。 | `java -Xmx3G -cp 'starbeam-engine/target/classes;starbeam-core/target/classes' dev.starbeam.engine.bench.ShapeBench benchmarks/shape-bench.csv` |
| `glass-house-placements.csv` | 测试者 `Tenfrend_b` 在 Jupiter 测试服务器上建造玻璃房期间最近 2,048 次 `BlockPlaceEvent`（`/starbeam perf csv`）。列：`seq,time,op,x,y,z,placed,replaced,sync_ms,engine_ms,batch_toggles,a_after,groups_after,fallback,batch`。`sync_ms` 是主线程事件同步时间按该次 flush 所追踪的放置均摊；`engine_ms` 是异步 `BatchResult.nanos` 按该批中产生真实状态变化的放置均摊；`same-class` 放置的 `engine_ms=0`。该次运行只追踪放置（较旧构建）；当前构建也会追踪 `BREAK`。 | 在 `barrier-list: [GLASS]` 区域上建造 2026-12-20 的玻璃房，同时让 `diagnostics.track-player` 匹配你的名字，然后执行 `/starbeam perf csv`。 |
| `glass-house-batches.csv` | 同一次玻璃房运行中产生至少一次 barrier/passable 状态变化的所有 2,474 个事件批，从服务器日志的 `Queued event batch` 行解析得到。`previous_batch_engine_ms` 是上一个已应用批的引擎时间（下一行的 `lastApplyMs`）；同时覆盖放置和约 384 次破坏/其他状态变化。不包含原始服务器日志，因为其中含有无关的服务器/聊天数据。 | 从服务器日志解析 `Queued event batch: locations=… toggles=… acceptedRev=… batches=… lastApplyMs=…` 行。 |

## 关键数字（1.0 历史）

- 形状套件：约 98k 次编辑共 **41.5 s**，每个阶段都开启验证/oracle；**0 次 fallback**；build p50 **0.010–0.051 ms/block**，truncate/delete p50 **0.081–0.322 ms/block**。
- 200³ 实心壳（A=7,762,392）：基线 **821 ms**；单格编辑 **0.25–0.49 ms**；整面破坏 **377 ms 冷 / 158 ms 热**；堆 **232 MB**。
- 玻璃房运行：放置引擎 **p50 0.067 / p95 0.306 / p99 0.607 / max 1.920 ms**（不含首次冷操作 5.651 ms）；全批引擎 **p50 0.085 / p95 0.372 / p99 0.766 / max 5.682 ms**（仅首个冷批 >5 ms）；**0 次 fallback**、**0 条 slowEngine 告警**；26 次内部装饰放置（`AIR→BIRCH_STAIRS/END_ROD`）消耗 **0 引擎时间**。
- 玻璃房审计：1,693 个玻璃方块；物理内部 **2,227 个可通行格**（2,204 AIR + 23 装饰）；**2,227/2,227 都是 A**；封闭的幽灵空气 **0**；另有 16 个额外 A 格构成一个并非物理封闭的 **OPEN** 群。
- 冷区域加载：测试服务器上 192×256×192 世界扫描 **8.5–10.7 s**（主线程加载 chunk；>10 s 时可能触发 Paper 的早期警告 thread dump；800×256×800 冷加载曾被 watchdog 终止过一次）。256³ 岛屿（A=2666）的 `.sbm` 热恢复耗时约 27 ms。

## 关键数字（1.1 最终版，2026-12-21 — 完整细节见 [PERF.md](../benchmark-suite/results/v1.1/PERF.md) / [实机 REPORT](../benchmark-suite/results/v1.1/live-smoke/REPORT.zh-CN.md)）

- 200³ 壳：阴影列破坏中位数 **2.68 ms**（稳态 1.41–3.60；1.0 为 136–167 ms，约低 50–62×）；真整墙分裂 **0.60–0.83 s**；整墙恢复 A+39,204 **86 ms**（原为 6.4–6.8 s）；基线重建 517–708 ms；室内 A−1 0.20 ms；GC 后堆 179 MB；`boundaryOf` 242–270 ms；`isOpen` 首次调用 0.894 ms，之后 1 µs。
- shell64 / shell128：阴影破坏 0.469 / 0.642 ms；基线 10.8–12.6 / 123–151 ms；真分裂 25.0 / 131.6 ms；整墙恢复 2.75 / 18.5 ms。
- TINY=512：box16 A−1 0.033–0.061 ms（原为 4.89–6.23），box10 0.020–0.040，net4 0.026–0.112；dumbbell/pipegrid/manifold 使用分量图（MULTI/COMPLEX）；只有 `<512` 的群仍为逐格级。
- 正确性：94 个探针检查全部 `verifyOk`（82 个 oracle + 12 个 skipped），94/94 大小一致，0 个 `CHECK_FAIL`；925 行 / 0 失败 / 57.2 s；同快照引擎 93 个测试全绿；完整 clean build 135 个测试全绿。
- 实机：最终 jar selftest 8/8、auditdeep OK/MATCH、pause+notify 无 watchdog/递归、box10 DONE；较早的 13:06 jar：shell200 在 2 GB 下成功（1.0 超时）、shell128 基线 −45%、shell64 −19%、archive v2/SBM PASS。限制：最终 jar 的 shell200 重跑、存档冷重启、live v1 拒绝、1.0 常规服务端流程均未做。

## 公平比较的注意事项

- 数字来自同一台笔记本（i5-1340P，服务器 Java 17 / 独立 JVM Java 21）；受服务器负载/GC 影响，独立 JVM 比服务端内更快。未经重跑不要跨机器比较绝对 ms 值。
- 启用时，`sync_ms` 包含诊断（`PlacementPerfTracker`）与 `Queued event batch ... runtime.statsLine()` 日志；生产 A/B 请关闭 `debug.log-batches` / `/starbeam perf off`。
- [docs/space-mod-algorithm-audit.md](../docs/space-mod-algorithm-audit.md) 中的模组对比是静态源码/架构审计；**没有运行同服务器的模组 vs Starbeam 基准**。请把模组数字视为设计/上限事实，而非实测速度比。
- 按定义，`glass-house-batches.csv` 中的 `previous_batch_engine_ms` 滞后一行（下一条 `Queued event batch` 行打印的 `lastApplyMs` 是上一批的引擎时间）；`0` 表示第一批 / 没有上一次 apply。
