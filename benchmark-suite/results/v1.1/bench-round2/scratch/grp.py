import csv,sys,collections
rows=list(csv.DictReader(open(sys.argv[1],encoding="utf-8-sig")))
seen={}
for r in rows:
    if r.get("kind")=="check" and r.get("phase") in ("baseline","wall_perblock_build","door_open","door_close","wall_perblock_destroy") and r.get("expectedGroups"):
        k=(r["scenario"],r["phase"],r["expectedGroups"])
        if k not in seen:
            seen[k]=1
for sc in ["torus_16_r2","torus_32_r2","torus_32_r4","torus_64_r8","torus_128_r16","torus_200_r8","torus_200_r16","torus_200_r32","sqring_200_r32","sqring_64_r8","sphere16","sphere64","sphere128","sphere200"]:
    vals=[(ph,eg) for (s,ph,eg) in seen if s==sc]
    print(sc, vals[:6])