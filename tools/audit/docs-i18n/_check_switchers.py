import pathlib,json,re
ROOT=pathlib.Path(r'C:\Users\tenfr\Documents\deepseek-harness\第四工作区\starbeam-project\starbeam')
MAP=json.loads(pathlib.Path(r'C:\Users\tenfr\Documents\deepseek-harness\第四工作区\starbeam-project\_i18n_map.json').read_text(encoding='utf-8'))
groups={e['source']:e['target'] for e in MAP if e['source_lang']=='zh'}; rev={v:k for k,v in groups.items()}
issues=[]
for rel,lang in [(r,'zh') for r in groups]+[(r,'en') for r in rev]:
    p=ROOT/rel; other=groups[rel] if lang=='zh' else rev[rel]; base=other.rsplit('/',1)[-1]
    lines=p.read_text(encoding='utf-8').splitlines()[:8]
    found=[]
    for l in lines:
        if lang=='zh' and '**简体中文**' in l and '[English]' in l:
            m=re.search(r'\[English\]\(([^)]+)\)',l); found.append((m.group(1) if m else None,l))
        if lang=='en' and '**English**' in l and '[简体中文]' in l:
            m=re.search(r'\[简体中文\]\(([^)]+)\)',l); found.append((m.group(1) if m else None,l))
    if not found: issues.append(f'{rel}: no switcher line')
    for target,line in found:
        if target!=base: issues.append(f'{rel}: switcher target {target!r} != {base!r} | {line}')
        if not (p.parent/target).exists(): issues.append(f'{rel}: switcher target missing {target}')
print('switcher issues',len(issues))
for x in issues: print(x)
