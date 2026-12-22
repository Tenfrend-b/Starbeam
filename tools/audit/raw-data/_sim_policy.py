import pathlib,gzip,collections
local=pathlib.Path(r'C:\Users\tenfr\Documents\deepseek-harness\第四工作区\starbeam-project\benchmark-suite')
repo=pathlib.Path(r'C:\Users\tenfr\Documents\deepseek-harness\第四工作区\starbeam-project\starbeam\benchmark-suite')
def excluded(rel):
    p=rel.parts
    if p[0] in ('downloads','servers'): return 'thirdparty/runtime'
    if len(p)>=2 and p[0]=='harness' and p[1] in ('lib','out'): return 'tool-binary'
    if p[-1].endswith(('.jar','.class','.pyc')): return 'binary'
    if '__pycache__' in p or 'classes' in p or (len(p)>=3 and p[0]=='results' and p[1]=='v1.1' and p[2]=='bench-round2' and len(p)>3 and p[3] in ('lib','out')): return 'binary'
    return None
tot=0; gz=0; cnt=0; ex=collections.Counter()
for f in local.rglob('*'):
    if not f.is_file(): continue
    rel=f.relative_to(local)
    if (repo/rel).exists(): continue
    why=excluded(rel)
    if why: ex[why]+=1; continue
    cnt+=1; s=f.stat().st_size
    if f.suffix.lower()=='.csv' and s>2_000_000:
        c=len(gzip.compress(f.read_bytes(),6)); gz+=c
    else: gz+=s
print('selected',cnt,'files target bytes MB',gz/1e6,'excluded',dict(ex))
