import pathlib,re,json,collections
ROOT=pathlib.Path(r'C:\Users\tenfr\Documents\deepseek-harness\第四工作区\starbeam-project\starbeam')
MAP=json.loads(pathlib.Path(r'C:\Users\tenfr\Documents\deepseek-harness\第四工作区\starbeam-project\_i18n_map.json').read_text(encoding='utf-8'))
groups={e['source']:e['target'] for e in MAP if e['source_lang']=='zh'}
NUM=re.compile(r'\d[\d,]*(?:\.\d+)?')
def stats(p):
    t=p.read_text(encoding='utf-8')
    fenced=False; headings=0; rows=0; nums=[]
    for l in t.splitlines():
        if re.match(r'^\s*(```|~~~)',l): fenced=not fenced; continue
        if fenced: continue
        if re.match(r'^#{1,6}\s',l): headings+=1
        if l.lstrip().startswith('|'): rows+=1
        nums += NUM.findall(l)
    return headings,rows,len(nums),collections.Counter(nums),t.count('```')
for zh,en in groups.items():
    zp=ROOT/zh; ep=ROOT/en
    if not (zp.exists() and ep.exists()): continue
    a=stats(zp); b=stats(ep)
    diffs=(a[3]-b[3])+(b[3]-a[3])
    keys=sorted(diffs, key=lambda x:-diffs[x])
    flag='' if (a[0]==b[0] and a[1]==b[1] and not keys and a[2]==b[2]) else '  <-- CHECK'
    print(f'{zh} -> {en}: H {a[0]}/{b[0]} rows {a[1]}/{b[1]} nums {a[2]}/{b[2]} diffkeys {[(k,diffs[k]) for k in keys[:8]]}{flag}')
