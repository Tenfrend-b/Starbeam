# 实机（Live）结果与边界

> 2026-12-20。机器：i5-1340P（12C/16T）、15.7 GB RAM、Windows 11、Java 17（Paper/Forge）与 Java 21（Fabric）。  
> 这里是**真实服务端**的结果，用来补充 [`../kernel/KEY_FINDINGS.md`](../kernel/KEY_FINDINGS.md) 的纯算法核基准；两者口径不同，不能混合计算。  
> 所有服务端都在本机 `benchmark-suite/servers/` 下，结束后均已优雅停止；`Get-Process java` 为空。脚本/配置见 `notes/live-setup.md`，jar 清单见 `downloads/MANIFEST.md`。

## 0. 一句话

- **Paper + Starbeam 1.0**：用真实插件 + 公开 `StarbeamAPI`（外部改方块后 `notifyBlocksChanged`）跑通了 12 个几何（含 shell128）；单格/批量的**端到端**耗时主要由下一 tick 调度与 worker 收敛组成（小/中几何 toggle ~15–16 ms，shell128 toggle 中位 66 ms、shell64 17 ms）。**shell200 在 2GB 堆下一次性 `notifyBlocksChanged(237,608 个位置)` 失败**（服务端 `status=FAILED`，`lastApplyMs≈17.4s`）；独立探针里同一大批次在 2GB 下曾 OOM（~23s、`LongList`←`addA`）、4GB 下 25.3s 成功，而**直接从世界建基线**只需 0.75–0.9s。  
- **Fabric + Galacticraft 5（5.0.0-prealpha+733）**：真实服务端加载 48+ 个 mod，4 间 10³ 房间（12³ 外壳）各 1 个 sealer，以 NBT 供能/供氧、4 个均 `Active`；sealer 每 20 tick 扫描 1000 格。TPS 保持 20.0；4 个 sealer 扫描时 tick 时长（Spark，最近 10 秒）min/med/p95/max = **0.2/0.2/0.6/4.0 ms**，把 sealer 口堵住（blocked，不扫描）后为 **0.1/0.2/0.4/1.5 ms**。  
- **Forge + Create + Northstar Redux 0.6.6**：真实专用服务端启动成功、20 TPS、全维度 tick 正常；sealer/创意马达/forceload 机制已定位，但在本轮并发 RCON 与 `data merge` 时序下最终 sealer `Speed` 停在 0，**没有取得“正在扫描”的实机数据**；Northstar 的定量数据以 kernel 保真移植为准（其论文式测试与限制见 kernel 报告）。  
- **Ad Astra / beyond-oxygen**：本轮只做了 kernel；没有装 NeoForge 服务端（Ad Astra）；beyond-oxygen 需要 Forge 1.20.1 + Valkyrien Skies 等，未在实机驱动。实机覆盖的模组为 **GC5**，Northstar 只到“启动/加载/触发机制确认”。  

## 1. Paper 1.20.1 + Starbeam 1.0

### 1.1 配置

- Paper `1.20.1-196`（复制自 Jupiter 的同一 jar），JDK 17，`-Xms1G -Xmx2G`；独立目录 `servers/paper-starbeam/`，全新世界（flat，空域；`barrier-list: [GLASS]`；`regions.mode: multi`；显式区域 `bench` `224×320×224`，世界坐标 `[-8..215, -64..255, -8..215]`，`preload: true`）。
- 空区域冷扫描：`scannedBlocks=16,056,320`，`scanMs=2.8–5.2s`（flat、chunk 全热/新世界；**不是** Jupiter 9.4M 的 8.5–10.7s 数字，原因包括世界内容和 chunk 状态不同）。
- 基准桥 `SBBench`（`servers/paper-starbeam/bridge-src/`，14 KB）：用 Bukkit API 直接 `setBlockData` 建几何（不依赖玩家事件），再在当前主线程调用 `StarbeamAPI.notifyBlocksChanged/notifyBlockChanged`（外部修改的官方路径）；异步线程轮询 `revision()` 变化后取 fresh `query`。计时为：
  - `build_ms`：主线程放置 GLASS 的 wall time；
  - `notify_ms`：`notifyBlocksChanged` 调用本身；
  - `wait_ms`：从 notify 返回到 region revision 前进并被观察到的时间（包含下一 tick 调度、主线程读世界/分类/提交、worker 应用）；
  - `total_ms` 仅用于粗略参考；**它不是纯引擎 compute**。纯 compute 见 kernel。
- 结果文件：[`paper-live-run1.csv`](paper-live-run1.csv)、[`paper-live-run1.log`](paper-live-run1.log)。单次运行，未做多轮中位数。

### 1.2 基线（一次 notify 建好整个几何；全部 `SEALED=true`，除 shell200）

| 几何 | interior | 外壳 GLASS（含 Plug） | build_ms | wait_ms（至 fresh SEALED） | groups / groupSize | 备注 |
|---|---:|---:|---:|---:|---|---|
| box5 | 125 | 218 | 17.7 | 64.5 | 1 / 125 | 第一个几何含 chunk/类加载预热 |
| box10 | 1,000 | 728 | 2.5 | 28.3 | 1 / 1,000 | |
| box16 | 4,096 | 1,736 | 6.0 | 55.2 | 1 / 4,096 | |
| box18 | 5,832 | 2,168 | 4.3 | 57.5 | 1 / 5,832 | |
| net4 | 2,880 | 2,304 | 2.3 | 58.2 | 1 / 2,880 | 四房环网 |
| dumbbell | 1,838（含 plug） | 1,271 | 1.0 | 30.3 | **2 / 919** | plug 关；两间独立密封群 |
| hall_x | 3,087 | 2,178 | 1.3 | 30.0 | 1 / 3,087 | 跨 X |
| hall_y | 3,087 | 2,178 | 1.7 | 44.8 | 1 / 3,087 | 跨 Y |
| hall_z | 3,087 | 2,178 | 1.4 | 30.2 | 1 / 3,087 | 跨 Z |
| shell64 | 238,328 | 23,816 | 20.1 | **822.3** | 1 / 238,328 | 64³ 外壁 |
| shell128 | 2,000,376 | 96,776 | 100.8 | **8,976.3** | 1 / 2,000,376 | 128³ 外壁；**见下方大批量发现** |
| shell200 | 7,762,392 | 237,608 | 201.4 | **timeout（90s）** | 0 / 0 | `status=FAILED`；见下 |

> 表里的 barrier 数（如 shell128 的 97,048）是几何外壁数；`net4`/hall 具体见 `geometries/geometries.json` 与 `SBBenchPlugin.java`。`build_ms` 只是 Bukkit `setBlockData` 的时间，**不是** Starbeam 计算时间。

**关键观察（live）：**

- 小/中几何的一次性建图，端到端 wait 基本由“下一 tick 处理 + worker 应用 + 轮询粒度”组成（28–58 ms）；shell64 约 0.82 s，shell128 约 9.0 s。这里 wait 包含 tick 调度，不是 engine 纯计算；因此不要用这些值与 kernel 的 64–168 ms 直接比较。
- **shell200 一次性 notify 一个 237,608 个 barrier 的大批次失败**（`SBBench` 等待 90s 超时；`/starbeam status` 显示 `status=FAILED`，`accepted=235 applied=234`，`lastApplyMs=17414.5 ms`，`barrierCells=237608`，`A=0 groups=0`）。该世界区域 224×320×224、2GB 堆，同时还有 JVM/World 本身的内存占用。  
  - 独立最小探针 `scripts/Shell200Probe.java`（同样的 224×320×224 域、200³ 外壁 237,608 barrier、一次 `applyChanges`）：`-Xmx2g` **复现 OOM**（约 23.3 s，`java.lang.OutOfMemoryError` at `LongList.<init>` ← `SealEngine.addA`）；`-Xmx4g` **成功 25.3 s**，`A=7,762,392`、`groups=1`、`verify=OK`。  
  - kernel 的独立 `Shell200BatchProbe` 同样在 `-Xmx2g` 本次成功 11.7 s、`-Xmx4g` 11.8 s（见 kernel probes）. 说明它不是确定性 OOM，而是 **瞬时分配/晋升峰值对已有堆占用与 GC 状态敏感** 的高内存批量路径；实机进程同时有服务端和其他状态，因此更容易失败。  
  - **对照**：同一 200³ 壳直接执行 `rebuildIndexFromMap()`（即从已填好的星图建索引）只需 **0.75–0.92 s**（kernel 747 ms；本机独立探针 813–922 ms），`A=7,762,392`、verify OK。  
  - 结论：**“200³ 壳一次加 23.7 万个屏障”是当前引擎的坏路径/高风险工况**；不是“200³ 不可用”。批量世界编辑（WorldEdit/FAWE/结构方块/大规模脚本 notify）在 1.0 中会走逐批 `applyChanges`，需要分块或为“超大增量”加自适应重建路径（见最终报告建议）。
- **toggle（1 格拆/补）端到端**：小/中几何 wait 中位 15.3–15.8 ms（20 次样本），dumbbell/net4 15.6 ms；shell64 17.4 ms；**shell128 66.4 ms**（仅 4 个样本）。这里包含 tick 调度；kernel 纯 engine 的 shell128 单次 remove ~38.4 ms / restore 0.14 ms（见下），与 live 的 66 ms 端到端相符（调度+world/API+worker）。
- **batch_wall（顶部 64 格一次拆/补）端到端**：box10 拆 14.9 ms / 补 14.9 ms；box16 30.7 / 15.2；box18 34.1 / 15.6；net4 11.5 / 15.2；shell64 47.9 / 15.0；shell128 **142.6 / 15.7 ms**。这些是 end-to-end、含 tick；不是纯算法。
- **dumbbell plug（9 格）**：10 轮拆/补；`groups()` 2→1→2 正确，拆/补 wait 中位均约 15.3 ms（调度主导）。
- 以上采用 `notify` 外部修改路径；**真实玩家放置/破坏会经 Bukkit 事件桥**，时序/额外事件分类开销不同。Starbeam 自己的 Player 事件路径另有 `placement` 追踪数据（Jupiter 玻璃房），见项目文档；本 live 结果不计玩家客户端/网络。

### 1.3 live 的局限

- 没有测真实玩家客户端交互；SBBench 是外部插件路径（等价 `notify`）。端到端 wait 含 50 ms tick 粒度；几何构建用直接 `setBlockData` 而非玩家事件；一次运行、单样本；Paper 进程与 GC 状态是共租/测试环境。  
- 该实机验证了：**区域冷启动、真实事件 API、worker freshness、多群（dumbbell）、shell64/128 增量建图、shell200 大批量失败**。最精确的算法比较仍以 kernel 为准。

## 2. Fabric 1.21.1 + Galacticraft 5

- 服务端：Fabric Loader 0.16.14、Fabric API 0.116.19+1.21.1、GC5 **5.0.0-prealpha+733**（2026-12-19 夜间 artifact，67 MB）、Spark 1.10.109；JDK 21，`-Xmx2G`；`Done` 1.2 s；`Loading 50 mods`（GC5 已加载）；RCON 25576；`spark tps` 正常。
- 测试：4 间 12³ 外壁/10³ 内部玻璃房（x=0/16/32/48, y=80..91, z=0..11），中心各 1 个 `galacticraft:oxygen_sealer`（y=81），共 4 个 sealer；用 `/data merge block` 填 `EnergyStorage`（大值）与 `FluidStorage:[{Resource:'galacticraft:oxygen',Amount:1000}]`，`save-all` + chunk forceload remove/add 重载；4 个均 `Active=1`，`SealerManager` 每 20 tick 扫描。  
- **Spark `/spark tps`（最近 10 秒，4 个 sealer 活跃）**：TPS 20.0；Tick durations min/med/95%/max = **0.2/0.2/0.6/4.0 ms**；CPU usage process 0–2%。  
- **同一 4 间房、4 个 sealer 全部 blocked**（在 sealer 上方放石头，`isBlocked=true` → `SealerManager` 跳过）：TPS 20.0；Tick durations = **0.1/0.2/0.4/1.5 ms**。两轮 `spark tps` 采样顺序 active→blocked；前后共约 60s 内未见 TPS 下降。  
- 单房间 30s 进程 CPU 差分：active 0.406s vs idle 0.359s（差 47 ms；噪声大）；4 房间两轮差分 0.047s / −0.187s（不可靠，原因是 Forge 安装等共租负载与 1s 粒度）；**不报告由此推导的每次扫描 ms**。  
- JFR 30s（`gc5-jfr-30s.jfr`）：只有 33 个 `jdk.ExecutionSample`（Windows + 默认 profile 采样不足），其中 2 个在 `OxygenSealerBlockEntity.tick` line 133，未采到 `SealerManager` 帧；不足以做方法级归因。Spark profile 已保存 `gc5-spark-profile.sparkprofile`（内置 Java engine；因 Windows 无 async-profiler），可用 Spark web viewer 查看；本轮不解析其 protobuf。  
- 解释：GC5 只在每个 sealer 的 1024 格预算内扫描，单位小（4×1000 cells/s）；4 个 sealer 同时扫时 tick 尾部从 ~1.5 ms 升到 ~4 ms，属于可测但很小的开销；**不等于** GC5 能处理大体积：其 cap=1024，超过即失败（kernel：box12 起 sealed=0）。  
- 备注：GC5 只需要真实能量/氧气才会 `Active`；曾用 `data merge` 填 `EnergyStorage`/`FluidStorage` 后不重载 chunk 时，能量被 tick 覆写为 0；`save-all + forceload remove/add` 重载后才生效。该步骤留下 4 个 sealer 的测试世界，已保存。  
- 相关：[`gc5-live.log`](gc5-live.log)、[`gc5-spark-profile.sparkprofile`](gc5-spark-profile.sparkprofile)、[`gc5-jfr-30s.jfr`](gc5-jfr-30s.jfr)。

## 3. Forge 1.20.1 + Create + Northstar Redux

- 服务端：Forge **47.4.0**、JDK 17、Create **6.0.8**、GeckoLib **4.8.6**、Northstar Redux **0.6.6+1.20.1**、Spark **1.10.53**；`Done (5.098s)`；全维度 `forge tps` 20 TPS，Overworld idle mean tick **0.835 ms**（另一条 0.618–0.880 ms，随采样）；RCON 25577 正常。  
- 机制确认（源码 + 实机）：sealer 方块 `northstar:oxygen_sealer`；创意马达 `create:creative_motor`；`forceload` 必须；`tick()` 在氧气/转速检查之前无条件 `sealer.processSeal(...)`；上限 `16×|speed|`（256 RPM→4096）。  
- **本轮未取得 Northstar 正在扫描的实机数据**：在并发 RCON/`data merge` 时序下，重载后 sealer `Speed` 停在 0.0；未能用现有时间稳定复现“马达 -256 RPM → sealer 非零速度 → 扫描”的完整链。`notes/live-setup.md` 记录了已验证过的配方与坑（先 `forceload`/先 merge 的时序、unload/reload）。  
- 因此 **Northstar 的定量结果只采用 kernel 保真移植**（`ProgressiveBlockSealer` 的预算/分片/early-out 等），不把“服务端启动 + TPS”当作扫描性能数据。  
- 相关：[`northstar-live.log`](northstar-live.log)、`notes/live-setup.md`。

## 4. 未完成的实机项

- **Ad Astra 1.16.26**：已下载 NeoForge 1.21.1 所需 jar（Ad Astra、Resourceful Lib/Config、Common Storage Lib、Athena），但未安装 NeoForge 服务端、未驱动 distributor；只有 kernel 数据。  
- **beyond-oxygen**：未启动 Forge 1.20.1 + Valkyrien Skies 实机；只有 kernel 数据。  
- 这两项不是“测了不行”，而是时间/环境所限未跑；报告不把 kernel 数字标成实机。  

## 5. 文件索引

| 文件 | 内容 |
|---|---|
| [`paper-live-run1.csv`](paper-live-run1.csv) | Paper 逐阶段记录：baseline/toggle/batch/plug、build/notify/wait、groups、sealed |
| [`paper-live-run1.log`](paper-live-run1.log) | 该 run 的 Paper 日志（含 shell200 失败前后） |
| [`gc5-live.log`](gc5-live.log) | Fabric GC5 服务端日志（启动、sealer 注册、RCON/Spark） |
| [`gc5-spark-profile.sparkprofile`](gc5-spark-profile.sparkprofile) | 15s Spark profile（4 sealer active；内置 Java engine；可用 Spark web app 打开） |
| [`gc5-jfr-30s.jfr`](gc5-jfr-30s.jfr) | GC5 30s JFR（采样数不足，仅存档） |
| [`northstar-live.log`](northstar-live.log) | Forge Northstar 服务端日志 |
| [`live-setup.md`](live-setup.md) | mod-fetch 的完整实机准备/触发记录（含 Forge 安装、RCON、配方） |
| [`../../scripts/Shell200Probe.java`](../../scripts/Shell200Probe.java) | 200³ 壳 baseline / 单大批次 OOM/4G 探针源码 |

> 复现：Paper 用 `servers/paper-starbeam` 的 `paper-1.20.1-196.jar` 与 `plugins/Starbeam-1.0.jar` + `plugins/SBBench.jar`；SBBench 源码在 `servers/paper-starbeam/bridge-src/`。GC5 用 `servers/fabric-gc5`（记得 `forceload` 和 NBT reload）。Northstar 用 `servers/forge-northstar/start-forge.ps1`；配方见 `live-setup.md`。
