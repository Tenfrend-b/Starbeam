import csv,pathlib,collections
rows=list(csv.DictReader(open(r'benchmark-suite/results/RAW_DATA_MANIFEST.csv',encoding='utf-8')))
c=collections.defaultdict(lambda:[0,0,0,0])
for r in rows:
    p=r['source_path'].split('/'); key='/'.join(p[:2]) if p[0]=='results' else p[0]
    c[key][0]+=1; c[key][1]+=int(r['bytes_stored']); c[key][2]+=int(r['bytes_uncompressed']); c[key][3]+=int(r['storage']=='gzip')
for k,(n,s,u,g) in sorted(c.items(),key=lambda kv:-kv[1][2]): print(f'{k}: {n} files, {g} gz, {s:,} stored, {u:,} original')
print('total repo benchmark-suite md5?')
