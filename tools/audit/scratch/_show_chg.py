import pathlib
for f,key in [('CHANGELOG.zh-CN.md','现为双语'),('CHANGELOG.en.md','now bilingual')]:
    for i,l in enumerate(pathlib.Path(f).read_text(encoding='utf-8').splitlines(),1):
        if key in l:
            idx=l.find(key); print(f,i,l[idx:idx+240])
