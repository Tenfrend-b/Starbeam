[简体中文](README.md) | **English**

# Starbeam

[![License: GPL v3](https://img.shields.io/badge/License-GPLv3-blue.svg)](LICENSE)
[![Paper](https://img.shields.io/badge/Paper-1.20.1-2b6cb0.svg)](https://papermc.io/)
[![Java](https://img.shields.io/badge/Java-17-orange.svg)](https://adoptium.net/)
[![Version](https://img.shields.io/badge/version-1.0-2f855a.svg)](CHANGELOG.md)

---

## A note from the author

> I still remember 2020, when the Minecraft server I played most was one called “Diamond Planet”. Diamond Planet combined RPG, Diamond Continent, SkyBlock, Refining and many other game modes; it was tremendous fun, though it has since shut down. One of its sub-modes was called “Space Station” — in essence a skyblock world themed around outer space. Every room on the Space Station had to be sealed, or you would take vacuum damage. That was the first time, as a kid, I learned what “airtightness” meant.
>
> The Space Station had a regret I still cannot forget: an airtight chamber could not exceed 100 blocks in volume. 100 blocks — that is practically a tiny hovel! Of course I understand that, back in the days before AI, it was extremely difficult to step outside the mindset of the flood-fill algorithm to compute whether a building was airtight; too large a volume limit would severely degrade server performance, and I understand the server owners' trade-off. But I was not willing to accept it. From then on I kept thinking about the concept of airtightness, consciously or unconsciously — how to implement a high-performance airtightness algorithm, how to support airtightness determination for containers of hundreds, thousands, or even millions of blocks.
>
> Thanks to AI, the intuitions I had accumulated over five years have become a feasible high-performance algorithm. Thanks to DeepSeek 4.1 flash 1214 for letting me witness, in my lifetime, the crystallization of my own intelligence take shape before my eyes. Thanks to the Qwen open platform for the 300 RMB free credit it offers to university students. I stand on the shoulders of giants; it is the tide of the times that gave me the chance to realize my dream.
>
> You can read [How Starbeam achieves high performance](docs/starbeam-performance-origins.md) to get an initial understanding of how this high-performance algorithm works. The concepts of “star-sealed air”, “groups” and the “air tree” in this design were originally proposed by me. In fact, the first implementation based on my original idea did not show such outstanding performance, but AI, with astonishing intuition and speed, dug deep into the potential of the algorithm prototype and optimized its performance to an unparalleled extent. Here I thank DeepSeek once again: without DeepSeek, there would be no such accessible intelligence, and there would be no Starbeam.
>
> I will always be a loyal Minecraft player. Server owners are welcome to use this airtightness engine to power advanced space gameplay. If you are preparing to set up a server with this kind of gameplay, please do let me know — I will certainly become your server's most loyal player!

---

Starbeam is a real-time airtightness engine for Paper 1.20.1. It maintains a **resident StarMap and dynamic air-group index** for whole world-coordinate regions with incremental per-block updates, answers **whether the air at any coordinate is fully sealed**, and gives other plugins query, region, takeover-classification, visualization, audit and performance-tracking capabilities.

It addresses a different question from “how much oxygen can one generator fill around itself”: **which sealed group does each air cell belong to, and is that group airtight right now?** Buildings can be placed block by block, opened, blasted, demolished or redecorated; Starbeam continuously maintains that index and returns answers with explicit freshness semantics.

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
3. A single-block edit only processes affected candidates and the local group tree, rather than rescanning a whole room. Very large group removals use a multi-source BFS certificate, page-level/local-component parallel orientation, and fall back to a full rebuild if an inconsistency is found.
4. Each region has one single-writer worker and a bounded queue. Bukkit events, CoreProtect and external `notifyBlockChanged(s)` calls all use the same path: read the real world → compare with the StarMap → submit only classification changes. Queries are guarded by revision/epoch freshness; `PENDING` is never treated as `SEALED`.
5. A region is a **world-coordinate box** with independent X/Y/Z extents (16–1024, 16-block page granularity). With `regions.mode: islands`, every surviving BentoBox/BSkyBlock island gets its own StarMap; groups, workers and archives are isolated.

## Where Starbeam fits best: worlds whose StarMap is mostly empty

From the StarMap's point of view, Starbeam's ideal environment is a **world where the vast majority of cells in a region are `PASSABLE` and barriers and A cells are sparse**. A world that is empty in the real world (for example a skyblock-like world, or a base or space capsule built in open air) is the most direct form, but not the only one. A world with stable terrain (for example the Moon) where the dominant surface blocks are configured or declared `PASSABLE` (through `barrier-list`, `passable-list` or `BlockStateOracle`) maps its surface and its air to passable cells in the same StarMap; the map as a whole is still in a “mostly empty” state. Sparse-page/page-level handling, candidate-ray pruning, page-level or local-component orientation, tree paths and local merging are specifically optimized for this mostly-empty-StarMap case. So even when the world has stable terrain, as long as the StarMap is dominated by passable cells and barriers are sparse, performance can approach that of a skyblock scene.

What matters is the **distribution of the StarMap itself**, not whether the real world looks like skyblock: as long as most blocks are `PASSABLE` and barriers are few, it makes no difference to those algorithm assumptions whether the real-world surface is an empty void, water, or lunar regolith classified as passable. The Jupiter glass-house data and the 19-shape benchmark both come from this kind of environment.

Conversely, if most blocks of the planetary surface are classified as `BARRIER`, or large parts of the StarMap are dense barriers and mixed pages, the same determination logic still works — it only depends on the `PASSABLE`/`BARRIER` binary map and the star-closure definition; terrain can be classified by policy or by a `BlockStateOracle` — but performance behaviour changes, and several optimizations tuned for sparse/mostly-empty scenes are expected to degrade in theory:

- The initial map is no longer close to empty. Baseline scans must process large pre-existing terrain, mixed pages and barrier extrema; cold start, `.sbm` size, memory and chunk-loading cost rise.
- Terrain can form large pre-existing barrier/passable structures, caves, depressions and overhangs. A cells, groups and candidate rays are no longer produced only by player construction; group counts, merge/split behaviour and cache-invalidation patterns can differ from skyblock.
- Candidate-ray pruning, page-level fast paths, sparse/dense page thresholds and the “small change” assumption can degrade under dense barrier terrain; the per-edit cost depends more on the star-closure/connectivity structure already present in the terrain.
- The amount of degradation and the thresholds need to be measured separately on dense-barrier terrain. Current project data comes from skyblock-like worlds and glass-house scenes; there is no measured dense-barrier-terrain baseline.

Before using it on dense-barrier terrain, measure the actual cost with `/starbeam perf`, `/starbeam glass` (or an equivalent audit) and region logs, then shrink regions, choose lazy/preload settings or pre-generate chunks as needed, and make the policy/oracle explicit about whether terrain counts as barrier or passable.

---

## Features

### For servers and players

- **Status values**: `SEALED` / `OPEN` / `PENDING` / `UNAVAILABLE`. `PENDING` means data is not ready yet and is not a safety conclusion.
- **Independent map per island**: `regions.mode: islands` creates a region for every surviving BentoBox island; `multi` and `regions.list` define explicit regions. Block changes are routed by world coordinates; `owner` / `islandId` are used only for binding, queries and load policy — the algorithm does not read who caused a change.
- **Adjustable size**: each region's X/Y/Z can be shrunk independently in multiples of 16, up to 1024. `auto-size` grows to cover the BentoBox protection range (`center ± protectionRange`), so a map closer to the actually used area costs less to scan and keep in memory.
- **Region layout validation**: on startup and after BentoBox `CREATED / RESETTED / RANGE_CHANGE`, every island map must fully contain its protection range and all regions must be pairwise disjoint. A violation logs `Starbeam FATAL` with the reason and shuts the server down.
- **On-demand loading and unloading**: `preload` loads all bindings; with `preload:false`, `preload-owners` preloads specified owner UUIDs (for example an active island); the rest stay UNLOADED until a command/API need triggers loading. `unload` first saves `.sbm` and the group archive, then releases the map/engine/groups/worker. UNLOADED regions skip events and are rebuilt from the real world when loaded again.
- **Policy modes**: `passable-list` is the legacy behaviour (air and `extra-passable` are passable, everything else is a barrier). `barrier-list` treats only listed materials as barriers and everything else as passable — for example `[GLASS]` accepts only full unstained glass blocks, not glass panes or stained glass.
- **Same-class replacement**: PASSABLE→PASSABLE and BARRIER→BARRIER submit no runtime batch and trigger no group update. Per-operation tracking records them as `same-class` with zero engine time.
- **Takeover mode**: once a `BlockStateOracle` is registered, Starbeam stops using its local material policy. Event sync, command/API edits and baseline rescans pass world coordinates and the current material to the oracle, which returns `BARRIER` or `PASSABLE`. A result equal to the current classification costs zero engine work; registering/unregistering rescans loaded regions.
- **Group visualization**: `/starbeam viz [radius] [seconds] [ghost]` places one stable white `END_ROD` particle at the **centre of each A block** (the same particle and parameters as AirRide's glass bounce: `count=1, offset=0, speed=0`), refreshed every 3 seconds and sent only to nearby players with `starbeam.admin`. `ghost` mode uses red `REDSTONE` for physically enclosed cells that are not A.
- **Glass-house audit**: `/starbeam glass [radius]` runs an independent flood fill inside the glass bounding box, compares the physically enclosed interior cell by cell with the A set, and reports ghost air, A cells that are not physically enclosed, and sample coordinates.
- **Per-operation performance tracking**: `diagnostics.track-player` records the target player's placements and breaks: main-thread `sync_ms`, worker `engine_ms`, toggles, A, group count and fallback, with rolling p50/p95/p99, slow-operation warnings and CSV export.
- **Localization**: editable `zh-CN`, `zh-TW` and `en` language files. Priority: `STARBEAM_LANG` environment variable > `-Dstarbeam.lang` > config `language`.

### For plugin developers

- **Public API**: `StarbeamAPI` via Bukkit ServicesManager: `query/verdict/isSealed/groupAt/groups/regions/regionAt/regionsOwnedBy/loadRegion/unloadRegion/registerBlockStateOracle*/notifyBlockChanged(s)/awaitCurrent/requestResync`.
- **Archives**: `.sbm` v2 binary StarMap archive and independent group archive bound to epoch, policy, world, origin and dimensions; atomic writes, strict validation, warm-load, automatic save on shutdown, variable X/Y/Z sizes.
- **Event inputs**: Bukkit block events, a CoreProtect pre-log bridge and external notifications. After FAWE/WorldEdit, async batch jobs or custom mechanics edit the world, `notifyBlockChanged(s)` submits the affected coordinates.
- **Docs and tests**: [GUIDE.md](GUIDE.md) is ordered for players → admins → developers; [IMPLEMENTATION.md](IMPLEMENTATION.md) records algorithms and performance; [MAINTAINING.md](MAINTAINING.md) records invariants, the module map and release process; 103 automated tests.

---

## Quick start

### Installation

1. Download [dist/Starbeam-1.0.jar](dist/Starbeam-1.0.jar) (or get it from Releases, or build it yourself).
2. Put it in a Paper 1.20.1 server's `plugins/` directory and remove older `Starbeam-*.jar` files.
3. Start once to generate `plugins/Starbeam/config.yml` and `plugins/Starbeam/lang/{zh-CN,zh-TW,en}.yml`.
4. `/starbeam regions`, `/starbeam at <x y z>` and `/starbeam api` can be used to check status; see [GUIDE.md](GUIDE.md) for the full command set.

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
  preload-owners: []     # optional owner UUIDs to preload at startup
policy:
  mode: barrier-list
  barrier-list: [GLASS]
```

More options, island layout rules, load/unload, archives, BentoBox/CoreProtect behaviour and troubleshooting are in [GUIDE.md](GUIDE.md).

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

`selftest` assumes the test area lies in a loaded region and starts with `A=0, groups=0`; in an area with an existing glass house it will fail because the baseline is not zero. For in-place verification use `/starbeam glass`, `/starbeam viz`, `/starbeam at` and `/starbeam groups`.

---

## Typical performance data

Measured on the author's i5-1340P laptop (server Java 17, standalone benchmarks Java 21). Raw data and reproduction commands are in [benchmarks/](benchmarks/README.md); reports are [SHAPE_BENCH.md](SHAPE_BENCH.md), [GLASS_HOUSE_AUDIT.md](GLASS_HOUSE_AUDIT.md) and [IMPLEMENTATION.md](IMPLEMENTATION.md).

### One-block-at-a-time construction: 19 shape types + a merge scenario (`ShapeBench`)

| Item | Data |
|---|---|
| Shapes | cuboid, cube, sphere, ellipsoid, egg, island, snake, tree, dumbbell, flower, radial, pipe mesh, serpentine pipe, sphere+cuboid+pipe, tetrahedron, octahedron, dodecahedron, icosahedron, dodecahedron+icosahedron combo, two-chamber merge |
| Scale | 240–49,092 air cells; about 98k block edits with oracle checks |
| Full suite | **41.5 s**; every `verify=OK`; `fallback=0` |
| Per-block placement | **p50 0.010–0.051 ms/block**, p95 0.024–0.179 ms |
| Per-block truncation/roof removal | **p50 0.081–0.322 ms/block**, p95 0.099–0.509 ms |
| Per-block full deletion | **p50 0.089–0.322 ms/block**, p95 0.107–0.500 ms |
| Merge (3×3 plug removed block by block) | 9 blocks in 0.61 ms; groups 2→1 |

### Large volume (`EngineBench`)

| Scenario | Data |
|---|---|
| 200³ solid shell (A=7,762,392) baseline | 821 ms |
| Single-cell edit | 0.25–0.49 ms |
| Full-face break (198 shadow columns lose seal, root removed) | 377 ms cold / 158 ms hot (async worker; queries `PENDING` meanwhile) |
| JVM used heap after the 200³ workload | about 232 MB |

### Real glass-house build (Jupiter test server; 2,116 placements + about 384 break/other transition batches)

| Metric | p50 | p95 | p99 | max | Notes |
|---|---:|---:|---:|---:|---|
| Per-placement sync (main thread, including diagnostics and logging) | 0.333 ms | 0.606 | 0.767 | 1.424 ms | plus 10.063 ms for the first cold placement |
| Per-placement engine (worker) | 0.067 ms | 0.306 | 0.607 | 1.920 ms | plus 5.651 ms for the first cold placement |
| Engine time over all transition batches (2,473, including breaks) | 0.085 ms | 0.372 | 0.766 | 5.682 ms | only the first cold batch exceeded 5 ms; none exceeded 10 ms |

- 26 interior-decoration placements (`AIR→BIRCH_STAIRS` 19, `AIR→END_ROD` 7) are `same-class`: engine time 0, no runtime batch submitted.
- Across all transition batches: 16 took `>1 ms`, 4 took `>2 ms`, 1 took `>5 ms`; no fallbacks and no slow-engine warnings.
- Glass-house audit: 1,693 GLASS blocks; physically enclosed interior 2,227 cells (2,204 actual air + 23 other passable decorations); 2,227/2,227 are A; enclosed ghost air is 0; 16 additional A cells belong to an `OPEN` group (star-closed by line of sight but reachable from outside by flood fill, not part of the physically enclosed interior).
- Cold start and restore: a 192×256×192 region scanned in 8.5–10.7 s on cold chunks (main-thread chunk loading; above 10 s Paper logs an early-warning thread dump); `.sbm` restore for a 256³ island with A=2666 took about 27 ms; an A=0 192 region scanned in 1–2 s with warm chunks.

> Measurement notes: `sync_ms` includes per-operation tracking and the `Queued event batch` log line; production A/B runs can turn off `debug.log-batches` and tracking. These numbers come from one development environment; absolute values vary with hardware, server load, GC and chunk cache.

---

## Comparison with space-mod airtightness and oxygen algorithms

Source: [docs/space-mod-algorithm-audit.md](docs/space-mod-algorithm-audit.md) — a static source/architecture audit of Galacticraft GTNH, Ad Astra, Create: Northstar Redux and Starbeam 1.0. No same-server mod-vs-Starbeam benchmark was run; mod-side numbers come from limits and designs in their source, not measured speed ratios.

### Problem definition

| | Space mods | Starbeam |
|---|---|---|
| Core question | Starting from an oxygen generator/vent, which breathable cells can be filled with oxygen? | In a whole domain map, which sealed group does any position belong to, and is that group airtight? |
| Trigger | Periodic machine rescan, or rescan split across ticks | Event-driven incremental maintenance; worker publishes a new revision |
| Scope limit | Ad Astra default 6,000 cells; Northstar 16×RPM, 4,096 for moving contraptions; Galacticraft about 1,250 checks per run | 16–1024 per axis per region; multiple regions/islands; a region can contain many groups and millions of A cells |
| Geometry | Block faces/collision shapes; slabs, stairs, doors, fences, leaves, mod tags can be checked per face | Whole-cell binary `PASSABLE` / `BARRIER`; six-axis star closure + group boundary |
| Gameplay | Integrated oxygen production/consumption, temperature, gravity, suits, decompression airflow, etc. | Sealed-geometry index and API only; no oxygen production or consumption |

### Source-level notes on the three mods

| Project | Approach | Characteristics |
|---|---|---|
| Galacticraft (GTNH) `ThreadFindSeal` | After the sealer cooldown, BFS layer by layer from the vent; about 1,250 checks per sealer, pooling budget when sealers share a space; replaces air with breathable blocks once sealed | Detailed per-face checks; mature space gameplay; every recheck traverses the volume again; no global index; `Thread` in the name but the current code calls `check()` synchronously |
| Ad Astra `FloodFill3D` | Every 100 ticks (5 s), flood from the machine with `maxDistributionBlocks=6000`; writes `PlanetHandler`'s `HashMap<BlockPos, PlanetData>` and `lastDistributedBlocks` | Simple; periodic rescans naturally see the latest world; in the current source it still calls `setOxygen(true)` at the cap, so the result is a reachable service volume rather than a strict SEALED proof; several objects per cell |
| Create: Northstar Redux `ProgressiveBlockSealer` | Tick-sliced BFS (default 128 cells/tick, max 4,096/tick), parent pointers to draw leak paths; `hasLeak = !queue.isEmpty() \|\| visited.size() > max`; keeps `sealedBlocks` after success; supports Create moving contraptions | Strict “complete traversal within the cap” semantics; smooth across ticks; moving contraption support; each sealer stores its own sealed set, so multiple sealers or large areas duplicate scanning/storage |

### Where Starbeam has an advantage

- **Incremental maintenance instead of periodic full BFS**: a single-cell edit only touches affected candidates and local tree/contact closure; the real glass-house engine p50 is 0.067 ms per placement. Mods rescan the service volume on the next cycle.
- **Whole region, any position, many groups**: no oxygen machine required; a region can hold any number of disconnected rooms, ducts and interlayers; `groups()` lists them all. Mods generally require a machine, and each machine covers only its own service volume.
- **Large volumes**: a 200³ shell with A=7.76M: single-cell edits 0.25–0.49 ms, hot full-face break 158 ms, about 232 MB heap. Mod service-volume limits are typically in the low thousands of cells.
- **Timeliness and explicit state**: revision/epoch freshness gate; `PENDING` explicitly means the index has not caught up. A mod answer may lag by up to one refresh cycle after a hole is opened.
- **Programmable and extensible**: Paper plugin API, multiple regions, archives, takeover oracle, visualization, audit and per-operation tracking; not tied to oxygen-machine internals.
- **Idle cost**: no periodic scanning when nothing changes.

### Where Starbeam does not do as much, or mods are stronger

- **Geometric precision**: Starbeam is one `PASSABLE`/`BARRIER` per cell; it cannot distinguish per-face sealing of slabs, stairs, doors, fences, leaves or mod blocks. Mods can. This is the clearest functional difference.
- **Gameplay semantics**: no oxygen, temperature, gravity, pressure, suits, oxygen consumption or decompression airflow; these require other gameplay plugins or an implementation on top of the Starbeam API.
- **Dependence on event coverage**: periodic full rescans naturally see the latest world; Starbeam needs Bukkit events, CoreProtect or `notifyBlockChanged(s)`. Changes that bypass every channel are only seen on a rescan/load.
- **Cold start**: the first load of a region requires a full world scan (8.5–10.7 s for 192×256×192); a large region can trigger Paper's Watchdog. `.sbm` warm-load (about 27 ms for a 256³ island) and lazy load/unload mitigate it, but cold start is still heavier than a mod.
- **Memory**: Starbeam trades resident memory for update speed; for a small room or a few machines a mod uses less. A 200³ shell workload reaches about 232 MB; dense 1024³ pages have a theoretical ceiling around 9 GiB, so not every dense 1024³ shape fits in a 2 GB heap.
- **Platform and moving structures**: a Paper plugin, not a Forge/NeoForge mod; regions are fixed world-coordinate boxes and do not follow Create moving contraptions.
- **Star closure vs physical enclosure**: star closure is defined by six-axis line of sight and does not guarantee flood-fill enclosure; an OPEN cell can be A while still reachable from outside (the glass-house audit found 16 such cells). For strict physical enclosure, combine with the `/starbeam glass` flood audit.

Starbeam and space mods are therefore not replacements for the same job. Mods typically solve local oxygen service around a machine with gameplay limits; Starbeam solves a real-time incremental sealed index over whole regions with programmable queries. Starbeam offers different capabilities for continuously edited large spaces, many rooms, many islands and API consumers; mods remain more direct for per-face geometry, oxygen gameplay, zero cold start and modpack platforms.

---

## Complementary Paper-ecosystem gameplay

The table separates **built-in integrations implemented in this codebase** from **gameplay that can connect through the API**. Apart from BentoBox and CoreProtect, none of these plugins is a Starbeam dependency or is distributed with this repository.

| Plugin / gameplay | Relationship | How it connects |
|---|---|---|
| **BentoBox + BSkyBlock / AcidIsland** | Built-in optional integration | `regions.mode: islands` creates an independent map per surviving island and listens to island create/reset/range-change/delete; layout validation checks protection-range coverage and non-overlap; `preload-owners` is supported. BentoBox addons such as Level, Challenges, Bank, Upgrades and Greenhouses can be combined with airtightness for gameplay. |
| **CoreProtect (CE)** | Built-in optional integration | Uses `CoreProtectPreLogEvent` as an additional trigger: the async event contributes only a coordinate; the next tick reads the real world and syncs, idempotently with Bukkit events. |
| **FastAsyncWorldEdit / WorldEdit** | API level | After bulk paste/replace/delete, call `notifyBlocksChanged(affected coordinates)`; very large edits can notify in batches or trigger a rescan. |
| **Oxygen System / Cosmonautics and similar space gameplay** | API level | Those plugins handle oxygen production, storage, consumption, temperature, gravity and decompression damage; use `query`/`awaitCurrent` to decide whether a cabin is airtight and `groups()` to budget oxygen per room. |
| **AirRide (same author)** | Author's own plugin; not bundled | Can call `StarbeamAPI` to query the airtightness of the cabin it is in; Starbeam's `/starbeam viz` uses the same stable single `END_ROD` particle convention as AirRide's glass bounce. |
| **PlaceholderAPI** | API level | A PAPI expansion can be written against `StarbeamAPI` to expose seal state, group size and region state to scoreboards/Tab/chat; the core does not include such an expansion. |
| **LuckPerms / Vault** | Permissions / economy | Use `query`/`awaitCurrent` as a permission, access or payment condition; `starbeam.admin` controls admin commands. |
| **Towny / GriefPrevention / Lands / Residence** | API level | These plugins manage land/regions. Starbeam regions are pure world-coordinate boxes, so `regions.list` or an external plugin can create/load/unload maps along land boundaries. Built-in automatic binding currently covers BentoBox only. |
| **Slimefun / furniture and decoration plugins** | Takeover mode / policy | These plugins use many “solid but intended passable” interior and machine blocks. `barrier-list` can list shell materials precisely, or `BlockStateOracle` can decide shell vs interior so that interior replacement causes no engine update. |
| **Chunky / spark** | Operations | First scans depend on chunk loading; Chunky can pre-generate/keep chunks; spark can profile the main thread and worker alongside `/starbeam perf` per-operation data. |
| **EssentialsX** | General management | Teleport/home/spawn/permissions; no hard coupling with Starbeam; can be combined with airtight-base portals or safe-zone gameplay. |

---

## Structural characteristics and difficult cases

The table lists the main difficulty and current handling for different structures. Data comes from [SHAPE_BENCH.md](SHAPE_BENCH.md), [GLASS_HOUSE_AUDIT.md](GLASS_HOUSE_AUDIT.md) and [IMPLEMENTATION.md](IMPLEMENTATION.md).

| Structural trait | Difficulty | Current handling and measurements |
|---|---|---|
| Curved/irregular large spaces (sphere, ellipsoid, egg, island, polyhedra) | Boundary pages have sparse A; after a break a 16³ page can be split into multiple local components by shadow columns; page-level orientation fails and triggers a full rebuild | On-demand `forceDense`; local-component parallel orientation (intra-page labelling → cross-page component graph → per-component DFS); page-level pass first, component level if needed. All 19 shapes `fallback=0`; curved-shape truncate/delete came down from seconds to 0.13–1.8 s total |
| Giant shell/deep tree (200³, A=7.76M) | Removing the root or losing a large face requires reconnection; the DFS parent chain is deep; a full-face break involves 198 shadow columns | R0 multi-source BFS certificate + page/component parallel orientation; page-level single pass first for solid pages; O(N) memoized path compression in `verify`. Baseline 821 ms, single edit 0.25–0.49 ms, full-face break 377 ms cold / 158 ms hot |
| Continuously growing large group (glass house A≈2,280) | Sealing the roof or attaching new A triggers merges, root selection and contact closure; cost rises with A | Tree path for 2k-scale groups (`fast reconnect` threshold is 100k A); candidate rays pruned; same-class replacements are no-ops. For A>2000 engine p95 is 0.767 ms (0.20–0.38 ms for A 501–2000), hot max 1.92 ms |
| Many small groups / fragmentation (flower peaks at 110 groups, dumbbell 64, pipe mesh 66; 4–17-group stages) | Frequent group creation/merging while sealing block by block; fixed per-group cost and boundary checks | Main-group stage engine p50 0.059 ms; 4–17-group stages p50 0.13–0.24 ms, p95 0.24–0.60 ms; all oracle checks pass |
| Thin shells, curved passages, multiple chambers (pipe mesh, serpentine, flower, two rooms) | Star closure is six-axis line of sight, so bent paths can leak out; pipe barriers naturally enclose small extra air pockets (pipe mesh ends at A=7,536, groups=21 as real geometry); OPEN and SEALED groups coexist | SEALED/OPEN from group boundaries; `groups()` lists all groups; `/starbeam glass` runs an independent flood audit; merge test: 9 blocks in 0.61 ms |
| Open/semi-open structures; star closure vs physical enclosure | Six-axis star closure does not guarantee flood enclosure; the Jupiter audit found 16 A cells in an OPEN group outside the physical interior; the whole-cell model cannot express slab-style per-face rules | `/starbeam glass` reports physical interior, ghost air and A-not-enclosed; `/starbeam viz ghost` marks ghost air red; OPEN A still shows white. Per-face geometry needs a separate gameplay-level layer |
| Cold start / large regions | Baseline scans load chunks and traverse the region on the main thread; a 192×256×192 cold scan took 8.5–10.7 s; an 800×256×800 load was once terminated by the Watchdog; map pages grow with region size | `preload:false`, `preload-owners`, shrinkable regions, `.sbm` warm-load (27 ms for 256³/A=2666), unload to release memory |
| Memory and the 1024³ ceiling | Dense 1024³ pages have a theoretical ceiling around 9 GiB; a 200³ shell workload reaches about 232 MB; a small room costs more than a mod | Page-local dense/sparse (hash below 24 A); line summaries sized to actual dimensions; shrinkable regions; unload releases map/engine/groups/worker; page-local AIndex |
| Main-thread sync | Event classification, world reads, map comparison, submission and logging happen on the main thread; single-cell batches are 2,473 of 2,474 | Build 0.01–0.05 ms after candidate pruning; same-class replacements submit nothing; sync p95 0.606 ms; tracking can be disabled |
| Event coverage and consistency | Depends on Bukkit events, CoreProtect or notifications; FAWE/async/direct file changes can bypass them; multi-block and duplicate events | `notifyBlockChanged(s)` is idempotent; next tick reads the real world and compares; UNLOADED regions are skipped and scanned on load; takeover mode requires a fresh world scan |

Among these, lowering p95 during large-group growth, moving baseline scans to async/sliced work, reducing main-thread sync and diagnostic overhead, controlling memory for larger regions, and finer per-face geometry are areas where the current implementation can still improve. Further work on these needs suitable algorithms or engineering approaches.

---

## Current limitations and gaps

- The block model is whole-cell binary; it does not distinguish per-face sealing of slabs, stairs, doors, fences, leaves or mod blocks.
- It does not provide oxygen, temperature, gravity, pressure, suits, oxygen consumption or decompression airflow; those require other plugins.
- It does not follow Create or other modded moving contraptions; regions are fixed to world coordinates.
- It relies on event/notification coverage; block changes that bypass every channel are not seen in real time.
- Cold-start baseline scans run synchronously on the main thread; large regions cause noticeable startup pauses and can trigger Paper Watchdog warnings.
- 1024³ is the per-map extent limit; dense pages have a theoretical memory ceiling around 9 GiB, and the achievable A density depends on JVM heap and shape.
- Each region has one writer worker; multiple regions run in parallel, but work inside one region is serial.
- Connected spaces crossing a region boundary are not merged into one group.
- No same-environment benchmark against space mods has been run; the existing mod comparison is a static source/architecture audit.
- `selftest` depends on a zero-A test baseline; it does not apply to areas that already contain A groups or a test area outside loaded regions.
- Under takeover mode, `sbm-load` and `archiveload` are disabled and a fresh world scan is required; this follows from binding policy to archives.

---

## Repository layout, build and tests

```text
starbeam/
├── README.md / README.en.md                       # Simplified Chinese / English
├── GUIDE.md / MAINTAINING.md / CHANGELOG.md / IMPLEMENTATION.md
├── GLASS_HOUSE_AUDIT.md / SHAPE_BENCH.md          # measurement and audit reports
├── LICENSE / THIRD_PARTY_NOTICES.md
├── benchmarks/                                    # raw data and reproduction notes
├── dist/Starbeam-1.0.jar + SHA256SUMS.txt         # release plugin
├── docs/                                          # design/ADRs, space-mod algorithm comparison
├── tools/rcon.py                                  # local RCON helper (credentials only from env vars)
├── starbeam-engine/                               # pure Java 17 engine, archives, runtime, benchmarks
├── starbeam-paper/                                # Paper plugin: regions/events/API/visualization/audit/tracking/i18n
├── starbeam-core/ starbeam-seal/ starbeam-reference/   # early contracts and reference implementation (legacy)
└── pom.xml
```

```bash
# Requires JDK 17 and Maven; first build downloads dependencies from public repositories
mvn test                                              # 103 tests: engine 82 + legacy 21
mvn -pl starbeam-paper -am package -DskipTests        # -> starbeam-paper/target/Starbeam-1.0.jar
# With dependencies cached: mvn -o test / mvn -o -pl starbeam-paper -am package -DskipTests
```

Standalone benchmarks (Windows classpath uses `;`, Linux/macOS uses `:`):

```bash
java -Xmx2G -cp 'starbeam-engine/target/classes:starbeam-core/target/classes' dev.starbeam.engine.bench.EngineBench 200 3
java -Xmx3G -cp 'starbeam-engine/target/classes:starbeam-core/target/classes' dev.starbeam.engine.bench.ShapeBench benchmarks/shape-bench.csv
```

- Version: **1.0** (2026-12-20; localization is part of 1.0). The next development version starts at **1.1**.
- Release and versioning process: [MAINTAINING.md](MAINTAINING.md); change history: [CHANGELOG.md](CHANGELOG.md).
- Contribution guide: [CONTRIBUTING.md](CONTRIBUTING.md); security: [SECURITY.md](SECURITY.md).
- CI: `.github/workflows/ci.yml` runs `mvn -B test` on push/PR and uploads the built plugin jar as an artifact.

---

## License and third-party notices

- Starbeam source and documentation are licensed under **GNU GPL v3.0 or later** (`GPL-3.0-or-later`); see [LICENSE](LICENSE). Copyright (C) 2026 Tenfrend_b and Starbeam contributors.
- Background for this choice: Paper / Paper API is GPL-3.0; CoreProtect is Artistic-2.0 and BentoBox is EPL-2.0. The latter two are optional, compile-time `provided` integrations that are not bundled or modified, which fits GPL-3.0-or-later use.
- No third-party jars are included in this repository. Maven resolves dependencies from [PaperMC](https://repo.papermc.io/repository/maven-public/), [CodeMC BentoBox](https://repo.codemc.io/repository/bentoboxworld/) and [PlayPro CoreProtect](https://maven.playpro.com).
- Full third-party component and license links, the AirRide particle convention and space-mod audit references are in [THIRD_PARTY_NOTICES.md](THIRD_PARTY_NOTICES.md). BentoBox, BSkyBlock, CoreProtect, Paper, FAWE, WorldEdit, PlaceholderAPI, LuckPerms, Vault, EssentialsX, Chunky, spark, Oxygen System, Cosmonautics, Towny, GriefPrevention, Lands, Residence, Slimefun, AirRide and other names belong to their respective authors/projects; Starbeam is not affiliated with or endorsed by them.
- The space-mod comparison is a static audit of public source code; no code from those projects is copied or relicensed. Pinned commits and source references are in [docs/space-mod-algorithm-audit.md](docs/space-mod-algorithm-audit.md).

---

## Feedback and discussion

- Issues, reproducible configurations/logs, documentation fixes and code changes can be raised through Issues or Pull Requests; please read [CONTRIBUTING.md](CONTRIBUTING.md) first.
- For security issues, follow [SECURITY.md](SECURITY.md) and report privately rather than opening a public Issue with exploit details.
- Author: Tenfrend_b. Current version 1.0, 2026-12-20.
