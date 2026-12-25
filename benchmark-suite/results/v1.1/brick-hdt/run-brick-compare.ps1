param(
    [switch]$SkipBuild,
    [string]$OutDir = $PSScriptRoot
)

$ErrorActionPreference = 'Stop'
$root = (Resolve-Path (Join-Path $PSScriptRoot '..\..\..\..')).Path
$air = Join-Path $root '..\airtight-engine\dist\airtight-engine-1.0.0.jar'
$cp = Join-Path $root 'starbeam-engine\target\classes'
$jvm = @('-Xmx4g', '-XX:+UseZGC', '-XX:+AlwaysPreTouch', '-Xms4g', '-Xmx4g')

if (-not $SkipBuild) {
    Push-Location $root
    try { & mvn -o -q -pl starbeam-engine -am -DskipTests compile } finally { Pop-Location }
    if ($LASTEXITCODE -ne 0) { throw 'mvn compile failed' }
}
if (-not (Test-Path -LiteralPath $air)) { throw "airtight jar not found: $air" }
New-Item -ItemType Directory -Force -Path $OutDir | Out-Null

Push-Location $root
try {
    Write-Host 'Starbeam brick-HDT single-cell benchmark...'
    & java @jvm -cp $cp dev.starbeam.engine.brick.BrickMain benchmark `
        --out (Join-Path $OutDir 'starbeam-bench.json') `
        --markdown (Join-Path $OutDir 'starbeam-bench.md') `
        *> (Join-Path $OutDir 'starbeam-bench.log')
    if ($LASTEXITCODE -ne 0) { throw 'starbeam benchmark failed' }
    Write-Host 'airtight single-cell benchmark...'
    & java @jvm -jar $air benchmark `
        --out (Join-Path $OutDir 'airtight-bench.json') `
        --markdown (Join-Path $OutDir 'airtight-bench.md') `
        *> (Join-Path $OutDir 'airtight-bench.log')
    if ($LASTEXITCODE -ne 0) { throw 'airtight benchmark failed' }
    Write-Host 'Starbeam brick-HDT batch benchmark...'
    & java @jvm -cp $cp dev.starbeam.engine.brick.BrickMain batchbench `
        --out (Join-Path $OutDir 'starbeam-batch.json') `
        --markdown (Join-Path $OutDir 'starbeam-batch.md') `
        *> (Join-Path $OutDir 'starbeam-batch.log')
    if ($LASTEXITCODE -ne 0) { throw 'starbeam batch benchmark failed' }
    Write-Host 'airtight batch benchmark...'
    & java @jvm -jar $air batchbench `
        --out (Join-Path $OutDir 'airtight-batch.json') `
        --markdown (Join-Path $OutDir 'airtight-batch.md') `
        *> (Join-Path $OutDir 'airtight-batch.log')
    if ($LASTEXITCODE -ne 0) { throw 'airtight batch benchmark failed' }
} finally {
    Pop-Location
}
Write-Host "Done. Raw JSON/MD/logs in $OutDir"
