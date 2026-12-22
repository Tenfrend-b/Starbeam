import csv, glob, os
root = r"results/kernel-mincap-all/summary"
engines = ["gc5","northstar","adastra","beyondoxygen"]
print("=== shell baseline rows ===")
for e in engines:
    p = os.path.join(root, f"baseline_shell_{e}.csv")
    for r in csv.DictReader(open(p, encoding="utf-8")):
        print(f"{e:12} {r['geometry']:8} main_total_ms={float(r['main_total_ms']):10.3f} ticks={r['main_ticks']:>6} sealed={r['sealed_end']} completed={r['completed_end']} cells={r['cells_end']} limit={r['limit']} setup_ms={float(r['setup_ms']):.1f}")
print()
print("=== small baseline medians (formal runs) ===")
for e in engines:
    p = os.path.join(root, f"baseline_small_{e}.csv")
    rows = list(csv.DictReader(open(p, encoding="utf-8")))
    by = {}
    for r in rows: by.setdefault(r["geometry"], []).append(r)
    print("--", e)
    for g, rs in by.items():
        vals = sorted(float(x["main_total_ms"]) for x in rs)
        runs = "/".join(f"{float(x['main_total_ms']):.4f}" for x in rs)
        print(f"{e:12} {g:9} median={vals[len(vals)//2]:.4f} runs={runs} sealed={rs[0]['sealed_end']} ticks={rs[0]['main_ticks']} cells={rs[0]['cells_end']} limit={rs[0]['limit']}")
