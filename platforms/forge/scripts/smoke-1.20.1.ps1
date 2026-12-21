#requires -Version 5.1
<#
  End-to-end smoke test for the Starbeam Forge 1.20.1 adapter (full shared runtime).

  The script is ASCII-only on purpose: Windows PowerShell 5.1 reads BOM-less .ps1 files in the
  system ANSI code page, so non-ASCII assertions would be corrupted. Server responses may be
  localised (zh-CN here); assertions match ASCII fragments only.

  It creates a FRESH server under platforms\forge\build\smoke\server (the existing
  benchmark-suite forge-northstar world is never touched; its libraries are reused read-only via
  a directory junction). Only the Starbeam jar is in mods\. World: fresh flat world.
  Adapter config: origin (0,-64,0), size 32x24x32 (page-rounded to 32x32x32), probe at world
  (11,-51,11), pollTicks=0 (so the BlockEvent path alone must drive the host), test centre
  (24,-56,24).

  RCON sequence:
    fill a 7x7x7 hollow stone box        -> probe SEALED groupSize=125
    setblock top centre air              -> probe OPEN/NOT_STAR_CLOSED
    setblock top centre stone            -> SEALED 125
    setblock interior centre stone       -> OPEN/TARGET_NOT_PASSABLE barrier=true
    setblock interior centre air         -> SEALED 125
    selftest, build room5, audit, auditdeep, glass, viz, sbm-load, archiveload, api, notify,
    runtime pause/resume
    set glass top                        -> barrier by default -> SEALED 125
    oracle demo on                       -> takeover oracle treats glass as passable -> OPEN
    oracle demo off                      -> SEALED 125 again
    break command / set stone command    -> OPEN then SEALED 125 (PlatformWorldEditor)
    stop                                 -> graceful shutdown + STARBEAM_STOPPING/STOPPED

  Usage:
    powershell -NoProfile -ExecutionPolicy Bypass -File platforms\forge\scripts\smoke-1.20.1.ps1
  Exit code 0 = all assertions passed; 1 = failure (log tails printed).
#>
param(
    [string]$Jar = '',
    [int]$RconPort = 25585,
    [string]$RconPassword = 'starbeam-smoke',
    [int]$ServerPort = 25587,
    [int]$StartupTimeoutSec = 180,
    [switch]$KeepRunning
)
$ErrorActionPreference = 'Stop'
$root = $PSScriptRoot | Split-Path -Parent
$repo = (Resolve-Path (Join-Path $root '..\..')).Path
$realLibs = Join-Path $repo '..\benchmark-suite\servers\forge-northstar\libraries'
$realLibs = (Resolve-Path $realLibs).Path
$srv = Join-Path $root 'build\smoke\server'
if (-not $Jar) { $Jar = Join-Path $root 'build\Starbeam-1.1-forge-mc1.20.1.jar' }
$Jar = (Resolve-Path $Jar).Path
$java = 'C:\Program Files\Java\jdk-17\bin\java.exe'
if (-not (Test-Path $java)) { throw "JDK 17 java.exe not found: $java" }
Write-Host "Smoke server dir : $srv"
Write-Host "Adapter jar      : $Jar"
Write-Host "Shared libraries : $realLibs (junction, read-only reuse)"

# ---- fresh smoke dir, keeping the libraries junction (never Remove-Item -Recurse a junction) ----
if (Test-Path $srv) {
    Get-ChildItem -LiteralPath $srv -Force | Where-Object { $_.Name -ne 'libraries' } | Remove-Item -Recurse -Force
} else {
    New-Item -ItemType Directory -Force -Path $srv | Out-Null
}
if (-not (Test-Path (Join-Path $srv 'libraries'))) {
    New-Item -ItemType Junction -Path (Join-Path $srv 'libraries') -Target $realLibs | Out-Null
}
foreach ($d in @('mods', 'config')) { New-Item -ItemType Directory -Force -Path (Join-Path $srv $d) | Out-Null }
Copy-Item -LiteralPath $Jar -Destination (Join-Path $srv 'mods\Starbeam-1.1-forge-mc1.20.1.jar')
Set-Content -Path (Join-Path $srv 'eula.txt') -Value 'eula=true' -Encoding ASCII

$props = @(
    'enable-rcon=true',
    "rcon.port=$RconPort",
    "rcon.password=$RconPassword",
    "server-port=$ServerPort",
    'server-ip=',
    'level-name=world-smoke',
    'level-type=minecraft\:flat',
    'generator-settings={}',
    'level-seed=12345',
    'online-mode=false',
    'allow-nether=false',
    'max-players=1',
    'difficulty=peaceful',
    'spawn-protection=0',
    'spawn-monsters=false',
    'spawn-animals=false',
    'spawn-npcs=false',
    'view-distance=4',
    'simulation-distance=4',
    'pause-when-empty-seconds=0',
    'enable-command-block=false',
    'white-list=false',
    'motd=Starbeam Forge adapter smoke test'
)
Set-Content -Path (Join-Path $srv 'server.properties') -Value $props -Encoding ASCII

$adapterCfg = @(
    '# Starbeam Forge adapter smoke-test configuration',
    'enabled=true',
    'origin.x=0',
    'origin.y=-64',
    'origin.z=0',
    'size.x=32',
    'size.y=24',
    'size.z=32',
    '# test/build centre (world coords) away from the probe box used below',
    'test.x=24',
    'test.y=-56',
    'test.z=24',
    '# poll fallback disabled, so the BlockEvent path alone must drive the host',
    'pollTicks=0',
    '# probe coordinates are host-world coordinates',
    'probe.x=11',
    'probe.y=-51',
    'probe.z=11',
    'probeLogTicks=10',
    'dataDir=config/starbeam',
    'regionId=forge-smoke'
)
Set-Content -Path (Join-Path $srv 'config\starbeam-forge.properties') -Value $adapterCfg -Encoding ASCII

$jvmArgs = @('-Xms512M', '-Xmx2G', '-XX:+UseG1GC', '-Djava.awt.headless=true')
$argFile = '@libraries/net/minecraftforge/forge/1.20.1-47.4.0/win_args.txt'
$outLog = Join-Path $srv 'console.out.log'
$errLog = Join-Path $srv 'console.err.log'
$latest = Join-Path $srv 'logs\latest.log'
$proc = Start-Process -FilePath $java -ArgumentList ($jvmArgs + @($argFile, 'nogui')) -WorkingDirectory $srv `
    -RedirectStandardOutput $outLog -RedirectStandardError $errLog -WindowStyle Hidden -PassThru
Write-Host "Started Forge PID $($proc.Id); waiting for 'Done (' in logs\latest.log ..."

function Get-LogText([string]$path) {
    if (-not (Test-Path -LiteralPath $path)) { return '' }
    # log4j holds latest.log open for writing; File.ReadAllText uses FileShare.Read only and
    # fails with a sharing violation while the server runs. Open with FileShare.ReadWrite.
    try {
        $fs = New-Object System.IO.FileStream($path, [System.IO.FileMode]::Open, [System.IO.FileAccess]::Read, [System.IO.FileShare]::ReadWrite)
        try {
            $sr = New-Object System.IO.StreamReader($fs, [System.Text.Encoding]::UTF8)
            return $sr.ReadToEnd()
        } finally { $fs.Dispose() }
    } catch { return '' }
}

# ---- RCON -------------------------------------------------------------------------------
function Read-Exact($stream, [int]$n) {
    $buf = New-Object byte[] $n
    $off = 0
    while ($off -lt $n) {
        $r = $stream.Read($buf, $off, $n - $off)
        if ($r -le 0) { throw 'RCON connection closed' }
        $off += $r
    }
    return ,$buf
}
function Read-RconPacket($stream) {
    $hdr = Read-Exact $stream 4
    $len = [BitConverter]::ToInt32($hdr, 0)
    $body = Read-Exact $stream $len
    $id = [BitConverter]::ToInt32($body, 0)
    $type = [BitConverter]::ToInt32($body, 4)
    $textLen = $len - 10
    $text = ''
    if ($textLen -gt 0) { $text = [System.Text.Encoding]::UTF8.GetString($body, 8, $textLen) }
    return [pscustomobject]@{ Id = $id; Type = $type; Text = $text }
}
function Send-RconPacket($stream, [int]$id, [int]$type, [string]$text) {
    $b = [System.Text.Encoding]::UTF8.GetBytes($text)
    $len = 4 + 4 + $b.Length + 2
    $buf = New-Object byte[] (4 + $len)
    [BitConverter]::GetBytes([int]$len).CopyTo($buf, 0)
    [BitConverter]::GetBytes([int]$id).CopyTo($buf, 4)
    [BitConverter]::GetBytes([int]$type).CopyTo($buf, 8)
    $b.CopyTo($buf, 12)
    $stream.Write($buf, 0, $buf.Length)
    $stream.Flush()
}
function Invoke-Rcon([string]$command) {
    $client = New-Object System.Net.Sockets.TcpClient
    try {
        $client.Connect('127.0.0.1', $RconPort)
        $stream = $client.GetStream()
        $stream.ReadTimeout = 3000
        $stream.WriteTimeout = 3000
        Send-RconPacket $stream 42 3 $RconPassword
        $resp = Read-RconPacket $stream
        if ($resp.Id -eq -1) { throw 'RCON authentication failed' }
        Send-RconPacket $stream 43 2 $command
        $sb = New-Object System.Text.StringBuilder
        try {
            while ($true) {
                $p = Read-RconPacket $stream
                if ($p.Id -eq 43) { [void]$sb.Append($p.Text) }
            }
        } catch { }
        return $sb.ToString()
    } finally {
        try { $client.Close() } catch { }
    }
}

# ---- wait for server start ---------------------------------------------------------------
$deadline = (Get-Date).AddSeconds($StartupTimeoutSec)
$started = $false
while ((Get-Date) -lt $deadline) {
    if ($proc.HasExited) { break }
    $txt = Get-LogText $latest
    if ($txt -match 'Done \(') { $started = $true; break }
    Start-Sleep -Milliseconds 500
}
$failures = New-Object System.Collections.Generic.List[string]
function Fail([string]$msg) { $script:failures.Add($msg); Write-Host "FAIL: $msg" -ForegroundColor Red }
function Pass([string]$msg) { Write-Host "PASS: $msg" -ForegroundColor Green }

if (-not $started) {
    Fail "Server did not reach 'Done (' within ${StartupTimeoutSec}s (exited=$($proc.HasExited))"
} else {
    Pass 'Forge server reached Done; waiting 3s for adapter startup scan/logging'
    Start-Sleep -Seconds 3
    $t0 = Get-LogText $latest
    if ($t0 -match 'STARBEAM_STARTED') { Pass 'STARBEAM_STARTED logged' } else { Fail 'STARBEAM_STARTED not found in log' }
    if ($t0 -match 'STARBEAM_STARTED[^\r\n]*regions=\[[^\]]*status=RUNNING') { Pass 'region status RUNNING after initial scan' } else { Fail 'region not RUNNING after initial scan' }
    if ($t0 -match 'STARBEAM_STARTED[^\r\n]*initMs=(\d+)') { Write-Host ("initial init/scan ms: " + $Matches[1]) }

    function Wait-Probe([string]$pattern, [int]$timeoutSec, [string]$label) {
        $until = (Get-Date).AddSeconds($timeoutSec)
        do {
            $t = Get-LogText $latest
            $m = [regex]::Matches($t, 'STARBEAM_PROBE[^\r\n]*')
            if ($m.Count -gt 0) {
                $last = $m[$m.Count - 1].Value
                if ($last -match $pattern) { return $last }
            }
            Start-Sleep -Milliseconds 300
        } while ((Get-Date) -lt $until)
        return $null
    }
    function Rcon-Expect([string]$cmd, [string]$pattern, [string]$label) {
        try {
            $o = Invoke-Rcon $cmd
            Write-Host ("### CMD [$cmd] => " + ($o -replace "`r?`n", ' | '))
            if ($o -match $pattern) { Pass $label } else { Fail "$label (output did not match /$pattern/)" }
            return $o
        } catch {
            Fail "$label (RCON exception: $($_.Exception.Message))"
            return ''
        }
    }

    # 0. initial: all-air region -> probe OPEN, not star closed
    $last = Wait-Probe 'verdict=OPEN .*reason=NOT_STAR_CLOSED' 20 'initial OPEN'
    if ($last) { Pass "initial all-air probe: $last" } else { Fail 'initial probe never showed OPEN/NOT_STAR_CLOSED' }

    # 1. sealed box (fill hollow -> NeighborNotifyEvent path)
    $r = Invoke-Rcon 'fill 8 -54 8 14 -48 14 minecraft:stone hollow'
    Write-Host "RCON fill hollow -> $r"
    Start-Sleep -Milliseconds 500
    $last = Wait-Probe 'verdict=SEALED .*groupSize=125 ' 20 'sealed box'
    if ($last) { Pass "sealed 7x7x7 box: $last" } else { Fail 'probe never became SEALED groupSize=125 after fill hollow' }

    # 2. open a hole in the top -> no longer a star-closed A cell
    $r = Invoke-Rcon 'setblock 11 -48 11 minecraft:air'
    Write-Host "RCON setblock top air -> $r"
    $last = Wait-Probe 'verdict=OPEN fresh=true reason=NOT_STAR_CLOSED' 20 'hole open'
    if ($last) { Pass "hole in top -> probe cell OPEN/NOT_STAR_CLOSED: $last" } else { Fail 'probe did not become OPEN/NOT_STAR_CLOSED after breaking top centre' }

    # 3. seal again
    $r = Invoke-Rcon 'setblock 11 -48 11 minecraft:stone'
    Write-Host "RCON setblock top stone -> $r"
    $last = Wait-Probe 'verdict=SEALED .*groupSize=125 ' 20 'resealed'
    if ($last) { Pass "resealed -> SEALED groupSize=125: $last" } else { Fail 'probe did not return to SEALED groupSize=125' }

    # 4. fill interior centre -> barrier cell query
    $r = Invoke-Rcon 'setblock 11 -51 11 minecraft:stone'
    Write-Host "RCON setblock centre stone -> $r"
    $last = Wait-Probe 'verdict=OPEN .*reason=TARGET_NOT_PASSABLE .*barrier=true' 20 'centre barrier'
    if ($last) { Pass "interior centre stone -> OPEN TARGET_NOT_PASSABLE barrier=true: $last" } else { Fail 'probe did not report barrier at interior centre' }

    # 5. back to air -> SEALED 125
    $r = Invoke-Rcon 'setblock 11 -51 11 minecraft:air'
    Write-Host "RCON setblock centre air -> $r"
    $last = Wait-Probe 'verdict=SEALED .*groupSize=125 ' 20 'centre air'
    if ($last) { Pass "interior centre air -> SEALED groupSize=125: $last" } else { Fail 'probe did not return to SEALED groupSize=125 after removing centre stone' }

    $tEnd = Get-LogText $latest
    if ($tEnd -match 'verdict=PENDING fresh=false reason=PENDING_BLOCK_CHANGES') { Pass 'observed PENDING (PENDING_BLOCK_CHANGES, fresh=false) while a notified change was in flight' } else { Write-Host 'NOTE: probe sampling every 10 ticks did not catch the short PENDING window this run' }
    $probeCount = ([regex]::Matches($tEnd, 'STARBEAM_PROBE')).Count
    Write-Host "STARBEAM_PROBE lines logged: $probeCount"

    # ---- shared command backend: status / groups / at / regions / archives / sbm ----
    $o = Rcon-Expect 'starbeam' 'starbeam status' 'help lists the full subcommand set'
    $o = Rcon-Expect 'starbeam status' 'forge-smoke.*status=RUNNING' 'status reports the RUNNING region'
    $o = Rcon-Expect 'starbeam regions' 'forge-smoke LOADED' 'regions lists the loaded region'
    $o = Rcon-Expect 'starbeam at 11 -51 11' 'verdict=SEALED' 'at reports SEALED for the probe cell'
    $o = Rcon-Expect 'starbeam groups 5' 'SEALED size=125' 'groups lists the sealed group of 125 cells'
    $o = Rcon-Expect 'starbeam perf status' 'PlacementPerf report' 'perf status'
    $o = Rcon-Expect 'starbeam oracle status' 'oracle=off' 'oracle status reports off by default'
    $o = Rcon-Expect 'starbeam save' 'saved' 'save group archive v2'
    $o = Rcon-Expect 'starbeam archivecheck' 'matches current engine' 'archivecheck matches the engine'
    $o = Rcon-Expect 'starbeam sbm-save' 'sbm v2 saved' 'sbm-save writes domain.sbm v2'
    $o = Rcon-Expect 'starbeam sbm-verify' 'matches current engine' 'sbm-verify matches the engine'
    $o = Rcon-Expect 'starbeam sbm-info' 'sbm: bytes=' 'sbm-info reports header data'
    $arch = Join-Path $srv 'config\starbeam\regions\forge-smoke\latest.tsv'
    $sbm = Join-Path $srv 'config\starbeam\regions\forge-smoke\starmap\domain.sbm'
    if (Test-Path -LiteralPath $arch) { Pass "group archive file exists ($((Get-Item -LiteralPath $arch).Length) bytes)" } else { Fail 'group archive latest.tsv missing' }
    if (Test-Path -LiteralPath $sbm) { Pass "sbm file exists ($((Get-Item -LiteralPath $sbm).Length) bytes)" } else { Fail 'sbm domain.sbm missing' }

    # ---- selftest first (needs a clean test area), then build / audit / glass / viz / loads ----
    $o = Rcon-Expect 'starbeam selftest' 'PASS' 'selftest reports PASS lines'
    if ($o -match 'SELFTEST PASS' -and $o -notmatch 'failed=[1-9]') { Pass 'selftest: SELFTEST PASS, failed=0' } else { Fail 'selftest did not report SELFTEST PASS with failed=0' }
    Start-Sleep -Milliseconds 400
    $o = Rcon-Expect 'starbeam build room5' 'room5' 'build room5 at the configured test centre'
    $o = Rcon-Expect 'starbeam audit' 'OK' 'audit verifies the engine OK'
    $o = Rcon-Expect 'starbeam auditdeep' 'MATCH|verify=OK' 'auditdeep verifies the partition'
    $o = Rcon-Expect 'starbeam glass 24 -56 24 10' 'glass audit' 'glass house audit runs'
    $o = Rcon-Expect 'starbeam viz 12 2' 'A |=125|viz' 'viz returns visualization data'
    Start-Sleep -Milliseconds 2500
    $tv = Get-LogText $latest
    if ($tv -match 'Starbeam viz particles started') { Pass 'visualization sink received data and started particles' } else { Fail 'visualization sink did not log particle start' }
    $o = Rcon-Expect 'starbeam sbm-load' 'sbm loaded' 'sbm-load restores the SBM archive into the engine'
    $o = Rcon-Expect 'starbeam archiveload' 'archive loaded' 'archiveload restores the group archive'
    $o = Rcon-Expect 'starbeam api' 'API' 'api self-check'
    $o = Rcon-Expect 'starbeam notify 11 -51 11' 'oracle=off|notify|notification' 'notify feeds a position through the event bridge'
    $o = Rcon-Expect 'starbeam runtime pause' 'region=forge-smoke' 'runtime pause'
    $o = Rcon-Expect 'starbeam runtime resume' 'region=forge-smoke' 'runtime resume'

    # ---- takeover oracle: a glass top is a barrier by default and passable under the demo oracle ----
    $o = Rcon-Expect 'starbeam set 11 -48 11 minecraft:glass' 'A=125|->' 'set glass top (default classification barrier)'
    $last = Wait-Probe 'verdict=SEALED .*groupSize=125 ' 20 'glass sealed'
    if ($last) { Pass "glass top keeps the interior SEALED under the default rule: $last" } else { Fail 'glass top did not keep the interior SEALED under the default rule' }
    $o = Rcon-Expect 'starbeam oracle demo on' 'oracle|demo' 'oracle demo on'
    Start-Sleep -Milliseconds 700
    $last = Wait-Probe 'verdict=OPEN fresh=true reason=NOT_STAR_CLOSED' 20 'demo oracle opens glass'
    if ($last) { Pass "demo takeover oracle classifies glass as passable -> probe OPEN/NOT_STAR_CLOSED: $last" } else { Fail 'demo oracle did not make the glass top passable' }
    $o = Rcon-Expect 'starbeam oracle status' 'oracle=ACTIVE|demo=ON|classes=1' 'oracle status shows takeover active'
    $o = Rcon-Expect 'starbeam oracle demo off' 'oracle|demo' 'oracle demo off'
    $last = Wait-Probe 'verdict=SEALED .*groupSize=125 ' 20 'oracle off resealed'
    if ($last) { Pass "demo oracle off -> SEALED groupSize=125 again: $last" } else { Fail 'probe did not return to SEALED 125 after oracle demo off' }

    # ---- edit commands use PlatformWorldEditor ----
    $o = Rcon-Expect 'starbeam break 11 -48 11' '->' 'break command'
    $last = Wait-Probe 'verdict=OPEN fresh=true reason=NOT_STAR_CLOSED' 20 'break cmd opens'
    if ($last) { Pass "break command opened the box: $last" } else { Fail 'break command did not open the box' }
    $o = Rcon-Expect 'starbeam set 11 -48 11 minecraft:stone' 'A=125|->' 'set stone command'
    $last = Wait-Probe 'verdict=SEALED .*groupSize=125 ' 20 'set stone resealed'
    if ($last) { Pass "set stone command re-sealed the box: $last" } else { Fail 'set stone command did not re-seal the box' }
}

# ---- stop ---------------------------------------------------------------------------------
if (-not $proc.HasExited) {
    if ($KeepRunning) {
        Write-Host "KeepRunning set; leaving PID $($proc.Id) running"
    } else {
        try { $r = Invoke-Rcon 'stop'; Write-Host "RCON stop -> $r" } catch { Write-Host "RCON stop error: $($_.Exception.Message)" }
        if (-not $proc.WaitForExit(45000)) {
            Fail 'Server did not exit within 45s of RCON stop; killing smoke process'
            try { $proc.Kill() } catch { }
        } else {
            Pass "Server exited gracefully"
        }
    }
}
if (-not $KeepRunning) {
    Start-Sleep -Milliseconds 500
    $tEnd = Get-LogText $latest
    if ($tEnd -match 'STARBEAM_STOPPING') { Pass 'STARBEAM_STOPPING logged' } else { Fail 'STARBEAM_STOPPING not found' }
    if ($tEnd -match 'STARBEAM_STOPPED (host closed|service closed)') { Pass 'STARBEAM_STOPPED logged' } else { Fail 'STARBEAM_STOPPED not found' }
    $consoleErr = Get-LogText $errLog
    if ($consoleErr -match 'starbeam') { Fail 'starbeam-related error on stderr' }
}

Write-Host ''
Write-Host '==================== RESULT ===================='
if ($failures.Count -eq 0) {
    Write-Host 'SMOKE PASS: all adapter lifecycle / block-event / command / archive / oracle / takeover assertions passed' -ForegroundColor Green
    exit 0
} else {
    Write-Host ("SMOKE FAIL: {0} failure(s)" -f $failures.Count) -ForegroundColor Red
    foreach ($f in $failures) { Write-Host " - $f" }
    Write-Host '--- logs\latest.log tail ---'
    $txt = Get-LogText $latest
    if ($txt) { ($txt -split "`r?`n" | Select-Object -Last 60) -join "`n" }
    Write-Host '--- console.err.log tail ---'
    $txt = Get-LogText $errLog
    if ($txt) { ($txt -split "`r?`n" | Select-Object -Last 40) -join "`n" }
    exit 1
}

