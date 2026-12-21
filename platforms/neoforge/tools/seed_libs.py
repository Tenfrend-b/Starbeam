"""Pre-seed NeoForge installer libraries from the local BMCLAPI-backed proxy.

Usage: python seed_libs.py <target-server-dir> <installer.jar> <proxy-base>
The NeoForge installer's --mirror flag does not rewrite maven.neoforged.net URLs; seeding
the libraries/ directory with valid files + checksums makes it skip the slow hosts.
"""
import hashlib
import json
import os
import sys
import urllib.request
import zipfile

target, installer, proxy = sys.argv[1], sys.argv[2], sys.argv[3].rstrip("/")
libs = os.path.join(target, "libraries")
os.makedirs(libs, exist_ok=True)
entries = []  # (path, sha1, size)

z = zipfile.ZipFile(installer)
for name in ("version.json", "install_profile.json"):
    if name not in z.namelist():
        continue
    d = json.loads(z.read(name).decode("utf-8"))
    for lib in d.get("libraries", []):
        nm = lib.get("name", "")
        if not nm:
            continue
        ext = "jar"
        if "@" in nm:
            nm, ext = nm.rsplit("@", 1)
        parts = nm.split(":")
        group, artifact, version = parts[0], parts[1], parts[2]
        classifier = parts[3] if len(parts) > 3 else None
        fn = artifact + "-" + version + (("-" + classifier) if classifier else "") + "." + ext
        path = group.replace(".", "/") + "/" + artifact + "/" + version + "/" + fn
        art = (lib.get("downloads") or {}).get("artifact") or {}
        entries.append((path, art.get("sha1"), art.get("size")))
# dedupe
seen = set()
uniq = []
for e in entries:
    if e[0] not in seen:
        seen.add(e[0])
        uniq.append(e)

ok = skip = fail = 0
for path, sha1, size in uniq:
    out = os.path.join(libs, path.replace("/", os.sep))
    if os.path.exists(out) and os.path.getsize(out) > 0:
        if not sha1 or hashlib.sha1(open(out, "rb").read()).hexdigest() == sha1:
            skip += 1
            continue
    os.makedirs(os.path.dirname(out), exist_ok=True)
    try:
        req = urllib.request.Request(proxy + "/" + path, headers={"User-Agent": "curl/8.0"})
        data = urllib.request.urlopen(req, timeout=120).read()
        if sha1 and hashlib.sha1(data).hexdigest() != sha1:
            print("SHA MISMATCH", path, len(data))
            fail += 1
            continue
        with open(out, "wb") as f:
            f.write(data)
        ok += 1
        print("ok", path, len(data))
    except Exception as e:  # noqa
        print("FAIL", path, repr(e)[:160])
        fail += 1
print("seeded ok=%d skip=%d fail=%d total=%d" % (ok, skip, fail, len(uniq)))
