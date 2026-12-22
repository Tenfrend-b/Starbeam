[简体中文](PAGE_TOPOLOGY.md) | **English**

# Starbeam 1.1 preliminary probe: 16³ page topology (page-local A components, page component graph) — 2026-12-21

> Pure geometry statistics: this does not implement the 1.1 engine and does not run mods/servers; it uses the existing harness's `Geometry`/`Oracle` (baseline A = star-closed PASSABLE cells = passable interior; asserted equal one by one across the 17 geometries). Outputs: `page_topology.csv` (one row per geometry, 17 official + 4 synthetic), `pages.csv` (one row per 16³ page, 3,352 pages in total), and this report. Re-run: `powershell -NoProfile -ExecutionPolicy Bypass -File harness\run-page-topology.ps1` (or `java -Xmx3g -cp "harness\out;..\starbeam\...jar;..." bench.PageTopologyProbe results/v1.1`; about 11 s).
>
> **Audit note (2026-12-22)**: this page is a page-geometry probe for the **official 208³ placement**, not the old 1024³ placement; its candidate recommendations on "complex-page thresholds / per-cell degradation" are not the final Path B implementation — the final engine also treats the local blocks of complex pages as block-graph nodes (see `ROUND2_BENCH.md` §9). The page count/component/page-graph edge statistics here serve to explain scale compression and are not equivalent to a latency ranking.

## 0. Conventions and definitions

- **A**: the baseline's star-closed PASSABLE cells. For the 17 geometries, A = `interior` minus plugs (dumbbell 1784; the rest = passable interior); the program asserts `A == passableInteriorCount`.
- **16³ page**: the Starbeam domain (region + PAD, aligned to 16) is cut into `sx/16 × sy/16 × sz/16` pages; `full page` = 4096/4096 cells are A; `single_partial page` = 1 page-local A component and 1..4095 cells are A (**partial/edge page**); `single_cavity page` = full ∪ single_partial; `multi_2_8` = 2..8 local A components; `multi_ge9` = ≥9 local A components (the 1.1 "complex page" threshold); `empty` = 0 A.
- **Page-local component**: 6-adjacency is allowed only within the page (edges crossing pages do not count as connectivity within a component); **A group** = a 6-connected component of A over the whole domain (available in the `a_groups` column).
- **Page graph**: nodes = non-empty pages; edges = adjacent page pairs between which at least one A-A face adjacency exists (cross-page); `page_graph_edges` is the number of deduplicated undirected page pairs; `page_graph_components` is the number of connected components of the page graph.
- **Component graph**: nodes = the page-local A components of each page (`local_components_total` / `comp_graph_nodes`); edges = pairs of local components that are A-A adjacent across pages (deduplicated, undirected); `comp_graph_components` should equal `a_groups` (the program asserts equality).
- **Cross-page A-A adjacency edges**: `cross_page_aa_edges` = the number of A-A adjacent cell pairs across all page boundaries (counted per pair; `edges_x/y/z` are split by axis). The edge counts of the page graph/component graph are the numbers of "page pairs/component pairs" after deduplicating these raw adjacencies.
- **flood comparison**: **page-level BFS** starting from the page containing the source cell (number of page nodes visited `pageflood_nodes`, and the sum of A cells in those pages `pageflood_cell_sum`) vs **component-level BFS** starting from the source cell's local A component (`compflood_nodes`, `compflood_cells`) vs the true A group (`source_group_cells`). `compflood_cells == source_group_cells` holds for all 21 shapes; `*_reduction_vs_A = a_cells / flood_nodes` (total A cells of the whole geometry / number of visited nodes; larger means more pronounced page/component-level node compression).

## 1. Official 17 geometries: page classification and single-cavity coverage

`SC` = single-cavity (full + single-partial). `avg/max comps` are the average/maximum number of page-local A components across non-empty pages.

| geometry | dims | pages (total/empty/nonempty) | full | single_partial | single_cavity | multi_2_8 | multi_ge9 | A cells | avg/max comps | SC page share | SC A share |
|---|---|---:|---:|---:|---:|---:|---:|---:|---:|---:|---:|
| box5 | 16³ | 1/0/1 | 0 | 1 | 1 | 0 | 0 | 125 | 1.00/1 | 100% | 100% |
| box8 | 16³ | 1/0/1 | 0 | 1 | 1 | 0 | 0 | 512 | 1.00/1 | 100% | 100% |
| box10 | 16³ | 1/0/1 | 0 | 1 | 1 | 0 | 0 | 1,000 | 1.00/1 | 100% | 100% |
| box12 | 32³ | 8/7/1 | 0 | 1 | 1 | 0 | 0 | 1,728 | 1.00/1 | 100% | 100% |
| box16 | 32³ | 8/0/8 | 0 | 8 | 8 | 0 | 0 | 4,096 | 1.00/1 | 100% | 100% |
| box18 | 32³ | 8/0/8 | 0 | 8 | 8 | 0 | 0 | 5,832 | 1.00/1 | 100% | 100% |
| box32 | 48³ | 27/0/27 | 1 | 26 | 27 | 0 | 0 | 32,768 | 1.00/1 | 100% | 100% |
| shell64 | 80³ | 125/0/125 | 27 | 98 | 125 | 0 | 0 | 238,328 | 1.00/1 | 100% | 100% |
| shell128 | 144³ | 729/0/729 | 343 | 386 | 729 | 0 | 0 | 2,000,376 | 1.00/1 | 100% | 100% |
| shell200 | 208³ | 2197/0/2197 | 1331 | 866 | 2197 | 0 | 0 | 7,762,392 | 1.00/1 | 100% | 100% |
| hall_x | 80×16×16 | 5/0/5 | 0 | 5 | 5 | 0 | 0 | 3,087 | 1.00/1 | 100% | 100% |
| hall_y | 16×80×16 | 5/0/5 | 0 | 5 | 5 | 0 | 0 | 3,087 | 1.00/1 | 100% | 100% |
| hall_z | 16×16×80 | 5/0/5 | 0 | 5 | 5 | 0 | 0 | 3,087 | 1.00/1 | 100% | 100% |
| sphere9 | 32³ | 8/0/8 | 0 | 8 | 8 | 0 | 0 | 3,071 | 1.00/1 | 100% | 100% |
| utube | 48×48×16 | 9/5/4 | 0 | 4 | 4 | 0 | 0 | 675 | 1.00/1 | 100% | 100% |
| net4 | 48×16×48 | 9/0/9 | 0 | 9 | 9 | 0 | 0 | 2,808 | 1.00/1 | 100% | 100% |
| **dumbbell** | 48×16×32 | 6/3/3 | 0 | 2 | 2 | **1** | 0 | 1,784 | **1.33/2** | **66.67%** | **65.75%** |

**Official 17 total**: 3,152 pages = 15 empty + 3,137 non-empty; among the non-empty ones, 1,702 full (54.2%), 1,434 single_partial (45.7%), 1 multi_2_8 (1 page of dumbbell), **0 multi_ge9**.
- **A cell distribution**: A totals 10,064,756 cells; full pages 6,971,392 (69.27%), single_partial pages 3,092,753 (30.73%), multi_2_8 pages **611 cells (0.0061%)**, multi_ge9 0 cells.
- **Single-cavity coverage**: by page 3,136/3,137 = **99.968%**; by A cell (6,971,392+3,092,753)/10,064,756 = **99.994%**. **The only exception is 1 2-component page of dumbbell**.
- **Partial/edge pages**: 1,435 partial pages in total (45.7% of non-empty): 1,434 single_partial (99.93%); only dumbbell's 2-component page is not single-cavity. **Including partial/edge pages in the single-cavity optimization "1 local A component is enough to fill the whole page" is correct and important**: they contribute 30.73% of A cells.
- **full pages**: all 1,702 pages have 1 component (of course), concentrated in box32(1), shell64(27), shell128(343), shell200(1331); these pages can be processed as a whole page directly.
- Thin walls/pipe networks/spheres are **not** a source of multiple components: sphere9 8/8, utube 4/4, net4 9/9, halls 5/5 are all single-cavity pages (the intersection of a convex sphere with a page is connected; the intersection of the U-tube with a page is still connected within the page; the rings of net4 form one connected piece within each page).

## 2. Official 17 geometries: page graph / component graph / cross-page edges / page-level vs component-level flood

`pg` = page graph (nodes/edges/components); `cg` = component graph (nodes/edges/components); `raw` = total number of cross-page A-A adjacency edges (x/y/z per axis in the CSV); `src cells` = number of cells in the source A group; `src pages/span` = number of pages occupied by the source group / page bounding-box span; `page flood` = page-level BFS (nodes / total A cells); `comp flood` = component-level BFS (nodes / cells); `page red` = a_cells / pageflood_nodes.

| geometry | pg nodes/edges/comps | raw cross-page A-A (x/y/z) | cg nodes/edges/comps | a_groups | src cells (pages, span) | page flood nodes/cells | comp flood nodes/cells | page red | comp red |
|---|---|---|---:|---|---:|---:|---:|---:|---:|
| box5 | 1/0/1 | 0 | 1/0/1 | 1 | 125 (1,1) | 1 / 125 | 1 / 125 | 125× | 125× |
| box8 | 1/0/1 | 0 | 1/0/1 | 1 | 512 (1,1) | 1 / 512 | 1 / 512 | 512× | 512× |
| box10 | 1/0/1 | 0 | 1/0/1 | 1 | 1000 (1,1) | 1 / 1000 | 1 / 1000 | 1000× | 1000× |
| box12 | 1/0/1 | 0 | 1/0/1 | 1 | 1728 (1,1) | 1 / 1728 | 1 / 1728 | 1728× | 1728× |
| box16 | 8/12/1 | 768 (256/256/256) | 8/12/1 | 1 | 4096 (8,8) | 8 / 4096 | 8 / 4096 | 512× | 512× |
| box18 | 8/12/1 | 972 (324×3) | 8/12/1 | 1 | 5832 (8,8) | 8 / 5832 | 8 / 5832 | 729× | 729× |
| box32 | 27/54/1 | 6144 (2048×3) | 27/54/1 | 1 | 32768 (27,27) | 27 / 32768 | 27 / 32768 | 1214× | 1214× |
| shell64 | 125/300/1 | 46,128 (15,376×3) | 125/300/1 | 1 | 238,328 (125,125) | 125 / 238,328 | 125 / 238,328 | 1907× | 1907× |
| shell128 | 729/1944/1 | 381,024 (127,008×3) | 729/1944/1 | 1 | 2,000,376 (729,729) | 729 / 2,000,376 | 729 / 2,000,376 | 2744× | 2744× |
| **shell200** | **2197/6084/1** | **1,411,344 (470,448×3)** | **2197/6084/1** | 1 | **7,762,392 (2197,2197)** | 2197 / 7,762,392 | 2197 / 7,762,392 | **3533×** | **3533×** |
| hall_x | 5/4/1 | 196 (196/0/0) | 5/4/1 | 1 | 3087 (5,5) | 5 / 3087 | 5 / 3087 | 617× | 617× |
| hall_y | 5/4/1 | 196 (0/196/0) | 5/4/1 | 1 | 3087 (5,5) | 5 / 3087 | 5 / 3087 | 617× | 617× |
| hall_z | 5/4/1 | 196 (0/0/196) | 5/4/1 | 1 | 3087 (5,5) | 5 / 3087 | 5 / 3087 | 617× | 617× |
| sphere9 | 8/12/1 | 639 (213×3) | 8/12/1 | 1 | 3071 (8,8) | 8 / 3071 | 8 / 3071 | 384× | 384× |
| utube | 4/3/1 | 27 (18/9/0) | 4/3/1 | 1 | 675 (4,4) | 4 / 675 | 4 / 675 | 169× | 169× |
| net4 | 9/12/1 | 378 (189/0/189) | 9/12/1 | 1 | 2808 (9,9) | 9 / 2808 | 9 / 2808 | 312× | 312× |
| **dumbbell** | **3/2/1** | 86 (86/0/0) | **4/2/2** | **2** | 892 (2,2) | **3 / 1,784** | **2 / 892** | 595× | 892× |

- For single-cavity geometries the page graph and the component graph are completely isomorphic (1 component per page), and page-level/component-level flood results are identical.
- **dumbbell is a counterexample to page-level flood**: 3 non-empty pages are connected into 1 component in the page graph through page(1,0) (which contains 2 local components: the left corridor + the right corridor/room B); a page-level BFS from the source page visits 3 pages and **1,784 cells (swallowing the far-end room too)**; the component-level BFS visits only 2 local components, **892 cells** = the true source group. So as soon as there are 2..8-component pages, one must use the component-level graph (or split by component first); the page-node graph mixes different A groups together.
- **Node compression ratio** (page-level BFS vs per-cell A): shell200 7,762,392→2,197 pages (3,533× fewer; the same 2,197 nodes at component level); shell128 2,744×; shell64 1,907×; box32 1,214×; box16 512×; sphere9 384×; net4 312×; utube 169×; the small rooms box5–12 hit directly in 1 page (125–1,728×). Page graph edge count = 8447 (official 17 total), raw cross-page A-A adjacency edges 1,848,098 (x/y/z in the CSV); for large geometries edges/nodes ≈ 2.77 (shell200 6084/2197), a constant of regular 3D grid face adjacency.

## 3. Synthetic stress shapes (probe-only, `kind=synthetic`, not the official 17, nor valid sealed rooms)

To test how the 8-component threshold and small-group/small-span skipping behave on pipe networks/thin walls/multi-cavity arrays, 4 deterministic A shapes were added (construction in `PageTopologyProbe.syntheticShapes()`; all on 16-aligned domains):

| shape | construction | pages/nonempty | single (full+partial) | multi_2_8 | multi_ge9 | A cells | avg/max comps | SC A share | pg nodes/edges/comps | cg nodes/edges/comps | a_groups | page flood | comp flood |
|---|---|---|---:|---:|---:|---:|---:|---:|---|---|---:|---|---|
| `syn_pipe_grid_1x1_p4` | 64³, 1×1 pipes along Z; 4 pipes each in x and y per page (pitch 4 in page) | 64/64 | 0 | 0 | **64** | 16,384 | 16/16 | 0% | 64/48/16 | 1024/768/256 | 256 | 4 nodes / 1,024 cells | 4 / 64 |
| `syn_pipe_grid_3x3_perpage9` | 64³, 3×3 pipes along Z, pitch 5 in page (3×3=9 pipes/page) | 64/64 | 0 | 0 | **64** | 82,944 | **9/9** | 0% | 64/48/16 | 576/432/144 | 144 | 4 / 5,184 | 4 / 576 |
| `syn_pipe_manifold_3x3_header` | same 3×3 pipes as above + z=48..50 entire header slab (merges all pipes) | 64/64 | 16 | 0 | **48** | 91,344 | 7/9 | 31.9% (only header z-pages; 68.1% in ≥9 pages) | 64/72/1 | 448/456/1 | 1 | 64 / 91,344 | **448 / 91,344** |
| `syn_thinwall_micro_rooms` | 32³, 3×3×3 small rooms separated by 1-cell walls at pitch 4 | 8/8 | 0 | 0 | **8** | 13,824 | 64/64 | 0% | 8/0/8 | 512/0/512 | 512 | **1 / 1,728** | **1 / 27** |

- **The 8-component threshold is triggered by ordinary pipe networks**: 3×3 pipes give exactly 3×3=9 local components per 16³ page → all 64 pages fall into `multi_ge9`; 1×1 pipes → 16 per page; thin-wall micro-room arrays → 64 per page; for the manifold, 48/64 pages have 9 components (but the whole network has only 1 A group: the header pages merge the 9 pipes, and the component graph with 448 nodes/456 edges is still maintainable).
- **`syn_pipe_manifold` shows the value of the 2..8/≥9 topology and of the component graph**: if these pages were treated as "complex pages" and degraded to per-cell, A=91,344 cells; the component graph with 448 nodes (204× compression) can traverse them; the page-level graph with 64 nodes can also reach everything (1 A group), but 48 pages have 9 components each, so page nodes alone cannot express "which pipe belongs to which group".
- **`syn_thinwall_micro_rooms` is a strong counterexample to page-level flood and "small-span skipping"**: 8 pages each with 64 isolated 3³ rooms; the page graph has 8 isolated nodes, the component graph 512 nodes/512 groups. The source group has 27 cells and occupies only 1 page; yet a page-level BFS visiting 1 page would bring in **1,728 cells (64 rooms)**, 64× wrong; the component-level BFS correctly gives 27 cells. If after "small-span can skip topology" one still used page-level nodes, the other 63 groups on the same page would be mixed in.
- **`syn_pipe_grid_*`**: the source group has only 64/576 cells and spans 4 pages; component-level BFS: 4 nodes/64 or 576 cells (correct); page-level BFS: 4 pages/1024 or 5184 cells (counting the other 15/8 pipes on the same pages too, 16×/9× wrong). Page-graph connected components 16 (by x,y page columns), component-graph connected components 256/144 (= number of A groups) — the page-level graph cannot distinguish different pipe groups.

## 4. Interpretation of thresholds/skipping strategies

1. **Single-cavity page coverage (including partial/edge pages)**: across the official 17 geometries, **99.968% of pages / 99.994% of A cells** are single-cavity; 99.93% of partial pages are single-cavity; 100% of full pages. — **"1 local A component is enough to fill the whole page" applies extremely broadly**; including partial/edge pages (45.7% of non-empty pages, 30.7% of A cells) is correct and necessary. The only exception is one 2-component page of dumbbell (611 cells, 34.25% of dumbbell's A) — the 2..8 topology must exist; otherwise this benchmark geometry would be wrong.
2. **8-component threshold**: in the official 17, `max comps = 2`, `multi_ge9 = 0`; threshold 8 **is not triggered** for "ordinary rooms/shells/corridors/spheres/simple U-tubes/ring networks" (equivalent to handling only 1-component pages + 1 2-component page). But on synthetic pipe networks, **9 3×3 pipes per 16³ page** is a natural construction, falling exactly into `>=9` complex pages (0% single-cavity coverage); 1×1 pipes/thin-wall micro-rooms are even higher (16/64). Therefore:
   - If 1.1's target content is mainly ship rooms/large cabins/shells: threshold 8 is enough (could even be lower, down to 2/4; 2 already covers dumbbell), and the main benefit comes from 1-component pages.
   - If the target content includes **dense parallel pipes/small-cabin arrays** (≥9 pipes or ≥9 small cabins per 16³ page): threshold 8 would classify all of them as complex and lose the page-level optimization; `syn_pipe_grid_3x3` (9 components), `syn_pipe_grid_1x1` (16), `syn_thinwall` (64) are all like this. Consider raising the threshold to **16** (covers 3×3 pipes; 1×1 pitch4 still complex), or maintaining a 9–16-component component graph on such regular pipe networks (the manifold's 448-node graph is still small); but the maintenance cost and complexity need to be measured.
   - The `>=9` bucket is 0 in the official 17, so the official 17 **cannot** be used to validate the "complex-page path"; synthetic shapes provide boundary cases (9/16/64).
3. **Small-group/small-span skipping**: official 17 source-group page spans: box5–12=1 page; box16/18=8; box32=27; shell64=125; shell128=729; shell200=2197; halls=5; sphere9=8; utube=4; net4=9; dumbbell=2 pages. If "span ≤8 pages" skips topology: it covers box5–18, sphere9, utube, all of which are single-cavity pages (page graph == component graph), so **either page-level or per-cell is safe**; net4 (9), dumbbell (2, but containing a 2-component page) expose different problems whether outside or inside the threshold. Synthetic counterexamples: `syn_pipe_grid_*` source group spans 4 pages (≤8) but there are 15/8 other pipes on the same pages (page-level flood would overcount 16×/9×); `syn_thinwall` source group 1 page (≤8) but 64 groups on the same page (overcount 64×); dumbbell source group spans 2 pages (≤8) yet page-level flood overcounts 2× because of the 2-component page (1784 vs 892). **Therefore "small-span skipping" can only skip topology construction and switch to per-cell/within-group BFS (or prune by the component graph); it must not use page-level nodes for flood after skipping**; the criterion must also include "every page involved in the group has only 1 local component" (i.e. single-cavity), otherwise a small span like dumbbell would also be wrong. If "small group" means the group's A cell count is very small (e.g. ≤ some threshold), per-cell flood is safe (`syn_pipe_grid` 64/576 cells per group, thinwall 27 cells per group, per-cell cost is tiny); but replacing per-cell with "small span" by page count would be wrong.
4. **Page-level vs component-level flood nodes/cost**: for single-cavity geometries the two are equivalent; page-level BFS node count = A cell count / 169–3,533 (shell200 2197 vs 7.76M); edge count 6,084 (about 2.77× nodes). With multi-component pages, the page-node graph mixes groups (dumbbell, pipe grids, thinwall), so the component graph must be used: manifold 448 nodes/456 edges (vs A=91,344, 204× compression); pipe_grid_3x3 576 nodes/432 edges (source group 4 nodes); thinwall 512 nodes (source group 1 node); dumbbell 4 nodes/2 edges (source group 2 nodes). **Node compression of the page component graph relative to per-cell A is 2,197 vs 7.76M on the large official geometries; on small/multi-cavity shapes it depends on the number of components per page and no longer has 1000×-level compression (manifold 204×, pipe_grid_3x3 source group 4 nodes/576 cells, thinwall 1 node/27 cells)**.
5. **"Full pages"**: 1,702 pages (54.2% of non-empty pages; 69.3% of A cells) can be filled directly as whole pages, without component BFS; within shell64/128/200 they account for 27/343/1331 pages. Partial pages are still the majority (1,435 pages, 45.7%), so "whole-page filling of partial/edge pages" determines whether single-cavity coverage can approach 100% — the measured value is 99.99% of A.

## 5. Known boundaries

- Only **baseline** A (no edits) is tested. Changes to A after edits in 1.1 (e.g. the original `results/kernel` toggle/net4 +14 former skin, etc.) would change page topology; this report does not represent the edited-state distribution. It can be generalized to any barrier state and re-run following `Geometry`/`Oracle.analyze`.
- The synthetic `syn_*` shapes are not valid sealed geometries (no barrier/skin, not a single sealed room); they are only for threshold/graph-structure stress testing and cannot replace the baseline statistics of the 17 geometries; `page_topology.csv` uses the `kind` column to distinguish official/synthetic.
- "Page-graph connected components" and "component-graph connected components" are 1 and 2 respectively for dumbbell; the number of A groups is given by `a_groups` (6-connected components of A over the whole domain). `page_node_reduction_vs_A` uses total A cells of the whole geometry / number of flood page nodes; for source-group compression use `source_group_cells / pageflood_nodes` (dumbbell 892/3=297×; thinwall 27/1=27×; pipe_grid_3x3 576/4=144×). Full columns are in the CSV.
- Files: `page_topology.csv` (21 rows × 52 columns), `pages.csv` (3,352 pages: geometry,page_x,page_y,page_z,a_cells,local_components,page_type). Re-run script `harness/run-page-topology.ps1`; source `harness/src/main/java/bench/PageTopologyProbe.java`. The original `results/kernel`, `results/kernel-raised`, `geometries/geometries.json` are all unmodified.
