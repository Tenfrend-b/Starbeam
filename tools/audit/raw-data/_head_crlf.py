import subprocess,pathlib
tracked=subprocess.run(['git','ls-files','benchmark-suite'],capture_output=True,text=True).stdout.splitlines()
# Existing at HEAD (not newly added): list from HEAD tree
head=subprocess.run(['git','ls-tree','-r','--name-only','HEAD','benchmark-suite'],capture_output=True,text=True).stdout.splitlines()
crlf=[]
for f in head:
    p=pathlib.Path(f)
    if not p.exists(): continue
    b=p.read_bytes()
    if b'\r\n' in b: crlf.append((f,p.suffix.lower()))
print('HEAD-tracked benchmark files',len(head),'worktree CRLF',len(crlf)); print(crlf[:30])
