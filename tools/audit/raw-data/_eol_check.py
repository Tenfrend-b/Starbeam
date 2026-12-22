import pathlib
files=['benchmark-suite/results/kernel-mincap-all/REPORT.md','benchmark-suite/results/v1.1/ROUND2_BENCH.md','benchmark-suite/results/v1.1/SCENARIOS.md','benchmark-suite/results/RAW_DATA.md','benchmark-suite/results/kernel-mincap-all/validation/baseline_shell_gc5.csv','benchmark-suite/results/v1.1/live-smoke/rcon.py','benchmark-suite/results/v1.1/round2_new_perf.csv.gz','benchmark-suite/results/v1.1/bench-round2/round2-new-aplusfix.log','benchmark-suite/results/v1.1/stress-live/REPORT.md']
for f in files:
    b=pathlib.Path(f).read_bytes(); print(f, 'bytes',len(b),'crlf',b.count(b'\r\n'),'lf',b.count(b'\n'))
