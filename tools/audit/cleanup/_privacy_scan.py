import pathlib,re
root=pathlib.Path(r'C:\Users\tenfr\Documents\deepseek-harness\第四工作区\starbeam-project\benchmark-suite')
pat=re.compile(r'(?i)(password\s*[=:]|rcon[_-]?password|bearer\s+[A-Za-z0-9._-]{10,}|api[_-]?key\s*[=:]|token\s*[=:]|secret\s*[=:]|C:\\Users\\tenfr|@[a-z0-9.-]+\.(?:com|cn|net|org))')
hits=[]
for sub in ['results','harness/src','scripts','geometries','workloads','notes']:
    p=root/sub
    if not p.exists(): continue
    for f in p.rglob('*'):
        if not f.is_file() or f.stat().st_size>5_000_000: continue
        if f.suffix.lower() not in ('.md','.txt','.log','.json','.yml','.yaml','.ps1','.py','.java','.out','.sh','.csv'): continue
        try: txt=f.read_text(encoding='utf-8',errors='ignore')
        except: continue
        for i,l in enumerate(txt.splitlines(),1):
            if pat.search(l):
                hits.append((str(f.relative_to(root)),i,l.strip()[:220]))
print('hits',len(hits))
for h in hits[:80]: print(h)
