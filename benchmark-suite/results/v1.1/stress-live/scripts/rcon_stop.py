#!/usr/bin/env python3
"""Send an authenticated RCON 'stop' to paper-stress (server closes while stopping)."""
import os
import sys
import time

sys.path.insert(0, os.path.dirname(os.path.abspath(__file__)))
import rconlib  # noqa: E402

try:
    r = rconlib.Rcon(retries=5, retry_delay=0.5)
    try:
        r.cmd("stop", timeout=5)
    except Exception as e:  # noqa: BLE001
        print("stop: connection ended (%r)" % (e,))
    finally:
        try:
            r.close()
        except Exception:  # noqa: BLE001
            pass
except Exception as e:  # noqa: BLE001
    print("stop: could not connect:", e)
    sys.exit(0)
