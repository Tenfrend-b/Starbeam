# 06 · 技术调研：Java 21、原始类型结构、压缩、并发、动态连通性与服务端接入

> 项目：**Starbeam / 星芒气密引擎**（第一轮设计基线，v0.1）
> 检索/访问日期：**2026-12-18**（Asia/Shanghai）。本文中的版本号、维护状态、许可证只代表检索时点；Maven 元数据与 README 会变化。
> 范围：第三方库与 JDK 能力评估、算法参考、Minecraft/Paper 接入可见性、对 Java 21 多模块 Maven 骨架的建议、待做实验。**不含生产实现、适配器代码与任何实测性能结论**。
> 关联：[00 需求与决策](00-requirements-and-decisions.md) · [01 形式化规格](01-formal-spec.md) · [02 星芒地图与 Column](02-starmap-and-column.md) · [03 气密群与动态维护](03-seal-groups.md) · [04 并发与集成](04-concurrency-and-integration.md) · [05 性能与验证](05-performance-and-validation.md) · [07 待确认问题](07-open-questions.md) · [ADR-003](adr/ADR-003-java-native-gpu.md) · [ADR-004](adr/ADR-004-dynamic-connectivity-mvp.md)
> 引用编号 `[Sxx]`、`[Lxx]` 指向 [sources.md](research/sources.md)；`[Sxx]` 是外部来源，`[Lxx]` 是本机实测。
> **证据标记**：`[已核实]` = 官方规范/Javadoc/README/Maven 元数据或本机命令、JAR 实测；`[推断]` = 基于已核实事实的工程判断，未做本项目实验；`[待实验]` = 必须由基准/原型回答。本文刻意不把推断写成事实。
>
> **第四轮提示（2026-12-19）**：[ADR-006](adr/ADR-006-binary-whole-set.md) 已决定删除 UNKNOWN、采用二值 StarMap/Column。本文中涉及三值位图、unknown 位图/掩码、三值内存、`.sbm` v1 三值格式或未知块处理的内容均被该决定取代，仅作调研历史；涉及库/Java/原生/并发的通用结论仍可参考，具体格式与内存以重写后的 02 为准。  
> **Q-08 树方案提示（2026-12-19，后续）**：[ADR-009](adr/ADR-009-tree-driven-split.md) 采纳用户树方案为主（A 带 `armDir` 朝向树、树子节点被切触发分裂尝试、B∩A 合并 + reroot）。因此本文关于 ETT/link-cut 的“首版不要直接上/仅树结构”结论要分两层看：旧 R0 多源 BFS 仍是精确兜底/校验，ETT/LCT 不能替代图连通性；但 **A_tree 的子树区间/切分/合并可把 Euler tour（implicit treap/ETT）作为可选第二层优化**，不是第一版正确性前提，需按 Q12/Q13 后置实测。A 的集合视图 `A_set` 仍需保留，B 只从 `A_set` 算；旧“树只作索引/树切=假分裂”的讨论已被 ADR-009 取代。

## 0. 先说结论

1. **首版就是纯 Java 21、零第三方运行时依赖、无 preview、无 incubator、无原生/GPU。** 这不是“保守”，而是当前证据下的工程最优：核心工作量是页级位图的位运算、稀疏整数坐标集与局部图搜索，JDK 21 标准库足以表达；预算是“主线程不卡、后台尽快收敛”，引入 native 或 GPU 的边界/传输成本缺少任何项目内证据。与 [00 D-11](00-requirements-and-decisions.md)、[ADR-003](adr/ADR-003-java-native-gpu.md) 一致。
2. **第三方库只放在“候选/可选”位置，不进 `starbeam-core` / `starbeam-seal` / `starbeam-reference` 的依赖图。** 本机可离线取的 `fastutil 8.5.15` 适合做 B 集合/脏集合的对照或可选实现；`zstd-jni 1.5.5-11` 适合作为**冷存档可选模块**；两者当前都不应进入骨架默认构建。其余（Eclipse Collections、Guava、Agrona、JCTools、RoaringBitmap、SparseBitSet、lz4-java、snappy-java、JMH）首版都不需要。
3. **RoaringBitmap 不适合做 3D 主存储。** 对 1024³ 线性化后的稠密随机位图，16,384 个 container 各需要 8 KiB 的 bitmap container，合计仍约 128 MiB，与裸位图相同还多了容器开销；3D 射线也不是它的 range 查询。[02](02-starmap-and-column.md) 已选用**每页 16³ 的 `long[64]`、每个 word 对应一个 4³ brick** 的布局（三轴各 4 次字读取），才是与 Column 语义对齐的零依赖方案；Roaring 只有在未来需要“按类型/按 A 的全局稀疏倒排集合”时才作为候选。
4. **主线程 → 单 worker 的队列，首版用 JDK 自带 `ArrayBlockingQueue` 就够。** 有界 `offer()` 不阻塞主线程，worker 用 `drainTo()` 批量取；是否引入 JCTools MPSC 由“生产端 p99.9 与消费吞吐是否成为瓶颈”的实测决定；Agrona 的队列/off-heap 整套基础设施对当前 128 MiB 单 sector 规模过重。
5. **动态连通性：首版不要直接上 ETT / link-cut tree / HDT。** ETT 与 link-cut 只维护森林，不能直接处理“删掉一个 A 格后非树边仍连通”的一般图分裂；HDT 虽给出确定性 fully-dynamic 连通性的 O(log² n) 摊还界，但分层森林、replacement edge 搜索与常数/实现复杂度很高；按 [03 §3.3](03-seal-groups.md)，单次改变的候选受影响集合上界是 **3070 格**（3×1023+1，且实际 ΔA 只在至多 3 条半射线上、也在该量级），不是 6×1023。首版按 [03](03-seal-groups.md)、[ADR-004](adr/ADR-004-dynamic-connectivity-mvp.md) 走“邻接图 + 局部 BFS/重标号 + 预算 + 分代脏重建”，把通用动态连通性留作有实测证据后的研究模块。
6. **`BlockPlaceEvent` + `BlockBreakEvent` 远远不够。** 官方 Javadoc 明确两者都是“**by a player**”；爆炸、活塞、实体、火、流体、生长/形成/消退、命令/数据包、插件/WorldEdit、区块加载/生成、物理级联等都不在二者覆盖内。而且事件可以是可取消的“将要发生”、可能是高频或不完整的（`BlockPhysicsEvent` 的 Javadoc 直接警告），不能当已提交事务日志。**权威来源应是存储层/适配层的已提交方块 delta（`ChangeSource` SPI）；Bukkit 事件只作为提示；`ChunkLoadEvent` 等作为对账触发；`WorldEdit` 的 `EditSessionEvent` 只是可选 hook，`defaultChangeLimit` / `maxChangeLimit` 不是日志。**
7. **Vector API 在 Java 21 是第六轮 incubator，在 JDK 25/26 仍是第十/十一轮 incubator；FFM 在 Java 21 是第三轮 preview，JDK 22 才 final。** 首版不要用 `--enable-preview` 或 `--add-modules jdk.incubator.vector`；标量 word 级位运算先写干净，C2 自动向量化与后续 Vector API 对照放到基准里。
8. **GPU/NPU 首版不适用。** 逐方块更新分支密集、稀疏、延迟极低、数据在堆内；CUDA/OpenCL/Vulkan 的 kernel 启动、驱动与 host↔device 传输成本远大于收益，且服务器未必有 GPU。只有在“整图重建/校验和”被实测证明是主瓶颈时，才做离线批处理可行性验证；NPU 没有通用 Java 路径且面向矩阵低精度运算，基本不适用。

## 1. 调研方法、证据与限制

### 1.1 做了什么

- **读官方资料**：OpenJDK JEP/项目页、Oracle Java 21 API 文档、各库 GitHub README、Maven Central 元数据、Paper API 1.21.4 Javadoc、WorldEdit 文档与 Javadoc、CUDA 文档与 EULA、动态连通性论文页面/综述。
- **本机交叉核对**（2026-12-18，本机环境）：JDK 为 Azul Zulu **21.0.4**，Maven **3.9.8**；用 `java --list-modules` 与 `javap` 核对 FFM/Vector 类存在性；列出默认 `%USERPROFILE%\.m2\repository` 的缓存版本；解包缓存的 `paper-api-1.21.4-R0.1-SNAPSHOT.jar` 核对事件类；用 `javap` 检查 fastutil 8.5.15 的字段与默认负载因子。细节见 [sources.md](research/sources.md) 的 L01–L06。
- **没有做**：本项目代码实现、真实 Paper 服务器实验、JMH/微基准、JVM/GC 调优实测、第三方库法务审查。服务器尚未建成，所有 Minecraft 接入结论都是评估。

### 1.2 证据等级与限制

- 本文所有**版本号/状态**都带“截至 2026-12-18 检索”的含义；例如 fastutil 最新 8.5.19，本机缓存 8.5.15；zstd-jni 最新 1.6.0-2，本机缓存 1.5.5-11；JCTools 最新 4.0.7（README 示例还写 4.0.6）。**离线构建只认缓存，联网升级需重新评估。**
- `openjdk.org/jeps/*` 页面在本轮直连抓取返回 HTTP 404（工具侧错误），JEP 状态采用官方 JEP 的检索摘要，并用 Oracle/Inside.java/本机 JDK 表现交叉核对；核心结论（FFM preview→final、Vector incubator、JEP 472）建议定稿前人工打开 JEP 页再核一遍。这不是“已逐页抓取正文”的证据。
- 对于“多快/多省”，本文全部是文献、算术或工程判断，**没有一项是 Starbeam 的实测数据**。需要基准的条目集中在 §10，验收门槛以 [05](05-performance-and-validation.md) 为准。
- 对 Paper 事件，只保证“类与 Javadoc 摘要”在 1.21.4 下存在且被核对；**不保证**事件顺序、是否被其他插件取消/改写、Paper/Spigot/Folia/其他服务端实现差异、是否漏触发。真正结论必须由真实目标版本的“事件 vs 实际方块差异”对账实验给出。
- 许可证字段来自 POM/README/官方许可证页；这是工程记录，**不是法律意见**。尤其 Paper API 与 WorldEdit 是 GPL-3.0，适配器是否/如何分发需项目层面确认。

## 2. 结论摘要表

> 结论口径：**采用** = 本轮即按此设计/建议进入骨架或默认方案；**候选** = 现在不引入，条件触发后再评估；**暂不采用** = 本轮明确不选（不等于永久否定）。许可证列指该候选本身，不是对其传递依赖的完整审计。

### 2.1 依赖与运行时结构

| # | 类别 | 候选 / 问题 | 结论 | 理由（要点） | 主要风险 | 许可证 | 进入骨架依赖？ |
|---|---|---|---|---|---|---|---|
| 1 | 基线 | Java 21（`--release 21`） | **采用** | JDK 21 是 LTS；本机 Zulu 21.0.4；records/sealed/模式匹配已 final，够表达不可变 `BlockChange`/`SealSnapshot`；与 [00 D-11](00-requirements-and-decisions.md) 一致 `[已核实 S01/S10/L01]` | 无（升级策略另行评估） | OpenJDK GPLv2+CE | **是**（平台基线） |
| 2 | 政策 | core 零第三方运行时依赖 | **采用** | 可离线构建；核心是自研位图/数组；避免把库类型泄进公共 API；降低供应链与原生风险 `[推断]` | 部分通用容器需自研或对照测试 | — | **是**（构建/审查规则） |
| 3 | 测试 | JUnit Jupiter 5.12.2 | **采用（test）** | 缓存已有；当前 pom 已用；契约/参考测试必需 `[已核实 L02/L05/L06]` | 仅 test scope，不进运行时 | EPL-2.0 | **是（已有）** |
| 4 | 位图 | `long[]` / `int[]` / `java.util.BitSet` | **采用** | 零依赖；位图数学直接；16³ 页 = 64×`long`；`BitSet` 可做小规模/参考/脏集合 `[已核实 S13/L01；布局为推断]` | 128 MiB 大数组在 G1 下是 humongous 对象，需 slab/页数组与 GC 实测 `[推断 S14]` | JDK | **是**（自研，不是 Maven 依赖） |
| 5 | 集合 | fastutil 8.5.15 | **候选（可选/对照）** | 缓存可用；Apache-2.0；`IntOpenHashSet`/`LongOpenHashSet`/`Long2ObjectOpenHashMap` 等；默认负载因子 0.75；30-bit 打包坐标可放 `int` `[已核实 S20/S21/L02/L04]` | 完整 jar 23.7 MB；`fastutil-core` 未缓存；不为 A 集合解；非线程安全；哈希迭代无序 | Apache-2.0 | **否** |
| 6 | 集合 | Eclipse Collections 13.0.0 | **暂不采用** | 未缓存；13.0.0 要求 Java 17+；双许可；primitive collections 能力与 fastutil 重叠，本需求无独有优势 `[已核实 S22–S24/L02]` | 引入新库/新 API；未缓存 | EPL-1.0 **或** EDL-1.0（BSD-3-Clause 类） | **否** |
| 7 | 集合 | Guava 33.3.1-jre | **暂不采用** | 缓存可用但无 primitive map/set；约 3.1 MB；热点上用 boxed 集合无优势 `[已核实 L02]` | 多余依赖；自动装箱/GC | Apache-2.0 | **否** |
| 8 | 位图 | RoaringBitmap 1.6.32 | **暂不采用** | 稠密随机位图不省空间（16,384×8 KiB ≈ 128 MiB）；README FAQ 明言稠密随机更适合传统 bitset；3D 射线非 range；动态修改有 run container 膨胀警告 `[已核实 S25/S26]` | 额外依赖、容器开销、与 3D 页不对齐 | Apache-2.0 | **否** |
| 9 | 位图 | `com.zaxxer:SparseBitSet` 1.3 | **候选对照（不采用）** | 缓存可用、Apache-2.0；稀疏位图，但维护活跃度低（最新 1.3）；无本项目证据 `[已核实 S41/L02/L05]` | 性能/维护不确定 | Apache-2.0 | **否** |
| 10 | 索引 | int-packed 坐标哈希集（fastutil 或自研） | **候选** | 30-bit 坐标可 int；`IntOpenHashSet` 每槽 4 B；1M 项 ≈ 8 MiB、8M 项 ≈ 64 MiB；适合 B/脏集合/visited，不适合 A 全集 `[已核实 L04；容量算术为推断]` | 哈希最坏情况、扩容尖峰、迭代无序、非线程安全 | fastutil Apache-2.0 / 自研 | **否**（先留接口） |
| 11 | 内存 | 首版 on-heap（`long[]` 为主） | **采用** | 实现最简单、零依赖；128 MiB 映射到堆内可行；off-heap 收益未测 `[推断]` | 大数组 GC/堆预算；需基准 | — | **是**（设计选择） |
| 12 | 内存 | `ByteBuffer.allocateDirect` / `MappedByteBuffer` | **候选（实测后）** | JDK 21 稳定；`ByteBuffer` 容量 `int`；`FileChannel.map` 单次 ≤ `Integer.MAX_VALUE`；128 MiB sector 可放入单块；映射文件可用于冷存档/共享 `[已核实 S13]` | Cleaner/生命周期、分块（>2 GiB−1 要切块）、内存映射失效/截断风险；无实测收益 | JDK | **否** |
| 13 | 内存 | FFM `Arena` / `MemorySegment`（`java.lang.foreign`） | **暂不采用（Java 21）** | Java 21 为 JEP 442 **preview**，必须编译与运行都 `--enable-preview`；JDK 22 才 final（JEP 454）；JDK 25 首个含 FFM 的广泛 LTS；若未来升 JDK 25 可重新评估 `[已核实 S02/S05/S13/S15]` | preview class 文件不能当普通库发布；JDK 24+ 还受 JEP 472 native access 限制 | OpenJDK | **否** |
| 14 | 内存/队列 | Agrona 2.7.2 | **暂不采用（首版）** | Apache-2.0；Java 17+；提供 off-heap buffer/队列/集合，但当前需求用 JDK 足够；未缓存 `[已核实 S28/S29/L02]` | 大而全的新依赖；收益未被证明 | Apache-2.0 | **否** |
| 15 | 压缩 | zstd-jni（缓存 1.5.5-11；最新 1.6.0-2） | **候选（冷存档可选模块）** | BSD-2-Clause；活跃；内嵌多平台原生库；JDK 22+ 用 FFM 的多版本 JAR；压缩比/速度均衡，适合冷存档 `[已核实 S32/S33/L02]` | native/供应链/平台兼容；缓存版本偏旧；类名不能重定位；JDK 24+ 受 native access 约束 | BSD-2-Clause（内嵌 zstd：BSD-3-Clause 或 GPL-2.0） | **否**（未来可选模块） |
| 16 | 压缩 | lz4-java | **暂不采用** | 官方项目已停止维护；CVE-2025-12183；`org.lz4:lz4-java:1.8.1` 是重定位到社区 fork `at.yawk.lz4:lz4-java` 的 POM；fork 最新 1.16.0、未缓存 `[已核实 S34–S38/L02]` | 供应链/维护/CVE 风险；首版不需要 LZ4 的速度 | 原项目 Apache-2.0 | **否** |
| 17 | 压缩 | snappy-java 1.1.10.12 | **候选备选（不优先）** | Apache-2.0；JNI；README 自述压缩比“与 LZF 相近、约 20%–100%”；JDK 24+ 需 `--enable-native-access=ALL-UNNAMED`；未缓存 `[已核实 S39/S40/L02]` | native；压缩比相对 zstd 无优势；平台 | Apache-2.0 | **否** |
| 18 | 压缩 | JDK `Deflater` / GZIP | **候选（零依赖冷存档基线）** | 标准库、零依赖、无 native；可作为首个 codec SPI 实现/回归基线 `[推断]` | 压缩比/速度通常不如 zstd（本项目未测）；不是长期唯一方案 | JDK | **否**（未来可选默认） |
| 19 | 队列 | `ArrayBlockingQueue` | **采用（首版）** | JDK 自带；有界；`offer()` 非阻塞、`drainTo()` 批量；主线程→单 worker 足够；零新依赖 `[已核实 JDK API；性能为推断]` | 高事件率下单锁竞争；需实测生产端 p99.9 | JDK | **是**（设计使用 JDK） |
| 20 | 队列 | JCTools 4.0.7 | **候选（实测后）** | Apache-2.0；MPSC/SPSC 无锁有界队列；未缓存；`jctools-core` target Java 8，JDK11+ 可用 `jctools-core-jdk11`；注意 README 的 4.0.4 坏字节码警告 `[已核实 S30/S31/L02]` | 单消费者语义易误用；无界/有界策略；过度设计 | Apache-2.0 | **否** |
| 21 | 队列 | Agrona 队列 / RingBuffer | **暂不采用** | 能力强但面向 Aeron 级低延迟 IPC；本需求用不到它的全部设施；未缓存 `[已核实 S28/L02]` | 依赖面/学习成本 | Apache-2.0 | **否** |

### 2.2 算法、加速通道与服务端接入

| # | 类别 | 候选 / 问题 | 结论 | 理由（要点） | 主要风险 | 许可证 | 进入骨架依赖？ |
|---|---|---|---|---|---|---|---|
| 22 | 动态连通性 | ETT / link-cut tree / top tree / HDT | **暂不采用（首版）** | ETT、LCT、top tree 维护**森林**，不直接给一般图的删边后连通性；HDT 有 O(log² n) 摊还界但层次/替换边复杂；单次改变候选受影响集 ≤3070 格（03 §3.3），实际 ΔA 也只可能在该量级；未找到可直接用于 3D 在线维护的成熟 Java 组件 `[已核实 S45–S51；上界见 03]` | 实现复杂度与常数高；无本项目基准；正确性风险 | 论文/算法，无库依赖 | **否** |
| 23 | 动态连通性 | 局部 BFS/重标号 + 预算 + 分代脏重建 | **采用（MVP）** | 与 [03](03-seal-groups.md)、[D-06](00-requirements-and-decisions.md)、[ADR-004](adr/ADR-004-dynamic-connectivity-mvp.md) 一致；正确性优先；纯增量可并入 union-find；超预算标脏、后台重建，期间不得发布 `SEALED` `[设计选择]` | 最坏情况（巨大连通分量被切）延迟不可控；需要预算/退避/对账 | — | **是**（设计，不是库） |
| 24 | 向量化 | Java Vector API | **暂不采用（Java 21）** | Java 21 是 JEP 448 **第六轮 incubator**；JDK 25/26 仍是第十/十一轮 incubator；需 `jdk.incubator.vector` 模块；标量 word 位运算先做，C2 可能自动向量化 `[已核实 S03/S08/S09]` | incubator API 不稳定，不能进稳定构件 | OpenJDK | **否** |
| 25 | 原生 | JNI / FFM 原生函数调用 | **暂不采用（首版）** | 边界调用有开销，必须整批传数据而非逐方块；JEP 454 性能目标只是“与 JNI 相当或更好”；JDK 24+ 收紧 native access；无实测收益 `[已核实 S05/S07/S16；开销为推断]` | 崩溃/内存安全/供应链/平台矩阵/权限；维护成本 | 视具体库 | **否** |
| 26 | GPU | CUDA / OpenCL / Vulkan compute | **暂不采用（首版）** | 分支密集、稀疏、低延迟逐方块；kernel 启动 + 传输 + 驱动环境；CUDA 为专有 EULA；绑定 JCuda MIT、LWJGL BSD-3、TornadoVM Apache-2.0 都只是“可行”，不是“划算” `[已核实 S90–S94；适配性为推断]` | 复杂度、部署硬件/驱动、许可证；很可能负收益 | CUDA EULA / 绑定 MIT、BSD-3 / Apache-2.0 | **否** |
| 27 | NPU | NPU 推理加速 | **不适用** | 没有通用 Java/NPU 标准接口；NPU 面向矩阵/低精度张量，本题是分支密集整数位运算与图连通性 `[推断]` | 无路径、无收益 | — | **否** |
| 28 | 服务端 | Paper API 适配器 | **仅评估；本轮不写、不进骨架** | 服务器未建成；事件覆盖不完整；权威来源应是存储层 delta + 对账 SPI；Paper API 是 GPL-3.0，缓存版本为 SNAPSHOT `[已核实 S61–S88/L03]` | GPL-3.0 分发合规；版本漂移；SNAPSHOT 不可复现 | GPL-3.0（含部分 MIT 代码） | **否** |
| 29 | 服务端 | WorldEdit / FAWE 批量变更 | **仅评估；不作为权威** | WorldEdit 正规扩展点是 `EditSessionEvent`/extent；`rawSetBlock` 会跳过某些阶段的 extent；`defaultChangeLimit`/`maxChangeLimit` 只是一次操作的限制，不是日志；其他插件/NMS 可绕过 `[已核实 S84–S87]` | GPL-3.0；hook 阶段复杂；遗漏 | GPL-3.0（WorldEdit） | **否** |
| 30 | 服务端 | `ChunkLoadEvent` / `ChunkUnloadEvent` / `ChunkPopulateEvent` / `WorldSaveEvent` | **采用为对账触发（设计）** | 官方事件存在；`ChunkLoadEvent.isNewChunk()`、`ChunkUnloadEvent.isSaveChunk()`；它们是“触发”而不是 delta；可把加载区块与 StarMap 做对账 `[已核实 S80–S83/L03]` | 扫描成本；主线程/线程模型；加载时序；Folia 等差异需核对 | Paper API GPL-3.0 | **否**（设计层面，未来适配器） |
| 31 | 位算法 | bitboard / word tricks | **采用（概念）** | 16³ 页 = 64 个 `long`；02 已选 4³ brick 布局（三轴各 4 次 word 读取）+ 移位/掩码/`numberOfTrailingZeros`；零依赖 `[已核实 S56/S57；布局见 02 §4.2–4.4]` | 布局常量（压缩指令）可能成为瓶颈；需 E-01 基准 | 通用技术/公开资料 | **是**（自研概念） |
| 32 | 位算法 | succinct bitset / rank-select | **暂不采用** | 静态压缩位图上的 rank/select 仍是研究级优化（Elias-Fano 等）；当前 128 MiB 裸位图可接受，且动态更新/页级摘要已能满足；无必要增加复杂度 `[已核实 S55；适用性为推断]` | 复杂度/动态更新困难 | 论文/算法 | **否** |

### 2.3 推荐依赖清单（给骨架的直接答案）

**默认构建（`mvn -o test`）**

- JDK 21（`maven.compiler.release=21`），**无第三方 runtime 依赖**。
- 测试：`org.junit.jupiter:junit-jupiter:5.12.2`（test scope，EPL-2.0；本机缓存有 5.12.2 及 platform 1.12.2）。
- 当前骨架的 Maven 插件版本（compiler 3.13.0、surefire 3.2.5、resources 3.3.1、jar 3.4.1）均在本机缓存；**不要新增** enforcer / checkstyle / JMH / license 插件，它们不在缓存内。
- `starbeam-core`、`starbeam-seal`、`starbeam-reference` 不添加 fastutil、zstd-jni、Guava、Paper API 或任何 native 依赖。

**未来可选模块（本轮不创建、不加入默认 `<modules>`；单独 profile / 目录 / 评审）**

| 可选模块（建议名） | 依赖（缓存中可用的版本） | 用途 | 进入条件 |
|---|---|---|---|
| `starbeam-codec-zstd` | `com.github.luben:zstd-jni:1.5.5-11`（离线基线；联网后评估升 1.6.x） | 冷存档压缩；仅通过 codec 接口接入 | 冷存档基准证明 zstd 的比率/速度胜过 JDK Deflater；[02](02-starmap-and-column.md) 的存档格式定稿 |
| `starbeam-bench`（或 `starbeam-benchmarks`） | 可选 `it.unimi.dsi:fastutil:8.5.15`（仅对照/可选路径） | 微基准与对照；不随运行时发布 | §10 的 E-01/E-03/E-04 需要；不替代 [05](05-performance-and-validation.md) 的门槛 |
| `starbeam-adapter-paper` | 未来固定版本的 `io.papermc.paper:paper-api`（`provided`/`compileOnly`；**不要用本机 SNAPSHOT**） | 服务端事件/区块加载适配器；只依赖 core 的 SPI | 服务器版本/实现选定；事件覆盖对账实验通过；GPL-3.0 合规确认 |
| `starbeam-experimental-dync` | 无第三方依赖（自研原型） | ETT/HDT 等研究原型与基准 | §10 E-06 显示局部重建不达标 |
| `starbeam-offheap`（可选） | JDK 25+ FFM 或 direct buffer；不引 Agrona | 仅在堆/GC 成为瓶颈时 | §10 E-02 显示 on-heap 不可接受，且 JDK 基线允许升级 |

**明确不进入 core 的东西**：fastutil / Guava / Eclipse Collections / RoaringBitmap / JCTools / Agrona / zstd-jni / lz4 / snappy / JMH / Paper API / WorldEdit / JNI / FFM / Vector API / CUDA/OpenCL/Vulkan。若未来采用其中任何一个，公共 API 只用 `dev.starbeam` 自己的接口/值类型包装，避免把第三方类型暴露给调用方。

## 3. Java 21 环境、原生/向量/GPU 通道

### 3.1 Java 21 里与本项目相关的特性状态

| 特性 | JDK 21 状态 | 依据 | 对本项目的含义 |
|---|---|---|---|
| Records（JDK 16 final）/ sealed classes（JDK 17 final）/ record patterns（JEP 440）/ pattern matching for switch（JEP 441） | **final** | `[已核实 S10]` | 适合不可变 `BlockChange`、`ChangeBatch`、`SealSnapshot`、结果值类型；无额外依赖 |
| Virtual threads | **final**（JEP 444） | `[已核实 S12]` | 不用于 CPU 密集型 worker；首版一个分区一个平台线程即可；虚拟线程不是加速器 |
| Generational ZGC | **正式特性**（JEP 439），`-XX:+UseZGC -XX:+ZGenerational` | `[已核实 S11]` | 仅作为可选 GC 调优；需与 G1 在 128 MiB 位图 + 更新负载上对照，**不把 GC 选型写死进架构** |
| Records/模式匹配之外的语言特性（String Templates 等 preview） | preview，不使用 | `[已核实 S10]` | 不使用 `--enable-preview` |
| Foreign Function & Memory API（`java.lang.foreign`） | **第三轮 preview**（JEP 442）；JDK 22 final（JEP 454）；JDK 25 是首个含 FFM 的广泛 LTS | `[已核实 S02/S05/S15]` | **不能在默认 Java 21 构建里依赖**；off-heap 先看 `ByteBuffer`/on-heap；升级 JDK 25 后再评估 |
| Vector API（`jdk.incubator.vector`） | **第六轮 incubator**（JEP 448）；JDK 25 第十轮、JDK 26 第十一轮仍 incubator | `[已核实 S03/S08/S09]` | 不进入正式构建；只在基准中用单独 profile 对照；标量位运算先写对 |
| JNI | 一直可用；**JDK 24 起** JEP 472 对加载/链接原生库发警告，`--enable-native-access` 可显式启用；未来默认更严格 | `[已核实 S07/S39]` | 任何原生可选模块都要在 JDK 24+ 文档化运行参数；core 不碰 native |

本机实测：`java --list-modules` 显示 `java.base@21.0.4`、`jdk.incubator.vector@21.0.4`；`javap java.lang.foreign.Arena` 可见 `Arena` 接口（`ofAuto/global/ofConfined/ofShared/...`）。**“类存在”不等于“API 已 final”**：FFM 在 21 是 preview、Vector 是 incubator `[已核实 L01/S02/S03]`。

### 3.2 原生内存与 off-heap 选型

**问题背景**：一个 1024³ 的原始存在性位图恰好是 `2^30 bit = 128 MiB`。单 sector 下这个规模完全可以放在堆里；off-heap 的主要动机是避免大数组对 GC 的压力、便于多进程/映射文件共享、或把冷存档直接映射。它不是默认答案。

| 方案 | Java 21 状态/约束 | 优点 | 代价/风险 | 何时考虑 |
|---|---|---|---|---|
| on-heap `long[]`（或按 coarse/page 分成 `long[][]`/slab） | 普通 Java；单数组 128 MiB | 最简单、零依赖、JIT 访问直接 | 128 MiB 单数组对 G1 是 humongous（≥ 半 region）对象，可能提前触发 GC/造成 region 碎片 `[推断 S14]`；需要堆预算 | **首版默认**；用 slab/页数组与 GC 实测对比 |
| `ByteBuffer.allocateDirect(int)` | 容量为 `int`，单块 ≤ 2 GiB−1；由 Cleaner 回收 | 堆外、零第三方库；对 128 MiB sector/单块位图够用 | 需要显式持有与生命周期管理；访问经 `ByteBuffer` API 可能不如裸数组；跨 2 GiB 需分块；直接内存不在堆内，需单独预算 | 首版实测显示 GC 停顿或堆占用是瓶颈时 |
| `FileChannel.map` → `MappedByteBuffer` | 单次映射 `size ≤ Integer.MAX_VALUE` `[已核实 S13]`；Java 21 另有 preview 的 `map(..., Arena)` 重载 | 冷存档/大文件可直接映射；省一次拷贝；OS 页缓存 | 映射文件被截断/修改时行为不确定；`force`/unmap 时序；单次 2 GiB−1 上限；仍是 `ByteBuffer` API | 冷存档只读/共享场景；不要用于热写路径的默认 |
| FFM `MemorySegment`/`Arena` | **Java 21 preview**，需 `--enable-preview`；JDK 22 final；JDK 24+ native access 规则 | 将来的干净 off-heap/原生调用 API；可 >2 GiB、确定性释放 | 21 上不能作为普通库发布；`--enable-preview` 与运行时 JDK 绑定；升级到 JDK 25 LTS 后才现实 | JDK 基线升级后重评；首版不用 |
| Agrona `UnsafeBuffer` 等 | 第三方 Apache-2.0，Java 17+ `[已核实 S28]` | 成熟 off-heap buffer/队列/集合；Aeron 生态 | 引入整套库；首版无需要；未缓存 | 未来需要 Aeron 级 IPC 或成熟 off-heap 工具时；不是 128 MiB 单数组的理由 |
| `sun.misc.Unsafe` | 非标准 API；JDK 24+ 对内存访问方法有警告/收紧（本文未展开） | 可手写 off-heap | 可移植性/未来兼容性差；易出错 | 不建议；core 不用 |

**建议**：

1. 首版直接 `long[]`/页数组 on-heap；将“位图后端”定义成内部接口（例如页分配/读写），使未来可替换 direct buffer/FFM，但**不把这个接口当公共 API 承诺**。
2. 在布局上避免“一个 128 MiB 连续巨数组”作为唯一方案：按 coarse cell（32 KiB）或页（512 B）分块，既利于稀疏跳过、增量更新和压缩，也降低 G1 humongous 风险。**具体布局由 [02](02-starmap-and-column.md) 定；这里是技术约束提示。**
3. 不要为了“看起来高性能”先上 off-heap：`[待实验]` E-02/E-03 对比 on-heap slab、direct buffer、ZGC/G1 的分配/更新/扫描/GC 停顿；用数据决定。

### 3.3 Vector API：先标量，后对照

- **事实**：JDK 21 的 Vector API 是 JEP 448 第六轮 incubator；要 `--add-modules jdk.incubator.vector` 才能编译/运行；JDK 25、26 仍是 incubator `[已核实 S03/S08/S09]`。JEP 448 的说明是：在 Valhalla 所需特性可用作 preview 之前会继续 incubate，所以不要预期 Java 21 生命周期内 final `[S03/S09]`。
- **对本项目**：大多数操作是“读 64-bit word → 掩码/移位/`numberOfTrailingZeros` → 分支”，并非规则的浮点/整数数组运算。JIT 对简单标量循环可能已足够；SIMD 的收益上限受内存访问、分支、页摘要与缓存支配。跨 lane 的“first set bit”也不如标量 `Long.numberOfTrailingZeros` 直接。
- **建议**：首版只使用 JDK 标量 API；在 `starbeam-bench` 中用独立 profile 对照 Vector API（不在主 artifact 里引用），只有出现明确的“规则扫描/批量归约”热点且实测提升时才考虑把它作为可选/实验性后端。**不进默认构建 [ADR-003](adr/ADR-003-java-native-gpu.md)。**

### 3.4 JNI / FFM 的开销与安全边界

- **已核实的规范事实**：JEP 454 的性能目标是“foreign functions/memory 的开销与 JNI、Unsafe 相当或更好”，并明确 JNI 在现代工程中的不足（需要 C 胶水、对象传递慢、易错等）`[已核实 S05]`；一位使用者的 panama-dev 反馈是“downcall 比 JNI 略好、upcall 大幅改善”`[社区经验 S16]`。**本项目没有测过任何一次 JNI/FFM 调用。**
- **推断**：无论是 JNI 还是 FFM，单次跨边界调用都在几十纳秒量级或以上（视参数/线程/是否 critical），而一次页内位运算只是几个到几十个周期；**逐方块调用原生函数必然不划算**。若未来使用 native，必须按“整批/整块/整 sector”把连续数据交给原生函数，一次调用做足够多的工作（例如整张 snapshot 的压缩/解压、整块校验、整图重建），再返回结果。
- **风险**：native 代码崩溃会带走 JVM；JNI 的内存错误/越界不受 Java 安全网保护；原生库有平台矩阵、加载/解压到临时目录、类名/重定位限制（zstd-jni README 明示类不能重命名/重定位 `[S32]`）；JDK 24+ 需要 `--enable-native-access`（snappy-java README 明示 `[S39]`，JEP 472 `[S07]`），未来可能默认抛异常。供应链上要锁版本、校验哈希、最小权限、失败回退纯 Java。
- **结论**：首版不做 native。若未来某个可选模块引入 native，必须是独立 Maven 模块、独立 classloader/隔离失败域、opt-in 开关、明确平台列表、回退路径与 bench 证据；绝不把 native 放进 core 的默认类路径。

### 3.5 GPU / NPU 适用性

| 通道 | 现状/路径 | 对本 workload 的判断 |
|---|---|---|
| CUDA（NVIDIA） | 专有 CUDA Toolkit（EULA）；Java 侧有 JCuda（MIT/X11）等第三方绑定 `[已核实 S90/S91]` | 需要 NVIDIA GPU + 驱动；kernel 启动/host↔device 传输有固定成本；SIMT 对分支不友好；逐方块低延迟更新完全不适合。仅可能用于**离线整图重建/批处理**，且必须证明端到端（含传输）更快 |
| OpenCL | 开放规范、各家驱动实现质量/支持差异大；LWJGL 等提供绑定（BSD-3-Clause）`[已核实 S92]`；TornadoVM 可把部分 Java 加速到 OpenCL/GPU（Apache-2.0）`[S93]` | 部署环境/驱动不可控；JVM 数据在堆内，需要拷贝到 device；同样不适合小更新；作为离线批处理候选也需单独评估 |
| Vulkan compute | Khronos 规范，LWJGL 等绑定（BSD-3-Clause）`[S92]` | 更底层、工程量大；服务器/驱动/设备支持不确定；首版显然不划算 |
| NPU | 没有通用 Java 标准接口；通常通过厂商 SDK/运行时 | 面向矩阵/低精度张量推理而非整数位图/图搜索；**基本不适用** |

**依据**：CUDA Best Practices 明确“host↔device 数据传输带宽远低于设备内部”，优化首要是减少传输；SIMT 下要特别关注控制流指令 `[已核实 S94]`。本题一次方块更新只影响少量格（但可能沿射线影响数千 A 格，仍远小于 GPU 的并行粒度），且要求毫秒级/低延迟；把 128 MiB 位图搬到 GPU 再搬回，传输本身可能就超过预算——这是 `[推断]`，但足以要求“先证明瓶颈再上 GPU”。**结论与 D-11/ADR-003 一致：首版纯 Java CPU；GPU 只在实测后作为离线批处理可行性研究，不进骨架依赖。**

## 4. 原始类型集合与位图（3D 稀疏/稠密格子）

### 4.1 硬数字：先把账算清楚

| 对象 | 大小 | 备注 |
|---|---:|---|
| 1024³ 原始存在性位图 | `2^30 bit = 134,217,728 B = 128 MiB` | 与用户“原始位图 128 MiB”一致；仅存在性，不含摘要、A/B、索引 |
| 16³ fine page 位图 | `4096 bit = 512 B` | 每 sector `64³ = 262,144` 页 |
| 64³ coarse cell 位图 | `262,144 bit = 32 KiB` | 每 sector `16³ = 4096` 粗格；每粗格 `4³ = 64` 页 |
| 若 A 也全量位图 | 最坏再加 128 MiB | A 可以接近全图（如巨大封闭空腔）；不能假设 A 一定稀疏 |
| B 的理论最坏规模 | B 的大小 ≤ 6×A 的大小；整图大空腔的边界约 `6×1024² ≈ 6.29M` 格（典型建筑远小于此） | B 不是天然小集合；需要紧凑索引或位图派生 |
| 200 跨度“方形”外壳的 B 量级 | 约 `6×200² = 240k` 格（不含内部隔墙） | 仅用于量级估算，不是实测 |

由 [01 §1](01-formal-spec.md) 的线性化 `x + 1024·(z + 1024·y)`，坐标可打包为 `(y << 20) | (z << 10) | x`，范围 `[0, 2^30)`，**恰好放进正的 `int`**。这是后文“用 int 哈希集而不是 long 哈希集”的依据。

### 4.2 零依赖基线：`long[]` + bitboard 思路（推荐主路径）

**为什么不用 `java.util.BitSet` 当唯一主存储**：`BitSet` 是标准库、可做小规模/参考/脏集合，但它把整个 sector 视为一个 2^30 位的连续区，页级“全空/全满/混合”的分配与跳过需要额外结构；`get/set` 有边界检查；一个 128 MiB 的 `BitSet` 同样是大数组。**页级 `long[]`/页数组更贴合 02 的分层设计**；`BitSet` 保留为测试 oracle 与小集合候选。

**bitboard 概念**（借鉴 [S56]）：16³ 页 = 4096 bit = 64 个 `long`（512 B）。[02 §4.2–4.4](02-starmap-and-column.md) 已把布局定为 **4³ brick**：每页分成 4×4×4 个 4³ 微块，每个微块恰是一个 64-bit word（`wordIndex = bx | (bz<<2) | (by<<4)`，`bitInWord = (x&3) | ((z&3)<<2) | ((y&3)<<4)`）。其结果是三轴任意一条 16 格行掩码都只需 4 次 word 读取（X 为连续 4 个 word；Y 步长 16、Z 步长 4，再配合掩码/压缩），点更新只改 1 个 word。02 用推导 + 研究脚本对 200 个随机页 × 3 轴 × 256 条线核对了提取公式与暴力构造一致（**不是生产测试，也不是性能数据**）。本文从技术选型角度确认：该 bitboard 方案与 JDK 标量位运算匹配，无需第三方 bitboard 库或 Vector API；其性能仍由 E-01 基准检验。
- 位运算使用 `Long.numberOfTrailingZeros/leadingZeros/bitCount`、掩码与移位；都能在 Java 21 标量代码里直接表达，无需 Vector API。
- 一页 512 B、一个粗格 32 KiB（64 页）；[02](02-starmap-and-column.md) 的页位图/未知位图均为 `long[64]`（未知位图同构），空/满/未知页不分配页帧。按页分块降低“单个 128 MiB 巨数组在 G1 下是 humongous 对象”的风险 `[推断 S14]`；`java.util.BitSet` 留作参考/小集合。
- 若 E-01 发现某轴热点/压缩指令成为瓶颈，02 §4.4 已列出的后续选项（热页转置行掩码、原生 PEXT、三轴副本等）均属后续优化，**不在基线中**。

<!-- -->


### 4.3 fastutil：适合做 B / 脏集 / 临时集合，不是主存储

**已核实**（`[S20/S21/L02/L04/L05]`）：

- Apache License 2.0；最新 8.5.19，本机缓存 8.5.15（完整 jar 23.7 MB，12,901 个 entry；`fastutil-core` 未缓存）。
- 常用类存在：`IntOpenHashSet`、`LongOpenHashSet`、`Long2ObjectOpenHashMap`、`Long2LongOpenHashMap`、`LongArrayList`、`LongArrayFIFOQueue`、`LongHeapPriorityQueue`、`LongBigArrayBigList`。
- 默认 `DEFAULT_INITIAL_SIZE=16`、`DEFAULT_LOAD_FACTOR=0.75`；`IntOpenHashSet` 用 `int[] key`（4 B/槽），`LongOpenHashSet` 用 `long[] key`（8 B/槽）；`Long2ObjectOpenHashMap` 用 `long[] key` + `Object[] value`（引用）；`containsNull` 处理 0 值；非线程安全。

**内存粗算**（按 0.75 负载、2 的幂槽位，只算主数组；不含对象头/JVM 对齐）：

| 集合规模 | 槽位数（约） | `IntOpenHashSet`（4 B/槽） | `LongOpenHashSet`（8 B/槽） |
|---:|---:|---:|---:|
| 240k（200³ 外壳 B 量级） | 524,288 | 约 2 MiB | 约 4 MiB |
| 1M | 2,097,152 | 约 8 MiB | 约 16 MiB |
| 2M | 4,194,304 | 约 16 MiB | 约 32 MiB |
| 8M | 16,777,216 | 约 64 MiB | 约 128 MiB |
| 100M | 268,435,456 | 约 1 GiB | 约 2 GiB |
| 10 亿（A 可能规模） | 约 2^31 槽 | **不可行**（`int[]` 最大约 2^31−1 个槽；内存也远超预算） | 不可行 |

结论：**B/脏集用 int 打包哈希集可行（典型建筑 2–8 MiB 级）；A 不能用哈希集**，必须走页级位图/分层摘要；若 B 的最坏规模（整图边界约 6M）也要照顾，int 哈希集约 64 MiB，可接受但应评估“从 A 的位图平移派生 B”的替代方案（见 §10 E-04）。`LongOpenHashSet` 只在跨 sector/多图合并的坐标（>30 bit）时使用。

**何时值得用 fastutil**：当实现需要 `IntOpenHashSet`/`Long2ObjectOpenHashMap` 等通用容器，且基准显示手写开放寻址并不更快/更稳时。**注意**：

- fastutil 集合不是线程安全的；只应由 worker 单写者访问，或读快照。
- 哈希集合迭代顺序不保证确定；若要输出可复现的 B/差异列表，需要排序或使用有序结构。
- 扩容是尖峰：可用 `expectedSize` 或预先分配容量、批量重建；`IntOpenHashSet` 在容量翻倍时分配新数组并 rehash，实时性敏感路径要预先估计。
- 让 core 的公共 API 不出现 fastutil 类型；内部用 `IntSet` 之类的小接口隔离，便于以后替换为自研数组/位集。
- 完整 fastutil jar 23.7 MB 对插件分发包不算小；如果将来采用，可考虑 `fastutil-core`（更小，但未缓存）或只打包所需类（作者提供 `find-deps.sh`，`[S20]`）。

### 4.4 Eclipse Collections 与 Guava

- **Eclipse Collections**：13.0.0 是当前 GA，要求 Java 17+（12.x 为 Java 11+），通过 OpenJDK Quality Outreach；EPL-1.0/EDL-1.0 双许可、使用方可二选一（EDL-1.0 = BSD-3-Clause 类）`[已核实 S22/S23/S24]`。 它提供丰富的 primitive collections，但本需求所需的容器面很窄（int 哈希集/B 映射/数组列表），fastutil 已覆盖；本机未缓存；没有理由为一个未测的收益引入另一套 API 与许可审查。**不采用；如果团队已有 EC 偏好，可作为 fastutil 的等价备选，但同样不进 core 首版。**
- **Guava**：本机缓存 33.3.1-jre（Apache-2.0），但 Guava 没有与 fastutil 对等的 primitive map/set（boxed 集合在热点路径上只会增加分配与 GC）；体积约 3.1 MB。**不采用**。JUnit 等测试依赖由 Maven 管理，和 Guava 无关。

### 4.5 RoaringBitmap 的具体评估

**已核实**（`[S25/S26]`）：Apache-2.0；检索时 1.6.32；把 32 位整数按 `2^16` 分块，每块可选 array/bitmap/run container；32 位无符号解释；`MutableRoaringBitmap`/`ImmutableRoaringBitmap` 与 ByteBuffer 映射；线程不安全（不可变位图可共享）；README FAQ 明确给出两类“不适合”的场景：**少量随机值跨大区间**（用 HashSet/排序数组）与**稠密、随机、无连续 run 的值**（用传统 bitset）。

**套到 3D 格子**：

1. **稠密随机**：1024³ 线性化后是 `2^30` 个整数，`2^30/2^16 = 16,384` 个 container。若每块较密，转为 8 KiB 的 bitmap container → `16,384 × 8 KiB = 128 MiB` 数据，外加 high-key 数组、container 对象与 `RoaringArray` 开销；与裸位图相比**不会更省**。若密度很低则 array container 2 B/值，但那是稀疏场景，hash set/页级稀疏索引也能处理，且按页位图天然区分空/满/混合。
2. **3D 射线性**：Column 要沿 ±X/±Y/±Z 在 1024 格中找是否存在屏障（可能还要找最近）。在任意一维线性化下，最多只有一轴是相邻位；另外两轴是跨步长（1024 位、2^20 位）。Roaring 擅长 `contains/rank/select/range` 和集合运算，不提供“沿一个跨步序列找第一个 1”的原语；从中抽取一条 1024 位的射线掩码仍需逐块/逐位处理。`RoaringBitmap` 的 range 查询是对连续值域，不是 3D 射线。
3. **动态修改**：README 明确警告，修改含 run container 的位图后不保证自动转回最紧凑编码；最坏一块 65536 个值的 runs 可占约 128 KiB（而 bitmap container 8 KiB），需要重新 `runOptimize()`。对逐方块热更新/频繁增删，run 优化的收益不稳定，还有容器切换/分配的额外成本。
4. **适用位**：如果未来需要一个**全局稀疏集合**（例如“所有气密群坐标按 id 分组”“按方块类型索引所有屏障位置”“查询 A 与某种集合的交集/数量”），Roaring 的集合代数/序列化是有吸引力的；但它应该是辅助索引，不是 3D 主存储，且要等真实查询模式出现。首版不引入。

### 4.6 SparseBitSet（zaxxer）

`com.zaxxer:SparseBitSet` 1.3 在本机缓存（Apache-2.0），设计目标是长而稀疏的位集（`[S41]` 元数据 lastUpdated 2023-09；本机 POM 许可证见 L05）。它可能比 `java.util.BitSet` 更适合“极稀疏的大范围位集”，但没有找到权威的、通用的“3D 位图/射线”基准，也不清楚高更新率下的表现。**仅列为对照候选**；首版用页级 `long[]` 与标准 `BitSet`，不引入。

### 4.7 坐标打包与哈希集细节（给实现者的检查清单）

- 打包：`int key = (y << 20) | (z << 10) | x`（与 [01 §1](01-formal-spec.md) 一致），`x,y,z ∈ [0,1023]`；最大 `2^30-1`，不会溢出正 `int`。**不要用 `long` 打包再存 `LongOpenHashSet`**，除非需要跨 sector/多图。
- 如果未来需要多 sector：使用 `long` key，或按 sector 分开维护集合并用 `(sectorId, intKey)`；不要试图把 sector id 挤进 31 位。
- 0 值处理：`IntOpenHashSet` 用 `containsNull` 处理 key=0；自研开放寻址若以 0 作空槽，需使用额外 `boolean[]`/`byte[]` 或把 key 映射到非零值；不要忘记 `(0,0,0)` 是合法坐标。
- 哈希混合：fastutil 使用混合函数（`mix`/`murmurHash3`）；自研时避免直接用低位/线性同余造成聚集；要测试 0、边界坐标、连续坐标、随机坐标。
- 负载因子：0.75 是 fastutil 默认（`[L04]`）；如果对查询延迟敏感可试 0.5（更多内存）或在预分配后不再扩容；用基准决定。
- 删除：`IntOpenHashSet.remove` 可能触发 shift/重排；批量删除/重建 vs 逐个删除需测。
- 迭代：不保证有序；B 的坐标列表/输出应排序后再发布/比较；测试 oracle 不要依赖迭代顺序。

### 4.8 本节小结

- **主存储**：页级 `long[]` 位图（bitboard/word 级），配合 [02](02-starmap-and-column.md) 的空/满/混合页与摘要；`java.util.BitSet` 仅作参考/小集合；**不使用 Roaring 作为主存储**。
- **A 集合**：必须用位图/页索引表达；不能假设 A 稀疏；哈希集只适合 B/脏集/工作集。
- **B/dirty**：优先考虑从 A 的位图位移派生 + 增量维护（[03](03-seal-groups.md) 评估），需要显式集合时用 int 打包哈希集（可选 fastutil 或自研）。
- **依赖**：core 零第三方；fastutil 只作为“可选/基准对照”，进入任何生产路径前需 E-04 的实测与 API 隔离。

## 5. 压缩：zstd-jni、lz4-java、snappy-java

### 5.1 定位

**压缩只用于冷存档、快照导出/导入、备份与离线校验；不进入热路径**（不参与每次 Column/群更新）。用户在意运行性能优先于体积；`1024³` 的 128 MiB 原始位图若热路径频繁解压压缩，会把 CPU/延迟问题变复杂。合理结构是：

- 热：页级位图 + 分层摘要 + 群/索引（内存预算见 02）。
- 冷：[02 §6.3–6.4](02-starmap-and-column.md) 已定 `.sbm` v1 的**页帧**（MIXED 页原始载荷 513/1025 B）与 **1 MiB 页目录帧**，逐帧压缩、带 CRC32C 与 codec SPI；读取只解压需要的帧。**本文接受该格式决定**，不另行设计容器。
- 压缩是 codec SPI 的可选实现；core 不依赖 native 压缩库；v1 核心必须实现 RAW/DEFLATE（JDK），ZSTD/LZ4 是可选 codecId。

### 5.2 候选对比

| 方案 | 检索时状态/版本 | 绑定/平台 | 许可证 | 本机缓存 | 评价 |
|---|---|---|---|---|---|
| **zstd-jni** | 最新 1.6.0-2；本机缓存 **1.5.5-11**；活跃 `[S32/S33]` | 内嵌多平台原生库（JNI；JDK 22+ 的 jar 在 `META-INF/versions/22` 用 FFM 实现，旧 JDK 走 JNI）；类名不能重命名/重定位；提供单平台 classifier | **BSD-2-Clause**；内嵌 zstd 为 BSD-3-Clause 或 GPL-2.0（按 BSD-3 使用需保留声明） | 有（1.5.5-11，6.8 MB） | **首选候选**：压缩比/速度均衡，生态成熟，适合冷存档；注意 native 安全、缓存版本偏旧、JDK 24+ native access |
| **lz4-java** | 官方项目**已停止维护**；`org.lz4:lz4-java:1.8.1` 是重定位 POM；社区 fork `at.yawk.lz4:lz4-java` 最新 1.16.0 `[S34–S38]` | JNI、纯 Java、Unsafe 三种实现；原项目 Apache-2.0 | 原 Apache-2.0；fork 需单独确认（本次未审计） | 无 | **不选**：CVE-2025-12183 + 停更/重定位/fork 供应链问题；速度优势对冷存档不是首要。若未来必须 LZ4，须走 fork 评审与缓存接入 |
| **snappy-java** | 最新 1.1.10.12；本机缓存的是 `org.iq80:snappy:0.4`（另一个纯 Java 实现），不是 xerial `snappy-java` `[S39/S40/L02]` | JNI + 内嵌多平台原生库；JDK 24+ 需 `--enable-native-access=ALL-UNNAMED`；支持 BitShuffle | Apache-2.0 | xerial 版本无；`org.iq80:snappy:0.4` 有（Apache-2.0） | **备选，不优先**：极致速度、压缩比相对一般（README 自述 20%–100% 量级）；同样是 native 依赖；首版无必要 |
| **JDK `Deflater`/GZIP** | JDK 标准库 | 纯 Java（zlib 实现） | JDK | 有（JDK 内建） | **零依赖基线**：实现 codec SPI 时先做它，作为可行性与比率基线；不要假设它一定比 zstd 慢/差，等 E-07；无需 native/额外依赖 |

补充：

- `zstd-jni` 旧缓存版本 `1.5.5-11` 与最新 1.6.0-2 有差距；离线构建只能用它。若未来联网，优先升级并重新评估许可证、平台/原生库与行为；**不要**为了用新版在离线环境里让构建失败。
- `lz4-java` 的 CVE-2025-12183 与 `1.8.1` 重定位信息来自 Sonatype 公告与 README 摘要；未独立做漏洞复现。结论是保守回避，不是“已证实该 CVE 会影响本项目”。
- `zstd-jni` README 明确说明：**Java 类不能被重命名/最小化/重定位**，否则 JNI 链接失败；这意味着不要把它 shade/relocate 进别的包。其 JDK 22+ FFM 路径受 JEP 472 的 native access 规则约束（README 未逐条说明，按 JEP 472 文本推断）；在 JDK 24+ 运行时需用 `--enable-native-access` 并测试。

### 5.3 与 [02](02-starmap-and-column.md) 的 `.sbm` 格式对齐的补充建议（不改变 02 的决定）

1. **帧粒度**：02 §6.3–6.4 已定 MIXED 页帧原始载荷为 513/1025 B、页目录帧 1 MiB，帧内用 codec（RAW/DEFLATE/ZSTD/LZ4 可选）；本调研接受该决定。**提醒**：对 513/1025 B 小帧压缩时，帧头/字典/熵编码开销占比会偏高，压缩比可能弱于更大块；这正是 E-07 要测的。若实测小帧压缩收益差，反馈给 02 评估“对小帧直接用 RAW/DEFLATE”“大块聚合（格式变更、需版本化）”；**不要**绕过既定帧格式/32-bit 偏移自行改造。
2. **稀疏/全空**：与 02 §6.3 一致：EMPTY/FULL/UNKNOWN 页不分配页帧，只压缩 MIXED 页；压缩前先利用页状态/摘要，避免把大量零交给通用压缩器。
3. **冷热分离**：压缩帧只用于磁盘/冷快照；加载时解压到 hot 结构（位图/摘要/群），不要在查询中解压。备份/存档写入可异步/低优先级；不阻塞 worker 的主更新路径（与 [04](04-concurrency-and-integration.md) 的 worker/背压协调）。
4. **安全**：与 02 §6.4–6.10 对齐：限制解压后长度（`rawLen`/`storedLen` 上限，防解压炸弹）、解压后校验 `rawCrc32c`、头部 CRC/魔数/版本检查、`requiredFeatures` 拒绝未知特性、失败回退到上一快照/干净失败；不要把未校验数据交给 native。原生解压路径的输入错误需要靠库的健壮性 + 失败策略；core 的 RAW/DEFLATE 纯 Java 路径应始终可用。
5. **确定性**：同一逻辑快照应写出确定的字节（排序、固定版本/参数、无时间戳依赖），便于测试、校验和增量比较；如带时间戳放元数据且不参与内容 hash。
6. **Codec SPI**：02 §6.4 已定 `codecId` 0=RAW、1=DEFLATE、2=ZSTD、3=LZ4（后两者通过 `CompressionCodec` SPI/`ServiceLoader`，未注册时拒绝）。本调研建议：ZSTD 作为**首个可选 native codec**；LZ4 的 codecId 保留，但若实现，只考虑社区 fork `at.yawk.lz4:lz4-java` 并单独评审（原 `lz4-java` 不选）。**不要**把 zstd-jni 类型/异常暴露到 core API；未注册 codec 不得把页当空/未知（02 已规定）。
7. **模块与 Maven**：单独 `starbeam-codec-zstd`（或 optional profile）；依赖 zstd-jni 版本固定；离线基线 1.5.5-11；native 平台矩阵写进 README；如果插件分发需要支持多 OS，zstd-jni 的通用 jar 已含多平台库（6.8 MB 旧版），也可用单平台 classifier；不要 relocate 类。

### 5.4 压缩结论

- **core 不内嵌压缩依赖**（保持零运行时依赖与纯 Java 可验证性）；v1 的 RAW/DEFLATE 由 JDK 实现，与 [02 §6.4](02-starmap-and-column.md) 一致。
- **ZSTD 是推荐的首个可选 native codec**（`starbeam-codec-zstd`，zstd-jni，BSD-2-Clause）；是否采用由冷存档基准（E-07）与 [02](02-starmap-and-column.md) 的压缩/加载时间决定。
- **不选 lz4-java 官方线**（停更 + CVE + 重定位）；`codecId=3` 若将来实现只评估社区 fork 并另行 ADR。snappy-java 仅作备选；不为了压缩进入热路径。

## 6. 并发：主线程 → 单 worker 的交接队列

### 6.1 需求特征（先确认，再选型）

- 生产者：主要是 Minecraft 主线程（Paper 的 tick 线程；若将来是 Folia/region 线程或异步任务，可能多生产者）；消费者：**单 worker**（与 [00 D-10](00-requirements-and-decisions.md)、[04](04-concurrency-and-integration.md) 的“唯一写者”一致；多 sector 可每 sector 一个 worker，那就是每 worker 一个队列）。
- 速率：正常玩家操作低（每秒个位数到百级批次）；爆炸/活塞/WorldEdit/流体等可能瞬间数千到数万方块变化，可能是一个大 `ChangeBatch` 或大量小批次。
- 延迟要求：**主线程入队不能阻塞**；后台收敛可滞后但必须有界/可见（见 [04](04-concurrency-and-integration.md)）。队列只是交接，不解决 revision 顺序、去重、合并、背压语义；这些属于 04。
- 主线程内不能做大对象分配/膨胀；尽量把“事件对象→轻量不可变 `BlockChange`/`ChangeBatch`”转换做轻量，避免在队列里携带 Bukkit 活对象（事件对象/World/Block 引用可能在异步读取时失效或线程不安全）。

### 6.2 候选比较

| 实现 | 类型/语义 | 有界 | 阻塞/等待 | 分配/内存 | 依赖/许可证 | 对本题评价 |
|---|---|---|---|---|---|---|
| `ArrayBlockingQueue` | 单锁 + 条件队列；MPSC/MPMC 安全 | 构造时固定 | `put` 阻塞、`offer` 非阻塞、`take/poll/drainTo` | 预分配 `Object[]`，入队不分配节点（只包装批次对象） | JDK | **首版采用**：简单、有界、`offer()` 不阻塞、`drainTo` 适合批量；低/中事件率足够 |
| `ConcurrentLinkedQueue` | 无锁（Michael-Scott）；MPMC | 无界 | `offer/poll/size` 不阻塞 | 每元素一个 Node（额外分配/GC） | JDK | 可作无界/低竞争备选；`size()` O(n)（不精确），无界难做背压；首版不选 |
| `LinkedBlockingQueue` | 两把锁（put/take）；节点分配 | 可设容量（默认 Integer.MAX） | 阻塞/`offer` | 每元素 Node | JDK | 吞吐可能好于 ABQ 但节点分配/无界默认有风险；首版不选 |
| JCTools `MpscArrayQueue` / `SpscArrayQueue`（以及 `MpscUnboundedArrayQueue`、`SpscUnboundedArrayQueue` 等） | 无锁；MPSC/SPSC；**单消费者**；有界通常要求 2 的幂容量 | 有界/无界变体 | 无阻塞；`relaxedOffer`/`drain` 等；需自旋/消费策略 | 预分配数组；避免节点分配 | 第三方 Apache-2.0；4.0.7；未缓存；`jctools-core` 目标 Java 8；默认 Unsafe 变体；JDK11+ 可用 `jctools-core-jdk11` | **候选**：事件率高、ABQ 锁竞争成为瓶颈时再评估；必须正确理解单消费者/容量/无阻塞语义 |
| Agrona 队列（`ManyToOneConcurrentArrayQueue`/`OneToOneConcurrentArrayQueue` 等）与 `RingBuffer` | 无锁/低延迟；面向 Aeron IPC；有界、可背压/流控 | 有 | 依据实现；`RingBuffer` 有等待/背压策略 | 预分配 off-heap/on-heap buffer | Apache-2.0；Java 17+；未缓存 | **不选**：能力过剩；如果未来要用 Agrona 套件再考虑 |

> 说明：JCTools 的 `jctools-core` 默认 Unsafe 变体（README 说模块需要 `jdk.unsupported` 可选依赖）；`jctools-core-jdk11` 提供 VarHandle 变体。JDK 21 上均可用，但若引入要选对 artifact 并核验 JPMS 访问。JCTools 4.0.4 有错误字节码，**不要用 4.0.4**；用 4.0.5+/最新 `[S30/S31]`。

### 6.3 建议

1. **首版队列形态**：按 [04 §5.1](04-concurrency-and-integration.md)，每个 engine 一个**有界 FIFO**（数据批 + 预留控制槽；控制命令/data 同序或带栅栏，MVP 推荐同 FIFO 预留小配额）；容量按批数 + 字节估算双阈值；`submit` 只做 `offer`。实现上 `ArrayBlockingQueue` 是零依赖候选；任何替代有界队列/自研环形队列都必须满足同样的**有界、非阻塞 offer、FIFO 顺序、控制槽保留**语义。容量/高水位/批量上限是待测参数（E-05、[05](05-performance-and-validation.md)），不要拍脑袋写死；主线程**绝不** `put()`/睡眠/自旋。
2. **队列满/单批超预算/缺口**：按 [04 §5.2–5.4](04-concurrency-and-integration.md) 已定的 L2 策略处理（不是本文另立规则）：`Overloaded(fence, cause)` → engine 分配 fence（`accepted > applied`）→ 进入 `RESYNCING`、查询全部 `PENDING`；清空/不再接收数据只能是 fence 之后的 resync 一部分；随后用权威基线重建并发布 ≥ fence 的快照。**禁止**阻塞主线程、静默丢弃继续用旧快照、跳过缺口、或把旧 `SEALED` 当 current。适配层的同 tick 合并/减压按 04 §5.3。
3. **消费端**：worker 用 `take()` 或带超时的 `poll()` 等待；醒来后用 `drainTo(list, max)` 批量拿走；合并同一坐标的最终状态（旧值/新值链按 revision 排序）；处理大 `ChangeBatch` 时可分片但保持“一次发布一个完整快照”的一致性（[04](04-concurrency-and-integration.md)）。
4. **不要过早引入 JCTools**：先写一个基准（§10 E-05），测“生产端 offer 的 p99/p99.9、GC 分配、消费者吞吐、端到端收敛延迟”。若 `ArrayBlockingQueue` 在目标事件率下不是瓶颈，就不加依赖。JCTools 只解决队列，不解决正确性/批处理/背压策略；用错单消费者/容量语义反而危险。
5. **多生产者前瞻**：按 [04 §5.1](04-concurrency-and-integration.md)，多个提交线程必须先由适配层 sequencer 串行化，或使用线程安全 MPSC 但保持提交顺序与 revision 一致；本轮按单生产者主线程 + 单 worker 设计。若未来 Folia/region 多线程，状态机/顺序保证需要重新设计，不能假设“只有一个主线程”。
6. 入队之外，主线程还可能做少量“轻量转换”（把事件/方块状态变成不可变坐标与状态值；复杂 `SealPolicy` 分类与所有算法放 worker）。这是 [04](04-concurrency-and-integration.md) 的职责，本文只强调**队列不背锅**。

## 7. Minecraft 服务端接入评估（Paper API 1.21.4，仅评估、不写适配器）

### 7.1 口径

- 服务器未建成，Minecraft 版本/服务端实现未定；以下以 **Paper API 1.21.4 Javadoc** 为准，并用本机缓存的 `paper-api-1.21.4-R0.1-SNAPSHOT.jar` 核对类存在性 `[L03]`。**换版本需重新核对类名/语义/线程模型**。
- 只评估“能否可靠获知方块变化”，不设计适配器实现，不写生产代码。权威语义（`ChangeSource` SPI、revision、未知/加载）以 [04](04-concurrency-and-integration.md) 为准。

### 7.2 为什么只监听 `BlockPlaceEvent` + `BlockBreakEvent` 不够

1. **这两个事件都只覆盖玩家**：`BlockPlaceEvent` 是 “Called when a block is placed **by a player**”；`BlockBreakEvent` 是 “Called when a block is broken **by a player**” `[已核实 S61/S62]`。非玩家来源（爆炸、活塞、实体、火、流体、生长、命令、插件、世界生成等）不在其中。
2. **可取消/可改写**：它们都是 `Cancellable`；其他插件可取消或改写结果。“事件触发了”不等于“方块真的变成这样”；必须在**提交之后**读取实际状态或取得已提交 delta。
3. **一次动作改多格**：床等触发 `BlockMultiPlaceEvent`（继承 `BlockPlaceEvent`）；活塞移动一串方块（`getBlocks()`）；爆炸有 `blockList()`；这些都不适合用“一个方块一个 `BlockChange`”的简单假设覆盖 `[S63–S66/S77]`。
4. **会触发物理/级联**：沙砾下落、水流动、珊瑚/火/雪等会继续改方块；`BlockPhysicsEvent` 的 Javadoc 明确说它是高频事件（繁忙服务器每秒可能数千次），且**可能只为 root 方块触发、相邻方块的变化未必逐一触发**，想监控应自行检查相邻方块 `[S72]`。它更不能代替 delta。
5. **根本不发 Bukkit 事件的路径（[推断]，需在目标服务器实测）**：`/setblock`、`/fill`、`/clone`、命令方块/函数/数据包、世界生成/结构、其他插件直接调用 NMS/API、地图导入/回滚等。官方 Javadoc 不保证这些路径会触发 `BlockPlaceEvent`/`BlockBreakEvent`。
6. **服务器实现差异与线程**：Paper/Spigot/Folia/Forge 等实现可能不同；Folia 的 region 线程模型与主线程事件假设不同。服务器未定，不能把某个版本的监听行为当作规范。

**结论**：Bukkit/Paper 事件只能作为**提示、加速与对账触发**；权威来源必须是存储层/适配层实际提交的方块变更（事务 delta）或提交后读取的真实状态差异。事件监听是 `ChangeSource` 的一种实现，不是唯一实现。

### 7.3 事件覆盖表（Paper API 1.21.4；除标注外都在 `org.bukkit.event.block`）

> “能告诉我们什么”是 Javadoc 语义的摘要；“不能假设什么”是接入风险。表中只列本轮抓取核实了 Javadoc 的事件；仅核对到类存在而未见 Javadoc 的见 §7.4。

| 事件 | 官方语义（摘要） | 能告诉我们什么 | 不能假设什么 / 备注 |
|---|---|---|---|
| `BlockPlaceEvent` | 玩家放置方块；可取消；`getBlockReplacedState()`；`BlockMultiPlaceEvent` 为多格子类 | 玩家放置（含可取消的预通知） | 只玩家；只覆盖该次；被取消/被其他插件改写；不是提交日志 |
| `BlockBreakEvent` | 玩家破坏方块；可取消 | 玩家破坏（预通知） | 只玩家；不含爆炸/活塞/物理/命令等 |
| `BlockExplodeEvent` | 方块爆炸；`blockList()` 为将被/已被移除方块；`getBlock()` 恒为空气，需 `getExplodedBlockState()`；`MOB_GRIEFING` 关闭不触发；可取消 | 方块爆炸的候选列表 | 列表是“would have been removed or were removed”；不能当最终差异；取消/规则依赖；无事件≠无变化（gamerule 关闭时本就无交互） |
| `EntityExplodeEvent` | 实体爆炸并与方块交互；`blockList()`；`MOB_GRIEFING` 关闭不触发；可取消 | 实体（TNT/苦力怕等）爆炸候选列表 | 同上；实体已不存在；爆炸后还有掉落/次级变化 |
| `BlockPistonExtendEvent` | 活塞伸出；`getBlocks()` 为将被移动方块；`getLength()` 已 deprecated；可取消 | 将被活塞推动的方块集合 | 推动结果含目标位置/被替换块；粘液/蜂蜜块带来侧向推动；事件取消/其他插件；方块实体/特殊方块行为 |
| `BlockPistonRetractEvent` | 活塞收回；`getBlocks()`；可取消 | 将被拉回的方块集合 | 同上；`getRetractLocation()` 已 deprecated |
| `EntityChangeBlockEvent` | **任意实体改变方块且没有更具体事件时**触发；`getTo()`/`getBlockData()`；可取消；子类 `EntityBreakDoorEvent` | 部分实体→方块变化 | “没有更具体事件时”说明它**不穷尽**；末影人/凋灵/银鱼/落沙/其他模组实体等需实测；可取消 |
| `BlockFadeEvent` | 世界条件导致消退/融化/消失：雪/冰融化、火熄灭（不烧燃料）、珊瑚死亡、海龟蛋孵化；`getNewState()`；可取消 | 自然消退类变化 | Javadoc 只列这些世界条件；玩家/命令/爆炸路径不在此事件内 `[推断]` |
| `BlockSpreadEvent` | 世界条件导致蔓延：蘑菇、火等；`getSource()`；继承 `BlockFormEvent`；可取消 | 自然蔓延 | 只“蔓延”，随机形成用 `BlockFormEvent`；范围、频率、级联需实测 |
| `BlockFormEvent` | 世界条件导致形成/蔓延：雪、冰、黑曜石/圆石、混凝土固化等；继承 `BlockGrowEvent`；可取消 | 自然形成 | 与 `BlockSpreadEvent` 互补；并非所有形成路径 |
| `BlockGrowEvent` | 自然生长：小麦、甘蔗、仙人掌、西瓜、南瓜、海龟蛋等；`getNewState()`；可取消 | 作物/植物生长 | 仅自然生长；骨粉等触发 `BlockFertilizeEvent`（jar 有，Javadoc 未逐条摘录） |
| `BlockPhysicsEvent` | 方块物理检查；**高频**（可能每秒数千次）；可能只为 root 触发、相邻变化未必逐一触发；取消可能导致不一致 | 物理检查触发信号 | **不能当增量来源**；Javadoc 自己警告；不可依赖“每个变化都会触发” |
| `BlockFromToEvent` | 源→目标；目前仅液体（水/岩浆）与龙蛋传送；`getFace()/getToBlock()`；可取消 | 液体流动/龙蛋传送 | 不是全部流体状态变化（液位见下）；每 tick 流动多次；可能大量事件 |
| `FluidLevelChangeEvent` | 相邻方块变化导致流体液位变化；`getNewData()/setNewData()`；可取消 | 流体液位变化 | 与 `BlockFromToEvent` 互补；不是所有流体相关变化；其他插件可改数据 |
| `BlockBurnEvent` | 方块被火烧毁；`getIgnitingBlock()`；可取消 | 方块被烧毁 | 只烧毁；点火/蔓延/熄灭另有事件 |
| `BlockIgniteEvent` | 方块被点燃；玩家放火需用 `BlockPlaceEvent`；带 cause/player/entity/block；可取消 | 点火信号 | 点火是预通知/可取消的，不等于最终方块状态；需结合 `BlockPlaceEvent`/`BlockSpreadEvent` 等与提交后读回 |
| `BlockMultiPlaceEvent` | 一次玩家放置产生多个方块（如床）；继承 `BlockPlaceEvent`；`getReplacedBlockStates()` | 多格玩家放置 | 只玩家；具体多格集合需按 Javadoc/实测 |
| `EntityBlockFormEvent` | 实体形成方块：雪人形成雪、冰霜行者形成霜冰；继承 `BlockFormEvent` | 实体形成方块 | 不是全部实体变化；见 `EntityChangeBlockEvent` |
| `PlayerBucketEmptyEvent`（`org.bukkit.event.player`） | 玩家倒空桶（放流体）；继承 `PlayerBucketEvent`；可取消 | 玩家放置流体 | 只玩家；流体随后流动/液位变化另有机制；`PlayerBucketFillEvent` 亦在 jar 中 |
| `ChunkLoadEvent`（`org.bukkit.event.world`） | 区块加载；`isNewChunk()` | 区块加载对账的触发 | **不是方块 delta**；加载时可能有其他插件/实体改动；`isNewChunk` 不应用于生成方块（Javadoc 提示） |
| `ChunkUnloadEvent`（`world`） | 区块卸载；`isSaveChunk()/setSaveChunk()` | 卸载边界/未知处理、保存触发 | 不是 delta；卸载后数据可能不可读；需在卸载前/后按 04 的未知策略处理 |
| `ChunkPopulateEvent`（`world`） | 新生成区块 population 完成 | 初始扫描/对账触发 | 不是 delta；生成期间可能仍有变化；不要在此生成方块（Javadoc 提示） |
| `WorldSaveEvent`（`world`） | 世界保存 | 保存点/水位/一致性检查触发 | 不是 delta；保存不等于所有插件/区块已稳定；需与存档事务协调 |

### 7.4 其他在 1.21.4 jar 中存在、但本轮未逐条抓取 Javadoc 的相关事件

类存在性已在缓存 jar 核对 `[L03]`；**语义以 Javadoc 为准**，接入前需要逐项确认：

`BlockFertilizeEvent`、`LeavesDecayEvent`、`MoistureChangeEvent`、`BlockDispenseEvent`、`BlockShearEntityEvent`、`SpongeAbsorbEvent`、`TNTPrimeEvent`、`BlockCookEvent`、`BlockExpEvent`、`BlockDropItemEvent`、`BlockDamageEvent`、`BlockCanBuildEvent`（非变更，仅可建造性）、`BlockRedstoneEvent`（红石变化、非方块类型变化）、`SignChangeEvent`（告示牌文本/状态）、`CrafterCraftEvent`、`CampfireStartEvent`、`CauldronLevelChangeEvent`、`BellRingEvent`、`PlayerBucketFillEvent`、`PlayerBucketFishEvent`、`PlayerBucketEntityEvent`、`StructureGrowEvent`（`org.bukkit.event.world`，树生长等）、`WorldLoadEvent`、`WorldUnloadEvent`；Paper 侧还有 `io.papermc.paper.event.block.*`、`com.destroystokyo.paper.event.block.*`（如 `BlockDestroyEvent`、`TNTPrimeEvent`、`BlockPreDispenseEvent` 等）和 `io.papermc.paper.event.world.*`。**不要因为 jar 里有某个名字就臆造方法/语义；也不要把“未列出”当作不存在。**

特别说明：在 1.21.4 的 `org.bukkit.event.block` 包中**没有**名为 `FluidFlowEvent` 的类；流体相关应查 `BlockFromToEvent`、`FluidLevelChangeEvent`、`PlayerBucketEmptyEvent`/`PlayerBucketFillEvent` 以及方块状态变化（`BlockPhysicsEvent` 只是物理检查信号）。`BlockChangeEvent` 也不是这里使用的 Bukkit 事件（不要臆造）。

### 7.5 WorldEdit（7.x）的可见性与 limit

- **WorldEdit 扩展点**：官方文档说明 `EditSessionEvent` 是“hook into WorldEdit’s changes in an efficient manner”的方式；它在一次 `EditSession` 创建期间多次触发（`BEFORE_CHANGE`、`BEFORE_REORDER`、`BEFORE_HISTORY` 等 stage）；通过包装 `Extent` 可拦截所有经过该 extent 栈的变更 `[已核实 S84/S85]`。
- **不是完整/权威日志**：`EditSessionEvent` Javadoc 明确说，在 `BEFORE_HISTORY` 注入的 extent 会被 `EditSession.rawSetBlock(...)` 跳过（该方法绕过 history 和 reorder）`[S85]`；`EditSession` 的 history 是用于 undo 的，不是跨插件、跨来源的全局审计日志；其他插件、命令、NMS 层写入、FAWE 等 fork 可能不经过它。因此即使挂了 `EditSessionEvent`（注意：这是 WorldEdit 事件，不是 Bukkit 的 `BlockChangeEvent`），也不能保证覆盖全部变化。
- **`defaultChangeLimit` / `maxChangeLimit`**：WorldEdit 配置中它们是“一次操作可设置方块数”的默认值/上限，`-1` 表示无限制 `[已核实 S86]`。它们是**安全限制**，不是变更数量日志，也不是权威的变更列表；不要用“limit 触发了”来推断已提交的方块集合。
- **接入建议**：若未来一定要支持 WorldEdit/FAWE 加速，可在 **BEFORE_CHANGE** 阶段的 extent 里做“提示/增量”（并考虑 `rawSetBlock` 绕过）；但 Starbeam 的权威仍然来自提交后的实际方块状态/存储层 delta；在编辑会话结束/关闭后选择合适时机做区域对账（[04](04-concurrency-and-integration.md)）。**首版不做该 hook**。
- **许可证**：WorldEdit 是 GPL-3.0 `[已核实 S87]`；将 hook 代码与 GPL 组件链接/分发的合规性需项目层面确认。

### 7.6 区块加载/卸载/保存作为对账触发

`ChunkLoadEvent`、`ChunkUnloadEvent`、`ChunkPopulateEvent`、`WorldSaveEvent` 等是官方事件（`org.bukkit.event.world`，1.21.4；`[S80–S83/L03]`），用途不是“当作 delta”，而是：

1. **加载对账**：区块加载后，将 StarMap 中该区块对应区域的位图/摘要与该区块当前方块状态做对照；不一致则以 `ChangeBatch`（来源标记为 `RECONCILE`）提交；这是发现“绕过事件的外部修改/存档漂移/崩溃恢复差异”的兜底。
2. **卸载/未知边界**：区块卸载时，若未完成同步，相关区域应为 `UNKNOWN`/`PENDING`（按 [04](04-concurrency-and-integration.md) 的语义），而不是继续沿用可能过期的 `SEALED`；`isSaveChunk()` 可帮助判断是否落盘。
3. **初始生成**：新区块 `ChunkPopulateEvent` 后做初始扫描；注意 `ChunkLoadEvent.isNewChunk()` 的 Javadoc 明确不建议用于“生成方块”，只是告知语义 `[S80]`。
4. **保存/一致性**：`WorldSaveEvent` 可作为 checkpoint/对账/快照版本水位的触发；但不能假定它覆盖所有插件的异步修改。
5. **触发 ≠ 在事件线程里扫描**：区块扫描/差异计算可能很重，必须在合适线程/批量任务中做；Bukkit 的方块/区块访问线程模型（Paper 主线程、Folia region 线程）需按目标服务端设计；不要在事件回调里直接扫 16×16×height 并阻塞主线程。**扫描策略与快照一致性由 [04](04-concurrency-and-integration.md) 定义。**
6. **对账也需要预算**：大量区块加载时排队/合并；避免“每个 `ChunkLoadEvent` 触发一次昂贵全扫”；按区块/粗格粒度做增量/校验和，必要时延迟到负载低时。具体触发频率与预算放 E-11。

### 7.7 对接入层的建议（不写代码）

1. **权威 SPI 先于 Bukkit 监听**：`ChangeSource`/`BlockChange`/`ChangeBatch` 定义在 core；来源可以是（a）存储层事务 delta（首选）、（b）服务器插件适配器在提交后读取实际状态得到的 diff、（c）Bukkit 事件提示（作为加速）、（d）区块加载/离线校验对账产生的修正。每条 delta 带来源、批次 id/逻辑 revision、幂等键；重复/乱序按 [04](04-concurrency-and-integration.md) 处理。
2. **事件监听要“宽覆盖 + 后校验”**：如果做事件提示，至少需要覆盖 §7.3 的玩家、爆炸、活塞、实体、自然变化、流体、区块加载；但**不要声称仅靠事件能 100% 覆盖**。在事件提交后（下一 tick/合适的监控点）读回真实状态做 diff，或与存储层 delta 对账。
3. **事件回调轻量**：不要读过多方块/做扫描；不要做 `SealPolicy` 复杂判定（放 worker）；不要持有 Bukkit 对象进队列；捕获坐标/方块状态 id/数据或不可变 `BlockData` 快照，按 04 的约定转换。
4. **初始/恢复**：服务器启动、世界加载、插件重载、全量导入后，必须全量扫描/校验（或读快照+对账）；不能假设从零开始的事件监听覆盖历史。区块加载对账是必要补充。
5. **版本锁定与测试**：目标服务端版本确定后，把 Paper API 固定为 compileOnly 依赖；写“事件 vs 实际方块差异”的覆盖率测试（E-08），记录漏报、重复、顺序、取消/改写；再决定哪些事件作为提示、哪些只靠对账。

*（注：以上为接入设计建议，不含实现。）*

## 8. 可选参考算法与资料

| 参考 | 内容 | 对本题的用途 | 是否采用 |
|---|---|---|---|
| **Bitboards**（[S56]） | 用 64 位 machine word 表示有限集合；每位对应一个单元；位并行变换/扫描 | 16³ 页 = 64 个 `long`；§4.2 的按轴位域布局；`numberOfTrailingZeros`/`bitCount` | **采用概念**（自研，不是库） |
| **Bit Twiddling Hacks**（[S57]） | ctz/clz/popcount、位并行技巧 | 页内/跨页的射线扫描与最快命中；注意 Java 用标准库而不是内联汇编 | **采用概念** |
| **随机/静态 succinct bitset、rank/select、Elias-Fano**（[S55]） | 压缩位图上的计数/定位；空间极省但结构复杂、多为静态 | 冷存档若需“范围计数/查询第 k 个 1”可研究；在线逐方块更新不划算；当前 128 MiB + 页摘要够用 | **暂不采用** |
| **Roaring / WAH / EWAH / Concise**（[S25/S27]） | 压缩位图；容器/运行编码；Roaring 支持随机访问与集合运算 | 辅助稀疏索引（按类型/集合代数）候选；不作 3D 主存储（§4.5） | **暂不采用** |
| **Union-Find（路径压缩 + 按秩）** | 只增不减的连通性，近 O(α(n)) | 增量合并（新 A 格连接已有群）；局部重建的一部分 | **采用（算法部件）** |
| **Euler Tour Tree / link-cut tree / top tree**（[S46/S47/S50]） | 动态森林：link/cut/连通性/路径或子树聚合，O(log n) 级 | 只维护生成树；一般图删边连通性仍需 replacement edge 或 HDT；可作为未来的动态森林部件 | **候选（研究原型）** |
| **HDT / fully dynamic connectivity**（[S45/S48/S49/S51]） | 确定性 fully-dynamic 连通性，摊还 O(log² n)（连通性）；O(log⁴ n) 等用于 MSF/2-edge/biconnectivity | 通用解；但层次森林 + replacement edge 搜索实现复杂，常数大；本项目暂不引入 | **暂不采用（首版）** |
| **Planar dynamic connectivity / offline dynamic grid reachability**（[S52/S53]） | 平面图有 O(log n) 连通性结果；网格上的离线可达性算法 | 2D 平面结果不能直接用于 3D 网格（3D 网格非平面）；离线算法不满足在线逐方块要求 | **仅参考** |
| **动态连通性综述（如 MIT 6.854 survey [S48]）** | ETT/HDT 的教学级讲解与对比 | 理解工具、与团队沟通；不替代实现验证 | **参考** |
| **局部 BFS/重标号 + 分代/脏重建**（[03](03-seal-groups.md)、[ADR-004](adr/ADR-004-dynamic-connectivity-mvp.md)） | 小分量精确重算；大分量标脏，后台重建；版本/代际管理 | 首版正确性优先方案；与 [05](05-performance-and-validation.md) 的基准配套 | **采用（MVP）** |

## 9. 对 Java 21 多模块 Maven 骨架的建议

### 9.1 当前骨架与原则

当前（2026-12-18 读取）`starbeam/pom.xml`：`maven.compiler.release=21`、JUnit 5.12.2、compiler 3.13.0、surefire 3.2.5；模块为 `starbeam-core`、`starbeam-seal`、`starbeam-reference`；没有第三方运行时依赖 `[L06]`。**这套基线在本机离线缓存下是自洽的；本文不建议为本轮调研改动它**。

原则：

1. **`--release 21`，不加 `--enable-preview`，不加 `--add-modules jdk.incubator.vector`**；不依赖 `jdk.unsupported`（Unsafe）作为 core 的需求。
2. **core/seal/reference 的 runtime 依赖为空**；测试只加 JUnit。reference 模块是规格 oracle，不面向 1024³，也不得被生产模块依赖。
3. **可选能力进单独 Maven 模块/单独 profile**，不进默认 `<modules>`；可选模块依赖 core 的接口，core 不反向依赖它们；可选模块可以单独失败，不影响 `mvn -o test`。
4. **不引入新插件**（enforcer/checkstyle/JMH/license 等不在离线缓存）。构建可复现优先。
5. **公共 API 隔离第三方类型**：如果未来 fastutil/zstd 进入某个实现，公共 API 不出现它们的类；`dev.starbeam` 自有接口 + 值类型。

### 9.2 建议的模块图（未来；本轮不创建）

```text
starbeam-core            # 坐标/方向/Column 值类型、ChangeBatch/BlockChange、ChangeSource/Codec 等 SPI 契约；零第三方 runtime
  ├── starbeam-seal      # SealState / SealGroupView / SealSnapshot / StructureEngine 契约；零第三方 runtime
  │     └── starbeam-reference   # 测试用暴力 oracle；零第三方 runtime；仅测试/参考
  ├── starbeam-codec      # （未来可选）冷存档 codec SPI + 零依赖 Deflater 基线；不含 native
  │     └── starbeam-codec-zstd  # （未来可选）zstd-jni；独立 profile/module；可选依赖
  ├── starbeam-bench      # （未来可选）基准 harness；可含 fastutil 对照；不发布为运行时依赖
  ├── starbeam-adapter-paper     # （未来可选）Paper API（compileOnly，固定版本，GPL-3.0）；只通过 core SPI 接入
  └── starbeam-experimental-dync # （未来可选）ETT/HDT 原型；仅实验
```

如果 lead 本轮只保留三个模块，也完全符合建议；上图中只有 `starbeam-core`/`starbeam-seal`/`starbeam-reference` 是当前必需。

### 9.3 版本固定与离线缓存（本机观察，2026-12-18）

| 依赖/插件 | 本机缓存 | 备注 |
|---|---|---|
| JUnit Jupiter / Platform | 5.12.2、5.10.2 / 1.12.2、1.10.2 | 当前 pom 用 5.12.2；test scope；EPL-2.0 |
| maven-compiler-plugin | 3.13.0、3.15.0 | 当前用 3.13.0；`--release 21` |
| maven-surefire-plugin | 3.2.5、3.5.6 | 当前用 3.2.5；无需额外 argLine |
| maven-resources-plugin / jar / install / deploy | 3.3.1 / 3.4.1 / 3.1.2 / 3.1.2 | 当前 pom 用 3.3.1、3.4.1 |
| fastutil | **8.5.15、8.5.6**（完整 jar；无 `fastutil-core`） | 候选可选/对照；Apache-2.0；23.7 MB（8.5.15） |
| zstd-jni | **1.5.5-11**（6.8 MB） | 冷存档可选模块候选；BSD-2-Clause；旧于最新 1.6.0-2 |
| Guava | 33.3.1-jre 等 | 本调研不采用；不加入 |
| SparseBitSet | 1.3 | 仅对照；不加入 |
| `org.iq80.snappy:snappy` | 0.4 | 不是 xerial snappy-java；本调研不采用 |
| Paper API / Spigot API | 1.21.4-R0.1-SNAPSHOT / 1.20.4-R0.1-SNAPSHOT | **快照**；本轮不进骨架；未来适配器要固定发布版或锁定快照 |
| 未缓存 | Eclipse Collections、RoaringBitmap、Agrona、JCTools、lz4-java、xerial snappy-java、JMH、enforcer、checkstyle 等 | **离线环境不要新增这些依赖/插件** |

注意：

- 本机缓存只证明“这台机器此刻能离线解析”；CI/其他开发者需要相同的本地仓库镜像或 vendor 机制；不要把 `mvn -o` 成功当作可移植性证明。
- `mvn -o test` 通过只代表骨架/参考测试自洽，**不代表性能目标达成**（[00 §8](00-requirements-and-decisions.md) 已声明）。
- 不要依赖 `paper-api` 的 SNAPSHOT 作为默认构建依赖：它可能过夜过期，且解析结果不固定。

### 9.4 JVM 运行参数与基准

- 默认：不加 preview/incubator/native-access 参数；平台线程 worker；不把 GC 选型写进 pom。
- 基准/生产调优候选（需实测）：`-Xmx` 与堆布局、G1 vs `-XX:+UseZGC -XX:+ZGenerational`、`-XX:+AlwaysPreTouch`（仅压测时注意启动成本）、GC 日志；记录所用 JDK/vendor/CPU/内核/磁盘。**这些都应记录在 [05](05-performance-and-validation.md) 的基准方法里，而不是在文档里断言。**
- 如果未来走可选 native 模块：在 JDK 24+ 需要 `--enable-native-access=<module>`；该参数只加在加载 native 的模块/启动配置里，不能污染 core 默认运行。

### 9.5 代码/包组织建议（与当前骨架对齐）

- `dev.starbeam.core`：几何/坐标/方向、`ColumnMask` 等值类型、`BlockChange`/`ChangeBatch`、`ChangeSource`。
- `dev.starbeam.seal`：`SealState`、`SealGroupView`、`SealSnapshot`、`StructureEngine` 等公共契约。
- `dev.starbeam.reference`：只在测试/参考路径；**不引入到 core/seal**。
- 未来实现放在独立包/模块（如 `dev.starbeam.starmap`/`dev.starbeam.seal.impl`），先以内部/包可见 API 演进；不在本轮承诺实现。

## 10. 未决实验（下一步基准/验证清单）

> 与 [05](05-performance-and-validation.md) 对齐：这里列出“技术选型需要回答的问题、候选方法与决策规则”；具体负载模型、SLO 数值、统计方法以 05 为准。**在实验完成前，所有“更快/更省”都只能写成假设。**

| ID | 问题 / 假设 | 候选方法 | 观测指标 | 决策规则（建议） |
|---|---|---|---|---|
| E-01 | [02](02-starmap-and-column.md) 选定的 4³ brick 布局（三轴各 4 次 word 读取）在目标负载下是否达标？与朴素/`BitSet` 对照是否值得？ | 微基准：6 向 Column 命中、最近命中、点更新、逐页扫描；4³ brick vs `BitSet`/朴素；覆盖全空/全满/混合/稀疏/稠密页；记录 Y/Z 压缩指令开销 | ns/op、word 访问数、分支/指令、吞吐、代码复杂度 | 若达标：保持 02 的 4³ brick；若明显不达标且定位到某轴/压缩指令：按 02 §4.4 评估热页转置/局部副本等后续优化（需新 ADR），不先改格式 |
| E-02 | on-heap slab vs direct `ByteBuffer`（vs JDK 25 FFM）谁更适合 128 MiB 级位图？ | 生成/读/写/扫描/随机更新基准；监测堆/直接内存、GC 次数与停顿、RSS | 分配/初始化时间、读写 ns、GC pause、RSS、复杂度 | 首版仅当 on-heap 明显不满足 SLO 或 GC 不可控才转 direct/FFM；FFM 需 JDK 基线允许 |
| E-03 | G1（大 `long[]`/slab）vs 分代 ZGC 对目标负载的停顿/吞吐影响？ | 同负载跑 `-Xmx` 扫描 + GC 日志/JFR；`long[]` vs 页数组；对照 `-XX:+UseZGC -XX:+ZGenerational` 与 G1 | p99/p99.9 GC pause、吞吐、heap/RSS、启动 | 选在目标硬件/堆预算下停顿最低且吞吐不倒退的配置；不把 GC 参数写死进架构 |
| E-04 | B/脏集合用 `IntOpenHashSet`、自研开放寻址、还是从 A 位图平移派生更快/更省？ | 1k/10k/100k 次更新、批量增删；B 规模 240k/1M/6M；对照 fastutil 8.5.15（缓存）与自研/位图派生 | 内存、增删/包含 ns、p99、分配、迭代/排序成本 | 若派生方案在更新与内存上不差：优先位图派生（少一个索引）；否则选可控的 int 哈希集；fastutil 仅在实测更好且 API 隔离后作为可选 |
| E-05 | `ArrayBlockingQueue` 是否足以承载主线程→单 worker？何时需要 JCTools MPSC？ | 微基准：单生产者单消费者，批量大小/容量变化；事件率 1k/10k/100k /s；对照 ABQ、JCTools `MpscArrayQueue`（联网后或 vendor） | 生产端 offer p50/p99/p99.9、消费吞吐、端到端收敛延迟、分配率 | ABQ 满足主线程预算且无持续积压 → 不加依赖；否则再评估 JCTools/批量策略（先改批处理/背压，不先换队列） |
| E-06 | 局部 BFS/重标号 + 预算是否足以支撑分裂？何时需要 HDT/ETT 原型？ | 真实/合成 workload：200³ 建筑壳、迷宫、超大空腔、连续切/合、重复删除、单点大范围射线影响；测局部重建 p50/p99/p99.9、最坏情况、内存 | 延迟分布、工作量（访问节点/边）、超预算比例、重建频率、内存 | 若 p99 满足 [05](05-performance-and-validation.md) 且有界 → 不上通用动态连通性；若长尾/大分量不达标 → 先改分区/预算/增量，仍有证据再写 ETT/HDT 原型 |
| E-07 | 冷存档 codec：JDK Deflater vs zstd-jni（vs 其他）？02 的 513/1025 B 页帧与 1 MiB 目录帧的压缩收益如何？ | 按 [02 §6.3–6.4](02-starmap-and-column.md) 的实际帧粒度：代表性快照（全空/全满/随机 50%/建筑壳/地形/迷宫）测 RAW/DEFLATE 与 zstd（若引入；levels 以库 API 为准）；另可对照“更大块/粗格聚合”仅作反馈，不改格式 | 压缩比、压缩/解压 MB/s、单帧/整存档加载时间、随机访问、CPU、jar/内存、压缩后总大小 | 先保留零依赖 RAW/DEFLATE 基线；若 zstd 在真实帧粒度上明显胜出且 cold archive 目标需要 → 独立 `starbeam-codec-zstd` 可选模块；若小帧收益差，反馈 02 评估帧/聚合策略；压缩不进入热路径 |
| E-08 | Paper 事件 + 对账能否覆盖真实改动？哪些来源漏报？ | 目标服务端上建测试世界/插件：逐一触发玩家/爆炸/活塞/实体/火/水/作物/命令/WorldEdit/FAWE/区块加载等；同时记录权威方块 diff（存储/读回）对比事件 | 漏报/误报/重复/顺序、事件延迟、取消/改写、对账发现数 | 用数据决定哪些事件作为提示；任何“事件全覆盖”的说法必须有此实验支撑；当前未做 |
| E-09 | Vector API 对位图扫描/归约是否有实际收益？ | 仅作为独立 profile：标量 vs `jdk.incubator.vector`（`--add-modules`），在相同页布局/数据下测；同时观察 C2 自动向量化/汇编（如可得） | ns/op、吞吐、代码复杂度、可移植性 | 仅在标量基线已达标无望且有稳定大幅提升时才考虑实验后端；不进默认发布 |
| E-10 | GPU 做离线重建/校验是否值得？ | 仅在 E-06/E-01 显示批量重建是主瓶颈后：实现最小 kernel（如 CUDA/OpenCL 通过 LWJGL/JCuda）对照 CPU；计入分配、H2D/D2H、同步 | 端到端时间（含传输）、部署复杂度、失败回退 | 无端到端 ≥2× 收益（建议阈值，待 05 确认）或服务器无 GPU → 放弃；保持纯 Java |
| E-11 | 区块加载对账的成本/触发策略如何？ | 测单区块 16×16×height 扫描/校验耗时；批量加载 100/1000 区块；不同对账频率/校验和粒度；主线程影响 | 扫描耗时、对 worker 的挤占、内存、漏检率、恢复时间 | 选择“批量/低优先级/可中断”的对账策略与预算；触发频率写入 [04](04-concurrency-and-integration.md) |

**实验纪律**：固定 JDK vendor/version、CPU/内存/OS、JVM flags、数据集/随机种子、预热与统计方法；报告分布（p50/p99/p99.9/最坏）而非只报平均；基准 harness 与结果版本化；任何对外表述都注明“基准结果，非生产承诺”。

## 11. 未决问题与限制

1. **目标服务器未定**：Paper 1.21.4 只是调研基线；Minecraft 版本、Paper/Spigot/Folia/其他实现、是否装 FAWE/其他改写方块的插件、Java 运行时版本都未定。§7 的类名/语义要在选定版本上复核；`/setblock`、`/fill`、插件/NMS、WorldEdit 的真实事件行为属于 `[待实测]`。
2. **事件 vs 存储层**：若未来服务器实现允许在存储层埋点（推荐），则可得到最权威的已提交 delta；若只能依赖 Bukkit 事件 + 对账，需要接受“发现延迟”和额外扫描成本，并由 [04](04-concurrency-and-integration.md) 定义可见性/`UNKNOWN` 语义。
3. **硬件/运行环境未定**：目标 CPU 架构、内存上限、是否共享服务器、是否有 GPU/NPU、是否允许 native 库、Linux/Windows 部署都未知。本文的“off-heap/GPU/Vector 暂不采用”是缺证据下的默认，不是永久否定。
4. **本机缓存不可移植**：版本清单只反映本机；CI/其他机器可能缺少相同 artifact。lead 决定是否 vendor/镜像；`mvn -o` 通过不等于他人可构建。
5. **许可证/合规**：Paper API 与 WorldEdit 为 GPL-3.0；若适配器要分发，需确认与项目许可证/分发形态的兼容性；zstd-jni 等第三方 NOTICE、原生库再分发条款亦需法务确认。本调研不提供法律意见。
6. **安全**：未审计任何库的 CVE/供应链；只确认 lz4-java 的公开 CVE/停更事实并保守回避。任何 native/压缩解析都应视存档为不可信输入，做长度/校验/失败策略。
7. **JEP 页面抓取限制**：JEP 442/448/454/472/508/529 等通过搜索摘要 + 交叉资料核实，未逐页抓正文；定稿前建议人工复核一次。其他 OS 上的 JDK 行为可能不同。
8. **算法理论 vs 工程**：HDT/ETT 的渐近界有论文支撑，但没有本项目的实现/基准；本文的“复杂度高、常数大、暂不采用”是工程判断，不是对算法本身的否定。E-06 可能推翻它（若确实需要，另立原型与 ADR）。
9. **是否要让 fastutil/zstd 进入“可选模块”由 lead/用户决定**：本文给出的是推荐与风险，不是已批准依赖；任何新增依赖需更新构建、许可证清单与离线镜像。
10. **A1/语义未定**：`SealPolicy`（水/岩浆/门/玻璃等）、`B` 的定义、`UNKNOWN` 语义、200 跨度验收口径仍按 [07](07-open-questions.md) 待用户确认；这些会直接影响位图/索引/事件策略的具体取舍。

## 附录 A · 关键断言与核实路径（便于复核）

| 断言 | 证据 | 类型 |
|---|---|---|
| JDK 21 中 FFM 是第三轮 preview，需要 `--enable-preview` | JEP 442 检索摘要；本机 `java.lang.foreign.Arena` 存在 `[S02/L01]` | 已核实（JEP 正文未直抓） |
| FFM 在 JDK 22 final；JDK 25 首个含 FFM 的 LTS | JEP 454、Oracle release notes、Inside.java `[S05/S06/S15]` | 已核实（摘要） |
| JDK 21 Vector API 第六轮 incubator；JDK 25/26 仍 incubator | JEP 448/508/529 `[S03/S08/S09]` | 已核实（摘要） |
| JDK 24 起 JNI/FFM native access 警告与 `--enable-native-access` | JEP 472；snappy-java README `[S07/S39]` | 已核实（摘要） |
| `FileChannel.map` 单次 size ≤ `Integer.MAX_VALUE`；`ByteBuffer` 容量 int | Oracle Java 21 `FileChannel` Javadoc `[S13]` | 已核实 |
| JDK 21 有 `jdk.incubator.vector` 模块与 `Arena` 类 | `java --list-modules`、`javap` `[L01]` | 已核实（本机） |
| 1024³ 位图 = 128 MiB；16³ 页 512 B、64³ 粗格 32 KiB | 算术（2^30 bit / 4096 bit / 262144 bit） | 已核实（算术） |
| fastutil Apache-2.0；默认负载因子 0.75；`IntOpenHashSet` 用 `int[]`、`LongOpenHashSet` 用 `long[]` | fastutil README/POM；本机 `javap` 8.5.15 `[S20/L04/L05]` | 已核实 |
| Eclipse Collections 13.0.0 需 Java 17+，EPL-1.0/EDL-1.0 双许可 | README、issue #466 `[S22/S23/S24]` | 已核实 |
| RoaringBitmap 建议稠密随机用传统 bitset；run container 修改后可能膨胀 | Roaring README FAQ `[S25]` | 已核实 |
| zstd-jni BSD-2-Clause、JDK 22+ FFM MRJAR、类不可重定位 | zstd-jni README、POM `[S32/L05]` | 已核实 |
| lz4-java 官方停更；CVE-2025-12183；1.8.1 重定位到 at.yawk.lz4 | lz4-java README、Sonatype 公告、Maven 元数据 `[S34–S37]` | 已核实（摘要；未复现漏洞） |
| snappy-java JDK 24+ 需 `--enable-native-access=ALL-UNNAMED` | snappy-java README `[S39]` | 已核实 |
| HDT 连通性摊还 O(log² n)；LCT/ETT/top tree 是森林结构 | JACM 2001、Sleator–Tarjan、Wikipedia、MIT survey `[S45–S50]` | 已核实（摘要） |
| 1.21.4 存在 `BlockPlaceEvent`/`BlockBreakEvent`/…/`ChunkLoadEvent` 等；`BlockPlaceEvent`/`BlockBreakEvent` 仅玩家；`BlockPhysicsEvent` 高频/可能只 root；`BlockExplodeEvent`/`EntityExplodeEvent` 受 `MOB_GRIEFING` 影响；`ChunkLoadEvent.isNewChunk()` | Paper 1.21.4 Javadoc；本机缓存 jar `[S61–S83/L03]` | 已核实 |
| 1.21.4 `org.bukkit.event.block` 中无 `FluidFlowEvent` | 本机缓存 jar 类清单 `[L03]` | 已核实（对该 jar 而言） |
| WorldEdit `EditSessionEvent` 多阶段；`rawSetBlock` 可绕过 `BEFORE_HISTORY` extent；limit 是单次操作上限 | WorldEdit docs、Javadoc 7.4.0、config `[S84–S86]` | 已核实 |
| Paper 与 WorldEdit 为 GPL-3.0 | Paper LICENSE / WorldEdit README `[S87/S88]` | 已核实（摘要） |
| CUDA 为专有 EULA；JCuda MIT/X11；LWJGL BSD-3；TornadoVM Apache-2.0 | NVIDIA EULA、JCuda、Maven POM、TornadoVM FAQ `[S90–S93]` | 已核实（摘要） |
| GPU 首要减少 host↔device 传输；SIMT 要关注控制流 | CUDA Best Practices Guide `[S94]` | 已核实 |

**最后重申**：本文是设计阶段的调研与建议，不是性能声明，也不是法律意见；所有涉及本项目速度/内存/压缩比/覆盖率的数字都必须由 §10 的实验或真实服务器对账来兑现。与需求、形式化、存储、群、并发、性能、待确认问题的冲突之处，以对应文档与用户确认为准。
