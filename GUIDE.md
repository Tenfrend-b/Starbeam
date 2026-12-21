# Starbeam 星芒气密引擎 · 使用指南

**版本 1.1**（2026-12-21；1.0 于 2026-12-20 发布）。1.1 是**无树**版本：小群（16³ 页）分量图 + 群内多源洪水；A/群/SEALED 语义不变，API 移除 root/anchor，群存档升级为 v2（不兼容 1.0 v1）。设计见 [docs/10](docs/10-v1.1-architecture.md)、决策见 [ADR-010](docs/adr/ADR-010-tree-free-flood-v1.1.md)。  
**一句话记住它**：Starbeam 用“星图 + 空气群”实时回答——**这个位置的空气是否被完全封闭**；它按世界坐标区域管理独立星图，支持空岛按岛分图、自定义 Barrier 列表、外部插件接管分类、群可视化与逐次性能追踪。

> 本指南按 **玩家 → 管理员 → 开发者** 的阅读顺序组织：  
> - 玩家：§1（你只需要知道怎么理解答案）  
> - 管理员：§2–§4（安装、配置、命令、可视化、审计、性能、排障）  
> - 开发者：§5–§7（公共 API、内部架构、构建与维护入口）  
> 想直接查命令：§4；想写插件：§5；想改引擎：§6 与 [MAINTAINING.md](MAINTAINING.md)。

---

## 1. 玩家：你只需要知道三件事

### 1.1 答案怎么读

Starbeam 对“某个位置的空气是否气密”返回四种状态：

| 状态 | 含义 | 玩家/插件该怎么处理 |
|---|---|---|
| **SEALED** | 该位置在已确认的密闭空气群（A 群）内，且答案是最新 revision | 安全、气密 |
| **OPEN** | 不气密（有开口、不在群内、或目标不是可通行方块） | 漏气 |
| **PENDING** | 数据尚未就绪/正在同步，**不是安全答案** | 等一会儿或按不安全处理 |
| **UNAVAILABLE** | 不在任何星图范围、世界不匹配，或引擎暂不可用 | 不当作安全 |

> 只有 **SEALED** 代表气密。`PENDING` 永远不要当成安全（例如气闸门禁应保持关闭/等待）。

### 1.2 “气密”是怎么定义的

- 每个方块只有两种身份：**PASSABLE（可通行）** 或 **BARRIER（屏障）**。哪些材料算哪种，由服务器配置决定（默认：空气可通行，其他都是屏障；也可以配置成“只有 GLASS 是屏障”等）。
- **A 格（密闭空气）**：PASSABLE 方块，并且沿 **±X、±Y、±Z 六个方向**看，每条射线上都存在 BARRIER（星封）。
- **群**：相邻（6 邻域）A 格组成的集合。群内每个 A 格都是星封的 → **SEALED**；存在边界/可见开口的 A 格 → 群为 **OPEN**。
- 它是“方块坐标上的气密判定”，不是实体碰撞，也不是把整栋建筑当刚体；它不依赖 chunk 是否加载，世界变化由事件/扫描同步进星图。
- 因此：**有洞的玻璃房**里可能一部分位置仍是 A、甚至有一个 OPEN 群；判断“房间是否气密”请看群状态与游戏内白点（§3.3）。`SEALED` 只由当前实际屏障决定，不会因为“看起来盖住了”而误判。

### 1.3 你会遇到的服务器差异

- 管理员可能把服务器设为 **barrier-list 模式**：例如当前 Jupiter 只把 **整块无色玻璃 `minecraft:glass`** 当 BARRIER；玻璃板、染色玻璃、石头、泥土、木头等都视为 PASSABLE。此时“用玻璃做外壳”才气密。
- 管理员可能启用**接管模式**：由另一个玩法插件决定哪些方块算外壳/内饰；内饰替换不会改变气密群。
- 服务器有多个岛时，每个岛有自己的独立星图；你所在的位置落在哪个岛的区域，就查哪个星图（不在任何区域 → `UNAVAILABLE/OUT_OF_DOMAIN`）。

---

## 2. 管理员：安装与配置

### 2.1 环境与安装

- Paper **1.20.1**（Java 17）；可选 BentoBox（BSkyBlock）自动按岛绑定、CoreProtect CE 作为补充事件源。
- 把最新插件 jar 放入服务器 `plugins/`（**删掉旧的 Starbeam-*.jar，避免双载**），启动一次生成 `plugins/Starbeam/config.yml` 与 `plugins/Starbeam/lang/`。下载 [dist/Starbeam-1.1.jar](dist/Starbeam-1.1.jar)（379,063 B；SHA256 `846359a1c0918cf4ee2d899b99d0c861f2890c0c4e469670031b53860449b929`；`dist/Starbeam-1.0.jar` 保留为历史 1.0）。
- **从 1.0 升级**：`.sbm` v2 星图归档可继续加载并由 1.1 重建群/页拓扑；**1.0 的群存档 v1（`#STARBEAM-GROUP-ARCHIVE v1`）不被 1.1 加载**（明确拒绝）。升级前备份 `starmap/` 与 `group-archive/`；需要保留 v1 的 B 类型时先离线迁移或从 `.sbm`/世界重建（见 [docs/11](docs/11-v1.1-migration-and-plan.md) §4）。`groups`/`at`/API 不再提供 root/anchor。
- 兼容旧单域部署；空岛服务器推荐 `regions.mode: islands`（每个存活岛一张独立星图）。
- 语言：`STARBEAM_LANG` 环境变量 > `-Dstarbeam.lang` > config `language`（`zh-CN` / `zh-TW` / `en`，默认 `zh-CN`）；详见 §3.4。

### 2.2 先理解“星图 / 区域”模型（所有配置都围绕它）

- **星图**：一张二值方块地图（PASSABLE/BARRIER），最大 1024×1024×1024，X/Y/Z 可独立缩小到 16 的倍数（16–1024，16 格页粒度）。星图常驻内存，承载 A 集、群、查询缓存；1.1 另按需维护 16³ 页的局部分量拓扑（`SINGLE`/`MULTI`/`COMPLEX`，`UNBUILT` 懒重建），不存边表、无树。
- **区域（Region）**：世界里的轴对齐坐标盒 `[origin, origin+size)`，绑定一张独立星图。一个区域 = 独立 map/engine/worker/.sbm/群存档；区域之间**群互不相通、互不影响**。
- **路由只看世界坐标**：方块变化落在哪个区域，就只提交给那个区域的星图。`owner`（岛主 UUID）、`islandId` 只是绑定元数据，用于自动发现、查询、预加载/卸载策略；**算法不关心是谁改的**。
- 当前 Starbeam 管理 `domain.world` 指定的世界（Jupiter 是 `bskyblock_world`）；其他世界（如 AcidIsland）不建绑定。
- BentoBox 绑定：`regions.mode: islands|multi` 时自动为每个**存活**岛建绑定；`deleted=true` 的历史记录跳过。`multi`/`islands` 也可叠加 `regions.list` 显式区域（显式优先，见 §2.3）。

### 2.3 配置参考（按功能分组）

#### A. 通用

| 键 | 默认 | 说明 |
|---|---|---|
| `language` | `zh-CN` | 提示语言：`zh-CN`、`zh-TW`、`en`；环境变量 `STARBEAM_LANG` 优先 |
| `domain.world` | `bskyblock_world` | 管理的世界名 |
| `runtime.queue-capacity` | `1024` | 每区域 worker 有界队列；满时 fence/resync（查询 PENDING） |
| `runtime.coalesce-window-ms` | `250` | 1.1 事件桥合并软窗口（ms）：区域 worker 非 quiescent（积压/重建）时 pending 位置保留、同坐标合并；超时仅记一次告警/`slowEpisodes`，**不丢位置、不强制陈旧 diff**；0 关闭告警/指标。延后 flush 走 `FlushPolicy`：≥1 tick 退避 1→2→5→10 tick（不会同 tick 递归） |

#### B. 旧单星图模式（`regions.mode: single` 时生效；也作为显式区域默认值）

| 键 | 默认 | 说明 |
|---|---|---|
| `domain.origin-x/y/z` | `-512/-64/288` | 本地 (0,0,0) 的世界坐标 |
| `domain.auto-origin-from-island` | `true` | 单域模式下用 BentoBox 岛中心推导原点：`(centerX-512, -64, centerZ-512)` |
| `domain.size-x/y/z` | `1024/1024/1024` | 单域星图三轴尺寸（16–1024，按 16 向上取整） |
| `scan.center-x/y/z` | `0/80/800` | 初始扫描中心（world 坐标） |
| `scan.radius` | `96` | 初始扫描 X/Z 半径；框外按开放真空处理 |
| `scan.min-y` / `scan.max-y` | `32/192` | 初始扫描 Y 范围 |
| `test.center-x/y/z` | `300/160/800` | `/starbeam build`、`selftest` 使用的测试区（需落在某个已加载区域内，且基线 A=0） |

#### C. 多星图 / 按岛区域（空岛服务器核心）

| 键 | 默认 | 说明 |
|---|---|---|
| `regions.mode` | `single` | `single` 旧单星图；`islands` 每个存活 BentoBox 岛独立星图；`multi` 显式区域 + 岛 |
| `regions.size-x/y/z` | `256/256/256` | 岛图默认三轴尺寸（16 的倍数，16–1024，可独立缩小） |
| `regions.auto-size` | `true` | 保护范围大于默认尺寸时，按 `pageRound(2*(protectionRange+margin+1))` 扩充 X/Z（上限 1024）；只保证**完整囊括保护范围** |
| `regions.margin` | `16` | auto-size 额外留边 |
| `regions.preload` | `false` | `true` 启动加载全部绑定；`false` 按需加载 |
| `regions.preload-owners` | `[]` | owner UUID 列表：`preload:false` 时仍在启动时加载这些岛主的星图（如测试岛/活跃岛） |
| `regions.list` | `[]` | 显式区域：`id / world / origin-x/y/z / size-x/y/z / owner / island`；显式优先于自动岛绑定 |

**区域几何规则（重要）：**

- 岛图以岛中心为水平中心；`origin = center - size/2`；Y 下界 `centerY - sizeY/2`。
- 岛图必须完整包含 BentoBox **保护范围** `center ± protectionRange`（X/Z 四角与中心、Y 中心）；`auto-size` 的 X/Z 下限 = `pageRound(2*(protectionRange+margin+1))`。
- 地图**不要求覆盖整个岛 range**（`range` 用于岛间距/可用建造范围）；管理员可按需要把 `size-x/z` 调大（Jupiter 用 192 覆盖岛中心 ±96；保护范围 ±50）。
- **布局校验（成品约束）**：启动、以及 BentoBox `CREATED/RESETTED/RANGE_CHANGE` 后，校验 ① 每个岛图包含保护范围 ② 所有区域（岛+显式）3D 盒两两不重叠。违反时打印 `Starbeam FATAL: INVALID ISLAND / STAR-MAP REGION CONFIGURATION -- SERVER WILL SHUT DOWN...` 并**关闭服务器**；原因/所需尺寸/修复建议都在日志里。不会带着重叠或漏保护范围的星图运行。
- 修复：增大 `regions.size-x/z` 或设 `auto-size:true`；或增大 BentoBox 岛间距（`distance-between-islands`/range）；或减小保护范围/margin；或删掉重叠的显式区域。
- **大图与启动成本**：baseline 扫描在主线程同步执行。Jupiter 实测冷启动：800×256×800（164M 块）曾触发 Paper Watchdog；320×256×320 冷扫 14.6s 出现 early-warning；**192×256×192 冷扫 8.5–10.7s，通常无告警，偶尔超过 10s 会打一次 early-warning thread dump（会话存活）**。生产建议默认 ≤256，或用 `preload-owners` 控制启动负载。

#### D. 策略：谁算 PASSABLE / BARRIER

| 键 | 默认 | 说明 |
|---|---|---|
| `policy.mode` | `passable-list` | `passable-list`：空气 + `extra-passable` 为 PASSABLE，其余 BARRIER；`barrier-list`：**仅** `barrier-list` 内材料为 BARRIER，其余全部 PASSABLE |
| `policy.extra-passable` | `[]` | 仅 `passable-list` 生效的额外可通行材料 |
| `policy.barrier-list` | `[]` | 仅 `barrier-list` 生效的**完整** BARRIER 材料表；空列表 = 全图 PASSABLE；例：`[GLASS]`（仅整块无色玻璃；不含 `GLASS_PANE`/染色玻璃） |

- 策略/列表属于归档身份：修改后旧 `.sbm` 会因 `PolicyMismatchException` 被拒绝、回退世界扫描；旧群存档 policy 不匹配也会被拒绝。
- `barrier-list` 示例：`[STONE, COBBLESTONE, GLASS, IRON_BLOCK, OBSIDIAN]` 表示仅这些是屏障；其他（包括空气、木头、未列出的固体）全部可通行。

#### E. 归档、调试、性能追踪

| 键 | 默认 | 说明 |
|---|---|---|
| `archive.enabled` | `true` | 群存档开关 |
| `archive.directory` | `group-archive` | 群存档目录；区域模式追加 `/regions/<id>` |
| `archive.sbm-file` | `starmap/domain.sbm` | `.sbm` 路径；区域模式为 `starmap/regions/<id>/domain.sbm` |
| `archive.sbm-deflate` | `true` | `.sbm` 页帧优先压缩（小则用） |
| `archive.sbm-warm-load` | `false` | `true` 时加载优先校验 `.sbm` 并恢复；失败/策略/尺寸/世界不符自动回退世界扫描 |
| `debug.auto-audit` | `true` | 每次批次后做 1.1 群/成员/页拓扑/标签不变量校验（`verify()`；不再有树） |
| `debug.log-batches` | `true` | 每次事件批次输出 `Queued event batch...`；生产可关（也是 sync 开销的一部分） |
| `diagnostics.track-player` | `""` | 逐次性能追踪目标玩家；空=关闭 |
| `diagnostics.track-log-every` | `25` | 每 N 个样本输出滚动摘要 |
| `diagnostics.track-slow-sync-ms` | `5.0` | 主线程 sync 超过则告警 |
| `diagnostics.track-slow-engine-ms` | `25.0` | worker engine 超过则告警 |

### 2.4 作者测试服参考配置（v1.0 现场 + 1.1 coalesce；可作为按岛 + GLASS-only + 测试岛预加载的模板）

文件：`plugins/Starbeam/config.yml`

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
    - 4768a2f3-9a9f-35e5-bff7-ba911d88f931   # Tenfrend_b
  list: []
runtime:
  coalesce-window-ms: 250   # 1.1 新增；软窗口/诊断，不丢 pending
policy:
  mode: barrier-list
  barrier-list: [GLASS]
diagnostics:
  track-player: Tenfrend_b
```

现场含义：

- `bskyblock_world` 里存活的 BentoBox 岛只有 Tenfrend_b 的岛（`BSkyBlock80c...`）；已删除历史记录 `BSkyBlock3a45...` 被跳过；AcidIsland 世界不归 Starbeam 管。
- 该岛星图区域 `[-96..95, -48..207, 704..895]`（192×256×192，中心 `(0,80,800)`，覆盖保护范围 ±50）；启动后为 LOADED。若以后有更多存活岛，各自会建绑定（默认按需加载）。
- 只有 `minecraft:glass` 算 BARRIER（玻璃板/染色玻璃/其他方块全部 PASSABLE）。
- 测试完成的玻璃房状态在该配置下为 `A=2243, groups=3`（存档已保存）；勿在玻璃房所在区域随意运行 `selftest`（见 §4.4）。

### 2.5 启动、加载、归档与关闭流程

1. 启动：`plugins/Starbeam/config.yml` + `lang/` 读取 → `Starbeam ready`（日志可见 `mode=islands regions=N loaded=M`）。`preload:true` 加载全部绑定；`preload-owners` 加载指定 owner；其余保持 UNLOADED，直到命令/API/外部逻辑加载。
2. 首次加载某区域：无可用 `.sbm`（或 warm-load 关闭/不匹配）→ **世界扫描**（`Baseline ready: scannedBlocks=… barrierCells=…`）；有合格 `.sbm` → 快速恢复。然后 `SealEngine.rebuildIndexFromMap` 重建群；1.1 的页拓扑按需懒重建（`COMPLEX` 不保留标签/格列表），无树/根。
3. 运行中：
   - Bukkit 方块事件 → 下一 tick 批量同步（读当前世界 → 与 map 比较 → 只提交 diff）；
   - 命令/测试编辑（`set/break/build`）→ 直接 `applyWorldEdits` 并等待结果；
   - 插件外部改世界 → `StarbeamAPI.notifyBlockChanged(s)`（见 §5）。
4. 关闭：`stop` → 每个已加载区域保存 `.sbm` + 群存档 → 关闭 worker → 释放；最终日志 `Stopping server/Closing Server`。**不要用强杀进程代替正常 stop**（会丢最新内存状态；有 `.sbm` 旧档时下次仍可从世界扫描恢复）。
5. 手动存档/恢复：
   - `/starbeam save [regionId]` / `archivecheck` / `archiveload`（群存档 **v2**：`#STARBEAM-GROUP-ARCHIVE v2`，A 成员 + 页拓扑 + `EDGE` + 可选 B 段）；
   - `/starbeam sbm-save [regionId]` / `sbm-verify` / `sbm-load` / `sbm-info`（星图归档 `.sbm` v2，格式不变）；
   - 区域模式路径：`plugins/Starbeam/starmap/regions/<id>/domain.sbm`、`plugins/Starbeam/group-archive/regions/<id>/latest.tsv`（另有 `groups-rev*.tsv`、`.prev` 备份）。
   - 恢复整个服务器：备份/还原 `plugins/Starbeam/starmap/regions` 与 `group-archive/regions`，保持 config 的 size/policy/origin 一致，再启动；`.sbm` 校验失败会自动回退世界扫描。**1.0 的群存档 v1 不能由 1.1 加载**（日志/命令会报错）：删除或改名旧的 `latest.tsv`，让 1.1 从 `.sbm`/世界重建群与页拓扑；详见 [docs/11](docs/11-v1.1-migration-and-plan.md) §4。

---

## 3. 管理员：常用操作与验证

### 3.1 第一轮验收清单

1. `/starbeam regions`：看到绑定与 LOADED/UNLOADED、边界尺寸、A/groups/rev。
2. `/starbeam at <x> <y> <z>`：查询一个点是否为 A/SEALED、所属群 id/大小、`firstCell`（不透明代表格，1.1 取代 root/anchor）、六向命中掩码。
3. `/starbeam api`：API 服务正常、regions/groups 数；`/starbeam api <x y z>` 查具体点。
4. `/starbeam auditdeep`：当前活动区域 verify + BFS oracle 对拍。
5. `/starbeam sbm-save` / `sbm-verify`；`/starbeam save` / `archivecheck`：归档可保存且校验通过。
6. 用 `/starbeam glass`（§3.3）审计玻璃房；用 `/starbeam viz`（§3.3）让管理员肉眼确认群内白点。

### 3.2 策略与“同类替换零开销”

- **PASSABLE→PASSABLE**（如空气→楼梯/末地烛、或内饰替换）与 **BARRIER→BARRIER**（同类外壳材料替换）：Starbeam 读世界当前分类并与星图比较，相同则不提交 runtime、不改群/revision；`status` 的 `sync:` 段计入 `sameClassIgnored`。
- 命令/测试编辑（`applyWorldEdits`）同样按“旧状态 vs 新分类”决定是否提交；接管模式下由 oracle 决定新分类。
- Jupiter 实测：26 次内饰替换（BIRCH_STAIRS×19、END_ROD×7）→ `engine=0`、不产生批次、sync 0.03–0.10 ms；玻璃房 2,116 次放置中其余 2,090 次玻璃放置产生迁移。详细数据见 [GLASS_HOUSE_AUDIT.md](GLASS_HOUSE_AUDIT.md)。

### 3.3 群可视化与玻璃房内部审计

**`/starbeam viz` — 白点看 A 群（管理员玩家必须在线）**

```text
/starbeam viz [radius] [seconds] [ghost]     # 默认 radius=24, seconds=30；建议 /starbeam viz 32 30
/starbeam viz stop
```

- 对每个在线且有 `starbeam.admin` 权限的管理员，收集其半径内、所有已加载区域的 **A 格**；**每 3 秒（60 tick）**在**方块中心 `(x+0.5, y+0.5, z+0.5)`** 生成 **1 个白色稳定 `END_ROD`** 粒子（`count=1, offset=0, speed=0`，与 AirRide 玻璃回弹的 `SlopeService$ParticleBatch` 同款；替代会飘的 `WHITE_ASH`）；只发给该管理员。
- 白点 = 群内 A 空气；**空气格没有白点 = 没有被划入 A**。
- `ghost`：额外在“物理封闭内部但非 A”的幽灵空气位置显示红色 `REDSTONE` 尘；只在真实幽灵空气处出现（本次玻璃房审计为 0，所以没有红点）。注意：OPEN 群的 A（星封线视线闭合但通外部）仍显示白点；用 `/starbeam groups` / `/starbeam at` 看它是 OPEN 还是 SEALED。
- 默认 24 格/30 秒；最大半径 32、最长 120 秒；单管理员最多 20,000 格；管理员会收到 A 样本坐标与总数提示。可视化是纯客户端粒子，不修改世界/星图。

**`/starbeam glass` — 独立 flood fill 审计**

```text
/starbeam glass [radius]                       # 以当前活动区域中心（通常岛中心）为圆心，默认 48
/starbeam glass <x> <y> <z> [radius]
```

它不依赖星图星封定义：取玻璃包围盒、外扩 3 格，从边界对 PASSABLE 格做 6 邻域 flood fill（当前策略下仅 GLASS 为屏障），到不了的格 = **物理封闭内部**，再逐格与 A 集比较。输出包括：

- `physical interior`（其中 AIR / 其他可通行内饰）、`enclosedA`、`enclosedGhostAir/Other`（幽灵空气）、`A-not-flood-enclosed`（A 但物理通外部，通常 OPEN 群）；
- 各群在玻璃包围盒内的 A 数、样本坐标；`verdict` 行给最终结论。
- 矩形玻璃包围盒内会包含形状外的普通空气（`bbox` 的 nonA 仅作参考），**结论以 flood-enclosed 为准**。
- **Jupiter 玻璃房实测**：玻璃 1,693 块，bbox `[-37..4, 78..91, 773..793]`；物理封闭内部 **2,227 格**（AIR **2,204** + 其他可通行内饰 **23**），**enclosedA=2,227，幽灵空气 0**；`g0 SEALED 2179 + g1 SEALED 48 = 2,227`；另有 16 格 A 属于 `g2 OPEN`（`x=-18,y=87..90,z=780..786`，星封但 flood 可通外部，未误标 SEALED）。完整报告见 [GLASS_HOUSE_AUDIT.md](GLASS_HOUSE_AUDIT.md)。

### 3.4 多语言（i18n）

- 语言选择优先级：**环境变量 `STARBEAM_LANG`** > JVM 参数 `-Dstarbeam.lang` > config `language`；默认 `zh-CN`。可写 `zh-CN`/`zh_CN`/`zh-Hans`、`zh-TW`/`zh_TW`/`zh-Hant`、`en`/`en-US`。
- 内置三份预设：`zh-CN`（简体）、`zh-TW`（繁體）、`en`（English）；首次启动复制到 `plugins/Starbeam/lang/{zh-CN,zh-TW,en}.yml`，可直接编辑覆盖（改后重启；缺失键回退英文→键名）。
- 已本地化范围：命令帮助/用法/回复/错误、区域生命周期与致命布局提示、可视化与性能命令提示、启动 ready/fatal 日志；底层调试/基准/`selftest`/`audit`/`perf report`/`glass` 审计行等技术输出保持英文技术字段。
- 用法示例：`STARBEAM_LANG=en` 启动（环境变量覆盖 config）；或把 config `language` 设为 `zh-TW`；或 `-Dstarbeam.lang=zh-TW`。日志会打印 `Language=… (keys=…)`。
- 新增语言：复制 `en.yml` 到 `plugins/Starbeam/lang/<code>.yml` 并翻译；`Messages.normalize` 需要加该代码映射（见 §6.3 与 [MAINTAINING.md](MAINTAINING.md) §3.8）。

### 3.5 逐次性能追踪（诊断）

```yaml
diagnostics:
  track-player: Tenfrend_b      # 空=关闭
  track-log-every: 25
  track-slow-sync-ms: 5.0
  track-slow-engine-ms: 25.0
```

- 对目标玩家的每次 **BlockPlaceEvent / BlockBreakEvent** 记录：`op=PLACE/BREAK`、坐标、材质、`sync_ms`（主线程分类+比较+提交，含追踪/日志开销；按同批 tracked 数均摊）、`engine_ms`（worker `BatchResult.nanos`，按本批真实 toggles 的 tracked 放置/拆除均摊；同类替换为 0）、`batchToggles`、`A`、`groups`、`fallback`、批次类型；1.1 的 `BatchResult` 还提供 `splits/merges/floodRuns/floodVisitedCells/floodVisitedPages/floodBulkComponents/floodBulkPages/floodComplexPages/pagesRebuilt/bDirtyGroups/fallbackFloods` 等（`EngineBench`/日志中可见，供定位分裂/洪水成本）。
- 命令：`/starbeam perf report`（滚动 p50/p90/p95/p99/max、avg、slow 计数、最慢 8 条）、`csv`（写 `plugins/Starbeam/perf/placements-<player>.csv`，含 `op` 列）、`reset`、`on|off`、`track <player>`。每 25 条日志输出摘要；慢点/fallback 输出 `PlacementPerf SLOW/OUTLIER`；关服输出最终摘要+CSV。1.1 的 `/starbeam runtime` 额外显示 coalesce 统计，`/starbeam status` 的 last batch 显示 1.1 指标。
- **Jupiter 玻璃房实测摘要（1.0 历史）**（2,116 次放置；旧运行逐次仅放置，拆除来自 2,474 批次统计；1.1 的实机验证见下方与 [live-smoke/REPORT.md](../benchmark-suite/results/v1.1/live-smoke/REPORT.md)）：

| 指标 | p50 | p95 | p99 | max | 说明 |
|---|---:|---:|---:|---:|---|
| 逐次放置 sync | 0.333 ms | 0.606 | 0.767 | 1.424 ms | 另冷启动 #7 10.063 ms |
| 逐次放置 engine | 0.067 ms | 0.306 | 0.607 | 1.920 ms | 另冷启动 #7 5.651 ms |
| 所有迁移批次 engine（2,473，含拆除） | 0.085 ms | 0.372 | 0.766 | 5.682 ms | 仅首个冷批次 >5ms；>10ms 0 批 |

- 结论：1.0 历史数据 **无显著退化**；`sameClass=26`（engine=0）；A>2000 时 engine p95 0.767ms（其他 0.20–0.38ms）；小群（4–17）阶段 p50 0.13–0.24ms（主群 0.059ms）；sync 包含追踪+逐批日志，生产评估先关 `debug.log-batches`/tracking 做 A/B；冷启动可加 warmup。完整分析见 [GLASS_HOUSE_AUDIT.md](GLASS_HOUSE_AUDIT.md) §2。
- **1.1 实机 smoke（[REPORT.md](../benchmark-suite/results/v1.1/live-smoke/REPORT.md)，Paper 1.20.1）**：最终 jar（13:40:34，`dist/Starbeam-1.1.jar`）`selftest` PASS 8/8（含 S1 open/cleanup）、`auditdeep` OK/MATCH；`runtime pause`+`notify`：`deferredTicks` 5→14→22→36（backoff）、无 watchdog/递归、resume 后 pending=0/`coalescedSubmits=1`/A=24 OPEN→补回 27 SEALED/auditdeep MATCH；`box10` DONE。较早 13:06 jar 的 SBBench：**shell200 在 2 GB heap 下成功**（1.0 超时 UNAVAILABLE；baseline wait 22.9 s、整几何 66 s wall、clear 批 ≈38.8 s、工作集约 1.88 GB）；shell128 baseline total 5002 vs 9089 ms（−45%）、shell64 689 vs 848 ms（−19%）；小形状与 1.0 持平；archive v2 save/check/load + SBM save/verify PASS。**未验证**：shell200 未在最终 jar 重跑、archive 冷重启未测、live 无 v1 档可测拒绝、`archiveload` 为进程内；1.0 玻璃房/按岛/接管/多语言流程未在最终 1.1 jar 全量复跑。

### 3.6 接管模式（BlockStateOracle）——给外部玩法插件用

- 注册 oracle 后，Starbeam **不再用本地 `policy`** 判断 PASSABLE/BARRIER；每次分类（事件批次、`notifyBlockChanged(s)`、`/starbeam set`、baseline/resync 世界扫描）都调用：
  `BlockClassification classify(World world, int x, int y, int z, Material material)`。
- 返回 `BARRIER` / `PASSABLE`（或 `null` 交给下一个 oracle/本地策略）；与当前 map 比较：相同→零引擎更新；不同→只提交迁移。
- 适用场景：外壳建造 vs 内装——只有外壳坐标返回 BARRIER，内饰坐标一律 PASSABLE（即使材质是石头/木头），内饰操作被完全拦截。
- 注册/注销：`StarbeamAPI.registerBlockStateOracle(oracle[, priority])` / `unregisterBlockStateOracle`；高 priority 先询问；oracle 集合变化后下一主线程 tick 重扫所有已加载区域；未加载区域加载时按 oracle 扫描。
- 线程/契约：oracle 在主线程被调用（含 baseline 全扫），必须**快、不阻塞、不 IO**；异常/返回 null 会限流记录并降级；统计见 `status`/`/starbeam oracle stats`。
- 归档：接管态 policy=`…+takeover`；`sbm-load`/`archiveload` 在接管期间禁用（要求 fresh world scan）；`save/sbm-verify/archivecheck` 正常；注销后重扫回本地策略，旧本地归档重新可用。
- 内置验收：`/starbeam oracle demo on`（仅 STONE=BARRIER、其余 PASSABLE）→ 已加载区域重扫；`oracle demo off` / `clear` 恢复；`/starbeam oracle status|stats` 查看。Jupiter 实测 demo：35,651,584 次 classify、935.8 ms、deferred/errors=0。
- 详细 API 见 §5.4。

### 3.7 命令总表

| 任务 | 命令 | 说明 |
|---|---|---|
| 状态/排障 | `/starbeam status` | 当前活动区域 status（world/origin/domain/epoch/runtime/engine/sync/oracle）+ lastBatch/lastBuild |
| | `/starbeam groups [limit]` | 活动区域群列表（SEALED/OPEN、id、size；1.1 无根/锚） |
| | `/starbeam at <x> <y> <z>` | 查询点：Current/Pending、A/屏障、六向掩码、群 id/大小、`firstCell`（1.1 无根/锚） |
| | `/starbeam audit` / `auditdeep` | verify 不变量；deep 额外 BFS oracle 对拍 |
| | `/starbeam runtime [pause\|resume]` | 查看 worker accepted/applied/队列/状态与 1.1 coalesce 统计（pending/peakPending/flushes/deferred/rejected/retried/...）；暂停/恢复（排障） |
| | `/starbeam api [x y z]` | 验证公共 API 服务；可选查询坐标 |
| | `/starbeam bench [side] [cycles]` | 引擎基准（异步，结果写日志；建议 100/200） |
| | `/starbeam reload` | 重载所有已加载区域 baseline（新 epoch；期间查询 PENDING） |
| 测试/搭结构 | `/starbeam set <x> <y> <z> <material>` / `break <x> <y> <z>` | 通过编辑路径改方块并同步算法（可建测试结构） |
| | `/starbeam build <room5\|room9\|two\|s1\|clear>` | 在测试区（`test.center-*`）搭建/清理演示结构 |
| | `/starbeam selftest` | 8 步自测（建/破/修/双房/门/S1/清理）；要求测试区在已加载区域且基线 A=0 |
| 区域/星图 | `/starbeam regions` / `region list` | 所有绑定：LOADED/UNLOADED、边界尺寸、rev/epoch/A/groups、owner/island |
| | `/starbeam region info <id>` | 单区域边界/状态/owner/island |
| | `/starbeam region load <id>` / `unload <id>` | 加载（warm-load/世界扫描）/ 保存归档并释放内存（查询 PENDING REGION_NOT_LOADED） |
| | `/starbeam region reload <id>` / `loadall` / `unloadall` | 单区重扫 / 批量加载 / 批量卸载 |
| | `/starbeam region create <id> <ox> <oy> <oz> <sx> <sy> <sz> [owner]` / `remove <id>` | 运行时新增/移除显式绑定（create 校验重叠并回滚） |
| 可视化/审计 | `/starbeam viz [radius] [seconds] [ghost]` / `viz stop` | A 格中心白色 `END_ROD`（每 3 秒刷新）；`ghost` 红点=幽灵空气；仅附近管理员可见 |
| | `/starbeam glass [radius]` / `glass <x> <y> <z> [radius]` | 独立 flood fill 审计玻璃房内部 vs A 群 |
| 策略/接管 | `/starbeam oracle [status\|stats\|demo on\|demo off\|clear]` | 接管模式状态/内置验收 oracle/清除 |
| | `/starbeam notify <x> <y> <z>` | 诊断：对已改方块走一次事件同步分类（不依赖 Bukkit 事件） |
| 性能 | `/starbeam perf [report\|status\|csv\|reset\|on\|off\|track <player>]` | 逐次放置/拆除性能追踪/导出/重置 |
| 归档 | `/starbeam save [id]` / `archivecheck [id]` / `archiveload [id]` | 群存档保存/校验/加载（无 id：保存/校验全部已加载；加载当前活动区域） |
| | `/starbeam sbm-save [id]` / `sbm-verify [id]` / `sbm-load [id]` / `sbm-info [id]` | `.sbm` 保存/校验/加载/元数据 |
| 其他 | `/starbeam island` | BentoBox 可用性与当前岛信息（活动区域或扫描中心） |
| | `/starbeam help` | 本地化帮助 |

> 权限：`starbeam.admin`（默认 OP/控制台）。普通玩家不需要命令。`save/archivecheck` 等无 id 时针对所有已加载区域；`archiveload/sbm-load` 无 id 时针对当前活动区域。`selftest` 只适合临时测试区（当前 Jupiter 无显式 test 区域，测试区坐标不在区域里，不适用；用 `glass`/`at`/`viz` 验证现场）。

---

## 4. 管理员：故障排查与 FAQ

| 现象 | 原因与处理 |
|---|---|
| `PENDING(REGION_NOT_LOADED)` | 该坐标所属区域为 UNLOADED；执行 `/starbeam region load <id>` 或让外部逻辑 `loadRegion`。UNLOADED 区域跳过事件，加载时从真实世界重建。 |
| `UNAVAILABLE(OUT_OF_DOMAIN)` | 坐标不在任何绑定区域，或世界不匹配；检查区域 `bounds` 与 `domain.world`。 |
| `PENDING(BASELINE_NOT_READY / RESYNC_REQUIRED / STALE_REVISION / TIMEOUT)` | 加载/重扫/队列同步中或已落后；等待 `status` RUNNING 后重试；`awaitCurrent` 会超时返回 PENDING。不要把 PENDING 当安全。 |
| 启动出现 `Starbeam FATAL...` 后服务器关闭 | 区域布局无效（岛图未覆盖保护范围/区域重叠）。按日志给出的区域与所需尺寸调整 `regions.size-x/z`、`auto-size`、BentoBox 间距/保护范围或显式区域；这是有意 fail-closed。 |
| 启动极慢/出现 Watchdog thread dump | 大区域冷 chunk 扫描在主线程同步执行。减小 `regions.size-x/z`（Jupiter 192 冷扫 ~8.5s 无告警；800/320 曾触发）；或用 `preload-owners` 只载活跃岛、预热 chunk。 |
| `selftest` 全 FAIL 或报无区域 | selftest 以开始时测试区基线 A=0/groups=0 为假设；若测试区已有 A 群（或测试区不在已加载区域）会全失败/不可用。清空测试区并重载/重启，或临时加显式 test 区域；不要把它当引擎故障。 |
| `sbm warm-load rejected ... PolicyMismatchException` | 策略/模式/尺寸/世界/原点与存档不符；这是保护机制，随后自动世界扫描。想复用旧档就恢复原 policy/size/origin；否则无需处理。 |
| 接管模式 `sbm-load`/`archiveload` 被禁用 | 接管期间要求 fresh world scan；用 `region reload`/`unload+load`；注销最后一个 oracle 后恢复本地策略与归档加载。 |
| 改了玻璃/内饰但没变化 | 检查 `policy.mode`/`barrier-list`（例如只有 `GLASS` 是 barrier；`GLASS_PANE`/染色玻璃不算）；检查是否在区域 bounds 内（192 区域为 `x -96..95, z 704..895, y -48..207`）；是否落在显式区域/其他岛图；接管模式下检查 oracle 返回值。 |
| 玻璃房看起来密封但 `OPEN` | 星封判定按六向视线；检查是否有缺口、角落/顶盖、或玻璃板上方等；用 `/starbeam at` 看掩码与 `groups`；用 `/starbeam glass` 看 flood 内部 A 覆盖与 A-not-enclosed。 |
| 内存占用高/岛多 | 默认 `preload:false`，只加载活跃岛；用 `unloadRegion`（先保存归档再释放 map/AIndex/群/worker）；配合外部插件按在线/访问调度；`regions.preload-owners` 只预载指定岛。 |
| 需要看性能是否退化 | `diagnostics.track-player` + `/starbeam perf report`/CSV；注意追踪与 `Queued event batch` 日志会增加 sync；先看 p95/p99/max、慢点坐标、A/groups、批次 toggles；详见 §3.5 与报告。 |

---

## 5. 开发者：公共 API 与集成

### 5.1 架构总览（先看这一张图）

```text
Bukkit/CoreProtect 事件 ──> StarbeamListener + SyncCoalescer（pending 坐标，同坐标合并）/CoreProtectBridge
                                                                  │ 仅对 quiescent 区域读世界并 diff（不对落后 map 做 diff）
                                                                  ▼
                                                        RegionService.syncWorldLocations
                                             读世界材质 → 分类（本地 policy 或 BlockStateOracle）
                                                        → 与 BinaryStarMap 比较 → diff
                                                                  │ 仅 diff
                                                                  ▼
                                       StarbeamRuntime（每区域一个单写者 worker + 有界队列）
                                                                  ▼
                         SealEngine.applyChanges →
                           ① A−：成员 swap-remove → 页拓扑按需重建 → 群内多源洪水（种子 UF/早停/分桶重标）
                           ② A+：新格连通块 + 邻接旧群并查集合并（只标脏页，不重建拓扑）
                           ③ B 缓存失效（bDirtyGroups）；完整 B/页拓扑不在关键路径 eager 计算
                                                                  │ 原子发布新 revision/epoch
                                                                  ▼
                                       StarbeamAPI.query / awaitCurrent（freshness gate + 惰性精确 isOpen）
```

- 引擎模块 `starbeam-engine` 不依赖 Paper：`BinaryStarMap`、`AIndex`、`PageTopology`、`SealEngine`、archive、runtime、bench。
- 插件模块 `starbeam-paper` 负责世界/事件/BentoBox/CoreProtect/配置/区域/API/可视化/审计/追踪/命令/多语言；每个区域独立 `RegionService`。
- 更细的模块地图、关键类、不变量与改动指南见 [MAINTAINING.md](MAINTAINING.md)；性能工程记录见 [IMPLEMENTATION.md](IMPLEMENTATION.md)。

### 5.2 获取服务与查询

```java
import dev.starbeam.paper.api.*;
import org.bukkit.Location;

StarbeamAPI starbeam = StarbeamAPI.get();     // 或 ServicesManager.load(StarbeamAPI.class)
if (starbeam == null) return;

SealQueryResult r = starbeam.query(player.getLocation());
switch (r.verdict()) {
    case SEALED -> { /* 气密 */ }
    case OPEN -> { /* 漏气: r.reason() */ }
    case PENDING -> { /* 未就绪/同步中，绝不能当 SEALED */ }
    case UNAVAILABLE -> { /* 区域外/不可用 */ }
}
boolean sealed = starbeam.isSealed(block.getLocation()); // 仅 fresh SEALED 为 true
```

- `query` 可在任意线程调用（主线程通常亚毫秒级）；读已发布状态，带 revision/epoch/policy freshness gate。
- `awaitCurrent(Location, timeoutMs)`：**禁止主线程**；阻塞至 fresh 或超时（超时 PENDING/TIMEOUT）；用于异步任务/门禁。
- `notifyBlockChanged(Location)` / `notifyBlocksChanged(Collection<Location>)`：外部插件绕过 Bukkit 事件改世界（FAWE/异步批处理/自定义机制）后调用；**以世界真实状态为准**，幂等；下一 tick 读真实方块并提交。区域未加载时跳过（加载时重建）。
- `requestResync()`：重扫所有已加载区域（新 epoch；期间 PENDING）。

### 5.3 查询/群/区域 API 速查

| 方法 | 返回 | 说明 |
|---|---|---|
| `query(Location)` / `query(World,int,int,int)` | `SealQueryResult` | 按坐标路由；非区域 `UNAVAILABLE/OUT_OF_DOMAIN`；区域未加载 `PENDING/REGION_NOT_LOADED` |
| `verdict(Location)` / `isSealed(Location)` | `SealVerdict` / `boolean` | 便捷；PENDING/UNAVAILABLE 一律 false |
| `groupAt(Location)` | `Optional<GroupInfo>` | 所属群（非 A 格若只接触一个群也返回） |
| `groups()` | `List<GroupInfo>` | 全部已加载区域的群；`GroupInfo` 字段（1.1）：`regionId,id,verdict,size`（无 root/anchor） |
| `regions()` | `List<RegionInfo>` | 全部绑定（含 UNLOADED）；字段：`id,world,originX/Y/Z,sizeX/Y/Z,owner,islandId,loaded,status,revision,epoch,groupCount,airCount`；`contains(x,y,z)` |
| `regionAt(Location)` | `Optional<RegionInfo>` | 坐标归属（不依赖加载状态） |
| `regionsOwnedBy(UUID)` | `List<RegionInfo>` | 按岛主绑定查找 |
| `loadRegion(id)` / `unloadRegion(id)` | `RegionInfo` | 加载（warm-load/扫描）/保存归档并释放内存；之后返回最新状态 |
| `revision()` / `epoch()` / `status()` | `long/long/String` | 当前活动区域的运行时状态 |
| `awaitCurrent(Location, timeoutMs)` | `SealQueryResult` | 非主线程阻塞至 fresh |

`SealQueryResult` 字段（1.1）：`verdict`、`reason`、`revision`、`epoch`、`observedRevision`、`requiredRevision`、`groupId`、`groupSize`、`a`、`barrier`、`columnHitMask`（+X=1,-X=2,+Y=4,-Y=8,+Z=16,-Z=32）、`allSixHit`、`groupsTouching`（**新增**：非 A 可通行格接触的群 id；A、PENDING、UNAVAILABLE 为空数组）。**1.1 已移除 `rootX/Y/Z`、`anchorX/Y/Z`**（引擎内部 `Current` 用不透明 `firstCell` 代表格；公共 API 不承诺稳定位置）。  
`PENDING` 常见 reason：`STALE_REVISION`/`BASELINE_NOT_READY`/`RESYNC_REQUIRED`/`REGION_NOT_LOADED`/`TIMEOUT`；`UNAVAILABLE`：`OUT_OF_DOMAIN`/`WRONG_WORLD`/`INVALID_LOCATION`/`ENGINE_FAILED`/`ENGINE_CLOSED` 等。**1.1 当前未新增 `TOPOLOGY_PENDING`/`BOUNDARY_PENDING`**：引擎 `isOpen` 惰性精确；积压/未落定仍是 `STALE_REVISION` 等。  
线程建议：任何 `PENDING`/`UNAVAILABLE` 都不是安全结论；门禁应拒绝/延迟，待 fresh 再判定；不要在旧 revision 缓存上做安全决策。结构落定后，引擎 `isOpen` 始终返回精确的 SEALED/OPEN（缓存未命中只增加查询耗时，不改变真值）；运行时不会把旧 revision 的 SEALED 当 Current。

### 5.4 接管模式 API（BlockStateOracle）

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
// ... 运行期 ...
starbeam.unregisterBlockStateOracle(shellOracle);       // 最后一个移除 -> 本地 policy 恢复
List<BlockStateOracle> active = starbeam.blockStateOracles();
boolean takeover = starbeam.isTakeoverMode();
```

- 一注册即接管：Starbeam 不再用本地 `policy` 判断；`classify` 在事件批次、`notifyBlockChanged(s)`、`/starbeam set`、baseline/resync 扫描中都被调用。注册/注销改变生效集合后，下一主线程 tick 重扫所有已加载区域。
- **主线程调用**：必须快、不阻塞；返回 `null` 或抛异常 → 记录（5s 限流）并降级下一个 oracle / 本地策略（统计 `calls/deferred/errors/oracleMs`）。
- 结果仅用于分类；与星图当前状态相同 → 零引擎更新（适合“内部装潢不跟踪”）；不同 → 只提交该坐标迁移。
- 接管期间 policy=`<local>+takeover`；`sbm-load`/`archiveload` 禁用（要求 fresh scan）；`save/sbm-verify/archivecheck` 正常；注册前/后旧归档不会误用。
- 多区域：oracle 是插件级，按 `world + x/y/z` 自行判断区域/岛屿；oracle 变化会重扫所有已加载区域。
- 管理验收命令：`/starbeam oracle demo on|off|clear|status|stats`（demo 仅 STONE=BARRIER）；`/starbeam notify` 可把已改坐标送入事件同步（并计入 tracker）做诊断。

### 5.5 集成边界

- **区域**是轴对齐世界坐标盒；跨区域边界的连通空间不会合并到同一群。把一座建筑放进同一区域（或调大/合并区域）。
- Starbeam 不产生/修改世界方块；`/starbeam set|break|build` 是管理员测试工具。
- BentoBox 生命周期：CREATED 建绑定/预加载；RESETTED/RANGE_CHANGE 重建并校验；DELETED/UNREGISTERED 保存卸载移除；`deleted=true` 旧记录跳过；约束见 §2.3。
- CoreProtectBridge 仅把异步 pre-log 事件当坐标触发，下一 tick 读真实世界状态；取消/顺序问题由幂等同步消化。
- 外部直接改世界：先改世界，再 `notifyBlockChanged(s)`；若区域 UNLOADED，加载时世界扫描会补齐。

---

## 6. 开发者：构建、测试与维护

### 6.1 构建与产物

```powershell
cd <clone-dir>
mvn -o test                         # 135 tests: core 9 + reference 12 + engine 93 + paper 21
mvn -o -q clean package             # clean build（13:46 通过）-> starbeam-paper/target/Starbeam-1.1.jar / dist/Starbeam-1.1.jar
```

- 版本：**1.1**（2026-12-21；`plugin.yml` 与全部 pom 模块 = 1.1；发布产物 `dist/Starbeam-1.1.jar` 379,063 B，SHA256 `846359a1c0918cf4ee2d899b99d0c861f2890c0c4e469670031b53860449b929`；`dist/Starbeam-1.0.jar` 保留为历史 1.0；`SHA256SUMS.txt` 已含二者，`v1.1` tag/commit 待 lead）。1.0 于 2026-12-20 发布（tag `v1.0`）。
- 1.1 变更：无树页拓扑/群内多源洪水、A+ 并查集合并 + 纯 opening 快路径、两阶段 apply、B 惰性精确、群存档 v2（不兼容 v1）、`SyncCoalescer` + `FlushPolicy`、`TINY_GROUP_CELLS` 默认 512、API root/anchor 移除、variable-domain 越界修复。设计/决策见 [docs/10](docs/10-v1.1-architecture.md)、[ADR-010](docs/adr/ADR-010-tree-free-flood-v1.1.md)、[docs/11](docs/11-v1.1-migration-and-plan.md)。
- 依赖：Java 17 编译；Paper 1.20.1 API；可选 BentoBox 2.4.0 / CoreProtect 25.0（编译期 `provided`，不 shade）。Maven 从 PaperMC、CodeMC（BentoBox）与 PlayPro（CoreProtect）仓库解析依赖，仓库不包含第三方 jar；首次构建需联网下载依赖，之后可用 `mvn -o`。

### 6.2 基准与验证

```powershell
# 引擎 200³ 壳基准（独立 JVM）
java -Xmx2G -cp 'starbeam-engine/target/classes;starbeam-core/target/classes' dev.starbeam.engine.bench.EngineBench 200 3
# 19 形状 + 并群逐格基准（shape-bench.csv/txt）
java -Xmx3G -cp 'starbeam-engine/target/classes;starbeam-core/target/classes' dev.starbeam.engine.bench.ShapeBench benchmarks/shape-bench.csv
```

- 性能记录：[IMPLEMENTATION.md](IMPLEMENTATION.md)（1.1 当前 + 1.0 历史附录）、[SHAPE_BENCH.md](SHAPE_BENCH.md)（1.0 历史）、[GLASS_HOUSE_AUDIT.md](GLASS_HOUSE_AUDIT.md)（1.0 历史）；**1.1 最终实测 [PERF.md](../benchmark-suite/results/v1.1/PERF.md)**（925 行、0 failures、57.2 s；最终源码 `8234971C…`；单次运行/共享机器、与 1.0 非同条件 A/B）、实机 [live-smoke/REPORT.md](../benchmark-suite/results/v1.1/live-smoke/REPORT.md) 与几何探针 [PAGE_TOPOLOGY.md](../benchmark-suite/results/v1.1/PAGE_TOPOLOGY.md)；1.0 原始数据 [benchmarks/shape-bench.csv](benchmarks/shape-bench.csv)/[benchmarks/shape-bench.txt](benchmarks/shape-bench.txt)、[benchmarks](benchmarks/)。
- 测试分层：`mvn -o test`（**135** 个自动测试：core 9 + reference 12 + engine 93 + paper 21，无外部服务；最终 clean build `mvn -o -q clean package` 13:46 通过，surefire 0 failures/errors）；Jupiter 实机：`/starbeam regions`、`/starbeam at`、`/starbeam groups`、`/starbeam selftest`（测试区条件见 §4）、`/starbeam sbm-verify`、`/starbeam archivecheck`（群存档 v2）、`/starbeam api`、`/starbeam auditdeep`、`/starbeam runtime`（coalesce 统计）。**1.1 实机 smoke 已做**（最终 jar：selftest 8/8、auditdeep OK/MATCH、pause+notify 无 watchdog、box10；较早 13:06 jar：shell200/128/64、archive v2/SBM）；**未验证**：shell200 未在最终 jar 重跑、archive 冷重启未测、live 无 v1 档可测拒绝；1.0 的玻璃房/按岛/接管/多语言常规流程未在最终 1.1 jar 全量复跑（1.0 记录为历史）。
- 本地测试服：作者用 Paper 1.20.1-196 + Java 17；启动示例 `java -Xms1G -Xmx2G -jar paper-1.20.1-196.jar nogui`（**workdir 必须是服务器目录**）。RCON 工具 `tools/rcon.py` 从环境变量 `STARBEAM_RCON_HOST/PORT/PASSWORD` 读取凭据，不在仓库内保存密码。

### 6.3 文档与维护入口

| 想了解 | 读这里 |
|---|---|
| 玩家/管理员/开发者使用、配置、命令、API | 本文件 |
| **1.1 架构/无树页拓扑/高级洪水/B 解耦/存档 v2** | [docs/10-v1.1-architecture.md](docs/10-v1.1-architecture.md)、[ADR-010](docs/adr/ADR-010-tree-free-flood-v1.1.md) |
| 1.1 迁移清单、实施状态、待实测/待决登记 | [docs/11-v1.1-migration-and-plan.md](docs/11-v1.1-migration-and-plan.md) |
| 1.1 几何探针（baseline 统计，非性能）/最终实测/实机 | [PAGE_TOPOLOGY.md](../benchmark-suite/results/v1.1/PAGE_TOPOLOGY.md)；[PERF.md](../benchmark-suite/results/v1.1/PERF.md)（925 行、0 failures）；[live-smoke/REPORT.md](../benchmark-suite/results/v1.1/live-smoke/REPORT.md)（最终 jar selftest 8/8、pause+notify、box10；较早 jar shell200/128/64；局限见 §7） |
| 算法/优化/性能工程记录、各版本实现决策 | [IMPLEMENTATION.md](IMPLEMENTATION.md)（1.1 当前 + 1.0 历史附录） |
| 维护者手册：不变量、模块地图、改代码流程、陷阱、发版流程 | [MAINTAINING.md](MAINTAINING.md) |
| 版本变更记录与下一版本 | [CHANGELOG.md](CHANGELOG.md) |
| 多形状逐格基准方法与结果（1.0 历史） | [SHAPE_BENCH.md](SHAPE_BENCH.md) |
| 玻璃房审计与真实性能分析（1.0 历史） | [GLASS_HOUSE_AUDIT.md](GLASS_HOUSE_AUDIT.md) |
| 性能来源说明（1.0 时代历史） | [docs/starbeam-performance-origins.md](docs/starbeam-performance-origins.md) |
| 与太空模组气密/O₂ 算法的源码对比（Galacticraft / Ad Astra / Northstar Redux） | [docs/space-mod-algorithm-audit.md](docs/space-mod-algorithm-audit.md)、[README](README.md) 对比节 |
| 贡献指南 / 安全披露 / 第三方许可 | [CONTRIBUTING.md](CONTRIBUTING.md)、[SECURITY.md](SECURITY.md)、[THIRD_PARTY_NOTICES.md](THIRD_PARTY_NOTICES.md) |
| 产品首页/快速开始 | [README.md](README.md) |
| 早期设计讨论/ADR（1.0 历史；冲突时以 docs/10、本指南/实现/源码为准） | [docs/00](docs/00-requirements-and-decisions.md) … [docs/07](docs/07-open-questions.md)、[docs/adr](docs/adr/)（ADR-005/007/009 已被 ADR-010 取代/修订） |

**给未来的自己**：先读 [MAINTAINING.md](MAINTAINING.md) §1 六条不变量，再动 `SealEngine`/`PageTopology`/`AIndex`；**不要复活 `armDir`/根/锚/树切/reroot/`B∩A`**；任何新功能按“配置/策略身份 → 区域/加载 → 事件/合并 → 归档 → 命令/API → 三语 → 文档/CHANGELOG”顺序落地，并用 `verify()`/`oraclePartition()` 与 1.1 基准守住 1.1 已验收的语义与性能；1.0 的玻璃房/空岛/接管/可视化能力不能回退。
