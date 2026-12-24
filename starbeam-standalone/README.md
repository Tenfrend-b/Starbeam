[简体中文](README.zh-CN.md) | **English**

# Starbeam 1.1 Standalone (headless host)

Run Starbeam's key plugin logic **without a Minecraft/Paper server**: a pure-Java virtual voxel
world + multi-region runtime + the *same* coalescing edit-bridge state machine the Paper listener
uses + archive save/load + a scriptable CLI and benchmarks. Version stays **1.1**; no Minecraft
types are on the classpath or in the shaded jar.

> **✅ STATUS — FINAL, A+-fixed frozen engine.** All artifacts and numbers in this README and in
> `results/` are from **SealEngine.java 19:21:11, 181,346 B, SHA-256
> `31E585687CEB82BD69CDE2E840C839E3CF665F5AB06F458DFB472CE5CC91D206`** (Path B + fast-negation +
> twolevel A+ incremental-block fix), packaged by the lead at 19:31:24 into the measured standalone
> jar **`C85D464C5EEBAF8449BE631A9711D4A0642B6304D445EDB744264A9C5E909747`** (381,733 B, 19:31:21;
> copy kept at `target/Starbeam-1.1-standalone.C85D464C.jar`). A+ regression is fixed (engine-opt
> probe: shadow_repair 0.59–0.89 ms vs 1.1–2.7 ms pre-fix; interior A+1 restore 0.024–0.113 ms vs
> 0.08–0.27 ms). All smoke/bench/geometries/R512 results in `results/` were re-run on this jar
> 19:32–19:37. **Superseded pre-A+-fix snapshots:** jar `BFC37F78…` (19:17:40), geometries CSV
> 19:19:45, bench 19:17:53, R512 19:20–19:22 on engine `6B9F58F5…` — do not cite them as final.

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
| `starbeam-paper` **(imports + packaging only)** | `StarbeamListener` now imports `dev.starbeam.bridge.{SyncCoalescer,FlushPolicy,WorldKey}` and `pom.xml` depends on `starbeam-bridge`; the two local copies and their tests were removed. The Paper shade `<includes>` now also bundles `dev.starbeam:starbeam-bridge` (required at runtime: without it the plugin would throw `NoClassDefFoundError` for the bridge classes). No other Paper file was touched. `Starbeam-1.1.jar` rebuilds (lead's final clean package: 395,288 B, 19:31:24, SHA-256 `F910CD9E…C33DEF4`) and contains `dev/starbeam/bridge/{SyncCoalescer,FlushPolicy,WorldKey}.class` + the listener; its 4 tests pass. |
| `starbeam-standalone` **(new, pure Java)** | `VirtualWorld` (normal passable-default + barrier-default mode), `StandaloneRegion`, `StandaloneService`, `HeadlessBridge`, `StandaloneShell`, `Smoke`, `Bench`, `GeometryCatalog`/`GeometryBench`, `R512Torus`/`ExtremeBench` (R512 extreme), `StandaloneMain`; executable shaded jar `target/Starbeam-1.1-standalone.jar`. Depends only on `starbeam-engine` (→ `starbeam-core`) and `starbeam-bridge`. |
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
java -jar starbeam-standalone\target\Starbeam-1.1-standalone.jar geometries --toggles 10 --out geometries.csv
java -Xmx4g -jar starbeam-standalone\target\Starbeam-1.1-standalone.jar extreme --world both --out results\r512-openworld-extreme.csv --md results\r512-extreme.md --solid-out results\r512-solidrock-extreme.csv --solid-md results\r512-solidrock-extreme.md
java -jar starbeam-standalone\target\Starbeam-1.1-standalone.jar serve --grid 64 --regions 2,1,2
java -jar starbeam-standalone\target\Starbeam-1.1-standalone.jar run starbeam-standalone\examples\scenario.txt
```

**FINAL artifact (A+-fixed frozen engine; 2026-12-21 19:31:21, lead clean-package 19:31:24):**
`starbeam-standalone/target/Starbeam-1.1-standalone.jar`, **381,733 bytes, SHA-256
`C85D464C5EEBAF8449BE631A9711D4A0642B6304D445EDB744264A9C5E909747`** (byte-identical backup kept
at `target/Starbeam-1.1-standalone.C85D464C.jar`; the final reruns used this copy). Shaded: engine
(final Path B + fast-negation + A+ incremental-block fix) + core + bridge + standalone;
`Main-Class: dev.starbeam.standalone.StandaloneMain`; contains `ExtremeBench`/`R512Torus`/`PageBlocks`
and no `org/bukkit`/`io/papermc` classes. Built from **SealEngine.java 19:21:11, 181,346 B,
SHA-256 `31E585687CEB82BD69CDE2E840C839E3CF665F5AB06F458DFB472CE5CC91D206`** (+ `PageBlocks.java`).
This supersedes the pre-A+-fix snapshots `FFE82EAB…` (19:00:25) and `BFC37F78…` (19:17:40). All
CSV/MD numbers and logs in `results/` were produced by the `C85D464C…` jar 19:32–19:37 (only
`full-test-final2.log` is the earlier pre-fix 171-test log, kept as history; the final-engine test
evidence is engine-opt's 172-test run below). Do not re-run `mvn package` if you need this exact
hash — jar entry timestamps change the SHA on every build. CLI options are listed by
`java -jar ... help`. A scripted example lives in `examples/scenario.txt` (verified: 0 errors).

Final verification (A+-fixed engine `31E58568…`): lead's clean package at 19:31:24 exit 0;
engine-opt's main-repo **`mvn -o test` → 172 tests, 0 failures** (core 9, reference 12, engine 107
incl. new A+ ownership test, bridge 20, standalone 20 incl. 5 `R512TorusTest`, paper 4). On the
final `C85D464C…` jar: `smoke` → **SMOKE PASS: 38 passed, 0 failed** (`results/smoke-final.log`);
`bench` (19:32:07), `geometries --toggles 10` (179 rows, 0 errors, 17/17 OK, 19:34:04) and
`extreme --world both` (6 stages × 2 variants, all verify/oracle/sample = 1, 19:34:38–19:35:43)
all exit 0 and are under `results/`. Paper `Starbeam-1.1.jar` (lead's final build: 395,288 B,
19:31:24, SHA-256 `F910CD9EA8AD80F20DCD57CA6A4016E6BCE6383ABF1C9F6CDD76A8173C33DEF4`) contains
the bridge classes and its 4 tests pass. The machine remained shared with other agents during the
final reruns (bench-expand/paper-stress finishing their own matrices): absolute timings are noisy —
notably the final geometry pass shows a ~15 ms `toggle_baseline` p50 plateau for several geometries
(engine time stays 2–100 ms total) and a shell200 batch that hit the default 30 s await timeout
(`engine_ms=0` in that row; see below) — compare within-run/structural differences, not cross-run
deltas.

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

Fast snapshots are self-contained (raw map pages + complete A/group/block layout, no
`rebuildIndexFromMap` on cold load): `savefast [dir] [region]` writes the hot raw
`<regionId>.sbsnap` non-destructively (region stays loaded/quiescent; a user pause and queued or
pending edits are preserved); `savefastdual [dir] [region]` writes both the hot `.sbsnap` and its
gzip archive `.sbsnap.gz` in one worker-freeze window (staged, rollback-safe commit);
`loadfast [dir] [region]` cold-loads the hot file, or falls back to `.sbsnap.gz` when the hot file
has been deleted (the engine auto-detects gzip); `unload [region]` is pure release (close runtime,
drop engine/map references; no save, no disk write, virtual world kept). The two snapshot forms are
directly interchangeable: `FastSnapshot.gunzipFile(gz, raw)` reproduces the raw `.sbsnap`
byte-for-byte and `FastSnapshot.gzipFile(raw, gz)` builds the archive. `.sbsnap` is the immediate
cold-load artifact; `.sbsnap.gz` is the compact archive form (typically ~1–13% of raw for these
shapes). Legacy `groups.tsv` + `world.sbm` archives remain supported (`save`/`load`), and
FastSnapshot ↔ SBM v2 + GroupArchive v2 conversion is covered by the engine `FastSnapshotTest`.

### Virtual world and geometry catalogue

`VirtualWorld` is a dense classification grid (one `BitSet` per Y layer; supports the full
1024³ maximum; sparse exceptions stay sparse). Two storage conventions share the same exception
bitset: **passable-default** (normal rooms/benchmarks, and the R512 open-world primary: a bit marks
a barrier — for open-world R512 only the 524,544-cell 1-cell shell is a barrier) and
**barrier-default** (`VirtualWorld.barrierCube`, used for the R512 solid-rock contrast: a bit marks
a passable A exception — a 1024³ world with ~9.69M A cells only allocates the 64 Y layers that
contain A, ≈8 MB). The region baseline scans
`forEachException`, so neither convention ever walks all 1024³ cells. For a barrier-default map,
`StandaloneRegion.buildBaseline` calls `BinaryStarMap.rebuildSummariesFromPages()` once after
carving passable cells: a fresh ALL_BARRIER map has sentinel X-line barrier summaries
(`min=1024, max=-1`) that `setBarrier(false)` does not shrink, so `rebuildIndexFromMap()` would
otherwise find no star-closed candidates and report A=0 (reproduced and fixed in
`R512TorusTest.barrierDefaultVirtualWorld...`).

`GeometryCatalog` reproduces the 17 standard benchmark-suite geometries in domain coordinates
(box5/8/10/12/16/18/32, shell64/128/200, hall_x/y/z, sphere9, utube, net4, dumbbell) from
`benchmark-suite/harness/src/main/java/bench/Geometry.java` and self-checks the published
barrier/interior/topSkin counts on every run. The new user shapes **grape / square-ring /
circular-ring / sphere(D16–200)** are covered by benchmark-suite `Round2Bench` (bench-expand) and
are not duplicated here; R512 is exposed separately via `extreme` (below), not in the 17-geometry
CSV.

## Benchmarks

All numbers are **in-process wall time** for the pure-Java host; they exclude Bukkit scheduler,
event dispatch, chunk/world access, plugin command/network cost (compare with Paper coupled numbers
with that in mind). Output: human table + CSV. **Final measurements** are from the frozen
**A+-fixed** engine (`SealEngine.java` 19:21:11, SHA-256 `31E58568…D206`) and final jar
`C85D464C…9747` (19:31:21), run 2026-12-21 19:32–19:37 on the 16-logical-CPU Windows 11 / Zulu
21.0.4 machine, default JVM heap (4 GB). The machine was still shared with other agents finishing
their matrices: the `bench` pass was clean; for `geometries` the default-timeout first pass at
19:34 hit stalls and a shell200 `WAIT_TIMEOUT` (30 s) artifact, so the **clean 19:37:05 rerun with
`--timeout-ms 180000`** is the published `standalone-geometries.csv` (`--timeout-ms` only extends
the await; no engine parameter). Re-run on a quiet machine for final performance claims.
Version 1.1 throughout.

### `bench` (one region, centred room, default config: small 64³ room9 toggles100; large 256³ room17 toggles300)

`starbeam-standalone/results/standalone-bench.csv` (25 rows). Highlights (ms):

| scope | phase | ops | total_ms | p50_ms | p95_ms | engine_ms | batches |
|---|---|---|---:|---:|---:|---:|---:|
| small (64³) | boot/baseline | – | 0.87 | – | – | – | – |
| small | build_batch (386 toggles → A=343, 1 group, SEALED) | 1 | 7.73 | – | – | 4.76 | 1 |
| small | build_step (per block) | 386 | 59.48 | 0.120 | 0.261 | 18.82 | 386 |
| small | destroy_step (per block) | 386 | 38.81 | 0.056 | 0.391 | 18.26 | 386 |
| small | direct_toggle (break+place via `setBlock`) | 200 | 39.19 | 0.187 | 0.377 | 24.54 | 200 |
| small | bridge_toggle_baseline (event+flush+drain each) | 200 | 278.56 | 1.437 | 2.073 | 31.08 | 200 |
| small | bridge_toggle_coalesced (worker held; 201 events → 2 batches) | 201 | 2.77 | – | – | – | 2 |
| small | query (`tryCurrent`, Current SEALED) | 2000 | 4.52 | 0.001 | 0.004 | – | – |
| small | verify (engine.verify + oracle partition) | 1 | 1.34 | – | – | – | – |
| small | archive_save / archive_load | 2 | 86.63 / 113.94 | – | – | – | – |
| large (256³) | boot/baseline | – | 4.64 | – | – | – | – |
| large | build_batch (1538 toggles → A=3375, 1 group, SEALED) | 1 | 13.68 | – | – | 7.89 | 1 |
| large | build_step | 1538 | 130.61 | 0.070 | 0.133 | 28.76 | 1538 |
| large | destroy_step | 1538 | 193.86 | 0.077 | 0.332 | 89.99 | 1538 |
| large | direct_toggle | 600 | 120.33 | 0.144 | 0.514 | 75.34 | 600 |
| large | bridge_toggle_baseline | 600 | 834.75 | 1.236 | 2.255 | 98.42 | 600 |
| large | bridge_toggle_coalesced (601 events → 2 batches) | 601 | 1.37 | – | – | – | 2 |
| large | query | 2000 | 0.93 | <0.001 | 0.001 | – | – |
| large | verify | 1 | 12.50 | – | – | – | – |
| large | archive_save / archive_load | 2 | 21.84 / 381.62 | – | – | – | – |

Reading: in-process single-event bridge latency is ~1.24–1.44 ms p50 (dominated by two tick
boundaries + draining the worker), direct toggles ~0.14–0.19 ms p50; a coalesced burst of 201/601
events over the same cells closes in ~1.4–2.8 ms with 2 accepted batches (priming + final diff)
and `coalescedSubmits=1`, `duplicates=100/300`, `peakPending=100/300`. `drain()` paces tick
boundaries with a short sleep so the backoff is exercised a realistic number of times (not
thousands of no-op ticks); it is a convenience driver, not a 20-TPS wall-clock simulator. The
archive files (`groups.tsv`+`world.sbm`) are tiny for these rooms; `archive_load` includes
re-deriving the virtual world from the loaded map.

### `geometries` (17 standard geometries, `--toggles 10`, `--query-ops 1000`)

`starbeam-standalone/results/standalone-geometries.csv` (179 rows, 0 errors): one row per
geometry/phase with columns
`geometry,phase,ops,total_ms,ops_per_s,p50_ms,p95_ms,p99_ms,max_ms,engine_ms,batches,toggles,a_cells,groups,sealed,verify_ok,note`.
Phases: `boot`, optional `build_step` (barrier ≤ 20k cells), `destroy_batch`, `build_batch`,
`verify` (interior ≤ 500k; shell128/200 have `verify_ok=-1`), `query`, `toggle_baseline`
(10 cycles = 20 event ops, each flushed next tick + drained), `toggle_coalesced` (worker held,
20 events + 1 prime → 2 batches), `archive_save`, `archive_load`, `destroy_final`.

`build_batch` (one direct batch of all baseline barrier cells; `A`, `groups`, `sealed` all match
the benchmark-suite table). The separate `verify` phase reports `verify_ok=1` for all geometries
except shell128/200, which are skipped (`verify_ok=-1`; interior > 500k) — on earlier rows the
`verify_ok` column is `-1` until that phase has run:

| geometry | barrier cells | total_ms | engine_ms | A | groups |
|---|---:|---:|---:|---:|---:|
| box5 | 150 | 1.13 | 0.88 | 125 | 1 |
| box8 | 384 | 3.31 | 2.92 | 512 | 1 |
| box10 | 600 | 3.13 | 2.59 | 1000 | 1 |
| box12 | 864 | 3.79 | 2.85 | 1728 | 1 |
| box16 | 1536 | 6.53 | 5.56 | 4096 | 1 |
| box18 | 1944 | 17.16 | 14.65 | 5832 | 1 |
| box32 | 6144 | 199.92 | 188.90 | 32768 | 1 |
| shell64 | 23064 | 1268.25 | 1254.33 | 238328 | 1 |
| shell128 | 95256 | 3550.24 | 3529.18 | 2000376 | 1 |
| shell200 | 235224 | 13483.42 | 13425.57 | 7762392 | 1 |
| hall_x / y / z | 1862 | 1.95 / 1.93 / 2.00 | 1.77 / 1.78 / 1.79 | 3087 | 1 |
| sphere9 | 918 | 5.05 | 4.88 | 3071 | 1 |
| utube | 912 | 2.54 | 2.27 | 675 | 1 |
| net4 | 2208 | 10.66 | 5.26 | 2808 | 1 |
| dumbbell | 1199 | 2.20 | 2.02 | 1784 | 2 |

`toggle_baseline` (20 event ops: topSkin[c%N] break+place, no backlog): clean across all shapes —
total 26.3–56.5 ms per geometry, p50 1.02–2.44 ms, p95 2.0–5.6 ms, engine time 1.3–35.6 ms total;
`batches=20`, baseline state restored, `sealed=1`, `verify_ok=1` where run (`shell128`/`shell200`
verify skipped, interior > 500k). `shell128` p50 2.05 / p95 4.41 ms; `shell200` p50 2.44 / p95
4.76 ms. `toggle_coalesced`: 21 events → 2 batches, 1.94–11.73 ms total, baseline restored,
sealed. Full per-geometry rows are in `results/standalone-geometries.csv`. `shell200` is the heavy
case (40.1 s total run; build_batch 13.48 s; archive/verify skipped as noted). This is the
**19:37:05 rerun** (`--toggles 10 --timeout-ms 180000`) on the A+-fixed jar: the first pass at
19:34:04 with the default 30 s await had hit shared-machine stalls (a ~15 ms toggle p50 plateau
for several shapes) and a shell200 `WAIT_TIMEOUT` artifact (`engine_ms=0` in that pass); the rerun
is clean and is what the README/CSV cite. Still a single run on a shared 16-CPU box — re-run quiet
for final performance claims.

### R512 torus extreme (`extreme`, standalone-only; 1024³, tube radius 32, outer radius 512) — open-world primary + solid-rock contrast

Files: `results/r512-extreme.md` (combined main report: both representations + full tables),
`results/r512-openworld-extreme.csv/.md` (**PRIMARY**, open-world thin shell),
`results/r512-solidrock-extreme.csv/.md` (contrast, solid rock), `results/r512-extreme.csv` (copy
of the open-world primary CSV), `results/r512-extreme.log` (console). Run:
`java -Xmx4g -jar Starbeam-1.1-standalone.jar extreme --world both --samples 20000 --out
results/r512-openworld-extreme.csv --md results/r512-extreme.md --solid-out
results/r512-solidrock-extreme.csv --solid-md results/r512-solidrock-extreme.md [--provenance …]`
(`--world open|solid|both`, default both; no Minecraft/Paper involved).

> **2026-12-24 update — tube radius 32 / centreline 479 / false-split / R512³.**
> The R512 geometry now uses **R=479, r=32** (outer radius 512 = 479+32+1); the `extreme` stage list
> adds `false_split_wall`/`restore_wall` (outer z=511 cross-section only, 3,228 cells → one group,
> `splits=0`). A new `extreme-cube` command runs the R512³ shape (three orthogonal tori, 6
> intersections, **28,016,376 A** cells, barrier-default solid rock; analytic 1-cell shell
> 1,483,392 for reference). Current exact counts:
> **A=9,689,320**, shell=**524,544**, two-cut `z=511`=**6,456** (3,228 inner + 3,228 outer), post-cut
> groups **[4,838,203, 4,844,660]** with the single A− active. **The measured tables and timing
> analysis below are the historical r=16 run (jar `C85D464C…`, engine `31E58568…`,
> 19:34:38–19:35:43); an r=32 rerun is still pending — do not mix those timings with the new
> geometry.** `R512TorusTest` now has 7 tests (including a 48³ real-engine ring that verifies the
> false-split wall and true two-section cut); `R512TripleTorusTest` has 2 analytic tests.

**Geometry convention (current: tube radius 32, outer radius 512).** Full `1024^3` domain, cell centres at integer
coordinates, continuous centre `(511.5, 511.5, 511.5)`. Ring in the XZ plane at `y=511.5`;
**centreline radius 479**, circular tube **radius 32**; cell is A iff
`(sqrt((x-511.5)^2+(z-511.5)^2) - 479)^2 + (y-511.5)^2 <= 32^2`. A radial extent 447..511
(cell-centre rho 447.006..510.996); with the 1-cell shell the outer radius is **512**. **Interpretation
note:** if “大环半径 512” were the *centreline* radius with tube 32, the tube would span radial
480..544; at x=1023 (rho=511.5) the radial offset would be -0.5, so that domain-boundary cell
would be A and the outer 1-cell shell would be lost. We therefore use the **outer-radius-512**
convention (479 + 32 + 1); R=480 would already put A on the boundary.

**Two world representations, same torus A set:**
- **Open-world / thin shell — PRIMARY.** World passable by default (open air); barrier only in the
  1-cell-thick shell = the **524,544** non-A cells 6-adjacent to A (`isShell`); the other
  **1,063,527,960** cells are passable open air. This matches Paper/V11Bench real builds: open air
  around a thin-walled ring room. Open-air non-A cells are not star-closed; engine A is exactly the
  torus (checked by uniform sampling and explicit open-air/hole probes).
- **Solid rock / barrier-default — CONTRAST.** World barrier by default; only torus A passable, so
  **1,064,052,504** barrier cells (“a ring carved inside solid rock”). This was the first R512
  convention; its baseline is dominated by barrier density / engine candidate scanning rather
  than the ring algorithm, so it is kept as a contrast only.

**Counts (current r=32).** A = **9,689,320** cells (two independent enumerations, matches world
exception counts); **false-split wall** = outer z=511 cross-section only (`x>512`) = **3,228** cells:
blocking it leaves A=9,686,092, **one group**, `splits=0` (the two sides connect around the other
side of the ring); cut = every A cell on plane `z=511`: **6,456** cells = two tube cross-sections
(3,228 at the inner crossing x≈32.5, x=1..64; 3,228 at the outer crossing x≈990.5, x=959..1022).
Cutting severs the tube at two cross-sections → two sealed arcs; with the single A− active the
sorted sizes are **[4,838,203, 4,844,660]** (sum 9,682,863 = A − 1 single − 6,456 cut); restoring the
slab merges them into one group of 9,689,319; healing the single cell `(1006,511,510)` returns to
9,689,320. Source/query cell `(511,511,1006)`. The optional “one-cell bridge” near-split blocks all
z=511 A cells except `(34,511,511)` (6,455 cells) → A=9,682,865, still one group, `splits=0`.

**Historical r=16 run (engine `31E58568…`, jar `C85D464C…`, `-Xmx4g`, shared machine, 19:34:38–19:35:43); kept for reference only — re-run pending for r=32:**

| stage | ops | total_ms | engine_ms | verify_ms | A | groups | group sizes | open/ver/orc/samp | heap MB |
|---|---:|---:|---:|---:|---:|---:|---|---|---:|
| **open-world** baseline (full rebuild) | 0 | **1,215.95** | – | 2,489 | 2,506,256 | 1 | [2506256] | 1/1/1 | 115 |
| open single_a_minus | 1 | 20.95 | 8.12 | 3,935 | 2,506,255 | 1 | [2506255] | 1/1/1 | 115 |
| open cut_two_sections | 1,624 | 281.48 | 269.16 | 3,146 | 2,504,631 | 2 | [1251503, 1253128] | 1/1/1 | 115 |
| open restore_cuts (merge) | 1,624 | 37.60 | 28.39 | 3,496 | 2,506,255 | 1 | [2506255] | 1/1/1 | 115 |
| open heal_single | 1 | 0.56 | 0.21 | 4,157 | 2,506,256 | 1 | [2506256] | 1/1/1 | 115 |
| open resync_full | 0 | **2,657.66** | – | 3,225 | 2,506,256 | 1 | [2506256] | 1/1/1 | 115 |
| **solid-rock** baseline (full rebuild) | 0 | **38,152.55** | – | 1,518 | 2,506,256 | 1 | [2506256] | 1/1/1 | 115 |
| solid single_a_minus | 1 | 0.54 | 0.29 | 1,649 | 2,506,255 | 1 | [2506255] | 1/1/1 | 115 |
| solid cut_two_sections | 1,624 | 221.40 | 218.30 | 3,042 | 2,504,631 | 2 | [1251503, 1253128] | 1/1/1 | 115 |
| solid restore_cuts (merge) | 1,624 | 21.52 | 16.35 | 1,553 | 2,506,255 | 1 | [2506255] | 1/1/1 | 115 |
| solid heal_single | 1 | 0.47 | 0.11 | 1,726 | 2,506,256 | 1 | [2506256] | 1/1/1 | 115 |
| solid resync_full | 0 | **14,153.77** | – | 1,408 | 2,506,256 | 1 | [2506256] | 1/1/1 | 115 |

`open/ver/orc/samp` = openGroups=0 / verifyOk / oraclePartitionEqual / sampleOk; all groups
`!isOpen`, source query `Current SEALED` with expected group size. Open-world total run 27,008 ms
(heap 114–115 MB live, max 4,096 MB); solid-rock total 64,968 ms. `worldBuildMs` = 360 ms (open:
analytic torus + shell into a passable-default world) / 285 ms (solid: barrier-default world + A).

**Baseline difference (the point of the two variants).** Open-world baseline **1,215.95 ms** vs
solid-rock **38,152.55 ms** — **≈31× lower**, because the solid world forces the engine's baseline
index rebuild across an almost-all-barrier 1024³ map: breakdown open `mapCarveMs=37.15`,
`summariesMs=0`, `engineRebuildIndexMs=1,165.45`, `runtimeStart=7.16`; solid `mapCarveMs=154.73`,
`summariesMs=1,166.75`, `engineRebuildIndexMs=36,830.60`, `runtimeStart=0.42`. `resync_full`: open
**2,657.66 ms** (`mapCarveMs=44.84`, `engineRebuildIndexMs=2,612.28`) vs solid **14,153.77 ms**
(`mapCarveMs=84.98`, `summariesMs=634.39`, `engineRebuildIndexMs=13,434.27`) — ≈5.3× lower for
open-world. Ring edit costs are the same order in both: cut 1,624 cells 269 ms engine / 281 ms
wall (open) and 218 / 221 ms (solid); restore/merge 28.4 / 37.6 ms (open) and 16.4 / 21.5 ms
(solid); heal single 0.21 ms (open) / 0.11 ms (solid) engine; single A− 8.1 ms (open) vs 0.29 ms
(solid) engine (20.95 vs 0.54 ms wall — small operations are noisy on the shared box, recorded as
measured). `resync_full` > baseline for open-world (2.66 s vs 1.22 s) while for solid-rock the
resync (14.15 s) came out ~2.7× faster than the initial baseline (38.15 s) — recorded as measured
(engine state/JIT/GC/shared load); do not hide these asymmetries if comparing recovery cost.

**Independent validation at every stage (both variants; `--samples 20000`, seed 42):**
(a) `engine.aCount()` = formula count minus stage edits; (b) `activeGroups()` and every `sizeOf(g)`
= expected sizes (arc sizes after cut); (c) all groups `!isOpen`, source query `Current SEALED`
with expected size; (d) `SealEngine.verify()` OK **and** `currentPartition == oraclePartition`;
(e) formula sampling: 20,000 uniform domain cells + 20,000 reservoir A cells (each also pure-formula
star-closed: every axis ray must reach a barrier — shell/stage barrier in open-world, any non-A
cell in solid) + 18 explicit probe cells (single/cut/domain edge/hole/open air) + cut-plane cells
(all 1,624 when cut, 64 sampled otherwise); **60,148 checks per ordinary stage, 63,244 in the cut
stage, 0 mismatches** in `isA` **and** barrier classification, for both variants.
`R512TorusTest` (5 tests, ~0.8 s) reruns the formula counts/cut arcs/shell counts/star-closure
sampling and small real-engine instances of both the barrier-default baseline and the open-world
(thin-shell + open-air) baseline. `verify` costs ~1.4–4.2 s per stage and is reported separately
from edit/rebuild times.

**Caveats.** Standalone-only; single run on a shared 16-CPU machine (other agents active); treat
absolute times as order-of-magnitude (the open-vs-solid baseline gap is structural: 524,544 vs
1,064,052,504 barrier cells, not noise). R512 does not use archives (a 9.69M-A group archive would
be huge); group archive/`.sbm` paths remain covered by the other benchmarks/tests. Grape /
square-ring / circular-ring / sphere(D16–200) are bench-expand `Round2Bench` shapes and are not
duplicated in standalone.

**Bounded r=32 validation runs (2026-12-24, shared 16-CPU machine, temp outputs; not the final
20k-sample/full-resync runs):** `extreme --world open --samples 2000 --no-resync` at `-Xmx4g`
(jar `54AB0FE4…`) completed 7 stages in **37.14 s**: baseline 1.62 s (verify 5.32 s),
`false_split_wall` 267 ms (engine 257 ms) → A=9,686,092, **1 group, splits=0**, verify/oracle/sample
OK; `restore_wall` 13.85 ms; `single_a_minus` 0.68 ms; `cut_two_sections` 69.05 ms (engine
66.34 ms) → A=9,682,863, **2 groups [4,838,203, 4,844,660], splits=1**; `restore_cuts` 29.44 ms;
`heal_single` 0.56 ms; live heap 261–262 MB. `extreme-cube --samples 200 --no-resync` at `-Xmx5g`
(barrier-default solid rock; jar `4721F879…`) completed 7 stages in **129.17 s**: baseline 24.27 s
(verify 14.45 s), `junction_false_split` 2.78 s (engine 2.63 s) → A=27,665,847, **1 group,
splits=0**, `cut_plane_z511` 1.42 s (engine 1.35 s) → A=27,823,795, **2 groups
[13,815,608, 14,008,187], splits=1**; live heap 778–803 MB; all verify/oracle/sample=1. An
open-world thin-shell attempt on R512³ gave baseline A=39,167,712 (vs union 28,016,376), which is
why the cube benchmark uses barrier-default solid rock (see below).

### R512³ extreme-cube (`extreme-cube` / `r512-cube`, standalone-only; 1024³, tube radius 32, barrier-default solid rock)

`extreme-cube` runs three orthogonal tori (XY, XZ, YZ planes) with the same centre `(511.5, 511.5,
511.5)`, `R=479`, `r=32`, in the full `1024^3` domain. Equal radii are forced by wanting pairwise
centreline intersections at a common centre; the six centreline crossings are `(c±R,c,c)`,
`(c,c±R,c)`, `(c,c,c±R)`. Exact counts (analytic enumeration + independent BFS, `R512TripleTorusTest`):

- each torus A = 9,689,320; pairwise overlap = **350,528** cells each (mask 3/5/6); **triple overlap = 0**;
  union **A = 28,016,376** = 3×9,689,320 − 3×350,528; open-world 1-cell shell = **1,483,392**;
  baseline one sealed group. **World representation: barrier-default solid rock** (passable exceptions
  exactly equal to A, so engine A = union A = 28,016,376; all 1,045,725,448 non-A cells are barrier).
  In a passable-default thin-shell world the engine's A would be 39,167,712 (28,016,376 union +
  11,151,336 extra star-closed open-air cells between the orthogonal tori), so solid rock is required
  to keep the requested 28,016,376 A and the junction/cut expectations exact.
- `z=511` cut cells = **192,580** (XY-only 179,668 + XY∩XZ 6,456 + XY∩YZ 6,456; all belong to T_XY);
  blocking them → A=27,823,795 with single A− active, **2 groups [13,815,608, 14,008,187]**, `splits=1`.
- source/query `(850,850,520)`, single A− `(850,850,521)` (both XY-only, z>511).
- **junction false-split:** removing all `XY∩XZ` overlap cells (350,528) removes one edge of the K3
  link graph; the union remains **1 group** (`splits=0`) via YZ. Restore → one group.
- optional deep probes (not run by default): remove all pairwise-overlap cells (1,051,584) → 12 equal
  groups of 2,247,066; isolate XY (701,056 cells) → 6 groups (4×2,247,066 + 2×9,163,528).

Run: `java -Xmx6g -jar Starbeam-1.1-standalone.jar extreme-cube --out results/r512-cube-extreme.csv
--md results/r512-cube-extreme.md [--samples 20000 --timeout-ms 600000]`. Barrier-default solid rock
only (deep probes intentionally not run by default). Stages: baseline → single A− →
junction_false_split → restore_junction → cut_plane_z511 → restore_cut → heal_single → resync_full.
Full run time is expected to be several minutes (not yet measured); unit tests cover the exact
counts and the ring false-split/true-split engine path at 48³.
