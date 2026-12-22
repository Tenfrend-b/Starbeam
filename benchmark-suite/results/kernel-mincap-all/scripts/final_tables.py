import csv
new11=["box5","box8","box12","box18","hall_x","hall_y","hall_z","sphere9","utube","box32","dumbbell"]
bm={r["geometry"]:r for r in csv.DictReader(open(r"results/kernel-mincap-all/tables/baseline_matrix_main_ms.csv", encoding="utf-8"))}
print("BASELINE (main_total_ms; N* ticks)")
for g in new11:
    r=bm[g]; print(f"{g:8} GC5={float(r['gc5_ms']):7.3f} N={float(r['northstar_ms']):7.3f}/{r['northstar_ticks']:>4} AdA={float(r['adastra_ms']):7.3f} Be={float(r['beyondoxygen_ms']):7.3f} | caps {r['gc5_cap']}/{r['northstar_cap']}/{r['adastra_cap']}/{r['beyondoxygen_cap']}")
em={(r["geometry"],r["scenario"],r["param"]):r for r in csv.DictReader(open(r"results/kernel-mincap-all/tables/edit_matrix_main_ms.csv", encoding="utf-8"))}
et={(r["geometry"],r["scenario"],r["param"]):r for r in csv.DictReader(open(r"results/kernel-mincap-all/tables/edit_matrix_total_ms.csv", encoding="utf-8"))}
print("\nEDIT main_total_ms (and total_ms in parens) for new11")
for g in new11:
    print("==",g)
    for sc,pa in [("idle_1s",""),("toggle_1",""),("batch_wall","K=64"),("batch_wall","K=256"),("batch_same_class","K=64")]:
        r=em[(g,sc,pa)]; t=et[(g,sc,pa)]
        def v(x):
            return f"{float(x):9.2f}" if x!="" else "        -"
        print(f"  {sc:15} {pa:6} GC5={v(r['gc5_ms'])} N={v(r['northstar_ms'])} AdA={v(r['adastra_ms'])} Be={v(r['beyondoxygen_ms'])} | tot GC5={v(t['gc5_ms'])} N={v(t['northstar_ms'])} AdA={v(t['adastra_ms'])} Be={v(t['beyondoxygen_ms'])}")
