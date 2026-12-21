<#
.SYNOPSIS
  Minimal Minecraft RCON client used for the Starbeam Sponge live smoke test.

.DESCRIPTION
  Sends each command line from -CommandsFile (or -Commands) to a running SpongeVanilla server's
  RCON port and writes ">>> command" + the raw RCON reply to stdout / -OutFile. No third-party
  modules are required (plain TcpClient; Minecraft RCON protocol: length-prefixed LE packets,
  type 3 = login, type 2 = command, type 0 = response).

  NOTE: SpongeVanilla 1.20.6-11.0.0 acknowledges RCON commands with an empty response packet and
  writes the Starbeam command output to the server console/log instead; the authoritative live
  evidence is therefore the server log (see build/runtime-verification-1.20.6.log).

.EXAMPLE
  powershell -NoProfile -ExecutionPolicy Bypass -File tools\rcon-smoke.ps1 `
      -Port 25575 -Password starbeam -CommandsFile tools\smoke-commands.txt -OutFile ..\build\rcon-smoke.log
#>
param(
    [string]$HostName = '127.0.0.1',
    [int]$Port = 25575,
    [string]$Password = 'starbeam',
    [string]$CommandsFile,
    [string[]]$Commands,
    [string]$OutFile,
    [int]$TimeoutMs = 120000
)

$ErrorActionPreference = 'Stop'
$utf8 = New-Object System.Text.UTF8Encoding($false)

if ($CommandsFile) {
    $Commands = @(Get-Content -LiteralPath $CommandsFile -Encoding UTF8 | Where-Object { $_.Trim() -ne '' -and -not $_.TrimStart().StartsWith('#') })
}
if (-not $Commands -or $Commands.Count -eq 0) { throw 'No commands given (-Commands or -CommandsFile).' }

function Write-Packet {
    param([System.IO.Stream]$Stream, [int]$Id, [int]$Type, [string]$Body)
    $payload = $utf8.GetBytes($Body)
    $len = 4 + 4 + $payload.Length + 2
    $buf = New-Object byte[] (4 + $len)
    [Array]::Copy([BitConverter]::GetBytes([int]$len), 0, $buf, 0, 4)
    [Array]::Copy([BitConverter]::GetBytes([int]$Id), 0, $buf, 4, 4)
    [Array]::Copy([BitConverter]::GetBytes([int]$Type), 0, $buf, 8, 4)
    [Array]::Copy($payload, 0, $buf, 12, $payload.Length)
    $Stream.Write($buf, 0, $buf.Length)
    $Stream.Flush()
}

function Read-Exact {
    param([System.IO.Stream]$Stream, [int]$Count)
    $buf = New-Object byte[] $Count
    $off = 0
    while ($off -lt $Count) {
        $n = $Stream.Read($buf, $off, $Count - $off)
        if ($n -le 0) { throw 'RCON connection closed while reading.' }
        $off += $n
    }
    return ,$buf
}

function Read-Packet {
    param([System.IO.Stream]$Stream)
    $lenBytes = Read-Exact $Stream 4
    $len = [BitConverter]::ToInt32($lenBytes, 0)
    if ($len -lt 10 -or $len -gt 1048576) { throw "Invalid RCON packet length: $len" }
    $rest = Read-Exact $Stream $len
    $id = [BitConverter]::ToInt32($rest, 0)
    $type = [BitConverter]::ToInt32($rest, 4)
    $bodyLen = $len - 10
    $body = ''
    if ($bodyLen -gt 0) { $body = $utf8.GetString($rest, 8, $bodyLen) }
    return [pscustomobject]@{ Id = $id; Type = $type; Body = $body }
}

$client = New-Object System.Net.Sockets.TcpClient
$client.ReceiveTimeout = $TimeoutMs
$client.SendTimeout = 30000
$client.Connect($HostName, $Port)
$stream = $client.GetStream()
$lines = New-Object System.Collections.Generic.List[string]

try {
    Write-Packet $stream 1 3 $Password
    $login = Read-Packet $stream
    if ($login.Id -eq -1) { throw 'RCON authentication failed.' }
    $lines.Add("# RCON $HostName`:$Port — $(Get-Date -Format 'yyyy-MM-dd HH:mm:ss zzz')")
    foreach ($cmd in $Commands) {
        $c = $cmd.Trim()
        Write-Packet $stream 2 2 $c
        $reply = Read-Packet $stream
        $lines.Add('')
        $lines.Add(">>> $c")
        $lines.Add([string]$reply.Body)
        Write-Host ">>> $c"
        Write-Host ([string]$reply.Body)
    }
} finally {
    try { $stream.Dispose() } catch { }
    try { $client.Close() } catch { }
}

if ($OutFile) {
    $target = if ([System.IO.Path]::IsPathRooted($OutFile)) { $OutFile } else { Join-Path (Get-Location).Path $OutFile }
    $parent = Split-Path -Parent $target
    if ($parent -and -not (Test-Path -LiteralPath $parent)) { New-Item -ItemType Directory -Force $parent | Out-Null }
    [System.IO.File]::WriteAllLines($target, $lines.ToArray(), $utf8)
}
