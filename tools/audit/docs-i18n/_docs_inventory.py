import re, pathlib
root=pathlib.Path('.').resolve()
seeds=['README.md','README.en.md','GUIDE.md']
# include both languages of guide if exists later
paths=set()
for f in seeds:
    p=root/f; text=p.read_text(encoding='utf-8')
    for m in re.finditer(r'\]\(([^)]+)\)', text):
        t=m.group(1).split('#')[0].strip()
        if not t or '://' in t or t.startswith('mailto:'): continue
        tgt=(p.parent/t).resolve()
        if tgt.exists() and tgt.is_file() and tgt.suffix.lower() in ('.md','.txt','.yml','.yaml','.java','.json','.csv','.jar','.ps1','.py'):
            paths.add(tgt)
mds=sorted([p for p in paths if p.suffix.lower()=='.md'], key=lambda p:str(p.relative_to(root)))
nonmd=sorted([p for p in paths if p.suffix.lower()!='.md'], key=lambda p:str(p.relative_to(root)))
print(f'{len(mds)} md, total {sum(p.stat().st_size for p in mds)} bytes; {len(nonmd)} non-md')
for p in mds:
    rel=str(p.relative_to(root)); txt=p.read_text(encoding='utf-8',errors='ignore')
    cjk=len(re.findall(r'[\u4e00-\u9fff]',txt))
    print(f'{p.stat().st_size:7d}  cjk={cjk:6d}  {rel}')
print('--- non-md ---')
for p in nonmd: print(f'{p.stat().st_size:7d}  {p.relative_to(root)}')
