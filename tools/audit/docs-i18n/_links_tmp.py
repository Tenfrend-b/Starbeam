import re, pathlib
root=pathlib.Path('.').resolve()
files=['README.md','README.en.md','GUIDE.md']
for f in files:
    p=root/f; text=p.read_text(encoding='utf-8')
    links=[]
    for m in re.finditer(r'\[([^\]]+)\]\(([^)]+)\)', text):
        t=m.group(2).split('#')[0].strip()
        if not t or '://' in t or t.startswith('mailto:'): continue
        target=(p.parent/t).resolve()
        links.append((m.group(1), m.group(2), target.exists(), target.relative_to(root)))
    print('===',f, 'md links',len(links),'unique',len(set(x[2:] for x in links)))
    for label,t,ok,rel in links:
        if str(rel).lower().endswith(('.md','.MD')) or not ok:
            print(('OK ' if ok else 'MISS'), rel, '|', label[:50], '|', t)
