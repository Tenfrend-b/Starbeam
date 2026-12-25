# airtight-engine 批量更新/复杂拓扑基准

- 时间：2026-12-25T03:11:32.409507200Z
- JVM：21.0.4 / OpenJDK 64-Bit Server VM
- JVM 参数：`-Xmx4g -XX:+UseZGC -XX:+AlwaysPreTouch -Xms4g -Xmx4g`
- 每个阶段先预热（见场景表），计时只覆盖 `setBlocks`；`update+queries` 再加全局与点查询。
- 同一个批量批次的分块重算只做一次；跨砖旧顶点先全部拆掉，再装新顶点，最后按最终摘要重连。

| 场景 | 阶段 | n | mean ms | p50 | p99 | p99.9 | max | >10ms | 平均影响砖数 |
|---|---|---:|---:|---:|---:|---:|---:|---:|---:|
| partition-94M | split-125 (partition tunnel closed) | 500 | 2.6348 | 2.5286 | 4.8738 | 5.4803 | 5.4803 | 0 | 8.0000 |
| partition-94M | merge-125 (partition tunnel opened) | 500 | 2.6179 | 2.5212 | 4.4281 | 5.2448 | 5.2448 | 0 | 8.0000 |
| outer-plug-94M | seal-100 (5x5x4 outer wall plug) | 500 | 1.2456 | 1.1981 | 1.6913 | 2.2377 | 2.2377 | 0 | 4.0000 |
| outer-plug-94M | open-100 (5x5x4 outer wall plug) | 500 | 1.2759 | 1.2316 | 1.7367 | 2.4408 | 2.4408 | 0 | 4.0000 |
| local-random-125 | toggle-125 (one brick, random cells) | 500 | 0.9837 | 1.0363 | 1.5541 | 1.8073 | 1.8073 | 0 | 1.0000 |
| scattered-random-128-B32 | toggle-128 (uniform over 512^3) | 200 | 48.6782 | 47.9720 | 62.1532 | 67.6797 | 67.6797 | 200 | 126.0600 |
| scattered-random-128-B16 | toggle-128 (uniform over 512^3) | 200 | 8.6459 | 8.4199 | 13.2501 | 16.8015 | 16.8015 | 20 | 127.7750 |
| many-small-125 | destroy-50x2 (125 -> 75 cavities) | 300 | 2.2353 | 2.1468 | 3.3503 | 3.4884 | 3.4884 | 0 | 4.0000 |
| many-small-125 | repair-50x2 (75 -> 125 cavities) | 300 | 2.2195 | 2.1378 | 3.2650 | 3.5128 | 3.5128 | 0 | 4.0000 |

## 场景说明与建图

- **partition-94M**（512^3, B=32, init 838.4177 ms, warmup pairs 250）：sealed 94.8M-cell room split into two sealed cavities by filling a 125-cell tunnel through a partition; opening merges them
- **outer-plug-94M**（512^3, B=32, init 473.7754 ms, warmup pairs 250）：sealed 94.8M-cell room with a 5x5x4 = 100-cell opening in its outer wall; one batch seals it, one batch opens it
- **local-random-125**（512^3, B=32, init 96.1609 ms, warmup pairs 250）：125 distinct randomly chosen cells in one 32^3 brick per batch; the brick sits inside a solid embedded block so every toggle changes its local topology
- **scattered-random-128-B32**（512^3, B=32, init 734.8703 ms, warmup pairs 100）：128 distinct random cells uniformly scattered over the 512^3 world per batch; includes the cost of recomputing every touched brick
- **scattered-random-128-B16**（512^3, B=16, init 595.1404 ms, warmup pairs 100）：128 distinct random cells uniformly scattered over the 512^3 world per batch; includes the cost of recomputing every touched brick
- **many-small-125**（128^3, B=32, init 23.3020 ms, warmup pairs 125）：125 simultaneously maintained hollow spheres (radius 6, wall 2); a 100-cell batch destroys 50 of them, another repairs them

> 计时值包含 Java 分配、HDT 更新及 JVM 调度；这是单机实测，不是硬实时证明。
