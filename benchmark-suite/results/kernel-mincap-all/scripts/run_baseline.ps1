# Minimal-cap baseline for all 17 official geometries x 4 mod ports.
# Writes only under results/kernel-mincap-all/.
# Pattern (same as results/kernel-raised/mincap): small/medium 14 shapes W=1,R=2 (warm median);
# shell64/shell128/shell200 W=0,R=1 (cold single full pass, as in the existing mincap table).
# Mod ports only (gc5, northstar, adastra, beyondoxygen); no Starbeam engine is invoked.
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
$shell = 'shell64,shell128,shell200'
$failed = @()

function Invoke-Run([string]$engineName, [string]$tag, [string]$geos, [int]$warm, [int]$reps) {
    $log = Join-Path $root "logs\$tag.log"
    $runstate = Join-Path $root "runstate\$tag"
    New-Item -ItemType Directory -Force -Path $runstate | Out-Null
    $sw = [System.Diagnostics.Stopwatch]::StartNew()
    Write-Host "[baseline] engine=$engineName tag=$tag geos=$geos W=$warm R=$reps start=$(Get-Date -Format HH:mm:ss)"
    & java @jvm -cp $cp bench.Main --mode run --engine $engineName --caps minimal --preset baseline-only `
        --geometries $geos --warmups $warm --reps $reps `
        --out (Join-Path $root "raw\$tag.csv") `
        --summary-out (Join-Path $root "summary\$tag.csv") `
        --validation-out (Join-Path $root "validation\$tag.csv") `
        --out-dir $runstate 2>&1 | Tee-Object -FilePath $log | ForEach-Object { Write-Host $_ }
    if ($LASTEXITCODE -ne 0) { $failed += $tag; Write-Host "[baseline] WARNING: $tag exit $LASTEXITCODE log=$log" }
    $sw.Stop(); Write-Host "[baseline] $tag done in $([math]::Round($sw.Elapsed.TotalSeconds,1))s"
}

foreach ($e in $Engines) {
    Invoke-Run $e "baseline_small_$e" $small 1 2
    Invoke-Run $e "baseline_shell_$e" $shell 0 1
}

if ($failed.Count -gt 0) { Write-Host "[baseline] failures: $($failed -join ', ')"; exit 1 }
Write-Host "[baseline] DONE all engines at $(Get-Date -Format HH:mm:ss)"
