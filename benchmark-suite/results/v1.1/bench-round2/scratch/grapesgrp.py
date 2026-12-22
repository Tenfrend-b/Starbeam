import csv,sys
rows=list(csv.DictReader(open(sys.argv[1],encoding="utf-8-sig")))
for sc in ["grape_medium","grape_large"]:
    seen={}
    for r in rows:
        if r.get("kind")=="check" and r.get("scenario")==sc:
            k=(r["phase"],r.get("expectedGroups",""),r.get("notes","")[:40])
            if (r["phase"],r.get("expectedGroups","")) not in seen: seen[(r["phase"],r.get("expectedGroups",""))]=r.get("notes","")[:50]
    print("==",sc)
    for k,v in seen.items(): print("  ",k,"|",v)