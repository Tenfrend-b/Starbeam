import os, pathlib
root=pathlib.Path(r'C:\Users\tenfr\Documents\deepseek-harness\第四工作区\starbeam-project\benchmark-suite')
for sub in ['results','harness','scripts','geometries','notes','workloads','downloads','servers']:
    p=root/sub
    print('\n===',sub,'===')
    if not p.exists(): continue
    dirs=[]
    for d in sorted([x for x in p.iterdir() if x.is_dir()]):
        files=[f for f in d.rglob('*') if f.is_file()]
        sz=sum(f.stat().st_size for f in files)
        dirs.append((sz,len(files),d.name))
    for sz,n,name in sorted(dirs, reverse=True)[:40]:
        print(f'{sz/1024/1024:9.1f} MB {n:5d} files  {name}')
    files=[f for f in p.rglob('*') if f.is_file()]
    print('TOTAL',sum(f.stat().st_size for f in files)/1024/1024,'MB',len(files),'files')
print('\n=== largest files ===')
files=[f for f in root.rglob('*') if f.is_file()]
for f in sorted(files,key=lambda f:f.stat().st_size,reverse=True)[:70]:
    print(f'{f.stat().st_size/1024/1024:9.2f} MB  {f.relative_to(root)}')
