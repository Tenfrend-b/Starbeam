[简体中文](README.md) | **English**

# Starbeam

[![License: GPL v3](https://img.shields.io/badge/License-GPLv3-blue.svg)](LICENSE)
[![Paper](https://img.shields.io/badge/Paper-1.20.1-2b6cb0.svg)](https://papermc.io/)
[![Java](https://img.shields.io/badge/Java-17-orange.svg)](https://adoptium.net/)
[![Version](https://img.shields.io/badge/version-1.1-2f855a.svg)](CHANGELOG.md)

---

## A note from the author

> I still remember 2020, when the Minecraft server I played most was one called “Diamond Planet”. Diamond Planet combined RPG, Diamond Continent, SkyBlock, Refining and many other game modes; it was tremendous fun, though it has since shut down. One of its sub-modes was called “Space Station” — in essence a skyblock world themed around outer space. Every room on the Space Station had to be sealed, or you would take vacuum damage. That was the first time, as a kid, I learned what “airtightness” meant.
>
> The Space Station had a regret I still cannot forget: an airtight chamber could not exceed 100 blocks in volume. 100 blocks — that is practically a tiny hovel! Of course I understand that, back in the days before AI, it was extremely difficult to step outside the mindset of the flood-fill algorithm to compute whether a building was airtight; too large a volume limit would severely degrade server performance, and I understand the server owners' trade-off. But I was not willing to accept it. From then on I kept thinking about the concept of airtightness, consciously or unconsciously — how to implement a high-performance airtightness algorithm, how to support airtightness determination for containers of hundreds, thousands, or even millions of blocks.
>
> Thanks to AI, the intuitions I had accumulated over five years have become a feasible high-performance algorithm. Thanks to DeepSeek 4.1 flash 1214 for letting me witness, in my lifetime, the crystallization of my own intelligence take shape before my eyes. Thanks to the Qwen open platform for the 300 RMB free credit it offers to university students. I stand on the shoulders of giants; it is the tide of the times that gave me the chance to realize my dream.
>
> You can read [How Starbeam achieves high performance](docs/starbeam-performance-origins.md) to get an initial understanding of how this high-performance algorithm works. The concepts of “star-sealed air” and “groups” in this design were originally proposed by me. In fact, the first implementation based on my original idea did not show such outstanding performance, but AI, with astonishing intuition and speed, dug deep into the potential of the algorithm prototype and optimized its performance to an unparalleled extent. Here I thank DeepSeek once again: without DeepSeek, there would be no such accessible intelligence, and there would be no Starbeam.
>
> **1.1 note**: Starbeam 1.0 used an air tree with piston-arm directions. Following the user's 1.1 direction, the tree has been removed completely and replaced by local-component graphs and floods over 16³ small groups (pages) — see [docs/10](docs/10-v1.1-architecture.md) and [ADR-010](docs/adr/ADR-010-tree-free-flood-v1.1.md). [How Starbeam achieves high performance](docs/starbeam-performance-origins.md) is a historical 1.0-era explanation.
>
> I will always be a loyal Minecraft player. Server owners are welcome to use this airtightness engine to power advanced space gameplay. If you are preparing to set up a server with this kind of gameplay, please do let me know — I will certainly become your server's most loyal player!

---

Starbeam is a real-time airtightness engine for Paper 1.20.1. It maintains a **resident StarMap and dynamic air-group index** for whole world-coordinate regions with incremental per-block updates, answers **whether the air at any coordinate is fully sealed**, and gives other plugins query, region, takeover-classification, visualization, audit and performance-tracking capabilities.

It addresses a different question from “how much oxygen can one generator fill around itself”: **which sealed group does each air cell belong to, and is that group airtight right now?** Buildings can be placed block by block, opened, blasted, demolished or redecorated; Starbeam continuously maintains that index and returns answers with explicit freshness semantics.

### What's new in 1.1 (2026-12-21)

- **Tree-free**: `A_tree`, `armDir` (piston-arm directions), root/anchor, parent/child trees, subtree cuts, reroot, root rebuild and `B∩A` merges are gone. Groups are still 6-connected components of A, but **there is no root**. False splits and their repair cost disappear with the tree.
- **Small groups (16³ pages) and a component graph**: local A components inside a page are the graph nodes. Page states: `UNBUILT` / `SINGLE` (one local cavity, **including partial/edge pages**) / `MULTI` (2..8 components) / `COMPLEX` (≥9 components, degraded to per-cell traversal in that page). Cross-page adjacency is derived on the fly from the two pages' labels during a flood; no edge table is persisted.
- **Advanced flood**: A− removals first detach cells via O(1) member-index swap-remove; for each old group that lost cells, a **group-internal multi-source flood** starts from the surviving A neighbours of removed cells (one union-find class per seed), bulk-fills clean components from their stored cell lists, and **stops early once all seed classes are united** (still one group). Otherwise it exhausts and buckets the visited cells into the exact resulting components, relabelling the surviving cells of that old group. Complex pages become per-cell leaf nodes; tiny groups (`A<512`; `TINY_GROUP_CELLS` default 512, overridable with `-Dstarbeam.engine.tinyGroupCells`) use a group-internal cell-level BFS. **After skipping topology you must never fall back to a page-level node graph.**
- **A+ fast path**: new A components are unioned with 6-adjacent old groups; pure-opening (passable) large batches use the `purePassableBatch` fast path (O(1) line min/max escape checks instead of building a 7.7M candidate set); **a mixed batch runs two phases inside one synchronous `apply`** (all A− first, then all A+). A+ only invalidates dirty pages — it does not rebuild page topology and runs no flood.
- **B decoupled**: `apply` never scans B. `isOpen` is **lazy but always exact**, from a per-cell contribution `c(p)` and per-group `openValid/openFlag` caches; `BatchResult.bDirtyGroups` reports groups whose verdict cache was invalidated or created; the full B boundary is materialised only on demand (`boundaryOf(g)`, archives, audits).
- **Deferred coalescing**: the plugin's `StarbeamListener` + `SyncCoalescer` keep pending positions while a region is not quiescent, merge new events for the same position, and once the region is quiescent read the final world once and submit a single diff. `runtime.coalesce-window-ms` (default 250) is a soft window/diagnostic bound — positions are never dropped and no stale diff is forced; `FlushPolicy` backs off by at least one tick (1→2→5→10) instead of recursing in the same tick.
- **Group archive v2 (not compatible with 1.0)**: `#STARBEAM-GROUP-ARCHIVE v2` stores A members, page topology (`SINGLE`/`MULTI`+`C`/`COMPLEX`/`SKIPPED`/`DIRTY`), canonical `EDGE` records and an optional B section; no `armDir`/root/anchor/tree. v1 archives are rejected explicitly. The `.sbm` v2 StarMap archive is unchanged.
- **Breaking API changes**: `GroupInfo` no longer exposes root/anchor; the engine's `SealQueryResult.Current` uses `firstCell` instead of `root`/`anchor`; the Paper `SealQueryResult` drops root/anchor coordinates and adds `groupsTouching`.
- **Final implementation points**: `TINY_GROUP_CELLS` default 512 removes the 4k threshold cliff; the A+ pure-opening fast path cuts wall restore from 6.4–6.8 s to 86 ms, and placement `barrierBeyond` O(1) cuts wall split from 1.85–2.42 s to 0.60–0.83 s; variable-domain `BinaryStarMap.offset` out-of-bounds fixed (all 19 sites now use `neighbor` with `map.contains`; new 224×320×224 SelfTest/S1 regression); `SyncCoalescer` pause recursion fixed (`FlushPolicy` + `runTaskLater ≥1 tick`).
- **Evidence**: **135** automated tests pass (clean build `mvn -o -q clean package`; core 9 + reference 12 + engine 93 + paper 21); final 1.1 engine measurements in [PERF.md](../benchmark-suite/results/v1.1/PERF.md) (200³ shadow-column break **2.68 ms** median vs 1.0 136–167 ms; true wall split 0.60–0.83 s; wall restore **86 ms**; 94 checks all verifyOk), live smoke in [REPORT.md](../benchmark-suite/results/v1.1/live-smoke/REPORT.md) (final jar selftest 8/8, pause+notify without watchdog, shell200 succeeded in 2 GB), and the page-topology probe [PAGE_TOPOLOGY.md](../benchmark-suite/results/v1.1/PAGE_TOPOLOGY.md), summarised under [Typical performance data](#typical-performance-data); design/decisions are in [docs/10](docs/10-v1.1-architecture.md), [ADR-010](docs/adr/ADR-010-tree-free-flood-v1.1.md) and [docs/11](docs/11-v1.1-migration-and-plan.md).

---

## Contents

- [A note from the author](#a-note-from-the-author)
- [Design](#design)
- [Where Starbeam fits best: worlds whose StarMap is mostly empty](#where-starbeam-fits-best-worlds-whose-starmap-is-mostly-empty)
- [Features](#features)
- [Quick start](#quick-start)
- [Typical performance data](#typical-performance-data)
- [Comparison with space-mod airtightness and oxygen algorithms](#comparison-with-space-mod-airtightness-and-oxygen-algorithms)
- [Complementary Paper-ecosystem gameplay](#complementary-paper-ecosystem-gameplay)
- [Structural characteristics and difficult cases](#structural-characteristics-and-difficult-cases)
- [Current limitations and gaps](#current-limitations-and-gaps)
- [Repository layout, build and tests](#repository-layout-build-and-tests)
- [License and third-party notices](#license-and-third-party-notices)
- [Feedback and discussion](#feedback-and-discussion)

---

## Design

In skyblock, space-capsule and submarine gameplay, “is this room sealed” is a continuously changing global-connectivity problem. Players edit blocks one at a time, and each edit can change the ownership of a large body of air. A region can contain many disconnected rooms, ducts and interstitial spaces. The server needs an answer at any position and any time, rather than a service volume rescanned every few seconds around one machine.

Starbeam's approach:

1. Every block is `PASSABLE` or `BARRIER`. Classification comes from a policy, or can be owned by an external `BlockStateOracle`.
2. A passable cell that hits a barrier along all six axes (**±X, ±Y, ±Z**) is an **A cell**. Six-neighbour connected components of A form **groups**. A group with no passable boundary cell is **SEALED**; otherwise it is **OPEN**.
3. **Tree-free maintenance in 1.1**: each region is split into **16³ small groups (pages)** aligned with the StarMap/AIndex pages. Six-connected components inside one page (in-page adjacency only) are **local components**. Single-cavity and multi-component pages expose those components as advanced-flood nodes; pages with ≥9 local components (`COMPLEX`) expose no nodes and degrade to per-cell traversal; tiny groups with fewer than 4096 A cells use a group-internal cell-level BFS.
   - **Split (A−)**: detach removed cells with O(1) member-index swap-remove, invalidate dirty page topology on demand, then run a **group-internal multi-source flood** seeded by the surviving A neighbours of the removed cells (one UF class per seed). Clean components are bulk-filled from their stored cell lists. **Early stop as soon as all seed classes are united** (the group did not split); otherwise the exhausted flood buckets visited cells into the exact resulting components and relabels all surviving cells of the old group. **No tree cut, false split, root rebuild or reroot.**
   - **Merge/create (A+)**: connected components of new A cells are unioned with 6-adjacent old groups (small-into-large member moves); only pages containing new cells are marked dirty — topology is not rebuilt eagerly.
   - **Mixed batches**: two phases inside one synchronous `apply` — all A− first, then all A+. The final partition equals the 6-connected components of the final A (checked against a cell-level BFS oracle).
4. Each region has one single-writer worker and a bounded queue. Bukkit events, CoreProtect and external `notifyBlockChanged(s)` calls all use the same path: read the real world → compare with the StarMap → submit only classification changes. Queries are guarded by revision/epoch freshness; `PENDING` is never treated as `SEALED`. 1.1 adds plugin-level coalescing: while a region is not quiescent (`RUNNING` and accepted==applied), pending positions are kept and merged per coordinate; once quiescent, the final world is read once and a single diff is submitted.
5. **B decoupled**: split and merge paths never read B and never build a boundary. The verdict is computed lazily and exactly from a per-A-cell contribution `c(p)` (open vacuum outside the domain, or a non-A PASSABLE neighbour) plus a per-group `openValid/openFlag` cache; `apply` only invalidates affected caches and returns `bDirtyGroups`. The full B is materialised only for `boundaryOf(g)`, archives and audits.
6. A region is a **world-coordinate box** with independent X/Y/Z extents (16–1024, 16-block page granularity). With `regions.mode: islands`, every surviving BentoBox/BSkyBlock island gets its own StarMap; groups, workers and archives are isolated.

## Where Starbeam fits best: worlds whose StarMap is mostly empty

From the StarMap's point of view, Starbeam's ideal environment is a **world where the vast majority of cells in a region are `PASSABLE` and barriers and A cells are sparse**. A world that is empty in the real world (for example a skyblock-like world, or a base or space capsule built in open air) is the most direct form, but not the only one. A world with stable terrain (for example the Moon) where the dominant surface blocks are configured or declared `PASSABLE` (through `barrier-list`, `passable-list` or `BlockStateOracle`) maps its surface and its air to passable cells in the same StarMap; the map as a whole is still in a “mostly empty” state. Sparse-page/page-level handling, candidate-ray pruning, **16³-page local components, component-graph floods and local merging** are specifically optimized for this mostly-empty-StarMap case. So even when the world has stable terrain, as long as the StarMap is dominated by passable cells and barriers are sparse, performance can approach that of a skyblock scene.

What matters is the **distribution of the StarMap itself**, not whether the real world looks like skyblock: as long as most blocks are `PASSABLE` and barriers are few, it makes no difference to those algorithm assumptions whether the real-world surface is an empty void, water, or lunar regolith classified as passable. The 1.1 geometry probe (17 official benchmark shapes, baseline) shows **99.968% of non-empty pages are single-cavity** (99.994% of A cells), and 45.7% of non-empty pages are **partial/edge pages** holding 30.73% of all A cells; for the 200³ shell, 7,762,392 A cells compress into 2,197 local-component nodes / 6,084 cross-page edges. See [PAGE_TOPOLOGY.md](../benchmark-suite/results/v1.1/PAGE_TOPOLOGY.md) (sibling `benchmark-suite/` workspace, outside this repository).

Conversely, if most blocks of the planetary surface are classified as `BARRIER`, or large parts of the StarMap are dense barriers and mixed pages, the same determination logic still works — it only depends on the `PASSABLE`/`BARRIER` binary map and the star-closure definition; terrain can be classified by policy or by a `BlockStateOracle` — but performance behaviour changes, and several optimizations tuned for sparse/mostly-empty scenes are expected to degrade in theory:

- The initial map is no longer close to empty. Baseline scans must process large pre-existing terrain, mixed pages and barrier extrema; cold start, `.sbm` size, memory and chunk-loading cost rise.
- Terrain may form many pre-existing barriers/passable structures, caves, depressions and overhangs; A cells, groups and candidate rays are no longer produced only by player builds; group counts and merge/split/cache-invalidation patterns may differ from skyblock.
- Candidate-ray pruning, page-level fast paths, dense/sparse page thresholds and “small edit” assumptions may degrade under dense-barrier terrain; pages with 9+ local components become `COMPLEX` and degrade to per-cell traversal, so local-component compression no longer helps. The cost per edit depends more on the pre-existing star-closure and connectivity structure.
- The magnitude and thresholds must be measured separately on dense-barrier terrain. Current project data comes from skyblock-like worlds and geometry benchmarks; there is no dense-barrier terrain benchmark yet.

Before using Starbeam on dense-barrier terrain, measure the actual cost with `/starbeam perf`, `/starbeam glass` (or an equivalent audit) and region logs; then shrink regions, choose lazy/preload policies or pre-generate chunks as needed, and use policy/oracle to make clear whether terrain should be treated as barrier or passable.

---

## Features

### For servers and players

- **Verdicts**: `SEALED` / `OPEN` / `PENDING` / `UNAVAILABLE`. `PENDING` means data is not ready and is never a safe verdict. `PENDING` is a runtime lifecycle state; the engine's `isOpen` always returns an exact SEALED/OPEN.
- **Independent StarMap per island**: `regions.mode: islands` creates one region per surviving BentoBox island; `multi` and `regions.list` define explicit regions. Blocks are routed by world coordinates; `owner` / `islandId` are binding/query/loading metadata only — the algorithm never reads “who changed it”.
- **Resizable regions**: each region's X/Y/Z can shrink independently to multiples of 16, up to 1024. `auto-size` expands according to BentoBox's protection range (`center ± protectionRange`); the closer it matches the actual usable area, the lower the scan and memory cost.
- **Layout validation**: at startup and after BentoBox `CREATED / RESETTED / RANGE_CHANGE`, every island map must fully contain its protection range and all region boxes must be pairwise disjoint. Violations print a `Starbeam FATAL` diagnosis and shut the server down.
- **Lazy load/unload**: `preload` loads all regions; `preload-owners` preloads islands owned by listed UUIDs when `preload:false`; others stay UNLOADED until needed by a command/API. `unload` first saves `.sbm` and the group archive, then releases map/engine/groups/worker; UNLOADED regions skip events and rebuild from the real world on the next load.
- **Policy modes**: `passable-list` is the legacy behaviour (air + `extra-passable` are passable, everything else is a barrier); `barrier-list` treats only listed materials as barriers and everything else as passable — e.g. `[GLASS]` recognises only full clear glass, not panes or stained glass.
- **Same-class replacement**: PASSABLE→PASSABLE or BARRIER→BARRIER changes submit no runtime batch and touch no group. The per-operation tracker records them as `same-class` with zero engine time.
- **Takeover mode**: after registering a `BlockStateOracle`, Starbeam stops using the local material policy; event sync, command/API edits and baseline rescans all pass world coordinates and the current material to the oracle, which returns `BARRIER` or `PASSABLE`. A same-class result causes zero engine updates; registering/unregistering rescans loaded regions.
- **Deferred coalescing (1.1)**: while a worker is backlogged or not ready, the event bridge stops diffing against the lagging StarMap; affected positions stay in `SyncCoalescer`, and new events for the same block merge into that pending set. Once the region is quiescent, the bridge reads the final world once and submits one final diff. `runtime.coalesce-window-ms` (default 250) is only a soft window/warning threshold: it never drops positions and never forces a stale diff; pending positions are discarded only when their region is unloaded or terminally failed, and rejected submissions are retried on the next tick.
- **Group visualisation**: `/starbeam viz [radius] [seconds] [ghost]` spawns one stable white `END_ROD` particle at the centre of each A cell (same particle/parameters as AirRide's glass bounce: `count=1, offset=0, speed=0`), refreshed every 3 seconds and sent only to nearby players with `starbeam.admin`. `ghost` mode marks physically-enclosed non-A air with red `REDSTONE`.
- **Glass-house audit**: `/starbeam glass [radius]` computes the physically enclosed interior of the glass bounding box with an independent flood fill and compares it cell by cell with A, reporting ghost air, A-but-not-physically-enclosed cells and samples.
- **Per-operation performance tracking**: `diagnostics.track-player` records each placement and break by the target player: main-thread `sync_ms`, worker `engine_ms`, toggles, A, groups, fallback and 1.1 flood metrics (`splits/merges/floodRuns/floodVisitedCells/floodVisitedPages/pagesRebuilt/bDirtyGroups/...`), with rolling p50/p95/p99, slow-op alerts and CSV export. `/starbeam runtime` also shows coalescing stats.
- **Localisation**: editable `zh-CN`, `zh-TW` and `en` files; precedence is `STARBEAM_LANG` env > `-Dstarbeam.lang` > config `language`. 1.1 command output/status lines have been updated (no root/anchor).

### For plugin developers

- **Public API**: `StarbeamAPI` is registered through Bukkit's ServicesManager and offers `query/verdict/isSealed/groupAt/groups/regions/regionAt/regionsOwnedBy/loadRegion/unloadRegion/registerBlockStateOracle*/notifyBlockChanged(s)/awaitCurrent/requestResync`.
- **1.1 API fields**: `GroupInfo(regionId,id,verdict,size)`; `SealQueryResult` no longer has `rootX/Y/Z` or `anchorX/Y/Z` and adds `groupsTouching` (ids of groups touched by a non-A passable cell); the engine's `SealQueryResult.Current` uses `firstCell` (an opaque representative cell) instead of root/anchor. `PENDING` reasons are still the existing set (`STALE_REVISION`, …); `TOPOLOGY_PENDING`/`BOUNDARY_PENDING` are not enabled yet.
- **Archives**: `.sbm` v2 binary StarMap archive (unchanged) and an independent **group archive v2** (`#STARBEAM-GROUP-ARCHIVE v2`): A members + page topology (`SINGLE`/`MULTI`+`C`/`COMPLEX`/`SKIPPED`/`DIRTY`) + canonical `EDGE` + optional B section; **not compatible with 1.0 v1 archives** (v1 must be rebuilt from `.sbm`/the world, or migrated by an optional offline tool). Bound to epoch, policy, world, origin and size; atomic writes, strict validation, warm-load; saved automatically on shutdown; variable X/Y/Z domains supported.
- **Event input**: Bukkit block events, the CoreProtect pre-log bridge and external notifications; after FAWE/WorldEdit, async batch tools or custom mechanisms change the world, call `notifyBlockChanged(s)` with the affected coordinates.
- **Docs & tests**: [docs/10](docs/10-v1.1-architecture.md) (1.1 architecture), [ADR-010](docs/adr/ADR-010-tree-free-flood-v1.1.md) (decision), [docs/11](docs/11-v1.1-migration-and-plan.md) (migration / pending measurements); [GUIDE.md](GUIDE.md) is organised player → admin → developer; [IMPLEMENTATION.md](IMPLEMENTATION.md) records implementation and performance; [MAINTAINING.md](MAINTAINING.md) covers invariants, the module map and release flow; **135** automated tests (`mvn -o test`: core 9 + reference 12 + engine 93 + paper 21, incl. `FlushPolicyTest` 7 and `SealEngineFloodTest` 14).

---

## Quick start

### Installation

1. Download [dist/Starbeam-1.1.jar](dist/Starbeam-1.1.jar) (379,063 B; SHA256 `846359a1c0918cf4ee2d899b99d0c861f2890c0c4e469670031b53860449b929`; `dist/Starbeam-1.0.jar` is kept as the historical 1.0 artifact), or get a build from Releases, or build it yourself.
2. Put it in the Paper 1.20.1 server's `plugins/`, remove old `Starbeam-*.jar` files; **1.0 group archives (v1) cannot be loaded by 1.1** (`.sbm` still loads and groups are rebuilt from A; see [GUIDE.md](GUIDE.md) and [docs/11](docs/11-v1.1-migration-and-plan.md) §4).
3. Start once to generate `plugins/Starbeam/config.yml` and `plugins/Starbeam/lang/{zh-CN,zh-TW,en}.yml`; `runtime.coalesce-window-ms` (default 250) is under `runtime:` in `config.yml`.
4. `/starbeam regions`, `/starbeam at <x y z>` and `/starbeam api` inspect the running state; full commands are in [GUIDE.md](GUIDE.md).

### Minimal config example (skyblock, one map per island, only full glass is a barrier)

```yaml
language: zh-CN
regions:
  mode: islands
  size-x: 256
  size-y: 256
  size-z: 256
  auto-size: true
  preload: false
  preload-owners: []     # optional island-owner UUIDs to preload
runtime:
  coalesce-window-ms: 250  # soft window/diagnostic; never drops pending or forces a stale diff
policy:
  mode: barrier-list
  barrier-list: [GLASS]
```

More config keys, island layout rules, load/unload, archives, BentoBox/CoreProtect behaviour and troubleshooting are in [GUIDE.md](GUIDE.md).

### Admin commands

```text
/starbeam status | groups [limit] | at <x y z>
/starbeam regions | region list|info|load|unload|reload|loadall|unloadall
/starbeam oracle [status|stats|demo on|demo off|clear]
/starbeam perf [report|csv|reset|on|off|track <player>]
/starbeam viz [radius] [seconds] [ghost] | viz stop
/starbeam glass [radius] | glass <x y z> [radius]
/starbeam save | archivecheck | archiveload | sbm-save | sbm-verify | sbm-load | sbm-info
/starbeam audit | auditdeep | reload | selftest | bench [side] [cycles] | api [x y z]
/starbeam help
```

`selftest` assumes the test area lies in a loaded region and starts with baseline `A=0, groups=0`; running it inside an existing glass house fails because the baseline is not zero. In 1.1, `groups`/`at` no longer show root/anchor; `at` shows group id/size, A/barrier, six-direction mask and `firstCell`. For on-site acceptance use `/starbeam glass`, `/starbeam viz`, `/starbeam at` and `/starbeam groups`.

---

## Typical performance data

> **Final 1.1 engine measurements**: [PERF.md](../benchmark-suite/results/v1.1/PERF.md) (2026-12-21; final source `SealEngine.java` SHA256 `8234971C…E17E1F7`, mtime 13:32:20; `V11Bench`; `perf.csv` **925 rows, 0 failures**, 57.2 s; Windows 11 / 16 logical CPUs / Java 21.0.4 / `-Xmx3G -XX:+UseSerialGC`; the 200³ shell sits at base 0 of a 1024³ domain — **not** the centred placement of 1.0 `EngineBench`). **Scenario manual**: [SCENARIOS.md](../benchmark-suite/results/v1.1/SCENARIOS.md) (rooms, edits and volumes: what each shape is, what the player does, affected blocks and air volume before/after, mod comparison and open gaps). **1.1 live smoke**: [live-smoke/REPORT.md](../benchmark-suite/results/v1.1/live-smoke/REPORT.md) (Paper 1.20.1; final jar 13:40:34). Geometry statistics: [PAGE_TOPOLOGY.md](../benchmark-suite/results/v1.1/PAGE_TOPOLOGY.md). **1.0 numbers come from different dates/probes/placements and are order-of-magnitude references only, not a same-condition A/B.** Full tables, per-run values, counters, method and limitations are in PERF.md; below is a summary.

### 200³ shell (A=7,762,392; 1 group) — order-of-magnitude comparison with 1.0

| Operation | 1.0 reference (ms) | 1.1 final measurement (ms, median / range) | Reading |
|---|---:|---:|---|
| Baseline `rebuildIndexFromMap` | 747–922 (EngineBench 858) | **653** (598.5 / 707.7; 4 builds in the run 517–708, noisy) | still ~1.1–1.8× faster (not same-condition) |
| Face-centre 198-cell shadow-column break (`splits=0`; vis=45,299 cells / 13 pages / bulk 12) | 136–167 | **2.68** (4 steady runs 1.41–3.60; all 7 runs 1.41–17.52) | **~50–62× lower** (no whole-group 7.76M reconnect) |
| Shadow-column repair A+198 | 0.2–0.96 | 0.58 (0.30–1.99) | parity; A+ runs no flood, rebuilds no pages |
| Single interior A−1 | 0.43–0.51 | 0.20 (0.12–0.32) | 2.2–2.6× faster |
| Single interior A+1 | 0.21–0.60 | 0.03 (0.02–0.08) | 7–20× faster |
| 256 top-face shell cells removed (A−50,688) | 152–155 | **28.0** (20.5–35.5) | 4.3–7.6× faster |
| 256 top-face cells restored (A+50,688) | 20–24 | 21.5 (20.1–22.9) | parity |
| True split: 39,204-barrier full wall (`splits=1`; flood 7.72M cells / 2,197 pages) | not measured | **711.7** (596.4–827.0) | first measurement; ~0.09 µs per surviving A; ~1.3–1.8× a diagnostic rebuild (460 ms) |
| True split: 1-cell door close (same 7.72M group) | not measured | 240.1 (215.9–264.2) | full-group flood + relabel; ~0.031 µs/A |
| Door open: 1-cell A+ bridge between two giant groups | not measured | 46.9 (33.7–60.2) | merges 2× ~3.9M groups |
| Wall restore: A+39,204 merges two giant groups | not measured | **86.0** (68.0–103.9) | previous 6.4–6.8 s → **~60–100× lower** (pure-opening fast path; `floodRuns=0, pagesRebuilt=0`) |
| `boundaryOf` full B | 608–612 | baseline 269–270; after break 242–260 | ~2.3–2.5× faster; on-demand diagnostic, not in the edit/verdict path |
| `isOpen` first call / cached | not listed | after break 0.894 / 0.001 | one-off lazy verdict; `apply` never scans B |
| Heap after operations (`System.gc()`, order of magnitude) | ~232 MB | **179 MB** | includes AIndex + member lists + page topology; not a footprint |

- **shell64 / shell128**: shadow-break medians **0.469 / 0.642 ms** vs 1.0 references 6.23 / 38.27 ms (~13× / 60× lower); baseline 10.8–12.6 / 123–151 ms vs 1.0 64.1 / 168.1 (~5.3× / 1.2× faster; the earlier shell128 regression candidate is gone); true split 25.0 / 131.6 ms; wall restore 2.75 / 18.5 ms; door-open merge 0.89 / 7.20 ms.
- **Tiny threshold**: `TINY_GROUP_CELLS` default **512** (overridable with `-Dstarbeam.engine.tinyGroupCells=N`; previously 4096). box16 A−1 **0.033–0.061 ms** (was 4.89–6.23), shadow break 0.043–0.145 ms; box10 A−1 0.020–0.040; net4 0.026–0.112; dumbbell plug restore 0.104–0.345 ms with `fallback=0, bulk=4, topoMulti=1` (really traverses the MULTI component graph); pipegrid uses COMPLEX pages (A−1 0.086–0.938 ms; full 3×3 cross-section cut 1.303 ms). Only groups below 512 (thinwall 27, etc.) still use cell-level fallback (0.06–0.31 ms order). **The 4k threshold cliff is gone.**
- **Complex pages / mixed batches**: manifold (A=85,968, 64 pages = 16 single-cavity + 48 COMPLEX): A−1 inside a complex page 0.05–0.31 ms (early stop after 4 cells); cutting the whole 3×3 cross-section forces a full-group flood at **15.6–31.3 ms** (85,959 cells / 64 pages / 48 complex pages per-cell); `archive_stress` MULTI 0.11–0.32 ms (vis=3,148 first / 2,119 later, 4 pages, bulk 2), COMPLEX 0.02–0.31 ms (vis=6), mixed batch 2.69 ms; all verify/oracle consistent.
- **A+ fast path**: all A+ batches (shell repair, 256-cell restore, door open, wall restore, incremental building) have `floodRuns=0, pagesRebuilt=0, splits=0`; incremental building 32³ 103 batches p50 0.456 ms / p95 1.426 ms (65.4 ms total), 64³ 373 batches p50 0.484 ms / p95 2.769 ms (330.1 ms total).
- **Correctness**: all 94 check rows `verifyOk=true`; 82 compared against the oracle (12 intermediate states `oracle=skipped`, verify+size only); 94/94 group sizes match; 0 `CHECK_FAIL`; on the same snapshot `mvn -o -pl starbeam-engine -am test` = 93 tests green. Final clean build `mvn -o -q clean package` (~13:46) passed; **135 tests** green overall (core 9 + reference 12 + engine 93 + paper 21).
- **Live smoke ([REPORT.md](../benchmark-suite/results/v1.1/live-smoke/REPORT.md))**: final jar (`dist/Starbeam-1.1.jar`, built 13:40:34, SHA256 `846359A1…B929`): `selftest` **PASS 8/8** (incl. S1 open/cleanup), `auditdeep` OK/MATCH; `runtime pause` + `notify`: no watchdog/recursion, `deferredTicks` 5→14→22→36 (backoff), after resume pending=0, `coalescedSubmits=1`, A=24 OPEN → repair 27 SEALED, auditdeep MATCH; `box10` DONE. Earlier 13:06 jar SBBench: **shell200 succeeds on 1.1 in a 2 GB heap** where 1.0 timed out (UNAVAILABLE; baseline wait 22.9 s, whole geometry 66 s wall, clear batch ~38.8 s, working set ~1.88 GB); shell128 baseline total 5002 vs 9089 ms (−45%), shell64 689 vs 848 ms (−19%); small shapes at parity (tick scheduling/warm-up dominated); archive v2 save/check/load and SBM save/verify PASS. **Not verified / limitations**: shell200 was not rerun on the final jar; cold-process archive restart was not tested; no v1 archive was present live to test rejection; SBBench live numbers are tick wall-clock and are not mixed with engine-probe numbers.
- **Reading / limitations**: PERF.md is one full run on a shared machine, n=1–7; not a same-condition A/B with 1.0; `verify`/`oracle`/`boundaryOf` are diagnostics, not production paths; all 1.1 figures in PERF.md come from the final `8234971C…` snapshot. **Remaining limits**: true-split relabel is O(|G|) (full wall 0.60–0.83 s, door close 0.22–0.26 s), batch256 repair ~21 ms, `boundaryOf` diagnostic 0.24–0.27 s, B is lazy-exact rather than a PENDING state, the 9–16 threshold is tunable but not enabled, auto-resync not added. See PERF.md §8/§9 and REPORT.md §7.

### Geometry probe (baseline statistics, not engine performance)

[PAGE_TOPOLOGY.md](../benchmark-suite/results/v1.1/PAGE_TOPOLOGY.md) (sibling `benchmark-suite/` workspace, 2026-12-21; 17 official + 4 synthetic shapes, 3,352 pages):

- Official 17 shapes: 3,137 non-empty pages, **3,136 single-cavity (99.968% of pages; 99.994% of A cells)**; 1,702 full + 1,434 single-partial; dumbbell has the only 2-component page (611 cells, 34.25% of its A). **Partial/edge pages contribute 30.73% of all A cells** → single-cavity optimisation must include partial pages.
- **dumbbell counterexample**: a page-level BFS swallows the far room (1,784 cells), while a component-level BFS visits only 2 nodes / 892 cells (the true source group) → pages with 2..8 components must use the component graph.
- **Compression**: shell200 A=7,762,392 → 2,197 component nodes / 6,084 edges (~3,533×); shell128 729/1,944; shell64 125/300; dumbbell 4 nodes/2 edges; manifold 448 nodes/456 edges.
- **Synthetic stress**: 3×3 pipes give 9 components per page (64 pages all complex); 1×1 pipes 16 per page; thin-wall micro-rooms 64 groups per page (a page-level BFS is off by 64×). These are boundary cases for complex/skip paths: after skipping/complex you **must** use cell-level/group-internal BFS, never page-level nodes.

### 1.0 historical data (tree implementation, superseded by 1.1; baseline only)

- **ShapeBench (1.0, 19 shapes + merge)**: ~98k single-block edits, 41.5 s total, all `verify=OK`, zero fallbacks; build p50 0.010–0.051 ms/block, p95 0.024–0.179 ms; truncate p50 0.081–0.322 ms/block; delete p50 0.089–0.322 ms/block; merge scenario 9 blocks 0.61 ms (groups 2→1). See [SHAPE_BENCH.md](SHAPE_BENCH.md) (1.0 historical).
- **EngineBench (1.0, 200³ shell)**: baseline 821 ms; single-cell edit 0.25–0.49 ms; full-face break 377 ms cold / 158 ms hot; heap about 232 MB after edits.
- **Glass house on Jupiter (1.0)**: placement engine p50 0.067 / p95 0.306 / p99 0.607 / max 1.920 ms; all transition batches engine p50 0.085 / p95 0.372 / p99 0.766 / max 5.682 ms; main-thread sync p50 0.333 / p95 0.606 ms; 26 interior replacements were `same-class` (engine=0); no fallbacks. Audit: 1,693 glass blocks; 2,227 physically enclosed cells all in A; ghost air 0; 16 A cells in an OPEN group. See [GLASS_HOUSE_AUDIT.md](GLASS_HOUSE_AUDIT.md) (1.0 historical).
- The 1.0 i5-1340P environment and raw data are under [benchmarks/](benchmarks/README.md) (labelled 1.0); 1.1 raw data lives in `benchmark-suite/results/v1.1/perf.csv` and `live-smoke/` (sibling workspace, outside this repository).

---

## Comparison with space-mod airtightness and oxygen algorithms

Basis: [docs/space-mod-algorithm-audit.md](docs/space-mod-algorithm-audit.md) (static source/architecture audit of Galacticraft GTNH, Ad Astra, Create: Northstar Redux and Starbeam 1.0; 1.1 only replaces the engine's internal organisation and does not change A/B/SEALED semantics). The audit did not run a same-server mod-vs-Starbeam benchmark; mod-side numbers come from source-level limits and design, not measured speed ratios.

### Problem definition

| | Space mods | Starbeam |
|---|---|---|
| Core question | Starting from an oxygen generator/vent, which breathable cells can be filled with oxygen | In the whole domain map, which sealed group does any position belong to, and is that group airtight |
| Trigger | Machine-periodic or tick-sliced room rescans | Event-driven incremental maintenance; worker publishes a new revision; backlog coalesced into one final-world diff |
| Scope limits | Ad Astra default 6,000 blocks; Northstar 16×RPM, 4,096 for moving contraptions; Galacticraft about 1,250 checks/round | 16–1024 per axis per region; multiple regions/islands; one region can contain many groups and millions of A cells |
| Geometry | Per block face/collision shape; slabs, stairs, doors, fences, leaves and mod tags can be evaluated per face | Binary `PASSABLE` / `BARRIER` per block; six-direction star closure + group boundary |
| Gameplay | Oxygen production/consumption, temperature, gravity, suits, breach airflow, etc. | Seal geometry and index/API only; no oxygen production or consumption |

### Source-level notes on the three mods

| Project | Approach | Characteristics |
|---|---|---|
| Galacticraft (GTNH) `ThreadFindSeal` | After a cooldown, BFS layer by layer from vents; about 1,250 checks per sealer, budget merged when sealers share a space; sealed air is replaced by breathable blocks | Fine per-face logic; mature space gameplay; every recheck traverses again; no global index; `Thread` is currently a synchronous `check()` |
| Ad Astra `FloodFill3D` | Every 100 ticks (5 s) flood from machines with `maxDistributionBlocks=6000`; writes `PlanetHandler`'s `HashMap<BlockPos, PlanetData>` and `lastDistributedBlocks` | Simple; periodic rescans see the latest world; per current source it calls `setOxygen(true)` even when the cap is hit, so it yields a reachable service volume rather than a strict SEALED proof; multiple objects per cell |
| Create: Northstar Redux `ProgressiveBlockSealer` | Tick-sliced BFS (default 128 blocks/tick, cap 4,096/tick), parent pointers for leak paths; `hasLeak = !queue.isEmpty() \|\| visited.size() > max`; saves `sealedBlocks` on success; supports Create moving contraptions | Strict “full traversal within the cap” sealing; smooth over time; moving contraptions supported; each sealer stores its own set — multiple sealers/large regions rescan and store repeatedly |

### Where Starbeam has an advantage

- **Incremental maintenance instead of periodic full BFS**: a single-block edit only processes affected candidates and local components/floods. 1.0 on-server glass-house placement engine p50 was 0.067 ms (1.0 historical); 1.1 removes false splits and root rebuilds with the tree-free page topology/flood. Mods rescan their service volume on the next cycle.
- **Whole region, any position, many groups**: no oxygen machine required; one region can contain arbitrarily many disconnected rooms/ducts/interstices; `groups()` lists them all. Mods typically need a machine and each machine covers only its own service volume.
- **Large volumes**: 200³ shell A=7.76M compresses to only 2,197 component nodes / 6,084 edges in 1.1; 1.1 face-centre shadow-column break median **2.68 ms** (steady 1.41–3.60 ms; 1.0 was 136–167 ms, ~50–62× lower), true wall split 0.60–0.83 s, wall restore 86 ms (see [PERF.md](../benchmark-suite/results/v1.1/PERF.md)). Mod service-volume limits are typically in the thousands of blocks.
- **Timeliness and explicit state**: revision/epoch freshness gate; `PENDING` means Starbeam has not caught up yet; backlog is coalesced to the final state so a place-then-break is not lost to a stale diff. A mod can lag a refresh cycle after a hole is opened.
- **Programmable and extensible**: Paper plugin API, multi-region, archives, takeover oracle, visualisation, audit and per-operation tracking; not tied to oxygen machines.
- **Idle cost**: no periodic scan when nothing changes.

### Where Starbeam does not do as much, or mods are stronger

- **Geometric precision**: Starbeam is binary per block (`PASSABLE`/`BARRIER`) and cannot distinguish slabs, stairs, doors, fences, leaves or mod blocks per face; mods can. This is the clearest functional difference.
- **Gameplay semantics**: no oxygen, temperature, gravity, pressure, suits, consumption or breach airflow; those require other gameplay plugins or a layer on the Starbeam API.
- **Event coverage dependency**: mods' periodic full scans inherently see the latest world; Starbeam needs Bukkit events, CoreProtect or `notifyBlockChanged(s)`. Edits that bypass all notifications are only seen on rescan/load.
- **Cold start**: the first load of a region needs a full world scan (1.0 measured 8.5–10.7 s for 192×256×192); large regions may trigger Paper's Watchdog. `.sbm` warm-load and lazy load/unload help, but cold start is still heavier than a mod.
- **Memory**: Starbeam trades resident memory for update speed; for small rooms/few machines a mod uses less. The 1.0 200³ shell used about 232 MB after edits (after GC); 1.1's 200³ shell shows about **179 MB** after `System.gc()` at baseline (AIndex + member lists + page topology; order of magnitude, not a footprint). A dense 1024³ has a theoretical ceiling around 9 GiB, so arbitrary dense 1024³ shapes are not guaranteed to fit a 2 GB heap. Live, 1.1 completed a 200³ shell under a 2 GB server heap (~1.88 GB working set) where 1.0 timed out.
- **Platform and moving structures**: a Paper plugin, not a Forge/NeoForge mod; fixed world-coordinate regions, does not follow Create moving contraptions.
- **Star closure vs physical enclosure**: star closure is defined by six-direction sight lines and does not guarantee flood-fill enclosure; A cells can exist in an OPEN group reachable from outside (16 such cells in the 1.0 glass-house audit). For strict physical enclosure, combine with the `/starbeam glass` flood audit.

So Starbeam and space mods are not direct substitutes: mods usually solve local oxygen service with machines and gameplay caps; Starbeam provides a real-time incremental seal index over whole regions with a programmable API. It offers different capabilities for continuously edited large spaces, many rooms/islands and API scenarios; mods are more direct for per-face geometry, oxygen gameplay, zero cold start and modpack platforms.

---

## Complementary Paper-ecosystem gameplay

The table distinguishes **built-in integrations implemented in code** from **gameplay that can be wired through the API**. Except for BentoBox and CoreProtect, none of these plugins is a dependency of Starbeam, nor is it distributed with the repository.

| Plugin / gameplay | Relationship | Integration |
|---|---|---|
| **BentoBox + BSkyBlock / AcidIsland** | Built-in optional integration | `regions.mode: islands` creates an independent StarMap per surviving island and listens for island create/reset/range change/delete; layout is validated against the protection range and non-overlap rules; `preload-owners` is supported. BentoBox Level, Challenges, Bank, Upgrades, Greenhouses and other addons can be combined with airtightness. |
| **CoreProtect (CE)** | Built-in optional integration | Uses `CoreProtectPreLogEvent` as an additional trigger: the async event supplies only coordinates, and the next tick reads the real world — idempotent with Bukkit events. |
| **FastAsyncWorldEdit / WorldEdit** | API level | After bulk paste/replace/delete, call `notifyBlocksChanged(affected coordinates)`; large operations can notify in batches or trigger a rescan. |
| **Oxygen System / Cosmonautics and other space gameplay** | API level | These plugins handle oxygen production, storage, consumption, temperature, gravity and breach damage; use `query`/`awaitCurrent` to decide whether a compartment is sealed, and `groups()` to meter or allocate oxygen per compartment. |
| **AirRide (same author)** | Author's own plugin, not bundled | Can call `StarbeamAPI` to query the airtightness of the compartment; Starbeam's `/starbeam viz` uses the same stable single `END_ROD` particle as AirRide's glass bounce. |
| **PlaceholderAPI** | API level | An expansion can be written on `StarbeamAPI` to expose verdicts, group size and region state to scoreboards/Tab/chat; the core does not bundle an expansion. |
| **LuckPerms / Vault** | Permissions/economy | Use `query`/`awaitCurrent` as a condition for permission, passage or charging; `starbeam.admin` gates admin commands. |
| **Towny / GriefPrevention / Lands / Residence** | API level | These plugins manage land/regions; Starbeam regions are pure world-coordinate boxes, so an external plugin can create/load/unload a StarMap for a claim boundary via `regions.list`. Automatic binding is currently BentoBox-only. |
| **Slimefun / furniture and decoration plugins** | Takeover mode / policy | Such plugins use many “solid but passable” interior/machine blocks; use `barrier-list` to list shell materials precisely or `BlockStateOracle` to decide shell vs interior; interior replacements cause no engine update. |
| **Chunky / spark** | Operations | A region's first scan depends on chunk loading; Chunky can pre-generate/keep chunks loaded; spark can profile the main thread and worker alongside `/starbeam perf` data. |
| **EssentialsX** | Basic management | Teleport/home/spawn/permissions; no hard coupling with Starbeam and can be combined with sealed-base teleport or safe-zone gameplay. |

---

## Structural characteristics and difficult cases

The table lists the main challenges, handling and performance evidence for **1.1**. Detailed 1.0 shape data is in [SHAPE_BENCH.md](SHAPE_BENCH.md) (historical); 1.1 probe data is in [PAGE_TOPOLOGY.md](../benchmark-suite/results/v1.1/PAGE_TOPOLOGY.md); final 1.1 measurements are in [PERF.md](../benchmark-suite/results/v1.1/PERF.md).

| Structure | Challenge | 1.1 handling and evidence |
|---|---|---|
| Curved/irregular large spaces (sphere, ellipsoid, egg, island, polyhedra) | Sparse A on boundary pages; a break can split a 16³ page into multiple local components | Page topology rebuilt on demand; single-cavity pages bulk-filled; 2..8-component pages use the component graph; ≥9 degrade per cell. Official 17-shape probe: single-cavity 99.968% of pages, 99.994% of A; partial pages contribute 30.73% of A |
| Giant shells (200³, A=7.76M) | A large breach/split cannot rescan the whole group cell by cell | Tree-free; 200³ shell component graph 2,197 nodes / 6,084 edges (~3,533× compression); 198-cell shadow-column break median **2.68 ms** (steady 1.41–3.60; 1.0 136–167 ms), stays one group (vis=45,299 cells / 13 pages rebuilt); true wall split **0.60–0.83 s** (median 0.71 s); wall restore **86 ms** (was 6.4–6.8 s, ~60–100× lower). **Remaining big items: O(\|G\|) relabel/flood on true splits plus ~0.4–0.56 s of placement candidate scanning** |
| Continuously growing large groups (glass house A≈2,280) | Sealing a roof or attaching new A merges groups; cost rises with A | A+ creates/merges via new-cell components + union with adjacent old groups, moving members small-into-large; pure-opening large batches use the `purePassableBatch` fast path; only dirty pages are invalidated, no topology rebuild. Incremental build 64³ 373 batches p50 0.484 ms / p95 2.769 ms; 1-cell door bridging two 3.9M groups 34–60 ms; 1.0 historical: with A>2000 engine p95 0.767 ms |
| Many small/fragmented groups (flower peak 110, dumbbell 64, pipes 66) | Frequent group creation/merges; maintaining topology for groups under 512 A may not pay off | Group-level tiny threshold `TINY_GROUP_CELLS=512` (overridable with `-Dstarbeam.engine.tinyGroupCells`): groups below 512 use a group-internal cell-level BFS; **never page-level nodes** (thin-wall single page with 64 groups would be off by 64×). After lowering TINY 4096→512, box16 A−1 is **0.033–0.061 ms** (was 4.89–6.23), box10 0.020–0.040, net4 0.026–0.112; dumbbell uses the MULTI component graph (`fallback=0, bulk=4`); pipegrid uses COMPLEX pages (cross-section cut 1.303 ms). **The 4k threshold cliff is gone**; only `<512` groups (thinwall 27, etc.) remain cell-level (0.06–0.31 ms) |
| Thin shells, curved passages, multi-chamber (pipe mesh, serpentine pipe, flower, two rooms) | Six-direction sight lines can wrap around; pipe barriers naturally enclose extra small pockets; OPEN and SEALED groups coexist | SEALED/OPEN by each group's boundary; `groups()` lists all; `/starbeam glass` does an independent flood audit. dumbbell's 2-component page (611 cells) and synthetic pipe grids (9/16/64 components per page) prove 2..8 components need the component graph and skips/complex need per-cell traversal |
| Open/semi-open structures; star closure vs physical enclosure | Six-direction star closure does not guarantee flood enclosure; the 1.0 Jupiter glass-house audit found 16 A cells in an OPEN group outside the physically enclosed interior; binary blocks cannot express per-face rules | `/starbeam glass` reports physical interior, ghost air and A-not-enclosed; `/starbeam viz ghost` marks ghost air in red; OPEN A still renders white. Per-face geometry needs the gameplay layer |
| Cold start / large regions | Baseline scan loads chunks and traverses the region on the main thread; 1.0 measured 8.5–10.7 s for 192×256×192; 800×256×800 once triggered the Watchdog | `preload:false`, `preload-owners`, smaller regions, `.sbm` warm-load (1.0: ~27 ms for 256³/A=2666), unload frees memory; 1.1 did not change the baseline scan model |
| Memory and the 1024³ ceiling | A dense 1024³ is theoretically ~9 GiB; 1.1 adds page topology (`labels`+`cells`) | 16³ page-local dense/sparse index (<24 A uses a hash); page topology built lazily and `COMPLEX` keeps no labels/cell lists; 1.1 200³ shell about **179 MB** after `System.gc()` at baseline (AIndex+members+page topology; order of magnitude); regions can shrink and unload frees memory |
| Main-thread sync | Event classification, world reads, map comparison, submission and logging all run on the main thread; a stale diff during backlog could lose a place-then-break | Candidate pruning; same-class changes submit nothing; 1.1 `SyncCoalescer` + `FlushPolicy` (≥1-tick backoff 1→2→5→10) diffs only when the region is quiescent, keeps/merges pending positions while backlogged, and submits one final diff once quiescent; live pause+notify: no watchdog/recursion (`deferredTicks` 5→14→22→36); 1.0 glass-house sync p95 0.606 ms (historical) |
| Event coverage and consistency | Depends on Bukkit events, CoreProtect or notifications; FAWE/async/direct edits may bypass them; multi-block and duplicate events | `notifyBlockChanged(s)` is idempotent; events read the real world on the next tick; UNLOADED regions skip and rescan on load; takeover mode requires a fresh world scan; no stale diff during backlog (avoids ABA) |
| Archive compatibility | The 1.0 group archive v1 stored `(coord, armDir)` + root/anchor/tree; 1.1 is tree-free | 1.1 reads only `#STARBEAM-GROUP-ARCHIVE v2`; v1 is rejected explicitly; `.sbm` still loads and groups/page topology are rebuilt from A; optional offline migration is described in docs/11 §4 |

A+ candidate scanning, the tiny threshold and the shell128 regression were addressed in this round; **remaining priorities** are true-split O(|G|) relabel/flood and full-wall placement candidate scanning (0.60–0.83 s), re-measuring the 200³ baseline variance, page-topology memory, the complex-page threshold (9–16 components), and per-face geometry (see [PERF.md](../benchmark-suite/results/v1.1/PERF.md) §8).

---

## Current limitations and gaps

- The block model is binary per block; it does not distinguish per-face sealing of slabs, stairs, doors, fences, leaves or mod blocks.
- No oxygen, temperature, gravity, pressure, suits, consumption or breach airflow; these need other plugins.
- Does not follow moving contraptions such as Create; regions are fixed in world coordinates.
- Needs event/notification coverage; edits that bypass every channel are not seen in real time. During backlog/coalescing windows, queries still reflect the last published revision; `PENDING` reflects only accepted-but-not-yet-applied changes (`STALE_REVISION`, etc.).
- Cold start scans synchronously on the main thread; large regions cause noticeable startup pauses and may trigger Paper's Watchdog (1.1 did not change the baseline scan model).
- 1024³ is the per-map ceiling; dense pages have a theoretical ~9 GiB footprint and 1.1 adds `labels`+`cells` for page topology; the practical A density depends on the JVM heap and shape.
- One writer worker per region; multiple regions can run in parallel, but a single region is serial.
- Connected space crossing a region boundary is not merged into one group.
- **Remaining 1.1 performance limits** (final measurements in [PERF.md](../benchmark-suite/results/v1.1/PERF.md)): true-split relabel is O(|G|) (full wall 0.60–0.83 s, 1-cell door close 0.22–0.26 s; ~1.3–1.8× a full rebuild), batch256 repair ~21 ms, `boundaryOf` diagnostic 0.24–0.27 s; B is lazy-exact rather than a PENDING state; the 9–16 threshold is tunable but not enabled; auto-resync not added; the 200³ baseline varied 517–708 ms this run (still faster than the 1.0 reference; a clean-process re-measure is suggested). `PERF.md` is one full run (shared machine, n=1–7) and not a same-condition A/B with 1.0.
- **1.1 live verification scope**: the final jar passed `selftest` 8/8, `auditdeep` OK/MATCH, pause+notify coalescing/ABA (no watchdog) and `box10`; the earlier 13:06 jar completed shell200 (2 GB) / shell128 / shell64 live runs and archive v2/SBM flows. **Not verified**: shell200 was not rerun on the final jar; cold-process archive restart was not tested; no v1 archive was present live to test rejection; `archiveload` was an in-process load. See [REPORT.md](../benchmark-suite/results/v1.1/live-smoke/REPORT.md) §7.
- **Not yet covered in the regular suite**: the 1.0 Jupiter glass-house/per-island/takeover/i18n flows have not been fully rerun on the final 1.1 jar (1.0 records are in [GLASS_HOUSE_AUDIT.md](GLASS_HOUSE_AUDIT.md), historical); no offline v1→v2 migration tool; `TOPOLOGY_PENDING`/`BOUNDARY_PENDING` not enabled.
- **Archive incompatibility**: 1.0 group archives v1 cannot be loaded by 1.1; `.sbm` is compatible; there is no offline v1→v2 migration tool yet (rebuild from `.sbm`/the world).
- `PENDING` reasons are still the existing set (`STALE_REVISION`, etc.); `TOPOLOGY_PENDING`/`BOUNDARY_PENDING` are design options not enabled yet. Plugin-pending world edits that have not been submitted are not part of the accepted revision; queries answer for the published revision (1.0 contract).
- The complex-page threshold is fixed at `k≥9` (`MAX_MULTI_COMPONENTS=8`); 9–16-component pages (e.g. a 3×3 pipe grid) degrade to per-cell traversal and may lose graph compression; threshold/hysteresis is left for measurement.
- `selftest` assumes a zero-A baseline; it does not apply in a region with existing A groups or an unloaded test area.
- Under takeover mode `sbm-load` and `archiveload` are disabled and require a fresh world scan; this follows from binding policy to archives.
- `starbeam-core`/`starbeam-seal`/`starbeam-reference` are still early contract/reference modules (21 legacy tests); the 1.1 engine lives in `starbeam-engine`.

---

## Repository layout, build and tests

```text
starbeam/
├── README.md / README.en.md                       # Simplified Chinese / English
├── GUIDE.md / MAINTAINING.md / CHANGELOG.md / IMPLEMENTATION.md
├── GLASS_HOUSE_AUDIT.md / SHAPE_BENCH.md          # 1.0 measurements/audits (historical)
├── LICENSE / THIRD_PARTY_NOTICES.md
├── benchmarks/                                    # 1.0 raw data and reproduction notes; 1.1 data is in sibling benchmark-suite/results/v1.1
├── dist/Starbeam-1.1.jar + Starbeam-1.0.jar(historical) + SHA256SUMS.txt  # 1.1 release jar (379,063 B; SHA256 846359A1…B929)
├── docs/                                          # design/ADRs: 10 (1.1 architecture), 11 (migration/plan), ADR-010; 00–07 are 1.0-era history
├── tools/rcon.py                                  # local RCON helper (credentials from env only)
├── starbeam-engine/                               # pure Java 17 engine (1.1 tree-free page topology/flood, archive, runtime, bench)
├── starbeam-paper/                                # Paper plugin: regions/events/API/viz/audit/tracking/i18n/SyncCoalescer
├── starbeam-core/ starbeam-seal/ starbeam-reference/   # early contracts and reference implementation (legacy)
└── pom.xml
```

```bash
# Requires JDK 17 and Maven; the first build downloads dependencies from public repositories
mvn -o test                                    # 135 tests: core 9 + reference 12 + engine 93 + paper 21
mvn -o -q clean package                        # clean build; -> dist/Starbeam-1.1.jar (same source; timestamps may change the hash)
```

- **Current version 1.1** (2026-12-21; `plugin.yml` and all pom modules = 1.1; `dist/Starbeam-1.1.jar` is 379,063 B with SHA256 `846359a1c0918cf4ee2d899b99d0c861f2890c0c4e469670031b53860449b929`; `dist/Starbeam-1.0.jar` is kept as the historical 1.0 artifact; `SHA256SUMS.txt` lists both).
- Design/migration/measurement register: [docs/10](docs/10-v1.1-architecture.md), [ADR-010](docs/adr/ADR-010-tree-free-flood-v1.1.md), [docs/11](docs/11-v1.1-migration-and-plan.md); 1.1 engine measurements [PERF.md](../benchmark-suite/results/v1.1/PERF.md), live smoke [REPORT.md](../benchmark-suite/results/v1.1/live-smoke/REPORT.md), geometry [PAGE_TOPOLOGY.md](../benchmark-suite/results/v1.1/PAGE_TOPOLOGY.md) (sibling `benchmark-suite/`, outside this repository).
- Release/version flow: [MAINTAINING.md](MAINTAINING.md); change log: [CHANGELOG.md](CHANGELOG.md).
- Contributing: [CONTRIBUTING.md](CONTRIBUTING.md); security: [SECURITY.md](SECURITY.md).
- CI: `.github/workflows/ci.yml` runs `mvn -B test` on push/PR and uploads the built plugin jar.

Standalone benchmarks (classpath separator `;` on Windows, `:` on Linux/macOS):

```bash
java -Xmx2G -cp 'starbeam-engine/target/classes:starbeam-core/target/classes' dev.starbeam.engine.bench.EngineBench 200 3
java -Xmx3G -cp 'starbeam-engine/target/classes:starbeam-core/target/classes' dev.starbeam.engine.bench.ShapeBench benchmarks/shape-bench.csv
```

The 1.1 `EngineBench` output now includes `splitAttempts/splits/merges/floodRuns/floodVisitedCells/floodVisitedPages/floodBulkComponents/pagesRebuilt/bDirtyGroups`; `ShapeBench` is still the 19-shape + merge single-block flow (rerunnable with 1.1 code; the checked-in `benchmarks/shape-bench.*` files are 1.0 data).

---

## License and third-party notices

- Starbeam source and documentation are licensed under **GNU GPL v3.0 or later** (`GPL-3.0-or-later`); see [LICENSE](LICENSE). Copyright (C) 2026 Tenfrend_b and Starbeam contributors.
- Rationale: Paper / Paper API are GPL-3.0; CoreProtect is Artistic-2.0 and BentoBox is EPL-2.0. The latter two are optional compile-time `provided` integrations, neither bundled nor modified, which is compatible with GPL-3.0-or-later use.
- No third-party jars are bundled. Maven resolves dependencies from [PaperMC](https://repo.papermc.io/repository/maven-public/), [CodeMC BentoBox](https://repo.codemc.io/repository/bentoboxworld/) and [PlayPro CoreProtect](https://maven.playpro.com).
- Full third-party components, licence links, the AirRide particle convention and space-mod audit references are in [THIRD_PARTY_NOTICES.md](THIRD_PARTY_NOTICES.md). BentoBox, BSkyBlock, CoreProtect, Paper, FAWE, WorldEdit, PlaceholderAPI, LuckPerms, Vault, EssentialsX, Chunky, spark, Oxygen System, Cosmonautics, Towny, GriefPrevention, Lands, Residence, Slimefun and AirRide are names of their respective authors/projects; Starbeam is not affiliated with or endorsed by them.
- The space-mod comparison is based on a static audit of public source; no code was copied or relicensed. Fixed commits and source references are in [docs/space-mod-algorithm-audit.md](docs/space-mod-algorithm-audit.md).

---

## Feedback and discussion

- For questions, reproducible configs/logs, documentation fixes or code changes, open an Issue or Pull Request; please read [CONTRIBUTING.md](CONTRIBUTING.md) first.
- For security issues, report privately per [SECURITY.md](SECURITY.md); do not open a public Issue with exploit details.
- Author: Tenfrend_b. Current version **1.1** (2026-12-21).
