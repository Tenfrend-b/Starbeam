import csv,sys,os
v=sys.argv[1]; b=sys.argv[2]
def load(p): return {r["series_id"]:r for r in csv.DictReader(open(p,encoding="utf-8-sig"))}
old=load(os.path.join(v,"round2_percentiles.csv")); mid=load(os.path.join(b,"round2_new_6b9f58f5_percentiles.csv")); new=load(os.path.join(v,"round2_new_percentiles.csv"))
names=["baseline_build","wall_perblock_build","wall_perblock_build_rand","wall_perblock_destroy","wall_perblock_destroy_rand","shell_perblock_build","shell_perblock_destroy","wall_rows_build","wall_randbatch_build","wall_batch_build","wall_batch_break","wall_randbatch_break","wall_rows_break","door_open","door_close","interior_put","interior_remove","shadow_break","shadow_repair"]
print("| series | old total | 6B total | FINAL total | old p50 | 6B p50 | FINAL p50 | FINAL p95 | FINAL p99 | FINAL max | FINAL/old total | 6B/final |")
print("|---|---:|---:|---:|---:|---:|---:|---:|---:|---:|---:|---:|")
for pre in names:
    for s in ["box16","box32","shell64","shell128","shell200","pipegrid","manifold","thinwall"]:
        k=f"{pre}/{s}"
        if k not in new: continue
        o=old.get(k,{}); m=mid.get(k,{}); n=new[k]
        try:
            ot=float(o.get("total_ms","nan")); mt=float(m.get("total_ms","nan")); nt=float(n["total_ms"])
        except: continue
        print(f"| {k} | {ot:.2f} | {mt:.2f} | {nt:.2f} | {o.get('p50_ms','—')} | {m.get('p50_ms','—')} | {n['p50_ms']} | {n['p95_ms']} | {n['p99_ms']} | {n['max_ms']} | {ot/nt if nt else 0:.2f}× | {mt/nt if nt else 0:.2f}× |")