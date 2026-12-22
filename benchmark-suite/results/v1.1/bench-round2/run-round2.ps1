# Starbeam 1.1 Round-2 comprehensive benchmark runner.
#
# Compiles Round2Bench against the frozen 1.1-final (old) jars so the same class runs on both the
# old 8234971C engine and the optimised engine: the probe reads new BatchResult counters /
# splitStrategy() by reflection and selects the strategy through the engine's own system property
# -Dstarbeam.engine.splitStrategy=LEGACY|STREAM|PARALLEL|AUTO.
#
# Usage (from anywhere):
#   powershell -NoProfile -ExecutionPolicy Bypass -File results\v1.1\bench-round2\run-round2.ps1 -Profile baseline
#   powershell -NoProfile -ExecutionPolicy Bypass -File results\v1.1\bench-round2\run-round2.ps1 -Profile new
#   powershell -NoProfile -ExecutionPolicy Bypass -File results\v1.1\bench-round2\run-round2.ps1 -Profile ab
#   ... -Profile new -EngineJar <jar> -CoreJar <jar>   # use an explicit build instead of lib\*-opt.jar
#   ... -Profile ab -Strategies "LEGACY,STREAM,PARALLEL,AUTO"
#   ... -Profile new -FastNegation off      # same build, fast negation off -> round2_new_fn_off_*
#   ... -Profile shapes                     # NEW shapes (grape/torus/sqring/sphere) on old frozen jar -> bench-round2\round2_shapes_*
#   ... -Profile shapes-new                 # same shapes on frozen opt jar -> bench-round2\round2_shapes_new_*
#   ... -Sections official,stress -OnlyShapes box32,shell64 -Steps none   # ad-hoc subset
#
# Profiles:
#   baseline -> results/v1.1/round2_perf.csv, round2_steps.csv, round2_percentiles.csv
#               (old frozen bench/lib jars; tag baseline-8234971C; sections official,synthetic,archive,incremental,stress)
#   new      -> results/v1.1/round2_new_perf.csv, round2_new_steps.csv, round2_new_percentiles.csv
#               (frozen bench-round2/lib/*-opt.jar; tag new-<jar sha>; same sections)
#   ab       -> results/v1.1/round2_ab_<strategy>_perf.csv + _percentiles.csv per strategy
#               (strategy section only; steps not written; same frozen opt jars unless overridden)
#
# Do not run two heavy profiles concurrently (single machine, shared CPU). -Xmx3G -XX:+UseSerialGC.
param(
    [ValidateSet('baseline', 'new', 'ab', 'shapes', 'shapes-new')]
    [string]$Profile = 'baseline',
    [string]$EngineJar = '',
    [string]$CoreJar = '',
    [string]$Sections = '',
    [string]$OnlyShapes = '',
    [string]$Steps = '',
    [string]$Strategies = 'LEGACY,STREAM,PARALLEL,AUTO',
    [ValidateSet('', 'on', 'off')]
    [string]$FastNegation = '',
    [switch]$SkipCompile,
    [switch]$NoWarmup
)
$ErrorActionPreference = 'Stop'
$bench = $PSScriptRoot
$v11 = Split-Path -Parent $bench
$suite = Split-Path -Parent (Split-Path -Parent $v11)
$oldLib = Join-Path $suite 'results\v1.1\bench\lib'
$frozenLib = Join-Path $bench 'lib'
$oldEngine = Join-Path $oldLib 'starbeam-engine-1.1-final.jar'
$oldCore = Join-Path $oldLib 'starbeam-core-1.1-final.jar'
$out = Join-Path $bench 'out'
New-Item -ItemType Directory -Force -Path $out | Out-Null

if (-not $SkipCompile) {
    & javac -encoding UTF-8 -cp "$oldEngine;$oldCore" -d $out (Join-Path $bench 'Round2Bench.java')
    if ($LASTEXITCODE -ne 0) { throw 'javac failed' }
}

function Get-Sha([string]$p) {
    if (-not (Test-Path $p)) { throw "missing jar: $p" }
    (Get-FileHash -Algorithm SHA256 -Path $p).Hash.ToLower()
}

function Invoke-Run {
    param([string]$Engine, [string]$Core, [string]$Tag, [string]$EngineLabel, [string]$Perf, [string]$StepOut,
          [string]$Pct, [string]$Secs, [string[]]$Extra = @(), [string]$Log = '')
    $cp = "$out;$Engine;$Core"
    $fnExtra = if ($FastNegation -ne '') { @("-Dstarbeam.engine.fastNegation=$FastNegation") } else { @() }
    $jargs = @('-Xmx3G', '-XX:+UseSerialGC', "-Dround2.tag=$Tag", "-Dround2.engine=$EngineLabel") + $Extra + $fnExtra +
             @('-cp', $cp, 'dev.starbeam.engine.Round2Bench', '--perf', $Perf, '--steps', $StepOut, '--pct', $Pct, '--sections', $Secs)
    if ($OnlyShapes -ne '') { $jargs += @('--only-shapes', $OnlyShapes) }
    if ($NoWarmup) { $jargs += '--no-warmup' }
    Write-Host "[round2] $Tag : java $($jargs -join ' ')"
    $sw = [System.Diagnostics.Stopwatch]::StartNew()
    if ($Log -ne '') {
        & java @jargs 2>&1 | Tee-Object -FilePath $Log
    } else {
        & java @jargs 2>&1
    }
    $code = $LASTEXITCODE
    $sw.Stop()
    Write-Host ("[round2] {0} exit={1} wall={2:n1}s -> {3}" -f $Tag, $code, $sw.Elapsed.TotalSeconds, $Perf)
    if ($code -ne 0) { throw "Round2Bench failed for $Tag with exit code $code (see log)" }
}

switch ($Profile) {
    'baseline' {
        $secs = if ($Sections -ne '') { $Sections } else { 'official,synthetic,archive,incremental,stress' }
        $steps = if ($Steps -ne '') { $Steps } else { Join-Path $v11 'round2_steps.csv' }
        Invoke-Run -Engine $oldEngine -Core $oldCore -Tag 'baseline-8234971C' -EngineLabel 'old-8234971C' `
            -Perf (Join-Path $v11 'round2_perf.csv') -StepOut $steps -Pct (Join-Path $v11 'round2_percentiles.csv') `
            -Secs $secs -Log (Join-Path $bench 'round2-baseline.log')
    }
    'new' {
        $eng = if ($EngineJar -ne '') { $EngineJar } else { Join-Path $frozenLib 'starbeam-engine-1.1-opt.jar' }
        $cor = if ($CoreJar -ne '') { $CoreJar } else { Join-Path $frozenLib 'starbeam-core-1.1-opt.jar' }
        $sha = (Get-Sha $eng).Substring(0, 12)
        $fnSuffix = if ($FastNegation -eq 'off') { '_fn_off' } elseif ($FastNegation -eq 'on') { '_fn_on' } else { '' }
        $secs = if ($Sections -ne '') { $Sections } elseif ($fnSuffix -ne '') { 'official,synthetic' } else { 'official,synthetic,archive,incremental,stress' }
        $steps = if ($Steps -ne '') { $Steps } else { Join-Path $v11 "round2_new${fnSuffix}_steps.csv" }
        Invoke-Run -Engine $eng -Core $cor -Tag "new-$sha$fnSuffix" -EngineLabel "opt-$sha" `
            -Perf (Join-Path $v11 "round2_new${fnSuffix}_perf.csv") -StepOut $steps -Pct (Join-Path $v11 "round2_new${fnSuffix}_percentiles.csv") `
            -Secs $secs -Log (Join-Path $bench "round2-new-$sha$fnSuffix.log")
    }
    'ab' {
        $eng = if ($EngineJar -ne '') { $EngineJar } else { Join-Path $frozenLib 'starbeam-engine-1.1-opt.jar' }
        $cor = if ($CoreJar -ne '') { $CoreJar } else { Join-Path $frozenLib 'starbeam-core-1.1-opt.jar' }
        $sha = (Get-Sha $eng).Substring(0, 12)
        $secs = if ($Sections -ne '') { $Sections } else { 'strategy' }
        foreach ($st in $Strategies.Split(',')) {
            $s = $st.Trim().ToUpperInvariant()
            if ($s -eq '') { continue }
            $low = $s.ToLowerInvariant()
            Invoke-Run -Engine $eng -Core $cor -Tag "ab-$low-$sha" -EngineLabel "opt-$sha" `
                -Perf (Join-Path $v11 "round2_ab_${low}_perf.csv") -StepOut 'none' `
                -Pct (Join-Path $v11 "round2_ab_${low}_percentiles.csv") -Secs $secs `
                -Extra @("-Dstarbeam.engine.splitStrategy=$s") -Log (Join-Path $bench "round2-ab-$low-$sha.log")
        }
    }
    'shapes' {
        $secs = if ($Sections -ne '') { $Sections } else { 'shapes' }
        $steps = if ($Steps -ne '') { $Steps } else { Join-Path $bench 'round2_shapes_steps.csv' }
        Invoke-Run -Engine $oldEngine -Core $oldCore -Tag 'shapes-old-8234971C' -EngineLabel 'old-8234971C' `
            -Perf (Join-Path $bench 'round2_shapes_perf.csv') -StepOut $steps -Pct (Join-Path $bench 'round2_shapes_percentiles.csv') `
            -Secs $secs -Log (Join-Path $bench 'round2-shapes-old.log')
    }
    'shapes-new' {
        $eng = if ($EngineJar -ne '') { $EngineJar } else { Join-Path $frozenLib 'starbeam-engine-1.1-opt.jar' }
        $cor = if ($CoreJar -ne '') { $CoreJar } else { Join-Path $frozenLib 'starbeam-core-1.1-opt.jar' }
        $sha = (Get-Sha $eng).Substring(0, 12)
        $secs = if ($Sections -ne '') { $Sections } else { 'shapes' }
        $steps = if ($Steps -ne '') { $Steps } else { Join-Path $bench 'round2_shapes_new_steps.csv' }
        Invoke-Run -Engine $eng -Core $cor -Tag "shapes-new-$sha" -EngineLabel "opt-$sha" `
            -Perf (Join-Path $bench 'round2_shapes_new_perf.csv') -StepOut $steps -Pct (Join-Path $bench 'round2_shapes_new_percentiles.csv') `
            -Secs $secs -Log (Join-Path $bench "round2-shapes-new-$sha.log")
    }
}
Write-Host '[round2] done'
