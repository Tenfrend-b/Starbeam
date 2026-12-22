import pathlib,re
root=pathlib.Path('.')
for p in root.rglob('*.md'):
    rel=p.relative_to(root).as_posix()
    if rel.startswith(('platforms/','.git/')) or '_docs_build' in rel or rel.startswith('benchmark-suite/results/v1.1/bench-round2/scratch/'): continue
    try:t=p.read_text(encoding='utf-8')
    except: continue
    for i,l in enumerate(t.splitlines(),1):
        if re.search(r'Chinese version|English version|中文版|英文版|简体中文版|English version',l,re.I) and '](' in l:
            print(f'{rel}:{i}: {l.strip()[:500]}')
