#!/usr/bin/env python3
"""Final-B verification: /starbeam auditdeep immediate ack + async result logged, while a second
RCON connection polls /starbeam status every 50 ms.  Expectation: ack non-empty and fast, all
status calls <50 ms (no 2 s / 11 s lock waits), no watchdog warnings, console log gets
`auditDeep: verify=OK partitionVsBfsOracle=MATCH`.

Also sends the command the way a normal RCON client does (not the plugin proxy) so that the
ack + late result packet behaviour is observed directly.
"""
import os
import re
import sys
import threading
import time

sys.path.insert(0, os.path.dirname(os.path.abspath(__file__)))
import rconlib

HERE = os.path.dirname(os.path.abspath(__file__))
RESULTS = os.path.abspath(os.path.join(HERE, ".."))
BENCH = os.path.abspath(os.path.join(RESULTS, "..", "..", ".."))
SB_DATA = os.path.join(BENCH, "servers", "paper-stress", "plugins", "SBStress")
CSV = os.path.join(RESULTS, "csv")
LOG = os.path.join(RESULTS, "logs", "server-console-final-B.log")


def wait_marker(name, timeout):
    t0 = time.time()
    p = os.path.join(SB_DATA, name)
    while time.time() - t0 < timeout:
        if os.path.exists(p):
            return open(p, encoding="utf-8").read().strip()
        time.sleep(0.2)
    return None


def main():
    r1 = rconlib.Rcon()
    r2 = rconlib.Rcon()
    # ---- build SEALED shell200 (kbatch leaves A=7,762,392 SEALED)
    for m in ("DONE", "FAILED"):
        p = os.path.join(SB_DATA, m)
        if os.path.exists(p):
            os.remove(p)
    t0 = time.time()
    r1.cmd("sbstress kbatch shell200 256 1", timeout=30)
    mk = wait_marker("DONE", 180)
    setup_s = time.time() - t0
    for m in ("DONE", "FAILED"):
        p = os.path.join(SB_DATA, m)
        if os.path.exists(p):
            os.remove(p)
    log_before = open(LOG, encoding="utf-8", errors="replace").read()
    recs = []
    stop = threading.Event()
    start_wall = time.time()

    def poll():
        while not stop.is_set():
            t = time.time()
            try:
                raw = r2.cmd("starbeam status")
                dt = (time.time() - t) * 1000.0
                d = rconlib.parse_status(raw)
                recs.append({"ts": rconlib.now_iso(), "wall_ms": round((time.time() - start_wall) * 1000.0, 1),
                             "call_ms": round(dt, 2), "status": d["status"], "accepted": d["accepted"],
                             "applied": d["applied"], "queue": d["queue"], "pending": d["pending"],
                             "quiescent": d["quiescent"], "a_count": d["a_count"], "groups": d["groups"]})
            except Exception as e:  # noqa: BLE001
                recs.append({"ts": rconlib.now_iso(), "call_ms": -1, "status": "ERR:" + repr(e)[:60]})
            time.sleep(0.05)

    th = threading.Thread(target=poll, daemon=True)
    th.start()
    time.sleep(0.4)
    # ---- send auditdeep (normal RCON); read immediate ack + any late packet(s)
    t_ack = time.time()
    ack = ""
    ack_ms = -1.0
    try:
        ack = r1.cmd("starbeam auditdeep", timeout=30)
        ack_ms = (time.time() - t_ack) * 1000.0
    except Exception as e:  # noqa: BLE001
        ack = "EXC: %r" % (e,)
    late = []
    result_s = None
    deadline = time.time() + 80
    found = None
    while time.time() < deadline:
        # late RCON packet(s)?
        try:
            r1.sock.settimeout(0.2)
            rid, ptype, body = rconlib._recv_packet(r1.sock)
            late.append({"t": round(time.time() - t_ack, 3), "body": body})
        except Exception:  # noqa: BLE001
            pass
        # console log result?
        txt = open(LOG, encoding="utf-8", errors="replace").read()
        new = txt[len(log_before):]
        m = re.search(r"auditDeep:.*", new)
        if m:
            found = m.group(0)
            result_s = time.time() - t_ack
            break
        time.sleep(0.1)
    time.sleep(0.2)
    stop.set()
    th.join(timeout=5)
    calls = sorted(x["call_ms"] for x in recs if x.get("call_ms", -1) >= 0)
    # save status-probe csv
    with open(os.path.join(CSV, "auditdeep-status-probe-B.csv"), "w", newline="", encoding="utf-8") as f:
        import csv as _csv
        w = _csv.DictWriter(f, fieldnames=["ts", "wall_ms", "call_ms", "status", "accepted", "applied",
                                           "queue", "pending", "quiescent", "a_count", "groups"])
        w.writeheader()
        for x in recs:
            w.writerow(x)
    txt_log = open(LOG, encoding="utf-8", errors="replace").read()
    n_warn = len(re.findall(r"has not responded|Can't keep up", txt_log))
    lines = []
    lines.append("setup kbatch shell200 256 1: %.1fs" % setup_s)
    lines.append("auditdeep immediate ack: %r (%.1f ms)" % (ack[:200], ack_ms))
    lines.append("late RCON packets: %r" % (late[:4],))
    lines.append("console log result: %r after %.2fs" % (found, result_s if result_s is not None else -1))
    lines.append("status polls during audit: n=%d" % len(calls))
    if calls:
        lines.append("status call_ms: min=%.1f p50=%.1f p95=%.1f max=%.1f; >30ms=%d >50ms=%d >100ms=%d" % (
            calls[0], calls[len(calls) // 2], calls[min(len(calls) - 1, int(len(calls) * .95))], calls[-1],
            sum(1 for x in calls if x > 30), sum(1 for x in calls if x > 50), sum(1 for x in calls if x > 100)))
    lines.append("watchdog/Can't-keep-up occurrences in B log so far: %d" % n_warn)
    lines.append("status sample during audit: %r" % (recs[len(recs) // 2] if recs else None,))
    out = "\n".join(lines) + "\n"
    open(os.path.join(RESULTS, "auditdeep-status-probe-B.txt"), "w", encoding="utf-8").write(out)
    print(out)
    # ---- clear (clean timing; no audit running now)
    t0 = time.time()
    r1.cmd("sbstress clear", timeout=30)
    mk = wait_marker("DONE", 120)
    print("clear:", mk, "%.1fs" % (time.time() - t0))
    if os.path.exists(os.path.join(SB_DATA, "clear.txt")):
        open(os.path.join(CSV, "clear-after-probe-B.txt"), "w", encoding="utf-8").write(
            open(os.path.join(SB_DATA, "clear.txt"), encoding="utf-8").read())
    r1.close()
    r2.close()


if __name__ == "__main__":
    main()
