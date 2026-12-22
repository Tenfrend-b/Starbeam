#!/usr/bin/env python3
"""Summarise 1.0 vs 1.1 SBBench live CSVs (wall clock, includes tick scheduling)."""
import csv
import statistics
from pathlib import Path

HERE = Path(__file__).resolve().parent
SUITE = HERE.parents[2]
OLD = SUITE / "results" / "live" / "paper-live-run1.csv"
NEW_FILES = [HERE / "live-results-main.csv", HERE / "live-results-shell128.csv", HERE / "live-results-shell200.csv"]
GEOMS = ["box5", "box10", "box16", "net4", "shell64", "shell128", "shell200"]


def load(path):
    rows = []
    with open(path, newline="", encoding="utf-8") as f:
        for r in csv.DictReader(f):
            rows.append(r)
    return rows


def fnum(r, k):
    try:
        return float(r[k])
    except Exception:
        return float("nan")


def summarize(rows, geom):
    out = {}
    g = [r for r in rows if r["geometry"] == geom]
    if not g:
        return None
    b = [r for r in g if r["phase"] == "baseline"]
    if b:
        out["baseline"] = b[0]
    for name in ("toggle", "batch_open", "batch_restore", "clear", "plug_open", "plug_close"):
        xs = [r for r in g if r["phase"] == name]
        out[name] = xs
    return out


old = load(OLD)
new = []
for p in NEW_FILES:
    if p.exists():
        for r in load(p):
            r["_src"] = p.name
            new.append(r)

print("## baseline rows (build_ms / notify_ms / wait_ms / total_ms / groups / group_size / verdict / a)\n")
print("|geometry|1.0 build|1.0 wait|1.0 total|1.0 groups/size/verdict|1.1 build|1.1 notify|1.1 wait|1.1 total|1.1 groups/size/verdict|")
print("|---|---|---|---|---|---|---|---|---|---|")
for geom in GEOMS:
    o = summarize(old, geom)
    n = summarize(new, geom)
    ob = o["baseline"] if o and "baseline" in o else None
    nb = n["baseline"] if n and "baseline" in n else None
    def bs(r):
        if not r:
            return "n/a"
        return "%s / %s / %s" % (r["groups"], r["group_size"], r["verdict"])
    print("|%s|%s|%s|%s|%s|%s|%s|%s|%s|%s|" % (
        geom,
        ob["build_ms"] if ob else "n/a", ob["wait_ms"] if ob else "n/a", ob["total_ms"] if ob else "n/a", bs(ob),
        nb["build_ms"] if nb else "n/a", nb["notify_ms"] if nb else "n/a", nb["wait_ms"] if nb else "n/a", nb["total_ms"] if nb else "n/a", bs(nb)))

print("\n## toggle wait_ms (median [min-max], n) and batch wait_ms\n")
print("|geometry|1.0 toggle wait median|1.1 toggle wait median|1.0 batch_open/restore wait|1.1 batch_open/restore wait|")
print("|---|---|---|---|---|")
for geom in GEOMS:
    o = summarize(old, geom)
    n = summarize(new, geom)
    def tog(s):
        if not s:
            return "n/a"
        xs = [fnum(r, "wait_ms") for r in s["toggle"] if fnum(r, "wait_ms") >= 0]
        if not xs:
            return "n/a"
        return "%.2f [%.2f-%.2f], n=%d" % (statistics.median(xs), min(xs), max(xs), len(xs))
    def bat(s):
        if not s:
            return "n/a"
        bo = s["batch_open"][0]["wait_ms"] if s["batch_open"] else "n/a"
        br = s["batch_restore"][0]["wait_ms"] if s["batch_restore"] else "n/a"
        return "%s / %s" % (bo, br)
    print("|%s|%s|%s|%s|%s|" % (geom, tog(o), tog(n), bat(o), bat(n)))

print("\n## correctness checks\n")
for label, rows in (("1.0", old), ("1.1", new)):
    bad = []
    for geom in GEOMS:
        s = summarize(rows, geom)
        if not s:
            continue
        if "baseline" in s:
            b = s["baseline"]
            if b["verdict"] != "SEALED" or b["sealed"] != "true" or b["a"] != "true":
                bad.append("%s baseline verdict=%s sealed=%s a=%s" % (geom, b["verdict"], b["sealed"], b["a"]))
        toggles = s["toggle"]
        for i, r in enumerate(toggles):
            want = "OPEN" if i % 2 == 0 else "SEALED"
            if r["verdict"] != want:
                bad.append("%s toggle#%d verdict=%s want=%s" % (geom, i + 1, r["verdict"], want))
        if s["batch_open"] and s["batch_open"][0]["verdict"] != "OPEN":
            bad.append("%s batch_open verdict=%s" % (geom, s["batch_open"][0]["verdict"]))
        if s["batch_restore"] and s["batch_restore"][0]["verdict"] != "SEALED":
            bad.append("%s batch_restore verdict=%s" % (geom, s["batch_restore"][0]["verdict"]))
        if s["clear"] and (s["clear"][0]["groups"] != "0" or s["clear"][0]["verdict"] != "OPEN"):
            bad.append("%s clear groups=%s verdict=%s" % (geom, s["clear"][0]["groups"], s["clear"][0]["verdict"]))
    print("%s issues: %s" % (label, bad if bad else "none (all verdicts/groups as expected)"))

print("\n## row counts\n")
from collections import Counter
for label, rows in (("1.0", old), ("1.1", new)):
    c = Counter(r["geometry"] for r in rows)
    print(label, dict(c))
