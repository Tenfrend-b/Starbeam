import pathlib,re,json,posixpath,collections
ROOT=pathlib.Path('.').resolve(); MAP=json.loads(pathlib.Path(r'C:\Users\tenfr\Documents\deepseek-harness\第四工作区\starbeam-project\_i18n_map.json').read_text(encoding='utf-8'))
allmap={e['source'] for e in MAP}|{e['target'] for e in MAP}
docs=sorted(allmap); c=collections.Counter(); where=collections.defaultdict(list)
for rel in docs:
    t=(ROOT/rel).read_text(encoding='utf-8'); fenced=False
    for i,l in enumerate(t.splitlines(),1):
        s=l.lstrip()
        if fenced is False and s.startswith(('```','~~~')): fenced=True; continue
        if fenced:
            if s.startswith('```') or s.startswith('~~~'): fenced=False
            continue
        if ('**简体中文**' in l and '[English]' in l) or ('**English**' in l and '[简体中文]' in l): continue
        for m in re.finditer(r'!?\[[^\]]*\]\(([^)]+)\)',l):
            d=m.group(1).strip()
            if d.startswith('<') and '>' in d: d=d[1:d.index('>')]
            if '://' in d or d.startswith('#'): continue
            path=d.split('#')[0]
            tg=posixpath.normpath(posixpath.join(posixpath.dirname(rel),path))
            if tg.endswith('.md') and (ROOT/tg).exists() and tg not in allmap:
                c[tg]+=1; where[tg].append(f'{rel}:{i}')
for tg,n in c.most_common(): print(f'{n:3d} {tg}  from {where[tg][:4]}')
print('total distinct non-bilingual md targets',len(c))
