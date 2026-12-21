# Starbeam 1.1 — NeoForge adapter (full-feature distribution)

NeoForge adapter with the **full Paper-equivalent feature set**, built on the shared
`starbeam-platform` service layer (`PlatformService`): multi-region overworld hosting, group
archive v2 + `.sbm` v2 persistence, the complete `/starbeam` command set, takeover oracles,
complete block-event coverage plus an adapter-owned tick **polling fallback**, per-edit performance
tracking, i18n (en / zh-CN / zh-TW), glass-house audit and visualization data + particles.

Six target jars, one source tree. The adapter itself is **thin wiring**: world views + event/tick
forwarding + Brigadier command bridge; every feature lives in the shared, loader-neutral
`starbeam-platform` service (also used by the other non-Paper adapters).

## Artifact matrix (final build 2026-12-21 23:23 +08:00)

Jars are in [`dist/platforms/neoforge/`](../../dist/platforms/neoforge/) (git-ignored; `build/BUILD-REPORT.txt` + `build/SHA256SUMS.txt`).
Base artifacts: final shared `starbeam-platform-1.1.jar` (176,472 B, sha256
`ec2c4d1e19151ca95195b67eb1e0f43d4b432a2b6a07f8a7f1ba6f951ca9f16b`, built 23:20:32 — includes
`PlatformBundledLang` i18n and the self-test baseline fix), `starbeam-engine`,
`starbeam-core`, `starbeam-bridge` — all four shaded into every jar. All jars: 170 classes, 197
zip entries.

| MC | NeoForge | JDK / class | Event flavor | Metadata file | Jar | Size (B) | SHA-256 |
|---|---|---|---|---|---|---|---|
| 1.20.1 | 47.1.106 (Forge-47 fork) | 17 / 61 | `net.minecraftforge.*`; `TickEvent.Phase.END`; `BlockEvent.BreakEvent`; SRG names in 2 classes | `META-INF/mods.toml` | `Starbeam-1.1-neoforge-mc1.20.1.jar` | 442121 | `3f0bfc2eb7b01a9c3551154e08ed6f90f25fe7776a99bfa920b05cdf9ae5c485` |
| 1.20.4 | 20.4.253 | 17 / 61 | `net.neoforged.*`; `TickEvent.Phase.END`; `BlockEvent.BreakEvent` | `META-INF/mods.toml` | `Starbeam-1.1-neoforge-mc1.20.4.jar` | 442175 | `504ef1f49941b0a2631205123651bf16ab66564e65d149f2960dfa23301b61e6` |
| 1.20.6 | 20.6.144 | 21 / 65 | `ServerTickEvent.Post`; `BlockEvent.BreakEvent`; `PermissionSet`/`hasPermission(2)` | `META-INF/neoforge.mods.toml` | `Starbeam-1.1-neoforge-mc1.20.6.jar` | 442147 | `62a705b8a673978a522f28d86dd81c683ea029f18c05824f8cfa687934ea3773` |
| 26.1.2 | 26.1.2.130 | 25 / 69 | `ServerTickEvent.Post`; `event.level.block.BreakBlockEvent`; `PermissionSet` (`COMMANDS_GAMEMASTER`) | `META-INF/neoforge.mods.toml` | `Starbeam-1.1-neoforge-mc26.1.2.jar` | 442265 | `c23aefb10b78c1c7312277fd1d5c532872554ffbdd56e860c77f2b95c5f94a01` |
| 26.2 | 26.2.0.95 | 25 / 69 | same as 26.1.2 | `META-INF/neoforge.mods.toml` | `Starbeam-1.1-neoforge-mc26.2.jar` | 442264 | `503eea4a2c1ba5aecc0ac1adcffe2425c59cfe09daa5574c7109b29e25d6f2f4` |
| 26.3 | 26.3.0.119 | 25 / 69 | same as 26.1.2 | `META-INF/neoforge.mods.toml` | `Starbeam-1.1-neoforge-mc26.3.jar` | 442264 | `0fec2c95d84a3c436755a4e0d68ab36ee89d53463793386eea6daac7a5e3a91e` |

`1.21.x` is not a target. One jar per MC version — the `starbeam` modId collides if two are
installed. `platforms/neoforge/.cache/baseline-build/` keeps the earlier minimal baseline jars
(281 KB, pre-full-feature) for reference; `build/` is the full-feature delivery.

## Feature coverage (all six versions; differences noted)

| Area | Provided via | Notes |
|---|---|---|
| Multi-region | `PlatformService` + `NeoForgeWorldFactory` | one overworld world name (`minecraft:overworld`), any number of configured regions; `regions=`/`defaultRegion=`; runtime `region create/remove/load/unload/reload/loadall/unloadall`; events routed by coordinates; `service.api(world)` world-coord multi-region API |
| Complete commands | shared `PlatformCommandService` + Brigadier `/starbeam` | full list below; console or OP level ≥ 2 (`starbeam.admin`); tab completion; i18n replies |
| Group archive v2 | `GroupArchive` + `PlatformRegion.saveArchive/checkArchive/loadArchive` | `<dataDir>/regions/<id>/latest.tsv` + `groups-rev<rev>.tsv`; autosave on stop; fail-closed on v1 archives / baseline mismatch; disabled during takeover rescan |
| `.sbm` v2 | `SbmV2Writer`/`SbmV2Reader` + `saveSbm/verifySbm/loadSbm/sbmInfo` | `<dataDir>/regions/<id>/starmap/domain.sbm`; raw or deflate (`sbmDeflate`); full-map load + re-stamp; verify against applied map/epoch/revision |
| Takeover oracle | shared service manager + `DemoBarrierOracle` | external oracles via `StarbeamNeoForge.registerBlockStateOracle(...)`; service-level applies to every loaded/future region; register/unregister → next tick rescan (new epoch, PENDING meanwhile); `/starbeam oracle status|stats|demo on|demo off|clear` |
| Block events | flavor listeners (below) | Break, EntityPlace, NeighborNotify, Explosion.Detonate → `service.notifyBlockChanged(world,wx,wy,wz)` (coalescing bridge) |
| Tick polling fallback | adapter `NeoForgeService.poll` | opt-in `-Dstarbeam.pollIntervalTicks=N`; diffs block-kind snapshot (AIR/GLASS/STONE/other) of each loaded region, notifies changed world positions; `-Dstarbeam.events=false` gives a poll-only mode; independent of oracles (host still classifies via oracle) |
| Performance tracking | shared `PlatformPerfTracker` | adapter calls `trackBreak` (BreakEvent player), `trackPlace` (EntityPlace player) and `trackEdit("NOTIFY","server",…)` for console/headless `perf track server`; `/starbeam perf report|csv|reset|on|off|track <player>`; CSV under `<dataDir>/perf/` |
| i18n | shared `PlatformMessages` + generated `NeoForgeBundledLang` | en, zh-CN, zh-TW; `STARBEAM_LANG` env > `-Dstarbeam.lang` > config `language`; `<dataDir>/lang/*.yml` override; adapter writes embedded presets there at start (FML's mod class loader does not expose jar `/lang/*.yml`; verified keys resolve) |
| Glass-house audit | shared `GlassHouseAudit` | `/starbeam glass [radius]` or `/starbeam glass <x> <y> <z> [radius]`; independent flood fill vs A groups; reports glassBlocks/bbox/verdict |
| Visualization data + particles | shared `VisualizationData` + `NeoForgeVisualizationSink` | `/starbeam viz [radius] [seconds] [ghost]` / `viz stop`; shared data always printed; on 20.4/20.6/26.x the sink sends END_ROD (A cells) / FLAME (ghosts) through `ServerLevel.sendParticles`; **1.20.1:** data text only (no particle mapping in the legacy world view) |
| Selftest / audit | shared `PlatformSelfTest`, `PlatformRegion.audit/auditDeep` | `/starbeam selftest` (8 checks: room5, wall break/repair, two rooms, door, S1, cleanup), `/starbeam audit`, `/starbeam auditdeep` (`verify=OK partitionVsBfsOracle=MATCH`) |
| Public API | `StarbeamNeoForge` static facade + shared API views | `api()` world-coord multi-region; `apiForRegion(id)` local-coord; notify world coords; oracle registration; `regionIds()`, `defaultRegionId()`, `pollingStats()`, `oracleStats()` |

## Commands (`/starbeam …`, console or OP level ≥ 2)

Implemented by the shared `PlatformCommandService` (same set on every adapter/version); the
NeoForge flavor only bridges Brigadier ↔ `PlatformCommandSource` and adds tab completion.
`/starbeam` with no arguments prints help.

```
status | groups [limit] [region] | at <x y z> | set <x y z> <block> | break <x y z>
build <room5|room9|two|s1|clear> [x y z] | selftest
audit | auditdeep | save [region] | archivecheck [region] | archiveload [region]
sbm-save [region] | sbm-verify [region] | sbm-load [region] | sbm-info [region]
regions | region <list|info|load|unload|reload|loadall|unloadall|remove|create> ...
oracle [status|stats|demo on|demo off|clear] | notify <x y z>
perf [report|status|csv|reset|on|off|track <player>]
glass [x y z] [radius] | viz [radius] [seconds] [ghost] | viz stop
api [x y z] | runtime [pause|resume] | bench [side] [cycles] | reload | help
```

* `set` block kinds: `stone` / `barrier` / `ground` → STONE, `glass` → GLASS, `air` / `clear` →
  AIR (also `minecraft:`-prefixed names accepted by the NeoForge editor).
* `build` coordinates are **world** coordinates; `at`/`set`/`break`/`notify`/`glass`/`viz` use
  world coordinates too (the shared service maps to region-local). Optional `[x y z]` on `build`
  defaults to the region `testCenter` (region centre).
* `selftest` clears/rebuilds test geometry around the test centre and restores the pre-test A
  count; it can be run even when a sealed room already exists at the centre (verified).
* `archivecheck`/`sbm-verify` compare against the current applied state; `archiveload`/`sbm-load`
  restore the engine baseline (Paper semantics: the world is not rewritten by the load; later world
  edits/notifications reconcile to the world; both fail closed on mismatch).
* `reload` (and `region reload <id>`) rebuilds region baselines from the live world. `region
  create <id> <ox> <oy> <oz> <sx> <sy> <sz> [owner]` adds a runtime region (world is the default
  world); `remove`/`load`/`unload` manage bindings. `/starbeam runtime pause|resume` pauses/resumes
  region workers for diagnostics.
* `bench` is the shared micro-benchmark command (not exercised in the headless runs beyond being
  registered).

## Configuration

File `config/starbeam-neoforge.properties` (override with `-Dstarbeam.config=<path>`); JVM system
properties `-Dstarbeam.<key>=…` override individual keys. Defaults in brackets.

```properties
# multi-region: id:originX,originY,originZ,sizeX,sizeY,sizeZ;...   [overworld-origin:0,64,0,128,128,128]
regions=spawn:0,64,0,128,128,128;dome:512,64,512,64,64,64
defaultRegion=spawn          # [first region]
language=en                  # en | zh-CN | zh-TW   [en]  (env STARBEAM_LANG wins)
dataDirectory=config/starbeam  # archives, sbm, perf CSV, lang overrides  [config/starbeam]
pollIntervalTicks=0          # tick polling fallback every N ticks; 0=off  [0]; O(volume) server-thread scan
events=true                  # false = ignore block/tick events for notifications (poll-only test) [true]
autosave=true                # save group archive + .sbm for loaded regions on server stop [true]
preload=true                 # load all configured regions at server start [true]
queueCapacity=1024           # runtime queue per region [1024]
coalesceWindowMs=250         # event-bridge coalescing window [250]
```

Legacy single-region properties remain supported when `regions=` is absent: `originX/originY/originZ`,
`sizeX/sizeY/sizeZ`, cubic `size`, `regionId`; JVM `-Dstarbeam.size=64`, `-Dstarbeam.origin.x=0`,
`-Dstarbeam.origin.y=64`, `-Dstarbeam.origin.z=0`, `-Dstarbeam.regionId=…`, plus the shared keys
`-Dstarbeam.dataDirectory=…`, `-Dstarbeam.pollIntervalTicks=…`, `-Dstarbeam.events=false`,
`-Dstarbeam.language=zh-CN`, `-Dstarbeam.autosave=false`, `-Dstarbeam.preload=false`,
`-Dstarbeam.queueCapacity=…`, `-Dstarbeam.coalesceWindowMs=…`, `-Dstarbeam.selfTest=true`.

* Region sizes are clamped to 1..1024; the shared layer page-rounds as needed. Regions must be in
  the overworld and inside loaded/generated chunks/build height. Multiple regions may be adjacent
  but must not overlap (the shared service rejects overlap at load).
* `dataDirectory` is relative to the server working directory (e.g.
  `<server>/config/starbeam/`); archives + `.sbm` live under `regions/<id>/…`, perf CSV under
  `perf/`, lang overrides under `lang/`.
* `-Dstarbeam.selfTest=true` is an adapter diagnostic: logs region summary + centre query after
  start and after 20 server ticks (kept from the baseline; commands are the primary test surface).
* Changing config requires a server restart (or `/starbeam reload` for world/config reload paths;
  add/remove regions at runtime with `/starbeam region …`).

## Architecture

```
NeoForge server thread                                      shared PlatformService
──────────────────────                                      ───────────────────────
@Mod StarbeamNeoForge (per flavor)
 ├─ ServerStarting/Started ─> NeoForgeService.start(server, overworld)
 │      ├─ NeoForgeConfig.load()           (regions=…, defaultRegion=…, language, …)
 │      ├─ NeoForgeBundledLang.install(dataDir)   (writes <dataDir>/lang/*.yml; FML resources workaround)
 │      ├─ new PlatformService(PlatformServiceConfig)
 │      ├─ setWorldFactory(NeoForgeWorldFactory(level))   RegionSpec -> NeoForgePlatformWorld
 │      ├─ addRegion(spec) for each config region
 │      ├─ register pending takeover oracles (before init -> initial scan uses them)
 │      ├─ setVisualizationSink(NeoForgeVisualizationSink)
 │      └─ init() -> per region PlatformRegion + PlatformHost.start() scan
 ├─ ServerTickEvent END/Post ─> NeoForgeService.tick()
 │      ├─ poll fallback every N ticks (block-kind snapshot diff -> notifyBlockChanged)
 │      └─ service.tick()  (flush event bridge, tick hosts, perf finalize, rescan due)
 ├─ BlockEvent.BreakEvent / BreakBlockEvent ─> notify + perf.trackBreak(player)
 ├─ BlockEvent.EntityPlaceEvent ─────────────> notify + perf.trackPlace(player)
 ├─ BlockEvent.NeighborNotifyEvent ──────────> notify (+ perf "server" pseudo-target)
 ├─ ExplosionEvent.Detonate ─────────────────> notify all affected positions
 ├─ RegisterCommandsEvent ─> /starbeam <greedy args> -> service.commands().execute(source, args)
 └─ ServerStoppingEvent ─> autosave (archive + .sbm) then service.close()
```

* `NeoForgeService` (shared): lifecycle, world-level event filtering (`ServerLevel` identity),
  polling fallback, oracle pre-start registry, pre-start API view (`UNAVAILABLE(NOT_STARTED)`),
  perf hooks, autosave, selfTest logging.
* `NeoForgePlatformWorld` (modern: 20.4/20.6/26.x; legacy: 1.20.1): live `ServerLevel` view
  implementing `PlatformWorld` (`isPassable`, `blockType`, `isGlass`), `PlatformWorldEditor`
  (`isWritable`, `setBlock(local x,y,z,"AIR"|"STONE"|"GLASS")`) and, on modern versions,
  `NeoForgeParticles` (`ServerLevel.sendParticles`). Default rule: air passable; fluid with empty
  collision shape passable; everything else barrier (fail-closed). No snapshots cached.
* `NeoForgeWorldFactory`: maps `RegionSpec`s in `minecraft:overworld` to world views; rejects other
  worlds.
* `NeoForgeBundledLang` (generated by `tools/gen_lang_embed.py` from the shared
  `starbeam-platform/src/main/resources/lang/*.yml`): embeds en/zh-CN/zh-TW as base64 and writes
  them to `<dataDir>/lang/*.yml` before service init. Reason: NeoForge/FML's mod class loader does
  not expose mod-jar `/lang/*.yml` resources to `PlatformMessages.class.getResourceAsStream`, which
  showed up as `keys=0` and raw `cmd.*` keys. The shared layer also embeds its own presets
  (`PlatformBundledLang`); the adapter fallback is retained and harmless.
* `StarbeamNeoForge` (4 flavor source sets, ~250–300 lines each): `@Mod("starbeam")` entrypoint,
  event listeners, perf hooks, Brigadier registration, feedback (logged + `sendSuccess`).
  `StarbeamNeoForge extends StarbeamNeoForgeApi` so the static facade methods are inherited.

### Version differences handled

| | 1.20.1 | 1.20.4 | 1.20.6 | 26.1.2 / 26.2 / 26.3 |
|---|---|---|---|---|
| Packages | `net.minecraftforge.*` (Forge-47 fork) | `net.neoforged.*` | `net.neoforged.*` | `net.neoforged.*` |
| `@Mod` | `net.minecraftforge.fml.common.Mod` | `net.neoforged.fml.common.Mod` | same | same |
| Tick END | `TickEvent.ServerTickEvent` + `Phase.END` | same | `ServerTickEvent.Post` | `ServerTickEvent.Post` |
| Break event | `BlockEvent.BreakEvent` | `BlockEvent.BreakEvent` | `BlockEvent.BreakEvent` | `event.level.block.BreakBlockEvent` |
| Command feedback | `m_288197_(Supplier<Component>, boolean)` | `sendSuccess(Supplier<Component>, boolean)` | same | same |
| Permission | `hasPermission(2)` = `m_6761_(2)` | `hasPermission(2)` | `hasPermission(2)` | `permissions().hasPermission(Permissions.COMMANDS_GAMEMASTER)` |
| Command builders | `Commands.m_82127_` (literal), `m_82129_` (argument) | `Commands.literal/argument` | same | same |
| World names | SRG: `m_8055_`, `m_60795_`, `m_60819_`, `m_76170_`, `m_60808_`, `m_83281_`, `m_60734_`, `m_7731_`, `m_49966_`, `Blocks.f_50016_/f_50069_/f_50013_`, `m_129783_` (overworld), `m_123341_..` (BlockPos) | Mojang names | Mojang names | Mojang names |
| `Player` name (perf) | `m_6302_` | `getScoreboardName()` | same | same |
| Particles | — (text viz data only) | `sendParticles` END_ROD/FLAME | same | same |

SRG references are confined to `src/legacy/java/.../NeoForgePlatformWorld.java` and
`src/flavor-1.20.1/java/.../StarbeamNeoForge.java`; everything else is plain Java. 20.2+ runs on
Mojang names (no reobfuscation).

## Source layout

```
platforms/neoforge/
  README.md                       # this file
  SMOKE-RESULTS.md                # per-version command scenarios + verbatim evidence
  build.ps1                       # javac build (4 flavors) + shade 4 jars + generated lang + SHA report
  src/shared/java/dev/starbeam/neoforge/
    NeoForgeService.java          # PlatformService lifecycle, polling, events/notify bridge, oracle registry,
                                  #   perf hooks, pre-start API view, selfTest logs
    NeoForgeConfig.java           # regions=/defaultRegion=/legacy single-region config
    StarbeamNeoForgeApi.java      # static public facade (api(), apiForRegion(id), oracle, notify, regionIds…)
    NeoForgeParticles.java        # optional particle capability implemented by modern world views
    NeoForgeVisualizationSink.java# VisualizationSink: END_ROD/FLAME particles (modern); text fallback
  src/modern/java/.../NeoForgePlatformWorld.java, NeoForgeWorldFactory.java   # 20.4/20.6/26.x (Mojmap)
  src/legacy/java/.../NeoForgePlatformWorld.java, NeoForgeWorldFactory.java   # 1.20.1 (SRG)
  src/flavor-1.20.1|1.20.4|1.20.6|26.x/java/.../StarbeamNeoForge.java         # @Mod + events + /starbeam bridge
  src/resources/mc1.20.1|mc1.20.4/META-INF/mods.toml
  src/resources/mc1.20.6|mc26.1.2|mc26.2|mc26.3/META-INF/neoforge.mods.toml
  tools/
    gen_lang_embed.py            # generate NeoForgeBundledLang from shared lang/*.yml (build-time)
    install-neoforge-server.ps1  # dev-only: install official server toolchain via BMCLAPI proxy
    mirror_proxy.py, seed_libs.py, patch_installer_sha.py   # dev-only mirror/install helpers
    smoke-run.py                 # headless dedicated-server harness with --commands scenario support
    verify-jars.py               # static verification (SHA, entries, @Mod, TOML, class major, 170 classes)
  build/                         # OUTPUT jars + BUILD-REPORT.txt + SHA256SUMS.txt (git-ignored)
  .cache/                        # git-ignored: server toolchains, JDK25, downloads, logs, baseline jars
```

## Public API for other mods

Compile against the NeoForge adapter jar for your MC version (`compileOnly`); API types are in
`dev.starbeam.platform.api.*` (shaded). The static facade is inherited by the `@Mod` class
`dev.starbeam.neoforge.StarbeamNeoForge`:

```java
import dev.starbeam.neoforge.StarbeamNeoForge;
import dev.starbeam.platform.api.*;

StarbeamPlatformAPI starbeam = StarbeamNeoForge.api();   // world-coord, multi-region; never null
PlatformQueryResult r = starbeam.query(worldX, worldY, worldZ);  // routes to covering region
if (r.isSealed()) { ... } else if (r.isPending() || r.isUnavailable()) { /* defer/deny */ }

StarbeamNeoForge.notifyBlockChanged(worldX, worldY, worldZ);     // after your own block edits
StarbeamNeoForge.notifyBlocksChanged(new int[][]{{x,y,z}, ...});

BlockStateOracle oracle = (localX, localY, localZ, passableByDefault) -> {
    if (isMyGlass(localX, localY, localZ)) return BlockClassification.BARRIER;
    return null;                                                // defer to next oracle / world default
};
StarbeamNeoForge.registerBlockStateOracle(oracle, 100);
StarbeamNeoForge.unregisterBlockStateOracle(oracle);
boolean takeover = StarbeamNeoForge.isTakeoverMode();
```

* `api()` → shared `service.api("minecraft:overworld")`: **world coordinates**, multi-region routing;
  positions outside every region → `UNAVAILABLE(OUT_OF_DOMAIN)`; before start → `NOT_STARTED`.
  Query/notify/oracle registration are thread-safe; `tick()`/edits/archive/audit run on the server
  thread.
* `apiForRegion(regionId)` → `service.region(id).api()`: **region-local** coordinates (`0..size-1`),
  same contract as the platform README's single-host API.
* `regionIds()`, `defaultRegionId()`, `isHostRunning()`, `clearBlockStateOracles()`,
  `isTakeoverMode()`, `oracleStats()`, `pollingStats()`.
* Oracles are service-level: applied to every loaded region and to regions loaded later (registered
  before the new host's initial scan). Registering/unregistering after start schedules a rescan on
  the next tick (queries `PENDING`, status `RESYNCING`; policy `platform-v1+takeover` while any
  oracle is active); the demo oracle proves the full **event → star map → oracle classification**
  path (see `SMOKE-RESULTS.md`).
* The shared `BridgeServer` remains usable with `service.api("minecraft:overworld")` if a loopback
  bridge is desired; this adapter does not start one by default.

## Events, polling fallback and oracle path

* **Break** (`BlockEvent.BreakEvent` 1.20.1–20.6; `BreakBlockEvent` 26.x), **EntityPlace**,
  **NeighborNotify**, **Explosion.Detonate** → `NeoForgeService.notifyWorldBlock(level, x, y, z)`
  → `PlatformService.notifyBlockChanged("minecraft:overworld", wx, wy, wz)`; only events from the
  scanned overworld `ServerLevel` instance are accepted. Event handlers also feed perf
  (`trackBreak`/`trackPlace` with the player's scoreboard name; `trackEdit("NOTIFY","server",…)`
  only when the admin tracks the pseudo-player `server`).
* Break fires before removal and EntityPlace around placement; listeners only record positions and
  the shared layer reads/diffs the world on the tick/command flush, so the final state is used.
  Duplicate notifications coalesce and are harmless.
* **Polling fallback** (`-Dstarbeam.pollIntervalTicks=N`, default 0=off): every N ticks, for each
  loaded region, the adapter compares a block-kind snapshot (AIR/GLASS/STONE/other) of the live
  world with the previous poll and calls `notifyBlockChanged` for every changed world position.
  It catches edits that fire no NeoForge event / no neighbour update; with `-Dstarbeam.events=false`
  it is the only notification path. Verified on 26.3 with `pollIntervalTicks=5, events=false` and
  vanilla `/fill` (which does not notify the adapter): the poll logged `changedNotified=…` and the
  centre query became `SEALED`. Cost: one O(volume) server-thread pass per poll (64³ ≈ 0.3–0.7 s;
  default 128³ region is ~8× that), hence opt-in.
* **Takeover** (`DEMO`): `/starbeam oracle demo on` registers `DemoBarrierOracle`
  (only STONE is BARRIER; every other block — including glass — PASSABLE). Loaded regions rescan
  (epoch+1). With a 3×3×3 glass shell around the test centre: default → `SEALED` (A=1, glass is a
  barrier), demo on → `OPEN` (glass passable), demo off → `SEALED` again. External oracles use the
  same registry via the API; `archiveload`/`sbm-load` are refused while takeover is active (clear
  oracles / rescan first), matching Paper.

## Archive v2 / `.sbm` semantics and paths

Under `<dataDirectory>/regions/<regionId>/`: `latest.tsv` (current group archive v2,
`#STARBEAM-GROUP-ARCHIVE v2`, A members + page topology + canonical EDGE + B), `groups-rev<rev>.tsv`
(versioned copy), `starmap/domain.sbm` (v2 binary StarMap; raw or deflate), `.prev` backup files
written by the atomic writer.

* `save` → group archive of the current engine (worker paused for a consistent snapshot); summary
  `groups=… revision=… epoch=… file=…`. `archivecheck` → parse + verify against current engine
  (reports mismatch). `archiveload` → parse (v1 rejected with actionable message), validate
  world/domain, `GroupArchive.loadInto(engine, archive)` + install/resync; **fails closed** when the
  archived A cells are no longer star-closed in the current baseline (e.g. a wall was broken) and
  leaves the current baseline untouched. Disabled while takeover oracle active.
* `sbm-save` → `SbmV2Writer.write(…, engine.map(), metadata, rawOnly|deflate)`; `sbm-info` reads
  header/summary; `sbm-verify` checks world key, origin, domain, generation/epoch, revision and
  full map equality; `sbm-load` reads/validates the file, installs the map as a new baseline
  (epoch+1), re-stamps the `.sbm` at the new revision and is disabled during takeover.
* On `ServerStoppingEvent` the adapter autosaves the group archive and `.sbm` for loaded regions
  (`autosave=true`), then closes the service. (Evidence: `autosave ... on stop` log lines, then
  `NeoForge adapter stopped; shared PlatformService closed`, exit 0.)

## Performance tracking

Shared `PlatformPerfTracker` (ring buffer, p50/p95/p99/max for sync + engine latency, slow
thresholds, CSV). The adapter feeds it only when an admin has enabled tracking for a target
(`/starbeam perf track <player>; /starbeam perf on`):
* player `BreakEvent` → `trackBreak(player, world, x, y, z, oldPassable, true)` (world still holds
  the old block at event time, so both sides are known);
* player `EntityPlaceEvent` → `trackPlace(player, world, x, y, z, nowPassable, !nowPassable)`
  (`placedPassable` is read from the live world; the replaced classification is not available at
  event time and is mirrored for display);
* `NeighborNotifyEvent` with the pseudo-target `server` → `trackEdit("NOTIFY","server",…)` — this
  makes performance measurable for console/command-driven edits in a headless test without
  affecting any other target (default target is empty; tracker disabled by default).
`/starbeam perf` prints the report (totals, window, percentiles, slow counts, ring/open pending),
`perf csv` writes `<dataDir>/perf/placements-<target>.csv`, `perf reset/on/off/track` control it.
Headless evidence: `perf track server; perf on; build room5` → `total=98`, sync p50≈0.003–0.035 ms,
engine p50≈0.009–0.011 ms, CSV rows=98. Real-player place/break samples were not exercised headless
(no player); the event hooks are compile-verified and the break/place timing path is the shared
tracker's tested one.

## Glass-house audit & visualization

* `/starbeam glass 32 96 32 8` finds glass blocks in the radius box, computes bbox, flood-fills the
  physical interior independently of the A partition and compares. Verified on 26.3 with a 3×3×3
  glass shell: `glassBlocks=26 glassBBox=[31..33, 95..97, 31..33]`, `verdict: physical interior=1
  A=1 ghostAir=0 ghostOther=0 | A-not-flood-enclosed=0`. Works on every version (uses
  `blockType`/`isGlass` from the world view).
* `/starbeam viz 8` computes `VisualizationData` (world-coordinate A cells, optional ghost air,
  samples/lines) and calls the adapter sink. On 20.4/20.6/26.x the sink sends END_ROD at A cell
  centres and FLAME at ghost cells (`ServerLevel.sendParticles`); 26.3 evidence: `viz particles:
  aCells=27 ghosts=0`, `visualization started: admins=1 radius=8 seconds=30 whiteA=27`. On 1.20.1
  the data text is produced (`whiteA=27`) and the sink reports `viz particles: not supported on
  this Minecraft version; visualization data has aCells=27` — no particle API mapping exists in
  the legacy source set. `/starbeam viz stop` stops an active visualization.
  Particles are refreshed once per command (`show`); there is no scheduler-driven refresh loop —
  rerun `viz` or use `viz stop`.

## Build

Prerequisites: JDK 17/21/25, shared jars built (`mvn -o -q -pl starbeam-platform -am package
-DskipTests` from the repo root — produces `starbeam-platform`, `starbeam-bridge`, engine, core),
and the dev-only server toolchains under `.cache/servers/` (see below).

```powershell
# from anywhere (PowerShell 5.1: powershell.exe, not pwsh):
powershell -NoProfile -ExecutionPolicy Bypass -File platforms\neoforge\build.ps1
# subset / JDK overrides:
powershell ... -File platforms\neoforge\build.ps1 -Versions 1.20.1,26.3
#   -Jdk17 'C:\Program Files\Java\jdk-17' -Jdk21 'C:\Program Files\Zulu\zulu-21' -Jdk25 <...\jdk-25.0.5.1>
```

`build.ps1` (1) runs `tools/gen_lang_embed.py` → `.cache/build/gen/.../NeoForgeBundledLang.java`;
(2) compiles shared + (modern|legacy) + flavor + generated lang with `javac --release 17|21|25`
against the installed NeoForge server libraries; (3) extracts `dev/starbeam/**` from
core/engine/bridge/platform jars (4 upstream jars); (4) copies the version's `META-INF` metadata;
(5) jars with a manifest, prints SHA-256 and writes `build/BUILD-REPORT.txt` + `build/SHA256SUMS.txt`
(only for the versions built in that invocation — run the full build for all six).
Jars are not byte-reproducible (ZIP timestamps).

**Dev toolchain only (git-ignored, not shipped):** official NeoForge server installs under
`.cache/servers/<version>/` were produced with the BMCLAPI-backed local mirror proxy
(`tools/mirror_proxy.py 8790 …`), `tools/seed_libs.py` (installer `--mirror` does not rewrite
`maven.neoforged.net`; libraries are pre-seeded), and `tools/install-neoforge-server.ps1 -Version …
-Java …`. `-Djava.io.tmpdir=<…>/.cache/tmp` was needed for temp dir creation. 1.20.1
(`1.20.1-47.1.106`, Forge-47 fork) installs with JDK17 and the `forge-1.20.1-47.1.106-installer.jar`;
20.4 uses a dev cache shim: BMCLAPI lacks `net.neoforged:JarJarFileSystems:0.4.0`, so the 0.4.1 jar
from the 20.6 install is placed at the 0.4.0 path and `neoforge-20.4.253-installer-patched.jar`
carries its sha1 (compile/dev-run only; the shipped mod jar embeds nothing of it). 20.6/26.x used
the official installers via BMCLAPI. JDK25 was extracted from `platforms/_scaffold/.jdk/jdk-25.zip`
to `.cache/jdk25/jdk-25.0.5.1`.

## Verification summary

* `build.ps1`: 6/6 `BUILT`; `tools/verify-jars.py`: **ALL 6 JARS VERIFIED** (SHA-256 vs
  `SHA256SUMS.txt`; metadata filename; `modId="starbeam"`, `version="1.1"`, `modLoader="javafml"`,
  dependency `forge [47.1.106,)` / `neoforge [<target>,)`; 37 required classes across adapter,
  shared service, i18n, perf, audit, engine, core, bridge; `@Mod` descriptor + `starbeam` string;
  class major 61/65/69; 170 classes; embedded `NeoForgeBundledLang` size).
* **All six** jars boot a real headless NeoForge dedicated server and run the shared
  `PlatformService`: 26.3 and 1.20.1 with the **full command scenario**; 20.4, 20.6, 26.1.2, 26.2
  with a quick command scenario (`status`, `build room5`, `at`, `oracle demo on/off`, glass wall
  takeover, `selftest`, `save`, `sbm-save`, `sbm-verify`, `build clear`, `status`). All exit 0.
* 26.3 full scenario (final jar `0fec2c95…`, embedded platform `ec2c4d1e…`, log
  `.cache/servers/26.3/final2.log`): `SELFTEST PASS
  passed=8 failed=0`; `build room5` → `SEALED rev=10`; `viz` → `aCells=27`; `save`/`sbm-save`/
  `sbm-verify`; wall break → `OPEN`; `sbm-load` → `SEALED rev=12 epoch=2`, `sbm-verify` matches;
  `perf track server; perf on; build room5` → `total=98`, percentiles, CSV rows=98; 3×3×3 glass
  shell → `SEALED`, glass audit `glassBlocks=26 … interior=1 A=1`, `oracle demo on` → `OPEN
  epoch=3`, `demo off` → `SEALED epoch=4`; `audit: OK`, `auditDeep: verify=OK
  partitionVsBfsOracle=MATCH`. (`final.log` is the same scenario on the previous build, which
  embedded the 23:09 platform jar — same results.)
* 1.20.1 full scenario (log `.cache/servers/1.20.1-47.1.106/full.log`): `SELFTEST PASS 8/0`;
  `build room5` → `SEALED`; `viz` text `aCells=27`; `save` + extra barrier + `archiveload` →
  `archive loaded … archive matches current engine` → `SEALED`; `sbm-load` → `SEALED rev=12
  epoch=2`, `sbm-verify` matches; `audit OK`, `auditDeep MATCH`; perf `total=170`, CSV rows=170;
  plus `oraclefinal2` run (final jar, log `.cache/servers/1.20.1-47.1.106/oraclefinal2.log`):
  demo on → `SEALED`, wall glass → `OPEN`, demo off → `SEALED`.
  (1.20.1's earlier full run also showed the fail-closed `archiveload` rejection when a wall was
  broken and particle fallback text.)
* 26.3 archive scenario on the final jar's build (`26.3/archivefinal.log`): `save` → `archivecheck`
  → extra barrier → `archiveload` loaded → `archivecheck` matches → `SEALED`; wall break → `OPEN`
  → `archiveload` rejected fail-closed (`archive A cell is not star-closed in baseline`) → stays
  `OPEN`.
* Poll-only 26.3: `-Dstarbeam.events=false -Dstarbeam.pollIntervalTicks=5`, vanilla `/fill` builds a
  stone room; poll detects the changed cells (`poll #…: changedNotified=…`) and `at 32 96 32` →
  `SEALED` (log `.cache/servers/26.3/poll.log`).
* Earlier commands evidence (same code paths, previous jar): `.cache/servers/26.3/full1.log`,
  `full2.log`, `final.log`, `.cache/servers/26.3/cmd1.log` (contains the i18n `keys=0` failure and
  the selftest baseline failure that were fixed; kept as history, superseded by `final2.log`).
  The quick runs on the final jars are the `quick.log` files with `dataDirectory=config/starbeam-quick-final2`.
* Exact commands, evidence lines and per-version results: [`SMOKE-RESULTS.md`](SMOKE-RESULTS.md).

## Known limitations / notes

* **Overworld only.** One world name (`minecraft:overworld`); regions are boxes in the overworld.
  Other dimensions are rejected by the world factory; no per-dimension hosts.
* The initial baseline scan blocks the server thread (`init()` on ServerStarting/Started): 64³
  measured ≈0.4–6.4 s depending on chunk loading and CPU contention; 128³ default is ~8× that.
  The polling fallback is also O(volume) on the server thread and off by default.
* Regions must be within loaded/generated chunks and the build height (reads may synchronously
  load/generate chunks). No chunk unload tracking/multi-sector persistence beyond the shared
  region/archive model.
* **Event delivery with a real player was not exercised in the headless runs** (no client/player):
  Break/EntityPlace/Explosion listener wiring is compile-verified against the real event classes;
  command-driven edits fire NeighborNotify, which the adapter listens to and forwards; poll-only
  `/fill` covered the no-event path. Real-player perf place/break samples therefore remain 0 in
  the smoke evidence (the `server` pseudo-target produced 98/170 NOTIFY samples); the tracker
  itself is the shared one with its own tests.
* `archiveload`/`sbm-load` restore the engine baseline only (Paper semantics), not the world blocks;
  a later notification/event for a previously broken cell reconciles the engine back to the world.
  `archiveload` fails closed when archived A cells are no longer star-closed in the current
  baseline. Both are refused while takeover oracles are active.
* Polling uses a coarse block-kind snapshot (AIR/GLASS/STONE/other): changes between two "other"
  blocks (e.g. dirt → stone) are not detected by the poll; use events or `set`/`notify` for those.
  With polling enabled, a baseline loaded from archive may be reconciled back to the world by the
  next poll (world is the source of truth for the poll); disable polling (`pollIntervalTicks=0`,
  the default) when relying on archive loads.
* `/starbeam viz` sends one particle burst per call (no periodic refresh scheduler); ghost cells
  (red FLAME) only appear when the shared data computes them; 1.20.1 has no particle mapping.
* `/starbeam perf` place/break statistics require a tracked player; the headless pseudo-target is
  only a diagnostic. EntityPlace perf approximates the replaced classification.
* `bench`, `runtime pause|resume`, `reload` and `region create/remove` are provided by the shared
  command service and compiled/tested by platform-core; the NeoForge smoke scenarios exercised
  `status`, `build`, `at`, `set`, `break`, `selftest`, `save`/`archivecheck`/`archiveload`,
  `sbm-*`, `oracle`, `glass`, `viz`, `perf`, `audit`, `auditdeep`, `notify`, `help`, `runtime`.
  `regions`/`region` commands existed in earlier runs; multi-region runtime commands and
  `bench`/`reload` are not covered by the headless NeoForge scenarios — see platform-core tests.
* i18n: the adapter writes the bundled presets to `<dataDir>/lang/` at start; admin overrides in
  that directory are preserved (only missing/empty files are written). FML's class loader not
  exposing mod-jar `/lang/*.yml` is the reason; the shared layer now also embeds presets.
* `platforms/neoforge/**/build/`, `.cache/` are git-ignored. If the final delivery must be
  committed, add the jars explicitly or copy `build/*` to the distribution location.
* The 20.4 dev toolchain uses the JarJarFileSystems 0.4.1→0.4.0 shim described above (dev cache
  only; the shipped jar does not contain it).
* Non-Paper parity is delivered through the shared service layer and the adapter wiring above;
  genuinely absent items are listed in this section rather than declared out of scope.
