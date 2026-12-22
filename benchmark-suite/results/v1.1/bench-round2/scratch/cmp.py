import csv,sys,os
v=sys.argv[1]
def load(f):
    p=os.path.join(v,f)
    return {r["series_id"]:r for r in csv.DictReader(open(p,encoding="utf-8-sig"))} if os.path.exists(p) else {}
o=load("round2_percentiles.csv"); n=load("round2_new_percentiles.csv")
def show(ids,label):
    print("\n### "+label)
    print("| series | old n | old total ms | old p50 | old p95 | old p99 | old max | new n | new total ms | new p50 | new p95 | new p99 | new max | new floods | fastNeg | misses | total x | p50 x |")
    print("|---|---:|---:|---:|---:|---:|---:|---:|---:|---:|---:|---:|---:|---:|---:|---:|---:|---:|")
    for i in ids:
        a=o.get(i); b=n.get(i)
        if not a or not b: continue
        try:
            ot=float(a["total_ms"]); nt=float(b["total_ms"]); op=float(a["p50_ms"]); np=float(b["p50_ms"])
        except: continue
        print(f"| {i} | {a['n']} | {ot:.2f} | {op:.4f} | {float(a['p95_ms']):.4f} | {float(a['p99_ms']):.4f} | {float(a['max_ms']):.4f} | {b['n']} | {nt:.2f} | {np:.4f} | {float(b['p95_ms']):.4f} | {float(b['p99_ms']):.4f} | {float(b['max_ms']):.4f} | {b.get('floodRuns','')} | {b.get('fastNegated','')} | {b.get('fastNegationMisses','')} | {ot/nt if nt else 0:.2f} | {op/np if np else 0:.2f} |")
show(["wall_perblock_build/"+s for s in ["box16","box32","shell64","shell128","shell200","sphere9","halls"] if False], "")
show(["wall_perblock_build/"+s for s in ["box10","box16","box32","shell64","shell128","shell200","hall_x","sphere9","utube","net4","dumbbell"]], "per-block wall build ordered (official)")
show(["wall_perblock_build/"+s for s in ["pipegrid","pipegrid_z16","manifold","manifold_cut3","thinwall"]], "per-block wall build ordered (synthetic)")
show(["wall_perblock_build_rand/"+s for s in ["box32","shell64","shell128","shell200","manifold"]], "per-block wall build random")
show(["wall_perblock_destroy/"+s for s in ["box32","shell64","shell128","shell200"]], "per-block wall destroy ordered")
show(["wall_perblock_destroy_rand/"+s for s in ["shell64","shell128","shell200"]], "per-block wall destroy random")
show(["shell_perblock_build/"+s for s in ["box32","shell64","shell128"]], "shell per-block build")
show(["shell_perblock_destroy/"+s for s in ["box32","shell64"]], "shell per-block destroy")
show(["wall_rows_build/"+s for s in ["box32","shell64","shell128","shell200","manifold"]], "rows build")
show(["wall_randbatch_build/"+s for s in ["box32","shell64","shell128","shell200","manifold"]], "random-batch build")
show(["wall_batch_build/"+s for s in ["box32","shell64","shell128","shell200","manifold"]], "whole-wall batch build")
show(["wall_batch_break/"+s for s in ["box32","shell64","shell128","shell200"]], "whole-wall batch break")
show(["wall_randbatch_break/"+s for s in ["shell64","shell128","shell200"]], "random-batch break")
show(["wall_rows_break/"+s for s in ["shell128","shell200"]], "rows break")
show(["door_open/"+s for s in ["box32","shell64","shell128","shell200","manifold"]], "door open")
show(["door_close/"+s for s in ["box32","shell64","shell128","shell200","manifold"]], "door close")
show(["interior_put/"+s for s in ["box32","shell64","shell128","shell200"]], "interior A-1")
show(["interior_remove/"+s for s in ["box32","shell64","shell128","shell200"]], "interior A+1")
show(["shadow_break/"+s for s in ["shell64","shell128","shell200"]], "shadow break")
show(["shadow_repair/"+s for s in ["shell64","shell128","shell200"]], "shadow repair")
show(["baseline_build/"+s for s in ["box32","shell64","shell128","shell200"]], "baseline build")
show(["incr_perblock_destroy/"+s for s in ["box32","shell64"]], "incremental per-block destroy")
show(["incr_perblock_build/"+s for s in ["box32","shell64"]], "incremental per-block build")
show(["incr_batch64_destroy/"+s for s in ["shell64"]], "incremental batch destroy")
show(["stress_shell200_door_close","stress_shell200_door_open","stress_shell200_wall_build","stress_shell200_wall_restore","stress_shell128_door_close","stress_shell64_door_close","stress_box32_door_close","stress_pipegrid_cut","stress_manifold_cut3_cut","longrun_ops/box32","longrun_ops/shell64"], "stress / longrun")
# rollups
show(["wall_perblock_build/*","wall_perblock_build_rand/*","wall_perblock_destroy/*","wall_rows_build/*","wall_randbatch_build/*","wall_batch_build/*","wall_batch_break/*","door_open/*","door_close/*","shell_perblock_build/*","shell_perblock_destroy/*"], "rollups (all shapes pooled)")