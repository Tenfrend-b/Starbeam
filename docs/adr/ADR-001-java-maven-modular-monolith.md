# ADR-001 · 首版采用 Java 21 + Maven 多模块的模块化单体

> 状态：已采纳（第一轮设计，2026-12-18）  
> 相关：[00 需求与决策](../00-requirements-and-decisions.md)、[06 技术调研](../06-technology-research.md)

## 背景

- 最终运行环境是 Minecraft 类 JVM 服务端；服务器与具体适配层尚未建立。
- 目标是 1024³ 体素、六向 Column、气密群动态维护；要求主线程不卡、尽量多核，并允许原生/GPU/第三方库。
- 当前机器已验证：Azul Zulu OpenJDK **21.0.4**、Maven **3.9.8**；Maven 离线仓库可用，Kotlin/Gradle/Rust 工具链未预装。用户明确允许 Java、Kotlin、Scala、Rust、C++、Python 等。
- 本轮交付设计 + 骨架，下一轮实现核心。需要最小化工具链风险，同时不封死后端优化路线。

## 决策

1. **首版核心用 Java 21 LTS**，`--release 21`，使用 records、sealed interfaces、pattern matching、switch expressions。
2. **Maven 多模块**：
   - `starbeam-core`：坐标/方向/Column 契约、SealPolicy、变更消息、`StarMap`/`BlockStateView` 接口；
   - `starbeam-seal`：`SealState`、`SealGroupView`、`SealSnapshot` 等气密 API 契约；
   - `starbeam-reference`：仅供测试的暴力参考 oracle（非生产实现）；
   - 以后加入 `starbeam-engine`（生产 StarMap/SealEngine）、`starbeam-bench`、`starbeam-paper` 等独立模块。
3. **模块化单体而非微服务**：核心算法在单进程内由结构 worker 执行；不引入跨进程 RPC、消息中间件、数据库或离线执行服务。可独立运行与测试（`mvn -o test`）。
4. **核心零运行时第三方依赖**。JUnit 仅测试依赖。可选性能/压缩/集合库按 [06](../06-technology-research.md) 的结论，经基准证明后才加入可选模块；不因“大厂都在用”而预置。
5. **原生/GPU 后置**：保留 via JNI / Java FFM（JDK 21 的 Foreign Function & Memory 状态需按版本核实）/ 独立离线批处理程序的路径；不作为首版依赖。见 [ADR-003](ADR-003-java-native-gpu.md)。
6. **不绑定某个 Minecraft 服务端 API**。通过 `BlockStateView`、权威 delta 来源、适配层 SPI 解耦；Paper 适配器以后单独模块化。

## 为什么不首选 Kotlin/Scala/Rust/C++

- Kotlin/Scala 需要额外编译器、构建插件和团队/工具链成本；对本项目核心的原始类型数组、位运算与低延迟状态机，收益不足以抵消首版风险。Java 21 已是 LTS 且环境就绪。
- Rust/C++ 适合极致的位图扫描/压缩/原生批处理，但与 JVM 的边界（JNI/FFM/拷贝/生命周期）在逐方块 <20 ms、异步发布的路径上会增加复杂性与失败模式。先把算法与布局做对，再用基准判断是否真的需要 native。
- Python 适合 oracle/脚本/数据生成，不适合生产热路径；本轮没有运行时 Python 依赖。
- 若未来基准显示核心计算成为瓶颈，可以只把纯计算内核（批量位图扫描、压缩、射线段枚举）提取为 native 可选模块，而非重写整个系统。

## 后果

- 离线可构建；源码类型安全，record/sealed 方便把“未知/已确认”等语义编进类型。
- 需要自行约束原始类型集合/位图/无锁发布；不要用 `HashSet<Long>`/`HashMap<BlockPos,Object>` 作为热路径数据结构（参考 oracle 除外）。
- 缺少 JMH/HdrHistogram 等离线依赖：M0–M2 用自研轻量 harness/JDK 观测工具，M3 再引入 JMH；不把单次 `System.nanoTime` 当性能结论。
- 若 Kotlin 的表达力或 native 性能在 prototype 中显示明显优势，可通过新 ADR 修改；本轮不预先绑定。

## 未决 / 复审条件

- 下一轮引入 `starbeam-engine` 后，是否需要拆出独立 benchmark 模块与可选 native 模块，由基准结果决定。
- 若用户要求直接集成某个具体服务端核心/版本，再新增对应适配器 ADR；核心模块保持独立。
