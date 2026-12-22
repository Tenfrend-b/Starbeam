#!/usr/bin/env python3
"""Post-process stress-live CSVs into tables used by REPORT.md.

Reads results/v1.1/stress-live/csv/*.csv and prints markdown tables; writes
results/v1.1/stress-live/analysis-output.txt and comparison-paper-vs-standalone.csv.
"""
import argparse
import csv
import glob
import json
import os
import statistics
from collections import defaultdict

HERE = os.path.dirname(os.path.abspath(__file__))
RESULTS = os.path.abspath(os.path.join(HERE, ".."))
CSV_DIR = os.path.join(RESULTS, "csv")


def fnum(v, default=None):
    try:
        return float(v)
    except (TypeError, ValueError):
        return default


def fint(v, default=None):
    try:
        return int(float(v))
    except (TypeError, ValueError):
        return default


def read(name):
    p = os.path.join(CSV_DIR, name)
    if not os.path.exists(p):
        return []
    with open(p, newline="", encoding="utf-8") as f:
        return list(csv.DictReader(f))


def pct(vals, p):
    if not vals:
        return float("nan")
    vals = sorted(vals)
    i = max(0, min(len(vals) - 1, int(round(p * (len(vals) - 1)))))
    return vals[i]


def fmt(v, nd=2):
    if v is None:
        return "-"
    try:
        if v != v:  # nan
            return "-"
    except TypeError:
        pass
    return ("%." + str(nd) + "f") % v


# ------------------------------------------------------------------ bench

def table_bench(out):
    rows = read("bench-all.csv")
    if not rows:
        out.append("(bench-all.csv missing)")
        return
    out.append("### Paper bench-all (cycles=%s, batchK=%s)\n" % (
        max((int(r["cycle"]) for r in rows if r["phase"] == "toggle_open"), default="?"),
        max((int(r["k"]) for r in rows if r["phase"] == "batch_open"), default="?")))
    out.append("| shape | base edit | base notify | base wait | base total | open p50/p95/max | close p50/p95/max | batchOpen wait | batchRestore wait | clear wait | base A |")
    out.append("|---|---:|---:|---:|---:|---|---|---:|---:|---:|---:|")
    by = defaultdict(dict)
    base = {}
    for r in rows:
        sh, ph = r["shape"], r["phase"]
        w = fnum(r["wait_ms"])
        if ph == "baseline":
            base[sh] = r
        elif ph == "toggle_open":
            by[sh].setdefault("open", []).append(w)
        elif ph == "toggle_close":
            by[sh].setdefault("close", []).append(w)
        elif ph == "batch_open":
            by[sh]["bo"] = w
        elif ph == "batch_restore":
            by[sh]["br"] = w
        elif ph == "clear":
            by[sh]["clear"] = w
    order = [r["shape"] for r in rows if r["phase"] == "baseline"]
    for sh in order:
        b = base[sh]
        o = by[sh].get("open", [])
        c = by[sh].get("close", [])
        out.append("| %s | %s | %s | %s | %s | %s / %s / %s | %s / %s / %s | %s | %s | %s | %s |" % (
            sh, fmt(fnum(b["edit_ms"])), fmt(fnum(b["notify_ms"])), fmt(fnum(b["wait_ms"])), fmt(fnum(b["total_ms"])),
            fmt(pct(o, .5)), fmt(pct(o, .95)), fmt(max(o) if o else None),
            fmt(pct(c, .5)), fmt(pct(c, .95)), fmt(max(c) if c else None),
            fmt(by[sh].get("bo")), fmt(by[sh].get("br")), fmt(by[sh].get("clear")), b["air_count"]))
    out.append("")
    # errors / oracle flags
    bad = [r for r in rows if "ok=false" in r.get("note", "")]
    out.append("bench rows=%d, rows with ok=false: %d\n" % (len(rows), len(bad)))


# ------------------------------------------------------------------ kbatch

def table_kbatch(out):
    rows = read("kbatch-shell128.csv")
    rows200 = read("kbatch-shell200.csv")
    for label, rs in (("shell128", rows), ("shell200", rows200)):
        if not rs:
            continue
        out.append("### kbatch %s (top-face K-cell open, then close; waiting each op)\n" % label)
        out.append("| K | phase | wait ms | lastApplyMs | A after | groups | oracle |")
        out.append("|---:|---|---:|---:|---:|---:|---|")
        for r in rs:
            if r["phase"] not in ("open", "close"):
                continue
            note = r.get("note", "")
            la = ""
            if "lastApplyMs=" in note:
                la = note.split("lastApplyMs=")[1].split()[0]
            orc = "OK" if "oracle=OK" in note else ("FAIL" if "oracle=" in note else "-")
            out.append("| %s | %s | %s | %s | %s | %s | %s |" % (
                r["k"], r["phase"], fmt(fnum(r["wait_ms"])), la, r["air_count"], r["groups_n"], orc))
        out.append("")


# ------------------------------------------------------------------ heavy

def table_heavy(out):
    for label in ("shell128", "shell200", "shell200-control"):
        rows = read("heavy-%s.csv" % label)
        summ = os.path.join(CSV_DIR, "heavy-%s-summary.txt" % label)
        if not rows:
            continue
        out.append("### heavy %s (repeated waiting K-cell open/close)\n" % label)
        if os.path.exists(summ):
            out.append("```\n" + open(summ, encoding="utf-8").read().strip() + "\n```\n")
        ow = [fnum(r["wait_ms"]) for r in rows if r["phase"] == "open"]
        cw = [fnum(r["wait_ms"]) for r in rows if r["phase"] == "close"]
        tot = [fnum(r["total_ms"]) for r in rows if r["phase"] in ("open", "close")]
        ok = sum(1 for r in rows if r.get("oracle_ok") == "true")
        def stat(xs, name):
            if not xs:
                return ""
            return ("%s: n=%d min=%s mean=%s p50=%s p70=%s p80=%s p95=%s p99=%s max=%s; >60ms=%d" % (
                name, len(xs), fmt(min(xs), 1), fmt(sum(xs) / len(xs), 1), fmt(pct(xs, .5), 1), fmt(pct(xs, .7), 1),
                fmt(pct(xs, .8), 1), fmt(pct(xs, .95), 1), fmt(pct(xs, .99), 1), fmt(max(xs), 1),
                sum(1 for x in xs if x > 60)))
        out.append(stat(ow, "open wait_ms") + "\n")
        out.append(stat(cw, "close wait_ms") + "\n")
        out.append("oracle_ok rows=%d/%d\n" % (ok, len(rows)))


# ------------------------------------------------------------------ flood / pauseflood

def monitor_stats(mon_name):
    rows = read(mon_name)
    if not rows:
        return None
    d = {"samples": len(rows)}
    d["max_pending"] = max(fint(r["pending"], 0) for r in rows)
    d["max_queue"] = max(fint(r["queue"], 0) for r in rows)
    d["min_accepted"] = min(fint(r["accepted"], 0) for r in rows)
    d["max_accepted"] = max(fint(r["accepted"], 0) for r in rows)
    d["first_applied"] = fint(rows[0]["applied"], 0)
    d["last_applied"] = fint(rows[-1]["applied"], 0)
    d["max_overloads"] = max(fint(r["overloads"], 0) for r in rows)
    d["max_resyncs"] = max(fint(r["resyncs"], 0) for r in rows)
    d["max_rejected"] = max(fint(r["rejected_attempts"], 0) for r in rows)
    d["max_discarded"] = max(fint(r["discarded"], 0) for r in rows)
    d["max_slow_episodes"] = max(fint(r["slow_episodes"], 0) for r in rows)
    d["min_quiescent"] = min(1 if r["quiescent"] == "true" else 0 for r in rows)
    d["pending_positive_samples"] = sum(1 for r in rows if fint(r["pending"], 0) > 0)
    d["backlog_true_samples"] = sum(1 for r in rows if r["backlog"] == "true")
    d["deferred_first"] = fint(rows[0]["deferred_ticks"], 0)
    d["deferred_last"] = fint(rows[-1]["deferred_ticks"], 0)
    d["coalesced_first"] = fint(rows[0]["coalesced_submits"], 0)
    d["coalesced_last"] = fint(rows[-1]["coalesced_submits"], 0)
    d["duplicates_first"] = fint(rows[0]["duplicates"], 0)
    d["duplicates_last"] = fint(rows[-1]["duplicates"], 0)
    d["max_defer_ms"] = max(fnum(r["max_defer_ms"], 0) for r in rows)
    batch_ms = []
    prev_applied = None
    for r in rows:
        ap = fint(r.get("applied"), None)
        if prev_applied is not None and ap is not None and ap > prev_applied:
            la = fnum(r.get("last_apply_ms"), None)
            if la is not None:
                for _ in range(ap - prev_applied):
                    batch_ms.append(la)
        prev_applied = ap
    d["batch_ms"] = batch_ms
    la = []
    for r in rows:
        v = fnum(r.get("last_apply_ms"), -1)
        if v is not None and 0 <= v < 100000:
            la.append(v)
    # lastApplyMs is the most recent batch apply; count distribution of distinct-looking values
    d["lastApplyMs"] = la
    return d


def table_flood(out, label, mon_name, kind="flood"):
    rows = read("%s-%s.csv" % (kind, label))
    summ_path = os.path.join(CSV_DIR, "%s-%s-summary.txt" % (kind, label))
    out.append("### %s %s\n" % (kind, label))
    if os.path.exists(summ_path):
        out.append("```\n" + open(summ_path, encoding="utf-8").read().strip() + "\n```\n")
    if rows:
        ops = len(rows)
        wait = [fnum(r["wait_ms"]) for r in rows if r.get("wait_ms") not in (None, "", "-1")]
        if kind == "heavy":
            out.append("ops=%d\n" % ops)
        else:
            edits = sum(fint(r["cells"], 0) for r in rows)
            em = [fnum(r["edit_ms"]) for r in rows if fnum(r["edit_ms"]) is not None]
            nm = [fnum(r["notify_ms"]) for r in rows if fnum(r["notify_ms"]) is not None]
            out.append("loop ops=%d edits=%d; per-tick edit_ms p50=%s p95=%s max=%s; notify_ms p50=%s p95=%s max=%s\n" % (
                ops, edits, fmt(pct(em, .5)), fmt(pct(em, .95)), fmt(max(em) if em else None),
                fmt(pct(nm, .5)), fmt(pct(nm, .95)), fmt(max(nm) if nm else None)))
    st = monitor_stats(mon_name)
    if st:
        out.append("monitor: samples=%d max_pending=%d max_queue=%d pending>0 samples=%d backlog=true samples=%d; "
                   "accepted %d->%d applied %d->%d; deferredTicks %d->%d coalescedSubmits %d->%d duplicates %d->%d; "
                   "maxOverloads=%d maxResyncs=%d maxRejectedAttempts=%d maxDiscarded=%d slowEpisodes=%d; "
                   "min quiescent samples=%d; maxDeferMs=%s\n" % (
                       st["samples"], st["max_pending"], st["max_queue"], st["pending_positive_samples"],
                       st["backlog_true_samples"], st["min_accepted"], st["max_accepted"],
                       st["first_applied"], st["last_applied"], st["deferred_first"], st["deferred_last"],
                       st["coalesced_first"], st["coalesced_last"], st["duplicates_first"], st["duplicates_last"],
                       st["max_overloads"], st["max_resyncs"], st["max_rejected"], st["max_discarded"],
                       st["max_slow_episodes"], st["min_quiescent"], fmt(st["max_defer_ms"], 1)))
        la = st["lastApplyMs"]
        # distinct consecutive values are distinct applied batches
        if la:
            out.append("monitor lastApplyMs: distinct-sampled n=%d p50=%s p95=%s max=%s; >=60ms samples=%d\n" % (
                len(la), fmt(pct(la, .5)), fmt(pct(la, .95)), fmt(max(la)), sum(1 for x in la if x >= 60)))
    out.append("")


def table_flood_control(out):
    label = "shell200-control"
    mon_name = "monitor-control-19-00-flood-shell200-control.csv"
    table_flood(out, label, mon_name, kind="flood")
    rows = read("flood-shell200-control.csv")
    st = monitor_stats(mon_name)
    if st:
        out.append("distinct batch apply (lastApplyMs at applied-change samples): " +
                   ", ".join(fmt(x, 0) for x in st.get("batch_ms", [])) + "\n")


# ------------------------------------------------------------------ step

def table_step(out):
    files = sorted(glob.glob(os.path.join(CSV_DIR, "step-*.csv")))
    if not files:
        out.append("(no step-*.csv)")
        return
    out.append("### stepwise incremental build / destroy (one geometry layer per operation, wait for revision each layer)\n")
    out.append("| shape | layers | build ms | build p50 wait | build p95 wait | build max wait | final build groups/A | destroy ms | destroy max wait | destroy empty |")
    out.append("|---|---:|---:|---:|---:|---:|---|---:|---:|---|")
    for p in files:
        sh = os.path.basename(p)[len("step-"):-len(".csv")]
        rows = read(os.path.basename(p))
        b = [r for r in rows if r["phase"] == "build"]
        d = [r for r in rows if r["phase"] == "destroy"]
        if not b:
            continue
        bw = [fnum(r["wait_ms"]) for r in b]
        dw = [fnum(r["wait_ms"]) for r in d] if d else []
        btot = sum(fnum(r["total_ms"], 0) for r in b)
        dtot = sum(fnum(r["total_ms"], 0) for r in d)
        lastb = b[-1]
        finalga = "%s/%s" % (lastb["groups_n"], lastb["air_count"])
        destroy_empty = "?"
        tp = os.path.join(CSV_DIR, "step-%s-destroy.txt" % sh)
        if os.path.exists(tp):
            destroy_empty = "yes" if "clearOk=true" in open(tp, encoding="utf-8").read() else "NO"
        out.append("| %s | %d | %s | %s | %s | %s | %s | %s | %s | %s |" % (
            sh, len(b), fmt(btot, 0), fmt(pct(bw, .5)), fmt(pct(bw, .95)), fmt(max(bw)),
            finalga, fmt(dtot, 0), fmt(max(dw) if dw else None), destroy_empty))
    out.append("")


# ------------------------------------------------------------------ wall

def table_wall(out):
    for label in ("shell64", "shell128", "shell200", "box32"):
        rows = read("wall-%s.csv" % label)
        summ = os.path.join(CSV_DIR, "wall-%s-summary.txt" % label)
        if not rows:
            continue
        out.append("### wall %s\n" % label)
        if os.path.exists(summ):
            out.append("```\n" + open(summ, encoding="utf-8").read().strip() + "\n```\n")
        w = [fnum(r["wait_ms"]) for r in rows if r["phase"] == "build"]
        out.append("blocks=%d wait_ms p50=%s p90=%s p95=%s p99=%s max=%s; >50ms=%d >100ms=%d >250ms=%d; closing block wait=%s\n" % (
            len(w), fmt(pct(w, .5)), fmt(pct(w, .9)), fmt(pct(w, .95)), fmt(pct(w, .99)), fmt(max(w) if w else None),
            sum(1 for x in w if x > 50), sum(1 for x in w if x > 100), sum(1 for x in w if x > 250),
            fmt(w[-1]) if w else "-"))
        # verify per-block groupSize progression against the note's expA, and SEALED verdict
        build = [r for r in rows if r["phase"] == "build"]
        prog_bad = 0
        verdict_bad = 0
        for r in build:
            note = r.get("note", "")
            if "expA=" in note:
                try:
                    expa = int(note.split("expA=")[1].split()[0])
                    if fint(r["group_size"]) != expa:
                        prog_bad += 1
                except Exception:  # noqa: BLE001
                    pass
            if r["verdict"] != "SEALED":
                verdict_bad += 1
        out.append("per-block check: rows=%d group_size!=expA: %d, verdict!=SEALED: %d\n" % (len(build), prog_bad, verdict_bad))
        out.append("")


# ------------------------------------------------------------------ tick

def table_ticks(out):
    for label in ("flood-shell200", "pauseflood-shell200", "heavy-shell128", "heavy-shell200",
                  "flood-shell200-control", "heavy-shell200-control",
                  "wall-shell200", "wall-shell64", "bench-all"):
        rows = read("tick-%s.csv" % label)
        if not rows:
            continue
        iv = [fnum(r["interval_ms"]) for r in rows if fnum(r["interval_ms"]) is not None]
        avg = [fnum(r["avg_tick_ms"]) for r in rows if fnum(r["avg_tick_ms"]) is not None]
        tps = [fnum(r["tps1"]) for r in rows if fnum(r["tps1"]) is not None]
        out.append("ticks %s: samples=%d interval p50=%s p95=%s p99=%s max=%s (>100ms: %d); avg_tick_ms p50=%s p95=%s max=%s; tps1 min=%s\n" % (
            label, len(iv), fmt(pct(iv, .5)), fmt(pct(iv, .95)), fmt(pct(iv, .99)), fmt(max(iv) if iv else None),
            sum(1 for x in iv if x > 100), fmt(pct(avg, .5)), fmt(pct(avg, .95)), fmt(max(avg) if avg else None),
            fmt(min(tps) if tps else None, 1)))


# ------------------------------------------------------------------ standalone comparison

def table_compare(out):
    st = read("standalone-geometries.csv")
    if not st:
        cand = os.path.join(RESULTS, "standalone-geometries.csv")
        if os.path.exists(cand):
            with open(cand, newline="", encoding="utf-8") as f:
                st = list(csv.DictReader(f))
    bench = read("bench-all.csv")
    if not st or not bench:
        out.append("(standalone or bench-all missing; skip comparison)")
        return
    sby = defaultdict(dict)
    for r in st:
        sby[r["geometry"]][r["phase"]] = r
    pby = defaultdict(dict)
    pbase = {}
    for r in bench:
        sh, ph = r["shape"], r["phase"]
        if ph == "baseline":
            pbase[sh] = r
        elif ph == "toggle_open":
            pby[sh].setdefault("open", []).append(fnum(r["wait_ms"]))
        elif ph == "toggle_close":
            pby[sh].setdefault("close", []).append(fnum(r["wait_ms"]))
        elif ph == "batch_open":
            pby[sh]["bo"] = fnum(r["wait_ms"])
        elif ph == "batch_restore":
            pby[sh]["br"] = fnum(r["wait_ms"])
        elif ph == "clear":
            pby[sh]["clear"] = fnum(r["wait_ms"])
    outline = ["geometry,paper_base_total_ms,paper_base_wait_ms,standalone_build_batch_total_ms,standalone_build_batch_engine_ms,"
               "paper_toggle_open_p50_ms,paper_toggle_close_p50_ms,standalone_toggle_baseline_p50_ms,standalone_toggle_baseline_p95_ms,"
               "paper_batchOpen_wait_ms,paper_batchRestore_wait_ms,paper_clear_wait_ms,standalone_destroy_final_total_ms"]
    tlines = []
    tlines.append("### Coupled Paper vs standalone engine/CLI (per geometry)\n")
    tlines.append("| shape | Paper base total / wait ms | standalone build_batch total / engine ms | Paper open p50 / close p50 ms | standalone toggle p50 / p95 ms | Paper clear wait ms | standalone destroy_final ms |")
    tlines.append("|---|---:|---:|---:|---:|---:|---:|")
    for sh, b in pbase.items():
        s = sby.get(sh, {})
        bb = s.get("build_batch", {})
        tb = s.get("toggle_baseline", {})
        dfin = s.get("destroy_final", {})
        op = pby[sh].get("open", [])
        cl = pby[sh].get("close", [])
        outline.append(",".join(str(x) for x in [
            sh, fmt(fnum(b["total_ms"])), fmt(fnum(b["wait_ms"])),
            fmt(fnum(bb.get("total_ms"))), fmt(fnum(bb.get("engine_ms"))),
            fmt(pct(op, .5)), fmt(pct(cl, .5)),
            fmt(fnum(tb.get("p50_ms"))), fmt(fnum(tb.get("p95_ms"))),
            fmt(pby[sh].get("bo")), fmt(pby[sh].get("br")), fmt(pby[sh].get("clear")), fmt(fnum(dfin.get("total_ms")))]))
        tlines.append("| %s | %s / %s | %s / %s | %s / %s | %s / %s | %s | %s |" % (
            sh, fmt(fnum(b["total_ms"])), fmt(fnum(b["wait_ms"])), fmt(fnum(bb.get("total_ms"))), fmt(fnum(bb.get("engine_ms"))),
            fmt(pct(op, .5)), fmt(pct(cl, .5)), fmt(fnum(tb.get("p50_ms"))), fmt(fnum(tb.get("p95_ms"))),
            fmt(pby[sh].get("clear")), fmt(fnum(dfin.get("total_ms")))))
    out.extend(tlines)
    out.append("")
    with open(os.path.join(RESULTS, "comparison-paper-vs-standalone.csv"), "w", encoding="utf-8") as f:
        f.write("\n".join(outline) + "\n")


def main():
    ap = argparse.ArgumentParser()
    ap.add_argument("--out", default=os.path.join(RESULTS, "analysis-output.txt"))
    ap.add_argument("--csv-dir", default=None)
    a = ap.parse_args()
    global CSV_DIR
    if a.csv_dir:
        CSV_DIR = os.path.abspath(a.csv_dir)
    out = []
    out.append("# Stress-live analysis (auto-generated)\n")
    table_bench(out)
    table_kbatch(out)
    table_heavy(out)
    table_flood(out, "shell200", "monitor-final-core-flood-shell200.csv", kind="flood")
    table_flood(out, "shell200", "monitor-final-core-pauseflood-shell200.csv", kind="pauseflood")
    table_flood_control(out)
    table_flood(out, "shell128", "monitor-smoke-flood-shell128.csv", kind="flood")
    table_flood(out, "shell128", "monitor-smoke-pauseflood-shell128.csv", kind="pauseflood")
    table_step(out)
    table_wall(out)
    table_ticks(out)
    table_compare(out)
    text = "\n".join(out)
    with open(a.out, "w", encoding="utf-8") as f:
        f.write(text + "\n")
    print(text)


if __name__ == "__main__":
    main()
