import csv
new11=["box5","box8","box12","box18","hall_x","hall_y","hall_z","sphere9","utube","box32","dumbbell"]
em={(r["geometry"],r["scenario"],r["param"]):r for r in csv.DictReader(open(r"results/kernel-mincap-all/tables/edit_matrix_main_ms.csv", encoding="utf-8"))}
lines=["| shape | scenario (param) | GC5 | Northstar | AdAstra | beyond |","|---|---|---:|---:|---:|---:|"]
for g in new11:
    for sc,pa in [("idle_1s",""),("toggle_1",""),("batch_wall","K=64"),("batch_wall","K=256"),("batch_same_class","K=64")]:
        r=em[(g,sc,pa)]
        lab=(sc+" "+pa).strip()
        def v(x): return f"{float(x):,.2f}" if x!="" else "-"
        lines.append(f"| {g} | {lab} | {v(r['gc5_ms'])} | {v(r['northstar_ms'])} | {v(r['adastra_ms'])} | {v(r['beyondoxygen_ms'])} |")
open(r"results/kernel-mincap-all/scripts/final_md.md","w",encoding="utf-8",newline="\n").write("\n".join(lines)+"\n")
print("ok")
