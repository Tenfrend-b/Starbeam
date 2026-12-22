import json,pathlib,collections
recs=json.loads(pathlib.Path(r'C:\Users\tenfr\Documents\deepseek-harness\第四工作区\starbeam-project\_imported_raw.json').read_text(encoding='utf-8'))
c=collections.defaultdict(lambda:[0,0])
for r in recs:
    parts=r['repo_path'].split('/')
    k='/'.join(parts[:3]) if parts[0]=='benchmark-suite' else parts[0]
    c[k][0]+=r['stored_bytes']; c[k][1]+=1
for k,(s,n) in sorted(c.items(), key=lambda kv:-kv[1][0])[:25]: print(f'{s/1e6:7.1f} MB {n:4d} {k}')
