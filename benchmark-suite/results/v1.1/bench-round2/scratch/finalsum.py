import csv,sys,os
v=sys.argv[1]
new={r["series_id"]:r for r in csv.DictReader(open(os.path.join(v,"round2_new_percentiles.csv"),encoding="utf-8-sig"))}
mid={r["series_id"]:r for r in csv.DictReader(open(os.path.join(v,"bench-round2","round2_new_6b9f58f5_percentiles.csv"),encoding="utf-8-sig"))}
old={r["series_id"]:r for r in csv.DictReader(open(os.path.join(v,"round2_percentiles.csv"),encoding="utf-8-sig"))}
for pre in ["incr_perblock_build","incr_perblock_destroy","incr_batch64_build","incr_batch64_destroy"]:
    for s in ["box32","shell64"]:
        k=f"{pre}/{s}"; n=new.get(k); m=mid.get(k); o=old.get(k)
        if n: print(f"{k}: old total={o['total_ms']} p50={o['p50_ms']} | 6B total={m['total_ms']} | FINAL total={n['total_ms']} p50={n['p50_ms']} p95={n['p95_ms']} p99={n['p99_ms']} max={n['max_ms']} floods={n['floodRuns']} fast={n['fastNegated']}/{n['fastNegationMisses']}")
for k in sorted(new):
    if k.startswith("stress_") and not k.endswith("/*"):
        n=new[k]; m=mid.get(k,{}); o=old.get(k,{})
        print(f"{k}: old total={o.get('total_ms','?')} p50={o.get('p50_ms','?')} | 6B={m.get('total_ms','?')} | FINAL total={n['total_ms']} p50={n['p50_ms']} p95={n['p95_ms']} max={n['max_ms']} floods={n['floodRuns']}")
for k in ["baseline_build/archive_stress","archive_mixed/archive_stress","archive_multipage_cut/archive_stress","archive_complex_cut/archive_stress","shell_perblock_build/archive_roomA","shell_perblock_destroy/archive_roomA"]:
    n=new.get(k); m=mid.get(k,{}); o=old.get(k,{})
    if n: print(f"{k}: old={o.get('total_ms','?')} 6B={m.get('total_ms','?')} FINAL={n['total_ms']} p50={n['p50_ms']}")
rows=list(csv.DictReader(open(os.path.join(v,"round2_new_perf.csv"),encoding="utf-8-sig")))
env={r.get("op"):r.get("notes") for r in rows if r.get("kind")=="env"}
checks=[r for r in rows if r.get("kind")=="check"]
ver=[c for c in checks if c.get("verifyOk") not in ("","skipped")]; eo=[c for c in checks if c.get("oracleMatch") not in ("","skipped")]; o2=[c for c in checks if c.get("oracle2A","")!=""]; bad=[c for c in checks if c.get("verifyOk")=="false" or c.get("oracleMatch")=="false" or c.get("sizeMatch")=="false"]
print("FINAL env:",env.get("engine_label"),"| tag:",env.get("run_tag"),"| timestamp:",env.get("timestamp"),"| result:",env.get("result"))
print("checks",len(checks),"verify",len(ver),sum(1 for c in ver if c["verifyOk"]=="true"),"engOracle",len(eo),sum(1 for c in eo if c["oracleMatch"]=="true"),"oracle2",len(o2),sum(1 for c in o2 if c["sizeMatch"]=="true"),"bad",len(bad))
