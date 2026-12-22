import json, pathlib
root=pathlib.Path(r'C:\Users\tenfr\Documents\deepseek-harness\第四工作区\starbeam-project\starbeam')
# (zh path relative to repo, en path relative to repo); primary language is derived from source.
groups = [
 ('README.md','README.en.md'),
 ('CHANGELOG.zh-CN.md','CHANGELOG.en.md'),
 ('GUIDE.md','GUIDE.en.md'),
 ('GLASS_HOUSE_AUDIT.md','GLASS_HOUSE_AUDIT.en.md'),
 ('IMPLEMENTATION.md','IMPLEMENTATION.en.md'),
 ('MAINTAINING.md','MAINTAINING.en.md'),
 ('SHAPE_BENCH.md','SHAPE_BENCH.en.md'),
 ('CONTRIBUTING.zh-CN.md','CONTRIBUTING.md'),
 ('SECURITY.zh-CN.md','SECURITY.md'),
 ('THIRD_PARTY_NOTICES.zh-CN.md','THIRD_PARTY_NOTICES.md'),
 ('benchmark-suite/results/kernel-mincap-all/REPORT.zh-CN.md','benchmark-suite/results/kernel-mincap-all/REPORT.md'),
 ('benchmark-suite/results/v1.1/DEGRADATION.md','benchmark-suite/results/v1.1/DEGRADATION.en.md'),
 ('benchmark-suite/results/v1.1/PAGE_TOPOLOGY.md','benchmark-suite/results/v1.1/PAGE_TOPOLOGY.en.md'),
 ('benchmark-suite/results/v1.1/PERF.md','benchmark-suite/results/v1.1/PERF.en.md'),
 ('benchmark-suite/results/v1.1/PERF_DATA_AUDIT.md','benchmark-suite/results/v1.1/PERF_DATA_AUDIT.en.md'),
 ('benchmark-suite/results/v1.1/ROUND2_BENCH.md','benchmark-suite/results/v1.1/ROUND2_BENCH.en.md'),
 ('benchmark-suite/results/v1.1/ROUND2_PERF_SUMMARY.md','benchmark-suite/results/v1.1/ROUND2_PERF_SUMMARY.en.md'),
 ('benchmark-suite/results/v1.1/SCENARIOS.md','benchmark-suite/results/v1.1/SCENARIOS.en.md'),
 ('benchmark-suite/results/v1.1/bench-round2/SHELL200_LIFECYCLE.md','benchmark-suite/results/v1.1/bench-round2/SHELL200_LIFECYCLE.en.md'),
 ('benchmark-suite/results/v1.1/live-smoke/REPORT.zh-CN.md','benchmark-suite/results/v1.1/live-smoke/REPORT.md'),
 ('benchmark-suite/results/v1.1/stress-live/REPORT.zh-CN.md','benchmark-suite/results/v1.1/stress-live/REPORT.md'),
 ('benchmarks/README.zh-CN.md','benchmarks/README.md'),
 ('dist/PLATFORMS.md','dist/PLATFORMS.en.md'),
 ('docs/10-v1.1-architecture.md','docs/10-v1.1-architecture.en.md'),
 ('docs/11-v1.1-migration-and-plan.md','docs/11-v1.1-migration-and-plan.en.md'),
 ('docs/12-round2-algorithms.md','docs/12-round2-algorithms.en.md'),
 ('docs/adr/ADR-010-tree-free-flood-v1.1.md','docs/adr/ADR-010-tree-free-flood-v1.1.en.md'),
 ('docs/space-mod-algorithm-audit.md','docs/space-mod-algorithm-audit.en.md'),
 ('docs/starbeam-performance-origins.md','docs/starbeam-performance-origins.en.md'),
 ('starbeam-standalone/README.zh-CN.md','starbeam-standalone/README.md'),
]
data=[]
for zh,en in groups:
    for lang,src,dst in [('zh',zh,en),('en',en,zh)]:
        p=root/src
        data.append({'source':src,'target':dst,'source_lang':lang,'target_lang':'en' if lang=='zh' else 'zh','exists':p.exists()})
path=root.parent/'_i18n_map.json'
path.write_text(json.dumps(data,ensure_ascii=False,indent=1),encoding='utf-8')
print('wrote',path,'entries',len(data),'existing sources',sum(x['exists'] for x in data))
for x in data:
    if x['exists']: print(x['source'],'->',x['target'])
