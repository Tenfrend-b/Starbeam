import csv
rows = list(csv.DictReader(open(r"results/kernel-mincap-all/tables/edit_tick_stats.csv", encoding="utf-8")))
for r in rows:
    if r["geometry"]=="shell64" and r["scenario"] in ("toggle_1","batch_wall","batch_same_class","idle_1s") and r["run"]=="1":
        print(f"{r['engine']:11} {r['scenario']:15} {r['param']:6} {r['phase']:6} ticks={r['ticks']:>3} act={r['active_ticks']:>3} sum={float(r['sum_ms']):9.3f} first={float(r['first_active_tick_ms']):8.3f} last={float(r['last_active_tick_ms']):8.3f} max={float(r['max_tick_ms']):8.3f} works={r['works'][:60]} state={r['state']}")
