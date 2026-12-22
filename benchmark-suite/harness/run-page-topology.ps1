# Starbeam 1.1 pre-probe: 16^3 page topology of A for the 17 geometries + synthetic stress shapes.
# Writes ONLY to results/v1.1/ (page_topology.csv, pages.csv). No engine/mod/server involved.
# Usage: powershell -NoProfile -ExecutionPolicy Bypass -File harness\run-page-topology.ps1
param(
    [string]$OutDir = 'results/v1.1',
    [switch]$SkipCompile
)
$ErrorActionPreference = 'Stop'
$harness = $PSScriptRoot
$suite = Split-Path -Parent $harness
$project = Split-Path -Parent $suite
Set-Location $suite
$core = Join-Path $project 'starbeam\starbeam-core\target\starbeam-core-1.0.jar'
$engine = Join-Path $project 'starbeam\starbeam-engine\target\starbeam-engine-1.0.jar'
$fastutil = Join-Path $harness 'lib\fastutil-8.5.9.jar'
if (-not $SkipCompile) {
    & javac -encoding UTF-8 -cp "$core;$engine;$fastutil" -d (Join-Path $harness 'out') (Get-ChildItem (Join-Path $harness 'src\main\java\bench\*.java') | ForEach-Object { $_.FullName })
    if ($LASTEXITCODE -ne 0) { throw 'javac failed' }
}
& java -Xmx3g -cp "$(Join-Path $harness 'out');$core;$engine;$fastutil" bench.PageTopologyProbe $OutDir
if ($LASTEXITCODE -ne 0) { throw 'PageTopologyProbe failed' }
Write-Host "[run-page-topology] done -> $OutDir"
