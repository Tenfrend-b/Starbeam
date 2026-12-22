# -*- coding: utf-8 -*-
import os
os.chdir(r"C:\Users\tenfr\Documents\deepseek-harness\第四工作区\starbeam-project")

def repl(p, pairs):
    s = open(p, encoding="utf-8").read()
    n = 0
    for a, b in pairs:
        if a in s:
            s = s.replace(a, b)
            n += 1
    open(p, "w", encoding="utf-8", newline="\n").write(s)
    print(p, "hits", n)

repl("starbeam/README.md", [
    ("**A+ 增量 block 修复版**已由 twolevel-proto 完成（19:21 源），lead 正在合入主仓并重建；**最终 A+ 修复版构建（19:31:24）：**", "**A+ 增量 block 修复版**已由 twolevel-proto 完成（19:21 源）并集成；**最终 A+ 修复版构建（19:31:24）：**"),
    ("（19:31 构建；standalone-core 重跑后可能再变，以它最终为准）", "（19:31:21 构建；standalone-core 已用最终引擎重跑 smoke/bench/geometries/R512，172 tests 全绿、smoke 38/38）"),
    ("`dist/` 与 `SHA256SUMS.txt` 由 lead 在 20:05 后同步（`dist/Starbeam-1.1.jar` 以同步后的最终文件为准）；`dist/Starbeam-1.0.jar` 保留为历史 1.0；`dist/` 与 `SHA256SUMS.txt` 以最终同步为准）。", "`dist/` 与 `SHA256SUMS.txt` 由 lead 在 20:05 后同步（`dist/Starbeam-1.1.jar` 以同步后的最终文件为准）；`dist/Starbeam-1.0.jar` 保留为历史 1.0。"),
])
repl("starbeam/README.en.md", [
    ("mvn -o test                                    # 172 tests (pre-A+-fix reference): core 9 + reference 12 + engine 106 + bridge 20 + standalone 20 (incl. R512TorusTest 5) + paper 4",
     "mvn -o test                                    # 172 tests: core 9 + reference 12 + engine 107 + bridge 20 + standalone 20 (incl. R512TorusTest 5) + paper 4"),
    ("(19:31; may change after standalone-core's final rerun)", "(19:31:21; standalone-core reran smoke/bench/geometries/R512 on the final engine; 172 tests green, smoke 38/38)"),
])
repl("starbeam/CHANGELOG.md", [
    ("The official-placement full rerun and final numbers follow `SCENARIOS.md` §3.8 / `ROUND2_BENCH.md` §9; standalone/R512/172-test figures are pre-A+-fix references (`SealEngine` 6B9F58F5) until the final rebuild.",
     "The official-placement full rerun (`round2_new_*`, 19:35) and final numbers are in `SCENARIOS.md` §3.8 / `ROUND2_BENCH.md` §9.5 (per-block wall destroy shell200 526.6 ms, random-batch break 126.5 ms, A+1 0.011 ms, shadow repair 0.198 ms); standalone/R512/172-test figures are final (standalone jar `C85D464C…9747`, 172 tests, smoke 38/38)."),
])
repl("starbeam/docs/12-round2-algorithms.md", [
    ("A+ 增量 block 修复进行中，最终数字待更新。其他代价（fast-negation miss、小基线）同上。", "A+ 增量 block 修复版（`31E58568…`）已把回退基本拉回（见上）；其他代价（fast-negation miss、小基线）同上。"),
])
# STATUS + r512 final
repl("benchmark-suite/results/v1.1/_docs_build/STATUS.txt", [
    ("R512 的 open-world 薄壳主结果与 17-geometry standalone 数字为 **pre-A+-fix 参考**（standalone-core 正在用最终 jar 重跑，最终以它为准）；",
     "R512（open-world 薄壳主结果 1,216 ms 基线 vs solid-rock 38,153 ms）与 17-geometry standalone 数字为 **最终 A+-fixed 引擎**（standalone jar `C85D464C…`；19:34–19:37 重跑，smoke 38/38）；"),
])
# docs/11 R8 status
repl("starbeam/docs/11-v1.1-migration-and-plan.md", [
    ("standalone `381,733 B` / `C85D464C…9747`（19:31 构建；standalone-core 重跑后可能再变）", "standalone `381,733 B` / `C85D464C…9747`（19:31:21 构建；standalone-core 已用最终引擎重跑 smoke/bench/geometries/R512，172 tests 全绿）"),
    ("| R8 | 构建产物同步/tag | `dist/Starbeam-1.1.jar`、`SHA256SUMS.txt` 同步最终构建；`v1.1` tag/commit | 待 lead |", "| R8 | 构建产物同步/tag | `dist/Starbeam-1.1.jar`（最终构建 395,017 B / `3A958206…9802`）、`SHA256SUMS.txt` 同步；`v1.1` tag/commit | 待 lead（20:05 后） |"),
])
# IMPLEMENTATION/MAINTAINING remove "may change" wording
for p in ["starbeam/IMPLEMENTATION.md", "starbeam/MAINTAINING.md"]:
    s = open(p, encoding="utf-8").read()
    s = s.replace("（standalone-core 重跑后可能再变）", "（standalone-core 已用最终引擎重跑：smoke 38/38、172 tests 全绿；SHA256 见上）")
    s = s.replace("（standalone-core 重跑后可能再变）；", "（standalone-core 已用最终引擎重跑：smoke 38/38、172 tests 全绿）；")
    open(p, "w", encoding="utf-8", newline="\n").write(s)
print("IMPLEMENTATION/MAINTAINING cleaned")
