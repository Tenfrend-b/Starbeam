import pathlib,re
for f in ['CHANGELOG.zh-CN.md','CHANGELOG.en.md','benchmark-suite/results/RAW_DATA.md']:
    for i,l in enumerate(pathlib.Path(f).read_text(encoding='utf-8').splitlines(),1):
        if 'CHANGELOG.zh-CN.md' in l or 'REPORT.zh-CN.md' in l:
            if 'CHANGELOG.en.md' in l or 'REPORT.md' in l:
                idx=max(l.find('CHANGELOG.zh-CN.md'),l.find('REPORT.zh-CN.md'))
                print(f,i,l[max(0,idx-160):idx+240])
