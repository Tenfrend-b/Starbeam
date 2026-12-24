# Repeatable cold-load benchmark runner for the standalone lifecycle
# (saveFastSnapshot non-destructive / pure unload / loadFastSnapshot).
# Run from anywhere:  powershell -NoProfile -ExecutionPolicy Bypass -File benchmark-suite/results/v1.1/load-fast/run-cold-load.ps1
# Dual archive run (hot .sbsnap + gzip .sbsnap.gz; delete hot then cold-load gz): add -Dual
# Optional overrides: -Cases 16cube,32cube -Samples 8 -Xmx -Xmx1g -OutDir <dir>
# Set COLD_LOAD_REBUILD=1 to force `mvn ... package` before running.
param(
    [string]$Cases = 'all',
    [int]$Samples = 64,
    [string]$Xmx = '-Xmx5g',
    [string]$OutDir = $PSScriptRoot,
    [switch]$Dual
)
$ErrorActionPreference = 'Stop'
$here = $PSScriptRoot
$root = (Resolve-Path (Join-Path $here '..\..\..\..')).Path
Set-Location $root
$jar = Join-Path $root 'starbeam-standalone\target\Starbeam-1.1-standalone.jar'
if ($env:COLD_LOAD_REBUILD -eq '1' -or -not (Test-Path $jar)) {
    & mvn -q -pl starbeam-standalone -am -DskipTests package
    if ($LASTEXITCODE -ne 0) { throw "maven package failed (exit $LASTEXITCODE)" }
}
$outDirFull = if (Test-Path $OutDir) { (Resolve-Path $OutDir).Path } else { New-Item -ItemType Directory -Force -Path $OutDir | Out-Null; (Resolve-Path $OutDir).Path }
$out = Join-Path $outDirFull 'cold-load-bench.csv'
$md = Join-Path $outDirFull 'cold-load-bench.md'
$log = Join-Path $outDirFull 'cold-load-bench.log'
$snap = Join-Path $root 'starbeam-standalone\target\cold-load-snaps'
$argsList = @(
    '-Dstdout.encoding=UTF-8', '-Dstderr.encoding=UTF-8', $Xmx,
    '-cp', $jar, 'dev.starbeam.standalone.ColdLoadBench',
    '--cases', $Cases, '--samples', "$Samples"
)
if ($Dual) {
    $argsList += '--dual'
}
$argsList += @(
    '--snap-dir', $snap,
    '--out', $out, '--md', $md
)
& java @argsList *> $log
$rc = $LASTEXITCODE
if ($rc -ne 0) { throw "ColdLoadBench exited with $rc (see $log)" }
Write-Host "ColdLoadBench OK: $out / $md / $log"
