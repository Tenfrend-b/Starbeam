[简体中文](REPORT.zh-CN.md) | **English**

# Minimal-cap mod coverage — all 17 geometries and edit scenarios

**Starbeam 1.1 scenario comparison · mod (`gc5`, `northstar`, `adastra`, `beyondoxygen`) minimal-cap gaps**  
Run: 2026-12-21 18:09:22–18:47:18 (Asia/Shanghai), `benchmark-suite`, host shared with other agents. Total wall ≈ 38 min (baseline cold 4 min; edit small 0.5 min; shell64+128 6 min; baseline warm 5 min; small r5 0.5 min; shell200 northstar+adastra+gc5 15 min; shell200 beyond 5 min).  
Data: [`mincap_all.csv`](mincap_all.csv) (one row per engine × geometry × scenario), [`mincap_all_runs.csv`](mincap_all_runs.csv) (every formal run), [`tables/`](tables/), raw logs [`raw/`](raw/), [`summary/`](summary/), [`logs/`](logs/).  
This run did **not** touch Paper, any server, `results/kernel/`, `results/kernel-raised/`, `results/v1.1/`, or the Starbeam repo/docs. All new files live under `results/kernel-mincap-all/` (plus one additive harness helper, see §1).

**Coverage:** 446 engine × geometry × scenario/param combinations (68 baseline + 378 edit), 1138 formal runs (416 baseline + 722 edit), plus warmups (not written to summary/raw). Every run finished; **no timeouts and no OOM**; every non-`rate_sweep` run converged (`converged=1`) and ended sealed (AdAstra has no sealed boolean: `sealed=0` by design, `completed=1` = queue ran dry). `rate_sweep` deliberately ends in the leaky parity state (see §4).

## 1. Method and run configuration

### 1.1 Caps (`--caps minimal`)

`cap = max(default, N + 4096)`, `N = geometry.interiorCount` (includes dumbbell's 9 plug cells): GC5 default 1024, Northstar 4096, AdAstra 6000, beyond-oxygen 2048; Starbeam/naive untouched (not run here). Northstar keeps 128 dequeued cells/tick, max 4096 checks/tick, 20-tick cooldown (only `maximumSealed` rises). Caps per shape are in the baseline table (§2) and in the `cap` column of `mincap_all.csv`.

### 1.2 Harness, helper, classpath

- Runner classes + tick protocol/timing/CSV: unchanged `bench.Main` (`harness/out`, compiled 2026-12-21 12:25) and the four mod ports (`Gc5Runner`, `NorthstarRunner`, `AdAstraRunner`, `BeyondOxygenRunner`).
- **Only new harness file:** [`harness/src/main/java/bench/MinCapExtra.java`](../../harness/src/main/java/bench/MinCapExtra.java) (compiled into `harness/out/bench/MinCapExtra.class`). Why: the existing presets only instantiate `batch_wall` / `batch_same_class` / `rate_sweep` for the four core shapes and the shells, so the 11 newly covered shapes could only get `idle_1s`/`toggle_1` via `--preset full`. `MinCapExtra` builds the scenario menu from the same package-private `Scenario.idle()/toggle()/batchWall(64,256)/batchSameClass(64)/rateSweep(1,4)/dumbbellPlug()` builders and calls **`Main.runOne(...)` unchanged** (same raw/summary/validation writers, same timing). `Main.java`, `Scenario.java`, `Caps.java`, the runners and all old results are unmodified.
- **Jars:** at run time `starbeam/starbeam-core/target` and `starbeam/starbeam-engine/target` only contained `starbeam-core-1.1.jar` / `starbeam-engine-1.1.jar` (the 1.0 jars used on 2026-12-20 were no longer present). The classpath therefore used the 1.1 jars. These runs invoke **only** the mod ports (`--engine gc5|northstar|adastra|beyondoxygen`); the Starbeam engine and `validate()` are never called (validation CSV is header-only), so the mod-port code paths are identical to the 2026-12-20/21 runs. Do not use these runs for Starbeam numbers.
- **JVM:** one engine per JVM, `-Xmx4g -XX:+UseSerialGC`, `System.gc()` between runs (default `--gc-between-runs`), `--caps minimal`, `--settle-cap 300000` for all edit runs (needed because a Northstar settle can require two full progress rounds; default 110 would truncate it at shell64/128/200).

### 1.3 Warmups / repeats (and why the shell baselines have two passes)

| group | formal runs (W/R) | runs | note |
|---|---|---|---|
| baseline, 14 small/medium shapes | W=2, R=5 (median of 5) | 5 | `baseline_small_r5_<engine>`; first W=1,R=2 pass kept as `baseline_small_<engine>` |
| baseline, shell64/128/200 | W=1, R=1 (formal run after 1 warmup) | 1 | `baseline_shellwarm_<engine>`; first cold W=0,R=1 pass kept as `baseline_shell_<engine>` |
| edit, 14 small/medium shapes | W=1, R=2 (median of 2) | 2 | `edits_small_<engine>` |
| edit, shell64 | W=1, R=2 (median of 2) | 2 | `edits_shell64_<engine>` |
| edit, shell128 / shell200 | W=0, R=1 (cold single pass; JIT already warmed by earlier shapes in the same JVM) | 1 | `edits_shell128_*`, `edits_shell200_*` |

**Why two baseline passes for the shells:** on the first pass each engine's JVM ran `shell64 → shell128 → shell200` with W=0,R=1; the first scan in a fresh JVM pays C2 JIT + heap-growth costs (e.g. GC5 shell64 **545 ms cold** vs **89.5 ms** after one warmup, shell200 **74,315 ms cold-ish** vs **43,317 ms** warmed). The second `shellwarm` pass adds one warmup run per shape, giving the JIT-warm value reported in §2. For shell128/shell200 even the cold pass was partly warmed by the preceding shapes, which is why the same pass is ~1.5–2× above the warm numbers. For the 14 small shapes the first W=1,R=2 pass showed large run-to-run scatter at sub-5 ms scale; the W=2,R=5 pass is the one reported in §2 (W=1,R=2 values remain in `summary/baseline_small_*.csv`).

### 1.4 What the numbers mean for mod ports

- `main_total_ms` = sum of timed compute over the scenario's **main ticks** (the `main_total_ms` column of the harness). `settle_total_ms` = timed compute of the unedited settle ticks after main; `total_ms` = both. `setup_ms` (untimed baseline pass / phase alignment) and `init_ms` are separate columns — the mods' setup can be as expensive as a full scan and is **not** in `main_total_ms`/`total_ms`.
- The mods treat the area outside the room as infinite air. Under `minimal`, opening a top-skin hole lets a scan/bake run to `cap` (≈ N+4096, i.e. about one full-room pass); GC5 then reports `not sealed` (blocks=cap+1), AdAstra `completed=0` at that tick, beyond-oxygen a failed bake (`newBlocks=cap`), Northstar a leak round (early-out at `visited+queue >= cap`). After the edit is restored the next scheduled scan/bake/round is a normal **sealed** pass. So `main_total_ms` and `settle_total_ms` usually describe a **leak pass** and a **sealed pass**, not the marginal cost of one block. The per-phase breakdown in §4 shows which tick did what (raw CSVs have every tick).
- Periodic runners do not react to every tick: GC5 scans at global ticks `%20==0`, AdAstra `%100==0`; their main tick 0 is aligned to a scan tick by untimed setup. For large-shape `toggle_1` (20 main ticks) the main window therefore contains only **one** GC5/AdAstra scan (the remove/leak state at tick 0); the restore/sealed scan lands in settle. For `batch_wall` (6 ticks) the whole 3-cycle batch looks like one remove-state scan + one restore-state scan to them.
- beyond-oxygen bakes on the tick **after** every edit (and bakes every tick while toggling); Northstar is progressive (128 cells/tick, 20-tick cooldown) and its leak/sealed rounds take `≈ cap/128` ticks; `converged=1` for Northstar means a round that started strictly after the last edit completed with an empty queue — often two full rounds in settle.

## 2. Baseline — all 17 geometries × 4 mod ports (minimal cap)

`main_total_ms` (median), `--caps minimal`; 14 small/medium = W=2,R=5; shell64/128/200 = JIT-warm W=1,R=1. Northstar's `main_ticks` is its first-scan ticks (all other runners: 1 tick). Cells/sealed: `cells_end` is the runner's work-set at end (beyond excludes the vent cell; dumbbell is source-side only, see caveat).

| geometry | cap GC5 / Northstar / AdAstra / beyond | GC5 ms | Northstar ms / ticks | AdAstra ms | beyond ms | sealed G/N/Ad/B | completed G/N/Ad/B | runs G/N/Ad/B |
|---|---|---|---|---|---|---|---|---|
| `box5` | 4221 / 4221 / 6000 / 4221 | 0.41 | 0.58 / 2 | 0.32 | 0.46 | 1/1/0/1 | 1/1/1/1 | 5/5/5/5 |
| `box8` | 4608 / 4608 / 6000 / 4608 | 0.83 | 0.99 / 5 | 1.24 | 1.10 | 1/1/0/1 | 1/1/1/1 | 5/5/5/5 |
| `box10` | 5096 / 5096 / 6000 / 5096 | 1.43 | 2.18 / 9 | 0.71 | 1.74 | 1/1/0/1 | 1/1/1/1 | 5/5/5/5 |
| `box12` | 5824 / 5824 / 6000 / 5824 | 1.08 | 1.42 / 15 | 0.81 | 0.75 | 1/1/0/1 | 1/1/1/1 | 5/5/5/5 |
| `box16` | 8192 / 8192 / 8192 / 8192 | 1.71 | 3.22 / 33 | 1.92 | 1.69 | 1/1/0/1 | 1/1/1/1 | 5/5/5/5 |
| `box18` | 9928 / 9928 / 9928 / 9928 | 1.57 | 2.60 / 47 | 1.89 | 1.52 | 1/1/0/1 | 1/1/1/1 | 5/5/5/5 |
| `box32` | 36864 / 36864 / 36864 / 36864 | 9.35 | 14.05 / 257 | 7.56 | 5.97 | 1/1/0/1 | 1/1/1/1 | 5/5/5/5 |
| `shell64` | 242424 / 242424 / 242424 / 242424 | 89.51 | 183.82 / 1863 | 158.13 | 65.80 | 1/1/0/1 | 1/1/1/1 | 1/1/1/1 |
| `shell128` | 2004472 / 2004472 / 2004472 / 2004472 | 3,867.56 | 1,210.08 / 15629 | 4,968.97 | 3,232.21 | 1/1/0/1 | 1/1/1/1 | 1/1/1/1 |
| `shell200` | 7766488 / 7766488 / 7766488 / 7766488 | 43,316.63 | 4,511.01 / 60645 | 22,177.46 | 39,027.16 | 1/1/0/1 | 1/1/1/1 | 1/1/1/1 |
| `hall_x` | 7183 / 7183 / 7183 / 7183 | 0.73 | 1.14 / 26 | 0.63 | 0.99 | 1/1/0/1 | 1/1/1/1 | 5/5/5/5 |
| `hall_y` | 7183 / 7183 / 7183 / 7183 | 0.78 | 1.23 / 26 | 0.70 | 1.15 | 1/1/0/1 | 1/1/1/1 | 5/5/5/5 |
| `hall_z` | 7183 / 7183 / 7183 / 7183 | 0.54 | 1.45 / 26 | 0.39 | 0.69 | 1/1/0/1 | 1/1/1/1 | 5/5/5/5 |
| `sphere9` | 7167 / 7167 / 7167 / 7167 | 0.71 | 1.22 / 25 | 0.64 | 0.71 | 1/1/0/1 | 1/1/1/1 | 5/5/5/5 |
| `utube` | 4771 / 4771 / 6000 / 4771 | 0.13 | 0.27 / 7 | 0.17 | 0.17 | 1/1/0/1 | 1/1/1/1 | 5/5/5/5 |
| `net4` | 6904 / 6904 / 6904 / 6904 | 0.64 | 0.98 / 23 | 0.61 | 0.69 | 1/1/0/1 | 1/1/1/1 | 5/5/5/5 |
| `dumbbell` | 5889 / 5889 / 6000 / 5889 | 0.26 | 0.39 / 8 | 0.21 | 0.23 | 1/1/0/1 | 1/1/1/1 | 5/5/5/5 |

**Baseline notes**

- All GC5/Northstar/beyond-oxygen baselines end `sealed=1, completed=1`; AdAstra always reports `sealed=0` (it has no sealed verdict) but `completed=1` in all 17 shapes = its queue exhausted naturally below the cap. Every baseline completed inside the minimal cap — no truncation.
- **Northstar `box16`**: cap 8192 → **33 ticks, sealed=1** (the default-cap early-out failure at 4096 disappears). `box18` 47 ticks, `box32` 257 ticks, `shell64` 1,863, `shell128` 15,629, `shell200` 60,645.
- **`dumbbell` caveat (must be quoted with the row):** all four mods are single-source floods and at baseline they only reach the **source-side 892-cardinality component** — GC5 `blocks=892`, Northstar `visited=892`, AdAstra `filled=892`, beyond `newBlocks=891` (beyond excludes the vent). The geometry has 1,784 passable interior cells in **two** disconnected groups (892+892); the second room is never scanned at baseline. The cap is not the reason (5,889 / 6,000 is plenty); it is single-sealer/source semantics. Not comparable to a full-room 1,784-cell scan; see `dumbbell_plug` (§4.6) for the merge/split behaviour.
- `shell200` absolute seconds are shared-host sensitive (other agents' JVMs were running). Repeat-to-repeat drift was up to ~2× on cold passes; see §2.1 for the overlap comparison with the 2026-12-20 `mincap` six.

### 2.1 Overlap with the existing six shapes (`results/kernel-raised/mincap/mincap_table.csv`)

Fresh (warm) vs existing mincap table. Ratios >1 mean this round was slower; the six existing values are the ones already quoted in `SCENARIOS.md` §3.2 and are **not** overwritten.

| engine | geometry | existing ms | fresh warm ms | fresh / existing |
|---|---|---|---|---|
| GC5 | `box10` | 0.64 | 1.43 | 2.24× |
| Northstar | `box10` | 0.86 | 2.18 | 2.54× |
| AdAstra | `box10` | 1.24 | 0.71 | 0.57× |
| beyond-oxygen | `box10` | 0.86 | 1.74 | 2.03× |
| GC5 | `net4` | 2.06 | 0.64 | 0.31× |
| Northstar | `net4` | 1.29 | 0.98 | 0.76× |
| AdAstra | `net4` | 1.21 | 0.61 | 0.50× |
| beyond-oxygen | `net4` | 1.22 | 0.69 | 0.57× |
| GC5 | `box16` | 1.83 | 1.71 | 0.93× |
| Northstar | `box16` | 2.97 | 3.22 | 1.09× |
| AdAstra | `box16` | 1.18 | 1.92 | 1.63× |
| beyond-oxygen | `box16` | 1.47 | 1.69 | 1.15× |
| GC5 | `shell64` | 105.00 | 89.51 | 0.85× |
| Northstar | `shell64` | 89.24 | 183.82 | 2.06× |
| AdAstra | `shell64` | 96.16 | 158.13 | 1.64× |
| beyond-oxygen | `shell64` | 87.90 | 65.80 | 0.75× |
| GC5 | `shell128` | 4,015.70 | 3,867.56 | 0.96× |
| Northstar | `shell128` | 741.56 | 1,210.08 | 1.63× |
| AdAstra | `shell128` | 2,451.59 | 4,968.97 | 2.03× |
| beyond-oxygen | `shell128` | 3,293.52 | 3,232.21 | 0.98× |
| GC5 | `shell200` | 35,623.94 | 43,316.63 | 1.22× |
| Northstar | `shell200` | 3,458.91 | 4,511.01 | 1.30× |
| AdAstra | `shell200` | 20,829.28 | 22,177.46 | 1.06× |
| beyond-oxygen | `shell200` | 29,371.35 | 39,027.16 | 1.33× |

Reading — the six shell rows: GC5 0.85–1.22×, beyond-oxygen 0.75–1.33×, AdAstra shell128/200 0.96–1.06× (≈ existing); Northstar 1.30–2.06× and AdAstra shell64 1.64× higher. The sub-5 ms small shapes scatter 0.31–2.54× above/below existing in both directions (co-tenant CPU + JIT; GC5 box10 2.2×, net4 0.31×). **Do not compare small-shape ms across rounds or infer a trend from <5 ms differences.** For the 11 new shapes the §2 table is internally consistent (same round, same W/R, same host state); order-of-magnitude and cap/scale conclusions are safe.

## 3. Edit scenarios — available harness workloads at minimal cap

### 3.1 Mapping to `SCENARIOS.md` §3.3 actions (what these workloads are / are not)

| SCENARIOS.md action | harness scenario used here | what it actually edits | caveat for the doc |
|---|---|---|---|
| 敲 1 格外墙 / 补回 1 格外墙 | `toggle_1` | top-face skin cell nearest to source in xz (`topCenter`): removed on even ticks, restored on odd ticks; 100 ticks for the 14 small/medium shapes, 20 ticks for shells | orientation is the **top face**, not the x-min face centre used for Starbeam 1.1 in §2.1. One action = remove+restore pair spanning the tick cadence; mods' leak pass is in `main_total_ms`, sealed pass in `settle_total_ms` (periodic runners) or spread over ticks (beyond/Northstar). |
| 一次敲 16×16 外壳 / 补回 | `batch_wall K=64` / `K=256` | K nearest topSkin cells (sorted by xz distance to source, then x,z,y): removed batch on tick 0, restored tick 1, 3 cycles = 6 ticks; `K_eff=min(K, topSkinCount)` | **not a contiguous 16×16 patch**; only the 256-nearest top-skin cells (K=256) / 64-nearest. K is truncated on box5/box8 (25, 64), box10 (100), hall_y (49), utube (153), sphere9 (253), dumbbell (275). See `k_eff` column. |
| 室内放/拿 1 格方块 | — (no harness scenario) | not measured for mods | harness has no interior-block edit workload; only top-skin edits and dumbbell plugs |
| 砌一整面隔墙 / 开 1×1 门洞 / 堵门洞 / 拆整墙 | — (no harness scenario) | not measured for mods | harness has no wall/door workloads; cannot fill these rows |
| 拔掉 / 插回 9 格插板 | `dumbbell_plug` (dumbbell only) | all 9 plug cells removed on even ticks, restored on odd ticks; 40 ticks = 20 cycles | no leak; shows source-side reach 892 ↔ 1,793 for the mods (see §4.6) |
| (not in §3.3) same-class bulk re-type | `batch_same_class K=64` | one tick, 32 PASSABLE→PASSABLE + 32 BARRIER→BARRIER (same class), bitmap unchanged | GC5/AdAstra: no special reaction (next scheduled scan only); beyond: dirty → next-tick bake; Northstar: new round. Only Starbeam skips the engine. |
| (not in §3.3) idle periodic cost | `idle_1s` | 20 ticks with no edits | GC5: one scan; AdAstra: one scan; Northstar: one round (+ settle); beyond: **0** timed compute (edit-driven) |
| (not in §3.3) rate sweep | `rate_sweep r=1,4` | r nearest topSkin cells toggled every tick for 20 ticks; final state depends on parity | run for all 4 mods on shell64 and for box10/box16/net4/dumbbell; **end state is leaky by construction** (`sealed=0`), not a failure |

### 3.2 Coverage matrix (what was run)

| scenario | param | 14 small/medium shapes (out of 14×4) | 3 shell shapes (out of 3×4) |
|---|---|---|---|
| `idle_1s` |  | 56/56 combos (14 shapes, 4 engines) | 10/12 combos (3 shapes, 4 engines) |
| `toggle_1` |  | 56/56 combos (14 shapes, 4 engines) | 11/12 combos (3 shapes, 4 engines) |
| `batch_wall` | K=64 | 56/56 combos (14 shapes, 4 engines) | 11/12 combos (3 shapes, 4 engines) |
| `batch_wall` | K=256 | 56/56 combos (14 shapes, 4 engines) | 12/12 combos (3 shapes, 4 engines) |
| `batch_same_class` | K=64 | 56/56 combos (14 shapes, 4 engines) | 10/12 combos (3 shapes, 4 engines) |
| `rate_sweep` | r=1 | 16/56 combos (4 shapes, 4 engines) | 4/12 combos (1 shapes, 4 engines) |
| `rate_sweep` | r=4 | 16/56 combos (4 shapes, 4 engines) | 4/12 combos (1 shapes, 4 engines) |
| `dumbbell_plug` | 20cycles | 4/56 combos (1 shapes, 4 engines) | 0/12 combos (0 shapes, 0 engines) |

All 4 mod engines were run for every small/medium combination listed. `rate_sweep` small = only box10, box16, net4, dumbbell (4 core shapes); `dumbbell_plug` = dumbbell only. Shell200 is partial by design: Northstar & AdAstra have idle_1s/toggle_1/batch_wall/batch_same_class; GC5 has toggle_1 + batch_wall K=64/K=256; beyond-oxygen has batch_wall K=256 only. Missing shell combos are itemised in §5.1.

## 4. Edit results

### 4.1 Small/medium shapes (14) — `main_total_ms` (ms), minimal cap

Medians (W=1,R=2). `edits` = total edit events in the main window; `k_eff` = effective K for batch scenarios. `total_ms` (main+settle) is in §4.3; flags in §4.4; per-phase breakdown in §4.5.

| geometry | scenario | param | edits | k_eff | GC5 | Northstar | AdAstra | beyond-oxygen |
|---|---|---|---|---|---|---|---|---|
| `box5` | idle_1s |  | 0 |  | 0.11 | 0.17 | 0.17 | 0.00 |
| `box5` | toggle_1 |  | 100 |  | 3.87 | 2.99 | 1.95 | 16.42 |
| `box5` | batch_wall | K=64 | 150 | 25/25 | 1.28 | 0.07 | 1.19 | 0.62 |
| `box5` | batch_wall | K=256 | 150 | 25/25 | 0.90 | 0.05 | 1.10 | 0.70 |
| `box5` | batch_same_class | K=64 | 64 | 64 | 0.04 | 0.00 | 0.04 | 0.00 |
| `box8` | idle_1s |  | 0 |  | 0.27 | 0.22 | 0.10 | 0.00 |
| `box8` | toggle_1 |  | 100 |  | 2.37 | 0.62 | 0.96 | 13.51 |
| `box8` | batch_wall | K=64 | 384 | 64/64 | 0.64 | 0.13 | 1.02 | 0.78 |
| `box8` | batch_wall | K=256 | 384 | 64/64 | 0.30 | 0.08 | 0.88 | 1.01 |
| `box8` | batch_same_class | K=64 | 64 | 64 | 0.07 | 0.00 | 0.10 | 0.00 |
| `box10` | idle_1s |  | 0 |  | 0.14 | 0.24 | 0.10 | 0.00 |
| `box10` | toggle_1 |  | 100 |  | 1.99 | 0.99 | 0.81 | 18.68 |
| `box10` | batch_wall | K=64 | 384 | 64/100 | 0.37 | 0.07 | 0.91 | 0.99 |
| `box10` | batch_wall | K=256 | 600 | 100/100 | 0.51 | 0.05 | 0.77 | 0.92 |
| `box10` | batch_same_class | K=64 | 64 | 64 | 0.10 | 0.00 | 0.14 | 0.00 |
| `box10` | rate_sweep | r=1 | 20 |  | 4.38 | 3.23 | 3.03 | 22.89 |
| `box10` | rate_sweep | r=4 | 80 |  | 2.79 | 1.26 | 2.56 | 14.09 |
| `box12` | idle_1s |  | 0 |  | 0.17 | 0.28 | 0.23 | 0.00 |
| `box12` | toggle_1 |  | 100 |  | 4.23 | 0.68 | 0.66 | 21.97 |
| `box12` | batch_wall | K=64 | 384 | 64/144 | 0.96 | 0.05 | 0.65 | 1.13 |
| `box12` | batch_wall | K=256 | 864 | 144/144 | 0.54 | 0.04 | 0.59 | 1.15 |
| `box12` | batch_same_class | K=64 | 64 | 64 | 0.40 | 0.00 | 0.15 | 0.00 |
| `box16` | idle_1s |  | 0 |  | 0.28 | 0.27 | 0.36 | 0.00 |
| `box16` | toggle_1 |  | 100 |  | 5.58 | 1.40 | 0.82 | 33.98 |
| `box16` | batch_wall | K=64 | 384 | 64/256 | 1.68 | 0.04 | 0.72 | 1.86 |
| `box16` | batch_wall | K=256 | 1536 | 256/256 | 0.50 | 0.05 | 0.73 | 1.62 |
| `box16` | batch_same_class | K=64 | 64 | 64 | 0.25 | 0.00 | 0.36 | 0.00 |
| `box16` | rate_sweep | r=1 | 20 |  | 2.47 | 1.33 | 1.64 | 29.34 |
| `box16` | rate_sweep | r=4 | 80 |  | 3.08 | 1.48 | 2.46 | 16.59 |
| `box18` | idle_1s |  | 0 |  | 0.35 | 0.20 | 0.67 | 0.00 |
| `box18` | toggle_1 |  | 100 |  | 3.64 | 1.50 | 0.92 | 42.89 |
| `box18` | batch_wall | K=64 | 384 | 64/324 | 0.55 | 0.13 | 1.04 | 2.28 |
| `box18` | batch_wall | K=256 | 1536 | 256/324 | 0.53 | 0.04 | 1.15 | 2.12 |
| `box18` | batch_same_class | K=64 | 64 | 64 | 0.46 | 0.00 | 0.52 | 0.00 |
| `box32` | idle_1s |  | 0 |  | 3.35 | 0.17 | 3.79 | 0.00 |
| `box32` | toggle_1 |  | 20 |  | 2.71 | 0.29 | 4.18 | 43.87 |
| `box32` | batch_wall | K=64 | 384 | 64/1024 | 2.33 | 0.06 | 4.27 | 9.11 |
| `box32` | batch_wall | K=256 | 1536 | 256/1024 | 2.64 | 0.05 | 4.37 | 8.71 |
| `box32` | batch_same_class | K=64 | 64 | 64 | 2.51 | 0.00 | 3.64 | 0.00 |
| `hall_x` | idle_1s |  | 0 |  | 0.21 | 0.15 | 0.22 | 0.00 |
| `hall_x` | toggle_1 |  | 100 |  | 2.34 | 1.00 | 0.69 | 29.72 |
| `hall_x` | batch_wall | K=64 | 384 | 64/441 | 0.59 | 0.04 | 0.59 | 1.43 |
| `hall_x` | batch_wall | K=256 | 1536 | 256/441 | 0.40 | 0.04 | 0.59 | 1.63 |
| `hall_x` | batch_same_class | K=64 | 64 | 64 | 0.21 | 0.00 | 0.34 | 0.00 |
| `hall_y` | idle_1s |  | 0 |  | 0.32 | 0.19 | 0.22 | 0.00 |
| `hall_y` | toggle_1 |  | 100 |  | 2.80 | 0.88 | 0.63 | 38.22 |
| `hall_y` | batch_wall | K=64 | 294 | 49/49 | 0.60 | 0.03 | 0.60 | 1.86 |
| `hall_y` | batch_wall | K=256 | 294 | 49/49 | 0.49 | 0.06 | 0.85 | 1.89 |
| `hall_y` | batch_same_class | K=64 | 64 | 64 | 0.84 | 0.00 | 0.42 | 0.00 |
| `hall_z` | idle_1s |  | 0 |  | 0.26 | 0.21 | 0.22 | 0.00 |
| `hall_z` | toggle_1 |  | 100 |  | 2.19 | 1.19 | 0.63 | 37.24 |
| `hall_z` | batch_wall | K=64 | 384 | 64/441 | 0.45 | 0.04 | 0.56 | 1.53 |
| `hall_z` | batch_wall | K=256 | 1536 | 256/441 | 0.42 | 0.05 | 0.59 | 1.44 |
| `hall_z` | batch_same_class | K=64 | 64 | 64 | 0.17 | 0.00 | 0.22 | 0.00 |
| `sphere9` | idle_1s |  | 0 |  | 0.25 | 0.25 | 0.21 | 0.00 |
| `sphere9` | toggle_1 |  | 100 |  | 2.22 | 0.90 | 0.64 | 31.80 |
| `sphere9` | batch_wall | K=64 | 384 | 64/253 | 0.48 | 0.04 | 0.59 | 1.59 |
| `sphere9` | batch_wall | K=256 | 1518 | 253/253 | 0.46 | 0.04 | 0.55 | 2.03 |
| `sphere9` | batch_same_class | K=64 | 64 | 64 | 0.19 | 0.00 | 0.23 | 0.00 |
| `utube` | idle_1s |  | 0 |  | 0.05 | 0.09 | 0.08 | 0.00 |
| `utube` | toggle_1 |  | 100 |  | 1.47 | 0.69 | 0.59 | 15.21 |
| `utube` | batch_wall | K=64 | 384 | 64/153 | 0.38 | 0.10 | 0.59 | 0.91 |
| `utube` | batch_wall | K=256 | 918 | 153/153 | 0.38 | 0.09 | 0.68 | 0.92 |
| `utube` | batch_same_class | K=64 | 64 | 64 | 0.07 | 0.00 | 0.07 | 0.00 |
| `net4` | idle_1s |  | 0 |  | 0.38 | 0.27 | 0.21 | 0.00 |
| `net4` | toggle_1 |  | 100 |  | 2.33 | 0.88 | 0.67 | 31.22 |
| `net4` | batch_wall | K=64 | 384 | 64/504 | 0.57 | 0.06 | 0.51 | 2.39 |
| `net4` | batch_wall | K=256 | 1536 | 256/504 | 0.62 | 0.05 | 0.55 | 1.80 |
| `net4` | batch_same_class | K=64 | 64 | 64 | 0.28 | 0.00 | 0.21 | 0.00 |
| `net4` | rate_sweep | r=1 | 20 |  | 3.04 | 1.17 | 1.33 | 23.11 |
| `net4` | rate_sweep | r=4 | 80 |  | 1.85 | 0.92 | 1.59 | 20.50 |
| `dumbbell` | idle_1s |  | 0 |  | 0.07 | 0.09 | 0.08 | 0.00 |
| `dumbbell` | toggle_1 |  | 100 |  | 1.64 | 0.92 | 0.57 | 18.71 |
| `dumbbell` | batch_wall | K=64 | 384 | 64/275 | 0.36 | 0.05 | 0.62 | 0.99 |
| `dumbbell` | batch_wall | K=256 | 1536 | 256/275 | 0.36 | 0.05 | 0.54 | 0.98 |
| `dumbbell` | batch_same_class | K=64 | 64 | 64 | 0.11 | 0.00 | 0.07 | 0.00 |
| `dumbbell` | rate_sweep | r=1 | 20 |  | 1.48 | 0.90 | 1.51 | 10.44 |
| `dumbbell` | rate_sweep | r=4 | 80 |  | 1.80 | 0.91 | 1.44 | 10.54 |
| `dumbbell` | dumbbell_plug | 20cycles | 360 |  | 0.23 | 0.30 | 0.12 | 3.61 |

### 4.2 Shell shapes (shell64, shell128, shell200) — `main_total_ms` (ms)

| geometry | scenario | param | edits | k_eff | GC5 | Northstar | AdAstra | beyond-oxygen |
|---|---|---|---|---|---|---|---|---|
| `shell64` | idle_1s |  | 0 |  | 80.47 | 0.68 | 69.38 | 0.00 |
| `shell64` | toggle_1 |  | 20 |  | 91.27 | 0.38 | 66.80 | 1,867.80 |
| `shell64` | batch_wall | K=64 | 384 | 64/3844 | 88.81 | 0.11 | 75.80 | 373.53 |
| `shell64` | batch_wall | K=256 | 1536 | 256/3844 | 109.85 | 0.18 | 72.34 | 371.30 |
| `shell64` | batch_same_class | K=64 | 64 | 64 | 78.65 | 0.02 | 73.95 | 0.00 |
| `shell64` | rate_sweep | r=1 | 20 |  | 95.13 | 0.39 | 88.44 | 1,699.57 |
| `shell64` | rate_sweep | r=4 | 80 |  | 94.30 | 0.35 | 69.85 | 2,108.90 |
| `shell128` | idle_1s |  | 0 |  | 3,993.26 | 2.88 | 2,603.13 | 0.00 |
| `shell128` | toggle_1 |  | 20 |  | 4,204.95 | 0.84 | 3,176.63 | 71,346.53 |
| `shell128` | batch_wall | K=64 | 384 | 64/15876 | 4,852.79 | 0.30 | 2,362.70 | 17,805.14 |
| `shell128` | batch_wall | K=256 | 1536 | 256/15876 | 4,027.84 | 0.22 | 2,915.68 | 21,437.84 |
| `shell128` | batch_same_class | K=64 | 64 | 64 | 4,247.62 | 0.03 | 3,181.55 | 0.00 |
| `shell200` | idle_1s |  | 0 |  |  | 4.60 | 32,247.06 |  |
| `shell200` | toggle_1 |  | 20 |  | 50,149.94 | 0.91 | 25,157.17 |  |
| `shell200` | batch_wall | K=64 | 384 | 64/39204 | 57,192.82 | 0.38 | 22,588.66 |  |
| `shell200` | batch_wall | K=256 | 1536 | 256/39204 | 60,815.21 | 0.51 | 28,769.53 | 186,857.28 |
| `shell200` | batch_same_class | K=64 | 64 | 64 |  | 0.03 | 24,956.46 |  |

### 4.3 `total_ms` = main + settle (ms), all geometries

For periodic runners the restore/sealed pass happens in settle, so `main_total_ms` alone understates the full remove→restore cycle. Northstar's main is usually <1 ms; its cost is almost entirely in settle. beyond's main already contains many bakes; settle adds one more. AdAstra settle also contains the idle ticks up to its next `%100` scan (settle ticks are not all active — see §4.5).

#### Small/medium

| geometry | scenario | param | edits | k_eff | GC5 | Northstar | AdAstra | beyond-oxygen |
|---|---|---|---|---|---|---|---|---|
| `box5` | idle_1s |  | 0 |  | 0.11 | 0.17 | 0.17 | 0.00 |
| `box5` | toggle_1 |  | 100 |  | 3.92 | 3.13 | 2.09 | 16.43 |
| `box5` | batch_wall | K=64 | 150 | 25/25 | 1.33 | 0.14 | 1.24 | 0.64 |
| `box5` | batch_wall | K=256 | 150 | 25/25 | 0.93 | 0.13 | 1.14 | 0.72 |
| `box5` | batch_same_class | K=64 | 64 | 64 | 0.04 | 0.17 | 0.04 | 0.02 |
| `box8` | idle_1s |  | 0 |  | 0.27 | 0.22 | 0.10 | 0.00 |
| `box8` | toggle_1 |  | 100 |  | 2.42 | 0.83 | 1.08 | 13.55 |
| `box8` | batch_wall | K=64 | 384 | 64/64 | 0.72 | 0.91 | 1.15 | 0.83 |
| `box8` | batch_wall | K=256 | 384 | 64/64 | 0.36 | 0.81 | 0.97 | 1.08 |
| `box8` | batch_same_class | K=64 | 64 | 64 | 0.07 | 0.28 | 0.10 | 0.05 |
| `box10` | idle_1s |  | 0 |  | 0.14 | 0.24 | 0.10 | 0.00 |
| `box10` | toggle_1 |  | 100 |  | 2.10 | 1.10 | 0.95 | 18.76 |
| `box10` | batch_wall | K=64 | 384 | 64/100 | 0.48 | 0.79 | 1.04 | 1.08 |
| `box10` | batch_wall | K=256 | 600 | 100/100 | 0.64 | 0.63 | 0.90 | 1.01 |
| `box10` | batch_same_class | K=64 | 64 | 64 | 0.10 | 0.25 | 0.14 | 0.08 |
| `box10` | rate_sweep | r=1 | 20 |  | 7.32 | 8.62 | 6.01 | 24.15 |
| `box10` | rate_sweep | r=4 | 80 |  | 5.57 | 4.20 | 4.74 | 14.79 |
| `box12` | idle_1s |  | 0 |  | 0.17 | 0.28 | 0.23 | 0.00 |
| `box12` | toggle_1 |  | 100 |  | 4.48 | 0.98 | 0.82 | 22.10 |
| `box12` | batch_wall | K=64 | 384 | 64/144 | 1.39 | 0.74 | 0.83 | 1.27 |
| `box12` | batch_wall | K=256 | 864 | 144/144 | 0.87 | 0.80 | 0.74 | 1.29 |
| `box12` | batch_same_class | K=64 | 64 | 64 | 0.40 | 0.70 | 0.15 | 0.14 |
| `box16` | idle_1s |  | 0 |  | 0.28 | 0.69 | 0.36 | 0.00 |
| `box16` | toggle_1 |  | 100 |  | 6.03 | 2.07 | 1.29 | 34.33 |
| `box16` | batch_wall | K=64 | 384 | 64/256 | 2.27 | 1.15 | 1.05 | 2.09 |
| `box16` | batch_wall | K=256 | 1536 | 256/256 | 0.76 | 1.21 | 1.07 | 1.83 |
| `box16` | batch_same_class | K=64 | 64 | 64 | 0.25 | 0.95 | 0.36 | 0.22 |
| `box16` | rate_sweep | r=1 | 20 |  | 4.62 | 9.43 | 3.85 | 30.70 |
| `box16` | rate_sweep | r=4 | 80 |  | 7.61 | 8.64 | 4.31 | 17.55 |
| `box18` | idle_1s |  | 0 |  | 0.35 | 1.54 | 0.67 | 0.00 |
| `box18` | toggle_1 |  | 100 |  | 3.99 | 2.97 | 1.71 | 43.20 |
| `box18` | batch_wall | K=64 | 384 | 64/324 | 0.94 | 3.06 | 1.69 | 2.58 |
| `box18` | batch_wall | K=256 | 1536 | 256/324 | 0.85 | 1.72 | 1.70 | 2.72 |
| `box18` | batch_same_class | K=64 | 64 | 64 | 0.46 | 1.83 | 0.52 | 0.30 |
| `box32` | idle_1s |  | 0 |  | 3.35 | 3.86 | 3.79 | 0.00 |
| `box32` | toggle_1 |  | 20 |  | 4.85 | 10.64 | 8.00 | 45.81 |
| `box32` | batch_wall | K=64 | 384 | 64/1024 | 4.52 | 9.11 | 8.00 | 10.72 |
| `box32` | batch_wall | K=256 | 1536 | 256/1024 | 5.04 | 8.18 | 9.18 | 10.44 |
| `box32` | batch_same_class | K=64 | 64 | 64 | 2.51 | 8.33 | 3.64 | 1.61 |
| `hall_x` | idle_1s |  | 0 |  | 0.21 | 0.30 | 0.22 | 0.00 |
| `hall_x` | toggle_1 |  | 100 |  | 2.55 | 1.20 | 0.91 | 29.93 |
| `hall_x` | batch_wall | K=64 | 384 | 64/441 | 0.85 | 1.01 | 0.82 | 1.61 |
| `hall_x` | batch_wall | K=256 | 1536 | 256/441 | 0.62 | 1.02 | 0.87 | 1.83 |
| `hall_x` | batch_same_class | K=64 | 64 | 64 | 0.21 | 0.63 | 0.34 | 0.20 |
| `hall_y` | idle_1s |  | 0 |  | 0.32 | 0.41 | 0.22 | 0.00 |
| `hall_y` | toggle_1 |  | 100 |  | 3.07 | 1.10 | 1.05 | 38.48 |
| `hall_y` | batch_wall | K=64 | 294 | 49/49 | 0.87 | 0.52 | 0.84 | 2.12 |
| `hall_y` | batch_wall | K=256 | 294 | 49/49 | 0.76 | 0.65 | 1.11 | 2.17 |
| `hall_y` | batch_same_class | K=64 | 64 | 64 | 0.84 | 0.56 | 0.42 | 0.32 |
| `hall_z` | idle_1s |  | 0 |  | 0.26 | 0.42 | 0.22 | 0.00 |
| `hall_z` | toggle_1 |  | 100 |  | 2.38 | 1.43 | 0.86 | 37.68 |
| `hall_z` | batch_wall | K=64 | 384 | 64/441 | 0.65 | 0.82 | 0.82 | 1.73 |
| `hall_z` | batch_wall | K=256 | 1536 | 256/441 | 0.61 | 1.11 | 0.85 | 1.64 |
| `hall_z` | batch_same_class | K=64 | 64 | 64 | 0.17 | 0.54 | 0.22 | 0.24 |
| `sphere9` | idle_1s |  | 0 |  | 0.25 | 0.43 | 0.21 | 0.00 |
| `sphere9` | toggle_1 |  | 100 |  | 2.43 | 1.58 | 0.90 | 32.04 |
| `sphere9` | batch_wall | K=64 | 384 | 64/253 | 0.68 | 0.77 | 0.87 | 1.78 |
| `sphere9` | batch_wall | K=256 | 1518 | 253/253 | 0.64 | 0.77 | 0.76 | 2.23 |
| `sphere9` | batch_same_class | K=64 | 64 | 64 | 0.19 | 0.81 | 0.23 | 0.24 |
| `utube` | idle_1s |  | 0 |  | 0.05 | 0.09 | 0.08 | 0.00 |
| `utube` | toggle_1 |  | 100 |  | 1.53 | 0.89 | 0.65 | 15.26 |
| `utube` | batch_wall | K=64 | 384 | 64/153 | 0.43 | 0.54 | 0.65 | 0.95 |
| `utube` | batch_wall | K=256 | 918 | 153/153 | 0.43 | 0.48 | 0.74 | 0.96 |
| `utube` | batch_same_class | K=64 | 64 | 64 | 0.07 | 0.16 | 0.07 | 0.05 |
| `net4` | idle_1s |  | 0 |  | 0.38 | 0.40 | 0.21 | 0.00 |
| `net4` | toggle_1 |  | 100 |  | 2.54 | 1.42 | 0.90 | 31.44 |
| `net4` | batch_wall | K=64 | 384 | 64/504 | 0.84 | 0.96 | 0.71 | 2.66 |
| `net4` | batch_wall | K=256 | 1536 | 256/504 | 0.89 | 0.95 | 0.76 | 2.02 |
| `net4` | batch_same_class | K=64 | 64 | 64 | 0.28 | 0.75 | 0.21 | 0.23 |
| `net4` | rate_sweep | r=1 | 20 |  | 5.96 | 15.46 | 2.90 | 24.78 |
| `net4` | rate_sweep | r=4 | 80 |  | 5.52 | 4.99 | 2.98 | 21.35 |
| `dumbbell` | idle_1s |  | 0 |  | 0.07 | 0.09 | 0.08 | 0.00 |
| `dumbbell` | toggle_1 |  | 100 |  | 1.70 | 1.21 | 0.65 | 18.78 |
| `dumbbell` | batch_wall | K=64 | 384 | 64/275 | 0.44 | 0.59 | 0.71 | 1.06 |
| `dumbbell` | batch_wall | K=256 | 1536 | 256/275 | 0.44 | 0.60 | 0.62 | 1.06 |
| `dumbbell` | batch_same_class | K=64 | 64 | 64 | 0.11 | 0.17 | 0.07 | 0.07 |
| `dumbbell` | rate_sweep | r=1 | 20 |  | 3.50 | 3.18 | 2.85 | 11.33 |
| `dumbbell` | rate_sweep | r=4 | 80 |  | 3.52 | 3.08 | 3.38 | 11.36 |
| `dumbbell` | dumbbell_plug | 20cycles | 360 |  | 0.29 | 0.61 | 0.19 | 3.66 |

#### Shells

| geometry | scenario | param | edits | k_eff | GC5 | Northstar | AdAstra | beyond-oxygen |
|---|---|---|---|---|---|---|---|---|
| `shell64` | idle_1s |  | 0 |  | 80.47 | 59.90 | 69.38 | 0.00 |
| `shell64` | toggle_1 |  | 20 |  | 186.46 | 119.55 | 134.42 | 1,929.86 |
| `shell64` | batch_wall | K=64 | 384 | 64/3844 | 174.68 | 125.98 | 145.61 | 454.85 |
| `shell64` | batch_wall | K=256 | 1536 | 256/3844 | 192.06 | 103.53 | 141.01 | 451.76 |
| `shell64` | batch_same_class | K=64 | 64 | 64 | 78.65 | 107.73 | 73.95 | 66.69 |
| `shell64` | rate_sweep | r=1 | 20 |  | 190.43 | 90.61 | 171.97 | 1,775.13 |
| `shell64` | rate_sweep | r=4 | 80 |  | 194.03 | 94.11 | 143.83 | 2,215.44 |
| `shell128` | idle_1s |  | 0 |  | 3,993.26 | 806.40 | 2,603.13 | 0.00 |
| `shell128` | toggle_1 |  | 20 |  | 8,001.23 | 1,521.89 | 8,299.57 | 75,063.38 |
| `shell128` | batch_wall | K=64 | 384 | 64/15876 | 9,325.58 | 1,238.83 | 5,990.01 | 21,246.25 |
| `shell128` | batch_wall | K=256 | 1536 | 256/15876 | 8,422.31 | 1,198.17 | 8,000.54 | 28,388.96 |
| `shell128` | batch_same_class | K=64 | 64 | 64 | 4,247.62 | 1,223.65 | 3,181.55 | 3,327.55 |
| `shell200` | idle_1s |  | 0 |  |  | 5,327.51 | 32,247.06 |  |
| `shell200` | toggle_1 |  | 20 |  | 90,548.71 | 7,639.72 | 45,390.65 |  |
| `shell200` | batch_wall | K=64 | 384 | 64/39204 | 117,486.50 | 12,346.81 | 50,757.68 |  |
| `shell200` | batch_wall | K=256 | 1536 | 256/39204 | 114,152.07 | 11,111.84 | 46,719.95 | 219,654.99 |
| `shell200` | batch_same_class | K=64 | 64 | 64 |  | 8,348.56 | 24,956.46 |  |

### 4.4 End-state flags and convergence

- **Every non-`rate_sweep` edit run** (338 engine×geometry×scenario combinations): `completed=1`, `converged=1`, end `sealed=1` for GC5/Northstar/beyond and `sealed=0` for AdAstra (no boolean). Exceptions: **0**.
- **`rate_sweep` (r=1, r=4, shell64 all 4 engines + 4 core small shapes):** the final state has an odd number of top-skin cells toggled → leaky at the end: `sealed=0`; GC5/AdAstra/beyond end `completed=0`; Northstar ends with an early-out leak (`visited+queue >= cap`). This is the documented harness behaviour (final state depends on parity), not a hang. All `rate_sweep` runs still `converged=1`.
- **No timeouts / OOM:** the longest settle was Northstar shell200 at 121,308 ticks (2 rounds), far below the 300,000 cap. `setup_ms` up to ~8.3 s (Northstar shell200) is untimed baseline work. The `runstate/*/skipped_*.csv` files are empty headers because `bench.Main`'s raised/relaxed skip logic does not apply to `minimal`/`MinCapExtra`.

### 4.5 Shell phase breakdown — which tick paid for what (raw-derived)

Mean over formal runs of `edit_tick_stats` sums (shell64: 2 runs; shell128/200: 1 run). `main` = leak/edit phase; `settle` = unedited convergence phase. `active` = ticks with compute>0. `max work` is the heaviest single tick's work tag.

| geometry | scenario | param | engine | main (active/ticks, sum) | settle (active/ticks, sum) | max tick ms | states main→settle |
|---|---|---|---|---|---|---|---|
| `shell64` | idle_1s |  | GC5 | 1/20 ticks, 80.47 ms | — | 83.26 | 1/1 |
| `shell64` | idle_1s |  | Northstar | 20/20 ticks, 0.68 ms | 1843/1843 ticks, 59.22 ms | 9.05 | /0 → /0,1/1 |
| `shell64` | idle_1s |  | AdAstra | 1/20 ticks, 69.38 ms | — | 69.76 | 0/1 |
| `shell64` | idle_1s |  | beyond-oxygen | 0/20 ticks, 0.00 ms | — | 0.00 | 1/1 |
| `shell64` | toggle_1 |  | GC5 | 1/20 ticks, 91.27 ms | 1/1 ticks, 95.18 ms | 102.38 | 0/0 → 1/1 |
| `shell64` | toggle_1 |  | Northstar | 20/20 ticks, 0.38 ms | 3706/3725 ticks, 119.17 ms | 7.98 | /0 → /0,1/1 |
| `shell64` | toggle_1 |  | AdAstra | 1/20 ticks, 66.80 ms | 1/81 ticks, 67.62 ms | 72.13 | 0/0 → 0/0,0/1 |
| `shell64` | toggle_1 |  | beyond-oxygen | 19/20 ticks, 1,867.80 ms | 1/1 ticks, 62.06 ms | 171.01 | 0/0,1/1 → 1/1 |
| `shell64` | batch_wall | K=64 | GC5 | 1/6 ticks, 88.81 ms | 1/15 ticks, 85.86 ms | 91.11 | 0/0 → 0/0,1/1 |
| `shell64` | batch_wall | K=64 | Northstar | 6/6 ticks, 0.10 ms | 3720/3739 ticks, 125.88 ms | 9.11 | /0 → /0,1/1 |
| `shell64` | batch_wall | K=64 | AdAstra | 1/6 ticks, 75.80 ms | 1/95 ticks, 69.82 ms | 76.93 | 0/0 → 0/0,0/1 |
| `shell64` | batch_wall | K=64 | beyond-oxygen | 5/6 ticks, 373.53 ms | 1/1 ticks, 81.32 ms | 97.56 | 0/0,1/1 → 1/1 |
| `shell64` | batch_wall | K=256 | GC5 | 1/6 ticks, 109.85 ms | 1/15 ticks, 82.21 ms | 129.63 | 0/0 → 0/0,1/1 |
| `shell64` | batch_wall | K=256 | Northstar | 6/6 ticks, 0.18 ms | 3720/3739 ticks, 103.36 ms | 7.83 | /0 → /0,1/1 |
| `shell64` | batch_wall | K=256 | AdAstra | 1/6 ticks, 72.34 ms | 1/95 ticks, 68.67 ms | 74.87 | 0/0 → 0/0,0/1 |
| `shell64` | batch_wall | K=256 | beyond-oxygen | 5/6 ticks, 371.30 ms | 1/1 ticks, 80.47 ms | 96.39 | 0/0,1/1 → 1/1 |
| `shell64` | batch_same_class | K=64 | GC5 | 1/1 ticks, 78.65 ms | — | 80.91 | 1/1 |
| `shell64` | batch_same_class | K=64 | Northstar | 1/1 ticks, 0.02 ms | 3725/3744 ticks, 107.71 ms | 7.47 | /0 → /0,1/1 |
| `shell64` | batch_same_class | K=64 | AdAstra | 1/1 ticks, 73.95 ms | — | 75.26 | 0/1 |
| `shell64` | batch_same_class | K=64 | beyond-oxygen | 0/1 ticks, 0.00 ms | 1/1 ticks, 66.69 ms | 68.52 | 1/1 → 1/1 |
| `shell128` | idle_1s |  | GC5 | 1/20 ticks, 3,993.26 ms | — | 3,993.26 | 1/1 |
| `shell128` | idle_1s |  | Northstar | 20/20 ticks, 2.88 ms | 15609/15609 ticks, 803.52 ms | 84.37 | /0 → /0,1/1 |
| `shell128` | idle_1s |  | AdAstra | 1/20 ticks, 2,603.13 ms | — | 2,603.13 | 0/1 |
| `shell128` | idle_1s |  | beyond-oxygen | 0/20 ticks, 0.00 ms | — | 0.00 | 1/1 |
| `shell128` | toggle_1 |  | GC5 | 1/20 ticks, 4,204.94 ms | 1/1 ticks, 3,796.28 ms | 4,204.94 | 0/0 → 1/1 |
| `shell128` | toggle_1 |  | Northstar | 20/20 ticks, 0.83 ms | 31238/31257 ticks, 1,521.06 ms | 99.30 | /0 → /0,1/1 |
| `shell128` | toggle_1 |  | AdAstra | 1/20 ticks, 3,176.63 ms | 1/81 ticks, 5,122.94 ms | 5,122.94 | 0/0 → 0/0,0/1 |
| `shell128` | toggle_1 |  | beyond-oxygen | 19/20 ticks, 71,346.53 ms | 1/1 ticks, 3,716.86 ms | 6,071.79 | 0/0,1/1 → 1/1 |
| `shell128` | batch_wall | K=64 | GC5 | 1/6 ticks, 4,852.79 ms | 1/15 ticks, 4,472.80 ms | 4,852.79 | 0/0 → 0/0,1/1 |
| `shell128` | batch_wall | K=64 | Northstar | 6/6 ticks, 0.30 ms | 31252/31271 ticks, 1,238.53 ms | 64.08 | /0 → /0,1/1 |
| `shell128` | batch_wall | K=64 | AdAstra | 1/6 ticks, 2,362.70 ms | 1/95 ticks, 3,627.31 ms | 3,627.31 | 0/0 → 0/0,0/1 |
| `shell128` | batch_wall | K=64 | beyond-oxygen | 5/6 ticks, 17,805.14 ms | 1/1 ticks, 3,441.11 ms | 4,172.85 | 0/0,1/1 → 1/1 |
| `shell128` | batch_wall | K=256 | GC5 | 1/6 ticks, 4,027.84 ms | 1/15 ticks, 4,394.47 ms | 4,394.47 | 0/0 → 0/0,1/1 |
| `shell128` | batch_wall | K=256 | Northstar | 6/6 ticks, 0.22 ms | 31252/31271 ticks, 1,197.95 ms | 64.08 | /0 → /0,1/1 |
| `shell128` | batch_wall | K=256 | AdAstra | 1/6 ticks, 2,915.68 ms | 1/95 ticks, 5,084.86 ms | 5,084.86 | 0/0 → 0/0,0/1 |
| `shell128` | batch_wall | K=256 | beyond-oxygen | 5/6 ticks, 21,437.84 ms | 1/1 ticks, 6,951.12 ms | 6,951.12 | 0/0,1/1 → 1/1 |
| `shell128` | batch_same_class | K=64 | GC5 | 1/1 ticks, 4,247.62 ms | — | 4,247.62 | 1/1 |
| `shell128` | batch_same_class | K=64 | Northstar | 1/1 ticks, 0.03 ms | 31257/31276 ticks, 1,223.62 ms | 64.43 | /0 → /0,1/1 |
| `shell128` | batch_same_class | K=64 | AdAstra | 1/1 ticks, 3,181.55 ms | — | 3,181.55 | 0/1 |
| `shell128` | batch_same_class | K=64 | beyond-oxygen | 0/1 ticks, 0.00 ms | 1/1 ticks, 3,327.55 ms | 3,327.55 | 1/1 → 1/1 |
| `shell200` | idle_1s |  | Northstar | 20/20 ticks, 4.60 ms | 60625/60625 ticks, 5,322.90 ms | 257.09 | /0 → /0,1/1 |
| `shell200` | idle_1s |  | AdAstra | 1/20 ticks, 32,247.06 ms | — | 32,247.06 | 0/1 |
| `shell200` | toggle_1 |  | GC5 | 1/20 ticks, 50,149.94 ms | 1/1 ticks, 40,398.77 ms | 50,149.94 | 0/0 → 1/1 |
| `shell200` | toggle_1 |  | Northstar | 20/20 ticks, 0.91 ms | 121270/121289 ticks, 7,638.81 ms | 411.08 | /0 → /0,1/1 |
| `shell200` | toggle_1 |  | AdAstra | 1/20 ticks, 25,157.17 ms | 1/81 ticks, 20,233.48 ms | 25,157.17 | 0/0 → 0/0,0/1 |
| `shell200` | batch_wall | K=64 | GC5 | 1/6 ticks, 57,192.82 ms | 1/15 ticks, 60,293.68 ms | 60,293.68 | 0/0 → 0/0,1/1 |
| `shell200` | batch_wall | K=64 | Northstar | 6/6 ticks, 0.38 ms | 121284/121303 ticks, 12,346.43 ms | 608.20 | /0 → /0,1/1 |
| `shell200` | batch_wall | K=64 | AdAstra | 1/6 ticks, 22,588.66 ms | 1/95 ticks, 28,169.03 ms | 28,169.03 | 0/0 → 0/0,0/1 |
| `shell200` | batch_wall | K=256 | GC5 | 1/6 ticks, 60,815.21 ms | 1/15 ticks, 53,336.86 ms | 60,815.21 | 0/0 → 0/0,1/1 |
| `shell200` | batch_wall | K=256 | Northstar | 6/6 ticks, 0.51 ms | 121284/121303 ticks, 11,111.32 ms | 543.55 | /0 → /0,1/1 |
| `shell200` | batch_wall | K=256 | AdAstra | 1/6 ticks, 28,769.53 ms | 1/95 ticks, 17,950.42 ms | 28,769.53 | 0/0 → 0/0,0/1 |
| `shell200` | batch_wall | K=256 | beyond-oxygen | 5/6 ticks, 186,857.28 ms | 1/1 ticks, 32,797.71 ms | 49,226.46 | 0/0,1/1 → 1/1 |
| `shell200` | batch_same_class | K=64 | Northstar | 1/1 ticks, 0.03 ms | 121289/121308 ticks, 8,348.53 ms | 443.93 | /0 → /0,1/1 |
| `shell200` | batch_same_class | K=64 | AdAstra | 1/1 ticks, 24,956.46 ms | — | 24,956.46 | 0/1 |

How to read (shell200 examples, this run):

- **GC5** `toggle_1`: main = one leak scan at tick 0 (50.1 s, `blocks=cap+1`, `not sealed`); settle = one sealed full scan (40.4 s) on the restored state. `batch_wall` is the same pattern (main leak 57–61 s, settle sealed 53–60 s; the 20-tick cadence only sees tick 0's removed state). shell128: main 4.0–4.9 s / settle 3.8–4.5 s; shell64: ~80–110 ms per scan. For small shapes (T=100) GC5 scans five even ticks (5 leak scans) in main + one sealed in settle; for shell64/128 (T=20) it is one + one. GC5 `idle_1s`/`batch_same_class` = one scheduled sealed scan (shell64 78–80 ms, shell128 4.0–4.25 s; shell200 not run, same cost as the settle scan).
- **AdAstra** `toggle_1`/`batch_wall`: main = one leak FloodFill at tick 0 (shell200 22.6–28.8 s, `completed=0`); settle = idle ticks up to the next `%100` tick + one sealed scan (shell200 18.0–28.2 s). shell128: 2.4–3.2 s main / 3.6–5.1 s settle; shell64: 67–76 ms main / 68–70 ms settle. `idle_1s`/`same_class` = one sealed scan (shell200 25.0–32.2 s). Small shapes: main = leak scan, settle = sealed scan; for box5–box18 AdAstra's cap is its own default 6000 so the leak is `filled=6000`.
- **beyond-oxygen**: every tick after an edit bakes. `toggle_1` shell200 would be 21 bakes (setup 1 + main 19 + settle 1) ≈ 14 min/run → skipped (§5.1); shell128 measured 21 bakes ≈ 75 s total (main 71.3 s + settle 3.7 s). `batch_wall` = 7 bakes/run (setup 1 + main 5 + settle 1): shell128 K=64 17.8 s main + 3.4 s settle, K=256 21.4 s + 7.0 s; shell200 K=256 main 5 bakes = 186.9 s (3 leak 36–49 s + 2 sealed 31–34 s), settle 1 sealed bake = 32.8 s, setup bake 50.5 s → total 219.7 s timed. For small shapes toggle_1 T=100 = 100 bakes (main 99 + settle 1) → 15–46 ms even though each bake is sub-ms.
- **Northstar**: main is only the beginSeal + first 19/5/1 updates (sub-ms); settle holds the rest of the rounds. shell200 `toggle_1`: main 0.91 ms, settle 7.64 s over 121,289 ticks (2 rounds); `batch_wall`: 11.1–12.3 s settle over 121,303 ticks; `idle_1s`: 5.32 s over 60,625 ticks; `batch_same_class`: 8.35 s over 121,308 ticks. The settle is the in-progress round (leaky, early-out at cap) followed by a fresh sealed round started after the last edit. Northstar ticks are the wall-clock-relevant number (128 cells/tick, 20-tick cooldown); its compute is a few seconds per round at shell200.

### 4.6 `dumbbell_plug` — the 2-group ↔ 1-group merge as seen by each mod (source side only)

Raw tick cells (run 1, main): tick 0 = plugs removed, tick 1 = plugs restored, alternating. `cells` is the runner's work-set: GC5 `blocksToSeal`, Northstar `visited`, AdAstra `positions`, beyond `newBlocks` (vent excluded).

| engine | tick 0 cells | tick 1 cells | tick 2 cells | tick 20 cells | tick 39 cells | cells_end | sealed_end | total_ms |
|---|---|---|---|---|---|---|---|---|
| GC5 | 1793 | 1793 | 1793 | 1793 | 1793 | 892 | 1 | 0.2883 |
| Northstar | 892 | 892 | 892 | 1793 | 1793 | 892 | 1 | 0.61135 |
| AdAstra | 1793 | 1793 | 1793 | 1793 | 1793 | 892 | 0 | 0.19145 |
| beyond-oxygen | 891 | 1792 | 891 | 891 | 1792 | 891 | 1 | 3.6571 |

- **GC5** scans at local ticks 0 and 20 → both times the plugs are *removed* → `blocks=1793` (one group, sealed). The restored state is only seen by the next scheduled scan, at g=60 in settle → `cells_end=892` (source side only). Cost total 0.29 ms.
- **AdAstra** scans at global `%100`: only tick 0 (plugs removed) → `filled=1793`; the restore is picked up by the next scan in settle → `cells_end=892` (2 groups as far as it can tell — it only ever floods from the source). Total 0.19 ms.
- **beyond-oxygen** bakes every tick: tick 0's bake happens *before* the first edit so it sees the baseline (plugs present → 891); tick 1 sees plugs removed → 1792; tick 2 → 891; …; last main tick 39 sees removed → 1792, settle bakes restored → 891. Total 3.66 ms over 40 bakes.
- **Northstar** progresses across ticks while the plugs flip: the round in progress reaches `visited=1793` while the plugs are open (visible at tick 38/39), then the post-edit round sees the restored state → `cells_end=892`. Total 0.61 ms over 40 ticks + settle.
- Takeaway: all four mods can *follow* the merge when the plug is removed while they are scanning (the source reaches 1,793 cells / 1,792 new blocks), but at baseline and at rest they only ever track the 892-cell source component. The 1,784 two-group full-room state is never represented by any mod port; do not compare their baseline `cells` with Starbeam's 1,784/2-group result.

## 5. Skips, gaps and non-measured actions

### 5.1 Combos deliberately not run

| engine | geometry | scenario | param | status | reason |
|---|---|---|---|---|---|
| beyondoxygen | shell200 | toggle_1 |  | skipped | 21 full-cap bakes per run (setup 1 + main 19 + settle 1). Measured 200^3 bake cost is 31-49 s (shell200 batch_wall K=256: 5 main bakes in 186.9 s = ~37 s/bake, settle bake 32.8 s, setup bake 50.5 s) => toggle_1 would be ~13-16 min per run; time-boxed out. shell200 batch_wall K=256 (7 bakes, 219.7 s timed) and shell128 toggle_1 (21 bakes, 75 s timed) cover beyond's top-skin edit behaviour. |
| beyondoxygen | shell200 | batch_wall | K=64 | skipped | Same 7-bake pattern as K=256 (~3.7 min timed / ~4.5 min wall); K=256 measured as the representative 200^3 batch for beyond. |
| beyondoxygen | shell200 | batch_same_class | K=64 | skipped | 2 full bakes per run (setup + deferred bake after the edit) ~= 80 s; not run at shell200 this round (same-class measured on shell64, shell128 and all small shapes). |
| beyondoxygen | shell200 | idle_1s |  | skipped | beyond is edit-driven: idle timed compute is 0.000 ms on every measured shape (the setup bake is untimed); no new information at shell200. |
| beyondoxygen | shell200 | rate_sweep | r=1 | skipped | Not run on shells for any engine; for beyond rate_sweep would be a bake every tick (~21 bakes per run, like toggle_1, ~14 min/run). shell64 rate_sweep measured for all 4 mods. |
| beyondoxygen | shell200 | rate_sweep | r=4 | skipped | Not run on shells for any engine (same full-bake-per-tick pattern as r=1); shell64 rate_sweep measured. |
| gc5 | shell200 | idle_1s |  | not_run | Optional; shell200 GC5 was time-boxed to toggle_1 + batch_wall K=64/K=256. GC5 idle = one scheduled sealed scan, the same cost as the GC5 settle scan measured in toggle_1/batch_wall (setup ~40-50 s + main scan ~40-50 s per run). |
| gc5 | shell200 | batch_same_class | K=64 | not_run | Optional; a GC5 same-class edit does not trigger anything special: the next scheduled scan (g=20) is the first scan, at the same cost as the idle/settle scan (~40-60 s; toggle_1 settle scan 40.4 s, warm baseline 43.3 s). |
| gc5 | shell200 | rate_sweep | r=1 | not_run | Not run on shells for any engine; behaves like toggle_1 for GC5 (leak scan at the scheduled tick). shell64 rate_sweep measured. |
| gc5 | shell200 | rate_sweep | r=4 | not_run | Not run on shells for any engine; behaves like toggle_1 for GC5. shell64 rate_sweep measured. |
| adastra | shell200 | rate_sweep | r=1 | not_run | Not run on shells for any engine; behaves like toggle_1 for AdAstra (leak FloodFill at the scheduled tick). shell64 rate_sweep measured. |
| adastra | shell200 | rate_sweep | r=4 | not_run | Not run on shells for any engine; behaves like toggle_1 for AdAstra. shell64 rate_sweep measured. |
| northstar | shell200 | rate_sweep | r=1 | not_run | Not run on shells for any engine; shell64 rate_sweep r=1/r=4 measured (total 90.6 / 94.1 ms). |
| northstar | shell200 | rate_sweep | r=4 | not_run | Not run on shells for any engine; shell64 rate_sweep measured. |
| all | shell128 | rate_sweep | r=1 | not_run | Not run for shell128 (time-boxed); shell64 rate_sweep all 4 mods + box10/box16/net4/dumbbell rate_sweep measured. |
| all | shell128 | rate_sweep | r=4 | not_run | Not run for shell128 (time-boxed); shell64 + core4 small rate_sweep measured. |
| all | box5,box8,box12,box18,box32,hall_x,hall_y,hall_z,sphere9,utube | rate_sweep | r=1 | not_run | These 10 shapes are not in the existing quick/full matrix for rate_sweep; rate_sweep measured on shell64 (all 4 mods) and box10/box16/net4/dumbbell. |
| all | box5,box8,box12,box18,box32,hall_x,hall_y,hall_z,sphere9,utube | rate_sweep | r=4 | not_run | These 10 shapes are not in the existing quick/full matrix for rate_sweep; rate_sweep measured on shell64 and box10/box16/net4/dumbbell. |
| all | all | interior_place_remove_1 |  | no_harness_scenario | SCENARIOS.md 3.3 row '室内放/拿 1 格方块': the harness has no interior-cell edit workload (only top-skin cells and dumbbell plugs). Needs a new scenario; cannot be filled by re-running the old matrix. |
| all | all | full_wall_build |  | no_harness_scenario | SCENARIOS.md 3.3 rows '砌一整面隔墙' / '开门洞' / '堵门洞' / '拆整墙': no wall/door workload exists in the harness. Not measured for any mod. |
| all | all | doorway_open_close |  | no_harness_scenario | No wall/door workload in the harness; not measured for mods. |
| all | all | full_wall_remove |  | no_harness_scenario | No wall/door workload in the harness; not measured for mods. |
| all | all | contiguous_16x16_shell_batch |  | no_harness_scenario | batch_wall K=256 edits the 256 nearest top-skin cells, NOT a contiguous 16x16 patch; closest available proxy only. |
| all | all | x_min_face_center_1_cell |  | no_harness_scenario | toggle_1 edits topCenter (top face); SCENARIOS.md 2.1's single-hole example uses the x-min face centre. Box/shell are symmetric; hall_*/utube are not. |

### 5.2 `SCENARIOS.md` §3.3 actions that this harness cannot express

These rows stay **还没测 / not measured for mods** — they need new harness workloads (or a different test rig), not a re-run of the old matrix:

- 室内放/拿 1 格方块 (interior place/remove): no harness scenario edits an interior passable cell.
- 砌一整面 198×198 隔墙 / 开 1×1 门洞 / 堵门洞 / 拆整面隔墙: no harness scenario builds/removes a wall.
- 一次敲/补 16×16 contiguous 外壳: `batch_wall K=256` is 256 nearest top-skin cells, not a contiguous patch; `batch_wall` is the closest available proxy and is labelled as such.
- The `toggle_1` orientation is the top face (`topCenter`), not the x-min face used for Starbeam 1.1 in §2.1; for the box/shell shapes the geometry is symmetric but for `hall_*`/`utube` the top face is a different face.
- Starbeam 1.1 per-action numbers in `SCENARIOS.md` are engine-only single-action timings; the mod numbers here are harness main/settle tick sums at each mod's real cadence (periodic 20/100-tick scans, progressive 128-cell rounds, deferred bakes). Do not subtract or ratio them directly; compare order of magnitude and the mechanism.

## 6. Comparison notes (what the data says)

1. **Within minimal cap, every mod can eventually seal every baseline (17/17).** No baseline fails/truncates at `max(default, N+4096)`. AdAstra only says `completed=1`, no sealed verdict.
2. **A leak costs about one full-room pass for every mod.** With cap ≈ N+4096, one opened top-skin cell makes GC5 `blocks=cap+1` (shell200 main scan 50.1 s for toggle_1, 57–61 s for batch_wall; warm sealed baseline 43.3 s), AdAstra `filled=cap` (shell200 22.6–28.8 s), beyond `newBlocks=cap` (shell200 31–49 s per leak bake), Northstar a leak round of ~60.6k ticks (~4.5–7 s compute at shell200) — vs a normal sealed pass of the same order (§4.5). So `toggle_1` costs ≈ 1 leak pass + 1 sealed pass (+ setup untimed) for GC5/AdAstra at shell64/128/200; the single-cell edit is not local for any mod.
3. **Cadence decides what the mods see.** GC5 (every 20 ticks) and AdAstra (every 100 ticks) do not react per edit. On the 20-tick large-shape `toggle_1` main holds exactly one scan; on the 6-tick `batch_wall` whole 3-cycle batch is collapsed to one leak-state scan in main + one sealed scan in settle. On the 100-tick small-shape `toggle_1` GC5 does 5 leak scans in main while AdAstra does 1. `idle_1s` costs one scan/round for GC5/AdAstra/Northstar, 0 for beyond.
4. **beyond-oxygen is the most expensive mod for repeated top-skin edits** because it re-bakes on the tick after *every* edit: 100 bakes for a 100-tick small `toggle_1` (15–46 ms), 21 bakes for a 20-tick shell `toggle_1` (shell64 ~1.93 s total, shell128 ~75 s total, shell200 ≈ 13–16 min/run → skipped), 7 bakes for `batch_wall` (shell64 ~0.45 s, shell128 ~21–28 s, shell200 K=256 219.7 s timed / ~4.7 min wall).
5. **Northstar is cheap in compute but slow in ticks**: 0.2–0.9 ms main at shell200, total 7.6–12.3 s over 60.6k–121.3k ticks per edit scenario. At 20 TPS one round is ~50 min (60,645 ticks); the 121k-tick settle means two rounds after the last edit, i.e. ~100 min of game time if observed to a sealed conclusion. Its `idle_1s` at shell200 is one full round (~5.3 s compute / 60.6k ticks) even with no edits.
6. **Same-class edits:** GC5/AdAstra only do their next scheduled scan (no reaction to the edit); beyond re-bakes due to the dirty flag (`batch_same_class` shell200: 2 bakes ≈ 80 s); Northstar starts a new round; only Starbeam skips. On small shapes all four cost <1 ms.
7. **`dumbbell` / `dumbbell_plug`:** baseline source-side 892 only; the plug-removal round reaches 1,793 cells for GC5/AdAstra/Northstar and 1,792 new blocks for beyond, then returns to 892/891 after restore. No mod tracks the second 892-cell room at baseline.
8. **`rate_sweep`:** with r=1/r=4 every tick toggles top-skin cells, so the end state leaks and costs are dominated by leak passes; shell64: GC5 190–194 ms, AdAstra 144–172 ms, beyond 1.78–2.22 s, Northstar 91–94 ms (`total_ms`). It is an edit-rate stress, not a sealed end-state.
9. **Do not mix with Starbeam 1.1 numbers** (engine-only, single action, includes no tick cadence/settle/setup) or with `default`/`relaxed` cap results. `default` cap results are in `results/kernel/`; relaxed-cap results in `results/kernel-raised/` (where the mod top-skin edits were skipped because 8M leaks cost 20–72 s each).

## 7. Reproduction

From `benchmark-suite/` (Windows PowerShell 5.1; use `powershell -NoProfile -ExecutionPolicy Bypass -File ...`; `pwsh` is not on PATH on this host). All scripts are in [`scripts/`](scripts/).

```powershell
# 1) baseline, all 17 x 4 mods (cold pass W=1,R=2 small / W=0,R=1 shells)
powershell -NoProfile -ExecutionPolicy Bypass -File results\kernel-mincap-all\scripts\run_baseline.ps1
# 2) warm shell baselines (W=1,R=1) + higher-rep small baselines (W=2,R=5)
powershell -NoProfile -ExecutionPolicy Bypass -File results\kernel-mincap-all\scripts\run_baseline_warm.ps1
powershell -NoProfile -ExecutionPolicy Bypass -File results\kernel-mincap-all\scripts\run_baseline_small_r5.ps1
# 3) edit scenarios, mod ports only (MinCapExtra; same Main.runOne)
powershell -NoProfile -ExecutionPolicy Bypass -File results\kernel-mincap-all\scripts\run_edits.ps1 -Stages small
powershell -NoProfile -ExecutionPolicy Bypass -File results\kernel-mincap-all\scripts\run_edits.ps1 -Stages rate_small
powershell -NoProfile -ExecutionPolicy Bypass -File results\kernel-mincap-all\scripts\run_edits.ps1 -Stages shell64,shell128
powershell -NoProfile -ExecutionPolicy Bypass -File results\kernel-mincap-all\scripts\run_edits.ps1 -Stages shell200_northstar,shell200_adastra,shell200_gc5,shell200_beyond
# 4) aggregate + rebuild REPORT.md
python results\kernel-mincap-all\scripts\analyze_mincap.py
python results\kernel-mincap-all\scripts\build_report.py
```

Underlying direct invocation pattern (classpath needs the two current Starbeam jars because `bench.Main` imports `SealEngine`; mod-only runs never touch it):

```powershell
$cp = "harness\out;..\starbeam\starbeam-core\target\starbeam-core-1.1.jar;..\starbeam\starbeam-engine\target\starbeam-engine-1.1.jar;harness\lib\fastutil-8.5.9.jar"
java -Xmx4g -XX:+UseSerialGC -cp $cp bench.Main --mode run --engine gc5 --caps minimal --preset baseline-only `
  --geometries box5,... --warmups 2 --reps 5 --out ... --summary-out ... --validation-out ... --out-dir ...
java -Xmx4g -XX:+UseSerialGC -cp $cp bench.MinCapExtra --mode run --engine northstar --caps minimal `
  --geometries shell200 --scenarios idle_1s,toggle_1,batch_wall,batch_same_class --warmups 0 --reps 1 --settle-cap 300000 ...
```

The one-off shell200 invocations used in this round (after the batch scripts): `shell200_northstar` = idle_1s,toggle_1,batch_wall,batch_same_class; `shell200_adastra` = idle_1s,toggle_1,batch_wall,batch_same_class; `shell200_gc5` = toggle_1,batch_wall; `shell200_beyond` = batch_wall with `--params K=256`. See `logs/driver_*.log` for exact start/end times and per-scenario elapsed.

## 8. File index

- [`mincap_all.csv`](mincap_all.csv) — aggregate (median/range) per engine × geometry × scenario × param: `cap, main_total_ms, main_ticks, settle_total_ms, total_ms, settle_ticks, edits_total, runs, ... sealed, completed, converged, rounds, cells_end, notes`.
- [`mincap_all_runs.csv`](mincap_all_runs.csv) — every formal run with the original harness summary columns + `tag`, `cap`.
- [`tables/MINCAP_TABLES.md`](tables/MINCAP_TABLES.md) — auto-generated full tables (same as §2/§4 plain markdown).
- `tables/baseline_17x4.csv`, `baseline_matrix_main_ms.csv`, `baseline_existing_compare.csv`, `edit_matrix_main_ms.csv`, `edit_matrix_total_ms.csv`, `edit_matrix_flags.csv`, `edit_tick_stats.csv`, `shell_phase_breakdown.csv`, `dumbbell_plug_ticks.csv`, `skips.csv`.
- `raw/<tag>.csv` — per-tick raw (includes warmup runs with `run<=0`); `summary/<tag>.csv` — formal per-run rows; `validation/<tag>.csv` — header-only (mod runs do not validate); `runstate/<tag>/skipped_<engine>.csv` — empty headers; `logs/` — full java stdout + `driver_*.log`.
- `scripts/` — `run_baseline.ps1`, `run_baseline_warm.ps1`, `run_baseline_small_r5.ps1`, `run_edits.ps1`, `analyze_mincap.py`, `build_report.py`, plus `peek_*.py` helpers.

---
*All numbers are from this run (2026-12-21, shared host). No result was fabricated; per-run values and ranges are in `mincap_all_runs.csv` / `summary/`. AdAstra `sealed=0` is by design (no sealed boolean); dumbbell is source-side only for all four mods.*

