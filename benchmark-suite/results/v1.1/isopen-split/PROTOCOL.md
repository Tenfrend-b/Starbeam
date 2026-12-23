# IsOpen 分离基准：口径与复跑

> 2026-12-23 · 本地、纯 Java 引擎（standalone），**未使用 Paper / 服务端 / tick / 事件桥 / 网络**。
> 本轮数据与代码仅保存在本地（本地提交），未推送、未更新远程 README。

## 1. 要回答的问题

旧性能表的 `applyChanges` 只包住变更维护本身，不含把新图变成可用的 `isOpen(g)` 结论。本轮对每个子项同时记录三种时间（单位 ns，报告换算 ms）：

1. `apply_ns`：**仅** `SealEngine.applyChanges(changes)` 的 wall time（与 Round2Bench 同口径，不含任何 query）。
2. `isopen_ns`：变更返回后，对所有当前 live group 逐个调用**冷** `SealEngine.isOpen(g)` 的累计 wall time。
3. `total_ns`：从 `applyChanges` 调用前到最后一个 `isOpen(g)` 返回的总 wall time。

此外把 `groupIds()` 的枚举时间单列为 `lookup_ns`；严格有 `total_ns = apply_ns + lookup_ns + isopen_ns`，所以 `total` 不只是两个数相加，还包含发现新 group 的成本。`lookup` 通常只有 0.0001–0.05 ms。

### “新的可用 isOpen 结论”指什么

`isOpen(g)` 是 per-group 的布尔判定。对一个操作后产生的新图，本轮要求对**全部 live group** 给出结论，而不是只查源点所在的某一个群：

- `result = SEALED` 当且仅当所有 live group 都 `isOpen(g)==false`；
- `result = OPEN` 表示至少一个群为 open；
- `result = NO_GROUPS` 表示当前 A 为空（例如逐块拆外壳的最后）。

这样，门洞关闭把一个群裂成两个群时，两个新群的结论都会在 `isopen_ns` 里付出；整面墙拆分同理。多数普通操作只有一个群，此时与查询源点群等价。

## 2. 缓存前提（重要）

- 每次测量前，先对当前全部 group 调一次 `isOpen`（`warmAll`），即**编辑前状态已经有过一次查询、`openValid` 缓存是热的**；然后施加变更，再测**变更后第一次** `isOpen`。
- 这符合持续查询的宿主：上一次编辑后已经问过 `isOpen`。单格循环中两个方向都记录，所以每个样本的编辑前状态自然由上一条样本的 `isOpen` 预热。
- 因此纯加屏障且不改变已有群规模的路径会复用旧 `SEALED` 缓存：`interior_put` 的 `isOpen` 只有 ~0.0002 ms，是引擎真实快路径，不是漏测。若编辑前缓存是冷的，该值会变成全群扫描；本轮不把该人为冷态作为主口径。
- 变更涉及 A+、分裂、合并、已有群的屏障改变时，相关群的 `openValid` 失效，`isOpen` 会冷却扫描成员，直到找到第一个 open 贡献（或确认全 closed）。这就是下表中 25–45 ms 级 `isOpen` 的来源。

## 3. `isOpen` 与“物化 B 外壳”的区别

当前引擎的 `SealEngine.isOpen(g)` **不会**调用 `boundaryOf(g)` 去完整构造 B_G；它沿群成员读每格贡献 `c(p)`（域外开放真空或非 A 的 PASSABLE 邻格），遇到 `c(p)>0` 立即返回 OPEN，否则扫完返回 SEALED。因此：

- 主表的 `isopen` 是**实际 API 调用**的时间；
- `boundaryOf(g)`（完整 B_G 物化、LongSet 去重、再统计 barrier/passable）是另外的诊断路径，见 `BoundaryDiagnostic` 表 / `logs/open_audit_boundary.log`；
- 不要把旧文档的 `boundaryOf` 0.17–0.6 s 与 `isOpen` 的 25–45 ms 混为同一指标。

## 4. 运行环境与制品

- 机器：Windows 11，13th Gen Intel Core i5-1340P，16 logical CPUs，16 GB 物理内存（与旧公开数据同机）。
- 运行时：OpenJDK 21.0.4（Zulu），`-Xmx1g -XX:+UseSerialGC`，每个 case 独立 JVM。
- 引擎：`dist/Starbeam-1.1-standalone.jar`，SHA-256 `C85D464C5EEBAF8449BE631A9711D4A0642B6304D445EDB744264A9C5E909747`；其中 `SealEngine.java` 为最终 1.1 版，SHA-256 `31E585687CEB82BD69CDE2E840C839E3CF665F5AB06F458DFB472CE5CC91D206`。
- 场景定义原样复用 `bench-round2/Round2Bench.java` 的 `buildGeoms()/fromGeom()`（official 17 几何；`shell200` 208³、A=7,762,392、墙 39,204、门/阴影为同一批定义的坐标；`shell64` 80³、A=238,328；`box32` 48³、A=32,768）。
- 代码：`src/IsOpenSplitBench.java`（新增）、`bench-round2/Round2Bench.java`（不修改，仅复用）；`classes/` 为编译产物。
- 所有原始样本：`raw/*.csv`（每样本一行 ns 与检查列）；汇总 `summary/*.csv`；日志 `logs/*.log`（PowerShell Tee 为 UTF-16LE）。

## 5. 各子项的精确定义

### 5.1 README 当前速览的六行（`shell200`，n=1000/操作，warmup=300 循环，另起全新基线测量）

- `interior_put`：`baseline -> barrier(interiorCell)`，A−1，预期所有群 SEALED；随后恢复 passable 后再循环。
- `interior_remove`：`baseline -> barrier(interiorCell) -> passable(interiorCell)`，A+1，预期所有群 SEALED；随后再放回 barrier。
- `shadow_break`：`baseline -> passable(breakCell)`，外壳面心挖一格（阴影列 198 格失去 A；仍是一个群，但 open），预期 open group 数 = 1；随后补回 barrier。
- `shadow_repair`：`... -> barrier(breakCell)`，A+ 恢复 198 格阴影；预期群 SEALED；随后再挖。
- `door_open`：先 untimed 一次批砌整面墙（39,204 barrier），然后 `passable(door)`，A+ 1 使两个大群合并；预期合并后群 SEALED；随后关门。
- `door_close`：`... -> barrier(door)`，A−1 使大群分裂为 2 群；预期 2 群均 SEALED；随后开门。
- 测前对每方向在单独的 baseline engine 上做 300 循环 warmup（`Round2Bench.warmup()` 另先执行）；计时前重建全新 baseline。

### 5.2 逐块 / 随机（README 其余六行）

- `shell200.wall_perblock_build`：baseline 后按 `sh.wall` 顺序逐格放 barrier，共 39,204 步；每步记录并测 isOpen；末态 A=a0−W，groups=2，全部 SEALED；`verify()` 通过。
- `shell200.wall_perblock_destroy`：baseline → untimed 整批砌墙 → untimed 开门/关门（沿用 Round2Bench.perBlockWall 的中间态）→ 按 `sh.wall` 顺序逐格拆，共 39,204 步；末态回到 baseline A=a0，groups=1。
- `box32.random_place`：n=1500，完全沿用 Round2Bench.longRun(seed 0xC0FFEE01) 的随机 `aCells` 序列（以 A− 放置为主，少量 A+ 恢复），每一步测 isOpen。
- `shell64.random_place`：n=600，seed 0xC0FFEE02，同上（全部为 A− 放置）。
- `shell64.shell_perblock_build`：从全 PASSABLE 空图 `resetAllPassable()` + `rebuildIndexFromMap()` 开始，按 `sh.barriers` 顺序逐格放外壳，共 23,064 步；每步测 isOpen；末态 A=238,328、groups=1；`verify()` 通过。
- `shell64.shell_perblock_destroy`：同一 build 流程 untimed 完成后，按 `sh.barriers` 逆序逐格拆，共 23,064 步；每步测 isOpen；末态 A=0、groups=0；`verify()` 通过。

### 5.3 整批（shell200，30 轮 + 3 轮 untimed warmup）

- `wall_batch_build`：baseline 上一批 `applyChanges` 放进全部 39,204 块墙 barrier；测 isOpen（2 群）；
- `wall_batch_break`：随后 untimed 开门/关门（与 Round2Bench.fastCycles("batch") 同中间态），再一批放入 39,204 个 passable 拆墙；测 isOpen（1 群）；每轮回到 baseline。
- 记录数 n=30（每轮 build/break 各一个样本）。

## 6. 正确性 / 审计

- 非 shell64 生命周期的所有样本都带 `expected_open`：`shadow_break` 预期 1，其余预期 0；`correct` 必须 true。
- 原始 CSV 每行检查：`total_ns = apply_ns + lookup_ns + isopen_ns`；`cached_after == groups`（所有 group 在 isOpen sweep 后都已缓存）；`open_samples` 与 `expected_open` 相符。
- 每个 case 结束调用 `e.verify()`，并检查末态 A/groups（build 末 A=a0、拆完 A=0、逐块墙末 A=a0−W 等）。
- `shell64` 逐块外壳 build/destroy 的 open 状态数随步骤变化，主 benchmark 中标 `expected_open=variable`；另由 `OpenAudit --mode shell64` 逐步用 `boundaryOf(g).passable>0`（不经过 c(p) 缓存）对拍每个 `isOpen(g)`，见 `open_audit_shell64.log`。
- `OpenAudit --mode boundary` 对 shell200 9 个代表态另外测量完整 B_G 的 `boundaryOf` 时间及 passable 对拍，见 `open_audit_boundary.log`。
- 独立重算：`python analyze.py` 从 raw ns 重算每个分位（nearest-rank，`ceil(q*n)-1`）并逐项比对 Java summary；结果在 `AUDIT.txt`。

## 7. 并行 / 负载说明

- 这一批按用户要求用 6 个子代理**同时**运行：`interior_cycle`、`shadow_cycle`、`door_cycle`、`box32/shell64 random + shell64 逐块外壳`、`shell200 逐块墙砌`、`shell200 逐块墙拆`；主代理同时跑 `shell200 整批墙`。并行结果保留在无后缀的 `raw/`、`summary/`、`logs/` 与 `summary_parallel_wide.csv`。
- 六个单格用例与逐块墙拆在 21:15–21:17 期间与多台 JVM 并发；`wall_perblock_destroy` 是长尾（约 20.5 分钟），其他 JVM 结束后主要单独运行（前 4,000 步 p50 36.45 ms，其余 35,204 步 p50 26.84 ms，全量合成 p50 27.14 ms）。
- 共享负载会抬高微秒级 `apply` 与部分 `isOpen`；因此 21:36–21:40 在无其他 Java 进程时，对 9 个短用例按同一参数做了**顺序安静复核**，写入 `*__clean.*`，主报告采用安静值；并行值保留作对照。**旧安静数据的绝对 apply 微秒值不应与本轮并行值直接相减。** 旧式 apply-only 对照（无 isOpen）见 `logs/apply_only_control.log` 与 `src/ApplyControl.java`。
- 绝对数字只代表本机、本引擎、本轮负载；同一操作不同次 `isOpen` 因“第一个 open 贡献在成员遍历中的位置”而天然有方差，尤其 OPEN 状态（见 p95/p99 与总计）。

## 8. 复跑命令

```powershell
cd "C:\Users\tenfr\Documents\deepseek-harness\第四工作区\starbeam-project\starbeam"
# 编译（依赖 dist\Starbeam-1.1-standalone.jar 与 bench-round2\Round2Bench.java）
javac -encoding UTF-8 -cp dist\Starbeam-1.1-standalone.jar -d benchmark-suite\results\v1.1\isopen-split\classes `
  benchmark-suite\results\v1.1\bench-round2\Round2Bench.java `
  benchmark-suite\results\v1.1\isopen-split\src\IsOpenSplitBench.java `
  benchmark-suite\results\v1.1\isopen-split\src\OpenAudit.java

# 单 case（默认 n / warmup 按 op 取协议值；输出 raw/summary/logs）
powershell -NoProfile -ExecutionPolicy Bypass -File benchmark-suite\results\v1.1\isopen-split\run-case.ps1 -Case shell200.interior_cycle
powershell -NoProfile -ExecutionPolicy Bypass -File benchmark-suite\results\v1.1\isopen-split\run-case.ps1 -Case shell200.shadow_cycle
powershell -NoProfile -ExecutionPolicy Bypass -File benchmark-suite\results\v1.1\isopen-split\run-case.ps1 -Case shell200.door_cycle
powershell -NoProfile -ExecutionPolicy Bypass -File benchmark-suite\results\v1.1\isopen-split\run-case.ps1 -Case shell200.wall_perblock_build
powershell -NoProfile -ExecutionPolicy Bypass -File benchmark-suite\results\v1.1\isopen-split\run-case.ps1 -Case shell200.wall_perblock_destroy
powershell -NoProfile -ExecutionPolicy Bypass -File benchmark-suite\results\v1.1\isopen-split\run-case.ps1 -Case shell200.wall_batch_cycle
powershell -NoProfile -ExecutionPolicy Bypass -File benchmark-suite\results\v1.1\isopen-split\run-case.ps1 -Case box32.random_place
powershell -NoProfile -ExecutionPolicy Bypass -File benchmark-suite\results\v1.1\isopen-split\run-case.ps1 -Case shell64.random_place
powershell -NoProfile -ExecutionPolicy Bypass -File benchmark-suite\results\v1.1\isopen-split\run-case.ps1 -Case shell64.shell_perblock_build
powershell -NoProfile -ExecutionPolicy Bypass -File benchmark-suite\results\v1.1\isopen-split\run-case.ps1 -Case shell64.shell_perblock_destroy

# 审计
java -Xmx1g -XX:+UseSerialGC -cp "benchmark-suite\results\v1.1\isopen-split\classes;dist\Starbeam-1.1-standalone.jar" dev.starbeam.engine.OpenAudit --mode boundary
java -Xmx1g -XX:+UseSerialGC -cp "benchmark-suite\results\v1.1\isopen-split\classes;dist\Starbeam-1.1-standalone.jar" dev.starbeam.engine.OpenAudit --mode shell64
java -Xmx1g -XX:+UseSerialGC -cp "benchmark-suite\results\v1.1\isopen-split\classes;dist\Starbeam-1.1-standalone.jar" dev.starbeam.engine.ApplyControl
python benchmark-suite\results\v1.1\isopen-split\analyze.py
```
