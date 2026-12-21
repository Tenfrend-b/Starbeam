# Starbeam 与太空模组气密判定算法源码审计

> **1.1 说明（2026-12-21）：** 本审计基于 **Starbeam 1.0**（树实现）；1.1 只把 A/群的维护结构改为无树 16³ 页分量图/群内多源洪水，**A/B/SEALED 语义、整格二值、区域/API/事件模型不变**，因此对比结论仍适用；1.1 的性能/架构见 [docs/10](10-v1.1-architecture.md)、[IMPLEMENTATION.md](../IMPLEMENTATION.md) 与待出的 `benchmark-suite/results/v1.1/PERF.md`。

> 本报告是 [README](../README.md) 中“与太空模组的对比”一节的完整依据。审计对象：Starbeam 1.0、Galacticraft (GTNH)、Ad Astra、Create: Northstar Redux；方法为源码/架构静态审计与理论上限分析，未在同一服务器内与模组跑同条件基准（详见 §0 与 §5.1）。

审计日期：2026-12-20  
范围：只在源码和已有文档层面做静态审计、复杂度分析和理论内存估算。没有启动游戏服务器，也没有给各模组跑同条件基准。

## 0. 结论

**Starbeam 不是所有维度上的“全方位上位替代”。** 它和普通太空模组解决的不是完全相同的问题：

- 普通太空模组通常问的是：**“从这台制氧机出发，哪些可呼吸格能被灌到氧气，最多灌多少格？”**
- Starbeam 问的是：**“在这张预先建好的整域地图里，任意位置的空气属于哪个封闭群，这个群现在是否严密？”**

因此 Starbeam 在**面向全场地的增量维护、单格编辑后的收敛延迟、超大封闭空间、通用 API** 上有原则性的优势；在**方块面的精细几何、活动机械、氧气/温度/消耗等玩法语义**上反而比模组粗；在**冷启动**上明显更重；**内存和查询**也不是无条件更省更快。

一句话：

> 模组是“有明确上限的局部氧气服务范围求解器”；Starbeam 是“全区域常驻、持续更新、可查询任意位置的动态密封群索引”。两者是不同架构，不是同一赛道的纯升级版本。

---

## 1. 审计对象与证据口径

| 名称 | 审计快照 | 版本口径 |
|---|---|---|
| Starbeam | 工作区 `starbeam` v1.0 源码与文档 | 1.0 |
| Galacticraft 系 | GTNewHorizons/Galacticraft `master`，commit `4cbe3c5599c3b1ed2d4287764ee2f09a23238349` | GTNH 维护分支；另抽查 Legacy 1.12 的 `ThreadFindSeal`，核心仍是逐层洪泛 |
| Ad Astra | terrarium-earth/Ad-Astra `1.21.1`，commit `45abf0ec05ea837c3df457f42ae440b6675e9cf0` | 当前 1.21.1 分支 |
| Create: Northstar Redux | Astronauts-of-Create/Northstar-Redux `1.20.1/dev`，commit `5c32a58b66e6910f83339cdd0456cb94b8f73bbc` | 1.20.1 开发分支 |

GitHub 上的固定版本源码链接见文末。下面提到的行号对应本目录中解压出的源码快照。

---

## 2. 先回顾 Starbeam 的主算法

Starbeam 的最终判定不是“从外面做一次 flood fill”，而是在运行期持续维护一份**派生索引**：

1. **二值分类。** 每个方块只有 PASSABLE / BARRIER 两种身份，分类由配置或 `BlockStateOracle` 决定。
2. **星封候选 A。** 一个可通行格如果在 ±X、±Y、±Z 六个方向上都撞到屏障，才算 A 格。每条轴线的屏障最小/最大值被存成摘要，因此判定通常是六次比较，不需要真的扫描射线。
3. **A 的六邻接连通块是群。** 群边界是与群面相邻但不属于该群的格子。
4. **群内没有“非 A 的可通行边界格” ⇒ SEALED；否则 OPEN。** 六向星封只是候选资格，弯曲通路仍可绕出，所以最后必须看整个群的边界。
5. **增量维护。** 改一个格只需收集穿过它的六条轴射线上的候选，求 A 的增量和减量；之后用每格一位“父方向”的隐式树剪枝、接触闭包和 reroot 来修群。只有超大群批量删除才走多源 BFS 判连通加页内并行定向；出现不一致才整域重建。
6. **事件 → 差异 → 单写者 worker。** 事件下一 tick 汇总，按真实世界状态与星图比较，只有分类真的翻转才提交；每区域单 worker、有界队列、revision 和 freshness gate，未追上时返回 PENDING。

性能的关键不是某一个神秘加速，而是：**只查受影响的格、把全局查询变成局部检查、复用结论、在连续内存中查邻居、局部修改群而不是重构群、把重活移到 worker。**

---

## 3. 三个模组实际在做什么

### 3.1 Galacticraft 系：从排气口开始的受预算限制的逐层搜索

入口在 `TileEntityOxygenSealer`：sealer 定期在 cooldown 结束后调用 `OxygenPressureProtocol.updateSealerStatus`，后者构造 `ThreadFindSeal`。这个名字里有 Thread，但当前源码里多线程开关被注释，构造函数直接调用 `check()`；不能把“类名是线程”当成它在后台线程跑。

`ThreadFindSeal` 的核心：

- 从 sealer 上方的格开始，按当前层/下一层的方式逐层扩展（BFS）。
- 每层遍历六个面。遇到空气、可呼吸空气、各种可透气的部分方块会继续；遇到固体/封闭面停止。
- 它维护 `sealed` 布尔值，并在找到通往外部空气的路径时置假。
- 每个 sealer 有检查预算：`TileEntityOxygenSealer.getFindSealChecks()` 返回约 1250 次检查；搜索中遇到同一空间里的其它 sealer 时会把它的预算加进来。`checkCount` 按“检查的面”消耗，不是按整间房的体积收费。
- 封住之后，会把房间内的空气格替换成 `breatheableAir`/`brightBreatheableAir` 世界方块；破坏密封后又改回去。这既是用世界方块存储氧气状态，也带来世界更新成本。

**几何精度是它的强项：** `canBlockPassAirCheck` 按接近方向判断面是否封闭，还专门处理 `IPartialSealableBlock`、半砖、耕地、活塞、玻璃、树叶、羊毛、海绵等。它不是“一个方块只有可通行/不可通行两种整体分类”，而是**可以一个方块密封某个面、不密封另一个面**。

**性能模型：** 每个活跃 sealer 每次重查都会重新遍历空气区域，有对象分配和检查预算；但预算和 cooldown 限制了它的一次性成本。没有长期保存的全局连通群/树/缓慢更新索引。

### 3.2 Ad Astra：每 100 tick 从机器出发的、以 6000 格为上限的洪泛

`OxygenDistributorBlockEntity.serverTick` 每到 `distributionRefreshRate`（默认 100 tick = 5 秒）调用 `tickOxygen`。`tickOxygen` 调用 `FloodFill3D.run(level, 机器相邻格, limit, TEST_FULL_SEAL, true)`，然后把返回的位置集合传给 `OxygenApi.setOxygen(..., true)`。

`FloodFill3D`：

- `LongArrayFIFOQueue` 做队列，`LongOpenHashSet`/`LongLinkedOpenHashSet` 记录已访问位置；
- 从起点向外检查六邻格；
- 默认上限在 `MachineConfig.maxDistributionBlocks = 6000`；
- `TEST_FULL_SEAL` 并不是“整个房间是否封闭”的最终检查，它是**单个相邻方块能不能通过洪泛**的谓词：空气和带可透过标签的方块可通过；完整碰撞方块挡住；半砖/门之类会检查接触面形状和垂直方向空气。

关键源码事实：`tickOxygen` 在拿到 `positions` 后**无条件** `setOxygen(...true)`、保存 `lastDistributedBlocks`；当返回集合达到上限时，后面只是可能触发 `AirVortex`，并没有把“到上限”或“环闭合”作为拒绝充氧的条件。也就是说，按当前 1.21.1 源码，它实际计算的是**机器可达、上限 6000 的服务体积**，而不是返回一个严格的 `SEALED/OPEN` 布尔证明。游戏内的使用说明说“应放在完全密封的结构里”，但算法本身并不把这个当作前置断言。

**内存/性能特征：**

- `PlanetHandler` 用一个 `HashMap<BlockPos, PlanetData>` 保存每个氧气/温度/重力偏离行星默认值的位置；key 是装箱 `BlockPos`，value 是 `PlanetData` 对象。这个 map 还是存档数据的一部分。
- 每台 distributor 自己还有一个 `HashSet<BlockPos> lastDistributedBlocks`。因此每格不仅是数值，还至少伴随多个 Java 对象、HashMap/HashSet 节点。
- 每 5 秒最多扫 6000 格，且全在同一次 `serverTick` 中完成，属于“周期性峰值型”开销；两次刷新之间，改洞后的判定最多可能滞后一个刷新周期。

### 3.3 Create: Northstar Redux：按 tick 分片的逐面 BFS

`OxygenSealerBlockEntity.tick()` 每 tick 调 `sealer.processSeal(...)`。`ProgressiveBlockSealer`：

- 用 `LongArrayFIFOQueue` 作为 BFS 队列，`Long2LongOpenHashMap visited` 同时记录父指针，用于画漏气路径。
- 从 sealer 起点（或指定方向相邻格）开始，对六个方向做面遮挡检查 `isAirOccluded`。它检查两面：当前格朝该方向的面、邻格朝反方向的面；此外还尊重 `SealableBlock` 和方块 Face shape。它也处理树叶等可透标签。
- 默认每 tick 最多出队检查 128 格（`sealerBaseCheckBlocksPerTick`），绝对上限 4096（`sealerMaxCheckedBlocksPerTick`）；一次完整搜索可以跨多个 tick 继续。完成后等 `checkDelay=20` tick 再开始下一次。
- 搜索完成时：`hasLeak = !queue.isEmpty() || visited.size() > maximumSealed`。也就是说**队列没走完或超出容积上限都算 leak**，不会把超出的那一块当密封。
- 若密封成功，把 `visited` 的 key 全部复制进 `sealedBlocks`（fastutil `LongOpenHashSet`）。`isSealed` 就是查这个集合。
- 默认氧气 sealer 的容量上限为 `oxygenSealerBlocksPerRpm = 16` × 转速绝对值；移动 contraption 默认上限 `oxygenSealerMaxContraptionSealed=4096`。Create 的活动装置由 `MovingOxygenSealer` 在 contraption 的局部世界里跑同一算法。

它比 Ad Astra 更严格遵守“完整遍历且不超上限才算密封”，但仍是**每个 sealer 各自保存一份 `sealedBlocks`**；多个 sealer 覆盖同一片空气会重复保存/重复扫描。它是时间平滑（分片）而不是像 Ad Astra 那样一次扫完。

---

## 4. 根本性区别

### 4.1 问题定义不同：局部氧气服务范围 vs 全局密封判定

模组算法必须从**某个制氧机**出发。若房间里没有机器，或被机器到不了，它们没有“这个空气格是否密封”的全局答案。它们的体积也被游戏平衡/性能上限约束（Ad Astra 6000 格、Northstar 按 RPM、Galacticraft 检查预算）。

Starbeam 不绑定制氧机。它对整个有限区域建立常驻的 A 集、群、每格父子方向、群边界缓存，可以回答任意位置的查询，也可列出所有群。理论上一个区域内可有很多互不相连的房间，且不需要逐个给房间放机器。

### 4.2 算法范式不同：反复全量 BFS vs 预计算 + 增量动态连通

普通模组是**每次重新从源点 flood fill / BFS 整片区域**。它们需要这样做，因为面向的是放置机器后局部求服务体积，而且方块形状判定复杂、编辑事件未必全接。

Starbeam 先维持一份“可通行且六向撞屏障”的 A 集，再把 A 的六连通分量当作群，用每格 3-bit 父方向和每群边界缓存来增量维护。普通单格改动不需要遍历整间房；它只重算六条轴射线上的候选，然后做局部树切/接触闭包/合并。

所以 Starbeam 在**持续、大量、单格编辑**的场景有数量级上的算法优势；但这不是“同一算法常数优化”，而是把问题从“按次重算”改成了“维护状态索引”。

### 4.3 几何语义不同：按面判定 vs 整格二元判定

- Galacticraft、Ad Astra、Northstar 都检查碰撞形状或面遮挡：半砖、楼梯、栅栏、门、树叶、特殊模组方块可以**某些面密封、某些面不密封**，或者能被空气穿透。
- Starbeam 的分类是**一格一个 BARRIER/PASSABLE**，没有“这格朝 +Y 封、朝 +X 不封”的模型；`BlockStateOracle` 的入参也只有坐标和材质，无法按来向给不同答案。它把方块抽象成格子，这是它能使用紧凑的 64 位值和简单 6 邻接的前提，也是它的语义代价。
- 因此，在“精确模拟方块形状接触面”这个维度，普通模组不是被 Starbeam 碾压，而是更丰富。
- Starbeam 可以把“未知模组透明方块”默认当屏障，或额外配置/自定义 oracle；但这需要维护策略，不是自动理解碰撞形状。

### 4.4 更新时机不同：定时快照 vs 每批增量

- Galacticraft 有 cooldown 和预算，Ad Astra 每 5 秒重算一次，Northstar 跨 tick 分片并在完成后等 1 秒。它们更接近“经过一段时间后重新收敛”。
- Starbeam 有事件桥：下一 tick 汇总实际改动，worker 应用变化并发布新 revision。查询在未追上时明确返回 PENDING，不会拿旧状态当 Current。
- 代价是 Starbeam 必须能拿到所有世界改动（Bukkit 事件、CoreProtect 桥、外部插件的 `notifyBlockChanged(s)`），否则索引可能落后；模组的定时全量重扫天生会看到最新世界，不依赖细粒度通知。

### 4.5 性能优化重点不同：把成本摊平 vs 把成本移除

- 模组的核心工程手段是**限制上限 + 分片/降频 + 局部服务范围**：Ad Astra 一次最多 6000 格、5 秒一次；Northstar 每 tick 只做一部分；Galacticraft 有检查预算与 cooldown。这像“把一次大扫除分摊/限制住”，不会消除每次重扫的 O(房间体积) 工作。
- Starbeam 的核心是**不重扫**：只处理被改动影响到的候选、只修受影响的树分支、复用缓存。它做的是 `O(受影响部分)` 的局部更新；只有超大删除/异常才付全量 O(N) 的账。

---

## 5. 逐项比较：速度、内存、冷启动、热加载、范围

### 5.1 运算速度

| 口径 | Starbeam | 普通太空模组 | 判断 |
|---|---|---|---|
| 单格编辑后的计算 | 局部候选 + 树/接触修复；200³ 壳普通单格约 0.2–0.5 ms，实机玻璃房 worker p50 约 0.067 ms | 不按编辑做增量；等下一次周期扫描，按整片体积 BFS | 面向频繁编辑和大空间时，Starbeam 是原则性优势（更少的工作量，不只是更快常量） |
| 最坏单次 | 7.7M A 大破壳仍需约 160–350 ms；整域重建可达秒级；缓存失效后首次大群查询约 20 ms | 受上限约束；Ad Astra 一次 6000 格洪泛，Northstar 4096/tick 上限，GC 有检查预算/超限等待 | Starbeam 的最坏情况存在且可能比模组单次更重；并不是所有输入都更快 |
| 空闲时 CPU | 无变化就无事可做；不靠每 tick 全扫维持状态 | Ad Astra/GC/Northstar 活跃时都会周期性重新扫描 | Starbeam 在长期空闲上通常更省，但这是事件驱动架构的结果 |
| 查询 | 读二值 map/A 索引/群缓存；SEALED 缓存命中可到微秒级 | Ad Astra 是 HashMap 查询；GC 看世界方块/缓存；Northstar 是 LongHashSet contains | 都是 O(1) 量级，没有明显赢家；Starbeam 的优势是通用查询和 freshness，不是查询本身更快 |
| 改动可见延迟 | 下一 tick 事件 + worker 完成即可 Current | Ad Astra 最长等一个 100 tick 刷新；Northstar 等周期加跨 tick 完成；GC 有 cooldown/边检查 | 对需要及时门禁/UI 的系统，Starbeam 明显更好 |

这些是静态推导；我们没有在同一台机器、同一区域上给模组和 Starbeam 跑对比基准，因此不应编造“快多少倍”的数字。Starbeam 的已有数字也主要来自它自己的引擎基准和 Jupiter 实机记录。

### 5.2 内存

**Starbeam 不是任何情况下都更省。** 它是“用固定常驻内存换更新速度”：

- 地图本身：当前 192×256×192 区域的轴极值摘要约 528 KiB，另加页状态和页位图；固定元数据在 1–2 MiB 量级。
- A 索引：稠密页是 16³ 页，`long[4096]` 32 KiB 加 4 KiB 边贡献缓存，共约 36 KiB/页；成员表还要 8 B/A。它的优势是连续、紧凑、无每格对象。
- 项目记录 200³ 实心壳（A=7,762,392）操作后的 JVM used heap 约 233–241 MB。这是一个很大的空间，不是“零内存”。
- 理论极端：1024³ 若每个 16³ 页都稠密，仅 262,144 页 × 36 KiB ≈ **9 GiB**，还未算成员表、数组对象等；所以“支持到 1024³”是尺寸上限，不代表 1024³ 的任意高密度形状都能塞进 2 GB 堆。

**模组：**

- Galacticraft 的长期氧气状态落在世界的可呼吸空气方块里；扫描时用对象列表和检查桶，成本随当前扫描体积/预算变。没有全局 A 群。
- Ad Astra 的每位置状态是装箱 `BlockPos` + `PlanetData` + HashMap 节点，并有额外的 `HashSet<BlockPos>`；对象开销高，但只覆盖本模组实际分配过的位置，单机 6000 格规模受控。若没装满，内存可能比 Starbeam 整个 9M 格区域的常驻元数据小。
- Northstar 用 fastutil 原始长整型集合，单格比 Ad Astra 紧凑；但每个 sealer 各存一份 `sealedBlocks`，多个 sealer 或大片区域有重复。
- 因此：**小房间/只跑一两台机器时，模组很可能更省；大空间、多群、全图查询时，Starbeam 的每格紧凑表示和共享群结构才显出优势。**“内存上位替代”不成立。

### 5.3 冷启动

- 模组没有“必须先扫完整个 192×256×192 区域才能回答”的全局门槛。启动时不会为了气密性全图建立 A 群；通常是 sealer 机器开始工作后才在附近按预算/分片扫。对服务器总启动时间，模组通常更轻。
- Starbeam 要先把区域基线完整扫出来并建立 A/群索引；项目记录某次 Jupiter 192×256×192 冷扫描约 8.55 秒，且是主线程同步。地图再大可能触发 Watchdog；因此它默认限制区域尺寸和懒加载/预加载。
- 结论：**冷启动模组胜，Starbeam 在冷启动上不是上位替代，而是用较重的启动换运行时增量能力。**

### 5.4 热加载 / 已经算过的状态恢复

- Starbeam 有独立的 `.sbm` 星图归档和群存档，可在一组校验通过后跳过世界全扫。文档记录过 2666 A 的稀疏岛存档恢复/重载约 27 ms，说明“有合法归档”时恢复可以很快；但归档受 world/origin/size/policy 等约束，变更策略或强制 rescan 仍要走冷启动成本。
- 普通模组没有“全局可恢复的气密索引”；它们本来就不建立这份索引。Ad Astra 的氧气/温度/重力位置表会持久化到存档；Northstar 的密封集合在加载后要重新扫描；GC 的氧气方块本身在世界存档里。因此“warm-load 谁更快”不是同一种状态之间的比较：Starbeam 是在恢复自己昂贵的全局派生索引，模组是直接没有这个前置状态。
- 结论：**如果问题是你有一个大规模 Starbeam 区域并频繁重启，它的归档恢复是明显的架构优势；但不能说它在冷/热启动上全面碾压模组。**

### 5.5 能判定的范围

| 维度 | Starbeam | 普通模组 |
|---|---|---|
| 空间范围 | 每个区域每轴 16–1024；多个独立区域/岛；全区域常驻；可查询任意位置 | 受机器服务体积上限：Ad Astra 默认 6000 格；Northstar 16×RPM、移动装置默认 4096；GC 受检查预算 |
| 房间数量 | 同一区域可有任意多个互不相连的 A 群；统一索引 | 一般都是每个机器一份可达区域；没有全局“列出所有群”的概念 |
| 机器依赖 | 不依赖制氧机；纯几何查询 | 从制氧机/排气口开始；离机器太远或没有机器就没有服务覆盖 |
| 单格/整块采样 | 按整格二值 PASSABLE/BARRIER | 按碰撞形状、方向面和方块标签，可区分半砖等部分密封面 |
| 活动结构 | 固定世界坐标区域；没有活动 contraption 跟随 | Northstar 支持 Create contraption；GC 的氧气世界方块也随世界存在 |
| 物理/玩法 | 只判几何密封，不产氧、不耗氧、不算温度/重力/辐射/压力 | 氧气生产、存储、消耗、宇航服、温度、重力、破封气流等整套玩法 |
| 平台 | Paper 1.20.1 插件 API | Forge/NeoForge 等模组平台 |
| 结果稳健性 | 明确当前/过期/待定；查询可拿 PENDING，不把旧答案当 Current | 周期扫描结果，改洞后在下一周期前可能仍是旧状态 |

所以范围维度也是分裂的：**Starbeam 在空间跨度、任意位置查询、全局多群管理上更强；在几何精细度和玩法集成上模组更强。**

---

## 6. 它算“全方位上位替代”吗？

**不算。** 更准确的定位是：

- 如果你要的是一个 **Paper 服务器上的通用、可编程、全区域、实时、多群气密判定引擎**，且能维护区域基线、保证方块改动进入事件/通知通道，Starbeam 的设计比普通太空模组的周期性局部 BFS 高一个层次。
- 如果你要的是 **原版/模组整合包里的太空生存氧气玩法**，普通模组的以下能力不是 Starbeam 的强项：
  1. 只装模组即可在 Forge/NeoForge 世界工作，不需要 Paper 插件基建；
  2. 自动理解半砖、楼梯、门、栅栏、模组方块碰撞形状的逐面密封；
  3. 氧气生成/消耗、宇航服、温度、重力、爆裂气流、移动 contraption 等玩法状态；
  4. 没有全局冷启动成本，服务器启动不会被整合同步扫描拖住。
- 反过来，Starbeam 的以下优势是这些模组算法从结构上不具备的：
  1. 单格编辑只维护局部索引，不重跑一个房间的 flood fill；
  2. 一次维护可查询整片区域所有密封群，不靠给每间房去放机器；
  3. 数百万 A 格的单体大空间能做，模组的服务体积上限通常只到千格级；
  4. 新版 runtime 的 PENDING/revision 语义，可作门禁类逻辑的可靠输入；
  5. 性能/归档/区域 API 等完整的工程化外围。

因此准确说法是：**Starbeam 在“全区域动态密封判定的引擎能力”上是普通模组算法的架构级升级；但不是在内存、冷启动、几何真实度、平台兼容性和游戏玩法上全面替代。** 它更像把“气密判定”从模组的氧气机器内部逻辑里抽出来，做成独立的索引和 API，两者并不是一组同职责模块。

---

## 7. 主要源码证据

### Starbeam

- `starbeam-engine/src/main/java/dev/starbeam/engine/BinaryStarMap.java`：`columnMask` 625–637、`allSixHit` 644–664、`setBarrier` 473–533
- `.../AIndex.java`：20–28（页局部稠密/稀疏）、134–212（promote/forceDense）
- `.../SealEngine.java`：726–878（`applyChanges`）、893–935（射线候选）、318–355（`isOpen` 缓存）、1953–2112（树切/接触）、2449–2598（新增/合并）、3030–3231（R0 BFS）
- `.../runtime/StarbeamRuntime.java`：226–257（提交/队列）、318–415（worker）、425–483（freshness gate）
- `starbeam-paper/.../StarbeamListener.java`：55–109（tick 汇总/比较）
- `starbeam/README.md`、`IMPLEMENTATION.md`、`GLASS_HOUSE_AUDIT.md`、`SHAPE_BENCH.md`：项目自带性能与审计数字

### Galacticraft

- `Galacticraft/src/main/java/micdoodle8/mods/galacticraft/core/oxygen/ThreadFindSeal.java`：70–104（构造即同步 check）、130–166（初始层）、522–626（逐面 BFS）
- `.../tile/TileEntityOxygenSealer.java`：102–116（1250 检查）、150–180（周期触发）
- `.../oxygen/OxygenPressureProtocol.java`：78–139（逐面可封性/材质/部分方块）

### Ad Astra

- `Ad-Astra/src/main/java/earth/terrarium/adastra/common/utils/floodfill/FloodFill3D.java`：25–53（可通行谓词）、55–84（洪水填充）
- `.../blockentities/machines/OxygenDistributorBlockEntity.java`：115–181（每 100 tick 洪泛、设置氧气）
- `.../config/MachineConfig.java`：89–102（6000、100 tick）
- `.../handlers/PlanetHandler.java`：19–60（HashMap 存储/保存）、67–105（查询/设置）
- `.../api/systems/PlanetData.java`：9–89（每位置对象及打包字段）

### Northstar Redux

- `Northstar-Redux/src/main/java/com/lightning/northstar/world/sealer/ProgressiveBlockSealer.java`：65–181（分片 BFS、上限、完成判定）、184–211（hasLeak/替换 sealedBlocks）、229–240（逐面遮挡）
- `.../block/tech/oxygen_sealer/OxygenSealerBlockEntity.java`：89–151（每 tick 处理、sealed 查询）
- `.../config/ServerConfig.java`：51–59（128/tick、4096/tick、20 tick delay、16 blocks/RPM、移动装置 4096）
- `.../world/oxygen/OxygenTrackingSealer.java`：21–82（消费者/耗氧统计）
- `.../block/tech/oxygen_sealer/MovingOxygenSealer.java`：33–67（活动 contraption）

### 固定版本的外部链接

- Galacticraft (GTNH) `ThreadFindSeal.java`: <https://github.com/GTNewHorizons/Galacticraft/blob/4cbe3c5599c3b1ed2d4287764ee2f09a23238349/src/main/java/micdoodle8/mods/galacticraft/core/oxygen/ThreadFindSeal.java>
- Galacticraft (GTNH) `TileEntityOxygenSealer.java`: <https://github.com/GTNewHorizons/Galacticraft/blob/4cbe3c5599c3b1ed2d4287764ee2f09a23238349/src/main/java/micdoodle8/mods/galacticraft/core/tile/TileEntityOxygenSealer.java>
- Ad Astra `FloodFill3D.java`: <https://github.com/terrarium-earth/Ad-Astra/blob/45abf0ec05ea837c3df457f42ae440b6675e9cf0/src/main/java/earth/terrarium/adastra/common/utils/floodfill/FloodFill3D.java>
- Ad Astra `OxygenDistributorBlockEntity.java`: <https://github.com/terrarium-earth/Ad-Astra/blob/45abf0ec05ea837c3df457f42ae440b6675e9cf0/src/main/java/earth/terrarium/adastra/common/blockentities/machines/OxygenDistributorBlockEntity.java>
- Ad Astra `PlanetHandler.java`: <https://github.com/terrarium-earth/Ad-Astra/blob/45abf0ec05ea837c3df457f42ae440b6675e9cf0/src/main/java/earth/terrarium/adastra/common/handlers/PlanetHandler.java>
- Northstar Redux `ProgressiveBlockSealer.java`: <https://github.com/Astronauts-of-Create/Northstar-Redux/blob/5c32a58b66e6910f83339cdd0456cb94b8f73bbc/src/main/java/com/lightning/northstar/world/sealer/ProgressiveBlockSealer.java>
- Northstar Redux `ServerConfig.java`: <https://github.com/Astronauts-of-Create/Northstar-Redux/blob/5c32a58b66e6910f83339cdd0456cb94b8f73bbc/src/main/java/com/lightning/northstar/config/ServerConfig.java>
