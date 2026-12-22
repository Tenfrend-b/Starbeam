import pathlib,json,hashlib,gzip,csv
repo=pathlib.Path(r'C:\Users\tenfr\Documents\deepseek-harness\第四工作区\starbeam-project\starbeam')
recs=json.loads(pathlib.Path(r'C:\Users\tenfr\Documents\deepseek-harness\第四工作区\starbeam-project\_imported_raw.json').read_text(encoding='utf-8'))
def sha_bytes(b): return hashlib.sha256(b).hexdigest()
rows=[]; redacted=[]
for r in recs:
    p=repo/r['repo_path']; stored=p.read_bytes()
    if r['storage']=='gzip':
        raw=gzip.decompress(stored)
    else:
        raw=stored
    red = hashlib.sha256(raw).hexdigest()!=r['sha256_original']
    note=''
    if red:
        redacted.append(r['repo_path']); note='local test RCON credential replaced (env var / placeholder)'
    rows.append({'repo_path':r['repo_path'],'source_path':r['source_path'],'storage':r['storage'],'bytes_stored':len(stored),'bytes_uncompressed':len(raw),'lines':raw.count(b'\n'),'sha256_stored':sha_bytes(stored),'sha256_uncompressed':sha_bytes(raw),'redacted':'yes' if red else 'no','note':note})
out=repo/'benchmark-suite/results/RAW_DATA_MANIFEST.csv'
with open(out,'w',encoding='utf-8',newline='') as f:
    w=csv.DictWriter(f,fieldnames=list(rows[0].keys())); w.writeheader(); w.writerows(rows)
stats={'files':len(rows),'gzip':sum(1 for x in rows if x['storage']=='gzip'),'raw':sum(1 for x in rows if x['storage']=='raw'),'stored_bytes':sum(x['bytes_stored'] for x in rows),'uncompressed_bytes':sum(x['bytes_uncompressed'] for x in rows),'redacted':redacted,'lines':sum(x['lines'] for x in rows)}
print(json.dumps(stats,ensure_ascii=False,indent=1))
(repo.parent/'_raw_stats.json').write_text(json.dumps(stats,ensure_ascii=False,indent=1),encoding='utf-8')
