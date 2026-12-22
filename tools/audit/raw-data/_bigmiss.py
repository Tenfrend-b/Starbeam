import pathlib
local=pathlib.Path(r'C:\Users\tenfr\Documents\deepseek-harness\第四工作区\starbeam-project\benchmark-suite')
repo=pathlib.Path(r'C:\Users\tenfr\Documents\deepseek-harness\第四工作区\starbeam-project\starbeam\benchmark-suite')
def keep(rel):
    parts=rel.parts
    if parts[0] in ('downloads','servers'): return False
    if len(parts)>=2 and parts[0]=='harness' and parts[1] in ('lib','out'): return False
    return True
missing=[]
for p in local.rglob('*'):
    if not p.is_file(): continue
    rel=p.relative_to(local)
    if not keep(rel) or (repo/rel).exists(): continue
    missing.append((p.stat().st_size,p.relative_to(local).as_posix()))
print('missing >5MB:')
for s,r in sorted(missing,reverse=True):
    if s>5e6: print(f'{s/1e6:8.2f} MB  {r}')
print('total >5MB bytes',sum(s for s,_ in missing if s>5e6)/1e6)
print('missing <=5MB count',sum(1 for s,_ in missing if s<=5e6),'bytes',sum(s for s,_ in missing if s<=5e6)/1e6)
