import pathlib,hashlib,csv,json
repo=pathlib.Path(r'C:\Users\tenfr\Documents\deepseek-harness\第四工作区\starbeam-project\starbeam')
src=pathlib.Path(r'C:\Users\tenfr\Documents\deepseek-harness\第四工作区\starbeam-project\benchmark-suite\downloads\MANIFEST.md')
dst=repo/'benchmark-suite/downloads/MANIFEST.md'; dst.parent.mkdir(parents=True,exist_ok=True)
b=src.read_bytes(); dst.write_bytes(b)
sha=hashlib.sha256(b).hexdigest()
m=repo/'benchmark-suite/results/RAW_DATA_MANIFEST.csv'
rows=list(csv.DictReader(m.open(encoding='utf-8',newline='')))
fields=list(rows[0].keys())
rows.append({'repo_path':'benchmark-suite/downloads/MANIFEST.md','source_path':'downloads/MANIFEST.md','storage':'raw','bytes_stored':str(len(b)),'bytes_uncompressed':str(len(b)),'lines':str(b.count(b'\n')),'sha256_stored':sha,'sha256_uncompressed':sha,'redacted':'no','note':'third-party download provenance; binary distributions themselves are not imported'})
with m.open('w',encoding='utf-8',newline='') as f:
    w=csv.DictWriter(f,fieldnames=fields); w.writeheader(); w.writerows(rows)
stored=sum(int(r['bytes_stored']) for r in rows); orig=sum(int(r['bytes_uncompressed']) for r in rows); lines=sum(int(r['lines']) for r in rows)
print('rows',len(rows),'gz',sum(r['storage']=='gzip' for r in rows),'stored',stored,'orig',orig,'lines',lines)
