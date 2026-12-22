#!/usr/bin/env python3
"""Poll /starbeam status over RCON at a fixed interval and write a CSV timeline.

Stop when --stop-file appears or --duration seconds elapse.  Reconnects on RCON errors.
"""
import argparse
import csv
import os
import sys
import time

import rconlib

FIELDS = ["ts", "epoch_ms"] + rconlib.STATUS_FIELDS


def main():
    ap = argparse.ArgumentParser()
    ap.add_argument("--out", required=True)
    ap.add_argument("--interval", type=float, default=0.1)
    ap.add_argument("--duration", type=float, default=600.0)
    ap.add_argument("--stop-file", default=None)
    ap.add_argument("--port", type=int, default=rconlib.PORT)
    a = ap.parse_args()
    r = rconlib.Rcon(port=a.port)
    start = time.time()
    n = 0
    f = open(a.out, "w", newline="", encoding="utf-8")
    w = csv.DictWriter(f, fieldnames=FIELDS)
    w.writeheader()
    f.flush()
    try:
        while time.time() - start < a.duration:
            if a.stop_file and os.path.exists(a.stop_file):
                break
            t0 = time.time()
            try:
                ts, d, _raw = rconlib.status_row(r)
                row = {"ts": ts, "epoch_ms": int(time.time() * 1000)}
                row.update(d)
                w.writerow(row)
                n += 1
                if n % 10 == 0:
                    f.flush()
            except Exception as e:  # noqa: BLE001
                try:
                    r.close()
                except Exception:  # noqa: BLE001
                    pass
                time.sleep(0.5)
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
    print("monitor wrote %d samples to %s" % (n, a.out))


if __name__ == "__main__":
    main()
