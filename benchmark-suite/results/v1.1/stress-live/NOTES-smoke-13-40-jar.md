# Current-jar (13:40:34, 379,063 B, SHA256 846359A1…B929) smoke / reference notes

Not the final jar. This directory preserves the smoke validation of `SBStress.jar` and a reference
wall run on the 13:40:34 jar (the same jar as `results/v1.1/live-smoke`), before the final
engine-opt/Path-B rebuild.

## Smoke runs (paper-stress server, fresh world, RCON 25579)

All 17 geometry-JSON-exact shapes built/verified by `sbstress bench`:
- `bench box5,box10,box16,dumbbell,hall_x 4 64` → DONE 4.47 s (all rows ok=true; dumbbell under the old
  oracle expectation failed silently in the first run; see below).
- `bench box8,box12,box18,box32,hall_y,hall_z,sphere9,utube,net4,shell64,shell128 4 64` → DONE 18.1 s,
  11/11 shapes baseline/toggle/batch/clear ok=true.
- `bench shell200 2 64` → DONE 44.3 s: baseline edit 307.3 ms, notify 18.3 ms, wait 18,356 ms,
  A=7,762,392, groups=1, SEALED; toggle open wait 12.4 / 9.1 ms, close 2.2 / 5.3 ms; batch K=64 open
  wait 16.9 ms, restore 17.2 ms; clear wait 17,074 ms (edit 798 ms, notify 41 ms), A=0 groups=0.

## kbatch shell128 (K sweep, 1 cycle)

| K | open wait ms | close wait ms | open lastApplyMs | close lastApplyMs |
|---:|---:|---:|---:|---:|
| 256 | 100.6 | 19.2 | 99.75 | 17.59 |
| 512 | 124.0 | 41.7 | 121.90 | 37.80 |
| 1024 | 159.2 | 146.9 | 155.52 | 144.97 |
| 2048 | 238.9 | 263.9 | 237.17 | 262.17 |

All oracle checks OK after the `checkOracle` fix for open groups that still contain A (e.g. source
column isolated in a hole → a=true, groupSize=height).

## heavy shell128 10 s K=512

20 open + 20 close ops. open wait p50 171.7, p95 447.3, max 640.1 ms; close wait p50 124.2,
p95 143.9, max 166.4 ms. Every op 56.7–640 ms; oracle OK per op; no errors. First open had lastApplyMs
635.6 ms (warm-up), steady 35–150 ms.

## flood shell128 15 s K=512 (every-tick top toggles)

226 ops / 115,712 edits; monitor 90 samples @~80 ms: max pending 11,264, queue always 0–1,
accepted 43→98, applied 43→98, deferredTicks +396, coalescedSubmits +54, duplicates +0, overloads 0,
resyncs 0, rejectedAttempts 0, discarded 0, lastApplyMs mostly 35–123 ms, pending>0 for ~56 samples.
Drain 392 ms; final A=578,088, OPEN, 1 group, oracle OK; `auditdeep` OK/MATCH. repair (11,288 holes)
wait 1,573 ms → SEALED A=2,000,376; auditdeep OK/MATCH; clear → A=0.

## pauseflood shell128 12 s K=256 (pause → every-tick edits → resume)

Paused mid: accepted=102 applied=101 queue=0/1024 pending=15,875 (all non-source top cells),
deferredTicks +482, duplicates +45,309, slowEpisodes 1, backlog=true. Resume → drain 599 ms,
accepted=103 applied=103, lastApplyMs 286 ms, final A=1,740,816 OPEN 1 group, oracle OK;
auditdeep OK/MATCH; repair → SEALED; clear → A=0.

## step (layer-by-layer build then reverse destroy, one layer/op, wait each)

- box16 y wait: build 18 layers ok=true (SEALED, A=4096, groups=1); destroy 18 layers clearOk=true.
- dumbbell auto=x wait: 37 layers build → SEALED A=1784 groups=2 (892 each); stepwise shows room A
  sealing at layer 13 (A=892, 1 group) then two groups; destroy clearOk=true.
- utube x, net4 x wait: build/destroy ok.
- step box16 y burst (one layer per tick, no per-layer wait; drain): build+destroy ok, 18 layers each.

## wall reference on 13:40 jar (single-block interior wall, 1 op per tick)

- box32 host, W=32: 1,024 blocks, total 51.2 s; wait p50 2.81 ms, p99 5.35 ms, max 5.68 ms;
  closing block wait 3.30 ms; final SEALED, A=31,744, groups=[15,360, 16,384]; auditdeep OK/MATCH.
- shell64 host, W=62 → **3,844 blocks in 192.2 s (avg 50.0 ms/block, tick-bound)**; wait p50 2.85 ms,
  p90 3.95, p95 4.40, p99 5.42, p99.9 6.40, **max 55.46 ms (the closing block; only block > 50 ms)**;
  final SEALED, A=234,484, groups=[115,320, 119,164]; auditdeep OK/MATCH; clear → A=0.
  Conclusion on 13:40 jar: non-closing single-cell A− placements were already ~0.2 ms engine / ~2.8 ms
  wait (tick-bound ~50 ms/block); only the wall-closing split showed up in wait (55 ms).

## Plugin bug found & fixed during smoke (not a Starbeam bug)

- `/sbstress status` deadlocked the main thread because it called `onMain()` from an RCON command
  (which already runs on the main thread). It was changed to delegate directly to `/starbeam status`.
- The dumbbell `plug_open` expectation was wrong: removing the 9 plug barriers makes those cells
  passable & star-closed again, so the merged group is the full interior **1793** (not 1784). The
  bench now expects 1793 and propagates any per-shape failure to the DONE/FAILED marker.
- RCON stop requires authentication; the earlier server_ctl raw-packet stop was replaced by
  `rcon_stop.py` (rconlib). Graceful stop verified: "Stopping server / All dimensions are saved /
  Closing Server", java exits.

## Files

- `smoke-current-jar/` – bench/kbatch/heavy/flood/pauseflood/step/wall CSVs + summaries + console log.
- `current-jar-reference-wall-shell64/` – wall.csv, wall-summary.txt, tick.csv, monitor.csv (3,844 blocks).
- `csv/monitor-smoke-flood.csv`, `csv/monitor-smoke-pauseflood.csv`, `csv/monitor-smoke-wall-shell64.csv`.
- `dryrun-candidate-8065/` – 44 s `bench all 3 256` dry run on the non-final 18:42:52 candidate jar
  (has fastNegation + bridge classes, no Path B): shell64 baseline wait 205 ms, shell128 2,366 ms,
  shell200 10,165 ms; clear shell200 10,293 ms; all 16 other shapes pass; dumbbell plug_open then
  failed the old expectation 1784 vs actual 1793 (fixed).
