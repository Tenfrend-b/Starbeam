import pathlib,re
root=pathlib.Path('.').resolve()
pat=re.compile(r'本地[^。\n]*(工作副本|工作区|未上传|不在仓库|没有进)|仓库内无原始|仓库只|只在本地|raw[^.\n]*(local|not in|only)|only (?:in|on) (?:the )?local|not (?:in|committed to) (?:the )?repo|outside the repo|工作副本',re.I)
for f in root.rglob('*.md'):
    if '.git' in f.parts: continue
    try:t=f.read_text(encoding='utf-8')
    except: continue
    for i,l in enumerate(t.splitlines(),1):
        if pat.search(l) and len(l)<1200:
            print(f'{f.relative_to(root)}:{i}: {l.strip()[:400]}')
