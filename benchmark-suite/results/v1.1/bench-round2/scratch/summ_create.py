import csv,sys,math,os
b=sys.argv[1]
# read raw with explicit header
cols=["phase","run_tag","engine","order","n","reps","steps_completed","steps_total","total_ms","mean_ms","min_ms","p50_ms","p70_ms","p80_ms","p95_ms","p99_ms","max_ms","first_step_ms","last_step_ms","batch_nanos_sum_ms","wall_vs_batch_pct","removedA","addedA","splits","merges","splitAttempts","floodRuns","floodVisitedCells","floodVisitedPages","pagesRebuilt","fallbackFloods","fastNegated","fastNegationMisses","ownerPagesReblocked","ownerCellsReblocked","ownerBlockRelabels","ownerReblockNanos","ownerAdjacencyNanos","ownerFloodNanos","ownerWarmNanos","counter_scope","aBefore","aAfter","groupsBefore","groupsAfter","isOpen","sealed","verdictCached","verifyOk","verifyMs","oracleMatch","oracleMs","expectedA","expectedGroups","sizeMatch","status","notes"]
lines=[l for l in open(os.path.join(b,"scratch","keep_create_raw.csv"),encoding="utf-8-sig").read().splitlines() if l.strip()]
for l in lines[1:]:
    r=dict(zip(cols,l.split(",",len(cols)-1))) if False else None
# use csv after replacing first line
raw=open(os.path.join(b,"scratch","keep_create_raw.csv"),encoding="utf-8-sig").read().splitlines()
raw[0]=",".join(cols)
for r in csv.DictReader(raw):
    print("==",r["phase"],"n=",r["n"],"total_ms=",r["total_ms"],"p50=",r["p50_ms"],"p95=",r["p95_ms"],"p99=",r["p99_ms"],"min=",r["min_ms"],"max=",r["max_ms"],"first=",r["first_step_ms"],"last=",r["last_step_ms"],"batch_nanos=",r["batch_nanos_sum_ms"],"aBefore=",r["aBefore"],"aAfter=",r["aAfter"],"groups=",r["groupsAfter"],"isOpen=",r["isOpen"],"sealed=",r["sealed"],"verify=",r["verifyOk"],"vms=",r["verifyMs"],"oracle=",r["oracleMatch"],"oms=",r["oracleMs"],"sizeMatch=",r["sizeMatch"])
    for k in ["removedA","addedA","splits","merges","splitAttempts","floodRuns","floodVisitedCells","floodVisitedPages","pagesRebuilt","fallbackFloods","fastNegated","fastNegationMisses","ownerPagesReblocked","ownerCellsReblocked","ownerBlockRelabels","ownerReblockNanos","ownerAdjacencyNanos","ownerFloodNanos","ownerWarmNanos"]:
        if r.get(k,"") not in ("",None): print("   ",k,"=",r[k])
# perblock create exact stats from steps
import statistics
rows=list(csv.reader(open(os.path.join(b,"scratch","keep_create_steps_build.csv"),encoding="utf-8-sig")))
# first row blank header; data rows; columns from STEP_COLS
sc=["step","order","barrier_index","wall_ns","wall_ms","batch_nanos_ms","aBefore","aAfter","removedA","addedA","splits","merges","splitAttempts","groupsAfter","floodRuns","floodVisitedCells","floodVisitedPages","pagesRebuilt","fallbackFloods","fastNegated","fastNegationMisses","ownerPagesReblocked","ownerCellsReblocked","ownerBlockRelabels","ownerReblockNanos","ownerAdjacencyNanos","ownerFloodNanos","ownerWarmNanos","note"]
data=[r for r in rows if r and r[0].isdigit()]
print("perblock create step rows:",len(data))
ns=sorted(int(r[3]) for r in data); total=sum(ns)
def pct(q): return ns[max(0,math.ceil(q*len(ns))-1)]
print("exact: n",len(ns),"total_ms %.4f"%(total/1e6),"mean_ms %.4f"%(total/len(ns)/1e6),"min %.4f"%(ns[0]/1e6),"p50 %.4f"%(pct(.5)/1e6),"p70 %.4f"%(pct(.7)/1e6),"p80 %.4f"%(pct(.8)/1e6),"p95 %.4f"%(pct(.95)/1e6),"p99 %.4f"%(pct(.99)/1e6),"max %.4f"%(ns[-1]/1e6),"first %.4f"%(int(data[0][3])/1e6),"last %.4f"%(int(data[-1][3])/1e6))
sums={c:sum(int(r[i]) for r in data) for i,c in enumerate(sc) if c in ("removedA","addedA","splits","merges","splitAttempts","floodRuns","floodVisitedCells","floodVisitedPages","pagesRebuilt","fallbackFloods","fastNegated","fastNegationMisses","ownerPagesReblocked","ownerCellsReblocked","ownerBlockRelabels","ownerReblockNanos","ownerAdjacencyNanos","ownerFloodNanos","ownerWarmNanos")}
print("sums",{k:v for k,v in sums.items() if v})
print("batch_nanos_sum_ms %.3f"%(sum(float(r[5]) for r in data)/1000.0))