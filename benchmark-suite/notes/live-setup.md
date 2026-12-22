# 模组端实机：服务端准备、冒烟与 sealer 触发记录

> 2026-12-20（Asia/Shanghai）。执行：子 agent `mod-fetch`（Forge 安装/冒烟/源码核对/清单）；Fabric GC5 服务端由 **root** 亲自搭建并启动，本 agent 未修改 `servers/fabric-gc5`（只读日志/属性用于记录）。
> 写入范围：`benchmark-suite/downloads/`、`benchmark-suite/servers/`、`benchmark-suite/notes/`（另有 `harness/lib/fastutil-8.5.15.jar` 按任务要求放入）。
> 没有改 `starbeam-project/starbeam`，没有动 `C:\Users\tenfr\Minecraft\Jupiter`。jar 清单位于 [`downloads/MANIFEST.md`](../downloads/MANIFEST.md)。

## 0. 一页结论

| 项 | 结果 |
|---|---|
| Fabric 1.21.1 + GC5 | 目录 `servers/fabric-gc5`，由 root 准备并启动：Loader **0.16.14**、Fabric API **0.116.19+1.21.1**、GC5 **5.0.0-prealpha+733**、spark 1.10.109。日志 `Loading 50 mods`（含 `galacticraft`），`Done (1.238s)`，RCON 25576 正常；root 已用 RCON 在 `x=5,21,37,53 y=81 z=5` 放置并观察到 GC5 sealer 被注册（`Adding sealer at ...`）。GC5 sealer 的实机细节以 root 的探测/日志为准，见 §3。 |
| Forge 1.20.1 + Create + GeckoLib + Northstar | 目录 `servers/forge-northstar`，**已安装成功、已启动、RCON 冒烟通过**：Forge **47.4.0**、Java **17**、Create **6.0.8**、GeckoLib **4.8.6**、Northstar Redux **0.6.6+1.20.1**、spark **1.10.53**。`Done (5.098s)`、`forge tps` 全维度 20 TPS、`list`/`seed` 有响应、无致命错误。 |
| Northstar sealer 触发 | 方块 `northstar:oxygen_sealer`；用创意马达 `create:creative_motor` 给转速（256 RPM ⇒ 上限 4096 格）；**纯扫描不要求氧气**（`processSeal` 在氧气/转速判定之前无条件调用；只要求 \|speed\|>0 让上限 >0）；氧气只决定 `active`/`isSealed()`。**必须 `forceload add` 测试区块**，否则方块实体不 tick、Speed 恒为 0。详见 §4。 |
| fastutil / Spark / Ad Astra | fastutil 8.5.15 已下并放到 `harness/lib/`；两个 Spark 已下（Fabric 版被 root 装进 fabric mods，Forge 版已装进 forge mods）；Ad Astra 1.16.26 + 必需依赖 + Athena 已下到 `downloads/adastra/`，**未装服务端**（NeoForge 未下）。 |
| 未解决 | 见 §6。 |

**进程状态（最终，2026-12-20 17:43:28 复核）**：`servers/forge-northstar` 的 Forge 服务端于 17:32:54 启动（PID 18196，JDK 17；游戏端口 25567，RCON 25577），冒烟后留给 root 用同一实例继续做 Northstar 实测；**root 于 17:43:22 通过 RCON `stop` 优雅停服**，日志出现 `All dimensions are saved`、`Thread RCON Listener stopped`，启动它的后台 job 以 exit code 0 结束。复核 `Get-Process java` → **NONE**（Forge 与 Fabric 均已停止，无 java 残留）。停止方法见 §2.6。

---

## 1. 目录总览

```
benchmark-suite/
  downloads/
    MANIFEST.md                ← jar 名称/版本/URL/SHA-256/许可
    fabric/                    ← Fabric launcher + Fabric API
    forge/                     ← Forge 47.4.0 installer
    northstar/                 ← Create 6.0.8, GeckoLib 4.8.6, Northstar 0.6.6 (+ sources 证据)
    spark/                     ← spark Fabric 1.21.1 / Forge 1.20.1
    harness-lib/               ← fastutil 8.5.15（另复制到 harness/lib/）
    adastra/                   ← Ad Astra 1.16.26 + Resourceful Lib/Config + Common Storage Lib + Athena
    galacticraft5/             ← 既有 GC5 jar 与同名 zip（未改）
    _tools/                    ← fetch.py（下载/校验）、mirror_proxy.py（Forge 安装用本地镜像代理）
    _meta/                     ← API 响应、download-log.jsonl、mirror-proxy.log、源码摘录
  servers/
    fabric-gc5/                ← root 搭建（含 .fabric/、libraries/、versions/、world/、logs/、mods/、fabric-server.jar）
    forge-northstar/           ← 本 agent 安装（见 §2）
    paper-starbeam/            ← 其他 agent 的 Paper 目录（未触碰）
  notes/
    live-setup.md              ← 本文件
```

---

## 2. Forge 1.20.1 + Create + GeckoLib + Northstar Redux（本 agent 负责）

### 2.1 组件与版本（启动日志/ jar 元数据核对）
| 组件 | 版本 | 证据 |
|---|---|---|
| Forge | 1.20.1-47.4.0 | 日志 `MinecraftForge v47.4.0 Initialized`、`Forge mod loading, version 47.4.0`；Northstar mods.toml 要求 forge `[47.4,)` |
| Java | Oracle JDK **17.0.9**（`C:\Program Files\Java\jdk-17\bin\java.exe`） | 启动日志 `java version 17.0.9 by Oracle Corporation` |
| Create | **6.0.8** for 1.20.1 | `create-1.20.1-6.0.8.jar`；日志 `Create 6.0.8 initializing! Commit hash: 1a1a9a28...`。jar 内嵌 Flywheel 1.0.5 / Ponder 1.0.91 / Registrate 1.3.3 / MixinExtras 0.4.1（forge 会自动加载 jar-in-jar，日志 `Found 6 dependencies adding them to mods collection`） |
| GeckoLib | **4.8.6** Forge 1.20.1 | `geckolib-forge-1.20.1-4.8.6.jar`；Northstar 要求 `[4.7,5.0)` |
| Northstar Redux | **0.6.6+1.20.1**（Create 6 变体，`Northstar-0.6.6+1.20.1.jar`） | mods.toml：create `[6.0,)`、geckolib `[4.7,5.0)`、forge `[47.4,)`；日志出现 Northstar 维度：`northstar:mercury_orbit`/`mercury`/`venus`/`mars`/`moon` 等 |
| spark | 1.10.53（Forge 1.20.1） | 日志 `Starting background profiler...`；Windows 上回退到 built-in Java engine（async-profiler 不支持 windows11/amd64） |

`servers/forge-northstar/mods/` 最终 4 个 jar：`create-1.20.1-6.0.8.jar`、`geckolib-forge-1.20.1-4.8.6.jar`、`Northstar-0.6.6+1.20.1.jar`、`spark-1.10.53-forge.jar`。

### 2.2 Forge 安装过程（有坑，已解决）
- 官方 `maven.minecraftforge.net` 在本机极慢/超时（Python 1MB range 读 25s；curl 因 Windows schannel `SEC_E_NO_CREDENTIALS` 不可用，`Invoke-WebRequest` 也报连接关闭；**用 Python `urllib` 正常**）。
- 做法：`downloads/_tools/fetch.py` 从 BMCLAPI 镜像下载 installer（6,056,587 B），sha1 与官方 `.sha1` 核对为 `b73203963ea70aee0c38dc58de1f6d16a766605b`。
- installer 自带的 `--mirror` 直接指向 BMCLAPI 时卡在开头（attempt 2 挂 8 分钟无输出）；最终用 `downloads/_tools/mirror_proxy.py`（本地 `127.0.0.1:8787` 镜像代理，按顺序回退 BMCLAPI → Maven Central → libraries.minecraft.net → 官方 maven）配合：
  ```
  cd servers\forge-northstar
  "C:\Program Files\Java\jdk-17\bin\java.exe" -jar forge-1.20.1-47.4.0-installer.jar --installServer --mirror http://127.0.0.1:8787/
  ```
  17:31:33 安装完成，输出 `The server installed successfully`。日志：`servers/forge-northstar/install.log`（2.4 MB）；`installer.log`（installer 自身日志）；失败尝试：`install-attempt1-wrong-mirror.log`、`install-attempt2-mirror-hang.log`。
- 坑：安装器默认装到 **当前工作目录**；前两次运行时 cwd 是工作区根，产物落在了 `第四工作区\libraries`、`run.bat` 等。已全部移动到 `servers/forge-northstar/`，工作区根已清理干净（复查无残留）。`libraries/` 共 104 文件 / 158.6 MB，含 `forge-1.20.1-47.4.0-server.jar`、`-universal.jar`、`win_args.txt`/`unix_args.txt`。
- 安装后不再需要镜像代理（`mirror_proxy.py` 已停止）；`.part` 临时文件已不存在。

### 2.3 配置（`servers/forge-northstar/`）
- `eula.txt` → `eula=true`
- `server.properties`（关键项；完整文件见目录）：
  ```
  server-port=25567
  online-mode=false
  enable-rcon=true
  rcon.port=25577
  rcon.password=<redacted-local-test-password>
  level-name=world
  level-type=minecraft\:flat
  generate-structures=false
  generator-settings={}
  level-seed=starbeam-northstar
  spawn-protection=0
  view-distance=4
  simulation-distance=4
  max-players=2
  difficulty=peaceful
  allow-flight=true
  gamemode=creative
  force-gamemode=true
  spawn-monsters=false / spawn-animals=false / spawn-npcs=false
  allow-nether=false
  max-tick-time=-1
  pause-when-empty-seconds=0
  ```
  - `server-port=25567` 是为避开 root 的 Fabric（25569）/ Paper 用端口而选；RCON 按任务给定 25577。Fabric GC5 的 RCON 是 25576。
  - `level-type=minecraft\:flat`（server.properties 的转义写法，等价于 `minecraft:flat`）。`generator-settings={}` 会导致创建世界时一条 `[ERROR] [minecraft/DedicatedServerProperties]: No key layers in MapLike[{}]`（见 §6），**不致命**，服务器正常继续；要消掉该报错可改为显式 layers JSON 并删 `world/` 重建（未在本次冒烟中改，避免动正在被 root 使用的世界）。
  - `pause-when-empty-seconds=0` 是 1.21.2+ 才有的键；1.20.1 会忽略它。**1.20.1 原版空服本来就会持续 tick**（`forge tps` 空服 20 TPS 已证）。
- `user_jvm_args.txt`：`-Xms512M -Xmx3G -XX:+UseG1GC -XX:MaxGCPauseMillis=200`（本机 15.7 GB 总内存，空闲约 3–4 GB；与 root 的 Fabric 服务端同时运行时需注意内存）。
- 启动脚本（都在 server 目录内）：
  - `start-forge.ps1`：
    ```powershell
    $java = 'C:\Program Files\Java\jdk-17\bin\java.exe'
    & $java '@user_jvm_args.txt' '@libraries/net/minecraftforge/forge/1.20.1-47.4.0/win_args.txt' nogui
    ```
  - `start-forge.cmd`：同上（cmd 版，`cd /d "%~dp0"`）。`run.bat` 是 Forge 自带（调用 PATH 里的 `java` 并有 `pause`），**不作为推荐启动方式**。
  - 直接命令行（等价）：
    ```
    cd C:\Users\tenfr\Documents\deepseek-harness\第四工作区\starbeam-project\benchmark-suite\servers\forge-northstar
    "C:\Program Files\Java\jdk-17\bin\java.exe" "@user_jvm_args.txt" "@libraries/net/minecraftforge/forge/1.20.1-47.4.0/win_args.txt" nogui
    ```
- 日志：`servers/forge-northstar/logs/smoke-console.log`（stdout+stderr，含 RCON 命令回显 `[Rcon: ...]`）；`logs/latest.log`；`logs/debug.log`（含完整 RCON 命令与注册表 DEBUG 行，如 `Registered northstar:oxygen_sealer to registry ... block`）。

### 2.4 冒烟测试（Forge；2026-12-20）
- **启动**：17:32:54 JVM 启动（`start-forge.ps1` 等价命令）。17:33:19 Create/Forge 初始化，17:33:37 `Done (5.098s)! For help, type "help"`，同秒 `RCON running on 0.0.0.0:25577`。从 JVM 启动到 Done 约 **43 s**（首次启动含 spark、Forge 配置生成、世界创建/出生区准备 3.1 s）。
- **模组加载**：Create 6.0.8、Northstar 维度、spark 均初始化；`Found 6 dependencies adding them to mods collection`；无崩溃/致命错误。
- **RCON 客户端**（沿用 `starbeam-project\starbeam\tools\rcon.py`，读环境变量）：
  ```powershell
  $env:STARBEAM_RCON_PORT='25577'; $env:STARBEAM_RCON_PASSWORD='<redacted-local-test-password>'
  & 'C:\Python314\python.exe' 'C:\Users\tenfr\Documents\deepseek-harness\第四工作区\starbeam-project\starbeam\tools\rcon.py' 'list' 'forge tps' 'seed'
  ```
  | 命令 | 实际返回（原文摘要） |
  |---|---|
  | `list` | `There are 0 of a max of 2 players online:` |
  | `forge tps` | `Dim minecraft:overworld ... Mean tick time: 0.618 ms. Mean TPS: 20.000`；`northstar:mercury_orbit / mercury / venus ...` 均 20.000；`Overall: Mean tick time: 0.880 ms. Mean TPS: 20.000` |
  | `seed` | `Seed: [1109342987]` |
  | `version` | `Unknown or incomplete command` —— **1.20.1 原版无 `/version`**，用 `forge tps`/`list` 作健康探测 |
  | `setblock 8 100 8 northstar:oxygen_sealer` | `Changed the block at 8, 100, 8`（确认方块 ID 存在） |
  | `setblock 11 100 8 create:creative_motor` | `Changed the block at 11, 100, 8`（确认创意马达 ID） |
  | `setblock 10 100 8 create:motor` | `Unknown block type 'create:motor'`（**`create:motor` 只是 BE id，不是方块 id**） |
  | `data get block 8 100 8` | `{Speed: 0.0f, NeedsSpeedUpdate: 1b, ..., id: "northstar:oxygen_sealer"}` 等（见 §4） |
- **日志里的非致命告警**：
  - `Error loading class: com/mrh0/createaddition/...`（4 次）→ Create 对未安装的可选联动 Create: Addition 的 mixin 探测，**无害**。
  - `WmiQueryHandler` / `COM exception querying Win32_*`（OSHI 查询硬件信息，沙箱权限所限）→ **无害**。
  - `forge` 版本检查 `files.minecraftforge.net`：未造成阻塞（Forge 异步线程）。
  - 唯一 `ERROR`：`[17:33:28] [main/ERROR] [minecraft/DedicatedServerProperties]: No key layers in MapLike[{}]`（flat `generator-settings={}`，见 §6）。
  - 未见 `Exception`/`FATAL`/崩溃报告；`crash-reports/` 未生成。
- **停止**：见 §2.6。本次 Forge 冒烟后没有立即停：root 在 17:35 左右发现 25577 后直接用同一实例做 sealer 实测（17:35–17:43 期间 `logs/debug.log` 中的 `[Rcon: ...]` 记录了 root 的探测命令，例如 17:37 在 x≈70–72,y≈80–81,z≈70 一带放 sealer/马达、17:42 又回到 8,100,8 / 9,100,8 用我们验证的配方 + `forceload add 0 0` 复测），**17:43:22 由 root 发 RCON `stop` 优雅停服**：`logs/smoke-console.log` 末尾依次保存 all dimensions → `Thread RCON Listener stopped`；启动它的 pwsh 后台 job exit code 0；`Get-Process java` 为空。

### 2.5 资源/端口占用
- Forge：游戏端口 TCP **25567**（`Starting Minecraft server on *:25567`），RCON **25577**；运行期 RSS 约 1.45 GB（JDK17+Forge+Create 稳定后）。
- 同时只应运行一个重型服务端；两者同时起时内存约 3.5 GB+，本机空闲约 3–4 GB，偏紧。root 实测时两张服务端都曾短暂同时运行（Zulu 21 ~2.1 GB + JDK 17 ~1.45 GB），未 OOM，但建议串行。

### 2.6 停止（重要）
- 优雅：`STARBEAM_RCON_PORT=25577` + `STARBEAM_RCON_PASSWORD=<redacted-local-test-password>`，`rcon.py stop`（或 `stop`）；等待 5–15 s 让日志出现 `Stopping server` / `Stopping the server` 与进程退出。
- 强制兜底（仅当 RCON 无响应）：`Get-Process java | Where-Object Path -like '*jdk-17*' | Stop-Process`（先确认 PID/Path 是本服务端的，不要误杀 root 的 Zulu-21 / Paper）。
- 确认：`Get-Process java -ErrorAction SilentlyContinue` 为空；端口：`Get-NetTCPConnection -State Listen | Where-Object LocalPort -in 25567,25577` 无结果。
- 实际执行记录：root 于 **17:43:22** 发 RCON `stop` 后，`logs/smoke-console.log` 出现 `Saving chunks ...` / `All dimensions are saved` / `Thread RCON Listener stopped`，进程正常退出（启动 job exit code 0）；17:43:28 复核 `Get-Process java` 为空。**Forge 与 Fabric 均已停止。**

---

## 3. Fabric 1.21.1 + Galacticraft 5（root 搭建；本 agent 只读记录）

- 目录 `servers/fabric-gc5/`，内容（摘自只读列表）：`fabric-server.jar`（181,841 B，sha256 `b3b9936a…` = `downloads/fabric/fabric-server-mc.1.21.1-loader.0.16.14-launcher.1.1.2.jar` 改名）、`mods/`（`Galacticraft-5.0.0-prealpha+733.jar`、`fabric-api-0.116.19+1.21.1.jar`、`spark-1.10.109-fabric.jar`）、`eula.txt`（`eula=true`）、`server.properties`、`.fabric/`、`libraries/`、`versions/`、`world/`、`logs/`、`config/`、`debug/`（JFR 采样 `server-2026-12-20-172456.jfr` + `jfr-report-server-2026-12-20-172456.json`）、`gc5-jfr-30s.jfr`、`console-retry2.log`、`fabricloader.log`。
- 实际启动命令（root）：Zulu 21 `C:\Program Files\Zulu\zulu-21\bin\java.exe -jar fabric-server.jar nogui`（工作目录 `servers/fabric-gc5`；首次启动时 Fabric launcher 自行下载 vanilla server / libraries 到 `.fabric/`、`libraries/`、`versions/`；`fabricloader.log` 17:16:43 记录 `Loading Minecraft 1.21.1 with Fabric Loader 0.16.14`，17:16:44 首次 remap 因临时文件曾失败，重试后成功）。
- `server.properties`（只读核对）：`server-port=25569`、`online-mode=false`、`enable-rcon=true`、`rcon.port=25576`、`rcon.password=<redacted-local-test-password>`、`level-type=minecraft\:flat`、`generate-structures=false`、`spawn-protection=0`、`view-distance=4`、`simulation-distance=4`、`max-players=2`、`difficulty=peaceful`、`allow-flight=true`、`pause-when-empty-seconds=0`、`spawn-monsters/animals/npcs=false`。
- 冒烟证据（`servers/fabric-gc5/logs/latest.log`，只读）：`Loading 50 mods:` 含 `galacticraft 5.0.0-prealpha+733`；`Starting minecraft server version 1.21.1`；`Starting Minecraft server on *:25569`；`[17:33:05] Done (1.238s)! For help, type "help"`；`[17:33:05] RCON running on 0.0.0.0:25576`。另见 `console-retry2.log`（首次 remap 失败）与 `logs/2026-12-20-1.log.gz`。
- GC5 sealer 实机线索（日志）：`[17:33:05] Adding sealer at class_2338{x=5, y=81, z=5} in dimension minecraft:overworld`，以及 `x=21, 37, 53` 的同类行；随后 17:34:32 RCON `Changed the block at 5/21/37/53, 82, 5`。即 root 用 4 个 GC5 sealer（y=81）做了试验；**GC5 的方块 ID、供能/供氧条件与 SealerManager 触发细节请以 root 的实测/记录为准**（本 agent 未独立探测 GC5，避免与 root 并发改 world）。
- 注意：`fabric-gc5/logs/latest.log` 里有 `CapesLoader` 的 `SSLHandshakeException: PKIX path building failed`（GC5 异步加载披风资源，证书错误），**非致命**，不影响启动/tick。

---

## 4. Northstar sealer 触发方法（源码 + 实机核对；2026-12-20）

### 4.1 方块 ID 与方块状态（实机 RCON 验证）
- Sealer：**`northstar:oxygen_sealer`**（`setblock 8 100 8 northstar:oxygen_sealer` → `Changed the block at 8, 100, 8`；`data get block` 的 `id` 为 `northstar:oxygen_sealer`）。默认方块状态：`facing=north`（水平朝向，`HorizontalKineticBlock` 的 `facing`）、`capped=false`（扳手右键切换的 BooleanProperty）。
- 创意马达：**`create:creative_motor`**（`[facing=west]` 等 6 向；**不要用 `create:motor`，会 `Unknown block type`**）。`data get block` 的 BE `id` 显示 `create:motor`，`ScrollValue` 字段存转速设定。
- 实机见过的 NBT：sealer `{Speed, NeedsSpeedUpdate, x, y, z, InputTanks:[{Level:{Speed:0.25f,Target:0.0f,Value:0.0f}, TankContent:{FluidName:"minecraft:empty", Amount:0}}], id:"northstar:oxygen_sealer"}`；马达 `{Speed, NeedsSpeedUpdate, ScrollValue:256, id:"create:motor"}`；连接后 sealer 增加 `Source:{X,Y,Z}` 与 `Network:{Capacity,Size,AddedStress,Id,Stress}`。

### 4.2 关键实测：测试区块必须 force-load
- 在 `(8,100,8)` 放 sealer、`(9,100,8)` 放 `create:creative_motor[facing=west]`、`data merge block 9 100 8 {ScrollValue:256}` 后，**未 `forceload add 0 0` 时**：马达与 sealer 的 `Speed` 一直 `0.0f`、带 `NeedsSpeedUpdate: 1b`，等多少秒都不变（可编辑方块但没有 BE tick；本世界的出生区不在该区块/未被加载）。
- 执行 `forceload add 0 0` 后（约 1–2 s 内）：马达 `Speed: -256.0f`、出现 `Network`；随后 sealer 收到转速（`Speed` 非 0、`Source` 指向马达）。
- 因此驱动脚本中**先 `forceload add <chunkX> <chunkZ>`**（如 `forceload add 0 0` 对应 x,z∈[0,15]；`forceload add 4 4` 对应 x,z∈[64,79]），再放 sealer/马达；或直接 `forceload add <x> <z>`（1.20.1 接受方块坐标：`forceload add 8 100 8` 报 `Incomplete (expected 2 coordinates)`——只接受 **2 个参数 = 区块坐标**；用 `forceload add 0 0`）。
- `forceload remove 0 0` 后区块不再 tick，又回到 Speed 冻结状态；重新 `forceload add 0 0` 时 BE 从磁盘 NBT 重新 load/initialize，`ScrollValue` 会重新应用。

### 4.3 推荐配方 A（实测过，256 RPM / 上限 4096）
```
forceload add 0 0
setblock 8 100 8 northstar:oxygen_sealer[facing=east]
setblock 9 100 8 create:creative_motor[facing=west]
data merge block 9 100 8 {ScrollValue:256}
```
- 顺序要点：**先 merge `ScrollValue`，再让区块初始化**（或先让区块不 tick → merge → 再 forceload）。`/data merge block` 只改 NBT、**不会立即回调** `updateGeneratedRotation()`；若马达已经在 tick，merge 后 Speed 不会自己变，需要让 BE 重新 `read/initialize`（例如 `forceload remove` 再 `forceload add`，或 `save-all` 后停服重启；不要用破坏重放，会丢 NBT）。
- 我们本次的实际时序：17:33:55 `setblock 9 100 8 create:creative_motor[facing=west]` → 17:34:10 `data merge ... {ScrollValue:256}`（区块未 tick）→ 17:35:11 `forceload add 0 0` → 马达 `Speed:-256.0f`、`Network` 出现；sealer 由 `Speed:0` 变为有转速/`Source`。之后 root 的并发 RCON（17:35:21 起）改动了 9,100,8 / 8,99,8，并测得 sealer `Speed:16.0f`、`Source:{8,99,8}`（root 的新马达先以默认 ScrollValue=16 初始化，然后再 merge 256 未重初始化）。
- 实测还表明：**竖直连接也可行**——马达放在 sealer 正下方 `(8,99,8)`（`facing=up`）时，sealer 的 `Source` 指向 `(8,99,8)` 且 Speed=16（`Network Size:2`）。

### 4.4 推荐配方 B（无马达，直接写 sealer NBT —— 可选，未单独实测）
- 用 `data merge block <sealerPos> {Speed:256.0f}` 直接写 sealer 的 `Speed` 字段**不会**自动建立 `Network/Source`，Create 的 `KineticBlockEntity.tick()` 会按 `updateSpeed`/`Source` 逻辑把它改回 0，**不推荐**。用真实创意马达最稳。
- 也可以试 `/setblock` 的其它可旋转动力源（Create 的 `create:hand_crank` 等），但本记录只验证了 `create:creative_motor`。

### 4.5 转速 → 扫描上限
- 源码（0.6.6）：`OxygenSealerBlockEntity.getMaximumSealedBlocks()` = `(int)(NorthstarConfigs.server().oxygenSealerBlocksPerRpm.get() * Math.abs(speed))`。
- 默认 `blocksPerRpm = 16`（位于 `world/serverconfig/northstar-server.toml` 的 `[sealer.oxygen]`）。故：
  - `ScrollValue:256`（RPM 256）⇒ 上限 **4096** 格（与设计文档/源码一致）；
  - 默认 `ScrollValue:16` ⇒ 上限 **256** 格；
  - 任意非 0 转速都有 ≥16 格预算；**Speed=0 时上限 0，`updateSeal` 的 while 条件 `visited.size() <= maximumSealed` 直接不成立，不会扫描**。
- `world/serverconfig/northstar-server.toml` 实际生成值：`[sealer] baseCheckBlocksPerTick=128`、`maxCheckedBlocksPerTick=4096`、`checkDelay=20`；`[sealer.oxygen] blocksPerRpm=16`、`maxContraptionSealed=4096`、`passiveDrain=9.999999747378752E-5`、`blockActiveDrain=0.009999999776482582`、`entityActiveDrain=0.05000000074505806`。扫描中每 tick 最多 128 格（可随额外体积动态增加，绝对上限 4096/tick）；一次 seal 完成后等 20 tick 再开始下一次检测（`checkDelay`）；`checkCooldown` 初始 0 → 放置后第一 tick 即 `beginSeal`。

### 4.6 是否必须有氧气？——**纯扫描不需要**
源码证据（**0.6.6 官方 sources** 的 `OxygenSealerBlockEntity.tick()`，与审计快照 `5c32a58` 的逻辑一致）：
```java
public void tick() {
    super.tick();
    if (sealer.processSeal(level, worldPosition, Direction.UP, getMaximumSealedBlocks())) {
        level.northstar$oxygen().enqueueUpdates(sealer.getUpdatedBlocks());
    }
    if (sealer.hasLeak()) { sealer.renderLeakPath(level); active = false; return; }
    FluidStack fluid = tank.getPrimaryHandler().getFluid();
    if (!NorthstarOxygen.isBreathable(fluid.getFluid()) || fluid.isEmpty() || isOverStressed() || speed == 0f) {
        active = false; return;
    }
    ... // drain oxygen, active = pendingDrain < 1, calculate drain ...
}
```
- `processSeal(level, worldPosition, Direction.UP, getMaximumSealedBlocks())` 在 tick **开头无条件调用**，排在 `hasLeak`、氧气(`isBreathable`/`fluid.isEmpty`)、`isOverStressed`、`speed==0` 判定之前。
- 所以：**只要 sealer 有非 0 转速（|speed|>0）**，即使储罐为空/无氧气，BFS 分片扫描照常推进（扫描方向固定 `Direction.UP`；`getMaximumSealedBlocks` 只取决于 |speed|）。氧气/转速/应力只影响后面的 `active = true`（以及 `isSealed()` 的返回值）。想纯测扫描开销：「马达 + sealer + 封好的房间 + 故意破坏/编辑方块」即可，**不必供氧**。
- `active != 扫描`：`isSealed(x,y,z)` = `active && sealer.getSealedBlocks().contains(...)`；无氧时 `active=false`，`isSealed` 恒 false。若要让 `active=true`（供氧后的真实密封语义），需要：储罐内有可呼吸流体（`NorthstarOxygen.isBreathable`，如 Northstar 的氧气）、未过载、speed≠0、`pendingDrain` 被足量氧气覆盖。
- 供氧途径（**源码**，本次未实机注入）：`OxygenSealerBlockEntity.getCapability` 只在 `side == HORIZONTAL_FACING.getOpposite()`（facing 的背面）暴露流体输入；`SmartFluidTankBehaviour(INPUT, this, 1, 1000, true)` → 输入罐 1000 mB。Northstar 的 Oxygen Filler（`oxygenFillerMaxTransferPerTick=6`、`mountedOxygenFillerSpeed=6`）是设计上的注氧手段（未实测）。也可尝试 `data merge block <sealer> {InputTanks:[{TankContent:{FluidName:"northstar:oxygen",Amount:1000}}]}` 之类 NBT 注入（**未验证**，不保证 0.6.6 的 fluid id 名称与 FluidStack 序列化格式；要实机用请先在测试实例试）。本记录不建议把它当既定事实。
- 本次没有把 drain 调 0（也没必要）；若要「无氧也 `active`」，可在 `world/serverconfig/northstar-server.toml` 把 `[sealer.oxygen] passiveDrain/blockActiveDrain/entityActiveDrain` 设 0 并提供可呼吸流体（未实测，仅配置层建议）。

### 4.7 观测与局限（诚实说明）
- 我们**没有**在日志里直接看到 `ProgressiveBlockSealer` 的运行行；Northstar 0.6.6 的 tick 没有为每次 scan 打 INFO 日志。因此「扫描真的在跑」的实机证据是间接的：(a) `data get block` 证实 sealer 拿到了非 0 `Speed` 且加入 Create kinetic network；(b) 0.6.6 sources 的 tick 代码路径无条件先 `processSeal`。未用 spark/JFR 直接采样到 `updateSeal` 方法（时间/并发限制）。
- 可用 `spark`（已装）做进一步方法级验证：`/spark profiler start --timeout 60`（RCON 下也可），完成/停止后查看 `ProgressiveBlockSealer.updateSeal` 样本；或 `/spark health`。注意 spark 1.10.53 在 Windows 只能用 built-in Java engine，采样精度比 async-profiler 低。
- `sealer` 的 `active`、`hasLeak`、队列长度、已扫描数都**不在 NBT** 里，`/data get block` 看不到；`ProgressiveBlockSealer` 的字段是运行期内存状态。
- root 在 17:35–17:38 与我们在同一世界/同一 25577 RCON 上并发操作过（`logs/debug.log` 中 `[Rcon: ...]` 同时有我们的与 root 的命令，例如 17:35:21 改 9,100,8/8,99,8，17:36:51 forceload [4,4]–[5,5]，17:37 左右在 70–72,80–81,70 一带测试）。**因此不要把某一时刻的方块/NBT 状态当作稳定基准**；重测前先看 `debug.log` 的 `[Rcon:` 或清场（或另起世界/重启服务端）。
- 若要一个脚本化、可复现的「固定坐标 + 固定几何」场景，建议在 restart 后独占 RCON：清 `forceload remove all` → `forceload add 0 0` → `fill` 清空区域 → 放 sealer/马达 → 记录 NBT → 等待/触发编辑 → 采样。注意 fork 本世界时别把 root 的测试残留当结果。

---

## 5. 其他下载与运行依赖

- **fastutil 8.5.15**：`downloads/harness-lib/fastutil-8.5.15.jar`（sha256 `cffeb667…`，Maven Central，Apache-2.0）；已复制到 `benchmark-suite/harness/lib/fastutil-8.5.15.jar`。`harness/lib` 里原有 `fastutil-8.5.9.jar` **未删除**（避免影响已有脚本；如需统一版本请自行切换）。
- **Spark**：`downloads/spark/spark-1.10.109-fabric.jar`（Fabric 1.21.1，已由 root 放进 `fabric-gc5/mods`）、`downloads/spark/spark-1.10.53-forge.jar`（Forge 1.20.1，已放进 `forge-northstar/mods` 并启动加载）。两版都是 Modrinth 上对应 loader/mc 的最新文件（1.10.109 / 1.10.53）。
- **Ad Astra**（未装服务端；仅下载）：`downloads/adastra/` 中 `adastra-1.21.1-1.16.26-neoforge.jar` + 3 个必需依赖（Resourceful Lib 3.0.12、Resourceful Config 3.0.11、Common Storage Lib 0.0.10）+ 可选 Athena 4.0.6。依赖解析自 Modrinth API（`3ufwT9JF` → `G1hIVOrD`/`RgLrNK7l`/`M1953qlQ`）和 Ad Astra jar 内 `neoforge.mods.toml` 的 `versionRange`。**NeoForge 1.21.1 本体尚未下载**；可选 `Odyssey Allies`/`Odyssey Claims` 未下。Ad Astra 许可是自定义 **Terrarium License**（不是 MIT）。
- **GC5 依赖**：jar 内 jar-in-jar 已带 badpackets/dynamicdimensions/machinelib/obj；只需 Fabric API。Fabric Loader 版本按任务选 0.16.x 最新（0.16.14），而抓取时 meta 上最新已是 0.20.1（1.21.1 对应）；二者都可满足 GC5 `>=0.15.3`。

---

## 6. 遗留问题 / 注意事项

1. **`generator-settings={}` 的 one-off ERROR**（Forge）：`[ERROR] [minecraft/DedicatedServerProperties]: No key layers in MapLike[{}]`。世界照常创建、可运行；如需干净日志，停服后把 `generator-settings` 改成显式 layers（1.20.1 格式示例：`generator-settings={"biome":"minecraft:plains","layers":[{"block":"minecraft:bedrock","height":1},{"block":"minecraft:dirt","height":2},{"block":"minecraft:grass_block","height":1}]}`），并删除 `servers/forge-northstar/world/` 让世界按新设置重建。**未改**（避免动 root 正在测试的世界）。
2. **区块不 tick 的坑**：无玩家、无 `forceload` 时，(0,0) 区块 BE 不 tick（Speed 停在 0 + `NeedsSpeedUpdate:1b`）。做 sealer 测试时必须 `forceload add`；别把 Speed=0 误判为「马达不工作」。
3. **`/data merge` 不触发回调**：创意马达 `ScrollValue` 改了之后要重初始化 BE（reload chunk / restart）；推荐先 merge 再 force-load/首次 tick。实测 `ScrollValue:256` 只有在 BE 初始化时读取才生效（`Speed:-256.0f`）；纯 live merge 后 Speed 仍停旧值。
4. **`/version` 在 Forge 1.20.1 不存在**；用 `forge tps`、`list`、`seed` 或 `data get` 做探活。RCON 连接日志在 `logs/debug.log`（`[Rcon: ...]` 就是命令原文+返回）。
5. **GC5 的实机细节**（sealer 方块 ID 的注册、能量/氧气供给、SealerManager 运行条件、P3 类）本 agent **未独立验证**；`servers/fabric-gc5` 由 root 搭建并正在/曾经探测，请以 root 的记录和 `fabric-gc5/logs/latest.log` 为准。我只从只读日志确认了 `Loading 50 mods`、`Done (1.238s)`、RCON 25576、以及 4 个 `Adding sealer at ... y=81 ...` 行。
6. **并发 RCON**：root 与 mod-fetch 在同一 Forge 实例上并发操作过（同一批方块/区块），世界内留有测试残留（x≈8–11,y≈99–101,z=8；x≈70–72,y≈80–81,z=70；forceload 可能还有 [4,4]–[5,5]）。做正式测量前建议 **重启一个干净世界或清场** 并独占 RCON。
7. **内存**：两个服务端同时运行曾到 ~3.5 GB RSS，本机空闲仅约 3–4 GB；建议串行。Forge 配 `-Xmx3G`，Fabric 由 root 配置（Zulu 21，RSS 曾 ~1.4–2.1 GB）。
8. **Forge 安装/网络**：官方 maven 慢是环境问题，已用 BMCLAPI+本地代理绕过；后续如需重装（如删了 libraries），用 `downloads/_tools/fetch.py` + `mirror_proxy.py` 重现即可。`curl.exe`/schannel 不可用，用 Python `urllib` 或 Java 自带的网络栈。
9. **GC5 服务器日志中的 `CapesLoader` SSLHandshakeException**：非致命（披风资源异步加载失败），不影响服务器启动或 tick。
10. **Ad Astra 未做服务端**：缺 NeoForge 1.21.1；且其许可为 Terrarium License，外传/复用前请确认条款。
11. `servers/forge-northstar/` 里保留的 `install-attempt*.log`、`installer.log` 为安装排障证据；`install.log` 2.4 MB。`downloads/_meta/` 保留 API 响应与源码证据；这些不是运行必需，可按需清理。
12. **阈值 / 放松配置**：四个模组的默认 cap、可调项、8,000,000 比较用放松方法详见 [`notes/thresholds.md`](thresholds.md)。其中 `servers/forge-northstar/world/serverconfig/northstar-server.toml` 的 `[sealer.oxygen] blocksPerRpm` 已由 16 改为 31250（256 RPM ⇒ 8,000,000；备份 `northstar-server.toml.bak-before-8m-20261220`），其余预算/延迟仍为默认 128 / 4096 / 20。
13. **收尾核对表**（离开前应满足）：`Get-Process java` 为空（或仅剩 root 明确还要用的实例并已告知）；`logs/latest.log` 有正常停止记录；`world/session.lock` 不再被占用；`server.properties` 未被意外覆盖；`downloads/MANIFEST.md` 与 `notes/live-setup.md` 已存在。

---

## 7. 附：关键命令速查

```powershell
# 环境变量（RCON）
$env:STARBEAM_RCON_PORT='25577'; $env:STARBEAM_RCON_PASSWORD='<redacted-local-test-password>'
$rcon = 'C:\Python314\python.exe','C:\Users\tenfr\Documents\deepseek-harness\第四工作区\starbeam-project\starbeam\tools\rcon.py'
# 探活
& $rcon[0] $rcon[1] 'list' 'forge tps' 'seed'
# Northstar sealer 最小配方（force-load 后）
& $rcon[0] $rcon[1] 'forceload add 0 0' 'setblock 8 100 8 northstar:oxygen_sealer[facing=east]' 'setblock 9 100 8 create:creative_motor[facing=west]' 'data merge block 9 100 8 {ScrollValue:256}'
# 约 1-2 s 后确认转速（期望 Speed 非 0；若 BE 在 merge 前已 tick，先 forceload remove 0 0 再 add 0 0 重载）
& $rcon[0] $rcon[1] 'data get block 9 100 8' 'data get block 8 100 8'
# 优雅停服
& $rcon[0] $rcon[1] 'stop'
# 确认无 java 残留
Get-Process java -ErrorAction SilentlyContinue | Select-Object Id,Path,StartTime
```
