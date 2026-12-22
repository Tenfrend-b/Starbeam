import pathlib,re,json,collections
ROOT=pathlib.Path(r'C:\Users\tenfr\Documents\deepseek-harness\第四工作区\starbeam-project\starbeam')
MAP=json.loads(pathlib.Path(r'C:\Users\tenfr\Documents\deepseek-harness\第四工作区\starbeam-project\_i18n_map.json').read_text(encoding='utf-8'))
groups={e['source']:e['target'] for e in MAP if e['source_lang']=='zh'}
NUM=re.compile(r'\d[\d,]*(?:\.\d+)?')
def nums(p):
    c=collections.Counter()
    for l in p.read_text(encoding='utf-8').splitlines():
        for m in NUM.findall(l):
            c[m.rstrip(',')]+=1
    return c
for zh,en in groups.items():
    zp=ROOT/zh; ep=ROOT/en
    if not(zp.exists() and ep.exists()): continue
    a=nums(zp); b=nums(ep); d=(a-b)+(b-a)
    if d:
        missing=sum(v for k,v in d.items() if v>0); extra=sum(-v for k,v in d.items() if v<0)
        print(f'\n{zh}: src {sum(a.values())} tgt {sum(b.values())} missing {missing} extra {extra}')
        print('   only-src:', [(k,v) for k,v in (a-b).items() if v>0][:30])
        print('   only-tgt:', [(k,v) for k,v in (b-a).items() if v>0][:30])
