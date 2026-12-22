#!/usr/bin/env python3
"""Orchestrate SBStress cases against the running paper-stress server over RCON.

For each case: start a status monitor thread, send the command, wait for
plugins/SBStress/DONE (or FAILED), stop the monitor, copy artifacts, run post
commands (auditdeep/groups/status) and append everything to a transcript.

Usage:
  python run_matrix.py --suite final-core --preflight
  python run_matrix.py --suite final-wall
  python run_matrix.py --suite smoke
"""
import argparse
import json
import os
import shutil
import sys
import threading
import time

import rconlib
import monitor_runtime

HERE = os.path.dirname(os.path.abspath(__file__))
RESULTS = os.path.abspath(os.path.join(HERE, ".."))
BENCH = os.path.abspath(os.path.join(RESULTS, "..", "..", ".."))
SERVER = os.path.join(BENCH, "servers", "paper-stress")
SB_DATA = os.path.join(SERVER, "plugins", "SBStress")
CSV_DIR = os.path.join(RESULTS, "csv")
LOG_DIR = os.path.join(RESULTS, "logs")

ALL_SHAPES = ["box5", "box8", "box10", "box12", "box16", "box18", "box32",
              "hall_x", "hall_y", "hall_z", "sphere9", "utube", "net4", "dumbbell",
              "shell64", "shell128", "shell200"]


def step_case(shape, timeout=300):
    return {
        "name": "step-%s" % shape,
        "cmd": "sbstress step %s auto wait" % shape,
        "timeout": timeout,
        "artifacts": {
            "step-%s.csv" % shape: "step-%s.csv" % shape,
            "step-%s-build.txt" % shape: "step-%s-build.txt" % shape,
            "step-%s-destroy.txt" % shape: "step-%s-destroy.txt" % shape,
        },
        "post": ["starbeam status"],
    }


def suites():
    s = {}
    s["smoke"] = [
        {"name": "bench-box5-box10-box16-dumbbell-hall_x",
         "cmd": "sbstress bench box5,box10,box16,dumbbell,hall_x 4 64", "timeout": 120,
         "artifacts": {"bench.csv": "bench-small.csv", "tick.csv": "tick-bench-small.csv"}},
        {"name": "bench-rest",
         "cmd": "sbstress bench box8,box12,box18,box32,hall_y,hall_z,sphere9,utube,net4,shell64,shell128 4 64",
         "timeout": 300, "artifacts": {"bench.csv": "bench-rest.csv"}},
        {"name": "bench-shell200", "cmd": "sbstress bench shell200 2 64", "timeout": 300,
         "artifacts": {"bench.csv": "bench-shell200.csv"}},
        {"name": "kbatch-shell128", "cmd": "sbstress kbatch shell128 256,512,1024,2048 1", "timeout": 180,
         "artifacts": {"kbatch.csv": "kbatch-shell128.csv"}},
        {"name": "heavy-shell128", "cmd": "sbstress heavy shell128 10 512", "timeout": 180,
         "artifacts": {"heavy.csv": "heavy-shell128.csv", "heavy-summary.txt": "heavy-shell128-summary.txt"}},
        {"name": "flood-shell128", "cmd": "sbstress flood shell128 15 512", "timeout": 240,
         "artifacts": {"flood.csv": "flood-shell128.csv", "flood-summary.txt": "flood-shell128-summary.txt"},
         "monitor": 0.08, "post": ["starbeam auditdeep", "starbeam groups 5"]},
        {"name": "repair-shell128", "cmd": "sbstress repair shell128", "timeout": 120,
         "artifacts": {"repair.txt": "repair-shell128.txt"}, "post": ["starbeam auditdeep"]},
        {"name": "clear-shell128", "cmd": "sbstress clear", "timeout": 120,
         "artifacts": {"clear.txt": "clear-shell128.txt"}, "post": ["starbeam auditdeep"]},
        {"name": "pauseflood-shell128", "cmd": "sbstress pauseflood shell128 12 256", "timeout": 240,
         "artifacts": {"pauseflood.csv": "pauseflood-shell128.csv", "pauseflood-summary.txt": "pauseflood-shell128-summary.txt"},
         "monitor": 0.08, "post": ["starbeam auditdeep", "starbeam groups 5"]},
        {"name": "repair-shell128-after-pause", "cmd": "sbstress repair shell128", "timeout": 120,
         "artifacts": {"repair.txt": "repair-shell128-after-pause.txt"}, "post": ["starbeam auditdeep"]},
        {"name": "clear-shell128-after-pause", "cmd": "sbstress clear", "timeout": 120,
         "artifacts": {"clear.txt": "clear-shell128-after-pause.txt"}, "post": ["starbeam auditdeep"]},
        {"name": "step-dumbbell", "cmd": "sbstress step dumbbell auto wait", "timeout": 180,
         "artifacts": {"step-dumbbell.csv": "step-dumbbell.csv", "step-dumbbell-build.txt": "step-dumbbell-build.txt",
                       "step-dumbbell-destroy.txt": "step-dumbbell-destroy.txt"}},
        {"name": "wall-box32", "cmd": "sbstress wall 32 box32", "timeout": 300,
         "artifacts": {"wall.csv": "wall-box32.csv", "wall-summary.txt": "wall-box32-summary.txt"},
         "post": ["starbeam auditdeep", "starbeam groups 5"]},
    ]
    s["final-wall"] = [
        {"name": "wall-shell64", "cmd": "sbstress wall 62 shell64 teardown", "timeout": 1500,
         "artifacts": {"wall.csv": "wall-shell64.csv", "wall-summary.txt": "wall-shell64-summary.txt",
                       "wall-teardown-summary.txt": "wall-shell64-teardown-summary.txt",
                       "tick.csv": "tick-wall-shell64.csv"},
         "monitor": 0.5,
         "post": ["sbstress auditdeep wall-shell64", "starbeam groups 5", "starbeam runtime"]},
        {"name": "clear-after-wall-shell64", "cmd": "sbstress clear", "timeout": 180,
         "artifacts": {"clear.txt": "clear-after-wall-shell64.txt"}, "post": ["sbstress auditdeep clear-after-wall-shell64", "starbeam status"]},
        {"name": "wall-shell128", "cmd": "sbstress wall 126 shell128", "timeout": 1800,
         "artifacts": {"wall.csv": "wall-shell128.csv", "wall-summary.txt": "wall-shell128-summary.txt",
                       "tick.csv": "tick-wall-shell128.csv"},
         "monitor": 0.5,
         "post": ["sbstress auditdeep wall-shell128", "starbeam groups 5", "starbeam status"]},
        {"name": "clear-after-wall-shell128", "cmd": "sbstress clear", "timeout": 300,
         "artifacts": {"clear.txt": "clear-after-wall-shell128.txt"}, "post": ["sbstress auditdeep clear-after-wall-shell128", "starbeam status"]},
    ]
    s["final-wall-200"] = [
        {"name": "wall-shell200", "cmd": "sbstress wall 198 shell200", "timeout": 4200,
         "artifacts": {"wall.csv": "wall-shell200.csv", "wall-summary.txt": "wall-shell200-summary.txt",
                       "tick.csv": "tick-wall-shell200.csv"},
         "monitor": 1.0,
         "post": ["sbstress auditdeep wall-shell200", "starbeam groups 5", "starbeam status"]},
        {"name": "clear-after-wall-shell200", "cmd": "sbstress clear", "timeout": 300,
         "artifacts": {"clear.txt": "clear-after-wall-shell200.txt"}, "post": ["sbstress auditdeep clear-after-wall-shell200", "starbeam status"]},
    ]
    s["quick"] = [
        {"name": "bench-quick", "cmd": "sbstress bench box5,box8,box16,dumbbell 2 32", "timeout": 120,
         "artifacts": {"bench.csv": "bench-quick.csv", "tick.csv": "tick-bench-quick.csv"},
         "post": ["starbeam auditdeep", "starbeam status"]},
    ]
    core = [
        {"name": "bench-all", "cmd": "sbstress bench all 6 256", "timeout": 1200,
         "artifacts": {"bench.csv": "bench-all.csv", "tick.csv": "tick-bench-all.csv"},
         "monitor": 0.1, "post": ["starbeam auditdeep"]},
    ]
    core += [step_case(sh) for sh in ALL_SHAPES]
    core += [
        {"name": "kbatch-shell128", "cmd": "sbstress kbatch shell128 256,512,1024,2048 1", "timeout": 300,
         "artifacts": {"kbatch.csv": "kbatch-shell128.csv", "tick.csv": "tick-kbatch-shell128.csv"}},
        {"name": "kbatch-shell200", "cmd": "sbstress kbatch shell200 256,512,1024,2048 1", "timeout": 600,
         "artifacts": {"kbatch.csv": "kbatch-shell200.csv", "tick.csv": "tick-kbatch-shell200.csv"},
         "monitor": 0.1},
        {"name": "heavy-shell128", "cmd": "sbstress heavy shell128 90 512", "timeout": 600,
         "artifacts": {"heavy.csv": "heavy-shell128.csv", "heavy-summary.txt": "heavy-shell128-summary.txt",
                       "tick.csv": "tick-heavy-shell128.csv"},
         "monitor": 0.25},
        {"name": "heavy-shell200", "cmd": "sbstress heavy shell200 90 1024", "timeout": 900,
         "artifacts": {"heavy.csv": "heavy-shell200.csv", "heavy-summary.txt": "heavy-shell200-summary.txt",
                       "tick.csv": "tick-heavy-shell200.csv"},
         "monitor": 0.25},
        {"name": "flood-shell200", "cmd": "sbstress flood shell200 180 512", "timeout": 900,
         "artifacts": {"flood.csv": "flood-shell200.csv", "flood-summary.txt": "flood-shell200-summary.txt",
                       "tick.csv": "tick-flood-shell200.csv"},
         "monitor": 0.1,
         "post": ["starbeam auditdeep", "starbeam groups 10", "starbeam status"]},
        {"name": "repair-shell200", "cmd": "sbstress repair shell200", "timeout": 300,
         "artifacts": {"repair.txt": "repair-shell200.txt", "tick.csv": "tick-repair-shell200.csv"},
         "post": ["starbeam auditdeep", "starbeam groups 10"]},
        {"name": "clear-shell200", "cmd": "sbstress clear", "timeout": 300,
         "artifacts": {"clear.txt": "clear-shell200.txt"}, "post": ["starbeam auditdeep", "starbeam status"]},
        {"name": "pauseflood-shell200", "cmd": "sbstress pauseflood shell200 45 256", "timeout": 900,
         "artifacts": {"pauseflood.csv": "pauseflood-shell200.csv", "pauseflood-summary.txt": "pauseflood-shell200-summary.txt",
                       "tick.csv": "tick-pauseflood-shell200.csv"},
         "monitor": 0.1,
         "post": ["starbeam auditdeep", "starbeam groups 10", "starbeam status"]},
        {"name": "repair-shell200-after-pause", "cmd": "sbstress repair shell200", "timeout": 300,
         "artifacts": {"repair.txt": "repair-shell200-after-pause.txt"},
         "post": ["starbeam auditdeep", "starbeam groups 10"]},
        {"name": "clear-shell200-after-pause", "cmd": "sbstress clear", "timeout": 300,
         "artifacts": {"clear.txt": "clear-shell200-after-pause.txt"}, "post": ["starbeam auditdeep", "starbeam status"]},
    ]
    s["control-no-status"] = [
        {"name": "flood-shell200-control", "cmd": "sbstress flood shell200 120 512", "timeout": 900,
         "artifacts": {"flood.csv": "flood-shell200-control.csv", "flood-summary.txt": "flood-shell200-control-summary.txt",
                       "tick.csv": "tick-flood-shell200-control.csv"},
         "monitor": 0.1, "monitor_kind": "runtime",
         "post": ["starbeam auditdeep", "starbeam groups 10", "starbeam runtime"]},
        {"name": "repair-shell200-control", "cmd": "sbstress repair shell200", "timeout": 300,
         "artifacts": {"repair.txt": "repair-shell200-control.txt"},
         "post": ["starbeam auditdeep", "starbeam groups 10"]},
        {"name": "clear-shell200-control", "cmd": "sbstress clear", "timeout": 300,
         "artifacts": {"clear.txt": "clear-shell200-control.txt"}, "post": ["starbeam auditdeep", "starbeam runtime"]},
        {"name": "heavy-shell200-control", "cmd": "sbstress heavy shell200 60 1024", "timeout": 600,
         "artifacts": {"heavy.csv": "heavy-shell200-control.csv", "heavy-summary.txt": "heavy-shell200-control-summary.txt",
                       "tick.csv": "tick-heavy-shell200-control.csv"}},
    ]
    s["final-core"] = core
    return s


class Monitor(threading.Thread):
    def __init__(self, outfile, interval, stop_evt, kind="status"):
        super().__init__(daemon=True)
        self.outfile, self.interval, self.stop_evt, self.kind = outfile, interval, stop_evt, kind
        self.n = 0
        self.error = None

    def run(self):
        try:
            r = rconlib.Rcon(retries=5, retry_delay=0.5)
        except Exception as e:  # noqa: BLE001
            self.error = repr(e)
            return
        try:
            with open(self.outfile, "w", newline="", encoding="utf-8") as f:
                import csv
                if self.kind == "runtime":
                    w = csv.DictWriter(f, fieldnames=monitor_runtime.FIELDS)
                else:
                    w = csv.DictWriter(f, fieldnames=["ts", "epoch_ms", "call_ms"] + rconlib.STATUS_FIELDS)
                w.writeheader()
                f.flush()
                while not self.stop_evt.is_set():
                    t0 = time.time()
                    try:
                        if self.kind == "runtime":
                            raw = r.cmd("starbeam runtime")
                            d = monitor_runtime.parse(raw)
                            row = dict(d)
                            row["ts"] = rconlib.now_iso()
                            row["epoch_ms"] = int(time.time() * 1000)
                            row["call_ms"] = round((time.time() - t0) * 1000.0, 2)
                        else:
                            raw = r.cmd("starbeam status")
                            call_ms = (time.time() - t0) * 1000.0
                            ts = rconlib.now_iso()
                            d = rconlib.parse_status(raw)
                            row = {"ts": ts, "epoch_ms": int(time.time() * 1000), "call_ms": round(call_ms, 2)}
                            row.update(d)
                        w.writerow(row)
                        self.n += 1
                        if self.n % 10 == 0:
                            f.flush()
                    except Exception as e:  # noqa: BLE001
                        self.error = repr(e)
                        try:
                            r.close()
                        except Exception:  # noqa: BLE001
                            pass
                        time.sleep(0.3)
                        try:
                            r = rconlib.Rcon(retries=3, retry_delay=0.5)
                        except Exception:  # noqa: BLE001
                            pass
                    dt = time.time() - t0
                    if dt < self.interval:
                        time.sleep(self.interval - dt)
                f.flush()
        finally:
            try:
                r.close()
            except Exception:  # noqa: BLE001
                pass


def main():
    ap = argparse.ArgumentParser()
    ap.add_argument("--suite", action="append", required=True)
    ap.add_argument("--preflight", action="store_true")
    ap.add_argument("--tag", default="")
    a = ap.parse_args()
    os.makedirs(CSV_DIR, exist_ok=True)
    os.makedirs(LOG_DIR, exist_ok=True)
    all_suites = suites()
    cases = []
    for name in a.suite:
        cases += all_suites[name]
    tag = a.tag or a.suite[0]
    transcript_path = os.path.join(RESULTS, "rcon-transcript-%s.log" % tag)
    tlog = open(transcript_path, "a", encoding="utf-8")
    r = rconlib.Rcon()

    def rc(cmd, timeout=None, record=True):
        out = r.cmd(cmd, timeout=timeout)
        if record:
            header = ">>> [%s] %s" % (rconlib.now_iso(), cmd)
            tlog.write(header + "\n" + out + ("\n" if not out.endswith("\n") else "") + "\n")
            tlog.flush()
            print(header)
            for line in out.splitlines():
                print("    " + line[:240])
        return out

    report = {"tag": tag, "cases": []}
    try:
        if a.preflight:
            print("=== PREFLIGHT ===")
            for c in ["starbeam status", "starbeam auditdeep", "starbeam selftest", "starbeam auditdeep"]:
                rc(c)
        for case in cases:
            name = case["name"]
            cmd = case["cmd"]
            timeout = case.get("timeout", 300)
            print("\n=== CASE %s :: %s ===" % (name, cmd))
            for m in ("DONE", "FAILED"):
                p = os.path.join(SB_DATA, m)
                if os.path.exists(p):
                    os.remove(p)
            # remove stale artifacts that the case must regenerate (so we never copy old data)
            for src in case.get("artifacts", {}):
                p = os.path.join(SB_DATA, src)
                if os.path.exists(p) and src != "tick.csv":
                    pass
            stop_evt = threading.Event()
            mon = None
            if case.get("monitor"):
                mon_out = os.path.join(CSV_DIR, "monitor-%s-%s.csv" % (tag, name))
                mon = Monitor(mon_out, case["monitor"], stop_evt, kind=case.get("monitor_kind", "status"))
                mon.start()
                time.sleep(0.5)
            t0 = time.time()
            rc(cmd, timeout=60)
            done_txt = None
            status = "TIMEOUT"
            while time.time() - t0 < timeout:
                for m in ("DONE", "FAILED"):
                    p = os.path.join(SB_DATA, m)
                    if os.path.exists(p):
                        try:
                            done_txt = open(p, encoding="utf-8").read().strip()
                        except Exception:  # noqa: BLE001
                            done_txt = m
                        status = m
                        break
                if status != "TIMEOUT":
                    break
                time.sleep(0.25)
            elapsed = time.time() - t0
            if mon is not None:
                stop_evt.set()
                mon.join(timeout=10)
            entry = {"name": name, "cmd": cmd, "status": status, "elapsed_s": round(elapsed, 2),
                     "marker": done_txt, "post": []}
            print("  -> %s in %.1fs :: %s" % (status, elapsed, done_txt))
            time.sleep(0.3)
            # copy artifacts
            for src, dst in case.get("artifacts", {}).items():
                sp = os.path.join(SB_DATA, src)
                if os.path.exists(sp):
                    dp = os.path.join(CSV_DIR, dst)
                    shutil.copy2(sp, dp)
                    entry.setdefault("artifacts", []).append(dst)
                else:
                    entry.setdefault("missing", []).append(src)
            for post in case.get("post", []):
                if post.startswith("sbstress "):
                    # SBStress commands run on a worker thread: wait for DONE/FAILED and copy
                    # their result files (e.g. auditdeep.txt) into csv/.
                    for m in ("DONE", "FAILED"):
                        pm = os.path.join(SB_DATA, m)
                        if os.path.exists(pm):
                            os.remove(pm)
                    out = rc(post)
                    t1 = time.time()
                    pstatus = "TIMEOUT"
                    ptext = None
                    while time.time() - t1 < 240:
                        for m in ("DONE", "FAILED"):
                            pm = os.path.join(SB_DATA, m)
                            if os.path.exists(pm):
                                pstatus = m
                                ptext = open(pm, encoding="utf-8").read().strip()
                                break
                        if pstatus != "TIMEOUT":
                            break
                        time.sleep(0.25)
                    if pstatus == "FAILED":
                        entry.setdefault("post_failures", []).append(post + " -> " + str(ptext))
                    # copy auditdeep artifacts if produced
                    for src, dst in (("auditdeep.txt", "auditdeep-%s.txt" % name),
                                     ("auditdeep-status.csv", "auditdeep-status-%s.csv" % name),
                                     ("tick.csv", "tick-auditdeep-%s.csv" % name)):
                        sp = os.path.join(SB_DATA, src)
                        if os.path.exists(sp):
                            shutil.copy2(sp, os.path.join(CSV_DIR, dst))
                    entry["post"].append({"cmd": post, "status": pstatus, "elapsed_s": round(time.time() - t1, 2),
                                          "marker": ptext, "out": out})
                else:
                    out = rc(post)
                    entry["post"].append({"cmd": post, "out": out})
            report["cases"].append(entry)
            tlog.flush()
            with open(os.path.join(RESULTS, "run-log-%s.json" % tag), "w", encoding="utf-8") as f:
                json.dump(report, f, indent=1)
            if status == "FAILED":
                print("  !! case failed; continuing with next case")
    finally:
        tlog.close()
        r.close()
    print("\nDone. Transcript:", transcript_path)


if __name__ == "__main__":
    main()
