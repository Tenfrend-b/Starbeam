import subprocess,pathlib
for s in ['benchmark-suite/results/kernel-mincap-all/validation/baseline_shell_gc5.csv','benchmark-suite/results/v1.1/live-smoke/rcon-transcript.log','benchmark-suite/results/v1.1/bench-round2/round2-new-aplusfix.log']:
    b=subprocess.run(['git','show',':'+s],capture_output=True).stdout; w=pathlib.Path(s).read_bytes(); print(s, b==w, len(b), b.count(b'\r\n'))
