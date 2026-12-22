import csv, statistics
for e in ["gc5","northstar","adastra","beyondoxygen"]:
    p=f"results/kernel-mincap-all/summary/baseline_small_r5_{e}.csv"
    rows=list(csv.DictReader(open(p, encoding="utf-8")))
    by={}
    for r in rows: by.setdefault(r["geometry"],[]).append(float(r["main_total_ms"]))
    print(f"-- {e}")
    print("  " + "  ".join(f"{g}:{statistics.median(v):.3f}[{min(v):.3f}-{max(v):.3f}]" for g,v in by.items()))
