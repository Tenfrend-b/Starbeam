# Starbeam Brick-HDT core — benchmark and fusion notes

This directory contains the head-to-head validation of Starbeam's new compact **Brick-HDT
airtightness core** (`dev.starbeam.engine.brick`) against the original `airtight-engine 1.0.0`
prototype. Both sides use the same machine, JVM (`Java 21.0.4`, Windows 11 amd64, 16 CPUs) and
flags (`-XX:+UseZGC -XX:+AlwaysPreTouch -Xms4g -Xmx4g`), and the same generated worlds.

Files:

| File | Contents |
|---|---|
| [REPORT.md](REPORT.md) | Full fusion report: algorithm, changes, correctness, wins, trade-offs |
| [compare-single.md](compare-single.md) / [compare-single.csv](compare-single.csv) | Single-cell 512³/1024³ paired comparison |
| [compare-batch.md](compare-batch.md) / [compare-batch.csv](compare-batch.csv) | Batch / complex-topology paired comparison |
| `starbeam-bench.*`, `airtight-bench.*` | Raw JSON, Markdown and console logs for the single-cell suite |
| `starbeam-batch.*`, `airtight-batch.*` | Raw JSON, Markdown and console logs for the batch suite |
| [command.txt](command.txt) / [run-brick-compare.ps1](run-brick-compare.ps1) | Exact reproduction commands |

## Reproduce

From the Starbeam repository root:

```powershell
mvn -o -q -pl starbeam-engine -am -DskipTests compile
powershell -NoProfile -ExecutionPolicy Bypass -File benchmark-suite/results/v1.1/brick-hdt/run-brick-compare.ps1
```

Or via the standalone jar (built by `mvn -o -q -pl starbeam-standalone -am -DskipTests package`):

```powershell
java -Xmx4g -XX:+UseZGC -XX:+AlwaysPreTouch -Xms4g -Xmx4g `
  -jar starbeam-standalone/target/Starbeam-1.1-standalone.jar brickbench --quick
java -Xmx4g -XX:+UseZGC -XX:+AlwaysPreTouch -Xms4g -Xmx4g `
  -jar starbeam-standalone/target/Starbeam-1.1-standalone.jar brickbatch --quick
java -Xmx2g -jar starbeam-standalone/target/Starbeam-1.1-standalone.jar brickselftest
```

`brickbench` / `brickbatch` accept `--out <json>` and `--markdown <md>`; the single-cell runner also
accepts `--quick`, `--pairs N`, `--warmup N`, `--only-512`, `--only-1024`.

## Headline

- 512³ cavity (94.8M-cell sealed void): update mean **0.244 ms** vs airtight **0.341 ms**
  (-28%); p99 **0.461** vs **0.613 ms**; zero >10 ms.
- 1024³ world (445.9M-cell sealed void): update mean **0.242 ms** vs **0.361 ms**
  (-33%); p99 **0.433** vs **0.629 ms**; zero >10 ms.
- Batch: all nine measured phases faster in mean: partition **1.97/1.96** vs **2.64/2.62 ms**,
  outer plug **0.96/0.99** vs **1.25/1.28 ms**, local-random **0.816** vs **0.984 ms**,
  scattered-128-B32 **27.98** vs **48.68 ms**, scattered-128-B16 **5.89** vs **8.65 ms**,
  many-small **1.31/1.38** vs **2.24/2.22 ms**.
- Memory: **70 MiB** vs 70 MiB (512³), **212 MiB** vs 214 MiB (1024³) after initial build; the
  two-level cache is only materialised for contacted top bricks and never duplicates the graph.
- Correctness: `BrickSelfTest` **803,198 checks / 13 scenarios** pass; new JUnit
  `BrickHdtEngineTest` checks two-level composition against the cell oracle.

See [REPORT.md](REPORT.md) for the complete table and the exact per-phase analysis.
