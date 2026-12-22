# Relaxed-cap ("raised") kernel benchmark + cadence probe. Writes ONLY to results/kernel-raised/.
# Differs from run.ps1: --caps relaxed (mod caps = 8,000,000; Northstar still 128/tick & 20-tick cooldown),
# --preset raised (baseline, idle_1s, toggle_1, batch_wall K=256, batch_same_class K=64, dumbbell_plug),
# 10 geometries; per-engine JVM isolation; -Xmx4g -XX:+UseSerialGC + GC between runs.
# Feasibility rules (see Main.runEngine / README §12): top-skin-hole scenarios (toggle_1, batch_wall) are skipped
# for mod runners because relaxed caps turn any leak into an 8,000,000-cell exterior flood (38-65 s per scan);
# shell200 non-baseline mod scenarios are skipped; shell200 mod baseline is one pass (W=0/R=1 for GC5/AdAstra/beyond,
# W=1/R=1 for Northstar). Starbeam and naive run the full raised scenario set. Skipped combos -> skipped.csv.
param(
    [string[]]$Engines = @('starbeam', 'gc5', 'northstar', 'adastra', 'beyondoxygen', 'naive'),
    [switch]$SkipCompile,
    [switch]$SkipMatrix,
    [switch]$SkipCadence,
    [switch]$SkipInsights,
    [switch]$SkipMerge
)
$ErrorActionPreference = 'Stop'
# Windows PowerShell -File passes "a,b,c" as one string; normalise to an array.
$Engines = @($Engines | ForEach-Object { $_ -split ',' } | Where-Object { $_ -ne '' })
$harness = $PSScriptRoot
$suite = Split-Path -Parent $harness
$project = Split-Path -Parent $suite
Set-Location $suite
$core = Join-Path $project 'starbeam\starbeam-core\target\starbeam-core-1.0.jar'
$engine = Join-Path $project 'starbeam\starbeam-engine\target\starbeam-engine-1.0.jar'
$fastutil = Join-Path $harness 'lib\fastutil-8.5.9.jar'
$outDir = Join-Path $suite 'results\kernel-raised'
$parts = Join-Path $outDir 'parts'
$logs = Join-Path $outDir 'logs'
New-Item -ItemType Directory -Force -Path $parts, $logs | Out-Null
if (-not $SkipCompile) {
    & javac -encoding UTF-8 -cp "$core;$engine;$fastutil" -d (Join-Path $harness 'out') (Get-ChildItem (Join-Path $harness 'src\main\java\bench\*.java') | ForEach-Object { $_.FullName })
    if ($LASTEXITCODE -ne 0) { throw 'javac failed' }
    Write-Host '[run-raised] compiled'
}
$cp = "$(Join-Path $harness 'out');$core;$engine;$fastutil"
$jvm = @('-Xmx4g', '-XX:+UseSerialGC')
$geos = 'box5,box10,box16,box18,box32,net4,dumbbell,shell64,shell128,shell200'
$failed = @()
if (-not $SkipMatrix) {
    foreach ($e in $Engines) {
        $log = Join-Path $logs "raised_$e.log"
        $sw = [System.Diagnostics.Stopwatch]::StartNew()
        Write-Host "[run-raised] engine=$e caps=relaxed preset=raised ..."
        & java @jvm -cp $cp bench.Main --mode run --engine $e --caps relaxed --preset raised --geometries $geos `
            --out (Join-Path $parts "raw_$e.csv") --summary-out (Join-Path $parts "summary_$e.csv") --validation-out (Join-Path $parts "validation_$e.csv") `
            --out-dir $outDir 2>&1 | Tee-Object -FilePath $log | ForEach-Object { Write-Host $_ }
        if ($LASTEXITCODE -ne 0) { $failed += $e; Write-Host "[run-raised] WARNING: $e exit $LASTEXITCODE log=$log" }
        $sw.Stop(); Write-Host "[run-raised] engine $e done in $([math]::Round($sw.Elapsed.TotalSeconds,1))s"
    }
}
if (-not $SkipCadence) {
    $log = Join-Path $logs 'cadence.log'
    Write-Host '[run-raised] cadence probe (1200 ticks, 60 edit ticks, box10/net4/box16/shell64) ...'
    & java @jvm -cp $cp bench.Main --mode cadence --caps relaxed --out-dir $outDir 2>&1 | Tee-Object -FilePath $log | ForEach-Object { Write-Host $_ }
    if ($LASTEXITCODE -ne 0) { Write-Host "[run-raised] WARNING cadence exit $LASTEXITCODE log=$log"; $failed += 'cadence' }
}
if (-not $SkipInsights) {
    & java @jvm -cp $cp bench.RaisedInsights $outDir 2>&1 | ForEach-Object { Write-Host $_ }
    if ($LASTEXITCODE -ne 0) { $failed += 'insights'; Write-Host '[run-raised] WARNING insights failed' }
}
if (-not $SkipMerge) {
    & java @jvm -cp $cp bench.Main --mode merge --caps relaxed --out-dir $outDir --parts-dir $parts 2>&1 | ForEach-Object { Write-Host $_ }
    if ($LASTEXITCODE -ne 0) { throw 'raised merge failed' }
}
if ($failed.Count -gt 0) { Write-Host "[run-raised] failures: $($failed -join ', ')"; exit 1 }
Write-Host '[run-raised] done.'
