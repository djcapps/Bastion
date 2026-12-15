# Install Bastion Agent for this Windows user and open its pairing page.
# Invoke-RestMethod https://djcapps.github.io/Bastion/install.ps1 | Invoke-Expression
& {
    $ErrorActionPreference = 'Stop'
    $ProgressPreference = 'SilentlyContinue'
    $repo = if ($env:BASTION_REPO) { $env:BASTION_REPO } else { 'djcapps/Bastion' }
    $release = if ($env:BASTION_TAG) { "download/$env:BASTION_TAG" } else { 'latest/download' }
    $url = "https://github.com/$repo/releases/$release"
    $asset = 'bastion-agent-windows-x64.exe'

    $dir = [IO.Path]::GetFullPath($env:LOCALAPPDATA)
    foreach ($name in 'Programs', 'Bastion') {
        $dir = Join-Path $dir $name
        $folder = [IO.Directory]::CreateDirectory($dir)
        if ($folder.Attributes -band [IO.FileAttributes]::ReparsePoint) {
            throw "Choose a local installation directory. $dir is a link."
        }
    }
    $dst = Join-Path $dir 'bastion-agent.exe'
    $stage = Join-Path $dir ("bastion-" + [guid]::NewGuid() + '.exe')
    $info = "$stage.txt"

    function Get-InstalledBastion {
        Get-Process -Name 'bastion-agent' -ErrorAction SilentlyContinue |
            Where-Object { $_.Path -eq $dst }
    }

    Write-Host "Downloading and verifying $asset..."
    try {
        Invoke-WebRequest -UseBasicParsing -Uri "$url/SHA256SUMS.txt" -OutFile $info -TimeoutSec 30
        $rows = @(Get-Content -LiteralPath $info | Where-Object {
            $_ -cmatch ('^\S+[ \t]+\*?' + [regex]::Escape($asset) + '$')
        })
        if ($rows.Count -ne 1 -or $rows[0] -notmatch '^[0-9a-f]{64}[ \t]') {
            throw "Missing or ambiguous checksum for $asset."
        }
        $expected = $rows[0].Substring(0, 64)
        Invoke-WebRequest -UseBasicParsing -Uri "$url/$asset" -OutFile $stage -TimeoutSec 120
        if (!(Get-Item -LiteralPath $stage).Length -or (Get-FileHash -LiteralPath $stage -Algorithm SHA256).Hash -ne $expected) {
            throw "Checksum failed for $asset. The installed agent was left in place."
        }
        $probe = Start-Process -FilePath $stage -ArgumentList '--version' -WindowStyle Hidden -RedirectStandardOutput $info -Wait -PassThru
        $version = (Get-Content -LiteralPath $info -Raw).Trim()
        if ($probe.ExitCode -ne 0 -or $version -notmatch '^bastion-agent \d+\.\d+\.\d+') {
            throw 'The downloaded agent cannot run on this computer.'
        }
        if ($env:BASTION_TAG -and $version -ne "bastion-agent $($env:BASTION_TAG -replace '^v')") {
            throw "The agent version does not match $env:BASTION_TAG."
        }
        $legacy = $version -eq 'bastion-agent 1.0.0'

        # Keep a running copy of this version and its sessions intact.
        $current = Get-Item -LiteralPath $dst -Force -ErrorAction SilentlyContinue
        if ($current -and ($current.PSIsContainer -or ($current.Attributes -band [IO.FileAttributes]::ReparsePoint))) {
            throw "Expected a regular executable at $dst."
        }
        if ([IO.Path]::GetDirectoryName([IO.Path]::GetFullPath($dst)) -ne $dir -or
            (Get-Item -LiteralPath $stage).DirectoryName -ne $dir) { throw 'Invalid installation path.' }
        if (!$current) {
            [IO.File]::Move($stage, $dst)
        } elseif ((Get-FileHash -LiteralPath $dst -Algorithm SHA256).Hash -ne $expected) {
            foreach ($agent in Get-InstalledBastion) {
                Stop-Process -InputObject $agent -Force
                if (!$agent.WaitForExit(5000)) { throw 'Close the running Bastion Agent and try again.' }
            }
            [IO.File]::Replace($stage, $dst, [NullString]::Value)
        }
    } finally {
        Remove-Item -LiteralPath $stage, $info -Force -ErrorAction SilentlyContinue
    }

    $state = if ($env:BASTION_DATA_DIR) { $env:BASTION_DATA_DIR } else { Join-Path $env:USERPROFILE '.bastion' }
    $fresh = !(Test-Path -LiteralPath (Join-Path $state 'agent-cert.pem')) -and
             !(Test-Path -LiteralPath (Join-Path $state 'authorized_clients.json'))
    $setup = Start-Process -FilePath $dst -ArgumentList 'install' -WindowStyle Hidden -Wait -PassThru
    if ($setup.ExitCode -ne 0) { throw "Could not enable startup at login. Open $dst to start manually." }

    # Version 1.0 registers the task without starting it. Newer agents start it themselves.
    if ($legacy -and !(Get-InstalledBastion)) {
        $task = Get-ScheduledTask -TaskPath '\' -TaskName 'BastionHostAgent'
        if ($task.Actions.Count -ne 1 -or $task.Actions.Execute -ne $dst) { throw 'Unexpected Bastion login task.' }
        Start-ScheduledTask -InputObject $task
    }
    for ($attempt = 0; $attempt -lt 30; $attempt++) {
        foreach ($agent in Get-InstalledBastion) {
            $ports = Get-NetTCPConnection -OwningProcess $agent.Id -State Listen -ErrorAction SilentlyContinue
            if ($ports.LocalPort -notcontains 9842) { continue }
            $page = $ports | Where-Object { $_.LocalAddress -eq '127.0.0.1' -and $_.LocalPort -in 9845..9852 } |
                Select-Object -First 1
            if (!$page) { continue }
            if ($legacy) {
                # Launching 1.0 a second time would replace its existing QR code.
                Start-Process -FilePath "http://127.0.0.1:$($page.LocalPort)/"
            } elseif (Test-Path -LiteralPath (Join-Path $state 'portal-9842.txt') -PathType Leaf) {
                # The agent owns its private link. Never read or print the capability.
                if ($fresh) {
                    Start-Process -FilePath $dst -ArgumentList 'pair', '--open-portal' -WindowStyle Hidden
                } else {
                    Start-Process -FilePath $dst -WindowStyle Hidden
                }
            } else { continue }
            Write-Host 'Opening Bastion Agent. Keep the pairing code private.'
            return
        }
        Start-Sleep -Milliseconds 400
    }
    Write-Warning "The background agent is still starting. Open $dst to retry."
}
