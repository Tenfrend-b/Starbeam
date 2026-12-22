import pathlib,re,posixpath
ROOT=pathlib.Path('.').resolve()
missing={}
for p in ROOT.rglob('*.md'):
    rel=p.relative_to(ROOT).as_posix()
    if rel.startswith(('platforms/','.git/','target/')): continue
    try: t=p.read_text(encoding='utf-8')
    except Exception: continue
    fenced=False
    for i,line in enumerate(t.splitlines(),1):
        if re.match(r'^\s*(```|~~~)',line): fenced=not fenced; continue
        if fenced: continue
        for m in re.finditer(r'!?\[[^\]]*\]\(([^)]+)\)',line):
            d=m.group(1).strip()
            if d.startswith('<') and '>' in d: d=d[1:d.index('>')]
            if '://' in d or d.startswith('#'): continue
            path=d.split('#')[0]
            tg=posixpath.normpath(posixpath.join(posixpath.dirname(rel),path))
            if not (ROOT/tg).exists():
                alt=tg+'.gz'
                missing.setdefault(tg,{'gz':(ROOT/alt).exists(),'refs':[]})['refs'].append(f'{rel}:{i}')
for tg,v in sorted(missing.items()):
    print(f'gz={v["gz"]} refs={len(v["refs"])} {tg}  | {v["refs"][:4]}')
