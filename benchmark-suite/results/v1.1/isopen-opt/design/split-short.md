# Exact short-circuit for a single-cell split into two components

**Task:** `task-15` (read-only algorithm design). No production files were edited and no benchmarks were run for this note.

**Target:** `starbeam-engine/src/main/java/dev/starbeam/engine/SealEngine.java` at commit `842cf93` (source SHA-256 `31E585687CEB82BD69CDE2E840C839E3CF665F5AB06F458DFB472CE5CC91D206`).

**Scope:** A single A cell `v` of one group `g` is removed (`removed.size() == 1` for that group), and the exact path is reached (normally because `fastNegates` missed, or because fast negation is disabled). The placement must split `g` into **exactly two** components. Multi-cell removals and the whole-wall batch are out of scope and keep the existing exact path.

---

## 0. TL;DR / recommendation

1. **The only sound stopping rule is seed-based, not geometry-based.** After removing a single cell `v`, let `S` be the surviving A face-neighbours of `v` (in the large path: the distinct page-local blocks containing them). Every component of `H = G - v` contains at least one seed from `S`, so `#components(H) <= |S| <= 6`.
2. After fully exploring **one** component `C1`, let `U = S \ C1` be the seeds not in `C1`.
   - `|U| == 0` ⇒ no split (`H` is one component; every other component would need a seed).
   - `|U| == 1` ⇒ **exactly two components**; the remaining side is the component containing the unique seed. This is the simplest exact two-way short-circuit.
   - `|U| >= 2` ⇒ do **not** stop merely because one side is "bounded". All `U` seeds are connected (e.g. by a DSU over paths already explored outside `C1`) is also sufficient for exactly two; otherwise continue the exact flood.
3. **Four-way corridor (the required counterexample):** with four arms around the removed centre, `S` has four seeds. After one arm is explored, `|U| = 3`, so the `|U| == 1` rule cannot fire; the remaining three seeds are in three DSU classes, so the "all remaining seeds connected" rule cannot fire either. The algorithm continues and returns four components. Gating the short-circuit to **proven total == 2** makes this impossible to misreport.
4. **Recommended large path (best for the huge wall cut):** single-source component exploration from a chosen seed (`SS-CR` below): fully expand `C1`; use `|U| == 1`, or if `|U| >= 2`, run a multi-source DSU flood only from `U` until all `U` seeds are connected (CRC). If that DSU exhausts with multiple classes, it already gives the full exact partition. This explores only one side on a wall split, unlike the current all-seed multi-source flood.
5. **Recommended tiny path:** seed-driven component-at-a-time cell BFS (no `all`/`member` O(N) prebuild). The same `|U| == 1` rule applies. The optional remaining-seed CRC can be added with a tiny cell DSU, but for `< 512` survivors simple enumeration of the remaining components is cheap and exact; it is not required for the common two-seed tiny split.
6. **Integration:** add a `twoWay` outcome carrying `C1` blocks and size (no second component materialized). `processRemovalGroup` commits the two-way split by moving whole blocks. Preserve the existing "largest component keeps old `gid`" rule by moving the smaller side; if `C1` is larger, find the complement's blocks by walking `gBlockHead` (O(#blocks of g), no adjacency rebuild and no cell scan of the remaining side). Do not use the existing `visitedBlocks` bucket list for the short-circuit without distinguishing `C1` from a partially explored `U` side.
7. **Do not lose the existing no-split early stop.** Current `dsu.classes <= 1` early stop is what makes fast-negation misses that are *not* splits cheap (48³ row wall: 9 misses, 1 split; `shell200` ordered per-block wall: 169 misses, 168 rollbacks + 1 split). Pure single-source exploration can reach other seeds later than the all-seed BFS. Add a **bounded all-seed probe** (optional performance guard; exactness unaffected) or measure ordered/random per-block walls before deciding. See §8.4.
8. **Metrics/tests:** `floodVisitedCells` and `floodVisitedPages` become genuinely visited counts on a short-circuit (existing exact assertions on single-cell true-split cases need updating, e.g. `SealEngineFloodTest.fullWall...` r3 expects 5508 today). Add a separate counter such as `twoWayShortCircuits`; do not hide the partial traversal by faking the old totals. Unvisited remainder pages may stay dirty/UNBUILT; `warmTopology` only warms visited pages.

---

## 1. Current code map and what each path does today

All line numbers refer to the source SHA above.

| Area | Lines | Current behavior / relevance |
|---|---:|---|
| `removeA` | 2254–2360 | Groups removed cells by old group; detaches cells O(1) from their blocks; decrements `gSize`; marks touched pages. Single-cell only: `fastNegates` before reblock. On a miss, reblocks `normalTouched` pages, then calls `processRemovalGroup`. |
| `fastNegates` | 2468–2519 | 26-neighbour shell (6-connected flood inside the 27-bit shell) witness on the post-removal A state, **before** `reblockPages`. `F_in` = same-page face neighbours, must be non-empty and mutually connected in the in-page shell; every cross-page `F_out` must connect back to `F_in` in the whole shell. A hit proves `H` connected and skips both reblock and flood. A miss is **inconclusive** and always falls back to the exact path. Only `removed.size() == 1`. |
| `reblockPages` | 634–723 | Repartitions touched pages into page-local 6-connected ownership blocks; owners read from old blocks; marks face-neighbour pages' cross-page adjacency dirty. For a single cell this is normally at most one page. |
| `processRemovalGroup` | 2362–2445 | `survivors = gSize[g]`; `< TINY_GROUP_CELLS` (default 512) uses `floodTiny`; otherwise `floodBlockGraph`. `earlyStop` returns (no split). Otherwise expects `compBlocks` / `compSizes`, validates `sum == survivors`, picks the largest as base (first on ties), gives old `gid` to base, allocates new ids for the rest, moves whole blocks. |
| `floodBlockGraph` | 2675–2812 | Seeds = distinct surviving blocks adjacent to `removed` cells. Starts **all** seeds as separate DSU classes and queues all of them. Multi-source BFS; `earlyStop` only when a union makes `dsu.classes <= 1` (all seeds connected ⇒ no split). If not early-stopped and the queue drains, buckets `visitedBlocks` by DSU root, sums cell counts, scatters blocks into `compBlocks`. Coverage fallback to `floodTiny` if visited cell sum != `gSize[g]`. |
| `floodTiny` | 2819–2887 | Builds `all` = every cell of every block of `g`, and `member` = a `LongSet` of all of them, **before** traversal. Then scans `all` in order and DFSes all components; collects block ids per component via `blockFloodStamp`. There is no split short-circuit: every survivor is visited. |
| `BlockDsu` | 2620–2667 | Small local DSU: `newClass`, `find`, `union`, tracks `initialClasses` / `classes`. No per-class pending count and no sealed flag today. |
| `beginFlood` / stamps | 2558–2566, 2570–2595 | `floodRuns++`, increments `floodToken`; only resets `pageFloodToken` on int wrap. `blockFloodStamp` is not reset on wrap today. `noteVisitedBlock` uses `pageFloodToken[token]` for visited-page accounting. |
| adjacency | 1113–1188 | `ensurePageAdjacency(page)` lazily rebuilds outgoing cross-page edges for every block of a page from current `AIndex`. Every block popped by the flood calls it before reading `blockAdj[b]`. |
| `warmTopology` | 2603–2617 | Rebuilds lazy `PageTopology` only for pages in `visitedPages`, and only if `<= 128`. |

The names `splitGroup` / `floodLarge` from older notes do not exist as methods in this Path B SHA: the tree-based `splitGroup` was replaced by `processRemovalGroup` + block-graph/tiny flood, and `floodLarge` is `floodBlockGraph`. This note uses the current names.

### 1.1 Existing early stop is only a no-split stop

Current `floodBlockGraph` can stop before visiting the whole group only when **all seeds become connected**. That proves `H` connected, hence no split. It cannot stop on a true split: once the seeds are in different components, the only exit is queue exhaustion, which explores both/all sides and then buckets. `visitedBlocks` therefore initially contains every seed block even before it is expanded; its DSU class is its initial seed class. It is not a partition until every component that owns a seed has been fully explored.

### 1.2 Existing tiny flood is not short-circuit friendly as written

`floodTiny` pays O(|group|) up front for `all` and `member`, then visits all of them. Returning early from inside its DFS after the first component would still pay the O(|group|) setup and would need extra bookkeeping for unvisited seeds. A seed-driven single-cell routine avoids this: seeds are at most six cells and membership can be checked directly with `aGroup(q) == g`.

---

## 2. Exact model, seed lemma, and invariants

Let `G0 = (V0, E0)` be the old group graph: cells of `g` before the placement, edges between 6-adjacent A cells; `G0` is connected by the group invariant. Let `H = G0 - v` be the graph after removing the single cell `v`. Define

```
S = { u in V0 \ {v} : u is 6-adjacent to v }.
```

For the large path, after `reblockPages`, a **node** is an ownership block (a non-empty 6-connected component of A inside one 16³ page) and a **seed** is `block(u)` for `u in S` (deduplicated). `m = |S_blocks|`. For the tiny path, nodes are cells and seeds are the cells of `S`; `m = |S_cells|`. In both cases `m <= 6` for a single removed cell. Blocks are connected and partition the surviving cells, so components of `H` are in bijection with components of the block graph; a block belongs wholly to one component.

**Lemma 1 (every component has a seed).** Every connected component `D` of `H` contains at least one seed from `S` (in the large path, at least one seed block).

*Proof.* `G0` is connected. Pick `x in D`. A path in `G0` from `x` to `v` exists. Let `y` be the predecessor of `v` on that path. Then `y != v`, `y` is 6-adjacent to `v`, and the path segment from `x` to `y` avoids `v`, so `y in D`. Hence `y in S`. In the block graph, `block(y)` is a seed and lies in `D`. ∎

**Corollary 1.** If `k = #components(H)`, then `k <= m <= 6`. In particular:

- `|S| == 0` and `H` non-empty is impossible under the connectedness invariant (defensive code should still fall back to the old full flood, not claim no split).
- `|S| == 1` ⇒ `k == 1`: no split, without any graph search.
- If all seeds lie in one component `C`, then `k == 1`: any other component would need a seed by Lemma 1.

**Lemma 2 (component completion).** Starting from a seed `s` and traversing only unvisited nodes reachable by edges within the same group `g`, when the queue empties the visited node set `C` is exactly the component of `s` in `H`. (Standard BFS/DFS; for the large path every popped block has fresh `ensurePageAdjacency` performed before its adjacency list is read.)

**Lemma 3 (exhausted-first-component criterion, EFC).** Suppose `C` is a fully explored component of `H` (Lemma 2) and `U = S \ C` (seeds not in `C`). Then:

- `U = ∅` ⇒ `k = 1` (no split).
- `|U| = 1` ⇒ `k = 2`.
- `|U| >= 2` ⇒ `k >= 2`, and `k` may be anywhere from `2` to `1 + |U|`; one side being bounded is **not** enough to conclude `k = 2`.

*Proof.* Any component of `H \ C` contains a seed from `U` by Lemma 1. If `U` is empty there is no component of `H \ C`, so `H = C`. If `U = {u}`, `u` lies in a component `D` of `H \ C`; any other component `D'` of `H \ C` would need a seed in `U`, but there is only `u`, contradiction. Hence `H \ C = D` and `k = 2`. The last sentence follows from Lemma 1 and the possibility that seeds in different components have not been connected. ∎

**Lemma 4 (connected-remainder criterion, CRC).** Suppose `C` is fully explored, `U = S \ C`, and every seed in `U` lies in a single connected component `D` of `H \ C` (for example, a DSU over paths discovered entirely outside `C` has one class for all `U`). Then `H \ C` has exactly one component, hence `k = 2`.

*Proof.* Every component of `H \ C` contains a seed from `U`. All seeds in `U` lie in `D`, so any component of `H \ C` contains a seed in `D`; components are disjoint, so there can be only `D`. Since `U` is non-empty, `D` is non-empty; `k = 1 + 1 = 2`. ∎

**Corollary 2 (exact two-way test used below).** `H` has exactly two components iff one component `C` has been fully explored and either `|U| == 1` (EFC) or all seeds in `U` are proven connected outside `C` (CRC). If `U` is non-empty and the algorithm cannot prove one of these, it must continue and eventually return the exact bucket partition.

### 2.1 Four-way corridor: why `|U| == 1` / CRC cannot fire

Let `v` be the centre of a plus-shaped corridor with four arms in `+x, -x, +z, -z`; all six face neighbours except the arms are walls. Before removing `v`, the whole shape is one group. After removing `v`:

```
S = { four arm cells }   (m = 4, distinct blocks)
H = C(+x) ⊔ C(-x) ⊔ C(+z) ⊔ C(-z),   k = 4.
```

Starting from one seed and fully exploring its component gives `C = C(+x)` and `U = { three other arm seeds }`, so `|U| = 3 != 1`. If CRC is then run from `U`, there are three initial DSU classes; the arms have no cross edges, so no union ever connects them: `dsu.classes` remains 3 and the queue drains. The algorithm returns full four-component buckets. It never reports two.

A naive "one side is fully bounded, therefore the rest is one side" shortcut is wrong here. A naive "stop when `visited` exceeds half the group" is also wrong (three arms can be smaller than the fourth). A naive "stop after one component and assume two" is exactly the bug this counterexample catches. Also note:

- `dsu.classes == 2` alone is **not** proof of a split either: two seed classes can still be connected through unexplored nodes (a no-split group with two not-yet-connected seed fronts), or could be two different components. A **sealed/fully explored** component is required before `classes == 2` can mean total 2.
- Starting a multi-source flood with all seeds and treating "all seeds are visited/enqueued" as `U = ∅` is wrong; seeds are enqueued before they are proven connected. In the SS-CR design below only `s0` is marked initially; the other seeds remain unvisited until discovered by expansion.

---

## 3. Recommended large block-graph algorithm: SS-CR

**SS-CR = single-source first component + connected-remainder check.** It is exact, directly implements the user's "explore one side/component first" idea, and is the variant that can actually save work on a balanced wall cut. An all-seed multi-source alternative (`MS-SC`) is described in §7 for comparison; it preserves the current early-stop loop but, because all fronts advance in parallel, it gives little or no saving on a balanced two-sided wall.

### 3.1 Preconditions and gating

- Call only when, for this old group `g`, `removed.size() == 1` (in `removeA`, a batch may contain different groups; evaluate per group), `gSize[g] > 0`, and `survivors >= TINY_GROUP_CELLS`.
- `reblockPages` has already run for the page(s) containing `v`; `blockOwner[b] == g` identifies live blocks of this group; `blockAdj` may be dirty and must be lazily rebuilt per expanded page.
- `fastNegates` remains first and unchanged. If it hits, no reblock/no flood. If it misses, this routine runs on the post-reblock state. Never try to use the block graph before `reblockPages`.
- The old `floodBlockGraph` remains for multi-cell removals and as the defensive fallback.

### 3.2 Seed collection

```
seeds[0..m-1] = distinct blocks b such that:
    some d in 0..5:
      n = neighbor(v, d)
      n >= 0 and a.get(n, MISSING) != MISSING
      b = tagOf(a.get(n)); blockOwner[b] == g
```

Deduplicate by block id (two face neighbours can be in the same page-local block). Do not deduplicate by `blockOwner`; blocks of other groups are ignored. `m <= 6`.

- `m == 0`: defensive fallback to the old full exact routine (never declare no split; connectedness says this should not occur when survivors > 0).
- `m == 1`: no split by Corollary 1. Optional: note/visit the one seed page and warm it if matching old diagnostics; no BFS needed.

### 3.3 Seed-selection heuristic (correctness-neutral)

Choose `s0` as the seed block with the smallest `blockCells[b].size()`, ties by the `d = 0..5` discovery order. This is only a performance hint; any deterministic seed choice is exact. It usually chooses a small tent pocket or the smaller local side of a wall without exploring the other side. Do not use component size guesses, map-boundary tests, or volume thresholds as stopping conditions.

### 3.4 Pseudocode

Notation: `stamp = blockFloodStamp`, `cls = blockFloodClass`; `nextFloodToken()` allocates a fresh non-zero token (and handles wrap as §8). `c1Tok` marks `C1`; `uTok` is reserved for the CRC so C1 membership is not overwritten. Both tokens are allocated before any marks, to make a wrap reset safe. `note...`/`bulk...` stand for the same accounting as the current loop.

```
FloodOutcome floodBlockGraphSingleCell(int g, long v, BatchResult r) {
    r.floodRuns++;
    int c1Tok = nextFloodToken();
    int uTok  = nextFloodToken();

    int[] seeds = collectSeedBlocks(g, v);  // <= 6, distinct
    int m = seeds.length;
    if (m == 0) return oldFullFloodFallback(g, v, r); // never "no split"
    if (m == 1) { warmSeedPageIfDesired(); return NO_SPLIT; }

    int s0 = argMinBlockSize(seeds);        // ties: first in d order
    LongList q = new LongList(...);         // C1 frontier
    LongList c1 = new LongList(...);        // C1 blocks, in discovery order
    LongList c1Pages = new LongList(16);
    stamp[s0] = c1Tok; q.add(s0); c1.add(s0);
    int reached = 1;                        // s0 is a seed
    long c1Size = 0;

    // ---- Phase 1: fully explore C1 from s0; ignore all other seeds as fronts ----
    for (int h = 0; h < q.size(); h++) {
        int b = (int) q.get(h);
        noteVisitedBlock(b, c1Tok, c1Pages, r);
        c1Size += blockCells[b].size();
        r.floodVisitedCells += blockCells[b].size();
        r.floodBulkComponents++;
        PageBlocks pb = pageBlocks[blockPage[b]];
        if (pb != null && pb.compCount() == 1) r.floodBulkPages++;

        long tAdj = nanoTime();
        ensurePageAdjacency(blockPage[b]);
        r.ownerAdjacencyNanos += nanoTime() - tAdj;

        int[] adj = blockAdj[b];
        if (adj == null) continue;
        for (int nb : adj) {
            if (nb < 0 || nb >= blockNextId || blockOwner[nb] != g) continue;
            if (stamp[nb] == c1Tok) continue;
            stamp[nb] = c1Tok;
            q.add(nb); c1.add(nb);
            if (isOneOfSeeds(seeds, nb)) {
                reached++;
                if (reached == m) {        // all seeds are in C1 => H connected
                    warmTopology(c1Pages, r);
                    r.ownerFloodNanos += nanoTime() - floodT0;
                    return NO_SPLIT;
                }
            }
        }
    }
    // Queue drained: C1 is exactly the component of s0 (Lemma 2).
    int uCount = m - reached;              // seeds not in C1
    if (uCount == 0) return NO_SPLIT;      // defensive; should have returned above
    markC1ForCommit(c1, c1Tok);            // splitC1Stamp[b] = c1Tok (see §8)

    if (uCount == 1) {                     // EFC: exactly two components
        warmTopology(c1Pages, r);
        r.ownerFloodNanos += nanoTime() - floodT0;
        return TWO_WAY(c1Blocks = c1.toArray(), c1Size, c1Tok);
    }

    // ---- Phase 2 (CRC): multi-source only among the remaining seeds U ----
    // C1 blocks stay stamped c1Tok; U exploration uses uTok, so the two sets
    // and the DSU class labels cannot collide.
    BlockDsu dsu = new BlockDsu();
    LongList uq = new LongList(64);
    LongList uVisited = new LongList(64);  // code = (class << 32) | block
    for (int i = 0; i < m; i++) {
        int s = seeds[i];
        if (stamp[s] == c1Tok) continue;   // s is in C1
        int c = dsu.newClass();
        stamp[s] = uTok; cls[s] = c; uq.add(s);
        uVisited.add(((long) c << 32) | (s & 0xFFFFFFFFL));
        noteVisitedBlock(s, c1Tok, c1Pages, r); // page accounting uses c1Tok
    }

    for (int h = 0; h < uq.size() && dsu.classes > 1; h++) {
        int b = (int) uq.get(h);
        int bcls = dsu.find(cls[b]);
        noteVisitedBlock(b, c1Tok, c1Pages, r);
        r.floodVisitedCells += blockCells[b].size();
        r.floodBulkComponents++;
        PageBlocks pb = pageBlocks[blockPage[b]];
        if (pb != null && pb.compCount() == 1) r.floodBulkPages++;

        long tAdj = nanoTime();
        ensurePageAdjacency(blockPage[b]);
        r.ownerAdjacencyNanos += nanoTime() - tAdj;

        int[] adj = blockAdj[b];
        if (adj == null) continue;
        for (int nb : adj) {
            if (nb < 0 || nb >= blockNextId || blockOwner[nb] != g) continue;
            if (stamp[nb] == c1Tok) continue;          // C1; cannot be in U
            if (stamp[nb] != uTok) {
                int rr = dsu.find(bcls);
                stamp[nb] = uTok; cls[nb] = rr; uq.add(nb);
                uVisited.add(((long) rr << 32) | (nb & 0xFFFFFFFFL));
            } else {
                int other = dsu.find(cls[nb]);
                if (dsu.union(bcls, other)) {
                    bcls = dsu.find(bcls);
                    if (dsu.classes == 1) break;       // CRC proved k = 2
                }
            }
        }
    }

    if (dsu.classes == 1) {                // all U seeds connected outside C1
        warmTopology(c1Pages, r);
        r.ownerFloodNanos += nanoTime() - floodT0;
        return TWO_WAY(c1Blocks = c1.toArray(), c1Size, c1Tok);
    }

    // CRC drained with >= 2 U classes: every remaining component was explored.
    // Build FULL(C1 + U components) from c1 and uVisited (use dsu.find at buckets).
    // Validate coverage == gSize[g], then return FULL; on mismatch fall back to old full flood.
    warmTopology(c1Pages, r);
    r.ownerFloodNanos += nanoTime() - floodT0;
    return buildFullOutcomeFromC1AndU(g, c1, c1Size, uVisited, dsu, r);
}
```

**Notes on the pseudocode**

- In phase 1, only `s0` is queued. Other seeds are not pre-stamped, so `stamp[s] != c1Tok` correctly means "not in C1"; they are neither fronts nor counted as reached until actually discovered. This is crucial for `|U|` to mean seeds outside `C1`.
- If all seeds are reached during phase 1, return `NO_SPLIT` immediately (all seeds in one component; by Lemma 1 no other component exists). This is the single-source equivalent of the current all-seed early stop and is exact.
- In phase 2, a discovered `nb` with `stamp[nb] == c1Tok` is skipped; no edge from `C1` to an unvisited block can exist after phase 1 (otherwise `nb` would have been visited), but the guard keeps the implementation robust if a stale/buggy adjacency existed. `uTok != c1Tok` keeps `cls` values for `C1` out of the DSU.
- `dsu.classes == 1` at any point in phase 2 means every `U` seed is connected through `u`-stamped blocks outside `C1`; by Lemma 4, `k = 2`. We may abandon the rest of the queue immediately; `C1` was already fully explored.
- If phase 2 drains with `classes >= 2`, every remaining component had a seed in `U`, was started, and was fully explored; `C1` plus the `uVisited` buckets is the exact partition. Coverage/sum validation and fallback mirror the existing `floodBlockGraph` safeguards.
- For `m == 2`, phase 2 is skipped: after `C1` completes, `U` has exactly one seed (`uCount == 1`), so a balanced wall with one seed per side costs only one side. This is the main wall-split win.
- Counter/accounting choices: `floodRuns` is incremented once for the whole routine (not per phase). `floodVisitedCells` increments only when a block is popped, exactly like the current loop, so on a short-circuit it is `< survivors`. `noteVisitedBlock` uses `c1Tok` for both phases so a page shared by C1 and U is counted once. `r.floodBulkComponents`, `floodBulkPages`, `ownerAdjacencyNanos`, `ownerFloodNanos` retain the existing meaning over visited blocks. `ownerWarmNanos` is for visited pages only.

### 3.5 Why this is exact

- `C1` is closed: after the phase-1 queue empties, every block reachable from `s0` was discovered and expanded; `ensurePageAdjacency` was called for each expanded block, so all cross-page edges out of `C1` were inspected and no unvisited neighbour remains.
- EFC (`uCount == 1`) and CRC (`dsu.classes == 1`) are Lemma 3 / Lemma 4.
- If neither holds, the routine does not return a two-way outcome. Phase 2 either proves `U` connected (→2) or drains and returns the full partition; the full partition includes `C1` and every `U` component. Thus the short-circuit never changes the component count.
- At no point does the routine inspect "the remaining side" to decide its size or shape. No geometry assumptions about planes, corridors, or map boundaries are used.

---

## 4. Recommended tiny cell-level algorithm

For `survivors < TINY_GROUP_CELLS` and `removed.size() == 1` (after reblock): use a seed-driven single-cell BFS/DFS instead of the current `all`/`member` + full scan. Reuse the block ids only to produce `compBlocks`; membership is `aGroup(q) == g`.

### 4.1 Seeds

```
seeds[0..m-1] = cells q such that:
    for some d: q = neighbor(v, d); q >= 0 and aGroup(q) == g
```

`m <= 6`. Distinct by geometry. `m == 0` → defensive old `floodTiny`; `m == 1` → no split. Every `H` component contains at least one seed cell (Lemma 1). No requirement that all seeds be in the same page; `aGroup(q) == g` is the only membership test.

### 4.2 Pseudocode (EFC-only, recommended first cut)

```
FloodOutcome floodTinySingle(int g, long v, BatchResult r) {
    r.fallbackFloods++;
    int tok = beginFlood(r);               // floodRuns++
    int[] seeds = collectSeedCells(g, v);
    int m = seeds.length;
    if (m == 0) return oldFloodTiny(g, r); // defensive full fallback
    if (m == 1) return NO_SPLIT;

    // s0 = first seed in d order (or any deterministic choice; tiny cost is bounded)
    LongSet visited = new LongSet(...);    // cells of already explored components
    List<int[]> comps = new ArrayList<>(); // only for the full-result path
    List<Integer> sizes = new ArrayList<>();
    LongList firstBlocks = null; int firstSize = 0;

    for (int i = 0; i < m; i++) {
        if (visited.contains(seeds[i])) continue;

        // ---- explore exactly the component of seeds[i] ----
        LongList q = new LongList(64);
        LongList blocks = new LongList(16);
        int compSize = 0;
        visited.add(seeds[i]); q.add(seeds[i]);
        for (int h = 0; h < q.size(); h++) {
            long p = q.get(h);
            compSize++;
            r.floodVisitedCells++;
            touchPage(tok, a.pageOf(p), r);
            int b = tagOf(a.get(p, MISSING));
            if (blockFloodStamp[b] != tok) {
                blockFloodStamp[b] = tok;
                blocks.add(b);
            }
            for (int d = 0; d < 6; d++) {
                long qn = neighbor(p, d);
                if (qn < 0 || visited.contains(qn)) continue;
                if (aGroup(qn) != g) continue;
                visited.add(qn); q.add(qn);
            }
        }

        // Optional early no-split: while expanding, count seeds reached; if all m
        // seeds are in this component, stop and return NO_SPLIT immediately.
        if (comps.isEmpty()) { firstBlocks = blocks; firstSize = compSize; }
        comps.add(blocks.toArray()); sizes.add(compSize);

        int remainingSeeds = 0;
        for (int s : seeds) if (!visited.contains(s)) remainingSeeds++;

        if (remainingSeeds == 0) {
            if (comps.size() == 1) return NO_SPLIT; // all seeds in the first component
            // every component has a seed; all components were explored
            return FULL(comps, sizes);
        }
        if (remainingSeeds == 1 && comps.size() == 1) {
            // EFC: exactly two components; second side is the component of the
            // unique unvisited seed. Do not explore it.
            markC1Blocks(firstBlocks, tok);
            return TWO_WAY(firstBlocks.toArray(), firstSize, tok);
        }
        // remainingSeeds == 1 && comps.size() > 1 => total = comps.size()+1 > 2:
        // DO NOT return two-way. Continue enumerating to the end (or use a general
        // commit that supports k>2; v1 gates the shortcut to exactly two).
    }
    // unreachable: loop visits every seed; remainingSeeds reaches 0
}
```

**Important gate:** `remainingSeeds == 1` is only a two-way proof when **no earlier component was completed** (`comps.size() == 1`). For a four-way tiny cross: after three singleton arms are explored, `remainingSeeds == 1` and `comps.size() == 3`; returning `TWO_WAY` there would be the classic four-way bug. The condition `comps.size() == 1` prevents it. Alternatively, keep looping as written: the fourth component is explored, `remainingSeeds` becomes 0, and `FULL` returns four components.

### 4.3 Tiny CRC extension (optional)

For exact parity with the large path's "all remaining seeds known connected", after the first component `C1` completes with `|U| >= 2`, run multi-source BFS among the seed cells `U` with a tiny DSU (classes for `U` seeds; union when expanding into a cell already discovered by another class). Because there are at most six seeds and fewer than 512 cells, one may use a `LongLongMap` from cell to class, or a parallel queue of `(cell,class)` entries. If `dsu.classes == 1`, return `TWO_WAY(C1)`; if the queue drains, all remaining components are explored and `FULL` is available. The EFC-only version is exact and sufficient for the common two-seed tiny split; the tiny CRC is an optional extra, not a correctness requirement. Do not add cell DSU complexity to the large path; the large path already needs a block DSU.

### 4.4 Tiny state notes

- Removing the `all`/`member` construction means a two-way tiny split visits only `C1`; `floodVisitedCells` drops below `survivors`. For a 3-cell corridor, `C1` is one cell; `ownerBlockRelabels` remains 1 (move the smaller/tie side).
- `blockFloodStamp` token is used to collect unique blocks per component; blocks cannot span components, so a single token may be reused across components within the same tiny routine. A block belongs entirely to the component of any of its cells.
- `touchPage` stays as today (`floodVisitedPages`, complex page counts).
- The old `floodTiny` remains for multi-cell removals and for the `m == 0` / defensive full fallback; a coverage mismatch in the large path should request a full result (not a two-way short-circuit).

---

## 5. Integration: outcome, commit, and group bookkeeping

### 5.1 Extend `FloodOutcome`

Current `FloodOutcome` only carries `earlyStop`, `compBlocks`, `compSizes` (lines 2546–2556). Add a distinct two-way shape rather than encoding a missing second component in `compBlocks`:

```
private static final class FloodOutcome {
    final boolean earlyStop;       // proven no split
    final boolean twoWay;          // proven exactly 2; closedBlocks = one side
    final int[] closedBlocks;      // C1 blocks (non-null iff twoWay)
    final int closedSize;          // sum of blockCells sizes of C1
    final int closedMarkToken;     // token used to mark C1 in splitC1Stamp (0 otherwise)
    final int[][] compBlocks;      // full partition when !earlyStop && !twoWay
    final int[] compSizes;
}
```

`TWO_WAY` returns `closedBlocks` = every block of `C1`, `closedSize` = `|C1|` (cells), and `closedMarkToken` = the token that was written to `splitC1Stamp` for those blocks. The second side is implicit: all blocks currently owned by `g` that are not in `closedBlocks`. No second-side traversal is needed for detection.

`processRemovalGroup` becomes:

```
FloodOutcome out = survivors < TINY_GROUP_CELLS
        ? floodTinySingleOrFull(...)
        : floodBlockGraphSingleOrFull(...);
if (out.earlyStop) return;
if (out.twoWay) {
    commitTwoWaySplit(g, out.closedBlocks, out.closedSize, out.closedMarkToken, survivors, result);
    return;
}
// existing full path: comps, sum check, base selection, relocations
```

Do not run the existing `sum(compSizes) == survivors` check on a two-way outcome before commit; `compSizes` is not materialized. Validate `C1` itself inside the commit: blocks non-empty, all `blockOwner[b] == g`, block sizes sum to `closedSize`, `0 < closedSize < survivors`. If validation or a defensive fallback fails, drop back to a full exact flood (not to `earlyStop`).

### 5.2 `commitTwoWaySplit`

Keep the existing base rule: **the largest component keeps old `gid`; ties use the first component in the outcome order** (the existing loop picks the first max in `compSizes`, so with `[C1, R]`, `C1` wins a tie). For two components:

```
// commitTwoWaySplit(int g, int[] c1Blocks, int c1Size, int c1Tok,
//                   int survivors, BatchResult result)
// c1Tok is out.closedMarkToken (or a local membership mark is used instead)
int rSize = survivors - c1Size;
boolean keepC1 = c1Size >= rSize;       // matches [C1, R] order + first-max rule
int newId = allocGroupId();             // exactly one new group (k - 1 == 1)
ensureGroupCapacity(newId);
gBlockHead[newId] = gBlockTail[newId] = -1;
gSize[newId] = 0; openValid[newId] = false; openFlag[newId] = false;
activeGroups++;
result.bDirtyGroups++;                  // same as existing: one new group

long moved = 0;
if (keepC1) {
    // C1 keeps old gid; every other block of g moves to newId (R).
    // This includes the c1Size > rSize case; see the gBlockHead scan below.
    for (int b = gBlockHead[g]; b != -1; ) {
        int next = blockNext[b];
        if (splitC1Stamp[b] != c1Tok) {   // not in C1
            unlinkBlock(b);
            appendBlockToGroup(newId, b); // sets blockOwner[b] = newId
            moved++;
        }
        b = next;
    }
    gSize[g] = c1Size;
    gSize[newId] = rSize;
} else {
    // C1 is smaller (or tie with R as base); move only C1's known blocks.
    for (int b : c1Blocks) {
        unlinkBlock(b);
        appendBlockToGroup(newId, b);
        moved++;
    }
    gSize[g] = rSize;
    gSize[newId] = c1Size;
}
openValid[g] = false; openFlag[g] = false;
result.splits++;
result.ownerBlockRelabels += moved;
result.twoWayShortCircuits++;
```

Details and invariants:

- **Move whole blocks only.** Every block of `C1` is an ownership block; the union of `C1` blocks is exactly `C1`; all remaining blocks of `g` form `R`. Never split a block between the two groups. `blockCells`, `AIndex` values, `PageBlocks`, `blockAdj` and `blockPage` are untouched by ownership moves; `blockOwner` changes only through `appendBlockToGroup`.
- **`keepC1` branch** is needed when `C1` is the larger/tied side. Instead of traversing `R`'s graph, scan `gBlockHead` once and skip blocks marked `C1`; this is O(#blocks of g), no adjacency rebuild and no per-cell scan of `R`. `blockNext` must be saved before `unlinkBlock` because unlink rewrites links. The sum of moved block sizes should equal `rSize`; optionally check as a defensive invariant (or `gSize`/block list consistency). `ownerBlockRelabels` counts the moved smaller side, matching the existing full flood's base selection.
- **`else` branch** moves only `C1` (already enumerated). `g` keeps `R` and its old block list; no iteration over `R` at all. This is the common case for a small tent or a smaller explored wall side.
- **Tie behavior:** `[C1, R]` with `c1Size == rSize` sets `keepC1=true`, so old `gid` goes to `C1`, `R` moves. The existing full path with the same two-component array does the same (baseI starts 0, strict `>` keeps 0). If the seed heuristic chose the other side, a tie may assign old `gid` to the other component than the old full flood would have; group ids are opaque, and the *largest* rule is preserved. If the project requires bit-for-bit gid stability against the old flood on ties, document that gid assignment can change on ties or choose not to short-circuit ties; sizes/partition are unaffected.
- **Open/verdict state:** mirror the existing split path: invalidate old `g` (`openValid[g] = false; openFlag[g] = false`), initialize `newId` false, increment `activeGroups` and `bDirtyGroups` exactly once for the new group. `B` is lazy; no boundary scan is needed.
- **No group free / no block free:** both sides are non-empty; old `g` remains live and `newId` is live. `gSize[g]` must be set to the size of the side that keeps old `gid`; `gSize[newId]` to the other. `ownerBlockRelabels` should equal the number of blocks moved, as today.
- **`C1` membership mark:** `splitC1Stamp[b] = c1Tok` for all blocks in `c1` must be set before returning `TWO_WAY` (and before any CRC partial exploration if using a shared token), and `closedMarkToken` must carry that token to the commit. Do not use `blockFloodStamp[b] == currentToken` as `C1` membership after CRC, because `U` exploration also marks blocks with the current flood token; use the dedicated stamp or the `c1Blocks` list. If using a `LongSet`/local mark, no new persistent array is needed; a dedicated `int[] splitC1Stamp` grown with block arrays is O(1) and token-safe.
- **Any generalization to k > 2?** Not required. With SS-CR, a four-way case drains CRC and returns `FULL`; it never produces `TWO_WAY`. The simple `keepC1`/`else` commit above assumes exactly two sides. If future work wants a general "k−1 sealed components + implicit remainder" outcome, carry sealed component lists and sizes, choose the base among all known + remainder, and move all non-base blocks (possibly scanning `gBlockHead` once when the remainder is not the base). Keep this out of v1 to avoid overcomplicating the four-way path.

---

## 6. Detailed state, token, and reset rules

1. **Unique tokens and int wrap.** `floodToken` is an `int`; existing `beginFlood` resets only `pageFloodToken` when it wraps to 0. Any array compared with a token must be reset at wrap: `pageFloodToken`, `blockFloodStamp`, and any new `splitC1Stamp`/seed marks. Allocate `c1Tok` and `uTok` before marking C1 so a wrap during allocation cannot erase C1 marks. `nextFloodToken()` must never return 0. In Java, `floodToken++` from `Integer.MAX_VALUE` wraps to `MIN_VALUE`, not 0; fix the existing condition to `if (floodToken <= 0)` after increment or explicitly `if (floodToken == Integer.MAX_VALUE) { floodToken = 1; reset arrays; }`. This is a latent existing hazard for `blockFloodStamp`; new code should not extend it.
2. **C1 vs U marks.** Use two tokens (or a dedicated C1 stamp) so partial CRC exploration cannot corrupt C1 membership. If using the same token and separate `uVisited` list, mark C1 in a dedicated array before starting CRC. Never derive `C1` by iterating all `stamp == token` blocks after phase 2.
3. **`visitedBlocks` / buckets.** Existing `visitedBlocks` encoding `(class << 32) | block` remains valid only for the full-drain path. In phase 1 a single-source visited list may be used for C1; in phase 2 keep `uVisited` separately and combine with C1 only when building `FULL`. Do not return a bucket from a partial queue unless the two-way theorem has fired.
4. **`BlockDsu` scope.** `BlockDsu` is local to one flood; no persistent parent/class/pending state is stored in the engine. `cls[nb]` is meaningful only when `stamp[nb]` is the matching token; after union, call `find` again before using a class index (`bcls = dsu.find(bcls)`), because the union root can change.
5. **Adjacency lazy state.** `ensurePageAdjacency(page)` must be called for every popped block before reading `blockAdj[b]`. After short-circuit, pages of `R` that were never expanded keep `pageAdjDirty=true`; the next flood rebuilds them. `blockAdj` entries remain valid across ownership changes because block ids and adjacency edges are unchanged; `blockOwner` is checked at traversal time. Ownership moves do not require clearing adjacency.
6. **Group and block list invariants.** After commit: each block is in exactly one page, one group; `blockOwner[b]` matches its list; `gBlockHead/Tail` consistent; `gSize` = sum of block cell sizes for both ids; no block moved twice; `blockPrev/Next` valid. `verify()`/`TwoLevelOwnershipTest.assertOwnershipExact` should cover both branches. Never move a block by `a.put`; no cell values change.
7. **`gSize` and `activeGroups`.** `survivors = gSize[g]` is the total before commit. `rSize = survivors - c1Size`; both > 0. Do not decrement `gSize[g]` at removal a second time during commit; `removeA` already did. Set old/new sizes exactly once.
8. **Metrics semantics.**
   - `floodRuns`: one per exact attempt (still 1 for a short-circuit; a fallback floodTiny from a coverage mismatch may add its own run, as today).
   - `floodVisitedCells`: cells of popped blocks, not all survivors. Update exact assertions for single-cell true-split tests.
   - `floodVisitedPages` / `floodComplexPages` / `floodBulkComponents` / `floodBulkPages`: actual visited subset.
   - `ownerAdjacencyNanos` / `ownerFloodNanos`: actual work through the short-circuit, including commit block scan if you charge it there. `ownerWarmNanos`: only visited pages.
   - `ownerBlockRelabels`: blocks moved; should equal the smaller side's block count under the largest-base rule.
   - Add `twoWayShortCircuits` (increment once per committed k=2 short-circuit). If adding to `BatchResult`, aggregate it wherever `floodRuns`/`owner*` are aggregated and document JSON/CSV columns. Do not reuse `fastNegated`; fast negation hits are a different (stronger) no-split path.
9. **Diagnostics/topology side effects.** `warmTopology` only visits pages that were expanded. With a short-circuit, `R`-only pages may remain `UNBUILT`/dirty; `hasDirtyTopology()` may stay true where a full flood would have rebuilt them (small groups <=128 pages). That is allowed by the lazy topology architecture, but tests must not assume a full-flood warmup after a short-circuit. `settleTopology()` / `pageTopologyOf` on demand still work. `pagesRebuilt` may therefore be smaller; `ownerWarmNanos` may be smaller.
10. **No persistent "sealed" state.** Everything about sealed classes / pending counts is local to one call. A subsequent flood uses a fresh token and starts from the current post-commit ownership. Multiple groups in one batch run sequentially; each calls `beginFlood` and gets its own tokens. `fastNegates` never shares these marks.
11. **Concurrency / reentrancy.** `applyChanges` is synchronized single-writer; `removeA` mutates blocks before floods. Do not call the short-circuit routines outside the existing synchronized phase; they rely on no concurrent A/ownership changes between `reblockPages` and commit.
12. **Defensive fallback.** If `m == 0`, if coverage/size validation fails, or if the code cannot prove the stop condition, run the existing full exact routine on the current state (or `floodTiny` full fallback with `fallbackFloods` counted as today). Never convert "witness failed / budget exhausted / CRC not yet connected" into `NO_SPLIT` or `TWO_WAY`.
13. **Exact arithmetic, no floating heuristics.** `m`, `uCount`, `reached`, DSU `classes`/`pending` and component counts are exact integers (`m <= 6` for a single cell; block counts fit in `int` as today). Sum cell sizes with `long` where they are compared with `gSize[g]`/`survivors`; use exact equality checks as the existing code does. Do not use floating-point volume ratios, sampled sizes, or approximate seed counts as proof. `(class << 32) | block` encodings keep class non-negative and block ids below `2^32`, as in the current `visitedBlocks` code. Seed-selection heuristics may use integer block sizes, but they must never affect the stopping predicate.

---

## 7. Alternative low-diff design: sealed-class multi-source (`MS-SC`)

If minimizing diff is preferred over wall savings, extend the existing all-seed `floodBlockGraph` loop instead of doing single-source first. It is exact and preserves the current no-split early stop, but it should not be expected to save on a balanced wall.

**Changes to `BlockDsu`:** add `int[] pending` and `boolean[] sealed`, `int sealedCount`. `newClass()` sets `pending[c] = 1` for a seed. `union` sums pending and keeps sealed flags (sealed classes must never union; assert). `pending[root]` counts queued, not-yet-popped blocks of the class.

**After popping `b`:**
```
r = dsu.find(cls[b]);
dsu.pending[r]--;
ensurePageAdjacency(page);
for each adjacent nb of g:
    if stamp[nb] != token:
        stamp[nb] = token;
        int rr = dsu.find(r);
        cls[nb] = rr; queue.add(nb); dsu.pending[rr]++;
        visitedBlocks.add(((long) rr << 32) | nb);
    else:
        r = dsu.find(r);
        int other = dsu.find(cls[nb]);
        if (r != other) {
            // a sealed class cannot have an edge to an unvisited block;
            assert !dsu.sealed[r] && !dsu.sealed[other];
            r = dsu.unionAndReturnRoot(r, other); // pending sums, classes--
        }
        if (dsu.classes == 1) return NO_SPLIT;     // all seeds connected
        if (dsu.sealedCount == 1 && dsu.classes == 2) { /* TWO_WAY; C1 = sealed root */ }
after loop:
    r = dsu.find(r);
    if (dsu.pending[r] == 0 && !dsu.sealed[r]) {
        dsu.sealed[r] = true; dsu.sealedCount++;
        if (dsu.sealedCount == 1 && dsu.classes == 2) { /* TWO_WAY */ }
    }
```

**Why the sealed class is a full component.** When `pending[root] == 0`, every block ever enqueued in that class has been popped and had all its adjacency examined. Any unvisited adjacent block would have been enqueued (incrementing pending) when its predecessor was popped. Thus no edge leaves the class to an unvisited block, and no other class can share its component. A sealed class can never merge later; `assert` on unions is appropriate. Therefore, once a class seals, `dsu.classes - sealedCount` is the number of seed classes still outside completed components. If that count is 1 and `sealedCount == 1`, there is one completed component plus one remaining component ⇒ total 2. If `sealedCount == 2` and one remaining, total 3 (don't take the k=2 path unless generalizing).

**Important:** the check must happen not only when a class seals but also **after every union**, because the remaining two seed classes may merge later, reducing `dsu.classes` from 3 to 2 while `sealedCount == 1`; only then is the remaining side proven one component. Conversely `dsu.classes == 2` with `sealedCount == 0` is not a split proof (two connected seed groups could still be one true component through unexplored blocks). Also, initial all seeds are pre-enqueued; `pending` correctly includes them, so a class is not "complete" just because its seed was enqueued.

**Tradeoff.** MS-SC expands all seed fronts in parallel. On a small tent (`1` seed in a tiny pocket, `1+` in the huge room), the pocket class seals almost immediately; the huge side has only been partially explored → almost all work saved. On a balanced two-sided wall with one seed each side, both sides have similar size; by the time one class seals, the other front has also explored most of its side, so savings approach zero. If the compact wall cut is the main target, use SS-CR (§3) instead; MS-SC is a fallback for a very small diff or for tent/asymmetric splits.

---

## 8. Scenario analysis

### 8.1 Single-cell doorway in a wall ("one huge cut")

Geometry: a wall plane closed except for the doorway cell `v`; `v`'s only A face neighbours are the two sides (plus possibly other seeds if the wall has thickness/irregularity). `m` is usually 2, one seed block per side; larger `m` can occur if one side wraps multiple faces (CRC handles).

- **SS-CR** explores only the chosen side. With `m == 2`, after that side is complete `|U| == 1`; stop without touching the other side. This is the strongest wall case.
- **4-way / 6-way irregular junctions** are not wall two-way cases; EFC does not fire and the exact path returns all components (see §2.1).
- **Multi-cell whole-wall batch is not eligible.** `SealEngineFloodTest.fullWall...`'s first `wall` operation removes 324 cells at once (`removed.size()==324`), so it must continue to visit all 5508 survivors and bucket both sides. Only a later single-cell door close is eligible. Similarly, `shell200` whole-wall batch / `wall_rows_build` batches are not targets; `door_close/shell200` and the final placement of a per-block wall are.
- **Expected work (not measured here):**
  - 20³ room single door close (`SealEngineFloodTest.fullWall...` r3): old `floodVisitedCells == 5508`. The right side is 2592 cells, left 2916; the `d=0 (+x)`/small-local-block choice should explore the right side, so a short-circuit should visit ~2592 cells (sequence may vary if heuristic changes; robust test asserts `2592 <= visited < 5508` and exact final sizes). `ownerBlockRelabels` should remain the smaller side's block count, same as today; record it from the baseline rather than hard-coding a number in the design. `ownerPagesReblocked`/`ownerCellsReblocked` are unchanged (reblock happens before).
  - 48³ room row-by-row wall (`SealEngineFastNegationTest.rowByRow...`): only the final cell splits; components are 46552 and 48668. A one-side short-circuit should visit roughly 46.5k–48.7k cells (one side) rather than 95220. The last placement must still be the only `splits==1`, all earlier placements remain no-split.
  - 200³ `door_close/shell200`: report baseline apply ≈1.76 ms, with flood ≈1.35 ms under old placement (`DEGRADATION.md` / docs/12 §2.5); reblock (1 page / 3,840 cells) and other phases are not removed by this optimization. Actual saving must be measured on the target harness; don't subtract unrelated rows. With a single side visited, `floodVisitedCells` should be roughly one side's cell total; `ownerAdjacencyNanos` may not halve on pages shared by both sides.
- **Balanced-wall caveat:** even with SS-CR, page adjacency rebuild scans all A cells of a page, and a page that contains both wall sides (e.g. 20³ room where right side spans all 8 non-empty pages) may still be rebuilt for C1. Cell/block visit counts halve, but `ownerAdjacencyNanos` and topology warmup may not. Measure `floodVisitedCells`, `ownerAdjacencyNanos`, `ownerFloodNanos`, `ownerWarmNanos` separately. If `C1` happens to be the larger side, commit's `keepC1` branch uses an O(#blocks) `gBlockHead` scan to move `R`; that still avoids rebuilding R's adjacency graph and scanning R's cells. The seed heuristic (smallest local block) is intended to make `C1` the smaller side but is not a guarantee.

### 8.2 Small tent split

A small pocket attached to a large group only through `v`; after removing `v`, `C1` = pocket (a few cells/blocks), `R` = huge group. With SS-CR, exploring the pocket seals it immediately; `|U| == 1` (or CRC if the huge side has several seeds) stops without touching the huge side. This is where the largest relative savings are expected; e.g. a 2×3×3 pocket (18 cells) attached to a 15³ room (3375 cells) requires ~18 visited cells instead of 3393. If `C1` is smaller/tie, commit moves only the 18-cell side, old gid stays on the huge room (matches existing base selection). If the seed choice ever picks the huge side, the result is still exact but savings vanish; the smallest-seed-block heuristic reduces that risk.

### 8.3 Four-way / multi-way junction

Already detailed in §2.1. Key expectations for a four-arm shape:
- `m = 4`; `C1` one arm; `|U| = 3`; CRC has 3 classes; no short-circuit; final `splits == 1`, `groupsAfter` increases by 3, four sizes sum to `survivors`; `twoWayShortCircuits == 0`; `floodVisitedCells == survivors` if all arms fully explored (with EFC-only) or `< survivors` only if a general k-way stop is added (not in this design). Do not assert `< survivors` for four-way under SS-CR.
- Six-way star is analogous (`m=6`); use as a stress test.

### 8.4 Fast-negation miss that is *not* a split (rollback)

On a fast-negation miss, the exact path still frequently proves no split. Existing all-seed DSU early stop (`classes <= 1`) is cheap; pure single-source SS-CR may explore further before it reaches the other seeds, potentially regressing these steps. Evidence that this class matters:
- `SealEngineFloodTest.multiComponentPage...` / `outOfPageNeighbourNeedsALocalPath...`: fast-negation misses but connected group.
- 48³ row-by-row wall: 2116 placements, 2107 hits, 9 misses; only the final miss is a true split. Existing 9 misses cost ~1 ms each (docs).
- `shell200` ordered per-block wall: 39,204 placements, 39,035 hits, 169 misses; 168 rollbacks + 1 true split (existing benchmark docs). Random-order walls have thousands of misses (e.g. `wall_perblock_build_rand/shell200` 4,970 misses), so rollback cost can dominate if single-source exploration is much larger than the old early stop.

**Mitigations for SS-CR:**

1. **Bounded all-seed probe (optional):** before SS-CR, run the existing multi-source DSU from all seeds for at most `B` popped blocks (e.g. start with `B = 64` block pops, tune on 48³/200³ ordered and random per-block walls). If all seeds connect within `B`, return `NO_SPLIT` using the old early-stop proof; if not, discard that traversal (fresh tokens; adjacency caches may remain warm) and run SS-CR. Exhausting `B` is never a split proof. This catches local page-boundary rollbacks cheaply while bounding probe overhead on real wall splits.
2. **Measure before committing to pure single-source:** run a small A/B on `door_close/shell200`, ordered/random per-block wall, and 48³ row wall; compare `floodRuns`, `floodVisitedCells`, `ownerFloodNanos`, total apply, and rollback step distribution. If rollback regression is visible, add probe budget or use MS-SC for cases where seeds appear locally connected.
3. Do not weaken `fastNegates` or treat a miss as a hit. The new short-circuit only replaces the true-split tail; it should not be counted in `fastNegated`/`fastNegationMisses`.

The probe is a performance knob only; exactness comes from §3–§4.

### 8.5 Tiny corridor and small groups

The existing 3-cell corridor is a perfect two-way EFC case: before removal, middle cell `v` has `F_in` = two opposite end cells disconnected in the page-local 26-shell ⇒ `fastNegates` misses; after reblock, tiny path has two seeds (the two end cells). `C1` is one singleton; `|U| = 1`; `TWO_WAY` with `C1` one cell and `R` the other. Visited = 1 rather than 2. The existing test expects `ownerBlockRelabels == 1`, `fallbackFloods == 1`, `sizes {1,1}`; those remain true. `floodVisitedCells` (not asserted in that test) drops from 2 to 1. For a tiny four-way cross, see §8.3: it must return four groups and `twoWayShortCircuits == 0`.

### 8.6 Boundary pages, F_in empty, complex pages

- A removed cell at a page boundary can have `F_in == ∅` (all face neighbours cross-page) or disconnected `F_in`; `fastNegates` always misses, so the exact path must handle it. Seeds are gathered across pages; after reblock, seed blocks may be in different pages; block adjacency rebuild handles cross-page edges. A two-way split with both sides on different pages should short-circuit; a no-split boundary case must not be misreported.
- Pages with many local components (`> MAX_MULTI_COMPONENTS = 8`, formerly `COMPLEX`) are ordinary block-graph nodes in Path B (`floodBlockGraph` visits them via `blockAdj`). The four-way large test should deliberately put the junction at a page corner to create multiple local components on the touched page; this is covered by the cross-page adjacency rebuild and any block is still an atomic ownership unit.
- The `m` seed list is global (all six directions), not page-restricted. Do not require `F_in` or a same-page seed in the new logic; that would miss valid boundary splits.

---

## 9. Test matrix (recommended)

The matrix distinguishes **tiny** (`survivors < 512`, cell path) from **large** (`>= 512`, block graph). "Short" means the new `twoWayShortCircuits` counter should increment; "full" means it must not. Always finish with `assertOk(e)` (`verify()` + oracle partition), invariant that every group's cells equal its blocks' cells, and sum of group sizes == `aCount()`.

| # | Area / shape | Action | Path | Required expectations |
|---:|---|---|---|---|
| 1 | Tiny 3-cell corridor (existing `SealEngineFloodTest.tinyGroupsUseCellLevelFallbackForSplit`, `SealEngineFastNegationTest` 3-cell corridor) | remove middle | tiny | `splits=1`, groups=2, sizes `{1,1}`, `fallbackFloods=1`, `twoWayShortCircuits=1`, `ownerBlockRelabels=1`, `fastNegated=0`, `fastNegationMisses=1`; visited cells `=1` (or at least `< survivors`) |
| 2 | Tiny 5-cell plus / cross (centre + four face neighbours) | remove centre | tiny | fastNegates miss; `splits=1`, groups=4, sizes `{1,1,1,1}`, `twoWayShortCircuits=0`, `fallbackFloods=1`; full visited = 4; must **not** report 2 |
| 3 | Tiny 7-cell 6-arm star | remove centre | tiny | groups=6, `twoWayShortCircuits=0`, exact sizes all 1 |
| 4 | Tiny two seeds per side: 2D "checker" around centre (A = centre + `(±1,0)`, `(0,±1)` with bridges at `(-1,-1)` and `(+1,+1)`; walls elsewhere) | remove centre | tiny | With tiny CRC implemented: `twoWayShortCircuits=1`; with EFC-only (v1 tiny first cut): exact groups=2, sizes `{3,3}`, `twoWayShortCircuits=0` (full enumeration). Never 3/4. |
| 5 | Large 20³ room: full wall plane in one batch (324 removals) | batch placement | large | **not eligible**: no short-circuit, `floodVisitedCells=5508`, `twoWayShortCircuits=0`; existing test unchanged |
| 6 | Large 20³ room: open door then close single cell (10,5,5) (existing `fullWall...` r3 / `TwoLevelOwnershipTest` close) | remove 1 | large | `splits=1`, groups=2, sizes `{2592,2916}`, `twoWayShortCircuits=1`; visited `< 5508` and equals one side before engine overhead (robust assertion: `2592 <= visited < 5508`); `ownerBlockRelabels` unchanged (smaller side blocks); `ownerPagesReblocked=1`; old gid on largest; both pages/topology/ownership valid |
| 7 | Large 48³ room row-by-row wall (existing `rowByRowSingleCellWallBuild...`) | 2116 single placements | large | only final placement split; `fastNegated=2107`, `fastNegationMisses=9`, `floodRuns=9`; final `splits=1`, `twoWayShortCircuits=1`; earlier misses `twoWayShortCircuits=0`; visited at final `< 95,220`; final sizes `{46,552, 48,668}`; no rollback misclassification |
| 8 | Large 48³ no-split fast-negation miss (boundary corner before closure, existing test) | single placement | large | `splits=0`, `groupsAfter=1`, `twoWayShortCircuits=0`, `floodRuns=1`; exactly one group remains; no false split |
| 9 | Large small-tent, pocket at `+x`: 32³ all barriers except main room `x=1..15,y=1..15,z=1..15` (3375), `v=(16,8,8)`, pocket `x=17..18,y=7..9,z=7..9` (18) | remove `v` | large | `m=2`; seed heuristic picks pocket; `twoWayShortCircuits=1`, `splits=1`, sizes `{18,3375}`, groups=2; visited ≈18 (not 3393); old gid on 3375; `ownerBlockRelabels` pocket blocks only; `assertOwnershipExact` |
| 10 | Large equal-size 33³ page-boundary wall (geometry in §9.2; another useful variant is reversing the tent, though the smallest-block heuristic still picks the pocket) | remove `v` | large | Exercise `c1Size >= rSize` branch (`keepC1`): old gid stays on larger/tied `C1`, `R` blocks moved by `gBlockHead` scan; same final sizes/partition; `ownerBlockRelabels` equals smaller/tie R blocks; no R adjacency needed; `assertOwnershipExact` |
| 11 | Large four-way cross at page corner: 64³ all barriers except `v=(32,32,32)`, four 8-cell corridors to 7³ rooms: +x `(33..40,32,32)` + room `x41..47,y27..33,z27..33`; -x `(24..31,32,32)` + `x17..23,...`; +z `(32,32,33..40)` + `x27..33,y27..33,z41..47`; -z `(32,32,24..31)` + room `z17..23` | remove `v` | large | 4 components sizes `{351,351,351,351}` (or use asymmetric rooms); `fastNegationMisses=1`, `splits=1`, groups=4, `twoWayShortCircuits=0`; visited all survivors for SS-CR; `assertOwnershipExact`; cross-page adjacency/complex page exercised. **Critical four-way regression test.** |
| 12 | Large multi-seed remainder / CRC: two-lobed shape where `U` has ≥2 seed blocks and both sides are >512; e.g. two rooms connected through a 2×2 checker junction around `v` (tests either CRC or EFC depending chosen seed) | remove `v` | large | final 2 groups, `twoWayShortCircuits=1`; if chosen `s0` leaves U-count >= 2, CRC must union before any stop; if `s0` side contains all but one, EFC fires; assert exact sizes and not wrong 4-way. Add a direct white-box/helper test for CRC branch if seed heuristic hides it. |
| 13 | Large page-boundary no-split with `F_out` needing a detour outside the 26-shell (existing `outOfPageNeighbourNeedsALocalPathBackIntoThe26Shell`, first half) | single remove | large | `splits=0`, `twoWayShortCircuits=0`, `floodRuns=1`; second half with bridge fast-negates (`floodRuns=0`); preserve |
| 14 | Complex/multi-component page (`archiveStressMap`, existing `complexPage...` / `tinyAndComplexShapes...`) | two-cell removal (existing) + a single-cell case that genuinely splits | large | multi-cell path unchanged (`twoWayShortCircuits=0`); single-cell split exact; complex page still reported visited; no per-cell block splitting |
| 15 | Fast-negation toggle differential: small random rooms + custom cross/tent shapes, `setFastNegationEnabled(false)` vs true, and new shortcut on vs off | random batches | both | same final partition/sizes for all; `fastNegated/fastNegationMisses` only when enabled; true splits use `twoWayShortCircuits=1` regardless of fast-negation setting (on the exact path) |
| 16 | Multi-group mixed batch: one group single-cell true split, another group single-cell rollback/no-split or fast-negated, plus one A+ opening | mixed | both | per-group decisions correct; token/state reset between floods; `splits=1`; `fastNegated`/`twoWayShortCircuits` independent; `groupsAfter`/sizes exact |
| 17 | Tie/equal lobes: symmetric two-way split with the equal 33³ geometry under both seed-selection orders (or with the smallest-block heuristic disabled for the test) | remove `v` | large | `splits=1`, sizes equal; old gid goes to the first component (C1 on tie) per commit rule; `ownerBlockRelabels` = one side's blocks; partition exact; document/confirm gid behavior |
| 18 | Edge/domain: 2×2×2 A corner, `m<6`, page-edge/corner, map boundary, near-empty group (`survivors=1`), group becomes empty | single removals | both | no false split; `m=0/1` fallback/early no-split as appropriate; empty group handled before; `verify` |
| 19 | Repeated split→merge→split cycles (existing `TwoLevelOwnershipTest` wall/door cycles) + `ownerBlocks/ownerPages` checks | alternating | large | short-circuit uses fresh/rebuilt adjacency after A+; ownership exact each cycle; `twoWayShortCircuits` increments on closes, not opens; `hasDirtyTopology` may remain true for unvisited pages—don't assert full warm |
| 20 | Token-wrap / state white-box (if feasible with package-private helpers or targeted test) | force `floodToken` near `Integer.MAX_VALUE` and run split | large | both `pageFloodToken` and `blockFloodStamp`/`splitC1Stamp` reset; no stale marks; exact result; no exception |
| 21 | Performance A/B (not in this task): 48³ row wall, 20³ door close, `shell200` door close, `shell200` ordered/random per-block wall, small-tent microbench | measure | both | `twoWayShortCircuits>0` on true splits; `floodVisitedCells` reduced; no rollback regression (tune bounded probe); `ownerAdjacencyNanos`/`ownerFloodNanos` separated; no change to `apply` placement scan |

### 9.1 Existing assertions that will need deliberate updates

- `SealEngineFloodTest.fullWallSplitsLargeGroupThenDoorMergesItBack` line 258: `assertEquals(5508, r3.floodVisitedCells, "true split visits every survivor")`. Under short-circuit, r3 visits one side (~2592 with the current +x/small-block choice); change to an invariant such as `assertTrue(r3.floodVisitedCells > 0 && r3.floodVisitedCells < 5508)` (or exact side count once seed choice is fixed) and add `assertEquals(1, r3.twoWayShortCircuits)`. Keep line 226 for the **multi-cell** first wall at 5508.
- `SealEngineFastNegationTest.rowByRowSingleCellWallBuild...`: `misses == floods` stays; add final `twoWayShortCircuits==1`, ensure earlier misses do not short-circuit into a split; its `hits >= 95%` and sizes stay. If a bounded probe is added, `floodVisitedCells` for earlier misses may change but `floodRuns` remains 1.
- `TwoLevelOwnershipTest.wallSplitDoorCyclesAndWallRestoreKeepOwnershipExact`: `ownerBlockRelabels > 0 && < ownerBlocks` still holds; close cycles may increment `twoWayShortCircuits`; `assertOwnershipExact` must pass in both `keepC1` and `else` branches.
- `SealEngineFloodTest.deferredTopologySettleRebuildsDirtyPages` and other `hasDirtyTopology` assertions: only affected if they run a short-circuit split; full no-split paths still warm visited pages. Add explicit docs/tests for lazy remainder pages if desired.
- Any benchmark JSON/CSV schema: add `twoWayShortCircuits` column only if lead wants it in reports; old readers should tolerate missing/0. Do not rename existing fields; `floodVisitedCells` semantics are now "actually popped" consistently for both full and short paths (it already was "visited", just previously full for true splits).

### 9.2 Small-tent / four-way test construction notes

- **Tiny cross:** all barriers except `v=(8,8,8)` and its four face neighbours in one plane; then remove `v` via `EngineChange.barrier`. Use a domain large enough that the four neighbour cells are not adjacent to each other through other A cells (all other cells barriers). This is a 5-cell group pre-removal; after removal four singleton groups. `fastNegates` fails because the four in-page `F_in` cells are disconnected in the 6-neighbour shell (the centre is gone). This forces `floodTiny`.
- **Large cross at page corner:** the 64³ geometry in row 11 has 1404 survivors, all four rooms >128 cells; seeds span multiple pages and the touched page has multiple local blocks after centre removal; `v` at `(32,32,32)` is at a 16-page corner (`16*2`). It forces block graph via `TINY_GROUP_CELLS=512`, exercises lazy adjacency across pages and the "complex page" path, and is the key four-way regression. Verify page-local block count/large-group routing (pre-removal group 1405 > 512, survivors 1404).
- **Small tent:** the 32³ geometry in row 9 uses `v=(16,8,8)` on a page face (`x=16` local 0 in page 1); `F_in` contains only the pocket `+x` neighbour, `F_out` contains the main-room `-x` neighbour, but no shell path bridges them, so `fastNegates` misses while the true split is exactly 2. The equal-lobe wall below tests the `keepC1` branch; reversing the tent is still a useful correctness variant, but the smallest-block heuristic will also prefer the pocket there.
- **Equal lobes:** 33³ domain, fill all barrier except a room `x=1..15` and `x=17..31`, `y=z=1..31`, and the door `(16,16,16)`; pre-removal one group of 28,831 A cells; removal splits into two 14,415-cell halves. Both seed blocks local size 3840 (page quarter) on the x=16 plane; tie handling and `keepC1` branch are exercised. (Build via loops in a test; no production code change needed.)
- **Multi-seed remainder:** a 2D checker around `v`: A = `v`, `(±1,0)`, `(0,±1)`, `(-1,-1)` bridge, `(+1,+1)` bridge (2D plane; walls elsewhere). After removing `v`, `A` and `B` each have 3 cells and 2 of `v`'s face neighbours; tiny CRC/EFC semantics are easy to see. For a large version, attach large rooms to the two bridge cells (using a wall-separated lobe outside the local 2×2 pattern); keep `v` as the only cross-connection. Assert exact group sizes, not which phase fired.

---

## 10. Bottom line for the implementer

- Implement **SS-CR** first for the large path and **seed-driven EFC** for the tiny path; add the `twoWay` outcome and the commit helper before touching optimization counters.
- Keep `fastNegates` untouched as the first (stronger) no-split witness; short-circuit only on its misses/exact path. Keep multi-cell and existing full-flood fallbacks untouched.
- The proof obligation is small and absolute: **every component contains a seed; a completed component with exactly one seed outside is a two-way proof; otherwise only a proven connected remainder (DSU) or continued exact exploration is allowed.** Never use geometry, size fraction, boundary contact, or "first component done" alone.
- Preserve the current no-split early-stop economics with either MS-SC or a bounded all-seed probe; measure ordered/random per-block wall cases. For a balanced huge wall cut, SS-CR is the variant that saves real work; MS-SC mainly helps tents/asymmetric splits.
- Update the exact single-cell `floodVisitedCells` assertion(s), add `twoWayShortCircuits`, and add the tiny/large cross, tent, tie, CRC/multi-seed, no-split rollback, and repeated-cycle tests in §9. Four-way must stay exactly four; anything less is a correctness bug.
