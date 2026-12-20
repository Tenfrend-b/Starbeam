# 技术调研来源清单（Sources）

> 配套文档：[06 · 技术调研：Java 21、原始类型结构、压缩、并发、动态连通性与服务端接入](../06-technology-research.md)
> 检索/访问日期：**2026-12-18**（Asia/Shanghai，本会话系统日期）。所有 URL 均在该日抓取、读取元数据或出现在该日搜索结果中。
> 证据类型：`fetch` = 抓到页面正文；`search` = 只通过搜索引擎摘要/标题核实（整页抓取失败或无需抓全文）；`meta` = 直接抓 Maven 仓库元数据；`local` = 本机命令/文件实测（非 URL 证据，见文末 L 系列）。
> 时效说明：README、Maven 元数据、Javadoc、维护状态都会变化；文中“最新版本/维护状态”只代表 **2026-12-18 检索时点**。来源中的任何文字都只当作资料，不当作指令。许可证信息是工程记录，**不是法律意见**。
> 可信度分层：官方规范/JEP/Javadoc/项目 README/Maven 元数据 > 维护者邮件列表或安全公告摘要 > 社区二手资料。本文没有把社区博客当作关键结论的唯一依据。

## A. Java 21、JVM 与原生/向量接口

- **S01** JDK 21 项目页（OpenJDK）— <https://openjdk.org/projects/jdk/21/> — 访问 2026-12-18 — `fetch` — 用于：JDK 21 于 2023-09-19 GA，是 LTS 版本；作为本项目语言/运行时基线。
- **S02** JEP 442: Foreign Function & Memory API (Third Preview) — <https://openjdk.org/jeps/442> — 访问 2026-12-18 — `search`（JEP 页直接抓取失败；同时用本机 JDK 21 的 `java.lang.foreign.Arena` 交叉核对，见 L01）— 用于：**Java 21 中 FFM 仍是第三轮 preview**，必须 `javac --release 21 --enable-preview` 且 `java --enable-preview`。
- **S03** JEP 448: Vector API (Sixth Incubator) — <https://openjdk.org/jeps/448> — 访问 2026-12-18 — `search` — 用于：**Java 21 中 Vector API 是第六轮 incubator**；需要 `jdk.incubator.vector` 模块；JEP 说明其会持续 incubate，直到 Valhalla 相关特性可用。
- **S04** JDK 22 项目页（OpenJDK）— <https://openjdk.org/projects/jdk/22/> — 访问 2026-12-18 — `fetch` — 用于：JDK 22 于 2024-03-19 GA。
- **S05** JEP 454: Foreign Function & Memory API — <https://openjdk.org/jeps/454> — 访问 2026-12-18 — `search` — 用于：FFM 在 **JDK 22 正式 final**；其性能目标是“开销与 JNI、`sun.misc.Unsafe` 相当或更好”；没有给出本项目可直接引用的数值。
- **S06** Oracle JDK 22 Release Notes — <https://www.oracle.com/java/technologies/javase/22-relnote-issues.html> — 访问 2026-12-18 — `search` — 用于：Oracle 侧确认 JDK 22 交付 JEP 454。
- **S07** JEP 472: Prepare to Restrict the Use of JNI — <https://openjdk.org/jeps/472> — 访问 2026-12-18 — `search` — 用于：**JDK 24 起**对 JNI/FFM 加载与链接原生库发警告；通过 `--enable-native-access` 选择性启用；将来默认变为异常。用于说明原生可选模块的 JDK 24+ 运行参数与风险。
- **S08** JEP 508: Vector API (Tenth Incubator) — <https://openjdk.org/jeps/508> — 访问 2026-12-18 — `search` — 用于：JDK 25 中 Vector API **仍是 incubator**。
- **S09** JEP 529: Vector API (Eleventh Incubator) — <https://openjdk.org/jeps/529> — 访问 2026-12-18 — `search` — 用于：JDK 26 中 Vector API **仍是 incubator**（截至检索时，不是一个已 final 的 API）。
- **S10** JDK 21 GA 公告（openjdk announce 邮件列表）— <https://mail.openjdk.org/archives/list/announce@openjdk.org/thread/C7PZD6A2KLWHVWQJ6AH2FBSFFKIXB2M7/> — 访问 2026-12-18 — `search` — 用于：JDK 21 共 15 个 JEP；Record Patterns (440)、Pattern Matching for switch (441)、Virtual Threads (444) 为 final；439/442/448 等在列。
- **S11** JEP 439: Generational ZGC — <https://openjdk.org/jeps/439> — 访问 2026-12-18 — `search` — 用于：分代 ZGC 是 JDK 21 正式特性；`-XX:+UseZGC -XX:+ZGenerational`；本项目仅作为可选 GC 调优，不是设计依赖。
- **S12** JEP 444: Virtual Threads — <https://openjdk.org/jeps/444> — 访问 2026-12-18 — `search` — 用于：虚拟线程在 JDK 21 final；本项目的 structure worker 是 CPU 密集型，首版用平台线程，不用虚拟线程作为加速手段。
- **S13** Java SE 21 API 文档：`FileChannel` — <https://docs.oracle.com/en/java/javase/21/docs/api/java.base/java/nio/channels/FileChannel.html> — 访问 2026-12-18 — `fetch` — 用于：`FileChannel.map(mode, position, size)` 的 **size 不得超过 `Integer.MAX_VALUE`**（2 GiB−1）；Java 21 文档还列出一个 preview 的 `map(..., Arena)` 重载（返回 `MemorySegment`，标注 Preview）。用于说明 Java 21 下直接 `ByteBuffer`/mapped buffer 的容量上界和 FFM 的 preview 状态。
- **S14** Oracle JDK 21 GC Tuning Guide：G1 — <https://docs.oracle.com/en/java/javase/21/gctuning/garbage-first-garbage-collector.html> — 访问 2026-12-18 — `fetch`（页面只返回导航壳）+ `search`（Oracle GC Tuning Guide 的 “Humongous Objects” 段落）— 用于：G1 中“大于等于半个 region”的对象为 humongous，按连续 region 分配，可能提前触发 GC 或造成 region 碎片。用于提醒 128 MiB 大数组在 G1 下的布局/GC 风险（需实测）。
- **S15** Inside.java: Native Interoperability with JDK 25 and the FFM API — <https://inside.java/2026/05/12/javaone-post-native-interop/> — 访问 2026-12-18 — `search` — 用于：FFM 在 JDK 22 final；JDK 25 是首个包含 FFM 的广泛 LTS 版本；若未来升到 JDK 25，FFM 才成为无 preview 的候选 off-heap 方案。
- **S16** openjdk panama-dev 邮件列表：Re: FFM API Real-world feedback — <https://mail.openjdk.org/archives/list/panama-dev@openjdk.org/message/5KED4ZZJWHFQDJENOLBXS6BAYIKIIMW7/> — 访问 2026-12-18 — `search` — 用于：维护者/使用者反馈“downcall 比 JNI 略好、upcall 大幅改善”（**社区经验，不是本项目基准**）；说明边界调用开销仍需自行测，且应整批调用。
- **S17** `ClassFileVersion` API 文档（preview class file 的 minor version 65535 语义，early-access 文档）— <https://download.java.net/java/early_access/valhalla/27/docs/api/java.base/java/lang/classfile/ClassFileVersion.html> — 访问 2026-12-18 — `search` — 仅作为 preview class 文件语义的旁证；本文不依赖具体 minor 版本号，主证据用 S02 的“必须 compile 和 run 都启用 preview”。

## B. 第三方库：fastutil、Eclipse Collections、RoaringBitmap、Agrona、JCTools、压缩库

### B1. 原始类型集合与位图

- **S20** fastutil GitHub README — <https://github.com/vigna/fastutil> — 访问 2026-12-18 — `fetch` — 用于：Apache License 2.0；提供 primitive maps/sets/lists/queues、big arrays；存在只含 int/long/double 的 `fastutil-core` 小 jar；作者建议在自己的应用里显式设置 load factor 并实测速度。
- **S21** fastutil Maven 元数据 — <https://repo1.maven.org/maven2/it/unimi/dsi/fastutil/maven-metadata.xml> — 访问 2026-12-18 — `meta` — 用于：检索时最新发布 **8.5.19**；本机缓存 8.5.15（见 L02/L04）。
- **S22** Eclipse Collections GitHub README — <https://github.com/eclipse/eclipse-collections> — 访问 2026-12-18 — `fetch` — 用于：当前 GA 13.0.0，要求 Java 17+（12.x 为 Java 11+）；提供 primitive collections；JDK 兼容矩阵；仓库同时有 `LICENSE-EPL-1.0.txt` 与 `LICENSE-EDL-1.0.txt`。
- **S23** Eclipse Collections issue #466（许可证说明）— <https://github.com/eclipse-collections/eclipse-collections/issues/466> — 访问 2026-12-18 — `search` — 用于：确认其为 EPL-1.0 与 EDL-1.0 双许可证，使用者二选一；EDL 1.0 即 BSD-3-Clause 类许可。结合 S22 的 LICENSE 文件。
- **S24** Eclipse Collections Maven 元数据 — <https://repo1.maven.org/maven2/org/eclipse/collections/eclipse-collections/maven-metadata.xml> — 访问 2026-12-18 — `meta` — 用于：检索时最新 GA 13.0.0。
- **S25** RoaringBitmap GitHub README — <https://github.com/RoaringBitmap/RoaringBitmap> — 访问 2026-12-18 — `fetch` — 用于：Apache License 2.0；把 32 位整数按 `2^16` 分块为 container（array/bitmap/run）；FAQ 明确说“稠密、随机、从不形成连续 run 的值（如 0,2,4,…）更适合传统 bitset”“少量随机值跨大区间时更适合 HashSet/排序数组”；mutation 后 run container 可能不再最优，最坏可达约 128 KiB/块（bitmap container 8 KiB），需要重新 `runOptimize()`；线程不安全；Java 仓库当前 1.6.x。
- **S26** RoaringBitmap Maven 元数据 — <https://repo1.maven.org/maven2/org/roaringbitmap/RoaringBitmap/maven-metadata.xml> — 访问 2026-12-18 — `meta` — 用于：检索时最新 **1.6.32**。
- **S27** Chambi, Lemire, Kaser, Godin: *Better bitmap performance with Roaring bitmaps*（SPE 2016, arXiv:1402.6407）— <https://arxiv.org/abs/1402.6407>；Lemire et al.: *Roaring Bitmaps: Implementation of an Optimized Software Library*（SPE 2018, arXiv:1709.07821）— <https://arxiv.org/abs/1709.07821> — 访问 2026-12-18 — 来自 S25 的引用列表，未单独抓取全文 — 用于：Roaring 设计与性能背景；本文不依赖具体论文数值。
- **S28** Agrona GitHub README — <https://github.com/real-logic/agrona>（GitHub 已重定向到 `aeron-io/agrona`）— 访问 2026-12-18 — `fetch` — 用于：Apache License 2.0；构建要求 Java 17，测试覆盖 Java 17/21/25；提供 direct/atomic buffers、primitive collections、lock-less queues、ring buffers 等。
- **S29** Agrona Maven 元数据 — <https://repo1.maven.org/maven2/org/agrona/agrona/maven-metadata.xml> — 访问 2026-12-18 — `meta` — 用于：检索时最新 **2.7.2**。
- **S30** JCTools GitHub README — <https://github.com/JCTools/JCTools> — 访问 2026-12-18 — `fetch` — 用于：Apache License 2.0；提供 SPSC/MPSC/SPMC/MPMC 队列（bounded/unbounded）；`jctools-core` 目标 Java 8，JDK 11+ 可用 `jctools-core-jdk11`（VarHandle）；默认 Unsafe 变体；README 的警告：4.0.4 字节码版本有误，4.0.5 修复；MPSC 等队列是单消费者语义。
- **S31** JCTools Maven 元数据 — <https://repo1.maven.org/maven2/org/jctools/jctools-core/maven-metadata.xml> — 访问 2026-12-18 — `meta` — 用于：检索时最新 **4.0.7**（README 的示例版本略旧，以元数据为准）。
- **S41** SparseBitSet Maven 元数据 — <https://repo1.maven.org/maven2/com/zaxxer/SparseBitSet/maven-metadata.xml> — 访问 2026-12-18 — `meta` — 用于：检索时最新版本为 1.3（该元数据 lastUpdated 2023-09-06）；本机缓存 1.3；仅作稀疏位图对照，未采用。

### B2. 压缩（仅冷存档）

- **S32** zstd-jni GitHub README — <https://github.com/luben/zstd-jni> — 访问 2026-12-18 — `fetch` — 用于：绑定代码 BSD-2-Clause，内嵌 zstd 原生库为 BSD-3-Clause 或 GPL2；版本命名 `<zstd版本>-<jni发布号>`；JDK 22+ 在 `META-INF/versions/22` 提供 FFM 实现的多版本 JAR，旧 JDK 走 JNI；jar 内嵌多平台原生库；**类名不能重定位/混淆**；最新开发线 1.6.x。
- **S33** zstd-jni Maven 元数据 — <https://repo1.maven.org/maven2/com/github/luben/zstd-jni/maven-metadata.xml> — 访问 2026-12-18 — `meta` — 用于：检索时最新 **1.6.0-2**；本机缓存较旧 **1.5.5-11**。
- **S34** lz4-java GitHub README — <https://github.com/lz4/lz4-java> — 访问 2026-12-18 — `fetch` — 用于：**官方 lz4-java 项目已停止维护（discontinued）**；另有社区 fork；README 指向 CVE-2025-12183 的处理与新的 groupId；提供 JNI、纯 Java、Unsafe 三种实现。
- **S35** Sonatype Security Advisory: CVE-2025-12183 — <https://www.sonatype.com/security-advisories/cve-2025-12183> — 访问 2026-12-18 — `search` — 用于：修复版本为 `at.yawk.lz4:lz4-java:1.8.1`（以及 1.8.0 之后对应版本）；`org.lz4:lz4-java:1.8.1` 是 Sonatype 的 relocation POM；JNI fast decompressor 被替换为安全 Java 实现。用于“lz4-java 官方线不选、若必须则评估 fork”的保守结论。
- **S36** `org.lz4:lz4-java` Maven 元数据 — <https://repo1.maven.org/maven2/org/lz4/lz4-java/maven-metadata.xml> — 访问 2026-12-18 — `meta` — 用于：检索时只到 1.8.1（重定位版本），lastUpdated 2025-11-26。
- **S37** `at.yawk.lz4:lz4-java` Maven 元数据 — <https://repo1.maven.org/maven2/at/yawk/lz4/lz4-java/maven-metadata.xml> — 访问 2026-12-18 — `meta` — 用于：社区 fork 检索时最新 **1.16.0**，持续更新（lastUpdated 2026-12-11）；不在本机缓存中。
- **S38** `org.lz4:lz4-java:1.8.0` POM — <https://repo1.maven.org/maven2/org/lz4/lz4-java/1.8.0/lz4-java-1.8.0.pom> — 访问 2026-12-18 — `fetch` — 用于：原 lz4-java 的许可证为 Apache License 2.0。
- **S39** snappy-java GitHub README — <https://github.com/xerial/snappy-java> — 访问 2026-12-18 — `fetch` — 用于：Apache License 2.0；JNI 绑定；JDK 24+ 需要 `--enable-native-access=ALL-UNNAMED`（JEP 472）；压缩比“与 LZF 相近，约 20%–100%”是 README 自述；支持 BitShuffle；提供多平台原生库。
- **S40** snappy-java Maven 元数据 — <https://repo1.maven.org/maven2/org/xerial/snappy/snappy-java/maven-metadata.xml> — 访问 2026-12-18 — `meta` — 用于：检索时最新 **1.1.10.12**；本机缓存的是另一个实现 `org.iq80.snappy:snappy:0.4`，不是 xerial snappy-java。

## C. 动态树 / 动态连通性 / 网格与位图算法

- **S45** Holm, de Lichtenberg, Thorup: *Poly-logarithmic deterministic fully-dynamic algorithms for connectivity, minimum spanning tree, 2-edge, and biconnectivity*, Journal of the ACM, 2001 — <https://dl.acm.org/doi/abs/10.1145/502090.502095> — 访问 2026-12-18 — `search` — 用于：HDT；从空图开始，连通性 amortized **O(log² n)**；MSF、2-edge、biconnectivity 为 O(log⁴ n) 等；是确定性 fully-dynamic 的经典结果。
- **S46** Sleator & Tarjan: *A Data Structure for Dynamic Trees*, JCSS 26(3), 1983 — <https://www.cs.cmu.edu/afs/cs/Web/People/sleator/papers/Dynamic-Trees.htm> — 访问 2026-12-18 — `search` — 用于：link-cut tree；link/cut 等每个操作 O(log n)；维护的是 **森林**（vertex-disjoint rooted trees），不是一般图连通性。
- **S47** Euler tour technique（Wikipedia，含 Euler tour trees 小节）— <https://en.wikipedia.org/wiki/Euler_tour_technique> — 访问 2026-12-18 — `search` — 用于：ETT 用平衡 BST 表示 Euler tour；树 link/cut 时 O(log n) 更新；Henzinger & King 的用法。
- **S48** MIT 6.854 课程项目综述 *Dynamic Graph Algorithms Using Dynamic Forest Techniques* — <https://courses.csail.mit.edu/6.854/20/sample-projects/B/dynamic-graphs-survey.pdf> — 访问 2026-12-18 — `search` — 用于：ETT 实现与 HDT 的分层思想、replacement edge 的概述；作为教学级二手综述。
- **S49** Fedorov, Koval, Alistarh: *A Scalable Concurrent Algorithm for Dynamic Connectivity*, SPAA 2021 — <https://dl.acm.org/doi/10.1145/3409964.3461810> — 访问 2026-12-18 — `search` — 用于：实用化动态连通性建立在 ETT 之上；需要 non-blocking single-writer ETT 等大量工程；说明“通用动态连通性”不是小模块。
- **S50** Alstrup, Holm, de Lichtenberg, Thorup: *Maintaining Information in Fully Dynamic Trees with Top Trees*, ACM TALG 2005 — <https://dl.acm.org/doi/10.1145/1103963.1103966> — 访问 2026-12-18 — `search` — 用于：top tree 作为 fully dynamic forest 的另一接口；仍是森林技术。
- **S51** *Towards Scalable and Practical Batch-Dynamic Connectivity*（2025）— <https://dlnext.acm.org/doi/pdf/10.1145/3746238.3746246> — 访问 2026-12-18 — `search` — 用于：HDT 基于 O(log n) 层动态森林、replacement edge search；batch-dynamic 仍是活跃研究，说明实现不是“拿来即用”。
- **S52** Bringmann, Künnemann, Nusser: *Fréchet Distance Under Translation: Conditional Hardness and an Algorithm via Offline Dynamic Grid Reachability*, SODA 2019 — <https://pure.mpg.de/view/item_3012043> — 访问 2026-12-18 — `search` — 用于：网格上的动态可达性研究存在，但该结果是 **offline**（离线）动态网格可达性，不是在线逐方块维护的即插即用结构；说明“网格动态连通性”的算法研究不能直接当工程组件。
- **S53** *Improved Data Structures for Fully Dynamic Biconnectivity*, STOC 1994 — <https://dl.acm.org/doi/abs/10.1145/195058.195434> — 访问 2026-12-18 — `search` — 用于：平面图 fully dynamic connectivity 有 O(log n) 结果、一般图有 O(√n) 结果；用于说明平面图专用结果存在，但 **3D 网格图非平面**，不能直接套用（“3D 网格非平面”为数学常识/本文推断）。
- **S54** *Implementation of the Dynamic Connectivity*（Henzinger–King 算法的 C++/LEDA 实现技术报告，FU Berlin）— <https://refubium.fu-berlin.de/bitstream/handle/fub188/18151/tr-b-95-10.pdf?sequence=1&isAllowed=y> — 访问 2026-12-18 — `search` — 用于：早期动态连通性实现依赖 LEDA、随机搜索树等，说明实现门槛；仅作旁证。
- **S55** *Elias-Fano Compression for Space-Efficient Rank and Select Structures*, SEA 2025 — <https://drops.dagstuhl.de/storage/00lipics/lipics-vol338-sea2025/html/LIPIcs.SEA.2025.23/LIPIcs.SEA.2025.23.html> — 访问 2026-12-18 — `search` — 用于：succinct 位图上的 rank/select 仍是研究级空间优化；本项目的 128 MiB 原始位图 + 页级结构不需要在首版引入。
- **S56** Chessprogramming wiki: Bitboards — <https://www.chessprogramming.org/Bitboards> — 访问 2026-12-18 — `search` — 用于：bitboard 即“每个单元 1 bit 的有限集合，用 64 位字承载”；本项目 16³ 页 = 64 个 64 位字，借鉴其按字/位并行思想。
- **S57** Sean Eron Anderson: Bit Twiddling Hacks（Stanford）— <https://graphics.stanford.edu/~seander/bithacks.html> — 访问 2026-12-18 — `search`（在被检索页面中被引用；页面为长期公开资料）— 用于：`ctz/clz/popcount`、位并行技巧的通用参考；具体 Java 实现用 `Long.numberOfTrailingZeros/leadingZeros/bitCount`。

## D. Minecraft / Paper API / WorldEdit

> 说明：以下 Javadoc 均按 **Paper API 1.21.4** 的官方 Javadoc 访问（2026-12-18）；事件类存在性同时与**本机缓存的 `paper-api-1.21.4-R0.1-SNAPSHOT` jar** 交叉核对（L03）。服务器尚未建成，最终 Minecraft/服务端版本未定；换版本必须重新核对类名、语义和线程模型。

- **S60** Paper API 1.21.4 Javadoc 首页 — <https://jd.papermc.io/paper/1.21.4/> — 访问 2026-12-18 — 用于定位以下事件类。
- **S61** `BlockPlaceEvent` — <https://jd.papermc.io/paper/1.21.4/org/bukkit/event/block/BlockPlaceEvent.html> — `fetch` — “Called when a block is placed **by a player**”；cancellable；有 `getBlockReplacedState()`；直接子类 `BlockMultiPlaceEvent`。
- **S62** `BlockBreakEvent` — <https://jd.papermc.io/paper/1.21.4/org/bukkit/event/block/BlockBreakEvent.html> — `fetch` — “Called when a block is broken **by a player**”；cancellable；玩家属性。
- **S63** `BlockExplodeEvent` — <https://jd.papermc.io/paper/1.21.4/org/bukkit/event/block/BlockExplodeEvent.html> — `fetch` — 方块爆炸；`blockList()` 为“would have been removed or were removed”的方块；`getBlock()` 总是空气，需 `getExplodedBlockState()`；`MOB_GRIEFING` 关闭时不触发；cancellable。
- **S64** `EntityExplodeEvent` — <https://jd.papermc.io/paper/1.21.4/org/bukkit/event/entity/EntityExplodeEvent.html> — `fetch` — 实体爆炸并与方块交互；`blockList()`；`MOB_GRIEFING` 关闭时不触发；cancellable。
- **S65** `BlockPistonExtendEvent` — <https://jd.papermc.io/paper/1.21.4/org/bukkit/event/block/BlockPistonExtendEvent.html> — `fetch` — 活塞伸出；`getBlocks()` 返回将被移动的方块（immutable）；`getLength()` 自 1.8 起 deprecated（粘液块使长度不准）；cancellable。
- **S66** `BlockPistonRetractEvent` — <https://jd.papermc.io/paper/1.21.4/org/bukkit/event/block/BlockPistonRetractEvent.html> — `fetch` — 活塞收回；`getBlocks()`；`getRetractLocation()` deprecated；cancellable。
- **S67** `EntityChangeBlockEvent` — <https://jd.papermc.io/paper/1.21.4/org/bukkit/event/entity/EntityChangeBlockEvent.html> — `fetch` — “Called when any Entity changes a block **and a more specific event is not available**”；`getTo()`/`getBlockData()`；cancellable；有子类 `EntityBreakDoorEvent`；说明它并非覆盖所有实体-方块变化。
- **S68** `BlockFadeEvent` — <https://jd.papermc.io/paper/1.21.4/org/bukkit/event/block/BlockFadeEvent.html> — `fetch` — 基于世界条件淡出/融化/消失；例：雪/冰融化、火熄灭（不烧燃料）、珊瑚死亡、海龟蛋孵化；`getNewState()`；cancellable。
- **S69** `BlockSpreadEvent` — <https://jd.papermc.io/paper/1.21.4/org/bukkit/event/block/BlockSpreadEvent.html> — `fetch` — 方块基于世界条件蔓延；例：蘑菇蔓延、火蔓延；`getSource()`；继承 `BlockFormEvent`；cancellable。
- **S70** `BlockFormEvent` — <https://jd.papermc.io/paper/1.21.4/org/bukkit/event/block/BlockFormEvent.html> — `fetch` — 方块形成/蔓延；例：暴雪积雪、冰形成、黑曜石/圆石、混凝土固化；继承 `BlockGrowEvent`；cancellable。
- **S71** `BlockGrowEvent` — <https://jd.papermc.io/paper/1.21.4/org/bukkit/event/block/BlockGrowEvent.html> — `fetch` — 自然生长；例：小麦、甘蔗、仙人掌、西瓜、南瓜、海龟蛋；`getNewState()`；cancellable。
- **S72** `BlockPhysicsEvent` — <https://jd.papermc.io/paper/1.21.4/org/bukkit/event/block/BlockPhysicsEvent.html> — `fetch` — 方块物理检查；Javadoc 明确警告：**高频**（繁忙服务器可能每秒数千次），建议轻量处理；为限制刷屏，**可能只对“root”方块触发，相邻方块的状态变化不一定各触发一次**；如要监控变化应自行检查相邻方块；取消事件可能让世界不一致。
- **S73** `BlockFromToEvent` — <https://jd.papermc.io/paper/1.21.4/org/bukkit/event/block/BlockFromToEvent.html> — `fetch` — 源方块到目标方块；目前只用于液体（水/岩浆）和龙蛋传送；`getFace()`/`getToBlock()`；cancellable。
- **S74** `FluidLevelChangeEvent` — <https://jd.papermc.io/paper/1.21.4/org/bukkit/event/block/FluidLevelChangeEvent.html> — `fetch` — 相邻方块变化导致流体液位改变；`getNewData()`/`setNewData()`；cancellable。
- **S75** `BlockBurnEvent` — <https://jd.papermc.io/paper/1.21.4/org/bukkit/event/block/BlockBurnEvent.html> — `fetch` — 方块被火烧毁；`getIgnitingBlock()`；cancellable。
- **S76** `BlockIgniteEvent` — <https://jd.papermc.io/paper/1.21.4/org/bukkit/event/block/BlockIgniteEvent.html> — `fetch` — 方块被点燃；若玩家放火需用 `BlockPlaceEvent`；带 `IgniteCause`；cancellable。
- **S77** `BlockMultiPlaceEvent` — <https://jd.papermc.io/paper/1.21.4/org/bukkit/event/block/BlockMultiPlaceEvent.html> — `fetch` — 一次玩家放置动作生成多个方块（如床）；继承 `BlockPlaceEvent`；`getReplacedBlockStates()`。
- **S78** `EntityBlockFormEvent` — <https://jd.papermc.io/paper/1.21.4/org/bukkit/event/block/EntityBlockFormEvent.html> — `fetch` — 实体形成方块；例：雪人形成雪、冰霜行者形成霜冰；继承 `BlockFormEvent`。
- **S79** `PlayerBucketEmptyEvent` — <https://jd.papermc.io/paper/1.21.4/org/bukkit/event/player/PlayerBucketEmptyEvent.html> — `fetch` — 玩家倒空桶（放流体）；继承 `PlayerBucketEvent`；cancellable。
- **S80** `ChunkLoadEvent` — <https://jd.papermc.io/paper/1.21.4/org/bukkit/event/world/ChunkLoadEvent.html> — `fetch` — 区块加载时触发；`isNewChunk()`；不是方块 delta。
- **S81** `ChunkUnloadEvent` — <https://jd.papermc.io/paper/1.21.4/org/bukkit/event/world/ChunkUnloadEvent.html> — `fetch` — 区块卸载；`isSaveChunk()`/`setSaveChunk()`。
- **S82** `ChunkPopulateEvent` — <https://jd.papermc.io/paper/1.21.4/org/bukkit/event/world/ChunkPopulateEvent.html> — `fetch` — 新生成区块 population 完成；可用于初始扫描触发。
- **S83** `WorldSaveEvent` — <https://jd.papermc.io/paper/1.21.4/org/bukkit/event/world/WorldSaveEvent.html> — `fetch` — 世界保存时触发；可用于 checkpoint/水位思路。
- **S84** WorldEdit Documentation: Edit Sessions — <https://worldedit.enginehub.org/en/latest/api/concepts/edit-sessions/> — 访问 2026-12-18 — `fetch` — 用于：`EditSession` 的 extent stack；`EditSessionEvent` 是“hook into WorldEdit’s changes in an efficient manner”的正规扩展点；`rawSetBlock` 在 `BEFORE_CHANGE` 后使用的 extent 上运行；`BEFORE_REORDER` 在 reorder/batching 之后；关闭 session 时刷新队列。
- **S85** `EditSessionEvent` Javadoc（WorldEdit 7.4.0）— <https://docs.enginehub.org/javadoc/com.sk89q.worldedit/worldedit-core/7.4.0/com/sk89q/worldedit/event/extent/EditSessionEvent.html> — 访问 2026-12-18 — `fetch` — 用于：事件在创建 EditSession 期间触发多次；logger 建议拦截 `Stage.BEFORE_CHANGE`；在 `BEFORE_HISTORY` 注入的 extent 会**被 `rawSetBlock` 跳过**；拦截器需同时考虑两个阶段。说明 WorldEdit 的 hook 有阶段/绕过条件，不是完整事务日志。
- **S86** WorldEdit Documentation: Configuration — <https://worldedit.enginehub.org/en/latest/config/> — 访问 2026-12-18 — `fetch` — 用于：`defaultChangeLimit=-1`、`maxChangeLimit=-1` 是“一次操作可设置的方块数/上限”的安全限制，不是变更日志；`-1` 表示无限制。
- **S87** WorldEdit GitHub README — <https://github.com/EngineHub/WorldEdit> — 访问 2026-12-18 — `fetch` — 用于：WorldEdit 以 **GPL v3** 开源；支持 Bukkit/Spigot/Paper 等；仓库当前开发线到 7.4.7 Beta（2026-12）；README 要求 Java ≥ 25（主分支状态，不代表 7.4 旧版本的运行要求）。许可证与版本漂移提醒。
- **S88** PaperMC/Paper `LICENSE.md` — <https://raw.githubusercontent.com/PaperMC/Paper/080a72f2/LICENSE.md> — 访问 2026-12-18 — `search` — 用于：Paper 继承 Bukkit/Spigot/CraftBukkit 的许可，按 **GPL v3** 发布（部分作者代码为 MIT）；`paper-api` 中也有 `LICENCE.txt`（“We're GPL”）。用于适配器模块许可证风险提示，不是法律意见。

## E. GPU / 加速器

- **S90** NVIDIA CUDA Toolkit End User License Agreement — <https://docs.nvidia.com/cuda/eula/index.html> — 访问 2026-12-18 — `search` — 用于：CUDA Toolkit 是 NVIDIA 专有 EULA 软件（与开源库不同）；部署需遵守再分发条款。
- **S91** JCuda Downloads — <http://jcuda.de/downloads/downloads.html> — 访问 2026-12-18 — `search` — 用于：JCuda 以 MIT/X11 许可发布；属于第三方绑定，不是 NVIDIA 官方 Java API。
- **S92** `org.lwjgl:lwjgl-vulkan` Maven POM — <https://repo1.maven.org/maven2/org/lwjgl/lwjgl-vulkan/3.3.3/lwjgl-vulkan-3.3.3.pom> — 访问 2026-12-18 — `search` — 用于：LWJGL 为 BSD-3-Clause；可用作 Vulkan/OpenCL 的 Java 绑定候选（仅为许可证/存在性核实）。
- **S93** TornadoVM FAQ — <https://tornadovm.readthedocs.io/en/latest/faq.html> — 访问 2026-12-18 — `search` — 用于：TornadoVM 以 Apache 2.0 发布，可把部分 Java 代码加速到 GPU/多核 CPU；说明“Java 到 GPU”存在框架路线，但引入运行时/驱动与编译链，首版不采用。
- **S94** NVIDIA CUDA C++ Best Practices Guide — <https://docs.nvidia.com/cuda/cuda-c-best-practices-guide/index.html> — 访问 2026-12-18 — `fetch` — 用于：GPU 优化首要是减少 host↔device 传输（带宽远低于设备内部带宽）；SIMT 下要特别关注控制流指令；CUDA Runtime 不保证跨版本二进制兼容、需随应用分发；支撑“分支密集、稀疏、逐方块低延迟不适合首版上 GPU”的推断。

## F. 本地实测证据（`local`，非 URL；仅代表本机、本时点）

> 本机环境：Windows 11，Azul Zulu OpenJDK **21.0.4**（`Zulu21.36+17-CA`，build 21.0.4+7-LTS），Apache Maven **3.9.8**。本地仓库为默认 `%USERPROFILE%\.m2\repository`。这些是**环境事实**，不是对 CI/其他机器的保证。

- **L01** JDK 模块/API 实测：`java --list-modules` 输出包含 `java.base@21.0.4` 与 `jdk.incubator.vector@21.0.4`；`javap java.lang.foreign.Arena` 可见 `Arena` 接口（`ofAuto/global/ofConfined/ofShared/allocate/scope` 等），位于 `java.base`。用于确认 FFM/Vector 的类在 JDK 21 中存在，但按 S02/S03 仍是 preview/incubator。
- **L02** 本地 Maven 缓存（用于离线构建评估）：
  - 有：`it.unimi.dsi:fastutil`（8.5.15、8.5.6；其中 8.5.15 的 jar 为 23,730,770 字节；**没有** `fastutil-core`）；`com.google.guava:guava`（33.3.1-jre 等）；`org.junit.jupiter:junit-jupiter`（5.12.2、5.10.2）及对应 platform 1.12.2/1.10.2；`com.github.luben:zstd-jni`（**1.5.5-11**，6,776,400 字节）；`org.iq80.snappy:snappy`（0.4，纯 Java 的旧事实标准实现之一）；`com.zaxxer:SparseBitSet`（1.3）；`io.papermc.paper:paper-api`（1.21.4-R0.1-SNAPSHOT，带时间戳快照 2025-09-25）；`org.spigotmc:spigot-api`（1.20.4-R0.1-SNAPSHOT）。
  - 未见：`org.eclipse.collections:*`、`org.roaringbitmap:RoaringBitmap`、`org.agrona:agrona`、`org.jctools:*`、`org.lz4:lz4-java`、`org.xerial.snappy:snappy-java`、`org.openjdk.jmh:*`、`maven-enforcer-plugin`、checkstyle 等。
  - Maven 插件：compiler 3.13.0/3.15.0、surefire 3.2.5/3.5.6、resources 3.3.1、jar 3.4.1、install/deploy 3.1.2 可用。
- **L03** Paper API jar 事件类核对：`paper-api-1.21.4-R0.1-SNAPSHOT.jar` 中 `org/bukkit/event/block/` 含 `BlockPlaceEvent`、`BlockBreakEvent`、`BlockExplodeEvent`、`BlockFadeEvent`、`BlockFormEvent`、`BlockSpreadEvent`、`BlockGrowEvent`、`BlockPhysicsEvent`、`BlockPistonExtendEvent`、`BlockPistonRetractEvent`、`BlockFromToEvent`、`FluidLevelChangeEvent`、`BlockBurnEvent`、`BlockIgniteEvent`、`BlockMultiPlaceEvent`、`EntityBlockFormEvent`、`BlockFertilizeEvent`、`LeavesDecayEvent`、`MoistureChangeEvent`、`BlockDispenseEvent`、`BlockShearEntityEvent`、`SpongeAbsorbEvent`、`TNTPrimeEvent` 等；**未见**名为 `FluidFlowEvent` 的类。`org/bukkit/event/world/` 含 `ChunkLoadEvent`、`ChunkUnloadEvent`、`ChunkPopulateEvent`、`WorldSaveEvent`、`WorldLoadEvent`、`WorldUnloadEvent`、`StructureGrowEvent` 等；`org/bukkit/event/entity/` 含 `EntityChangeBlockEvent`、`EntityExplodeEvent` 等；`org/bukkit/event/player/` 含 `PlayerBucketEmptyEvent`、`PlayerBucketFillEvent`、`PlayerBucketFishEvent`、`PlayerBucketEntityEvent`。注意：以上仅为 1.21.4 快照 jar 的类清单；其它版本需复核。
- **L04** fastutil 8.5.15 字节码检查（`javap`）：`it.unimi.dsi.fastutil.Hash` 中 `DEFAULT_INITIAL_SIZE=16`、`DEFAULT_LOAD_FACTOR=0.75f`；`IntOpenHashSet` 的槽位字段为 `int[] key`（无单独占用数组，`containsNull` 处理 0 值），`LongOpenHashSet` 的槽位字段为 `long[] key`；`Long2ObjectOpenHashMap` 为 `long[] key` + `Object[] value`；`LongArrayFIFOQueue`、`LongHeapPriorityQueue`、`LongBigArrayBigList` 等类存在。jar 内 12,901 个条目，大小 23.7 MB（见 L02）。
- **L05** 本地 POM 的许可证字段：`fastutil-8.5.15.pom` → Apache License 2.0；`zstd-jni-1.5.5-11.pom` → BSD 2-Clause；`SparseBitSet-1.3.pom` → Apache 2.0；`org.iq80.snappy:snappy:0.4` → Apache 2.0；`junit-jupiter-5.12.2.pom` → Eclipse Public License v2.0；`paper-api` 快照 POM 的 license 字段为空（许可证依据见 S88）。
- **L06** 项目骨架现状（2026-12-18 22:00 左右读取，交付前复核模块与版本未变）：`starbeam/pom.xml` 使用 `maven.compiler.release=21`、`junit.version=5.12.2`、`maven-compiler-plugin 3.13.0`、`maven-surefire-plugin 3.2.5`；`<modules>` 为 `starbeam-core`、`starbeam-seal`、`starbeam-reference`；无第三方运行时依赖。此状态可能由 lead 随后调整，以最终仓库为准。

## G. 检索限制与未核实事项

1. **JEP 页面直连抓取失败**：`openjdk.org/jeps/*` 在本轮多次直接 `web_fetch` 返回 HTTP 404（工具侧错误），因此 JEP 的状态/内容以官方页面在搜索索引中的摘要、Oracle/Inside.java 等交叉印证，并用本机 JDK 21 实测补强；版本状态（preview/incubator/final）为核心结论，建议在最终定稿前人工打开 JEP 页面复核一次。
2. **没有项目内基准**：本文所有速度、内存、压缩比、队列延迟、GC 影响都是文献事实、数学推算或工程推断，未在本项目 1024³ 数据上测得；`[待实验]` 条目见 06 §10。不得把它们写成已达标。
3. **服务器尚未建成**：Paper API 事件覆盖来自 Javadoc 与缓存 jar；没有真实服务器验证事件顺序、取消、合并、WorldEdit/FAWE、`/setblock`、`/fill`、区块加载线程等行为。相关结论标为评估/推断。
4. **CVE 与维护状态**：lz4-java 停止维护与 CVE-2025-12183 来自官方 README、Sonatype 公告与检索摘要；未独立复现漏洞；结论采取保守回避。其他库是否存在未披露漏洞未审计。
5. **版本漂移**：最新版本号取 2026-12-18 的 Maven 元数据；本机缓存版本更旧（fastutil 8.5.15、zstd-jni 1.5.5-11 等）。离线构建以缓存版本为准，联网升级前需重新评估 API/漏洞/许可证。
6. **许可证不是法律意见**：Paper API、WorldEdit 是 GPL-3.0；核心与可选模块的最终分发方式、是否构成衍生作品，需要 lead/用户按项目许可证策略确认。
7. **“最新 JDK”**：本文以 Java 21 为基线；检索时看到 JDK 26 已于 2026-03-17 发布、JDK 25 为 LTS、JDK 26 的 Vector API 仍 incubator；没有对新版本做全面调研，不构成升级建议。
