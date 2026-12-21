# Builds the Bukkit-family matrix from ONE source tree: one universal jar per Minecraft line,
# each covering Paper / Spigot / Bukkit(CraftBukkit) / Purpur / Folia at that MC version.
#
# For every target this script runs:
#   mvn -pl starbeam-paper -am package -Dmc.version=<v> -Dmc.api.version=<api> \
#       -Dspigot.version=<spigot-api> -Dartifact.name=<jar base name>
# The pom switches only the Spigot API dependency and the filtered plugin.yml api-version; no
# source is duplicated per MC version. Jars are copied to starbeam-paper/target/bukkit-matrix/
# under Starbeam-1.1-mc<version>.jar (the 1.20.1 build itself stays target/Starbeam-1.1.jar).
#
# Usage (from anywhere):
#   pwsh -File starbeam-paper\scripts\build-bukkit-matrix.ps1
#   pwsh -File starbeam-paper\scripts\build-bukkit-matrix.ps1 -Versions 1.20.1,1.20.4 -Offline
#   pwsh -File starbeam-paper\scripts\build-bukkit-matrix.ps1 -RunTests      # also run unit tests per target
#
# Notes:
#  * Spigot API 26.x artifacts on hub.spigotmc.org are compiled with maven.compiler.release=17
#    (class file 61), so the installed JDK 17/21 is sufficient to compile; running a Paper 26.x
#    server itself needs Java 25 (not runtime-tested here).
#  * MC 26.1 line: target is 26.1.2 (Paper only ships 26.1.1 / 26.1.2). Spigot API 26.1.2-R0.1-SNAPSHOT
#    is used for the exact patch target (26.1-R0.1-SNAPSHOT also exists); Paper's 26.1.2 API builds
#    are 26.1.2.build.*-stable and apiVersioning.json reports currentApiVersion 26.1.2, which is what
#    the filtered plugin.yml writes. Paper API is never a compile dependency.
param(
    [string[]]$Versions = @('1.20.1', '1.20.4', '1.20.6', '26.1.2', '26.2', '26.3'),
    [switch]$Offline,
    [switch]$RunTests,
    [string]$Maven = 'mvn'
)
$ErrorActionPreference = 'Stop'
Add-Type -AssemblyName System.IO.Compression.FileSystem

$paper = Split-Path -Parent $PSScriptRoot
$repo = Split-Path -Parent $paper
$matrixDir = Join-Path $paper 'target\bukkit-matrix'
New-Item -ItemType Directory -Force -Path $matrixDir | Out-Null

# target MC line -> Spigot API artifact + plugin.yml api-version (Paper apiVersioning.json current).
$targets = [ordered]@{
    '1.20.1' = @{ SpigotApi = '1.20.1-R0.1-SNAPSHOT'; ApiVersion = '1.20'; Artifact = 'Starbeam-1.1' }
    '1.20.4' = @{ SpigotApi = '1.20.4-R0.1-SNAPSHOT'; ApiVersion = '1.20'; Artifact = 'Starbeam-1.1-mc1.20.4' }
    '1.20.6' = @{ SpigotApi = '1.20.6-R0.1-SNAPSHOT'; ApiVersion = '1.20'; Artifact = 'Starbeam-1.1-mc1.20.6' }
    '26.1.2' = @{ SpigotApi = '26.1.2-R0.1-SNAPSHOT'; ApiVersion = '26.1.2'; Artifact = 'Starbeam-1.1-mc26.1.2' }
    '26.2'   = @{ SpigotApi = '26.2-R0.1-SNAPSHOT'; ApiVersion = '26.2'; Artifact = 'Starbeam-1.1-mc26.2' }
    '26.3'   = @{ SpigotApi = '26.3-R0.1-SNAPSHOT'; ApiVersion = '26.3'; Artifact = 'Starbeam-1.1-mc26.3' }
}

function Get-ZipText([string]$jarPath, [string]$entryName) {
    $zip = [IO.Compression.ZipFile]::OpenRead($jarPath)
    try {
        $entry = $zip.GetEntry($entryName)
        if ($null -eq $entry) { return $null }
        $reader = New-Object IO.StreamReader($entry.Open())
        try { return $reader.ReadToEnd() } finally { $reader.Close() }
    } finally { $zip.Dispose() }
}

function Test-NoPaperClassRefs([string]$jarPath) {
    # Guard: no class-file constant-pool reference to io/papermc (Paper/Folia-only classes).
    # SchedulerCompat only carries dotted class-name STRINGS for reflection, not slashed class refs.
    $pattern = [Text.Encoding]::ASCII.GetBytes('io/papermc')
    $zip = [IO.Compression.ZipFile]::OpenRead($jarPath)
    try {
        foreach ($entry in $zip.Entries) {
            if (-not $entry.FullName.EndsWith('.class')) { continue }
            $stream = $entry.Open()
            $ms = New-Object IO.MemoryStream
            try { $stream.CopyTo($ms); $bytes = $ms.ToArray() } finally { $stream.Close(); $ms.Dispose() }
            for ($i = 0; $i -le $bytes.Length - $pattern.Length; $i++) {
                $hit = $true
                for ($j = 0; $j -lt $pattern.Length; $j++) {
                    if ($bytes[$i + $j] -ne $pattern[$j]) { $hit = $false; break }
                }
                if ($hit) { return $entry.FullName }
            }
        }
    } finally { $zip.Dispose() }
    return $null
}

$jdkLine = (& cmd.exe /c 'java -version 2>&1' | Select-Object -First 1)
$mvnLine = (& cmd.exe /c "$Maven -version 2>&1" | Select-Object -First 1)
Write-Host "[matrix] repo=$repo"
Write-Host "[matrix] java=$jdkLine"
Write-Host "[matrix] maven=$mvnLine"

$rows = @()
$failed = @()
foreach ($version in $Versions) {
    if (-not $targets.Contains($version)) {
        throw "Unknown MC target '$version'. Known: $($targets.Keys -join ', ')"
    }
    $t = $targets[$version]
    $baseName = $t.Artifact
    $matrixName = "Starbeam-1.1-mc$version"
    $builtJar = Join-Path $paper "target\$baseName.jar"
    Write-Host ''
    Write-Host "[matrix] === $version : Spigot API $($t.SpigotApi), api-version $($t.ApiVersion) ==="
    $mvnArgs = @('-q', '-pl', 'starbeam-paper', '-am', 'package',
        "-Dmc.version=$version", "-Dmc.api.version=$($t.ApiVersion)",
        "-Dspigot.version=$($t.SpigotApi)", "-Dartifact.name=$baseName")
    if (-not $RunTests) { $mvnArgs += '-DskipTests' }
    if ($Offline) { $mvnArgs = @('-o') + $mvnArgs }
    $sw = [System.Diagnostics.Stopwatch]::StartNew()
    $prevEap = $ErrorActionPreference
    $ErrorActionPreference = 'Continue'
    & $Maven @mvnArgs 2>&1 | ForEach-Object { Write-Host $_ }
    $code = $LASTEXITCODE
    $ErrorActionPreference = $prevEap
    $sw.Stop()
    if ($code -ne 0 -or -not (Test-Path $builtJar)) {
        Write-Host "[matrix] FAILED $version (mvn exit $code) after $([math]::Round($sw.Elapsed.TotalSeconds,1))s"
        $failed += $version
        $rows += [pscustomobject]@{ Version = $version; SpigotApi = $t.SpigotApi; ApiVersion = $t.ApiVersion; Jdk = ''; Bytes = 0; Sha256 = ''; Status = "FAILED (mvn $code)" }
        continue
    }
    $matrixJar = Join-Path $matrixDir "$matrixName.jar"
    Copy-Item $builtJar $matrixJar -Force
    $sha = (Get-FileHash $matrixJar -Algorithm SHA256).Hash.ToLowerInvariant()
    $size = (Get-Item $matrixJar).Length
    $pluginYml = Get-ZipText $matrixJar 'plugin.yml'
    $apiOk = ($pluginYml -match "(?m)^api-version:\s*'$([regex]::Escape($t.ApiVersion))'\s*$")
    $foliaOk = ($pluginYml -match '(?m)^folia-supported:\s*true\s*$')
    $leak = Test-NoPaperClassRefs $matrixJar
    $status = 'OK'
    if (-not $apiOk) { $status = 'BAD_API_VERSION'; $failed += $version }
    elseif (-not $foliaOk) { $status = 'MISSING_FOLIA_FLAG'; $failed += $version }
    elseif ($leak) { $status = "PAPER_CLASS_REF:$leak"; $failed += $version }
    Write-Host "[matrix] $matrixName.jar bytes=$size sha256=$sha apiVersionOk=$apiOk foliaSupported=$foliaOk paperClassRefs=$([bool]$leak) [$status] ($([math]::Round($sw.Elapsed.TotalSeconds,1))s)"
    $rows += [pscustomobject]@{ Version = $version; SpigotApi = $t.SpigotApi; ApiVersion = $t.ApiVersion; Jdk = $jdkLine; Bytes = $size; Sha256 = $sha; Status = $status }
}

$csv = Join-Path $matrixDir 'matrix-build-info.csv'
$rows | Export-Csv -Path $csv -NoTypeInformation -Encoding UTF8
Write-Host ''
Write-Host "[matrix] summary ($csv):"
$rows | Format-Table Version, SpigotApi, ApiVersion, Bytes, Sha256, Status -AutoSize | Out-String -Width 240 | Write-Host
if ($failed.Count -gt 0) {
    Write-Host "[matrix] FAILED targets: $($failed -join ', ')"
    exit 1
}
Write-Host "[matrix] ALL OK: $($rows.Count) universal jars in $matrixDir"
exit 0
