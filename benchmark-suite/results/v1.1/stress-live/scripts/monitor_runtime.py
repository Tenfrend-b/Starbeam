#!/usr/bin/env python3
"""Poll /starbeam runtime (NOT /starbeam status) over RCON and write a CSV timeline.

Why: on the final engine SealEngine.statsLine() is `synchronized` on the engine; the worker
holds that monitor during a heavy applyChanges.  /starbeam status calls statsLine() on the
main server thread, so polling it during a long shell200 batch blocks the main thread until
the apply finishes (>=10 s -> Paper watchdog early-warning thread dumps).  /starbeam runtime
prints only runtime + syncRegions + coalesce stats, which do not take the engine monitor.

Columns: accepted/applied/queue/batches/overloads/resyncs/lastApplyMs + coalesce pending...
plus call_ms = RCON round-trip time (shows the command itself is non-blocking).
"""
import argparse
import csv
import os
import re
import sys
import time

import rconlib

RE_RT = re.compile(
    r"runtime: status=([A-Z_]+) epoch=(\d+) policy=(\S+) accepted=(\d+) applied=(\d+) queue=(\d+)/(\d+) "
    r"batches=(\d+) overloads=(\d+) resyncs=(\d+) lastApplyMs=([0-9.]+)")
RE_SYNC = re.compile(
    r"syncRegions: busyRegions=(\d+) bench=(\w+)\[status=([A-Z_]+),accepted=(\d+),applied=(\d+),queue=(\d+)/(\d+)\]")
RE_COAL = re.compile(
    r"coalesce: windowMs=([0-9.]+) pending=(\d+) peakPending=(\d+) enqueued=(\d+) duplicates=(\d+) "
    r"flushes=(\d+) deferredTicks=(\d+) coalescedSubmits=(\d+) rejectedAttempts=(\d+) retriedKeys=(\d+) "
    r"discarded=(\d+) slowEpisodes=(\d+) maxDeferMs=([0-9.]+) avgDeferMs=([0-9.]+) backlog=(true|false)")

FIELDS = ["ts", "epoch_ms", "call_ms", "status", "accepted", "applied", "queue", "queue_cap", "batches",
          "overloads", "resyncs", "last_apply_ms", "busy_regions", "quiescent", "state",
          "pending", "peak_pending", "enqueued", "duplicates", "flushes", "deferred_ticks",
          "coalesced_submits", "rejected_attempts", "retried_keys", "discarded", "slow_episodes",
          "max_defer_ms", "avg_defer_ms", "backlog"]


def parse(text):
    d = {k: "" for k in FIELDS}
    m = RE_RT.search(text)
    if m:
        d["status"] = m.group(1)
        d["accepted"] = int(m.group(4))
        d["applied"] = int(m.group(5))
        d["queue"] = int(m.group(6))
        d["queue_cap"] = int(m.group(7))
        d["batches"] = int(m.group(8))
        d["overloads"] = int(m.group(9))
        d["resyncs"] = int(m.group(10))
        d["last_apply_ms"] = float(m.group(11))
    m = RE_SYNC.search(text)
    if m:
        d["busy_regions"] = int(m.group(1))
        d["state"] = m.group(2)
        d["quiescent"] = "true" if d["state"] == "quiescent" else "false"
    m = RE_COAL.search(text)
    if m:
        d["pending"] = int(m.group(2))
        d["peak_pending"] = int(m.group(3))
        d["enqueued"] = int(m.group(4))
        d["duplicates"] = int(m.group(5))
        d["flushes"] = int(m.group(6))
        d["deferred_ticks"] = int(m.group(7))
        d["coalesced_submits"] = int(m.group(8))
        d["rejected_attempts"] = int(m.group(9))
        d["retried_keys"] = int(m.group(10))
        d["discarded"] = int(m.group(11))
        d["slow_episodes"] = int(m.group(12))
        d["max_defer_ms"] = float(m.group(13))
        d["avg_defer_ms"] = float(m.group(14))
        d["backlog"] = m.group(15)
    return d


def main():
    ap = argparse.ArgumentParser()
    ap.add_argument("--out", required=True)
    ap.add_argument("--interval", type=float, default=0.1)
    ap.add_argument("--duration", type=float, default=900.0)
    ap.add_argument("--stop-file", default=None)
    ap.add_argument("--port", type=int, default=rconlib.PORT)
    ap.add_argument("--log", default=None, help="append raw responses here (for debugging)")
    a = ap.parse_args()
    r = rconlib.Rcon(port=a.port)
    start = time.time()
    n = 0
    f = open(a.out, "w", newline="", encoding="utf-8")
    w = csv.DictWriter(f, fieldnames=FIELDS)
    w.writeheader()
    f.flush()
    logf = open(a.log, "a", encoding="utf-8") if a.log else None
    try:
        while time.time() - start < a.duration:
            if a.stop_file and os.path.exists(a.stop_file):
                break
            t0 = time.time()
            try:
                raw = r.cmd("starbeam runtime")
                call_ms = (time.time() - t0) * 1000.0
                d = parse(raw)
                d["ts"] = rconlib.now_iso()
                d["epoch_ms"] = int(time.time() * 1000)
                d["call_ms"] = round(call_ms, 2)
                w.writerow(d)
                n += 1
                if n % 10 == 0:
                    f.flush()
                if logf and call_ms > 500:
                    logf.write("[%s] slow runtime call %.1f ms\n" % (d["ts"], call_ms))
                    logf.flush()
            except Exception as e:  # noqa: BLE001
                try:
                    r.close()
                except Exception:  # noqa: BLE001
                    pass
                time.sleep(0.3)
                try:
                    r = rconlib.Rcon(port=a.port, retries=3, retry_delay=0.5)
                except Exception as e2:  # noqa: BLE001
                    print("monitor reconnect failed:", e2, file=sys.stderr)
            dt = time.time() - t0
            if dt < a.interval:
                time.sleep(a.interval - dt)
    finally:
        f.flush()
        f.close()
        r.close()
        if logf:
            logf.close()
    print("runtime monitor wrote %d samples to %s" % (n, a.out))


if __name__ == "__main__":
    main()
