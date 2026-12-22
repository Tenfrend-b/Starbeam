import csv
rows = list(csv.DictReader(open(r"results/kernel-mincap-all/tables/edit_matrix_total_ms.csv", encoding="utf-8")))
print("== total_ms small/medium ==")
for r in rows:
    if r["geometry"] in ("box5","box8","box12","box18","box32","hall_x","hall_y","hall_z","sphere9","utube","net4","dumbbell","box10","box16"):
        print(f"{r['geometry']:9} {r['scenario']:15} {r['param']:6} | gc5={float(r['gc5_ms'] or 0):9.2f} north={float(r['northstar_ms'] or 0):9.2f} adastra={float(r['adastra_ms'] or 0):9.2f} beyond={float(r['beyondoxygen_ms'] or 0):10.2f}")
print()
print("== total_ms shell64 ==")
for r in rows:
    if r["geometry"]=="shell64":
        print(f"{r['geometry']:9} {r['scenario']:15} {r['param']:6} | gc5={float(r['gc5_ms'] or 0):9.2f} north={float(r['northstar_ms'] or 0):9.2f} adastra={float(r['adastra_ms'] or 0):9.2f} beyond={float(r['beyondoxygen_ms'] or 0):10.2f}")
