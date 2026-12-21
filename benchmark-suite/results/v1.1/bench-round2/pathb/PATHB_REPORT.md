# Path B final report — two-level ownership + fast-negation (worktree `starbeam-twolevel`)

Date: 2026-12-21 (final source frozen at 18:49–18:52; no further source edits).
Base: detached HEAD `9a1346b` + uncommitted changes. Main repo was not edited by twolevel-proto.

## 1. Final files / SHA256 (copy these to main `starbeam/` and rebuild)

| File | SHA256 | Size |
|---|---|---|
| `starbeam-engine/src/main/java/dev/starbeam/engine/SealEngine.java` | `6B9F58F5424B49B815CAF9D93541DF3EC8FA44CDC911F30EB819141DA3F8D1A6` | 169,424 B |
| `starbeam-engine/src/main/java/dev/starbeam/engine/PageBlocks.java` (new) | `C2AD65C6F8A3F8626A3605EDB1DF8FA03D046F49CFB098B1FC124A50A6256530` | 1,635 B |
| `starbeam-engine/src/main/java/dev/starbeam/engine/AIndex.java` (comments only) | `07C16A0FCFBBEF548BCCE9310949D1A7EDA83A8495188372228A91E4492ED788` | 11,121 B |
| `starbeam-engine/src/test/java/dev/starbeam/engine/SealEngineFastNegationTest.java` (new) | `54A5CD5C6B0F8E7D34258A8DEAC76AD9E349DCB31097D655DCC1246D85EE1547` | — |
| `starbeam-engine/src/test/java/dev/starbeam/engine/SealEngineFloodTest.java` (3 sections updated for fast-negation, same as main) | — | — |
| `starbeam-engine/src/test/java/dev/starbeam/engine/TwoLevelOwnershipTest.java` (new) | `641F9F1F9B17C22374D275BAA8DDB6597072976B7CF27D7BBECB165EEB3B1FA3` | — |
| `starbeam-engine/src/test/java/dev/starbeam/engine/TwoLevelBench.java` (new, standalone) | `54BF290C50676765E641FFF788931F84C0D661A4D8056548060AB6F1BC8A6E00` | — |

Worktree path: `C:\Users\tenfr\Documents\deepseek-harness\第四工作区\starbeam-project\starbeam-twolevel`.
Nothing else in `starbeam-engine` changed (no AIndex logic, no PageTopology, no archive, no pom).
**No final jar was built by twolevel-proto.** Final jar should be built by root from main after copying
these files (`mvn -o -q clean package` / the usual `dist` step). The A/B bench below ran against
`starbeam-twolevel/starbeam-engine/target/classes`.

## 2. Design summary

- **Two-level ownership (Path B)**: every non-empty 16³ page is partitioned into local-component
  ownership **blocks** (`PageBlocks`: `blockIds[]`, `aCount`). AIndex value = `(blockId << 32) | indexInBlock`;
  `blockOwner[blockId]` = group. A group owns an intrusive list of blocks; a block owns its cell list.
  `groupOf`, `sizeOf`, `groupMembers`, `forEachMember`, `firstCellOf`, `isOpen`, `boundaryOf`,
  `groupsTouching`, `verify`, `oraclePartition`, `currentPartition`, archive v2 export/import/verify,
  `applyChanges`/add/merge/remove are all exact; `verify()` additionally checks block list links,
  owner, per-cell block/index, page block partition == current local components (order-insensitive),
  connectivity and cross-group edges.
- **True split**: split detection traverses the **block graph** (nodes = page-local blocks, edges =
  cross-page adjacency), union-find over seed classes, early stop; result is a list of blocks per
  component. Split only re-points block owners / unlinks+appends block list nodes. No survivor cell
  value is rewritten and no member list is rebuilt. `ownerBlockRelabels` = blocks moved,
  `ownerCellsReblocked` = cells in re-partitioned pages only (not the group).
- **Merge**: splice block lists + re-point absorbed blocks' owner; O(#blocks absorbed).
- **A+**: new components are one transient flat block; contact union-find as before; only pages that
  gained A cells are re-partitioned into page-local blocks; temp blocks freed. Pages are re-partitioned
  only when their A set changes (<= 4096 cells/page). Adjacency lists are rebuilt lazily only for
  pages a flood actually expands.
- **Complex pages** (>=9 local comps) are ordinary block nodes (no per-cell leaf traversal);
  PageTopology stays the lazy archive/diagnostic view and is warmed only when a flood visits <=128
  pages (configurable `-Dstarbeam.engine.warmTopologyPages`), so old small-shape metric expectations and
  archive SKIPPED tiny-only pages still hold. Full 200³/shell128 floods skip topology rebuild
  (`pagesRebuilt=0`); topology is rebuilt on export/settle/verify.
- **Fast negation (ported from engine-opt)**: default **on**, property `starbeam.engine.fastNegation`
  (true/false), per-engine `setFastNegationEnabled(boolean)` / `fastNegationEnabled()`. 27-bit
  3×3×3 shell tables `SHELL_CENTRE/FACE_BITS/PACK_OFFSET/ADJ`; `fastNegates(g,v)` = F_in non-empty
  and connected in `A∩N26(v)∩P`; every F_out connects to F_in in `A∩N26(v)`. Group membership is
  resolved through `ownerOfValue`. In Path B the witness is evaluated in `removeA` **before page
  re-partition**: on success the cell detach (block list swap-remove + moved-cell block index,
  `gSize--`, `PageBlocks.aCount--`, adjacency dirty around the page) is kept, and both the page
  re-partition and the block-graph flood are skipped. On miss: `fastNegationMisses++`, normal
  re-partition + block-graph flood. Multi-cell group removals skip the witness (no miss counter).
  `processRemovalGroup` does not re-check it. `BatchResult.fastNegated` / `fastNegationMisses`.
- **No `SplitStrategy` / STREAM / PARALLEL** in Path B: the 1.1 cell-level flood is replaced by the
  block-graph flood (large groups) and the exact cell DFS fallback (`floodTiny`, survivors < 512).
  `TINY_GROUP_CELLS` still selects the cell-level exact path and keeps `fallbackFloods` semantics.
- **Public API**: no removals/signature changes. Additive `BatchResult` fields:
  `ownerPagesReblocked`, `ownerCellsReblocked`, `ownerBlockRelabels`, `ownerReblockNanos`,
  `ownerAdjacencyNanos`, `ownerFloodNanos`, `ownerWarmNanos`, `scanNanos`, `mutateNanos`,
  `fastNegated`, `fastNegationMisses`; `SealEngine.ownerBlocks()`, `ownerPages()`;
  `statsLine()` appends `owners[blocks=…,blockHigh=…,adjDirty=…]`.

## 3. Tests

`mvn -o -q clean test` from `starbeam-twolevel/`: **148 tests, 0 failures, 0 errors**
(engine 106: 93 original + 7 `SealEngineFastNegationTest` + 6 `TwoLevelOwnershipTest`, with 3
`SealEngineFloodTest` sections updated for fast-negation exactly as in engine-opt's main-repo version;
core + paper + reference: 42). Clean full-reactor run also exercised Paper/standalone public API use.

Fast-negation test coverage (ported from main): interior/face/edge/corner (F_out empty and non-empty),
F_out non-empty but no local detour (conservative miss) + local bridge hit, F_in empty (page corner),
F_in disconnected (3-cell corridor true split), tiny 2×2 / 3-cell L fast pass, multi-cell and mixed
group batches, row-by-row 48³ wall build (2116 placements: fast=2107, miss=9, hit 99.57%, floods=9,
final closure splits, sizes [46552, 48668], misses at y,z∈{15,31,46}), differential random oracle
fast-on vs fast-off on 20³ room and archiveStressMap.

## 4. A/B bench (latest clean logs)

Logs: `starbeam-engine/target/pathb-bench-new.txt`, `starbeam-engine/target/pathb-bench-old.txt`,
`starbeam-engine/target/pathb-bench-old-pure11.txt`.
Command: `java -Xms3G -Xmx3G -XX:+UseSerialGC -cp "starbeam-engine/target/test-classes;starbeam-engine/target/classes" dev.starbeam.engine.TwoLevelBench all 3`
(old side: replace second classpath entry with `..\starbeam\starbeam-engine\target\classes`).
**Note**: `pathb-bench-old.txt` was produced against main's `starbeam-engine/target/classes`, which at
run time already contained engine-opt's fast-negation engine (its output shows `fast=2107 miss=9` /
`fast=1`), i.e. this is **Path B + fast-negation vs engine-opt flat + fast-negation**, the relevant
final comparison. Pure pre-fast-negation 1.1 numbers from earlier runs in this session: 200³ door-close
~45–267 ms, manifold cut ~18–31 ms, shell128 door-close ~12–18 ms, shell64 door-close ~3.6–6.4 ms.

| Scenario | Path B + fast-neg (new) | engine-opt flat + fast-neg (old) | note |
|---|---:|---:|---|
| 200³ door-close 1-cell true split | **1.76 ms** (3.40/1.76/1.48) | 59.5 ms (59.5/59.5/65.3) | fast=0 miss=1; owner: pages=1 cells=3840 blocksMoved=1183 reblockMs=0.05 adjMs=0.32 floodMs=1.35 |
| 200³ door-open merge | **0.100 ms** | 52.0 ms | merges=2, blocksMoved=1184 |
| 200³ wall split (39,204 barriers) | **438.9 ms** (514/439/367) | 757.4 ms (757/881/709) | scan 328.3 + mutate 38.3 (last rep); owner pages=169 cells=588,060 blocksMoved=1183 |
| 200³ wall-restore merge | **30.7 ms** | 141.0 ms | owner pages=169 cells=627,264 |
| shell128 wall split (15,876) | **78.4 ms** | 299.7 ms | scan 62.9 + mutate 13.9; owner pages=81 cells=238,140 blocksMoved=405 |
| shell128 door-close split | **0.607 ms** | 12.38 ms | fast=0 miss=1; pages=1 cells=3840 |
| shell128 door-open merge | **0.084 ms** | 8.61 ms | |
| shell128 wall-restore merge | **24.3 ms** | 30.0 ms | |
| shell64 wall split (3,844) | **13.35 ms** | 13.33 ms | scan 8.2 + mutate 5.0; owner pages=25 cells=57,660 blocksMoved=75 |
| shell64 door-close split | **0.310 ms** | 3.58 ms | fast=0 miss=1 |
| shell64 door-open merge | **0.107 ms** | 1.023 ms | |
| shell64 wall-restore merge | **2.56 ms** | 2.53 ms | parity in this run |
| pipe-grid 3×3 cut / restore | **0.117 / 0.053 ms** | 0.335 / 0.161 ms | tiny 549-survivor group; 0.34→0.12 ms |
| manifold 3×3 cut / restore | **0.591 / 0.062 ms** | 17.88 / 0.138 ms | ~30×; block flood = 449 block expansions vs per-cell traversal |
| 48³ wall build, per-cell 2116 placements | **20.0–32.4 ms** (fast=2107 miss=9, 9 floods, 1 split) | 10.6–15.3 ms (same fast=2107 miss=9) | both engines have fast-negation; Path B's 9 miss floods pay page re-partition + block-graph flood; hit path is ~equal; pure 1.1 (no fast) would run a flood on every placement |
| interior A-1 (non-cut) shell64 / shell200 | **0.010 / 0.014 ms** (fast=1) | 0.059 / 0.013 ms (fast=1) | fast-negation hit; floodRuns=0, pagesRebuilt=0 |
| 200³ shadow 198-cell break (FloodTest) | 1.6–10.7 ms (JIT/GC vary; same design as before) | — | fast=0 miss=0 (198-cell batch) |
| baseline build: 200³ / 128 / 64 / manifold | 633 / 116 / 14.2 / 11.9 ms | 885 / 225 / 11.5 / 7.3 ms | noisy; 200³/128 better in this run; shell64 +2.7 ms, manifold +4.6 ms |
| memory after GC: 200³ / 128 / 64 / manifold | **161 / 43 / 7 / 4 MB** | 170 / 48 / 7 / 4 MB | slightly lower |

Baseline/A+ re-partition overhead from the earlier prototype run (shell64 restore 6.15 vs 3.24 ms)
did **not** reproduce in the final clean A/B (2.56 vs 2.53 ms; shell128 24.3 vs 30.0; 200³ 30.7 vs
141.0). Remaining known overhead: tiny 64³ baseline (+2.7 ms) and manifold baseline (+4.6 ms) from
the extra page-partition pass, and wall-build misses (9 × ~1 ms) because a miss re-partitions the
touched page before the block-graph flood. No further heuristic was added (correctness first).

## 5. Sync status

- `starbeam-twolevel` is the final source of truth; main `starbeam/` untouched by twolevel-proto.
- Root/lead should copy the 7 files listed in §1 into `starbeam/` (3 main + 4 test; `SealEngineFloodTest`
  replaces its old copy), then rebuild the reactor/jar. No poms/docs/other modules changed.
- `SealEngineFastNegationTest` was copied from main reference and only adapted for no-SplitStrategy
  constructor and no `streamCells` field; `SealEngineFloodTest` got the same 3 fast-negation metric
  updates as main's current version.
- Read-only independent verification contact: engine-opt (has final SHA256).

## 4b. Pure 1.1 baseline (same bench, clean same-machine run)

`pathb-bench-old-pure11.txt`: engine sources extracted from main repo **HEAD `9a1346b`** (pure 1.1,
no engine-opt changes) into a temp dir and compiled with javac; same test-classes, same JVM flags,
same bench (`all 3`). Pure 1.1 has no `fastNegated`/owner counters (prints 0/n/a). This run's old-1.1
numbers are higher than the historical v1.1 PERF medians because the 7.7M-cell relabel allocates
heavily and SerialGC timing varies widely; cite as same-bench ranges, not as replacement for PERF.

| Scenario | Pure 1.1 HEAD, same bench (median; reps) | Path B + fast-neg (new) | engine-opt flat + fast-neg |
|---|---:|---:|---:|
| 200³ door-close 1-cell true split | 690.2 ms (690/716/675) [historical PERF 216–264 ms; earlier same-bench runs 45–267] | **1.76 ms** | 59.5 ms |
| 200³ wall split | 1506.4 ms (647/1506/1742) [historical PERF 596–827 ms] | **438.9 ms** | 757.4 ms |
| 200³ wall-restore merge | 192.7 ms (193/185/196) | **30.7 ms** | 141.0 ms |
| 200³ door-open merge | 130.4 ms (138/130/129) | **0.100 ms** | 52.0 ms |
| shell128 door-close split | 183.1 ms (183/174) | **0.607 ms** | 12.38 ms |
| shell128 wall split | 456.3 ms (455/456) | **78.4 ms** | 299.7 ms |
| shell128 wall-restore merge | 75.9 ms (55.9/75.9) | **24.3 ms** | 30.0 ms |
| shell128 door-open merge | 29.4 ms (29.4/28.4) | **0.084 ms** | 8.61 ms |
| shell64 door-close split | 21.1 ms (20.4/21.7/21.1) | **0.310 ms** | 3.58 ms |
| shell64 wall split | 58.8 ms (57.2/60.3/58.8) | **13.35 ms** | 13.33 ms |
| shell64 wall-restore merge | 8.35 ms (8.35/7.90/8.37) | **2.56 ms** | 2.53 ms |
| shell64 door-open merge | 4.17 ms (4.17/15.80/2.91) | **0.107 ms** | 1.023 ms |
| pipe-grid cut / restore | 0.931 / 0.073 ms | **0.117 / 0.053 ms** | 0.335 / 0.161 ms |
| manifold cut / restore | 41.57 / 0.271 ms | **0.591 / 0.062 ms** | 17.88 / 0.138 ms |
| 48³ wall build, 2116 placements | 269.0–275.1 ms, fast=0, floods=2116, splits=1 | **20.0–32.4 ms**, fast=2107, miss=9, floods=9 | 10.6–15.3 ms, fast=2107, miss=9, floods=9 |
| interior A-1 shell64 / shell200 | 0.238 / 0.154 ms (old flood runs, rebuilt=1) | **0.010 / 0.014 ms** (fast=1) | 0.059 / 0.013 ms (fast=1) |
| baseline build 200³ / 128 / 64 / manifold | 606 / 426 / 45.6 / 21.0 ms | 633 / 116 / 14.2 / 11.9 ms | 885 / 225 / 11.5 / 7.3 ms |
| memory after GC 200³ / 128 / 64 / manifold | 170 / 48 / 7 / 4 MB | 161 / 43 / 7 / 4 MB | 170 / 48 / 7 / 4 MB |

Canonical citation guidance:
- "final vs pure 1.1": new column vs `pathb-bench-old-pure11.txt` (same bench); note historical PERF
  ranges separately.
- "final vs engine-opt alternative (both fast-negation)": new column vs `pathb-bench-old.txt`.
- `pathb-bench-new.txt` is the final citable new-engine run.

## 4c. Independent verification (engine-opt, read-only, same SHA)

engine-opt re-ran full reactor on `starbeam-twolevel` at SealEngine SHA
`6B9F58F5…F8D1A6` (unchanged before/after): **BUILD SUCCESS, 148 tests, 0 failures**
(core 9, reference 12, engine 106, paper 21). Re-ran the counterexample/random methods 6/6 green
(F_out local-detour miss + bridge hit, F_in empty/disconnected, tiny fast pass, face/edge/corner,
48³ row wall fast=2107/miss=9, fast-on/off differential 3×60 room + 2×30 archive). Independently
checked the skip-reblock proof and found no correctness issue.

Independent SplitBench/EngineOptProbe numbers (same harness, steady cycles, baseline = old 8234971C jar):
- 200³ door_close **1.05 / 1.41 ms** (cycle0 1.89) vs baseline 184.84 (cycle0 227.08; cycle2 662 GC noise) → ~130–175×.
- 200³ wall_split **348.7 / 357.5 ms** vs baseline 573.2 (cycle0 804.8; cycle2 1320 noise) → ~1.6–2.3× (placement scan dominates; matches our 438.9 ms med order).
- 200³ door_open 0.18–0.21 vs 39–42 ms; wall_restore 38.2 / 44.5 vs 68.4 / 91.6 ms.
- shell128: wall_split 100.1–101.8 vs 119.1–134.1; door_close 0.94–1.60 vs 49.3–49.9; door_open 0.15–0.27 vs 8.8–9.6.
- shell64: wall_split 20.7–21.1 vs 31.2–43.3; door_close 0.98–1.35 vs 30.5–34.7; door_open 0.23–0.74 vs 1.3–2.0.
- manifold cut **0.46–0.50 ms** vs baseline 23.2–28.2 (~50×); pipegrid cut 0.52 vs 0.9–1.7.
- wall_build 64³: x=32 61.7 ms (hit 3843/3844), x=34 46.7 ms (hit 3828/3844) vs baseline 305/265 ms.
- wall_build 200³: **441.8 ms** (p50 0.007, p95 0.015, p99 0.028, max 59.5 = final split; hit 39035/39204, miss 169 = 168 rollback + 1 split) vs baseline 3771.4 ms (p50 0.073) → ~8.5×; miss coordinates match main repo (y,z∈{15,31,…,191,198}).
- fastNegation=false control: twolevel 200³ wall-build regresses to 18.5 s (64³ 546/412 ms), hit=0, floodRuns=3844/39204 → switch effective and fast-negation is essential for Path B wall-build.

Note: `pathb-bench-old.txt` is **engine-opt flat + fast-negation**, not pure old 1.1. For "before" use
`pathb-bench-old-pure11.txt` and/or main repo's 8234971C numbers; this is already labeled in §4/§4b.
