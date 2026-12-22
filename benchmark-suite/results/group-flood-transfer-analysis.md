# 模组洪水算法平移到“群内 A 洪泛”的可行性与理论验证

> 2026-12-21 · 理论分析 + 现有实测；不改代码。关联：[`HYPOTHESES.md`](HYPOTHESES.md) H2、[`boundary-bset-analysis.md`](boundary-bset-analysis.md)、[`root-deletion-analysis/ANALYSIS.md`](root-deletion-analysis/ANALYSIS.md)、`SealEngine.java` R0 段（L3013–3254）、`IMPLEMENTATION.md` §2.2。

## 0. 一句话

**能平移，而且概念上已经有对应物：`R0` 就是“预算=群体积、群内 A 上的多源 BFS/连通性证书”。**  
当前 R0 作为兜底/早停已经验证了“局部连通时很便宜”（`fastR0` 0.01–0.03 ms @7.76M；面破壳 1–4 ms），但它的实现仍是 `LongLongMap owner + LongList queue`（哈希），**全群真分裂的完整遍历没有优化/没有实测**；若把它换成页内 dense 数组 + visited 位图 + 预分配队列（H2），理论上可以做到 **10–100 ns/A**、7.76M 全洪泛约 **80–800 ms**、早停 0.01–4 ms，**远快于模组每空气 0.45–9.3 µs/A**；全群最坏则与现在树重连（136–167 ms）同量级或略慢，但无 root/armDir/reroot 维护，且早停场景可省 1–4 个数量级。

## 1. 模组洪水与本插件“群”的对应关系

| 物件 | 模组（GC5/Northstar/AdAstra/beyond） | 本插件群内洪水 |
|---|---|---|
| 遍历节点 | 可通行（空气）格 | **A 格**（已由星封判定的 PASSABLE） |
| 邻接 | 6 邻接 | 6 邻接 |
| 起点 | vent/sealer/source | 被删 D 的幸存 A 邻居（多源）；或任一 A |
| 预算/上限 | cap（1024/4096/6000/2048，raised 后 8M） | **|G|**（或幸存 `|G|−|D|`） |
| 早停 | 达到 cap 或碰到外部/非封闭即 leak | **所有种子连通即停**（`comps==1`）；或访问数 == 幸存数 |
| 输出 | 密封/泄漏（是否到达外部） | **连通/分裂 + 分量**（不判断是否漏气） |
| 判定 | 是否碰到 boundary PASSABLE | 仍需另算 `isOpen`/c（边界 PASSABLE 计数）；**群内洪泛不判密封** |

**可直接平移的**：BFS/DFS 遍历器、访问标记、队列、预算、早停（种子连通/达到预算）、分量收集、每访问 6 邻接检查。  
**不能直接平移的**：模组的 flood 同时负责“是否到外部”的判定；群内洪泛只回答“这组 A 是否还连通/分成哪些分量”。SEALED/OPEN 仍靠 `contribution(p)`/`openFlag`/`c` 缓存（或 B 位图统计）；因此是**把模组的遍历核用于树重连/分裂的替代**，不是完整替代插件判定。

## 2. 当前插件已有 R0：就是群内洪水

`SealEngine.r0ConnectivityOnly`（L3163–3231）/`r0AfterRemoval`（L3041–3160）：
- 从 D 的 6 邻域收集幸存 A 邻居 → 种子；`LongLongMap owner` 把每个访问过的 A 记到种子标签；`LongList queue` FIFO BFS；
- 每访问一个 A，检查 6 邻接中 `groupOf(w)==g` 的 A；新访问入队/`owner.put`；同 owner 则并查集合并种子类；
- `while (qi < queue.size() && comps > 1)`：**种子全部连通就早停**（`earlyStop`）；
- 若 `comps==1`：连通；`r0AfterRemoval` 直接用旧成员表（`reuseMembers`）作为同群成员；否则按 owner root 收集 components；
- `shouldUseExactRemoval` 后：`tryFastReconnect` 先 `r0ConnectivityOnly`；连通 → 换根/整群重定向；不连通 → `exactSplitGroup` 用 `r0AfterRemoval` 分量重建群。

**所以“群内 flood、预算=|G|、连续性探测”不是新概念，是现有 R0；当前树方案仍保留它作为兜底/证书。**  
**真正可以改的是**：
1. 在“删除但连通/无分裂”时，不再做 `tryFastReconnect` 的整群 armDir/root 重定向；R0 证书（早停）通过就直接保留群（无树），即前一问的“无分裂假设/证书”路线。
2. 把 R0 的数据结构从 `LongLongMap`+`LongList` 换成页内 dense + visited 位图 + 数组队列，提高每 A 吞吐。
3. 不需要 `A_tree`/armDir/root/锚/reroot；群只存成员表（或位图）；合并靠 A-A 接触；分裂由 R0 分量得到。

## 3. 与模组的“单空气性能”对比（现有数据）

完整通过/每 A（不乘频率）：

| 实现 | shell64（238,328 A） | shell128（2,000,376 A） | shell200（7,762,392 A） | 每 A（shell200） |
|---|---:|---:|---:|---:|
| GC5（minimal 单次） | 105.0 ms | 4,015.7 ms | 35,623.9 ms | **4.6 µs/A**（raised 71.4s → 9.2µs/A） |
| AdAstra | 96.2 ms | 2,451.6 ms | 20,829.3 ms | **2.7 µs/A**（raised 45.9s → 5.9） |
| beyond | 87.9 ms | 3,293.5 ms | 29,371.4 ms | **3.8 µs/A**（raised 72.5s → 9.3） |
| Northstar（一整轮） | 89.2 ms | 741.6 ms | 3,458.9 ms | **0.45 µs/A**（raised 7.67s → 0.99） |
| Starbeam R0 早停（root-only D=1） | 0.01–0.60 ms* | 0.01–0.02 ms | **0.01–0.03 ms** | 早停只访问局部，非全群 |
| Starbeam R0 早停（面破壳 D=198，文档） | — | — | **1–4 ms** | 早停，非全群 |
| Starbeam fast reconnect（含整群 orient） | 4.8–21 ms 热* | 31.8–33.5 ms | 137–142 ms | **17–18 ns/A** |
| Starbeam 全量 `boundaryOf`（B，非洪泛） | 20–31 ms | 167 ms | 608–612 ms | 78–79 ns/A |

\* shell64 首轮冷/JIT 波动大；R0 早停的测量来自 `RootCoverProbe`（root-only）、`IMPLEMENTATION.md`（面破壳 1–4ms）。

**结论**：
- **模组每空气 0.45–9.3 µs/A**（即使最便宜的 Northstar 也是 0.45µs/A）；这是 boxed/HashSet、整间全扫、无页本地数组的代价。
- 本插件页内 dense 结构上做全群洪泛，**理论上 10–100 ns/A**，比模组快 **5–900×**；即便是现在 R0 的哈希 owner 实现，全群每 A 也不至于到模组 4–9µs 的水平（实际未测，需原型）。  
- **但“预算=群体积”下最坏全洪泛未必比现有 fast reconnect 快**：fast reconnect 约 17–26ns/A（136–167ms @7.76M，且页级并行）；纯单线程 BFS 若 20–50ns/A → 155–388ms，可能更慢；它的优势是**早停**（0.01–4ms vs 136–167ms）与**无需 root/armDir/reroot**。  
- 因此不能说“模组算法更快”；应该是“**模组的 flood 思路可借用，但实现必须用页内 dense + visited 位图；在早停/无分裂场景可远快于树重连；全群最坏与树重连同量级**”。

## 4. 当前 A 集合结构是否适合？需要什么假设数据结构

**当前结构**：
- `AIndex`：16³ 页；密集页 `long[4096]`（group<<35 | armDir<<32 | memberIndex），稀疏页 `LongLongMap`；邻居查询在 dense 页是数组读，很快。
- `gMembers[g]`：`LongList`（`long[]`）成员表（7.76M ≈ 62MB）；`gRoot/gSize/openFlag` 等。
- **R0** 却用 `LongLongMap owner`（开放寻址哈希）+ `LongList queue` 做访问标记/队列；**没有用页内 dense/visited 位图**。全 `boundaryOf` 也是 `LongSet` 哈希。
- 所以：**A 集合本身（dense 页）适合洪泛；但 R0 的访问/队列层不是为高吞吐全群洪泛优化的**。小 visited/早停时哈希开销可忽略（0.01–4ms 已很好）；真分裂全群（7.76M visited）时 `owner` 哈希 + LongList 队列会成为常数瓶颈（未实测）。

**假设数据结构 H2（满足所需特性）**：
- **A 位图/页数组**：沿用 16³ 页；每页 64 个 64-bit 字标 A（或 AIndex dense 页直接读 group 信息）；页内邻接用字移位 + 6 向边界接缝处理。
- **visited 位图**：每 A 1 bit（7.76M→0.97 MB）；按页/字操作；每次洪泛用 generation 或只清 touched words；无哈希、无对象。
- **队列**：预分配 `int[]`/`long[]`（页内局部索引 + page id；或 `long[]`）；FIFO/DFS 栈；容量 ≤|G|；复用。
- **种子**：D 的幸存 A 邻居（≤6|D|）；小 DSU 只对种子标签（或单源全 BFS）；`comps` 计数。
- **遍历**：只走 6 邻接的 A（group=g）；每个 A 只访问一次；早停条件 `comps==1`（种子全连通）或 `visited==survivors`；否则收集分量。
- **可选并行**：种子/页级并行；先页内局部分量，再页间图（类似现有组件级 orient，但不写 armDir）；或按分量分给 worker；单群 7.76M 预计 100–300ms 已可接受，多群可并行。
- **不需要**：armDir、root、anchor、reroot、parent 树、A_tree 维护；合并时只需 A-A 接触/成员表并集；SEALED/OPEN 仍用每 A `c(p)` 缓存/边界计数（现有 openFlag 机制可保留）。
- **内存**：visited 位图 ~1MB + 队列 int 31MB/long 62MB（可复用）；相比现有 62MB gMembers + AIndex dense 88MB；去掉 armDir 3bit/A 与 root/anchor 元数据（有限节省）；不会比现在更耗内存（如果复用缓冲）。

**理论验证（数量级）**：
- 全群一趟：访问 V≤|G| 个 A；每个 6 邻接检查（页内数组读 + 边界判断）；写 visited 1 bit；入/出队一次。  
  → 6×7.76M ≈ 46.5M 邻接检查；按 1–3ns/邻接+队列摊销（页内数组）≈ **50–140ms**；保守 5ns/邻接 ≈ **230ms**。这比当前 `boundaryOf` 608ms（还有 LongSet 插入）快；与 fast reconnect 136–167ms 同量级。  
- 早停：root-only D=1 种子 3–4 个、局部连通 → 实测 `fastR0` **0.01–0.03ms**；面破壳 D=198 → 文档 **1–4ms**；这是 H2 最亮眼的场景：比 fast reconnect 136–167ms **便宜 30–4,000×**（取决于 D/拓扑）。  
- 真分裂：必须访问全部幸存（|G|−|D|）；按上面的 50–230ms；比当前 `exactSplitGroup`（全量重标+bfsOrientDense，未测 200³，预计 ≥136ms）可能更快或相近；比模组 20–72s 快 2–3 个数量级。  
- 每 A 对比：模组 **0.45–9.3µs/A**；H2 估计 **10–30ns/A** 算力 + 邻接 ≈ 0.01–0.03µs/A？注意 50–140ms/7.76M = **6.4–18ns/A**，可能过于乐观；保守 30–100ns/A → 230–780ms；仍显著快于模组；**需要原型实测**（Java 指针/缓存/页边界会抬高）。  
- 内存/复杂度：visited+queue 可复用；O(|G|) 预算；不存在父树/根/armDir 写入；无 reroot；合并时成员表 union O(|Y|) 仍存在（`attachGroup` 的搬运可保留/改并查集）。  

## 5. 关键边界与风险

1. **群内洪泛不判密封**：它只给连通/分裂；`OPEN/SEALED` 仍需 c/open 缓存或 B 位图（H1）。模组的 flood 达到外部即 leak，而群内 flood 不走向外部；不能把模组 sealed 结果直接照搬。
2. **预算=|G| 的最坏情况**：真分裂/巨群必须全遍历；要接受 O(|G|) 的最坏（与模组 cap 同类）；如果能接受“无分裂假设”，早停可远省，但失去通用正确性；生产上应保留 R0 证书/或修改检测门槛。
3. **R0 当前实现**：`LongLongMap owner` 哈希；早停实测很好；全群真分裂未测；H2 的 dense/visited 化需要新代码/原型，不是现有性能。
4. **合并**：树去掉后，A-A 接触/成员并集仍要钱（B∩A 扫描 O(6×被扫组)，全量 B 608ms 不可取；见 `boundary-bset-analysis.md`）；巨量 A+ 时接触扫描仍可能大；需要 H1 位图或只扫新/候选组。
5. **并行**：多 region 已有 worker 并行；单群洪泛可页级并行，但 visited/队列同步复杂；先用单线程 H2 测；若 7.76M 全群 100–300ms 可接受，不必并行。  
6. **与模组“单空气性能”**：目标应是 **≤模组每空气成本**（0.45–9.3µs/A）；H2 理论 0.01–0.1µs/A 量级，有希望；但必须实测，不把 estimate 当结论。

## 6. 建议的最小原型验证

1. 用现有 `AIndex`/群 shell200（A=7.76M）写 `GroupFloodProbe`：
   - 方案 A：当前 R0 `r0ConnectivityOnly`/`r0AfterRemoval`（哈希 owner）→ 测 root-only、face-break D=198、真分裂（切一个隔墙）；
   - 方案 B：页内 dense read + visited 位图 + int 队列 → 同三场景；记录 visited、时间、真分裂分量一致性；
   - 对照：当前 fast reconnect 137–142ms、root-only 快速路径 142ms、`boundaryOf` 608ms、模组 3.5–72s。
2. 若 B 的全群/早停显著优于 A，再评估去掉 A_tree 的可行路径（无分裂保证 or R0 证书）；先不要直接在生产去掉树。
3. 同时记录内存（visited/queue/AIndex/gMembers）与多 region 并发时的争核。
