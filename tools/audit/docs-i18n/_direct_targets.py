import pathlib,re,posixpath,json
ROOT=pathlib.Path('.').resolve()
MAP=json.loads(pathlib.Path(r'C:\Users\tenfr\Documents\deepseek-harness\第四工作区\starbeam-project\_i18n_map.json').read_text(encoding='utf-8'))
allmap=set()
for e in MAP: allmap.add(e['source']); allmap.add(e['target'])
for seed in ['README.md','README.en.md','GUIDE.md','GUIDE.en.md']:
    p=ROOT/seed; t=p.read_text(encoding='utf-8'); fenced=None; targets=set()
    for i,l in enumerate(t.splitlines(),1):
        s=l.lstrip()
        if fenced is None and s.startswith(('```','~~~')): fenced=s[:3]; continue
        if fenced is not None:
            if s.startswith(fenced): fenced=None
            continue
        if ('**简体中文**' in l and '[English]' in l) or ('**English**' in l and '[简体中文]' in l): continue
        for m in re.finditer(r'!?\[[^\]]*\]\(([^)]+)\)',l):
            d=m.group(1).strip()
            if '://' in d or d.startswith('#'): continue
            path=d.split('#')[0]; tg=posixpath.normpath(posixpath.join(posixpath.dirname(seed),path))
            if (ROOT/tg).is_file(): targets.add(tg)
    print('===',seed,len(targets))
    for tg in sorted(targets):
        kind='map' if tg in allmap else ('index' if tg=='CHANGELOG.md' else 'NON-BILINGUAL')
        if kind!='map': print(' ',kind,tg)
        # for map, check counterpart exists
        if tg in allmap:
            # find counterpart
            pass
