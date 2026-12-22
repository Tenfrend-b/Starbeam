# -*- coding: utf-8 -*-
"""Create CHANGELOG.en.md from the current CHANGELOG.md and refresh outdated status."""
import os
os.chdir(r"C:\Users\tenfr\Documents\deepseek-harness\第四工作区\starbeam-project\starbeam")
s = open("CHANGELOG.md", encoding="utf-8").read()

# 1) language switch
s = s.replace("# Changelog\n\n", "# Changelog\n\n**English** | [简体中文](CHANGELOG.zh-CN.md)\n\n", 1)

# 2) standalone / R512 freshness in the bridge+standalone bullet
s = s.replace("381,733 B, SHA256 `C85D464C…9747`, 19:17:40", "381,733 B, SHA256 `C85D464C…9747`, 19:31:21")
s = s.replace("open-world thin-shell primary 1,411 ms baseline, solid-rock contrast 41,398 ms", "open-world thin-shell primary 1,216 ms baseline, solid-rock contrast 38,153 ms")
s = s.replace("standalone-core full run; Path B-only tree 148", "standalone-core full run; Path B-only tree 149")

# 3) Paper stress bullet -> final state
old18 = "- **Paper high-load stress (final jar)**: [../benchmark-suite/results/v1.1/stress-live/REPORT.md](../benchmark-suite/results/v1.1/stress-live/REPORT.md) — backlog/pending/queue, long single-block wall builds, pause+resume, oracle/audit, watchdog and tick checks; standalone-vs-coupled comparison CSV. Status: the 19:00-jar runs (pre-A+-fix) are archived under `stress-live/pre-Aplusfix-19-00/` as reference only; the final-jar matrix was still running at doc-freeze time (see REPORT for the current state). **Diagnostic fix in the final build**: `/starbeam status`/`regions` no longer grab the engine lock while the worker is busy, and `audit`/`auditdeep` run asynchronously (the pre-fix `status` polling during replay could stall the main thread 17–19 s and trigger watchdog early-warning thread dumps; use `/starbeam runtime` for high-frequency monitoring)."
new18 = "- **Paper high-load stress (final)**: [../benchmark-suite/results/v1.1/stress-live/REPORT.md](../benchmark-suite/results/v1.1/stress-live/REPORT.md) — final A-build (`3A958206…D7BA9802`, engine `31E58568…D206`) long matrix: 17-shape bench, incremental `step`, `kbatch`, `heavy`, 180 s `flood`, pause+resume, repair/clear, and the shell64 62×62 long wall (3,844 blocks build + teardown; every block exact); shell128 126×126 stopped at 1,154/15,876 blocks and is marked incomplete; shell200 198×198 was not run. Highlights: 17/17 bench shapes OK (282 rows, 0 failure); `shell200` baseline 24.4 s; 180 s flood = 3,617 ops / 1,851,904 edits, pending max 39,203, queue 0/1024, drain 18.35 s, top-face oracle OK, 0 watchdog, TPS min 19.7; pause+resume drain 2.50 s (pending 39,203 → 0); heavy `shell128` open/close p50 66.1/52.3 ms, `shell200` 275.2/267.2 ms. The final **B build `F910CD9E…C33DEF4`** (395,288 B, 19:55:01) differs from A only in Paper diagnostics (audits-in-progress snapshot, immediate audit ack/log, async audit result); engine and standalone bytes are identical. B was verified separately: auditdeep ack 4.5 ms, result `verify=OK partitionVsBfsOracle=MATCH` after 13.94 s, 280 status polls max 5.9 ms, 0 watchdog, bench subset/step/selftest 8/8 OK. **Diagnostics fix**: `/starbeam status`/`regions` no longer wait on the engine lock while the worker is busy, and `audit`/`auditdeep` run asynchronously; the pre-A+-fix 19:00 jar (`BED3C124…`) data is archived under `stress-live/pre-Aplusfix-19-00/` for reference only."
assert old18 in s
s = s.replace(old18, new18)

# 4) docs bullet
old20 = "- **Docs**: new [docs/12-round2-algorithms.md](docs/12-round2-algorithms.md); updated README/README.en, IMPLEMENTATION, MAINTAINING, docs/10, docs/11, this changelog; benchmark-suite [ROUND2_BENCH.md](../benchmark-suite/results/v1.1/ROUND2_BENCH.md), [SCENARIOS.md](../benchmark-suite/results/v1.1/SCENARIOS.md), [DEGRADATION.md](../benchmark-suite/results/v1.1/DEGRADATION.md), [PERF.md](../benchmark-suite/results/v1.1/PERF.md) (first-round data kept; round-2 section/links added)."
new20 = "- **Docs**: new [docs/12-round2-algorithms.md](docs/12-round2-algorithms.md), [ROUND2_BENCH.md](../benchmark-suite/results/v1.1/ROUND2_BENCH.md), [ROUND2_PERF_SUMMARY.md](../benchmark-suite/results/v1.1/ROUND2_PERF_SUMMARY.md), [SCENARIOS.md](../benchmark-suite/results/v1.1/SCENARIOS.md), [DEGRADATION.md](../benchmark-suite/results/v1.1/DEGRADATION.md); updated README/README.en (large-span positioning, duplicate author link removed, stale AirRide mentions removed), GUIDE, IMPLEMENTATION, MAINTAINING, docs/10, docs/11, the standalone README, and this changelog — now bilingual: [CHANGELOG.zh-CN.md](CHANGELOG.zh-CN.md) / [CHANGELOG.en.md](CHANGELOG.en.md), with `CHANGELOG.md` as the language index. First-round [PERF.md](../benchmark-suite/results/v1.1/PERF.md) data is kept; mod minimal-cap data is in [kernel-mincap-all/REPORT.md](../benchmark-suite/results/kernel-mincap-all/REPORT.md); R512 and standalone results are in `starbeam-standalone/results/`."
assert old20 in s
s = s.replace(old20, new20)

# 5) tests bullet: clarify first-round snapshot vs final
old50 = "- **135 automated tests pass** (final clean build `mvn -o -q clean package`, ~13:46, exit 0): core **9** + reference **12** + engine **93** + paper **21**."
new50 = "- **First-round snapshot: 135 automated tests pass** (clean build `mvn -o -q clean package`, ~13:46, exit 0): core **9** + reference **12** + engine **93** + paper **21**. (The final Round 2 reactor has **172 tests**: core 9 + reference 12 + engine 107 + bridge 20 + standalone 20 incl. `R512TorusTest` 5 + paper 4; see Round 2 update.)"
assert old50 in s
s = s.replace(old50, new50)

# 6) release artifacts bullet
old51part = "Release artifact `dist/Starbeam-1.1.jar` is 379,063 B with SHA256 `846359a1c0918cf4ee2d899b99d0c861f2890c0c4e469670031b53860449b929`; `dist/Starbeam-1.0.jar` is kept as the historical 1.0 artifact; `SHA256SUMS.txt` lists both; all poms and `plugin.yml` are 1.1."
new51part = "Release artifact `dist/Starbeam-1.1.jar` is **395,288 B** with SHA256 `F910CD9E…C33DEF4` (final B build, 19:55:01; the A build used for the long Paper matrix is 395,017 B / `3A958206…D7BA9802`); headless `dist/Starbeam-1.1-standalone.jar` is 381,733 B with SHA256 `C85D464C…9747`; `dist/Starbeam-1.0.jar` is kept as the historical 1.0 artifact; `SHA256SUMS.txt` lists all three; all poms and `plugin.yml` are 1.1."
assert old51part in s
s = s.replace(old51part, new51part)

# 7) first-round pending bullet: point to round-2 status
s = s.replace("See [docs/11](docs/11-v1.1-migration-and-plan.md) §6.\n\n### Breaking changes / upgrade notes",
              "See [docs/11](docs/11-v1.1-migration-and-plan.md) §6. (Round-2 status and the remaining items are in docs/11 §7 and the Round 2 update above.)\n\n### Breaking changes / upgrade notes")

# 8) Next section
old_next_start = s.index("## Next\n")
s = s[:old_next_start] + """## Next

- **1.2+** is the next feature line after the 1.1 measurement round. Final 1.1 state: Path B two-level ownership + fast negation + A+ incremental-block fix, the headless standalone host, full Round 2 benchmarks and Paper stress are in (`ROUND2_PERF_SUMMARY.md`, `ROUND2_BENCH.md`, `SCENARIOS.md`, `stress-live/REPORT.md`). Remaining 1.1 follow-ups: full-wall placement scanning; A+ residuals (`shell200` per-block wall destroy ≈4.7×, `shadow_repair/shell128`, `shell_perblock_build/shell128`); batch-A− rows/random-batch build regressions; 200³ baseline variance; 9–16-component threshold and tiny span/hysteresis; optional v1→v2 archive migration; possible runtime `TOPOLOGY_PENDING`/`BOUNDARY_PENDING`; the unfinished shell128/shell200 long-wall stress; and the still-unverified Jupiter live items (final-jar shell200, archive cold restart, live v1 rejection, 1.0 regular on-server flows on 1.1). Use `1.1.1`, `1.2`, … for incremental releases; changes to public API or archive format require a corresponding note here and a migration/compatibility note in [MAINTAINING.md](MAINTAINING.md).
"""
open("CHANGELOG.en.md", "w", encoding="utf-8", newline="\n").write(s)
print("wrote CHANGELOG.en.md", len(s), "chars", len(s.splitlines()), "lines")
