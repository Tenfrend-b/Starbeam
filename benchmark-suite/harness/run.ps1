# Kernel benchmark driver for benchmark-suite.
# Compiles harness/src/main/java/bench/*.java, exports geometries + workloads metadata,
# runs each engine in its own JVM, merges parts into results/kernel/{raw,summary,validation,matrix}.csv
# and regenerates results/kernel/summary.md.
#
# Requirements: Java 21 on PATH (starbeam-core-1.0.jar is class-file version 65).
# Usage (from anywhere):
#   pwsh -File harness\run.ps1                        # full matrix, all 6 engines
#   pwsh -File harness\run.ps1 -Engines starbeam      # one engine (isolated JIT/GC)
#   pwsh -File harness\run.ps1 -Preset quick          # smaller matrix for smoke tests
#   pwsh -File harness\run.ps1 -MainArgs '--geometries box10,box16 --warmups 1 --reps 1'
#
# JVM flags: -Xmx4g -XX:+UseSerialGC for every engine (same flags for all runners).
# SerialGC keeps the huge humongous long[] allocations of shell64/128/200 from turning into
# multi-second G1 pauses and makes repeated rebuild timings match the standalone Shell200Probe
# (~0.7-1.0 s vs 2.5-3.0 s under default G1). See harness/README.md.
param(
    [string[]]$Engines = @('starbeam', 'gc5', 'northstar', 'adastra', 'beyondoxygen', 'naive'),
    [string]$Preset = 'full',
    [switch]$SkipCompile,
    [switch]$SkipExport,
    [switch]$SkipMerge,
    [string]$MainArgs = '',
    [string]$JvmArgs = '-Xmx4g -XX:+UseSerialGC'
)
$ErrorActionPreference = 'Stop'
$harness = $PSScriptRoot
$suite = Split-Path -Parent $harness
$project = Split-Path -Parent $suite
Set-Location $suite

$core = Join-Path $project 'starbeam\starbeam-core\target\starbeam-core-1.0.jar'
$engine = Join-Path $project 'starbeam\starbeam-engine\target\starbeam-engine-1.0.jar'
$fastutil = Join-Path $harness 'lib\fastutil-8.5.9.jar'
foreach ($j in @($core, $engine, $fastutil)) {
    if (-not (Test-Path $j)) { throw "missing dependency: $j" }
}
$outDir = Join-Path $harness 'out'
if (-not $SkipCompile) {
    New-Item -ItemType Directory -Force -Path $outDir | Out-Null
    $files = Get-ChildItem (Join-Path $harness 'src\main\java\bench\*.java') | ForEach-Object { $_.FullName }
    & javac -encoding UTF-8 -cp "$core;$engine;$fastutil" -d $outDir $files
    if ($LASTEXITCODE -ne 0) { throw 'javac failed' }
    Write-Host "[run.ps1] compiled $($files.Count) source files"
}
$runCp = "$outDir;$core;$engine;$fastutil"
$parts = Join-Path $suite 'results\kernel\parts'
$logs = Join-Path $suite 'results\kernel\logs'
New-Item -ItemType Directory -Force -Path $parts, $logs | Out-Null

if (-not $SkipExport) {
    & java -Xmx2g -cp $runCp bench.Main --mode export-geometries
    if ($LASTEXITCODE -ne 0) { throw 'export-geometries failed' }
}

$jvm = @($JvmArgs -split '\s+' | Where-Object { $_ -ne '' })
$extra = @()
if ($MainArgs.Trim().Length -gt 0) { $extra = @($MainArgs -split '\s+' | Where-Object { $_ -ne '' }) }

$failed = @()
foreach ($e in $Engines) {
    $raw = Join-Path $parts "raw_$e.csv"
    $sum = Join-Path $parts "summary_$e.csv"
    $val = Join-Path $parts "validation_$e.csv"
    $log = Join-Path $logs "run_$e.log"
    $sw = [System.Diagnostics.Stopwatch]::StartNew()
    Write-Host "[run.ps1] engine=$e preset=$Preset ..."
    & java @jvm -cp $runCp bench.Main --mode run --engine $e --preset $Preset --out $raw --summary-out $sum --validation-out $val @extra 2>&1 |
        Tee-Object -FilePath $log | ForEach-Object { Write-Host $_ }
    $code = $LASTEXITCODE
    $sw.Stop()
    if ($code -ne 0) {
        $failed += $e
        Write-Host "[run.ps1] WARNING: engine $e exited with code $code after $([math]::Round($sw.Elapsed.TotalSeconds,1))s; log: $log"
    } else {
        Write-Host "[run.ps1] engine $e done in $([math]::Round($sw.Elapsed.TotalSeconds,1))s"
    }
}

if (-not $SkipMerge) {
    & java -Xmx2g -cp $runCp bench.Main --mode merge --parts-dir $parts
    if ($LASTEXITCODE -ne 0) { throw 'merge failed' }
}
if ($failed.Count -gt 0) {
    Write-Host "[run.ps1] engines with failures: $($failed -join ', ')"
    exit 1
}
