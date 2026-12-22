import csv, os
root = r"results/kernel-mincap-all/summary"
for e in ["gc5","northstar","adastra","beyondoxygen"]:
    p = os.path.join(root, f"edits_small_{e}.csv")
    rows = list(csv.DictReader(open(p, encoding="utf-8")))
    print("==", e, "rows", len(rows))
    # print selected combos run1 for a few geometries
    for g in ["box5","box10","box18","box32","hall_x","sphere9","utube","net4","dumbbell"]:
        for r in rows:
            if r["geometry"] == g and r["run"] == "1" and r["scenario"] in ("toggle_1","batch_wall","batch_same_class","dumbbell_plug"):
                print(f"{e:11} {g:8} {r['scenario']:15} {r['param']:6} main={float(r['main_total_ms']):10.3f} settle={float(r['settle_total_ms']):10.3f} tot={float(r['total_ms']):10.3f} ticks={r['main_ticks']:>3}/{r['settle_ticks']:<4} sealed={r['sealed_end']} compl={r['completed_end']} conv={r['converged']} cells={r['cells_end']} rounds={r['rounds']}")
