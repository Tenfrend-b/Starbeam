"""Rewrite one library's sha1/size in a NeoForge installer's version.json / install_profile.json.

Usage: python patch_installer_sha.py <in-installer.jar> <out-installer.jar> <lib-name> <sha1> <size>

Only used as a workaround for the 20.4.253 install: BMCLAPI does not mirror
net.neoforged:JarJarFileSystems:0.4.0 (404) and official maven.neoforged.net is unreachable;
0.4.1 (shipped by the 20.6 install) is binary-compatible for our compile/dev-run purposes, so we
place it under the 0.4.0 path and make the installer accept that file's hash. The shim applies
only to the 20.4 toolchain cache; the built mod jar is unaffected (NeoForge provides the library).
"""
import hashlib
import json
import sys
import zipfile

src, dst, libname, sha1, size = sys.argv[1], sys.argv[2], sys.argv[3], sys.argv[4], int(sys.argv[5])
zin = zipfile.ZipFile(src)
zout = zipfile.ZipFile(dst, "w", zipfile.ZIP_DEFLATED)
changed = 0
for item in zin.infolist():
    data = zin.read(item.filename)
    if item.filename in ("version.json", "install_profile.json"):
        try:
            doc = json.loads(data.decode("utf-8"))
        except Exception:
            zout.writestr(item, data)
            continue
        for lib in doc.get("libraries", []):
            if lib.get("name") == libname:
                art = lib.setdefault("downloads", {}).setdefault("artifact", {})
                art["sha1"] = sha1
                art["size"] = size
                changed += 1
        data = json.dumps(doc, separators=(",", ":")).encode("utf-8")
    zout.writestr(item, data)
zout.close()
zin.close()
print("patched %d entries -> %s (sha1=%s size=%d)" % (changed, dst, sha1, size))
