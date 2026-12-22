import subprocess,pathlib,csv,hashlib
repo=pathlib.Path('.').resolve()
out=subprocess.run(['git','ls-files','-s','-z'],capture_output=True).stdout
idx={}
for ent in out.split(b'\0'):
    if not ent: continue
    meta,path=ent.split(b'\t',1); mode,sha,stage=meta.split(b' '); idx[path.decode()]=sha.decode()
rows=list(csv.DictReader(open('benchmark-suite/results/RAW_DATA_MANIFEST.csv',encoding='utf-8')))
bad=[]; not_tracked=[]
for r in rows:
    p=r['repo_path']; b=(repo/p).read_bytes()
    gitsha=hashlib.sha1(b'blob '+str(len(b)).encode()+b'\0'+b).hexdigest()
    if p not in idx: not_tracked.append(p)
    elif idx[p]!=gitsha: bad.append(p)
print('manifest rows',len(rows),'not tracked',len(not_tracked),'blob-byte mismatches',len(bad))
print('not tracked sample',not_tracked[:5]); print('bad sample',bad[:5])
# tracked count and logs sample
tracked=[p for p in idx if p.startswith('benchmark-suite/')]
print('tracked benchmark-suite files',len(tracked))
logs=[p for p in tracked if p.endswith('.log')]
print('tracked logs',len(logs),'sample',logs[:2])
