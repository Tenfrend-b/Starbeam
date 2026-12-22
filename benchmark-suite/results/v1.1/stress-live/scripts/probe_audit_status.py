#!/usr/bin/env python3
"""Verify the fixed-jar diagnostics: (a) /starbeam status answered quickly (<1 tick) while the
worker is applying a shell200 batch, (b) /starbeam auditdeep on 7.76M A runs asynchronously and
does not block /starbeam status.

Steps: build SEALED shell200 via `sbstress kbatch shell200 256 1`, then run `starbeam auditdeep`
on RCON connection #1 while a second connection polls `starbeam status` every 100 ms.  Records
call latency per poll + audit response time; checks the server log for watchdog early warnings.
"""
import argparse
import csv
import os
import subprocess
import threading
import time

import rconlib

HERE = os.path.dirname(os.path.abspath(__file__))
RESULTS = os.path.abspath(os.path.join(HERE, ".."))
BENCH = os.path.abspath(os.path.join(RESULTS, "..", "..", ".."))
SB_DATA = os.path.join(BENCH, "servers", "paper-stress", "plugins", "SBStress")
CSV_DIR = os.path.join(RESULTS, "csv")
LOG = os.path.join(RESULTS, "logs", "server-console-final.log")


def wait_marker(name, timeout):
    t0 = time.time()
    want = os.path.join(SB_DATA, name)
    while time.time() - t0 < timeout:
        if os.path.exists(want):
            return open(want, encoding="utf-8").read().strip()
        time.sleep(0.25)
    return None


def main():
    ap = argparse.ArgumentParser()
    ap.add_argument("--tag", default="final")
    a = ap.parse_args()
    r1 = rconlib.Rcon()
    r2 = rconlib.Rcon()
    # ---- build SEALED shell200 (kbatch leaves it SEALED at A=7,762,392)
    for m in ("DONE", "FAILED"):
        p = os.path.join(SB_DATA, m)
        if os.path.exists(p):
            os.remove(p)
    t0 = time.time()
    r1.cmd("sbstress kbatch shell200 256 1", timeout=30)
    marker = wait_marker("DONE", 180)
    print("kbatch-shell200 setup: %s in %.1fs" % (marker, time.time() - t0))
    # ---- probe: auditdeep while polling status
    recs = []
    stop = threading.Event()

    def poll():
        while not stop.is_set():
            t = time.time()
            try:
                raw = r2.cmd("starbeam status")
                dt = (time.time() - t) * 1000.0
                d = rconlib.parse_status(raw)
                recs.append({"ts": rconlib.now_iso(), "wall_ms": round((time.time() - t0) * 1000.0, 1),
                             "call_ms": round(dt, 2), "status": d["status"], "accepted": d["accepted"],
                             "applied": d["applied"], "queue": d["queue"], "pending": d["pending"],
                             "quiescent": d["quiescent"], "a_count": d["a_count"], "groups": d["groups"]})
            except Exception as e:  # noqa: BLE001
                recs.append({"ts": rconlib.now_iso(), "call_ms": -1, "status": "ERR:" + repr(e)[:60]})
            time.sleep(0.1)

    th = threading.Thread(target=poll, daemon=True)
    th.start()
    time.sleep(0.4)
    t_audit = time.time()
    try:
        out = r1.cmd("starbeam auditdeep", timeout=180)
    except Exception as e:  # noqa: BLE001
        out = "EXC: %r" % (e,)
    audit_s = time.time() - t_audit
    time.sleep(0.5)
    stop.set()
    th.join(timeout=5)
    out_path = os.path.join(CSV_DIR, "auditdeep-status-probe-%s.csv" % a.tag)
    with open(out_path, "w", newline="", encoding="utf-8") as f:
        w = csv.DictWriter(f, fieldnames=["ts", "wall_ms", "call_ms", "status", "accepted", "applied",
                                          "queue", "pending", "quiescent", "a_count", "groups"])
        w.writeheader()
        for x in recs:
            w.writerow(x)
    calls = sorted(x["call_ms"] for x in recs if x.get("call_ms", -1) >= 0)
    summ = []
    summ.append("auditdeep response: %r" % (out[:300],))
    summ.append("auditdeep wall seconds: %.2f" % audit_s)
    summ.append("status polls during auditdeep: n=%d" % len(calls))
    if calls:
        summ.append("status call_ms: min=%.1f p50=%.1f p95=%.1f max=%.1f; polls >50ms: %d; >100ms: %d" % (
            calls[0], calls[len(calls) // 2], calls[min(len(calls) - 1, int(len(calls) * .95))], calls[-1],
            sum(1 for x in calls if x > 50), sum(1 for x in calls if x > 100)))
    summ.append("status fields during audit: e.g. %r" % (recs[len(recs) // 2] if recs else None,))
    # ---- watchdog warnings in the log since probe start
    try:
        log_txt = open(LOG, encoding="utf-8", errors="replace").read()
        import re
        n_warn = len(re.findall(r"has not responded", log_txt))
        summ.append("watchdog 'has not responded' occurrences in whole log so far: %d" % n_warn)
    except Exception as e:  # noqa: BLE001
        summ.append("log read err %r" % (e,))
    txt = "\n".join(summ) + "\n"
    with open(os.path.join(RESULTS, "auditdeep-status-probe-%s.txt" % a.tag), "w", encoding="utf-8") as f:
        f.write(txt)
    print(txt)
    # ---- clear again
    for m in ("DONE", "FAILED"):
        p = os.path.join(SB_DATA, m)
        if os.path.exists(p):
            os.remove(p)
    r1.cmd("sbstress clear", timeout=30)
    print("clear:", wait_marker("DONE", 120))
    r1.close()
    r2.close()


if __name__ == "__main__":
    main()
