# Page-level `c(p)` aggregation and per-group boundary pruning (design note)

Task: `task-14` (read-only design). Repo: `starbeam` at `HEAD 842cf93`
(`perf(isOpen): add local isOpen-split benchmark and results`). No production file is
modified and no benchmark is run by this task.

Primary sources (line numbers are for `842cf93`):

- `starbeam-engine/src/main/java/dev/starbeam/engine/AIndex.java` (344 lines)
- `starbeam-engine/src/main/java/dev/starbeam/engine/SealEngine.java` (4473 lines)
- `starbeam-engine/src/main/java/dev/starbeam/engine/PageBlocks.java`, `PageTopology.java`
- Measured baseline: `benchmark-suite/results/v1.1/isopen-split/REPORT.md` (section 2, 3, 4)

---

## 0. TL;DR recommendation

1. **Do not make a group-agnostic per-page sum the verdict.** A 16^3 page can hold blocks
   owned by several groups. `pageSum[P] > 0` then says nothing about group `g`: another
   group's boundary cell keeps the page sum positive while `g` is SEALED
   (counterexample in section 2.3). The correct unit is the **ownership block**
   (`PageBlocks`: one 6-connected local component of one page, owned by exactly one group).
   Blocks are already page-local, so a page with one local component is exactly "one page
   aggregate"; a multi-component page is the sum of its blocks.
2. Maintain on every live block two integers:
   - `blockContribSum[b]` = sum of currently *known* `c(p)` for `p in blockCells[b]`, and
   - `blockUnknown[b]` = number of cells of the block whose `c(p)` is not known (or, for a
     sparse-page block, a whole-block unknown flag: `size` or `0`).
   A block is **OPEN evidence** iff `blockContribSum[b] > 0` (valid even if some cells are
   still unknown, because `c >= 0`), **certified ZERO** iff `sum == 0 && unknown == 0`, and
   **unsettled** iff `sum == 0 && unknown > 0`.
3. Per group `g` maintain:
   - `gOpenBlockCount[g]` = number of blocks owned by `g` with `sum > 0`; `> 0` answers
     `isOpen(g) == true` in O(1);
   - an intrusive doubly linked list of the group's **unsettled blocks**
     (`gDirtyHead[g]/gDirtyTail[g]`, per-block `blockDirtyPrev/Next` and `blockDirtyListed`).
   `isOpen(g)` only has to process that list. Certified-zero blocks are never listed and are
   never touched again until an invalidation reaches one of their cells. With both empty and
   `gOpenBlockCount == 0`, every block of `g` is certified zero, so the group is SEALED in
   O(1) without scanning members.
4. **Lazy `c(p)` is preserved**: `c(p)` is still computed only when `isOpen`/recompute needs
   it. The per-cell dense cache `contribDense` remains, and is what makes invalidation O(1)
   per affected cell: subtracting the old cached `c(p)` from `blockContribSum` and adding one
   to `blockUnknown`. When `isOpen` computes an unknown cell it updates the block counters in
   the same step. There is no eager per-edit B scan and no `boundaryOf`.
5. **Ownership changes do not invalidate aggregate values.** Splits only re-own whole blocks
   (transfer counts/list membership); merges add counts and splice dirty lists; reblock
   creates new blocks that start unsettled (or derive their aggregate from the surviving
   per-cell `c` cache in O(block cells), no `contribution` calls). `reblockAll`/rebuild/import
   reset everything.
6. The design is independent of `openValid/openFlag`. Those existing caches keep their
   semantics and remain the outer fast path. Aggregates may be stale while `openValid[g]` is
   true; they are repaired lazily by the next `isOpen` after `openValid[g]` is cleared.

The rest of this note gives the exact invariants, every update site, correctness argument,
sparse-page handling, memory/worst-case cost, stale-pointer checklist and a test plan.

---

## 1. What the current code does (facts used by the design)

### 1.1 Per-cell `c(p)` cache

- `AIndex` stores A as `(blockId << 32) | indexInBlock` (`AIndex.java:6-24, 283-294`).
- Dense page: `dense[page] = long[4096]`, `contribDense[page] = byte[4096]`; promoted when
  `pageCount >= PROMOTE_THRESHOLD == 24` (`AIndex.java:27-33, 191-193, 196-222`). A page is
  demoted only when it becomes empty (`AIndex.java:241-245`), so a page that was never
  promoted ("sparse page") has at most 23 A cells.
- `getContrib(p)` is `-1` for sparse pages, otherwise `contribDense[page][local]` (0..6 or
  -1 unknown) (`AIndex.java:106-114`). `setContrib`/`invalidateContrib` are no-ops for sparse
  pages (`AIndex.java:116-130`). `promote` fills a fresh `-1` cache, so existing cached
  values on that page are dropped.
- `remove(p)` clears the dense `contribDense` slot of the removed cell
  (`AIndex.java:234-237`); a swap-moved survivor keeps its c slot because the cache is keyed
  by physical local position, not by block index.

### 1.2 `c(p)` and `isOpen`

- `contribution(p)` (`SealEngine.java:1540-1558`) counts the six neighbours `n`:
  `n < 0` (outside the domain) -> +1; `n` in A -> +0; non-A and `map.isPassable(n)` -> +1;
  otherwise (barrier) -> +0. Thus `c(p) in [0,6]` and
  `c(p) > 0` iff some cell of the open boundary `B_G = N6(A_G) \ A_G` is passable or outside
  the domain.
- `isOpen(g)` (`SealEngine.java:1510-1538`):
  `openValid[g]` -> cached `openFlag[g]`; otherwise walk every block of `g` (`gBlockHead`,
  `blockNext`) and every cell of every block, using cached `c` or computing and caching it;
  return `true` at the first `c > 0`, else scan the whole group and cache `false`.
- `g -> block list` is `gBlockHead/gBlockTail`, intrusive through `blockNext/blockPrev`
  (`SealEngine.java:142-152, 383-413`). `blockOwner[b]` is the group; `blockPage[b]` the
  page; `blockCells[b]` the cell list (`SealEngine.java:165-188`).
- `boundaryOf(g)` (`SealEngine.java:1567-1617`) is a full materialisation of B and is not on
  the `isOpen` path.

### 1.3 Invalidation

- `applyChanges` first invalidates `openValid` for the groups in
  `S_aff = {toggles, plus, minus} U N6(...)` (`SealEngine.java:2050-2075`), then calls
  `invalidateContribAround(p)` for every `p` in toggles/plus/minus
  (`SealEngine.java:2077-2086`), and only then mutates A: `removeA` followed by `addA`
  (`SealEngine.java:2090-2097`).
- `invalidateContribAround(p)` (`SealEngine.java:2209-2217`) invalidates `p` and its six
  in-domain neighbours: exactly the cells whose `c` can depend on `p`'s A membership or map
  class. This happens **before** any `a.remove`/`a.put` of the batch.
- `removeA`: each removed cell is detached from its block (swap-remove) with
  `a.remove(p)` and the moved survivor is retagged (`SealEngine.java:2275-2286`). Pages that
  lost cells through a normal removal are re-partitioned by `reblockPages`
  (`SealEngine.java:2326-2335, 634-723`). The fast-negation path keeps the old block(s) and
  only decrements `PageBlocks.aCount` (`SealEngine.java:2336-2350`).
- Splits re-own **whole blocks** (`SealEngine.java:2400-2444`), merges splice block lists and
  re-point `blockOwner` (`SealEngine.java:3067-3097`); neither changes any cell's `c`.
- `addA` creates new groups, merges contacted groups, then `incrementalPageAdd` folds new
  cells into page blocks: pure append to a survivor, union-by-size absorb of old blocks, or
  all-new blocks (`SealEngine.java:2892-3016, 772-1004`). Temp flat blocks are freed at the
  end (`SealEngine.java:3011-3015`).
- Baseline rebuild `rebuildIndexFromMap` (`SealEngine.java:1659-1692`) clears A, resets
  ownership, builds components with `a.put` and `a.setContrib` (`SealEngine.java:1694-1779`),
  then `reblockAllPagesFromRawGroups` (`SealEngine.java:1012-1089`). Archive import commits
  after validation, clears `openValid`, and calls the same `reblockAll...`
  (`SealEngine.java:4095-4121`). `resetOwnershipTables` (`SealEngine.java:1092-1110`) is the
  single reset point for block tables.

### 1.4 Cost evidence (from `isopen-split/REPORT.md`)

- Cold `isOpen` scans all members: shell200 ~7.76M cells -> **25.2-29.9 ms per call**; in
  `wall_perblock_destroy` every one of 39,204 steps invalidates the one huge group's verdict:
  `isOpen` total **1,223.26 s**, p50 **27.14 ms**, while `apply` total is 1.27 s (99.9 % of
  `total`). Cached/hot `isOpen` is **0.0002-0.0005 ms** (cache hit path).
- `boundaryOf` materialising the full B is 150-170 ms per group: 5-6x slower than cold
  `isOpen`; it should stay off the verdict path.
- shell64 per-block outer shell: `isOpen` total 1,265.5 ms / 1,233.5 ms over 23,064 steps
  (77.6 % / 55.4 % of `total`).
- Therefore the target is: after a local A change, an invalidated verdict must be
  re-established from **the affected cells/blocks only**, not from all |g| cells.

---

## 2. Correctness predicate and why a plain page total is not enough

### 2.1 Definitions

- For a live group `g`: `OPEN(g) <=> exists p in A_g with c(p) > 0`
  `<=> exists passable/outside cell in B_g`.
- For a page `P`: `A(P)` = A cells on P. `PageBlocks.blockIds` partitions `A(P)` into local
  6-connected components; every block `b` has one owner `blockOwner[b] = g` and one page
  `blockPage[b] = P`.
- For a page `P` and group `g`:
  `C(g,P) = sum over b: blockOwner[b]=g, blockPage[b]=P of (sum over p in blockCells[b] of c(p))`.
  Since all `c >= 0`: `OPEN(g) <=> exists P with C(g,P) > 0`.
- A **boundary page of g** is a page `P` with `C(g,P) > 0`.
- The group-agnostic page total is `S(P) = sum over all p in A(P) of c(p) = sum over g C(g,P)`.

### 2.2 Page aggregate is safe only if the page is single-owner

If `P` has exactly one block and `blockOwner == g` then `S(P) = C(g,P)`. That is the common
large-group case, and the recommended block aggregate reproduces it exactly. But in general
a page can be split among several groups (and one group can own several blocks on the same
page, connected only outside P). Then `S(P) > 0` is not a group verdict.

### 2.3 Counterexample for a page-level check (must be a regression test)

Page `P` contains two blocks separated by barrier cells:

- block `b_g`, owner `g`, all its A cells surrounded only by A/barrier cells -> all `c = 0`;
- block `b_h`, owner `h`, has at least one non-A passable neighbour -> some `c > 0`.

Then `S(P) > 0` and `C(h,P) > 0`, but `C(g,P) = 0` and `g` is SEALED. Any `isOpen(g)` that
returns `OPEN` on `S(P) > 0` is wrong. A group-agnostic page count / page sum may only be
used as a **pruning hint** ("this page cannot make any group open"); it can never answer a
positive verdict for a specific group. The block aggregate is group-tagged by
`blockOwner`, so it is exact for both directions.

### 2.4 What the per-block aggregate must certify

For a block `b` of group `g`:

| block state | condition | meaning for g |
|---|---|---|
| OPEN evidence | `blockContribSum[b] > 0` | at least one known cell has `c > 0` -> `g` is OPEN |
| certified ZERO | `sum == 0 && unknown == 0` | every cell of b has current `c == 0` |
| unsettled | `sum == 0 && unknown > 0` | may still hide a positive cell; must be computed before SEALED can be claimed |

Because `c >= 0`, a positive partial sum is already conclusive; only the zero direction needs
all cells known. That asymmetry is what makes lazy computation + dirty lists cheap.

---

## 3. Recommended data structures

All new state lives in `SealEngine` next to the block table (`SealEngine.java:165-188`),
because blocks and owners are engine concepts; `AIndex` stays the c/`A` table and gains only
a promotion callback.

### 3.1 Fields

```java
// in SealEngine, beside the block table (around lines 165-188), sized with blockNextId
private int[] blockContribSum   = new int[256];      // sum of known c(p) of this block
private int[] blockUnknown      = new int[256];      // #cells of block whose c is not included
private int[] blockDirtyPrev    = new int[256];      // intrusive unsettled-block list, -1 = none
private int[] blockDirtyNext    = new int[256];
private boolean[] blockDirtyListed = new boolean[256];

// in SealEngine, beside the group table (around lines 142-152), sized with gSize
private int[] gOpenBlockCount   = new int[64];       // #owned blocks with sum > 0
private int[] gDirtyHead        = new int[64];       // unsettled blocks of g; -1 = empty
private int[] gDirtyTail        = new int[64];

// optional metrics (diagnostics/benchmarks only)
private long blockAggRebuilds, blockAggCellsComputed, isOpenOpenEvidenceHits;
```

Initialisation: constructor fills `blockDirtyPrev/Next` with `-1` and `gDirtyHead/Tail` with
`-1`; `ensureBlockCapacity` (`SealEngine.java:328-346`) copies the five block arrays and
fills the new range's `Prev/Next` with `-1`; `ensureGroupCapacity`
(`SealEngine.java:314-326`) copies the three group arrays and fills new `gDirtyHead/Tail`
with `-1`; `allocGroupId` (`SealEngine.java:348-357`) resets
`gOpenBlockCount[id]=0, gDirtyHead[id]=gDirtyTail[id]=-1` for every newly allocated id (this
also covers split-created and reused ids). `resetOwnershipTables` resets every
`b < blockNextId` block field (`sum=0, unknown=0, prev/next=-1, listed=false`) and every
group field, in addition to its existing work (`SealEngine.java:1092-1110`).

`int` is enough: `blockContribSum <= 6 * 4096 = 24576`; `blockUnknown <= 4096`;
`gOpenBlockCount <= #blocks`.

### 3.2 Exact invariants

Write `cells(b)` for `blockCells[b]`. For every live block `b` (owner `g = blockOwner[b]`,
page `P = blockPage[b]`):

- **I1 (dense aggregate).** If `P >= 0` and `a.densePage(P) != null`:
  `blockUnknown[b] == |{p in cells(b) : a.getContrib(p) == -1}|` and
  `blockContribSum[b] == sum of a.getContrib(p) over p in cells(b) with a.getContrib(p) >= 0`.
- **I2 (sparse aggregate).** If `P < 0` (temp block) or `a.densePage(P) == null`:
  either `blockUnknown[b] == |cells(b)| && blockContribSum[b] == 0` (not cached), or
  `blockUnknown[b] == 0 && blockContribSum[b] == sum of current c(p)` (whole-block cached).
  In either case `sum > 0` is valid open evidence and `unknown == 0 && sum == 0` certifies
  zero.
- **I3 (dirty list membership).** `blockDirtyListed[b]` is true iff `g >= 0`,
  `blockContribSum[b] == 0 && blockUnknown[b] > 0`, and `b` is linked exactly once in the
  list `gDirtyHead[g]/gDirtyTail[g]`, with `blockDirtyPrev/Next` consistent and every node
  live and owned by `g`.
- **I4 (open-block count).** `gOpenBlockCount[g] == |{b : live, blockOwner[b] == g,
  blockContribSum[b] > 0}|`.
- **I5 (partition).** Every live block of `g` is exactly one of: OPEN evidence (`sum > 0`,
  not listed), certified ZERO (`sum == 0 && unknown == 0`, not listed), unsettled
  (`sum == 0 && unknown > 0`, listed). Hence:
  `gDirtyHead[g] == -1 && gOpenBlockCount[g] == 0` <=> every block of `g` is certified ZERO
  <=> every cell of `g` has `c == 0` <=> `g` is SEALED.
- **I6 (group flags independent).** `openValid/openFlag` are not part of I1-I5. `openValid[g]`
  true means the cached verdict is authoritative for the current state; aggregate counters
  may be stale, but the structural invariants I1-I5 must still hold. `isOpen` never reads
  aggregates when `openValid[g]` is true.
- **I7 (structural).** For each group `g`: `gOpenBlockCount[g]`, `gDirtyHead/Tail` are reset
  to 0/-1/-1 on `freeGroup` (assert empty), on merge the absorbed group's count is added to
  the base and its dirty list is spliced, on split moved blocks are transferred exactly once,
  on `freeBlock` any count/dirty membership is removed before the id is recycled.

Relation to pages:
`C(g,P) = sum over b owned by g on P of blockContribSum[b]` is exact whenever every such
block has `unknown == 0`; if a block is partially known with `sum > 0`, `C(g,P) > 0` is
already proven (lower bound); if any block is unsettled and all sums are 0, `C` is unknown.
`gOpenBlockCount[g] > 0 <=> g has at least one boundary page`.

### 3.3 Why "sum + unknown" instead of a boolean validity bit

A whole-block `valid` bit (invalidate on any affected cell, recompute all cells on next
`isOpen`) is simpler but makes every single-cell edit in a 4096-cell block recompute 4096
`contribution()` calls (6 map/A probes each). In `wall_perblock_destroy` every step touches
the huge group and a dense page; that is hundreds of millions of probes. With the per-cell
cache plus `sum/unknown`, an invalidation is O(1) per changed cell, and a later block rebuild
reads the surviving cached `c` values for unaffected cells and calls `contribution()` only
for cells whose cache slot is `-1`. The extra cost is two ints and the dirty-list links.

---

## 4. Maintenance rules and exact hook points

### 4.1 One funnel: `setBlockAggregate`

Every change to a block's aggregate goes through one helper, which maintains I3/I4
automatically:

```java
private void setBlockAggregate(int b, int sum, int unknown) {
    int owner = blockOwner[b];                 // valid before any owner rewrite
    boolean wasOpen = blockContribSum[b] > 0;
    blockContribSum[b] = sum;
    blockUnknown[b] = unknown;
    if (owner < 0) return;                     // temp/unowned: no lists
    boolean nowOpen = sum > 0;
    if (wasOpen != nowOpen) gOpenBlockCount[owner] += nowOpen ? 1 : -1;
    boolean shouldList = !nowOpen && unknown > 0;
    if (shouldList && !blockDirtyListed[b]) addDirtyBlock(owner, b);
    else if (!shouldList && blockDirtyListed[b]) removeDirtyBlock(owner, b);
}
```

`addDirtyBlock(g,b)` appends at `gDirtyTail[g]` and sets prev/next/listed;
`removeDirtyBlock(g,b)` unlinks in O(1) and clears prev/next/listed (the block's owner must
still be `g`). `sum` is always non-negative by construction (see below for the removed-cell
accounting).

Two other helpers, both funnel through `setBlockAggregate`:

```java
/** Re-derive sum/unknown from the per-cell c cache after a structural cell change.
 *  Sparse/temp pages have no cache, so the whole-block cache is dropped to (0, size). */
private void refreshBlockAggregate(int b) {
    LongList m = blockCells[b];
    int page = blockPage[b];
    if (page >= 0 && a.densePage(page) != null) {
        int sum = 0, unknown = 0;
        long[] raw = m.raw();
        for (int i = 0, n = m.size(); i < n; i++) {
            int c = a.getContrib(raw[i]);
            if (c < 0) unknown++; else sum += c;
        }
        setBlockAggregate(b, sum, unknown);
    } else {
        setBlockAggregate(b, 0, m.size());
    }
}

/** Make every cell's c known and set the exact aggregate (used by isOpen on an unsettled block). */
private void recomputeBlockAggregate(int b) {
    LongList m = blockCells[b];
    long[] raw = m.raw();
    int n = m.size();
    int sum = 0;
    int page = blockPage[b];
    if (page >= 0 && a.densePage(page) != null) {
        for (int i = 0; i < n; i++) {
            long p = raw[i];
            int c = a.getContrib(p);
            if (c < 0) {
                c = contribution(p);
                a.setContrib(p, c);
                blockAggCellsComputed++;
            }
            sum += c;
        }
    } else {
        for (int i = 0; i < n; i++) sum += contribution(raw[i]);
    }
    blockAggRebuilds++;
    setBlockAggregate(b, sum, 0);
}
```

Notes:
- `recomputeBlockAggregate` does **not** early-exit on the first positive cell. That keeps
  I1 exact (every cell processed, `unknown = 0`, `sum` = true sum). A full pass over the
  block's cells is cheap: for unchanged cells it is one byte-array read via `getContrib`; only
  `-1` slots call `contribution()`. An early-exit optimisation would have to invalidate the
  unprocessed cells' c slots (or track a separate "partial sum" state) to preserve I1; not
  required for the first implementation.
- `refreshBlockAggregate` reuses surviving c values after reblock/append. It is O(block
  cells) array reads, no `contribution()` calls unless the cache was missing. Sparse blocks
  are O(1).

### 4.2 Invalidation of `c(p)`: O(1) per affected A cell

Replace the body of `invalidateContribAround` (`SealEngine.java:2209-2217`) so that each
of the seven positions `p, neighbor(p,0..5)` goes through:

```java
private void invalidateCellContribution(long q) {
    long v = a.get(q, MISSING);
    if (v == MISSING) return;                  // not an A cell: no c, no block
    int b = tagOf(v);
    if (b < 0 || b >= blockNextId || blockCells[b] == null) return; // defensive
    int page = blockPage[b];
    if (page >= 0 && a.densePage(page) != null) {
        int old = a.getContrib(q);
        if (old < 0) return;                   // already unknown: counters already exclude it
        a.invalidateContrib(q);                // -1
        setBlockAggregate(b, blockContribSum[b] - old, blockUnknown[b] + 1);
    } else {
        a.invalidateContrib(q);                // no-op on sparse pages
        refreshBlockAggregate(b);              // drop whole-block sparse cache -> (0, size)
    }
}
```

and `invalidateContribAround(p)` becomes:
```java
invalidateCellContribution(p);
for (int d = 0; d < 6; d++) {
    long q = neighbor(p, d);
    if (q >= 0) invalidateCellContribution(q);
}
```

Why this is complete: `c(x)` is a function of A membership of `x` and its six neighbours and
of the map class (passable/barrier) of those neighbours. In `applyChanges` every changed
cell belongs to `{toggles, plus, minus}`, so any `x` whose c can change lies in their
closed 6-neighbourhood, which is exactly what the existing `invalidateContribAround` loops
cover (`SealEngine.java:2077-2086`). The new helper invalidates the same set; only the
bookkeeping of the cached value is added.

**Ordering rule (important):** calls happen after the map has been mutated and the
`openValid` flags cleared, but **before** any `a.remove/a.put` in `removeA/addA`
(`SealEngine.java:2077-2097`). At that moment every old A cell is still resolvable to its
old block, so the old `c` can be subtracted from the right aggregate and the removed cell's
unknown slot is accounted for. Do not move invalidation after `removeA`/`addA`; then
removed cells would be `MISSING` and the aggregate would not match the detach bookkeeping in
4.3.

### 4.3 New A / removed A / neighbour changes

**New block** (`newBlock`, `SealEngine.java:419-438`):
```java
blockContribSum[id] = 0; blockUnknown[id] = 0;
blockDirtyPrev[id] = blockDirtyNext[id] = -1; blockDirtyListed[id] = false;
// ... existing owner/page/cells setup ...
if (owner >= 0) {
    appendBlockToGroup(owner, id);
    refreshBlockAggregate(id);     // dense: derives sum/unknown from surviving c cache;
                                   // all-new cells have c == -1; temp page -> (0, size)
}
```
For an all-new dense block created for freshly added cells, `refreshBlockAggregate` sees all
`c == -1` -> `(0, n)` and lists it. For blocks created by `reblockPages` (cells already A,
surviving c cache) it may immediately classify a block as ZERO or OPEN evidence without any
`contribution()` call; this is both correct and a nice bonus. For a temp flat block
(`page == -1`, `createGroupFromCells` before its cells are `a.put`) it starts `(0, n)`.

**Removed cell** (`removeA`, `SealEngine.java:2275-2286`): after the existing
`a.remove(p)` (and the swap-move retag for the survivor), adjust the old block:
```java
int u = blockUnknown[b];
if (u > 0) setBlockAggregate(b, blockContribSum[b], u - 1);
```
Justification: invalidation already made the removed cell's c slot `-1` and incremented
`unknown` by one if it was known (if it was already unknown it was already counted). The
cell is then detached, so the number of unknown cells in the block decreases by exactly one:
`unknown++` then `unknown--` for a formerly-known cell, or no change then `unknown--` for a
formerly-unknown cell. `sum` was already reduced by the old c in invalidation (or excluded
already if unknown), and no other cell's c changed by the detach.

This one line also keeps the fast-negation path (`SealEngine.java:2336-2350`, block survives
without re-partition) exact. For a sparse block, invalidation reset it to `(0, size_old)`,
and this decrement gives `(0, size_new)`; it will be recomputed whole on the next need.

**Ordinary removals:** touched pages go through `reblockPages`; old blocks are freed by
`freeBlock`, new blocks are created via `newBlock` + `refreshBlockAggregate`. Any temporary
aggregate adjustments on the old blocks are discarded with them. Removed cells whose block
eventually dies do not need the detach adjustment to survive; doing it uniformly is harmless
and keeps the code path identical for fast negation.

**Neighbour-only c changes** (a toggled barrier/passable cell next to surviving A cells):
handled entirely by `invalidateCellContribution` in 4.2; no A detach, so no unknown
decrement. The cell's cached old c is subtracted and the cell becomes unknown; its block is
settled later by `isOpen` (or is already OPEN evidence via another known positive cell).

**Batch fallback / exception** (`SealEngine.java:2098-2104`): `applyChanges` catches a
`RuntimeException` and calls `rebuildIndexFromMap`, which resets A, ownership and all
aggregate state (4.9). Partial in-batch aggregate state is never observed by a caller
(method is synchronized and the batch ends in rebuild).

### 4.4 Lazy computation during `isOpen`: update the counters in place

`recomputeBlockAggregate` (4.1) calls `setContrib` for each `-1` slot it fills and at the
end sets `(sum, 0)`; `setBlockAggregate` removes the block from the dirty list and, if
`sum > 0`, increments `gOpenBlockCount[owner]`. So the page/block aggregate is updated at
the exact moment `c(p)` becomes a real value. No second pass and no eager scan are needed.

### 4.5 `incrementalPageAdd` (A+), `SealEngine.java:772-1004`

- **All-new blocks** (`survivorNode < 0`, line 927): `newBlock` + `refreshBlockAggregate`
  gives `(0, cnt)` and lists the block; then the new cells are `a.put` with their final
  tag/index. Their c slots were `-1`, so the aggregate stays correct.
- **Survivor that gains cells** (`survivorNode >= 0`, lines 936-971): after the existing
  absorb/append cell work, if the block's cell set changed
  (`hn >= 0` (new cells appended) or `nextOld[ho] >= 0` (other old blocks absorbed)), call
  `refreshBlockAggregate(sb)`. It reads the surviving c cache for old cells plus `-1` for
  the new cells, giving an exact `(sum, unknown)`; `setBlockAggregate` fixes
  `gOpenBlockCount` and the dirty list. Absorbed old blocks are freed by the existing
  `freeBlock(b)` (line 955), which removes their count/membership (4.7).
- **Unchanged survivor** (single old block in the root, no new cells in that root): leave
  the aggregate untouched. Its c values and aggregate remain valid.
- **Pure append branch** (`pb.aCount += n`, line 973-975): all changed survivors were already
  refreshed in their roots; `aCount` is unrelated.
- **Page promotion during A+**: new cells were inserted by `createGroupFromCells` before
  `incrementalPageAdd`; a page that crosses 24 cells is promoted inside `AIndex.put` ->
  `promote`, dropping the old dense cache. The promotion callback (4.6) resets all old blocks
  of that page to `(0, size)`, so even an "unchanged survivor" on a promoted page is left
  unsettled and will be recomputed from `contribution()`. This is why the unchanged-survivor
  shortcut is safe.

### 4.6 Promotion from sparse to dense (`AIndex.promote`, `AIndex.java:196-222`)

Add a callback next to `PageListener`:

```java
@FunctionalInterface interface PromoteListener { void pagePromoted(int page); }
private PromoteListener promoteListener;
void setPromoteListener(PromoteListener l) { this.promoteListener = l; }
// at the end of promote(int page), after contribDense[page] is installed:
PromoteListener l = promoteListener;
if (l != null) l.pagePromoted(page);
```

In `SealEngine`'s constructor set `a.setPromoteListener(this::pagePromoted)`; implement:
```java
private void pagePromoted(int page) {
    PageBlocks pb = pageBlocks[page];
    if (pb != null) {
        for (int b : pb.blockIds) refreshBlockAggregate(b); // new dense cache is all -1 -> (0,size)
    }
}
```
Why: sparse blocks may have cached whole-block aggregates (I2) that are not represented in
the new dense c array (all `-1`). Resetting every old block on the page to `(0, size)`
restores I1; each block is either the survivor of an `incrementalPageAdd` root (and gets
handled there anyway) or an unchanged old block that would otherwise keep a stale sparse
aggregate. `refreshBlockAggregate` on the new dense page reads `getContrib` = `-1` and sets
`(0, size)`. This callback fires only once per page lifetime (a page is never demoted to
sparse while non-empty).

During `buildComponent` (`rebuildIndexFromMap`) and archive import, `pageBlocks` is null or
not yet built and the temporary `AIndex` has no listener, so the callback is a no-op; the
following `reblockAllPagesFromRawGroups` recreates all blocks anyway.

### 4.7 `newBlock` / `freeBlock` / `freeGroup` and id recycling

`newBlock` init is in 4.3. `freeBlock` (`SealEngine.java:440-458`) must, before clearing
`blockOwner` and returning the id to `freeBlocks`:

```java
int oldOwner = blockOwner[b];
if (oldOwner >= 0) {
    if (blockContribSum[b] > 0) gOpenBlockCount[oldOwner]--;
    if (blockDirtyListed[b]) removeDirtyBlock(oldOwner, b);
}
blockContribSum[b] = 0; blockUnknown[b] = 0;
blockDirtyPrev[b] = blockDirtyNext[b] = -1; blockDirtyListed[b] = false;
```
Then the existing unlink/dead-field logic runs. This is what makes id reuse safe: a recycled
block id starts with no links/count and `newBlock` re-initialises all five fields before
listing it.

`freeGroup` (`SealEngine.java:366-378`): all blocks must already be gone (the existing code
checks `gBlockHead[g] == -1`; empty groups go through `reblockPages`/`freeBlock` first).
Add:
```java
if (gDirtyHead[g] != -1 || gDirtyTail[g] != -1 || gOpenBlockCount[g] != 0)
    throw new IllegalStateException("freeing group " + g + " with unsettled/open blocks");
gDirtyHead[g] = gDirtyTail[g] = -1;
gOpenBlockCount[g] = 0;
```
(For a merged-away group the caller transfers/splices first; see 4.10.)

### 4.8 `reblockPages` (normal A- / mixed), `SealEngine.java:634-723`

- Pass 2 frees every old block of the touched pages (`freeBlock`, line 682) -> counts and
  dirty-list entries of old blocks disappear.
- Pass 3 allocates new blocks (`newBlock`, line 709) -> `refreshBlockAggregate` derives
  `(sum, unknown)` from the surviving per-cell c cache (for dense pages) or `(0, size)` for a
  sparse page. Thus a re-partitioned page usually starts with its unaffected cells already
  known and classified: sealed blocks are certified ZERO immediately, positive known blocks
  become OPEN evidence, only blocks with `-1` c slots are unsettled/listed.
- `k == 0` pages set `pageBlocks[page] = null`; `AIndex.remove` already nulled the dense
  arrays when the page emptied; no block/list state remains.
- No aggregate is transferred from old blocks to new ones; the c cache is the source of
  truth. This is why re-partitioning does not lose the benefit of earlier computations.

### 4.9 `reblockAllPagesFromRawGroups` / rebuild / archive import

- `resetOwnershipTables` resets all block aggregate arrays and dirty links for
  `b < blockNextId`, and all group dirty heads/tails/open counts; then `blockNextId = 0`.
  New blocks are created through `newBlock`, which re-initialises their fields.
- `rebuildIndexFromMap` (`SealEngine.java:1659-1692`): `a.clear()` -> `resetOwnershipTables`
  -> `buildComponent` (`a.put` + `a.setContrib`; `openFlag/openValid` set from `totalOpen`,
  lines 1772-1776) -> `reblockAllPagesFromRawGroups` (new blocks + refresh). For dense pages
  all c slots were populated by `buildComponent`, so refresh produces exact aggregates
  immediately; sparse pages stay unsettled. `openValid` may be true from buildComponent;
  that is fine (I6). If a later batch clears it, the aggregates are already consistent.
- `importArchive` (`SealEngine.java:4095-4121`): after validation, `a.clear()`, install
  `tmp`, set `gSize`, clear `openValid/openFlag`, then `reblockAllPagesFromRawGroups`.
  `tmp` has no c values (`getContrib` = -1) so new blocks are `(0, size)` unsettled;
  `openValid` is false for all groups, so the first `isOpen` per group computes as needed.
  The old engine's aggregate state is discarded by `resetOwnershipTables`.
- `AIndex.clear()` alone does not need to notify the engine: both callers reset ownership
  immediately afterwards.

### 4.10 `mergeGroups`, `SealEngine.java:3067-3097`

Aggregates are per block and independent of owner, so merging does not invalidate any block
sum. Transfer:

```java
// after the existing owner re-point loop (blockOwner[b] = base for b in other):
gOpenBlockCount[base] += gOpenBlockCount[other];
gOpenBlockCount[other] = 0;
// splice other's dirty list onto base's tail (O(1)); clears other's head/tail
spliceDirtyLists(base, other);
// ... existing block-list splice ...
gBlockHead[other] = gBlockTail[other] = -1;
gSize[base] += gSize[other];
openValid[base] = false; openFlag[base] = false;
freeGroup(other);   // now sees empty dirty list / count 0
```

`spliceDirtyLists(to, from)`: if `gDirtyHead[from] >= 0`, link
`gDirtyNext[gDirtyTail[to]] = gDirtyHead[from]`, set its prev, update `to`'s tail (or copy
head/tail if `to` empty), then set `from`'s head/tail to `-1`. Per-block
`blockDirtyPrev/Next/Listed` stay valid unchanged (blocks already re-owned to `base`).
No per-block loop beyond the existing owner rewrite. After merge, if
`gOpenBlockCount[base] > 0`, `isOpen(base)` returns true immediately; positive evidence from
either old group is valid for the union.

### 4.11 Split: `processRemovalGroup`, `SealEngine.java:2400-2444`

Only whole blocks change owner. For each non-base component `i` and each block `b` in
`compBlocks[i]` (the existing loop at lines 2431-2443):

```java
// b is still owned by g here
if (blockContribSum[b] > 0) { gOpenBlockCount[g]--; gOpenBlockCount[id]++; }
if (blockDirtyListed[b]) { removeDirtyBlock(g, b); addDirtyBlock(id, b); }
unlinkBlock(b);              // existing
appendBlockToGroup(id, b);   // existing; sets blockOwner[b] = id
```

New group `id`: `allocGroupId` already reset its dirty head/tail/count (3.1), and existing
code sets `gBlockHead[id] = gBlockTail[id] = -1`, `gSize[id] = 0`, flags false. The base
group `g` keeps the count/list membership of all blocks that stay with it; moved blocks are
removed exactly once. Splits do not touch cell c values or `blockContribSum/Unknown`; they
only transfer owner-relative bookkeeping. Therefore an OPEN block moved to the new group
makes that new group immediately OPEN (`gOpenBlockCount[id] > 0`) without any re-scan, and a
SEALED base group whose remaining blocks were certified zero has an empty dirty list and
count 0 -> `isOpen(g)` returns false in O(1).

Two details:
- `freeGroup` is not called for the split's new groups until they are later emptied; their
  fields must start (-1/-1/0), as above.
- `blockUnknown/blockContribSum` are owner-independent and must **not** be reset or
  recomputed on split. (Contrast with a per-group aggregate design, which would need a
  full-group rescan on every split.)

The split-flood fallback paths (`floodBlockGraph` -> `floodTiny`, `SealEngine.java:2774-2776,
2819-2887`) all return `compBlocks` covering every block of `g`; the same transfer loop
handles them. If `compBlocks.length <= 1` or `earlyStop`, no block changes owner and no
transfer is needed; aggregates remain valid and `openValid[g]` was already cleared by
`applyChanges`.

### 4.12 `applyChanges` barrier-only shortcut, `SealEngine.java:2106-2118`

This existing shortcut reuses `SEALED` for a group that was `wasOpenValid && !wasOpenFlag`
before a pure barrier-placement batch and kept its size (`gSize[g] == oldSize - removed`).
It sets `openValid=true, openFlag=false` without inspecting aggregates. This remains sound
with the new state:

- Before the batch, `flag == false` implied all blocks were certified zero ->
  `gOpenBlockCount[g] == 0` and no positive sum. During the batch, invalidation only
  decreases sums (placing barriers cannot create new passable boundary) and reblock/new
  blocks start with sum 0; `gOpenBlockCount[g]` stays 0. Thus later aggregate processing
  (`gOpenBlockCount==0` then dirty blocks) agrees with the shortcut.
- If an affected group's block state changes while its `openValid` remains true (e.g. a
  reblocked page belonging to an unaffected group), I6 allows stale aggregates; the next
  invalidation of that group will repair them. The cached verdict itself is still correct
  because `affected` covers every group whose `c` or membership can change.

Do not add aggregate reads/writes inside this shortcut; it only edits `openValid/openFlag`.

### 4.13 Summary of per-event actions

| Event / code site | Block aggregate action | Group list/count action |
|---|---|---|
| construction / capacity growth | arrays default `0`, links `-1` | heads/tails `-1`, count `0` |
| `newBlock` (419) | `refreshBlockAggregate`: dense from c cache, temp/sparse `(0,n)` | new block listed if `sum==0 && unknown>0`; count unchanged |
| `freeBlock` (440) | if old owner: adjust count/list, reset fields | count-- if `sum>0`; unlink if listed |
| `invalidateContribAround` (2209) | dense: subtract old c, `unknown++`, c=-1; sparse: reset `(0,size)` | funnel; may list/unlist/decrement count |
| `removeA` detach (2279) | `unknown--` for removed cell's old block (both dense/sparse) | funnel; may un-certify/list or certify zero |
| fast-negation path (2339-2350) | no reblock; the detach + invalidation accounting is final | unchanged besides above |
| `incrementalPageAdd` (772-1004) | new blocks via `newBlock`; survivor refresh iff it gains cells; absorbed via `freeBlock` | funnel through `refresh`/`freeBlock` |
| `AIndex.promote` (196) | `pagePromoted`: refresh all old blocks on page -> `(0,size)` | funnel (drops sparse cached positive sums) |
| `reblockPages` (634) | old free -> new `newBlock` refresh from c cache | old count/list removed; new blocks listed only if unsettled |
| `reblockAll...` (1012) | `resetOwnershipTables`; all new blocks via `newBlock` | all reset; new blocks listed if unsettled |
| `mergeGroups` (3067) | no block sum change | `gOpenBlockCount` add; dirty lists splice; other reset |
| split loop (2431-2443) | no block sum change | moved block count / dirty-list membership transferred; base keeps rest |
| `freeGroup` (366) | assert count 0 / dirty empty, reset | reset fields |
| `rebuildIndexFromMap` (1659) | reset; `buildComponent` sets c; reblock refresh | reset; `openFlag/openValid` set by buildComponent; blocks listed if unsettled |
| `importArchive` (4095-4121) | reset; new blocks `(0,size)` unsettled | all reset, flags false |
| fallback catch (2098-2104) | `rebuildIndexFromMap` resets all | reset |
| barrier-only shortcut (2106) | none (count stays 0 for was-sealed group) | none |

---

## 5. New `isOpen` algorithm and correctness

```java
public synchronized boolean isOpen(int g) {
    if (!live(g)) return false;
    if (openValid[g]) return openFlag[g];                    // existing outer cache
    if (gOpenBlockCount[g] > 0) {                            // O(1) positive evidence
        isOpenOpenEvidenceHits++;
        openFlag[g] = true; openValid[g] = true;
        return true;
    }
    for (int b = gDirtyHead[g]; b >= 0; ) {
        int next = blockDirtyNext[b];                        // save before unlink
        if (blockOwner[b] != g || blockCells[b] == null)
            throw new IllegalStateException("stale dirty block " + b + " for group " + g);
        recomputeBlockAggregate(b);                          // exact sum, unknown=0
        if (blockContribSum[b] > 0) {                        // setBlockAggregate already unlinked
            openFlag[g] = true; openValid[g] = true;
            return true;                                     // remaining dirty blocks stay listed
        }
        b = next;
    }
    openFlag[g] = false;
    openValid[g] = true;
    return false;                                            // all blocks certified zero
}
```

### 5.1 Correctness argument (sketch, induction over public operations)

1. **`c` base:** `contribution(p)` returns exactly the number of passable/outside neighbours
   that are not A (`SealEngine.java:1540-1558`); `c(p) > 0` iff `p` touches a passable B_G
   cell. So `OPEN(g)` <=> some `p in A_g` has `c(p)>0`.
2. **Invalidation soundness/completeness:** between batches `c` is a pure function of A and
   map classes. `applyChanges` changes map classes only at `toggles`, and A only at
   `plus/minus`; hence every cell `x` whose `c(x)` can change lies in
   `{t, x} x ...` closed 6-neighbourhood of those sets, and is passed to
   `invalidateCellContribution` while old A/block state is intact. All other cached c values
   remain correct. Blocks/owners are unchanged by invalidation itself, so subtracting from
   the right block is well-defined.
3. **Aggregate invariant preservation:** each event in section 4 maps to an exact case of
   I1-I7:
   - invalidation dense: old c subtracted, `unknown++`, c=-1 -> I1 holds;
   - invalidation sparse: whole cache dropped -> I2 holds;
   - detach: one unknown cell removed -> I1/I2 hold;
   - new/refresh/recompute: `refreshBlockAggregate` recomputes both numbers from the c slots
     (I1), or resets sparse to `(0,size)` (I2); `recomputeBlockAggregate` fills all `-1`
     slots and sets exact sum/unknown=0; `setBlockAggregate` is the only writer and maintains
     I3/I4/I5 from `sum` and `unknown`;
   - ownership/move operations transfer counts/list nodes exactly as described in 4.7-4.11;
     `resetOwnershipTables`/`freeGroup` restore the neutral state.
   Since `sum` never becomes negative (we subtract only a known c that was included in
   `sum`, and detach only decrements `unknown`), I5 holds at every method boundary.
4. **`isOpen` soundness:**
   - `openValid` branch: existing cache invariant; `affected` clearing is unchanged and
     covers every group whose c/membership can change; barrier shortcut only forces SEALED
     on barrier-only, size-preserving groups that were already SEALED.
   - `gOpenBlockCount>0`: I4 gives a block with `sum>0`; I1/I2 says sum is the sum of known
     non-negative c values (or >0 subset), so some cell has `c>0` -> OPEN.
   - after `recomputeBlockAggregate(b)` returns with `sum>0`: exact sum over all block cells
     is `>0` -> some cell `c>0` -> OPEN.
   - false return: at entry count 0, every non-listed block is certified zero by I3/I5
     (`sum>0` would be counted; `sum==0 && unknown>0` would be listed), and every listed
     block was processed: either returned true (sum>0) or ended with sum=0, unknown=0 and was
     unlinked. Hence every block of g, hence every cell, has c=0 -> SEALED.
5. **Lazy/partial states:** a block with `sum>0` and `unknown>0` (dense, partial) is
   correctly positive evidence; it is not listed (I3), and `isOpen` will never erroneously
   claim SEALED for its group because the gOpenBlockCount check precedes dirty-list
   processing. If later invalidation reduces its sum to 0, `setBlockAggregate` lists it, so
   the remaining unknown cells are eventually computed before a SEALED answer.

### 5.2 Edge cases

- Dead group: `live(g)` is false -> `false` without touching lists (same as today).
- Group with no blocks cannot be live; `gSize>0` implies `gBlockHead>=0`.
- `gOpenBlockCount[g] > 0` and `openValid[g]` true with `openFlag[g]` false cannot both be
  true when the cache was derived correctly; the barrier shortcut preserves this (4.12). If
  a bug ever produces it, `isOpen` returns from `openValid` first (old verdict), consistent
  with prior semantics; `verify()` should assert the implication for `openValid&&!openFlag`.
- A group may own several blocks on one page (same global group, separate local components):
  they are independent entries; page is open for g iff at least one block has sum>0;
  `gOpenBlockCount` counts blocks (not pages), which is fine for boolean verdict. If
  duplicate-page counts are undesirable for diagnostics, dedupe only in the diagnostic view.

---

## 6. Per-group boundary pages and pruning

### 6.1 What "pruning pages with no open contribution" means here

- A page `P` has no open contribution for `g` iff every block of `g` on `P` is certified
  zero. Such blocks are **not in `gDirtyHead[g]`** and not counted in `gOpenBlockCount[g]`.
  `isOpen(g)` never visits them again until a cell invalidation re-lists one. This is the
  actual pruning: the cost of SEALED is proportional to unsettled blocks, not to pages or
  members.
- The set of boundary pages of `g` is `{ blockPage[b] : blockOwner[b]=g, blockContribSum[b]>0 }`
  (with possible duplicates if several open blocks share a page; dedupe only if an API
  needs unique pages). `gOpenBlockCount[g] > 0` is exactly "boundary page set non-empty".
- For a page whose `PageBlocks.blockIds.length == 1 && blockOwner[only] == g`,
  `C(g,P) == blockContribSum[only]`; this is the page aggregate the user asked for, at no
  extra storage.

### 6.2 Optional explicit boundary-block/page list

`gOpenBlockCount` is sufficient for `isOpen`. If an explicit per-group list of open blocks
(or pages for diagnostics/export) is wanted, add an intrusive list
`gOpenPrev[g]/gOpenNext[g]`/`gOpenHead/gOpenTail` maintained in `setBlockAggregate` at the
same `wasOpen != nowOpen` transition (plus transfer on merge/split). Then pages are
`blockPage[b]` for listed blocks. Adding a `HashSet<Integer>` of pages per group is not
recommended: it costs a hash node per open page, must be rebuilt/transferred on split/merge
and duplicates multi-block pages; the block list already exists and gives the same pruning.

### 6.3 Why not maintain page sums in `AIndex` directly

A per-page total would be updated in `AIndex.setContrib/invalidateContrib` (nice locality)
but is group-agnostic. It can at best skip pages whose total is zero. For a mixed page with
another group's open contribution it cannot prune, and using it as a verdict is unsound
(2.3). To make it group-aware one would need a per-(page,group) map or per-page owner list,
which is exactly the block aggregate plus owner pointer already present in `PageBlocks`.
Therefore: block aggregates are the recommended realization of "per-page aggregate"; no
separate `pageSum[]` array is needed. (A diagnostic `pageTotal(P)` can be computed on demand
from `pageBlocks[P].blockIds` if ever useful.)

---

## 7. Sparse pages

### 7.1 Facts

- A sparse page has at most `PROMOTE_THRESHOLD - 1 = 23` A cells (`AIndex.java:27-33`).
  Once promoted, a page remains dense until it becomes empty (`AIndex.java:241-245`), so
  "sparse page" <=> "never promoted" <=> `pageCount <= 23`.
- Sparse A cells have no per-cell c storage (`contribDense[page] == null`); `getContrib`
  returns `-1` and `setContrib/invalidateContrib` are no-ops.

### 7.2 Handling in the recommended design

- A sparse-page block is always a single block per local component, `cells(b).size() <= 23`.
- Its aggregate is **whole-block cached** (I2): initially/temporarily `(sum=0,
  unknown=size)`; `recomputeBlockAggregate` computes `contribution()` for all its cells and
  sets `(sum, 0)`; any invalidation touching an A cell of that block calls
  `refreshBlockAggregate` -> `(0, size)`. This makes a sparse block `OPEN`, `ZERO`, or
  `unsettled` like a dense one, and costs at most 23 contribution calls per rebuild.
- This closes the pathological "long thin tunnel" case: a 1-cell-wide corridor crossing many
  pages has ~16 cells/page, so every page is sparse; a naive per-cell fallback would still
  scan all |g| cells on every `isOpen`, whereas the block cache certifies each block once
  and only rebuilds the few touched blocks (<=23 cells each).
- Promotion (4.6) resets old blocks on that page to `(0,size)` because their cached sparse
  sums cannot be mapped to the new dense all-`-1` c array. After that the blocks behave as
  dense blocks and reuse the new per-cell cache.
- Alternative for a first cut: treat sparse blocks as permanently unsettled and compute
  their cells on every `isOpen` (old behaviour). That is simpler by a few branches but keeps
  the long-tunnel worst case; the whole-block cache above is small and recommended.
- `refreshBlockAggregate` must decide dense vs sparse by `a.densePage(page) != null` (not by
  `blockUnknown` or page count), because pages with 1..23 cells can be dense after removals.
  Temp blocks (`blockPage[b] == -1`) take the sparse/no-cache branch.

---

## 8. Interactions with existing state and invariants

- **`openValid/openFlag`**: unchanged API and semantics (`verdictCached`, isOpen cache).
  `applyChanges` clearing of `affected` groups (`SealEngine.java:2050-2075`) is unchanged and
  still the authoritative verdict invalidation. Aggregate invalidation is finer-grained and
  independent.
- **`verdictCached(g)`**: still `live(g) && openValid[g]`.
- **`boundaryOf` / `groupsTouching` / `exportArchive`**: unchanged; they read A/blocks, not
  aggregates.
- **`forEachMember`, `groupMembers`, `firstCellOf`**: unchanged.
- **`verify()`** (`SealEngine.java:3181-...`): extend it (see 10.2) to validate I3/I4/I5 and
  optionally numeric I1/I2.
- **`rebuildIndexFromMap` fallback** (`SealEngine.java:2098-2104`): resets aggregates.
- **Archive import/export**: archive format unchanged; open verdicts are not serialized
  (`GroupArchive` has no open flag fields); import leaves `openValid` false as today.
- **`PageTopology` / topology dirty state**: unrelated; block aggregates do not need page
  topology and never build it. No interaction with `warmTopology` or floods.
- **Feature flag (suggested for A/B):** e.g. a static
  `PAGE_BOUNDARY = Boolean.getBoolean("starbeam.engine.pageBoundary")` or a private toggle
  so the old cell-scan `isOpen` can be kept as a test oracle/reference during bring-up and
  benchmark A/B; when off, block aggregate fields can still be maintained or simply
  unused. The old routine is also the natural differential oracle in tests.

---

## 9. Complexity, memory and worst-case

### 9.1 Time

Let `D` be the set of A cells passed to `invalidateCellContribution` in a batch. `D` is a
subset of the closed 6-neighbourhood of `toggles U plus U minus`, at most
`7 * (|toggles| + |plus| + |minus|)` positions (with duplicates). Each visited A cell does
O(1) work (`a.get`, `getContrib`, array writes, list insert/remove). So invalidation remains
O(|D|), with a small constant (no cell scans, no B probes beyond existing).

- `newBlock`: O(block cells) c-cache reads via `refreshBlockAggregate` (no `contribution`
  unless a new cell is `-1`, which is only relevant for blocks that are later recomputed;
  refresh itself never calls contribution). For reblock of k cells on a page this is O(k)
  array reads, not O(k) neighbour probes. `freeBlock`: O(1).
- `recomputeBlockAggregate(b)`: O(|cells(b)| + number of `-1` slots * 6-neighbour
  probes); at most 4096 cells. It is called at most once per unsettled block per
  invalidation epoch (after which the block is zero-certified or open). If it becomes open
  with remaining unknown cells (sum>0), we still complete the block; later `isOpen` returns
  via `gOpenBlockCount` in O(1) without touching it.
- `isOpen(g)`:
  - `openValid` hit: O(1);
  - `gOpenBlockCount[g] > 0`: O(1);
  - otherwise O(#unsettled blocks of g + sum of their block sizes). Certified-zero blocks
    are skipped entirely (the key win over scanning pages/cells).
  - First call after a rebuild/import may be O(|g|) for a SEALED group (must certify c=0
    everywhere); that is the irreducible information cost, equal to today's cold scan, and
    it is paid once. Every later batch only re-certifies blocks containing changed cells.
- `mergeGroups`: O(#blocks of other) for the existing owner rewrite + O(1) for counts/list
  splice. Split: O(#moved blocks) for the existing block re-owning + O(1) per block for
  count/list transfer. No extra O(|g|).
- `reblockAll`/rebuild: O(#blocks created) + O(#cells in reblocked pages) c-cache reads via
  refresh; same asymptotic as existing reblock (which already walks all cells in those
  pages).

Amortised: after the first certification, each single-cell edit in a huge group costs
O(|D| + affected-block-size c reads) instead of O(|g|) neighbour probes; in
`wall_perblock_destroy` that turns ~25-29 ms per step into roughly the cost of a few
affected blocks plus a handful of contributions (expected microseconds; must be measured,
not assumed).

### 9.2 Space

- Per block: `blockContribSum` int (4) + `blockUnknown` int (4) + `blockDirtyPrev` int (4) +
  `blockDirtyNext` int (4) + `blockDirtyListed` boolean (~1) = **~17 B/block** plus array
  headers/alignment. Existing block table: owner int, page int, prev int, next int,
  blockCells ref, blockAdj ref, floodStamp int, floodClass int (~40 B/block + LongList).
  So this is roughly +35-40 % on the block table in the worst case; for a full 200^3 room
  the block count is O(pages) (~2-4k), so the added memory is ~tens of KB.
- Per group: `gOpenBlockCount`, `gDirtyHead`, `gDirtyTail` = 12 B/group; negligible.
- No new per-cell memory; `contribDense` is unchanged (still only dense pages).
- Worst case #blocks: one block per isolated A cell (checkerboard) or many local components
  per page. Existing engine already allocates per-block arrays of comparable size; the new
  arrays are O(#blocks + #groups), not O(pagesTotal * something). If the worst-case block
  table is a concern, `blockContribSum` could be `short` (max 24576) and the two dirty links
  could be packed; not necessary for the first version. `int` sum avoids any doubt about
  overflow and is cheap.

### 9.3 Worst-case scenario notes

- All blocks unsettled after rebuild/import: first `isOpen` per group costs O(|g|) (same as
  old), then incremental.
- Many small groups sharing pages: each group's dirty list contains only its blocks; a
  positive page due to another group does not affect `g` (mixed-page soundness), unlike a
  page-total design.
- Repeated invalidations without any `isOpen` between them: each invalidation only adjusts
  O(1) counters/links; the dirty list accumulates at most one entry per block; recompute
  happens once on the next query. No unbounded growth.
- Invalidating an already-unknown cell: no counter change (dense old=-1 returns early;
  sparse refresh resets to already `(0,size)`); idempotent. Re-listing an already listed
  block is prevented by `blockDirtyListed`.
- A block with `sum>0` and unknown cells is not listed; if its positive cells are removed
  one by one, each subtraction can bring sum to 0 -> listed; then recompute resolves the
  remaining unknowns. No lost positive evidence and no false SEALED.
- Adversarial edits that make one huge block (4096 cells) invalid every step: each
  `isOpen` does one 4096-slot c-array read pass + a few contribution calls (the unchanged
  cells' c remain cached). This is ~4096 byte reads, not 4096*6 map/A probes; bounded by the
  block size, independent of group size.

---

## 10. Failure mitigations and verification

### 10.1 Stale-state / off-by-one checklist

| Risk | Why it would be wrong | Required mitigation |
|---|---|---|
| Invalidating after A mutation | removed cells are `MISSING`; old c cannot be subtracted, old block can be freed/reused | keep invalidation loop at `SealEngine.java:2077-2086` **before** `removeA/addA` |
| Subtracting old c twice / not at all | sum drifts, may stay >0 forever (false OPEN) or go negative | dense invalidation reads `old=a.getContrib(q)` first, returns if `<0`; `setBlockAggregate` only writer; assert `sum>=0` in debug/`verify` |
| Forgetting detach `unknown--` | block never certifies zero -> no wrong verdict but SEALED scan never completes; worst case degrades | uniform `unknown--` in `removeA` after `a.remove(p)` (4.3); verify checks I1 against c slots |
| Promotion drops c cache | old sparse aggregate says "known" while dense slots are `-1`; stale sum could be wrong after edits | `PromoteListener` -> `pagePromoted` refresh all old blocks of the page (4.6) |
| `incrementalPageAdd` survivor gains cells without refresh | new cells not in sum -> stale zero / wrong sum | refresh iff `hn>=0 || nextOld[ho]>=0`; `newBlock` handles all-new |
| Absorbed block not freed / freed id still in dirty list | dead block id reused; stale list links/count | `freeBlock` unlinks and decrements before pushing id; `newBlock` resets fields/list membership; assert `blockCells[b]!=null` in list walk |
| Split forgets transfer | new group count 0/dirty list empty -> false SEALED; base count too high -> false OPEN | transfer count + list membership for every moved block exactly once (4.11); `verify` cross-checks |
| Merge loses other's dirty list / count | merged group could miss unsettled or positive blocks -> false SEALED | add counts and splice lists before `freeGroup(other)`; `freeGroup` asserts empty/0 |
| Reused group id retains lists | new group starts with stale head/count | `allocGroupId` resets dirty fields; split explicitly initialises; `freeGroup` resets |
| `freeGroup` with residual aggregate state | list/count leak and corruption on id reuse | assert in `freeGroup`; route empty groups through reblock/freeBlock first |
| Barrier-only shortcut with positive counts | cached SEALED could hide an open block | only applies when previously valid SEALED (count 0); barrier placement cannot create positives; assert in tests/verify |
| Fallback exception mid-batch | partial lists/counters inconsistent | `applyChanges` catch -> `rebuildIndexFromMap` resets all; do not continue without reset |
| `refreshBlockAggregate` on sparse page called for dense page with 1..23 cells | wrong branch picks stale sparse state | branch on `a.densePage(page) != null`, not on count |
| Early-exit in recompute | unprocessed known c not included in sum, later subtraction wrong | first version: no early exit; process whole block; unknown=0; if later optimising, invalidate unprocessed c slots or add a distinct partial state |
| Overflow | `sum`/`unknown` wrong | `6*4096=24576` fits int; unknown <=4096; counts int |
| `freeBlock` called on block with `owner=-1` | list ops on negative owner | guard `owner>=0`; temp blocks are owned by a group in current code |
| Archive import leaves old aggregate state | new AIndex/blocks vs old lists | `resetOwnershipTables` inside `reblockAllPagesFromRawGroups`; ensure import calls it (it does) |

### 10.2 Validation hooks in `verify()`

Extend `verify()` (`SealEngine.java:3181-...`) with an aggregate section (only on explicit
diagnostic runs, not on the hot path):

1. Walk each group's block list; for every live block:
   - if dense page: recompute `sum, unknown` from `a.getContrib` slots; compare I1;
   - if sparse: check I2 shape; optionally recompute whole block with `contribution()` and
     compare when `unknown==0`;
   - check `sum >= 0`, `0 <= unknown <= blockCells[b].size()`.
2. Walk `gDirtyHead[g]` for each live group: check list is acyclic (step bound by block
   count), every node is live, owned by `g`, `blockDirtyListed`, and satisfies
   `sum==0 && unknown>0`; count equals number of listed blocks.
3. Check I4: recompute `gOpenBlockCount[g]` by scanning `gBlockHead[g]`; compare.
4. Check that every live block is either listed, has `sum>0`, or `unknown==0` (I5).
5. For dead groups: `gDirtyHead==gDirtyTail==-1`, `gOpenBlockCount==0`; for free blocks all
   five fields neutral.
6. If `openValid[g] && !openFlag[g]`, assert `gOpenBlockCount[g]==0` (sanity for the
   barrier-shortcut invariant).

Also add a package-private test hook `verifyIsOpenAgree()` (or do it in tests): for every
live group compare `isOpen(g)` with `boundaryOf(g).passable > 0` (the existing independent
oracle used by `OpenAudit`) before and after each mutation.

### 10.3 Tests to add/run (when implementation happens; not run by this task)

- Existing suites: `SealEngineBasicTest`, `SealEngineBoundaryTest`,
  `SealEngineFastNegationTest`, `SealEngineFloodTest`, `SealEngineRandomTest`,
  `TwoLevelOwnershipTest`, `VariableDomainTest`, `GroupArchiveTest`.
- New focused tests:
  1. **Mixed-owner page** (2.3): construct two same-page blocks of different groups, one
     open one sealed; assert `isOpen(g)==false`, `isOpen(h)==true`; repeat after
     invalidation of either. Also a multi-block single-group page where only one block is
     open.
  2. **Sparse -> dense promotion**: grow a page across 24 cells while a block had a cached
     sparse aggregate; close/open it and assert verdicts; shrink back (page stays dense) and
     verify.
  3. **Long thin tunnel**: one group spanning many sparse pages (<=23 cells/page) and larger
     than `TINY_GROUP_CELLS`; check sealed/open after opening one wall; check no O(|g|)
     regression logically (assert aggregate rebuild counters).
  4. **Fast-negation single removal**: remove one A cell from a large sealed block whose
     block survives; assert remaining block re-certifies or lists correctly; then a second
     removal/neighbour toggle.
  5. **Split / merge**: split a group at a door, assert blocks moved keep open evidence and
     old count/list are transferred; merge back; assert no double count; use `verify()`.
  6. **Reblock / rebuild / archive**: A- on pages straddling 24-cell threshold; fallback
     forced by a synthetic fault; rebuild via `rebuildIndexFromMap`; export/import then
     `isOpen` for all groups; assert oracle equality.
  7. **Barrier-only shortcut**: sealed and open groups with `interior_put` (reused sealed
     cache) and neighbour-touching barrier placements; assert shortcut groups have count 0
     and later edits behave.
  8. **Action sequence oracle**: randomized applyChanges + `boundaryOf().passable>0` and
     `verify()` after each batch, both old and new `isOpen` paths (feature flag) compared.
- Existing benchmark evidence to reproduce after implementing: `isopen-split` cases
  (`shell200.wall_perblock_destroy`, `shell200.interior_cycle`, `shell64.shell_perblock_*`)
  with `OpenAudit` oracle. This task does not run them.

### 10.4 Rollout / fallback

1. Land fields + helpers + `verify()` checks with the old `isOpen` still active; run tests,
   verify invariants only.
2. Switch `isOpen` to the new body behind a system property; run `OpenAudit` and random
   differential tests with both paths; compare.
3. Enable default after oracle runs pass; keep old path as a debug fallback.
4. Benchmark before/after (not part of this read-only task).

---

## 11. Suggested implementation order (smallest correct slices)

1. **Fields + capacity/reset + dirty-list primitives** (`setBlockAggregate`,
   `addDirtyBlock`, `removeDirtyBlock`, `spliceDirtyLists`, `refreshBlockAggregate`,
   `recomputeBlockAggregate`): `SealEngine.java:142-188` fields, 238-265 ctor, 314-326,
   328-346, 348-357, 366-378, 1092-1110.
2. **Block lifecycle hooks**: `newBlock` (419-438), `freeBlock` (440-458), promotion
   listener in `AIndex` (196-222) + `pagePromoted`.
3. **Invalidation + detach hooks**: `invalidateContribAround` (2209-2217),
   `removeA` (2275-2286), `incrementalPageAdd` survivor (936-971).
4. **Ownership hooks**: `mergeGroups` (3067-3097), split block loop (2431-2443),
   `freeGroup` assertions (366-378), `allocGroupId` resets (348-357).
5. **New `isOpen`** (1510-1538) behind a flag; keep old body as reference function.
6. **`verify()` aggregate checks + tests + benchmark A/B**.

No `AIndex` change is needed for c storage or invalidation logic besides the promotion
callback; all aggregate state is in `SealEngine`, owned by block ids and group ids.

---

## 12. Rejected / deferred alternatives (for the record)

- **Plain `pageSum[P]` / page-level open count only**: unsound for mixed-owner pages (2.3);
  cannot answer positive group verdicts and cannot prune pages whose positive comes from
  another group. Only a pruning hint at best.
- **Per-group total sum without block granularity**: SEALED would still need to locate
  unknown cells/blocks; split would require distributing the sum over components (needs
  block data anyway); merge easy but not enough. Rejected.
- **Whole-block `valid` bit with no per-cell counter**: simple and sound, but every edit in
  a large dense block forces `contribution()` for all cells of the block; does not exploit
  the existing per-cell cache. Use only as an emergency simplification; recommended design
  is still per-cell-cached `sum+unknown`.
- **Eager recompute of c on every edit**: would turn applyChanges into an O(changed
  neighbourhood) B probe anyway (~7 cells * 6 neighbours per toggle, plus page scans), and
  must touch blocks before/after reblocking; lazy block aggregate gives the same
  information with less work when nobody asks `isOpen`. Rejected for this engine's lazy
  contract.
- **`HashSet<Integer>` of boundary pages per group**: O(open pages) hash memory, split/merge
  transfer, duplicates for multi-block pages; a count + block list already exists. Not
  needed for boolean `isOpen`.
- **Full `B_G` materialisation (`boundaryOf`) as verdict**: measured 150-170 ms/group
  vs 25-29 ms cold `isOpen`; 5-6x worse and allocates. Keep as diagnostic/oracle only.

---

## Addendum — relation to the uncommitted working-tree implementation (observed 2026-12-24 ~11:05 +08:00)

While this note was being written, the working tree (still based on `842cf93`) gained a
simpler cut of this design in `AIndex.java` and `SealEngine.java` (uncommitted; not written
by this task, and **not** included in the line references above). What is in the tree:

- `AIndex.hasContribCache(page)` (around `AIndex.java:116`), true iff `contribDense[page] != null`.
- `SealEngine`: per-block `int blockOpenKnown[b]` (# A cells with known `c > 0`) and
  `int blockUnknown[b]` (# A cells whose c is unknown / sparse). No sum, no per-group open
  count or dirty list.
- `rebuildBlockCounters(page)` after `reblockPages`, `incrementalPageAdd`, and
  `reblockAllPagesFromRawGroups`; `newBlock` sets `(openKnown=0, unknown=n)`; `freeBlock` and
  `resetOwnershipTables` zero both.
- `isOpen`: first scan all blocks of `g` for `blockOpenKnown > 0` (O(1) positive evidence per
  block); then scan only blocks with `blockUnknown > 0`, caching dense cells and adjusting
  `blockUnknown--` / `blockOpenKnown++`; sparse cells are recomputed without cache.
- `invalidateContribCell(q)` (dense only): old `c > 0` -> `openKnown--, unknown++`; old
  `c == 0` -> `unknown++`; old `c < 0` -> no change; then `a.invalidateContrib(q)`.
- `dropCellContribution(p, b)` before `a.remove(p)` in `removeA`: dense `c < 0` -> `unknown--`,
  `c > 0` -> `openKnown--` (after invalidation a removed dense cell is always `c == -1`, so
  this is effectively `unknown--`); sparse -> `unknown--`.

This is the "no dirty lists, scan blocks" variant of section 3 with `sum` replaced by
`openKnown` (equivalent for the boolean verdict because `c >= 0`: `sum > 0 <=> openKnown > 0`,
and a block with neither known-positive nor unknown cells has all c known zero). Checked
against I1-I7:

- OPEN soundness: `openKnown > 0` means a known cell with `c > 0` -> open.
- ZERO certification: `dense unknown == 0 && openKnown == 0` -> every c slot is known and
  non-positive -> all zero; sparse blocks always have `unknown == size`, so they are never
  certified without recomputation -> sound.
- Dense invalidation/detach accounting above preserves the counts; `dropCellContribution` is
  correct even without invalidation (known 0: no counter change; known >0: `openKnown--`;
  unknown: `unknown--`).
- Promotion needs **no** callback in this variant: sparse blocks never cache a computed
  aggregate (isOpen does not decrement `unknown` when `cached == false`), so `unknown == size,
  openKnown == 0` remains the correct "all c are -1" state after `contribDense` is installed.
- Split/merge need no counter transfer (no per-group aggregate state); ownership changes do
  not touch `blockOpenKnown/blockUnknown`. Reblock/incremental rebuild counts from the
  surviving c cache; new cells have `c == -1` and count as unknown.

Review points / gaps relative to the design above:

1. `isOpen` still walks every block of `g` twice (open-evidence scan + slow scan). For a
   7.76M-cell group that is O(#blocks) = O(thousands) per invalidated call, expected
   microseconds rather than the previous 25-29 ms. If this is not enough, add
   `gOpenBlockCount` + per-group dirty lists from section 3 on top of the same block
   counters (a superset, not a replacement).
2. Sparse blocks are permanently unknown: a long thin tunnel over many sparse pages still
   scans all its cells on every `isOpen`. Correct; the whole-block sparse cache in section 7
   bounds it if that shape matters.
3. Keep `dropCellContribution` inside the detach loop before `a.remove(p)` and keep
   invalidation at `SealEngine` before `removeA/addA`. If a future fast path removes A cells
   without going through the detach loop, counters would leak `unknown` (no wrong OPEN, but
   SEALED scans would never certify); add an assertion in `verify()`.
4. `invalidateContribCell`/`dropCellContribution` bounds-check `blockOpenKnown.length`; keep
   the new arrays in sync across the constructor fills, `ensureBlockCapacity`, `newBlock`,
   `freeBlock` and `resetOwnershipTables`.
5. The same working tree also contains fast-break/fast-negation `openValid` shortcuts
   (`singleBreakCandidate`, `keepSealed`). They only write `openValid/openFlag`, never cell
   membership, so they are compatible with the aggregate state (I6) **provided** every actual
   A change still passes through `invalidateContribAround` and the `removeA` detach loop /
   `addA` reblock hooks. If a future shortcut skips invalidation or detach for a changed
   cell, the block counters become stale even though `openFlag` is written without reading
   them.
6. Add the `verify()` aggregate checks (10.2) and the mixed-owner page test (10.3 #1); they
   apply verbatim to the working-tree variant with `sum > 0` read as `openKnown > 0`.

## Appendix A — exact source anchors at `842cf93`

| Area | File:lines |
|---|---|
| `c` cache fields / constants | `AIndex.java:27-48`, `55-63` |
| contrib get/set/invalidate | `AIndex.java:101-130` |
| dense promote / remove / clear | `AIndex.java:196-222`, `224-277` |
| `PageBlocks` ownership docs/fields | `PageBlocks.java:1-37` |
| block/group tables & constructor | `SealEngine.java:142-188`, `238-265` |
| capacity / ids / free / append/unlink | `SealEngine.java:314-413` |
| `newBlock` / `freeBlock` / `createGroupFromCells` | `SealEngine.java:419-480` |
| reblock / incrementalPageAdd / reblockAll / reset | `SealEngine.java:634-723`, `772-1004`, `1012-1110` |
| `pageChanged` / topology lifecycle | `SealEngine.java:1209-1294` |
| `isOpen` / `contribution` / `boundaryOf` | `SealEngine.java:1510-1617` |
| `rebuildIndexFromMap` / `buildComponent` | `SealEngine.java:1659-1779` |
| `applyChanges` (affected/invalidation/order/barrier shortcut/fallback) | `SealEngine.java:1880-2134` |
| `invalidateContribAround` | `SealEngine.java:2209-2217` |
| `removeA` detach / fast-negation / split | `SealEngine.java:2254-2445` |
| `fastNegates` | `SealEngine.java:2468-2519` |
| block flood / tiny flood | `SealEngine.java:2675-2887` |
| `addA` / `mergeGroups` | `SealEngine.java:2892-3097` |
| `verify` | `SealEngine.java:3181-...` |
| export / import | `SealEngine.java:3749-3838`, `3846-4122` |
| baseline report | `benchmark-suite/results/v1.1/isopen-split/REPORT.md` §1-§4 |

## Appendix B — one-paragraph handoff

Store `sum`+`unknown` per **block** (page-local, single owner), plus per-group
`gOpenBlockCount` and an intrusive list of unsettled blocks. Update the counters O(1) per
affected A cell inside `invalidateContribAround` using the old cached `c`; borrow surviving
`c` values in `refreshBlockAggregate` whenever blocks are created or gain cells; name new
blocks/list membership in `newBlock`; remove count/membership in `freeBlock`; transfer
counts and splice/relink dirty lists in `mergeGroups`/split; reset in
`resetOwnershipTables`; reset old page blocks on sparse->dense promotion. `isOpen` becomes:
cached flag -> positive count -> process only unsettled blocks (lazy compute, update
counters) -> SEALED only when count 0 and list empty. Never use a group-agnostic page sum as
a verdict; never move invalidation after A mutation; never early-exit recompute without
fixing the c-inclusion invariant.
