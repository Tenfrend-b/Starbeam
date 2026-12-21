# 根删除 / 树切 / 合并成本拆解（单次算法开销，不涉及 CPU/min）

> 2026-12-20 · 只读分析 + 运行既有 `EngineBench`（未改任何代码）。  
> 数据：[`enginebench-200.txt`](enginebench-200.txt)（`EngineBench 200 3`，`-Xmx3G -XX:+UseSerialGC`，A=7,762,392；2026-12-20 22:0x 本机单次）；原 `results/kernel/raw.csv`、`edit_cost_decomposition.csv`、`IMPLEMENTATION.md`、`SHAPE_BENCH.md`、`SealEngine.java`。  
> **先纠正一个之前报告中的措辞**：大面积/根删除且剩余仍连通时，代码走的是 **`tryFastReconnect`（R0 连通性 + 换根 + 整群/页重建）**，不是 `exactSplitGroup`；`exactSplitGroup` 仅在 R0 证明**真分裂**时调用。`BatchResult.splitAttempts` 在 fast path 也会 +1，所以 EngineBench 的 `split=1` **不代表发生了候选树分裂**。应看 `merges=0 / reroot=0 / splitCut≈总耗时`。

## 0. 结论（对应你的猜想）

- **对最大离群项（200³ 壳面中心 1 格洞 / 根被删）：你的猜想不成立。**  
  实测 `shell-break-face`：总 **146–167 ms（热态）**（本机 EngineBench；kernel 中位 135.6 ms），`split=1` 但 **`merges=0, reroot=0, contactScan=0`**，`splitCut=145.9–166.6 ms` ≈ **99.9% 总耗时**。实际做的是 `shouldUseExactRemoval` → `tryFastReconnect`：R0 连通性测试 → detach D → 重新选根 → **整群页级/页并行重新定向**。没有“树切候选 → 求 B → B∩A 合并”的主路径开销。  
- **对“非根、单个 A 被删”的普通编辑：你的机制成立，但绝对量很小。**  
  实测 `interior-place-center`（内部放 1 屏障，A−1，非根）：总 **0.433–0.512 ms（热态）**；`split=1, merges=1, reroot=1`；`splitCut=0.1 ms`（切子树/建候选/换群 id）、`contactScan≈0.0 ms`、`merge=0.1 ms`（`mergeByEdges`+`attachGroup`）。**切树+接触+合并 ≈0.2 ms，占这次操作 40–50%**；其余约 0.23–0.31 ms 在候选收集、A 索引更新、缓存失效等。它是真实的“不必要分裂再合并”，但不是 136 ms 那个量级。  
- **第三种尚未在 200³ 实测的情形**：非根 A 被删但它的候选子树很大（例如删的是根附近/主干上的内部格）。此时 `splitGroup` 的 `collectSubtree + createGroup + attachGroup` 会 O(|子树| + reroot 路径 + 被并成员搬运)，可能到 O(|G|)。现有 EngineBench 的 center 是远离根的小子树；当前基准没有覆盖这个具体点，需单独测后才能说它是否构成第二个秒级热点。  
- **真分裂**（R0 判不连通）：`exactSplitGroup` 会对每个分量 `a.put` 重标 + `bfsOrientDense` + 重建成员表，也是 O(|G|)；本轮没有 200³ 真分裂的实测数字。  

## 1. 源码路径（先看这里，避免把两条路径混在一起）

`SealEngine.java`（`starbeam-project/starbeam/starbeam-engine/src/main/java/dev/starbeam/engine/`）：

1. `removeA` L950–972：按旧群分组；对每组：
   - `shouldUseExactRemoval(g,D)` 为真 → `tryFastReconnect(g,D)`；失败（真分裂）→ `exactSplitGroup(g,D)`；
   - 否则 → `splitGroup(g,D)`（树切 + 接触闭包）。
2. `shouldUseExactRemoval` L981–995：
   - `gSize[g] < 100_000` → **false**（中等/小群走 `splitGroup`）；
   - `D.size() >= 24` → **true**；
   - `D` 包含 `gRoot[g]` → **true**。
   → 200³ 壳面中心开 1 格洞：D=198 个影子列 A 格（≥24）且通常含根 → **fast reconnect**。注意：哪怕根没被删，D=198≥24 也会走 fast reconnect；不能只归因于“根被删”。  
3. `tryFastReconnect` L1113–1192：`r0ConnectivityOnly`（L1115；IMPLEMENTATION 实测 1–4 ms）→ detach D → `centroidFaceRoot`（L1132；实测 10–35 ms）→ `tryPageLevelOrient`（L1179）或分量级页并行。  
   - L1184 `splitAttempts++` 是 fast path 自己加的；**不经过 splitGroup，不调用 mergeByEdges**。  
   - L862–866：`splitCutNanos = debugFastR0Nanos + debugFastRootNanos + debugFastOrientNanos`；所以这里的 `splitCut` 是“整群重连/重定向”的总包，不是“切候选子树”成本。  
4. `exactSplitGroup` L1006–1102：只有 R0 证明多个分量才走；`a.put` 重标全部成员（L1033–1035）、选根、`bfsOrientDense`（L1076）、逐分量建群；O(|G|)。  
5. `splitGroup` L1953–2111：候选根 = 被删 A 的**有子节点的子节点**（`targetOf(y)==x`；L1963–1977）→ `collectSubtree`（L2026）→ `createGroup`（L2041）→ `collectContactEdges`（L2094；等价“求 B∩A 接触”）→ `mergeByEdges`（L2110）。  
   - `splitCutNanos` += 切树+候选枚举+建候选群（L2068–2069）；`contactScanNanos` += 接触扫描（L2108–2109）；`mergeNanos` += `mergeByEdges`（L2110–2111）。
6. `mergeByEdges` L2236–2329 + `attachGroup` L2355–2401：DSU/选择 base → 沿被并树根到接触端点路径逐边翻转（`rerootSteps += path.size()` L2401）→ **把 Y 的所有成员搬入 X 的成员表**（L2403–2425，O(|Y|)）。  

**“求 B”**：当前实现不逐块物化 B；`splitGroup` 只对除最大组之外的组做 `collectContactEdges`（A 成员+6 邻域边界扫描），是 `contactScanNanos`。实测 center 的 `contactScan=0.0 ms`、root 的 contactScan=0；不是当前热点。`mergeByEdges` 的 `mergeNanos` 包含 reroot 和成员搬运（center 0.1 ms）。  

## 2. EngineBench 实测（200³ 壳，A=7,762,392，`-Xmx3G -XX:+UseSerialGC`，3 循环）

原始 `enginebench-200.txt` 摘要（ms）：

| 操作（单次） | 第1循环（冷） | 第2循环 | 第3循环 | A 变化 | split | merges | reroot | splitCut | contactScan | merge | addBuild |
|---|---:|---:|---:|---:|---:|---:|---:|---:|---:|---:|---:|
| interior-place-center（内部放屏障，A−1，非根） | 7.245 | 0.512 | 0.433 | A−1 | 1 | 1 | 1 | 0.1 | 0.0 | 0.1 | 0.0 |
| interior-remove-center（内部拆屏障，A+1） | 0.596 | 0.220 | 0.354 | A+1 | 0 | 1 | 1 | 0.0 | 0.0 | 0.0 | 0.0–0.3 |
| interior-place-corner（内部角落放屏障，A−1） | 0.375 | 0.292 | 0.262 | A−1 | 0/1/1 | 0/1/1 | 0/1/1 | 0.0 | 0.0 | 0.0 | 0.0 |
| interior-remove-corner（A+1） | 0.213 | 0.233 | 0.312 | A+1 | 0 | 1 | 1 | 0.0 | 0.0 | 0.0 | 0.0–0.1 |
| **shell-break-face（壳面中心拆 1 格 → 198 格影子列 A 失封，根通常被删）** | **340.564** | **166.822** | **146.102** | **A−198** | **1** | **0** | **0** | **340.1 / 166.6 / 145.9** | **0.0** | **0.0** | **0.0** |
| shell-repair-face（补回 1 格 → A+198） | 0.961 | 0.935 | 0.741 | A+198 | 0 | 1 | 1 | 0.0 | 0.0 | 0.0 | 0.5–0.7 |

- **shell-break-face**：`splitCut` 占 `total` 的 **99.9%**；merge/contact/reroot 全部为 0。冷首轮 340.6 ms，热态 **146–167 ms**；kernel benchmark 的 `toggle_1` 中位 **135.6 ms**、`IMPLEMENTATION.md` 记录 158–170 ms（热态）与 350 ms 首轮，三者同量级。  
- **interior-place-center**（真正的非根单 A 被删）：`split=1/merges=1/reroot=1`；热态 total **0.433–0.512 ms**；`splitCut 0.1 + contact 0.0 + merge 0.1 ≈ 0.2 ms`（**40–47%**）；其余 ~0.23–0.31 ms 在候选收集/A 索引更新/缓存失效等。首轮 7.245 ms 是 JIT/冷态，不纳入稳态占比。  
- **interior-place-corner**：0.26–0.30 ms；split/merge 计时为 0（或第 3 轮 0.0），不是热点。  
- **interior-remove-center / corner（A+1）**：0.21–0.60 ms；`merges=1/reroot=1` 但 `mergeNanos=0.0`；无 split；加入/修复便宜。  
- **shell-repair-face（A+198）**：0.74–0.96 ms；`addBuild 0.5–0.7 ms` 是主要成本；merge/reroot 有计数但计时 0；补回比拆根便宜约 **150–200×**。  

## 3. 与 benchmark 既有数据对齐：根删除是 O(|G|)，不是 O(编辑格数)

`results/kernel/raw.csv` 的 Starbeam `toggle_1` 中位（含 10 次 remove + 10 次 restore；shell* 热点为 remove）：

| 几何 | A | 拆根/影子列 remove 中位 | 补回 restore 中位 | 每 A 的 remove 成本 |
|---|---:|---:|---:|---:|
| box10 | 1,000 | 0.0056 ms | 0.0151 ms | —（小群走 splitGroup） |
| shell64 | 238,328 | **6.226 ms** | 0.122 ms | ~26 ns/A |
| shell128 | 2,000,376 | **38.27 ms** | 0.136 ms | ~19 ns/A |
| shell200 | 7,762,392 | **135.60 ms** | 0.206 ms | ~17.5 ns/A |

→ 6.2 / 38.3 / 135.6 ms 近似随 A 线性（约 17–26 ns/A），是“整群重连/重定向”的签名，而不是小范围树切/合并。  

**batch 规模不改变 remove 成本（O(|G|) 的强证据，shell200）**：

| 操作 | K（拆顶面屏障格数） | 预计丢失 A（影子列） | remove 成本 | 补回成本 |
|---|---:|---:|---:|---:|
| toggle_1 remove | 1 | 198 | 135.6 ms | 0.21 ms |
| batch_wall K=64 remove | 64 | ~12,672 | 143–147 ms | ~5 ms |
| batch_wall K=256 remove | 256 | ~50,688 | 152–155 ms | 20–24 ms |

→ K 放大 256×，remove 仅 +~12–14%（几乎全部是整群 fast reconnect）；补回 50,688 A 只 20–24 ms（~0.4–0.47 µs/A）。**拆根/影子列才是异常项；合并/补回不是。**  

**其他**：
- `dumbbell_plug`（9 格 plug，A 1,793）20 轮总 6.06 ms（~0.15 ms/编辑），2→1→2 群；小规模 split/merge 很便宜，不是异常。  
- `SHAPE_BENCH.md`：把 fast reconnect 下限定为 **100k A** 后，2k–50k 的中等形状走树切/合并，truncate/delete 总耗时降 3–17×（cuboid 1.23→0.21 s 等）；这类树切路径在中等规模通常是 sub-ms/块，并不慢。  
- `IMPLEMENTATION.md` §2.2 记录 200³ 面破壳（198 A、根被删）的 fast reconnect 细分：**R0 连通性 1–4 ms、根选择 10–35 ms、其余为页 DFS/内存带宽**（热态 158–170 ms）。→ 根选择本身占约 6–23%；剩余 ~100–140 ms 是整群页级/分量级重定向与内存访问。  

## 4. 哪些情形可能异常偏大？（按当前证据）

| 情形 | 代码路径 | 量级（A=1k / 32k / 238k / 2M / 7.76M） | 证据 |
|---|---|---|---|
| **≥100k 且 (D≥24 或根在 D)**：任何顶面 1 格洞（影子列 62/126/198 A）、大批量删除、根删除 | `tryFastReconnect`（连通）/`exactSplitGroup`（真分裂） | 1k/32k 不走；238k **6.2ms**；2M **38ms**；7.76M **136–167ms** | EngineBench、toggle_1、batch_wall、IMPLEMENTATION |
| 非根、D=1、小子树 | `splitGroup`（切候选+contact+merge） | 200³ 中心 **0.43–0.51 ms**；split+merge ~0.2ms（40–50%）；32k 内通常 <0.1ms | EngineBench、ShapeBench |
| 非根、D=1、**大子树**（根附近/主干） | `splitGroup` | **未实测**；O(子树 + reroot 路径 + 搬成员)，最坏可能 O(|G|) | 源码 `collectSubtree`/`attachGroup`；需补测 |
| 真分裂（D≥24/根删除且 R0 不连通） | `exactSplitGroup` | **未实测 200³**；O(|G|) 重标 + 每分量 BFS | 源码 L1006–1102 |
| 中等群（<100k）根/批量删除 | `splitGroup`（整根删则所有子树候选再合并） | 典型 0.1–0.3 ms/块；ShapeBench 总耗时 0.2–1.8s/阶段 | ShapeBench |
| A+ 恢复/新增大批 A | `addA` + `mergeByEdges`/`attachGroup` | 补 198 A **0.74–0.96ms**；补 50,688 A **20–24ms**；23.7 万 barrier 单批 11–25s/OOM（另一问题） | EngineBench、benchmark |
| 大 A+ 合并两巨树/大 Y | `attachGroup` move Y 成员 + reroot 路径 | 未实测；O(|Y| + 路径) | 源码 L2355–2425 |

## 5. 供下一轮优化思路评估的边界

1. **把“根/面中心破洞 136ms”归因于“树切 + 合并”会打错靶**：该路径 `merges=0/reroot=0`，`splitCut≈100%`，是整群 fast reconnect。优化 split/merge 不会改善它。  
2. **“不必要分裂再合并”确实存在**：`splitGroup` 在非根单 A 删除、候选有小/中子树时执行（EngineBench center 0.43–0.51ms 的 ~0.2ms）。它主要影响**小/中编辑的 p50**，不是大洞的 p99/root 异常。  
3. **要削减 136ms**，需针对 `tryFastReconnect` 的组成：R0 1–4ms、根选择 10–35ms、页级/分量级重定向 ~100–140ms；或减少会落入该路径的触发条件（但注意 D=198≥24 即使根没删也会触发；单纯改根位置不一定避开）。  
4. **要防止“第二个大子树热点”**，应补测：200³ 内部、靠根/主干的非根 A 删除（D=1，候选子树大），记录 `splitCut/contactScan/merge/rerootSteps/候选子树大小`；目前无此数据，不能用现有 136ms 推断它。  
5. **求 B/接触与 merge 在已测案例里不是主项**：center contactScan=0.0、merge=0.1ms；root contact=0、merge=0。`attachGroup` 的 O(|Y|) 成员搬运只在“被并候选子树很大”时可能显著，尚未在 200³ 观测。  

## 6. 纯“根被单个 Barrier 覆盖”（D=1，A−1）直接探针

`RootCoverProbe.java`（仅分析用；不改 starbeam 源码）在每种几何上取 `engine.rootOf(g)` 的当前根 A 格，只在该格放一个 BARRIER（A−1），再拆回；连跑 3 轮（原输出 [`root-cover-probe.txt`](root-cover-probe.txt)）。这比 `toggle_1` tick0（顶面洞还带影子列 D=32/198）更纯。  
注意：小/中群在根被删后 `splitGroup` 会**丢弃旧群 id**、以候选树重建群；所以下一轮会选到新根（第 1 轮 4 个 merge，之后 3 个 merge）。3 轮都只覆盖“当次根”。  

| 几何（A） | 路径 | 根覆盖耗时（3 轮，ms） | splitCut | contactScan | merge | merges/reroot | 补回根 (ms) |
|---|---|---:|---:|---:|---:|---|---:|
| box10（1,000） | `splitGroup`（<100k，oldRootRemoved） | **5.53 / 1.05 / 0.57** | 1.15 / 0.86 / 0.48 | 0.56 / 0.01 / 0.01 | 0.44 / 0.05 / 0.03 | 4/4 → 3/3 | 0.38 / 0.20 / 0.09 |
| box16（4,096） | 同上 | **1.82 / 1.62 / 1.37** | 1.66 / 1.53 / 1.05 | 0.02 / 0.01 / 0.02 | 0.05 / 0.03 / 0.14 | 4/4 → 3/3 | 0.27 / 0.08 / 0.24 |
| box18（5,832） | 同上 | **1.40 / 1.38 / 2.16** | 1.26 / 1.29 / 2.01 | 0.02 / 0.02 / 0.02 | 0.05 / 0.03 / 0.05 | 4/4 → 3/3 | 0.16 / 0.30 / 0.09 |
| box32（32,768） | 同上 | **12.10 / 6.37 / 5.47** | 11.90 / 6.22 / 5.30 | 0.04 / 0.04 / 0.03 | 0.05 / 0.04 / 0.05 | 4/4 → 3/3 | 0.14 / 0.15 / 0.26 |
| shell64（238,328） | `tryFastReconnect`（≥100k） | **81.28 / 21.31 / 4.82**（首轮含 JIT/GC 波动） | 全部 fast：81.16 / 21.21 / 4.73 | 0 | 0 | **0 / 0** | 0.12 / 0.14 / 0.14 |
| shell128（2,000,376） | 同上 | **33.50 / 32.54 / 31.79** | 33.20 / 32.37 / 31.61 | 0 | 0 | **0 / 0** | 0.23 / 0.30 / 0.23 |
| shell200（7,762,392） | 同上 | **142.41 / 140.38 / 137.41** | 142.11 / 140.14 / 137.19 | 0 | 0 | **0 / 0** | 0.34 / 0.26 / 0.25 |

**读法：**

- **<100k（box10–box32）**：根被单格覆盖 = `splitGroup` 的 `oldRootRemoved` 分支：`merges=3–4`、`reroot=3–4`、**`splitCut` 占 80–98%**（box32 5.3–11.9 ms / 5.5–12.1 ms），contactScan 0.01–0.56ms、merge 0.03–0.14ms。开销主要来自 **根被删后把 N−1 个 A 全部 `collectSubtree` 枚举、拷贝 dirs、`createGroup`、`a.put` 重标**（`SealEngine.java:2015-2048`），不是 merge。它比非根单格删除贵 **100×+**（box32：5.5–12ms vs 后续非根 top-center 0.016ms），但绝对量仍 sub-ms（小）到 ~12ms（32k）。  
  - 这也说明：即使在 <100k、根本没有 R0 的路径，**“根被单格覆盖”仍因 oldRootRemoved 触发整群候选枚举**；此时“树切+合并”确实存在（3–4 次 merge），但 merge 只占 0.03–0.14ms，主成本是 splitCut 的候选枚举/重标。  
- **≥100k（shell64–shell200）**：根被单格覆盖 → `tryFastReconnect`，**merges=0 / reroot=0 / contactScan=0**；全部是整群重连。200³ 三轮：`fastR0 0.01–0.03ms`、`fastRoot 10.26–10.39ms`、`fastOrient 126.85–131.69ms`、total **137.4–142.4ms**。即根选择 ~7–8%，页级/分量级重定向 ~92–94%，R0 连通性几乎可忽略（D=1）。  
- **阈值附近不单调**：box32（32k，树路径）根覆盖 ~5.5–12ms；shell64（238k，fast 路径）热态可到 ~4.8–21ms。按此推算，**刚好低于 100k 的群可能比刚高于 100k 的同体积更慢**（树路径每 A 0.17–0.37µs vs fast 路径 0.017–0.026µs/A）；这是待测的局部最坏区，也提示“把阈值改高/改低”需要分场景验证。  
- **单子节点根**：本轮 3 轮都没出现（根均为面中心、3–4 子）；若根只有 1 个子节点，`collectSubtree` 仍枚举全部 N−1 并新建一个群，但 **merges=0、contactScan=0**，只剩 splitCut（约等于整群重标）；量级仍 O(N)，不会变便宜。  
- **根是割点/不连通**：<100k 仍 `splitGroup`（候选即分量；最终多群，无额外 R0）；≥100k 则 R0 失败 → `exactSplitGroup`（全量重标 + 每分量 BFS，O(N)，未单独实测，预计不小于同体积 fast reconnect）。  
- **根覆盖 + 其它同批 ΔA**（如顶面洞的 198 影子列）：≥100k 仍是同一条 fast reconnect；<100k 仍 oldRootRemoved 的树路径；D=1 或 D=198 的差异远小于 N；实测 tick0（顶面洞带影子列）与 root-only 量级一致。  
