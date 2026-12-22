[简体中文](REPORT.zh-CN.md) | **English**

# Starbeam 1.1 — Paper 1.20.1 live smoke test report

- **Date / timezone**: 2026-12-21, Asia/Shanghai (all timestamps below are local, from the Paper console log).
- **Owner**: `live-v11` (subagent), working directory `starbeam-project/benchmark-suite`.
- **Server dir**: `servers/paper-starbeam` (only this server was touched; GC5/Forge servers untouched).
- **Outputs**: `results/v1.1/live-smoke/` (this report, logs, RCON transcript, CSVs, archive/SBM samples, 1.0 backup, analysis scripts).
- **No commits, no starbeam source/test/doc/pom edits, no benchmark-suite harness edits.** The only edits outside outputs were in `servers/paper-starbeam/**` (plugin jar, config, plugin data, world, logs).

## 0. TL;DR

| # | Test | Result |
|---|---|---|
| 1 | 1.1 startup (`Starbeam ready`, v1.1, new config fields, status/topo/coalesce) | **PASS** (all three jars tested) |
| 2 | `/starbeam auditdeep` | **PASS** `verify=OK partitionVsBfsOracle=MATCH` when runtime RUNNING/quiescent |
| 3 | `/starbeam selftest` | **FAIL 2/8 under benchmark `barrier-list: [GLASS]`** — config/policy mismatch, not engine: `SelfTest` builds **STONE** rooms, STONE is PASSABLE when only GLASS is a barrier. **PASS 8/8 with `barrier-list: [GLASS, STONE]`** on the 13:06 jar. On the 13:24:37 jar **FAIL 6/8** (engine regression, see §5.3). On the **final 13:40:34 jar: PASS 8/8** (`SELFTEST PASS passed=8 failed=0`, §2.3). |
| 4 | Archive v2: save / archivecheck / archiveload / auditdeep | **PASS** (groups=1 rev=202; header `#STARBEAM-GROUP-ARCHIVE v2`) |
| 5 | SBM v2: sbm-save / sbm-verify / sbm-info | **PASS** (bytes=443 rev=203 generation=1) |
| 6 | SBBench live: box10, box16, net4, shell64, box5, shell128 | **PASS** on 13:06 jar, 1.0-compiled `SBBench.jar` unchanged (binary compatible); every baseline/toggle/batch verdict as expected |
| 7 | SBBench live `shell200` (2 GB heap) | **PASS on 1.1** where 1.0 timed out: baseline `wait_ms=22927.4`, SEALED, group size 7,762,392, 66 s wall for whole geometry. Not OOM. |
| 8 | 1.1 live < 1.0? | **Yes for large shells** (shell128 baseline total 5002 vs 9089 ms = −45 %; shell64 689 vs 848 ms = −19 %); small shapes at parity / dominated by tick scheduling & warm-up. shell200: 1.1 succeeded, 1.0 failed. |
| 9 | Coalescing / pause+notify (13:06 jar) | **FAIL — server hang → Paper watchdog shutdown.** Real 1.1 bug: retry used 0-delay `runTask` from inside `flush()`; Paper runs it in the same tick → unbounded recursion (`deferredTicks=52820` in <1 s). Log: `server-console-run2-pause-hang.log`. |
| 10 | Coalescing / pause+notify retest (13:24:37 listener-fix jar) | **PASS**: pending=1, deferredTicks grows slowly (5→14→22 over 9 s), no watchdog; resume → pending=0, accepted==applied, quiescent, ABA restore+notify merged (`duplicates=1`), A=24 OPEN then repair A=27 SEALED, auditdeep MATCH. |
| 11 | 13:24:37 jar overall | **REJECTED as final**: listener fix verified, but engine `TINY_GROUP_CELLS=512` change has an `ArrayIndexOutOfBoundsException: Index 4010 out of bounds for length 3920` regression on tiny groups (selftest `s1-open`, and any small-group state change; `auditdeep` → `verify=FAIL`). |
| 12 | Final engine-fixed jar (13:40:34, SHA256 8463…B929) | **PASS on all final checks**: selftest 8/8 PASS; auditdeep OK/MATCH; pause+notify: pending=1, deferredTicks 5→14→22 over 9 s, no hang, resume pending=0 / A=24 OPEN / MATCH, repair A=27 SEALED / MATCH; `build clear` A=0 (8.4 ms); `SBBench box10` DONE (baseline 30.09 ms, all verdicts expected). shell200 not rerun on the final jar. |

Main takeaway: **1.1's live performance win is real (especially shell64/128/200), the archive v2/SBM path works on a live server, and the final 13:40:34 jar passes selftest 8/8, pause+notify coalescing/ABA (no hang, pending preserved, resume drains correctly) and a box10 sanity run.** Two real bugs were found and fixed on the way: (a) the 13:06 coalescing retry used a 0-delay `runTask` inside `flush()`, so a paused/backlogged worker caused same-tick recursion, 52 820 deferrals in <1 s and a Paper watchdog shutdown (fixed in 13:24:37, verified live); (b) the 13:24:37 `TINY_GROUP_CELLS=512` build then threw `ArrayIndexOutOfBoundsException: Index 4010 out of bounds for length 3920` on tiny-group updates (fixed in the final 13:40:34 jar, verified live). Both have logs and explicit retests here.

## 1. Environment, inputs, config, cleanup

| Item | Value |
|---|---|
| OS | Windows 11 (x64), `C:\Users\tenfr\Documents\deepseek-harness\第四工作区` |
| Java | `C:\Program Files\Java\jdk-17\bin\java.exe`, Java HotSpot 17.0.9+11-LTS-201 |
| Paper | `paper-1.20.1-196.jar` (42,330,582 B), git-Paper-196 (MC 1.20.1), offline mode, flat world (`level-type=minecraft\:flat`), `view-distance=4` |
| JVM args | `-Xms1G -Xmx2G -jar paper-1.20.1-196.jar nogui` (default 2 GB heap, same as 1.0 run) |
| RCON | `127.0.0.1:25578`, password `<redacted-local-test-password>`; client written for this run: `rcon.py`; all commands/responses in `rcon-transcript.log` |
| Bridge | `plugins/SBBench.jar` 14,724 B, compiled against the **1.0** API (`bridge-src/SBBenchPlugin.java`, unchanged). No recompile was needed; it ran on every 1.1 jar. |
| Starbeam jars | `13:06:55, 374,027 B` first 1.1 build → main live benchmark/archive + first pause test. `13:24:37, 378,998 B, SHA256 CD6845083C1C97C1C979D19F3AB9406A4FEF0F71224CB22D34EF92328961F336` listener-fix + TINY_GROUP_CELLS build → pause retest; engine regression found. **Final**: `13:40:34, 379,063 B, SHA256 846359A1C0918CF4EE2D899B99D0C861F2890C0C4E469670031B53860449B929` (installed file hash verified) — fixes variable-domain `BinaryStarMap.offset` out-of-bounds (19 neighbor accesses now guarded by `map.contains`) while keeping TINY_GROUP_CELLS=512 → final selftest + pause retest + box10 (`server-console-run7-final.log`). |
| Config (original) | `regions.mode: multi`, preload true, `bench` world `world` origin `(-8,-64,-8)` size `224x320x224`; `policy.mode: barrier-list`, `barrier-list: [GLASS]`; `runtime.queue-capacity: 1024`; archive enabled; `debug.auto-audit: true`. No `runtime.coalesce-window-ms` / `test.center-*` keys were present. |
| Config edits (this run, kept in final config unless noted) | 1) added `runtime.coalesce-window-ms: 250` (explicit; default is also 250, log prints `runtime.coalesceWindowMs=250`). 2) added `test.center-x/y/z: 100` — the default test center is `scan.center` (0,80,800) ⇒ test (0,160,800), **outside the bench region z∈[−8,215]**, so the first selftest built outside every loaded region. 3) temporarily `barrier-list: [GLASS, STONE]` for selftest PASS / shell200 / listener retest (see §2/§4/§5); restored to `[GLASS]` at the end. Final config snapshot: `config-final.yml`. |
| Cleanup of 1.0 data | Moved to `backup-1.0/`: `world/`, `world_the_end/`, `plugins/Starbeam/lang/` (stale 1.0 overrides, old wording), `plugins/SBBench/{DONE,live-results.csv}`, `plugins/Starbeam-1.0.jar`, `logs/`, plus copy of original `config.yml`. Note: this 1.0 server dir contained **no** `group-archive/` or `*.tsv` at all (only `config.yml` + `lang/`), so the "1.1 rejects a v1 group archive" migration path could not be exercised live. |
| 1.0 baseline for comparison | `results/live/paper-live-run1.csv` and `paper-live-run1.log` (kept read-only) |

Launch command (run from `servers/paper-starbeam`, managed background job; log mirrored to `server-console.log`):

```powershell
& 'C:\Program Files\Java\jdk-17\bin\java.exe' -Xms1G -Xmx2G -jar paper-1.20.1-196.jar nogui *> results\v1.1\live-smoke\server-console.log
```

## 2. Startup, status, selftest (13:06 first 1.1 jar)

### 2.1 Startup — PASS

Run 1, clean flat world (moved 1.0 world away). `server-console-run1.log`:

```
[13:13:33 INFO]: [Starbeam] Loading server plugin Starbeam v1.1
[13:13:36 INFO]: Done (6.170s)! For help, type "help"
[13:13:40 INFO]: [Starbeam] Baseline ready: scannedBlocks=16056320 barrierCells=0 scanMs=3137 indexMs=41 rev=1 groups=0 A=0 ... topo[built=0,single=0,multi=0,complex=0,dirty=0] map[pages=3920 allBarrier=0 allPassable=3920 mixed=0 barrierCells=0] ...
[13:13:40 INFO]: [Starbeam] Runtime started: status=RUNNING epoch=1 policy=barrier-list-v1[GLASS,] accepted=0 applied=0 queue=0/1024 ...
[13:13:40 INFO]: [Starbeam] Region bench loaded: [-8..215, -64..255, -8..215] 224x320x224 rev=1 A=0 groups=0 initMs=3208
[13:13:40 INFO]: [Starbeam] Starbeam ready (attempt 1): mode=multi regions=1 loaded=1 | region=bench world=world origin=(-8,-64,-8) domain=224x320x224 epoch=1 status=RUNNING epoch=1 policy=barrier-list-v1[GLASS,] ... | engine: rev=1 groups=0 A=0 AIndex[...] topo[built=0,single=0,multi=0,complex=0,dirty=0] map[pages=3920 allBarrier=0 allPassable=3920 mixed=0 barrierCells=0] batches=0 lastBatchMs=0.000 scanMs=3137 lastBatchAt=1970-01-01T00:00:00Z | sync: events=0 locations=0 sameClassIgnored=0 toggles=0 batches=0 deferredLocs=0 rejectedBatches=0 quiescent=true | oracle=off calls=0 deferred=0 errors=0 oracleMs=0.000 | coalesce: windowMs=250 pending=0 peakPending=0 enqueued=0 duplicates=0 flushes=0 deferredTicks=0 coalescedSubmits=0 rejectedAttempts=0 retriedKeys=0 discarded=0 slowEpisodes=0 maxDeferMs=0.0 avgDeferMs=0.0 backlog=false
```

- Version 1.1 loaded, `Starbeam ready`, config summary prints `runtime.queueCapacity=1024 runtime.coalesceWindowMs=250`.
- New 1.1 metrics present: `topo[built,single,multi,complex,dirty]`, `sync: ... deferredLocs=0 rejectedBatches=0 quiescent=true`, `coalesce: windowMs=250 pending=0 peakPending=0 enqueued=0 duplicates=0 flushes=0 deferredTicks=0 coalescedSubmits=0 rejectedAttempts=0 retriedKeys=0 discarded=0 slowEpisodes=0 maxDeferMs=0.0 avgDeferMs=0.0 backlog=false`.
- **No `reroot`/`anchor` wording anywhere** in startup/status/lastBatch.
- `/starbeam status` (13:13:50) returned the same engine/topo/sync/coalesce line plus `lastBuild=-`; `/starbeam runtime` showed `syncRegions: busyRegions=0 bench=quiescent[...]`.
- `/starbeam help` lists `notify <x> <y> <z>`, `runtime` (via SUBS; help lines show `notify`), `archivecheck`, `archiveload`, `sbm-*`, etc. (`rcon-transcript.log` 13:13:50).

### 2.2 Selftest — first two FAILs were config/test-location, not engine

- Run 1 (13:13:54, original config, test center default **0,160,800**): `SELFTEST FAIL passed=2 failed=6` — all `room5 … A=0 expected baseline 0 + 27`. Reason: `(0,160,800)` is **outside** the `bench` region `[-8..215, -64..255, -8..215]`; `/starbeam build …`/selftest had no region covering the test point. `auditdeep` on A=0 was trivially `verify=OK partitionVsBfsOracle=MATCH`.
- Run 2 (13:15:07, after adding `test.center-*: 100` and restarting, still `barrier-list: [GLASS]`): test now runs at `100,100,100` (inside bench) but still `SELFTEST FAIL passed=2 failed=6`. `/starbeam build room5` returned `toggles=0 A+0 A-0 … groups=0 A=0 ms=0.000`. Reason: `SelfTest`/`buildRoom5` build rooms out of **STONE**; in `barrier-list` policy with only `[GLASS]`, `STONE` is PASSABLE (only GLASS is a barrier), so there is no barrier/A to find. **Not an engine bug.**
- Run 3 (13:21:23, `barrier-list: [GLASS, STONE]`, restart): **`SELFTEST PASS passed=8 failed=0`** (after `/starbeam build clear` removed the leftover room; A=0 baseline):
  ```
  [Starbeam] Starbeam in-world self-test at 100,100,100 (baseline A=0 groups=0; test-area delta assertions)
  [Starbeam]   PASS clean area has no test-area A/groups
  [Starbeam]   PASS room5: A=27, one SEALED group
  [Starbeam]   PASS room5 break: A=24, OPEN, 3 PASSABLE boundary cells (shadow column)
  [Starbeam]   PASS room5 repair: A=27, SEALED again
  [Starbeam]   PASS two rooms: A=18, 2 SEALED groups
  [Starbeam]   PASS door: A=19 and the two rooms merge into one group
  [Starbeam]   PASS S1: A=1, OPEN with six PASSABLE neighbours; Column=63 is not SEALED
  [Starbeam]   PASS cleanup: A=0
  [Starbeam] SELFTEST PASS passed=8 failed=0
  ```
  followed by `auditDeep: verify=OK partitionVsBfsOracle=MATCH`, status `A=0 groups=0 quiescent=true`, `accepted=8 applied=8`.
- `[GLASS, STONE]` does not hurt the benchmark: on the flat world baseline was `barrierCells=0 groups=0 A=0` (STONE ground does not enclose air); `/sbbench run box10` re-run under this policy completed normally (`live-results-box10-glasstone.csv`), and shell200 was run under it (§4).
- All SBBench results in `live-results-main.csv` and `live-results-shell128.csv` were collected under the original **`barrier-list: [GLASS]`** policy, before this change.

### 2.3 Final jar (13:40:34, 379,063 B, SHA256 846359A1…B929) — selftest PASS 8/8

Fresh flat world (previous run6 world moved to `backup-run6-teardown-world/`), `barrier-list: [GLASS, STONE]`, `test.center-*: 100`. `server-console-run7-final.log`, transcript 13:41:15–13:41:26:

- Startup: `Loading server plugin Starbeam v1.1` 13:41:15, `Done (3.494s)` 13:41:17, `Starbeam ready (attempt 1)` 13:41:19 with `baseline scannedBlocks=16056320 barrierCells=0 scanMs=931 indexMs=28 rev=1 groups=0 A=0`, `policy=barrier-list-v1[GLASS,STONE,]`, `runtime.coalesceWindowMs=250`. (scanMs=931 here vs 3137–5621 earlier — warm OS file cache; not a code comparison.)
- `/starbeam selftest` at 13:41:26 — **all 8 PASS**:
  ```
  [Starbeam] Starbeam in-world self-test at 100,100,100 (baseline A=0 groups=0; test-area delta assertions)
  [Starbeam]   PASS clean area has no test-area A/groups
  [Starbeam]   PASS room5: A=27, one SEALED group
  [Starbeam]   PASS room5 break: A=24, OPEN, 3 PASSABLE boundary cells (shadow column)
  [Starbeam]   PASS room5 repair: A=27, SEALED again
  [Starbeam]   PASS two rooms: A=18, 2 SEALED groups
  [Starbeam]   PASS door: A=19 and the two rooms merge into one group
  [Starbeam]   PASS S1: A=1, OPEN with six PASSABLE neighbours; Column=63 is not SEALED
  [Starbeam]   PASS cleanup: A=0
  [Starbeam] SELFTEST PASS passed=8 failed=0
  ```
- `starbeam auditdeep` → `auditDeep: verify=OK partitionVsBfsOracle=MATCH`; `starbeam build clear` → `toggles=0 A+0 A-0 ... groups=0 A=0 ms=0.000`; `starbeam groups` → `groups=0 A=0`; `auditdeep` again OK/MATCH. **The 13:24:37 S1 AIOOBE is fixed; the S1 step and cleanup both PASS.**

## 3. Archive v2 and SBM v2 (13:06 jar, `[GLASS]` policy)

Setup: on the empty world, 98 × `/starbeam set x y z GLASS` built a 5×5×5 glass shell (98 barrier cells) at `(98..102, 98..102, 98..102)` around test center `(100,100,100)` → `A=27`, `groups=1`, `g0 SEALED size=27`; `auditdeep` OK/MATCH. (`/starbeam set` uses the direct admin path, 98 batches; `/starbeam save` saw revision=202 because the earlier SBBench runs had advanced the runtime revision.)

Exact RCON outputs (`rcon-transcript.log` 13:17:32):

```
>>> starbeam save
[Starbeam] [bench] group archive saved: groups=1 revision=202 file=plugins\Starbeam\group-archive\regions\bench\latest.tsv

>>> starbeam archivecheck
[Starbeam] [bench] archive matches current engine: groups=1 revision=202

>>> starbeam archiveload
[Starbeam] [bench] archive loaded: groups=1 revision=202 runtimeRev=203 engine rev=203 groups=1 A=27 AIndex[size=27, densePages=1, denseLookups=435, sparseLookups=23, sparseSize=0] topo[built=0,single=0,multi=0,complex=0,dirty=0] map[pages=3920 allBarrier=0 allPassable=3919 mixed=1 barrierCells=98] batches=202 lastBatchMs=0.052

>>> starbeam auditdeep
[Starbeam] auditDeep: verify=OK partitionVsBfsOracle=MATCH

>>> starbeam sbm-save
[Starbeam] [bench] sbm v2 saved: bytes=443 revision=203 generation=1 mixedPages=1 file=...\plugins\Starbeam\starmap\regions\bench\domain.sbm

>>> starbeam sbm-verify
[Starbeam] [bench] sbm archive matches current engine: revision=203 generation=1 mixedPages=1

>>> starbeam sbm-info
[Starbeam] [bench] sbm: bytes=443 revision=203 generation=1 mixedPages=1 requiredFeatures=0
```

- Archive file first lines (the copy `archive-v2-latest.tsv` is the rev 203 re-save that followed `archiveload`/`sbm-save`; the first save was rev 202 — same v2 format):
  ```
  #STARBEAM-GROUP-ARCHIVE v2
  #engine 1.1 format 1.1 topology pages16
  #world world origin -8 -64 -8 revision 203 epoch 1 policy barrier-list-v1[GLASS,] domain 224 ...
  ```
- Files written: `plugins/Starbeam/group-archive/regions/bench/{groups-rev202.tsv,latest.tsv}` (plus tiny `groups-rev0.tsv` from the empty baseline), `plugins/Starbeam/starmap/regions/bench/{domain.sbm,domain.sbm.prev}`; copies `archive-v2-latest.tsv`, `sbm-v2-domain.sbm`.
- Limits: `archiveload` is the in-process load/verify against the running engine (not a fresh-process reload from disk); the world/engine already matched the archive. No v1 archive existed in this server copy, so cross-version rejection (`v1 rejected`) was not observed. `topo[built=0,...]` stayed zero for the 27-cell group in status (state was still correct: groups=1 A=27 and audit MATCH); not investigated further.

## 4. Live benchmark via SBBench (13:06 jar; `SBBench.jar` compiled against 1.0 API, unchanged)

Commands via RCON, each waited for `plugins/SBBench/DONE` (or `FAILED`):

```
/sbbench run box10,box16,net4,shell64,box5   → DONE 13:16:41   (live-results-main.csv)
/sbbench run shell128                        → DONE 13:17:08   (live-results-shell128.csv)
/sbbench run shell200                        → DONE 13:22:45   (live-results-shell200.csv; under [GLASS, STONE], 2 GB heap)
/sbbench run box10                           → DONE 13:21:29 / 13:21:29 under [GLASS, STONE] (live-results-box10-glasstone.csv)
```

`live-results-main.csv` and `live-results-shell128.csv` are pure `[GLASS]`; `shell200` and the confirmation `box10` were run under `[GLASS, STONE]` after the selftest PASS (baseline A=0; only GLASS is used by SBBench; STONE ground is barrier but does not create A). SBBench's `clear` row hardcodes `build/notify/wait/total = 0` — the real clear cost is not in the CSV (see shell200 note).

### 4.1 Baseline + correctness

1.0 numbers from `results/live/paper-live-run1.csv`; 1.1 from the CSVs above. All times in ms, wall clock.

| geometry | 1.0 build | 1.0 wait | 1.0 total | 1.0 groups/size/verdict | 1.1 build | 1.1 notify | 1.1 wait | 1.1 total | 1.1 groups/size/verdict |
|---|---|---|---|---|---|---|---|---|---|
| box5 | 17.71 | 64.48 | 84.15 | 1 / 125 / SEALED | 0.26 | 0.20 | 14.24 | 14.69 | 1 / 125 / SEALED |
| box10 | 2.46 | 28.29 | 31.34 | 1 / 1000 / SEALED | 4.37 | 2.70 | 71.21 | 78.28 | 1 / 1000 / SEALED |
| box16 | 6.00 | 55.21 | 63.16 | 1 / 4096 / SEALED | 14.04 | 1.44 | 46.60 | 62.08 | 1 / 4096 / SEALED |
| net4 | 2.35 | 58.23 | 61.83 | 1 / 2880 / SEALED | 11.08 | 2.27 | 49.50 | 62.85 | 1 / 2880 / SEALED |
| shell64 | 20.05 | 822.25 | 848.41 | 1 / 238328 / SEALED | 26.92 | 15.68 | 646.63 | 689.23 | 1 / 238328 / SEALED |
| shell128 | 100.82 | 8976.31 | 9089.09 | 1 / 2000376 / SEALED | 98.56 | 18.97 | 4884.74 | 5002.27 | 1 / 2000376 / SEALED |
| shell200 | 201.41 | −1 (90 s timeout) | 258.96 | 0 / 0 / UNAVAILABLE | 544.68 | 115.29 | 22927.43 | 23587.41 | 1 / 7762392 / SEALED |

- **Correctness**: script check over all 1.1 rows (`analyze.py`): every baseline SEALED (`a=true`), every toggle alternates OPEN/SEALED, `batch_open` OPEN, `batch_restore` SEALED, `clear` groups=0 OPEN — **no issues**. 1.0's only issue row is shell200 UNAVAILABLE.
- **Wait includes tick scheduling**: toggle waits have a ~14–16 ms floor (1 server tick ≈ 50 ms worst case, plus worker wake-up), so small-shape differences are noise; these live walls are **not** comparable to kernel compute numbers and are not mixed with them.
- **Warm-up**: in 1.1 the order was box10 first (71 ms baseline wait, JIT/class-load), box5 last (14 ms); 1.0 ran box5 first (64 ms) and box10 second (28 ms). So box10's baseline regression is a first-geometry warm-up artifact, not a steady-state difference; box16/net4 are at parity.

### 4.2 Toggle and batch waits

| geometry | 1.0 toggle wait median [min–max], n | 1.1 toggle wait median [min–max], n | 1.0 batch_open / restore wait | 1.1 batch_open / restore wait |
|---|---|---|---|---|
| box5 | 15.32 [2.23–17.86], 20 | 14.93 [14.09–16.17], 20 | 30.04 / 14.29 | 14.97 / 15.02 |
| box10 | 15.28 [2.74–19.22], 20 | 14.81 [14.16–15.90], 20 | 14.95 / 14.92 | 14.76 / 14.27 |
| box16 | 15.40 [6.91–31.03], 20 | 15.27 [14.37–16.37], 20 | 30.68 / 15.19 | 15.51 / 15.20 |
| net4 | 15.60 [4.28–16.59], 10 | 15.26 [14.95–15.88], 10 | 11.51 / 15.21 | 14.60 / 15.41 |
| shell64 | 17.41 [15.25–282.94], 6 | 15.25 [14.44–15.82], 6 | 47.87 / 15.02 | 30.77 / 14.99 |
| shell128 | 66.39 [7.98–130.84], 4 | 15.44 [15.03–15.57], 4 | 142.63 / 15.71 | 14.62 / 15.35 |
| shell200 | n/a | 38.39 [15.29–61.48], 2 | n/a | 90.99 / 29.85 |

- 1.1's big-shell edits no longer stretch the wait: shell128 toggles 15 ms median vs 66 ms in 1.0; `batch_open` on shell128 14.6 ms vs 142.6 ms; shell200 (2.0M→7.76M A) batch_open 91 ms, restore 30 ms.
- 1.1 shell200: whole `/sbbench run shell200` took **66 s wall** (13:21:39 start → 13:22:45 DONE; per-geometry log lines in `server-console-run3.log`). Reported rows sum to only 23.8 s because the CSV's `clear` row is hardcoded to zero; the status captured right after (`rcon-transcript.log` 13:22:53) shows **`lastApplyMs=38776.102`**, i.e. the clear batch (removing 237,608 barriers, dissolving the 7.76M-cell group) took **≈38.8 s**. JVM working set after the run ≈1.88 GB (no OOM; server stayed quiescent; `auditdeep verify=OK/MATCH`).
- 1.0 shell200: `/sbbench run shell200` at 17:04:32 hit `waitRevision timeout: before=234 now=234` after 90 s (`baseline wait timeout`), then another 60 s clear timeout, DONE at 17:07:04; row is UNAVAILABLE. So **1.1 completes in 2 GB what 1.0 could not**, but 1.1's shell200 is still ~66 s wall end-to-end and takes nearly the whole 2 GB heap — do not read the 23.6 s CSV baseline as total cost.
- Full per-row data: `live-results-main.csv`, `live-results-shell128.csv`, `live-results-shell200.csv`, `live-results-box10-glasstone.csv`; generated tables: `comparison-analysis.md`.

### 4.3 Verdict on "1.1 live < 1.0"

- **Large shapes: clear 1.1 win** — shell64 −18.8 %, shell128 **−45.0 %** baseline total; shell128 edits from ~66/143 ms to ~15 ms; shell200 only completes on 1.1.
- **Small shapes (box5/10/16/net4): parity** within tick-scheduling/warm-up noise; 1.1 medians are tighter (fewer slow outliers).
- These are wall-clock live numbers on one run per version; kernel results (`results/v1.1/perf.csv` etc.) are separate and not mixed in here.

## 5. Coalescing / ABA smoke

### 5.1 13:06 jar — pause + deferred notify → **server hang, watchdog shutdown (bug)**

Sequence (all through RCON; `rcon-transcript.log` 13:18:22–13:19:40, `server-console-run2-pause-hang.log`):

1. State: glass room A=27 SEALED (rev 203), quiescent. `starbeam runtime pause` → "runtime paused: ... accepted=203 applied=203".
2. `forceload add 96 96 112 112` (chunks at 100,100 were unloaded; `/setblock` said "That position is not loaded" before this).
3. `setblock 102 100 100 minecraft:air` → "Changed the block"; `starbeam notify 102 100 100` → accepted=204, applied=203, `busyRegions=1`, `pending=0` (queued while worker paused; not yet deferred).
4. `setblock 100 102 100 minecraft:air`; `starbeam notify 100 102 100`.
5. **Immediately** the server stops responding: log line 104 (13:18:38 WARN):
   ```
   [Starbeam] event bridge coalescing window (250ms) exceeded: still deferring 1 pending position(s); ... | busyRegions=1 bench=busy[status=RUNNING,accepted=204,applied=203,queue=0/1024] | windowMs=250 pending=1 peakPending=96776 enqueued=251977 duplicates=0 flushes=106 deferredTicks=52820 coalescedSubmits=0 rejectedAttempts=0 retriedKeys=0 discarded=0 slowEpisodes=1 maxDeferMs=0.0 avgDeferMs=0.0
   ```
   `deferredTicks=52820` within <1 s (52 820 deferral iterations in the same tick).
6. Paper watchdog then dumps the same main-thread stack every 5 s: line 109 `The server has not responded for 10 seconds!` … **11 thread dumps**, ending line 356 `The server has not responded for 60 seconds!`. Every dump's top frames:
   ```
   Starbeam-1.1.jar//dev.starbeam.paper.StarbeamListener.scheduleFlush(StarbeamListener.java:139)
   Starbeam-1.1.jar//dev.starbeam.paper.StarbeamListener.flush(StarbeamListener.java:172)
   Starbeam-1.1.jar//dev.starbeam.paper.StarbeamListener$$Lambda$5660/...run(Unknown Source)
   org.bukkit.craftbukkit.v1_20_R1.scheduler.CraftTask.run(CraftTask.java:101)
   org.bukkit.craftbukkit.v1_20_R1.scheduler.CraftScheduler.mainThreadHeartbeat(CraftScheduler.java:480)
   ...
   ```
   (later dumps show `CraftScheduler.toString`/`parsePending`/`CraftTask.<init>` because the loop is allocating new tasks).
7. 13:19:40 line 754 `Stopping server` (Paper WatchdogThread) — server saved and exited by itself. My RCON commands at 13:18:39 ("starbeam runtime") and 13:19:40 ("starbeam status") hung ~60 s and returned `plugin is disabled` after the plugin shut down.
8. Restart baseline at 13:21:12 re-scanned the persisted world: `barrierCells=96 groups=1 A=22` (two holes, room OPEN) — consistent with both world edits having been written before the hang.

**Root cause (as confirmed by the 13:24 fix diff):** the deferred branch of `flush()` called `scheduleFlush()` which used `Bukkit.getScheduler().runTask(...)` (0-delay) from inside an already-running sync task. Paper 1.20.1's `CraftScheduler.mainThreadHeartbeat` runs a 0-delay task queued inside a running task in the **same tick heartbeat**, so `flush → scheduleFlush → flush → …` recursed without bound; the worker was paused so the region stayed non-quiescent. Fix: retry scheduling moved to `FlushPolicy` + `runTaskLater(delay>=1 tick)` with monotonic backoff 1→2→5→10 ticks (`scheduleRetry()`), external entry points keep `runTask` and expedite/cancel a waiting delayed retry. Verified in §5.2.

### 5.2 13:24:37 listener-fix jar (SHA256 CD68…F336) — **retest PASS**

Fresh flat world (previous world moved to `backup-s1-regression-world/`), `[GLASS, STONE]`, baseline `A=0 barrierCells=0`. `starbeam set` ×98 GLASS at the 5³ shell → `rev=98 groups=1 A=27 SEALED`, `auditdeep OK/MATCH`. `forceload add 96 96 112 112`. Log: `server-console-run6-listenerfix-selftest-skip.log`; transcript 13:31:39–13:32:10.

| time | action | accepted/applied | pending | deferredTicks | duplicates | slowEpisodes |
|---|---|---|---|---|---|---|
| 13:31:39 | `runtime pause`; `setblock 102 100 100 air`; `notify (102,100,100)` | 99 / 98 (busy) | 0 | 0 | 0 | 0 |
| 13:31:47 (+1.2 s) | after `setblock 100 102 100 air`; `notify (100,102,100)` at 13:31:46 | 99 / 98 | **1** | **5** | 0 | 1 |
| 13:31:51 (+5.2 s) | no further commands | 99 / 98 | 1 | **14** | 0 | 1 |
| 13:31:55 (+9.2 s) | no further commands | 99 / 98 | 1 | **22** | 0 | 1 |
| 13:32:01 | `setblock 100 102 100 glass`; `notify (100,102,100)` | 99 / 98 | 1 | 36 | **1** | 1 |
| 13:32:03 (+1.5 s after resume) | `runtime resume` at 13:32:01 | **99 / 99** (quiescent) | **0** | 37 | 1 | 1 |
| 13:32:10 | `setblock 102 100 100 glass`; `notify (102,100,100)` | 100 / 100 | 0 | 37 | 1 | 1 |

- DeferredTicks growth: **5 → 14 → 22 over 9.2 s** (≈2/s after the 1→2→5→10-tick ramp, not 5×10⁴/s). Only **one** `coalescing window (250ms) exceeded` warning (13:31:46), `slowEpisodes=1`. RCON answered each call immediately; **no thread dump, no "has not responded", no watchdog**.
- After resume (13:32:03): `coalescedSubmits=1 flushes=2 maxDeferMs=15543.9 avgDeferMs=15543.9 backlog=false`; `A=24`, `groups=1`, `g0 OPEN size=24` — the queued first batch broke only `(102,100,100)`; the deferred `(100,102,100)` break+restore pair was merged while pending (`duplicates=1`) and the final world state (GLASS) equals the map, so the diff was a no-op (ABA safe; `sameClassIgnored=1`, `toggles=1`); `auditdeep: verify=OK partitionVsBfsOracle=MATCH`.
- Repair `(102,100,100)` GLASS + notify at 13:32:09 → 13:32:10 status `accepted=100 applied=100 quiescent=true A=27 groups=1`, `at 100 100 100` → `Current(SEALED)`, `g0 SEALED size=27`, `auditdeep verify=OK/MATCH`.
- **Conclusion: the pause/deferral hang is fixed in the 13:24:37 listener code; coalescing, backoff, pending preservation, ABA merge, resume drain and post-resume queries all behave correctly.**

### 5.3 Same 13:24:37 jar — engine TINY_GROUP_CELLS=512 regression (blocks overall acceptance)

This jar also changed the engine (`TINY_GROUP_CELLS=512`). On the same fresh-world run:

- **selftest** (13:27:45, before the listener retest; `server-console-run4-fixedjar-selftest-fail.log`): first 6 checks PASS (clean, room5 A=27, break A=24, repair, two-rooms A=18, door A=19), then **`s1-open` FAIL**:
  `java.lang.IllegalStateException: batch not accepted: REJECTED APPLY_FAILED: java.lang.ArrayIndexOutOfBoundsException: Index 4010 out of bounds for length 3920 (rev=6 runtime status=FAILED epoch=1 policy=barrier-list-v1[GLASS,STONE,] accepted=6 applied=5 queue=0/1024 batches=5 lastApplyMs=0.111)`; `cleanup` FAIL (`A=19`); `SELFTEST FAIL passed=6 failed=2`; `auditdeep` → `verify=FAIL [not ready: status=FAILED ...] partitionVsBfsOracle=DIFF`.
- **Any tiny-group state change fails**: after restart the persisted S1 world gave baseline `A=1 groups=1 barrierCells=6`; `/starbeam build clear` on it immediately failed with the same `Index 4010 out of bounds for length 3920` (rev=1, accepted=1 applied=0); `server-console-run5-clear-tinygroup-fail.log`.
- **Teardown also fails**: on the fresh-world 13:24:37 run, after the successful pause test, removing the 5³ room cell-by-cell with `/starbeam set … AIR` succeeded for 73 cells (A stayed 27) and failed on the 74th (`starbeam set 98 98 100 AIR`) with the same `Index 4010 … length 3920` at rev=174 (`server-console-run6-listenerfix-selftest-skip.log` line 101, full stack in the log: `RegionService.applyWorldEdits:507 ← setSingleBlock:704 ← StarbeamCommand:91`); runtime FAILED.
- Consequently `/sbbench run box10` started at 13:32:20 on this jar could not complete (waitRevision on a FAILED runtime), and the server was stopped at 13:33:48 without a box10 result. **No SBBench row from the 13:24:37 jar is used.**
- Index 4010 vs array length 3920 = 14×20×14 pages for the 224×320×224 domain; it consistently points at a page-index overrun in the tiny-group path (likely one-past in the Y page stride), but the exact line is for engine-core to fix (I did not edit source).

### 5.4 Final jar (13:40:34, 379,063 B, SHA256 846359A1…B929) — pause+notify retest PASS

Fresh flat world baseline `A=0 groups=0`; `[GLASS, STONE]`; startup 13:41:15–19 (scanMs=931). `forceload add 96 96 112 112`, then `/starbeam build room5` at test center (STONE is a barrier under this policy) → `toggles=98 A+27 A-0 ... groups=1 A=27 ms=0.612`, `g0 SEALED size=27`, `auditdeep verify=OK/MATCH`. Same flow as §5.2 (`server-console-run7-final.log`; transcript 13:41:35–13:42:08):

| time | action | accepted/applied | pending | deferredTicks | duplicates | slowEpisodes |
|---|---|---|---|---|---|---|
| 13:41:35 | `runtime pause`; `setblock 102 100 100 air`; `notify (102,100,100)` | 9 / 8 (busy) | 0 | 0 | 0 | 0 |
| 13:41:42 (+1.2 s after 13:41:41 `setblock 100 102 100 air` + `notify`) | sample | 9 / 8 | **1** | **5** | 0 | 1 |
| 13:41:46 (+5.2 s) | sample | 9 / 8 | 1 | **14** | 0 | 1 |
| 13:41:50 (+9.2 s) | sample | 9 / 8 | 1 | **22** | 0 | 1 |
| 13:41:56 | `setblock 100 102 100 glass` + `notify` at 13:41:55 | 9 / 8 | 1 | 36 | **1** | 1 |
| 13:41:58 (+1.5 s after `runtime resume` at 13:41:56) | sample | **9 / 9** (quiescent) | **0** | 37 | 1 | 1 |
| 13:41:59 | `setblock 102 100 100 glass` + `notify` at 13:41:58 | 10 / 10 | 0 | 37 | 1 | 1 |

- DeferredTicks **5 → 14 → 22 over 9.2 s**; only **one** `event bridge coalescing window (250ms) exceeded` warning (13:41:41); **no "has not responded", no thread dump, no watchdog**; RCON answered immediately. Same numbers as the 13:24:37 listener-fix retest, so the listener fix is intact after the engine repair.
- After resume (13:41:58): `coalescedSubmits=1 flushes=2 maxDeferMs=15690.4 avgDeferMs=15690.4 backlog=false`, `groups=1 A=24`, `g0 OPEN size=24`, `at 100 100 100` → `Current(OPEN,reason=NOT_STAR_CLOSED) rev=9 ... A=false`, `auditdeep verify=OK partitionVsBfsOracle=MATCH`.
- After repairing `(102,100,100)` GLASS + notify (13:41:58): 13:41:59 `runtime` `accepted=10 applied=10 quiescent=true`; `at 100 100 100` → `Current(SEALED) rev=10`, `group=g0 SEALED size=27`; `auditdeep OK/MATCH`.
- Cleanup + benchmark sanity: `/starbeam build clear` 13:42:06 → `toggles=98 A+0 A-27 ... groups=0 A=0 ms=8.366`, `auditdeep OK/MATCH`; `/sbbench run box10` → **DONE** (13:42:06→13:42:08; `live-results-box10-final.csv`): baseline `build=2.2342 notify=2.2171 wait=25.6343 total=30.0856 rev=12 SEALED groups=1 group_size=1000 a=true`; toggles alternate OPEN/SEALED (waits ≈15.1–15.4 ms); `batch_open` OPEN groups=2; `batch_restore` SEALED groups=1; `clear` OPEN groups=0. Final status 13:42:08: `accepted=35 applied=35 queue=0/1024 ... groups=0 A=0 ... quiescent=true`, `auditdeep verify=OK/MATCH`. (For reference: 1.0 box10 baseline total 31.34 ms; first 1.1 run 78.28 ms; final jar 30.09 ms. Small-shape numbers are tick/warm-up dominated — same ballpark, not a claim of speed-up.)
- **Final jar: all live checks PASS.** shell200 was *not* rerun on the final jar; the shell200 success in §4 belongs to the 13:06 build.

## 6. Shutdown and cleanup

| run | jar | started | stopped | how |
|---|---|---|---|---|
| 1 | 13:06 | 13:13:26 | 13:14:23 | RCON `stop` after run-1 selftest (test center fix) |
| 2 | 13:06 | 13:14:44 | 13:19:40 | **Paper watchdog** (hang after deferred notify, §5.1); RCON `stop` not usable |
| 3 | 13:06 | 13:20:43 | 13:26:57 | RCON `stop` after selftest PASS + shell200 + `[GLASS,STONE]` runs |
| 4 | 13:24:37 | 13:27:16 | 13:29:46 | RCON `stop` after selftest regression |
| 5 | 13:24:37 | 13:30:0x | 13:30:47 | RCON `stop` after tiny-group clear failure |
| 6 | 13:24:37 | 13:31:10 | 13:33:48 | RCON `stop` after listener retest PASS + teardown regression |
| final | 13:40:34 (SHA256 8463…B929) | ~13:41:10 (log 13:41:15) | 13:42:19 | RCON `stop` (graceful; `Stopping the server` → chunks saved → `Closing Server`) |

- At the end, `paper-starbeam` config is restored to the benchmark policy **`barrier-list: [GLASS]`** (keeping the explicit `runtime.coalesce-window-ms: 250`, `test.center-*: 100` and the other original settings); see `config-final.yml`.
- Processes: only the servers launched here (Paper, `-Xms1G -Xmx2G`) were stopped; **no Paper/`paper-1.20.1-196.jar` Java process left** (checked via `Get-CimInstance Win32_Process -Filter "Name='java.exe'"` command lines). Other agents' Maven/surefire runs are not mine.
- World state at end: fresh run7 `world/` + `world_the_end/` on disk, left after selftest cleanup + `build clear` + SBBench box10 clear; engine at stop `groups=0 A=0 quiescent=true` (verified 13:42:08, before `stop`). The original 1.0 world and all intermediate worlds remain under `results/v1.1/live-smoke/backup-1.0/`, `backup-s1-regression-world/`, `backup-run6-teardown-world/`. `plugins/Starbeam/` at end holds only `config.yml` (restored `barrier-list: [GLASS]`) + bundled 1.1 `lang/`; plugin data written during tests (group-archive v2, SBM, SBBench DONE/live-results.csv) was moved to `final-plugin-data/` as evidence, so the next start rescans cleanly. `plugins/SBBench.jar` + `plugins/Starbeam-1.1.jar` (final) remain installed.
- `backup-1.0/` holds the original 1.0 world, lang, SBBench result, `Starbeam-1.0.jar`, logs, config and the pre-fix 13:06 1.1 jar (`Starbeam-1.1-prefix-1306.jar`).

## 7. Bugs found, limits and things not tested

1. **[FIXED, verified] Pause/defer flush recursion → watchdog kill** (13:06 jar). `SyncBridge.flush()` deferred branch → `scheduleFlush()` → 0-delay `runTask` inside a running task; Paper runs it in the same tick → infinite loop; `deferredTicks=52820` in <1 s, 11 watchdog dumps, server auto-stopped after 60 s. Fixed in 13:24:37 (`FlushPolicy` + `runTaskLater≥1tick`, backoff 1→2→5→10); retested PASS (§5.2). Evidence: `server-console-run2-pause-hang.log` (line 104 warning, 109–355 dumps, 356 60 s, 754 Stopping server), `rcon-transcript.log`.
2. **[FIXED in final 13:40:34, verified] `TINY_GROUP_CELLS=512` AIOOBE** `Index 4010 out of bounds for length 3920` (13:24:37 jar): selftest `s1-open` (A=1 with 6 barriers), clearing/tearing down a 5³ room, any tiny-group state transition → runtime FAILED, `auditdeep verify=FAIL/DIFF`. Not present in 13:06 (selftest 8/8 PASS). Fixed in the final jar (variable-domain `BinaryStarMap.offset` neighbor checks); **final run7: selftest S1 PASS + cleanup PASS, `build clear` of a 27-cell group 8.4 ms, `build room5` 0.612 ms, box10 DONE — no AIOOBE anywhere in `server-console-run7-final.log`.**
3. **Selftest is policy-dependent (test design, not engine)**: `SelfTest`/`buildRoom5`/`two rooms` use `Material.STONE`; under the benchmark's `barrier-list: [GLASS]` policy STONE is PASSABLE, so `toggles=0` and 6 checks fail. It PASSes 8/8 only when STONE is a barrier (`barrier-list: [GLASS, STONE]` or `passable-list`). Also the inherited test center `(0,160,800)` is outside the `bench` region and must be set to `test.center-*: 100`. This cost two restarts; the selftest should either use a configured barrier material or the benchmark config should include STONE.
4. **SBBench CSV `clear` row hardcodes zeros** (`SBBenchPlugin.java:287`): shell200's clear batch is ≈38.8 s (`lastApplyMs=38776.102`) and the whole geometry 66 s, while CSV baseline total says 23.6 s. The bridge is benchmark-suite harness (not edited); mention when quoting shell200.
5. **Not tested / limits**: v1 archive rejection (no v1 archive present in this server copy); fresh-process reload from archive v2/SBM (only in-process archiveload/sbm-verify); `archiveload` after a world change (would be interesting); full paper restart loading SBM warm (`sbm-warm-load: false`); players/login; GC5/Forge untouched; only one run per SBBench configuration (no repeated trials); final jar's shell200 not rerun (lead: not needed). `topo[built=0…]` with live groups seen in status — correctness confirmed by auditdeep, not further investigated.
6. **Bridge compatibility**: `SBBench.jar` compiled against Starbeam 1.0 API (`GroupInfo`, `SealVerdict`, `StarbeamAPI`) loaded and ran unchanged on 1.1 — no `NoSuchMethodError`/`NoClassDefFoundError`; 1.1's `topo`/`coalesce` fields are additive.

## 8. Files in `results/v1.1/live-smoke/`

| file | what |
|---|---|
| `REPORT.md` | this report |
| `rcon.py`, `rcon-transcript.log` | RCON client and complete timestamped command/response transcript (all runs) |
| `server-console-run1.log` | 13:06 jar run 1 (startup, test center outside region, selftest fail) |
| `server-console-run2-pause-hang.log` | 13:06 jar run 2: selftest(stone) + SBBench main/shell128 + archive/SBM + **pause hang/watchdog** |
| `server-console-run3.log` | 13:06 jar run 3: `[GLASS,STONE]` startup, selftest PASS, box10, shell200, shutdown |
| `server-console-run4-fixedjar-selftest-fail.log` | 13:24:37 jar: startup clean, selftest S1 AIOOBE regression |
| `server-console-run5-clear-tinygroup-fail.log` | 13:24:37 jar: `/starbeam build clear` on A=1 fails with same AIOOBE |
| `server-console-run6-listenerfix-selftest-skip.log` | 13:24:37 jar: fresh world, room built, **pause+notify retest PASS**, teardown AIOOBE |
| `server-console.log` | last run's live console = same as `server-console-run7-final.log` (final jar) |
| `live-results-main.csv` | SBBench 1.1: box10, box16, net4, shell64, box5 (13:06 jar, `[GLASS]`) |
| `live-results-shell128.csv` | SBBench 1.1: shell128 (13:06 jar, `[GLASS]`) |
| `live-results-shell200.csv` | SBBench 1.1: shell200 (13:06 jar, `[GLASS,STONE]`, 2 GB) |
| `live-results-box10-glasstone.csv` | SBBench 1.1 box10 under `[GLASS,STONE]` on 13:06 jar |
| (no SBBench CSV for 13:24:37 jar) | box10 on the listener-fix/TINY jar could not complete (runtime FAILED, §5.3); no result used from it |
| `live-results-box10-final.csv` | SBBench 1.1 box10 on final 13:40:34 jar (`[GLASS,STONE]`): baseline 30.09 ms, all verdicts expected |
| `comparison-analysis.md`, `analyze.py` | 1.0-vs-1.1 tables and correctness checks above |
| `archive-v2-latest.tsv`, `sbm-v2-domain.sbm` | samples of the v2 group archive and SBM file from the live save |
| `config-run3-glasstone.yml`, `config-final.yml` | config snapshots with `[GLASS, STONE]` and restored final config |
| `backup-1.0/` | original 1.0 world/lang/SBBench/Starbeam-1.0.jar/logs/config + 13:06 1.1 jar |
| `backup-s1-regression-world/` | world saved after the 13:24:37 S1 AIOOBE, re-scanned as A=1/groups=1 on restart |
| `server-console-run7-final.log` | final 13:40:34 jar: startup, selftest PASS 8/8, pause+notify retest PASS, build clear, box10 DONE, graceful stop |
| `final-plugin-data/` | plugin data written during tests (group-archive v2 with latest rev35/38, SBM, SBBench DONE/live-results.csv), moved out of `plugins/` after the final stop |
| `backup-run6-teardown-world/`, `backup-s1-regression-world/` | worlds left by the 13:24:37 jar AIOOBE regressions (run6 / run4) |

## Appendix — key raw status lines (final jar)

After selftest + clear (13:41:26, `[GLASS, STONE]`):
```
[Starbeam] auditDeep: verify=OK partitionVsBfsOracle=MATCH
[Starbeam] build clear at 100,100,100 -> toggles=0 A+0 A-0 splitAttempts=0 splits=0 merges=0 floodRuns=0 floodCells=0 floodPages=0 bulkComps=0 bulkPages=0 complexPages=0 pagesRebuilt=0 bDirtyGroups=0 fallbackFloods=0 groups=0 A=0 ms=0.000
[Starbeam] groups=0 A=0
```

Pause retest, deferred sample at 13:41:46:
```
[Starbeam] coalesce: windowMs=250 pending=1 peakPending=1 enqueued=2 duplicates=0 flushes=1 deferredTicks=14 coalescedSubmits=0 rejectedAttempts=0 retriedKeys=0 discarded=0 slowEpisodes=1 maxDeferMs=0.0 avgDeferMs=0.0 backlog=true
```

After resume at 13:41:58:
```
[Starbeam] runtime: status=RUNNING epoch=1 policy=barrier-list-v1[GLASS,STONE,] accepted=9 applied=9 queue=0/1024 batches=9 overloads=0 resyncs=0 lastApplyMs=0.156
[Starbeam] syncRegions: busyRegions=0 bench=quiescent[status=RUNNING,accepted=9,applied=9,queue=0/1024]
[Starbeam] coalesce: windowMs=250 pending=0 peakPending=1 enqueued=2 duplicates=1 flushes=2 deferredTicks=37 coalescedSubmits=1 rejectedAttempts=0 retriedKeys=0 discarded=0 slowEpisodes=1 maxDeferMs=15690.4 avgDeferMs=15690.4 backlog=false
[Starbeam] groups=1 A=24
[Starbeam] g0 OPEN size=24
[Starbeam] auditDeep: verify=OK partitionVsBfsOracle=MATCH
```

Final status after box10 (13:42:08):
```
[Starbeam] mode=multi regions=1 loaded=1 | region=bench world=world origin=(-8,-64,-8) domain=224x320x224 epoch=1 status=RUNNING epoch=1 policy=barrier-list-v1[GLASS,STONE,] accepted=35 applied=35 queue=0/1024 batches=35 overloads=0 resyncs=0 lastApplyMs=26.163 | engine: rev=36 groups=0 A=0 ... | sync: events=27 locations=1607 sameClassIgnored=1 toggles=1606 batches=26 deferredLocs=0 rejectedBatches=0 quiescent=true | ... | coalesce: windowMs=250 pending=0 peakPending=728 enqueued=1607 duplicates=1 flushes=27 deferredTicks=37 coalescedSubmits=1 rejectedAttempts=0 retriedKeys=0 discarded=0 slowEpisodes=1 maxDeferMs=15690.4 avgDeferMs=15690.4 backlog=false
[Starbeam] auditDeep: verify=OK partitionVsBfsOracle=MATCH
```

Full, untruncated outputs for every command are in `rcon-transcript.log` and the `server-console-run*.log` files.
