import sys,csv,os
b=sys.argv[1]; v=sys.argv[2]
sys.stdout.reconfigure(encoding="utf-8")
for f in ["ROUND2_NEW_TABLES.md"]:
    lines=open(os.path.join(b,f),encoding="utf-8").read().splitlines()
    for l in lines:
        if l.startswith("| shell200 |") or l.startswith("| shell64 |") or l.startswith("| shell128 |") or "优化引擎快照" in l or l.startswith("> 运行") or l.startswith("> 正确性"):
            print(l[:260])
p={r["series_id"]:r for r in csv.DictReader(open(os.path.join(v,"round2_new_percentiles.csv"),encoding="utf-8-sig"))}
for k in ["wall_perblock_destroy/shell200","wall_perblock_build/shell200","shell_perblock_build/shell64","shell_perblock_build/shell128","door_close/shell200","door_open/shell200"]:
    r=p[k]; print(k,"n",r["n"],"total",r["total_ms"],"p50",r["p50_ms"],"fast",r.get("fastNegated"),"/",r.get("fastNegationMisses"),"floods",r["floodRuns"])
s={r["series_id"]:r for r in csv.DictReader(open(os.path.join(b,"round2_shapes_new_percentiles.csv"),encoding="utf-8-sig"))}
for k in ["wall_perblock_build/sphere200","wall_perblock_build/torus_200_r32","wall_perblock_build/sqring_200_r32","necksplit_perblock_cut/grape_medium","grape_ball_destroy/grape_medium","shell_perblock_build/sphere32"]:
    r=s.get(k)
    if r: print(k,"total",r["total_ms"],"p50",r["p50_ms"])