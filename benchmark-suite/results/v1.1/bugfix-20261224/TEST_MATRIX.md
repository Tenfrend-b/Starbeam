# Bugfix 验收矩阵与复跑

环境：Windows 11 x64，Zulu OpenJDK 21.0.4，16 逻辑 CPU。
旧基线（反馈审计 JAR）：`F5F9DF23E539F2AC89E90BD0DE38E4B9B2F6230514AE6DD347E700D9FAFA2B70`（406,895 B）。
修复后 JAR：`BFD81F0F29E45A289716108DBB96171D4E2DE43CD887EF10588AA1D7E9A6D34C`（445,870 B）。

## 1. 全量回归

```powershell
cd "C:\Users\tenfr\Documents\deepseek-harness\第四工作区\starbeam-project\starbeam"
mvn -o -q test
```

结果（[evidence/test-counts.txt](evidence/test-counts.txt)，完整输出 [evidence/full-reactor-test.log](evidence/full-reactor-test.log)）：

```text
starbeam-core          tests=9    fail=0
starbeam-reference     tests=12   fail=0
starbeam-engine        tests=187  fail=0
starbeam-bridge        tests=20   fail=0
starbeam-standalone    tests=28   fail=0
starbeam-paper         tests=12   fail=0
starbeam-platform      tests=35   fail=0
TOTAL tests=303 fail=0 err=0 skip=0
```

本轮新增/扩展的测试类：

- engine：`SealEngineAuditTest`（14）、`BinaryStarMapSummaryTest`（14）、`SealEngineFeedbackRegressionTest`（8）、`SealEngineNestedCavityStressTest`（2）、`SealEngineBoundaryDifferentialTest`（1 个多场景差分）、`StarbeamRuntimeTest`（3→10）。
- standalone：`HeadlessBridgeTest`（5→6）、`StandaloneCoreTest`（6→9）。
- platform：`PlatformHostTest`（11→13）。

## 2. 反馈探针（D-01/D-03/D-04/D-06/D-07/D-08）

反馈包位置：`C:\Users\tenfr\Documents\deepseek-harness\第四工作区\feedback-20261224\Starbeam-1.1-开发者反馈包\evidence`。

```powershell
$ev = "C:\Users\tenfr\Documents\deepseek-harness\第四工作区\feedback-20261224\Starbeam-1.1-开发者反馈包\evidence"
$fixed = "...\bugfix-20261224\Starbeam-1.1-standalone-fixed.jar"
javac -encoding UTF-8 -cp "$fixed;starbeam-standalone\target\classes" -d evidence\classes "$ev\sources\*.java"
java -Xmx2g -cp "$fixed;evidence\classes" CounterexampleClean
java -Xmx2g -cp "$fixed;evidence\classes" MapApiProbe
java -Xmx2g -cp "$fixed;evidence\classes" BoundsProbe
java -Xmx2g -cp "$fixed;evidence\classes" DupChangeProbe
java -Xmx2g -cp "$fixed;evidence\classes" RuntimeOverflowProbe
java -Xmx2g -cp "$fixed;evidence\classes" PauseSaveProbe
```

输出见 `evidence/probes-jar/`（用最终 jar 运行）与 `evidence/probes/`（用 target/classes 运行）。关键结果：

- `CounterexampleClean`：`engineSealed=false, bfsSealed=false, builtinVerify.ok=true, builtinPartitionEqual=true`，`COUNTEREXAMPLE NOT REPRODUCED`（`-Dstarbeam.engine.fastNegation=false` 也通过）。
- `MapApiProbe`：默认构造 `columnMask=63 allSixHit=true minX/maxX=0/15`；直接挖 3³ 腔 A=27、SEALED。
- `BoundsProbe`：`1029`、`valid|2^32`、`-1` 的 `isA=false`、`groupOf=-1`，无异常。
- `DupChangeProbe`：`actualToggles=1 changes=3`（旧 2）；输入列表最后一项为 barrier，last-write-wins 后 final barrier=true（探针标签写 `last=passable` 与列表不符；另由 `[barrier,passable]` 单测确认 last=passable→final passable/actualToggles=0）。
- `RuntimeOverflowProbe`：submit1 ACCEPTED、submit2 OVERLOADED(QUEUE_FULL)、submit3 在 RESYNCING 中 ACCEPTED；resume 后 `RUNNING accepted=3 applied=3 queue=0`，后续提交 ACCEPTED、查询 Current。
- `PauseSaveProbe`：saveGroupArchive/saveSbm/loadGroupArchive 后均 `paused=true`。

## 3. 外部 fuzz / 归档校验（修复后引擎）

```powershell
javac -encoding UTF-8 -cp "starbeam-engine\target\classes;starbeam-core\target\classes" -d evidence\classes "$ev\sources\*.java"
java -Xmx3g -cp "starbeam-engine\target\classes;starbeam-core\target\classes;evidence\classes" FuzzContinue 20 150
java -Xmx3g -Dstarbeam.engine.tinyGroupCells=1 -cp ... FuzzContinue 12 120
java -Xmx3g -Dstarbeam.engine.tinyGroupCells=100000000 -cp ... FuzzContinue 12 120
java -Xmx3g -cp ... FuzzContinue 8 100
java -Xmx3g -cp ... DupFuzz 20 150
java -Xmx3g -cp ... ArchiveFuzz 20 40
java -Xmx3g -cp ... FuzzOracle 8 100
```

日志在 `evidence/fuzz/` 与 `evidence/`：

- `FuzzContinue`：默认 3,000、tiny=1 1,440、tiny=1e8 1,440、默认追加 800；连同修复后早期 3,040 批，共 **9,720 批 0 failures**。`FuzzContinue` 的尺寸组合含非立方体。
- `DupFuzz`：20 seeds × 150 steps，全部 `DUP_OK`。
- `ArchiveFuzz`：820/820 归档往返通过。
- `FuzzOracle`：8 seeds × 100 steps 全 OK。

## 4. 内部新增压力场景

```powershell
mvn -o -q -pl starbeam-engine -am "-Dtest=SealEngineFeedbackRegressionTest,SealEngineNestedCavityStressTest,SealEngineBoundaryDifferentialTest,SealEngineAuditTest,BinaryStarMapSummaryTest" "-Dsurefire.failIfNoSpecifiedTests=false" test
```

- 16³ 反馈反例（fastNegation 开/关）。
- 32³ 非边界、面对内部开放隧道的破坏（不得快否定）；32³ 内部封闭破坏（必须命中快否定）。
- 32³ 用非 A 通道放块关闭旧 A 的开放边界（c:1→0 必须失效）。
- 48³ shell200 风格大盒：40³ 房间 → 4 格边界隧道开放 → 开放群内 7³ 屏障盒形成 5³ 闭合腔 → 破坏内壁合并到开放群 → 重封 split → 腔内放块 → 再次破壁；两闭合腔独立判定。
- 16³/32³/16×32×48 随机边界强化/A 邻格/重复矛盾批；每批独立 raw-map A 全扫描 + 空气 BFS + 深 verify。
- `SealEngineAuditTest`：旧 HEAD D-01 反例 audit=false、旧 verify=true；反射篡改 openFlag、c(p)、直接改 map 均能检出。

## 5. 性能复测

见 [perf/SUMMARY.md](perf/SUMMARY.md) 与 `perf/` 原始日志/CSV。

```powershell
# P-01 / P-02 反馈探针
java -Xmx2g -cp "$oldJar;evidence\classes" PerfProbe solid
java -Xmx2g -cp "starbeam-engine\target\classes;starbeam-core\target\classes;evidence\classes" PerfProbe solid
java -Xmx4g -cp "$oldJar;evidence\classes" PerfProbe manydetail
java -Xmx4g -cp "starbeam-engine\target\classes;starbeam-core\target\classes;evidence\classes" PerfProbe manydetail

# isOpen 场景（harness 来自 ../isopen-opt/classes；-Xmx4g 以便末尾深 verify 完成）
java -Xmx4g -XX:+UseSerialGC -cp "benchmark-suite\results\v1.1\isopen-opt\classes;$newClasses" `
  dev.starbeam.engine.IsOpenSplitBench --case shell200.interior_cycle --n 1000 --warmup 300 --raw ... --summary ...
```

`perf/SUMMARY.md` 由 `perf/summarize.py` 从 old/new CSV 与 P-01/P-02 日志生成。深校验耗时不进入 apply/total；`-Xmx1g` 的旧基准若调用新版 verify 会因深审计内存不足（200³ 7.76M A 一次 verify 约 5–17s，建议 ≥2g；R512 用 4–6g）。

## 6. 修复后本地 standalone

```powershell
mvn -o -q -pl starbeam-standalone -am -DskipTests package
java -Xmx2g -jar starbeam-standalone\target\Starbeam-1.1-standalone.jar smoke
```

`smoke`：38 passed, 0 failed；JAR 445,870 B，SHA-256 `BFD81F0F29E45A289716108DBB96171D4E2DE43CD887EF10588AA1D7E9A6D34C`；副本 `Starbeam-1.1-standalone-fixed.jar`。
