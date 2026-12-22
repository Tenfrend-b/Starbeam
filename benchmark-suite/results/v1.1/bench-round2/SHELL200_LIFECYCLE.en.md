[简体中文](SHELL200_LIFECYCLE.md) | **English**

# Starbeam 1.1 — shell200 lifecycle targeted probe (`SHELL200_LIFECYCLE.md`)

> 2026-12-21 21:00–21:11 · Pure Java engine probe [`Shell200Lifecycle.java`](Shell200Lifecycle.java); no server, mods or saves started.
> Data: [`shell200_lifecycle.csv`](shell200_lifecycle.csv) (6 summary rows), [`shell200_lifecycle_steps_create.csv`](shell200_lifecycle_steps_create.csv.gz) (235,224 raw step rows), [`shell200_lifecycle_steps_destroy.csv`](shell200_lifecycle_steps_destroy.csv.gz) (235,224 raw step rows); logs `shell200-lifecycle-create.log` / `shell200-lifecycle-destroy.log`; generator script `make-lifecycle.py`.
> Engine: **final A+ fixed build 31E58568** (`bench-round2/lib/starbeam-engine-1.1-opt.jar`, SHA256 `2281190a…`; SealEngine.java `31E58568…CC91D206`; class `ef8cd0cd…`). Run: Java 21, `-Xmx3G -XX:+UseSerialGC`, single JVM, **machine idle** (no other java processes during the run, CPU load≈10%).
> This is a targeted supplement to the README performance column **"initial baseline rebuild → initial creation"**; existing `round2_*` / `perf.csv` / `PERF.md` are not modified.

## 0. Shape and conventions

- **shell200 (official placement)**: 208³ domain; region 2..201; air interior 3..200 (198³ = **7,762,392** cells); outer-shell barrier = 6 faces, 198² cells each, **235,224** cells in total (a coordinate has exactly one axis ∈ {2,201} and the other two axes ∈ 3..200); source point (101,101,101). Exactly the same convention as `Round2Bench`'s `shell200` (not the old V11Bench 1024³/base0 placement).
- **Order**: `source_distance` = ascending squared distance to the source point (101,101,101), ties broken by ascending index (replicating `Geometry.orderedCells` / Round2Bench `shell_perblock_build`); teardown is in **reverse order**.
- **Timing**: **wall time** from `System.nanoTime()` before and after the `applyChanges` call, one sample per step in block-by-block phases; `total_ms` = **sum** of the per-step wall timings; `mean = total/n`; percentiles are nearest-rank (`ceil(q·n)−1`). oracle, verify, isOpen/verdict, map fill and baseline rebuild are all **excluded** from these times and listed separately.
- **Meaning of n**: for one-shot/whole-batch phases, `n` = the number of independent repeated reps (each with a fresh map/engine); for block-by-block phases, `n` = the number of steps 235,224 (one `applyChanges` per step, each `EngineChange` places/breaks only 1 cell).
- **`BatchResult.nanos`**: engine-internal timing; `batch_nanos_sum_ms` is the sum of `BatchResult.nanos` over the steps (or the single whole-batch value), listed alongside wall timing. `owner*` are the owner/reblock counters of the engine's `BatchResult` (nanoseconds/cell counts, totalled over the teardown/build phases; different phases may overlap, **do not add them up as wall-clock time**).
- **Loop wall clock** `loop_wall_ms`: the actual wall clock of the probe loop, including per-step `aCount()`, CSV writing/flushing, checkpoint printing and other overhead; it is **not pure engine time** and only serves to show overhead.
- `SEALED`: `SealEngine.isOpen(groupId)==false` and `verdictCached==true`. `verifyOk`: `e.verify().ok`; `oracleMatch`: `Arrays.equals(currentPartition(), oraclePartition())`; `sizeMatch`: groupSizes matches the expectation (complete [7762392] / empty []) and the total A count matches.

## 1. Summary results table (key numbers)

| Lifecycle phase | n | total ms | mean ms | min ms | p50 ms | p70 / p80 ms | p95 ms | p99 ms | max ms |
|---|---:|---:|---:|---:|---:|---:|---:|---:|---:|
| **One-shot initial creation** (`rebuildIndexFromMap`, Round2 final canonical values) | 2 | 1,387.74 | 693.8705 | 662.4047 | 662.4047 | 725.3363 / 725.3363 | 725.3363 | 725.3363 | 725.3363 |
| One-shot initial creation (this idle re-measurement) | 3 | 1,540.76 | 513.5859 | 497.7731 | 520.8804 | 522.1042 / 522.1042 | 522.1042 | 522.1042 | 522.1042 |
| **Cell-by-cell initial creation** (all PASSABLE → place the shell cell by cell; 235,224 steps) | 235224 | 5,590.00 | 0.0238 | 0.0007 | 0.0119 | 0.0356 / 0.0460 | 0.0720 | 0.1144 | 7.3858 |
| Whole-batch initial creation (optional; all barriers in one batch) | 2 | 36,452.49 | 18,226.2434 | 11,406.4329 | 11,406.4329 | 25,046.0538 / 25,046.0538 | 25,046.0538 | 25,046.0538 | 25,046.0538 |
| **Whole-batch teardown** (complete room → tear down the whole shell in one batch) | 3 | 64,200.54 | 21,400.1803 | 17,828.3102 | 22,135.6377 | 24,236.5931 / 24,236.5931 | 24,236.5931 | 24,236.5931 | 24,236.5931 |
| **Cell-by-cell teardown** (complete room → reverse-order block-by-block teardown; 235,224 steps) | 235224 | 111,875.11 | 0.4756 | 0.0028 | 0.0280 | 0.5592 / 0.9004 | 1.9958 | 3.0795 | 21.5238 |

| Phase | Final A / groups | SEALED / isOpen | verify / oracle | Notes |
|---|---|---|---|---|
| One-shot initial creation (canonical n=2) | 7,762,392 / 1 | isOpen not measured (not recorded in Round2) | verify=true, oracleMatch=true | p50 662.40 / total 1,387.74 / p95 725.34; Round2 final retained |
| One-shot initial creation (confirm n=3) | 7,762,392 / 1 | isOpen=false → **SEALED** | verify=true (745.3 ms), oracleMatch=true (3,377.4 ms) | reps 520.88/497.77/522.10 ms; map_fill counted separately |
| Cell-by-cell initial creation | 7,762,392 / 1 | isOpen=false → **SEALED** | verify=true (644.9 ms), oracleMatch=true (3,314.9 ms), sizeMatch=true | A/groups @25/50/75% = 778,159 / 2,252,889 / 4,171,825, always 1 group |
| Whole-batch initial creation (n=2) | 7,762,392 / 1 | isOpen=false → **SEALED** | verify=true (2,658.7 ms), oracleMatch=true (8,558.8 ms) | two reps 11,406 / 25,046 ms (large spread); not recommended as the main convention |
| Whole-batch teardown (n=3) | **0 / 0** | n/a | verify=true (5.4 ms), oracleMatch=true (2.9 ms), sizeMatch=true | reps 17,828 / 22,136 / 24,237 ms; each rep's baseline build ~1.85–2.30 s is not included |
| Cell-by-cell teardown (n=235,224) | **0 / 0** | n/a | verify=true (0.54 ms), oracleMatch=true (0.18 ms), sizeMatch=true | **Completed** within the 300 s cap; A/groups @25/50/75% = 4,171,825 / 2,252,889 / 778,159 |

## 2. Cell-by-cell initial creation (`perblock_create`) details

- **n=235,224**; **`total_ms` = 5,590.00 ms** (sum of 235,224 per-step wall timings); **mean = 0.02377 ms/step = 23.77 µs/step**.
- Percentiles: min **0.0007 ms**, p50 **0.0119 ms**, p70 0.0356, p80 0.0460, p95 **0.0720 ms**, p99 **0.1144 ms**, max **7.3858 ms** (first step 0.0691, last step 0.0668).
- Compared with other timing conventions: engine `BatchResult.nanos` totals **5,545.42 ms** (44.58 ms less than the wall total, i.e. per-call timing wrapper overhead); probe loop wall clock **6,851.87 ms** (including per-step `aCount()`, CSV writing/flushing, etc., about +1,262 ms); **for pure engine applyChanges use 5,590.00 ms**.
- Counter totals (235,224 steps): `addedA=7,762,392`, `removedA=0`, `splits=0`, `merges=117,018`, `floodRuns=0`, `pagesRebuilt=0`, `fallbackFloods=0`, `fastNegated=0`, `fastNegationMisses=0`. **There is no flood / split at all** — placing the shell cell by cell only goes through A+ creation/merging and owner reblock.
- owner/reblock counters: `ownerPagesReblocked=592,687`, `ownerCellsReblocked=7,762,392`, `ownerBlockRelabels=117,018`, `ownerReblockNanos=1,161.55 ms` (about 21% of the 5,590 ms); `ownerAdjacencyNanos=0`, `ownerFloodNanos=0`, `ownerWarmNanos=0`.
- Progression: at 25% of steps A=778,159 (1 group); at 50% A=2,252,889 (1 group); at 75% A=4,171,825 (1 group); at 100% A=7,762,392 (1 group). **A already appears at 25%; it does not appear only on the last step**; 1 group throughout, no split.
- Final checks (not included in timing): `verify()=true` 644.85 ms; `oraclePartition` comparison `oracleMatch=true` 3,314.88 ms; `sizeMatch=true`; `isOpen=false` → **SEALED**; `verdictCached=true`; `isOpen` call took 260.13 ms (separate, not included).

## 3. Cell-by-cell teardown (`perblock_destroy`) details

- **Completed 235,224/235,224 steps within the 300 s cap** (about 117 s actual). **`total_ms` = 111,875.11 ms** (sum of per-step wall); **mean = 0.4756 ms/step = 475.6 µs/step**.
- Percentiles: min **0.0028 ms**, p50 **0.0280 ms**, p70 0.5592, p80 0.9004, p95 **1.9958 ms**, p99 **3.0795 ms**, max **21.5238 ms** (first step 3.0304, last step 0.0267).
- **The distribution is heavy-tailed/bimodal**: most steps are very cheap (p50 only 28 µs), but the mean is pulled to 0.476 ms by the long tail; p95≈2 ms, p99≈3.1 ms, max 21.5 ms, and among the 235,224 steps there are **115,285 floods** (splitAttempts=115,285, split/merge=0), with floods visiting **834,395,472 cells** and 660,169 pages, pagesRebuilt=590,941, fallbackFloods=116; `fastNegated=1,733`, `fastNegationMisses=36`. **This is exactly the cost of "cell-by-cell shell teardown": not every step is expensive, but a large number of shadow columns/page recomputations produce a thick tail.**
- Compared with other timing conventions: engine `BatchResult.nanos` totals **111,601.37 ms** (wall 111,875.11 ms, difference 273.7 ms); probe loop wall clock **116,960.00 ms** (including CSV writing/`aCount`, etc., +5,085 ms); baseline map_fill 10.34 ms + full baseline build about 2 s counted separately.
- owner/reblock totals: `ownerPagesReblocked=590,954`, `ownerCellsReblocked=1,039,964,456`, `ownerBlockRelabels=0`, `ownerReblockNanos=40,500.19 ms`, `ownerAdjacencyNanos=22,326.86 ms`, `ownerFloodNanos=61,043.80 ms`, `ownerWarmNanos=26,996.85 ms` (the per-phase timings sum to more than wall time because phases may nest/overlap; raw counters are listed only and are not added up as wall clock).
- Progression: at 25% torn down → A=4,171,825 (1 group); 50% → 2,252,889 (1 group); 75% → 778,159 (1 group); 100% → **A=0 / groups=0** (1 group down to 0 throughout, no split/merge).
- Final checks: `verify()=true` 0.54 ms; `oracleMatch=true` 0.18 ms; `sizeMatch=true`.

## 4. Whole-batch teardown (`batch_destroy`, n=3) details

- Each rep: a fresh complete room (235,224 barriers; map_fill + rebuildIndexFromMap about 1.85–2.30 s, **not included**) → a single `applyChanges` passing all 235,224 `EngineChange.passable`.
- reps: **17,828.31 / 22,135.64 / 24,236.59 ms** → n=3, **total 64,200.54 ms, mean 21,400.18, p50 22,135.64, p95 24,236.59, min 17,828.31, max 24,236.59**.
- `BatchResult.nanos` totals 64,200.47 ms (almost identical to the wall total, difference 0.07 ms).
- Counters (per rep): `removedA=7,762,392`, `addedA=0`, `splits=0`, `floodRuns=0`, `pagesRebuilt=0`, `fallbackFloods=0`; `ownerPagesReblocked=2,197`, `ownerCellsReblocked=0`, `ownerReblockNanos=0.733 ms`.
- Result: **A=0 / groups=0**; `verify=true` (5.38 ms), `oracleMatch=true` (2.94 ms), `sizeMatch=true`.
- Comparison: **whole-batch teardown (17.8–24.2 s) is clearly faster than cell-by-cell teardown (111.9 s, about 5×)**, but still far slower than one-shot initial creation (0.52–0.66 s) — tearing down a complete shell is itself a high-cost operation (A− shadow columns/recomputation), and the three reps vary by ~36% (17.8→24.2 s).

## 5. One-shot initial creation (`rebuildIndexFromMap`) and whole-batch initial creation

- **canonical (Round2 final, n=2, retained)**: `p50 662.40 ms`, `mean 693.87`, `min 662.40`, `max 725.34`, `total 1,387.74 ms`, `p95 725.34`; A=7,762,392/1; verify/oracle=true. From `baseline_build/shell200` in `round2_new_percentiles.csv` (Round2 final run, tag `new-aplusfix-31e58568`).
- **This idle confirmation (n=3)**: reps **520.88 / 497.77 / 522.10 ms** → p50 **520.88 ms**, mean 513.59, total **1,540.76 ms**, min 497.77, max 522.10; about 20–25% off the canonical 662.40 (canonical was the round run on the same machine as the twolevel benchmark; this run was on an idle machine). **README/old reports can keep canonical 662.40/1,387.74 as the standard values; the idle re-measurement shows it can be as low as ~0.50–0.52 s.**
- **Whole-batch initial creation (optional, n=2)**: 11,406.43 / 25,046.05 ms → total 36,452.49, mean 18,226.24, p50 11,406.43, min 11,406.43, max 25,046.05; A=7,762,392/1, SEALED, verify/oracle=true. 2–4.5× slower than cell-by-cell (5,590 ms), and the two reps differ by 2.2×; **not recommended**.

## 6. How to read this / README recommendations

- For initial creation, prefer **one-shot `rebuildIndexFromMap`**: canonical p50 **662.40 ms** / total 1,387.74 ms (n=2; idle re-measurement ~520.9 ms). Cell-by-cell initial creation (1 barrier per step, 235,224 steps) has **pure applyChanges total 5,590.00 ms** (mean 23.77 µs/step, p50 0.0119 ms, p95 0.0720, p99 0.1144, max 7.39 ms) — about 8–11× slower than the one-shot rebuild, but it measures the engine's step cost for "a player building cell by cell". Putting all barriers in one batch is instead **11.4–25.0 s** (not advisable).
- Teardown: whole-batch one-shot teardown **17.8–24.2 s** (n=3, p50 22.14 s); reverse-order cell-by-cell teardown **111.9 s** (n=235,224, mean 0.476 ms/step, p50 0.028 ms, p95 2.00 ms, p99 3.08 ms, max 21.52 ms) — both are far slower than initial creation; the p50 of cell-by-cell teardown is misleading (most steps are cheap, but 115,285 floods / 834 million cell visits / 590,000 page recomputations pull the mean/tail up).
- Counters/checks: both cell-by-cell creation and cell-by-cell teardown end with **verify=true, oracleMatch=true, sizeMatch=true**; the complete state is **SEALED (isOpen=false, verdictCached=true)**; the teardown-complete state is A=0/groups=0.

## 7. Limitations / honest notes

- This is a **pure engine** probe: it does not include server ticks, plugin coalescing, networking, multi-thread contention or save serialization; `owner*` are engine-internal counters.
- For one-shot/whole-batch phases n is small: canonical n=2, confirm n=3, whole-batch creation n=2, whole-batch teardown n=3; the rep-to-rep spread of whole-batch creation/teardown is large (2.2× / 1.36×), so their percentiles are only order-of-magnitude references. The block-by-block phases have n=235,224 (ample samples), but each phase was run only 1 time (all steps within one run); the first step/early steps are affected by JIT/page topology construction and were warmed up in advance (warmup is not included in the data).
- `total_ms` (block-by-block) = sum of per-step wall timings; `loop_wall_ms` includes probe CSV/counter overhead; `BatchResult.nanos` is engine-internal timing; all three are listed, so state the convention when citing them (README can just use `total_ms` / per-step wall).
- This run: create phase 21:00–21:02 (109.9 s including warmup 43.9 s); destroy phase 21:04–21:08 (214.3 s including warmup 24.6 s; cell-by-cell teardown 117 s actual). During the destroy run the machine had no other heavy tasks; however, JIT/GC variation remains between the batch restore/destroy and block-by-block phases, and the reps are reported as measured.
- The geometry is Round2Bench's **208³ official placement**, not the old V11Bench 1024³/base0; it is not directly subtracted from the old `perf.csv`.

## 8. Re-running

```powershell
$b = 'results\v1.1\bench-round2'  # 在 benchmark-suite 目录下运行；先编译
javac -encoding UTF-8 -cp 'results\v1.1\bench\lib\starbeam-engine-1.1-final.jar;results\v1.1\bench\lib\starbeam-core-1.1-final.jar' -d "$b\out" "$b\Shell200Lifecycle.java"
java -Xmx3G -XX:+UseSerialGC -Dround2.tag=shell200-lifecycle -Dround2.engine=opt-aplusfix-31e58568 -cp "$b\out;$b\lib\starbeam-engine-1.1-opt.jar;$b\lib\starbeam-core-1.1-opt.jar" dev.starbeam.engine.Shell200Lifecycle --mode create --reps-rebuild 3 --reps-batch-create 2 --outdir "$b"
java ... Shell200Lifecycle --mode destroy --reps-batch-destroy 3 --destroy-cap-seconds 300 --outdir "$b\scratch\destroy_run"
python "$b\make-lifecycle.py"
```
See `Shell200Lifecycle.java` for `--mode create|destroy|check|all` and `--destroy-cap-seconds`.

