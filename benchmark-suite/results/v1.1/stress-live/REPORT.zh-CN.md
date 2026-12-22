**简体中文** | [English](REPORT.md)

# Starbeam 1.1 —— Paper 实机高负载压力、缺失形状覆盖、快否定 / Path-B 与耦合/独立模式对比报告

- **日期 / 时区**：2026-12-21，Asia/Shanghai（时间戳均为本地时间）。
- **负责人**：`paper-stress` 子代理（主导：root）。工作目录 `starbeam-project/benchmark-suite`。
- **服务器副本（新建、自有）**：`servers/paper-stress/**` —— 从 `servers/paper-starbeam` 干净复制（无旧世界、日志或 Starbeam 数据）。游戏端口 **25580**，RCON **25579**，密码 `<redacted-local-test-password>`。`servers/paper-starbeam` 仅被读取/复制，从未修改。
- **产出**：`results/v1.1/stress-live/**`（本报告、`csv/`、`logs/`、`scripts/`、`bridge-src/`、`standalone/`、`final-Aplusfix-3A9582/`、`pre-Aplusfix-19-00/`、`smoke-current-jar/`、`dryrun-candidate-8065/`）。
- **无提交；未修改 `starbeam` 源代码/文档/pom。** 引擎/插件/独立版产物由 `engine-opt` / `standalone-core` / `lead` 构建；本代理只把最终 jar 安装到自己的服务器副本中并运行。

## 0. 摘要（TL;DR）

**最终引擎 = A+ 修复后的 Path B + fastNegation + stream（SealEngine SHA `31E58568…D206`，172 项测试全绿）。** 在自有服务器副本上以 **Paper 1.20.1 / JDK 17、2 GB 堆**实测：全新平坦世界、与几何 JSON 逐项精确一致的 17 形状桥接 `SBStress`、RCON 监视器 + 逐 tick 监视器 + 独立 oracle。

| # | 项目 | 最终引擎上的结果（`3A958206…`，19:31:24 jar） |
|---|---|---|
| 1 | `bench all`（17 形状 × 基线 + 6 次开/关切换 + 批量 K=256 + dumbbell 堵块 ×5 + clear） | **17/17 形状 OK，282 行，0 个 `ok=false`**；基线：小房间总计 15–47 ms，box32 107 ms，shell64 774 ms，shell128 5,541 ms，shell200 24,370 ms；clear：shell64 708 ms，shell128 5,213 ms，shell200 19,407 ms；单次切换等待 ≈15 ms（10 Hz 监视器下；无监视的 `step` 中为 2–3 ms）；批量 K=256 等待 15–93 ms |
| 2 | 增量 `step`（每操作构建一层，逐次等待；按相反顺序拆除） | **17/17 构建 SEALED 且群/A 符合预期，拆除后为空；共 1,208 次分层操作**；shell64 构建 437 ms / 拆除 434 ms（最大等待 221/77 ms）；shell128 3,315 / 3,017 ms（最大 2,526/1,940 ms）；shell200 13,577 / 9,035 ms（最大 11,754/6,977 ms —— 关闭/打开 7.76M 格的群）；dumbbell 从 1 群变为 2 群再回到空 |
| 3 | `kbatch` K 扫描，每操作等待（顶面 K 格打开 → 关闭） | shell128 K=256/512/1024/2048：打开 60.6/31.2/81.7/174.3 ms，关闭 18.1/40.7/96.0/232.3 ms；shell200：打开 153.7/71.3/147.9/329.5 ms，关闭 33.9/78.3/179.2/484.1 ms；**每个操作 oracle 均 OK** |
| 4 | `heavy` = 重复的等待式重型操作，各 90 s | **shell128 K=512：602 次操作**；打开 p50 66.1 ms（均值 63.4，p95 89.5，最大 126.6），关闭 p50 52.3 ms（均值 53.4，p95 72.7，最大 102.9）；**shell200 K=1024：204 次操作，每一次都 >123 ms**；打开 p50 275.2（均值 311.9，p95 655.5，最大 722.3），关闭 p50 267.2（均值 318.6，p95 594.9，最大 637.7）；每次操作后 oracle 均 OK（604/604 行） |
| 5 | `flood` = 180 s 内**每 tick**切换 shell200 的 512 个顶部格，不等待 | **180.03 s 内 3,617 次操作 / 1,851,904 次编辑（≈20 ops/s，TPS 最低 19.7）**；**pending 最大 39,203；队列始终 0/1024；accepted +25 批（2,762→2,789）；coalescedSubmits +24；deferredTicks +7,229；重复 +1,069,741；slowEpisodes 23；maxDefer 19,344 ms**；排空 18,353 ms；最终 `A=1,854,072`，OPEN，1 群 —— **顶面 oracle OK**，随后 `repair`（29,840 个孔洞）→ SEALED `A=7,762,392`，再 `clear` → A=0 |
| 6 | `pauseflood` = 暂停 runtime → 45 s 每 tick 编辑 K=256 → 恢复 | 暂停中：**pending 39,203**，accepted 2,793/applied 2,792，`quiescent=false`，`backlog=true`，deferredTicks +1,816，重复 +192,733，slowEpisodes；恢复 → **排空 2,499 ms**（一个合并批 1,362 ms + 一个 468 ms 的批），队列 0，accepted==applied==2,794，最终 `A=7,163,244` OPEN 1 群 —— oracle OK；repair → SEALED；clear → A=0 |
| 7 | **长墙**（单块室内墙，每 tick 1 个屏障，每块后验证查询） | **shell64 宿主，62×62 墙：3,844 次放置（192.3 s，等待 p50 15.27 ms，仅闭合分裂时最大 61.05 ms）+ 3,844 次单块移除（192.4 s，最大 17.79 ms）—— 每一块都精确（SEALED，group_size = 234,484+k；0 个不匹配），auditdeep OK/MATCH。** shell128 126×126 在 A 上启动（1,154/15,876 块精确）后为安装最终 B 而停止；未完成 —— shell64 墙 + shell200 7.76M 压力测试覆盖了长墙要求（§4.8） |
| 8 | watchdog / 卡死 | **28 例最终核心运行（19:33–19:48）期间 0 次 Paper watchdog 线程转储、0 次 "Can't keep up"、0 次关服**；`max-tick-time=60000` 从未接近：flood/heavy 中 tick 间隔 p50 47 ms（TPS 最低 19.7 / 20.0） |
| 9 | 正确性 | 插件独立的顶面 / 墙 oracle 对每个被检查状态均 OK；`/starbeam selftest` 在空世界上 **8/8 PASS**；`/starbeam auditdeep` 在空世界、shell200 SEALED（7.76M A，异步 15.1 s）、墙状态及 clear 之后均返回 `verify=OK partitionVsBfsOracle=MATCH`；最终世界清空至 A=0/groups=0 |
| 10 | 负责人修复后的诊断 | `SealEngine.statsLine()` 原本是 `synchronized`，在 shell200 apply 期间阻塞主线程的 `/starbeam status`（19:00 jar 上为 10–19 s → watchdog 预警）。在 `3A9582` 上：**status 调用 p50 1.0 ms / p95 14.8 ms / p99 21.1 ms，180 s flood 中 2,552 次调用仅 4 次 >50 ms（最大 1,115 ms）**，而 worker 批次耗时 0.2–19.3 s；**0 次 watchdog 转储**。残余问题：当异步 `auditdeep` 持有引擎监视器时，`/starbeam status` 仍可能等待（A 探针：等待 2.8 s / 11.9 s，一次 10 s 预警）。**最终 B jar `F910CD9E…`** 增加了审计进行中快照 + 审计 ack（确认）：**确认 4.5 ms，13.94 s 审计期间 280 次 status 轮询：p50 1.3 / p95 2.2 / 最大 5.9 ms，0 次 watchdog，日志 `auditDeep: verify=OK partitionVsBfsOracle=MATCH`**（§4.9.2） |
| 11 | 耦合 vs 独立 | 独立版（最终版，同一引擎）对小房间的完整构建**快 10–30×**（仅引擎，无世界/事件/tick），在大壳上相当（shell200 13.48 s vs Paper 等待 23.99 s）；Paper 单格切换 ≈ 15 ms（1 tick + 桥接）vs 独立版 1.0–2.4 ms；详见 §5 |

测量了两个 1.1 引擎版本并分别保留：**pre-A+-fix 19:00:30 jar `BED3C124…`**（归档于 `pre-Aplusfix-19-00/`）与**最终 A+ 修复 jar `3A958206…`**（本报告的主要数据，`final-Aplusfix-3A9582/` + `csv/`）。最终 **B jar `F910CD9EA8AD80F20DCD57CA6A4016E6BCE6383ABF1C9F6CDD76A8173C33DEF4`**（395,288 B，19:55:01）与 A 的区别**仅在于 Paper 诊断**（引擎字节相同，SealEngine `31E58568…D206`）；其简短验证见 §4.9.2。

## 1. 环境、最终产物与配置

| 项目 | 值 |
|---|---|
| OS / CPU / RAM | Windows 11 x64；共享的 16 逻辑 CPU 机器（其他代理当时也在并发构建/运行） |
| Java | `C:\Program Files\Java\jdk-17\bin\java.exe`，HotSpot 17.0.9+11-LTS-201 |
| Paper | `paper-1.20.1-196.jar`（42,330,582 B），git-Paper-196（MC 1.20.1），离线模式，平坦世界，view-distance 4，simulation-distance 4，`max-tick-time=60000`，watchdog 预警 10 s / 每 5 s |
| JVM 参数 | `-Xms1G -Xmx2G -jar paper-1.20.1-196.jar nogui`（与 1.0 / 1.1 实机冒烟运行相同的 2 GB 堆） |
| **最终引擎 jar（A，主矩阵）** | `starbeam-paper/target/Starbeam-1.1.jar` —— **395,017 B，19:31:24，SHA256 `3A958206015C0164AA7C3C6FFAB55A7FEC2119BB1515BC08674F5391D7BA9802`**；SealEngine.java SHA256 `31E585687CEB82BD69CDE2E840C839E3CF665F5AB06F458DFB472CE5CC91D206`（181,346 B）；172 项测试全绿（engine 107，standalone 20，bridge 20，paper 4，core 9，reference 12）。安装后的文件哈希在服务器中再次核对（`plugins/Starbeam-1.1.jar`）。 |
| **最终 B jar（仅诊断差异）** | **395,288 B，19:55:01，SHA256 `F910CD9EA8AD80F20DCD57CA6A4016E6BCE6383ABF1C9F6CDD76A8173C33DEF4`**；引擎与独立版字节与 A 相同（SealEngine `31E58568…D206`）；仅 Paper 诊断：审计进行中快照（审计期间 status/regions 永不等待引擎锁）+ `/starbeam audit|auditdeep` 立即 ack `cmd.audit.started`，异步结果记入日志（`auditDeep: verify=OK …`）并发送给发送者。 |
| 更早的 jar（仅参考） | 19:00:30 `BED3C124…` = Path B + 快否定，**pre-A+-fix**（归档于 `pre-Aplusfix-19-00/`）；18:42:52 `8065ECDB…` = fast-negation/stream，pre-Path-B、pre-A+-fix（dry run，`dryrun-candidate-8065/`）；13:40:34 `846359A1…` = 与 `results/v1.1/live-smoke` 相同（仅冒烟，`smoke-current-jar/`、`current-jar-reference-wall-shell64/`） |
| SBStress 桥接 | `plugins/SBStress.jar` —— **44,612 B，SHA256 `2B71DFC8E593C7A662E393A3D98809131082B6CE84ACB6DCD2565977424E1DBD`**（最终版，含非阻塞 `waitDrained` + `auditdeep` 捕获）；源码 `bridge-src/SBStressPlugin.java`；用 JDK 17 针对 `paper-api-1.20.1` + 已安装的 Starbeam jar 编译。更早的冒烟/对照使用 42,665 B `F758BAB8…` / 42,6xx `976A563E…`（两者仅在 drain 轮询与 auditdeep 命令上不同）。 |
| Starbeam 配置 | `regions.mode=multi`，preload，区域 `bench` 世界 `world` 原点 `(-8,-64,-8)` 大小 `224×320×224`；`policy.mode=barrier-list`，`barrier-list=[GLASS, STONE]`（加入 STONE 只是为了让 `/starbeam selftest` 的 STONE 房间通过；平坦世界基线屏障格无论哪种情况均为 0）；`test.center=(100,100,100)`；`runtime.queue-capacity=1024`；`runtime.coalesce-window-ms=250`；归档启用；`debug.auto-audit=true` |
| 世界 | 为最终运行全新生成（启动前删除 `world/`）；所有测试几何由 SBStress 以 `Block.setBlockData(data, false)` 构建，世界坐标 = 区域原点 + 设计坐标 + 每形状偏移 |
| **最终独立版** | `Starbeam-1.1-standalone.jar` **381,733 B，19:31:21，SHA256 `C85D464C5EEBAF8449BE631A9711D4A0642B6304D445EDB744264A9C5E909747`**；引擎 SealEngine `31E58568…D206`（与最终 A/B 相同）；`standalone-geometries.csv` 19:37:05，29,446 B，SHA256 `CA8744A59C2D270CDB7AE82697711E49B17C646A0D036196F3253D091628A9D3`，179 行，17/17 OK，0 错误；R512 极端（开放世界主场景 + 实心岩石对照）在 `standalone/` 中（另见 §5.4）。 |

服务器仅由 `scripts/server_ctl.ps1` 启动/停止（经认证的 RCON `stop` → 优雅输出 "Stopping server / All dimensions are saved / Closing Server"，并核实 JVM 退出）。各阶段之间没有遗留 Java 服务器进程；最终服务器在末尾被优雅停止（§9）。

## 2. 新桥接 `SBStress` —— 几何精确的 worker、oracle 与监视器

### 2.1 为什么需要新桥接

`SBBench.jar` 只认识一小组固定形状，且其房间使用完整外层壳（屏障 = 所有外层格，例如 box5 = 218 个屏障格），与内核 harness 及独立 CLI 使用的 17 个基准几何（仅表皮屏障，例如 box5 = 150）不同。它也没有高频、暂停、墙、审计或逐 tick 监视命令。因此 `SBStress` 重新实现了 `benchmark-suite/harness/src/main/java/bench/Geometry.java` 中的几何定义（完全一致：设计坐标，skin = 内部格的非内部 6 邻格，barrier = skin ∪ plugs，top-facing skin = 其下方格为内部格的 skin 格，按到 source 的 xz 距离排序；每形状 source 来自 `geometries.json`），并增加了压力场景。`SBBench.jar` 已从 `servers/paper-stress` 移除。

### 2.2 几何精确性

对每个形状的 `(interior, barrier, plugs, topSkin, source, topCenter)` 都与 `geometries.json` / `Geometry.java` 做了核对；`makeShape` 在计数不匹配时抛出异常。17 个形状全部实际构建并验证。`world = (-8 + ox + x, -64 + oy + y, -8 + oz + z)`，每轴 `o = 3 − min(interior)`；source 为区域原点 + 域内 source（例如 shell200 `(93,37,93)`），与 `geometries.json` 一致。

| 形状 | 内部格 | 屏障（表皮+堵块） | topSkin | 基线群 / A / 源群 |
|---|---:|---:|---:|---|
| box5 | 125 | 150 | 25 | 1 / 125 / 125 |
| box8 | 512 | 384 | 64 | 1 / 512 / 512 |
| box10 | 1000 | 600 | 100 | 1 / 1000 / 1000 |
| box12 | 1728 | 864 | 144 | 1 / 1728 / 1728 |
| box16 | 4096 | 1536 | 256 | 1 / 4096 / 4096 |
| box18 | 5832 | 1944 | 324 | 1 / 5832 / 5832 |
| box32 | 32768 | 6144 | 1024 | 1 / 32768 / 32768 |
| hall_x | 3087 | 1862 | 441 | 1 / 3087 / 3087 |
| hall_y | 3087 | 1862 | 49 | 1 / 3087 / 3087 |
| hall_z | 3087 | 1862 | 441 | 1 / 3087 / 3087 |
| sphere9 | 3071 | 918 | 253 | 1 / 3071 / 3071 |
| utube | 675 | 912 | 153 | 1 / 675 / 675 |
| net4 | 2808 | 2208 | 504 | 1 / 2808 / 2808 |
| dumbbell | 1793（1784 可通行 + 9 个堵块） | 1199 | 275 | 2 / 1784 / 892 |
| shell64 | 238328 | 23064 | 3844 | 1 / 238328 / 238328 |
| shell128 | 2000376 | 95256 | 15876 | 1 / 2000376 / 2000376 |
| shell200 | 7762392 | 235224 | 39204 | 1 / 7762392 / 7762392 |

说明：移除 9 个 dumbbell 堵块后，这些格子重新可通行且星封，因此合并后的群是整个内部 **1793**（实机核对）；最初预期 1784 是本 harness 的 bug（已修复）。1.0 的 `SBBench` 历史使用不同的（全壳）形状族，仅作粗略的 1.0 参考（§6）。

### 2.3 命令（`/sbstress …`，RCON / 控制台；worker 线程从不阻塞主线程）

| 命令 | 作用 |
|---|---|
| `bench <all\|names> [cycles] [batchK]` | 基线构建 → `cycles`× topCenter 开/关 → `min(batchK, topSkin)` 的批量打开/恢复 → dumbbell 堵块合并/分裂（×min(cycles,5)）→ clear；断言 A/群/源群；任一形状失败即标记本次运行 FAILED |
| `kbatch <shape> <k1,k2,...> [cycles]` | 基线后对 K 个顶面格打开 / 关闭（K 个最近的 top-skin 格，排除 source 列），每次后等待；记录 `lastApplyMs`，做 oracle 检查 |
| `heavy <shape> <seconds> <k>` | 基线后重复 K 格打开→等待→关闭→等待循环 `seconds` 秒；记录每次操作的等待/总耗时，并在每次操作后验证顶面 oracle |
| `flood <shape> <seconds> <k>` | 基线后，一个主线程任务在 `seconds` 秒内**每 tick** 切换 K 个 top-skin 格，不等待；worker 排空、验证 oracle、写摘要；留下已验证的混合状态供 auditdeep/repair 使用 |
| `pauseflood <shape> <seconds> <k>` | 同上，但在循环前执行 `/starbeam runtime pause`，循环后恢复（+1.5 s 暂停观察）；记录暂停中快照、恢复时间与排空 |
| `wall <W> [host] [teardown]` | 先构建宿主 box/shell，再在 mid-x 处构建 1 格厚的内部墙 `W×W`，**每次操作一个屏障格**（等待 revision；每块后查询源群大小；预期 A=interior−k，源群 SEALED）；可选按相反顺序逐块拆除；验证最终 2 个群的大小 |
| `step <shape> [axis\|auto] [wait\|burst]` | 每操作增量构建一个几何层（auto 轴：box/shell/sphere/hall_y 用 y，hall_x/utube/net4/dumbbell 用 x，hall_z 用 z），逐层查询，验证最终基线状态；按相反顺序逐层销毁，验证 A=0；`burst` = 每 tick 一层，最后排空一次 |
| `auditdeep [label]` | 通过代理发送者派发异步 `/starbeam auditdeep`，等待其结果行，同时每 100 ms 轮询 `/starbeam status`（`auditdeep-status.csv`），写入 `auditdeep.txt`，除非 `verify=OK partitionVsBfsOracle=MATCH` 否则失败 |
| `repair <shape>` | 重新封闭当前所有 AIR 的 top-skin 格（批量 A+），等待排空，验证 SEALED/A=interior |
| `clear` | 移除所有被跟踪的屏障块，等待排空，验证 A=0/groups=0 |
| `status` / `stop` | 转交 `/starbeam status` / 请求中止 |

编辑发生在主线程（有节奏的操作使用 `callSyncMethod`；flood 使用逐 tick 任务）。`notifyBlocksChanged` 是文档记载的外部插件路径（与 Bukkit 事件相同的 `StarbeamListener`/`SyncCoalescer`）。`/starbeam runtime` 用于 `waitDrained` 内的非阻塞状态轮询（见 §4.9）；`/starbeam status` 用于 quiescent 检查点上的完整 A/群快照。

### 2.4 独立 oracle（不是引擎自身的审计）

- **顶面列 oracle**（box/shell 形状；用于 `kbatch`、`heavy`、`flood`、`pauseflood`）：根据插件跟踪的 top-skin 网格世界状态，计算 GLASS 顶部列的 2D 4 连通分量 → 预期 A = Σ|comp|×height，逐分量判定（若某 4 邻列是 AIR 则 OPEN）与大小；比较 `api.groups()`（判定+大小）、`RegionInfo.airCount()` 与 `query(source)`（判定、a、groupSize）。开放群仍可能包含 A：围绕（而非穿透）source 列的孔洞会隔离该列 → `a=true`，`groupSize=height`；已精确建模。开放群的 `groups()` 大小等于其 A 大小（已确认）。
- **墙 oracle**：在闭合块放置前 A=interior−k，有一个 SEALED 群；放置后 A=interior−wallCells，有两个 SEALED 群，大小恰为 `leftLayers×H×W` 与 `rightLayers×H×W`。
- **引擎自身的 oracle**：`/starbeam auditdeep`（`verify=OK partitionVsBfsOracle=MATCH`）；空世界上的 `/starbeam selftest`（8 项检查）。
- **世界跟踪**：`worldGlass`/`worldStone` 集合随每次编辑维护；`clear`/`repair` 验证空/封闭，因此丢失或残留的编辑无法悄悄通过。

### 2.5 监视

- **RCON 监视器**（`scripts/monitor.py`，0.5–10 Hz）：`/starbeam status` → CSV，含 status/accepted/applied/queue/batches/overloads/resyncs/lastApplyMs/A/groups/quiescent/coalesce（pending/peak/enqueued/duplicates/flushes/deferredTicks/coalescedSubmits/rejectedAttempts/retriedKeys/discarded/slowEpisodes/maxDefer/avgDefer/backlog）+ `call_ms`。修复前的对照运行使用了 `/starbeam runtime` 变体（`scripts/monitor_runtime.py`，`monitor_kind="runtime"`）；在修复后的 jar 上，status 监视器本身在 worker 批次期间是安全的（§4.9）。
- **Tick 监视器**（插件，每 tick）：`tick.csv` = 墙钟 tick 间隔、Paper `getCurrentTick()`、`getAverageTickTime()`、最近一次 tick 时间、TPS 1/5/15。
- **Paper 日志**（`logs/server-console-final.log`）：搜索 `has not responded`、`Can't keep up`、`Watching Server`、`Thread dump`、`Exception`、`ERROR`、`out of memory`、合并窗口警告。`max-tick-time=60000`。
- **RCON 存活**：监视器持续采样；每个 post 命令都有应答；卡死会表现为 TIMEOUT 标记 / 缺少响应。

### 2.6 脚本（`scripts/`）

`server_ctl.ps1`（start/stop/status，复制 jar 并记录 SHA）、`rcon_stop.py`、`rconlib.py`（Source RCON + 状态解析器）、`rcon_cli.py`、`monitor.py`、`monitor_runtime.py`、`run_matrix.py`（`smoke`、`quick`、`control-no-status`、`final-core`、`final-wall`、`final-wall-200`；启动监视器、发送用例、等待 DONE/FAILED、复制产物、执行后置步骤 —— `sbstress …` post 会等待 DONE 并复制其 `auditdeep.txt`）、`probe_audit_status.py`、`test_async_audit.py`、`analyze.py`（`--csv-dir`，写入 `analysis-output*.txt` + `comparison-paper-vs-standalone.csv`）。

## 3. 最终 jar 运行协议

| 阶段 | jar | 时间 | 内容 |
|---|---|---|---|
| 冒烟 / 参考 | 13:40:34 `846359A1…` | 18:20–18:39 | 在上一版实机冒烟 jar 上验证 SBStress：全部 17 形状 bench、kbatch、heavy、15 s flood、pause、steps、burst、box32 墙 + shell64 62×62 墙、插件 bug 修复（`NOTES-smoke-13-40-jar.md`、`smoke-current-jar/`、`current-jar-reference-wall-shell64/`） |
| dry run | 18:42:52 `8065ECDB…` | 18:44–18:45 | 在 pre-Path-B 候选上 44 s 内完成 `bench all 3 256`（`dryrun-candidate-8065/`） |
| **pre-A+-fix** | 19:00:30 `BED3C124…` | 19:02–19:22 | 完整 28 例 `final-core` + `control-no-status`（runtime 监视器 flood 120 s + heavy 60 s）+ 审计探针 → 归档于 `pre-Aplusfix-19-00/` |
| **最终 A**（本报告的引擎数据） | **19:31:24 `3A958206…`** | **19:33:12–19:48:32** | 全新世界；`preflight`（status、auditdeep、selftest、auditdeep），然后 28 例：bench-all → 17 次 step → kbatch shell128/shell200 → heavy shell128 90 s K=512 → heavy shell200 90 s K=1024 → flood shell200 180 s K=512 → audit/repair/audit/clear → pauseflood shell200 45 s K=256 → audit/repair/audit/clear。28 例全部 DONE；`run-log-final.json`、`rcon-transcript-final.log`、`final-Aplusfix-3A9582/` |
| **最终 A —— 墙** | 19:31:24 `3A958206…` | 19:56–20:03 | 19:53 全新重启；`wall 62 shell64 teardown`（3,844 次构建 + 3,844 次拆除）→ auditdeep OK → clear OK；`wall 126 shell128` 于 20:02:51 启动，达到 1,154/15,876 块精确，随后为安装 B 被有意停止（§4.8） |
| **最终 B 验证** | **19:55:01 `F910CD9E…`** | 20:04:34–20:07:19 | 安装 B（sha 在 plugins/ 中校验），全新世界；`probe_audit_status_B.py`：SEALED shell200 → `/starbeam auditdeep` ack 4.5 ms + 20 Hz `/starbeam status` 轮询（280 次调用，最大 5.9 ms）+ 日志结果 13.94 s OK/MATCH；`bench` 子集（5 形状）、`step shell64`、`step dumbbell`、`selftest` 8/8、`sbstress auditdeep empty` —— §4.9.2 |

最终 A 运行时间线（墙钟）：preflight 19:33:12–19:33:23；bench-all 19:33:23–19:34:53；steps 19:34:54–19:37:01；kbatch 19:37:01–19:37:29；heavy 19:37:30–19:41:07；flood 19:41:09–19:45:27；repair/audit/clear 19:45:27–19:46:18；pauseflood 19:46:19–19:47:44；repair/audit/clear 19:47:44–19:48:32。用例时间合计 897.6 s。19:33–19:48 期间只有 `/starbeam auditdeep` 的 post 立即返回（异步；B 之前结果无法经 RCON 看到）—— 审计在后台运行；其正确性由专门的 `sbstress auditdeep` 探针（B）与插件 oracle 覆盖；修复后的 auditdeep 结果见 §4.9。

## 4. 结果 —— 最终 A jar（`3A958206…`，SealEngine `31E58568…D206`）

### 4.1 `bench all` —— 全部 17 形状（cycles=6，batchK=256；监视器 `/starbeam status` 以 10 Hz 轮询）

282 行，**0 个 `ok=false`**，17/17 的基线/切换/批量/clear 均验证通过；dumbbell 堵块开/关 ×5 全部 `ok=true`（合并群 1,793 SEALED；分裂 2×892 SEALED；等待 14.7–16.2 ms）。基线 `A` 与群计数对每个形状都与 §2.2 的表一致。时间单位 ms：

| 形状 | 基线编辑 | 基线通知 | 基线等待 | 基线总计 | 切换打开 p50/p95/最大 | 切换关闭 p50/p95/最大 | 批量打开等待 | 批量恢复等待 | clear 等待 | 基线 A |
|---|---:|---:|---:|---:|---|---|---:|---:|---:|---:|
| box5 | 2.96 | 2.56 | 26.19 | 31.71 | 14.96 / 15.43 / 15.43 | 15.13 / 15.52 / 15.52 | 14.84 | 14.97 | 30.02 | 125 |
| box8 | 2.04 | 0.41 | 12.93 | 15.38 | 14.79 / 16.03 / 16.03 | 14.92 / 16.83 / 16.83 | 14.80 | 14.69 | 13.66 | 512 |
| box10 | 3.74 | 0.47 | 25.24 | 29.46 | 15.03 / 15.43 / 15.43 | 14.88 / 16.29 / 16.29 | 15.51 | 14.48 | 11.25 | 1000 |
| box12 | 4.86 | 0.72 | 27.84 | 33.42 | 15.31 / 15.67 / 15.67 | 14.97 / 16.12 / 16.12 | 13.18 | 15.15 | 27.17 | 1728 |
| box16 | 7.59 | 1.86 | 21.69 | 31.14 | 15.04 / 15.59 / 15.59 | 15.22 / 15.40 / 15.40 | 29.90 | 15.71 | 42.58 | 4096 |
| box18 | 2.24 | 1.71 | 42.90 | 46.85 | 15.36 / 15.65 / 15.65 | 14.65 / 15.55 / 15.55 | 29.22 | 14.55 | 41.57 | 5832 |
| box32 | 12.42 | 4.48 | 90.49 | 107.39 | 14.89 / 16.25 / 16.25 | 15.16 / 15.71 / 15.71 | 30.14 | 46.31 | 106.09 | 32768 |
| hall_x | 2.73 | 0.70 | 27.99 | 31.42 | 14.94 / 15.50 / 15.50 | 15.28 / 16.82 / 16.82 | 14.41 | 8.41 | 29.40 | 3087 |
| hall_y | 1.80 | 0.32 | 13.37 | 15.49 | 9.05 / 16.20 / 16.20 | 15.25 / 15.64 / 15.64 | 4.75 | 15.06 | 28.93 | 3087 |
| hall_z | 2.11 | 0.21 | 12.76 | 15.08 | 15.38 / 15.72 / 15.72 | 15.03 / 17.02 / 17.02 | 15.10 | 15.51 | 28.09 | 3087 |
| sphere9 | 0.92 | 0.12 | 14.24 | 15.29 | 15.34 / 15.76 / 15.76 | 15.06 / 16.50 / 16.50 | 15.29 | 15.31 | 27.51 | 3071 |
| utube | 0.82 | 0.14 | 14.84 | 15.81 | 15.41 / 16.48 / 16.48 | 15.36 / 15.78 / 15.78 | 14.48 | 14.86 | 28.99 | 675 |
| net4 | 2.01 | 0.26 | 13.11 | 15.38 | 15.41 / 15.86 / 15.86 | 15.39 / 15.88 / 15.88 | 14.49 | 14.57 | 31.55 | 2808 |
| dumbbell | 1.05 | 0.19 | 13.78 | 15.01 | 14.95 / 15.87 / 15.87 | 15.33 / 15.71 / 15.71 | 14.84 | 14.99 | 14.69 | 1784 |
| shell64 | 29.63 | 4.66 | 740.14 | 774.43 | 15.30 / 15.41 / 15.41 | 15.63 / 16.15 / 16.15 | 29.73 | 30.23 | 708.34 | 238328 |
| shell128 | 177.11 | 17.31 | 5346.90 | 5541.32 | 15.19 / 16.26 / 16.26 | 15.06 / 16.38 / 16.38 | 43.66 | 61.70 | 5212.72 | 2000376 |
| shell200 | 358.87 | 23.07 | 23987.82 | 24369.76 | 14.48 / 22.23 / 22.23 | 14.86 / 17.32 / 17.32 | 74.59 | 92.87 | 19406.90 | 7762392 |

观察：(a) 在 10 Hz RCON status 监视器运行下，每次单块切换都落在 tick 边界上 → 所有形状的等待都约 15 ms（无监视的 `step` 分层操作对许多形状测得 2.5–3 ms；见 §4.7）；独立版纯切换为 1–2.4 ms（§5）。(b) 批量 K=256 耗时 15–93 ms：所有形状仍 <100 ms；若要在大型壳上让单次操作明显 >60 ms，应使用 K≥1024（§4.2）或重复 heavy 操作（§4.3）。(c) 在此共享机器上，shell200 的完整基线/clear 约 24 s / 约 19.4 s（修复前与候选版本的比较见 §6）。(d) shell64 的 `clear` 为 708 ms，shell128 为 5,213 ms（单批移除 23k / 95k 个屏障格；所有阴影列的 A−/A+ 拆除）。

### 4.2 `kbatch` K 扫描（每个操作都等待；每次操作后检查 oracle）

`shell128`：在源格周围的 198×198 式顶面上，K 取 256…2048 的每个值（排除 source 列 → 孔洞可能隔离 source 列：2 个 OPEN 群，源群大小 = 高度 126；观测与 oracle 预期一致）。

| K | shell128 打开等待 ms | shell128 关闭等待 ms | shell200 打开等待 ms | shell200 关闭等待 ms |
|---:|---:|---:|---:|---:|
| 256 | 60.6 | 18.1 | 153.7 | 33.9 |
| 512 | 31.2 | 40.7 | 71.3 | 78.3 |
| 1024 | 81.7 | 96.0 | 147.9 | 179.2 |
| 2048 | 174.3 | 232.3 | 329.5 | 484.1 |

所有 lastApplyMs ≈ 等待 − 2–4 ms；16 次操作的 oracle 均 OK。shell200 上 K=512/1024/2048 与 shell128 上 K=1024/2048 的打开和关闭都 >60 ms；shell200 上 K=256 打开为 154 ms 但关闭为 34 ms。

### 4.3 `heavy` —— 持续的重复 >60 ms 操作（有节奏；无外部监视器）

`heavy shell128 90 512`：**90 s 内 301 个循环 / 602 次操作**（3.34 循环/s）；基线 `A=2,000,376`；每次操作均验证；最终状态 SEALED A=2,000,376；oracle 行 603/603。

| 阶段 | n | 最小 | 均值 | p50 | p70 | p80 | p95 | p99 | 最大 | >60 ms |
|---|---:|---:|---:|---:|---:|---:|---:|---:|---:|---:|
| 打开等待 ms | 301 | 32.9 | 63.4 | 66.1 | 71.3 | 73.5 | 89.5 | 108.7 | 126.6 | 182/301 |
| 关闭等待 ms | 301 | 35.6 | 53.4 | 52.3 | 56.1 | 59.1 | 72.7 | 98.7 | 102.9 | 52/301 |
| 打开总计 ms | 301 | 35.7 | 66.5 | 69.8 | 74.2 | 77.1 | 93.3 | 111.5 | 129.2 | |
| 关闭总计 ms | 301 | 37.4 | 54.3 | 52.9 | 57.3 | 60.2 | 75.0 | 102.3 | 104.9 | |

`heavy shell200 90 1024`：**90 s 内 102 个循环 / 204 次操作**；基线 A=7,762,392；**每一次操作都耗时 123.8–722.3 ms**；oracle 行 205/205；最终 SEALED。

| 阶段 | n | 最小 | 均值 | p50 | p70 | p80 | p95 | p99 | 最大 | >60 ms |
|---|---:|---:|---:|---:|---:|---:|---:|---:|---:|---:|
| 打开等待 ms | 102 | 123.8 | 311.9 | 275.2 | 346.1 | 403.5 | 655.5 | 682.3 | 722.3 | 102/102 |
| 关闭等待 ms | 102 | 156.2 | 318.6 | 267.2 | 338.8 | 398.3 | 594.9 | 635.8 | 637.7 | 102/102 |
| 打开总计 ms | 102 | 132.6 | 321.1 | 280.5 | 354.3 | 410.6 | 677.6 | 704.5 | 744.4 | |
| 关闭总计 ms | 102 | 157.1 | 320.2 | 268.5 | 340.7 | 399.5 | 597.1 | 638.3 | 639.5 | |

两次运行结束时 `queue` 均为 0/1024，`pending` 均为 0（有节奏的操作从不积压；deferredTicks/coalescedSubmits 不变）。因此用户要求"在区域上持续重复明显耗时 >50–60 ms 的操作"被超额满足两次：shell128 上 182 次打开 + 52 次关闭操作，以及 shell200 上全部 204 次操作，每次在操作后都验证了精确性。与修复前 jar 相比，相同测试更慢（shell128 打开 p50 77.0 / p95 182.3 / 最大 209.6；shell200 打开 p50 568.5 / 最大 787.3；§6）。

### 4.4 `flood` —— shell200 上 180 s 每 tick 高频切换（K=512），真实积压，然后排空

基线：构建 235,224 个屏障，等待 25,492 ms（机器负载；同 jar 的 bench 运行为 23,988 ms）。循环：主线程任务**每 tick** 切换接下来的 512 个 top-skin 格（GLASS↔AIR）持续 180 s，不等待；3,617 次操作，**1,851,904 次编辑**（20.0 ops/s；tick 间隔 p50 47.0 ms / p95 62.5 / 最大 1,137 ms；TPS 最低 19.7）。

| 指标 | 值 |
|---|---|
| 操作 / 编辑 / 循环墙钟 | 3,617 / 1,851,904 / 180,032 ms |
| pending（保留在 SyncCoalescer 中的位置） | **最大 39,203**（所有非源顶部格）；2,552 个监视采样中有 1,889 个 >0；2,452 个采样 `backlog=true` |
| 队列（runtime） | **始终 0/1024**（合并器仅在 quiescent 时提交） |
| accepted / applied revision | 2,762 → 2,789（+27，含基线；**3,617 次操作对应 +25 个 flood 批**） |
| coalescedSubmits / deferredTicks | +24 / **+7,229** |
| 合并的重复项 | **+1,069,741** 次仍为 pending 的 key 的重复入队（不产生新的 pending 项） |
| slowEpisodes / maxDeferMs | 23 / 19,344 ms（250 ms 窗口警告；从未与陈旧 map 做 diff） |
| overloads / resyncs / rejectedAttempts / retriedKeys / discarded | **0 / 0 / 0 / 0 / 0** |
| 批应用耗时（每个 applied revision 上的 `lastApplyMs`） | 27 批：0.20–19.29 s（中位数 ≈6.6 s，均值 ≈8.4 s）—— 合并的混合 A−/A+ 批 |
| 循环结束后的排空 | **18,353 ms**；最后一批 apply 8,154 ms；accepted==applied==2,789；pending 0；queue 0；quiescent |
| 最终状态 | `A=1,854,072`，OPEN，1 群，源群 1,854,072 → **顶面 oracle OK**（预期 A 1,854,072，1 个开放群） |
| 随后 | `repair shell200`：29,840 个孔洞 → 等待 16,106 ms → **SEALED A=7,762,392** groups=1（oracle/air OK）；`clear`：235,224 格 → 等待 22,797 ms → **A=0 groups=0** |
|/starbeam status` 监视调用延迟（本用例期间） | 2,552 个采样：**p50 1.0、p95 14.8、p99 21.1 ms，最大 1,115 ms；>50 ms：4；>100 ms：4**（慢调用出现在基线 diff/1 s 停顿时；8–19 s 的 worker apply 期间没有） |
| watchdog | 无（0 次 `has not responded`，0 次 `Can't keep up`） |

解读：合并器的行为与设计完全一致 —— 当 worker 正在应用一个数秒级的合并批时，区域处于非 quiescent 状态，每 tick 的 512 个通知都合并进 pending 集合（最大 39,203 个唯一位置；1.07M 个重复被折叠），没有任何 diff 是针对陈旧 map 做的，队列保持 0（无过载），循环结束时 pending 集合在 18.4 s 内排空，没有丢失或多余的编辑（oracle 精确）。在这个引擎上，混合合并批仍然很昂贵（0.2–19.3 s；数千列的 A+ 添加加上 A− 移除），这就是积压保持很大、排空需要数秒而非毫秒的原因。`slowEpisodes=23` = 180 s 内 23 次合并窗口警告 —— 对于刻意制造的长时间积压是预期之中的；它们是警告，绝不是数据丢失。

### 4.5 `pauseflood` —— 暂停 worker，45 s 每 tick 编辑（K=256），恢复并排空

基线等待 26,081 ms。`/starbeam runtime pause`；在 45 s 内任务每 tick 切换 256 个顶部格（907 次操作，232,192 次编辑，45.0 s）。中段快照（循环结束后 1.5 s，worker 仍暂停）：**accepted 2,793 / applied 2,792**（首次 flush 提交的一个批仍在排队），`queue=0/1024`（已被 worker 出队/正在执行），**`pending=39,203`**，`quiescent=false`，`backlog=true`，`deferredTicks` 7,229→9,045（+1,816），`duplicates` 1,069,741→1,262,474（+192,733），`slowEpisodes` 23→24；暂停期间未做世界 diff。恢复（`/starbeam runtime resume`）：**排空 2,499 ms** —— 批次 `lastApplyMs` 468 ms 与 1,362 ms（新增 2 个 accepted revision：2,792→2,794；排队的 prime 批 + 最终世界的一次合并 diff）。最终：`A=7,163,244`，OPEN，1 群 → **oracle OK**；`pending=0`，`queue=0`，`overloads/resyncs/rejected/discarded=0`。随后 `repair`（3,026 个孔洞，等待 5,603 ms，lastApply 1,461 ms）→ **SEALED A=7,762,392**；`clear` → A=0（clear 等待 31,660 ms —— 与上一个 post 步骤的异步审计重叠有关，见 §7 说明）。监视器：832 个采样；status 调用 p50 0.9 / p95 7.5 / p99 12.1 / 最大 1,046 ms（>50 ms：5）；最大 pending 39,203；739 个采样 `backlog=true`；472 个采样 pending>0。

### 4.6 `repair` / `clear`（shell200）—— 批量 A+ / 批量拆除

| 操作 | 格数 | 编辑 ms | 通知 ms | 等待 ms | lastApply ms | 结果 |
|---|---:|---:|---:|---:|---:|---|
| flood 后 repair（29,840 个孔洞） | 29,840 个顶部格 | 45.2 | 3.1 | 16,106 | 16,064 | SEALED，A=7,762,392，groups=1 |
| repair 后 clear | 235,224 | 868.5 | 20.1 | 22,797 | 21,403 | A=0，groups=0，tracked glass 0 |
| pauseflood 后 repair（3,026 个孔洞） | 3,026 | 6.2 | 0.2 | 5,603 | 1,461 | SEALED，A=7,762,392 |
| 该次 repair 后 clear | 235,224 | 929.3 | 18.4 | 31,660 | 20,605 | A=0，groups=0（等待因重叠而膨胀，见 §7） |

批量阴影修复（整列的 A+，29,840 列 × 198 格）仍是 shell200 上最慢的 A+ 路径（约 16 s，约 0.54 ms/列）；逐格 A+ 已修复（见上文 steps/heavy），见 §6/§7。

### 4.7 `step` —— 增量构建与销毁，每次操作一个几何层（全部 17 形状）

每个构建层：编辑该层的屏障格、通知、等待 revision、查询源 + 群 + air；最终状态必须是 SEALED 且群/A 符合预期；按相反顺序销毁必须达到 A=0/groups=0/tracked 为空。全部 17 形状：**构建 OK（SEALED，群/A 符合预期），销毁为空 OK**。时间单位 ms（每次操作总计之和 = 编辑+通知+等待；max 列 = 最长的单层，即 shell 的构建闭合层 / 销毁的第一个打开层）：

| 形状 | 层数 | 构建 ms | 构建 p50 等待 | 构建 p95 等待 | 构建最大等待 | 最终构建 群/A | 销毁 ms | 销毁最大等待 | 空 |
|---|---:|---:|---:|---:|---:|---|---:|---:|---|
| box5 | 7 | 108 | 15.27 | 16.16 | 16.16 | 1/125 | 108 | 16.35 | 是 |
| box8 | 10 | 151 | 15.04 | 15.41 | 15.41 | 1/512 | 154 | 16.31 | 是 |
| box10 | 12 | 186 | 15.30 | 16.28 | 16.30 | 1/1000 | 187 | 16.27 | 是 |
| box12 | 14 | 217 | 15.22 | 16.17 | 16.33 | 1/1728 | 215 | 16.25 | 是 |
| box16 | 18 | 281 | 15.41 | 15.85 | 16.26 | 1/4096 | 279 | 16.49 | 是 |
| box18 | 20 | 306 | 15.24 | 15.73 | 16.17 | 1/5832 | 309 | 15.95 | 是 |
| box32 | 34 | 553 | 15.16 | 16.18 | 45.53 | 1/32768 | 556 | 31.08 | 是 |
| hall_x | 65 | 1005 | 15.31 | 16.29 | 16.56 | 1/3087 | 587 | 16.34 | 是 |
| hall_y | 65 | 780 | 15.20 | 15.92 | 16.35 | 1/3087 | 625 | 15.94 | 是 |
| hall_z | 65 | 197 | 2.87 | 4.22 | 7.66 | 1/3087 | 190 | 3.93 | 是 |
| sphere9 | 21 | 61 | 2.54 | 3.90 | 3.97 | 1/3071 | 63 | 4.88 | 是 |
| utube | 29 | 83 | 2.49 | 4.19 | 4.27 | 1/675 | 82 | 4.03 | 是 |
| net4 | 35 | 96 | 2.53 | 3.25 | 4.04 | 1/2808 | 107 | 5.35 | 是 |
| dumbbell | 35 | 100 | 2.49 | 3.55 | 5.39 | 2/1784 | 93 | 3.52 | 是 |
| shell64 | 64 | 437 | 2.93 | 4.88 | 220.75 | 1/238328 | 434 | 77.12 | 是 |
| shell128 | 128 | 3315 | 4.42 | 7.38 | 2526.24 | 1/2000376 | 3017 | 1940.12 | 是 |
| shell200 | 200 | 13577 | 6.35 | 9.32 | 11754.26 | 1/7762392 | 9035 | 6977.03 | 是 |

说明：(a) 小形状的逐层等待受 tick 阶段支配，并在不同运行间波动（当调度器在同一 tick 内执行编辑/flush 时 ≈3 ms，当对齐到下一 tick 时 ≈15 ms；同样的 15 ms 对齐也影响了 status 监视器下的 `bench` 切换）—— 因此本次运行中小形状的每次操作总计为 15–16 ms × 层数，而更早的固定 jar 重启前运行测得 2.5–3 ms 等待；引擎正确性与最大闭合层等待不受影响。(b) shell200 构建：199 个廉价层（每层等待约 6 ms，A+ 增长），然后是闭合层 11.75 s（7.76M A 的 flood + A+）；销毁：第一层（顶层）6.98 s（7.76M 群的 A−），其余层约 5 ms。(c) 冒烟运行中 `step box16 y burst`（每 tick 一层，不等待；排空）也通过了构建+销毁 —— flood 路径在 200³ 上覆盖了相同的合并机制。(d) dumbbell 构建显示房间 A 群在第 13 层封闭（A=892，1 群），然后进入完整的 2 群状态；销毁会再次将其打开。

### 4.8 长墙 —— 封闭宿主内部的单块室内墙（快否定 / Path-B 放置路径）

**shell64 宿主，W=62**（位于 SEALED 的 238,328-A 房间内；墙在 mid-x，3,844 格；每次操作放置一个屏障块并调用 `notifyBlockChanged`，在下一块之前等待 applied revision；**每**一块后都检查 source 处的查询）：

| 阶段 | 块数 | 墙总计 | 每块等待 ms（最小 / 均值 / p50 / p70 / p80 / p95 / p99 / 最大） | >50 ms | 验证 |
|---|---:|---:|---|---:|---|
| build | 3,844 | 192,311 ms（平均 50.0 ms/块，1 块/tick） | 0.00* / 15.20 / 15.27 / 15.51 / 15.65 / 16.04 / 16.43 / **61.05** | 1（闭合块） | 3,843 个非闭合块：SEALED，`group_size == interior−k`（0 个不匹配）；闭合块：`group_size=119,164`（左房间）+ `groups`=2 SEALED，大小 [115,320, 119,164] = oracle |
| teardown（反向，每操作一块） | 3,844 | 192,404 ms（平均 50.0 ms/块） | 0.00* / 15.15 / 15.29 / 15.52 / 15.67 / 16.02 / 16.44 / **17.79** | 0 | 移除 k 块后：SEALED，对所有 k=1..3,844 有 `group_size == 234,484 + k`（0 个不匹配）；k=1 合并两个房间（A+1 + 合并）；最终 `group_size=238,328`，A=238,328，groups=1 |

\* 最小 0.00 = 极少数块在 `waitRevision` 首次轮询时 apply 已可见（亚毫秒）；每块循环仍是一个 tick（50 ms），因为其模式是每 tick 一次操作的零延迟重试。

- 宿主基线构建：编辑 54.7 ms，通知 2.0 ms，等待 942 ms（A=238,328，SEALED）。
- 拆除后：`auditdeep` → **verify=OK partitionVsBfsOracle=MATCH**（1,142 ms；A=238,328，一个 SEALED 群）；`clear` 1,184 ms → A=0，groups=0，tracked glass 0；空世界的 `auditdeep` → **OK/MATCH**（301 ms）。
- **快否定 / Path-B 效果**：3,843 个非闭合屏障放置每个都是单格 A−，不会分裂 238k 格的群 —— 每个都在 15.3 ms 的中位等待时间内完成（p99 16.4 ms；亚 tick；总计受 tick 限制为 50 ms/块）。只有最后一格（闭合墙体的真分裂）>50 ms（61.05 ms；含分裂 flood）。在 13:40:34 参考 jar 上，相同的 62×62 墙耗时 192.2 s，等待 p50 2.85 ms / p95 4.40 / 最大 55.46 ms（闭合块）：同样受 tick 限制、非闭合等待为亚 tick；最终 A 将每次调用对齐到下一 tick（15.3 ms）并在 61 ms 内闭合 —— **无回归**；13:40 jar 的墙时间相同，且只有一个块 >50 ms。**拆除（逐格拆墙 = 单格 A+ 合并 + A+ 格）没有慢块**（最大 17.79 ms；总计 192.4 s = 50 ms/块）：在 Path-B 修复前快照中让 200³ 逐格拆除约 111→4970 ms 的 A+ 回归，在最终 A 引擎中不存在。（未实际运行 198×198 的实机拆除；独立版/bench-expand 在 A+ 修复后报告 200³ 逐块拆除持平。）
- **shell128 宿主，W=126（15,876 块，需 13 分钟的墙）**：在最终 A 上于 20:02:51 启动；在为安装最终 B 诊断 jar 而停止之前，它完成了 **1,154 块（57.7 s）**，每块均 SEALED 且 `group_size == 2,000,376 − k`（最后 expA 1,999,222）—— 这 2M 格群上的 1,154 次单格 A− 放置全部很快（约 50 ms/块，没有数秒级 apply）。部分 CSV：`csv/wall-shell128-partial-on-A.csv`。它**未完成**；长墙要求由 shell64 62×62 构建 + 逐块拆除（7,688 次单块操作，6.9 分钟）以及上文 shell200 7.76M 格的 bench/step/heavy/flood 运行覆盖。198×198 的墙（按 1 块/tick 约 33 分钟）未运行。

### 4.9 诊断、watchdog 与无卡死证据

#### 4.9.1 最终 A jar（`3A958206…`）

- **整个 final-core 运行（19:33:12–19:48:32，28 例，合计 1,000+ s，含 7.76M 格构建、clear 与 180 s flood）：`has not responded` = 0，`Can't keep up` = 0，watchdog 关服 = 0，`Exception`/`Out of memory` = 0。** 唯一的 WARN 行是来自刻意 flood/pause 积压的预期 `event bridge coalescing window (250ms) exceeded: still deferring N pending position(s)…`（slowEpisodes 23）—— 它们是设计使然，证明桥接从不 diff 非 quiescent 区域。
- **Tick 监视器**（插件 tick 回调之间的墙钟间隔；Paper 20 TPS = 50 ms）：
  - `bench-all`：n=1,802；间隔 p50 47.0 / p95 63.1 / p99 112.4 / 最大 2,343 ms；平均 tick p50 2.0 / p95 16.7 / 最大 27.2 ms；TPS 最低 18.2。最大间隔是 shell200 基线/clear 期间主线程对 235k 格的世界 diff `notify+drain`；90 s 内有 24 个 tick >100 ms。
  - `flood-shell200`：n=4,513；间隔 p50 47.0 / p95 62.5 / p99 63.4 / 最大 1,137 ms（>100 ms：2）；平均 tick p50 8.3 / p95 12.7 / 最大 14.1；**TPS 最低 19.7**。
  - `pauseflood-shell200`：n=1,540；间隔 p50 46.9 / p95 62.7 / p99 63.7 / 最大 1,059 ms（>100 ms：4）；平均 tick p50 4.0 / p95 8.5 / 最大 9.9；TPS 最低 19.8。
  - `heavy-shell128`：n=1,865；间隔 p50 50.1 / p95 53.4 / 最大 86.5（>100 ms：0）；平均 tick p50 1.2 / 最大 4.4；TPS 最低 20.0。
  - `heavy-shell200`：n=2,070；间隔 p50 49.8 / p95 61.5 / p99 83.0 / 最大 309.4（>100 ms：12）；平均 tick p50 1.0 / 最大 3.6；TPS 最低 20.0。
- **诊断修复已验证（19:00 jar 上发现的阻塞 bug）：** 在修复前 jar 上，`/starbeam status`（→ `SealEngine.statsLine()`，`synchronized`）会在 shell200 worker apply 的剩余时间内阻塞主线程（基线与批量 clear 为 17–19 s；合并的 flood 批为 0.2–19.3 s），而 250 ms 的监视器导致反复出现 `The server has not responded for 10 seconds!` 线程转储（归档于 `pre-Aplusfix-19-00/logs/server-console-19-00-BED3C124.log`：数十次预警；status 监视的 flood 中 tick p50 243 ms，TPS 最低 5.0）。在最终 A jar 上，监视器在 shell200 基线及 180 s flood 全程**以 10 Hz** 轮询 `/starbeam status`：**2,552 次调用，p50 1.0 ms，p95 14.8 ms，p99 21.1 ms；仅 4 次调用 >50 ms（最大 1,115 ms）**，且**零 watchdog 转储**。慢调用发生在主线程自身忙于 235k 格基线/clear 的桥接世界 diff（一个串行主线程步骤）时，而不是 worker 持有引擎锁时。在 8–19 s 的合并 flood 批期间，status 调用保持快速。
- **`auditdeep` 异步**（`sbstress auditdeep`）：空世界：墙钟 153 ms，结果 `auditDeep: verify=OK partitionVsBfsOracle=MATCH`。SEALED shell200（7,762,392 A）：在异步池上**墙钟 15,090 ms**，结果 `auditDeep: verify=OK partitionVsBfsOracle=MATCH`，主线程从未执行它。这里发现的附注：当异步审计持有引擎监视器时，对 quiescent 大状态并发调用的 `/starbeam status` 仍然会等待（`auditdeep-status-shell200-sealed.csv`：轮询 43 ms、2,785 ms、11,945 ms），且这次 11.9 s 的主线程等待产生了一次 watchdog 预警（19:54:53 "has not responded for 10 seconds"，"Can't keep up! Running 14443ms"）—— 阻塞主线程的不是审计本身，而是 status 调用。负责人在 B jar 中修复了这一点（§4.9.2）。
- **无卡死**：每个 RCON 命令都有应答；监视器最后的采样位于每个用例末尾；排空完成时 accepted==applied，queue 0，pending 0，quiescent true；`auditdeep` 15 s 内返回；`clear` 返回；服务器保持响应并被优雅停止。

#### 4.9.2 最终 B jar（`F910CD9E…`，仅诊断差异；引擎字节相同 `31E58568…`）

安装的 `Starbeam-1.1.jar` = **395,288 B，19:55:01，SHA256 `F910CD9EA8AD80F20DCD57CA6A4016E6BCE6383ABF1C9F6CDD76A8173C33DEF4`**（已在 `servers/paper-stress/plugins/Starbeam-1.1.jar` 中核对；引擎字节与 A 相同，SealEngine `31E58568…D206`），全新世界，日志 `logs/server-console-final-B.log`（20:04:34–20:07:19，归档 `final-B-F910CD9E/`）。所有 B 日志检查：**0 次 `has not responded`，0 次 `Can't keep up`，0 异常**。

**`auditdeep` + 高频 status 探针**（`scripts/probe_audit_status_B.py`；SEALED shell200 通过 `kbatch shell200 256 1` 在 21.9 s 内构建 → A=7,762,392；普通 RCON 连接发送 `/starbeam auditdeep`；第二个 RCON 连接每 50 ms 轮询 `/starbeam status`）：

| 项目 | B 结果 | A（前一个 jar）对照 |
|---|---|---|
| 立即 ack | `[Starbeam] audit started; the result will be sent and logged when it finishes`，**4.5 ms** | `''`，0.0 ms（空） |
| 异步结果 | 控制台日志 `auditDeep: verify=OK partitionVsBfsOracle=MATCH`，**13.94 s** 后 | 任何地方均未记录；RCON 上也没有（需要 `sbstress auditdeep` 代理捕获） |
| 审计期间的 `/starbeam status` | **280 次轮询：最小 0.6，p50 1.3，p95 2.2，最大 5.9 ms；>30 ms：0，>50 ms：0，>100 ms：0** | 3 次轮询：43 / 2,785 / 11,945 ms（阻塞在引擎监视器上） |
| 审计期间的 status 内容 | 快照：`status=RUNNING accepted=3 applied=3 queue=0 pending=0 quiescent=true`，A/groups 为空（忙碌快照）—— 不调用引擎 stats | A=7,762,392（等待锁之后） |
| watchdog / Can't keep up | **0 / 0** | 1 次 `has not responded for 10 s` + `Can't keep up! Running 14443ms`（来自 11.9 s 的 status 等待） |
| 审计之后 | `clear`（无重叠）：23.85 s → A=0/groups=0 | — |

`/starbeam auditdeep` "回发"给 RCON 发送者的消息，我们的客户端未在同一连接上观察到迟到包（`late RCON packets: []`）；控制台日志携带结果（权威）。ack 非空且立即返回；结果在 13.94 s 后出现在日志中。

**B 正确性冒烟**（全新世界，相同插件）：`sbstress bench box5,box10,box16,dumbbell,shell64 2 256` → 44 行，**0 个 `ok=false`**（box5/box10/box16/dumbbell 基线+clear 约 15–31 ms；shell64 基线总计 765 ms（等待 736 ms）SEALED A=238,328，clear 等待 1,543 ms → A=0）；`sbstress step shell64 auto wait` → 构建 SEALED A=238,328/groups=1，销毁 A=0/groups=0（7.7 s；lastApply 361/56 ms）；`sbstress step dumbbell auto wait` → 构建 2 群 A=1,784，销毁为空（4.0 s）；`/starbeam selftest` → **SELFTEST PASS passed=8 failed=0**；`sbstress auditdeep empty-B` → ack 与结果均被捕获（`auditDeep: verify=OK partitionVsBfsOracle=MATCH`，墙钟 202 ms）。（B 的 bench/step 单次采样不用于主计时表；引擎字节与 A 相同，§4.1–§4.8、§5、§6 中所有计时/正确性数据对两者都适用。）

## 5. 独立版（进程内）与 Paper 耦合计时对比（最终引擎，相同几何定义）

**比较的是什么。** 独立版（`Starbeam-1.1-standalone.jar`，SHA `C85D464C…`，引擎 `31E58568…`）在调用者线程上运行纯 Java 引擎 + 虚拟世界 + *相同的合并器/flush 状态机*（`starbeam-bridge`）；其 `build_batch` = 一次性直接提交全部屏障格，`toggle_baseline` = 20 次 top-skin 破坏/放置事件、每次在下一 tick flush+drain，`destroy_final` = 一次性直接提交移除全部屏障格。Paper 在真实服务器内运行同一引擎：世界方块编辑（`Block.setBlockData`，235k 格约 0.3–0.9 s）、Bukkit 调度器 tick（`runTask` 链）、玩家/方块世界访问、事件桥 `notifyBlocksChanged` diff、RCON/监视器、真实 GC。这**不是**同口径对比：Paper 增加了宿主开销，独立版则将其排除。下表数字为相同形状、相同引擎的中位数/墙钟。

| 形状 | Paper 基线总计 / 等待 ms | 独立版 build_batch 总计 / 引擎 ms | Paper 打开 p50 / 关闭 p50 ms | 独立版切换 p50 / p95 ms | Paper clear 等待 ms | 独立版 destroy_final ms |
|---|---:|---:|---:|---:|---:|---:|
| box5 | 31.71 / 26.19 | 1.13 / 0.88 | 14.96 / 15.13 | 1.45 / 2.09 | 30.02 | 1.27 |
| box8 | 15.38 / 12.93 | 3.31 / 2.92 | 14.79 / 14.92 | 1.02 / 2.57 | 13.66 | 1.34 |
| box10 | 29.46 / 25.24 | 3.13 / 2.59 | 15.03 / 14.88 | 1.03 / 2.00 | 11.25 | 2.06 |
| box12 | 33.42 / 27.84 | 3.79 / 2.85 | 15.31 / 14.97 | 1.05 / 2.43 | 27.17 | 2.63 |
| box16 | 31.14 / 21.69 | 6.53 / 5.56 | 15.04 / 15.22 | 1.23 / 3.51 | 42.58 | 5.66 |
| box18 | 46.85 / 42.90 | 17.16 / 14.65 | 15.36 / 14.65 | 1.47 / 2.63 | 41.57 | 11.11 |
| box32 | 107.39 / 90.49 | 199.92 / 188.90 | 14.89 / 15.16 | 1.35 / 3.57 | 106.09 | 83.44 |
| hall_x | 31.42 / 27.99 | 1.95 / 1.77 | 14.94 / 15.28 | 1.45 / 2.06 | 29.40 | 2.13 |
| hall_y | 15.49 / 13.37 | 1.93 / 1.78 | 9.05 / 15.25 | 1.49 / 2.00 | 28.93 | 1.76 |
| hall_z | 15.08 / 12.76 | 2.00 / 1.79 | 15.38 / 15.03 | 1.18 / 2.06 | 28.09 | 3.79 |
| sphere9 | 15.29 / 14.24 | 5.05 / 4.88 | 15.34 / 15.06 | 1.19 / 2.04 | 27.51 | 4.82 |
| utube | 15.81 / 14.84 | 2.54 / 2.27 | 15.41 / 15.36 | 1.52 / 2.49 | 28.99 | 6.09 |
| net4 | 15.38 / 13.11 | 10.66 / 5.26 | 15.41 / 15.39 | 1.49 / 2.25 | 31.55 | 6.67 |
| dumbbell | 15.01 / 13.78 | 2.20 / 2.02 | 14.95 / 15.33 | 1.22 / 2.02 | 14.69 | 3.72 |
| shell64 | 774.43 / 740.14 | 1268.25 / 1254.33 | 15.30 / 15.63 | 2.00 / 5.62 | 708.34 | 376.40 |
| shell128 | 5541.32 / 5346.90 | 3550.24 / 3529.18 | 15.19 / 15.06 | 2.05 / 4.40 | 5212.72 | 3028.98 |
| shell200 | 24369.76 / 23987.82 | 13483.42 / 13425.57 | 14.48 / 14.86 | 2.44 / 4.76 | 19406.90 | 12784.06 |

解读：
- **小/中型房间**：Paper 基线端到端为 5–40 ms，主要受 1–2 个 tick 的调度 + 通知 + 世界读取支配；独立版在 1–17 ms 内完成相同的引擎工作。Paper 单块切换 ≈ 15 ms（10 Hz 监视器下为一个 tick；无监视时 2–3 ms）vs 独立版 1.0–2.5 ms → 耦合延迟约为 1 tick + 宿主胶水，而不是引擎时间。
- **大型壳**：独立版 build_batch（从空开始的一次直接引擎批）= shell64 1.27 s、shell128 3.55 s、shell200 13.48 s；Paper 基线（构建 235k 块 + 通知 + 桥接 diff + runTask 链 + apply 等待）= 0.77 s、5.54 s、24.37 s → 对相同几何，Paper ≈ 独立版引擎墙钟的 1.2–1.8×（开销 = 世界编辑 0.3–0.9 s、通知/diff、tick 边界、监视；更早的候选版本已显示出这种差距）。注意 Paper 基线只包含引擎的**屏障新增**批路径；独立版 `destroy_final`（屏障→可通行批）为 0.38 / 3.03 / 12.78 s，而 Paper `clear` 等待为 0.71 / 5.21 / 19.41 s（Paper clear 还包含 235k 次世界编辑约 0.9 s）。
- **单格编辑**：Paper 15 ms vs 独立版 1–2.4 ms —— 耦合最小值受 tick 约束（20 TPS = 50 ms tick；观测到的 2–15 ms 取决于阶段）。引擎本身在所有形状上 K=1 时都是亚毫秒到几毫秒；只有更大的 K（shell200 上 ≥1024）或混合批合并才会把 Paper 的每次操作等待推高到数百 ms/秒级。
- **合并**：独立版 `toggle_coalesced`（worker 暂停，21 个事件）= 1.9–11.7 ms，2 批；Paper `pauseflood`（45 s，907 次操作，39,203 个 pending 位置，192k 重复）在 2.5 s 内排空（合并批 468 + 1,362 ms）—— 相同机制（2 批：排队的 prime 批 + 合并 diff），但 Paper 的 diff 大得多（39k 个唯一格）且世界读取是真实的。共享的 `starbeam-bridge`（`SyncCoalescer`/`FlushPolicy`/`WorldKey`）在两个宿主中是同一份代码；独立版冒烟（38 项检查，含陈旧 map/积压场景）通过。
- **R512 环面**（由负责人决定仅在独立版运行；完整 1024³，外半径 512，A=2,506,256，切口 1,624 → 2 群）：开放世界主场景基线 1,216 ms，resync 2,658 ms，单次 A− 21 ms，切口 281/269 ms 引擎/墙钟，恢复 38/28 ms，heal 0.56/0.21 ms，总计 27 s，堆 115 MB，所有 verify/oracle/sample 检查均为 1（0 个不匹配）；实心岩石对照：基线 38.2 s，resync 14.2 s，总计 65 s。文件 `standalone/r512-*.csv/.md`。**未在 Paper 上运行**（按要求）。
- **Round-2 新形状**（grape、方形/圆形环、球体 D16–200；bench-expand 的独立版 `bench-round2` 数据）在本轮**未在 Paper 上实机运行**：本工作流中没有共享的定义文件/预期计数，且最终矩阵/墙的时间预算已用于 17 个标准形状 + 压力 + 墙。Paper 侧建模将使用 `bench` 的 baseline/toggle/batch/clear，且仅对列网格形状使用顶面 oracle；注明为未实机测试。（R512 明确不在服务器上运行。）

独立版附注（来自 standalone-core）：测量在同一台共享机器上运行；`--toggles 10 --timeout-ms 180000` 在 19:37:05 得到干净的最终 CSV；更早的 19:19 CSV（A+ 回归）与 19:34 的部分运行已被取代。R512 使用 `-Xmx4g`。`toggle_baseline` p50 1.0–2.4 ms 是调用者线程上的引擎+桥接；无 Bukkit/tick/世界。

## 6. 版本对比：pre-A+-fix（`BED3C124…`，19:00:30）vs 最终 A（`3A958206…`，19:31:24）

相同桥接、相同世界/协议、相同机器（共享负载会波动；将 10–20 % 视为噪声）。完整归档：`pre-Aplusfix-19-00/`（28 例 final-core + control + 日志 + 分析）。

| 项目 | 19:00 jar（pre-A+-fix） | 19:31 jar（最终 A+A+fix） | 备注 |
|---|---:|---:|---|
| bench 基线 shell64 / shell128 / shell200（等待 ms） | 435 / 4,958 / 19,667 | 740 / 5,347 / 23,988 | 完整构建基线没有改善；最终运行的机器负载更高（bench 耗时 87 s → 90 s）；A+ 修复针对逐格 A+ 块/归属，而不是批量屏障新增路径 |
| bench clear shell64 / shell128 / shell200（等待 ms） | 615 / 5,858 / 22,989 | 708 / 5,213 / 19,407 | 相当/有噪声；批量拆除 |
| step shell128 构建 / 销毁（ms） | 4,163 / 4,137（销毁最大等待 2,867） | 3,315 / 3,017（销毁最大 1,940） | −20 %/−27 %；A+ 层成本 |
| step shell200 构建 / 销毁（ms） | 18,249 / 17,689（最大等待 15,756 / 14,181） | 13,577 / 9,035（最大 11,754 / 6,977） | 销毁 **−49 %**（A+ 重度）；构建 −26 % |
| heavy shell128 K=512：90 s 内循环数；打开 p50/p95/最大；关闭 p50/p95/最大 | 240；76.9/182.3/209.6；62.0/168.1/203.9 ms | **301**；66.1/89.5/126.6；52.3/72.7/102.9 ms | 操作数 +25 %；p95 −51 %/−57 % |
| heavy shell200 K=1024：90 s 内循环数；打开 p50/p95/最大；关闭 p50/p95/最大 | 63；568.5/767.6/787.3；541.9/709.0/742.7 ms | **102**；275.2/655.5/722.3；267.2/594.9/637.7 ms | 操作数 +62 %；p50 −52 %/−51 % |
| kbatch shell128 K=1024/2048 打开→关闭等待 | 129→164 / 343→446 ms | 82→96 / 174→232 ms | 高 K 下约快 2× |
| kbatch shell200 K=1024/2048 | 140→158 / 348→445 ms | 148→179 / 329→484 ms | 相当/有噪声 |
| flood shell200 180 s K=512（10 Hz status 监视器；**修复前受 status 阻塞污染**） | 757 次操作 / 387,584 次编辑；TPS 最低 5.0；tick p50 243 ms；pending 最大 1,024；756 批；排空 686 ms；lastApply p50 245 ms；oracle OK A=6,882,084 | **3,617 次操作 / 1,851,904 次编辑**；TPS 最低 19.7；tick p50 47 ms；**pending 最大 39,203**；**25 个 flood 批**；排空 18,353 ms；批 apply 0.2–19.3 s；oracle OK A=1,854,072 | 修复前该行不可直接比较（status 轮询阻塞了主线程）；见下方使用 runtime 监视器的对照运行 |
| flood 对照（修复前 jar，`/starbeam runtime` 监视器，120 s）：操作数；批；pending 最大；重复；排空；A | 2,399 次操作；+19 批；39,203；+687,557；15,684 ms；A=2,573,208（oracle OK） | — | 表明修复前的 flood 批已经达到秒级（A+ 回归）；无 status 监视器的对照 |
| pauseflood shell200 45 s K=256 | 903 次操作；pausedMid pending 39,203，重复 +191,709，accepted 3,324/applied 3,323；排空 2,532 ms；A=6,960,492 | 907 次操作；pending 39,203，重复 +192,733，accepted 2,793/applied 2,792；排空 2,499 ms；A=7,163,244 | 相同的合并行为 |
| flood 后 repair | 26,208 个孔洞；等待 10,678 ms | 29,840 个孔洞；等待 16,106 ms | 批量阴影修复 A+ 仍需数秒（每列约 0.4–0.5 ms），未因逐格 A+ 修复而改善 |
| watchdog 警告 | 10 Hz status 监视的 shell200 apply/clear 期间数十次（status 阻塞在引擎监视器上）；异步审计 + status 探针时 1 次 | 28 例 final-core 中 **0** 次；仅在显式审计+status 探针中 1 次（B 中已修复） | 诊断修复 |

一句话总结 A+ 修复效果：逐格/逐层 A+ 与销毁显著改善（heavy p95 −51–57 %，step 销毁 −27–49 %，每 90 s 操作数 +25–62 %），而批量完整构建基线与批量阴影修复没有收益（噪声/负载主导），仍由世界 diff、屏障新增/拆除路径支配。修复前完整表格：`pre-Aplusfix-19-00/analysis-output.txt`；`SCENARIOS §6.1` 中的修复前 docs-round2 数字指的是该归档（19:33–19:48 运行的是最终 A jar，不是修复前版本）。

## 7. Bug、异常与限制

1. **`SealEngine.statsLine()` synchronized → RCON `/starbeam status` 在 worker apply 期间阻塞主线程（19:00 jar；19:31 `3A9582` 中修复）。** 主线程上的 `/starbeam status` 等待 worker 在整个 apply 期间持有的引擎监视器：shell200 基线/批量 clear 为 17–19 s，合并的 flood 批为 0.2–19.3 s → Paper watchdog 在 10 s/15 s 产生预警线程转储（未关服；max-tick-time 60 s）。该运行的 tick 监视器：p50 243 ms，180 s shell200 flood 配 10 Hz status 监视器期间 TPS 最低 5.0；flood 操作数骤降至 757。`runtime` stats 不获取引擎锁。**在修复后的 jar 上**：worker apply 期间的 status 很快（p50 1.0 / p95 14.8 / p99 21.1 ms；>50 ms 4/2552；最大 1,115 ms），0 次 watchdog 转储；4 次慢调用与 235k 格基线/clear 的主线程世界 diff 重合，而不是引擎锁。
2. **A jar 上异步 `auditdeep` 结果无法经 RCON 看到**（`starbeam auditdeep` 立即返回空；同一 RCON 连接上没有迟到包；控制台也没有内容）。用 `/sbstress auditdeep`（代理发送者捕获）绕过：空世界 153 ms；shell200 SEALED 15.1 s → OK/MATCH。B jar 增加了立即 ack + 控制台日志 + 发送者消息。
3. **审计持有引擎锁时，对 quiescent 大状态的 `/starbeam status` 仍被阻塞（A jar）** —— 探针：审计期间 status 调用 43 ms、2,785 ms、11,945 ms；11.9 s 的调用触发了一次 watchdog 预警 + `Can't keep up! 14443ms`。这是*审计后 status* 的残余问题，不是审计运行在主线程上。负责人在 B 中修复（auditsInProgress → 快照，审计 ack + 日志）；**§4.9.2 已验证：13.94 s 审计期间 280 次 status 轮询，最大 5.9 ms，0 次 watchdog，ack 4.5 ms，日志 OK/MATCH**。
4. **A final-core 运行中，异步审计 post 与下一个用例重叠**（因为 `starbeam auditdeep` 立即返回且 run_matrix 没有等待）。后果：flood/pause 后的 `repair`/`clear` 可能因并发审计暂停 worker / 持有引擎锁而膨胀（例如 pause 后 clear 等待 31.7 s vs 通常 20–23 s；pause 后 repair 等待 5.6 s）。Flood/kbatch/heavy/bench/pauseflood 的计时与所有 oracle 不受影响（它们之前的审计处于空/快速状态；flood 自己的 post 审计在其排空之后才启动）。这是 harness 调度造成的现象，不是引擎故障；修复后探针使用 `sbstress auditdeep`（会等待）。`repair`/`clear` 的干净测量是 wall 套件的 clear（§4.8）与修复前数字。
5. **shell200 上的批量阴影修复（整列 A+）仍然昂贵**（29,840 个孔洞 → 16.1 s；3,026 个孔洞 → 审计后干净场景中 5.6 s：lastApply 1.46 s）。逐格 A+ 已修复（steps/heavy）；flood 后对数万个顶部格的大规模修复是慢路径（每列约 0.4–0.5 ms）。不是错误 —— `oracle/air` 精确 —— 而是性能问题。
6. **最终 A 上 shell200 的 flood 合并批仍为 0.2–19.3 s**：一个 diff 中数千次混合 A− 移除 + A+ 添加。合并是正确的（pending 最大 39,203，合并 1.07M 重复，3,617 次操作对应 25 批，排空 18.4 s，oracle 精确），但在最大壳上 180 s 每 tick K=512 的压力仍然是重 CPU 负载：TPS 保持（平均 tick 8.3 ms，TPS 最低 19.7），watchdog 未触发，无过载/拒绝/丢弃。若希望更低的排空延迟，可在 shell200 上使用更小的 K 或减少每 tick 的切换数；shell128 K=512 flood（冒烟，10 s/15 s）在 0.4–0.9 s 内排空。
7. **Tick 阶段对小操作的影响**：单次切换/层等待在对齐到下一 tick 时测得约 15 ms（10 Hz status 监视器下或 step 运行的一部分），而在同一 tick 内执行时为 2–3 ms（其他 step 形状/更早的运行）。耦合最小延迟受调度器约束；独立版 1–2.4 ms 仅为引擎+桥接。因此 `bench` 切换报告为约 15 ms；不要在未说明两者都受 tick 对齐影响的情况下直接与 1.0 SBBench 约 15 ms 比较。
8. **1.0 SBBench 几何不同**（完整外壳：box5 屏障 218 vs 150；source 坐标不同）→ 1.0 的 "box5 基线 84 ms" 等不是相同形状；仅作规模参考（§6 不用于精确比较）。1.0 shell200 超时（23 s 等待），1.0 shell64/128 基线为 848 / 9,089 ms，而 1.1 最终为 774 / 5,541 ms（SBBench 形状与 JSON 形状不同；仍显示出方向性的大幅改善；13:06 jar 上的 1.1 实机冒烟曾报告 SBBench 几何的 shell200 为 23.6 s）。
9. **dumbbell 堵块 oracle 修正**（harness bug，已修复）：移除 9 个堵块屏障后，这 9 格重新成为 A → 合并群 A=1793（不是 1784）。实机检查：plug_open 1 群，大小 1793 SEALED；plug_close 2×892 SEALED。
10. **共享机器噪声**：其他代理并发构建/运行；基线/clear 数字在不同运行间波动（例如 shell200 基线在最终 A 核心与对照间为 24.0–25.5 s；13:40 jar 18.4 s；18:42 候选 10.2 s）。使用同一次运行内的比较与重复操作的中位数；单次绝对基线 ±20 %。
11. **`/starbeam status` 的 `lastBatch` 行是陈旧的**（打印上次测试构建结果，而不是最后一个合并器批）；每批 apply 耗时取自 runtime 的 `lastApplyMs`（在 applied-revision 变化时采样）—— 180 s flood 中 27 批。
12. **巨大状态上的 auditdeep 很慢（7.76M A 需 15 s），即使异步**，而且它会在审计期间暂停 worker（审计中的 `pauseWorker`）—— 因此不建议在计时用例之前运行（见第 4 项）。在所有测试状态（空、shell200 SEALED、墙状态、clear 之后）都返回 OK/MATCH。
13. Round-2 新形状（grape/环/球体）与 R512：R512 仅独立版；新形状未在 Paper 上实机运行（本工作流中没有定义）—— 见 §5。
14. `server_ctl.ps1 stop` 最初发送未认证的 RCON 包（无法停止；曾需强制杀死一次）；已改为 `rcon_stop.py`（经认证）。优雅停止已反复验证（"Stopping server / All dimensions are saved / Closing Server"，JVM 退出）。

## 8. 复现

```powershell
cd starbeam-project\benchmark-suite
# 1. server copy is prepared at servers\paper-stress (ports 25580/RCON 25579, pwd <redacted-local-test-password>,
#    config: barrier-list [GLASS,STONE], region bench 224x320x224 origin (-8,-64,-8), coalesce-window-ms 250)
# 2. build SBStress.jar: javac -encoding UTF-8 -cp "<paper-api + server libraries>;plugins\Starbeam-1.1.jar" -d stress-src\classes-new stress-src\stress\SBStressPlugin.java
#    jar cf plugins\SBStress.jar -C stress-src\classes-new .   (copy plugin.yml into classes first)
# 3. install final jar and start (fresh world):
powershell -NoProfile -ExecutionPolicy Bypass -File results\v1.1\stress-live\scripts\server_ctl.ps1 -Action start -LogName server-console.log -JarSrc <path-to>\Starbeam-1.1.jar
# 4. run suites (scripts\run_matrix.py starts monitors, sends RCON commands, waits DONE/FAILED, copies csv/):
python results\v1.1\stress-live\scripts\run_matrix.py --suite final-core --tag final --preflight
python results\v1.1\stress-live\scripts\run_matrix.py --suite final-wall --tag final-wall
python results\v1.1\stress-live\scripts\probe_audit_status.py --tag final     # RCON auditdeep+status probe (A jar)
python results\v1.1\stress-live\scripts\analyze.py --out results\v1.1\stress-live\analysis-output.txt
# 5. stop gracefully:
powershell -NoProfile -ExecutionPolicy Bypass -File results\v1.1\stress-live\scripts\server_ctl.ps1 -Action stop
```

注意：服务器重启后，插件的 `worldGlass` 跟踪从空开始；在全新运行前务必删除 `world*`（如所做的那样），或在停止前执行 `sbstress clear`。`probe_audit_status.py` 通过 `kbatch shell200 256 1` 构建 SEALED shell200 并在之后 clear；它在 wall 套件与 B 验证之前运行于 A jar 上。

## 9. 清理 / 最终状态

B 验证后的最终状态：

- **服务器于 20:07:19 优雅停止**（`paper-stress pid=25568 stopped gracefully`；日志："Stopping server / All dimensions are saved / Closing Server"）。**没有遗留 Java 进程**（`Get-Process java` → 无），**25579/25580 无监听**。本工作流中所有更早的服务器也都优雅停止（早期冒烟中唯一一次强制杀死是 `rcon_stop.py` 之前配置错误端口/RCON 停止路径导致；记录于 `NOTES-smoke-13-40-jar.md`）。
- `servers/paper-stress/plugins/Starbeam-1.1.jar` = **B `F910CD9E…`**（395,288 B）；`plugins/SBStress.jar` = `2B71DFC8…`（44,612 B）；`plugins/Starbeam/config.yml` 如 §1；停止时世界状态：空（最后的操作是 selftest + auditdeep empty；A=0/groups=0），world/ 与 Starbeam 数据保留在服务器副本中供检查。
- `servers/paper-starbeam` 未改动（仅读取/复制）；**未修改 `starbeam` 源代码/文档/pom**；无提交；在 `servers/paper-stress/**` 与 `results/v1.1/stress-live/**` 之外写入的文件：无（独立版产物从 `starbeam-standalone/` 复制进来，未修改）。
- 日志保留：`logs/server-console-final.log`（A：19:53:41–20:04:12 —— 含 pre-wall 诊断探针 + shell64 墙 + 部分 shell128）、`logs/server-console-final-B.log`（B：20:04:34–20:07:19）、`logs/server-console-smoke.log` / `server-console-plugincheck.log`（当天开始时的冒烟与插件检查）、`logs/run-*.out`；归档副本位于 `final-Aplusfix-3A9582/`、`final-B-F910CD9E/`、`pre-Aplusfix-19-00/`、`smoke-current-jar/`。
- 注意：`logs/server-console-final.log` 在 19:53 重启时被覆盖（A final-core 控制台日志归档为 `final-Aplusfix-3A9582/logs/server-console-final-core-3A9582.log`）；19:00 修复前控制台日志为 `pre-Aplusfix-19-00/logs/server-console-19-00-BED3C124.log`。

## 10. 文件索引

| 路径 | 内容 |
|---|---|
| `REPORT.md` | 本报告 |
| `analysis-output.txt`, `comparison-paper-vs-standalone.csv` | 由 `analyze.py` 基于最终 csv 目录（A final-core + wall + standalone final）自动生成的表格 |
| `csv/` | 最终主 CSV：`bench-all.csv`（282 行）、`step-*.csv`（17）、`kbatch-shell128/200.csv`、`heavy-shell128/200.csv` + 摘要、`flood-shell200*.csv/.txt`、`pauseflood-shell200*.csv/.txt`、`repair-*.txt`、`clear-*.txt`、tick/monitor/auditdeep CSV、`standalone-geometries.csv`（最终独立版）、`wall-shell64*.csv/.txt`、`wall-shell128-partial-on-A.csv`、B 冒烟 CSV（`bench-B-smoke.csv`、`B-step-*.csv`、`auditdeep-*B*.txt`） |
| `final-Aplusfix-3A9582/` | jar `3A958206…` 上 final-core CSV/run-log/transcript/控制台日志的快照（墙测试之前） |
| `final-B-F910CD9E/` | B 诊断探针输出（`auditdeep-status-probe-B.*`、控制台日志）+ B 冒烟 CSV |
| `pre-Aplusfix-19-00/` | jar `BED3C124…` 上的完整修复前数据集：`csv/`（final-core + control）、`run-log-final-core.json`、`run-log-control-19-00.json`、transcript、控制台日志、`analysis-output.txt`；`wall-shell128-partial-on-A.csv` 副本 |
| `smoke-current-jar/`, `current-jar-reference-wall-shell64/`, `dryrun-candidate-8065/` | 更早的 jar 验证、13:40 墙参考、pre-Path-B 候选 dry run |
| `bridge-src/` | `SBStressPlugin.java`（最终版，SHA 见 §1）、`plugin.yml`、`SBStress.jar`（44,612 B `2B71DFC8…`） |
| `scripts/` | `server_ctl.ps1`, `rcon_stop.py`, `rconlib.py`, `rcon_cli.py`, `monitor.py`, `monitor_runtime.py`, `run_matrix.py`, `probe_audit_status.py`, `probe_audit_status_B.py`, `test_async_audit.py`, `analyze.py` |
| `standalone/` | 最终独立版 jar `C85D464C…`（381,733 B）、`standalone-geometries.csv` 副本（CA8744A5…）、`standalone-bench-final.csv`、`r512-*` 极端 CSV/MD、`geometry-bench.log`、`README.md`；暂定修复前副本命名为 `*-provisional-*` |
| `logs/` | 服务器控制台日志、run_matrix 输出、stderr 日志；`final-jar-sha256.txt` |
| `rcon-transcript-final.log`, `rcon-transcript-final-wall.log`, `rcon-transcript-control-19-00.log`, `run-log-final.json`, `run-log-final-wall.json` | A final-core、wall、control 的命令 transcript / 用例日志 |
| `NOTES-smoke-13-40-jar.md` | 13:40 jar 上的详细冒烟记录 / 插件 bug 修复 |

关键溯源哈希：最终 A Paper jar `3A958206015C0164AA7C3C6FFAB55A7FEC2119BB1515BC08674F5391D7BA9802`（395,017 B，19:31:24）；最终 B Paper jar `F910CD9EA8AD80F20DCD57CA6A4016E6BCE6383ABF1C9F6CDD76A8173C33DEF4`（395,288 B，19:55:01）；SealEngine.java `31E585687CEB82BD69CDE2E840C839E3CF665F5AB06F458DFB472CE5CC91D206`（A 与 B 均相同）；修复前 Paper jar `BED3C124458802F962F19F4767D2D90ED9434089E3BB4C856FD48EA4D30C3C4D`（19:00:30）；最终独立版 jar `C85D464C5EEBAF8449BE631A9711D4A0642B6304D445EDB744264A9C5E909747`（381,733 B，19:31:21）；最终独立版 CSV `CA8744A59C2D270CDB7AE82697711E49B17C646A0D036196F3253D091628A9D3`（19:37:05）；SBStress jar `2B71DFC8E593C7A662E393A3D98809131082B6CE84ACB6DCD2565977424E1DBD`。
