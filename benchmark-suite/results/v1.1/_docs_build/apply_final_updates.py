# -*- coding: utf-8 -*-
"""One-shot final-state text updates for docs (run from project root)."""
import io, os, re, sys

ROOT = r"C:\Users\tenfr\Documents\deepseek-harness\第四工作区\starbeam-project"
os.chdir(ROOT)

def read(p):
    return open(p, encoding="utf-8").read()

def write(p, s):
    open(p, "w", encoding="utf-8", newline="\n").write(s)

# ---------- 1. doc 12: A+ bullet + footer ----------
p = "starbeam/docs/12-round2-algorithms.md"
lines = read(p).split("\n")
for i, line in enumerate(lines):
    if "A+ 在官方摆放全量" in line:
        lines[i] = ("- **A+ 回退与修复（Path B 初版 `6B9F58F5` → A+ 增量 block 修复版 `31E58568`）**：`TwoLevelBench` 没测单格 A+1 与逐块拆墙；`Round2Bench` 全量显示 Path B 初版对“往已有 A 的大页逐批加 A”显著回退——单格 A+1 `shell200` 0.0087→**0.168 ms**（16×）、补回阴影 0.125→**1.87 ms**、逐块拆墙 `shell200` 111→**4,970 ms**（45×；`shell128` 29→2,473，84×）、随机 64 块一批拆 157→**5,591 ms**、逐块外壳搭 `shell64` 379→1,689 / `shell128` 1,478→13,036 ms。根因是 A+ 对每个新增 A 的页调用 `reblockPages` 整页重分区（≤4,096 格/页，0.1–0.3 ms/页）。**修复版**把 `addA` 改为 `incrementalPageAdd`（页内 DSU 只合并/扩展受影响的块，只重写被吸收块与新格的索引）：同 bench（`PATHB_REPORT_A_PLUS.md`）逐块拆墙 `shell200` **177.9–209 ms**（纯 1.1 129.4；初版 4,970）、`shell128` **46.8 ms**（纯 46.4）、`shell64` **14.9–28.3 ms**（纯 16.1）；随机批拆 `shell200` **85.5 ms**（纯 184.3）、`shell128` 32.1（纯 52.1）；单格 A+1 **0.005–0.08 ms**；`ownerCells` 200³ 逐块拆墙 **196,020**（初版 148,015,152；旧整页重写）。**剩余**：补回阴影 0.25–1.67 ms（纯 0.29/0.19/0.93，改进有限、噪声大）；逐块拆墙 shell64/shell200 仍约 1–1.6× 纯 1.1；`shell_perblock_destroy` 64³ 1,464 ms 是 A− 主导（3,843 次 flood），非 A+ 问题；A+ 整墙恢复/开门未单独重计时（ownerCells 200³ 627,264→196,020，测试全绿）。官方摆放全量重跑见 ROUND2_BENCH §9.5；修复前数据保留在 `SCENARIOS.md` §3.8 / `DEGRADATION.md` §二.9。")
    if line.startswith("*数据："):
        lines[i] = ("*数据：`benchmark-suite/results/v1.1/bench-round2/pathb/`（`PATHB_REPORT_A_PLUS.md` + `PATHB_REPORT.md`、`pathb-aplus-{new,prefix,pure11}.txt`、`pathb-bench-{new,old,old-pure11}.txt`；`TwoLevelBench` 旧 1024³/base0 摆放）；`round2_*` CSV；代码：`starbeam-twolevel/starbeam-engine/src/main/java/dev/starbeam/engine/SealEngine.java`（最终 A+ 修复版 SHA256 `31E58568…D206`；初版 `6B9F58F5…`）、`PageBlocks.java`。绝对数字为共享机器运行，量级参考；最终 A/B 以 `PATHB_REPORT_A_PLUS.md` 与 ROUND2_BENCH §9 为准。*")
write(p, "\n".join(lines))
print("doc12 ok")

# ---------- 2. CHANGELOG date + artifacts + A+ outcome ----------
p = "starbeam/CHANGELOG.md"
s = read(p)
s = s.replace("`31E58568…D206`, 18:49:32; worktree", "`31E58568…D206`, 19:21:11; initial Path B `6B9F58F5…`, 18:49:32; worktree")
s = s.replace("The 19:23 `TwoLevelBench aplus` run of the incremental-block fix brings per-block wall destroy to **458.6 ms** (`shell200`), random-batch break to **186.5 ms**, single A+1 to **0.032 ms**, shadow repair to **2.37 ms**; remaining regressions vs old 1.1: A+1 ≈3.7×, shadow repair ≈6×, per-block shell build `shell64` 1,443 ms (3.8×) / destroy 3,093 ms (2.1×).",
              "The final incremental-block fix (`SealEngine` `31E58568…D206`, 19:21:11) brings per-block wall destroy to **177.9–209 ms** (`shell200`; pure 1.1 129.4), **46.8 ms** (`shell128`; pure 46.4), **14.9–28.3 ms** (`shell64`; pure 16.1); random-batch break to **85.5 / 32.1 / 19.5–23.2 ms** (`shell200` / `shell128` / `shell64`); single A+1 to **0.005–0.08 ms**; `ownerCells` 200³ wall destroy **196,020** vs 148,015,152 before; per-block shell build `shell64` 405.5 ms (pure 379), destroy 1,464 ms (A− dominated: 3,843 floods). Remaining: shadow repair 0.25–1.67 ms (pure 0.29/0.19/0.93; limited gain, noisy); per-block wall destroy shell64/200 still ≈1–1.6× pure 1.1; A+ wall-restore/door-open were not re-timed separately (ownerCells drop 627,264→196,020; tests green).")
s = s.replace("Full reactor across the 7 modules: **171 tests, 0 failures** (core 9 + reference 12 + engine 106 + bridge 20 + standalone 20 incl. `R512TorusTest` 5 + paper 4; standalone-core full run; Path B-only tree 148);",
              "Full reactor across the 7 modules (final A+ fix build, 19:31:24): **172 tests, 0 failures** (core 9 + reference 12 + engine 107 + bridge 20 + standalone 20 incl. `R512TorusTest` 5 + paper 4); Path B-only tree 149 (engine 107);")
s = s.replace("- **Paper high-load stress (final jar)**: [../benchmark-suite/results/v1.1/stress-live/REPORT.md](../benchmark-suite/results/v1.1/stress-live/REPORT.md) — backlog/pending/queue, long single-block wall builds, pause+resume, oracle/audit, watchdog and tick checks; standalone-vs-coupled comparison CSV.",
              "- **Paper high-load stress (final jar)**: [../benchmark-suite/results/v1.1/stress-live/REPORT.md](../benchmark-suite/results/v1.1/stress-live/REPORT.md) — backlog/pending/queue, long single-block wall builds, pause+resume, oracle/audit, watchdog and tick checks; standalone-vs-coupled comparison CSV. Status: the 19:00-jar runs (pre-A+-fix) are archived under `stress-live/pre-Aplusfix-19-00/` as reference only; the final-jar matrix was still running at doc-freeze time (see REPORT for the current state). **Diagnostic fix in the final build**: `/starbeam status`/`regions` no longer grab the engine lock while the worker is busy, and `audit`/`auditdeep` run asynchronously (the pre-fix `status` polling during replay could stall the main thread 17–19 s and trigger watchdog early-warning thread dumps; use `/starbeam runtime` for high-frequency monitoring).")
s = s.replace("Full-reactor test counts: **172 tests", "Full-reactor test counts: **172 tests")
write(p, s)
print("changelog ok")

# ---------- 3. final artifact hashes ----------
PAPER = ("`starbeam-paper/target/Starbeam-1.1.jar` **395,017 B / SHA256 `3A958206015C0164AA7C3C6FFAB55A7FEC2119BB1515BC08674F5391D7BA9802`**（19:31:24 最终构建）")
STAND = ("`starbeam-standalone/target/Starbeam-1.1-standalone.jar` 381,733 B / SHA256 `C85D464C5EEBAF8449BE631A9711D4A0642B6304D445EDB744264A9C5E909747`（19:31 构建；standalone-core 重跑后可能再变，以它最终为准）")

p = "starbeam/README.md"
s = read(p)
s = s.replace("**以下构建为 pre-A+-fix 参考**：`starbeam-standalone/target/Starbeam-1.1-standalone.jar` 378,463 B / SHA256 `BFC37F78…4E0C`（19:17:40，含 R512）、`starbeam-paper/target/Starbeam-1.1.jar` 391,078 B / `BED3C124…C4D`（19:00:30）；**最终哈希、standalone 重跑结果与 dist 同步以 lead/standalone-core 的最终构建为准**",
              "**最终 A+ 修复版构建（19:31:24）：** " + PAPER + "；" + STAND + "；`dist/` 与 `SHA256SUMS.txt` 由 lead 在 20:05 后同步（`dist/Starbeam-1.1.jar` 以同步后的最终文件为准）")
s = s.replace("**A+ 增量 block 修复版**（twolevel 19:21 源）把同一 bench 的逐块拆墙 `shell200` 降到 **458.6 ms**、随机批拆 **186.5 ms**、单格 A+1 **0.032 ms**、补阴影 2.37 ms，但单格 A+1 仍约 3.7×、补阴影约 6×、逐块外壳搭 `shell64` 仍 3.8× 于旧 1.1；官方摆放全量重跑与最终数字以 [SCENARIOS.md](../benchmark-suite/results/v1.1/SCENARIOS.md) §3.8 与 [ROUND2_BENCH.md](../benchmark-suite/results/v1.1/ROUND2_BENCH.md) §9 为准。",
              "**A+ 增量 block 修复版**（最终 `SealEngine` `31E58568…D206`，19:21:11）把逐块拆墙 `shell200` 从 4,970 降到 **177.9–209 ms**（纯 1.1 129.4；仍约 1.4–1.6×）、`shell128` **46.8 ms**（纯 46.4，持平）、`shell64` **14.9–28.3 ms**（纯 16.1）；随机批拆 `shell200` **85.5 ms**（纯 184.3，更快）、`shell128` 32.1（纯 52.1）；单格 A+1 **0.005–0.08 ms**；逐块外壳搭 `shell64` 405.5 ms（纯 379）、拆 1,464 ms（A− 主导）。**剩余**：补回阴影 0.25–1.67 ms（纯 0.29/0.19/0.93，改进有限）；逐块拆墙 shell64/200 仍约 1–1.6× 纯 1.1。官方摆放全量重跑与最终数字见 [SCENARIOS.md](../benchmark-suite/results/v1.1/SCENARIOS.md) §3.8 与 [ROUND2_BENCH.md](../benchmark-suite/results/v1.1/ROUND2_BENCH.md) §9。")
write(p, s)
print("README.md ok")

p = "starbeam/README.en.md"
s = read(p)
s = s.replace("**the A+ incremental-block fix is done in `twolevel` (source 19:21) and is being integrated/relinked by lead**. The following builds are **pre-A+-fix references**: `starbeam-standalone/target/Starbeam-1.1-standalone.jar` 378,463 B / SHA256 `BFC37F78…4E0C` (19:17:40, includes R512) and `starbeam-paper/target/Starbeam-1.1.jar` 391,078 B / `BED3C124…C4D` (19:00:30); **final hashes, standalone reruns and the `dist/` sync follow lead/standalone-core's final builds**;",
              "**final A+ incremental-block fix build (19:31:24)**: `starbeam-paper/target/Starbeam-1.1.jar` **395,017 B / SHA256 `3A958206015C0164AA7C3C6FFAB55A7FEC2119BB1515BC08674F5391D7BA9802`**; `starbeam-standalone/target/Starbeam-1.1-standalone.jar` 381,733 B / SHA256 `C85D464C5EEBAF8449BE631A9711D4A0642B6304D445EDB744264A9C5E909747` (19:31; may change after standalone-core's final rerun); `dist/` and `SHA256SUMS.txt` are synced by lead after 20:05;")
s = s.replace("The 19:23 `TwoLevelBench aplus` run of the incremental-block fix brings per-block wall destroy to **458.6 ms** (`shell200`), random-batch break to **186.5 ms**, single A+1 to **0.032 ms**, shadow repair to **2.37 ms**; remaining regressions vs old 1.1: A+1 ≈3.7×, shadow repair ≈6×, per-block shell build `shell64` 1,443 ms (3.8×) / destroy 3,093 ms (2.1×).",
              "The final incremental-block fix (`31E58568…D206`) brings per-block wall destroy to **177.9–209 ms** (`shell200`; pure 1.1 129.4), **46.8 ms** (`shell128`; pure 46.4), **14.9–28.3 ms** (`shell64`; pure 16.1); random-batch break to **85.5 / 32.1 / 19.5–23.2 ms**; single A+1 to **0.005–0.08 ms**; per-block shell build `shell64` 405.5 ms (pure 379), destroy 1,464 ms (A−-dominated: 3,843 floods). Remaining: shadow repair 0.25–1.67 ms (pure 0.29/0.19/0.93; limited gain, noisy); per-block wall destroy shell64/200 still ≈1–1.6× pure 1.1.")
write(p, s)
print("README.en ok")

# ---------- 4. IMPLEMENTATION ----------
p = "starbeam/IMPLEMENTATION.md"
s = read(p)
s = s.replace("**A+ 增量 block 修复版**已由 twolevel-proto 完成（19:21 源），lead 正在合入主仓并重建；**以下构建为 pre-A+-fix 参考**：`starbeam-standalone/target/Starbeam-1.1-standalone.jar` 378,463 B / SHA256 `BFC37F78…4E0C`（19:17:40，含 R512）、`starbeam-paper/target/Starbeam-1.1.jar` 391,078 B / `BED3C124…C4D`（19:00:30）；**最终哈希、standalone 重跑结果与 dist 同步以 lead/standalone-core 的最终构建为准**",
              "**A+ 增量 block 修复版**已由 twolevel-proto 完成并集成（19:21 源）；**最终构建（19:31:24）：** `starbeam-paper/target/Starbeam-1.1.jar` 395,017 B / SHA256 `3A958206015C0164AA7C3C6FFAB55A7FEC2119BB1515BC08674F5391D7BA9802`；`starbeam-standalone/target/Starbeam-1.1-standalone.jar` 381,733 B / SHA256 `C85D464C5EEBAF8449BE631A9711D4A0642B6304D445EDB744264A9C5E909747`（standalone-core 重跑后可能再变）；`dist/` 与 `SHA256SUMS.txt` 由 lead 在 20:05 后同步")
s = s.replace("全 reactor **171 tests 全绿**：core 9 + reference 12 + engine 106 + bridge 20 + standalone 20（含 R512TorusTest 5）+ paper 4；smoke 38/38。", "全 reactor **172 tests 全绿**：core 9 + reference 12 + engine 107 + bridge 20 + standalone 20（含 R512TorusTest 5）+ paper 4（最终 A+ 修复构建 19:31:24，exit 0）；smoke 38/38。")
s = s.replace("engine 106 = 原 93 + `SealEngineFastNegationTest` 7 + `TwoLevelOwnershipTest` 6；`SealEngineFloodTest` 14（3 段按快否定更新）", "engine 107 = 原 93 + `SealEngineFastNegationTest` 7 + `TwoLevelOwnershipTest` 7（+ A+ 增量归属测试）；`SealEngineFloodTest` 14（3 段按快否定更新）；Path B-only tree 149")
s = s.replace("A+ 增量 block 修复进行中，最终数字以 ROUND2_BENCH §9 / SCENARIOS §3.8 为准。", "A+ 增量 block 修复版（最终 `31E58568…`）：逐块拆墙 shell200 4,970→**177.9–209 ms**（纯 129.4；约 1.4–1.6×）、shell128 46.8（纯 46.4）、shell64 14.9–28.3（纯 16.1）；随机批拆 shell200 85.5（纯 184）；单格 A+1 0.005–0.08 ms；逐块外壳搭 shell64 405.5（纯 379）/拆 1,464（A− 主导）；补回阴影 0.25–1.67 ms（仍与纯有差距、噪声大）。最终数字以 ROUND2_BENCH §9.5 / SCENARIOS §3.8 为准。")
write(p, s)
print("IMPLEMENTATION ok")

# ---------- 5. MAINTAINING ----------
p = "starbeam/MAINTAINING.md"
s = read(p)
s = s.replace("A+ 增量 block 修复版**已由 twolevel-proto 完成（19:21 源）；**最终构建（19:31:24）：**", "A+ 增量 block 修复版**已由 twolevel-proto 完成并集成（19:21 源）；**最终构建（19:31:24）：**")
s = s.replace("A+ 增量 block 修复进行中，最终数字以 ROUND2_BENCH §9 / SCENARIOS §3.8 为准。", "A+ 增量 block 修复版（`31E58568…`）已基本恢复：逐块拆墙 shell200 4,970→178–209 ms（纯 129；约 1.4–1.6×）、shell128 46.8（纯 46.4）、shell64 14.9–28.3（纯 16.1）；随机批拆 85.5（纯 184）；单格 A+1 0.005–0.08 ms；逐块外壳搭 shell64 405.5（纯 379）/拆 1,464（A− 主导）；补回阴影 0.25–1.67 ms（残留、噪声大）。最终数字以 ROUND2_BENCH §9.5 / SCENARIOS §3.8 为准。")
s = s.replace("`starbeam-paper/target/Starbeam-1.1.jar`（391,078 B，SHA256 `BED3C124…C4D`）", "`starbeam-paper/target/Starbeam-1.1.jar`（395,017 B，SHA256 `3A958206…9802`，19:31:24 最终构建）")
s = s.replace("`starbeam-standalone/target/Starbeam-1.1-standalone.jar`（381,733 B / `C85D464C…9747`）", "`starbeam-standalone/target/Starbeam-1.1-standalone.jar`（381,733 B / `C85D464C…9747`）")
s = s.replace("最终 clean package 19:00:30 exit 0，172 tests 全绿；最终构建 `starbeam-paper/target/Starbeam-1.1.jar`（391,078 B / `BED3C124…C4D`）", "最终 clean package 19:31:24 exit 0，172 tests 全绿；最终构建 `starbeam-paper/target/Starbeam-1.1.jar`（395,017 B / `3A958206…9802`）")
s = s.replace("`dist/` 与 `SHA256SUMS.txt` 由 lead 同步。", "`dist/` 与 `SHA256SUMS.txt` 由 lead 在 20:05 后同步。")
write(p, s)
print("MAINTAINING ok")

# ---------- 6. docs/11 ----------
p = "starbeam/docs/11-v1.1-migration-and-plan.md"
s = read(p)
s = s.replace("最终 clean package 19:00:30 exit 0，**172 tests 全绿**（core 9 + reference 12 + engine 106 + bridge 20 + standalone 20 + paper 4）；最终构建 plugin jar 391,078 B / `BED3C124…C4D`、standalone jar 368,115 B / `FFE82EAB…A55D`。",
              "最终 clean package **19:31:24** exit 0，**172 tests 全绿**（core 9 + reference 12 + engine 107 + bridge 20 + standalone 20 + paper 4）；最终构建 plugin jar **395,017 B / `3A958206…9802`**、standalone jar 381,733 B / `C85D464C…9747`（standalone-core 重跑后可能再变）。")
s = s.replace("| 最终引擎（Path B 两级归属 + 快否定） | **完成/冻结** | `SealEngine.java` `31E58568…D206`（A+ 修复版）、`PageBlocks.java` 新增", "| 最终引擎（Path B 两级归属 + 快否定 + A+ 增量 block 修复） | **完成/冻结** | `SealEngine.java` `31E58568…D206`（19:21:11；初版 `6B9F58F5…`）、`PageBlocks.java` 新增")
s = s.replace("`starbeam-bridge`（20 tests）、`starbeam-standalone`（20 tests，含 R512TorusTest 5）；Paper 改 import bridge 并 shade；171 tests 全绿；clean package 19:00:30 exit 0", "`starbeam-bridge`（20 tests）、`starbeam-standalone`（20 tests，含 R512TorusTest 5）；Paper 改 import bridge 并 shade；**172 tests 全绿**；clean package 19:31:24 exit 0（A+ 修复版）")
s = s.replace("plugin `starbeam-paper/target/Starbeam-1.1.jar` 391,078 B / `BED3C124…C4D`；standalone `378,463 B` / `BFC37F78…4E0C`（19:17:40）", "plugin `starbeam-paper/target/Starbeam-1.1.jar` **395,017 B / `3A958206…9802`**（19:31:24）；standalone `381,733 B` / `C85D464C…9747`（19:31 构建；standalone-core 重跑后可能再变）")
s = s.replace("| R7 | 历史遗留（第一轮）", "| R7 | 历史遗留（第一轮）")
# append a short note in R8 about diagnostics
s = s.replace("| R8 | 构建产物同步/tag | `dist/Starbeam-1.1.jar`、`SHA256SUMS.txt` 同步最终构建；`v1.1` tag/commit | 待 lead |", "| R8 | 构建产物同步/tag | `dist/Starbeam-1.1.jar`、`SHA256SUMS.txt` 同步最终构建；`v1.1` tag/commit | 待 lead |\n| R9 | Paper 诊断锁修复（最终构建） | `/starbeam status`/`regions` 不在 worker 忙时抢引擎锁；`audit`/`auditdeep` 异步（避免 watchdog early-warning；`SealEngine.statsLine()` 同步锁 + 主线程轮询曾在 19:00 pre-fix 压测中把 tick 拖到 ~4 TPS） | 已修（19:31 构建）；stress-live 最终 matrix 重测中 |")
write(p, s)
print("docs11 ok")

# ---------- 7. top README + benchmark-suite README + docs10 ----------
for p in ["README.md", "benchmark-suite/README.md"]:
    s = read(p)
    s = s.replace("`SealEngine.java` SHA256 `31E58568…D206`（A+ 增量 block 修复版；初版 `6B9F58F5…`）", "`SealEngine.java` SHA256 `31E58568…D206`（A+ 增量 block 修复版；初版 `6B9F58F5…`）")
    write(p, s)
print("top/bench README ok (no-op)")
