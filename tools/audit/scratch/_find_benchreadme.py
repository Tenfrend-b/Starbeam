import pathlib,re,json
ROOT=pathlib.Path('.').resolve(); MAP=json.loads(pathlib.Path(r'C:\Users\tenfr\Documents\deepseek-harness\第四工作区\starbeam-project\_i18n_map.json').read_text(encoding='utf-8'))
docs=sorted({e['source'] for e in MAP}|{e['target'] for e in MAP})
for rel in docs:
    p=ROOT/rel; t=p.read_text(encoding='utf-8')
    for i,l in enumerate(t.splitlines(),1):
        if 'benchmark-suite/README.md' in l or 'README.md)' in l and 'benchmark-suite' in l:
            print(f'{rel}:{i}: {l.strip()[:240]}')
