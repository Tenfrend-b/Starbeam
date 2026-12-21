# Starbeam Platform — host-neutral complete runtime / service layer (1.1)

`starbeam-platform` is the pure-Java, loader-neutral **full runtime and service layer** for Starbeam
1.1 on non-Paper platforms. It is not a reduced "bridge" or a single-region demo: every feature Paper's
`StarbeamService` / `RegionService` / listener / command / archive stack provides has a shared,
loader-neutral implementation here, and the four non-Paper adapters (Sponge, Fabric, Forge,
NeoForge — across their Minecraft versions) reuse it in full. Adapters keep only the genuinely
platform-specific parts: world block access and writes, event hooking, the server tick, command sender
glue, particle/rendering, config parsing and the data directory.

- **Version:** 1.1 (same as the parent project; no version bump)
- **Java:** 17 bytecode (`maven.compiler.release=17`), built offline with Maven
- **Runtime dependencies:** `starbeam-engine` (+ `starbeam-core` transitively) and `starbeam-bridge`
  (`SyncCoalescer`, `FlushPolicy`, `WorldKey` — the same coalescing/backoff primitives Paper uses)
- **No** Bukkit, Paper, Minecraft, Sponge, Fabric, Forge or NeoForge types
- **Source layout:**
  - `dev.starbeam.platform` — `PlatformService` (multi-region runtime), `PlatformRegion` (per-region
    facade), `RegionSpec`, `PlatformServiceConfig`, `PlatformWorldFactory`, `PlatformEdit`,
    `PlatformConfig`, `PlatformHost` (single-region compatibility host)
  - `dev.starbeam.platform.api` — pure API: `StarbeamPlatformAPI`, `PlatformWorld`,
    `PlatformWorldEditor`, `BlockKinds`, `BlockStateOracle`, `BlockClassification`, `PlatformVerdict`,
    `PlatformQueryResult`, `PlatformGroupInfo`
  - `dev.starbeam.platform.event` — `PlatformEventBridge` (per-world coalescing/quiescence bridge)
  - `dev.starbeam.platform.command` — `PlatformCommandService`, `PlatformCommandSource`,
    `PlatformSelfTest`
  - `dev.starbeam.platform.i18n` — `PlatformMessages` + bundled `en`/`zh-CN`/`zh-TW` (resources and
    embedded fallback `PlatformBundledLang`)
  - `dev.starbeam.platform.perf` — `PlatformPerfTracker`
  - `dev.starbeam.platform.audit` — `GlassHouseAudit`, `VisualizationData`, `VisualizationSink`
  - `dev.starbeam.platform.oracle` — `DemoBarrierOracle`
  - `dev.starbeam.platform.bridge` — optional loopback `BridgeServer` / `PlatformBridge`

## Feature parity map (Paper → shared platform layer)

| Paper feature | Shared platform implementation |
|---|---|
| `StarbeamService`: single/islands/multi bindings, routing, load/unload/reload/create/remove, preload/preloadOwners, region info | `PlatformService` + `RegionSpec` + `PlatformWorldFactory` (bindings are adapter-configured; dynamic `createRegion` supported; pairwise-disjoint routing per world) |
| `RegionService`: baseline scan, `SealEngine`, runtime worker, quiescence, event diff | `PlatformHost` embedded per loaded region (`PlatformRegion.host()`); scan through oracles/world default; runtime is the only write path |
| `StarbeamListener` event bridge: coalescing pending set, next-tick flush, quiescence split, 1→2→5→10 retry backoff, slow-window warning, runnable/deferred/unloaded | `PlatformEventBridge` (per world) + `PlatformService.notifyBlockChanged(s)`; reuses `SyncCoalescer`/`FlushPolicy`/`WorldKey` from `starbeam-bridge` |
| Takeover `BlockStateOracle`: priority, registration order, defer, exception fallback, rescan on register/unregister, every scan/diff/event/oracle-classified, `+takeover` policy | manager-level registry in `PlatformService` (`registerBlockStateOracle`, `unregister`, `clear`, `blockStateOracles`, `isTakeoverMode`, `registerDemoOracle`/`clearDemoOracle`); applies to every loaded region (rescan on next tick) and to future loads (registered before `start()`) |
| Freshness: `query`/`verdict`/`isSealed`/`groupAt`/`groups`/`awaitCurrent`; PENDING/Unavailable reasons; never stale SEALED | `PlatformService.query(world,x,y,z)`, `verdict`, `isSealed`, `groupAt`, `groups()/groups(region)`, `awaitCurrent`; region-local equivalents on `PlatformRegion` / `PlatformHost`; bridge-pending and host-pending both force PENDING and empty groups |
| Group archive v2 (`latest.tsv` + `groups-rev<rev>.tsv`) save/check/load | `PlatformRegion.saveArchive/checkArchive/loadArchive`; service-level `saveArchive(regionId|null)` etc. across all loaded regions; paths `<dataDir>/regions/<id>/latest.tsv`, `groups-rev<rev>.tsv` |
| `.sbm` v2 save/verify/load/info | `PlatformRegion.saveSbm/verifySbm/loadSbm/sbmInfo`; `<dataDir>/regions/<id>/starmap/domain.sbm`; policy/mapping/origin/world/size/epoch/revision validation, fail-closed, restamp on load, disabled while takeover is active |
| `verify()` / audit / auditdeep | `PlatformRegion.audit()` / `auditDeep()`; service `audit(id|null)`, `auditDeep(id|null)`, `auditAll()`, `auditDeepAll()` (worker paused during verification; deep also compares `currentPartition` with the pure-BFS `oraclePartition`) |
| Per-placement perf tracker: per-edit + rolling p50/p95/p99 + slow points + CSV | `PlatformPerfTracker` (`service.perf()`, `trackPlace/trackBreak/trackEdit`, `reportLines`, `writeReportCsv`, `reset`, `on/off/track`); bridge flush + applied `BatchResult` timings |
| Admin command model `/starbeam ...` | `PlatformCommandService` (`service.commands()`) + `PlatformCommandSource`; full subtree incl. `status groups at set break build selftest audit auditdeep save archivecheck archiveload sbm-save sbm-verify sbm-load sbm-info regions region oracle notify perf glass viz api runtime bench reload help` |
| i18n `en`/`zh-CN`/`zh-TW`, env/JVM/config precedence, `<dataDir>/lang` overrides, list help | `PlatformMessages.init(requested, dataDir, logger)`; bundled resources **and** build-time embedded Base64 fallback (loader classloaders that hide `/lang/*.yml`, e.g. NeoForge/Forge, still resolve every key) |
| Glass-house audit | `GlassHouseAudit.audit(region, cx,cy,cz, radius)` → `Result` (data + text); `service.auditGlass(world,cx,cy,cz,radius)` |
| Group visualizer: A cells + ghost air, particles | `VisualizationData` (world-coordinate A/ghost points, samples, lines) + `VisualizationSink` render hook (`show`/`stop`, optional); without a sink `viz` still prints data |
| Self-test (clean → room5 → break → repair → two rooms → door → S1 → cleanup) | `PlatformSelfTest` via `service.commands().execute(..., "selftest")`; repeatable (baseline taken after the clean step) |
| Loopback bridge ("bridge mods" that cannot compile against the API) | `dev.starbeam.platform.bridge.BridgeServer` + `PlatformBridge`; can serve `service.api(world)`; loopback only; limited to notify/query/status/stats/groups/ping/help |

## Architecture

```
adapter hooks                                        PlatformService (one per server / world set)
─────────────────────────────────────────────       ───────────────────────────────────────────
World access/writes   PlatformWorld (+Editor) ─┐
tick (server thread)  service.tick() ──────────┼──►  event bridge per world: coalescing pending set
events/poll fallback  service.notifyBlockChanged    │   (SyncCoalescer + FlushPolicy + WorldKey)
commands              service.commands()            │   flush: quiescence split -> handoff to hosts
oracle registrations  service.registerBlockState...  │   deferred stays pending, unloaded dropped
data dir / logger     PlatformServiceConfig         ▼
particles             VisualizationSink          PlatformRegion per binding (RegionSpec, world)
                                                  └─ PlatformHost while loaded
                                                       ├─ BinaryStarMap + SealEngine (applied mirror)
                                                       ├─ StarbeamRuntime worker (single writer)
                                                       └─ pending local positions / in-flight batch
```

### Regions and bindings

A **binding** is a `RegionSpec`: id, host world identifier, world-coordinate origin, extents
(16..1024 per axis, rounded to 16), optional owner/island/test centre. Bindings are pairwise disjoint
per world. A binding may exist **unloaded**; `loadRegion` obtains a `PlatformWorld` (prebuilt via
`addRegion(spec, world)` or created by `PlatformWorldFactory.create(spec)`) and starts an embedded
`PlatformHost`: full scan → `BinaryStarMap`/`SealEngine.rebuildIndexFromMap` → runtime worker at a new
epoch. `unloadRegion` saves archives (when `archiveEnabled`), closes the worker and releases a
factory-owned world. `reloadRegion` rescans a loaded region synchronously under a new epoch (or loads
it); `rebuildBaseline` rescans all loaded regions. `createRegion` only adds a binding (like Paper's
`/starbeam region create`); `removeRegion` unloads and removes it. Bindings are in-memory: adapters
parse their config into `RegionSpec`s on every server start (Paper behaves the same for dynamically
created regions); archives and `.sbm` files persist under the data directory.

`PlatformConfig.origin` is display metadata only. **Everything else uses host world coordinates plus
a world identifier** (`query(world,wx,wy,wz)`, `notifyBlockChanged(world,wx,wy,wz)`, ...), and the
service routes to the covering region and converts to region-local coordinates. The adapter must use
one consistent world identifier everywhere: `RegionSpec.world`, `PlatformServiceConfig.defaultWorld`,
`notifyBlockChanged(world,...)`, `PlatformCommandSource.worldName()`, `service.api(worldName)`, the
`PlatformWorldFactory` lookup. `PlatformRegion.api()` / `PlatformHost.api()` remain region-local views
(the compatibility contract).

### Freshness: never a stale SEALED

The applied `SealEngine.map()` in each host is the barrier mirror. Two pending layers exist:

1. **Event bridge (per world).** `notify*` only records world positions in the coalescing pending set
   and schedules a flush for a later tick. While the world's bridge holds any position, every
   `service.query` for that world returns `PENDING("PENDING_BLOCK_CHANGES")`, `groups()` /
   `groupAt()` are empty, `api(world).status()` is `PENDING`, and `isQuiescent()` is false — even for
   regions whose positions are not (yet) affected. This is deliberately conservative.
2. **Host pending + in-flight batch (per region).** A bridge flush hands runnable positions
   (loaded + quiescent regions) to the host's pending set; deferred positions (busy regions) stay in
   the bridge and are retried with backoff; positions in unloaded/terminally failed regions are
   dropped (their next load rescans the world). The host keeps a position pending until either it is
   verified same-class against the applied map or the batch that reflects its latest notification
   sequence has been applied. Re-notifying the same position while a batch is in flight bumps its
   sequence; when the batch applies the newer entry survives and is re-diffed (ABA-safe: place then
   break cannot lose the compensating edit). The host is not quiescent while an accepted batch is
   unapplied; `tick()` never diffs against a lagging map.

`SEALED`/`OPEN` are only returned from a fully quiescent, published state with no bridge pending, no
host pending/in-flight work and no rescan due. `PENDING`/`UNAVAILABLE` are lifecycle states and never
imply sealed.

`PlatformService.tick()` (server thread) does, in order: at most one due event-bridge flush per
world → `host.tick()` for every loaded region (rescan when due, finalize applied batch, submit diffs
only when quiescent) → complete perf records for quiescent worlds. It never waits for batch
application. A baseline rescan happens synchronously **on the tick thread** only when due (oracle
change, `requestResync`, `RESYNCING` fence auto-recovery, reload, archive load).

`flushNow([ms])` drives `tick()` and waits for full idleness (tests, command threads, shutdown);
`awaitQuiescent(ms)` only polls. Never call them on the tick thread with pending work.

### Takeover oracles (manager-level)

- `registerBlockStateOracle(oracle[, priority])` / `unregisterBlockStateOracle` /
  `clearBlockStateOracles` / `blockStateOracles` / `isTakeoverMode` / `oracleStatsLine` on
  `PlatformService` (also reachable through `api(world)` and `PlatformRegion`). One registry applies
  to **all** regions.
- Ordered by priority descending, then registration order; re-registering the same instance replaces
  its entry. During scan/diff every in-bounds world cell is classified once: `passableByDefault` is
  exactly `world.isPassable(x,y,z)` read immediately before the call; the first non-null result wins;
  `null` defers to the next oracle; an exception is counted (`oracleErrors`, `lastOracleError` in the
  host stats) and defers; finally the world default is used.
- Registering/unregistering after `init()` immediately marks every loaded region with a pending
  rescan: queries become `PENDING("RESCAN_PENDING")`, groups empty, `api(world).status()` is
  `RESYNCING`; the next `tick()`/`flushNow()` rebuilds each baseline under a new epoch with policy
  `platform-v1+takeover` while any oracle is registered. Pending notifications are kept and diffed
  after the rescan.
- Before `init()` / before a region is loaded: registration updates the registry; the initial scan of
  every region loaded later uses it (registered before `host.start()`).
- `registerDemoOracle()` enables the built-in `DemoBarrierOracle` per region (only `blockType` stone
  is BARRIER; every other block, including non-stone barriers, is PASSABLE) for acceptance checks;
  `clearDemoOracle()` removes it. `clearBlockStateOracles()` clears everything.
- Oracles run on the thread driving the scan/tick (`start`, `tick`, `flushNow`, `resyncNow`): fast,
  non-blocking, no re-entrant registration/unregistration/rescan. Oracle control is **in-process
  only** — never exposed over the TCP bridge.
- For diagnostics/tests `PlatformService.classify(world, localX, localY, localZ)` runs the registry
  chain manually.

### Archives and persistence

Under `PlatformServiceConfig.dataDirectory()`:

```
regions/<id>/latest.tsv              group archive v2 (latest save)
regions/<id>/groups-rev<rev>.tsv     versioned copy of the same text
regions/<id>/starmap/domain.sbm      binary StarMap archive (.sbm v2)
perf/placements-<target>.csv         perf report (on `perf csv` / shutdown)
lang/<code>.yml                      editable language overrides (materialised from bundled presets)
```

- **Group archive v2** (`#STARBEAM-GROUP-ARCHIVE v2`): `saveArchive()` exports A/B/groups/pages/edges
  with world, origin, extents, revision, epoch, policy, island and block-type names from
  `PlatformWorld.blockType`. `checkArchive()` validates world/size/epoch/policy then
  `GroupArchive.verifyAgainst`. `loadArchive()` rejects v1/non-v2 text and baseline mismatches
  fail-closed (`GroupArchive.loadInto` + runtime resync), and is disabled while takeover is active.
- **`.sbm` v2**: `saveSbm()` writes via `SbmV2Writer` with policy/mapping SHA-256 fingerprints
  (`platform-blocktype-v1` mapping label), origin, 16-byte world key, epoch/generation, revision,
  writer session/build hash. `verifySbm()` decodes with full verification and compares generation,
  origin, revision and map content. `loadSbm()` rejects mismatched world/content/policy/origin/size,
  installs the decoded engine through `runtime.resync` under `max(epoch+1, generation+1)`, then
  restamps the archive (`saveSbm`) so an immediate `verifySbm()` matches. Disabled while takeover is
  active.
- Service-level `saveArchive(regionId|null)` / `checkArchive` / `loadArchive` / `saveSbm` /
  `verifySbm` / `loadSbm` / `sbmInfo` apply to every loaded region when `regionId == null` and return
  one line per region prefixed `[<id>] `; messages for missing/unloaded regions are returned, not
  thrown. `archiveFile(id)` / `sbmFile(id)` expose the paths.
- Group archive load deliberately follows Paper: the archive's A/B baseline must match the current
  applied map (restore/import path), otherwise it is rejected with an actionable message.

### Performance tracker

`service.perf()` → `PlatformPerfTracker` (diagnostics only; never affects seal semantics). Configure
with `trackPlayer` (empty = off), `trackLogEvery`, `trackSlowSyncMs`, `trackSlowEngineMs`. Adapters
that know the acting player call `service.trackPlace(player, world, wx,wy,wz, placedPassable,
replacedPassable)`, `trackBreak(...)`, or `trackEdit(op, player, world, wx,wy,wz, oldPassable,
newPassable)` when forwarding an edit. The service measures the bridge flush (sync cost split over
claimed records) and, once the world is quiescent, splits the applied `BatchResult.nanos` over the
records that produced toggles (same-class edits cost 0 engine time); records older than 10 s without
callbacks are finalized as `lost-callback`. Ring = 2048 samples. `reportLines()` prints totals,
sync/engine p50/p95/p99/max, slow counts, and the slowest recent edits; `writeReportCsv()` writes
`<dataDir>/perf/placements-<target>.csv`; `reset()`, `enabled()`, `setEnabled`, `setTarget`,
`target()`.

### Glass-house audit and visualization

`GlassHouseAudit.audit(PlatformRegion, cx,cy,cz, radius)` (also `service.auditGlass(world,...)`,
`region.auditGlass(...)`, command `glass`) implements the Paper business logic on top of
`PlatformWorld`: it rasterises the region window, detects glass via `PlatformWorld.isGlass` (default:
`glass`/`*_glass`/namespaced names), flood-fills from the expanded glass bounding-box boundary through
passable cells (`!world.isPassable`), and compares the physically enclosed cells with the engine's A
groups. `Result` carries the same counters/lists/lines as Paper (`foundGlass`, `fullyEnclosed`,
`glassBlocks`, `glassMin/Max`, `enclosedPassable/Air/Other/A`, `enclosedGhostAir/Other`, `bbox*`,
`aInBbox`, `aNotEnclosed`, `ghostAir`, `nonAAirInBbox`, `aNotEnclosedSamples`, `groupSummary`,
`lines`; coordinates are world coordinates). The flood fill uses the world default classification
(`PlatformWorld.isPassable`), not takeover overrides.

`service.visualization(world,cx,cy,cz,radius,ghosts)` / `region.visualization(...)` →
`VisualizationData`: world-coordinate A cells within radius across the world's loaded regions
(capped 20,000), optional enclosed-ghost-air points from the glass audit, radius clamped 4..32,
seconds 2..120, `endAtMillis`, summary/sample `lines`. Rendering is entirely a platform hook:
`service.setVisualizationSink(VisualizationSink)` with `show(PlatformCommandSource,
VisualizationData)` and `stop(...)`; adapters emit particles or any overlay on their own scheduler
until `endAtMillis`. Without a sink, `viz` still prints the data summary/samples. Commands:
`viz [radius] [seconds] [ghost]`, `viz stop`.

### Commands (`/starbeam ...`)

`service.commands()` → `PlatformCommandService`: `execute(PlatformCommandSource source, String[]
args)` (returns true when handled, never throws for user errors), `complete(String[] args)`,
`subcommands()`, `PERMISSION = "starbeam.admin"`. Replies are localised and prefixed `[Starbeam] `.
Adapters only register the root command/aliases and forward. Non-admin senders get a localised
permission message. Commands are **synchronous** on the calling thread (no hidden scheduler):
`audit`, `auditdeep`, `bench`, `selftest` run to completion before returning; adapters may run them on
an async executor. `audit` sends `cmd.audit.started`, then one `[<region>] audit: <Verification>
<statusLine>` line per loaded region (and logs it); `auditdeep` sends `[<region>] auditDeep: verify=<v>
partitionVsBfsOracle=MATCH|DIFF`. `status` shows the active region + last batch/last build; `regions`
lists all bindings; `groups` aggregates loaded quiescent regions.

| Area | Subcommands |
|---|---|
| info | `help`, `status`, `groups [limit] [region]`, `at <x> <y> <z>`, `api [x y z]`, `regions`, `region list|info <id>|load <id>|unload <id>|reload <id>|loadall|unloadall|create <id> <ox> <oy> <oz> <sx> <sy> <sz> [owner]|remove <id>` |
| edits/tests | `set <x> <y> <z> <block>`, `break <x> <y> <z>`, `build <room5|room9|two|s1|clear> [x y z]`, `selftest`, `reload` |
| audit/archives | `audit`, `auditdeep`, `save [region]`, `archivecheck [region]`, `archiveload [region]`, `sbm-save [region]`, `sbm-verify [region]`, `sbm-load [region]`, `sbm-info [region]` |
| takeover | `oracle [status|stats|demo on|demo off|clear|off]` |
| diagnostics | `notify <x> <y> <z>`, `perf [report|status|csv|reset|on|off|track <player>]`, `runtime [pause|resume]`, `bench [side] [cycles]`, `glass [radius]` / `glass <x> <y> <z> [radius]`, `viz [radius] [seconds] [ghost]` / `viz stop` |

Coordinates are world coordinates in the command source's world; when that world has no binding at
the position, any world whose bindings cover it is used (console convenience), else an out-of-domain
message is returned. `build`/`selftest` default to the test centre of the source world's test region
(`RegionSpec.testCenter`, default region centre); explicit `x y z` are accepted for `build`. `set`
accepts the adapter's block names plus `BlockKinds` (`AIR`, `STONE`, `GLASS`). `set`/`break`/`build`/
`selftest` require the region's world to implement `PlatformWorldEditor` with `isWritable() == true`;
otherwise a localised `cmd.edit.unsupported` message is returned. `create` uses the source's world
(or `defaultWorld`) and only adds a binding. `island` (BentoBox) intentionally does not exist; island
bindings are adapter config (`RegionSpec.owner/islandId` + dynamic `addRegion`/`removeRegion`).

### Localisation

`PlatformMessages.init(requested, dataDir, logger)` is called automatically by the `PlatformService`
constructor (safe to call again). Selection: `STARBEAM_LANG` env → `-Dstarbeam.lang` JVM property →
configured `language` (default `zh-CN`). Bundled presets live on the classpath at `/lang/<code>.yml`
and are also embedded as Base64 in `PlatformBundledLang` (generated from the YAML files); when a
loader classloader does not expose `/lang/*.yml` (Forge/NeoForge mod jars) the embedded copy is used
and the presets are still written to `<dataDir>/lang/` for editing. `<dataDir>/lang/<code>.yml`
overrides individual keys; missing keys fall back to English then to the key name; placeholders are
`{0}`, `{1}`, ...; list values (`help.lines`) are split into lines. `PlatformMessages.tr(key,args)`,
`lines(key)`, `currentLanguage()`, `normalize(raw)`, `resolveLanguage(configLang)` are static.
Platform-only keys were added to `en.yml` (they fall back to English in other languages until
translated). The module `lang/` files are generated from Paper's current language files plus the
platform additions; keep `PlatformBundledLang` in sync when editing them.

### World SPI

`PlatformWorld` (adapter implements): `name()`, `sizeX/Y/Z()` (1..1024), `isPassable(localX, localY,
localZ)` (pure default classification read from the live block), default `contains`, `blockType(x,y,z)`
(block id/name for archive B entries, glass detection, demo oracle; default `"?"`), default `isGlass`
(derived from `blockType`: `glass` / `*_glass`; override if needed). Padded map cells outside the
declared extents are BARRIER; use multiples of 16 to avoid padding.

`PlatformWorldEditor` (optional, adapter world implements): `isWritable()`, `setBlock(localX, localY,
localZ, blockType)`; shared edits pass `BlockKinds.AIR="AIR"`, `.STONE="STONE"`, `.GLASS="GLASS"` or
an admin-supplied name. Return false for unknown/blocked writes. Called on the server thread only.
`set`/`break`/`build`/`selftest` use it; classification of the edited positions always goes through
the host's normal notify/tick/flush diff (so takeover oracles stay authoritative).

`PlatformWorldFactory` (adapter SPI): `PlatformWorld create(RegionSpec spec)` — maps world
identifier + world-coordinate box to a world view, or null when the world/box is unavailable;
`default void release(PlatformWorld world)` after a factory-owned region unloads/closes.

## API quick reference

### `dev.starbeam.platform.PlatformService` (implements `AutoCloseable`)

```java
// construction / bindings
PlatformService(PlatformServiceConfig config[, PlatformWorldFactory factory])
setWorldFactory(PlatformWorldFactory) / worldFactory()
PlatformRegion addRegion(RegionSpec spec[, PlatformWorld prebuiltWorld])   // rejects duplicates/overlaps
boolean init()                                                             // loads preload/preloadOwners regions
String loadRegion(id) / unloadRegion(id) / reloadRegion(id) / unloadAllRegions()
String createRegion(world, id, ox,oy,oz, sx,sy,sz, owner) / removeRegion(id)
List<PlatformRegion> regions() / region(id) / primaryRegion() / regionsInWorld(world) / regionsOwnedBy(owner)
PlatformRegion regionAt(world, wx,wy,wz) / boolean covers(...) / regionForSource(source) / testRegion(world)
String mode() / loadedCount() / regionLines() / regionSummaryLine() / statusLine()

// server tick + event bridge (world coordinates)
void tick() / boolean flushNow([timeoutMs]) / boolean awaitQuiescent(timeoutMs) / wakeSyncBridge()
boolean notifyBlockChanged(world, wx,wy,wz)                                // thread-safe; covered only
int notifyBlocksChanged(world, Collection<int[]> worldPositions)          // alias queueWorldSync
PlatformEventBridge bridges() / String bridgeStatsLine() / syncBacklog() / syncBacklogLine() / rebuildBaseline()

// queries / freshness
PlatformQueryResult query(world, wx,wy,wz) / awaitCurrent(world, wx,wy,wz, timeoutMs)
PlatformVerdict verdict(...) / boolean isSealed(...) / Optional<PlatformGroupInfo> groupAt(...)
List<PlatformGroupInfo> groups() / groups(regionId) / groupsForWorld(world) / List<String> groupLines(limit)
List<String> describePoint(world, wx,wy,wz) / StarbeamPlatformAPI api(worldName)

// takeover oracles (manager-level)
registerBlockStateOracle(oracle[, priority]) / boolean unregisterBlockStateOracle(oracle)
clearBlockStateOracles() / registerDemoOracle() / clearDemoOracle() / isDemoOracleActive()
List<BlockStateOracle> blockStateOracles() / List<OracleEntry> oracleEntries() / isTakeoverMode()
String oracleStatsLine() / boolean classify(world, localX,localY,localZ)

// archives / audit / visualisation / edits / perf
archiveFile(id) / sbmFile(id)
String saveArchive([regionId]) / checkArchive([regionId]) / loadArchive([regionId])
String saveSbm([regionId]) / verifySbm([regionId]) / loadSbm([regionId]) / sbmInfo([regionId])
SealEngine.Verification audit([regionId]) / auditAll(); boolean auditDeep([regionId]) / auditDeepAll()
GlassHouseAudit.Result auditGlass(world,cx,cy,cz,radius)
VisualizationData visualization(world,cx,cy,cz,radius,ghosts) / setVisualizationSink(sink)
SealEngine.BatchResult setSingleBlock(world,wx,wy,wz,blockType) / breakBlock(...) / clearArea(...)
SealEngine.BatchResult buildRoom5/9/TwoRooms/S1(world,cx,cy,cz) / build(scenario,world,cx,cy,cz)
lastResult() / lastBuild() / setLastBuild(...) / lastBatchAtMillis()
PlatformPerfTracker perf() / trackPlace(...) / trackBreak(...) / trackEdit(...)
PlatformCommandService commands() / PlatformServiceConfig config() / void close() / boolean isClosed()
```

### `dev.starbeam.platform.PlatformRegion` (implements `StarbeamPlatformAPI`, **region-local** coords)

`spec()`, `world()`, `host()` (null when unloaded), `api()` (returns this), `isLoaded()`,
`isQuiescent()/quiescent()`, `ready()`, `terminalFailure()`, `status()`, `stats()`, `statusLine()`,
`regionLine()`, `groupLines(limit)`, `describePoint(wx,wy,wz)`, `revision()`, `epoch()`,
`pendingCount()`, `containsWorld`, `localOf`, `worldOf`, `queryWorld(wx,wy,wz)`,
`notifyWorldBlockChanged(wx,wy,wz)`, `desiredBarrierAt(lx,ly,lz)`, `audit()`, `auditDeep()`,
`auditGlass(cx,cy,cz,radius)`, `visualization(cx,cy,cz,radius,seconds,ghosts)`, `awaitQuiescent(ms)`,
`archiveFile()`, `sbmFile()`, `saveSbm/verifySbm/loadSbm/sbmInfo`, `saveArchive/checkArchive/loadArchive`,
`applyWorldEdits(List<PlatformEdit>)`, `setSingleBlock(wx,wy,wz,blockType)`, `clearArea`, `buildRoom5`,
`buildRoom9`, `buildTwoRooms`, `buildS1`, `editor()`, `isWritable()`, `engine()`, `appliedMap()`,
`lastResult()`, `lastBuild()`, `setLastBuild(...)`.

`StarbeamPlatformAPI` methods: `query(x,y,z)`, `awaitCurrent(x,y,z,timeoutMs)`, `groups()`,
`notifyBlockChanged(x,y,z)`, `notifyBlocksChanged(Collection<int[]> positions)`,
`registerBlockStateOracle(oracle[,priority])`, `unregisterBlockStateOracle(oracle)`,
`blockStateOracles()`, `isTakeoverMode()`, `requestResync()`, `revision()`, `epoch()`, `status()`,
`stats()`, `isQuiescent()`, `regionId()`, `worldName()`, `sizeX/Y/Z()`, `pendingCount()`.
`service.api(world)` returns a view whose coordinates are **world coordinates in that world**
(routed across its regions; bridge-pending-aware, aggregated `groups`, world `status()` =
NO_REGION/UNLOADED/RUNNING/PENDING/RESYNCING/FAILED). `PlatformRegion.api()` and
`PlatformHost.api()` are region-local views.

### `PlatformServiceConfig` (builder; defaults shown)

`language("zh-CN")`, `dataDirectory(Path.of("starbeam-data"))`, `defaultWorld("overworld")`,
`queueCapacity(1024)`, `coalesceWindowMs(250)`, `archiveEnabled(true)`, `sbmDeflate(true)`,
`autoAudit(true)`, `logBatches(false)`, `preload(false)`, `preloadOwners(List<String>)`,
`trackPlayer("")`, `trackLogEvery(25)`, `trackSlowSyncMs(5.0)`, `trackSlowEngineMs(25.0)`,
`logger(Consumer<String>)` (default no-op). `PlatformServiceConfig.defaults()`.

### `RegionSpec` (builder; world coords)

`RegionSpec.builder(id).world(world).origin(x,y,z).size(sx,sy,sz).owner(owner).island(islandId)
.testCenter(x,y,z).build()`; accessors `id() world() originX/Y/Z() sizeX/Y/Z() owner() islandId()
testX/Y/Z() centerX/Y/Z() containsWorld(wx,wy,wz) overlaps(other) boundsString()`; `pageRound`,
`sanitizeId`; ids are sanitised to `[a-z0-9_.-]` and also name archive paths.

### `PlatformCommandSource` / `PlatformCommandService`

`PlatformCommandSource`: `name()`, `hasPermission(permission)`, `sendMessage(line)`, `worldName()`
(default null → default world), `x()/y()/z()` (default 0), `isPlayer()` (default false);
`PlatformCommandSource.of(name, admin, world, x,y,z, Consumer<String> out)` for tests/console/simple
adapters. `PERMISSION = "starbeam.admin"`.

### `PlatformQueryResult` semantics

- Fresh `SEALED`: `verdict == SEALED`, `a == true`, `groupId >= 0`, `groupSize > 0`, `reason == null`.
- Fresh `OPEN` A cell: `verdict == OPEN`, `a == true`, `reason == null`, group id/size of the open group.
- Fresh `OPEN` barrier: `reason == TARGET_NOT_PASSABLE`, `barrier == true`, `a == false`, `groupId -1`,
  `groupSize 0`; `groupsTouching` lists 6-adjacent A groups (may be non-empty).
- Fresh `OPEN` passable non-A: `reason == NOT_STAR_CLOSED`, `a == false`, `barrier == false`,
  `groupId -1`, `groupSize 0`, `groupsTouching` lists ids of groups whose A is 6-adjacent.
- `PENDING` reasons: `PENDING_BLOCK_CHANGES` (bridge/host pending or in-flight batch),
  `RESCAN_PENDING` (oracle change / requestResync / auto-recovery), `RESYNC_REQUIRED` (fenced runtime
  with auto-recovery disabled), `BASELINE_NOT_READY`, `STALE_REVISION`, `TIMEOUT`, `INTERRUPTED`.
- `UNAVAILABLE` reasons: `OUT_OF_DOMAIN`, `REGION_NOT_LOADED`, `NOT_STARTED`, `ENGINE_FAILED`,
  `ENGINE_CLOSED`, `EPOCH_MISMATCH`, `POLICY_MISMATCH`, `INCONSISTENT_SNAPSHOT`.
- `revision`/`epoch`: published state for fresh answers, applied state for PENDING/UNAVAILABLE (-1/0
  before start); `observedRevision` = applied revision; `requiredRevision` = accepted revision while a
  batch is unapplied, applied revision if only host finalization is due, else at least observed+1
  while notified positions/rescan wait. `columnHitMask` bits: +X=1, -X=2, +Y=4, -Y=8, +Z=16, -Z=32;
  `allSixHit` is reported for every cell (barrier cells report the map's six-axis hits).

### Compatibility layer

The original single-region host is unchanged and still tested: `PlatformHost` (local coordinates)
with `PlatformConfig`, `PlatformWorld`, `StarbeamPlatformAPI`, `BridgeServer`; `PlatformHost.api()`
returns a local-coordinate `StarbeamPlatformAPI`. `PlatformService` embeds one `PlatformHost` per
loaded region. New code should use `PlatformService`; existing single-region users/tests keep working.
`PlatformHost.installEngineFromArchive(...)` is the internal archive-recovery hook used by the
service (never a general write path).

## Adapter integration checklist (Sponge / Fabric / Forge / NeoForge)

1. **World SPI.** Implement `PlatformWorld` per region view (`name`, extents, `isPassable` reading the
   live block on the server thread, plus `blockType` and optionally `isGlass`). Implement
   `PlatformWorldEditor` on the same object if `set`/`break`/`build`/`selftest` should work
   (`isWritable() == true`, `setBlock(localX,localY,localZ,kind)` mapping `AIR`/`STONE`/`GLASS` and
   admin names/namespaced ids to your block states; glass must be a barrier under `isPassable` for the
   glass-house examples). Chunks must be loaded for every read.
2. **Factory.** Implement `PlatformWorldFactory` mapping `RegionSpec` → world view (by world
   identifier + box); create/destroy views on load/unload; return null when the world is unavailable.
   Alternatively `addRegion(spec, prebuiltWorld)` for fixed regions.
3. **Config → specs.** Parse the loader's config into `PlatformServiceConfig` (dataDirectory =
   e.g. `<configDir>/starbeam`, language, defaultWorld, queueCapacity, coalesceWindowMs,
   archiveEnabled, sbmDeflate, autoAudit, logBatches, preload, preloadOwners, track*, logger) and one
   `RegionSpec` per configured region (id, world identifier, origin, size, owner, island, testCenter).
   `region size` is rounded to 16; world views must match the rounded size.
4. **Lifecycle.** `new PlatformService(cfg)` → `setWorldFactory(...)` → `addRegion(spec...)` → `init()`
   (loads preload/preloadOwners) on server/world start; `service.close()` on server stop (saves
   archives for loaded regions when enabled, closes every worker, idempotent). `init()` may be
   called before adding regions if you prefer to add/load manually.
5. **Tick.** Call `service.tick()` once per server tick on the server thread, after that tick's world
   edits. Optionally also call `service.flushNow(...)` from commands/async/tests, never from the tick
   thread with pending work.
6. **Events.** After the world holds the new block state, call
   `service.notifyBlockChanged(worldName, wx, wy, wz)` or batch `service.notifyBlocksChanged(worldName,
   positions)` for place/break/explosion/piston/fluid/entity/multi-block/schematic/API edits. Extra or
   duplicate notifications are cheap and idempotent; never notify before the world has the new state.
   `notify*` is thread-safe and never reads the world. **Poll fallback** (blocks changed without an
   event) is the adapter's job: periodically diff a passable/block snapshot of loaded regions and
   notify changed positions (the shared layer cannot know what changed in the world). Tools that
   bypass events can call `service.requestResync()` / `region.requestResync()` instead.
7. **Takeover oracles.** `service.registerBlockStateOracle(oracle[, priority])` /
   `unregisterBlockStateOracle` / `clearBlockStateOracles` in-process (e.g. from your mod's service
   API or command). Do not register from inside an oracle callback. Oracle coordinates are
   region-local: if your oracle is region-specific, either register it per manager (applies to all
   regions, same local coords) or capture region mapping in the oracle; `passableByDefault` is the
   world default for the coordinate. Oracle registration is never exposed over the TCP bridge.
8. **Commands.** Register `/starbeam` (aliases optional) in your loader; wrap the sender in a
   `PlatformCommandSource` (`worldName` = the player's world identifier or null; `x/y/z` = player
   position; `hasPermission("starbeam.admin")`; `sendMessage` sends one prefixed line); forward
   `service.commands().execute(src, args)` and tab completion `service.commands().complete(args)`.
   Adapters may run `audit`/`auditdeep`/`bench`/`selftest` on an async executor by calling the same
   `execute` there (results are delivered to the sender when done). `build [scenario] [x y z]` lets
   admins build at explicit coordinates.
9. **i18n.** `PlatformMessages.init(cfg.language(), dataDir, logger)` is called by the
   `PlatformService` constructor; call it explicitly if you need translations before the service is
   created (language files are materialised under `<dataDir>/lang/`; bundled presets are embedded so
   loader classloaders that hide `/lang/*.yml` still work). The bundled language files are generated
   from Paper's current bundles + platform-only keys.
10. **Rendering.** Optional `service.setVisualizationSink(...)`: emit particles/overlays for
    `VisualizationData.aCells()` (white points) and `.ghosts()` (red points) from `show`, refresh on
    your scheduler until `endAtMillis()`, clear on `stop`; `viz` without a sink still prints the data.
11. **API for mods.** Publish `service.api(worldName)` (world coordinates, multi-region routing,
    implements `StarbeamPlatformAPI`) and/or `service.region(id).api()` (region-local). `BridgeServer`
    can serve `service.api(worldName)` for bridge mods that cannot compile against the API.
12. **Data directory.** One shared `dataDirectory` (e.g. `config/starbeam`); region archives/SBM live
    under `regions/<id>/`, perf CSV under `perf/`, lang overrides under `lang/`. Do not place them in
    the Paper plugin folder.

### Adapter sketch (loader-neutral pseudo-code)

```java
// --- server/world start (server thread) ---
PlatformWorldFactory factory = spec -> new MyWorldAdapter(levelFor(spec.world()), spec); // or null
PlatformServiceConfig cfg = PlatformServiceConfig.builder()
        .language("zh-CN")
        .dataDirectory(configDir.resolve("starbeam"))
        .defaultWorld("minecraft:overworld")
        .queueCapacity(1024).coalesceWindowMs(250)
        .archiveEnabled(true).sbmDeflate(true).autoAudit(true).logBatches(false)
        .preload(false)
        .trackPlayer("").trackLogEvery(25).trackSlowSyncMs(5.0).trackSlowEngineMs(25.0)
        .logger(LOG::info)
        .build();
PlatformService service = new PlatformService(cfg);
service.setWorldFactory(factory);
for (RegionSpec spec : MyConfig.parseRegions(configDir)) service.addRegion(spec);
service.init();                                  // loads preload regions; synchronous scan on this thread

// optional takeover oracle (in-process only)
service.registerBlockStateOracle((x, y, z, passableByDefault) -> myModClassification(x, y, z),
        /*priority*/ 10);

// --- every server tick (server thread, after world edits for this tick) ---
service.tick();

// --- after a block change (world already updated) ---
service.notifyBlockChanged("minecraft:overworld", wx, wy, wz);
service.notifyBlocksChanged("minecraft:overworld", List.of(new int[]{wx, wy, wz}, ...));
// perf (if tracking a player): service.trackPlace(player, world, wx, wy, wz, placedPassable, replacedPassable);

// --- gameplay check (any thread; world coords; multi-region routed) ---
StarbeamPlatformAPI api = service.api("minecraft:overworld");  // publish this
PlatformQueryResult r = api.query(wx, wy, wz);
if (r.isSealed()) { /* fresh, confirmed sealed */ }
else if (r.verdict() == PlatformVerdict.PENDING) { /* defer/deny: not safe yet */ }
else if (r.verdict() == PlatformVerdict.UNAVAILABLE) { /* out of domain/not loaded/failed */ }

// --- optional loopback bridge for bridge mods ---
BridgeServer bridge = new BridgeServer(service.api("minecraft:overworld"), 0);
bridge.start();                                  // 127.0.0.1:<port()>
// bridge.close() on stop

// --- commands: wrap your sender and forward ---
service.commands().execute(new MyCommandSource(sender), args);
service.commands().complete(args);

// --- optional particles ---
service.setVisualizationSink(new MyParticleSink(server, scheduler));

// --- shutdown ---
bridge.close(); service.close();                 // idempotent; archives saved for loaded regions
```

`MyWorldAdapter` implements `PlatformWorld` (+ `PlatformWorldEditor`): `name()` returns the world
identifier used everywhere; `isPassable(lx,ly,lz)` reads the live block at `origin + local` on the
server thread; `blockType` returns block ids such as `minecraft:stone`/`minecraft:air`;
`setBlock` maps `AIR`/`STONE`/`GLASS` and admin names to block states. The adapter is also
responsible for mapping between host world coordinates and region-local coordinates only inside the
world view; the service does the rest.

## Loopback bridge (optional, unchanged)

For bridge mods that cannot compile against `starbeam-platform`. `PlatformBridge.execute(line)`
maps one text command to one JSON line; `BridgeServer(api, port)` adds a loopback-only TCP listener
(127.0.0.1, ephemeral port with 0) with one daemon thread per connection. Commands (case-insensitive):
`ping`, `help`, `status`, `stats`, `groups`, `query x y z`, `notify x y z`. Responses are one JSON
object per line; errors `{"ok":false,"error":"...","message":"..."}`. Max line 4096 chars; idle
connections time out after 120 s. It can serve `service.api(worldName)` (world coordinates, routed)
or a region-local host/region API. `notify` only records a bridge position; it becomes visible after
the adapter's next `service.tick()`. **The bridge cannot register/unregister oracles, rescan, write
blocks, or close anything.** Loopback only, no authentication/encryption: treat it as a local admin
socket; do not forward the port.

## Build and test

From the repository root (`starbeam/`):

```bash
mvn -o -q -pl starbeam-platform -am test      # platform tests + upstream core/engine tests
mvn -o -q -pl starbeam-platform -am package   # jar: starbeam-platform/target/starbeam-platform-1.1.jar
```

The artifact contains only `dev.starbeam.platform.*` classes and `lang/*.yml`; it is **not shaded**.
An adapter embedding it should shade `starbeam-platform` + `starbeam-engine` + `starbeam-core` +
`starbeam-bridge` into its distribution jar (JUnit is test-scope only).

Test suite (`starbeam-platform/src/test/java/dev/starbeam/platform/`), **33 tests**:

- `PlatformHostTest` (11) — single-region compatibility host: sealed box, padded extents, break/re-seal,
  split/merge, duplicate/invalid notifications, paused worker PENDING, ABA place-then-break, queue-full
  fence auto-recovery, resync with pending, `awaitCurrent`, lifecycle/validation.
- `OracleTakeoverTest` (5) — host-level oracle registration rescan, oracle before start, priority,
  deferral, exceptions, `passableByDefault`, all-defer fallback.
- `RandomizedDifferentialTest` (2) — random coalesced edits vs an independent brute-force reference
  (A set, components, open/SEALED boundary, touching groups, masks) plus `SealEngine.verify()` and
  `oraclePartition() == currentPartition()`.
- `PlatformBridgeTest` (2) — in-process protocol mapping/escaping and a real loopback TCP session.
- `PlatformServiceTest` (4) — multi-region bindings/routing, lazy load/unload/reload/create/remove/
  unloadall, world-coordinate API view, bridge-pending PENDING gating (no stale SEALED, empty groups),
  manager-level oracle rescan on every loaded region, oracle-before-init, oracle-before-load, demo
  oracle on/off.
- `PlatformArchiveTest` (3) — `.sbm` v2 save/verify/load round trip + restamp, group archive v2
  save/check/load round trip, v1/non-v2 rejection, baseline-mismatch rejection, takeover-mode load
  guards, missing region/archive messages.
- `PlatformCommandTest` (3) — help/status/regions/groups/at/api/permissions/tab-completion;
  build room5/room9/two/s1/clear + repeatable selftest + set/break + audit/auditdeep + reload +
  notify + runtime + bench; region lifecycle commands + oracle demo commands + perf track/report/csv/
  reset commands.
- `PlatformGlassVisualizationTest` (1) — 9x9x9 glass shell: glass-house audit (closed + punched hole),
  A/ghost visualization data, `viz` with/without a `VisualizationSink`, `glass` command outputs.
- `PlatformMessagesTest` (2) — bundled presets resolve every key (en/zh-CN/zh-TW), embedded Base64
  fallback matches classpath presets, `<dataDir>/lang` overrides, language normalisation, list values.

## Limitations / non-goals

- **Best-effort distribution on non-Paper platforms, but feature-complete design.** All seal semantics
  come from `starbeam-engine` + `StarbeamRuntime`; this module adds the full host/service glue. It is
  not a second engine and does not replace Paper's plugin; Paper is unchanged.
- **No persistence of region bindings or of the live map beyond explicit archives.** Bindings are
  parsed from adapter config each start; loaded state is rebuilt by scanning the world; group archive
  v2 and `.sbm` v2 are explicit save/load operations (plus optional save-on-unload/close). `.sbm`
  warm-load on region load is not automatic (call `sbm-load` or your own load path); archives are not
  loaded implicitly.
- **Synchronous baseline scans.** `start`/`loadRegion`/rescan/reload scan the whole region on the
  calling (server) thread. `tick()` may rescan synchronously when a rescan is due (oracle change,
  rescan request, queue-full fence recovery, reload). Size regions accordingly; there is no
  incremental/background baseline build.
- **One server thread drives all regions.** `tick()`, commands, load/unload, edits, archives and
  audits are meant for the server thread; `query`/`notify`/oracle registration are thread-safe. No
  Folia-style region threading; a slow region rescan stalls that tick.
- **Event bridge is per world, not per region, for pending freshness gating.** Any pending bridge
  position makes all queries in that world PENDING (conservative; never stale SEALED). Poll fallback
  for world changes without events is adapter-owned (the shared layer has no world snapshot).
- **Takeover oracles are manager-level.** Registering one oracle set applies the same local-coordinate
  classifier to every region; region-specific policies need to be encoded in the oracle (capture the
  world/region mapping) or use separate `PlatformService` instances per policy group.
- **Paper-specific extras not ported:** BentoBox island discovery/events and the `island` command
  (adapters configure island bindings via `RegionSpec.owner/islandId` and `addRegion`/`removeRegion`);
  Paper's material policy lists (`extra-passable`/`barrier-list`) live in the adapter's
  `PlatformWorld.isPassable`; `bench` runs synchronously in the shared layer and reports the engine
  micro-bench result (adapters can offload it); `audit`/`auditdeep` output is per loaded region.
- **Archive load is a restore/import path, not a world reset.** Group archive load requires the
  archive's A/B baseline to match the applied map (Paper semantics) and is disabled during takeover;
  `.sbm` load replaces the map from a verified archive and restamps it. Never edit loaded blocks
  without notifying or rescanning.
- **Bridge:** loopback only, unauthenticated, limited command set (notify/query/status/stats/groups/
  help); no oracle/archive/rescan/close over TCP. Optional, off by default.
- **MC version support belongs to the adapters.** This module is pure Java 17 and host/Minecraft
  version-neutral (used by the 1.20.1/1.20.4/1.20.6 and 26.x adapters; no 1.21.x target is added
  here). Loader classloaders that hide `/lang/*.yml` are covered by the embedded language fallback.
- **i18n completeness:** platform-only keys (permission, read-only edit message, create-failed, viz
  data-only) are currently English-only and fall back to English in zh-CN/zh-TW until translated.
