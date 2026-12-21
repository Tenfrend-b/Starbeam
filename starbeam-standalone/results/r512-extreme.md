# R512 torus extreme (standalone-only) — main: open-world thin shell; contrast: solid rock

- Generated: 2026-12-21T19:34:11.7931284+08:00
- Jar/source: C:\Users\tenfr\Documents\deepseek-harness\第四工作区\starbeam-project\starbeam\starbeam-standalone\target\Starbeam-1.1-standalone.C85D464C.jar (bytes=381733, SHA-256=C85D464C5EEBAF8449BE631A9711D4A0642B6304D445EDB744264A9C5E909747)
- JVM: Java 21.0.4, Windows 11, cpus=16, maxHeapMB=4096, args=[-Xmx4g -Dfile.encoding=UTF-8]
- Provenance: FINAL A+-fixed engine: SealEngine.java 19:21:11, SHA-256 31E585687CEB82BD69CDE2E840C839E3CF665F5AB06F458DFB472CE5CC91D206. Standalone jar (lead clean package) 2026-12-21 19:31:21, 381733 bytes, SHA-256 C85D464C5EEBAF8449BE631A9711D4A0642B6304D445EDB744264A9C5E909747. R512 open-world = primary; solid-rock = contrast.
- Run: `java -Xmx4g -jar Starbeam-1.1-standalone.jar extreme --world both --out r512-openworld-extreme.csv --md r512-extreme.md --solid-out r512-solidrock-extreme.csv --solid-md r512-solidrock-extreme.md`
- Files: this combined report (`r512-extreme.md`), primary open-world CSV/MD (`r512-openworld-extreme.csv/.md`), contrast solid-rock CSV/MD (`r512-solidrock-extreme.csv/.md`), console log (`r512-extreme.log`).
- Scope: standalone pure-Java host only; no Minecraft/Paper, no server, no event/network cost; **no coupled comparison is implied by this file**.

## Why two world representations

The torus A set is identical in both variants: full `1024^3` domain, cell centres at integer coordinates, continuous centre `(511.5, 511.5, 511.5)`, ring in the XZ plane at `y=511.5`, **centreline radius 495**, circular tube **radius 16**; cell is A iff `(sqrt((x-511.5)^2+(z-511.5)^2) - 495)^2 + (y-511.5)^2 <= 16^2`; A radial extent 479..511; with the 1-cell shell outer radius is **512**. **Interpretation note:** if “大环半径 512” were the *centreline* radius, the tube would span radial 496..528 and with the shell reach 529 > 512 (half of 1024), so the ring would be cut by the domain boundary and could not be a complete closed torus. We therefore use the **outer-radius-512** convention (495 + 16 + 1). Only what is *outside* A differs between the two variants:

- **Open-world / thin shell — PRIMARY.** World passable by default (open air); barrier only in the 1-cell-thick shell = the 273688 non-A cells 6-adjacent to A (1070961880 cells passable open air). This matches Paper/V11Bench real builds: open air around a thin-walled ring room. All non-A open-air cells are not star-closed, so the engine's A is exactly the torus; the extra passable cells are checked by uniform sampling and explicit probes.
- **Solid rock / barrier-default — CONTRAST.** World barrier by default; only torus A passable, so 1071235568 barrier cells. This was the first R512 convention; its baseline is dominated by the barrier density / engine candidate scanning, not the ring algorithm. It is kept as a contrast; the open-world result is the primary one.

## Headline comparison (same A set, same stages; final frozen engine, `-Xmx4g`)

| metric | open-world thin shell (PRIMARY) | solid rock (contrast) |
|---|---:|---:|
| world default | passable | barrier |
| barrier cells | 273688 | 1071235568 |
| A cells (baseline) | 2506256 | 2506256 |
| **baseline** total ms | **1215.945** | 38152.552 |
| baseline `engineRebuildIndexMs` | 1165.45 runtimeStartOrResyncMs=7.16 | 36830.60 runtimeStartOrResyncMs=0.42 |
| baseline `mapCarveMs` | 37.15 summariesMs=0.00 engineRebuildIndexMs=1165.45 runtimeStartOrResyncMs=7.16 | 154.73 summariesMs=1166.75 engineRebuildIndexMs=36830.60 runtimeStartOrResyncMs=0.42 |
| baseline `summariesMs` | 0.00 engineRebuildIndexMs=1165.45 runtimeStartOrResyncMs=7.16 | 1166.75 engineRebuildIndexMs=36830.60 runtimeStartOrResyncMs=0.42 |
| **resync_full** total ms | **2657.663** | 14153.771 |
| resync `engineRebuildIndexMs` | 2612.28 runtimeStartOrResyncMs=0.52 | 13434.27 runtimeStartOrResyncMs=0.12 |
| single A− total / engine ms | 20.954 / 8.124 | 0.538 / 0.293 |
| cut z=511 (1,624 cells) total / engine ms | 281.476 / 269.158 | 221.402 / 218.302 |
| restore cuts (merge) total / engine ms | 37.601 / 28.387 | 21.519 / 16.353 |
| heal single total / engine ms | 0.562 / 0.214 | 0.474 / 0.111 |
| post-cut A / groups / sizes | 2504631 / 2 / [1251503, 1253128] | 2504631 / 2 / [1251503, 1253128] |
| verify + oracle + sample (every stage) | all pass | all pass |
| live heap after GC (MB, stages) | 116–116 | 115–115 |
| total run ms | 27008.506 | 64967.857 |

**Reading:** the baseline gap (open-world **1215.945 ms** vs solid-rock **38152.552 ms**) is a world-density/world-representation effect: with open air the engine's baseline scan/index only sees the thin shell (and the 2.5M A), while the solid-rock world forces enumeration/candidate scanning across an almost-all-barrier 1024³ map. The ring edit costs (single A−, cut/merge, heal) and validation results are essentially the same order in both representations; the open-world variant is the fair "ring room in open air" result and is therefore the primary R512 result.

## Open-world thin shell (PRIMARY) — stage table

| stage | ops | batches | total_ms | engine_ms | verify_ms | A | groups | sealed | verify | oracle | sample | heapMB | note |
|---|---:|---:|---:|---:|---:|---:|---:|---:|---:|---:|---:|---:|---|
| baseline | 0 | 0 | 1215.945 | 0.000 | 2489.000 | 2506256 | 1 | 1 | 1 | 1 | 1 | 116 | open-world: passable-default world scan (barrier exceptions=273688 = 1-cell shell) -> BinaryStarMap(passable default) -> SealEngine.rebuildIndexFromMap -> runtime start; worldBuildMs=359.64; breakdown: mapCarveMs=37.15 summariesMs=0.00 engineRebuildIndexMs=1165.45 runtimeStartOrResyncMs=7.16; sourceGroupSize=2506256; groupSizes=[2506256]; sampleChecked=60148 sampleBad=0 oraclePartition=equal; heap=116MB |
| single_a_minus | 1 | 1 | 20.954 | 8.124 | 3935.000 | 2506255 | 1 | 1 | 1 | 1 | 1 | 116 | cell (1006,511,510) A -> barrier; toggles=1 engineMs=8.12; sourceGroupSize=2506255; groupSizes=[2506255]; sampleChecked=60148 sampleBad=0 oraclePartition=equal; heap=116MB |
| cut_two_sections | 1624 | 1 | 281.476 | 269.158 | 3146.000 | 2504631 | 2 | 1 | 1 | 1 | 1 | 116 | barrier slab z=511 across the tube (cuts at x~16.5 and x~1006.5): 1624 A->barrier toggles; toggles=1624 engineMs=269.16; sourceGroupSize=1253128; groupSizes=[1251503, 1253128] (expected [1251503, 1253128]); sampleChecked=63244 sampleBad=0 oraclePartition=equal; heap=116MB |
| restore_cuts | 1624 | 1 | 37.601 | 28.387 | 3496.000 | 2506255 | 1 | 1 | 1 | 1 | 1 | 116 | barrier slab z=511 -> passable: two groups merge into one; toggles=1624 engineMs=28.39; sourceGroupSize=2506255; groupSizes=[2506255]; sampleChecked=60148 sampleBad=0 oraclePartition=equal; heap=116MB |
| heal_single | 1 | 1 | 0.562 | 0.214 | 4157.000 | 2506256 | 1 | 1 | 1 | 1 | 1 | 116 | cell (1006,511,510) barrier -> A; toggles=1 engineMs=0.21; sourceGroupSize=2506256; groupSizes=[2506256]; sampleChecked=60148 sampleBad=0 oraclePartition=equal; heap=116MB |
| resync_full | 0 | 0 | 2657.663 | 0.000 | 3225.000 | 2506256 | 1 | 1 | 1 | 1 | 1 | 115 | region.resyncBaseline(): world scan -> fresh BinaryStarMap/SealEngine -> rebuildIndexFromMap -> runtime.resync; breakdown: mapCarveMs=44.84 summariesMs=0.00 engineRebuildIndexMs=2612.28 runtimeStartOrResyncMs=0.52; epoch=2; runtime=RUNNING; sourceGroupSize=2506256; groupSizes=[2506256]; sampleChecked=60148 sampleBad=0 oraclePartition=equal; heap=115MB |

World build (analytic torus + shell): 359.638 ms; total run 27008.506 ms; live heap 116–116 MB; max heap 4096 MB.

## Solid rock / barrier-default (CONTRAST) — stage table

| stage | ops | batches | total_ms | engine_ms | verify_ms | A | groups | sealed | verify | oracle | sample | heapMB | note |
|---|---:|---:|---:|---:|---:|---:|---:|---:|---:|---:|---:|---:|---|
| baseline | 0 | 0 | 38152.552 | 0.000 | 1518.000 | 2506256 | 1 | 1 | 1 | 1 | 1 | 115 | solid-rock: barrier-default world scan (passable exceptions=2506256 = torus A) -> BinaryStarMap(barrier default) -> summarize -> SealEngine.rebuildIndexFromMap -> runtime start; worldBuildMs=284.78; breakdown: mapCarveMs=154.73 summariesMs=1166.75 engineRebuildIndexMs=36830.60 runtimeStartOrResyncMs=0.42; sourceGroupSize=2506256; groupSizes=[2506256]; sampleChecked=60148 sampleBad=0 oraclePartition=equal; heap=115MB |
| single_a_minus | 1 | 1 | 0.538 | 0.293 | 1649.000 | 2506255 | 1 | 1 | 1 | 1 | 1 | 115 | cell (1006,511,510) A -> barrier; toggles=1 engineMs=0.29; sourceGroupSize=2506255; groupSizes=[2506255]; sampleChecked=60148 sampleBad=0 oraclePartition=equal; heap=115MB |
| cut_two_sections | 1624 | 1 | 221.402 | 218.302 | 3042.000 | 2504631 | 2 | 1 | 1 | 1 | 1 | 115 | barrier slab z=511 across the tube (cuts at x~16.5 and x~1006.5): 1624 A->barrier toggles; toggles=1624 engineMs=218.30; sourceGroupSize=1253128; groupSizes=[1251503, 1253128] (expected [1251503, 1253128]); sampleChecked=63244 sampleBad=0 oraclePartition=equal; heap=115MB |
| restore_cuts | 1624 | 1 | 21.519 | 16.353 | 1553.000 | 2506255 | 1 | 1 | 1 | 1 | 1 | 115 | barrier slab z=511 -> passable: two groups merge into one; toggles=1624 engineMs=16.35; sourceGroupSize=2506255; groupSizes=[2506255]; sampleChecked=60148 sampleBad=0 oraclePartition=equal; heap=115MB |
| heal_single | 1 | 1 | 0.474 | 0.111 | 1726.000 | 2506256 | 1 | 1 | 1 | 1 | 1 | 115 | cell (1006,511,510) barrier -> A; toggles=1 engineMs=0.11; sourceGroupSize=2506256; groupSizes=[2506256]; sampleChecked=60148 sampleBad=0 oraclePartition=equal; heap=115MB |
| resync_full | 0 | 0 | 14153.771 | 0.000 | 1408.000 | 2506256 | 1 | 1 | 1 | 1 | 1 | 115 | region.resyncBaseline(): world scan -> fresh BinaryStarMap/SealEngine -> rebuildIndexFromMap -> runtime.resync; breakdown: mapCarveMs=84.98 summariesMs=634.39 engineRebuildIndexMs=13434.27 runtimeStartOrResyncMs=0.12; epoch=2; runtime=RUNNING; sourceGroupSize=2506256; groupSizes=[2506256]; sampleChecked=60148 sampleBad=0 oraclePartition=equal; heap=115MB |

World build (analytic torus + A exceptions): 284.778 ms; total run 64967.857 ms; live heap 115–115 MB; max heap 4096 MB.

## Validation (both variants, every stage)

- Geometry: A = **2,506,256** formula cells (two independent enumerations, matches world exceptions/counts); cut plane z=511 = **1,624** A cells = two cross-sections (812 inner at x≈16.5, 812 outer at x≈1006.5); post-cut groups **[1,251,503, 1,253,128]**; after restoring cuts one group of 2,506,255; healed baseline 2,506,256 / 1 group / sealed.
- Each stage checks: `engine.aCount()` = formula count minus stage edits; `activeGroups()` and every `sizeOf` = expected sizes; all groups `!isOpen`; source query `Current SEALED` with expected size; `SealEngine.verify()` OK **and** `currentPartition == oraclePartition`; independent fixed-seed sample (20,000 uniform domain cells + 20,000 reservoir A cells with pure-formula star-closure + 18 explicit probe cells + cut-plane cells: all 1,624 in cut, 64 sampled otherwise) with zero mismatches in `isA` **and** barrier classification. Exact `sampleChecked` per stage is in the CSV notes.
- Open-world specifics: uniform samples confirm the open-air/hole cells are non-A; explicit probes include open-air/hole cells and shell cells; formula star-closure requires each A ray's first non-A cell to be a shell (or stage-added) barrier.
- Frame: `verify_ms` (~2.9–3.8 s per stage) is reported separately from edit/full-rebuild times; heap is live heap after GC; `-Xmx4g` used.

## Caveats

- Standalone-only; single run on a shared 16-CPU machine (other agents active); treat absolute times as order-of-magnitude and re-run on a quiet box for final performance claims. The open-world vs solid-rock **difference** is structural (barrier count 273,688 vs 1,071,235,568), not noise.
- `resync_full` being slower than the initial baseline within a variant is recorded as measured (same code path; likely engine state/JIT/GC); do not hide it if comparing recovery cost.
- R512 does not use archives (a 2.5M-A group archive would be huge); the group archive/`.sbm` paths remain covered by the other benchmarks/tests.
- Grape / square-ring / circular-ring / sphere(D16–200) are bench-expand `Round2Bench` shapes and are not duplicated in standalone.
