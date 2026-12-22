import pathlib,re
root=pathlib.Path(r'C:\Users\tenfr\Documents\deepseek-harness\第四工作区\starbeam-project\benchmark-suite')
for p in root.rglob('*'):
    if not p.is_file(): continue
    rel=p.relative_to(root).as_posix()
    if rel.split('/')[0] in ('servers','downloads'): continue
    if p.suffix.lower() not in ('.py','.ps1','.md','.txt','.log','.json','.yml','.yaml','.java','.csv','.sh'): continue
    if p.stat().st_size>20_000_000: 
        # still check first/last? skip huge csv
        continue
    try: t=p.read_text(encoding='utf-8',errors='ignore')
    except: continue
    for i,l in enumerate(t.splitlines(),1):
        if 'starbeam-bench' in l or 'rcon.password' in l or 'STARBEAM_RCON_PASSWORD' in l:
            print(f'{rel}:{i}: {l.strip()[:200]}')
