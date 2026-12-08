<#
.SYNOPSIS
    Stamp your GitHub owner/repo into docs/ (download site + 1-line installers) so
    GitHub Pages and GitHub Releases work end-to-end with zero manual edits.
.EXAMPLE
    .\scripts\configure-github.ps1 -Repo "djcap/Bastion"
#>
param(
    [Parameter(Mandatory=$true)]
    [string]$Repo
)

$ErrorActionPreference = 'Stop'
$root = Split-Path -Parent $PSScriptRoot
$targets = @(
    (Join-Path $root "docs\index.html"),
    (Join-Path $root "docs\install.ps1"),
    (Join-Path $root "docs\install.sh")
)

foreach ($f in $targets) {
    $raw = Get-Content -LiteralPath $f -Raw -Encoding UTF8
    $updated = $raw -replace 'YOUR_GITHUB_USER/Bastion', $Repo
    Set-Content -LiteralPath $f -Value $updated -Encoding UTF8 -NoNewline
    Write-Host "Updated: $f -> $Repo"
}

$owner, $name = $Repo.Split('/')
Write-Host ""
Write-Host "Next steps to go live on GitHub:" -ForegroundColor White
Write-Host "  1. git init && git branch -M main"
Write-Host "  2. git add . && git commit -m 'Initial Bastion release'"
Write-Host "  3. git remote add origin https://github.com/$Repo.git && git push -u origin main"
Write-Host "  4. git tag v0.1.0-beta.1 && git push origin v0.1.0-beta.1"
Write-Host "  5. In GitHub repo Settings -> Pages -> Source: 'GitHub Actions'"
Write-Host ""
Write-Host "Your live desktop download page will be:" -ForegroundColor Green
Write-Host "  https://$owner.github.io/$name/"
Write-Host "Your Play Store Privacy Policy URL will be:" -ForegroundColor Green
Write-Host "  https://$owner.github.io/$name/privacy.html"
