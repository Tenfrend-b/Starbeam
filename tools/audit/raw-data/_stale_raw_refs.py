import pathlib,re
root=pathlib.Path('.').resolve()
keys=['本地 `benchmark-suite` 工作副本','本地 benchmark-suite 工作副本','只在本地','仅在本地','工作副本中的 raw','raw 证据','raw CSV 位于','not in the repository','not in this repository','outside the repository','outside the repo','local `benchmark-suite` working copy','in the local `benchmark-suite`','only in the local']
for p in root.rglob('*.md'):
    rel=p.relative_to(root).as_posix()
    if rel.startswith(('platforms/','.git/')) or '_docs_build' in rel or rel.startswith('benchmark-suite/results/v1.1/bench-round2/'): continue
    try:t=p.read_text(encoding='utf-8')
    except: continue
    for i,l in enumerate(t.splitlines(),1):
        if any(k.lower() in l.lower() for k in keys):
            print(f'{rel}:{i}: {l.strip()[:350]}')
