import pathlib
root=pathlib.Path(r'C:\Users\tenfr\Documents\deepseek-harness\第四工作区\starbeam-project\benchmark-suite')
for f in root.rglob('*'):
    if f.is_file() and f.suffix.lower() in ('.jar','.zip') and f.relative_to(root).parts[0] not in ('downloads','servers'):
        print(f'{f.stat().st_size/1e6:8.2f} MB  {f.relative_to(root)}')
print('\n--- downloads text files ---')
for f in (root/'downloads').rglob('*'):
    if f.is_file() and f.suffix.lower() in ('.md','.txt','.json','.yml','.yaml','.ps1','.py'):
        print(f'{f.stat().st_size:8d} {f.relative_to(root)}')
