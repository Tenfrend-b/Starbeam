import pathlib, gzip, time
root=pathlib.Path(r'C:\Users\tenfr\Documents\deepseek-harness\第四工作区\starbeam-project\benchmark-suite\results')
files=[p for p in root.rglob('*') if p.is_file()]
print('files',len(files),'MB',sum(p.stat().st_size for p in files)/1e6)
# sample largest 20 csv
csvs=sorted([p for p in files if p.suffix.lower() in ('.csv','.log','.txt','.json','.md')],key=lambda p:p.stat().st_size,reverse=True)
tot=0; ctot=0
for p in csvs[:20]:
    b=p.read_bytes(); c=gzip.compress(b,6); tot+=len(b); ctot+=len(c)
    print(f'{len(b)/1e6:8.1f} -> {len(c)/1e6:6.1f} MB ({len(c)/len(b):.2f}) {p.relative_to(root)}')
print('sample ratio', ctot/tot)
from collections import Counter
byext=Counter(); byexts=Counter()
for p in files:
    byext[p.suffix.lower()]+=1; byexts[p.suffix.lower()]+=p.stat().st_size
for k in sorted(byexts,key=lambda k:-byexts[k]): print(f'{k or "(none)":10s} {byext[k]:5d} files {byexts[k]/1e6:8.1f} MB')
