param(
    [Parameter(Mandatory = $true)][string]$Case,
    [int]$N = -1,
    [int]$Warmup = -1
)

$ErrorActionPreference = "Continue"
$root = $PSScriptRoot
$repo = (Resolve-Path (Join-Path $root "..\..\..\..")).Path
$cp = (Join-Path $repo "benchmark-suite\results\v1.1\isopen-split\classes") + ";" + (Join-Path $repo "dist\Starbeam-1.1-standalone.jar")
$stem = $Case.Replace(".", "_")
$rawDir = Join-Path $root "baseline\raw"
$sumDir = Join-Path $root "baseline\summary"
$logDir = Join-Path $root "baseline\logs"
New-Item -ItemType Directory -Force -Path $rawDir, $sumDir, $logDir | Out-Null
$raw = Join-Path $rawDir ($stem + ".csv")
$sum = Join-Path $sumDir ($stem + ".csv")
$log = Join-Path $logDir ($stem + ".log")
$javaArgs = @("-Xmx1g", "-XX:+UseSerialGC", "-cp", $cp, "dev.starbeam.engine.IsOpenSplitBench",
    "--case", $Case, "--raw", $raw, "--summary", $sum)
if ($N -ge 0) { $javaArgs += @("--n", "$N") }
if ($Warmup -ge 0) { $javaArgs += @("--warmup", "$Warmup") }
Write-Host "BASELINE CASE=$Case N=$N WARMUP=$Warmup"
& java @javaArgs 2>&1 | Tee-Object -FilePath $log | ForEach-Object { $_ }
$code = $LASTEXITCODE
Write-Host "EXIT=$code"
exit $code
