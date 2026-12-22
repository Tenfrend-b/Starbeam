import csv,sys,os,math
b=sys.argv[1]
cols=["phase","run_tag","engine","order","n","reps","steps_completed","steps_total","total_ms","mean_ms","min_ms","p50_ms","p70_ms","p80_ms","p95_ms","p99_ms","max_ms","first_step_ms","last_step_ms","batch_nanos_sum_ms","wall_vs_batch_pct","removedA","addedA","splits","merges","splitAttempts","floodRuns","floodVisitedCells","floodVisitedPages","pagesRebuilt","fallbackFloods","fastNegated","fastNegationMisses","ownerPagesReblocked","ownerCellsReblocked","ownerBlockRelabels","ownerReblockNanos","ownerAdjacencyNanos","ownerFloodNanos","ownerWarmNanos","counter_scope","aBefore","aAfter","groupsBefore","groupsAfter","isOpen","sealed","verdictCached","verifyOk","verifyMs","oracleMatch","oracleMs","expectedA","expectedGroups","sizeMatch","status","notes"]
for fn in ["keep_destroy_raw.csv","keep_create_raw.csv"]:
    raw=open(os.path.join(b,"scratch",fn),encoding="utf-8-sig").read().splitlines()
    raw[0]=",".join(cols)
    print("=====",fn,"lines",len(raw))
    for r in csv.DictReader(raw):
        print("==",r["phase"],"n=",r["n"],"total=",r["total_ms"],"mean=",r["mean_ms"],"min=",r["min_ms"],"p50=",r["p50_ms"],"p70=",r["p70_ms"],"p80=",r["p80_ms"],"p95=",r["p95_ms"],"p99=",r["p99_ms"],"max=",r["max_ms"],"batchNanosSum=",r["batch_nanos_sum_ms"],"wallVsBatch=",r["wall_vs_batch_pct"],"status=",r["status"])
        for k in ["removedA","addedA","splits","merges","splitAttempts","floodRuns","floodVisitedCells","floodVisitedPages","pagesRebuilt","fallbackFloods","fastNegated","fastNegationMisses","ownerPagesReblocked","ownerCellsReblocked","ownerBlockRelabels","ownerReblockNanos","ownerAdjacencyNanos","ownerFloodNanos","ownerWarmNanos","aBefore","aAfter","groupsBefore","groupsAfter","isOpen","sealed","verdictCached","verifyOk","verifyMs","oracleMatch","oracleMs","sizeMatch","counter_scope"]:
            if r.get(k,"") not in ("",None): print("    ",k,"=",r[k])
        print("    notes:",r.get("notes","")[:400])
# step stats
sc=["step","order","barrier_index","wall_ns","wall_ms","batch_nanos_ms","aBefore","aAfter","removedA","addedA","splits","merges","splitAttempts","groupsAfter","floodRuns","floodVisitedCells","floodVisitedPages","pagesRebuilt","fallbackFloods","fastNegated","fastNegationMisses","ownerPagesReblocked","ownerCellsReblocked","ownerBlockRelabels","ownerReblockNanos","ownerAdjacencyNanos","ownerFloodNanos","ownerWarmNanos","note"]
for fn in ["keep_create_steps_build.csv","keep_destroy_steps.csv"]:
    rows=list(csv.reader(open(os.path.join(b,"scratch",fn),encoding="utf-8-sig")))
    data=[r for r in rows if r and r[0].isdigit()]
    ns=sorted(int(r[3]) for r in data); total=sum(ns)
    def pct(q): return ns[max(0,math.ceil(q*len(ns))-1)]
    print("=== steps",fn,"rows",len(data),"total_ms %.4f"%(total/1e6),"mean_us %.3f"%(total/len(ns)/1e3),"min_ms %.4f"%(ns[0]/1e6),"p50 %.4f"%(pct(.5)/1e6),"p70 %.4f"%(pct(.7)/1e6),"p80 %.4f"%(pct(.8)/1e6),"p95 %.4f"%(pct(.95)/1e6),"p99 %.4f"%(pct(.99)/1e6),"max %.4f"%(ns[-1]/1e6),"first %.4f"%(int(data[0][3])/1e6),"last %.4f"%(int(data[-1][3])/1e6),"batchNanosSum %.3f"%(sum(float(r[5]) for r in data)/1000))
    sums={c:sum(int(r[i] or 0) for r in data) for i,c in enumerate(sc) if c in ("removedA","addedA","splits","merges","splitAttempts","floodRuns","floodVisitedCells","floodVisitedPages","pagesRebuilt","fallbackFloods","fastNegated","fastNegationMisses","ownerPagesReblocked","ownerCellsReblocked","ownerBlockRelabels","ownerReblockNanos","ownerAdjacencyNanos","ownerFloodNanos","ownerWarmNanos")}
    print("    sums:",{k:v for k,v in sums.items() if v})
    # A at checkpoints
    n=len(data)
    for frac in (0.25,0.5,0.75):
        idx=int(n*frac)-1
        print("    at %d%%: aAfter=%s groups=%s"%(int(frac*100),data[idx][7],data[idx][13]))