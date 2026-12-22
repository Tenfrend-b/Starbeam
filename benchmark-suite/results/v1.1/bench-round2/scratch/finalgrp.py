import csv,sys,re
rows=list(csv.DictReader(open(sys.argv[1],encoding="utf-8-sig")))
# wall W = n of wall_perblock_build series not in perf; derive from final check notes "placed=W/W" max
fin={}; door={}; base={}
for r in rows:
    if r.get("kind")!="check": continue
    sc=r["scenario"]; ph=r["phase"]; eg=r.get("expectedGroups","")
    if ph=="wall_perblock_build" and eg and "placed=" in r.get("notes",""):
        m=re.search(r"placed=(\d+)/(\d+)",r["notes"])
        if m and m.group(1)==m.group(2):
            fin[sc]=eg
    if ph=="door_open" and eg: door[sc]=eg
    if ph=="baseline" and eg: base[sc]=eg
for sc in sorted(fin):
    if sc.startswith(("torus_","sqring_","sphere","grape")):
        print(f"{sc:16s} base={base.get(sc,'?'):28s} wall={fin.get(sc,'?'):34s} door_open={door.get(sc,'?')}")