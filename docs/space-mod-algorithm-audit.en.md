[简体中文](space-mod-algorithm-audit.md) | **English**

# Source-code audit of Starbeam and space-mod airtightness algorithms

> **1.1 note (2026-12-21):** This audit is based on **Starbeam 1.0** (the tree implementation); 1.1 only changes the A/group maintenance structure to a tree-free 16³ page component graph / in-group multi-source flood. **The A/B/SEALED semantics, whole-cell binary classification and region/API/event model are unchanged**, so the comparative conclusions still apply; for 1.1 performance/architecture see [docs/10](10-v1.1-architecture.en.md), [IMPLEMENTATION.md](../IMPLEMENTATION.en.md) and the forthcoming `benchmark-suite/results/v1.1/PERF.md`.

> This report is the full basis for the “Comparison with space mods” section of [README](../README.en.md). Audit subjects: Starbeam 1.0, Galacticraft (GTNH), Ad Astra, Create: Northstar Redux; the method is a static source/architecture audit and theoretical upper-bound analysis, with no same-condition benchmark against the mods on the same server (see §0 and §5.1).

Audit date: 2026-12-20  
Scope: static audit, complexity analysis and theoretical memory estimation at the source and existing-documentation level only. No game server was started, and no same-condition benchmarks were run for the mods.

## 0. Conclusions

**Starbeam is not an “all-round superior replacement” in every dimension.** It and ordinary space mods do not solve exactly the same problem:

- Ordinary space mods usually ask: **“Starting from this oxygen generator, which breathable cells can be filled with oxygen, and at most how many cells can be filled?”**
- Starbeam asks: **“In this pre-built whole-domain map, which sealed group does the air at any position belong to, and is that group airtight right now?”**

Therefore Starbeam has principled advantages in **whole-world incremental maintenance, convergence latency after single-cell edits, ultra-large closed spaces and a general API**; it is actually coarser than mods in **fine geometry of block faces, moving machinery, and gameplay semantics such as oxygen/temperature/consumption**; it is clearly heavier on **cold start**; and **memory and queries** are not unconditionally cheaper or faster either.

In one sentence:

> A mod is “a local oxygen service-range solver with an explicit cap”; Starbeam is “a resident, continuously updated index of dynamic sealed groups across the whole region that can be queried at any position”. They are different architectures, not a pure upgrade to the same track.

---

## 1. Audit subjects and evidence methodology

| Name | Audit snapshot | Version scope |
|---|---|---|
| Starbeam | Workspace `starbeam` v1.0 source and docs | 1.0 |
| Galacticraft family | GTNewHorizons/Galacticraft `master`, commit `4cbe3c5599c3b1ed2d4287764ee2f09a23238349` | GTNH maintenance branch; also spot-checked Legacy 1.12's `ThreadFindSeal`, whose core is still layer-by-layer flooding |
| Ad Astra | terrarium-earth/Ad-Astra `1.21.1`, commit `45abf0ec05ea837c3df457f42ae440b6675e9cf0` | Current 1.21.1 branch |
| Create: Northstar Redux | Astronauts-of-Create/Northstar-Redux `1.20.1/dev`, commit `5c32a58b66e6910f83339cdd0456cb94b8f73bbc` | 1.20.1 development branch |

Pinned-version source links on GitHub are at the end of this document. Line numbers mentioned below refer to the extracted source snapshots in this directory.

---

## 2. First, revisit Starbeam's main algorithm

Starbeam's final verdict is not a one-off “flood fill from outside”; instead it continuously maintains a **derived index** at runtime:

1. **Binary classification.** Each block has only one of two identities, PASSABLE / BARRIER, decided by config or `BlockStateOracle`.
2. **Star-closed candidate A.** A passable cell qualifies as an A cell only if it hits a barrier in all six directions ±X, ±Y, ±Z. The minimum/maximum barrier value of each axis line is stored as a summary, so the check is usually six comparisons and does not need to actually scan the ray.
3. **The six-adjacent connected component of A is a group.** A group boundary is the cells face-adjacent to the group but not in it.
4. **No “non-A passable boundary cell” in the group ⇒ SEALED; otherwise OPEN.** Six-direction star closure is only candidate eligibility; curved paths can still go around, so the whole group's boundary must be checked in the end.
5. **Incremental maintenance.** Changing one cell requires only collecting candidates on the six axial rays through it and computing the A increment and decrement; then a per-cell one-bit “parent direction” implicit tree is pruned, contact closure is performed and reroot repairs the group. Only batch deletions of very large groups take multi-source BFS for connectivity plus in-page parallel orientation; any inconsistency triggers a whole-domain rebuild.
6. **Event → diff → single-writer worker.** Events are aggregated on the next tick and compared against the real world state and the StarMap; only actual classification flips are submitted. Each region has a single worker, bounded queue, revision and freshness gate, returning PENDING if it has not caught up.

The key to performance is not a single mysterious acceleration but: **only look at affected cells, turn global queries into local checks, reuse conclusions, look up neighbours in contiguous memory, modify groups locally instead of restructuring them, and move heavy work to the worker.**

---

## 3. What the three mods actually do

### 3.1 Galacticraft family: budget-limited layer-by-layer search starting from the vent

The entry point is `TileEntityOxygenSealer`: after its cooldown expires, the sealer periodically calls `OxygenPressureProtocol.updateSealerStatus`, which constructs `ThreadFindSeal`. The name contains Thread, but in the current source the multithreading switch is commented out, and the constructor calls `check()` directly; one cannot take “the class name says thread” as meaning it runs on a background thread.

Core of `ThreadFindSeal`:

- Starting from the cell above the sealer, it expands layer by layer in a current-level/next-level manner (BFS).
- For each layer it visits six faces. It continues on air, breathable air and various air-permeable partial blocks; it stops at solid/enclosed faces.
- It maintains a `sealed` boolean and sets it to false when it finds a path to outside air.
- Each sealer has a check budget: `TileEntityOxygenSealer.getFindSealChecks()` returns about 1250 checks; when the search encounters another sealer in the same space, it adds that sealer's budget too. `checkCount` is consumed per “face checked”, not per room volume.
- Once sealed, it replaces air cells inside the room with `breatheableAir`/`brightBreatheableAir` world blocks; when the seal is broken it changes them back. This stores oxygen state in world blocks and also incurs world-update cost.

**Geometric precision is its strength:** `canBlockPassAirCheck` judges whether a face is sealed according to the approach direction, and specifically handles `IPartialSealableBlock`, slabs, farmland, pistons, glass, leaves, wool, sponges and so on. It is not “a block has only one overall passable/non-passable classification”, but rather **a block can seal one face and not another**.

**Performance model:** each active sealer re-traverses the air region on every recheck, with object allocation and a check budget; but the budget and cooldown limit its per-pass cost. There is no long-lived global connected group/tree/slowly updated index.

### 3.2 Ad Astra: flooding from the machine every 100 ticks with a 6000-cell cap

`OxygenDistributorBlockEntity.serverTick` calls `tickOxygen` every `distributionRefreshRate` (default 100 ticks = 5 seconds). `tickOxygen` calls `FloodFill3D.run(level, cell adjacent to the machine, limit, TEST_FULL_SEAL, true)`, then passes the returned position set to `OxygenApi.setOxygen(..., true)`.

`FloodFill3D`:

- `LongArrayFIFOQueue` is the queue, and `LongOpenHashSet`/`LongLinkedOpenHashSet` record visited positions;
- starting from the origin, it checks six neighbours;
- the default cap is `MachineConfig.maxDistributionBlocks = 6000`;
- `TEST_FULL_SEAL` is not a final “is the whole room sealed” check; it is a predicate for **whether a single adjacent block can be passed by the flood**: air and blocks with a passable tag can pass; full collision blocks block; slabs/doors and the like have their contact-face shape and vertical air checked.

Key source fact: after getting `positions`, `tickOxygen` **unconditionally** calls `setOxygen(...true)` and saves `lastDistributedBlocks`; when the returned set reaches the cap, what follows only possibly triggers `AirVortex`, and neither “reached the cap” nor “loop closure” is used as a condition to refuse oxygen filling. That is, according to the current 1.21.1 source, what it actually computes is **the machine-reachable service volume with a cap of 6000**, rather than returning a strict `SEALED/OPEN` boolean proof. The in-game usage note says it “should be placed in a fully sealed structure”, but the algorithm itself does not treat that as a precondition assertion.

**Memory/performance characteristics:**

- `PlanetHandler` uses a `HashMap<BlockPos, PlanetData>` to store every position whose oxygen/temperature/gravity deviates from the planet default; keys are boxed `BlockPos`, values are `PlanetData` objects. This map is also part of the save data.
- Each distributor also has its own `HashSet<BlockPos> lastDistributedBlocks`. So each cell is not only a numeric value but is accompanied by at least several Java objects and HashMap/HashSet nodes.
- Every 5 seconds it scans at most 6000 cells, all within the same `serverTick`, which is “periodic peak” overhead; between two refreshes, a verdict after a hole is punched may lag by up to one refresh period.

### 3.3 Create: Northstar Redux: per-face BFS sliced by tick

`OxygenSealerBlockEntity.tick()` calls `sealer.processSeal(...)` every tick. `ProgressiveBlockSealer`:

- uses `LongArrayFIFOQueue` as the BFS queue, and `Long2LongOpenHashMap visited` also records parent pointers to draw the leak path.
- starting from the sealer origin (or the cell adjacent in the specified direction), it performs a face-occlusion check `isAirOccluded` on six directions. It checks two faces: the face of the current cell toward that direction and the neighbour's face in the opposite direction; it also respects `SealableBlock` and block face shape. It handles permeable tags such as leaves too.
- by default it dequeues and checks at most 128 cells per tick (`sealerBaseCheckBlocksPerTick`), with an absolute cap of 4096 (`sealerMaxCheckedBlocksPerTick`); one complete search can continue across multiple ticks. After completion it waits `checkDelay=20` ticks before starting the next one.
- when the search completes: `hasLeak = !queue.isEmpty() || visited.size() > maximumSealed`. That is, **either the queue was not exhausted or the volume cap was exceeded counts as a leak**; the excess block is not treated as sealed.
- if sealing succeeds, all keys of `visited` are copied into `sealedBlocks` (fastutil `LongOpenHashSet`). `isSealed` is just a lookup in this set.
- the default oxygen sealer capacity cap is `oxygenSealerBlocksPerRpm = 16` × the absolute RPM; the moving-contraption default cap is `oxygenSealerMaxContraptionSealed=4096`. Create's moving contraptions run the same algorithm in the contraption's local world via `MovingOxygenSealer`.

It adheres more strictly than Ad Astra to “only a complete traversal within the cap counts as sealed”, but it is still **one `sealedBlocks` per sealer**; multiple sealers covering the same air store and scan it repeatedly. It is time-smoothed (sliced) rather than scanned all at once like Ad Astra.

---

## 4. Fundamental differences

### 4.1 Different problem definitions: local oxygen service range vs global seal verdict

Mod algorithms must start from **some oxygen generator**. If a room has no machine, or the machine cannot reach it, they have no global answer to “is this air cell sealed”. Their volume is also constrained by game-balance/performance caps (Ad Astra 6000 cells, Northstar by RPM, Galacticraft check budget).

Starbeam is not bound to an oxygen generator. It builds a resident A set, groups, per-cell parent-child direction and group-boundary cache for the whole finite region, can answer queries at any position, and can also list all groups. In theory one region can have many disconnected rooms, without placing a machine in each room one by one.

### 4.2 Different algorithmic paradigms: repeated full BFS vs precomputation + incremental dynamic connectivity

Ordinary mods **re-run a flood fill / BFS over the whole region from the source each time**. They need to do so because they are aimed at computing a local service volume after a machine is placed, and block-shape checks are complex and edit events may not all be hooked.

Starbeam first maintains an A set of “passable and hitting a barrier in all six directions”, then treats the six-connected components of A as groups, incrementally maintained by a per-cell 3-bit parent direction and a per-group boundary cache. An ordinary single-cell change does not need to traverse the whole room; it only recomputes candidates on six axial rays, then does a local tree cut/contact closure/merge.

So Starbeam has an order-of-magnitude algorithmic advantage in **continuous, high-volume single-cell editing**; but this is not “constant-factor optimization of the same algorithm”—it changes the problem from “recompute per operation” to “maintain a state index”.

### 4.3 Different geometric semantics: per-face checks vs whole-cell binary classification

- Galacticraft, Ad Astra and Northstar all check collision shape or face occlusion: slabs, stairs, fences, doors, leaves and special mod blocks can **seal some faces and not others**, or let air through.
- Starbeam's classification is **one BARRIER/PASSABLE per cell**, with no model for “this cell is sealed toward +Y but not toward +X”; `BlockStateOracle` also receives only coordinates and material, so it cannot give different answers based on approach direction. It abstracts blocks into cells, which is the precondition for using compact 64-bit values and simple 6-adjacency, and also its semantic cost.
- Therefore, in the dimension of “precisely simulating block-shape contact faces”, mods are not crushed by Starbeam; they are richer.
- Starbeam can treat “unknown mod transparent blocks” as barriers by default, or configure/implement a custom oracle; but that requires maintenance policy, not automatic understanding of collision shapes.

### 4.4 Different update timing: timed snapshots vs per-batch increments

- Galacticraft has a cooldown and a budget, Ad Astra recomputes every 5 seconds, and Northstar slices across ticks and waits 1 second after completion. They are closer to “re-converging after some time”.
- Starbeam has an event bridge: the next tick aggregates actual changes, the worker applies them and publishes a new revision. Queries explicitly return PENDING when not caught up, and never treat old state as Current.
- The cost is that Starbeam must be able to receive all world changes (Bukkit events, the CoreProtect bridge, external plugins' `notifyBlockChanged(s)`), otherwise the index may lag; a mod's timed full rescan inherently sees the latest world and does not depend on fine-grained notifications.

### 4.5 Different performance-optimization focus: spreading out cost vs removing cost

- The core engineering tools of mods are **caps + slicing/throttling + local service scope**: Ad Astra at most 6000 cells at once every 5 seconds; Northstar does only a slice each tick; Galacticraft has a check budget and cooldown. This is like “sharing out/limiting one big cleanup”; it does not eliminate the O(room volume) work of each rescan.
- Starbeam's core is **not rescanning**: it handles only candidates affected by the change, repairs only affected tree branches, and reuses caches. It performs `O(affected part)` local updates; only very large deletions/abnormalities pay the full O(N) bill.

---

## 5. Item-by-item comparison: speed, memory, cold start, warm load, scope

### 5.1 Computation speed

| Criterion | Starbeam | Ordinary space mods | Assessment |
|---|---|---|---|
| Computation after a single-cell edit | Local candidates + tree/contact repair; ordinary single-cell edit on the 200³ shell about 0.2–0.5 ms, live glass-house worker p50 about 0.067 ms | No increment per edit; waits for the next periodic scan, BFS over the whole volume | For frequent edits and large spaces, Starbeam has a principled advantage (less work, not just a faster constant) |
| Worst single operation | Breaking a large shell of 7.7M A still takes about 160–350 ms; whole-domain rebuild can reach seconds; first large-group query after cache invalidation about 20 ms | Bounded by caps; Ad Astra floods 6000 cells per pass, Northstar cap 4096/tick, GC has a check budget/waits when exceeded | Starbeam's worst case exists and can be heavier than one mod pass; not all inputs are faster |
| Idle CPU | Nothing to do when nothing changes; state is not maintained by a full scan every tick | Ad Astra/GC/Northstar all periodically rescan while active | Starbeam is usually cheaper over long idle periods, but this is a consequence of the event-driven architecture |
| Query | Reads the binary map/A index/group cache; a SEALED cache hit can reach microseconds | Ad Astra is a HashMap lookup; GC reads world blocks/cache; Northstar is LongHashSet contains | All are O(1) order, no clear winner; Starbeam's advantage is general queries and freshness, not faster queries per se |
| Change visibility latency | Next-tick event + worker completion makes it Current | Ad Astra waits at most one 100-tick refresh; Northstar waits for the period plus cross-tick completion; GC has cooldown/per-edge checks | For systems that need timely gating/UI, Starbeam is clearly better |

These are static derivations; we did not run comparison benchmarks between the mods and Starbeam on the same machine and in the same region, so we should not invent “how many times faster” numbers. Starbeam's existing numbers also come mainly from its own engine benchmarks and Jupiter live-server records.

### 5.2 Memory

**Starbeam is not more economical in every case.** It is “trading fixed resident memory for update speed”:

- The map itself: the axis-extremum summary for the current 192×256×192 region is about 528 KiB, plus page state and page bitmaps; fixed metadata is on the order of 1–2 MiB.
- A index: a dense page is a 16³ page, `long[4096]` 32 KiB plus a 4 KiB edge-contribution cache, about 36 KiB/page in total; the member table needs another 8 B/A. Its advantages are contiguity, compactness and no per-cell objects.
- The project records JVM used heap of about 233–241 MB after operations on a 200³ solid shell (A=7,762,392). This is a large space, not “zero memory”.
- Theoretical extreme: if every 16³ page of a 1024³ region is dense, just 262,144 pages × 36 KiB ≈ **9 GiB**, not counting member tables, array objects and so on; so “supports up to 1024³” is a size limit, and does not mean any arbitrary high-density 1024³ shape fits in a 2 GB heap.

**Mods:**

- Galacticraft's long-lived oxygen state lives in breathable-air world blocks; scanning uses object lists and check buckets, with cost varying with the current scan volume/budget. There is no global A group.
- Ad Astra's per-position state is a boxed `BlockPos` + `PlanetData` + HashMap node, plus an extra `HashSet<BlockPos>`; object overhead is high, but it covers only positions actually distributed by this mod, and the 6000-cell single-machine scale is bounded. If not full, its memory may be smaller than Starbeam's resident metadata for the whole 9M-cell region.
- Northstar uses fastutil primitive long collections, more compact per cell than Ad Astra; but each sealer stores its own `sealedBlocks`, so multiple sealers or large areas are duplicated.
- Therefore: **for small rooms / one or two machines, mods are likely more economical; for large spaces, many groups and whole-map queries, Starbeam's compact per-cell representation and shared group structure show their advantage.** “A superior replacement in memory” does not hold.

### 5.3 Cold start

- Mods have no global threshold that “the whole 192×256×192 region must be scanned before anything can be answered”. On startup they do not build A groups across the whole map for airtightness; usually the sealer machine starts working and then scans nearby within its budget/slice. For total server startup time, mods are usually lighter.
- Starbeam must first scan the region baseline completely and build the A/group index; the project records one Jupiter 192×256×192 cold scan at about 8.55 seconds, and it is synchronous on the main thread. Larger maps may trigger the Watchdog; hence it limits region size and supports lazy loading/preloading by default.
- Conclusion: **mods win on cold start; on cold start Starbeam is not a superior replacement, but trades a heavier startup for runtime incremental capability.**

### 5.4 Warm load / restoring an already-computed state

- Starbeam has an independent `.sbm` StarMap archive and group archives, which can skip the full world scan after a set of validations pass. The documentation records archive restore/reload of a 2666-A sparse island at about 27 ms, showing that recovery can be fast “when a valid archive exists”; but the archive is constrained by world/origin/size/policy, and changing policy or forcing a rescan still pays the cold-start cost.
- Ordinary mods have no “globally restorable airtightness index”; they do not build this index in the first place. Ad Astra's oxygen/temperature/gravity position table is persisted to the save; Northstar's sealed set must be rescanned after loading; GC's oxygen blocks themselves live in the world save. So “who is faster at warm-load” is not a comparison between the same kind of state: Starbeam is restoring its own expensive global derived index, while mods simply do not have this prerequisite state.
- Conclusion: **if the problem is that you have a large-scale Starbeam region and restart frequently, its archive restore is a clear architectural advantage; but one cannot say it fully beats mods on cold/warm start.**

### 5.5 Scope that can be decided

| Dimension | Starbeam | Ordinary mods |
|---|---|---|
| Spatial scope | 16–1024 per axis per region; multiple independent regions/islands; whole-region resident; any position queryable | Bounded by machine service-volume caps: Ad Astra default 6000 cells; Northstar 16×RPM, moving contraption default 4096; GC bounded by check budget |
| Number of rooms | Any number of mutually disconnected A groups in the same region; unified index | Usually one reachable region per machine; no global notion of “listing all groups” |
| Machine dependency | No oxygen generator required; pure geometric queries | Starts from an oxygen generator/vent; too far from a machine or no machine means no service coverage |
| Single-cell/whole-block sampling | Whole-cell binary PASSABLE/BARRIER | By collision shape, directional face and block tag; can distinguish partially sealed faces such as slabs |
| Moving structures | Fixed world-coordinate regions; no following of moving contraptions | Northstar supports Create contraptions; GC's oxygen world blocks also exist in the world |
| Physics/gameplay | Geometry-only seal verdict; produces no oxygen, consumes no oxygen, computes no temperature/gravity/radiation/pressure | Full gameplay: oxygen production, storage, consumption, spacesuits, temperature, gravity, breach airflow, etc. |
| Platform | Paper 1.20.1 plugin API | Mod platforms such as Forge/NeoForge |
| Result robustness | Explicit current/stale/pending; queries can get PENDING and never treat an old answer as Current | Periodic scan results; after punching a hole, may still be the old state until the next period |

So the scope dimension is split too: **Starbeam is stronger in spatial span, arbitrary-position queries and global multi-group management; mods are stronger in geometric precision and gameplay integration.**

---

## 6. Is it an “all-round superior replacement”?

**No.** A more accurate positioning is:

- If what you want is a **general-purpose, programmable, whole-region, real-time, multi-group airtightness decision engine on a Paper server**, and you can maintain the region baseline and guarantee that block changes enter the event/notification channel, Starbeam's design is a level above the periodic local BFS of ordinary space mods.
- If what you want is **space-survival oxygen gameplay in vanilla/modded modpacks**, the following capabilities of ordinary mods are not Starbeam's strengths:
  1. Works in Forge/NeoForge worlds by just installing the mod, with no Paper plugin infrastructure;
  2. Automatically understands per-face sealing of slabs, stairs, doors, fences and mod-block collision shapes;
  3. Gameplay states such as oxygen generation/consumption, spacesuits, temperature, gravity, burst airflow and moving contraptions;
  4. No global cold-start cost; server startup is not dragged down by a whole-region synchronous scan.
- Conversely, the following advantages of Starbeam are structurally absent from these mod algorithms:
  1. A single-cell edit only maintains a local index, without rerunning a room's flood fill;
  2. One maintenance pass can query all sealed groups across the whole region, without placing a machine in every room;
  3. A single huge space with millions of A cells is feasible; mod service-volume caps usually only reach the thousands;
  4. The new runtime's PENDING/revision semantics can serve as reliable input for gating logic;
  5. Complete engineering periphery such as performance/archive/region APIs.

Therefore the accurate statement is: **Starbeam is an architectural-level upgrade over ordinary mod algorithms in “engine capability for whole-region dynamic airtightness verdicts”; but it is not a full replacement in memory, cold start, geometric realism, platform compatibility or gameplay.** It is more like extracting “airtightness decision” from the oxygen machine's internal logic in mods and making it an independent index and API; the two are not a set of modules with the same responsibilities.

---

## 7. Main source evidence

### Starbeam

- `starbeam-engine/src/main/java/dev/starbeam/engine/BinaryStarMap.java`: `columnMask` 625–637, `allSixHit` 644–664, `setBarrier` 473–533
- `.../AIndex.java`: 20–28 (page-local dense/sparse), 134–212 (promote/forceDense)
- `.../SealEngine.java`: 726–878 (`applyChanges`), 893–935 (ray candidates), 318–355 (`isOpen` cache), 1953–2112 (tree cut/contact), 2449–2598 (add/merge), 3030–3231 (R0 BFS)
- `.../runtime/StarbeamRuntime.java`: 226–257 (submit/queue), 318–415 (worker), 425–483 (freshness gate)
- `starbeam-paper/.../StarbeamListener.java`: 55–109 (tick aggregation/comparison)
- `starbeam/README.md`, `IMPLEMENTATION.md`, `GLASS_HOUSE_AUDIT.md`, `SHAPE_BENCH.md`: the project's own performance and audit numbers

### Galacticraft

- `Galacticraft/src/main/java/micdoodle8/mods/galacticraft/core/oxygen/ThreadFindSeal.java`: 70–104 (constructor does synchronous check), 130–166 (initial layer), 522–626 (per-face BFS)
- `.../tile/TileEntityOxygenSealer.java`: 102–116 (1250 checks), 150–180 (periodic trigger)
- `.../oxygen/OxygenPressureProtocol.java`: 78–139 (per-face sealability/material/partial blocks)

### Ad Astra

- `Ad-Astra/src/main/java/earth/terrarium/adastra/common/utils/floodfill/FloodFill3D.java`: 25–53 (passability predicate), 55–84 (flood fill)
- `.../blockentities/machines/OxygenDistributorBlockEntity.java`: 115–181 (flood every 100 ticks, set oxygen)
- `.../config/MachineConfig.java`: 89–102 (6000, 100 ticks)
- `.../handlers/PlanetHandler.java`: 19–60 (HashMap storage/save), 67–105 (query/set)
- `.../api/systems/PlanetData.java`: 9–89 (per-position object and packed fields)

### Northstar Redux

- `Northstar-Redux/src/main/java/com/lightning/northstar/world/sealer/ProgressiveBlockSealer.java`: 65–181 (sliced BFS, cap, completion decision), 184–211 (hasLeak/replace sealedBlocks), 229–240 (per-face occlusion)
- `.../block/tech/oxygen_sealer/OxygenSealerBlockEntity.java`: 89–151 (per-tick processing, sealed query)
- `.../config/ServerConfig.java`: 51–59 (128/tick, 4096/tick, 20 tick delay, 16 blocks/RPM, moving contraption 4096)
- `.../world/oxygen/OxygenTrackingSealer.java`: 21–82 (consumer/oxygen consumption stats)
- `.../block/tech/oxygen_sealer/MovingOxygenSealer.java`: 33–67 (moving contraption)

### Pinned-version external links

- Galacticraft (GTNH) `ThreadFindSeal.java`: <https://github.com/GTNewHorizons/Galacticraft/blob/4cbe3c5599c3b1ed2d4287764ee2f09a23238349/src/main/java/micdoodle8/mods/galacticraft/core/oxygen/ThreadFindSeal.java>
- Galacticraft (GTNH) `TileEntityOxygenSealer.java`: <https://github.com/GTNewHorizons/Galacticraft/blob/4cbe3c5599c3b1ed2d4287764ee2f09a23238349/src/main/java/micdoodle8/mods/galacticraft/core/tile/TileEntityOxygenSealer.java>
- Ad Astra `FloodFill3D.java`: <https://github.com/terrarium-earth/Ad-Astra/blob/45abf0ec05ea837c3df457f42ae440b6675e9cf0/src/main/java/earth/terrarium/adastra/common/utils/floodfill/FloodFill3D.java>
- Ad Astra `OxygenDistributorBlockEntity.java`: <https://github.com/terrarium-earth/Ad-Astra/blob/45abf0ec05ea837c3df457f42ae440b6675e9cf0/src/main/java/earth/terrarium/adastra/common/blockentities/machines/OxygenDistributorBlockEntity.java>
- Ad Astra `PlanetHandler.java`: <https://github.com/terrarium-earth/Ad-Astra/blob/45abf0ec05ea837c3df457f42ae440b6675e9cf0/src/main/java/earth/terrarium/adastra/common/handlers/PlanetHandler.java>
- Northstar Redux `ProgressiveBlockSealer.java`: <https://github.com/Astronauts-of-Create/Northstar-Redux/blob/5c32a58b66e6910f83339cdd0456cb94b8f73bbc/src/main/java/com/lightning/northstar/world/sealer/ProgressiveBlockSealer.java>
- Northstar Redux `ServerConfig.java`: <https://github.com/Astronauts-of-Create/Northstar-Redux/blob/5c32a58b66e6910f83339cdd0456cb94b8f73bbc/src/main/java/com/lightning/northstar/config/ServerConfig.java>
