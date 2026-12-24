param(
    [Parameter(Mandatory = $true)][string]$Case,
    [int]$N = -1,
    [int]$Warmup = -1,
    [string]$Tag = ""
)

$ErrorActionPreference = "Continue"
$root = $PSScriptRoot
$repo = (Resolve-Path (Join-Path $root "..\..\..\..")).Path
$cp = (Join-Path $root "classes") + ";" + (Join-Path $repo "starbeam-engine\target\classes") + ";" + (Join-Path $repo "starbeam-core\target\classes")
$stem = $Case.Replace(".", "_")
if ($Tag -ne "") { $stem = $stem + "__" + $Tag }
$rawDir = Join-Path $root "raw"
$sumDir = Join-Path $root "summary"
$logDir = Join-Path $root "logs"
New-Item -ItemType Directory -Force -Path $rawDir, $sumDir, $logDir | Out-Null
$raw = Join-Path $rawDir ($stem + ".csv")
$sum = Join-Path $sumDir ($stem + ".csv")
$log = Join-Path $logDir ($stem + ".log")

$javaArgs = @("-Xmx1g", "-XX:+UseSerialGC", "-cp", $cp, "dev.starbeam.engine.IsOpenSplitBench",
    "--case", $Case, "--raw", $raw, "--summary", $sum)
if ($N -ge 0) { $javaArgs += @("--n", "$N") }
if ($Warmup -ge 0) { $javaArgs += @("--warmup", "$Warmup") }
if ($Tag -ne "") { $javaArgs += @("--tag", $Tag) }

Write-Host "CASE=$Case N=$N WARMUP=$Warmup"
& java @javaArgs 2>&1 | Tee-Object -FilePath $log | ForEach-Object { $_ }
$code = $LASTEXITCODE
Write-Host "EXIT=$code"
exit $code
