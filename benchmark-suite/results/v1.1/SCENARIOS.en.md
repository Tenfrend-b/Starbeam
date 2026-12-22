[简体中文](SCENARIOS.md) | **English**

# Rooms, edits and volume: Starbeam 1.1 scenario guide (Round 2)

> Concrete houses are used to explain what was measured: how large the house is, where you removed or added which cells, which air still counts as enclosed, and whether air that was originally one connected body gets separated. Each group of actions is followed by the change in air volume, the change in groups, and the measured time cost.
> Companion documents: **[ROUND2_PERF_SUMMARY.md](ROUND2_PERF_SUMMARY.en.md)** (number/table-only performance quick reference, the first entry point), [ROUND2_BENCH.md](ROUND2_BENCH.en.md) (Round 2 main report: all actions, per-block percentiles, stress and A/B), [PERF.md](PERF.en.md) (Round 1 200³ / shell measurements, kept as historical comparison), [DEGRADATION.md](DEGRADATION.en.md) (when the savings do not apply), [PAGE_TOPOLOGY.md](PAGE_TOPOLOGY.en.md) (in-page air distribution for the 17 shapes), [../kernel-mincap-all/REPORT.md](../kernel-mincap-all/REPORT.md) (full mod minimal-cap comparison), [stress-live/REPORT.md](stress-live/REPORT.md) (Paper final-build high-load stress test), [../../../starbeam-standalone/README.md](../../../starbeam-standalone/README.md) (headless standalone).

> **Data status (finalised 20:10; audited and revised 2026-12-22)**: The timing tables in this document come from the **final engine** `round2_new_percentiles.csv` (rerun 2026-12-21 19:35; `SealEngine.java` SHA256 `31E58568…D206`, Path B + fast negation + **A+ incremental block fix**; at measurement time all 172 tests were green, the current reactor has 213 tests). The A+ regression of the initial `6B9F58F5` build (block-by-block wall teardown `shell200` 4,970 ms, etc.) is retained in `round2_new_6b9f58f5_*` and [DEGRADATION.md](DEGRADATION.en.md) §2.9 as a comparison; the table below is the fixed build (block-by-block wall teardown 526.6 ms, single-cell A+1 0.011 ms, random batch teardown 126.5 ms). The new-shape summary comes from `round2_shapes_new_*` (19:36, final engine); R512 (open-world thin-shell main result, 1,216 ms baseline vs solid-rock 38,153 ms comparison) and the 17-geometry standalone numbers come from the final standalone jar `C85D464C…9747` (19:31:21; smoke 38/38, 172 tests at measurement time). **Paper stress test**: the main matrix (28 cases + shell64 62×62 long wall) comes from the A-build Paper jar `3A958206…` (same engine as B); the B build `F910CD9E…C33DEF4` (395,288 B, 19:55, Paper diagnostics only) performed the §4.9.2 short verification; `stress-live/REPORT.md` was finalised at 20:08 (0 placeholders). The load in the two rounds was asymmetric (old baseline load 60–70%; during the final rerun standalone/R512 and others ran concurrently, and shapes started after 19:36); read the relative magnitudes and mechanisms.

**First, a few terms (1.1 conventions):**

- **Air (A)**: PASSABLE cells completely surrounded by blocks, with a barrier visible in all six directions. When the text below says “how many cells of air”, it counts exactly these cells, not the walls.
- **Group**: the connected sealed-air object tracked by the plugin and the engine — the connected component obtained by splitting A into six-connected components (up/down/left/right/front/back). Each group has an id, members, a volume (`size`), and whether it is sealed (B). This document always uses **group**: **group volume**, **group members**, **group count**, **group split**, **group merge** (two groups merging back into one). When walls separate the air, one group becomes two groups; when a hole is opened in the wall, they merge back into one group.
- **Air blob / a blob of air**: an everyday geometric term, used only to explain intuition and not referring to a plugin object (this document does not write “blob count” or “blob size”). Always use **group** when describing the object tracked by the plugin.
- **Initial complete state**: the state in which walls, floor, ceiling, doors and plugs are all in place and nothing has been removed yet. Every edit starts from here.
- **A page**: a 16×16×16 chunk of space, used for counting and indexing; it is not a game concept.
- **Coordinates**: unless stated otherwise, all coordinates below are test design coordinates (official `Geometry.java` convention). World coordinates = region origin + design coordinates, see [ROUND2_BENCH.md](ROUND2_BENCH.en.md) §1.2.
- **Time**: the millisecond values in the tables are pure engine time for one `applyChanges(changes)` call (or `rebuildIndexFromMap`), excluding candidate construction, oracle and verify, and not an amortisation per game tick. `p50` is the median; this round's per-block samples are large (tens to tens of thousands of steps per shape), while other single-action samples are small (n=2–38), so small samples are only order-of-magnitude references. There is variation on a shared machine.
- **Engine conventions**: the timings in this round's main tables come from the **final optimised 1.1 build (Path B two-level ownership + fast negation; snapshot and SHA in `bench-round2/lib/FROZEN_SHA256.txt`)**; last round's 1.1-final baseline numbers are kept in [ROUND2_BENCH.md](ROUND2_BENCH.en.md) for comparison. The geometric placements differ between the two rounds (this round's `shell200` is a 208³ domain with base 2; last round was a 1024³ domain with base 0), so **do not subtract this round's numbers directly from the old `PERF.md`**; compare only magnitudes and relative relationships.

---

## 1. Which houses were measured? What about the irregular and new shapes?

**Conclusions first:**

- **All 17 official benchmark shapes now have 1.1 timings and actions**: baseline build, interior place/remove 1 cell, outer-shell shadow break/repair, whole partition wall true split, door open/close, whole-wall teardown, **block-by-block wall build/teardown** (ordered + random), **block-by-block shell build/teardown** (except `shell200` teardown and `shell128` teardown, see below), fast full-row/random-batch/whole-batch wall build and teardown. The shapes missing last round — `box5`, `box8`, `box12`, `box18`, `hall_x/y/z`, `utube` — all have numbers now.
- **Block-by-block construction/teardown**: for 17 shapes, block-by-block partition walls in ordered + random order; block-by-block shells for 15 shapes (`shell200` excluded; `shell128` build only). Each step's `min / p50 / p70 / p80 / p95 / p99 / max / total` is in §3; raw per-step records are in `round2_steps.csv` (517,100 rows).
- **Trade-offs at a glance (final engine `31E58568…`, same-round official-placement comparison)**: **A− true splits/merges/block-by-block wall builds became much faster** — `shell200` door close 329→**2.85 ms**, door open 65.3→**0.108 ms**, door close at the single-pipe cross-section (blocking a 1×1 doorway) `manifold_cut3` 19.5→**0.184 ms**, block-by-block wall build 3,009→**1,579 ms** (p50 0.053→0.026 ms; 39,035/39,204 hits = 99.57%, flood 39,204→169), block-by-block wall build `shell128` 1,545→**138 ms**, `manifold` 3,369→**19.1 ms**; one-batch whole-wall build 1,284→**1,227 ms** (high concurrency on the same machine during this round's 19:31 rerun inflated the whole-batch/whole-row numbers), one-batch whole-wall teardown 101→**68.4 ms**, `shell64` block-by-block shell build 379→**136 ms** / teardown 1,446→**748 ms**. **The A+ regression has largely been recovered by the incremental block fix**: block-by-block wall teardown `shell200` dropped from the initial 4,970 to **526.6 ms** (old 111; about 4.7×, still the most obvious residual), `shell128` 2,473→**32.3 ms** (old 29.4), `shell64` 471→**6.6 ms** (old 25.4), random-batch teardown `shell200` 5,591→**126.5 ms** (old 157, now faster), single-cell A+1 0.168→**0.011 ms** (old 0.0087), shadow repair 5.82→**0.198 ms** (old 0.125), block-by-block shell build `shell64` 1,689→**135.8 ms** (old 379, now faster). **Still slower than old 1.1**: block-by-block wall teardown `shell200` (about 4.7×), full-row batch build / random-batch build (this round's concurrency + multi-cell batches do not enter fast negation; 2.9× / 1.6×), shadow repair / single-cell A+1 (about 1.4–1.5×), incremental block-by-block shell build (1.6×); the full comparison is `old_vs_new_key` in §3.8.
- **New shapes (Round 2)**: grape shapes (multiple sacs, narrow necks), square rings / round rings / spheres (diameter 16–200; legal combinations of ring cross-section radii 2/4/8/16/32), R512 torus (measured only standalone). See §1.2.
- **Synthetic/extreme shapes**: 3×3 pipe grid (in-page cross-section z=31 / cross-page cross-section z=16), pipes + manifold plate, thin-wall 512 small rooms, archive mixed batch/complex pages, incremental rooms 32³/64³. All have per-block, fast-batch and stress data.
- **Mod comparison**: Round 2 completes the initial complete check for **all 17 shapes × 4 mods**, plus the edit scenarios the harness can express (top-face single-cell toggle, nearest-K batch, same-class batch, idle, rate sweep, dumbbell plug). **Interior single-cell edits, whole partition walls and doorways have no corresponding workload in the mod harness and are still marked “no harness scenario”** — that does not mean “the mod is slow/fast”.
- **Not yet measured**: `shell200` block-by-block shell teardown (235,224 steps), `shell128` block-by-block shell teardown into CSV (only a probe ~16.9 s), 1×1 thin-pipe array only page statistics and no timings, the 200³ in the old 1024³/base0 placement not rerun, consecutive 16×16 shell batch has no corresponding workload on the mod side. These are listed item by item in §8.

### 1.1 The 17 official benchmark shapes

| Shape | What it is in-game | This round's domain | Initial air / groups | Air in pages (Round 1 statistics) | This round's measured scope |
|---|---|---:|---:|---|---|
| `box5` | 5×5×5 air box, 1-cell-thick outer shell (skin convention 150 barrier) | 16³ | 125 / 1 | 1 page, whole page connected | Complete |
| `box8` | 8×8×8 air box | 16³ | 512 / 1 | 1 page, whole page connected | Complete |
| `box10` | 10×10×10 air box | 16³ | 1,000 / 1 | 1 page, whole page connected | Complete |
| `box12` | 12×12×12 air box | 32³ | 1,728 / 1 | 1 page, whole page connected | Complete |
| `box16` | 16×16×16 air box | 32³ | 4,096 / 1 | 8 pages, all connected | Complete |
| `box18` | 18×18×18 air box | 32³ | 5,832 / 1 | 8 pages, all connected | Complete |
| `box32` | 32×32×32 air box | 48³ | 32,768 / 1 | 27 pages, all connected | Complete |
| `shell64` | Square empty room with 62³ interior, wall thickness 1 cell, outer size 64³ | 80³ | 238,328 / 1 | 125 pages, all connected | Complete |
| `shell128` | Square empty room with 126³ interior | 144³ | 2,000,376 / 1 | 729 pages, all connected | Complete; block-by-block shell builds only, no teardown |
| `shell200` | Square empty room with 198³ interior, about 7.76 million cells of air | 208³ | 7,762,392 / 1 | 2,197 pages, all connected (official 208³ placement; one cavity per page) | Complete; per-block uses a 39,204-step partition wall; block-by-block shell teardown not run |
| `hall_x` | East–west long hall, interior 63×7×7 (x longest) | 80×16×16 | 3,087 / 1 | 5 pages, all connected | Complete |
| `hall_y` | Up–down long hall, interior 7×63×7 (y tallest) | 16×80×16 | 3,087 / 1 | 5 pages, all connected | Complete |
| `hall_z` | North–south long hall, interior 7×7×63 (z longest) | 16×16×80 | 3,087 / 1 | 5 pages, all connected | Complete |
| `sphere9` | Spherical empty room of radius about 9 cells (cells selected by distance from cell to sphere centre within a 32³ range) | 32³ | 3,071 / 1 | 8 pages, all connected | Complete |
| `utube` | Horizontal U-shaped tube, 3×3 cross-section, three segments each 27 cells long, opening toward +X | 48×48×16 | 675 / 1 | 4 pages, all connected | Complete |
| `net4` | Four 9×7×9 rooms arranged 2×2, joined end to end in a loop by 3×3 corridors | 48×16×48 | 2,808 / 1 | 9 pages, all connected | Complete |
| `dumbbell` | Two 11×7×11 rooms joined by a 3×3 corridor with a 3×3×1, 9-cell plug in the middle of the corridor | 48×16×32 | 1,784 / **2 groups** (892 each) | 3 pages: 2 pages connected, **1 page split into 2 pieces** | Complete; the whole-wall action is at x=9 inside Room A (does not pass through the plug) |

**“Complete” includes**: baseline build (`rebuildIndexFromMap`, n=2); interior place/remove 1 cell and outer-shell shadow break/repair (n=3 each); whole partition wall batch build/teardown and door open/close (n=6–38); block-by-block partition wall ordered + random (`max(1,min(8,ceil(150/W)))` cycles per shape); fast full-row/random-batch/whole-batch wall build and the corresponding teardowns; block-by-block shell build/teardown (exceptions in the table). The whole partition wall, door and per-block data for `box5/box8/box12/box18/hall_*/utube` are new this round; last round did not have them.

**Geometry and action results (A0, wall W, A after wall, group sizes after split, shadow length; oracle-checked values):**

| Shape | A0 | Initial groups | barrier | Wall W | A after wall | Groups after wall | Group sizes after split | Shadow length when knocking the shell at a face centre |
|---|---:|---:|---:|---:|---:|---:|---|---:|
| `box5` | 125 | 1 | 150 | 25 | 100 | 2 | 50 / 50 | 5 |
| `box8` | 512 | 1 | 384 | 64 | 448 | 2 | 192 / 256 | 8 |
| `box10` | 1,000 | 1 | 600 | 100 | 900 | 2 | 400 / 500 | 10 |
| `box12` | 1,728 | 1 | 864 | 144 | 1,584 | 2 | 720 / 864 | 12 |
| `box16` | 4,096 | 1 | 1,536 | 256 | 3,840 | 2 | 1,792 / 2,048 | 16 |
| `box18` | 5,832 | 1 | 1,944 | 324 | 5,508 | 2 | 2,592 / 2,916 | 18 |
| `box32` | 32,768 | 1 | 6,144 | 1,024 | 31,744 | 2 | 15,360 / 16,384 | 32 |
| `shell64` | 238,328 | 1 | 23,064 | 3,844 | 234,484 | 2 | 115,320 / 119,164 | 62 |
| `shell128` | 2,000,376 | 1 | 95,256 | 15,876 | 1,984,500 | 2 | 984,312 / 1,000,188 | 126 |
| `shell200` | 7,762,392 | 1 | 235,224 | 39,204 | 7,723,188 | 2 | 3,841,992 / 3,881,196 | 198 |
| `hall_x` | 3,087 | 1 | 1,862 | 49 | 3,038 | 2 | 1,519 / 1,519 | 63 |
| `hall_y` | 3,087 | 1 | 1,862 | 49 | 3,038 | 2 | 1,519 / 1,519 | 63 |
| `hall_z` | 3,087 | 1 | 1,862 | 49 | 3,038 | 2 | 1,519 / 1,519 | 63 |
| `sphere9` | 3,071 | 1 | 918 | 253 | 2,818 | 2 | 1,409 / 1,409 | 19 |
| `utube` | 675 | 1 | 912 | 9 | 666 | 2 | 117 / 549 | 3 |
| `net4` | 2,808 | 1 | 2,208 | 18 | 2,790 | 2 | 693 / 2,097 | 33 |
| `dumbbell` | 1,784 | 2 | 1,199 | 77 | 1,707 | 3 | 385 / 430 / 892 | 16 |

Notes: the partition walls of `hall_x/y/z` are at the midpoint of the long axis (7×7 cross-section → 49 cells); `sphere9` is the whole disc cross-section at x=10 (253 cells, cutting 1,409+1,409 halves); `utube` is the 3×3 cross-section of the bottom horizontal arm at x=17 (117+549); `net4` cuts one 3×3 cross-section in each of the two corridors simultaneously (693+2,097); `dumbbell` uses the 7×11 cross-section at x=9 inside Room A (already 2 groups; after the cut there are three groups 385/430/892; the plug action is covered separately in §2.3). `splits` is the number of split **events**, not the number of new groups: one event can cut out multiple groups; cutting `sphere9` block by block also briefly produces a 1-cell small group (oracle step-by-step verified `[1,1409,1409]`→`[1409,1409]`, see ROUND2_BENCH §1.4).

### 1.2 New shapes in Round 2: grape shapes, square rings / round rings / spheres, R512 torus

This group is used to answer “more complex geometry in real bases” — sacs connected by multiple narrow necks, rings with holes, and how curved shells behave at page boundaries. The data was produced separately by bench-expand (①②, `bench-round2/ROUND2_SHAPES.md` and the `round2_shapes_*` CSVs) and standalone-core (③ R512); the full tables are in `ROUND2_SHAPES.md`; definitions, combinations and summaries are given below first.

| Shape | Definition / conventions | What is measured |
|---|---|---|
| **Grape shapes** `grape_medium` / `grape_large` | In a **world that is all BARRIER**, carve the “grapes” into PASSABLE: each grape = a sphere of radius r; sphere centres within the same sac are 14 apart (heavy overlap → the contact region opens up); sacs are connected to each other along the x axis by **narrow-neck cylinders with cross-sectional radius 3**. `grape_medium`: 512³ domain, 64 spheres = 8 sacs × 8 spheres (r=12, 2×2×2), 7 narrow necks forming a chain → baseline **1 group** (A=314,239); neck cross-section x=232 (W=29) → **2 groups**. `grape_large`: 768³ domain, 216 spheres = 18 sacs × 12 spheres (r=10, 3×2×2), 6 chains × 3 sacs each; chains are not connected to each other → baseline **6 groups** (73,363 each, A=440,178); cutting chain g=2 at neck x=270 (W=29) → **7 groups** (24,309 + 49,025 + 73,363×5); door open → 6 groups, door close → 7 groups, restore → 6 groups | Connectivity determination with multiple groups/narrow necks, neck cutting and merging, door, carving one grape cell by cell (r=12→7,153 cells; r=10→4,169 cells) build/destroy, block-by-block wall, percentiles and long tail |
| **Spheres** `sphere16/32/64/128/200` | Outer diameter D (including 1-cell shell): air = sphere centred at (D−1)/2 with radius (D−2)/2 (cell-centre test `(2x−(D−1))²+(2y−(D−1))²+(2z−(D−1))² ≤ (D−2)²`); shell = non-air cells 6-adjacent to air (skin). Cross-section = the whole disc at x=D/2; door/interior single cell = (D/2,D/2,D/2); shadow break = knock out (0,D/2,D/2) of the outer shell (shadow length D−2) | Block-by-block build/teardown of curved shells, whole-disc cut/merge, door, interior single cell, whole-batch cut/restore, percentiles |
| **Torus** `torus_D<D>_r<r>` | Outer diameter D includes 1-cell shell; centreline circle radius `R_major = D/2 − r − 1`, tube air radius r (cell-centre distance to centreline ≤ r); outer radius = R_major+r+1 = D/2; centre-hole radius = R_major−r−1 (must be ≥1 to be a real ring). **Legal condition `D > 4r+4`**; this round covers 12 combinations: 16/2, 32/2, 32/4, 64/2, 64/4, 64/8, 128/4, 128/8, 128/16, 200/8, 200/16, 200/32 (D/r). Cut = all A cells on the two planes `x=floor(c+R_major)` and `x=ceil(c−R_major)` (the bent tube meets the planes at oblique sections, W is larger than 2πr², see each shape) → the ring is cut into **3 groups** (two end caps + the large middle section); a 1-cell door at the centre of the `+x` end-cap section → door open **2 groups**, door close **3 groups**, full restore back to 1 group | Block-by-block torus shell build/teardown, two-section cut/merge, door, interior single cell, whole-batch cut/restore, percentiles |
| **Square ring** `sqring_D<D>_r<r>` | Square centreline + circular-section tube; outer diameter D includes 1-cell shell; `h = D/2 − r − 1` is the centreline half-side length, centre square-hole half-side `h − r − 1` (must be ≥1). **Legal condition `D > 4r+6`**; combinations same as the torus, 12 groups (D/r). Cross-section = the left and right tube sections on the plane `z=floor((D−1)/2)` (the same plane cuts both the left and right segments at once) → **2 groups**; door = 1 cell at the centre of the right-hand section | Same as above, used to compare in-page morphology and cost of “same outer diameter/cross-section, square vs circular centreline” |
| **R512 torus** `torus_R512` | **Runs standalone only**, does not occupy the Paper server: outer radius **512** (including 1-cell shell), centreline radius **495**, cross-section radius **16**, placed in a 1024³ domain | Build, percentiles and peak for the extra-large torus in a single process without a server; verifies the 1024³ upper bound |

> **R512 convention note**: if the centreline were taken as 512, the outer edge would reach 512+16+1=529, which would exceed the boundary in a 1024³ domain (coordinates 0..1023, centre 511.5) and the shell could not be closed; so this round uses **centreline 495 / outer radius 512**. This is a deliberately legal convention, not shrinking the ring to make the numbers work. **Legality of spheres/rings**: a torus keeps `D > 4r+4`, a square ring `D > 4r+6` (otherwise the centre hole is less than 1 cell and it is not a ring); therefore D=16 has only r=2, D=32 only r=2/4, D=64 has r=2/4/8, D=128 has r=4/8/16, D=200 has r=8/16/32. Data and full tables are in [`bench-round2/ROUND2_SHAPES.md`](bench-round2/ROUND2_SHAPES.md) and the `round2_shapes_*` CSVs; R512 is in `starbeam-standalone/results/`. Block-by-block shells were run only for the 6 shapes with D≤32 (sphere16/32, torus_16_r2, torus_32_r4, sqring_16_r2, sqring_32_r4); per-cell build/teardown for D≥64 is covered by cross-section walls.

**New-shape summary (new in Round 2; final engine, units ms; full percentiles/matrix in `ROUND2_SHAPES.md`):**

> Data source: new engine (`round2_shapes_new_percentiles.csv`). Full tables (definitions, A/groups/barrier, per-block percentiles, each action) are in [`bench-round2/ROUND2_SHAPES.md`](bench-round2/ROUND2_SHAPES.md).

**Spheres / tori / square rings (old 1.1-final → new engine; p50 / total time in ms):**

| Shape | A0 | Baseline p50 | Per-block wall n | Per-block wall total | Per-block wall p50 | Per-block wall p95 | Per-block wall p99 | Per-block wall max | Door open p50 | Door close p50 | Whole-batch cut p50 | Whole-batch restore p50 |
|---|---|---|---|---|---|---|---|---|---|---|---|---|
| `sphere16` | 1,472 | 2.132 → 0.2939 | 312 | 48.24 → 16.52 | 0.0782 → 0.0311 | 0.5347 → 0.1330 | 1.095 → 0.3244 | 2.066 → 1.210 | 0.0831 → 0.0920 | 0.2061 → 0.2503 | 1.352 → 1.100 | 0.4167 → 0.3956 |
| `sphere32` | 14,328 | 7.496 → 7.089 | 716 | 89.14 → 27.15 | 0.0785 → 0.0158 | 0.2709 → 0.0820 | 1.162 → 0.4114 | 4.780 → 4.108 | 0.3167 → 0.1077 | 1.904 → 0.8207 | 7.191 → 3.791 | 2.513 → 1.575 |
| `sphere64` | 124,800 | 23.05 → 16.89 | 3,024 | 315.4 → 34.37 | 0.0909 → 0.00580 | 0.1628 → 0.0209 | 0.3367 → 0.0820 | 11.75 → 2.515 | 1.916 → 0.0835 | 10.02 → 0.7151 | 33.84 → 21.06 | 4.775 → 6.716 |
| `sphere128` | 1,048,368 | 232.5 → 145.6 | 12,492 | 1,431 → 151.4 | 0.1043 → 0.00690 | 0.1584 → 0.0232 | 0.2643 → 0.0584 | 106.3 → 13.44 | 16.00 → 0.0841 | 84.93 → 0.4797 | 252.9 → 54.93 | 29.55 → 6.895 |
| `sphere200` | 4,065,048 | 768.9 → 321.5 | 30,792 | 3,883 → 619.3 | 0.1163 → 0.0124 | 0.1675 → 0.0245 | 0.2637 → 0.0560 | 425.4 → 82.34 | 64.88 → 0.0520 | 496.6 → 0.8546 | 890.1 → 255.5 | 108.7 → 18.43 |
| `torus_16_r2` | 384 | 0.5797 → 0.1694 | 360 | 44.14 → 2.094 | 0.0871 → 0.00200 | 0.3326 → 0.0454 | 0.7088 → 0.0764 | 1.625 → 0.0896 | 0.0169 → 0.0136 | 0.0887 → 0.0626 | 0.1647 → 0.1858 | 0.3725 → 0.2975 |
| `torus_32_r2` | 1,080 | 2.815 → 0.1926 | 360 | 10.91 → 1.314 | 0.0200 → 0.00200 | 0.0907 → 0.00740 | 0.3803 → 0.0503 | 0.5278 → 0.0972 | 0.0298 → 0.0184 | 0.1209 → 0.0335 | 0.4359 → 0.1882 | 0.2364 → 0.0921 |
| `torus_32_r4` | 3,552 | 1.473 → 0.4280 | 304 | 11.42 → 1.933 | 0.0279 → 0.00240 | 0.0720 → 0.00790 | 0.1977 → 0.0574 | 0.6519 → 0.6381 | 0.0391 → 0.0172 | 0.3307 → 0.1095 | 0.7903 → 0.4510 | 0.3323 → 0.2307 |
| `torus_64_r2` | 2,352 | 1.631 → 0.4238 | 352 | 14.01 → 2.127 | 0.0192 → 0.00230 | 0.0878 → 0.0124 | 0.7911 → 0.0627 | 1.497 → 0.5556 | 0.0376 → 0.0260 | 0.1738 → 0.0686 | 0.5491 → 0.3692 | 0.3009 → 0.1691 |
| `torus_64_r4` | 8,704 | 3.069 → 0.9809 | 464 | 20.88 → 2.787 | 0.0355 → 0.00340 | 0.0928 → 0.00910 | 0.2515 → 0.0650 | 1.270 → 0.3803 | 0.0581 → 0.0230 | 0.5968 → 0.0689 | 2.311 → 0.7085 | 0.5743 → 0.2821 |
| `torus_64_r8` | 29,256 | 6.887 → 4.170 | 1,192 | 88.78 → 5.518 | 0.0558 → 0.00240 | 0.1493 → 0.00590 | 0.3400 → 0.0390 | 3.371 → 0.8685 | 0.2465 → 0.0381 | 3.039 → 0.1821 | 9.909 → 2.096 | 1.980 → 0.5742 |
| `torus_128_r4` | 18,992 | 8.636 → 2.889 | 672 | 37.18 → 2.831 | 0.0338 → 0.00200 | 0.0910 → 0.00640 | 0.7306 → 0.0442 | 3.958 → 0.6254 | 0.1197 → 0.0187 | 1.627 → 0.0985 | 8.751 → 1.171 | 1.451 → 0.3501 |
| `torus_128_r8` | 69,976 | 24.15 → 8.069 | 1,784 | 184.8 → 8.319 | 0.0601 → 0.00230 | 0.2235 → 0.00700 | 1.048 → 0.0237 | 9.360 → 1.543 | 0.3865 → 0.0259 | 5.636 → 0.2021 | 23.34 → 5.506 | 1.999 → 0.8429 |
| `torus_128_r16` | 238,088 | 67.92 → 21.92 | 4,720 | 825.7 → 42.96 | 0.0828 → 0.00360 | 0.3191 → 0.0120 | 2.601 → 0.0440 | 28.30 → 8.492 | 1.887 → 0.0278 | 26.04 → 0.3725 | 69.99 → 11.99 | 10.50 → 2.190 |
| `torus_200_r8` | 115,640 | 48.92 → 15.14 | 2,272 | 111.6 → 10.25 | 0.0370 → 0.00270 | 0.0764 → 0.00730 | 0.1101 → 0.0319 | 11.99 → 1.253 | 0.4168 → 0.0173 | 7.363 → 0.1395 | 19.43 → 4.576 | 2.095 → 1.132 |
| `torus_200_r16` | 420,176 | 79.95 → 44.74 | 6,120 | 522.6 → 41.59 | 0.0657 → 0.00310 | 0.1246 → 0.00780 | 0.1888 → 0.0258 | 56.35 → 11.05 | 1.728 → 0.0363 | 26.04 → 0.4083 | 87.16 → 18.03 | 8.601 → 3.425 |
| `torus_200_r32` | 1,355,280 | 241.5 → 110.6 | 16,160 | 2,074 → 136.8 | 0.1060 → 0.00450 | 0.1553 → 0.0119 | 0.2732 → 0.0267 | 130.9 → 17.11 | 6.314 → 0.0308 | 96.60 → 0.6378 | 336.3 → 73.91 | 33.22 → 8.118 |
| `sqring_16_r2` | 472 | 0.1734 → 0.0501 | 144 | 16.40 → 2.200 | 0.1125 → 0.00220 | 0.1429 → 0.0781 | 0.1982 → 0.2056 | 0.2114 → 0.2167 | 0.0124 → 0.00650 | 0.1335 → 0.0721 | 0.1867 → 0.0827 | 0.0451 → 0.0169 |
| `sqring_32_r2` | 1,240 | 0.4799 → 0.1895 | 144 | 4.462 → 1.227 | 0.0217 → 0.00270 | 0.1169 → 0.0395 | 0.1462 → 0.0881 | 0.1536 → 0.1105 | 0.0285 → 0.0165 | 0.1102 → 0.0317 | 0.2732 → 0.0812 | 0.0659 → 0.0219 |
| `sqring_32_r4` | 4,496 | 0.7706 → 0.4570 | 312 | 18.32 → 2.313 | 0.0465 → 0.00380 | 0.1280 → 0.0181 | 0.2901 → 0.0962 | 0.9752 → 0.1124 | 0.0872 → 0.0305 | 0.3392 → 0.0712 | 0.8124 → 0.2381 | 0.2552 → 0.0884 |
| `sqring_64_r2` | 2,776 | 1.621 → 0.9902 | 144 | 7.939 → 4.036 | 0.0245 → 0.00900 | 0.3200 → 0.1368 | 0.3780 → 0.3343 | 0.4251 → 0.3411 | 0.0732 → 0.0270 | 0.2847 → 0.0609 | 0.4633 → 0.2103 | 0.1067 → 0.0390 |
| `sqring_64_r4` | 11,152 | 2.808 → 0.9299 | 312 | 15.82 → 3.701 | 0.0367 → 0.00620 | 0.0593 → 0.0262 | 0.8025 → 0.0837 | 0.8950 → 0.5561 | 0.1704 → 0.0301 | 0.7584 → 0.0752 | 1.608 → 0.6961 | 0.3447 → 0.0991 |
| `sqring_64_r8` | 37,568 | 9.177 → 3.374 | 416 | 30.63 → 5.945 | 0.0578 → 0.00790 | 0.0994 → 0.0179 | 0.2807 → 0.0995 | 3.277 → 1.234 | 0.7239 → 0.0468 | 2.899 → 0.1851 | 6.426 → 1.478 | 1.276 → 0.2798 |
| `sqring_128_r4` | 24,464 | 6.705 → 2.860 | 312 | 23.44 → 3.445 | 0.0386 → 0.00350 | 0.0721 → 0.0196 | 1.751 → 0.1289 | 2.139 → 0.5142 | 0.4352 → 0.0173 | 1.709 → 0.0785 | 3.490 → 0.7656 | 0.4683 → 0.0672 |
| `sqring_128_r8` | 90,816 | 22.76 → 12.91 | 416 | 39.47 → 4.484 | 0.0587 → 0.00400 | 0.1066 → 0.0121 | 0.1634 → 0.0872 | 7.359 → 1.583 | 1.412 → 0.0325 | 7.308 → 0.2081 | 12.39 → 2.734 | 1.611 → 0.2239 |
| `sqring_128_r16` | 300,400 | 58.55 → 24.61 | 1,624 | 199.4 → 13.45 | 0.0948 → 0.00430 | 0.1746 → 0.0107 | 0.2244 → 0.0370 | 26.77 → 2.418 | 4.863 → 0.0212 | 31.09 → 0.3869 | 46.94 → 7.633 | 6.282 → 0.7332 |
| `sqring_200_r8` | 150,720 | 50.28 → 17.55 | 416 | 53.54 → 4.581 | 0.0774 → 0.00550 | 0.1131 → 0.0161 | 0.2109 → 0.0559 | 12.70 → 1.279 | 2.216 → 0.0242 | 13.14 → 0.1998 | 19.97 → 3.057 | 2.908 → 0.2668 |
| `sqring_200_r16` | 534,256 | 126.7 → 50.97 | 1,624 | 246.6 → 19.71 | 0.0905 → 0.00540 | 0.1769 → 0.0160 | 0.2778 → 0.0612 | 46.30 → 4.918 | 8.095 → 0.0263 | 47.79 → 0.4172 | 85.82 → 13.64 | 11.08 → 0.9444 |
| `sqring_200_r32` | 1,691,944 | 382.8 → 149.3 | 6,456 | 866.3 → 86.92 | 0.1029 → 0.00780 | 0.1853 → 0.0161 | 0.2757 → 0.0481 | 147.2 → 11.04 | 33.41 → 0.0429 | 157.4 → 0.7237 | 302.7 → 76.65 | 33.81 → 4.055 |

**Grape shapes (`grape_medium` 512³ / `grape_large` 768³; old → new, n in parentheses):**

| Metric | grape_medium | grape_large |
|---|---|---|
| A0 / baseline groups | 314,239 / 1 | 440,178 / 6 |
| Baseline rebuild p50 ms | 2,061 → 985.1 | 13,662 → 6,822 |
| Neck whole-batch cut p50 ms (W=29) | 27.25 → 0.9513 | 6.527 → 0.2704 |
| Neck whole-batch restore p50 ms | 4.689 → 0.0746 | 0.7140 → 0.0432 |
| Neck per-block cut: n / total / p50 / p99 / max ms | 174 / 211.0 → 12.37 / 0.0799 → 0.0163 / 40.06 → 0.7785 / 42.75 → 4.166 | 174 / 42.80 → 4.089 / 0.0346 → 0.00490 / 6.316 → 0.2614 / 6.566 → 1.586 |
| Neck 1-cell door: open / close p50 ms | 4.936 → 0.0240 / 28.04 → 0.2872 | 0.7950 → 0.0183 / 5.739 → 0.1361 |
| Carve one grape cell by cell build: n / total / p50 / p99 / max ms | 7,153 / 40.03 → 64.51 / 0.00560 → 0.00730 / 0.0161 → 0.0290 / 0.0941 → 0.3105 | 4,169 / 21.35 → 14.48 / 0.00490 → 0.00260 / 0.0122 → 0.0163 / 0.1633 → 0.0845 |
| Refill one grape cell by cell destroy: total / p50 / p99 / max ms | 946.4 → 307.6 / 0.0482 → 0.00940 / 2.072 → 0.3671 / 9.824 → 6.429 | 322.7 → 59.80 / 0.0324 → 0.00360 / 1.012 → 0.1257 / 15.79 → 0.4020 |

> Grape baseline rebuilds are expensive on the all-BARRIER 512³/768³ domains (`grape_large` about 13.7 s: full-map barrier scan + rebuild); that is **rebuild cost**, not neck-cut cost; timings for cut/door/per-cell actions are in the table above. `shell_perblock_*` was run only for the 6 shapes with D≤32 (see ROUND2_SHAPES.md); `sphere200` has no block-by-block shell. `A0` and group counts are oracle-checked; the max of `wall_perblock_build` is the last block's true split.

**Old → new on the new shapes (final engine)**: `sphere200` block-by-block cut 3,883→**619 ms** (30,636/30,792 hits; 156 floods), `torus_200_r32` 2,074→**137 ms** (16,056/16,160 hits), `sphere200` door close 496.6→**0.855 ms**, door open 64.9→**0.052 ms**, `sphere200` block-by-block surface dismantle (A+) 146→**99 ms** (already faster than old 1.1); grape neck block-by-block cut 211→**12.4 ms**, whole-batch cut 27.3→**0.95 ms**, carving one grape cell by cell build 40→**64.5 ms** (A+ new; 1.6× slower; the initial build was 627 ms and has been fixed), per-cell refill 946→**308 ms** (A− dominant); sphere/ring baseline rebuilds are clearly faster (`sphere200` 769→**322 ms**, `torus_200_r32` 242→**111 ms**).

**R512 torus (standalone-only; `starbeam/starbeam-standalone/results/r512-extreme.md`, 2026-12-21 19:35 final A+-fixed engine, `-Xmx4g`, single run / shared machine):**

Geometry: 1024³ domain, centre (511.5,511.5,511.5); torus in the XZ plane, **centreline radius 495, tube radius 16, outer radius 512 including the 1-cell shell** → **A = 2,506,256 cells**, 1 group; source point `(511,511,1006)`. The cross-section takes the whole slice at `z=511` (1,624 cells; the tube is cut simultaneously at x≈16.5 and x≈1006.5) → 2 groups `[1,251,503, 1,253,128]`. Every stage passed `verify()` + oracle partition cross-check + independent sampling (60,148 checks per stage, 63,244 for the cut; 0 mismatches).

The same A set was measured under two world representations: **open-world thin shell (main result; default PASSABLE, only a 1-cell-thick shell of 273,688 barrier — corresponding to Paper/real “a ring in open air”)** and **solid-rock (comparison; default BARRIER, 1.071 billion barrier)**. Main results (final engine; 1024³ extreme shape with 2.5M A):

| Stage (open-world thin shell, main result) | What changed | Engine ms | End-to-end total ms | A / groups | Notes |
|---|---|---:|---:|---|---|
| Baseline (full build) | None | **1,165.5** (`rebuildIndexFromMap`; mapCarve 37 + runtime) | **1,216.0** | 2,506,256 / 1 | Against solid-rock baseline **38,152.6 ms** (≈31×; that is the enumeration/scanning cost of 1.07 billion barrier, not the torus algorithm) |
| Single-cell A− (tube wall, not a cross-section) | `(1006,511,510)` A→barrier | **8.12** | 20.95 | 2,506,255 / 1 | Non-splitting; solid-rock comparison is the same order |
| Cut both cross-sections | z=511 whole slice **1,624 cells** A→barrier | **269.2** | 281.5 | 2,504,631 / **2** (1,251,503 + 1,253,128) | One batch; two arcs; sealed=1; oracle equivalent |
| Restore both cross-sections | 1,624 cells barrier→A | **28.4** | 37.6 | 2,506,255 / 1 | Two groups merge; oracle equivalent |
| Restore the single cell | 1 cell barrier→A | **0.21** | 0.56 | 2,506,256 / 1 | |
| Full resync | Rescan world → new map/engine | **2,623** | 2,657.7 | 2,506,256 / 1 | Slower than the initial baseline (same code path; JIT/GC); epoch=2 |

- Total (open-world thin shell) **27.0 s** (including per-stage verify/oracle sampling); ending heap about 115 MB (`-Xmx4g` is only the cap). The solid-rock comparison round took 65.0 s (baseline 38.15 s, resync 14.15 s; edit stages are the same order as the thin shell: cut 221 ms / restore 21.5 ms / heal 0.47 ms). **The open baseline is about 31× lower than solid-rock** (1.22 s vs 38.15 s); the difference lies in barrier count/world representation, not the torus algorithm.
- Conventions: `verify_ms` is timed separately (not included in the engine/end-to-end timings above; a few seconds per stage). **R512 runs standalone only and does not occupy the Paper server**; it is not mixed with Paper/coupled numbers. R512 is not archived (the 2.5M-A group archive would be too large). The earlier 19:05 34 s baseline was an old convention that ran solid-rock only; it has been superseded by the open-world main result, and solid-rock is kept only as a comparison.

### 1.3 Synthetic / extreme / incremental shapes

These are not normally playable sealed rooms; they are only used to test boundaries: heavily fragmented pages, cross-page cross-sections, many groups, small groups, incremental construction. They **do not participate in the mod comparison**.

| Shape | What it is | Initial air / groups | Air in pages | What was measured this round |
|---|---|---|---|---|
| `pipegrid` | 12×12 pipes laid out in a 64³ space, each 3×3 in cross-section and 62 cells long; the space between pipes is solid blocks | 80,352 / 144 groups (558 each) | 64 pages, **9 mutually disconnected pipe segments per page** (all complex pages) | Single-pipe 3×3 cross-section block-by-block cut (z=31, 9 steps/pipe), whole-plane 144-pipe batch cut/restore, block-by-block/full-row/random-batch/whole-batch build of the whole plane, door, stress ×100 |
| `pipegrid_z16` | Same geometry, with the cross-section at the **z=16 page boundary** | 80,352 / 144 groups | Same as above | Verifies that cross-page (page-boundary) and in-page cross-sections cost about the same; block-by-block ordered/random, whole-plane batch, door |
| `manifold` | The same set of pipes with a horizontal/vertical “manifold plate” added at z=40..42, joining all 144 pipes into one large network | 85,968 / 1 group | 64 pages: 16 pages fully connected (manifold pages) + 48 pages with 9 pipe segments each (complex pages) | Whole-plane 144-pipe cross-section block-by-block cut (1,296 steps), whole-plane one-batch cut, full-row/random batch, stress; the single-pipe `manifold_cut3` is listed separately |
| `manifold_cut3` | Same geometry, single-pipe 3×3 cross-section at z=5 | 85,968 / 1 group | Same as above | Single-pipe block-by-block cut (72 steps), whole-batch cut, door; cutting a single pipe detaches the 36-cell front end from the main network (1→2 groups) |
| `thinwall` | In a 32³ range, 3³ small rooms every 4 cells, separated by 1-cell-thin walls: 512 mutually disconnected small rooms | 13,824 / 512 groups (27 each) | 8 pages, **64 rooms per page** (all complex pages) | Whole-plane z=10 cut of 64 rooms block-by-block (576 steps)/one batch; single-room place/remove; 5-room batch; stress ×30 |
| `archive` mixed scenario | Room A in 1024³ (20³ + half partition wall, 5,607 cells), Room B (20³, 5,832 cells), 8 single-cell rooms, a 5³ room; plus archive Room A block by block | 11,474 / 11 groups | Mixed: fully connected pages, 2-piece pages and 10-piece pages all occur | `multipage` (delete x=3 and x=12 in the same batch), `complex` (delete 1 cell at (17,17,17)), `mixed` (12 edits), Room A block-by-block build/teardown 2,393 steps |
| Incremental house build 32³ (`box32`) | Starting from an all-PASSABLE empty map, each batch randomly places 64 shell blocks; once all barrier blocks are placed, they enclose a 32³ empty room | 0 → 32,768 / 1 group | 3 pages (page topology is built on demand only at the first wall teardown) | Block-by-block random build/reverse-order teardown (6,144 steps), 64-block batch build/teardown, shadow break/repair |
| Incremental house build 64³ (`shell64`) | Same as above, 23,064 barrier blocks enclose a 64³ empty room | 0 → 238,328 / 1 group | 5 pages | Block-by-block random build/reverse-order teardown (23,064 steps), 64-block batch build/teardown, shadow break/repair |

> Round 1 also had a 1×1 thin-pipe array that appeared only in page statistics (64³, 256 thin pipes, 256 groups); this round still only counts its in-page distribution, does not time it, and it must not be mixed with the 3×3 pipe grid. `pipegrid_z16` and `manifold_cut3` are new cross-section/single-pipe variants in this round; the `archive` mixed case is equivalent to the old `V11Bench` `archiveStressMap`.

---

## 2. Room-like shapes: which blocks each action affects and how the air changes

### 2.1 Taking the 200³ large room (`shell200`) as an example

Air 7,762,392 cells, initially 1 group; the air occupies design coordinates 1..198 (this round's domain 208³, global shift base 2; the table below uses design coordinates). The table first gives the geometric results (independent of engine build), then the measured timings.

| What the player does | What is changed specifically, which air is affected | Air volume (before → after) | Group change |
|---|---|---:|---|
| **Just built, all walls in place, one complete check** | No blocks changed; compute the whole room's air and connectivity (`rebuildIndexFromMap`) | 7,762,392 → 7,762,392 | 1 group |
| **Knock out one cell at the centre of an outer wall face** | Remove 1 shell cell at a face centre. From the gap into the room to the opposite wall, a **198-cell air** “shadow column” is no longer enclosed | 7,762,392 → **7,762,194** (−198) | Still 1 group |
| **Put that outer-wall cell back** | Place 1 block back; the 198-cell shadow column closes again | 7,762,194 → **7,762,392** (+198) | Still 1 group |
| **Place one block in mid-air at the exact centre of the room** | Place 1 block; only this one cell of air is lost (A−1) | 7,762,392 → **7,762,391** (−1) | Still 1 group |
| **Knock out the block at the exact centre** | Remove that 1 block; this 1 cell becomes enclosed air again (A+1) | 7,762,391 → **7,762,392** (+1) | Still 1 group |
| **Build a whole partition wall through the middle of the room** | On the vertical plane x=100, the whole **198×198 = 39,204 blocks** (y=1..198, z=1..198) from floor to ceiling, front wall to back wall | 7,762,392 → **7,723,188** (−39,204) | 1 group → **2 groups**: 3,841,992 + 3,881,196 |
| **Open a 1×1 doorway in the middle of the partition wall** | Remove the 1 partition-wall block at the centre of the doorway; both sides reconnect (A+1) | 7,723,188 → **7,723,189** (+1) | 2 groups → **1 group**: 7,723,189 |
| **Close the 1×1 doorway** | Put that 1 block back; the two sides are separated again (A−1) | 7,723,189 → **7,723,188** (−1) | 1 group → **2 groups**: 3,841,992 + 3,881,196 |
| **Tear down the whole partition wall** | Knock all 39,204 blocks into air; the two sides merge back into one large room (A+39,204) | 7,723,188 → **7,762,392** (+39,204) | 2 groups → **1 group**: 7,762,392 |

**Measured timings (final optimised 1.1 (Path B two-level ownership + fast negation; snapshot and SHA in `bench-round2/lib/FROZEN_SHA256.txt`); `rebuildIndexFromMap` is the complete check, the rest are single `applyChanges` calls):**

| Action | n | p50 (median) | p70 | p95 | p99 | Max |
|---|---|---|---|---|---|---|
| Initial complete check (rebuildIndexFromMap) | 2 | 662.4 | 725.3 | 725.3 | 725.3 | 725.3 |
| Break 1 outer-shell cell (face centre, shadow column) | 3 | 1.61 | 2.45 | 2.45 | 2.45 | 2.45 |
| Put back that 1 outer-shell cell | 3 | 0.198 | 0.214 | 0.214 | 0.214 | 0.214 |
| Place 1 block inside the room (A−1) | 3 | 0.043 | 0.085 | 0.085 | 0.085 | 0.085 |
| Remove that 1 block (A+1) | 3 | 0.011 | 0.028 | 0.028 | 0.028 | 0.028 |
| Build the whole 198×198 partition wall (whole batch, 39,204 cells) | 5 | 1,227 | 1,260 | 1,330 | 1,330 | 1,330 |
| Open a 1×1 doorway in the partition wall (A+1, two groups merge) | 9 | 0.108 | 0.141 | 1.09 | 1.09 | 1.09 |
| Close the 1×1 doorway (A−1, true split) | 9 | 2.85 | 2.93 | 3.57 | 3.57 | 3.57 |
| Tear down the whole partition wall (whole batch) | 6 | 68.42 | 72.43 | 106.2 | 106.2 | 106.2 |

**How to read this:**

- **Knocking out 1 outer-shell cell** loses more than just that 1 cell: the entire 198-cell shadow column loses its enclosed condition (one batch of **198 cells A−**, **not** going through single-cell fast negation; 3 runs, 1 flood each). The room is still one connected body, so it is still 1 group. This round **1.61 ms** (p95 2.45; old 1.50, about 1.2×) — the 198-cell A− batch has to repartition 13 pages + block-graph flood; this round is essentially on par with the old one.
- Building the whole partition wall means 39,204 cells of air are taken by blocks, not that 39,204 cells of air are added. The two groups add up to 3,841,992 + 3,881,196 = 7,723,188, exactly the total air after the wall is built.
- Opening the doorway adds only 1 cell of air (merged back into 1 group); the 39,204 extra cells from tearing down the whole wall are the former wall positions becoming air again.
- **Closing the doorway (1 cell A− true split) dropped from 329 ms to 2.85 ms** (Path B block graph + block re-ownership); **opening the doorway (1 cell A+ merging two giant groups) dropped from 65.3 ms to 0.108 ms** (p95 1.09, occasional heavy tail). Whole-batch wall teardown 100.9→**68.4 ms**. **Single-cell A+ (removing 1 cell) 0.0087→0.011 ms** (about 1.4×), shadow repair 0.125→0.198 ms (about 1.5×): after the A+ incremental block fix these are back to the same order (the initial build was 0.168 / 1.87 ms). Two sides of the same mechanism: A− true splits gain 100×+, while small A+ recoveries are slightly slower than old 1.1.
- **Block-by-block wall teardown vs whole-batch wall teardown**: whole-batch teardown needs only one merge of 2 groups (**68.4 ms**); block-by-block teardown goes through incremental block maintenance for each A+1 step in the new engine: `shell200` 39,204 steps **526.6 ms** (p50 7.9 µs; old 111.3, about 4.7×; the initial build was 4,970 ms and has been fixed); `shell128` 32.3 ms (old 29.4), `shell64` 6.6 ms (old 25.4). Wall build: block-by-block **1,579 ms** (old 3,009; 39,035/39,204 hits, 169 floods); whole-plane one batch **1,227 ms** (old 1,284; high concurrency this round, absolute value on the high side); full-row / random batch 7,692 / 18,707 ms (multi-cell A− batches do not enter fast negation and need a block-graph flood; slower this round). **Placement scanning is still the bulk of the whole-wall path.**
- The old `V11Bench` “knock/repair a consecutive 16×16 outer-shell patch (256 cells) in one call” is still only in the old [PERF.md](PERF.en.md) (20.5–35.5 ms / 20.1–22.9 ms); this round's `wall_batch_build` 256-cell/whole-plane is **not a consecutive 16×16 patch**, and the mod side only has a “nearest 256 cells” proxy, see §7.

### 2.2 The same actions applied to square rooms of different sizes

> Last round `box10`/`box16` were missing “whole partition wall, doorway, tear down whole wall”; this round fills all of them (`wall_batch_build` / `door_open` / `door_close` / `wall_batch_break`). The volume table below is arithmetic (same geometry: partition wall at the midpoint of the long axis, 1-cell doorway, shadow column = interior edge length); the timing table is measured this round.

| House | Interior edge length N | Initial air / groups | Knock 1 outer-shell cell: shadow column → air after (still 1 group) | Build whole partition wall: wall blocks N²; air after; two group volumes | Open 1-cell doorway: air after; group change | Tear down whole wall: N² extra air; air after; group change |
|---|---:|---:|---|---|---|---|
| `box10` | 10 | 1,000 / 1 | 10 cells → **990** | 100; 900; **400 + 500** | 901; 2→1 | +100; 1,000; 2→1 |
| `box16` | 16 | 4,096 / 1 | 16 cells → **4,080** | 256; 3,840; **1,792 + 2,048** | 3,841; 2→1 | +256; 4,096; 2→1 |
| `box32` | 32 | 32,768 / 1 | 32 cells → **32,736** | 1,024; 31,744; **15,360 + 16,384** | 31,745; 2→1 | +1,024; 32,768; 2→1 |
| `shell64` | 62 | 238,328 / 1 | 62 cells → **238,266** | 3,844; 234,484; **115,320 + 119,164** | 234,485; 2→1 | +3,844; 238,328; 2→1 |
| `shell128` | 126 | 2,000,376 / 1 | 126 cells → **2,000,250** | 15,876; 1,984,500; **984,312 + 1,000,188** | 1,984,501; 2→1 | +15,876; 2,000,376; 2→1 |
| `shell200` | 198 | 7,762,392 / 1 | 198 cells → **7,762,194** | 39,204; 7,723,188; **3,841,992 + 3,881,196** | 7,723,189; 2→1 | +39,204; 7,762,392; 2→1 |

**Measured timings (final optimised 1.1 (Path B two-level ownership + fast negation; snapshot and SHA in `bench-round2/lib/FROZEN_SHA256.txt`); each cell is the p50 of that action, in ms):**

| Action (final optimised 1.1 (Path B + fast negation) p50 ms) | `box10` | `box16` | `box32` | `shell64` | `shell128` | `shell200` |
|---|---|---|---|---|---|---|
| Initial complete check | 0.354 | 0.492 | 3.08 | 14.05 | 120.4 | 662.4 |
| Break 1 outer-shell cell | 0.255 | 0.205 | 0.544 | 0.482 | 0.905 | 1.61 |
| Put back 1 outer-shell cell | 0.127 | 0.086 | 0.103 | 0.071 | 0.359 | 0.198 |
| Place 1 cell inside the room | 0.115 | 0.025 | 0.037 | 0.037 | 0.025 | 0.043 |
| Remove 1 cell | 0.062 | 0.024 | 0.038 | 0.0098 | 0.156 | 0.011 |
| Build whole partition wall (whole batch) | 0.200 | 0.472 | 3.55 | 11.04 | 120.9 | 1,227 |
| Open 1×1 doorway | 0.035 | 0.038 | 0.033 | 0.024 | 0.026 | 0.108 |
| Close 1×1 doorway | 0.120 | 0.111 | 0.285 | 0.367 | 0.705 | 2.85 |
| Tear down whole partition wall (whole batch) | 0.122 | 0.281 | 0.882 | 2.12 | 11.91 | 68.42 |

**How to read this:**

- **Complete check** is roughly linear in air volume: `box10` 0.354 ms → `shell128` 120.4 ms → `shell200` **662.4 ms** (old 1,046; p50 1.58× faster, total time 2.1×; idle retest p50 520.9 ms, n=3). During this round's 19:31 rerun, standalone/R512 and others ran concurrently on the same machine, so absolute numbers fluctuate; same-round relative values are more reliable.
- **Single-cell actions**: place 1 cell (A−1, fast-negation hit) `shell200` **0.043 ms** (old 0.111); remove 1 cell (A+1) **0.011 ms** (old 0.0087, about 1.4×); open door (A+ merge two giant groups) **0.108 ms** (old 65.3); close door (A− true split) **2.85 ms** (old 329). `box10`/`box16` door close 0.12/0.11 ms; small-group actions are all in 0.005–0.35 ms.
- **Whole-plane partition wall in one batch** is “placement scan + true split”: `shell200` **1,227 ms** (old 1,284; high concurrency this round, fastest single run 634 ms; same-round repeated stress `stress_shell200_wall_build` p50 430 ms, n=6), with the bulk still the A− determination/registration of 39,204 block edits (see [DEGRADATION.md](DEGRADATION.en.md) §2.7); **tearing down the whole wall** is pure A+ batch merging, **68.4 ms** (old 101) — about an 18× gap; **door open 0.108 ms**, **door close 2.85 ms**.
- Full percentiles (p70/p80/p95/p99/max and n) are in [ROUND2_BENCH.md](ROUND2_BENCH.en.md) §2, §4; only p50 is listed here for easy side-by-side comparison.
- The `box10`/`box16` whole wall, door and wall teardown that were “not measured” last round are **all measured now**; the 200³ numbers in the old `PERF.md` use the 1024³/base0 placement — magnitudes are usable as a reference, but do not subtract item by item.

### 2.3 Irregular and special shapes

**Single-cell actions and shadows (p50, ms):**

| Shape | Baseline | Place 1 cell inside | Remove 1 cell | Shadow break | Shadow repair |
|---|---|---|---|---|---|
| `hall_x` | 0.191 | 0.0050 | 0.0021 | 0.094 | 0.027 |
| `hall_y` | 0.182 | 0.0050 | 0.0023 | 0.136 | 0.049 |
| `hall_z` | 0.190 | 0.017 | 0.013 | 0.173 | 0.073 |
| `sphere9` | 0.404 | 0.0067 | 0.0035 | 0.080 | 0.016 |
| `utube` | 0.328 | 0.023 | 0.034 | 0.080 | 0.033 |
| `net4` | 1.02 | 0.032 | 0.033 | 0.162 | 0.059 |
| `dumbbell` | 0.521 | 0.021 | 0.020 | 0.101 | 0.032 |

**Whole partition wall / door / wall teardown (p50, ms; specific cross-sections in the §1.1 notes):**

| Shape | Build whole partition wall (whole batch) | Open doorway | Close doorway | Tear down whole partition wall (whole batch) |
|---|---|---|---|---|
| `hall_x` | 0.123 | 0.0074 | 0.041 | 0.026 |
| `hall_y` | 0.129 | 0.011 | 0.037 | 0.031 |
| `hall_z` | 0.177 | 0.018 | 0.053 | 0.049 |
| `sphere9` | 0.513 | 0.029 | 0.140 | 0.267 |
| `utube` | 0.147 | 0.024 | 0.075 | 0.032 |
| `net4` | 0.332 | 0.027 | 0.121 | 0.066 |
| `dumbbell` | 0.327 | 0.028 | 0.104 | 0.170 |

**Single actions on synthetic shapes (p50, ms; per-block and stress in §3, §5):**

| Shape | Baseline | Place 1 cell inside | Remove 1 cell | Whole-plane cut (whole batch) | Open doorway | Close doorway | Whole-plane restore (whole batch) |
|---|---|---|---|---|---|---|---|
| `pipegrid` | 22.32 | 0.034 | 0.040 | 5.02 | 0.042 | 0.197 | 2.08 |
| `pipegrid_z16` | 7.71 | 0.018 | 0.029 | 3.01 | 0.018 | 0.066 | 0.639 |
| `manifold` | 5.70 | 0.013 | 0.0088 | 6.19 | 0.021 | 0.170 | 1.22 |
| `manifold_cut3` | 14.84 | 0.022 | 0.018 | 1.20 | 0.019 | 0.184 | 0.017 |
| `thinwall` | 2.38 | 0.011 | 0.0091 | 0.455 | 0.024 | 0.026 | 0.350 |

**Geometry results and notable points:**

- `net4`: place/remove 1 cell in a corridor, still 1 group (2,808 ↔ 2,807); cutting a 3×3 section in each of the two corridors → two groups 693 + 2,097.
- `sphere9`: place/remove 1 cell at the sphere centre (3,071 ↔ 3,070); cutting the whole disc cross-section at x=10 (253 cells) → 1,409 + 1,409; in the block-by-block cut only the 253rd block (the last) fully separates the two halves, verified step by step by the oracle.
- `utube`: cutting the 3×3 cross-section of the bottom arm (9 cells) → 117 + 549; the whole-plane batch needs only 9 cell edits.
- `dumbbell`: initially 2 groups (892 each); **pulling out the 9-cell plug** → 1,793 (2→1 groups, +9); **putting it back** → 1,784 (1→2 groups, −9). This round's whole-wall action is at x=9 inside Room A (does not pass through the plug); the engine time of the plug was not repeated in this round's `Round2Bench` (old V11Bench 0.033 / 0.118 ms, order-of-magnitude only); the final Paper `SBStress bench` and the mod's `dumbbell_plug` both cover pulling/inserting.
- `pipegrid`: one pipe has 558 cells; cutting one 3×3 cross-section detaches the front end into two segments such as 270/279 (oracle step-by-step verification), and the 9th block triggers the true split; cutting all 144 pipes = 144 events, 144 new groups (block-by-block ordered total 1,296 steps). The whole-plane 144-pipe batch needs only one split event: groups 1→145 (`manifold`) or 144→288 (`pipegrid` whole-plane cut).
- `manifold`: one pipe's 3×3 cross-section is 9 cells; `manifold_cut3` is a single pipe at z=5, and the 36-cell front end detaches from the main network (85,968 → 85,959, 1→2 groups). Whole-plane 144-pipe batch cut: 1→145 groups (1 main network + 144 pipe front ends), `splits=1` event.
- `thinwall`: each room has 27 cells, all going through the small-group per-cell path; whole-plane cut of 64 rooms → 512→576 groups; placing 1 cell in each of 5 rooms → still 512 groups.
- **The size of a group is not the only determining factor**: each 558-cell pipe in the pipe grid is 9 fragments in a page (complex pages), completely different in in-page shape from the dumbbell's 892-cell single cavity; for the same air volume, the more fragmented the page, the more expensive.

---

## 3. Block-by-block construction and teardown (new in Round 2)

**Conventions**: one `applyChanges` changes only 1 block. **Ordered** = row-major order (y rows, z inner; `hall_y/hall_z` use x rows; `net4` uses the two 3×3 corridor cross-sections by y rows); **random** = fixed-seed shuffle (`0x5EED0000 ^ shape.hashCode ^ order.hashCode`); **teardown** = reverse of the build order. Each shape runs several cycles (cycle counts are in `ROUND2_BENCH.md` §3 or the `n` column of `round2_percentiles.csv`). Percentiles use nearest-rank on each operation's raw ns; `total` is the sum over all samples in that series.
**Key change (final engine `31E58568…`)**: in last round's 1.1-final, block-by-block wall build ran a flood on **every step** (`floodRuns=steps`); this round single-cell A− goes through **fast negation** (26-neighbourhood non-splitting witness) → the vast majority of steps skip the block-graph flood, and only a true split such as “the last block” takes the full path. **Block-by-block wall build**: `shell200` ordered 39,035/39,204 hits (99.57%, 169 misses = 168 rollbacks + 1 split), total 3,009→**1,579 ms**, p50 0.053→**0.026 ms**, p95 0.122→**0.052 ms**, max still about 254 ms (the final true split); `shell128` 1,545→**138 ms**, `shell64` 341→**20.8 ms**; `shell200` random order **4,382 ms** (old 3,113; random-order misses 4,970, p95 0.62 ms). **Block-by-block wall teardown (A+1)**: after the incremental block fix `shell200` **526.6 ms** (p50 7.9 µs; old 111.3; initial build 4,970), `shell128` **32.3 ms** (old 29.4), `shell64` **6.6 ms** (old 25.4); `shell200` random-order teardown **369.1 ms** (old 117.6, 3.14× slower; p95 0.015 ms).

### 3.1 Block-by-block wall build · ordered (row-major)

| Shape | n | Total ms | Mean | Min | p50 (median) | p70 | p80 | p95 | p99 | Max |
|---|---|---|---|---|---|---|---|---|---|---|
| `box5` | 150 | 2.66 | 0.018 | 0.0036 | 0.0070 | 0.012 | 0.022 | 0.065 | 0.100 | 0.283 |
| `box8` | 192 | 1.71 | 0.0089 | 0.0034 | 0.0045 | 0.0064 | 0.0074 | 0.025 | 0.164 | 0.168 |
| `box10` | 200 | 2.72 | 0.014 | 0.0032 | 0.0052 | 0.0086 | 0.011 | 0.025 | 0.119 | 0.848 |
| `box12` | 288 | 2.63 | 0.0091 | 0.0032 | 0.0045 | 0.0054 | 0.0065 | 0.015 | 0.043 | 0.428 |
| `box16` | 256 | 2.64 | 0.010 | 0.0027 | 0.0085 | 0.0090 | 0.0095 | 0.019 | 0.140 | 0.220 |
| `box18` | 324 | 2.13 | 0.0066 | 0.0025 | 0.0035 | 0.0040 | 0.0044 | 0.0089 | 0.071 | 0.291 |
| `box32` | 1,024 | 7.67 | 0.0075 | 0.0029 | 0.0039 | 0.0046 | 0.0055 | 0.013 | 0.054 | 0.659 |
| `shell64` | 3,844 | 20.77 | 0.0054 | 0.0020 | 0.0031 | 0.0034 | 0.0038 | 0.0061 | 0.024 | 4.23 |
| `shell128` | 15,876 | 138.1 | 0.0087 | 0.0028 | 0.0052 | 0.0060 | 0.0066 | 0.011 | 0.026 | 16.14 |
| `shell200` | 39,204 | 1,579 | 0.040 | 0.0096 | 0.026 | 0.032 | 0.036 | 0.052 | 0.111 | 253.9 |
| `hall_x` | 196 | 0.824 | 0.0042 | 0.0020 | 0.0024 | 0.0025 | 0.0026 | 0.0047 | 0.076 | 0.093 |
| `hall_y` | 196 | 2.14 | 0.011 | 0.0034 | 0.0041 | 0.0050 | 0.0058 | 0.029 | 0.235 | 0.497 |
| `hall_z` | 196 | 1.53 | 0.0078 | 0.0023 | 0.0032 | 0.0037 | 0.0039 | 0.012 | 0.259 | 0.269 |
| `sphere9` | 253 | 2.04 | 0.0081 | 0.0017 | 0.0023 | 0.0027 | 0.0033 | 0.011 | 0.215 | 0.420 |
| `utube` | 72 | 2.61 | 0.036 | 0.0025 | 0.015 | 0.027 | 0.041 | 0.178 | 0.258 | 0.258 |
| `net4` | 144 | 4.51 | 0.031 | 0.0045 | 0.0097 | 0.012 | 0.017 | 0.203 | 0.281 | 0.287 |
| `dumbbell` | 154 | 1.70 | 0.011 | 0.0037 | 0.0078 | 0.0083 | 0.0086 | 0.013 | 0.158 | 0.274 |
| `pipegrid` | 1,296 | 39.82 | 0.031 | 0.0058 | 0.012 | 0.013 | 0.014 | 0.177 | 0.304 | 0.491 |
| `pipegrid_z16` | 1,296 | 13.33 | 0.010 | 0.0024 | 0.0035 | 0.0045 | 0.0058 | 0.052 | 0.094 | 0.237 |
| `manifold` | 1,296 | 19.14 | 0.015 | 0.0019 | 0.0025 | 0.0030 | 0.0040 | 0.083 | 0.197 | 1.27 |
| `manifold_cut3` | 72 | 18.48 | 0.257 | 0.0024 | 0.011 | 0.019 | 0.023 | 2.04 | 3.94 | 3.94 |
| `thinwall` | 576 | 3.07 | 0.0053 | 0.0031 | 0.0037 | 0.0042 | 0.0048 | 0.014 | 0.024 | 0.087 |
| `*` | 67,105 | 1,869 | 0.028 | 0.0017 | 0.019 | 0.026 | 0.031 | 0.047 | 0.118 | 253.9 |

### 3.2 Block-by-block wall build · random order

| Shape | n | Total ms | Mean | Min | p50 (median) | p70 | p80 | p95 | p99 | Max |
|---|---|---|---|---|---|---|---|---|---|---|
| `box5` | 125 | 2.94 | 0.024 | 0.0040 | 0.0059 | 0.015 | 0.030 | 0.091 | 0.180 | 0.316 |
| `box8` | 128 | 5.24 | 0.041 | 0.0036 | 0.0066 | 0.016 | 0.035 | 0.234 | 0.454 | 0.480 |
| `box10` | 200 | 3.87 | 0.019 | 0.0033 | 0.0050 | 0.0062 | 0.0090 | 0.078 | 0.313 | 0.390 |
| `box12` | 144 | 14.17 | 0.098 | 0.0062 | 0.012 | 0.018 | 0.042 | 0.627 | 1.20 | 1.95 |
| `box16` | 256 | 3.40 | 0.013 | 0.0029 | 0.0038 | 0.0056 | 0.015 | 0.056 | 0.141 | 0.203 |
| `box18` | 324 | 2.89 | 0.0089 | 0.0025 | 0.0032 | 0.0035 | 0.0039 | 0.045 | 0.070 | 0.226 |
| `box32` | 1,024 | 19.36 | 0.019 | 0.0029 | 0.0044 | 0.0065 | 0.012 | 0.089 | 0.195 | 0.574 |
| `shell64` | 3,844 | 57.28 | 0.015 | 0.0021 | 0.0034 | 0.0039 | 0.0050 | 0.079 | 0.115 | 4.47 |
| `shell128` | 15,876 | 480.2 | 0.030 | 0.0041 | 0.0073 | 0.0092 | 0.014 | 0.144 | 0.274 | 18.09 |
| `shell200` | 39,204 | 4,382 | 0.112 | 0.0092 | 0.025 | 0.028 | 0.032 | 0.620 | 0.814 | 106.9 |
| `hall_x` | 147 | 1.62 | 0.011 | 0.0023 | 0.0044 | 0.0059 | 0.0088 | 0.039 | 0.097 | 0.116 |
| `hall_y` | 147 | 3.06 | 0.021 | 0.0033 | 0.0066 | 0.021 | 0.027 | 0.092 | 0.146 | 0.159 |
| `hall_z` | 147 | 1.95 | 0.013 | 0.0025 | 0.0039 | 0.0097 | 0.013 | 0.051 | 0.080 | 0.359 |
| `sphere9` | 253 | 2.15 | 0.0085 | 0.0018 | 0.0023 | 0.0025 | 0.0028 | 0.031 | 0.151 | 0.282 |
| `utube` | 72 | 2.51 | 0.035 | 0.0047 | 0.013 | 0.018 | 0.029 | 0.161 | 0.189 | 0.189 |
| `net4` | 126 | 4.30 | 0.034 | 0.0044 | 0.0093 | 0.014 | 0.026 | 0.191 | 0.240 | 0.516 |
| `dumbbell` | 154 | 2.99 | 0.019 | 0.0036 | 0.0081 | 0.0091 | 0.013 | 0.084 | 0.136 | 0.197 |
| `pipegrid` | 1,296 | 56.26 | 0.043 | 0.0068 | 0.015 | 0.016 | 0.064 | 0.191 | 0.286 | 0.353 |
| `pipegrid_z16` | 1,296 | 25.16 | 0.019 | 0.0027 | 0.0045 | 0.0060 | 0.030 | 0.108 | 0.142 | 0.274 |
| `manifold` | 1,296 | 32.36 | 0.025 | 0.0020 | 0.0039 | 0.0050 | 0.015 | 0.117 | 0.296 | 1.40 |
| `manifold_cut3` | 72 | 22.97 | 0.319 | 0.0032 | 0.019 | 0.026 | 0.034 | 2.90 | 4.39 | 4.39 |
| `thinwall` | 576 | 4.29 | 0.0075 | 0.0033 | 0.0042 | 0.0066 | 0.011 | 0.019 | 0.037 | 0.123 |
| `*` | 66,707 | 5,131 | 0.077 | 0.0018 | 0.020 | 0.026 | 0.030 | 0.526 | 0.729 | 106.9 |

### 3.3 Block-by-block wall teardown · ordered (reverse order)

| Shape | n | Total ms | Mean | Min | p50 (median) | p70 | p80 | p95 | p99 | Max |
|---|---|---|---|---|---|---|---|---|---|---|
| `box5` | 150 | 1.64 | 0.011 | 0.0031 | 0.0060 | 0.0089 | 0.012 | 0.031 | 0.076 | 0.221 |
| `box8` | 192 | 1.47 | 0.0077 | 0.0024 | 0.0041 | 0.0089 | 0.012 | 0.023 | 0.032 | 0.035 |
| `box10` | 200 | 2.28 | 0.011 | 0.0024 | 0.0028 | 0.0032 | 0.0038 | 0.0058 | 0.031 | 1.55 |
| `box12` | 288 | 1.12 | 0.0039 | 0.0023 | 0.0030 | 0.0041 | 0.0045 | 0.0063 | 0.019 | 0.046 |
| `box16` | 256 | 1.56 | 0.0061 | 0.0023 | 0.0037 | 0.0046 | 0.0062 | 0.018 | 0.033 | 0.185 |
| `box18` | 324 | 1.11 | 0.0034 | 0.0021 | 0.0024 | 0.0029 | 0.0035 | 0.0054 | 0.017 | 0.065 |
| `box32` | 1,024 | 2.62 | 0.0026 | 0.0016 | 0.0019 | 0.0022 | 0.0024 | 0.0041 | 0.016 | 0.052 |
| `shell64` | 3,844 | 6.63 | 0.0017 | 0.0009 | 0.0013 | 0.0014 | 0.0016 | 0.0024 | 0.011 | 0.156 |
| `shell128` | 15,876 | 32.34 | 0.0020 | 0.0011 | 0.0016 | 0.0018 | 0.0019 | 0.0027 | 0.0099 | 1.07 |
| `shell200` | 39,204 | 526.6 | 0.013 | 0.0035 | 0.0079 | 0.0088 | 0.0095 | 0.014 | 0.053 | 124.4 |
| `hall_x` | 196 | 0.474 | 0.0024 | 0.0010 | 0.0016 | 0.0018 | 0.0020 | 0.0033 | 0.014 | 0.108 |
| `hall_y` | 196 | 0.748 | 0.0038 | 0.0022 | 0.0027 | 0.0030 | 0.0034 | 0.0078 | 0.027 | 0.046 |
| `hall_z` | 196 | 0.438 | 0.0022 | 0.0013 | 0.0016 | 0.0017 | 0.0019 | 0.0042 | 0.017 | 0.064 |
| `sphere9` | 253 | 2.41 | 0.0095 | 0.0024 | 0.0035 | 0.0053 | 0.0087 | 0.022 | 0.205 | 0.223 |
| `utube` | 72 | 1.05 | 0.015 | 0.0015 | 0.012 | 0.017 | 0.022 | 0.037 | 0.067 | 0.067 |
| `net4` | 144 | 2.52 | 0.018 | 0.0028 | 0.0055 | 0.0078 | 0.012 | 0.025 | 0.049 | 1.36 |
| `dumbbell` | 154 | 1.02 | 0.0066 | 0.0027 | 0.0057 | 0.0060 | 0.0062 | 0.011 | 0.027 | 0.037 |
| `pipegrid` | 1,296 | 12.29 | 0.0095 | 0.0039 | 0.0088 | 0.0093 | 0.0097 | 0.012 | 0.037 | 0.130 |
| `pipegrid_z16` | 1,296 | 3.35 | 0.0026 | 0.0013 | 0.0018 | 0.0021 | 0.0024 | 0.0044 | 0.010 | 0.266 |
| `manifold` | 1,296 | 2.32 | 0.0018 | 0.0011 | 0.0015 | 0.0017 | 0.0018 | 0.0027 | 0.0071 | 0.067 |
| `manifold_cut3` | 72 | 0.853 | 0.012 | 0.0014 | 0.0093 | 0.017 | 0.020 | 0.029 | 0.032 | 0.032 |
| `thinwall` | 576 | 3.09 | 0.0054 | 0.0020 | 0.0032 | 0.0041 | 0.0050 | 0.011 | 0.056 | 0.197 |
| `*` | 67,105 | 607.9 | 0.0091 | 0.0009 | 0.0052 | 0.0081 | 0.0088 | 0.012 | 0.036 | 124.4 |

### 3.4 Block-by-block wall teardown · random (reverse of the random build)

| Shape | n | Total ms | Mean | Min | p50 (median) | p70 | p80 | p95 | p99 | Max |
|---|---|---|---|---|---|---|---|---|---|---|
| `box5` | 125 | 0.707 | 0.0057 | 0.0026 | 0.0043 | 0.0055 | 0.0070 | 0.015 | 0.020 | 0.023 |
| `box8` | 128 | 1.12 | 0.0088 | 0.0025 | 0.0057 | 0.0088 | 0.012 | 0.029 | 0.038 | 0.053 |
| `box10` | 200 | 1.00 | 0.0050 | 0.0024 | 0.0036 | 0.0043 | 0.0050 | 0.016 | 0.030 | 0.032 |
| `box12` | 144 | 1.60 | 0.011 | 0.0050 | 0.0080 | 0.0085 | 0.0089 | 0.028 | 0.105 | 0.110 |
| `box16` | 256 | 1.34 | 0.0052 | 0.0022 | 0.0028 | 0.0032 | 0.0038 | 0.0063 | 0.049 | 0.239 |
| `box18` | 324 | 1.21 | 0.0037 | 0.0021 | 0.0026 | 0.0029 | 0.0033 | 0.0053 | 0.025 | 0.145 |
| `box32` | 1,024 | 3.30 | 0.0032 | 0.0016 | 0.0022 | 0.0026 | 0.0035 | 0.0074 | 0.017 | 0.063 |
| `shell64` | 3,844 | 7.32 | 0.0019 | 0.0010 | 0.0015 | 0.0017 | 0.0020 | 0.0034 | 0.0086 | 0.043 |
| `shell128` | 15,876 | 52.88 | 0.0033 | 0.0016 | 0.0027 | 0.0030 | 0.0033 | 0.0061 | 0.015 | 0.114 |
| `shell200` | 39,204 | 369.1 | 0.0094 | 0.0035 | 0.0086 | 0.0099 | 0.011 | 0.015 | 0.027 | 7.92 |
| `hall_x` | 147 | 0.330 | 0.0022 | 0.0016 | 0.0020 | 0.0021 | 0.0022 | 0.0032 | 0.010 | 0.013 |
| `hall_y` | 147 | 0.883 | 0.0060 | 0.0023 | 0.0031 | 0.0036 | 0.0040 | 0.013 | 0.035 | 0.254 |
| `hall_z` | 147 | 0.405 | 0.0028 | 0.0013 | 0.0017 | 0.0031 | 0.0034 | 0.0058 | 0.018 | 0.019 |
| `sphere9` | 253 | 0.971 | 0.0038 | 0.0014 | 0.0021 | 0.0027 | 0.0031 | 0.010 | 0.049 | 0.093 |
| `utube` | 72 | 0.804 | 0.011 | 0.0034 | 0.0076 | 0.011 | 0.016 | 0.025 | 0.058 | 0.058 |
| `net4` | 126 | 0.967 | 0.0077 | 0.0026 | 0.0064 | 0.0079 | 0.0089 | 0.019 | 0.030 | 0.031 |
| `dumbbell` | 154 | 0.837 | 0.0054 | 0.0026 | 0.0054 | 0.0057 | 0.0060 | 0.0086 | 0.027 | 0.029 |
| `pipegrid` | 1,296 | 12.65 | 0.0098 | 0.0044 | 0.0092 | 0.010 | 0.011 | 0.015 | 0.035 | 0.251 |
| `pipegrid_z16` | 1,296 | 3.40 | 0.0026 | 0.0014 | 0.0022 | 0.0025 | 0.0028 | 0.0045 | 0.0098 | 0.028 |
| `manifold` | 1,296 | 2.95 | 0.0023 | 0.0012 | 0.0019 | 0.0022 | 0.0024 | 0.0034 | 0.0081 | 0.113 |
| `manifold_cut3` | 72 | 0.950 | 0.013 | 0.0016 | 0.011 | 0.018 | 0.021 | 0.030 | 0.043 | 0.043 |
| `thinwall` | 576 | 2.39 | 0.0042 | 0.0021 | 0.0031 | 0.0035 | 0.0038 | 0.0065 | 0.029 | 0.110 |
| `*` | 66,707 | 467.1 | 0.0070 | 0.0010 | 0.0059 | 0.0088 | 0.0098 | 0.014 | 0.024 | 7.92 |

### 3.5 Block-by-block shell build and teardown (from an all-PASSABLE empty map, in “distance to source” order)

`shell_perblock_build` starts from completely empty and places baseline barrier blocks one by one (not only the 6 outermost faces of the shell, but all barrier blocks in the order of `Geometry.orderedCells`); `shell_perblock_destroy` tears down block by block in reverse order. A block-by-block shell for `shell200` did not enter the official run; `shell128` has build only (destroy is only a probe of about 16.9 s). During the build `floodRuns=0` (placing barrier only adds A/merges); every teardown step opens a shadow column, so almost every step runs a flood and the long tail is obvious. **Both are faster on the final engine than in the old round** (after the A+ incremental block fix): `shell64` build 379→**135.8 ms** (2.8× faster; p50 3.2 µs, p95 0.023 ms), teardown 1,446→**748.4 ms** (1.9× faster; p95 0.227 ms, 3,843 floods); `shell128` build 1,478→**2,324 ms** (p95 0.136 ms). Exact values are in the tables below and `old_vs_new_key`.

**Block-by-block shell build:**

| Shape | n | Total ms | Mean | Min | p50 (median) | p70 | p80 | p95 | p99 | Max |
|---|---|---|---|---|---|---|---|---|---|---|
| `box5` | 150 | 1.99 | 0.013 | 0.0016 | 0.0079 | 0.012 | 0.018 | 0.042 | 0.118 | 0.127 |
| `box8` | 384 | 5.28 | 0.014 | 0.0020 | 0.0078 | 0.011 | 0.020 | 0.039 | 0.076 | 0.234 |
| `box10` | 600 | 3.52 | 0.0059 | 0.0018 | 0.0028 | 0.0034 | 0.0044 | 0.020 | 0.037 | 0.250 |
| `box12` | 864 | 5.93 | 0.0069 | 0.0013 | 0.0024 | 0.0029 | 0.0040 | 0.029 | 0.063 | 0.145 |
| `box16` | 1,536 | 11.66 | 0.0076 | 0.0013 | 0.0025 | 0.0034 | 0.0068 | 0.029 | 0.064 | 0.329 |
| `box18` | 1,944 | 15.18 | 0.0078 | 0.0014 | 0.0032 | 0.0044 | 0.013 | 0.025 | 0.059 | 0.344 |
| `box32` | 6,144 | 41.17 | 0.0067 | 0.0012 | 0.0034 | 0.0055 | 0.0082 | 0.021 | 0.043 | 0.230 |
| `shell64` | 23,064 | 135.8 | 0.0059 | 0.0007 | 0.0032 | 0.0035 | 0.0040 | 0.023 | 0.034 | 1.91 |
| `shell128` | 95,256 | 2,324 | 0.024 | 0.0008 | 0.0077 | 0.010 | 0.017 | 0.136 | 0.193 | 9.93 |
| `hall_x` | 1,862 | 4.01 | 0.0022 | 0.0007 | 0.0012 | 0.0026 | 0.0037 | 0.0051 | 0.0096 | 0.027 |
| `hall_y` | 1,862 | 6.12 | 0.0033 | 0.0010 | 0.0018 | 0.0023 | 0.0037 | 0.0091 | 0.027 | 0.074 |
| `hall_z` | 1,862 | 5.58 | 0.0030 | 0.0010 | 0.0018 | 0.0028 | 0.0042 | 0.0067 | 0.014 | 0.215 |
| `sphere9` | 918 | 6.00 | 0.0065 | 0.0009 | 0.0026 | 0.0066 | 0.0085 | 0.027 | 0.041 | 0.140 |
| `utube` | 912 | 6.00 | 0.0066 | 0.0014 | 0.0042 | 0.0067 | 0.0082 | 0.015 | 0.049 | 0.166 |
| `net4` | 2,208 | 15.44 | 0.0070 | 0.0016 | 0.0046 | 0.0065 | 0.010 | 0.019 | 0.031 | 0.155 |
| `dumbbell` | 1,199 | 8.53 | 0.0071 | 0.0016 | 0.0045 | 0.0058 | 0.015 | 0.019 | 0.030 | 0.095 |
| `*` | 143,158 | 2,607 | 0.018 | 0.0007 | 0.0033 | 0.0091 | 0.016 | 0.115 | 0.177 | 9.93 |

**Block-by-block shell teardown:**

| Shape | n | Total ms | Mean | Min | p50 (median) | p70 | p80 | p95 | p99 | Max |
|---|---|---|---|---|---|---|---|---|---|---|
| `box5` | 150 | 5.06 | 0.034 | 0.0022 | 0.011 | 0.018 | 0.024 | 0.128 | 0.542 | 0.933 |
| `box8` | 384 | 10.72 | 0.028 | 0.0018 | 0.0083 | 0.013 | 0.023 | 0.150 | 0.285 | 0.467 |
| `box10` | 600 | 17.51 | 0.029 | 0.0015 | 0.0022 | 0.0028 | 0.0071 | 0.217 | 0.372 | 0.656 |
| `box12` | 864 | 15.91 | 0.018 | 0.0018 | 0.0039 | 0.0063 | 0.011 | 0.078 | 0.306 | 0.473 |
| `box16` | 1,536 | 31.40 | 0.020 | 0.0016 | 0.0031 | 0.0059 | 0.0097 | 0.102 | 0.278 | 0.630 |
| `box18` | 1,944 | 30.35 | 0.016 | 0.0016 | 0.0023 | 0.0031 | 0.0054 | 0.094 | 0.171 | 0.781 |
| `box32` | 6,144 | 132.9 | 0.022 | 0.0009 | 0.0017 | 0.0030 | 0.0047 | 0.144 | 0.221 | 0.685 |
| `shell64` | 23,064 | 748.4 | 0.032 | 0.0011 | 0.0016 | 0.0018 | 0.0026 | 0.227 | 0.334 | 2.77 |
| `hall_x` | 1,862 | 11.76 | 0.0063 | 0.0006 | 0.0010 | 0.0018 | 0.0097 | 0.025 | 0.071 | 0.156 |
| `hall_y` | 1,862 | 13.54 | 0.0073 | 0.0009 | 0.0026 | 0.0034 | 0.0041 | 0.011 | 0.158 | 0.928 |
| `hall_z` | 1,862 | 10.85 | 0.0058 | 0.0009 | 0.0015 | 0.0029 | 0.010 | 0.022 | 0.050 | 0.138 |
| `sphere9` | 918 | 17.39 | 0.019 | 0.0008 | 0.0018 | 0.0048 | 0.024 | 0.102 | 0.157 | 0.413 |
| `utube` | 912 | 13.09 | 0.014 | 0.0014 | 0.0042 | 0.0058 | 0.0077 | 0.062 | 0.166 | 0.221 |
| `net4` | 2,208 | 27.22 | 0.012 | 0.0014 | 0.0040 | 0.0058 | 0.018 | 0.051 | 0.080 | 0.461 |
| `dumbbell` | 1,199 | 20.54 | 0.017 | 0.0015 | 0.0039 | 0.0050 | 0.024 | 0.077 | 0.144 | 0.205 |
| `*` | 47,902 | 1,135 | 0.024 | 0.0006 | 0.0018 | 0.0032 | 0.0062 | 0.165 | 0.299 | 2.77 |

### 3.6 Synthetic shapes block by block (ordered / random, build / teardown)

**Block-by-block wall build · ordered:**

| Shape | n | Total ms | Mean | Min | p50 (median) | p70 | p80 | p95 | p99 | Max |
|---|---|---|---|---|---|---|---|---|---|---|
| `pipegrid` | 1,296 | 39.82 | 0.031 | 0.0058 | 0.012 | 0.013 | 0.014 | 0.177 | 0.304 | 0.491 |
| `pipegrid_z16` | 1,296 | 13.33 | 0.010 | 0.0024 | 0.0035 | 0.0045 | 0.0058 | 0.052 | 0.094 | 0.237 |
| `manifold` | 1,296 | 19.14 | 0.015 | 0.0019 | 0.0025 | 0.0030 | 0.0040 | 0.083 | 0.197 | 1.27 |
| `manifold_cut3` | 72 | 18.48 | 0.257 | 0.0024 | 0.011 | 0.019 | 0.023 | 2.04 | 3.94 | 3.94 |
| `thinwall` | 576 | 3.07 | 0.0053 | 0.0031 | 0.0037 | 0.0042 | 0.0048 | 0.014 | 0.024 | 0.087 |

**Block-by-block wall build · random:**

| Shape | n | Total ms | Mean | Min | p50 (median) | p70 | p80 | p95 | p99 | Max |
|---|---|---|---|---|---|---|---|---|---|---|
| `pipegrid` | 1,296 | 56.26 | 0.043 | 0.0068 | 0.015 | 0.016 | 0.064 | 0.191 | 0.286 | 0.353 |
| `pipegrid_z16` | 1,296 | 25.16 | 0.019 | 0.0027 | 0.0045 | 0.0060 | 0.030 | 0.108 | 0.142 | 0.274 |
| `manifold` | 1,296 | 32.36 | 0.025 | 0.0020 | 0.0039 | 0.0050 | 0.015 | 0.117 | 0.296 | 1.40 |
| `manifold_cut3` | 72 | 22.97 | 0.319 | 0.0032 | 0.019 | 0.026 | 0.034 | 2.90 | 4.39 | 4.39 |
| `thinwall` | 576 | 4.29 | 0.0075 | 0.0033 | 0.0042 | 0.0066 | 0.011 | 0.019 | 0.037 | 0.123 |

**Block-by-block wall teardown · ordered:**

| Shape | n | Total ms | Mean | Min | p50 (median) | p70 | p80 | p95 | p99 | Max |
|---|---|---|---|---|---|---|---|---|---|---|
| `pipegrid` | 1,296 | 12.29 | 0.0095 | 0.0039 | 0.0088 | 0.0093 | 0.0097 | 0.012 | 0.037 | 0.130 |
| `pipegrid_z16` | 1,296 | 3.35 | 0.0026 | 0.0013 | 0.0018 | 0.0021 | 0.0024 | 0.0044 | 0.010 | 0.266 |
| `manifold` | 1,296 | 2.32 | 0.0018 | 0.0011 | 0.0015 | 0.0017 | 0.0018 | 0.0027 | 0.0071 | 0.067 |
| `manifold_cut3` | 72 | 0.853 | 0.012 | 0.0014 | 0.0093 | 0.017 | 0.020 | 0.029 | 0.032 | 0.032 |
| `thinwall` | 576 | 3.09 | 0.0054 | 0.0020 | 0.0032 | 0.0041 | 0.0050 | 0.011 | 0.056 | 0.197 |

**Block-by-block wall teardown · random:**

| Shape | n | Total ms | Mean | Min | p50 (median) | p70 | p80 | p95 | p99 | Max |
|---|---|---|---|---|---|---|---|---|---|---|
| `pipegrid` | 1,296 | 12.65 | 0.0098 | 0.0044 | 0.0092 | 0.010 | 0.011 | 0.015 | 0.035 | 0.251 |
| `pipegrid_z16` | 1,296 | 3.40 | 0.0026 | 0.0014 | 0.0022 | 0.0025 | 0.0028 | 0.0045 | 0.0098 | 0.028 |
| `manifold` | 1,296 | 2.95 | 0.0023 | 0.0012 | 0.0019 | 0.0022 | 0.0024 | 0.0034 | 0.0081 | 0.113 |
| `manifold_cut3` | 72 | 0.950 | 0.013 | 0.0016 | 0.011 | 0.018 | 0.021 | 0.030 | 0.043 | 0.043 |
| `thinwall` | 576 | 2.39 | 0.0042 | 0.0021 | 0.0031 | 0.0035 | 0.0038 | 0.0065 | 0.029 | 0.110 |

### 3.7 Incremental rooms (all empty → block-by-block/batched shell build → verify → shell teardown)

| Shape | Block-by-block build (random) | Block-by-block teardown (reverse order) | 64-block batch build | 64-block batch teardown |
|---|---|---|---|---|
| `box32` | 103.6（p50 0.0081；p95 0.056；max 0.410） | 390.5（p50 0.0072；p95 0.311；max 1.96） | 52.49（p50 0.380；p95 1.77；max 2.38） | 61.54（p50 0.196；p95 2.49；max 3.20） |
| `shell64` | 863.4（p50 0.027；p95 0.102；max 5.54） | 4,089（p50 0.020；p95 0.874；max 4.82） | 329.3（p50 0.446；p95 2.81；max 6.18） | 1,080（p50 0.479；p95 11.78；max 14.33） |

- **Shell build**: A appears only when “barrier is touched in all six directions”; there is no flood (`removedA=0`); block-by-block random build `shell64` 23,064 steps **863 ms** (old 555; p50 0.027, p95 0.102 ms); 64-block batch 329 ms (old 254). `box32` block-by-block build 104 ms (old 126). Incremental shell-build A+ page maintenance still has about 1.3–1.6× cost (the initial build was 2,005 ms and has been fixed).
- **Shell teardown**: **random block-by-block teardown of a whole room is still the most expensive teardown** — each removed cell opens a shadow column and breaks A into multiple small groups; but the Block graph brings `shell64` 23,064 steps down from last round's 49.0 s to **4.09 s** (p50 0.020 ms, p95 0.874 ms, max 4.8 ms; 21,525 floods), and 64-block batch teardown is 1.08 s (old 2.79 s). `box32` block-by-block 391 ms (old 1,156 ms) vs batch teardown 62 ms (old 96 ms). **Use batches for room teardown where possible**.
- This differs from “block-by-block partition-wall teardown” in §3.3: on the final engine, block-by-block partition-wall teardown of `shell200` is about 13 µs per A+1 step (total 527 ms, A+ incremental maintenance), while block-by-block shell teardown is 1.6 µs for most steps but pays for the shadow/small-group long tail (p95 0.227 ms, 3,843 floods, total 748 ms). The mechanisms differ, but neither is the initial build's whole-page rewrite any more.

### 3.8 Final engine vs old 1.1-final: overall comparison (official placement)

Each row below is the total time/p50/p95 of the same official-placement scenario for the 18:42 old 1.1-final baseline (`round2_percentiles.csv`) and the 19:35 final engine (`SealEngine` `31E58568…`; `round2_new_percentiles.csv`). **Note the asymmetric load between rounds** (load 60–70% when the old baseline ran; standalone/R512 etc. ran concurrently on the same machine during the final rerun, so absolute values fluctuate) — read relative magnitudes and mechanisms, do not treat each item as an exact multiple. The A+ regression of the initial 6B9F58F5 build (block-by-block wall teardown 4,970 ms, etc.) is retained in `round2_new_6b9f58f5_*` and `DEGRADATION.md` §2.9; the table below already reflects the A+ incremental block fix.

| Action (official placement) | Old total ms | New total ms | p50: old→new ms | p95: old→new ms | New vs old (total time) |
|---|---|---|---|---|---|
| Initial complete check shell200 | 2,899 | 1,388 | 1,046 → 662.4 | 1,853 → 725.3 | 2.1× faster |
| Place 1 cell inside (A−1) shell200 | 0.339 | 0.146 | 0.111 → 0.043 | 0.131 → 0.085 | 2.3× faster |
| Remove 1 cell (A+1) shell200 | 0.031 | 0.042 | 0.0087 → 0.011 | 0.020 → 0.028 | 1.4× slower |
| Knock the outer shell at a face centre (shadow column) shell200 | 4.80 | 5.55 | 1.50 → 1.61 | 1.85 → 2.45 | 1.2× slower |
| Repair the outer shell (A+) shell200 | 0.404 | 0.599 | 0.125 → 0.198 | 0.169 → 0.214 | 1.5× slower |
| Open door (A+ merge) shell200 | 610.0 | 1.97 | 65.26 → 0.108 | 143.0 → 1.09 | **310× faster** |
| Close door (A− true split) shell200 | 3,035 | 23.88 | 329.4 → 2.85 | 472.7 → 3.57 | **127× faster** |
| Whole-wall one-batch build shell200 | 7,132 | 5,641 | 1,284 → 1,227 | 2,109 → 1,330 | 1.3× faster |
| Whole-wall one-batch teardown shell200 | 625.0 | 448.3 | 100.9 → 68.42 | 120.4 → 106.2 | 1.4× faster |
| Whole-row one-batch build shell200 | 2,659 | 7,692 | 4.04 → 11.08 | 8.22 → 38.97 | 2.9× slower |
| Random 64-block one-batch build shell200 | 11,797 | 18,707 | 16.41 → 28.71 | 35.14 → 41.15 | 1.6× slower |
| Block-by-block wall build · ordered shell200 | 3,009 | 1,579 | 0.053 → 0.026 | 0.122 → 0.052 | 1.9× faster |
| Block-by-block wall build · random shell200 | 3,113 | 4,382 | 0.055 → 0.025 | 0.119 → 0.620 | 1.4× slower |
| Block-by-block wall teardown · ordered shell200 | 111.3 | 526.6 | 0.0015 → 0.0079 | 0.0036 → 0.014 | 4.7× slower |
| Random 64-block one-batch teardown shell200 | 156.9 | 126.5 | 0.120 → 0.214 | 0.170 → 0.271 | 1.2× faster |
| Block-by-block shell build shell64 | 378.6 | 135.8 | 0.0081 → 0.0032 | 0.059 → 0.023 | 2.8× faster |
| Block-by-block shell teardown shell64 | 1,446 | 748.4 | 0.0047 → 0.0016 | 0.409 → 0.227 | 1.9× faster |
| Incremental block-by-block shell build shell64 | 554.6 | 863.4 | 0.013 → 0.027 | 0.075 → 0.102 | 1.6× slower |
| Incremental block-by-block shell teardown shell64 | 48,974 | 4,089 | 0.019 → 0.020 | 17.19 → 0.874 | **12× faster** |
| Incremental 64-block one-batch shell build shell64 | 254.2 | 329.3 | 0.431 → 0.446 | 1.94 → 2.81 | 1.3× slower |
| Incremental 64-block one-batch shell teardown shell64 | 2,788 | 1,080 | 0.506 → 0.479 | 52.06 → 11.78 | 2.6× faster |
| Close door at a single-pipe cross-section (block 1×1 doorway) manifold_cut3 | 774.4 | 8.29 | 19.50 → 0.184 | 29.13 → 0.432 | **93× faster** |
| Block-by-block build of the whole plane wall manifold | 3,369 | 19.14 | 0.076 → 0.0025 | 23.69 → 0.083 | **176× faster** |
| Block-by-block build of the whole plane wall pipegrid | 60.69 | 39.82 | 0.027 → 0.012 | 0.176 → 0.177 | 1.5× faster |
| Stress: 200³ door close ×10 | 2,333 | 13.69 | 225.0 → 1.35 | 301.2 → 1.71 | **170× faster** |
| Stress: pipe-grid whole-plane cut ×100 | 3,273 | 321.7 | 31.02 → 2.71 | 45.17 → 5.28 | **10× faster** |
| Stress: manifold-plate single-pipe cut ×40 | 1,064 | 6.04 | 26.53 → 0.116 | 34.70 → 0.223 | **176× faster** |
| Long run 32³ random single cell ×1500 | 57.67 | 7.28 | 0.035 → 0.0036 | 0.077 → 0.012 | 7.9× faster |
| Long run 64³ random single cell ×600 | 44.89 | 6.19 | 0.076 → 0.0083 | 0.133 → 0.017 | 7.3× faster |

---

## 4. Fast wall build / teardown and doors

**Conventions**: `full-row batch` = each batch builds one row of the whole wall (fixed y, `W/row width` batches in total); `random batch` = fixed-seed shuffle, `rb` per batch (64 when the wall is ≥512 cells, otherwise `max(8,ceil(W/8))`); `whole-plane batch` = the whole wall in one `applyChanges`; `block-by-block (ordered)` = §3.1. Teardown is analogous: `whole-plane one-batch teardown` (at the end of rows/randbatch/batch cycles), `full-row teardown`, `random-batch teardown`, `block-by-block teardown`. Each cell in the tables is **total ms (p50 ms)**.

**Wall build:**

| Shape | Full-row batch | Random batch | Whole-plane batch | Block-by-block (ordered) |
|---|---|---|---|---|
| `box5` | 3.65（0.071） | 2.14（0.052） | 1.03（0.070） | 2.66（0.0070） |
| `box8` | 13.35（0.199） | 15.29（0.227） | 4.13（0.324） | 1.71（0.0045） |
| `box10` | 15.04（0.120） | 12.51（0.136） | 3.51（0.200） | 2.72（0.0052） |
| `box12` | 21.68（0.156） | 5.66（0.071） | 3.05（0.227） | 2.63（0.0045） |
| `box16` | 15.53（0.109） | 12.65（0.180） | 6.45（0.472） | 2.64（0.0085） |
| `box18` | 24.43（0.130） | 22.52（0.270） | 9.99（0.765） | 2.13（0.0035） |
| `box32` | 88.93（0.272） | 82.10（0.565） | 41.53（3.55） | 7.67（0.0039） |
| `shell64` | 214.2（0.510） | 390.3（1.50） | 79.45（11.04） | 20.77（0.0031） |
| `shell128` | 1,057（2.08） | 2,311（8.72） | 753.6（120.9） | 138.1（0.0052） |
| `shell200` | 7,692（11.08） | 18,707（28.71） | 5,641（1,227） | 1,579（0.026） |
| `hall_x` | 2.04（0.026） | 2.42（0.041） | 1.63（0.123） | 0.824（0.0024） |
| `hall_y` | 1.47（0.114） | 2.05（0.031） | 2.34（0.129） | 2.14（0.0041） |
| `hall_z` | 3.57（0.055） | 3.30（0.044） | 2.64（0.177） | 1.53（0.0032） |
| `sphere9` | 14.26（0.082） | 18.39（0.232） | 6.47（0.513） | 2.04（0.0023） |
| `utube` | 1.63（0.056） | 2.41（0.109） | 1.89（0.147） | 2.61（0.015） |
| `net4` | 4.81（0.171） | 4.26（0.150） | 3.90（0.332） | 4.51（0.0097） |
| `dumbbell` | 6.22（0.102） | 6.05（0.099） | 3.69（0.327） | 1.70（0.0078） |
| `pipegrid` | 219.1（0.722） | 301.3（1.55） | 63.92（5.02） | 39.82（0.012） |
| `pipegrid_z16` | 69.95（0.211） | 93.86（0.444） | 36.31（3.01） | 13.33（0.0035） |
| `manifold` | 129.9（0.339） | 264.7（1.52） | 67.59（6.19） | 19.14（0.0025） |
| `manifold_cut3` | 10.77（0.047） | 10.38（0.063） | 16.77（1.20） | 18.48（0.011） |
| `thinwall` | 10.03（0.046） | 15.60（0.164） | 7.27（0.455） | 3.07（0.0037） |
| `*` | 9,619（0.350） | 22,286（1.40） | 6,758（0.425） | 1,869（0.019） |

**Wall teardown:**

| Shape | Whole-plane one-batch teardown | Full-row teardown | Random-batch teardown | Block-by-block teardown |
|---|---|---|---|---|
| `box5` | 0.616（0.036） | 0.329（0.0083） | 0.475（0.014） | 1.64（0.0060） |
| `box8` | 2.60（0.177） | 2.32（0.029） | 2.60（0.034） | 1.47（0.0041） |
| `box10` | 2.48（0.122） | 1.67（0.013） | 2.78（0.034） | 2.28（0.0028） |
| `box12` | 4.43（0.292） | 1.63（0.013） | 3.38（0.027） | 1.12（0.0030） |
| `box16` | 7.44（0.281） | 4.87（0.015） | 4.54（0.043） | 1.56（0.0037） |
| `box18` | 5.40（0.335） | 3.29（0.016） | 5.54（0.050） | 1.11（0.0024） |
| `box32` | 14.00（0.882） | 7.58（0.039） | 8.09（0.050） | 2.62（0.0019） |
| `shell64` | 20.20（2.12） | 5.63（0.025） | 10.73（0.039） | 6.63（0.0013） |
| `shell128` | 92.92（11.91） | 19.51（0.069） | 20.12（0.073） | 32.34（0.0016） |
| `shell200` | 448.3（68.42） | 22.24（0.084） | 126.5（0.214） | 526.6（0.0079） |
| `hall_x` | 0.451（0.026） | 0.191（0.0038） | 0.643（0.0088） | 0.474（0.0016） |
| `hall_y` | 0.551（0.031） | 0.192（0.030） | 0.535（0.0068） | 0.748（0.0027） |
| `hall_z` | 0.877（0.049） | 0.390（0.0065） | 0.698（0.011） | 0.438（0.0016） |
| `sphere9` | 4.51（0.267） | 1.51（0.011） | 4.17（0.053） | 2.41（0.0035） |
| `utube` | 0.521（0.032） | 0.357（0.016） | 0.456（0.034） | 1.05（0.012） |
| `net4` | 0.937（0.066） | 0.408（0.019） | 0.589（0.018） | 2.52（0.0055） |
| `dumbbell` | 2.44（0.170） | 1.31（0.027） | 1.85（0.029） | 1.02（0.0057） |
| `pipegrid` | 30.72（2.08） | 7.53（0.032） | 30.70（0.187） | 12.29（0.0088） |
| `pipegrid_z16` | 10.01（0.639） | 4.25（0.020） | 9.40（0.043） | 3.35（0.0018） |
| `manifold` | 16.88（1.22） | 9.32（0.047） | 13.34（0.073） | 2.32（0.0015） |
| `manifold_cut3` | 0.269（0.017） | 0.151（0.0042） | 0.208（0.0069） | 0.853（0.0093） |
| `thinwall` | 7.20（0.350） | 3.55（0.018） | 6.27（0.064） | 3.09（0.0032） |
| `*` | 673.7（0.225） | 98.22（0.028） | 253.6（0.070） | 607.9（0.0052） |

**Doors (on the split state after the whole wall has been built): open = change 1 cell at the centre of the doorway to PASSABLE (A+1, two groups merge); close = change it back to BARRIER (A−1, true split). Each cell is `p50 / p95 / max` ms:**

| Shape | n | Door open (A+1 merge): p50 / p95 / max | Door close (A−1 split): p50 / p95 / max |
|---|---|---|---|
| `box5` | 33 | 0.024 / 0.055 / 0.168 | 0.076 / 0.218 / 0.269 |
| `box8` | 27 | 0.059 / 0.080 / 0.085 | 0.213 / 0.614 / 1.04 |
| `box10` | 26 | 0.035 / 0.076 / 0.114 | 0.120 / 0.339 / 0.403 |
| `box12` | 25 | 0.042 / 0.089 / 0.092 | 0.103 / 0.675 / 1.02 |
| `box16` | 24 | 0.038 / 0.077 / 0.084 | 0.111 / 0.272 / 0.286 |
| `box18` | 24 | 0.035 / 0.098 / 0.121 | 0.268 / 0.451 / 0.647 |
| `box32` | 24 | 0.033 / 0.114 / 0.146 | 0.285 / 0.583 / 0.611 |
| `shell64` | 15 | 0.024 / 0.090 / 0.090 | 0.367 / 0.481 / 0.481 |
| `shell128` | 10 | 0.026 / 0.075 / 0.075 | 0.705 / 0.813 / 0.813 |
| `shell200` | 9 | 0.108 / 1.09 / 1.09 | 2.85 / 3.57 / 3.57 |
| `hall_x` | 29 | 0.0074 / 0.020 / 0.055 | 0.041 / 0.079 / 0.245 |
| `hall_y` | 29 | 0.011 / 0.043 / 0.056 | 0.037 / 0.129 / 0.146 |
| `hall_z` | 29 | 0.018 / 0.056 / 0.065 | 0.053 / 0.157 / 0.193 |
| `sphere9` | 24 | 0.029 / 0.062 / 0.273 | 0.140 / 0.286 / 0.368 |
| `utube` | 38 | 0.024 / 0.082 / 0.121 | 0.075 / 0.250 / 0.287 |
| `net4` | 37 | 0.027 / 0.046 / 0.134 | 0.121 / 0.190 / 0.278 |
| `dumbbell` | 26 | 0.028 / 0.050 / 0.073 | 0.104 / 0.135 / 0.136 |
| `pipegrid` | 24 | 0.042 / 0.081 / 0.122 | 0.197 / 0.269 / 0.324 |
| `pipegrid_z16` | 24 | 0.018 / 0.035 / 0.051 | 0.066 / 0.110 / 0.133 |
| `manifold` | 24 | 0.021 / 0.041 / 0.041 | 0.170 / 0.322 / 0.357 |
| `manifold_cut3` | 38 | 0.019 / 0.036 / 0.083 | 0.184 / 0.432 / 0.510 |
| `thinwall` | 24 | 0.024 / 0.076 / 0.124 | 0.026 / 0.048 / 0.059 |
| `*` | 563 | 0.028 / 0.082 / 1.09 | 0.114 / 0.510 / 3.57 |

**How to read this:**

- **Wall build (final engine)**: on 200³, **block-by-block ordered 1,579 ms** (p50 0.026 ms; 39,035/39,204 hits; only 169 floods) is the same order as **whole-plane one batch 1,227 ms** (p50; 5 runs total 5,641 ms); **full-row batch** 7,692 ms (p50 11.1 ms/batch, 396 batches → each batch of 198 cells A− does not enter fast negation and floods the block graph per batch); **random 64-block batch is worst** at 18,707 ms (p50 28.7 ms/batch, 613 batches). The 19:31 rerun this round had high concurrency, so whole-batch/full-row absolute values are high (the 6B initial-build round had whole-plane 510 ms, full-row 5,599 ms); look at the mechanism: **single-cell batches benefit from fast negation, multi-cell batches do not; whole-plane one batch spreads placement scanning + splitting over one call.**
- **Wall teardown (final engine)**: **whole-plane one-batch teardown 68.4 ms** (6 runs total 448 ms) is fastest; **full-row teardown 22.2 ms** (198 batches, p50 0.084 ms/batch) next; **block-by-block teardown 526.6 ms** (p50 7.9 µs/step; old 111, initial build 4,970) and **random-batch teardown 126.5 ms** (613 batches, p50 0.214 ms/batch; old 157, initial build 5,591), after the A+ incremental block fix, are close to or better than old 1.1. `shell128`: whole-plane teardown 11.9 ms, full-row 19.5 ms, random batch 20.1 ms, block-by-block 32.3 ms; `shell64`: whole-plane 2.1 ms, block-by-block 6.6 ms. Small-shape absolute values are in the 0.1–100 ms range; just read relative relationships.
- **Doors**: `shell200` open **0.108 ms** (merging two large groups of 3.8 million cells; old 65.3 ms), close **2.85 ms** (single-cell true split; old 329 ms); `shell128` 0.026 / 0.705 ms (old 9.7 / 78); `shell64` 0.024 / 0.367 (old 3 / 15); `box32` 0.033 / 0.285; `box16` 0.038 / 0.111. Path B reduces “rewrite surviving members cell by cell” to “block graph + block owner repointing + single-page repartition”; **placement scanning/block graph still grow with volume**, but are already far below the old round.
- The **max of block-by-block wall build** (§3) is almost always the true-split time of the “door-closing block/the last block” (`shell200` ordered 253.9 ms); p95/p99 look at the remaining steps. Fast-negation hit/miss counters (`fastNegated` / `fastNegationMisses`) can be found in the counter columns of `round2_new_percentiles.csv` and per step in `round2_new_steps.csv`; the hit rate and remaining long tail are in [ROUND2_BENCH.md](ROUND2_BENCH.en.md) §9.

---

## 5. Repeated high load and long runs (in-engine)

The following are per-call records of **synchronous engine calls** (not Paper ticks/backlog; see §6 for that). After each operation, oracle/verify runs at the cycle boundary; all pass. `fastNegated` / `fastNegationMisses` have values only on the optimised engine; they are empty on the old engine.

| series | n | Total ms | Mean | p50 | p95 | p99 | Max | floodRuns | fastNegated | fastNegationMisses |
|---|---|---|---|---|---|---|---|---|---|---|
| `stress_shell200_wall_build` | 6 | 2,798 | 466.3 | 430.0 | 575.1 | 575.1 | 575.1 | 6 | 0 | 0 |
| `stress_shell200_door_open` | 10 | 0.386 | 0.039 | 0.032 | 0.070 | 0.070 | 0.070 | 0 | 0 | 0 |
| `stress_shell200_door_close` | 10 | 13.69 | 1.37 | 1.35 | 1.71 | 1.71 | 1.71 | 10 | 0 | 10 |
| `stress_shell200_wall_restore` | 6 | 190.1 | 31.69 | 30.16 | 37.11 | 37.11 | 37.11 | 0 | 0 | 0 |
| `stress_shell128_wall_build` | 9 | 781.2 | 86.80 | 86.62 | 99.43 | 99.43 | 99.43 | 9 | 0 | 0 |
| `stress_shell128_door_open` | 30 | 0.755 | 0.025 | 0.014 | 0.120 | 0.148 | 0.148 | 0 | 0 | 0 |
| `stress_shell128_door_close` | 30 | 17.35 | 0.578 | 0.498 | 1.33 | 1.45 | 1.45 | 30 | 0 | 30 |
| `stress_shell128_wall_restore` | 9 | 78.07 | 8.67 | 8.44 | 10.91 | 10.91 | 10.91 | 0 | 0 | 0 |
| `stress_shell64_wall_build` | 11 | 122.6 | 11.14 | 10.22 | 13.65 | 13.65 | 13.65 | 11 | 0 | 0 |
| `stress_shell64_door_open` | 80 | 0.952 | 0.012 | 0.0073 | 0.024 | 0.112 | 0.112 | 0 | 0 | 0 |
| `stress_shell64_door_close` | 80 | 27.31 | 0.341 | 0.270 | 0.713 | 1.77 | 1.77 | 80 | 0 | 80 |
| `stress_shell64_wall_restore` | 11 | 26.32 | 2.39 | 2.84 | 3.19 | 3.19 | 3.19 | 0 | 0 | 0 |
| `stress_box32_wall_build` | 16 | 31.70 | 1.98 | 1.81 | 3.26 | 3.26 | 3.26 | 16 | 0 | 0 |
| `stress_box32_door_open` | 150 | 1.24 | 0.0083 | 0.0063 | 0.027 | 0.044 | 0.044 | 0 | 0 | 0 |
| `stress_box32_door_close` | 150 | 28.04 | 0.187 | 0.163 | 0.311 | 0.618 | 0.636 | 150 | 0 | 150 |
| `stress_box32_wall_restore` | 16 | 8.73 | 0.546 | 0.460 | 1.24 | 1.24 | 1.24 | 0 | 0 | 0 |
| `stress_pipegrid_cut` | 100 | 321.7 | 3.22 | 2.71 | 5.28 | 6.06 | 6.55 | 14,400 | 0 | 0 |
| `stress_pipegrid_restore` | 100 | 76.97 | 0.770 | 0.622 | 1.58 | 2.21 | 2.84 | 0 | 0 | 0 |
| `stress_manifold_cut3_cut` | 40 | 6.04 | 0.151 | 0.116 | 0.223 | 1.16 | 1.16 | 40 | 0 | 0 |
| `stress_manifold_cut3_restore` | 40 | 0.511 | 0.013 | 0.0087 | 0.023 | 0.051 | 0.051 | 0 | 0 | 0 |
| `stress_thinwall_cut` | 30 | 15.33 | 0.511 | 0.406 | 1.03 | 1.12 | 1.12 | 1,920 | 0 | 0 |
| `stress_thinwall_restore` | 30 | 9.47 | 0.316 | 0.259 | 0.607 | 0.947 | 0.947 | 0 | 0 | 0 |
| `stress_thinwall_5room_cut` | 100 | 0.737 | 0.0074 | 0.0062 | 0.017 | 0.023 | 0.027 | 0 | 500 | 0 |
| `stress_thinwall_5room_restore` | 100 | 0.650 | 0.0065 | 0.0047 | 0.014 | 0.033 | 0.041 | 0 | 0 | 0 |
| `longrun_ops/box32` | 1,500 | 7.28 | 0.0049 | 0.0036 | 0.012 | 0.021 | 0.081 | 1 | 1,470 | 1 |
| `longrun_ops/*` | 2,100 | 13.47 | 0.0064 | 0.0043 | 0.014 | 0.025 | 0.413 | 1 | 2,070 | 1 |
| `longrun_ops/shell64` | 600 | 6.19 | 0.010 | 0.0083 | 0.017 | 0.028 | 0.413 | 0 | 600 | 0 |

- **Repeated open/close doors (final engine)**: 200³ 10 times (open p50 **0.032 ms** / close p50 **1.35 ms**); 128³ 30 times (p50 **0.014 / 0.498 ms**), 64³ 80 times (0.0073 / 0.270 ms), 32³ 150 times (0.0063 / 0.163 ms); old round was 34/225, 8.5/53, 1.3/8.6, 0.13/0.98 ms. Oracle checks pass after each, with no slowdown from accumulated state/leaks.
- **Repeated whole walls**: 200³ whole-wall build/restore 6 times each (build p50 **430 ms** / restore **30.2 ms**; old 814 / 64); 128³ 9 times each (see table; old 149 / 17); 64³ 11 times each (old 23 / 3.5); 32³ 16 times each (old 3.6 / 0.68). The n=6 of `wall_build` includes 1 initial + 5 repeats; the layout cycles between the split state and the restored state.
- **Synthetic stress**: `pipegrid` whole-plane cut (144 pipe cross-sections, 144 cells, cutting 144 pipes at once) 100 times, p50 **2.71 ms** (old 31 ms; total 3,273→322 ms), each time `splits=144`, groups 144→288; restore 1.34 ms. `manifold_cut3` single-pipe cross-section ×40, p50 **0.116 ms** (old 26.5; total 1,064→6.04 ms); restore 0.15 ms. `thinwall` plane cut of 64 rooms ×30, p50 **0.406 ms** (old 0.45); 5-room batch ×100, see table. All pass step-by-step verification.
- **Long-run random single cells** (`longrun_ops`): 32³ 1,500 times, 64³ 600 times; each step randomly picks an air cell and places/removes a block (A−1/A+1); every 100 steps `verify()+oracle2`, every 250 steps engine oracle; all pass. 32³ total **7.28 ms** (old 57.7; p50 0.0036, p95 0.012, p99 0.021, max 0.081; `floodRuns=1`, `fastNegated=1,470`, `miss=1`); 64³ total **6.19 ms** (old 44.9; p50 0.0083, p95 0.017, p99 0.028, max 0.413; `floodRuns=0`, `fastNegated=600`). The old engine flooded on almost every A−1 (1,471/1,500 and 600/600); the final engine's fast negation turns single-cell A− into hits, and after the incremental block fix A+1 no longer drags behind either.
- **archive** (mixed pages/complex pages/mixed batch/Room A block by block): see the table below. `archiveStressMap` has A=11,474, 11 groups (Room A 5,607 + Room B 5,832 + 8 single cells + 5³'s 27); after the mixed batch of 12 edits (outer-shell hole, interior block placement, new 1-cell sealed room), A=11,459, groups 11→12, sizes `9×1, 26, 5,598, 5,826`; oracle all pass.

| series | n | Total ms | p50 | p95 | Max |
|---|---|---|---|---|---|
| `archive_multipage_cut/archive_stress` | 3 | 0.391 | 0.147 | 0.151 | 0.151 |
| `archive_multipage_cut/*` | 3 | 0.391 | 0.147 | 0.151 | 0.151 |
| `archive_multipage_restore/archive_stress` | 3 | 0.108 | 0.034 | 0.053 | 0.053 |
| `archive_multipage_restore/*` | 3 | 0.108 | 0.034 | 0.053 | 0.053 |
| `archive_complex_cut/archive_stress` | 3 | 0.036 | 0.015 | 0.016 | 0.016 |
| `archive_complex_cut/*` | 3 | 0.036 | 0.015 | 0.016 | 0.016 |
| `archive_complex_restore/archive_stress` | 3 | 0.036 | 0.013 | 0.020 | 0.020 |
| `archive_complex_restore/*` | 3 | 0.036 | 0.013 | 0.020 | 0.020 |
| `archive_mixed/archive_stress` | 2 | 1.23 | 0.405 | 0.826 | 0.826 |
| `archive_mixed/*` | 2 | 1.23 | 0.405 | 0.826 | 0.826 |

---

## 6. Numbers inside a Paper server are a different matter

Server measurements are not “one call inside the engine”: they include building the whole room in the world, telling the plugin about edits, waiting for the background/worker thread to finish, waiting until it can be queried, and they are also subject to the server tick scheduler. **Do not subtract or divide them against the single-call engine times in §2**.

### 6.1 Final-build Paper high-load stress test (`stress-live/REPORT.md`)

**Final-build Paper high-load stress test** ([`stress-live/REPORT.md`](stress-live/REPORT.md), finalised 2026-12-21 20:08, about 68 KB, 0 placeholders; Paper 1.20.1-196 / JDK 17 / `-Xms1G -Xmx2G`; the self-built SBStress bridge builds the 17 shapes exactly per `Geometry.java`, with per-step oracle + `/starbeam auditdeep`; raw CSVs/logs in `stress-live/{csv,logs,scripts,bridge-src}`; analysis table `analysis-output.txt`).

> **Version provenance**: all bench/steps/kbatch/heavy/flood 180s/pauseflood/repair/clear/long-wall/standalone comparison data come from the **A-build Paper jar `3A958206…D7BA9802`** (395,017 B, 19:31:24; engine `31E58568…D206`, A+-fixed build). **The B build `F910CD9E…C33DEF4`** (395,288 B, 19:55:01; dist already synced) **only changed the Paper diagnostics layer** (`auditsInProgress` snapshot lets `status`/`regions` not wait on the engine lock during audit; `audit|auditdeep` immediate ack + log/reply), **the engine is byte-identical to A and to standalone**, and it was used for the short verification in §4.9.2. The old 19:00 initial jar `BED3C124…` is in `pre-Aplusfix-19-00/`, comparison only.

- **bench-all (17 shapes × 6 cycles + batchK=256 + dumbbell plug; 282 rows, 0 `ok=false`, 17/17 pass)**: baseline (build room + notify + wait) small rooms 15–47 ms, `box32` 107 ms, `shell64` **774 ms**, `shell128` **5,541 ms**, `shell200` **24,370 ms**; clear: `shell64` 708 ms, `shell128` 5,213 ms, `shell200` 19,407 ms; single-cell door open/close wait about **15 ms** (tick alignment under 10 Hz monitoring; 2–3 ms in `step` without monitoring; the coupled lower bound is set by scheduling); batch K=256 wait 15–93 ms (`shell200` open/restore 74.6/92.9 ms).
- **Layer-by-layer `step` (one operation per layer, wait, check; then tear down in reverse order; 17/17 pass, 1,208 layer operations)**: `shell64` build/teardown 437 / 434 ms; `shell128` 3,315 / 3,017 ms; `shell200` **13,577 / 9,035 ms** (the sealing/top-opening layer **11.75 s / 6.98 s**, other layers about 5–6 ms); `dumbbell` 1→2 groups then back to empty.
- **kbatch (open K cells → wait → close K cells → wait; all oracle OK)**: `shell128` K=256/512/1024/2048 open 60.6/31.2/81.7/174.3 ms, close 18.1/40.7/96.0/232.3 ms; `shell200` open 153.7/71.3/147.9/329.5 ms, close 33.9/78.3/179.2/484.1 ms.
- **heavy (90 s synchronous wait for quiescence; oracle after each)**: `shell128` K=512 **602 ops**, open p50 **66.1 ms** / close **52.3 ms** (p95 89.5 / 72.7); `shell200` K=1024 **204 ops** (all 124–722 ms), open p50 **275.2 ms** / close **267.2 ms** (p95 655.5 / 594.9); quiescent at the end, no backlog.
- **flood (shell200, 180 s changing 512 cells every tick, no waiting; 10 Hz status monitoring)**: **3,617 ops / 1,851,904 edits**; `pending` peak **39,203**, `queue` always 0/1024, accepted +25 batches, `coalescedSubmits=24`, `deferredTicks=7,229`, `duplicates=1,069,741`, `slowEpisodes=23`, `maxDeferMs=19,344`; `drain=18,353 ms`; at the end A=1,854,072, 1 group OPEN, **top-face oracle OK**; TPS min **19.7**, tick p50 47 ms, **0 watchdogs**.
- **pauseflood (pause → 45 s changing 256 cells every tick → resume)**: while paused `pending=39,203`, `accepted 2,793 / applied 2,792`, `quiescent=false`, `backlog=true`, `duplicates +192,733` (queries return PENDING, not stale SEALED); resume → `drain=2,499 ms` (coalesced batches 1,362 ms + 468 ms), `pending=0`, accepted==applied==2,794, A=7,163,244 OPEN, oracle OK; repair → SEALED; clear → A=0.
- **repair / clear**: 29,840 holes after flood → repair wait **16.1 s** (`lastApply=16.06 s`, A=7,762,392, SEALED); then clear wait **22.8 s** → A=0; 3,026 holes after pause → 5.6 s, clear 31.7 s (overlaps with async audit, on the high side). **Batch hole repair is still on the expensive side** (about 0.5 ms/column); `selftest` on an empty world 8/8 PASS; `auditdeep` on empty/shell200 SEALED/wall state/after clear all `verify=OK partitionVsBfsOracle=MATCH` (auditdeep of 7.76M A takes 15.1 s asynchronously).
- **Long wall (§4.8)**: `shell64` 62×62 partition wall of 3,844 cells built block by block + torn down block by block: build total **192.3 s**, per-block wait p50 **15.27 ms** / p99 16.43 / **max 61.05 ms (sealing block only)**; teardown total **192.4 s**, p50 15.29 / max 17.79 ms; `group_size` is exact at every block (0 errors), `auditdeep` OK/MATCH, empty after clear. `shell128` 126×126 (15,876 blocks, about 13 min planned) was stopped by choice at **1,154 blocks (57.7 s)** when the B build was installed — **incomplete**; every block is still exact; `shell200` 198×198 was not run. The block-by-block wait of the long wall is tick alignment (1 tick per block ≈ 50 ms period), not engine time.
- **diagnostics/watchdog**: A-build 10 Hz `/starbeam status` during the shell200 baseline/180 s flood, **2,552 calls**: p50 **1.0 ms**, p95 14.8, p99 21.1 ms (only 4 calls >50 ms, max 1.1 s); **28 cases with 0 watchdog dumps, 0 Can't keep up, 0 OOM/exceptions throughout**. A-build residual: while async `auditdeep` holds the engine lock, `status` may still wait 2.8/11.9 s (triggered 1 early-warning). **B-build verification** (§4.9.2): `auditdeep` acks immediately in **4.5 ms**, after 13.94 s the console prints `auditDeep: verify=OK partitionVsBfsOracle=MATCH`; during that time 280 `status` polls had p50 1.3 / p95 2.2 / **max 5.9 ms** (0 >30 ms), **0 watchdogs**; the 5-shape bench subset had 0 failures, step shell64/dumbbell and selftest 8/8 all passed.
- **standalone vs coupled (§5, using the final standalone CSV)**: same engine, same geometry; standalone `build_batch` `shell64` 1,268 ms / `shell128` 3,550 ms / `shell200` **13,483 ms**, Paper baseline wait 774 / 5,541 / 24,370 ms (Paper about 1.2–1.8×, including world edit 0.3–0.9 s, notify/diff, tick boundary, monitoring); single-cell toggle Paper about 15 ms (tick alignment) vs standalone 1.0–2.4 ms; R512 standalone only (open-world 1.22 s baseline / solid-rock 38.2 s comparison); **new shapes (grape/ring/sphere) were not run on real Paper this round** (no shared definition file / time budget; see REPORT §5, §7.13).
- **Limitations**: shared-machine noise ±20%; flood coalesced batches 0.2–19.3 s (correct but heavy); batch shadow repair is still on the order of seconds; `auditdeep` takes 15 s and pauses the worker; the A-build residual of `status` during audit has been fixed in B; the detailed 14 items are in REPORT §7.

### 6.2 Round 1 live smoke (historical, 13:06 build + 13:40 fixed build)

Detailed records are in [live-smoke/REPORT.md](live-smoke/REPORT.md) and `live-smoke/comparison-analysis.md`.

| House | 1.1 server complete check (build + notify + wait) | 1.0 server complete check | 1.1 single-cell break/repair wait (median) | Notes |
|---|---:|---:|---:|---|
| `box5` | 14.69 ms | 84.15 ms | 14.93 ms (20 runs) | Small houses mostly wait for one game tick |
| `box10` | 78.28 ms (earlier 1.1); final fixed build 30.09 ms | 31.34 ms | 14.81 ms (20 runs) | Small houses are noisy |
| `box16` | 62.08 ms | 63.16 ms | 15.27 ms (20 runs) | About 15 ms is one game tick of waiting |
| `net4` | 62.85 ms | 61.83 ms | 15.26 ms (10 runs) | Same as above |
| `shell64` | 689.23 ms | 848.41 ms | 15.25 ms (6 runs) | 1.1 is about 19% faster |
| `shell128` | 5,002.27 ms | 9,089.09 ms | 15.44 ms (4 runs) | 1.1 is about 45% faster |
| `shell200` | **23,587.41 ms** (earlier 1.1 succeeded; 2 GB heap) | 258.96 ms (timed out without a result; not comparable) | 38.39 ms (2 runs) | 1.0 with the same config timed out; 1.1 obtained a sealed result, air 7,762,392; about 66 seconds including cleaning up the whole room |

- The 1.1 data of Round 1 live smoke mainly comes from the 13:06 build; the final fixed build only retested selftest 8/8 and `box10`, and **did not rerun shell200**. Round 2 `stress-live` reran with the final jar, see §6.1.
- The “single-cell break/repair” in the server is the centre cell of the top face, with a different orientation/placement from the face-centre shadow column in §2.1, so it cannot be compared directly with the engine's 1.5 ms.

### 6.3 Headless standalone vs running inside Paper

**In one sentence**: the engine, archive and bridge state machine can all run without Paper; standalone is the same algorithm + a host with a pure-Java virtual world/clock, not a different algorithm implementation.

**Shared / extracted vs host glue (the new `starbeam-bridge` module):**

| Layer | Ownership | Notes |
|---|---|---|
| `starbeam-core` / `starbeam-engine` | Shared (pure Java) | StarMap, A index, group engine, archive; Paper and standalone are **the same code** |
| `starbeam-bridge` (new, pure Java) | Extracted, then shared | `SyncCoalescer` extracted from the Paper plugin (pending-position ledger, retry/coalesce counters), `FlushPolicy` (immediate/deferred flush, 1→2→5→10 tick backoff), `WorldKey` (coordinate packing). Paper and standalone share the same implementation (20 tests) |
| `starbeam-paper` | Host glue | Bukkit event listening, `Material→BARRIER` policy, BentoBox/CoreProtect hooks, commands/hints/i18n, visualisation, permissions, tick scheduling; `FlushPolicy`/`SyncCoalescer`/`WorldKey` changed to import from bridge |
| `starbeam-standalone` (new, pure Java) | Host glue (independent implementation) | `VirtualWorld` (dense BARRIER/PASSABLE grid, 16–1024/axis), `StandaloneRegion`/`StandaloneService` (same quiescence/direct-edit/archive semantics as Paper), `HeadlessBridge` (replicates next-tick/deferred-retry/flush per tick), `StandaloneShell`, `Smoke`, `Bench`, `GeometryCatalog` |
| Not ported (Paper-only) | — | Real world/chunks, event listening, mod/other-plugin hooks, commands/messages/i18n, visualisation, permissions, `PlacementPerfTracker`, `.sbm` warm-load policy checks |

**Why it is worth doing (cross-version / modular portability):**

- Algorithm verification no longer needs a server: the 17 shapes, grape/ring/sphere/R512, per-block/stress/archive can all be rerun in pure Java; the Paper side only verifies host glue (real world, scheduling, events, ticks).
- When switching MC versions or hosts (Fabric/NeoForge/other plugin platforms), the engine + bridge + archive can be reused as-is; only the host adapter layer (events, world reads, scheduling) has to be rewritten.
- `starbeam-bridge` is a real shared contract: if the coalescing ledger or backoff policy changes, Paper's and standalone's `flushBody` must change together (stated in the maintenance manual).
- The version **is still 1.1**: this is a Round 2 implementation update of 1.1 (Path B two-level ownership + fast negation + standalone), not 2.0, and it does not break public API semantics.

**Standalone vs Paper comparison (`stress-live/comparison-paper-vs-standalone.csv`, regenerated with the final standalone CSV and the A-build long-matrix Paper data; B only changed Paper diagnostics, engine is the same):**

| Shape | Paper baseline total ms | Paper baseline wait ms | Standalone build-batch total/engine ms | Standalone toggle p50 / p95 | Paper open/close door p50 | Paper batch open/repair wait ms |
|---|---|---|---|---|---|---|
| `box5` | 15.21 | 10.04 | 2.68 / 1.98 | 1.48 / 2.54 | 2.69 / 3.20 | 4.82 / 2.95 |
| `box8` | 14.60 | 9.17 | 2.44 / 1.89 | 1.27 / 2.49 | 3.06 / 2.23 | 2.39 / 4.19 |
| `box10` | 13.45 | 7.29 | 2.78 / 1.33 | 1.49 / 2.04 | 3.08 / 2.40 | 5.68 / 5.09 |
| `box12` | 12.91 | 5.51 | 3.94 / 2.80 | 1.51 / 2.02 | 2.86 / 2.60 | 3.45 / 4.47 |
| `box16` | 14.23 | 11.54 | 5.62 / 4.81 | 1.00 / 2.56 | 2.33 / 2.66 | 5.24 / 4.54 |
| `box18` | 25.43 | 15.68 | 7.06 / 5.43 | 1.08 / 2.51 | 3.25 / 3.13 | 7.65 / 5.42 |
| `box32` | 66.45 | 50.62 | 41.49 / 31.49 | 1.99 / 3.05 | 2.97 / 2.60 | 17.36 / 7.36 |
| `hall_x` | 11.00 | 7.89 | 3.27 / 2.76 | 1.02 / 1.99 | 2.39 / 2.42 | 2.53 / 5.39 |
| `hall_y` | 8.68 | 5.36 | 4.47 / 4.07 | 1.15 / 2.50 | 2.29 / 3.58 | 2.47 / 2.79 |
| `hall_z` | 10.70 | 6.89 | 4.28 / 3.66 | 1.02 / 2.06 | 2.86 / 2.43 | 4.65 / 2.39 |
| `sphere9` | 7.46 | 5.88 | 6.22 / 5.91 | 1.41 / 5.54 | 2.21 / 2.37 | 5.17 / 5.49 |
| `utube` | 5.43 | 3.92 | 2.97 / 2.71 | 1.10 / 2.02 | 2.91 / 2.75 | 2.92 / 2.37 |
| `net4` | 5.91 | 4.99 | 6.60 / 5.77 | 1.54 / 2.35 | 2.29 / 2.43 | 5.40 / 5.32 |
| `dumbbell` | 6.87 | 4.88 | 2.09 / 1.83 | 1.02 / 2.10 | 2.74 / 3.20 | 5.58 / 2.34 |
| `shell64` | 473.2 | 434.7 | 317.2 / 296.2 | 2.01 / 5.52 | 2.28 / 2.32 | 10.21 / 7.76 |
| `shell128` | 5,098 | 4,958 | 3,726 / 3,713 | 1.97 / 5.51 | 2.82 / 2.82 | 19.30 / 16.73 |
| `shell200` | 20,042 | 19,667 | 14,431 / 14,309 | 1.97 / 4.63 | 3.89 / 2.41 | 24.35 / 29.80 |

> Reading: Paper's baseline is the end-to-end wait of “build room + notify + wait for revision to return” (most small shapes are stuck at about 1–2 game ticks, i.e. 5–30 ms); standalone is the wall-clock time of building a batch/driving the event bridge directly in a single process. **The two are not the same program**; they are only suitable for checking the magnitude and “how much is pure engine vs host + scheduling under the same semantics”. Standalone `build_batch` is a direct one-shot batch, `toggle_baseline` is “event + next-tick flush + drain”, closest to Paper's break/repair wait. Full standalone results (17 shapes `geometries`, `bench`, startup/query/archive/bridge throughput) and rerun commands are in [starbeam-standalone/README.md](../../../starbeam-standalone/README.md) and its `results/`.

**How to run standalone (no Paper needed):**

```powershell
cd starbeam-project\starbeam
mvn -o -q -pl starbeam-standalone -am package
java -jar starbeam-standalone\target\Starbeam-1.1-standalone.jar smoke
java -jar starbeam-standalone\target\Starbeam-1.1-standalone.jar bench      --out bench.csv
java -jar starbeam-standalone\target\Starbeam-1.1-standalone.jar geometries --out geometries.csv
java -jar starbeam-standalone\target\Starbeam-1.1-standalone.jar serve --grid 64 --regions 2,1,2
java -jar starbeam-standalone\target\Starbeam-1.1-standalone.jar run starbeam-standalone\examples\scenario.txt
```

- Direct commands: `room`/`set`/`break`/`place`/`batch`/`stepbuild`/`stepdestroy`/`tick`/`drain`/`query`/`groups`/`verify`/`pause`/`resume`/`save`/`load`/`stress` etc.; full semantics (quiescence, pause, deferred retry, load/archive) in [starbeam-standalone/README.md](../../../starbeam-standalone/README.md).
- Standalone `geometries` covers the 17 standard shapes (`build_step` / `destroy_batch` / `build_batch` / `verify` / `query` / `toggle_baseline` / `toggle_coalesced` / `archive_save` / `archive_load`); `bench` starts a 64³ small room and a 256³ large room, measuring direct batch, per-block, bridge, query and archive. Results: `starbeam/starbeam-standalone/results/standalone-bench.csv`, `standalone-geometries.csv`.

---

## 7. Mod comparison: cap raised to just enough for the house (all 17 shapes × 4 mods)

### 7.1 How the cap is set

Mods usually have a “maximum number of blocks to check” cap. For fairness it is raised to **just enough to cover this house**: `cap = max(default cap, N + 4096)`, where `N` = number of interior cells in the room (`dumbbell` includes the 9-cell plug, i.e. 1,793). Defaults: GC5 1024, Northstar 4096, AdAstra 6000, beyond-oxygen 2048. Northstar still processes only 128 cells at a time, at most 4096 checks per game tick, 20 ticks cooldown (only `maximumSealed` is raised).

Data comes from the 2026-12-21 [`kernel-mincap-all/REPORT.md`](../kernel-mincap-all/REPORT.md) (`mincap_all.csv`, `mincap_all_runs.csv`, `tables/`, `raw/`); small shapes are the median of W=2, R=5, shells are W=1, R=1 after JIT warmup; run on a shared machine, so absolute seconds for `shell200` are affected by other JVMs on the same machine (±2× variation). **These are independent mod-port data, not Starbeam 1.1 engine numbers; do not mix conventions.**

### 7.2 Initial complete check: all 17 shapes × 4 mods

`main_total_ms` (median); Northstar is “pure compute ms / game ticks”.

| Shape | Cap GC5 / Northstar / AdAstra / beyond | GC5 ms | Northstar ms / game ticks | AdAstra ms | beyond ms |
|---|---|---|---|---|---|
| `box5` | 4221 / 4221 / 6000 / 4221 | 0.41 | 0.58 / 2 | 0.32 | 0.46 |
| `box8` | 4608 / 4608 / 6000 / 4608 | 0.83 | 0.99 / 5 | 1.24 | 1.10 |
| `box10` | 5096 / 5096 / 6000 / 5096 | 1.43 | 2.18 / 9 | 0.71 | 1.74 |
| `box12` | 5824 / 5824 / 6000 / 5824 | 1.08 | 1.42 / 15 | 0.81 | 0.75 |
| `box16` | 8192 / 8192 / 8192 / 8192 | 1.71 | 3.22 / 33 | 1.92 | 1.69 |
| `box18` | 9928 / 9928 / 9928 / 9928 | 1.57 | 2.60 / 47 | 1.89 | 1.52 |
| `box32` | 36864 / 36864 / 36864 / 36864 | 9.35 | 14.05 / 257 | 7.56 | 5.97 |
| `shell64` | 242424 / 242424 / 242424 / 242424 | 89.51 | 183.82 / 1863 | 158.13 | 65.80 |
| `shell128` | 2004472 / 2004472 / 2004472 / 2004472 | 3,867.56 | 1,210.08 / 15629 | 4,968.97 | 3,232.21 |
| `shell200` | 7766488 / 7766488 / 7766488 / 7766488 | 43,316.63 | 4,511.01 / 60645 | 22,177.46 | 39,027.16 |
| `hall_x` | 7183 / 7183 / 7183 / 7183 | 0.73 | 1.14 / 26 | 0.63 | 0.99 |
| `hall_y` | 7183 / 7183 / 7183 / 7183 | 0.78 | 1.23 / 26 | 0.70 | 1.15 |
| `hall_z` | 7183 / 7183 / 7183 / 7183 | 0.54 | 1.45 / 26 | 0.39 | 0.69 |
| `sphere9` | 7167 / 7167 / 7167 / 7167 | 0.71 | 1.22 / 25 | 0.64 | 0.71 |
| `utube` | 4771 / 4771 / 6000 / 4771 | 0.13 | 0.27 / 7 | 0.17 | 0.17 |
| `net4` | 6904 / 6904 / 6904 / 6904 | 0.64 | 0.98 / 23 | 0.61 | 0.69 |
| `dumbbell` | 5889 / 5889 / 6000 / 5889 | 0.26 | 0.39 / 8 | 0.21 | 0.23 |

**How to read this:**

- 17/17 baselines complete within the minimal cap (`converged=1`); GC5/Northstar/beyond all report `sealed=1`; **AdAstra has no sealed boolean**, only `completed=1` (the queue finishes naturally and does not hit the cap).
- Northstar's “game ticks” are the real time cost: `box16` 33 ticks (about 1.65 s), `shell64` 1,863 ticks (about 93 s), `shell128` 15,629 ticks (about 13 minutes), `shell200` 60,645 ticks (about 50.5 minutes). The compute milliseconds are only the pure-compute sum of its 128 cells/tick.
- **`dumbbell` must be cited with a caveat**: all four mods scan from a single source, reaching initially only the source side's **892 cells** (GC5 blocks=892, Northstar visited=892, AdAStra filled=892, beyond newBlocks=891; beyond excludes the vent); the geometry itself has 1,784 cells and 2 groups (892+892), and the second room is never scanned in the baseline. This is not the cap being too small (5,889/6,000 is enough), it is single-sealer/source semantics.
- For the overlap comparison with last round's 6-shape table, see REPORT §2.1; this round's table is the same round, same W/R, same host state, **compare horizontally within this table only**; do not infer trends from cross-round differences below 5 ms.
- Comparison with Starbeam 1.1: for the same shapes, the Starbeam engine baseline is 0.16 ms for `box10` and about 1 s for `shell200` (§2.2), while mods scan the whole room in 1.4 ms / 43 s; the two are not the same program (Starbeam excludes map filling, mods include their own queue/preallocation), so only compare magnitudes. **Do not directly divide “mod first-scan ms” by “Starbeam single-edit ms”.**

### 7.3 Scenarios where the player makes edits: mods now have data

The edit scenarios the mod harness can express (full round-2 measurement): **top-face single-cell `toggle_1`** (break/repair 1 cell per tick, 100 ticks for small shapes / 20 ticks for shells), **`batch_wall K=64/256`** (the nearest K top-skin cells, break one batch/repair one batch, 3 cycles = 6 ticks), **`batch_same_class K=64`** (change 64 cells of the same class, bitmap unchanged), **`idle_1s`** (20 ticks with no edits), **`rate_sweep r=1/4`** (break/repair r nearest top-skin cells per tick for 20 ticks), **`dumbbell_plug`** (pull/insert the 9-cell plug together, 20 cycles).

> Every number is `main_total_ms / total_ms` (median; `main` = edit/leak phase, `total` = main + settle convergence phase). **GC5 (every 20 ticks) and AdAstra (every 100 ticks) do not respond to edits tick by tick**: for the 20-tick `toggle_1`, the main window contains only one scan (break/leak state), while the repair/seal scan falls in settle; only the large shapes' `total_ms` shows the full “break→repair” cycle. Northstar is a 128-cell/tick incremental round, so `main` is small but `total` is 60k–121k ticks; beyond rebakes on the next tick after every edit, so 100-tick `toggle_1` is 100 bakes.

**Top-face single-cell break/repair `toggle_1` (main / total, ms):**

| Shape | Edit count | Actual K | GC5 main / total | Northstar main / total | AdAstra main / total | beyond main / total |
|---|---|---|---|---|---|---|
| `box5` | 100 | — | 3.87 / 3.92 | 2.99 / 3.13 | 1.95 / 2.09 | 16.42 / 16.43 |
| `box8` | 100 | — | 2.37 / 2.42 | 0.62 / 0.83 | 0.96 / 1.08 | 13.51 / 13.55 |
| `box10` | 100 | — | 1.99 / 2.10 | 0.99 / 1.10 | 0.81 / 0.95 | 18.68 / 18.76 |
| `box12` | 100 | — | 4.23 / 4.48 | 0.68 / 0.98 | 0.66 / 0.82 | 21.97 / 22.10 |
| `box16` | 100 | — | 5.58 / 6.03 | 1.40 / 2.07 | 0.82 / 1.29 | 33.98 / 34.33 |
| `box18` | 100 | — | 3.64 / 3.99 | 1.50 / 2.97 | 0.92 / 1.71 | 42.89 / 43.20 |
| `box32` | 20 | — | 2.71 / 4.85 | 0.29 / 10.64 | 4.18 / 8.00 | 43.87 / 45.81 |
| `shell64` | 20 | — | 91.27 / 186.46 | 0.38 / 119.55 | 66.80 / 134.42 | 1,867.80 / 1,929.86 |
| `shell128` | 20 | — | 4,204.95 / 8,001.23 | 0.84 / 1,521.89 | 3,176.63 / 8,299.57 | 71,346.53 / 75,063.38 |
| `shell200` | 20 | — | 50,149.94 / 90,548.71 | 0.91 / 7,639.72 | 25,157.17 / 45,390.65 | — |
| `hall_x` | 100 | — | 2.34 / 2.55 | 1.00 / 1.20 | 0.69 / 0.91 | 29.72 / 29.93 |
| `hall_y` | 100 | — | 2.80 / 3.07 | 0.88 / 1.10 | 0.63 / 1.05 | 38.22 / 38.48 |
| `hall_z` | 100 | — | 2.19 / 2.38 | 1.19 / 1.43 | 0.63 / 0.86 | 37.24 / 37.68 |
| `sphere9` | 100 | — | 2.22 / 2.43 | 0.90 / 1.58 | 0.64 / 0.90 | 31.80 / 32.04 |
| `utube` | 100 | — | 1.47 / 1.53 | 0.69 / 0.89 | 0.59 / 0.65 | 15.21 / 15.26 |
| `net4` | 100 | — | 2.33 / 2.54 | 0.88 / 1.42 | 0.67 / 0.90 | 31.22 / 31.44 |
| `dumbbell` | 100 | — | 1.64 / 1.70 | 0.92 / 1.21 | 0.57 / 0.65 | 18.71 / 18.78 |

**Nearest-256-cell batch break/repair `batch_wall K=256` (main / total, ms):**

| Shape | Edit count | Actual K | GC5 main / total | Northstar main / total | AdAstra main / total | beyond main / total |
|---|---|---|---|---|---|---|
| `box5` | 150 | 25/25 | 0.90 / 0.93 | 0.05 / 0.13 | 1.10 / 1.14 | 0.70 / 0.72 |
| `box8` | 384 | 64/64 | 0.30 / 0.36 | 0.08 / 0.81 | 0.88 / 0.97 | 1.01 / 1.08 |
| `box10` | 600 | 100/100 | 0.51 / 0.64 | 0.05 / 0.63 | 0.77 / 0.90 | 0.92 / 1.01 |
| `box12` | 864 | 144/144 | 0.54 / 0.87 | 0.04 / 0.80 | 0.59 / 0.74 | 1.15 / 1.29 |
| `box16` | 1536 | 256/256 | 0.50 / 0.76 | 0.05 / 1.21 | 0.73 / 1.07 | 1.62 / 1.83 |
| `box18` | 1536 | 256/324 | 0.53 / 0.85 | 0.04 / 1.72 | 1.15 / 1.70 | 2.12 / 2.72 |
| `box32` | 1536 | 256/1024 | 2.64 / 5.04 | 0.05 / 8.18 | 4.37 / 9.18 | 8.71 / 10.44 |
| `shell64` | 1536 | 256/3844 | 109.85 / 192.06 | 0.18 / 103.53 | 72.34 / 141.01 | 371.30 / 451.76 |
| `shell128` | 1536 | 256/15876 | 4,027.84 / 8,422.31 | 0.22 / 1,198.17 | 2,915.68 / 8,000.54 | 21,437.84 / 28,388.96 |
| `shell200` | 1536 | 256/39204 | 60,815.21 / 114,152.07 | 0.51 / 11,111.84 | 28,769.53 / 46,719.95 | 186,857.28 / 219,654.99 |
| `hall_x` | 1536 | 256/441 | 0.40 / 0.62 | 0.04 / 1.02 | 0.59 / 0.87 | 1.63 / 1.83 |
| `hall_y` | 294 | 49/49 | 0.49 / 0.76 | 0.06 / 0.65 | 0.85 / 1.11 | 1.89 / 2.17 |
| `hall_z` | 1536 | 256/441 | 0.42 / 0.61 | 0.05 / 1.11 | 0.59 / 0.85 | 1.44 / 1.64 |
| `sphere9` | 1518 | 253/253 | 0.46 / 0.64 | 0.04 / 0.77 | 0.55 / 0.76 | 2.03 / 2.23 |
| `utube` | 918 | 153/153 | 0.38 / 0.43 | 0.09 / 0.48 | 0.68 / 0.74 | 0.92 / 0.96 |
| `net4` | 1536 | 256/504 | 0.62 / 0.89 | 0.05 / 0.95 | 0.55 / 0.76 | 1.80 / 2.02 |
| `dumbbell` | 1536 | 256/275 | 0.36 / 0.44 | 0.05 / 0.60 | 0.54 / 0.62 | 0.98 / 1.06 |

**Other scenarios (`idle_1s`, `batch_same_class`, `rate_sweep`, `batch_wall K=64`):**

| Shape | Scenario | Edit count | GC5 main / total | Northstar main / total | AdAstra main / total | beyond main / total |
|---|---|---|---|---|---|---|
| `box10` | `rate_sweep` r=1 | 20 | 4.38 / 7.32 | 3.23 / 8.62 | 3.03 / 6.01 | 22.89 / 24.15 |
| `box10` | `rate_sweep` r=4 | 80 | 2.79 / 5.57 | 1.26 / 4.20 | 2.56 / 4.74 | 14.09 / 14.79 |
| `box10` | `idle_1s` | 0 | 0.14 / 0.14 | 0.24 / 0.24 | 0.10 / 0.10 | 0.00 / 0.00 |
| `box10` | `batch_same_class` K=64 | 64 | 0.10 / 0.10 | 0.00 / 0.25 | 0.14 / 0.14 | 0.00 / 0.08 |
| `box16` | `rate_sweep` r=1 | 20 | 2.47 / 4.62 | 1.33 / 9.43 | 1.64 / 3.85 | 29.34 / 30.70 |
| `box16` | `rate_sweep` r=4 | 80 | 3.08 / 7.61 | 1.48 / 8.64 | 2.46 / 4.31 | 16.59 / 17.55 |
| `box16` | `idle_1s` | 0 | 0.28 / 0.28 | 0.27 / 0.69 | 0.36 / 0.36 | 0.00 / 0.00 |
| `box16` | `batch_same_class` K=64 | 64 | 0.25 / 0.25 | 0.00 / 0.95 | 0.36 / 0.36 | 0.00 / 0.22 |
| `net4` | `rate_sweep` r=1 | 20 | 3.04 / 5.96 | 1.17 / 15.46 | 1.33 / 2.90 | 23.11 / 24.78 |
| `net4` | `rate_sweep` r=4 | 80 | 1.85 / 5.52 | 0.92 / 4.99 | 1.59 / 2.98 | 20.50 / 21.35 |
| `net4` | `idle_1s` | 0 | 0.38 / 0.38 | 0.27 / 0.40 | 0.21 / 0.21 | 0.00 / 0.00 |
| `net4` | `batch_same_class` K=64 | 64 | 0.28 / 0.28 | 0.00 / 0.75 | 0.21 / 0.21 | 0.00 / 0.23 |
| `dumbbell` | `rate_sweep` r=1 | 20 | 1.48 / 3.50 | 0.90 / 3.18 | 1.51 / 2.85 | 10.44 / 11.33 |
| `dumbbell` | `rate_sweep` r=4 | 80 | 1.80 / 3.52 | 0.91 / 3.08 | 1.44 / 3.38 | 10.54 / 11.36 |
| `dumbbell` | `idle_1s` | 0 | 0.07 / 0.07 | 0.09 / 0.09 | 0.08 / 0.08 | 0.00 / 0.00 |
| `dumbbell` | `batch_same_class` K=64 | 64 | 0.11 / 0.11 | 0.00 / 0.17 | 0.07 / 0.07 | 0.00 / 0.07 |
| `shell64` | `rate_sweep` r=1 | 20 | 95.13 / 190.43 | 0.39 / 90.61 | 88.44 / 171.97 | 1,699.57 / 1,775.13 |
| `shell64` | `rate_sweep` r=4 | 80 | 94.30 / 194.03 | 0.35 / 94.11 | 69.85 / 143.83 | 2,108.90 / 2,215.44 |
| `shell64` | `idle_1s` | 0 | 80.47 / 80.47 | 0.68 / 59.90 | 69.38 / 69.38 | 0.00 / 0.00 |
| `shell64` | `batch_same_class` K=64 | 64 | 78.65 / 78.65 | 0.02 / 107.73 | 73.95 / 73.95 | 0.00 / 66.69 |

**Dumbbell 9-cell plug pull/insert `dumbbell_plug` (20 cycles = 360 edits; main / total, ms):**

| Shape | Edit count | GC5 main / total | Northstar main / total | AdAstra main / total | beyond main / total |
|---|---|---|---|---|---|
| `dumbbell` | 360 | 0.23 / 0.29 | 0.30 / 0.61 | 0.12 / 0.19 | 3.61 / 3.66 |

**How to read this:**

- **For every mod, a leak is roughly equivalent to one whole-room scan**: with cap ≈ N+4096, opening 1 cell on the top face makes GC5 scan to `blocks=cap+1` (about 43 s for shell200), AdAstra `filled=cap` (about 22–27 s), beyond `newBlocks=cap` (about 39 s), and Northstar go through one leak round (about 60.6k ticks). So for GC5/AdAstra, `toggle_1` is “one leak scan + one seal scan”; **single-cell editing is not a local operation for mods**.
- **beyond is the most expensive for high-frequency top-face edits**: 100-tick `toggle_1` on small shapes is 100 bakes (15–46 ms); shell64 20 ticks about 1.9 s, shell128 about 71 s; shell200's `toggle_1` was not run (about 14 minutes/run, time-boxed) — only `batch_wall K=256` (7 bakes, about 187 s main / 220 s total) covers its behaviour along with shell128.
- **Northstar compute is cheap but game time is slow**: one `shell200` round is about 5.3 s of compute and 60,645 ticks ≈ 50 minutes; the settle of `toggle_1` is two rounds (about 121k ticks). The `rate_sweep` end state is a leak state depending on parity (`sealed=0`, `completed=0`), by design, not a failure.
- **`dumbbell_plug`**: after pulling the plug GC5/AdAstra/Northstar reach 1,793 cells (beyond 1,792 new blocks), and after inserting it they return to 892 (beyond 891); the baseline still scans only the source-side 892. **The second room is never tracked by the single-source mods in the baseline**.
- **Same-class edits**: GC5/AdAstra move only at the next scheduled scan, beyond rebakes due to dirty, Northstar starts a new round; only Starbeam skips before the engine (0 engine calls).
- **`batch_wall K=256` means “the nearest 256 top-skin cells”, not a consecutive 16×16 patch**; for `box5/box8` K is truncated to 25/64 (see the `k_eff` column). The beyond K=256 number on shell200 (187 s) is cold W=0/R=1; do not mix it with warm numbers.

### 7.4 Not yet measured / cannot be measured (honest gaps)

| Action of interest | Mod-side status | Reason / closest proxy |
|---|---|---|
| Place/remove 1 block inside the room | **No harness scenario** | The existing harness edits only top-skin cells and the dumbbell plug; a new workload is needed and cannot be obtained by rerunning the old matrix |
| Build a whole 198×198 partition wall | **No harness scenario** | The harness has no wall/door workload |
| Open/close a 1×1 doorway | **No harness scenario** | Same as above |
| Tear down the whole partition wall | **No harness scenario** | Same as above |
| Consecutive 16×16 outer-shell batch | **No harness scenario** | `batch_wall K=256` is a proxy for “nearest 256 top-skin cells”, not a consecutive patch |
| Face-centre/top-face orientation difference | **Different conventions** | Mod `toggle_1` changes topCenter (top face); Starbeam §2.1's face-centre shadow column is another orientation; box/shell symmetric shapes differ little, `hall_*`/`utube` differ by face |
| beyond `toggle_1` / K=64 / same-class / idle on `shell200`; `rate_sweep` on shells other than shell64; `rate_sweep` missing on 10 shapes | **Not run** | Time box (beyond shell200 toggle about 14 minutes/run); rate_sweep exists for shell64 + 4 small shapes, and shell200 K=256 covers beyond's batch behaviour. Full skip list in REPORT §5.1 / `tables/skips.csv` |
| `shell128` rate_sweep, some GC5/AdAstra scenarios on `shell200` | **Not run** | Same as above, see REPORT §5.1 |
| Extreme pipe/thin-wall/mixed/incremental shapes | **Not applicable** | Not normal single-sealer sealed rooms; no mod comparison |

- **`rate_sweep`** was run only on `box10`, `box16`, `net4`, `dumbbell` and `shell64`, r=1/4; it breaks/repairs every tick and its final state is a leak state depending on parity, so it measures edit-frequency stress, not a sealed state.
- This round did not rerun old mod data for `default` / `relaxed` caps; the historical conclusions of `kernel-raised/key_findings` (a uniform 8-million cap lets leaks flood all the way to the cap, GC5 35.6–71.4 s, etc.) remain only in the old report and **are not mixed with this table**.
- Mod and Starbeam 1.1 timing conventions differ (mods: harness main/settle tick total; Starbeam: single-`applyChanges` engine time); compare only “mechanism/magnitude”, not item-by-item subtraction.

---

## 8. Where the data comes from and what is still missing

### 8.1 File map

| Content | File |
|---|---|
| Complete percentile tables for all actions this round (17 official + synthetic + incremental + archive + stress + per-block) | [`bench-round2/ROUND2_TABLES.md`](bench-round2/ROUND2_TABLES.md) (full old-baseline tables; new-engine comparison appended by `analyze-round2.py`) |
| This round's main report: conventions, geometry, actions, per-block, stress, optimised-engine A/B | [`ROUND2_BENCH.md`](ROUND2_BENCH.en.md) |
| Per-run timings/counters (baseline) | [`round2_steps.csv`](round2_steps.csv.gz) (517,100 rows), [`round2_perf.csv`](round2_perf.csv.gz), [`round2_percentiles.csv`](round2_percentiles.csv) |
| Final engine (`31E58568…`, A+-fixed build) rerun of the same scenarios | `round2_new_{perf,steps,percentiles}.csv` (19:35); initial `6B9F58F5` archived in `round2_new_6b9f58f5_*`; old baseline `round2_*` |
| fast-negation switch comparison | `round2_new_fn_off_{perf,steps,percentiles}.csv` |
| Path A split-strategy A/B (LEGACY/STREAM/PARALLEL/AUTO) | Only on the engine-opt comparison branch; **the final engine has no `SplitStrategy`; not run / not applicable** (`round2_ab_*` not generated) |
| Scenario source, rerun scripts, frozen jar + SHA | [`bench-round2/`](bench-round2/): `Round2Bench.java`, `run-round2.ps1`, `analyze-round2.py`, `lib/FROZEN_SHA256.txt` |
| Grape shapes/square rings/tori/spheres | [`bench-round2/ROUND2_SHAPES.md`](bench-round2/ROUND2_SHAPES.md), `bench-round2/round2_shapes_{perf,steps,percentiles}.csv` (old baseline), `round2_shapes_new_*` (final engine), `round2_shapes_new_6b9f58f5_*` (initial archived) |
| R512 torus (standalone) | [`../../../starbeam-standalone/results/`](../../../starbeam-standalone/results/) (`r512-extreme.md`, `r512-openworld-extreme.*`, `r512-solidrock-extreme.*`, `r512-extreme.csv`; `standalone-bench.csv`, `standalone-geometries.csv`) |
| Round 1 200³ / shell detailed measurements (old placement, historical) | [`PERF.md`](PERF.en.md), [`perf.csv`](perf.csv), [`bench/V11Bench.java`](bench/V11Bench.java) |
| In-page air distribution (17 shapes) | [`PAGE_TOPOLOGY.md`](PAGE_TOPOLOGY.en.md), `page_topology.csv`, `pages.csv` |
| Full mod minimal-cap data | [`../kernel-mincap-all/REPORT.md`](../kernel-mincap-all/REPORT.md), `mincap_all.csv`, `mincap_all_runs.csv`, `tables/MINCAP_TABLES.md` |
| Mod default/uniform 8-million caps (old, not mixed) | [`../kernel-raised/KEY_FINDINGS.md`](../kernel-raised/KEY_FINDINGS.md), [`../kernel/KEY_FINDINGS.md`](../kernel/KEY_FINDINGS.md), [`../summary.md`](../summary.md) |
| Final-build Paper high-load stress test (finalised 20:08) | [`stress-live/REPORT.md`](stress-live/REPORT.md), `stress-live/csv/`, `analysis-output.txt`, `comparison-paper-vs-standalone.csv`, `stress-live/logs/`, `stress-live/scripts/` |
| Paper Round 1 live smoke (historical) | [`live-smoke/REPORT.md`](live-smoke/REPORT.md), `live-smoke/live-results-*.csv`, `live-smoke/comparison-analysis.md` |
| standalone source/notes/results | [`../../../starbeam-standalone/README.md`](../../../starbeam-standalone/README.md), `results/standalone-bench.csv`, `results/standalone-geometries.csv` |
| Round 2 algorithm/performance analysis | [`DEGRADATION.md`](DEGRADATION.en.md), [`../../../docs/12-round2-algorithms.md`](../../../docs/12-round2-algorithms.en.md) |

### 8.2 Not yet measured / out of scope this round (do not treat them as covered)

1. **`shell200` block-by-block shell teardown** (235,224 steps) was not run: each step opens a shadow column that would flood a 7.7M group, expected to be unacceptable; `shell200`'s per-block coverage is provided by the 39,204-step partition wall.
2. **`shell128` block-by-block shell teardown** did not enter CSV (probe about 16.9 s, Probe1); `shell128` block-by-block shell build (95,256 steps) was run.
3. **1×1 thin-pipe array** only has page statistics, no timings (low priority).
4. **The 200³ in the old 1024³/base0 placement** was not rerun; this round's official placement is 208³/base2. The old `perf.csv` is still there, but cannot be subtracted directly from this round's data.
5. **Consecutive 16×16 outer-shell batch**: `Round2Bench`'s `batch_wall` is the nearest 256 top-skin cells; the mod-side `batch_wall K=256` is also the nearest 256 cells (and may be truncated). The old `V11Bench` consecutive 16×16 data is only in [PERF.md](PERF.en.md).
6. **Mod interior single-cell, whole wall, doorway**: no harness scenario, **still “not measured”** (§7.4); this is not “the mod is slow/fast”.
7. **Engine time of the `dumbbell` plug**: this round's `Round2Bench` did not schedule `dumbbell_plug`; the old V11Bench 0.033/0.118 ms is order-of-magnitude only; the final Paper build and the mods measured it.
8. **beyond `toggle_1` on `shell200`, `rate_sweep`/same-class/idle on some shells**: skipped by the time box, see §7.4 and mincap REPORT §5.1.
9. **New shapes and R512**: grape shapes/square rings/tori/spheres are complete (final engine; not run on real Paper, REPORT §5/§7.13); R512 is standalone only (open-world main result + solid-rock comparison, not archived). The `shell128` 126×126 long wall ran to 1,154/15,876 blocks and was stopped by choice (incomplete); the `shell200` 198×198 long wall was not run.
10. **Memory/GC footprint, multithread contention, archive v2 file I/O**: not specifically measured this round; `archive` is the in-memory `archiveStressMap` regression, not an SBM v2 file. The 200³-under-2 GB experience comes from Round 1 live and the final stress-live, not a per-block memory profile.

**Note on numbers:** this document contains no newly invented test results. Places marked “not run / no harness scenario / incomplete” are gaps; volumes calculated from geometry in the tables (wall area, additions/subtractions of air cell counts) are arithmetic results, not timings.
