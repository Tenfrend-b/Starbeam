import pathlib
for f in ['docs/11-v1.1-migration-and-plan.en.md']:
    for i,l in enumerate(pathlib.Path(f).read_text(encoding='utf-8').splitlines()[:14],1): print(i,l[:800])
