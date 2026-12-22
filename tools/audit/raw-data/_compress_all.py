import pathlib,gzip,time
root=pathlib.Path(r'C:\Users\tenfr\Documents\deepseek-harness\第四工作区\starbeam-project\benchmark-suite\results')
files=[p for p in root.rglob('*') if p.is_file()]
tot=sum(p.stat().st_size for p in files); ctot=0; t=time.time(); n=0
for p in files:
    b=p.read_bytes(); c=gzip.compress(b,6); ctot+=len(c); n+=1
print(f'{n} files {tot/1e6:.1f} MB -> gzip {ctot/1e6:.1f} MB ratio {ctot/tot:.3f}, {time.time()-t:.1f}s')
