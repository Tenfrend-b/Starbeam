[简体中文](PLATFORMS.md) | **English**

# Starbeam platform and MC version matrix

Current version **1.1**. **Paper is the primary target platform and verification baseline**; Paper's full feature set is carried by the platform-independent `starbeam-platform` service layer and is provided equally to the Bukkit family and the Sponge, Fabric, Forge and NeoForge adapters: multi-region and routing, region load/unload, the full block-event bridge and deferred coalescing, the full takeover-mode `BlockStateOracle` chain, queries/groups/freshness, group archive v2 and `.sbm` v2, audit, per-edit performance tracking, the admin command set, i18n, glass-house audit and visualisation. Platform differences are confined to the host glue layer: world reads and writes, events, scheduling, command dispatch, particles and configuration directories. Paper-ecosystem-specific BentoBox/CoreProtect/`island` integrations do not apply to other platforms; the remaining core features are equivalent.

This table and the actual binaries are authoritative in `dist/platforms/` and `dist/SHA256SUMS.txt`; for per-platform features/limitations/live evidence see `platforms/<family>/README.md` and `SMOKE-RESULTS.md`.

## 1. Overall matrix

| Platform family | Loader / server | MC 1.20.1 | 1.20.4 | 1.20.6 | 26.1.2 | 26.2 | 26.3 |
|---|---|---|---|---|---|---|---|
| Bukkit family | Paper, Spigot, Bukkit, Purpur, Folia | ✅ live Paper + Folia | ✅ compile | ✅ compile | ✅ compile | ✅ compile | ✅ compile |
| Sponge | SpongeAPI / SpongeVanilla | ✅ compile + unit tests | ✅ compile + unit tests | ✅ live, full command set | ✅ compile + unit tests | ✅ compile + unit tests | ✅ compile + unit tests |
| Fabric | Fabric Loader + Fabric API | ✅ live runServer 30/30 | ✅ compile | ✅ compile | ✅ compile | ✅ compile | ✅ compile |
| Forge | Forge | ✅ live 51 PASS | ✅ compile | ✅ compile | ✅ compile | ✅ compile* | ✅ compile |
| NeoForge | NeoForge | ✅ live full | ✅ live quick | ✅ live quick | ✅ live quick | ✅ live quick | ✅ live full |

- **1.21.x is not included**.
- `26.1.x` is built as `26.1.2`; there are no separate packages for 26.1.0/26.1.1.
- Java requirements: 1.20.1 and 1.20.4 use Java 17; 1.20.6 uses Java 21; 26.x uses Java 25 (to run the server). The Spigot API artefacts for Bukkit-family 26.x are Java 17 bytecode and can be compiled on JDK 21.
- Live = actually starting the corresponding server and running command/event/query/audit/shutdown verification. Compile = compiling and packaging and passing static jar structure/version/resource checks; it does not equal full live verification. Paper 1.20.1 is the main baseline.
- `*` Forge 26.2: the local official installer stalled at the download stage twice; a mirror and same-version official classes along with the 26.2 universal were used to compile and package, marked compile-only; the other 5 Forge versions used their own installation toolchains.

## 2. Distribution files

- **Bukkit family**, one and the same jar per MC version covers Paper, Spigot, Bukkit/CraftBukkit, Purpur and Folia:
  - `dist/platforms/bukkit/Starbeam-1.1-bukkit-mc1.20.1.jar` (identical to `dist/Starbeam-1.1.jar`)
  - `...-mc1.20.4.jar`, `...-mc1.20.6.jar`, `...-mc26.1.2.jar`, `...-mc26.2.jar`, `...-mc26.3.jar`
- **Sponge**: `dist/platforms/sponge/Starbeam-1.1-sponge-mc<version>.jar`, 6 versions.
- **Fabric**: `dist/platforms/fabric/Starbeam-1.1-fabric-mc<version>.jar`, 6 versions.
- **Forge**: `dist/platforms/forge/Starbeam-1.1-forge-mc<version>.jar`, 6 versions.
- **NeoForge**: `dist/platforms/neoforge/Starbeam-1.1-neoforge-mc<version>.jar`, 6 versions.
- **No server host (standalone)**: `dist/Starbeam-1.1-standalone.jar`.

30 platform/version-specific jars in total, plus the Paper main jar and the standalone host; `dist/SHA256SUMS.txt` lists all checksums.

## 3. Per-platform verification and implementation highlights

### Bukkit family (Paper / Spigot / Bukkit / Purpur / Folia)

- `starbeam-paper` compiles only against the Spigot/Bukkit API, with 0 `io.papermc` class references; `plugin.yml` contains `folia-supported: true`, and each version's `api-version` matches exactly.
- The full Paper feature set is retained: multi-region, group archive v2, `.sbm`, visualisation, audit, per-edit tracking, optional BentoBox/CoreProtect integration and the full command set.
- **Folia live pass**: world reads and writes are routed by coordinate to the owning region thread; `RegionScheduler` loads the chunk and then scans/edits, the global thread aggregates and commits; event queue + global flush; commands/visualisation/audit/archive/shutdown pre-save are all adapted. On real Folia 1.20.1, baseline scan, selftest 8/8, room9, at, auditdeep, region-thread event sync, save, glass, notify and stop all pass.
- Live: Paper 1.20.1 and Folia 1.20.1. Spigot/Bukkit/Purpur and the remaining MC versions only receive compile/static verification; they were not launched per platform.
- Limitations: Folia supports a single region only, and the viz path has no real player-client test; BentoBox/CoreProtect were not verified on Folia.

### Sponge

- All 6 versions compile and 16 unit tests pass; 1.20.6 ran 57 commands through on real SpongeVanilla 11.0.0: multi-region, `build`/`set`/`break`, `selftest` 8/0, oracle demo (epoch 3→4→5; the same world state switches OPEN/SEALED as the takeover classification changes), archive v2, `.sbm`, `audit`/`auditdeep`, `glass`, perf CSV, viz sink, pause/resume, reload, stop with graceful exit.
- Fully integrated with `PlatformService`; `ChangeBlockEvent.Post` covers all transaction receipts; Sponge particle sink; Paper-compatible config.yml (`islands` supports explicit `multi` only; no BentoBox auto-discovery or `island` command, and CoreProtect does not apply).
- Live: 1.20.6 only; the other 5 versions receive compile/unit-test/structure checks. 26.x corresponds to SpongeAPI 19/20/21 SNAPSHOT (resolved versions recorded).

### Fabric

- All 6 versions build; 1.20.1 passes 30/30 smoke tests on a real Fabric dev server: startup scan, a Mixin listening to all server-side writes to `LevelChunk.setBlockState` (an RCON `setblock` is observed by a query within 3ms, with no player event needed), the full `/starbeam` command, multi-region, oracle demo, group archive, `.sbm` 367B, perf, glass, viz, audit, stop.
- Both the StarMap and barrier types can be set in `config/starbeam-fabric.properties`: `starbeam.fabric.regions` / `region.<id>.*` declare independent StarMaps; `starbeam.fabric.policy.mode` is either `passable-list` (default: air + `extra-passable` are passable, everything else is a barrier) or `barrier-list` (only blocks listed in `barrier-list` are barriers); both lists are comma-separated registry names and apply to all regions. The 8 policy/config unit tests pass; in the 1.20.1 live run with `barrier-list=glass,white_stained_glass,tinted_glass,glass_pane`, the interior of a glass shell was SEALED and the interior of a stone shell was OPEN, and `oracle demo on/off` can override and restore them.
- 1.20.x is remapped to intermediary; 26.x uses official Mojang mappings and the Loom non-remap plugin (MC 26.x is already deobfuscated). The full shared service layer is embedded.
- Live: 1.20.1; the other 5 versions get compile + static jar checks. No real player client or visual particle verification; player event coverage relies on the Mixin + event + watcher combination.

### Forge

- All 6 versions build; 1.20.1 passes 51 PASS / 0 FAIL on real Forge 47.4.0: event paths (fill/break top/restore/place stone/repair), commands, group archive, `.sbm` load/verify, oracle demo on/off (epoch change), selftest 8/0, perf, glass, viz, audit/auditdeep, stop.
- 1.20.1/1.20.4 use SRG names; 1.20.6/26.x use Mojang names (26.x has a separate source set: EventBus 7, Identifier, PermissionSet, etc.); `BreakEvent`/`EntityPlaceEvent`/`NeighborNotifyEvent`/`FluidPlaceBlockEvent`/`Explosion.Detonate`/`Piston.Post`, with a polling fallback. The full shared service layer is embedded.
- Live: 1.20.1; 1.20.4, 1.20.6, 26.1.2 and 26.3 compile; 26.2 is compile-only (see matrix `*`).

### NeoForge

- **All 6/6 launch, load, run the full command set and shut down gracefully on a real NeoForge dedicated server**: 1.20.1 (legacy Forge-47 fork/SRG), 1.20.4, 1.20.6, 26.1.2, 26.2, 26.3.
- Full shared layer: multi-region, full Brigadier `/starbeam` commands, Break/Place/NeighborNotify/Explosion events + polling fallback (`events=false` + `/fill` poll detection verified), oracle demo (same world, different classifications OPEN/SEALED and epoch switching), group archive v2, `.sbm` load/verify, broken-wall `archiveload` fail-closed, failed-baseline rejection, glass-house audit, viz particles (1.20.1 falls back to data when no mapping exists), perf CSV, i18n, selftest, audit/auditdeep.
- Limitations: overworld only; real player events and visual particle checks were not tested (headless); `viz` emits particles once per command; poll is off by default.

## 4. Shared engine and platform boundaries

- **One and the same engine**: `starbeam-engine`'s StarMap, A/B/SEALED semantics, pages/block graph/fast negation/two-level ownership, group archive v2 and `.sbm` v2 are shared across all platforms.
- **One and the same service layer**: `starbeam-platform` provides multi-region, the event bridge, takeover oracle, commands, archive, audit, perf, i18n, glass-house audit and visualisation data; every adapter is fully integrated, and there are no longer bridge-level distributions with a single region, no commands or no archive.
- **Unified takeover-mode semantics**: world events → the StarMap receives and maintains the candidate structure → the StarMap asks through the `BlockStateOracle` API whether that position should be recorded as `PASSABLE` or `BARRIER`; registration/deregistration triggers a rescan of all loaded regions and an epoch change; queries return `PENDING` until the rescan completes, never a stale `SEALED`. API entry points: Bukkit `StarbeamAPI`, Sponge `StarbeamSponge.api()/service()`, Fabric `StarbeamFabric.api()/service()`, Forge `StarbeamForge.api()/service()`, NeoForge `StarbeamNeoForge.api()/service()`.
- **Paper-only integrations**: BentoBox/BSkyBlock automatic per-island binding, the CoreProtect CE event source, `/starbeam island` and full Folia support; where other platforms have no corresponding plugin ecosystem these are not artificially imitated, but the core features, commands, takeover and archive interfaces are equivalent.
- **Verification scope**: Paper 1.20.1, Folia 1.20.1, Sponge 1.20.6, Fabric 1.20.1, Forge 1.20.1 and NeoForge 6/6 have completed live verification; the rest have compile/unit-test/structure verification and were not launched live one by one. No platform or version includes 1.21.x.
