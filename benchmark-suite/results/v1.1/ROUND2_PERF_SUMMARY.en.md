[简体中文](ROUND2_PERF_SUMMARY.md) | **English**

# Starbeam 1.1 Round 2 performance quick reference (final A+ fixed build `31E58568`)

In one sentence: on `shell200` (official 208³ placement), the final engine (Path B two-level ownership + fast negation + A+ incremental block fix): baseline rebuild p50 662 ms (n=2), ordered block-by-block wall build total 1,579 ms (per-step p50 0.026 ms, n=39,204), whole-face one-batch build p50 1,227 ms (n=5, concurrent load on the same machine; fastest single run 634 ms), whole-face one-batch teardown p50 68.4 ms (n=6), block-by-block wall teardown total 527 ms (p50 0.0079 ms, n=39,204), door open p50 0.108 ms (n=9), door close p50 2.85 ms (n=9; repeated stress 10 runs p50 1.35 ms); single-cell A+1 p50 0.011 ms (n=3). All tables below are measured on the **final engine**, in ms, `total (p50 / p95 / p99)`; the old-version comparison and residual items are in the footnotes.

- Data: `round2_new_{perf,steps,percentiles}.csv` (final engine `opt-aplusfix-31e58568`, 247.9 s, 0 failures, 517,100 steps, 3,753 checks all passed), `bench-round2/round2_shapes_new_*` (final, 19:36), `kernel-mincap-all/tables/baseline_matrix_main_ms.csv`.
- Conventions: official `Geometry.java` placement (`shell200` 208³/base2); block-by-block = 1 `applyChanges` per step (ordered = row-major, teardown = reverse order); whole-batch = one `applyChanges` for the whole partition wall face; baseline rebuild = `rebuildIndexFromMap` (excluding map fill). Excludes oracle/verify. For full n, p70/p80, min/max and the old→new comparison see [`ROUND2_NEW_TABLES.md`](bench-round2/ROUND2_NEW_TABLES.md), [`ROUND2_BENCH.md`](ROUND2_BENCH.en.md) §9.5, [`SCENARIOS.md`](SCENARIOS.en.md) §3.
- Data reliability audit (2026-12-22; value re-check, conventions, mislabel corrections and source limitations): [`PERF_DATA_AUDIT.md`](PERF_DATA_AUDIT.en.md).
- Note: during the final full rerun (19:31–19:35) there was concurrent load on the same machine from standalone/R512 and others (`round2_shapes_new_*` started only after 19:36), so whole-batch/whole-row absolute numbers are inflated (e.g. `shell200` whole-face build p50 1,227 ms, fastest single run 634 ms; the initial 6B build at 19:01–19:07 had p50 510 ms); the baseline and old-round loads were asymmetric. Block-by-block wall teardown `shell200` still has a ~4.7× residual; for the `shell128` single-cell A+1, `shadow_repair/shell128`, `shell_perblock_build/shell128` 1.57× and other residuals see ROUND2_BENCH §9.5.

## 1. Regular geometries (boxes + square empty rooms; 10)

| Shape | Baseline rebuild p50 | Block-by-block build: total (p50 / p95 / p99) | Whole-batch build: total (p50 / p95 / p99) | Block-by-block teardown: total (p50 / p95 / p99) | Whole-batch teardown: total (p50 / p95 / p99) |
|---|---:|---|---|---|---|
| `box5` | 0.0927 | 2.655（0.007 / 0.0646 / 0.1004） | 1.034（0.07 / 0.2758 / 0.2758） | 1.644（0.006 / 0.0311 / 0.0765） | 0.6155（0.0362 / 0.1096 / 0.1096） |
| `box8` | 0.1011 | 1.708（0.0045 / 0.0253 / 0.1639） | 4.128（0.3236 / 0.526 / 0.526） | 1.474（0.0041 / 0.0233 / 0.0319） | 2.597（0.1771 / 0.2732 / 0.2732） |
| `box10` | 0.3538 | 2.72（0.0052 / 0.0249 / 0.1194） | 3.511（0.1997 / 0.6593 / 0.6593） | 2.279（0.0028 / 0.0058 / 0.0312） | 2.484（0.1218 / 0.4444 / 0.4444） |
| `box12` | 0.2041 | 2.634（0.0045 / 0.015 / 0.0433） | 3.053（0.2266 / 0.3638 / 0.3638） | 1.122（0.003 / 0.0063 / 0.0192） | 4.434（0.2917 / 0.5889 / 0.5889） |
| `box16` | 0.4921 | 2.635（0.0085 / 0.0194 / 0.1404） | 6.448（0.4718 / 0.8369 / 0.8369） | 1.559（0.0037 / 0.0182 / 0.0325） | 7.435（0.2806 / 2.359 / 2.359） |
| `box18` | 0.5718 | 2.126（0.0035 / 0.0089 / 0.071） | 9.993（0.7652 / 1.806 / 1.806） | 1.114（0.0024 / 0.0054 / 0.0166） | 5.403（0.3352 / 0.7717 / 0.7717） |
| `box32` | 3.084 | 7.666（0.0039 / 0.0135 / 0.0541） | 41.53（3.546 / 5.327 / 5.327） | 2.617（0.0019 / 0.0041 / 0.0161） | 14.00（0.8818 / 1.754 / 1.754） |
| `shell64` | 14.05 | 20.77（0.0031 / 0.0061 / 0.0236） | 79.45（11.04 / 12.19 / 12.19） | 6.63（0.0013 / 0.0024 / 0.0105） | 20.20（2.124 / 3.577 / 3.577） |
| `shell128` | 120.4 | 138.1（0.0052 / 0.0113 / 0.0262） | 753.6（120.9 / 142.5 / 142.5） | 32.34（0.0016 / 0.0027 / 0.0099） | 92.92（11.91 / 19.87 / 19.87） |
| `shell200` | 662.4 | 1,579（0.0259 / 0.0524 / 0.1112） | 5,641（1,227 / 1,330 / 1,330） | 526.6（0.0079 / 0.0144 / 0.0527） | 448.3（68.42 / 106.2 / 106.2） |

## 2. Heterogeneous geometries (long halls / sphere / U-tube / four-room loop corridor / dumbbell; 7)

| Shape | Baseline rebuild p50 | Block-by-block build: total (p50 / p95 / p99) | Whole-batch build: total (p50 / p95 / p99) | Block-by-block teardown: total (p50 / p95 / p99) | Whole-batch teardown: total (p50 / p95 / p99) |
|---|---:|---|---|---|---|
| `hall_x` | 0.1906 | 0.8242（0.0024 / 0.0047 / 0.0762） | 1.627（0.123 / 0.1941 / 0.1941） | 0.4743（0.0016 / 0.0033 / 0.0137） | 0.4511（0.0259 / 0.0728 / 0.0728） |
| `hall_y` | 0.1818 | 2.14（0.0041 / 0.0289 / 0.2347） | 2.341（0.1289 / 0.4859 / 0.4859） | 0.7477（0.0027 / 0.0078 / 0.0266） | 0.551（0.0314 / 0.1033 / 0.1033） |
| `hall_z` | 0.1904 | 1.528（0.0032 / 0.0122 / 0.2592） | 2.639（0.1766 / 0.4861 / 0.4861） | 0.4383（0.0016 / 0.0042 / 0.0171） | 0.8771（0.0489 / 0.162 / 0.162） |
| `sphere9` | 0.4042 | 2.042（0.0023 / 0.011 / 0.2149） | 6.469（0.5135 / 0.7944 / 0.7944） | 2.412（0.0035 / 0.0222 / 0.2055） | 4.513（0.2665 / 0.8984 / 0.8984） |
| `utube` | 0.3276 | 2.611（0.0145 / 0.1778 / 0.2579） | 1.885（0.147 / 0.2936 / 0.2936） | 1.047（0.0118 / 0.0374 / 0.0674） | 0.5206（0.0315 / 0.0589 / 0.0589） |
| `net4` | 1.016 | 4.513（0.0097 / 0.2027 / 0.2813） | 3.904（0.3323 / 0.4442 / 0.4442） | 2.525（0.0055 / 0.0246 / 0.0494） | 0.937（0.0658 / 0.0876 / 0.0876） |
| `dumbbell` | 0.5213 | 1.701（0.0078 / 0.0132 / 0.1575） | 3.694（0.3271 / 0.4093 / 0.4093） | 1.019（0.0057 / 0.011 / 0.0267） | 2.442（0.1704 / 0.2505 / 0.2505） |

## 3. New shapes (spheres / tori / square rings; 29; old→final see `ROUND2_SHAPES.md` §6)

| Shape | Baseline rebuild p50 | Block-by-block build: total (p50 / p95 / p99) | Whole-batch build: total (p50 / p95 / p99) | Block-by-block teardown: total (p50 / p95 / p99) | Whole-batch teardown: total (p50 / p95 / p99) |
|---|---:|---|---|---|---|
| `sphere16` | 0.2939 | 16.52（0.0311 / 0.133 / 0.3244） | 5.079（1.1 / 1.963 / 1.963） | 7.614（0.0173 / 0.0602 / 0.117） | 1.677（0.3956 / 0.4663 / 0.4663） |
| `sphere32` | 7.089 | 27.15（0.0158 / 0.082 / 0.4114） | 16.40（3.791 / 4.521 / 4.521） | 10.48（0.0093 / 0.0371 / 0.0977） | 6.747（1.575 / 2.108 / 2.108） |
| `sphere64` | 16.89 | 34.37（0.0058 / 0.0209 / 0.082） | 91.37（21.06 / 26.63 / 26.63） | 14.68（0.0036 / 0.0103 / 0.0343） | 31.02（6.716 / 11.85 / 11.85） |
| `sphere128` | 145.6 | 151.4（0.0069 / 0.0232 / 0.0584） | 153.4（54.93 / 98.50 / 98.50） | 32.83（0.0017 / 0.0062 / 0.0179） | 19.24（6.895 / 12.34 / 12.34） |
| `sphere200` | 321.5 | 619.3（0.0124 / 0.0245 / 0.056） | 530.8（255.5 / 275.3 / 275.3） | 99.36（0.0024 / 0.0068 / 0.0147） | 38.31（18.43 / 19.89 / 19.89） |
| `torus_16_r2` | 0.1694 | 2.094（0.002 / 0.0454 / 0.0764） | 0.8062（0.1858 / 0.2388 / 0.2388） | 0.6628（0.0011 / 0.0044 / 0.014） | 1.471（0.2975 / 0.5565 / 0.5565） |
| `torus_32_r2` | 0.1926 | 1.314（0.002 / 0.0074 / 0.0503） | 0.9999（0.1882 / 0.4537 / 0.4537） | 1.346（0.0022 / 0.0101 / 0.0183） | 0.9015（0.0921 / 0.4852 / 0.4852） |
| `torus_32_r4` | 0.428 | 1.933（0.0024 / 0.0079 / 0.0574） | 2.156（0.451 / 0.8528 / 0.8528） | 1.236（0.0022 / 0.0107 / 0.0261） | 1.335（0.2307 / 0.6229 / 0.6229） |
| `torus_64_r2` | 0.4238 | 2.127（0.0023 / 0.0124 / 0.0627） | 1.728（0.3692 / 0.6143 / 0.6143） | 1.501（0.0033 / 0.0097 / 0.017） | 0.8505（0.1691 / 0.2762 / 0.2762） |
| `torus_64_r4` | 0.9809 | 2.787（0.0034 / 0.0091 / 0.065） | 3.687（0.7085 / 1.365 / 1.365） | 1.187（0.0015 / 0.0043 / 0.0141） | 1.292（0.2821 / 0.4 / 0.4） |
| `torus_64_r8` | 4.17 | 5.518（0.0024 / 0.0059 / 0.039） | 9.216（2.096 / 2.712 / 2.712） | 2.185（0.0013 / 0.0022 / 0.0124） | 2.397（0.5742 / 0.6388 / 0.6388） |
| `torus_128_r4` | 2.889 | 2.831（0.002 / 0.0064 / 0.0442） | 5.657（1.171 / 2.16 / 2.16） | 1.827（0.0012 / 0.0063 / 0.0164） | 1.433（0.3501 / 0.4017 / 0.4017） |
| `torus_128_r8` | 8.069 | 8.319（0.0023 / 0.007 / 0.0237） | 21.96（5.506 / 6.788 / 6.788） | 2.821（0.0012 / 0.0034 / 0.0097） | 3.482（0.8429 / 1.003 / 1.003） |
| `torus_128_r16` | 21.92 | 42.96（0.0036 / 0.012 / 0.044） | 48.62（11.99 / 12.66 / 12.66） | 8.477（0.0013 / 0.0038 / 0.0097） | 9.862（2.19 / 2.921 / 2.921） |
| `torus_200_r8` | 15.14 | 10.25（0.0027 / 0.0073 / 0.0319） | 20.10（4.576 / 6.267 / 6.267） | 4.111（0.0012 / 0.0034 / 0.0116） | 5.396（1.132 / 1.993 / 1.993） |
| `torus_200_r16` | 44.74 | 41.59（0.0031 / 0.0078 / 0.0258） | 36.82（18.03 / 18.79 / 18.79） | 11.11（0.0014 / 0.0034 / 0.0107） | 7.319（3.425 / 3.895 / 3.895） |
| `torus_200_r32` | 110.6 | 136.8（0.0045 / 0.0119 / 0.0267） | 164.0（73.91 / 90.05 / 90.05） | 29.97（0.0013 / 0.0038 / 0.0113） | 20.78（8.118 / 12.67 / 12.67） |
| `sqring_16_r2` | 0.0501 | 2.2（0.0022 / 0.0781 / 0.2056） | 0.3379（0.0827 / 0.094 / 0.094） | 0.345（0.0012 / 0.0062 / 0.0221） | 0.0774（0.0169 / 0.0246 / 0.0246） |
| `sqring_32_r2` | 0.1895 | 1.227（0.0027 / 0.0395 / 0.0881） | 0.4532（0.0812 / 0.21 / 0.21） | 0.472（0.0017 / 0.0095 / 0.0236） | 0.2993（0.0219 / 0.2166 / 0.2166） |
| `sqring_32_r4` | 0.457 | 2.313（0.0038 / 0.0181 / 0.0962） | 1.446（0.2381 / 0.7231 / 0.7231） | 1.547（0.003 / 0.0105 / 0.0416） | 0.4325（0.0884 / 0.1683 / 0.1683） |
| `sqring_64_r2` | 0.9902 | 4.036（0.009 / 0.1368 / 0.3343） | 0.9215（0.2103 / 0.2579 / 0.2579） | 1.251（0.0048 / 0.0376 / 0.0536） | 0.2709（0.039 / 0.1003 / 0.1003） |
| `sqring_64_r4` | 0.9299 | 3.701（0.0062 / 0.0262 / 0.0837） | 3.225（0.6961 / 1.364 / 1.364） | 2.036（0.0038 / 0.026 / 0.0545） | 0.538（0.0991 / 0.2215 / 0.2215） |
| `sqring_64_r8` | 3.374 | 5.945（0.0079 / 0.0179 / 0.0995） | 7.597（1.478 / 2.848 / 2.848） | 1.04（0.0015 / 0.007 / 0.0238） | 1.313（0.2798 / 0.4817 / 0.4817） |
| `sqring_128_r4` | 2.86 | 3.445（0.0035 / 0.0196 / 0.1289） | 4.322（0.7656 / 2.03 / 2.03） | 0.6404（0.0011 / 0.0059 / 0.0135） | 0.2994（0.0672 / 0.0885 / 0.0885） |
| `sqring_128_r8` | 12.91 | 4.484（0.004 / 0.0121 / 0.0872） | 13.47（2.734 / 4.8 / 4.8） | 0.9544（0.0011 / 0.0072 / 0.0172） | 0.9878（0.2239 / 0.3044 / 0.3044） |
| `sqring_128_r16` | 24.61 | 13.45（0.0043 / 0.0107 / 0.037） | 34.21（7.633 / 11.16 / 11.16） | 2.189（0.0011 / 0.0021 / 0.0073） | 3.386（0.7332 / 1.089 / 1.089） |
| `sqring_200_r8` | 17.55 | 4.581（0.0055 / 0.0161 / 0.0559） | 13.38（3.057 / 4.151 / 4.151） | 0.6832（0.0012 / 0.0033 / 0.0137） | 1.067（0.2668 / 0.2992 / 0.2992） |
| `sqring_200_r16` | 50.97 | 19.71（0.0054 / 0.016 / 0.0612） | 31.91（13.64 / 18.27 / 18.27） | 2.698（0.0013 / 0.0036 / 0.0092） | 2.795（0.9444 / 1.851 / 1.851） |
| `sqring_200_r32` | 149.3 | 86.92（0.0078 / 0.0161 / 0.0481） | 163.7（76.65 / 87.04 / 87.04） | 30.73（0.0019 / 0.0044 / 0.0114） | 8.457（4.055 / 4.402 / 4.402） |

**Grape shapes (2; carved into an all-BARRIER world; neck cross-section W=29; per-cell build/destroy of a single grape is in random order)**

| Shape | A0 / baseline groups | Baseline rebuild p50 | Neck block-by-block cut: total (p50 / p95 / p99) | Neck whole-batch cut: total (p50 / p95 / p99) | Neck whole-batch restore: total (p50 / p95 / p99) | Single-grape cell-by-cell carve-out: total (p50 / p95 / p99) | Single-grape cell-by-cell refill: total (p50 / p95 / p99) |
|---|---:|---:|---|---|---|---|---|
| `grape_medium` | 314,239 / 1 | 985.1 | 12.37（0.0163 / 0.1678 / 0.7785） | 5.786（0.9513 / 1.578 / 1.578） | 0.3765（0.0746 / 0.0845 / 0.0845） | 64.51（0.0073 / 0.0197 / 0.029） | 307.6（0.0094 / 0.223 / 0.3671） |
| `grape_large` | 440,178 / 6 | 6,822 | 4.089（0.0049 / 0.0641 / 0.2614） | 1.387（0.2704 / 0.3193 / 0.3193） | 0.2214（0.0432 / 0.0548 / 0.0548） | 14.48（0.0026 / 0.0071 / 0.0163） | 59.80（0.0036 / 0.0666 / 0.1257） |

**R512 torus (standalone-only, does not occupy Paper; 1024³, outer radius 512 including shell, centreline 495, cross-section 16, A=2,506,256; final standalone jar `C85D464C…`)**

| Phase/action | Engine ms | End-to-end ms | Notes |
|---|---:|---:|---|
| Baseline rebuild (open-world thin-shell main result; 273,688 barriers) | 1,165.5 | **1,216.0** | solid-rock comparison baseline 38,152.6 ms (≈31×, difference in barrier count/world representation) |
| Cut the cross-section at two places (z=511, 1,624 cells → 2 groups) | **269.2** | 281.5 | groups `[1,251,503, 1,253,128]`; solid-rock 221.4 |
| Restore the two cross-sections (merge) | **28.4** | 37.6 | back to 1 group of 2,506,255 |
| Single-cell A− / restore single cell | 8.12 / 0.21 | 20.95 / 0.56 | non-split |
| Full resync | 2,623 | 2,657.7 | includes world rescan + rebuild |

> For the full R512 phases, verification (60,148 checks/phase, 0 mismatches) and the solid-rock comparison see [`../../../starbeam-standalone/results/r512-extreme.md`](../../../starbeam-standalone/results/r512-extreme.md) and [`../../../starbeam-standalone/README.md`](../../../starbeam-standalone/README.md).

## 4. Synthetic / extreme shapes (5)

| Shape | Baseline rebuild p50 | Block-by-block build: total (p50 / p95 / p99) | Whole-batch build: total (p50 / p95 / p99) | Block-by-block teardown: total (p50 / p95 / p99) | Whole-batch teardown: total (p50 / p95 / p99) |
|---|---:|---|---|---|---|
| `pipegrid` | 22.32 | 39.82（0.0118 / 0.1767 / 0.3039） | 63.92（5.018 / 9.833 / 9.833） | 12.29（0.0088 / 0.0124 / 0.0372） | 30.72（2.082 / 3.67 / 3.67） |
| `pipegrid_z16` | 7.713 | 13.33（0.0035 / 0.0523 / 0.0944） | 36.31（3.013 / 6.094 / 6.094） | 3.353（0.0018 / 0.0044 / 0.01） | 10.01（0.6392 / 1.218 / 1.218） |
| `manifold` | 5.696 | 19.14（0.0025 / 0.0828 / 0.1965） | 67.59（6.191 / 8.186 / 8.186） | 2.316（0.0015 / 0.0027 / 0.0071） | 16.88（1.217 / 2.305 / 2.305） |
| `manifold_cut3` | 14.84 | 18.48（0.0107 / 2.043 / 3.938） | 16.77（1.197 / 2.18 / 2.18） | 0.8526（0.0093 / 0.0291 / 0.0321） | 0.2686（0.0167 / 0.0373 / 0.0373） |
| `thinwall` | 2.376 | 3.07（0.0037 / 0.0137 / 0.0243） | 7.267（0.4554 / 1.573 / 1.573） | 3.085（0.0032 / 0.0107 / 0.0561） | 7.2（0.3504 / 1.742 / 1.742） |

> For other actions on synthetic shapes (single-pipe cut / whole-face cut / restore / door / stress / long run) see [`SCENARIOS.md`](SCENARIOS.en.md) §2.3, §5 and [`ROUND2_BENCH.md`](ROUND2_BENCH.en.md) §5, §8. Stress: `pipegrid` whole-face cut ×100 p50 2.71 ms, `manifold_cut3` single-pipe cut ×40 p50 0.116 ms, 200³ door close ×10 p50 1.35 ms, long run 32³ 1,500 steps 7.28 ms / 64³ 600 steps 6.19 ms.

## 5. Mod comparison (minimal cap `max(default, N+4096)`; 17 shapes × 4 mods; **first full-room scan `main_total_ms`**, not Starbeam engine convention)

| Shape | Cap GC5 / Northstar / AdAstra / beyond | GC5 ms | Northstar ms / game ticks | AdAstra ms (no sealed boolean) | beyond-oxygen ms |
|---|---|---:|---|---:|---:|
| `box5` | 4221 / 4221 / 6000 / 4221 | 0.41 | 0.58 / 2 | 0.32 | 0.46 |
| `box8` | 4608 / 4608 / 6000 / 4608 | 0.83 | 0.99 / 5 | 1.24 | 1.10 |
| `box10` | 5096 / 5096 / 6000 / 5096 | 1.43 | 2.18 / 9 | 0.71 | 1.74 |
| `box12` | 5824 / 5824 / 6000 / 5824 | 1.08 | 1.42 / 15 | 0.81 | 0.75 |
| `box16` | 8192 / 8192 / 8192 / 8192 | 1.71 | 3.22 / 33 | 1.92 | 1.69 |
| `box18` | 9928 / 9928 / 9928 / 9928 | 1.57 | 2.60 / 47 | 1.89 | 1.52 |
| `box32` | 36864 / 36864 / 36864 / 36864 | 9.35 | 14.05 / 257 | 7.56 | 5.97 |
| `shell64` | 242424 / 242424 / 242424 / 242424 | 89.51 | 183.82 / 1863 | 158.13 | 65.80 |
| `shell128` | 2004472 / 2004472 / 2004472 / 2004472 | 3,867.56 | 1,210.08 / 15629 | 4,968.97 | 3,232.21 |
| `shell200` | 7766488 / 7766488 / 7766488 / 7766488 | 43,316.63 | 4,511.01 / 60645 | 22,177.46 | 39,027.16 |
| `hall_x` | 7183 / 7183 / 7183 / 7183 | 0.73 | 1.14 / 26 | 0.63 | 0.99 |
| `hall_y` | 7183 / 7183 / 7183 / 7183 | 0.78 | 1.23 / 26 | 0.70 | 1.15 |
| `hall_z` | 7183 / 7183 / 7183 / 7183 | 0.54 | 1.45 / 26 | 0.39 | 0.69 |
| `sphere9` | 7167 / 7167 / 7167 / 7167 | 0.71 | 1.22 / 25 | 0.64 | 0.71 |
| `utube` | 4771 / 4771 / 6000 / 4771 | 0.13 | 0.27 / 7 | 0.17 | 0.17 |
| `net4` | 6904 / 6904 / 6904 / 6904 | 0.64 | 0.98 / 23 | 0.61 | 0.69 |
| `dumbbell` | 5889 / 5889 / 6000 / 5889 | 0.26 | 0.39 / 8 | 0.21 | 0.23 |

> Mods are **first full-room scans** (including their own queue/preallocation) and are not the same routine as the "single wall build/teardown" in the table above; they serve only as an order-of-magnitude comparison. The edit scenarios the mod harness can express (top-face `toggle_1`, `batch_wall` K=64/256, `same_class`, `idle_1s`, `rate_sweep`, `dumbbell_plug`) and all skips/gaps are in [`../kernel-mincap-all/REPORT.md`](../kernel-mincap-all/REPORT.md); **the mod side has no harness scenario for interior single cells, whole walls or doorways (not measured)**. The `dumbbell` mod is a single-source scan, so its baseline reaches only the 892 cells on the source side (not the full 1,784).

## 6. Entry points and footnotes

- Full report: [`ROUND2_BENCH.md`](ROUND2_BENCH.en.md) (§9.5 is the full final A+ fixed build; §9.3/§9.4 are the initial 6B comparison) · scenario guide: [`SCENARIOS.md`](SCENARIOS.en.md) · advantage boundaries: [`DEGRADATION.md`](DEGRADATION.en.md) · algorithms: [`../../../docs/12-round2-algorithms.md`](../../../docs/12-round2-algorithms.en.md) · raw data: [`bench-round2/`](bench-round2/) (`round2_new_*`, `round2_shapes_new_*`, `round2_new_6b9f58f5_*` initial-build archive), `round2_*` (old 1.1-final baseline).
- **Footnotes (residuals and old→new comparison)**: for the item-by-item comparison of old 1.1-final vs the final engine see [`ROUND2_BENCH.md`](ROUND2_BENCH.en.md) §9.5, [`ROUND2_TABLES.md`](bench-round2/ROUND2_TABLES.md); most of the A+ regressions of the initial Path B build (`6B9F58F5`) (e.g. `shell200` block-by-block wall teardown 4,970 ms) were fixed by the A+ incremental block fix (`31E58568`) and are **not in the main tables** (initial-build comparison see ROUND2_BENCH §9.3, [`DEGRADATION.md`](DEGRADATION.en.md) §2.9). The slower items still remaining in the final build: `shell200` block-by-block wall teardown 527 ms (old 111 ms, about 4.7×), `shell128` single-cell A+1 total 0.43 ms (old 0.038 ms, about 11×; p50 0.156 vs 0.009 ms), `shadow_repair/shell128` 1.37 ms (old 0.29 ms, about 4.7×), `shell_perblock_build/shell128` 2,324 ms (old 1,478 ms, 1.57×); `shell200` whole-row batch build 7,692 ms, random batch build 18,707 ms, whole-face build p50 1,227 ms (high concurrent load on the same machine this round; repeated stress in the same round `stress_shell200_wall_build` p50 430 ms, n=6).
- standalone 17-shape `build_batch` (final build): `shell200` 13,483 ms, `shell128` 3,550 ms, `shell64` 1,268 ms; `toggle_baseline` p50 1.02–2.44 ms; bridge baseline p50 1.44 (small) / 1.24 ms (large), coalesced 201/601 events→2 batches 2.77/1.37 ms. See [`../../../starbeam-standalone/README.md`](../../../starbeam-standalone/README.md).
- Paper final-build high-load stress test ([`stress-live/REPORT.md`](stress-live/REPORT.md), finalised 20:08): the A-build long matrix completed 28 cases (17/17 bench-all, step 17, kbatch, heavy, 180 s flood, pauseflood, repair/clear; the shell64 62×62 long wall completed 3,844 blocks, and shell128 126×126 stopped voluntarily at 1,154/15,876 blocks and is recorded as incomplete); B build `F910CD9E…` was only about diagnostic differences, verifying auditdeep ack 4.5 ms, 280 status polls max 5.9 ms, 0 watchdogs. Key points: `shell200` baseline 24.4 s, flood 3,617 ops / 1,851,904 edits / drain 18.4 s / oracle OK / 0 watchdogs; `shell128` baseline 5.54 s, `shell64` 0.77 s; details in [`SCENARIOS.md`](SCENARIOS.en.md) §6.1.
