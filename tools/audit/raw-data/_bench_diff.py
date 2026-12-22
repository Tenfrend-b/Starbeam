import pathlib,hashlib,collections
local=pathlib.Path(r'C:\Users\tenfr\Documents\deepseek-harness\第四工作区\starbeam-project\benchmark-suite')
repo=pathlib.Path(r'C:\Users\tenfr\Documents\deepseek-harness\第四工作区\starbeam-project\starbeam\benchmark-suite')
skip_parts={'downloads','servers'}
def keep(rel):
    parts=rel.parts
    if parts and parts[0] in skip_parts: return False
    if len(parts)>=2 and parts[0]=='harness' and parts[1] in ('lib','out'): return False
    return True
def sha(p):
    h=hashlib.sha256()
    with open(p,'rb') as f:
        for c in iter(lambda:f.read(1<<20),b''): h.update(c)
    return h.hexdigest()
locs={p.relative_to(local).as_posix():p for p in local.rglob('*') if p.is_file() and keep(p.relative_to(local))}
repos={p.relative_to(repo).as_posix():p for p in repo.rglob('*') if p.is_file()}
missing=sorted(set(locs)-set(repos)); extra=sorted(set(repos)-set(locs))
differ=[]
for rel in sorted(set(locs)&set(repos)):
    if locs[rel].stat().st_size!=repos[rel].stat().st_size or sha(locs[rel])!=sha(repos[rel]): differ.append(rel)
print('local candidates',len(locs),'bytes',sum(p.stat().st_size for p in locs.values())/1024/1024,'MB')
print('repo',len(repos),'bytes',sum(p.stat().st_size for p in repos.values())/1024/1024,'MB')
print('missing in repo',len(missing),'bytes',sum(locs[r].stat().st_size for r in missing)/1024/1024,'MB')
print('only in repo',len(extra)); print('differ',len(differ),'local bytes',sum(locs[r].stat().st_size for r in differ)/1024/1024,'MB')
print('\n--- differ ---')
for r in differ: print(f'{locs[r].stat().st_size:10d} {repos[r].stat().st_size:10d} {r}')
print('\n--- missing by top dir ---')
c=collections.Counter(); s=collections.Counter()
for r in missing:
    parts=pathlib.Path(r).parts; key='/'.join(parts[:3]); c[key]+=1; s[key]+=locs[r].stat().st_size
for k in sorted(s): print(f'{s[k]/1024/1024:8.1f} MB {c[k]:5d} files {k}')
