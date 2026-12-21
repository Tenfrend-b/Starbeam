# Builds only the 26.x Fabric jars (MC 26.1.2 / 26.2 / 26.3) via the unified scripts/build.ps1.
# 26.x ships unobfuscated: Loom's NON-remapping plugin (`net.fabricmc.fabric-loom`), no mappings,
# plain `jar` task. Toolchain: Loom 1.20.2 + Gradle 9.9.2 + JDK 25 (see build.ps1).
# Usage: powershell -ExecutionPolicy Bypass -File scripts/build-26x.ps1
param([switch]$Offline)
$ErrorActionPreference = 'Stop'
& (Join-Path $PSScriptRoot 'build.ps1') -Targets @('v26_1_2', 'v26_2', 'v26_3') -Offline:$Offline
exit $LASTEXITCODE
