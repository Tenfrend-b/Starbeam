# Changelog

All notable changes to Starbeam are recorded here. Versions use `major.minor`; the current release is **1.0** and the next development line starts at **1.1**.

## 1.0 — 2026-12-20

First production release. Validated on Paper 1.20.1 / Jupiter with BentoBox (BSkyBlock), CoreProtect CE, LuckPerms and the AirRide plugin.

### Seal engine
- Binary 1024³-maximum fully resident StarMap; adjustable X/Y/Z extents (16–1024, 16-block page granularity, X/Y/Z independent).
- A-set (star-closed air cells) with tree-oriented groups, `SEALED`/`OPEN` state, boundary/anchor metadata, and exact `Current`/`Pending`/`Unavailable` queries with revision + epoch freshness gates.
- Fast paths: exact root/split removal, contact closure/merge, fast reconnect for groups ≥100,000 A using page-level + local-component parallel orientation; adaptive hybrid (page pass, then component pass) restored 200³ shell break to ~377 ms cold / ~158 ms hot, baseline ~0.82 s.
- Shape-driven optimizations: open-ray candidate pruning (build p50 0.25–0.36 → 0.010–0.051 ms/block); page densification + component orientation for curved shapes; tree-path threshold 100,000; O(N) `verify()` reachability (memoized path compression).
- Canonical page states on live edits; variable-size `.sbm` v2 (dynamic page directory, policy binding); bit-for-bit 1024³ compatibility preserved.

### Paper plugin
- Single-writer async runtime per region with bounded queue, fence/resync, accepted/applied revisions, and non-blocking query freshness.
- Adjustable per-region domain sizes and multi-star-map mode: one independent map per BentoBox island (or explicit world-coordinate region), coordinate-only routing, independent groups/runtimes/archives, per-region worker parallelism, lazy load/unload and archives.
- Island layout validation: every island map must fully contain its BentoBox protection range; all maps must be pairwise disjoint. Violations print a `Starbeam FATAL` diagnosis and shut the server down.
- `regions.preload-owners`: load only specified owners' maps at startup when lazy loading is enabled; deleted BentoBox island records are skipped.
- Policy modes: `passable-list` (legacy air + extras whitelist) and `barrier-list` (only listed materials are BARRIER; everything else PASSABLE, e.g. `[GLASS]`).
- Same-class replacements (PASSABLE→PASSABLE or BARRIER→BARRIER) do not submit runtime batches or touch groups; instrumented as `sameClassIgnored`.
- Takeover mode via public `BlockStateOracle`: once registered, Starbeam asks the oracle for every coordinate classification (events, commands/API edits, baseline/resync); oracle changes trigger rescan; `.sbm`/group archive load is disabled under takeover and policy identity is tagged `+takeover`.
- Per-placement/break performance tracker: per-op `sync_ms`/`engine_ms`, batch toggles, A, groups, fallback; rolling percentiles, slow-outlier logs, CSV export; break tracking included.
- Glass-house audit (`/starbeam glass`) using independent flood fill vs A groups; group particle visualization (`/starbeam viz`) using stable single `END_ROD` particles at block centres, refreshed once every 3 seconds, with optional red ghost markers.
- **Runtime localization (i18n)**: language selected by `STARBEAM_LANG` env > `-Dstarbeam.lang` > config `language`; bundled editable presets `zh-CN`, `zh-TW`, `en` under `plugins/Starbeam/lang/`; command help/replies, region lifecycle, fatal layout and visualizer prompts are loaded from language files (missing keys fall back to English, then key name). Low-level debug/benchmark/selftest logs stay English.
- Public `StarbeamAPI` via Bukkit ServicesManager: query, verdict, groups, regions, per-owner regions, load/unload region, block-state oracle registration, notify/resync, awaitCurrent, revision/epoch/status.

### Engineering
- 103 automated tests (engine 82, legacy 21); shape benchmark 19 shapes + merge scenario (41.5 s total, all oracles OK, zero fallbacks); multi-region + BentoBox + lifecycle + takeover + visibility + zh-CN/en localization validated on Jupiter; zh-TW preset key-complete with zh-CN/en.
- Documentation: player/admin/developer guide, implementation notes, shape benchmark report, glass-house audit + performance analysis, maintenance handbook, changelog.

## Next

- **1.1** is the next feature line. Use `1.1`, `1.2`, ... for incremental releases; changes to public API or archive format require a corresponding note here and a migration/compatibility note in [MAINTAINING.md](MAINTAINING.md).
