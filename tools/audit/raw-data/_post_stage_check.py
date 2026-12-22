import subprocess,pathlib,csv,hashlib
samples=['benchmark-suite/results/kernel-mincap-all/validation/baseline_shell_gc5.csv','benchmark-suite/results/v1.1/live-smoke/rcon-transcript.log','benchmark-suite/results/v1.1/bench-round2/round2-new-aplusfix.log','benchmark-suite/results/v1.1/round2_new_perf.csv.gz','benchmark-suite/results/kernel-mincap-all/REPORT.md']
for s in samples:
    blob=subprocess.run(['git','show',':'+s],capture_output=True).stdout
    w=pathlib.Path(s).read_bytes()
    print(s,'blob',len(blob),'work',len(w),'equal',blob==w,'blob_sha',hashlib.sha256(blob).hexdigest()[:12])
# Compare manifest hashes with staged blob for every imported raw file
repo=pathlib.Path('.').resolve()
rows=list(csv.DictReader(open('benchmark-suite/results/RAW_DATA_MANIFEST.csv',encoding='utf-8')))
bad=[]; checked=0
for r in rows:
    p=repo/r['repo_path']
    # only check files not modified after manifest creation (manifest itself, docs are not in it except raw docs?); read worktree
    b=p.read_bytes(); h=hashlib.sha256(b).hexdigest()
    if h!=r['sha256_stored'] or len(b)!=int(r['bytes_stored']): bad.append(r['repo_path'])
    checked+=1
print('manifest files checked against worktree',checked,'bad',len(bad),bad[:5])
