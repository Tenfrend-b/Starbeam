# Starbeam 1.1 — Fabric adapter build (all six targets).
#
# Toolchain (validated on this machine, 2026-12-21):
#   - Loom 1.20.2 (plugin id `fabric-loom` for 1.20.x remapping targets; `net.fabricmc.fabric-loom`
#     for the 26.x non-remapping targets).
#   - Gradle 9.9.2 on JDK 25 (required by Loom 1.20.2: plugin api-version 9.9.0, JVM 25).
#     NOTE: the plain Zulu 25.0.5.1 build from platforms/_scaffold has a broken zipfs
#     (FileSystems.newFileSystem("jar:...", create=true) throws ReadOnlyFileSystemException), which
#     makes Loom's merged-jar step fail. Use JetBrains Runtime 25 (C:\Users\tenfr\.jdks\jbr-25.0.4.1)
#     or another JDK 25 build where jar zipfs creation works; the script prefers a working JDK.
#   - 1.20.x compile with --release 17/17/21, 26.x with --release 25. All compiled by javac 25.
#
# Prereq (repo root): mvn -o -q -pl starbeam-platform -am package -DskipTests
#                     (builds starbeam-core, starbeam-engine, starbeam-bridge, starbeam-platform)
#
# Usage:  powershell -ExecutionPolicy Bypass -File scripts/build.ps1
#         powershell -ExecutionPolicy Bypass -File scripts/build.ps1 -Targets v1_20_1,v26_3
#         powershell -ExecutionPolicy Bypass -File scripts/build.ps1 -Targets v26_3 -Offline
param(
    [string[]]$Targets = @('v1_20_1', 'v1_20_4', 'v1_20_6', 'v26_1_2', 'v26_2', 'v26_3'),
    [switch]$Offline
)
$ErrorActionPreference = 'Stop'
$here = Split-Path -Parent $PSScriptRoot
Set-Location $here

function Test-ZipFs([string]$jdk) {
    $java = Join-Path $jdk 'bin\java.exe'
    if (-not (Test-Path $java)) { return $false }
    $probe = Join-Path $env:TEMP 'sb-zipfs-probe'
    if (-not (Test-Path $probe)) { New-Item -ItemType Directory -Force -Path $probe | Out-Null }
    $src = @'
import java.nio.file.*; import java.util.*; import java.net.URI;
public class Probe { public static void main(String[] a) throws Exception {
  Path p = Path.of(a[0]); Files.deleteIfExists(p);
  try (FileSystem fs = FileSystems.newFileSystem(URI.create("jar:" + p.toUri()), Map.of("create", "true"))) {
    Files.createDirectories(fs.getPath("probe")); System.out.println("ZIPFS_OK");
  } catch (Throwable t) { System.out.println("ZIPFS_FAIL " + t); }
} }
'@
    Set-Content -Path (Join-Path $probe 'Probe.java') -Value $src -Encoding ASCII
    $out = & $java (Join-Path $probe 'Probe.java') (Join-Path $probe 'probe.jar') 2>&1 | Out-String
    return ($out -match 'ZIPFS_OK')
}

# Pick a JDK 25 whose jar filesystem is writable (needed by Loom's merged-jar step).
$candidates = @(
    'C:\Users\tenfr\.jdks\jbr-25.0.4.1',
    (Join-Path $here '.jdk\jdk-25.0.5.1')
)
$jdk25 = $null
foreach ($c in $candidates) {
    if ((Test-Path (Join-Path $c 'bin\javac.exe')) -and (Test-ZipFs $c)) { $jdk25 = $c; break }
}
if (-not $jdk25) {
    $zip = Join-Path $here '..\_scaffold\.jdk\jdk-25.zip'
    if (-not (Test-Path $zip)) { throw 'No usable JDK 25 found (tried JBR 25.0.4.1 and platforms/fabric/.jdk/jdk-25.0.5.1)' }
    New-Item -ItemType Directory -Force -Path (Join-Path $here '.jdk') | Out-Null
    & tar.exe -xf $zip -C (Join-Path $here '.jdk')
    $jdk25 = Join-Path $here '.jdk\jdk-25.0.5.1'
    if (-not (Test-ZipFs $jdk25)) { throw "JDK 25 at $jdk25 has a broken jar zipfs; install a working JDK 25 (e.g. JBR 25) and set it up" }
}
Write-Host "JDK 25: $jdk25"

$gradle = Get-ChildItem (Join-Path $env:USERPROFILE '.gradle\wrapper\dists\gradle-9.9.2-bin\*\gradle-9.9.2\bin\gradle.bat') -ErrorAction SilentlyContinue | Select-Object -First 1
if (-not $gradle) { throw 'Gradle 9.9.2 distribution not found under %USERPROFILE%\.gradle\wrapper\dists' }

$env:JAVA_HOME = $jdk25
$env:GRADLE_OPTS = '-Xmx3G'

# On a machine where other Gradle builds run concurrently, the shared %USERPROFILE%\.gradle
# native-platform.dll.lock / journal-1.lock / modules-2.lock can be held by another build and the
# forked single-use daemon cannot start. If the isolated home created for this build
# (platforms/fabric/.gradle-home2: private native/journal/daemon + own copies of modules-2 and
# fabric-loom caches) exists, use it. On a normal machine it is not needed and is not created.
$isolated = Join-Path $here '.gradle-home2'
if (Test-Path (Join-Path $isolated 'caches\modules-2')) {
    $env:GRADLE_USER_HOME = $isolated
    Write-Host "Using isolated GRADLE_USER_HOME: $isolated"
}

$tasks = @()
foreach ($t in $Targets) {
    if ($t -match '^v26_') { $tasks += ":${t}:jar" } else { $tasks += ":${t}:remapJar" }
}
$args2 = @() + $tasks + @('--no-daemon', '--console=plain', '--configure-on-demand', '--continue', "-Porg.gradle.java.installations.paths=$jdk25")
if ($Offline) { $args2 += '--offline' }
& $gradle.FullName @args2
if ($LASTEXITCODE -ne 0) { exit $LASTEXITCODE }
