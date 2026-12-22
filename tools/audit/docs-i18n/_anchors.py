import re, pathlib
root=pathlib.Path('.').resolve()
seen=[]
for f in ['README.md','README.en.md','GUIDE.md']:
    p=root/f
    for i,line in enumerate(p.read_text(encoding='utf-8').splitlines(),1):
        for m in re.finditer(r'\[([^\]]+)\]\(([^)]+)\)',line):
            t=m.group(2)
            if '#' in t and '://' not in t:
                seen.append((f,i,t))
print(len(seen))
for x in seen: print(x)
