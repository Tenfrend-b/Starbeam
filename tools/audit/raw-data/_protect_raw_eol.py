import pathlib
p=pathlib.Path('.gitattributes'); t=p.read_text(encoding='utf-8')
add='''

# Raw benchmark data is published for byte-level audit: keep text-like data files exactly as imported
# (CRLF is not normalised; RAW_DATA_MANIFEST.csv records their SHA-256). Markdown reports stay text.
benchmark-suite/**/*.csv -text
benchmark-suite/**/*.log -text
benchmark-suite/**/*.txt -text
benchmark-suite/**/*.json -text
benchmark-suite/**/*.jsonl -text
benchmark-suite/**/*.py -text
benchmark-suite/**/*.pid -text
benchmark-suite/**/*.yml -text
benchmark-suite/**/*.yaml -text
benchmark-suite/**/*.tsv -text
benchmark-suite/**/*.out -text
benchmark-suite/**/*.dat -text
benchmark-suite/**/*.ps1 -text
benchmark-suite/**/*.java -text
benchmark-suite/**/*.sh -text
benchmark-suite/**/*.toml -text
benchmark-suite/**/*.properties -text
benchmark-suite/**/*.cfg -text
benchmark-suite/**/*.ini -text
benchmark-suite/**/*.conf -text
'''
if 'Raw benchmark data is published' not in t:
    p.write_text(t.rstrip('\n')+add,encoding='utf-8')
    print('updated .gitattributes')
# Pre-existing tracked CSVs that are CRLF in worktree but LF in index: bring worktree in line with index
for f in ['benchmark-suite/results/kernel-mincap-all/mincap_all.csv','benchmark-suite/results/kernel-mincap-all/mincap_all_runs.csv','benchmark-suite/results/v1.1/bench-round2/shell200_lifecycle.csv','benchmark-suite/results/v1.1/stress-live/comparison-paper-vs-standalone.csv']:
    q=pathlib.Path(f); b=q.read_bytes()
    if b'\r\n' in b:
        q.write_bytes(b.replace(b'\r\n',b'\n')); print('LF-normalised existing',f,len(b),'->',q.stat().st_size)
