import csv,sys,os
v=sys.argv[1]
for f in ["round2_perf.csv","round2_new_perf.csv"]:
    rows=list(csv.DictReader(open(os.path.join(v,f),encoding="utf-8-sig")))
    checks=[r for r in rows if r.get("kind")=="check"]
    ver=[c for c in checks if c.get("verifyOk") not in ("","skipped")]
    eo=[c for c in checks if c.get("oracleMatch") not in ("","skipped")]
    o2=[c for c in checks if c.get("oracle2A","")!=""]
    bad=[c for c in checks if c.get("verifyOk")=="false" or c.get("oracleMatch")=="false" or c.get("sizeMatch")=="false"]
    env={r.get("op"):r.get("notes") for r in rows if r.get("kind")=="env"}
    print(f, "rows",len(rows),"checks",len(checks),"verify",len(ver),sum(1 for c in ver if c["verifyOk"]=="true"),"engOracle",len(eo),sum(1 for c in eo if c["oracleMatch"]=="true"),"oracle2",len(o2),sum(1 for c in o2 if c["sizeMatch"]=="true"),"bad",len(bad))
    print("  result:",env.get("result"))
    print("  engine:",env.get("engine_label"),"| strategy:",env.get("strategy_label"),"| fast:",env.get("fast_negation_prop"))