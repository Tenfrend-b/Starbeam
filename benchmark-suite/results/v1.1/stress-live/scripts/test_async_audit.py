#!/usr/bin/env python3
"""Test how the async /starbeam auditdeep responds over RCON (first packet + late packets)."""
import os
import sys
import time

sys.path.insert(0, os.path.dirname(os.path.abspath(__file__)))
import rconlib

r = rconlib.Rcon()
t0 = time.time()
out = r.cmd("starbeam auditdeep", timeout=15)
print("first response in %.2fs: %r" % (time.time() - t0, out[:300]))
for i in range(40):
    try:
        r.sock.settimeout(1.0)
        rid, ptype, body = rconlib._recv_packet(r.sock)
        print("late packet at %.2fs id=%s type=%s body=%r" % (time.time() - t0, rid, ptype, body[:400]))
        if "audit" in body.lower():
            break
    except Exception:  # noqa: BLE001
        pass
r.close()
