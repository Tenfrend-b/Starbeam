# isOpen 优化轮：口径、复跑与文件

本目录是 2026-12-24 本地优化轮的留档；**未推送**。主报告 [REPORT.md](REPORT.md)。

## 1. 构建与测试

```powershell
cd "C:\Users\tenfr\Documents\deepseek-harness\第四工作区\starbeam-project\starbeam"
mvn -o -q test          # 全 reactor：218 tests，0 failures
# 或只跑本轮新增/相关 engine 测试：
mvn -o -q -pl starbeam-engine -am `
  "-Dtest=SealEngineOpenSummaryTest,SealEngineBreakFastPathTest,SealEngineSplitShortCircuitTest,SealEngineBatchBreakFastPathTest,SealEngineFloodTest,SealEngineRandomTest" `
  "-Dsurefire.failIfNoSpecifiedTests=false" test
```

`-am` 会先到 `starbeam-core`，其 Surefire 没有匹配测试，所以需要 `-Dsurefire.failIfNoSpecifiedTests=false`；精确运行整轮时直接 `mvn -o -q test`。

## 2. 核心 A/B 基准

复用 `../isopen-split/` 的 `IsOpenSplitBench` / `Round2Bench` 定义与 n。旧 jar 为 `dist\Starbeam-1.1-standalone.jar`（`C85D464C…9747`）；新引擎直接从 `starbeam-engine\target\classes` 运行（先 `mvn test` 编译）。

```powershell
# 1) 编译 harness 到本目录 classes（旧新共用同一份源码）
javac -encoding UTF-8 -cp "starbeam-engine\target\classes;starbeam-core\target\classes" `
  -d benchmark-suite\results\v1.1\isopen-opt\classes `
  benchmark-suite\results\v1.1\bench-round2\Round2Bench.java `
  benchmark-suite\results\v1.1\isopen-split\src\IsOpenSplitBench.java `
  benchmark-suite\results\v1.1\isopen-split\src\OpenAudit.java `
  benchmark-suite\results\v1.1\isopen-split\src\ApplyControl.java

# 2)（可选）同一窗口 paired 复测：每个 case 先旧 jar 后新引擎（写 baseline/）
$cases=@('shell200.interior_cycle','shell200.shadow_cycle','shell200.door_cycle',
  'shell200.wall_perblock_build','shell200.wall_perblock_destroy','box32.random_place',
  'shell64.random_place','shell64.shell_perblock_build','shell64.shell_perblock_destroy',
  'shell200.wall_batch_cycle')
foreach($c in $cases){
  powershell -NoProfile -ExecutionPolicy Bypass -File benchmark-suite\results\v1.1\isopen-opt\run-baseline-case.ps1 -Case $c
  powershell -NoProfile -ExecutionPolicy Bypass -File benchmark-suite\results\v1.1\isopen-opt\run-case.ps1 -Case $c
}

# 3) 独立重算新引擎 summary + 生成 paired 比较
python benchmark-suite\results\v1.1\isopen-opt\analyze.py
python benchmark-suite\results\v1.1\isopen-opt\compare.py
```

- 旧 harness 的 classes 来自上一提交的 `benchmark-suite/results/v1.1/isopen-split/classes`，只依赖旧 jar；新 harness 依赖新 `starbeam-engine/target/classes`。
- `run-case.ps1` / `run-baseline-case.ps1` 写 `raw/`、`summary/`、`logs/`（旧基线写 `baseline/`）。
- 默认参数：`interior_cycle` / `shadow_cycle` / `door_cycle` n=1000、warmup=300；`wall_perblock_build/destroy` n=39204；`random_place` box32 n=1500 / shell64 n=600；`shell64 shell_perblock_*` n=23064；`wall_batch_cycle` n=30、warmup=3。
- `compare.py` 的主对比基线是上一轮干净基线 `../isopen-split/summary_all_wide.csv`（旧引擎、同机较快窗口）；最终新引擎套件在 12-24 机器恢复后的窗口重跑。`baseline/` 保留慢窗口旧 jar paired 复测作漂移交叉验证，不进入主表。
- 2026-12-24 机器 CPU 状态曾漂移 2–3×（同旧 jar 可差 2–3×），故跨窗口绝对值不可直接比；必须以同窗口数据为准。`shell200.wall_perblock_destroy` 旧版需 20+ 分钟，paired 未重跑。

## 3. 独立 isOpen 对拍

```powershell
$cp="benchmark-suite\results\v1.1\isopen-opt\classes;starbeam-engine\target\classes;starbeam-core\target\classes"
java -Xmx1g -XX:+UseSerialGC -cp $cp dev.starbeam.engine.OpenAudit --mode boundary
java -Xmx1g -XX:+UseSerialGC -cp $cp dev.starbeam.engine.OpenAudit --mode shell64
```

输出已保存为 `logs/open_audit_boundary.log`（shell200 9 态 ×3 reps，全 match）与 `logs/open_audit_shell64.log`（7,687 次边界对拍，0 mismatch）。

## 4. R512

```powershell
# 环（R=479/r=32，open-world 主口径；bounded 2000 samples）
java -Xmx4g -Dfile.encoding=UTF-8 -jar starbeam-standalone\target\Starbeam-1.1-standalone.jar `
  extreme --samples 2000 --no-resync `
  --out benchmark-suite\results\v1.1\isopen-opt\r512\r512-open-test.csv `
  --md benchmark-suite\results\v1.1\isopen-opt\r512\r512-open-test.md

# R512³（三正交环，solid-rock；bounded 200 samples）
java -Xmx5g -Dfile.encoding=UTF-8 -jar starbeam-standalone\target\Starbeam-1.1-standalone.jar `
  extreme-cube --samples 200 --timeout-ms 600000 --no-resync `
  --out benchmark-suite\results\v1.1\isopen-opt\r512\r512-cube-test.csv `
  --md benchmark-suite\results\v1.1\isopen-opt\r512\r512-cube-test.md
```

完整 arguments / 输出字段见 `r512/*.log`、`r512/*.csv`；R512 的精确计数与几何定义见 [design/r512.md](design/r512.md) 以及 standalone 源码/测试。R512 部分 bounded run 在更快的机器窗口完成；绝对值只作量级，正确性以 CSV/日志中 `verify_ok=oracle_ok=sample_ok=1` 和测试为准。

## 5. 目录

- `REPORT.md`、`COMPARE.md`、`comparison.csv`、`report tables`
- `summary_all_wide.csv`、`summary_all_long.csv`、`TABLES.md`、`AUDIT.txt`：新引擎 14 个操作最终汇总与独立重算
- `raw/`、`summary/`、`logs/`：新引擎每样本 raw、Java summary、log（132,696 样本）
- `baseline/`：paired 旧 jar 的 raw/summary/log（除 wall destroy）
- `r512/`：R512 / R512³ bounded 结果
- `design/`：4 份设计/推导笔记（fastneg、page-boundary、split-short、r512）
- `classes/`：编译后的基准 harness；`run-case.ps1`、`run-baseline-case.ps1`、`analyze.py`、`compare.py`
