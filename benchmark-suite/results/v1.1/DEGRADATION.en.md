[简体中文](DEGRADATION.md) | **English**

# When the savings do not apply: Starbeam 1.1 advantage boundaries and degradation scenarios (Round 2)

> 1.1 is fast in the tests not because it "computes less" every time, but because it first tries the cheap way: **if the edit did not separate the group, it tries to prove locally that "it is still connected" and then stops; only when it cannot prove that does it walk the whole group.**  
> This document analyses when this approach degrades to the same order of magnitude as the original cell-by-cell flood, or even becomes slower; and explains which costs Round 2 (Path B two-level ownership + fast negation) reduced and which it did not.  
> Here "original flood" means: building no in-page relations, starting directly from a seed and checking the six neighbouring cells cell by cell until the required range is walked. It is an exact algorithm; 1.1 is also an exact algorithm. The difference is **how much work is done each time**.
>
> Companion: [SCENARIOS.md](SCENARIOS.en.md) (shapes, actions and affected ranges), [ROUND2_BENCH.md](ROUND2_BENCH.en.md) (all Round 2 numbers and A/B), [PERF.md](PERF.en.md) (Round 1 200³ / shell detailed measurements), [12-round2-algorithms.md](../../../docs/12-round2-algorithms.en.md) (Path A/B, fast negation and dynamic policy), `round2_percentiles.csv` / `round2_steps.csv` (baseline), `round2_new_*` (final engine), code: `../../../starbeam-twolevel/starbeam-engine/src/main/java/dev/starbeam/engine/SealEngine.java` (same path after the final merge into `starbeam/`).
>
> **Two-round conventions**: Round 1 numbers come from 1.1-final (the old `V11Bench` placement: `shell200` 1024³/base0); Round 2 Path B absolute values come from `TwoLevelBench` (same old placement) and `Round2Bench` (official placement: `shell200` 208³/base2). Placements and page alignment differ, so across tables compare only magnitudes and relative relationships; only **same-table, same-round** comparisons are reliable.

## Conclusions first

The savings of 1.1 (final = Path B + fast negation) still depend on three things:

- **Air within a page is best connected as a single block**, and as full as possible: then walking a whole page only needs "one record for the block", without checking six neighbours cell by cell;
- **The remaining air around the edited air cell is best proven connected before exploring the whole group**: then the work can stop at the "doorway" without walking the whole group;
- **Page/block records are best ready-made and clean**: building pages/blocks itself has a fixed cost; if many pages must be rebuilt each time, the neighbour checks saved may not pay for building the tables.

After Round 2, **Path B has removed the largest degradation item, "a true split rewrites the whole group cell by cell"**: a true split now only changes **block ownership** and no longer rewrites every surviving cell. The expensive items that remain are:

- **Placement scan / edit registration** (classifying 39,204 block-placement actions one by one as A−) — Path B did not change it, and it is still the bulk of whole-wall construction (Path B measurement: of the 439 ms for a whole wall, about 328 ms is `scanNanos`);
- **Whole-group block-graph traversal + repartitioning of affected pages + adjacency rebuild** (a true split still walks the graph of surviving blocks, but the unit changes from "cells" to "blocks/pages");
- **Fixed cost of complex pages / small groups / sparse shapes** (very fragmented pages with many small blocks per page; below TINY=512 it walks cell by cell; long thin corridors are not measured);
- **A+ adding A cells to existing large pages (the main regression of the initial Path B build; the final fixed build has recovered most of it)**: in the initial build, `reblockPages` recomputed the whole page for "pages that gained A" and rewrote the cell index of every block on that page (about 0.1–0.3 ms/page). Same-round comparison under official placement (initial build): single-cell A+1 `shell200` 0.0087→**0.168 ms** (16×), shadow repair 0.125→1.87 ms, block-by-block wall teardown `shell200` 111→**4,970 ms** (45×), `shell128` 29→2,473 (84×), random-batch teardown `shell200` 157→5,591 (36×), block-by-block shell build `shell64` 379→1,689. **The final A+ incremental block fix** (`SealEngine` `31E58568…D206`) in the **old 1024³/base0 placement** `TwoLevelBench` same-bench comparison (`PATHB_REPORT_A_PLUS.md`): block-by-block wall teardown `shell200` **177.9–209 ms** (pure 1.1 129.4; about 1.4–1.6×), `shell128` 46.8 (pure 46.4), `shell64` 14.9–28.3 (pure 16.1); random-batch teardown `shell200` 85.5 (pure 184.3); single-cell A+1 0.005–0.08 ms; block-by-block shell build shell64 405.5 (pure 379) / teardown 1,464 (A− dominated). **In the final full run under official 208³ placement** (`round2_new_percentiles.csv`), block-by-block wall teardown `shell200` is still **526.6 ms** (old 111.3; about 4.7×), single-cell A+1 p50 **0.0106 ms**, `shell_perblock_build/shell64` 135.8 ms, `shell_perblock_destroy/shell64` 748.4 ms. **Still remaining**: shadow repair 0.25–1.67 ms (pure 0.29/0.19/0.93, still a gap, noisy); block-by-block wall teardown shell64/200 about 1–1.6× pure 1.1; random-batch teardown shell64 about 2×. The initial 45–84× regressions are gone; full comparison see §2.9 and `ROUND2_BENCH.md` §9.5.
- **Cases not covered by fast negation**: multi-cell A−, true splits, A+; these still take the exact path (only the "rewrite" of a true split became cheaper).

The two most typical failure cases (still valid after Round 2, only the degree changed):

- **Actually separating the group**: it still has to walk the graph of surviving blocks + repartition + relabel block ownership; the work is still proportional to the "remaining pages/blocks", but **no longer cell by cell**. In the old 1024³ placement `TwoLevelBench`, `shell200` door close dropped from 216–264 ms in Round 1 to **1.76 ms**; the final full run under official 208³ has p50 **2.85 ms** (n=9; repeated stress 10 runs p50 1.35 ms). Whole-wall construction is still about 439 ms (old placement; mainly the placement scan).
- **Air within a page is very fragmented, very sparse, or not a single block at all**: the fixed per-page table/block construction cost and the cell-by-cell fallback cost can outweigh the benefit of "one record for the whole page"; in this case 1.1 may be slower than the original cell-by-cell flood.

---

## 1. True splits: from "rewriting the whole group cell by cell" to "block-graph re-ownership"

### 1.1 Round 1 (1.1-final) numbers (old placement, kept as history)

| Action | Cells changed | Air actually walked | Time (single run) | Notes |
|---|---|---:|---:|---|
| Plug a 1-cell doorway in the exact centre of the whole partition wall | Put back only 1 block | 7,723,188 (100% of surviving air) | **216–264 ms** (median 240 ms) | Only 1 cell changed, yet the whole room must be walked; cold records rebuild 2,197 pages, warm records rebuild 1 page |
| Build a whole 198×198 partition wall | Place 39,204 blocks | 7,723,188 (100%) | **596–827 ms** (median 712 ms) | About 0.4–0.56 s is registration/classification of the 39,204 edits; the rest is walking the whole group and rewriting ownership |
| Full rebuild at the same time as above | — | 7,762,392 cells | 460 ms (diagnostic) | Wall construction 712 ms is the same order of magnitude as a full rebuild |

The core problem in Round 1: **every surviving air cell had to have its group rewritten**, and member arrays/lists had to be rebuilt; even separating a 1-cell room still forced a rewrite of the main group's 7.76 million cells. The original cell-by-cell flood also has to walk the whole group for exact partitioning, so at that time a "true split" was the same order of magnitude as the original.

### 1.2 Round 2 (Path B + fast negation) numbers (`TwoLevelBench`, old 1024³/base0 placement)

The three columns use the same bench and the same JVM flags: pure 1.1 HEAD (`9a1346b`, same bench; the historical PERF is listed separately), engine-opt flat + fast negation (the alternative), and **Path B + fast negation (final)**. Raw files: `bench-round2/pathb/`.

| Scenario | Pure 1.1 same bench (historical PERF) | flat + fast negation | **Path B + fast negation** | Key cost breakdown (final) |
|---|---:|---:|---:|---|
| `shell200` whole-wall true split (39,204 cells in one batch, including placement scan) | 1,506.4 (596–827) | 757.4 | **438.9** | `scanMs`≈328, `mutateMs`≈38; page repartitioning 169 pages / 588,060 cells / 1,183 block relabels (reblock≈7.4, adj≈14.6, flood≈20.5) |
| `shell200` whole-wall restore (2 groups merge) | 192.7 (68–104) | 141.0 | **30.7** | 169 pages / 627,264 cells repartitioned, 1,184 block relabels; no flood |
| `shell200` door close (1 cell A−, true split) | 690.2 (216–264) | 59.5 | **1.76** | 1 page / 3,840 cells repartitioned, 1,183 block relabels, flood≈1.35; fast=0 miss=1 |
| `shell200` door open (1 cell A+, merge) | 130.4 (34–60) | 52.0 | **0.100** | 1 page / 3,841 cells repartitioned, 1,184 block relabels; no flood |
| `shell128` door close / open | 183.1 / 29.4 | 12.38 / 8.61 | **0.607 / 0.084** | 1 page / 3,840 cells; 405–406 block relabels |
| `shell64` door close / open | 21.1 / 4.17 | 3.58 / 1.023 | **0.310 / 0.107** | 1 page / 3,840 cells; 75 block relabels |
| `manifold` single-pipe 3×3 cross-section cut (9 cells; Round 1 23–31 ms) | 41.57 | 17.88 | **0.591** | 85,959 cells flood, 64 pages; 1 page / 1,206 cells repartitioned, 1 block relabel; flood≈0.34 |
| `pipegrid` single-pipe 3×3 cross-section cut (9 cells; Round 1 1.30 ms) | 0.931 | 0.335 | **0.117** | 549 cells flood, 4 pages; 1 page / 1,206 cells repartitioned, 1 block relabel |

**How to read this:**

- A true split such as a door close or a single-pipe cut — "separating only a very small piece" — now needs only to repartition **the affected page** (about 3,840 cells) + relabel the owner of about 1,183 blocks + walk the block graph (flood≈1.35 ms). **No more cell-by-cell rewrite of 7.72 million cells**, so it drops from 690 ms on the same bench (historical 216–264 ms) to **1.76 ms**.
- **Whole-wall construction is still about 439 ms**: of which about **328 ms is the placement scan** — 39,204 block-placement actions registered/classified as A− one by one, which is not in the flood/Path B; the true split itself has a flood of only about 20 ms, repartitioning about 7 ms, adjacency about 15 ms. **This is currently the item most worth optimizing further** (doing star-closure/ray checks one by one for the 39,204 edits).
- **Large-group merges (A+) also became cheaper**: door open 0.100 ms (two groups of 3.8 million cells each; flat 52.0 ms, pure 1.1 130.4 ms), whole-wall restore 30.7 ms (including repartitioning 169 pages / 627k cells; flat 141.0 ms, pure 1.1 192.7 ms).
- **The cost of Path B**: the 9 fast-negation misses in block-by-block wall work cost about 1 ms each (repartition first, then block-graph flood); the 48³ block-by-block wall takes 20–32 ms, slower than flat's 10.6–15.3 ms (on the hit path both are similar); `shell64` baseline +2.7 ms, `manifold` baseline +4.6 ms (one extra partition per non-empty page). The prototype round's "A+ small-restore regression" did not reproduce on the old placement `TwoLevelBench` (2.56 vs 2.53 ms), but in the full official-placement run **A+ adding A cells to existing large pages was generally slower in the initial build**; the final A+ incremental block fix (`31E58568…`) brought block-by-block wall teardown / random-batch teardown / single-cell A+1 back to the same order of magnitude (see §2.9) — `TwoLevelBench` did not initially measure single-cell A+1 or block-by-block wall teardown, so it did not expose this at the time.
- **Full numbers under official placement (208³/base2)** see [ROUND2_BENCH.md](ROUND2_BENCH.en.md) §9 and `round2_new_percentiles.csv`; the table above uses the old placement: magnitudes agree, but items cannot be subtracted one by one.

### 1.3 It is still "truly separated" — why is it no longer the same order of magnitude as the original?

The original cell-by-cell flood must visit **every cell** of the surviving air and write the result; Path B's block graph visits only **blocks** (one block per in-page component; `shell200` has about 2,197 blocks = 2,197 non-empty pages), then repartitions the affected pages. The more each page is a single block, the more cells a block represents, and the more is saved. Conversely, **the more fragmented the page (pipe grids, thin walls, multi-room mezzanines), the closer the block count is to the cell count, and the smaller this advantage** (see §2.1).

---

## 2. Which cases still degrade, or even run slower than the original cell-by-cell flood?

### 2.1 Air within a page is fragmented: many small blocks per page, even reaching "complex pages"

**Round 1 (1.1-final) rules**: if the air in a page is **1 block** → record the whole page at once, fastest (99.97% of pages in the 17 benchmark shapes are of this kind); **2–8 blocks** → build relations block by block; **9 blocks or more** → treated as a "complex page", the page topology creates no graph nodes and the flood goes cell by cell when it reaches it; small groups (<512 cells) fall back directly to a cell-by-cell BFS.

**What changed in Round 2 (Path B)**: the A set of every non-empty page is **always** divided into ownership blocks by 6-connected in-page components (`PageBlocks`), and **the local blocks of complex pages are also ordinary nodes in the block graph**; they no longer take the "cell-by-cell leaf" path. `PageTopology` becomes an inert archive/diagnostic view (the flood only warms it when very few pages are visited). Small groups (<512 cells) still take the exact cell-by-cell DFS (`floodTiny`).

The problem is that a 16×16×16 page is small, and real buildings easily have multiple air blocks in one page:

- 3×3 pipe grid: exactly 9 pipe segments per page, all complex pages;
- thin-wall 512 small rooms: 64 rooms per page, all complex;
- multi-room layouts, mezzanines, narrow corridors and hollowed-out structures easily give 2–8 blocks, or even 9 or more.

**Measurements**:

- Round 1 (1.1-final, official placement): pipe-grid cut 549 cells 1.30 ms; manifold plate single-pipe cut 85,959 cells **23.4 ms**; thin-wall rooms of 27 cells each go directly cell by cell.
- Round 2 same bench (old placement `TwoLevelBench`): manifold-plate single-pipe cut **0.591 ms** (flat + fast negation 17.88 ms; pure 1.1 41.57 ms), the block graph only expands 449 blocks; pipe grid **0.117 ms** (flat 0.335 ms; pure 1.1 0.931 ms).
- **But "fragmented pages" are still unfavourable**: the closer the block count `B` is to the cell count `A`, the larger the block graph itself and the fewer cells each block represents, so the smaller Path B's per-cell gain. `thinwall` (27 cells per room) still takes the tiny cell-by-cell path; `manifold` whole-face 144-pipe block-by-block cut (1,296 steps) and `thinwall`'s many small groups are still the most expensive items among synthetic shapes; for the final engine's full numbers see ROUND2_BENCH §5 and §9.

### 2.2 Air is very sparse but spans many pages: the fixed page/block construction cost lands on very little air

The fixed cost of building one page is allocating and filling a 4,096-cell label table + one scan; Path B must also maintain ownership blocks for every non-empty page. Even if the page has only a dozen or so air cells, this fixed work cannot be avoided.

Long, thin shapes are therefore especially penalised:

- A long corridor 1 cell wide and 1 cell high, 600–1,000 cells long: 600–1,000 air cells, spanning 38–63 16³ pages, each page holding only a dozen or so air cells;
- It exceeds the 512-cell "small group" threshold, so it takes the page/block machinery: dozens of pages × building a table of about 4,096 cells per page + scanning the cells, then the flood;
- The original cell-by-cell flood only needs to look at 600–1,000 cells × 6 neighbours (about 3,600–6,000 checks);
- The fixed work of building pages/blocks is easily dozens of times that.

**Still not specifically measured**: this is one of the shapes most worth adding under the current page granularity + 512 threshold. Similar cases include 1-cell-thick thin walls/plates, thin rails, diagonal corridors that occupy only a small corner of each page, and sparse air scattered outside. Round 2's grape shapes / square rings / round rings / spheres (SCENARIOS §1.2) cover part of the curved/ring cases, but "1-cell-wide long corridors" still need separate verification.

### 2.3 Small groups (<512 cells): take the cell-by-cell version from the start

`TINY_GROUP_CELLS=512` is unchanged: groups smaller than 512 cells take the exact cell-by-cell BFS (`fallbackFloods`), with no page/block acceleration and no extra table-building cost. In workloads with many small rooms (thin-wall arrays of 27 cells each), 1.1's page optimization barely participates; 1.1's performance is close to the original cell-by-cell (possibly slightly slower due to wrappers/hashing). During incremental shell teardown, `shell64` even showed 31,466 tiny fallbacks (see §2.5).

### 2.4 Complex/mixed batches and scattered edits

- **Mixed batches** (the same batch both places and breaks blocks): A− first, then A+; candidate registration for placements/removals is still done one by one. In large batches the registration cost exceeds the flood itself (§2.7). This round `archive_mixed` still passes (12 edits, 11→12 groups), but there is no mixed-batch measurement scaled up to the 39k level.
- **Multiple holes scattered but still connected**: if holes are opened at both ends of the room / in several corners at the same time, the seeds are scattered, and the block-graph flood only stops when the farthest seed is connected; the explored range may cover most of the group. Round 1's "breaking a whole 16×16 face together walks only 0.72% of the air" is the **concentrated** good case; this round's `batch_wall` uses the nearest 256 cells of the top skin (also concentrated), and **scattered multiple holes are still not separately measured**. By mechanism, it falls between "local early stop" and "walk the whole group".
- **Many unrelated small groups in one batch**: each group is processed separately, and the cost adds up with the number of groups; 5 of the 512 small rooms in one batch 0.181 ms (Round 1) / `thinwall` 5 rooms stress 100 runs p50 0.018 ms (Round 2 baseline); there is still no page-level "combined processing" benefit.

### 2.5 Page/block records are cold (just finished building, not torn down for a long time)

In-page topology is lazy; ownership blocks are maintained continuously once first built (Path B), but **cross-page adjacency and page topology are rebuilt lazily**. So:

- The first large split must rebuild the adjacency/partition of the affected pages in one go; `wall_split`'s `adjMs=14.56` and `reblockMs=7.36` are exactly this cold bill (Path B measurement);
- Afterwards the same action is somewhat cheaper on warm records; but `shell200`'s page count (2,197) means the fixed cost of each whole-wall true split does not disappear;
- If the first whole-wall teardown comes after incrementally building the room, the adjacency/partition bill must be paid in full at once; `archive_roomA` block-by-block build 2,393 steps 27.7 ms / reverse-order teardown 17.0 ms (Round 1 baseline) — incremental shell building itself is very cheap (`incr_perblock_build`: 0 floods); shell teardown is what is expensive (§2.6).

### 2.6 Random block-by-block shell teardown / incremental room teardown: the worst way to tear down

Round 2 incremental scenario measurements (official placement): starting from all empty, building `shell64` block by block in random order 23,064 steps: old baseline 0.55 s (0 floods) → initial Path B **2.00 s** (A+ page repartitioning, 3.6×); **random block-by-block shell teardown from a complete room, 23,064 steps: old 49.0 s → initial Path B 4.37 s** (p95 1.00 ms, max 6.3 ms; 21,525 floods; the block graph makes shadow/small-group splitting cheaper, 11× faster), 64-block batch teardown 1.26 s (old 2.79 s). `box32` block-by-block teardown 1.16 s→0.47 s vs batch teardown 96→94 ms. The reason is that each cell removed can open a shadow column and fragment A into several small groups — exactly the compound degradation of "in-page fragmentation + small groups + repeated table building"; the block graph can contain the split/flood cost, but block-by-block A+ still pays for page repartitioning. **Use batches to tear down a room**; block-by-block shell teardown (especially `shell200`) is still not recommended and is not in the formal runs.

### 2.7 The cost is not all in the flood: edit registration and classification (the current largest remaining item)

- In Path B's 439 ms for the `shell200` whole wall, **`scanMs`≈328 ms is the placement scan** (39,204 block edits classified as A−/registered one by one), while `mutateMs`≈38 ms is the engine changing state; flood≈20 ms, reblock≈7 ms, adj≈15 ms.
- In Round 1's 712 ms in `PERF.md`, about 0.4–0.56 s was also registration; after Path B in Round 2 pushed down the flood/rewrite, **registration became the more obvious bottleneck**.
- Pure "opening" batches that only tear down a wall are cheaper (`wall_restore` 30.7 ms, mostly repartitioning 169 pages/627k cells), because A+ needs no ray scan. Mixed batches still take the general candidate classification.
- If the comparison with the "original flood" counts only the flood, registration is left out here; if it compares the total time of one player action, it must be included.

### 2.8 Tiny edits that only need a glance at the neighbours: now fast negation's home turf, but not every small edit hits

- In Round 1, placing 1 cell inside `shell200` (A−1) took 0.120–0.324 ms (median 0.199 ms), 6–20× slower than the original flood with early stop (about 0.01–0.03 ms), because it had to build 1 page record.
- Under Round 2 fast negation, a single-cell non-split A−: `shell200` 0.014 ms, `shell64` 0.010 ms (`TwoLevelBench`), doing **only 27-neighbourhood bit operations + cell removal**, with no page construction/flood; it is already the same order of magnitude as, or faster than, the original flood with early stop. In the 48³ block-by-block wall's 2,116 steps, 99.57% hit.
- **Tiny edits that miss**: if that cell happens to be the "last block" (door-closing block, narrow neck, wall intersection), it takes the exact path: `shell200` door close is 1.76 ms on the old 1024³ placement `TwoLevelBench`, and p50 2.85 ms (n=9) in the final full run under official 208³ — much better than the old 240 ms, but still far more expensive than a pure neighbour check at 0.01 ms. **"Whether it is a true split" determines the cost, not "how many cells were changed".**
- Small A+ restores (e.g. a 1-cell merge) take block-list concatenation + one-page repartitioning, on the order of about 0.1 ms (`shell200` door open 0.100 ms); whole-wall restore on a large shape is 30.7 ms (mainly 169-page repartitioning), still more expensive than a single-cell A−. In the final clean A/B, the prototype round's A+ small-restore regression did not reproduce.

### 2.9 A+ adding A cells to existing large pages: the initial Path B regression and the incremental block fix (final)

`TwoLevelBench`'s A/B only measured A− (door close, whole wall, single-pipe cut) and merges such as "door open/whole-wall restore" that **touch only a small number of new A cells per batch**, so it did not expose the A+ page repartitioning cost. In the full initial-build 6B run under official placement (`round2_percentiles.csv` 18:42 → `round2_new_6b9f58f5_percentiles.csv` 19:07, same bench/machine), **every action that "adds A batch by batch to large pages that already contain A" became slower**:

| Action (official placement) | Old 1.1-final | Initial Path B | New/old (total time) | Notes |
|---|---:|---:|---:|---|
| Single-cell A+1 (remove 1 cell) `shell200` / `shell128` | 0.0087 / 0.0091 ms | **0.168 / 0.311 ms** | 16× / 22× | Repartitions a full page (about 3,840–4,096 A) every time |
| Restore shadow (A+198) `shell200` | 0.125 ms (total 0.40) | **1.87 ms** (total 5.82) | 14× | 198 new A cells fall on multiple pages; each page is repartitioned |
| Block-by-block wall teardown `shell200` / `shell128` / `shell64` | 111 / 29 / 25 ms | **4,970 / 2,473 / 471 ms** | 45× / 84× / 19× | Every A+1 step repartitions that page; p50 0.12–0.16 ms/step |
| Random 64-block batch teardown `shell200` / `shell128` | 157 / 28.6 ms | **5,591 / 1,707 ms** | 36× / 60× | 64 A+ per batch → 64 page repartitions (≈8–9 ms/batch) |
| Block-by-block shell build `shell64` / `shell128` | 379 / 1,478 ms | **1,689 / 13,036 ms** | 4.5× / 8.8× | The long tail (p95 0.497 / 0.968 ms) comes from repartitioning |
| Block-by-block shell teardown `shell64` | 1,446 ms | **2,944 ms** | 2.0× | A+ page repartitioning + shadow flood |
| Incremental block-by-block shell build `shell64` / 64-block batch build | 555 / 254 ms | **2,005 / 726 ms** | 3.6× / 2.9× | A appears gradually from all-empty; every addition repartitions |
| **Control: whole-batch wall teardown** `shell200` | 101 ms | **27 ms** | 3.7× faster | One merge; only a few of the 169 pages are repartitioned |
| **Control: door-open merge** `shell200` | 65 ms | **0.158 ms** | 400× faster | Adds only 1 cell + merges two giant groups |
| **Control: incremental block-by-block shell teardown** `shell64` | 49.0 s | **4.37 s** | 11× faster | The block graph makes shadow/small-group splits cheaper (the long tail is still high) |

**Mechanism**: to keep "each page's block partition == in-page 6-connected components", Path B's A+ calls `reblockPages` for every page that gains A: it re-runs 6-connectivity partitioning over all A in that page, rewrites the `AIndex` value of every cell in the page, and rebuilds `PageBlocks`. A page has at most 4,096 cells, so a single call is about 0.1–0.3 ms; the old engine's A+ only did "connected block of new cells + union-find joining adjacent old groups + small-into-large member table merge", so single-cell A+1 was only about 0.01 ms. The A+ fix direction (lead/twolevel-proto): **incremental block update** — merge/extend only the affected blocks without repartitioning the whole page; the goal is to bring block-by-block wall teardown and single-cell A+ back to the old speed. **This table is initial Path B data; the fixed-build results are in the next paragraph, and the final full official 208³ run is in `ROUND2_BENCH.md` §9.5.** If the fix is only partially successful, the remaining trade-off must be kept honestly.

**A+ fixed build (incremental blocks; final `SealEngine` `31E58568…D206`, `TwoLevelBench aplus`, old 1024³/base0 placement, `bench-round2/pathb/PATHB_REPORT_A_PLUS.md` + `pathb-aplus-{new,prefix,pure11}.txt`; same-bench evidence before the final full rerun under official placement):**

| Action (same bench) | Pure 1.1 (`pathb-aplus-pure11`) | Initial Path B (`pathb-aplus-prefix`) | **A+ fixed build (incremental blocks)** | How to read |
|---|---:|---:|---:|---|
| Block-by-block wall teardown `shell64` / `shell128` / `shell200` | 16.1 / 46.4 / 129.4 ms | 236 / 618–1,201 / 2,433–5,330 ms | **14.9–28.3 / 46.8 / 177.9–209 ms** | The initial 13–27× regressions are basically gone; `shell128` is on par, `shell64` is on par; `shell200` is still about **1.4–1.6×** pure 1.1 |
| Random 64-block batch teardown `shell64` / `shell128` / `shell200` | 9.3 / 52.1 / 184.3 ms | 55–93 / 686 / 1,794 ms | **19.5–23.2 / 32.1 / 85.5 ms** | `shell200`/`shell128` are faster than pure 1.1; `shell64` is about 2× slower |
| Single-cell A+1 `shell64` / `shell128` / `shell200` | 0.030 / 0.017 / 0.020 ms | 0.115 / 0.081 / 0.041 ms | **0.080 / 0.010 / 0.005 ms** | Back to, or even faster than, pure 1.1 (within noise) |
| Shadow repair `shell64` / `shell128` / `shell200` | 0.29 / 0.19 / 0.93 ms | 0.53 / 1.37 / 1.51 ms (same harness; official placement 1.59/4.86/5.82) | **0.25 / 0.71 / 1.67 ms** (5-rep isolated medians 0.83/0.77/1.03; noisy) | Clearly improved over the initial build, but **still behind pure 1.1 (especially 200³)**; owner rewrites dropped 50,688→198 cells, but the in-page DSU/HashMap fixed cost remains |
| Block-by-block shell build / teardown `shell64` (23,816 cells) | not measured | 1,689 / 2,944 ms | **405.5 / 1,464 ms** | Build is back to about the old 1.1 level (old 379); teardown is **dominated by A− shadow floods** (3,843 floods), not an A+ issue (old 1,446) |
| Block-by-block wall build (A−) `shell64` / `shell128` / `shell200` | 566 / 2,057 / 6,183 ms | same fast-negation engine | **36–42 / 143.5 / 605.9 ms** (fast 3,819/25, 15,795/81, 39,035/169; splits=1) | A− path unchanged, still much faster than pure 1.1 |

- `ownerCells` dropped sharply: `wall_perblock_destroy/shell200` 39,204 steps **196,020** (initial 148,015,152, 755× fewer; ≈5 cells/step); `wall_randbatch_break/shell200` 196,020 (initial 121,640,340); single-cell A+1 **1** (initial 4,096); `shadow_repair/shell200` **198** (initial 50,688); `shell_perblock_build` 64³ 238,328 (rewrites only new cells). A+ whole-wall restore / door open were not re-timed separately in the final clean run; on the same path ownerCells 200³ 627,264→**196,020**, shell64 61,504→30,752, and all ownership tests are green.
- **Remaining trade-off**: shadow repair is still slower than pure 1.1 (0.25–1.67 vs 0.29/0.19/0.93 ms, noisy); block-by-block wall teardown `shell64`/`shell200` about 1–1.6× pure 1.1; random-batch teardown `shell64` about 2×; `shell_perblock_destroy` is A− dominated (not A+). Compared with the initial 45–84× regressions, the fixed build has brought A+ back to "same order of magnitude / slightly slower", no longer an order-of-magnitude problem. The full official-placement run (`round2_new_*`) was rerun by bench-expand with the final jar; the final numbers are those in `ROUND2_BENCH.md` §9.5 and `SCENARIOS.md` §3.8.

### 2.10 Memory and garbage collection

- Round 1's true-split `out` list + partitioning array were each about 62 MB (7.76 million cells × 8 B); repeated large splits allocated them repeatedly.
- Path B no longer generates a "per-cell result array"; it maintains per-page block tables/adjacency/group block lists instead; after `System.gc()` in `TwoLevelBench`, `used` was: `shell200` about 161 MB, `shell128` 43 MB, `shell64` 7 MB, `manifold` 4 MB (pure 1.1: 170/48/7/4 MB; for reference only, not a footprint measurement). The page/block tables themselves have a resident cost (2,197 non-empty pages → 2,197 blocks); `shell64` baseline +2.7 ms and `manifold` baseline +4.6 ms are exactly the fixed cost of one more layer of in-page partitioning.
- **The memory behaviour of whole-wall true splits / repeated door open-close under a 2 GB heap is still not specifically measured**; the Paper stress test of the final build's `stress-live` and Round 1 live's 2 GB experience are the current practical evidence.

---

## 3. One table to see it clearly: when it is fast, when it degrades (Round 2 conventions)

| Case | How much early stop / Path B can save | Page/block shape | Compared with the original cell-by-cell flood |
|---|---|---|---|
| Large group, a few local edits, not separated (e.g. 200³ breaking 1 shell cell) | Walks 0.58% of the air; fast negation skips the flood outright (single-cell A−) | Pages are almost all a single block | **Far faster** (Round 1 2.68 ms; Round 2 single-cell interior A− 0.014 ms) |
| Many holes in the same area, still in one piece (nearest 256-cell batch / 16×16) | Walks 0.72% of the air | Same as above | **Far faster** (20–35 ms in Round 1) |
| Building a whole partition wall block by block (intermediate steps) | Fast negation hits 99.57%; only the closing block takes a true split | Single block | **Very fast** (48³ 2,116 steps 20–32 ms; for `shell200` 39,204 steps, the final CSV is authoritative) |
| True split (door close / cut / narrow neck) | No more cell-by-cell rewrite; block graph + repartitioning of affected pages + block owner relabels | The more each page is a single block, the more is saved | **Faster than the original cell-by-cell** (old 1024³ placement door close 1.76 ms; official 208³ full run p50 2.85 ms; whole walls are still dominated by the placement scan) |
| Whole partition wall built in one batch | Cannot save the placement scan (39,204 edits classified one by one) | — | 439 ms (of which scan 328 ms) |
| Very fragmented pages (pipe grid, thin walls, hollowed structures) | Complex pages' local blocks are also block-graph nodes (no more cell-by-cell leaf); but block count ≈ cell count, so the gain shrinks; <512 small groups still go cell by cell | Very fragmented | Much faster than Round 1 (pipe grid 0.117 ms, manifold plate 0.591 ms), but for the same air volume **still more expensive than single-block pages** |
| Small groups (<512 cells) | No page/block savings; directly cell by cell | Not important | **Approximately the same** (possibly slightly slower due to fixed overhead) |
| 1-cell-wide long corridors / sparse thin plates | Local edits may early-stop, but the fixed per-page cost is high | Sparse | **Possibly slower** (still not specifically measured) |
| Random block-by-block shell teardown / incremental room teardown | Every step opens shadow columns, small groups/complex pages/repeated table building; the block graph contains split/flood | Very fragmented | Old 49 s → initial Path B 4.37 s (still more expensive than batch teardown 1.26 s) |
| **Adding A block by block to existing large pages** (block-by-block wall teardown, single-cell A+, shadow repair) | A+ repartitions the whole page that gained A (initial Path B); after the incremental block fix it only touches affected blocks, but residuals remain | Large pages (3,840–4,096 A) | Initial-build regression: block-by-block wall teardown shell200 111→4,970 ms (45×), single-cell A+1 8.7 µs→168 µs; **final full official 208³ run**: block-by-block wall teardown 526.6 ms (4.7× the old 111 ms), single-cell A+1 p50 10.6 µs (old 8.7 µs) |
| Edits scattered far apart but still connected | The block-graph flood walks most of the group, or nearly all of it | Depends on the shape | Degrades towards "walk the whole group"; **scattered multiple holes are still not separately measured** |
| Many unrelated small groups edited at once | Each group is processed separately, with no sharing | Depends on the groups | **Close to the original**, adding up with the number of groups |
| First large split / just finished an incremental build | Cold adjacency/page partitioning is paid in full at once; Path B still needs the block graph | Cold | **Slower than steady state** (visible in `adjMs`/`reblockMs`), but still faster than the old engine's cell-by-cell rewrite |

### A rough "is it worth it" judgement

Let a group of air have `A` cells, the air actually walked this time be `V` cells, the number of non-empty pages involved be `P`, the number of in-page components (blocks) be `B` (`P ≤ B ≤ A`), and the pages affected by the edit be `P'`:

- **Original cell-by-cell flood**: about `A` cells × 6 neighbour checks (if walking the whole group) + writing results.
- **1.1 (Path B + fast negation)**:
  - Single-cell non-split A− hitting fast negation: a constant number of bit operations on the 27-neighbourhood + cell removal, independent of `A`;
  - True split: block-graph flood (about `B` blocks, `P` page-level adjacencies) + `P'` page repartitioning (each page ≤ 4,096 cells) + `B` block owner relabels; **no more `A` cell-by-cell ownership write-backs**;
  - Whole-batch wall build additionally pays the placement scan (proportional to the number of edited cells).
- **Early-stop savings** come from `V ≪ A`; **page/block savings** come from "a page is one whole block, blocks are large"; **costs** are the fixed table/block construction for `P`/`B`, the repartitioning of `P'` pages, and the placement scan.

The closer the situation is to the following, the less worthwhile it is:

- Pages are very fragmented: `B` approaches `A` (many local components per page, each block very small);
- `P` is large relative to `A` (sparse air, many pages spanned);
- Page/block records are cold / repeatedly invalidated (the table-building cost is not amortised);
- The **registration/scan** share of an edit is high (large placement batches / mixed batches);
- Many unrelated small groups are edited (cost adds up per group);
- The group is between 512–2,000 cells and the pages are fragmented (the grey zone of the TINY threshold).

Conversely, the combination of "**large group + concentrated edit + not separated + warm page records + pages almost all a single block**" — such as breaking 1 outer-shell cell / placing 1 interior cell in 200³ — is what produces 0.01–2.7 ms; and a "**single-cell true split**" also reached the 1–2 ms range after Path B, provided pages are mostly single blocks.

---

## 4. How to tell whether you are in a degradation scenario

Each 1.1 batch result (`BatchResult` / `statsLine` / `round2_*_percentiles.csv` / `round2_steps.csv`) contains these counters:

| Counter | Meaning | What it indicates if present |
|---|---|---|
| `floodVisitedCells` / total group air | How much air was actually walked this time | Close to 1 means early stop saved nothing and the walk is close to the whole group |
| `splits` | Whether this run separated the group (number of events, not number of new groups) | `splits ≥ 1` means the split/re-ownership path was taken; look at the cost together with `owner*` |
| `floodVisitedPages` / `pagesRebuilt` | How many pages were walked / built this time | When air per page is small, these two numbers are large relative to the air amount, indicating a heavy fixed page-building cost |
| `floodComplexPages` | How many complex pages were walked | The larger, the less page optimization helps; close to `floodVisitedPages` means "the page machinery basically did not help" |
| `fallbackFloods` | How many cell-by-cell fallbacks ran | Small groups (<512) or defensive fallbacks; high values are normal when there are many small groups |
| `fastNegated` / `fastNegationMisses` | Fast-negation hits/misses (optimized engine only, when enabled) | Many hits = most single-cell A− are skipped; many misses = true splits/multi-cell/complex local cases; when the switch is off both are 0; empty in the old-engine columns |
| `ownerPagesReblocked` / `ownerCellsReblocked` | Pages/cells repartitioned for A− this time | Scale of a true split or of local repartitioning after A−; `shell200` whole wall 169 pages / 588k cells; single-cell door close 1 page / 3,840 cells |
| `ownerBlockRelabels` | Number of blocks whose owner changed | The unit of re-ownership cost in a true split (blocks, not cells); `shell200` whole wall about 1,183 |
| `ownerFloodNanos` / `ownerReblockNanos` / `ownerAdjacencyNanos` / `ownerWarmNanos` | Block-graph flood / repartition / adjacency / topology warm-up time | Shows which part of a true split spends the money; in a whole wall the `owner*` total is only a small share, while `scanNanos` is the bulk |
| `scanNanos` / `mutateNanos` | Placement scan (registration) and engine state-change time | Large `scanNanos` = the bottleneck is edit registration (whole wall 328 ms level); in the old engine this column is 0 |
| `built` / `dirty` of `topo[...]` | How many page topologies are currently warm/dirty | When `dirty` is large, the next large split must first pay page-building/adjacency costs |

2. Look at the shape itself:

- Is the air in each page a single block? (99.97% of pages in the 17 benchmark shapes are; pipe grids / thin walls / multi-room mezzanines often are not.)
- Air density: how many air cells per page on average? Be wary of fewer than one or two hundred cells per page while spanning many pages.
- Is the group size between 512–2,000? Page cost is relatively heaviest in this range.
- Are the edits concentrated in 1 place or scattered across many? Will they separate the group? Is the separated piece large or small?
- Is the edit a single-cell A− (fast negation may hit) or a large batch / multi-cell / true split?

3. Run a controlled experiment: run the same action with "fast negation on/off" and with "old 1.1-final / Path A / Path B":

- `-Dstarbeam.engine.fastNegation=false` compared against `fastNegated` / `fastNegationMisses`, `floodRuns` and elapsed time (same build, cleanest);
- `-Dstarbeam.engine.splitStrategy=LEGACY|STREAM|PARALLEL|AUTO` is only valid in the engine-opt Path A build, used to see the contribution of result collection;
- Old/new and same-round CSV: `round2_new_*` vs `round2_*` (`ROUND2_BENCH.md` §9).

Usually only when:

- Edits are concentrated and the group is not separated (or it is a true split but pages are mostly single blocks);
- Air within pages is mostly "a single block" and the density is not low;
- Page/block records already exist and are reused repeatedly;

Only when all three hold at once does the page/block machinery clearly win. Otherwise, **falling back to cell-by-cell is not necessarily slower; it may even be more stable**.

---

## 5. Scenarios not yet measured but worth adding based on the mechanism

- **Long, thin 1-cell-wide corridors / thin plates** (600–3,000 air cells, spanning 40–200 pages): verify how heavy the "fixed page/block construction cost" really is, and the gap caused by the 512 threshold.
- **Multiple holes scattered in the same group but still connected**: verify how late the block-graph flood early stop arrives, and how large `V/A` can get.
- **Whole-wall / large mixed batches (many placements and breaks at once)**: verify when the placement scan exceeds the flood itself; this round's whole wall is pure placement, and `archive_mixed` has only 12 edits.
- **Shapes with 2–8 blocks per page** (Round 1 had only the dumbbell's 1 page; Round 2's grape shapes/rings may cover part of it): multi-room mezzanines, furniture/pipes, hollowed-out structures in real bases.
- **Large-group true splits / repeated open-close / whole walls under a 2 GB heap**: verify the GC impact of Path B's block tables, adjacency and repartitioning; this round's `stress-live` is Paper end-to-end, not a memory profile.
- **Many small groups edited at once** (hundreds to thousands of ~8³ small rooms changing at the same time): verify the per-group cumulative overhead.
- **`shell200` block-by-block shell teardown / `shell128` block-by-block shell teardown**: still not in the formal runs (expected to be very slow).

Until these data are filled in, the advantage of final 1.1 can be understood as:

> **It makes "large group + local edit + not separated" very cheap (fast negation makes single-cell A− near-constant), and lowers a "true split" from rewriting the whole group cell by cell to block-graph re-ownership (door close on the 1–2 ms scale); but the placement scan of a whole wall, complex/sparse/small-group shapes, random block-by-block shell teardown, and large block graphs on cold records still pay full price, and in some cases are even more expensive than the original cell-by-cell approach.**

Data and code: `round2_percentiles.csv` / `round2_new_percentiles.csv`, `round2_steps.csv`, [ROUND2_BENCH.md](ROUND2_BENCH.en.md), [SCENARIOS.md](SCENARIOS.en.md), [PERF.md](PERF.en.md); implementation see `fastNegates`, `reblockPages`, `processRemovalGroup`, `floodBlockGraph` and `PageBlocks` in `SealEngine.java`; page distribution see [PAGE_TOPOLOGY.md](PAGE_TOPOLOGY.en.md).
