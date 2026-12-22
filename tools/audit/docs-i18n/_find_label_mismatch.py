import pathlib,re,json
ROOT=pathlib.Path('.').resolve()
MAP=json.loads(pathlib.Path(r'C:\Users\tenfr\Documents\deepseek-harness\第四工作区\starbeam-project\_i18n_map.json').read_text(encoding='utf-8'))
allfiles=set()
for e in MAP: allfiles.add(e['source']); allfiles.add(e['target'])
for p in ROOT.rglob('*.md'):
    rel=p.relative_to(ROOT).as_posix()
    if rel.startswith(('platforms/','.git/')) or '_docs_build' in rel or rel.startswith('benchmark-suite/results/v1.1/bench-round2/scratch/'): continue
    try:t=p.read_text(encoding='utf-8')
    except: continue
    for i,l in enumerate(t.splitlines(),1):
        for m in re.finditer(r'\[([^\]]+)\]\(([^)]+)\)',l):
            label,target=m.group(1),m.group(2)
            if any(label.endswith(s) for s in ('.en.md','.zh-CN.md')) and target.split('#')[0].endswith('.md'):
                if label.split('#')[0] != target.split('#')[0]:
                    print(f'{rel}:{i}: [{label}]({target})')
