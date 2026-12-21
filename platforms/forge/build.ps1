#requires -Version 5.1
<#
  Starbeam 1.1 Forge adapter build -- plain javac against the Forge server runtime, no
  ForgeGradle / no reobfuscation, then a shaded distribution jar per Minecraft version.

  Why no Gradle: ForgeGradle dependency resolution against maven.minecraftforge.net was not
  reachable in this environment; the Forge installers (run once, see README "Provisioning")
  already contain every class needed to compile and run. Forge production runtimes use
  SRG-named vanilla methods for 1.20.1/1.20.4 (m_xxxxx_) and Mojang names for 1.20.6/26.x;
  src/srg/java/Compat.java vs src/official/java/Compat.java bridges that one difference.

  Usage (from anywhere):
    powershell -NoProfile -ExecutionPolicy Bypass -File platforms\forge\build.ps1
    powershell -NoProfile -ExecutionPolicy Bypass -File platforms\forge\build.ps1 -Versions 1.20.1,26.3
  Optional:
    -Versions   comma-separated subset of: 1.20.1,1.20.4,1.20.6,26.1.2,26.2,26.3 (default all)
    -ServerDir  override server dir; only valid with a single -Versions entry
    -OutDir     output directory (default: platforms\forge\build)
    -Jdk17 / -Jdk21 / -Jdk25  JDK homes (defaults: Program Files\Java\jdk-17,
                Program Files\Zulu\zulu-21, ..\neoforge\.cache\jdk25\jdk-25.0.5.1)
    -SkipDeps   do not run Maven when starbeam-platform/engine/core jars are missing
#>
param(
    [string[]]$Versions = @('1.20.1', '1.20.4', '1.20.6', '26.1.2', '26.2', '26.3'),
    [string]$ServerDir = '',
    [string]$OutDir = '',
    [string]$Jdk17 = 'C:\Program Files\Java\jdk-17',
    [string]$Jdk21 = 'C:\Program Files\Zulu\zulu-21',
    [string]$Jdk25 = '',
    [switch]$SkipDeps
)
$ErrorActionPreference = 'Stop'
# powershell.exe -File passes "-Versions a,b,c" as one string; split it here.
if ($Versions.Count -eq 1 -and $Versions[0] -match ',') { $Versions = @($Versions[0] -split ',' | ForEach-Object { $_.Trim() } | Where-Object { $_ }) }
$root = $PSScriptRoot
$repo = (Resolve-Path (Join-Path $root '..\..')).Path
if (-not $OutDir) { $OutDir = Join-Path $root 'build' }
New-Item -ItemType Directory -Force -Path $OutDir | Out-Null
if (-not $Jdk25) {
    foreach ($cand in @((Join-Path $root '..\neoforge\.cache\jdk25\jdk-25.0.5.1'),
                        (Join-Path $root '..\_scaffold\.jdk\jdk-25.0.5.1'),
                        (Join-Path $root '.cache\jdk25\jdk-25.0.5.1'))) {
        if (Test-Path (Join-Path $cand 'bin\javac.exe')) { $Jdk25 = (Resolve-Path $cand).Path; break }
    }
}
if ($Versions.Count -gt 1 -and $ServerDir) { throw '-ServerDir can only be used with a single -Versions entry' }

# ---- per-MC-version catalog ----------------------------------------------------------------
# server: path relative to platforms\forge (or absolute); legacy = SRG-named runtime,
# official = Mojang-named runtime; mcJar = the deobfuscated Minecraft jar inside libraries.
$Catalog = [ordered]@{
    '1.20.1' = @{ server = '..\..\..\benchmark-suite\servers\forge-northstar'; jdk = '17'; release = '17'; legacy = $true; flavor = 'srg'; mod = 'legacy-mod';
                  forge = '1.20.1-47.4.0'; mcJar = 'server-*-srg.jar'; loader = '[47,)'; forgeRange = '[47.4.0,48)'; mcRange = '[1.20.1,1.20.2)'; pack = '15' }
    '1.20.4' = @{ server = '.cache\servers\1.20.4-49.2.13'; jdk = '17'; release = '17'; legacy = $true; flavor = 'srg'; mod = 'legacy-mod';
                  forge = '1.20.4-49.2.13'; mcJar = 'server-*-srg.jar'; loader = '[49,)'; forgeRange = '[49.2.13,50)'; mcRange = '[1.20.4,1.20.5)'; pack = '22' }
    '1.20.6' = @{ server = '.cache\servers\1.20.6-50.2.17'; jdk = '21'; release = '21'; legacy = $false; flavor = 'official'; mod = 'legacy-mod';
                  forge = '1.20.6-50.2.17'; mcJar = 'server-*-official.jar'; loader = '[50,)'; forgeRange = '[50.2.17,51)'; mcRange = '[1.20.6,1.20.7)'; pack = '32' }
    '26.1.2' = @{ server = '.cache\servers\26.1.2-64.1.8'; jdk = '25'; release = '25'; legacy = $false; flavor = 'forge26'; mod = '';
                  forge = '26.1.2-64.1.8'; mcJar = 'server-*-unpacked.jar'; loader = '[64,)'; forgeRange = '[64.1.8,65)'; mcRange = '[26.1.2,26.2)'; pack = '64' }
    '26.2'   = @{ server = '.cache\servers\26.2-build'; jdk = '25'; release = '25'; legacy = $false; flavor = 'forge26'; mod = '';
                  forge = '26.2-65.1.10'; mcJar = 'server-*-unpacked.jar'; loader = '[65,)'; forgeRange = '[65.1.10,66)'; mcRange = '[26.2,26.3)'; pack = '65' }
    '26.3'   = @{ server = '.cache\servers\26.3-66.1.13'; jdk = '25'; release = '25'; legacy = $false; flavor = 'forge26'; mod = '';
                  forge = '26.3-66.1.13'; mcJar = 'server-*-unpacked.jar'; loader = '[66,)'; forgeRange = '[66.1.13,67)'; mcRange = '[26.3,26.4)'; pack = '66' }
}

function Get-Jdk([string]$which) {
    $base = switch ($which) { '17' { $Jdk17 } '21' { $Jdk21 } '25' { $Jdk25 } default { throw "unknown JDK $which" } }
    if (-not $base -or -not (Test-Path (Join-Path $base 'bin\javac.exe'))) { throw "JDK $which not found at '$base'; pass -Jdk$which" }
    return (Resolve-Path $base).Path
}

# ---- upstream pure-Java runtime jars --------------------------------------------------------
$depJars = @(
    @{ Name = 'starbeam-platform'; Path = (Join-Path $repo 'starbeam-platform\target\starbeam-platform-1.1.jar') },
    @{ Name = 'starbeam-engine';   Path = (Join-Path $repo 'starbeam-engine\target\starbeam-engine-1.1.jar') },
    @{ Name = 'starbeam-core';     Path = (Join-Path $repo 'starbeam-core\target\starbeam-core-1.1.jar') },
    @{ Name = 'starbeam-bridge';   Path = (Join-Path $repo 'starbeam-bridge\target\starbeam-bridge-1.1.jar') }
)
$missing = @($depJars | Where-Object { -not (Test-Path $_.Path) })
if ($missing.Count -gt 0) {
    if ($SkipDeps) { throw ("Missing dependency jars: " + (($missing | ForEach-Object { $_.Path }) -join ', ')) }
    Write-Host 'Building starbeam-platform (+engine/core) with Maven offline ...'
    Push-Location $repo
    try { & mvn -o -q -pl starbeam-platform -am package -DskipTests; if ($LASTEXITCODE -ne 0) { throw "mvn failed ($LASTEXITCODE)" } }
    finally { Pop-Location }
    $missing = @($depJars | Where-Object { -not (Test-Path $_.Path) })
    if ($missing.Count -gt 0) { throw ("Missing dependency jars after mvn: " + (($missing | ForEach-Object { $_.Path }) -join ', ')) }
}

Add-Type -AssemblyName System.IO.Compression.FileSystem
function Expand-JarShaded([string]$jarPath, [string]$dest) {
    $zip = [System.IO.Compression.ZipFile]::OpenRead($jarPath)
    try {
        foreach ($e in $zip.Entries) {
            if ($e.FullName.EndsWith('/')) { continue }
            if ($e.FullName -like 'META-INF/*' -or $e.FullName -eq 'module-info.class') { continue }
            $target = Join-Path $dest ($e.FullName -replace '/', '\')
            $dir = Split-Path $target -Parent
            if (-not (Test-Path $dir)) { New-Item -ItemType Directory -Force -Path $dir | Out-Null }
            [System.IO.Compression.ZipFileExtensions]::ExtractToFile($e, $target, $true)
        }
    } finally { $zip.Dispose() }
}

$results = @()
foreach ($v in $Versions) {
    if (-not $Catalog.Contains($v)) { Write-Warning "unknown target '$v'"; continue }
    $c = $Catalog[$v]
    $server = if ($ServerDir) { $ServerDir } else { Join-Path $root $c.server }
    if (-not (Test-Path $server)) {
        Write-Warning "SKIP $v : server toolchain not found at $server (see README Provisioning)"
        $results += [pscustomobject]@{ MC = $v; Status = 'SKIPPED'; Jar = ''; Size = 0; Sha256 = ''; Note = 'server toolchain not installed' }
        continue
    }
    $server = (Resolve-Path $server).Path
    $libs = Join-Path $server 'libraries'
    $jdk = Get-Jdk $c.jdk
    $javac = Join-Path $jdk 'bin\javac.exe'
    $jarTool = Join-Path $jdk 'bin\jar.exe'

    $primary = Get-ChildItem $libs -Recurse -Filter $c.mcJar | Sort-Object FullName | Select-Object -Last 1
    $univ = Get-ChildItem $libs -Recurse -Filter 'forge-*-universal.jar' | Sort-Object FullName | Select-Object -Last 1
    if (-not $primary) { Write-Warning "SKIP $v : no $($c.mcJar) under $libs"; $results += [pscustomobject]@{ MC = $v; Status = 'SKIPPED'; Jar = ''; Size = 0; Sha256 = ''; Note = "no $($c.mcJar)" }; continue }
    if (-not $univ) { Write-Warning "SKIP $v : no forge-*-universal.jar under $libs"; $results += [pscustomobject]@{ MC = $v; Status = 'SKIPPED'; Jar = ''; Size = 0; Sha256 = ''; Note = 'no universal jar' }; continue }

    # Compile classpath: the deobfuscated Minecraft jar first, then the Forge universal jar,
    # then every other library jar (FML, eventbus, log4j, datafixerupper, ...). Other copies of
    # the Minecraft/Forge server jar (bundled, unpacked, official, patched, shim) are excluded so
    # duplicate net.minecraft.* classes cannot shadow the chosen representation.
    $extraJars = Get-ChildItem $libs -Recurse -Filter *.jar |
        Where-Object {
            $_.FullName -ne $primary.FullName -and
            $_.FullName -ne $univ.FullName -and
            $_.FullName -notmatch '\\net\\minecraft\\server\\' -and
            $_.Name -notmatch '^forge-.*-(server|client|shim)\.jar$' -and
            $_.Name -notmatch '-sources\.jar$'
        } | ForEach-Object FullName
    $classpath = (@($primary.FullName, $univ.FullName) + $extraJars + @($depJars | ForEach-Object { $_.Path })) -join ';'

    $build = Join-Path $OutDir "work-$v"
    $classes = Join-Path $build 'classes'
    $stage = Join-Path $build 'stage'
    foreach ($d in @($build, $classes, $stage)) {
        if (Test-Path $d) { Remove-Item -Recurse -Force $d }
        New-Item -ItemType Directory -Force -Path $d | Out-Null
    }
    Set-Content -Path (Join-Path $build 'classpath.txt') -Value $classpath -Encoding UTF8

    # Sources: common adapter + the mapping-specific Compat (srg for 1.20.1/1.20.4, official otherwise).
    $srcRoot = Join-Path $root 'src'
    $srcs = @()
    $srcs += @(Get-ChildItem (Join-Path $srcRoot 'common\java') -Recurse -Filter *.java | ForEach-Object FullName)
    $flavor = $c.flavor
    $srcs += @(Get-ChildItem (Join-Path $srcRoot "$flavor\java") -Recurse -Filter *.java | ForEach-Object FullName)
    if ($c.mod) { $srcs += @(Get-ChildItem (Join-Path $srcRoot "$($c.mod)\java") -Recurse -Filter *.java | ForEach-Object FullName) }
    $srcs = @($srcs | Sort-Object)
    Write-Host "== $v : Forge $($c.forge), JDK $($c.jdk) (release $($c.release)), flavor=$flavor, $($srcs.Count) sources =="
    Write-Host "   MC jar: $($primary.FullName)"
    Write-Host "   Forge : $($univ.FullName)"
    $savedEap = $ErrorActionPreference
    try {
        # Windows PowerShell 5.1 turns native stderr into terminating errors when EAP=Stop.
        $ErrorActionPreference = 'Continue'
        & $javac --release $c.release -encoding UTF-8 -parameters -proc:none -Xlint:-options -cp $classpath -d $classes @srcs 2>&1 | ForEach-Object { Write-Output $_ }
        $code = $LASTEXITCODE
    } finally { $ErrorActionPreference = $savedEap }
    if ($code -ne 0) {
        Write-Warning "COMPILE_FAILED $v (javac exit $code)"
        $results += [pscustomobject]@{ MC = $v; Status = 'COMPILE_FAILED'; Jar = ''; Size = 0; Sha256 = ''; Note = "javac exit $code" }
        continue
    }

    # Resources: pack.mcmeta plus a per-version META-INF/mods.toml.
    Copy-Item -Force (Join-Path $srcRoot 'resources\pack.mcmeta') (Join-Path $classes 'pack.mcmeta')
    $metaInf = Join-Path $classes 'META-INF'
    New-Item -ItemType Directory -Force -Path $metaInf | Out-Null
    $modsToml = @(
        'modLoader="javafml"',
        "loaderVersion=`"$($c.loader)`"",
        'license="MIT"',
        'issueTrackerURL="https://example.invalid/starbeam/issues"',
        '',
        '[[mods]]',
        'modId="starbeam"',
        'version="1.1.0"',
        "displayName=`"Starbeam 1.1 (Forge $v)`"",
        'authors="Starbeam"',
        "description='''Starbeam 1.1 sealed-air detection for Forge $v. Embeds the pure-Java starbeam-platform host, scans a configurable overworld region (origin/size), ticks it on the server tick, forwards block-change events and exposes StarbeamPlatformAPI to other mods via dev.starbeam.forge.StarbeamForge.api().'''",
        '',
        '[[dependencies.starbeam]]',
        '    modId="forge"',
        '    mandatory=true',
        "    versionRange=`"$($c.forgeRange)`"",
        '    ordering="NONE"',
        '    side="BOTH"',
        '',
        '[[dependencies.starbeam]]',
        '    modId="minecraft"',
        '    mandatory=true',
        "    versionRange=`"$($c.mcRange)`"",
        '    ordering="NONE"',
        '    side="BOTH"'
    )
    Set-Content -Path (Join-Path $metaInf 'mods.toml') -Value $modsToml -Encoding ASCII

    # Stage: shaded upstream runtime + our classes/resources (mods.toml wins).
    foreach ($d in $depJars) { Expand-JarShaded $d.Path $stage }
    Copy-Item -Recurse -Force (Join-Path $classes '*') $stage
    if (-not (Test-Path (Join-Path $stage 'META-INF\mods.toml'))) { throw 'staging lost META-INF/mods.toml' }
    # Defensive: only our mods.toml may remain in META-INF (shaded jars had META-INF stripped already).

    $manifest = Join-Path $build 'MANIFEST.MF'
    $manifestLines = @(
        'Manifest-Version: 1.0',
        'Implementation-Title: Starbeam Forge Adapter',
        'Implementation-Version: 1.1.0',
        'Implementation-Vendor: Starbeam',
        'Specification-Title: starbeam',
        'Specification-Version: 1.1',
        'Specification-Vendor: Starbeam',
        "Built-With: javac --release $($c.release) against Forge $($c.forge) runtime ($flavor names)"
    )
    Set-Content -Path $manifest -Value $manifestLines -Encoding ASCII

    $outJar = Join-Path $OutDir ("Starbeam-1.1-forge-mc{0}.jar" -f $v)
    if (Test-Path $outJar) { Remove-Item -Force $outJar }
    & $jarTool --create --file $outJar --manifest $manifest -C $stage .
    if ($LASTEXITCODE -ne 0) {
        Write-Warning "JAR_FAILED $v (jar exit $LASTEXITCODE)"
        $results += [pscustomobject]@{ MC = $v; Status = 'JAR_FAILED'; Jar = ''; Size = 0; Sha256 = ''; Note = "jar exit $LASTEXITCODE" }
        continue
    }

    $fi = Get-Item $outJar
    $sha = (Get-FileHash -Algorithm SHA256 -Path $outJar).Hash
    $zip = [System.IO.Compression.ZipFile]::OpenRead($outJar)
    try {
        $names = @($zip.Entries | ForEach-Object { $_.FullName })
        $need = @('META-INF/mods.toml', 'META-INF/MANIFEST.MF', 'pack.mcmeta',
                  'dev/starbeam/forge/StarbeamForgeMod.class', 'dev/starbeam/forge/StarbeamForge.class',
                  'dev/starbeam/forge/Compat.class', 'dev/starbeam/platform/PlatformHost.class',
                  'dev/starbeam/engine/SealEngine.class', 'dev/starbeam/core/block/SealClass.class')
        $missingEntries = @($need | Where-Object { $names -notcontains $_ })
        $adapterCount = @($names | Where-Object { $_ -like 'dev/starbeam/forge/*' }).Count
    } finally { $zip.Dispose() }
    if ($missingEntries.Count -gt 0) { Write-Warning "jar $v missing expected entries: $($missingEntries -join ', ')" }
    $note = if ($missingEntries.Count -gt 0) { 'missing: ' + ($missingEntries -join ',') } else { "adapterClasses=$adapterCount" }
    $results += [pscustomobject]@{ MC = $v; Status = 'BUILT'; Jar = $fi.Name; Size = $fi.Length; Sha256 = $sha; Note = $note }
    Write-Host ("   -> {0} ({1:N0} bytes, SHA256 {2})" -f $outJar, $fi.Length, $sha)
}

Write-Host ''
Write-Host '=== BUILD SUMMARY ==='
$results | Format-Table -AutoSize | Out-String -Width 240 | Write-Host
$built = @($results | Where-Object { $_.Status -eq 'BUILT' })
if ($built.Count -gt 0) {
    $lines = @($built | ForEach-Object { "$($_.Sha256)  $($_.Jar)" })
    Set-Content -Path (Join-Path $OutDir 'SHA256SUMS.txt') -Value $lines -Encoding ASCII
    $report = @("# Starbeam 1.1 Forge adapter build report", "time: $(Get-Date -Format o)", "repo: $repo", "jdk17: $Jdk17", "jdk21: $Jdk21", "jdk25: $Jdk25", "") + ($results | ForEach-Object { "{0}: {1} {2} size={3} sha256={4} {5}" -f $_.MC, $_.Status, $_.Jar, $_.Size, $_.Sha256, $_.Note })
    Set-Content -Path (Join-Path $OutDir 'BUILD-REPORT.txt') -Value $report -Encoding UTF8
}
if (@($results | Where-Object { $_.Status -ne 'BUILT' }).Count -gt 0) { exit 1 }



