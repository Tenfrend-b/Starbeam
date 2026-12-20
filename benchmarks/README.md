# Benchmarks & evidence

Curated raw data for forkers and reviewers. Reports: [SHAPE_BENCH.md](../SHAPE_BENCH.md), [GLASS_HOUSE_AUDIT.md](../GLASS_HOUSE_AUDIT.md), [IMPLEMENTATION.md](../IMPLEMENTATION.md).

| File | What it is | How to regenerate |
|---|---|---|
| `shape-bench.csv` / `shape-bench.txt` | 19 shapes + merge scenario, per-phase timings for one-block-at-a-time build / truncate / repair / delete on the standalone engine (`ShapeBench`). Text has per-phase p50/p95/p99/max, peak groups, verify/oracle result. CSV is the same data machine-readable. | `java -Xmx3G -cp 'starbeam-engine/target/classes;starbeam-core/target/classes' dev.starbeam.engine.bench.ShapeBench benchmarks/shape-bench.csv` |
| `glass-house-placements.csv` | 2,048 most recent `BlockPlaceEvent`s by tester `Tenfrend_b` while building a glass house on the Jupiter test server (`/starbeam perf csv`). Columns: `seq,time,op,x,y,z,placed,replaced,sync_ms,engine_ms,batch_toggles,a_after,groups_after,fallback,batch`. `sync_ms` is main-thread event-sync time divided across the tracked placements of that flush; `engine_ms` is the async `BatchResult.nanos` divided across placements in that batch that produced a real transition; `same-class` placements have `engine_ms=0`. The run was place-only tracked (older build); the current build also tracks `BREAK`. | Build the 2026-12-20 glass house on a `barrier-list: [GLASS]` region while `diagnostics.track-player` matches your name, then `/starbeam perf csv`. |
| `glass-house-batches.csv` | All 2,474 event batches that produced at least one barrier/passable transition in the same glass-house run, parsed from server log `Queued event batch` lines. `previous_batch_engine_ms` is the engine time of the previous applied batch (`lastApplyMs` in the next line); covers both placements and ~384 break/other transitions. Raw server logs are not included because they contain unrelated server/chat data. | Parse `Queued event batch: locations=… toggles=… acceptedRev=… batches=… lastApplyMs=…` lines from a server log. |

## Headline numbers

- Shape suite: **41.5 s** total for ~98k edits with verification/oracle on every phase; **0 fallbacks**; build p50 **0.010–0.051 ms/block**, truncate/delete p50 **0.081–0.322 ms/block**.
- 200³ solid shell (A=7,762,392): baseline **821 ms**; single-cell edit **0.25–0.49 ms**; full-face break **377 ms cold / 158 ms hot**; heap **232 MB**.
- Glass-house run: placement engine **p50 0.067 / p95 0.306 / p99 0.607 / max 1.920 ms** (excluding the first cold op 5.651 ms); all-batch engine **p50 0.085 / p95 0.372 / p99 0.766 / max 5.682 ms** (first cold batch only >5 ms); **0 fallbacks**, **0 slowEngine alerts**; 26 interior decoration placements (`AIR→BIRCH_STAIRS/END_ROD`) cost **0 engine time**.
- Glass-house audit: 1,693 glass blocks; physical interior **2,227 passable cells** (2,204 AIR + 23 decoration); **2,227/2,227 are A**; enclosed ghost air **0**; 16 extra A cells are an **OPEN** group not physically enclosed.
- Cold region load: 192×256×192 world scan **8.5–10.7 s** on the test server (main-thread chunk loading; can trigger Paper's early-warning thread dump when >10 s; 800×256×800 cold load was killed once by watchdog). Warm `.sbm` restore of a 256³ island with A=2666 took ~27 ms.

## Caveats for fair comparison

- Numbers come from one laptop (i5-1340P, Java 17 server / Java 21 standalone JVM); standalone JVM is faster than in-server due to server load/GC. Do not compare absolute ms across machines without re-running.
- `sync_ms` includes diagnostics (`PlacementPerfTracker`) and the `Queued event batch ... runtime.statsLine()` log when enabled; disable `debug.log-batches` / `/starbeam perf off` for production A/B.
- The mod comparison in [docs/space-mod-algorithm-audit.md](../docs/space-mod-algorithm-audit.md) is a static source/architecture audit; **no same-server mod-vs-Starbeam benchmark was run**. Treat mod numbers as design/upper-bound facts, not measured speed ratios.
- `previous_batch_engine_ms` in `glass-house-batches.csv` is shifted by one row by definition (`lastApplyMs` printed on the next `Queued event batch` line is the previous batch's engine time); `0` is the first batch / no previous apply.
