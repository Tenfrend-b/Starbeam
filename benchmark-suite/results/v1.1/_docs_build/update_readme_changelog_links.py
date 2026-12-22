# -*- coding: utf-8 -*-
import os
os.chdir(r"C:\Users\tenfr\Documents\deepseek-harness\第四工作区\starbeam-project\starbeam")

def repl(path, pairs):
    s = open(path, encoding="utf-8").read()
    for a, b in pairs:
        assert a in s, (path, a[:60])
        s = s.replace(a, b)
    open(path, "w", encoding="utf-8", newline="\n").write(s)
    print(path, "ok")

repl("README.md", [
    ("[![Version](https://img.shields.io/badge/version-1.1-2f855a.svg)](CHANGELOG.md)", "[![Version](https://img.shields.io/badge/version-1.1-2f855a.svg)](CHANGELOG.zh-CN.md)"),
    ("版本历史、每轮变更与升级提示见 [CHANGELOG.md](CHANGELOG.md)。", "版本历史、每轮变更与升级提示见 [CHANGELOG.zh-CN.md](CHANGELOG.zh-CN.md)。"),
    ("├── GUIDE.md / MAINTAINING.md / CHANGELOG.md / IMPLEMENTATION.md", "├── GUIDE.md / MAINTAINING.md / IMPLEMENTATION.md / CHANGELOG.zh-CN.md + CHANGELOG.en.md（双语；CHANGELOG.md 为语言索引）"),
    ("变更记录见 [CHANGELOG.md](CHANGELOG.md)", "变更记录见 [CHANGELOG.zh-CN.md](CHANGELOG.zh-CN.md)"),
    ("| 版本历史与升级提示 | [CHANGELOG.md](CHANGELOG.md) |", "| 版本历史与升级提示 | [CHANGELOG.zh-CN.md](CHANGELOG.zh-CN.md) |"),
])

repl("README.en.md", [
    ("[![Version](https://img.shields.io/badge/version-1.1-2f855a.svg)](CHANGELOG.md)", "[![Version](https://img.shields.io/badge/version-1.1-2f855a.svg)](CHANGELOG.en.md)"),
    ("See [CHANGELOG.md](CHANGELOG.md) for version history, per-round changes and upgrade notes.", "See [CHANGELOG.en.md](CHANGELOG.en.md) for version history, per-round changes and upgrade notes."),
    ("├── GUIDE.md / MAINTAINING.md / CHANGELOG.md / IMPLEMENTATION.md", "├── GUIDE.md / MAINTAINING.md / IMPLEMENTATION.md / CHANGELOG.en.md + CHANGELOG.zh-CN.md (bilingual; CHANGELOG.md is the language index)"),
    ("changes: [CHANGELOG.md](CHANGELOG.md)", "changes: [CHANGELOG.en.md](CHANGELOG.en.md)"),
    ("| Version history and upgrade notes | [CHANGELOG.md](CHANGELOG.md) |", "| Version history and upgrade notes | [CHANGELOG.en.md](CHANGELOG.en.md) |"),
])
