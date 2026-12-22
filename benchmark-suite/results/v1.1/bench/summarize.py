"""Small helper: print medians/ranges + key counters from results/v1.1/perf.csv.

Usage (from results/v1.1):  python bench/summarize.py perf.csv
Only rows with warmup=false are aggregated here; check rows and aggregate rows are handled separately.
This is a convenience reader, not the source of truth: perf.csv has every raw row.
"""
import csv
import statistics
import sys
from collections import OrderedDict

path = sys.argv[1] if len(sys.argv) > 1 else 'perf.csv'
rows = list(csv.DictReader(open(path, encoding='utf-8')))


def f(v):
    try:
        return float(v)
    except Exception:
        return None


print('== ENV ==')
for r in rows:
    if r['section'] == 'environment':
        print(' ', r['op'], ':', r['notes'])

skip_ops = {'heap_after_gc', 'java_version', 'java_vm', 'os', 'cpus', 'max_heap_mb', 'gc', 'tool'}
groups = OrderedDict()
for r in rows:
    if r['op'] in skip_ops or r['op'].endswith('_check') or r['warmup'] == 'true':
        continue
    groups.setdefault((r['section'], r['scenario'], r['op']), []).append(r)

print('\n== TIMINGS (warmup=false, ms) ==')
for (sec, scen, op), rs in groups.items():
    vals = [f(r['ms']) for r in rs if f(r['ms']) is not None]
    r0 = rs[0]
    if not vals:  # aggregate row
        print(f"{sec:16s} {scen:18s} {op:32s} n={r0.get('samples'):>4s} median={r0.get('median_ms'):>8s} "
              f"p95={r0.get('p95_ms'):>8s} min={r0.get('min_ms'):>8s} max={r0.get('max_ms'):>8s}")
        continue
    extra = ''
    for k in ('removedA', 'addedA', 'splits', 'merges', 'groupsAfter', 'floodVisitedCells', 'floodVisitedPages',
              'floodBulkComponents', 'floodBulkPages', 'floodComplexPages', 'pagesRebuilt', 'fallbackFloods',
              'topoBuilt', 'topoSingle', 'topoMulti', 'topoComplex'):
        v = r0.get(k, '')
        if v not in ('', '0'):
            extra += f' {k}={v}'
    print(f"{sec:16s} {scen:18s} {op:32s} n={len(vals):2d} med={statistics.median(vals):9.3f} "
          f"min={min(vals):9.3f} max={max(vals):9.3f} [{', '.join(f'{v:.3f}' for v in vals)}]{extra}")

print('\n== CHECKS ==')
checks = [r for r in rows if r['op'].endswith('_check')]
print(f"checks={len(checks)} verifyOk={sum(1 for r in checks if r['verifyOk'] == 'true')} "
      f"oracleMatch={sum(1 for r in checks if r['oracleMatch'] == 'true')} "
      f"oracleSkipped={sum(1 for r in checks if r['oracleMatch'] == 'skipped')} "
      f"sizeMatch={sum(1 for r in checks if r.get('sizeMatch') == 'true')}")

print('\n== HEAP (memory-ish, after System.gc) ==')
for r in rows:
    if r['op'] == 'heap_after_gc':
        print(f"  {r['section']:16s} {r['heapUsedMB']:>4s} MB")
