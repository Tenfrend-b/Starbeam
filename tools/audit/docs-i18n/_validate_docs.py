import pathlib,re,json,posixpath,unicodedata
ROOT=pathlib.Path(r'C:\Users\tenfr\Documents\deepseek-harness\第四工作区\starbeam-project\starbeam')
MAP=json.loads(pathlib.Path(r'C:\Users\tenfr\Documents\deepseek-harness\第四工作区\starbeam-project\_i18n_map.json').read_text(encoding='utf-8'))
groups={e['source']:e['target'] for e in MAP if e['source_lang']=='zh'}
rev={v:k for k,v in groups.items()}
def lang_of(r): return 'zh' if r in groups else ('en' if r in rev else None)
def slug_heading(h):
    h=re.sub(r'`([^`]*)`',r'\1',h)
    h=h.strip().lower()
    out=[]
    for ch in h:
        cat=unicodedata.category(ch)
        if ch in (' ','\t'): out.append('-')
        elif ch=='-' or ch=='_' or cat[0] in ('L','N') or ord(ch)>127 and cat[0] not in ('P','S','Z','C'):
            out.append(ch)
    s=''.join(out)
    s=re.sub(r'-+','-',s).strip('-')
    return s
def headings(text):
    res=[]; fenced=False
    for line in text.splitlines():
        if re.match(r'^\s*(```|~~~)',line): fenced=not fenced; continue
        if fenced: continue
        m=re.match(r'^(#{1,6})\s+(.*?)\s*#*\s*$',line)
        if m:
            base=slug_heading(m.group(2)); res.append((m.group(1),base))
    # duplicate suffix
    counts={}; out=[]
    for lvl,base in res:
        n=counts.get(base,0); counts[base]=n+1
        out.append(base if n==0 else f'{base}-{n}')
    return out
LINK=re.compile(r'!?\[[^\]]*\]\(([^)]+)\)')
issues=[]
docs=[p.relative_to(ROOT).as_posix() for p in [ROOT/r for r in list(groups)+list(rev)] if p.exists()]
for rel in docs:
    p=ROOT/rel; txt=p.read_text(encoding='utf-8'); lang=lang_of(rel)
    # switcher
    first='\n'.join(txt.splitlines()[:6])
    other=groups[rel] if lang=='zh' else rev[rel]
    if other not in first:
        issues.append(f'{rel}: no switcher link to {other} in first 6 lines')
    # fenced strips for links
    fenced=False; links=[]
    for i,line in enumerate(txt.splitlines(),1):
        if re.match(r'^\s*(```|~~~)',line): fenced=not fenced; continue
        if fenced: continue
        for m in LINK.finditer(line):
            dest=m.group(1).strip()
            if dest.startswith('<') and '>' in dest: dest=dest[1:dest.index('>')]
            if dest.startswith('http') or dest.startswith('mailto:'): continue
            links.append((i,dest))
    hs=set(headings(txt))
    for i,dest in links:
        path,sep,anc=dest.partition('#')
        if not path:
            if anc and anc not in hs: issues.append(f'{rel}:{i}: broken in-page anchor #{anc}')
            continue
        target=posixpath.normpath(posixpath.join(posixpath.dirname(rel),path))
        tp=ROOT/target
        if not tp.exists(): issues.append(f'{rel}:{i}: missing target {dest} -> {target}')
        if target in lang_of_map if False else False: pass
        if tp.exists() and tp.suffix=='.md' and anc:
            ths=set(headings(tp.read_text(encoding='utf-8')))
            if anc not in ths: issues.append(f'{rel}:{i}: broken cross anchor {dest}')
        # language check for files in map
        if target in groups or target in rev:
            tl='zh' if target in groups else 'en'
            if tl!=lang: issues.append(f'{rel}:{i}: wrong-language target {dest} (want {"zh" if lang=="zh" else "en"})')
print('docs',len(docs),'issues',len(issues))
for x in issues[:120]: print(x)
