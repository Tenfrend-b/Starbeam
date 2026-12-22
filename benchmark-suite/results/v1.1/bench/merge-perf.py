"""Merge a targeted-update CSV into perf.csv: all rows of the sections present in update.csv
are replaced; environment rows (if any in update.csv) are ignored, keeping perf.csv's.

Usage (from results/v1.1):  python bench/merge-perf.py perf.csv bench/out/update.csv
"""
import csv
import os
import sys

if len(sys.argv) != 3:
    raise SystemExit('usage: merge-perf.py <perf.csv> <update.csv>')
base_path, upd_path = sys.argv[1], sys.argv[2]

with open(base_path, newline='', encoding='utf-8') as f:
    rd = csv.DictReader(f)
    fields = rd.fieldnames
    base = list(rd)
with open(upd_path, newline='', encoding='utf-8') as f:
    rd2 = csv.DictReader(f)
    ufields = rd2.fieldnames
    upd = list(rd2)

if fields != ufields:
    raise SystemExit('column mismatch between %s and %s' % (base_path, upd_path))

sections = {r['section'] for r in upd if r['section'] != 'environment'}
if not sections:
    raise SystemExit('update CSV has no data sections')

out = [r for r in base if r['section'] == 'environment']
out += [r for r in base if r['section'] not in sections and r['section'] != 'environment']
out += [r for r in upd if r['section'] != 'environment']

tmp = base_path + '.tmp'
with open(tmp, 'w', newline='', encoding='utf-8') as f:
    w = csv.DictWriter(f, fieldnames=fields, lineterminator='\n')
    w.writeheader()
    w.writerows(out)
os.replace(tmp, base_path)
print('replaced sections %s: %d -> %d rows' % (', '.join(sorted(sections)), len(base), len(out)))
