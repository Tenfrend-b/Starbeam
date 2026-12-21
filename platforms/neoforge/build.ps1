# Starbeam 1.1 NeoForge adapter build.
#
# Compiles the version-specific adapter sources with plain javac (no Gradle) against the official
# NeoForge server toolchain installed under .cache/servers/<neoForgeVersion>/ (see
# tools/install-neoforge-server.ps1), then packages a self-contained mod jar:
#   - our dev.starbeam.neoforge.* wiring classes (thin: world views + event/command glue)
#   - shaded starbeam-platform (shared multi-region service: commands, archive, i18n, perf, audit)
#     + starbeam-engine + starbeam-core + starbeam-bridge (pure Java 17; platform jar embeds lang yml)
#   - META-INF/mods.toml (1.20.1/1.20.4) or META-INF/neoforge.mods.toml (1.20.6/26.x)
#
# Usage (from anywhere):
#   powershell -NoProfile -ExecutionPolicy Bypass -File platforms\neoforge\build.ps1
#   ... -Versions 1.20.1,26.3
#   ... -Jdk17 'C:\Program Files\Java\jdk-17' -Jdk21 'C:\Program Files\Zulu\zulu-21' -Jdk25 'C:\...\jdk-25.0.5.1'
#
# Prerequisites: JDK17/21/25, starbeam-platform/-engine/-core built
# (`mvn -o -q -pl starbeam-platform -am package -DskipTests`), and the server installs done
# (tools/install-neoforge-server.ps1, which needs the local BMCLAPI mirror proxy).
param(
    [string[]]$Versions = @('1.20.1', '1.20.4', '1.20.6', '26.1.2', '26.2', '26.3'),
    [string]$Jdk17 = 'C:\Program Files\Java\jdk-17',
    [string]$Jdk21 = 'C:\Program Files\Zulu\zulu-21',
    [string]$Jdk25 = ''
)
$ErrorActionPreference = 'Stop'
$My = $PSScriptRoot
$Repo = (Resolve-Path (Join-Path $My '..\..')).Path
if (-not $Jdk25) { $Jdk25 = Join-Path $My '.cache\jdk25\jdk-25.0.5.1' }
$OutDir = Join-Path $My 'build'
$BuildRoot = Join-Path $My '.cache\build'
$Upstream = @(
    (Join-Path $Repo 'starbeam-core\target\starbeam-core-1.1.jar'),
    (Join-Path $Repo 'starbeam-engine\target\starbeam-engine-1.1.jar'),
    (Join-Path $Repo 'starbeam-bridge\target\starbeam-bridge-1.1.jar'),
    (Join-Path $Repo 'starbeam-platform\target\starbeam-platform-1.1.jar')
)

# mcVersion -> server install dir / jar name / source sets / JDK / Java release.
$Catalog = [ordered]@{
    '1.20.1' = @{ server = '1.20.1-47.1.106'; jar = 'Starbeam-1.1-neoforge-mc1.20.1.jar'; flavor = 'flavor-1.20.1'; world = 'legacy'; resources = 'mc1.20.1'; jdk = '17'; release = '17' }
    '1.20.4' = @{ server = '20.4.253'; jar = 'Starbeam-1.1-neoforge-mc1.20.4.jar'; flavor = 'flavor-1.20.4'; world = 'modern'; resources = 'mc1.20.4'; jdk = '17'; release = '17' }
    '1.20.6' = @{ server = '20.6.144'; jar = 'Starbeam-1.1-neoforge-mc1.20.6.jar'; flavor = 'flavor-1.20.6'; world = 'modern'; resources = 'mc1.20.6'; jdk = '21'; release = '21' }
    '26.1.2' = @{ server = '26.1.2.130'; jar = 'Starbeam-1.1-neoforge-mc26.1.2.jar'; flavor = 'flavor-26.x'; world = 'modern'; resources = 'mc26.1.2'; jdk = '25'; release = '25' }
    '26.2'   = @{ server = '26.2.0.95'; jar = 'Starbeam-1.1-neoforge-mc26.2.jar'; flavor = 'flavor-26.x'; world = 'modern'; resources = 'mc26.2'; jdk = '25'; release = '25' }
    '26.3'   = @{ server = '26.3'; jar = 'Starbeam-1.1-neoforge-mc26.3.jar'; flavor = 'flavor-26.x'; world = 'modern'; resources = 'mc26.3'; jdk = '25'; release = '25' }
}

Add-Type -AssemblyName System.IO.Compression.FileSystem
New-Item -ItemType Directory -Force -Path $OutDir, $BuildRoot | Out-Null

# Embed the shared platform i18n presets as a generated Java class (FML's mod class loader does not
# expose mod-jar /lang/*.yml resources to PlatformMessages.getResourceAsStream; see the generator).
$genLang = Join-Path $BuildRoot 'gen\dev\starbeam\neoforge\NeoForgeBundledLang.java'
& python (Join-Path $My 'tools\gen_lang_embed.py') $Repo $genLang
if ($LASTEXITCODE -ne 0 -or -not (Test-Path $genLang)) { throw 'failed to generate NeoForgeBundledLang.java from platform lang presets' }

function Get-Jdk([string]$which) {
    $base = switch ($which) { '17' { $Jdk17 } '21' { $Jdk21 } '25' { $Jdk25 } default { throw "unknown JDK $which" } }
    if (-not (Test-Path (Join-Path $base 'bin\javac.exe'))) { throw "JDK $which not found at $base" }
    return $base
}

function Expand-Upstream([string]$classesDir) {
    foreach ($jar in $Upstream) {
        if (-not (Test-Path $jar)) { throw "missing upstream jar $jar (build starbeam-platform -am first)" }
        $zip = [System.IO.Compression.ZipFile]::OpenRead($jar)
        try {
            foreach ($e in $zip.Entries) {
                if ($e.FullName -notlike 'dev/starbeam/*' -or $e.FullName.EndsWith('/')) { continue }
                $dest = Join-Path $classesDir ($e.FullName -replace '/', '\')
                New-Item -ItemType Directory -Force -Path (Split-Path -Parent $dest) | Out-Null
                [System.IO.Compression.ZipFileExtensions]::ExtractToFile($e, $dest, $true)
            }
        } finally { $zip.Dispose() }
    }
}

$results = @()
foreach ($v in $Versions) {
    if (-not $Catalog.Contains($v)) { Write-Warning "unknown target '$v'"; continue }
    $c = $Catalog[$v]
    $serverDir = Join-Path $My (".cache\servers\" + $c.server)
    if (-not (Test-Path (Join-Path $serverDir 'libraries'))) {
        Write-Warning "SKIP $v : server toolchain not installed at $serverDir (run tools/install-neoforge-server.ps1 -Version $($c.server))"
        $results += [pscustomobject]@{ MC = $v; Status = 'SKIPPED'; Jar = ''; Size = 0; Sha256 = ''; Note = 'no server toolchain' }
        continue
    }
    $jdk = Get-Jdk $c.jdk
    $classes = Join-Path $BuildRoot ($v + '\classes')
    if (Test-Path $classes) { Remove-Item -Recurse -Force $classes }
    New-Item -ItemType Directory -Force -Path $classes | Out-Null

    # 1. shade the pure-Java runtime (starbeam-core, starbeam-engine, starbeam-platform)
    Expand-Upstream $classes

    # 2. compile the adapter sources against the official NeoForge server classpath
    # The NeoForge installers keep several representations of the Minecraft server jar side by side.
    # 26.x: minecraft-server-patched-*.jar is the deobfuscated NeoForge-patched jar.
    # 20.4/20.6: *-srg.jar is the Mojang-named (deobfuscated) jar; *-slim/-unpacked are obfuscated.
    # 1.20.1: *-srg.jar is the SRG-named legacy runtime jar.
    # Put the deobfuscated jar FIRST on the classpath and drop the obfuscated duplicates, otherwise
    # javac resolves net.minecraft.* from a slim/unpacked jar that lacks readable method names.
    $allJars = @(Get-ChildItem (Join-Path $serverDir 'libraries') -Recurse -Filter *.jar | Sort-Object FullName)
    $deobfFirst = @($allJars | Where-Object { $_.Name -match '^minecraft-server-patched.*\.jar$' -or $_.Name -match '-srg\.jar$' })
    $restJars = @($allJars | Where-Object { $deobfFirst -notcontains $_ -and $_.Name -notmatch '-(slim|unpacked|extra)\.jar$' })
    $cpParts = @()
    foreach ($j in @($deobfFirst + $restJars)) {
        $cpParts += $j.FullName.Substring($serverDir.Length + 1).Replace('\', '/')
    }
    $cpParts += $Upstream
    $cp = $cpParts -join ';'
    $srcRoot = Join-Path $My 'src'
    $srcs = @()
    foreach ($d in @('shared', $c.world, $c.flavor)) {
        $srcs += (Get-ChildItem (Join-Path $srcRoot "$d\java") -Recurse -Filter *.java | Sort-Object FullName | ForEach-Object { $_.FullName })
    }
    $srcs += $genLang
    $javac = Join-Path $jdk 'bin\javac.exe'
    Write-Output "== $v : javac (JDK $($c.jdk), release $($c.release)), $($srcs.Count) sources, $($cpParts.Count) cp entries =="
    $savedEap = $ErrorActionPreference
    Push-Location $serverDir
    try {
        # Windows PowerShell 5.1 turns native stderr into terminating errors when EAP=Stop.
        $ErrorActionPreference = 'Continue'
        & $javac '-encoding' 'UTF-8' '--release' $c.release '-nowarn' '-cp' $cp '-d' $classes @srcs 2>&1 | ForEach-Object { Write-Output $_ }
        $code = $LASTEXITCODE
    } finally { Pop-Location; $ErrorActionPreference = $savedEap }
    if ($code -ne 0) {
        $results += [pscustomobject]@{ MC = $v; Status = 'COMPILE_FAILED'; Jar = ''; Size = 0; Sha256 = ''; Note = "javac exit $code" }
        continue
    }

    # 3. resources: META-INF/mods.toml or META-INF/neoforge.mods.toml (+ manifest)
    Copy-Item (Join-Path $srcRoot "resources\$($c.resources)\*") $classes -Recurse -Force
    $manifest = Join-Path $BuildRoot ($v + '\MANIFEST.MF')
    @(
        'Manifest-Version: 1.0'
        'Implementation-Title: Starbeam NeoForge Adapter'
        'Implementation-Version: 1.1'
        'Implementation-Vendor: Starbeam Project'
    ) | Set-Content -Path $manifest -Encoding ASCII

    # 4. jar
    $outJar = Join-Path $OutDir $c.jar
    if (Test-Path $outJar) { Remove-Item -Force $outJar }
    & (Join-Path $jdk 'bin\jar.exe') '--create' '--file' $outJar '--manifest' $manifest '-C' $classes '.' | Out-Null
    if ($LASTEXITCODE -ne 0) {
        $results += [pscustomobject]@{ MC = $v; Status = 'JAR_FAILED'; Jar = ''; Size = 0; Sha256 = ''; Note = "jar exit $LASTEXITCODE" }
        continue
    }
    $sha = (Get-FileHash -Algorithm SHA256 $outJar).Hash.ToLower()
    $size = (Get-Item $outJar).Length
    $results += [pscustomobject]@{ MC = $v; Status = 'BUILT'; Jar = $c.jar; Size = $size; Sha256 = $sha; Note = '' }
    Write-Output ("   -> $outJar ($size bytes, sha256 $sha)")
}

Write-Output ''
Write-Output '=== BUILD SUMMARY ==='
$results | Format-Table -AutoSize | Out-String -Width 240 | Write-Output
$built = @($results | Where-Object { $_.Status -eq 'BUILT' })
if ($built.Count -gt 0) {
    $lines = @($built | ForEach-Object { "$($_.Sha256)  $($_.Jar)" })
    Set-Content -Path (Join-Path $OutDir 'SHA256SUMS.txt') -Value $lines -Encoding ASCII
    $report = @("# NeoForge adapter build report", "time: $(Get-Date -Format o)", "repo: $Repo", "jdk17: $Jdk17", "jdk21: $Jdk21", "jdk25: $Jdk25", "") + ($results | ForEach-Object { "{0}: {1} {2} size={3} sha256={4} {5}" -f $_.MC, $_.Status, $_.Jar, $_.Size, $_.Sha256, $_.Note })
    Set-Content -Path (Join-Path $OutDir 'BUILD-REPORT.txt') -Value $report -Encoding UTF8
}
if (@($results | Where-Object { $_.Status -ne 'BUILT' }).Count -gt 0) { exit 1 }
