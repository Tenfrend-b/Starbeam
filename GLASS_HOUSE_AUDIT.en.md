[简体中文](GLASS_HOUSE_AUDIT.md) | **English**

# Glass House Sealing Backend Audit and Per-Operation Performance Analysis (Jupiter / Tenfrend_b)

> **Status: 1.0 real-server historical data (2026-12-20; the tree-implementation era).** The audit's A/group/SEALED semantics are unchanged in 1.1, but 1.1 has removed the tree and switched to the 16³ page component graph/flood, group archive v2, and API root/anchor removal; the tree/root/anchor/old performance numbers in this document are the 1.0 baseline, not 1.1 results. 1.1 has not yet been fully re-run on Jupiter; for 1.1 evidence see [PAGE_TOPOLOGY.md](benchmark-suite/results/v1.1/PAGE_TOPOLOGY.en.md) and [PERF.md](benchmark-suite/results/v1.1/PERF.en.md) (both now committed in this repository).

Data source: real Jupiter server, `bskyblock_world`, Tenfrend_b island; `regions.mode: islands`, 192×256×192 region `[-96..95, -48..207, 704..895]`, `policy.mode: barrier-list`, `barrier-list: [GLASS]`.  
Map state at audit time: `A=2243, groups=3`; 1693 glass blocks, glass bounding box `[-37..4, 78..91, 773..793]`.  
Raw performance data: [glass-house-placements.csv](benchmarks/glass-house-placements.csv), [glass-house-batches.csv](benchmarks/glass-house-batches.csv). At test completion there were **2116 placement events in total** (the last 2048 in the CSV ring buffer), and **2474 event batches that produced barrier/passable transitions** (including removals, etc.).

## 1. Glass House Interior Air Audit (independent flood fill vs A groups)

Audit command: `/starbeam glass 48`. The algorithm does not rely on StarMap's star-closure definition; instead:

1. In a box formed by expanding the glass bounding box by 3 cells, run a 6-neighbourhood flood fill over PASSABLE cells starting from the boundary (under `barrier-list [GLASS]`, only GLASS is a barrier; all other blocks and air are passable);
2. PASSABLE cells unreachable by the flood fill = **physically enclosed interior**;
3. Compare cell by cell with the engine's A set; also report three categories: physically interior but non-A (ghost air), non-A air inside the glass bounding box, and A that is not physically enclosed.

### Results

| Item | Count | Notes |
|---|---:|---|
| GLASS barrier blocks | 1,693 | bounding box `[-37..4, 78..91, 773..793]` |
| Physically enclosed interior (flood-enclosed passable) | **2,227** | of which actual `AIR` **2,204**, other PASSABLE (stairs/end rods and other interior fittings) 23 |
| Cells belonging to A | **2,227 / 2,227** | `enclosedA=2227` |
| Physically interior ghost air (enclosed but non-A) | **0** | `enclosedGhostAir=0`, `enclosedGhostOther=0` |
| A groups inside the glass house | g0 SEALED 2179 + g1 SEALED 48 = **2,227** | two sealed spaces; cell-for-cell identical to the physical interior |
| A but outside the physically enclosed interior | 16 | g2 **OPEN**, size=16; open air whose "star-closure line of sight is closed but the flood fill can reach the outside" |
| Non-A air inside the glass bounding box | 8,412 (including exterior air) | a rectangular bbox also frames ordinary air outside the house's shape; **this is not ghost air** and is not used for conclusions |

**Conclusions:**

- The physically enclosed interior of the glass house — **2,204 cells of actual air + 23 cells of passable interior fittings — is entirely classified into A groups**; `SEALED` groups g0+g1 cover exactly all 2,227 enclosed interior cells, with **no ghost air and no missed interior air**.
- There are also **16 A cells belonging to OPEN group g2** (around `x=-18, y=87..90, z=780..786`; root `(-18,87,786)`, anchor `(-17,87,786)`). They are not in the physically enclosed interior; they are open space that star closure judges as A by six-direction line of sight but that the flood fill can reach from outside. The engine lists them separately as **OPEN** and did not mistakenly fold them into a SEALED group. If you believe these cells should also be sealed, check the openings connecting that spot to the outside.
- The glass house itself is not a complete solid cuboid, so "non-A air inside the glass bounding box" includes air outside the house; to judge whether interior ghost air exists, look at the flood-enclosed value (0 ghost).

### Visualization options (added)

```text
/starbeam viz [radius] [seconds] [ghost]     # 默认 radius=24, seconds=20；建议 /starbeam viz 32 30
/starbeam viz stop
```

- For every online administrator with the `starbeam.admin` permission, collect **all A cells of all groups in loaded regions within their radius**, and every **3 seconds (60 ticks)** spawn **white steady `END_ROD`** particles at the **block center `(x+0.5, y+0.5, z+0.5)`** (1 per A cell, count=1/offset=0/speed=0; sent directly only to that administrator).
- In `ghost` mode, **red `REDSTONE` dust** is additionally spawned at ghost-air positions that are "physically enclosed interior but non-A"; this audit found 0, so this house will have no red dots. OPEN open A still shows as white dots (for example the 16 cells of g2); use `/starbeam groups`/`/starbeam at` to confirm that it belongs to an OPEN group.
- The command is visible only to nearby administrators; default radius 24, maximum 32 (limited by the client's view range), particle list capped at 20,000 cells; the administrator receives a prompt with sample A coordinates and the total count.
- Also provides `/starbeam glass [radius]` (default centered on the region center, i.e. the island center, radius 48) or `/starbeam glass <x> <y> <z> [radius]` for the independent flood-fill audit described above, with the same output as this section.
- On the current server, running `/starbeam viz 24 5` from the console returns "no online player with permission starbeam.admin; please join as an administrator player and run it", which shows the command is registered and waiting for a player to execute it.

## 2. Per-Operation Performance Analysis

### 2.1 Per-Placement (2116 BlockPlaceEvents, `Tenfrend_b`)

Statistics for the last 2048 samples (seq 69..2116); the tracker summary for all 2116 is listed separately.

| Metric | p50 | p90 | p95 | p99 | max | avg |
|---|---:|---:|---:|---:|---:|---:|
| Main-thread sync (classify+compare+commit, including diagnostics and logging) | 0.333 ms | 0.531 | 0.606 | 0.767 | 1.424* | 0.357 |
| Async engine (worker `BatchResult.nanos`) | 0.067 ms | 0.216 | 0.306 | 0.607 | 1.920* | 0.107 |

\* The table above covers the CSV window (seq≥69); the full 2116 records include cold start #7 `sync=10.063 ms / engine=5.651 ms`, so the full max is 10.063 / 5.651 ms. `slowSync=1` (#7 only), `slowEngine=0`, `fallback=0`.

- Of these, **2,022 GLASS placements** produced a BARRIER transition; **26 interior placements** (AIR→BIRCH_STAIRS 19 times, AIR→END_ROD 7 times) had the same barrier classification as the current state → `same-class`, `engine=0.000 ms`, sync 0.029–0.096 ms, with no runtime submission and no group update. This is measured evidence for "zero overhead for same-class replacement".
- In all 2048 records, `batchToggles` is 1 for every placement (single-block event, single batch); no placement produced a batch with a large multi-cell A transition.
- Time series: the first 200 records have sync p50 0.471 ms (cold/JIT), then it stabilizes at 0.30–0.34 ms; engine p50 drops from 0.087 ms to 0.05–0.10 ms. Apart from the #7 cold start there is no sustained drift.

#### By A size (A count after placement)

| A range | n | sync p50 / p95 / max (ms) | engine p50 / p95 / p99 / max (ms) |
|---|---:|---|---|
| 0–100 | 335 | 0.419 / 0.735 / 1.291 | 0.079 / 0.379 / 0.604 / 1.371 |
| 101–500 | 798 | 0.334 / 0.575 / 1.424 | 0.062 / 0.281 / 0.661 / 1.518 |
| 501–1000 | 533 | 0.311 / 0.554 / 0.763 | 0.042 / 0.200 / 0.346 / 0.504 |
| 1001–2000 | 194 | 0.322 / 0.583 / 0.771 | 0.130 / 0.236 / 0.328 / 0.410 |
| 2001+ | 162 | 0.292 / 0.539 / 0.738 | 0.142 / 0.767 / 1.294 / 1.920 |

- Main-thread sync is nearly unchanged with A (p95 0.54–0.74 ms).
- engine stays at p95 0.20–0.24 ms for A=501–2000; at **A>2000** p95 rises to 0.767 ms, p99 1.294 ms, max 1.920 ms (#2019 `(-31,79,774)`, A=2285, groups=3). This is the only visible "slows with scale" trend in this run, but the absolute value is still <2 ms and far below the 25 ms alert threshold.

#### By group count

- Main large-group phase `groups=3`: n=837, engine p50 0.059 / p95 0.277 / max 1.920 ms;
- Phase with 4–17 small groups: engine p50 about 0.13–0.24 ms, p95 0.24–0.60 ms, max ≤0.80 ms (4–144 samples). As the number of small groups grows, the fixed cost per placement (create group/merge groups/root anchor) rises visibly, but the absolute value is still <0.25 ms (p50).

#### Slowest placements

| rank | seq / coordinates | action | sync ms | engine ms | toggles | A / groups | notes |
|---|---|---|---:|---:|---:|---|---|
| 1 | #7 (1,82,782) | AIR→GLASS | 10.063 | 5.651 | 1 | 0 / 0 | cold start/JIT |
| 2 | #2019 (-31,79,774) | AIR→GLASS | 0.486 | 1.920 | 1 | 2285 / 3 | large A group growth |
| 3 | #428 (-10,89,785) | AIR→GLASS | 0.421 | 1.518 | 1 | 147 / 2 | early group merge/creation |
| 4 | #81 (2,85,781) | AIR→GLASS | 0.648 | 1.371 | 1 | 6 / 1 | early cold state |
| 5 | #2022 (-31,80,774) | AIR→GLASS | 0.389 | 1.294 | 1 | 2282 / 3 | large A group growth |
| 6 | #587 (-26,83,783) | AIR→GLASS | 0.189 | 1.227 | 1 | 280 / 2 | medium A group merge/root |
| 7 | #2045 (-36,79,786) | AIR→GLASS | 0.294 | 1.160 | 1 | 2275 / 3 | large A group growth |
| 8 | #2047 (-36,79,785) | AIR→GLASS | 0.344 | 1.035 | 1 | 2273 / 3 | large A group growth |
| 9 | #2107 (-29,79,774) | AIR→GLASS | 0.454 | 0.996 | 1 | 2240 / 3 | large A group growth |
| 10 | #2055 (-36,79,781) | AIR→GLASS | 0.236 | 0.923 | 1 | 2265 / 3 | large A group growth |

The largest main-thread sync (apart from #7) is #1081 `(-36,86,789)` at 1.424 ms (engine only 0.026 ms); #234 1.291, #93 1.211, #456 1.015 ms. These do not track engine time, pointing to fixed main-thread overhead/GC/logging rather than heavy algorithmic computation.

### 2.2 All Event Batches That Produced Transitions (including removals/other blocks, 2474 batches)

Read `locations/toggles/lastApplyMs` from the `Queued event batch` log (the real engine time of the previous batch); of the 2474 batches covered, 2473 have `locations=1` and 1 has `locations=2`; `toggles` is 1 throughout (once 2).

| Metric | p50 | p90 | p95 | p99 | max | avg |
|---|---:|---:|---:|---:|---:|---:|
| engine ms of all transition batches (n=2473 valid) | 0.085 | 0.257 | 0.372 | 0.766 | 5.682 | 0.134 ms |

- `>1 ms`: 16 batches (0.65%); `>2 ms`: 4 batches; `>5 ms`: 1 batch (the first batch, 5.682 ms, cold start); `>10 ms`: 0 batches.
- Slow-batch distribution: 5.682 ms (first), 3.298 ms (rev 513), 2.374 ms (rev 1321), 2.349 ms (rev 51), 1.927 ms (rev 2374), 1.635 ms (rev 2364), 1.522 ms (rev 462), 1.464 ms (rev 24), 1.375 ms (rev 84), 1.316 ms (rev 15), 1.299 ms (rev 2377), 1.233 ms (rev 630), 1.165 ms (rev 2416), 1.044 ms (rev 99), 1.041 ms (rev 2418). Apart from the first, all are isolated points and do not form a sustained elevation.
- Cross-check with placement statistics: of the 2116 placements, 26 are same-class interior placements (no batch submitted) and 2090 glass placements produced transitions; 2474 − 2090 ≈ **384 batches came from removal/other-block operations**. The final GLASS barrier count is 1693, while the CSV has 2022 GLASS placements (within the window) / about 2090 in total → about 397 glass blocks were removed/replaced, matching in order of magnitude. The old tracker recorded only placements one by one, so these 384 removal batches appear only in batch-level statistics; **the new build currently on the server also tracks `BlockBreakEvent` one by one** (`PlacementPerf total (place=… break=…)`, with a new `op` column in the CSV), so later tests can break out sync/engine details for removals.

### 2.3 Conclusion: Is There Any Significant Performance Regression?

1. **No significant regression.** Among the 2116 placements, only #7 — the first operation — exceeds 5 ms (10.06 ms sync / 5.65 ms engine, cold JIT); warm engine p99 is 0.607 ms and max 1.92 ms; event batches have p99 0.766 ms and max 5.68 ms (first only); there is no fallback and no slow-engine alert; even with A growing to about 2300 and up to 17 groups, p95 stays sub-millisecond and max stays within 2 ms.
2. **Large A groups (>2000) are the only visible region of gradual increase**: engine p95 0.77 ms (0.20–0.38 ms in other ranges), and the slowest warm samples cluster around large groups (#2019/#2022/#2045/#2047/#2107 etc., A≈2240–2285, all 0.92–1.92 ms). This is the most worthwhile direction for finer-grained timing next (A growth/group merge/root selection/orientation), but it is still far below a level that would feel like lag.
3. **With many small groups (4–17), the fixed cost is visible**: p50 rises from 0.059 ms in the main phase to 0.13–0.24 ms, consistent with the model that each placement may create or merge small groups; the absolute cost is small and can be treated as a secondary optimization target.
4. **Main-thread sync is the main cost, and it includes measurement/diagnostic cost**: average 0.357 ms vs engine 0.107 ms; the current `diagnostics` tracking (HashSet/HashMap, CompletableFuture allocation, per-sample records) and the `Queued event batch ... runtime.statsLine()` logging of `debug.log-batches` are both on the sync path. Production can turn off per-batch logging (`debug.log-batches: false`) and turn off tracking when not needed; before optimizing, run an A/B with tracking off / log off so diagnostic cost is not attributed to the production algorithm. The event bridge itself can also reduce per-batch `LinkedHashSet`/`ArrayList` allocation and short-circuit the single-cell fast path (single-cell events are 2473/2474 batches).
5. **Same-class replacement really has zero engine overhead**: 26 interior replacements (stairs/end rods) have engine=0, submit no batch, and take 0.03–0.10 ms sync; consistent with earlier measurements.
6. **Cold start**: the first placement takes engine 5.65 ms and sync 10.06 ms, with p50 0.47 ms over the first few dozen; a small warmup batch after plugin startup could warm the JIT and reduce the first player's first-block latency (a one-time gain).

## 3. Plugin Capabilities Added/Updated in This Run

- `/starbeam glass [radius]` or `/starbeam glass <x> <y> <z> [radius]`: independent flood-fill audit of the glass-house interior (results above).
- `/starbeam viz [radius] [seconds] [ghost]` / `/starbeam viz stop`: white steady `END_ROD` particles for administrators (refreshed every 3 seconds) marking the centers of all A cells within the radius; `ghost` additionally marks physically enclosed but non-A ghost air in red `REDSTONE`.
- Performance tracking extension: both `BlockPlaceEvent` and `BlockBreakEvent` are recorded per event (`op=PLACE/BREAK`, CSV gains an `op` column; `report` shows `place/break` counts); the current build hash is `091B2AB4…D37453`, installed and running on Jupiter, and the tracker has been reset to zero awaiting further tests.
