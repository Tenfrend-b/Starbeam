# R512 torus extreme — **open-world thin shell (PRIMARY, standalone-only)**

- Generated: 2026-12-24T11:26:28.0577198+08:00
- Jar/source: C:\Users\tenfr\Documents\deepseek-harness\第四工作区\starbeam-project\starbeam\starbeam-standalone\target\Starbeam-1.1-standalone.jar (bytes=405555, SHA-256=54AB0FE4DBDBCE39AC82C00BAF59C9C07EA2EB74A7E589FD5D2C0D93F02C2F97)
- JVM: Java 21.0.4, Windows 11, cpus=16, maxHeapMB=4096, args=[-Xmx4g -Dfile.encoding=UTF-8]
- Provenance: (see README/final report)
- Run: `java -Xmx4g -jar Starbeam-1.1-standalone.jar extreme --world open --out <csv> --md <md>`
- Scope: standalone pure-Java host only (no Minecraft/Paper, no server, no event/network cost).

## World representation

- **Open-world / thin shell (PRIMARY):** the virtual world is **passable by default** (open air). Only the 1-cell-thick shell around A is barrier: the 524544 non-A cells that are 6-adjacent to an A cell (a cell is barrier iff it is not A and has a 6-neighbour in A). Everything else — 1063527960 cells — is passable open air.
- This matches a real build: an open-air world with a thin-walled ring room. Barrier count 524544 vs 9689320 A cells.
- The open-air non-A cells are **not** star-closed (their rays escape through open air / domain boundary); the validation samples uniform domain cells and explicit hole/open-air probes to confirm the engine reports them as non-A.

## Stages and results

| stage | ops | batches | total_ms | engine_ms | verify_ms | A | groups | sealed | verify | oracle | sample | heapMB | note |
|---|---:|---:|---:|---:|---:|---:|---:|---:|---:|---:|---:|---:|---|
| baseline | 0 | 0 | 1623.068 | 0.000 | 5316.000 | 9689320 | 1 | 1 | 1 | 1 | 1 | 262 | open-world: passable-default world scan (barrier exceptions=524544 = 1-cell shell) -> BinaryStarMap(passable default) -> SealEngine.rebuildIndexFromMap -> runtime start; worldBuildMs=427.68; breakdown: mapCarveMs=38.76 summariesMs=0.00 engineRebuildIndexMs=1576.43 runtimeStartOrResyncMs=4.14; sourceGroupSize=9689320; groupSizes=[9689320]; sampleChecked=18943 sampleBad=0 oraclePartition=equal; heap=262MB |
| false_split_wall | 3228 | 1 | 267.066 | 256.860 | 4609.000 | 9686092 | 1 | 1 | 1 | 1 | 1 | 261 | false-split wall = outer cross-section {z=511, x>512}: 3228 A->barrier; toggles=3228 splits=0 engineMs=256.86; expected ONE group [9686092] (ends connect around -x side); engine groups=1; sourceGroupSize=9686092; groupSizes=[9686092]; sampleChecked=18943 sampleBad=0 oraclePartition=equal; heap=261MB |
| restore_wall | 3228 | 1 | 13.852 | 10.722 | 4792.000 | 9689320 | 1 | 1 | 1 | 1 | 1 | 261 | false-split wall -> passable: toggles=3228 engineMs=10.72; expected one group [9689320]; engine groups=1; sourceGroupSize=9689320; groupSizes=[9689320]; sampleChecked=18943 sampleBad=0 oraclePartition=equal; heap=261MB |
| single_a_minus | 1 | 1 | 0.676 | 0.268 | 4837.000 | 9689319 | 1 | 1 | 1 | 1 | 1 | 262 | cell (1006,511,510) A -> barrier; toggles=1 engineMs=0.27; sourceGroupSize=9689319; groupSizes=[9689319]; sampleChecked=18943 sampleBad=0 oraclePartition=equal; heap=262MB |
| cut_two_sections | 6456 | 1 | 69.049 | 66.340 | 4448.000 | 9682863 | 2 | 1 | 1 | 1 | 1 | 262 | barrier slab z=511 across the tube (cuts at x~32.5 and x~990.5): 6456 A->barrier toggles; toggles=6456 engineMs=66.34; sourceGroupSize=4844660; groupSizes=[4838203, 4844660] (expected [4838203, 4844660]); sampleChecked=18943 sampleBad=0 oraclePartition=equal; heap=262MB |
| restore_cuts | 6456 | 1 | 29.445 | 26.199 | 4797.000 | 9689319 | 1 | 1 | 1 | 1 | 1 | 262 | barrier slab z=511 -> passable: two groups merge into one; toggles=6456 engineMs=26.20; sourceGroupSize=9689319; groupSizes=[9689319]; sampleChecked=18943 sampleBad=0 oraclePartition=equal; heap=262MB |
| heal_single | 1 | 1 | 0.556 | 0.255 | 4898.000 | 9689320 | 1 | 1 | 1 | 1 | 1 | 262 | cell (1006,511,510) barrier -> A; toggles=1 engineMs=0.26; sourceGroupSize=9689320; groupSizes=[9689320]; sampleChecked=18943 sampleBad=0 oraclePartition=equal; heap=262MB |

Total run: **37140.813 ms**; heapUsed at end: 261 MB (max heap 4096 MB). World build (analytic torus + shell) took 427.679 ms.

## Geometry convention (tube radius 32, outer radius 512)

- Domain: full `1024^3` StarMap, cell centres at integer coordinates, continuous centre `(511.5, 511.5, 511.5)`.
- Ring in the XZ plane at `y = 511.5`; **centreline radius 479**, circular tube **radius 32**; cell is A iff `(sqrt((x-511.5)^2+(z-511.5)^2) - 479)^2 + (y-511.5)^2 <= 32^2`; A radial extent 447..511 (cell-centre rho 447.006..510.996); with the 1-cell shell outer radius is **512 = 479 + 32 + 1**.
- **Interpretation note:** if “大环半径 512” were the *centreline* radius with tube 32, the tube would span radial 480..544; at x=1023 (rho=511.5) the radial offset would be -0.5, so the domain-boundary cell would be A and the outer 1-cell shell would be lost. This benchmark therefore uses the **outer-radius-512** convention (centreline 479 + tube 32 + 1-cell shell).
- A count (formula enumeration, twice): **9689320** cells. A is bounded and surrounded by barrier, so every A cell is star-closed and the baseline torus is one sealed group.
- **False-split wall:** the outer cross-section only, `W = {(x,y,511) in A : x > 512}` = **3228** cells (x=959..1022, y=480..543). This is one full meridional disk of the solid torus: blocking it severs the tube at ONE cross-section, but the two sides still connect around the -x side, so it is **not a split**. Expected after blocking W: A = 9686092, **1 group**, `splits=0`; restoring W returns to baseline.
- Cut: all 6456 A cells on the plane `z=511` become barrier. The ring circle crosses `z=511` at two places (x≈32.5 inner, x≈990.5 outer; the cut cells are x=1..64 and x=959..1022), so this one-cell slab severs the tube at **two cross-sections** and splits the torus into two arcs (z<511 and z>511). Expected group sizes after the cut: `[4838203, 4844660]` (sum 9682863).
- Single A− cell: `(1006,511,510)` (not on the cut plane); source/query cell: `(511,511,1006)`.

## Validation performed at every stage

- `A` = `engine.aCount()` equals the independently enumerated formula count minus the stage edits (baseline 9689320, single A− 9689319, cut 9682863, restore 9689319, heal/resync 9689320; false-split wall 9686092, restore wall 9689320).
- `groups` = `engine.activeGroups()` and every `sizeOf(g)` equals the expected group sizes (arc sizes [4838203, 4844660] after the cut); all groups report `!isOpen` (sealed); source query is `Current SEALED` with the expected group size.
- `BatchResult` counters asserted at every edit stage: `false_split_wall`: removedA=3228, addedA=0, **splits=0**, groupsAfter=1; `restore_wall`: addedA=3228, splits=0, groupsAfter=1; `single_a_minus`: removedA=1, splits=0, groupsAfter=1; `cut_two_sections`: removedA=6456, **splits=1**, groupsAfter=2; `restore_cuts`: addedA=6456, splits=0, groupsAfter=1; `heal_single`: addedA=1, splits=0.
- `verify` = `SealEngine.verify()` (star-closure + group/index consistency) AND `currentPartition == oraclePartition`; both must be OK at every stage.
- `sample` = independent formula check with a fixed-seed sample: 2000 uniform domain cells + 2000 reservoir-sampled A cells (each also checked by pure formula for star-closure: all six axis rays must reach a barrier — a shell/stage-added barrier in the open-world variant, any non-A cell in the solid variant) + 30 explicit probe cells (single/source/cut/domain-edge/hole/open-air/near-split bridge) + **all 6456 cut-plane cells at every stage** (on the false-split wall stage the outer 3,228 are non-A+barrier and the inner 3,228 remain A; on the cut stage all are non-A+barrier). `sample_ok=1` means zero mismatches in `isA` and barrier classification. Checked per stage: see `sampleChecked` in the CSV note.
- Heap is live heap after `System.gc()` between stages; `-Xmx4g` is recommended (this run used maxHeapMB=4096).

## Notes / caveats

- `verify_ms` includes `engine.verify()` and `oraclePartition()`; it is reported separately from edit/full-rebuild times.
- `baseline` = build the virtual world then `StandaloneService` region baseline: scan world exceptions → `BinaryStarMap` → `SealEngine.rebuildIndexFromMap()` → runtime start. `resync_full` repeats the world→map→engine rebuild and `runtime.resync`.
- `false_split_wall` / `restore_wall` apply one direct batch of 3228 edits (the outer z=511 cross-section only). This is the false-split measurement: the wall blocks one tube cross-section but the torus stays ONE group (`splits=0`), because the two sides connect around the other side of the ring. The existing `cut_two_sections` blocks both cross-sections and truly splits (`splits=1`, 2 groups).
- `cut_two_sections` / `restore_cuts` apply one direct batch of 6456 edits; `engine_ms` is the engine `BatchResult.nanos` of that batch; `total_ms` is the host `applyDirect` wall time (includes the await/applied round trip).
- Standalone-only numbers; Paper/Minecraft is not involved and no coupled comparison is implied by this file. Single run on a shared machine; treat timings as order-of-magnitude and re-run on a quiet box for final claims.
- R512 is a standalone-only extreme shape; it is not part of the 17-geometry `geometries` CSV. Grape / square-ring / circular-ring / sphere(D16–200) shapes are covered by benchmark-suite `Round2Bench` (bench-expand), not duplicated here.
