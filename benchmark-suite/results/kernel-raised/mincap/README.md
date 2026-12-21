# minimal cap（"刚好够"）baseline — `--caps minimal`

**规则**：对每个 geometry，模组 cap = `max(默认玩法 cap, N + 4096)`，其中 `N = geometry.interiorCount`（含 plug；dumbbell 1793）。GC5/Northstar/beyond/AdAstra 同规则：
`GC5 max(1024, N+4096)`、`Northstar max(4096, N+4096)`、`AdAstra max(6000, N+4096)`、`beyond max(2048, N+4096)`。Northstar 仍保持 **128 dequeued cells/tick、max 4096 checks/tick、checkDelay=20**（只提高 `maximumSealed`）。Starbeam/naive 不变（无体积 cap）。
这是"刚好够对比"的 cap：小房间不再被 uniform-8M 的预分配扭曲，大几何仍接近 8M（因为必须覆盖 7.76M 格）。它与 `default`（玩法原值，超限失败）和 `relaxed`（统一 8,000,000）都不同——三种口径不可混用。

## 三轮 cap 对照

| 模式 | 语义 | 用途 |
|---|---|---|
| `default` | 1024 / 4096 / 6000 / 2048 | 原 `results/kernel/`：超限即失败/截断，反映玩法默认行为 |
| `relaxed` | 四者统一 8,000,000 | `results/kernel-raised/`：统一最大值；大密封房能扫完，但 AdAstra 8M 预分配拖慢小房间（box10 baseline ~101–119 ms vs minimal ~1.2 ms）；泄漏也会淹到 8M |
| `minimal` | `max(default, N+4096)` | 本目录：**CPU/min 单次成本首选**；小房间公平、大几何接近 8M |

## 实测（`mincap_table.csv`）

小几何 box10/net4/box16：W=1、R=2，warm 中位数；大几何 shell64/128/200：W=0、R=1（单次完整通过）。所有 run `completed=1`；除 AdAstra（无密封布尔，sealed 恒 0）外 `sealed=1`。

| geometry | cap（GC5/Northstar/beyond；AdAstra） | GC5 ms | Northstar ms / ticks | beyond ms | AdAstra ms |
|---|---|---:|---:|---:|---:|
| box10 | 5096 / 5096 / 5096；6000 | 0.639 | 0.860 / 9 | 0.857 | 1.237 |
| net4 | 6904（四者） | 2.057 | 1.292 / 23 | 1.215 | 1.210 |
| box16 | 8192（四者） | 1.826 | 2.970 / 33 | 1.468 | 1.179 |
| shell64 | 242424（四者） | 104.998 | 89.242 / 1863 | 87.904 | 96.161 |
| shell128 | 2004472（四者） | 4015.702 | 741.557 / 15629 | 3293.519 | 2451.591 |
| shell200 | 7766488（四者） | 35623.940 | 3458.911 / 60645 | 29371.352 | 20829.278 |

其他几何按规则的 cap（本轮未重跑 baseline，供参考）：box5 GC5/N/be 4221、AdAstra 6000；box8 4608/6000；box12 5824/6000；box18 9928（四者）；box32 36864（四者）；hall_x/y/z 7183（四者）；sphere9 7167（四者）；utube 4771/6000；dumbbell 5889（GC5/N/be）、6000（AdAstra；默认 dumbbell baseline 只扫源侧 892 格，minimal 下仍只用 892 格，不会完成全网，见原报告）。

**Northstar box16**：默认 cap 4096 时在 `visited=4034` 因 `visited+queue ≥ 4096` early-out 失败（原 `results/kernel`）；minimal cap 8192 → 33 tick、2.970 ms、**sealed=1**，early-out 问题在"刚好够"的 cap 下消失。**GC5 box16** 默认 1024 → blocks=1025 失败；minimal 8192 → sealed。**AdAstra box10**：uniform 8M ~101 ms → minimal 1.237 ms（约 82×；其 cap 是 6000 而非 8M，预分配大小从 8M 回到 6000），印证 lead 的发现。

## 数据/复跑

目录内：`mincap_table.csv`（合并表，推荐）；`summary_<engine>.csv` + `raw_<engine>.csv`（大几何 shell64/128/200 + 冷 box10/net4/box16）；`summary_small_<engine>.csv` + `raw_small_<engine>.csv`（box10/net4/box16，W=1,R=2）；`log_*.log`。
复跑示例（benchmark-suite 目录）：
```powershell
java -Xmx4g -XX:+UseSerialGC -cp "harness\out;..\starbeam\starbeam-core\target\starbeam-core-1.0.jar;..\starbeam\starbeam-engine\target\starbeam-engine-1.0.jar;harness\lib\fastutil-8.5.9.jar" `
  bench.Main --mode run --engine gc5 --caps minimal --preset baseline-only `
  --geometries box10,net4,box16,shell64,shell128,shell200 --warmups 1 --reps 2 `
  --out results\kernel-raised\mincap\raw_gc5_warm.csv --summary-out results\kernel-raised\mincap\summary_gc5_warm.csv `
  --validation-out results\kernel-raised\mincap\validation_gc5_warm.csv --out-dir results\kernel-raised\mincap
```
（大几何可把 `--geometries shell64,shell128,shell200 --warmups 0 --reps 1` 分开跑以省时。）

## 注意

- 共租噪声：minimal 的 shell200 单次 GC5 35.6 s / AdAstra 20.8 s / beyond 29.4 s，而 18:38 独立探针（uniform 8M）为 60.5 / 38.5 / 64.5 s；同一代码 cap 仅差 3%，差异主要来自机器负载（±~2×）。小几何 warm 数与 AdAstra 的结构性 80–110× 差距是可靠的；大几何绝对秒数请按量级/带不确定度使用，或空闲时复跑。
- minimal 只跑了 baseline（lead 要求：如时间紧只跑 baseline）；idle_1s/cadence 不适用（cadence 用的是 uniform 8M 语义，见 `../cadence.csv` 与 `../KEY_FINDINGS.md` §4/§6）。Starbeam/naive 无 cap 变化，原 `results/kernel` 的 baseline 可继续使用。
- 未修改原 `results/kernel/`。
