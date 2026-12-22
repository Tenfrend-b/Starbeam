# Higher-repetition baseline pass for the 14 small/medium shapes: W=2, R=5 (median of 5 formal runs).
# The first pass (run_baseline.ps1) used W=1,R=2; sub-5 ms timings are noisy under co-tenant load,
# so this pass gives a stabler median for the 11 newly covered shapes (and box10/box16/net4).
# Writes only under results/kernel-mincap-all/ (tags: baseline_small_r5_<engine>).
param(
    [string[]]$Engines = @('gc5', 'northstar', 'adastra', 'beyondoxygen')
)
$ErrorActionPreference = 'Stop'
$Engines = @($Engines | ForEach-Object { $_ -split ',' } | Where-Object { $_ -ne '' })
$suite = Split-Path -Parent (Split-Path -Parent (Split-Path -Parent $PSScriptRoot))
Set-Location $suite
$core = '..\starbeam\starbeam-core\target\starbeam-core-1.1.jar'
$engine = '..\starbeam\starbeam-engine\target\starbeam-engine-1.1.jar'
$fastutil = 'harness\lib\fastutil-8.5.9.jar'
$cp = "harness\out;$core;$engine;$fastutil"
$jvm = @('-Xmx4g', '-XX:+UseSerialGC')
$root = 'results\kernel-mincap-all'
$small = 'box5,box8,box10,box12,box16,box18,box32,hall_x,hall_y,hall_z,sphere9,utube,net4,dumbbell'
$failed = @()
foreach ($e in $Engines) {
    $tag = "baseline_small_r5_$e"
    $log = Join-Path $root "logs\$tag.log"
    $sw = [System.Diagnostics.Stopwatch]::StartNew()
    Write-Host "[baseline-r5] engine=$e geos=14 W=2 R=5 start=$(Get-Date -Format HH:mm:ss)"
    & java @jvm -cp $cp bench.Main --mode run --engine $e --caps minimal --preset baseline-only `
        --geometries $small --warmups 2 --reps 5 `
        --out (Join-Path $root "raw\$tag.csv") `
        --summary-out (Join-Path $root "summary\$tag.csv") `
        --validation-out (Join-Path $root "validation\$tag.csv") `
        --out-dir (Join-Path $root "runstate\$tag") 2>&1 | Tee-Object -FilePath $log | ForEach-Object { Write-Host $_ }
    if ($LASTEXITCODE -ne 0) { $failed += $tag; Write-Host "[baseline-r5] WARNING: $tag exit $LASTEXITCODE" }
    $sw.Stop(); Write-Host "[baseline-r5] $tag done in $([math]::Round($sw.Elapsed.TotalSeconds,1))s"
}
if ($failed.Count -gt 0) { exit 1 }
Write-Host "[baseline-r5] DONE at $(Get-Date -Format HH:mm:ss)"
