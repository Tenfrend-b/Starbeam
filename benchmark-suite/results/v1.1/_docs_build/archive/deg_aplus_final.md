**A+ 修复版（增量 block；最终 `SealEngine` `31E58568…D206`，`TwoLevelBench aplus`，旧 1024³/base0 摆放，`bench-round2/pathb/PATHB_REPORT_A_PLUS.md` + `pathb-aplus-{new,prefix,pure11}.txt`；官方摆放全量重跑前的同 bench 证据）：**

| 动作（同 bench） | 纯 1.1（`pathb-aplus-pure11`） | Path B 初版（`pathb-aplus-prefix`） | **A+ 修复版（增量 block）** | 读法 |
|---|---:|---:|---:|---|
| 逐块拆墙 `shell64` / `shell128` / `shell200` | 16.1 / 46.4 / 129.4 ms | 236 / 618–1,201 / 2,433–5,330 ms | **14.9–28.3 / 46.8 / 177.9–209 ms** | 初版的 13–27× 回退基本消除；`shell128` 持平、`shell64` 持平；`shell200` 仍约 **1.4–1.6×** 纯 1.1 |
| 随机 64 块一批拆 `shell64` / `shell128` / `shell200` | 9.3 / 52.1 / 184.3 ms | 55–93 / 686 / 1,794 ms | **19.5–23.2 / 32.1 / 85.5 ms** | `shell200`/`shell128` 比纯 1.1 更快；`shell64` 约 2× 慢 |
| 单格 A+1 `shell64` / `shell128` / `shell200` | 0.030 / 0.017 / 0.020 ms | 0.115 / 0.081 / 0.041 ms | **0.080 / 0.010 / 0.005 ms** | 回到甚至快于纯 1.1（噪声内） |
| 补回阴影 `shell64` / `shell128` / `shell200` | 0.29 / 0.19 / 0.93 ms | 0.53 / 1.37 / 1.51 ms（同 harness；官方摆放 1.59/4.86/5.82） | **0.25 / 0.71 / 1.67 ms**（5-rep 隔离中位 0.83/0.77/1.03；噪声大） | 初版明显改善，但**仍与纯 1.1 有差距（尤其 200³）**；owner 重写 50,688→198 格但页内 DSU/HashMap 固定成本仍在 |
| 逐块外壳搭 / 拆 `shell64`（23,816 格） | 未测 | 1,689 / 2,944 ms | **405.5 / 1,464 ms** | 搭回到约旧 1.1 水平（旧 379）；拆是 **A− shadow flood 主导**（3,843 次 flood），非 A+ 问题（旧 1,446） |
| 逐块砌墙（A−）`shell64` / `shell128` / `shell200` | 566 / 2,057 / 6,183 ms | 同 fast-negation 引擎 | **36–42 / 143.5 / 605.9 ms**（fast 3,819/25、15,795/81、39,035/169；splits=1） | A− 路径不变、仍远快于纯 1.1 |

- `ownerCells` 大降：`wall_perblock_destroy/shell200` 39,204 步 **196,020**（初版 148,015,152，755× 少；≈5 格/步）；`wall_randbatch_break/shell200` 196,020（初版 121,640,340）；单格 A+1 **1**（初版 4,096）；`shadow_repair/shell200` **198**（初版 50,688）；`shell_perblock_build` 64³ 238,328（只重写新格）。A+ 整墙恢复/开门未在最终 clean run 单独重计时；同路径 ownerCells 200³ 627,264→**196,020**、shell64 61,504→30,752，全部归属测试绿。
- **剩余 tradeoff**：补回阴影仍慢于纯 1.1（0.25–1.67 vs 0.29/0.19/0.93 ms，噪声大）；逐块拆墙 `shell64`/`shell200` 约 1–1.6× 纯 1.1；随机批拆 `shell64` 约 2×；`shell_perblock_destroy` 是 A− 主导（非 A+）。相比初版 45–84× 的回退，修复版已把 A+ 拉回“同量级/略慢”，不再是数量级问题。官方摆放全量（`round2_new_*`）由 bench-expand 用最终 jar 重跑，最终数字以 `ROUND2_BENCH.md` §9.5 与 `SCENARIOS.md` §3.8 为准。
