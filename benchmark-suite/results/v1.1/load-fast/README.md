# load-fast: hot `.sbsnap` + compressed `.sbsnap.gz` dual archives

This directory holds the v1.1 standalone cold-load benchmark for the separated save / unload /
load lifecycle and the dual-archive mode.

## Files

| File | What |
|---|---|
| [cold-load-bench.csv](cold-load-bench.csv) / [cold-load-bench.md](cold-load-bench.md) / [cold-load-bench.log](cold-load-bench.log) | **Current dual-archive run** (10/10 PASS, hot & gz cold load < 3s each) |
| [REPORT.md](REPORT.md) | Full dual-archive report: semantics, measurement method, tables, tests and host integration |
| [cold-load-bench-hotonly.csv](cold-load-bench-hotonly.csv) / [cold-load-bench-hotonly.md](cold-load-bench-hotonly.md) / [cold-load-bench-hotonly.log](cold-load-bench-hotonly.log) / [REPORT-hotonly.md](REPORT-hotonly.md) | Earlier hot-only run, archived for comparison |
| [run-cold-load.ps1](run-cold-load.ps1) | Repeatable runner (`-Dual` for dual mode; `-Cases`, `-Samples`, `-Xmx`, `-OutDir` overrides) |
| [command.txt](command.txt) | Exact commands (build, benchmark, focused tests) |

## Dual archive format

- **`.sbsnap` = hot, immediate cold load.** Self-contained raw snapshot: map pages + complete
  A/group/block layout and line summaries. `StandaloneRegion.loadFastSnapshot` installs it without
  `rebuildIndexFromMap` (the R512³ baseline rebuild is ~40–90 s; cold load is ~0.5–1.85 s).
- **`.sbsnap.gz` = compact archive.** Gzip of the same raw `.sbsnap`. The engine auto-detects gzip
  from its magic (`FastSnapshot.open`), so `loadFastSnapshot(dir/region.sbsnap.gz)` works directly;
  after deleting the hot file, `StandaloneService.loadSnapshot` falls back to the `.gz` archive.
  In this run gz was ~0.4–13% of raw for the cubes/rooms, ~8–10% for R512 shapes (R512³:
  69.87 MB → 7.17 MB, 10.26%).
- **Direct conversion both ways.** `FastSnapshot.gunzipFile(gz, raw)` reproduces the hot
  `.sbsnap` **byte-for-byte** (checked for every benchmark case: `dual_gunzip_equal=1`);
  `FastSnapshot.gzipFile(raw, gz)` builds the archive. Legacy SBM v2 + GroupArchive v2 remains
  supported by `StandaloneRegion.saveSbm/loadSbm/saveGroupArchive/loadGroupArchive`, and
  FastSnapshot ↔ SBM v2+GroupArchive v2 conversion is covered by the engine `FastSnapshotTest`.

## Write semantics

- `StandaloneRegion.saveFastSnapshot(Path)` — hot-only, non-destructive.
- `StandaloneRegion.saveFastSnapshotDual(Path rawTarget)` — **one worker-freeze window** writes
  `<rawTarget>` and `<rawTarget>.gz`: reference-counted pause (user pause preserved, depth
  restored) → consistent `PublishedState` → raw export to staging → gzip staging → rollback-safe
  paired commit (old files backed up to `.dual.bak`, restored on failure; `.dual.tmp` cleaned).
  The region stays loaded at the same engine/revision/epoch and quiescent; queued/pending edits
  are untouched. On failure pre-existing raw/gz files and live state are unchanged.
- `StandaloneRegion.unload()` — pure release: close runtime, drop engine/map references, keep the
  virtual world, pause depth and epoch; never saves or writes.
- `StandaloneService`: `saveDual` / `saveSnapshotDual` / `saveSnapshotAndUnloadDual` /
  `saveDualAndUnload` write both forms; `loadSnapshot` prefers hot `.sbsnap` and falls back to
  `.sbsnap.gz`; shell commands `savefast`, `savefastdual`, `loadfast`, `unload`.

## Reproduce

From the repository root:

```powershell
mvn -q -pl starbeam-standalone -am -DskipTests package
powershell -NoProfile -ExecutionPolicy Bypass -File benchmark-suite/results/v1.1/load-fast/run-cold-load.ps1 -Dual
```

Quick smoke: add `-Cases 16cube,32cube -Samples 8 -Xmx -Xmx1g -OutDir starbeam-standalone\target\cold-load-smoke`.

Dual mode (`--dual`) writes the CSV columns `dual_save_ms`, `dual_raw_ms`, `dual_gzip_ms`,
`dual_raw_bytes`, `dual_gz_bytes`, `dual_gz_mb`, `dual_gz_ratio`, `dual_gunzip_equal`,
`gz_load_ms`, `gz_load_meta_ms`, `gz_load_engine_ms`, `gz_load_worldsync_ms`,
`gz_load_under_3s`, `gz_a_loaded`, `gz_groups_loaded`, `gz_sample_checks`, etc. Without `--dual`
the bench is the hot-only lifecycle (see the archived hot-only files).
