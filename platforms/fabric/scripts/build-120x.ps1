# Builds only the 1.20.x Fabric jars (MC 1.20.1 / 1.20.4 / 1.20.6) via the unified scripts/build.ps1.
# Toolchain: Loom 1.20.2 (`fabric-loom` remapping plugin) + Gradle 9.9.2 + JDK 25 (see build.ps1).
# Usage: powershell -ExecutionPolicy Bypass -File scripts/build-120x.ps1
param([switch]$Offline)
$ErrorActionPreference = 'Stop'
& (Join-Path $PSScriptRoot 'build.ps1') -Targets @('v1_20_1', 'v1_20_4', 'v1_20_6') -Offline:$Offline
exit $LASTEXITCODE
