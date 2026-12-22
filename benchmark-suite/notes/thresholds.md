# 气密判定“继续阈值 / cap”核对：GC5 · Northstar · Ad Astra · beyond-oxygen

> 2026-12-20，子 agent `mod-fetch`。目的：核对四个模组**真实生效**的气密/氧气体量上限来自哪里、能否配置、如何把**比较用**上限放松到 8,000,000。
> 方法：以上游源码为准（版本/commit 见各节），并用下载到的 jar 字节码交叉核对关键常量和默认值；**本轮没有启动任何服务端**。除特别说明外路径相对 `benchmark-suite/`。
> **这些 8,000,000 是“比较用放松阈值”，不是默认玩法值**；各模组默认值见 §0 与 §5。kernel 的 relaxed 端口统一设为 8,000,000；live 端能否达到同一数字见 §5。

## 0. 速查表

| 模组（版本） | 默认实际生效 cap | 配置项 / 配置文件 | 能否纯配置到 8,000,000 | 备注 |
|---|---|---|---|---|
| **GC5** 5.0.0-prealpha+733 | 单 sealer **1024** 格；同空间合并后 **1024 × 合并 sealer 数** | **没有生效的配置**。`config/galacticraft.json` 的 `maxSealingPower` 是**死配置**（只被配置界面/读写逻辑引用，`SealerManager` 不读） | **不能**。需改源码重建（或 7813 个 sealer 合并，不现实） | `SealerManager.java:64` `private static final double MAX_SEALER_VOLUME = 1024;`（编译期常量，jar 字节码也是 `1024.0d`） |
| **Northstar Redux** 0.6.6+1.20.1 | `16 × |speed|`；256 RPM ⇒ **4096**（16 RPM ⇒ 256） | `world/serverconfig/northstar-server.toml`：`[sealer.oxygen] blocksPerRpm`（默认 16）；每 tick 预算/延迟见 §2.2 | **能**：`blocksPerRpm = 31250` + 创意马达 256 RPM ⇒ **恰好 8,000,000**（**已改**，见 §2.3） | `maxContraptionSealed=4096` 只用于 contraption（移动）sealer，不是静态房间 cap |
| **Ad Astra** 1.16.26 NeoForge 1.21.1 | **6000**（`maxDistributionBlocks`） | `config/ad_astra.jsonc`，Resourceful Config：`maxDistributionBlocks`、`distributionRefreshRate`（默认 100 ticks = 5 s） | **能**（int 无范围校验）：设 `"maxDistributionBlocks": 8000000` | 达到上限只是截断（不报 leak）；8M 时内存/主线程开销极大（未实机验证） |
| **beyond-oxygen** 0.12.6（commit 8678f0f） | `LIMIT = max(2048, ventRange)`，默认 **2048** | `config/beyond_oxygen-common.toml`：`ventRange`（默认 2048） | **能**：`ventRange = 8000000`（注意边界：`>= LIMIT` 即失败，8M 格恰好不密封；若要 8M 格通过需 `8000001`） | bake 路径没有其它体积 cap；单次同步整间 BFS，无每 tick 预算项 |

---

## 1. Galacticraft 5（Fabric 1.21.1，build 733，commit `b9f02c4793`）

### 1.1 源码来源与核对方式
- `downloads/galacticraft5/Galacticraft-5.0.0-prealpha+733.jar` 的 `META-INF/MANIFEST.MF`：`Implementation-Timestamp: 2026-12-19T11:06:22.829165744Z`。
- GitHub `TeamGalacticraft/Galacticraft` `main` 上该时刻之前最后一个 commit 是 **`b9f02c4793f91b5deaab3fd685855923a58bfc4e`**（2026-12-19T11:05:07Z；与审计 pinned `b9f02c4` 相同）。
- 本轮抓取该 commit 的源码到 `downloads/_meta/gc5-src/`：`SealerManager.java`、`OxygenSealerBlockEntity.java`、`Config.java`、`ConfigImpl.java`、`GCConfigUtil.java`、`Galacticraft.java`（原始 URL 形式：`https://raw.githubusercontent.com/TeamGalacticraft/Galacticraft/<commit>/src/main/java/...`）。
- 另对 jar 全部 class 做了字符串/字节码核对（见下），结论与源码一致。

### 1.2 `MAX_SEALER_VOLUME` 是 static final 吗？——是（而且是 `double`）
`downloads/_meta/gc5-src/SealerManager.java`（= 上游 `src/main/java/dev/galacticraft/mod/machine/SealerManager.java`）：

```java
64:    private static final double MAX_SEALER_VOLUME = 1024;
...
125:                // If the space has become too large to fill, stop performing flood fill
126:                if (spaceToSeal.blocksToSeal.size() > spaceToSeal.sealers.size() * MAX_SEALER_VOLUME) break;
127:            }
128:            spacesToSeal.add(spaceToSeal);
```
- `private static final double`，初值 `1024`。它是**编译期常量（constant variable）**：javac 会把 `1024.0d` 内联到使用点。对 jar 内 `dev/galacticraft/mod/machine/SealerManager.class` 做 `javap -p -c`，`updateSealedBlocks` 里比较前的字节码是 `ldc2_w #24 // double 1024.0d` → `dmul`，字段本身 `private static final double MAX_SEALER_VOLUME` 也还在。**没有配置读取、没有 setter、不是运行时字段**；改 `config/galacticraft.json` 不会影响它，反射改 static final（还要考虑内联）也不可行/不可靠。
- 阈值语义：`blocksToSeal` 只统计可通行格（`SEALABLE` 跳过 L98；完整碰撞且非 `UNSEALABLE` 跳过 L99；非完整方块 TODO）；`willSealSucceed() = floodFillQueue.isEmpty()`（L50–52）。BFS 在加入新格后检查 `size > sealers × 1024` → 超限即 `break`（队列非空 → 失败）。因此**成功条件：该空间可通行格 ≤ 1024 × 合并 sealer 数**（恰好等于预算可以通过；预算 +1 就失败）。检查周期 `SEAL_CHECK_TIME = 20`（`OxygenSealerBlockEntity.java:62`，`SealerManager.tick()` L66–71 每 20 game tick 才调 `updateSealedBlocks`）。

### 1.3 `maxSealingPower` 配置是否真被使用？——**没有被使用（死配置）**
- 声明：`Config.java:66` `long maxSealingPower();`
- 默认值：`ConfigImpl.java:81` `private long maxSealingPower = 1024;`；getter L295–297；setter L299–301；配置界面（Cloth Config）注册 L830–838（`Translations.Config.MAX_SEALING_POWER`，英文 lang `config.galacticraft.machines.max_sealing_power = Maximum Sealing Power`）。
- **配置文件/键**：`config/galacticraft.json`（`Galacticraft.java:66`：`new ConfigImpl(FabricLoader.getInstance().getConfigDir().resolve("galacticraft.json").toFile())`；JSON 字段名即 `maxSealingPower`）。
- 核对 jar 中**所有** class 的常量池字符串：`maxSealingPower` 仅出现在 `dev/galacticraft/mod/api/config/Config.class`、`dev/galacticraft/mod/config/ConfigImpl.class`、`dev/galacticraft/mod/config/ConfigImpl$ConfigScreen.class`；`setMaxSealingPower` 也只在后两者。**`SealerManager` 与 `OxygenSealerBlockEntity` 都不引用它**；`SealerManager.updateSealedBlocks` 只用 `MAX_SEALER_VOLUME` 常量。
- 结论：把 `config/galacticraft.json` 的 `maxSealingPower` 改成 8000000，只会改存档/界面显示的数值，**不会改变实际 cap**。它就是历史遗留/未接线的配置项。

### 1.4 多 sealer 合并预算怎么算？
`SealerManager.updateSealedBlocks()`（L84–129）：
- 每个通过前置条件的 sealer（`hasEnergy`、`hasOxygen`、`!isBlocked`，L87–89）新建一个 `SpaceToSeal`，从 `pos.offset(0,1,0)`（sealer 正上方）开始普通 FIFO BFS。
- 当某次 BFS 新加入的格 `pos` 已经属于 `spacesToSeal` 中另一个 `otherSpace.blocksToSeal` 时：`spaceToSeal.sealers.addAll(otherSpace.sealers); blocksToSeal.addAll(otherSpace.blocksToSeal); floodFillQueue.addAll(otherSpace.floodFillQueue); spacesToSeal.remove(otherSpace)`（L104–116）。若 `otherSpace` 当时已经“完成且成功”（队列为空，`willAlreadySeal`），则清空自己的队列、直接视为成功（L117–123；即两空间已连通，合并后无需继续 BFS）。
- 预算判断在 L126：`spaceToSeal.blocksToSeal.size() > spaceToSeal.sealers.size() * MAX_SEALER_VOLUME`。合并后 `sealers.size()` 变大，预算从 `1024×k` 变成 `1024×(k1+k2+…)`。所以**预算 = 1024 × 最终合并到同一 SpaceToSeal 的 sealer 数**；最终对空间内每个 sealer 调 `setSealed(willSealSucceed())`，成功的空间内所有 `blocksToSeal` 才写 `setBreathable(true)`（L133–141）。
- 多 sealer 的**重要限制**（决定“加 sealer 扩 cap”是否可靠）：
  1. 合并只发生在“先跑的 BFS 触到另一个空间已认领的格”时；如果第一个 sealer 在摸到第二个 sealer 的区域之前就达到自己的 `1024 × 当前sealer数` 预算而 `break`，就来不及合并 → 两个空间各自独立、都可能失败。两个 sealer 在同一条走廊/同空间里一般能合并，但**不保证**每个布局都能在预算内相遇。
  2. `sealers` 是 `HashMap<BlockPos, OxygenSealerBlockEntity>`（L57），遍历顺序不确定（L85）→ 合并先后/结果可能随放置顺序变化。
  3. 每个参与 sealer 都必须 `hasEnergy && hasOxygen && !isBlocked` 才会进入 BFS（L87–89）；`blocked` = sealer 正上方不是空气（`OxygenSealerBlockEntity.java:133–137`）；`hasEnergy`/`hasOxygen` 由 `tick()` L118–137 设置。
  4. 合并成功后上限变成 `1024×N`，但 BFS 不再是单份：每个 sealer 起点各自扫描，合并时还 `addAll` 队列，工作量/重复扫描增加。
- 例子：2 个能合并的 sealer → 2048；4 个 → 4096。

### 1.5 要把 GC5 实际 cap 提到 8,000,000 怎么办？
- **纯配置：做不到。** `maxSealingPower` 是死配置，`MAX_SEALER_VOLUME` 是编译期常量。
- **方案 A（推荐，唯一实用的 8M 路线）**：改源码并重建 mod jar：
  - 在 `SealerManager.java` 把 L64 的常量改大（例如 `private static final double MAX_SEALER_VOLUME = 8_000_000;`），或更好：在 L126 改为读取 `Galacticraft.CONFIG.maxSealingPower()`（同步要把默认值调大/加 clamp）。注意 L126 的 `1024.0d` 可能已被内联，必须改 `SealerManager` 源文件本身并重新编译，而不是只改 Config/配置。
  - 用 Galacticraft 的 Fabric Loom/Gradle 构建出替换 jar（源码 commit `b9f02c4` + 上述修改），替换 `servers/fabric-gc5/mods/Galacticraft-5.0.0-prealpha+733.jar`（以及 `downloads/galacticraft5/` 的原件备份/清单登记）。这是代码修改 + 重新构建，不是配置开关。
  - 理论替代：Mixin/字节码 patch `SealerManager.updateSealedBlocks` 的比较常量（本质仍是改代码，不是配置；且 `ldc2_w` 需 `@ModifyConstant` 类 mixin 或重写方法）。
- **方案 B（不改代码，用多 sealer）**：需要至少 `ceil(8,000,000 / 1024) = 7813` 个 sealer 在同一合并空间内（`1024×7813 = 8,000,512`）。要求它们都满足能量+氧气+未堵塞、且 BFS 都能在预算内互相合并；实际不可行（放置/供能/供氧/性能都不现实），只作为理论上限说明。
- kernel 的 `Gc5Runner` 是独立移植（`harness/src/main/java/bench/Gc5Runner.java:24` 另有 `static final int MAX_SEALER_VOLUME = 1024`），relaxed 端口要把该常量改成 8,000,000，但这**不会**改变真实 GC5 jar 的 cap；写报告时要把“kernel relaxed=8M”与“live GC5=1024×N（未重建）”分开标注。
- 与 GC5 live 相关的其它默认值（供对照）：每 20 tick 全量重扫；单 sealer 每次最多 1024 格（超限 `break` 时 `blocksToSeal` 已有 `1024×k + 1` 格即停）；`hasOxygen` 只看氧气罐非空（`OxygenSealerBlockEntity.java:127-131`）；`hasEnergy` 只看能否抽出 `oxygenSealerEnergyConsumptionRate`（L120-124）；该字段在 `ConfigImpl.java:79` 初始化为 `Constant.Energy.T1_MACHINE_ENERGY_USAGE`，jar 内 `Constant$Energy` 常量值为 **100**（注意 `ConfigImpl$ConfigScreen` 的 `setDefaultValue(10)` 与字段默认值不一致，仅影响界面“重置”默认，实际初始字段值以 100 为准，且会被 `config/galacticraft.json` 覆盖）。这些不是 cap，但决定 sealer 是否参与 BFS。

---

## 2. Northstar Redux 0.6.6+1.20.1（Forge 1.20.1）

### 2.1 源码与当前配置
- 源码：官方 Modrinth sources `downloads/northstar/Northstar-0.6.6+1.20.1-sources.jar`，解出的相关文件在 `downloads/_meta/ns066-src/`：`ServerConfig.java`、`NorthstarConfigs.java`、`ProgressiveBlockSealer.java`、`OxygenTrackingSealer.java`、`OxygenSealerBlockEntity.java`。审计目录里的 `starbeam-space-algorithm-audit/Northstar-Redux` 是较早的 `5c32a58` 快照，算法/默认值相同，但**下面行号以 0.6.6 官方 sources 为准**。
- 配置类：`ServerConfig extends Create 的 ConfigBase`，`getName()` 返回 `"server"` → 世界级服务器配置 **`servers/forge-northstar/world/serverconfig/northstar-server.toml`**。
- **当前值**（2026-12-20 实读；`blocksPerRpm` 已在本次按 §2.3 修改，其余为默认生成值）：

| TOML 段 / 键 | 当前值 | Java 定义（`ServerConfig.java`） | 实际用途 |
|---|---:|---|---|
| `[sealer] baseCheckBlocksPerTick` | **128** | L51 `i(128, 1, ...)` | 每 tick 检查格数**基数**；`updateSeal` 的 `maximumChecked` 基数（L111–113） |
| `[sealer] maxCheckedBlocksPerTick` | **4096** | L52 `i(4096, 1, ...)` | 每 tick 检查数**绝对上限**，用来 clamp（L124、L160） |
| `[sealer] checkDelay` | **20** | L53 `i(20, 1, ...)` | 一次 seal **完成后**到下一次 `beginSeal` 前的空闲 tick 数（L70–72；在开始扫描时写入 `checkCooldown`，扫描结束后才递减） |
| `[sealer.oxygen] blocksPerRpm` | **31250**（原 **16**；本次已改，见 §2.3） | L57 `i(16, 1, "blocksPerRpm")` | **静态 sealer 上限 = `blocksPerRpm × |speed|`**（`OxygenSealerBlockEntity.java:158–160`） |
| `[sealer.oxygen] maxContraptionSealed` | **4096** | L58 `i(4096, 0, ...)` | **只**给移动结构 sealer（`MovingOxygenSealer.java:35`、`OxygenSealerScreen.java:80`）用；静态 `OxygenSealerBlockEntity` 不读它 → 对房间 cap 无关 |
| `[sealer.temperature] blocksPerRpm` / `maxContraptionSealed` | 16 / 4096 | L70–71（另一组） | 温度调节器专用；**不要**把 `[sealer.oxygen]` 的 `blocksPerRpm` 改到这一行（TOML 中两处都叫 `blocksPerRpm`，要按段区分） |
| `[sealer.oxygen] passiveDrain` / `blockActiveDrain` / `entityActiveDrain` | 1e-4 / 0.01 / 0.05 | L59–61 | 耗氧速率（不影响 cap；只影响 `active`） |

- `getMaximumSealedBlocks()`（`OxygenSealerBlockEntity.java:158–160`）：
  ```java
  public int getMaximumSealedBlocks() {
      return (int) (NorthstarConfigs.server().oxygenSealerBlocksPerRpm.get() * Math.abs(speed));
  }
  ```
  若 `speed == 0` 则上限 0（`ProgressiveBlockSealer.updateSeal` 的 `while (... && visited.size() <= maximumSealed)` 直接不执行）→ 不扫描；`|speed|>0` 即按上式得上限。
- 扫描顺序（`OxygenSealerBlockEntity.java:89–104`）：`super.tick()` 后**先无条件** `sealer.processSeal(level, worldPosition, Direction.UP, getMaximumSealedBlocks())`，之后才检查 `hasLeak` / 氧气 / 过载 / `speed==0`。所以**纯扫描不需要氧气**，只要有非 0 转速（详见 `notes/live-setup.md` §4）。

### 2.2 创意马达最大 RPM 与上限换算
- Create 6.0.8：`downloads/_meta/create608-CreativeMotorBlockEntity.java`（取自 Create 仓库 commit `1a1a9a2819b4f89f78caec41b55ed8cb222fa24b`，即 Create 6.0.8 的 Git-Hash）：
  - L32–33：`DEFAULT_SPEED = 16`，`MAX_SPEED = 256`；
  - L45–49：`generatedSpeed.between(-max, max)`，默认 16；NBT 键 `ScrollValue`；`getGeneratedSpeed()`（L63–66）把值按 `facing` 转成网络转速。
  - 因此**单个创意马达的合法最大转速为 256 RPM**（`ScrollValue = ±256`；默认 16）。`OxygenSealerBlockEntity` 的 `speed` 等于所在 kinetic network 的转速（实测：马达 `ScrollValue=256`、`facing=west` → 马达 `Speed:-256.0f`；sealer 连上网络后 `Speed` 相应为 ±256）。
- 默认配置的 cap：`16 × 256 = 4096`（256 RPM）；`16 × 16 = 256`（默认马达 16 RPM）。
- **提高到 8,000,000 的配置**：`blocksPerRpm = 31250`，配 `ScrollValue = 256` → `31250 × 256 = 8,000,000`（整数精确；float 也可精确表示）。若想用其它 RPM：`blocksPerRpm = ceil(8,000,000 / RPM)`；例如 `32000` 配 256 → 8,192,000。低于 256 的 RPM 下上限线性变小（31250 配 128 → 4,000,000；配 64 → 2,000,000；配 16 → 500,000）。
- 对比：Create 6 的“creative motor”方块 ID 是 `create:creative_motor`（`create:motor` 只是 BE id，不是方块 ID）；`ScrollValue` 改后需重载 BE 才生效——实测细节见 `notes/live-setup.md` §4。

### 2.3 本次对 Northstar 实机配置的修改（已做，留备份）
- 文件：`servers/forge-northstar/world/serverconfig/northstar-server.toml`
- 备份：`servers/forge-northstar/world/serverconfig/northstar-server.toml.bak-before-8m-20261220`（原始生成文件，`blocksPerRpm = 16`）
- 改动（只动 `[sealer.oxygen]` 的 `blocksPerRpm`，共 1 个值 + 1 行注释）：
  ```diff
   [sealer.oxygen]
  -        blocksPerRpm = 16
  +        # Starbeam relaxed comparison override (2026-12-20): 31250 * 256 RPM = 8,000,000; original was 16; backup: northstar-server.toml.bak-before-8m-20261220
  +        blocksPerRpm = 31250
  ```
  `[sealer.temperature] blocksPerRpm` 仍为 16（第 153 行），`baseCheckBlocksPerTick=128`、`maxCheckedBlocksPerTick=4096`、`checkDelay=20`、`maxContraptionSealed=4096` 均**未动**。
- 未启动服务端；该值在下次启动（或重载配置）时生效。**要恢复默认玩法**：把备份文件复制回 `northstar-server.toml`（或在文件里把 `blocksPerRpm` 改回 16、删掉注释行）。

### 2.4 每 tick 预算 / 延迟是否也要提高？——**默认值下 8M 房间要 52 分钟，必须提高 `baseCheckBlocksPerTick`**
`ProgressiveBlockSealer.java` 的关键逻辑（0.6.6）：
- L111–113：每 tick 的调用 `updateSeal(level, maximumSealed)` 传入 `maximumChecked = sealerBaseCheckBlocksPerTick.get()`（默认 128）。
- L123–124：
  ```java
  maximumSealed += extraCheckedVolume;
  maximumChecked = Math.min(maximumChecked + extraCheckedPerTick, NorthstarConfigs.server().sealerMaxCheckedBlocksPerTick.get());
  ```
  `extraCheckedPerTick`/`extraCheckedVolume` 每次 `beginSeal` 归零（L85–86），只有 BFS 遇到 `SealerExtensionSource` 方块时才累加（L153–160）。**普通空房间没有扩展源 → `extraCheckedPerTick` 恒 0** → 每 tick 实际最多检查 `baseCheckBlocksPerTick` 个（`maximumChecked` 的默认 4096 只是 clamp，不会自动把 128 抬到 4096）。
- L132：`while (!queue.isEmpty() && checked++ < maximumChecked && visited.size() <= maximumSealed)`；`checked` 是出队并处理的**格数**（每个格再看 6 邻居）。
- L173–186：`if (!queue.isEmpty() && (visited.size() + queue.size()) < maximumSealed) return false;` 否则 `onSealComplete(...)`，`hasLeak = !queue.isEmpty() || visited.size() > maximumSealed`。**成功条件：该空间可通行格 ≤ `maximumSealed`**（恰好等于上限可以通过；多 1 格即 leak）。
- L70–72：`if (--checkCooldown <= 0) { checkCooldown = sealerCheckDelay.get(); return !beginSeal(...); }`；完成后 `checkDelay` 个 tick 的冷却才开始下次 `beginSeal`（期间 `updateSeal` 不会再被调用）。

**时间估算（8,000,000 格，无扩展源；每个 tick 20 TPS）：**

| `baseCheckBlocksPerTick` | `maxCheckedBlocksPerTick` | `checkDelay` | 一次完整扫描 tick 数 / 墙钟 | 周期（含冷却） |
|---:|---:|---:|---|---|
| 128（默认） | 4096 | 20 | 62,500 ticks ≈ **3,125 s ≈ 52 分钟** | 62,520 ticks ≈ 52.1 分钟 |
| 1,000 | 4096 | 20 | 8,000 ticks ≈ 400 s ≈ 6.7 分钟 | 8,020 ticks |
| 16,384 | 16,384 | 20 | 489 ticks ≈ 24.5 s | 509 ticks ≈ 25.5 s |
| 131,072 | 131,072 | 20 | 62 ticks ≈ 3.1 s | 82 ticks ≈ 4.1 s |
| 1,000,000 | 8,000,000 | 20 | 8 ticks ≈ 0.4 s | 28 ticks ≈ 1.4 s（8 tick 扫 + 20 tick 等） |
| 1,000,000 | 8,000,000 | 1 | 8 ticks ≈ 0.4 s | 9 ticks ≈ 0.45 s（1 tick 等） |

（注意：若只把 `maxCheckedBlocksPerTick` 提到 8,000,000 而 `baseCheckBlocksPerTick` 仍是 128，对普通房间**没有用**——`maximumChecked = min(128+0, 8000000) = 128`；必须同时抬 `baseCheckBlocksPerTick`，且 `maxCheckedBlocksPerTick ≥ base + extra`。上表是纯计数估算，未计每格世界读取/形状判定的真实耗时。）

**建议（仅当你要实机跑 8M 房间时；我未改这些值）**：在 `[sealer]` 段设
```toml
baseCheckBlocksPerTick = 1000000   # 原 128；一次 8M 扫描约 8 tick
maxCheckedBlocksPerTick = 8000000  # 原 4096；必须 ≥ base（并容纳扩展源增量）
checkDelay = 1                     # 原 20；想要连续重扫时设 1（最小允许值），保留 20 则每轮 8+20=28 tick
```
或保守一些 `baseCheckBlocksPerTick = 131072`、`maxCheckedBlocksPerTick = 131072`（约 3.1 s/次扫描）。

**对算法速度语义的影响（写报告时必须标注）**：
- `blocksPerRpm`（以及 RPM）只决定 **cap / 是否 leak**；`baseCheckBlocksPerTick`、`maxCheckedBlocksPerTick`、`checkDelay` 决定**吞吐/延迟/每 tick 开销**。把 cap 抬到 8M 而保留默认 128/tick，是“同一每 tick 预算、只放松 cap”的对照（与 kernel relaxed 若只改 cap 的口径一致），但实机单次扫描要 52 分钟，不可行。
- 为了实机能在秒级完成而抬 `baseCheckBlocksPerTick` 后，**每 tick 做的世界读取/计算放大~7813 倍，扫描跨越的 tick 数大幅缩短**：测得的“每 tick 耗时/完成延迟”不再与默认 128/tick（或 kernel 128/tick relaxed）可比；只能比**单次完整扫描的总工作量/总耗时**，或明确把它标注为“relaxed cap + raised throughput”的另一种工况。若要对照默认预算，可另跑“默认 128/tick、只测前 N tick”的短测（不要求完成）。
- `checkDelay=20` 造成空闲占比：cap 变大后，扫描耗时长，冷却占比小；抬 `baseCheckBlocksPerTick` 后扫描变短，`checkDelay=20` 的占比变大（上表 8+20=28 tick 中 71% 是冷却）。想保持“完成后 20 tick 再测”的默认语义就别改 `checkDelay`；想测连续重扫成本就设 `checkDelay=1`。
- 大房间的堆：`visited`（`Long2LongOpenHashMap`）、`sealedBlocks`（`LongOpenHashSet`）、`queue`、`updatedBlocks` 等对 8M 格规模要数百 MB 堆；`user_jvm_args.txt` 当前 `-Xmx3G` 可能偏紧（建议 8M 实机用 `-Xmx5G`~`-Xmx6G`；本机 15.7 GB）。`server.properties` 已设 `max-tick-time=-1`（关闭 watchdog），不会因单 tick 过长被杀，但会真实卡服。
- 8M 房间在当前配置下 `blocksPerRpm=31250`、马达 256 RPM → 上限恰 8,000,000；若用默认 `ScrollValue=16` 新放马达，上限只有 500,000 → 会 leak（记得 `data merge` 后重载 BE 或重启）。

---

## 3. Ad Astra 1.16.26（NeoForge 1.21.1）

### 3.1 源码与默认值
- 审计源码：`starbeam-space-algorithm-audit/Ad-Astra`（`terrarium-earth/Ad-Astra`，分支 `1.21.1`，commit `45abf0ec05ea837c3df457f42ae440b6675e9cf0`，见 `source-pins.json`）。
- 下载 jar：`downloads/adastra/adastra-1.21.1-1.16.26-neoforge.jar`。用 `javap -p -c earth.terrarium.adastra.common.config.MachineConfig` 核对 1.16.26 的 `<clinit>`：`sipush 6000` → `maxDistributionBlocks`，`bipush 100` → `distributionRefreshRate`，**与审计源默认值一致**（6000 / 100）。
- `MachineConfig.java`：
  - L8 `@Category("config.ad_astra.machines")`；
  - L88–94 `@ConfigEntry(id="maxDistributionBlocks", type=INTEGER, ...)` `@Comment("The maximum number of blocks that an oxygen distributor and gravity normalizer can distribute to.")` `public static int maxDistributionBlocks = 6000;`
  - L96–102 `@ConfigEntry(id="distributionRefreshRate", type=INTEGER, ...)` `@Comment("The tick rate (20 ticks = 1 second) at which the oxygen distributor and gravity normalizer will recalculate the distribution area.")` `public static int distributionRefreshRate = 100;`
  - **没有** `@ConfigOption.Range` 之类范围限制 → 任何 int 值均可（上限为 int 上限 2,147,483,647）。
- 配置注解：`AdAstraConfig.java:8–15` `@Config(value = "ad_astra", categories = { MachineConfig.class })`。

### 3.2 配置文件 / 键 / 设置 8,000,000
- Ad Astra 用 **Resourceful Config 3.0.11**（`downloads/adastra/resourcefulconfig-neoforge-1.21-3.0.11.jar`）。对 jar 内 `ParsedConfig.getConfigFile()` 的字节码核对：`ModUtils.getConfigPath().resolve(id + ".json")`，若存在旧 `.json` 就用它，否则 `id + ".jsonc"`；`save()` 写 `.jsonc`。`id = "ad_astra"` → 文件为 **`config/ad_astra.jsonc`**（若旧版留下 `config/ad_astra.json` 则优先读它）。
- 类别 key：`JavaConfigParser` 用 `Category.value()` 作为 categories map 的 key，`Writer.writeCategories` 直接用它作 JSON key → 当前 1.16.26 的 `MachineConfig` 类别 key 是 **`"config.ad_astra.machines"`**（旧版 Ad Astra 的 `ad_astra.jsonc` 可能叫 `"cryoFreezer"`；以首次运行为准）。真实范例见社区 modpack 的 [`config/ad_astra.jsonc`](https://git.dgnum.eu/lbailly/modpack-mon-artisanat-modification/raw/branch/main/config/ad_astra.jsonc)（其中 `"maxDistributionBlocks": 6000`、`"distributionRefreshRate": 100` 可确认键名/文件；其顶层类别名是旧格式）。
- 设置方法（1.21.1 的 `ad_astra.jsonc`，在 `"config.ad_astra.machines"` 对象内改；若生成文件的实际类别 key 不同，就改文件里 `maxDistributionBlocks` 的数值）：
  ```jsonc
  "config.ad_astra.machines": {
      ...
      "maxDistributionBlocks": 8000000,
      "distributionRefreshRate": 100
  }
  ```
  - `maxDistributionBlocks`：默认 6000 → 设 **8000000**（int 可接受；等会 `OxygenDistributor` 与 `GravityNormalizer` 共用此值）。
  - `distributionRefreshRate`：默认 **100 ticks（5 秒）**；它是刷新周期（`time % distributionRefreshRate == 0` 才跑），不是 cap。想更频繁重扫可调小（例如 20 = 1 秒，或 100 保持默认）；调小会增加扫描频率（语义变化，需在报告注明）。想放宽 cap 而不改频率就保持 100。
  - **未实际生成/运行该配置**（NeoForge 服务端未装），以上路径/类别 key 来自 Resourceful Config 3.0.11 字节码 + 真实 modpack 文件；第一次启动后以生成的 `config/ad_astra.jsonc` 为准。

### 3.3 代码路径与 8M 可行性
- `downloads/.../Ad-Astra/.../OxygenDistributorBlockEntity.java`（审计源码）：
  - L62 `private int limit = MachineConfig.maxDistributionBlocks;`
  - L129 `if (time % MachineConfig.distributionRefreshRate == 0) tickOxygen(level, pos, state);`
  - L173 `limit = MachineConfig.maxDistributionBlocks;`（每次刷新重新读配置）；
  - L179 `FloodFill3D.run(level, pos.relative(offset), limit, FloodFill3D.TEST_FULL_SEAL, true)`。
- `FloodFill3D.java`（`.../utils/floodfill/FloodFill3D.java`）：
  - L58–59：`LongSet positions = retainOrder ? new LongLinkedOpenHashSet(limit) : ...; LongArrayFIFOQueue queue = new LongArrayFIFOQueue(limit);`（**按 limit 预分配**）
  - L62：`while (!queue.isEmpty() && positions.size() < limit)` → 达到 `limit` 立即停；
  - L77–80：结果装箱成 `LinkedHashSet<BlockPos>`（`BlockPos.of(pos)` 8M 个对象）。
- 结论：**配置层面 8M 可行**（无范围限制；`maxDistributionBlocks = 8000000` 会使 loop 上限为 8M）。但注意：
  1. 达到上限**不报 leak/不失败**：只是截断洪泛，随后仍对已找到的（最多 8M）位置 `OxygenApi.setOxygen(...true)`（`OxygenDistributorBlockEntity.java:181`）。这不是密封证明；
  2. 8M 时 `LongLinkedOpenHashSet(8_000_000)` + `LongArrayFIFOQueue(8_000_000)` 会一次性预分配很大的 long 数组，随后 8M 个装箱 `BlockPos` 放进 `LinkedHashSet`；`OxygenDistributorBlockEntity` 还维护/复制 `lastDistributedBlocks`，`PlanetHandler` 还要逐格写状态。**内存可能需要多 GB 堆**（粗估：仅装箱集合就数百 MB 到 >1GB，视 JVM/对象布局），且在 server tick 内同步执行 → 单 tick 卡顿明显；用 `-Xmx6G` 之类大堆 + `max-tick-time=-1` 才可能跑，未实测。
  3. 通常需要机器处于工作状态（能量+流体）才走 `tickOxygen`（L124–129）；`time % refresh == 0` 才刷新。
- 未做：未启动 NeoForge 服务端、未生成 `ad_astra.jsonc`、未把配置写进任何活动目录（只有 `downloads/adastra/` 的 jar）。

---

## 4. beyond-oxygen 0.12.6（Forge 1.20.1，commit `8678f0f`）

### 4.1 源码来源
- 仓库 `https://github.com/SierraVanguard/beyond-oxygen`，审计 pin `8678f0f`（2025-12-27）；本轮从 codeload 下载 tarball `downloads/_meta/beyond-oxygen-8678f0f.tar.gz` 并解压到 `downloads/_meta/beyond-oxygen-src/beyond-oxygen-8678f0f/`。
- `gradle.properties`：`mod_id=beyond_oxygen`、`mod_version=0.12.6`、MC 1.20.1、Forge 47.4.0。**工作区没有 beyond-oxygen 的发布 jar/服务端**（未下载/未安装），以下为上游源码核对。

### 4.2 `ventRange` 的配置键/文件/结构
- `src/main/java/com/sierravanguard/beyond_oxygen/BOConfig.java`：
  - L24–54：`ForgeConfigSpec.Builder builder = new ForgeConfigSpec.Builder();`
  - L26–28：
    ```java
    VENT_RANGE = builder
            .comment("Max range of vent, high value CAN AND WILL cause lag.")
            .define("ventRange", 2048);
    ```
    只有 `.define`（**无范围校验/上限**），默认 2048；
  - L74 `ventRange = VENT_RANGE.get();`（`onLoad` 时加载，L56–59）；L86–88 `getVentRange()`。
- 注册：`BeyondOxygen.java:32` `context.registerConfig(ModConfig.Type.COMMON, BOConfig.SPEC);`（MODID 在 L26 = `"beyond_oxygen"`）。Forge 对未指定文件名的 COMMON 配置使用默认路径 **`config/beyond_oxygen-common.toml`**（世界无关）；`BOServerConfig`（`world/serverconfig/beyond_oxygen-server.toml`）只有氧气优先级/氧气罐容量/`ventConsumption`，**没有体积 cap**。两份配置均在首次运行时生成。
- 结构：顶层键 `ventRange = 2048`（可带注释）；改：
  ```toml
  # config/beyond_oxygen-common.toml
  ventRange = 8000000
  ```
  `Math.max(2048, ventRange)`：**小于 2048 的值被忽略**（最小有效上限 2048）。

### 4.3 `LIMIT = max(2048, ventRange)` 的用法 / 其它 cap
- `src/main/java/com/sierravanguard/beyond_oxygen/utils/HermeticArea.java`：
  - L123–127：`public boolean bake() { if (!dirty) return hermetic; dirty = false; int LIMIT = Math.max(2048, BOConfig.getVentRange()); ...`
  - L160–164：
    ```java
    while (!queue.isEmpty()) {
        if (newBlocks.size() >= LIMIT) {
            clearAndNotifyPlayers();
            return false;
        }
        ...
    ```
  - 洪泛的“可流动格”收集进 `newBlocks`（`HashSet<BlockPos>`，L129）；L139 `blocks.add(centerVent)` 是 vent 自身，不占 `newBlocks` 预算；达到 `LIMIT` 时清空并返回 `false`（不密封）。**因此 `LIMIT` 既是“超限即失败”的阈值：成功要求可流动的 `newBlocks` 总数 < LIMIT（最大成功格数 = LIMIT − 1）**。把 `ventRange = 8000000` 时，一个恰好 8,000,000 格的房间会失败；若想让 8M 格通过，设 `ventRange = 8000001`（或更大）；若要与 kernel 的 `LIMIT=8,000,000` 保持同样的边界语义，则保持 8,000,000（8M 格房间在该限制下失败）。
  - `ventRange` 在整仓库里**只**出现在 `BOConfig.java` 与 `HermeticArea.java:127`（grep 全源码确认），并不是空间半径；没有其它体积 cap。
  - 其它常量：`DORMANT_TICK_LIMIT = 20 * 60 * 5`（L47，L383 用于长时间无活动进入 dormant）不是体积 cap；`bake` 无每 tick 预算/分片（一次同步完成），无 `checkDelay` 类配置。`HermeticAreaServerManager` 的 `dirtyAreas` 只是把脏区域延后到同一/下一 tick 调 `bake()`；`VentBlockEntity.tick` L163–164 也会对中心 vent 的 dirty area 直接 `bake()`。
- 是否需要同时改其它 cap？**不需要**（bake 路径只有 `LIMIT`）；但 8M 的实际代价：
  - `newBlocks`/`newBoundary` 是 `HashSet<BlockPos>`、`queue` 是 `ArrayDeque<AirBlockData>`（每格对象/装箱），L202–203 再把全部拷入 `blocks`，L211–212 `HermeticAreaData.indexArea(this)` 还要建区块索引；`HermeticUtils.isHermetic` + `canFlowTrough` 逐面/`VoxelShape` 判定每格最多 6 次世界读取 + 形状计算；**全在主线程同步**。8M 格会需要非常大堆（估计多 GB）且单 tick 卡顿严重（可能数十秒到分钟级），实际可行性低；`ventRange` 注释本身写着“high value CAN AND WILL cause lag”。
  - 对比语义：beyond-oxygen 每次 dirty 整间重烤；同材质改动也会标脏（`HermeticAreaServerManager.markDirty`），与 GC5/Ad Astra 周期扫描不同。

---

## 5. “比较用放松阈值” vs 默认玩法值（写报告时的口径）

- **默认玩法值（真实模组默认）**：
  - GC5：**1024 / sealer**（合并后 1024×合并数）；
  - Northstar：`16 × |speed|`（256 RPM → 4096）；
  - Ad Astra：**6000**（`maxDistributionBlocks`）；刷新 100 ticks；
  - beyond-oxygen：`max(2048, ventRange=2048)` = **2048**。
- **比较用放松目标：8,000,000**（kernel 的 relaxed 端口统一设 8,000,000）。这不是任何模组的默认值；报告中所有“8M”结果都要明确标注是 relaxed 设置，不能表述为“模组默认表现”。默认值下的 kernel/live 结果另行保留/引用。
- 各端达到 8M 的方式/现状：
  - **GC5**：live **不能**通过配置达到 8M；只能改 `SealerManager` 源码重建（或 7813 个合并 sealer 的理论方案）。当前 Fabric 实例（未重建）实际仍是 1024×N；kernel relaxed 的 Gc5Runner 可单独把常量改为 8M，但两者参数不同，需分开标注。
  - **Northstar**：live 可由 `blocksPerRpm=31250` + 256 RPM 精确达到 8,000,000；**本机已改该值**（备份见 §2.3；其它预算/延迟仍默认）。如果实机要快速跑完 8M，需要按 §2.4 另调 `baseCheckBlocksPerTick` 等并注明吞吐语义变化（我未改）。
  - **Ad Astra**：`maxDistributionBlocks = 8000000`（`config/ad_astra.jsonc`）— 可纯配置；`distributionRefreshRate` 默认 100 ticks 可按需保留/调小；8M 的堆/时延代价很大，未实机验证。
  - **beyond-oxygen**：`ventRange = 8000000`（`config/beyond_oxygen-common.toml`）— 可纯配置；注意 `>= LIMIT` 即失败（8M 格房间需 `8000001` 才通过；与 kernel `LIMIT=8000000` 的边界保持一致则保持 8000000）；无其它 cap 需改，8M 的内存/时延代价很大，未实机验证。
- 边界语义小结（供 kernel 端口对齐，别把“超限”当“sealed”）：
  - GC5：成功 ⇔ `blocksToSeal.size() ≤ 1024 × 合并 sealer 数`（超过即 break，`willSealSucceed()=queue.isEmpty()`）；
  - Northstar：成功 ⇔ 可通行格 `visited.size() ≤ maximumSealed`（= `blocksPerRpm × |speed|`）；`hasLeak = !queue.isEmpty() || visited.size() > maximumSealed`；
  - Ad Astra：`positions.size() < limit` 时持续 BFS，达到 `limit` 即停；**不判失败**，仍把找到的 ≤ limit 个位置设为有氧（最多 8,000,000；不是密封证明）；
  - beyond-oxygen：`newBlocks.size() >= LIMIT` 即 `clearAndNotifyPlayers(); return false`（不密封）；成功时 `newBlocks < LIMIT`（≤ LIMIT−1）。
- 本轮改动落盘清单：
  1. `notes/thresholds.md`（本文件）；
  2. `servers/forge-northstar/world/serverconfig/northstar-server.toml`：`[sealer.oxygen] blocksPerRpm` 16 → 31250（+注释），备份 `northstar-server.toml.bak-before-8m-20261220`；
  3. `downloads/_meta/gc5-src/`（GC5 b9f02c4 源码证据）、`downloads/_meta/ns066-src/`（Northstar 0.6.6 官方 sources 摘录）、`downloads/_meta/beyond-oxygen-src/beyond-oxygen-8678f0f/` + `beyond-oxygen-8678f0f.tar.gz`（beyond-oxygen 8678f0f 源码）；
  4. 只读核对：`downloads/MANIFEST.md`、`downloads/_meta/create608-*.java`、`starbeam-space-algorithm-audit/Ad-Astra/` 等未改。
- 本轮**未启动**任何服务端，未改 `starbeam-project/starbeam`、未动 Jupiter。
