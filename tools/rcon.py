"""Tiny Source RCON client used for local admin/testing commands.

Credentials are NOT stored in the repository. Configure via environment variables:
    STARBEAM_RCON_HOST      (default 127.0.0.1)
    STARBEAM_RCON_PORT      (default 25575)
    STARBEAM_RCON_PASSWORD  (required; the server's rcon.password)
Example:
    $env:STARBEAM_RCON_PASSWORD='...'; python tools/rcon.py "starbeam regions" "starbeam perf report"
"""
import os
import socket
import struct
import sys
import time

HOST = os.environ.get('STARBEAM_RCON_HOST', '127.0.0.1')
PORT = int(os.environ.get('STARBEAM_RCON_PORT', '25575'))
PASS = os.environ.get('STARBEAM_RCON_PASSWORD', '')


def send(sock, ident, typ, payload):
    body = struct.pack('<ii', ident, typ) + payload.encode('utf-8') + b'\x00\x00'
    sock.sendall(struct.pack('<i', len(body)) + body)


def recv(sock):
    raw = sock.recv(4)
    if len(raw) < 4:
        return None
    n = struct.unpack('<i', raw)[0]
    data = b''
    while len(data) < n:
        chunk = sock.recv(n - len(data))
        if not chunk:
            break
        data += chunk
    ident, typ = struct.unpack('<ii', data[:8])
    return ident, typ, data[8:-2].decode('utf-8', 'replace')


def main():
    if not PASS:
        print('STARBEAM_RCON_PASSWORD is not set', file=sys.stderr)
        return 2
    s = socket.create_connection((HOST, PORT), timeout=10)
    send(s, 1, 3, PASS)
    r = recv(s)
    if not r or r[0] != 1:
        print('auth failed', r)
        return 2
    for cmd in sys.argv[1:]:
        send(s, 2, 2, cmd)
        r = recv(s)
        if r:
            print(r[2])
        time.sleep(0.05)
    s.close()
    return 0


if __name__ == '__main__':
    sys.exit(main())
