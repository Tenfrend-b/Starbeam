import sys
lines=open(sys.argv[1],encoding="utf-8").read().splitlines()
for i,l in enumerate(lines):
    if l.startswith("| shape |") or l.startswith("| sphere") or l.startswith("| torus_200") or l.startswith("| sqring_200") or l.startswith("| grape") or l.startswith("| 指标") or l.startswith("| A0") or l.startswith("| 基线群") or "baseline rebuild" in l or l.startswith("| 逐格") or l.startswith("| 切断") or l.startswith("| 颈部"):
        print(l[:300])