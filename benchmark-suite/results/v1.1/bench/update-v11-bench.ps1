# Targeted re-run after an engine update: runs the selected sections and (by default) replaces
# exactly those sections' rows in results/v1.1/perf.csv, leaving unaffected sections intact.
# The full frozen snapshot is still preferred for a coherent single-snapshot CSV; this is the
# fast path when only TINY_GROUP_CELLS / A+ candidate collection changed.
#
# Usage:
#   powershell -NoProfile -ExecutionPolicy Bypass -File results\v1.1\bench\update-v11-bench.ps1
#   powershell -NoProfile -ExecutionPolicy Bypass -File results\v1.1\bench\update-v11-bench.ps1 -Sections 200,batch256,box16,net4,sphere9,box10,pipegrid,dumbbell,incremental
#   ... -SkipMerge   (only write bench/out/update.csv + update.log; do not touch perf.csv)
param(
    [string]$Sections = '200,batch256,box10,box16,net4,sphere9,dumbbell,pipegrid,thinwall,archive,incremental',
    [switch]$UseCurrentBuild,
    [switch]$SkipMerge
)
$ErrorActionPreference = 'Stop'
$bench = $PSScriptRoot
$v11 = Split-Path -Parent $bench
$suite = Split-Path -Parent (Split-Path -Parent $v11)
Set-Location $suite
New-Item -ItemType Directory -Force -Path (Join-Path $bench 'out') | Out-Null
$updateCsv = 'results/v1.1/bench/out/update.csv'
$updateLog = 'results/v1.1/bench/out/update.log'
$run = Join-Path $bench 'run-v11-bench.ps1'
$runArgs = @('-Sections', $Sections, '-OutCsv', $updateCsv, '-Log', $updateLog)
if ($UseCurrentBuild) { $runArgs += '-UseCurrentBuild' }
& powershell -NoProfile -ExecutionPolicy Bypass -File $run @runArgs
if ($LASTEXITCODE -ne 0) { throw "targeted update run failed with exit code $LASTEXITCODE (see $updateLog)" }
if (-not $SkipMerge) {
    & python (Join-Path $bench 'merge-perf.py') 'results/v1.1/perf.csv' $updateCsv
    if ($LASTEXITCODE -ne 0) { throw 'merge-perf.py failed' }
    Write-Host "[v11-bench] merged $Sections into results/v1.1/perf.csv (update log: $updateLog)"
}
