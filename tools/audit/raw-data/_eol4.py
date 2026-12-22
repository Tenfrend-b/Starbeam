import subprocess,pathlib
for f in ['benchmark-suite/results/kernel-mincap-all/mincap_all.csv','benchmark-suite/results/kernel-mincap-all/mincap_all_runs.csv','benchmark-suite/results/v1.1/bench-round2/shell200_lifecycle.csv','benchmark-suite/results/v1.1/stress-live/comparison-paper-vs-standalone.csv']:
    head=subprocess.run(['git','show','HEAD:'+f],capture_output=True).stdout
    idx=subprocess.run(['git','show',':'+f],capture_output=True).stdout
    w=pathlib.Path(f).read_bytes()
    print(f,'HEAD',len(head),'crlf',head.count(b'\r\n'),'idx',len(idx),'crlf',idx.count(b'\r\n'),'work',len(w),'crlf',w.count(b'\r\n'))
