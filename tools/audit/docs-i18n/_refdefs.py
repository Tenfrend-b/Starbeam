import pathlib,re
p=pathlib.Path('benchmark-suite/results/v1.1/live-smoke/REPORT.md')
for i,l in enumerate(p.read_text(encoding='utf-8').splitlines(),1):
    if re.match(r'^\[[^\]]+\]:',l): print(i,l)
