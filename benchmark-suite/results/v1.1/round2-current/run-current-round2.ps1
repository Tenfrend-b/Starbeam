param([switch]$SkipBuild, [switch]$SkipFull, [switch]$SkipShapes, [switch]$SkipMemory)

$ErrorActionPreference = 'Stop'
$dst = $PSScriptRoot
$root = (Resolve-Path (Join-Path $PSScriptRoot '..\..\..\..')).Path
$oldCp = (Join-Path $root 'benchmark-suite\results\v1.1\bench\lib\starbeam-engine-1.1-final.jar') + ';' +
         (Join-Path $root 'benchmark-suite\results\v1.1\bench\lib\starbeam-core-1.1-final.jar')
$jvm = @('-Xmx3G', '-XX:+UseSerialGC', '-Dround2.tag=current-da1e943f93ec', '-Dround2.engine=current-da1e943f93ec')

Push-Location $root
try {
    if (-not $SkipBuild) {
        & mvn -o -q -pl starbeam-core,starbeam-engine -am -DskipTests package
        if ($LASTEXITCODE -ne 0) { throw 'mvn build failed' }
    }
    New-Item -ItemType Directory -Force -Path (Join-Path $dst 'classes') | Out-Null
    & javac -encoding UTF-8 -cp $oldCp -d (Join-Path $dst 'classes') (Join-Path $root 'benchmark-suite\results\v1.1\bench-round2\Round2Bench.java')
    if ($LASTEXITCODE -ne 0) { throw 'javac failed' }
    $cp = (Join-Path $dst 'classes') + ';' + (Join-Path $root 'starbeam-engine\target\starbeam-engine-1.1.jar') + ';' +
          (Join-Path $root 'starbeam-core\target\starbeam-core-1.1.jar')
    if (-not $SkipFull) {
        & java @jvm -cp $cp dev.starbeam.engine.Round2Bench --perf (Join-Path $dst 'round2_current_perf.csv') `
            --steps none --pct (Join-Path $dst 'round2_current_percentiles.csv') `
            --sections official,synthetic,archive,incremental,stress *> (Join-Path $dst 'round2-current.log')
        if ($LASTEXITCODE -ne 0) { throw 'full round2 run failed' }
    }
    if (-not $SkipShapes) {
        & java @jvm -cp $cp dev.starbeam.engine.Round2Bench --perf (Join-Path $dst 'round2_current_shapes_perf.csv') `
            --steps none --pct (Join-Path $dst 'round2_current_shapes_percentiles.csv') `
            --sections shapes *> (Join-Path $dst 'round2-current-shapes.log')
        if ($LASTEXITCODE -ne 0) { throw 'shapes round2 run failed' }
    }
    if (-not $SkipMemory) {
        & java @jvm -cp $cp dev.starbeam.engine.Round2Bench --memory (Join-Path $dst 'shape_memory_current.csv') `
            --sections official,synthetic,shapes --perf (Join-Path $dst '_unused_perf.csv') --steps none --pct (Join-Path $dst '_unused_pct.csv')
        if ($LASTEXITCODE -ne 0) { throw 'memory probe failed' }
    }
} finally {
    Pop-Location
}
Write-Host "Done: $dst"
