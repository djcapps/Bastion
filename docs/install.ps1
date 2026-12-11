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

Write-Host "Opening the background agent's QR pairing dashboard..." -ForegroundColor Green
# Older release binaries register the task without starting it during this login.
Start-ScheduledTask -TaskName 'BastionHostAgent'
$deadline = [DateTime]::UtcNow.AddSeconds(30)
$portal = $null
do {
    $agentIds = @(Get-Process -Name 'bastion-agent' -ErrorAction SilentlyContinue |
        Where-Object { $_.Path -eq $dst } | Select-Object -ExpandProperty Id)
    if ($agentIds.Count) {
        $portal = Get-NetTCPConnection -OwningProcess $agentIds -State Listen -LocalAddress '127.0.0.1' -ErrorAction SilentlyContinue |
            Where-Object { $_.LocalPort -ge 9845 -and $_.LocalPort -le 9852 } | Select-Object -First 1
        if ($portal) {
            Start-Process "http://127.0.0.1:$($portal.LocalPort)"
            break
        }
    }
    Start-Sleep -Milliseconds 500
} while ([DateTime]::UtcNow -lt $deadline)
if (-not $portal) {
    Write-Warning 'The agent has not opened its dashboard yet. Open Bastion Pairing QR from the Start menu when it is ready.'
}
