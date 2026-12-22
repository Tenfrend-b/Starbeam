import sys
lines=open(sys.argv[1],encoding="utf-8").read().splitlines()
start=[i for i,l in enumerate(lines) if l.startswith("## 6.")][0]
sys.stdout.reconfigure(encoding="utf-8")
print("\n".join(lines[start:start+48]))