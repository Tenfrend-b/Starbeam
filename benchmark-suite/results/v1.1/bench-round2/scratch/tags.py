import csv,sys,os,collections
v=sys.argv[1]
for name,fn in [("new","round2_new_steps.csv"),("old","round2_steps.csv")]:
    p=os.path.join(v,fn)
    agg=collections.defaultdict(lambda:[0,0,0,0,0.0])
    with open(p,encoding="utf-8-sig") as f:
        for r in csv.DictReader(f):
            if r.get("phase")!="wall_perblock_build": continue
            k=(r.get("order"), r.get("tag") or "(none)")
            a=agg[k]; a[0]+=1
            try: a[1]+=int(r.get("fastNegated") or 0)
            except: pass
            try: a[2]+=int(r.get("fastNegationMisses") or 0)
            except: pass
            try: a[3]+=int(r.get("floodRuns") or 0)
            except: pass
            try: a[4]+=float(r.get("ms") or 0)
            except: pass
    print("==",name)
    for k in sorted(agg):
        a=agg[k]
        print(f"  {k[0]}/{k[1]}: n={a[0]} fastNeg={a[1]} miss={a[2]} floods={a[3]} total={a[4]:.2f}ms")
    # closing ordered shell200
    with open(p,encoding="utf-8-sig") as f:
        for r in csv.DictReader(f):
            if r.get("phase")=="wall_perblock_build" and r.get("scenario")=="shell200" and r.get("order")=="ordered" and r.get("tag")=="closing":
                print("  shell200 ordered closing:", r.get("ms"), "fastNeg",r.get("fastNegated"),"miss",r.get("fastNegationMisses"),"floods",r.get("floodRuns"))
                break