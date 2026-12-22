#!/usr/bin/env python3
"""Minimal Source RCON client + Starbeam status parser for the 1.1 Paper stress run.

Used by monitor.py, run_matrix.py and rcon_cli.py.  No third-party dependencies.
"""
import datetime
import os
import re
import socket
import struct
import time

TYPE_AUTH = 3
TYPE_AUTH_RESPONSE = 2
TYPE_EXEC = 2
TYPE_RESPONSE = 0

HOST = "127.0.0.1"
PORT = 25579
PASSWORD = os.environ.get("STARBEAM_RCON_PASSWORD", "")


def _pack(req_id, ptype, body):
    payload = struct.pack("<ii", req_id, ptype) + body.encode("utf-8") + b"\x00\x00"
    return struct.pack("<i", len(payload)) + payload


def _recv_exact(sock, n):
    buf = b""
    while len(buf) < n:
        chunk = sock.recv(n - len(buf))
        if not chunk:
            raise ConnectionError("socket closed")
        buf += chunk
    return buf


def _recv_packet(sock):
    (length,) = struct.unpack("<i", _recv_exact(sock, 4))
    data = _recv_exact(sock, length)
    req_id, ptype = struct.unpack("<ii", data[:8])
    body = data[8:-2].decode("utf-8", errors="replace")
    return req_id, ptype, body


class Rcon:
    def __init__(self, host=HOST, port=PORT, password=PASSWORD, timeout=30.0, retries=20, retry_delay=1.0):
        self.host, self.port, self.password = host, port, password
        self.timeout = timeout
        self._id = 0
        last = None
        for _ in range(retries):
            try:
                self.sock = socket.create_connection((host, port), timeout=5)
                self.sock.settimeout(timeout)
                self.sock.sendall(_pack(1, TYPE_AUTH, password))
                while True:
                    rid, ptype, body = _recv_packet(self.sock)
                    if ptype == TYPE_AUTH_RESPONSE:
                        if rid == -1:
                            raise RuntimeError("RCON auth failed")
                        break
                return
            except Exception as e:  # noqa: BLE001 - retry until the server is ready
                last = e
                time.sleep(retry_delay)
        raise RuntimeError("could not connect to RCON: %r" % (last,))

    def close(self):
        try:
            self.sock.close()
        except Exception:  # noqa: BLE001
            pass

    def cmd(self, command, timeout=None):
        """Send one command; returns response text. Handles multi-packet responses."""
        self._id += 1
        rid = self._id
        self.sock.settimeout(timeout if timeout is not None else self.timeout)
        self.sock.sendall(_pack(rid, TYPE_EXEC, command))
        parts = []
        while True:
            r, ptype, body = _recv_packet(self.sock)
            if r != rid:
                continue
            parts.append(body)
            if len(body) < 4096:
                break
        return "".join(parts)


# ---------------------------------------------------------------- status parsing

RE_RUNTIME = re.compile(
    r"status=([A-Z_]+) epoch=(\d+) policy=(\S+) accepted=(\d+) applied=(\d+) queue=(\d+)/(\d+) "
    r"batches=(\d+) overloads=(\d+) resyncs=(\d+) lastApplyMs=([0-9.]+)")
RE_A = re.compile(r"groups=(\d+) A=(\d+)")
RE_QUIESCENT = re.compile(r"quiescent=(true|false)")
RE_COALESCE = re.compile(
    r"coalesce: windowMs=([0-9.]+) pending=(\d+) peakPending=(\d+) enqueued=(\d+) duplicates=(\d+) "
    r"flushes=(\d+) deferredTicks=(\d+) coalescedSubmits=(\d+) rejectedAttempts=(\d+) retriedKeys=(\d+) "
    r"discarded=(\d+) slowEpisodes=(\d+) maxDeferMs=([0-9.]+) avgDeferMs=([0-9.]+) backlog=(true|false)")
RE_LAST = re.compile(r"lastBatch_v11[^:]*:\s*(.*)$", re.M)
RE_SYNC = re.compile(r"sync: events=(\d+) locations=(\d+) sameClassIgnored=(\d+) toggles=(\d+) batches=(\d+) deferredLocs=(\d+) rejectedBatches=(\d+) quiescent=(true|false)")

STATUS_FIELDS = [
    "status", "accepted", "applied", "queue", "queue_cap", "batches", "overloads", "resyncs", "last_apply_ms",
    "a_count", "groups", "quiescent", "pending", "peak_pending", "enqueued", "duplicates", "flushes",
    "deferred_ticks", "coalesced_submits", "rejected_attempts", "retried_keys", "discarded", "slow_episodes",
    "max_defer_ms", "avg_defer_ms", "backlog", "last_batch",
]


def parse_status(text):
    d = {k: "" for k in STATUS_FIELDS}
    m = RE_RUNTIME.search(text)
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
    m = RE_A.search(text)
    if m:
        d["groups"] = int(m.group(1))
        d["a_count"] = int(m.group(2))
    m = RE_QUIESCENT.search(text)
    if m:
        d["quiescent"] = m.group(1)
    m = RE_COALESCE.search(text)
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
    m = RE_LAST.search(text)
    if m:
        d["last_batch"] = m.group(1).strip()
    return d


def now_iso():
    return datetime.datetime.now().strftime("%Y-%m-%d %H:%M:%S.%f")[:-3]


def status_row(rcon):
    """One sample: returns (ts, parsed dict, raw text)."""
    raw = rcon.cmd("starbeam status")
    return now_iso(), parse_status(raw), raw
