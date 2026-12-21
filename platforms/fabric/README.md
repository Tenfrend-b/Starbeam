# Starbeam 1.1 — Fabric adapter

Full-featured Fabric mod jars that embed the shared, pure-Java `starbeam-platform` runtime
(`PlatformService` + `PlatformHost`) in a Fabric server and expose it to players (commands) and to
other mods (API / takeover oracles).

One shared source tree (`src/main/java/dev/starbeam/fabric/` + per-namespace variants) is compiled
by six Loom subprojects. 1.20.x targets are remapped from official Mojang mappings to intermediary;
26.x ships **unobfuscated** (no Yarn, no Intermediary, no mapping files), so those targets use
Loom's non-remapping plugin against Mojang class names directly.

## Target matrix

| Subproject | Minecraft | Fabric API | Fabric Loader | Java | Loom plugin | Output |
|---|---|---|---|---|---|---|
| `v1_20_1` | 1.20.1 | 0.92.13+1.20.1 | 0.16.14 | 17 | `fabric-loom` (remap) | `build/Starbeam-1.1-fabric-mc1.20.1.jar` |
| `v1_20_4` | 1.20.4 | 0.97.3+1.20.4 | 0.16.14 | 17 | `fabric-loom` (remap) | `build/Starbeam-1.1-fabric-mc1.20.4.jar` |
| `v1_20_6` | 1.20.6 | 0.100.8+1.20.6 | 0.16.14 | 21 | `fabric-loom` (remap) | `build/Starbeam-1.1-fabric-mc1.20.6.jar` |
| `v26_1_2` | 26.1.2 | 0.155.5+26.1.2 | 0.20.1 | 25 | `net.fabricmc.fabric-loom` (no-remap) | `build/Starbeam-1.1-fabric-mc26.1.2.jar` |
| `v26_2` | 26.2 | 0.161.2+26.2 | 0.20.1 | 25 | `net.fabricmc.fabric-loom` (no-remap) | `build/Starbeam-1.1-fabric-mc26.2.jar` |
| `v26_3` | 26.3 | 0.170.0+26.3 | 0.20.1 | 25 | `net.fabricmc.fabric-loom` (no-remap) | `build/Starbeam-1.1-fabric-mc26.3.jar` |

**1.21.x is intentionally not a target.** Toolchain: Loom **1.20.2** + Gradle **9.9.2** + JDK **25**
(JBR 25.0.4.1 — the Zulu 25.0.5.1 build has a broken jar zipfs and fails Loom's merged-jar step).
All targets compile with javac 25 using `--release` 17 / 21 / 25. See [BUILD-REPORT.md](BUILD-REPORT.md)
for exact commands, roles and evidence (what was runtime-verified vs statically validated).

## What the mod does

`dev.starbeam.fabric.StarbeamFabricMod` is the `main` entrypoint in `fabric.mod.json`; the mixin
config `starbeam.mixins.json` adds `LevelChunkMixin` (server side).

1. **`ServerLifecycleEvents.SERVER_STARTED`** — loads config, resolves each configured region's
   dimension (`ServerLevel`), creates a `FabricPlatformWorld` per region, installs the
   `PlatformWorldFactory`, registers every `RegionSpec` and starts the shared **`PlatformService`**
   (`service.init()`): per-region `PlatformHost` baseline scans run synchronously on the server
   thread. Regions whose dimension is not loaded are still registered as bindings (they can be
   loaded later with `/starbeam region load`). Optional loopback bridge, visualization sink and
   fallback watchers are attached. A failed start is logged and never crashes the server
   (`StarbeamFabric.lastFailure()`).
2. **`ServerTickEvents.END_SERVER_TICK`** — fallback chunk watchers scan their chunks, then
   `service.tick()` (shared event-bridge flush + every region host tick), then visualization
   refresh.
3. **`ServerLifecycleEvents.SERVER_STOPPING`** — stops visualizations, closes the bridge and
   `service.close()` (idempotent).
4. **Block-write Mixin** (`LevelChunkMixin` → `FabricBlockHook`): injects at `RETURN` of
   `LevelChunk.setBlockState(...)`, the single funnel every server-side block-state write passes
   through. **All** block changes are reported to `service.notifyBlockChanged(world, x, y, z)`:
   player placement/breaking, pistons, explosions, fluid flow, dispensers, commands, worldgen
   edits, other mods' direct `setBlock` calls. Legacy (1.20.x) variant targets
   `setBlockState(BlockPos, BlockState, boolean)`; modern (26.x) variant targets
   `setBlockState(BlockPos, BlockState, int)`. `injectors.defaultRequire=1`, so a missing target
   fails loudly at startup instead of silently losing coverage.
5. **`PlayerBlockBreakEvents.AFTER`** and **`UseBlockCallback`** — extra immediate dirty
   neighbourhoods around player breaks/uses (prompt notification independent of the Mixin; the
   use callback fires before placement, so the shared event bridge applies the queued positions at
   the tick boundary after the mutation). Events never cancel or alter gameplay.
6. **`FabricChunkWatcher`** — event-independent fallback: every tick re-reads
   `chunkScanPerTick` chunks per region (round-robin) against the baseline shadow snapshot and
   feeds differing cells to `service.notifyBlockChanged`. Covers anything that might evade a
   notification and picks up chunks that load after the start scan and changed while unloaded.
   Eventual within one sweep (64 chunks = 64 ticks ≈ 3.2 s for 128³ at default 1 chunk/tick).
   Set `starbeam.fabric.chunkScanPerTick=0` to disable (the Mixin remains).

### Regions, coordinates, passability, editing

- Regions are **host-world boxes** (`RegionSpec`: id, dimension, origin, size, owner, island, test
  centre). The default config is one region `overworld` in `minecraft:overworld` at origin
  `(0,0,0)`, size `128×128×128` (2,097,152 cells; 64 chunks). Multiple regions per world and
  regions in other dimensions (nether, end, custom) are supported; dimensions are matched by
  registry id (`minecraft:overworld`, …).
- The shared `PlatformService` handles multi-region routing (`regionAt`), overlap checks, runtime
  `region load|unload|reload|loadall|unloadall|create|remove`, archives and command context.
- Shared-service API coordinates are **host-world coordinates**. Region-local coordinates
  (`world - origin`, `0..size-1`) are available through `StarbeamFabric.regionApi(regionId)` /
  `PlatformRegion.api()` (and the engine/`PlatformHost`).
- Passability policy: configurable through `policy.mode` and its block lists (see
  [Barrier types](#barrier-types-passability-policy)). The default is `passable-list` with no
  extras, i.e. **air-only** (`BlockState.isAir()`): fluids, torches, flowers, slabs, stone, glass
  and every other non-air block are barriers. `barrier-list` inverts this so only the listed blocks
  are barriers. Use takeover oracles for per-coordinate or mod-aware rules.
- Chunks that are not loaded read as **barriers (fail-closed)**; the adapter never force-loads a
  chunk from inside a scan unless `loadChunksAtStart=true` (default `false`, opt-in, can be slow).
  Once a chunk loads, the Mixin and the watcher report its cells.
- **Writable** (`PlatformWorldEditor`): `/starbeam set`, `break`, `build` and the glass audit data
  work against live blocks. `setBlock` accepts `AIR`, `STONE`, `GLASS` (shared `BlockKinds`) and
  registry ids / paths (`minecraft:stone`, `stone`, `glass`, `white_stained_glass`, …); writes go
  through the normal `Level.setBlock` path with client + neighbour updates. `blockType` returns
  the registry id (or `AIR`); `isGlass` recognises glass, stained/tinted glass and glass panes.
- **Not persisted as live world state by the adapter**: the engine state is in memory; the shared
  layer provides the `/starbeam save|archivecheck|archiveload|sbm-*` archive formats (group
  archives v2 + `.sbm`) under the configured data directory, and every start rescans the live
  world as before.

## Commands (`/starbeam`)

Registered with Brigadier through Fabric API (`CommandRegistrationCallback`, `fabric-command-api-v2`)
and forwarded 1:1 to the shared `PlatformCommandService` (so Fabric has the same command set,
argument grammar, output and i18n as Paper):

```
/starbeam <subcommand> ...     permission: starbeam.admin = vanilla permission level 2 (op/gamemaster;
                               console, RCON and command blocks pass)
```

Subcommands (shared model): `status`, `groups`, `at <x> <y> <z>`, `set <x> <y> <z> <material>`,
`break <x> <y> <z>`, `build <room5|room9|two|s1|clear>`, `selftest`, `audit`, `auditdeep`, `save`,
`archivecheck`, `archiveload`, `sbm-save`, `sbm-verify`, `sbm-load`, `sbm-info`, `regions`,
`region <list|info|load|unload|reload|loadall|unloadall|create|remove> [args]`, `oracle
<status|stats|demo on|demo off|clear>`, `notify <x> <y> <z>`, `perf <status|report|csv|reset|on|off|track>`,
`glass`, `viz [stop] [radius] [seconds] [ghost]`, `api`, `runtime <pause|resume>`, `bench`, `reload`,
`help`. Tab completion comes from `PlatformCommandService.complete`; the root command is gated on
vanilla permission level 2 and `PlatformCommandSource.hasPermission("starbeam.admin")` is mapped
to the same check. All output is localised by the shared i18n (`zh-CN` default; `zh-TW`, `en`;
`STARBEAM_LANG` / `-Dstarbeam.lang` / `starbeam.fabric.language` override).

`/starbeam viz` renders through a Fabric `VisualizationSink` (`FabricVisualizationSink`): server-side
particles via `ServerLevel.sendParticles` — white `END_ROD` for A cells, red `FLAME` for enclosed
ghost air — no client mod needed. Each refresh draws a rotating sample (400 A + 160 ghost points,
every 10 ticks) until the visualization's deadline or `viz stop`; the full data summary is printed
by the command and also available in the shared `VisualizationData`.

## Public API for other mods

`StarbeamFabric.api()` returns the world-coordinate `StarbeamPlatformAPI` of the primary world
(queries/notifications are routed to the owning region by the shared service):

```java
import dev.starbeam.fabric.StarbeamFabric;
import dev.starbeam.platform.PlatformService;
import dev.starbeam.platform.api.*;

StarbeamPlatformAPI api = StarbeamFabric.api();          // world coords (primary world)
PlatformQueryResult r = api.query(worldX, worldY, worldZ); // thread-safe
if (r.isSealed()) { /* fresh, confirmed sealed */ }
else if (r.isPending() || r.isUnavailable()) { /* not safe yet / no answer: defer or deny */ }

StarbeamPlatformAPI local = StarbeamFabric.regionApi("spawn"); // region-local coords of one region
StarbeamPlatformAPI nether = StarbeamFabric.api("minecraft:the_nether"); // explicit world

StarbeamFabric.notifyWorldBlockChanged(worldX, worldY, worldZ);        // primary world
StarbeamFabric.notifyBlockChanged("minecraft:overworld", x, y, z);     // explicit world
StarbeamFabric.requestResync();                                        // rescan all loaded regions

PlatformService service = StarbeamFabric.service(); // full shared layer: regions, archives, audits, commands, perf
```

Static helpers: `api()`, `api(world)`, `regionApi(id)`, `regionHost(id)`, `service()`,
`serviceOrNull()`, `isRunning()`, `state()`, `stats()`, `lastStartReport()`, `lastFailure()`,
`regionIds()`, `worlds()`, `primaryWorld()`, `origin()`, `size()`, `notifyWorldBlockChanged(...)`,
`notifyBlockChanged(world,x,y,z)`, `notifyBlocksChanged(world,positions)`, `requestResync()`.

### Takeover / oracle API

Oracles are manager-level in the shared layer and apply to every region (loaded regions rescan on
the next tick; unloaded ones use the oracle set when they load):

```java
BlockStateOracle myOracle = (x, y, z, passableByDefault) -> {
    if (myModTreatsAsAir(x, y, z)) return BlockClassification.PASSABLE;
    if (myModTreatsAsBarrier(x, y, z)) return BlockClassification.BARRIER;
    return null; // defer to next oracle, then world default
};
StarbeamFabric.service().registerBlockStateOracle(myOracle, 100);
// ... later:
StarbeamFabric.service().unregisterBlockStateOracle(myOracle);
```

While any oracle is registered the service is in takeover mode (`isTakeoverMode()`), status shows
`RESYNCING`/`PENDING` until the rescan completes, and `policyVersion` ends in `+takeover`.
Oracle callbacks receive region-local coordinates and the world default (`passableByDefault` =
`world.isPassable`, computed by the configured policy) read immediately before; first non-null
wins; exceptions defer. They
run on the server thread during scans/diffs — keep them fast and do not call back into host
mutation/lifecycle methods. Also available: `/starbeam oracle ...` (status/stats/demo on/off/clear),
`clearBlockStateOracles()`, `blockStateOracles()`, `oracleStatsLine()`.

### Archives, audits, perf

Through `StarbeamFabric.service()` and the commands: `saveArchive/checkArchive/loadArchive`,
`saveSbm/verifySbm/loadSbm/sbmInfo` (files under `dataDirectory/regions/<id>/…`), `audit(id|null)`,
`auditDeep`, `auditAll`, `auditDeepAll`, `auditGlass(world,cx,cy,cz,radius)`,
`visualization(world,cx,cy,cz,radius,ghosts)`, `perf()` (report lines / CSV / reset / track).
`/starbeam glass` and `/starbeam audit` use the shared glass-house audit; `isGlass` comes from the
Fabric world. Browser/visualization data outside the game: `service.visualization(...)` returns
`VisualizationData` (world-coordinate A-cell/ghost point lists + summary lines).

### Optional loopback bridge

Set `starbeam.fabric.bridgePort=0` (ephemeral) or a fixed loopback port to start the shared
`BridgeServer` bound to `127.0.0.1:<port>` with `service.api(primaryWorld)` (world coordinates).
Commands: `ping`, `help`, `status`, `stats`, `groups`, `query x y z`, `notify x y z` — one JSON line
each. Default `-1` (disabled). Oracles/region edits are in-process only.

## Configuration

File: `config/starbeam-fabric.properties` in the server working directory (optional; path overridable
with `-Dstarbeam.fabric.config=…`), read at `SERVER_STARTED`; JVM system properties (`-D…`) override
the file. Every key is optional.

### Star map / regions (multi-region)

| Key | Default | Meaning |
|---|---|---|
| `starbeam.fabric.enabled` | `true` | `false` = host nothing |
| `starbeam.fabric.regions` | `overworld` | comma-separated region ids to enable |
| `starbeam.fabric.region.<id>.world` | `starbeam.fabric.world` / `minecraft:overworld` | dimension id (`overworld`, `the_nether`, `the_end`, namespaced) |
| `starbeam.fabric.region.<id>.origin.x/y/z` | global `origin.*` (0) | host-world position of local (0,0,0) |
| `starbeam.fabric.region.<id>.size` | global `size` (128) | cube extent (rounded up to 16, 16..1024) |
| `starbeam.fabric.region.<id>.size.x/y/z` | `size` | per-axis extent override |
| `starbeam.fabric.region.<id>.owner` | empty | optional owner name (region ownership / `regionsOwnedBy`) |
| `starbeam.fabric.region.<id>.island` | empty | optional island id |
| `starbeam.fabric.region.<id>.testCenter.x/y/z` | region centre | centre used by `build`/`selftest` |
| `starbeam.fabric.region.<id>.enabled` | `true` | skip a listed region |
| `starbeam.fabric.world` | `minecraft:overworld` | default world (single-region legacy key) |
| `starbeam.fabric.origin.x/y/z`, `starbeam.fabric.size`, `.size.x/y/z` | `0`, `128` | legacy single-region defaults used when region keys are absent |

Example multi-region config:

```properties
starbeam.fabric.regions=spawn,base,nether
starbeam.fabric.region.spawn.world=overworld
starbeam.fabric.region.spawn.origin.x=0
starbeam.fabric.region.spawn.origin.y=0
starbeam.fabric.region.spawn.origin.z=0
starbeam.fabric.region.spawn.size=128
starbeam.fabric.region.spawn.owner=alice
starbeam.fabric.region.base.world=minecraft:overworld
starbeam.fabric.region.base.origin.x=512
starbeam.fabric.region.base.origin.z=0
starbeam.fabric.region.base.size=256
starbeam.fabric.region.nether.world=the_nether
starbeam.fabric.region.nether.origin.x=0
starbeam.fabric.region.nether.origin.z=0
starbeam.fabric.region.nether.size=64
```

### Barrier types (passability policy)

One policy applies to every configured region. It is the **world default**: a registered
`BlockStateOracle` still overrides it in takeover mode. Block names are Minecraft registry ids
(case-insensitive; a bare path such as `GLASS` means `minecraft:glass`), comma- or
whitespace-separated. A listed id matches all block states of that block. Unknown ids stay in the
policy identity in the startup log but match no block.

| Key | Default | Meaning |
|---|---|---|
| `starbeam.fabric.policy.mode` | `passable-list` | `passable-list`: air + `policy.extra-passable` are PASSABLE, every other block is a BARRIER. `barrier-list`: only `policy.barrier-list` blocks are BARRIER; every unlisted block (air, decoration, unlisted solids) is PASSABLE. Aliases: `barrier`/`barriers`/`barrier_whitelist` → `barrier-list`; `passable`/`passable_whitelist`/`air-only` → `passable-list`. An unknown mode is reported and falls back to air-only `passable-list`. |
| `starbeam.fabric.policy.extra-passable` | empty | Only for `passable-list`: additional block ids to treat as PASSABLE, e.g. `water,short_grass`. |
| `starbeam.fabric.policy.barrier-list` | empty | Only for `barrier-list`: the complete set of block ids treated as BARRIER. Empty means everything is passable. |

Default (air only is passable; every non-air block is a barrier):

```properties
starbeam.fabric.policy.mode=passable-list
# optional: also treat these blocks as passable
starbeam.fabric.policy.extra-passable=water,short_grass
```

Only a glass shell counts as airtight (only the listed blocks are barriers; stone, dirt, wood,
water, air and all other blocks are passable):

```properties
starbeam.fabric.policy.mode=barrier-list
starbeam.fabric.policy.barrier-list=glass,white_stained_glass,tinted_glass,glass_pane
```

The effective policy is logged at startup as `policy=mode=… extraPassable=… barrierList=…`.
The config file is read at server startup, so a policy change takes effect after a restart and
applies to all regions. Fabric always rebuilds from the live world at startup; archives are
imported only by an explicit `sbm-load`/`archiveload`. Saved
archives do not record the Fabric policy lists (the shared layer uses its `platform-v1` label), so
after changing the policy, rescan rather than reusing an old archive, then take a fresh
`sbm-save`/`save`. `/starbeam status` still prints `policy=platform-v1`; that is the shared archive
label, not the configured block policy.

### Shared-service, change tracking, bridge

| Key | Default | Meaning |
|---|---|---|
| `starbeam.fabric.chunkScanPerTick` | `1` | fallback watcher chunks per tick per region; `0` disables |
| `starbeam.fabric.loadChunksAtStart` | `false` | force-load/generate region chunks at start (slow) |
| `starbeam.fabric.bridgePort` | `-1` | `-1` off, `0` ephemeral, `1..65535` fixed loopback port |
| `starbeam.fabric.breakDirtyRadius` | `2` | extra dirty neighbourhood radius for player breaks |
| `starbeam.fabric.useDirtyRadius` | `2` | extra dirty neighbourhood radius for block use/placement |
| `starbeam.fabric.language` | `zh-CN` | `zh-CN`, `zh-TW`, `en` (env `STARBEAM_LANG` / `-Dstarbeam.lang` also honoured) |
| `starbeam.fabric.dataDirectory` | `starbeam-data` | root for archives/SBM/perf/lang overrides |
| `starbeam.fabric.queueCapacity` | `1024` | shared runtime command queue capacity |
| `starbeam.fabric.coalesceWindowMs` | `250` | shared event-bridge coalescing window (ms) |
| `starbeam.fabric.archiveEnabled` | `true` | group archives v2 on/off |
| `starbeam.fabric.sbmDeflate` | `true` | deflate `.sbm` payloads |
| `starbeam.fabric.autoAudit` | `true` | auto audit on archive save |
| `starbeam.fabric.logBatches` | `false` | verbose batch logging |

## Build

Prereq (from the repository root) — builds the shared modules shaded into every mod jar
(`starbeam-core`, `starbeam-engine`, `starbeam-bridge`, `starbeam-platform`):

```powershell
mvn -o -q -pl starbeam-platform -am package -DskipTests
```

Then, from `platforms/fabric/`:

```powershell
powershell -ExecutionPolicy Bypass -File scripts/build.ps1                          # all six targets
powershell -ExecutionPolicy Bypass -File scripts/build-120x.ps1                     # 1.20.x only
powershell -ExecutionPolicy Bypass -File scripts/build-26x.ps1                      # 26.x only
powershell -ExecutionPolicy Bypass -File scripts/build.ps1 -Targets v1_20_1,v26_3   # subset
```

`scripts/build.ps1` selects a JDK 25 whose jar zipfs works (JBR 25.0.4.1 at
`C:\Users\tenfr\.jdks\jbr-25.0.4.1`; the Zulu 25.0.5.1 zip from `_scaffold/.jdk` has a broken
zipfs), locates the cached Gradle 9.9.2 distribution, and uses the isolated Gradle home
`platforms/fabric/.gradle-home2` when present (see BUILD-REPORT.md for why: shared-cache lock
contention with other Gradle builds on this machine). Tasks: `:v1_20_x:remapJar` for 1.20.x
(remap to intermediary; output written to `build/Starbeam-1.1-fabric-mc<mc>.jar`) and
`:v26_x:jar` for 26.x (unobfuscated; plain jar written to the same place). `--configure-on-demand`
keeps only the requested Loom subprojects configured.

What gets built: shared sources compile against Fabric API + Minecraft per target; `processResources`
expands `fabric.mod.json` and `starbeam.mixins.json` with the exact versions; the `jar` task shades
`starbeam-core` + `starbeam-engine` + `starbeam-bridge` + `starbeam-platform`; 1.20.x goes through
`remapJar` (Mixin annotations statically remapped + refmap `starbeam.refmap.json`); `fabric.mod.json`
declares `mixins: ["starbeam.mixins.json"]`, the entrypoint and exact per-target deps.

## Limits / honest notes

- **Minecraft 26.x has no mappings** (unobfuscated). The 26.x jars are not remapped and carry
  `Fabric-Mapping-Namespace: official`; they depend on that MC version only. The 1.20.x jars are
  remapped to intermediary (`Fabric-Mapping-Namespace: intermediary`).
- **Mixin target is version-specific**: legacy `setBlockState(…, boolean)` (1.20.1/1.20.4/1.20.6),
  modern `setBlockState(…, int)` (26.1.2/26.2/26.3). Each target is compiled and the Mixin
  annotation processor validates the target during the build; a runtime injection failure is
  fail-fast (`defaultRequire=1`).
- **One server → one `PlatformService`**; regions are configured declaratively in the properties
  file or managed at runtime with `/starbeam region …` (create/remove); they are not persisted
  between restarts unless re-created by config.
- **Default policy is air-only** (`passable-list`); fluids/slabs/torches are barriers unless
  `policy.extra-passable` lists them or an oracle says otherwise. `barrier-list` inverts the
  default to only the listed blocks. Chunks that are not loaded are fail-closed barriers (no
  implicit chunk generation from scans).
- **`/starbeam` root needs vanilla permission level 2 (op/gamemaster)**; console/RCON pass. There
  is no separate permissions plugin integration (set `starbeam.admin` mapping is vanilla level 2).
- **Particles need players nearby** to be visible (normal Minecraft particle view distance); no
  client mod or extra packet is required. The point list itself (up to 20 000 points) is printed by
  the command and available via `service.visualization(...)`.
- **Single-threaded**: all world reads/writes, commands and hosts run on the server thread;
  `service.tick()` is called from `END_SERVER_TICK`. Heavy commands (`audit`, `auditdeep`, `bench`,
  `selftest`, `build`, `archiveload`, `sbm-load`) run synchronously on the server thread (same as
  the shared command model); size regions/workloads accordingly.
- **Runtime verification**: see BUILD-REPORT.md for what was actually run (dev server / smoke)
  versus compile + static jar validation per target.

## Files

```
platforms/fabric/
  build.gradle, settings.gradle, gradle.properties     Loom multi-version build
  src/main/java/dev/starbeam/fabric/
    StarbeamFabricMod.java        ModInitializer: lifecycle, tick, block events, commands
    StarbeamFabric.java           static facade + Session (service, worlds/levels, watchers, tick)
    FabricAdapterConfig.java      multi-region config file + system properties
    FabricBlockPolicy.java        passable-list / barrier-list barrier classification
    FabricPlatformWorld.java      PlatformWorld + PlatformWorldEditor over one world box
    FabricChunkWatcher.java       optional tick-based fallback scan
    FabricBlockHook.java          Mixin target hook (world write -> service.notifyBlockChanged)
    FabricCommands.java           Brigadier `/starbeam` -> PlatformCommandService + source wrapper
    FabricVisualizationSink.java  server-side particles for /starbeam viz
  src/legacy/java/dev/starbeam/fabric/   1.20.x: LevelChunkMixin(boolean), FabricCompat (ResourceLocation/hasPermission(int))
  src/modern/java/dev/starbeam/fabric/   26.x:   LevelChunkMixin(int), FabricCompat (Identifier/Permissions/4-arg setBlock)
  src/main/resources/fabric.mod.json, starbeam.mixins.json
  src/test/java/dev/starbeam/fabric/FabricBlockPolicyTest.java   policy/config unit tests
  scripts/build.ps1, build-120x.ps1, build-26x.ps1, runtime_smoke.py
  build/Starbeam-1.1-fabric-mc<mc>.jar               deliverables (+ build logs)
  README.md, BUILD-REPORT.md
```
