# Installs a NeoForge dedicated server into platforms/neoforge/.cache/servers/<version>.
# It is used only to obtain the official deobfuscated (Mojang-named) Minecraft classes and
# NeoForge libraries for compiling / optional dev runs; it is NOT part of the mod artifact.
#
# Usage:  pwsh -File tools/install-neoforge-server.ps1 -Version 26.3.0.119 -Java C:\...\java.exe
# Needs:  local mirror proxy (tools/mirror_proxy.py 8790 ...) running, and the installer jar in
#         .cache/downloads/.  The installer's --mirror option does not rewrite
#         maven.neoforged.net, so seed_libs.py pre-populates libraries/ from the BMCLAPI mirror.
param(
  [Parameter(Mandatory=$true)][string]$Version,
  [Parameter(Mandatory=$true)][string]$Java,
  [string]$Installer = ""
)
$ErrorActionPreference = 'Stop'
$my = Split-Path -Parent $PSScriptRoot
$root = Join-Path $my ".cache\servers\$Version"
$py = 'python'
if (-not $Installer) {
  $candidates = @("neoforge-$Version-installer.jar", "forge-$Version-installer.jar")
  foreach ($c in $candidates) { $p = Join-Path "$my\.cache\downloads" $c; if (Test-Path $p) { $Installer = $p; break } }
}
if (-not $Installer -or -not (Test-Path $Installer)) { throw "installer jar not found for $Version" }
New-Item -ItemType Directory -Force -Path $root, "$my\.cache\tmp" | Out-Null
$log = Join-Path $root 'install.log'
"=== seed $Version ===" | Tee-Object -FilePath $log
& $py "$PSScriptRoot\seed_libs.py" $root $Installer 'http://127.0.0.1:8790' 2>&1 | Tee-Object -FilePath $log -Append | Select-Object -Last 4
"=== installer $Version ===" | Tee-Object -FilePath $log -Append
Push-Location $root
try {
  & $Java "-Djava.io.tmpdir=$my\.cache\tmp" -jar $Installer --installServer --mirror 'http://127.0.0.1:8790/' 2>&1 |
    Tee-Object -FilePath $log -Append | Select-Object -Last 12
  $code = $LASTEXITCODE
} finally { Pop-Location }
"=== exit $code ===" | Tee-Object -FilePath $log -Append
exit $code
