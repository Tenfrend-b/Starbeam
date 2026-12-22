# Path B + fast-negation final — A+ incremental-block fix (round 2)

Frozen source: worktree `starbeam-twolevel`, detached HEAD `9a1346b` + uncommitted changes.
Date 2026-12-21, final SealEngine written 19:21:11; full clean test 19:28; no source edits after.

## Final SHA256 / files to copy to main `starbeam/`

| File | SHA256 |
|---|---|
| `starbeam-engine/src/main/java/dev/starbeam/engine/SealEngine.java` (181,346 B) | `31E585687CEB82BD69CDE2E840C839E3CF665F5AB06F458DFB472CE5CC91D206` |
| `starbeam-engine/src/main/java/dev/starbeam/engine/PageBlocks.java` (unchanged) | `C2AD65C6F8A3F8626A3605EDB1DF8FA03D046F49CFB098B1FC124A50A6256530` |
| `starbeam-engine/src/main/java/dev/starbeam/engine/AIndex.java` (unchanged, comments only) | `07C16A0FCFBBEF548BCCE9310949D1A7EDA83A8495188372228A91E4492ED788` |
| `starbeam-engine/src/test/java/dev/starbeam/engine/SealEngineFloodTest.java` (unchanged) | `65438864644CF6E9B775B0D5C378A679DC0ED6CCB957D60899E08272C92542C0` |
| `starbeam-engine/src/test/java/dev/starbeam/engine/SealEngineFastNegationTest.java` (unchanged) | `54A5CD5C6B0F8E7D34258A8DEAC76AD9E349DCB31097D655DCC1246D85EE1547` |
| `starbeam-engine/src/test/java/dev/starbeam/engine/TwoLevelOwnershipTest.java` (+1 A+ test) | `9E79A5BE6B5B354E07A54776D578715F96009B983761D92B0A23F0218C73A9E5` |
| `starbeam-engine/src/test/java/dev/starbeam/engine/TwoLevelBench.java` (+ A+ scenarios) | (regenerate hash if needed) |

`mvn -o -q clean test` from worktree: **149 tests, 0 failures/errors**
(engine 107 = previous 106 + `aPlusIncrementalOwnershipAvoidsWholePageRewrite`; core/paper/reference 42).
Existing tests unchanged except the earlier 3 `SealEngineFloodTest` fast-negation updates.

## What changed (A+ only)

`addA` no longer calls `reblockPages(touchedPages)`; it calls **`incrementalPageAdd(plus, result)`**
(new method, ~250 lines in SealEngine). A− path, fast-negation, block-graph flood, tiny DFS, archive,
verify, PageBlocks format and public API are unchanged.

For each page that gained A cells (new cells grouped by page; one shared `LongLongMap` position→node):
- local union-find over nodes `[existing page blocks (weight = cell count), new cells]`;
- unions come only from each new cell's 6 neighbours inside the page: old neighbour → its page block
  (`blockToNode`); new neighbour → its node (`newMap`); cross-page contacts are left to adjacency;
- per DSU component:
  - 0 old blocks → allocate one new block for its new cells, append to `PageBlocks.blockIds`;
  - 1 old block → append new cells only (old cells' AIndex values untouched);
  - ≥2 old blocks → survivor = largest block (tie lower id); append new cells and all cells of the
    absorbed blocks to survivor's cell list; rewrite AIndex **only for absorbed blocks' cells and
    the new cells**; `freeBlock` absorbed blocks (and clear `blockToNode[id]` immediately — freed ids
    may be reused by a new block in the same page; `absorbedIds` filter avoids duplicate block ids);
- pure-append page (no absorbed block, no new block) → only `PageBlocks.aCount += n`; no blockIds
  array / PageBlocks allocation;
- `markAdjDirtyAround(page)` only; adjacency stays lazy;
- group owners/`gSize` are already final (contact `mergeGroups` ran before); owner mismatch throws
  → existing catch in `applyChanges` falls back to `rebuildIndexFromMap()` (correctness safety net).
- `ownerPagesReblocked` = pages processed; `ownerCellsReblocked` = new cells + absorbed-block cells
  rewritten (much smaller than the old whole-page value); `ownerBlockRelabels` still counts only
  group-level merge block re-owning.
- Temp flat blocks: still created for the new-cell components, then freed after `incrementalPageAdd`.

`verify()` already compares page→block as an order-insensitive bijection (from the fast-negation
round), so `PageBlocks.blockIds` order after append/merge is fine. `aPlusIncrementalOwnership...`
test asserts exact ownerCells: single append = 1; shadow repair = 18; 20³ per-cell wall destroy
= 1944 (324 new + 1620 absorbed right-side blocks once each), blocks 12 → 8, pages 8.

## A+ benchmark (same harness/flags; logs in `starbeam-engine/target/`)

Files: `pathb-aplus-new.txt` (final), `pathb-aplus-prefix.txt` (previous final Path B + fast-neg,
main-repo SHA `6B9F58F5…` / target/classes built 18:58, i.e. the regressed version),
`pathb-aplus-pure11.txt` (pure 1.1 from main HEAD `9a1346b`, compiled to a temp dir).
Flags `-Xms3G -Xmx3G -XX:+UseSerialGC`; 64-bit runs: 3 reps, 128/200: 2 reps (warmup + measured)
unless noted. `wall_perblock_destroy`/`wall_randbatch_break` are A+; `wall_perblock_build` is A−.

| Scenario (median or range) | previous final Path B (regressed) | **new incremental A+** | pure 1.1 same bench |
|---|---:|---:|---:|
| wall_perblock_destroy shell64 (3844 A+ ops) | 236 ms | **14.9–28.3 ms** | 16.1 ms |
| wall_perblock_destroy shell128 | 618–1201 ms | **46.8 ms** | 46.4 ms |
| wall_perblock_destroy shell200 (39204 A+ ops) | 2433–5330 ms | **177.9–209 ms** | 129.4 ms |
| wall_randbatch_break shell64 (64/batch) | 55–93 ms | **19.5–23.2 ms** | 9.3 ms |
| wall_randbatch_break shell128 | 686 ms | **32.1 ms** | 52.1 ms |
| wall_randbatch_break shell200 | 1794 ms | **85.5 ms** | 184.3 ms |
| shadow_repair shell64 / 128 / 200 | 0.53 / 1.37 / 1.51 ms (same-harness; bench-expand 200³ 5.82) | **0.25 / 0.71 / 1.67 ms** (5-rep isolated medians 0.83 / 0.77 / 1.03; noisy) | 0.29 / 0.19 / 0.93 ms |
| interior A+1 shell64 / 128 / 200 | 0.115 / 0.081 / 0.041 ms | **0.080 / 0.010 / 0.005 ms** | 0.030 / 0.017 / 0.020 ms |
| wall_perblock_build shell64 / 128 / 200 (A−) | same fast-negation engine | 36–42 / 143.5 / 605.9 ms (fast 3819/25, 15795/81, 39035/169; floods 25/81/169; splits=1) | 566 / 2057 / 6183 ms |
| shell_perblock_build 64³ (23816 cells) | — | **405.5 ms** (ownerCells=238,328 = new cells only) | not measured |
| shell_perblock_destroy 64³ (A− dominated) | — | **1464 ms** (3843 floods, ownerCells=23,129,472) | not measured |

Key owner metrics (new): `wall_perblock_destroy` 200³ ownerCells = **196,020** vs previous final
**148,015,152** (755× less rewrite), ownerPages = 39,204 (one page per op);
`wall_randbatch_break` 200³ ownerCells = 196,020 vs 121,640,340; 128 = 127,008 vs 35,723,079;
`interior A+1` ownerCells = 1 vs 4,096; `shadow_repair` ownerCells 200³ = 198 vs 50,688.
`blocks`/`groups`/`A` final all exact (e.g. shell200 destroy: groups=1, A=7,762,392; build: groups=2,
A=7,723,188; shell-perblock 64: build A=238,328 groups=1, destroy A=0 groups=0).

Residual / not fixed:
- shadow_repair is only modestly faster in wall-clock (owner rewrite 256× less, but per-page
  DSU/HashMap/LongLongMap machinery + A+ group merge still ~0.7–1.5 ms for 13 pages); not 10×.
- shell_perblock_destroy is A− dominated: each passable shell cell removes a shadow column and runs
  a block-graph flood; 3843 floods + 23.1M owner-cell rewrites → 1464 ms at 64³. Not an A+ issue.
- wall_perblock_destroy shell64 (14.9–28.3) and shell200 (178–209) remain ~1–1.6× pure 1.1 in this
  harness, versus 13–27× faster than the regressed previous final; shell128 is at parity (46.8 vs 46.4).
- A+ wall batch-restore and door-open were not re-timed after the fix in the final clean run; same
  path reduces ownerCells 200³ 627,264 → 196,020 and shell64 61,504 → 30,752, and all ownership
  tests (wall restore folds blocks back to one per page; door open; cycles) are green.
- No other regressions observed: full reactor 149/0; fast-negation row wall 2107/9 hit 99.57%;
  200³ shadow break ~3–5 ms; baseline unchanged.

## Commands

```
mvn -o -q -pl starbeam-engine -am test          # engine 107
mvn -o -q clean test                            # reactor 149
java -Xms3G -Xmx3G -XX:+UseSerialGC -cp "starbeam-engine/target/test-classes;starbeam-engine/target/classes" \
     dev.starbeam.engine.TwoLevelBench aplus 2
```
