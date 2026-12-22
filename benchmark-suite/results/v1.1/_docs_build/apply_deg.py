# -*- coding: utf-8 -*-
import os
ROOT = r"C:\Users\tenfr\Documents\deepseek-harness\第四工作区\starbeam-project"
os.chdir(ROOT)
p = "benchmark-suite/results/v1.1/DEGRADATION.md"
lines = open(p, encoding="utf-8").read().split("\n")
new = open("benchmark-suite/results/v1.1/_docs_build/archive/deg_aplus_final.md", encoding="utf-8").read().rstrip("\n").split("\n")
# find start/end indices
start = next(i for i, l in enumerate(lines) if l.startswith("**A+ 修复版（增量 block；`TwoLevelBench aplus`"))
end = next(i for i, l in enumerate(lines) if l.startswith("### 10. 内存"))
lines = lines[:start] + new + [""] + lines[end:]
s = "\n".join(lines)

old24_prefix = "- **A+ 往已有大页加 A 格（Path B 初版的主要回退；已部分修复）**："
new24 = ("- **A+ 往已有大页加 A 格（Path B 初版的主要回退；最终修复版已恢复大部分）**：初版 `reblockPages` 对“新增 A 的页”整页重算并重写该页所有块的格索引（约 0.1–0.3 ms/页）。官方摆放同轮对比（初版）：单格 A+1 `shell200` 0.0087→**0.168 ms**（16×）、补回阴影 0.125→1.87 ms、逐块拆墙 `shell200` 111→**4,970 ms**（45×）、`shell128` 29→2,473（84×）、随机批拆 `shell200` 157→5,591（36×）、逐块外壳搭 `shell64` 379→1,689。**最终 A+ 增量 block 修复版**（`SealEngine` `31E58568…D206`；同 bench `PATHB_REPORT_A_PLUS.md`）：逐块拆墙 `shell200` **177.9–209 ms**（纯 1.1 129.4；约 1.4–1.6×）、`shell128` 46.8（纯 46.4）、`shell64` 14.9–28.3（纯 16.1）；随机批拆 `shell200` 85.5（纯 184.3）；单格 A+1 0.005–0.08 ms；逐块外壳搭 shell64 405.5（纯 379）/拆 1,464（A− 主导）。**剩余**：补回阴影 0.25–1.67 ms（纯 0.29/0.19/0.93，仍有差距、噪声大）；逐块拆墙 shell64/200 约 1–1.6× 纯 1.1；随机批拆 shell64 约 2×。初版 45–84× 的回退已消除；完整对照见 §二.9。")
for i, l in enumerate(lines):
    if l.startswith(old24_prefix):
        lines[i] = new24
        break
# heading
for i, l in enumerate(lines):
    if l.startswith("### 9. A+ 往已有大页加 A 格：Path B 初版的主要回退（A+ 修复中）"):
        lines[i] = "### 9. A+ 往已有大页加 A 格：Path B 初版的回退与增量 block 修复（最终）"
        break
# line 66 "路径 B 的代价" add fix status — find bullet
for i, l in enumerate(lines):
    if l.startswith("- **路径 B 的代价**"):
        lines[i] = l.replace("原型轮的 “A+ 小恢复回退” 在旧摆放的 `TwoLevelBench` 没有复现（2.56 vs 2.53 ms），但在官方摆放全量里 **A+ 往已有大页加 A 格普遍变慢**（见 §二.9 与 §二.10）——`TwoLevelBench` 没测单格 A+1 与逐块拆墙，所以当时没暴露。",
                              "原型轮的 “A+ 小恢复回退” 在旧摆放的 `TwoLevelBench` 没有复现（2.56 vs 2.53 ms），但官方摆放全量里 **A+ 往已有大页加 A 格在初版普遍变慢**；最终 A+ 增量 block 修复版（`31E58568…`）已把逐块拆墙/随机批拆/单格 A+1 拉回同量级（见 §二.9）——`TwoLevelBench` 最初没测单格 A+1 与逐块拆墙，所以当时没暴露。")
        break
open(p, "w", encoding="utf-8", newline="\n").write("\n".join(lines))
print("DEGRADATION updated; lines", len(lines))
