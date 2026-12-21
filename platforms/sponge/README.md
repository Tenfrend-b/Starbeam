# Starbeam 1.1 - Sponge adapter (full Paper-equivalent runtime)

Real SpongeAPI plugin (`@Plugin("starbeam")`, `META-INF/sponge_plugins.json`) that embeds
platform-core's complete, loader-neutral **`starbeam-platform`** service layer and runs it inside a
Sponge server. The Sponge adapter is **feature-equivalent to the Paper adapter** (minus
Paper/Bukkit-ecosystem-only integrations, see [Scope notes](#scope-notes--limitations)): multi-region
maps with routing, region lifecycle, group archive v2 + `.sbm` v2, the complete command surface
(including `set`/`break`/`build`/`selftest` world edits, audits, glass-house audit and
visualization), takeover oracles, performance tracking, i18n, `ChangeBlockEvent` coverage and
scheduler-driven ticks.

No engine logic lives in this directory: `starbeam-platform` (built by platform-core) provides
`PlatformService` (multi-region manager), `PlatformRegion` (one map / host), the command service,
archives/SBM, audit/glass/viz data, perf tracker, i18n and the event bridge. This adapter supplies
the Sponge SPI: world read/write, config parsing, block events, tick scheduling, command
registration + sender adapter, particle visualization sink and static API accessor. `starbeam-
platform`, `starbeam-engine`, `starbeam-core` and `starbeam-bridge` are shaded into each jar;
SpongeAPI is `provided` and never bundled.

> **Verification status:** all six jars compile, pass **16 adapter unit/integration tests each**
> (including a full `PlatformService` run over Sponge-equivalent fake worlds: multi-region routing,
> all major commands, archive/SBM files, selftest, oracle takeover, perf, glass/viz) and are
> structurally validated. **MC 1.20.6 was run live on a real SpongeVanilla 1.20.6-11.0.0 server**:
> plugin load, full-runtime startup, 48^3 baseline scan, and a 57-command live smoke covering
> build/at/groups/selftest/set/break/oracle demo takeover/audit/glass/save+archivecheck/sbm-*/
> perf/viz/api/runtime/region lifecycle/reload/shutdown — see
> [Runtime verification](#runtime-verification-spongevanilla-1206-full-feature-smoke). The other
> five MC targets are compile/test/structure-verified only.

## Feature parity (Paper -> Sponge)

| Paper capability | Sponge adapter |
|---|---|
| Multi-region star maps & routing (`domain` single / `regions` islands\|multi + `regions.list`) | `SpongeRegionsConfig` parses the Paper-compatible `config.yml`; `PlatformService` manages one `PlatformRegion` per `RegionSpec`, `regionAt(world,x,y,z)` routes events/queries/edits to the covering region. `islands` behaves as `multi` (no BentoBox on Sponge). Overlapping regions are rejected with a clear error. |
| Region lifecycle (`load/unload/reload/loadall/unloadall/create/remove/info/list`, preload, per-owner preload) | Shared `PlatformRegion`/`PlatformService` lifecycle, driven through `/starbeam region ...`; world views created on demand by the Sponge `PlatformWorldFactory` (Sponge world lookup + `ServerWorld`). Single mode loads its primary region at startup like Paper. |
| Server tick / event bridge; ABA-safe coalescing, backlog deferral, retries, world-scoped freshness | Sponge scheduler `Task` (every `runtime.tick-interval` ticks, default 1) -> `service.tick()`. All block transactions via `ChangeBlockEvent.Post` -> `service.notifyBlockChanged(world, wx, wy, wz)` -> shared `PlatformEventBridge`. |
| Full block-change coverage (player, mods, explosions, pistons, fluids, falling blocks, commands, API edits) | `ChangeBlockEvent.Post` receipts: every affected block position of every transaction is forwarded (final state is already in the world). Anything bypassing Sponge transactions: API `notifyBlockChanged` or `/starbeam resync` (`region reload`/`reload`). |
| Query / groups / point description / `StarbeamAPI` | `StarbeamPlatformAPI` world-coordinate, multi-region-routed view via `StarbeamSponge.requireApi()` (+ `service().api(world)`), and local-coordinate view via `region.api()`. Same verdicts/reasons/masks/groups from `PlatformHost`/`SealEngine`. |
| Takeover oracle API + full event->map->oracle chain | Manager-level `PlatformService.registerBlockStateOracle/unregister/clear/...`; applies to every region (rescan on next tick, before-load registration used by initial scan). `BlockStateOracle.classify(localX, localY, localZ, passableByDefault)` overrides world default. `oracle status\|stats\|demo on\|demo off\|clear` commands. Live proof: `SEALED` epoch 3 -> `oracle demo on` -> epoch 4 `OPEN` -> `clear` -> epoch 5 `SEALED`. |
| Group archive v2 + `.sbm` v2 (`save/archivecheck/archiveload/sbm-save/sbm-verify/sbm-load/sbm-info`) | Shared `PlatformRegion` archive/SBM code; files under `<dataDir>/regions/<id>/latest.tsv`, `groups-rev<rev>.tsv`, `starmap/domain.sbm`. Enabled by `archive.enabled`, deflate by `archive.sbm-deflate`. Live-verified write/read/verify/reject-mismatch paths. |
| Complete commands (`status/groups/at/set/break/build/selftest/audit/auditdeep/save/.../regions/oracle/notify/perf/glass/viz/runtime/bench/reload/api/help`) | Thin `StarbeamCommand` (Sponge `Command.Raw`) -> `service.commands().execute(source, args)`; `SpongeCommandSource` adapts `CommandCause` (name, permission, world/block position, Adventure messages). Aliases `sb`, `star`; permission `starbeam.admin`. Same localized messages. |
| World edits (`set`, `break`, `build room5\|room9\|two\|s1\|clear`, `selftest`) | `SpongePlatformWorld implements PlatformWorldEditor` (`isWritable()==true`): resolves `AIR/STONE/GLASS` / block ids / Paper-style names to Sponge `BlockState` and writes via `ServerWorld.setBlock(..., BlockChangeFlags.ALL.withPhysics(false))`; shared code notifies + diffs + audits. |
| Glass-house audit (`glass`) | `service.auditGlass(world,cx,cy,cz,radius)` -> `GlassHouseAudit.Result`; command prints the shared lines. Independent flood-fill, not the seal map. |
| Visualization (`viz [radius] [seconds] [ghost]`, `viz stop`) | `SpongeVisualizationSink` draws `END_ROD` at A cells and `FLAME` at ghost-air cells through Sponge's particle API (reflection bridges API 11 `(effect, Vector3d, count)` and API 21 `(effect, x, y, z)` signatures), refreshed every 3 s, auto-stops after `seconds`/`viz stop`. If particles cannot be resolved, the shared coordinate data lines are sent instead (feature not lost). |
| Performance tracking (`perf ...`) | Shared `PlatformPerfTracker` (total/place/break, sync & engine percentiles, outliers, CSV). `perf on/off/report/status/csv/reset/track <player>`. Live-verified CSV + report. |
| i18n (`zh-CN`, `zh-TW`, `en`; env > `-Dstarbeam.lang` > config; editable overrides) | Shared `PlatformMessages`, initialized by `PlatformService` from `language`; bundled `lang/*.yml` (from platform-core) copied to `<dataDir>/lang/` for editing. Live log: `Language=en (keys=103 ...)`. |
| `reload`, `runtime pause|resume`, `bench`, `api`, `notify`, `audit`, `auditdeep` | Forwarded to the shared implementation (`reload` = rebuild baseline; `runtime pause/resume` per-region worker; `bench` = shared `EngineBench`; `api` = world-coordinate API self-check; `notify` diagnostic enqueue). |
| BentoBox islands / CoreProtect hooks | **Not ported** - Bukkit/Paper ecosystem integrations only; not required for Sponge. `regions.mode: islands` without BentoBox equals `multi` + explicit `regions.list`; there is no `/starbeam island` command (bundled help text inherited from the shared lang still lists an `island` line; it is a cosmetic leftover, not a command). |

## Supported Minecraft versions / artifacts

SpongeVanilla build/API mapping checked on 2026-12-21 (Sponge downloads + SpongePowered Maven repo).
Every jar has the same feature set; only the compiled SpongeAPI version and bytecode level differ.

| MC | SpongeVanilla builds | SpongeAPI compiled against | Bytecode / build JDK | Jar in `platforms/sponge/build/` | Size | SHA-256 |
|---|---|---|---|---|---|---|
| 1.20.1 | 1.20.1-11.0.0-RC1365 | `11.0.0` | Java 17 (61), JDK 21 | `Starbeam-1.1-sponge-mc1.20.1.jar` | 474,559 B | `21349bf7fece9c17f8493a190c52288dd4654d14e69950904edd3606112cefe6` |
| 1.20.4 | 1.20.4-11.0.0-RC1589 | `11.0.0` | Java 17 (61), JDK 21 | `Starbeam-1.1-sponge-mc1.20.4.jar` | 474,560 B | `bce359e577297058fe1dcc9a56cfbf1d91b4d792b5d843bba28e2a5c3ec69468` |
| 1.20.6 | 1.20.6-11.0.0 (recommended) | `11.0.0` | Java 21 (65), JDK 21 | `Starbeam-1.1-sponge-mc1.20.6.jar` | 474,565 B | `48a55f21caf08306fdd27225e486eed3b14a3425ff9192ed2111cd73c81e4e45` |
| 26.1.2 | 26.1.2-19.0.0-RC* | `19.0.0-SNAPSHOT` (`19.0.0-20261205.031250-12`) | Java 25 (69), JDK 25 | `Starbeam-1.1-sponge-mc26.1.2.jar` | 474,619 B | `4a4de244b2c375184d98467abf440545e255c031a201bb365489a371e6a5eb24` |
| 26.2 | 26.2-20.0.0-RC* | `20.0.0-SNAPSHOT` (`20.0.0-20261205.032556-7`) | Java 25 (69), JDK 25 | `Starbeam-1.1-sponge-mc26.2.jar` | 474,617 B | `9eaac2db9cccdaa0541b1988745d30a1736de6594f077f26b08d87bcdd1b89e2` |
| 26.3 | 26.3-21.0.0-RC* | `21.0.0-SNAPSHOT` (`21.0.0-20261205.033446-7`) | Java 25 (69), JDK 25 | `Starbeam-1.1-sponge-mc26.3.jar` | 474,616 B | `94562f134293f1e6a7accd3b8210f14f9edf29d1a9f7e7e1500179248d6e7aad` |

`*` The only SpongeVanilla builds for 26.1.2/26.2/26.3 on the download page are `RC` builds
(`26.1.2-19.0.0-RC*`, `26.2-20.0.0-RC*`, `26.3-21.0.0-RC*`); the matching SpongeAPI artifacts are
`-SNAPSHOT`s (there are no 19/20/21 releases yet). Resolved snapshot build numbers are recorded
above and in `build/build-summary.txt`.

Notes:

* **1.20.x:** SpongeVanilla 1.20.1/1.20.4 builds are `11.0.0-RC*` builds implementing SpongeAPI
  11.0.0; 1.20.6's recommended build is 1.20.6-11.0.0. The scout-supplied `11.0.1-RC` is an
  *implementation* build number (1.20.6-11.0.1-RC*), not a published SpongeAPI artifact
  (`org.spongepowered:spongeapi:11.0.1-RC` does not exist on Sponge's repository; only `11.0.0`
  and `11.1.0-SNAPSHOT` exist in the 11.x line). All three 1.20.x jars compile against `11.0.0`.
* The `11.0.0` API artifact is Java 21 class files (major 65), so even the 1.20.1/1.20.4 profiles
  build with JDK 21 using `--release 17`. The jar bytecode is Java 17 (major 61); those two
  targets were not run against a 1.20.1/1.20.4 SpongeVanilla instance.
* SpongeAPI 19/20/21-SNAPSHOT class files are Java 25 (major 69); those jars are Java 25.
* Shared runtime classes (`starbeam-platform`/`engine`/`core`/`bridge`) are Java 17 (major 61) in
  every jar. The shared runtime jar used here is the platform-core final build:
  `starbeam-platform/target/starbeam-platform-1.1.jar`, 176,472 B, SHA-256
  `EC2C4D1E19151CA95195B67EB1E0F43D4B432A2B6A07F8A7F1BA6F951CA9F16B`.
* **Not included:** any 1.21.x target, SpongeForge/SpongeNeo-specific jars (pure SpongeAPI plugin,
  no NMS/vanilla/loader-specific code - should load on any SpongeAPI implementation of the same
  API version; untested).

`build/build-summary.txt` and `build/SHA256SUMS.txt` are generated by the build script.

## Build

Prerequisites: Maven 3.9.x; **JDK 21** (1.20.x profiles; e.g. `C:\Program Files\Zulu\zulu-21`);
**JDK 25** (26.x profiles; `STARBEAM_JDK25`, `JAVA_HOME`, `%TEMP%\starbeam-jdk25\jdk-25*`,
`platforms/sponge/.jdk\jdk-25*`, standard install dirs, or auto-extract of
`platforms/_scaffold/.jdk/jdk-25.zip` to `%TEMP%\starbeam-jdk25`). First 26.x build needs network
for the Sponge `-SNAPSHOT` API + dependencies.

```powershell
# all six jars + tests + jar verification + checksums
powershell -NoProfile -ExecutionPolicy Bypass -File platforms/sponge/build.ps1
# subsets / faster
powershell -NoProfile -ExecutionPolicy Bypass -File platforms/sponge/build.ps1 -Profiles mc1.20.1,mc26.3
powershell -NoProfile -ExecutionPolicy Bypass -File platforms/sponge/build.ps1 -SkipTests
```

Manual equivalent (from `platforms/sponge/`):

```powershell
# once, from the repository root: installs core/engine/bridge/platform 1.1 into the local Maven repo
mvn -o -q -pl starbeam-platform -am install -DskipTests

mvn -q -Pmc1.20.1 clean package     # default profile when no -P; mc1.20.4 / mc1.20.6 similar (JDK 21)
# JDK 25 on JAVA_HOME/PATH first:
mvn -q -Pmc26.1.2 clean package     # mc26.2 / mc26.3 similar
```

`pom.xml` is standalone (not a root reactor module; root `pom.xml` untouched). Profiles set
`mc.version`, `spongeapi.version`, `maven.compiler.release`; dependencies: `starbeam-platform:1.1`
(shaded with transitive `starbeam-engine`, `starbeam-core`, `starbeam-bridge`), `spongeapi`
`provided`, `org.yaml:snakeyaml:2.2` `provided` (SpongeAPI 11 exposes SnakeYAML transitively, newer
API snapshots exclude it from the compile classpath; the server ships its own runtime copy).
Annotation processing is disabled (`-proc:none`; SpongeAPI's listener processor is not needed).
Manifest records `Starbeam-Minecraft`, `Starbeam-SpongeAPI`, `Implementation-Version: 1.1`.

## Install and first run

1. Put the jar for your server's MC version into `plugins/` (e.g.
   `plugins/Starbeam-1.1-sponge-mc1.20.6.jar`). Do not add SpongeAPI/engine jars.
2. Start the server. On first start the plugin writes `<plugin config dir>/config.yml` from the
   bundled Sponge defaults and `PlatformMessages` copies `lang/{en,zh-CN,zh-TW}.yml` next to it
   for editing. The real config directory is **`config/starbeam/`** (verified live:
   `dataDir=.\config\starbeam`, `config=.\config\starbeam\config.yml`). This directory is also the
   `dataDirectory` for archives, SBM files, perf CSV and language overrides.
3. Edit `config.yml` / set `-Dstarbeam.*` overrides, restart. Or manage regions live with
   `/starbeam region ...` (create/remove are runtime bindings; to persist, add them to
   `regions.list`).

Startup log (live 1.20.6, single 48^3 region at `(-16,64,-16)`):

```
[starbeam]: Starbeam: Language=en (keys=103; env STARBEAM_LANG overrides config 'language'; files: <dataDir>/lang/)
[starbeam]: Starbeam: Starbeam platform service initialised: mode=single regions=1 loaded=0 preload=false data=.\config\starbeam
[starbeam]: Starbeam: Region default loaded: world=minecraft:overworld origin=(-16,64,-16) size=48x48x48 initMs=410 ...
[starbeam]: Starbeam 1.1 (Sponge adapter, full runtime) ready: language=en mode=single policy=passable-list queueCapacity=64 coalesceWindowMs=0 tickInterval=1 archive=true sbmDeflate=true [default world=minecraft:overworld origin=(-16,64,-16) size=48x48x48]; policy.mode=passable-list extraPassable=[] barrierList=[] policyVersion=air-only-v1; loaded=1/1; dataDir=.\config\starbeam; tickInterval=1 tick(s)
[starbeam]: Starbeam: default LOADED bounds=world=minecraft:overworld origin=(-16,64,-16) size=48x48x48 rev=0 ... A=0 groups=0 status=RUNNING
```

## Configuration (`config/starbeam/config.yml`)

Paper-compatible YAML schema (same key names/semantics as the Paper adapter's `config.yml`); parsed
by `SpongeRegionsConfig` (SnakeYAML). Defaults shipped in the jar are tuned for Sponge: overworld
`minecraft:overworld`, origin `(0,64,0)`, domain `128^3` (2,097,152 cells), test centre
`(48,96,48)` (inside the default region), all in **world coordinates**.

| Section | Keys | Notes |
|---|---|---|
| top | `language` | `zh-CN` (default) / `zh-TW` / `en`. Priority: env `STARBEAM_LANG` > `-Dstarbeam.lang` > config. |
| `domain` | `world`, `origin-x/y/z`, `size-x/y/z`, `auto-origin-from-island` | Legacy single-map domain. Extents 16..1024, rounded up to 16-cell pages. Default 128^3 so the synchronous baseline scan stays quick; raise (up to 1024^3, memory permitting) for bigger bases. `auto-origin-from-island` is accepted for Paper compatibility and ignored (no BentoBox). **Chunks of the region must be loaded** - the adapter reads live Sponge blocks via `ServerWorld.block`; it never loads chunks itself. |
| `scan` | `center-*`, `radius`, `min-y`, `max-y` | Accepted for Paper config compatibility; the shared host scans the full region extents. |
| `test` | `center-x/y/z` | World position used by `build`/`selftest`/`glass` (console) for single mode. Must lie in the region; default `(48,96,48)` for the default `(0,64,0)+128^3` region. |
| `regions` | `mode` (`single`\|`multi`\|`islands`), `size-x/y/z`, `y-origin`, `margin`, `auto-size`, `preload`, `preload-owners`, `list[]` | Multi-region bindings. `list[]` entries: `id`, `world`, `origin-x/y/z`, `size-x/y/z`, `owner`, optional `island`, optional per-region `test-x/y/z`. First matching binding routes a world position; overlap is rejected at startup with a clear error (platform-core invariant). Single mode creates region id `default` from `domain.*` and always loads it at startup (Paper legacy behaviour); multi mode loads regions when `preload: true` (or owner in `preload-owners`) and otherwise lazily on demand/commands/API. `islands` on Sponge = `multi` (explicit list; no BentoBox discovery). |
| `policy` | `mode` (`passable-list`\|`barrier-list`), `extra-passable[]`, `barrier-list[]` | Identical semantics to Paper: `passable-list` = air (AIR/CAVE_AIR/VOID_AIR) + `extra-passable` are PASSABLE, everything else BARRIER (water/lava are BARRIER unless listed); `barrier-list` = only listed blocks are BARRIER, everything else PASSABLE (empty = all passable). Block names accept BUILT-IN Paper names (`STONE`, `GLASS`, `IRON_BLOCK`), ids (`minecraft:stone`) and a few legacy aliases. Values unknown on the running MC version stay in the policy identity but classify nothing. Policy identity strings match Paper (`air-only-v1[+...]`, `barrier-list-v1[...]`) in logs; the shared host binds archives to its own `platform-v1` policy label (see limitations). |
| `archive` | `enabled`, `sbm-deflate`, `sbm-warm-load`, `directory`, `sbm-file` | Archive/SBM on/off + deflate. Actual paths are the shared per-region layout `<dataDir>/regions/<id>/latest.tsv`, `groups-rev<rev>.tsv`, `starmap/domain.sbm`; `directory`/`sbm-file` are accepted for config compatibility but the shared layout is used. `sbm-warm-load` is accepted; warm-load on load is not part of the shared service (use `sbm-load`). |
| `debug` | `auto-audit`, `log-batches` | Passed to `PlatformServiceConfig` (post-batch verify; batch logging). |
| `runtime` | `queue-capacity`, `coalesce-window-ms`, `tick-interval` | `queue-capacity` default 1024; coalescing warning window default 250 ms; **Sponge-specific** `tick-interval` = server ticks between `service.tick()` calls (1 = every tick; default). |
| `diagnostics` | `track-player`, `track-log-every`, `track-slow-sync-ms`, `track-slow-engine-ms` | Shared `PlatformPerfTracker` settings. `perf on/off/track <player>` commands override at runtime. |

System properties (highest priority): `-Dstarbeam.config=<path>` (another YAML file),
`-Dstarbeam.world=...`, `-Dstarbeam.origin=x,y,z`, `-Dstarbeam.size=n|x,y,z`,
`-Dstarbeam.originX/Y/Z`, `-Dstarbeam.sizeX/Y/Z`, `-Dstarbeam.tickInterval=<ticks>`,
`-Dstarbeam.lang=<code>`; the legacy single-region properties (`-Dstarbeam.world`, `origin`, `size`,
`tickInterval`, `queueCapacity`…) apply to the single/primary region.

**Legacy config migration:** if `config.yml` is absent but the first-iteration
`config/starbeam/starbeam.conf` (plain `key = value`: world, originX/Y/Z, sizeX/Y/Z, queueCapacity,
tickInterval) exists, it is converted to a single-region config in memory (default region `default`,
same world/origin/size; `WATER`/`LAVA` added to `extra-passable` to preserve the old passable
defaults). A `config.yml` always wins.

Invalid YAML / unknown `policy.mode` or `regions.mode` / duplicate region ids / empty multi list /
overlaps are rejected with a clear error before the service starts; the adapter logs the failure
and commands/API stay unavailable (`lastFailure` is shown by `/starbeam`).

## Architecture / runtime

| Sponge class | Role |
|---|---|
| `StarbeamSpongePlugin` (`@Plugin("starbeam")`) | Field-injected Logger / `PluginContainer` / `@ConfigDir(sharedRoot=false) Path`; listeners for `StartedEngineEvent<Server>`, `StoppingEngineEvent<Server>`, `ChangeBlockEvent.Post`, `ProvideServiceEvent<StarbeamPlatformAPI>`, `RegisterCommandEvent<Command.Raw>`. Builds `PlatformService`, config, world factory, particle sink, tick task. |
| `SpongeRegionsConfig` | Parses `config.yml` (Paper schema), legacy `starbeam.conf`, system overrides; maps to `PlatformServiceConfig` + `List<RegionSpec>`; builds `SpongeBlockPolicy`. Pure Java; 8 unit tests. |
| `SpongeBlockCodec` / `SpongeBlockPolicy` | Block name <-> Sponge `BlockState`/`BlockType` (registry lookup); configurable passable-list/barrier-list policy + Paper-compatible identity strings. |
| `SpongePlatformWorld` | Sponge implementation of `PlatformWorld` + `PlatformWorldEditor`: live `ServerWorld.block` reads, policy passability, `blockType` ids, `isGlass`, `setBlock` writes (`BlockChangeFlags.ALL.withPhysics(false)`), origin/size mapping. |
| `StarbeamCommand` / `SpongeCommandSource` | Sponge `Command.Raw` -> shared `PlatformCommandService`; `CommandCause` adapter (name/permission/messages/world/position). |
| `SpongeVisualizationSink` | `VisualizationSink` drawing A cells (END_ROD) / ghost air (FLAME) via Sponge particles with API-11/API-21 signature bridge; data-line fallback. |
| `StarbeamSponge` | Static in-process accessor: `api()` / `api(world)` / `requireApi()` -> world-coordinate multi-region-routed `StarbeamPlatformAPI`; `service()` -> `PlatformService`; `defaultWorld()`; `isAvailable()`. |

Shared layer (from platform-core, same jar): `PlatformService` (region manager, event bridges per
world, oracle manager, archives/SBM, perf, viz data, commands), `PlatformRegion` (one
`PlatformHost`/runtime/epoch/archive set), `PlatformEventBridge` + `starbeam-bridge`
`SyncCoalescer`/`FlushPolicy`, `PlatformCommandService`, `PlatformSelfTest`,
`PlatformMessages`, `GlassHouseAudit`, `PlatformPerfTracker`, `DemoBarrierOracle`.

### Lifecycle

1. Plugin constructed; `StarbeamSponge` accessor attached (API empty until the service exists).
2. `StartedEngineEvent<Server>`: load `config.yml` -> validate/build `RegionSpec`s ->
   `new PlatformService(config)` (initialises i18n + perf) -> `setWorldFactory(SpongeWorldFactory)`
   -> `addRegion(spec)` for every binding -> `setVisualizationSink(SpongeVisualizationSink)` ->
   `service.init()` (preloads according to config) -> single mode: `loadRegion("default")` ->
   submit tick task -> log ready + region lines.
3. Tick task (Sponge scheduler, `Ticks.of(tickInterval)`): `service.tick()` on the server thread =
   flush due event-bridge flushes, tick every loaded region host, complete perf records.
4. `ChangeBlockEvent.Post`: for each `BlockTransactionReceipt`, `service.notifyBlockChanged(worldKey,
   x, y, z)`; the bridge coalesces, routes to the covering region, defers while backlogged and
   hands runnable positions to the region host's pending set; the next tick diffs live world vs
   applied map (ABA-safe) and submits one runtime batch.
5. `StoppingEngineEvent<Server>`: cancel tick task, `service.close()` -> for each loaded region
   saves SBM + group archive (when archive enabled) and closes hosts/runtime; logs
   `Starbeam platform service closed` / `Starbeam stopped`.

All world reads/writes happen on the server thread (start event, scheduler tick, command execution).
Command world edits (`set/break/build/selftest`) run synchronously in the command thread (server
thread): the shared `applyWorldEdits` writes via `PlatformWorldEditor`, notifies the host and
drives `host.flushNow(20s)` internally - the adapter never calls `flushNow` itself.

Freshness notes from the shared layer: while any notified position for a world is still in the
event bridge, `query(world,...)` answers `PENDING(PENDING_BLOCK_CHANGES)` for every region in that
world (world-scoped conservative freshness); once drained, only the affected region changes.
Oracle registration/removal and resync requests make affected regions `RESYNCING/PENDING` until
the next tick rescan.

### Takeover oracle chain (live-verified)

```
world block write -> ChangeBlockEvent.Post receipt -> service.notifyBlockChanged(world,wx,wy,wz)
  -> PlatformEventBridge (coalesce/route) -> PlatformRegion pending -> host.tick() diff
  -> oracle consulted (classify(localX,localY,localZ,passableByDefault)) -> SealEngine.applyChanges
  -> published map -> query()/groups() fresh SEALED/OPEN or PENDING
```

`service.registerBlockStateOracle(oracle[,priority])` is manager-level: registered before a region
loads it is used by the initial scan; registered on a started region it schedules a rescan (new
epoch, policy identity gets `+takeover`); unregister/clear rescans back to the world default.
`oracle stats` reports calls/deferrals/errors/time; `oracle demo on` registers
`DemoBarrierOracle` (only STONE is BARRIER, everything else PASSABLE).

Live proof (48^3 region, room5 built at `(8,88,8)` with its `+X` wall block `(10,88,8)` set to
GLASS):

```
set GLASS at 10,88,8 -> ... A=0 ...        at (8,88,8): SEALED rev=3 epoch=3   (glass is a barrier by default)
oracle demo on -> ... loaded regions rescan
at (8,88,8): OPEN reason=NOT_STAR_CLOSED rev=4 epoch=4, mask=62, touches g0   (glass becomes PASSABLE -> seal opens)
oracle status: takeover=ACTIVE oracle=ACTIVE(1) classes=1 ... demo=ON
oracle clear -> rescans
at (8,88,8): SEALED rev=5 epoch=5, group=0 groupSize=27
```

## Commands

`/starbeam` (aliases `/sb`, `/star`; permission `starbeam.admin`, console/RCON has it). All
coordinates are **world coordinates**; replies are localized `[Starbeam] ...` lines from the
shared command service. The Sponge command is a thin forwarder; completion is delegated to
`service.commands().complete(...)`.

| Command | Purpose |
|---|---|
| `status` | Service/active-region status, last batch, last build |
| `groups [limit] [regionId]` | Fresh groups (id, size, verdict, region) |
| `at <x> <y> <z>` | Fresh verdict/reason/group/mask/revisions for a world position (routes to covering region; `OUT_OF_DOMAIN` outside) |
| `set <x> <y> <z> <block>` | Write one block through the Sponge editor (`STONE`, `GLASS`, `minecraft:iron_block`, ...), diff synchronously |
| `break <x> <y> <z>` | Set a block to AIR |
| `build <room5\|room9\|two\|s1\|clear>` | Build/clear test structures at the test region's test centre |
| `selftest` | Shared in-world self-test (clean, room5, wall break/repair, two rooms + door, S1, cleanup; 8 assertions) |
| `audit`, `auditdeep` | Engine verification / deep BFS-oracle partition check |
| `save`, `archivecheck`, `archiveload` | Group archive v2 save / validate / load (current or `<regionId>`) |
| `sbm-save`, `sbm-verify`, `sbm-load`, `sbm-info` | `.sbm` v2 archive save/verify/load/info |
| `regions`, `region list\|info\|load\|unload\|reload\|loadall\|unloadall\|create <id> <ox> <oy> <oz> <sx> <sy> <sz> [owner]\|remove <id>` | Multi-region management (load/unload/reload/add/remove bindings) |
| `oracle status\|stats\|demo on\|demo off\|clear` (`off` alias) | Takeover oracle manager |
| `notify <x> <y> <z>` | Diagnostic: enqueue an already-changed block through the event bridge |
| `perf status\|report\|csv\|reset\|on\|off\|track <player>` | Per-placement performance tracker |
| `glass [radius]` / `glass <x> <y> <z> [radius]` | Independent glass-house flood-fill audit vs A groups |
| `viz [radius] [seconds] [ghost]`, `viz stop` | Particle visualization (Sponge sink) or coordinate data when no sink |
| `api [x y z]` | Public world-coordinate API self-check (or a point query) |
| `runtime pause\|resume` | Pause/resume region runtime workers |
| `bench [side] [cycles]` | Shared engine benchmark |
| `reload` | Rebuild baseline of loaded regions |
| `help` | Localized help (shared lang; contains a cosmetic `island` line, see scope notes) |

## API for other Sponge plugins/mods

```java
import dev.starbeam.platform.PlatformService;
import dev.starbeam.platform.api.*;
import dev.starbeam.sponge.StarbeamSponge;

// 1) World-coordinate, multi-region-routed API view (default world; or pass a world key):
StarbeamPlatformAPI api = StarbeamSponge.requireApi();            // or api("minecraft:overworld")
PlatformQueryResult r = api.query(worldX, worldY, worldZ);        // routes to the covering region
if (r.isSealed()) { /* fresh airtight */ } else if (r.isPending()) { /* defer/deny */ }
api.notifyBlockChanged(worldX, worldY, worldZ);                   // for edits bypassing Sponge events
api.notifyBlocksChanged(List.of(new int[]{x, y, z}, ...));
api.requestResync();

// 2) Manager-level access (regions, oracles, archives, perf, commands):
PlatformService service = StarbeamSponge.service().orElseThrow();
service.region("spawn").api();                                    // region-local-coordinate view
service.api("minecraft:overworld");                               // same as (1)
service.loadRegion("spawn"); service.unloadRegion("spawn"); service.rebuildBaseline();
service.saveSbm("spawn"); service.saveArchive("spawn");

// 3) Takeover oracle (manager-level: applies to all loaded regions, rescans on next tick):
BlockStateOracle myOracle = (lx, ly, lz, passableByDefault) ->
        myShieldCovers(lx, ly, lz) ? BlockClassification.BARRIER : null; // null = defer
service.registerBlockStateOracle(myOracle, 100);
service.isTakeoverMode(); service.blockStateOracles(); service.unregisterBlockStateOracle(myOracle);
```

`StarbeamSponge.api()`/`requireApi()` are the supported exposure path. The plugin also listens to
`ProvideServiceEvent<StarbeamPlatformAPI>` and calls `event.suggest(...)`, but **SpongeVanilla
11.0.0 only offers its built-in services** (ban/economy/context/permission/whitelist + metrics) -
its `SpongeServiceProvider` never fires that event for a custom type, so
`Sponge.server().serviceProvider().provide(StarbeamPlatformAPI.class)` will not return Starbeam
there. The static accessor is always available once the server has started; before that
`api()`/`service()` are empty and `requireApi()` throws a clear `IllegalStateException`.

The world-coordinate view (`service.api(world)`) returns `UNAVAILABLE(OUT_OF_DOMAIN)` for positions
outside every region, and `PENDING` while the world has bridge notifications/host work in flight;
`groups()` on it is fresh-only (empty while pending). The region view
(`service.region(id).api()`) takes region-local coordinates exactly like `PlatformRegion`'s
`StarbeamPlatformAPI`.

## Runtime verification (SpongeVanilla 1.20.6, full-feature smoke)

**Passed on 2026-12-21**: fresh SpongeVanilla **1.20.6-11.0.0** universal server, Azul Zulu JDK
21.0.4, `java -Xmx2G -jar spongevanilla.jar --nogui`, new world seed 12345, `online-mode=false`,
RCON on `127.0.0.1:25575`; scratch dir `%TEMP%\svtest` (not in the repo). Plugin jar
`Starbeam-1.1-sponge-mc1.20.6.jar` (SHA above) + `config/starbeam/config.yml`: single mode,
`world=minecraft:overworld`, origin `(-16,64,-16)`, `48x48x48`, test centre `(8,88,8)`,
passable-list, queue 64, coalesce window 0, tick 1, archive+SBM enabled. Console commands were sent
with `tools/rcon-smoke.ps1` from `tools/smoke-commands.txt` (39 commands) and
`tools/smoke-commands-oracle.txt` (18 commands), then `stop`. Full raw console:
`build/runtime-console-1.20.6-full.log`; curated evidence:
`build/runtime-verification-1.20.6.log`.

> SpongeVanilla 11's RCON listener acknowledges commands with an **empty** response body and writes
> command output to the server console; all evidence below is from that console log.

Highlights from the live log:

```
[plugin]: Loaded plugin(s): [minecraft, spongeapi, sponge, spongevanilla, starbeam]
[INFO]: Found new data pack plugin-starbeam, loading it automatically
[Server thread/INFO]: Done (...)! For help, type "help"
[Server thread/INFO] [starbeam]: Starbeam 1.1 (Sponge adapter, full runtime) ready: language=en mode=single policy=passable-list queueCapacity=64 coalesceWindowMs=0 tickInterval=1 archive=true sbmDeflate=true [default world=minecraft:overworld origin=(-16,64,-16) size=48x48x48]; ... policyVersion=air-only-v1; loaded=1/1; dataDir=.\config\starbeam; tickInterval=1 tick(s)
[Starbeam] region=default ... domain=48x48x48 status=RUNNING quiescent=true epoch=1 ... lastScanMs=387 ...
[Starbeam] build room5 at 8,88,8 -> toggles=98 A+27 A-0 ... groups=1 A=27 ms=22.530
[Starbeam] g0 SEALED size=27 firstCell=25189399
[Starbeam] at world=(8,88,8) local=(24,24,24) region=default verdict=SEALED reason=null rev=1 epoch=1
[Starbeam]   a=true barrier=false allSixHit=true columnHitMask=63 (+X,-X,+Y,-Y,+Z,-Z) group=0 groupSize=27
[Starbeam] -- clean ... 8 x PASS ... [Starbeam] SELFTEST PASS passed=8 failed=0 region=default
[Starbeam] set GLASS at 10,88,8 -> ... A=0 ...
[Starbeam] at ... verdict=SEALED rev=3 epoch=3
[Starbeam] demo oracle ON (only STONE is BARRIER; every other block PASSABLE); loaded regions rescanning now
[Starbeam] at ... verdict=OPEN reason=NOT_STAR_CLOSED rev=4 epoch=4  ... columnHitMask=62 ... touches groups g0
[Starbeam] takeover=ACTIVE oracle=ACTIVE(1) classes=1 registered=0 demo=ON
[Starbeam] all oracles cleared; local policy restored and loaded regions rescanning
[Starbeam] at ... verdict=SEALED reason=null rev=5 epoch=5 ... group=0 groupSize=27
[Starbeam] break at 10,88,8 -> toggles=1 A+0 A-3 ... floodRuns=1 ...
[Starbeam] at ... verdict=OPEN ... rev=6 epoch=5
[Starbeam] set STONE at 10,88,8 -> toggles=1 A+3 A-0 ... merges=1 ...
[Starbeam] at ... verdict=SEALED ... rev=7 epoch=5
[Starbeam] [default] archive load rejected (baseline mismatch?): archive A count 0 != map A count 27
[Starbeam] [default] sbm loaded: revision=12 generation=3 A=0 groups=0 runtimeRev=8 epoch=6 | sbm v2 saved: bytes=408 ...
[Starbeam] notified (8,88,8) through event-sync path; oracle=off classes=0 registered=0 demo=off
[Starbeam] audit: OK ...
[Starbeam] auditDeep: verify=OK partitionVsBfsOracle=MATCH
[Starbeam] glass audit: center=(8,88,8) radius=8 glassBlocks=1 glassBBox=[10..10, 88..88, 8..8] ... verdict: physical interior=0 A=0 ...
[Starbeam] [default] group archive saved: groups=0 revision=12 epoch=3 file=.\config\starbeam\regions\default\latest.tsv
[Starbeam] [default] archive matches current engine: groups=0 revision=12
[Starbeam] [default] sbm v2 saved: bytes=408 revision=12 generation=3 mixedPages=1 file=...\regions\default\starmap\domain.sbm
[Starbeam] [default] sbm: bytes=408 revision=12 generation=3 mixedPages=1 requiredFeatures=0
[Starbeam] [default] sbm archive matches current engine: revision=12 ...
[Starbeam] PlacementPerf tracking ON target= ... PlacementPerf report: ... PlacementPerf CSV written: .\config\starbeam\perf\placements-all.csv rows=0
[Starbeam] visualization started: admins=1 radius=8 seconds=5 whiteA=0 ... visualization stopped (stop)
[Starbeam] API service OK: revision=12 epoch=3 status=RUNNING groups=0 regions=1
[Starbeam] runtime paused: ... runtime resumed: ...
[Starbeam] region default unloaded; memory released
[starbeam]: Starbeam: Region default loaded: ... initMs=1431 ...
[Starbeam] region default loaded in 1432 ms ...
[Starbeam] reloaded region default: ... epoch=2 ... ; [Starbeam] reloaded baseline: reloaded regions=1 ...
[starbeam]: Starbeam: Starbeam platform service closed: regions=1
[starbeam]: Starbeam stopped: regions=1 (archives saved when enabled)
```

Also exercised live: `help`, `status`, `regions`, `region info default`, `groups`, `region unload/
load/reload`, `reload`, `runtime pause/resume`, `perf on/report/off/csv`, `viz 8 5`/`viz stop`,
`api`, `save`/`archivecheck`/`sbm-save`/`sbm-info`/`sbm-verify`/`archiveload`/`sbm-load`, `notify`,
`glass`. Server-side epoch progression `1 (baseline) -> 3 (after reload) -> 4 (oracle demo on) ->
5 (oracle clear)` is visible in the log. Generated on disk under
`%TEMP%\svtest\config\starbeam`: `lang/{en,zh-CN,zh-TW}.yml`, `regions/default/latest.tsv`
(header `#STARBEAM-GROUP-ARCHIVE v2`), `groups-rev8.tsv`, `groups-rev12.tsv`,
`regions/default/starmap/domain.sbm` (+ `.prev`), `perf/placements-all.csv`.

**Not exercised live** (covered by tests instead): a connected player breaking/placing blocks
through the real `ChangeBlockEvent.Post` listener (the live run used the same host-diff path via
command edits and `/starbeam notify`; the event listener itself loaded/registered without error);
a second plugin registering an oracle through `StarbeamSponge.service()` (the `/starbeam oracle
demo on/clear` path and `SpongePlatformServiceTest` exercise the same manager-level oracle API);
visual confirmation of particles on a client (the sink ran and logged `visualization started` using
the real Sponge particle API; no client was connected). A server tick hiccup (`Can't keep up ...
Running 2298ms behind`) appeared once during the synchronous `selftest` build/audit burst - that is
the admin test command doing many synchronous edits, not idle ticking.

## Tests and validation

`mvn -P<profile> clean test` / `build.ps1` runs **16 tests per profile**; all six profiles passed
(`build/test-summary.txt`): `SpongePlatformServiceTest` 3, `SpongeRegionsConfigTest` 8,
`SpongePluginMetadataTest` 4, `SpongeWorldBridgeTest` 1. Always use `clean` when switching
profiles: `--release` changes (17/21/25) and Maven's incremental compiler otherwise reuses class
files from the previous profile.

* `SpongeRegionsConfigTest` (8): bundled `config.yml` defaults; full Paper-schema parse (multi
  `regions.list`, per-region test centre, barrier-list policy, archive/debug/runtime/diagnostics,
  preload/owners, track-player) -> `PlatformServiceConfig` + `RegionSpec` mapping; passable-list
  policy identity with extras; legacy `starbeam.conf` conversion; `-Dstarbeam.*` overrides; custom
  config path; invalid config rejection (policy mode, duplicate ids, empty multi list, bad region
  mode); page rounding parity with `RegionSpec`.
* `SpongePluginMetadataTest` (4): `META-INF/sponge_plugins.json` parsed and checked
  (loader/license/versions/plugin id/entrypoint), entrypoint loads, is public, public no-arg
  constructor, `@Plugin("starbeam")` annotation; world-key parsing; command argument splitting
  incl. completion trailing-empty semantics; `new StarbeamSpongePlugin()` attaches the accessor
  while `api()`/`service()` stay empty before the server start event.
* `SpongeWorldBridgeTest` (1): real `PlatformHost` over `SpongePlatformWorld`'s registry-free test
  seam with an origin offset `(100,50,-20)` and the 32^3 sealed-box fixture: SEALED/OPEN/masks,
  groups, out-of-domain, unnotified edit invisible, notify -> PENDING -> flushNow -> OPEN (group of
  120 OPEN A cells) -> re-seal -> SEALED, read-only test seam rejects writes, origin/local helpers.
* `SpongePlatformServiceTest` (3): **real `PlatformService` + real `PlatformCommandService` over
  Sponge-equivalent fake worlds created by a `PlatformWorldFactory` from parsed `SpongeRegionsConfig`**
  - single-region full flow: build room5 (writes via `PlatformWorldEditor`), `at`/`groups`/`status`/
    `regions`/`region info`, world change + `notifyBlockChanged` -> PENDING -> tick/flushNow -> OPEN
    -> reseal -> SEALED, `set GLASS`/`break`/`set STONE`, `save`/`archivecheck`/`archiveload`/
    `sbm-save`/`sbm-info`/`sbm-verify`, manager oracle takeover (forced barrier -> OPEN
    TARGET_NOT_PASSABLE -> unregister -> SEALED), `audit`/`auditdeep`/`glass`, `perf on/report/off/
    reset`, `viz` data-only + custom `VisualizationSink` (`show` got world-coordinate A cells,
    `viz stop` -> `stop`), `api` command + world-coordinate API view (`isSealed`, groups), `selftest`
    (8 in-world assertions via a fake world), `runtime pause/resume`, `reload`; after `close()`
    `regions/default/latest.tsv` + `starmap/domain.sbm` exist.
  - multi-region: `preload: true` loads both; per-region build, `groups()==2`, event routing to
    arena only, world-scoped PENDING then per-region result, unknown world/out-of-region
    notifications ignored, `regions`/`region info/unload/load/reload/list/create/remove`, manager
    oracle applied to both regions, world-coordinate API routing, per-region `saveSbm`.
  - overlapping bindings rejected by `PlatformService.addRegion`.

Additional checks: `build.ps1` verifies for every jar the descriptor, config/lang resources,
adapter classes, shaded shared-runtime classes (`platform.PlatformService/PlatformRegion/...`,
`command.PlatformCommandService`, `perf.PlatformPerfTracker`, `audit.GlassHouseAudit`,
`i18n.PlatformMessages`, `bridge.SyncCoalescer`, `engine.runtime.StarbeamRuntime`,
`core.block.SealClass`) and the **absence** of bundled SpongeAPI
(`org/spongepowered/api/Sponge.class`, `org/spongepowered/plugin/builtin/jvm/Plugin.class` absent);
`SHA256SUMS.txt` verified against the jars. Descriptor was additionally parsed with
`org.spongepowered:plugin-meta:0.8.0 MetadataParser` (`loader=java_plain 1.0`, `license=MIT`,
`plugin id=starbeam`, entrypoint, 0 dependencies). Class major versions: adapter 61 (1.20.1/1.20.4),
65 (1.20.6), 69 (26.x); shared classes 61 in all jars.

## Scope notes / limitations

* **BentoBox/CoreProtect are Paper/Bukkit-ecosystem-only**; per the project lead's decision they
  are not required on Sponge. Consequence: `regions.mode: islands` has no island discovery
  (behaves as `multi` with explicit `regions.list`), `domain.auto-origin-from-island` is ignored,
  there is no `/starbeam island` command, and the bundled shared help text still contains a
  cosmetic `/starbeam island | bench ...` line (the `island` subcommand is not implemented; `bench`
  is).
* **Not runtime-verified on 1.20.1, 1.20.4, 26.1.2, 26.2, 26.3** (compile + 16 tests + descriptor/
  jar/class-version checks only). 1.20.1/1.20.4 jars are compiled against the Java 21 `11.0.0` API
  artifact with `--release 17`; they should link against the RC implementations of API 11.0.0 that
  those SpongeVanilla builds ship, but that was not run. 19/20/21-SNAPSHOT APIs may change; the
  resolved snapshot build numbers are recorded.
* **One service, many regions, one world identifier set.** All config world strings, RegionSpec
  worlds, event world keys and `-Dstarbeam.world` must use the same identifier (e.g.
  `minecraft:overworld`); config accepts bare names as `minecraft:` and stores them as given, so
  use namespaced ids when in doubt. Regions are bounded boxes (16..1024 per axis); region chunks
  must be loaded - the adapter never loads chunks itself. Region overlap is rejected.
* **No persistence of runtime-created bindings**: `region create` adds an in-memory binding (not
  auto-loaded); persisted regions live in `regions.list`. `sbm-warm-load`/`archive.directory`/
  `archive.sbm-file` are accepted for Paper config compatibility but the shared per-region layout
  and explicit `sbm-load` are used. `sbm-load` restores the stored map snapshot even if it no longer
  matches the live world (observed live: old empty-state SBM loaded -> A=0); use `region reload`/
  `reload` to rescan the world afterwards. `archiveload` validates A-count/baseline and rejects
  mismatches gracefully (observed live).
* **Archive policy identity**: the shared runtime labels its archives/SBM with `platform-v1`
  (Paper uses its own `air-only-v1` / `barrier-list-v1` labels). Archives are therefore not
  interchangeable with Paper's; Sponge and the other platform-core adapters share the same format.
* **Passability default** is Paper's: only air (+`extra-passable`) is passable in `passable-list`
  mode; water/lava are barriers unless listed. First-iteration `starbeam.conf` conversions add
  WATER/LAVA to keep the old behaviour.
* **Event coverage**: only `ChangeBlockEvent.Post` is listened to (final states, all block
  transactions). Edits that bypass Sponge's transaction system are not seen until an API notify or
  a rescan. There is no per-player event classification (the seal model never cares who edited).
* **Tick**: no public server-tick event in SpongeAPI 11+; the tick hook is a synchronous repeating
  Sponge scheduler task. If the `PluginContainer` were unavailable (not expected for a loaded
  plugin) the task is not scheduled and a warning is logged; nothing drains notifications then.
* **Visualization particles** rely on Sponge's particle API; the two signature families are
  bridged reflectively. If neither resolves, the command falls back to coordinate data lines.
  No client was connected in the live test to visually confirm particles.
* **Sponge service registry**: custom services are not offered by SpongeVanilla 11; use
  `StarbeamSponge.requireApi()` / `service()`. The `ProvideServiceEvent` listener is kept only as
  forward-compatible best effort.
* **Not built**: 1.21.x (out of scope); any `11.0.1-RC` API artifact (does not exist);
  SpongeForge/SpongeNeo-specific jars.
* **Admin edits are synchronous**: `build`/`selftest`/`set`/`break` wait for the runtime batch
  (bounded timeouts) on the server thread; selftest/glass/audit can cause brief tick lag on big
  regions (a one-off "Can't keep up" warning was observed during selftest on the live test).
  Idle ticking is non-blocking (event bridge + `host.tick()`).

## Files

```
platforms/sponge/
  pom.xml                              standalone Maven project; profiles mc1.20.1 ... mc26.3
  build.ps1                            JDK-aware build + tests + jar verification + SHA summaries
  README.md                            this file
  src/main/java/dev/starbeam/sponge/
    StarbeamSpongePlugin.java          @Plugin entrypoint: config -> PlatformService, events, tick, commands, viz sink
    SpongeRegionsConfig.java           config.yml (Paper schema) + legacy starbeam.conf + -Dstarbeam.* -> PlatformServiceConfig/RegionSpec
    SpongeBlockCodec.java              block name/id <-> Sponge BlockState/BlockType
    SpongeBlockPolicy.java             passable-list / barrier-list policy (Paper semantics + identity strings)
    SpongePlatformWorld.java           PlatformWorld + PlatformWorldEditor over ServerWorld
    StarbeamCommand.java               /starbeam (sb, star) -> PlatformCommandService
    SpongeCommandSource.java           CommandCause -> PlatformCommandSource
    SpongeVisualizationSink.java       viz particles (API 11/21 signature bridge) + data fallback
    StarbeamSponge.java                static accessor: api()/api(world)/requireApi()/service()
  src/main/resources/
    META-INF/sponge_plugins.json       Sponge plugin descriptor
    config.yml                         Sponge-tuned Paper-compatible config template
  src/test/java/dev/starbeam/sponge/   16 tests (config, metadata/args/accessor, world bridge, full PlatformService integration)
  tools/
    rcon-smoke.ps1                     dependency-free Minecraft RCON client for the live smoke
    smoke-commands.txt                 38-command full-feature live smoke sequence
    smoke-commands-oracle.txt          18-command oracle takeover / set / break / archive sequence
  build/
    Starbeam-1.1-sponge-mc<mc>.jar     6 deliverables (sizes/SHA above)
    SHA256SUMS.txt, build-summary.txt  generated by build.ps1
    test-summary.txt                   per-profile test results (16 tests each, 6/6 pass)
    runtime-verification-1.20.6.log    curated live SpongeVanilla 1.20.6 evidence
    runtime-console-1.20.6-full.log    raw full server console from the live run
    rcon-smoke*.log                    RCON sends (SpongeVanilla returns empty RCON bodies; see note)
```
