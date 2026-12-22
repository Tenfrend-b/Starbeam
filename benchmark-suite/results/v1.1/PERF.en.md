[简体中文](PERF.md) | **English**

# Starbeam 1.1 performance measurements: tree-free flood / page topology / A+ / lazy B (First round)

> **This is the detailed measurement of the first round (1.1-final, 8234971C…, old `V11Bench` placement: `shell200` 1024³/base0), retained for historical comparison.**
> **For the second round (2026-12-21 afternoon/evening, Path B two-level ownership + fast negation, official `Geometry.java` placement: `shell200` 208³/base2), see:**
> - [`ROUND2_BENCH.md`](ROUND2_BENCH.en.md) (second-round main report: all actions across 17 shapes, per-block percentiles, fast batches, stress, optimized-engine A/B; the entry point for all numbers)
> - [`SCENARIOS.md`](SCENARIOS.en.md) (scenario descriptions: 17 shapes + grape shape/square ring/circular ring/sphere/R512 + mod minimal-cap full coverage + Paper stress + standalone)
> - [`DEGRADATION.md`](DEGRADATION.en.md) (Second-round update: remaining cost of true splits after Path B, placement scans, complex-page/small-group boundaries)
> - [`../../../docs/12-round2-algorithms.md`](../../../docs/12-round2-algorithms.en.md) (Path A/B/hybrid, fast-negation rules and dynamic policy)
> - Data: `round2_perf.csv` / `round2_steps.csv` / `round2_percentiles.csv` (old 1.1-final baseline), `round2_new_*` (final engine, same scenarios), `round2_new_fn_off_*` (fast negation on/off), `round2_ab_*` (split policy A/B); all generated in `bench-round2/`.
> **The two rounds use different placements, so absolute numbers cannot be subtracted directly**; the 200³ numbers of this first round (2.68 ms shell break, 596–827 ms full wall, 216–264 ms door close, etc.) serve only as order-of-magnitude/mechanism comparisons against the new numbers. The first-round conclusions and files remain unchanged; only the second-round index and key changes were appended at the end.

> 2026-12-21 · pure Java engine probe (`SealEngine` + `BinaryStarMap`; no server/mod started, saves untouched)  
> **Scenario descriptions (shapes, player actions, affected blocks, mod comparison and pending tables)**: [`SCENARIOS.md`](SCENARIOS.en.md).  
> **When savings are impossible / it may be slower**: [`DEGRADATION.md`](DEGRADATION.en.md).  
> **Final engine snapshot**: `SealEngine.java` SHA256 `8234971C37DD6EC333AA3520C4401F1383AB641ABFA120F38A805A1A6E17E1F7` (mtime 2026-12-21 13:32:20); corresponds to `bench/lib/starbeam-engine-1.1-final.jar` (SHA256 `25403D29E1D797F3DED6E4E1E8173F53FC313EEF91A0C6460AC37A8ACA601DCC`, built 13:39:21).  
> Data: [`perf.csv`](perf.csv) (**925 data rows**, all raw per-run records of the final snapshot; this full run finished writing at 13:40:29, 57.2 s, `failures=0`); probe and re-run: [`bench/V11Bench.java`](bench/V11Bench.java), [`bench/run-v11-bench.ps1`](bench/run-v11-bench.ps1), [`bench/update-v11-bench.ps1`](bench/update-v11-bench.ps1), [`bench/README.md`](bench/README.md), [`bench/v11-bench.log`](bench/v11-bench.log), [`bench/engine-tests.log`](bench/engine-tests.log).  
> 1.0 reference values come from earlier runs on the same machine ([`../root-deletion-analysis/ANALYSIS.md`](../root-deletion-analysis/ANALYSIS.md), [`../kernel/KEY_FINDINGS.md`](../kernel/KEY_FINDINGS.md), historical `EngineBench 200 3` output and the task brief), **and are references from a different time/different probe/different domain placement, not a same-condition A/B**; each item is annotated below. Page-topology geometry facts come from [`PAGE_TOPOLOGY.md`](PAGE_TOPOLOGY.en.md) (pure geometry statistics; that file was not changed in this round).

> **Engine changes in this round relative to the previous report (8A7B snapshot)** (engine-core optimization; this report reflects only measurements of the final 8234971C snapshot): ① `TINY_GROUP_CELLS` default **4096 → 512** (overridable with `-Dstarbeam.engine.tinyGroupCells=N`); box10=1000, net4=2808, sphere9=3071, box16=4096, dumbbell=892, pipegrid=558 now all maintain page topology / take advanced flood; only groups <512 (thinwall 27, box5 125, box8 512→504/511 after A−1) still take the per-cell fallback. ② A+ **pure passable batches** get a new fast path (`purePassableBatch` in `applyChanges`: O(1) escape checks using line min/max summaries, looking only along the toggle's old rays for wrongly sealed old A, no longer constructing a 7.7M candidate set for whole-wall restore and no longer calling per-cell `isStarClosed`); whole-wall restore drops from 6.4–6.8 s to 68–104 ms. ③ Candidate rays for placement/mixed batches use O(1) line summaries for barrierAhead; placement rays skip old A; whole-wall split drops from 1.85–2.42 s to 0.60–0.83 s. ④ Variable-domain fix (`neighbor()` performs a `map.contains` check, replacing the static 1024-bounded offset; the Paper 224×320×224 S1 regression is fixed). ⑤ Many O(A) query/rebuild constants drop noticeably (shell128 baseline 355–467→123–151 ms, `boundaryOf` 200³ 293–330→269–270 ms, 1.04 s→0.24–0.26 s after break, verify/oracle also faster). The API/counters are unchanged.

## 0. Summary of conclusions (read this first)

1. **200³ face-centre shell break (shadow column 198 A)**: steady state 4 runs **1.41–3.60 ms** (plus rep0 2.68, fresh-engine 6.02 / 17.52; median of 7 **2.68 ms**), versus 1.0's 136–167 ms, **about 50–62× lower (median) / 38–118× (4 steady-state runs)**; even the fresh-engine first break of 17.52 ms is 7.8–9.5× lower. The cost is still a 13-page local flood: `floodVisitedCells=45,299` (12 single-cavity components expanded in bulk + early-stop; the 13 pages hold about 50,490 A cells in total, estimated from geometry; 45,299 is only 0.58% of the whole group's 7.76M), `floodVisitedPages=13`, `floodBulkComponents=12`, `pagesRebuilt=13`, `splits=0`, `fallback=0`.
2. **200³ true split / whole-wall restore (the biggest change this round)**: whole-wall separation plane (x=100, 39,204 barrier in one placement batch) **596–827 ms** (warmup 780 ms; previously 1.85–2.42 s); **single-cell door close** (1 barrier, the same 7.72M true split) **216–264 ms** (warmup 222; previously 581–786); **door open, 1 A+ cell bridging two giant groups 34–60 ms** (warmup 48; previously 121–190); **whole-wall restore A+39,204 68–104 ms** (warmup 123; previously 6,380–6,760 ms, **about 60–100×, median ~76× faster**). Whole-wall split − single-cell door close ≈ **0.38–0.56 s** (candidate/star-closure scans of 39,204 placement toggles); the diagnostic `rebuildIndexFromMap` in the split state is 460 ms, so **whole-wall true split ≈ 1.3–1.8× a full rebuild**, while whole-wall A+ restore is only ≈ 0.19× rebuild. True split remains the only O(|G|) big item at 200³ (~0.09 µs/A; door close 0.031 µs/A).
3. **Regular hot paths**: 200³ baseline `rebuildIndexFromMap` this time 4 builds **517–708 ms** (200 section 597.6/598.5/707.7; batch256 standalone baseline 517.3; median 653, n=2 measured; **large variance**; previous 8A7B snapshot was 466–469, 1.0 reference 747–922 / EngineBench 858 → still about 1.1–1.8× faster this time). A+ repair of 198 cells **0.30–1.99 ms** (median 0.58; 1.0 0.2–0.96 → comparable); single-cell internal A−1 **0.12–0.32 ms** (median 0.20; 1.0 0.43–0.51 → **2.2–2.6× faster**); A+1 **0.02–0.08 ms** (1.0 0.21–0.60 → 7–20× faster); 256 top-face batch removal **20.5–35.5 ms** (median 28.0; 1.0 152–155 → **4.3–7.6× faster**); 256-cell A+ restore **20.1–22.9 ms** (median 21.5; 1.0 20–24 → **on par**).
4. **shell64 / shell128**: shadow removal median **0.469 / 0.642 ms** vs 1.0 6.226 / 38.27 → **13.3× / 59.6× faster** (steady-state ranges: 64 0.35–0.82; 128 0.48–1.26); baseline **10.8–12.6 / 123–151 ms** vs 1.0 64.1 / 168.1 → **5.3× / 1.2× faster**; the previous version's "shell128 baseline regression candidate" has disappeared in this snapshot (the previous 355–467 was probably run/GC noise or old implementation constants). Repair 0.075 / 0.074 ms (1.0 0.122 / 0.136); true split 25.0 / 131.6 ms; door close 5.75 / 54.1 ms; wall restore 2.75 / 18.5 ms.
5. **Effect of `TINY_GROUP_CELLS` 4096→512**: box16 shadow removal **0.043–0.145 ms** (previously 4.41–8.04, **~85× faster**), A−1 **0.033–0.061 ms** (previously 4.89–6.23); box10 shadow 0.021–0.184, A−1 0.020–0.040; net4 A−1 0.026–0.112 (previously 0.76–7.49); sphere9 A−1 0.61–0.89 (this full run; the E651 subset was 0.08–0.17, see the variance note in §9); dumbbell plug reinsertion 0.104–0.345 ms with `fallback=0`, `vis=1,784`, `bulk=4`, `topo 3/2/1/0` (it truly went through the local component graph of the 2-component MULTI page); pipegrid A−1 0.086–0.938 ms, `vis=4`, `complexPages=1`, `topo 1/0/0/1`, cutting the whole 3×3 cross-section 1.303 ms, `complexPages=4`, `topo 4/0/0/4`. **There is no longer a 4k-threshold cliff among the probed shapes**; only thinwall (group 27) still takes the tiny fallback (on the order of 0.06–0.31 ms).
6. **Complex-page path works properly**: manifold (A=85,968, 1 group, 64 pages = 16 single-cavity + 48 9-component COMPLEX pages) baseline 5.3–6.7 ms; single-cell A−1 (complex page) 0.05–0.31 ms, `vis=4` i.e. early-stop, `complexPages=1`, `topo 1/0/0/1`; cutting the whole 3×3 cross-section forces a full-group flood: **15.6–31.3 ms** (first time rebuilt=64; second time rebuilt=1; previously 42.7–89.8), `vis=85,959`, `visPages=64`, `bulk=16`, `bulkPages=16`, `complexPages=48`, `topo 64/16/0/48`; restore 0.11–0.82 ms. `archive_stress`: MULTI 0.11–0.32 ms (`vis=3,148` first / `2,119` later, `bulk=2`, 4 pages), COMPLEX 0.02–0.31 ms (`vis=6`, `complexPages=1`), mixed batch 2.69 ms (`removedA=16, addedA=1, groups=12`, `fallback=1`, `topo 8/6/1/1`); all oracle-consistent.
7. **A+ fast path holds and is fast enough**: all A+ (shell repair, 256-batch restore, door open, whole-wall restore, every batch of incremental room building) have `floodRuns=0, pagesRebuilt=0, splits=0`. Incremental room building (all PASSABLE → shell barrier, 64 per batch): 32³ 103 batches in total **p50 0.456 / p95 1.426 ms**, total 65.4 ms; 64³ 373 batches in total **p50 0.484 / p95 2.769 ms**, total 330.1 ms (previously 134.6 / 744.1 ms); `removedA=0, pagesRebuilt=0`, after A+ `topoBuilt=0, dirty=0` (never-built pages stay UNBUILT), and only the first shell break builds 3/5 pages.
8. **Lazy B**: `applyChanges` does not scan B; after shell break `bDirtyGroups=1`, the first `isOpen` costs **0.894 ms** (1 µs cached afterwards); `boundaryOf` baseline **269.4 / 269.9 ms**, after shell break **260.2 / 242.2 ms** (1.0 reference 608–612 ms → **about 2.3–2.5× faster**; the previous version's 1.04 s first-call spike did not appear this time); shell64 9.4–11.6 ms, shell128 57–74 ms. Diagnostic `boundaryOf` is still ~90–100× slower than one shadow shell break.
9. **Correctness**: **all 94 check rows have `verifyOk=true`; of these 82 have `oraclePartition == currentPartition` (12 intermediate states `oracle=skipped`, still verify+size); 94/94 group sizes match expectations; no `CHECK_FAIL`**. For the same source state `mvn -o -pl starbeam-engine -am test`: **93 tests, 0 failures, 0 errors** (`SealEngineFloodTest` 14 including 200³ smoke; `VariableDomainTest` 4 including the 224×320×224 regression; `bench/engine-tests.log`, 13:42:37 BUILD SUCCESS). The engine-core report says the whole repo's `mvn -o -q test` is green (engine 93 + Paper 21).

---

## 1. Method and environment

### 1.1 What the probe does

`bench/V11Bench.java` (package `dev.starbeam.engine`, uses only the public API + `statsLine()`; `TINY_GROUP_CELLS` is read via reflection, and the fallback expectation adjusts automatically with the engine threshold) runs 16 sections sequentially in a single JVM; for each scenario:

- **Construction**: build the A shape directly with `BinaryStarMap` (`resetAllPassable`+shell barrier gives a room; or `aShape(predicate)`: after `resetAllBarrier`, set cells inside the predicate to PASSABLE and the rest to BARRIER, ensuring every cell is star-closed), then `new SealEngine(map)`.
- **Baseline**: time `e.rebuildIndexFromMap()`; `map_fill` is timed separately and not included in build.
- **Edits**: `System.nanoTime()` wraps only `e.applyChanges(List<EngineChange>)`; all `BatchResult` counters and the `topo[...]` counters of `statsLine()` are recorded as well; A+ batches additionally assert `removedA=0 / floodRuns=0 / pagesRebuilt=0`, etc.
- **Queries**: `isOpen` (cold/cached), `boundaryOf` (baseline, repeat after shell break), `verify()`, `currentPartition()`, `oraclePartition()` are timed separately and not mixed into edit time.
- **Warm state**: 3–4 warmup or steady-state loops for baseline/break-repair/edit; `warmup=true` rows are not included in summaries. True split/whole-wall restore: 1 warmup cycle + 1–2 measured cycles (200³ 2, shell64 2, shell128 1, box32 2). Small shapes: 3 baseline + 3 edit.
- **Checks**: `verify()` checks the A index/member table/intra-group connectivity/no cross-group adjacency/no dead-group leftovers; `oraclePartition()` does an independent BFS over the current A + canonical encoding and compares element by element with `currentPartition()`; `groupSizes` ascending is compared with the expected array. A failure writes `CHECK_FAIL` and makes the probe exit non-0 — this time `failures=0`.
- **Memory-ish**: after each shape's baseline, `System.gc()` and record `Runtime.totalMemory()-freeMemory()` (`heapUsedMB`), for order-of-magnitude reference only, not a footprint.

Scenario descriptions are in [`bench/README.md`](bench/README.md) and the `section/scenario/op` of `perf.csv`.

### 1.2 Run environment and snapshots

| Item | Value |
|---|---|
| Time | 2026-12-21; the final full run finished writing `perf.csv` at **13:40:29** (+08:00), taking **57.2 s** (925 data rows, 0 failures); the same day the engine jar was packaged at 13:39:21 and engine tests reached BUILD SUCCESS at 13:42:37 |
| Machine | Windows 11 10.0 amd64; 16 logical CPUs (shared machine; engine-core's tests/packaging had finished before the full run, and no other heavy JVM ran concurrently in the window) |
| JVM | OpenJDK 64-Bit Server VM 21.0.4+7-LTS (Azul Zulu 21.0.4) |
| JVM flags | `java -Xmx3G -XX:+UseSerialGC -cp "bench/out;<engine>;<core>" dev.starbeam.engine.V11Bench --out perf.csv --sections all` |
| GC | SerialGC: Copy + MarkSweepCompact (`max_heap_mb=2969`, `cpus=16`) |
| Engine snapshot | `bench/lib/starbeam-engine-1.1-final.jar`, SHA256 `25403D29E1D797F3DED6E4E1E8173F53FC313EEF91A0C6460AC37A8ACA601DCC` (190,796 bytes, built 13:39:21; `SealEngine.class` hash matches `target/classes`); source `starbeam-engine/target/starbeam-engine-1.1.jar` (**the 1.1 artifact name is `-1.1.jar`, not the old `-1.0.jar`**) |
| Source | `starbeam-engine/src/main/java/dev/starbeam/engine/SealEngine.java`, mtime 13:32:20, SHA256 `8234971C37DD6EC333AA3520C4401F1383AB641ABFA120F38A805A1A6E17E1F7`; re-checked after the full run and still `8234971C…` (not changed during the run) |
| Core snapshot | `bench/lib/starbeam-core-1.1-final.jar`, SHA256 `562A6CBDD0BE8A39B96F531A645B0609C912F0B8CFA82FFF29EBE05F3D669145` (13:06:40) |
| Thresholds/constants | `TINY_GROUP_CELLS_DEFAULT = 512` (`Integer.getInteger("starbeam.engine.tinyGroupCells", 512)`); `MAX_MULTI_COMPONENTS = 8` |
| Engine unit tests | 13:42:37 `mvn -o -pl starbeam-engine -am test`: **Tests run: 93, Failures: 0, Errors: 0, Skipped: 0** (FloodTest 14, VariableDomainTest 4, etc.; `bench/engine-tests.log`). The engine-core report says the whole repo's `mvn -o -q test` is green (engine 93, Paper 21) |

> **Snapshot history (only final results retained)**: 12:49 first snapshot (`AEB005…`) → 13:03 old jar (`00871D…`/`8A7B…`, the previous report's numbers) → 13:24 E651 (contains variable-domain AIOOBE, not used for final data) → **13:32 final `8234971C…`** (variable-domain fix, TINY=512, A+ fast path, etc.; the final `perf.csv` corresponds only to it). `bench/lib` contains only the two final jars; all 925 rows of `perf.csv` come from 8234971C.

### 1.3 Scale and shape comparison

200³ uses the default **1024³** domain, with the shell at base 0 (consistent with `EngineTestSupport.roomMap(200,0)` and `SealEngineFloodTest`; **not** the 1.0 `EngineBench` centered 412 placement). The other shapes use compact domains via `BinaryStarMap(sx,sy,sz)`, with page sizes aligned to the page counts in `PAGE_TOPOLOGY.md`:

| shape | domain/placement | A | groups (initial) | pages (non-empty) | notes (under TINY=512) |
|---|---|---:|---:|---:|---|
| shell200 | 1024³, base 0 | 7,762,392 | 1 | 2,197 | same A as 1.0 EngineBench |
| shell64 | 80³, base 8 | 238,328 | 1 | 125 | 27 full + 98 partial |
| shell128 | 144³, base 8 | 2,000,376 | 1 | 729 | 343 full + 386 partial |
| box32 | 48³, base 0, shell 34 | 32,768 | 1 | 27 | 1 full + 26 partial |
| box10 | 16³, base 0, shell 12 | 1,000 | 1 | 1 | **new**; 1 page; 1.0 baseline 0.45 ms |
| box16 | 32³, base 0, shell 18 | 4,096 | 1 | 8 | now 4,080/4,095 are both ≥512 → advanced |
| net4 | 48×16×48 | 2,808 | 1 | 9 | 2,807 ≥512 → advanced |
| dumbbell | 48×16×32 | 1,784 | 2×892 | 3 (1 2-component MULTI page) | plug 9 cells; 892 ≥512 → the MULTI page is actually reached by advanced |
| sphere9 | 32³ | 3,071 | 1 | 8 | 3,070 ≥512 → advanced |
| pipegrid | 64³ | 80,352 | 144×558 | 64 (9-component COMPLEX per page) | z=0/63 barrier caps; 558 ≥512 → page topology/COMPLEX pages are actually reached |
| manifold | 64³ | 85,968 | 1 | 64 = 16 single-cavity + 48 COMPLEX | 3×3 pipes + z=40..42 header plate |
| thinwall | 48³, base 8 | 13,824 | 512×27 | 27 (local 8/64-component geometry) | 27 <512 → still tiny fallback, topology not built |
| archive_stress | 1024³ | 11,474 | 11 | lazy: 5 built (3 single+1 multi+1 complex) | Room A/B/C + 8 singleton; Room C 27 <512 fallback |

> Synthetic shapes (pipegrid/manifold/thinwall) are not the official 17 geometries, nor valid sealed rooms. pipegrid's A=80,352 differs from 82,944 in `PAGE_TOPOLOGY.md` by the barrier caps on the two layers z=0/63; the group count and the 9-component-per-page structure are the same. box10's domain/shell are consistent with box10 in `PAGE_TOPOLOGY.md` (A=1,000, 1 page).

---

## 2. 200³ shell room: core results

All 200³ rows have `shape=shell200@1024^3(base0)`. Times are the wall-clock of a single `applyChanges` (or the corresponding call), `warmup=false` (unless noted otherwise); raw per-run values are in `perf.csv`, filtered by `section=200_shell` / `batch256`.

### 2.1 Comparison against the 1.0 reference (summary table)

| operation | 1.0 reference (ms) | 1.1 measured (ms, 8234971C) | n | 1.1 key counters | reading |
|---|---:|---:|---:|---|---|
| Baseline `rebuildIndexFromMap` (7,762,392 A) | 747–922; EngineBench 858 (kernel 747.3) | **598.5 / 707.7** (median 653.1; the same run also has 597.6 warmup and a 517.3 standalone build) | 2 | A=7,762,392; groups=1; topo built=0; heap-ish 179 MB | still faster than 1.0 (~1.1–1.8×), but **large variance this time**; the previous 8A7B was 466–469 |
| Face-centre shell break `passable(0,100,100)` → loses 198 A | 136–167 (EngineBench 146–167; kernel median 135.6; root-cover 137.4–142.4) | **1.41–3.60** (4 steady-state runs; median 2.68 over all 7 runs; fresh 6.02 / 17.52) | 7 | rem=198; splits=0; floodRuns=1; visCells=45,299; visPages=13; bulk=12; bulkPages=12; rebuilt=13; fallback=0; topo 13/13/0/0; bDirty=1 | **about 50–62× faster (median)**; steady state 38–118×; fresh first break still 7.8–9.5× lower |
| Repair face-centre `barrier(0,100,100)` → A+198 | 0.2–0.96 (EngineBench 0.74–0.96; kernel median 0.206) | **0.304–1.987** (median 0.577) | 7 | addedA=198; merges=1; floodRuns=0; pagesRebuilt=0; groups=1; bDirty=2; dirty=13 | comparable to 1.0 (median 0.58) |
| Single-cell internal A−1 `barrier(100,100,100)` | 0.43–0.51 (EngineBench 0.433–0.512) | **0.120–0.324** (median 0.199) | 3 | rem=1; splits=0; floodRuns=1; visCells=0; visPages=1; rebuilt=1; fallback=0 | **about 2.2–2.6× faster** |
| Single-cell internal A+1 `passable(100,100,100)` | 0.21–0.60 | **0.020–0.080** (median 0.030) | 3 | addedA=1; merges=1; floodRuns=0; rebuilt=0 | 7–20× faster |
| Batch removal of 256 top-face shell cells (=batch_wall K=256 remove) | 152–155 | **20.50–35.53** (median 28.0; warmup 30.49) | 2 | removedA=50,688; splits=0; visCells=56,085 (first run 56,899); visPages=52; bulk=26; bulkPages=26; rebuilt=52; topo 52/52/0/0 | **4.3–7.6× faster** |
| Batch restore of 256 top-face cells (A+50,688) | 20–24 | **20.10–22.89** (median 21.49; warmup 42.68) | 2 | addedA=50,688; merges=1; floodRuns=0; rebuilt=0; groups=1 | **on par** (1.0 20–24) |
| True split: whole wall 39,204 barrier in one batch | not measured (`ANALYSIS.md` states this explicitly) | **596.36 / 826.97** (median 711.66; warmup 780.42) | 2 | rem=39,204; splits=1; groups=2 (3,841,992 / 3,881,196); visCells=7,723,188; visPages=2,197; bulk=2,366; bulkPages=2,028; rebuilt=169 (warmup 2,197); topo 2197/2028/169/0 | first measurement; **≈ 1.3–1.8× a diagnostic rebuild (460 ms)** |
| True split: door close 1 cell A−1 (the same 7.72M group) | not measured | **215.92 / 264.19** (median 240.06; warmup 222.19) | 2 | rem=1; splits=1; groups=2; visCells=7,723,188; visPages=2,197; bulk=2,366; bulkPages=2,028; rebuilt=1 (rep1=2,197) | dominated by pure flood+relabel; ≈ 0.031 µs/A |
| Door open: 1 cell A+ bridging two giant groups | not measured | **33.67 / 60.15** (median 46.91; warmup 47.59) | 2 | addedA=1; merges=2; groups=1; floodRuns=0; rebuilt=0 | cost of merging 2 groups of ~3.9M each |
| Whole-wall restore: A+39,204 merging two giant groups | not measured | **68.04 / 103.86** (median 85.95; warmup 122.82) | 2 | addedA=39,204; merges=2; groups=1; floodRuns=0; rebuilt=0; dirty=169 | **previously 6.4–6.8 s → 68–104 ms (~60–100×)** |
| `boundaryOf` (whole-group B) | 608–612 @7.76M | baseline 269.4 / 269.9; after shell break **260.2 / 242.2** | 1/1 | baseline size=235,224 (barrier 235,224); after break size=235,420 (barrier 235,222, passable 198) | **about 2.3–2.5× faster**; the post-break spike is gone |
| `isOpen` (cached/first call) | not listed separately | baseline 0.054 / 0.003; after break **0.894** / 0.001 | 1/1 | baseline `open=false, cached=true`; after break `open=true, cached=true` | one-off 0.89 ms lazy evaluation |
| Diagnostic: `rebuildIndexFromMap` in the split state | — | **460.06** (single run, `System.gc()` before timing; immediately after two oracle runs) | 1 | A=7,723,188; groups=2; topo built=0 | diagnostic only; whole-wall split ≈ 1.3–1.8× it; wall restore ≈ 0.19× |

Baseline note: the 200 section's 3 builds = 597.6 (warmup rep0), 598.5, 707.7 ms; the batch256 section's standalone baseline 517.3 ms (warmup). In the same run, 4 builds span 517.3–707.7 ms; the difference comes mainly from GC/heap state (`-Xmx3G`, SerialGC; heap-ish 179 MB). The previous 8A7B was 466–469 ms (n=2). **We recommend engine-core re-measure the 200³ baseline separately in a clean process**; this report only gives the range faithfully and notes the variance.

The 7 break values (ms, in CSV order): `17.521` (fresh rep1), `6.017` (fresh rep2), `2.679` (rep0, after baseline verify/oracle/boundary), `1.875`, `3.596`, `2.634`, `1.412` (4 steady-state loop runs). The 7 repair values: `1.987 / 0.392 / 0.393 / 0.304 / 0.651 / 0.640 / 0.577` ms.

### 2.2 Reading: why shadow-column removal is ~20–60× faster

- 1.0's 136–167 ms is `tryFastReconnect` (R0 connectivity → detach → choose root → redirect the whole group of 7.76M), independent of the number of edited cells, ~17–26 ns/A. 1.1 only runs page-topology flood on the **affected 13 pages** (x pages 0..12, y/z page 6): 12 local single-cavity components are expanded in bulk (`bulk=12`, `bulkPages=12`), and union-find early-stops once all seeds are connected, so it stops midway through expanding the last component — actual `floodVisitedCells=45,299`, while the 13 pages hold about 50,490 A cells in total (11 full pages ×4,080 + boundary page 3,825 + 1,785, estimated from geometry); under either accounting it is far smaller than the whole group's 7.76M.
- Repair (A+198) no longer builds a candidate set: `floodRuns=0, pagesRebuilt=0, merges=1`; it only marks 13 pages dirty (`dirtyTopology=13`), leaving them to the next flood that needs them — this also explains why a single-cell internal A−1 rebuilds 1 dirty page (`pagesRebuilt=1`, 0.12–0.32 ms).
- 256 top-face batch removal: 52 pages rebuilt (x pages 3..4 × z pages 3..4 × y pages 0..12), 26 bulk components (1 each in 26 pages; the other 26 pages get local handling with holes/boundaries), visCells=56,085 (first run 56,899); 20.5–35.5 ms vs 1.0's 152–155 ms.
- 256 batch restore (A+50,688): `purePassableBatch` fast path goes directly through old rays + escape checks, 20.1–22.9 ms (1.0 20–24, on par); `pagesRebuilt=0, floodRuns=0, merges=1`.

### 2.3 Time breakdown for true split / door / whole-wall restore (key)

| step (200³, 1 group 7,762,392 A) | operation size | measured (ms, excluding warmup) | key counters | interpretation |
|---|---|---:|---|---|
| Whole-wall split `true_split_wall` | 39,204 barrier in one batch (x=100 plane) | 826.97 / 596.36 (median 711.66; warmup 780.42) | split=1; vis=7,723,188; visPages=2,197; bulk=2,366 (2,028 single pages + 169 MULTI×2); rebuilt=169 (warmup 2,197); topo 2197/2028/169/0 | the whole group has 2 components; 169 pages crossed by the wall are MULTI, 2,028 single-cavity pages are bulk |
| Door close `door_close_split` | 1 barrier | 264.19 (rebuilt=2,197) / 215.92 (rebuilt=1); warmup 222.19 | split=1; vis=7,723,188; visPages=2,197; bulk=2,366; bulkPages=2,028 | pure "single-cell A−1 true split" ≈ 0.031 µs/visited cell |
| Whole-wall split − door close | — | **~0.38–0.56 s** | same flood result (vis identical) | placement candidate scanning/star-closure checking/batch-processing cost of 39,204 toggles |
| Wall restore `wall_restore_merge` | 39,204 A in one batch (PASSABLE) | 103.86 / 68.04 (median 85.95; warmup 122.82) | add=39,204; merges=2; floodRuns=0; rebuilt=0; dirty=169 | `purePassableBatch` fast path; ≈ 0.011 µs/whole-group A (2.19 µs per wall cell); about 1.8× the door-open merge (86 vs 47 ms) |
| Door open `door_open_merge` | 1 A, one-cell door | 60.15 / 33.67 (median 46.91; warmup 47.59) | add=1; merges=2; floodRuns=0; rebuilt=0 | the merge of two giant groups itself ≈ 0.034–0.060 s (moving ~3.9M members + reindexing) |
| Wall restore − door open | — | **~0.03–0.07 s** | no flood, no page rebuild | the extra cost of 39,204 passable toggles is already small (fast path works) |
| Diagnostic: split-state `rebuildIndexFromMap` | 7.72M A (2 groups) | 460.06 | groups=2; topo built=0 | single diagnostic (in the same JVM after two oracle runs; GC before timing). True split (0.60–0.83 s) ≈ 1.3–1.8× it; wall restore 86 ms ≈ 0.19× |

**Scaling (same protocol, see §3)**:

| shape | A (after split) | whole-wall split median (ms) | µs/surviving A | door-close single-cell true split median (ms) | µs/surviving A | wall restore A+ median (ms) | µs/whole-group A (= µs/wall cell) | door-open 1-cell merge median (ms) |
|---|---:|---:|---:|---:|---:|---:|---:|---:|
| shell64 | 234,484 | 24.99 | 0.107 | 5.75 | 0.0245 | 2.75 | 0.0117 (0.716) | 0.891 |
| shell128 | 1,984,500 | 131.56 | 0.066 | 54.12 | 0.0273 | 18.50 | 0.0093 (1.165) | 7.202 |
| shell200 | 7,723,188 | 711.66 | 0.092 | 240.06 | 0.0311 | 85.95 | 0.0111 (2.192) | 46.910 |

- Whole-wall split ≈ **0.07–0.11 µs/surviving A** (including flood + rebuild + 39k placement candidates); single-cell door close ≈ **0.025–0.031 µs/A** (pure whole-group flood+relabel); wall restore ≈ **0.009–0.012 µs/whole-group A** (equivalent to 0.72/1.17/2.19 µs per restored wall cell: 3,844/15,876/39,204 toggles; each toggle's old-ray walk length is O(side), and total time is roughly linear in room size); 1-cell door merge ≈ **0.007–0.012 µs per moved A**.
- Compared with baseline rebuild: 200³ baseline this time 0.067–0.091 µs/A (517–708 ms / 7.76M); **whole-wall true split ≈ 1.0–1.6× a full rebuild** (1.3–1.8× the 460 ms diagnostic rebuild), wall restore ≈ 0.12–0.20× rebuild. In other words, A+ is no longer the problem; **the O(|G|) relabel/flood of a true split is the only big item left at 200³** (§8.1).

---

## 3. shell64 / shell128 (including scaling)

Table entries are n / median / range (ms) for `warmup=false`. 1.0 references: `toggle_1` remove median shell64 **6.226**, shell128 **38.27**; restore median 0.122 / 0.136; `RootCoverProbe` root cover shell64 4.82–21.31, shell128 31.79–33.50, shell200 137.41–142.41 (3 rounds); baseline kernel 64.1 / 168.1 / 747.3.

| operation | shell64 (A=238,328, 125 pages) | shell128 (A=2,000,376, 729 pages) | 1.0 reference |
|---|---:|---:|---|
| Baseline build (first run / range) | 12.58 first run; **10.80–12.39** (median 11.60) | 123.09 first run; **126.59–150.78** (median 138.69) | 64.1 / 168.1 |
| Shadow shell break (removes 62 / 126 A) | **0.348–0.822** (median 0.469; 7 runs) | **0.484–1.264** (median 0.642; 6 runs) | 6.226 / 38.27 |
| Repair (A+62 / A+126) | 0.040–0.305 (median 0.075) | 0.043–0.124 (median 0.074) | 0.122 / 0.136 |
| Internal A−1 (centre) | 0.047–0.106 (median 0.103) | 0.056–0.124 (median 0.056) | not listed separately |
| Internal A+1 | 0.009–0.049 (median 0.019) | 0.003–0.032 (median 0.029) | not listed separately |
| Shell-break counters | rem=62; vis=10,626; visPages=5; bulk=4; rebuilt=5; splits=0; fallback=0 | rem=126; vis=26,946; visPages=9; bulk=8; rebuilt=9; splits=0; fallback=0 | — |
| Whole-wall true split (62²/126² barrier) | **24.38–25.59** (median 24.99; warmup 28.88 rebuilt=125); vis=234,484; bulk=150 (100 single pages+25 MULTI×2); topo 125/100/25/0 | **131.56** (warmup 220.21 rebuilt=729); vis=1,984,500; bulk=810 (648 single pages+81×2); topo 729/648/81/0 | not measured |
| Door-close single-cell true split | 5.07–6.43 (median 5.75) | 54.12 (warmup 63.80) | not measured |
| 1-cell door-open merge | 0.887–0.894 (median 0.891) | 7.202 (warmup 13.69) | not measured |
| Whole-wall restore A+ | 2.39–3.11 (median 2.75; warmup 3.86) | 18.50 (warmup 15.63) | not measured |
| `boundaryOf` (baseline / after break) | 10.03–11.58 / 9.45–9.62 | 67.54–73.73 / 56.96–61.91 | not listed separately |
| `isOpen` first call after break / cached | 0.088 / <0.001 | 0.239 / <0.001 | not listed separately |
| heap-ish (after baseline GC) | 13 MB | 50 MB | — |

Reading:

- Shadow break relative to 1.0's 6.226 / 38.27 ms: **13.3× / 59.6× faster** (by median); by range shell64 7.6–17.9×, shell128 30.3–79.1×. Shadow break is not linear in |G| (200³'s A is 3.9× larger than shell128's, yet time is only ~4× larger; all are O(pages × components-per-page) local floods, vis 10,626 / 26,946 / 45,299).
- **Baseline**: shell64 10.8–12.6 ms (1.0 64.1 → 5.3× faster); shell128 123–151 ms (1.0 168.1 → 1.2× faster) — the previous 8A7B's 355–467 ms regression candidate has disappeared in this snapshot (same machine, same harness, the final 8234971C has lower O(A) query/rebuild constants); no longer listed as a regression point.
- 200³'s shadow break is still only ~4× slower than shell128's (2.68 vs 0.64 ms), while A is 3.9× larger, reflecting "local flood does not scale linearly with the whole group".
- heap-ish: shell64 13 MB vs shell128 50 MB; 200³ 179 MB; not a footprint.

---

## 4. Regular/irregular shapes, mixed batches and complex pages

All `warmup=false`; each shape's baseline passes `verify + oracle` (§7).

### 4.1 Small regular/irregular shapes (TINY=512)

| shape (A / groups) | baseline build (ms) | baseline 1.0 reference | edits (ms) | key counters / reading |
|---|---:|---:|---|---|
| box32 (32,768 / 1, 27 pages) | 2.45–4.04 (first run 4.77) | 2.97 | shadow break 0.100–0.249 (median 0.158); A−1 0.033–0.051; A+1 0.002–0.024; whole-wall split 3.36–4.94 (warmup 7.90); door close 1.58–2.06; door open 0.66–0.73; wall restore 1.37–1.55 | break rem=32; vis=4,493; visPages=3; bulk=2; rebuilt=3; topo 3/3/0/0; split vis=31,744; bulk=36 (18 single pages+9 MULTI×2); topo 27/18/9/0; fallback=0 |
| box10 (1,000 / 1, 1 page) | 0.063–0.085 (first run 0.120) | 0.45 | shadow break 0.021–0.184 (median 0.039); A−1 0.020–0.040 (median 0.022); A+1 0.008–0.036 (median 0.012); repair 0.011–0.061 | rem=10; splits=0; groups=1; **fallback=0**; vis=0 (seed in the same local comp early-stop); visPages=1; bulk=0; rebuilt=1; topo 1/1/0/0; A−1 same (rem=1: 999 ≥512 → advanced) |
| box16 (4,096 / 1, 8 pages) | 0.217–0.306 (first run 0.265) | 1.73 | shadow break **0.043–0.145** (median 0.073); A−1 **0.033–0.061** (median 0.035); A+1 0.004–0.012; repair 0.012–0.051 | rem=16 → 4,080; **fallback=0**; vis=561; visPages=2; bulk=1; bulkPages=1; rebuilt=2; topo 2/2/0/0; A−1: rem=1 → 4,095, vis=0, visPages=1, rebuilt=1, topo 1/1/0/0 |
| net4 (2,808 / 1, 9 pages) | 0.416–0.613 (first run 0.483) | 1.67 | corridor A−1 0.026–0.112 (median 0.055); A+1 0.008–0.184 (median 0.040) | 2,807 ≥512 → **fallback=0**; vis=0; visPages=1; rebuilt=1; topo 1/1/0/0; splits=0; groups=1 |
| dumbbell (1,784 / 2×892, 1 MULTI page) | 0.557–0.604 (first run 2.73) | `dumbbell_plug` 20 rounds total 6.06 ms (about 0.15 ms/edit) | pull plug (A+9) 0.017–0.092 (median 0.033); reinsert (A−9) 0.104–0.345 (median 0.118) | pull plug: add=9, merges=2, groups 2→1, floodRuns=0, rebuilt=0; reinsert: rem=9, splits=1, groups 1→2 (892/892), **fallback=0**, floodRuns=1, **vis=1,784**, visPages=3, **bulk=4, bulkPages=2**, complexPages=0, rebuilt=3 (first time)/1, topo **3/2/1/0** → the 2-component MULTI page is actually traversed through the local component graph |
| sphere9 (3,071 / 1, 8 pages) | 1.066–1.367 (first run 2.52) | — (not listed for 1.0) | sphere-centre A−1 0.612–0.889 (median 0.633); A+1 0.059–0.123 | 3,070 ≥512 → **fallback=0**; vis=0; visPages=1; rebuilt=1; topo 1/1/0/0; splits=0; groups=1 (this full run was slower; see §9 variance; E651 subset 0.077–0.171) |
| pipegrid (80,352 / 144×558, 64 pages) | 9.57–12.67 (first run 12.23) | — (not listed for 1.0) | A−1 0.086–0.938 (median 0.227); A+1 0.029–0.076; cutting the whole 3×3 cross-section **1.303**; restore 0.047 | 558 ≥512 → page topology maintained; A−1: rem=1, splits=0, groups=144, **fallback=0**, **vis=4**, visPages=1, **complexPages=1**, rebuilt=1, **topo 1/0/0/1**; cross-section cut: rem=9, splits=1, groups 144→145 (36/513 + 143×558), **vis=549, visPages=4, complexPages=4, rebuilt=4, topo 4/0/0/4**, fallback=0; restore: add=9, merges=2, floodRuns=0, rebuilt=0, topo 3/0/0/3, dirty=1 |
| thinwall (13,824 / 512×27, 27 pages) | 1.916–2.353 (first run 4.30) | — (not listed for 1.0) | single-cell A−1 0.059–0.305 (median 0.139); A+1 0.010–0.037; 5-room mixed batch 0.181; restore 0.030 | 27 <512 → still tiny fallback: A−1 rem=1, vis=26, visPages=1, **fallback=1**, rebuilt/topo not built; 5-room batch: rem=5, fallback=5, vis=130, visPages=5, groups=512, rebuilt=0; restore add=5, merges=5, floodRuns=0 |

**Effect of threshold 512**: box10 (1,000), box16 (4,096→4,080/4,095), net4 (2,807), sphere9 (3,070), dumbbell (892), pipegrid (557/549) all switched from per-cell `floodPlain` to page topology/advanced flood, and measurements dropped by 1–2 orders of magnitude (e.g. box16 shadow 4.4–8.0 → 0.04–0.15 ms; A−1 4.9–6.2 → 0.03–0.06 ms; net4 A−1 0.76–7.49 → 0.03–0.11 ms; pipegrid cross-section cut from tiny fallback 0.17 ms to COMPLEX-page flood 1.30 ms, but that is the cost of **correctly** using the page graph, still far less than per-cell over the whole group). Only groups <512 still take the per-cell fallback: thinwall 27 (0.06–0.31 ms, vis 26), Room C 27, `box8` (512→504/511 after A−1; **not in this probe; the engine-core comment notes it still falls back**) and `box5` (125). At these sizes per-cell BFS itself is tiny (on the order of 26 cells), no longer the 4k-group cliff of box16. Note: **the `box8` boundary at 512 (A=512→511 after A−1) was not measured**; add a test if it matters.

> Note: `dumbbell` in `PAGE_TOPOLOGY.md` has 1 `multi_2_8` page (611 A); under TINY=512 that MULTI page is now actually reached by advanced flood (`vis=1,784`, `bulk=4`, `topo 3/2/1/0`). The MULTI path is also covered by `archive_stress` Room A page (0,0,0); the COMPLEX path is covered by pipegrid (all 64 pages COMPLEX), manifold (48 COMPLEX) and archive_stress (page (1,1,1)).

### 4.2 archive_stress: MULTI / COMPLEX / mixed batch (1024³, 11 groups, A=11,474)

Baseline build 4.60–11.90 ms (first run 3.46; large variance); 11 group sizes = `1×8, 27, 5607, 5832`; baseline check passes. Page topology built lazily; after `settleTopology`, `topoBuilt=5` (3 single + 1 multi + 1 complex).

| operation (n=3, except mixed batch n=1) | time (ms) | key counters (final snapshot) | notes |
|---|---:|---|---|
| MULTI page: same batch `barrier(3,3,3)` + `barrier(12,3,3)` | 0.113 / 0.239 / 0.320 (median 0.239) | rem=2; splits=0; groups=11; floodRuns=1; **vis=3,148 (first; 2,119 later)**; visPages=4; **bulk=2**; bulkPages=0; complexPages=0; rebuilt=4 (first)/1; topo 4/3/1/0 | the two seeds fall in different local comps on opposite sides of the wall x=8 → must go through the local component graph (connected by detouring through other pages); no early-stop |
| MULTI restore `passable(3,3,3)+passable(12,3,3)` | 0.019–0.071 (median 0.037) | add=2; merges=2; floodRuns=0; rebuilt=0; groups=11; dirty=1; topo 3/3/0/0 | A+ only marks the MULTI page dirty; the next flood rebuilds it |
| COMPLEX page `barrier(17,17,17)` | 0.022 / 0.050 / 0.313 (median 0.050) | rem=1; splits=0; groups=11; floodRuns=1; **vis=6**; visPages=1; **complexPages=1**; bulk=0; rebuilt=1; topo 4/3/0/1 (first; afterwards 5/3/1/1) | complex pages have no local component nodes → per-cell traversal; the seed quickly connects within the same local area (vis=6), without spreading to Room B/8 singletons |
| COMPLEX restore `passable(17,17,17)` | 0.007–0.028 (median 0.007) | add=1; merges=1; floodRuns=0; rebuilt=0; dirty=1 | |
| `settleTopology` (after one multipage + one complex each) | 0.104 | rebuiltDirtyPages=1; topo **5/3/1/1**; dirty=0 | lazy build: 3 single + 1 multi (page (0,0,0)) + 1 complex (page (1,1,1)) |
| Mixed batch (1 run, warmup on another fresh engine) | 2.692 | rem=16; add=1; splits=0; groups=12; floodRuns=3; vis=3,463; visPages=10; bulk=3; bulkPages=1; complexPages=2; rebuilt=5; fallback=1; bDirty=4; topo 8/6/1/1; sizes `1×9, 26, 5598, 5826` | final verify+oracle passes (warmup 1.160 ms: rem=16, add=1, groups=12, vis=3,475, rebuilt=8, same result) |

### 4.3 Semantic details of the mixed batch (measured; unchanged with the engine)

The batch (12 changes, all effective): `passable(0,5,5)` (Room A shell hole, wall x=8 truncates the shadow → x=1..7, 7 A lose sealing); `barrier(12,3,3)`; `barrier(17,17,17)` (complex page); `passable(24,30,30)` (Room B shell hole); `barrier(49,49,49)` (Room C); `barrier(30,30,30)` (Room B interior); barrier on the 6 neighbours of the centre (70,70,70) of a new 1-cell sealed room (the centre stays PASSABLE).

Result **removedA=16, addedA=1** (not the naive sum 29/1): within the same batch `barrier(30,30,30)` first falls in Room B's shadow in the post-toggle state and truncates the x=31..42 shadow that `passable(24,30,30)` would have produced → Room B only loses x=25..29 (5) + (30,30,30) (1); Room A loses 7+1+1; Room C loses 1; total 16. The new centre (70,70,70) becomes A (6 barrier neighbours) → addedA=1. Final 12 groups: Room A 5,598; Room B 5,826; Room C 26; 8 singletons; new 1. `verify` and `oraclePartition` agree completely, validating the semantics of "processing mixed batches on the post-toggle A state".

### 4.4 manifold: synthetic stress shape with complex pages + a large group (64³, A=85,968, 1 group)

| operation | time (ms) | key counters |
|---|---:|---|
| Baseline build (3 runs, first run 5.06) | 5.31–6.69 (median 6.00) | A=85,968; groups=1; topo built=0 (lazy) |
| Single-cell A−1 (inside complex page (0,0,0)) | 0.051 / 0.217 / 0.314 (median 0.217) | rem=1; splits=0; groups=1; fallback=0; **vis=4**; visPages=1; **complexPages=1**; bulk=0; rebuilt=1; topo 1/0/0/1 |
| Single-cell A+1 | 0.006–0.032 (median 0.017) | add=1; merges=1; floodRuns=0; rebuilt=0 |
| Cutting the whole 3×3 cross-section (forces full-group flood) | 31.27 (first, rebuilt=64) / 15.63 (second, rebuilt=1); median 23.45 | rem=9; splits=1; groups=2 (36 / 85,923); fallback=0; **vis=85,959**; visPages=64; bulk=16; bulkPages=16; **complexPages=48**; rebuilt=64 / 1; topo **64/16/0/48** |
| Cross-section restore A+9 | 0.824 / 0.112 (median 0.468) | add=9; merges=2 (9 cells bridge stub+main); floodRuns=0; rebuilt=0; groups=1; A=85,968; dirty=1; topo 63/16/0/47 |

- Truly reaching the complex-page path with a large group: of the 64 baseline pages, 48 pages have 9 local A components each (COMPLEX, no labels/cells), and 16 header pages are single-cavity. Single-cell A−1 in a complex page visits only 4 cells then early-stops (0.05–0.31 ms); a cross-section cut cannot early-stop, so flood visits all 85,959 surviving cells (48 complex pages per-cell + 16 single-cavity pages in bulk), 15.6–31.3 ms (about 0.18–0.36 µs/cell; the first run includes rebuilding 64 pages, the second only rebuilds 1 page).
- **pipegrid under TINY=512 also takes the same complex-page path** (9 components per page): single-cell A−1 visits only 4 cells / 1 complex page (0.09–0.94 ms); cross-section cut 1.30 ms, 4 complex pages, `vis=549`. The threshold discussion in `PAGE_TOPOLOGY.md` (8 → 16) still holds: threshold 8 is sufficient for the official 17, but ordinary 3×3 pipe networks fall into COMPLEX.

---

## 5. Page / flood statistics and B latency

### 5.1 Geometry facts (quoted from `PAGE_TOPOLOGY.md`, not re-measured this round)

- Official 17 geometries: 3,152 pages = 15 empty + 3,137 non-empty; among them **1,702 full (54.2%) + 1,434 single_partial (45.7%) + 1 `multi_2_8` (dumbbell's 611 A page) + 0 `multi_ge9`**.  
  **Single-cavity (SC) coverage: 3,136/3,137 = 99.968% of pages; 99.994% of A cells**. full pages 6,971,392 A (69.27%), single_partial 3,092,753 (30.73%), multi_2_8 611 (0.0061%), multi_ge9 0.
- shell64/128/200: 125 / 729 / 2,197 pages, all single-cavity (full+partial respectively 27+98, 343+386, 1,331+866); shell200 page graph 6,084 edges, component graph isomorphic; A=7,762,392; page-level nodes 2,197 vs per-cell 7.76M (3,533× compression).
- Synthetic shapes (geometry only): `syn_pipe_grid_3x3_perpage9` 64 pages all 9-component `multi_ge9` (A=82,944, 144 groups); `syn_pipe_grid_1x1_p4` 16 components/page; `syn_thinwall_micro_rooms` 64 components/page, 512 groups (8 pages under the 32³ geometry domain); `syn_pipe_manifold_3x3_header` 48 pages with 9 components + 16 single-cavity pages, 1 group. Based on this, `PAGE_TOPOLOGY.md` notes: threshold 8 is enough for official rooms/shells/corridors, but ordinary 3×3 pipe networks/thin walls fall into complex pages; consider threshold 16 or maintaining a 9–16-component component graph.
- The edited-state distribution is not in `PAGE_TOPOLOGY.md`; this round's probe's `topo*` columns give some edited-state evidence (table below).

### 5.2 Page/flood counters measured by the engine (final snapshot)

| state/operation | floodVisitedCells | A (after operation) | share | floodVisitedPages | bulk comps / bulk pages | complex pages | pagesRebuilt | topo after build (built/single/multi/complex) |
|---|---:|---:|---:|---:|---|---:|---:|---|
| 200³ shadow shell break (steady state) | 45,299 | 7,762,194 | 0.58% | 13 | 12 / 12 | 0 | 13 | 13/13/0/0 |
| 200³ internal A−1 (centre) | 0 (early stop) | 7,762,391 | 0% | 1 | 0 / 0 | 0 | 1 | 1/1/0/0 (only that page built) |
| 200³ 256 top-face batch removal | 56,085 (first run 56,899) | 7,711,704 | 0.73% | 52 | 26 / 26 | 0 | 52 | 52/52/0/0 |
| 200³ whole-wall true split | 7,723,188 | 7,723,188 | 100% | 2,197 | 2,366 / 2,028 | 0 | 169 (warmup 2,197) | 2197/2028/169/0 |
| 200³ door-close single-cell true split | 7,723,188 | 7,723,188 | 100% | 2,197 | 2,366 / 2,028 | 0 | 1 (first run 2,197) | 2197/2028/169/0 |
| shell64 shadow shell break | 10,626 | 238,266 | 4.46% | 5 | 4 / 4 | 0 | 5 | 5/5/0/0 |
| shell128 shadow shell break | 26,946 | 2,000,250 | 1.35% | 9 | 8 / 8 | 0 | 9 | 9/9/0/0 |
| shell64 whole-wall split | 234,484 | 234,484 | 100% | 125 | 150 / 100 | 0 | 25 (warmup 125) | 125/100/25/0 |
| shell128 whole-wall split | 1,984,500 | 1,984,500 | 100% | 729 | 810 / 648 | 0 | 81 (warmup 729) | 729/648/81/0 |
| box32 shadow shell break | 4,493 | 32,736 | 13.7% | 3 | 2 / 2 | 0 | 3 | 3/3/0/0 |
| box32 whole-wall split | 31,744 | 31,744 | 100% | 27 | 36 / 18 | 0 | 9 (warmup 27) | 27/18/9/0 |
| box10 shadow shell break | 0 | 990 | 0% | 1 | 0 / 0 | 0 | 1 | 1/1/0/0 |
| box16 shadow shell break | 561 | 4,080 | 13.7% | 2 | 1 / 1 | 0 | 2 | 2/2/0/0 |
| dumbbell plug reinsertion | 1,784 | 1,784 | 100% | 3 | 4 / 2 | 0 | 3 (first)/1 | 3/2/1/0 |
| pipegrid single-cell A−1 | 4 | 80,351 | 0.005% | 1 | 0 / 0 | 1 | 1 | 1/0/0/1 |
| pipegrid whole cross-section cut | 549 | 80,343 | 100% of group | 4 | 0 / 0 | 4 | 4 | 4/0/0/4 |
| manifold single-cell A−1 (complex page) | 4 | 85,967 | 0.005% | 1 | 0 / 0 | 1 | 1 | 1/0/0/1 (only that complex page built) |
| manifold whole cross-section cut (whole group) | 85,959 | 85,959 | 100% | 64 | 16 / 16 | **48** | 64 (first)/1 | **64/16/0/48** |
| manifold after restore | — | 85,968 | — | — | — | — | 0 | 63/16/0/47 (A+ marks 1 page dirty) |
| archive_stress MULTI edit | 3,148 (first)/2,119 | 11,472 | 27.4% of group | 4 | 2 / 0 | 0 | 4 (first)/1 | 4/3/1/0 |
| archive_stress COMPLEX edit | 6 | 11,473 | — | 1 | 0 / 0 | 1 | 1 | 4/3/0/1 (first; afterwards 5/3/1/1) |
| archive_stress mixed batch | 3,463 | 11,459 | — | 10 | 3 / 1 | 2 | 5 | 8/6/1/1 |
| thinwall 5-room batch | 130 | 13,819 | — | 5 | 0 / 0 | 0 | 0 | 0/0/0/0 (tiny fallback, topology not built) |

Key points:

- **Page-level compression works on "local edits"**: the 200³ shadow shell break visits only 13/2,197 pages, 45,299/7.76M cells; the 256 batch visits only 52 pages, 56,085 cells; while **a true split/full-group flood is O(|G|)**: 7.72M cells, 2,197 pages, 2,366 bulk components (2,028 single-cavity pages + 169 wall-crossed MULTI pages×2).
- **Complex pages (≥9 local comps)** go per-cell when a large group crosses them: the manifold full-group flood is 48 complex pages×per-cell + 16 single-cavity pages bulk (4,096 cells per page), totaling 85,959 cells, 15.6–31.3 ms (~0.18–0.36 µs/cell); pipegrid (TINY=512) likewise goes through COMPLEX pages (9 components per page), single-cell A−1 visits only 4 cells (early-stop), cross-section cut visits 549 cells / 4 complex pages (1.30 ms). Groups <512 (thinwall 27) are still tiny fallback and build no topology.
- Page build/rebuild: 200³ shadow shell break 13 pages; 256 batch 52 pages ~20–36 ms (vis 56,085); whole-wall split warmup rebuilds 2,197 pages (780 ms) vs steady state 169 pages (596–827 ms) → full-page rebuild is on the order of 0.2–0.5 s (including GC/allocation).

### 5.3 Lazy B: `isOpen` / `boundaryOf` / `bDirtyGroups`

| call | 200³ result | notes |
|---|---|---|
| `applyChanges` (shell break) | 1.41–3.60 ms (steady state); `bDirtyGroups=1` | does not scan B; only invalidates the verdict and neighbourhood contribution of affected groups |
| `isOpen` baseline first call / cached | 0.054 ms / 0.003 ms | during rebuild the sealed conclusion was already seeded from per-cell open contributions (`verdictCached=true`) |
| `isOpen` after shell break, first call / cached | **0.894 ms** / 0.001 ms | only when the verdict is invalidated does it scan the member table until the first boundary cell with contribution >0; cached afterwards |
| `boundaryOf(g)` baseline | **269.4 / 269.9 ms** (size=235,224; barrier=235,224) | whole-group O(A) diagnostic; 1.0 reference 608–612 ms → **about 2.3–2.5× faster** |
| `boundaryOf(g)` after shell break | **260.2 ms (first) / 242.2 ms (repeat)** (size=235,420; barrier=235,222; passable=198) | the previous version's 1.04 s first-call spike did not appear this time (engine constants/allocation improved; stable in the same run) |
| shell64 / shell128 `boundaryOf` | 9.4–11.6 ms / 56.96–73.73 ms (after break) | roughly linear in A |
| shell break vs `boundaryOf` | 2.68 ms vs 269–270 ms (baseline) / 242–260 ms (after break) | computing B in full during a shell break would be ~90–100× slower, so it is right that `applyChanges` does not touch B |

- The one-off 0.89 ms cost of `isOpen` is scanning the member table until the first open contribution; amortized it is negligible; after caching it is at the 1 µs level.
- `boundaryOf` is still at the "diagnostic/archive verification" level (O(A) + allocating the boundary set), and should not be on the hot path (e.g. a UI computing B on every edit would reproduce the 0.24–0.27 s cost); this round it is already 2.3–2.5× faster than 1.0.
- 1.0's R0 1–4 ms does not exist in 1.1 (no tree/R0); the closest thing here is the 0.89 ms first `isOpen` after a shell break.

---

## 6. Incremental room building / A+ fast path

Starting from all PASSABLE (`A=0, groups=0`), the room shell barriers are inserted in a fixed-seed random order, 64 `EngineChange.barrier` per batch; only `applyChanges` is timed per batch.

| scenario | batches (64 each) | shell barriers | final A / groups | per-batch p50 / p95 / min / max (ms) | total batch time (ms) | total merges | A+ counters | first shell break (afterwards) |
|---|---:|---:|---|---:|---:|---:|---|---|
| incremental32 (32³ room, shell 34, 48³ domain) | 103 | 6,536 | 32,768 / 1 | **0.456 / 1.426 / 0.131 / 1.877** | 65.39 | 11,924 | all batches `removedA=0, floodRuns=0, pagesRebuilt=0`; at the end `topoBuilt=0, dirty=0` | shadow break 0.489 ms (rem=32; vis=4,493; rebuilt=3; topo 3/3/0/0); repair 0.046 ms |
| incremental64 (64³ room, shell 64, 80³ domain; same shape as shell64) | 373 | 23,816 | 238,328 / 1 | **0.484 / 2.769 / 0.070 / 5.956** | 330.05 | 93,705 | all batches `removedA=0, floodRuns=0, pagesRebuilt=0`; at the end `topoBuilt=0, dirty=0` | shadow break 0.495 ms (rem=62; vis=8,161; rebuilt=5; topo 5/5/0/0); repair 0.298 ms |

Reading:

- **A+ does not flood and does not rebuild page topology** was verified by `expect` in every A+ batch: 200³ repair of 198 (0.30–1.99 ms), 256 batch restore of 50,688 (20.1–22.9 ms), 1-cell door open (33.7–60.2 ms, merging two giant groups), whole-wall restore of 39,204 (68.0–103.9 ms, no flood/page rebuild; `purePassableBatch` fast path). `bDirtyGroups` after pure A+ is 2–3 (affected old-group verdict invalidation/new group after merge), not a full B scan.
- Incremental room building totals: 32³ **65.4 ms** (103 batches), 64³ **330.1 ms** (373 batches); a direct `rebuildIndexFromMap` for the same shape is 10.8–12.6 ms (64³, i.e. the shell64 shape) → incremental is ~26× slower than a one-shot rebuild (previous version ~20×; more batches, 64 barriers per batch + many merges), but per-batch p95 is only 1.43/2.77 ms and max 1.88/5.96 ms, with no spikes >6 ms; when batching by tick the interaction latency is acceptable. **1.0's "pure build p50 0.010–0.051 ms/block" is an amortized-per-block measure of baseline build, and cannot be compared directly with 1.1's `applyChanges` for batches of 64 barriers**; 1.0 baseline shell64 is 64.1 ms, and 1.1 incremental 64³ is 330.1 ms.
- At the end of incremental building `topoBuilt=0`, `dirty=0`: A+ only marks already-built pages dirty; never-built pages stay UNBUILT, and `settleTopology` rebuilds 0 pages (0.002–0.003 ms). Only the first flood (shell break) lazily builds pages (3/5 pages single-cavity).
- The incremental 64³ batch time rises with progress (p50 0.48 ms, p95 2.77 ms, max 5.96 ms): in the second half A is larger and there are more candidate rays and merges.

---

## 7. Correctness checks

- **Probe self-checks**: 94 `*_check` rows → `verifyOk=true` 94/94; `oracleMatch=true` 82/82 (another 12 `skipped`); `sizeMatch=true` 94/94; `CHECK_FAIL` 0; probe exit code 0 (last line of `bench/v11-bench.log`: `wrote ..\perf.csv rows=925 failures=0`).
- **Key states covered by oracle**:
  - 200³: baseline (A=7,762,392, 1 group); after shell break (7,762,194, 1 group); after repair (7,762,392); after whole-wall true split (A=7,723,188, 2 groups: 3,841,992 / 3,881,196); after door-close single-cell true split (same as above); after whole-wall restore (7,762,392, 1 group). verify covers every intermediate state (including internal A−1/A+1, door open, second split/restore).
  - batch256: after break A=7,711,704 (1 group), after restore 7,762,392 (1 group) both pass verify+size (oracle skipped).
  - shell64/shell128: baseline, break, repair, A−1, A+1, first whole-wall split, door-close split, final restore all oracle=true (sizes: 64: 115,320/119,164; 128: 984,312/1,000,188).
  - box32: 9 states oracle=true (sizes: 15,360/16,384); box10/box16: all oracle=true.
  - net4, dumbbell (plug pull/insert), sphere9, pipegrid (including 36/513/558…), manifold (36/85,923, restore 85,968), thinwall (26/27, 5 rooms 26/27, restore), archive_stress (11 groups, multipage, complex, mixed batch 12 groups) all oracle=true.
  - incremental32/64: final (32,768 / 238,328, 1 group), after settle, after shell break all oracle=true.
- **Expected counter assertions** (all pass): 200³ shell break `removedA=198, splits=0, groups=1, floodRuns=1, fallback=0`; true split `removedA=39,204, splitAttempts=1, splits=1, groups=2`; door open `addedA=1, merges=2, groups=1, floodRuns=0, pagesRebuilt=0`; door close `removedA=1, splits=1, groups=2`; wall restore `addedA=39,204, groups=1, floodRuns=0, pagesRebuilt=0`; A+ batches `pagesRebuilt=0, floodRuns=0`; box10/box16/net4/sphere9 `fallbackFloods=0` (TINY=512); dumbbell reinsertion `fallbackFloods=0, bulk=4, topoMulti=1`; pipegrid `fallbackFloods=0, floodComplexPages>=1`; MULTI case `floodBulkComponents>=2, floodComplexPages=0`; mixed batch `removedA=16, addedA=1, groups=12`.
- **Engine unit tests (same source state)**: `mvn -o -pl starbeam-engine -am test` outputs `Tests run: 93, Failures: 0, Errors: 0, Skipped: 0` (`bench/engine-tests.log`, 13:42:37 BUILD SUCCESS). Among them `SealEngineFloodTest` 14 (including 200³ smoke: baseline 1664.2 ms cold, break 8.882 ms, repair 0.822 ms, verify 2108.9 ms; counters consistent with the probe); `VariableDomainTest` 4 (including the 224×320×224 regression). The engine-core report says the whole repo's `mvn -o -q test` is green (engine 93 + Paper 21).
- **Check cost** (not counted in edit time, but accounts for about 68% of probe wall clock): 200³ single `verify` 0.52–0.80 s, `oraclePartition` 2.97–3.66 s; shell128 verify 0.12–0.18 s, oracle 0.73–0.93 s; shell64 verify 0.012–0.027 s, oracle 0.058–0.072 s; small shapes usually <0.1 s; verify across all checks totals 11.1 s, oracle totals 27.8 s (total 38.9 s / 57.2 s). Production should not attach `verify`/`oraclePartition` to the edit path.

---

## 8. Observed bottlenecks and optimization suggestions

> Based on measurements of the final 8234971C snapshot; no engine source was modified this round. The previous report's two biggest hotspots (A+ whole-wall restore 6.5 s, placement candidates 1.85 s) have been resolved/greatly mitigated by engine-core; below they are ranked by remaining benefit.

### 8.1 [The largest remaining item] True split / placement batches: whole wall 596–827 ms (door close 216–264 ms)

- **Evidence**: whole-wall split 39,204 barrier toggles → 0.60–0.83 s (median 0.71 s), `splits=1`, `vis=7,723,188`, `bulk=2,366` (2,028 single-cavity + 169 MULTI×2), `rebuilt=169`. In the same state, **single-cell door close** (1 barrier) produces the same 7.72M true split and takes only 0.22–0.26 s; the difference of **~0.38–0.56 s** comes entirely from the candidate/star-closure/batch processing of 39,204 placement toggles. Diagnostic rebuild in the split state 460 ms → whole-wall split ≈ 1.3–1.8× one full rebuild; door close ≈ 0.5×.
- **Current state** (source lines 1017–1050): placement/mixed batches still build a candidate set: before and after the map update, `collectCandidates` is called for each toggle (placement mode already skips old A and barrierAhead uses O(1) line summaries, but rays are still scanned one by one per toggle); for a whole wall: before the update, each cell's y/z rays can run through the whole room (~197 cells/direction), and after the update x rays ~197 cells; 39,204×~hundreds ≈ tens of millions of `LongSet.add` (still ~7.7M after deduplication, the whole room). Then candidates go through one `forEach` (a.containsKey / isBarrier / isStarClosed) + `invalidateContribAround`, etc. On 200³ the candidate construction cost is already much smaller than the previous version (two full passes + per-cell isStarClosed), but it is still ~0.4–0.6 s of the split.
- **Suggestions (in expected-benefit order)**:
  1. **Merge placement-batch candidates by line intervals too**: for each axis, sort/merge toggle coordinates into intervals; for each affected `(y,z)`/`(x,z)`/`(x,y)` line, use `minX/maxX/...` summaries to directly compute the "old A interval that may change star-closure" and "the toggles themselves", inserting/processing them by interval in one go — reducing the `O(K × ray)` ray scanning to `O(#affected lines × 1)`. For a whole wall in the x direction, only 198×198 lines each need one interval computation, instead of 39,204 per-cell scans; same for y/z. Expected to reduce the 0.4–0.6 s placement overhead to the tens–hundreds of ms range (estimate; needs measurement).
  2. **Relabel/flood constants for large whole-group splits**: door close 0.22–0.26 s, diagnostic rebuild 0.46 s. `processRemovalGroup` calls `a.put` per cell for every component (7.72M times), and flood calls `out.add` per cell for the 2,028 single-cavity pages (`expandComp` appends to LongList cell by cell). Possible changes: append/copy whole single-cavity pages in bulk (page `cells[]` batch `addAll`) and write directly to the dense AIndex page; for the 169 MULTI pages, do only two local BFS passes; then full-group flood+relabel might approach rebuild's 0.06 µs/A or lower. Expected 0.22–0.26 s → 0.12–0.18 s (estimate).
  3. Page rebuild: warmup (2,197 pages) 780 ms vs steady state (169 pages) 596–827 ms — steady-state numbers are affected by GC/allocation; page construction could reuse scratch/allocate fewer `byte[4096]`/`int[4096]`.
- Note: the whole-wall split 0.60–0.83 s is already ~4–5× 1.0's fast-reconnect (shadow column 136–167 ms), but this is the cost of **truly splitting into 2 groups of 3.9M** (1.0 has not measured this scenario, and 1.0 needs O(|G|) reconnection); if the product has a p99 requirement for "breaking a whole wall in one go", the first two optimizations above can be applied.

### 8.2 A+ path: basically in place, no longer a hotspot

- Whole-wall restore 39,204 A: 68–104 ms (median 86 ms; `purePassableBatch` fast path, no flood, no page rebuild); 1.0's same-scale A+ restore of 50,688 A is 20–24 ms, and 1.1's 256 batch restore is 20.1–22.9 ms (on par); A+1 door open merging two giant groups 34–60 ms (`merges=2` moves ~3.9M members, estimated ~0.012 µs per moved A).
- 200³ repair of 198: 0.30–1.99 ms (median 0.58; 1.0 0.2–0.96); incremental 32³/64³ p50 0.46/0.48 ms, p95 1.43/2.77 ms.
- Optional small improvement: incremental building is ~26× slower than a direct rebuild (330 vs 12 ms @64³); if real-time building is the main scenario, the plugin layer could use a larger merge batch size (64→256), or place barriers in face/block order to shorten candidate rays; `batch256` repair 20–23 ms is already on par with 1.0 and needs no change. Note engine-core measured batch256 repair 47–59 ms / break 44–55 ms in another probe (cross-probe/GC-state differences); this report uses V11Bench's 20.1–35.5 ms and notes the variance.

### 8.3 Small/medium groups: TINY=512 has removed the 4k cliff, leaving only the <512 cell fallback

- box10 (1,000), box16 (4,096), net4 (2,808), sphere9 (3,071), dumbbell (892), pipegrid (558) now all take the page-topology path: measured box16 shadow 0.04–0.15 ms, A−1 0.03–0.06 ms; box10 0.02–0.18/0.02–0.04; net4 0.03–0.11; dumbbell 0.10–0.35; pipegrid 0.09–0.94 ms.
- Only groups <512 still take `floodPlain`: thinwall 27 (0.06–0.31 ms, vis 26), Room C 27, box8 (512→504/511, not measured), box5 (125). These groups are very small and per-cell BFS is cheap; the `box8` boundary is worth an extra measurement (threshold starts at 512; after A−1, 511 falls back to per-cell; expected on the order of ~0.1–0.3 ms, no risk seen).
- If still a concern in the future: `floodPlain` could also use the page graph for groups spanning ≥2 pages, or lower the threshold to 256 (so box5 also uses page topology), but there is currently no evidence that anything below 512 is a bottleneck.

### 8.4 Baseline build: large variance at 200³ (517–708 ms), stable improvements for the other shapes

- 200³: this time 4 builds 517.3–707.7 ms (200 section 597.6/598.5/707.7; batch256 standalone 517.3); previous 8A7B was 466–469 ms; 1.0 reference 747–922 / EngineBench 858. **Still faster than 1.0, but with large variance**; we recommend re-measuring 200³ separately in a clean process (no other agents, empty heap, `-Sections 200`) to rule out GC effects; if it really regresses to ~650 ms, check whether the cost of `neighbor()` bounds checking in the hot loops of `buildComponent`/`floodPlain` (introduced by the variable-domain fix) can be confined to a slow path only when a page boundary is crossed.
- Other baselines (this run): shell64 10.8–12.6, shell128 123–151, box32 2.45–4.77, box10 0.063–0.120, box16 0.217–0.306, net4 0.416–0.613, dumbbell 0.557–0.604, sphere9 1.066–1.367, pipegrid 9.57–12.67, manifold 5.06–6.69, thinwall 1.92–4.30, archive 3.46–11.90 (noise). **The previous version's shell128 regression candidate has disappeared** (this time 123–151 vs 1.0 168.1, 1.1–1.4× faster); shell64 5–6× faster; box16 5.7–8× faster; net4 2.7–4× faster.
- Memory-ish: 200³ 179 MB, shell128 50 MB, shell64 13 MB (previous version 34 MB; lower constants/GC differences), archive_stress 26 MB, incremental64 25 MB, thinwall 8 MB, pipegrid 7 MB, manifold 6 MB, box32 5 MB, dumbbell 4 MB, box10/box16/net4/sphere9 3 MB. Order-of-magnitude reference only.

### 8.5 `boundaryOf` / B queries

- `boundaryOf` 200³ 0.24–0.27 s (baseline 269–270 ms, after break 242–260 ms; 1.0 608–612 ms → 2.3–2.5× faster; the previous version's 1.04 s first-call spike is gone); shell128 57–74 ms; shell64 9.4–11.6 ms; ~0.03–0.04 µs/A. It is still O(A)+`LongSet` allocation, only suitable for on-demand/diagnostics; if the UI uses it frequently, consider incremental maintenance for dirty groups or reusing scratch (under the single-writer premise).
- `isOpen`: first call after break 0.894 ms (scans 7.76M members until the first open contribution), 1 µs after caching; baseline verdict already seeded (0.054 ms). Acceptable; if it needs to be faster, record the "first open boundary cell" or cache contributions per page (API unchanged this round).
- It still holds that `applyChanges` does not scan B and `bDirtyGroups=1` (shell break); shell break 2.68 ms vs `boundaryOf` 0.24–0.27 s — lazy B is still a ~90–100× advantage.

### 8.6 Confirmed not to be a concern

- **A+ does not rebuild page topology**: all A+ batches (including 373 incremental batches) have `pagesRebuilt=0`, `floodRuns=0`; pages are only marked dirty/UNBUILT; after the first shell break only 3/5 pages are lazily rebuilt.
- **Shadow shell break is no longer O(|G|)**: 200³ 2.68 ms (13 pages / 45.3k cells); shell64 0.47 ms; shell128 0.64 ms.
- **false split**: shadow-column shell break on 200³/shell64/shell128/box32/box10/box16 has `splits=0`, `groups=1`, confirmed by oracle; `floodBulkComponents` is correct (200³ 12; 256 batch 26; shell64 4; shell128 8; box32 2; box16 1; box10 0 due to early-stop).
- **Complex pages / MULTI pages**: pipegrid (COMPLEX), manifold (48 COMPLEX), archive_stress (MULTI+COMPLEX), dumbbell (MULTI) all reached the corresponding paths, with counters consistent with oracle.

---

## 9. Honest limitations

1. **Single full run, shared machine**: `perf.csv` is one 57.2 s JVM run (2026-12-21 13:39:30–13:40:29), with n=1–7 per op. Windows 11 shared machine; although no heavy JVM ran concurrently in the window, there are still OS/background processes, CPU frequency, GC timing and JIT differences. Examples of variance: 200³ baseline 517–708 ms (previous 466–469); 200³ shadow fresh first break 17.52 ms vs steady state 1.41–3.60 ms; 256 batch restore warmup 42.7 vs measured 20.1–22.9 ms; sphere9 A−1 this full run 0.61–0.89 ms, while the E651 subset (around 13:33, same code path, earlier heap state) was 0.077–0.171 ms; archive baseline 4.6–11.9 ms. Conclusions use median/range and multi-round steady state; single values are for reference only.
2. **Not a same-condition A/B with 1.0**: 1.0 references come from the 2026-12-20 `EngineBench 200` (1024³ centered 412 placement, with tree/root), the kernel matrix (its harness geometry/domain) and `RootCoverProbe` (root cell); 1.1's 200³ this round is at base 0 (consistent with 1.1 tests), shell64/128 in 80³/144³ compact domains. 1.0's `rebuild` is an index with tree/root; 1.1 is tree-free. 1.0↔1.1 ratios are only order-of-magnitude references.
3. **The engine was modified many times during this task**: 12:49 first snapshot (`AEB005…`) → 13:03 old jar (`00871D…` / `8A7B…`, previous report) → 13:24 E651 (contains variable-domain AIOOBE, not used for final data; its A+ optimization values are close to 8234971C) → 13:32 final `8234971C…` (variable-domain fix; TINY=512; A+ fast path). **All** 925 rows of the final `perf.csv` come from 8234971C, and the source SHA was re-checked and unchanged after the run. If the engine changes again later, it needs to be re-frozen and re-run (`run-v11-bench.ps1 -UseCurrentBuild` or re-copy the jar). The `E651` subset data (box10/box16/net4/sphere9/dumbbell/pipegrid, etc.) is used only to verify the probe's assertions for TINY=512 and is not in `perf.csv`.
4. **`verify`/`oracle` coverage is not every intermediate state**: of 94 checks, 82 are oracle=true and 12 skipped (verify+size only): the 12 with `oracle=skipped` are 200³ interior A−1/A+1, door_open, split rep2, door_close rep2, restore rep1, diagnostic rebuild, batch256 break/restore, and shell64/shell128/box32 door_open intermediate states. Key states (baseline, break, repair, first true split, door-close true split, final restore, all smaller shapes) all had full oracle equality; verify runs in every check state (94/94 pass).
5. **200³ `verify`/`oracle` and `boundaryOf` are diagnostics, not production paths**: `oraclePartition` 3.0–3.7 s, `verify` 0.52–0.80 s, `boundaryOf` 0.24–0.27 s; verify+oracle total 38.9 s / 57.2 s ≈ 68% of wall clock, and they affect the heap/GC state of subsequent diagnostic calls (`diagnostic rebuild` 460 ms is a single value in the same JVM, after two oracle runs, with `System.gc()` before timing — not a clean baseline). Edit time itself excludes these within the timing window.
6. **The cause of the 200³ baseline variance is undetermined**: this time 517–708 ms vs previous 466–469 ms; still faster than 1.0's 747–922, but GC/machine noise or the cost of `neighbor()` bounds checks in hot loops cannot be ruled out. Separate re-measurement in a clean process is recommended.
7. **Boundaries of synthetic shapes**: the A of `pipegrid`/`manifold` is `resetAllBarrier` + predicate cells set PASSABLE (all non-A are barrier), not valid sealed rooms; `pipegrid`'s z=0/63 end caps and z=1..62 A differ by 2 layers in A count from the 64³ pipes (z=0..63) in `PAGE_TOPOLOGY.md`, but the "9 components/page" structure is the same; after embedding `thinwall` in 48³/base8 it is 27 pages rather than the 32³/8 pages of `PAGE_TOPOLOGY.md`; `archive_stress`'s Room A/B are in a 1024³ domain (not a compact domain).
8. **`TINY_GROUP_CELLS`/`MAX_MULTI_COMPONENTS` are source constants** (currently defaults 512/8, TINY overridable with `-D`); the report is based on the final snapshot. `box8` (512→504/511 after A−1) and `box5` (125) are not in this probe; under threshold 512 they still fall back (engine-core comments/notes).
9. **Only single-threaded, synchronous calls, no plugin layer are measured**: this does not cover Paper server ticks, the plugin's `SyncCoalescer`/high-frequency coalescing, multi-threaded read contention, save loading/archiving, `boundaryOf` throttling in the UI, or p99 under GC pressure; `synchronized` only shows up as a single-threaded lock cost. The Paper 224×320×224 S1 regression is covered by engine-core/Paper tests (`VariableDomainTest` 4 includes the regression; whole-repo tests green), not in this probe's engine counters.
10. **Sources of 1.0 reference values**: kernel `KEY_FINDINGS.md` (baseline 747.3/64.1/168.1/2.97/1.73/1.67 ms, box10 0.45, etc.), `ANALYSIS.md` (EngineBench 146–167/0.74–0.96, kernel remove 135.6/6.226/38.27, restore 0.206/0.122/0.136, batch_wall 152–155/20–24, dumbbell_plug 6.06 ms/20 rounds, RootCoverProbe table, R0 1–4 ms), task brief (boundaryOf 608–612 ms, pure build p50 0.010–0.051 ms/block). These are numbers from existing material; 1.0 was not re-run this round.
11. **Cross-probe differences**: engine-core's independent probe on 8234971C reports wall_restore 53–65 ms, wall_split 0.83–0.94 s, door_open 33–48 ms, door_close 203–211 ms, batch256 repair 47–59 ms / break 44–55 ms; V11Bench this time is wall_restore 68–104, wall_split 596–827, door_open 34–60, door_close 216–264, batch256 break 20.5–35.5 / repair 20.1–22.9 ms. Orders of magnitude agree; differences come from the probe (geometry placement/thermal state/GC/order before and after batches); the tables in this report use only V11Bench's raw `perf.csv` values.

---

## 10. Artifacts and re-run

- [`perf.csv`](perf.csv): **925 data rows × 50 columns** (SHA256 `E945DB5CBF249756AD92E4C255F8DE434CEDE2EE80D06BB4FC88569B3EB84387`, 192,484 bytes, mtime 13:40:29); `bench/summarize.py perf.csv` can print a summary.
- [`bench/V11Bench.java`](bench/V11Bench.java) (SHA256 `E29E87D696DF001A669A823A95B704CB873D3463E281E3963AFF80215ACCD496`; added `box10`, TINY reflection auto-adaptation, pipegrid COMPLEX advanced branch), [`bench/run-v11-bench.ps1`](bench/run-v11-bench.ps1), [`bench/update-v11-bench.ps1`](bench/update-v11-bench.ps1), [`bench/merge-perf.py`](bench/merge-perf.py), [`bench/summarize.py`](bench/summarize.py), [`bench/README.md`](bench/README.md), [`bench/v11-bench.log`](bench/v11-bench.log), [`bench/engine-tests.log`](bench/engine-tests.log).
- Frozen snapshots: `bench/lib/starbeam-engine-1.1-final.jar` (`25403D29…`, 13:39:21), `bench/lib/starbeam-core-1.1-final.jar` (`562A6C…`, 13:06:40).
- Existing files unchanged: `page_topology.csv`, `pages.csv`, `PAGE_TOPOLOGY.md`, `../kernel/*`, `../root-deletion-analysis/*`, and the `starbeam` sources/docs.
- Re-run: `powershell -NoProfile -ExecutionPolicy Bypass -File results\v1.1\bench\run-v11-bench.ps1` (57 s this time; overwrites `results/v1.1/perf.csv` and `bench/v11-bench.log`). For segmented/targeted updates and merging, see `bench/README.md`.

---

## Round 2 index and key changes (without changing this report's first-round data)

The second round re-runs all 17 shapes + synthetic/incremental/archive/stress scenarios with `bench-round2/Round2Bench.java` under the **official `Geometry.java` placement** (`shell200` 208³/base2, `shell64` 80³/base2, `box32` 48³/base2); the old 1.1-final baseline is written to `round2_*`, the final optimized engine (Path B two-level ownership + fast negation) for the same scenarios to `round2_new_*`, fast negation on/off to `round2_new_fn_off_*`, and split strategy A/B to `round2_ab_*`. **Main report: [`ROUND2_BENCH.md`](ROUND2_BENCH.en.md)**; full percentile tables: [`bench-round2/ROUND2_TABLES.md`](bench-round2/ROUND2_TABLES.md); scenarios and mod/standalone comparison: [`SCENARIOS.md`](SCENARIOS.en.md).

Key changes relative to this report's first round (8234971C, old placement) (details and A/B numbers follow ROUND2_BENCH §9):

1. **True splits no longer rewrite the whole group cell by cell**: Path B (two-level ownership) replaces "change the owning group of every surviving air cell one by one" with "block-graph traversal + re-pointing block owners + repartitioning only affected pages". `TwoLevelBench` (old placement) measurements: `shell200` door close (single-cell true split) **1.76 ms** (first round 216–264 ms), whole-wall restore **30.7 ms** (first round 68–104 ms), door-open merge **0.100 ms** (first round 34–60 ms), `manifold` single-pipe cut **0.591 ms** (first round 23.4 ms), `pipegrid` single-pipe cut **0.117 ms** (first round 1.30 ms); whole-wall split is still about **439 ms**, of which about **328 ms is placement scanning** (A− determination/registration of 39,204 changes), which Path B did not touch.
2. **Fast negation**: for a single-cell A−, first use a 26-neighbour 3×3×3 shell to prove "no split"; if successful, skip the split flood and page repartition; placing 1 cell inside `shell200` **0.014 ms**, `shell64` **0.010 ms** (first round about 0.10–0.20 ms). In block-by-block wall building at 48³, 2,107 of 2,116 steps hit / 9 miss (99.57%); but the closing block/last block is still a true split (the `max` long tail does not disappear).
3. **Block-by-block wall build/dismantle, fast batches, doors and stress are all filled in**: 17 shapes block-by-block partition walls ordered+random, block-by-block shell, fast whole-row/random batch/full batch, door open/close, repeated door/wall toggles, long-run random single cells; per-step `min/p50/p70/p80/p95/p99/max` see SCENARIOS §3 and `round2_percentiles.csv`.
4. **Convention reminder**: this report's first round is the old placement; the second round is the official placement (`shell200` 208³/base2, 2,197 non-empty pages). **Absolute values from the two rounds cannot be subtracted directly**; only relative differences within a round (old/new, FN on/off, between strategies) are reliable.
5. **New shapes**: grape shape, square ring/circular ring/sphere (diameter 16–200), R512 ring (standalone independent) see [`SCENARIOS.md`](SCENARIOS.en.md) §1.2; Paper final-version high-load stress see [`stress-live/REPORT.md`](stress-live/REPORT.md); server-free standalone see [`../../../starbeam-standalone/README.md`](../../../starbeam-standalone/README.md).

> **Final state (19:31:24)**: `SealEngine` `31E58568…D206` (Path B + fast negation + **A+ incremental block fix**), 172 tests; official-placement full `round2_new_*` and old→final comparison see [`ROUND2_BENCH.md`](ROUND2_BENCH.en.md) §9.5; a quick-reference table with numbers only see [`ROUND2_PERF_SUMMARY.md`](ROUND2_PERF_SUMMARY.en.md). The "TwoLevelBench / initial version" numbers in items 2–4 above are from the same bench before the A+ fix; after the A+ fix, block-by-block wall dismantle etc. have returned to the old order of magnitude (`shell200` block-by-block wall dismantle 526.6 ms, single-cell A+1 0.011 ms; see §9.5 for details).
