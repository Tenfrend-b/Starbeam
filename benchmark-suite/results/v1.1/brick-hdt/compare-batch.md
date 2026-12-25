# Brick-HDT 批量/复杂拓扑基准：同机同 JVM 参数对照

- 数据：`starbeam-batch.json`（Starbeam 新核心，最终构建）与 `airtight-batch.json`（原 airtight-engine 1.0.0）；均 `-XX:+UseZGC -XX:+AlwaysPreTouch -Xms4g -Xmx4g`。
- 计时只覆盖 `setBlocks`；每场景先预热，均校验 changedCells/sealedComponents 一致。

| 场景 | 阶段 | Starbeam mean | airtight mean | mean 变化 | Starbeam p99 | airtight p99 | p99 变化 | Starbeam max | airtight max | Starbeam >10ms | airtight >10ms |
|---|---|---:|---:|---:|---:|---:|---:|---:|---:|---:|---:|
| partition-94M | split-125 (partition tunnel closed) | 1.969 ms | 2.635 ms | -25.3% | 3.127 ms | 4.874 ms | -35.8% | 3.658 ms | 5.480 ms | 0 | 0 |
| partition-94M | merge-125 (partition tunnel opened) | 1.961 ms | 2.618 ms | -25.1% | 3.388 ms | 4.428 ms | -23.5% | 4.353 ms | 5.245 ms | 0 | 0 |
| outer-plug-94M | seal-100 (5x5x4 outer wall plug) | 0.963 ms | 1.246 ms | -22.7% | 1.698 ms | 1.691 ms | +0.4% | 1.904 ms | 2.238 ms | 0 | 0 |
| outer-plug-94M | open-100 (5x5x4 outer wall plug) | 0.993 ms | 1.276 ms | -22.2% | 1.828 ms | 1.737 ms | +5.2% | 2.458 ms | 2.441 ms | 0 | 0 |
| local-random-125 | toggle-125 (one brick, random cells) | 0.816 ms | 0.984 ms | -17.1% | 1.372 ms | 1.554 ms | -11.7% | 1.665 ms | 1.807 ms | 0 | 0 |
| scattered-random-128-B32 | toggle-128 (uniform over 512^3) | 27.980 ms | 48.678 ms | -42.5% | 30.372 ms | 62.153 ms | -51.1% | 31.411 ms | 67.680 ms | 200 | 200 |
| scattered-random-128-B16 | toggle-128 (uniform over 512^3) | 5.891 ms | 8.646 ms | -31.9% | 11.685 ms | 13.250 ms | -11.8% | 14.803 ms | 16.802 ms | 5 | 20 |
| many-small-125 | destroy-50x2 (125 -> 75 cavities) | 1.312 ms | 2.235 ms | -41.3% | 1.957 ms | 3.350 ms | -41.6% | 2.124 ms | 3.488 ms | 0 | 0 |
| many-small-125 | repair-50x2 (75 -> 125 cavities) | 1.383 ms | 2.220 ms | -37.7% | 2.059 ms | 3.265 ms | -36.9% | 2.519 ms | 3.513 ms | 0 | 0 |

## 批量场景建图时间与内存（每场景独立构建）

| 场景 | Starbeam init | airtight init | 说明 |
|---|---:|---:|---|
| partition-94M | 595.8 ms | 838.4 ms | 512^3/128^3 建图；并行初建在墙/分散世界收益明显，小/轻场景受调度噪声影响 |
| outer-plug-94M | 293.5 ms | 473.8 ms | 512^3/128^3 建图；并行初建在墙/分散世界收益明显，小/轻场景受调度噪声影响 |
| local-random-125 | 155.0 ms | 96.2 ms | 512^3/128^3 建图；并行初建在墙/分散世界收益明显，小/轻场景受调度噪声影响 |
| scattered-random-128-B32 | 340.3 ms | 734.9 ms | 512^3/128^3 建图；并行初建在墙/分散世界收益明显，小/轻场景受调度噪声影响 |
| scattered-random-128-B16 | 516.1 ms | 595.1 ms | 512^3/128^3 建图；并行初建在墙/分散世界收益明显，小/轻场景受调度噪声影响 |
| many-small-125 | 46.2 ms | 23.3 ms | 512^3/128^3 建图；并行初建在墙/分散世界收益明显，小/轻场景受调度噪声影响 |
