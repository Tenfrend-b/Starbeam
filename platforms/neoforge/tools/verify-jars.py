"""Static verification of the six built NeoForge adapter jars (no server run needed).

Checks per jar: SHA-256 against build/SHA256SUMS.txt, required entries (adapter, shaded
platform/engine/core), @Mod annotation descriptor + mod id string in the entrypoint class, class
file major version (61=Java17, 65=Java21, 69=Java25), and metadata filename + modId/dependency.

Usage: python tools/verify-jars.py
"""
import hashlib
import os
import struct
import sys
import zipfile

try:
    sys.stdout.reconfigure(encoding="utf-8", errors="replace")
except Exception:
    pass

HERE = os.path.dirname(os.path.abspath(__file__))
MY = os.path.dirname(HERE)
BUILD = os.path.join(MY, "build")

TARGETS = [
    # mc, jar, metadata name, annotation descriptor, major, dep modId, dep range
    ("1.20.1", "Starbeam-1.1-neoforge-mc1.20.1.jar", "META-INF/mods.toml", b"Lnet/minecraftforge/fml/common/Mod;", 61, "forge", "[47.1.106,)"),
    ("1.20.4", "Starbeam-1.1-neoforge-mc1.20.4.jar", "META-INF/mods.toml", b"Lnet/neoforged/fml/common/Mod;", 61, "neoforge", "[20.4.253,)"),
    ("1.20.6", "Starbeam-1.1-neoforge-mc1.20.6.jar", "META-INF/neoforge.mods.toml", b"Lnet/neoforged/fml/common/Mod;", 65, "neoforge", "[20.6.144,)"),
    ("26.1.2", "Starbeam-1.1-neoforge-mc26.1.2.jar", "META-INF/neoforge.mods.toml", b"Lnet/neoforged/fml/common/Mod;", 69, "neoforge", "[26.1.2.130,)"),
    ("26.2", "Starbeam-1.1-neoforge-mc26.2.jar", "META-INF/neoforge.mods.toml", b"Lnet/neoforged/fml/common/Mod;", 69, "neoforge", "[26.2.0.95,)"),
    ("26.3", "Starbeam-1.1-neoforge-mc26.3.jar", "META-INF/neoforge.mods.toml", b"Lnet/neoforged/fml/common/Mod;", 69, "neoforge", "[26.3.0.119,)"),
]
REQUIRED = [
    # adapter wiring (thin: world views + event/command glue)
    "dev/starbeam/neoforge/StarbeamNeoForge.class",
    "dev/starbeam/neoforge/StarbeamNeoForgeApi.class",
    "dev/starbeam/neoforge/NeoForgeService.class",
    "dev/starbeam/neoforge/NeoForgeConfig.class",
    "dev/starbeam/neoforge/NeoForgePlatformWorld.class",
    "dev/starbeam/neoforge/NeoForgeWorldFactory.class",
    "dev/starbeam/neoforge/NeoForgeParticles.class",
    "dev/starbeam/neoforge/NeoForgeVisualizationSink.class",
    "dev/starbeam/neoforge/NeoForgeBundledLang.class",
    # shared service layer (multi-region, commands, archive, i18n, perf, audit)
    "dev/starbeam/platform/PlatformHost.class",
    "dev/starbeam/platform/PlatformService.class",
    "dev/starbeam/platform/PlatformRegion.class",
    "dev/starbeam/platform/RegionSpec.class",
    "dev/starbeam/platform/PlatformServiceConfig.class",
    "dev/starbeam/platform/PlatformWorldFactory.class",
    "dev/starbeam/platform/PlatformConfig.class",
    "dev/starbeam/platform/api/StarbeamPlatformAPI.class",
    "dev/starbeam/platform/api/BlockStateOracle.class",
    "dev/starbeam/platform/api/PlatformQueryResult.class",
    "dev/starbeam/platform/api/PlatformWorld.class",
    "dev/starbeam/platform/api/PlatformWorldEditor.class",
    "dev/starbeam/platform/api/BlockKinds.class",
    "dev/starbeam/platform/command/PlatformCommandSource.class",
    "dev/starbeam/platform/command/PlatformCommandService.class",
    "dev/starbeam/platform/command/PlatformSelfTest.class",
    "dev/starbeam/platform/oracle/DemoBarrierOracle.class",
    "dev/starbeam/platform/i18n/PlatformMessages.class",
    "dev/starbeam/platform/i18n/PlatformBundledLang.class",
    "dev/starbeam/platform/perf/PlatformPerfTracker.class",
    "dev/starbeam/platform/audit/GlassHouseAudit.class",
    "dev/starbeam/platform/audit/VisualizationData.class",
    "dev/starbeam/platform/audit/VisualizationSink.class",
    "dev/starbeam/platform/event/PlatformEventBridge.class",
    "dev/starbeam/platform/bridge/BridgeServer.class",
    # engine + core + bridge
    "dev/starbeam/engine/SealEngine.class",
    "dev/starbeam/engine/GroupArchive.class",
    "dev/starbeam/engine/archive/SbmV2Writer.class",
    "dev/starbeam/engine/archive/SbmV2Reader.class",
    "dev/starbeam/engine/runtime/StarbeamRuntime.class",
    "dev/starbeam/core/block/SealClass.class",
    "dev/starbeam/bridge/SyncCoalescer.class",
]
# NOTE: language presets are embedded (NeoForgeBundledLang), not stored as jar resources; see below.

sums = {}
with open(os.path.join(BUILD, "SHA256SUMS.txt"), encoding="utf-8") as f:
    for line in f:
        parts = line.split()
        if len(parts) == 2:
            sums[parts[1]] = parts[0]

ok_all = True
for mc, jar, meta, ann, major, dep, rng in TARGETS:
    path = os.path.join(BUILD, jar)
    problems = []
    if not os.path.exists(path):
        print("%-6s MISSING %s" % (mc, jar))
        ok_all = False
        continue
    data = open(path, "rb").read()
    sha = hashlib.sha256(data).hexdigest()
    if sums.get(jar) != sha:
        problems.append("sha mismatch")
    z = zipfile.ZipFile(path)
    names = set(z.namelist())
    for r in REQUIRED:
        if r not in names:
            problems.append("missing " + r)
    if meta not in names:
        problems.append("metadata missing " + meta)
    else:
        toml = z.read(meta).decode("utf-8")
        for needle in ('modId="starbeam"', 'version="1.1"', 'modLoader="javafml"', 'modId="%s"' % dep, 'versionRange="%s"' % rng):
            if needle not in toml:
                problems.append("toml lacks " + needle)
        if mc == "1.20.1" and "neoforge.mods.toml" in names:
            problems.append("unexpected neoforge.mods.toml on 1.20.1")
        if mc != "1.20.1" and "mods.toml" in names and meta != "META-INF/mods.toml":
            problems.append("unexpected mods.toml")
    # i18n: the shared platform's lang/*.yml resources are not exposed by FML's mod class loader, so
    # the adapter embeds the presets in NeoForgeBundledLang (generated from
    # starbeam-platform/src/main/resources/lang/*.yml) and writes them to <dataDir>/lang/.
    if len(z.read("dev/starbeam/neoforge/NeoForgeBundledLang.class")) < 30000:
        problems.append("NeoForgeBundledLang suspiciously small (embedded en/zh-CN/zh-TW presets missing)")
    entry = z.read("dev/starbeam/neoforge/StarbeamNeoForge.class")
    cls_major = struct.unpack(">H", entry[6:8])[0]
    if cls_major != major:
        problems.append("class major %d != %d" % (cls_major, major))
    if ann not in entry:
        problems.append("missing @Mod descriptor " + ann.decode())
    if b"starbeam" not in entry:
        problems.append("mod id string missing")
    classes = [n for n in names if n.endswith(".class")]
    if len(classes) < 170:
        problems.append("too few classes: %d" % len(classes))
    status = "OK" if not problems else "FAIL: " + "; ".join(problems)
    ok_all = ok_all and not problems
    print("%-6s %-42s %7d B  sha256=%s  classes=%3d  major=%d  meta=%s  %s" % (
        mc, jar, len(data), sha[:16] + "...", len(classes), cls_major, meta, status))
if not ok_all:
    sys.exit(1)
print("ALL 6 JARS VERIFIED")
