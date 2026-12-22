**简体中文** | [English](REPORT.md)

# Starbeam 1.1 — Paper 1.20.1 实机 smoke 测试报告

- **日期 / 时区**：2026-12-21，Asia/Shanghai（以下所有时间戳均为本地时间，取自 Paper 控制台日志）。
- **负责人**：`live-v11`（子代理），工作目录 `starbeam-project/benchmark-suite`。
- **服务器目录**：`servers/paper-starbeam`（只动过这台服务器；GC5/Forge 服务器未动）。
- **产出**：`results/v1.1/live-smoke/`（本报告、日志、RCON 记录、CSV、归档/SBM 样本、1.0 备份、分析脚本）。
- **未提交任何 commit，未修改 starbeam 源码/测试/文档/pom，也未修改 benchmark-suite harness。** 产出之外唯一的改动在 `servers/paper-starbeam/**`（插件 jar、配置、插件数据、世界、日志）。

## 0. 摘要（TL;DR）

| # | 测试 | 结果 |
|---|---|---|
| 1 | 1.1 启动（`Starbeam ready`、v1.1、新配置字段、status/topo/coalesce） | **PASS**（三个 jar 均已测试） |
| 2 | `/starbeam auditdeep` | 运行时处于 RUNNING/quiescent 时 **PASS**：`verify=OK partitionVsBfsOracle=MATCH` |
| 3 | `/starbeam selftest` | 在基准配置 `barrier-list: [GLASS]` 下 **FAIL 2/8** — 配置/策略不匹配，而非引擎问题：`SelfTest` 建造的是 **STONE** 房间，当只有 GLASS 是屏障时 STONE 是 PASSABLE。13:06 jar 在 `barrier-list: [GLASS, STONE]` 下 **PASS 8/8**。13:24:37 jar 上 **FAIL 6/8**（引擎回归，见 §5.3）。**最终 13:40:34 jar：PASS 8/8**（`SELFTEST PASS passed=8 failed=0`，§2.3）。 |
| 4 | 归档 v2：save / archivecheck / archiveload / auditdeep | **PASS**（groups=1 rev=202；文件头 `#STARBEAM-GROUP-ARCHIVE v2`） |
| 5 | SBM v2：sbm-save / sbm-verify / sbm-info | **PASS**（bytes=443 rev=203 generation=1） |
| 6 | SBBench 实机：box10、box16、net4、shell64、box5、shell128 | 13:06 jar 上 **PASS**，针对 1.0 编译的 `SBBench.jar` 未改动（二进制兼容）；每个 baseline/toggle/batch 判定均符合预期 |
| 7 | SBBench 实机 `shell200`（2 GB 堆） | 1.0 超时之处，**1.1 上 PASS**：baseline `wait_ms=22927.4`、SEALED、群大小 7,762,392，整个几何墙钟 66 s。并非 OOM。 |
| 8 | 1.1 实机 < 1.0？ | **大壳上是的**（shell128 baseline 总计 5002 vs 9089 ms = −45 %；shell64 689 vs 848 ms = −19 %）；小形状持平 / 由 tick 调度与预热主导。shell200：1.1 成功，1.0 失败。 |
| 9 | 合并 / pause+notify（13:06 jar） | **FAIL — 服务器挂起 → Paper watchdog 关闭服务器。** 真实的 1.1 bug：重试在 `flush()` 内部使用了 0 延迟的 `runTask`；Paper 在同一 tick 运行它 → 无界递归（<1 s 内 `deferredTicks=52820`）。日志：`server-console-run2-pause-hang.log`。 |
| 10 | 合并 / pause+notify 复测（13:24:37 listener 修复版 jar） | **PASS**：pending=1，deferredTicks 缓慢增长（9 s 内 5→14→22），无 watchdog；resume → pending=0、accepted==applied、quiescent，ABA 恢复+notify 被合并（`duplicates=1`），A=24 OPEN 然后修复为 A=27 SEALED，auditdeep MATCH。 |
| 11 | 13:24:37 jar 整体 | **否决作为最终版**：listener 修复已通过验证，但引擎 `TINY_GROUP_CELLS=512` 改动在小群上存在 `ArrayIndexOutOfBoundsException: Index 4010 out of bounds for length 3920` 回归（selftest `s1-open`，以及任何小群状态变化；`auditdeep` → `verify=FAIL`）。 |
| 12 | 最终引擎修复版 jar（13:40:34，SHA256 8463…B929） | **所有最终检查均 PASS**：selftest 8/8 PASS；auditdeep OK/MATCH；pause+notify：pending=1，9 s 内 deferredTicks 5→14→22，无挂起，resume 后 pending=0 / A=24 OPEN / MATCH，修复后 A=27 SEALED / MATCH；`build clear` A=0（8.4 ms）；`SBBench box10` DONE（baseline 30.09 ms，所有判定符合预期）。shell200 未在最终 jar 上重跑。 |

主要结论：**1.1 的实机性能优势是真实的（尤其是 shell64/128/200），归档 v2/SBM 路径在实机服务器上可用，最终 13:40:34 jar 通过了 selftest 8/8、pause+notify 合并/ABA（无挂起、pending 得到保留、resume 后正确排空）以及一次 box10 基本检查运行。** 过程中发现并修复了两个真实的 bug：(a) 13:06 的合并重试在 `flush()` 内部使用了 0 延迟的 `runTask`，因此处于暂停/积压的 worker 导致同 tick 递归、<1 s 内 52 820 次延迟，以及 Paper watchdog 关闭服务器（已在 13:24:37 修复，并实机验证）；(b) 13:24:37 的 `TINY_GROUP_CELLS=512` 构建随后在小群更新时抛出 `ArrayIndexOutOfBoundsException: Index 4010 out of bounds for length 3920`（已在最终 13:40:34 jar 中修复，并实机验证）。两者在本报告中都有日志与明确的复测。

## 1. 环境、输入、配置与清理

| 项目 | 值 |
|---|---|
| 操作系统 | Windows 11 (x64)，`C:\Users\tenfr\Documents\deepseek-harness\第四工作区` |
| Java | `C:\Program Files\Java\jdk-17\bin\java.exe`，Java HotSpot 17.0.9+11-LTS-201 |
| Paper | `paper-1.20.1-196.jar`（42,330,582 B），git-Paper-196（MC 1.20.1），离线模式，平坦世界（`level-type=minecraft\:flat`），`view-distance=4` |
| JVM 参数 | `-Xms1G -Xmx2G -jar paper-1.20.1-196.jar nogui`（默认 2 GB 堆，与 1.0 运行相同） |
| RCON | `127.0.0.1:25578`，密码 `<redacted-local-test-password>`；本次运行编写的客户端：`rcon.py`；所有命令/响应见 `rcon-transcript.log` |
| Bridge | `plugins/SBBench.jar` 14,724 B，针对 **1.0** API 编译（`bridge-src/SBBenchPlugin.java`，未改动）。无需重新编译；它在每个 1.1 jar 上都能运行。 |
| Starbeam jar | `13:06:55, 374,027 B` 首个 1.1 构建 → 主要实机基准/归档 + 第一次暂停测试。`13:24:37, 378,998 B, SHA256 CD6845083C1C97C1C979D19F3AB9406A4FEF0F71224CB22D34EF92328961F336` listener 修复 + TINY_GROUP_CELLS 构建 → 暂停复测；发现引擎回归。**最终**：`13:40:34, 379,063 B, SHA256 846359A1C0918CF4EE2D899B99D0C861F2890C0C4E469670031B53860449B929`（已校验安装文件哈希）— 修复可变域 `BinaryStarMap.offset` 越界（19 处邻接访问现由 `map.contains` 守卫），同时保留 TINY_GROUP_CELLS=512 → 最终 selftest + 暂停复测 + box10（`server-console-run7-final.log`）。 |
| 配置（原始） | `regions.mode: multi`，preload 为 true，`bench` 世界 `world`，原点 `(-8,-64,-8)`，尺寸 `224x320x224`；`policy.mode: barrier-list`，`barrier-list: [GLASS]`；`runtime.queue-capacity: 1024`；archive 启用；`debug.auto-audit: true`。当时不存在 `runtime.coalesce-window-ms` / `test.center-*` 键。 |
| 配置改动（本次运行；除非另有说明，否则保留在最终配置中） | 1) 新增 `runtime.coalesce-window-ms: 250`（显式设置；默认值也是 250，日志打印 `runtime.coalesceWindowMs=250`）。2) 新增 `test.center-x/y/z: 100` — 默认测试中心是 `scan.center` (0,80,800) ⇒ 测试点为 (0,160,800)，**在 bench 区域 z∈[−8,215] 之外**，所以第一次 selftest 建在了所有已加载区域之外。3) 为 selftest PASS / shell200 / listener 复测临时使用 `barrier-list: [GLASS, STONE]`（见 §2/§4/§5）；结束时恢复为 `[GLASS]`。最终配置快照：`config-final.yml`。 |
| 1.0 数据清理 | 移到 `backup-1.0/`：`world/`、`world_the_end/`、`plugins/Starbeam/lang/`（过时的 1.0 覆盖文件、旧文案）、`plugins/SBBench/{DONE,live-results.csv}`、`plugins/Starbeam-1.0.jar`、`logs/`，外加原始 `config.yml` 的副本。注意：这个 1.0 服务器目录中**完全没有** `group-archive/` 或 `*.tsv`（只有 `config.yml` + `lang/`），因此“1.1 拒绝 v1 群归档”的迁移路径无法实机演练。 |
| 用于对比的 1.0 基线 | `results/live/paper-live-run1.csv` 与 `paper-live-run1.log`（保持只读） |

启动命令（在 `servers/paper-starbeam` 下运行，由后台任务管理；日志同时镜像到 `server-console.log`）：

```powershell
& 'C:\Program Files\Java\jdk-17\bin\java.exe' -Xms1G -Xmx2G -jar paper-1.20.1-196.jar nogui *> results\v1.1\live-smoke\server-console.log
```

## 2. 启动、状态与 selftest（13:06 首个 1.1 jar）

### 2.1 启动 — PASS

Run 1，干净的平坦世界（1.0 世界已移走）。`server-console-run1.log`：

```
[13:13:33 INFO]: [Starbeam] Loading server plugin Starbeam v1.1
[13:13:36 INFO]: Done (6.170s)! For help, type "help"
[13:13:40 INFO]: [Starbeam] Baseline ready: scannedBlocks=16056320 barrierCells=0 scanMs=3137 indexMs=41 rev=1 groups=0 A=0 ... topo[built=0,single=0,multi=0,complex=0,dirty=0] map[pages=3920 allBarrier=0 allPassable=3920 mixed=0 barrierCells=0] ...
[13:13:40 INFO]: [Starbeam] Runtime started: status=RUNNING epoch=1 policy=barrier-list-v1[GLASS,] accepted=0 applied=0 queue=0/1024 ...
[13:13:40 INFO]: [Starbeam] Region bench loaded: [-8..215, -64..255, -8..215] 224x320x224 rev=1 A=0 groups=0 initMs=3208
[13:13:40 INFO]: [Starbeam] Starbeam ready (attempt 1): mode=multi regions=1 loaded=1 | region=bench world=world origin=(-8,-64,-8) domain=224x320x224 epoch=1 status=RUNNING epoch=1 policy=barrier-list-v1[GLASS,] ... | engine: rev=1 groups=0 A=0 AIndex[...] topo[built=0,single=0,multi=0,complex=0,dirty=0] map[pages=3920 allBarrier=0 allPassable=3920 mixed=0 barrierCells=0] batches=0 lastBatchMs=0.000 scanMs=3137 lastBatchAt=1970-01-01T00:00:00Z | sync: events=0 locations=0 sameClassIgnored=0 toggles=0 batches=0 deferredLocs=0 rejectedBatches=0 quiescent=true | oracle=off calls=0 deferred=0 errors=0 oracleMs=0.000 | coalesce: windowMs=250 pending=0 peakPending=0 enqueued=0 duplicates=0 flushes=0 deferredTicks=0 coalescedSubmits=0 rejectedAttempts=0 retriedKeys=0 discarded=0 slowEpisodes=0 maxDeferMs=0.0 avgDeferMs=0.0 backlog=false
```

- Version 1.1 已加载，出现 `Starbeam ready`，配置摘要打印 `runtime.queueCapacity=1024 runtime.coalesceWindowMs=250`。
- 出现新的 1.1 指标：`topo[built,single,multi,complex,dirty]`、`sync: ... deferredLocs=0 rejectedBatches=0 quiescent=true`、`coalesce: windowMs=250 pending=0 peakPending=0 enqueued=0 duplicates=0 flushes=0 deferredTicks=0 coalescedSubmits=0 rejectedAttempts=0 retriedKeys=0 discarded=0 slowEpisodes=0 maxDeferMs=0.0 avgDeferMs=0.0 backlog=false`。
- 启动/status/lastBatch 中**任何地方都没有 `reroot`/`anchor` 字样**。
- `/starbeam status`（13:13:50）返回同样的 engine/topo/sync/coalesce 行，外加 `lastBuild=-`；`/starbeam runtime` 显示 `syncRegions: busyRegions=0 bench=quiescent[...]`。
- `/starbeam help` 列出 `notify <x> <y> <z>`、`runtime`（通过 SUBS；帮助行显示 `notify`）、`archivecheck`、`archiveload`、`sbm-*` 等（`rcon-transcript.log` 13:13:50）。

### 2.2 Selftest — 前两次 FAIL 源于配置/测试位置，而非引擎

- Run 1（13:13:54，原始配置，测试中心默认 **0,160,800**）：`SELFTEST FAIL passed=2 failed=6` — 全部为 `room5 … A=0 expected baseline 0 + 27`。原因：`(0,160,800)` **位于** `bench` 区域 `[-8..215, -64..255, -8..215]` **之外**；`/starbeam build …`/selftest 没有覆盖测试点的区域。A=0 时的 `auditdeep` 平凡地得到 `verify=OK partitionVsBfsOracle=MATCH`。
- Run 2（13:15:07，加入 `test.center-*: 100` 并重启后，仍为 `barrier-list: [GLASS]`）：测试现在运行在 `100,100,100`（bench 内），但仍然 `SELFTEST FAIL passed=2 failed=6`。`/starbeam build room5` 返回 `toggles=0 A+0 A-0 … groups=0 A=0 ms=0.000`。原因：`SelfTest`/`buildRoom5` 用 **STONE** 建造房间；在仅 `[GLASS]` 的 `barrier-list` 策略下，`STONE` 是 PASSABLE（只有 GLASS 是屏障），因此找不到任何屏障/A。**不是引擎 bug。**
- Run 3（13:21:23，`barrier-list: [GLASS, STONE]`，重启）：**`SELFTEST PASS passed=8 failed=0`**（先用 `/starbeam build clear` 清除了遗留房间；基线 A=0）：
  ```
  [Starbeam] Starbeam in-world self-test at 100,100,100 (baseline A=0 groups=0; test-area delta assertions)
  [Starbeam]   PASS clean area has no test-area A/groups
  [Starbeam]   PASS room5: A=27, one SEALED group
  [Starbeam]   PASS room5 break: A=24, OPEN, 3 PASSABLE boundary cells (shadow column)
  [Starbeam]   PASS room5 repair: A=27, SEALED again
  [Starbeam]   PASS two rooms: A=18, 2 SEALED groups
  [Starbeam]   PASS door: A=19 and the two rooms merge into one group
  [Starbeam]   PASS S1: A=1, OPEN with six PASSABLE neighbours; Column=63 is not SEALED
  [Starbeam]   PASS cleanup: A=0
  [Starbeam] SELFTEST PASS passed=8 failed=0
  ```
  随后是 `auditDeep: verify=OK partitionVsBfsOracle=MATCH`，status `A=0 groups=0 quiescent=true`，`accepted=8 applied=8`。
- `[GLASS, STONE]` 不会损害基准：在平坦世界上基线为 `barrierCells=0 groups=0 A=0`（STONE 地面不会封闭空气）；在此策略下重跑的 `/sbbench run box10` 正常完成（`live-results-box10-glasstone.csv`），shell200 也是在该策略下运行的（§4）。
- `live-results-main.csv` 与 `live-results-shell128.csv` 中的所有 SBBench 结果都是在改动之前、原始 **`barrier-list: [GLASS]`** 策略下采集的。

### 2.3 最终 jar（13:40:34，379,063 B，SHA256 846359A1…B929）— selftest PASS 8/8

全新的平坦世界（之前的 run6 世界移到 `backup-run6-teardown-world/`），`barrier-list: [GLASS, STONE]`，`test.center-*: 100`。`server-console-run7-final.log`，记录 13:41:15–13:41:26：

- 启动：`Loading server plugin Starbeam v1.1` 13:41:15，`Done (3.494s)` 13:41:17，`Starbeam ready (attempt 1)` 13:41:19，带有 `baseline scannedBlocks=16056320 barrierCells=0 scanMs=931 indexMs=28 rev=1 groups=0 A=0`、`policy=barrier-list-v1[GLASS,STONE,]`、`runtime.coalesceWindowMs=250`。（此处 scanMs=931，对比之前的 3137–5621 — 是操作系统文件缓存已热，不是代码对比。）
- 13:41:26 的 `/starbeam selftest` — **全部 8 项 PASS**：
  ```
  [Starbeam] Starbeam in-world self-test at 100,100,100 (baseline A=0 groups=0; test-area delta assertions)
  [Starbeam]   PASS clean area has no test-area A/groups
  [Starbeam]   PASS room5: A=27, one SEALED group
  [Starbeam]   PASS room5 break: A=24, OPEN, 3 PASSABLE boundary cells (shadow column)
  [Starbeam]   PASS room5 repair: A=27, SEALED again
  [Starbeam]   PASS two rooms: A=18, 2 SEALED groups
  [Starbeam]   PASS door: A=19 and the two rooms merge into one group
  [Starbeam]   PASS S1: A=1, OPEN with six PASSABLE neighbours; Column=63 is not SEALED
  [Starbeam]   PASS cleanup: A=0
  [Starbeam] SELFTEST PASS passed=8 failed=0
  ```
- `starbeam auditdeep` → `auditDeep: verify=OK partitionVsBfsOracle=MATCH`；`starbeam build clear` → `toggles=0 A+0 A-0 ... groups=0 A=0 ms=0.000`；`starbeam groups` → `groups=0 A=0`；再次 `auditdeep` 得到 OK/MATCH。**13:24:37 的 S1 AIOOBE 已修复；S1 步骤与 cleanup 均 PASS。**

## 3. 归档 v2 与 SBM v2（13:06 jar，`[GLASS]` 策略）

设置：在空世界上，98 次 `/starbeam set x y z GLASS` 在测试中心 `(100,100,100)` 周围的 `(98..102, 98..102, 98..102)` 建起一个 5×5×5 的玻璃壳（98 个屏障格）→ `A=27`、`groups=1`、`g0 SEALED size=27`；`auditdeep` OK/MATCH。（`/starbeam set` 走直接管理员路径，共 98 批；`/starbeam save` 看到 revision=202，因为之前的 SBBench 运行已经推进了运行时 revision。）

RCON 原始输出（`rcon-transcript.log` 13:17:32）：

```
>>> starbeam save
[Starbeam] [bench] group archive saved: groups=1 revision=202 file=plugins\Starbeam\group-archive\regions\bench\latest.tsv

>>> starbeam archivecheck
[Starbeam] [bench] archive matches current engine: groups=1 revision=202

>>> starbeam archiveload
[Starbeam] [bench] archive loaded: groups=1 revision=202 runtimeRev=203 engine rev=203 groups=1 A=27 AIndex[size=27, densePages=1, denseLookups=435, sparseLookups=23, sparseSize=0] topo[built=0,single=0,multi=0,complex=0,dirty=0] map[pages=3920 allBarrier=0 allPassable=3919 mixed=1 barrierCells=98] batches=202 lastBatchMs=0.052

>>> starbeam auditdeep
[Starbeam] auditDeep: verify=OK partitionVsBfsOracle=MATCH

>>> starbeam sbm-save
[Starbeam] [bench] sbm v2 saved: bytes=443 revision=203 generation=1 mixedPages=1 file=...\plugins\Starbeam\starmap\regions\bench\domain.sbm

>>> starbeam sbm-verify
[Starbeam] [bench] sbm archive matches current engine: revision=203 generation=1 mixedPages=1

>>> starbeam sbm-info
[Starbeam] [bench] sbm: bytes=443 revision=203 generation=1 mixedPages=1 requiredFeatures=0
```

- 归档文件开头几行（副本 `archive-v2-latest.tsv` 是 `archiveload`/`sbm-save` 之后 rev 203 的重新保存；第一次保存是 rev 202 — 相同的 v2 格式）：
  ```
  #STARBEAM-GROUP-ARCHIVE v2
  #engine 1.1 format 1.1 topology pages16
  #world world origin -8 -64 -8 revision 203 epoch 1 policy barrier-list-v1[GLASS,] domain 224 ...
  ```
- 写入的文件：`plugins/Starbeam/group-archive/regions/bench/{groups-rev202.tsv,latest.tsv}`（另有来自空基线的极小 `groups-rev0.tsv`）、`plugins/Starbeam/starmap/regions/bench/{domain.sbm,domain.sbm.prev}`；副本 `archive-v2-latest.tsv`、`sbm-v2-domain.sbm`。
- 限制：`archiveload` 是针对运行中引擎的进程内加载/校验（不是从磁盘以新进程重载）；世界/引擎已经与归档一致。这个服务器副本中不存在 v1 归档，因此未观察到跨版本拒绝（`v1 rejected`）。在 status 中，27 格的群 `topo[built=0,...]` 一直为零（状态仍然正确：groups=1 A=27 且 audit MATCH）；未进一步调查。

## 4. 通过 SBBench 的实机基准（13:06 jar；`SBBench.jar` 针对 1.0 API 编译，未改动）

通过 RCON 下发的命令，每条都等待 `plugins/SBBench/DONE`（或 `FAILED`）：

```
/sbbench run box10,box16,net4,shell64,box5   → DONE 13:16:41   (live-results-main.csv)
/sbbench run shell128                        → DONE 13:17:08   (live-results-shell128.csv)
/sbbench run shell200                        → DONE 13:22:45   (live-results-shell200.csv; under [GLASS, STONE], 2 GB heap)
/sbbench run box10                           → DONE 13:21:29 / 13:21:29 under [GLASS, STONE] (live-results-box10-glasstone.csv)
```

`live-results-main.csv` 与 `live-results-shell128.csv` 是纯 `[GLASS]`；`shell200` 与确认用的 `box10` 是在 selftest PASS 之后于 `[GLASS, STONE]` 下运行的（基线 A=0；SBBench 只使用 GLASS；STONE 地面是屏障但不会产生 A）。SBBench 的 `clear` 行把 `build/notify/wait/total = 0` 硬编码 — 真实的 clear 成本不在 CSV 中（见 shell200 说明）。

### 4.1 基线与正确性

1.0 的数字来自 `results/live/paper-live-run1.csv`；1.1 来自上面的 CSV。所有时间单位为 ms，墙钟计时。

| 几何 | 1.0 构建 | 1.0 等待 | 1.0 总计 | 1.0 群数/大小/判定 | 1.1 构建 | 1.1 notify | 1.1 等待 | 1.1 总计 | 1.1 群数/大小/判定 |
|---|---|---|---|---|---|---|---|---|---|
| box5 | 17.71 | 64.48 | 84.15 | 1 / 125 / SEALED | 0.26 | 0.20 | 14.24 | 14.69 | 1 / 125 / SEALED |
| box10 | 2.46 | 28.29 | 31.34 | 1 / 1000 / SEALED | 4.37 | 2.70 | 71.21 | 78.28 | 1 / 1000 / SEALED |
| box16 | 6.00 | 55.21 | 63.16 | 1 / 4096 / SEALED | 14.04 | 1.44 | 46.60 | 62.08 | 1 / 4096 / SEALED |
| net4 | 2.35 | 58.23 | 61.83 | 1 / 2880 / SEALED | 11.08 | 2.27 | 49.50 | 62.85 | 1 / 2880 / SEALED |
| shell64 | 20.05 | 822.25 | 848.41 | 1 / 238328 / SEALED | 26.92 | 15.68 | 646.63 | 689.23 | 1 / 238328 / SEALED |
| shell128 | 100.82 | 8976.31 | 9089.09 | 1 / 2000376 / SEALED | 98.56 | 18.97 | 4884.74 | 5002.27 | 1 / 2000376 / SEALED |
| shell200 | 201.41 | −1（90 s 超时） | 258.96 | 0 / 0 / UNAVAILABLE | 544.68 | 115.29 | 22927.43 | 23587.41 | 1 / 7762392 / SEALED |

- **正确性**：对全部 1.1 行的脚本检查（`analyze.py`）：每个 baseline 都是 SEALED（`a=true`），每个 toggle 交替 OPEN/SEALED，`batch_open` OPEN，`batch_restore` SEALED，`clear` groups=0 OPEN — **没有问题**。1.0 唯一有问题的行是 shell200 UNAVAILABLE。
- **等待包含 tick 调度**：toggle 等待有一个约 14–16 ms 的下限（1 个服务器 tick 最坏约 50 ms，加上 worker 唤醒），所以小形状的差异是噪声；这些实机墙钟数字**不可**与内核计算数字比较，也没有与它们混用。
- **预热**：1.1 中顺序是先 box10（baseline 等待 71 ms，JIT/类加载），最后 box5（14 ms）；1.0 先跑 box5（64 ms），再跑 box10（28 ms）。因此 box10 的 baseline 回退是首个几何的预热假象，而非稳态差异；box16/net4 持平。

### 4.2 Toggle 与批量等待

| 几何 | 1.0 toggle 等待中位数 [min–max], n | 1.1 toggle 等待中位数 [min–max], n | 1.0 batch_open / restore 等待 | 1.1 batch_open / restore 等待 |
|---|---|---|---|---|
| box5 | 15.32 [2.23–17.86], 20 | 14.93 [14.09–16.17], 20 | 30.04 / 14.29 | 14.97 / 15.02 |
| box10 | 15.28 [2.74–19.22], 20 | 14.81 [14.16–15.90], 20 | 14.95 / 14.92 | 14.76 / 14.27 |
| box16 | 15.40 [6.91–31.03], 20 | 15.27 [14.37–16.37], 20 | 30.68 / 15.19 | 15.51 / 15.20 |
| net4 | 15.60 [4.28–16.59], 10 | 15.26 [14.95–15.88], 10 | 11.51 / 15.21 | 14.60 / 15.41 |
| shell64 | 17.41 [15.25–282.94], 6 | 15.25 [14.44–15.82], 6 | 47.87 / 15.02 | 30.77 / 14.99 |
| shell128 | 66.39 [7.98–130.84], 4 | 15.44 [15.03–15.57], 4 | 142.63 / 15.71 | 14.62 / 15.35 |
| shell200 | n/a | 38.39 [15.29–61.48], 2 | n/a | 90.99 / 29.85 |

- 1.1 的大壳编辑不再拉长等待：shell128 toggle 中位数 15 ms，1.0 为 66 ms；shell128 的 `batch_open` 14.6 ms 对 142.6 ms；shell200（2.0M→7.76M A）batch_open 91 ms，restore 30 ms。
- 1.1 shell200：整个 `/sbbench run shell200` 耗时 **66 s 墙钟**（13:21:39 开始 → 13:22:45 DONE；各几何的日志行见 `server-console-run3.log`）。上报的行合计只有 23.8 s，因为 CSV 的 `clear` 行硬编码为零；紧接着捕获的 status（`rcon-transcript.log` 13:22:53）显示 **`lastApplyMs=38776.102`**，即 clear 批（移除 237,608 个屏障、解散 7.76M 格的群）耗时 **≈38.8 s**。运行后 JVM 工作集约 1.88 GB（无 OOM；服务器保持 quiescent；`auditdeep verify=OK/MATCH`）。
- 1.0 shell200：17:04:32 的 `/sbbench run shell200` 在 90 s 后命中 `waitRevision timeout: before=234 now=234`（`baseline wait timeout`），随后又有 60 s 的 clear 超时，17:07:04 DONE；该行为 UNAVAILABLE。因此 **1.1 在 2 GB 下完成了 1.0 无法完成的事**，但 1.1 的 shell200 端到端仍有约 66 s 墙钟，并且几乎吃满整个 2 GB 堆 — 不要把 CSV 中的 23.6 s baseline 当作总成本。
- 逐行完整数据：`live-results-main.csv`、`live-results-shell128.csv`、`live-results-shell200.csv`、`live-results-box10-glasstone.csv`；生成的表格：`comparison-analysis.md`。

### 4.3 对“1.1 实机 < 1.0”的结论

- **大形状：1.1 明显胜出** — shell64 −18.8 %，shell128 baseline 总计 **−45.0 %**；shell128 编辑从约 66/143 ms 降到约 15 ms；shell200 只有在 1.1 上才能完成。
- **小形状（box5/10/16/net4）：持平**，在 tick 调度/预热噪声范围内；1.1 的中位数更紧凑（慢离群值更少）。
- 这些是每个版本各一次运行的实机墙钟数字；内核结果（`results/v1.1/perf.csv` 等）是分开的，未在此混用。

## 5. 合并 / ABA smoke 测试

### 5.1 13:06 jar — pause + 延迟 notify → **服务器挂起，watchdog 关闭（bug）**

步骤（全部经由 RCON；`rcon-transcript.log` 13:18:22–13:19:40，`server-console-run2-pause-hang.log`）：

1. 状态：玻璃房间 A=27 SEALED（rev 203），quiescent。`starbeam runtime pause` → “runtime paused: ... accepted=203 applied=203”。
2. `forceload add 96 96 112 112`（100,100 处的 chunk 此前未加载；在此之前 `/setblock` 提示 “That position is not loaded”）。
3. `setblock 102 100 100 minecraft:air` → “Changed the block”；`starbeam notify 102 100 100` → accepted=204、applied=203、`busyRegions=1`、`pending=0`（worker 暂停期间入队；尚未延迟）。
4. `setblock 100 102 100 minecraft:air`；`starbeam notify 100 102 100`。
5. 服务器**立即**停止响应：日志第 104 行（13:18:38 WARN）：
   ```
   [Starbeam] event bridge coalescing window (250ms) exceeded: still deferring 1 pending position(s); ... | busyRegions=1 bench=busy[status=RUNNING,accepted=204,applied=203,queue=0/1024] | windowMs=250 pending=1 peakPending=96776 enqueued=251977 duplicates=0 flushes=106 deferredTicks=52820 coalescedSubmits=0 rejectedAttempts=0 retriedKeys=0 discarded=0 slowEpisodes=1 maxDeferMs=0.0 avgDeferMs=0.0
   ```
   <1 s 内 `deferredTicks=52820`（同一 tick 中 52 820 次延迟迭代）。
6. 随后 Paper watchdog 每 5 s 转储同一份主线程栈：第 109 行 `The server has not responded for 10 seconds!` … 共 **11 次 thread dump**，到第 356 行 `The server has not responded for 60 seconds!` 结束。每次转储的顶部栈帧：
   ```
   Starbeam-1.1.jar//dev.starbeam.paper.StarbeamListener.scheduleFlush(StarbeamListener.java:139)
   Starbeam-1.1.jar//dev.starbeam.paper.StarbeamListener.flush(StarbeamListener.java:172)
   Starbeam-1.1.jar//dev.starbeam.paper.StarbeamListener$$Lambda$5660/...run(Unknown Source)
   org.bukkit.craftbukkit.v1_20_R1.scheduler.CraftTask.run(CraftTask.java:101)
   org.bukkit.craftbukkit.v1_20_R1.scheduler.CraftScheduler.mainThreadHeartbeat(CraftScheduler.java:480)
   ...
   ```
   （后续转储显示 `CraftScheduler.toString`/`parsePending`/`CraftTask.<init>`，因为循环正在分配新任务）。
7. 13:19:40 第 754 行 `Stopping server`（Paper WatchdogThread）— 服务器自行保存并退出。我在 13:18:39（"starbeam runtime"）和 13:19:40（"starbeam status"）的 RCON 命令挂起约 60 s，并在插件关闭后返回 `plugin is disabled`。
8. 13:21:12 的重启基线重新扫描了持久化世界：`barrierCells=96 groups=1 A=22`（两个洞，房间 OPEN）— 与两次世界编辑都在挂起前写入一致。

**根因（由 13:24 的修复 diff 确认）：** `flush()` 的延迟分支调用 `scheduleFlush()`，而后者在已经运行的同步任务内部使用了 `Bukkit.getScheduler().runTask(...)`（0 延迟）。Paper 1.20.1 的 `CraftScheduler.mainThreadHeartbeat` 会在**同一个 tick heartbeat** 中运行在运行中任务里排队的 0 延迟任务，因此 `flush → scheduleFlush → flush → …` 无界递归；worker 被暂停，所以区域一直不处于 quiescent。修复：重试调度移到 `FlushPolicy` + `runTaskLater(delay>=1 tick)`，采用单调退避 1→2→5→10 tick（`scheduleRetry()`），外部入口仍用 `runTask`，并会加速/取消等待中的延迟重试。已在 §5.2 验证。

### 5.2 13:24:37 listener 修复版 jar（SHA256 CD68…F336）— **复测 PASS**

全新的平坦世界（之前的世界移到 `backup-s1-regression-world/`），`[GLASS, STONE]`，基线 `A=0 barrierCells=0`。在 5³ 壳上 `starbeam set` ×98 GLASS → `rev=98 groups=1 A=27 SEALED`，`auditdeep OK/MATCH`。`forceload add 96 96 112 112`。日志：`server-console-run6-listenerfix-selftest-skip.log`；记录 13:31:39–13:32:10。

| 时间 | 操作 | accepted/applied | pending | deferredTicks | duplicates | slowEpisodes |
|---|---|---|---|---|---|---|
| 13:31:39 | `runtime pause`；`setblock 102 100 100 air`；`notify (102,100,100)` | 99 / 98（busy） | 0 | 0 | 0 | 0 |
| 13:31:47（+1.2 s） | 在 13:31:46 的 `setblock 100 102 100 air` 与 `notify (100,102,100)` 之后 | 99 / 98 | **1** | **5** | 0 | 1 |
| 13:31:51（+5.2 s） | 无进一步命令 | 99 / 98 | 1 | **14** | 0 | 1 |
| 13:31:55（+9.2 s） | 无进一步命令 | 99 / 98 | 1 | **22** | 0 | 1 |
| 13:32:01 | `setblock 100 102 100 glass`；`notify (100,102,100)` | 99 / 98 | 1 | 36 | **1** | 1 |
| 13:32:03（resume 后 +1.5 s） | 13:32:01 执行 `runtime resume` | **99 / 99**（quiescent） | **0** | 37 | 1 | 1 |
| 13:32:10 | `setblock 102 100 100 glass`；`notify (102,100,100)` | 100 / 100 | 0 | 37 | 1 | 1 |

- DeferredTicks 增长：**9.2 s 内 5 → 14 → 22**（经过 1→2→5→10 tick 的爬升后约 2/s，而不是 5×10⁴/s）。只有**一条** `coalescing window (250ms) exceeded` 警告（13:31:46），`slowEpisodes=1`。RCON 每次调用都立即响应；**没有 thread dump、没有 "has not responded"、没有 watchdog**。
- resume 之后（13:32:03）：`coalescedSubmits=1 flushes=2 maxDeferMs=15543.9 avgDeferMs=15543.9 backlog=false`；`A=24`、`groups=1`、`g0 OPEN size=24` — 排队的第一批只破坏了 `(102,100,100)`；延迟的 `(100,102,100)` 破坏+恢复对被合并（`duplicates=1`），最终世界状态（GLASS）与星图一致，因此 diff 是空操作（ABA 安全；`sameClassIgnored=1`、`toggles=1`）；`auditdeep: verify=OK partitionVsBfsOracle=MATCH`。
- 13:32:09 修复 `(102,100,100)` 为 GLASS + notify → 13:32:10 status `accepted=100 applied=100 quiescent=true A=27 groups=1`，`at 100 100 100` → `Current(SEALED)`，`g0 SEALED size=27`，`auditdeep verify=OK/MATCH`。
- **结论：pause/延迟挂起已在 13:24:37 的 listener 代码中修复；合并、退避、pending 保留、ABA 合并、resume 排空以及 resume 后的查询全部行为正确。**

### 5.3 同一个 13:24:37 jar — 引擎 TINY_GROUP_CELLS=512 回归（阻碍整体验收）

该 jar 还修改了引擎（`TINY_GROUP_CELLS=512`）。在同一次全新世界运行中：

- **selftest**（13:27:45，在 listener 复测之前；`server-console-run4-fixedjar-selftest-fail.log`）：前 6 项检查 PASS（clean、room5 A=27、break A=24、repair、two-rooms A=18、door A=19），随后 **`s1-open` FAIL**：
  `java.lang.IllegalStateException: batch not accepted: REJECTED APPLY_FAILED: java.lang.ArrayIndexOutOfBoundsException: Index 4010 out of bounds for length 3920 (rev=6 runtime status=FAILED epoch=1 policy=barrier-list-v1[GLASS,STONE,] accepted=6 applied=5 queue=0/1024 batches=5 lastApplyMs=0.111)`；`cleanup` FAIL（`A=19`）；`SELFTEST FAIL passed=6 failed=2`；`auditdeep` → `verify=FAIL [not ready: status=FAILED ...] partitionVsBfsOracle=DIFF`。
- **任何小群状态变化都会失败**：重启后持久化的 S1 世界给出基线 `A=1 groups=1 barrierCells=6`；在其上执行 `/starbeam build clear` 立即以同样的 `Index 4010 out of bounds for length 3920` 失败（rev=1，accepted=1 applied=0）；`server-console-run5-clear-tinygroup-fail.log`。
- **拆除也会失败**：在全新世界的 13:24:37 运行中，暂停测试成功后，用 `/starbeam set … AIR` 逐格移除 5³ 房间，前 73 格成功（A 保持 27），第 74 格（`starbeam set 98 98 100 AIR`）失败，出现同样的 `Index 4010 … length 3920`，rev=174（`server-console-run6-listenerfix-selftest-skip.log` 第 101 行，完整栈见日志：`RegionService.applyWorldEdits:507 ← setSingleBlock:704 ← StarbeamCommand:91`）；runtime FAILED。
- 因此，在该 jar 上于 13:32:20 启动的 `/sbbench run box10` 无法完成（对 FAILED 运行时执行 waitRevision），服务器于 13:33:48 停止，没有 box10 结果。**13:24:37 jar 的任何 SBBench 行都未被使用。**
- 索引 4010 对数组长度 3920 = 224×320×224 域的 14×20×14 页；它一致地指向小群路径中的页索引越界（很可能是 Y 页步长上越界一格的 one-past），但具体代码行留给 engine-core 修复（我没有修改源码）。

### 5.4 最终 jar（13:40:34，379,063 B，SHA256 846359A1…B929）— pause+notify 复测 PASS

全新平坦世界基线 `A=0 groups=0`；`[GLASS, STONE]`；启动 13:41:15–19（scanMs=931）。`forceload add 96 96 112 112`，然后在测试中心执行 `/starbeam build room5`（此策略下 STONE 是屏障）→ `toggles=98 A+27 A-0 ... groups=1 A=27 ms=0.612`、`g0 SEALED size=27`、`auditdeep verify=OK/MATCH`。流程与 §5.2 相同（`server-console-run7-final.log`；记录 13:41:35–13:42:08）：

| 时间 | 操作 | accepted/applied | pending | deferredTicks | duplicates | slowEpisodes |
|---|---|---|---|---|---|---|
| 13:41:35 | `runtime pause`；`setblock 102 100 100 air`；`notify (102,100,100)` | 9 / 8（busy） | 0 | 0 | 0 | 0 |
| 13:41:42（13:41:41 执行 `setblock 100 102 100 air` + `notify` 后 +1.2 s） | 采样 | 9 / 8 | **1** | **5** | 0 | 1 |
| 13:41:46（+5.2 s） | 采样 | 9 / 8 | 1 | **14** | 0 | 1 |
| 13:41:50（+9.2 s） | 采样 | 9 / 8 | 1 | **22** | 0 | 1 |
| 13:41:56 | 13:41:55 执行 `setblock 100 102 100 glass` + `notify` | 9 / 8 | 1 | 36 | **1** | 1 |
| 13:41:58（13:41:56 执行 `runtime resume` 后 +1.5 s） | 采样 | **9 / 9**（quiescent） | **0** | 37 | 1 | 1 |
| 13:41:59 | 13:41:58 执行 `setblock 102 100 100 glass` + `notify` | 10 / 10 | 0 | 37 | 1 | 1 |

- DeferredTicks **9.2 s 内 5 → 14 → 22**；只有**一条** `event bridge coalescing window (250ms) exceeded` 警告（13:41:41）；**没有 "has not responded"、没有 thread dump、没有 watchdog**；RCON 立即响应。数字与 13:24:37 listener 修复版复测相同，说明引擎修复后 listener 修复仍然完好。
- resume 之后（13:41:58）：`coalescedSubmits=1 flushes=2 maxDeferMs=15690.4 avgDeferMs=15690.4 backlog=false`、`groups=1 A=24`、`g0 OPEN size=24`、`at 100 100 100` → `Current(OPEN,reason=NOT_STAR_CLOSED) rev=9 ... A=false`、`auditdeep verify=OK partitionVsBfsOracle=MATCH`。
- 将 `(102,100,100)` 修复为 GLASS + notify（13:41:58）之后：13:41:59 `runtime` `accepted=10 applied=10 quiescent=true`；`at 100 100 100` → `Current(SEALED) rev=10`，`group=g0 SEALED size=27`；`auditdeep OK/MATCH`。
- 清理 + 基准基本检查：`/starbeam build clear` 13:42:06 → `toggles=98 A+0 A-27 ... groups=0 A=0 ms=8.366`，`auditdeep OK/MATCH`；`/sbbench run box10` → **DONE**（13:42:06→13:42:08；`live-results-box10-final.csv`）：baseline `build=2.2342 notify=2.2171 wait=25.6343 total=30.0856 rev=12 SEALED groups=1 group_size=1000 a=true`；toggle 交替 OPEN/SEALED（等待约 15.1–15.4 ms）；`batch_open` OPEN groups=2；`batch_restore` SEALED groups=1；`clear` OPEN groups=0。13:42:08 最终 status：`accepted=35 applied=35 queue=0/1024 ... groups=0 A=0 ... quiescent=true`，`auditdeep verify=OK/MATCH`。（供参考：1.0 box10 baseline 总计 31.34 ms；1.1 首次运行 78.28 ms；最终 jar 30.09 ms。小形状数字由 tick/预热主导 — 同一量级，并不构成提速结论。）
- **最终 jar：所有实机检查 PASS。** shell200 在最终 jar 上*没有*重跑；§4 中的 shell200 成功结果属于 13:06 构建。

## 6. 关闭与清理

| 运行 | jar | 启动 | 停止 | 方式 |
|---|---|---|---|---|
| 1 | 13:06 | 13:13:26 | 13:14:23 | run-1 selftest 后 RCON `stop`（修复测试中心） |
| 2 | 13:06 | 13:14:44 | 13:19:40 | **Paper watchdog**（延迟 notify 后挂起，§5.1）；RCON `stop` 不可用 |
| 3 | 13:06 | 13:20:43 | 13:26:57 | selftest PASS + shell200 + `[GLASS,STONE]` 运行后 RCON `stop` |
| 4 | 13:24:37 | 13:27:16 | 13:29:46 | selftest 回归后 RCON `stop` |
| 5 | 13:24:37 | 13:30:0x | 13:30:47 | 小群 clear 失败后 RCON `stop` |
| 6 | 13:24:37 | 13:31:10 | 13:33:48 | listener 复测 PASS + 拆除回归后 RCON `stop` |
| final | 13:40:34（SHA256 8463…B929） | ~13:41:10（日志 13:41:15） | 13:42:19 | RCON `stop`（优雅停止；`Stopping the server` → chunks saved → `Closing Server`） |

- 结束时，`paper-starbeam` 配置已恢复为基准策略 **`barrier-list: [GLASS]`**（保留显式的 `runtime.coalesce-window-ms: 250`、`test.center-*: 100` 及其他原始设置）；见 `config-final.yml`。
- 进程：只停止了这里启动的服务器（Paper，`-Xms1G -Xmx2G`）；**没有遗留的 Paper/`paper-1.20.1-196.jar` Java 进程**（通过 `Get-CimInstance Win32_Process -Filter "Name='java.exe'"` 命令行检查）。其他 agent 的 Maven/surefire 运行与本轮无关。
- 结束时的世界状态：磁盘上是全新的 run7 `world/` + `world_the_end/`，经 selftest 清理 + `build clear` + SBBench box10 clear 后留下；停止时引擎为 `groups=0 A=0 quiescent=true`（13:42:08、`stop` 之前已验证）。原始 1.0 世界与所有中间世界保留在 `results/v1.1/live-smoke/backup-1.0/`、`backup-s1-regression-world/`、`backup-run6-teardown-world/` 下。`plugins/Starbeam/` 最终只保留 `config.yml`（已恢复 `barrier-list: [GLASS]`）+ 内置的 1.1 `lang/`；测试期间写入的插件数据（group-archive v2、SBM、SBBench DONE/live-results.csv）已作为证据移到 `final-plugin-data/`，因此下次启动会干净重扫。`plugins/SBBench.jar` + `plugins/Starbeam-1.1.jar`（最终版）保持安装。
- `backup-1.0/` 保存原始 1.0 世界、lang、SBBench 结果、`Starbeam-1.0.jar`、日志、配置，以及修复前的 13:06 1.1 jar（`Starbeam-1.1-prefix-1306.jar`）。

## 7. 发现的 bug、限制与未测试项

1. **[已修复并验证] 暂停/延迟 flush 递归 → watchdog 终止**（13:06 jar）。`SyncBridge.flush()` 延迟分支 → `scheduleFlush()` → 在运行中任务内部 0 延迟 `runTask`；Paper 在同一 tick 运行它 → 无限循环；<1 s 内 `deferredTicks=52820`、11 次 watchdog 转储、服务器在 60 s 后自动停止。已在 13:24:37 修复（`FlushPolicy` + `runTaskLater≥1tick`，退避 1→2→5→10）；复测 PASS（§5.2）。证据：`server-console-run2-pause-hang.log`（第 104 行警告、109–355 转储、356 60 s、754 Stopping server）、`rcon-transcript.log`。
2. **[已在最终 13:40:34 修复并验证] `TINY_GROUP_CELLS=512` AIOOBE** `Index 4010 out of bounds for length 3920`（13:24:37 jar）：selftest `s1-open`（A=1、6 个屏障）、清理/拆除 5³ 房间、任何小群状态迁移 → runtime FAILED、`auditdeep verify=FAIL/DIFF`。13:06 中不存在（selftest 8/8 PASS）。已在最终 jar 中修复（可变域 `BinaryStarMap.offset` 邻接检查）；**最终 run7：selftest S1 PASS + cleanup PASS，27 格群的 `build clear` 8.4 ms，`build room5` 0.612 ms，box10 DONE — `server-console-run7-final.log` 中没有任何 AIOOBE。**
3. **Selftest 依赖策略（测试设计问题，不是引擎问题）**：`SelfTest`/`buildRoom5`/`two rooms` 使用 `Material.STONE`；在基准的 `barrier-list: [GLASS]` 策略下 STONE 是 PASSABLE，因此 `toggles=0`，有 6 项检查失败。只有 STONE 是屏障时（`barrier-list: [GLASS, STONE]` 或 `passable-list`）才会 PASS 8/8。另外继承来的测试中心 `(0,160,800)` 位于 `bench` 区域之外，必须设为 `test.center-*: 100`。这花费了两次重启；selftest 应改用配置的屏障材料，或基准配置应包含 STONE。
4. **SBBench CSV 的 `clear` 行硬编码为零**（`SBBenchPlugin.java:287`）：shell200 的 clear 批约 38.8 s（`lastApplyMs=38776.102`），整个几何 66 s，而 CSV baseline 总计只写 23.6 s。该 bridge 属于 benchmark-suite harness（未修改）；引用 shell200 时请说明这一点。
5. **未测试 / 限制**：v1 归档拒绝（此服务器副本中没有 v1 归档）；从 archive v2/SBM 以新进程重载（只做了进程内 archiveload/sbm-verify）；世界变化后的 `archiveload`（会很有意思）；完整 Paper 重启并热加载 SBM（`sbm-warm-load: false`）；玩家/登录；GC5/Forge 未动；每种 SBBench 配置只跑一次（没有重复试验）；最终 jar 的 shell200 未重跑（lead：不需要）。status 中看到活跃群时 `topo[built=0…]` 的情况 — 正确性已由 auditdeep 确认，未进一步调查。
6. **Bridge 兼容性**：针对 Starbeam 1.0 API（`GroupInfo`、`SealVerdict`、`StarbeamAPI`）编译的 `SBBench.jar` 在 1.1 上未经改动即加载并运行 — 没有 `NoSuchMethodError`/`NoClassDefFoundError`；1.1 的 `topo`/`coalesce` 字段是新增的。

## 8. `results/v1.1/live-smoke/` 中的文件

| 文件 | 内容 |
|---|---|
| `REPORT.md` | 本报告 |
| `rcon.py`, `rcon-transcript.log` | RCON 客户端与带完整时间戳的命令/响应记录（所有运行） |
| `server-console-run1.log` | 13:06 jar run 1（启动、测试中心在区域外、selftest 失败） |
| `server-console-run2-pause-hang.log` | 13:06 jar run 2：selftest(stone) + SBBench main/shell128 + archive/SBM + **pause 挂起/watchdog** |
| `server-console-run3.log` | 13:06 jar run 3：`[GLASS,STONE]` 启动、selftest PASS、box10、shell200、关闭 |
| `server-console-run4-fixedjar-selftest-fail.log` | 13:24:37 jar：启动干净、selftest S1 AIOOBE 回归 |
| `server-console-run5-clear-tinygroup-fail.log` | 13:24:37 jar：在 A=1 上执行 `/starbeam build clear` 以同样的 AIOOBE 失败 |
| `server-console-run6-listenerfix-selftest-skip.log` | 13:24:37 jar：全新世界、房间已建、**pause+notify 复测 PASS**、拆除 AIOOBE |
| `server-console.log` | 最后一次运行的实机控制台 = 与 `server-console-run7-final.log` 相同（最终 jar） |
| `live-results-main.csv` | SBBench 1.1：box10、box16、net4、shell64、box5（13:06 jar，`[GLASS]`） |
| `live-results-shell128.csv` | SBBench 1.1：shell128（13:06 jar，`[GLASS]`） |
| `live-results-shell200.csv` | SBBench 1.1：shell200（13:06 jar，`[GLASS,STONE]`，2 GB） |
| `live-results-box10-glasstone.csv` | 13:06 jar 上 `[GLASS,STONE]` 下的 SBBench 1.1 box10 |
| （13:24:37 jar 没有 SBBench CSV） | listener 修复/TINY jar 上的 box10 无法完成（runtime FAILED，§5.3）；未使用它的任何结果 |
| `live-results-box10-final.csv` | 最终 13:40:34 jar（`[GLASS,STONE]`）上的 SBBench 1.1 box10：baseline 30.09 ms，所有判定符合预期 |
| `comparison-analysis.md`, `analyze.py` | 上面的 1.0-vs-1.1 表格与正确性检查 |
| `archive-v2-latest.tsv`, `sbm-v2-domain.sbm` | 实机保存得到的 v2 群归档与 SBM 文件样本 |
| `config-run3-glasstone.yml`, `config-final.yml` | 使用 `[GLASS, STONE]` 的配置快照与恢复后的最终配置 |
| `backup-1.0/` | 原始 1.0 世界/lang/SBBench/Starbeam-1.0.jar/日志/配置 + 13:06 1.1 jar |
| `backup-s1-regression-world/` | 13:24:37 S1 AIOOBE 后保存的世界，重启时重扫为 A=1/groups=1 |
| `server-console-run7-final.log` | 最终 13:40:34 jar：启动、selftest PASS 8/8、pause+notify 复测 PASS、build clear、box10 DONE、优雅停止 |
| `final-plugin-data/` | 测试期间写入的插件数据（group-archive v2，最新 rev35/38，SBM，SBBench DONE/live-results.csv），最终停止后移出 `plugins/` |
| `backup-run6-teardown-world/`, `backup-s1-regression-world/` | 13:24:37 jar AIOOBE 回归留下的世界（run6 / run4） |

## 附录 — 关键原始状态行（最终 jar）

selftest + clear 之后（13:41:26，`[GLASS, STONE]`）：
```
[Starbeam] auditDeep: verify=OK partitionVsBfsOracle=MATCH
[Starbeam] build clear at 100,100,100 -> toggles=0 A+0 A-0 splitAttempts=0 splits=0 merges=0 floodRuns=0 floodCells=0 floodPages=0 bulkComps=0 bulkPages=0 complexPages=0 pagesRebuilt=0 bDirtyGroups=0 fallbackFloods=0 groups=0 A=0 ms=0.000
[Starbeam] groups=0 A=0
```

pause 复测，13:41:46 的延迟采样：
```
[Starbeam] coalesce: windowMs=250 pending=1 peakPending=1 enqueued=2 duplicates=0 flushes=1 deferredTicks=14 coalescedSubmits=0 rejectedAttempts=0 retriedKeys=0 discarded=0 slowEpisodes=1 maxDeferMs=0.0 avgDeferMs=0.0 backlog=true
```

13:41:58 resume 之后：
```
[Starbeam] runtime: status=RUNNING epoch=1 policy=barrier-list-v1[GLASS,STONE,] accepted=9 applied=9 queue=0/1024 batches=9 overloads=0 resyncs=0 lastApplyMs=0.156
[Starbeam] syncRegions: busyRegions=0 bench=quiescent[status=RUNNING,accepted=9,applied=9,queue=0/1024]
[Starbeam] coalesce: windowMs=250 pending=0 peakPending=1 enqueued=2 duplicates=1 flushes=2 deferredTicks=37 coalescedSubmits=1 rejectedAttempts=0 retriedKeys=0 discarded=0 slowEpisodes=1 maxDeferMs=15690.4 avgDeferMs=15690.4 backlog=false
[Starbeam] groups=1 A=24
[Starbeam] g0 OPEN size=24
[Starbeam] auditDeep: verify=OK partitionVsBfsOracle=MATCH
```

box10 之后的最终 status（13:42:08）：
```
[Starbeam] mode=multi regions=1 loaded=1 | region=bench world=world origin=(-8,-64,-8) domain=224x320x224 epoch=1 status=RUNNING epoch=1 policy=barrier-list-v1[GLASS,STONE,] accepted=35 applied=35 queue=0/1024 batches=35 overloads=0 resyncs=0 lastApplyMs=26.163 | engine: rev=36 groups=0 A=0 ... | sync: events=27 locations=1607 sameClassIgnored=1 toggles=1606 batches=26 deferredLocs=0 rejectedBatches=0 quiescent=true | ... | coalesce: windowMs=250 pending=0 peakPending=728 enqueued=1607 duplicates=1 flushes=27 deferredTicks=37 coalescedSubmits=1 rejectedAttempts=0 retriedKeys=0 discarded=0 slowEpisodes=1 maxDeferMs=15690.4 avgDeferMs=15690.4 backlog=false
[Starbeam] auditDeep: verify=OK partitionVsBfsOracle=MATCH
```

每条命令的完整、未截断输出都在 `rcon-transcript.log` 与 `server-console-run*.log` 文件中。
