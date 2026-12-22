import csv,sys,os
v=sys.argv[1]
def load(f):
    return {r["series_id"]:r for r in csv.DictReader(open(os.path.join(v,f),encoding="utf-8-sig"))}
on=load("round2_new_percentiles.csv"); off=load("round2_new_fn_off_percentiles.csv")
for j in ["round2_new_fn_off_perf.csv"]:
    rows=list(csv.DictReader(open(os.path.join(v,j),encoding="utf-8-sig")))
    env={r.get("op"):r.get("notes") for r in rows if r.get("kind")=="env"}
    print("fn-off result:",env.get("result"),"| fastProp:",env.get("fast_negation_prop"),"| strategy:",env.get("strategy_label"))
print("| series | FN on total | FN on p50 | FN on p95 | FN on p99 | FN on floods | FN on hits/miss | FN off total | FN off p50 | FN off p95 | FN off p99 | FN off floods | total on/off |")
print("|---|---:|---:|---:|---:|---:|---|---:|---:|---:|---:|---:|---:|")
for s in ["box16","box32","shell64","shell128","shell200"]:
    for pre in ["wall_perblock_build","wall_perblock_build_rand","wall_perblock_destroy","interior_put","interior_remove","shadow_break","shadow_repair"]:
        a=on.get(f"{pre}/{s}"); b=off.get(f"{pre}/{s}")
        if not a or not b: continue
        ot=float(a["total_ms"]); ft=float(b["total_ms"]); op=float(a["p50_ms"]); fp=float(b["p50_ms"])
        print(f"| {pre}/{s} | {ot:.2f} | {op:.4f} | {float(a['p95_ms']):.4f} | {float(a['p99_ms']):.4f} | {a.get('floodRuns','')} | {a.get('fastNegated','')}/{a.get('fastNegationMisses','')} | {ft:.2f} | {fp:.4f} | {float(b['p95_ms']):.4f} | {float(b['p99_ms']):.4f} | {b.get('floodRuns','')} | {ot/ft if ft else 0:.2f} |")