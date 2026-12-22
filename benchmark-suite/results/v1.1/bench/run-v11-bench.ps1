# Starbeam 1.1 performance/correctness probe (pure engine; no server, no mod).
# Defaults: uses the frozen snapshot jars in bench/lib and writes results/v1.1/perf.csv.
# Usage (from anywhere):
#   powershell -NoProfile -ExecutionPolicy Bypass -File results\v1.1\bench\run-v11-bench.ps1
#   powershell -NoProfile -ExecutionPolicy Bypass -File results\v1.1\bench\run-v11-bench.ps1 -Sections 200,batch256
#   powershell -NoProfile -ExecutionPolicy Bypass -File results\v1.1\bench\run-v11-bench.ps1 -UseCurrentBuild
param(
    [string]$OutCsv = 'results/v1.1/perf.csv',
    [string]$Log = 'results/v1.1/bench/v11-bench.log',
    [string]$Sections = 'all',
    [switch]$SkipCompile,
    [switch]$UseCurrentBuild
)
$ErrorActionPreference = 'Stop'
$bench = $PSScriptRoot
$v11 = Split-Path -Parent $bench
$suite = Split-Path -Parent (Split-Path -Parent $v11)
$project = Split-Path -Parent $suite
Set-Location $suite

if ($UseCurrentBuild) {
    # Version 1.1 artifacts: starbeam-engine-1.1.jar / starbeam-core-1.1.jar (the old -1.0.jar is stale).
    $engine = Join-Path $project 'starbeam\starbeam-engine\target\starbeam-engine-1.1.jar'
    $core = Join-Path $project 'starbeam\starbeam-core\target\starbeam-core-1.1.jar'
    Write-Host '[v11-bench] using current target jars (not the frozen snapshot)'
} else {
    $engine = Join-Path $bench 'lib\starbeam-engine-1.1-final.jar'
    $core = Join-Path $bench 'lib\starbeam-core-1.1-final.jar'
    Write-Host '[v11-bench] using frozen snapshot jars in bench/lib'
}
if (-not (Test-Path $engine) -or -not (Test-Path $core)) { throw "missing engine/core jar: $engine / $core" }
$outDir = Join-Path $bench 'out'
New-Item -ItemType Directory -Force -Path $outDir | Out-Null
$cp = "$engine;$core"

if (-not $SkipCompile) {
    & javac -encoding UTF-8 -cp $cp -d $outDir (Join-Path $bench 'V11Bench.java')
    if ($LASTEXITCODE -ne 0) { throw 'javac failed' }
}

$javaArgs = @('-Xmx3G', '-XX:+UseSerialGC', '-cp', "$outDir;$cp", 'dev.starbeam.engine.V11Bench', '--out', $OutCsv, '--sections', $Sections)
& java @javaArgs 2>&1 | Tee-Object -FilePath $Log
if ($LASTEXITCODE -ne 0) { throw "V11Bench failed with exit code $LASTEXITCODE (see $Log)" }
Write-Host "[v11-bench] done: $OutCsv (log: $Log); elapsed is printed by the probe"
