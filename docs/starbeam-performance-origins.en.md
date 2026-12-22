[简体中文](starbeam-performance-origins.md) | **English**

# Implementation origins of Starbeam's large-span airtight structures

Starbeam is a real-time maintenance and verdict engine for ultra-large-span airtight structures on Paper 1.20.1. The large-span capability and high performance of the current 1.1 come from a set of cooperating designs: writing airtightness decisions as a data structure suited to incremental maintenance, confining changes to the affected 16³ pages and ownership blocks, using local witnesses to skip exact computation for most single-cell deletions, turning additions and merges into in-page block updates, and moving group boundaries and heavier computation off the query and edit critical paths.

The following explains the verdict logic, data organization, the update path of one change, the sources of performance, scale data and cost boundaries. The numbers in this document come from the pure-Java engine probe and the final benchmarks; for methodology see [ROUND2_PERF_SUMMARY.md](../benchmark-suite/results/v1.1/ROUND2_PERF_SUMMARY.en.md) and [ROUND2_BENCH.md](../benchmark-suite/results/v1.1/ROUND2_BENCH.en.md).

## 1. Main airtightness decision logic

### 1.1 Blocks are first classified into two types

Starbeam classifies each block into one of two classes:

- **PASSABLE**: passable;
- **BARRIER**: barrier.

The classification is determined by server policy, or can be taken over by an external `BlockStateOracle`. `barrier-list` mode treats only the materials in the list as barriers and everything else as passable; `passable-list` mode treats air and additional passable materials as passable and everything else as barrier. The algorithm reads only the binary classification and does not care who placed the block.

### 1.2 Passable cells that are star-closed in all six directions are A cells

A passable cell that can meet a barrier along all six axes ±X, ±Y and ±Z before leaving the domain is called an A cell, also known as star-closed air.

Checking whether a cell is star-closed does not require scanning cell by cell along six rays every time. The map maintains, for every X, Y and Z line, the minimum and maximum barrier coordinates; for a given cell, as long as it lies between the two extremes, there are barriers on both sides of that axis. In the typical case this step is six array reads and integer comparisons. When a barrier extremum changes, the corresponding line is scanned to recompute the extrema.

### 1.3 A cells form groups, and groups are judged by their boundary

A cells form connected components by six-adjacency; a connected component is called a group. The group boundary is the cells face-adjacent to cells in the group but not belonging to the group. The rule is:

> If every cell on a group's boundary is BARRIER, the group is SEALED; if there is even one PASSABLE cell on the boundary, the group is OPEN.

Six-direction star closure only says that the straight-line directions are blocked. An L-shaped channel or other curved path may still lead outside, so an A cell is only a candidate that enters the final decision. An independent check of a glass house by the project showed: all 2,227 physically enclosed air cells are A cells, belonging to two SEALED groups; another 16 cells are in the A set, but their group is OPEN. The boundary check excludes these "star-closed but externally reachable" cells from the safety conclusion.

### 1.4 Query results

External query results are classified as:

- **SEALED**: air in the current region that is in a confirmed sealed group;
- **OPEN**: not airtight, or the target is not airtight air;
- **PENDING**: the data is not yet ready or the version has not caught up, and cannot be taken as a safe conclusion;
- **UNAVAILABLE**: not in a managed region, world mismatch, or engine unavailable.

Only SEALED corresponding to the latest revision and epoch can serve as an airtightness answer.

## 2. Current data organization: 16³ pages, ownership blocks and groups

### 2.1 Pages

The map is organized in 16×16×16 pages, aligned with the StarMap and `AIndex`. Each page holds at most 4,096 cells. The A set is stored in `AIndex`; a page is the unit of locality and also the unit of repartitioning and archiving.

### 2.2 Two-level ownership

Within each non-empty page, the A cells are divided by in-page 6-adjacency into several **ownership blocks**, i.e. page-local connected components. Ownership has two levels:

```text
A cell  ──(blockId << 32) | indexInBlock──>  ownership block
ownership block  ──blockOwner[b]──>  global group gid
global group gid  ──>  block list  ──>  each block holds its own A-cell array
```

- A block belongs to only one page and only one group;
- A group owns a list of blocks; the group size is the sum of the cell counts in its blocks;
- `groupOf(p)` first finds the block from the A-cell value, then reads the block's owner;
- The query interfaces `groupMembers`, `sizeOf`, `firstCellOf`, `forEachMember` keep their semantics unchanged.

This organization reduces the write amplification of "which group a cell belongs to" from cell level to block level. If the A cells in a page still form one connected component, there is only one block; even if the page has many A cells, a split only re-points the owner of this block. When the in-page A cells are cut into multiple components, the number of blocks grows with the number of components, but is usually far smaller than the number of cells.

### 2.3 Small groups and complex pages

- Groups with fewer than `TINY_GROUP_CELLS=512` cells take exact cell-by-cell BFS. A small room has few A cells, so direct cell-by-cell traversal is cheaper and no block structure needs to be maintained. The threshold can be overridden with `-Dstarbeam.engine.tinyGroupCells=N`.
- Complex pages with more than 8 in-page components also make every page-local block a block-graph node. On complex pages the number of blocks approaches the number of cells, and the block graph grows accordingly, but correctness and the unified path are preserved.
- `PageTopology` holds the page-level view for archiving and diagnostics; ownership blocks are maintained by `PageBlocks` in every non-empty page. Construction of `PageTopology` can be deferred and does not block the edit critical path.

## 3. How one block change is processed

### 3.1 Collect events and compare with the real world

When events such as placement, breaking, explosions, pistons, burning, fluids or block fading arrive, the affected positions are recorded first; on the next tick the actual block states in the world are read uniformly and compared with the StarMap.

- Changes whose classification does not change, such as swapping one passable decoration for another, construct no engine change and do not enter the worker. In per-edit tracking they are recorded as `same-class`, with an engine cost of 0.
- While a region is backlogged or rebuilding, positions remain in `SyncCoalescer`, and new events at the same coordinate coalesce. Once the region returns to quiescent, it reads the final world once and submits one final diff. This way the diff is never taken against a stale StarMap, and place-then-break changes are not lost.

### 3.2 Collect only possibly affected candidates

Changing a cell only affects passable cells on the six axial rays passing through it, plus the cell itself. Ray candidates are collected once before and once after the change, comparing which cells newly become A and which are no longer A. When placing a barrier, if some direction has no other barrier before the region boundary, that direction cannot produce new A cells, so candidate collection skips it.

The cost of candidate scanning depends on the number of changes, the ray lengths and the barrier extrema. It is the main cost of whole-wall batch construction; see §5.3.

### 3.3 A−: try fast negation first

For a deletion in which the group has exactly 1 A cell removed in this batch and remains non-empty afterwards, Starbeam performs a local non-split witness on the post-deletion A state, before page repartitioning:

1. Take the 3×3×3 shell around the deleted cell, 27 cells not including the centre; keep only cells in the same group that are still A.
2. `F_in` is the 6 face neighbours on the shell that belong to the same page; `F_in` must be non-empty.
3. In the shell under in-page 26-adjacency, `F_in` must all be connected to one another.
4. `F_out` is the cross-page face neighbours on the shell; every `F_out` must connect back to `F_in` through A cells within the 3×3×3 shell.
5. If all pass, it is proved that the group is still connected after the deletion: skip in-page repartitioning and block-graph flood, keeping only cell removal, block-table and index updates, `gSize--`, `aCount--`, and cross-page adjacency invalidation.

On witness failure, `fastNegationMisses` is counted and the exact path is taken. Fast negation is on by default and can be disabled with `-Dstarbeam.engine.fastNegation=false` or `setFastNegationEnabled(false)`; the counters are `fastNegated` and `fastNegationMisses`.

Why it holds: deleting a cell can affect connectivity only through its six face neighbours. If every surviving face neighbour can connect back to the others within the surrounding 26-neighbourhood, and the part outside the shell can only connect to the deleted cell through those face neighbours, then the deletion cannot split the group. This is a local sufficient condition, not a replacement for exactness; when the witness fails, the full computation is always used as a fallback.

Fast negation has a high hit rate: in 48³ block-by-block wall building, 2,107 of 2,116 steps hit, a hit rate of 99.57%; in `shell200` ordered block-by-block wall building, 39,035 of 39,204 steps hit, triggering only 169 floods. The interior single-cell A− p50 is 0.043 ms.

### 3.4 Fast-negation miss: page repartitioning and block-graph flood

When exact processing is needed:

1. **Cell removal**: remove the cell from `AIndex`, do an O(1) swap-remove in its block, `gSize--`.
2. **Repartition affected pages**: only pages that lost A cells are re-partitioned by in-page 6-connectivity, at most 4,096 cells per page. Surviving cells not in those pages are not touched.
3. **Block-graph flood**: nodes are ownership blocks, edges are cross-page A-A contacts; cross-page adjacency is rebuilt on demand from the cells in the blocks. Use the surviving blocks adjacent to the deleted cell as multi-source seeds:
   - If the seeds are all connected in the block graph, stop early: the group did not split;
   - Otherwise bucket the visited blocks by exact component, re-point `blockOwner` block by block, without rewriting the value of any A cell inside the block.
4. Groups with fewer than 512 cells take exact cell-by-cell BFS as the fallback.

Survivors of a true split only get block-level re-pointing. The cost of page repartitioning and block-graph traversal grows with the affected pages, blocks and adjacencies, decoupled from the number of A cells in the whole group. In the same bench, closing a 200³ doorway drops from hundreds of milliseconds of whole-group relabelling to 1.76 ms; in the official placement full run, doorway close p50 is 2.85 ms and the 10-repeat stress p50 is 1.35 ms.

### 3.5 A+: in-page incremental block updates and merges

New A cells go through the following path:

- Within the page, an incremental union-find finds the merge and extension relationships between new cells and existing ownership blocks; only affected blocks and absorbed blocks are updated, with no whole-page repartitioning;
- New blocks create a new group or join an adjacent old group via 6-adjacency; multiple adjacent groups are merged with union-find;
- A merge only concatenates the block lists of both sides and re-points the owners of the absorbed blocks; the cost is proportional to the number of absorbed blocks.

A mixed batch is split into two phases inside the same synchronous `apply`: first all A−, then all A+. The final partition equals the 6-connected components of the final A, and is cross-checked against the cell-by-cell BFS oracle.

Measured A+ path: whole-wall restore of 39,204 cells p50 30.2 ms; doorway-open merge of two giant groups p50 0.108 ms; single-cell A+1 p50 0.011 ms. See §5.4 for the residual cost of A+.

### 3.6 B: lazy exactness

B cells are the boundary cells of a group, i.e. cells face-adjacent to some A cell in the group but not in the group themselves; they may be barriers or passable cells. A group is SEALED when all its B cells are barriers, and OPEN when any passable B cell exists. Neither A− nor A+ scans B or constructs the boundary.

- Every A cell records its contribution `c(p)` to the open boundary: open vacuum outside the domain, or a non-A PASSABLE neighbour cell.
- The group's `openValid` and `openFlag` cache gives SEALED/OPEN; when a relevant contribution changes, only the caches of affected groups are invalidated.
- `BatchResult.bDirtyGroups` returns the verdict caches invalidated or created in this batch.
- `isOpen(g)` recomputes on the first call after cache invalidation, then hits the cache; the engine's internal results are always exact.
- The full B is materialised on demand only in `boundaryOf(g)`, archiving or auditing.

Thus the edit and merge paths need not pay the boundary-scan cost for "whether the current group is sealed"; a query pays for one scan only on the first verdict after cache invalidation.

### 3.7 Single-writer worker and revision

Each region has its own engine, worker and bounded queue. The main thread collects coordinates, reads the world, classifies, compares with the StarMap and submits changes; A−, A+, the block graph, B cache invalidation and group updates are executed in the worker. On completion a new revision and epoch are published atomically; queries use the freshness gate to decide whether the answer corresponds to the latest state, returning PENDING if it has not caught up.

Different regions are independent StarMaps and can run in parallel; unused regions need not be loaded, and can be scanned from the world or restored from `.sbm` when needed.

## 4. Main sources of performance

1. **Only process changes that can affect the verdict**: events are aggregated first and then compared with the real world; same-class replacements finish immediately. Index, blocks and groups only update when a classification flips.
2. **Only check affected candidates**: a change only checks the six axial rays passing through the position, and when placing a barrier, skips directions that cannot produce new A cells.
3. **Star-closure check by extremum comparison**: every line stores the minimum and maximum barrier coordinates; in the typical case six comparisons determine star closure.
4. **Two-level ownership reduces write amplification**: a true split re-points ownership block owners instead of rewriting survivors cell by cell or rebuilding the member array; a merge concatenates block lists.
5. **Fast negation skips the exact path for single-cell non-splitting deletions**: in `shell200` ordered block-by-block wall building, 39,035/39,204 steps (99.57%) bypass page repartitioning and block-graph flood directly; in random order it is 34,234/39,204 (87.32%).
6. **A+ incremental block updates**: additions and merges touch only affected in-page blocks, without whole-page repartitioning.
7. **B decoupling and caching**: the edit path does not scan the boundary; queries hit the cache, and the full boundary is materialised only in diagnostics, archiving and auditing.
8. **Locality and page granularity**: 16³ pages concentrate accesses in a smaller range; indexed access to `AIndex` and block arrays reduces random hash lookups.
9. **Single writer, revision and deferred coalescing**: heavier computation leaves the main thread; under backlog, positions are retained and coalesced, with one final diff after recovery, so an old StarMap never participates in the decision.
10. **Small-group threshold and complex-page handling**: groups with fewer than 512 cells use cell-by-cell BFS directly; multiple in-page components and complex pages are unified as block-graph nodes, avoiding page-level nodes wrongly merging distant rooms.

## 5. Scale data and cost boundaries

### 5.1 Scale of the 200³ shell

The official placement uses a 208³ domain, 2,197 pages; A=7,762,392, 1 group. Key numbers for the final engine in the pure-Java probe:

| Operation | Result |
|---|---|
| Baseline rebuild `rebuildIndexFromMap` | p50 662.4 ms; total 1,388 ms, n=2 |
| Doorway close, 1-cell A− true split | Official 208³ placement p50 2.85 ms (n=9; 10-repeat stress p50 1.35 ms); old 1024³ placement `TwoLevelBench` 1.76 ms |
| Doorway open, 1-cell A+ merge | p50 0.108 ms |
| Whole partition wall block-by-block build, 39,204 steps | total 1,579 ms; p50 0.026 ms; fast-negation hits 39,035, 169 floods |
| Whole partition wall one-batch build | total 5,641 ms; p50 1,227 ms |
| Whole partition wall one-batch dismantle | total 448.3 ms; p50 68.4 ms |
| Whole-wall restore, A+39,204 merge | p50 30.2 ms |
| Single-pipe 3×3 cross-section whole-batch cut (stress ×40) | p50 0.116 ms; old 1024³ placement `TwoLevelBench` 0.591 ms |
| Interior single-cell A−1 / A+1 | p50 0.043 / 0.011 ms |

In the page-topology probe for the official 17 shapes, 208³ placement, the A set of the 200³ shell compresses to 2,197 page-level component nodes and 6,084 page-graph adjacency edges (deduplicated by page pair; the raw cross-page A–A adjacencies are 1,411,344 pairs). Absolute numbers for the official placement and the old 1024³/base0 placement cannot be subtracted item by item; they are listed here to illustrate compression and locality, not to mix different placements into the same measurement.

The baseline rebuild ranges from hundreds of milliseconds to about 1.4 seconds, varying with load, JIT and placement. In the old 1024³/base0 placement's `TwoLevelBench`, the heap usage after `System.gc()` following the 200³ shell baseline is about 161 MB; this is an order-of-magnitude reference, not a footprint measurement.

### 5.2 Small shapes, new shapes and R512

- Baseline rebuild p50: `shell64` 14.05 ms, `shell128` 120.4 ms.
- New-shape block-by-block build: `sphere200` 619.3 ms, `torus_200_r32` 136.8 ms, `sqring_200_r32` 86.9 ms.
- `grape_medium` neck block-by-block cut 12.37 ms.
- The R512 torus is available only in standalone: 1024³ domain, outer radius 512, centreline 495, cross-section 16, A=2,506,256. Open-world thin-shell baseline end-to-end 1,216 ms, solid-rock control 38,153 ms; cutting the two cross-sections engine 269.2 ms, restore 28.4 ms. Large cuts are heavy operations and must not be expected at the millisecond level of single-cell edits.

### 5.3 Whole-wall build: placement scanning is the main cost

A one-batch whole partition wall build includes registration, candidate collection and star-closure checks for 39,204 blocks. In the Path B breakdown from the same bench, of the 438.9 ms total time for a 200³ whole wall:

| Phase | Approx. ms |
|---|---:|
| Placement scan `scanNanos` | 328 |
| State mutation `mutateNanos` | 38 |
| Block-graph flood | 20.5 |
| Cross-page adjacency rebuild | 14.6 |
| Page repartitioning | 7.4 |

That is, the block-graph flood and repartitioning account for only about 40 ms; **placement scanning is the main cost of the whole-wall path**. It grows with the number of changes and is independent of the block-graph algorithm. During the final full run of the official placement, other benchmarks ran concurrently on the same machine, so whole-batch and whole-row numbers are high: `shell200` whole partition wall one-batch build is 1,227 ms p50; block-by-block wall build is 1.58 s.

### 5.4 A+ gains and residuals

A+ incremental block repair fixed the largest regression of the first Path B version: new A cells only merge or extend affected blocks through in-page DSU, avoiding whole-page repartitioning. After the fix:

- Single-cell A+1, whole-wall restore and doorway-open merges all land in the sub-millisecond to 30 ms range;
- Block-by-block wall dismantle `shell200` drops from about 4,970 ms in the first version to 526.6 ms, `shell128` from 2,473 ms to 32.3 ms, `shell64` from 471 ms to 6.63 ms;
- Random 64-block one-batch wall dismantle `shell200` drops from 5,591 ms to 126.5 ms; block-by-block shell build `shell64` drops from 1,689 ms to 135.8 ms.

The residual cost is real:

- `shell200` block-by-block wall dismantle 526.6 ms, p50 only 0.0079 ms; throughout, `splits=0`, `flood=0`, `merges=39,205`, with the total dominated by a long tail of a few A+ merges/block re-ownerships (slowest single step 124.4 ms; the 10 slowest steps total 153.4 ms, 29%); about 4.7× compared with the first-round implementation.
- `shell128` single-cell A+1 is 0.43 ms and shadow refill 1.37 ms, about 11× and 4.7× the first-round implementation respectively; the absolute values are in the sub-millisecond to millisecond range, but remain residuals.
- `shell128` block-by-block shell build is 2,324 ms, about 1.57×; `shell200` block-by-block wall dismantle total time is the most obvious regression item among the same batch of steps.
- Whole-row, random-batch and whole-batch A− paths are high this round: `shell200` whole-row build 7,692 ms, random 64-block one-batch build 18,707 ms, possibly including concurrent interference on the same machine, and need re-measurement in a quiet environment. Random-order block-by-block wall building has a higher miss rate: `shell200` random block-by-block build 4,382 ms, with 4,970 fast-negation misses.
- Each fast-negation miss costs about 1 ms: first page repartitioning, then block-graph flood. The true-splitting blocks at the end of block-by-block wall building are the main source of `max`.
- Every non-empty page carries an extra layer of block structure, so small-shape baselines have a fixed overhead; `shell64` baseline has been observed to increase by a few milliseconds.

These trade-offs point to the same principle: A+ incremental block updates make merges and restores cheap; A− block-graph flooding reduces true splits from whole-group rewriting to block-level re-pointing; fast negation lets most steps of block-by-block construction bypass the flood; all three rest on the locality of 16³ pages and ownership blocks.

### 5.5 Boundaries and remaining costs

- **Fast negation only saves single-cell non-splitting A−.** Multi-cell batches, true splits, narrow doorways or narrow necks miss; it does not reduce placement scanning, nor does it make true splits themselves cheaper. With `round2_new_fn_off`, where fast negation is disabled, measured `shell200` block-by-block wall building is 23,190.9 ms (about 23.2 s, p50 0.540 ms), 7.7× slower than even the old engine's 3.0 s.
- **Block-graph flood grows with the number of affected blocks.** The more fragmented the pages and the more cross-page contacts, the closer the block count is to the cell count, and the smaller the block-graph advantage. Small groups under 512 cells use cell-by-cell BFS; 1×1 thin-pipe arrays, thin-walled micro-rooms and dispersed multi-hole layouts are stress boundaries.
- **Placement scanning is the lower bound for batch processing**: registration and checking are performed one by one per change. It mainly determines the cost of whole walls, whole rows and large batch edits.
- **Cold start**: the first load of a region requires a full world scan and loading chunks on the main thread; `.sbm` warm-load and lazy loading can mitigate this, but initial construction still has a cost.
- **Memory**: the A set is resident in memory, and block structures and page topology add overhead. The theoretical ceiling for 1024³ of dense pages is about 9 GiB; actual capacity depends on the heap and the shape.
- **Single writer**: serial per region; multiple regions can run in parallel, but batches do not execute in parallel within one region.
- **Uncovered and unmeasured**: `shell200` block-by-block shell dismantle, long thin 1-cell channels, dispersed multi-hole layouts and whole-wall true-split memory under a 2 GB heap have no formal measurements yet; R512 runs only in standalone; the final matrix for Paper live high-load stress tests is still being completed, and [stress-live/REPORT.md](../benchmark-suite/results/v1.1/stress-live/REPORT.md) is authoritative.
- **Methodology**: the probe runs on a shared machine; see the reports for sample counts and load. `verify`, the oracle and `boundaryOf` are diagnostics, not production paths. Paper live runs include building, events, scheduling and waiting, and cannot be directly subtracted from or divided by a single in-engine call.

## 6. Further reading

- [GUIDE.md](../GUIDE.en.md): usage instructions for players, server owners and developers.
- [docs/12-round2-algorithms.md](12-round2-algorithms.en.md): Path B, fast negation, A+ incremental block updates and the A/B methodology.
- [docs/10-v1.1-architecture.md](10-v1.1-architecture.en.md) and [ADR-010](adr/ADR-010-tree-free-flood-v1.1.en.md): the 1.1 architecture and decisions.
- [ROUND2_PERF_SUMMARY.md](../benchmark-suite/results/v1.1/ROUND2_PERF_SUMMARY.en.md): quick reference for final engine performance.
- [ROUND2_BENCH.md](../benchmark-suite/results/v1.1/ROUND2_BENCH.en.md): full benchmarks, A/B, per-block percentiles and limitations.
- [DEGRADATION.md](../benchmark-suite/results/v1.1/DEGRADATION.en.md): advantage boundaries and residual costs.
- [IMPLEMENTATION.md](../IMPLEMENTATION.en.md): implementation structure and performance engineering record.
- [MAINTAINING.md](../MAINTAINING.en.md): invariants, module map and release process.
- [SealEngine.java](../starbeam-engine/src/main/java/dev/starbeam/engine/SealEngine.java) and [PageBlocks.java](../starbeam-engine/src/main/java/dev/starbeam/engine/PageBlocks.java): block-graph flood, fast negation and the in-page block structure.
