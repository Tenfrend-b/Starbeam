# Minimal-cap edit-scenario coverage for the four mod ports (bench.MinCapExtra helper).
# Writes only under results/kernel-mincap-all/.
# Scenario menu (bench.MinCapExtra): idle_1s, toggle_1 (top-centre skin cell remove/restore),
#   batch_wall K=64 & K=256 (effective K truncated to topSkin count), batch_same_class K=64,
#   rate_sweep r=1 & r=4, dumbbell_plug (dumbbell only).
# Stages select geometry set + W/R. All runs use --caps minimal and --settle-cap 300000,
# -Xmx4g -XX:+UseSerialGC.
param(
    [string[]]$Engines = @('gc5', 'northstar', 'adastra', 'beyondoxygen'),
    [string[]]$Stages = @('small')
)
$ErrorActionPreference = 'Stop'
$Engines = @($Engines | ForEach-Object { $_ -split ',' } | Where-Object { $_ -ne '' })
$Stages = @($Stages | ForEach-Object { $_ -split ',' } | Where-Object { $_ -ne '' })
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

function Invoke-EditRun([string]$engineName, [string]$tag, [string]$geos, [string]$scenarios, [int]$warm, [int]$reps, [string]$params = '') {
    $log = Join-Path $root "logs\$tag.log"
    $sw = [System.Diagnostics.Stopwatch]::StartNew()
    $paramArgs = @()
    if ($params -ne '') { $paramArgs = @('--params', $params) }
    Write-Host "[edits] engine=$engineName tag=$tag geos=$geos scenarios=$scenarios params=$params W=$warm R=$reps start=$(Get-Date -Format HH:mm:ss)"
    & java @jvm -cp $cp bench.MinCapExtra --mode run --engine $engineName --caps minimal --preset full `
        --geometries $geos --scenarios $scenarios @paramArgs --warmups $warm --reps $reps --settle-cap 300000 `
        --out (Join-Path $root "raw\$tag.csv") `
        --summary-out (Join-Path $root "summary\$tag.csv") `
        --validation-out (Join-Path $root "validation\$tag.csv") `
        --out-dir (Join-Path $root "runstate\$tag") 2>&1 | Tee-Object -FilePath $log | ForEach-Object { Write-Host $_ }
    if ($LASTEXITCODE -ne 0) { $failed += $tag; Write-Host "[edits] WARNING: $tag exit $LASTEXITCODE log=$log" }
    $sw.Stop(); Write-Host "[edits] $tag done in $([math]::Round($sw.Elapsed.TotalSeconds,1))s"
}

foreach ($stage in $Stages) {
    switch ($stage) {
        'small' {
            foreach ($e in $Engines) {
                Invoke-EditRun $e "edits_small_$e" $small 'idle_1s,toggle_1,batch_wall,batch_same_class,dumbbell_plug' 1 2
            }
        }
        'rate_small' {
            foreach ($e in $Engines) {
                Invoke-EditRun $e "edits_rate_small_$e" 'box10,box16,net4,dumbbell' 'rate_sweep' 1 2
            }
        }
        'shell64' {
            foreach ($e in $Engines) {
                Invoke-EditRun $e "edits_shell64_$e" 'shell64' 'idle_1s,toggle_1,batch_wall,batch_same_class,rate_sweep' 1 2
            }
        }
        'shell128' {
            foreach ($e in $Engines) {
                Invoke-EditRun $e "edits_shell128_$e" 'shell128' 'idle_1s,toggle_1,batch_wall,batch_same_class' 0 1
            }
        }
        'shell128_rate' {
            foreach ($e in $Engines) {
                Invoke-EditRun $e "edits_rate_shell128_$e" 'shell128' 'rate_sweep' 0 1
            }
        }
        'shell200_northstar' {
            Invoke-EditRun 'northstar' 'edits_shell200_northstar' 'shell200' 'idle_1s,toggle_1,batch_wall,batch_same_class' 0 1
        }
        'shell200_adastra' {
            Invoke-EditRun 'adastra' 'edits_shell200_adastra' 'shell200' 'idle_1s,toggle_1,batch_wall,batch_same_class' 0 1
        }
        'shell200_gc5' {
            Invoke-EditRun 'gc5' 'edits_shell200_gc5' 'shell200' 'toggle_1,batch_wall' 0 1
        }
        'shell200_gc5_extra' {
            Invoke-EditRun 'gc5' 'edits_shell200_gc5_extra' 'shell200' 'idle_1s,batch_same_class' 0 1
        }
        'shell200_beyond' {
            Invoke-EditRun 'beyondoxygen' 'edits_shell200_beyondoxygen' 'shell200' 'batch_wall' 0 1 'K=256'
        }
        'shell200_beyond_extra' {
            Invoke-EditRun 'beyondoxygen' 'edits_shell200_beyondoxygen_extra' 'shell200' 'idle_1s,batch_same_class' 0 1
        }
        'shell200_extra' {
            foreach ($e in 'gc5', 'adastra', 'northstar') {
                Invoke-EditRun $e "edits_shell200_extra_$e" 'shell200' 'idle_1s,batch_same_class' 0 1
            }
            Invoke-EditRun 'beyondoxygen' 'edits_shell200_extra_beyondoxygen' 'shell200' 'idle_1s,batch_same_class' 0 1
        }
        default { throw "unknown stage: $stage" }
    }
}

if ($failed.Count -gt 0) { Write-Host "[edits] failures: $($failed -join ', ')"; exit 1 }
Write-Host "[edits] DONE stages=$($Stages -join ',') at $(Get-Date -Format HH:mm:ss)"
