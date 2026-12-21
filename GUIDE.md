# Starbeam 星芒气密引擎 · 使用指南

**版本 1.1**，2026-12-21。运行环境为 Paper 1.20.1 与 Java 17。Starbeam 用“星图 + 空气群”实时回答**这个位置的空气是否被完全封闭**；它按世界坐标区域管理独立星图，支持空岛按岛分图、自定义屏障列表、外部插件接管分类、群可视化、审计与逐次性能追踪。

本指南分为三部分：[对于玩家](#对于玩家) 解释答案与定义，[对于服主](#对于服主) 覆盖安装、配置、命令、运行与排障，[对于开发者](#对于开发者) 说明公共 API、架构、模块、构建与文档入口。

---

## 对于玩家

### 答案怎么读

Starbeam 对“某个位置的空气是否气密”返回四种状态：

| 状态 | 含义 | 怎么处理 |
|---|---|---|
| **SEALED** | 该位置在已确认的密闭空气群内，且答案对应最新 revision | 安全、气密 |
| **OPEN** | 不气密：存在开口、不在 A 群内，或目标不是可通行方块 | 漏气 |
| **PENDING** | 数据尚未就绪或正在同步，不是安全答案 | 等待或按不安全处理 |
| **UNAVAILABLE** | 不在任何星图范围、世界不匹配，或引擎暂不可用 | 不当作安全 |

只有 **SEALED** 代表气密。`PENDING` 表示问题还在等待答案，例如气闸门禁应保持关闭或继续等待。服务器可能通过计分板、聊天或玩法插件把这些状态展示给你。

### “气密”是怎么定义的

- 每个方块只有两种身份：**PASSABLE（可通行）** 或 **BARRIER（屏障）**。哪些材料算哪种由服务器配置决定；常见配置是空气可通行、其余为屏障，也可以配置成只有整块玻璃是屏障。
- **A 格**：一个可通行格，沿 **±X、±Y、±Z 六个方向**看，每条射线上都存在屏障，称为星封。这样的格子是密闭空气的候选，也叫**星封空气**。
- **群**：相邻的 A 格按六个方向连成的集合。群的边界格称为 B 格。
- **B 格**：与群内任意 A 格六面相邻、但自身不在群内的格子。B 格可能是屏障，也可能是可通行格。群的所有 B 格都是屏障时为 **SEALED**；只要存在一个可通行的 B 格，群就是 **OPEN**。
- 星封不等于物理封闭：六向视线闭合的格子仍可能通过 L 形通道通到外面，所以最终结论由群边界决定。`/starbeam glass` 会用独立的 flood fill 检查物理封闭内部，并与 A 集比较。
- 判定作用于方块坐标；它不依赖实体碰撞，也不把整栋建筑当作刚体。有洞的玻璃房里可能仍有 A 格或一个 OPEN 群，请以群状态与 `/starbeam viz` 的白点为准。

### 服务器之间的差异

- **屏障材料不同**：服主可能启用 `barrier-list` 模式。例如只把整块无色玻璃 `minecraft:glass` 当作 BARRIER，玻璃板、染色玻璃、石头、泥土与木头都按 PASSABLE 处理。此时用玻璃做外壳才会气密。
- **接管模式**：某些服务器由其他玩法插件决定哪些方块算外壳、哪些算内饰。内饰替换不会改变气密群。
- **多岛与多区域**：每个岛或显式区域有自己的星图。你所在坐标落在哪个区域，就查询哪个星图；区域之外返回 `UNAVAILABLE`。
- **隔离边界**：区域是固定世界坐标盒，跨区域边界的连通空间不会合并到同一个群。

---

## 对于服主

### 环境与安装

- 运行环境：Paper **1.20.1**，Java **17**。可选安装 BentoBox/BSkyBlock 用于自动按岛绑定，CoreProtect CE 作为补充事件源；Essentials 仅列在软依赖中。
- 下载 [dist/Starbeam-1.1.jar](dist/Starbeam-1.1.jar)，大小 **395,288 B**，SHA256 `F910CD9EA8AD80F20DCD57CA6A4016E6BCE6383ABF1C9F6CDD76A8173C33DEF4`。`dist/SHA256SUMS.txt` 列出发布产物校验值。
- 把 jar 放入服务器 `plugins/`，删除旧的 `Starbeam-*.jar`，避免同时加载多个版本。
- 启动一次，生成 `plugins/Starbeam/config.yml` 与 `plugins/Starbeam/lang/{zh-CN,zh-TW,en}.yml`。修改配置后重启服务器或使用 `/starbeam reload`。
- 只部署无服务端宿主时，使用 [dist/Starbeam-1.1-standalone.jar](dist/Starbeam-1.1-standalone.jar)，大小 **381,733 B**，SHA256 `C85D464C5EEBAF8449BE631A9711D4A0642B6304D445EDB744264A9C5E909747`。它不启动 Minecraft 服务端，详见[无服务端宿主](#无服务端宿主)。

### 兼容性、升级与备份

- 当前版本 **1.1**；`plugin.yml` 与全部 Maven 模块版本为 1.1。
- **群存档 v2**：当前格式为 `#STARBEAM-GROUP-ARCHIVE v2`，保存 A 成员、页拓扑记录、规范 `EDGE` 与可选 B 段，绑定 epoch、policy、world、origin 与尺寸。
- **旧群存档 v1**：1.1 明确拒绝 v1 群存档。升级前备份 `plugins/Starbeam/starmap/` 与 `plugins/Starbeam/group-archive/`，删除或改名旧 `latest.tsv`、`groups-rev*.tsv`，让 1.1 从 `.sbm` 或真实世界重建群。当前没有离线 v1→v2 迁移工具。
- **`.sbm` v2 星图归档**：1.1 可以加载并据此重建 A、群与页拓扑；`.sbm` 校验失败或与配置不匹配时自动回退世界扫描。
- **API 与命令**：`GroupInfo` 当前字段为 `regionId, id, verdict, size`；`SealQueryResult` 当前字段包含 `groupsTouching`，旧 root/anchor 字段已从公共 API 移除。`/starbeam groups`、`at` 与状态行按当前字段输出。群 id 在变更后重新分配，不保证跨 revision 稳定。
- **回退**：`dist/Starbeam-1.0.jar` 保留为历史归档；降级前备份当前 `.sbm` 与群存档，并确认旧版本对当前归档的处理方式。

### 星图与区域模型

- **星图**：一张二值方块地图，保存 `PASSABLE` 与 `BARRIER`。每轴范围 16–1024，按 16 格页粒度设置。星图常驻内存，承载 A 集、ownership block、群与查询缓存。运行时引擎为每个非空页维护页内 6 连通 ownership block，A 格指向块、块指向群、群拥有块列表；`PageTopology` 作为惰性存档与诊断视图按需构建。
- **区域**：世界中的轴对齐坐标盒 `[origin, origin+size)`，绑定一张独立星图。一个区域拥有独立 map、engine、worker、`.sbm` 与群存档；区域之间群互不相通、互不影响。
- **路由只看世界坐标**：方块变化落在哪个区域，就只提交给那个区域。`owner` 与 `islandId` 只是绑定元数据，用于发现、查询、预加载与卸载策略。
- **BentoBox 绑定**：`regions.mode: islands` 或 `multi` 时，自动为每个存活岛建绑定，跳过 `deleted=true` 的历史记录。显式 `regions.list` 优先于自动岛绑定。
- 当前 Starbeam 管理 `domain.world` 指定的世界；其他世界不建绑定，除非在 `regions.list` 中显式声明。

### 配置参考

#### 通用

| 键 | 默认 | 说明 |
|---|---|---|
| `language` | `zh-CN` | 提示语言：`zh-CN`、`zh-TW`、`en`；环境变量 `STARBEAM_LANG` 与 `-Dstarbeam.lang` 优先 |
| `domain.world` | `bskyblock_world` | 管理的世界名 |
| `runtime.queue-capacity` | `1024` | 每区域 worker 有界队列容量；满时 fence/resync，查询进入 PENDING |
| `runtime.coalesce-window-ms` | `250` | 事件桥合并软窗口毫秒数；超过窗口只记录告警与 `slowEpisodes`，不丢位置、不强制陈旧 diff；0 关闭告警与指标 |

#### 单星图模式

`regions.mode: single` 时生效，也作为显式区域的默认值。

| 键 | 默认 | 说明 |
|---|---|---|
| `domain.origin-x/y/z` | `-512/-64/288` | 本地 (0,0,0) 对应的世界坐标 |
| `domain.auto-origin-from-island` | `true` | 单域模式下由 BentoBox 岛中心推导原点 |
| `domain.size-x/y/z` | `1024/1024/1024` | 单域星图三轴尺寸；16–1024，按 16 向上取整 |
| `scan.center-x/y/z` | `0/80/800` | 初始扫描中心 |
| `scan.radius` | `96` | 初始扫描 X/Z 半径；框外按开放真空处理 |
| `scan.min-y` / `scan.max-y` | `32/192` | 初始扫描 Y 范围 |
| `test.center-x/y/z` | `300/160/800` | `/starbeam build` 与 `selftest` 的测试区；需位于已加载区域且基线 A=0 |

#### 多星图与按岛区域

| 键 | 默认 | 说明 |
|---|---|---|
| `regions.mode` | `single` | `single` 单星图；`islands` 每个存活 BentoBox 岛独立星图；`multi` 显式区域加岛绑定 |
| `regions.size-x/y/z` | `256/256/256` | 岛图默认三轴尺寸；16–1024，按 16 的倍数 |
| `regions.auto-size` | `true` | 保护范围大于默认尺寸时，按保护范围与 `margin` 扩充 X/Z，上限 1024 |
| `regions.margin` | `16` | `auto-size` 额外留边 |
| `regions.preload` | `false` | `true` 启动加载全部绑定；`false` 按需加载 |
| `regions.preload-owners` | `[]` | owner UUID 列表；`preload:false` 时仍在启动时加载这些岛主的星图 |
| `regions.list` | `[]` | 显式区域：`id`、`world`、`origin-x/y/z`、`size-x/y/z`、`owner`、`island`；显式区域优先 |

**区域几何规则**：

- 岛图以岛中心为水平中心，`origin = center - size/2`；Y 下界为 `centerY - sizeY/2`。
- 岛图必须完整包含 BentoBox 保护范围 `center ± protectionRange`，包括 X/Z 四角、中心与 Y 中心。
- 启动以及 BentoBox `CREATED`、`RESETTED`、`RANGE_CHANGE` 后校验：每个岛图包含保护范围，所有区域两两不重叠。违反时打印 `Starbeam FATAL` 与原因，并关闭服务器。这是有意的 fail-closed 行为。
- 修复方式：增大 `regions.size-x/z`，启用 `auto-size`，增大 BentoBox 岛间距或减小保护范围，或者移除重叠的显式区域。

#### 策略

| 键 | 默认 | 说明 |
|---|---|---|
| `policy.mode` | `passable-list` | `passable-list`：空气与 `extra-passable` 可通行，其余为屏障；`barrier-list`：仅列表内材料为屏障，其余全部可通行 |
| `policy.extra-passable` | `[]` | 仅 `passable-list` 生效 |
| `policy.barrier-list` | `[]` | 仅 `barrier-list` 生效的完整屏障材料表；空列表表示全图可通行；例：`[GLASS]` 只认整块无色玻璃 |

策略与列表属于归档身份。修改后，旧 `.sbm` 与旧群存档会因 policy 不匹配被拒绝，随后回退世界扫描。

#### 归档与诊断

| 键 | 默认 | 说明 |
|---|---|---|
| `archive.enabled` | `true` | 群存档开关 |
| `archive.directory` | `group-archive` | 群存档目录；区域模式追加 `/regions/<id>` |
| `archive.sbm-file` | `starmap/domain.sbm` | `.sbm` 路径；区域模式为 `starmap/regions/<id>/domain.sbm` |
| `archive.sbm-deflate` | `true` | `.sbm` 页帧优先压缩 |
| `archive.sbm-warm-load` | `false` | `true` 时优先校验 `.sbm` 并恢复；失败或配置不符时回退世界扫描 |
| `debug.auto-audit` | `true` | 批次后做群、成员、块归属、页拓扑与标签不变量校验 |
| `debug.log-batches` | `true` | 事件批次日志；生产环境可关闭以降低主线程开销 |
| `diagnostics.track-player` | `""` | 逐次性能追踪目标玩家；空为关闭 |
| `diagnostics.track-log-every` | `25` | 每 N 个样本输出滚动摘要 |
| `diagnostics.track-slow-sync-ms` | `5.0` | 主线程同步慢点阈值 |
| `diagnostics.track-slow-engine-ms` | `25.0` | worker 引擎慢点阈值 |

### 参考配置：按岛 + 仅整块玻璃 + 预加载测试岛

```yaml
language: zh-CN
regions:
  mode: islands
  size-x: 192
  size-y: 256
  size-z: 192
  auto-size: true
  preload: false
  preload-owners:
    - 00000000-0000-0000-0000-000000000000   # 替换为测试岛或活跃岛岛主 UUID
  list: []
runtime:
  coalesce-window-ms: 250
policy:
  mode: barrier-list
  barrier-list: [GLASS]
diagnostics:
  track-player: ""
```

这份配置为每个存活岛建立独立星图，只把整块无色玻璃视作屏障，并在启动时加载指定岛主的星图。其余岛保持 UNLOADED，在命令或 API 需要时加载。

### 启动、加载、归档与关闭

1. 启动时读取 `plugins/Starbeam/config.yml` 与 `lang/`，日志输出 `Starbeam ready` 与 `mode=... regions=N loaded=M`。`preload:true` 加载全部绑定；`preload-owners` 加载指定 owner；其余保持 UNLOADED。
2. 首次加载区域：没有可用 `.sbm`，或 warm-load 关闭、校验失败时，执行世界扫描并输出 `Baseline ready: scannedBlocks=... barrierCells=...`；有合格 `.sbm` 时快速恢复。随后建立 A 索引与 ownership block；`PageTopology` 按需构建。
3. 运行中：Bukkit 方块事件在下一 tick 批量同步；命令与测试编辑走直接编辑路径；外部改动由 `notifyBlockChanged(s)` 通知。
4. 关闭：正常 `stop` 会为每个已加载区域保存 `.sbm` 与群存档，然后关闭 worker 并释放内存。请使用正常停止流程；强杀进程会丢失最新内存状态，下次可从 `.sbm` 或世界扫描恢复。
5. 手动归档命令：`/starbeam save [regionId]`、`archivecheck`、`archiveload` 操作群存档 v2；`/starbeam sbm-save`、`sbm-verify`、`sbm-load`、`sbm-info` 操作 `.sbm` v2。区域模式下的路径为 `plugins/Starbeam/starmap/regions/<id>/domain.sbm` 与 `plugins/Starbeam/group-archive/regions/<id>/latest.tsv`。

### 运行时与延迟合并

- **单写者**：每个区域一个 worker 与一个有界队列。worker 串行处理批次，完成同步 `apply` 后原子发布新 revision 与 epoch；查询通过 revision 与 epoch 判断答案是否新鲜。
- **新旧 revision**：`acceptedRevision` 表示已接受的最新版本，`appliedRevision` 表示已落定版本；两者一致且状态为 `RUNNING` 时区域 quiescent。
- **事件桥**：事件到达时只把世界坐标加入 pending 集合。区域 quiescent 时，下一 tick 读取真实世界并只对发生分类翻转的坐标提交 diff；积压或重建期间，位置留在 `SyncCoalescer`，同坐标的新事件合并，区域恢复 quiescent 后只读一次最终世界并提交一个最终 diff。这样不会对落后的星图做 diff，也不会丢掉先放后破的改动。
- **`runtime.coalesce-window-ms`**：默认 250 ms，是软窗口与诊断阈值。超过窗口只记录一次告警并增加 `slowEpisodes`；不丢位置，不强制陈旧 diff。设为 0 可关闭告警与指标。
- **退避**：延迟刷新由 `FlushPolicy` 调度，至少延迟 1 tick，按 1→2→5→10 tick 退避，避免同 tick 递归。
- **重试与丢弃**：被拒绝的提交，例如 `OVERLOADED` 或区域尚未就绪，保留在 pending 中并在后续 tick 重试。pending 只在区域卸载或终态失败时丢弃。
- **监控**：`/starbeam runtime` 显示 worker 的 accepted/applied、队列、状态以及桥的 pending 峰值、合并、延迟、拒绝、重试等统计；高频监控使用它。`/starbeam status` 与 `regions` 在 worker 繁忙时返回快照，并把引擎统计延后到 quiescent；它们不会抢引擎锁。`/starbeam audit` 与 `auditdeep` 异步执行。

### 常用命令

| 任务 | 命令 | 说明 |
|---|---|---|
| 状态与排障 | `/starbeam status` | 当前活动区域状态与上次批次、上次构建；worker 繁忙时引擎统计显示 busy 快照 |
| | `/starbeam groups [limit]` | 活动区域群列表：SEALED/OPEN、id、大小、样本坐标 |
| | `/starbeam at <x> <y> <z>` | 查询点：Current/Pending、A/屏障、六向掩码、群 id/大小、`firstCell` |
| | `/starbeam audit` / `auditdeep` | 异步执行；`audit` 校验不变量，`auditdeep` 额外做 BFS oracle 对拍 |
| | `/starbeam runtime [pause\|resume]` | 查看 worker 与合并统计；暂停或恢复 worker，用于排障与压测 |
| | `/starbeam api [x y z]` | 验证公共 API 服务；可选查询坐标 |
| | `/starbeam bench [side] [cycles]` | 异步引擎基准，结果写日志 |
| | `/starbeam reload` | 重载所有已加载区域的基线；新 epoch，期间查询 PENDING |
| 测试与搭结构 | `/starbeam set <x> <y> <z> <material>` / `break <x> <y> <z>` | 通过编辑路径修改方块并同步算法 |
| | `/starbeam build <room5\|room9\|two\|s1\|clear>` | 在测试区搭建或清理演示结构 |
| | `/starbeam selftest` | 8 步自测；要求测试区位于已加载区域且基线 A=0、groups=0 |
| 区域与星图 | `/starbeam regions` / `region list` | 所有绑定：LOADED/UNLOADED、边界尺寸、rev/epoch/A/groups、owner/island |
| | `/starbeam region info <id>` | 单区域边界、状态、owner 与 island |
| | `/starbeam region load <id>` / `unload <id>` | 加载：warm-load 或世界扫描；卸载：保存归档并释放内存 |
| | `/starbeam region reload <id>` / `loadall` / `unloadall` | 单区重扫、批量加载、批量卸载 |
| | `/starbeam region create <id> <ox> <oy> <oz> <sx> <sy> <sz> [owner]` / `remove <id>` | 运行时新增或移除显式绑定；`create` 校验重叠并回滚 |
| 可视化与审计 | `/starbeam viz [radius] [seconds] [ghost]` / `viz stop` | A 格中心白色 `END_ROD`，每 3 秒刷新；`ghost` 红点标幽灵空气 |
| | `/starbeam glass [radius]` / `glass <x> <y> <z> [radius]` | 独立 flood fill 审计玻璃房内部与 A 群 |
| 策略与接管 | `/starbeam oracle [status\|stats\|demo on\|demo off\|clear]` | 接管模式状态、内置验收 oracle、清除 |
| | `/starbeam notify <x> <y> <z>` | 诊断：对已改方块走一次事件同步分类 |
| 性能 | `/starbeam perf [report\|status\|csv\|reset\|on\|off\|track <player>]` | 逐次放置与拆除追踪、导出、重置 |
| 归档 | `/starbeam save [id]` / `archivecheck [id]` / `archiveload [id]` | 群存档保存、校验、加载；无 id 时保存或校验全部已加载区域，加载当前活动区域 |
| | `/starbeam sbm-save [id]` / `sbm-verify [id]` / `sbm-load [id]` / `sbm-info [id]` | `.sbm` 保存、校验、加载、元数据 |
| 其他 | `/starbeam island` | BentoBox 可用性与当前岛信息 |
| | `/starbeam help` | 本地化帮助 |

权限：`starbeam.admin`，默认 OP 与控制台。普通玩家不需要命令。`set`、`break`、`build`、`clear`、`selftest` 只用于测试区。

### 诊断命令的当前行为

- `/starbeam status` 与 `/starbeam regions` 在 worker 忙时不会阻塞主线程等待引擎锁。引擎统计会显示为 busy，并给出上一次完成的 A、群数快照；待区域 quiescent 后再调用即可看到完整统计。
- `/starbeam audit` 与 `/starbeam auditdeep` 在异步线程执行，结果回到主线程发给命令发送者。大群审计可能需要数秒，命令不会立刻返回结果。
- `/starbeam runtime` 不取引擎锁，适合在重放、合并或压测期间高频轮询。
- `/starbeam runtime pause` 暂停 worker 后，事件与通知仍会进入 pending 并合并；`resume` 会立即唤醒重试，恢复后提交一次最终 diff。这是排障与压测工具，生产环境正常运行时保持 worker 继续工作。

### 群可视化与玻璃房审计

**`/starbeam viz`**

```text
/starbeam viz [radius] [seconds] [ghost]     # 默认 radius=24, seconds=30
/starbeam viz stop
```

- 对每个在线且有 `starbeam.admin` 权限的管理员，收集其半径内、所有已加载区域的 A 格；每 3 秒在方块中心 `(x+0.5, y+0.5, z+0.5)` 生成 1 个白色稳定 `END_ROD` 粒子，参数为 `count=1, offset=0, speed=0`，只发给该管理员。
- 白点表示 A 空气；没有白点的空气格不在 A 中。`ghost` 模式在物理封闭内部但非 A 的幽灵空气位置显示红色 `REDSTONE`。OPEN 群的 A 仍显示白点，请用 `/starbeam groups` 或 `/starbeam at` 查看群状态。
- 默认半径 24、持续 30 秒；半径上限 32，时长上限 120 秒；单个管理员最多 20,000 格。可视化只发客户端粒子，不修改世界或星图。

**`/starbeam glass`**

```text
/starbeam glass [radius]                       # 以当前活动区域中心为圆心，默认 48
/starbeam glass <x> <y> <z> [radius]
```

它不依赖星封定义：取玻璃包围盒并外扩 3 格，从边界对 PASSABLE 格做 6 邻域 flood fill，到不了的格为物理封闭内部，再逐格与 A 集比较。输出包括：

- `physical interior`，其中 AIR 与其他可通行内饰的数量；
- `enclosedA`、`enclosedGhostAir/Other` 幽灵空气、`A-not-flood-enclosed`，即 A 但物理通外部，通常属于 OPEN 群；
- 各群在玻璃包围盒内的 A 数与样本坐标，以及最终 `verdict` 行。

矩形玻璃包围盒会包含形状外的普通空气，`bbox` 的 `nonA` 仅作参考，结论以 flood-enclosed 为准。

### 逐次性能追踪

```yaml
diagnostics:
  track-player: Tenfrend_b      # 空为关闭
  track-log-every: 25
  track-slow-sync-ms: 5.0
  track-slow-engine-ms: 25.0
```

- 对目标玩家的每次 `BlockPlaceEvent` 与 `BlockBreakEvent` 记录：`op=PLACE/BREAK`、坐标、材质、`sync_ms`、`engine_ms`、`batchToggles`、A、groups、批次类型，以及引擎计数器 `splits`、`merges`、`floodRuns`、`floodVisitedCells`、`floodVisitedPages`、`pagesRebuilt`、`bDirtyGroups`、`fastNegated`、`fastNegationMisses`、`owner*`、`scanNanos`、`mutateNanos` 等。`sync_ms` 是主线程分类、比较与提交的时间，包含追踪与日志开销；`engine_ms` 是 worker 中 `BatchResult.nanos` 按本批 tracked 变更均摊后的时间。同类替换的引擎耗时为 0。
- 命令：`/starbeam perf report` 显示滚动 p50/p90/p95/p99/max、均值、慢点计数与最慢 8 条；`/starbeam perf csv` 写 `plugins/Starbeam/perf/placements-<player>.csv`；另有 `reset`、`on|off`、`track <player>`。
- 追踪与 `debug.log-batches` 都会增加主线程开销。评估线上性能时先关闭日志与追踪，或分别测量。
- 实机记录：第一轮 smoke 见 [live-smoke/REPORT.md](../benchmark-suite/results/v1.1/live-smoke/REPORT.md)；第二轮高负载压测见 [stress-live/REPORT.md](../benchmark-suite/results/v1.1/stress-live/REPORT.md)，最终数字以该报告为准。引擎侧数据见 [ROUND2_PERF_SUMMARY.md](../benchmark-suite/results/v1.1/ROUND2_PERF_SUMMARY.md)。

### 接管模式

- 注册 `BlockStateOracle` 后，Starbeam 把每次分类交给 oracle：事件批次、`notifyBlockChanged(s)`、`/starbeam set`、baseline 与 resync 世界扫描都会调用 `classify(World, int, int, int, Material)`。
- 返回 `BARRIER` 或 `PASSABLE`，也可以返回 `null` 交给下一个 oracle 或本地策略。与当前星图比较，相同则零引擎更新，不同则只提交该坐标迁移。
- 注册与注销：`/starbeam oracle` 命令用于查看状态与运行演示；代码中使用 `StarbeamAPI.registerBlockStateOracle`。oracle 集合变化后，下一主线程 tick 重扫所有已加载区域。
- oracle 在主线程被调用，包括基线全扫，必须快速、不阻塞、不做 IO。异常或返回 `null` 会被限流记录并降级。统计见 `/starbeam oracle stats`。
- 接管期间 policy 标记为 `...+takeover`，`sbm-load` 与 `archiveload` 被禁用，要求 fresh world scan；`save`、`sbm-verify`、`archivecheck` 正常。注销最后一个 oracle 后恢复本地策略，本地归档重新可用。
- 内置验收：`/starbeam oracle demo on` 只把 STONE 当作 BARRIER，其余 PASSABLE；`/starbeam oracle demo off` 或 `clear` 恢复。

### 内存与性能建议

- **按需加载**：默认 `preload:false`，只加载活跃岛。`preload-owners` 用于启动时预载指定岛；长期不用的区域用 `/starbeam region unload <id>` 或 API 卸载，卸载会先保存 `.sbm` 与群存档，再释放 map、A 索引、块结构、群与 worker。
- **控制区域大小**：区域越贴近实际建筑，基线扫描、A 集与页数量越小。`auto-size` 覆盖保护范围即可，不必把 1024³ 作为默认。
- **冷启动**：基线扫描在主线程同步执行，并需要加载 chunk。大区域会带来启动停顿，可能触发 Paper Watchdog 告警。上线前在实际存档上测试；也可用 Chunky 预生成或保持 chunk 常驻。`.sbm` warm-load 可以减少重复扫描，但首次建立仍要付扫描成本。
- **内存**：200³ 壳的同 bench `System.gc()` 后堆使用约 161 MB，是数量级参考，不是 footprint 测量。1024³ 稠密页的理论上限约 9 GiB，块结构还有额外开销；实际容量取决于堆与形状。把 `-Xmx` 留给世界、区块与其他插件。
- **队列与合并**：`runtime.queue-capacity` 默认 1024。持续大规模改动时，worker 会积压，事件桥保留并合并 pending 位置；watchdog 不被打断，但查询会按已发布 revision 回答。压测或监控用 `/starbeam runtime`，避免高频 `/starbeam status`。
- **诊断开销**：生产环境可关闭 `debug.log-batches` 与 `diagnostics.track-player`，把 `debug.auto-audit` 保留给测试服或按需开启。`/starbeam audit`、`auditdeep`、`bench`、`glass` 是诊断工具，不在正常编辑路径上。
- **分区**：多区域可并行；单个区域内部串行。超大建筑可拆为互不相连的区域，但跨区域边界的连通空间不会合并为同一群。
- **无服务端测量**：算法的引擎内耗时与 Paper 实机不是同一口径。实机包含搭房、事件、调度、等待与 tick，多数小形状的端到端等待在数毫秒到数十毫秒。详见 [SCENARIOS.md](../benchmark-suite/results/v1.1/SCENARIOS.md) §6 与 [DEGRADATION.md](../benchmark-suite/results/v1.1/DEGRADATION.md)。

### 故障排查与 FAQ

| 现象 | 原因与处理 |
|---|---|
| `PENDING(REGION_NOT_LOADED)` | 坐标所属区域为 UNLOADED。执行 `/starbeam region load <id>` 或让外部逻辑调用 `loadRegion`。UNLOADED 区域跳过事件，加载时从真实世界重建。 |
| `UNAVAILABLE(OUT_OF_DOMAIN)` | 坐标不在任何绑定区域，或世界不匹配。检查区域 bounds 与 `domain.world`。 |
| `PENDING(BASELINE_NOT_READY / RESYNC_REQUIRED / STALE_REVISION / TIMEOUT)` | 区域在加载、重扫、同步或已落后。等待 `/starbeam runtime` 显示 quiescent 后重试；`awaitCurrent` 超时返回 PENDING。不要把 PENDING 当安全。 |
| 启动出现 `Starbeam FATAL...` 后服务器关闭 | 区域布局无效：岛图未覆盖保护范围，或区域重叠。按日志给出的区域与所需尺寸调整 `regions.size-x/z`、`auto-size`、BentoBox 间距或保护范围。 |
| 启动很慢或出现 Watchdog thread dump | 大区域冷扫描在主线程执行。减小 `regions.size-x/z`，用 `preload-owners` 只加载活跃岛，预生成 chunk，或开启 `.sbm` warm-load。 |
| `/starbeam status` 显示 `engine: busy` | worker 正在处理积压或重放；这是非阻塞诊断行为。等待 quiescent 后再查，或使用 `/starbeam runtime` 观察进度。 |
| 执行 `/starbeam audit` 后没有立刻回复 | `audit` 与 `auditdeep` 异步执行；大群可能需要数秒，结果完成后回到主线程发送。 |
| `selftest` 全部 FAIL 或报无区域 | `selftest` 要求测试区位于已加载区域，且开始时基线 A=0、groups=0。清空测试区并重载或重启，或临时添加显式 test 区域。不要把它当引擎故障。 |
| `sbm warm-load rejected ... PolicyMismatchException` | 策略、模式、尺寸、世界或原点与存档不符。系统随后自动世界扫描；若想复用旧档，恢复原策略、尺寸与原点。 |
| 接管模式下 `sbm-load` 或 `archiveload` 被禁用 | 接管期间要求 fresh world scan。使用 `/starbeam region reload`、`unload` 后 `load`；注销最后一个 oracle 后恢复本地策略与归档加载。 |
| 改了玻璃或内饰但没有变化 | 检查 `policy.mode` 与 `barrier-list`；检查坐标是否在区域 bounds 内；检查是否落在显式区域或其他岛图；接管模式下检查 oracle 返回值。 |
| 玻璃房看起来密封但显示 OPEN | 星封按六向视线定义。用 `/starbeam at` 查看掩码与群，用 `/starbeam groups` 查看群状态，用 `/starbeam glass` 查看物理封闭内部与 A 的覆盖差异。 |
| 使用中出现 `slowEpisodes` 告警或 pending 增长 | 事件桥在积压期间保留并合并位置，恢复后提交一次最终 diff；告警不表示丢位置。用 `/starbeam runtime` 查看 pending 峰值、队列与 accepted/applied 差距，按需缩小区域或降低改动速率。 |
| 内存占用高或岛很多 | 默认 `preload:false`；卸载不用的区域；缩小区域；按在线或访问调度加载。 |
| 存档无法加载或升级后报群存档格式错误 | 群存档 v1 不被 1.1 读取。备份并让 Starbeam 从 `.sbm` 或世界重建；保持 config 的 world、origin、size、policy 与归档一致。 |
| 需要看性能是否变化 | 用 `diagnostics.track-player` 与 `/starbeam perf report`、`csv`；先看 p95/p99/max、慢点坐标、A/groups 与批次 toggles；同时关闭追踪与批次日志做对照。 |

### 多语言

- 语言优先级：环境变量 `STARBEAM_LANG` > JVM 参数 `-Dstarbeam.lang` > config `language`；默认 `zh-CN`。可用值包括 `zh-CN`、`zh_CN`、`zh-Hans`、`zh-TW`、`zh_TW`、`zh-Hant`、`en`、`en-US`。
- 内置三份预设：`zh-CN`、`zh-TW`、`en`；首次启动复制到 `plugins/Starbeam/lang/`，可直接编辑覆盖，修改后重启。缺失键回退英文，再回退键名。
- 已本地化范围：命令帮助、用法、回复与错误，区域生命周期与致命布局提示，可视化与性能命令提示，启动 ready 与 fatal 日志。底层调试、基准、`selftest`、`audit`、`perf report` 与 `glass` 的技术字段保持英文。
- 新增语言：复制 `en.yml` 为 `plugins/Starbeam/lang/<code>.yml` 并翻译；`Messages.normalize` 需加入该代码映射。详见 [MAINTAINING.md](MAINTAINING.md)。

### 无服务端宿主

`starbeam-standalone` 不依赖 Paper 与 Minecraft 类型，使用同一份 `starbeam-engine`、`starbeam-core` 与 `starbeam-bridge`，加一套纯 Java 的虚拟世界、时钟与场景壳。它复刻 Paper 侧的 quiescence、暂停与恢复、延迟重试、pending 合并、`.sbm` 与群存档语义。

```powershell
java -jar dist\Starbeam-1.1-standalone.jar smoke
java -jar dist\Starbeam-1.1-standalone.jar bench --out bench.csv
java -jar dist\Starbeam-1.1-standalone.jar geometries --out geometries.csv
java -jar dist\Starbeam-1.1-standalone.jar extreme
java -jar dist\Starbeam-1.1-standalone.jar serve --grid 64 --regions 2,1,2
java -jar dist\Starbeam-1.1-standalone.jar run starbeam-standalone\examples\scenario.txt
```

- `smoke` 运行内置自检；`bench` 测小房与大房；`geometries` 运行 17 个标准几何；`extreme` 运行 R512 圆环，仅在 standalone 提供；`serve` 进入交互场景壳；`run` 执行脚本。
- R512 圆环：1024³ 域、外半径 512、中心线 495、截面 16、A=2,506,256。open-world 薄壳基线端到端 1,216 ms，solid-rock 对照 38,153 ms；两处截面切断 269.2 ms，还原 28.4 ms。详见 [starbeam-standalone/README.md](starbeam-standalone/README.md) 与 `starbeam-standalone/results/r512-*.md`。
- 17 形状 `build_batch` 端到端：`shell64` 1,268 ms、`shell128` 3,550 ms、`shell200` 13,483 ms。这些数字与 Paper 实机、引擎探针不是同一口径。

---

## 对于开发者

### 架构总览

```text
Bukkit / CoreProtect 事件 ──> StarbeamListener + SyncCoalescer（pending 坐标，同坐标合并）
                                  │ 仅对 quiescent 区域读真实世界并 diff
                                  ▼
                        RegionService.syncWorldLocations
                  读世界材质 → 分类（本地 policy 或 BlockStateOracle）
                                  → 与 BinaryStarMap 比较 → 只提交 diff
                                  ▼
                       StarbeamRuntime（每区域一个单写者 worker + 有界队列）
                                  ▼
                       SealEngine.applyChanges
                        ① A−：摘格 → 单格快否定 26 邻域见证 → 命中则结束
                              未命中 → 受影响页重分区 → 块图 flood，早停或按块重指 owner
                        ② A+：页内增量 block 并查集 → 新块建群/并入/合并 → 块列表拼接
                        ③ B 缓存失效并返回 bDirtyGroups
                                  │ 原子发布新 revision / epoch
                                  ▼
                       StarbeamAPI.query / awaitCurrent（新鲜度门 + 惰性精确 isOpen）
```

- 引擎 `starbeam-engine` 不依赖 Paper：`BinaryStarMap`、`AIndex`、`PageBlocks`、`PageTopology`、`SealEngine`、archive、runtime、bench。`SealEngine.java` 当前 SHA256 为 `31E585687CEB82BD69CDE2E840C839E3CF665F5AB06F458DFB472CE5CC91D206`。
- 共享桥 `starbeam-bridge` 提供 `SyncCoalescer`、`FlushPolicy`、`WorldKey`，由 `starbeam-paper` 与 `starbeam-standalone` 共用。Paper 插件 shade 该模块。
- `starbeam-paper` 负责世界、事件、BentoBox、CoreProtect、配置、区域、API、可视化、审计、追踪、命令与多语言；每个区域独立 `RegionService`。
- `starbeam-standalone` 负责虚拟世界、独立区域、事件桥与场景壳、基准与几何目录；它不包含 Paper 专属的命令、权限、粒子、i18n 或真实区块加载。
- 最终引擎用块图 flood 处理大群删除，用精确逐格 BFS 处理少于 512 格的小群；engine-opt 对照分支的 `SplitStrategy`、`STREAM` 与 `PARALLEL` 结果收集路径保留在实验记录中，未进入最终引擎。快否定可用 `-Dstarbeam.engine.fastNegation=false` 关闭；`TINY_GROUP_CELLS` 可用 `-Dstarbeam.engine.tinyGroupCells=N` 覆盖，默认 512。

更细的模块地图、不变量与改动指南见 [MAINTAINING.md](MAINTAINING.md)；算法推导与实测见 [docs/12-round2-algorithms.md](docs/12-round2-algorithms.md)；性能来源见 [docs/starbeam-performance-origins.md](docs/starbeam-performance-origins.md)。

### 获取服务与查询

```java
import dev.starbeam.paper.api.*;
import org.bukkit.Location;

StarbeamAPI starbeam = StarbeamAPI.get();     // 或 Bukkit.getServicesManager().load(StarbeamAPI.class)
if (starbeam == null) return;

SealQueryResult r = starbeam.query(player.getLocation());
switch (r.verdict()) {
    case SEALED -> { /* 气密 */ }
    case OPEN -> { /* 漏气；可读取 r.reason() */ }
    case PENDING -> { /* 未就绪或同步中，不能当作 SEALED */ }
    case UNAVAILABLE -> { /* 区域外或不可用 */ }
}
boolean sealed = starbeam.isSealed(block.getLocation()); // 仅 fresh SEALED 为 true
```

- `query` 可在任意线程调用，读取已发布状态，带 revision、epoch 与 policy 新鲜度门。
- `awaitCurrent(Location, timeoutMs)` 会阻塞到获得新鲜答案或超时；禁止在主线程调用，超时返回 `PENDING(TIMEOUT)`。它适合异步门禁、计分板或任务。
- `notifyBlockChanged(Location)` 与 `notifyBlocksChanged(Collection<Location>)` 用于外部插件绕过 Bukkit 事件修改世界之后：先改世界，再通知；下一次主线程 tick 读取真实方块并提交，幂等，可从任意线程调用。通知会加入事件桥的 pending 集合，积压期间与后续事件合并。
- `requestResync()` 触发已加载区域的完整重扫并产生新 epoch；期间查询 PENDING，pending 位置在重扫完成、区域恢复 quiescent 后继续 diff。

### 查询、群与区域 API 速查

| 方法 | 返回 | 说明 |
|---|---|---|
| `query(Location)` / `query(World,int,int,int)` | `SealQueryResult` | 按坐标路由；区域外 `UNAVAILABLE/OUT_OF_DOMAIN`；未加载 `PENDING/REGION_NOT_LOADED` |
| `verdict(Location)` / `isSealed(Location)` | `SealVerdict` / `boolean` | 便捷判断；PENDING 与 UNAVAILABLE 一律非 SEALED |
| `groupAt(Location)` | `Optional<GroupInfo>` | 所属群；非 A 格若只接触一个群也返回 |
| `groups()` | `List<GroupInfo>` | 所有 quiescent 区域的群；`GroupInfo` 字段为 `regionId, id, verdict, size` |
| `regions()` | `List<RegionInfo>` | 全部绑定，含 UNLOADED；字段：`id, world, originX/Y/Z, sizeX/Y/Z, owner, islandId, loaded, status, revision, epoch, groupCount, airCount`，并提供 `contains(x,y,z)` |
| `regionAt(Location)` | `Optional<RegionInfo>` | 按坐标归属查找，不依赖加载状态 |
| `regionsOwnedBy(UUID)` | `List<RegionInfo>` | 按岛主绑定查找 |
| `loadRegion(id)` / `unloadRegion(id)` | `RegionInfo` | 加载：warm-load 或世界扫描；卸载：保存归档并释放内存 |
| `revision()` / `epoch()` / `status()` | `long / long / String` | 当前活动区域的运行时状态 |
| `awaitCurrent(Location, timeoutMs)` | `SealQueryResult` | 非主线程阻塞到 fresh |
| `registerBlockStateOracle` / `unregisterBlockStateOracle` / `blockStateOracles` / `isTakeoverMode` | 接管模式管理 | 见下文 |
| `notifyBlockChanged(s)` / `requestResync()` | `void` | 外部改动通知与全量重扫 |

`SealQueryResult` 字段：`verdict`、`reason`、`revision`、`epoch`、`observedRevision`、`requiredRevision`、`groupId`、`groupSize`、`a`、`barrier`、`columnHitMask`（+X=1、-X=2、+Y=4、-Y=8、+Z=16、-Z=32）、`allSixHit`、`groupsTouching`。`groupsTouching` 表示非 A 可通行格接触的群 id；A、PENDING、UNAVAILABLE 时为空数组。引擎内部 `SealQueryResult.Current` 用不透明代表格 `firstCell` 标识群；公共 API 不承诺稳定位置。

`PENDING` 常见 reason：`STALE_REVISION`、`BASELINE_NOT_READY`、`RESYNC_REQUIRED`、`REGION_NOT_LOADED`、`TIMEOUT`。`UNAVAILABLE` 常见 reason：`OUT_OF_DOMAIN`、`WRONG_WORLD`、`INVALID_LOCATION`、`ENGINE_FAILED`、`ENGINE_CLOSED`。`TOPOLOGY_PENDING` 与 `BOUNDARY_PENDING` 尚未启用；引擎 `isOpen` 惰性精确，积压或未落定仍返回 `STALE_REVISION` 等既有 reason。

任何 `PENDING` 或 `UNAVAILABLE` 都不是安全结论。门禁应拒绝或延迟，等待 fresh 再判定，不要在旧 revision 的缓存上做安全决策。区域 quiescent 时，引擎 `isOpen` 始终返回精确的 SEALED/OPEN。

### 接管模式 API

```java
@FunctionalInterface
public interface BlockStateOracle {
    BlockClassification classify(World world, int x, int y, int z, Material material);
    default int priority() { return 0; }
}
public enum BlockClassification { PASSABLE, BARRIER }
```

```java
BlockStateOracle shellOracle = (world, x, y, z, material) ->
        myCapsule.isShell(x, y, z) ? BlockClassification.BARRIER : BlockClassification.PASSABLE;

starbeam.registerBlockStateOracle(shellOracle);         // 或 registerBlockStateOracle(shellOracle, priority)
starbeam.unregisterBlockStateOracle(shellOracle);       // 最后一个移除后恢复本地 policy
List<BlockStateOracle> active = starbeam.blockStateOracles();
boolean takeover = starbeam.isTakeoverMode();
```

- 注册后由 oracle 接管分类：事件批次、`notifyBlockChanged(s)`、`/starbeam set`、baseline 与 resync 扫描都会调用 `classify`。注册或注销改变生效集合后，下一主线程 tick 重扫所有已加载区域。
- 主线程调用，必须快、不阻塞。返回 `null` 或抛异常时记录并降级到下一个 oracle 或本地策略；统计 `calls/deferred/errors/oracleMs` 限流记录。
- 结果只用于分类。与星图当前状态相同则不更新引擎，适合“内部装潢不跟踪”；不同则只提交该坐标迁移。
- 接管期间 policy 为 `<local>+takeover`，`sbm-load` 与 `archiveload` 禁用；`save`、`sbm-verify`、`archivecheck` 正常。旧归档不会在接管期间被误用。
- 多区域部署时，oracle 是插件级，按 `world + x/y/z` 自行判断区域或岛屿；oracle 变化会重扫所有已加载区域。
- 管理验收：`/starbeam oracle demo on|off|clear|status|stats`；`/starbeam notify` 可把已改坐标送入事件同步做诊断。

### 集成边界

- 区域是轴对齐世界坐标盒；跨区域边界的连通空间不会合并到同一群。把一座建筑放进同一区域，或调大、合并区域。
- Starbeam 不产生或修改世界方块；`/starbeam set`、`break`、`build` 是管理员测试工具。
- BentoBox 生命周期：`CREATED` 建绑定并按需加载；`RESETTED` 与 `RANGE_CHANGE` 重建并校验；`DELETED` 与 `UNREGISTERED` 保存、卸载、移除；`deleted=true` 的旧记录跳过。
- CoreProtect 桥只把异步 pre-log 事件当作坐标触发，下一 tick 读取真实世界；取消与顺序问题由幂等同步消化。
- 外部直接改世界：先改世界，再调用 `notifyBlockChanged(s)`；区域 UNLOADED 时，加载时的世界扫描会补齐。
- `starbeam-core`、`starbeam-seal`、`starbeam-reference` 是早期契约与参考实现；当前引擎、桥与宿主分别位于 `starbeam-engine`、`starbeam-bridge`、`starbeam-paper`、`starbeam-standalone`。

### 模块、构建与测试

仓库共 7 个 Maven 模块：`starbeam-core`、`starbeam-seal`、`starbeam-reference`、`starbeam-engine`、`starbeam-bridge`、`starbeam-standalone`、`starbeam-paper`。

```powershell
mvn -o test                          # 172 tests：core 9 + reference 12 + engine 107 + bridge 20 + standalone 20 + paper 4
mvn -o -q clean package              # clean build；产物在 starbeam-paper/target 与 starbeam-standalone/target
```

- 测试全部通过，surefire 0 failures、0 errors。standalone smoke 38/38；17 几何与 R512 由最终引擎重跑。
- 最终构建：Paper 插件 [dist/Starbeam-1.1.jar](dist/Starbeam-1.1.jar) 395,288 B，SHA256 `F910CD9EA8AD80F20DCD57CA6A4016E6BCE6383ABF1C9F6CDD76A8173C33DEF4`；standalone [dist/Starbeam-1.1-standalone.jar](dist/Starbeam-1.1-standalone.jar) 381,733 B，SHA256 `C85D464C5EEBAF8449BE631A9711D4A0642B6304D445EDB744264A9C5E909747`。各自 `target/` 与 `dist/` 同源；构建时间戳可能造成 hash 不同。
- 依赖：Java 17 编译；Paper 1.20.1 API；可选 BentoBox 2.4.0 与 CoreProtect 25.0，编译期 `provided`，不 shade。Maven 从 PaperMC、CodeMC、PlayPro 仓库解析依赖；仓库不包含第三方 jar，首次构建需联网下载依赖，之后可用 `mvn -o`。
- 本地测试服：Paper 1.20.1-196 与 Java 17，启动示例 `java -Xms1G -Xmx2G -jar paper-1.20.1-196.jar nogui`，工作目录为服务器目录。RCON 工具 `tools/rcon.py` 从环境变量 `STARBEAM_RCON_HOST`、`STARBEAM_RCON_PORT`、`STARBEAM_RCON_PASSWORD` 读取凭据。

### 基准与验证

```powershell
# 引擎 200³ 壳基准（独立 JVM）
java -Xmx2G -cp 'starbeam-engine/target/classes;starbeam-core/target/classes' dev.starbeam.engine.bench.EngineBench 200 3
# 19 形状 + 并群逐格基准
java -Xmx3G -cp 'starbeam-engine/target/classes;starbeam-core/target/classes' dev.starbeam.engine.bench.ShapeBench benchmarks/shape-bench.csv
# 无服务端宿主
java -jar dist\Starbeam-1.1-standalone.jar smoke
java -jar dist\Starbeam-1.1-standalone.jar geometries
java -jar dist\Starbeam-1.1-standalone.jar extreme
```

- 最新速查：[ROUND2_PERF_SUMMARY.md](../benchmark-suite/results/v1.1/ROUND2_PERF_SUMMARY.md)；完整报告：[ROUND2_BENCH.md](../benchmark-suite/results/v1.1/ROUND2_BENCH.md)；场景：[SCENARIOS.md](../benchmark-suite/results/v1.1/SCENARIOS.md)；边界：[DEGRADATION.md](../benchmark-suite/results/v1.1/DEGRADATION.md)。
- 第一轮引擎数据保留在 [PERF.md](../benchmark-suite/results/v1.1/PERF.md)；其摆放与第二轮不同，两者绝对数不可直接相减。第二轮官方摆放为 `Geometry.java` 口径，`shell200` 使用 208³ 域、2,197 页。几何探针见 [PAGE_TOPOLOGY.md](../benchmark-suite/results/v1.1/PAGE_TOPOLOGY.md)。
- 第二轮全量：247.9 s，21,066 行性能记录，517,100 个逐块步骤，3,753 个 checkpoint；`verify()` 833 次全部通过，引擎 oracle 138 次全部一致，独立 oracle 3,746 次全部一致，0 failure。
- Paper 实机：第一轮 smoke 见 [live-smoke/REPORT.md](../benchmark-suite/results/v1.1/live-smoke/REPORT.md)；第二轮高负载压测见 [stress-live/REPORT.md](../benchmark-suite/results/v1.1/stress-live/REPORT.md)，最终数字以该报告为准。
- 模组最小上限矩阵见 [kernel-mincap-all/REPORT.md](../benchmark-suite/results/kernel-mincap-all/REPORT.md)。模组整房首扫与 Starbeam 单次编辑不是同一段程序，只作量级对照。

### 文档与维护入口

| 想了解 | 读这里 |
|---|---|
| 当前版本速查、完整基准与边界 | [ROUND2_PERF_SUMMARY.md](../benchmark-suite/results/v1.1/ROUND2_PERF_SUMMARY.md)、[ROUND2_BENCH.md](../benchmark-suite/results/v1.1/ROUND2_BENCH.md)、[SCENARIOS.md](../benchmark-suite/results/v1.1/SCENARIOS.md)、[DEGRADATION.md](../benchmark-suite/results/v1.1/DEGRADATION.md) |
| 当前架构与决策 | [docs/10-v1.1-architecture.md](docs/10-v1.1-architecture.md)、[ADR-010](docs/adr/ADR-010-tree-free-flood-v1.1.md) |
| 第二轮算法：两级归属、块图洪水、快否定、A+ 增量更新 | [docs/12-round2-algorithms.md](docs/12-round2-algorithms.md) |
| 为什么快与成本边界 | [docs/starbeam-performance-origins.md](docs/starbeam-performance-origins.md) |
| 迁移、兼容与未覆盖项 | [docs/11-v1.1-migration-and-plan.md](docs/11-v1.1-migration-and-plan.md) |
| 实现记录、不变量、维护与发版 | [IMPLEMENTATION.md](IMPLEMENTATION.md)、[MAINTAINING.md](MAINTAINING.md) |
| 版本变更与升级提示 | [CHANGELOG.md](CHANGELOG.md) |
| 模组源码审计 | [docs/space-mod-algorithm-audit.md](docs/space-mod-algorithm-audit.md) |
| 1.0 时期历史记录 | [SHAPE_BENCH.md](SHAPE_BENCH.md)、[GLASS_HOUSE_AUDIT.md](GLASS_HOUSE_AUDIT.md)、[benchmarks/](benchmarks/README.md) |
| 贡献、安全、第三方许可 | [CONTRIBUTING.md](CONTRIBUTING.md)、[SECURITY.md](SECURITY.md)、[THIRD_PARTY_NOTICES.md](THIRD_PARTY_NOTICES.md) |
| 产品首页 | [README.md](README.md) |

修改 `SealEngine`、`PageBlocks`、`AIndex` 或 `PageTopology` 前，先读 [MAINTAINING.md](MAINTAINING.md) 的不变量与模块地图，并用 `verify()`、`oraclePartition()`、独立 oracle 与最终基准守住正确性与性能。功能改动按“配置与策略身份 → 区域与加载 → 事件与合并 → 归档 → 命令与 API → 三语 → 文档与 CHANGELOG”落地。
