import re,pathlib,json
root=pathlib.Path('.').resolve()
data=json.loads((root.parent/'_i18n_map.json').read_text(encoding='utf-8'))
paths=sorted({x['source'] for x in data if x['exists']})
for f in paths:
    t=(root/f).read_text(encoding='utf-8')
    if 'href=' in t: print('HTML href in',f)
    # find markdown links inside code fences
    infence=False; count=0
    for i,l in enumerate(t.splitlines(),1):
        if re.match(r'^\s*```',l): infence=not infence; continue
        if infence and re.search(r'\]\([^)]+\)',l): count+=1
    if count: print('links-looking text inside fences',f,count)
