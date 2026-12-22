import re, pathlib
root=pathlib.Path('.')
files=['CHANGELOG.en.md','CHANGELOG.zh-CN.md','CONTRIBUTING.md','GLASS_HOUSE_AUDIT.md','GUIDE.md','IMPLEMENTATION.md','MAINTAINING.md','README.md','README.en.md','SECURITY.md','SHAPE_BENCH.md','THIRD_PARTY_NOTICES.md','benchmark-suite/results/kernel-mincap-all/REPORT.md','benchmark-suite/results/v1.1/DEGRADATION.md','benchmark-suite/results/v1.1/PAGE_TOPOLOGY.md','benchmark-suite/results/v1.1/PERF.md','benchmark-suite/results/v1.1/PERF_DATA_AUDIT.md','benchmark-suite/results/v1.1/ROUND2_BENCH.md','benchmark-suite/results/v1.1/ROUND2_PERF_SUMMARY.md','benchmark-suite/results/v1.1/SCENARIOS.md','benchmark-suite/results/v1.1/bench-round2/SHELL200_LIFECYCLE.md','benchmark-suite/results/v1.1/live-smoke/REPORT.md','benchmark-suite/results/v1.1/stress-live/REPORT.md','benchmarks/README.md','dist/PLATFORMS.md','docs/10-v1.1-architecture.md','docs/11-v1.1-migration-and-plan.md','docs/12-round2-algorithms.md','docs/adr/ADR-010-tree-free-flood-v1.1.md','docs/space-mod-algorithm-audit.md','docs/starbeam-performance-origins.md','starbeam-standalone/README.md']
for f in files:
    t=(root/f).read_text(encoding='utf-8')
    refs=re.findall(r'^\[[^\]]+\]:\s+\S+',t,re.M)
    html=re.findall(r'<a\s+(?:id|name)=',t)
    if refs or html: print(f, 'refs',len(refs),'html anchors',len(html))
    # code fences count
    n=t.count('```')
    if n%2: print('UNEVEN FENCES',f,n)
