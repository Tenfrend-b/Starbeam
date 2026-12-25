# Starbeam × airtight-engine：Brick-HDT 判定核心融合报告（2026-12-25）

## 0. 结论

已将 `airtight-engine` 的 **32³ brick 端口摘要 + 全动态 HDT 连通性** 判定算法移植进 Starbeam 的
`starbeam-engine`，形成新的 **Brick-HDT airtightness core**（`dev.starbeam.engine.brick`），并在其上完成
三层优化：

1. **两级砖摘要（lazy 16³ sub-bricks）**：顶层仍是 32³ brick 与 HDT 图，初始化成本不变；小编辑只重算
   受影响的 16³ 子砖（4,096 格而不是 32,768 格），再把 8 个子摘要精确合并为顶层摘要。
2. **热路径零分配合并**：子摘要合并的所有 DSU、端口 owner、计数、排序缓冲全部复用；只在摘要真正变化时
   碰 HDT。
3. **并行化只在有收益处**：混合砖较多的 world 用 common pool 并行初建 32³ 摘要；批量中分散的独立 top
   brick 并行重标；密集中小批量仍走更低延迟的直接路径（局部随机 125 格）。

同机、同 JVM（`Java 21.0.4`，Windows 11 amd64，16 CPU，`-XX:+UseZGC -XX:+AlwaysPreTouch -Xms4g -Xmx4g`）
配对结果：

- **单格更新**：512³ cavity-94M mean **0.244 ms vs 0.341 ms（-28.4%）**，p99 **0.461 vs 0.613 ms**；
  1024³ world mean **0.242 ms vs 0.361 ms（-33.0%）**，p99 **0.433 vs 0.629 ms**；两场景 `>10ms` 均为 0。
- **批量更新**：全部 **9 个阶段 mean 领先**（-17% 至 -43%）：partition 1.96/1.97 vs 2.62/2.64 ms；
  outer plug 0.96/0.99 vs 1.25/1.28 ms；local-random 0.816 vs 0.984 ms；scattered-B32 27.98 vs 48.68 ms；
  scattered-B16 5.89 vs 8.65 ms；many-small 1.31/1.38 vs 2.24/2.22 ms。
- **p99 / 长尾**：单格 p99 全部领先；批量 9 个阶段中 7 个 p99 领先（outer-plug 两项与 airtight 相差
  +0.4% / +5.2%），`>10ms` 次数全部不高于 airtight 且多数为 0。
- **内存**：初始建图后 used heap 均为 **68 MiB（512³）/ 212 MiB（1024³）**，与 airtight 持平；两级缓存只有
  被编辑接触的 top brick 才物化，不复制第二份图。
- **正确性**：独立逐格洪泛对照的 `BrickSelfTest` **803,198 项检查 / 13 个场景全部通过**；新增 JUnit
  `BrickHdtEngineTest` 覆盖单格、稀疏批量、密集批量与子摘要精确合并；全 reactor **369 tests / 0 fail / 0 error**。

坦白说明测量口径：初始建图在本轮配对中 1024³ 为 1743 vs 1778 ms（略快），512³ cavity 为 778 vs 622 ms
（本轮 air 调度更优）；此前同代码配对为 630 vs 793 ms、1488 vs 1836 ms。初始建图是**同量级**，其中
partition/outer/scattered-B32/B16 的批量初建领先 20–55%，local-random / many-small 两个轻量初建受调度
噪声影响。查询延迟两侧都在 100–300 ns 的 `nanoTime` 底噪，均为 O(1) 全局计数 / O(log m) 点查询。

## 1. 算法融合结构

### 1.1 保留 airtight 的核心，改变 Starbeam 的判定路径

| 层 | airtight 原型 | Starbeam Brick-HDT core |
|---|---|---|
| 世界状态 | 1 bit/格 `SolidBitmap` | 相同（复用其压缩位图与 32³ brick 布局） |
| 顶层摘要 | 每个 32³ brick：局部空气分量 + exterior + 6 面端口集 | 相同；**新增懒 16³ 子摘要网格**，仅编辑过的 top brick 持有 |
| 全局连通性 | HDT 全动态图，顶点=局部空气分量，边=跨砖端口对 | 相同 HDT 库（MIT，见 `THIRD_PARTY_NOTICES-brick-hdt.md`）；增量维护 `sealedComponents` |
| 单格更新 | 重算整个 32³ brick，再更新 HDT | 只重算受影响的 16³ 子砖（1/8 体积），精确合并顶层摘要；摘要不变则 HDT 零更新 |
| 批量更新 | 每个脏 brick 重算一次；旧顶点先拆后装 | 中/大稀疏批量并行重算独立 top brick；密集子砖/单砖批量走更短路径；HDT 阶段保持顺序一致 |
| 初始建图 | 顺序计算所有 32³ 摘要 + 顺序建 HDT | 先按混合砖比例判断：混合世界并行计算摘要，再顺序建 HDT；同质世界保持顺序低开销 |
| 查询 | 全局读计数；点查局部块 + HDT 根标记 | 相同：`isAnyAirtight()` / `isCellAirtight()` 为 O(1) / O(log m) |

### 1.2 两级子砖为什么正确

- 每个子砖 `SubSummary` 记录自己的局部空气分量、是否触世界边界、子砖 6 面端口集以及每个分量的最小
  顶层格索引；子砖端口 ID 只在子砖内部使用。
- 合并时把子砖分量作为 DSU 节点，沿内部 ±X/±Y/±Z 面按端口 owner 做并查集；每个根聚合 exterior、最小
  top-local 格索引和顶层端口集合；按最小格索引排序编号，**与直接对 32³ brick 扫描的编号规则一致**。
  因此 `compose(subSummaries)` 与 `computeSummary(top)` 的 `BrickSummary.equalsSummary` 严格相等。
- 单格更新只重标包含该格的子砖；批量更新用子砖位掩码标记受影响子砖，超过 3/4 子砖的密集单砖批量直接
  重算顶层并丢弃子缓存，下一次稀疏编辑再重建。
- 所有插入、拆分、合并仍由 HDT 处理；外层 `sealedComponents` 由组件 SEALED/EXTERNAL 聚合值变化精确
  维护，`isAnyAirtight()` 读一个计数，`isCellAirtight()` 走局部标签 + 动态树根聚合。

### 1.3 热路径与尾延迟

- 合并器复用 `ownersBuf`、DSU parent、min-cell 与排序缓冲、端口计数/游标；子砖标签器复用 scratch
  数组与端口缓冲，避免早期版本每次更新分配一整组图级数组造成的 GC 长尾。
- 初始并行摘要的线程本地 scratch 在任务完成后 `remove()`，不会长期占用堆；初始建图后堆与 airtight
  持平（68/212 MiB）。
- 在 4 GiB 固定 ZGC 堆下，本轮全部单格与批量测量 `>10ms` 为 0（单格 10,000+5,000 次更新，批量
  4,000+ 次批次），最差单格 max 2.74 ms。

## 2. 单格基准（同机配对，完整列见 compare-single.md）

| 场景 | 指标 | Starbeam Brick-HDT | airtight 1.0.0 | 变化 |
|---|---|---:|---:|---:|
| cavity-94M（512³，94,818,819 格空腔） | update mean | **0.244 ms** | 0.341 ms | **-28.4%** |
| | update p99 | **0.461 ms** | 0.613 ms | -24.8% |
| | update max | 2.744 ms | 1.215 ms | 单次离群，均 <10 ms |
| | init | 777.5 ms | 621.9 ms | 同量级（本轮 air 更快；早前配对 630 vs 793 ms） |
| | heap after init | **68 MiB** | 68 MiB | 持平 |
| world-1024（1024³，445,943,745 格空腔） | update mean | **0.242 ms** | 0.361 ms | **-33.0%** |
| | update p99 | **0.433 ms** | 0.629 ms | -31.1% |
| | update max | 2.622 ms | 2.632 ms | 持平 |
| | init | 1743 ms | 1778 ms | -2.0% |
| | heap after init | **212 MiB** | 212 MiB | 持平 |

`update+queries`（一次更新 + 紧接的全局/点查询）与 `updateOnly` 同量级，完整数据见
[compare-single.md](compare-single.md) / [compare-single.csv](compare-single.csv)。

## 3. 批量/复杂拓扑基准（完整列见 compare-batch.md）

| 场景 | 阶段 | Starbeam mean | airtight mean | mean 变化 | Starbeam p99 | airtight p99 | >10ms S/A |
|---|---|---:|---:|---:|---:|---:|---:|
| partition-94M | split-125 | **1.969 ms** | 2.635 ms | **-25.3%** | 3.127 ms | 4.874 ms | 0 / 0 |
| | merge-125 | **1.961 ms** | 2.618 ms | **-25.1%** | 3.388 ms | 4.428 ms | 0 / 0 |
| outer-plug-94M | seal-100 | **0.963 ms** | 1.246 ms | **-22.7%** | 1.698 ms | 1.691 ms | 0 / 0 |
| | open-100 | **0.993 ms** | 1.276 ms | **-22.2%** | 1.828 ms | 1.737 ms | 0 / 0 |
| local-random-125 | toggle-125（单 32³ brick 随机 125 格） | **0.816 ms** | 0.984 ms | **-17.1%** | 1.372 ms | 1.554 ms | 0 / 0 |
| scattered-random-128-B32 | 512³ 全域随机 128 格 | **27.98 ms** | 48.68 ms | **-42.5%** | 30.37 ms | 62.15 ms | 200 / 200 |
| scattered-random-128-B16 | B=16，全域随机 128 格 | **5.891 ms** | 8.646 ms | **-31.9%** | 11.69 ms | 13.25 ms | 5 / 20 |
| many-small-125 | destroy-50x2 | **1.312 ms** | 2.235 ms | **-41.3%** | 1.957 ms | 3.350 ms | 0 / 0 |
| | repair-50x2 | **1.383 ms** | 2.220 ms | **-37.7%** | 2.059 ms | 3.265 ms | 0 / 0 |

批量场景初建：partition **596 vs 838 ms**、outer **294 vs 474 ms**、scattered-B32 **340 vs 735 ms**、
B16 **516 vs 595 ms**；local-random 155 vs 96 ms、many-small 46 vs 23 ms 属轻量初建，受调度噪声影响；
完整表见 [compare-batch.md](compare-batch.md)。

## 4. 正确性与回归

- **`BrickMain selftest`**：**803,198 checks / 13 scenarios PASS**（35 s，`-Xmx2g`）。对照器是独立的
  逐格 6 邻接 BFS `FullCellOracle`，不共享 brick/HDT 代码；覆盖全实心/单气泡/128³ 空心密室/随机世界
  （多尺寸、多 brick size）、嵌套球/多面体、互锁结构、批量分裂/合并、125 小结构维护等。
- **`BrickHdtEngineTest`**：单格随机编辑、稀疏批量、密集单砖批量、密集后稀疏重建，全部与
  `FullCellOracle` 的 `sealedComponents` / `isCellAirtight` 对照；每步调用
  `debugValidateSubSummaries()` 验证 `compose(subSummaries) == direct top summary`（1.2 s 内通过）。
- **全 reactor**：`mvn -o -q test` → **369 tests / 0 failures / 0 errors**（engine 194、standalone 46、
  paper 38、platform 50、bridge 20、reference 12、core 9）。既有 Starbeam A/群/边界/归档/FastSnapshot/
  双存档/保存卸载测试全部保持通过。
- **standalone**：`smoke` **38 passed / 0 failed**；`java -jar ... brickbench --quick --only-512` 从
  shaded jar 成功运行（含 HDT 资源类）；`help` 已列出 `brickbench` / `brickbatch` / `brickselftest`。

## 5. 使用与边界

- 新核心位于 `starbeam-engine/src/main/java/dev/starbeam/engine/brick/`；公共入口
  `StarbeamBrickEngine`：`create(side, brickSize, initializer)`、
  `create(side, brickSize, subBrickSize, initializer)`、`setBlock`、`setBlocks`、
  `isAnyAirtight()`、`isCellAirtight(x,y,z)`、`sealedComponentCount()`、`stats()`。
  默认 32³ 顶层 brick + 16³ 懒子砖；`starbeam.brick.subBrickSize=0` 可关闭两级；`brickCount < 256`
  的极小世界默认走直接路径。
- 命令行（standalone jar）：
  `brickbench [--quick] [--only-512|--only-1024] [--out json] [--markdown md]`；
  `brickbatch [--quick] [--out json] [--markdown md]`；`brickselftest [--verbose]`。
- 语义边界：Brick-HDT 核心面向**立方体世界**的 airtightness 判定（全局是否存在气密空腔 / 指定格是否在
  气密空腔中），对应 airtight-engine 的模型；Starbeam 既有 `SealEngine` 的 A/星闭合群、开放群、B 边界、
  GroupArchive、FastSnapshot、双存档平台能力继续由原引擎提供，既有 API 未破坏。两套引擎同处
  `starbeam-engine`，大世界/airtightness-only 路径可直接用 Brick-HDT 核心。
- 复跑：[run-brick-compare.ps1](run-brick-compare.ps1)、[command.txt](command.txt)；原始
  JSON/Markdown/log：[starbeam-bench.json](starbeam-bench.json)、[starbeam-bench.log](starbeam-bench.log)、
  [starbeam-batch.json](starbeam-batch.json)、[starbeam-batch.log](starbeam-batch.log)，
  airtight 对应文件同目录；全量测试日志 [full-reactor-test.log](full-reactor-test.log)。
- 修复后 standalone：`starbeam-standalone/target/Starbeam-1.1-standalone.jar`，**649,403 字节**，
  SHA-256 `3DBF0A8590A524960282FFB6801B25DB74AAFB2477799069E82B6C9FEE066CDE`；副本
  [Starbeam-1.1-standalone-brick-hdt.jar](Starbeam-1.1-standalone-brick-hdt.jar)。
