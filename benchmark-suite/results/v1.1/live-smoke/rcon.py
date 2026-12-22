#!/usr/bin/env python3
"""Minimal Source RCON client for the Starbeam Paper live smoke test.

Usage: python rcon.py [--host 127.0.0.1] [--port 25578] [--password ...] [--log FILE] [--gap MS] CMD [CMD ...]
Each CMD is sent as one RCON command; output is printed and appended to --log with a timestamp.
"""
import argparse
import datetime
import os
import socket
import struct
import sys
import time

TYPE_AUTH = 3
TYPE_AUTH_RESPONSE = 2
TYPE_EXEC = 2
TYPE_RESPONSE = 0


def pack(req_id, ptype, body):
    payload = struct.pack("<ii", req_id, ptype) + body.encode("utf-8") + b"\x00\x00"
    return struct.pack("<i", len(payload)) + payload


def recv_exact(sock, n):
    buf = b""
    while len(buf) < n:
        chunk = sock.recv(n - len(buf))
        if not chunk:
            raise ConnectionError("socket closed")
        buf += chunk
    return buf


def recv_packet(sock):
    (length,) = struct.unpack("<i", recv_exact(sock, 4))
    data = recv_exact(sock, length)
    req_id, ptype = struct.unpack("<ii", data[:8])
    body = data[8:-2].decode("utf-8", errors="replace")
    return req_id, ptype, body


def main():
    ap = argparse.ArgumentParser()
    ap.add_argument("--host", default="127.0.0.1")
    ap.add_argument("--port", type=int, default=25578)
    ap.add_argument("--password", default=os.environ.get("STARBEAM_RCON_PASSWORD", ""))
    ap.add_argument("--log", default=None)
    ap.add_argument("--gap", type=int, default=0, help="milliseconds to sleep between commands")
    ap.add_argument("--timeout", type=float, default=120.0)
    ap.add_argument("commands", nargs="+")
    a = ap.parse_args()

    logf = open(a.log, "a", encoding="utf-8") if a.log else None
    sock = socket.create_connection((a.host, a.port), timeout=10)
    sock.settimeout(a.timeout)
    try:
        sock.sendall(pack(1, TYPE_AUTH, a.password))
        while True:
            rid, ptype, body = recv_packet(sock)
            if ptype == TYPE_AUTH_RESPONSE:
                if rid == -1:
                    print("RCON auth failed", file=sys.stderr)
                    sys.exit(2)
                break
        for i, cmd in enumerate(a.commands):
            ts = datetime.datetime.now().strftime("%H:%M:%S")
            sock.sendall(pack(10 + i, TYPE_EXEC, cmd))
            parts = []
            while True:
                rid, ptype, body = recv_packet(sock)
                if rid != 10 + i:
                    continue
                parts.append(body)
                # Source RCON: a response shorter than 4096 bytes is the final packet.
                if len(body) < 4096:
                    break
            out = "".join(parts)
            header = ">>> [%s] %s" % (ts, cmd)
            print(header)
            print(out)
            if logf:
                logf.write(header + "\n" + out + ("\n" if not out.endswith("\n") else "") + "\n")
                logf.flush()
            if a.gap and i < len(a.commands) - 1:
                time.sleep(a.gap / 1000.0)
    finally:
        sock.close()
        if logf:
            logf.close()


if __name__ == "__main__":
    main()
