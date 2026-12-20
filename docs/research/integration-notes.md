# Research notes · Minecraft/Paper 接入与并发边界（供 04 使用）

> 用途：记录 [04 并发与集成](../04-concurrency-and-integration.md) 中关于 Minecraft/Paper 事件、区块 API、WorldEdit 与 NMS 写路径的**证据来源、核实程度与版本边界**。本文是调研笔记，不是最终用户文档。
> 检索/访问日期：**2026-12-18**（Asia/Shanghai）。
> 版本基线：**Paper API 1.21.8 Javadoc**（`https://jd.papermc.io/paper/1.21.8/...`）；服务器尚未建成，**没有在真实 Paper 服务器上运行过任何测试**。因此“Javadoc 明文”与“实际触发矩阵”严格分开标注。
> 证据等级：**E1** = 官方 Javadoc 明文（直接抓取本页）；**E2** = 官方源码/文档/issue/补丁（直接抓取或官方仓库引用）；**E3** = 社区报告/第三方资料（只作旁证，不单独作为设计依据）；**U** = 尚未核实/版本相关，需在目标服务端实测。

## 1. 结论摘要（与本轮设计的关系）

1. **没有找到** Paper 1.21.8 公开 API 中“任意方块状态提交之后逐格触发”的通用事件。`org.bukkit.event.block` 与 `org.bukkit.event.world` 的事件清单（E1）里，方块类事件绝大多数是“将要/意图/可取消”的语义；`BlockPhysicsEvent` 的 Javadoc（E1，Spigot 同源）明确警告它可能只为“根方块”触发、邻接变化可能没有逐格事件，要求插件自行检查邻接。
2. 因此 **Paper/Bukkit 事件只能作为低延迟提示（hint）**，不能单独作为 Starbeam 的权威 delta 来源；否则一次被漏掉/被其他插件改写/由 API 或命令造成的方块变化，都会让引擎保留旧状态并可能继续报 `SEALED`。权威来源应是**服务器存储/事务提交层**在提交后产生的 delta（含真实 before/after state id 与 knowledge 变迁）；这是未来服务器存储层的设计要求，04 给出 SPI 草案。
3. Paper **没有** `BlockChangeEvent` 这样的通用“提交后变更”事件（按 1.21.8 block/world 包清单归纳，E1 + 归纳）；`BlockDestroyEvent` 只覆盖部分“destroy 意图”，且明文不覆盖 set-to-air、落叶、活塞回缩移动（E1）。不能把它当权威来源。
4. 区块知识：`ChunkLoadEvent` / `ChunkUnloadEvent` / `ChunkPopulateEvent` / `World*Event` 可作生命周期提示（E1）；`Chunk#getChunkSnapshot(...)` 明确是**线程安全只读快照**，设计用于把数据交给其他线程（E1）；`World#getChunkAtAsync(...)` 不保证加载速度、回调稍后发生（E1），可作“未知时异步触发加载”的候选。但**是否自动加载、加载哪些区块是产品/服务端策略**（07 Q-06 默认不擅自加载）。
5. 方块状态：`BlockData#getAsString()` 是**无歧义**的 BlockData 序列化（含属性状态，E1）；`Material` 不足以区分“关着的门/开着的门”这类状态。NMS 的 `Block.BLOCK_STATE_REGISTRY` 整数是网络/调色板 id，**不是磁盘上的状态身份**（E2）；原始整数 id 不应作为跨版本持久身份。核心只把 state id 当不透明整数，由 `SealPolicy` 映射分类。
6. 世界高度：`WorldInfo#getMinHeight()/getMaxHeight()`（E1，`World` 继承 `WorldInfo`）；WorldEdit/Paper 的区块坐标 `y` 以 `[minHeight, maxHeight)` 为准（E1）。主世界常用的 `[-64, 320)` 会跨世界坐标 `y=0`；**不能**用世界坐标 1024 对齐切 sector，否则跨 `y=0` 的建筑被切裂（04 采用逻辑 domain + 可配置 `worldOrigin`）。
7. WorldEdit：`EditSessionEvent` 是官方文档推荐的“高效 hook WorldEdit 改动”入口（E2）；`EditSession` 的 extent 栈包含 `ChangeSetExtent`（记录 `ChangeSet`）与 `SideEffectExtent`（可能再做邻接更新）；`rawSetBlock` 会跳过自定义 extent（E2）。`BlockChange(BlockVector3, BaseBlock previous, BaseBlock current)` 是 WorldEdit 自己的历史变更记录（E2）。因此 WorldEdit 可以接成 hint/批次来源，但**仍需提交后对账**；超大编辑不得在主线程逐格枚举。
8. 未核实项列在 §6；任何“某机制一定触发/不触发某事件”的断言都必须进入目标版本实测矩阵，不能从设计推演当事实。

## 2. Paper/Bukkit 事件证据（E1，除注明外均为 Paper API 1.21.8 Javadoc）

基础 URL：`https://jd.papermc.io/paper/1.21.8/`。以下均于 2026-12-18 抓取；Javadoc 是快照文档，版本迁移后以目标版本重新核实。

### 2.1 玩家放置/破坏

| 事件 | 核实到的原文/要点 | 对“最终状态”的含义 |
|---|---|---|
| `BlockPlaceEvent` (`org/bukkit/event/block/BlockPlaceEvent.html`) | “Called when a block is placed by a player.”；“If this event is cancelled, the block will not be placed.”；`getBlockReplacedState()` 返回被替换方块的 BlockState；`canBuild()` 是玩家权限判断 | **意图/放置前语义**：取消即不放置；其他插件或物理还会继续改变；不能当作提交后的最终 delta |
| `BlockMultiPlaceEvent` (`.../BlockMultiPlaceEvent.html`) | “Fired when a single block placement action of a player triggers the creation of multiple blocks (e.g. placing a bed block). The block returned by ... is the block where the placed block **would exist if** the placement only affected a single block.”；`getReplacedBlockStates()` | 多格放置同样不是逐格最终事实；用 hint 标区域 |
| `BlockBreakEvent` (`.../BlockBreakEvent.html`) | “Called when a block is broken by a player.”；“If this event is cancelled, the block will not break…” | 玩家破坏的意图/前语义；不覆盖非玩家破坏路径 |
| `BlockDropItemEvent`（block 包列表） | “Called after a block is broken by a player and potential drops are computed…” | 只说明掉落；不提供完整方块状态提交事实 |

旁证（E3，不单独作依据）：Spigot 论坛 “How to get Block changes by other plugins?” 与 “Is an event triggered on Block#setType()?” 均指出 `Block#setType`/`setData` 通常不触发事件；只能作为“API 文档没有承诺”的旁证。

### 2.2 爆炸

| 事件 | 原文/要点 | 含义 |
|---|---|---|
| `BlockExplodeEvent` (`.../BlockExplodeEvent.html`) | “Called when a block explodes.”；`blockList()` “Returns the list of blocks that **would have been removed or were removed** from the explosion event.”；可取消；有 `getExplosionResult()` | 列表是“将要/已”混合语义，不是最终逐格状态；火、流体、其他插件、后续物理仍需对账。**该页未写 `MOB_GRIEFING` 条件**；不要把它与 EntityExplodeEvent 的说明混用（U：同条件是否适用需实测） |
| `EntityExplodeEvent` (`org/bukkit/event/entity/EntityExplodeEvent.html`) | “Called when an entity explodes interacting with blocks.”；`blockList()` 同上；可取消；“The event isn't called if the `GameRule.MOB_GRIEFING` is disabled as no block interaction will occur.” | 同上；不能直接作为 delta 集合；`MOB_GRIEFING` 关闭时无此事件 |

### 2.3 活塞、实体、物理与“destroy 意图”

| 事件 | 原文/要点 | 含义 |
|---|---|---|
| `BlockPistonExtendEvent` (`.../BlockPistonExtendEvent.html`) | “Called when a piston extends”；`getBlocks()` “Get an **immutable list of the blocks which will be moved** by the extending.”；可取消 | 移动前列表；未完整描述活塞头、破坏、后续变化 |
| `BlockPistonRetractEvent` (`.../BlockPistonRetractEvent.html`) | “Called when a piston retracts”；`getBlocks()` “the blocks which will be moved by the retracting” | 同上；且 `BlockDestroyEvent` 明说活塞回缩移动不触发它 |
| `EntityChangeBlockEvent` (`org/bukkit/event/entity/EntityChangeBlockEvent.html`) | “Called when any Entity changes a block and a more specific event is not available.”；`getTo()`/`getBlockData()` 是“will be / would be changed into”；可取消 | 覆盖实体改方块的一部分；不是所有实体机制的完整清单；具体实体覆盖 U |
| `EntityBreakDoorEvent`（entity 包列表） | “Called when an Entity breaks a door” | 更具体的子类事件之一 |
| `BlockPhysicsEvent`（Spigot Javadoc 同源，E1） | “Thrown when a block physics check is called.”；“Plugins should also note that where possible this event may only called for the ‘root’ block of physics updates in order to limit event spam. Physics updates that cause other blocks to change their state may **not** result in an event for each of those blocks (usually adjacent). If you are concerned about monitoring these changes then you should check adjacent blocks yourself.” | **不能当逐格 delta 来源**；连官方都建议自行检查邻接；01 §7 受影响集合远大于邻接，更说明不能靠它 |
| `BlockDestroyEvent`（`com/destroystokyo/paper/event/block/BlockDestroyEvent.html`） | “Fired anytime the server intends to ‘destroy’ a block through some triggering reason. This does **not** fire anytime a block is set to air, but only with more direct triggers such as physics updates, pistons, entities changing blocks, commands set to ‘Destroy’.”；“Events such as leaves decaying, pistons retracting (where the block is moving), does NOT fire this event.”；可取消；`getNewState()` (Air or Fluid) | 局部覆盖且是意图语义；**不能**覆盖 set-to-air、落叶、活塞回缩；不是权威来源 |

### 2.4 流体、火、自然生长与状态变化

| 事件 | 原文/要点（E1） | 含义 |
|---|---|---|
| `BlockFromToEvent` (`.../BlockFromToEvent.html`) | “Represents events with a source block and a destination block, **currently only applies to liquid (lava and water) and teleporting dragon eggs**.”；可取消 | 只覆盖所列来源；液体/龙蛋需结合对账 |
| `FluidLevelChangeEvent` (`.../FluidLevelChangeEvent.html`) | “Called when the fluid level of a block changes due to changes in adjacent blocks.”；`getNewData()/setNewData()`；可取消 | 流体等级变化；不是所有流体相关状态变化 |
| `BlockIgniteEvent` (`.../BlockIgniteEvent.html`) | “Called when a block is ignited. If you want to catch when a Player places fire, you need to use BlockPlaceEvent.”；可取消；`getCause()` | 点火前/意图 |
| `BlockBurnEvent` (`.../BlockBurnEvent.html`) | “Called when a block is destroyed as a result of being burnt by fire.”；可取消 | 烧毁前/意图 |
| `BlockSpreadEvent` (`.../BlockSpreadEvent.html`) | “Called when a block spreads based on world conditions.”；示例：蘑菇传播、火传播；可取消 | 覆盖部分传播 |
| `BlockFormEvent` (`.../BlockFormEvent.html`) | “Called when a block is formed or spreads based on world conditions.”；示例：雪、冰、黑曜石/圆石、混凝土；可取消 | 覆盖部分形成 |
| `BlockFadeEvent` (`.../BlockFadeEvent.html`) | “Called when a block fades, melts or disappears based on world conditions”；示例：雪/冰融化、火熄灭、珊瑚死亡、海龟蛋；可取消；`getNewState()` | 覆盖部分消退 |
| `BlockGrowEvent` (`.../BlockGrowEvent.html`) | “Called when a block grows naturally in the world.”；示例：小麦、甘蔗、仙人掌、西瓜、南瓜、海龟蛋；可取消；`getNewState()` | 自然生长的一部分 |
| `EntityBlockFormEvent` (`.../EntityBlockFormEvent.html`) | 示例：雪人形成雪、冰霜行者结冰；继承 `BlockFormEvent`；可取消 | 实体形成方块的一部分 |
| `BlockFertilizeEvent` (`.../BlockFertilizeEvent.html`) | 玩家用骨粉；“Will be called after the applicable StructureGrowEvent.”；`getBlocks()` “list of all blocks changed by the fertilization”；可取消 | 骨粉批量变化之一；仍非通用提交事实 |
| `LeavesDecayEvent` (`.../LeavesDecayEvent.html`) | “Called when leaves are decaying naturally.”；可取消 | `BlockDestroyEvent` 明确不覆盖落叶；这是另一条部分覆盖 |
| `BlockRedstoneEvent` (`.../BlockRedstoneEvent.html`) | “Called when a redstone current changes”；`getOldCurrent()/getNewCurrent()`；**不是**方块状态提交事件 | 红石 current 变化 ≠ 门/中继器/比较器等 BlockData 状态最终值；不能用它当状态 delta |
| `BlockDispenseEvent` (`.../BlockDispenseEvent.html`) | “Called when an item is dispensed from a block.”；可取消 | 发射器/投掷器发物品前；放置水/岩浆/骨粉等结果需对账 |
| `PlayerBucketEmptyEvent` / `PlayerBucketFillEvent`（`org/bukkit/event/player/`） | “Called when a player empties/fills a bucket”；可取消 | 桶操作前/意图；最终流体状态需对账 |

**覆盖缺口（归纳，E1 + 归纳）**：Paper 1.21.8 `org.bukkit.event.block` 事件清单里**没有**通用的“方块状态提交后”事件，也没有一个覆盖门/活板门/栅栏门 `open` 状态、红石元件状态、含水状态、耕地湿度等所有属性变化的统一事件。`PlayerInteractEvent`（玩家交互）不是这些状态变化的完备来源；红石驱动的门/活板门可以完全没有玩家交互。**结论：状态属性变化（尤其会影响 SealPolicy 的 `open`/`waterlogged` 等）必须靠提交层 delta 或周期性对账。**

### 2.5 命令、API、插件、WorldEdit、结构/生成

| 机制 | 核实到的内容 | 含义 |
|---|---|---|
| `/setblock`、`/fill`、`/clone`、`/place`、`/structure` 等命令 | 本次未找到逐格提交后 Bukkit 事件；`BlockPlaceEvent` 只描述 player places；`BlockDestroyEvent` 只说 commands set to “Destroy” 是直接触发之一（E1 原文），并**不**声称 set-to-air / fill 会触发 | **不能假设会触发**；按机制实测（U）；权威方案依赖提交层 |
| 插件/服务端 API：`Block#setType`、`Block#setBlockData`、`World#spawnFallingBlock`、`World#generateTree` 等 | `Block#setType/setBlockData` Javadoc（E1）只描述行为/`applyPhysics` 注意事项，**未承诺**触发方块变更事件；社区旁证 E3 称通常不触发 | 提交层 delta / 对账；插件也可直接改 `LevelChunk` 等更底层 |
| WorldEdit / FAWE | `EditSessionEvent` 官方文档：“The EditSessionEvent is the way to hook into WorldEdit's changes in an efficient manner. It is fired as a part of EditSession creation, and allows hooking into the extent stack…”（E2，`worldeditdocs/source/api/concepts/edit-sessions.rst`）；`EditSession.Stage` = `BEFORE_HISTORY/BEFORE_REORDER/BEFORE_CHANGE`；源码中 `ChangeSetExtent` 记录 `ChangeSet`，`SideEffectExtent` 可能施加物理副作用；`rawSetBlock` 会跳过自定义 extent（E2，`EditSession.java` 源码/官方 Javadoc 引用）；`com.sk89q.worldedit.history.change.BlockChange(BlockVector3 position, BaseBlock previous, BaseBlock current)`（E2，FAWE 发布的 WorldEdit Javadoc）；`EditSession#getChangeSet()`（E2 源码） | 可以接成 hint 或批量记录（extent 包装 / 完成后读 `ChangeSet`）；`rawSetBlock` 绕过、副作用、插件/版本差异 → **不能单独当权威**；大编辑不得在主线程枚举（FAWE 异步线程需另行排序，U） |
| 结构方块 / 模板放置 / 自然结构 | Bukkit `World`/block 事件清单没有“模板逐块放置”事件；`StructureGrowEvent` 是“organic structure attempts to grow”（树/蘑菇等）；`ChunkPopulateEvent` “newly generated chunk has finished being populated”（E1）；Paper `AsyncStructureGenerateEvent` 在较新 Javadoc 中存在，且文档说明“sometimes fire synchronously…自然放置异步/命令同步”（E1-ish，26.2 检索片段；1.21.8 未逐页核实，U） | 生成/结构方块放模板 → 用 chunk load/populate 对账 / 存储提交层；逐格事件不可依赖 |
| 区块加载/卸载 | 见 §3 | coverage 控制流 + 对账，不是普通 block delta |

### 2.6 “提交后事件”不存在/不足的直接证据

- 1.21.8 `org.bukkit.event.block` / `org.bukkit.event.world` / `org.bukkit.event.entity` 包清单（E1）中没有 `BlockChangeEvent`/`BlockCommitEvent` 之类的通用提交事件；只有上面这些意图/条件事件与 `BlockDestroyEvent` 的局部 destroy 意图。
- `BlockPhysicsEvent` 的官方警告（E1）直接说明逐格变化可能没有事件。
- `BlockDestroyEvent` 的官方排除说明（E1）直接说明 set-to-air/落叶/活塞回缩不触发。
- 结论：**不能仅监听 `BlockPlaceEvent`/`BlockBreakEvent`**；即使加上所有已知事件，仍然没有“完整且最终”的保证。04 §7 给出事件映射与权威 SPI。

## 3. 区块、世界高度、世界身份与异步加载（E1）

| API | 核实到的原文/要点 | 设计用途 |
|---|---|---|
| `ChunkLoadEvent` (`org/bukkit/event/world/ChunkLoadEvent.html`) | “Called when a chunk is loaded”；`isNewChunk()` “Gets if this chunk was newly created or not.” | 加载后可能已可读；新 chunk 还要等 populate；仅作提示，不等于知识已对账 |
| `ChunkUnloadEvent` (`.../ChunkUnloadEvent.html`) | “Called when a chunk is unloaded”；`isSaveChunk()/setSaveChunk()` | 卸载前/时事件；默认导致 UNKNOWN（见 04）；可被其他插件影响 |
| `ChunkPopulateEvent` (`.../ChunkPopulateEvent.html`) | “Thrown when a newly generated chunk has finished being populated.” | 新生成区块完成装饰后触发对账；注意跨 chunk 写入 |
| `WorldLoadEvent` / `WorldUnloadEvent` / `WorldSaveEvent` / `WorldInitEvent`（world 包清单） | “Called when a World is loaded/unloaded/saved”；`WorldUnloadEvent` 可取消；“Called when a World is initializing” | 生命周期/epoch/重建/checkpoint 触发提示；`WorldUnloadEvent` 可取消，不能假设一定卸载 |
| `Chunk#getChunkSnapshot(boolean, boolean, boolean[, boolean])`（`org/bukkit/Chunk.html`） | “Capture thread-safe read-only snapshot of chunk data”；`ChunkSnapshot`：“Represents a static, thread-safe snapshot of chunk of blocks. Purpose is to allow clean, efficient copy of a chunk data to be made, and then handed off for processing in another thread (e.g. map rendering).” | 可作 Paper 事件-only 对账的输入；但**捕获本身**可能在主线程做 O(体积) 工作（成本待测），需预算化/避免每 tick 全量；`getBlockData(x,y,z)` 的 y 范围是 `[world minHeight, maxHeight)` |
| `World#getChunkAtAsync(int, int[, boolean gen[, boolean urgent]])`（`org/bukkit/World.html`） | “Requests a Chunk to be loaded at the given coordinates. This method makes no guarantee on how fast the chunk will load, and will return the chunk to the callback at a later time.”；`getChunkAtAsyncUrgently` 在 1.21.8 索引/1.21.9 文档中存在，Future 在主线程执行（U：1.21.8 签名待核） | 查询需要未加载区块时由**适配层**异步申请加载，不阻塞主线程；加载完成后对账 |
| `Chunk#addPluginChunkTicket`、`World#addPluginChunkTicket`、`Chunk#isForceLoaded`/`setForceLoaded`、`World#isChunkLoaded` | 插件 ticket 会阻止卸载；`Chunk#getLoadLevel`/`isGenerated`/`isLoaded` 等 | 仅为需要判定的结构保活/加载；不要在查询路径无界加载；注意 ticket 泄漏与内存/CPU 成本（待测） |
| `WorldInfo#getMinHeight()/getMaxHeight()`（`org/bukkit/generator/WorldInfo.html`，`World` 继承） | “Gets the minimum height of this world.”；“If the max height is 100, there are only blocks from y=0 to y=99.” | 适配层据此计算世界窗口/domain；`[-64,320)` 等需落在同一逻辑 domain；世界外单元不是空气也不是屏障（OUT_OF_WORLD，见 04） |
| `World#getKey()`（`Keyed`）、`WorldInfo#getUID()`、`WorldInfo#getEnvironment()`、`WorldInfo#getName()` | `Keyed#getKey()` 返回 namespaced identifier；`WorldInfo#getUID()` 唯一 ID；`getEnvironment()` | `WorldKey` 用 `(namespace key, UID)` 稳定标识一个世界实例，避免世界重建/替换后继承旧状态 |
| `ChunkSnapshot#getBlockData(x,y,z)` / `getBlockType` | y 为 `[minHeight, maxHeight)`；`getCaptureFullTime()` | 读状态生成 BlockChange/对账输入 |

**线程注意事项（U/设计）**：本次没有找到 1.21.8 Javadoc 明确承诺 `ChunkLoadEvent`/`ChunkUnloadEvent` 一定在主线程；不同服务端实现（Paper/Folia/其它）线程模型可能不同。**适配器必须用 `Event#isAsynchronous()`（Bukkit Event API）/调度器/实际线程检查来决定是否只做线程安全入队**，不得依赖“事件一定在主线程”。`World#getChunkAtAsync` 的回调/`CompletableFuture` 在 Paper 文档中说明在主线程执行（`getChunkAtAsyncUrgently` 文档片段，U 版本）；仍建议以目标版本实测为准。

**Paper 异步 chunk IO 的旁证（E2）**：Paper 补丁 `Asynchronous chunk IO and loading` 讨论 chunk 加载/卸载异步化；`ChunkLoadEvent` 的补丁注释在 chunk 达到 `BORDER` 状态后触发（search snippet: “ChunkLoadEvent: Called after the chunk is loaded: isChunkLoaded returns true and chunk is ready to be modified by plugins.”）；这支持“加载事件可能发生在异步 chunk 系统流程中，但插件侧通常由主线程派发”的判断；**仍需目标版本实测**。Folia 的区域线程模型不在本轮范围。

## 4. 方块状态标识与策略（E1/E2）

- `BlockData#getAsString()`（`org/bukkit/block/data/BlockData.html`）：返回可被 `Server.createBlockData(String)` 无歧义重建的字符串；`getAsString(boolean hideUnspecified)` 可选省略未指定状态；`getMaterial()` 只给 Material；`matches(BlockData)` 有解析态语义。例：门 `open`、`waterlogged` 等属性都在 BlockData 中。
- `Block#getBlockData()` / `setBlockData(BlockData[, boolean applyPhysics])`、`Block#getType/setType`（`org/bukkit/block/Block.html`）：方块状态读写；`setBlockData(data, false)` 的文档警告 “applyPhysics = false is not in general safe”；不是提交事件。
- `SealPolicy`（项目契约）：把不透明 `int blockStateId` 映射到 `BARRIER/PASSABLE/UNKNOWN`；`StarMap.sealClassAt(WorldPos)` 存分类，不存全量 state id。
- NMS/内部（E2，**非公开稳定 API**）：
  - `minecraftdocs.dev` “Blocks and states”：`Block.BLOCK_STATE_REGISTRY` 是状态注册表；该整数是“wire/区块调色板 id”，**从不出现在磁盘上**，磁盘上是名字+属性；`Block.getId` 对未注册状态返回 0 的注意事项。
  - Canvas 服务端补丁/FAWE 适配器出现 `LevelChunk#setBlockState(BlockPos, BlockState, ...)`、`Block.BLOCK_STATE_REGISTRY.getId(mcState)` 等用法（1.21.x 生态，E2/E3）；版本间签名/映射不同，**只能作为“存储/写路径可 instrumentation”的可行性证据，不能直接写进 core**。
  - `ServerLevel#setBlock(...)` 是常见的写入入口之一（1.21.x NMS 内部，U 签名），但不是公开 API；Paper 插件不应依赖；自有服务端/fork 可用 mixin/补丁在提交层发 delta。
- 持久化建议（04）：state id 是 `StateSchemaId=(minecraftDataVersion, stateTableVersion)` 作用域内的不透明整数；持久化 checkpoint 绑定 `policyHash`/`blockStateMappingHash`（02 已有）；跨 MC 数据版本应通过 canonical `BlockData.getAsString(false)` 或世界镜像重新映射；不要把原始 NMS 整数 id 当稳定身份。未映射状态 → `SealClass.UNKNOWN`，不得默认空气/屏障（除策略明确配置的默认规则外）。

## 5. 性能与并发相关（多为设计依据，不是实测）

- 本调研**没有**做任何吞吐/延迟基准；04 中所有“需要 benchmark 的假设”都只是待测项，不是结论。
- `BlockEvent`/`ChunkLoadEvent` 等在主线程执行的概率高；`BlockPhysicsEvent` 是高频事件（官方专门限制其触发）；因此事件监听器本身不应做重活（04 §3）。
- `ChunkSnapshot` 捕获的 O(chunk 体积) 成本、WorldEdit `EditSession` 的 extent 枚举成本、`BlockData` 解析/序列化成本、state id 映射表构建成本、NMS hook 开销：全部 **U/待 benchmark**。
- Paper 的 `ServerTickEndEvent`（`com/destroystokyo/paper/event/server/ServerTickEndEvent.html`，E1）： “Called when the server has finished ticking the main loop”；`getTickNumber()`/`getTickDuration()`/`getTimeRemaining()`。可用于 tick 末封批；**版本可用性以目标 Paper 为准**；没有它时可用调度器/事件优先级在 tick 边界封批（04 不依赖具体事件做正确性保证）。
- `ServerTickStartEvent` 在 Paper 版本树中存在（overview tree 检索，E2/U），本轮未逐页抓取；04 只提“tick 起止钩子可用则用”。
- `BukkitScheduler`/`runTask` 等调度细节未在本轮逐页核实；04 只作伪代码层面的选项。

## 6. 未核实清单（必须在下一轮目标服务端做测试矩阵）

1. **事件触发矩阵**：对目标 Paper 版本逐项实测：玩家放/破（含门/床/多格）、TNT/苦力怕/床/重生锚爆炸、活塞推/拉/粘性、末影人/羊/凋灵/落沙/沙砾/铁砧/龙蛋传送、水/岩浆流动与桶/发射器、火点燃/蔓延/烧毁/熄灭、雪/冰/铜氧化、作物/树/蘑菇/骨粉、门/活板门/栅栏门开关（玩家/红石）、红石元件、含水/耕地、`/setblock`/`/fill`/`/clone`/`/place`、WorldEdit/FAWE、结构方块/模板、chunk 生成/populate、卸载/重载、世界保存/恢复。
2. **`ChunkLoadEvent`/`ChunkUnloadEvent`/`BlockPhysicsEvent` 的线程**：在不同服务端（Paper/Folia/其它）与版本上；用 `Event#isAsynchronous()` 与线程断言验证。
3. **WorldEdit/FAWE 版本差异**：`EditSessionEvent` 阶段、`getChangeSet()` 的可用时机、`rawSetBlock`、异步编辑、`SideEffectExtent` 造成的邻接变化；`BlockChange` record 的字段/包名在目标版本核对。
4. **NMS hook 可行性**：目标 MC 版本的 `LevelChunk#setBlockState` / `ServerLevel#setBlock` 等签名、调用点、提交语义、与 chunk 系统/异步保存的关系；Paper/Folia/自研服务端差异；Mixin/补丁维护成本。
5. **Paper `getChunkAtAsyncUrgently` 等签名**：1.21.8 精确重载；`CompletableFuture` 回调线程；`getChunkAtAsync` 生成/加载的参数 `gen=false` 行为（未生成时返回什么）。
6. **`ServerTickEndEvent`/`ServerTickStartEvent` 在目标版本的存在性与实验性标记**；无此事件时的替代。
7. **`ChunkSnapshot` 捕获成本**与内存；全量 1024³ 扫描/对账成本；`/save` 与磁盘一致性；`getChunkSnapshot` 对 block entity 的覆盖（本设计不依赖 block entity，但需确认不影响状态读取）。
8. **`World#getMinHeight`/`getMaxHeight` 随世界/版本的变化**；自定义世界高度是否与 1024 逻辑窗口兼容；世界外坐标的服务器行为。
9. **`Server.createBlockData`/`BlockData#getAsString` 的规范化**：不同来源（玩家放置、命令、WorldEdit）产生的状态字符串是否一致；`hideUnspecified` 行为；属性顺序是否稳定（不要依赖字符串顺序做哈希，必要时用规范化后的状态表/注册表 id）。
10. **Folia/区域多线程**与任何多主线程写世界的服务端：本设计基线是 Paper 主线程（单写者提交）；若未来采用区域并行，需要单独设计提交排序/epoch 协议（不在本轮范围）。

## 7. 参考 URL 清单（均于 2026-12-18 访问）

**Paper API 1.21.8 Javadoc**（按页面）：
- `https://jd.papermc.io/paper/1.21.8/org/bukkit/event/block/package-summary.html`
- `https://jd.papermc.io/paper/1.21.8/org/bukkit/event/block/BlockPlaceEvent.html`
- `https://jd.papermc.io/paper/1.21.8/org/bukkit/event/block/BlockBreakEvent.html`
- `https://jd.papermc.io/paper/1.21.8/org/bukkit/event/block/BlockMultiPlaceEvent.html`
- `https://jd.papermc.io/paper/1.21.8/org/bukkit/event/block/BlockExplodeEvent.html`
- `https://jd.papermc.io/paper/1.21.8/org/bukkit/event/entity/EntityExplodeEvent.html`
- `https://jd.papermc.io/paper/1.21.8/org/bukkit/event/block/BlockPistonExtendEvent.html`
- `https://jd.papermc.io/paper/1.21.8/org/bukkit/event/block/BlockPistonRetractEvent.html`
- `https://jd.papermc.io/paper/1.21.8/org/bukkit/event/entity/EntityChangeBlockEvent.html`
- `https://jd.papermc.io/paper/1.21.8/com/destroystokyo/paper/event/block/BlockDestroyEvent.html`
- `https://jd.papermc.io/paper/1.21.8/org/bukkit/event/block/BlockFromToEvent.html`
- `https://jd.papermc.io/paper/1.21.8/org/bukkit/event/block/FluidLevelChangeEvent.html`
- `https://jd.papermc.io/paper/1.21.8/org/bukkit/event/block/BlockIgniteEvent.html`
- `https://jd.papermc.io/paper/1.21.8/org/bukkit/event/block/BlockBurnEvent.html`
- `https://jd.papermc.io/paper/1.21.8/org/bukkit/event/block/BlockSpreadEvent.html`
- `https://jd.papermc.io/paper/1.21.8/org/bukkit/event/block/BlockFormEvent.html`
- `https://jd.papermc.io/paper/1.21.8/org/bukkit/event/block/BlockFadeEvent.html`
- `https://jd.papermc.io/paper/1.21.8/org/bukkit/event/block/BlockGrowEvent.html`
- `https://jd.papermc.io/paper/1.21.8/org/bukkit/event/block/EntityBlockFormEvent.html`
- `https://jd.papermc.io/paper/1.21.8/org/bukkit/event/block/BlockFertilizeEvent.html`
- `https://jd.papermc.io/paper/1.21.8/org/bukkit/event/block/LeavesDecayEvent.html`
- `https://jd.papermc.io/paper/1.21.8/org/bukkit/event/block/BlockDispenseEvent.html`
- `https://jd.papermc.io/paper/1.21.8/org/bukkit/event/block/BlockRedstoneEvent.html`
- `https://jd.papermc.io/paper/1.21.8/org/bukkit/event/player/PlayerBucketEmptyEvent.html`
- `https://jd.papermc.io/paper/1.21.8/org/bukkit/event/player/PlayerBucketFillEvent.html`
- `https://jd.papermc.io/paper/1.21.8/org/bukkit/event/world/package-summary.html`
- `https://jd.papermc.io/paper/1.21.8/org/bukkit/event/world/ChunkLoadEvent.html`
- `https://jd.papermc.io/paper/1.21.8/org/bukkit/event/world/ChunkUnloadEvent.html`
- `https://jd.papermc.io/paper/1.21.8/org/bukkit/event/world/ChunkPopulateEvent.html`
- `https://jd.papermc.io/paper/1.21.8/org/bukkit/event/world/WorldLoadEvent.html`
- `https://jd.papermc.io/paper/1.21.8/org/bukkit/event/world/WorldUnloadEvent.html`
- `https://jd.papermc.io/paper/1.21.8/org/bukkit/event/world/WorldSaveEvent.html`
- `https://jd.papermc.io/paper/1.21.8/org/bukkit/World.html`
- `https://jd.papermc.io/paper/1.21.8/org/bukkit/Chunk.html`
- `https://jd.papermc.io/paper/1.21.8/org/bukkit/ChunkSnapshot.html`
- `https://jd.papermc.io/paper/1.21.8/org/bukkit/block/Block.html`
- `https://jd.papermc.io/paper/1.21.8/org/bukkit/block/data/BlockData.html`
- `https://jd.papermc.io/paper/1.21.8/org/bukkit/generator/WorldInfo.html`
- `https://jd.papermc.io/paper/1.21.8/org/bukkit/Keyed.html`
- `https://jd.papermc.io/paper/1.21.8/com/destroystokyo/paper/event/server/ServerTickEndEvent.html`

**Bukkit/Spigot Javadoc**：
- `https://hub.spigotmc.org/javadocs/spigot/org/bukkit/event/block/BlockPhysicsEvent.html`（BlockPhysicsEvent 的完整警告；Paper 同源）
- `https://hub.spigotmc.org/javadocs/bukkit/org/bukkit/event/world/package-summary.html`（world 包列表）

**WorldEdit**：
- `https://github.com/EngineHub/WorldEdit/blob/6e148b7ce0a47c83b9a250e1ee549632bf825c30/worldedit-core/src/main/java/com/sk89q/worldedit/EditSession.java`（Stage、ChangeSetExtent、SideEffectExtent、rawSetBlock 相关源码；commit 6e148b7，非“最新版”声明）
- `https://github.com/enginehub/worldeditdocs/blob/5e4805e71b8d9903da640e97106723c4c55abf6a/source/api/concepts/edit-sessions.rst`（Edit Session Event 官方文档）
- `https://docs.enginehub.org/javadoc/com.sk89q.worldedit/worldedit-core/7.2.20/com/sk89q/worldedit/event/extent/EditSessionEvent.html`（EditSessionEvent；7.2.20）
- `https://github.com/intellectualsites/fastasyncworldedit-javadocs/blob/d1d5358056821d182455545e9c299b8eb9a0d73f/worldedit-core/com/sk89q/worldedit/history/change/BlockChange.html`（`BlockChange(BlockVector3, BaseBlock previous, BaseBlock current)`；FAWE 发布 Javadoc）

**NMS / 内部实现旁证（非稳定 API）**：
- `https://minecraftdocs.dev/systems/blocks/blocks-and-states`（`Block.BLOCK_STATE_REGISTRY`；wire/palette id 与磁盘 name+properties 的区别）
- `https://github.com/CraftCanvasMC/Canvas/blob/a84a4d544d04475ac9689ea56bd4579c3febcbbb/canvas-server/minecraft-patches/sources/net/minecraft/world/level/chunk/LevelChunk.java.patch`（1.21 系 `LevelChunk#setBlockState` 补丁上下文）
- `https://git.telesphoreo.me/Plexus/Plex-FAWE/commit/f98e526fa0400c2795f30f8d5c90538c13b530b8` / `https://forgejo.ekaii.fr/Aca-ServModMTR/fawe-fabric-1.20.4/...`（`Block.BLOCK_STATE_REGISTRY.getId(mcState)` 用法）

**社区旁证（E3，仅佐证“API 不触发事件”，不能单独作结论）**：
- `https://www.spigotmc.org/threads/how-to-get-block-changes-by-other-plugins.45985/`
- `https://www.spigotmc.org/threads/is-an-event-triggered-on-block-settype.382970/`
- `https://github.com/PaperMC/Paper/issues/10869`（BlockDestroyEvent 不覆盖许多红石方块；1.21 时代 issue，需按目标版本复核）

**其它**：
- `https://jd.papermc.io/paper/1.21.8/com/destroystokyo/paper/event/server/ServerTickEndEvent.html`（tick 结束事件，见上）
- Paper 1.21.8 `World.html` 中 `getChunkAtAsyncUrgently`/`getChunkAtAsync` 的检索片段（1.21.9/26.2 文档另有明示 “future will always be executed synchronously on the main Server Thread”）；签名与线程以目标版本为准（U）。
