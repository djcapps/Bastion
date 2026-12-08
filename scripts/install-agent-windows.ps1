<#
.SYNOPSIS
    Install bastion-agent.exe on Windows, optionally register background auto-start,
    allow TCP port 9842 through Windows Firewall, and pop open the pairing QR code.
.EXAMPLE
    .\install-agent-windows.ps1 -AutoStart -PairNow
#>
param(
    [int]$Port = 9842,
    [switch]$AutoStart,
    [switch]$PairNow
)

$ErrorActionPreference = 'Stop'
$root = Split-Path -Parent $PSScriptRoot
$src = Join-Path $root "target\release\bastion-agent.exe"
if (-not (Test-Path $src)) {
    throw "Build bastion-agent first: cargo build -p bastion-agent --release"
}

$dstDir = Join-Path $env:LOCALAPPDATA "Programs\Bastion"
New-Item -ItemType Directory -Force -Path $dstDir | Out-Null
$dst = Join-Path $dstDir "bastion-agent.exe"

# Stop any running background bastion-agent before replacing binary
Get-Process -Name "bastion-agent" -ErrorAction SilentlyContinue | Stop-Process -Force -ErrorAction SilentlyContinue
Start-Sleep -Milliseconds 300
Copy-Item $src $dst -Force

$userPath = [Environment]::GetEnvironmentVariable("Path", "User")
if ($userPath -notlike "*$dstDir*") {
    [Environment]::SetEnvironmentVariable("Path", "$userPath;$dstDir", "User")
    $env:PATH = "$dstDir;$env:PATH"
}

# Best-effort Windows Firewall allow rule for LAN/Tailscale TCP port
$isAdmin = ([Security.Principal.WindowsPrincipal][Security.Principal.WindowsIdentity]::GetCurrent()).IsInRole(
    [Security.Principal.WindowsBuiltInRole]::Administrator
)
if ($isAdmin) {
    $rule = Get-NetFirewallRule -DisplayName "Bastion Host Agent" -ErrorAction SilentlyContinue
    if (-not $rule) {
        New-NetFirewallRule -DisplayName "Bastion Host Agent" -Direction Inbound -Action Allow `
            -Protocol TCP -LocalPort $Port -Profile Private,Domain | Out-Null
        Write-Host "Firewall:   Allowed TCP/$Port on Private & Domain profiles"
    }
} else {
    Write-Host "Firewall:   Tip (run once as Admin if LAN blocked):"
    Write-Host "            New-NetFirewallRule -DisplayName 'Bastion Host Agent' -Direction Inbound -Action Allow -Protocol TCP -LocalPort $Port -Profile Private"
}

if ($AutoStart) {
    $taskName = "BastionHostAgent"
    $action = New-ScheduledTaskAction -Execute $dst -Argument "serve --port $Port"
    $trigger = New-ScheduledTaskTrigger -AtLogOn -User $env:USERNAME
    $settings = New-ScheduledTaskSettingsSet -AllowStartIfOnBatteries -DontStopIfGoingOnBatteries -RestartCount 3 -RestartInterval (New-TimeSpan -Minutes 1)
    Register-ScheduledTask -TaskName $taskName -Action $action -Trigger $trigger -Settings $settings -Force | Out-Null
    Write-Host "AutoStart:  Registered logon task '$taskName'"
}

Write-Host ""
Write-Host "Installed:  $dst"
Write-Host "Serve+Pair: bastion-agent serve --pair --open-qr"
Write-Host "New QR:     bastion-agent pair --open-qr"
Write-Host "Status:     bastion-agent status"

if ($PairNow) {
    & $dst pair --port $Port --open-qr
}
