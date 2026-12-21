<#
.SYNOPSIS
  Builds the Starbeam Sponge adapter jars for every supported Minecraft version.

.DESCRIPTION
  For each Maven profile (mc1.20.1, mc1.20.4, mc1.20.6, mc26.1.2, mc26.2, mc26.3):
    1. selects the JDK that can compile against the profile's SpongeAPI (JDK 21 for SpongeAPI
       11.0.0; JDK 25 for SpongeAPI 19/20/21-SNAPSHOT, whose class files are Java 25);
    2. runs `mvn -P<profile> clean package` (compile + unit tests + shade);
    3. copies target/Starbeam-1.1-sponge-mc<mc>.jar to platforms/sponge/build/;
    4. verifies the descriptor, entrypoint, shaded runtime classes and absence of SpongeAPI classes;
    5. records size + SHA-256 in build/SHA256SUMS.txt and build/build-summary.txt.

  Before the first profile it installs the reactor's starbeam-platform (plus starbeam-engine,
  starbeam-core and the parent pom) into the local Maven repository, offline, because the adapter
  pom consumes dev.starbeam:starbeam-platform:1.1 from there.

.PARAMETER Profiles
  Subset of profiles to build. Default: all six.

.PARAMETER SkipDependencyInstall
  Do not run the offline `mvn -pl starbeam-platform -am install` step.

.PARAMETER SkipTests
  Pass -DskipTests to the adapter builds (compilation and packaging still run).

.EXAMPLE
  ./build.ps1
  ./build.ps1 -Profiles mc1.20.1,mc26.3
  ./build.ps1 -SkipTests
#>
param(
    [string[]]$Profiles = @('mc1.20.1', 'mc1.20.4', 'mc1.20.6', 'mc26.1.2', 'mc26.2', 'mc26.3'),
    [switch]$SkipDependencyInstall,
    [switch]$SkipTests
)

$ErrorActionPreference = 'Stop'
$here = (Resolve-Path $PSScriptRoot).Path
$root = (Resolve-Path (Join-Path $here '..\..')).Path
$outDir = Join-Path $here 'build'
$pom = Join-Path $here 'pom.xml'
$version = '1.1'
New-Item -ItemType Directory -Force $outDir | Out-Null

# profile -> Minecraft version, SpongeAPI version, required JDK, bytecode release
$matrix = [ordered]@{
    'mc1.20.1' = @{ mc = '1.20.1'; api = '11.0.0'; jdk = 21; release = 17 }
    'mc1.20.4' = @{ mc = '1.20.4'; api = '11.0.0'; jdk = 21; release = 17 }
    'mc1.20.6' = @{ mc = '1.20.6'; api = '11.0.0'; jdk = 21; release = 21 }
    'mc26.1.2' = @{ mc = '26.1.2'; api = '19.0.0-SNAPSHOT'; jdk = 25; release = 25 }
    'mc26.2'   = @{ mc = '26.2';   api = '20.0.0-SNAPSHOT'; jdk = 25; release = 25 }
    'mc26.3'   = @{ mc = '26.3';   api = '21.0.0-SNAPSHOT'; jdk = 25; release = 25 }
}

function Get-JdkMajor {
    param([string]$JdkHome)
    if ([string]::IsNullOrWhiteSpace($JdkHome)) { return 0 }
    $java = Join-Path $JdkHome 'bin\java.exe'
    if (-not (Test-Path -LiteralPath $java)) { return 0 }
    $previous = $ErrorActionPreference
    $ErrorActionPreference = 'Continue'
    try {
        $text = (& $java -version 2>&1 | Out-String)
        if ($text -match 'version "(\d+)') { return [int]$Matches[1] }
    } catch { }
    finally { $ErrorActionPreference = $previous }
    return 0
}

function Find-Jdk {
    param([int]$MinMajor)
    $candidates = New-Object System.Collections.Generic.List[string]
    foreach ($name in @("STARBEAM_JDK$MinMajor", 'JAVA_HOME')) {
        $v = [Environment]::GetEnvironmentVariable($name)
        if ($v) { $candidates.Add($v) }
    }
    if ($MinMajor -ge 25) {
        foreach ($pattern in @(
                (Join-Path $env:TEMP 'starbeam-jdk25\jdk-25*'),
                (Join-Path $here '.jdk\jdk-25*'),
                'C:\Program Files\Java\jdk-25*',
                'C:\Program Files\Zulu\zulu-25*',
                'C:\Program Files\Eclipse Adoptium\jdk-25*')) {
            foreach ($p in (Get-ChildItem -Path $pattern -Directory -ErrorAction SilentlyContinue)) { $candidates.Add($p.FullName) }
        }
    }
    foreach ($pattern in @(
            'C:\Program Files\Zulu\zulu-21*',
            'C:\Program Files\Java\jdk-21*',
            'C:\Program Files\Eclipse Adoptium\jdk-21*')) {
        foreach ($p in (Get-ChildItem -Path $pattern -Directory -ErrorAction SilentlyContinue)) { $candidates.Add($p.FullName) }
    }
    foreach ($c in $candidates) {
        $major = Get-JdkMajor $c
        if ($major -ge $MinMajor) { return $c }
    }
    if ($MinMajor -ge 25) {
        # Last resort: unpack the JDK 25 archive shipped with the platform scout cache into TEMP.
        $zip = Join-Path $root 'platforms\_scaffold\.jdk\jdk-25.zip'
        if (Test-Path -LiteralPath $zip) {
            $extract = Join-Path $env:TEMP 'starbeam-jdk25'
            Write-Host "JDK 25 not found; extracting $zip -> $extract"
            New-Item -ItemType Directory -Force $extract | Out-Null
            & tar.exe -xf $zip -C $extract
            foreach ($p in (Get-ChildItem -Path (Join-Path $extract 'jdk-25*') -Directory -ErrorAction SilentlyContinue)) {
                if ((Get-JdkMajor $p.FullName) -ge 25) { return $p.FullName }
            }
        }
    }
    return $null
}

$mvnCmd = Get-Command 'mvn.cmd' -ErrorAction SilentlyContinue
if (-not $mvnCmd) { $mvnCmd = Get-Command 'mvn' -ErrorAction SilentlyContinue }
if (-not $mvnCmd) { throw 'Maven (mvn) was not found on PATH.' }
$mvn = $mvnCmd.Source
$basePath = $env:Path

if (-not $SkipDependencyInstall) {
    Write-Host '== Installing starbeam-platform 1.1 (+ engine/core/parent) into the local Maven repository (offline)'
    $previous = $ErrorActionPreference
    $ErrorActionPreference = 'Continue'
    & $mvn -o -q -f (Join-Path $root 'pom.xml') -pl starbeam-platform -am install '-DskipTests'
    $installCode = $LASTEXITCODE
    $ErrorActionPreference = $previous
    if ($installCode -ne 0) { throw "starbeam-platform install failed (exit $installCode)" }
}

$jdk21 = Find-Jdk 21
$jdk25 = Find-Jdk 25
Write-Host "JDK 21 toolchain: $jdk21"
Write-Host "JDK 25 toolchain: $jdk25"
if (-not $jdk21) { throw 'No JDK 21+ found (needed to compile against SpongeAPI 11.0.0, class file 65).' }

$results = New-Object System.Collections.Generic.List[object]
$failed = $false

foreach ($prof in $Profiles) {
    if (-not $matrix.Contains($prof)) { throw "Unknown profile '$prof'. Known: $($matrix.Keys -join ', ')" }
    $m = $matrix[$prof]
    $jdk = if ($m.jdk -ge 25) { $jdk25 } else { $jdk21 }
    $jarName = "Starbeam-$version-sponge-mc$($m.mc).jar"
    $targetJar = Join-Path $here "target\$jarName"
    $destJar = Join-Path $outDir $jarName
    if (-not $jdk) {
        Write-Host "== [SKIP] $prof : no JDK $($m.jdk)+ available"
        $results.Add([pscustomobject]@{ Profile = $prof; Mc = $m.mc; Api = $m.api; Release = $m.release; Jdk = "missing($($m.jdk))"; Status = 'SKIPPED'; Size = ''; Sha256 = ''; Jar = '' })
        continue
    }
    $env:JAVA_HOME = $jdk
    $env:Path = (Join-Path $jdk 'bin') + ';' + $basePath
    Write-Host "== [$prof] MC $($m.mc), SpongeAPI $($m.api), release $($m.release), JDK $(Get-JdkMajor $jdk)"
    if (Test-Path -LiteralPath $destJar) { Remove-Item -LiteralPath $destJar -Force }
    if (Test-Path -LiteralPath $targetJar) { Remove-Item -LiteralPath $targetJar -Force }
    $mvnArgs = @('-q', '-f', $pom, "-P$prof", 'clean', 'package')
    if ($SkipTests) { $mvnArgs += '-DskipTests' }
    $previous = $ErrorActionPreference
    $ErrorActionPreference = 'Continue'
    $buildOutput = @(& $mvn @mvnArgs 2>&1 | ForEach-Object { "$_" })
    $code = $LASTEXITCODE
    $ErrorActionPreference = $previous
    $buildOutput | Select-Object -Last 30 | ForEach-Object { Write-Host $_ }
    if ($code -ne 0 -or -not (Test-Path -LiteralPath $targetJar)) {
        Write-Host "== [FAIL] $prof : mvn exit $code, jar present: $(Test-Path -LiteralPath $targetJar)"
        $failed = $true
        $results.Add([pscustomobject]@{ Profile = $prof; Mc = $m.mc; Api = $m.api; Release = $m.release; Jdk = (Get-JdkMajor $jdk); Status = 'FAILED'; Size = ''; Sha256 = ''; Jar = '' })
        continue
    }
    Copy-Item -LiteralPath $targetJar -Destination $destJar -Force
    $sha = (Get-FileHash -LiteralPath $destJar -Algorithm SHA256).Hash.ToLowerInvariant()
    $size = (Get-Item -LiteralPath $destJar).Length

    # --- verify jar structure -------------------------------------------------------------
    Add-Type -AssemblyName System.IO.Compression.FileSystem
    $zip = [System.IO.Compression.ZipFile]::OpenRead($destJar)
    try {
        $names = @($zip.Entries | ForEach-Object { $_.FullName })
        $required = @(
            'META-INF/sponge_plugins.json',
            'config.yml',
            'lang/en.yml',
            'lang/zh-CN.yml',
            'dev/starbeam/sponge/StarbeamSpongePlugin.class',
            'dev/starbeam/sponge/SpongePlatformWorld.class',
            'dev/starbeam/sponge/SpongeRegionsConfig.class',
            'dev/starbeam/sponge/StarbeamCommand.class',
            'dev/starbeam/sponge/SpongeVisualizationSink.class',
            'dev/starbeam/platform/PlatformHost.class',
            'dev/starbeam/platform/PlatformService.class',
            'dev/starbeam/platform/PlatformRegion.class',
            'dev/starbeam/platform/PlatformServiceConfig.class',
            'dev/starbeam/platform/RegionSpec.class',
            'dev/starbeam/platform/command/PlatformCommandService.class',
            'dev/starbeam/platform/command/PlatformSelfTest.class',
            'dev/starbeam/platform/perf/PlatformPerfTracker.class',
            'dev/starbeam/platform/audit/GlassHouseAudit.class',
            'dev/starbeam/platform/audit/VisualizationData.class',
            'dev/starbeam/platform/i18n/PlatformMessages.class',
            'dev/starbeam/bridge/SyncCoalescer.class',
            'dev/starbeam/engine/runtime/StarbeamRuntime.class',
            'dev/starbeam/core/block/SealClass.class')
        $missing = @($required | Where-Object { $names -notcontains $_ })
        if ($missing.Count -gt 0) { throw "jar is missing required entries: $($missing -join ', ')" }
        $forbidden = @('org/spongepowered/api/Sponge.class', 'org/spongepowered/plugin/builtin/jvm/Plugin.class')
        $bundled = @($forbidden | Where-Object { $names -contains $_ })
        if ($bundled.Count -gt 0) { throw "SpongeAPI must be provided, but these classes were bundled: $($bundled -join ', ')" }
        $entry = $zip.GetEntry('META-INF/sponge_plugins.json')
        $reader = New-Object System.IO.StreamReader($entry.Open(), [System.Text.Encoding]::UTF8)
        try { $descriptor = $reader.ReadToEnd() | ConvertFrom-Json } finally { $reader.Dispose() }
        if ($descriptor.plugins[0].id -ne 'starbeam') { throw 'descriptor plugin id is not starbeam' }
        if ($descriptor.plugins[0].entrypoint -ne 'dev.starbeam.sponge.StarbeamSpongePlugin') { throw 'descriptor entrypoint mismatch' }
    } finally {
        $zip.Dispose()
    }

    Write-Host "== [OK] $prof -> $destJar ($size bytes, sha256 $sha)"
    $results.Add([pscustomobject]@{ Profile = $prof; Mc = $m.mc; Api = $m.api; Release = $m.release; Jdk = (Get-JdkMajor $jdk); Status = 'OK'; Size = $size; Sha256 = $sha; Jar = $destJar })
}

# --- summaries -------------------------------------------------------------------------------
$sumLines = New-Object System.Collections.Generic.List[string]
$summary = New-Object System.Collections.Generic.List[string]
$summary.Add("Starbeam $version Sponge adapter - build summary")
$summary.Add("Built (local time): $(Get-Date -Format 'yyyy-MM-dd HH:mm:ss zzz')")
$summary.Add("JDK 21 toolchain: $jdk21")
$summary.Add("JDK 25 toolchain: $jdk25")
$summary.Add("Maven: $mvn")
$summary.Add("")
$fmt = '{0,-9} {1,-8} {2,-22} {3,-7} {4,-4} {5,-6} {6,10}  {7}'
$summary.Add(($fmt -f 'PROFILE', 'MC', 'SPONGEAPI', 'RELEASE', 'JDK', 'STATUS', 'BYTES', 'SHA-256'))
foreach ($r in $results) {
    $summary.Add(($fmt -f $r.Profile, $r.Mc, $r.Api, $r.Release, $r.Jdk, $r.Status, $r.Size, $r.Sha256))
    if ($r.Status -eq 'OK') {
        $sumLines.Add("$($r.Sha256)  Starbeam-$version-sponge-mc$($r.Mc).jar")
    }
}
$utf8 = New-Object System.Text.UTF8Encoding($false)
[System.IO.File]::WriteAllLines((Join-Path $outDir 'build-summary.txt'), $summary.ToArray(), $utf8)
[System.IO.File]::WriteAllLines((Join-Path $outDir 'SHA256SUMS.txt'), $sumLines.ToArray(), $utf8)

Write-Host ''
Write-Host ($summary -join [Environment]::NewLine)
Write-Host ''
Write-Host "Summary written to $(Join-Path $outDir 'build-summary.txt')"
if ($failed) { exit 1 }
