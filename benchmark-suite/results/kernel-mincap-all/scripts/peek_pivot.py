import csv
p = r"results/kernel-mincap-all/tables/edit_matrix_main_ms.csv"
rows = list(csv.DictReader(open(p, encoding="utf-8")))
print("geom       scen            param  edits |   gc5       northstar    adastra    beyond")
for r in rows:
    if r["geometry"] in ("box5","box8","box12","box18","box32","hall_x","hall_y","hall_z","sphere9","utube","net4","dumbbell","shell64"):
        print(f"{r['geometry']:9} {r['scenario']:15} {r['param']:6} {r['edits_total']:>4} | {float(r['gc5_ms'] or 0):10.3f} {float(r['northstar_ms'] or 0):12.3f} {float(r['adastra_ms'] or 0):11.3f} {float(r['beyondoxygen_ms'] or 0):11.3f}  keff={r['k_eff']}")
