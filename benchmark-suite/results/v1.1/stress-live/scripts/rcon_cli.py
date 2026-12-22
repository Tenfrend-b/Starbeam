#!/usr/bin/env python3
"""Send RCON commands to the paper-stress server and print/log responses.

Usage: python rcon_cli.py [--port 25579] [--log FILE] CMD [CMD ...]
"""
import argparse
import sys

import rconlib


def main():
    ap = argparse.ArgumentParser()
    ap.add_argument("--port", type=int, default=rconlib.PORT)
    ap.add_argument("--log", default=None)
    ap.add_argument("commands", nargs="+")
    a = ap.parse_args()
    r = rconlib.Rcon(port=a.port)
    logf = open(a.log, "a", encoding="utf-8") if a.log else None
    try:
        for cmd in a.commands:
            out = r.cmd(cmd)
            header = ">>> [%s] %s" % (rconlib.now_iso(), cmd)
            print(header)
            print(out)
            if logf:
                logf.write(header + "\n" + out + ("\n" if not out.endswith("\n") else "") + "\n")
                logf.flush()
    finally:
        r.close()
        if logf:
            logf.close()


if __name__ == "__main__":
    sys.exit(main())
