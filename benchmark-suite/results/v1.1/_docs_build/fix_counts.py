# -*- coding: utf-8 -*-
import os
os.chdir(r"C:\Users\tenfr\Documents\deepseek-harness\第四工作区\starbeam-project")
files = ["README.md", "benchmark-suite/README.md", "starbeam/CHANGELOG.md", "starbeam/IMPLEMENTATION.md",
         "starbeam/MAINTAINING.md", "starbeam/docs/10-v1.1-architecture.md",
         "starbeam/docs/11-v1.1-migration-and-plan.md", "starbeam/docs/12-round2-algorithms.md"]
reps = [
    ("391,078 B", "395,017 B"),
    ("BED3C124458802F962F19F4767D2D90ED9434089E3BB4C856FD48EA4D30C3C4D", "3A958206015C0164AA7C3C6FFAB55A7FEC2119BB1515BC08674F5391D7BA9802"),
    ("BED3C124…C4D", "3A958206…9802"),
    ("BED3C124…D30C3C4D", "3A958206…D7BA9802"),
    ("19:00:30", "19:31:24"),
    ("378,463 B", "381,733 B"),
    ("BFC37F78…4E0C", "C85D464C…9747"),
    ("BFC37F786F3BEC537C57901B15B3C4B5EA1136C83F80A5409C6416996BDA4E0C", "C85D464C5EEBAF8449BE631A9711D4A0642B6304D445EDB744264A9C5E909747"),
    ("engine 106", "engine 107"),
    ("engine **106**", "engine **107**"),
    ("148 tests", "149 tests"),
    ("standalone`（15 tests）", "standalone`（20 tests，含 R512TorusTest 5）"),
    ("最终 **171**", "最终 **172**"),
    ("`31E58568…D206`，18:49:32 冻结", "`31E58568…D206`，19:21:11 冻结"),
]
for f in files:
    s = open(f, encoding="utf-8").read()
    n = 0
    for a, b in reps:
        if a in s:
            n += s.count(a)
            s = s.replace(a, b)
    open(f, "w", encoding="utf-8", newline="\n").write(s)
    print(f, "replacements", n)
