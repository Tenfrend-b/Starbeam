#!/usr/bin/env python3
"""Runtime smoke test for a running Starbeam Fabric dev server (1.20.1 Loom runServer).

Assumes the server was started via `gradle :v1_20_1:runServer` (build.gradle sets
-Dstarbeam.fabric.size=64, -Dstarbeam.fabric.bridgePort=25680, -Dstarbeam.fabric.language=en) and
v1_20_1/run/server.properties has RCON enabled on 25575 with password `starbeam`.

Checks, over the live loopback bridge + RCON:
  1. bridge `status` / `stats` -> shared PlatformService running, region loaded, quiescent
  2. RCON `/starbeam status`, `/starbeam regions`, `/starbeam region info overworld` -> commands registered
  3. RCON `setblock 40 20 40 stone` (far chunk -> the dirty-chunk watcher would need ~1 s; the
     LevelChunk.setBlockState Mixin must catch it within a couple of ticks) -> bridge query shows
     barrier=true, a=false, groupsTouching non-empty.  Latency is reported.
  4. RCON `starbeam set 12 10 12 minecraft:gold_block` -> command edit through PlatformWorldEditor
  5. RCON `starbeam break 12 10 12` -> back to air (a=true, barrier=false)
  6. RCON `starbeam oracle demo on` / `oracle status` / `oracle demo off` -> takeover mode toggles
  7. RCON `starbeam save` / `archivecheck` / `sbm-save` / `sbm-verify` / `sbm-info` -> archives + .sbm
  8. RCON `starbeam perf status`, `glass`, `viz 6 3`, `groups`, `audit` -> feature commands
  9. RCON `stop` -> graceful shutdown (log checked separately for "[starbeam] stopped")

Exit code 0 iff all required checks pass.
"""
import json
import socket
import struct
import sys
import time

BRIDGE = ("127.0.0.1", 25680)
RCON = ("127.0.0.1", 25575)
RCON_PASSWORD = "starbeam"

results = []


def record(name, ok, detail=""):
    results.append((name, bool(ok), detail))
    print(("[PASS] " if ok else "[FAIL] ") + name + (" :: " + detail if detail else ""), flush=True)


def cmd_ok(out):
    """True for a normal shared-command reply (status output legitimately contains 'oracleErrors=0',
    'lastFailure=-' etc., so a bare 'error' substring test is wrong)."""
    if not out:
        return False
    low = out.lower()
    return ("unknown or incomplete command" not in low and "[starbeam] error" not in low
            and "error:" not in low and "usage:" not in low)


def bridge(cmd, timeout=5.0):
    with socket.create_connection(BRIDGE, timeout=timeout) as s:
        s.settimeout(timeout)
        s.sendall((cmd + "\n").encode("utf-8"))
        buf = b""
        while not buf.endswith(b"\n"):
            chunk = s.recv(65536)
            if not chunk:
                break
            buf += chunk
    return json.loads(buf.decode("utf-8").strip())


def _recv_exact(s, n):
    data = b""
    while len(data) < n:
        chunk = s.recv(n - len(data))
        if not chunk:
            raise EOFError("rcon eof")
        data += chunk
    return data


def _rcon_packet(pid, ptype, body):
    b = body.encode("utf-8")
    return struct.pack("<ii", 4 + 4 + len(b) + 2, pid) + struct.pack("<i", ptype) + b + b"\x00\x00"


def _rcon_read(s, timeout=5.0):
    s.settimeout(timeout)
    (ln,) = struct.unpack("<i", _recv_exact(s, 4))
    data = _recv_exact(s, ln)
    pid, ptype = struct.unpack("<ii", data[:8])
    return pid, ptype, data[8:-2].decode("utf-8", "replace")


def rcon(cmd, timeout=20.0):
    with socket.create_connection(RCON, timeout=timeout) as s:
        s.sendall(_rcon_packet(1, 3, RCON_PASSWORD))
        # Minecraft 1.20.1 answers a successful auth with ONE packet: id=1, type=2 (empty body).
        # (A wrong password yields id=-1.) Do not wait for a second type-0 packet.
        pid, ptype, _ = _rcon_read(s, timeout)
        if pid != 1:
            raise RuntimeError("rcon auth failed")
        s.sendall(_rcon_packet(2, 2, cmd))
        out = []
        deadline = time.time() + timeout
        s.settimeout(0.6)
        while time.time() < deadline:
            try:
                (ln,) = struct.unpack("<i", _recv_exact(s, 4))
                data = _recv_exact(s, ln)
                ppid, ptype2 = struct.unpack("<ii", data[:8])
                out.append(data[8:-2].decode("utf-8", "replace"))
                if ppid != 2:
                    break
                s.settimeout(0.25)  # stop after the tail of a multi-packet reply
            except (socket.timeout, EOFError):
                break
        return "\n".join(out).strip()


def wait_for(fn, timeout=15.0, interval=0.1):
    end = time.time() + timeout
    last = None
    while time.time() < end:
        try:
            last = fn()
            if last:
                return last
        except Exception as e:  # noqa: BLE001 - polling
            last = None
        time.sleep(interval)
    return None


def main():
    # 1. bridge up and region loaded / quiescent
    st = wait_for(lambda: bridge("status") if bridge("status").get("ok") else None, timeout=20.0, interval=0.5)
    if st is None:
        record("bridge status", False, "bridge not reachable / not ok")
        return 1
    record("bridge status", st.get("ok") is True, json.dumps(st)[:240])

    stats = bridge("stats")
    record("bridge stats", stats.get("ok") is True, str(stats.get("stats", ""))[:260])

    q0 = bridge("query 10 10 10")
    record("baseline query world (10,10,10)", q0.get("ok") is True and q0.get("verdict") in ("SEALED", "OPEN"),
           f"verdict={q0.get('verdict')} a={q0.get('a')} barrier={q0.get('barrier')} group={q0.get('groupId')} size={q0.get('groupSize')} reason={q0.get('reason')}")

    # 2. commands are registered (RCON runs the real Brigadier /starbeam command)
    for cmd in ("starbeam status", "starbeam regions", "starbeam region info overworld"):
        out = rcon(cmd)
        record(f"RCON /{cmd}", cmd_ok(out), out.replace("\n", " | ")[:300])

    # 3. Mixin coverage: RCON setblock in a far chunk (40,20,40 -> chunk 2,2; watcher cursor would
    #    need ~11 ticks). Measure how fast the bridge query flips to barrier.
    rcon("setblock 40 20 40 minecraft:stone")
    t0 = time.time()
    placed = None
    while time.time() - t0 < 6.0:
        q = bridge("query 40 20 40")
        if q.get("ok") and q.get("barrier") is True and q.get("a") is False:
            placed = q
            break
        time.sleep(0.03)
    latency_ms = int((time.time() - t0) * 1000)
    record("setblock -> notification -> barrier (Mixin path)", placed is not None,
           (f"latencyMs={latency_ms} verdict={placed.get('verdict')} a={placed.get('a')} barrier={placed.get('barrier')} " if placed else "timed out; ")
           + f"groupsTouching={placed.get('groupsTouching') if placed else None} reason={placed.get('reason') if placed else None}")

    rcon("setblock 40 20 40 minecraft:air")
    t0 = time.time()
    back = None
    while time.time() - t0 < 6.0:
        q = bridge("query 40 20 40")
        # In an empty (void/flat) region every air cell is OPEN / NOT_STAR_CLOSED: a=False, barrier=False.
        if q.get("ok") and q.get("barrier") is False and q.get("verdict") in ("OPEN", "SEALED"):
            back = q
            break
        time.sleep(0.03)
    record("setblock air -> passable again", back is not None,
           (f"latencyMs={int((time.time() - t0) * 1000)} verdict={back.get('verdict')} a={back.get('a')} barrier={back.get('barrier')} reason={back.get('reason')}" if back else "timed out"))

    # 4/5. command edits through PlatformWorldEditor
    out = rcon("starbeam set 12 10 12 minecraft:gold_block")
    record("RCON /starbeam set (PlatformWorldEditor)", "minecraft:gold_block at 12,10,12" in out and cmd_ok(out), out.replace("\n", " | ")[:220])
    q = wait_for(lambda: bridge("query 12 10 12") if bridge("query 12 10 12").get("barrier") is True else None, timeout=6.0, interval=0.05)
    record("set block visible in query", q is not None, f"barrier={q.get('barrier') if q else None} a={q.get('a') if q else None}")

    out = rcon("starbeam break 12 10 12")
    record("RCON /starbeam break", "break at 12,10,12" in out.lower(), out.replace("\n", " | ")[:220])
    q = wait_for(lambda: bridge("query 12 10 12") if (bridge("query 12 10 12").get("barrier") is False and bridge("query 12 10 12").get("verdict") in ("OPEN", "SEALED")) else None, timeout=6.0, interval=0.05)
    record("break visible in query (barrier=false, fresh)", q is not None, f"a={q.get('a') if q else None} barrier={q.get('barrier') if q else None} verdict={q.get('verdict') if q else None}")

    # 6. takeover oracle demo on/off -> RESYNCING/PENDING then fresh again
    out = rcon("starbeam oracle demo on")
    record("RCON /starbeam oracle demo on", "demo oracle ON" in out or "ON" in out, out.replace("\n", " | ")[:220])
    time.sleep(0.8)
    ostr = rcon("starbeam oracle status")
    record("takeover oracle active (oracle status takeover=ACTIVE)", "takeover=ACTIVE" in ostr, ostr.replace("\n", " | ")[:240])
    st = bridge("status")
    record("status after takeover rescan", st.get("ok") is True, json.dumps(st)[:240])
    q = wait_for(lambda: bridge("query 10 10 10") if bridge("query 10 10 10").get("verdict") in ("SEALED", "OPEN") else None, timeout=10.0, interval=0.2)
    record("fresh query after takeover rescan", q is not None, f"verdict={q.get('verdict') if q else None} revision={q.get('revision') if q else None} epoch={q.get('epoch') if q else None}")
    out = rcon("starbeam oracle demo off")
    record("RCON /starbeam oracle demo off", bool(out), out.replace("\n", " | ")[:220])
    q = wait_for(lambda: bridge("query 10 10 10") if bridge("query 10 10 10").get("verdict") in ("SEALED", "OPEN") else None, timeout=10.0, interval=0.2)
    record("fresh query after oracle off", q is not None, f"verdict={q.get('verdict') if q else None}")

    # 7. archives + SBM
    for cmd, needle in (
        ("starbeam save", "save"),
        ("starbeam archivecheck", "archive"),
        ("starbeam sbm-save", "sbm"),
        ("starbeam sbm-verify", "sbm"),
        ("starbeam sbm-info", "sbm"),
    ):
        out = rcon(cmd)
        record(f"RCON /{cmd}", cmd_ok(out), out.replace("\n", " | ")[:240])

    # 8. perf / glass / viz / groups / audit
    for cmd in ("starbeam perf status", "starbeam glass", "starbeam viz 6 3", "starbeam groups", "starbeam audit"):
        out = rcon(cmd)
        record(f"RCON /{cmd}", cmd_ok(out), out.replace("\n", " | ")[:260])

    time.sleep(1.0)
    st2 = bridge("status")
    record("status after feature sweep", st2.get("ok") is True, json.dumps(st2)[:240])

    # 9. graceful stop through RCON (server saves and exits; checked in the server log afterwards)
    try:
        rcon("stop", timeout=3.0)
        record("RCON stop sent", True, "")
    except Exception as e:  # noqa: BLE001
        record("RCON stop sent", False, str(e))

    failed = [r for r in results if not r[1]]
    print(f"\nRESULT: {len(results) - len(failed)} passed, {len(failed)} failed")
    return 1 if failed else 0


if __name__ == "__main__":
    sys.exit(main())
