**简体中文** | [English](RAW_DATA.md)

# 原始基准数据与复现输入

> 2026-12-22 从本地 `benchmark-suite` 工作副本导入，使每一项性能结论都可以被独立审计、查询和重新分析。本页是原始文件的入口；报告口径与限制仍以 [PERF_DATA_AUDIT.md](v1.1/PERF_DATA_AUDIT.md)、[ROUND2_PERF_SUMMARY.md](v1.1/ROUND2_PERF_SUMMARY.md)、[ROUND2_BENCH.md](v1.1/ROUND2_BENCH.md) 等报告为准。

## 1. 概览

- 共向 `benchmark-suite/` 导入 **1,060 个文件**：**1,019 个原样存储**，**41 个大型 CSV 无损存储为 `*.csv.gz`**。
- **存储占用 160,500,620 字节**，解压后为 **1,032,520,817 字节**原始数据（约 **659 万**文本行）。
- 完整清单见 [`RAW_DATA_MANIFEST.csv`](RAW_DATA_MANIFEST.csv)，包含压缩/未压缩两种 SHA-256、字节数与行数。
- 没有编辑或重新生成任何测量值。导入内容唯一改动是 §5 所列本地测试 RCON 密码的脱敏。

| `benchmark-suite/` 下区域 | 导入文件 | 存储 MB | 原始 MB |
|---|---:|---:|---:|
| `results/v1.1/`（第二轮：各系列 CSV、逐块步骤日志、pathb、形状、live smoke、stress-live、构建脚本、原始报告） | 683 | 125.5 | 794.4 |
| `results/kernel-mincap-all/`（模组最小上限原始 run、日志、汇总、校验、脚本） | 198 | 18.8 | 150.2 |
| `results/kernel-raised/`（放宽上限 / cadence / mincap 后续数据） | 106 | 9.1 | 72.9 |
| `results/kernel/`（第一轮 kernel 矩阵、分片、探针） | 31 | 6.2 | 14.3 |
| `results/live/` 与 `results/root-deletion-analysis/` | 11 | 0.6 | 0.6 |
| `harness/src/`、`scripts/`、`harness/run*.ps1`、`results/cpu-minute-model.csv`、`downloads/MANIFEST.md` | 31 | 0.3 | 0.3 |
| **合计** | **1,060** | **160.5** | **1,032.5** |

清单只列出本次导入新增的文件。此前已在仓库中的报告与聚合 CSV（例如 `v1.1/round2_new_percentiles.csv`、`v1.1/bench-round2/shell200_lifecycle.csv`、`kernel-mincap-all/mincap_all.csv`）保持原样，由仓库正常 Git 历史覆盖。

## 2. 校验与使用

在仓库根目录：

```powershell
# 重新哈希每个存储文件，在内存中解压全部 .csv.gz，核对字节数、SHA-256 与行数
python benchmark-suite/results/verify_raw_data.py

# 把原始 benchmark-suite 目录树（原文件名、未压缩）还原到指定目录
python benchmark-suite/results/verify_raw_data.py --extract C:\starbeam-raw
```

`--extract` 按清单的 `source_path` 写出，因此输出就是完整的本地 `benchmark-suite` 数据布局。清单列含义：

| 列 | 含义 |
|---|---|
| `repo_path` | 相对仓库根的路径；`*.csv.gz` 表示 gzip 压缩 |
| `source_path` | 相对 `benchmark-suite/` 的原始路径 |
| `storage` | `gzip` 或 `raw` |
| `bytes_stored`、`bytes_uncompressed` | 存储字节数与原文件字节数 |
| `lines` | 原文件的换行数 |
| `sha256_stored`、`sha256_uncompressed` | 存储文件与原文件的 SHA-256 |
| `redacted`、`note` | 是否替换了本地测试凭据，以及替换内容 |

临时查询可直接用 `pandas.read_csv('...csv.gz')`、`gzip.open(...)` 或 `zcat`/`gzip -dk`。每个压缩文件就是原 CSV 字节的普通 gzip 流；列、行、精度和换行均未改变。

## 3. 数据覆盖

- **第二轮引擎**（`results/v1.1/`）：`round2_new_perf.csv.gz` / `round2_new_steps.csv.gz`（最终引擎，21,066 行 / 517,100 个逐块步骤）、旧基线、快否定开/关、初版 6B9F58F5、新形状 CSV、`bench-round2/` 探针源码、运行脚本与日志、`pathb/` A/B 报告，以及 `_docs_build/` 表与模板。
- **Paper 实机**（`results/v1.1/live-smoke/` 与 `stress-live/`）：CSV、服务端日志、RCON 记录、探针/分析脚本、standalone 运行、分阶段表与运行配置。`live-smoke/backup-*` 中保留的测试世界/插件数据也一并包含。
- **太空模组 port**（`results/kernel-mincap-all/`）：17 形状 × 4 模组 port 的全部原始逐 run CSV，以及 `summary/`、`tables/`、`validation/`、`logs/`、`runstate/`、脚本和完整报告；另含早前 `kernel-raised/` 的最小上限/放宽上限/cadence 数据。
- **第一轮 kernel 对照**（`results/kernel/`、`results/live/`）：原始矩阵、分片、探针与实机日志，包括 Spark/JFR 剖析输出（`*.jfr`、`*.sparkprofile`）。
- **探针与 harness 源码**：`harness/src/`、`harness/run*.ps1`、`scripts/`、mincap 与 stress 脚本，以及 `results/v1.1/bench-round2/` 下的 `Round2Bench.java`/PowerShell/Python 文件。

历史与探索性文件（包括 `scratch/`、早期 6B 运行和结果旁保留的临时 jar）是有意保留的：它们能说明尝试过什么、哪个结果成为最终值、为什么。它们是数据，不是额外的主结论；哪些系列算最终数据由报告定义。

## 4. 未导入的内容（及原因）

以下本地材料**不在**仓库中。它们属于运行环境/工具分发而非性能数据；不导入是为了避免再分发第三方二进制和让仓库不必要地膨胀：

- `downloads/`（仅 `downloads/MANIFEST.md` 作为来源记录导入）：第三方模组 jar/zip、Paper/Forge/Fabric/Minecraft 分发与下载缓存元数据。`MANIFEST.md` 记录这些二进制的上游版本、URL、字节数与 SHA-256，但不再分发二进制本身。
- `servers/`：可运行的 Paper/Fabric/Forge 服务端目录、库、缓存、游戏世界与服务端控制台日志。
- `harness/lib/`：`fastutil` 分发 jar；`harness/out/` 与 `results/v1.1/bench-round2/{lib,out}/`：编译产物与 jar；所有 `*.class`、`*.pyc`、`__pycache__`。
- 少量由本项目构建、且正是实机/压力运行所用工件的 jar 保留在 `results/v1.1/stress-live/standalone/`、`results/v1.1/stress-live/bridge-src/`、`results/v1.1/live-smoke/backup-1.0/`；它们是 Starbeam/SBBench 工件，不是第三方工具分发。

理解 CSV 如何产生的探针/harness **源码**都在；编译后的工具二进制与第三方库 jar 不在。若审计者要重新编译，Java 源码与 `pom.xml` 在仓库中；`fastutil` 与模组/Paper jar 可按报告记录的版本从上游发布获取（原工作副本另有 `downloads/MANIFEST.md`）。

## 5. 凭据脱敏

本地基准服务器使用一次性 RCON 密码。提交前已移除这些密码；**没有改动任何计时、计数、哈希或测量行**。

- `results/v1.1/live-smoke/rcon.py`、`results/v1.1/stress-live/scripts/rconlib.py`：硬编码默认值改为 `os.environ.get("STARBEAM_RCON_PASSWORD", "")`；通过 `--password` 或 `STARBEAM_RCON_PASSWORD` 传入。
- `benchmark-suite/README.md`、`notes/live-setup.md`、`results/live/live-setup.md`、`results/v1.1/live-smoke/REPORT.md`、`results/v1.1/live-smoke/REPORT.zh-CN.md`、`results/v1.1/stress-live/REPORT.md`、`results/v1.1/stress-live/REPORT.zh-CN.md`：密码字面量替换为 `<redacted-local-test-password>`。
- 两个导入的 Python 文件在清单中标为 `redacted=yes`；其 `sha256_uncompressed` 对应提交的脱敏文件。其余清单行哈希的是导入的原始字节。
- 日志/报告中的本地绝对路径与测试机信息按实测保留，它们不是凭据。

## 6. 复跑与交叉核对

报告给出运行命令与统计定义；本目录提供它们背后的原始行。建议从以下文档开始：

- [PERF_DATA_AUDIT.md](v1.1/PERF_DATA_AUDIT.md)：哪些数字对过哪个 CSV、修正了哪些标签、还剩哪些测量限制。
- [ROUND2_PERF_SUMMARY.md](v1.1/ROUND2_PERF_SUMMARY.md)：速查数字。
- [ROUND2_BENCH.md](v1.1/ROUND2_BENCH.md)、[SCENARIOS.md](v1.1/SCENARIOS.md)：完整场景、分位、A/B 与限制。
- [kernel-mincap-all/REPORT.zh-CN.md](kernel-mincap-all/REPORT.zh-CN.md)：完整模组数据与最小上限矩阵（17 形状 × 4 模组 port）；英文版为 [REPORT.md](kernel-mincap-all/REPORT.md)。

清单/校验脚本刻意不依赖第三方库，可在任意 Python 3.8+ 运行，且不下载任何东西。
