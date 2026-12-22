import csv
rows=list(csv.DictReader(open(r"results/kernel-mincap-all/mincap_all.csv", encoding="utf-8")))
print("agg rows:", len(rows), "baseline:", sum(1 for r in rows if r["scenario"]=="baseline"), "edit:", sum(1 for r in rows if r["scenario"]!="baseline"))
bad=[r for r in rows if r["scenario"]!="rate_sweep" and (r["completed"]!="1" or r["converged"]!="1")]
print("bad non-rate rows:", len(bad))
for r in bad[:10]: print(r["engine"],r["geometry"],r["scenario"],r["param"],r["completed"],r["converged"],r["sealed"])
rs=[r for r in rows if r["scenario"]=="rate_sweep"]
print("rate rows:", len(rs), "sealed values:", sorted({r["sealed"] for r in rs}), "completed:", sorted({r["completed"] for r in rs}), "converged:", sorted({r["converged"] for r in rs}))
rr=list(csv.DictReader(open(r"results/kernel-mincap-all/mincap_all_runs.csv", encoding="utf-8")))
print("formal runs:", len(rr))
print("shell200 edit rows:")
for r in rows:
    if r["geometry"]=="shell200" and r["scenario"]!="baseline":
        print(f"  {r['engine']:12} {r['scenario']:15} {r['param']:6} main={float(r['main_total_ms']):12.2f} settle={float(r['settle_total_ms']):11.2f} total={float(r['total_ms']):12.2f} sealed={r['sealed']} completed={r['completed']} conv={r['converged']} rounds={r['rounds']}")
