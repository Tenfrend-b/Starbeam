**简体中文** | [English](GLASS_HOUSE_AUDIT.en.md)

# 玻璃房密封性后台审计与逐操作性能分析（Jupiter / Tenfrend_b）

> **状态：1.0 实机历史数据（2026-12-20；树实现时期）。** 审计的 A/群/SEALED 语义在 1.1 未变，但 1.1 已移除树并改用 16³ 页分量图/洪水、群存档 v2、API root/anchor 移除；文中的树/根/锚/旧性能数字是 1.0 baseline，不是 1.1 结果。1.1 尚未在 Jupiter 全量复跑；1.1 证据见 [PAGE_TOPOLOGY.md](benchmark-suite/results/v1.1/PAGE_TOPOLOGY.md) 与 [PERF.md](benchmark-suite/results/v1.1/PERF.md)（均已随仓库提交）。

数据来源：Jupiter 实机，`bskyblock_world`，Tenfrend_b 岛；`regions.mode: islands`，192×256×192 区域 `[-96..95, -48..207, 704..895]`，`policy.mode: barrier-list`、`barrier-list: [GLASS]`。  
审计时地图状态：`A=2243, groups=3`；玻璃方块 1693 个，玻璃包围盒 `[-37..4, 78..91, 773..793]`。  
性能原始数据：[glass-house-placements.csv](benchmarks/glass-house-placements.csv)、[glass-house-batches.csv](benchmarks/glass-house-batches.csv)。测试完成时共计 **2116 次放置事件**（最后 2048 条在 CSV 环形缓冲内）、**2474 个产生 barrier/passable 迁移的事件批次**（含拆除等）。

## 1. 玻璃房内部空气审计（独立 flood fill vs A 群）

审计命令：`/starbeam glass 48`。算法不依赖星图的星封定义，而是：

1. 在玻璃包围盒外扩 3 格的盒内，从边界开始对 PASSABLE 格做 6 邻域 flood fill（`barrier-list [GLASS]` 下仅 GLASS 是屏障，其他方块/空气都可通行）；
2. flood fill 到不了的 PASSABLE 格 = **物理封闭内部**；
3. 与引擎的 A 集逐格比较；同时给出物理内部非 A（幽灵空气）、玻璃包围盒内非 A 空气、A 但非物理封闭三类。

### 结果

| 项目 | 数量 | 说明 |
|---|---:|---|
| GLASS 屏障方块 | 1,693 | 包围盒 `[-37..4, 78..91, 773..793]` |
| 物理封闭内部（flood-enclosed passable） | **2,227** | 其中实际 `AIR` **2,204**，其他 PASSABLE（楼梯/末地烛等内饰）23 |
| 其中属于 A 的格子 | **2,227 / 2,227** | `enclosedA=2227` |
| 物理内部幽灵空气（封闭但非 A） | **0** | `enclosedGhostAir=0`、`enclosedGhostOther=0` |
| 玻璃房内 A 群 | g0 SEALED 2179 + g1 SEALED 48 = **2,227** | 两间密闭空间；与物理内部逐格一致 |
| A 但在物理封闭内部之外 | 16 | g2 **OPEN**，size=16；属“星封线视线闭合但 flood fill 可通到外部”的开放空气 |
| 玻璃包围盒内非 A 空气 | 8,412（含外部空气） | 矩形 bbox 会把房子形状之外的普通空气也框进来；**不是幽灵空气**，不作为结论 |

**结论：**

- 玻璃房物理封闭内部 **2,204 格实际空气 + 23 格内部可通行内饰，全部被划入 A 群**；`SEALED` 群 g0+g1 恰好覆盖全部 2,227 格封闭内部，**没有幽灵空气，也没有漏判的内部空气**。
- 另有 **16 格 A 属于 OPEN 群 g2**（`x=-18, y=87..90, z=780..786` 附近；根 `(-18,87,786)`，锚 `(-17,87,786)`）。它们不在物理封闭内部，是星封按六向视线判为 A、但 flood fill 能通到外部的开放空间；引擎把它们单列为 **OPEN**，没有误并入 SEALED 群。如果你认为这些格也应该密闭，需要检查该处与外部连通的开口。
- 玻璃房本身不是完整实心长方体，所以“玻璃包围盒内非 A 空气”包含房子外面的空气；判断内部是否幽灵空气应看 flood-enclosed 数值（0 幽灵）。

### 可视化方案（已加入）

```text
/starbeam viz [radius] [seconds] [ghost]     # 默认 radius=24, seconds=20；建议 /starbeam viz 32 30
/starbeam viz stop
```

- 对每个在线且拥有 `starbeam.admin` 权限的管理员，收集其 **radius 内、已加载区域所有群的全部 A 格**，**每 3 秒（60 tick）**在 **方块中心 `(x+0.5, y+0.5, z+0.5)`** 生成 **白色稳定 `END_ROD`** 粒子（每个 A 格 1 个、count=1/offset=0/speed=0；直接只发给该管理员）。
- `ghost` 模式额外在“物理封闭内部但非 A”的幽灵空气位置生成 **红色 `REDSTONE` 尘**；本次审计为 0 个，因此这栋房子不会有红点。OPEN 的开放 A 仍显示为白点（例如 g2 的 16 格）；用 `/starbeam groups`/`/starbeam at` 可确认它属于 OPEN 群。
- 命令只对附近管理员可见；默认半径 24，最大 32（按客户端可视范围限制），粒子列表上限 20,000 格；管理员会收到 A 样本坐标与总数提示。
- 另提供 `/starbeam glass [radius]`（默认以区域中心、即岛中心为圆心，半径 48）或 `/starbeam glass <x> <y> <z> [radius]` 做上述独立 flood fill 审计，输出与本节相同。
- 当前服务器上 `/starbeam viz 24 5` 由控制台执行时返回“no online player with permission starbeam.admin；请作为管理员玩家进入后执行”，说明命令已注册、等待玩家执行。

## 2. 逐操作性能分析

### 2.1 逐次放置（2116 次 BlockPlaceEvent，`Tenfrend_b`）

最后 2048 条样本（seq 69..2116）的统计；完整 2116 条的 tracker 汇总单列。

| 指标 | p50 | p90 | p95 | p99 | max | avg |
|---|---:|---:|---:|---:|---:|---:|
| 主线程 sync（分类+比较+提交，含诊断与日志） | 0.333 ms | 0.531 | 0.606 | 0.767 | 1.424* | 0.357 |
| 异步 engine（worker `BatchResult.nanos`） | 0.067 ms | 0.216 | 0.306 | 0.607 | 1.920* | 0.107 |

\* 上表为 CSV 窗口（seq≥69）；完整 2116 条含冷启动 #7 `sync=10.063 ms / engine=5.651 ms`，因此完整 max 为 10.063 / 5.651 ms。`slowSync=1`（仅 #7），`slowEngine=0`，`fallback=0`。

- 其中 **2,022 次 GLASS 放置**产生 BARRIER 迁移；**26 次内饰放置**（AIR→BIRCH_STAIRS 19 次、AIR→END_ROD 7 次）与当前 barrier 分类相同 → `same-class`，`engine=0.000 ms`，sync 0.029–0.096 ms，没有提交 runtime、没有群更新。这是“同类替换零开销”的实测证据。
- 所有 2048 条中每次放置的 `batchToggles` 都是 1（单方块事件单批次）；没有出现一次放置引发多格 A 大迁移的批次。
- 时间序列：最前 200 条 sync p50 0.471 ms（冷/JIT），之后稳定在 0.30–0.34 ms；engine p50 从 0.087 ms 降到 0.05–0.10 ms。除 #7 冷启动外没有持续漂移。

#### 按 A 规模（放置后的 A 数）

| A 区间 | n | sync p50 / p95 / max (ms) | engine p50 / p95 / p99 / max (ms) |
|---|---:|---|---|
| 0–100 | 335 | 0.419 / 0.735 / 1.291 | 0.079 / 0.379 / 0.604 / 1.371 |
| 101–500 | 798 | 0.334 / 0.575 / 1.424 | 0.062 / 0.281 / 0.661 / 1.518 |
| 501–1000 | 533 | 0.311 / 0.554 / 0.763 | 0.042 / 0.200 / 0.346 / 0.504 |
| 1001–2000 | 194 | 0.322 / 0.583 / 0.771 | 0.130 / 0.236 / 0.328 / 0.410 |
| 2001+ | 162 | 0.292 / 0.539 / 0.738 | 0.142 / 0.767 / 1.294 / 1.920 |

- 主线程 sync 随 A 几乎不变（p95 0.54–0.74 ms）。
- engine 在 A=501–2000 维持 p95 0.20–0.24 ms；到 **A>2000** 时 p95 升到 0.767 ms、p99 1.294 ms、max 1.920 ms（#2019 `(-31,79,774)`，A=2285，groups=3）；这是本次唯一可见的“随规模变慢”趋势，但绝对值仍 <2 ms，且远低于 25 ms 告警阈值。

#### 按群数

- 主大群阶段 `groups=3`：n=837，engine p50 0.059 / p95 0.277 / max 1.920 ms；
- 出现 4–17 个小群的阶段：engine p50 约 0.13–0.24 ms、p95 0.24–0.60 ms、max ≤0.80 ms（样本 4–144 条）。小群数量增多时，每次 placement 的固定成本（建群/并群/根锚）有可见抬升，但绝对量仍 <0.25 ms（p50）。

#### 最慢的放置

| rank | seq / 坐标 | 操作 | sync ms | engine ms | toggles | A / groups | 备注 |
|---|---|---|---:|---:|---:|---|---|
| 1 | #7 (1,82,782) | AIR→GLASS | 10.063 | 5.651 | 1 | 0 / 0 | 冷启动/JIT |
| 2 | #2019 (-31,79,774) | AIR→GLASS | 0.486 | 1.920 | 1 | 2285 / 3 | 大 A 群增长 |
| 3 | #428 (-10,89,785) | AIR→GLASS | 0.421 | 1.518 | 1 | 147 / 2 | 早期并群/建群 |
| 4 | #81 (2,85,781) | AIR→GLASS | 0.648 | 1.371 | 1 | 6 / 1 | 早期冷态 |
| 5 | #2022 (-31,80,774) | AIR→GLASS | 0.389 | 1.294 | 1 | 2282 / 3 | 大 A 群增长 |
| 6 | #587 (-26,83,783) | AIR→GLASS | 0.189 | 1.227 | 1 | 280 / 2 | 中等 A 并群/根 |
| 7 | #2045 (-36,79,786) | AIR→GLASS | 0.294 | 1.160 | 1 | 2275 / 3 | 大 A 群增长 |
| 8 | #2047 (-36,79,785) | AIR→GLASS | 0.344 | 1.035 | 1 | 2273 / 3 | 大 A 群增长 |
| 9 | #2107 (-29,79,774) | AIR→GLASS | 0.454 | 0.996 | 1 | 2240 / 3 | 大 A 群增长 |
| 10 | #2055 (-36,79,781) | AIR→GLASS | 0.236 | 0.923 | 1 | 2265 / 3 | 大 A 群增长 |

主线程 sync 最大（除 #7）为 #1081 `(-36,86,789)` 1.424 ms（engine 仅 0.026 ms）；#234 1.291、#93 1.211、#456 1.015 ms。它们与 engine 耗时不同步，指向主线程侧固定开销/GC/日志，而非算法大计算。

### 2.2 所有产生迁移的事件批次（含拆除/其他方块，2474 批）

从 `Queued event batch` 日志读取 `locations/toggles/lastApplyMs`（上一批真实 engine 耗时）；覆盖的 2474 个批次中 2473 个为 `locations=1`、1 个为 `locations=2`；`toggles` 全部为 1（一次为 2）。

| 指标 | p50 | p90 | p95 | p99 | max | avg |
|---|---:|---:|---:|---:|---:|---:|
| 所有迁移批次的 engine ms（n=2473 有效） | 0.085 | 0.257 | 0.372 | 0.766 | 5.682 | 0.134 ms |

- `>1 ms`：16 批（0.65%）；`>2 ms`：4 批；`>5 ms`：1 批（首个批次 5.682 ms，冷启动）；`>10 ms`：0 批。
- 慢批分布：5.682 ms（首次）、3.298 ms（rev 513）、2.374 ms（rev 1321）、2.349 ms（rev 51）、1.927 ms（rev 2374）、1.635 ms（rev 2364）、1.522 ms（rev 462）、1.464 ms（rev 24）、1.375 ms（rev 84）、1.316 ms（rev 15）、1.299 ms（rev 2377）、1.233 ms（rev 630）、1.165 ms（rev 2416）、1.044 ms（rev 99）、1.041 ms（rev 2418）。除首次外均为孤立点，未形成持续性抬升。
- 与放置统计对照：2116 次放置中 26 次同类内饰（不提交批次），2090 次玻璃放置产生迁移；2474 − 2090 ≈ **384 个批次来自拆除/其他方块操作**。最终 GLASS 屏障 1693 个，而 CSV 中 GLASS 放置 2022 次（窗口内）/总计约 2090 次 → 约 397 次玻璃被拆/替换，数量级吻合。旧版 tracker 只逐次记录放置，这 384 个拆除批次仅体现在批次级统计中；**当前服务器上的新构建已同时逐次跟踪 `BlockBreakEvent`**（`PlacementPerf total (place=… break=…)`，CSV 新增 `op` 列），后续测试可拆出拆除的 sync/engine 明细。

### 2.3 结论：有没有性能显著退化？

1. **没有显著退化。** 2116 次放置里只有 #7 第一次操作超过 5 ms（10.06 ms sync / 5.65 ms engine，冷 JIT）；热态 engine p99 0.607 ms、max 1.92 ms；event 批次 p99 0.766 ms、max 5.68 ms（仅首次）；没有任何 fallback、没有 engine 慢告警；A 增长到约 2300、群数最多 17 时仍保持亚毫秒 p95、2 ms 内 max。
2. **大 A 群（>2000）是唯一可见的缓慢上升区**：engine p95 0.77 ms（其他区间 0.20–0.38 ms），最慢热态样本集中在大群附近（#2019/#2022/#2045/#2047/#2107 等，A≈2240–2285，均 0.92–1.92 ms）。这是下一步最值得加细粒度计时的方向（A 增长/并群/根选择/定向），但它目前仍远低于会让人觉得卡顿的量级。
3. **小群数量多（4–17）时固定成本可见**：p50 从主群的 0.059 ms 升到 0.13–0.24 ms，符合“每次放置可能新建小群/并群”的模型；绝对开销小，可作为次级优化点。
4. **主线程 sync 是主要开销，且包含测量/诊断成本**：平均 0.357 ms vs engine 0.107 ms；当前 `diagnostics` 追踪（HashSet/HashMap、CompletableFuture 分配、per-sample 记录）与 `debug.log-batches` 的 `Queued event batch ... runtime.statsLine()` 日志都在 sync 路径内。生产可关闭逐批日志（`debug.log-batches: false`）并在不需要时关闭 tracking；优化前应先做 tracking off / log off 的 A/B，以免把诊断成本算到生产算法头上。事件桥本身还可减少每批 `LinkedHashSet`/`ArrayList` 分配、把单格快速路径短接（单格事件占 2473/2474 批）。
5. **同类替换确实零引擎开销**：26 次内饰（楼梯/末地烛）替换 engine=0、不提交批次、sync 0.03–0.10 ms；与之前实测一致。
6. **冷启动**：第一次放置 engine 5.65 ms、sync 10.06 ms，前几十次 p50 0.47 ms；可在插件启动后做一个小型 warmup 批次预热 JIT，降低首个玩家的首格延迟（收益为一次性）。

## 3. 本次新增/更新的插件能力

- `/starbeam glass [radius]` 或 `/starbeam glass <x> <y> <z> [radius]`：玻璃房内部独立 flood fill 审计（上述结果）。
- `/starbeam viz [radius] [seconds] [ghost]` / `/starbeam viz stop`：管理员白色稳定 `END_ROD` 粒子（每 3 秒刷新一次）显示所有半径内 A 格中心；`ghost` 额外用红色 `REDSTONE` 标记物理封闭但非 A 的幽灵空气。
- 性能追踪扩展：`BlockPlaceEvent` 与 `BlockBreakEvent` 都逐次记录（`op=PLACE/BREAK`，CSV 增加 `op` 列；`report` 显示 `place/break` 计数）；当前构建 hash `091B2AB4…D37453`，Jupiter 已安装并运行，tracker 已清零等待后续测试。
