# ADR-003 · 首版纯 Java 21；原生/向量/GPU 后置且需实测证据

> 状态：已采纳（第一轮设计，2026-12-18）  
> 相关：[06 技术调研](../06-technology-research.md)、[ADR-001](ADR-001-java-maven-modular-monolith.md)、[05 性能与验证](../05-performance-and-validation.md)、[02 存储](../02-starmap-and-column.md)
>
> 证据等级：Java 21 特性状态、库维护/许可证、Paper 事件语义由 [06](../06-technology-research.md) 与 [sources.md](../research/sources.md) 记录（检索日 2026-12-18）；性能收益均为**未测推断**，不是结论。

## 背景

用户明确允许 Java、Kotlin、Scala、Rust、C++、Python，也允许原生命令、多线程、GPU/NPU、第三方库，要求“一定要快”。需要决定首版技术栈与后续加速路线，既不能错失真正的性能机会，也不能把复杂性和不可验证的承诺带进核心。

已核实要点：

- 本机 JDK 21.0.4、Maven 3.9.8；离线缓存有 JUnit 5.12.2、fastutil 8.5.15、zstd-jni 1.5.5-11 等，没有 JMH/HdrHistogram。
- **Java 21 的 FFM（`java.lang.foreign`）是 preview**（JEP 442；JDK 22 final，JDK 25 是首个包含 FFM 的广泛 LTS）。
- **Vector API 在 Java 21 是 incubator**（JEP 448），后续仍 incubator；需要 `--add-modules jdk.incubator.vector`。
- 第三方压缩：zstd-jni 适合冷存档可选模块；原 lz4-java 已停止维护且有 CVE；JDK `Deflater` 零依赖可作首版。
- RoaringBitmap 对稠密 3D 位图无空间优势，也不匹配按轴射线查询；JCTools/Agrona 等队列/off-heap 设施在首版无证据证明必要。
- ETT/link-cut 只维护森林，不能直接解决一般图删点后的非树边连通；HDT 等通用动态连通性复杂；不是首版应上的组件。

## 决策

1. **首版核心 = 纯 Java 21，`--release 21`，不使用 preview/incubator 特性。** 核心/参考模块零运行时第三方依赖；JUnit 仅测试。
2. **默认冷存档 codec：JDK 原生（RAW/DEFLATE）**，zstd-jni 作为未来可选模块（`starbeam-codec-zstd`），由压缩/加载基准决定；不会进入默认依赖。
3. **队列先用 JDK 有界队列**（`ArrayBlockingQueue` / 等价），JCTools 等只在 profile 证明队列成为瓶颈时评估。
4. **数组/位图先在堆内用 `long[]`/`int[]` + primitive 结构**；off-heap（direct buffer/JDK 25+ FFM）只在 GC/堆成为已验证瓶颈时考虑。FFM 不在 Java 21 基线。
5. **原生加速（JNI/FFM）后置**：只可能用于**整批**位图扫描、压缩、离线重建/校验，不用于逐方块调用；边界设计成“批量输入/输出”，并有纯 Java 回退与等价测试。任何 native 模块必须独立、可选、可关闭。
6. **Vector API 后置**：先写标量 word 级位运算，允许 C2 自动向量化；若 profile 显示相关循环（如批量扫描）主导，再在单独 profile 中做 Vector API 对照，不进入正式构件。
7. **GPU/NPU 首版不采用**：逐方块更新是分支密集、稀疏、低延迟、数据驻留堆内的小任务，kernel 启动 + 主机↔设备传输 + 驱动依赖很可能远大于收益；NPU 更不适用（无通用 Java 路径，且面向矩阵低精度）。只有当整图重建/校验/压缩被实测证明是主瓶颈，且批量足够大时才做离线 GPU 可行性评估（CUDA/OpenCL/Vulkan 任选须再评估许可证/部署）。
8. **Kotlin/Scala/Rust/C++ 不进入首版核心**；理由与复审见 [ADR-001](ADR-001-java-maven-modular-monolith.md)。纯计算内核若被实测证明需要 native，可单独提取，而非重写系统。
9. **第三方业务库默认不引入**：fastutil 可作基准/可选集合对照（缓存可用，Apache-2.0）；RoaringBitmap、Eclipse Collections、Guava、Agrona、JCTools、SparseBitSet 暂不采用。未来若引入，任何第三方类型不得泄露到 public API。
10. **服务端 API 不绑定**：Paper API 仅作未来适配器（GPL-3.0、版本漂移、SNAPSHOT 风险）；权威变更来源是存储层 delta，不是 Bukkit/Paper 事件（见 04）。本轮不添加 Paper/WorldEdit 依赖。

## 后果

- 首版可离线构建与审计；没有 native 崩溃/许可证/平台矩阵负担；算法与布局先用正确性基准验证。
- 128 MiB 级长数组在 G1 下可能成为 humongous 对象；需要 slab/分页与 GC 基准（05）；不能假设堆内一定没问题，但也不预设 off-heap 一定更快。
- “多核优化”首版主要来自**多 domain 独立 engine + 读者无锁并行 + 重建的只读并行**，不是把单次更新拆到多核；单 domain 写路径保持单写者（04）。
- 若后续 profile 证明某项（批量扫描、压缩、全量重建、队列）是瓶颈，才按 `06 §10` 的实验清单逐项引入；每项都要有回退路径、等价性测试、许可证/安全审查与新的 ADR。

## 复审触发条件

- 200 跨度典型增量在目标硬件上后台 p99 不达标，且 profile 定位到纯计算热点（位扫描、候选重评等）；
- 全量重建/冷启动成为主要运维成本（可评估 native/GPU 批处理）；
- GC/堆成为瓶颈（可评估 off-heap / 升级 JDK 25）；
- 用户明确要求支持特定服务端版本/硬件，需要新增适配器或加速器 ADR。
