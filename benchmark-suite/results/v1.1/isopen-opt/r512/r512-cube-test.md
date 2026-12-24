# R512³ extreme — three orthogonal tori (tube radius 32, outer radius 512) — barrier-default solid rock

- Generated: 2026-12-24T11:31:46.4424738+08:00
- Jar/source: C:\Users\tenfr\Documents\deepseek-harness\第四工作区\starbeam-project\starbeam\starbeam-standalone\target\Starbeam-1.1-standalone.jar (bytes=405898, SHA-256=4721F879AFFE5BC798023C30BA56421AD740BE721A6AD5FAA131AD200EDD75CA)
- JVM: Java 21.0.4, Windows 11, cpus=16, maxHeapMB=5120, args=[-Xmx5g -Dfile.encoding=UTF-8]
- Provenance: (see README/final report)
- Run: `java -Xmx6g -jar Starbeam-1.1-standalone.jar extreme-cube --out r512-cube-extreme.csv --md r512-cube-extreme.md`
- Scope: standalone pure-Java host only (no Minecraft/Paper, no server, no event/network cost); barrier-default solid-rock representation only.

## Geometry

- Domain `1024^3`, cell centres at integer coordinates, continuous centre `(511.5,511.5,511.5)`, `R=479`, `r=32`; outer radius including the 1-cell shell = `512 = 479+32+1`.
- `T_XY: (sqrt((x-c)^2+(y-c)^2)-R)^2+(z-c)^2 <= r^2`, `T_XZ: (sqrt((x-c)^2+(z-c)^2)-R)^2+(y-c)^2 <= r^2`, `T_YZ: (sqrt((y-c)^2+(z-c)^2)-R)^2+(x-c)^2 <= r^2`; `A = T_XY ∪ T_XZ ∪ T_YZ`.
- Six centreline-circle intersections: `(c±R,c,c)`, `(c,c±R,c)`, `(c,c,c±R)`; each pair's tubes overlap in **350528** cells; triple overlap = **0**.
- A = **28016376** cells = 3×9,689,320 − 3×350,528; world = barrier by default, passable exceptions = exactly A, so barriers = **1045725448** (all non-A); baseline one sealed group `[28016376]`. (Analytic 1-cell shell of the union, for reference only: 1483392 cells.)
- **Why solid rock:** in a passable-default thin-shell world, engine A is every star-closed passable cell; the three orthogonal tori block all six axis rays of a large open-air region between them, so engine A would be 39,167,712 cells (28,016,376 union + 11,151,336 extra star-closed cells). A barrier-default world makes engine A exactly the union A = 28,016,376, which is the intended geometry/count.
- `z=511` cut cells = **192580** (XY-only=179668, XY∩XZ=6456, XY∩YZ=6456); `z<511` A=13815608, `z>511` A=14008188.
- Source/query cell `(850,850,520)`; single A− cell `(850,850,521)` (both XY-only, z>511, not on the cut plane).
- Junction false-split set = all `XY∩XZ` overlap cells (350528); removing it removes one edge of the K3 torus-link graph and must leave ONE group (`splits=0`).

## Stages and results

| stage | ops | batches | total_ms | engine_ms | verify_ms | A | groups | sealed | verify | oracle | sample | heapMB | note |
|---|---:|---:|---:|---:|---:|---:|---:|---:|---:|---:|---:|---:|---|
| baseline | 0 | 0 | 24270.038 | 0.000 | 14450.000 | 28016376 | 1 | 1 | 1 | 1 | 1 | 780 | solid-rock: barrier-default world scan (passable exceptions=28016376 = union A) -> BinaryStarMap(barrier default) -> summarize -> SealEngine.rebuildIndexFromMap -> runtime start; worldBuildMs=1929.47; breakdown: mapCarveMs=358.09 summariesMs=552.96 engineRebuildIndexMs=23351.67 runtimeStartOrResyncMs=3.00; sourceGroupSize=28016376; groupSizes=[28016376]; sampleChecked=1676 sampleBad=0 oraclePartition=equal; heap=780MB |
| single_a_minus | 1 | 1 | 5.774 | 1.490 | 14254.000 | 28016375 | 1 | 1 | 1 | 1 | 1 | 778 | cell (850,850,521) A -> barrier (XY-only); toggles=1 engineMs=1.49; sourceGroupSize=28016375; groupSizes=[28016375]; sampleChecked=1676 sampleBad=0 oraclePartition=equal; heap=778MB |
| junction_false_split | 350528 | 1 | 2777.549 | 2625.905 | 13965.000 | 27665847 | 1 | 1 | 1 | 1 | 1 | 787 | remove all XY∩XZ overlap cells (350528) = one K3 edge removed; splits must stay 0 / one group: expected [27665847]; engine splits=0 groups=1; sourceGroupSize=27665847; groupSizes=[27665847]; sampleChecked=702216 sampleBad=0 oraclePartition=equal; heap=787MB |
| restore_junction | 350528 | 1 | 764.832 | 596.936 | 13911.000 | 28016375 | 1 | 1 | 1 | 1 | 1 | 803 | XY∩XZ overlap cells -> passable: toggles=350528 engineMs=596.94; expected one group [28016375]; engine groups=1; sourceGroupSize=28016375; groupSizes=[28016375]; sampleChecked=1676 sampleBad=0 oraclePartition=equal; heap=803MB |
| cut_plane_z511 | 192580 | 1 | 1419.490 | 1347.774 | 13611.000 | 27823795 | 2 | 1 | 1 | 1 | 1 | 783 | all A cells on z=511 (192580: XY-only=179668, XY∩XZ=6456, XY∩YZ=6456) A->barrier: 2 groups expected [13815608, 14008187]; engine splits=1 groups=2; sourceGroupSize=14008187; groupSizes=[13815608, 14008187]; sampleChecked=386320 sampleBad=0 oraclePartition=equal; heap=783MB |
| restore_cut | 192580 | 1 | 299.059 | 268.889 | 14176.000 | 28016375 | 1 | 1 | 1 | 1 | 1 | 800 | cut z=511 -> passable: toggles=192580 engineMs=268.89; expected one group [28016375]; engine groups=1; sourceGroupSize=28016375; groupSizes=[28016375]; sampleChecked=1676 sampleBad=0 oraclePartition=equal; heap=800MB |
| heal_single | 1 | 1 | 0.703 | 0.261 | 14018.000 | 28016376 | 1 | 1 | 1 | 1 | 1 | 800 | cell (850,850,521) barrier -> A; toggles=1 engineMs=0.26; sourceGroupSize=28016376; groupSizes=[28016376]; sampleChecked=1676 sampleBad=0 oraclePartition=equal; heap=800MB |

Total run: **129166.574 ms**; world build (analytic triple-torus + shell): 1929.467 ms; max heap 5120 MB.

Baseline breakdown: `mapCarveMs=358.09 summariesMs=552.96 engineRebuildIndexMs=23351.67 runtimeStartOrResyncMs=3.00`.

## Validation performed at every stage

- `A` = `engine.aCount()` equals the exact expected count: baseline 28016376, single A− 28016375, junction false-split 27665847, cut 27823795, restores/heal/resync as tabulated.
- groups/sizes, all `!isOpen`, source `Current SEALED` with expected group size; `verify()` + `currentPartition == oraclePartition`; independent formula sampling (uniform domain + reservoir A cells with pure-formula star-closure + explicit probes + exhaustive cut/junction checks on the relevant stages).
- BatchResult counters asserted per stage: `false-split junction`: removedA=350528, addedA=0, **splits=0**, groupsAfter=1; `restore_junction`: addedA=350528, splits=0, groupsAfter=1; `cut_plane_z511`: removedA=192580, **splits=1**, groupsAfter=2; `restore_cut`: addedA=192580, splits=0, groupsAfter=1; `single_a_minus` removedA=1; `heal_single` addedA=1.
- Optional deep probes from the design note (remove all 1,051,584 pairwise-overlap cells -> 12 groups of 2,247,066; or isolate XY -> 6 groups) are not run by this default benchmark.

## Caveats

- R512³ has ~28M passable A cells and 1.045B barrier cells; a full stage `verify()+oracle` is expensive. This is an opt-in extreme run (barrier-default solid rock only; deep junction probes are intentionally not run by default).
- Standalone-only; single run on a shared machine; treat absolute timings as order-of-magnitude and re-run on a quiet box for final performance claims.
