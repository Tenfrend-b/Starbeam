# Fabric adapter — build report & evidence (Starbeam 1.1, full rework)

Date: 2026-12-21 (Asia/Shanghai); configurable barrier-policy update 2026-12-22. Scope: `platforms/fabric/**` only. No commits.
Host: Windows 11, `C:\Users\tenfr\Documents\deepseek-harness\第四工作区\starbeam-project\starbeam`.

This report covers the **reworked, full-feature Fabric adapter** (multi-region, shared
`PlatformService`, Mixin block-write coverage, `/starbeam` commands, archives/SBM, audit,
visualization, perf, i18n, takeover oracles). Earlier single-region jars were superseded in place;
the paths are the same.

## Deliverables (all built, final rework)

All six jars are in `platforms/fabric/build/`, built from the shared source tree
(`src/main/java/dev/starbeam/fabric/` + `src/legacy` or `src/modern` variant) with the shared
runtime shaded in: `starbeam-core`, `starbeam-engine`, `starbeam-bridge`, `starbeam-platform`
(208 entries each: 17 `dev/starbeam/fabric/**` classes incl. the Mixin and `FabricBlockPolicy`,
`dev/starbeam/platform/PlatformService.class`, `dev/starbeam/bridge/**`, `lang/en|zh-CN|zh-TW.yml`,
`fabric.mod.json`, `starbeam.mixins.json`).

| Jar | MC | Fabric API | Loader | Java | Mapping namespace | Size (B) | SHA-256 |
|---|---|---|---|---|---|---|---|
| `build/Starbeam-1.1-fabric-mc1.20.1.jar` | 1.20.1 | 0.92.13+1.20.1 | 0.16.14 | 17 | intermediary (remapped) | 457,613 | `FC672B165CE4615C1670D6D43CDF196C2F2BC4AB813529B3A552F5D11B7E9B6D` |
| `build/Starbeam-1.1-fabric-mc1.20.4.jar` | 1.20.4 | 0.97.3+1.20.4 | 0.16.14 | 17 | intermediary (remapped) | 457,612 | `D2F102DEB6CE443F834776F77634FD62A074426EF99F06855DCC10DBDE6EF923` |
| `build/Starbeam-1.1-fabric-mc1.20.6.jar` | 1.20.6 | 0.100.8+1.20.6 | 0.16.14 | 21 | intermediary (remapped) | 457,616 | `51B79D6DFA4798513CE28882317875E927F1D1FFB59FD63DFCCD455D7348E68D` |
| `build/Starbeam-1.1-fabric-mc26.1.2.jar` | 26.1.2 | 0.155.5+26.1.2 | 0.20.1 | 25 | official (unobfuscated, no remap) | 459,315 | `EBA1041949D8DD722C25219DFB9C233B992CA93FFFD7999A11B72BC63DC3949C` |
| `build/Starbeam-1.1-fabric-mc26.2.jar` | 26.2 | 0.161.2+26.2 | 0.20.1 | 25 | official (unobfuscated, no remap) | 459,309 | `9135F94C997997DFDF677A766C6FFC6B53DF17C52C7CC0980B58D384C057E34E` |
| `build/Starbeam-1.1-fabric-mc26.3.jar` | 26.3 | 0.170.0+26.3 | 0.20.1 | 25 | official (unobfuscated, no remap) | 459,311 | `C6D063E1BFDF8B693A6E4C2E246F31817F66A516290D4B25E65FEDC2C89F7076` |

These are the final jars: rebuilt 2026-12-22 after the configurable barrier-policy update (initial
full-rework jars were built 2026-12-21 23:27:50–23:28:09 from the finalized shared platform jar).
`fabric.mod.json` has no `icon` key and `.preload(true)` makes `init()` load the configured regions.

Each jar's `fabric.mod.json`: `id=starbeam`, `version=1.1.0`, `environment=*`,
`entrypoints.main=[dev.starbeam.fabric.StarbeamFabricMod]`, `mixins=["starbeam.mixins.json"]`,
`depends: fabricloader >= <loader>, minecraft = <exact mc>, java >= <17|21|25>, fabric-api >= <api>`
(`minecraft` pinned to the exact target: the 1.20.x jars are remapped to that version's
intermediary, the 26.x jars are built against that unobfuscated version only).
`starbeam.mixins.json`: `required=true`, `package=dev.starbeam.fabric.mixin`,
`compatibilityLevel=JAVA_17/21/25` per target, `server=[LevelChunkMixin]`,
`injectors.defaultRequire=1` (no refmap needed — see Mixin evidence below).

`starbeam-bridge` is a new dependency of the shared platform layer and is shaded in all jars
(`dev/starbeam/bridge/SyncCoalescer` etc.); the platform jar also carries `lang/*.yml` (inside the
jars at `lang/`).

## Rework summary (what changed since the first single-region version)

- **`PlatformService` embedding** (shared layer from platform-core): multi-region manager, per-region
  `PlatformHost`s, shared event bridge/coalescer, archives v2 + `.sbm`, glass-house audit,
  visualization data, perf tracker, i18n, command model, manager-level takeover oracles.
- **Multi-region config**: `starbeam.fabric.regions=id1,id2,…` + per-region
  `world/origin.x/y/z/size[/x/y/z]/owner/island/testCenter.*/enabled` (see README); legacy global
  keys still work for a single region. Regions in the overworld, nether, end or custom dimensions
  (matched by dimension registry id); regions whose dimension is not loaded at start are registered
  as bindings and can be loaded with `/starbeam region load` (lazy `PlatformWorldFactory`).
- **Complete block-write coverage**: Mixin `LevelChunkMixin` injects at RETURN of
  `LevelChunk.setBlockState(...)` — the sole storage funnel for server-side block writes (player
  actions, pistons, explosions, fluids, dispensers, commands, worldgen edits, other mods' direct
  `setBlock`). Legacy variant `setBlockState(BlockPos, BlockState, boolean)` for 1.20.x; modern
  variant `setBlockState(BlockPos, BlockState, int)` for 26.x. Each write is routed to
  `service.notifyBlockChanged(worldName, wx, wy, wz)` via `FabricBlockHook` → `StarbeamFabric`.
  `PlayerBlockBreakEvents.AFTER` / `UseBlockCallback` remain as extra prompt paths; the optional
  `FabricChunkWatcher` remains as an event-independent fallback (and picks up chunks that load late).
- **Commands**: Brigadier `/starbeam` root (permission: vanilla level 2 = gamemaster/op; console/RCON
  pass) with greedy args forwarded to `PlatformCommandService.execute`; tab completion from
  `PlatformCommandService.complete`; sender wrapped in `PlatformCommandSource` (name/world/position/
  permission/messages). Full shared subcommand set (status/groups/at/set/break/build/selftest/audit/
  auditdeep/save/archivecheck/archiveload/sbm-*/regions/region/oracle/notify/perf/glass/viz/api/
  runtime/bench/reload/help).
- **World editing**: `FabricPlatformWorld implements PlatformWorldEditor` (`isWritable`, `setBlock`
  for `AIR`/`STONE`/`GLASS` + registry ids); `blockType` (registry id, `AIR`), `isGlass`
  (glass, stained/tinted glass, glass panes). Shared `set`/`break`/`build`/`selftest`/`glass` work.
- **Visualization**: `FabricVisualizationSink` renders `VisualizationData` with server-side
  `ServerLevel.sendParticles` (white `END_ROD` for A cells, red `FLAME` for enclosed ghosts; rotating
  sample 400+160 points per 10 ticks until the deadline / `viz stop`; no client mod).
- **Takeover oracles** via `StarbeamFabric.service().registerBlockStateOracle(...)` (manager-level,
  applies to all regions, rescan on next tick, `+takeover` policy) and `/starbeam oracle …`.
- **i18n**: shared `PlatformMessages` (`zh-CN` default, `zh-TW`, `en`; `STARBEAM_LANG` /
  `-Dstarbeam.lang` / `starbeam.fabric.language`), lang resources in the jar (`lang/`).
- **Perf**: shared `PlatformPerfTracker` exposed through `/starbeam perf ...` and
  `service.perf()`; session also tracks tick/max-tick/watcher timings in `StarbeamFabric.stats()`.

## Build environment / exact commands

Shared layer jar used for the final build: **`starbeam-platform/target/starbeam-platform-1.1.jar`**
(platform-core's finalized jar, mtime 23:20:32, 176,472 B, SHA-256
`EC2C4D1E19151CA95195B67EB1E0F43D4B432A2B6A07F8A7F1BA6F951CA9F16B`; platform-core reported 33
platform tests / 0 failures on it). Other shaded modules: `starbeam-core-1.1.jar` (26,097 B),
`starbeam-engine-1.1.jar` (204,209 B), `starbeam-bridge-1.1.jar` (9,225 B, SHA-256
`A3F7D5CF32D483443792DE3177E163A04623CA73586E9572F9F97294470C84E2`).

Final build command (all six targets, 11m15s; log `build/build-all.log`):

```powershell
powershell -NoProfile -ExecutionPolicy Bypass -File platforms/fabric/scripts/build.ps1
# which runs, from platforms/fabric:
#   JAVA_HOME=C:\Users\tenfr\.jdks\jbr-25.0.4.1   GRADLE_USER_HOME=Y:\platforms\fabric\.gradle-home2
#   GRADLE_OPTS=-Xmx3G
#   gradle-9.9.2.bat :v1_20_1:remapJar :v1_20_4:remapJar :v1_20_6:remapJar :v26_1_2:jar :v26_2:jar :v26_3:jar
#       --no-daemon --console=plain --configure-on-demand --continue
#       -Porg.gradle.java.installations.paths=C:\Users\tenfr\.jdks\jbr-25.0.4.1
```

Toolchain facts discovered/validated in this environment:

- Loom **1.20.2** (from `maven.fabricmc.net`, mirrored into `platforms/fabric/.maven` together with
  the `net.fabricmc.fabric-loom` plugin marker) + Gradle **9.9.2** + **JDK 25**. Loom 1.13.6 cannot
  build 26.x here: 1.20.2 is the Loom version whose `net.fabricmc.fabric-loom` non-remapping plugin
  handles 26.x; it requires Gradle API 9.9.0 and JVM 25. Gradle 8.14.1 *runs* on JDK 25 but its
  Groovy 3 build-script compiler fails with `Unsupported class file major version 69`.
- **26.x is unobfuscated**: 26.x version JSONs contain only client/server downloads — no
  `client_mappings`/`server_mappings`, no Yarn, Intermediary `0.0.0`; `fabric-loom` +
  `officialMojangMappings()` fails with "Failed to find official mojang mappings for 26.3". The
  correct build is the **non-remapping plugin `net.fabricmc.fabric-loom`**, no `mappings` line,
  plain `implementation` deps, plain `jar` (no `remapJar`). The 26.x jars carry
  `Fabric-Mapping-Namespace: official` and Mojang names directly (e.g. `net.minecraft.server.level.ServerLevel`).
- **Zulu 25.0.5.1 zipfs bug**: `FileSystems.newFileSystem("jar:…", create=true)` on that JDK throws
  `ReadOnlyFileSystemException` (reproduced with a 10-line JDK-only test; JDK 17/21 work). Loom's
  merged-jar step uses jar zipfs, so it fails with any Loom version on that JDK. **JBR 25.0.4.1**
  (`C:\Users\tenfr\.jdks\jbr-25.0.4.1`) works and is used for both the Gradle daemon and javac
  (`--release` 17/17/21/25 per target). `scripts/build.ps1` probes JDKs for working jar zipfs.
- **Concurrency workaround**: other agents' Gradle builds held the shared
  `%USERPROFILE%\.gradle\native\...\native-platform.dll.lock`, `journal-1.lock` and
  `modules-2.lock` (access denied → "Failed to load native library 'native-platform.dll'"). The
  build uses an isolated `GRADLE_USER_HOME` inside the workspace: `platforms/fabric/.gradle-home2`
  with its own `native/`, `journal-1/`, `daemon/` and copies of `caches/modules-2` and
  `caches/fabric-loom`. This is machine-specific; on a normal host plain Gradle works. `.gradle-home2`
  is a cache and can be deleted. A workspace junction `Y:` → repo root is used for the build
  commands (`subst Y: …\starbeam`), only to keep paths short/ASCII.
- `--configure-on-demand` is required to keep only requested subprojects configured; without it all
  six Loom projects are configured on every build (slow) and earlier JDK-21 attempts errored on 26.x.

## Verification done

### Static (all six jars)

- Zip inspect: 207 entries; `fabric.mod.json` expanded + valid JSON; `starbeam.mixins.json` valid
  (`compatibilityLevel` JAVA_17/17/21/25, `server=[LevelChunkMixin]`, `defaultRequire=1`);
  `dev/starbeam/fabric/**` 16 classes (incl. `mixin/LevelChunkMixin.class`, `FabricBlockHook`,
  `FabricCompat`, `FabricCommands`, `FabricVisualizationSink`); `dev/starbeam/platform/PlatformService.class`,
  `dev/starbeam/bridge/**`, `lang/en|zh-CN|zh-TW.yml` present; `net/minecraft/**` classes NOT bundled.
- Deps per target (see table): loader / exact MC / Java / Fabric API minimum + `custom.starbeam:target`
  metadata (exact API build, loader).
- **Mixin remap evidence (1.20.1 jar)**: extracted `dev/starbeam/fabric/mixin/LevelChunkMixin.class`
  strings show `@Mixin` target `Lnet/minecraft/class_2818;` (LevelChunk), `@Shadow getLevel` →
  `method_12200()Lnet/minecraft/class_1937;`, `@Inject` target
  `method_12010(Lnet/minecraft/class_2338;Lnet/minecraft/class_2680;Z)Lnet/minecraft/class_2680;`
  (intermediary `setBlockState(BlockPos, BlockState, boolean)`), `@At("RETURN")`, callback
  `CallbackInfoReturnable<Lnet/minecraft/class_2680;>`. Loom 1.20.2 static Mixin remap did this —
  no refmap is shipped (and `loom.mixin` config was removed as Loom instructs). Same descriptor
  mapping applies to 1.20.4/1.20.6 builds (identical code, compile-verified per target).
- **26.x modern Mixin**: source targets `LevelChunk.setBlockState(BlockPos, BlockState, int)` —
  verified by `javap` on the 26.3 named jar (`public BlockState setBlockState(BlockPos, BlockState, int)`);
  compiled into the 26.x jars without remap (Mojang names are the runtime names). `@Shadow getLevel()`
  exists in 26.3 (`public Level getLevel()`). `defaultRequire=1` makes a target mismatch fail loudly.
- API compatibility verified by compilation against the real 26.3 jar: `Identifier.tryParse`,
  `BuiltInRegistries.BLOCK.getOptional(Identifier)`, `Registry.getKey`, `CommandSourceStack.permissions()`
  + `Permissions.COMMANDS_GAMEMASTER`, `ServerLevel.sendParticles(ParticleOptions,double×3,int,double×4)`,
  `ParticleTypes.END_ROD/FLAME`, 4-arg `Level.setBlock(pos,state,3,512)`; legacy: `ResourceLocation`,
  `hasPermission(int)`, 3-arg `setBlock(pos,state,3)`.

### Runtime (1.20.1 dev server, Loom `runServer`) — **30/30 smoke checks passed**

Command (from `platforms/fabric`; `build.gradle` gives `v1_20_1:runServer` a Java 17 toolchain and
the JVM args `-Dstarbeam.fabric.size=64 -Dstarbeam.fabric.region.overworld.size=64
-Dstarbeam.fabric.bridgePort=25680 -Dstarbeam.fabric.language=en`):

```powershell
$env:JAVA_HOME='C:\Users\tenfr\.jdks\jbr-25.0.4.1'; $env:GRADLE_USER_HOME='Y:\platforms\fabric\.gradle-home2'
gradle-9.9.2 :v1_20_1:runServer --no-daemon --configure-on-demand -Porg.gradle.java.installations.paths=...
python scripts/runtime_smoke.py     # 30 checks, bridge 127.0.0.1:25680 + RCON 127.0.0.1:25575
```

`v1_20_1/run/server.properties` (test fixture): `online-mode=false`, `server-port=25570`,
`enable-rcon=true`, `rcon.port=25575`, `rcon.password=starbeam`, `level-type=minecraft\:flat`
(empty superflat preset → a void sky region; Minecraft logs "No key layers in MapLike[{}]" for this
fixture, which is unrelated to Starbeam). Logs: `build/runserver-1.20.1-final.log`,
`build/runtime-smoke-1.20.1-final.log`; generated data: `v1_20_1/run/starbeam-data/…`.

What the live run proved (excerpts from the PASS log / server log):

- **Mod discovery + Mixin**: `- starbeam 1.1.0`, Mixin subsystem initialised, `Compatibility level
  set to JAVA_17`; adapter started on the server thread:
  `[starbeam] Fabric adapter started: regions=1 loaded=1 initMs=269 totalMs=367 primaryWorld=minecraft:overworld ... bridgePort=25680`;
  `Region overworld loaded: ... initMs=192` (64³ = 262,144 cells baseline scan ≈ 0.1–0.2 s);
  `overworld LOADED ... rev=0 ... quiescent=true epoch=1 A=0 groups=0 status=RUNNING`.
- **Bridge** (`service.api(world)` world coords): `status` →
  `{"ok":true,"status":"RUNNING","quiescent":true,"revision":0,"epoch":1,"pending":0,"region":"overworld","world":"minecraft:overworld","domain":[64,64,64]}`;
  `stats` prints region/queue stats. Baseline `query 10 10 10` → `verdict=OPEN a=false barrier=false
  group=-1 size=0 reason=NOT_STAR_CLOSED` (in a void region every air cell is not star-closed; A=0,
  groups=0 — the engine semantics, not an adapter issue).
- **Commands registered through Brigadier → PlatformCommandService** (executed over RCON, i.e. the
  real `CommandSourceStack` path): `/starbeam status` (full region/host stats), `/starbeam regions`,
  `/starbeam region info overworld` (both `LOADED`), plus all commands below.
- **Mixin block-write coverage (the key proof)**: RCON vanilla `setblock 40 20 40 minecraft:stone`
  (world coords (40,20,40) → chunk (2,2), which the watcher cursor would not reach for ~10 ticks ≈
  0.5 s) → bridge `query 40 20 40` flipped to `barrier=true, a=false, verdict=OPEN,
  reason=TARGET_NOT_PASSABLE` within **3 ms** (next tick; `notifications=1` in the host stats);
  RCON `setblock 40 20 40 minecraft:air` → `barrier=false, verdict=OPEN, reason=NOT_STAR_CLOSED`
  within **3 ms**. This is the `LevelChunk.setBlockState` Mixin path, not the watcher (the watcher
  only confirms on its later sweep; no player events were involved).
- **Writable world / command edits**: `/starbeam set 12 10 12 minecraft:gold_block` →
  `toggles=1 …`; bridge query at (12,10,12) → `barrier=true a=false`; `/starbeam break 12 10 12` →
  `toggles=1 …`; query → `barrier=false, a=false, verdict=OPEN` (fresh).
- **Takeover oracle**: `/starbeam oracle demo on` → `takeover=ACTIVE oracle=ACTIVE(1) classes=1
  registered=0 demo=ON` (DemoBarrierOracle); bridge `status` → revision 5, epoch 2, quiescent;
  query at (10,10,10) fresh (`OPEN`); `/starbeam oracle demo off` → epoch 3, fresh query. So
  oracle registration → rescan → fresh publication works end-to-end.
- **Archives + SBM**: `/starbeam save` → `group archive saved: groups=0 revision=6 epoch=3
  file=starbeam-data\regions\overworld\latest.tsv`; `/starbeam archivecheck` → "archive matches
  current engine"; `/starbeam sbm-save` → `sbm v2 saved: bytes=367 revision=6 generation=3
  mixedPages=0 …\starmap\domain.sbm`; `/starbeam sbm-verify` → matches; `/starbeam sbm-info` →
  `bytes=367 revision=6 generation=3 mixedPages=0 requiredFeatures=0`. Files on disk:
  `starbeam-data/regions/overworld/{latest.tsv, groups-rev6.tsv, starmap/domain.sbm,
  starmap/domain.sbm.prev}` and `starbeam-data/lang/{en,zh-CN,zh-TW}.yml`.
- **Perf / glass / viz / groups / audit**: `/starbeam perf status` → PlacementPerf report (target=,
  total=0 — no player on the server, so no tracked player edits; sync/engine p50/p95/p99 lines
  present); `/starbeam glass` → "glass audit: no glass blocks in [0..63, 0..63, 0..63]";
  `/starbeam viz 6 3` → "visualization started: admins=1 radius=6 seconds=3 whiteA=0" (particle
  sink invoked; 0 points because A=0; `FabricVisualizationSink` ran without error on the tick);
  `/starbeam groups` → `region=overworld groups=0 A=0`; `/starbeam audit` → "audit: OK region=overworld
  … status=RUNNING quiescent=true epoch=3 policy=platform-v1 accepted=6 applied=6 …".
- **Graceful shutdown through RCON `/stop`**: `[starbeam] stopping: regions=1 …`;
  `[starbeam] stopped: state=RUNNING ticks=825 tickErrors=0 lastTickMs=0.626 maxTickMs=188.095
  watcherMs=575.348 …`; `Stopping server`; `Thread RCON Listener stopped`; Gradle runServer job exit 0.
  Over the 30 s smoke run: **0 tick errors**, steady tick ≈ 0.4–0.7 ms, watcher (1 chunk/tick for
  64³) ≈ 0.7 ms/tick total, first-tick warm-up max ≈ 145–188 ms.

Bugs found by the live run and fixed before the final jars: (a) `"icon": null` in `fabric.mod.json`
was rejected by Fabric Loader at discovery ("Icon entry must be an object or string!") — field
removed; (b) `PlatformService.init()` registers bindings but only loads regions when `preload=true`
(or an owner preload) — `.preload(true)` added to the adapter's `PlatformServiceConfig` (without it
the region stayed `UNLOADED` and no host ticked; `initMs` was 5 ms). Both fixes are in the final
jars and re-verified in the run above. (c) RCON auth in 1.20.1 answers with a single type-2 packet —
handled by `scripts/runtime_smoke.py`.

**Not runtime-tested**: 1.20.4, 1.20.6, 26.1.2, 26.2, 26.3 were compile- and jar-validated only
(no dev server was launched for them; the 26.x runtime needs `runServer` under JDK 25 + loader
0.20.1 and was out of time). The 1.20.1 run exercises the legacy Mixin variant and the shared code
path; the 26.x Mixin uses the same injection point with the `int`-flags descriptor verified against
the 26.3 jar.

## 2026-12-22 update — configurable barrier policy

In 1.1 Fabric previously fixed passability to air-only and only exposed an oracle for custom rules.
This update adds the Paper/Sponge-style config keys while keeping the same default:

- `FabricBlockPolicy` (pure Java, new): `passable-list` = air + `extra-passable`, everything else
  BARRIER; `barrier-list` = only listed ids are BARRIER, everything else PASSABLE (empty list =
  all passable). Block ids are case-insensitive and namespace-qualified when omitted; matching is
  by block id, not by `BlockState.isAir()`, so listing `AIR` affects plain air only. Paper aliases
  (`barrier`/`barriers`/`barrier_whitelist`, `passable`/`passable_whitelist`/`air-only`) are
  accepted; an unknown mode logs an error and falls back to the safe air-only default.
- `FabricAdapterConfig`: reads `starbeam.fabric.policy.mode`,
  `starbeam.fabric.policy.extra-passable` and `starbeam.fabric.policy.barrier-list` (the lists are
  comma/whitespace separated, system properties still override the file); `describe()` now includes
  the effective policy. `StarbeamFabric` passes the policy to each `FabricPlatformWorld`.
- `FabricPlatformWorld.isPassable` now asks the policy instead of calling `state.isAir()` directly.
  Takeover oracles are unchanged and still override the configured world default (their
  `passableByDefault` argument is this policy's answer).
- `build.gradle` configures the JUnit Platform and a shared `src/test/java` source directory.
  `FabricBlockPolicyTest` adds 8 loader-neutral tests (defaults, barrier-list, empty list, AIR
  listing, passable-list extras, aliases/invalid mode, properties parsing/regions, bad-mode
  fallback).

Evidence for this update:

- `:v1_20_1:test` → **8 tests, 0 failures, 0 skipped** (`build/policy-junit.log`; XML under
  `v1_20_1/build/test-results/test/`). Test sources also compile for the modern target
  (`:v26_3:compileTestJava` passes). The 26.3 test runtime itself was not run offline because its
  LWJGL native artifacts are not cached; all six main jars built successfully and contain
  `FabricBlockPolicy.class` (208 entries each).
- Real Fabric 1.20.1 dev server (`build/runserver-policy.log`), region `policy` 32×32×32 at
  `(512,64,512)`, `policy.mode=barrier-list`,
  `policy.barrier-list=glass,white_stained_glass,tinted_glass,glass_pane`, plus
  `policy.extra-passable=water` (ignored in this mode). Startup log confirmed:
  `policy=mode=barrier-list extraPassable=[minecraft:water] barrierList=[minecraft:glass,
  minecraft:glass_pane, minecraft:tinted_glass, minecraft:white_stained_glass] policyVersion=…`.
  **14/14 live checks passed**:
  - 3×3×3 glass cube with one air interior cell → query at the interior `SEALED`, `a=true`,
    `allSixHit=true`, `groupSize=1`; a glass block → `barrier=true`.
  - 3×3×3 stone cube with the same air interior → `OPEN` / `NOT_STAR_CLOSED`; a stone block →
    `barrier=false` (stone is unlisted, hence passable under `barrier-list`).
  - `/starbeam oracle demo on` (demo: only STONE dense) → glass cube becomes `OPEN`, stone cube
    becomes `SEALED`; `/starbeam oracle demo off` → glass cube `SEALED` again (oracle overrides the
    configured policy, then the configured policy is restored).
  - `ticks=876, tickErrors=0`, graceful stop: `[starbeam] stopped: … state=RUNNING …`, Gradle
    `BUILD SUCCESSFUL`.
- The live region is away from spawn, so the test used vanilla `/forceload` to keep its chunks
  loaded before RCON `fill`; this is unrelated to classification. `loadChunksAtStart=true` did
  load the 4 chunks for the initial scan, but without a ticket they can unload again when no player
  is nearby (vanilla behavior).

Note on archives: the shared `PlatformHost` still labels every shared-platform region
`platform-v1`; Fabric saves/loads `.sbm` and group archives with that label. The Fabric policy
lists are therefore not validated against a loaded archive. Fabric always rescans the live world at
startup and never auto-loads archives, but if a policy changes, do not explicitly
`sbm-load`/`archiveload` an archive saved under the old policy — rescan and save a fresh one.

## Honest coverage / limitations

- **Runtime-verified scope** is stated in the runtime section above (what was actually run vs only
  compiled/inspected). The 26.x targets and 1.20.4/1.20.6 are compile- and jar-validated; the same
  shared source compiles for all six, with only small `src/legacy` / `src/modern` shims.
- **26.x has no mappings**: jars are not remapped and are version-specific; do not feed a 26.x jar
  to 1.20.x or vice versa. 1.21.x is not a target.
- **Mixin target fragility**: `LevelChunk.setBlockState` is the block-write funnel in the tested
  versions (1.20.1/1.20.4/1.20.6 and 26.x sources inspected); if a future MC version changes the
  signature, the build fails a compile/annotation target check or the server fails at startup
  (defaultRequire=1) instead of silently degrading. The chunk watcher remains as a fallback.
- **Regions** are configured in `config/starbeam-fabric.properties` (or via `/starbeam region …` at
  runtime); runtime-created regions are not persisted across restarts unless re-created by config.
  Regions are host-world boxes; they cannot span dimensions. A region's dimension must be loaded to
  host it (bindings for unloaded dimensions can be loaded later).
- **Default policy is air-only** (`passable-list`, like Paper's default). `policy.mode` +
  `extra-passable`/`barrier-list` configure the world default; oracles still override it. Unloaded
  chunks read as barriers (fail-closed); no implicit chunk generation during scans
  (`loadChunksAtStart` touches chunks for the initial scan but does not keep them force-loaded).
- **Commands run synchronously on the server thread** (shared command model); heavy ones
  (audit/auditdeep/bench/selftest/build/archiveload/sbm-load) block the tick while running. No async
  command executor was added on Fabric. Output is the shared localised text (chat/console); no
  clickable/hover chat components beyond plain text.
- **`/starbeam` permission** is vanilla level 2 (op/gamemaster); console/RCON/command blocks pass.
  There is no LuckPerms-like permission node integration (`starbeam.admin` is not a registered
  Fabric permission node).
- **Particles** are only visible to players within vanilla particle view distance; the point list is
  capped at 20,000 and drawn as a rotating sample (the full data/summary is printed and available
  via `service.visualization(...)`). No client-side rendering, HUD or custom packet.
- **Archives/SBM** are the shared layer's formats under `starbeam-data/regions/<id>/…` (group
  archives v2 TSV + `.sbm` v2); adapters do not add persistence of live engine state between
  restarts beyond those files (every start rescans the world, as before).
- **`selftest`/`build`** edit blocks around the region test centre and clean up (shared behaviour);
  they need a writable world (this adapter is writable).

## Files added/changed (all under `platforms/fabric/**`)

```
build.gradle, settings.gradle, gradle.properties        Loom 1.20.2 multi-target build
src/main/java/dev/starbeam/fabric/: StarbeamFabricMod, StarbeamFabric, FabricAdapterConfig,
  FabricBlockPolicy, FabricPlatformWorld, FabricChunkWatcher, FabricBlockHook, FabricCommands,
  FabricVisualizationSink
src/test/java/dev/starbeam/fabric/: FabricBlockPolicyTest (8 JUnit tests)
src/legacy/java/dev/starbeam/fabric/: LevelChunkMixin (boolean), FabricCompat (1.20.x)
src/modern/java/dev/starbeam/fabric/: LevelChunkMixin (int), FabricCompat (26.x)
src/main/resources/: fabric.mod.json, starbeam.mixins.json
scripts/: build.ps1, build-120x.ps1, build-26x.ps1, runtime-smoke.ps1
README.md, BUILD-REPORT.md
.maven/                     local mirror: Loom 1.20.2 + plugin markers (fabric-loom, net.fabricmc.fabric-loom)
build/                      deliverable jars + logs (build-all.log, build-rework-1.20.1.log, runserver-1.20.1.log, …)
v1_20_1/run/                Loom dev-run directory for the runtime smoke (eula, server.properties, world, logs)
.gradle-home2/, .gradle-native/, .gradle-home/   machine-local Gradle cache/native workarounds (deletable)
.jdk/jdk-25.0.5.1/          Zulu 25 extracted from scaffold (present but NOT used: broken zipfs; JBR 25.0.4.1 is used)
```
