# -*- coding: utf-8 -*-
"""Replace old Paper A-build hash with final B build (docs only; skips stress-live raw/report)."""
import os
os.chdir(r"C:\Users\tenfr\Documents\deepseek-harness\第四工作区\starbeam-project")
skip = ("stress-live", "_docs_build/archive", "starbeam-twolevel", "starbeam-web-upload", "starbeam-local-evidence", "outreach", "\\target\\", "/target/")
reps = [
    ("3A958206015C0164AA7C3C6FFAB55A7FEC2119BB1515BC08674F5391D7BA9802", "F910CD9EA8AD80F20DCD57CA6A4016E6BCE6383ABF1C9F6CDD76A8173C33DEF4"),
    ("3A958206…D7BA9802", "F910CD9E…DEF4"),
    ("3A958206…9802", "F910CD9E…DEF4"),
    ("3A958206…", "F910CD9E…"),
    ("395,017 B", "395,288 B"),
    ("395,017", "395,288"),
]
touched = []
for root, dirs, files in os.walk("."):
    rp = root.replace("\\", "/")
    if any(s.replace("\\", "/") in rp + "/" for s in skip):
        continue
    for fn in files:
        if not fn.lower().endswith(".md"):
            continue
        p = os.path.join(root, fn)
        try:
            s = open(p, encoding="utf-8").read()
        except Exception:
            continue
        n = 0
        for a, b in reps:
            if a in s:
                n += s.count(a)
                s = s.replace(a, b)
        if n:
            open(p, "w", encoding="utf-8", newline="\n").write(s)
            touched.append((p, n))
for p, n in touched:
    print(n, p)
print("total files", len(touched))
