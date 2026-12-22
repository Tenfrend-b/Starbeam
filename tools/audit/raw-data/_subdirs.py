import pathlib,collections
root=pathlib.Path(r'C:\Users\tenfr\Documents\deepseek-harness\第四工作区\starbeam-project\benchmark-suite\results')
for sub in ['v1.1/bench-round2','v1.1/live-smoke','v1.1/stress-live','kernel-mincap-all','kernel-raised','kernel','live','root-deletion-analysis']:
    p=root/sub
    print('\n===',sub,'===')
    dirs=collections.defaultdict(lambda:[0,0])
    for f in p.rglob('*'):
        if f.is_file():
            key=f.parent.relative_to(p).as_posix() or '.'
            dirs[key][0]+=1; dirs[key][1]+=f.stat().st_size
    for k,(n,s) in sorted(dirs.items(),key=lambda kv:-kv[1][1])[:30]:
        print(f'{s/1e6:8.1f} MB {n:4d}  {k}')
