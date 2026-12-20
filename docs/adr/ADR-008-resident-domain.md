# ADR-008 · 领域 StarMap 全量常驻：无未加载块、与游戏区块加载解耦

> 状态：**已采纳（用户 Q6 答复，2026-12-19）**；本轮只有设计，没有实现。  
> 相关：[00 D-26](../00-requirements-and-decisions.md)、[01 §4.3](../01-formal-spec.md)、[02 StarMap/Column](../02-starmap-and-column.md)、[04 并发/集成](../04-concurrency-and-integration.md)、[05 验证计划](../05-performance-and-validation.md)、[07 问题答复](../07-open-questions.md)

## 背景

第四轮已删除逐格 UNKNOWN。此前 04/05 仍把“未加载区块/部分 baseline”当作正式计算前的 readiness 风险，并讨论 chunk 加载/卸载对 StarMap 基线的影响。用户 Q6 明确：

1. 可以接受“先把整个 domain 的 StarMap 加载到内存，再进行气密判断”；需要加载整个 domain。
2. **不接受**“StarMap 中存在未加载块/区域”这一前提；单个 1024³ domain 对气密判定应当是整张 StarMap 已在内存中。
3. 即使游戏世界的地图/区块未加载，进行气密判定时对应的 StarMap 也应已加载完；**StarMap 的加载与原始游戏存档/区块加载分离**。存在机制把游戏世界中的实际变动同步到 StarMap。

## 决策

1. **Domain StarMap 全量常驻**：一个逻辑 domain（1024³）的 StarMap 是该 domain 的完整二值地图；在对外提供气密判定前，整张 StarMap 已加载/构建在内存中。Domain 内**没有“未加载格/未加载块”**，因此没有 per-cell/per-chunk UNKNOWN、没有“部分 baseline”用于正式判定。
2. **启动/恢复 gate**：域服务在整张 StarMap 加载并通过校验前不进入可判定状态（可显示初始化/PENDING）；这是**整个 domain 的一次性 readiness**，不是逐区块/逐格状态。加载完成后，所有域内坐标都有 PASSABLE/BARRIER 二值。
3. **与游戏区块加载解耦**：游戏服务端的 chunk 加载/卸载、玩家视野、原版存档加载不直接决定 StarMap 的在内存状态。游戏区块卸载**不**把对应 StarMap 区域变成 UNKNOWN、也不卸载/降级它为“未加载块”。StarMap 是独立的常驻结构。
4. **同步机制**：适配层/存储层提供机制，把游戏世界中的实际变动同步进 StarMap（权威提交后 delta；启动/恢复/修复时从权威世界构造完整二值基线）。同步延迟/队列积压/fence/resync 可产生版本层的 `PENDING`，但这属于**更新滞后**，不是“存在未加载块”。未同步的实际改动不得被当作已确认；需要按 04 的 freshness/fence 处理。
5. **Domain 边界之外不是“未加载”**：W 外仍按开放真空（MISS）；域内全量常驻。若需要更大世界，使用更大的 domain 或多个独立全量 domain；跨 domain 结构按 04 的规则不合并/不支持。
6. **`PENDING` 的来源收窄**：初始化/整域加载未完成、更新未消化/落后 accepted、fence/resync/重建、故障恢复等；不因“某个 chunk 未加载/被卸载”而产生。恢复/策略变化是整域完整重建/加载，而不是逐块 unknown→known。

## 后果与边界

- 取消此前“chunk 加载→UNKNOWN→已知”“chunk 卸载→UNKNOWN 或整域失效”的正式语义；这些游戏侧生命周期不属于 StarMap 的二值语义，适配层可在游戏侧处理 chunk 加载/存档，但同步给 StarMap 的是实际变化/delta，且 StarMap 保持全量常驻。
- 启动/恢复需一次性加载完整 domain StarMap（可能耗时/占内存），期间不做正式 SEALED/OPEN 判定；用户已接受“先加载整个 domain StarMap 再判断”。
- 内存/存储预算：整域二值 StarMap 常驻；算法/压缩设计按 domain 全量。每个 domain 的常驻内存与启动时间需后续实测；Q12/Q13 已表示先做功能、体积/性能后看。
- 04 中“完整 baseline/readiness、chunk 生命周期、baseline 切换”的细节须按本 ADR 修订：游戏 chunk 加载/卸载不应触发 StarMap 的 UNKNOWN/整域失效；整域初始化/恢复 gate 保留。05 的加载/恢复场景按“整域 StarMap 加载/重载”测，不把 chunk unknown→known 当正式语义。

## 复审条件

- 若未来需要超大世界分片/多 domain 或流式加载，应另立设计，明确域边界与一致性；不得在 domain 内重新引入逐格 UNKNOWN 或把游戏 chunk 未加载当作 StarMap 未加载。
- 若适配层无法提供可靠的实际变动同步机制，则 freshness/fence 必须 fail-closed（PENDING/Unavailable），不能以旧 StarMap 继续报当前 SEALED；这是同步可靠性问题，不是“未加载块”。
