import pathlib,re,json,posixpath,unicodedata
ROOT=pathlib.Path(r'C:\Users\tenfr\Documents\deepseek-harness\第四工作区\starbeam-project\starbeam')
MAP=json.loads(pathlib.Path(r'C:\Users\tenfr\Documents\deepseek-harness\第四工作区\starbeam-project\_i18n_map.json').read_text(encoding='utf-8'))
groups={e['source']:e['target'] for e in MAP if e['source_lang']=='zh'}
rev={v:k for k,v in groups.items()}
def lang_of(r): return 'zh' if r in groups else ('en' if r in rev else None)
def slug_heading(h):
    h=re.sub(r'`([^`]*)`',r'\1',h).strip().lower()
    out=[]
    for ch in h:
        cat=unicodedata.category(ch)
        if ch in (' ','\t'): out.append('-')
        elif ch in ('-','_') or cat[0] in ('L','N'): out.append(ch)
    return re.sub(r'-+','-', ''.join(out)).strip('-')
def headings(text):
    res=[]; fenced=None
    for line in text.splitlines():
        s=line.lstrip()
        if fenced is None and s.startswith(('```','~~~')): fenced=s[:3]; continue
        if fenced is not None:
            if s.startswith(fenced): fenced=None
            continue
        m=re.match(r'^(#{1,6})\s+(.*?)\s*#*\s*$',line)
        if m: res.append(m.group(2))
    counts={}; out=[]
    for base in [slug_heading(x) for x in res]:
        n=counts.get(base,0); counts[base]=n+1; out.append(base if n==0 else f'{base}-{n}')
    return out
LINK=re.compile(r'!?\[[^\]]*\]\(([^)]+)\)')
issues=[]; stats=0
for rel in list(groups)+list(rev):
    p=ROOT/rel; lang=lang_of(rel); other=groups[rel] if lang=='zh' else rev[rel]
    if not p.exists(): issues.append(f'{rel}: missing file'); continue
    txt=p.read_text(encoding='utf-8'); stats+=1
    # switcher
    first='\n'.join(txt.splitlines()[:8]); other_base=other.rsplit('/',1)[-1]
    if other_base not in first or (not ('**简体中文**' in first or '**English**' in first)):
        issues.append(f'{rel}: switcher to {other_base} not found in first 8 lines')
    hs=set(headings(txt)); links=[]; fenced=None
    for i,line in enumerate(txt.splitlines(),1):
        s=line.lstrip()
        if fenced is None and s.startswith(('```','~~~')): fenced=s[:3]; continue
        if fenced is not None:
            if s.startswith(fenced): fenced=None
            continue
        if ('**简体中文**' in line and '[English]' in line) or ('**English**' in line and '[简体中文]' in line):
            continue
        for m in LINK.finditer(line):
            d=m.group(1).strip()
            label=m.group(0).split('](',1)[0].lstrip('![')
            if d.startswith('<') and '>' in d: d=d[1:d.index('>')]
            if d.startswith(('http://','https://','mailto:')): continue
            links.append((i,d,label))
    for i,dest,label in links:
        path,sep,anc=dest.partition('#')
        if not path:
            if anc and anc not in hs: issues.append(f'{rel}:{i}: broken in-page anchor #{anc}')
            continue
        target=posixpath.normpath(posixpath.join(posixpath.dirname(rel),path))
        tp=ROOT/target
        if not tp.exists(): issues.append(f'{rel}:{i}: missing target {dest} -> {target}'); continue
        if target in groups or target in rev:
            tl='zh' if target in groups else 'en'
            if tl!=lang:
                # Explicit cross-language references (e.g. "the Chinese version is [REPORT.zh-CN.md](...)") are allowed.
                expected_suffix = '.zh-CN.md' if tl=='zh' else '.en.md'
                if not label.endswith(expected_suffix):
                    issues.append(f'{rel}:{i}: wrong-language target {dest} -> {target}')
        if tp.is_file() and tp.suffix=='.md' and anc:
            try: ths=set(headings(tp.read_text(encoding='utf-8')))
            except: ths=set()
            if anc not in ths: issues.append(f'{rel}:{i}: broken cross-file anchor {dest}')
print('docs checked',stats,'issues',len(issues))
for x in issues[:120]: print(x)
