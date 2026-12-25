# Brick-HDT 单格更新基准：同机同 JVM 参数对照（Starbeam 新核心 vs airtight-engine）

JVM: `-XX:+UseZGC -XX:+AlwaysPreTouch -Xms4g -Xmx4g`，Java 21.0.4，Windows 11 amd64，16 CPU。

| 场景 | 指标 | Starbeam | airtight | 变化 | airtight >10ms |
|---|---|---:|---:|---:|---:|
| cavity-94M | updateOnly | 0.244 ms | 0.341 ms | -28.4% | 0 |
| cavity-94M | update+queries | 0.245 ms | 0.342 ms | -28.4% | 0 |
| cavity-94M | init | 777.537 ms | 621.880 ms | +25.0% |  |
| world-1024 | updateOnly | 0.242 ms | 0.361 ms | -32.9% | 0 |
| world-1024 | update+queries | 0.242 ms | 0.361 ms | -32.9% | 0 |
| world-1024 | init | 1743.192 ms | 1778.454 ms | -2.0% |  |

## 初始构建、内存与更新尾延迟（JSON 原始字段）

| 场景 | 空腔格数 | Starbeam init | airtight init | Starbeam heap | airtight heap | 更新 mean（Starbeam/airtight） | 更新 p99 | 更新 max |
|---|---:|---:|---:|---:|---:|---:|---:|---:|
| cavity-94M | 94,818,819 | 777.5 ms | 621.9 ms | 68.0 MiB | 68.0 MiB | 0.244 / 0.341 ms | 0.461 / 0.613 ms | 2.744 / 1.215 ms |
| world-1024 | 445,943,745 | 1743.2 ms | 1778.5 ms | 212.0 MiB | 212.0 MiB | 0.242 / 0.361 ms | 0.433 / 0.629 ms | 2.622 / 2.631 ms |

## 查询延迟（每类 50,000 次；计时器分辨率约 100 ns）

| 场景 | 查询 | Starbeam p50 / p99 | airtight p50 / p99 |
|---|---|---:|---:|
| cavity-94M | pointQueryClosed | 100 / 100 ns | 100 / 100 ns |
| cavity-94M | pointQueryOpen | 100 / 100 ns | 100 / 100 ns |
| cavity-94M | globalQueryClosed | 0 / 100 ns | 0 / 100 ns |
| cavity-94M | globalQueryOpen | 0 / 100 ns | 0 / 100 ns |
| world-1024 | pointQueryClosed | 100 / 100 ns | 100 / 100 ns |
| world-1024 | pointQueryOpen | 100 / 100 ns | 100 / 100 ns |
| world-1024 | globalQueryClosed | 0 / 100 ns | 0 / 100 ns |
| world-1024 | globalQueryOpen | 0 / 100 ns | 0 / 100 ns |
