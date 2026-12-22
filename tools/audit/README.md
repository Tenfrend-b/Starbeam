# One-off audit and migration helpers (2026-12-22)

This directory archives the helper scripts and intermediate input maps that were used to:

1. make every document directly referenced by the root README and GUIDE bilingual, and
2. import, verify and document the raw benchmark data from the local `benchmark-suite` working copy, and
3. inventory the local mod-comparison pipeline before it was removed.

They were originally created in shared parent folders by mistake and were moved here on
2026-12-22 so that the project folder is the only place they live. They are **one-off
working tools**, not supported runtime utilities or part of the build. Most contain absolute
paths from the machine on which the work was done and may need editing before reuse.

## Layout

| Directory | Contents |
|---|---|
| `docs-i18n/` | Translation map (`_i18n_map.json`), translator guide (`_i18n_translation_guide.md`), link-localisation script (`_localize_links.py`), language-switcher scripts, link/anchor/numeric validators and coverage reports used for the 31 bilingual document pairs. |
| `raw-data/` | Import deduplication and compression policy, raw-data manifest builders, EOL-protection helpers, blob/hash verification, inventory statistics and snapshots (`_raw_stats.json`, `_imported_raw.json`). The maintained verifier is `benchmark-suite/results/verify_raw_data.py`; these are its working predecessors/audit trail. |
| `cleanup/` | Read-only inventories and secret scans used when removing the local mod-performance pipeline. |
| `scratch/` | Remaining one-off patch/debug/formatting helpers kept for traceability. Not required to run anything in the repository. |

## Notes

- These helpers are archived for provenance; no script here is invoked by CI, Maven, the plugin or the benchmark suite.
- Six additional scratch scripts that contained local throw-away RCON test-password literals were deleted instead of archived. No credential literal remains in this directory.
- Working outputs belong in the repository proper: bilingual pages live beside their originals, and raw data is under `benchmark-suite/results/` with `RAW_DATA_MANIFEST.csv` and `RAW_DATA.md` / `RAW_DATA.zh-CN.md`.
