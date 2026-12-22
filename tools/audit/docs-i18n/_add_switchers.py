import pathlib,json,re
ROOT=pathlib.Path(r'C:\Users\tenfr\Documents\deepseek-harness\第四工作区\starbeam-project\starbeam')
MAP=json.loads(pathlib.Path(r'C:\Users\tenfr\Documents\deepseek-harness\第四工作区\starbeam-project\_i18n_map.json').read_text(encoding='utf-8'))
groups={e['source']:e['target'] for e in MAP if e['source_lang']=='zh'}
rev={v:k for k,v in groups.items()}
def has_switch(lines):
    for l in lines[:8]:
        if ('**简体中文**' in l and '[English]' in l) or ('**English**' in l and '[简体中文]' in l):
            return True
    return False
added=[]; missing=[]
for zh,en in groups.items():
    for rel,other,lang in [(zh,en,'zh'),(en,zh,'en')]:
        p=ROOT/rel
        if not p.exists():
            missing.append(rel); continue
        with open(p,encoding='utf-8',newline='') as f: raw=f.read()
        lines=raw.splitlines(keepends=True)
        if has_switch(lines):
            continue
        nl='\r\n' if '\r\n' in raw[:2000] else '\n'
        other_base=other.rsplit('/',1)[-1]
        line = f'**简体中文** | [English]({other_base})' if lang=='zh' else f'[简体中文]({other_base}) | **English**'
        new=line+nl+nl+raw
        with open(p,'w',encoding='utf-8',newline='') as f: f.write(new)
        added.append(rel)
print('added switchers',len(added))
for a in added: print(' ',a)
print('missing files',missing)
