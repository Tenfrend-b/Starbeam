# Starbeam 1.1 Standalone (headless host)

Run Starbeam's key plugin logic **without a Minecraft/Paper server**: a pure-Java virtual voxel
world + multi-region runtime + the *same* coalescing edit-bridge state machine the Paper listener
uses + archive save/load + a scriptable CLI and benchmarks. Version stays **1.1**; no Minecraft
types are on the classpath or in the shaded jar.

```
starbeam-core (pure)  <-  starbeam-engine (pure)  <-  starbeam-standalone (pure)
                                   ^
starbeam-bridge (pure: SyncCoalescer / FlushPolicy / WorldKey)  <-  starbeam-paper
                                   ^
                         starbeam-standalone
```

## Modules and what changed

| Module | Role |
|---|---|
| `starbeam-bridge` **(new, pure Java)** | Host-agnostic bridge primitives extracted from the Paper plugin: `SyncCoalescer` (pending-position ledger, retry/coalescing accounting), `FlushPolicy` (immediate vs delayed retry, 1→2→5→10 tick backoff), `WorldKey` (the 26/26/12-bit world-coordinate key packing that used to be private in `StarbeamListener`). Behaviour is unchanged; visibility widened to `public`. Tests moved with the classes and now run as `dev.starbeam.bridge.*` (20 tests). |
| `starbeam-paper` **(imports only)** | `StarbeamListener` now imports `dev.starbeam.bridge.{SyncCoalescer,FlushPolicy,WorldKey}` and `pom.xml` depends on `starbeam-bridge`; the two local copies and their tests were removed. No other Paper file was touched. `Starbeam-1.1.jar` still builds. |
| `starbeam-standalone` **(new, pure Java)** | `VirtualWorld`, `StandaloneRegion`, `StandaloneService`, `HeadlessBridge`, `StandaloneShell`, `Smoke`, `Bench`, `GeometryCatalog`/`GeometryBench`, `StandaloneMain`; executable shaded jar `target/Starbeam-1.1-standalone.jar`. Depends only on `starbeam-engine` (→ `starbeam-core`) and `starbeam-bridge`. |
| root `pom.xml` | Only: added the two modules and a `dependencyManagement` entry for `starbeam-bridge`; version unchanged (1.1). |

**Shared vs duplicated:** the coalescing ledger, flush/backoff policy and world-key packing are
*shared* (single implementation in `starbeam-bridge`, used by both Paper and standalone). The host
glue is *duplicated by necessity*: `StarbeamListener.flushBody` ↔ `HeadlessBridge.flushBody` and
`StarbeamService`/`RegionService` sync/quiescence split ↔ `StandaloneService`/`StandaloneRegion`
have the same logic against different host types (Bukkit scheduler/world vs tick clock/virtual
world). The standalone copy is small and documented class-by-class; if the bridge contract changes,
both flush bodies must change together. Not ported (host-specific): Bukkit event listeners and
Material→BARRIER policy, BentoBox/CoreProtect hooks, commands/messages/i18n, visualization,
PlacementPerfTracker, permission/ownership, `.sbm` warm-load policy checks beyond the standalone
policy.

## Build, test, run

```powershell
cd starbeam-project\starbeam
mvn -o -q -pl starbeam-standalone -am package          # builds + tests engine/core/bridge/standalone, shades the jar
mvn -o -q test                                         # full reactor (core, seal, reference, engine, bridge, standalone, paper)
java -jar starbeam-standalone\target\Starbeam-1.1-standalone.jar smoke
java -jar starbeam-standalone\target\Starbeam-1.1-standalone.jar bench   --out bench.csv
java -jar starbeam-standalone\target\Starbeam-1.1-standalone.jar geometries --out geometries.csv
java -jar starbeam-standalone\target\Starbeam-1.1-standalone.jar serve --grid 64 --regions 2,1,2
java -jar starbeam-standalone\target\Starbeam-1.1-standalone.jar run starbeam-standalone\examples\scenario.txt
```

Jar: `starbeam-standalone/target/Starbeam-1.1-standalone.jar` (shaded: engine + core + bridge +
standalone, `Main-Class: dev.starbeam.standalone.StandaloneMain`; ~345 KB; verified to contain no
`org/bukkit`/`io/papermc` classes). CLI options are listed by `java -jar ... help`. A scripted
example lives in `examples/scenario.txt` (verified: 0 errors).

Verification performed on this tree (2026-12-21): **final `mvn -o test` → BUILD SUCCESS**, all 7
modules, **165 tests, 0 failures/errors/skips** (core 9, reference 12, engine 105, bridge 20,
standalone 15, paper 4; finished 18:42, log `target/full-test-final.log`). `mvn -o -q -pl
starbeam-standalone -am package` → executable jar; `java -jar ... smoke` → **SMOKE PASS: 38 passed,
0 failed**; `examples/scenario.txt` → 0 errors; multi-region (`--regions 2,1,2`) and paused-worker
script runs verified; Paper `Starbeam-1.1.jar` packaged and its tests run against the shared
bridge. Note: `engine-opt` was editing `starbeam-engine` concurrently during the session; the
final jar, smoke run, full test run and benchmark CSVs all correspond to SealEngine.java as of
18:33:55 (benchmarks 18:38–18:39). One intermediate reactor attempt hit a concurrent-build race
(`NoClassDefFoundError: StarbeamRuntime$Status` in engine's own runtime test while another
agent's build replaced `starbeam-engine/target/classes`); the clean final run above supersedes it.

## Standalone architecture (mapping to the plugin)

| Paper (host-coupled) | Standalone (headless) |
|---|---|
| `StarbeamService` (regions, direct/sync split, `SyncReport`, `QuiescenceSplit`) | `StandaloneService` (same `SyncReport`/`QuiescenceSplit` shapes, `DirectReport`, region grid) |
| `RegionService` (map/engine/runtime, `quiescent()`, `syncWorldLocations`, direct edits, archives) | `StandaloneRegion` (same quiescence predicate, `SyncOutcome`, direct edit, `.sbm`/group archive) |
| `StarbeamListener` (`SyncCoalescer`, `FlushPolicy`, `flushBody`, next-tick / delayed retry) | `HeadlessBridge` (shared `SyncCoalescer`/`FlushPolicy`/`WorldKey`; tick-simulated scheduler; same flush body) |
| Bukkit `World` + Materials | `VirtualWorld` (dense BARRIER/PASSABLE grid, 16..1024 per axis, multiples of 16; block names `stone`/`air` for B metadata) |
| `Bukkit.getScheduler().runTask/runTaskLater` | `HeadlessBridge.tick()`: at most one due flush per tick; `runTask` → due at `tick+1`, `runTaskLater(d)` → due at `tick+d`; external work during a delayed retry expedites to `tick+1` and resets backoff |
| plugin worker thread per region (`StarbeamRuntime`) | unchanged: `StandaloneRegion` owns a real `StarbeamRuntime` worker thread per region; archive ops pause/resume it like the plugin |

### Quiescence / deferred-edit contract (identical to Paper 1.1)

* **Quiescent** = `RUNNING && acceptedRevision == appliedRevision && queueSize == 0 &&
  published.engine == engine && published.revision == appliedRevision`.
* Event-style edits (`place`/`break`/`notify`, or `enqueueWorldLocations`) only mutate the world /
  add a `WorldKey` to the pending set; the map is updated by a later flush.
* A flush **never reads/diffs a non-quiescent region**. If all loaded regions are backlogged
  (`quiescent == 0` and not all terminal) it calls `SyncCoalescer.deferIdleTick` and schedules a
  delayed retry (1→2→5→10 ticks) while keeping every pending position. If some regions are
  quiescent, only those are diffed/submitted now; other regions' positions stay pending.
* A position is removed from the pending set only when its diff was accepted/no-change, or its
  region is unloaded/terminally failed (the next baseline scan owns the world then). Rejected
  submissions (fence/OVERLOADED) keep the toggled positions pending; `recover` (rescan world +
  `runtime.resync`) is the standalone equivalent of `/starbeam reload` after a queue-full fence.
* **No stale SEALED:** while `accepted != applied` the API query returns `Pending(STALE_REVISION)`
  (never `Current`), and a deferred position that is later restored in the world is diffed only
  after the region catches up (smoke + `HeadlessBridgeTest.coalescesBurst...` assert the final
  world/map agree and the room is actually sealed).
* Direct edits (`set`, `room`, `destroy`, `clear`, `batch`) mutate the world synchronously and
  submit one diff batch per region, waiting for the worker; they refuse (throw
  `IllegalStateException` / CLI `ERROR`) if the region is held busy. Like Paper, a direct edit
  calls `bridge.wake()` afterwards.

### Scenario shell (`serve` / `run <file>`)

One command per line, `#` comments, blank lines ignored; coordinates are world coordinates;
`side` is an odd room shell size (default 9 → shell 9³, interior 7³, A=343, 386 shell toggles, plus
a 2-cell air buffer). `room <cx> <cy> <cz> <side>` places the shell bottom-up; `break`/`place` are
event-style (world + pending only), `set`/`room`/`destroy`/`clear`/`batch` are direct batches.

```
room 32 32 32 9            # direct batch build
query 32 32 32             # Current SEALED, group size 343
break 32 32 36             # event: world air + pending position (flush due next tick)
tick                       # flush: diff world vs map, submit passable toggle
drain                      # wait until pending empty + regions quiescent
query 32 32 32             # Current OPEN
groups                     # group list: id, size, verdict, first cell
place 32 32 36             # restore wall through the bridge
tick
drain
verify                     # engine.verify() + oracle partition comparison
pause r0                   # pause runtime worker -> accepted!=applied
break 28 32 32
tick                       # accepted, queued behind paused worker -> API queries are PENDING
drain 1200                 # DRAIN TIMEOUT is expected while the worker is paused
resume r0                  # resume + wake; retry backoff reset, flush expedited
tick
drain
save                       # groups.tsv + world.sbm under --work-dir (or save <dir>)
destroy 32 32 32 9
load                       # load .sbm, then group archive; world re-derived from map
stepbuild 32 32 32 9       # per-block direct build (timed p50/p95/p99/max)
stepdestroy 32 32 32 9
batch 500 7                # 500 random direct edits in one batch
stress 200 3               # 200 random event toggles + ticks, then drain
quit
```

`--grid N|X,Y,Z`, `--regions nx,ny,nz` (each region gets its own map/engine/runtime; default
`r0` single, multi names `r<ix>_<iy>_<iz>`), `--queue`, `--window-ms`, `--timeout-ms`,
`--work-dir`. `save`/`load` use `groups.tsv`+`world.sbm` for one region (`groups-<id>.tsv` /
`world-<id>.sbm` for multi). `load` restores the map snapshot, group topology and re-derives the
virtual world classification from the loaded map, so it is a coherent standalone restore; in Paper
the archive only restores groups over the existing baseline.

### Virtual world and geometry catalogue

`VirtualWorld` is a dense classification grid (one `BitSet` per Y layer; supports the full
1024³ maximum; sparse barriers stay sparse). `GeometryCatalog` reproduces the 17 standard
benchmark-suite geometries in domain coordinates (box5/8/10/12/16/18/32, shell64/128/200,
hall_x/y/z, sphere9, utube, net4, dumbbell) from
`benchmark-suite/harness/src/main/java/bench/Geometry.java` and self-checks the published
barrier/interior/topSkin counts on every run.

## Benchmarks

All numbers are **in-process wall time** for the pure-Java host; they exclude Bukkit scheduler,
event dispatch, chunk/world access, plugin command/network cost (compare with Paper coupled numbers
with that in mind). Output: human table + CSV. Measurements below are from 2026-12-21 ~18:38–18:39
on the 16-logical-CPU Windows 11 / Zulu 21.0.4 machine, default JVM heap (4 GB), while `engine-opt`
was still working on `starbeam-engine` (commit `9a1346b` + in-progress engine changes; SealEngine.java
as of 18:33:55); re-run on a quiet tree for final numbers. Version 1.1 throughout.

### `bench` (one region, centred room, default config: small 64³ room9 toggles100; large 256³ room17 toggles300)

`starbeam-standalone/results/standalone-bench.csv` (25 rows). Highlights (ms):

| scope | phase | ops | total_ms | p50_ms | p95_ms | engine_ms | batches |
|---|---|---|---:|---:|---:|---:|---:|
| small (64³) | boot/baseline | – | 0.72 | – | – | – | – |
| small | build_batch (386 toggles → A=343, 1 group, SEALED) | 1 | 6.30 | – | – | 2.90 | 1 |
| small | build_step (per block) | 386 | 48.63 | 0.104 | 0.214 | 14.96 | 386 |
| small | destroy_step (per block) | 386 | 32.31 | 0.055 | 0.245 | 12.50 | 386 |
| small | direct_toggle (break+place via `setBlock`) | 200 | 27.99 | 0.122 | 0.314 | 15.95 | 200 |
| small | bridge_toggle_baseline (event+flush+drain each) | 200 | 289.07 | 1.447 | 2.487 | 20.31 | 200 |
| small | bridge_toggle_coalesced (worker held; 201 events → 2 batches) | 201 | 3.39 | – | – | – | 2 |
| small | query (`tryCurrent`, Current SEALED) | 2000 | 2.52 | 0.001 | 0.002 | – | – |
| small | verify (engine.verify + oracle partition) | 1 | 1.92 | – | – | – | – |
| small | archive_save / archive_load | 2 | 83.14 / 84.32 | – | – | – | – |
| large (256³) | boot/baseline | – | 4.53 | – | – | – | – |
| large | build_batch (1538 toggles → A=3375, 1 group, SEALED) | 1 | 8.46 | – | – | 4.50 | 1 |
| large | build_step | 1538 | 108.70 | 0.058 | 0.097 | 18.87 | 1538 |
| large | destroy_step | 1538 | 161.39 | 0.072 | 0.246 | 76.26 | 1538 |
| large | direct_toggle | 600 | 97.27 | 0.106 | 0.439 | 60.09 | 600 |
| large | bridge_toggle_baseline | 600 | 867.30 | 1.493 | 2.134 | 43.50 | 600 |
| large | bridge_toggle_coalesced (601 events → 2 batches) | 601 | 0.80 | – | – | – | 2 |
| large | query | 2000 | 0.57 | <0.001 | <0.001 | – | – |
| large | verify | 1 | 11.14 | – | – | – | – |
| large | archive_save / archive_load | 2 | 17.35 / 268.92 | – | – | – | – |

Reading: in-process single-event bridge latency is ~1.45–1.50 ms p50 (dominated by two tick
boundaries + draining the worker), direct toggles ~0.11–0.12 ms p50; a coalesced burst of 201/601
events over the same cells closes in ~1–3 ms with 2 accepted batches (priming + final diff) and
`coalescedSubmits=1`, `duplicates=100/300`, `peakPending=100/300`. `drain()` paces tick boundaries
with a short sleep so the backoff is exercised a realistic number of times (not thousands of
no-op ticks); it is a convenience driver, not a 20-TPS wall-clock simulator.

### `geometries` (17 standard geometries, `--toggles 10`, `--query-ops 1000`)

`starbeam-standalone/results/standalone-geometries.csv` (179 rows, 0 errors): one row per
geometry/phase with columns
`geometry,phase,ops,total_ms,ops_per_s,p50_ms,p95_ms,p99_ms,max_ms,engine_ms,batches,toggles,a_cells,groups,sealed,verify_ok,note`.
Phases: `boot`, optional `build_step` (barrier ≤ 20k cells), `destroy_batch`, `build_batch`,
`verify` (interior ≤ 500k; shell128/200 have `verify_ok=-1`), `query`, `toggle_baseline`
(10 cycles = 20 event ops, each flushed next tick + drained), `toggle_coalesced` (worker held,
20 events + 1 prime → 2 batches), `archive_save`, `archive_load`, `destroy_final`.

`build_batch` (one direct batch of all baseline barrier cells; `A`, `groups`, `sealed` all match
the benchmark-suite table; `verify_ok=1` except shell128/200 skipped):

| geometry | barrier cells | total_ms | engine_ms | A | groups |
|---|---:|---:|---:|---:|---:|
| box5 | 150 | 2.68 | 1.98 | 125 | 1 |
| box8 | 384 | 2.44 | 1.89 | 512 | 1 |
| box10 | 600 | 2.78 | 1.33 | 1000 | 1 |
| box12 | 864 | 3.94 | 2.80 | 1728 | 1 |
| box16 | 1536 | 5.62 | 4.81 | 4096 | 1 |
| box18 | 1944 | 7.06 | 5.43 | 5832 | 1 |
| box32 | 6144 | 41.49 | 31.49 | 32768 | 1 |
| shell64 | 23064 | 317.22 | 296.20 | 238328 | 1 |
| shell128 | 95256 | 3725.55 | 3712.63 | 2000376 | 1 |
| shell200 | 235224 | 14430.66 | 14309.45 | 7762392 | 1 |
| hall_x / y / z | 1862 | 3.27 / 4.47 / 4.28 | 2.76 / 4.07 / 3.66 | 3087 | 1 |
| sphere9 | 918 | 6.22 | 5.91 | 3071 | 1 |
| utube | 912 | 2.97 | 2.71 | 675 | 1 |
| net4 | 2208 | 6.60 | 5.77 | 2808 | 1 |
| dumbbell | 1199 | 2.09 | 1.83 | 1784 | 2 |

`toggle_baseline` (20 event ops: topSkin[c%N] break+place, no backlog): total 25–57 ms per geometry
(p50 1.0–2.0 ms, p95 2.0–5.5 ms depending on shape; engine time 1.3–35 ms total); `batches=20`,
baseline state restored, `sealed=1`, `verify_ok=1` where run. `toggle_coalesced`: 21 events →
2 batches, ~2.5–6 ms total, baseline restored, sealed. Full per-geometry rows are in the CSV.
`shell200` is the heavy case (47 s total run; build_batch 14.4 s, archive/verify skipped as noted).
Single-run numbers on a shared 16-CPU machine; small shapes are dominated by JIT/GC noise and
drain-tick pacing, so use the larger shapes and the coupled Paper comparison for conclusions.
