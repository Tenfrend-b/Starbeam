import csv,pathlib,collections
p=pathlib.Path(r'C:\Users\tenfr\Documents\deepseek-harness\第四工作区\starbeam-project\starbeam\benchmark-suite\results\RAW_DATA_MANIFEST.csv')
rows=list(csv.DictReader(p.open(encoding='utf-8')))
c=collections.defaultdict(lambda:[0,0,0,0])
for r in rows:
    parts=r['source_path'].split('/')
    key='/'.join(parts[:3]) if parts[0]=='results' else ('/'.join(parts[:2]) if parts[0]=='harness' else parts[0])
    c[key][0]+=1; c[key][1]+=int(r['bytes_stored']); c[key][2]+=int(r['bytes_uncompressed']); c[key][3]+=int(r['storage']=='gzip')
for k,(n,s,u,g) in sorted(c.items(),key=lambda kv:-kv[1][1]): print(f'{n:4d} files, {g:2d} gz, {s/1e6:7.1f} MB stored, {u/1e6:7.1f} MB original  {k}')
