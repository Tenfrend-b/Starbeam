import csv,sys
p={r["series_id"]:r for r in csv.DictReader(open(sys.argv[1],encoding="utf-8-sig"))}
for pre in ["baseline_build","wall_perblock_build","wall_perblock_build_rand","wall_perblock_destroy","wall_perblock_destroy_rand","shell_perblock_build","shell_perblock_destroy","wall_rows_build","wall_randbatch_build","wall_batch_build","wall_batch_break","wall_randbatch_break","wall_rows_break","door_open","door_close","interior_put","interior_remove","shadow_break","shadow_repair"]:
    for s in ["box16","shell64","shell200"]:
        r=p.get(f"{pre}/{s}")
        if r: print(f"{pre}/{s}: n={r['n']} total={float(r['total_ms']):.1f} p50={r['p50_ms']} p95={r['p95_ms']} p99={r['p99_ms']} max={r['max_ms']} floods={r['floodRuns']} fast={r['fastNegated']}/{r['fastNegationMisses']}")