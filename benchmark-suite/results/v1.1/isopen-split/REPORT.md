# Starbeam `isOpen` 开销分离实测（本地，2026-12-23）

> 纯 Java `SealEngine`（standalone jar，`-Xmx1g -XX:+UseSerialGC`，OpenJDK 21.0.4 Zulu）；**没有 Paper、服务端、事件桥、tick 或网络**。  
> 本轮数据与代码只在本地提交，未推送、未改远程 README。

## 0. 先看结论

- 把 `isOpen` 算进去后，`shell200` 的多数单格语义编辑不再是亚毫秒级：**室内拿走一格（A+）、外壳挖/补、开门/关门** 的单次 `total` p50 为 **24.4–26.6 ms**，其中 `isOpen` p50 为 **23.7–25.5 ms**；1000 次累计 **24.35–26.83 s**（`apply` 总计仅 0.010–1.30 s）。
- 唯一保持便宜的是**纯放屏障且不改变群规模**的 `interior_put`：旧 `SEALED` 结论被复用，`isOpen` 1000 次合计仅 **0.172 ms**，`total` 合计 **48.7 ms**。这不是漏测；是引擎真实的缓存命中快路径。
- **最坏项是 `shell200` 整面隔墙逐块拆**（39,204 步）：每一步 A+ 合并都会让 7.76M 大群的 verdict 失效，冷 `isOpen` p50 **27.14 ms/步**，累计 **1,223.26 s（20.39 分钟）**，占 `total` 的 **99.9%**；同期 `apply` 仅 1.27 s。总耗时是纯 apply 的 **962 倍**。
- **整面隔墙逐块砌相反**：39,204 步中只有最后合拢（split）的 1 步付出 31.98 ms，其余几乎全是 O(1) 缓存命中；`isOpen` 合计 33.85 ms，`total` 543.56 ms（`isOpen` 占 6.2%）。
- **整批墙**：整批砌 `isOpen` p50 28.64 ms，占 `total` 7.8%；整批拆 `isOpen` p50 29.73 ms，占 `total` **56.7%**，把整批拆的中位耗时从 22.41 ms 拉到 **52.42 ms**。
- **`isOpen` 不是 `boundaryOf`**：实际冷 `isOpen` 在 shell200 代表态为 **0.003–29.94 ms**；完整物化 B_G 的 `boundaryOf` 为 **150–170 ms**（全组 p50）。当前 `isOpen` 只沿成员读 `c(p)`，不构造完整 B；若按“每次先求 B 外壳再判密封”实现，会把成本抬高约 5–6 倍（相对冷 isOpen）甚至上万倍（相对缓存命中）。
- 正确性：**132,696 条样本**全部通过逐样本断言、`total = apply + lookup + isOpen` 恒等式、`cached_after == groups`、末态 `verify()`；`shell64` 逐块生命周期另有 7,687 次 `boundaryOf` 对拍，**0 mismatch**。

## 1. 三种时间与口径

对每个子项，每步记录：

| 名称 | 计入内容 | 不计入 |
|---|---|---|
| `apply` | 只包住 `SealEngine.applyChanges(changes)` | 任何 `isOpen`/`groupIds`/检查/CSV 写入 |
| `isOpen` | 变更后对**所有当前 live group** 逐个调用冷 `isOpen(g)` 的累计 wall time | group 枚举、检查、写入 |
| `total` | 从 `applyChanges` 调用前到最后一个 `isOpen(g)` 返回的 wall time | 检查、写入 |

`total = apply + lookup + isOpen`；`lookup` 是从 `groupIds()` 得到新群列表的开销（通常 0.0001–0.05 ms），单列在 `summary_all_long.csv`。

**“新图的可用 isOpen 结论”按全部 live group 判定**：`SEALED` 当且仅当所有群 closed，`OPEN` 表示至少一群 open，`NO_GROUPS` 表示 A 为空。这样分裂成两群时两个新群都要被判定；单群操作时与查询源点群等价。

**缓存前提**：每次测量前先用 `isOpen` 预热当前全部群（相当于上一次编辑后已经查询过），再施加变更，然后测变更后的第一次 `isOpen`。因此纯屏障、群规模不变时复用旧 `SEALED` 缓存（`interior_put`、逐块砌墙的绝大多数步）；A+、分裂、合并、已有群变化会让 verdict 失效，冷 `isOpen` 扫描成员。若编辑前缓存本来就是冷的，纯屏障也会变成全群扫描；本轮不把这种人为冷态作为主口径。

**`isOpen` 与完整 B**：当前 `SealEngine.isOpen(g)` 不调用 `boundaryOf(g)`；它逐成员读 `c(p)`（0..6），发现 `c(p)>0` 立即返回 OPEN，否则扫完返回 SEALED。完整 B_G 的物化、去重、分类是 `boundaryOf` 诊断路径，见 §3。

## 2. 结果表

主表的数据文件：[summary_all_wide.csv](summary_all_wide.csv)。短用例为 21:36–21:40 的**安静顺序复核**（`*__clean`）；`shell200.wall_perblock_destroy` 是 21:15–21:35 的单次长跑（详见 §5）。`p50 / p95 / p99` 是单次样本最近秩分位（`ceil(q·n)−1`）；“总”是样本求和（逐块=各步求和，整批=30 轮求和）。`isOpen` 占 total、total/apply 由总计列计算。

### 2.1 README 单格/单次编辑（shell200，n=1000）

| 操作 | n | apply p50 / p95 / p99 (ms) | apply 总 (ms) | isOpen p50 / p95 / p99 (ms) | isOpen 总 (ms) | total p50 / p95 / p99 (ms) | total 总 (ms) | isOpen 占 total | total / apply |
|---|---:|---|---:|---|---:|---|---:|---:|---:|
| 室内放 1 格方块，A−1 | 1000 | 0.0469 / 0.0631 / 0.1024 | 48.36 | 0.0002 / 0.0004 / 0.0006 | 0.172 | 0.0472 / 0.0634 / 0.1027 | 48.68 | 0.4% | 1.0× |
| 室内拿走 1 格方块，A+1 | 1000 | 0.0096 / 0.0162 / 0.0244 | 10.24 | 25.1887 / 26.6086 / 27.4136 | 25,122.4 | 25.2003 / 26.6217 / 27.4299 | 25,132.7 | 100.0% | 2,455.5× |
| 在外壳上挖一个方块（阴影列 A−） | 1000 | 1.1847 / 1.7636 / 2.1216 | 1,297.6 | 23.6590 / 25.3026 / 26.2540 | 23,732.1 | 24.9412 / 26.6153 / 27.7453 | 25,030.4 | 94.8% | 19.3× |
| 把挖掉的方块补回（阴影列 A+） | 1000 | 0.1632 / 0.2240 / 0.4850 | 186.07 | 24.2294 / 25.7038 / 26.7059 | 24,163.3 | 24.3953 / 25.8656 / 26.8734 | 24,349.8 | 99.2% | 130.9× |
| 门洞关闭，1 格 A− 引起大群分裂 | 1000 | 1.0729 / 1.5364 / 2.0849 | 1,161.1 | 25.4860 / 27.3720 / 29.2839 | 25,670.8 | 26.6230 / 28.6398 / 30.6400 | 26,833.2 | 95.7% | 23.1× |
| 门洞打开，1 格 A+ 引起两个大群合并 | 1000 | 0.0332 / 0.0499 / 0.1124 | 36.92 | 25.4641 / 27.2278 / 28.9871 | 25,587.9 | 25.5000 / 27.2658 / 29.0219 | 25,625.1 | 99.9% | 694.0× |

读法：`shadow_break` 的 `result` 1000/1000 为 OPEN（预期 1 个 open 群）；其余 5 项所有样本均 SEALED。`door_close` 后为 2 群，两个群的 `isOpen` 都计入。

### 2.2 逐块 / 随机（n=步数）

| 操作 | n | apply p50 / p95 / p99 (ms) | apply 总 (ms) | isOpen p50 / p95 / p99 (ms) | isOpen 总 (ms) | total p50 / p95 / p99 (ms) | total 总 (ms) | isOpen 占 total | total / apply |
|---|---:|---|---:|---|---:|---|---:|---:|---:|
| shell200 整面隔墙逐块砌 | 39204 | 0.0077 / 0.0191 / 0.0405 | 507.98 | 0.0000 / 0.0001 / 0.0003 | 33.85 | 0.0078 / 0.0193 / 0.0412 | 543.56 | 6.2% | 1.1× |
| shell200 整面隔墙逐块拆 | 39204 | 0.0247 / 0.0837 / 0.1338 | 1,273.0 | 27.1367 / 54.3343 / 70.6251 | 1,223,258.9 | 27.1651 / 54.3910 / 70.6503 | 1,224,538.7 | 99.9% | 961.9× |
| box32 在群中随机改动（少量 A+ 恢复） | 1500 | 0.0078 / 0.0301 / 0.1040 | 18.58 | 0.0001 / 0.0013 / 0.2601 | 10.28 | 0.0081 / 0.0386 / 0.3051 | 29.23 | 35.2% | 1.6× |
| shell64 在群中随机改动（全部 A− 放置） | 600 | 0.0116 / 0.0391 / 0.0858 | 9.232 | 0.0003 / 0.0014 / 0.0032 | 0.303 | 0.0122 / 0.0426 / 0.0863 | 9.725 | 3.1% | 1.1× |
| shell64 逐块外壳搭 | 23064 | 0.0039 / 0.0708 / 0.1467 | 363.41 | 0.0000 / 0.4827 / 0.6614 | 1,265.5 | 0.0040 / 0.5382 / 0.7586 | 1,630.8 | 77.6% | 4.5× |
| shell64 逐块外壳拆 | 23064 | 0.0024 / 0.2492 / 0.4439 | 991.69 | 0.0000 / 0.4073 / 0.7889 | 1,233.5 | 0.0025 / 0.6279 / 1.1932 | 2,227.3 | 55.4% | 2.2× |

说明：

- `shell200` 逐块砌墙只有最后一步（第 39,204 步，合拢产生 split）需要重新求 verdict：该步 `isOpen` 为 **31.98 ms**，其余 39,203 步合计仅约 1.87 ms；所以总 `isOpen` 很小，但最大值/p99 会看到尾部。
- `shell200` 逐块拆墙**每一步**都产生 A+ 合并/新增，使唯一大群的 verdict 失效；39,204/39,204 个样本均为 SEALED，每一步都要扫完整个 ~7.76M 群。
- `box32` 的 1500 步里有 29 次 A+ 恢复；`isOpen` 总成本 10.28 ms 几乎都来自这些恢复（单次 0.3–1.3 ms），其余纯 A− 放置几乎为 0.0001 ms。`shell64` 600 步全部是 A− 放置，因此 `isOpen` 仅 0.303 ms。
- `shell64` 逐块外壳搭的 23,064 步中：`open` 状态 3,843 步、`SEALED` 1 步、A 为空 19,220 步；总共 1,265.5 ms 的 `isOpen` 主要集中在前 3,843 步的 open 群扫描。逐块拆中 open 3,843 步、A 为空 19,221 步；`isOpen` 1,233.5 ms。**这两个 ops 的 `expected_open` 是随步骤变化的，主 benchmark 不逐样本断言，而是由单独 `OpenAudit` 逐步对拍，见 §4。**

### 2.3 整批墙（shell200，n=30 轮）

| 操作 | n | apply p50 / p95 / p99 (ms) | apply 总 (ms) | isOpen p50 / p95 / p99 (ms) | isOpen 总 (ms) | total p50 / p95 / p99 (ms) | total 总 (ms) | isOpen 占 total | total / apply |
|---|---:|---|---:|---|---:|---|---:|---:|---:|
| 整面隔墙整批砌 | 30 | 338.0966 / 352.0482 / 355.6047 | 10,147.5 | 28.6387 / 30.3532 / 30.8004 | 863.87 | 366.6501 / 380.3511 / 384.7375 | 11,011.7 | 7.8% | 1.1× |
| 整面隔墙整批拆 | 30 | 22.4053 / 28.0922 / 29.1660 | 684.58 | 29.7275 / 31.8126 / 33.1569 | 895.32 | 52.4208 / 57.8298 / 58.3681 | 1,580.2 | 56.7% | 2.3× |

整批砌的 `isOpen` 在 split 后有两个群，扫一对新群约 28.6 ms；整批拆合并回一个 7.76M 群，扫一次约 29.7 ms。对于整批操作，apply 本身已很贵（338 ms / 22.4 ms），是否包含 isOpen 分别只增加 8% / 57% 的中位耗时，但后者是倍数级放大。

## 3. 完整物化 B 外壳（`boundaryOf`）诊断

同一台机器、同一 `shell200`，`OpenAudit --mode boundary` 对 9 个代表态各重跑 3 次（每次全新 engine）：先测冷 `isOpen`（全部群），再测完整 `boundaryOf`（全部群；B 大小/ passable 为各群之和），并检查 `isOpen` 是否等于 `boundaryOf.passable > 0`。

| 状态 | 群数 | A | B size | B passable | isOpen 冷 p50 (ms) | boundaryOf p50 (ms) | 对拍 |
|---|---:|---:|---:|---:|---:|---:|---|
| baseline | 1 | 7,762,392 | 235,224 | 0 | 0.005 | 163.4 | 3/3 |
| interior_put | 1 | 7,762,391 | 235,225 | 0 | 0.003 | 150.0 | 3/3 |
| interior_remove | 1 | 7,762,392 | 235,224 | 0 | 29.54 | 156.1 | 3/3 |
| shadow_break | 1 | 7,762,194 | 235,420 | 198 | 26.06 | 152.5 | 3/3 |
| shadow_repair | 1 | 7,762,392 | 235,224 | 0 | 28.57 | 154.1 | 3/3 |
| door_open | 1 | 7,723,189 | 273,635 | 0 | 29.62 | 166.6 | 3/3 |
| door_close | 2 | 7,723,188 | 312,840 | 0 | 29.43 | 170.3 | 3/3 |
| wall_build | 2 | 7,723,188 | 312,840 | 0 | 29.24 | 164.5 | 3/3 |
| wall_break | 1 | 7,762,392 | 235,224 | 0 | 29.94 | 164.4 | 3/3 |

原始日志：[logs/open_audit_boundary.log](logs/open_audit_boundary.log)。结论：**完整求 B_G + 逐 B 判 passable 比实际冷 `isOpen` 慢约 5–6 倍**；对缓存命中态（baseline/interior_put）更是 3 万倍。`isOpen` 不物化 B，不能拿 150–170 ms 当作“isOpen 开销”，反过来说，如果需求字面要求“每次完整算 B 外壳再判密封”，那将是 §3 这一列的成本，而不是 §2 的 `isOpen` 列。

## 4. 正确性与审计

- 独立脚本 `analyze.py` 从 132,696 条 raw ns 重算所有分位并和 Java summary 逐项比对：全部 `java_summary_match=OK`。
- 每行检查：`total_ns = apply_ns + lookup_ns + isopen_ns`（0 例外）；`cached_after == groups`（0 例外）；带固定期望的 **86,568** 条样本 `correct=true`（0 失败，其中仅 shadow_break 预期 1 个 open 群，其余固定期望样本 `open_groups=0`）；其余 46,128 条为 shell64 生命周期样本，其中 7,687 个有群状态由 OpenAudit 的 `boundaryOf` oracle 对拍（空群步骤无 isOpen 结论）。完整结果见 [AUDIT.txt](AUDIT.txt)。
- 每个 case 末态 `e.verify()` 均通过；逐块砌墙末态 A=7,723,188、groups=2；逐块拆墙末态 A=7,762,392、groups=1；shell64 外壳搭末态 A=238,328、groups=1；拆完 A=0、groups=0。
- **`shell64` 生命周期逐步 oracle 对拍**：`OpenAudit --mode shell64` 对 build/destroy 所有有群的步骤调用 `boundaryOf(g)`，比较 `boundaryOf.passable>0` 与 `isOpen(g)`：build 3,844 个有群状态（3,843 open），destroy 3,843 个有群状态（3,843 open），合计 **7,687 次边界对拍，0 mismatch**；`verify()` 两次均 true。日志：[logs/open_audit_shell64.log](logs/open_audit_shell64.log)。
- **shell200 代表态边界对拍**：§3 的 27 个状态重复全部 match，0 mismatch，见 `open_audit_boundary.log`。
- **旧 apply-only 流程对照**（`logs/apply_only_control.log`，同机、无 isOpen）：`interior_put` 0.0087、`interior_remove` 0.0024、`shadow_break` 1.055、`shadow_repair` 0.118、`door_open` 0.0142、`door_close` 0.515 ms p50，和旧 README n=1000 的 apply-only 表接近，说明本 harness 没有改变 apply 计时口径。**但本轮主表的 `apply` 是在“每步后立即冷 isOpen”的流程里测的，apply 自身也会因缓存/JIT/内存状态变化而变慢**（如 `interior_put` 0.0469 vs 0.0087 ms、`door_close` 1.073 vs 0.515 ms、`wall_perblock_build` 508 vs 394 ms）。所以主表 `apply` 不要和旧 README 的 apply-only 值直接比速度；三列在同一流程内可比，重点是 `total` 与 `isOpen`。

## 5. 并行测量、安静复核与负载

- 并行战役：6 个子代理同时运行 `interior_cycle`、`shadow_cycle`、`door_cycle`、`box32/shell64 random + shell64 逐块外壳`、`shell200 逐块墙砌`、`shell200 逐块墙拆`；主代理同时跑 `shell200` 整批墙。并行结果保留在 `summary_parallel_wide.csv` / `raw/*`（无后缀）与 `logs`，用于对照。
- 并行负载对短操作影响很大：例如 `interior_remove` 的 `isOpen` p50 从安静 **25.19 ms** 变成并行 **39.97 ms**；`door_close` 从 25.49 → 39.23 ms；`shell64` 逐块拆 `isOpen` p95 从 0.407 → 1.001 ms。因此 21:36–21:40 在无其他 Java 进程时，对 9 个短用例做了**顺序安静复核**（`*__clean`，全部通过）；主表采用安静值。
- `shell200.wall_perblock_destroy` 无法短时间安静重跑（安静约 20 分钟）；它本身就是单次长跑：**前 4,000 步与并行 JVM 重叠，p50 36.45 ms；其余 35,204 步基本单独运行，p50 26.84 ms**；全 39,204 步合成 p50 27.14 ms。它的 `isOpen` 总计 1,223.26 s，整体结论不受前段负载影响（只会更保守）。
- 并行与安静的完整 wide 截面：`summary_parallel_wide.csv` vs `summary_all_wide.csv`。

## 6. 解释与下一步建议

1. **冷 `isOpen` 是当前真正的热路径成本**：闭群没有 open 贡献，必须扫完群成员才能确认 SEALED；`shell200` 7.76M 群约 25 ms/次；open 群也会扫到第一个开放贡献，具体时间取决于该贡献在成员遍历中的位置。缓存命中时 O(1)（0.0002 ms）。
2. **不是所有操作都触发冷扫描**：纯屏障、且不改变群规模/成员结构的路径（室内放块、逐块砌墙绝大多数步）复用旧 SEALED verdict；A+、开门/关门、阴影破/补、逐块拆墙、逐块外壳拆/搭都会让 verdict 失效或产生新群，必须支付扫描。实际“含 isOpen”的性能因此是**双峰**的：典型是缓存命中约 0.05 ms，或冷扫描约 25 ms，不能只报 apply。
3. **若目标要让每次编辑后都能立即拿到正确 isOpen**，优化点应是把群级 open 状态增量维护起来（例如随 A 变更维护每个群的 open 边界贡献数/首个 open 见证、分裂时按新群继承或重算、合并时合并计数），让 isOpen 在缓存失效后也能 O(1) 或接近 O(1) 返回；**不要**在每次编辑后调用 `boundaryOf` 完整物化 B（实测 150–170 ms/全组，慢于当前冷 isOpen 5–6 倍，比缓存命中慢 4–5 个数量级）。
4. **调用方可选策略**：如果业务能合并/延迟查询，或只查询真正关心的群（而不是所有新群），成本可摊薄；但对“每次改动都要立刻给 SEALED 结论”的安全路径，本轮测到的 `total` 才是应看的延迟。
5. 本轮范围：README 当前速览的 12 行 + `shell200` 整批墙（14 个子项）。`ROUND2_PERF_SUMMARY` 里 17 个官方形状的全量逐块/整批墙矩阵尚未在本轮重跑；若要把“逐个整批”扩成全部形状，可复用本 harness 按 shape 批量跑（尤其 `shell128` 的逐块拆墙预计是下一个长尾）。

## 7. 文件与复跑

- 口径与命令：[PROTOCOL.md](PROTOCOL.md)
- 汇总宽表：[summary_all_wide.csv](summary_all_wide.csv)；长表：[summary_all_long.csv](summary_all_long.csv)；并行对照：[summary_parallel_wide.csv](summary_parallel_wide.csv)
- 每样本 raw：[raw/](raw/)（132,696 行最终 + 并行对照）；每子项 summary：[summary/](summary/)；日志：[logs/](logs/)
- 审计：[AUDIT.txt](AUDIT.txt)；聚合脚本：[analyze.py](analyze.py)；源码：[src/IsOpenSplitBench.java](src/IsOpenSplitBench.java)、[src/OpenAudit.java](src/OpenAudit.java)、[src/ApplyControl.java](src/ApplyControl.java)（编译依赖 [bench-round2/Round2Bench.java](../bench-round2/Round2Bench.java)）
- 重新聚合：`python analyze.py`；重新跑全部：见 `PROTOCOL.md` §8。

> 环境：Windows 11，13th Gen Intel Core i5-1340P，16 logical CPUs；OpenJDK 21.0.4（Zulu），`-Xmx1g -XX:+UseSerialGC`；每 case 独立 JVM；引擎 `SealEngine.java` SHA-256 `31E58568…D206`，standalone jar `C85D464C…9747`。共享负载/GC/CPU 频率会带来波动；同一操作 `isOpen` 的 p95/p99 与总计比 p50 更能反映实际风险。
