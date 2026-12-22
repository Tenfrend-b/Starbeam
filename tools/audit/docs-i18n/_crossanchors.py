import re, pathlib
root=pathlib.Path('.').resolve()
files=['CHANGELOG.en.md','CHANGELOG.zh-CN.md','CONTRIBUTING.md','GLASS_HOUSE_AUDIT.md','GUIDE.md','IMPLEMENTATION.md','MAINTAINING.md','README.md','README.en.md','SECURITY.md','SHAPE_BENCH.md','THIRD_PARTY_NOTICES.md','benchmark-suite/results/kernel-mincap-all/REPORT.md','benchmark-suite/results/v1.1/DEGRADATION.md','benchmark-suite/results/v1.1/PAGE_TOPOLOGY.md','benchmark-suite/results/v1.1/PERF.md','benchmark-suite/results/v1.1/PERF_DATA_AUDIT.md','benchmark-suite/results/v1.1/ROUND2_BENCH.md','benchmark-suite/results/v1.1/ROUND2_PERF_SUMMARY.md','benchmark-suite/results/v1.1/SCENARIOS.md','benchmark-suite/results/v1.1/bench-round2/SHELL200_LIFECYCLE.md','benchmark-suite/results/v1.1/live-smoke/REPORT.md','benchmark-suite/results/v1.1/stress-live/REPORT.md','benchmarks/README.md','dist/PLATFORMS.md','docs/10-v1.1-architecture.md','docs/11-v1.1-migration-and-plan.md','docs/12-round2-algorithms.md','docs/adr/ADR-010-tree-free-flood-v1.1.md','docs/space-mod-algorithm-audit.md','docs/starbeam-performance-origins.md','starbeam-standalone/README.md']
for f in files:
    p=root/f
    n=0
    for i,line in enumerate(p.read_text(encoding='utf-8').splitlines(),1):
        for m in re.finditer(r'\[([^\]]+)\]\(([^)]+)\)',line):
            t=m.group(2)
            if '#' in t and '://' not in t and not t.startswith('#'):
                n+=1
                if n<=12: print(f'{f}:{i}: {t}')
    if n>12: print(f'  ... {n} total')
