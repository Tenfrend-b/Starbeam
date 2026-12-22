import csv, statistics, collections
p=r'C:\Users\tenfr\Documents\deepseek-harness\第四工作区\starbeam-project\benchmark-suite\results\kernel\summary.csv'
rows=list(csv.DictReader(open(p,encoding='utf-8')))
print('rows',len(rows))
# median total per engine for selected geometry/scenario/param
def med(rs,key='total_ms'):
    vals=[float(r[key]) for r in rs if r[key] not in ('','NaN')]
    return statistics.median(vals) if vals else None
sel=[('box5','toggle_1',''),('box10','toggle_1',''),('box16','toggle_1',''),('box32','toggle_1',''),('shell128','toggle_1',''),('shell200','toggle_1',''),('box10','batch_wall','K=64'),('box16','batch_wall','K=256'),('shell128','batch_wall','K=256'),('shell200','batch_wall','K=256'),('net4','toggle_1',''),('dumbbell','toggle_1',''),('dumbbell','dumbbell_plug','20cycles')]
for g,s,pa in sel:
    rs=[r for r in rows if r['geometry']==g and r['scenario']==s and (r['param']==pa if pa else r['param']=='')]
    print('\n==',g,s,pa,'==')
    for eng in ['starbeam','naive','gc5','northstar','adastra','beyondoxygen']:
        es=[r for r in rs if r['engine']==eng]
        if es:
            print(f"{eng:13s} n={len(es)} total_med={med(es):.4f} ms edits={es[0]['edits_total']} sealed={es[0]['sealed_end']} completed={es[0]['completed_end']} rounds={es[0]['rounds']} note={es[0]['note'][:80]}")
# baseline table
print('\n=== baseline med total_ms ===')
for g in ['box5','box8','box10','box12','box16','box18','box32','shell64','shell128','shell200','net4','dumbbell','hall_x','hall_y','hall_z','sphere9','utube']:
    rs=[r for r in rows if r['geometry']==g and r['scenario']=='baseline']
    if not rs: continue
    d={e:med([r for r in rs if r['engine']==e]) for e in sorted(set(r['engine'] for r in rs))}
    # only engines sealed/completed info
    print(g, ' | '.join(f"{e}={d[e]:.2f}" if d[e] is not None else e+'=NA' for e in d), '| sealed:', ','.join(e for e in d if any(r['engine']==e and r['sealed_end']=='1' for r in rs)))
# rate sweep box10/shell200
for g in ['box10','box16','shell200']:
  print('\n=== rate_sweep',g,'median total_ms ===')
  for pa in ['r=1','r=4','r=16','r=64']:
    rs=[r for r in rows if r['geometry']==g and r['scenario']=='rate_sweep' and r['param']==pa]
    d={e:med([r for r in rs if r['engine']==e]) for e in sorted(set(r['engine'] for r in rs))}
    if d: print(pa,' | '.join(f"{e}={v:.2f}" for e,v in d.items() if v is not None))
