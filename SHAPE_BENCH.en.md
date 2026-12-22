[简体中文](SHAPE_BENCH.md) | **English**

# Multi-Shape / Block-by-Block Building Performance Probe Report (1.0 historical)

> **Status: a historical report from the 1.0 tree-implementation era (2026-12-19/20); the A-tree/root/reconnect/fast-path narrative in this document has been superseded by the 1.1 tree-free page topology and flood ([ADR-010](docs/adr/ADR-010-tree-free-flood-v1.1.en.md), [docs/10](docs/10-v1.1-architecture.en.md)).**  
> The numbers in this document and in `benchmarks/shape-bench.*` are the **1.0 baseline**, not 1.1 results. For 1.1 geometry statistics see [PAGE_TOPOLOGY.md](benchmark-suite/results/v1.1/PAGE_TOPOLOGY.en.md); **for the final 1.1 measurements see [PERF.md](benchmark-suite/results/v1.1/PERF.en.md)** (2026-12-21; pure Java engine probe, `perf.csv` 889 rows, 0 failures; `benchmark-suite/` is now committed in this repository). `ShapeBench` can still be re-run with 1.1 code (19 shapes + group merge; output/verification logic unchanged).

Tool: `dev.starbeam.engine.bench.ShapeBench` (source [ShapeBench.java](starbeam-engine/src/main/java/dev/starbeam/engine/bench/ShapeBench.java))  
Raw data: [benchmarks/shape-bench.txt](benchmarks/shape-bench.txt) (per-stage/slowest operations), [benchmarks/shape-bench.csv](benchmarks/shape-bench.csv) (machine-readable)  
Environment: i5-1340P (12C/16T), Java 21, separate JVM `-Xmx3G`; single run, the first round includes JIT; `verify=OK` means `verify()` agrees with the independent BFS partition oracle.

## 1. Model and the Real Building Process

Each shape is defined by a set of **air cells**; the barrier = all non-air 6-neighbours of the air cells (a complete shell 1 block thick). The engine starts from an empty map and places these barrier blocks one cell at a time, without injecting A/groups into the engine; A, groups and SEALED/OPEN are all computed by `SealEngine.applyChanges`.

- **build**: place all barriers one cell at a time in `y → z → x` order from bottom to top (the order a real player builds walls/caps a roof). As the roof closes, A appears column by column, with groups created and merged.
- **truncate**: remove the top 25% of barriers in build order (the cap) one cell at a time in reverse (open/shave the top).
- **repair**: put the removed cap back one cell at a time.
- **delete**: remove all barriers one cell at a time in reverse (demolish the whole building).
- **merge**: a separate scenario `merge_two_chambers`: two rooms + a connecting corridor, with a 3×3 barrier plug in the middle; after building there are 2 groups, then the plug is removed one cell at a time → a doorway A bridge forms and the groups merge.
- Run `verify()` at the end of each stage; build/truncate/repair are additionally cross-checked against an independent BFS partition oracle; delete checks `A=0, groups=0`.
- **19 shapes + 1 group-merge scenario** in total; air volume 240 – 49,092 cells, barriers 590 – 7,494 blocks; about 9.8 ten-thousand cell-by-cell edits in total (build+truncate+repair+delete).

Coverage: cuboid, cube (regular polyhedron), sphere, ellipsoid, egg, island, snake, tree, dumbbell, flower, radial, pipe mesh, serpentine pipe, sphere+cuboid+pipe combo, regular tetrahedron, regular octahedron, regular dodecahedron, regular icosahedron, dodecahedron/icosahedron+pipe combo; plus the group-merge scenario. Shapes not listed here can be added directly through the same `air set → barrier boundary` generator.

## 2. Summary Table of Results (ms; p50/p95 are per-edit times, total is the stage total)

| Shape | air / barrier | build total (p50/p95/max) | truncate total (p50/p95) | repair total | delete total (p50/p95) | final A / groups / peak groups |
|---|---|---|---|---|---|---|
| cuboid (rectangular box) | 43065 / 7494 | 140.3 (0.012/0.037/10.3) | 205.4 (0.087/0.223) | 58.9 | 669.9 (0.089/0.107) | 43065 / 1 / 1 |
| poly_cube (cube) | 19683 / 4374 | 54.3 (0.010/0.024/1.07) | 92.1 (0.081/0.099) | 20.4 | 914.4 (0.223/0.367) | 19683 / 1 / 1 |
| sphere | 44473 / 5186 | 385.2 (0.042/0.179/4.01) | 434.9 (0.321/0.509) | 158.4 | 1394.7 (0.257/0.405) | 44473 / 1 / 49 |
| ellipsoid | 29513 / 4334 | 239.9 (0.038/0.126/1.12) | 299.2 (0.270/0.377) | 80.3 | 1198.9 (0.260/0.428) | 29513 / 1 / 42 |
| egg | 36801 / 4646 | 220.5 (0.037/0.107/0.89) | 309.1 (0.263/0.354) | 95.5 | 1321.0 (0.270/0.414) | 36801 / 1 / 49 |
| island | 49092 / 7168 | 311.3 (0.037/0.072/0.48) | 470.0 (0.242/0.357) | 125.8 | 1839.8 (0.249/0.361) | 49092 / 1 / 50 |
| snake | 10723 / 6155 | 268.1 (0.040/0.064/0.96) | 540.2 (0.322/0.478) | 64.7 | 1959.0 (0.299/0.493) | 10723 / 1 / 25 |
| tree | 2856 / 2524 | 145.9 (0.051/0.086/3.43) | 185.8 (0.282/0.471) | 26.1 | 778.5 (0.284/0.483) | 2856 / 1 / 8 |
| dumbbell | 19487 / 4214 | 257.8 (0.045/0.120/3.12) | 325.0 (0.300/0.407) | 89.6 | 1180.9 (0.275/0.396) | 19487 / 1 / 64 |
| flower | 17792 / 5998 | 234.2 (0.033/0.065/0.84) | 437.8 (0.279/0.413) | 72.6 | 1573.3 (0.250/0.387) | 17792 / 1 / 110 |
| radial | 9869 / 5970 | 224.5 (0.036/0.054/1.33) | 431.6 (0.286/0.390) | 61.7 | 1874.8 (0.295/0.464) | 9869 / 1 / 59 |
| pipe_mesh (pipe mesh) | 7012 / 5704 | 219.0 (0.035/0.058/0.73) | 421.7 (0.278/0.424) | 57.4 | 1660.4 (0.276/0.411) | 7536 / 21 / 66 |
| pipe_serpentine (serpentine pipe) | 240 / 590 | 22.1 (0.037/0.054/0.18) | 43.9 (0.304/0.390) | 5.5 | 201.5 (0.322/0.500) | 240 / 5 / 20 |
| combo_sphere_box_pipe | 22613 / 5686 | 227.1 (0.038/0.060/0.44) | 341.5 (0.221/0.333) | 82.5 | 1505.8 (0.243/0.396) | 22613 / 1 / 37 |
| poly_tetrahedron (regular tetrahedron) | 19069 / 3526 | 147.0 (0.034/0.071/2.07) | 239.9 (0.257/0.365) | 52.3 | 928.8 (0.243/0.433) | 19069 / 1 / 3 |
| poly_octahedron (regular octahedron) | 12291 / 2118 | 107.2 (0.048/0.070/2.43) | 139.9 (0.259/0.360) | 35.1 | 590.7 (0.256/0.442) | 12291 / 1 / 20 |
| poly_dodecahedron (regular dodecahedron) | 8319 / 2110 | 84.4 (0.037/0.063/0.23) | 127.1 (0.221/0.304) | 27.2 | 523.2 (0.233/0.384) | 8319 / 1 / 2 |
| poly_icosahedron (regular icosahedron) | 5959 / 1446 | 54.3 (0.033/0.059/0.40) | 109.6 (0.285/0.452) | 20.4 | 391.0 (0.252/0.411) | 5959 / 1 / 8 |
| poly_combo_dodeca_icosa | 10863 / 3304 | 120.9 (0.033/0.056/0.63) | 210.3 (0.245/0.346) | 43.7 | 878.3 (0.256/0.383) | 10863 / 1 / 10 |
| merge_two_chambers (build → open hole and merge groups) | 13181 / 4487 | 201.8 (0.040/0.070/1.00) | — | — | open hole 9 cells: 0.61 ms, p50 0.016, max 0.45; groups 2→1, A 13172→13181 | 13181 / 1 |

**All 19 shapes + merge scenario: `verify=OK`, `fallback=0`, consistent with the independent oracle; the whole run took 41.5 s (about 9.8 ten-thousand cell-by-cell edits, including per-stage verification).** Full per-stage data for the whole table is in the raw CSV/TXT.

## 3. Performance Issues Found and Fixed in This Probe Round (ordered by impact)

### 3.1 Block-by-block building: placing barriers in open air generates very long candidate rays

In the initial version, build p50 was 0.25–0.36 ms/block and the whole run took 152 s; when placing a barrier in open space, `collectCandidates` followed 6 rays and added every reachable cell (often out to the 1024 boundary, about 3,000 cells per call) to the candidates, then ran `isStarClosed` on each — the vast majority of cells cannot become A (the same direction is still open to the boundary).
**Fix**: when placing a barrier (old/new target is BARRIER), first confirm that a barrier exists in that direction before reaching the domain boundary, and only then collect candidates along the ray; removing a barrier keeps the full ray (A may be lost). This scans only the direction for the check, then collects when a barrier exists.
**Effect**: build p50 drops from 0.25–0.36 ms to **0.010–0.051 ms/block**; build total time drops 4–15× (e.g. sphere 1719→105 ms, tree 674→129 ms, merge rooms 1150→170 ms); repair speeds up in step. This is the main source of the whole-round 152 s→41.5 s improvement.

### 3.2 Curved/irregular shapes: large low-density pages + in-page local disconnection make the fast path fall back entirely

In the initial version's truncate/delete for sphere/egg/ellipsoid/island/tetra, the fast-repair `fast-reconnect` attempted repeatedly, failed, and rebuilt the whole domain (e.g. island truncate 15.9 s, egg 9.2 s, sphere 7.7 s; single max 195 ms).
Two root causes:
1. Curved-surface boundary pages have few A cells (below the dense-page threshold of 24), so `AIndex` remains a sparse page, while the fast path only handles dense pages;
2. After opening the top or punching a hole, the A in one 16³ page may be split by D columns into multiple **in-page local connected components**, whereas the old page-level DFS assumed each page had only 1 local block.
**Fix**:
- `AIndex.forceDense(page)`: promote sparse pages on demand when fast repair needs them (only touched pages; still preserves the "no pre-allocation for sparse islands" principle);
- Add **local-connected-component-level parallel orientation**: first label local blocks per page in parallel → find cross-page edges only on page boundary faces and build a spanning tree of the "local block graph" (recording real entry/parent edges) → run DFS orientation on each local block in parallel and count open; no longer assume the whole page is connected within each local block;
- **Hybrid strategy**: first run a "single-pass page-level" fast algorithm (solid/shell pages are usually locally connected); upgrade to the component-level algorithm only when a locally disconnected page appears (no more whole-domain rebuild).
**Effect**: for the 5 curved shapes above, truncate/delete all have `fallback=0` and verify/oracle OK; truncate drops from seconds to 0.13–0.45 s.

### 3.3 Scope of the fast path: repairing a medium-sized group should not take an O(|G|) full-page rebuild

The old threshold triggered fast reconnect when `gSize≥2048` and D≥24 or the root was deleted (the right choice for the 7.7M 200³ shell); but for medium shapes of 2 thousand–5 ten-thousand A, when shaving the top or removing walls cell by cell, every barrier removal might take away the root or a shadow column of ≥24 cells, so every break rebuilt all group pages, even though the tree-cut path only needs to handle candidate subtrees.
**Fix**: raise the lower bound for triggering O(|G|) fast reconnect to **gSize ≥ 100,000**; medium sizes go through tree cut / contact closure / anchor repair (local candidates).
**Effect** (truncate / delete total time):
- cuboid: 1.23 / 3.67 s → **0.21 / 0.67 s**
- sphere: 4.6 / 6.4 s (after component level) → **0.43 / 1.39 s**
- egg: 4.1 / 5.1 s → **0.31 / 1.32 s**
- island: 7.6 / 8.0 s → **0.47 / 1.84 s**
- tetra: 1.14 / 2.05 s → **0.24 / 0.93 s**
- 200³ (7.7M) still goes through fast reconnect: **first round ~377 ms / warm ~158 ms** (see §3.4).

### 3.4 200³ solid shell: the component-level algorithm adds about 2× traversal → hybrid page-level/component-level recovery

The component-level algorithm did two full-cell scans ("labelling + orientation") per solid page, and a 200³ shell face break regressed from 350/160 ms to 700/228 ms. After adding the single-pass page-level fast path as the first choice (solid pages are locally connected): baseline **821 ms**, face break **377 ms first round / 158 ms warm**, center/corner single-cell edit **0.25–0.49 ms**, heap **232 MB**; large curved groups still fall back to the component level.

### 3.5 Other observations

- Peak active group counts are high: flower **110**, pipe_mesh/dumbbell 64–66, radial 59, island 50, egg/sphere 49. This shows that capping cell by cell first creates many column/small-block groups, which contact closure then merges step by step; all stages remain sub-ms (p50), `verify` and the oracle pass throughout, and the contact scan/attach/reroot paths withstood the high-frequency create-group/merge-group pressure.
- Removal (break) is usually more expensive than placement: removal triggers shadow-column A removal, tree cut/reconnect and open-cache invalidation; p50 **0.08–0.32 ms**, p95 about 0.1–0.55 ms, with a very few `max` values of 1–10 ms (e.g. cuboid first stage 10.3 ms cold JIT, radial delete 5.2 ms, tetra delete 7.5 ms). `delete` total time is linear in barrier count, about 0.1–0.3 ms/block.
- `pipe_mesh` / `pipe_serpentine` end with A slightly larger than the defined air and group counts of 21 / 5: the barrier boundary naturally encloses a few small air pockets between pipes (the engine decides from the real map), and `verify` agrees with the oracle — not a misjudgement.
- `merge_two_chambers`: after building there are 2 groups (A=13172); the 3×3 plug is removed one cell at a time, the A bridge starts to appear after the first cell is removed, and after all 9 cells are removed A=13181 and groups 2→1, taking 0.61 ms (max 0.45 ms/cell).
- There is **not a single fallback to whole-domain rebuild** in the whole run; no tree/index inconsistency; after build/truncate/repair every shape agrees with the independent BFS oracle.

## 4. Conclusions

- This round fixed the two main new hotspots exposed by "real cell-by-cell building" (open-ray candidates, curved/irregular fast-path fallbacks) together with the applicability threshold; all 19 shape types + the group-merge scenario have sub-ms typical edits, and the whole run completes about 9.8 ten-thousand verified cell-by-cell operations in 41.5 s.
- Complex shapes (curved, multi-cavity, very thin pipes, multi-branch, regular polyhedra) no longer show second-scale single operations; the slowest single operation is about 10 ms (cold first stage), warm typical p95 ≤0.55 ms; 200³ large-shell/HΩ scale still retains sub-second processing capability (warm 0.16 s) via R0 + page parallelism.
- Compared with the previous version: the multi-shape whole round 152 s → **41.5 s**; curved-shape truncate/delete drops from 7–16 s to **0.1–1.8 s**; cell-by-cell build p50 drops from 0.25–0.36 ms to **0.01–0.05 ms**.
