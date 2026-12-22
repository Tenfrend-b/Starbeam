import pathlib,json,re
ROOT=pathlib.Path(r'C:\Users\tenfr\Documents\deepseek-harness\第四工作区\starbeam-project\starbeam')
MAP=json.loads(pathlib.Path(r'C:\Users\tenfr\Documents\deepseek-harness\第四工作区\starbeam-project\_i18n_map.json').read_text(encoding='utf-8'))
groups={e['source']:e['target'] for e in MAP if e['source_lang']=='zh'}
rev={v:k for k,v in groups.items()}
fixed=0
for zh,en in groups.items():
    for rel,other,lang in [(zh,en,'zh'),(en,zh,'en')]:
        p=ROOT/rel
        if not p.exists(): continue
        with open(p,encoding='utf-8',newline='') as f: lines=f.read().splitlines(keepends=True)
        other_base=other.rsplit('/',1)[-1]
        target_idx=None
        for i,l in enumerate(lines[:8]):
            if (lang=='zh' and '**简体中文**' in l and '[English]' in l) or (lang=='en' and '**English**' in l and '[简体中文]' in l):
                target_idx=i; break
        if target_idx is None:
            print('NO SWITCHER LINE',rel); continue
        l=lines[target_idx]
        newl=re.sub(r'(\[(?:English|简体中文)\])\([^)]*\)', lambda m: m.group(1)+'('+other_base+')', l, count=1)
        if newl!=l:
            lines[target_idx]=newl
            with open(p,'w',encoding='utf-8',newline='') as f: f.write(''.join(lines))
            fixed+=1
print('fixed switcher lines',fixed)
