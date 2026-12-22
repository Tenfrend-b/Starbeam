# -*- coding: utf-8 -*-
"""Assemble SCENARIOS.md from SCENARIOS.tpl.md + tables/*.md.

Docs-only helper. Usage: python build_scenarios.py
"""
import json
import os
import re
import sys

HERE = os.path.dirname(os.path.abspath(__file__))
V11 = os.path.dirname(HERE)
TABLES = os.path.join(HERE, "tables")
SECTIONS = os.path.join(HERE, "sections")

SOURCE_LABELS = {
    "new": "最终优化版 1.1（Path B 两级归属 + fast negation；快照与 SHA 见 `bench-round2/lib/FROZEN_SHA256.txt`）",
    "baseline": "上一轮 1.1-final 基线（源 `SealEngine.java` 8234971C…，旧冻结 jar）",
}


def main():
    tpl_path = os.path.join(HERE, "SCENARIOS.tpl.md")
    out_path = os.path.join(V11, "SCENARIOS.md")
    tpl = open(tpl_path, "r", encoding="utf-8").read()
    meta_path = os.path.join(TABLES, "_meta.json")
    meta = json.load(open(meta_path, "r", encoding="utf-8")) if os.path.exists(meta_path) else {"source": "baseline"}

    src = meta.get("source", "baseline")
    label = SOURCE_LABELS.get(src, SOURCE_LABELS["baseline"])

    def table_repl(m):
        name = m.group(1)
        p = os.path.join(TABLES, name + ".md")
        if os.path.exists(p):
            return open(p, "r", encoding="utf-8").read().rstrip("\n")
        return f"> （`{name}` 表待数据落盘后补入。）"

    def include_repl(m):
        name = m.group(1)
        p = os.path.join(SECTIONS, name)
        if os.path.exists(p):
            return open(p, "r", encoding="utf-8").read().rstrip("\n")
        return "> **本节数据仍在生成中**：`stress-live/REPORT.md` 的最终版结果落盘后补入；目前该目录只有 quick-smoke 与草稿。旧版 live smoke 数字见 §6.2。"

    out = re.sub(r"\{\{TABLE:([A-Za-z0-9_]+)\}\}", table_repl, tpl)
    out = re.sub(r"\{\{INCLUDE:([A-Za-z0-9_.\-]+)\}\}", include_repl, out)
    out = out.replace("{{SOURCE_LABEL}}", label)
    status_path = os.path.join(HERE, "STATUS.txt")
    status = open(status_path, "r", encoding="utf-8").read().strip() if os.path.exists(status_path) else ""
    out = out.replace("{{DATA_STATUS}}", status)
    open(out_path, "w", encoding="utf-8", newline="\n").write(out)

    # Crude quality checks: no unresolved markers, no suspicious placeholders.
    unresolved = re.findall(r"\{\{[^}]+\}\}", out)
    print(f"wrote {out_path} ({len(out.splitlines())} lines, {len(out.encode('utf-8'))} bytes)")
    print("source:", src, "| tables:", len(os.listdir(TABLES)), "| unresolved:", unresolved[:10])
    if unresolved:
        sys.exit(1)


if __name__ == "__main__":
    main()
