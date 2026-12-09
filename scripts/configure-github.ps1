<#
.SYNOPSIS
    Set the repository name used by the download page and installers.
.EXAMPLE
    .\scripts\configure-github.ps1 -Repo "djcapps/Bastion"
#>
param(
    [Parameter(Mandatory = $true)]
    [ValidatePattern('^[A-Za-z0-9-]+/[A-Za-z0-9._-]+$')]
    [string]$Repo
)

$ErrorActionPreference = 'Stop'
$docs = Join-Path (Split-Path -Parent $PSScriptRoot) 'docs'
$page = [IO.File]::ReadAllText((Join-Path $docs 'index.html'))
$match = [regex]::Match($page, 'const DEFAULT_REPO = "([^"]+)"')
if (!$match.Success) { throw 'Could not find the download page repository setting.' }
$old = $match.Groups[1].Value
$oldOwner, $oldName = $old.Split('/')
$owner, $name = $Repo.Split('/')
$site = "https://$owner.github.io/$name"
$oldSite = "https://$oldOwner.github.io/$oldName"
foreach ($file in 'index.html', 'install.ps1', 'install.sh') {
    $path = Join-Path $docs $file
    $original = [IO.File]::ReadAllText($path)
    $updated = [regex]::Replace($original, [regex]::Escape($oldSite), $site, 'IgnoreCase')
    $updated = [regex]::Replace($updated, [regex]::Escape($old), $Repo, 'IgnoreCase')
    if ($updated -cne $original) {
        [IO.File]::WriteAllText($path, $updated, [Text.UTF8Encoding]::new($false))
    }
}
Write-Host "Repository: $Repo"
Write-Host "Pages URL: $site/"
Write-Host "The Pages workflow deploys docs/ when the repository owner enables GitHub Actions as the Pages source."
