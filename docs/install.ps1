<#
.SYNOPSIS
    Bastion Host Agent 1-line Windows installer (served from GitHub Pages).
    Downloads latest bastion-agent-windows-x64.exe from GitHub Releases, installs it into
    %LOCALAPPDATA%\Programs\Bastion, enables logon auto-start, and opens the QR pairing page.
.EXAMPLE
    irm https://djcapps.github.io/Bastion/install.ps1 | iex
#>
$ErrorActionPreference = 'Stop'

$repo = if ($env:BASTION_REPO) { $env:BASTION_REPO } else { "djcapps/Bastion" }
$asset = "bastion-agent-windows-x64.exe"
$releasePath = if ($env:BASTION_TAG) { "download/$env:BASTION_TAG" } else { "latest/download" }
$url = "https://github.com/$repo/releases/$releasePath/$asset"

$dstDir = Join-Path $env:LOCALAPPDATA "Programs\Bastion"
New-Item -ItemType Directory -Force -Path $dstDir | Out-Null
$dst = Join-Path $dstDir "bastion-agent.exe"
$tmp = Join-Path $dstDir "bastion-agent.download.exe"

Write-Host "Downloading Bastion Host Agent ($repo)..." -ForegroundColor White
Invoke-WebRequest -Uri $url -OutFile $tmp -UseBasicParsing

# Stop any existing running instance before swapping binary
Get-Process -Name "bastion-agent" -ErrorAction SilentlyContinue | Stop-Process -Force -ErrorAction SilentlyContinue
Start-Sleep -Milliseconds 300
Move-Item -Force $tmp $dst

Write-Host "Registering background service & Start Menu shortcut..." -ForegroundColor Gray
& $dst install
if ($LASTEXITCODE -ne 0) { throw "bastion-agent install failed" }

Write-Host "Launching Bastion Host Agent & opening QR pairing dashboard..." -ForegroundColor Green
Start-Process -FilePath $dst -WorkingDirectory $dstDir
