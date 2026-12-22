import io,sys
p=sys.argv[1]; body=open(sys.argv[2],encoding="utf-8").read()
s=open(p,encoding="utf-8").read()
start=s.index("        // ---- baseline ----\n        SealEngine keep = null;")
endmark='        System.out.println("  [grape] " + g.name + " per-block carve/fill done; A=" + eng.aCount());\n    }'
end=s.index(endmark)
s2=s[:start]+body+s[end+len(endmark):]
open(p,"w",encoding="utf-8",newline="\n").write(s2)
print("spliced", len(s), "->", len(s2))