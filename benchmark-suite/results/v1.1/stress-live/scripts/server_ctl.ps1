param(
    [Parameter(Mandatory = $true)][ValidateSet('start', 'stop', 'status')][string]$Action,
    [string]$LogName = 'server-console.log',
    [string]$JarSrc = '',
    [int]$StartupWaitSeconds = 26
)
$ErrorActionPreference = 'Stop'
$bench = (Resolve-Path (Join-Path $PSScriptRoot '..\..\..\..')).Path
$serverDir = Join-Path $bench 'servers\paper-stress'
$resultsDir = Join-Path $bench 'results\v1.1\stress-live'
$logsDir = Join-Path $resultsDir 'logs'
$pidFile = Join-Path $resultsDir 'server.pid'
$jdkJava = 'C:\Program Files\Java\jdk-17\bin\java.exe'

function Get-ServerPid {
    if (Test-Path $pidFile) {
        $raw = (Get-Content $pidFile -Raw).Trim()
        if ($raw -match '^\d+$') { return [int]$raw }
    }
    return $null
}

if ($Action -eq 'start') {
    if (Test-Path $pidFile) {
        $old = Get-ServerPid
        if ($old -and (Get-Process -Id $old -ErrorAction SilentlyContinue)) {
            throw "paper-stress server already running (pid $old); stop it first"
        }
    }
    if ($JarSrc -ne '') {
        if (-not (Test-Path $JarSrc)) { throw "jar not found: $JarSrc" }
        Copy-Item $JarSrc (Join-Path $serverDir 'plugins\Starbeam-1.1.jar') -Force
    }
    $jar = Join-Path $serverDir 'plugins\Starbeam-1.1.jar'
    $hash = (Get-FileHash $jar -Algorithm SHA256).Hash
    $mtime = (Get-Item $jar).LastWriteTime.ToString('yyyy-MM-dd HH:mm:ss')
    "Using Starbeam-1.1.jar size=$((Get-Item $jar).Length) mtime=$mtime sha256=$hash"
    $log = Join-Path $logsDir $LogName
    if (Test-Path $log) { Remove-Item $log -Force }
    $errLog = Join-Path $logsDir ($LogName -replace '\.log$', '-stderr.log')
    $p = Start-Process -FilePath $jdkJava -ArgumentList '-Xms1G', '-Xmx2G', '-jar', 'paper-1.20.1-196.jar', 'nogui' `
        -WorkingDirectory $serverDir -RedirectStandardOutput $log -RedirectStandardError $errLog -WindowStyle Hidden -PassThru
    Set-Content -Path $pidFile -Value $p.Id
    "Started paper-stress pid=$($p.Id) log=$log"
    $ready = $false
    for ($i = 0; $i -lt ($StartupWaitSeconds * 2); $i++) {
        Start-Sleep -Milliseconds 500
        if (Test-Path $log) {
            $t = Get-Content $log -Raw -ErrorAction SilentlyContinue
            if ($t -match 'Starbeam ready \(attempt') { $ready = $true; break }
        }
        if ($p.HasExited) { break }
    }
    if ($ready) { 'Starbeam ready: ' + ((Select-String -Path $log -Pattern 'Starbeam ready \(attempt' | Select-Object -Last 1).Line.Substring(0, 140)) }
    else { 'WARNING: Starbeam ready not seen yet; check log ' + $log }
}
elseif ($Action -eq 'stop') {
    $old = Get-ServerPid
    if (-not $old -or -not (Get-Process -Id $old -ErrorAction SilentlyContinue)) {
        'paper-stress server is not running'
        if ($old) { Remove-Item $pidFile -Force -ErrorAction SilentlyContinue }
        return
    }
    # Authenticated RCON "stop" (rconlib authenticates first; the server closes the socket while stopping).
    $stopPy = Join-Path $PSScriptRoot 'rcon_stop.py'
    python $stopPy | Out-Null
    for ($i = 0; $i -lt 100; $i++) {
        Start-Sleep -Milliseconds 500
        if (-not (Get-Process -Id $old -ErrorAction SilentlyContinue)) { break }
    }
    if (Get-Process -Id $old -ErrorAction SilentlyContinue) {
        "graceful stop timed out after 50s; killing pid $old"
        Stop-Process -Id $old -Force
        Start-Sleep -Seconds 2
    } else {
        "paper-stress pid=$old stopped gracefully"
    }
    Remove-Item $pidFile -Force -ErrorAction SilentlyContinue
}
elseif ($Action -eq 'status') {
    $old = Get-ServerPid
    if ($old -and (Get-Process -Id $old -ErrorAction SilentlyContinue)) { "paper-stress running pid=$old" }
    else { 'paper-stress not running' }
}
