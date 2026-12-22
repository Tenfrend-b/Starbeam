import pathlib
root=pathlib.Path('.')
for f in ['SHAPE_BENCH.md','docs/10-v1.1-architecture.md','docs/11-v1.1-migration-and-plan.md','docs/11-v1.1-migration-and-plan.en.md','benchmarks/README.md','benchmarks/README.zh-CN.md']:
    lines=(root/f).read_text(encoding='utf-8').splitlines()
    print('\n====',f,'====')
    for i,l in enumerate(lines,1):
        if any(k in l for k in ['同级','仓库外','sibling','outside','工作区']): print(i,l[:700])
