import csv
rows = list(csv.DictReader(open(r"results/kernel-mincap-all/tables/edit_matrix_total_ms.csv", encoding="utf-8")))
print("== total_ms (main+settle) shell128 ==")
for r in rows:
    if r["geometry"]=="shell128":
        print(f"{r['scenario']:15} {r['param']:6} | gc5={float(r['gc5_ms'] or 0):10.1f} north={float(r['northstar_ms'] or 0):8.1f} adastra={float(r['adastra_ms'] or 0):9.1f} beyond={float(r['beyondoxygen_ms'] or 0):10.1f}")
print()
print("== main_ms shell128 ==")
rows = list(csv.DictReader(open(r"results/kernel-mincap-all/tables/edit_matrix_main_ms.csv", encoding="utf-8")))
for r in rows:
    if r["geometry"]=="shell128":
        print(f"{r['scenario']:15} {r['param']:6} | gc5={float(r['gc5_ms'] or 0):10.1f} north={float(r['northstar_ms'] or 0):8.1f} adastra={float(r['adastra_ms'] or 0):9.1f} beyond={float(r['beyondoxygen_ms'] or 0):10.1f}")
