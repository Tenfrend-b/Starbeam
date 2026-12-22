import subprocess,pathlib
p='benchmark-suite/results/kernel-mincap-all/validation/baseline_shell_gc5.csv'
b=subprocess.run(['git','show',':'+p],capture_output=True).stdout
w=pathlib.Path(p).read_bytes()
print('blob',len(b),'crlf',b.count(b'\r\n'),'lf',b.count(b'\n'))
print('work',len(w),'crlf',w.count(b'\r\n'),'lf',w.count(b'\n'))
p2='benchmark-suite/results/kernel-mincap-all/validation/baseline_shellwarm_gc5.csv'
b=subprocess.run(['git','show',':'+p2],capture_output=True).stdout; w=pathlib.Path(p2).read_bytes()
print(p2,'blob',len(b),'crlf',b.count(b'\r\n'),'work',len(w),'crlf',w.count(b'\r\n'))
