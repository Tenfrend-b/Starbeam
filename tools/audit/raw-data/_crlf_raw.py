import pathlib,csv,collections
root=pathlib.Path(r'C:\Users\tenfr\Documents\deepseek-harness\第四工作区\starbeam-project\starbeam')
rows=list(csv.DictReader(open(root/'benchmark-suite/results/RAW_DATA_MANIFEST.csv',encoding='utf-8')))
c=collections.Counter(); ex=[]
for r in rows:
    if r['storage']!='raw': continue
    p=root/r['repo_path']; b=p.read_bytes()
    if b'\r\n' in b and b'\x00' not in b:
        c[p.suffix.lower()]+=1
        if p.suffix.lower() in ('.md','.json','.py','.java','.ps1','.txt','.log'): ex.append((r['repo_path'],p.suffix.lower()))
print('CRLF text raw files by ext',dict(c))
print('non-data samples',ex[:30],len(ex))
