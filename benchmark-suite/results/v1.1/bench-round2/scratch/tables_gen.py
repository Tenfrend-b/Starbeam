import csv,sys
p={r["series_id"]:r for r in csv.DictReader(open(sys.argv[1],encoding="utf-8-sig"))}
shapes=["box5","box8","box10","box12","box16","box18","box32","shell64","shell128","shell200","hall_x","hall_y","hall_z","sphere9","utube","net4","dumbbell"]
def g(sid,col,nd=2):
    r=p.get(sid)
    if not r: return "—"
    v=r.get(col,"")
    if v=="": return "—"
    return f"{float(v):,.{nd}f}"
print("== SHELL ==")
for s in shapes:
    b=p.get("shell_perblock_build/"+s); d=p.get("shell_perblock_destroy/"+s)
    if not b: continue
    def row(r,cols):
        return " | ".join(g(r["series_id"],c,4 if c in("p50_ms",) else 3 if c in("p95_ms","p99_ms","max_ms") else 2) for c in cols)
    print(s, "|", row(b,["n","total_ms","p50_ms","p95_ms","max_ms"]), "|", (row(d,["total_ms","p50_ms","p95_ms","p99_ms","max_ms","floodRuns","fallbackFloods"]) if d else "—（未测）"))
print("== FAST ==")
for s in shapes:
    def val(prefix,col="total_ms",nd=2):
        r=p.get(prefix+"/"+s); return g(prefix+"/"+s,col,nd) if r else "—"
    def n(prefix):
        r=p.get(prefix+"/"+s); return r["n"] if r else "—"
    print(f'| {s} | {val("wall_perblock_build")} ({n("wall_perblock_build")}) | {val("wall_rows_build")} ({n("wall_rows_build")}) | {val("wall_randbatch_build")} ({n("wall_randbatch_build")}) | {val("wall_batch_build")} ({n("wall_batch_build")}) |')
print("== BREAK ==")
for s in shapes:
    def v(prefix):
        r=p.get(prefix+"/"+s); return f'{g(prefix+"/"+s,"total_ms")} ({r["n"]})' if r else "—"
    print(f'| {s} | {v("wall_batch_break")} | {v("wall_rows_break")} | {g("wall_perblock_destroy/"+s,"total_ms")} ({g("wall_perblock_destroy/"+s,"n",0)}) |')
print("== DOOR ==")
for s in shapes:
    o=p.get("door_open/"+s); c=p.get("door_close/"+s)
    if not o or not c: continue
    print(f'| {s} | {o["n"]} | {g("door_open/"+s,"p50_ms",3)} | {g("door_open/"+s,"p95_ms",3)} | {c["n"]} | {g("door_close/"+s,"p50_ms",3)} | {g("door_close/"+s,"p95_ms",3)} | {g("door_close/"+s,"max_ms",3)} |')
print("== DOOR ROLLUP ==")
for k in ["door_open/*","door_close/*"]:
    r=p[k]; print(k,r["n"],r["p50_ms"],r["p95_ms"],r["p99_ms"],r["max_ms"])