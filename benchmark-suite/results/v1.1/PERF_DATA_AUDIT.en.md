[简体中文](PERF_DATA_AUDIT.md) | **English**

# Starbeam 1.1 performance data reliability audit

> Audit date: 2026-12-22. Scope: the final-engine (`SealEngine.java` SHA256 `31E58568…D206`) performance numbers, labels and provenance in `README.md`, `README.en.md` and `benchmark-suite/results/v1.1/`.
> Method: compare the values in the reports/READMEs item by item against the final/old/initial CSVs and logs; independently recompute page topology, check counts, test counts, build artefacts and hashes. No raw measurement data was modified; only incorrect labels, definitions and outdated metadata were corrected.

## 1. Conclusions

- **No fabricated timing data was found.** The README's five performance tables contain 29 rows of timing values in total, and after rounding to the precision shown in the tables, all of them can be reproduced from `round2_new_percentiles.csv`, `shell200_lifecycle.csv` and the standalone CSV. The 53-row table in `ROUND2_PERF_SUMMARY.md` (909 numeric cells) and the 2,054 values / 29 rows in `SCENARIOS.md` §3–§5 and §3.8 also passed machine checking, with 0 numeric mismatches.
- **The main issues found and corrected are not the numbers themselves, but labels, statistical definitions and version attribution**: treating the 2,366 bulk components of the split state as the baseline block count; describing the 0.184 ms of `door_close/manifold_cut3` as a "single-pipe cross-section cut"; describing the A+ merge long tail of block-by-block wall teardown as a "large-group split"; mixing the old 1024³ placement's 1.76 ms / 0.591 ms / 438.9 ms with the final numbers from the official 208³ placement; labelling the initial results of `round2_new_6b9f58f5` as the "new-engine full run".
- **Numeric definitions are now explicit down to "series + n + statistic"**: the official door-close p50 2.85 ms (n=9), the repeated-stress p50 1.35 ms (n=10) and the old-placement `TwoLevelBench` 1.76 ms are four different experiments and cannot be interchanged.
- The current reactor's automated tests **all 213 pass** (this audit actually ran `mvn -o -q test`: core 9 + reference 12 + engine 107 + bridge 20 + standalone 20 + paper 12 + platform 33, 0 failure/error).

## 2. Core numbers that passed verification

Final engine = A+ fixed build `31E58568…D206`; final full run = `new-aplusfix-31e58568` (`round2_new_perf.csv` 21,066 data rows, `round2_new_steps.csv` 517,100 steps, 0 failure).

| Number | Source/series | Check result |
|---|---|---|
| `shell200` A=7,762,392, 208³ domain, 2,197 pages | `round2_new_percentiles.csv` `baseline_build/shell200`; `PAGE_TOPOLOGY.md` §1 | Pass |
| Baseline block count **2,197** (one single-cavity component per page) | `PAGE_TOPOLOGY.md`, `DEGRADATION.md` §10 | Pass; **2,366 is only the `floodBulkComponents` of the true-split state** (2,028 single-cavity pages + 169 two-component pages ×2) |
| Block-by-block ordered wall build 39,204 steps: total 1,578.78 ms; p50/p95/p99 0.0259/0.0524/0.1112 ms; max 253.91 ms | `wall_perblock_build/shell200` | Pass; fast-negation hits 39,035/39,204 (99.57%), 169 floods |
| Block-by-block ordered wall teardown 39,204 steps: total 526.60 ms; p50/p95/p99 0.0079/0.0144/0.0527 ms; max 124.38 ms | `wall_perblock_destroy/shell200` | Pass; `splits=0`, `flood=0`, `merges=39,205`; this is the A+ merge/block re-ownership long tail, not a split |
| Whole partition wall one-batch build: p50 1,227.38 ms, total 5,640.89 ms, n=5 | `wall_batch_build/shell200` | Pass; single runs 634.15–1,329.76 ms, affected by same-machine load; same-round repeated-stress p50 429.95 ms (n=6) |
| Whole partition wall one-batch teardown: p50 68.42 ms, total 448.26 ms, n=6 | `wall_batch_break/shell200` | Pass |
| Door close (official isolated): p50 2.847 ms, n=9; door open 0.108 ms, n=9 | `door_close/shell200`, `door_open/shell200` | Pass |
| Door close (repeated stress ×10): p50 1.349 ms, n=10; door open 0.032 ms, n=10 | `stress_shell200_door_close`, `stress_shell200_door_open` | Pass; used only for the stress series, does not replace the official isolated results |
| Door close (old 1024³ placement `TwoLevelBench`): 1.76 ms (three rounds 3.40/1.76/1.48) | `bench-round2/pathb/PATHB_REPORT.md` | Pass; old-placement comparison only |
| Interior single-cell A−1 / A+1 p50 0.043 / 0.011 ms (n=3); outer-shell break/repair 1.61 / 0.198 ms (n=3) | `round2_new_percentiles.csv` | Pass |
| Single-pipe 3×3 cross-section whole-batch cut (stress ×40): p50 0.116 ms, n=40 | `stress_manifold_cut3_cut` | Pass; **0.184 ms is `door_close/manifold_cut3` (blocking a 1×1 doorway, n=38), not a cross-section cut** |
| `shell200` one-shot initial creation p50 662.40 ms (n=2; idle re-measurement 520.88 ms, n=3) | `shell200_lifecycle.csv` / `round2_new_percentiles.csv` | Pass; the main value is affected by load |
| Per-cell initial creation 235,224 steps, total 5,590.00 ms; per-cell teardown 235,224 steps, total 111,875.11 ms | `shell200_lifecycle.csv` | Pass (sum of pure `applyChanges` wall time; `verify`/oracle/map_fill not included) |
| Final full run: 247.9 s, 21,066 rows, 517,100 steps, 3,753 checks; verify 833, engine oracle 138, independent oracle 3,746; 0 failure | `round2-new-aplusfix.log`, `round2_new_perf.csv`, `round2_new_steps.csv` | Pass (`perfRows=20588` on the `result` line is the old count before the 477 agg rows were appended; the CSV actually has 21,066 rows; `ROUND2_NEW_TABLES.md` has a note) |
| 17 official shapes: 3,137 non-empty pages, 3,136 single-cavity pages (99.968% of pages, 99.994% of A); 30.73% of A in partial/edge pages | `PAGE_TOPOLOGY.md` / external `page_topology.csv`, `pages.csv` | Pass; of the 1,435 partial/edge pages, 1,434 are single-cavity (the only exception: the two-component dumbbell page with 611 A) |
| `shell200` page graph: 2,197 nodes, 6,084 deduplicated page-graph edges; raw cross-page A–A adjacency 1,411,344 pairs | `PAGE_TOPOLOGY.md` §2 | Pass; the probe placement is the **official 208³**, not the old 1024³ |

## 3. Mislabeled/outdated content corrected in this audit

1. **Baseline ownership block 2,366 → 2,197** (the scale paragraph of the Chinese and English READMEs): 2,366 is the traversal volume of `floodBulkComponents` in the split state, not the block count of the complete empty 208³ shell. Corrected in the body text while retaining the correct explanation of 2,366.
2. **The label of `manifold_cut3` 0.184 ms**: changed from "single-pipe cross-section cut" to "closing a 1×1 doorway at the cross-section (A− true split)"; the actual whole-batch 3×3 cross-section cut is 0.116 ms (stress ×40; isolated batch 1.197 ms, n=12). Corrected the comparison row in `SCENARIOS.md` §3.8, the related sentences in `README*` and the table in `docs/starbeam-performance-origins.md`, and synchronised the `_docs_build` template/table.
3. **Attribution of the 526.6 ms block-by-block wall teardown**: changed from "dominated by large-group split steps" to the A+ merge/block re-ownership long tail (`splits=0`, `flood=0`, `merges=39,205`; max 124.4 ms; slowest 10 steps 153.4 ms, accounting for 29%).
4. **Placement and statistical definitions of the door-close/whole-wall numbers**: `TwoLevelBench` (old 1024³) 438.9 ms, 1.76 ms and 0.591 ms are labelled separately from the official 208³ final full run (1,227 ms, 2.85 ms, 0.116 ms); added n=10 for the 1.35 ms stress door close and n=9 for the 2.85 ms isolated door close. Also corrected sentences in `DEGRADATION.md`, `MAINTAINING.md` and `ROUND2_BENCH.md` that did not label the old placement.
5. **Page-topology attribution**: in `README*` and `docs/starbeam-performance-origins.md`, "old 1024³ placement" was changed to the official 208³; 6,084 is explicitly deduplicated page-graph edges (not raw A–A adjacency).
6. **Random wall teardown in `SCENARIOS.md` §3**: the 4,382 ms of random **wall build** was originally written as random reverse-order teardown; random teardown is actually 369.1 ms (old 117.6, 3.14× slower). Now split into "random wall build 4,382 ms" and "random wall teardown 369.1 ms".
7. **Other numeric corrections**: `SCENARIOS.md` 128³ stress door values → p50 0.014/0.498 ms; `shell200` block-by-block ordered wall build max 227 → 253.9 ms; the baseline p50 "2.1×" changed to p50 1.58× / total time 2.1×; `docs/starbeam-performance-origins.md` fast-negation-off time 18.5 s → 23,190.9 ms; `ROUND2_BENCH.md` §9.1's "new-engine full run 336.6 s / 21,066 rows" is clarified as the initial 6B (the final full run is in §9.5, 247.9 s), and the multipliers in that report's door/stress sections are recalculated uniformly by total time (e.g. stress door close 165×→170×, stress door open 737×→1,105×; `door_close/shell200` gives both p50 116× and total 127×).
8. **Wording**: removed absolute statements such as "every operation is extremely fast", "flooding always stays within a stable budget" and "comprehensively better than", replacing them with "local single-cell engine time; true splits/batch operations counted separately", and explaining that A+ does not comprehensively outperform the old version; added that run time excludes server ticks/the event bridge/the network; 1.0 historical numbers (glass house A≈2,280, flower/dumbbell/pipe group counts) are marked as 1.0 historical data.
9. **Non-timing metadata**: the README's current release jar changed to the actual 422,399 B / `68C26293…`; noted that the Paper high-load stress test was done on the 395,288 B / `F910CD9E…` build and the current jar was not rerun; test count unified to 213; module count 7 → 8 (including `starbeam-platform`).

## 4. Data availability and evidence levels

> **2026-12-22 supplementary import**: the raw evidence that this audit previously had only in the local `benchmark-suite` working copy has now been committed to this repository. For the entry point and verification method see [`../RAW_DATA.zh-CN.md`](../RAW_DATA.md) and [`../RAW_DATA_MANIFEST.csv`](../RAW_DATA_MANIFEST.csv); large CSVs are losslessly compressed as `.csv.gz`, with 1,060 imported files in total (about 1.03 GB of raw data, about 160 MB after compression). This section retains the evidence grading at the time of the audit and notes the location after import.

**Directly verifiable in the repository (aggregate tables):**

- `round2_new_percentiles.csv` (per-series n, total, mean, min, p70/p80/p95/p99, max and counter totals for the final engine)
- `round2_percentiles.csv` (old 1.1-final baseline, corresponding to A/B)
- `bench-round2/shell200_lifecycle.csv` (creation/teardown summary)
- `perf.csv` (old 1024³ placement, first round; historical values such as the `2,366` split-state count and the old 1.76 ms can be checked in it)
- `starbeam-standalone/results/*.csv`, `stress-live/comparison-paper-vs-standalone.csv`, `kernel-mincap-all/*.csv`

**Raw evidence (all in this repository since 2026-12-22; paths relative to `benchmark-suite/`):**

- `results/v1.1/round2_new_perf.csv.gz` (originally 7.69 MB; 21,066 rows of full counts and all check/verify/oracle flags), `round2_new_steps.csv.gz` (originally 85.7 MB; 517,100 per-block records), `round2_new_fn_off_*`, `round2_new_6b9f58f5_*`
- `results/v1.1/page_topology.csv`, `pages.csv`; `bench-round2/Round2Bench.java`, `run-round2.ps1`, `analyze-round2.py`, `round2-*.log`; `round2_shapes_new_*`
- `results/v1.1/stress-live/{csv,logs,scripts,standalone}` and Paper stress-test environment records; the smoke raw records in `results/v1.1/live-smoke/`
- Raw runs in `results/kernel-mincap-all/raw/` for 17 shapes × 4 mod ports, plus `logs/`, `summary/`, `validation/`, `tables/`; raw for `kernel-raised/` and `kernel/`; `harness/src/` and rerun scripts

**Therefore, after cloning the repository you can check the tables listed in this document and recompute the raw samples.** The items below that previously relied on "report/external raw support" now all have raw rows in the repository; when citing them, still understand them according to each report's definitions — the audit did not write a separate recomputation script for each item at the time:

- 3,137/3,136/99.968%/99.994%/30.73% and 6,084 page-graph edges: `results/v1.1/page_topology.csv`, `pages.csv`, `bench-round2/` probe source
- Per-cell creation/teardown A@25/50/75% values, 834M accesses, 1.85–2.30 s room preparation time: `results/v1.1/round2_new_steps.csv.gz` and the lifecycle CSV
- `TwoLevelBench` 438.9 ms breakdown (old placement `pathb` report), 161 MB heap reference: `results/v1.1/bench-round2/pathb/`
- Paper live `24.4 s / 19.4 s / 39,203 pending / 0-of-1024 queue / +25 batches / 0 watchdog`: `results/v1.1/stress-live/` CSV and logs
- New shapes `sphere200/torus_200_r32/sqring_200_r32/grape_medium`: `results/v1.1/round2_shapes_new_*` and `bench-round2/` raw rows

Data import rules, unimported third-party binaries/server directories, credential redaction and per-file SHA-256: see [`../RAW_DATA.zh-CN.md`](../RAW_DATA.md) and [`../RAW_DATA_MANIFEST.csv`](../RAW_DATA_MANIFEST.csv). The conclusions of this audit are unchanged: no fabrication was found in core timing values; label and definition corrections, and the measurement limitations, still stand as described in §3 and §5.

## 5. Measurement limitations that must be retained

- **Shared machine**: during the final full run 19:31–19:35, standalone/R512 and other jobs were on the same machine; `wall_batch_build/shell200` p50 1,227 ms (n=5, fastest 634 ms) and the same-round stress p50 430 ms (n=6) differ noticeably and cannot be taken as steady-state values in a quiet environment. The old baseline round had 60–70% load; old and new loads were asymmetric.
- **Small samples**: baseline n=2, interior/outer-shell single-cell n=3, whole-batch build n=5, batch teardown/whole-wall restore n=6, door n=9; these p95/p99 and max values are the same or close, so they only serve as order-of-magnitude references. Per-block tables have n from hundreds to 39,204 and are statistically stronger.
- **Measurement boundary**: all p50/p95/p99 values are wall timing of `applyChanges`/`rebuildIndexFromMap` in the pure Java probe; they exclude server tick scheduling, the event bridge, the coalescing window, the network and disk. The README states this explicitly; Paper live numbers are listed separately and use the 395,288 B build.
- **Not measured**: `shell200` block-by-block outer-shell teardown, long thin 1-cell channels, scattered multiple holes, whole-wall true-split memory under a 2 GB heap, and real player-client latency; existing numbers must not be extrapolated into measured conclusions.

## 6. Reproduction entry points

```powershell
# 在仓库根目录
mvn -o -q test        # 213 tests, 0 failures/errors
```

If you only need to check the final aggregate values cited in this audit: read `round2_new_percentiles.csv` directly (`series_id` = the `phase/shape` in the text) and `shell200_lifecycle.csv`; for the baseline comparison read `round2_percentiles.csv`. Rerun commands for Paper live, the topology probe, new-shape and per-step raw data are in the "rerun/entry" sections of the respective reports; the corresponding raw files are required (see §4).
