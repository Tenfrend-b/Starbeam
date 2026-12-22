import csv
em={(r["geometry"],r["scenario"],r["param"]):r for r in csv.DictReader(open(r"results/kernel-mincap-all/tables/edit_matrix_main_ms.csv", encoding="utf-8"))}
et={(r["geometry"],r["scenario"],r["param"]):r for r in csv.DictReader(open(r"results/kernel-mincap-all/tables/edit_matrix_total_ms.csv", encoding="utf-8"))}
for g in ["shell64","shell128","shell200"]:
    print("==",g)
    for sc,pa in [("toggle_1",""),("batch_wall","K=64"),("batch_wall","K=256"),("batch_same_class","K=64"),("idle_1s","")]:
        if (g,sc,pa) not in em: continue
        r=em[(g,sc,pa)]; t=et[(g,sc,pa)]
        out=[]
        for e in ["gc5","northstar","adastra","beyondoxygen"]:
            a=r[e+"_ms"]; b=t[e+"_ms"]
            out.append(f"{e[:3]}={float(a):.2f}/{float(b):.2f}" if a!="" else f"{e[:3]}=-")
        print(f"  {sc:15} {pa:6} " + "  ".join(out))
print()
# first-pass cold baseline vs warm? print baseline table used for final
bm={r["geometry"]:r for r in csv.DictReader(open(r"results/kernel-mincap-all/tables/baseline_matrix_main_ms.csv", encoding="utf-8"))}
for g in ["box10","net4","box16","shell64","shell128","shell200"]:
    r=bm[g]; print(f"{g:8} GC5={float(r['gc5_ms']):9.2f} N={float(r['northstar_ms']):8.2f}/{r['northstar_ticks']} AdA={float(r['adastra_ms']):9.2f} Be={float(r['beyondoxygen_ms']):9.2f}")
