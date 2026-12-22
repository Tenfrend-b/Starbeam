import subprocess,pathlib,collections
head=subprocess.run(['git','ls-tree','-r','--name-only','HEAD','benchmark-suite'],capture_output=True,text=True).stdout.splitlines()
c=collections.Counter(); exts=collections.Counter()
for f in head:
    p=pathlib.Path(f)
    if not p.exists(): continue
    b=p.read_bytes(); crlf=b'\r\n' in b
    exts[p.suffix.lower()]+=1
    if crlf: c[p.suffix.lower()]+=1
print('HEAD total ext',dict(exts)); print('CRLF ext',dict(c))
print('CRLF non-md:',[f for f in head if (pathlib.Path(f).suffix.lower()!='.md' and pathlib.Path(f).exists() and b'\r\n' in pathlib.Path(f).read_bytes())])
