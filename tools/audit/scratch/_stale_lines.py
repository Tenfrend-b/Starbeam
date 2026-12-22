import pathlib
root=pathlib.Path('.')
files=['GLASS_HOUSE_AUDIT.md','GLASS_HOUSE_AUDIT.en.md','IMPLEMENTATION.md','IMPLEMENTATION.en.md','SHAPE_BENCH.en.md','benchmarks/README.md','benchmarks/README.zh-CN.md','docs/10-v1.1-architecture.en.md','docs/11-v1.1-migration-and-plan.en.md']
for f in files:
    lines=(root/f).read_text(encoding='utf-8').splitlines()
    print('\n====',f,'====')
    for i,l in enumerate(lines,1):
        if any(k in l for k in ['同级工作区','同级 `benchmark-suite','仓库外','sibling workspace','outside the repository','outside the repo','sibling `benchmark-suite','in the sibling']):
            print(i,l)
