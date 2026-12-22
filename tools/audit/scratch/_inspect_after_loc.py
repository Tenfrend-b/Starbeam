import pathlib,re
for f in ['CHANGELOG.zh-CN.md','CHANGELOG.en.md','benchmark-suite/results/RAW_DATA.md','benchmark-suite/results/RAW_DATA.zh-CN.md']:
    t=pathlib.Path(f).read_text(encoding='utf-8')
    for i,l in enumerate(t.splitlines(),1):
        if i in (23,24,25,26,27,28,29,30) and ('CHANGELOG' in l or 'RAW_DATA' in l or 'REPORT' in l) or ('中文版' in l or 'Chinese version' in l or '英文版' in l):
            print(f'{f}:{i}: {l[:520]}')
