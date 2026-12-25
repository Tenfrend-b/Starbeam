[简体中文](README.md) | **English**

# Starbeam

[![License: GPL v3](https://img.shields.io/badge/License-GPLv3-blue.svg)](LICENSE)
[![Paper](https://img.shields.io/badge/Paper-1.20.1-2b6cb0.svg)](https://papermc.io/)
[![Java](https://img.shields.io/badge/Java-17-orange.svg)](https://adoptium.net/)
[![Version](https://img.shields.io/badge/version-1.1-2f855a.svg)](CHANGELOG.en.md)

**A real-time maintenance and verdict engine for ultra-large-span airtight structures**

---

Starbeam is an airtightness verdict engine for the Minecraft ecosystem, with Paper as its primary platform. It continuously maintains an index of sealed air across a world region, answers **which sealed group the air at any coordinate belongs to and whether it is airtight**, and provides other plugins with query, region management, takeover classification, visualisation and audit capabilities.

Every time a player places or removes a block, the engine performs only local incremental updates: interior single-cell operations have a p50 of 0.0086 / 0.0017 ms, and closing a doorway to split a large group has a p50 of 0.585 ms. Large-span structures stay resident in memory — a cube-shaped shell with an edge length of 200 blocks has 7,762,392 cells of sealed air and is maintained using only 2,197 16³ pages. Queries carry revision freshness: when behind, they return `PENDING`, which is never treated as `SEALED`.

Starbeam's core idea is to first locate regions that can become airtight structures (**star-closed air A cells**: passable cells that encounter a barrier in all six directions; A cells connected through six neighbours form **groups**), then verify and maintain them over time, spreading the cost of a verdict across every modification. For the principles and implementation see [docs/10](docs/10-v1.1-architecture.en.md), [docs/12](docs/12-round2-algorithms.en.md), [ADR-010](docs/adr/ADR-010-tree-free-flood-v1.1.en.md).

Compared with conventional flood-fill detection, Starbeam's airtightness detection responds to player edits with unmatched timeliness: it almost always reacts within 5 ms to changes in an airtight structure, is fully capable of dynamic maintenance of airtight structures, and supports higher-level gameplay on top of its high performance.

## Contents

- [Quick start](#quick-start)
- [Features](#features)
- [Where Starbeam fits best](#where-starbeam-fits-best)
- [Performance at a glance](#performance-at-a-glance)
- [Comparison with space-mod airtightness and oxygen algorithms](#comparison-with-space-mod-airtightness-and-oxygen-algorithms)
- [Complementary Paper-ecosystem gameplay](#complementary-paper-ecosystem-gameplay)
- [Current limitations and boundaries](#current-limitations-and-boundaries)
- [Repository layout, build and tests](#repository-layout-build-and-tests)
- [Documentation map](#documentation-map)
- [Changelog](#changelog)
- [License and third-party notices](#license-and-third-party-notices)
- [Feedback and discussion](#feedback-and-discussion)
- [A note from the author](#a-note-from-the-author)
- [Acknowledgements](#acknowledgements)

---

## Quick start

### Installation

1. Download [dist/Starbeam-1.1.jar](dist/Starbeam-1.1.jar), **422,399 B**, SHA256 `68C26293018AEC5240709F4DAACE26B4DF84FEE5ED94EFACCAA2B2F3D39DFB8D`; it is also available from Releases, or you can build it yourself. `dist/SHA256SUMS.txt` lists the release artifacts.
2. Place it in the `plugins/` folder of a Paper 1.20.1 server, and delete old `Starbeam-*.jar` files so that multiple versions are not loaded at once.
3. Start once to generate `plugins/Starbeam/config.yml` and `plugins/Starbeam/lang/{zh-CN,zh-TW,en}.yml`.
4. Use `/starbeam regions`, `/starbeam at <x y z>` and `/starbeam api` to inspect runtime state; the complete command reference is in [GUIDE.md](GUIDE.en.md).

Back up `plugins/Starbeam/starmap/` and `plugins/Starbeam/group-archive/` before upgrading. The group archive is currently v2, and `.sbm` v2 remains loadable; older group archive v1 must be rebuilt from `.sbm` or the real world. For compatibility notes see [GUIDE.md](GUIDE.en.md).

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

`selftest` assumes the test area is in a loaded region and starts with `A=0`; `status` and `regions` can be called at any time; `audit` and `auditdeep` answer asynchronously. For on-site acceptance, use `/starbeam glass`, `/starbeam viz`, `/starbeam at` and `/starbeam groups`.

### Requirements and compatibility

- **Platforms**: the primary target is Paper 1.20.1 (Java 17); the same Bukkit-family jar covers Spigot, Bukkit, Purpur and Folia. Sponge, Fabric, Forge and NeoForge have separate adapters that share the same engine and the `starbeam-platform` service layer.
- **MC versions**: 1.20.1 / 1.20.4 / 1.20.6 / 26.1.x–26.3; 1.21.x is not supported for now. The required Java version is 17 / 21 / 25 by MC version. See [dist/PLATFORMS.md](dist/PLATFORMS.en.md) for platform coverage and verification scope.
- **Optional integrations**: BentoBox/BSkyBlock per-island binding and CoreProtect CE as a supplementary event source; both are compiled as `provided` and not distributed with the jar. Paper-ecosystem-specific BentoBox/CoreProtect/`island` integrations do not apply to other platforms.
- **Live verification**: Paper 1.20.1, Folia 1.20.1, Sponge 1.20.6, Fabric 1.20.1, Forge 1.20.1 and NeoForge have been verified on live servers; remaining platforms have compile, unit-test and structure verification.

---

## Features

### For servers and players

- **Ultra-large span**: each region axis spans 16–1024; a single group can contain millions of A cells. Block-by-block building, edits, openings and whole-batch changes use the same maintenance path.
- **State semantics**: `SEALED` / `OPEN` / `PENDING` / `UNAVAILABLE`; `PENDING` means the data is not ready and is not a safety verdict.
- **Independent StarMap per island**: `regions.mode: islands` automatically creates a region for each live BentoBox island; `multi` + `regions.list` define explicit regions.
- **Layout validation**: at startup and after BentoBox create/reset/range change, every island map must fully cover its protection range and regions must be pairwise non-overlapping; a violation prints `Starbeam FATAL` and shuts the server down.
- **Load and unload on demand**: `preload` loads everything; `preload-owners` preloads by island-owner UUID; the rest stay UNLOADED and load on demand. `unload` saves `.sbm` and the group archive before releasing.
- **Policy and takeover**: `passable-list` / `barrier-list` classification policies; once a `BlockStateOracle` is registered, the oracle takes over classification of every coordinate. Same-class replacement (PASSABLE→PASSABLE, etc.) causes zero engine updates.
- **Deferred coalescing**: while the worker is backlogged, events are merged by coordinate (`SyncCoalescer`); once the region is quiescent again, it reads the final world once and submits one final diff — positions are never dropped, and stale state is never used for a diff.
- **Diagnostics and visualisation**: `/starbeam status|regions` do not grab the engine lock, and `audit` / `auditdeep` run asynchronously; `viz` displays A cells and ghost air with particles; `glass` uses an independent flood fill to audit physical enclosure.
- **Per-edit performance tracking**: `diagnostics.track-player` records each placement/removal, with p50/p95/p99, slow-point alerts and CSV export.
- **Localisation**: zh-CN / zh-TW / en; priority `STARBEAM_LANG` > `-Dstarbeam.lang` > config `language`.

### For plugin developers

- **Public API**: `StarbeamAPI` (Bukkit ServicesManager): `query` / `verdict` / `isSealed` / `groupAt` / `groups` / `regions` / `regionAt` / `loadRegion` / `unloadRegion` / `registerBlockStateOracle*` / `notifyBlockChanged(s)` / `awaitCurrent` / `requestResync`.
- **Archives**: `.sbm` v2 StarMap and group archive v2 (atomic writes, strict validation, warm load, automatic save on shutdown).
- **Event inputs**: Bukkit block events, the CoreProtect pre-log bridge and external notifications; after batch changes by FAWE/WorldEdit and similar tools, call `notifyBlockChanged(s)`.
- **Multiple platforms**: `starbeam-platform` provides multi-region routing, the event bridge, takeover oracle, command service, archives, audits and i18n; the shared bridge module `starbeam-bridge` provides `SyncCoalescer` / `FlushPolicy` / `WorldKey`.
- **Docs and tests**: for architecture see [docs/10](docs/10-v1.1-architecture.en.md), [docs/12](docs/12-round2-algorithms.en.md) and [ADR-010](docs/adr/ADR-010-tree-free-flood-v1.1.en.md); for usage and integration see [GUIDE.md](GUIDE.en.md); for maintenance and release see [MAINTAINING.md](MAINTAINING.en.md). The repository has 213 automated tests.

---

## Where Starbeam fits best

Starbeam's ideal environment is a world where **most of the StarMap is empty**: the vast majority of cells in the region are `PASSABLE`, with sparse barriers — skyblock, bases built in open air, space stations. What matters is the distribution of the StarMap itself: as long as most blocks are passable, it makes no difference to the algorithm whether the terrain is void, water, or rock classified as passable.

If the vast majority of blocks are classified as `BARRIER` (for example, if the whole surface is classified as barrier), verdicts still work, but cold start, memory use and per-page complexity all increase; all current data comes from skyblock-like worlds and geometry benchmarks, and dense barrier terrain has no dedicated measurement yet. Before use, measure the actual cost with `/starbeam perf` and `/starbeam glass`, then decide on region sizes, load policy and classification policy.

---

## Performance at a glance

> Full data and definitions: [ROUND2_PERF_SUMMARY.md](benchmark-suite/results/v1.1/ROUND2_PERF_SUMMARY.en.md), [ROUND2_BENCH.md](benchmark-suite/results/v1.1/ROUND2_BENCH.en.md), [SCENARIOS.md](benchmark-suite/results/v1.1/SCENARIOS.en.md). Capability boundaries: [DEGRADATION.md](benchmark-suite/results/v1.1/DEGRADATION.en.md). Data reliability audit (value checks, definitions and provenance, 2026-12-22): [PERF_DATA_AUDIT.md](benchmark-suite/results/v1.1/PERF_DATA_AUDIT.en.md). Single-cell operation n=1000 supplementary samples and protocol: [n1000_samples.csv](benchmark-suite/results/v1.1/round2_n1000_supplement/n1000_samples.csv), [protocol.txt](benchmark-suite/results/v1.1/round2_n1000_supplement/protocol.txt).

A cube-shaped shell with an edge length of 200 blocks has 7,762,392 A cells. Starbeam maintains it with 2,197 16³ pages and 2,197 ownership blocks.

The following are pure engine probe times, excluding tick scheduling, the event bridge and the network; p50/p95/p99 are single-operation times, and total time is the cumulative time of the whole flow.

| Operation | n | Single-operation p50 / p95 / p99 | Total |
|---|---:|---|---:|
| Place one block inside the room, A−1 | 1000 | **0.0086 / 0.0162 / 0.0400 ms** | 10.60 ms |
| Remove one block inside the room, A+1 | 1000 | **0.0017 / 0.0033 / 0.0088 ms** | 2.14 ms |
| Break one block in the outer shell | 1000 | **1.22 / 2.25 / 3.35 ms** | 1,417 ms |
| Put the removed block back | 1000 | **0.150 / 0.298 / 0.458 ms** | 169.2 ms |
| Close a doorway, one A− causing a large-group split | 1000 | **0.585 / 1.29 / 1.84 ms** | 695.0 ms |
| Open a doorway, one A+ causing two large groups to merge | 1000 | **0.0178 / 0.0385 / 0.0773 ms** | 21.75 ms |
| Build a whole partition wall block by block, 39,204 steps | 39,204 | **0.0259 / 0.0524 / 0.1112 ms** | 1,579 ms |
| Dismantle a whole partition wall block by block, 39,204 steps | 39,204 | **0.0079 / 0.0144 / 0.0527 ms** | 526.6 ms |
| Place blocks at random inside the group: 32³ box, 1,500 steps | 1,500 | **0.0036 / 0.0124 / 0.0207 ms** | 7.28 ms |
| Place blocks at random inside the group: 64³ shell, 600 steps | 600 | **0.0083 / 0.0168 / 0.0279 ms** | 6.19 ms |
| Build a shell block by block `shell64`, 23,064 steps | 23,064 | **0.0032 / 0.0232 / 0.0343 ms** | 135.8 ms |
| Dismantle a shell block by block `shell64`, 23,064 steps | 23,064 | **0.0016 / 0.2267 / 0.3340 ms** | 748.4 ms |

- **Single-cell operations** enter the sub-millisecond range: interior placement/removal p50 0.0086 / 0.0017 ms; a doorway close causing a `shell200` large-group split p50 0.585 ms (n=1000).
- **Whole-batch operations**: a whole partition wall (39,204 cells) in one batch: build p50 1,227 ms, dismantle p50 68.4 ms; a single-pipe 3×3 cross-section batch cut p50 0.116 ms (stress ×40).
- **Lifecycle** (`shell200`, A=7,762,392): one-shot index build p50 662 ms; block-by-block creation of 235,224 cells totals 5.59 s; batch teardown 22.1 s; block-by-block teardown 111.9 s (the heavy tail comes from flood and page rebuilds).
- **Paper live** (1.20.1 / JDK 17 / 2 GB heap): 180 seconds of every-tick high-frequency edits produced 3,617 operations and 1,851,904 edits; pending peaked at 39,203; there were 0 watchdog events and every oracle check passed. See [stress-live/REPORT.md](benchmark-suite/results/v1.1/stress-live/REPORT.md).
- **Independent checks**: the final engine full run took 247.9 s and produced 21,066 CSV rows; `verify()` passed all 833 calls, the engine oracle matched 138 comparisons and the independent oracle matched 3,746 comparisons.

### Brick-HDT verdict core (v1.1 fusion)

Since 2026-12-25 `starbeam-engine` also ships a compact Brick-HDT airtightness core (`dev.starbeam.engine.brick`):
32³ brick port summaries plus fully dynamic HDT connectivity, extended with **lazy 16³ sub-brick two-level summaries,
allocation-free hot-path composition and parallel initial labelling of mixed-brick worlds**. In paired same-machine
benchmarks, 512³/1024³ single-cell updates average **0.244 / 0.242 ms** (airtight-engine 0.341 / 0.361 ms), all nine
batch phases are faster in mean, initial heap is 68 / 212 MiB (on par with airtight), the independent cell-by-cell
oracle passes **803,198 checks**, and the full reactor passes **369 tests / 0 failures**. See
[benchmark-suite/results/v1.1/brick-hdt/REPORT.md](benchmark-suite/results/v1.1/brick-hdt/REPORT.md) for the report and
reproduction commands. The existing `SealEngine` A/group/boundary/archive and dual-snapshot paths are unchanged;
the Brick-HDT core is available as the compact airtightness-only backend for large worlds (`brickbench`, `brickbatch`,
`brickselftest` in the standalone jar).

---

## Comparison with space-mod airtightness and oxygen algorithms

| | Most space mods | Starbeam |
|---|---|---|
| Starting point | Flood outward from an oxygen generator or gas source | First find star-closed candidate regions, then verify and maintain them over time |
| Trigger | Periodic or per-tick rescan by a machine | Event-driven incremental maintenance; backlog coalesces pending positions and submits one final diff after recovery |
| Scope | Set by the machine and mod configuration; usually a service cap | 16–1024 per axis per region; multiple regions and islands; a single group can reach millions of A cells |
| Geometry | Per-face verdicts; slabs, stairs, doors, fences and leaves can be handled per face | One binary value per block: `PASSABLE` / `BARRIER` |
| Gameplay | Integrated oxygen, temperature, gravity, spacesuits and related mechanics | Sealed geometry and index/API only; produces and consumes no oxygen |

Starbeam's idle cost: no periodic rescan is scheduled when nothing changes, but the StarMap, group index and page structures stay resident in memory, increasing memory use. Full mod data and the minimal-cap matrix are in [kernel-mincap-all/REPORT.md](benchmark-suite/results/kernel-mincap-all/REPORT.md).

Division of responsibilities: mods solve local oxygen service with machines and gameplay caps; Starbeam solves real-time incremental airtightness indexing and programmable queries for a whole region. Mods are more direct for per-face geometry, oxygen gameplay and zero cold start; continuously edited large spaces, multiple rooms, multiple islands and API scenarios are Starbeam's strengths.

---

## Complementary Paper-ecosystem gameplay

Except for BentoBox and CoreProtect, the other plugins are not dependencies of Starbeam and are not distributed with the repository.

| Plugin / gameplay | Integration |
|---|---|
| **BentoBox + BSkyBlock / AcidIsland** | Built-in optional integration: `regions.mode: islands` automatically creates an independent StarMap for each live island, listens for create/reset/range change, and supports `preload-owners` |
| **CoreProtect (CE)** | Built-in optional integration: `CoreProtectPreLogEvent` as a supplementary trigger; the real world is read on the next tick, idempotent with Bukkit events |
| **FastAsyncWorldEdit / WorldEdit** | API level: after batch paste, replace or delete, call `notifyBlockChanged(s)` |
| **Oxygen System / Cosmonautics and similar space gameplay** | API level: handle oxygen, temperature, gravity and breach damage; use `query` / `awaitCurrent` to judge airtightness, and `groups()` to assign by compartment |
| **PlaceholderAPI** | API level: write an expansion on `StarbeamAPI` to expose state to scoreboards, Tab or chat |
| **LuckPerms / Vault** | Use `query` / `awaitCurrent` as a condition for permissions or billing; `starbeam.admin` controls admin commands |
| **Towny / GriefPrevention / Lands / Residence** | API level: create/load/unload StarMaps by territory boundaries; current automatic binding is only for BentoBox |
| **Slimefun / furniture and decoration plugins** | List shell materials explicitly in `barrier-list`, or use `BlockStateOracle` to distinguish shell and interior (interior replacement causes zero engine updates) |
| **Chunky / spark** | Operations: Chunky pre-generates chunks; spark profiles the main thread and worker, alongside `/starbeam perf` for locating slow points |
| **EssentialsX** | No hard coupling; can be combined with airtight-base portals or safe-zone gameplay |

---

## Current limitations and boundaries

- The block model is binary per block; it does not distinguish slabs, stairs, doors, fences, leaves or mod blocks per face.
- It does not provide oxygen, temperature, gravity, pressure, spacesuits, oxygen consumption or breach airflow; these require other plugins built on the API.
- It does not follow moving contraptions from Create or other mods; regions are fixed in world coordinates.
- It relies on event and notification coverage; edits that bypass every channel are not seen in real time. `PENDING` reflects only changes that have been accepted but not yet settled.
- Star closure is defined by six-direction sight lines and does not guarantee flood-fill enclosure; for strict physical enclosure, combine with the flood audit of `/starbeam glass`.
- Cold start is a synchronous scan on the main thread; large regions cause startup pauses and may trigger Paper Watchdog warnings.
- 1024³ is the single-map limit; dense pages have a theoretical memory cost of about 9 GiB, and the real workable A density depends on the JVM heap and shape.
- There is one writer worker per region; multiple regions can run in parallel, while work inside one region is serial. Connected space across region boundaries is not merged into one group.
- Group archive v1 has no offline migration tool; `TOPOLOGY_PENDING` and `BOUNDARY_PENDING` are not enabled. For verification scope and remaining performance costs see [DEGRADATION.md](benchmark-suite/results/v1.1/DEGRADATION.en.md) and [ROUND2_BENCH.md](benchmark-suite/results/v1.1/ROUND2_BENCH.en.md) §11.

---

## Repository layout, build and tests

```text
starbeam/
├── README.md / README.en.md                       # Chinese / English
├── GUIDE.md / GUIDE.en.md; MAINTAINING.md / MAINTAINING.en.md; IMPLEMENTATION.md / IMPLEMENTATION.en.md (bilingual)
├── GLASS_HOUSE_AUDIT.md / .en.md; SHAPE_BENCH.md / .en.md   # bilingual; 1.0-era measurements and audits
├── CHANGELOG.en.md + CHANGELOG.zh-CN.md (CHANGELOG.md is the language index)
├── CONTRIBUTING.md / .zh-CN.md; SECURITY.md / .zh-CN.md; THIRD_PARTY_NOTICES.md / .zh-CN.md
├── LICENSE
├── benchmarks/                                    # 1.0 raw data and reproduction notes (bilingual README)
├── benchmark-suite/                               # Round 2 reports, aggregates, complete raw data/logs/probe sources (entry: results/RAW_DATA.md) and re-run scripts
├── dist/Starbeam-1.1.jar + Starbeam-1.1-standalone.jar + Starbeam-1.0.jar + SHA256SUMS.txt
├── docs/                                          # design, algorithms and audits: 10, 11, 12, ADR-010; 00–07 are early design records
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
mvn -o -q clean package                        # clean build; target/ and dist/ come from the same source
```

- Current version 1.1; `SealEngine.java` SHA256 `31E585687CEB82BD69CDE2E840C839E3CF665F5AB06F458DFB472CE5CC91D206`.
- Headless host: `java -jar dist/Starbeam-1.1-standalone.jar smoke|bench|geometries|extreme|serve|run`; see [starbeam-standalone/README.md](starbeam-standalone/README.md) for details.
- Benchmark data and verification: `benchmark-suite/results/v1.1/`; per-file SHA-256 and verification/restore instructions are in [RAW_DATA.md](benchmark-suite/results/RAW_DATA.md). CI runs `mvn -B test` on push/PR and uploads the plugin jar.

---

## Documentation map

Every document directly referenced in the text and in this table has a Chinese and an English version; each page has a language switcher at the top. Most documents use `*.md` for Chinese and `*.en.md` for English; reports whose original language is English use `*.md` for English and `*.zh-CN.md` for Chinese.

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
| Structural characteristics and difficult cases | [PAGE_TOPOLOGY.md](benchmark-suite/results/v1.1/PAGE_TOPOLOGY.en.md), [ROUND2_PERF_SUMMARY.md](benchmark-suite/results/v1.1/ROUND2_PERF_SUMMARY.en.md), [SCENARIOS.md](benchmark-suite/results/v1.1/SCENARIOS.en.md) |
| Paper live records | [live-smoke/REPORT.md](benchmark-suite/results/v1.1/live-smoke/REPORT.md), [stress-live/REPORT.md](benchmark-suite/results/v1.1/stress-live/REPORT.md) |
| Version history and upgrade notes | [CHANGELOG.en.md](CHANGELOG.en.md) |
| Audit record for the space-mod comparison | [docs/space-mod-algorithm-audit.md](docs/space-mod-algorithm-audit.en.md) |
| 1.0-era historical records | [SHAPE_BENCH.md](SHAPE_BENCH.en.md), [GLASS_HOUSE_AUDIT.md](GLASS_HOUSE_AUDIT.en.md), [benchmarks/README.md](benchmarks/README.md) |

---

## Changelog

See [CHANGELOG.en.md](CHANGELOG.en.md) for version history, per-round changes and upgrade notes.

---

## License and third-party notices

- Starbeam source and documentation are licensed under **GNU GPL v3.0 or later** (`GPL-3.0-or-later`); see [LICENSE](LICENSE). Copyright (C) 2026 Tenfrend_b and Starbeam contributors.
- The repository contains no third-party jars; Maven resolves dependencies from PaperMC, CodeMC (BentoBox) and PlayPro (CoreProtect). BentoBox and CoreProtect are optional compile-time `provided` integrations. Full third-party components and licences are in [THIRD_PARTY_NOTICES.md](THIRD_PARTY_NOTICES.md).
- The space-mod comparison is based on a static audit of public source; no code was copied or relicensed. Fixed commits and references are in [docs/space-mod-algorithm-audit.md](docs/space-mod-algorithm-audit.en.md).

---

## Feedback and discussion

- For usage issues, reproducible configs and logs, documentation fixes or code changes, open an Issue or Pull Request; please read [CONTRIBUTING.md](CONTRIBUTING.md) first.
- Report security issues privately as described in [SECURITY.md](SECURITY.md); do not open public Issues with exploit details.
- Author: Tenfrend_b. Current version: **1.1**.

---

## A note from the author

> Back in 2020, the Minecraft server I played on most was one called “Diamond Planet”. It combined RPG, Diamond Continent, skyblock and tempering gameplay, and it was a lot of fun. It has since shut down. One of its sub-modes was called the Space Station: a skyblock world re-themed around outer space. Every room on the station had to be sealed, or you took vacuum damage. That was the first time I understood the word “airtightness”.
>
> The Space Station had a flaw I have never been able to forget: a sealed compartment could hold at most 100 blocks. One hundred blocks. That is a very small home. I understand the choice the server owner had to make: in an age before AI, it was extremely hard to step outside the flood-fill mindset when computing building airtightness, and a large volume limit would have hurt server performance badly. But I was not willing to accept it. Since then I have kept thinking about airtightness and about how to build a large-span, high-performance airtightness algorithm that could support compartments of hundreds, thousands or even millions of blocks.
>
> I thank AI for letting five years of intuition finally crystallise into a workable large-span, high-performance algorithm. I thank DeepSeek 4.1 flash 1214 for letting me see my own intellectual work take shape before my eyes. I thank the Qwen open platform for the 300 RMB free credit it offers students. I stand on the shoulders of giants, and the current of the times gave me the chance to realise this dream.
>
> You can read [How Starbeam achieves large-span airtight structures](docs/starbeam-performance-origins.en.md) to learn how this large-span, high-performance algorithm works. The concepts of “star-closed air” and “groups” came from me originally. The first implementation based on my raw idea did not perform nearly as well; with remarkable intuition and speed, AI explored the potential of the prototype and pushed its performance to the limit. I thank DeepSeek once more: without DeepSeek, this level of accessible intelligence would not exist, and Starbeam would not exist.
>
> I will always be a faithful Minecraft player. Server owners are welcome to use this airtightness engine to support advanced space gameplay. If you are preparing to launch a server with such gameplay, please let me know; I will be its most loyal player.

---

## Acknowledgements

> Thanks to the Starlight team and their Starlight mod. Starlight showed me that the performance cost of sky light can be made very small. That led me to think of the six faces along X, Y and Z as a kind of unusual “sky”. This is what guided me to propose the concept of **star-closed air**. From star-closed air I gradually built groups, boundary trees, pages and other concepts; early structures such as boundary trees were not carried into the current version because their performance was not good enough. But it was Starlight that gave this project its initial direction. My sincere thanks to the Starlight team and their work: their effort sparked the original inspiration. Without Starlight, there would be no Starbeam.
