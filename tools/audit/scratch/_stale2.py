import pathlib,re
root=pathlib.Path('.').resolve()
phrases=['同级工作区','仓库外','outside the repo','outside the repository','sibling workspace','local `benchmark-suite` working copy','本地 `benchmark-suite` 工作副本','只在本地','仅本地','only in the local','not in this repository','不包含测试服日志','does not contain test-server logs']
for p in root.rglob('*.md'):
    rel=p.relative_to(root).as_posix()
    if rel.startswith(('platforms/','.git/')) or '_docs_build' in rel or rel.startswith('benchmark-suite/results/v1.1/bench-round2/'): continue
    try:t=p.read_text(encoding='utf-8')
    except: continue
    for i,l in enumerate(t.splitlines(),1):
        for ph in phrases:
            if ph.lower() in l.lower():
                print(f'{rel}:{i}: {l.strip()[:320]}'); break
