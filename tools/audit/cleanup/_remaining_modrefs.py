import pathlib,re,collections
root=pathlib.Path(r'C:\Users\tenfr\Documents\deepseek-harness\第四工作区\starbeam-project\benchmark-suite')
for sub in ['harness','scripts','notes','geometries','workloads']:
    p=root/sub; hits=[]
    for f in p.rglob('*'):
        if not f.is_file() or f.suffix.lower() not in ('.java','.ps1','.md','.py','.json','.txt','.csv'): continue
        if f.stat().st_size>2_000_000: continue
        t=f.read_text(encoding='utf-8',errors='ignore')
        if re.search(r'Gc5|Northstar|AdAstra|BeyondOxygen|beyondoxygen|gc5|adastra|northstar|mod port|模组',t):
            hits.append(str(f.relative_to(root)))
    print(sub,len(hits),hits[:20])
