[简体中文](README.md) | **English**

# Starbeam

[![License: GPL v3](https://img.shields.io/badge/License-GPLv3-blue.svg)](LICENSE)
[![Paper](https://img.shields.io/badge/Paper-1.20.1-2b6cb0.svg)](https://papermc.io/)
[![Java](https://img.shields.io/badge/Java-17-orange.svg)](https://adoptium.net/)
[![Version](https://img.shields.io/badge/version-1.1-2f855a.svg)](CHANGELOG.en.md)

**A real-time maintenance and verdict engine for ultra-large-span airtight structures**

---

Starbeam is a real-time maintenance and verdict engine for **ultra-large-span airtight structures** across the Minecraft ecosystem, with Paper as its primary target: it combines a **resident StarMap with dynamic air groups** to maintain an entire world region through single-block incremental updates, answer **whether the air at any coordinate is fully enclosed**, and give other plugins query, region management, takeover classification, visualisation, audit and performance-tracking capabilities. It pursues both large span and high performance: a cube-shaped shell with an edge length of 200 blocks holds 7,762,392 cells of sealed air and needs only 2,197 16³ pages and 2,197 page-local blocks to maintain.

**For local single-cell edits to an airtight structure, the engine completes incremental analysis at millisecond-to-sub-millisecond speed.** When a player places or breaks a block, the event bridge hands the change to the incremental engine on the next tick. Only the affected page-local ownership blocks and groups are updated, recomputing group membership, the open-boundary verdict and the `SEALED` / `OPEN` state without a full rescan. In the `shell200` pure-engine probe, interior single-cell placement/removal has p50 0.043 / 0.011 ms, and closing a doorway to split a large group has p50 2.85 ms (n=9, p95 3.57 ms; a 10-repeat stress series gives 1.35 ms). These are engine-side times and exclude server tick scheduling, event-bridge coalescing and network latency; true splits, large merges and batch operations are costed below. Queries read the latest published state through the revision/epoch freshness gate; until caught up they return `PENDING`, never a stale `SEALED`.

The question it answers is “**which air in this region belongs to which sealed group, and is that group airtight right now?**” Buildings can be added block by block, opened, blown up, demolished or redecorated; Starbeam keeps the index current and returns answers with explicit freshness semantics.

Starbeam’s core idea is to **maintain an airtightness structure**: first find regions that can become airtight structures, then verify and maintain them over time. The cost of a verdict is spread across every modification of the structure, so results from earlier computations are reused and inherited by later edits. The current 1.1 engine maintains groups through 16³ pages, page-local blocks and a block-graph flood. A fast check handles single-cell non-splitting deletions. Incremental block updates handle additions and merges of sealed air. The open boundary is materialised on demand. Heavy work runs on one single-writer worker per region, while the event bridge coalesces positions during backlog and submits one final diff once the region is quiescent.

## Contents

- [How it works](#how-it-works)
- [Where Starbeam fits best: worlds whose StarMap is mostly empty](#where-starbeam-fits-best-worlds-whose-starmap-is-mostly-empty)
- [Features](#features)
- [Quick start](#quick-start)
- [Large-span and high-performance measurements](#large-span-and-high-performance-measurements)
- [Comparison with space-mod airtightness and oxygen algorithms](#comparison-with-space-mod-airtightness-and-oxygen-algorithms)
- [Complementary Paper-ecosystem gameplay](#complementary-paper-ecosystem-gameplay)
- [Structural characteristics and difficult cases](#structural-characteristics-and-difficult-cases)
- [Current limitations and boundaries](#current-limitations-and-boundaries)
- [Changelog](#changelog)
- [Repository layout, build and tests](#repository-layout-build-and-tests)
- [Documentation map](#documentation-map)
- [License and third-party notices](#license-and-third-party-notices)
- [Feedback and discussion](#feedback-and-discussion)
- [A note from the author](#a-note-from-the-author)
- [Acknowledgements](#acknowledgements)

---

## How it works

In skyblock, space-station and submarine gameplay, “is this room sealed?” is a global connectivity question that keeps changing. Players edit blocks one at a time, and every edit can change which air belongs to which region. A region can contain many disconnected rooms, ducts and cavities, and the server needs an answer at any position at any time.

Starbeam’s core idea is to **maintain an airtightness structure**. It first finds regions that can become airtight structures, then verifies and maintains them over time. The cost of a verdict is spread across every modification of the structure, and results from earlier computations are reused and inherited by later edits.

### Why large span

A cube-shaped shell with an edge length of 200 blocks contains 7,762,392 cells of sealed air. Organised into 16³ pages, it takes only 2,197 pages and 2,197 page-local blocks (one single-cavity component per page): each page-local connected component is an ownership unit, a block points at its group, and a group owns a list of blocks. Placing or removing one block inside the room has a single-operation p50 of 0.043 ms and 0.011 ms; closing a doorway to split the large group has a p50 of 2.85 ms. A large-span structure can stay resident in memory; non-splitting single-cell edits update only local pages and blocks, while true splits and large merges repartition affected pages and traverse the whole block graph. Answers for the whole region are published with each revision.

Starbeam’s detection and maintenance flow:

1. **Classification**: every block is `PASSABLE` or `BARRIER`. The server policy decides, or an external `BlockStateOracle` takes over.
2. **Star closure, groups and boundary**: a passable cell with a barrier in all six directions **±X, ±Y, ±Z** is an **A cell**, also called **star-closed air**. Six-connected components of A form **groups**. A cell face-adjacent to any A cell of a group, but not in the group itself, is a **B cell** of that group — its boundary cell. A B cell may be a barrier or a passable cell. When every B cell of a group is a barrier the group is **SEALED**; if any B cell is passable it is **OPEN**.
3. **16³ pages and ownership blocks**: each region is split into 16³ pages aligned with the StarMap and `AIndex`. The A cells of every non-empty page are partitioned into **ownership blocks**, its 6-connected local components. An A cell points at its block, a block points at its group, and a group owns a list of blocks. Groups with fewer than 512 A cells use an exact cell-level BFS.
4. **A−: large-group splits**: remove the deleted cell. For a single-cell deletion with a non-empty remaining group, a 26-neighbour 3×3×3 shell witness – **fast negation** – is checked first. If the witness holds, page re-partitioning and the block-graph flood are skipped. Otherwise only pages that lost A cells are re-partitioned, then a **block-graph flood** starts from surviving blocks adjacent to the removed cells. If all seeds connect in the block graph, the flood stops early; otherwise visited blocks are bucketed by component and their owners are re-pointed. `-Dstarbeam.engine.fastNegation=false` disables fast negation; it is on by default.
5. **A+ additions and merges**: new A cells extend or merge page-local ownership blocks through an incremental page union-find; new blocks create groups or join adjacent groups. A merge splices block lists and re-points absorbed blocks. A mixed batch runs all A− first and all A+ second inside one synchronous `apply`; the final partition equals the 6-connected components of the final A and is cross-checked against a cell-level BFS oracle.
6. **Lazy exact B**: neither A− nor A+ scans B or builds boundaries. The verdict comes from each A cell’s contribution `c(p)` to the open boundary and per-group `openValid/openFlag` caches. `apply` only invalidates affected caches and returns `bDirtyGroups`. The full B is materialised only by `boundaryOf(g)`, archives or audits.
7. **Single writer and deferred coalescing**: each region has one single-writer worker and a bounded queue. Events, CoreProtect and external notifications all follow the path “read the real world on the next tick, compare with the StarMap, submit only classification flips”. While a region is backlogged or rebuilding, the bridge keeps affected positions in `SyncCoalescer` and merges repeated coordinates. Once the region is quiescent again, it reads the final world once and submits one final diff. Queries pass revision and epoch freshness checks, so `PENDING` is never treated as `SEALED`.
8. **Regions**: a region is a world-coordinate box with independent X/Y/Z extents, 16–1024. With `regions.mode: islands`, every live BentoBox/BSkyBlock island gets an independent StarMap; groups, workers and archives are isolated.

---

## Where Starbeam fits best: worlds whose StarMap is mostly empty

From the StarMap’s point of view, Starbeam’s ideal environment is a region where **almost every cell is `PASSABLE` and barriers and A cells are sparse**. Skyblock worlds, bases built in open air and space stations are the most direct form. A world with stable terrain works too: if the main surface blocks are classified as `PASSABLE` through `barrier-list`, `passable-list` or `BlockStateOracle`, the StarMap is still mostly empty and the same performance applies.

What matters is the **distribution of the StarMap itself**. As long as most blocks are `PASSABLE` and barriers are few, it makes no difference whether the terrain is void, water or passable lunar rock. The geometry probe covers the 17 official benchmark shapes: 3,137 non-empty pages, of which 3,136 are single-cavity pages – 99.968% of pages and 99.994% of A cells. Of the 1,435 partial and edge pages, 1,434 are single-cavity (the only exception is one two-component dumbbell page with 611 A cells); together they contribute 30.73% of A cells. In the official 208³-placement page-topology probe, a cube-shaped shell with an edge length of 200 blocks compressed 7,762,392 A cells into 2,197 page-level component nodes and 6,084 deduplicated page-graph edges (the raw cross-page A–A adjacency count is 1,411,344 pairs). See [PAGE_TOPOLOGY.md](benchmark-suite/results/v1.1/PAGE_TOPOLOGY.en.md).

If most surface blocks are classified as `BARRIER`, or a large part of the StarMap is dense barrier and mixed pages, the same detection still works, but its performance profile changes:

- The initial map is no longer nearly empty; the initial scan needs to process existing terrain, mixed pages and barrier extremes, raising cold-start, `.sbm` size, memory and chunk-loading costs.
- Terrain can form many pre-existing barriers, passable structures, caves, overhangs and cavities; A cells, groups and candidate rays come from terrain as well as buildings, and group counts and invalidation patterns change.
- Candidate ray pruning, page fast paths and locality assumptions become less profitable on dense barrier terrain. Pages with more than eight local components push the block graph towards cell count, and per-edit cost depends more on pre-existing star closure and connectivity.
- Current project data comes from skyblock-like worlds and geometry benchmarks; dense barrier terrain has no dedicated benchmark yet.

Before using Starbeam on dense barrier terrain, measure real cost with `/starbeam perf`, `/starbeam glass` or equivalent audits and region logs; then shrink regions, choose lazy or preload policies, pre-generate chunks, and make the terrain’s barrier or passable intent explicit through policy or an oracle.

---

## Features

### For servers and players

- **Ultra-large-span structures**: each region axis spans 16–1024; a single group can contain millions of A cells. A cube-shaped shell with an edge length of 200 blocks holds 7,762,392 A cells and is maintained incrementally through 16³ pages, ownership blocks and the block graph. Block-by-block building, edits, openings and whole-batch changes all use the same maintenance path.
- **Query states**: `SEALED` / `OPEN` / `PENDING` / `UNAVAILABLE`. `PENDING` means data is not ready and is not a safety verdict. It is a runtime lifecycle state; the engine’s `isOpen` is always exactly SEALED or OPEN.
- **Independent maps per island**: `regions.mode: islands` creates a region for each live BentoBox island; `multi` and `regions.list` define explicit regions. Blocks route by world coordinate; `owner` and `islandId` are metadata for binding, queries and load policy, and the algorithm never reads who caused an edit.
- **Adjustable extents**: each region’s X/Y/Z can shrink independently to multiples of 16, up to 1024. `auto-size` covers the BentoBox protection range; a region closer to the real build area means less scanning and memory.
- **Layout validation**: at startup and after BentoBox `CREATED`, `RESETTED` or `RANGE_CHANGE`, every island map must fully contain its protection range and all regions must be pairwise disjoint. Violations print `Starbeam FATAL` with a reason and shut the server down.
- **Load and unload on demand**: `preload` loads everything; `preload-owners` loads specified island owners at startup when `preload:false`; the rest stay UNLOADED until a command or API needs them. `unload` saves `.sbm` and the group archive, then releases map, engine, groups and worker. UNLOADED regions skip events and rebuild from the real world when loaded.
- **Policy modes**: `passable-list` treats air and `extra-passable` as passable and everything else as barrier; `barrier-list` treats only listed materials as barrier and everything else as passable. For example, `[GLASS]` recognises only full colourless glass as barrier.
- **Same-class replacement**: PASSABLE→PASSABLE or BARRIER→BARRIER submits no runtime batch and touches no group. Per-edit tracking records `same-class` with zero engine time.
- **Takeover mode**: once a `BlockStateOracle` is registered, Starbeam asks the oracle for every world coordinate and material on event sync, command/API edits and full rescans. A same-class answer means zero engine update; registration or unregistration triggers a rescan of loaded regions.
- **Deferred coalescing and consistency**: while the worker is backlogged or not ready, the bridge keeps affected positions in `SyncCoalescer` and merges later events for the same coordinate. Once the region is quiescent again, it reads the final world once and submits one final diff. `runtime.coalesce-window-ms`, default 250 ms, is a soft diagnostic window: it never drops positions or forces a stale diff. Pending positions are discarded only on region unload or terminal failure, and rejected submissions are retried on the next tick. Deferred flushes are scheduled by `FlushPolicy` with at least a 1-tick delay and back off 1→2→5→10 ticks.
- **Safe diagnostics**: `/starbeam status` and `/starbeam regions` do not grab the engine lock while the worker is busy; they return snapshots and defer engine statistics. `/starbeam audit` and `auditdeep` run asynchronously and never block the main thread. Use `/starbeam runtime` for high-frequency monitoring.
- **Group visualisation**: `/starbeam viz [radius] [seconds] [ghost]` places one stable white `END_ROD` particle at each A cell’s **block centre**, refreshed every 3 seconds and sent only to nearby players with `starbeam.admin`. The `ghost` mode marks physically enclosed non-A ghost air with red `REDSTONE`.
- **Glass-house audit**: `/starbeam glass [radius]` runs an independent flood fill for the physically enclosed interior of the glass bounding box and compares it cell by cell with A, reporting ghost air, A cells that are not physically enclosed, and sample coordinates.
- **Per-edit performance tracking**: `diagnostics.track-player` records each placement and break of the target player, including main-thread `sync_ms`, worker `engine_ms`, toggles, A, group count, `fastNegated`/`fastNegationMisses`, `owner*` block re-ownership counters, `scanNanos`/`mutateNanos`, `splits/merges/floodRuns/floodVisitedCells/pagesRebuilt/bDirtyGroups` and more. It provides rolling p50/p95/p99, slow-outlier logs and CSV export. `/starbeam runtime` also shows coalescing statistics.
- **Localisation**: editable `zh-CN`, `zh-TW` and `en` language files. Priority is the `STARBEAM_LANG` environment variable, then `-Dstarbeam.lang`, then config `language`.

### For plugin developers

- **Public API**: `StarbeamAPI` is registered through Bukkit ServicesManager and provides `query/verdict/isSealed/groupAt/groups/regions/regionAt/regionsOwnedBy/loadRegion/unloadRegion/registerBlockStateOracle*/notifyBlockChanged(s)/awaitCurrent/requestResync`.
- **Query data**: `GroupInfo(regionId, id, verdict, size)`; `SealQueryResult` provides `groupsTouching`, the ids of groups touched by a non-A passable cell; the engine’s `SealQueryResult.Current` uses an opaque representative cell `firstCell`. `PENDING` reasons remain the existing set such as `STALE_REVISION`; `TOPOLOGY_PENDING` and `BOUNDARY_PENDING` are design options that are not enabled.
- **Archives**: the `.sbm` v2 binary StarMap archive and an independent **group archive v2**, `#STARBEAM-GROUP-ARCHIVE v2`. The group archive stores A members, page-topology records, canonical `EDGE` records and an optional B section, bound to epoch, policy, world, origin and size. Writes are atomic, reads are strictly validated, warm-load is supported, shutdown saves automatically, and variable X/Y/Z sizes are supported.
- **Event inputs**: Bukkit block events, the CoreProtect pre-log bridge and external notifications. After FAWE/WorldEdit, async batch tools or custom mechanics change the world, call `notifyBlockChanged(s)` with the affected coordinates.
- **Shared bridge module**: `starbeam-bridge` provides `SyncCoalescer`, `FlushPolicy` and `WorldKey`, shared by the Paper plugin, the headless `starbeam-standalone` host and every platform adapter.
- **Shared service layer and multiple platforms**: `starbeam-platform` provides multi-region management and routing, region configuration, the full block-event bridge, takeover oracle, full command service, group archive v2 and `.sbm`, audits, per-edit performance tracking, i18n, glass-house audit and visualisation data. Sponge, Fabric, Forge and NeoForge adapters integrate it fully; the Bukkit family exposes the same feature set through the Paper plugin. External mods/plugins use each platform's `StarbeamAPI` or platform API to register oracles, query, notify and inspect takeover status.
- **Docs and tests**: architecture in [docs/10](docs/10-v1.1-architecture.en.md), [docs/12](docs/12-round2-algorithms.en.md) and [ADR-010](docs/adr/ADR-010-tree-free-flood-v1.1.en.md); usage and integration in [GUIDE.md](GUIDE.en.md); implementation in [IMPLEMENTATION.md](IMPLEMENTATION.en.md); maintenance and release flow in [MAINTAINING.md](MAINTAINING.en.md). The repository has **213** automated tests.

---

## Quick start

### Installation

1. Download [dist/Starbeam-1.1.jar](dist/Starbeam-1.1.jar), **422,399 B**, SHA256 `68C26293018AEC5240709F4DAACE26B4DF84FEE5ED94EFACCAA2B2F3D39DFB8D`. Builds are also available from Releases, or build it yourself. `dist/SHA256SUMS.txt` lists the release artifacts.
2. Put it in the Paper 1.20.1 server’s `plugins/` and remove old `Starbeam-*.jar` files so only one version loads.
3. Start once to generate `plugins/Starbeam/config.yml` and `plugins/Starbeam/lang/{zh-CN,zh-TW,en}.yml`. `runtime.coalesce-window-ms` defaults to 250 in the `runtime:` section.
4. Use `/starbeam regions`, `/starbeam at <x y z>` and `/starbeam api` to inspect the runtime; the full command reference is in [GUIDE.md](GUIDE.en.md).

Back up `plugins/Starbeam/starmap/` and `plugins/Starbeam/group-archive/` before upgrading. The current group archive format is v2, and `.sbm` v2 StarMap archives remain loadable. Older group archive v1 must be rebuilt from `.sbm` or the real world. See [GUIDE.md](GUIDE.en.md) for the full compatibility notes.

### Minimal config example

Skyblock, one map per island, only full glass is barrier:

```yaml
language: zh-CN
regions:
  mode: islands
  size-x: 256
  size-y: 256
  size-z: 256
  auto-size: true
  preload: false
  preload-owners: []        # island owner UUIDs to preload at startup
runtime:
  coalesce-window-ms: 250   # soft window and diagnostic threshold; never drops pending or forces a stale diff
policy:
  mode: barrier-list
  barrier-list: [GLASS]
```

### Admin commands

```text
/starbeam status | groups [limit] | at <x> <y> <z>
/starbeam set <x> <y> <z> <material> | break <x> <y> <z>
/starbeam build <room5|room9|two|s1|clear> | selftest
/starbeam audit | auditdeep | reload
/starbeam runtime [pause|resume]
/starbeam regions | region list|info|load|unload|reload|loadall|unloadall|create|remove ...
/starbeam oracle [status|stats|demo on|demo off|clear]
/starbeam notify <x> <y> <z>
/starbeam perf [report|csv|reset|on|off|track <player>]
/starbeam viz [radius] [seconds] [ghost] | viz stop
/starbeam glass [radius] | glass <x> <y> <z> [radius]
/starbeam save | archivecheck | archiveload | sbm-save | sbm-verify | sbm-load | sbm-info
/starbeam api [x y z] | island | bench [side] [cycles] | help
```

`selftest` assumes the test area is inside a loaded region and starts with `A=0, groups=0`; running it in a region that already has a glass house fails because the initial A count is non-zero. `status` and `regions` are safe to call at any time; `audit` and `auditdeep` answer asynchronously. `set`, `break`, `build` and `clear` are admin test tools. For on-site acceptance, use `/starbeam glass`, `/starbeam viz`, `/starbeam at` and `/starbeam groups`.

### Requirements and compatibility

- **Primary target**: Paper, current version **1.1**; Paper 1.20.1 is the main verification baseline on Java 17.
- **Bukkit-family distribution**: one universal Bukkit-family jar per MC version covers Paper, Spigot, Bukkit, Purpur and Folia; on Folia, world reads and writes are routed to the owning region thread, and the full flow has been verified on a live Folia server.
- **Other platform distributions**: Sponge, Fabric, Forge and NeoForge have separate adapters that share the pure-Java engine and the full `starbeam-platform` service layer with Paper: multi-region support, full command set, group archive and `.sbm`, audits, per-edit performance tracking, takeover mode and visualisation. Platform differences are limited to host glue: world access, events, scheduling, command delivery and particles. Paper-only BentoBox/CoreProtect/`island` integrations do not apply to other platforms.
- **MC versions**: 1.20.1, 1.20.4, 1.20.6, 26.1.x (built as 26.1.2), 26.2 and 26.3 are supported; 1.21.x is not included for now. Java requirements: 17 for 1.20.1/1.20.4, 21 for 1.20.6, 25 for 26.x. See [dist/PLATFORMS.md](dist/PLATFORMS.en.md) for the platform/version matrix, jars and verification scope.
- Optional integrations: BentoBox/BSkyBlock for per-island binding and CoreProtect CE as an extra event source. Both are compile-time `provided` dependencies and are not bundled in the jar.
- Archives: group archive v2 and `.sbm` v2 are the current formats. Older v1 group archives are rejected explicitly and must be rebuilt from `.sbm` or the real world; no offline v1→v2 migration tool exists. Group ids are reassigned after changes and are not stable across revisions.
- Regions are axis-aligned world-coordinate boxes; connected space across a region boundary is not merged into one group.
- **Live verification scope**: Paper 1.20.1, Folia 1.20.1, Sponge 1.20.6, Fabric 1.20.1, Forge 1.20.1 and all six NeoForge versions have live server verification; remaining platforms/versions have compile, unit-test and structure verification. See [dist/PLATFORMS.md](dist/PLATFORMS.en.md).

---

## Large-span and high-performance measurements

> Quick reference: [ROUND2_PERF_SUMMARY.md](benchmark-suite/results/v1.1/ROUND2_PERF_SUMMARY.en.md). Full reports: [ROUND2_BENCH.md](benchmark-suite/results/v1.1/ROUND2_BENCH.en.md) and [SCENARIOS.md](benchmark-suite/results/v1.1/SCENARIOS.en.md). Boundaries: [DEGRADATION.md](benchmark-suite/results/v1.1/DEGRADATION.en.md). Algorithms: [docs/12-round2-algorithms.md](docs/12-round2-algorithms.en.md). **Data reliability audit (number checks, definitions and provenance, 2026-12-22): [PERF_DATA_AUDIT.md](benchmark-suite/results/v1.1/PERF_DATA_AUDIT.en.md).**

**How to read the tables**: **p50 / p95 / p99 are the time of a single player placement or break** in milliseconds; **total time is the cumulative flow time of n operations, not one stall**. For block-by-block flows, the per-operation mean equals total time divided by n. Whole-batch operations are labelled separately, one row per complete batch; total time corresponds to n batches or n steps. Figures below are pure-Java engine probe measurements of the final engine, `SealEngine.java` SHA256 `31E58568…D206`, with the official 17-shape placement. `shell200` is a cube-shaped shell with an edge length of 200 blocks, using a 208³ domain, 2,197 pages and 2,197 page-local blocks (one single-cavity component per page), A=7,762,392, one group. Runs were on a shared machine; see the reports for sample counts and load. `verify` and oracle checks are excluded from timings.

### Scale and single-operation costs

A cube-shaped shell with an edge length of 200 blocks holds 7,762,392 A cells. Starbeam maintains it with 2,197 16³ pages and 2,197 ownership blocks: each page-local connected component is an ownership unit, a block points at its group, and a group owns a list of blocks. Ordinary single-cell edits inside the room have a single-operation p50 of 0.043 ms and 0.011 ms; closing a doorway to split the large group has a single-operation p50 of 2.85 ms (n=9; a 10-repeat stress series gives 1.35 ms); a batch 3×3 single-pipe cross-section cut (stress ×40) has a p50 of 0.116 ms, while closing a 1×1 doorway at the `manifold_cut3` cross-section has a p50 of 0.184 ms. A large-span structure stays resident in memory; non-splitting single-cell edits update only local pages and blocks, while true splits and large merges repartition affected pages and traverse the whole block graph (one `shell200` door close visits about 7.72M cells over 2,197 pages). Previous results are still reused and inherited by later operations. During a true split, the block-graph flood traverses 2,366 bulk components in the split state (2,028 single-cavity pages + 169 two-component pages × 2); that is a traversal count, not the baseline ownership-block count.

### Per-player operations

Each row below is the time of one player placement or break; for block-by-block flows, n is the number of steps, p50/p95/p99 are per-step times, and total time is the cumulative time of the whole flow.

| Operation | n | Single-operation p50 / p95 / p99 | Total |
|---|---:|---|---:|
| Place one block inside the room, A−1 | 3 | **0.043 / 0.085 / 0.085 ms** | 0.146 ms |
| Remove one block inside the room, A+1 | 3 | **0.011 / 0.028 / 0.028 ms** | 0.042 ms |
| Break one block in the outer shell | 3 | **1.61 / 2.45 / 2.45 ms** | 5.55 ms |
| Put the removed block back | 3 | **0.198 / 0.214 / 0.214 ms** | 0.60 ms |
| Close a doorway, one A− causing a large-group split | 9 | **2.85 / 3.57 / 3.57 ms** | 23.88 ms |
| Open a doorway, one A+ causing two large groups to merge | 9 | **0.108 / 1.09 / 1.09 ms** | 1.97 ms |
| Build a whole partition wall block by block, 39,204 steps | 39,204 | **0.0259 / 0.0524 / 0.1112 ms** | 1,579 ms |
| Dismantle a whole partition wall block by block, 39,204 steps | 39,204 | **0.0079 / 0.0144 / 0.0527 ms** | 526.6 ms |
| Place blocks at random inside the group: 32³ box, 1,500 steps | 1,500 | **0.0036 / 0.0124 / 0.0207 ms** | 7.28 ms |
| Place blocks at random inside the group: 64³ shell, 600 steps | 600 | **0.0083 / 0.0168 / 0.0279 ms** | 6.19 ms |
| Build a shell block by block `shell64`, 23,064 steps | 23,064 | **0.0032 / 0.0232 / 0.0343 ms** | 135.8 ms |
| Dismantle a shell block by block `shell64`, 23,064 steps | 23,064 | **0.0016 / 0.2267 / 0.3340 ms** | 748.4 ms |

Notes: the 39,204 steps of the block-by-block partition wall correspond to one partition wall in the cube-shaped shell with an edge length of 200 blocks. Fast negation hit 39,035/39,204 steps in the ordered build and triggered 169 block-graph floods. “Place blocks at random inside the group” means repeatedly placing and removing single cells at random within an already formed group. `shell64` block-by-block shell build/dismantle uses existing data; block-by-block creation and teardown of the 200-block shell are in the next section.

### Whole-batch operations

Each row is one complete batch operation; p50/p95/p99 are per-batch times, and total time is the cumulative time of n batches.

| Operation | n | Single-batch p50 / p95 / p99 | Total |
|---|---:|---|---:|
| Build a whole partition wall in one batch, 39,204 cells | 5 | 1,227 / 1,330 / 1,330 ms | 5,641 ms |
| Dismantle a whole partition wall in one batch, 39,204 cells | 6 | 68.4 / 106.2 / 106.2 ms | 448.3 ms |
| Restore a whole wall, A+39,204 merge | 6 | 30.2 / 37.1 / 37.1 ms | 190.1 ms |
| Cut one pipe cross-section `manifold_cut3` | 40 | **0.116 / 0.223 / 1.16 ms** | 6.04 ms |
| Cut a whole pipe-grid face ×100 | 100 | **2.71 / 5.28 / 6.06 ms** | 321.8 ms |

Notes: whole-wall batch build/dismantle and wall restore use the 200-block shell. During the official-placement full run, other benchmarks ran concurrently on the same machine, so the 1,227 ms p50 for a one-batch whole partition wall is high; see `bench-round2/ROUND2_NEW_TABLES.md` for per-shape percentiles and methodology. The pipe cross-section and pipe-grid rows are repeated stress measurements on `manifold_cut3` and `pipegrid`.

### Creation and teardown

| Flow | n | Single-operation p50 / p95 / p99 | Total | Result and checks |
|---|---:|---|---:|---|
| One-shot initial creation: build the full index from the complete world or map, `rebuildIndexFromMap` | 2 | **662.40 / 725.34 / 725.34 ms** | 1,387.74 ms | A=7,762,392, 1 group; `verify` and oracle both pass |
| Block-by-block initial creation: place 235,224 barrier blocks one at a time from an all-PASSABLE empty map | 235,224 | **0.0119 / 0.0720 / 0.1144 ms** | 5,590.00 ms | A=7,762,392, 1 group; `verify` and oracle both pass; 0 floods, 0 splits, 117,018 merges |
| Batch teardown: remove all 235,224 barrier blocks of the shell in one call | 3 | 22,135.64 / 24,236.59 / 24,236.59 ms | 64,200.54 ms | A=0, 0 groups; `verify` and oracle both pass; 0 floods |
| Block-by-block teardown: remove the shell’s 235,224 barrier blocks one at a time | 235,224 | **0.0280 / 1.9958 / 3.0795 ms** | 111,875.11 ms | A=0, 0 groups; `verify` and oracle both pass; 115,285 floods, 590,941 pages rebuilt |

Notes: total time is the sum of per-step or per-run `applyChanges` times; p50/p95/p99 is what a player feels per single operation. One-shot initial creation measures building the index from an existing complete map; block-by-block initial creation measures building the shell one cell at a time from an empty map. Batch teardown is one large operation and should not be read as a per-block latency. Creation and teardown use pure-engine `applyChanges` wall time and exclude `verify`, oracle, `map_fill` and preparing the complete room; this differs from a full Paper live flow. Detailed source: [SHELL200_LIFECYCLE.md](benchmark-suite/results/v1.1/bench-round2/SHELL200_LIFECYCLE.en.md).

- The main one-shot initial creation row uses the Round 2 final canonical value with n=2. The idle retest in this round with n=3 gives p50 520.88 ms and total 1,540.76 ms; the difference comes from machine load. Both pass `verify` and the oracle.
- Block-by-block initial creation has a mean of 23.77 µs per step, minimum 0.0007 ms and maximum 7.3858 ms. A at 25% / 50% / 75% is 778,159 / 2,252,889 / 4,171,825. The 5,590.00 ms is the pure `applyChanges` wall sum; `BatchResult.nanos` totals 5,545.42 ms. The loop wall clock of 6,851.87 ms, including per-step CSV and `aCount` probe overhead, is not treated as engine time.
- Batch teardown ran three times: 17,828.31 / 22,135.64 / 24,236.59 ms. Each run starts from a complete room and excludes preparing that complete room, about 1.85–2.30 s. It is an expensive whole-batch operation, clearly faster than block-by-block teardown, but still far slower than initial creation.
- Block-by-block teardown has a mean of 0.4756 ms per step, minimum 0.0028 ms and maximum 21.5238 ms. Every step is one player block removal; the heavy tail comes from 115,285 floods, about 834 million cell visits and 590,941 rebuilt pages. The 111,875.11 ms is the pure `applyChanges` wall sum and `BatchResult.nanos` totals 111,601.37 ms; the loop wall clock of 116,960.00 ms including probe overhead is not used. The total is high because all 7,762,392 A cells are emptied block by block.
- Supplementary: batch initial creation places all 235,224 barrier blocks from an all-PASSABLE empty map in one `applyChanges`. With n=2 the runs took 11,406.43 / 25,046.05 ms, total 36,452.49 ms and 2.2× variation. It is far slower than block-by-block creation and is not recommended, so the primary creation figures are one-shot initial creation and block-by-block initial creation.

### Other shapes and the headless host

| Scenario | Result |
|---|---|
| One-shot initial creation `shell64` / `shell128` | p50 **14.05 / 120.4 ms**; total 28.5 / 246.2 ms, n=2 |
| `sphere200` block-by-block build | total **619.3 ms** |
| `torus_200_r32` block-by-block build | total **136.8 ms** |
| `sqring_200_r32` block-by-block build | total **86.9 ms** |
| `grape_medium` per-block neck cut | total **12.37 ms** |
| standalone R512 torus, open-world thin-shell one-shot initial creation | end-to-end **1,216 ms** |
| standalone R512 two-section cut / restore | engine **269.2 / 28.4 ms** |
| standalone 17-shape `build_batch`: `shell64 / 128 / 200` | end-to-end **1,268 / 3,550 / 13,483 ms** |

### Reading the numbers

- **Single player operations** sit in the millisecond to sub-millisecond range (all `shell200`, official 208³ placement, unless noted): interior single-cell placement p50 0.043 ms, removal 0.011 ms, doorway close (one A− true split) 2.85 ms (n=9, p95 3.57 ms; a 10-repeat stress series gives 1.35 ms), and per-step block-by-block partition wall build p50 0.026 ms (n=39,204). Fast negation covers 39,035/39,204 ordered steps (99.57%); the remaining 169 steps use the exact block-graph flood; the random-order hit rate is 34,234/39,204 (87.32%).
- **Building a whole partition wall in one batch** is one batch operation: it registers and star-closure-checks 39,204 edits one by one. Path B’s `TwoLevelBench` (old 1024³ placement, not the official 208³ data) gives a 438.9 ms median (three runs 514/439/367 ms), of which about 328 ms is placement scanning, 38 ms state mutation and 20 ms block-graph flood; **placement scanning dominates the whole-wall path**. In the final official 208³ full run, one-batch whole partition wall build has p50 1,227 ms (n=5; load-affected, fastest rep 634 ms; same-run repeated stress p50 430 ms), while block-by-block building of the same wall takes 1,579 ms cumulative with a per-step p50 of 0.026 ms.
- **A+ paths** are cheap for merges and whole-wall restores: doorway open 0.108 ms, wall restore 30.2 ms (`stress_shell200_wall_restore`, n=6), single-cell A+1 0.011 ms. `shell200` block-by-block wall dismantle totals 526.6 ms, but all 39,204 steps have `splits=0` and `flood=0` (all are A+1/merges); the cost comes from a few A+ merge/reblock tail steps: max 124.4 ms, the 10 slowest steps total 153.4 ms (29% of the cumulative), while per-step p50 is only 0.0079 ms. `shell128` single-cell A+1 and outer-shell breach repair still carry residuals in the sub-millisecond to millisecond range.
- **Placing blocks at random inside the group**: 32³ box 1,500 steps total 7.28 ms with per-step p50 0.0036 ms; 64³ shell 600 steps total 6.19 ms with per-step p50 0.0083 ms.
- **Cost scales with structure**: small groups, fragmented pages, long thin channels and random block-by-block shell destruction are more expensive. `shell200` block-by-block shell dismantle, long 1×1 channels and dispersed multi-hole layouts have no formal measurement yet. See [DEGRADATION.md](benchmark-suite/results/v1.1/DEGRADATION.en.md).
- **Paper live numbers** are a different measurement: they include building, events, scheduling and waiting. The second-round high-load stress run (Paper 1.20.1 / JDK 17 / 2 GB heap) was performed on the 395,288 B / `F910CD9E…` build; its `SealEngine` source is the same `31E58568…` as the current release jar, but the current 422,399 B release jar has not been re-run through that stress test. See [stress-live/REPORT.md](benchmark-suite/results/v1.1/stress-live/REPORT.md): all 17 shapes passed; full build and clear of the 200-block cube shell took about 24.4 s and 19.4 s; 180 s of every-tick high-frequency edits covered 3,617 ops / 1,851,904 edits, pending peaked at 39,203 (queue stayed at 0/1024, accepted revisions grew by only 25 batches, drain 18.4 s), there were 0 watchdog events, and every oracle check passed. First-round live smoke is in [live-smoke/REPORT.md](benchmark-suite/results/v1.1/live-smoke/REPORT.md).
- **Independent checks**: the final engine full run took 247.9 s and produced 21,066 CSV rows (16,668 operations, 3,753 checks, 477 aggregates, 144 baseline rows and 24 environment rows), 517,100 per-block steps and 3,753 check records. `verify()` passed all 833 calls; the engine oracle matched all 138 comparisons, the independent oracle matched all 3,746 comparisons, with 0 failures.

---

## Comparison with space-mod airtightness and oxygen algorithms

Full mod data and the minimal-cap matrix are in [kernel-mincap-all/REPORT.md](benchmark-suite/results/kernel-mincap-all/REPORT.md).

### How the working principle differs

| | Most space mods | Starbeam |
|---|---|---|
| Core question | Starting from an oxygen generator or vent, which breathable cells can be filled with oxygen | First find regions that can become airtight structures, then verify and maintain each sealed group and the airtightness of any coordinate over time |
| Starting point | A machine or gas source; flood outward from the source | Star-closed candidate A cells and groups; verify and incrementally maintain the candidate region |
| Trigger | Periodic or per-tick rescan of a room by a machine | Event-driven incremental maintenance; worker publishes a new revision; backlog coalesces pending positions and diffs the final world once |
| Scope | Set by the machine and mod configuration; usually a service-volume cap | 16–1024 per axis per region; multiple regions and islands; one region can hold many groups and millions of A cells |
| Geometry | Per block face or collision shape; slabs, stairs, doors, fences, leaves and mod tags can be judged per face | Binary `PASSABLE` / `BARRIER` per block; six-direction star closure + group boundary |
| Gameplay | Oxygen production and consumption, temperature, gravity, spacesuits, breach airflow and more | Sealed geometry and index/API only; produces and consumes no oxygen |

Starbeam’s working principle differs from other plugins: it first **finds regions that can become airtight structures**, then verifies airtightness on those regions and maintains them over time. Most space mods flood directly from a machine or gas source. In some cases Starbeam also uses a flood algorithm similar to mods; floods occur only inside candidate regions, affected pages or groups, and cost grows with the surviving group/page structure rather than the entire map. When using the flood algorithm, Starbeam first performs a topology probe on the connected component within a page. If a page contains only one cavity, it uses **advanced flooding**: it propagates outward in all directions at once, equivalent to flooding the whole cavity. In the official 17-shape geometry probe, 99.968% of non-empty pages contain only one cavity and cover 99.994% of star-closed air; the 200³ shell reduces 7,762,392 cells of star-closed air to 2,197 pages. This probe did not run a separate “advanced flood vs per-cell” A/B; the directly comparable same-run evidence is Path B + fast negation versus the old engine for wall and doorway timings (see above).

### Starbeam’s characteristics

- **Built for ultra-large-span structures**: a cube-shaped shell with an edge length of 200 blocks has 7.76M A cells, maintained through ownership blocks in 16³ pages and the block graph. A 39,204-step block-by-block partition wall build takes 1.58 s in total with a 99.57% ordered fast-negation hit rate; interior A−1 p50 0.043 ms, doorway close 2.85 ms (n=9), single-pipe 3×3 cross-section batch cut 0.116 ms (stress ×40).
- **Whole region, any position, many groups**: no oxygen machine is required; one region can contain any number of disconnected rooms, ducts and cavities; `groups()` lists them all.
- **Freshness and explicit state**: revision/epoch freshness gates; `PENDING` explicitly means the answer has not caught up; backlog coalesces to the final state and never diffs a stale StarMap.
- **Programmable and extensible**: Paper plugin API, platform-host API, multiple regions, archives, takeover oracle, visualisation, audits and per-edit tracking; not limited to oxygen machines.
- **Idle cost**: by design, no periodic rescan is scheduled when nothing changes; this round did not separately measure idle CPU, so no idle-overhead figure is claimed. The StarMap, group index and page structures stay resident in memory, increasing memory usage.

Mod-side data and the full comparison are in [kernel-mincap-all/REPORT.md](benchmark-suite/results/kernel-mincap-all/REPORT.md).

### Where mods are more direct, and Starbeam’s boundaries

- **Geometric precision**: Starbeam uses one `PASSABLE`/`BARRIER` value per block and cannot distinguish slabs, stairs, doors, fences, leaves or mod blocks per face; mods can. This is the clearest functional difference.
- **Gameplay semantics**: Starbeam provides no oxygen, temperature, gravity, pressure, spacesuit, consumption or breach airflow; other gameplay plugins or a Starbeam API integration must provide those.
- **Event coverage dependency**: mods see the latest world through periodic full scans; Starbeam needs Bukkit events, CoreProtect or `notifyBlockChanged(s)`. Edits that bypass every notification are noticed only on rescan or load.
- **Cold start**: the first load of a region needs a full world scan, and large regions may trigger Paper’s Watchdog. `.sbm` warm-load, lazy loading and unloading help, but cold start is still heavier than a mod.
- **Memory**: Starbeam trades resident memory for update speed; a mod uses less for small rooms and few machines. A dense 1024³ has a theoretical ceiling around 9 GiB, so arbitrary dense 1024³ shapes are not guaranteed to fit a 2 GB heap.
- **Platform coverage and moving structures**: Paper is the primary target, with a universal Bukkit-family jar and Sponge, Fabric, Forge and NeoForge adapters; every platform shares the same engine and the full service-layer feature set. All work on fixed world-coordinate regions and do not follow Create moving contraptions. Paper-only BentoBox/CoreProtect/`island` integrations do not apply to other platforms.
- **Star closure vs physical enclosure**: star closure is defined by six-direction sight lines and does not guarantee flood-fill enclosure; A cells can belong to an OPEN group reachable from outside. For strict physical enclosure, combine with the flood audit of `/starbeam glass`.

Starbeam and space mods have different responsibilities: mods typically solve local oxygen service with machines and gameplay caps; Starbeam solves real-time incremental airtightness indexing and programmable queries for a whole region. It brings different capabilities to continuously edited large spaces, multi-room builds, multiple islands and API-driven gameplay; mods are more direct for per-face geometry, oxygen gameplay, zero cold start and modpack platforms.

---

## Complementary Paper-ecosystem gameplay

The table distinguishes built-in integrations in the code from gameplay connectable through the API. Except for BentoBox and CoreProtect, none of these plugins is a dependency of Starbeam, and none is distributed with the repository.

| Plugin / gameplay | Relationship | Integration |
|---|---|---|
| **BentoBox + BSkyBlock / AcidIsland** | Built-in optional | `regions.mode: islands` creates an independent map for each live island and listens for island create, reset, range change and delete; layout is validated against protection ranges and disjointness; `preload-owners` is supported. Level, Challenges, Bank, Upgrades, Greenhouses and other addons can combine with airtightness. |
| **CoreProtect (CE)** | Built-in optional | Uses `CoreProtectPreLogEvent` as a supplementary trigger: the async event provides coordinates only, and the next tick reads the real world; idempotent with Bukkit events. |
| **FastAsyncWorldEdit / WorldEdit** | API level | After batch paste, replace or delete, call `notifyBlocksChanged(affected coordinates)`; large batches can be split or trigger a rescan. |
| **Oxygen System / Cosmonautics and similar space gameplay** | API level | Such plugins handle oxygen production, storage, consumption, temperature, gravity and breach damage; use `query`/`awaitCurrent` for airtightness and `groups()` for per-compartment billing or oxygen allocation. |
| **PlaceholderAPI** | API level | An expansion can expose airtightness, group size and region state to scoreboards, Tab or chat through `StarbeamAPI`; no expansion is built in. |
| **LuckPerms / Vault** | Permissions / economy | Use `query`/`awaitCurrent` as a condition for permissions, passage or billing; `starbeam.admin` controls admin commands. |
| **Towny / GriefPrevention / Lands / Residence** | API level | These plugins manage land or regions. Starbeam regions are pure world-coordinate boxes and can be created, loaded or unloaded through `regions.list` or an external plugin according to claim boundaries. Automatic binding currently covers BentoBox only. |
| **Slimefun / furniture and decoration plugins** | Takeover mode / policy | Such plugins use many “solid but passable” interior and machine blocks; list shell materials in `barrier-list`, or use `BlockStateOracle` to distinguish shell and interior so interior replacement causes no engine update. |
| **Chunky / spark** | Operations | The first scan of a large region depends on loaded chunks; Chunky can pre-generate or keep chunks resident; spark can profile the main thread and worker alongside per-edit `/starbeam perf` data. |
| **EssentialsX** | Basic management | Teleport, homes, spawn and permissions; no hard coupling with Starbeam, and it can be combined with airtight-base portals or safe-zone gameplay. |

---

## Structural characteristics and difficult cases

The table lists the main difficulties, handling and evidence for different structures in 1.1. Geometry probe: [PAGE_TOPOLOGY.md](benchmark-suite/results/v1.1/PAGE_TOPOLOGY.en.md). Measurements: [ROUND2_PERF_SUMMARY.md](benchmark-suite/results/v1.1/ROUND2_PERF_SUMMARY.en.md), [ROUND2_BENCH.md](benchmark-suite/results/v1.1/ROUND2_BENCH.en.md) and [SCENARIOS.md](benchmark-suite/results/v1.1/SCENARIOS.en.md).

| Structure | Difficulty | Handling and evidence |
|---|---|---|
| Curved and irregular spaces: spheres, ellipsoids, eggs, islands, polyhedra | Sparse A in boundary pages; after a breach a 16³ page can split into several local components | Page-local 6-connected ownership blocks; single-cavity pages enter the graph as one block; complex-page local blocks are also block-graph nodes. Official 17-shape probe: single-cavity 99.968% of pages and 99.994% of A; partial and edge pages contribute 30.73% of A. `sphere200` per-block build 619.3 ms, `torus_200_r32` 136.8 ms. |
| Ultra-large-span whole shell: a cube-shaped shell with an edge length of 200 blocks, A=7.76M | Resealing or splitting a large area cell by cell is expensive | Two-level ownership: a large-group split only re-points ownership-block owners. Doorway close, one A− causing a large-group split, p50 2.85 ms; block-by-block wall build 1,579 ms with 99.57% fast-negation hits; wall restore p50 30.2 ms. Remaining big items are whole-wall placement scanning and the 526.6 ms cumulative heavy tail of block-by-block wall dismantle. |
| Continuously growing large groups: glass house A≈2,280 (1.0 historical measurement, not a 1.1 benchmark) | Capping a roof or attaching new A merges groups; cost grows with A | A+ incremental page-block updates; new blocks join or merge adjacent groups by splicing block lists; wall restore p50 30.2 ms, doorway open p50 0.108 ms, single A+1 p50 0.011 ms. `shell128` single-cell A+1 and outer-shell breach repair still carry residuals. |
| Many small groups and fragmentation: 1.0 historical ShapeBench peaks — flower 110 groups, dumbbell 64, pipes 66 (1.1 baselines: `dumbbell` 2 groups, `pipegrid` 144 groups) | Frequent group creation and merging; fragmented pages push block count towards cell count | Group threshold `TINY_GROUP_CELLS=512`, overridable with `-Dstarbeam.engine.tinyGroupCells`; groups under 512 cells use exact cell-level BFS. Local blocks of 2–8-component and complex pages all enter the block graph. `dumbbell`, `pipegrid` and `manifold` all match the oracle. |
| Thin shells, curved channels, multiple cavities: pipe grids, serpentine pipes, flowers, twin rooms | Star closure follows six sight lines; curved paths can escape; pipe walls naturally enclose small extra pockets; OPEN and SEALED groups mix | SEALED/OPEN from group boundary; `groups()` lists all groups; `/starbeam glass` runs an independent flood audit. `manifold_cut3` single-pipe 3×3 batch cut (stress ×40) p50 0.116 ms and a one-cell doorway close at that cross-section p50 0.184 ms (n=38); pipe-grid full-face cut ×100 p50 2.71 ms; `thinwall` block-by-block full-face build totals 3.07 ms (n=576, p50 0.0037 ms). |
| Open and semi-open structures; star closure vs physical enclosure | Six-direction closure does not guarantee flood enclosure; binary blocks cannot express per-face rules | `/starbeam glass` reports physical interior, ghost air and A-not-enclosed; `/starbeam viz ghost` marks ghost air in red; OPEN A still renders white. Per-face geometry belongs to the gameplay layer. |
| Cold start and large regions | The initial scan loads chunks and walks the region on the main thread; large regions cause start-up pauses | `preload:false`, `preload-owners`, smaller regions, `.sbm` warm-load and unload to free memory. One-shot initial creation of the 200-block cube shell has a p50 of 662.4 ms, and 520.9 ms in the idle retest; both vary with machine load. A real server initial scan also includes chunk loading and main-thread overhead; measure per region. |
| Memory and the 1024³ ceiling | Dense pages need high theoretical memory; block structures add fixed overhead | Sparse per-page storage; ownership blocks and `PageTopology` built on demand; in `TwoLevelBench` (old 1024³ placement), heap after `System.gc()` on the 200-block cube shell is about 161 MB, an order-of-magnitude reference and not a footprint measure; regions can shrink and unload. |
| Main-thread sync and backlog | Event classification, world reads, comparisons and submission happen on the main thread; stale diffs during backlog can lose place-then-break edits | Candidate pruning; same-class zero submission; `SyncCoalescer` + `FlushPolicy` diff only quiescent regions, keep and merge pending positions during backlog, and submit one final diff once quiescent. `/starbeam status` and `regions` do not grab the engine lock while the worker is busy; `audit` and `auditdeep` run asynchronously. |
| Event coverage and consistency | Relies on Bukkit events, CoreProtect or notifications; FAWE, async edits and direct file edits may bypass; multi-block and duplicate events occur | `notifyBlockChanged(s)` is idempotent; events read the real world on the next tick; UNLOADED regions skip events and scan on load; takeover requires a fresh world scan; no stale diff during backlog. |
| Archive compatibility | Group archive v2 stores members, page-topology records and canonical edges; older v1 has a different structure | Current builds read `#STARBEAM-GROUP-ARCHIVE v2` only; older v1 is rejected explicitly; `.sbm` still loads and groups and page topology are rebuilt from A. Back up before upgrading; see [GUIDE.md](GUIDE.en.md). |

---

## Current limitations and boundaries

- The block model is binary per block; slabs, stairs, doors, fences, leaves and mod blocks are not distinguished per face.
- No oxygen, temperature, gravity, pressure, spacesuit, consumption or breach-airflow gameplay; other plugins must provide those.
- Create and other moving contraptions are not followed; regions are fixed in world coordinates.
- Event and notification coverage is required; edits that bypass all channels are not seen in real time. Within a backlog or coalescing window, queries answer for the latest published revision; `PENDING` reflects only accepted but not yet settled changes.
- Cold start scans synchronously on the main thread; large regions cause noticeable startup pauses and may trigger Paper Watchdog warnings.
- 1024³ is the single-map limit. Dense pages have a theoretical memory cost around 9 GiB plus block-structure overhead; actual A density depends on the JVM heap and shape.
- One writer worker per region; multiple regions run in parallel, work inside one region is serial.
- Connected space across region boundaries is not merged into one group.
- **Remaining performance costs**: whole-wall batch builds are dominated by placement scanning; `shell200` block-by-block wall dismantle totals 526.6 ms with a few heavy A+ merge/reblock tail steps (max 124.4 ms; `splits=0`, `flood=0`, `merges=39,205`); `shell128` single-cell A+1, outer-shell breach repair and block-by-block shell build carry residuals; whole-wall, row and random-batch builds showed high absolute times under concurrent load; fragmented pages, small groups, long thin channels and random block-by-block shell destruction are more expensive. `shell200` block-by-block shell dismantle, long 1×1 channels, dispersed multi-hole layouts and 2 GB whole-wall large-group-split memory have no formal measurement yet. See [DEGRADATION.md](benchmark-suite/results/v1.1/DEGRADATION.en.md) and [ROUND2_BENCH.md](benchmark-suite/results/v1.1/ROUND2_BENCH.en.md) §11.
- **Verification scope**: all 213 tests in the current reactor pass (core 9 + reference 12 + engine 107 + bridge 20 + standalone 20 + paper 12 + platform 33); standalone smoke 38/38, 17 geometries and R512 were rerun on the final engine; first-round Paper live smoke passed selftest 8/8, auditdeep and pause+notify coalescing; the second-round high-load stress run was performed on the 395,288 B / `F910CD9E…` build (19:55, Paper diagnostics-fixed), see [stress-live/REPORT.md](benchmark-suite/results/v1.1/stress-live/REPORT.md). That build has the same `SealEngine` source `31E58568…` as the current 422,399 B / `68C26293…` release jar; the current jar has not been re-run through that Paper stress test.
- **Not yet covered**: no offline v1→v2 group-archive migration tool; `TOPOLOGY_PENDING` and `BOUNDARY_PENDING` are not enabled; 1×1 tube-array timing only has page statistics; mod-side interior single-cell, whole-wall and door scenarios have no harness.
- **Localisation**: `zh-CN`, `zh-TW` and `en` presets; low-level debug, benchmark, `selftest`, `audit` and `glass` technical output stays in English fields.
- `PENDING` reasons remain the existing set such as `STALE_REVISION`; world edits pending in the plugin’s event bridge are not part of the accepted revision; queries answer for the published revision.
- The complex-page threshold is fixed at `k≥9`, from `MAX_MULTI_COMPONENTS=8`; 9–16-component pages are handled as complex pages. Threshold and hysteresis changes are left for measurement.
- `selftest` relies on an initial A count of zero; it does not apply in regions with A groups or when the test area is outside a loaded region.
- Under takeover mode, `sbm-load` and `archiveload` are disabled and a fresh world scan is required; this follows from binding policy to archives.
- `starbeam-core`, `starbeam-seal` and `starbeam-reference` are early contracts and reference implementations; the current engine lives in `starbeam-engine`.

---

## Changelog

See [CHANGELOG.en.md](CHANGELOG.en.md) for version history, per-round changes and upgrade notes.

---

## Repository layout, build and tests

```text
starbeam/
├── README.md / README.en.md                       # 简体中文 / English
├── GUIDE.md / GUIDE.en.md; MAINTAINING.md / MAINTAINING.en.md; IMPLEMENTATION.md / IMPLEMENTATION.en.md (bilingual)
├── GLASS_HOUSE_AUDIT.md / .en.md; SHAPE_BENCH.md / .en.md   # bilingual; 1.0-era measurements and audits
├── CHANGELOG.en.md + CHANGELOG.zh-CN.md (CHANGELOG.md is the language index)
├── CONTRIBUTING.md / .zh-CN.md; SECURITY.md / .zh-CN.md; THIRD_PARTY_NOTICES.md / .zh-CN.md
├── LICENSE
├── benchmarks/                                    # 1.0 raw data and reproduction notes (bilingual README)
├── benchmark-suite/                               # Round 2 reports, aggregates, complete raw data/logs/probe sources (entry: results/RAW_DATA.md) and re-run scripts
├── dist/Starbeam-1.1.jar + Starbeam-1.1-standalone.jar + Starbeam-1.0.jar + SHA256SUMS.txt
├── docs/                                          # design, algorithms, audits: 10, 11, 12, ADR-010; 00–07 are early design records
├── tools/rcon.py                                  # local RCON helper; credentials come from environment variables only
├── starbeam-engine/                               # pure Java 17 engine: StarMap, ownership-block graph, fast negation, archive, runtime, bench
├── starbeam-bridge/                               # pure Java shared bridge: SyncCoalescer / FlushPolicy / WorldKey
├── starbeam-standalone/                           # headless host, virtual world, CLI, bench, geometries, extreme
├── starbeam-paper/                                # Paper plugin: regions, events, API, visualisation, audits, tracking, i18n
├── starbeam-platform/                             # platform-neutral host API, tick-driven runtime, takeover oracle and local bridge
├── platforms/                                     # Sponge / Fabric / Forge / NeoForge adapter sources and build scripts
├── starbeam-core/ starbeam-seal/ starbeam-reference/   # early contracts and reference implementations
└── pom.xml
```

```bash
# Requires JDK 17 and Maven; the first build downloads dependencies from public repositories
mvn -o test                                    # 213 tests: core 9 + reference 12 + engine 107 + bridge 20 + standalone 20 + paper 12 + platform 33
mvn -o -q clean package                        # clean build; target/ and dist/ come from the same source, timestamps may change hashes
```

- **Current version 1.1**: `plugin.yml` and every pom module are 1.1; `SealEngine.java` SHA256 `31E585687CEB82BD69CDE2E840C839E3CF665F5AB06F458DFB472CE5CC91D206`.
- **Release artifacts**: `dist/Starbeam-1.1.jar`, 422,399 B, SHA256 `68C26293018AEC5240709F4DAACE26B4DF84FEE5ED94EFACCAA2B2F3D39DFB8D`; headless host [dist/Starbeam-1.1-standalone.jar](dist/Starbeam-1.1-standalone.jar), 381,733 B, SHA256 `C85D464C5EEBAF8449BE631A9711D4A0642B6304D445EDB744264A9C5E909747`. Build outputs live in each module’s `target/`; `dist/SHA256SUMS.txt` lists checksums. `dist/Starbeam-1.0.jar` is kept as a historical artifact.
- **Eight modules**: `starbeam-core`, `starbeam-seal`, `starbeam-reference`, `starbeam-engine`, `starbeam-bridge`, `starbeam-standalone`, `starbeam-paper`, `starbeam-platform`.
- **Headless host**: `java -jar dist/Starbeam-1.1-standalone.jar smoke|bench|geometries|extreme|serve|run`. `serve` provides interactive scenario commands, `run` executes a script, and `extreme` runs the R512 torus, available only in standalone. See [starbeam-standalone/README.md](starbeam-standalone/README.md).
- **Benchmark entry points**: `dev.starbeam.engine.bench.EngineBench` and `ShapeBench`; Round 2 reports, per-series aggregates/lifecycle data and probe entry notes are under `benchmark-suite/results/v1.1/`. Probe sources, per-operation/per-step raw CSVs, run logs and scripts are now committed with the repository (large CSVs are losslessly stored as `.csv.gz`); per-file inventory, SHA-256 values and verification/restore instructions are in [RAW_DATA.md](benchmark-suite/results/RAW_DATA.md), and `python benchmark-suite/results/verify_raw_data.py` checks them. See the provenance boundaries and audit definitions in [PERF_DATA_AUDIT.md](benchmark-suite/results/v1.1/PERF_DATA_AUDIT.en.md) §4. Quick results: [ROUND2_PERF_SUMMARY.md](benchmark-suite/results/v1.1/ROUND2_PERF_SUMMARY.en.md); per-shape percentiles: `bench-round2/ROUND2_NEW_TABLES.md`.
- Release and version flow: [MAINTAINING.md](MAINTAINING.en.md); changes: [CHANGELOG.en.md](CHANGELOG.en.md); contributions: [CONTRIBUTING.md](CONTRIBUTING.md); security: [SECURITY.md](SECURITY.md). CI runs `mvn -B test` on push/PR and uploads the plugin jar.

---

## Documentation map

Every document directly referenced in the text and in this table has a Chinese and an English version. Each page has a language switcher at the top, and each language version links to same-language subdocuments. Most documents use `*.md` for Chinese and `*.en.md` for English; reports whose original language is English use `*.md` for English and `*.zh-CN.md` for Chinese.

| Topic | Read |
|---|---|
| Raw benchmark data, per-file SHA-256, verify/restore script and run logs | [RAW_DATA.md](benchmark-suite/results/RAW_DATA.md) |
| Current quick reference and large-span performance data | [ROUND2_PERF_SUMMARY.md](benchmark-suite/results/v1.1/ROUND2_PERF_SUMMARY.en.md) |
| Round 2 full benchmarks, A/B, per-block percentiles and limits | [ROUND2_BENCH.md](benchmark-suite/results/v1.1/ROUND2_BENCH.en.md), [SCENARIOS.md](benchmark-suite/results/v1.1/SCENARIOS.en.md), [DEGRADATION.md](benchmark-suite/results/v1.1/DEGRADATION.en.md) |
| Player, server-owner and developer guide | [GUIDE.md](GUIDE.en.md) |
| Why large-span structures are fast and where costs remain | [docs/starbeam-performance-origins.md](docs/starbeam-performance-origins.en.md) |
| 1.1 architecture and decisions | [docs/10-v1.1-architecture.md](docs/10-v1.1-architecture.en.md), [ADR-010](docs/adr/ADR-010-tree-free-flood-v1.1.en.md) |
| Round 2 algorithms: Path B, fast negation, A+ incremental updates | [docs/12-round2-algorithms.md](docs/12-round2-algorithms.en.md) |
| Migration, compatibility and pending measurements | [docs/11-v1.1-migration-and-plan.md](docs/11-v1.1-migration-and-plan.en.md) |
| Implementation, invariants and maintenance | [IMPLEMENTATION.md](IMPLEMENTATION.en.md), [MAINTAINING.md](MAINTAINING.en.md) |
| Headless host, R512 and scenario commands | [starbeam-standalone/README.md](starbeam-standalone/README.md), `starbeam-standalone/results/` |
| Mod minimal-cap matrix 17×4 | [kernel-mincap-all/REPORT.md](benchmark-suite/results/kernel-mincap-all/REPORT.md) |
| Geometry probe and page-topology statistics | [PAGE_TOPOLOGY.md](benchmark-suite/results/v1.1/PAGE_TOPOLOGY.en.md) |
| Paper live records | [live-smoke/REPORT.md](benchmark-suite/results/v1.1/live-smoke/REPORT.md), [stress-live/REPORT.md](benchmark-suite/results/v1.1/stress-live/REPORT.md) |
| Version history and upgrade notes | [CHANGELOG.en.md](CHANGELOG.en.md) |
| Audit record for the space-mod comparison | [docs/space-mod-algorithm-audit.md](docs/space-mod-algorithm-audit.en.md) |
| 1.0-era historical records | [SHAPE_BENCH.md](SHAPE_BENCH.en.md), [GLASS_HOUSE_AUDIT.md](GLASS_HOUSE_AUDIT.en.md), [benchmarks/](benchmarks/README.md) |

---

## License and third-party notices

- Starbeam source and documentation are licensed under **GNU GPL v3.0 or later**, `GPL-3.0-or-later`; see [LICENSE](LICENSE). Copyright (C) 2026 Tenfrend_b and Starbeam contributors.
- Rationale: Paper and the Paper API are GPL-3.0; CoreProtect is Artistic-2.0 and BentoBox is EPL-2.0. The latter two are optional integrations compiled as `provided`, not bundled and not modified, which is compatible with GPL-3.0-or-later.
- The repository does not bundle third-party jars. Maven resolves dependencies from [PaperMC](https://repo.papermc.io/repository/maven-public/), [CodeMC BentoBox](https://repo.codemc.io/repository/bentoboxworld/) and [PlayPro CoreProtect](https://maven.playpro.com).
- Full third-party components, licence links and space-mod audit references are in [THIRD_PARTY_NOTICES.md](THIRD_PARTY_NOTICES.md). BentoBox, BSkyBlock, CoreProtect, Paper, FAWE, WorldEdit, PlaceholderAPI, LuckPerms, Vault, EssentialsX, Chunky, spark, Oxygen System, Cosmonautics, Towny, GriefPrevention, Lands, Residence and Slimefun belong to their respective authors or projects; Starbeam is not affiliated with or endorsed by them.
- The space-mod comparison is based on a static audit of public source; no mod code is copied or relicensed. Fixed commits and source references are in [docs/space-mod-algorithm-audit.md](docs/space-mod-algorithm-audit.en.md).

---

## Feedback and discussion

- For problems, reproducible configs and logs, documentation fixes or code changes, open an Issue or Pull Request; please read [CONTRIBUTING.md](CONTRIBUTING.md) first.
- Report security issues privately as described in [SECURITY.md](SECURITY.md); do not open public Issues with exploit details.
- Author: Tenfrend_b. Current version: **1.1**.

---

## A note from the author

> Back in 2020, the Minecraft server I played on most was one called “Diamond Planet”. It combined RPG, Diamond Continent, skyblock and tempering gameplay, and it was a lot of fun. It has since shut down. One of its sub-modes was called the Space Station: a skyblock world re-themed around outer space. Every room on the station had to be sealed, or you took vacuum damage. That was the first time I understood the word “airtightness”.
>
> The Space Station had a flaw I have never been able to forget: a sealed compartment could hold at most 100 blocks. One hundred blocks. That is a very small home. I understand the choice the server owner had to make: in an age before AI, it was extremely hard to step outside the flood-fill mindset when computing building airtightness, and a large volume limit would have hurt server performance badly. But I was not willing to accept it. Since then I have kept thinking about airtightness and about how to build a large-span, high-performance airtightness algorithm that could support compartments of hundreds, thousands or even millions of blocks.
>
> I thank AI for letting five years of intuition finally crystallise into a workable large-span, high-performance algorithm. I thank DeepSeek 4.1 flash 1214 for letting me see my own intellectual work take shape before my eyes. I thank the Qwen open platform for the free credit it offers students. I stand on the shoulders of giants, and the current of the times gave me the chance to realise this dream.
>
> You can read [How Starbeam achieves large-span airtight structures](docs/starbeam-performance-origins.en.md) to learn how this large-span, high-performance algorithm works. The concepts of “star-closed air” and “groups” came from me originally. The first implementation based on my raw idea did not perform nearly as well; with remarkable intuition and speed, AI explored the potential of the prototype and pushed its performance to the limit. I thank DeepSeek once more: without DeepSeek, this level of accessible intelligence would not exist, and Starbeam would not exist.
>
> I will always be a faithful Minecraft player. Server owners are welcome to use this airtightness engine to support advanced space gameplay. If you are preparing to launch a server with such gameplay, please let me know; I will be its most loyal player.

---

## Acknowledgements

> Thanks to the Starlight team and their Starlight mod. Starlight showed me that the performance cost of sky light can be made very small. That led me to think of the six faces along X, Y and Z as a kind of unusual “sky”. This is what guided me to propose the concept of **star-closed air**. From star-closed air I gradually built groups, boundary trees, pages and other concepts; early structures such as boundary trees were not carried into the current version because their performance was not good enough. But it was Starlight that gave this project its initial direction. My sincere thanks to the Starlight team and their work: their effort sparked the original inspiration. Without Starlight, there would be no Starbeam.
