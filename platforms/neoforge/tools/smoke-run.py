"""Headless smoke run: boot an installed NeoForge dedicated server with the Starbeam adapter jar,
wait for the adapter self-test, then stop the server gracefully and summarise the log.

Usage:
  python tools/smoke-run.py --server .cache/servers/26.3 --java <jdk25>/bin/java.exe \
      --args libraries/net/neoforged/neoforge/26.3.0.119/win_args.txt \
      --mod build/Starbeam-1.1-neoforge-mc26.3.jar --size 64 --timeout 180

Writes <server>/<name>.log and prints selected evidence lines. This is a dev harness only; the
adapter itself has no dependency on this script.
"""
import argparse
import os
import shutil
import subprocess
import sys
import time

try:
    sys.stdout.reconfigure(encoding="utf-8", errors="replace")
except Exception:
    pass

ap = argparse.ArgumentParser()
ap.add_argument("--server", required=True)
ap.add_argument("--java", required=True)
ap.add_argument("--args", required=True, help="relative path to win_args.txt")
ap.add_argument("--mod", required=True)
ap.add_argument("--size", type=int, default=64)
ap.add_argument("--ox", type=int, default=0)
ap.add_argument("--oy", type=int, default=64)
ap.add_argument("--oz", type=int, default=0)
ap.add_argument("--timeout", type=int, default=180)
ap.add_argument("--name", default="smoke")
ap.add_argument("--no-selftest", action="store_true")
ap.add_argument("--port", type=int, default=25577)
ap.add_argument("--commands", default="",
                help="semicolon-separated console commands to send after ready; items may be "
                     "'sleep:<ms>', 'wait:<ms>' or 'waitlog:<substring>'")
ap.add_argument("--jvm-args", default="", help="extra JVM args (space separated), e.g. -Dstarbeam.events=false")
ap.add_argument("--cmd-delay", type=float, default=0.7)
a = ap.parse_args()

srv = os.path.abspath(a.server)
modjar = os.path.abspath(a.mod)
logpath = os.path.join(srv, a.name + ".log")
os.makedirs(os.path.join(srv, "mods"), exist_ok=True)
# Only our mod in the smoke run.
for f in os.listdir(os.path.join(srv, "mods")):
    if f.endswith(".jar"):
        os.remove(os.path.join(srv, "mods", f))
shutil.copy2(modjar, os.path.join(srv, "mods", os.path.basename(modjar)))
with open(os.path.join(srv, "eula.txt"), "w", encoding="ascii") as f:
    f.write("eula=true\n")
props = os.path.join(srv, "server.properties")
if not os.path.exists(props):
    with open(props, "w", encoding="ascii") as f:
        f.write("\n".join([
            "online-mode=false",
            "server-port=%d" % a.port,
            "level-name=world",
            "level-seed=starbeam-smoke",
            "view-distance=4",
            "simulation-distance=4",
            "spawn-protection=0",
            "max-players=1",
            "enable-status=false",
            "enable-query=false",
            "enable-rcon=false",
            "pause-when-empty-seconds=0",
            "broadcast-console-to-ops=false",
        ]) + "\n")

cmd = [a.java]
if a.jvm_args:
    cmd += a.jvm_args.split()
if not a.no_selftest:
    cmd.append("-Dstarbeam.selfTest=true")
cmd += [
    "-Dstarbeam.size=%d" % a.size,
    "-Dstarbeam.origin.x=%d" % a.ox,
    "-Dstarbeam.origin.y=%d" % a.oy,
    "-Dstarbeam.origin.z=%d" % a.oz,
    "@user_jvm_args.txt",
    "@" + a.args.replace("/", os.sep),
    "nogui",
]
print("RUN", " ".join(cmd), flush=True)
logf = open(logpath, "w", encoding="utf-8", errors="replace")
proc = subprocess.Popen(cmd, cwd=srv, stdin=subprocess.PIPE, stdout=logf, stderr=subprocess.STDOUT)
start = time.time()
ready = crashed = False
while time.time() - start < a.timeout:
    time.sleep(2)
    try:
        txt = open(logpath, encoding="utf-8", errors="replace").read()
    except OSError:
        txt = ""
    if "selfTest after 20 server ticks" in txt or (a.no_selftest and "Done (" in txt):
        ready = True
        break
    if "Mod loading has failed" in txt or "FAILED TO LOAD" in txt or "Crash report" in txt or "Exception in server tick loop" in txt:
        crashed = True
        break
    if proc.poll() is not None:
        break
# stop gracefully (some consoles need a retry; a second stop is harmless)
def send(line):
    try:
        # stdout is a file, so Popen did not enable text mode on the pipes: stdin is binary.
        proc.stdin.write((line + "\n").encode("utf-8"))
        proc.stdin.flush()
        print("stdin <-", line, flush=True)
        return True
    except Exception as e:  # noqa
        print("stdin error:", e, flush=True)
        return False

def read_log():
    try:
        return open(logpath, encoding="utf-8", errors="replace").read()
    except OSError:
        return ""


# Optional real command scenario: sent to the dedicated server console after the adapter is ready.
if proc.poll() is None and a.commands:
    for item in [x.strip() for x in a.commands.split(";") if x.strip()]:
        if item.startswith("sleep:"):
            time.sleep(float(item.split(":", 1)[1]) / 1000.0)
            continue
        if item.startswith("wait:"):
            time.sleep(float(item.split(":", 1)[1]) / 1000.0)
            continue
        if item.startswith("waitlog:"):
            needle = item.split(":", 1)[1]
            t0 = time.time()
            found = False
            while time.time() - t0 < 90:
                if needle in read_log():
                    found = True
                    break
                if proc.poll() is not None:
                    break
                time.sleep(0.5)
            print("waitlog %r -> %s (%.1fs)" % (needle, "found" if found else "TIMEOUT", time.time() - t0), flush=True)
            continue
        send(item)
        time.sleep(a.cmd_delay)
    time.sleep(1.0)

if proc.poll() is None:
    send("stop")
    try:
        proc.wait(timeout=40)
    except Exception:
        send("stop")
        try:
            proc.wait(timeout=20)
        except Exception:
            proc.kill()
            proc.wait()
logf.close()
txt = open(logpath, encoding="utf-8", errors="replace").read()
print("ready=%s crashed=%s exit=%s elapsed=%.1fs" % (ready, crashed, proc.returncode, time.time() - start))
print("---- evidence lines ----")
keys = ("[starbeam]", "Done (", "Loading ", "Mod loading", "FAILED", "ERROR", "Exception", "NeoForge", "starbeam")
seen = 0
for line in txt.splitlines():
    if any(k in line for k in keys):
        if "DEBUG" in line:
            continue
        print(line[:400])
        seen += 1
        if seen > 80:
            print("... (truncated)")
            break
sys.exit(0 if ready and not crashed else 1)
