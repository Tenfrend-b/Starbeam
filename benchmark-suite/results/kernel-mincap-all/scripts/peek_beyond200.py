import csv
rows=list(csv.DictReader(open(r"results/kernel-mincap-all/raw/edits_shell200_beyondoxygen.csv", encoding="utf-8")))
for r in rows:
    if r["run"]=="1" and float(r["compute_ms"])>0:
        print(f"phase={r['phase']} tick={r['tick']} g={r['global_tick']} edits={r['edits']} compute={float(r['compute_ms']):9.2f} sealed={r['sealed']} completed={r['completed']} cells={r['cells']} note={r['note'][:70]}")
