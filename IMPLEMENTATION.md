# Starbeam 实现与性能工程记录（内部/维护者版）· v1.1

> 玩家与插件接入方请看 [GUIDE.md](GUIDE.md)；1.1 架构目标/不变量见 [docs/10-v1.1-architecture.md](docs/10-v1.1-architecture.md)，决策见 [ADR-010](docs/adr/ADR-010-tree-free-flood-v1.1.md)，迁移/待实测登记见 [docs/11-v1.1-migration-and-plan.md](docs/11-v1.1-migration-and-plan.md)。  
> 本文件记录 **1.1 当前实现**、验证状态、性能证据与已知边界；**1.0 的树实现记录已压缩为附录（历史）**。1.1 最终实测见同级工作区 [`PERF.md`](../benchmark-suite/results/v1.1/PERF.md)（2026-12-21；最终 `SealEngine.java` SHA256 `8234971C…E17E1F7`；`perf.csv` **925 行、0 failures**、57.2 s；单次运行/共享机器、与 1.0 非同条件 A/B）与实机 [`live-smoke/REPORT.md`](../benchmark-suite/results/v1.1/live-smoke/REPORT.md)；几何统计见 `PAGE_TOPOLOGY.md`。文中未标注【实测】者仍为估计/待实测。
>
> **第二轮（2026-12-21 晚，最终，仍是 1.1）**：**§0 是最终实现**（路径 B 两级归属 + 快否定 + `starbeam-bridge`/`starbeam-standalone`，`SealEngine.java` SHA256 `31E58568…D206`）。**§2–§6 是第一轮（1.1-final，`8234971C…`）的实现与实测记录**，保留作历史；其中“AIndex 值为 `(group<<32)|memberIndex`”“真分裂逐格重标整群”“COMPLEX 页逐格 leaf”“135 tests”“最终 SHA 8234971C”等表述以 §0 为准。第二轮实测：[ROUND2_BENCH.md](../benchmark-suite/results/v1.1/ROUND2_BENCH.md)、[pathb/PATHB_REPORT.md](../benchmark-suite/results/v1.1/bench-round2/pathb/PATHB_REPORT.md)、[SCENARIOS.md](../benchmark-suite/results/v1.1/SCENARIOS.md)、[DEGRADATION.md](../benchmark-suite/results/v1.1/DEGRADATION.md)、[docs/12](docs/12-round2-algorithms.md)。

## 0. 第二轮最终实现（2026-12-21 晚，仍是 1.1）

### 0.1 交付状态

| 项 | 最终值 |
|---|---|
| 版本 | **1.1**（`plugin.yml` 与全部 pom 模块 = 1.1；无 1.2） |
| 引擎源码 | `starbeam-engine`：`SealEngine.java` SHA256 `31E585687CEB82BD69CDE2E840C839E3CF665F5AB06F458DFB472CE5CC91D206`（19:21:11 冻结；A+ 增量 block 修复版）；新增 `PageBlocks.java`（1,635 B）；`AIndex.java` 编码改为 `(blockId << 32) | indexInBlock` |
| 模块 | 新增 `starbeam-bridge`（纯 Java：`SyncCoalescer`/`FlushPolicy`/`WorldKey`，Paper 与 standalone 共用，20 tests）与 `starbeam-standalone`（无服务端宿主、虚拟世界、CLI、基准、R512，20 tests 含 R512TorusTest 5）；`starbeam-paper` 改为 import bridge 并 shade 它（4 tests） |
| 构建/测试 | 干净 `mvn -o -q clean package` 19:31:24 exit 0；全 reactor **172 tests 全绿**：core 9 + reference 12 + engine 107 + bridge 20 + standalone 20（含 R512TorusTest 5）+ paper 4；smoke 38/38。engine 107 = 原 93 + `SealEngineFastNegationTest` 7 + `TwoLevelOwnershipTest` 7（+ A+ 增量归属测试）；`SealEngineFloodTest` 14（3 段按快否定更新）；Path B-only tree 149 |
| 产物 | `starbeam-paper/target/Starbeam-1.1.jar` 395,288 B，SHA256 `F910CD9EA8AD80F20DCD57CA6A4016E6BCE6383ABF1C9F6CDD76A8173C33DEF4`；`starbeam-standalone/target/Starbeam-1.1-standalone.jar` 381,733 B，SHA256 `C85D464C5EEBAF8449BE631A9711D4A0642B6304D445EDB744264A9C5E909747`；`dist/` 与 `SHA256SUMS.txt` 以最终同步为准 |
| 数据/报告 | [ROUND2_BENCH.md](../benchmark-suite/results/v1.1/ROUND2_BENCH.md)（第二轮主报告）、[SCENARIOS.md](../benchmark-suite/results/v1.1/SCENARIOS.md)（场景/模组/standalone）、[DEGRADATION.md](../benchmark-suite/results/v1.1/DEGRADATION.md)、[bench-round2/pathb/PATHB_REPORT.md](../benchmark-suite/results/v1.1/bench-round2/pathb/PATHB_REPORT.md)（A/B + 独立复核）、`bench-round2/`（`round2_*` / `round2_new_*` / `round2_ab_*`）、`kernel-mincap-all/REPORT.md`、`stress-live/REPORT.md`、`starbeam-standalone/results/` |
| 算法文档 | [docs/12-round2-algorithms.md](docs/12-round2-algorithms.md)（Path A/B/混合、快否定规则、动态策略、计数器、A/B） |

### 0.2 数据布局：两级归属（Path B）

- `AIndex` 值 = `(blockId << 32) | indexInBlock`：A 格指向**页内局部连通块（ownership block）**，不再直接带群号/成员下标。
- 每个非空 16³ 页有一组 `PageBlocks`（`blockIds[]`、`aCount`、按 6 连通页内分量划分）；块有 `blockPage[b]`、块内格数组；`blockOwner[b]` 指向全局群；群用侵入式块链表串起自己的块。**群的成员 = 它的块的格数组拼接**（`groupMembers`/`forEachMember`/`firstCellOf`/`sizeOf`/`groupOf` 对外语义不变）。
- 不变量：块只属于一页、只属于一个群；每块有 owner；群块链表头尾一致；页内块划分 == 页内 6 连通分量；跨群 A-A 接触不得存在。`verify()` 额外检查这些关系；`TwoLevelOwnershipTest`（6 tests）对拍。

### 0.3 A− / 快否定 / A+ / 合并

- **A−**：摘格（块内 O(1) swap-remove、`gSize--`、`PageBlocks.aCount--`）→ **快否定**（单格、群非空；`fastNegates` 在页重分区前用 26 邻域 3×3×3 壳判定；命中则跳过页重分区与块图 flood，仅标脏邻接）→ 未命中/多格：`reblockPages` 只重分区失去 A 的页（≤4,096 格/页）→ **块图 flood**（节点=块、边=跨页 A-A 邻接；种子=挨着被删格的幸存块；种子全连通早停；否则按精确分量把块重指 `blockOwner`）。**没有逐格重写幸存成员、没有成员表重建、没有树**；COMPLEX 页的局部块也是块图普通节点（不再逐格 leaf）；`PageTopology` 仍是惰性存档/诊断视图，只在访问页数 ≤128 时顺便预热（`-Dstarbeam.engine.warmTopologyPages`）。
- **A+**：新格连通块先建临时块，与 6 邻旧群并查集；只重分区新增 A 的页；临时块释放；不跑 flood。
- **合并**：拼接块链表 + 重指被吸收块的 owner，O(被吸收块数)。
- **快否定规则**（`fastNegates(g, v)`）：取 `v` 的 3×3×3 壳（不含中心）中同群 A 格；`F_in` = 同页面邻居（必须非空且在页内 26 邻接里全连通）；`F_out` = 跨页面邻居（每个都必须经壳内 A 格连回 `F_in`）；全通过 → 证明删后群仍连通。开关 `-Dstarbeam.engine.fastNegation=false`（默认 **true**）/`setFastNegationEnabled`；计数器 `fastNegated` / `fastNegationMisses`（仅启用时统计；多格删除不走快否定、不计 miss）。
- **新计数器**：`ownerPagesReblocked`、`ownerCellsReblocked`（仅重分区页内的格数，不是整群）、`ownerBlockRelabels`、`ownerReblockNanos`、`ownerAdjacencyNanos`、`ownerFloodNanos`、`ownerWarmNanos`、`scanNanos`（改动登记/扫描）、`mutateNanos`、`fastNegated`、`fastNegationMisses`；`statsLine()` 追加 `owners[blocks=…,blockHigh=…,adjDirty=…]`；查询 `ownerBlocks()`、`ownerPages()`。公开 API 无语义删除/签名变更。
- **路径 A（未采用）**：`SplitStrategy` `LEGACY/STREAM/PARALLEL/AUTO`、`parallelMinCells=500,000`、`autoParallelMinCells=1,000,000`、`streamCells` 等只在 engine-opt 分支与 `round2_ab_*` 对照里；**最终引擎没有 `SplitStrategy`/`STREAM`/`PARALLEL`**。

### 0.4 性能（同 bench A/B，旧 1024³/base0 摆放；`PATHB_REPORT.md` §4/§4b/§4c）

| 场景 | 纯 1.1 同 bench | flat+快否定 | **路径 B+快否定** |
|---|---:|---:|---:|
| `shell200` 门关（1 格真分裂） | 690.2 ms（历史 PERF 216–264） | 59.5 ms | **1.76 ms**（独立探针 1.05–1.41） |
| `shell200` 开门合并 | 130.4 ms | 52.0 ms | **0.100 ms**（独立 0.18–0.21） |
| `shell200` 整墙分裂（含放置扫描） | 1,506.4 ms（历史 596–827） | 757.4 ms | **438.9 ms**（独立 348.7–357.5；scan≈328） |
| `shell200` 整墙恢复 | 192.7 ms（历史 68–104） | 141.0 ms | **30.7 ms**（独立 38.2–44.5） |
| `shell128` 门关 | 183.1 ms | 12.38 ms | **0.607 ms**（独立 0.94–1.60） |
| `manifold` 单管切断 | 41.57 ms | 17.88 ms | **0.591 ms**（独立 0.46–0.50） |
| 200³ 逐块砌墙（39,204 格，独立探针） | 3,771.4 ms（baseline 8234971C） | — | **441.8 ms**，p50 0.007 / p95 0.015 / p99 0.028 / max 59.5；命中 39,035/39,204；关快否定 18.5 s |
| 48³ 逐块砌墙（2,116 格） | 269–275 ms（2,116 flood） | 10.6–15.3 ms | **20.0–32.4 ms**（2,107 hit / 9 miss；miss 各 ~1 ms） |
| 单格非分裂 A− `shell200`/`shell64` | 0.154 / 0.238 ms | 0.013 / 0.059 ms | **0.014 / 0.010 ms** |
| 基线 200³ / 128 / 64 / manifold | 606 / 426 / 45.6 / 21.0 ms | 885 / 225 / 11.5 / 7.3 ms | **633 / 116 / 14.2 / 11.9 ms**（噪声大） |

官方摆放（`shell200` 208³/base2）下第二轮全量（17 形状、逐块、快速批、压力、合成、增量、archive）见 ROUND2_BENCH 与 `round2_new_percentiles.csv`。**A+ 代价（Path B 初版，官方摆放全量）**：`reblockPages` 对每个新增 A 的页整页重分区（约 0.1–0.3 ms/页，≤4,096 格/页）→ 单格 A+1 `shell200` 0.0087→**0.168 ms**（16×）、逐块拆墙 111→**4,970 ms**（45×；`shell128` 29→2,473，84×）、随机批拆 157→**5,591 ms**、逐块外壳搭 `shell64` 379→1,689 / `shell128` 1,478→13,036 ms；整批合并/开门仍便宜（开门 0.158 ms、整墙一批拆 27 ms）。A+ 增量 block 修复版（最终 `31E58568…`）：逐块拆墙 shell200 4,970→**177.9–209 ms**（纯 129.4；约 1.4–1.6×）、shell128 46.8（纯 46.4）、shell64 14.9–28.3（纯 16.1）；随机批拆 shell200 85.5（纯 184）；单格 A+1 0.005–0.08 ms；逐块外壳搭 shell64 405.5（纯 379）/拆 1,464（A− 主导）；补回阴影 0.25–1.67 ms（仍与纯有差距、噪声大）。最终数字以 ROUND2_BENCH §9.5 / SCENARIOS §3.8 为准。**剩余成本**：整墙放置扫描（约 328 ms）、A+ 页重分区、复杂/稀疏/小群形状、随机逐块拆外壳、逐块墙的 9 次 miss（~1 ms/次）；长细通道、分散多洞、2 GB 真分裂内存、`shell200` 逐块外壳拆仍未测。详见 [DEGRADATION.md](../benchmark-suite/results/v1.1/DEGRADATION.md)。

### 0.5 无服务端 standalone 与 bridge

- `starbeam-bridge`：`SyncCoalescer`（pending 台账/重试/合并计数）、`FlushPolicy`（立即/延迟刷新，1→2→5→10 tick 退避）、`WorldKey`（26/26/12 位坐标打包）；行为与 Paper 原实现一致，可见性放宽为 public；测试从 paper 移至 bridge（20 tests）。
- `starbeam-standalone`：`VirtualWorld`、`StandaloneRegion`、`StandaloneService`、`HeadlessBridge`、`StandaloneShell`、`Smoke`、`Bench`、`GeometryCatalog`/`GeometryBench`、`StandaloneMain`；同一套 quiescence/延迟重试/暂停/存档语义（不是另一份算法）；17 标准形状 + 葡萄形/方环/圆环/球 + R512 圆环（standalone 独立；外半径 512、中心线 495、截面半径 16、1024³）。用法与结果：[starbeam-standalone/README.md](starbeam-standalone/README.md)、`starbeam-standalone/results/`。
- 共享：core/engine/bridge；各自宿主胶水：`starbeam-paper`（Bukkit 事件/调度/材料策略/钩子/命令/i18n）与 `starbeam-standalone`（虚拟世界/时钟/CLI）。合并台账或退避策略改动时，两边的 `flushBody` 必须一起改。

## 1. 当前交付（2026-12-21，1.1）

| 项 | 位置/数字 |
|---|---|
| 版本 | **1.1**（`plugin.yml` 与全部 pom 模块 = 1.1）；发布产物 **`dist/Starbeam-1.1.jar`**：379,063 B，SHA256 `846359a1c0918cf4ee2d899b99d0c861f2890c0c4e469670031b53860449b929`（live 实测的 13:40:34 构建；同源 clean 重建 hash 可能因时间戳不同）；`dist/Starbeam-1.0.jar` 保留为历史 1.0；`SHA256SUMS.txt` 已含二者 |
| 源码最终状态 | `SealEngine.java` SHA256 `8234971C37DD6EC333AA3520C4401F1383AB641ABFA120F38A805A1A6E17E1F7`（mtime 13:32:20）；engine 在 13:46 左右完成最终 clean build `mvn -o -q clean package`（exit 0） |
| 引擎（纯 Java 17，无第三方运行时依赖） | [starbeam-engine](starbeam-engine/)：`SealEngine`、`PageTopology`（新增）、`AIndex`、`BinaryStarMap`、`GroupArchive`、`runtime`、`archive/`、`bench/` |
| Paper 插件 | [starbeam-paper](starbeam-paper/)：`StarbeamService`/`RegionService`、`StarbeamListener` + **`SyncCoalescer`（新增）** + **`FlushPolicy`**、`StarbeamApiImpl`、`StarbeamCommand`、`SelfTest`、i18n |
| 公共 API | `dev.starbeam.paper.api.StarbeamAPI` / `SealQueryResult` / `Verdict` / `GroupInfo`；**1.1 移除 root/anchor 字段**（见 §3） |
| 测试 | 最终 clean build 全绿：**135** = core **9** + reference **12** + engine **93** + paper **21**（`SyncCoalescerTest` 10、`FlushPolicyTest` 7、`RuntimeQuiescenceContractTest` 2、`ApiSurfaceTest` 2）；`mvn -o -q clean package`（约 13:46）exit 0；surefire 报告 13:46，0 failures/errors |
| 基准 | 1.1 最终实测：[PERF.md](../benchmark-suite/results/v1.1/PERF.md)（`perf.csv` 925 行、0 failures、57.2 s；`V11Bench` + `EngineBench`/`ShapeBench` 1.1 指标）；实机 [live-smoke/REPORT.md](../benchmark-suite/results/v1.1/live-smoke/REPORT.md)；摘要见 §5；几何探针 `PAGE_TOPOLOGY.md` |
| 群存档 | **v2** `#STARBEAM-GROUP-ARCHIVE v2`（不兼容 1.0 v1；v1 明确拒绝）；`.sbm` v2 星图归档不变；live：v2 save/check/load + SBM save/verify PASS（进程内/较早 13:06 jar） |
| 用户指南 / 维护手册 / 变更记录 | [GUIDE.md](GUIDE.md) / [MAINTAINING.md](MAINTAINING.md) / [CHANGELOG.md](CHANGELOG.md) |

> 说明：1.1 的源码修改尚未提交（工作树）；本轮只更新文档。1.0 的完整实现/性能记录见 git tag `v1.0` 与本文附录；`docs/00–07`、ADR-009 为 1.0 时代历史。

## 2. 1.1 数据布局与算法（性能核心）

### 2.1 `AIndex`：无树编码 + 页局部缓存

- 值从 1.0 的 `group<<35 | armDir<<32 | memberIndex` 改为 **`(group << 32) | memberIndex`**（删除 `armDir` 位）；`memberIndex` 是格在 `gMembers[g]` 中的下标，支持 `O(1)` swap-remove。
- 16³ 页局部 dense `long[4096]` / 低密度稀疏条沿用 1.0：页内 A 达到 24 格提升为 dense（32 KiB/页），其余走稀疏表；邻居/标签查表在 dense 页为一次数组访问。
- `PageListener`：A 格增/删变更回调引擎将被触及页的页拓扑置 `UNBUILT`（**仅标脏，不立即重建**）；仅更新 `memberIndex`/`gid` 不改变 A 集，不失效页拓扑。
- `contribDense`：dense 页每格 `c(p)` 开放贡献缓存（0..6），供惰性 `isOpen`；`apply` 只在变更邻域 `invalidateContribAround`。
- 群成员表 `gMembers[]`（`LongList`）：合并小并大搬成员；分裂重标旧群存留格并重建成员表。

### 2.2 `PageTopology`（1.1 新增）：16³ 页内局部分量，惰性构建

- 文件 `starbeam-engine/.../PageTopology.java`；每页一个对象，`UNBUILT` 时对象为 null。
- 状态：`SINGLE`（`k=1`，**含部分/边缘页**与满页）、`MULTI`（2..8 分量）、`COMPLEX`（≥9 分量）；`compCount`：`SINGLE=1`、`MULTI=2..8`、`COMPLEX=0`。
- 字段：`labels: byte[4096]`（A 格 `0..k-1`，非 A `-1`；`COMPLEX` 为 null）、`cells: int[]`（按分量分组的页内局部索引 `x|z<<4|y<<8`）、`offsets: int[k+1]`、`sizes: int[k]`、`visitStamp/visitClass: int[k]`（洪水临时数组）；`aCount`。
- **标签与群无关**：局部标签只按页内 6 邻计算；分量的全局群由其中任一格的 AIndex 值读出。`COMPLEX` 页不保存标签/格列表，只保留状态与 A 数。
- **跨页邻接不存边表**：高级洪水扩展分量时从两页标签/格现算并即时去重；因此失效严格页局部（编辑页 P 不重标邻页 Q）。存档另存规范 `EDGE` 行用于完整自描述与加载校验。
- 常量：`SealEngine.TINY_GROUP_CELLS = 512`（默认；`Integer.getInteger("starbeam.engine.tinyGroupCells", 512)` 可 `-Dstarbeam.engine.tinyGroupCells=N` 覆盖；`|A_G| < 512` 跳过拓扑，群内逐格 BFS）；`MAX_MULTI_COMPONENTS = 8`（`k≥9` → `COMPLEX`）。**最终版本由 4096 降到 512**（`box10/net4/sphere9/box16/dumbbell/pipegrid` 现均走 advanced flood；仅 `<512` 群如 thinwall 27 仍逐格）。
- 低层洪水（`buildPageTopology`）：枚举页内 A → 页内 6 邻 BFS 标号、按分量收集 `cells`/`sizes`；数到 9 个分量即提前置 `COMPLEX`（丢弃 labels/cells）。单页 `O(a_page·6)`，`a_page≤4096`。只在被洪水/导出需要时构建（`ensureTopology`，计入 `pagesRebuilt`）。

### 2.3 A−：成员摘除 → 按需页拓扑 → 群内多源高级洪水（无树）

入口 `SealEngine.applyChanges`（同步）；A− 在 A+ 之前处理（混合批两阶段）：

1. 对被删格按旧 `memberIndex` 做 swap-remove（尾格回填 + 更新其 `memberIndex`），从 AIndex 删除（触发 PageListener 标脏）；按旧 `gid` 归组得到 `D_G`。
2. 对每个有被删格的旧群 `G` 运行高级洪水：
   - **种子** = 被删格 6 邻中在 `A_new` 且旧 `gid == G` 的存留格；每个种子一个独立 UF 类（`Flood.newClass`）。`nodeForCell`：`SINGLE`/`MULTI` 页 → 分量节点 `(page, localId)`；`COMPLEX` 页 → 单格叶节点 `LEAF_TAG|pos`；纯 tiny 页 → `NO_NODE`。
   - 多源 BFS（`Flood`）：访问干净分量时按 `cells[]` 整块遍历/入桶（`outCells`/`outClasses`），**搜索过程不逐格重写 AIndex**；分量边界格沿跨页面查邻格 → 邻页标签映射为节点；复杂页叶格逐格展开（`expandLeaf`）。
   - **早停**：UF 合并使 `classes <= 1` 即 `earlyStop`（所有种子连通 ⇒ 剩余 A 仍为一个群）；此时不重标，仅保留删格效果。`classes == 0`（无种子）按无存留处理；`classes == 1` 立即早停。
   - **真分裂**：队列穷尽且 `classes > 1` 时，按 UF 根把 `outCells` 分桶（`splitGroup`）；对旧群全部存留格重写 `gid`/`memberIndex`、重建各结果群成员表；一个结果群复用旧 `gid`，其余分配新 `gid`（计入 `bDirtyGroups`）。
   - **tiny 群**（`gSize < TINY_GROUP_CELLS`，默认 512）：`floodPlain` 做群内逐格多源 BFS（`fallbackFloods++`），同样精确分桶/重标；**绝不使用页级节点**。
3. 旧群被删空 → 删除群记录。
4. 防御：`applyChanges` 捕获运行时异常 → `fallbackUsed=true`、`fallbackReason`、`rebuildIndexFromMap()` 整批重建。

**测试断言与实测**：`SealEngineFloodTest.large200CubeRootShadowDeletionIsFastAndExact` 用 200³ 房间面中心 198 格影子列失封（13 个脏页）断言 `removedA=198, splits=0, floodRuns=1, pagesRebuilt=13, floodVisitedCells<400,000` 且 break <100 ms。最终快照 `bench/engine-tests.log`（13:42:37，`FloodTest` 14 个）：baseline 1,664.2 ms 冷、break **8.882 ms**、repair 0.822 ms、verify 2,108.9 ms；`V11Bench` 最终 7 次 shadow break 1.41–17.52 ms（中位 **2.68 ms**；稳态 4 次 1.41–3.60）、`floodVisitedCells=45,299`（见 §5.2）。

### 2.4 A+：新格连通块 + 邻接旧群并查集；不重建拓扑

`addA`：
1. 对 `ΔA+` 做新格连通块（新格间 6 邻接，含跨页；`plusSet`/页内邻接）。
2. 每个新格块查新格 6 邻中的旧 A 格（AIndex `infoGroup`），对涉及的旧群与新块做并查集 union（`contact union-find`）；无旧邻 → 新群（`createGroup`，`bDirtyGroups++`）。
3. 合并按小并大：被吸收群成员重写 `gid`/`memberIndex` 并搬入主群 `gMembers`；新格写 `(gid, memberIndex)`。
4. **只标脏页**：含新格的页由 PageListener 置 `UNBUILT`；**不重建页拓扑、不触发洪水**。tiny 判定按合并后 `gSize`；复杂/跳过页状态在下次按需重建时重新分类。
5. **纯 opening 快路径（最终快照）**：`purePassableBatch`（仅 passable toggle、无 barrier/无混合）用 line `min/max` 摘要做 O(1) escape 判定，只沿 toggle 的旧射线找失封旧 A，不再构造整墙 7.7M 候选集、不逐格 `isStarClosed`；整墙恢复 39,204 A → 68–104 ms。placement/混合批用 O(1) line 摘要做 `barrierAhead`、placement 射线跳过旧 A（整墙分裂 1.85–2.42 s → 0.60–0.83 s）。变量域 `neighbor()`（含 `map.contains`）替换所有静态 `offset`（19 处）。
6. 不读 B、不算 `B∩A`、不构造边界。

**混合批** = 同一同步 `apply` 内先全部 A−（分裂/洪水/重标）再全部 A+（新格/合并）；中间态不发布，最终划分 = 最终 A 的 6-连通分量（随机差分/`oraclePartition` 对拍）。

### 2.5 B：惰性精确、解耦（无 eager B、无引擎 PENDING）

- `applyChanges` 只在 `S_aff = toggles ∪ plus ∪ minus ∪ N6(...)` 上失效旧群 `openValid/openFlag` 并统计 `bDirtyGroups`（另含分裂新群、A+ 新群），对 toggles/plus/minus 周围 `invalidateContribAround` 失效 `c(p)`；**不扫描 B、不重算 `c`**。
- `isOpen(g)`：`openValid` 时 O(1) 返回 `openFlag`；否则遍历 `gMembers`，逐格 `getContrib(p)`（稀疏/未算则 `contribution(p)` 回填），任一 `c(p)>0` 立即 `true`（OPEN），全 0 → `false`（SEALED），并置 `openValid`。**始终精确、不陈旧**。
- `c(p)` = 6 邻中“域外开放真空”或“非 A 的 PASSABLE 邻格”的数量（`contribution` 对越界 `n<0` 计 1）；同一 B 格可被多个 A 邻格计数，仅用于零/非零判定。去重后的完整 B 由 `boundaryOf(g)`/存档/审计按需物化（`Boundary`；不参与判定路径）。
- `verdictCached(g)`：信息性钩子（是否有有效缓存；供自行建模 Pending/Current 的调用方，如 runtime/Paper）。
- 纯“加屏障、无新 A、群大小保持”的批次沿用 1.0 的 SEALED 缓存复用（`allBarrierToggles`）：旧 `openValid && !openFlag` 且 `gSize` 保持时恢复缓存。
- 1.0 实测参考（历史）：7.7M 群 `isOpen` 缓存命中 <0.01 ms、失效后首次约 20 ms。1.1 最终实测：拆壳后 `isOpen` 首调 **0.894 ms**、之后 **1 µs** 缓存（基线 0.054/0.003 ms）；`apply` 不扫 B、`bDirtyGroups=1`；`boundaryOf` 基线 269–270 ms、拆后 242–260 ms。
- **运行时 PENDING**：引擎无 `PENDING`/`Current`；`StarbeamRuntime` 沿用既有 `Pending(STALE_REVISION)` 等（accepted != applied / 非 RUNNING）。`TOPOLOGY_PENDING`/`BOUNDARY_PENDING` 仅为设计选项，**1.1 当前未新增**；默认结构落定后查询时惰性 `isOpen` 得精确 SEALED/OPEN。

### 2.6 群存档 v2（1.1；与 1.0 v1 不兼容）

- `GroupArchive.MAGIC = "#STARBEAM-GROUP-ARCHIVE v2"`、`ENGINE_VERSION = "1.1"`、`FORMAT_VERSION = 2`；`parse` 拒绝 v1（缺 v2 magic）。
- 文本布局：`#engine 1.1 format 1.1 topology pages16`、`#world ... origin/revision/epoch/policy/domain/island`；`GROUP <id> size <n> bsize <m>` + `A x y z` + 可选 `B x y z P|B type` + `END`；`PAGE <page> SINGLE|MULTI|COMPLEX|SKIPPED|DIRTY <aCount>`（`MULTI` 带 `k`、各分量大小与 `C <comp> <localIdx>...` 行）；`EDGE <pageA> <compA> <pageB> <compB>`（无向、`pageA<pageB`、仅干净 `SINGLE`/`MULTI` 分量；`COMPLEX`/`SKIPPED`/`DIRTY` 无节点无边）。`<page>` 为紧凑 AIndex 页索引；`<localIdx>` 为 12-bit 页内索引 `x|z<<4|y<<8`（不是页 A 列表下标）。
- **导出**（`exportArchive(types)`）：为所有含非 tiny 群 A 的页预热拓扑；整页全 tiny → `SKIPPED`；混居页预热并覆盖全部 A；`DIRTY` 仅表示拓扑未维护（正常导出不应出现）；`types != null` 时按群 `boundaryOf(g)` 物化 B 行。
- **加载**（`importArchive(ar)`，fail-closed）：临时 `AIndex` 装 A/群并校验；重建/校验 `SINGLE`/`MULTI`/`COMPLEX` 页拓扑（`COMPLEX` 重建后须确为 ≥9 分量；`SKIPPED` 校验全属 tiny 群；`DIRTY` → null）；`EDGE` 与由拓扑重建的边集**精确集合对拍**；可选 B 行校验（域内、非 A、分类与当前 StarMap 一致、类型非空、邻接该群；不要求覆盖完整边界）；全部通过后才原子替换 live 状态。加载后 `openValid` 保持 false，`isOpen` 按需重算。
- API：`GroupArchive.export(SealEngine[, BTypeLookup])`、`format`、`parse`、`loadInto(engine, ar)`、`verifyAgainst(engine, ar)`；`SealEngine.exportArchive(types)`/`importArchive(ar)`/`verifyArchiveAgainst(ar)`。
- 测试：`GroupArchiveTest` 4 项 + 原有 SBM v2 49 项；覆盖 round-trip、B 可选、EDGE 校验、v1 拒绝、`SKIPPED`/`DIRTY`/`COMPLEX` 等（详见测试源码）。
- v1→v2 离线迁移工具**未实现**（可选）；见 [docs/11](docs/11-v1.1-migration-and-plan.md) §4。

### 2.7 延迟/合并（插件层 `SyncCoalescer`）

- `StarbeamListener` 事件只把受影响 world 坐标 key 入 pending 集合（`SyncCoalescer`）；下一 tick flush 时**只对 quiescent 区域**（`RUNNING` 且 accepted==applied）读真实世界并与 StarMap 做 diff 提交；非 quiescent 区域保留 pending，同坐标新事件合并，**不对落后星图做 diff**（避免 ABA：先放后破时旧 map 仍为 air → diff 为空、旧 barrier 批随后应用）。
- 区域恢复 quiescent 后只读一次最终世界并提交一个 diff；同一 flush 中 quiescent 区域立即提交，不被其他区域积压拖延；无积压时同 1.0（下一 tick 提交）。
- `runtime.coalesce-window-ms`（默认 **250**）是软窗口/诊断界：超时只记一次告警并增加 `slowEpisodes`，不截断、不丢位置；pending 只在区域卸载（下次加载重扫）或终态失败时丢弃；`OVERLOADED`/未就绪拒绝的提交保留 pending 并在下一 tick 重试。
- **`FlushPolicy`（最终快照新增）**：延后 flush 不再在 `flush()` 内用 0-delay `runTask`（会在同一 tick 无限递归；13:06 jar 实机触发 `deferredTicks=52820` <1 s 与 Paper watchdog）；改为 `runTaskLater ≥1 tick`，退避 1→2→5→10 tick。13:24:37 实机复测 PASS，最终 jar run7 仍 PASS（`deferredTicks` 5→14→22→36，无 watchdog/递归）。`FlushPolicyTest` 7 项覆盖。
- 统计（`/starbeam runtime` 的 coalesce 行 + `SyncCoalescer.statsLine`）：`pending/peakPending/enqueued/duplicateEnqueues/flushes/coalescedSubmits/deferredTicks/rejectedAttempts/retriedKeys/discardedKeys/slowEpisodes/maxDeferMs/...`。
- 测试：`SyncCoalescerTest` 10 项（无丢失/无捏造、重试、同坐标合并、窗口告警一次、卸载丢弃、统计行）；`FlushPolicyTest` 7 项（退避/延迟调度）；`RuntimeQuiescenceContractTest` 2 项（积压可见性、先放后破不丢）；`ApiSurfaceTest` 2 项。

### 2.8 内存量级（【估计】；实测 heap-ish 见 §5.5 与 PERF.md）

- 每维护页：`labels` 4 KiB + `cells` 4 B/A（满页 16 KiB）+ offsets/sizes/visit 小数组；`COMPLEX` 不分配 labels/cells；`UNBUILT` 无对象。
- 200³ 壳（2,197 页、7.76M A）：标签约 8.8 MiB + 分量格列表约 31 MiB + 节点/偏移约 40 MiB 量级（估计）；1.0 dense AIndex 约 70 MiB 且另有树字段。
- 1.1 最终实测（PERF.md，`System.gc()` 后、仅数量级）：200³ 基线后 **179 MB**、shell128 50 MB、shell64 13 MB、archive_stress 26 MB、incremental64 25 MB、thinwall 8 MB、pipegrid 7 MB、manifold 6 MB、box32 5 MB、dumbbell 4 MB、box10/box16/net4/sphere9 3 MB；1.0 记录约 232 MB（GC 后）；口径不同，均非 footprint/对象大小测量。

## 3. 插件与 API（1.1 变更）

- **公共 API**：`GroupInfo(regionId,id,verdict,size)`（移除 `rootX/Y/Z`、`anchorX/Y/Z`）；Paper `SealQueryResult` 移除 root/anchor 坐标、新增 `int[] groupsTouching`（非 A 可通行格接触的群 id；A=空、PENDING/UNAVAILABLE=空）；`StarbeamApiImpl` 用 `firstCell`；`ApiSurfaceTest` 断言字段集合。
- **引擎运行时 `SealQueryResult.Current`**：`root`/`anchor` → `firstCell`（不透明代表格：群首成员位置，非 A/死群 -1）；`SealEngine.firstCellOf(g)`。
- **配置**：`runtime.coalesce-window-ms`（默认 250，0 关闭告警/指标）；`debug.auto-audit` 现在校验 1.1 群/页拓扑不变量；`-Dstarbeam.engine.tinyGroupCells=N` 可覆盖 `TINY_GROUP_CELLS`（默认 512）；其余配置沿用。
- **命令/提示**：`/starbeam status` 的 last batch 使用新 i18n key `cmd.status.last_batch_v11`（显示 toggles/A±/splits/merges/floodRuns/pagesRebuilt/bDirtyGroups/ms）；`/starbeam groups`/`at` 不再显示根/锚；`/starbeam runtime` 增加 coalesce 行；`/starbeam at` 显示 `firstCell`。`StarbeamListener` 经 `queueWorldSync` 走事件桥（含合并/重试）；`/starbeam selftest` 改用“群成员落在测试立方体内”判据（无根）。
- **测试**：`SyncCoalescerTest` 10、`FlushPolicyTest` 7、`RuntimeQuiescenceContractTest` 2、`ApiSurfaceTest` 2（paper 共 21）。
- **i18n**：`cmd.status.last_batch_v11` 等 1.1 key 加入三语文件；旧 data 目录的 1.0 `cmd.status.last_batch` 覆盖不会遮蔽新 key。

## 4. 验证

- **最终 clean build**：`mvn -o -q clean package`（约 13:46）exit 0；全仓 **135** tests 全绿 = core **9** + legacy-reference **12** + engine **93** + paper **21**；surefire 13:46，0 failures/errors（`starbeam-seal` 无测试）。
  - engine 93：`SealEngineBasicTest` 12、`SealEngineBoundaryTest` 5、`SealEngineFloodTest` **14**、`SealEngineRandomTest` 2、`VariableDomainTest` **4**（含 224×320×224 S1 回归）、`GroupArchiveTest` 4、`StarbeamRuntimeTest` 3、archive 49（roundtrip/layout/header-policy-corruption/frame-corruption/atomic-write/codec/optional-codec/variable-domain）。
  - paper 21：`SyncCoalescerTest` 10、`FlushPolicyTest` 7、`RuntimeQuiescenceContractTest` 2、`ApiSurfaceTest` 2。
  - legacy 21：core 9 + reference 12（旧三值/参考实现，未迁移，保留为历史）。
  - 说明：旧 `SealEngineR0Test` 已删除；`target/surefire-reports` 中更早的 `SealEngineR0Test`/`Engine11Probe` 报告属于陈旧产物，不计入 135。`SealEngineFloodTest` 覆盖 partial 单腔页跨脏页整块填充、多分量页局部节点跨页连通/区分不同群、真墙分裂后门洞合并、复杂页逐格退化且隔离其他群、tiny 群逐格兜底、混合批、惰性判定/SEALED 缓存、延迟拓扑重建、随机编辑/混合批 oracle、全页状态压力形状、200³ 壳 198 格影子列。`VariableDomainTest` 4 项含 224×320×224 回归（修复 13:24 构建的 AIOOBE）。
- **最终引擎探针**：[PERF.md](../benchmark-suite/results/v1.1/PERF.md)（2026-12-21；`perf.csv` **925 行、0 failures**、57.2 s；同快照 `bench/engine-tests.log` 13:42:37：**93 tests, 0 failures, 0 errors**）。探针内 94 个 `*_check` 行全部 `verifyOk=true`（82 个 oracle 对拍 + 12 个中间态 `oracle=skipped`，仍 verify+size）；94/94 组大小与期望一致；0 `CHECK_FAIL`；退出码 0（`wrote ..\perf.csv rows=925 failures=0`）。
- **实机 smoke**：[live-smoke/REPORT.md](../benchmark-suite/results/v1.1/live-smoke/REPORT.md)（Paper 1.20.1 / Jupiter，最终 jar 13:40:34 / `dist/Starbeam-1.1.jar`）。
  - **最终 jar run7**：`selftest` **PASS 8/8**（含 S1 open/cleanup；224×320×224 回归修复后）；`auditdeep` OK/MATCH；`runtime pause` + `notify`：`pending=1`, `deferredTicks` 5→14→22→36（backoff）、无 watchdog/无递归、只有一次 window 告警；resume 后 pending=0、`coalescedSubmits=1`、A=24 OPEN → 补回 27 SEALED、auditdeep MATCH；`build clear` A=0（8.4 ms）；`box10` DONE（baseline total 30.09 ms ≈ 1.0 的 31.34 ms；小形状 tick/预热主导）。
  - **较早 13:06 jar（同一 1.1 路线）**：SBBench（1.0 API 编译，二进制兼容）box5/box10/box16/net4/shell64/shell128/shell200 全部按预期判定；**shell200 在 2 GB 服务器 heap 下成功**（1.0 超时 UNAVAILABLE；baseline wait 22.9 s、整几何 66 s wall、clear 批 ≈38.8 s、工作集约 1.88 GB）；shell128 baseline total 5002 vs 9089 ms（−45%）、shell64 689 vs 848 ms（−19%）；大壳 toggle/batch wait 明显缩短；小形状与 1.0 持平（tick/预热噪声）。archive v2 save/check/load + auditdeep、SBM v2 save/verify/info PASS（`#STARBEAM-GROUP-ARCHIVE v2`、`#engine 1.1`）。
  - **两个实机发现并修复的 bug**：① 13:06 jar：pause+notify retry 在 `flush()` 内 0-delay `runTask` → 同 tick 无限递归（`deferredTicks=52820` <1 s）→ Paper watchdog；13:24:37 修复（`FlushPolicy` + `runTaskLater ≥1 tick`，退避 1→2→5→10）并实机 PASS。② 13:24:37 jar：`TINY_GROUP_CELLS=512` 下 variable-domain `BinaryStarMap.offset` 越界（`Index 4010 out of bounds for length 3920`，selftest `s1-open`/clear）；最终 13:40:34 修复（19 处换 `neighbor()` + `map.contains`；新增 224×320×224 回归），run7 S1/cleanup PASS、`build clear` 无 AIOOBE。
  - **未验证/限制**：shell200 未在最终 jar 重跑；archive 冷重启未测（`archiveload` 进程内）；live 中无 v1 档可测拒绝；`topo[built=0]` 在小群 live 状态出现（auditdeep 确认正确，未深究）；SBBench CSV `clear` 行硬编码 0（真实 ≈38.8 s）；单次/单配置、tick 墙钟不与探针混用；Paper 224×320×224 S1 回归由测试覆盖，不在引擎探针计数内。
- **尚未完成**：当前 1.0 的 Jupiter 玻璃房/按岛/接管/多语言等常规流程**未在最终 1.1 jar 全量复跑**；1.0 实机记录见 [GLASS_HOUSE_AUDIT.md](GLASS_HOUSE_AUDIT.md) 与附录（历史）。v1→v2 离线迁移工具未实现；`TOPOLOGY_PENDING`/`BOUNDARY_PENDING` 未启用。
- **文档**：1.1 新增 [docs/10](docs/10-v1.1-architecture.md)、[ADR-010](docs/adr/ADR-010-tree-free-flood-v1.1.md)、[docs/11](docs/11-v1.1-migration-and-plan.md)；本文件、README/README.en、GUIDE、MAINTAINING、CHANGELOG、SHAPE_BENCH、benchmarks/README 与 1.0 历史 docs/ADR 已加 1.1 状态/指针；相对链接检查见交付记录。

## 5. 性能（1.1 最终实测）

> **最终引擎实测**：[PERF.md](../benchmark-suite/results/v1.1/PERF.md)（2026-12-21；最终源码 `SealEngine.java` SHA256 `8234971C37DD6EC333AA3520C4401F1383AB641ABFA120F38A805A1A6E17E1F7`，mtime 13:32:20；`V11Bench`；`perf.csv` **925 行、0 failures**、57.2 s；13:40:29 写完；Windows 11 / 16 逻辑 CPU / Java 21.0.4 / `-Xmx3G -XX:+UseSerialGC`；200³ 壳在 1024³ 域 base 0，**不是** 1.0 EngineBench 的居中摆放）。  
> **实机 smoke**：[live-smoke/REPORT.md](../benchmark-suite/results/v1.1/live-smoke/REPORT.md)（Paper 1.20.1 / Jupiter；最终 jar 13:40:34）。  
> **口径**：PERF.md 是单次全量运行、共享机器、每 op n=1–7；1.0 参考来自不同时间/探针/域摆放，**不是同条件 A/B**；`verify`/`oracle`/`boundaryOf` 是诊断，不在编辑时间窗口内。完整表、逐次值、计数器、方法与局限见 PERF.md §1–§9。上一版 8A7B（13:03）的旧数字（4096 阈值、7.41 ms、整墙恢复 6.4–6.8 s 等）已被本快照取代。

### 5.1 最终快照相对上一版（8A7B）的引擎变化

1. `TINY_GROUP_CELLS` 默认 **4096 → 512**（`-Dstarbeam.engine.tinyGroupCells=N` 可覆盖）：box10/net4/sphere9/box16/dumbbell/pipegrid 等 ≥512 群改走页拓扑/advanced flood；仅 <512 群（thinwall 27 等）仍 `floodPlain`。**4k 阈值悬崖消失**。
2. A+ **纯 opening 批**新增 `purePassableBatch` fast path：用 line min/max 摘要做 O(1) escape 判定，只沿 toggle 旧射线找失封旧 A，不再为整墙恢复构造 7.7M 候选集、不再逐格 `isStarClosed`；整墙恢复 6.4–6.8 s → **68–104 ms**。
3. placement/混合批的候选射线用 O(1) line 摘要做 `barrierAhead`、placement 射线跳过旧 A；整墙分裂 1.85–2.42 s → **0.60–0.83 s**。
4. 变量域修复：`BinaryStarMap` 的邻接偏移改为带 `map.contains` 的 `neighbor()`（全部 19 处替换静态 1024 有界的 `offset`）；修复 13:24 构建在 224×320×224 SelfTest/S1 的 `ArrayIndexOutOfBoundsException`（4010/3920）；`VariableDomainTest` 4 项（含 224×320×224 回归），`SealEngineFloodTest` 14 项。
5. 多处 O(A) 查询/重建常数下降：shell128 基线 355–467 → 123–151 ms（上一版回退候选消失）；`boundaryOf` 200³ 293–330 → 269–270 ms、拆后 1.04 s → 0.24–0.26 s；`verify`/oracle 也更快。

### 5.2 200³ 壳（A=7,762,392；1 群；1024³ 域 base 0）

| 操作 | 1.0 参考（ms） | 1.1 最终实测（ms） | 关键计数 / 判读 |
|---|---:|---|---|
| 基线 `rebuildIndexFromMap` | 747–922（EngineBench 858） | **598.5 / 707.7**（中位 653.1；同 run 另有 597.6 warmup、517.3 独立构建；n=2 measured） | 仍快约 1.1–1.8×，但本次波动大（517–708）；建议干净进程复测；heap-ish 179 MB；topoBuilt=0 |
| 面心 198 格影子列失封 | 136–167 | **1.41–3.60**（稳态 4 次；全部 7 次中位 2.68，范围 1.41–17.52；fresh 6.02/17.52） | `removedA=198, splits=0, floodRuns=1, visCells=45,299, visPages=13, bulkComponents=12, bulkPages=12, pagesRebuilt=13`；**约 50–62× 低（中位）**；不再整群 7.76M 重连 |
| 影子列补回 A+198 | 0.2–0.96 | 0.304–1.987（中位 0.577；n=7） | `addedA=198, merges=1, floodRuns=0, pagesRebuilt=0`；A+ 不 flood、不重建页；与 1.0 相当 |
| 单格内部 A−1 | 0.43–0.51 | 0.120–0.324（中位 0.199；n=3） | `removedA=1, splits=0, visPages=1, pagesRebuilt=1`；约 2.2–2.6× 快 |
| 单格内部 A+1 | 0.21–0.60 | 0.020–0.080（中位 0.030；n=3） | `addedA=1, merges=1, floodRuns=0`；7–20× 快 |
| 256 顶面壳格批删除 | 152–155 | **20.50–35.53**（中位 28.0；n=2） | `removedA=50,688, splits=0, visCells=56,085, visPages=52, bulk=26, pagesRebuilt=52`；4.3–7.6× 快 |
| 256 顶面格批恢复 | 20–24 | 20.10–22.89（中位 21.49；n=2） | `addedA=50,688, merges=1, floodRuns=0, pagesRebuilt=0`；持平 |
| 真分裂：整墙 39,204 barrier 一次批 | 未实测 | **596.36 / 826.97**（中位 711.66；warmup 780.42；n=2） | `removedA=39,204, splits=1, groups=2`（3,841,992 / 3,881,196）；`visCells=7,723,188, visPages=2,197, bulkComponents=2,366, bulkPages=2,028, pagesRebuilt=169`；约 0.09 µs/幸存 A；约 1.3–1.8× 诊断重建（460 ms） |
| 真分裂：关门 1 格（同一 7.72M 群） | 未实测 | 215.92 / 264.19（中位 240.06；warmup 222.19；n=2） | `removedA=1, splits=1, visCells=7,723,188, visPages=2,197, bulk=2,366, bulkPages=2,028`；纯全群 flood+重标；约 0.031 µs/A |
| 门开：1 格 A+ 桥接两巨群 | 未实测 | 33.67 / 60.15（中位 46.91；n=2） | `addedA=1, merges=2, groups=1`；搬 ~3.9M 成员 + 重索引 |
| 整墙恢复：A+39,204 合并两巨群 | 未实测 | **68.04 / 103.86**（中位 85.95；warmup 122.82；n=2） | `addedA=39,204, merges=2, floodRuns=0, pagesRebuilt=0`；**上一版 6.4–6.8 s → 约 60–100× 更低**；纯 opening 快路径；不是 merge/flood 主导 |
| `boundaryOf` 完整 B | 608–612 | 基线 269.4 / 269.9；拆后 260.2 / 242.2 | 约 2.3–2.5× 快；按需诊断；不在编辑/判定路径 |
| `isOpen` 首调 / 缓存 | 未单列 | 基线 0.054 / 0.003；拆后 0.894 / 0.001 | `apply` 不扫 B；拆后一次性懒判定 |
| 操作后 heap（`System.gc()` 后，仅数量级） | 约 232 MB | **179 MB** | 含 AIndex+成员+页拓扑；非 footprint |

- **真分裂/门/整墙恢复拆解**：整墙分裂 ≈ 0.092 µs/幸存 A（含 flood + 重建 + 39k placement 候选）；关门单格 ≈ 0.031 µs/A（纯 flood+重标）；墙恢复 ≈ 0.011 µs/全群 A（≈0.19× 一次重建）；门开合并 ≈ 0.007–0.012 µs/被搬 A。整墙分裂 − 关门 ≈ 0.38–0.56 s 是 placement 候选/星闭包/批处理；墙恢复 − 门开 ≈ 0.03–0.07 s，A+ fast path 已生效。**真分裂的 O(|G|) 重标/flood 与 placement 候选扫描是 200³ 仅剩的大项**。
- **为什么影子列快了 ~50–62×**：1.0 的 136–167 ms 是 `tryFastReconnect`（R0→detach→选根→整群 7.76M 重定向）；1.1 只在 13 个受影响页做页拓扑/整分量入桶（`floodVisitedCells=45,299`，占 A 的 0.58%；12 个单空腔页 bulk、early-stop），`splits=0, fallback=0`。

### 5.3 shell64 / shell128（同一套协议）

| shape | A（分裂后） | 基线（ms） | 影子删除中位（ms） | 真分裂整墙（ms） | 关门单格真分裂（ms） | 墙恢复 A+（ms） | 门开合并（ms） |
|---|---:|---:|---:|---:|---:|---:|---:|
| shell64 | 234,484 | 10.8–12.6（1.0 64.1） | **0.469**（1.0 6.23；约 13× 低） | 24.99 | 5.75 | 2.75 | 0.891 |
| shell128 | 1,984,500 | 123–151（1.0 168.1；快 1.1–1.3×） | **0.642**（1.0 38.27；约 60× 低） | 131.56 | 54.12 | 18.50 | 7.202 |
| shell200 | 7,723,188 | 517–708（中位 653） | 2.68 | 711.66 | 240.06 | 85.95 | 46.91 |

- 上一版 **shell128 基线回退候选已消失**（本次 123–151 ms vs 1.0 参考 168.1 ms）；shell64 快 5–6×；整墙分裂 ≈ 0.07–0.11 µs/幸存 A，关门单格 ≈ 0.025–0.031 µs/A，墙恢复 ≈ 0.009–0.012 µs/全群 A。

### 5.4 阈值、复杂页、混合批与 A+ 增量

- **TINY=512**：box16 影子 0.043–0.145 ms、A−1 0.033–0.061 ms（原 4.41–8.04 / 4.89–6.23）；box10 影子 0.021–0.184 / A−1 0.020–0.040；net4 A−1 0.026–0.112；sphere9 A−1 0.61–0.89（本次全量；E651 子集 0.08–0.17，波动见 §9）；dumbbell 插回 plug 0.104–0.345 ms 且 `fallback=0, vis=1,784, bulk=4, topo 3/2/1/0`（走 2 分量 MULTI 页分量图）；pipegrid A−1 0.086–0.938 ms、`vis=4, complexPages=1, topo 1/0/0/1`，整 3×3 截面切断 **1.303 ms**、`complexPages=4, topo 4/0/0/4`；thinwall 27 仍 tiny fallback（0.06–0.31 ms 量级）。
- **复杂页**：manifold（A=85,968，1 群，64 页 = 16 单空腔 + 48 COMPLEX）基线 5.3–6.7 ms；复杂页内 A−1 0.05–0.31 ms（`vis=4` 早停）；整 3×3 截面切断 **15.6–31.3 ms**（`vis=85,959, visPages=64, bulk=16, bulkPages=16, complexPages=48, topo 64/16/0/48`）；恢复 0.11–0.82 ms。`archive_stress`：MULTI 0.11–0.32 ms（`vis=3,148` 首次 / `2,119` 后续、`bulk=2`、4 页）、COMPLEX 0.02–0.31 ms（`vis=6`）、混合批 2.69 ms（`removedA=16, addedA=1, groups=12, fallback=1`）；全部 oracle 一致。
- **A+ 快路径/增量**：所有 A+ 批（修壳、256 批恢复、门开、整墙恢复、增量建房）均 `floodRuns=0, pagesRebuilt=0, splits=0`。增量建房（每批 64 barrier）：32³ 103 批 p50 **0.456** / p95 **1.426 ms**（合计 65.4 ms）；64³ 373 批 p50 **0.484** / p95 **2.769 ms**（合计 330.1 ms；原 134.6/744.1）；A+ 后页保持未构建（`topoBuilt=0, dirty=0`），首次拆壳才按需建页。

### 5.5 B 延迟

- `applyChanges` 不扫 B；拆壳后 `bDirtyGroups=1`，首次 `isOpen` **0.894 ms**（之后 1 µs 缓存）；基线 `isOpen` 0.054 ms 冷 / 0.003 ms 缓存。
- `boundaryOf` 基线 269–270 ms、拆后 242–260 ms（1.0 608–612 → 约 2.3–2.5× 快；上一版 1.04 s 首调尖刺消失）；仍比一次影子拆壳慢约 90–100× → 懒 B 收益明确；只作按需诊断，不在编辑/判定路径。
- heap-ish（`System.gc()` 后，仅量级）：200³ 179 MB、shell128 50 MB、shell64 13 MB、archive_stress 26 MB、incremental64 25 MB、thinwall 8 MB、pipegrid 7 MB、manifold 6 MB、box32 5 MB、dumbbell 4 MB、box10/box16/net4/sphere9 3 MB；不是 JVM footprint/对象大小测量。

### 5.6 观察到的瓶颈与优化建议（PERF.md §8，未改源码）

1. **【剩余最大项】真分裂 / placement 批**：整墙 596–827 ms（中位 712 ms；`splits=1`, `vis=7.72M`, `bulk=2,366`, `rebuilt=169`）；关门单格 216–264 ms（纯 flood+重标）。两者差 ~0.38–0.56 s 来自 39,204 个 placement toggle 的候选/星闭包/批处理；整墙分裂 ≈ 1.3–1.8× 诊断重建（460 ms）。建议：placement 候选也按 line 区间合并（把 `O(K×ray)` 降为 `O(#affected lines)`）；整群大分裂的单空腔页整页批量追加/写 dense AIndex、MULTI 页两次局部 BFS，目标把 0.22–0.26 s 降到约 0.12–0.18 s（估计，需实测）。
2. **A+ 路径**：已不是热点（整墙恢复 68–104 ms；256 批恢复 20–23 ms 与 1.0 持平；1 格门 34–60 ms）。可选小改进：增量建房比直接 rebuild 慢 ~26×（330 vs 12 ms @64³），若实时建房是主场景可增大插件合并批大小或按面顺序放置。
3. **TINY=512**：4k 悬崖已消；仅 <512 群走 `floodPlain`（thinwall 27：0.06–0.31 ms）；box8（512→511）未在 probe 中，预计 ~0.1–0.3 ms，未见风险；无证据显示 512 以下构成瓶颈。
4. **基线构建**：200³ 本次 517–708 ms（中位 653；上一版 466–469；1.0 参考 747–922）——仍快于 1.0 但波动大，建议干净进程单独复测，并检查变量域修复引入的 `neighbor()` 边界检查热循环开销是否可只在跨页时走慢路径；其余形状基线稳定改善（shell64 10.8–12.6、shell128 123–151、box16 0.217–0.306 等）。
5. **`boundaryOf`/B**：0.24–0.27 s（2.3–2.5× 快），仍是 O(A)+`LongSet`；只建议按需/缓存/复用 scratch；`isOpen` 0.894 ms 可接受。
6. **已确认不需要担心**：A+ 页拓扑不重建；影子拆壳不再 O(|G|)（2.68 ms）；false split 为 0（200³/shell64/128/box32/box10/box16 `splits=0, groups=1`）；复杂/MULTI/COMPLEX 路径正确（pipegrid/manifold/archive_stress/dumbbell）；B 延迟只标 1 个 dirty 群。

### 5.7 实机 smoke（[REPORT.md](../benchmark-suite/results/v1.1/live-smoke/REPORT.md)，Paper 1.20.1）

- **最终 jar（13:40:34 构建，379,063 B，SHA256 `846359A1…B929`）**：`selftest` **PASS 8/8**（含 S1 open/cleanup；224×320×224 回归修复后）；`auditdeep` OK/MATCH；`runtime pause` + `notify`：`pending=1`、`deferredTicks` 5→14→22→36（backoff）、只有一次 coalescing window 告警、无 watchdog/无递归，resume 后 pending=0、`coalescedSubmits=1`、A=24 OPEN → 补回 27 SEALED、auditdeep MATCH；`build clear` A=0（8.4 ms）；`box10` DONE（baseline total 30.09 ms，与 1.0 的 31.34 ms 同量级；小形状 tick/预热主导，不作提速声明）。**shell200 未在最终 jar 重跑**。
- **较早 13:06 jar（同一 1.1 路线）**：SBBench（1.0 API 编译，二进制兼容）：box5/box10/box16/net4/shell64/shell128/shell200 全部按预期判定；**shell200 在 2 GB 服务器 heap 下成功**（1.0 超时 UNAVAILABLE）：baseline wait 22.9 s、整几何 66 s wall、clear 批约 38.8 s、工作集约 1.88 GB；shell128 baseline total 5002 vs 9089 ms（−45%）、shell64 689 vs 848 ms（−19%）；大壳 toggle wait 明显缩短（shell128 15 ms vs 66 ms）；小形状与 1.0 持平（tick 调度/预热主导）。archive v2 save/check/load + auditdeep，SBM v2 save/verify/info PASS（`#STARBEAM-GROUP-ARCHIVE v2`；`#engine 1.1`）。
- **两个已修 bug（实机发现/回归）**：① 13:06 jar：pause+notify 的 retry 在 `flush()` 内用 0-delay `runTask` → 同 tick 无限递归（`deferredTicks=52820` <1 s）→ Paper watchdog；13:24:37 修复（`FlushPolicy` + `runTaskLater ≥1 tick`，退避 1→2→5→10）并实机复测 PASS。② 13:24:37 jar：`TINY_GROUP_CELLS=512` 下 variable-domain `BinaryStarMap.offset` 越界（`Index 4010 out of bounds for length 3920`，selftest `s1-open`/clear 触发）→ 最终 13:40:34 修复（19 处换 `neighbor` + `map.contains`；新增 224×320×224 回归），run7 selftest S1/cleanup PASS、`build clear` 无 AIOOBE。
- **未验证/限制**：shell200 未在最终 jar 重跑；archive 冷重启未测（`archiveload` 为进程内）；live 中没有 v1 存档可测拒绝；`topo[built=0]` 在 live 小群状态出现（正确性由 auditdeep 确认，未深究）；SBBench 的 CSV `clear` 行硬编码 0（真实 clear ≈38.8 s）；只测单次/单配置；Paper 224×320×224 的 S1 回归由测试覆盖（`VariableDomainTest`），不在引擎 probe 计数内。

### 5.8 与 1.0 历史数字的关系

- 1.0 历史实测（详见附录、[SHAPE_BENCH.md](SHAPE_BENCH.md)、[GLASS_HOUSE_AUDIT.md](GLASS_HOUSE_AUDIT.md)，均为 1.0 历史）：200³ 壳 baseline 0.79–0.94 s（EngineBench 821/858 ms）；面破壳 0.35 s 首轮 / 0.16–0.17 s 热态；内部/角单格 ~0.2–0.55 ms；SEALED 查询缓存命中 <0.01 ms、失效后首次 ~20 ms；堆 ~233–241 MB；ShapeBench 41.5 s / 9.8 万编辑 / `fallback=0`；Jupiter 玻璃房放置 engine p50 0.067 / p95 0.306 ms、全部迁移批次 p50 0.085 / p95 0.372 ms。
- PERF.md 的 1.0 参考来自 2026-12-20 的 `EngineBench 200`、kernel 与 root-cover 探针；1.1 的 200³ 在 base 0、shell64/128 在紧凑域，**不是同条件 A/B**，倍数只作量级参考。实机 shell64/128/200 的 1.0 对比来自 `live-smoke` 的 SBBench 同服务器 1.0/1.1 运行，但仍为单次、tick 墙钟口径。

## 6. 技术边界与后续

- **语义/正确性基线**：A = 星封 PASSABLE；群 = A 的 6-连通分量；SEALED/OPEN 由整组 B 判据；`UNKNOWN` 不存在；`PENDING` 只是生命周期（运行时层）。1.1 只替换 A/群的维护结构，不改这些语义。
- **1.1 的边界**：复杂页 ≥9 逐页退化；tiny 群（默认 `<512`）逐格；页拓扑内存随非 complex 页 A 数增长；`EDGE` 仅存档/校验，运行时不存边表；群 id 不保证跨 revision 稳定（Q-11）；变量域 `neighbor()` 带 `map.contains`（224×320×224 回归已覆盖）。
- **剩余性能热点（PERF.md §8，最终 8234971C 快照）**：**真分裂/placement 批**——整墙 0.60–0.83 s（中位 0.71 s；其中约 0.38–0.56 s 是 39,204 个 placement toggle 的候选/星闭包扫描）、关门单格 0.22–0.26 s（纯全群 flood+重标 O(|G|)）；200³ 基线本次波动 517–708 ms（建议干净进程复测）；batch256 repair 约 21 ms；`boundaryOf` 按需 0.24–0.27 s；`isOpen` 首调 0.894 ms；**A+ 整墙恢复 68–104 ms、tiny 阈值悬崖、shell128 回退已解决**，不再是热点。建议见 §5.6。
- **未决/待办**：运行时是否新增 `TOPOLOGY_PENDING`/`BOUNDARY_PENDING` 与插件 pending 可见性（未启用）；`TINY_GROUP_CELLS=512` 已由最终实测采用，`span`/滞回与 `box8`(512→511) 边界待补测；9–16 阈值可调未开；单源对照是否保留；v1→v2 离线迁移工具未实现；legacy 模块（`starbeam-core`/`starbeam-seal`/`starbeam-reference`）去留；Jupiter 常规 1.0 流程（玻璃房/按岛/接管/i18n）未在最终 1.1 jar 全量复跑；**shell200 未在最终 jar 重跑、archive 冷重启未测、live 中无 v1 档可测拒绝**；`v1.1` tag/commit 已更新到第二轮最终提交（`dist/Starbeam-1.1.jar`、SHA256、pom/plugin 已就绪）；`PERF.md` 是单次全量运行、共享机器、与 1.0 非同条件 A/B，后续修改引擎需重跑。
- 更多架构/证明/测试计划见 [docs/10](docs/10-v1.1-architecture.md) §12–§15 与 [docs/11](docs/11-v1.1-migration-and-plan.md) §6。

## 附录：1.0 实现记录（历史，已由 1.1 取代）

> 1.0（tag `v1.0`，2026-12-20）采用 **A 树**：每 A 格 `armDir`、每群一根指向 B 锚点、父子树、树切候选 + `B∩A` 接触合并 + 逐边翻转 reroot；`A_set`/`A_tree` 双视图；R0 多源 BFS 为兜底。1.1 已全部删除（见 [ADR-010](docs/adr/ADR-010-tree-free-flood-v1.1.md) 与 [docs/10](docs/10-v1.1-architecture.md)）；完整描述见 git tag `v1.0` 的 `IMPLEMENTATION.md` 与 `docs/adr/ADR-009-tree-driven-split.md`。

- **1.0 数据布局**：`AIndex` 值 `group<<35 | armDir<<32 | memberIndex`；16³ 页局部 dense/稀疏；`contribDense` 缓存 `c(p)`；`openValid/openFlag`；群成员 `LongList`。
- **1.0 树维护**：删格触发子节点被切 → 树切候选 → 整组 `B∩A` 接触合并 + reroot；批量用页内 DFS / 并行整树重建 / `tryFastReconnect`（大群 ≥100,000 A 才走）；根被删时重建整棵树。假分裂与根锚维护是 1.1 要移除的开销。
- **1.0 群存档 v1**：`#STARBEAM-GROUP-ARCHIVE v1`，A 项 `(坐标, armDir)` + 根/锚 + B `(坐标, 类型)` + `GROUP ...` 文本；**1.1 不兼容**，不再读取。
- **1.0 实测**：200³ 壳 baseline ~0.79–0.94 s、面破壳热态 ~160–170 ms、内部单格 ~0.43–0.55 ms、堆 ~233–241 MB；ShapeBench 41.5 s / 9.8 万编辑 / `fallback=0`；Jupiter 玻璃房放置 engine p50 0.067 ms、p95 0.306 ms；审计 2,227/2,227 在 A、幽灵空气 0、16 格 OPEN A。这些数字是 1.1 的对比 baseline，不是 1.1 结果。
- **1.0 多区域/接管/可视化/i18n**：可变 X/Y/Z 星图、按岛星图与布局校验、`preload-owners`、`barrier-list`、同类替换零更新、`BlockStateOracle` 接管、`/starbeam glass` 审计、`/starbeam viz` 粒子、三语 i18n、`PlacementPerfTracker`；均保留到 1.1（API 字段按 §3 更新）。

---

## 版本记录（入口）

- **1.1**（2026-12-21）：无树页拓扑/多源高级洪水、A+ 并查集合并 + 纯 opening 快路径、两阶段 apply、B 惰性精确、页拓扑 v2 群存档、`SyncCoalescer` + `FlushPolicy`、API root/anchor 移除；`TINY_GROUP_CELLS` 默认 512；测试 **135**（engine 93 + paper 21 + legacy 21；clean build `mvn -o -q clean package` 通过）；最终实测 [PERF.md](../benchmark-suite/results/v1.1/PERF.md)（200³ 影子列失封 2.68 ms vs 1.0 136–167；真墙分裂 0.60–0.83 s；整墙恢复 86 ms；925 行/0 failures；94 checks verifyOk）与实机 [REPORT.md](../benchmark-suite/results/v1.1/live-smoke/REPORT.md)（最终 jar selftest 8/8、pause+notify 无 watchdog、shell200 2GB 成功）；发布产物 `dist/Starbeam-1.1.jar` 379,063 B（SHA256 `846359A1…B929`）；`v1.1` tag/commit 已更新到第二轮最终提交。变更摘要 [CHANGELOG.md](CHANGELOG.md)。
- **1.0**（2026-12-20）：首个生产版本（树实现、多区域、接管、审计、i18n）；详情见 [CHANGELOG.md](CHANGELOG.md) 与 git tag `v1.0`。
- 早期三值参考实现保留在 `starbeam-core`/`starbeam-seal`/`starbeam-reference`（legacy 21 测试）。
