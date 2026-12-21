# R512 torus extreme — **open-world thin shell (PRIMARY, standalone-only)**

- Generated: 2026-12-21T19:34:11.7931284+08:00
- Jar/source: C:\Users\tenfr\Documents\deepseek-harness\第四工作区\starbeam-project\starbeam\starbeam-standalone\target\Starbeam-1.1-standalone.C85D464C.jar (bytes=381733, SHA-256=C85D464C5EEBAF8449BE631A9711D4A0642B6304D445EDB744264A9C5E909747)
- JVM: Java 21.0.4, Windows 11, cpus=16, maxHeapMB=4096, args=[-Xmx4g -Dfile.encoding=UTF-8]
- Provenance: FINAL A+-fixed engine: SealEngine.java 19:21:11, SHA-256 31E585687CEB82BD69CDE2E840C839E3CF665F5AB06F458DFB472CE5CC91D206. Standalone jar (lead clean package) 2026-12-21 19:31:21, 381733 bytes, SHA-256 C85D464C5EEBAF8449BE631A9711D4A0642B6304D445EDB744264A9C5E909747. R512 open-world = primary; solid-rock = contrast.
- Run: `java -Xmx4g -jar Starbeam-1.1-standalone.jar extreme --world open --out <csv> --md <md>`
- Scope: standalone pure-Java host only (no Minecraft/Paper, no server, no event/network cost).

## World representation

- **Open-world / thin shell (PRIMARY):** the virtual world is **passable by default** (open air). Only the 1-cell-thick shell around A is barrier: the 273688 non-A cells that are 6-adjacent to an A cell (a cell is barrier iff it is not A and has a 6-neighbour in A). Everything else — 1070961880 cells — is passable open air.
- This matches a real build: an open-air world with a thin-walled ring room. Barrier count 273688 vs 2506256 A cells.
- The open-air non-A cells are **not** star-closed (their rays escape through open air / domain boundary); the validation samples uniform domain cells and explicit hole/open-air probes to confirm the engine reports them as non-A.

## Stages and results

| stage | ops | batches | total_ms | engine_ms | verify_ms | A | groups | sealed | verify | oracle | sample | heapMB | note |
|---|---:|---:|---:|---:|---:|---:|---:|---:|---:|---:|---:|---:|---|
| baseline | 0 | 0 | 1215.945 | 0.000 | 2489.000 | 2506256 | 1 | 1 | 1 | 1 | 1 | 116 | open-world: passable-default world scan (barrier exceptions=273688 = 1-cell shell) -> BinaryStarMap(passable default) -> SealEngine.rebuildIndexFromMap -> runtime start; worldBuildMs=359.64; breakdown: mapCarveMs=37.15 summariesMs=0.00 engineRebuildIndexMs=1165.45 runtimeStartOrResyncMs=7.16; sourceGroupSize=2506256; groupSizes=[2506256]; sampleChecked=60148 sampleBad=0 oraclePartition=equal; heap=116MB |
| single_a_minus | 1 | 1 | 20.954 | 8.124 | 3935.000 | 2506255 | 1 | 1 | 1 | 1 | 1 | 116 | cell (1006,511,510) A -> barrier; toggles=1 engineMs=8.12; sourceGroupSize=2506255; groupSizes=[2506255]; sampleChecked=60148 sampleBad=0 oraclePartition=equal; heap=116MB |
| cut_two_sections | 1624 | 1 | 281.476 | 269.158 | 3146.000 | 2504631 | 2 | 1 | 1 | 1 | 1 | 116 | barrier slab z=511 across the tube (cuts at x~16.5 and x~1006.5): 1624 A->barrier toggles; toggles=1624 engineMs=269.16; sourceGroupSize=1253128; groupSizes=[1251503, 1253128] (expected [1251503, 1253128]); sampleChecked=63244 sampleBad=0 oraclePartition=equal; heap=116MB |
| restore_cuts | 1624 | 1 | 37.601 | 28.387 | 3496.000 | 2506255 | 1 | 1 | 1 | 1 | 1 | 116 | barrier slab z=511 -> passable: two groups merge into one; toggles=1624 engineMs=28.39; sourceGroupSize=2506255; groupSizes=[2506255]; sampleChecked=60148 sampleBad=0 oraclePartition=equal; heap=116MB |
| heal_single | 1 | 1 | 0.562 | 0.214 | 4157.000 | 2506256 | 1 | 1 | 1 | 1 | 1 | 116 | cell (1006,511,510) barrier -> A; toggles=1 engineMs=0.21; sourceGroupSize=2506256; groupSizes=[2506256]; sampleChecked=60148 sampleBad=0 oraclePartition=equal; heap=116MB |
| resync_full | 0 | 0 | 2657.663 | 0.000 | 3225.000 | 2506256 | 1 | 1 | 1 | 1 | 1 | 115 | region.resyncBaseline(): world scan -> fresh BinaryStarMap/SealEngine -> rebuildIndexFromMap -> runtime.resync; breakdown: mapCarveMs=44.84 summariesMs=0.00 engineRebuildIndexMs=2612.28 runtimeStartOrResyncMs=0.52; epoch=2; runtime=RUNNING; sourceGroupSize=2506256; groupSizes=[2506256]; sampleChecked=60148 sampleBad=0 oraclePartition=equal; heap=115MB |

Total run: **27008.506 ms**; heapUsed at end: 115 MB (max heap 4096 MB). World build (analytic torus + shell) took 359.638 ms.

## Geometry convention (outer radius 512)

- Domain: full `1024^3` StarMap, cell centres at integer coordinates, continuous centre `(511.5, 511.5, 511.5)`.
- Ring in the XZ plane at `y = 511.5`; **centreline radius 495**, circular tube **radius 16**; cell is A iff `(sqrt((x-511.5)^2+(z-511.5)^2) - 495)^2 + (y-511.5)^2 <= 16^2`.
- A count (formula enumeration, twice): **2506256** cells; A radial 479..511. A is bounded and surrounded by barrier, so every A cell is star-closed and the baseline torus is one sealed group.
- **Interpretation note:** if “大环半径 512” were the *centreline* radius, the tube would span radial 496..528 and with its shell reach 529 > 512 (half the 1024 domain), so the ring would be cut by the domain boundary and could not form a complete closed torus. This benchmark therefore uses the **outer-radius-512** convention (centreline 495 + tube 16 + 1-cell shell).
- Cut: all 1624 A cells on the plane `z=511` become barrier. The ring circle crosses `z=511` at two places (x≈16.5 and x≈1006.5), so this one-cell slab severs the tube at **two cross-sections** and splits the torus into two arcs (z<511 and z>511). Expected group sizes after the cut: `[1251503, 1253128]` (sum 2504631).
- Single A− cell: `(1006,511,510)` (not on the cut plane); source/query cell: `(511,511,1006)`.

## Validation performed at every stage

- `A` = `engine.aCount()` equals the independently enumerated formula count minus the stage edits (baseline 2506256, single A− 2506255, cut 2504631, restore 2506255, heal/resync 2506256).
- `groups` = `engine.activeGroups()` and every `sizeOf(g)` equals the expected group sizes (arc sizes [1251503, 1253128] after the cut); all groups report `!isOpen` (sealed); source query is `Current SEALED` with the expected group size.
- `verify` = `SealEngine.verify()` (star-closure + group/index consistency) AND `currentPartition == oraclePartition`; both must be OK at every stage.
- `sample` = independent formula check with a fixed-seed sample: 20000 uniform domain cells + 20000 reservoir-sampled A cells (each also checked by pure formula for star-closure: all six axis rays must reach a barrier — a shell/stage-added barrier in the open-world variant, any non-A cell in the solid variant) + 18 explicit probe cells (single/cut/domain-edge/hole/open-air) + cut-plane cells (all 1,624 in the cut stage, 64 sampled otherwise). `sample_ok=1` means zero mismatches in `isA` and barrier classification. Checked per stage: see `sampleChecked` in the CSV note.
- Heap is live heap after `System.gc()` between stages; `-Xmx4g` is recommended (this run used maxHeapMB=4096).

## Notes / caveats

- `verify_ms` includes `engine.verify()` and `oraclePartition()`; it is reported separately from edit/full-rebuild times.
- `baseline` = build the virtual world then `StandaloneService` region baseline: scan world exceptions → `BinaryStarMap` → `SealEngine.rebuildIndexFromMap()` → runtime start. `resync_full` repeats the world→map→engine rebuild and `runtime.resync`.
- `cut_two_sections` / `restore_cuts` apply one direct batch of 1624 edits; `engine_ms` is the engine `BatchResult.nanos` of that batch; `total_ms` is the host `applyDirect` wall time (includes the await/applied round trip).
- Standalone-only numbers; Paper/Minecraft is not involved and no coupled comparison is implied by this file. Single run on a shared machine; treat timings as order-of-magnitude and re-run on a quiet box for final claims.
- R512 is a standalone-only extreme shape; it is not part of the 17-geometry `geometries` CSV. Grape / square-ring / circular-ring / sphere(D16–200) shapes are covered by benchmark-suite `Round2Bench` (bench-expand), not duplicated here.
