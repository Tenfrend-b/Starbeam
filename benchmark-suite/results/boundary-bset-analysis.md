# 由 A 求 B 集合成员的速度（`boundaryOf` 实测；与热路径的 B∩A 接触扫描区分）

> 2026-12-21 · 只读探针；不改 starbeam 代码。  
> `BoundaryProbe.java` 对 1 格厚壳（A=内部实心立方）连续两次调用 `SealEngine.boundaryOf(0)`；原始输出 [`root-deletion-analysis/boundary-probe.txt`](root-deletion-analysis/boundary-probe.txt)。`-Xmx3G -XX:+UseSerialGC`，i5-1340P；单次运行，共租环境，绝对数只作量级。

## 0. 结论

- **当前实现里“由 A 全量求 B_G”不快，且不在热更新路径上。** `boundaryOf(g)` 是逐 A × 6 邻域 + `LongSet` 去重 + 再逐 B 判 passable/barrier 的实现（`SealEngine.java:386-424`），不是设计文档里的整组位图 shift/OR/AND-NOT。
- 实测（A→B 全量）：**7.76M A 的 200³ 壳要 608–612 ms**（B=235,224，78–79 ns/A，~3 µs/B）；2.0M A **167 ms**；238k A **20–31 ms**；32k A 4.8–6.8 ms；1k A 0.56–2.8 ms（首调冷）。
- **但当前 `applyChanges` 热路径并不调用 `boundaryOf`**：它只用于群存档 `GroupArchive` 和 `SelfTest`；热路径用：
  - `isOpen` 的 per-cell `c(p)` 缓存（缓存命中 0.002–0.012 ms，见同探针的 `isOpen` 行；7.7M 缓存失效时文档记录约 20 ms）；
  - `collectContactEdges` 只扫**新组或候选组（通常排除最大组）**的 A×6，`contactScan` 在 EngineBench 的实测为 0–0.04 ms（小/中群），fast reconnect 根本不做接触扫描。
- **对“无树版”的启示**：若每次大改动都全量重算 B_G，7.76M 的 608 ms 比现在的 fast reconnect 136–167 ms 更慢；更好的替代是**只对新建/候选小组做接触扫描**，或把 A_set 做成页级位图用 6 次 shift 求 B（理论快得多，但当前 `boundaryOf` 不是这种实现，未实测）。  
  另外，目前树算法本身就是当前正在处理的 case：`addA` 对**新 A 组**做 `collectContactEdges`（新组大时仍 O(6|newA|)），这部分开销并不会因去掉树而消失。

## 1. `boundaryOf` 实测（1 格厚壳；A=内部实心；两次调用）

| 几何 | A | B size | barrier/passable | 调用1 ms | 调用2 ms | 大致的 ns/A | 每 B 成本 |
|---|---:|---:|---|---:|---:|---:|---:|
| box10 | 1,000 | 600 | 600 / 0 | 2.827* | **0.557** | 557 ns/A | ~0.9 µs |
| box16 | 4,096 | 1,536 | 1,536 / 0 | 0.747 | **1.378** | 182–336 ns/A | ~0.7–0.9 µs |
| box18 | 5,832 | 1,944 | 1,944 / 0 | 1.141 | **0.905** | 155–196 ns/A | ~0.5–0.6 µs |
| box32 | 32,768 | 6,144 | 6,144 / 0 | 6.749 | **4.823** | 147–206 ns/A | ~0.8–1.1 µs |
| shell64 | 238,328 | 23,064 | 23,064 / 0 | 20.385 | **30.938** | 86–130 ns/A | ~0.9–1.3 µs |
| shell128 | 2,000,376 | 95,256 | 95,256 / 0 | 167.363 | **166.525** | 83–84 ns/A | ~1.75 µs |
| shell200 | 7,762,392 | 235,224 | 235,224 / 0 | 607.424 | **611.968** | 78–79 ns/A | ~2.6 µs |

\* 首次含 JIT/分配冷；`isOpen` 缓存命中 0.0017–0.012 ms。  
（B 数与 A 的立方壳关系：200³ 壳内部 198³=7,762,392，外边界 6×198²=235,224，与 `boundaryOf` 输出一致。）

**成本来源**：`for each A member ×6 neighbor` → `groupOf(n)`（AIndex lookup）→ 若异组则 `out.add(n)`（`LongSet`，最多 235k B）；之后 `for each B` `map.isPassable` 分类。约 46.5M 次邻域查询 + 235k 次插入，200³ 约 0.6 s。设计中的“A_set 六向 shift/OR/AND-NOT”是字级位图运算，次数约 6×A/64 ≈ 0.73M 字操作；**当前代码未用该路径**。

## 2. 热路径里的“求 B / B∩A”不是全量 `boundaryOf`

| 用途 | 方法 | 扫描量 | 实测/说明 |
|---|---|---|---|
| 群是否 OPEN | `isOpen(g)` / `openValid` + `c(p)` | 缓存命中 O(1)；失效时 O(\|G\|) 读 c | 探针缓存 0.002–0.012 ms；`IMPLEMENTATION.md`：7.7M 失效约 20 ms，之后命中缓存；纯加屏障保持 SEALED 时可直接沿用 |
| 切树接触闭包 | `splitGroup` → `collectContactEdges`（跳过最大组） | 每个被扫描组 A×6 | EngineBench center：contactScan 0.0 ms；box32 根覆盖 0.03–0.04 ms；box10 首轮 0.56 ms（冷）后 0.01 ms；不扫最大组 |
| 新增合并 | `addA` → `collectContactEdges` 对所有**新组** | O(6×新 A) | +198 A / 小新组便宜（addBuild 0.5–0.7 ms 含建树/合并）；**巨量新 A 单批会很大**，见 237,608 barrier 11–25 s/OOM |
| 根/锚 | `boundaryAnchor(root,g)` / `contribution(p)` | 6 邻居 | O(1)/A；用于选根、c(p) |
| 全量 B_G | `boundaryOf(g)` | 全部 A×6 + LongSet | 仅 GroupArchive/SelfTest；**608 ms @7.76M**，不在热路径 |

**关键区别**：全量 B 慢（608 ms @7.76M）；但热路径只需要“某些新/候选组的接触边”或“开放计数 c”，不需要每次物化全体 B。`collectContactEdges` 代价 ∝ 被扫描组的 A 数 ×6；如果新/候选组很大，仍然会慢（例如一次新增 7.7M A 的巨批，或无树设计里合并两个巨群时扫描其中一个大组）。

## 3. 若去掉树，改由 A_set 维护合并：B 够快吗？

- **只把 `boundaryOf` 放进每次批次**：在 shell200 上全量 B ≈ **608 ms/次**，比现有 fast reconnect 136–167 ms 还贵；不可接受。
- **只对“变化/新组”求 B 或做接触扫**：和现在 `addA`/`splitGroup` 的 `collectContactEdges` 一样，成本 O(6×被扫 A)；小组便宜、巨组贵；并不是“由 A 求 B”本身快，而是**少扫**。  
- **页级位图 shift**（设计 D-23 的整组 B 运算）：A_set 按 64-bit 字做六向 shift/OR/AND-NOT，理论 ~6×A/64 字操作，7.76M 约 0.7M 字操作，可能到毫秒–十毫秒级（取决于页布局/内存带宽），但**当前 `boundaryOf` 没实现它**，不能拿 608 ms 当作“必然的 B 成本”；要实测需另写位图版。  
- **结论**：如果目标是“树 → A_set + 接触合并”，当前逐 A 求 B 的实现**不满足**“求 B 很快”的假设；大群上必须用位图或只扫新/候选小组。只在**无分裂、低变化、少量新 A**时，B 只按小组算才便宜；巨群/巨量 A+ 会把 O(6A) 的 B/接触成本暴露出来（这也是 200³ 单大批次慢/ OOM 的一类背景，不是树切单独造成的）。
