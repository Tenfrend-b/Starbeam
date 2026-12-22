import csv, glob, os
root = r"results/kernel-mincap-all"
bad = []
for p in sorted(glob.glob(os.path.join(root,"summary","*.csv"))):
    tag = os.path.basename(p)[:-4]
    for r in csv.DictReader(open(p, encoding="utf-8")):
        if r["scenario"] == "baseline": continue
        # expected end state: completed=1, converged=1, sealed=1 except adastra sealed=0
        exp_sealed = "0" if r["engine"]=="adastra" else "1"
        if r["completed_end"] != "1" or r["converged"] != "1" or r["sealed_end"] != exp_sealed:
            bad.append((tag, r["engine"], r["geometry"], r["scenario"], r["param"], r["run"], r["sealed_end"], r["completed_end"], r["converged"], r["note"][:120]))
print("unexpected end flags:", len(bad))
for b in bad[:40]: print(b)
print()
print("== dumbbell_plug raw ticks (run 1) ==")
for p in sorted(glob.glob(os.path.join(root,"raw","edits_small_*.csv"))):
    for r in csv.DictReader(open(p, encoding="utf-8")):
        if r["geometry"]=="dumbbell" and r["scenario"]=="dumbbell_plug" and r["run"]=="1" and int(r["tick"]) in (0,1,2,3,38,39) and r["phase"]=="main":
            print(f"{r['engine']:11} t={r['tick']:>2} compute={float(r['compute_ms']):8.3f} sealed={r['sealed']} completed={r['completed']} cells={r['cells']} rounds={r['rounds']} note={r['note'][:70]}")
