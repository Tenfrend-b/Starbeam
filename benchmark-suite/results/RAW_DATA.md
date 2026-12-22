[简体中文](RAW_DATA.zh-CN.md) | **English**

# Raw benchmark data and reproduction inputs

> Imported 2026-12-22 from the local `benchmark-suite` working copy, so that every performance claim can be independently audited, queried and re-analysed. This page is the entry point to the raw files; the reported aggregates and caveats remain in [PERF_DATA_AUDIT.md](v1.1/PERF_DATA_AUDIT.en.md), [ROUND2_PERF_SUMMARY.md](v1.1/ROUND2_PERF_SUMMARY.en.md), [ROUND2_BENCH.md](v1.1/ROUND2_BENCH.en.md) and the other reports.

## 1. At a glance

- **1,060 files** were imported under `benchmark-suite/`: **1,019 stored as-is** and **41 large CSVs stored losslessly as `*.csv.gz`**.
- **160,500,620 bytes stored**, expanding to **1,032,520,817 bytes** of original data (about **6.59 million** text lines).
- The complete list, with both stored and uncompressed SHA-256 values and line counts, is [`RAW_DATA_MANIFEST.csv`](RAW_DATA_MANIFEST.csv).
- No measurement values were edited or regenerated. The only changes to imported content are the removal of local test RCON passwords noted in §5.

| Area under `benchmark-suite/` | Imported files | Stored MB | Original MB |
|---|---:|---:|---:|
| `results/v1.1/` (Round 2: profiler CSVs, per-block step logs, pathb, shapes, live smoke, stress-live, build scripts, raw reports) | 683 | 125.5 | 794.4 |
| `results/kernel-mincap-all/` (mod minimal-cap raw runs, logs, summaries, validation, scripts) | 198 | 18.8 | 150.2 |
| `results/kernel-raised/` (raised-cap / cadence / mincap follow-ups) | 106 | 9.1 | 72.9 |
| `results/kernel/` (first kernel matrix, parts, probes) | 31 | 6.2 | 14.3 |
| `results/live/` and `results/root-deletion-analysis/` | 11 | 0.6 | 0.6 |
| `harness/src/`, `scripts/`, `harness/run*.ps1`, `results/cpu-minute-model.csv`, `downloads/MANIFEST.md` | 31 | 0.3 | 0.3 |
| **Total** | **1,060** | **160.5** | **1,032.5** |

The manifest lists only files imported by this pass. Reports and aggregate CSVs that were already in the repository (for example `v1.1/round2_new_percentiles.csv`, `v1.1/bench-round2/shell200_lifecycle.csv`, `kernel-mincap-all/mincap_all.csv`) are unchanged and remain covered by the repository's normal Git history.

## 2. Verify and use the data

From the repository root:

```powershell
# Re-hash every stored file, decompress every .csv.gz in memory, check sizes, SHA-256 and line counts
python benchmark-suite/results/verify_raw_data.py

# Materialise the original benchmark-suite tree (original names, uncompressed) under a directory of your choice
python benchmark-suite/results/verify_raw_data.py --extract C:\starbeam-raw
```

`--extract` writes each file to `source_path` from the manifest, so the output is the full local `benchmark-suite` data layout. The manifest columns are:

| Column | Meaning |
|---|---|
| `repo_path` | path relative to the repository root; `*.csv.gz` means gzip-compressed |
| `source_path` | original path relative to `benchmark-suite/` |
| `storage` | `gzip` or `raw` |
| `bytes_stored`, `bytes_uncompressed` | stored size and original size |
| `lines` | newline count of the original file |
| `sha256_stored`, `sha256_uncompressed` | SHA-256 of the stored file and of the original file |
| `redacted`, `note` | whether local test credentials were substituted, and what was substituted |

For quick ad-hoc queries, `pandas.read_csv('...csv.gz')`, `gzip.open(...)` and `zcat`/`gzip -dk` all read the files directly. Each compressed file is a plain gzip stream of the original CSV bytes; no columns, rows, precision or line endings were changed.

## 3. What is covered

- **Round 2 engine** (`results/v1.1/`): `round2_new_perf.csv.gz` / `round2_new_steps.csv.gz` (final engine, 21,066 rows / 517,100 per-block steps), the old baseline, fast-negation off/on, initial 6B9F58F5 run, shape CSVs, `bench-round2/` probe sources, run scripts and logs, `pathb/` A/B reports, and the `_docs_build/` tables/templates.
- **Paper live runs** (`results/v1.1/live-smoke/` and `stress-live/`): CSVs, server logs, RCON transcripts, probe/analysis scripts, standalone runs, per-phase tables and run configurations. Test worlds/plugin data retained in `live-smoke/backup-*` are included too.
- **Space-mod ports** (`results/kernel-mincap-all/`): all raw per-run CSVs for the 17 geometries × 4 mod ports, `summary/`, `tables/`, `validation/`, `logs/`, `runstate/`, scripts and the full report; plus the earlier `kernel-raised/` minimal-cap/raised-cap/cadence data.
- **First kernel comparison** (`results/kernel/`, `results/live/`): raw matrix, parts, probes and live logs, including the Spark/JFR profiles (`*.jfr`, `*.sparkprofile`).
- **Probe and harness sources**: `harness/src/`, `harness/run*.ps1`, `scripts/`, the mincap and stress scripts, and the `Round2Bench.java`/PowerShell/Python files under `results/v1.1/bench-round2/`.

Historic and exploratory files (including `scratch/`, early 6B runs and provisional jars kept beside the results) are included deliberately: they make it possible to see what was tried, which result became final, and why. They are data, not additional recommended claims; the reports define which series are final.

## 4. What was not imported (and why)

The following local-only material is **not** in the repository. It is runtime/tool distribution rather than performance data, and is excluded to avoid third-party binary redistribution and unnecessary repository bloat:

- `downloads/` (except `downloads/MANIFEST.md`, imported as provenance) — third-party mod jars/zips, the Paper/Forge/Fabric/Minecraft distributions and download-cache metadata. `MANIFEST.md` records the upstream versions, URLs, byte sizes and SHA-256 values of those binaries without redistributing them.
- `servers/` — runnable Paper/Fabric/Forge server installations, libraries, caches, game worlds and server console logs.
- `harness/lib/` — `fastutil` distribution jars; `harness/out/` and `results/v1.1/bench-round2/{lib,out}/` — compiled classes and jar outputs; any `*.class`, `*.pyc` and `__pycache__`.
- A few project-built jars that are the exact artifacts exercised by the live/stress runs are kept under `results/v1.1/stress-live/standalone/`, `results/v1.1/stress-live/bridge-src/` and `results/v1.1/live-smoke/backup-1.0/`; these are Starbeam/SBBench artifacts, not third-party tool distributions.

All probe/harness **source** needed to understand how the CSVs were produced is present; the compiled tool binaries and third-party library jars are not. If an auditor wants to recompile, the Java sources and `pom.xml` are in the repository; `fastutil` and the mod/Paper jars can be obtained from their upstream releases at the versions recorded in the reports and `downloads/MANIFEST.md` in the original working copy.

## 5. Credential redaction

Local benchmark servers used throw-away RCON passwords. Those passwords were removed before the data was committed; **no timing, count, hash or measurement row was altered**.

- `results/v1.1/live-smoke/rcon.py`, `results/v1.1/stress-live/scripts/rconlib.py`: the hard-coded default was replaced by `os.environ.get("STARBEAM_RCON_PASSWORD", "")`; pass the password via `--password` or `STARBEAM_RCON_PASSWORD`.
- `benchmark-suite/README.md`, `notes/live-setup.md`, `results/live/live-setup.md`, `results/v1.1/live-smoke/REPORT.md`, `results/v1.1/live-smoke/REPORT.zh-CN.md`, `results/v1.1/stress-live/REPORT.md`, `results/v1.1/stress-live/REPORT.zh-CN.md`: the password literals were replaced by `<redacted-local-test-password>`.
- The two imported Python files are marked `redacted=yes` in the manifest; their `sha256_uncompressed` hashes describe the committed redacted files. All other manifest rows hash the original imported bytes.
- Local absolute paths and benchmark machine details in logs/reports were left as measured. They are not credentials.

## 6. Reproduce and cross-check

The reports describe the run commands and statistical definitions; this tree supplies the raw rows behind them. Start with:

- [PERF_DATA_AUDIT.md](v1.1/PERF_DATA_AUDIT.en.md) — what was checked against which CSV, corrected labels and remaining measurement limits.
- [ROUND2_PERF_SUMMARY.md](v1.1/ROUND2_PERF_SUMMARY.en.md) — the compact numbers.
- [ROUND2_BENCH.md](v1.1/ROUND2_BENCH.en.md) and [SCENARIOS.md](v1.1/SCENARIOS.en.md) — full scenarios, percentiles, A/B and caveats.
- [kernel-mincap-all/REPORT.md](kernel-mincap-all/REPORT.md) — the complete mod data and minimal-cap matrix (17 geometries × 4 mod ports); the Chinese version is [REPORT.zh-CN.md](kernel-mincap-all/REPORT.zh-CN.md).

The manifest/verifier is intentionally dependency-free; it can be run on any Python 3.8+ installation. It does not download anything.
