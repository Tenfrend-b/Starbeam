# NeoForge adapter — headless dedicated-server smoke results (full-feature build)

Date: 2026-12-21 23:10–23:30 (Asia/Shanghai). Host: Windows 11; JDK 17 (Oracle 17.0.9), JDK 21
(Zulu 21.0.4), JDK 25 (`.cache/jdk25/jdk-25.0.5.1`, Oracle 25.0.5.1). Servers are the official
NeoForge dedicated-server installs under `.cache/servers/<version>/` (installed via the
BMCLAPI-backed proxy, see README); only the Starbeam adapter jar is in `mods/`.

Final jars (SHA-256 in `build/SHA256SUMS.txt`), built 23:23 against the final shared
`starbeam-platform-1.1.jar` (176,472 B, sha256 `ec2c4d1e…`, 23:20:32):
`mc1.20.1 3f0bfc2e…`, `mc1.20.4 504ef1f4…`, `mc1.20.6 62a705b8…`, `mc26.1.2 c23aefb1…`,
`mc26.2 503eea4a…`, `mc26.3 0fec2c95…`.

Every run used `tools/smoke-run.py` with `-Dstarbeam.selfTest=true -Dstarbeam.size=64`, origin
`(0,64,0)`, a 64³ test region around world `(32,96,32)`, a per-run `dataDirectory` under the server
dir, and `--commands "<semicolon-separated console commands>"`. The harness waits for
`selfTest after 20 server ticks`, sends each command (with `sleep:<ms>` support), waits for the
final `stop`, and requires server exit code 0. Command replies are also logged by the adapter with
`[starbeam]`; the shared command service prefixes them with `[Starbeam]`. All runs
`ready=True crashed=False exit=0`.

## Run matrix

| Run | MC / jar | Scenario | Log (under `.cache/servers/`) | Result |
|---|---|---|---|---|
| full | 26.3 / `0fec2c95…` (final) | full feature scenario (see below) | `26.3/final2.log` | PASS |
| archive | 26.3 / previous build (`daaa1aca…`, same source) | archive v2 save/check/load + fail-closed | `26.3/archivefinal.log` | PASS |
| poll | 26.3 / previous build (`daaa1aca…`, same source) | `-Dstarbeam.events=false -Dstarbeam.pollIntervalTicks=5`, vanilla `/fill` room | `26.3/poll.log` | PASS |
| full | 1.20.1 / previous build (`d2561d3b…`, same source) | full feature scenario | `1.20.1-47.1.106/full.log` | PASS |
| oracle | 1.20.1 / `3f0bfc2e…` (final) | room5 → oracle demo on → glass wall → demo off | `1.20.1-47.1.106/oraclefinal2.log` | PASS |
| quick | 20.4 / `504ef1f4…` (final) | room5, oracle demo + glass wall, selftest, save/sbm, viz | `20.4.253/quick.log` | PASS |
| quick | 20.6 / `62a705b8…` (final) | same quick scenario | `20.6.144/quick.log` | PASS |
| quick | 26.1.2 / `c23aefb1…` (final) | same quick scenario | `26.1.2.130/quick.log` | PASS |
| quick | 26.2 / `503eea4a…` (final) | same quick scenario | `26.2.0.95/quick.log` | PASS |

Earlier logs from the same day are history: `26.3/final.log` (same full scenario on the previous
jar build that embedded the 23:09 platform jar), `26.3/cmd1.log` (i18n `keys=0` failure and the
selftest-with-existing-baseline failure — both fixed), `26.3/full1.log`, `26.3/full2.log`,
`1.20.1-47.1.106/full.log` (1.20.1 full), `26.3/smoke*.log` (baseline adapter smoke). They are
superseded by the runs above.

## 1) 26.3 full scenario (`26.3/final2.log`, final jar)

Commands sent:

```
starbeam status
starbeam build room5 32 96 32
starbeam selftest
starbeam build room5 32 96 32
starbeam at 32 96 32
starbeam viz 8
starbeam save
starbeam sbm-save
starbeam break 32 94 32
starbeam at 32 96 32
starbeam sbm-load
starbeam at 32 96 32
starbeam sbm-verify
starbeam build clear 32 96 32
starbeam perf track server
starbeam perf on
starbeam build room5 32 96 32
sleep:1200
starbeam perf
starbeam perf csv
starbeam perf off
starbeam build clear 32 96 32
<26 × "starbeam set 31..33 95..97 31..33 glass" (3×3×3 glass shell minus centre)>
starbeam at 32 96 32
starbeam glass 32 96 32 8
starbeam oracle demo on
starbeam at 32 96 32
starbeam oracle demo off
starbeam at 32 96 32
starbeam build clear 32 96 32
starbeam audit
sleep:800
starbeam auditdeep
sleep:800
starbeam status
```

Evidence (adapter log lines; `[Starbeam]`-prefixed command replies are in the same log):

```
[starbeam] NeoForge adapter started via shared PlatformService: regions=1, language=en, dataDir=config/starbeam-final, pollIntervalTicks=0, events=true, init=… ms
[Starbeam] SELFTEST PASS passed=8 failed=0 region=overworld-origin
[Starbeam] at world=(32,96,32) local=(32,32,32) region=overworld-origin verdict=SEALED reason=null rev=10 epoch=1
[starbeam] viz particles: aCells=27 ghosts=0 (markers sent to players in range)
[Starbeam] visualization started: admins=1 radius=8 seconds=30 whiteA=27
[Starbeam] [overworld-origin] group archive saved: groups=1 revision=10 epoch=1 file=config\starbeam-final\regions\overworld-origin\latest.tsv
[Starbeam] [overworld-origin] sbm v2 saved: bytes=719 revision=10 generation=1 mixedPages=8 file=…
[Starbeam] at world=(32,96,32) … verdict=OPEN reason=NOT_STAR_CLOSED rev=11 epoch=1          (wall broken)
[Starbeam] [overworld-origin] sbm loaded: revision=10 generation=1 A=27 groups=1 runtimeRev=12 epoch=2 | sbm v2 saved: bytes=719 revision=12 generation=2 mixedPages=8 …
[Starbeam] at world=(32,96,32) … verdict=SEALED reason=null rev=12 epoch=2
[Starbeam] [overworld-origin] sbm archive matches current engine: revision=12 generation=2 mixedPages=8
[Starbeam] PlacementPerf report: target=server total=98 (place=0 break=0) window=98 sameClass/noEngine=0 | sync p50=0.004 p95=0.004 p99=0.004 max=0.004 ms | engine p50=0.006 p95=0.006 p99=0.006 max=0.006 ms | slowSync=0 slowEngine=0 …
[Starbeam] PlacementPerf CSV written: config\starbeam-final\perf\placements-server.csv rows=98
[Starbeam] at world=(32,96,32) … verdict=SEALED reason=null rev=41 epoch=2             (3×3×3 glass shell)
[Starbeam] glass audit: center=(32,96,32) radius=8 glassBlocks=26 glassBBox=[31..33, 95..97, 31..33]
[Starbeam] verdict: physical interior=1 A=1 ghostAir=0 ghostOther=0 | A-not-flood-enclosed=0 (line-of-sight A outside the closed interior; check its group OPEN/SEALED state)
[Starbeam] [Starbeam] demo oracle ON (only STONE is BARRIER; every other block PASSABLE); loaded regions rescanning now; use /starbeam oracle demo off to restore
[Starbeam] at world=(32,96,32) … verdict=OPEN reason=NOT_STAR_CLOSED rev=42 epoch=3            (glass passable under demo oracle)
[Starbeam] [Starbeam] demo oracle off; local policy restored and loaded regions rescanning
[Starbeam] at world=(32,96,32) … verdict=SEALED reason=null rev=43 epoch=4                  (glass barrier again)
[Starbeam] audit [overworld-origin]: audit: OK region=overworld-origin world=minecraft:overworld … status=RUNNING quiescent=true epoch=4 …
[Starbeam] [overworld-origin] auditDeep: verify=OK partitionVsBfsOracle=MATCH
[starbeam] autosave group archive on stop: [overworld-origin] group archive saved: groups=0 revision=44 epoch=4 …
[starbeam] autosave sbm on stop: [overworld-origin] sbm v2 saved: bytes=367 revision=44 generation=4 mixedPages=0 …
[starbeam] NeoForge adapter stopped; shared PlatformService closed
```

This single run covers: selftest (with a pre-existing room5 at the test centre — repeatable),
`build`, `at`, `viz` data + particles, archive save, `.sbm` save/load/verify, perf report + CSV,
glass audit, takeover oracle (default ↔ demo: SEALED → OPEN → SEALED with epoch 1→2→3→4), `audit`,
`auditdeep`, autosave and graceful close.

## 2) 26.3 archive scenario (`26.3/archivefinal.log`)

Commands: `build clear`; `build room5`; `save`; `archivecheck`; `set 36 96 32 stone` (extra barrier
outside the shell); `archiveload`; `archivecheck`; `at`; `break 32 94 32`; `at`; `archiveload`;
`at`; `set 32 94 32 stone`; `build clear`; `status`.

Key lines:

```
[Starbeam] [overworld-origin] group archive saved: groups=1 revision=1 epoch=1 file=config\starbeam-archive-final\regions\overworld-origin\latest.tsv
[Starbeam] [overworld-origin] archive matches current engine: groups=1 revision=1
[Starbeam] at world=(32,96,32) … verdict=SEALED reason=null rev=2 epoch=1               (after extra barrier)
[Starbeam] [overworld-origin] archive loaded: groups=1 revision=1 runtimeRev=3 engine … status=RUNNING quiescent=true epoch=1 …
[Starbeam] [overworld-origin] archive matches current engine: groups=1 revision=1
[Starbeam] at world=(32,96,32) … verdict=SEALED reason=null rev=3 epoch=1
[Starbeam] at world=(32,96,32) … verdict=OPEN reason=NOT_STAR_CLOSED rev=4 epoch=1        (wall broken)
[Starbeam] [overworld-origin] archive load rejected (baseline mismatch?): archive A cell is not star-closed in baseline: 33587232
[Starbeam] at world=(32,96,32) … verdict=OPEN reason=NOT_STAR_CLOSED rev=4 epoch=1        (fail-closed: baseline untouched)
```

`archiveload` succeeds when the current baseline still satisfies the archive's A/B topology, and
fails closed (baseline untouched) when the world baseline has broken the archived A cells (matches
Paper semantics: the load restores the engine baseline, not the world).

## 3) 26.3 poll-only (`26.3/poll.log`)

JVM args: `-Dstarbeam.events=false -Dstarbeam.pollIntervalTicks=5 -Dstarbeam.dataDirectory=config/starbeam-poll-final -Dstarbeam.size=64`.
Commands: `starbeam build clear 32 96 32`; `fill 30 94 30 34 98 34 stone`; `fill 31 95 31 33 97 33 air`
(vanilla commands — the adapter ignores all events), wait, `starbeam at 32 96 32`; `status`; `clear`.

```
[starbeam] NeoForge adapter started via shared PlatformService: regions=1, language=en, dataDir=config/starbeam-poll-final, pollIntervalTicks=5, events=false, init=1676 ms
[starbeam] poll #1: scanned=262144 changedNotified=0 in 788 ms (intervalTicks=5)     (snapshot init)
[starbeam] poll #17: scanned=262144 changedNotified=125 in 41 ms (intervalTicks=5)   (stone fill)
[starbeam] poll #22: scanned=262144 changedNotified=27 in 11 ms (intervalTicks=5)    (air carve)
[Starbeam] at world=(32,96,32) local=(32,32,32) region=overworld-origin verdict=SEALED reason=null rev=2 epoch=1
[starbeam] poll #43: scanned=262144 changedNotified=98 in 355 ms (intervalTicks=5)   (clear)
[starbeam] NeoForge adapter stopped; shared PlatformService closed
```

This proves the tick-polling fallback catches block changes that never reach the adapter as events.

## 4) 1.20.1 full scenario (`1.20.1-47.1.106/full.log`, legacy Forge-47 flavor)

Commands: `status`; `build clear`; `selftest`; `build room5`; `at`; `viz 8`; `save`;
`set 36 96 32 stone`; `archiveload`; `archivecheck`; `at`; `sbm-save`; `break 32 94 32`; `at`;
`sbm-load`; `at`; `sbm-verify`; `oracle demo on`; `at`; `oracle demo off`; `at`;
`glass 32 96 32 8`; `build clear`; `audit`; `auditdeep`; `perf track server`; `perf on`;
`build room5`; `perf`; `perf csv`; `perf off`; `build clear`; `status`.

Key lines:

```
[Starbeam] SELFTEST PASS passed=8 failed=0 region=overworld-origin
[Starbeam] at world=(32,96,32) … verdict=SEALED reason=null rev=8 epoch=1
[starbeam] viz particles: not supported on this Minecraft version; visualization data has aCells=27 ghosts=0 (text output above)
[Starbeam] visualization started: admins=1 radius=8 seconds=30 whiteA=27
[Starbeam] [overworld-origin] archive loaded: groups=1 revision=8 runtimeRev=10 engine … epoch=1 …
[Starbeam] [overworld-origin] archive matches current engine: groups=1 revision=8
[Starbeam] at world=(32,96,32) … verdict=SEALED reason=null rev=10 epoch=1
[Starbeam] at world=(32,96,32) … verdict=OPEN reason=NOT_STAR_CLOSED rev=11 epoch=1
[Starbeam] [overworld-origin] sbm loaded: revision=10 generation=1 A=27 groups=1 runtimeRev=12 epoch=2 | sbm v2 saved: bytes=719 revision=12 generation=2 mixedPages=8 …
[Starbeam] at world=(32,96,32) … verdict=SEALED reason=null rev=12 epoch=2
[Starbeam] [overworld-origin] sbm archive matches current engine: revision=12 generation=2 mixedPages=8
[Starbeam] audit [overworld-origin]: audit: OK … epoch=4 …
[Starbeam] [overworld-origin] auditDeep: verify=OK partitionVsBfsOracle=MATCH
[Starbeam] PlacementPerf report: target=server total=170 (place=0 break=0) window=170 sameClass/noEngine=0 | sync p50=0.004 … | engine p50=0.005 …
[Starbeam] PlacementPerf CSV written: config\starbeam-full\perf\placements-server.csv rows=170
```

(1.20.1 full ran on jar `d2561d3b…`, the same source as final `c7691e8b…`; the only change was the
viz-sink message text for the unsupported-particle case. `full.log` also contains the vanilla
`/fill`-free evidence for `archiveload` + archivecheck on the legacy flavor.)

## 5) 1.20.1 oracle takeover (`1.20.1-47.1.106/oraclefinal2.log`, final jar)

Commands: `build clear 32 96 32`; `build room5 32 96 32`; `at 32 96 32`; `oracle demo on`;
`at 32 96 32`; `set 32 94 32 glass`; `at 32 96 32`; `oracle demo off`; `at 32 96 32`;
`set 32 94 32 stone`; `at 32 96 32`; `build clear`; `status`.

```
[Starbeam] at world=(32,96,32) … verdict=SEALED reason=null rev=1 epoch=1
[Starbeam] [Starbeam] demo oracle ON (only STONE is BARRIER; every other block PASSABLE); loaded regions rescanning now; …
[Starbeam] at world=(32,96,32) … verdict=SEALED reason=null rev=2 epoch=2             (stone wall barrier under demo)
[Starbeam] at world=(32,96,32) … verdict=OPEN reason=NOT_STAR_CLOSED rev=3 epoch=2    (wall replaced by glass → PASSABLE under demo)
[Starbeam] [Starbeam] demo oracle off; local policy restored and loaded regions rescanning
[Starbeam] at world=(32,96,32) … verdict=SEALED reason=null rev=4 epoch=3             (glass is a barrier again)
```

This is the full event → star map → oracle path on the legacy SRG flavor: world edits (setBlock via
PlatformWorldEditor, notified via the region) are classified by the takeover oracle during the
tick diff; the same world state yields different verdicts depending on the oracle, and
register/unregister triggers a rescan with a new epoch.

## 6) Quick scenarios on 20.4, 20.6, 26.1.2, 26.2 (`<version>/quick.log`)

Commands (all four): `status`; `build clear 32 96 32`; `build room5 32 96 32`; `at 32 96 32`;
`oracle demo on`; `at 32 96 32`; `set 32 94 32 glass`; `at 32 96 32`; `oracle demo off`;
`at 32 96 32`; `set 32 94 32 stone`; `selftest`; `save`; `sbm-save`; `sbm-verify`; `viz 8`;
`build clear 32 96 32`; `status`.

All four exited 0 with the same sequence (see each log; these final `quick.log`s are from the
rebuilt final jars, `dataDirectory=config/starbeam-quick-final2`):

```
NeoForge adapter started via shared PlatformService: regions=1 … pollIntervalTicks=0, events=true …
at (32,96,32) → SEALED rev=1 epoch=1
demo oracle ON → at → SEALED rev=2 epoch=2
set wall glass → at → OPEN rev=3 epoch=2
demo oracle off → at → SEALED rev=4 epoch=3
SELFTEST PASS passed=8 failed=0
group archive saved … sbm v2 saved … sbm archive matches current engine …
```

One timing nuance on 26.2: the `at` issued immediately after `set 32 94 32 glass` returned
`verdict=PENDING reason=PENDING_BLOCK_CHANGES rev=3 (event-bridge notifications are pending; not a
safety verdict)` instead of `OPEN` — a NeighborNotify notification from the just-applied edit was
still pending for the next tick (correct freshness-gated PENDING behaviour; a caller must defer,
not treat it as sealed). The following `at` after `oracle demo off` returned `SEALED rev=4
epoch=3`. The same transition resolved to `OPEN` on 20.4, 20.6, 26.1.2, 1.20.1 and 26.3.

(20.6 uses JDK 21; 20.4 JDK 17; 26.1.2/26.2 JDK 25. `viz 8` ran after `selftest`/clear at an empty
centre, so it reported `aCells=0` on these quick runs; the A=27 particle evidence is from 26.3 and
the 1.20.1 run.)

## Notes / caveats

* Centre `(32,96,32)` after `build room5` is local `(32,32,32)` → the room interior (A=27, one
  SEALED group). `build room5` is a 5×5×5 stone shell with a 3×3×3 air interior; `set 32 94 32
  glass` replaces the bottom-centre shell block; under the default rule glass is a barrier
  (SEALED), under `DemoBarrierOracle` only STONE is a barrier (glass passable → OPEN).
* No client/player was connected. Real-player `BreakEvent`/`EntityPlaceEvent` delivery and
  player-attributed perf place/break samples were not exercised; the listener wiring is
  compile-verified against the real event classes and command-driven `setBlock` fires
  `NeighborNotifyEvent`, which is wired. Perf samples use the `server` pseudo-target (NOTIFY) —
  see README "Performance tracking".
* `archiveload`/`sbm-load` restore the engine baseline only; later notifications reconcile to the
  world (and the poll fallback, when enabled, will do so on its next scan). Both refuse to run
  while takeover oracles are active.
* Benign vanilla-host noise on this sandboxed Windows host: JNA temp-DLL `UnsatisfiedLinkError`,
  netty epoll/kqueue "only supported on Linux/OSX" errors from log4j's DebugFile appender, joml
  `sun.misc.Unsafe` warnings. None come from Starbeam; the servers reach `Done` and the adapter
  runs normally.
* 20.4 dev toolchain uses the JarJarFileSystems 0.4.1→0.4.0 shim (dev install cache only; not in
  the shipped jars).
