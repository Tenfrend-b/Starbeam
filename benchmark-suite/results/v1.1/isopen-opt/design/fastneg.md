# A− single-cell fast negation: seal-verdict invariants and local topology probing

Task: `task-13` (read-only design). Repository: `starbeam`, baseline `HEAD 842cf93`
(`perf(isOpen): add local isOpen-split benchmark and results`). No production file was edited
and no benchmark was run by this task.

Primary sources (line numbers in the main text are for `842cf93` unless stated otherwise):

- `starbeam-engine/src/main/java/dev/starbeam/engine/SealEngine.java` (4473 lines at `842cf93`)
- `starbeam-engine/src/main/java/dev/starbeam/engine/AIndex.java` (344 lines)
- `starbeam-engine/src/main/java/dev/starbeam/engine/PageBlocks.java`, `PageTopology.java`
- `starbeam-engine/src/test/java/dev/starbeam/engine/SealEngineFastNegationTest.java`
- `benchmark-suite/results/v1.1/isopen-split/REPORT.md` (measured baseline used only as motivation)
- `benchmark-suite/results/v1.1/isopen-opt/design/page-boundary.md` (task-14; per-block `c(p)` summary)

**Read this first — concurrent worktree changes.** While this note was being written, the
working tree acquired uncommitted edits to `SealEngine.java` and `AIndex.java` (not made by this
task): a per-block `blockOpenKnown/blockUnknown` summary, an A+ single-break `preservesSealedOnBreak`
fast path, and sealed-inheritance on split under `allBarrierToggles`. The last read showed
`SealEngine.java` at 4669 lines (`SHA256 0A76A0A8D1479BE4454C37F130C637005FEC1C11410447DCC8AAC4FC7487968B4`
at the time `fastNegates` was re-checked). **Method names below are stable; line numbers may
shift.** Section 11 records exactly what that worktree snapshot already implements and what remains
from this design.

---

## 0. Verdict on the three proposals (TL;DR)

1. **Seal condition.** For a single A cell `v` removed from group `g` by placing a barrier, the
   exact local condition is
   `openDirs(v) = 0`: every one of the six face neighbours is in-domain, and each is either a
   barrier or an A cell of `g` (no passable non-A "shadow" neighbour, no out-of-domain direction,
   no other group's A cell). For a valid A cell the out-of-domain case cannot occur
   (star-closure forces a barrier on both sides of every axis), so it is equivalently
   "all six face neighbours are A of `g` or barriers".
   In a **pure A−** step (every toggle was an A cell turned into a barrier, so no new A cell is
   created anywhere) every surviving cell keeps its `c(p)` contribution. Consequently:
   - an old **SEALED** group stays SEALED in every surviving piece, even if it splits and even for
     multi-cell A− removals;
   - an old **OPEN** group with `openDirs(v) == 0` and no split stays OPEN;
   - an old **OPEN** group that splits may have both sealed and open pieces; the old per-group
     flag cannot be copied to the largest piece (counterexample E1 below);
   - if `openDirs(v) > 0`, `v` itself was adjacent to a passable non-A boundary cell; the group
     may lose its only open witness and become SEALED (counterexample E2).
   Outside a pure A− step (an opened barrier, or another toggle creating new A cells) the
   neighbour condition on `v` alone is **not sufficient**: new A cells can attach to `g` and flip
   OPEN→SEALED even when `openDirs(v) == 0` (counterexample E7). Guard the fast path with a
   batch-level pure-A− predicate.
2. **Topology condition.** The existing full `fastNegates(g, v)` hit already proves **both**
   things: `B\{v}` is one in-page local component and `G\{v}` is one global group. The current
   code already exploits this to skip `reblockPages` and the block-graph flood
   (`removeA:2290-2350`). "Restoring `v` as A would be a pure append to one existing block/group"
   is exactly equivalent to `T1 + no global split`, and `fastNegates` is a sufficient,
   shell-local certificate for it. There is no independent "A+ fast-negation condition" for
   topology — A+ can only merge, never split. The useful refinement is to **split the witness**:
   - `F_in` 6-connected but `F_out` not reachable inside the 3×3×3 shell ⇒ local topology is still
     unchanged (`T1`); skip re-partitioning, but still run the exact global split probe;
   - local condition fails (`F_in` empty or disconnected) ⇒ classify `B\{v}` by BFS (≤4096 cells):
     `T1` ⇒ same as above; `T0`/`T2` ⇒ fall back to the current full re-partition, or do in-place
     block surgery as an optional second step.
   `PageTopology` (the lazy label/cell view) is stale even on a hit and must stay dirty; only the
   ownership partition (`PageBlocks`) is kept. A full page re-partition is **not** required when
   `B\{v}` stays connected.
3. **Seal vs topology decoupling.** Under pure A−, seal verdicts are a function of unchanged
   `c(p)` and the new partition; they need no flood and no `boundaryOf` scan. Topology detection
   reads only A and block ownership. So after a witness failure only topology work is needed, not
   seal re-evaluation. Two caveats: (a) the global split still needs an exact connectivity check
   (block-graph flood or tiny DFS); "local" probing of `B\{v}` alone is insufficient at page
   boundaries (counterexample E3); (b) for an old OPEN group that splits, per-piece verdicts need
   the `c(p)` distribution; the old group flag is not enough. With the per-block `c(p)` summary
   already present in the worktree, a piece is derivable in O(#blocks) when its blocks are
   settled; otherwise leave `openValid=false` and let the lazy `isOpen` resolve only unknown cells.

**Expected effect on the measured `isOpen`-split cases** (structural, not re-measured here):
at baseline, `door_close` and the final `wall_perblock_build` step and the whole-batch wall build
lose the SEALED cache because the group splits; `isOpen` then scans the whole group
(`REPORT.md` §2.1: `door_close` isOpen p50 25.49 ms; §2.2: final wall-build step 31.98 ms;
§2.3: whole-batch wall build isOpen p50 28.64 ms). The sealed-inheritance rule marks **every**
split piece SEALED from the old cached verdict, with no scan. `interior_put` already reuses the
old SEALED verdict. The remaining cold `isOpen` cases in that report are A+ / barrier-opening /
merge cases and are outside this A− design.

---

## 1. Model and code map

### 1.1 Objects

- `A` = star-closed passable cells (`map.isStarClosed(p)` = passable and all six axis rays hit a
  barrier). Groups are the 6-connected components of A. `A` and `B_G = N6(A_G) \ A_G` are
  disjoint; `c(p)` counts open boundary directions.
- `PageBlocks[page]`: canonical page-local 6-connected components of `A ∩ page`, represented by
  one ownership block per component. Always maintained for non-empty pages.
- `PageTopology[page]`: lazy, derived view (SINGLE / MULTI / COMPLEX labels, cell lists, sizes).
  Invalidated on every A membership change by `AIndex`'s page listener (`pageChanged`).
- `AIndex` value = `(blockId << 32) | indexInBlock`; `blockOwner[b]` gives the group.
- `fastNegates(g, v)` (`SealEngine.java:2447-2519` at baseline; `:2664` in the current worktree)
  is called after the detach and before any re-partitioning. Block owners are still old, so
  `ownerOfValue` resolves shell cells to groups.

### 1.2 Definitions used in this note

For a cell `p`:

```
c(p) = |{ d in {+x,-x,+y,-y,+z,-z} :
            neighbour(p,d) is out-of-domain
            or (neighbour(p,d) is in-domain, passable, and not in A) }|
```

`isOpen(g)` ⇔ `OR_{p in A_g} c(p) > 0` ⇔ `B_G` contains a passable cell. `contribution(p)`
(`:1541-1558`) computes `c(p)`.

For `v ∈ A_pre`, let:

- `P = page(v)`, `B =` the page-local component of `A_pre ∩ P` containing `v`,
- after the detach, `S = B \ {v}` (the old block's cell list with `v` swap-removed),
- `T0`: `S = ∅`; `T1`: `S` is non-empty and 6-connected in `P`; `T2`: `S` has `k ≥ 2`
  6-connected components,
- `G' = G \ {v}` and its components `C_1..C_k` (`k = 1` means no split).

### 1.3 Exact `fastNegates` semantics — connectivity is 6-adjacency inside the 27-cell box

The "26-neighbour witness" name refers to the 3×3×3 shell around `v`; the paths inside it are
**not** 26-connected. `SHELL_ADJ[i]` (`:110-129`) is built by changing exactly one of `dx,dy,dz`
by ±1, so it is 6-adjacency restricted to the 27-cell box. `shellFlood` (`:2522-2541`) is a
6-connected BFS in that box. This matters for any new probe or documentation: the proof uses
face-connected paths inside the shell. (The Javadoc at `:2449-2462` is consistent with this; some
older prose says "26-adjacency" loosely.)

Witness conditions as implemented:

1. `F_in =` A cells of `g` that are in-page face neighbours of `v`; `F_in ≠ ∅`.
2. `F_in` must be 6-connected within `A_g ∩ N26(v) ∩ P` (the 27-cell shell, in-page).
3. `F_out =` cross-page A face neighbours of `g`; every `F_out` cell must be 6-connected to
   `F_in` inside `A_g ∩ N26(v)` (paths may cross pages, still inside the shell).

A hit proves both:

- **Local:** `B\{v}` is 6-connected in `P`. Every `u ∈ B\{v}` has a `B`-path to `v`; its last
  step enters `v` from an in-page face neighbour `w ∈ F_in`, and the prefix avoids `v`. All
  `F_in` cells are mutually reachable in `B\{v}` (the shell paths avoid the centre). Hence
  `u` reaches all of `F_in` and `S` is one component. This is why a hit skips re-partitioning.
- **Global:** all six face neighbours of `v` lie in one component of `A\{v}` (in-page ones in
  `B\{v}`, each cross-page one connected to `F_in` in the shell). Any path through `v` can be
  rerouted along these neighbours; `G\{v}` is connected.

So the existing hit is a **combined** witness. It is sufficient but not necessary for either
property; splitting the two properties is the main topology opportunity (Section 6.2).

---

## 2. Lemmas

### Lemma 1 — A cells never face the domain boundary; `c(p)` for `p ∈ A` counts only passable non-A neighbours

`isStarClosed(p)` requires `allSixHit(p)`: `minX(y,z) < x < maxX(y,z)` etc. For `x = 0` there is
no barrier at a smaller x, so `minX < 0` is impossible. Thus `p ∈ A` has all six neighbours
in-domain, and every neighbour is a barrier, an A cell, or a non-A passable cell. Hence
`c(p) = |N6(p) \ A|` for `p ∈ A` (no out-of-domain term). Still count `neighbour < 0` as open in
any defensive implementation: it cannot happen for valid A but a synthetic/buggy state must not
be treated as sealed.

### Lemma 2 — `c(p)` invariance under a pure A− step

Let `T` be the set of toggled cells, all of which were A before and become barriers, and assume
no new A cell is created (`plus = ∅`, which follows automatically when all toggles were A cells —
see Lemma 3). Then `A' = A \ T`, and for every `p ∈ A'`:

```
c_{A'}(p) = c_A(p)
```

Proof: the only cells whose A/passability status changes are `q ∈ T`; before `q` was passable-A
(not counted by `c(p)`), after `q` is a barrier (not passable, not counted). Every other
neighbour of `p` is unchanged. ∎

In `applyChanges` the batch-level predicate

```
pureARemoval = allBarrierToggles && minus.size() == toggles.size()
```

is exact: `minus` is always a subset of the toggled old-A cells, and if any toggle was a
passable non-A cell then `minus.size() < toggles.size()`. (`allBarrierToggles` at `:2040-2048`
already requires `plus.isEmpty()`; keep that check defensively.) Under this predicate all toggled
cells are A, so `A' = A \ minus` and no group gains cells or merges.

### Lemma 3 — what a general placement batch can do

Placing barriers only removes passable cells; a cell that was a barrier can never become A via
placement (A requires passability). New A cells (`plus`) are therefore old **passable non-A**
cells that become star-closed. Two consequences:

1. If a new A cell `w` is adjacent to an old A cell `p`, then `w` was a passable non-A neighbour
   of `p` before, so `c(p)` **decreases by 1** when `w` becomes A (and `w` joins `p`'s group).
   A new A cell `w` has its own `c'(w)`; if `c'(w) = 0`, a group that was OPEN only through `w`
   can become SEALED even though every removed cell had `c(v) = 0`.
2. A barrier placed at a non-A passable cell `u` removes an open-boundary neighbour from any
   adjacent A cell; `c(p)` can decrease without any new A cell being involved.

For a single toggle `v ∈ A` no new A cell is created (any cell whose ray goes through `v`
already had a barrier beyond `v`, because `v ∈ A`); `plus` is empty. In a **mixed batch**,
other toggles at non-A cells can create `plus`; see E7. A pure-Passable batch (opening a barrier)
is different again: new passable non-A cells and new A cells both occur, so neither Lemma 2 nor
Lemma 4 applies. This note does **not** apply to barrier→passable ("break block") edits.

### Lemma 4 — sealed downward closure

If `G` is SEALED before a barrier-placement-only batch and `C` is any 6-connected component of
`A'` with `C ⊆ G` (for example any post-split piece, or a subset after multi-cell removal), then
`C` is SEALED after the batch. This holds even if `plus ≠ ∅` elsewhere.

Proof: `G` sealed means every `p ∈ G` has `c(p) = 0`, i.e. no in-domain passable non-A neighbour
and, by Lemma 1, no out-of-domain direction. After placing barriers, any surviving `p ∈ G` has
`c'(p) ≤ c(p) = 0` (a passable neighbour can only become a barrier or a new A cell). A new A cell
`w` adjacent to `G` would have been a passable non-A neighbour before, contradicting `c = 0`;
so no new cell joins `G`'s pieces. Hence all `c'` on `C` are 0 and `C` is sealed. ∎

Equivalently in boundary-set form: every passable cell of `B_C` is a passable cell of `B_G`;
`B_G` has none.

### Lemma 5 — other groups are untouched by a pure A− removal

If `h ≠ g` is another old group, no cell of `h` can be 6-adjacent to `v` (otherwise `h = g`).
Under pure A− the only map/A change is `v`; every cell of `h` and all its neighbours are
unchanged, so `c(p)` and the verdict of `h` are unchanged. A passable non-A neighbour `w` of `v`
that is also on `B_h` remains passable and on `B_h` after the removal. If `v`'s face neighbour
were an A cell of another group, the group partition would already be invalid; reject it as a
defensive fallback (Section 3.1).

### Lemma 6 — verdicts from the new partition

Let `C_1..C_k` be the components of `G\{v}` under pure A−. Then

```
open(C_i) = OR_{p in C_i} c(p),   open(G) = c(v) OR OR_i open(C_i)
```

because `c` is unchanged on survivors and `v` is gone. This is the complete seal update; no B
scan is needed beyond knowing the `c` distribution.

---

## 3. Proposal (1): exact "seal verdict cannot change" condition

### 3.1 The condition

For a single-cell A− removal of `v` from group `g`, define

```
openDirs(v) = #{d : neighbour(v,d) is out-of-domain
                    or (neighbour(v,d) is in-domain
                        and passable
                        and NOT (a.containsKey(q) and ownerOfValue(q) == g))}
```

In a valid state the last clause is just "passable non-A", because an A cell adjacent to `v`
must belong to `g` (groups are the 6-connected components). Then:

```
openDirs(v) == 0  <=>  every face neighbour is in-domain
                        and is a barrier, or an A cell of g.
```

In words, the user's condition "no passable cell that is not A of this group" is exact **provided
all six directions are in-domain and A-of-another-group is rejected**. For `v ∈ A` the domain
condition is automatic (Lemma 1); page boundaries are ordinary in-domain neighbours. `v` itself
is A→barrier and is not part of `c(v)`; its own cached `c(v)` must simply be dropped.

Implementation notes:

- Do not read `a.getContrib(v)` after `applyChanges`' invalidation loops; they clear `v` and its
  neighbours. `contribution(v)` on the post-removal state is cheap (6 neighbour probes) and equal
  to the pre-removal value: before, `v` was A (not counted by itself); after, `v` is barrier (not
  passable). `v`'s `c` never depends on its own class. Compute it in the `minus` loop or once per
  singleton group.
- A valid-state `c(v) == 0` equals `openDirs(v) == 0`. If any A neighbour belongs to a different
  group, treat as inconsistent and take the exact/fallback path.

### 3.2 What follows (and from what)

Under **pure A−** (Lemma 2):

| old verdict of `G` | `openDirs(v)` | no split (`k=1`, `G'=G\{v}`) | split (`k≥2`, components `C_i`) |
|---|---|---|---|
| SEALED | 0 (forced) | SEALED (unchanged) | every `C_i` is SEALED (Lemma 4) |
| OPEN | 0 | OPEN (unchanged): `OR_{G'} c = OR_G c = 1` | at least one `C_i` is OPEN; others may be SEALED (E1) |
| OPEN | >0 | OPEN iff some `p∈G', c(p)>0`; else SEALED | each `C_i = OR_{C_i} c`; all may be SEALED |
| SEALED | >0 | impossible | impossible |

At the whole-map level the predicate "some group is OPEN" is also preserved when `c(v)=0`
(SEALED stays no-open; OPEN keeps at least one open piece). Per-group / per-id verdicts are
what can change on a split (row 2), and `isOpen(g)` is a per-group API.

So the user's statement is true in these precise senses:

- `openDirs(v)=0` means `v` was **not** an open witness and no passable boundary cell is
  orphaned by deleting `v`. For pure A− the passable boundary set of `G'` is exactly the old
  passable boundary set: any passable `w ∈ B_G` is adjacent to some old A cell; if it were
  adjacent only to `v`, then `w` would be a passable non-A neighbour of `v`, contradicting
  `c(v)=0`. Conversely no new passable boundary cells appear (removal cannot make a barrier
  passable).
- If old `G` was SEALED, no condition on split is needed: all descendants are SEALED (Lemma 4).
- If old `G` was OPEN and `openDirs(v)=0` and `G` does not split, the verdict is retained.
- If old `G` was OPEN and `openDirs(v)>0`, `v` was part of the open boundary; the verdict may
  flip to SEALED (E2), so the condition correctly does not claim invariance.

### 3.3 What does **not** follow

1. **A split can change per-group verdicts / the group id mapping.** For an old OPEN group, a
   sealed piece can appear after a split (E1), and the largest piece inherits old id `g`. The old
   `openFlag[g]` is therefore not a valid verdict for `g` after a split, even when `c(v)=0`.
   Only the aggregate "at least one piece is open" is preserved.
2. **`c(v)=0` says nothing about connectivity.** A 1-cell-thick sealed bridge has `c(v)=0` at
   its middle cell and still splits the group (E3/E5 style). Topology needs its own probe
   (`fastNegates` or local block BFS + global flood).
3. **The condition is not sufficient outside pure A−.** New A cells (`plus`) adjacent to `G` can
   lower `c(p)` of survivors and join the group; a barrier at a non-A passable cell can remove
   an open witness. E7 has `openDirs(v)=0` at the removed cell but the old OPEN group becomes
   SEALED. Require the pure-A− guard (or a stronger explicit check that no `plus`/toggled
   non-A cell is adjacent to `G`).
4. **Multi-cell removals need the sum, not just one cell.** If `G` loses `R = {v1..vm}`, the
   surviving `c` values are unchanged, so no-split verdict = `OR_{p∈G\R} c(p) = oldOpen if
   Σ_{v∈R} c(v)=0`; if some removed cell had `c>0`, the group may become SEALED even though a
   particular `v` has `c(v)=0`. For old SEALED, Lemma 4 still gives all pieces SEALED regardless
   of `m`.
5. **`openDirs(v)=0` does not mean the group stays OPEN** when it was old OPEN but splits and the
   piece inheriting `g` has no `c>0` cell (the old witness may be in another piece).

### 3.4 Counterexamples (also regression tests)

All coordinates are in a 16³ domain unless stated; all unlisted cells are barriers. Passable
non-A cells are written "shadow".

**E1 — old OPEN, `c(v)=0`, split; largest piece (inherits `g`) is SEALED.**
Passable set: `L1 = {x∈2..4, y∈2..4, z=5}` (9 A cells), `v=(5,3,5)`, `u=(6,3,5)`,
`w=(7,3,5)` shadow, and the escape column `{(7,y,5): 4≤y≤15}` shadow. `A = L1 ∪ {v,u}` (11
cells). `c(v)=0`; `c(u)=1` (adjacent to `w`); only `u` is open, so `G` is OPEN. Removing `v`
leaves sealed `L1` (size 9) and open `{u}` (size 1); `L1` is the largest piece and inherits `g`.
`fastNegates` fails locally: `F_in={(4,3,5),(6,3,5)}` is disconnected in the 3×3×3 box.
Expected after patch: `splits=1`; `isOpen(g)==false`, open new group size 1; **do not copy
`openFlag[g]=true`**.

**E2 — full witness hit, `c(v)=1`, old OPEN becomes SEALED.**
Passable set: `A = {(x,5,5): 2≤x≤7}` (6 cells), `w=(8,5,5)` shadow, escape column
`{(8,y,5): 6≤y≤15}` shadow. `G` is OPEN only through `v=(7,5,5)` adjacent to `w`. `F_in={(6,5,5)}`
(one bit, connected), `F_out=∅` ⇒ `fastNegates` full hit. Removing `v` leaves `A={x=2..6}` and
`w` no longer touches A; `G'` is SEALED. The witness hit proves topology only; the seal cache
must still be invalidated/recomputed (and cannot be "retained OPEN"). `c(v)=1` is the signal.

**E3 — local `T1` but global split at a page boundary; old SEALED, both pieces SEALED.**
Domain `32³`. `B = {x∈12..15, y∈5..7, z∈5..7}` (36 A cells), `v=(15,6,6)`, `u=(16,6,6)`
(right-page single cell). `G=B∪{u}` (37 cells), fully surrounded by barriers, so SEALED;
`c(v)=0`. `F_in` (five in-page face neighbours) is 6-connected inside the shell; `F_out={u}`
has no 6-path in the shell to `F_in` because `u` has no other A neighbour in page 1 ⇒ witness
`LOCAL_ONLY`. `B\{v}` is connected (`T1`), but `u` is separated globally (`splits=1`, sizes
35+1). This is the counterexample to "local topology probing is enough": the global block-graph
(or tiny) flood is still required. No `reblockPages` is needed for `T1`. Old SEALED ⇒ both
pieces SEALED.

**E4 — witness `FAIL_LOCAL`, but `B\{v}` is `T1` via a longer in-page path.**
Domain `16³`, z=5. A = perimeter of the 5×5 ring `x∈5..9, y∈5..9` (16 cells), all other cells
barriers. `v=(7,5,5)`. `F_in={(6,5,5),(8,5,5)}` is disconnected in the 3×3×3 shell (interior
cells are barriers), so `fastNegates` misses; `B\{v}` is a 15-cell path, connected (`T1`), and
there are no cross-page A neighbours. Local BFS classifies `T1`; no re-partition is needed. The
exact tiny/global probe still runs on the pending group (`floodTiny` for 15 survivors; the
block-graph version would see one seed class and early-stop). This is the case the current
witness does not exploit.

**E5 — thin bridge: `c(v)=0` and split.** A 3-cell straight line `x=6..8, y=6, z=6`;
`v=(7,6,6)`. `c(v)=0`; `F_in` = the two ends (disconnected in the shell); `T2`/global split
into two sealed singletons. Shows `c(v)=0` ≠ no split; old SEALED ⇒ both pieces SEALED by
Lemma 4.

**E6 — old OPEN, `c(v)=0`, no split: retain OPEN.**
Domain `16³`: A = box `x∈4..6, y∈4..6, z∈4..6` (27 cells); `w=(3,4,4)` shadow and escape column
`{(3,y,4): 5≤y≤15}` shadow. `G` OPEN because `p=(4,4,4)` sees `w`; `v=(5,5,5)` interior has
`c(v)=0`; `fastNegates` hits and removal does not split. After patch, `isOpen(g)` should be O(1)
and `verdictCached(g)==true`, `openFlag[g]==true`; no member scan.

**E7 — mixed batch: `c(v)=0` but a `plus` cell flips OPEN→SEALED; pure guard required.**
Domain `16³`, z=5. Before the batch: A = `{(5,5,5),(6,5,5)}`; escape cells
`{(7,y,5): 6≤y≤15}` shadow; `w=(7,5,5)` shadow; all else barriers. `p=(6,5,5)` sees `w`, so `G`
is OPEN; `c(v=(5,5,5))=0`; `c(p)=1`. Batch toggles: `v` → barrier (A−), and `u=(7,9,5)`
(passable non-A) → barrier. The second toggle makes `w` and `(7,6..8,5)` star-closed (new A:
`plus` of size 4); they join `p`. After the batch `A'={(6,5,5),(7,5,5),(7,6,5),(7,7,5),(7,8,5)}`
and every cell has `c=0`: the group becomes SEALED even though `c(v)=0` and `v` was an A cell.
`minus={v}`, `toggles={v,u}` ⇒ `minus.size()!=toggles.size()` ⇒ not pure A−; the fast verdict
retention must not run. The general invalidation + `isOpen` computes SEALED correctly.

---

## 4. Proposal (2): page-local topology and the "restore" condition

### 4.1 Three readings of "re-placing a barrier / A+ placement fast-negation"

**(R1) "Placing the barrier at `v`" = the removal itself.** Then the existing condition is
`fastNegates(g, v)`, evaluated on the **post-removal** A state (v absent from A and a barrier in
the map, block owners still old). A full hit already implies `B\{v}` is one local component and
`G\{v}` is one group; the current code uses this to skip both `reblockPages` and the split
flood (`removeA:2290-2350`). **Yes, it already covers the topology part.** The condition is
sufficient, not necessary; misses do not imply a local change.

**(R2) "Re-adding `v` as A and checking an A+ fast-negation condition."** There is no A+
fast-negation for topology in the current engine, and restoring `v` is not a test: A+ can only
merge. Adding `v` back to `A' = A\{v}` always makes `v` part of one local block/group (it joins
its adjacent neighbours), regardless of whether `S=B\{v}` had 1 or 5 components. So "restore
succeeds" is tautological and proves nothing. What *is* meaningful is the **pure-append**
condition:

> Adding `v` back would attach to exactly one existing page-local block (no merge of distinct
> blocks) and exactly one global group (no merge of distinct groups).

This is equivalent to `T1` (all in-page A face neighbours in one component of `A'∩P`) **and**
no global split (all A face neighbours in one component of `A'`). `fastNegates` is a sufficient
shell-local certificate for both; the local BFS + block-graph flood is the exact test. So (R2)
reduces to the same property as (R1).

**(R3) "A+ placement fast-negation" = the `allBarrierToggles` SEALED preservation or the
worktree's `preservesSealedOnBreak`.** Those are **seal-verdict** rules, not topology rules; they
say nothing about whether `B\{v}` changes. Do not derive a topology skip from them. (The
worktree's `preservesSealedOnBreak` is a complementary A+ single-break rule; it is unrelated to
A− topology and is not needed/used here.)

### 4.2 What "page-local topology is unchanged" means exactly

Pre-removal `A∩P` has local components `{B, C1, C2, ...}`. After removing `v`:
`A'∩P = (A∩P)\{v}`.

- `T1`: the components are `{B\{v}, C1, C2, ...}`. As a **block-identity partition** the block
  set is unchanged (`b` still owns `B\{v}`); `PageBlocks.aCount--`, block cell list shrinks.
  `blockIds` may stay in old order; the canonical BFS discovery order can differ, and `verify()`
  already compares the partition up to order (`:3366-3420`).
- `T0`: components are `{C1, C2, ...}`; `b` must be removed from `PageBlocks` (or the page
  becomes `null` if empty).
- `T2`: components are `{S1..Sk, C1, ...}`; `b` must be replaced by `k` blocks, at least the
  cells of `S` re-tagged.

Neither `T1` nor `T0` requires scanning/re-partitioning the whole page; `T2` needs work only on
`S`, not on `C1..`.

`PageTopology` (labels, `cells`, `sizes`, `aCount`) is **not** the same thing: `a.remove(v)`
calls `pageChanged(page)` (`:1209-1228`), which nulls `pageTopo[page]` and marks the page dirty
even on a hit. A stale `PageTopology` would have the wrong `aCount`, still list `v`, and wrong
component sizes; it must not be retained verbatim. The existing code's lazy rebuild is correct.
Optional in-place repair (remove `v` from its component list/labels) is possible but not
recommended: it saves only archive/diagnostic rebuilds, not `isOpen` (which never reads
`PageTopology`). If one wants it, it must handle SINGLE/MULTI, `offsets`, `visitStamp`/`visitClass`
identity, and COMPLEX (no lists); see Section 6.3.

### 4.3 Exact witness decomposition

`fastNegates` can return three outcomes (Section 8 signature). Table:

| outcome | conditions on shell | what is proven | safe action |
|---|---|---|---|
| `NEG_FULL` | `F_in` 6-connected in shell; `F_out = ∅`, or every `F_out` reachable from `F_in` in shell | `T1` + global no split | existing fast path: skip reblock **and** flood |
| `NEG_LOCAL_ONLY` | `F_in` 6-connected in shell; some `F_out` not reachable in shell | `T1` only | skip reblock; still run exact global split probe (block-graph or tiny) |
| `NEG_FAIL_LOCAL` | `F_in = ∅` or `F_in` not 6-connected in shell | nothing (`B={v}` if `F_in=∅`; otherwise `T1`-via-longer-path / `T2` unknown) | BFS `B\{v}`: `T1` ⇒ treat as `LOCAL_ONLY`; `T0`/`T2` ⇒ existing full reblock path (or optional local repair) |

Notes:

- `F_in = ∅` ⇔ `B = {v}` (`T0`): if `B` had another cell, a `B`-path from `v` would start with an
  in-page A face neighbour. So `T0` is known without BFS.
- `NEG_LOCAL_ONLY` already implies `T1`; no BFS is needed for it. This is a strict, safe
  improvement over "full hit or full reblock+flood".
- On `NEG_FAIL_LOCAL`, BFS `B\{v}` (using the old block's cell list) decides `T1` vs `T2`
  exactly; this generalises the shell witness for in-page detours like E4. `T1` from BFS plus
  "no cross-page A face neighbour" also proves global no split (all six neighbours in `B\{v}`),
  but keeping the pending flood is simpler and preserves existing metrics.
- **Global check is still required** unless `NEG_FULL` or (`T1` and no cross-page A face
  neighbour). E3 shows local `T1` with a global split.

### 4.4 Pre-state vs post-state (get this right in code)

`fastNegates` must be called **after** the detach (`a.remove(v)` and the block swap-remove) and
**before** any re-partitioning, exactly as now:
- The centre `v` must be absent from `A`; pre-state shell checks are meaningless because every
  face neighbour of an A cell is trivially "reachable through `v`".
- Block ownership still refers to the old blocks; `ownerOfValue(a.get(q))` gives `g` for shell
  A cells. After `reblockPages` the tags are new blocks; after `addA` groups may have merged.
- The map already contains the final barrier state for this batch (`map.setBarrier` ran before
  `removeA`, `:1987-1988`), which is required for `contribution(v)` and for any `map.isPassable`
  check used by the `plus` guard.
- In a mixed batch, `plus` cells are not yet A during `removeA` (they are added in `addA`), so
  topology probes see `A \ minus`; A+ additions to the same pages are processed later by
  `incrementalPageAdd`. Do not use `plus` in the topology proof; only in the pure-A− guard.

---

## 5. Proposal (3): seal re-evaluation is unnecessary; what is needed is topology only

### 5.1 Decoupling statement

For pure A−:

- `isOpen`/seal verdict = function of `c` on survivors (unchanged) and the new component
  partition; no map boundary scan, no `boundaryOf`, no flood.
- Split detection = function of A/block ownership only; no `c`, no `map.isPassable`, no
  `openValid/openFlag`.

The two can and should be computed independently. The current `applyChanges` is already
decoupled at the query level (`isOpen` lazy), but it still invalidates seal state eagerly on
every affected group and invalidates `c` around removed cells, even though Lemma 2 says those
`c` values cannot change. Those invalidations are conservative (correct, just extra future work
and lost cache). A safe fast path removes them only for pure A−.

### 5.2 What `isOpen` can retain/derive after a single-cell pure A− (state table)

| old cache state | condition | action on `openValid/openFlag` |
|---|---|---|
| `openValid && !openFlag` (SEALED) | any all-barrier placement batch (plus empty), or even plus elsewhere (Lemma 4) | **retain** `g` valid/SEALED; every split piece is valid/SEALED; no scan |
| `openValid && openFlag` (OPEN) | pure A−, no split, `openDirs(v)==0` | **retain** OPEN for `g` (set valid after the loop; `c` sum over removed cells is 0) |
| `openValid && openFlag` (OPEN) | pure A−, split, or `openDirs(v)>0` | cannot copy the flag; derive each piece from `c` distribution if settled, else leave dirty |
| `!openValid` | any | leave dirty; `isOpen` resolves only unknown cells (per-block summary) |

Details:

- **Old SEALED:** `openValid[g]` may be left untouched during invalidation if the batch is
  placement-only; after split, the new ids created in `processRemovalGroup` get
  `openValid=true, openFlag=false`. `g` (largest piece) already has valid SEALED. This is valid
  for multi-cell removals too. (It does not depend on `c(v)=0`; SEALED forces all `c=0`.)
- **Old OPEN, no split, `openDirs(v)=0`:** since `OR_{p∈G'} c(p) = OR_{p∈G} c(p) = true`, `g`
  stays OPEN. Set `openValid[g]=true; openFlag[g]=true` after `removeA` (provided
  `gSize[g] == oldSize - removedCount`, i.e. no split; live; old cache valid; pure batch; and
  `Σ_{removed} c == 0`). Do not require `contrib` caches to be known.
- **Old OPEN, no split, `openDirs(v)>0`:** may become SEALED (E2) or stay OPEN. With the
  per-block `c` summary, if all blocks of `g` are settled, compute:
  `any blockOpenKnown[b] > 0` ⇒ OPEN; else if all `blockUnknown[b]==0` ⇒ SEALED; else leave
  invalid. Without the summary, leave invalid and let lazy `isOpen` scan; its `c` cache is
  preserved by Lemma 2 if invalidation is skipped.
- **Old OPEN, split:** each piece `C_i` is `OPEN` iff some block in it has a known positive
  `c`; `SEALED` iff all its blocks are settled (`blockOpenKnown==0 && blockUnknown==0`); else
  leave invalid. `processRemovalGroup` has `compBlocks[i]` arrays, so this is O(#blocks of the
  split) with the worktree's block summary; do **not** copy `oldFlag[g]` (E1). Without the
  summary, lazy `isOpen` per piece resolves with `c` caches intact.
- **Old cache invalid:** do not invent flags; `isOpen` computes only unknown cells. If all
  blocks are settled from a previous warm scan, the block summary can also answer directly.
- **Dead groups:** `freeGroup` clears; `isOpen` returns false.

### 5.3 Contribution-cache invalidation

`applyChanges:2077-2086` currently calls `invalidateContribAround` for every toggle, every
`plus` cell and every `minus` cell. `invalidateContribAround(p)` clears `c` for `p` and all six
neighbours (`:2209-2217`). Under pure A−:

- `c(p)` for every survivor is unchanged (Lemma 2), including neighbours of removed cells;
- `c(v)` for a removed cell is no longer used; `AIndex.remove(v)` already sets the dense
  `contribDense[page][local]` slot to `-1` (`AIndex.remove:224-247`), and for sparse pages there
  is no cache;
- with the worktree's per-block counters, `dropCellContribution(v, block)` must still be called
  before `a.remove(v)` to decrement the removed cell's entry (`blockOpenKnown` if it was known
  positive, `blockUnknown` if unknown); the counter adjustment is correct whether or not the
  neighbour invalidation ran first, but skipping the neighbour invalidation keeps survivors
  known and avoids recomputation.

**Recommended:** when `pureARemoval`, skip the `invalidateContribAround` loops entirely (only
`AIndex.remove`/`dropCellContribution` for the removed cells). When not pure (any `plus`, any
non-A toggle, any barrier opening), keep the current invalidation. This is an independent
correctness-preserving optimization and directly supports cheap `isOpen`.

---

## 6. Recommended algorithm (minimal, bug-avoiding, phased)

### 6.1 Phase A — pure-A− seal cache and `c`-cache preservation (low risk)

Goal: never cold-scan for a pure A− group when the old verdict/cache already determines the new
one; no topology change in this phase.

#### Batch-level guard and snapshots (`applyChanges`)

At the same place snapshots are taken (`:2035-2048`), after `allBarrierToggles` is known:

```java
final boolean pureARemoval = allBarrierToggles && minus.size() == toggles.size();
long[] removedOpenSum = null;      // per old group; sum of c(removed cells)
if (pureARemoval) {
    removedOpenSum = new long[oldNextGroupId];
    for (int i = 0; i < minus.size(); i++) {
        long p = minus.get(i);
        long v = a.get(p, MISSING);            // still old A state
        int og = ownerOfValue(v);
        if (og >= 0 && og < oldNextGroupId
                && wasOpenValid[og] && wasOpenFlag[og]) {
            removedOpenSum[og] += contribution(p);   // post-map / pre-A is fine
        }
    }
}
```

`contribution(p)` here uses the final map (barriers placed) and old A; `p` is still in A, so
`a.containsKey(p)` is true, but `p` itself is not a neighbour; for any neighbour `q`:
before/after values agree (`v` was A, now barrier, counted by neither). So this equals the
pre-removal `c(p)`.

#### Open-flag invalidation (`:2069-2075`)

```java
for (int g = 0; g < oldNextGroupId; g++) {
    if (!affected[g] || oldSizeSnapshot[g] <= 0) continue;
    boolean keepSealed = allBarrierToggles && wasOpenValid[g] && !wasOpenFlag[g];
    if (!keepSealed) {
        openValid[g] = false;
        openFlag[g] = false;
    }
    result.bDirtyGroups++;   // optional: only count when actually dirtied
}
```

`keepSealed` is sound for every all-barrier placement batch by Lemma 4 (the worktree's current
code already does this). If you want the minimal pure-A− restriction, use `pureARemoval` instead
of `allBarrierToggles`; both are safe.

#### Contribution invalidation

```java
if (!pureARemoval) {
    for (EngineChange c : toggles) invalidateContribAround(pack(c));
    for (int i = 0; i < plus.size(); i++) invalidateContribAround(plus.get(i));
    for (int i = 0; i < minus.size(); i++) invalidateContribAround(minus.get(i));
}
// pure A-: AIndex.remove / dropCellContribution already remove the removed cells; survivors'
// c(p) is unchanged (Lemma 2), so no neighbour invalidation.
```

#### Pass `pureARemoval` and old-sealed info into `removeA` / `processRemovalGroup`

Recommended signatures:

```java
private void removeA(LongList minus, BatchResult result,
                     boolean pureARemoval, boolean[] oldSealed);

private void processRemovalGroup(int g, LongList removed, BatchResult result,
                                 boolean pureARemoval, boolean oldSealed);
```

`oldSealed[g] = oldSizeSnapshot[g] > 0 && wasOpenValid[g] && !wasOpenFlag[g]` (the cache is
already kept valid by the loop above). `keepSealed` inside `processRemovalGroup` should use
`oldSealed` (before invalidation), not just `openValid[g]`; after the loop they agree for kept
groups, but passing the snapshot is clearer and robust if the invalidation policy changes.

In `processRemovalGroup`, for the split case (`compBlocks.length > 1`), for each target id `id`
(`g` for `baseI`, new ids otherwise):

```java
if (keepSealed) {
    openValid[id] = true;
    openFlag[id] = false;
} else if (pureARemoval && derived >= 0) {   // derived from block summary
    openValid[id] = true;
    openFlag[id] = (derived == 1);
} else {
    openValid[id] = false;
    openFlag[id] = false;
}
```

where for the old OPEN/pure case:

```java
// returns 1 (provably OPEN), 0 (provably SEALED), -1 (unsettled)
private int settledVerdict(int[] blocks) {
    boolean unknown = false;
    for (int b : blocks) {
        if (b < 0 || blockCells[b] == null) return -1;
        if (blockOpenKnown[b] > 0) return 1;
        if (blockUnknown[b] > 0) unknown = true;
    }
    return unknown ? -1 : 0;
}
```

For the no-split path (`compBlocks.length <= 1`), after `removeA`/`addA` complete, add a
restoration loop (only if `!result.fallbackUsed`):

```java
if (pureARemoval && !result.fallbackUsed) {
    for (int g = 0; g < oldNextGroupId; g++) {
        if (!live(g) || !wasOpenValid[g] || !affected[g]) continue;
        int expected = oldSizeSnapshot[g] - minusCountByGroup[g];
        if (gSize[g] != expected) continue;             // split (or not this group)
        if (wasOpenFlag[g] && removedOpenSum[g] == 0) {
            openValid[g] = true;
            openFlag[g] = true;          // old OPEN, c(v)=0, no split
        } else if (wasOpenFlag[g]) {
            int d = settledVerdictOfGroup(g); // 1/0/-1 via block summary
            if (d >= 0) { openValid[g] = true; openFlag[g] = (d == 1); }
        }
        // old SEALED kept valid by the invalidation loop
    }
}
```

The existing `allBarrierToggles` block (`:2106-2118`) keeps working; if `keepSealed` already kept
`g`, it just re-sets the same flags. Note `gSize[g]==expected` is exactly "no split for group
`g`" under pure A− because `expected` is the total survivor count of that group.

**Counters:** add additive fields rather than changing `fastNegated`/`fastNegationMisses`
semantics:

```java
public int fastSealKept;      // old SEALED/open verdict retained on a pure A- group
public int fastSealDerived;   // piece verdicts derived from c/block summary after split
public int sealOpenSplitUnsettled; // pieces left dirty for lazy isOpen
```

`bDirtyGroups` semantics ("invalidated or newly created") is slightly conservative if you keep
valid flags; either keep incrementing or add a note in the report. Do not silently change
existing CSV columns without documenting.

### 6.2 Phase B — split the witness; local block probe on failure (topology)

Goal: avoid `reblockPages` whenever the page-local block `B\{v}` is still one component; keep
the exact global split probe. No seal code in this phase.

#### Step 1: `fastNegates` returns an outcome

```java
private static final int NEG_FAIL_LOCAL = 0;
private static final int NEG_LOCAL_ONLY = 1;
private static final int NEG_FULL = 2;

private int fastNegates(int g, long v) {
    // ... build shellMask / inPageMask exactly as today ...
    long fIn = inPageMask & SHELL_FACE_BITS;
    if (fIn == 0L) return NEG_FAIL_LOCAL;
    long reachedIn = shellFlood(fIn & -fIn, inPageMask);
    if ((fIn & ~reachedIn) != 0L) return NEG_FAIL_LOCAL;
    long fOut = shellMask & SHELL_FACE_BITS & ~inPageMask;
    if (fOut == 0L) return NEG_FULL;                 // all A neighbours in one in-page block
    long reachedAll = shellFlood(fIn, shellMask);
    return (fOut & ~reachedAll) == 0L ? NEG_FULL : NEG_LOCAL_ONLY;
}
```

No behavior changes for `NEG_FULL`; existing tests for hit/miss counters hold (`NEG_LOCAL_ONLY`
and `NEG_FAIL_LOCAL` are both a "miss" in the existing counter sense, still followed by a
flood). Recommended new counters: `fastNegationLocalOnly`, `fastNegationFailLocal`.

#### Step 2: record the removed cell's old block (only needed for `NEG_FAIL_LOCAL` BFS)

In `removeA`'s detach loop we already have `b` and `g`. Before/while detaching:

```java
int[] removedBlock = new int[nextGroupId];   // -1 none, -2 multiple
Arrays.fill(removedBlock, -1);
...
int g = blockOwner[b];
removedBlock[g] = (removedBlock[g] == -1) ? b : -2;
```

For a group with `removed.size()==1`, `removedBlock[g]` is its old block id.

#### Step 3: block BFS classifier (`T0/T1/T2`)

```java
/**
 * Classify the old block b after its cell v was detached (blockCells[b] now holds S=B\{v}).
 * Returns -1 on invariant failure (caller falls back), 0 = empty (T0), 1 = connected (T1),
 * >=2 = number of in-page components (T2). Read-only: only reblockLabels/reblockQueue scratch.
 */
private int classifyRemovedBlock(int b, int page) {
    if (b < 0 || blockCells[b] == null || blockPage[b] != page
            || pageBlocks[page] == null) return -1;
    LongList cells = blockCells[b];
    int n = cells.size();
    if (n == 0) return 0;
    int[] label = reblockLabels;                 // int[4096] scratch
    Arrays.fill(label, -1);
    long[] raw = cells.raw();
    for (int i = 0; i < n; i++) {
        long p = raw[i];
        if (a.pageOf(p) != page) return -1;
        label[AIndex.localOf(p)] = -2;
    }
    int[] q = reblockQueue;
    int comps = 0;
    for (int i = 0; i < n; i++) {
        int start = AIndex.localOf(raw[i]);
        if (label[start] != -2) continue;
        int head = 0, tail = 0;
        q[tail++] = start; label[start] = comps;
        while (head < tail) {
            int li = q[head++];
            // same six guarded in-page neighbours as computePagePartition (:539-584)
            // ... if label[ni] == -2 { label[ni] = comps; q[tail++] = ni; }
        }
        comps++;
    }
    return comps;   // 1 or >=2
}
```

`T0` is known as `removedBlock` blockCells.size()==0 (equiv `F_in==0`) without BFS; `T1` if
`comps==1`.

#### Step 4: rework the fast-negation decision in `removeA`

```java
LongList noReblockRemoved = new LongList();   // replaces fastRemoved; FULL + LOCAL_ONLY + T1
...
if (fastNegationEnabled && removed.size() == 1) {
    int v = removed.get(0);
    int out = fastNegates(g, v);
    if (out == NEG_FULL) {
        result.fastNegated++;
        noReblockRemoved.add(v);
        continue;
    }
    result.fastNegationMisses++;

    boolean localOnly = (out == NEG_LOCAL_ONLY);
    if (!localOnly && removedBlock[g] >= 0) {
        int page = a.pageOf(v);
        int cls = classifyRemovedBlock(removedBlock[g], page);
        if (cls == 1) localOnly = true;      // T1 discovered by local BFS
        // cls == 0 (T0) or >=2 (T2): leave for exact reblock (or Phase C surgery)
    }
    if (localOnly) {
        result.fastNegationLocalOnly++;      // new counter
        noReblockRemoved.add(v);
        pending.add(new PendingRemoval(g, removed));
        continue;                            // page NOT added to normalTouched
    }
}
pending.add(new PendingRemoval(g, removed));
for (int i = 0; i < removed.size(); i++) normalTouched.add(a.pageOf(removed.get(i)));
```

Key points:

- A `LOCAL_ONLY` / `T1` group is still put in `pending`, so `processRemovalGroup` runs the exact
  global split probe (`floodBlockGraph` for survivors ≥ `TINY_GROUP_CELLS`, `floodTiny` below).
  Only the page re-partition is skipped.
- `fastRemoved` is replaced by `noReblockRemoved`; after `reblockPages`, for each `v` in it whose
  page is **not** in `normalTouched`, do `PageBlocks.aCount--` and `markAdjDirtyAround(page)`.
  Decrement per removed cell (a page can have several FULL/local hits from different groups).
  Keep the existing throw if `pageBlocks[page]==null`.
- The ordering must be preserved: mark adjacency dirty for local-only pages **before**
  `processRemovalGroup` (the existing loop is before `emptyGroups`/pending; keep it there).
- If the page is in `normalTouched` because another group's removal needs a full reblock, skip
  the `aCount--`; `reblockPages` computes the exact count and the pending group's flood then runs
  on the new blocks. `T1` proof is unaffected by other groups' removals (different local blocks).
- `emptyGroups` and groups with `removed.size()>1` stay on the existing path.
- `fastNegationEnabled=false` skips both `fastNegates` and the local BFS (existing exact path).

Correctness of skipping `reblockPages` on `LOCAL_ONLY`/`T1`: the old block `b` still owns exactly
`B\{v}`, which the shell proof or BFS proved 6-connected in `P`; every other local component is
untouched; so `PageBlocks` remains the canonical partition (up to order). `markAdjDirtyAround`
is still required because removing `v` may delete cross-page contacts; `rebuildPageAdjacency` and
`addAdjEdge` read current A values and reject dead/foreign blocks. `floodBlockGraph` uses the old
blocks (all valid) and seeds the blocks of the surviving A face neighbours of `v`; for `T1` the
in-page seed is `b`, and cross-page seeds are the other blocks. `floodTiny` also works on valid
blocks. `processRemovalGroup` re-owns whole blocks on a global split; no cell tags change.

**Optional no-flood shortcut:** if `T1` and `v` has **no** surviving cross-page A face neighbour
(all six A neighbours in `B\{v}`), then all face neighbours are in one block, so global no split
is already proven; the pending flood can be skipped (like `NEG_FULL`). Counter/tests change
(`SealEngineFastNegationTest` currently asserts every miss runs one flood; `rowByRow...` line
398). Either do not take this shortcut in the first patch or add it with updated tests.

### 6.3 Phase C — optional `T0`/`T2` in-place block surgery, and optional `PageTopology` repair

Only worth doing after Phase B is verified and only for pages with **exactly one removed cell
this batch** (`removedPerPage[page]==1`; no other group's removal can later force a reblock, so
the surgery cannot conflict with `reblockPages`).

`classifyRemovedBlock` can be extended to return component cell lists (reuse
`reblockCells/reblockOffsets/reblockSizes` scratch). Then:

- **T0** (`B={v}`): remove `b` from `pageBlocks[page].blockIds`; `freeBlock(b)` (unlinks from the
  group; clears `blockAdj`, counters); `aCount--`; if no blocks remain, `pageBlocks[page]=null`;
  `markAdjDirtyAround(page)`. Global flood still needed if `gSize>0` (surviving cross-page
  neighbours seed other blocks). No reblock.
- **T1**: just `aCount--`, `markAdjDirtyAround(page)` (same as Phase B).
- **T2** (`k≥2` components): build `k` new blocks from `B\{v}`:
  for each component `i`, copy its cells into a `long[]`, `int nb = newBlock(page, g, arr, len)`,
  rewrite `a.put(cell, encode(nb, j))` for its cells; then `freeBlock(b)`; replace `b` in
  `pageBlocks[page].blockIds` by the `k` new ids; `aCount--`; `markAdjDirtyAround(page)`. All
  components are still owned by `g`; the subsequent `processRemovalGroup` flood/tiny will re-own
  them if the group splits globally. `ownerBlockRelabels`/`ownerPagesReblocked` semantics need
  deciding: this is neither a full page reblock nor a global split; add `localBlockSplits` /
  `localCellsRetagged` counters rather than corrupting existing ones. Free order: allocate new
  blocks first, then `freeBlock(b)`, then install the new `PageBlocks` (avoid reusing `b` while
  old `blockIds` still references it). New blocks start with `blockUnknown = size` (and
  `blockOpenKnown = 0`); copy their counters from the per-cell `c` cache, or call
  `rebuildBlockCounters(page)` after installing `PageBlocks`, if you want Phase A's
  `settledVerdict` to stay precise right after a T2 surgery.
- **Do not** attempt T0/T2 surgery when `removedPerPage[page]!=1`, when `pageBlocks` is
  inconsistent, or when any invariant check fails: leave state untouched and let `reblockPages`
  handle it. The existing `try { removeA ... } catch { rebuildIndexFromMap }` remains the final
  safety net, but local methods should validate before mutating.

`PageTopology` repair is **not recommended**: the listener has already nulled it;
`settleTopology`/archive rebuild is cold and not on `isOpen`. If implemented later it must
handle MULTI component removal/`offsets` shifting and COMPLEX (no labels/cells); leave dirty on
any doubt. A cheap alternative is to leave `pageTopo=null` but, if you want, keep a side log of
`(page, v)` removals to patch a rebuild — not needed for correctness.

### 6.4 Cost/complexity (no new measurements)

- Phase A: O(1) per affected old group + 6 neighbour probes per removed cell (only when old
  cache valid/open); no member scans for retained verdicts. With block summary, pieces derive in
  O(#blocks). Skips `invalidateContribAround` (≤7 `invalidate` writes per minus cell) and avoids
  moving survivor cache entries to unknown. Expected to remove cold `isOpen` for A− cases where
  the old group was SEALED and split (E3/door_close/wall closing) and for OPEN no-split with
  `c(v)=0`.
- Phase B: `NEG_LOCAL_ONLY` costs the same shell probes as today and avoids `reblockPages` on that
  page (≤4096-cell scan + BFS + block allocation + cell tag rewrites). `NEG_FAIL_LOCAL` adds one
  BFS over `B\{v}` (≤4095 cells, in-page) before falling back; `T1` avoids reblock; `T0/T2` pays
  that extra BFS but reuses existing reblock. The global flood cost is unchanged.
- Phase C: O(|B\{v}|) per T0/T2 page, vs O(4096) plus rewrites for full reblock; extra code and
  invariants are the real cost.

---

## 7. Edge cases (requested checklist and additional ones)

| Case | Effect / required handling |
|---|---|
| **Open old group, `c(v)=0`, no split** | Retain OPEN (Phase A). `isOpen` O(1) if cache retained; `c` caches kept valid. |
| **Open old group, `c(v)>0`, no split** | Verdict may flip OPEN→SEALED (E2). Must invalidate/derive from settled blocks; never blindly retain. `v` was an open-boundary witness. |
| **Open old group, split** | Each piece is `OR c`; at least one open if `c(v)=0`, possibly both/mixed; largest `g` may be SEALED (E1). Do not copy old flag; derive per piece or invalidate. |
| **Sealed old group, any pure A−** | All pieces SEALED (Lemma 4); even multi-cell removals; retain `g`; mark split children SEALED. `c(v)=0` is forced. |
| **Sealed old group + split (`door_close`, last wall block)** | Same; current `allBarrierToggles` restoration only handles `gSize==expected` (no split), hence misses this. Phase A fixes it via `oldSealed` propagation into `processRemovalGroup`. |
| **Tiny group (<512 survivors)** | `fastNegates` is attempted before the tiny split choice; a full hit already skips `floodTiny` (existing tests). `NEG_LOCAL_ONLY`/`T1` still go to `processRemovalGroup`, which uses `floodTiny` because `survivors<TINY`; blocks remain valid, so no reblock needed. `T2` fallback reblocks then `floodTiny`. Sparse pages (<24 A) have no per-cell cache and `blockUnknown` covers all cells; old flags/`c(v)` still work. `TINY_GROUP_CELLS` must not be baked into correctness (tunable; threshold checked on survivors). |
| **Multi-group contacts** | No valid A-A edge between groups; a pure A− removal leaves other groups' `c`, adjacency and verdicts unchanged (Lemma 5). `affected` marks only `g` for a pure single removal. In mixed batches, other groups may be affected by other toggles; guard per batch/group. A passable non-A neighbour shared with another group is unchanged and keeps that group open. If a face neighbour is A of another group → invalid state, fallback. |
| **`page` boundary (page face / edge / corner)** | Ordinary in-domain neighbours; `F_out` is cross-page A face neighbours, `F_in` in-page. `F_in=∅` at a page corner means `B={v}` (`T0`), not "no neighbours"; cross-page A neighbours may still keep `g` connected (flood/tiny). Full witness on page face/edge/corner tested by existing `singlePlacementFastPasses...`. `markAdjDirtyAround(page)` must dirty page + all face-neighbour pages; adjacency lists referencing freed/changed blocks are rebuilt from current A. E3 is a page-boundary local-T1/global-split case. |
| **Full page (4096 A cells)** | `B` may be the whole page. `T1`: block stays, `aCount=4095`, `blockIds` unchanged, `PageTopology` stale/dirty, adjacency dirty. No page removal. `a.densePage` remains dense. `PageBlocks` invariants/verify pass. Nothing special about 4096 for the local BFS/Pending. |
| **COMPLEX page (>8 local components)** | `PageBlocks` still has one block per local component; `PageTopology` COMPLEX has no labels/cells (rebuild only). Local probe works on block `b`; Phase C T2 can create more blocks. Do not rely on `PageTopology.labels` for local classification; use `blockCells[b]`/`AIndex`. |
| **Last A cell of group** | `gSize[g]==0` after detach → `emptyGroups`; no `fastNegates`, no verdict (dead group). Page added to `normalTouched`; `reblockPages` frees blocks and sets `pageBlocks[page]=null` if empty; `freeGroup` clears cache. `isOpen` false for dead. Do not apply Phase A OPEN retention (guard `live(g)`); old cache freed. |
| **Last A cell of page (group larger)** | `B={v}` (`T0`), `gSize>0` possible only via cross-page neighbours. Phase B fallback reblock handles (or Phase C T0 removes block/page). Global flood is required; seeds are other-page blocks. |
| **Removed block `B` has other cells but `F_in` empty** | Impossible: a connected `B` with another cell gives an in-page face neighbour path. So `F_in=∅` safely implies `T0`; still validate in code. |
| **`B\{v}` splits locally but group stays connected across pages (`T2` local, no global split)** | Page topology changes (block must split, `k` blocks); global flood seeds are multiple blocks (the pieces) and early-stops if cross-page contacts reconnect them. Do not skip reblock/flood on `NEG_FAIL_LOCAL`; Phase C T2 surgery or fallback reblock. |
| **Local `T1`, global split (E3)** | `NEG_LOCAL_ONLY` or BFS T1; skip reblock, still run block/tiny flood; `splits=1`, group re-owned. Never treat local T1 as global no-split. |
| **Witness hit but `c(v)>0` (E2)** | Topology fast path valid; seal verdict invalid; Phase A must not retain OPEN because `removedOpenSum>0`. Existing allBarrierToggles only preserves old SEALED (it is old OPEN), so it correctly falls through to isOpen. |
| **Mixed batch / `plus` nonempty (E7)** | `pureARemoval=false`: no Phase A seal retention; keep general `invalidateContribAround`; `isOpen` recomputes. Topology: `removeA` runs before `addA`; local T1/NEG_LOCAL still safe on `A\minus`; `incrementalPageAdd` later handles new cells/pages; do not include `plus` in topology proof. `allBarrierToggles` is false if `plus` nonempty; sealed inheritance for old SEALED still sound even with plus (Lemma 4) if you choose to relax, but keep the conservative guard initially. |
| **Barrier opening (`purePassableBatch`) / "destroy block" in game** | Out of scope: `c` changes (new passable non-A and new A cells), old SEALED may become OPEN (`shadow_break`), plus may be large; neither Lemma 2 nor 4 applies. Existing candidate/invalidation logic must remain. Do not reuse `openDirs(v)` rule for a barrier that is opened; the toggled cell becomes passable/A itself and is not an A−. |
| **Mixed barrier placements at A and non-A cells** | Unless `minus.size()==toggles.size()`, not pure: a non-A placement can lower `c(p)` of adjacent A or create `plus`; skip Phase A seal shortcut. Topology `NEG_LOCAL`/local T1 may still apply per single-cell group if the proof is on `A\minus`; keep `pureARemoval` guard on the seal part only (or gate all new fast paths on pure for minimal risk). |
| **Duplicate/conflicting changes in one batch** | `minus.size()<toggles.size()` for duplicate/same-cell entries → pure guard false; fall back to existing behavior. The existing engine filters no-op toggles; do not assume `toggles` unique for your predicate. |
| **Multiple groups lose a cell in one batch** | Each group independently: `fastNegates`/local BFS per group; `noReblockRemoved` per page; a page can be reblocked because of one group while another is `NEG_FULL`/`LOCAL_ONLY` (skip `aCount--` for reblocked pages; reblock uses current A and group owners; flood for pending groups uses new blocks). Phase C surgery restricted to one removed cell per page to avoid conflicts. |
| **Page with multiple removed cells from different groups** | Phase B T1 can still be valid per block (other groups' blocks are separate local components); no `removedPerPage` restriction needed for T1 (no block mutation). If any group falls back to full reblock, page is reblocked and all pending floods run on new blocks. `aCount` is decremented only for pages not in `normalTouched`. |
| **`fastNegationEnabled=false`** | Existing exact path: no witness, no local probe; miss=0. Phase A seal/cache retention is independent of the switch; if it should be excluded for clean A/B, gate it with the same flag or a new property. Document which benchmark CSV columns change. |
| **Fallback / invariant failure** | If `classifyRemovedBlock` throws or returns unexpected (page mismatch, missing block, inconsistent `pageBlocks`), do not commit local surgery; add page to `normalTouched` and let `reblockPages`+flood run. Existing `try/catch` around `removeA`/`addA` calls `rebuildIndexFromMap()` on `RuntimeException` (map already exact), which resets topology/contrib/open flags. After fallback, skip Phase A restoration. |
| **After `fallbackUsed`** | `rebuildIndexFromMap` recomputes all groups/`c`/block counters; do not overwrite with pre-batch snapshots. Guard all restoration with `!result.fallbackUsed`. |
| **Empty batch / no-op toggles** | Return early as today; no fast path. |
| **Sparse page** | `AIndex.contribDense[page]==null`; `getContrib=-1`; `blockUnknown` counts all cells; no `c` cache to preserve. `contribution`/`contribution(v)` work. Phase A still uses old `openFlag`/`c` sums; `isOpen` slow layer recomputes (bounded by 23 cells/page). |
| **`PageTopology` stale vs `PageBlocks`** | Always null/dirty `PageTopology` on `a.remove`; never use old `PageTopology` labels for `T1/T2` classification. `verify()` requires `pageTopo` only when non-null and clean; dirty pages are skipped. |

---

## 8. Integration map, signatures, counters

### 8.1 Existing methods to touch (baseline line refs; names stable)

| Method | Baseline lines | Change |
|---|---|---|
| `fastNegates(int g, long v)` | 2468-2519 | return `int` outcome; no change to shell logic |
| `removeA(LongList minus, BatchResult result)` | 2254-2360 | extra params `pureARemoval`, `oldSealed`; record `removedBlock[g]`; outcome handling; `noReblockRemoved`; local T1; aCount loop |
| `processRemovalGroup(int g, LongList removed, BatchResult result)` | 2362-2445 | extra params; `keepSealed`; derive piece verdicts from block summary |
| `applyChanges(List<EngineChange>)` | 1880-2134 | `pureARemoval`, `removedOpenSum`; keepSealed invalidation; skip contrib invalidation for pure A−; pass args; post-loop restore OPEN |
| `invalidateContribAround` / new `invalidateContribCell` | 2209-2217 | skip for pure A−; worktree's per-block counter adjustment |
| `contribution(long p)` | 1541-1558 | reuse for `c(v)`; no change |
| `rebuildBlockCounters`, `isOpen` | worktree-only | Phase A derivation uses `blockOpenKnown/blockUnknown` |
| `PageTopology` / `pageChanged` | 1209-1228 | no change (leave dirty); optional repair only in Phase C |
| `verify()` | 3181-3458 | add tests; no invariant change required |

### 8.2 New/helper signatures (suggested)

```java
private static final int NEG_FAIL_LOCAL = 0;
private static final int NEG_LOCAL_ONLY = 1;
private static final int NEG_FULL = 2;

private int fastNegates(int g, long v);                    // outcome, see 6.2
private int classifyRemovedBlock(int b, int page);         // -1 fallback, 0 T0, 1 T1, >=2 T2
private int settledVerdict(int[] blocks);                  // 1 OPEN, 0 SEALED, -1 unsettled
private int settledVerdictOfGroup(int g);                   // same, walking g's block list
private void restorePureARemovalVerdicts(...);             // optional extraction from applyChanges
```

For the current worktree, `blockOpenKnown[b]`/`blockUnknown[b]` are per ownership block and are
maintained by `newBlock/freeBlock/reblockPages/incrementalPageAdd/rebuildAll`, `isOpen`,
`invalidateContribCell`, and `dropCellContribution`. Phase A's skip-invalidation must preserve
their invariant: for every live block, `blockOpenKnown[b] == #cells with cached c>0`,
`blockUnknown[b] == #cells with c unknown` (sparse: all unknown). If you skip `invalidateContribAround`
for pure A−, the only cache change is removal (`dropCellContribution` + `AIndex.remove`), so the
invariants stay true; verify with `verify()` plus a dedicated counter test if possible.

### 8.3 Counters (suggested additive fields)

```java
public int fastNegationLocalOnly;   // single-A- witness local-only (skip reblock, flood runs)
public int fastNegationFailLocal;   // F_in empty/disconnected (local BFS attempted)
public int fastLocalBlockT1;        // FAIL_LOCAL resolved to T1 by BFS, no reblock
public int fastSealKept;            // old verdict retained (sealed or open no-split)
public int fastSealDerived;         // piece verdicts derived from block c summary
public int fastSealUnsettled;       // pieces left dirty for lazy isOpen
public int localBlockSplits;        // Phase C T2 / T0 operations
```

Do not repurpose `fastNegated` (still only full shell witness hits), `fastNegationMisses`
(still any single-A- group not full-witnessed), `splits` (global group splits only), or
`ownerPagesReblocked`/`ownerCellsReblocked` (full `reblockPages` only). If local T1 skips a
reblock, those owner counters legitimately drop; update any exact assertions in tests/benchmarks
and document the change in the report.

### 8.4 Interaction with the current worktree (observed uncommitted changes)

At last read, the worktree already has:

1. `blockOpenKnown`/`blockUnknown` fields and `rebuildBlockCounters(page)`; maintained in
   `reblockPages`, `incrementalPageAdd`, `reblockAllPagesFromRawGroups`, `newBlock/freeBlock`,
   `isOpen`, `invalidateContribCell`, `dropCellContribution`. `isOpen` now (a) returns OPEN
   immediately if any block has `blockOpenKnown>0`, (b) skips blocks with `blockUnknown==0`.
2. `allBarrierToggles`-gated sealed inheritance: the invalidation loop keeps `openValid[g]` for
   old valid SEALED groups; `processRemovalGroup(..., allBarrierToggles)` computes
   `keepSealed = allBarrierToggles && openValid[g] && !openFlag[g]` after a split and sets
   `openValid` for new ids; `removeA` passes the flag. This implements the **sealed-split**
   part of Phase A (using the broader, sound `allBarrierToggles` guard, not just pure A−).
3. `preservesSealedOnBreak` + `fastBreakSealed`: an A+ (barrier→passable) single-break verdict
   fast path, plus `AIndex.hasContribCache`. This is complementary, **not** part of A−; it must
   not be used to justify A− topology or the `openDirs(v)` rule. The report's `shadow_break`
   (barrier opening, old SEALED→OPEN) is exactly a case this A+ path must not claim.
4. `invalidateContribAround` still invalidates neighbours, and `removeA` still reblocks every
   witness miss. The worktree does not yet split the witness, use a local BFS, or skip `c`
   invalidation for pure A−; nor does it retain old OPEN verdicts.

What remains from this design against that snapshot (in order of value/risk):

- **(A1)** Add `pureARemoval` and skip `invalidateContribAround` for pure A−; this preserves
  `c` caches / block counters and makes `isOpen` faster even when `openValid` is dirty.
- **(A2)** Retain old OPEN on pure A−, no split, `c(v)=0`; derive split-piece verdicts from
  `settledVerdict(compBlocks[i])`. The sealed-split piece is already done; the old OPEN split
  path (E1/E2) currently leaves new pieces dirty.
- **(B1)** Split `fastNegates` into `FULL`/`LOCAL_ONLY`/`FAIL_LOCAL`; on `LOCAL_ONLY` skip
  `reblockPages` but keep the pending flood.
- **(B2)** On `FAIL_LOCAL`, BFS `B\{v}` for `T1`; fallback reblock for `T0/T2`.
- **(C)** Optional T0/T2 local block surgery; optional `PageTopology` repair; optional relaxed
  sealed inheritance for plus-nonempty placement batches (Lemma 4 permits it).
- Documentation: fix "26-connected" wording where it means 6-adjacent inside the 27-cell shell;
  update `MAINTAINING`/`docs/12` fast-negation section and counters.

Also check `keepSealed` in the worktree: it reads `openValid[g] && !openFlag[g]` *after* the
invalidation loop, which is safe only because that loop now keeps valid SEALED groups when
`allBarrierToggles`. Passing an explicit snapshot (`oldSealed[g]`) is more robust if the
invalidation policy is ever tightened (e.g., to `pureARemoval`).

---

## 9. Tests and verification

### 9.1 Existing tests that constrain the change

- `SealEngineFastNegationTest`
  - `expectSingleFastPass` asserts hit: `fastNegated=1`, `miss=0`, `floodRuns=0`,
    `pagesRebuilt=0`, `fallbackFloods=0`, `splits=0`. Keep: `NEG_FULL` must not change.
  - `outOfPageNeighbourNeedsALocalPathBackIntoThe26Shell`: far case is `LOCAL_ONLY` (F_in
    connected, F_out not) — still `fastNegated=0`, `miss=1`, `floodRuns=1`, `fallbackFloods=1`
    (tiny group); skipping reblock does not change those. `pagesRebuilt` is not asserted there.
  - `emptyOrDisconnectedInPageNeighboursFallBackConservatively`: corner case is `T0` (`B={v}`)
    and line case is `T2`; Phase B must leave them on the reblock fallback (unless Phase C is
    implemented and tests updated). `floodRuns=1`, `fallbackFloods=1`, `splits` unchanged.
  - `tinyGroupSinglePlacementIsFastNegatedWithoutCellFlood`: full hit, unchanged.
  - `rowByRowSingleCellWallBuildMostlyFastNegatesAndClosureSplits`: line 398
    `assertEquals(misses, floods, ...)` encodes "each witness miss runs exactly one flood".
    `NEG_LOCAL_ONLY` and BFS-T1 still add pending and run a flood, so this holds; if you add the
    optional no-cross-neighbour no-flood shortcut or Phase C T0/T2 without pending flood, update
    this assertion and expected counts. `ownerPagesReblocked` is not asserted here.
  - `multiCellRemovalsAndMixedGroupBatchesStayExact`: multi-cell no fast; mixed Room A full hit
    unchanged; Room C tiny flood unchanged. Phase A must not alter counts (`fastNegated`,
    `fastNegationMisses`, `floodRuns`). Note mixed batch test expects `fastNegated=1`; keep.
  - random differential on vs off: only partition/`removedA`/`addedA`/`splits`/`groupsAfter`
    compared; our changes should not alter these. Add a verdict oracle (see below).
- `SealEngineFloodTest`
  - `singlePlacementFastPasses...` / line 161-170: full hit, no reblock, `pageTopo` null. Keep.
  - line 187-206 corner R1: `T0` must still fall back to reblock (Phase B), `pagesRebuilt>=3`,
    `floodRuns=1`, `fallbackFloods=0`; if Phase C T0 is implemented, `pagesRebuilt`/owner
    counters may change; update with care. This test expects `r2.pagesRebuilt >= 3` from the
    R1 flood; `T0` local surgery still leaves the global flood visiting other pages, so likely
    remains, but verify.
  - line 450-486: `openClosedVerdictsAreLazyAndSealedCacheSurvivesBarrierPlacement`: full hit
    on sealed group retains `verdictCached`; barrier→passable then back is not pure A− and must
    not be optimized by Lemma 2/4; keep existing lazy recomputation. Good regression for the
    pure guard.
  - whole-wall split tests and A+ tests: Phase A must not change split pieces' partition; only
    flags.
- `TwoLevelOwnershipTest`: `assertOwnershipExact`, random edits; single-cell misses that become
  `NEG_LOCAL_ONLY` lower `ownerPagesReblocked`; assertions are `<=3` except A+ cases; run full.
- `SealEngineRandomTest`, `VariableDomainTest`, `SealEngineBoundaryTest`: run as `MAINTAINING`
  requires. Variable-domain cases exercise `neighbor`/page boundaries; E3 should be added with
  a domain where page boundary matters (32³ or variable 24×…).

### 9.2 New regression tests (recommended)

1. **`sealedSplitInheritsSealed`** — E3 or door-close shape: before, `isOpen(g)==false`,
   `verdictCached(g)`; remove split cell; assert `splits==1`, both groups `!isOpen`,
   `verdictCached` true, `verdictCached` for both (cachedAfter == groups), no `isOpen` scan
   needed (optional: assert `contrib` not queried via counters).
2. **`openSplitLargestCanBeSealed`** — E1: assert old open; after split sizes 9 & 1; the size-9
   (old id `g`) is SEALED, size-1 OPEN; no wrong retention.
3. **`fastHitWithOpenBoundaryDoesNotRetainOpen`** — E2: full hit, old open, `c(v)=1`; after
   removal `isOpen(g)==false`; `fastNegated==1`; topology no split.
4. **`openNoSplitZeroOpenDirsRetainsOpen`** — E6: full hit, `c(v)=0`; after, `isOpen==true`,
   `verdictCached==true`; optionally `fastSealKept>=1`.
5. **`mixedPlusCanFlipVerdict`** — E7: `minus.size()!=toggles.size()`; old OPEN; after SEALED;
   asserts `fastNegated==0` or whatever, `splits==0`; ensures pure guard.
6. **`localOnlySkipsReblockStillFloodsAndSplits`** — E3 scaled to ≥512 survivors so
   `floodBlockGraph` runs: assert `fastNegationMisses==1`, `fastNegated==0`,
   `fastNegationLocalOnly==1`, `ownerPagesReblocked==0`, `floodRuns==1`, `splits==1`, sizes
   `35/1` or scaled; `verify`.
7. **`failLocalT1RingSkipsReblock`** — E4 ring: `fastNegationMisses==1`,
   `fastNegationFailLocal==1`, `fastLocalBlockT1==1`, `ownerPagesReblocked==0`, `splits==0`
   (tiny group flood runs and early-stops), `isOpen` retained sealed (old sealed).
8. **`localT1GlobalSplitAtPageBoundary`** — E3 (small or large): explicit cross-page case.
9. **`pureRemovalPreservesContribCaches`** — white-box in package `dev.starbeam.engine`: build
   engine, call `isOpen` to warm, record `a.getContrib(p)` for a neighbour/survivor, remove an
   interior cell, assert cached `c` for survivors unchanged (not `-1`) and `blockOpenKnown/
   blockUnknown` invariant; compare `contribution(p)` to old value.
10. **Differential verdict oracle** — after each random edit, for every live group compute
    `bruteOpen(g) = any p∈members: neighbour out-of-domain or passable non-A` independently,
    assert `e.isOpen(g)==bruteOpen(g)` and `verdictCached(g)==true` after querying all groups;
    run with fast negation on and off, pure and mixed batches, tiny/large shapes. Also compare
    `currentPartition()` and `groupMembers` sets.
11. **Counter invariants after fallback** — force an exception path or corrupt? At least test
    that `rebuildIndexFromMap` + counters match; `verify()` after each.
12. **PageTopology dirty invariant** — after full hit, `pageTopologyOf(page)==null`,
    `hasDirtyTopology()`, `settleTopology` rebuilds with `aCount-1`; `verify()`.

### 9.3 Oracle for seal state (brute force)

```java
static boolean bruteOpen(SealEngine e, BinaryStarMap m, int g) {
    for (long p : e.groupMembers(g)) {
        for (int d = 0; d < 6; d++) {
            long q = BinaryStarMap.offset(p, d);
            if (!m.contains(q)) return true;              // open vacuum
            if (m.isPassable(q) && e.groupOf(q) < 0) return true;
        }
    }
    return false;
}
```

Compare with `e.isOpen(g)` plus `verdictCached` after warm; and with the state table's
expectations. Also compare `e.groupMembers(g)` / `currentPartition()` to the pre-edit partition
minus removed cells for topology.

### 9.4 Commands (not run by this task)

Per `MAINTAINING`: at minimum `SealEngineFloodTest`, `SealEngineFastNegationTest`,
`TwoLevelOwnershipTest`, `SealEngineRandomTest`, `VariableDomainTest`; full `mvn -o -q test`
(engine module or reactor) and `Round2Bench`/isopen-split harness with fast negation on/off if
lead wants A/B. Do not run heavy benchmarks from this read-only task.

---

## 10. Limitations / open points

- This note derives and recommends; it contains no new measurements. Statements about expected
  `isOpen` savings are structural and tied to the existing `REPORT.md` baseline.
- The user's phrase "existing A+ placement fast-negation condition" has three readings
  (Section 4.1). Only R1/R2 (same no-split property) is usable for topology; R3 is seal-only.
  If the user meant a different A+ rule, it is not present in the baseline code.
- The current worktree is moving during this analysis; line numbers/counters in Section 11 may
  be stale by the time this is read. Method-level invariants are the durable part.
- Full per-piece derivation in every OPEN-split case still needs the block summary's unknown
  cells to be resolved; if too many cells are unknown, lazy `isOpen` remains O(unknown cells),
  not O(1). Task-14's full block sum/unsettled-list design is the right complement; this note's
  minimal retention handles the SEALED split and OPEN no-split cases without it.
- Phase C (`T0/T2` in-place surgery) complicates block/owner metrics and `verify()`; keep it
  behind tests and a feature flag if added. It is not required to capture the main win (seal
  verdicts + skipping reblock for T1/LOCAL_ONLY).
- `PageTopology` repair is deliberately omitted; if archive export/warm-topology latency becomes
  a target, a separate incremental repair design is needed.
- Out of scope: barrier→passable (A+ / `shadow_break`), merges, `boundaryOf` optimization,
  per-page `c` aggregation beyond using the worktree's block summary.

---

## 11. Quick summary for the lead

1. **(1) Condition is exact with guard:** `openDirs(v)=0` (all six in-domain; each barrier or A
   of `g`) plus **pure A−** (all toggles were A→barrier; `minus.size()==toggles.size()`).
   Consequences: old SEALED ⇒ every surviving piece SEALED even on split/multi-removal; old OPEN
   + `c(v)=0` + no split ⇒ OPEN; old OPEN split ⇒ mixed possible, don't copy the flag; `c(v)>0` ⇒
   verdict may flip (E2). Not a topology condition; not valid with `plus`/barrier-opening (E7).
2. **(2) Existing `fastNegates` full hit already covers page-local topology:** it proves
   `B\{v}` connected and `G\{v}` connected; current `removeA` already skips reblock + flood.
   "Restore as pure append to one block/group" is equivalent to `T1`+no-split; `fastNegates` is
   a sufficient shell certificate. Decompose into `FULL` / `LOCAL_ONLY` (`F_in` connected,
   `F_out` not in shell ⇒ skip reblock, still flood) / `FAIL_LOCAL` (BFS `B\{v}`: `T1` ⇒ same;
   `T0`/`T2` ⇒ reblock fallback/optional surgery). `PageTopology` stays dirty; `PageBlocks` kept
   for `T1`.
3. **(3) Seal re-evaluation is unnecessary under pure A−:** use the state table (old SEALED all
   pieces; old OPEN `c(v)=0` no split retain; otherwise derive via block summary `settledVerdict`
   or leave dirty). Skip `invalidateContribAround` for pure A− (keep `dropCellContribution`).
   Topology failure still needs **global** connectivity (block/tiny flood); local BFS alone is
   not enough (E3). The current worktree already has sealed-split inheritance + block counters;
   remaining high-value items are `pureARemoval` cache/verdict work, OPEN retention/derivation,
   and the `LOCAL_ONLY`/BFS-T1 reblock skip. This should turn the A− cold `isOpen` cases
   (`door_close`, final wall-build split, whole-batch wall build) into retained/derived O(1)
   verdicts, while A+ / barrier-opening / merge cases remain outside this design.

---

*Source reading: `SealEngine.java` and `AIndex.java` read in full at `HEAD 842cf93`, plus the
uncommitted worktree diff present during the task. Counterexample coordinates (E1–E7) are
suggested as regression tests; no production code or benchmark was modified/run by task-13.*
