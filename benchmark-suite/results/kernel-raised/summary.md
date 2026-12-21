# Kernel benchmark — relaxed caps (8,000,000) 结果与 cadence 实测

> 由 `bench.Main --mode merge --caps relaxed` 从 `results/kernel-raised/summary.csv` 自动生成；原始每 tick 在 `raw.csv`，校验在 `validation.csv`，矩阵在 `matrix.csv`，cadence 在 `cadence.csv` / `cadence_ticks.csv`，CPU 模型输入在 `cpu_model_inputs.csv`，精简结论在 `KEY_FINDINGS.md`。  
> 生成时间：2026-12-20 19:03:32；Java 21.0.4；OS Windows 11；逻辑 CPU 16。  
> **relaxed 语义**：仅模组 runner 体积上限提高到 **8,000,000**（GC5、Northstar、AdAstra、beyond-oxygen），覆盖 shell200 的 7,762,392 格；Northstar 仍 **128 dequeued cells/tick**、max 4096 checks/tick、checkDelay=20（只提高 `maximumSealed`）；Starbeam/naive 不变。  
> **JVM 规则**：每个 engine 独立 JVM：`-Xmx4g -XX:+UseSerialGC` + 每次 run 后计时区外 `System.gc()`（同原矩阵）。warmup=1；baseline 2 个正式 reps，其余 1 个（`runs` 列）。  
> **口径**：仍是纯 Java 算法核基准（整格近似、无世界/调度/网络），不是模组 jar 端到端；模组超限失败在本轮应基本消失，但单次完整扫描可能很慢/内存很大（见各表 note 与 KEY_FINDINGS.md 的失败/跳过说明）。共 274 次正式 run。

## 1. baseline — 完整单次调用成本（relaxed）

`main_ms` = 首次完整构建/扫描的中位耗时：Starbeam `rebuildIndexFromMap`；GC5 首次全量 BFS（单 sealer）；Northstar 从 begin 到首次 `onSealComplete` 的逐 tick 之和（`rounds=1`；`settle_ticks=0`；`main_ticks` 见 summary.csv）；AdAstra 首次 FloodFill；beyond-oxygen 首次 bake；naive 首次全扫。`init_ms` 不含在 main_ms（Starbeam map 构建）。`cells` = 工作集大小（GC5 blocksToSeal / Northstar visited / AdAstra filled / beyond newBlocks（不含 vent）/ naive visited / Starbeam A）。

| geometry | engine | runs | init_ms | main_ms | range | rounds | sealed | completed | cells | A | groups | cap | note |
|---|---|---|---|---|---|---|---|---|---|---|---|---|---|
| box5 | starbeam | 2 | 0.6670 | 1.8423 | 1.8178~1.8668 | 1 | 1 | 1 | 125 | 125 | 1 | -1 | A=125 groups=1 / initial index build / first full scan |
| box5 | gc5 | 2 | 0.0012 | 0.5602 | 0.4835~0.6369 | 1 | 1 | 1 | 125 |  |  | 8000000 | sealed: blocks=125 <= cap 8000000 / initial index build / first full scan |
| box5 | northstar | 2 | 0.0057 | 1.3958 | 1.1823~1.6093 | 1 | 1 | 1 | 125 |  |  | 8000000 | sealed: visited=125 <= cap 8000000 / initial index build / first full scan |
| box5 | adastra | 2 | 0.0010 | 113.9819 | 98.1930~129.7707 | 1 | 0 | 1 | 125 |  |  | 8000000 | queue exhausted; filled=125 (< limit 8000000); no sealed verdict / initial index build / first full scan |
| box5 | beyondoxygen | 2 | 0.0022 | 0.7673 | 0.6911~0.8435 | 1 | 1 | 1 | 124 |  |  | 8000000 | bake ok: newBlocks=124 (< LIMIT 8000000); hermetic=true / initial index build / first full scan |
| box5 | naive | 2 | 0.0012 | 0.1354 | 0.0839~0.1868 | 1 | 1 | 1 | 125 |  |  | -1 | sealed: visited=125 cells, all inside original interior / initial index build / first full scan |
| box10 | starbeam | 2 | 0.4403 | 6.7141 | 4.3146~9.1136 | 1 | 1 | 1 | 1000 | 1000 | 1 | -1 | A=1000 groups=1 / initial index build / first full scan |
| box10 | gc5 | 2 | 0.0009 | 0.5297 | 0.5281~0.5312 | 1 | 1 | 1 | 1000 |  |  | 8000000 | sealed: blocks=1000 <= cap 8000000 / initial index build / first full scan |
| box10 | northstar | 2 | 0.0038 | 4.1610 | 3.3852~4.9368 | 1 | 1 | 1 | 1000 |  |  | 8000000 | sealed: visited=1000 <= cap 8000000 / initial index build / first full scan |
| box10 | adastra | 2 | 0.0006 | 101.1956 | 83.8636~118.5276 | 1 | 0 | 1 | 1000 |  |  | 8000000 | queue exhausted; filled=1000 (< limit 8000000); no sealed verdict / initial index build / first full scan |
| box10 | beyondoxygen | 2 | 0.0013 | 2.7036 | 2.5773~2.8299 | 1 | 1 | 1 | 999 |  |  | 8000000 | bake ok: newBlocks=999 (< LIMIT 8000000); hermetic=true / initial index build / first full scan |
| box10 | naive | 2 | 0.0008 | 0.0804 | 0.0232~0.1376 | 1 | 1 | 1 | 1000 |  |  | -1 | sealed: visited=1000 cells, all inside original interior / initial index build / first full scan |
| box16 | starbeam | 2 | 0.4315 | 4.4174 | 2.4153~6.4195 | 1 | 1 | 1 | 4096 | 4096 | 1 | -1 | A=4096 groups=1 / initial index build / first full scan |
| box16 | gc5 | 2 | 0.0008 | 1.6884 | 1.6699~1.7068 | 1 | 1 | 1 | 4096 |  |  | 8000000 | sealed: blocks=4096 <= cap 8000000 / initial index build / first full scan |
| box16 | northstar | 2 | 0.0038 | 5.1100 | 4.8536~5.3664 | 1 | 1 | 1 | 4096 |  |  | 8000000 | sealed: visited=4096 <= cap 8000000 / initial index build / first full scan |
| box16 | adastra | 2 | 0.0008 | 114.4078 | 112.6146~116.2010 | 1 | 0 | 1 | 4096 |  |  | 8000000 | queue exhausted; filled=4096 (< limit 8000000); no sealed verdict / initial index build / first full scan |
| box16 | beyondoxygen | 2 | 0.0012 | 1.7825 | 1.1716~2.3934 | 1 | 1 | 1 | 4095 |  |  | 8000000 | bake ok: newBlocks=4095 (< LIMIT 8000000); hermetic=true / initial index build / first full scan |
| box16 | naive | 2 | 0.0012 | 0.3507 | 0.1638~0.5375 | 1 | 1 | 1 | 4096 |  |  | -1 | sealed: visited=4096 cells, all inside original interior / initial index build / first full scan |
| box18 | starbeam | 2 | 0.2750 | 4.6731 | 4.6586~4.6875 | 1 | 1 | 1 | 5832 | 5832 | 1 | -1 | A=5832 groups=1 / initial index build / first full scan |
| box18 | gc5 | 2 | 0.0006 | 1.4390 | 1.1830~1.6950 | 1 | 1 | 1 | 5832 |  |  | 8000000 | sealed: blocks=5832 <= cap 8000000 / initial index build / first full scan |
| box18 | northstar | 2 | 0.0036 | 3.3290 | 2.2650~4.3931 | 1 | 1 | 1 | 5832 |  |  | 8000000 | sealed: visited=5832 <= cap 8000000 / initial index build / first full scan |
| box18 | adastra | 2 | 0.0008 | 106.4184 | 106.3530~106.4838 | 1 | 0 | 1 | 5832 |  |  | 8000000 | queue exhausted; filled=5832 (< limit 8000000); no sealed verdict / initial index build / first full scan |
| box18 | beyondoxygen | 2 | 0.0012 | 2.2939 | 2.2351~2.3527 | 1 | 1 | 1 | 5831 |  |  | 8000000 | bake ok: newBlocks=5831 (< LIMIT 8000000); hermetic=true / initial index build / first full scan |
| box18 | naive | 2 | 0.0014 | 0.0772 | 0.0538~0.1005 | 1 | 1 | 1 | 5832 |  |  | -1 | sealed: visited=5832 cells, all inside original interior / initial index build / first full scan |
| box32 | starbeam | 2 | 1.1491 | 26.5671 | 24.8829~28.2513 | 1 | 1 | 1 | 32768 | 32768 | 1 | -1 | A=32768 groups=1 / initial index build / first full scan |
| box32 | gc5 | 2 | 0.0009 | 13.4498 | 11.5037~15.3959 | 1 | 1 | 1 | 32768 |  |  | 8000000 | sealed: blocks=32768 <= cap 8000000 / initial index build / first full scan |
| box32 | northstar | 2 | 0.0030 | 17.9368 | 16.3859~19.4877 | 1 | 1 | 1 | 32768 |  |  | 8000000 | sealed: visited=32768 <= cap 8000000 / initial index build / first full scan |
| box32 | adastra | 2 | 0.0010 | 129.0796 | 122.4284~135.7308 | 1 | 0 | 1 | 32768 |  |  | 8000000 | queue exhausted; filled=32768 (< limit 8000000); no sealed verdict / initial index build / first full scan |
| box32 | beyondoxygen | 2 | 0.0012 | 36.9713 | 12.4986~61.4439 | 1 | 1 | 1 | 32767 |  |  | 8000000 | bake ok: newBlocks=32767 (< LIMIT 8000000); hermetic=true / initial index build / first full scan |
| box32 | naive | 2 | 0.0015 | 0.5558 | 0.5356~0.5759 | 1 | 1 | 1 | 32768 |  |  | -1 | sealed: visited=32768 cells, all inside original interior / initial index build / first full scan |
| shell64 | starbeam | 2 | 2.1388 | 98.2058 | 83.2133~113.1983 | 1 | 1 | 1 | 238328 | 238328 | 1 | -1 | A=238328 groups=1 / initial index build / first full scan |
| shell64 | gc5 | 2 | 0.0007 | 256.2851 | 245.0328~267.5374 | 1 | 1 | 1 | 238328 |  |  | 8000000 | sealed: blocks=238328 <= cap 8000000 / initial index build / first full scan |
| shell64 | northstar | 2 | 0.0043 | 135.9023 | 124.7263~147.0782 | 1 | 1 | 1 | 238328 |  |  | 8000000 | sealed: visited=238328 <= cap 8000000 / initial index build / first full scan |
| shell64 | adastra | 2 | 0.0014 | 372.3522 | 355.2533~389.4511 | 1 | 0 | 1 | 238328 |  |  | 8000000 | queue exhausted; filled=238328 (< limit 8000000); no sealed verdict / initial index build / first full scan |
| shell64 | beyondoxygen | 2 | 0.0017 | 249.5290 | 247.9937~251.0642 | 1 | 1 | 1 | 238327 |  |  | 8000000 | bake ok: newBlocks=238327 (< LIMIT 8000000); hermetic=true / initial index build / first full scan |
| shell64 | naive | 2 | 0.0022 | 3.2182 | 3.1629~3.2734 | 1 | 1 | 1 | 238328 |  |  | -1 | sealed: visited=238328 cells, all inside original interior / initial index build / first full scan |
| shell128 | starbeam | 2 | 7.4479 | 670.3268 | 648.3859~692.2677 | 1 | 1 | 1 | 2000376 | 2000376 | 1 | -1 | A=2000376 groups=1 / initial index build / first full scan |
| shell128 | gc5 | 2 | 0.0010 | 9865.7836 | 9524.1263~10207.4409 | 1 | 1 | 1 | 2000376 |  |  | 8000000 | sealed: blocks=2000376 <= cap 8000000 / initial index build / first full scan |
| shell128 | northstar | 2 | 0.0052 | 1545.3313 | 1517.6353~1573.0273 | 1 | 1 | 1 | 2000376 |  |  | 8000000 | sealed: visited=2000376 <= cap 8000000 / initial index build / first full scan |
| shell128 | adastra | 2 | 0.0009 | 6038.1099 | 5156.9732~6919.2466 | 1 | 0 | 1 | 2000376 |  |  | 8000000 | queue exhausted; filled=2000376 (< limit 8000000); no sealed verdict / initial index build / first full scan |
| shell128 | beyondoxygen | 2 | 0.0015 | 8682.3597 | 8379.0111~8985.7083 | 1 | 1 | 1 | 2000375 |  |  | 8000000 | bake ok: newBlocks=2000375 (< LIMIT 8000000); hermetic=true / initial index build / first full scan |
| shell128 | naive | 2 | 0.0034 | 42.1809 | 40.7313~43.6305 | 1 | 1 | 1 | 2000376 |  |  | -1 | sealed: visited=2000376 cells, all inside original interior / initial index build / first full scan |
| shell200 | starbeam | 2 | 26.7800 | 3135.5754 | 3094.4729~3176.6778 | 1 | 1 | 1 | 7762392 | 7762392 | 1 | -1 | A=7762392 groups=1 / initial index build / first full scan |
| shell200 | gc5 | 1 | 0.0015 | 71376.0840 | 71376.0840~71376.0840 | 1 | 1 | 1 | 7762392 |  |  | 8000000 | sealed: blocks=7762392 <= cap 8000000 / initial index build / first full scan |
| shell200 | northstar | 1 | 0.0115 | 7673.5499 | 7673.5499~7673.5499 | 1 | 1 | 1 | 7762392 |  |  | 8000000 | sealed: visited=7762392 <= cap 8000000 / initial index build / first full scan |
| shell200 | adastra | 1 | 0.0012 | 45933.8549 | 45933.8549~45933.8549 | 1 | 0 | 1 | 7762392 |  |  | 8000000 | queue exhausted; filled=7762392 (< limit 8000000); no sealed verdict / initial index build / first full scan |
| shell200 | beyondoxygen | 1 | 0.0011 | 72522.2500 | 72522.2500~72522.2500 | 1 | 1 | 1 | 7762391 |  |  | 8000000 | bake ok: newBlocks=7762391 (< LIMIT 8000000); hermetic=true / initial index build / first full scan |
| shell200 | naive | 2 | 0.0033 | 417.9792 | 417.8958~418.0626 | 1 | 1 | 1 | 7762392 |  |  | -1 | sealed: visited=7762392 cells, all inside original interior / initial index build / first full scan |
| net4 | starbeam | 2 | 0.2976 | 1.9637 | 1.4801~2.4472 | 1 | 1 | 1 | 2808 | 2808 | 1 | -1 | A=2808 groups=1 / initial index build / first full scan |
| net4 | gc5 | 2 | 0.0008 | 0.6658 | 0.4403~0.8912 | 1 | 1 | 1 | 2808 |  |  | 8000000 | sealed: blocks=2808 <= cap 8000000 / initial index build / first full scan |
| net4 | northstar | 2 | 0.0014 | 1.1408 | 0.7461~1.5354 | 1 | 1 | 1 | 2808 |  |  | 8000000 | sealed: visited=2808 <= cap 8000000 / initial index build / first full scan |
| net4 | adastra | 2 | 0.0007 | 125.7623 | 80.5275~170.9971 | 1 | 0 | 1 | 2808 |  |  | 8000000 | queue exhausted; filled=2808 (< limit 8000000); no sealed verdict / initial index build / first full scan |
| net4 | beyondoxygen | 2 | 0.0009 | 0.8817 | 0.7616~1.0017 | 1 | 1 | 1 | 2807 |  |  | 8000000 | bake ok: newBlocks=2807 (< LIMIT 8000000); hermetic=true / initial index build / first full scan |
| net4 | naive | 2 | 0.0012 | 0.0665 | 0.0351~0.0979 | 1 | 1 | 1 | 2808 |  |  | -1 | sealed: visited=2808 cells, all inside original interior / initial index build / first full scan |
| dumbbell | starbeam | 2 | 0.2475 | 1.0227 | 0.8155~1.2298 | 1 | 1 | 1 | 1784 | 1784 | 2 | -1 | A=1784 groups=2 / initial index build / first full scan |
| dumbbell | gc5 | 2 | 0.0005 | 0.2188 | 0.1414~0.2962 | 1 | 1 | 1 | 892 |  |  | 8000000 | sealed: blocks=892 <= cap 8000000 / initial index build / first full scan |
| dumbbell | northstar | 2 | 0.0012 | 0.4226 | 0.2914~0.5537 | 1 | 1 | 1 | 892 |  |  | 8000000 | sealed: visited=892 <= cap 8000000 / initial index build / first full scan |
| dumbbell | adastra | 2 | 0.0007 | 137.6459 | 125.1055~150.1863 | 1 | 0 | 1 | 892 |  |  | 8000000 | queue exhausted; filled=892 (< limit 8000000); no sealed verdict / initial index build / first full scan |
| dumbbell | beyondoxygen | 2 | 0.0009 | 0.2237 | 0.1404~0.3069 | 1 | 1 | 1 | 891 |  |  | 8000000 | bake ok: newBlocks=891 (< LIMIT 8000000); hermetic=true / initial index build / first full scan |
| dumbbell | naive | 2 | 0.0012 | 0.0260 | 0.0256~0.0263 | 1 | 1 | 1 | 892 |  |  | -1 | sealed: visited=892 cells, all inside original interior / initial index build / first full scan |

## 2. 全部 raised 场景（relaxed）

`total_ms` = main + settle 的 compute 之和；`per_edit` = total/edit；`sealed_main` 是 main 最后 tick 的判定，`sealed_end` 是 settle 后判定；`rounds` 语义同 README（Starbeam=engine 调用次数；GC5/AdAstra/naive=扫描次数；Northstar=完成轮数；beyond=bake 次数）。`settle_ticks` 很大是 Northstar 在最后一次编辑后需要完整一轮 + 20 tick cooldown 才收敛（见 note / KEY_FINDINGS.md）。

| geometry | scenario | param | engine | runs | total_ms | range | main_ms | per_edit | p95 | steady20 | sealed_main | sealed_end | completed_end | rounds | settle_ticks | note |
|---|---|---|---|---|---|---|---|---|---|---|---|---|---|---|---|---|
| box5 | baseline |  | starbeam | 2 | 1.8423 | 1.8178~1.8668 | 1.8423 |  | 1.8423 | 36.8460 | 1 | 1 | 1 | 1 | 0 | A=125 groups=1 / initial index build / first full scan |
| box5 | baseline |  | gc5 | 2 | 0.5602 | 0.4835~0.6369 | 0.5602 |  | 0.5602 | 11.2040 | 1 | 1 | 1 | 1 | 0 | sealed: blocks=125 <= cap 8000000 / initial index build / first full scan |
| box5 | baseline |  | northstar | 2 | 1.3958 | 1.1823~1.6093 | 1.3958 |  | 1.3343 | 13.9580 | 1 | 1 | 1 | 1 | 0 | sealed: visited=125 <= cap 8000000 / initial index build / first full scan |
| box5 | baseline |  | adastra | 2 | 113.9819 | 98.1930~129.7707 | 113.9819 |  | 113.9819 | 2279.6370 | 0 | 0 | 1 | 1 | 0 | queue exhausted; filled=125 (< limit 8000000); no sealed verdict / initial index build / first full… |
| box5 | baseline |  | beyondoxygen | 2 | 0.7673 | 0.6911~0.8435 | 0.7673 |  | 0.7673 | 15.3460 | 1 | 1 | 1 | 1 | 0 | bake ok: newBlocks=124 (< LIMIT 8000000); hermetic=true / initial index build / first full scan |
| box5 | baseline |  | naive | 2 | 0.1354 | 0.0839~0.1868 | 0.1354 |  | 0.1354 | 2.7070 | 1 | 1 | 1 | 1 | 0 | sealed: visited=125 cells, all inside original interior / initial index build / first full scan |
| box5 | idle_1s |  | starbeam | 1 | 0.0000 | 0.0000~0.0000 | 0.0000 |  | 0.0000 | 0.0000 | 1 | 1 | 1 | 0 | 0 | baseline index built (unrecorded setup) / 20 idle ticks, no edits |
| box5 | idle_1s |  | gc5 | 1 | 0.3274 | 0.3274~0.3274 | 0.3274 |  | 0.0000 | 0.3274 | 1 | 1 | 1 | 1 | 0 | sealed: blocks=125 <= cap 8000000 / 20 idle ticks, no edits |
| box5 | idle_1s |  | northstar | 1 | 0.7363 | 0.7363~0.7363 | 0.7363 |  | 0.0118 | 0.7363 | 1 | 1 | 1 | 1 | 0 | sealed: visited=125 <= cap 8000000 / 20 idle ticks, no edits |
| box5 | idle_1s |  | adastra | 1 | 156.3668 | 156.3668~156.3668 | 156.3668 |  | 0.0000 | 156.3668 | 0 | 0 | 1 | 1 | 0 | queue exhausted; filled=125 (< limit 8000000); no sealed verdict / 20 idle ticks, no edits |
| box5 | idle_1s |  | beyondoxygen | 1 | 0.0000 | 0.0000~0.0000 | 0.0000 |  | 0.0000 | 0.0000 | 1 | 1 | 1 | 0 | 0 | bake ok: newBlocks=124 (< LIMIT 8000000); hermetic=true / 20 idle ticks, no edits |
| box5 | idle_1s |  | naive | 1 | 0.0000 | 0.0000~0.0000 | 0.0000 |  | 0.0000 | 0.0000 | 1 | 1 | 1 | 0 | 0 | sealed: visited=125 cells, all inside original interior / 20 idle ticks, no edits |
| box5 | toggle_1 |  | starbeam | 1 | 16.4516 | 16.4516~16.4516 | 16.4516 | 0.1645 | 0.4149 | 3.2903 | 1 | 1 | 1 | 100 | 0 | toggles=1 +A=5 -A=0 groups=1 fallback=false / top-centre skin cell: remove on even ticks, restore o… |
| box5 | toggle_1 |  | naive | 1 | 4.7520 | 4.7520~4.7520 | 4.7520 | 0.0475 | 0.1689 | 0.9504 | 1 | 1 | 1 | 100 | 0 | sealed: visited=125 cells, all inside original interior / top-centre skin cell: remove on even tick… |
| box5 | batch_wall | K=256 | starbeam | 1 | 5.5426 | 5.5426~5.5426 | 5.5426 | 0.0370 | 2.0159 | 18.4753 | 1 | 1 | 1 | 6 | 0 | toggles=25 +A=125 -A=0 groups=1 fallback=false / K=256 (effective 25 of 25 top skin cells): remove … |
| box5 | batch_wall | K=256 | naive | 1 | 0.3003 | 0.3003~0.3003 | 0.3003 | 0.0020 | 0.2104 | 1.0010 | 1 | 1 | 1 | 6 | 0 | sealed: visited=125 cells, all inside original interior / K=256 (effective 25 of 25 top skin cells)… |
| box5 | batch_same_class | K=64 | starbeam | 1 | 0.0000 | 0.0000~0.0000 | 0.0000 | 0.0000 | 0.0000 | 0.0000 | 1 | 1 | 1 | 0 | 0 | diff: barrier class unchanged; engine not called / K=64 same-class edits in one tick: 32 PASSABLE->… |
| box5 | batch_same_class | K=64 | gc5 | 1 | 0.2852 | 0.2852~0.2852 | 0.2852 | 0.0045 | 0.2852 | 5.7040 | 1 | 1 | 1 | 1 | 0 | sealed: blocks=125 <= cap 8000000 / K=64 same-class edits in one tick: 32 PASSABLE->PASSABLE + 32 B… |
| box5 | batch_same_class | K=64 | northstar | 1 | 1.7932 | 1.7932~1.7932 | 0.0094 | 0.0280 | 0.0094 | 0.1880 |  | 1 | 1 | 2 | 22 | sealed: visited=125 <= cap 8000000 / K=64 same-class edits in one tick: 32 PASSABLE->PASSABLE + 32 … |
| box5 | batch_same_class | K=64 | adastra | 1 | 207.4695 | 207.4695~207.4695 | 207.4695 | 3.2417 | 207.4695 | 4149.3900 | 0 | 0 | 1 | 1 | 0 | queue exhausted; filled=125 (< limit 8000000); no sealed verdict / K=64 same-class edits in one tic… |
| box5 | batch_same_class | K=64 | beyondoxygen | 1 | 0.3965 | 0.3965~0.3965 | 0.0000 | 0.0062 | 0.0000 | 0.0000 | 1 | 1 | 1 | 1 | 1 | bake ok: newBlocks=124 (< LIMIT 8000000); hermetic=true / K=64 same-class edits in one tick: 32 PAS… |
| box5 | batch_same_class | K=64 | naive | 1 | 0.0046 | 0.0046~0.0046 | 0.0046 | 0.0001 | 0.0046 | 0.0920 | 1 | 1 | 1 | 1 | 0 | sealed: visited=125 cells, all inside original interior / K=64 same-class edits in one tick: 32 PAS… |
| box10 | baseline |  | starbeam | 2 | 6.7141 | 4.3146~9.1136 | 6.7141 |  | 6.7141 | 134.2820 | 1 | 1 | 1 | 1 | 0 | A=1000 groups=1 / initial index build / first full scan |
| box10 | baseline |  | gc5 | 2 | 0.5297 | 0.5281~0.5312 | 0.5297 |  | 0.5297 | 10.5930 | 1 | 1 | 1 | 1 | 0 | sealed: blocks=1000 <= cap 8000000 / initial index build / first full scan |
| box10 | baseline |  | northstar | 2 | 4.1610 | 3.3852~4.9368 | 4.1610 |  | 0.9881 | 9.2467 | 1 | 1 | 1 | 1 | 0 | sealed: visited=1000 <= cap 8000000 / initial index build / first full scan |
| box10 | baseline |  | adastra | 2 | 101.1956 | 83.8636~118.5276 | 101.1956 |  | 101.1956 | 2023.9120 | 0 | 0 | 1 | 1 | 0 | queue exhausted; filled=1000 (< limit 8000000); no sealed verdict / initial index build / first ful… |
| box10 | baseline |  | beyondoxygen | 2 | 2.7036 | 2.5773~2.8299 | 2.7036 |  | 2.7036 | 54.0720 | 1 | 1 | 1 | 1 | 0 | bake ok: newBlocks=999 (< LIMIT 8000000); hermetic=true / initial index build / first full scan |
| box10 | baseline |  | naive | 2 | 0.0804 | 0.0232~0.1376 | 0.0804 |  | 0.0804 | 1.6080 | 1 | 1 | 1 | 1 | 0 | sealed: visited=1000 cells, all inside original interior / initial index build / first full scan |
| box10 | idle_1s |  | starbeam | 1 | 0.0000 | 0.0000~0.0000 | 0.0000 |  | 0.0000 | 0.0000 | 1 | 1 | 1 | 0 | 0 | baseline index built (unrecorded setup) / 20 idle ticks, no edits |
| box10 | idle_1s |  | gc5 | 1 | 0.3979 | 0.3979~0.3979 | 0.3979 |  | 0.0000 | 0.3979 | 1 | 1 | 1 | 1 | 0 | sealed: blocks=1000 <= cap 8000000 / 20 idle ticks, no edits |
| box10 | idle_1s |  | northstar | 1 | 3.4467 | 3.4467~3.4467 | 3.4467 |  | 0.5313 | 3.4467 | 1 | 1 | 1 | 1 | 0 | sealed: visited=1000 <= cap 8000000 / 20 idle ticks, no edits |
| box10 | idle_1s |  | adastra | 1 | 103.5969 | 103.5969~103.5969 | 103.5969 |  | 0.0000 | 103.5969 | 0 | 0 | 1 | 1 | 0 | queue exhausted; filled=1000 (< limit 8000000); no sealed verdict / 20 idle ticks, no edits |
| box10 | idle_1s |  | beyondoxygen | 1 | 0.0000 | 0.0000~0.0000 | 0.0000 |  | 0.0000 | 0.0000 | 1 | 1 | 1 | 0 | 0 | bake ok: newBlocks=999 (< LIMIT 8000000); hermetic=true / 20 idle ticks, no edits |
| box10 | idle_1s |  | naive | 1 | 0.0000 | 0.0000~0.0000 | 0.0000 |  | 0.0000 | 0.0000 | 1 | 1 | 1 | 0 | 0 | sealed: visited=1000 cells, all inside original interior / 20 idle ticks, no edits |
| box10 | toggle_1 |  | starbeam | 1 | 13.9940 | 13.9940~13.9940 | 13.9940 | 0.1399 | 0.3375 | 2.7988 | 1 | 1 | 1 | 100 | 0 | toggles=1 +A=10 -A=0 groups=1 fallback=false / top-centre skin cell: remove on even ticks, restore … |
| box10 | toggle_1 |  | naive | 1 | 4.2468 | 4.2468~4.2468 | 4.2468 | 0.0425 | 0.0971 | 0.8494 | 1 | 1 | 1 | 100 | 0 | sealed: visited=1000 cells, all inside original interior / top-centre skin cell: remove on even tic… |
| box10 | batch_wall | K=256 | starbeam | 1 | 13.1422 | 13.1422~13.1422 | 13.1422 | 0.0219 | 4.3804 | 43.8073 | 1 | 1 | 1 | 6 | 0 | toggles=100 +A=1000 -A=0 groups=1 fallback=false / K=256 (effective 100 of 100 top skin cells): rem… |
| box10 | batch_wall | K=256 | naive | 1 | 0.3275 | 0.3275~0.3275 | 0.3275 | 0.0005 | 0.0804 | 1.0917 | 1 | 1 | 1 | 6 | 0 | sealed: visited=1000 cells, all inside original interior / K=256 (effective 100 of 100 top skin cel… |
| box10 | batch_same_class | K=64 | starbeam | 1 | 0.0000 | 0.0000~0.0000 | 0.0000 | 0.0000 | 0.0000 | 0.0000 | 1 | 1 | 1 | 0 | 0 | diff: barrier class unchanged; engine not called / K=64 same-class edits in one tick: 32 PASSABLE->… |
| box10 | batch_same_class | K=64 | gc5 | 1 | 0.5090 | 0.5090~0.5090 | 0.5090 | 0.0080 | 0.5090 | 10.1800 | 1 | 1 | 1 | 1 | 0 | sealed: blocks=1000 <= cap 8000000 / K=64 same-class edits in one tick: 32 PASSABLE->PASSABLE + 32 … |
| box10 | batch_same_class | K=64 | northstar | 1 | 2.4769 | 2.4769~2.4769 | 0.0137 | 0.0387 | 0.0137 | 0.2740 |  | 1 | 1 | 2 | 36 | sealed: visited=1000 <= cap 8000000 / K=64 same-class edits in one tick: 32 PASSABLE->PASSABLE + 32… |
| box10 | batch_same_class | K=64 | adastra | 1 | 82.2445 | 82.2445~82.2445 | 82.2445 | 1.2851 | 82.2445 | 1644.8900 | 0 | 0 | 1 | 1 | 0 | queue exhausted; filled=1000 (< limit 8000000); no sealed verdict / K=64 same-class edits in one ti… |
| box10 | batch_same_class | K=64 | beyondoxygen | 1 | 1.0310 | 1.0310~1.0310 | 0.0000 | 0.0161 | 0.0000 | 0.0000 | 1 | 1 | 1 | 1 | 1 | bake ok: newBlocks=999 (< LIMIT 8000000); hermetic=true / K=64 same-class edits in one tick: 32 PAS… |
| box10 | batch_same_class | K=64 | naive | 1 | 0.0522 | 0.0522~0.0522 | 0.0522 | 0.0008 | 0.0522 | 1.0440 | 1 | 1 | 1 | 1 | 0 | sealed: visited=1000 cells, all inside original interior / K=64 same-class edits in one tick: 32 PA… |
| box16 | baseline |  | starbeam | 2 | 4.4174 | 2.4153~6.4195 | 4.4174 |  | 4.4174 | 88.3480 | 1 | 1 | 1 | 1 | 0 | A=4096 groups=1 / initial index build / first full scan |
| box16 | baseline |  | gc5 | 2 | 1.6884 | 1.6699~1.7068 | 1.6884 |  | 1.6884 | 33.7670 | 1 | 1 | 1 | 1 | 0 | sealed: blocks=4096 <= cap 8000000 / initial index build / first full scan |
| box16 | baseline |  | northstar | 2 | 5.1100 | 4.8536~5.3664 | 5.1100 |  | 0.8740 | 3.0970 | 1 | 1 | 1 | 1 | 0 | sealed: visited=4096 <= cap 8000000 / initial index build / first full scan |
| box16 | baseline |  | adastra | 2 | 114.4078 | 112.6146~116.2010 | 114.4078 |  | 114.4078 | 2288.1560 | 0 | 0 | 1 | 1 | 0 | queue exhausted; filled=4096 (< limit 8000000); no sealed verdict / initial index build / first ful… |
| box16 | baseline |  | beyondoxygen | 2 | 1.7825 | 1.1716~2.3934 | 1.7825 |  | 1.7825 | 35.6500 | 1 | 1 | 1 | 1 | 0 | bake ok: newBlocks=4095 (< LIMIT 8000000); hermetic=true / initial index build / first full scan |
| box16 | baseline |  | naive | 2 | 0.3507 | 0.1638~0.5375 | 0.3507 |  | 0.3507 | 7.0130 | 1 | 1 | 1 | 1 | 0 | sealed: visited=4096 cells, all inside original interior / initial index build / first full scan |
| box16 | idle_1s |  | starbeam | 1 | 0.0000 | 0.0000~0.0000 | 0.0000 |  | 0.0000 | 0.0000 | 1 | 1 | 1 | 0 | 0 | baseline index built (unrecorded setup) / 20 idle ticks, no edits |
| box16 | idle_1s |  | gc5 | 1 | 1.4632 | 1.4632~1.4632 | 1.4632 |  | 0.0000 | 1.4632 | 1 | 1 | 1 | 1 | 0 | sealed: blocks=4096 <= cap 8000000 / 20 idle ticks, no edits |
| box16 | idle_1s |  | northstar | 1 | 7.0803 | 7.0803~7.0803 | 1.2464 |  | 0.1744 | 1.2464 |  | 1 | 1 | 1 | 13 | sealed: visited=4096 <= cap 8000000 / 20 idle ticks, no edits |
| box16 | idle_1s |  | adastra | 1 | 200.4181 | 200.4181~200.4181 | 200.4181 |  | 0.0000 | 200.4181 | 0 | 0 | 1 | 1 | 0 | queue exhausted; filled=4096 (< limit 8000000); no sealed verdict / 20 idle ticks, no edits |
| box16 | idle_1s |  | beyondoxygen | 1 | 0.0000 | 0.0000~0.0000 | 0.0000 |  | 0.0000 | 0.0000 | 1 | 1 | 1 | 0 | 0 | bake ok: newBlocks=4095 (< LIMIT 8000000); hermetic=true / 20 idle ticks, no edits |
| box16 | idle_1s |  | naive | 1 | 0.0000 | 0.0000~0.0000 | 0.0000 |  | 0.0000 | 0.0000 | 1 | 1 | 1 | 0 | 0 | sealed: visited=4096 cells, all inside original interior / 20 idle ticks, no edits |
| box16 | toggle_1 |  | starbeam | 1 | 17.3699 | 17.3699~17.3699 | 17.3699 | 0.1737 | 0.2089 | 3.4740 | 1 | 1 | 1 | 100 | 0 | toggles=1 +A=16 -A=0 groups=1 fallback=false / top-centre skin cell: remove on even ticks, restore … |
| box16 | toggle_1 |  | naive | 1 | 9.7418 | 9.7418~9.7418 | 9.7418 | 0.0974 | 0.4368 | 1.9484 | 1 | 1 | 1 | 100 | 0 | sealed: visited=4096 cells, all inside original interior / top-centre skin cell: remove on even tic… |
| box16 | batch_wall | K=256 | starbeam | 1 | 71.8286 | 71.8286~71.8286 | 71.8286 | 0.0468 | 16.7236 | 239.4287 | 1 | 1 | 1 | 6 | 0 | toggles=256 +A=4096 -A=0 groups=1 fallback=false / K=256 (effective 256 of 256 top skin cells): rem… |
| box16 | batch_wall | K=256 | naive | 1 | 0.6753 | 0.6753~0.6753 | 0.6753 | 0.0004 | 0.1584 | 2.2510 | 1 | 1 | 1 | 6 | 0 | sealed: visited=4096 cells, all inside original interior / K=256 (effective 256 of 256 top skin cel… |
| box16 | batch_same_class | K=64 | starbeam | 1 | 0.0000 | 0.0000~0.0000 | 0.0000 | 0.0000 | 0.0000 | 0.0000 | 1 | 1 | 1 | 0 | 0 | diff: barrier class unchanged; engine not called / K=64 same-class edits in one tick: 32 PASSABLE->… |
| box16 | batch_same_class | K=64 | gc5 | 1 | 0.8809 | 0.8809~0.8809 | 0.8809 | 0.0138 | 0.8809 | 17.6180 | 1 | 1 | 1 | 1 | 0 | sealed: blocks=4096 <= cap 8000000 / K=64 same-class edits in one tick: 32 PASSABLE->PASSABLE + 32 … |
| box16 | batch_same_class | K=64 | northstar | 1 | 12.1383 | 12.1383~12.1383 | 0.0086 | 0.1897 | 0.0086 | 0.1720 |  | 1 | 1 | 2 | 84 | sealed: visited=4096 <= cap 8000000 / K=64 same-class edits in one tick: 32 PASSABLE->PASSABLE + 32… |
| box16 | batch_same_class | K=64 | adastra | 1 | 200.5633 | 200.5633~200.5633 | 200.5633 | 3.1338 | 200.5633 | 4011.2660 | 0 | 0 | 1 | 1 | 0 | queue exhausted; filled=4096 (< limit 8000000); no sealed verdict / K=64 same-class edits in one ti… |
| box16 | batch_same_class | K=64 | beyondoxygen | 1 | 1.8778 | 1.8778~1.8778 | 0.0000 | 0.0293 | 0.0000 | 0.0000 | 1 | 1 | 1 | 1 | 1 | bake ok: newBlocks=4095 (< LIMIT 8000000); hermetic=true / K=64 same-class edits in one tick: 32 PA… |
| box16 | batch_same_class | K=64 | naive | 1 | 0.0295 | 0.0295~0.0295 | 0.0295 | 0.0005 | 0.0295 | 0.5900 | 1 | 1 | 1 | 1 | 0 | sealed: visited=4096 cells, all inside original interior / K=64 same-class edits in one tick: 32 PA… |
| box18 | baseline |  | starbeam | 2 | 4.6731 | 4.6586~4.6875 | 4.6731 |  | 4.6731 | 93.4610 | 1 | 1 | 1 | 1 | 0 | A=5832 groups=1 / initial index build / first full scan |
| box18 | baseline |  | gc5 | 2 | 1.4390 | 1.1830~1.6950 | 1.4390 |  | 1.4390 | 28.7800 | 1 | 1 | 1 | 1 | 0 | sealed: blocks=5832 <= cap 8000000 / initial index build / first full scan |
| box18 | baseline |  | northstar | 2 | 3.3290 | 2.2650~4.3931 | 3.3290 |  | 0.2209 | 1.4166 | 1 | 1 | 1 | 1 | 0 | sealed: visited=5832 <= cap 8000000 / initial index build / first full scan |
| box18 | baseline |  | adastra | 2 | 106.4184 | 106.3530~106.4838 | 106.4184 |  | 106.4184 | 2128.3680 | 0 | 0 | 1 | 1 | 0 | queue exhausted; filled=5832 (< limit 8000000); no sealed verdict / initial index build / first ful… |
| box18 | baseline |  | beyondoxygen | 2 | 2.2939 | 2.2351~2.3527 | 2.2939 |  | 2.2939 | 45.8780 | 1 | 1 | 1 | 1 | 0 | bake ok: newBlocks=5831 (< LIMIT 8000000); hermetic=true / initial index build / first full scan |
| box18 | baseline |  | naive | 2 | 0.0772 | 0.0538~0.1005 | 0.0772 |  | 0.0772 | 1.5430 | 1 | 1 | 1 | 1 | 0 | sealed: visited=5832 cells, all inside original interior / initial index build / first full scan |
| box18 | idle_1s |  | starbeam | 1 | 0.0000 | 0.0000~0.0000 | 0.0000 |  | 0.0000 | 0.0000 | 1 | 1 | 1 | 0 | 0 | baseline index built (unrecorded setup) / 20 idle ticks, no edits |
| box18 | idle_1s |  | gc5 | 1 | 1.2481 | 1.2481~1.2481 | 1.2481 |  | 0.0000 | 1.2481 | 1 | 1 | 1 | 1 | 0 | sealed: blocks=5832 <= cap 8000000 / 20 idle ticks, no edits |
| box18 | idle_1s |  | northstar | 1 | 2.7766 | 2.7766~2.7766 | 0.3328 |  | 0.0254 | 0.3328 |  | 1 | 1 | 1 | 27 | sealed: visited=5832 <= cap 8000000 / 20 idle ticks, no edits |
| box18 | idle_1s |  | adastra | 1 | 96.3457 | 96.3457~96.3457 | 96.3457 |  | 0.0000 | 96.3457 | 0 | 0 | 1 | 1 | 0 | queue exhausted; filled=5832 (< limit 8000000); no sealed verdict / 20 idle ticks, no edits |
| box18 | idle_1s |  | beyondoxygen | 1 | 0.0000 | 0.0000~0.0000 | 0.0000 |  | 0.0000 | 0.0000 | 1 | 1 | 1 | 0 | 0 | bake ok: newBlocks=5831 (< LIMIT 8000000); hermetic=true / 20 idle ticks, no edits |
| box18 | idle_1s |  | naive | 1 | 0.0000 | 0.0000~0.0000 | 0.0000 |  | 0.0000 | 0.0000 | 1 | 1 | 1 | 0 | 0 | sealed: visited=5832 cells, all inside original interior / 20 idle ticks, no edits |
| box18 | toggle_1 |  | starbeam | 1 | 18.1989 | 18.1989~18.1989 | 18.1989 | 0.1820 | 0.3355 | 3.6398 | 1 | 1 | 1 | 100 | 0 | toggles=1 +A=18 -A=0 groups=1 fallback=false / top-centre skin cell: remove on even ticks, restore … |
| box18 | toggle_1 |  | naive | 1 | 8.0372 | 8.0372~8.0372 | 8.0372 | 0.0804 | 0.0987 | 1.6074 | 1 | 1 | 1 | 100 | 0 | sealed: visited=5832 cells, all inside original interior / top-centre skin cell: remove on even tic… |
| box18 | batch_wall | K=256 | starbeam | 1 | 93.9139 | 93.9139~93.9139 | 93.9139 | 0.0611 | 25.6227 | 313.0463 | 1 | 1 | 1 | 6 | 0 | toggles=256 +A=4608 -A=0 groups=1 fallback=false / K=256 (effective 256 of 324 top skin cells): rem… |
| box18 | batch_wall | K=256 | naive | 1 | 0.6032 | 0.6032~0.6032 | 0.6032 | 0.0004 | 0.1303 | 2.0107 | 1 | 1 | 1 | 6 | 0 | sealed: visited=5832 cells, all inside original interior / K=256 (effective 256 of 324 top skin cel… |
| box18 | batch_same_class | K=64 | starbeam | 1 | 0.0000 | 0.0000~0.0000 | 0.0000 | 0.0000 | 0.0000 | 0.0000 | 1 | 1 | 1 | 0 | 0 | diff: barrier class unchanged; engine not called / K=64 same-class edits in one tick: 32 PASSABLE->… |
| box18 | batch_same_class | K=64 | gc5 | 1 | 1.2583 | 1.2583~1.2583 | 1.2583 | 0.0197 | 1.2583 | 25.1660 | 1 | 1 | 1 | 1 | 0 | sealed: blocks=5832 <= cap 8000000 / K=64 same-class edits in one tick: 32 PASSABLE->PASSABLE + 32 … |
| box18 | batch_same_class | K=64 | northstar | 1 | 7.0606 | 7.0606~7.0606 | 0.0076 | 0.1103 | 0.0076 | 0.1520 |  | 1 | 1 | 2 | 112 | sealed: visited=5832 <= cap 8000000 / K=64 same-class edits in one tick: 32 PASSABLE->PASSABLE + 32… |
| box18 | batch_same_class | K=64 | adastra | 1 | 122.3768 | 122.3768~122.3768 | 122.3768 | 1.9121 | 122.3768 | 2447.5360 | 0 | 0 | 1 | 1 | 0 | queue exhausted; filled=5832 (< limit 8000000); no sealed verdict / K=64 same-class edits in one ti… |
| box18 | batch_same_class | K=64 | beyondoxygen | 1 | 1.9602 | 1.9602~1.9602 | 0.0000 | 0.0306 | 0.0000 | 0.0000 | 1 | 1 | 1 | 1 | 1 | bake ok: newBlocks=5831 (< LIMIT 8000000); hermetic=true / K=64 same-class edits in one tick: 32 PA… |
| box18 | batch_same_class | K=64 | naive | 1 | 0.0892 | 0.0892~0.0892 | 0.0892 | 0.0014 | 0.0892 | 1.7840 | 1 | 1 | 1 | 1 | 0 | sealed: visited=5832 cells, all inside original interior / K=64 same-class edits in one tick: 32 PA… |
| box32 | baseline |  | starbeam | 2 | 26.5671 | 24.8829~28.2513 | 26.5671 |  | 26.5671 | 531.3420 | 1 | 1 | 1 | 1 | 0 | A=32768 groups=1 / initial index build / first full scan |
| box32 | baseline |  | gc5 | 2 | 13.4498 | 11.5037~15.3959 | 13.4498 |  | 13.4498 | 268.9960 | 1 | 1 | 1 | 1 | 0 | sealed: blocks=32768 <= cap 8000000 / initial index build / first full scan |
| box32 | baseline |  | northstar | 2 | 17.9368 | 16.3859~19.4877 | 17.9368 |  | 0.1270 | 1.3959 | 1 | 1 | 1 | 1 | 0 | sealed: visited=32768 <= cap 8000000 / initial index build / first full scan |
| box32 | baseline |  | adastra | 2 | 129.0796 | 122.4284~135.7308 | 129.0796 |  | 129.0796 | 2581.5920 | 0 | 0 | 1 | 1 | 0 | queue exhausted; filled=32768 (< limit 8000000); no sealed verdict / initial index build / first fu… |
| box32 | baseline |  | beyondoxygen | 2 | 36.9713 | 12.4986~61.4439 | 36.9713 |  | 36.9713 | 739.4250 | 1 | 1 | 1 | 1 | 0 | bake ok: newBlocks=32767 (< LIMIT 8000000); hermetic=true / initial index build / first full scan |
| box32 | baseline |  | naive | 2 | 0.5558 | 0.5356~0.5759 | 0.5558 |  | 0.5558 | 11.1150 | 1 | 1 | 1 | 1 | 0 | sealed: visited=32768 cells, all inside original interior / initial index build / first full scan |
| box32 | idle_1s |  | starbeam | 1 | 0.0000 | 0.0000~0.0000 | 0.0000 |  | 0.0000 | 0.0000 | 1 | 1 | 1 | 0 | 0 | baseline index built (unrecorded setup) / 20 idle ticks, no edits |
| box32 | idle_1s |  | gc5 | 1 | 7.2407 | 7.2407~7.2407 | 7.2407 |  | 0.0000 | 7.2407 | 1 | 1 | 1 | 1 | 0 | sealed: blocks=32768 <= cap 8000000 / 20 idle ticks, no edits |
| box32 | idle_1s |  | northstar | 1 | 10.6809 | 10.6809~10.6809 | 0.5620 |  | 0.0529 | 0.5620 |  | 1 | 1 | 1 | 237 | sealed: visited=32768 <= cap 8000000 / 20 idle ticks, no edits |
| box32 | idle_1s |  | adastra | 1 | 242.5639 | 242.5639~242.5639 | 242.5639 |  | 0.0000 | 242.5639 | 0 | 0 | 1 | 1 | 0 | queue exhausted; filled=32768 (< limit 8000000); no sealed verdict / 20 idle ticks, no edits |
| box32 | idle_1s |  | beyondoxygen | 1 | 0.0000 | 0.0000~0.0000 | 0.0000 |  | 0.0000 | 0.0000 | 1 | 1 | 1 | 0 | 0 | bake ok: newBlocks=32767 (< LIMIT 8000000); hermetic=true / 20 idle ticks, no edits |
| box32 | idle_1s |  | naive | 1 | 0.0000 | 0.0000~0.0000 | 0.0000 |  | 0.0000 | 0.0000 | 1 | 1 | 1 | 0 | 0 | sealed: visited=32768 cells, all inside original interior / 20 idle ticks, no edits |
| box32 | toggle_1 |  | starbeam | 1 | 28.3859 | 28.3859~28.3859 | 28.3859 | 1.4193 | 1.3511 | 28.3859 | 1 | 1 | 1 | 20 | 0 | toggles=1 +A=32 -A=0 groups=1 fallback=false / top-centre skin cell: remove on even ticks, restore … |
| box32 | toggle_1 |  | naive | 1 | 9.8359 | 9.8359~9.8359 | 9.8359 | 0.4918 | 0.5323 | 9.8359 | 1 | 1 | 1 | 20 | 0 | sealed: visited=32768 cells, all inside original interior / top-centre skin cell: remove on even ti… |
| box32 | batch_wall | K=256 | starbeam | 1 | 213.7101 | 213.7101~213.7101 | 213.7101 | 0.1391 | 84.4340 | 712.3670 | 1 | 1 | 1 | 6 | 0 | toggles=256 +A=8192 -A=0 groups=1 fallback=false / K=256 (effective 256 of 1024 top skin cells): re… |
| box32 | batch_wall | K=256 | naive | 1 | 2.9634 | 2.9634~2.9634 | 2.9634 | 0.0019 | 0.5212 | 9.8780 | 1 | 1 | 1 | 6 | 0 | sealed: visited=32768 cells, all inside original interior / K=256 (effective 256 of 1024 top skin c… |
| box32 | batch_same_class | K=64 | starbeam | 1 | 0.0000 | 0.0000~0.0000 | 0.0000 | 0.0000 | 0.0000 | 0.0000 | 1 | 1 | 1 | 0 | 0 | diff: barrier class unchanged; engine not called / K=64 same-class edits in one tick: 32 PASSABLE->… |
| box32 | batch_same_class | K=64 | gc5 | 1 | 6.0718 | 6.0718~6.0718 | 6.0718 | 0.0949 | 6.0718 | 121.4360 | 1 | 1 | 1 | 1 | 0 | sealed: blocks=32768 <= cap 8000000 / K=64 same-class edits in one tick: 32 PASSABLE->PASSABLE + 32… |
| box32 | batch_same_class | K=64 | northstar | 1 | 24.1854 | 24.1854~24.1854 | 0.0103 | 0.3779 | 0.0103 | 0.2060 |  | 1 | 1 | 2 | 532 | sealed: visited=32768 <= cap 8000000 / K=64 same-class edits in one tick: 32 PASSABLE->PASSABLE + 3… |
| box32 | batch_same_class | K=64 | adastra | 1 | 230.0282 | 230.0282~230.0282 | 230.0282 | 3.5942 | 230.0282 | 4600.5640 | 0 | 0 | 1 | 1 | 0 | queue exhausted; filled=32768 (< limit 8000000); no sealed verdict / K=64 same-class edits in one t… |
| box32 | batch_same_class | K=64 | beyondoxygen | 1 | 7.6190 | 7.6190~7.6190 | 0.0000 | 0.1190 | 0.0000 | 0.0000 | 1 | 1 | 1 | 1 | 1 | bake ok: newBlocks=32767 (< LIMIT 8000000); hermetic=true / K=64 same-class edits in one tick: 32 P… |
| box32 | batch_same_class | K=64 | naive | 1 | 0.3193 | 0.3193~0.3193 | 0.3193 | 0.0050 | 0.3193 | 6.3860 | 1 | 1 | 1 | 1 | 0 | sealed: visited=32768 cells, all inside original interior / K=64 same-class edits in one tick: 32 P… |
| shell64 | baseline |  | starbeam | 2 | 98.2058 | 83.2133~113.1983 | 98.2058 |  | 98.2058 | 1964.1160 | 1 | 1 | 1 | 1 | 0 | A=238328 groups=1 / initial index build / first full scan |
| shell64 | baseline |  | gc5 | 2 | 256.2851 | 245.0328~267.5374 | 256.2851 |  | 256.2851 | 5125.7020 | 1 | 1 | 1 | 1 | 0 | sealed: blocks=238328 <= cap 8000000 / initial index build / first full scan |
| shell64 | baseline |  | northstar | 2 | 135.9023 | 124.7263~147.0782 | 135.9023 |  | 0.0914 | 1.4590 | 1 | 1 | 1 | 1 | 0 | sealed: visited=238328 <= cap 8000000 / initial index build / first full scan |
| shell64 | baseline |  | adastra | 2 | 372.3522 | 355.2533~389.4511 | 372.3522 |  | 372.3522 | 7447.0440 | 0 | 0 | 1 | 1 | 0 | queue exhausted; filled=238328 (< limit 8000000); no sealed verdict / initial index build / first f… |
| shell64 | baseline |  | beyondoxygen | 2 | 249.5290 | 247.9937~251.0642 | 249.5290 |  | 249.5290 | 4990.5790 | 1 | 1 | 1 | 1 | 0 | bake ok: newBlocks=238327 (< LIMIT 8000000); hermetic=true / initial index build / first full scan |
| shell64 | baseline |  | naive | 2 | 3.2182 | 3.1629~3.2734 | 3.2182 |  | 3.2182 | 64.3630 | 1 | 1 | 1 | 1 | 0 | sealed: visited=238328 cells, all inside original interior / initial index build / first full scan |
| shell64 | idle_1s |  | starbeam | 1 | 0.0000 | 0.0000~0.0000 | 0.0000 |  | 0.0000 | 0.0000 | 1 | 1 | 1 | 0 | 0 | baseline index built (unrecorded setup) / 20 idle ticks, no edits |
| shell64 | idle_1s |  | gc5 | 1 | 227.3099 | 227.3099~227.3099 | 227.3099 |  | 0.0000 | 227.3099 | 1 | 1 | 1 | 1 | 0 | sealed: blocks=238328 <= cap 8000000 / 20 idle ticks, no edits |
| shell64 | idle_1s |  | northstar | 1 | 137.8523 | 137.8523~137.8523 | 0.5480 |  | 0.0306 | 0.5480 |  | 1 | 1 | 1 | 1843 | sealed: visited=238328 <= cap 8000000 / 20 idle ticks, no edits |
| shell64 | idle_1s |  | adastra | 1 | 353.7343 | 353.7343~353.7343 | 353.7343 |  | 0.0000 | 353.7343 | 0 | 0 | 1 | 1 | 0 | queue exhausted; filled=238328 (< limit 8000000); no sealed verdict / 20 idle ticks, no edits |
| shell64 | idle_1s |  | beyondoxygen | 1 | 0.0000 | 0.0000~0.0000 | 0.0000 |  | 0.0000 | 0.0000 | 1 | 1 | 1 | 0 | 0 | bake ok: newBlocks=238327 (< LIMIT 8000000); hermetic=true / 20 idle ticks, no edits |
| shell64 | idle_1s |  | naive | 1 | 0.0000 | 0.0000~0.0000 | 0.0000 |  | 0.0000 | 0.0000 | 1 | 1 | 1 | 0 | 0 | sealed: visited=238328 cells, all inside original interior / 20 idle ticks, no edits |
| shell64 | toggle_1 |  | starbeam | 1 | 179.7220 | 179.7220~179.7220 | 179.7220 | 8.9861 | 22.8752 | 179.7220 | 1 | 1 | 1 | 20 | 0 | toggles=1 +A=62 -A=0 groups=1 fallback=false / top-centre skin cell: remove on even ticks, restore … |
| shell64 | toggle_1 |  | naive | 1 | 66.7985 | 66.7985~66.7985 | 66.7985 | 3.3399 | 3.8927 | 66.7985 | 1 | 1 | 1 | 20 | 0 | sealed: visited=238328 cells, all inside original interior / top-centre skin cell: remove on even t… |
| shell64 | batch_wall | K=256 | starbeam | 1 | 224.6679 | 224.6679~224.6679 | 224.6679 | 0.1463 | 66.6493 | 748.8930 | 1 | 1 | 1 | 6 | 0 | toggles=256 +A=15872 -A=0 groups=1 fallback=false / K=256 (effective 256 of 3844 top skin cells): r… |
| shell64 | batch_wall | K=256 | naive | 1 | 17.4460 | 17.4460~17.4460 | 17.4460 | 0.0114 | 3.0528 | 58.1533 | 1 | 1 | 1 | 6 | 0 | sealed: visited=238328 cells, all inside original interior / K=256 (effective 256 of 3844 top skin … |
| shell64 | batch_same_class | K=64 | starbeam | 1 | 0.0000 | 0.0000~0.0000 | 0.0000 | 0.0000 | 0.0000 | 0.0000 | 1 | 1 | 1 | 0 | 0 | diff: barrier class unchanged; engine not called / K=64 same-class edits in one tick: 32 PASSABLE->… |
| shell64 | batch_same_class | K=64 | gc5 | 1 | 243.5579 | 243.5579~243.5579 | 243.5579 | 3.8056 | 243.5579 | 4871.1580 | 1 | 1 | 1 | 1 | 0 | sealed: blocks=238328 <= cap 8000000 / K=64 same-class edits in one tick: 32 PASSABLE->PASSABLE + 3… |
| shell64 | batch_same_class | K=64 | northstar | 1 | 233.5143 | 233.5143~233.5143 | 0.0258 | 3.6487 | 0.0258 | 0.5160 |  | 1 | 1 | 2 | 3744 | sealed: visited=238328 <= cap 8000000 / K=64 same-class edits in one tick: 32 PASSABLE->PASSABLE + … |
| shell64 | batch_same_class | K=64 | adastra | 1 | 330.9196 | 330.9196~330.9196 | 330.9196 | 5.1706 | 330.9196 | 6618.3920 | 0 | 0 | 1 | 1 | 0 | queue exhausted; filled=238328 (< limit 8000000); no sealed verdict / K=64 same-class edits in one … |
| shell64 | batch_same_class | K=64 | beyondoxygen | 1 | 418.6913 | 418.6913~418.6913 | 0.0000 | 6.5421 | 0.0000 | 0.0000 | 1 | 1 | 1 | 1 | 1 | bake ok: newBlocks=238327 (< LIMIT 8000000); hermetic=true / K=64 same-class edits in one tick: 32 … |
| shell64 | batch_same_class | K=64 | naive | 1 | 4.9909 | 4.9909~4.9909 | 4.9909 | 0.0780 | 4.9909 | 99.8180 | 1 | 1 | 1 | 1 | 0 | sealed: visited=238328 cells, all inside original interior / K=64 same-class edits in one tick: 32 … |
| shell128 | baseline |  | starbeam | 2 | 670.3268 | 648.3859~692.2677 | 670.3268 |  | 670.3268 | 13406.5360 | 1 | 1 | 1 | 1 | 0 | A=2000376 groups=1 / initial index build / first full scan |
| shell128 | baseline |  | gc5 | 2 | 9865.7836 | 9524.1263~10207.4409 | 9865.7836 |  | 9865.7836 | 197315.6720 | 1 | 1 | 1 | 1 | 0 | sealed: blocks=2000376 <= cap 8000000 / initial index build / first full scan |
| shell128 | baseline |  | northstar | 2 | 1545.3313 | 1517.6353~1573.0273 | 1545.3313 |  | 0.1351 | 1.9775 | 1 | 1 | 1 | 1 | 0 | sealed: visited=2000376 <= cap 8000000 / initial index build / first full scan |
| shell128 | baseline |  | adastra | 2 | 6038.1099 | 5156.9732~6919.2466 | 6038.1099 |  | 6038.1099 | 120762.1980 | 0 | 0 | 1 | 1 | 0 | queue exhausted; filled=2000376 (< limit 8000000); no sealed verdict / initial index build / first … |
| shell128 | baseline |  | beyondoxygen | 2 | 8682.3597 | 8379.0111~8985.7083 | 8682.3597 |  | 8682.3597 | 173647.1940 | 1 | 1 | 1 | 1 | 0 | bake ok: newBlocks=2000375 (< LIMIT 8000000); hermetic=true / initial index build / first full scan |
| shell128 | baseline |  | naive | 2 | 42.1809 | 40.7313~43.6305 | 42.1809 |  | 42.1809 | 843.6180 | 1 | 1 | 1 | 1 | 0 | sealed: visited=2000376 cells, all inside original interior / initial index build / first full scan |
| shell128 | idle_1s |  | starbeam | 1 | 0.0000 | 0.0000~0.0000 | 0.0000 |  | 0.0000 | 0.0000 | 1 | 1 | 1 | 0 | 0 | baseline index built (unrecorded setup) / 20 idle ticks, no edits |
| shell128 | idle_1s |  | gc5 | 1 | 10327.8288 | 10327.8288~10327.8288 | 10327.8288 |  | 0.0000 | 10327.8288 | 1 | 1 | 1 | 1 | 0 | sealed: blocks=2000376 <= cap 8000000 / 20 idle ticks, no edits |
| shell128 | idle_1s |  | northstar | 1 | 1543.4356 | 1543.4356~1543.4356 | 0.7933 |  | 0.0485 | 0.7933 |  | 1 | 1 | 1 | 15609 | sealed: visited=2000376 <= cap 8000000 / 20 idle ticks, no edits |
| shell128 | idle_1s |  | adastra | 1 | 7309.8137 | 7309.8137~7309.8137 | 7309.8137 |  | 0.0000 | 7309.8137 | 0 | 0 | 1 | 1 | 0 | queue exhausted; filled=2000376 (< limit 8000000); no sealed verdict / 20 idle ticks, no edits |
| shell128 | idle_1s |  | beyondoxygen | 1 | 0.0000 | 0.0000~0.0000 | 0.0000 |  | 0.0000 | 0.0000 | 1 | 1 | 1 | 0 | 0 | bake ok: newBlocks=2000375 (< LIMIT 8000000); hermetic=true / 20 idle ticks, no edits |
| shell128 | idle_1s |  | naive | 1 | 0.0000 | 0.0000~0.0000 | 0.0000 |  | 0.0000 | 0.0000 | 1 | 1 | 1 | 0 | 0 | sealed: visited=2000376 cells, all inside original interior / 20 idle ticks, no edits |
| shell128 | toggle_1 |  | starbeam | 1 | 1194.9226 | 1194.9226~1194.9226 | 1194.9226 | 59.7461 | 129.2800 | 1194.9226 | 1 | 1 | 1 | 20 | 0 | toggles=1 +A=126 -A=0 groups=1 fallback=false / top-centre skin cell: remove on even ticks, restore… |
| shell128 | toggle_1 |  | naive | 1 | 782.7174 | 782.7174~782.7174 | 782.7174 | 39.1359 | 42.3122 | 782.7174 | 1 | 1 | 1 | 20 | 0 | sealed: visited=2000376 cells, all inside original interior / top-centre skin cell: remove on even … |
| shell128 | batch_wall | K=256 | starbeam | 1 | 549.4815 | 549.4815~549.4815 | 549.4815 | 0.3577 | 142.2542 | 1831.6050 | 1 | 1 | 1 | 6 | 0 | toggles=256 +A=32256 -A=0 groups=1 fallback=false / K=256 (effective 256 of 15876 top skin cells): … |
| shell128 | batch_wall | K=256 | naive | 1 | 219.9058 | 219.9058~219.9058 | 219.9058 | 0.1432 | 40.1118 | 733.0193 | 1 | 1 | 1 | 6 | 0 | sealed: visited=2000376 cells, all inside original interior / K=256 (effective 256 of 15876 top ski… |
| shell128 | batch_same_class | K=64 | starbeam | 1 | 0.0000 | 0.0000~0.0000 | 0.0000 | 0.0000 | 0.0000 | 0.0000 | 1 | 1 | 1 | 0 | 0 | diff: barrier class unchanged; engine not called / K=64 same-class edits in one tick: 32 PASSABLE->… |
| shell128 | batch_same_class | K=64 | gc5 | 1 | 11397.0622 | 11397.0622~11397.0622 | 11397.0622 | 178.0791 | 11397.0622 | 227941.2440 | 1 | 1 | 1 | 1 | 0 | sealed: blocks=2000376 <= cap 8000000 / K=64 same-class edits in one tick: 32 PASSABLE->PASSABLE + … |
| shell128 | batch_same_class | K=64 | northstar | 1 | 3020.9444 | 3020.9444~3020.9444 | 0.0499 | 47.2023 | 0.0499 | 0.9980 |  | 1 | 1 | 2 | 31276 | sealed: visited=2000376 <= cap 8000000 / K=64 same-class edits in one tick: 32 PASSABLE->PASSABLE +… |
| shell128 | batch_same_class | K=64 | adastra | 1 | 7733.0875 | 7733.0875~7733.0875 | 7733.0875 | 120.8295 | 7733.0875 | 154661.7500 | 0 | 0 | 1 | 1 | 0 | queue exhausted; filled=2000376 (< limit 8000000); no sealed verdict / K=64 same-class edits in one… |
| shell128 | batch_same_class | K=64 | beyondoxygen | 1 | 10710.5731 | 10710.5731~10710.5731 | 0.0000 | 167.3527 | 0.0000 | 0.0000 | 1 | 1 | 1 | 1 | 1 | bake ok: newBlocks=2000375 (< LIMIT 8000000); hermetic=true / K=64 same-class edits in one tick: 32… |
| shell128 | batch_same_class | K=64 | naive | 1 | 38.0860 | 38.0860~38.0860 | 38.0860 | 0.5951 | 38.0860 | 761.7200 | 1 | 1 | 1 | 1 | 0 | sealed: visited=2000376 cells, all inside original interior / K=64 same-class edits in one tick: 32… |
| shell200 | baseline |  | starbeam | 2 | 3135.5754 | 3094.4729~3176.6778 | 3135.5754 |  | 3135.5754 | 62711.5070 | 1 | 1 | 1 | 1 | 0 | A=7762392 groups=1 / initial index build / first full scan |
| shell200 | baseline |  | gc5 | 1 | 71376.0840 | 71376.0840~71376.0840 | 71376.0840 |  | 71376.0840 | 1427521.6800 | 1 | 1 | 1 | 1 | 0 | sealed: blocks=7762392 <= cap 8000000 / initial index build / first full scan |
| shell200 | baseline |  | northstar | 1 | 7673.5499 | 7673.5499~7673.5499 | 7673.5499 |  | 0.1681 | 2.5306 | 1 | 1 | 1 | 1 | 0 | sealed: visited=7762392 <= cap 8000000 / initial index build / first full scan |
| shell200 | baseline |  | adastra | 1 | 45933.8549 | 45933.8549~45933.8549 | 45933.8549 |  | 45933.8549 | 918677.0980 | 0 | 0 | 1 | 1 | 0 | queue exhausted; filled=7762392 (< limit 8000000); no sealed verdict / initial index build / first … |
| shell200 | baseline |  | beyondoxygen | 1 | 72522.2500 | 72522.2500~72522.2500 | 72522.2500 |  | 72522.2500 | 1450445.0000 | 1 | 1 | 1 | 1 | 0 | bake ok: newBlocks=7762391 (< LIMIT 8000000); hermetic=true / initial index build / first full scan |
| shell200 | baseline |  | naive | 2 | 417.9792 | 417.8958~418.0626 | 417.9792 |  | 417.9792 | 8359.5840 | 1 | 1 | 1 | 1 | 0 | sealed: visited=7762392 cells, all inside original interior / initial index build / first full scan |
| shell200 | idle_1s |  | starbeam | 1 | 0.0000 | 0.0000~0.0000 | 0.0000 |  | 0.0000 | 0.0000 | 1 | 1 | 1 | 0 | 0 | baseline index built (unrecorded setup) / 20 idle ticks, no edits |
| shell200 | idle_1s |  | naive | 1 | 0.0000 | 0.0000~0.0000 | 0.0000 |  | 0.0000 | 0.0000 | 1 | 1 | 1 | 0 | 0 | sealed: visited=7762392 cells, all inside original interior / 20 idle ticks, no edits |
| shell200 | toggle_1 |  | starbeam | 1 | 4220.0340 | 4220.0340~4220.0340 | 4220.0340 | 211.0017 | 429.5986 | 4220.0340 | 1 | 1 | 1 | 20 | 0 | toggles=1 +A=198 -A=0 groups=1 fallback=false / top-centre skin cell: remove on even ticks, restore… |
| shell200 | toggle_1 |  | naive | 1 | 7719.9237 | 7719.9237~7719.9237 | 7719.9237 | 385.9962 | 478.4666 | 7719.9237 | 1 | 1 | 1 | 20 | 0 | sealed: visited=7762392 cells, all inside original interior / top-centre skin cell: remove on even … |
| shell200 | batch_wall | K=256 | starbeam | 1 | 1617.1649 | 1617.1649~1617.1649 | 1617.1649 | 1.0528 | 464.6784 | 5390.5497 | 1 | 1 | 1 | 6 | 0 | toggles=256 +A=50688 -A=0 groups=1 fallback=false / K=256 (effective 256 of 39204 top skin cells): … |
| shell200 | batch_wall | K=256 | naive | 1 | 2098.5149 | 2098.5149~2098.5149 | 2098.5149 | 1.3662 | 376.3542 | 6995.0497 | 1 | 1 | 1 | 6 | 0 | sealed: visited=7762392 cells, all inside original interior / K=256 (effective 256 of 39204 top ski… |
| shell200 | batch_same_class | K=64 | starbeam | 1 | 0.0000 | 0.0000~0.0000 | 0.0000 | 0.0000 | 0.0000 | 0.0000 | 1 | 1 | 1 | 0 | 0 | diff: barrier class unchanged; engine not called / K=64 same-class edits in one tick: 32 PASSABLE->… |
| shell200 | batch_same_class | K=64 | naive | 1 | 332.8821 | 332.8821~332.8821 | 332.8821 | 5.2013 | 332.8821 | 6657.6420 | 1 | 1 | 1 | 1 | 0 | sealed: visited=7762392 cells, all inside original interior / K=64 same-class edits in one tick: 32… |
| net4 | baseline |  | starbeam | 2 | 1.9637 | 1.4801~2.4472 | 1.9637 |  | 1.9637 | 39.2730 | 1 | 1 | 1 | 1 | 0 | A=2808 groups=1 / initial index build / first full scan |
| net4 | baseline |  | gc5 | 2 | 0.6658 | 0.4403~0.8912 | 0.6658 |  | 0.6658 | 13.3150 | 1 | 1 | 1 | 1 | 0 | sealed: blocks=2808 <= cap 8000000 / initial index build / first full scan |
| net4 | baseline |  | northstar | 2 | 1.1408 | 0.7461~1.5354 | 1.1408 |  | 0.0820 | 0.9920 | 1 | 1 | 1 | 1 | 0 | sealed: visited=2808 <= cap 8000000 / initial index build / first full scan |
| net4 | baseline |  | adastra | 2 | 125.7623 | 80.5275~170.9971 | 125.7623 |  | 125.7623 | 2515.2460 | 0 | 0 | 1 | 1 | 0 | queue exhausted; filled=2808 (< limit 8000000); no sealed verdict / initial index build / first ful… |
| net4 | baseline |  | beyondoxygen | 2 | 0.8817 | 0.7616~1.0017 | 0.8817 |  | 0.8817 | 17.6330 | 1 | 1 | 1 | 1 | 0 | bake ok: newBlocks=2807 (< LIMIT 8000000); hermetic=true / initial index build / first full scan |
| net4 | baseline |  | naive | 2 | 0.0665 | 0.0351~0.0979 | 0.0665 |  | 0.0665 | 1.3300 | 1 | 1 | 1 | 1 | 0 | sealed: visited=2808 cells, all inside original interior / initial index build / first full scan |
| net4 | idle_1s |  | starbeam | 1 | 0.0000 | 0.0000~0.0000 | 0.0000 |  | 0.0000 | 0.0000 | 1 | 1 | 1 | 0 | 0 | baseline index built (unrecorded setup) / 20 idle ticks, no edits |
| net4 | idle_1s |  | gc5 | 1 | 0.6818 | 0.6818~0.6818 | 0.6818 |  | 0.0000 | 0.6818 | 1 | 1 | 1 | 1 | 0 | sealed: blocks=2808 <= cap 8000000 / 20 idle ticks, no edits |
| net4 | idle_1s |  | northstar | 1 | 0.7661 | 0.7661~0.7661 | 0.5412 |  | 0.0395 | 0.5412 |  | 1 | 1 | 1 | 3 | sealed: visited=2808 <= cap 8000000 / 20 idle ticks, no edits |
| net4 | idle_1s |  | adastra | 1 | 120.3265 | 120.3265~120.3265 | 120.3265 |  | 0.0000 | 120.3265 | 0 | 0 | 1 | 1 | 0 | queue exhausted; filled=2808 (< limit 8000000); no sealed verdict / 20 idle ticks, no edits |
| net4 | idle_1s |  | beyondoxygen | 1 | 0.0000 | 0.0000~0.0000 | 0.0000 |  | 0.0000 | 0.0000 | 1 | 1 | 1 | 0 | 0 | bake ok: newBlocks=2807 (< LIMIT 8000000); hermetic=true / 20 idle ticks, no edits |
| net4 | idle_1s |  | naive | 1 | 0.0000 | 0.0000~0.0000 | 0.0000 |  | 0.0000 | 0.0000 | 1 | 1 | 1 | 0 | 0 | sealed: visited=2808 cells, all inside original interior / 20 idle ticks, no edits |
| net4 | toggle_1 |  | starbeam | 1 | 5.1886 | 5.1886~5.1886 | 5.1886 | 0.0519 | 0.0529 | 1.0377 | 1 | 1 | 1 | 100 | 0 | toggles=1 +A=7 -A=0 groups=1 fallback=false / top-centre skin cell: remove on even ticks, restore o… |
| net4 | toggle_1 |  | naive | 1 | 4.3787 | 4.3787~4.3787 | 4.3787 | 0.0438 | 0.0492 | 0.8757 | 1 | 1 | 1 | 100 | 0 | sealed: visited=2808 cells, all inside original interior / top-centre skin cell: remove on even tic… |
| net4 | batch_wall | K=256 | starbeam | 1 | 25.6717 | 25.6717~25.6717 | 25.6717 | 0.0167 | 6.2401 | 85.5723 | 1 | 1 | 1 | 6 | 0 | toggles=256 +A=1366 -A=14 groups=1 fallback=false / K=256 (effective 256 of 504 top skin cells): re… |
| net4 | batch_wall | K=256 | naive | 1 | 0.3839 | 0.3839~0.3839 | 0.3839 | 0.0003 | 0.0811 | 1.2797 | 1 | 1 | 1 | 6 | 0 | sealed: visited=2808 cells, all inside original interior / K=256 (effective 256 of 504 top skin cel… |
| net4 | batch_same_class | K=64 | starbeam | 1 | 0.0000 | 0.0000~0.0000 | 0.0000 | 0.0000 | 0.0000 | 0.0000 | 1 | 1 | 1 | 0 | 0 | diff: barrier class unchanged; engine not called / K=64 same-class edits in one tick: 32 PASSABLE->… |
| net4 | batch_same_class | K=64 | gc5 | 1 | 0.7408 | 0.7408~0.7408 | 0.7408 | 0.0116 | 0.7408 | 14.8160 | 1 | 1 | 1 | 1 | 0 | sealed: blocks=2808 <= cap 8000000 / K=64 same-class edits in one tick: 32 PASSABLE->PASSABLE + 32 … |
| net4 | batch_same_class | K=64 | northstar | 1 | 2.7474 | 2.7474~2.7474 | 0.0260 | 0.0429 | 0.0260 | 0.5200 |  | 1 | 1 | 2 | 64 | sealed: visited=2808 <= cap 8000000 / K=64 same-class edits in one tick: 32 PASSABLE->PASSABLE + 32… |
| net4 | batch_same_class | K=64 | adastra | 1 | 170.3353 | 170.3353~170.3353 | 170.3353 | 2.6615 | 170.3353 | 3406.7060 | 0 | 0 | 1 | 1 | 0 | queue exhausted; filled=2808 (< limit 8000000); no sealed verdict / K=64 same-class edits in one ti… |
| net4 | batch_same_class | K=64 | beyondoxygen | 1 | 0.8085 | 0.8085~0.8085 | 0.0000 | 0.0126 | 0.0000 | 0.0000 | 1 | 1 | 1 | 1 | 1 | bake ok: newBlocks=2807 (< LIMIT 8000000); hermetic=true / K=64 same-class edits in one tick: 32 PA… |
| net4 | batch_same_class | K=64 | naive | 1 | 0.0537 | 0.0537~0.0537 | 0.0537 | 0.0008 | 0.0537 | 1.0740 | 1 | 1 | 1 | 1 | 0 | sealed: visited=2808 cells, all inside original interior / K=64 same-class edits in one tick: 32 PA… |
| dumbbell | baseline |  | starbeam | 2 | 1.0227 | 0.8155~1.2298 | 1.0227 |  | 1.0227 | 20.4530 | 1 | 1 | 1 | 1 | 0 | A=1784 groups=2 / initial index build / first full scan |
| dumbbell | baseline |  | gc5 | 2 | 0.2188 | 0.1414~0.2962 | 0.2188 |  | 0.2188 | 4.3760 | 1 | 1 | 1 | 1 | 0 | sealed: blocks=892 <= cap 8000000 / initial index build / first full scan |
| dumbbell | baseline |  | northstar | 2 | 0.4226 | 0.2914~0.5537 | 0.4226 |  | 0.0989 | 1.0564 | 1 | 1 | 1 | 1 | 0 | sealed: visited=892 <= cap 8000000 / initial index build / first full scan |
| dumbbell | baseline |  | adastra | 2 | 137.6459 | 125.1055~150.1863 | 137.6459 |  | 137.6459 | 2752.9180 | 0 | 0 | 1 | 1 | 0 | queue exhausted; filled=892 (< limit 8000000); no sealed verdict / initial index build / first full… |
| dumbbell | baseline |  | beyondoxygen | 2 | 0.2237 | 0.1404~0.3069 | 0.2237 |  | 0.2237 | 4.4730 | 1 | 1 | 1 | 1 | 0 | bake ok: newBlocks=891 (< LIMIT 8000000); hermetic=true / initial index build / first full scan |
| dumbbell | baseline |  | naive | 2 | 0.0260 | 0.0256~0.0263 | 0.0260 |  | 0.0260 | 0.5190 | 1 | 1 | 1 | 1 | 0 | sealed: visited=892 cells, all inside original interior / initial index build / first full scan |
| dumbbell | idle_1s |  | starbeam | 1 | 0.0000 | 0.0000~0.0000 | 0.0000 |  | 0.0000 | 0.0000 | 1 | 1 | 1 | 0 | 0 | baseline index built (unrecorded setup) / 20 idle ticks, no edits |
| dumbbell | idle_1s |  | gc5 | 1 | 0.2319 | 0.2319~0.2319 | 0.2319 |  | 0.0000 | 0.2319 | 1 | 1 | 1 | 1 | 0 | sealed: blocks=892 <= cap 8000000 / 20 idle ticks, no edits |
| dumbbell | idle_1s |  | northstar | 1 | 0.3650 | 0.3650~0.3650 | 0.3650 |  | 0.0417 | 0.3650 | 1 | 1 | 1 | 1 | 0 | sealed: visited=892 <= cap 8000000 / 20 idle ticks, no edits |
| dumbbell | idle_1s |  | adastra | 1 | 248.1190 | 248.1190~248.1190 | 248.1190 |  | 0.0000 | 248.1190 | 0 | 0 | 1 | 1 | 0 | queue exhausted; filled=892 (< limit 8000000); no sealed verdict / 20 idle ticks, no edits |
| dumbbell | idle_1s |  | beyondoxygen | 1 | 0.0000 | 0.0000~0.0000 | 0.0000 |  | 0.0000 | 0.0000 | 1 | 1 | 1 | 0 | 0 | bake ok: newBlocks=891 (< LIMIT 8000000); hermetic=true / 20 idle ticks, no edits |
| dumbbell | idle_1s |  | naive | 1 | 0.0000 | 0.0000~0.0000 | 0.0000 |  | 0.0000 | 0.0000 | 1 | 1 | 1 | 0 | 0 | sealed: visited=892 cells, all inside original interior / 20 idle ticks, no edits |
| dumbbell | toggle_1 |  | starbeam | 1 | 3.7305 | 3.7305~3.7305 | 3.7305 | 0.0373 | 0.0842 | 0.7461 | 1 | 1 | 1 | 100 | 0 | toggles=1 +A=7 -A=0 groups=2 fallback=false / top-centre skin cell: remove on even ticks, restore o… |
| dumbbell | toggle_1 |  | naive | 1 | 1.3077 | 1.3077~1.3077 | 1.3077 | 0.0131 | 0.0172 | 0.2615 | 1 | 1 | 1 | 100 | 0 | sealed: visited=892 cells, all inside original interior / top-centre skin cell: remove on even tick… |
| dumbbell | batch_wall | K=256 | starbeam | 1 | 30.1382 | 30.1382~30.1382 | 30.1382 | 0.0196 | 9.1274 | 100.4607 | 1 | 1 | 1 | 6 | 0 | toggles=256 +A=1633 -A=6 groups=2 fallback=false / K=256 (effective 256 of 275 top skin cells): rem… |
| dumbbell | batch_wall | K=256 | naive | 1 | 0.1363 | 0.1363~0.1363 | 0.1363 | 0.0001 | 0.0492 | 0.4543 | 1 | 1 | 1 | 6 | 0 | sealed: visited=892 cells, all inside original interior / K=256 (effective 256 of 275 top skin cell… |
| dumbbell | batch_same_class | K=64 | starbeam | 1 | 0.0000 | 0.0000~0.0000 | 0.0000 | 0.0000 | 0.0000 | 0.0000 | 1 | 1 | 1 | 0 | 0 | diff: barrier class unchanged; engine not called / K=64 same-class edits in one tick: 32 PASSABLE->… |
| dumbbell | batch_same_class | K=64 | gc5 | 1 | 0.2349 | 0.2349~0.2349 | 0.2349 | 0.0037 | 0.2349 | 4.6980 | 1 | 1 | 1 | 1 | 0 | sealed: blocks=892 <= cap 8000000 / K=64 same-class edits in one tick: 32 PASSABLE->PASSABLE + 32 B… |
| dumbbell | batch_same_class | K=64 | northstar | 1 | 0.7389 | 0.7389~0.7389 | 0.0126 | 0.0115 | 0.0126 | 0.2520 |  | 1 | 1 | 2 | 34 | sealed: visited=892 <= cap 8000000 / K=64 same-class edits in one tick: 32 PASSABLE->PASSABLE + 32 … |
| dumbbell | batch_same_class | K=64 | adastra | 1 | 223.4101 | 223.4101~223.4101 | 223.4101 | 3.4908 | 223.4101 | 4468.2020 | 0 | 0 | 1 | 1 | 0 | queue exhausted; filled=892 (< limit 8000000); no sealed verdict / K=64 same-class edits in one tic… |
| dumbbell | batch_same_class | K=64 | beyondoxygen | 1 | 0.1485 | 0.1485~0.1485 | 0.0000 | 0.0023 | 0.0000 | 0.0000 | 1 | 1 | 1 | 1 | 1 | bake ok: newBlocks=891 (< LIMIT 8000000); hermetic=true / K=64 same-class edits in one tick: 32 PAS… |
| dumbbell | batch_same_class | K=64 | naive | 1 | 0.0184 | 0.0184~0.0184 | 0.0184 | 0.0003 | 0.0184 | 0.3680 | 1 | 1 | 1 | 1 | 0 | sealed: visited=892 cells, all inside original interior / K=64 same-class edits in one tick: 32 PAS… |
| dumbbell | dumbbell_plug | 20cycles | starbeam | 1 | 28.1941 | 28.1941~28.1941 | 28.1941 | 0.0783 | 1.6429 | 14.0971 | 1 | 1 | 1 | 40 | 0 | toggles=9 +A=0 -A=9 groups=2 fallback=false / all 9 plug cells removed on even ticks, restored on o… |
| dumbbell | dumbbell_plug | 20cycles | gc5 | 1 | 1.4284 | 1.4284~1.4284 | 1.1265 | 0.0040 | 0.0000 | 0.5633 | 1 | 1 | 1 | 3 | 1 | sealed: blocks=892 <= cap 8000000 / all 9 plug cells removed on even ticks, restored on odd ticks; … |
| dumbbell | dumbbell_plug | 20cycles | northstar | 1 | 3.1227 | 3.1227~3.1227 | 1.7893 | 0.0087 | 0.1228 | 0.8947 |  | 1 | 1 | 3 | 30 | sealed: visited=892 <= cap 8000000 / all 9 plug cells removed on even ticks, restored on odd ticks;… |
| dumbbell | dumbbell_plug | 20cycles | adastra | 1 | 470.0399 | 470.0399~470.0399 | 226.0212 | 1.3057 | 0.0000 | 113.0106 | 0 | 0 | 1 | 2 | 61 | queue exhausted; filled=892 (< limit 8000000); no sealed verdict / all 9 plug cells removed on even… |
| dumbbell | dumbbell_plug | 20cycles | beyondoxygen | 1 | 8.6624 | 8.6624~8.6624 | 8.5603 | 0.0241 | 0.4100 | 4.2802 | 1 | 1 | 1 | 40 | 1 | bake ok: newBlocks=891 (< LIMIT 8000000); hermetic=true / all 9 plug cells removed on even ticks, r… |
| dumbbell | dumbbell_plug | 20cycles | naive | 1 | 0.4381 | 0.4381~0.4381 | 0.4381 | 0.0012 | 0.0153 | 0.2191 | 1 | 1 | 1 | 40 | 0 | sealed: visited=892 cells, all inside original interior / all 9 plug cells removed on even ticks, r… |

## 3. Cadence 实测（1200 tick / 60 单编辑 tick / 60 edits；relaxed）

编辑来自 `workloads/normal-minute-ticks.txt`（真实玻璃房 1 分钟轨迹：1200 tick 中 60 个编辑 tick，每 tick 1 次编辑）；位置固定为 topCenter 单格，每次编辑翻转其 barrier 状态（第 1 次拆、第 2 次补，…，60 次后恢复 sealed）。setup 不计时；cadence 在同一 JVM 内按 engine 顺序、几何从小到大跑（后面的几何 JIT 已热；单次成本以 §1 独立 JVM 的 baseline 为准）。`rounds/calls` = 实测工作单元数（Starbeam applyChanges 调用数 / GC5 扫描 / AdAstra FloodFill / beyond bake / naive 全扫 / Northstar 完成轮数）；`work_ticks` = 有 compute 的 tick 数；`per_round_ms` = total/rounds；`max_tick_ms` = 最大单 tick；Northstar 的 `round_ticks_median[min~max]` 是完整轮覆盖的 tick 数（begin→onSealComplete 含）；`in_progress`=1 表示 1200 tick 结束时该轮尚未完成；`covered_end` 是结束时已访问/覆盖的格数。逐 tick 数据在 `cadence_ticks.csv`（含 audit 用每 tick compute/work）。

| geometry | engine | rounds/calls | work_ticks | total_ms | per_round_ms | mean_active_ms | max_tick_ms | first..last work tick | round_ticks_median[min~max] | in_progress | covered_end | sealed_end | completed_end | work_pattern | note |
|---|---|---|---|---|---|---|---|---|---|---|---|---|---|---|---|
| box10 | starbeam | 60 | 60 | 28.0654 | 0.467757 | 0.467757 | 17.447300 | 387..1182 |  | -1 | 1000 | 1 | 1 | edit-ticks-only | toggles=1 +A=1 -A=0 groups=1 fallback=false |
| net4 | starbeam | 60 | 60 | 8.3250 | 0.138750 | 0.138750 | 0.430400 | 387..1182 |  | -1 | 2808 | 1 | 1 | edit-ticks-only | toggles=1 +A=1 -A=0 groups=1 fallback=false |
| box16 | starbeam | 60 | 60 | 5.8067 | 0.096778 | 0.096778 | 0.423100 | 387..1182 |  | -1 | 4096 | 1 | 1 | edit-ticks-only | toggles=1 +A=1 -A=0 groups=1 fallback=false |
| shell64 | starbeam | 60 | 60 | 12.1525 | 0.202542 | 0.202542 | 1.363000 | 387..1182 |  | -1 | 238328 | 1 | 1 | edit-ticks-only | toggles=1 +A=1 -A=0 groups=1 fallback=false |
| box10 | gc5 | 60 | 60 | 49.5814 | 0.826357 | 0.826357 | 4.698600 | 0..1180 |  | -1 | 999 | 1 | 1 | every 20 ticks (from 0 to 1180) | sealed: blocks=999 <= cap 8000000 |
| net4 | gc5 | 60 | 60 | 135.7764 | 2.262940 | 2.262940 | 6.223100 | 0..1180 |  | -1 | 2807 | 1 | 1 | every 20 ticks (from 0 to 1180) | sealed: blocks=2807 <= cap 8000000 |
| box16 | gc5 | 60 | 60 | 122.2046 | 2.036743 | 2.036743 | 11.440800 | 0..1180 |  | -1 | 4095 | 1 | 1 | every 20 ticks (from 0 to 1180) | sealed: blocks=4095 <= cap 8000000 |
| shell64 | gc5 | 60 | 60 | 18985.4669 | 316.424448 | 316.424448 | 412.517600 | 0..1180 |  | -1 | 238327 | 1 | 1 | every 20 ticks (from 0 to 1180) | sealed: blocks=238327 <= cap 8000000 |
| box10 | northstar | 43 | 387 | 65.9176 | 1.532967 | 0.170330 | 3.845500 | 0..1184 | 9.0000[9.0000~9.0000] | 0 | 999 | 1 | 1 | progressive (multiple rounds), work in 387/1200 ticks | sealed: visited=999 <= cap 8000000 |
| net4 | northstar | 29 | 667 | 77.5624 | 2.674566 | 0.116285 | 2.173400 | 0..1198 | 23.0000[23.0000~23.0000] | 0 | 2807 | 1 | 1 | progressive (multiple rounds), work in 667/1200 ticks | sealed: visited=2807 <= cap 8000000 |
| box16 | northstar | 23 | 763 | 55.8023 | 2.426187 | 0.073135 | 1.459200 | 0..1199 | 33.0000[33.0000~33.0000] | 1 | 592 |  | 0 | progressive (multiple rounds), work in 763/1200 ticks | in progress: visited=592 queue=208 (visited+queue < cap 8000000) |
| shell64 | northstar | 0 | 1200 | 56.6424 |  | 0.047202 | 1.522200 | 0..1199 |  | 1 | 158910 |  | 0 | every 1 ticks (from 0 to 1199) | in progress: visited=158910 queue=5438 (visited+queue < cap 8000000) |
| box10 | adastra | 12 | 12 | 3467.8951 | 288.991258 | 288.991258 | 306.077500 | 0..1100 |  | -1 | 999 | 0 | 1 | every 100 ticks (from 0 to 1100) | queue exhausted; filled=999 (< limit 8000000); no sealed verdict |
| net4 | adastra | 12 | 12 | 2169.4677 | 180.788975 | 180.788975 | 332.845600 | 0..1100 |  | -1 | 2807 | 0 | 1 | every 100 ticks (from 0 to 1100) | queue exhausted; filled=2807 (< limit 8000000); no sealed verdict |
| box16 | adastra | 12 | 12 | 2092.1519 | 174.345992 | 174.345992 | 285.569100 | 0..1100 |  | -1 | 4095 | 0 | 1 | every 100 ticks (from 0 to 1100) | queue exhausted; filled=4095 (< limit 8000000); no sealed verdict |
| shell64 | adastra | 12 | 12 | 4948.1375 | 412.344792 | 412.344792 | 490.168800 | 0..1100 |  | -1 | 238327 | 0 | 1 | every 100 ticks (from 0 to 1100) | queue exhausted; filled=238327 (< limit 8000000); no sealed verdict |
| box10 | beyondoxygen | 60 | 60 | 96.8496 | 1.614160 | 1.614160 | 3.319900 | 388..1183 |  | -1 | 999 | 1 | 1 | edit-ticks+1 (deferred bake) | bake ok: newBlocks=999 (< LIMIT 8000000); hermetic=true |
| net4 | beyondoxygen | 60 | 60 | 39.6674 | 0.661123 | 0.661123 | 0.923900 | 388..1183 |  | -1 | 2807 | 1 | 1 | edit-ticks+1 (deferred bake) | bake ok: newBlocks=2807 (< LIMIT 8000000); hermetic=true |
| box16 | beyondoxygen | 60 | 60 | 57.0542 | 0.950903 | 0.950903 | 10.027500 | 388..1183 |  | -1 | 4095 | 1 | 1 | edit-ticks+1 (deferred bake) | bake ok: newBlocks=4095 (< LIMIT 8000000); hermetic=true |
| shell64 | beyondoxygen | 60 | 60 | 5187.9901 | 86.466502 | 86.466502 | 268.527200 | 388..1183 |  | -1 | 238327 | 1 | 1 | edit-ticks+1 (deferred bake) | bake ok: newBlocks=238327 (< LIMIT 8000000); hermetic=true |
| box10 | naive | 60 | 60 | 4.4660 | 0.074433 | 0.074433 | 0.127000 | 387..1182 |  | -1 | 1000 | 1 | 1 | edit-ticks-only | sealed: visited=1000 cells, all inside original interior |
| net4 | naive | 60 | 60 | 4.5954 | 0.076590 | 0.076590 | 0.134100 | 387..1182 |  | -1 | 2808 | 1 | 1 | edit-ticks-only | sealed: visited=2808 cells, all inside original interior |
| box16 | naive | 60 | 60 | 1.0188 | 0.016980 | 0.016980 | 0.119200 | 387..1182 |  | -1 | 4096 | 1 | 1 | edit-ticks-only | sealed: visited=4096 cells, all inside original interior |
| shell64 | naive | 60 | 60 | 52.5199 | 0.875332 | 0.875332 | 2.013700 | 387..1182 |  | -1 | 238328 | 1 | 1 | edit-ticks-only | sealed: visited=238328 cells, all inside original interior |

## 4. CPU/min 模型输入（`cpu_model_inputs.csv`）

单次调用成本取 §1 的 baseline `main_ms`（中位）；调用频率取 §3 cadence 实测的 rounds/min（1200 tick = 60 s，表中即 `rounds` 列）；同时给出 `per_round_ms`（cadence 实测）与 `total_ms/min`。**线性模型**：`CPU_per_min ≈ Σ_runner (calls_per_min × baseline_main_ms)`（再按事件权重拆分；Starbeam 的 edit 成本还取决于 add/remove 比例，见 §5）。注意 Northstar 单轮若在 1200 tick 内未完成，则 rounds/min 不能直接用 0 或 1 代替——见 §3 的 in_progress/covered_end 与 KEY_FINDINGS.md 的说明。

| geometry | engine | baseline_main_ms | baseline_main_ticks | cold_start_init_ms | sealed_completed | cap | cadence_rounds_per_min | cadence_work_ticks | cadence_total_ms | cadence_per_round_ms | cadence_max_tick_ms | northstar_round_ticks_from_baseline | implied_rounds_per_min | single_call_cost_ms | linear_model_ms_per_min | cadence_work_pattern | cadence_in_progress | covered_cells_end | note |
|---|---|---|---|---|---|---|---|---|---|---|---|---|---|---|---|---|---|---|---|
| box10 | starbeam | 6.7141 | 1 | 0.4403 | 1/1 | -1 | 60 | 60 | 28.065400 | 0.467757 | 17.447300 |  |  | remove=0.0056;restore=0.0151 | 0.6210 | edit-ticks-only | -1 | 1000 | Starbeam baseline = rebuildIndexFromMap (cold index), NOT per-call; model uses 30 remove + 30 restore per minute from edit_cost_decomposition.csv |
| net4 | starbeam | 1.9637 | 1 | 0.2976 | 1/1 | -1 | 60 | 60 | 8.325000 | 0.138750 | 0.430400 |  |  | remove=0.0187;restore=0.0711 | 2.6925 | edit-ticks-only | -1 | 2808 | Starbeam baseline = rebuildIndexFromMap (cold index), NOT per-call; model uses 30 remove + 30 restore per minute from edit_cost_decomposition.csv |
| box16 | starbeam | 4.4174 | 1 | 0.4315 | 1/1 | -1 | 60 | 60 | 5.806700 | 0.096778 | 0.423100 |  |  | remove=0.0063;restore=0.0194 | 0.7710 | edit-ticks-only | -1 | 4096 | Starbeam baseline = rebuildIndexFromMap (cold index), NOT per-call; model uses 30 remove + 30 restore per minute from edit_cost_decomposition.csv |
| shell64 | starbeam | 98.2058 | 1 | 2.1388 | 1/1 | -1 | 60 | 60 | 12.152500 | 0.202542 | 1.363000 |  |  | remove=6.2264;restore=0.1224 | 190.4640 | edit-ticks-only | -1 | 238328 | Starbeam baseline = rebuildIndexFromMap (cold index), NOT per-call; model uses 30 remove + 30 restore per minute from edit_cost_decomposition.csv |
| box10 | gc5 | 0.5297 | 1 | 0.0009 | 1/1 | 8000000 | 60 | 60 | 49.581400 | 0.826357 | 4.698600 |  |  | 0.5297 | 31.7820 | every 20 ticks (from 0 to 1180) | -1 | 999 | 60 calls/min x baseline full-pass cost (in-room; leak cost differs: see README/KEY_FINDINGS) |
| net4 | gc5 | 0.6658 | 1 | 0.0008 | 1/1 | 8000000 | 60 | 60 | 135.776400 | 2.262940 | 6.223100 |  |  | 0.6658 | 39.9480 | every 20 ticks (from 0 to 1180) | -1 | 2807 | 60 calls/min x baseline full-pass cost (in-room; leak cost differs: see README/KEY_FINDINGS) |
| box16 | gc5 | 1.6884 | 1 | 0.0008 | 1/1 | 8000000 | 60 | 60 | 122.204600 | 2.036743 | 11.440800 |  |  | 1.6884 | 101.3040 | every 20 ticks (from 0 to 1180) | -1 | 4095 | 60 calls/min x baseline full-pass cost (in-room; leak cost differs: see README/KEY_FINDINGS) |
| shell64 | gc5 | 256.2851 | 1 | 0.0007 | 1/1 | 8000000 | 60 | 60 | 18985.466900 | 316.424448 | 412.517600 |  |  | 256.2851 | 15377.1060 | every 20 ticks (from 0 to 1180) | -1 | 238327 | 60 calls/min x baseline full-pass cost (in-room; leak cost differs: see README/KEY_FINDINGS) |
| box10 | northstar | 4.1610 | 9 | 0.0038 | 1/1 | 8000000 | 43 | 387 | 65.917600 | 1.532967 | 3.845500 | 9 | 41.3793 | 4.1610 | 178.9230 | progressive (multiple rounds), work in 387/1200 ticks | 0 | 999 | cadence completed rounds counted directly (rounds x baseline round cost) |
| net4 | northstar | 1.1408 | 23 | 0.0014 | 1/1 | 8000000 | 29 | 667 | 77.562400 | 2.674566 | 2.173400 | 23 | 27.9070 | 1.1408 | 33.0832 | progressive (multiple rounds), work in 667/1200 ticks | 0 | 2807 | cadence completed rounds counted directly (rounds x baseline round cost) |
| box16 | northstar | 5.1100 | 33 | 0.0038 | 1/1 | 8000000 | 23 | 763 | 55.802300 | 2.426187 | 1.459200 | 33 | 22.6415 | 5.1100 | 117.5300 | progressive (multiple rounds), work in 763/1200 ticks | 1 | 592 | cadence completed rounds counted directly (rounds x baseline round cost) |
| shell64 | northstar | 135.9023 | 1863 | 0.0043 | 1/1 | 8000000 | 0 | 1200 | 56.642400 |  | 1.522200 | 1863 | 0.6373 | 135.9023 | 86.6079 | every 1 ticks (from 0 to 1199) | 1 | 158910 | cadence round in progress at 1200 ticks (rounds=0, covered=158910); implied rounds/min = 1200/(baseline main_ticks + 20 cooldown) |
| box10 | adastra | 101.1956 | 1 | 0.0006 | 0/1 | 8000000 | 12 | 12 | 3467.895100 | 288.991258 | 306.077500 |  |  | 101.1956 | 1214.3472 | every 100 ticks (from 0 to 1100) | -1 | 999 | 12 calls/min x baseline full-pass cost (in-room; leak cost differs: see README/KEY_FINDINGS) |
| net4 | adastra | 125.7623 | 1 | 0.0007 | 0/1 | 8000000 | 12 | 12 | 2169.467700 | 180.788975 | 332.845600 |  |  | 125.7623 | 1509.1476 | every 100 ticks (from 0 to 1100) | -1 | 2807 | 12 calls/min x baseline full-pass cost (in-room; leak cost differs: see README/KEY_FINDINGS) |
| box16 | adastra | 114.4078 | 1 | 0.0008 | 0/1 | 8000000 | 12 | 12 | 2092.151900 | 174.345992 | 285.569100 |  |  | 114.4078 | 1372.8936 | every 100 ticks (from 0 to 1100) | -1 | 4095 | 12 calls/min x baseline full-pass cost (in-room; leak cost differs: see README/KEY_FINDINGS) |
| shell64 | adastra | 372.3522 | 1 | 0.0014 | 0/1 | 8000000 | 12 | 12 | 4948.137500 | 412.344792 | 490.168800 |  |  | 372.3522 | 4468.2264 | every 100 ticks (from 0 to 1100) | -1 | 238327 | 12 calls/min x baseline full-pass cost (in-room; leak cost differs: see README/KEY_FINDINGS) |
| box10 | beyondoxygen | 2.7036 | 1 | 0.0013 | 1/1 | 8000000 | 60 | 60 | 96.849600 | 1.614160 | 3.319900 |  |  | 2.7036 | 162.2160 | edit-ticks+1 (deferred bake) | -1 | 999 | 60 bakes/min (one per edit tick, deferred to next tick) x baseline bake cost (in-room; leak bakes cost ~8M-cap flood) |
| net4 | beyondoxygen | 0.8817 | 1 | 0.0009 | 1/1 | 8000000 | 60 | 60 | 39.667400 | 0.661123 | 0.923900 |  |  | 0.8817 | 52.9020 | edit-ticks+1 (deferred bake) | -1 | 2807 | 60 bakes/min (one per edit tick, deferred to next tick) x baseline bake cost (in-room; leak bakes cost ~8M-cap flood) |
| box16 | beyondoxygen | 1.7825 | 1 | 0.0012 | 1/1 | 8000000 | 60 | 60 | 57.054200 | 0.950903 | 10.027500 |  |  | 1.7825 | 106.9500 | edit-ticks+1 (deferred bake) | -1 | 4095 | 60 bakes/min (one per edit tick, deferred to next tick) x baseline bake cost (in-room; leak bakes cost ~8M-cap flood) |
| shell64 | beyondoxygen | 249.5290 | 1 | 0.0017 | 1/1 | 8000000 | 60 | 60 | 5187.990100 | 86.466502 | 268.527200 |  |  | 249.5290 | 14971.7400 | edit-ticks+1 (deferred bake) | -1 | 238327 | 60 bakes/min (one per edit tick, deferred to next tick) x baseline bake cost (in-room; leak bakes cost ~8M-cap flood) |
| box10 | naive | 0.0804 | 1 | 0.0008 | 1/1 | -1 | 60 | 60 | 4.466000 | 0.074433 | 0.127000 |  |  | 0.0804 | 4.8240 | edit-ticks-only | -1 | 1000 | 60 calls/min x baseline full-pass cost (in-room; leak cost differs: see README/KEY_FINDINGS) |
| net4 | naive | 0.0665 | 1 | 0.0012 | 1/1 | -1 | 60 | 60 | 4.595400 | 0.076590 | 0.134100 |  |  | 0.0665 | 3.9900 | edit-ticks-only | -1 | 2808 | 60 calls/min x baseline full-pass cost (in-room; leak cost differs: see README/KEY_FINDINGS) |
| box16 | naive | 0.3507 | 1 | 0.0012 | 1/1 | -1 | 60 | 60 | 1.018800 | 0.016980 | 0.119200 |  |  | 0.3507 | 21.0420 | edit-ticks-only | -1 | 4096 | 60 calls/min x baseline full-pass cost (in-room; leak cost differs: see README/KEY_FINDINGS) |
| shell64 | naive | 3.2182 | 1 | 0.0022 | 1/1 | -1 | 60 | 60 | 52.519900 | 0.875332 | 2.013700 |  |  | 3.2182 | 193.0920 | edit-ticks-only | -1 | 238328 | 60 calls/min x baseline full-pass cost (in-room; leak cost differs: see README/KEY_FINDINGS) |

## 5. 校验（Starbeam；relaxed 不改变 Starbeam）

- 校验行数：73；完整行（verify+partition）：59；`verify()` 通过 59/59；engine oracle 通过 59/59；独立 oracle 通过 73/73。
| stage | rows | verify_ok(full) | independent_ok |
|---|---|---|---|
| baseline | 10 | 8/10 | 10/10 |
| open | 10 | 8/10 | 10/10 |
| main_end | 31 | 25/31 | 31/31 |
| open_batch | 10 | 8/10 | 10/10 |
| same_class_edit | 10 | 8/10 | 10/10 |
| plugs_removed | 1 | 1/1 | 1/1 |
| plugs_restored | 1 | 1/1 | 1/1 |

校验全部通过（完整行 verify + 两个 oracle 对拍；轻量行独立 oracle 计数对拍）。

## 6. 说明与限制

- relaxed 只放宽模组体积 cap；Northstar 仍是 128 dequeued cells/tick + 20 tick checkDelay（shell200 单轮需要数万 tick，raw.csv 保留每一 tick；见 `KEY_FINDINGS.md` 的 round 周期）。
- shell200/shell128 上 GC5/beyond/AdAstra 的完整 BFS 是对象密集型（HashSet<Pos> / AirBlockData / LinkedHashSet 装箱），单次可能数秒并占用大量堆；本轮若某组合超出时间预算/内存/被跳过，会在 `KEY_FINDINGS.md` 的“实际执行/跳过”表与 `matrix.csv` 中如实说明，不外推。
- 单次成本用 baseline（完整一次）；cadence 的 per-round 来自 1200 tick 内实测（可能包含 JIT/GC/共租噪声）。CPU/min 线性模型是**量级估算**，不含世界/调度/网络/存档；见 `KEY_FINDINGS.md`。
- 所有原始数据：`raw.csv`、`summary.csv`、`validation.csv`、`matrix.csv`、`cadence.csv`、`cadence_ticks.csv`、`cpu_model_inputs.csv`。
