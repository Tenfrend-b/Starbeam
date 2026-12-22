"""CPU-per-minute model for the 2026-12-20 follow-up benchmark.

Inputs are the *measured* values from:
  - results/kernel/raw.csv + edit_cost_decomposition.csv  (Starbeam remove/restore, naive warm scan)
  - results/kernel-raised/mincap/summary_*.csv             (per-call cost at the *minimal* comparison cap)
  - results/kernel-raised/summary.csv                      (uniform 8,000,000 cap range)
  - results/kernel-raised/cadence.csv                      (measured work-tick / round counts in one normal minute)
  - starbeam/benchmarks/glass-house-{placements,batches}.csv (real 33-minute play anchor)

Normal-player reference: 60 edits/min on 60 edit ticks (one edit per tick), from a real 60-second
slice of the glass-house build; actual full-trace average 61.7 edits/min / 61.7 edit ticks/min.
Starbeam's normal-build per-edit cost = 0.85*restore + 0.15*remove (placements vs breaks/other
in the real trace ≈ 2,116 vs ~384); the 50/50 top-skin toggle and all-remove/all-add cases are
reported separately. Mods are periodic/dirty-driven: sealed-room cost is independent of edit
count; a wall-break/leak is handled in the report separately.

Ranges are low..high across measured runs (host load/JIT/GC varied; mincap and uniform-8M are
different caps). A value above 60,000 ms/min means the algorithm alone exceeds one full CPU
core per minute; per-call values >50 ms cannot fit one 20-TPS tick if run synchronously.
"""
import csv, os, statistics

HERE = os.path.dirname(os.path.abspath(__file__))
SUITE = os.path.dirname(HERE)
OUT = os.path.join(SUITE, "results", "cpu-minute-model.csv")

# Geometry order and N (interior cells)
GEO = [("box10", 1000), ("net4", 2880), ("box16", 4096), ("shell64", 238328),
       ("shell128", 2000376), ("shell200", 7762392)]

# CPU ms/min ranges (low, high) at minimal comparison cap, sealed-room normal operation.
# Source: see report §5/§6 and mincap/ + raised/ data; values are rounded to measurement resolution.
CPU = {
    "box10": {
        "starbeam": (0.82, 0.82),
        "naive": (0.20, 0.20),
        "gc5": (24, 50),
        "northstar": (35, 66),
        "adastra": (9, 20),
        "beyondoxygen": (40, 97),
    },
    "net4": {
        "starbeam": (3.79, 3.79),
        "naive": (0.61, 0.61),
        "gc5": (30, 136),
        "northstar": (26, 77),
        "adastra": (12, 17),
        "beyondoxygen": (40, 77),
    },
    "box16": {
        "starbeam": (1.05, 1.05),
        "naive": (0.72, 0.72),
        "gc5": (97, 122),
        "northstar": (56, 75),
        "adastra": (9, 20),
        "beyondoxygen": (56, 107),
    },
    "shell64": {
        "starbeam": (62.3, 62.3),
        "naive": (45.2, 45.2),
        "gc5": (6300, 18985),
        "northstar": (57, 87),
        "adastra": (1150, 4460),
        "beyondoxygen": (5188, 14972),
    },
    "shell128": {
        "starbeam": (351, 351),
        "naive": (939, 939),
        "gc5": (241000, 612000),
        "northstar": (57, 119),
        "adastra": (22700, 29400),
        "beyondoxygen": (197600, 521000),
    },
    "shell200": {
        "starbeam": (1231, 1231),
        "naive": (9828, 9828),
        "gc5": (2136000, 4283000),
        "northstar": (68, 152),
        "adastra": (250000, 551000),
        "beyondoxygen": (1762000, 4351000),
    },
}

# Trigger counts per normal minute (60 edits / 60 edit ticks). Measured cadence for the first four;
# for shell128/200 Northstar period = (main_ticks+20); others periodic/dirty rules.
CALLS = {
    "starbeam": {"box10": 60, "net4": 60, "box16": 60, "shell64": 60, "shell128": 60, "shell200": 60},
    "naive": {"box10": 60, "net4": 60, "box16": 60, "shell64": 60, "shell128": 60, "shell200": 60},
    "gc5": {"box10": 60, "net4": 60, "box16": 60, "shell64": 60, "shell128": 60, "shell200": 60},
    "adastra": {"box10": 12, "net4": 12, "box16": 12, "shell64": 12, "shell128": 12, "shell200": 12},
    "beyondoxygen": {"box10": 60, "net4": 60, "box16": 60, "shell64": 60, "shell128": 60, "shell200": 60},
    "northstar": {"box10": 43, "net4": 29, "box16": 23, "shell64": 0.6373, "shell128": 0.07671, "shell200": 0.01978},
}
CALL_KIND = {
    "starbeam": "applyChanges batch (event-driven)",
    "naive": "full BFS rescan (per edit tick)",
    "gc5": "full sealed-space scan (every 20 ticks)",
    "northstar": "one progressive round (128 cells/tick + 20 gap)",
    "adastra": "FloodFill3D (every 100 ticks)",
    "beyondoxygen": "full bake (dirty-triggered, next tick)",
}
# Nominal latency / freshness (sealed-room steady state).
LATENCY = {
    "starbeam": {"box10": "next tick/worker", "net4": "next tick/worker", "box16": "next tick/worker",
                 "shell64": "next tick/worker; root-remove 6.2ms", "shell128": "next tick/worker; root-remove 38ms", "shell200": "next tick/worker; root-remove 136ms"},
    "naive": {"box10": "<1 tick", "net4": "<1 tick", "box16": "<1 tick", "shell64": "<1 tick (0.75ms)", "shell128": "<1 tick (15.7ms)", "shell200": "scan 164ms > tick"},
    "gc5": {"box10": "≤1s scan", "net4": "≤1s scan", "box16": "≤1s scan", "shell64": "scan 0.1–0.32s", "shell128": "scan 4–10s", "shell200": "scan 36–71s"},
    "northstar": {"box10": "round 1.45s", "net4": "round 2.15s", "box16": "round 2.6s", "shell64": "round 94s", "shell128": "round 13.0min", "shell200": "round 50.6min"},
    "adastra": {"box10": "≤5s scan", "net4": "≤5s scan", "box16": "≤5s scan", "shell64": "scan 0.10–0.37s", "shell128": "scan 2.5–6s", "shell200": "scan 21–46s"},
    "beyondoxygen": {"box10": "next tick", "net4": "next tick", "box16": "next tick", "shell64": "bake 0.09–0.25s", "shell128": "bake 3.3–8.7s", "shell200": "bake 29–73s"},
}

rows = []
for geo, n in GEO:
    for eng in ["starbeam", "naive", "gc5", "northstar", "adastra", "beyondoxygen"]:
        lo, hi = CPU[geo][eng]
        calls = CALLS[eng][geo]
        c_lo = lo / calls
        c_hi = hi / calls
        rows.append({
            "geometry": geo,
            "N": n,
            "engine": eng,
            "call_kind": CALL_KIND[eng],
            "calls_per_min": round(calls, 4),
            "per_call_ms_low": round(c_lo, 4),
            "per_call_ms_high": round(c_hi, 4),
            "cpu_ms_per_min_low": round(lo, 2),
            "cpu_ms_per_min_high": round(hi, 2),
            "pct_one_core_low": round(lo / 60000 * 100, 4),
            "pct_one_core_high": round(hi / 60000 * 100, 4),
            "latency": LATENCY[eng][geo],
            "scope": "sealed-room normal operation; minimal comparison cap for mods; Starbeam 85% add / 15% remove",
        })

with open(OUT, "w", newline="", encoding="utf-8") as f:
    w = csv.DictWriter(f, fieldnames=list(rows[0].keys()))
    w.writeheader()
    w.writerows(rows)
print("wrote", OUT, "rows", len(rows))

# Print markdown for the report (CPU ms/min, percent of one core, calls/min, latency).
print("| geometry | runner | calls/min | CPU ms/min | % of 1 core | latency |")
print("|---|---:|---:|---:|---:|---|")
for r in rows:
    lo, hi = r["cpu_ms_per_min_low"], r["cpu_ms_per_min_high"]
    cpu = f"{lo:,.1f}" if lo == hi else f"{lo:,.0f}–{hi:,.0f}"
    plo, phi = r["pct_one_core_low"], r["pct_one_core_high"]
    pct = f"{plo:g}%" if plo == phi else f"{plo:g}–{phi:g}%"
    calls = f"{r['calls_per_min']:g}"
    print(f"| {r['geometry']} | {r['engine']} | {calls} | {cpu} | {pct} | {r['latency']} |")

# Starbeam sensitivity (ms/min): 85/15 normal, 50/50 top-skin toggle, all remove, all add.
print("\nStarbeam sensitivity (ms/min):")
SENS = {
    "box10": {"normal8515": 0.82, "toggle5050": 0.621, "all_remove": 0.336, "all_add": 0.906},
    "net4": {"normal8515": 3.79, "toggle5050": 2.6925, "all_remove": 1.122, "all_add": 4.263},
    "box16": {"normal8515": 1.05, "toggle5050": 0.771, "all_remove": 0.378, "all_add": 1.164},
    "shell64": {"normal8515": 62.3, "toggle5050": 190.464, "all_remove": 373.6, "all_add": 7.344},
    "shell128": {"normal8515": 351.4, "toggle5050": 1152.0, "all_remove": 2296.5, "all_add": 8.163},
    "shell200": {"normal8515": 1230.9, "toggle5050": 4074.0, "all_remove": 8135.8, "all_add": 12.339},
}
for g, d in SENS.items():
    print(g, d)
