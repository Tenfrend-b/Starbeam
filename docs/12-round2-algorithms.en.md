[简体中文](12-round2-algorithms.md) | **English**

# 12 · Starbeam 1.1 second round: Path A / Path B / hybrid approaches and fast negation

> The version is still **1.1**. This document records the three optimization routes for the 1.1 engine in the second round (Round 2) on 2026-12-21, the final trade-offs, the dynamic policy and measurements.
> Companion documents: [`10-v1.1-architecture.md`](10-v1.1-architecture.en.md) (first-round architecture), [`../benchmarks/README.md`](../benchmarks/README.md), [`../benchmark-suite/results/v1.1/ROUND2_BENCH.md`](../benchmark-suite/results/v1.1/ROUND2_BENCH.en.md) (A/B numbers and full percentiles), [`../benchmark-suite/results/v1.1/DEGRADATION.md`](../benchmark-suite/results/v1.1/DEGRADATION.en.md) (remaining costs).

## 0. One-page conclusion

First-round 1.1 had already reduced A− for “large group + local change + not separated” from a whole-group flood to early-stopping at the in-page/component-graph level, but **true splits** (doorway close, whole wall, narrow-neck cut) still had to do two expensive things:

1. Walk all surviving air and bucket it (`O(A)` traversal + result collection);
2. Rewrite the “owning group” of every surviving air cell (`O(A)` ownership rewrite + member array/list rebuild).

The second round tried three routes:

| Route | What it did | Result | Entered the final engine? |
|---|---|---|---|
| **Path A**: streaming/parallel result collection | Changed true-split “result collection/write-back” to streaming direct fill (`STREAM`) or parallel fill/relabel for large splits (`PARALLEL`), with `AUTO` choosing dynamically by size | Only saves part of the constant in result collection/write-back; the `O(A)` member-ownership rewrite remains; the engine-opt main-repo magnitude summarized by the lead only reaches about **41–44 ms**, no order-of-magnitude improvement (exact values per `round2_ab_*` CSV and ROUND2_BENCH §9) | **No** (retained as control and fallback; `SplitStrategy`/`STREAM`/`PARALLEL`/`AUTO` only in the engine-opt branch and A/B CSVs) |
| **Path B**: two-level ownership | Each A cell points at an **in-page local connected block** (`(blockId << 32) | indexInBlock`), blocks point at the global group; a true split = block-graph traversal + **re-pointing block ownership**, no longer rewriting surviving members cell by cell | 200³ doorway close: pure 1.1 same bench 690 ms (historical PERF 216–264 ms) → engine-opt flat+fast negation 59.5 ms → **Path B+fast negation 1.76 ms**; whole-wall restore 141→30.7 ms, doorway-open merge 52.0→0.100 ms; the **placement scan for building the whole wall** is still the main cost (328 ms of 439 ms) | **Yes** (as the foundation of the final engine) |
| **Fast negation** | For “single-cell A− and group non-empty”, first use a 26-neighbourhood 3×3×3 shell as a non-split witness; if it holds, skip the split flood and page repartitioning | 99.57% of block-by-block wall steps skipped (2,107 hits, 9 misses out of 2,116 steps in 48³); single-cell interior A− 0.010–0.014 ms | **Yes** (ported onto Path B; on by default, can be disabled) |

**Final engine = Path B (two-level ownership) + fast negation + A+ incremental block repair**, version still **1.1**, source SHA256 `31E58568…D206` (`SealEngine.java`, frozen at 2026-12-21 19:21:11; initial version `6B9F58F5…` at 18:49:32; the final source is in worktree `starbeam-twolevel`, copied back to the main repo by the lead and the jar rebuilt). Path A experiments remain in the engine-opt branch's `starbeam.engine.splitStrategy` (`LEGACY/STREAM/PARALLEL/AUTO`) and `round2_ab_*` CSVs for comparison; **Path B has no `SplitStrategy`/`STREAM`/`PARALLEL`**: large groups use block-graph flood, small groups with fewer than 512 survivors use exact cell-level DFS (`floodTiny`).

> **A/B citation basis** (`PATHB_REPORT.md` §4/§4b, same bench, same JVM flags, same machine):
> - **final vs pure 1.1**: `pathb-bench-old-pure11.txt` (main-repo HEAD `9a1346b` pure 1.1 source, same bench);
> - **final vs engine-opt alternative**: `pathb-bench-old.txt` (main-repo target/classes at the time, already flat 1.1 + fast negation; both have fast negation, the difference is only Path B);
> - pure 1.1's 7.7M cell-by-cell relabel has high variance under SerialGC (same bench 690 ms, historical PERF 216–264 ms; earlier runs 45–267 ms), so **list both the same-bench and historical PERF ranges**; do not treat a single absolute value as conclusive.

---

## 1. Path A: result collection for true splits (STREAM / PARALLEL / AUTO)

### 1.1 Problem

At the end of a first-round true split, flood writes every visited air cell into one global `out` list, then buckets by component, copies into arrays of exact per-group size, and finally writes the member index. There are two `O(A)` allocations and copies here.

### 1.2 Three strategies

| Strategy | Approach |
|---|---|
| `LEGACY` | Original: global `out` list + bucket/scatter, then copy into each component |
| `STREAM` | Record only expanded graph nodes; **fill each component's exact-size array directly on the fly** during traversal, saving the global `out` and the second copy |
| `PARALLEL` | On top of `STREAM`, use a helper thread pool to fill in parallel for collection/relabelling above a threshold (`starbeam.engine.parallelMinCells`, default **500,000** cells) |
| `AUTO` (engine-opt default) | Use `STREAM` by default; upgrade to `PARALLEL` when the collected cell count ≥ `starbeam.engine.autoParallelMinCells` (default **1,000,000**). Small splits do not pay thread-pool overhead |

System property: `-Dstarbeam.engine.splitStrategy=LEGACY|STREAM|PARALLEL|AUTO` (case-insensitive, unknown values fall back to `AUTO`); instances can override with `setSplitStrategy(...)`. Related counters: `legacySplits` / `streamSplits` / `parallelSplits`, `streamCells`, `parallelTasks` / `parallelCells` (the old engine does not have these fields; they are empty in CSV).

### 1.3 Why it was not adopted

`STREAM`/`PARALLEL` only change part of the constant cost of “how results are collected and member indices are written”; **a true split still has to rewrite the ownership of every surviving cell** (`O(A)`). In the single-cell true-split scenario of doorway close, pure 1.1 same bench is 690 ms (historical PERF 216–264 ms); Path A in the engine-opt main repo only reaches about **41–44 ms** (lead summary; exact values per `round2_ab_*`), no order-of-magnitude change; afterwards flat + fast negation on the same bench is **59.5 ms**, while Path B + fast negation is **1.76 ms**. For block-by-block whole-wall construction it is even clearer: placement scanning (39,204 changes decided as A− one by one) already dominates, and the collection strategy cannot save it.

So Path A's code stays in the engine-opt branch and `round2_ab_*` data:

- `round2_ab_legacy_{perf,percentiles}.csv`
- `round2_ab_stream_{perf,percentiles}.csv`
- `round2_ab_parallel_{perf,percentiles}.csv`
- `round2_ab_auto_{perf,percentiles}.csv`

**The right way to read A/B**: the four strategies run back to back in the same round, on the same batch of `strategy` scenarios; look at the relative differences for the same shape/action, and do not take absolute values across windows. Results summary in [`ROUND2_BENCH.md`](../benchmark-suite/results/v1.1/ROUND2_BENCH.en.md) §9.

---

## 2. Path B: two-level ownership

### 2.1 Data model

```
A cell (AIndex value) = (blockId << 32) | indexInBlock
block (in-page local connected block) ── blockOwner[b] ──> global group gid
group gid ──> block list (linked by gid) ──> each block holds its own A-cell array
```

- Each 16³ page's A set is partitioned into **ownership blocks** (`PageBlocks`) by **6-connected in-page components**; a block belongs to only one page and only one group.
- Groups no longer maintain a contiguous “member array + member index”; a group's members = the concatenation of the cell arrays of all blocks it owns. Public API (`groupMembers`, `sizeOf`, `firstCellOf`, `forEachMember`, `groupOf`) semantics are exactly the same as in the first round; `groupOf(p)` finds the block through `ownerOfValue(a.get(p))` and then reads `blockOwner`.
- `PageTopology` (the first round's lazy in-page topology) is still retained, for the flood's page-level view and archive/diagnostics; **ownership blocks are always maintained for every non-empty page**, independent of whether `PageTopology` has been built.

### 2.2 A−: delete cell → repartition only affected pages → block-graph split check

1. **Detach cell**: `a.remove(p)` + O(1) swap-remove in the owning block's cell array; `gSize--`. No more whole-group rewriting.
2. **In-page repartitioning** (only for pages that lost A cells): `reblockPages(pages)` re-partitions that page's A set into 6-connected components (at most 4,096 cells per page); new blocks inherit the owner from the block of any old cell in the block. **Not a single surviving cell outside that page is touched**.
3. **True split**: for each group affected by deleted cells, do a **block-graph flood** seeded by “surviving blocks adjacent to deleted cells”:
   - nodes = ownership blocks, edges = cross-page A-A contacts (lazily rebuild each page's adjacency, `ownerAdjacencyNanos`);
   - union-find early stop on the block graph: all seeds already connected → not split, finish (`ownerFloodNanos`);
   - otherwise bucket the visited blocks by exact component, and **change `blockOwner` block by block** (`ownerBlockRelabels` / `ownerPagesReblocked` / `ownerCellsReblocked`), without rewriting the value of any A cell inside a block.
4. Small groups (< `TINY_GROUP_CELLS=512`) still use the exact cell-by-cell BFS fallback (`fallbackFloods`), because maintaining blocks for a 27-cell small room is not worthwhile.

**Benefit**: true-split survivors only get “block-ownership re-pointing” (the block count is roughly the number of non-empty pages × components per page, far smaller than the A cell count); no more per-cell write-back or member-list rebuild. **Cost**: block-graph traversal + page repartitioning + adjacency rebuild still grow with the number of affected pages/blocks; the **placement scan** (turning 39,204 block changes into A−/A+ decisions) is entirely outside this layer, and Path B does not touch it either.

### 2.3 A+ / merge

- Newly appearing A cells first find connected blocks in the page; each block creates a group or merges into an existing group; union-find over the 6-neighbour A-A contacts of new cells; `merge` (merging two groups) splices the absorbed group's **block list**, re-points its blocks' `blockOwner`, and releases the group id.
- **Merging is very cheap**: no traversal of surviving air; it only touches the head/tail of both block lists and the blocks' owners. 200³ doorway open (merging two large groups of 3.8M + 3.8M) under Path B is about **0.100 ms** (`TwoLevelBench`; old engine on the order of 57 ms).
- **A+ small restores/baseline builds have a small regression** (lead summary; per the final same-bench A/B): page-block maintenance and baseline table construction for small shapes add one block layer; for large shapes the merge gain far outweighs this fixed cost.

### 2.4 New counters and APIs

`SealEngine.BatchResult` adds (the `owner*` fields are this round's Path B counters):

| Field | Meaning |
|---|---|
| `ownerPagesReblocked` | Number of pages repartitioned in this A− |
| `ownerCellsReblocked` | Number of A cells rewritten during repartitioning (≤ 4,096 per page) |
| `ownerBlockRelabels` | Number of blocks whose owner was changed in true splits/repartitioning |
| `ownerReblockNanos` | In-page repartitioning time |
| `ownerAdjacencyNanos` | Cross-page adjacency rebuild time |
| `ownerFloodNanos` | Block-graph flood time |
| `ownerWarmNanos` | Time to pre-warm page topology (`PageTopology`) after the flood |
| `scanNanos` / `mutateNanos` | Per-batch “change registration/scan” and “engine state mutation” time (`scanNanos` is 0 in the old engine) |
| `fastNegated` / `fastNegationMisses` | Fast-negation hit/miss counts (see §3) |

Public queries: `ownerBlocks()` (currently active block count), `ownerPages()` (number of non-empty ownership pages), `setFastNegationEnabled(boolean)` / `fastNegationEnabled()`, `hasDirtyTopology()` / `dirtyTopologyPages()` / `settleTopology()`, `columnMask(p)` / `nearestBarrierDistance(p, dir)` / `raySegments(p)` (ray/column query helpers for standalone/benchmarks). `statsLine()` prints `owners[blocks=...,blockHigh=...,adjDirty=...]`.

### 2.5 Measurements (`TwoLevelBench` A/B, 2026-12-21 18:53–18:57, **old 1024³/base0 placement**)

> Basis: `TwoLevelBench.roomMap` uses the default 1024³ domain/base0 for 200³ (the first round's `V11Bench` placement); `Round2Bench`'s official placement is 208³/base2. A/group/wall cell counts are the same, page alignment differs. The three columns below come from the same bench, same JVM flags, same machine: **Path B + fast negation (final)**, **engine-opt flat + fast negation** (alternative, old `target/classes`), **pure 1.1 HEAD** (main repo `9a1346b` source, same bench). Raw logs in `bench-round2/pathb/{PATHB_REPORT.md,pathb-bench-new.txt,pathb-bench-old.txt,pathb-bench-old-pure11.txt}`.

| Scenario | Pure 1.1 HEAD, same bench | engine-opt flat + fast negation | **Path B + fast negation (final)** | Notes |
|---|---:|---:|---:|---|
| 200³ doorway close (1-cell true split) | 690.2 ms (historical PERF 216–264) | 59.5 | **1.76** | `fast=0 miss=1`; 1 page / 3,840 cells repartitioned, 1,183 block re-points; flood≈1.35 |
| 200³ doorway open (1-cell merge) | 130.4 | 52.0 | **0.100** | 1 page / 3,841 cells, 1,184 block re-points; no flood |
| 200³ whole-wall split (39,204 cells, including placement scan) | 1,506.4 (historical 596–827) | 757.4 | **438.9** | scan≈328 + mutate≈38; 169 pages / 588,060 cells, 1,183 blocks; flood≈20.5, reblock≈7.4, adj≈14.6 |
| 200³ whole-wall restore (merge) | 192.7 | 141.0 | **30.7** | 169 pages / 627,264 cells, 1,184 blocks |
| shell128 doorway close / open | 183.1 / 29.4 | 12.38 / 8.61 | **0.607 / 0.084** | 1 page / 3,840 cells; 405–406 blocks |
| shell128 whole-wall split / restore | 456.3 / 75.9 | 299.7 / 30.0 | **78.4 / 24.3** | 81 pages / 238,140 cells; 405–406 blocks |
| shell64 doorway close / open | 21.1 / 4.17 | 3.58 / 1.023 | **0.310 / 0.107** | 1 page / 3,840 cells; 75 blocks |
| shell64 whole-wall split / restore | 58.8 / 8.35 | 13.33 / 2.53 | **13.35 / 2.56** | 25 pages / 57,660 cells; 75 blocks; on par with flat |
| pipegrid single-pipe cut / restore | 0.931 / 0.073 | 0.335 / 0.161 | **0.117 / 0.053** | 549-cell flood, 4 pages; 1 page / 1,206 cells, 1 block |
| manifold single-pipe cut / restore | 41.57 / 0.271 | 17.88 / 0.138 | **0.591 / 0.062** | 85,959-cell flood, 64 pages; 1 page / 1,206 cells, 1 block; flood≈0.34 |
| 48³ block-by-block wall (2,116 placements) | 269.0–275.1 (fast=0, 2,116 floods) | 10.6–15.3 | **20.0–32.4** | All three columns fast=2,107 / miss=9 (99.57%); Path B's 9 misses about 1 ms each (repartition first, then block-graph flood) |
| interior A−1 (non-split) shell64 / shell200 | 0.238 / 0.154 | 0.059 / 0.013 | **0.010 / 0.014** | Fast-negation hits; floodRuns=0, pagesRebuilt=0 |
| baseline build 200³ / 128 / 64 / manifold | 606 / 426 / 45.6 / 21.0 | 885 / 225 / 11.5 / 7.3 | **633 / 116 / 14.2 / 11.9** | High variance; 64³ +2.7 ms, manifold +4.6 ms (one extra partition per non-empty page) |
| heap usage (`used` after `System.gc()`, **not** a footprint measurement) | 170 / 48 / 7 / 4 MB | 170 / 48 / 7 / 4 MB | **161 / 43 / 7 / 4 MB** | shell200 / 128 / 64 / manifold |

**Conclusions**:

- Path B turns “cell-by-cell rewriting on true splits” into “block-ownership re-pointing”: 200³ doorway close **1.76 ms** (same-bench pure 1.1 690 ms; flat+fast negation 59.5 ms), single-pipe cut **0.591 ms** (flat 17.88 ms; pure 1.1 41.57 ms), large-group merge **0.100 ms** (flat 52.0 ms; pure 1.1 130.4 ms).
- Whole-wall construction is still about **439 ms**, of which about **328 ms is the placement scan** (39,204 changes decided and registered as A− one by one); **Path B does not touch this part**; `flood` is only about 20 ms and repartitioning about 7 ms. This is exactly the first item of “remaining costs” in [DEGRADATION.md](../benchmark-suite/results/v1.1/DEGRADATION.en.md).
- **Path B's cost**: in the block-by-block wall, the 9 fast-negation misses cost about 1 ms each (repartition the page first, then block-graph flood), so the 48³ block-by-block wall at 20–32 ms is slower than flat's 10.6–15.3 ms; `shell64` baseline +2.7 ms, `manifold` baseline +4.6 ms (one extra in-page partition per non-empty page). **The prototype round's reported “A+ small-restore regression (shell64 restore 6.15 vs 3.24 ms)” did not reproduce in the final clean A/B** (shell64 restore 2.56 vs 2.53 ms, shell128 24.3 vs 30.0, 200³ 30.7 vs 141.0). No further heuristics were added (correctness first).
- **A+ regression and fix (Path B initial `6B9F58F5` → A+ incremental-block fix `31E58568`)**: `TwoLevelBench` did not test single-cell A+1 or block-by-block wall teardown; `Round2Bench` full runs show that the Path B initial version regressed significantly on “adding A batch by batch to a large existing-A page” — single-cell A+1 `shell200` 0.0087→**0.168 ms** (16×), shadow repair 0.125→**1.87 ms**, block-by-block wall teardown `shell200` 111→**4,970 ms** (45×; `shell128` 29→2,473, 84×), random 64-block batch teardown 157→**5,591 ms**, block-by-block shell build `shell64` 379→1,689 / `shell128` 1,478→13,036 ms. Root cause: A+ called `reblockPages` to repartition the whole page for every page that gained new A (≤4,096 cells/page, 0.1–0.3 ms/page). **The fixed version** changes `addA` to `incrementalPageAdd` (in-page DSU only merges/extends affected blocks, and only rewrites indices of absorbed blocks and new cells): same bench (`PATHB_REPORT_A_PLUS.md`) block-by-block wall teardown `shell200` **177.9–209 ms** (pure 1.1 129.4; initial 4,970), `shell128` **46.8 ms** (pure 46.4), `shell64` **14.9–28.3 ms** (pure 16.1); random batch teardown `shell200` **85.5 ms** (pure 184.3), `shell128` 32.1 (pure 52.1); single-cell A+1 **0.005–0.08 ms**; `ownerCells` 200³ block-by-block teardown **196,020** (initial 148,015,152; old whole-page rewrite). **Remaining**: shadow repair 0.25–1.67 ms (pure 0.29/0.19/0.93, limited improvement, high variance); block-by-block teardown shell64/shell200 still about 1–1.6× pure 1.1; `shell_perblock_destroy` 64³ 1,464 ms is A−-dominated (3,843 floods), not an A+ issue; A+ whole-wall restore/doorway open were not separately retimed (ownerCells 200³ 627,264→196,020, all tests green). Official-placement full rerun see ROUND2_BENCH §9.5; pre-fix data retained in `SCENARIOS.md` §3.8 / `DEGRADATION.md` §二.9.
- Full numbers under the official placement (208³/base2) are in [ROUND2_BENCH.md](../benchmark-suite/results/v1.1/ROUND2_BENCH.en.md) §9 and `round2_new_percentiles.csv`; the table above is the old placement, the magnitude agrees, and items must not be subtracted one from another.

---

## 3. Fast negation: non-split witness for single-cell A−

### 3.1 Rules (verbatim corresponding to `SealEngine.fastNegates`)

Applies only to deletion attempts satisfying “**exactly 1 A cell of the group is deleted in this batch, and the group is non-empty after deletion**”; judged on the **post-deletion A state**, before page repartitioning (at this point block ownership is still old, so cells on the shell can be checked for same-group membership via `ownerOfValue`):

1. Take the **3×3×3 = 27-cell shell** around the deleted cell `v` (excluding the centre), keeping only cells of the **same group** that are still A, denoted `shellMask`.
2. `F_in` = the 6 face neighbours on the shell that belong to the **same page** (`SHELL_FACE_BITS`); must have `F_in ≠ ∅`, otherwise fail.
3. Within the in-page 26-neighbour shell, all of `F_in` must be **mutually connected** (`shellFlood`, starting from one of the face neighbours).
4. `F_out` = **cross-page** face neighbours on the shell; for each `F_out`, it must connect back to `F_in` through A cells within the whole 3×3×3 shell (cross-page adjacency allowed).
5. All pass → **prove the group stays connected after deletion**: **skip both in-page repartitioning and the block-graph flood**; only keep detaching the cell, block table/index updates, `gSize--`, `PageBlocks.aCount--`, and mark the relevant pages' cross-page adjacency dirty (deleting a cell may remove a cross-page contact). Fail → `fastNegationMisses++`: repartition the affected pages first, then block-graph flood (or tiny cell-level fallback).

**Why it holds**: if every surviving A neighbour in `v`'s 6-neighbourhood (including cross-page ones) can connect back to `F_in` within the 26-neighbourhood around `v`, then deleting `v` cannot cut the group into two parts; and the part outside the 26-neighbourhood can only connect to `v` via these 6 face neighbours. This is a purely local witness and does not replace exactness: when the witness fails, it always falls back to the full flood.

**Switch and counters**: `-Dstarbeam.engine.fastNegation=false` (default **true**) or `setFastNegationEnabled(false)`; counters `fastNegated` / `fastNegationMisses` are only counted when enabled (when off, miss is 0; do not misread that as “all hits”). An empty column in JSON/CSV means the old engine did not have the field, not 0.

### 3.2 When it hits and when it misses

| Scenario | Result | Reason |
|---|---|---|
| Interior 1-block placement (air on all sides, non-split) | **Hit** | All 6 face neighbours are on the same page and connected |
| Intermediate steps of block-by-block wall construction (occupy 1 A cell, not cut) | **Hit** (48³: 2,107 / 2,116) | Face neighbours still connect back within/across pages |
| **Last block of a doorway** in block-by-block wall construction / the “last cell” that closes the wall | **Miss** | Face neighbours on the shell split into two sides → `F_in` disconnected or `F_out` cannot connect back → exact true split |
| The 9 misses in the 48³ block-by-block wall | Miss | Log `missAt` lists 9 coordinates: `(15,15) (15,31) (15,46) (31,15) (31,31) (31,46) (46,15) (46,31) (46,46)`; at deletion the face neighbours belong to different local blocks, witness fails, falls back to exact flood |
| A narrow door/1×1 doorway gets blocked | **Miss** | This is exactly a true split, `fastNegationMisses=1`; `shell200` doorway close is still 1.76 ms (block-graph flood) |
| Multiple cells deleted at once (whole-wall batch, 9-cell pipe cross-section) | No fast negation | Rule limited to `removed.size()==1` |
| A+ (picking up a block/tearing down a wall/merging) | Not applicable | Only additions, goes through the A+ path |

**Hit-rate reference**: `TwoLevelBench` 48³ block-by-block wall 2,116 steps: `fast=2,107, miss=9, hitRate=99.57%`, 9 floods (including 1 true split), total 20.0–32.4 ms (about 9–15 µs/step). Same bench pure 1.1 is 2,116 floods / 269–275 ms; engine-opt flat+fast negation is 10.6–15.3 ms. **On the hit path both are about equally fast; Path B's 9 misses are about 1 ms each (repartition first, then block-graph flood), so the block-by-block wall total is higher than flat.** On first-round 1.1-final the same 48³ block-by-block wall flooded at every step. **This is why the second-round block-by-block wall median dropped to the 0.01–0.03 ms range**; but `max` is still the true split of the doorway-closing block.

**Boundaries**: fast negation only saves “single-cell, non-split” A−. It does not make true splits cheaper (that is Path B's job), nor reduce placement scanning (that is not in the engine's flood); no hits for multi-cell batches or true splits/narrow necks. It also does not change any result — all hits and misses are verified step by step by the independent oracle/verify (`ROUND2_TABLES` and counters in `round2_new_steps.csv`).

---

## 4. Which path does one A− take: dynamic policy

```
Batch changes
  ├─ Phase 0: κ/A update (place/break block → candidate A−/A+ registration; scanNanos)
  ├─ Phase 1: A− (do first; within the same synchronous batch)
  │     ├─ single A−, fast negation on → 26-neighbourhood witness succeeds? ── yes → skip repartitioning and block-graph flood (fastNegated)
  │     │                                        └─ no → fastNegationMisses++ → take the exact path below
  │     ├─ group has < 512 cells left → cell-by-cell BFS fallback (tiny fallback)
  │     ├─ otherwise → in-page repartitioning (affected pages ≤ 4,096 cells) → block-graph flood
  │     │        ├─ seeds are all connected early on the block graph → not split, finish (early stop)
  │     │        └─ otherwise → bucket by exact component → re-point owner per block (no cell-by-cell rewriting)
  │     └─ local blocks of complex pages (>8 in-page components) are equally block-graph nodes (no longer cell-level leaves); PageTopology is only a lazy archive/diagnostic view
  └─ Phase 2: A+ (do after; new-cell connected blocks → create group/merge/union; block-list splicing)
```

**Dynamic decision points**:

- **Fast negation** (on by default): `single A−` ∧ `witness holds` → shortest path; otherwise automatically fall back to the exact path. Not a global “on/off mode”, but judged independently per removal group.
- **TINY=512**: small groups use cell-level, avoiding building page/block structures for a 27-cell small room.
- **Early stop**: block-graph flood exits immediately when the seeds are connected; the cost relates to the “local graph around the change”, not the whole group.
- **`COMPLEX` pages (>8 local components)**: in Path B their local blocks **are** block-graph nodes (the COMPLEX flag of `PageTopology` only affects the lazy topology/archive view), so `manifold` single-pipe cut drops from 17.88 ms to 0.591 ms; but the more fragmented the page, the closer the block count is to the cell count, and the larger the block graph itself.
- **Path A's AUTO (engine-opt control branch only)**: `STREAM` by default; upgrade to `PARALLEL` only when ≥ 1,000,000 cells are collected; explicit `PARALLEL` threshold 500,000. The final engine does not use it as a foundation, so it is only a design record here.

---

## 5. A/B and verification (where to look)

- **A/B**: Path B vs flat+FN vs pure 1.1 same-bench comparison in `bench-round2/pathb/PATHB_REPORT.md` (§4/§4b) and §2.5; Path A four strategies in `round2_ab_*`; fast negation on/off in `round2_new_fn_off_*`; final engine full rerun in `round2_new_*`; summary in `ROUND2_BENCH.md` §9.
- **Correctness**: `Round2Bench` full 3,753 checkpoints / 517,100 step-by-step steps; three-layer validation by independent oracle, engine `verify()`, `oraclePartition()`; `SealEngineFastNegationTest` (7 tests) and `TwoLevelOwnershipTest` (6 tests) cover fast-negation true/false witnesses, in-page/cross-page, boundary, random differential. On `starbeam-twolevel`, `mvn -o -q clean test`: **149 tests, 0 failures, 0 errors** (engine 107 = original 93 + 7 fast negation + 6 two-level ownership; core+paper+reference 42).
- **Independent review (engine-opt, read-only, same SHA)**: `PATHB_REPORT.md` §4c. Independent probe against the baseline 8234971C jar: 200³ doorway close **1.05 / 1.41 ms** vs 184.84 ms; whole-wall split **348.7 / 357.5 ms** vs 573.2 ms; whole-wall restore 38.2 / 44.5 vs 68.4 / 91.6 ms; `shell128` doorway close 0.94–1.60 vs 49.3–49.9 ms; `manifold` 0.46–0.50 vs 23.2–28.2 ms; **200³ block-by-block wall 441.8 ms (p50 0.007, p95 0.015, p99 0.028, max 59.5 = final true split; 39,035/39,204 hits, 169 misses = 168 rollbacks + 1 split) vs baseline 3,771.4 ms**; with fast negation off it degrades to **18.5 s** (0 hits), showing the switch works and that fast negation is required for Path B's block-by-block wall. Absolute numbers differ slightly from `TwoLevelBench` due to probe/warm state/GC; magnitude agrees.
- **Known costs**: the 9 fast-negation misses in the block-by-block wall cost about 1 ms each (20–32 ms vs flat 10.6–15.3 ms); `shell64` baseline +2.7 ms, `manifold` baseline +4.6 ms; the prototype round's A+ small-restore regression did not reproduce in the final clean A/B. `shell200` block-by-block shell teardown not run; absolute numbers for old and official placements must not be mixed — both are written in `ROUND2_BENCH.md` §11 and `SCENARIOS.md` §八.
- **Known costs (official-placement full set, Path B initial version)**: A+ adding A to an existing large page regression (single-cell A+1 16×, block-by-block wall teardown 45×, block-by-block shell build shell128 8.8×) — see §2.5 and `SCENARIOS.md` §3.8; the A+ incremental-block fixed version (`31E58568…`) has largely pulled the regressions back (see above); other costs (fast-negation miss, small baseline) as above.

## 6. Maintenance notes

- When changing `PageBlocks`/`blockOwner`/`reblockPages`, the three invariants must hold: “**a block belongs to only one page and only one group; each block has one owner; the group block list's head and tail are consistent**”; `verify()` and `TwoLevelOwnershipTest` catch inconsistencies.
- When changing `fastNegates`, rules 2–4's `F_in`/`F_out`/26-adjacency and `SHELL_FACE_BITS` are correctness-critical; **treating “witness failed” as “not split” is not allowed**.
- New counters are additive and do not change semantics; `fastNegated`/`fastNegationMisses` are empty in the old engine and both 0 when fast negation is off.
- Path A's `SplitStrategy`/`STREAM`/`PARALLEL`/`AUTO` exist only in the engine-opt control branch and A/B CSVs; the final engine does not have them, do not write them as default behaviour in new docs.

---

*Data: `benchmark-suite/results/v1.1/bench-round2/pathb/` (`PATHB_REPORT_A_PLUS.md` + `PATHB_REPORT.md`, `pathb-aplus-{new,prefix,pure11}.txt`, `pathb-bench-{new,old,old-pure11}.txt`; `TwoLevelBench` old 1024³/base0 placement); `round2_*` CSV; code: `starbeam-twolevel/starbeam-engine/src/main/java/dev/starbeam/engine/SealEngine.java` (final A+ fixed version SHA256 `31E58568…D206`; initial `6B9F58F5…`), `PageBlocks.java`. Absolute numbers are from runs on a shared machine, for magnitude reference; the final A/B follows `PATHB_REPORT_A_PLUS.md` and ROUND2_BENCH §9.*
