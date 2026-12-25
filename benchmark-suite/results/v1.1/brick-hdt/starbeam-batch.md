# airtight-engine 批量更新/复杂拓扑基准

- 时间：2026-12-25T03:11:00.807128800Z
- JVM：21.0.4 / OpenJDK 64-Bit Server VM
- JVM 参数：`-Xmx4g -XX:+UseZGC -XX:+AlwaysPreTouch -Xms4g -Xmx4g`
- 每个阶段先预热（见场景表），计时只覆盖 `setBlocks`；`update+queries` 再加全局与点查询。
- 同一个批量批次的分块重算只做一次；跨砖旧顶点先全部拆掉，再装新顶点，最后按最终摘要重连。

| 场景 | 阶段 | n | mean ms | p50 | p99 | p99.9 | max | >10ms | 平均影响砖数 |
|---|---|---:|---:|---:|---:|---:|---:|---:|---:|
| partition-94M | split-125 (partition tunnel closed) | 500 | 1.9689 | 1.8762 | 3.1266 | 3.6581 | 3.6581 | 0 | 8.0000 |
| partition-94M | merge-125 (partition tunnel opened) | 500 | 1.9611 | 1.8683 | 3.3880 | 4.3534 | 4.3534 | 0 | 8.0000 |
| outer-plug-94M | seal-100 (5x5x4 outer wall plug) | 500 | 0.9628 | 0.9151 | 1.6976 | 1.9036 | 1.9036 | 0 | 4.0000 |
| outer-plug-94M | open-100 (5x5x4 outer wall plug) | 500 | 0.9925 | 0.9412 | 1.8278 | 2.4576 | 2.4576 | 0 | 4.0000 |
| local-random-125 | toggle-125 (one brick, random cells) | 500 | 0.8155 | 0.8479 | 1.3718 | 1.6654 | 1.6654 | 0 | 1.0000 |
| scattered-random-128-B32 | toggle-128 (uniform over 512^3) | 200 | 27.9804 | 27.8726 | 30.3716 | 31.4114 | 31.4114 | 200 | 126.0600 |
| scattered-random-128-B16 | toggle-128 (uniform over 512^3) | 200 | 5.8912 | 5.6754 | 11.6849 | 14.8035 | 14.8035 | 5 | 127.7750 |
| many-small-125 | destroy-50x2 (125 -> 75 cavities) | 300 | 1.3123 | 1.2167 | 1.9569 | 2.1244 | 2.1244 | 0 | 4.0000 |
| many-small-125 | repair-50x2 (75 -> 125 cavities) | 300 | 1.3832 | 1.2810 | 2.0595 | 2.5191 | 2.5191 | 0 | 4.0000 |

## 场景说明与建图

- **partition-94M**（512^3, B=32, init 595.8041 ms, warmup pairs 250）：sealed 94.8M-cell room split into two sealed cavities by filling a 125-cell tunnel through a partition; opening merges them
- **outer-plug-94M**（512^3, B=32, init 293.5370 ms, warmup pairs 250）：sealed 94.8M-cell room with a 5x5x4 = 100-cell opening in its outer wall; one batch seals it, one batch opens it
- **local-random-125**（512^3, B=32, init 155.0368 ms, warmup pairs 250）：125 distinct randomly chosen cells in one 32^3 brick per batch; the brick sits inside a solid embedded block so every toggle changes its local topology
- **scattered-random-128-B32**（512^3, B=32, init 340.2701 ms, warmup pairs 100）：128 distinct random cells uniformly scattered over the 512^3 world per batch; includes the cost of recomputing every touched brick
- **scattered-random-128-B16**（512^3, B=16, init 516.1209 ms, warmup pairs 100）：128 distinct random cells uniformly scattered over the 512^3 world per batch; includes the cost of recomputing every touched brick
- **many-small-125**（128^3, B=32, init 46.2491 ms, warmup pairs 125）：125 simultaneously maintained hollow spheres (radius 6, wall 2); a 100-cell batch destroys 50 of them, another repairs them

> 计时值包含 Java 分配、HDT 更新及 JVM 调度；这是单机实测，不是硬实时证明。
