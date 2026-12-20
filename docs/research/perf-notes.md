# 性能与验证研究笔记（perf-notes）

> 配套文档：[05 · 性能 SLO、基准与正确性验证计划](../05-performance-and-validation.md)  
> 状态：第一轮设计调研笔记（v0.1，2026-12-18）。**不是 benchmark 报告；本文没有任何 Starbeam 实现的测量结果。**  
> 作用：记录当前环境已核实事实、工具取舍依据、方法学来源、几何/内存算术复算、harness 自检计划，以及 05 中建议/估算的来源与限制。  
> 证据口径：`【已核实】` = 2026-12-18 在本机实际运行命令/读取所见；`【资料】` = 外部文档/检索所得；`【推导】` = 由定义/算术；`【估算】` = 设计估算，待实现/实测；`【建议】` = 工程建议。

## 1. 当前环境：已核实事实

以下命令在 2026-12-18 于本工作区（Windows）实际运行；仅为环境事实，**不构成性能结论**，也不代表官方验收机。

| 项 | 结果 | 证据/命令 |
|---|---|---|
| OS | Microsoft Windows NT 10.0.26200.0；PowerShell 5.1.26100.9711 | `[System.Environment]::OSVersion.VersionString`、`$PSVersionTable` |
| 逻辑处理器 | **16**（`NUMBER_OF_PROCESSORS=16`） | 环境变量；物理核/SMT/型号**未能读取**：`Get-CimInstance Win32_Processor` 与 `Win32_OperatingSystem` 返回访问被拒绝；正式基准前需在未受限环境补记 |
| JDK | **Azul Zulu OpenJDK 21.0.4**（`openjdk version "21.0.4" 2026-07-16 LTS`，Zulu21.36+17-CA，64-Bit Server VM） | `java -version` |
| Maven | **Apache Maven 3.9.8**；Maven home 为 IntelliJ 自带 Maven | `mvn -version` |
| JDK 工具 | `jfr`、`jcmd`、`jstack`、`javac` 存在；`jfr --version` = 21.0.4 | `Get-Command ...`、`jfr --version` |
| JUnit / Surefire 缓存 | JUnit Jupiter **5.12.2 / 5.10.2**（含 `junit-jupiter-params`）；Surefire **3.5.6 / 3.2.5**；Maven 插件缓存含 compiler/surefire/jar/shade/assembly 等 | `~/.m2/repository/org/junit/jupiter/...`、`.../maven-surefire-plugin` 目录列举 |
| 缓存库（仅记录，不擅自采用） | `it.unimi.dsi:fastutil:8.5.15`（还有 8.5.6）、`com.github.luben:zstd-jni:1.5.5-11`、Guava、slf4j 等存在 | `~/.m2/repository/...` 目录列举 |
| **不在缓存** | `org.openjdk.jmh`、`org.hdrhistogram`、`org.openjdk.jol`、`org.openjdk.jcstress`、（另查）`org.jctools`、`org.agrona`、`org.roaringbitmap`、`org.lz4`、`org.eclipse.collections`、`net.openhft`、`com.github.ben-manes.caffeine`、`org.jetbrains`（仅 annotations）、`com.gradle`、`jqwik` 等 | 同上；**不是完整依赖审计**，只查了与 05 工具决策相关的坐标；依赖选型归 02/06/lead |
| 未检查/未安装 | `async-profiler` 为外部 agent，不是 Maven 依赖；本机未安装/未验证。JOL/async-profiler 等作为 M3 可选 | `Get-Command` 未查 async-profiler（非 PATH 工具）；未下载 |

**直接结论：**

1. 默认离线构建/测试只能依赖 JDK + JUnit 5（+ Maven 插件缓存）；**不能**在默认 pom 中引入 JMH/HdrHistogram/JOL/jcstress，否则 `mvn -o test` 不可构建。
2. M0–M2 的基准/并发工具应以 JDK 自带（`System.nanoTime`、`ThreadMXBean`、`jfr`、`jcmd`、`jstack`、GC 日志）+ 自研 harness 为主；JFR 已可用。
3. `fastutil`/`zstd-jni` 即使缓存中有，也不是验证计划可擅自引入的依赖；它们属于存储/调研决策（02/06），若采用须由 lead 确认并纳入离线构建验证。
4. 当前环境**不能**作为对外 SLO 的验收机：CPU 型号/物理核/内存/电源计划未知，16 逻辑 CPU 也不代表 Minecraft 服务器目标硬件。05 的所有绝对数字都是待校准的起始预算。

## 2. 几何与内存算术复算

**方法**：2026-12-18 用 Python 3（工作区 bundled Python）做纯几何/组合脚本核算；未依赖 Starbeam 代码，也**不是**任何实现测量。派生公式：盒壳、L 形、隔间、棋盘、内存倍数。下列数字用于 05 §1.3/§2.6/§3；若有最终生成器实现，以“生成器 + oracle”冻结值为准。

### 2.1 结构与计数【推导】

| 结构 | 计算 | 结果 |
|---|---|---|
| 200³ 1 格厚壳 | `200³ − 198³`；`198³`；`6×198²` | 屏障 **237,608**；A **7,762,392**；B（1 群）**235,224** |
| 200³ 8 格厚壳 | `200³ − 184³`；`184³`；`6×184²` | 屏障 **1,770,496**；A **6,229,504**；B **203,136** |
| 200³ 32 格厚壳 | `200³ − 136³`；`136³`；`6×136²` | 屏障 **5,484,544**；A **2,515,456**；B **110,976** |
| 200³ 512 隔间 | 外墙/隔墙：0,25,50,…,175,199；内净每轴 `7×24+23=191`；A=`191³`；屏障=`200³−191³`；`Σ\|B_g\|` 由每房 `2(ab+ac+bc)` 求和 | A **6,967,871**；屏障 **1,032,129**；512 群；Σ\|B_g\| **1,751,088** |
| 200³ L 形（200×200×100 包围盒） | 足迹 `x<100 或 y<100`（200×200）面积 30,000；1 格边界 + z=0/99 顶底；内腔为 2D 腐蚀足迹 × 98 层；A=29,205×98；B 由 2D 邻接 + 顶底去重 | 体积 **3,000,000**；A **2,862,090**；屏障 **137,910**；B **135,830**；1 群 |
| 200³ 带 8×8 六面窗壳 | 每面 64 窗格 ×6=384；内部 198³ 中 A = 不穿过任何窗列的格（按 `(y,z)`、`(x,z)`、`(x,y)` 是否在 96..103 的窗集合逐格判定） | 屏障 **237,224**；A **7,725,400**；内部非 A **36,992**；B 中内部非 A 且邻 A 的格 **≈15,960**（邻接计数，待 oracle 精确）；OPEN |
| 200×200×51 开放竞技场 | 地板 200×200；顶棚减 16×16 天窗；四壁 + 门洞；A 条件：六向射线不穿过门/天窗；按构造用 numpy 逐格判定（“估算”） | A **1,861,860**；内部非 A **59,136**；屏障 **≈118,236**（估算，待生成器精确）；OPEN |
| 200³ 棋盘 50% | 偶格空气（4,000,000）；边界偶格 118,804；内部偶格 3,881,196；每群 6 B | A **3,881,196**；群 **3,881,196**；Σ\|B_g\| **23,287,176**；屏障 4,000,000；边界偶空气不入 A |
| 200³ 均匀随机 50% | 期望（非精确）：约 4M 空气/4M 屏障；长程 HIT 概率→几乎全部空气星封；边界逃逸空气使巨群 OPEN | A≈4,000,000；B≈数百万；**估算，待生成器固定**（小尺寸用 O0 精确） |
| 1000³ 1 格厚壳 | `1000³ − 998³`；`998³`；`6×998²` | 屏障 **5,988,008**；A **994,011,992**；B **5,976,024**；1 群 |
| 全实 1024³ | `1024³`；页面 `64³`；粗格 `16³` | **1,073,741,824** 格；262,144 页；4,096 粗格；A=0；B=0 |
| 64³ / 32³ / 16³ | `n³` | 262,144 / 32,768 / 4,096 |
| 爆炸球体（体积估算） | `4/3πr³`；半壳 `≈2/3πr³`；圆盘 `πr²`；A 损失估算 `πr²×198` | r=8：球 2,145；半≈1,072；盘≈201；A 损失≈**39,810**；r=16：球 17,157；半≈8,579；盘≈804；A 损失≈**159,241**（**估算**，离散球/边界需生成器/O2 固定） |

**页面/粗格（200 跨度，对齐/非对齐）：**

- 基点 64，200 跨度 `64..263`：每轴页 `floor(263/16)−floor(64/16)+1 = 13` → **13³=2,197** 页；粗格 `floor(263/64)−floor(64/64)+1 = 4` → **4³=64** 粗格。
- 基点 60，`60..259`：每轴页 `16−3+1=14` → **14³=2,744** 页；粗格 `4−0+1=5` → **5³=125** 粗格（非对齐上限示例）。
- 基点 12，1000 跨度 `12..1011`：每轴 64 页（`floor(1011/16)=63`）→ 262,144 页；16 粗格 → 4,096 粗格。
- L 形 200×200×100（基点 64）：页 `13×13×7 = 1,183`。

**单次改动受影响量（【推导/规格】）：**

- 01 §7 / 02 §1.1 / 03：单点候选上界 **≤ 3×1023+1 = 3070**（旧/新段单次相同；每轴两侧段互斥），不是 6×1023（更早的粗估）；射线遇 BARRIER 止，UNKNOWN 不截断段。
- 200³ 1 格厚壳外壁面中心破 1 格：内部沿法向 198 格失去星封 → A−198；补回 +198。
- 200³ 8 格厚壳：只破最外层 → A 不变（内层仍挡）；同批挖穿 8 层 → A−184；补回 +184。
- 200³ 512 隔间：破单块隔墙 → 新格星封（ΔA+ =1），连接两旧群（512→511），仍 SEALED；封回 → A−1，511→512 分裂；破外壁 → 所在房一列 24 格失去星封 → A−24，1 群 OPEN，其余 511 群 SEALED。
- 200³ L 形：破 `(0,50,50)` → 沿 x 的 198 格失星封；破 `(150,0,50)` → 98 格。
- 1000³ 壳面破 1 格 → A−998。
- 200³ 带孔壳 A 仍 7,725,400（只比完整壳少 36,992）→ **A 大 ≠ SEALED**；W09 同理。
- 200³ 腔内放 1 格（p∈A_old）：依 P6 仅 A−1（无新增 A）；若实现每次做全群 BFS 则访问 7.76M A——05 的 R01 核心风险。
- W13 chunk：16×16 墙段从 UNKNOWN→已知墙 → 256 列 × 198 格 = **+50,688 A**（初始 A = 7,762,392−50,688 = 7,711,704）。

### 2.2 内存倍数【推导】

| 项 | 200³ 1 格壳（A=7,762,392） | 1000³ 1 格壳（A=994,011,992） |
|---|---:|---:|
| A 成员位图 1 bit/格 | 0.925 MiB | 118.50 MiB |
| 4 B/A（如 group id / 索引） | **29.61 MiB** | **3.70 GiB** |
| 8 B/A（如 parent+flags） | **59.22 MiB** | **7.40 GiB** |
| 24–32 B/A 的对象 | ≈178–237 MiB | ≈22–30 GiB（不可行） |
| B 独立条目数 | 235,224 | 5,976,024 |
| B 若 8–16 B/条 | ≈1.8–3.6 MiB | ≈46–91 MiB |
| 1024³ 二值原始位图 | 128 MiB | 同 |
| W10 群对象（若每群 ~32–64 B，仅群） | 3,881,196 群 → ≈118–237 MiB（未计 B 条目/哈希） | — |

> 结论：200³ 可接受的目标必须避免 per-A 对象/大数组；1000³ **必须**用隐式/区间/稀疏 A 或明确不支持；W10 是群元数据压力场景，不纳入普通内存预算。以上仅算术，不是实现测量。

### 2.3 冷存档参照【02 设计估算，非实测】

- 02 §1.1 估算：**200 跨度典型薄壳**冷存档 **0.2–0.6 MiB 量级**；**全图 50% 独立随机二值**载荷 ≈128 MiB，含帧/目录约 **133–140 MiB**（<256 MiB，但非“远低”）；**任意逐格三值随机**熵下界 ≈**202.9 MiB**，按 barrier+unknown 双位图原始编码 ≈**260 MiB**（无法保证 <256 MiB）。
- 以上为 02 文档的设计估算；05 ARC-* 的起始目标据此设定（ARC-3 ≤1 MiB、ARC-7 不承诺远低、ARC-9 不保证 <256 MB），**不是实测**；待 02 格式/压缩实现后校准。
- 1024³ 二值位图 = `1024³/8` = 134,217,728 B = **128 MiB**；这是理论上界/下界参照，不是“总热内存”或“存档必小于”。

## 3. 工具评估与决策记录

| 选项 | 事实/来源 | 优点 | 风险/限制 | 决策 |
|---|---|---|---|---|
| **JMH** | 【资料】OpenJDK 项目：JVM nano/micro/milli/macro benchmark harness；官方推荐 Maven standalone 工程/archetype，需 annotation processor；并非只加 `jmh-core`；官方要求先读 samples、benchmark 要同行评审；samples 含 08_DeadCode、09_Blackholes、12_Forking、13_RunToRun、02_BenchmarkModes、35_Profilers 等（访问 2026-12-18）。【已核实】本机 `~/.m2` 无 `org.openjdk.jmh` | 成熟处理 DCE/Blackhole、fork、warmup、measurement、SampleTime、`-prof gc`；适合微基准 | 离线不可得；独立工程/生成器配置；对异步端到端/开环/恢复/并发快照不直接适配；并非“自动正确”（Oracle 文章亦述） | **M3 可选**；不进入 M0–M2 默认构建；候选迁移 MB-1…9；端到端仍自研 |
| **自研 harness** | 本机仅 JDK+JUnit；05 §5 | 离线；可精确控制 `t_capture/t_visible`、开环、观测者、GC 日志、恢复/故障；轻量 | 需自己做 DCE/预热/fork/统计/防错；容易写成玩具（Oracle 文章的“naive benchmark”陷阱） | **M0–M2 主用**；按 05 §5.4–5.6 自检；独立 JVM fork + 汇总器 |
| **HdrHistogram** | 【资料】HdrHistogram README（访问 2026-12-18）：高动态范围、固定内存、按配置精度；`recordValueWithExpectedInterval` 用于协调遗漏导致的缺失样本；`Recorder` 等；【已核实】未缓存 | 现成直方图/分位/校正；避免自实现 | 需要依赖；不是门禁必须；本机不可用 | 不引入；自实现 log-linear 直方图/原始数组；后续可选 |
| **JFR / `jfr` / `jcmd` / `jstack`** | 【已核实】JDK 21.0.4 可用；【资料】`jdk.jfr.FlightRecorder` API 文档存在 | 内置、低侵入、CPU/分配/GC/锁/编译事件；`jfr summary/print` | 不是计时器；profiling 本身有开销；事件名/设置以本机 `jfr` 能力为准 | **M1 起归因主工具**；不与门禁计时同开（或记录/对比） |
| **JOL** | 【资料】OpenJDK JOL：对象布局/占用/footprint；【已核实】未缓存 | 精确对象/数组占用 | 依赖；本机不可用；JOL 自 attach/agent 在受限环境可能失败 | 不用；用 `jcmd GC.class_histogram`/heap dump/NMT/代码布局核算；M3 可选 |
| **jcstress** | 【资料】OpenJDK jcstress：并发压力/QMM 测试 harness；【已核实】未缓存 | 底层 JMM 竞态 | 依赖；本机不可用；不能替代系统级线性化/快照测试 | 不用；JUnit + 确定性注入 + soak；M3 可选补充 |
| **async-profiler** | 【资料】SAP/async-profiler：低开销采样 CPU/分配 Java profiler（原项目页）；本机未安装/未验证 | CPU/分配火焰图、无 safepoint bias | 外部 agent、平台/许可、安装；非门禁 | 不用；JFR 起步；M3 可选 |
| **jqwik / LinCheck** | 【资料】属性测试/线性化工具（通用认知）；【已核实】未缓存/未验证 | 现成 PBT/线性化 | 离线不可得；学习成本 | 不用；JUnit+自写生成器/历史检查；M3 可选 |
| **ZGC/分代 ZGC** | 【资料】JEP 439（JDK 21 generational ZGC，需显式启用）；本机 JVM 为 21.0.4 | 可能降低 GC 停顿 | 换 GC≠算法优化；内存/吞吐取舍；不得只报有利配置 | 默认 G1；M3 同机对照，记录全部条件 |
| **FFM / JNI / Vector API** | 【资料】JEP 442（JDK 21 FFM 第三 preview，需 `--enable-preview`；本次 `openjdk.org/jeps/442` fetch 失败，但搜索结果/`bugs.openjdk.org/browse/JDK-8301625` 确认）；JEP 448（Vector API 第六 incubator）；【已核实】本机 JDK 21.0.4 | 原生/向量可能加速批量位运算；FFM 比 JNI 安全 | preview/incubator 边界；分发/许可/崩溃/离线；收益未知 | M0–M2 不用；M3 证据驱动、纯 Java 回退；详见 06 与 05 R09 |

**决策记录：**

- **D-PERF-01**：M0–M2 使用自研轻量 harness + JFR/GC 日志；不把 JMH 作为前置。
- **D-PERF-02**：JMH 仅在 M3 热点明确、自研 harness 分辨力不足时，以独立 benchmark 模块引入；不进入默认 `pom`/`mvn -o test`。
- **D-PERF-03**：端到端异步 SLO 必须用“从 `t_capture`/`t_sched` 到独立观测 `t_visible`”的自研驱动；即使有 JMH 也不改。
- **D-PERF-04**：直方图先用自实现（原始数组/log-linear）；不因 HdrHistogram 缺失阻塞；如需更正协调遗漏用开环记录，不靠事后校正掩盖。
- **D-PERF-05**：M0/M1 不引入原生/GPU；M3 才评估，需纯 Java 回退、差分/崩溃测试、端到端收益与评审。
- **D-PERF-06**：性能基准不在默认 `mvn test` 中设阈值；使用 `slow`/bench profile/独立 runner；结果文件只增不改。
- **D-PERF-07**：每配置独立 JVM fork（≥3），预热/测量/Cold 分列，原始样本+env+GC/JFR 保留；`INCONCLUSIVE`/`INVALID` 不算通过。
- **D-PERF-08**：所有 05 数字分标签（用户/规格/推导/建议/待测）；实现估算（02）与实测分开；报告必须带环境与范围。

## 4. 方法学笔记（与 05 §5 对应）

### 4.1 采样、分位数与置信区间【推导 + 建议】

- 对 p 分位，样本中约 `N·p` 个值低于它；尾部观测数约 `N(1−p)`。要有 ~100 个尾部观测：p99 → N≈10,000；p99.9 → N≈100,000；p99.99 → N≈1,000,000。
- 分位的 95% 秩区间近似 `Np ± 1.96√(Np(1−p))`：p99、N=10k → ±19.6 个秩（约第 9,880–9,920 个）；p99.9、N=100k → ±19.6 个秩（约第 99,880–99,920 个）。因此 N 不足时尾部估计很不稳；05 规定 p99 门禁 N≥10k、p99.9 门禁 N≥100k；不足只能标估计/探索性。
- **开环 20/s 的样本量算术**：p99 需 10k 事件 = 500 s ≈8.3 min/fork；p99.9 需 100k = 5,000 s ≈83 min/fork。故 05 对 20/s 开环只以 p99 为门禁（≥10 min/fork =12k），p99.9 用服务时间 L1（≥100k）或每 tick 10 个的 L3（10 min=120k）来补；不得用 20/s 的 60 s（1,200 事件）宣称 p99.9。
- 分位数 CI 用固定 seed bootstrap（如 10k 重采样）或二项顺序统计；报告 pooled 与 per-fork；**不能平均各 fork 的 p99**；门禁用 pooled 的 95% 上界，并检查每个 fork。
- 离群/GC 样本：raw 全保留，报告 max；如做“剔除 STW”辅助统计，须同时给 raw 与 GC 解释；不得静默裁剪。

### 4.2 协调遗漏（coordinated omission）【资料 + 设计】

- 资料：HdrHistogram README 的 `recordValueWithExpectedInterval` 说明：若只在“收到响应后再发下一个”并每 10 ms 采样，100 s 正常 + 100 s 停顿只会记录到 1 个 100 s 样本，原始直方图会严重乐观；校正后应覆盖停顿期间缺失的样本。Gil Tene “How NOT to Measure Latency”（InfoQ 页面仅获取标题/摘要）亦讨论协调遗漏、延迟分布与背压。
- 我们的做法：**开环按 `t_sched` 注入**并记录实际提交时间；`scheduled_response = t_visible − t_sched` 包含调度迟到/排队；`convergence = t_visible − t_capture` 为用户可见口径；同时记录 `dispatch_lag = t_submit_start − t_sched`，驱动迟到超阈值判 INVALID；不丢迟到事件；不通过“等响应后才发下一个”的闭环冒充开环。服务时间 L1 只用于测服务耗时分布，不替代开环。
- 对本项目：Minecraft 20 TPS、每 tick 可能多块/爆炸/WorldEdit；仅服务时间或仅 p50 会掩盖排队/GC/大群分裂。05 同时要求 L1、L2/L3、L4 饱和。

### 4.3 JVM 基准陷阱与对策

- **DCE/常量折叠**：Oracle 文章（2014）展示 distance/constant/nothing 的吞吐被 JIT 优化到相近，因为结果未消费；还展示同 JVM 混测引起去优化/慢化。→ 05 §5.5：所有输出消费到 checksum/volatile sink（JMH 用 Blackhole/返回），输入来自可变数组/预生成数据；验证 digest；每配置独立 fork。
- **预热/解释/C1/C2**：Oracle 文章及 JMH samples（`12_Forking`、`13_RunToRun`）显示 JVM 需要预热、run-to-run 波动与 fork 必要；→ 独立 JVM、多轮预热、稳态判定、至少 3 fork、冷/热分列；保留编译/去优化日志。
- **循环/常数折叠**：JMH samples 08–11 说明；自研 harness 中避免在计时区内使用编译期常量、避免让 JIT 提升整个循环；用批计时与消费；预生成坐标/期望；不把 `nanoTime` 开销当真实纳秒。
- **计时器**：`System.nanoTime` 单调；Windows 上分辨率/开销需实测（自检）；逐次计时可能 >10–50 ns，对 Column 的 <1 µs 目标影响大；快速操作用批计时求均值/吞吐，另做计时开销基线与逐 op 分布（报告其局限）。不用 `currentTimeMillis` 测间隔。
- **JMH 不是免死金牌**：官方 README 要求先读 samples、peer review；Oracle 文章也说 JMH 帮避免陷阱但不自动消除；05 的协议/原始数据/复现仍是门禁。

### 4.4 环境控制与 GC/JIT 记录

- 每次运行记录：CPU 型号/物理核/逻辑核/SMT/NUMA（本机当前读不到 → 正式前补齐）、RAM、OS build、JVM vendor/version/flags、GC/堆（`-Xms=-Xmx`）、`ActiveProcessorCount`、亲和、电源计划、后台负载、日期、git SHA、harness/workload/oracle 版本、worker/reader 数、种子、预热/测量参数、GC/JFR 路径（05 §5.6 `env.json`）。
- GC：`-Xlog:gc*,gc+heap`、JFR `jdk.GarbageCollection`、`jcmd GC.heap_info`、NMT summary；`com.sun.management.ThreadMXBean#getThreadAllocatedBytes`（HotSpot 可用性需自检；不可用用 JFR 估计并披露）；报告 GC 次数/STW max/p99/总占比/堆/RSS/direct/NMT；GC 停顿包含在 raw wall，不默认剔除；Full GC=0、STW≤5 ms 等是起始建议，M1/M2 校准。
- JIT：默认分层编译；记录编译/去优化（`-XX:+PrintCompilation`/JFR）；不用 `-Xint`/关分层作达标；冷启动单列；`-XX:+AlwaysPreTouch` 仅用于稳定延迟并记录；对比实现时独立 fork、交替顺序；不同 JVM 参数不混比。
- 控制基线：开始/结束控制（空提交/固定查询/CPU 校准）；漂移 >10% 或外部负载 → 无效；同机同日复测关键 SLO；目标硬件未知 → 不跨机承诺。
- 亲和/线程：默认不 pin，记录是否 pin；16 逻辑核下建议主线程/worker/观测者/读者核分配，避免观测者与 worker 抢核；`ActiveProcessorCount` 只影响 JVM 视角，不是 OS 隔离；不靠优先级作弊。

### 4.5 时间戳/观测者协议要点（与 04 对齐）

- `t_capture`（适配层/生成器）→ `t_sched`（开环计划）→ `t_submit_start/done` → `t_apply_start` → `t_publish`（内部参考）→ `t_visible`（独立观测者经公开 API 首次读到 revision ≥ r(e)）。05 §1.4 公式。
- `acceptedRevision`（含 fence）/`appliedRevision = snapshot.revision`/freshness gate 按 04 §3.3–3.4；API 名称以 04 最终版为准；`requiredRevision` 旧称仅作兼容说明。
- 观测者在独立线程，自旋/短 park；记录轮询间隔与观测延迟；门禁不减观测开销；若轮询开销大，优化观测（独占核、避免日志），不改用内部 `t_publish` 代替。
- 端到端 `convergence` 不含玩家→适配层捕获/网络/渲染；这些以后另有集成基准，标注以免混用。

### 4.6 Harness 自检清单（M0 必须做；不计入引擎性能）

- [ ] `nanoTime` 调用开销/分辨率/两次连读差：报告 warm 后的均摊；用于解释逐 op 计时下限。
- [ ] 空循环/空方法/仅消费的基线：验证 harness 不会把被测工作优化掉/自身开销过大。
- [ ] DCE 对照：同一函数有/无消费/digest 的输出差异；`-XX:+PrintCompilation`/汇编可选确认未消除；无消费版本应明显更快（说明 DCE 真实存在）。
- [ ] 直方图自检：对已知合成分布（如对数正态/固定序列）比较分位与 `Arrays.sort` 排序结果；桶边界/溢出/nearest-rank 公式；N=0/1 边界。
- [ ] 计时区间边界：提交/查询/批计时是否只包含定义部分；测试侧构造/日志/校验不计入；`t_visible` 观测延迟测量。
- [ ] fork 隔离：同 JVM 连续跑两场景 vs 独立 fork 的差异（教学/自检）；验证 runner 确实新 JVM。
- [ ] 环境记录模板/`env.json` 字段完整；缺失字段 `unknown`；结果目录只增不改。
- [ ] 控制基线漂移检测；驱动迟到检测（开环）；`INVALID/INCONCLUSIVE` 判定路径。
- [ ] 基线“无操作/已有正确性套件 JVM”污染检查：benchmark JVM 中不跑 JUnit/正确性全量。
- [ ] 内存/GC 采集脚本与日志解析自检（已知合成停顿/分配序列）。

### 4.7 本轮未做/限制（诚实边界）

- 未实现 harness/benchmark，未跑任何引擎性能测量；05 的所有目标都是待校准起始预算。
- 未读取 CPU 型号/物理核/内存（sandbox CIM 拒绝）；正式基线前补齐；当前 16 逻辑 CPU 不是目标机。
- 未引入 JMH/HdrHistogram/JOL/jcstress/async-profiler；工具决策见 §3，M3 再评估。
- 02/03/04 在本笔记写作时仍在收尾/更新（2026-12-18 晚）；05 已按当时最新 00 D-15…D-18、01 §4.2/4.3/5.8/7.5、04 §3.3–3.5 同步 LEAK/ΔA+/P6/freshness/fence/sidecar；最终接口/编号以冻结版为准，冻结后需再同步一次。
- W08、W09、W11 等“≈/估算”数字未由最终生成器/oracle 冻结；05 已标注；M0/M1 落地时替换为精确期望/黄金值。
- 外部资料以 2026-12-18 检索为限；JDK/Paper/库版本变化需重新核实（06 负责外部技术选型；本笔记只支撑验证方法）。

## 5. 外部来源与访问记录（2026-12-18）

| 来源 | URL | 本次获取 | 用途/注意 |
|---|---|---|---|
| OpenJDK JMH README | <https://github.com/openjdk/jmh> | 抓取成功（HTTP 200） | JMH 定位、独立 Maven 工程/archetype/annotation processor、samples 必读、benchmark 需同行评审；**未在本机缓存** |
| JMH Samples 目录 | <https://github.com/openjdk/jmh/tree/master/jmh-samples/src/main/java/org/openjdk/jmh/samples> | 抓取成功（文件列表） | 样本名（08_DeadCode、09_Blackholes、12_Forking、13_RunToRun、02_BenchmarkModes、35_Profilers 等）用于方法参考；未逐个运行 |
| Oracle: “Avoiding Benchmarking Pitfalls on the JVM” (Julien Ponge, 2014) | <https://www.oracle.com/technical-resources/articles/java/architect-benchmarking.html> | 抓取成功 | DCE/常量折叠、同 JVM 混测、fork/预热、JMH 缓解；文章较早，仅作原理参考 |
| HdrHistogram README | <https://github.com/HdrHistogram/HdrHistogram> | 抓取成功 | HDR 直方图、固定占用、`recordValueWithExpectedInterval` 与协调遗漏；**未缓存**；05 不依赖它 |
| Gil Tene, “How NOT to Measure Latency” (InfoQ) | <https://www.infoq.com/presentations/latency-pitfalls/> | 页面标题可读（摘要通过检索取得）；直接抓取受限 | 协调遗漏/尾延迟概念；仅作概念参考，未逐字引用 |
| JEP 442 FFM (Third Preview) | <https://openjdk.org/jeps/442>；JDK-8301625: <https://bugs.openjdk.org/browse/JDK-8301625> | `openjdk.org` 直抓失败（工具 404），搜索结果/`bugs.openjdk.org` 确认：JDK 21 需 `--enable-preview` | M3 原生评估；不是 M0–M2 依赖；版本/平台行为以本机 JDK 为准 |
| JEP 448 Vector API (Sixth Incubator) | <https://openjdk.org/jeps/448> | 搜索确认 | JDK 21 incubator；M3 评估，需启用模块并记录 |
| JEP 439 Generational ZGC | <https://openjdk.org/jeps/439> | 搜索确认；JDK-8310366 启用参数说明 | M3 GC 对照；不当作算法优化；默认 G1 |
| JDK 21 `FlightRecorder` API | <https://docs.oracle.com/en/java/javase/21/docs/api/jdk.jfr/jdk/jfr/FlightRecorder.html> | 搜索确认页面 | JFR 可编程 API；本机 `jfr`/`jcmd` 已核实 |
| OpenJDK JOL | <https://github.com/openjdk/jol> | 抓取成功 | 对象布局/占用工具；**未缓存**；本文只用 jcmd/heap dump/NMT 替代 |
| OpenJDK jcstress | <https://github.com/openjdk/jcstress> | 抓取成功 | 并发压力 harness；**未缓存**；JUnit+注入替代，M3 可选 |
| async-profiler | <https://github.com/SAP/async-profiler> | 搜索到项目页；未安装/未验证 | 采样 profiler；JFR 起步；M3 可选 |
| JDK 21 `ThreadMXBean` / `com.sun.management.ThreadMXBean` | （标准 JDK API；未逐页抓取） | 仅方法名参考 | CPU/分配测量 API；可用性/精度以本机自检为准，需补文档引用再对外引用 |

> 引用原则：外部资料仅作方法与背景，不将其中的数字/结论当 Starbeam 的结果；版本相关陈述标注“截至检索/待本机验证”。完整技术选型/许可证结论以 [06](../06-technology-research.md) 与 [sources](sources.md) 为准。

## 6. 与 05 的对应关系 / 后续核查

| 05 章节 | 本笔记支撑 |
|---|---|
| §0.1 证据标签 / §0.2 结论 | §1 环境事实、§2 算术、§5 来源；所有数字来源与限制 |
| §1.2–1.3 场景与规模 | §2.1 结构计数、页面/粗格、算术前提及候选上界 3070 |
| §2.6 ARC/MEM/GC | §2.2 内存倍数、§2.3 02 冷存档估算、§4.4 GC 记录 |
| §4.3 oracle | O0–O4 设计；O2 黄金数字来自 §2；O1 独立性在 05 评审 |
| §4.5–4.6 随机/穷举 | 分位/样本量（§4.1）与过渡覆盖；harness 自检（§4.6）支撑正确性测试基础设施 |
| §5 基准方法 | §3 工具决策、§4.1–4.6 方法学、§4.7 限制 |
| §6 门槛/路线 | §3 决策（JMH/原生 M3、离线约束）、§4.7 未做项 |
| §7 风险 | §2.2 内存/1000³ 算术、§4.2 协调遗漏、§4.4 GC/JIT、§4.7 环境限制 |

**下一轮需复核/更新的清单：**
1. 在未受限环境补齐 CPU 型号/物理核/内存/电源计划；把这些写入正式 env 记录与首份基准报告。
2. 待 02 冻结后核对 `.sbm` 字段/校验/原子写/CRC/SHA 与 ARC 估算；实测评测后替换 02 的“设计估算”措辞（保留出处）。
3. 待 03/04 最终版冻结后核对 SG 编号、接口名（`acceptedRevision`/`tryCurrent`/`Overloaded`/`reportGap` 等）与 §4.9 测试；同步 05 的引用/anchor。
4. M0 落地时把 O0/O1/O2/O4/O3、C 系列、随机差分、穷举、harness 自检实现为代码/测试；把 05 的预算数字与未确认项转入已冻结 gate 文件（仍标来源/待校准）。
5. 做一次“文档链接/术语一致性”检查：00/01/02/03/04/05/06/07 与 research 文件；05 中 `requiredRevision` 旧称已改为 acceptedRevision/appliedRevision/freshness（保留兼容说明）；LEAK/UNKNOWN/`passableBoundaryCount` 等应全篇一致。
6. 若引入 JMH/原生/工具，先补许可/离线/版本记录与 05 §5.10 门槛，再更新本笔记 §3。

## 7. 变更记录

- **2026-12-18 v0.1**：建立环境核实记录、工具评估（JMH 未缓存 → 自研 harness 先行）、方法学笔记（采样/分位/协调遗漏/DCE/预热/fork/GC/JIT/环境）、几何与内存算术复算、外部来源访问记录、与 05 的映射和下一轮复核清单。无任何 Starbeam 性能实测；所有估算/建议均标注。
