# Warm-up pass for the three shell baselines (W=1,R=1): the first baseline pass
# (run_baseline.ps1) used W=0,R=1 for shell64/128/200 and the very first scan in each
# fresh JVM pays C1/C2 JIT + heap-growth costs (GC5 shell64 545 ms cold vs ~90 ms warm).
# This pass gives a JIT-warmed formal run for each shell (still --caps minimal, baseline-only).
# Writes only under results/kernel-mincap-all/.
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
$failed = @()
foreach ($e in $Engines) {
    $tag = "baseline_shellwarm_$e"
    $log = Join-Path $root "logs\$tag.log"
    $sw = [System.Diagnostics.Stopwatch]::StartNew()
    Write-Host "[baseline-warm] engine=$e tag=$tag geos=shell64,shell128,shell200 W=1 R=1 start=$(Get-Date -Format HH:mm:ss)"
    & java @jvm -cp $cp bench.Main --mode run --engine $e --caps minimal --preset baseline-only `
        --geometries 'shell64,shell128,shell200' --warmups 1 --reps 1 `
        --out (Join-Path $root "raw\$tag.csv") `
        --summary-out (Join-Path $root "summary\$tag.csv") `
        --validation-out (Join-Path $root "validation\$tag.csv") `
        --out-dir (Join-Path $root "runstate\$tag") 2>&1 | Tee-Object -FilePath $log | ForEach-Object { Write-Host $_ }
    if ($LASTEXITCODE -ne 0) { $failed += $tag; Write-Host "[baseline-warm] WARNING: $tag exit $LASTEXITCODE" }
    $sw.Stop(); Write-Host "[baseline-warm] $tag done in $([math]::Round($sw.Elapsed.TotalSeconds,1))s"
}
if ($failed.Count -gt 0) { exit 1 }
Write-Host "[baseline-warm] DONE at $(Get-Date -Format HH:mm:ss)"
