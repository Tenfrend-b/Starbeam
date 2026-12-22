[简体中文](GUIDE.md) | **English**

# Starbeam Airtightness Engine · User Guide

**Version 1.1**, 2026-12-21. Runs on Paper 1.20.1 and Java 17. Starbeam uses “StarMap + air groups” to answer in real time **whether the air at a position is fully enclosed**; it manages independent StarMaps by world-coordinate region, and supports per-island maps for skyblock, custom barrier lists, external-plugin takeover classification, group visualisation, audits and per-edit performance tracking.

This guide has three parts: [For players](#for-players) explains the answers and definitions, [For server owners](#for-server-owners) covers installation, configuration, commands, operation and troubleshooting, and [For developers](#for-developers) describes the public API, architecture, modules, build and documentation entry points.

---

## For players

### How to read the answer

Starbeam returns four states for “whether the air at a given position is airtight”:

| State | Meaning | What to do |
|---|---|---|
| **SEALED** | The position is inside a confirmed enclosed air group, and the answer corresponds to the latest revision | Safe, airtight |
| **OPEN** | Not airtight: there is an opening, the position is not in an A group, or the target is not a passable block | Leaking |
| **PENDING** | Data is not ready yet or is being synchronised; not a safe answer | Wait, or treat it as unsafe |
| **UNAVAILABLE** | Outside every StarMap, world mismatch, or the engine is temporarily unavailable | Do not treat it as safe |

Only **SEALED** means airtight. `PENDING` means that the question is still waiting for an answer; for example, an airlock access control should stay closed or keep waiting. The server may show these states to you through a scoreboard, chat or a gameplay plugin.

### How “airtight” is defined

- Every block has only two identities: **PASSABLE** or **BARRIER**. The server configuration decides which materials count as which; a common configuration makes air passable and everything else a barrier, but it can also be configured so that only full glass blocks are barriers.
- **A cell**: a passable cell that, looking along all **six directions ±X, ±Y, ±Z**, sees a barrier on every ray. Such a cell is a candidate for enclosed air; it is also called **star-closed air**.
- **Group**: a set of adjacent A cells connected along the six directions. The boundary cells of a group are called B cells.
- **B cell**: a cell face-adjacent to any A cell of a group but not itself in the group. A B cell may be a barrier or a passable cell. When every B cell of a group is a barrier, the group is **SEALED**; as soon as any passable B cell exists, the group is **OPEN**.
- Star closure does not equal physical enclosure: a cell whose six-direction line of sight is closed may still reach the outside through an L-shaped passage, so the final verdict is determined by the group boundary. `/starbeam glass` runs an independent flood fill to check the physically enclosed interior and compares it with the A set.
- The verdict applies to block coordinates; it does not depend on entity collision and does not treat a whole building as a rigid body. A glass room with holes may still contain A cells or an OPEN group; trust the group state and the white dots of `/starbeam viz`.

### Differences between servers

- **Different barrier materials**: the server owner may enable `barrier-list` mode. For example, only full colourless glass `minecraft:glass` counts as BARRIER, while glass panes, stained glass, stone, dirt and wood are all treated as PASSABLE. In that case only a shell made of glass is airtight.
- **Takeover mode**: on some servers another gameplay plugin decides which blocks count as shell and which as interior. Replacing interior blocks does not change the airtight group.
- **Multiple islands and multiple regions**: every island or explicit region has its own StarMap. Whichever region your coordinate falls into is the StarMap that is queried; outside every region the answer is `UNAVAILABLE`.
- **Isolation boundaries**: a region is a fixed world-coordinate box; connected space that crosses a region boundary is not merged into the same group.

---

## For server owners

### Environment and installation

- Runtime: Paper **1.20.1**, Java **17**. Optionally install BentoBox/BSkyBlock for automatic per-island binding and CoreProtect CE as a supplementary event source; Essentials is only listed as a soft dependency.
- Download [dist/Starbeam-1.1.jar](dist/Starbeam-1.1.jar), size **422,399 B**, SHA256 `68C26293018AEC5240709F4DAACE26B4DF84FEE5ED94EFACCAA2B2F3D39DFB8D`. `dist/SHA256SUMS.txt` lists the checksums of the release artefacts.
- Put the jar into the server's `plugins/`, and delete old `Starbeam-*.jar` files to avoid loading several versions at once.
- Start once to generate `plugins/Starbeam/config.yml` and `plugins/Starbeam/lang/{zh-CN,zh-TW,en}.yml`. After changing the configuration, restart the server or use `/starbeam reload`.
- To deploy only the headless host, use [dist/Starbeam-1.1-standalone.jar](dist/Starbeam-1.1-standalone.jar), size **381,733 B**, SHA256 `C85D464C5EEBAF8449BE631A9711D4A0642B6304D445EDB744264A9C5E909747`. It does not start a Minecraft server; see [Headless host](#headless-host).

### Compatibility, upgrades and backups

- Current version **1.1**; `plugin.yml` and all Maven modules are version 1.1.
- **Group archive v2**: the current format is `#STARBEAM-GROUP-ARCHIVE v2`; it stores A members, page-topology records, canonical `EDGE` records and an optional B section, bound to epoch, policy, world, origin and sizes.
- **Old group archive v1**: 1.1 explicitly rejects v1 group archives. Before upgrading, back up `plugins/Starbeam/starmap/` and `plugins/Starbeam/group-archive/`, delete or rename the old `latest.tsv` and `groups-rev*.tsv`, and let 1.1 rebuild groups from `.sbm` or the real world. There is currently no offline v1→v2 migration tool.
- **`.sbm` v2 StarMap archive**: 1.1 can load it and rebuild A, groups and page topology from it; when `.sbm` verification fails or does not match the configuration, it falls back to a world scan automatically.
- **API and commands**: `GroupInfo` currently has the fields `regionId, id, verdict, size`; `SealQueryResult` currently includes `groupsTouching`, and the old root/anchor fields have been removed from the public API. `/starbeam groups`, `at` and the status line output the current fields. Group ids are reassigned after changes and are not guaranteed to be stable across revisions.
- **Rollback**: `dist/Starbeam-1.0.jar` is kept as a historical archive; back up the current `.sbm` and group archives before downgrading, and check how the old version handles the current archives.

### StarMap and region model

- **StarMap**: a binary block map that stores `PASSABLE` and `BARRIER`. Each axis ranges from 16 to 1024, configured at a granularity of 16-cell pages. The StarMap stays resident in memory and carries the A set, ownership blocks, groups and query caches. At runtime the engine maintains, for every non-empty page, its 6-connected page-local ownership blocks: an A cell points to a block, a block points to a group, and a group owns a list of blocks. `PageTopology` is built on demand as a lazy archive and diagnostic view.
- **Region**: an axis-aligned world-coordinate box `[origin, origin+size)`, bound to one independent StarMap. A region owns its own map, engine, worker, `.sbm` and group archive; groups in different regions are neither connected nor affect each other.
- **Routing looks only at world coordinates**: whichever region a block change falls into is the only region it is submitted to. `owner` and `islandId` are only binding metadata, used for discovery, queries, preloading and unload policies.
- **BentoBox binding**: with `regions.mode: islands` or `multi`, a binding is created automatically for every live island, skipping historical records with `deleted=true`. An explicit `regions.list` takes precedence over automatic island bindings.
- Currently Starbeam manages the world specified by `domain.world`; other worlds get no bindings unless they are declared explicitly in `regions.list`.

### Configuration reference

#### General

| Key | Default | Description |
|---|---|---|
| `language` | `zh-CN` | Message language: `zh-CN`, `zh-TW`, `en`; the `STARBEAM_LANG` environment variable and `-Dstarbeam.lang` take precedence |
| `domain.world` | `bskyblock_world` | Name of the managed world |
| `runtime.queue-capacity` | `1024` | Bounded queue capacity per region worker; when full, fence/resync is triggered and queries become PENDING |
| `runtime.coalesce-window-ms` | `250` | Soft coalescing window in milliseconds for the event bridge; overrunning the window only logs a warning and increments `slowEpisodes`; no position is dropped and no stale diff is forced; 0 disables the warning and metric |

#### Single-StarMap mode

Effective when `regions.mode: single`, and also the default for explicit regions.

| Key | Default | Description |
|---|---|---|
| `domain.origin-x/y/z` | `-512/-64/288` | World coordinate corresponding to local (0,0,0) |
| `domain.auto-origin-from-island` | `true` | Derive the origin from the BentoBox island centre in single-domain mode |
| `domain.size-x/y/z` | `1024/1024/1024` | Three-axis extents of the single-domain StarMap; 16–1024, rounded up to a multiple of 16 |
| `scan.center-x/y/z` | `0/80/800` | Initial scan centre |
| `scan.radius` | `96` | Initial scan X/Z radius; outside the box is treated as open vacuum |
| `scan.min-y` / `scan.max-y` | `32/192` | Initial scan Y range |
| `test.center-x/y/z` | `300/160/800` | Test area for `/starbeam build` and `selftest`; must lie within a loaded region with baseline A=0 |

#### Multiple StarMaps and per-island regions

| Key | Default | Description |
|---|---|---|
| `regions.mode` | `single` | `single` one StarMap; `islands` an independent StarMap for each live BentoBox island; `multi` explicit regions plus island bindings |
| `regions.size-x/y/z` | `256/256/256` | Default three-axis extents of an island map; 16–1024, as multiples of 16 |
| `regions.auto-size` | `true` | When the protection range exceeds the default size, expand X/Z according to the protection range and `margin`, capped at 1024 |
| `regions.margin` | `16` | Extra margin for `auto-size` |
| `regions.preload` | `false` | `true` loads all bindings at startup; `false` loads on demand |
| `regions.preload-owners` | `[]` | List of owner UUIDs; with `preload:false`, these island owners' StarMaps are still loaded at startup |
| `regions.list` | `[]` | Explicit regions: `id`, `world`, `origin-x/y/z`, `size-x/y/z`, `owner`, `island`; explicit regions take precedence |

**Region geometry rules**:

- An island map is horizontally centred on the island centre, with `origin = center - size/2`; the Y lower bound is `centerY - sizeY/2`.
- An island map must completely contain the BentoBox protection range `center ± protectionRange`, including the four X/Z corners, the centre and the Y centre.
- At startup and after BentoBox `CREATED`, `RESETTED` and `RANGE_CHANGE`, Starbeam checks that every island map contains its protection range and that all regions are pairwise disjoint. On violation it prints `Starbeam FATAL` with the reason and shuts down the server. This is intentional fail-closed behaviour.
- To fix it: increase `regions.size-x/z`, enable `auto-size`, increase the BentoBox island spacing or reduce the protection range, or remove overlapping explicit regions.

#### Policy

| Key | Default | Description |
|---|---|---|
| `policy.mode` | `passable-list` | `passable-list`: air and `extra-passable` are passable, everything else is barrier; `barrier-list`: only listed materials are barrier, everything else is passable |
| `policy.extra-passable` | `[]` | Only effective with `passable-list` |
| `policy.barrier-list` | `[]` | Complete barrier material list, only effective with `barrier-list`; an empty list means the whole map is passable; e.g. `[GLASS]` recognises only full colourless glass blocks |

Policy and lists are part of the archive identity. After changing them, old `.sbm` files and old group archives are rejected because the policy does not match, and a world scan follows.

#### Archive and diagnostics

| Key | Default | Description |
|---|---|---|
| `archive.enabled` | `true` | Group archive switch |
| `archive.directory` | `group-archive` | Group archive directory; region mode appends `/regions/<id>` |
| `archive.sbm-file` | `starmap/domain.sbm` | `.sbm` path; in region mode `starmap/regions/<id>/domain.sbm` |
| `archive.sbm-deflate` | `true` | Prefer compressing `.sbm` page frames |
| `archive.sbm-warm-load` | `false` | When `true`, verify `.sbm` first and restore from it; fall back to a world scan on failure or configuration mismatch |
| `debug.auto-audit` | `true` | After each batch, check group, member, block-ownership, page-topology and label invariants |
| `debug.log-batches` | `true` | Event-batch logging; can be disabled in production to reduce main-thread overhead |
| `diagnostics.track-player` | `""` | Target player for per-edit performance tracking; empty disables it |
| `diagnostics.track-log-every` | `25` | Emit a rolling summary every N samples |
| `diagnostics.track-slow-sync-ms` | `5.0` | Main-thread sync slow-point threshold |
| `diagnostics.track-slow-engine-ms` | `25.0` | Worker engine slow-point threshold |

### Reference configuration: per-island + full-glass-only + preloaded test island

```yaml
language: zh-CN
regions:
  mode: islands
  size-x: 192
  size-y: 256
  size-z: 192
  auto-size: true
  preload: false
  preload-owners:
    - 00000000-0000-0000-0000-000000000000   # 替换为测试岛或活跃岛岛主 UUID
  list: []
runtime:
  coalesce-window-ms: 250
policy:
  mode: barrier-list
  barrier-list: [GLASS]
diagnostics:
  track-player: ""
```

This configuration creates an independent StarMap for every live island, treats only full colourless glass blocks as barriers, and loads the StarMap of the specified island owner at startup. All other islands stay UNLOADED and are loaded when a command or the API needs them.

### Startup, loading, archiving and shutdown

1. At startup Starbeam reads `plugins/Starbeam/config.yml` and `lang/`, and logs `Starbeam ready` with `mode=... regions=N loaded=M`. `preload:true` loads all bindings; `preload-owners` loads the specified owners; the rest stay UNLOADED.
2. First load of a region: when no usable `.sbm` exists, or warm load is disabled or verification fails, Starbeam performs a world scan and prints `Baseline ready: scannedBlocks=... barrierCells=...`; a valid `.sbm` restores quickly. It then builds the A index and ownership blocks; `PageTopology` is built on demand.
3. During operation: Bukkit block events are synchronised in batches on the next tick; command and test edits take the direct edit path; external changes are reported through `notifyBlockChanged(s)`.
4. Shutdown: a normal `stop` saves `.sbm` and the group archive for every loaded region, then shuts down the workers and releases memory. Use the normal stop procedure; force-killing the process loses the latest in-memory state, and the next start recovers from `.sbm` or a world scan.
5. Manual archive commands: `/starbeam save [regionId]`, `archivecheck` and `archiveload` operate on the group archive v2; `/starbeam sbm-save`, `sbm-verify`, `sbm-load` and `sbm-info` operate on `.sbm` v2. In region mode the paths are `plugins/Starbeam/starmap/regions/<id>/domain.sbm` and `plugins/Starbeam/group-archive/regions/<id>/latest.tsv`.

### Runtime and deferred coalescing

- **Single writer**: each region has one worker and one bounded queue. The worker processes batches serially and, after completing the synchronous `apply`, atomically publishes a new revision and epoch; queries use revision and epoch to decide whether an answer is fresh.
- **Old and new revisions**: `acceptedRevision` is the latest accepted version and `appliedRevision` the settled one; when the two agree and the status is `RUNNING`, the region is quiescent.
- **Event bridge**: when an event arrives, only its world coordinates are added to the pending set. While the region is quiescent, the next tick reads the real world and submits a diff only for coordinates whose classification flipped; during backlog or rebuild, positions remain in `SyncCoalescer`, new events for the same coordinate are merged, and once the region is quiescent again the final world is read once and one final diff is submitted. This way a diff is never taken against a lagging StarMap, and a place-then-break change is never lost.
- **`runtime.coalesce-window-ms`**: 250 ms by default, a soft window and diagnostic threshold. Overrunning the window logs a single warning and increments `slowEpisodes`; it does not drop positions or force a stale diff. Setting it to 0 disables the warning and metric.
- **Backoff**: deferred flushes are scheduled by `FlushPolicy` with a minimum delay of 1 tick and a 1→2→5→10 tick backoff, avoiding recursion within the same tick.
- **Retry and discard**: rejected submissions, for example `OVERLOADED` or a region not yet ready, stay pending and are retried on following ticks. Pending entries are discarded only when the region is unloaded or fails terminally.
- **Monitoring**: `/starbeam runtime` shows the worker's accepted/applied values, queue and status, plus the bridge's pending peak, coalesced, deferred, rejected and retried statistics; use it for high-frequency monitoring. `/starbeam status` and `regions` return snapshots when the worker is busy and defer engine statistics until quiescent; they do not grab the engine lock. `/starbeam audit` and `auditdeep` run asynchronously.

### Common commands

| Task | Command | Description |
|---|---|---|
| Status and troubleshooting | `/starbeam status` | Current active-region status with last batch and last build; while the worker is busy, engine statistics show a busy snapshot |
| | `/starbeam groups [limit]` | Group list for the active region: SEALED/OPEN, id, size, sample coordinate |
| | `/starbeam at <x> <y> <z>` | Point query: Current/Pending, A/barrier, six-direction mask, group id/size, `firstCell` |
| | `/starbeam audit` / `auditdeep` | Run asynchronously; `audit` checks invariants, `auditdeep` additionally cross-checks against a BFS oracle |
| | `/starbeam runtime [pause\|resume]` | View worker and coalescing statistics; pause or resume the worker, for troubleshooting and stress testing |
| | `/starbeam api [x y z]` | Exercise the public API service; optionally query a coordinate |
| | `/starbeam bench [side] [cycles]` | Asynchronous engine benchmark; results are written to the log |
| | `/starbeam reload` | Reload the baseline of all loaded regions; new epoch, queries are PENDING during it |
| Testing and building structures | `/starbeam set <x> <y> <z> <material>` / `break <x> <y> <z>` | Modify blocks through the edit path and synchronise the algorithm |
| | `/starbeam build <room5\|room9\|two\|s1\|clear>` | Build or clear a demo structure in the test area |
| | `/starbeam selftest` | 8-step self-test; requires the test area to lie in a loaded region with baseline A=0 and groups=0 |
| Regions and StarMaps | `/starbeam regions` / `region list` | All bindings: LOADED/UNLOADED, bounds and sizes, rev/epoch/A/groups, owner/island |
| | `/starbeam region info <id>` | Single-region bounds, status, owner and island |
| | `/starbeam region load <id>` / `unload <id>` | Load: warm load or world scan; unload: save archives and release memory |
| | `/starbeam region reload <id>` / `loadall` / `unloadall` | Rescan one region, bulk load, bulk unload |
| | `/starbeam region create <id> <ox> <oy> <oz> <sx> <sy> <sz> [owner]` / `remove <id>` | Add or remove an explicit binding at runtime; `create` validates overlap and rolls back |
| Visualisation and audit | `/starbeam viz [radius] [seconds] [ghost]` / `viz stop` | White `END_ROD` at the centre of each A cell, refreshed every 3 seconds; `ghost` marks ghost air with red dots |
| | `/starbeam glass [radius]` / `glass <x> <y> <z> [radius]` | Independent flood-fill audit of the glass-room interior against the A groups |
| Policy and takeover | `/starbeam oracle [status\|stats\|demo on\|demo off\|clear]` | Takeover-mode status, built-in acceptance oracle, clearing |
| | `/starbeam notify <x> <y> <z>` | Diagnostics: send an already-changed block through one event-sync classification |
| Performance | `/starbeam perf [report\|status\|csv\|reset\|on\|off\|track <player>]` | Per-edit placement and break tracking, export and reset |
| Archive | `/starbeam save [id]` / `archivecheck [id]` / `archiveload [id]` | Group archive save, check and load; without an id, save or check all loaded regions; load uses the current active region |
| | `/starbeam sbm-save [id]` / `sbm-verify [id]` / `sbm-load [id]` / `sbm-info [id]` | `.sbm` save, verify, load and metadata |
| Other | `/starbeam island` | BentoBox availability and current island information |
| | `/starbeam help` | Localised help |

Permission: `starbeam.admin`, granted to OPs and the console by default. Regular players do not need commands. `set`, `break`, `build`, `clear` and `selftest` are only for the test area.

### Current behaviour of diagnostic commands

- `/starbeam status` and `/starbeam regions` do not block the main thread waiting for the engine lock while the worker is busy. Engine statistics are shown as busy together with the last completed snapshot of A and group count; call again once the region is quiescent to see full statistics.
- `/starbeam audit` and `/starbeam auditdeep` run on an asynchronous thread and deliver results back on the main thread to the command sender. Auditing a large group may take seconds; the command does not return results immediately.
- `/starbeam runtime` does not take the engine lock and is suitable for high-frequency polling during replays, coalescing or stress tests.
- After `/starbeam runtime pause` pauses the worker, events and notifications still enter pending and coalesce; `resume` wakes the worker immediately to retry and submits one final diff after recovery. This is a troubleshooting and stress-testing tool; keep the worker running during normal production operation.

### Group visualisation and glass-room audit

**`/starbeam viz`**

```text
/starbeam viz [radius] [seconds] [ghost]     # 默认 radius=24, seconds=30
/starbeam viz stop
```

- For every online administrator with the `starbeam.admin` permission, collect A cells within their radius across all loaded regions; every 3 seconds spawn 1 white stable `END_ROD` particle at each block centre `(x+0.5, y+0.5, z+0.5)` with parameters `count=1, offset=0, speed=0`, sent only to that administrator.
- White dots mark A air; an air cell without a white dot is not in A. `ghost` mode displays red `REDSTONE` at ghost-air positions that are physically enclosed but not in A. A cells of an OPEN group still show white dots; use `/starbeam groups` or `/starbeam at` to see the group state.
- The default radius is 24 and the duration 30 seconds; radius is capped at 32 and duration at 120 seconds; a single administrator sees at most 20,000 cells. Visualisation only sends client particles and does not modify the world or the StarMap.

**`/starbeam glass`**

```text
/starbeam glass [radius]                       # 以当前活动区域中心为圆心，默认 48
/starbeam glass <x> <y> <z> [radius]
```

It does not rely on the star-closure definition: take the glass bounding box and expand it by 3 cells, run a 6-neighbour flood fill over PASSABLE cells from the boundary; cells that cannot be reached form the physically enclosed interior, which is then compared cell by cell against the A set. The output includes:

- `physical interior`, with the counts of AIR and other passable interior blocks;
- `enclosedA`, `enclosedGhostAir/Other` ghost air, and `A-not-flood-enclosed`, i.e. A cells that physically connect to the outside, usually belonging to OPEN groups;
- the A count and sample coordinates of each group inside the glass bounding box, and the final `verdict` line.

A rectangular glass bounding box includes ordinary air outside the shape; `nonA` of `bbox` is for reference only, and the conclusion is based on flood-enclosed.

### Per-edit performance tracking

```yaml
diagnostics:
  track-player: Tenfrend_b      # 空为关闭
  track-log-every: 25
  track-slow-sync-ms: 5.0
  track-slow-engine-ms: 25.0
```

- For each `BlockPlaceEvent` and `BlockBreakEvent` of the target player, record: `op=PLACE/BREAK`, coordinate, material, `sync_ms`, `engine_ms`, `batchToggles`, A, groups, batch type, and engine counters such as `splits`, `merges`, `floodRuns`, `floodVisitedCells`, `floodVisitedPages`, `pagesRebuilt`, `bDirtyGroups`, `fastNegated`, `fastNegationMisses`, `owner*`, `scanNanos`, `mutateNanos`. `sync_ms` is the main-thread time for classification, comparison and submission, including tracking and logging overhead; `engine_ms` is `BatchResult.nanos` in the worker amortised over the tracked changes of the batch. A same-class replacement has an engine time of 0.
- Commands: `/starbeam perf report` shows rolling p50/p90/p95/p99/max, mean, slow-point count and the 8 slowest records; `/starbeam perf csv` writes `plugins/Starbeam/perf/placements-<player>.csv`; there are also `reset`, `on|off` and `track <player>`.
- Both tracking and `debug.log-batches` add main-thread overhead. When evaluating production performance, disable logging and tracking first, or measure them separately.
- Live records: the first-round smoke run is in [live-smoke/REPORT.md](benchmark-suite/results/v1.1/live-smoke/REPORT.md); the second-round high-load stress run is in [stress-live/REPORT.md](benchmark-suite/results/v1.1/stress-live/REPORT.md), whose numbers are final. Engine-side data is in [ROUND2_PERF_SUMMARY.md](benchmark-suite/results/v1.1/ROUND2_PERF_SUMMARY.en.md).

### Takeover mode

- After a `BlockStateOracle` is registered, Starbeam hands every classification to the oracle: event batches, `notifyBlockChanged(s)`, `/starbeam set`, and baseline and resync world scans all call `classify(World, int, int, int, Material)`.
- It returns `BARRIER` or `PASSABLE`, or may return `null` to fall through to the next oracle or the local policy. The result is compared with the current StarMap: if the same, there is zero engine update; if different, only that coordinate's transition is submitted.
- Registration and unregistration: the `/starbeam oracle` command shows status and runs the demo; in code use `StarbeamAPI.registerBlockStateOracle`. After the oracle set changes, all loaded regions are rescanned on the next main-thread tick.
- Oracles are called on the main thread, including during full baseline scans, and must be fast, non-blocking and do no IO. Exceptions or `null` returns are logged with rate limiting and fall back. Statistics are available via `/starbeam oracle stats`.
- During takeover the policy is tagged `...+takeover`, and `sbm-load` and `archiveload` are disabled, requiring a fresh world scan; `save`, `sbm-verify` and `archivecheck` work normally. After the last oracle is unregistered, the local policy is restored and local archives become usable again.
- Built-in acceptance: `/starbeam oracle demo on` treats only STONE as BARRIER and everything else as PASSABLE; `/starbeam oracle demo off` or `clear` restores the local policy.

### Memory and performance advice

- **Load on demand**: by default `preload:false`, so only active islands are loaded. Use `preload-owners` to preload specified island owners at startup; unload long-unused regions with `/starbeam region unload <id>` or the API, which first saves `.sbm` and the group archive and then releases the map, A index, block structures, groups and worker.
- **Control region size**: the closer a region fits the actual build, the smaller the baseline scan, A set and page count. `auto-size` only needs to cover the protection range; there is no need to use 1024³ as the default.
- **Cold start**: the baseline scan runs synchronously on the main thread and needs chunks loaded. Large regions cause a startup stall and may trigger Paper watchdog warnings. Test on the real save before going live; you can also pre-generate with Chunky or keep chunks resident. `.sbm` warm load reduces repeated scanning, but the first build still pays the scan cost.
- **Memory**: in the old 1024³ placement of `TwoLevelBench`, a 200³ shell uses about 161 MB of heap after `System.gc()`; this is an order-of-magnitude reference, not a footprint measurement. The theoretical upper bound for a dense 1024³ set of pages is about 9 GiB, and block structures add further overhead; actual capacity depends on the heap and the shape. Leave `-Xmx` room for the world, chunks and other plugins.
- **Queue and coalescing**: `runtime.queue-capacity` defaults to 1024. Under sustained large-scale changes the worker builds a backlog, and the event bridge keeps and coalesces pending positions; the watchdog is not disturbed, but queries answer according to the published revision. Use `/starbeam runtime` for stress tests or monitoring and avoid high-frequency `/starbeam status`.
- **Diagnostic overhead**: in production you can disable `debug.log-batches` and `diagnostics.track-player`, and keep `debug.auto-audit` for a test server or enable it as needed. `/starbeam audit`, `auditdeep`, `bench` and `glass` are diagnostic tools and not on the normal edit path.
- **Partitioning**: multiple regions can run in parallel; a single region is serial inside. Very large buildings can be split into mutually disconnected regions, but connected space crossing a region boundary will not be merged into the same group.
- **Headless measurements**: in-engine algorithmic time and Paper live time are not the same measurement. Live runs include building rooms, events, scheduling, waiting and ticks; end-to-end waits for most small shapes are a few milliseconds to tens of milliseconds. See [SCENARIOS.md](benchmark-suite/results/v1.1/SCENARIOS.en.md) §6 and [DEGRADATION.md](benchmark-suite/results/v1.1/DEGRADATION.en.md).

### Troubleshooting and FAQ

| Symptom | Cause and handling |
|---|---|
| `PENDING(REGION_NOT_LOADED)` | The coordinate's region is UNLOADED. Run `/starbeam region load <id>` or have external logic call `loadRegion`. UNLOADED regions skip events and are rebuilt from the real world when loaded. |
| `UNAVAILABLE(OUT_OF_DOMAIN)` | The coordinate is outside every bound region, or the world does not match. Check the region bounds and `domain.world`. |
| `PENDING(BASELINE_NOT_READY / RESYNC_REQUIRED / STALE_REVISION / TIMEOUT)` | The region is loading, rescanning, synchronising or lagging. Wait until `/starbeam runtime` shows quiescent and retry; `awaitCurrent` returns PENDING on timeout. Do not treat PENDING as safe. |
| Startup prints `Starbeam FATAL...` and the server shuts down | The region layout is invalid: an island map does not cover its protection range, or regions overlap. Adjust `regions.size-x/z`, `auto-size`, BentoBox spacing or the protection range according to the regions and required sizes in the log. |
| Startup is very slow or a watchdog thread dump appears | A cold scan of a large region runs on the main thread. Reduce `regions.size-x/z`, use `preload-owners` to load only active islands, pre-generate chunks, or enable `.sbm` warm load. |
| `/starbeam status` shows `engine: busy` | The worker is processing a backlog or replay; this is the non-blocking diagnostic behaviour. Wait until quiescent and check again, or use `/starbeam runtime` to watch progress. |
| No immediate reply after `/starbeam audit` | `audit` and `auditdeep` run asynchronously; large groups may take seconds, and the result is sent on the main thread once complete. |
| `selftest` reports all FAIL or no region | `selftest` requires the test area to lie in a loaded region with baseline A=0 and groups=0 at the start. Clear the test area and reload or restart, or temporarily add an explicit test region. Do not treat this as an engine fault. |
| `sbm warm-load rejected ... PolicyMismatchException` | The policy, mode, size, world or origin does not match the archive. The system then automatically scans the world; to reuse the old archive, restore the original policy, size and origin. |
| `sbm-load` or `archiveload` is disabled in takeover mode | Takeover requires a fresh world scan. Use `/starbeam region reload`, or `unload` then `load`; after the last oracle is unregistered, the local policy and archive loading are restored. |
| Glass or interior was changed but nothing changed | Check `policy.mode` and `barrier-list`; check whether the coordinate is inside the region bounds; check whether it falls in an explicit region or another island map; in takeover mode check the oracle's return value. |
| A glass room looks sealed but shows OPEN | Star closure is defined by six-direction line of sight. Use `/starbeam at` to inspect the mask and group, `/starbeam groups` for group state, and `/starbeam glass` for differences between the physically enclosed interior and the A coverage. |
| `slowEpisodes` warnings appear or pending grows during use | The event bridge retains and coalesces positions during backlog and submits one final diff after recovery; the warning does not mean positions were lost. Use `/starbeam runtime` to see pending peak, queue and the accepted/applied gap, and shrink regions or lower the change rate as needed. |
| High memory use or many islands | `preload:false` by default; unload unused regions; shrink regions; schedule loading by online activity or access. |
| Archives fail to load, or a group-archive format error appears after upgrading | Group archive v1 is not read by 1.1. Back up and let Starbeam rebuild from `.sbm` or the world; keep the config's world, origin, size and policy consistent with the archives. |
| Need to see whether performance changed | Use `diagnostics.track-player` with `/starbeam perf report` and `csv`; look first at p95/p99/max, slow-point coordinates, A/groups and batch toggles; also run a control with tracking and batch logging both disabled. |

### Languages

- Language precedence: environment variable `STARBEAM_LANG` > JVM argument `-Dstarbeam.lang` > config `language`; default `zh-CN`. Accepted values include `zh-CN`, `zh_CN`, `zh-Hans`, `zh-TW`, `zh_TW`, `zh-Hant`, `en`, `en-US`.
- Three built-in presets: `zh-CN`, `zh-TW`, `en`; on first start they are copied to `plugins/Starbeam/lang/`, can be edited directly to override, and take effect after a restart. Missing keys fall back to English, then to the key name.
- Localised scope: command help, usage, replies and errors; region lifecycle and fatal layout messages; visualisation and performance command messages; startup ready and fatal logs. Low-level debug, benchmark, `selftest`, `audit`, `perf report` and `glass` technical fields remain in English.
- Adding a language: copy `en.yml` to `plugins/Starbeam/lang/<code>.yml` and translate it; the code mapping must also be added to `Messages.normalize`. See [MAINTAINING.md](MAINTAINING.en.md).

### Headless host

`starbeam-standalone` does not depend on Paper or Minecraft types. It uses the same `starbeam-engine`, `starbeam-core` and `starbeam-bridge`, plus a pure-Java virtual world, clock and scenario shell. It reproduces the Paper-side semantics of quiescence, pause and resume, deferred retry, pending coalescing, `.sbm` and the group archive.

```powershell
java -jar dist\Starbeam-1.1-standalone.jar smoke
java -jar dist\Starbeam-1.1-standalone.jar bench --out bench.csv
java -jar dist\Starbeam-1.1-standalone.jar geometries --out geometries.csv
java -jar dist\Starbeam-1.1-standalone.jar extreme
java -jar dist\Starbeam-1.1-standalone.jar serve --grid 64 --regions 2,1,2
java -jar dist\Starbeam-1.1-standalone.jar run starbeam-standalone\examples\scenario.txt
```

- `smoke` runs the built-in self-check; `bench` measures the small room and the large room; `geometries` runs the 17 standard geometries; `extreme` runs the R512 torus, available only in standalone; `serve` enters the interactive scenario shell; `run` executes a script.
- R512 torus: 1024³ domain, outer radius 512, centreline 495, cross-section 16, A=2,506,256. Open-world thin-shell baseline end-to-end 1,216 ms, solid-rock control 38,153 ms; cutting both cross-sections 269.2 ms, restoring 28.4 ms. See [starbeam-standalone/README.md](starbeam-standalone/README.md) and `starbeam-standalone/results/r512-*.md`.
- 17-shape `build_batch` end-to-end: `shell64` 1,268 ms, `shell128` 3,550 ms, `shell200` 13,483 ms. These numbers are not the same measurement as Paper live runs or engine probes.

---

## For developers

### Architecture overview

```text
Bukkit / CoreProtect 事件 ──> StarbeamListener + SyncCoalescer（pending 坐标，同坐标合并）
                                  │ 仅对 quiescent 区域读真实世界并 diff
                                  ▼
                        RegionService.syncWorldLocations
                  读世界材质 → 分类（本地 policy 或 BlockStateOracle）
                                  → 与 BinaryStarMap 比较 → 只提交 diff
                                  ▼
                       StarbeamRuntime（每区域一个单写者 worker + 有界队列）
                                  ▼
                       SealEngine.applyChanges
                        ① A−：摘格 → 单格快否定 26 邻域见证 → 命中则结束
                              未命中 → 受影响页重分区 → 块图 flood，早停或按块重指 owner
                        ② A+：页内增量 block 并查集 → 新块建群/并入/合并 → 块列表拼接
                        ③ B 缓存失效并返回 bDirtyGroups
                                  │ 原子发布新 revision / epoch
                                  ▼
                       StarbeamAPI.query / awaitCurrent（新鲜度门 + 惰性精确 isOpen）
```

- The `starbeam-engine` engine does not depend on Paper: `BinaryStarMap`, `AIndex`, `PageBlocks`, `PageTopology`, `SealEngine`, archive, runtime, bench. The current SHA256 of `SealEngine.java` is `31E585687CEB82BD69CDE2E840C839E3CF665F5AB06F458DFB472CE5CC91D206`.
- The shared bridge `starbeam-bridge` provides `SyncCoalescer`, `FlushPolicy` and `WorldKey`, shared by `starbeam-paper` and `starbeam-standalone`. The Paper plugin shades this module.
- `starbeam-paper` handles the world, events, BentoBox, CoreProtect, configuration, regions, API, visualisation, audits, tracking, commands and localisation; each region has its own `RegionService`.
- `starbeam-standalone` handles the virtual world, standalone regions, the event bridge and scenario shell, benchmarks and the geometry catalogue; it does not include Paper-specific commands, permissions, particles, i18n or real chunk loading.
- The final engine uses a block-graph flood for large-group deletions and an exact cell-by-cell BFS for small groups of fewer than 512 cells; the `SplitStrategy`, `STREAM` and `PARALLEL` result-collection paths of the engine-opt comparison branch remain in the experimental record and did not enter the final engine. Fast negation can be disabled with `-Dstarbeam.engine.fastNegation=false`; `TINY_GROUP_CELLS` can be overridden with `-Dstarbeam.engine.tinyGroupCells=N`, default 512.

For a more detailed module map, invariants and change guide see [MAINTAINING.md](MAINTAINING.en.md); for the algorithm derivation and measurements see [docs/12-round2-algorithms.md](docs/12-round2-algorithms.en.md); for the sources of the performance numbers see [docs/starbeam-performance-origins.md](docs/starbeam-performance-origins.en.md).

### Getting the service and querying

```java
import dev.starbeam.paper.api.*;
import org.bukkit.Location;

StarbeamAPI starbeam = StarbeamAPI.get();     // 或 Bukkit.getServicesManager().load(StarbeamAPI.class)
if (starbeam == null) return;

SealQueryResult r = starbeam.query(player.getLocation());
switch (r.verdict()) {
    case SEALED -> { /* 气密 */ }
    case OPEN -> { /* 漏气；可读取 r.reason() */ }
    case PENDING -> { /* 未就绪或同步中，不能当作 SEALED */ }
    case UNAVAILABLE -> { /* 区域外或不可用 */ }
}
boolean sealed = starbeam.isSealed(block.getLocation()); // 仅 fresh SEALED 为 true
```

- `query` can be called from any thread; it reads the published state and applies revision, epoch and policy freshness gates.
- `awaitCurrent(Location, timeoutMs)` blocks until a fresh answer is available or the timeout expires; it must not be called on the main thread, and returns `PENDING(TIMEOUT)` on timeout. It suits asynchronous access control, scoreboards or tasks.
- `notifyBlockChanged(Location)` and `notifyBlocksChanged(Collection<Location>)` are for external plugins that modify the world outside Bukkit events: change the world first, then notify; the next main-thread tick reads the real blocks and submits, idempotently, and the methods may be called from any thread. Notifications join the event bridge's pending set and coalesce with later events during backlog.
- `requestResync()` triggers a full rescan of loaded regions and produces a new epoch; queries are PENDING during it, and pending positions continue to be diffed once the rescan finishes and the region is quiescent again.

### Query, group and region API quick reference

| Method | Returns | Description |
|---|---|---|
| `query(Location)` / `query(World,int,int,int)` | `SealQueryResult` | Routed by coordinate; outside a region `UNAVAILABLE/OUT_OF_DOMAIN`; not loaded `PENDING/REGION_NOT_LOADED` |
| `verdict(Location)` / `isSealed(Location)` | `SealVerdict` / `boolean` | Convenience checks; PENDING and UNAVAILABLE are never SEALED |
| `groupAt(Location)` | `Optional<GroupInfo>` | The group; a non-A cell also returns it if it touches only one group |
| `groups()` | `List<GroupInfo>` | Groups of all quiescent regions; `GroupInfo` fields are `regionId, id, verdict, size` |
| `regions()` | `List<RegionInfo>` | All bindings, including UNLOADED; fields: `id, world, originX/Y/Z, sizeX/Y/Z, owner, islandId, loaded, status, revision, epoch, groupCount, airCount`, plus `contains(x,y,z)` |
| `regionAt(Location)` | `Optional<RegionInfo>` | Look up by coordinate ownership, independent of load state |
| `regionsOwnedBy(UUID)` | `List<RegionInfo>` | Look up by island-owner binding |
| `loadRegion(id)` / `unloadRegion(id)` | `RegionInfo` | Load: warm load or world scan; unload: save archives and release memory |
| `revision()` / `epoch()` / `status()` | `long / long / String` | Runtime state of the currently active region |
| `awaitCurrent(Location, timeoutMs)` | `SealQueryResult` | Blocks off the main thread until fresh |
| `registerBlockStateOracle` / `unregisterBlockStateOracle` / `blockStateOracles` / `isTakeoverMode` | Takeover-mode management | See below |
| `notifyBlockChanged(s)` / `requestResync()` | `void` | External-change notification and full rescan |

`SealQueryResult` fields: `verdict`, `reason`, `revision`, `epoch`, `observedRevision`, `requiredRevision`, `groupId`, `groupSize`, `a`, `barrier`, `columnHitMask` (+X=1, -X=2, +Y=4, -Y=8, +Z=16, -Z=32), `allSixHit`, `groupsTouching`. `groupsTouching` gives the ids of groups touched by a non-A passable cell; it is an empty array for A, PENDING and UNAVAILABLE. Internally, the engine's `SealQueryResult.Current` identifies a group by an opaque representative cell, `firstCell`; the public API does not promise a stable position.

Common `PENDING` reasons: `STALE_REVISION`, `BASELINE_NOT_READY`, `RESYNC_REQUIRED`, `REGION_NOT_LOADED`, `TIMEOUT`. Common `UNAVAILABLE` reasons: `OUT_OF_DOMAIN`, `WRONG_WORLD`, `INVALID_LOCATION`, `ENGINE_FAILED`, `ENGINE_CLOSED`. `TOPOLOGY_PENDING` and `BOUNDARY_PENDING` are not enabled yet; the engine's `isOpen` is lazy and exact, and during backlog or before settling it still returns existing reasons such as `STALE_REVISION`.

No `PENDING` or `UNAVAILABLE` is a safe verdict. Access control should deny or delay, wait until fresh and then decide, and never make a safety decision from a cache of an old revision. While the region is quiescent, the engine's `isOpen` always returns an exact SEALED/OPEN.

### Takeover mode API

```java
@FunctionalInterface
public interface BlockStateOracle {
    BlockClassification classify(World world, int x, int y, int z, Material material);
    default int priority() { return 0; }
}
public enum BlockClassification { PASSABLE, BARRIER }
```

```java
BlockStateOracle shellOracle = (world, x, y, z, material) ->
        myCapsule.isShell(x, y, z) ? BlockClassification.BARRIER : BlockClassification.PASSABLE;

starbeam.registerBlockStateOracle(shellOracle);         // 或 registerBlockStateOracle(shellOracle, priority)
starbeam.unregisterBlockStateOracle(shellOracle);       // 最后一个移除后恢复本地 policy
List<BlockStateOracle> active = starbeam.blockStateOracles();
boolean takeover = starbeam.isTakeoverMode();
```

- After registration the oracle takes over classification: event batches, `notifyBlockChanged(s)`, `/starbeam set`, and baseline and resync scans all call `classify`. After registration or unregistration changes the effective set, all loaded regions are rescanned on the next main-thread tick.
- Called on the main thread; it must be fast and non-blocking. A `null` return or an exception is logged and falls back to the next oracle or the local policy; statistics `calls/deferred/errors/oracleMs` are logged with rate limiting.
- The result is used for classification only. If it equals the current StarMap state, the engine is not updated, which suits “interior decoration is not tracked”; if different, only that coordinate's transition is submitted.
- During takeover the policy is `<local>+takeover`, and `sbm-load` and `archiveload` are disabled; `save`, `sbm-verify` and `archivecheck` work normally. Old archives will not be misused during takeover.
- In multi-region deployments the oracle is plugin-level and decides regions or islands itself from `world + x/y/z`; an oracle change rescans all loaded regions.
- Administrative acceptance: `/starbeam oracle demo on|off|clear|status|stats`; `/starbeam notify` can send already-changed coordinates through event sync for diagnostics.

### Integration boundaries

- A region is an axis-aligned world-coordinate box; connected space crossing a region boundary will not be merged into the same group. Put a building inside one region, or enlarge or merge regions.
- Starbeam does not create or modify world blocks; `/starbeam set`, `break` and `build` are administrative testing tools.
- BentoBox lifecycle: `CREATED` creates a binding and loads on demand; `RESETTED` and `RANGE_CHANGE` rebuild and validate; `DELETED` and `UNREGISTERED` save, unload and remove; old records with `deleted=true` are skipped.
- The CoreProtect bridge uses asynchronous pre-log events only as coordinate triggers and reads the real world on the next tick; cancellation and ordering issues are absorbed by idempotent synchronisation.
- Modifying the world directly from outside: change the world first, then call `notifyBlockChanged(s)`; when a region is UNLOADED, the world scan on load fills the gap.
- `starbeam-core`, `starbeam-seal` and `starbeam-reference` are early contracts and reference implementations; the current engine, bridge and hosts live in `starbeam-engine`, `starbeam-bridge`, `starbeam-paper` and `starbeam-standalone`.

### Modules, build and tests

The repository has 8 Maven modules in total: `starbeam-core`, `starbeam-seal`, `starbeam-reference`, `starbeam-engine`, `starbeam-bridge`, `starbeam-standalone`, `starbeam-paper`, `starbeam-platform`.

```powershell
mvn -o test                          # 213 tests：core 9 + reference 12 + engine 107 + bridge 20 + standalone 20 + paper 12 + platform 33
mvn -o -q clean package              # clean build；产物在 starbeam-paper/target 与 starbeam-standalone/target
```

- All tests pass, with surefire 0 failures and 0 errors. Standalone smoke 38/38; the 17 geometries and R512 were re-run with the final engine.
- Final build: Paper plugin [dist/Starbeam-1.1.jar](dist/Starbeam-1.1.jar) 422,399 B, SHA256 `68C26293018AEC5240709F4DAACE26B4DF84FEE5ED94EFACCAA2B2F3D39DFB8D`; standalone [dist/Starbeam-1.1-standalone.jar](dist/Starbeam-1.1-standalone.jar) 381,733 B, SHA256 `C85D464C5EEBAF8449BE631A9711D4A0642B6304D445EDB744264A9C5E909747`. Each `target/` and `dist/` copy comes from the same source; build timestamps may produce different hashes.
- Dependencies: compiled with Java 17; Paper 1.20.1 API; optional BentoBox 2.4.0 and CoreProtect 25.0, `provided` at compile time and not shaded. Maven resolves dependencies from the PaperMC, CodeMC and PlayPro repositories; the repository does not include third-party jars, so the first build needs network access to download dependencies, after which `mvn -o` works.
- Local test server: Paper 1.20.1-196 with Java 17, start example `java -Xms1G -Xmx2G -jar paper-1.20.1-196.jar nogui`, working directory is the server directory. The RCON tool `tools/rcon.py` reads credentials from the environment variables `STARBEAM_RCON_HOST`, `STARBEAM_RCON_PORT` and `STARBEAM_RCON_PASSWORD`.

### Benchmarks and validation

```powershell
# 引擎 200³ 壳基准（独立 JVM）
java -Xmx2G -cp 'starbeam-engine/target/classes;starbeam-core/target/classes' dev.starbeam.engine.bench.EngineBench 200 3
# 19 形状 + 并群逐格基准
java -Xmx3G -cp 'starbeam-engine/target/classes;starbeam-core/target/classes' dev.starbeam.engine.bench.ShapeBench benchmarks/shape-bench.csv
# 无服务端宿主
java -jar dist\Starbeam-1.1-standalone.jar smoke
java -jar dist\Starbeam-1.1-standalone.jar geometries
java -jar dist\Starbeam-1.1-standalone.jar extreme
```

- Latest summary: [ROUND2_PERF_SUMMARY.md](benchmark-suite/results/v1.1/ROUND2_PERF_SUMMARY.en.md); full report: [ROUND2_BENCH.md](benchmark-suite/results/v1.1/ROUND2_BENCH.en.md); scenarios: [SCENARIOS.md](benchmark-suite/results/v1.1/SCENARIOS.en.md); limits: [DEGRADATION.md](benchmark-suite/results/v1.1/DEGRADATION.en.md).
- First-round engine data is kept in [PERF.md](benchmark-suite/results/v1.1/PERF.en.md); its placement differs from the second round, so the absolute numbers of the two cannot be subtracted directly. The second-round official placement follows `Geometry.java`, with `shell200` using a 208³ domain and 2,197 pages. Geometry probes are in [PAGE_TOPOLOGY.md](benchmark-suite/results/v1.1/PAGE_TOPOLOGY.en.md).
- Second-round full run: 247.9 s, 21,066 performance records, 517,100 block-by-block steps, 3,753 checkpoints; `verify()` passed all 833 calls, the engine oracle agreed in all 138 calls, the independent oracle agreed in all 3,746 calls, 0 failures.
- Paper live: the first-round smoke run is in [live-smoke/REPORT.md](benchmark-suite/results/v1.1/live-smoke/REPORT.md); the second-round high-load stress run is in [stress-live/REPORT.md](benchmark-suite/results/v1.1/stress-live/REPORT.md), whose numbers are final.
- The mod minimal-cap matrix is in [kernel-mincap-all/REPORT.md](benchmark-suite/results/kernel-mincap-all/REPORT.md). The mods' full-room first scan and a single Starbeam edit are not the same program and serve only as an order-of-magnitude comparison.

### Documentation and maintenance entry points

| What you want to know | Read here |
|---|---|
| Current-version quick reference, full benchmarks and limits | [ROUND2_PERF_SUMMARY.md](benchmark-suite/results/v1.1/ROUND2_PERF_SUMMARY.en.md), [ROUND2_BENCH.md](benchmark-suite/results/v1.1/ROUND2_BENCH.en.md), [SCENARIOS.md](benchmark-suite/results/v1.1/SCENARIOS.en.md), [DEGRADATION.md](benchmark-suite/results/v1.1/DEGRADATION.en.md) |
| Current architecture and decisions | [docs/10-v1.1-architecture.md](docs/10-v1.1-architecture.en.md), [ADR-010](docs/adr/ADR-010-tree-free-flood-v1.1.en.md) |
| Second-round algorithms: two-level ownership, block-graph flooding, fast negation, incremental A+ updates | [docs/12-round2-algorithms.md](docs/12-round2-algorithms.en.md) |
| Why it is fast and where the cost limits are | [docs/starbeam-performance-origins.md](docs/starbeam-performance-origins.en.md) |
| Migration, compatibility and uncovered items | [docs/11-v1.1-migration-and-plan.md](docs/11-v1.1-migration-and-plan.en.md) |
| Implementation record, invariants, maintenance and releases | [IMPLEMENTATION.md](IMPLEMENTATION.en.md), [MAINTAINING.md](MAINTAINING.en.md) |
| Version changes and upgrade notes | [CHANGELOG.md](CHANGELOG.en.md) |
| Mod source audit | [docs/space-mod-algorithm-audit.md](docs/space-mod-algorithm-audit.en.md) |
| 1.0-era historical records | [SHAPE_BENCH.md](SHAPE_BENCH.en.md), [GLASS_HOUSE_AUDIT.md](GLASS_HOUSE_AUDIT.en.md), [benchmarks/](benchmarks/README.md) |
| Contributing, security, third-party licences | [CONTRIBUTING.md](CONTRIBUTING.md), [SECURITY.md](SECURITY.md), [THIRD_PARTY_NOTICES.md](THIRD_PARTY_NOTICES.md) |
| Product home page | [README.md](README.en.md) |

Before changing `SealEngine`, `PageBlocks`, `AIndex` or `PageTopology`, read the invariants and module map in [MAINTAINING.md](MAINTAINING.en.md) first, and protect correctness and performance with `verify()`, `oraclePartition()`, the independent oracle and the final benchmarks. Land a feature change in the order “configuration and policy identity → regions and loading → events and coalescing → archives → commands and API → trilingual messages → documentation and CHANGELOG”.
