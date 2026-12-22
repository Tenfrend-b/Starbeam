import pathlib
root=pathlib.Path(r'C:\Users\tenfr\Documents\deepseek-harness\第四工作区\starbeam-project\starbeam')
for rel in ['benchmark-suite/results/v1.1/PERF_DATA_AUDIT.md','benchmark-suite/results/v1.1/PERF_DATA_AUDIT.en.md']:
    p=root/rel; t=p.read_text(encoding='utf-8'); n=t.count('1,059')
    t=t.replace('1,059','1,060')
    p.write_text(t,encoding='utf-8',newline='')
    print(rel,'replaced',n)
