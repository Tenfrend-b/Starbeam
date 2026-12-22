[简体中文](REPORT.zh-CN.md) | **English**

# Starbeam 1.1 — Paper live high-load stress, missing-shape coverage, fast-negation / Path-B and coupled-vs-standalone report

- **Date / timezone**: 2026-12-21, Asia/Shanghai (timestamps local).
- **Owner**: `paper-stress` subagent (lead: root). Working directory `starbeam-project/benchmark-suite`.
- **Server copy (new, owned)**: `servers/paper-stress/**` — copied clean from `servers/paper-starbeam` (no old world, logs or Starbeam data). Game port **25580**, RCON **25579**, password `<redacted-local-test-password>`. `servers/paper-starbeam` was only read/copied, never modified.
- **Outputs**: `results/v1.1/stress-live/**` (this report, `csv/`, `logs/`, `scripts/`, `bridge-src/`, `standalone/`, `final-Aplusfix-3A9582/`, `pre-Aplusfix-19-00/`, `smoke-current-jar/`, `dryrun-candidate-8065/`).
- **No commits; no edits to `starbeam` source/docs/pom.** Engine/plugin/standalone artifacts were built by `engine-opt` / `standalone-core` / `lead`; this agent only installed the final jars into its own server copy and ran them.

## 0. TL;DR

**Final engine = A+-fixed Path B + fastNegation + stream (SealEngine SHA `31E58568…D206`, 172 tests green).** Tested live on **Paper 1.20.1 / JDK 17 with a 2 GB heap** on the owned server copy, fresh flat world, geometry-JSON-exact 17-shape bridge `SBStress`, RCON monitor + per-tick monitor + independent oracles.

| # | What | Result on final engine (`3A958206…`, 19:31:24 jar) |
|---|---|---|
| 1 | `bench all` (17 shapes × baseline + 6 open/close toggles + batch K=256 + dumbbell plug ×5 + clear) | **17/17 shapes OK, 282 rows, 0 `ok=false`**; baseline: small rooms 15–47 ms total, box32 107 ms, shell64 774 ms, shell128 5,541 ms, shell200 24,370 ms; clear: shell64 708 ms, shell128 5,213 ms, shell200 19,407 ms; single toggle waits ≈15 ms (monitor at 10 Hz; 2–3 ms in unmonitored `step`); batch K=256 waits 15–93 ms |
| 2 | incremental `step` (build one layer/op, wait each; destroy in reverse) | **17/17 build SEALED with expected groups/A, destroy empty; 1,208 layer ops total**; shell64 build 437 ms / destroy 434 ms (max wait 221/77 ms); shell128 3,315 / 3,017 ms (max 2,526/1,940 ms); shell200 13,577 / 9,035 ms (max 11,754/6,977 ms — closing/opening the 7.76M-cell group); dumbbell goes 1→2 groups and back to empty |
| 3 | `kbatch` K sweep, wait each op (top-face K cells open → close) | shell128 K=256/512/1024/2048: open 60.6/31.2/81.7/174.3 ms, close 18.1/40.7/96.0/232.3 ms; shell200: open 153.7/71.3/147.9/329.5 ms, close 33.9/78.3/179.2/484.1 ms; **every op oracle-OK** |
| 4 | `heavy` = repeated waiting heavy ops, 90 s each | **shell128 K=512: 602 ops**; open p50 66.1 ms (mean 63.4, p95 89.5, max 126.6), close p50 52.3 ms (mean 53.4, p95 72.7, max 102.9); **shell200 K=1024: 204 ops, every one >123 ms**; open p50 275.2 (mean 311.9, p95 655.5, max 722.3), close p50 267.2 (mean 318.6, p95 594.9, max 637.7); oracle OK after every op (604/604 rows) |
| 5 | `flood` = 180 s of **every-tick** toggling 512 top cells on shell200, no waiting | **3,617 ops / 1,851,904 edits in 180.03 s (≈20 ops/s, TPS min 19.7)**; **pending max 39,203; queue always 0/1024; accepted +25 batches (2,762→2,789); coalescedSubmits +24; deferredTicks +7,229; duplicates +1,069,741; slowEpisodes 23; maxDefer 19,344 ms**; drain 18,353 ms; final `A=1,854,072`, OPEN, 1 group — **top-face oracle OK**, then `repair` (29,840 holes) → SEALED `A=7,762,392` and `clear` → A=0 |
| 6 | `pauseflood` = pause runtime → 45 s every-tick edits K=256 → resume | paused-mid: **pending 39,203**, accepted 2,793/applied 2,792, `quiescent=false`, `backlog=true`, deferredTicks +1,816, duplicates +192,733, slowEpisodes; resume → **drain 2,499 ms** (one merged batch 1,362 ms + a 468 ms batch), queue 0, accepted==applied==2,794, final `A=7,163,244` OPEN 1 group — oracle OK; repair → SEALED; clear → A=0 |
| 7 | **long wall** (single-block interior wall, 1 barrier / tick, verify query after every block) | **shell64 host, 62×62 wall: 3,844 placements (192.3 s, wait p50 15.27 ms, max 61.05 ms only on the closing split) + 3,844 single-block removals (192.4 s, max 17.79 ms) — every block exact (SEALED, group_size = 234,484+k; 0 mismatches), auditdeep OK/MATCH.** shell128 126×126 started on A (1,154/15,876 blocks exact) and was stopped to install final B; not completed — shell64 wall + shell200 7.76M stress cover the long-wall requirement (§4.8) |
| 8 | watchdog / hang | **0 Paper watchdog thread dumps, 0 "Can't keep up", 0 shutdowns during the 28-case final-core run (19:33–19:48)**; `max-tick-time=60000` never approached: tick interval p50 47 ms in flood/heavy (TPS min 19.7 / 20.0) |
| 9 | correctness | plugin's independent top-face / wall oracles OK for every checked state; `/starbeam selftest` **8/8 PASS** on the empty world; `/starbeam auditdeep` → `verify=OK partitionVsBfsOracle=MATCH` on empty, on shell200 SEALED (7.76M A, 15.1 s async), on wall states and after clears; final world cleared to A=0/groups=0 |
| 10 | diagnostics after lead's fix | `SealEngine.statsLine()` was `synchronized` and blocked main-thread `/starbeam status` during shell200 applies (10–19 s → watchdog early warnings on the 19:00 jar). On `3A9582`: **status call p50 1.0 ms / p95 14.8 ms / p99 21.1 ms, only 4/2,552 calls >50 ms in the 180 s flood (max 1,115 ms)** while worker batches took 0.2–19.3 s; **0 watchdog dumps**. Residual: `/starbeam status` could still wait on the engine monitor while an async `auditdeep` held it (A probe: 2.8 s / 11.9 s waits, one 10 s early-warning). **Final B jar `F910CD9E…`** adds the audits-in-progress snapshot + audit ack: **ack in 4.5 ms, 280 status polls during the 13.94 s audit: p50 1.3 / p95 2.2 / max 5.9 ms, 0 watchdog, log `auditDeep: verify=OK partitionVsBfsOracle=MATCH`** (§4.9.2) |
| 11 | coupled vs standalone | standalone (final, same engine) is **10–30× faster on full build for tiny rooms** (engine only, no world/events/ticks) and comparable on big shells (shell200 13.48 s vs Paper wait 23.99 s); Paper single-cell toggle ≈ 15 ms (1 tick + bridge) vs standalone 1.0–2.4 ms; details §5 |

Two 1.1-engine versions were measured and are kept separate: **pre-A+-fix 19:00:30 jar `BED3C124…`** (archived under `pre-Aplusfix-19-00/`) and the **final A+-fixed jar `3A958206…`** (this report's main data, `final-Aplusfix-3A9582/` + `csv/`). The final **B jar `F910CD9EA8AD80F20DCD57CA6A4016E6BCE6383ABF1C9F6CDD76A8173C33DEF4`** (395,288 B, 19:55:01) differs from A **only in Paper diagnostics** (same engine bytes, SealEngine `31E58568…D206`); its short verification is in §4.9.2.

## 1. Environment, final artifacts, configuration

| Item | Value |
|---|---|
| OS / CPU / RAM | Windows 11 x64; shared 16-logical-CPU machine (other agents were building/running concurrently) |
| Java | `C:\Program Files\Java\jdk-17\bin\java.exe`, HotSpot 17.0.9+11-LTS-201 |
| Paper | `paper-1.20.1-196.jar` (42,330,582 B), git-Paper-196 (MC 1.20.1), offline, flat world, view-distance 4, simulation-distance 4, `max-tick-time=60000`, watchdog early-warning 10 s / every 5 s |
| JVM args | `-Xms1G -Xmx2G -jar paper-1.20.1-196.jar nogui` (same 2 GB heap as the 1.0 / 1.1 live-smoke runs) |
| **Final engine jar (A, main matrix)** | `starbeam-paper/target/Starbeam-1.1.jar` — **395,017 B, 19:31:24, SHA256 `3A958206015C0164AA7C3C6FFAB55A7FEC2119BB1515BC08674F5391D7BA9802`**; SealEngine.java SHA256 `31E585687CEB82BD69CDE2E840C839E3CF665F5AB06F458DFB472CE5CC91D206` (181,346 B); 172 tests green (engine 107, standalone 20, bridge 20, paper 4, core 9, reference 12). Installed file hash re-verified in the server (`plugins/Starbeam-1.1.jar`). |
| **Final B jar (diagnostics-only delta)** | **395,288 B, 19:55:01, SHA256 `F910CD9EA8AD80F20DCD57CA6A4016E6BCE6383ABF1C9F6CDD76A8173C33DEF4`**; engine & standalone bytes identical to A (SealEngine `31E58568…D206`); Paper diagnostics only: audits-in-progress snapshot (status/regions never wait for the engine lock during audit) + `/starbeam audit|auditdeep` immediate ack `cmd.audit.started`, async result logged (`auditDeep: verify=OK …`) and sent to the sender. |
| Earlier jars (references only) | 19:00:30 `BED3C124…` = Path B + fast-negation, **pre-A+-fix** (archived in `pre-Aplusfix-19-00/`); 18:42:52 `8065ECDB…` = fast-negation/stream, pre-Path-B, pre-A+-fix (dry run, `dryrun-candidate-8065/`); 13:40:34 `846359A1…` = same as `results/v1.1/live-smoke` (smoke only, `smoke-current-jar/`, `current-jar-reference-wall-shell64/`) |
| SBStress bridge | `plugins/SBStress.jar` — **44,612 B, SHA256 `2B71DFC8E593C7A662E393A3D98809131082B6CE84ACB6DCD2565977424E1DBD`** (final version, includes non-blocking `waitDrained` + `auditdeep` capture); source `bridge-src/SBStressPlugin.java`; compiled with JDK 17 against `paper-api-1.20.1` + the installed Starbeam jar. Earlier smoke/control used 42,665 B `F758BAB8…` / 42,6xx `976A563E…` (both only differ in drain polling & auditdeep command). |
| Starbeam config | `regions.mode=multi`, preload, region `bench` world `world` origin `(-8,-64,-8)` size `224×320×224`; `policy.mode=barrier-list`, `barrier-list=[GLASS, STONE]` (STONE added only so `/starbeam selftest`'s STONE rooms pass; flat-world baseline barrier cells = 0 either way); `test.center=(100,100,100)`; `runtime.queue-capacity=1024`; `runtime.coalesce-window-ms=250`; archive enabled; `debug.auto-audit=true` |
| World | freshly generated for the final run (`world/` deleted before start); all test geometries built by SBStress with `Block.setBlockData(data, false)` at world = region origin + design + per-shape offset |
| **Final standalone** | `Starbeam-1.1-standalone.jar` **381,733 B, 19:31:21, SHA256 `C85D464C5EEBAF8449BE631A9711D4A0642B6304D445EDB744264A9C5E909747`**; engine SealEngine `31E58568…D206` (same as final A/B); `standalone-geometries.csv` 19:37:05, 29,446 B, SHA256 `CA8744A59C2D270CDB7AE82697711E49B17C646A0D036196F3253D091628A9D3`, 179 rows, 17/17 OK, 0 errors; R512 extreme (open-world primary + solid-rock contrast) in `standalone/` (also see §5.4). |

The server was started/stopped only by `scripts/server_ctl.ps1` (authenticated RCON `stop` → graceful "Stopping server / All dimensions are saved / Closing Server", JVM exit verified). No Java server was left running between phases; the final one was stopped gracefully at the end (§9).

## 2. New bridge `SBStress` — geometry-exact workers, oracles and monitors

### 2.1 Why a new bridge

`SBBench.jar` only knows a fixed set of shapes, and its rooms use a full outer shell (barrier = all outer-layer cells, e.g. box5 = 218 barrier cells) that differs from the 17 benchmark geometries used by the kernel harness and the standalone CLI (skin-only barrier, e.g. box5 = 150). It also has no high-frequency, pause, wall, audit or per-tick monitoring commands. `SBStress` therefore re-implements the geometry definitions from `benchmark-suite/harness/src/main/java/bench/Geometry.java` exactly (design coordinates, skin = non-interior 6-neighbours of interior, barrier = skin ∪ plugs, top-facing skin = skin cells whose cell below is interior, ordered by xz distance to source; per-shape source from `geometries.json`) and adds the stress scenarios. `SBBench.jar` was removed from `servers/paper-stress`.

### 2.2 Geometry exactness

For every shape `(interior, barrier, plugs, topSkin, source, topCenter)` was checked against `geometries.json` / `Geometry.java`; `makeShape` throws on count mismatch. All 17 shapes were built and verified live. `world = (-8 + ox + x, -64 + oy + y, -8 + oz + z)` with `o = 3 − min(interior)` per axis; sources are region origin + domain source (e.g. shell200 `(93,37,93)`), matching `geometries.json`.

| shape | interior | barrier (skin+plugs) | topSkin | baseline groups / A / source group |
|---|---:|---:|---:|---|
| box5 | 125 | 150 | 25 | 1 / 125 / 125 |
| box8 | 512 | 384 | 64 | 1 / 512 / 512 |
| box10 | 1000 | 600 | 100 | 1 / 1000 / 1000 |
| box12 | 1728 | 864 | 144 | 1 / 1728 / 1728 |
| box16 | 4096 | 1536 | 256 | 1 / 4096 / 4096 |
| box18 | 5832 | 1944 | 324 | 1 / 5832 / 5832 |
| box32 | 32768 | 6144 | 1024 | 1 / 32768 / 32768 |
| hall_x | 3087 | 1862 | 441 | 1 / 3087 / 3087 |
| hall_y | 3087 | 1862 | 49 | 1 / 3087 / 3087 |
| hall_z | 3087 | 1862 | 441 | 1 / 3087 / 3087 |
| sphere9 | 3071 | 918 | 253 | 1 / 3071 / 3071 |
| utube | 675 | 912 | 153 | 1 / 675 / 675 |
| net4 | 2808 | 2208 | 504 | 1 / 2808 / 2808 |
| dumbbell | 1793 (1784 passable + 9 plugs) | 1199 | 275 | 2 / 1784 / 892 |
| shell64 | 238328 | 23064 | 3844 | 1 / 238328 / 238328 |
| shell128 | 2000376 | 95256 | 15876 | 1 / 2000376 / 2000376 |
| shell200 | 7762392 | 235224 | 39204 | 1 / 7762392 / 7762392 |

Notes: removing the 9 dumbbell plugs makes those cells passable & star-closed again, so the merged group is the full interior **1793** (checked live); the initial expectation 1784 was a bug in this harness (fixed). The 1.0 `SBBench` history uses a different (full-shell) shape family and is only a rough 1.0 reference (§6).

### 2.3 Commands (`/sbstress …`, RCON / console; worker thread never blocks main thread)

| command | what it does |
|---|---|
| `bench <all\|names> [cycles] [batchK]` | baseline build → `cycles`× topCenter open/close → batch open/restore of `min(batchK, topSkin)` → dumbbell plug merge/split (×min(cycles,5)) → clear; asserts A/groups/source group; any shape failure marks the run FAILED |
| `kbatch <shape> <k1,k2,...> [cycles]` | baseline then K-cell top-face open / close (K nearest top-skin cells, excluding the source column), waiting after each; records `lastApplyMs`, oracle check |
| `heavy <shape> <seconds> <k>` | baseline then repeated K-cell open→wait→close→wait cycles for `seconds`; records per-op wait/total and verifies the top-face oracle after every op |
| `flood <shape> <seconds> <k>` | baseline then a main-thread task toggles K top-skin cells **every tick** for `seconds` without waiting; worker drains, verifies oracle, writes summary; leaves the verified mixed state for auditdeep/repair |
| `pauseflood <shape> <seconds> <k>` | same, but `/starbeam runtime pause` before the loop and resume after it (+1.5 s paused observation); records paused-mid snapshot, resume time and drain |
| `wall <W> [host] [teardown]` | builds host box/shell then a 1-block-thick interior wall `W×W` at mid-x **one barrier block per operation** (wait revision; query source group size after every block; expected A=interior−k, source group SEALED); optional reverse one-block-at-a-time teardown; verifies final 2-group sizes |
| `step <shape> [axis\|auto] [wait\|burst]` | incremental build one geometry layer per op (auto axis: y for box/shell/sphere/hall_y, x for hall_x/utube/net4/dumbbell, z for hall_z), query each layer, verify final baseline state; destroy layer-by-layer in reverse, verify A=0; `burst` = one layer per tick, drain once |
| `auditdeep [label]` | dispatches the async `/starbeam auditdeep` via a proxy sender, waits for its result line, polls `/starbeam status` every 100 ms meanwhile (`auditdeep-status.csv`), writes `auditdeep.txt`, fails unless `verify=OK partitionVsBfsOracle=MATCH` |
| `repair <shape>` | re-closes all currently-AIR top-skin cells (bulk A+), waits for drain, verifies SEALED/A=interior |
| `clear` | removes all tracked barrier blocks, waits for drain, verifies A=0/groups=0 |
| `status` / `stop` | delegates `/starbeam status` / requests abort |

Edits happen on the main thread (`callSyncMethod` for paced ops; per-tick task for flood). `notifyBlocksChanged` is the documented external-plugin path (same `StarbeamListener`/`SyncCoalescer` as Bukkit events). `/starbeam runtime` is used for non-blocking status polling inside `waitDrained` (see §4.9); `/starbeam status` is used for full A/groups snapshots at quiescent checkpoints.

### 2.4 Independent oracles (not the engine's audit)

- **Top-face column oracle** (box/shell shapes; used by `kbatch`, `heavy`, `flood`, `pauseflood`): from the plugin's tracked world state of the top-skin grid, compute 2D 4-connected components of GLASS-top columns → expected A = Σ|comp|×height, per-component verdict (OPEN iff a 4-neighbour column is AIR) and size; compare `api.groups()` (verdict+size), `RegionInfo.airCount()`, and `query(source)` (verdict, a, groupSize). Open groups may still contain A: a hole around (not through) the source column isolates that column → `a=true`, `groupSize=height`; modelled exactly. An open group's `groups()` size equals its A size (confirmed).
- **Wall oracle**: before the closing block A=interior−k with one SEALED group; after it A=interior−wallCells, two SEALED groups of exactly `leftLayers×H×W` and `rightLayers×H×W`.
- **Engine's own oracle**: `/starbeam auditdeep` (`verify=OK partitionVsBfsOracle=MATCH`); `/starbeam selftest` (8 checks) on the empty world.
- **World tracking**: `worldGlass`/`worldStone` sets maintained per edit; `clear`/`repair` verify emptiness/closure, so lost or leftover edits cannot pass silently.

### 2.5 Monitoring

- **RCON monitor** (`scripts/monitor.py`, 0.5–10 Hz): `/starbeam status` → CSV with status/accepted/applied/queue/batches/overloads/resyncs/lastApplyMs/A/groups/quiescent/coalesce (pending/peak/enqueued/duplicates/flushes/deferredTicks/coalescedSubmits/rejectedAttempts/retriedKeys/discarded/slowEpisodes/maxDefer/avgDefer/backlog) + `call_ms`. A `/starbeam runtime` variant (`scripts/monitor_runtime.py`, `monitor_kind="runtime"`) was used for the pre-fix control run; on the fixed jar the status monitor itself is safe during worker batches (§4.9).
- **Tick monitor** (plugin, every tick): `tick.csv` = wall-clock tick interval, Paper `getCurrentTick()`, `getAverageTickTime()`, most recent tick time, TPS 1/5/15.
- **Paper log** (`logs/server-console-final.log`): searched for `has not responded`, `Can't keep up`, `Watching Server`, `Thread dump`, `Exception`, `ERROR`, `out of memory`, coalescing-window warnings. `max-tick-time=60000`.
- **RCON liveness**: monitor keeps sampling; every post command answers; a hang would be a TIMEOUT marker / missing responses.

### 2.6 Scripts (`scripts/`)

`server_ctl.ps1` (start/stop/status, copies jar + records SHA), `rcon_stop.py`, `rconlib.py` (Source RCON + status parser), `rcon_cli.py`, `monitor.py`, `monitor_runtime.py`, `run_matrix.py` (`smoke`, `quick`, `control-no-status`, `final-core`, `final-wall`, `final-wall-200`; starts monitor, sends case, waits DONE/FAILED, copies artifacts, runs post steps — `sbstress …` posts are awaited for DONE and their `auditdeep.txt` copied), `probe_audit_status.py`, `test_async_audit.py`, `analyze.py` (`--csv-dir`, writes `analysis-output*.txt` + `comparison-paper-vs-standalone.csv`).

## 3. Final-jar run protocol

| phase | jar | when | what |
|---|---|---|---|
| smoke / reference | 13:40:34 `846359A1…` | 18:20–18:39 | SBStress validation on the previous live-smoke jar: all 17 shapes bench, kbatch, heavy, flood 15 s, pause, steps, burst, wall box32 + shell64 62×62, plugin bug fixes (`NOTES-smoke-13-40-jar.md`, `smoke-current-jar/`, `current-jar-reference-wall-shell64/`) |
| dry run | 18:42:52 `8065ECDB…` | 18:44–18:45 | `bench all 3 256` in 44 s on the pre-Path-B candidate (`dryrun-candidate-8065/`) |
| **pre-A+-fix** | 19:00:30 `BED3C124…` | 19:02–19:22 | full 28-case `final-core` + `control-no-status` (runtime-monitor flood 120 s + heavy 60 s) + audit probe → archived `pre-Aplusfix-19-00/` |
| **final A** (this report's engine data) | **19:31:24 `3A958206…`** | **19:33:12–19:48:32** | fresh world; `preflight` (status, auditdeep, selftest, auditdeep) then 28 cases: bench-all → 17 steps → kbatch shell128/shell200 → heavy shell128 90 s K=512 → heavy shell200 90 s K=1024 → flood shell200 180 s K=512 → audit/repair/audit/clear → pauseflood shell200 45 s K=256 → audit/repair/audit/clear. All 28 DONE; `run-log-final.json`, `rcon-transcript-final.log`, `final-Aplusfix-3A9582/` |
| **final A — walls** | 19:31:24 `3A958206…` | 19:56–20:03 | fresh restart 19:53; `wall 62 shell64 teardown` (3,844 build + 3,844 teardown) → auditdeep OK → clear OK; `wall 126 shell128` started 20:02:51, reached 1,154/15,876 exact blocks, then stopped deliberately to install B (§4.8) |
| **final B verification** | **19:55:01 `F910CD9E…`** | 20:04:34–20:07:19 | installed B (sha verified in plugins/), fresh world; `probe_audit_status_B.py`: SEALED shell200 → `/starbeam auditdeep` ack 4.5 ms + 20 Hz `/starbeam status` poll (280 calls, max 5.9 ms) + log result 13.94 s OK/MATCH; `bench` subset (5 shapes), `step shell64`, `step dumbbell`, `selftest` 8/8, `sbstress auditdeep empty` — §4.9.2 |

Final A run timeline (wall clock): preflight 19:33:12–19:33:23; bench-all 19:33:23–19:34:53; steps 19:34:54–19:37:01; kbatch 19:37:01–19:37:29; heavy 19:37:30–19:41:07; flood 19:41:09–19:45:27; repair/audit/clear 19:45:27–19:46:18; pauseflood 19:46:19–19:47:44; repair/audit/clear 19:47:44–19:48:32. Case time sum 897.6 s. Only `/starbeam auditdeep` posts from 19:33–19:48 returned immediately (async; results not visible over RCON before B) — the audits ran in the background; their correctness is covered by the dedicated `sbstress auditdeep` probe (B) and by plugin oracles; post-fix auditdeep results are in §4.9.

## 4. Results — final A jar (`3A958206…`, SealEngine `31E58568…D206`)

### 4.1 `bench all` — all 17 shapes (cycles=6, batchK=256; monitor `/starbeam status` at 10 Hz)

282 rows, **0 `ok=false`**, 17/17 baseline/toggles/batch/clear verified; dumbbell plug open/close ×5 all `ok=true` (merged group 1,793 SEALED; split 2×892 SEALED; waits 14.7–16.2 ms). Baseline `A` and group counts matched the table in §2.2 for every shape. Times in ms:

| shape | base edit | base notify | base wait | base total | toggle open p50/p95/max | toggle close p50/p95/max | batchOpen wait | batchRestore wait | clear wait | base A |
|---|---:|---:|---:|---:|---|---|---:|---:|---:|---:|
| box5 | 2.96 | 2.56 | 26.19 | 31.71 | 14.96 / 15.43 / 15.43 | 15.13 / 15.52 / 15.52 | 14.84 | 14.97 | 30.02 | 125 |
| box8 | 2.04 | 0.41 | 12.93 | 15.38 | 14.79 / 16.03 / 16.03 | 14.92 / 16.83 / 16.83 | 14.80 | 14.69 | 13.66 | 512 |
| box10 | 3.74 | 0.47 | 25.24 | 29.46 | 15.03 / 15.43 / 15.43 | 14.88 / 16.29 / 16.29 | 15.51 | 14.48 | 11.25 | 1000 |
| box12 | 4.86 | 0.72 | 27.84 | 33.42 | 15.31 / 15.67 / 15.67 | 14.97 / 16.12 / 16.12 | 13.18 | 15.15 | 27.17 | 1728 |
| box16 | 7.59 | 1.86 | 21.69 | 31.14 | 15.04 / 15.59 / 15.59 | 15.22 / 15.40 / 15.40 | 29.90 | 15.71 | 42.58 | 4096 |
| box18 | 2.24 | 1.71 | 42.90 | 46.85 | 15.36 / 15.65 / 15.65 | 14.65 / 15.55 / 15.55 | 29.22 | 14.55 | 41.57 | 5832 |
| box32 | 12.42 | 4.48 | 90.49 | 107.39 | 14.89 / 16.25 / 16.25 | 15.16 / 15.71 / 15.71 | 30.14 | 46.31 | 106.09 | 32768 |
| hall_x | 2.73 | 0.70 | 27.99 | 31.42 | 14.94 / 15.50 / 15.50 | 15.28 / 16.82 / 16.82 | 14.41 | 8.41 | 29.40 | 3087 |
| hall_y | 1.80 | 0.32 | 13.37 | 15.49 | 9.05 / 16.20 / 16.20 | 15.25 / 15.64 / 15.64 | 4.75 | 15.06 | 28.93 | 3087 |
| hall_z | 2.11 | 0.21 | 12.76 | 15.08 | 15.38 / 15.72 / 15.72 | 15.03 / 17.02 / 17.02 | 15.10 | 15.51 | 28.09 | 3087 |
| sphere9 | 0.92 | 0.12 | 14.24 | 15.29 | 15.34 / 15.76 / 15.76 | 15.06 / 16.50 / 16.50 | 15.29 | 15.31 | 27.51 | 3071 |
| utube | 0.82 | 0.14 | 14.84 | 15.81 | 15.41 / 16.48 / 16.48 | 15.36 / 15.78 / 15.78 | 14.48 | 14.86 | 28.99 | 675 |
| net4 | 2.01 | 0.26 | 13.11 | 15.38 | 15.41 / 15.86 / 15.86 | 15.39 / 15.88 / 15.88 | 14.49 | 14.57 | 31.55 | 2808 |
| dumbbell | 1.05 | 0.19 | 13.78 | 15.01 | 14.95 / 15.87 / 15.87 | 15.33 / 15.71 / 15.71 | 14.84 | 14.99 | 14.69 | 1784 |
| shell64 | 29.63 | 4.66 | 740.14 | 774.43 | 15.30 / 15.41 / 15.41 | 15.63 / 16.15 / 16.15 | 29.73 | 30.23 | 708.34 | 238328 |
| shell128 | 177.11 | 17.31 | 5346.90 | 5541.32 | 15.19 / 16.26 / 16.26 | 15.06 / 16.38 / 16.38 | 43.66 | 61.70 | 5212.72 | 2000376 |
| shell200 | 358.87 | 23.07 | 23987.82 | 24369.76 | 14.48 / 22.23 / 22.23 | 14.86 / 17.32 / 17.32 | 74.59 | 92.87 | 19406.90 | 7762392 |

Observations: (a) with a 10 Hz RCON status monitor running, every single-block toggle lands on a tick boundary → ~15 ms wait for all shapes (unmonitored `step` layer ops measured 2.5–3 ms for many shapes; see §4.7); the standalone pure toggle is 1–2.4 ms (§5). (b) Batch K=256 costs 15–93 ms: still <100 ms on every shape; to get clearly >60 ms per operation on a large shell use K≥1024 (§4.2) or repeated heavy ops (§4.3). (c) Full baseline/clear of shell200 is ~24 s / ~19.4 s on this shared machine (see §6 for the pre-fix and candidate comparisons). (d) `clear` of shell64 708 ms and shell128 5,213 ms (single batch removing 23k / 95k barrier cells; A−/A+ teardown of all shadow columns).

### 4.2 `kbatch` K sweep (each op waits; oracle checked after each op)

`shell128`: every K 256…2048 on the 198×198-style top face around the source (source column excluded → a hole can isolate the source column: 2 OPEN groups, source group size = height 126; observed and oracle-expected).

| K | shell128 open wait ms | shell128 close wait ms | shell200 open wait ms | shell200 close wait ms |
|---:|---:|---:|---:|---:|
| 256 | 60.6 | 18.1 | 153.7 | 33.9 |
| 512 | 31.2 | 40.7 | 71.3 | 78.3 |
| 1024 | 81.7 | 96.0 | 147.9 | 179.2 |
| 2048 | 174.3 | 232.3 | 329.5 | 484.1 |

All lastApplyMs ≈ wait − 2–4 ms; oracle OK for all 16 ops. K=512/1024/2048 on shell200 and K=1024/2048 on shell128 give both open and close >60 ms; K=256 on shell200 has open 154 ms but close 34 ms.

### 4.3 `heavy` — sustained repeated >60 ms operations (paced; no external monitor)

`heavy shell128 90 512`: **301 cycles / 602 ops in 90 s** (3.34 cycles/s); baseline `A=2,000,376`; every op verified; final state SEALED A=2,000,376; oracle rows 603/603.

| phase | n | min | mean | p50 | p70 | p80 | p95 | p99 | max | >60 ms |
|---|---:|---:|---:|---:|---:|---:|---:|---:|---:|---:|
| open wait ms | 301 | 32.9 | 63.4 | 66.1 | 71.3 | 73.5 | 89.5 | 108.7 | 126.6 | 182/301 |
| close wait ms | 301 | 35.6 | 53.4 | 52.3 | 56.1 | 59.1 | 72.7 | 98.7 | 102.9 | 52/301 |
| open total ms | 301 | 35.7 | 66.5 | 69.8 | 74.2 | 77.1 | 93.3 | 111.5 | 129.2 | |
| close total ms | 301 | 37.4 | 54.3 | 52.9 | 57.3 | 60.2 | 75.0 | 102.3 | 104.9 | |

`heavy shell200 90 1024`: **102 cycles / 204 ops in 90 s**; baseline A=7,762,392; **every single op took 123.8–722.3 ms**; oracle rows 205/205; final SEALED.

| phase | n | min | mean | p50 | p70 | p80 | p95 | p99 | max | >60 ms |
|---|---:|---:|---:|---:|---:|---:|---:|---:|---:|---:|
| open wait ms | 102 | 123.8 | 311.9 | 275.2 | 346.1 | 403.5 | 655.5 | 682.3 | 722.3 | 102/102 |
| close wait ms | 102 | 156.2 | 318.6 | 267.2 | 338.8 | 398.3 | 594.9 | 635.8 | 637.7 | 102/102 |
| open total ms | 102 | 132.6 | 321.1 | 280.5 | 354.3 | 410.6 | 677.6 | 704.5 | 744.4 | |
| close total ms | 102 | 157.1 | 320.2 | 268.5 | 340.7 | 399.5 | 597.1 | 638.3 | 639.5 | |

`queue` was 0/1024 and `pending` 0 at the end of both runs (paced ops never backlog; deferredTicks/coalescedSubmits unchanged). So the user requirement "operations clearly taking >50–60 ms repeated on a region" is satisfied twice over: 182 open + 52 close ops on shell128 and all 204 ops on shell200, each verified for exactness after the op. Against the pre-fix jar the same tests were slower (shell128 open p50 77.0 / p95 182.3 / max 209.6; shell200 open p50 568.5 / max 787.3; §6).

### 4.4 `flood` — 180 s every-tick high-frequency toggling on shell200 (K=512), real backlog, then drain

Baseline: build 235,224 barriers, wait 25,492 ms (machine load; bench run same jar 23,988 ms). Loop: main-thread task toggles the next 512 top-skin cells **each tick** (toggle GLASS↔AIR) for 180 s, no waiting; 3,617 operations, **1,851,904 edits** (20.0 ops/s; tick interval p50 47.0 ms / p95 62.5 / max 1,137 ms; TPS min 19.7).

| metric | value |
|---|---|
| ops / edits / loop wall | 3,617 / 1,851,904 / 180,032 ms |
| pending (positions kept in SyncCoalescer) | **max 39,203** (all non-source top cells); >0 in 1,889 of 2,552 monitor samples; `backlog=true` in 2,452 samples |
| queue (runtime) | **always 0/1024** (the coalescer only submits when quiescent) |
| accepted / applied revisions | 2,762 → 2,789 (+27 incl. baseline; **+25 flood batches for 3,617 ops**) |
| coalescedSubmits / deferredTicks | +24 / **+7,229** |
| duplicates merged | **+1,069,741** re-enqueues of still-pending keys (no new pending entry) |
| slowEpisodes / maxDeferMs | 23 / 19,344 ms (window 250 ms warnings; never diffed against a stale map) |
| overloads / resyncs / rejectedAttempts / retriedKeys / discarded | **0 / 0 / 0 / 0 / 0** |
| batch apply times (`lastApplyMs` at each applied revision) | 27 batches: 0.20–19.29 s (median ≈6.6 s, mean ≈8.4 s) — merged mixed A−/A+ batches |
| drain after loop end | **18,353 ms**; last batch apply 8,154 ms; accepted==applied==2,789; pending 0; queue 0; quiescent |
| final state | `A=1,854,072`, OPEN, 1 group, source group 1,854,072 → **top-face oracle OK** (expected A 1,854,072, 1 open group) |
| then | `repair shell200`: 29,840 holes → wait 16,106 ms → **SEALED A=7,762,392** groups=1 (oracle/air OK); `clear`: 235,224 cells → wait 22,797 ms → **A=0 groups=0** |
|/starbeam status` monitor call latency during this case | 2,552 samples: **p50 1.0, p95 14.8, p99 21.1 ms, max 1,115 ms; >50 ms: 4; >100 ms: 4** (slow ones at baseline diff/1 s stalls; none during the 8–19 s worker applies) |
| watchdog | none (0 `has not responded`, 0 `Can't keep up`) |

Interpretation: the coalescer behaved exactly as designed — while the worker applied a multi-second merged batch the region was non-quiescent, every tick's 512 notifications merged into the pending set (max 39,203 unique positions; 1.07M duplicates folded), nothing was diffed against the stale map, queue stayed 0 (no overload), and when the loop ended the pending set drained in 18.4 s with no lost or extra edit (oracle exact). On this engine the mixed merged batches are still expensive (0.2–19.3 s; A+ adds of thousands of columns plus A− removals), which is why the backlog stays large and the drain is seconds rather than milliseconds. `slowEpisodes=23` = 23 coalescing-window warnings in 180 s — expected for a deliberately long backlog; they are warnings, never data loss.

### 4.5 `pauseflood` — paused worker, 45 s every-tick edits (K=256), resume & drain

Baseline wait 26,081 ms. `/starbeam runtime pause`; for 45 s the task toggles 256 top cells every tick (907 ops, 232,192 edits, 45.0 s). Mid snapshot (1.5 s after loop end, worker still paused): **accepted 2,793 / applied 2,792** (the first flush submitted one batch which sits queued), `queue=0/1024` (already dequeued/in flight at the worker), **`pending=39,203`**, `quiescent=false`, `backlog=true`, `deferredTicks` 7,229→9,045 (+1,816), `duplicates` 1,069,741→1,262,474 (+192,733), `slowEpisodes` 23→24; no world diff was taken while paused. Resume (`/starbeam runtime resume`): **drain 2,499 ms** — batches `lastApplyMs` 468 ms and 1,362 ms (2 new accepted revisions: 2,792→2,794; the queued prime batch + one merged diff of the final world). Final: `A=7,163,244`, OPEN, 1 group → **oracle OK**; `pending=0`, `queue=0`, `overloads/resyncs/rejected/discarded=0`. Then `repair` (3,026 holes, wait 5,603 ms, lastApply 1,461 ms) → **SEALED A=7,762,392**; `clear` → A=0 (clear wait 31,660 ms — see §7 note on overlap with the asynchronous audit of the previous post step). Monitor: 832 samples; status call p50 0.9 / p95 7.5 / p99 12.1 / max 1,046 ms (>50 ms: 5); max pending 39,203; `backlog=true` in 739 samples; pending>0 in 472.

### 4.6 `repair` / `clear` (shell200) — bulk A+ / bulk teardown

| op | cells | edit ms | notify ms | wait ms | lastApply ms | result |
|---|---:|---:|---:|---:|---:|---|
| repair after flood (29,840 holes) | 29,840 top cells | 45.2 | 3.1 | 16,106 | 16,064 | SEALED, A=7,762,392, groups=1 |
| clear after repair | 235,224 | 868.5 | 20.1 | 22,797 | 21,403 | A=0, groups=0, tracked glass 0 |
| repair after pauseflood (3,026 holes) | 3,026 | 6.2 | 0.2 | 5,603 | 1,461 | SEALED, A=7,762,392 |
| clear after that repair | 235,224 | 929.3 | 18.4 | 31,660 | 20,605 | A=0, groups=0 (wait inflated by overlap, §7) |

Bulk shadow-repair (A+ of whole columns, 29,840 columns × 198 cells) remains the slowest A+ path on shell200 (~16 s, ~0.54 ms per column); per-cell A+ was fixed (steps/heavy above), see §6/§7.

### 4.7 `step` — incremental build & destroy, one geometry layer per operation (all 17 shapes)

Each build layer: edit layer barrier cells, notify, wait revision, query source + groups + air; final state must be SEALED with expected groups/A; destroy in reverse must reach A=0/groups=0/tracked empty. All 17 shapes: **build OK (SEALED, expected groups/A) and destroy empty OK**. Times in ms (sum of per-op total = edit+notify+wait; max column = longest single layer, i.e. the closing layer on build / the first opening layer on destroy for shells):

| shape | layers | build ms | build p50 wait | build p95 wait | build max wait | final build groups/A | destroy ms | destroy max wait | empty |
|---|---:|---:|---:|---:|---:|---|---:|---:|---|
| box5 | 7 | 108 | 15.27 | 16.16 | 16.16 | 1/125 | 108 | 16.35 | yes |
| box8 | 10 | 151 | 15.04 | 15.41 | 15.41 | 1/512 | 154 | 16.31 | yes |
| box10 | 12 | 186 | 15.30 | 16.28 | 16.30 | 1/1000 | 187 | 16.27 | yes |
| box12 | 14 | 217 | 15.22 | 16.17 | 16.33 | 1/1728 | 215 | 16.25 | yes |
| box16 | 18 | 281 | 15.41 | 15.85 | 16.26 | 1/4096 | 279 | 16.49 | yes |
| box18 | 20 | 306 | 15.24 | 15.73 | 16.17 | 1/5832 | 309 | 15.95 | yes |
| box32 | 34 | 553 | 15.16 | 16.18 | 45.53 | 1/32768 | 556 | 31.08 | yes |
| hall_x | 65 | 1005 | 15.31 | 16.29 | 16.56 | 1/3087 | 587 | 16.34 | yes |
| hall_y | 65 | 780 | 15.20 | 15.92 | 16.35 | 1/3087 | 625 | 15.94 | yes |
| hall_z | 65 | 197 | 2.87 | 4.22 | 7.66 | 1/3087 | 190 | 3.93 | yes |
| sphere9 | 21 | 61 | 2.54 | 3.90 | 3.97 | 1/3071 | 63 | 4.88 | yes |
| utube | 29 | 83 | 2.49 | 4.19 | 4.27 | 1/675 | 82 | 4.03 | yes |
| net4 | 35 | 96 | 2.53 | 3.25 | 4.04 | 1/2808 | 107 | 5.35 | yes |
| dumbbell | 35 | 100 | 2.49 | 3.55 | 5.39 | 2/1784 | 93 | 3.52 | yes |
| shell64 | 64 | 437 | 2.93 | 4.88 | 220.75 | 1/238328 | 434 | 77.12 | yes |
| shell128 | 128 | 3315 | 4.42 | 7.38 | 2526.24 | 1/2000376 | 3017 | 1940.12 | yes |
| shell200 | 200 | 13577 | 6.35 | 9.32 | 11754.26 | 1/7762392 | 9035 | 6977.03 | yes |

Notes: (a) per-layer waits on small shapes are tick-phase dominated and varied between runs (≈3 ms when the scheduler executed the edit/flush in the same tick, ≈15 ms when it aligned to the next tick; the same 15 ms alignment affected `bench` toggles under the status monitor) — the per-op totals for the small shapes are therefore 15–16 ms × layers in this run while the earlier fixed-jar pre-restart run measured 2.5–3 ms waits; engine correctness and max closing-layer waits are unaffected. (b) shell200 build: 199 cheap layers (~6 ms wait each, A+ growth) then the closing layer 11.75 s (flood of 7.76M A + A+); destroy: first (top) layer 6.98 s (A− of the 7.76M group), remaining layers ~5 ms. (c) `step box16 y burst` (one layer per tick, no wait; drain) also passed build+destroy in the smoke run — the flood path covers the same coalescing mechanics on 200³. (d) dumbbell build shows the room A group sealing at layer 13 (A=892, 1 group), then the full 2-group state; destroy opens it again.

### 4.8 Long wall — single-block interior wall inside a sealed host (fast-negation / Path-B placement path)

**shell64 host, W=62** (inside a SEALED 238,328-A room; wall at mid-x, 3,844 cells; every block placed with one barrier block per operation and `notifyBlockChanged`, waiting for the applied revision before the next block; the query at the source was checked after **every** block):

| phase | blocks | total wall | per-block wait ms (min / mean / p50 / p70 / p80 / p95 / p99 / max) | >50 ms | verification |
|---|---:|---:|---|---:|---|
| build | 3,844 | 192,311 ms (avg 50.0 ms/block, 1 block/tick) | 0.00* / 15.20 / 15.27 / 15.51 / 15.65 / 16.04 / 16.43 / **61.05** | 1 (the closing block) | 3,843 non-closing blocks: SEALED, `group_size == interior−k` (0 mismatches); closing block: `group_size=119,164` (left room) + `groups`=2 SEALED with sizes [115,320, 119,164] = oracle |
| teardown (reverse, one block/op) | 3,844 | 192,404 ms (avg 50.0 ms/block) | 0.00* / 15.15 / 15.29 / 15.52 / 15.67 / 16.02 / 16.44 / **17.79** | 0 | after k removals: SEALED, `group_size == 234,484 + k` for all k=1..3,844 (0 mismatches); k=1 merges the two rooms (A+1 + merge); final `group_size=238,328`, A=238,328, groups=1 |

\* min 0.00 = the rare block whose apply was already visible when `waitRevision` first polled (sub-ms); the per-block cycle is still one tick (50 ms) because of the pattern of a zero-delay retry of one operation per tick.

- Host baseline build: edit 54.7 ms, notify 2.0 ms, wait 942 ms (A=238,328, SEALED).
- After teardown: `auditdeep` → **verify=OK partitionVsBfsOracle=MATCH** (1,142 ms; A=238,328, one SEALED group); `clear` 1,184 ms → A=0, groups=0, tracked glass 0; `auditdeep` empty → **OK/MATCH** (301 ms).
- **Fast-negation / Path-B effect**: 3,843 non-closing barrier placements are each a single-cell A− that does not split the 238k-cell group — each completes in 15.3 ms median wait (p99 16.4 ms; sub-tick; total is tick-bound 50 ms/block). Only the last cell (the wall-closing true split) is >50 ms (61.05 ms; includes the split flood). On the 13:40:34 reference jar the same 62×62 wall took 192.2 s, wait p50 2.85 ms / p95 4.40 / max 55.46 ms (closing block): also tick-bound, sub-tick non-closing waits; final A aligns each call to the next tick (15.3 ms) and closes in 61 ms — **no regression**; the 13:40 jar had the same wall time and only one block >50 ms. **Teardown (per-cell wall removal = single-cell A+ merge + A+ cells) has no slow block** (max 17.79 ms; 192.4 s total = 50 ms/block): the A+ regression that made 200³ per-cell teardown ~111→4970 ms in the Path-B pre-fix snapshot is not present in the final A engine. (No live 198×198 teardown was run; standalone/bench-expand report 200³ per-block teardown parity after the A+ fix.)
- **shell128 host, W=126 (15,876 blocks, the 13-min wall)**: started 20:02:51 on final A; before it was stopped to install the final B diagnostics jar it had completed **1,154 blocks (57.7 s)** with every block SEALED and `group_size == 2,000,376 − k` (last expA 1,999,222) — these 1,154 single-cell A− placements on the 2M-cell group were all fast (~50 ms/block, no multi-second applies). Partial CSV `csv/wall-shell128-partial-on-A.csv`. It was **not completed**; the long-wall requirement is covered by the shell64 62×62 build + per-block teardown (7,688 single-block ops, 6.9 min) and the shell200 7.76M-cell bench/step/heavy/flood runs above. A 198×198 wall (~33 min at 1 block/tick) was not run.

### 4.9 Diagnostics, watchdog and no-hang evidence

#### 4.9.1 Final A jar (`3A958206…`)

- **Whole final-core run (19:33:12–19:48:32, 28 cases, 1,000+ seconds incl. 7.76M-cell builds, clears and 180 s flood): `has not responded` = 0, `Can't keep up` = 0, watchdog shutdown = 0, `Exception`/`Out of memory` = 0.** The only WARN lines are the expected `event bridge coalescing window (250ms) exceeded: still deferring N pending position(s)…` from the deliberate flood/pause backlog (slowEpisodes 23) — they are by design and confirm the bridge never diffs a non-quiescent region.
- **Tick monitor** (wall-clock interval between plugin tick callbacks; Paper 20 TPS = 50 ms):
  - `bench-all`: n=1,802; interval p50 47.0 / p95 63.1 / p99 112.4 / max 2,343 ms; avg tick p50 2.0 / p95 16.7 / max 27.2 ms; TPS min 18.2. The max gap is the main-thread `notify+drain` world-diff of 235k cells during shell200 baseline/clear; 24 ticks >100 ms in 90 s.
  - `flood-shell200`: n=4,513; interval p50 47.0 / p95 62.5 / p99 63.4 / max 1,137 ms (>100 ms: 2); avg tick p50 8.3 / p95 12.7 / max 14.1; **TPS min 19.7**.
  - `pauseflood-shell200`: n=1,540; interval p50 46.9 / p95 62.7 / p99 63.7 / max 1,059 ms (>100 ms: 4); avg tick p50 4.0 / p95 8.5 / max 9.9; TPS min 19.8.
  - `heavy-shell128`: n=1,865; interval p50 50.1 / p95 53.4 / max 86.5 (>100 ms: 0); avg tick p50 1.2 / max 4.4; TPS min 20.0.
  - `heavy-shell200`: n=2,070; interval p50 49.8 / p95 61.5 / p99 83.0 / max 309.4 (>100 ms: 12); avg tick p50 1.0 / max 3.6; TPS min 20.0.
- **Diagnostics fix verified (the blocking bug found on the 19:00 jar):** on the pre-fix jar `/starbeam status` (→ `SealEngine.statsLine()`, `synchronized`) blocked the main thread for the remainder of a shell200 worker apply (17–19 s on baseline/bulk clears; 0.2–19.3 s on merged flood batches) and the 250 ms monitor caused `The server has not responded for 10 seconds!` thread dumps repeatedly (archived `pre-Aplusfix-19-00/logs/server-console-19-00-BED3C124.log`: dozens of early warnings; tick p50 243 ms, TPS min 5.0 in the status-monitored flood). On the final A jar the monitor polls `/starbeam status` at **10 Hz throughout** the shell200 baseline and the 180 s flood: **2,552 calls, p50 1.0 ms, p95 14.8 ms, p99 21.1 ms; only 4 calls >50 ms (max 1,115 ms)**, and **zero watchdog dumps**. The slow calls occur while the main thread itself is busy in the bridge world-diff of the 235k-cell baseline/clear (a sequential main-thread step), not while the worker holds the engine lock. During merged flood batches of 8–19 s the status calls stayed fast.
- **`auditdeep` async** (`sbstress auditdeep`): on empty world: wall 153 ms, result `auditDeep: verify=OK partitionVsBfsOracle=MATCH`. On SEALED shell200 (7,762,392 A): **wall 15,090 ms** on the async pool, result `auditDeep: verify=OK partitionVsBfsOracle=MATCH`, main thread never ran it. Caveat found here: while the async audit holds the engine monitor, a concurrently invoked `/starbeam status` on the quiescent big state still waited (`auditdeep-status-shell200-sealed.csv`: polls 43 ms, 2,785 ms, 11,945 ms), and that 11.9 s main-thread wait produced one watchdog early-warning ("has not responded for 10 seconds" at 19:54:53, "Can't keep up! Running 14443ms") — the audit itself did not block main; the status call did. Lead fixed this in the B jar (§4.9.2).
- **No hang**: every RCON command answered; the monitor's last samples are at the end of each case; drain finished with accepted==applied, queue 0, pending 0, quiescent true; `auditdeep` returned in 15 s; `clear` returned; server remained responsive and was stopped gracefully.

#### 4.9.2 Final B jar (`F910CD9E…`, diagnostics-only delta; engine byte-identical `31E58568…`)

Installed `Starbeam-1.1.jar` = **395,288 B, 19:55:01, SHA256 `F910CD9EA8AD80F20DCD57CA6A4016E6BCE6383ABF1C9F6CDD76A8173C33DEF4`** (verified in `servers/paper-stress/plugins/Starbeam-1.1.jar`; engine bytes identical to A, SealEngine `31E58568…D206`), fresh world, log `logs/server-console-final-B.log` (20:04:34–20:07:19, archive `final-B-F910CD9E/`). All B-log checks: **0 `has not responded`, 0 `Can't keep up`, 0 exceptions**.

**`auditdeep` + high-frequency status probe** (`scripts/probe_audit_status_B.py`; SEALED shell200 built via `kbatch shell200 256 1` in 21.9 s → A=7,762,392; plain RCON connection sends `/starbeam auditdeep`; a second RCON connection polls `/starbeam status` every 50 ms):

| item | B result | A (previous jar) for contrast |
|---|---|---|
| immediate ack | `[Starbeam] audit started; the result will be sent and logged when it finishes` in **4.5 ms** | `''` in 0.0 ms (empty) |
| async result | console log `auditDeep: verify=OK partitionVsBfsOracle=MATCH` after **13.94 s** | logged nowhere; not on RCON (`sbstress auditdeep` proxy capture needed) |
| `/starbeam status` during audit | **280 polls: min 0.6, p50 1.3, p95 2.2, max 5.9 ms; >30 ms: 0, >50 ms: 0, >100 ms: 0** | 3 polls: 43 / 2,785 / 11,945 ms (blocked on engine monitor) |
| status content while auditing | snapshot: `status=RUNNING accepted=3 applied=3 queue=0 pending=0 quiescent=true`, A/groups blank (busy snapshot) — no engine stats call | A=7,762,392 (after waiting for the lock) |
| watchdog / Can't keep up | **0 / 0** | 1 `has not responded for 10 s` + `Can't keep up! Running 14443ms` (from the 11.9 s status wait) |
| after audit | `clear` (no overlap): 23.85 s → A=0/groups=0 | — |

`/starbeam auditdeep` "回发" to the RCON sender was not observed as a late packet on the same connection by our client (`late RCON packets: []`); the console log carries the result (authoritative). The ack is non-empty and immediate; the result arrives in the log after 13.94 s.

**B correctness smoke** (fresh world, same plugins): `sbstress bench box5,box10,box16,dumbbell,shell64 2 256` → 44 rows, **0 `ok=false`** (box5/box10/box16/dumbbell baseline+clear ~15–31 ms; shell64 baseline total 765 ms (wait 736 ms) SEALED A=238,328, clear wait 1,543 ms → A=0); `sbstress step shell64 auto wait` → build SEALED A=238,328/groups=1, destroy A=0/groups=0 (7.7 s; lastApply 361/56 ms); `sbstress step dumbbell auto wait` → build 2 groups A=1,784, destroy empty (4.0 s); `/starbeam selftest` → **SELFTEST PASS passed=8 failed=0**; `sbstress auditdeep empty-B` → ack + result both captured (`auditDeep: verify=OK partitionVsBfsOracle=MATCH`, wall 202 ms). (B bench/step single samples are not used for the main timing tables; engine bytes are identical to A and all timing/correctness data in §4.1–§4.8, §5, §6 applies to both.)

## 5. Standalone (in-process) vs coupled Paper timings (final engine, same geometry definitions)

**What is being compared.** Standalone (`Starbeam-1.1-standalone.jar`, SHA `C85D464C…`, engine `31E58568…`) runs the pure-Java engine + virtual world + *the same coalescer/flush state machine* (`starbeam-bridge`) on the caller thread; its `build_batch` = one direct batch of all barrier cells, `toggle_baseline` = 20 top-skin break/place events each next-tick flushed+drained, `destroy_final` = one direct batch removing all barrier cells. Paper runs the same engine inside a real server: world block edits (`Block.setBlockData`, ~0.3–0.9 s for 235k cells), Bukkit scheduler ticks (`runTask` chains), player/block world access, event bridge `notifyBlocksChanged` diff, RCON/monitor, real GC. It is **not** apples-to-apples: Paper adds host overhead; standalone excludes it. Numbers below are medians/wall for the same shapes and same engine.

| shape | Paper base total / wait ms | standalone build_batch total / engine ms | Paper open p50 / close p50 ms | standalone toggle p50 / p95 ms | Paper clear wait ms | standalone destroy_final ms |
|---|---:|---:|---:|---:|---:|---:|
| box5 | 31.71 / 26.19 | 1.13 / 0.88 | 14.96 / 15.13 | 1.45 / 2.09 | 30.02 | 1.27 |
| box8 | 15.38 / 12.93 | 3.31 / 2.92 | 14.79 / 14.92 | 1.02 / 2.57 | 13.66 | 1.34 |
| box10 | 29.46 / 25.24 | 3.13 / 2.59 | 15.03 / 14.88 | 1.03 / 2.00 | 11.25 | 2.06 |
| box12 | 33.42 / 27.84 | 3.79 / 2.85 | 15.31 / 14.97 | 1.05 / 2.43 | 27.17 | 2.63 |
| box16 | 31.14 / 21.69 | 6.53 / 5.56 | 15.04 / 15.22 | 1.23 / 3.51 | 42.58 | 5.66 |
| box18 | 46.85 / 42.90 | 17.16 / 14.65 | 15.36 / 14.65 | 1.47 / 2.63 | 41.57 | 11.11 |
| box32 | 107.39 / 90.49 | 199.92 / 188.90 | 14.89 / 15.16 | 1.35 / 3.57 | 106.09 | 83.44 |
| hall_x | 31.42 / 27.99 | 1.95 / 1.77 | 14.94 / 15.28 | 1.45 / 2.06 | 29.40 | 2.13 |
| hall_y | 15.49 / 13.37 | 1.93 / 1.78 | 9.05 / 15.25 | 1.49 / 2.00 | 28.93 | 1.76 |
| hall_z | 15.08 / 12.76 | 2.00 / 1.79 | 15.38 / 15.03 | 1.18 / 2.06 | 28.09 | 3.79 |
| sphere9 | 15.29 / 14.24 | 5.05 / 4.88 | 15.34 / 15.06 | 1.19 / 2.04 | 27.51 | 4.82 |
| utube | 15.81 / 14.84 | 2.54 / 2.27 | 15.41 / 15.36 | 1.52 / 2.49 | 28.99 | 6.09 |
| net4 | 15.38 / 13.11 | 10.66 / 5.26 | 15.41 / 15.39 | 1.49 / 2.25 | 31.55 | 6.67 |
| dumbbell | 15.01 / 13.78 | 2.20 / 2.02 | 14.95 / 15.33 | 1.22 / 2.02 | 14.69 | 3.72 |
| shell64 | 774.43 / 740.14 | 1268.25 / 1254.33 | 15.30 / 15.63 | 2.00 / 5.62 | 708.34 | 376.40 |
| shell128 | 5541.32 / 5346.90 | 3550.24 / 3529.18 | 15.19 / 15.06 | 2.05 / 4.40 | 5212.72 | 3028.98 |
| shell200 | 24369.76 / 23987.82 | 13483.42 / 13425.57 | 14.48 / 14.86 | 2.44 / 4.76 | 19406.90 | 12784.06 |

Interpretation:
- **Tiny/medium rooms**: Paper baseline is 5–40 ms end-to-end, dominated by 1–2 ticks of scheduling + notify + world reads; standalone does the same engine work in 1–17 ms. Paper single-block toggle ≈ 15 ms (one tick at 10 Hz monitor; 2–3 ms unmonitored) vs standalone 1.0–2.5 ms → the coupled latency is ~1 tick + host glue, not engine time.
- **Large shells**: standalone build_batch (one direct engine batch from empty) = 1.27 s shell64, 3.55 s shell128, 13.48 s shell200; Paper baseline (build 235k blocks + notify + bridge diff + runTask chain + apply wait) = 0.77 s, 5.54 s, 24.37 s → Paper ≈ 1.2–1.8× the standalone engine wall for the same geometry (overhead = world edits 0.3–0.9 s, notifications/diff, tick boundaries, monitoring; candidate earlier showed the split). Note Paper baseline includes only the engine's **barrier-add** batch path; the standalone `destroy_final` (barrier→passable batch) is 0.38 / 3.03 / 12.78 s vs Paper `clear` waits 0.71 / 5.21 / 19.41 s (Paper clear also includes 235k world edits ~0.9 s).
- **Single-cell edits**: Paper 15 ms vs standalone 1–2.4 ms — the coupled minimum is tick-bound (20 TPS = 50 ms tick; observed 2–15 ms depending on phase). The engine itself is sub-ms to a few ms for K=1 on all shapes; only larger K (≥1024 on shell200) or mixed-batch merges move per-op Paper wait into hundreds of ms/seconds.
- **Coalesced**: standalone `toggle_coalesced` (paused worker, 21 events) = 1.9–11.7 ms, 2 batches; Paper `pauseflood` (45 s, 907 ops, 39,203 pending positions, 192k duplicates) drained in 2.5 s (merged batches 468 + 1,362 ms) — same mechanism (2 batches: queued prime + merged diff), Paper's diff is far larger (39k unique cells) and world reads are real. The shared `starbeam-bridge` (`SyncCoalescer`/`FlushPolicy`/`WorldKey`) is the same code in both hosts; the standalone smoke (38 checks, including the stale-map/backlog scenario) passes.
- **R512 torus** (standalone-only per lead; full 1024³, outer radius 512, A=2,506,256, cut 1,624 → 2 groups): open-world primary baseline 1,216 ms, resync 2,658 ms, single A− 21 ms, cut 281/269 ms engine/wall, restore 38/28 ms, heal 0.56/0.21 ms, total 27 s, heap 115 MB, all verify/oracle/sample checks 1 (0 mismatches); solid-rock contrast: baseline 38.2 s, resync 14.2 s, total 65 s. Files `standalone/r512-*.csv/.md`. **Not run on Paper** (as instructed).
- **New round-2 shapes** (grape, square/round rings, spheres D16–200; bench-expand's standalone `bench-round2` data) were **not run live on Paper** in this round: no shared definition file/expected counts were available in this workstream and the final matrix/wall time budget was used for the 17 standard shapes + stress + walls. Paper-side modelling would be `bench`'s baseline/toggle/batch/clear with a top-face oracle only for column-grid shapes; noted as not tested live. (R512 explicitly not on server.)

Standalone caveats (from standalone-core): measurements run on the same shared machine; `--toggles 10 --timeout-ms 180000` clean final CSV at 19:37:05; earlier 19:19 CSV (A+ regression) and 19:34 partial run are superseded. R512 uses `-Xmx4g`. `toggle_baseline` p50 1.0–2.4 ms is engine+bridge on caller thread; no Bukkit/tick/world.

## 6. Version comparison: pre-A+-fix (`BED3C124…`, 19:00:30) vs final A (`3A958206…`, 19:31:24)

Same bridge, same world/protocol, same machine (shared load varies; treat 10–20 % as noise). Full archive: `pre-Aplusfix-19-00/` (28-case final-core + control + logs + analysis).

| item | pre-A+-fix 19:00 jar | final A+A+fix 19:31 jar | note |
|---|---:|---:|---|
| bench baseline shell64 / shell128 / shell200 (wait ms) | 435 / 4,958 / 19,667 | 740 / 5,347 / 23,988 | no improvement in full-build baseline; machine load was higher in the final run (bench elapsed 87 s → 90 s); A+ fix targets per-cell A+ blocks/ownership, not the bulk barrier-add path |
| bench clear shell64 / shell128 / shell200 (wait ms) | 615 / 5,858 / 22,989 | 708 / 5,213 / 19,407 | comparable/noisy; bulk teardown |
| step shell128 build / destroy (ms) | 4,163 / 4,137 (destroy max wait 2,867) | 3,315 / 3,017 (destroy max 1,940) | −20 %/−27 %; A+ layer costs |
| step shell200 build / destroy (ms) | 18,249 / 17,689 (max waits 15,756 / 14,181) | 13,577 / 9,035 (max 11,754 / 6,977) | destroy **−49 %** (A+ heavy); build −26 % |
| heavy shell128 K=512: cycles in 90 s; open p50/p95/max; close p50/p95/max | 240; 76.9/182.3/209.6; 62.0/168.1/203.9 ms | **301**; 66.1/89.5/126.6; 52.3/72.7/102.9 ms | +25 % ops; p95 −51 %/−57 % |
| heavy shell200 K=1024: cycles in 90 s; open p50/p95/max; close p50/p95/max | 63; 568.5/767.6/787.3; 541.9/709.0/742.7 ms | **102**; 275.2/655.5/722.3; 267.2/594.9/637.7 ms | +62 % ops; p50 −52 %/−51 % |
| kbatch shell128 K=1024/2048 open→close wait | 129→164 / 343→446 ms | 82→96 / 174→232 ms | ~2× faster at high K |
| kbatch shell200 K=1024/2048 | 140→158 / 348→445 ms | 148→179 / 329→484 ms | similar/noisy |
| flood shell200 180 s K=512 (status monitor at 10 Hz; **pre-fix polluted by status blocking**) | 757 ops / 387,584 edits; TPS min 5.0; tick p50 243 ms; pending max 1,024; 756 batches; drain 686 ms; lastApply p50 245 ms; oracle OK A=6,882,084 | **3,617 ops / 1,851,904 edits**; TPS min 19.7; tick p50 47 ms; **pending max 39,203**; **25 flood batches**; drain 18,353 ms; batch applies 0.2–19.3 s; oracle OK A=1,854,072 | pre-fix row not comparable (status polling stalled main thread); control run with runtime monitor (below) |
| flood control (pre-fix jar, `/starbeam runtime` monitor, 120 s): ops; batches; pending max; duplicates; drain; A | 2,399 ops; +19 batches; 39,203; +687,557; 15,684 ms; A=2,573,208 (oracle OK) | — | shows pre-fix flood batches were already seconds (A+ regression); status-monitor-free control |
| pauseflood shell200 45 s K=256 | 903 ops; pausedMid pending 39,203, duplicates +191,709, accepted 3,324/applied 3,323; drain 2,532 ms; A=6,960,492 | 907 ops; pending 39,203, duplicates +192,733, accepted 2,793/applied 2,792; drain 2,499 ms; A=7,163,244 | same coalescing behaviour |
| repair after flood | 26,208 holes; wait 10,678 ms | 29,840 holes; wait 16,106 ms | bulk shadow-repair A+ still seconds (per-column ~0.4–0.5 ms), not improved by per-cell A+ fix |
| watchdog warnings | dozens during 10 Hz status-monitored shell200 apply/clear (status blocked on engine monitor); 1 at async-audit + status probe | **0** in 28-case final-core; 1 only in the explicit audit+status probe (fixed in B) | diagnostics fix |

A+ fix effect in one line: per-cell / per-step A+ and destroy improved substantially (heavy p95 −51–57 %, step destroy −27–49 %, ops/90 s +25–62 %), while bulk full-build baselines and bulk shadow repair show no gain (noise/load-dominated) and remain dominated by world-diff, barrier-add/teardown paths. Full pre-fix tables: `pre-Aplusfix-19-00/analysis-output.txt`; pre-fix docs-round2 numbers in `SCENARIOS §6.1` refer to this archive (19:33–19:48 run is the final A jar, not pre-fix).

## 7. Bugs, anomalies, limitations

1. **`SealEngine.statsLine()` synchronized → RCON `/starbeam status` blocked the main thread during worker applies (19:00 jar; fixed in 19:31 `3A9582`).** `/starbeam status` on main thread waited on the engine monitor held by the worker for the whole apply: 17–19 s for shell200 baseline/bulk clear, 0.2–19.3 s for merged flood batches → Paper watchdog early-warning thread dumps at 10 s/15 s (not shutdown; max-tick-time 60 s). Tick monitor in that run: p50 243 ms, TPS min 5.0 during 180 s shell200 flood with a 10 Hz status monitor; flood op count collapsed to 757. `runtime` stats did not take the engine lock. **On the fixed jar**: status during worker applies is fast (p50 1.0 / p95 14.8 / p99 21.1 ms; >50 ms 4/2552; max 1,115 ms) and 0 watchdog dumps; the 4 slow calls coincide with main-thread world-diff of 235k-cell baseline/clear, not engine lock.
2. **Async `auditdeep` result not visible over RCON on A jar** (`starbeam auditdeep` returned empty immediately; no late packet on the same RCON connection; nothing in console). Worked around with `/sbstress auditdeep` (proxy sender capture): empty 153 ms; shell200 SEALED 15.1 s → OK/MATCH. B jar adds immediate ack + console log + sender message.
3. **Audit holding the engine lock still blocked `/starbeam status` on the quiescent big state (A jar)** — probe: status calls 43 ms, 2,785 ms, 11,945 ms during audit; the 11.9 s call triggered one watchdog early-warning + `Can't keep up! 14443ms`. This is a *status-after-audit* residual, not the audit running on main thread. Lead fixed in B (auditsInProgress → snapshot, audit ack + log); **verified in §4.9.2: 280 status polls during a 13.94 s audit, max 5.9 ms, 0 watchdog, ack 4.5 ms, log OK/MATCH**.
4. **Async audit posts overlapped the next cases in the A final-core run** (because `starbeam auditdeep` returned immediately and run_matrix did not wait). Consequences: `repair`/`clear` after flood/pause may be inflated by a concurrent audit pausing the worker / holding the engine lock (e.g. clear-after-pause wait 31.7 s vs 20–23 s usual; repair-after-pause wait 5.6 s). Flood/kbatch/heavy/bench/pauseflood timings and all oracles are unaffected (audits before them were on empty/fast states; flood's own post audit was launched after its drain). This is a harness scheduling artifact, not an engine fault; `sbstress auditdeep` (awaited) is used for the post-fix probes. `repair`/`clear` clean measurements are the wall-suite clears (§4.8) and the pre-fix numbers.
5. **Bulk shadow repair (A+ whole columns) on shell200 is still expensive** (29,840 holes → 16.1 s; 3,026 holes → 5.6 s in the clean-after-audit case: 1.46 s lastApply). Per-cell A+ is fixed (steps/heavy); a mass repair of tens of thousands of top cells after a flood is a slow path (~0.4–0.5 ms per column). Not an error — `oracle/air` exact — but a performance point.
6. **Flood shell200 merged batches remain 0.2–19.3 s** on final A: thousands of mixed A− removals + A+ adds in one diff. Coalescing is correct (39,203 pending max, 1.07M duplicates merged, 25 batches for 3,617 ops, drain 18.4 s, exact oracle) but a 180 s every-tick K=512 stress on the largest shell is still a heavy CPU load: TPS held (avg tick 8.3 ms, TPS min 19.7), watchdog off, no overload/reject/discard. If lower drain latency is wanted, use smaller K or fewer toggles per tick on shell200; shell128 K=512 flood (smoke, 10 s/15 s) drained in 0.4–0.9 s.
7. **Tick-phase effects on small ops**: single toggles/layer waits measured ~15 ms when aligned to the next tick (under a 10 Hz status monitor or part of the step run) vs 2–3 ms when executed within the same tick (other step shapes/earlier runs). Coupled min latency is scheduler-bound; standalone 1–2.4 ms is engine+bridge only. `bench` toggles are therefore reported as ~15 ms; do not compare them directly to 1.0 SBBench ~15 ms without noting both are tick-aligned.
8. **1.0 SBBench geometry differs** (full outer shell: box5 barrier 218 vs 150; source at different coordinates) → 1.0 "box5 baseline 84 ms" etc. are not the same shapes; only scale reference (§6 not used for exact comparison). 1.0 shell200 timed out (23 s wait) and 1.0 shell64/128 baselines were 848 / 9,089 ms vs 1.1 final 774 / 5,541 ms (SBBench shapes vs JSON shapes differ; still directionally large improvement; 1.1 live-smoke on the 13:06 jar reported shell200 23.6 s on SBBench geometry).
9. **Dumbbell plug oracle correction** (harness bug, fixed): removing the 9 plug barriers makes the 9 cells A again → merged group A=1793 (not 1784). Live check: plug_open 1 group size 1793 SEALED, plug_close 2×892 SEALED.
10. **Shared-machine noise**: other agents built/ran concurrently; baseline/clear numbers varied between runs (e.g. shell200 baseline 24.0–25.5 s across the final-A core and control; 13:40 jar 18.4 s; 18:42 candidate 10.2 s). Use within-run comparisons and medians of repeated ops; absolute single-shot baselines ±20 %.
11. **`/starbeam status` `lastBatch` line is stale** (prints the last test-build result, not the last coalescer batch); per-batch apply time was taken from runtime `lastApplyMs` (sample at applied-revision changes) — 27 batches in the 180 s flood.
12. **Auditdeep on huge state is slow (15 s for 7.76M A) even async**, and it pauses the worker during the audit (`pauseWorker` in audit) — so running it right before a timing case is not recommended (see item 4). It returned OK/MATCH on all tested states (empty, shell200 SEALED, wall states, after clears).
13. New round-2 shapes (grape/rings/spheres) and R512: R512 only standalone; new shapes not run live on Paper (no definitions in this workstream) — see §5.
14. `server_ctl.ps1 stop` originally sent an unauthenticated RCON packet (did not stop; needed force-kill once); fixed to `rcon_stop.py` (authenticated). Graceful stop verified repeatedly ("Stopping server / All dimensions are saved / Closing Server", JVM exit).

## 8. Reproducing

```powershell
cd starbeam-project\benchmark-suite
# 1. server copy is prepared at servers\paper-stress (ports 25580/RCON 25579, pwd <redacted-local-test-password>,
#    config: barrier-list [GLASS,STONE], region bench 224x320x224 origin (-8,-64,-8), coalesce-window-ms 250)
# 2. build SBStress.jar: javac -encoding UTF-8 -cp "<paper-api + server libraries>;plugins\Starbeam-1.1.jar" -d stress-src\classes-new stress-src\stress\SBStressPlugin.java
#    jar cf plugins\SBStress.jar -C stress-src\classes-new .   (copy plugin.yml into classes first)
# 3. install final jar and start (fresh world):
powershell -NoProfile -ExecutionPolicy Bypass -File results\v1.1\stress-live\scripts\server_ctl.ps1 -Action start -LogName server-console.log -JarSrc <path-to>\Starbeam-1.1.jar
# 4. run suites (scripts\run_matrix.py starts monitors, sends RCON commands, waits DONE/FAILED, copies csv/):
python results\v1.1\stress-live\scripts\run_matrix.py --suite final-core --tag final --preflight
python results\v1.1\stress-live\scripts\run_matrix.py --suite final-wall --tag final-wall
python results\v1.1\stress-live\scripts\probe_audit_status.py --tag final     # RCON auditdeep+status probe (A jar)
python results\v1.1\stress-live\scripts\analyze.py --out results\v1.1\stress-live\analysis-output.txt
# 5. stop gracefully:
powershell -NoProfile -ExecutionPolicy Bypass -File results\v1.1\stress-live\scripts\server_ctl.ps1 -Action stop
```

Note: after a server restart the plugin's `worldGlass` tracking starts empty; always delete `world*` before a fresh run (as done) or run `sbstress clear` before stopping. `probe_audit_status.py` builds a SEALED shell200 via `kbatch shell200 256 1` and clears afterwards; it was run on the A jar before the wall suite and B verification.

## 9. Cleanup / final state

Final state after the B verification:

- **Server stopped gracefully** at 20:07:19 (`paper-stress pid=25568 stopped gracefully`; log: "Stopping server / All dimensions are saved / Closing Server"). **No Java process left** (`Get-Process java` → none), **no listener** on 25579/25580. All earlier servers in this workstream were stopped gracefully as well (the single force-kill during early smoke was the misconfigured-port/RCON-stop path before `rcon_stop.py`; recorded in `NOTES-smoke-13-40-jar.md`).
- `servers/paper-stress/plugins/Starbeam-1.1.jar` = **B `F910CD9E…`** (395,288 B); `plugins/SBStress.jar` = `2B71DFC8…` (44,612 B); `plugins/Starbeam/config.yml` as in §1; world state at stop: empty (last actions were selftest + auditdeep empty; A=0/groups=0), world/ and Starbeam data remain in the server copy for inspection.
- `servers/paper-starbeam` untouched (read/copied only); **no edits to `starbeam` source/docs/pom**; no commits; the only files written outside `servers/paper-stress/**` and `results/v1.1/stress-live/**` are none (standalone artifacts were copied in from `starbeam-standalone/`, not modified).
- Logs preserved: `logs/server-console-final.log` (A: 19:53:41–20:04:12 — includes pre-wall diagnostics probe + shell64 wall + partial shell128), `logs/server-console-final-B.log` (B: 20:04:34–20:07:19), `logs/server-console-smoke.log` / `server-console-plugincheck.log` (smoke & plugin checks at the start of the day), `logs/run-*.out`; archived copies in `final-Aplusfix-3A9582/`, `final-B-F910CD9E/`, `pre-Aplusfix-19-00/`, `smoke-current-jar/`.
- Note: `logs/server-console-final.log` was overwritten at the 19:53 restart (A final-core console log is archived as `final-Aplusfix-3A9582/logs/server-console-final-core-3A9582.log`); the 19:00 pre-fix console log is `pre-Aplusfix-19-00/logs/server-console-19-00-BED3C124.log`.

## 10. File index

| path | contents |
|---|---|
| `REPORT.md` | this report |
| `analysis-output.txt`, `comparison-paper-vs-standalone.csv` | auto-generated tables from `analyze.py` on the final csv dir (A final-core + wall + standalone final) |
| `csv/` | final master CSVs: `bench-all.csv` (282 rows), `step-*.csv` (17), `kbatch-shell128/200.csv`, `heavy-shell128/200.csv` + summaries, `flood-shell200*.csv/.txt`, `pauseflood-shell200*.csv/.txt`, `repair-*.txt`, `clear-*.txt`, tick/monitor/auditdeep CSVs, `standalone-geometries.csv` (final standalone), `wall-shell64*.csv/.txt`, `wall-shell128-partial-on-A.csv`, B smoke CSVs (`bench-B-smoke.csv`, `B-step-*.csv`, `auditdeep-*B*.txt`) |
| `final-Aplusfix-3A9582/` | snapshot of final-core CSV/run-log/transcript/console log on jar `3A958206…` (before walls) |
| `final-B-F910CD9E/` | B diagnostics probe outputs (`auditdeep-status-probe-B.*`, console log) + B smoke CSVs |
| `pre-Aplusfix-19-00/` | complete pre-fix dataset on jar `BED3C124…`: `csv/` (final-core + control), `run-log-final-core.json`, `run-log-control-19-00.json`, transcripts, console log, `analysis-output.txt`; `wall-shell128-partial-on-A.csv` copy |
| `smoke-current-jar/`, `current-jar-reference-wall-shell64/`, `dryrun-candidate-8065/` | earlier jar validation, 13:40 wall reference, pre-Path-B candidate dry run |
| `bridge-src/` | `SBStressPlugin.java` (final, SHA in §1), `plugin.yml`, `SBStress.jar` (44,612 B `2B71DFC8…`) |
| `scripts/` | `server_ctl.ps1`, `rcon_stop.py`, `rconlib.py`, `rcon_cli.py`, `monitor.py`, `monitor_runtime.py`, `run_matrix.py`, `probe_audit_status.py`, `probe_audit_status_B.py`, `test_async_audit.py`, `analyze.py` |
| `standalone/` | final standalone jar `C85D464C…` (381,733 B), `standalone-geometries.csv` copy (CA8744A5…), `standalone-bench-final.csv`, `r512-*` extreme CSVs/MDs, `geometry-bench.log`, `README.md`; provisional pre-fix copies named `*-provisional-*` |
| `logs/` | server console logs, run_matrix output, stderr logs; `final-jar-sha256.txt` |
| `rcon-transcript-final.log`, `rcon-transcript-final-wall.log`, `rcon-transcript-control-19-00.log`, `run-log-final.json`, `run-log-final-wall.json` | command transcripts / case logs for the A final-core, walls, control |
| `NOTES-smoke-13-40-jar.md` | detailed smoke notes / plugin bug fixes on the 13:40 jar |

Key provenance hashes: final A Paper jar `3A958206015C0164AA7C3C6FFAB55A7FEC2119BB1515BC08674F5391D7BA9802` (395,017 B, 19:31:24); final B Paper jar `F910CD9EA8AD80F20DCD57CA6A4016E6BCE6383ABF1C9F6CDD76A8173C33DEF4` (395,288 B, 19:55:01); SealEngine.java `31E585687CEB82BD69CDE2E840C839E3CF665F5AB06F458DFB472CE5CC91D206` (both A & B); pre-fix Paper jar `BED3C124458802F962F19F4767D2D90ED9434089E3BB4C856FD48EA4D30C3C4D` (19:00:30); final standalone jar `C85D464C5EEBAF8449BE631A9711D4A0642B6304D445EDB744264A9C5E909747` (381,733 B, 19:31:21); final standalone CSV `CA8744A59C2D270CDB7AE82697711E49B17C646A0D036196F3253D091628A9D3` (19:37:05); SBStress jar `2B71DFC8E593C7A662E393A3D98809131082B6CE84ACB6DCD2565977424E1DBD`.
