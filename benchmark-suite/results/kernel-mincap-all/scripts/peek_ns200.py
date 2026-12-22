import csv, collections
p = r"results/kernel-mincap-all/raw/edits_shell200_northstar.csv"
g = collections.defaultdict(list)
for r in csv.DictReader(open(p, encoding="utf-8")):
    if r["run"] != "1": continue
    g[(r["scenario"], r["param"], r["phase"])].append(r)
for k, rs in g.items():
    ms = [float(x["compute_ms"]) for x in rs]
    act = [m for m in ms if m > 0]
    print(f"{k[0]:15} {k[1]:6} {k[2]:6} ticks={len(rs):>6} active={len(act):>6} sum={sum(ms):10.2f} max={max(ms):8.3f} avg_active={sum(act)/max(1,len(act)):.4f} works={collections.Counter(x['work'] for x in rs if x['work'])}")
