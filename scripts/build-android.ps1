<#
.SYNOPSIS
    Cross-compile bastion-core (Rust -> Android arm64-v8a + x86_64) and assemble Bastion Android APK/AAB.
.EXAMPLE
    .\build-android.ps1           # Fast debug APK
    .\build-android.ps1 -Release  # Signed Play Store AAB + Release APK
#>
param(
    [switch]$Release
)

$ErrorActionPreference = 'Stop'
$root = Split-Path -Parent $PSScriptRoot

$env:PATH = "$env:USERPROFILE\.cargo\bin;$env:PATH"
$javaHome = (Get-ChildItem "$env:LOCALAPPDATA\Programs\Temurin" -Directory -Filter "jdk-21*" | Sort-Object Name -Descending | Select-Object -First 1).FullName
$sdkRoot = "$env:LOCALAPPDATA\Android\Sdk"
$env:JAVA_HOME = $javaHome
$env:ANDROID_HOME = $sdkRoot
$env:ANDROID_SDK_ROOT = $sdkRoot
$env:ANDROID_NDK_HOME = "$sdkRoot\ndk\27.2.12479018"
$env:PATH = "$javaHome\bin;$env:PATH"

Set-Location $root
Write-Host "=== [1/2] Building libbastion_core.so (arm64-v8a + x86_64) ==="
cargo ndk -t arm64-v8a -t x86_64 -o android\app\src\main\jniLibs build -p bastion-core --release
if ($LASTEXITCODE -ne 0) { throw "cargo-ndk build failed" }

Set-Location (Join-Path $root "android")
if ($Release) {
    Write-Host "=== [2/2] Assembling Signed Play Store AAB + Release APK ==="
    & .\gradlew.bat bundleRelease assembleRelease --no-daemon
    if ($LASTEXITCODE -ne 0) { throw "Gradle release build failed" }

    $aab = Join-Path $root "android\app\build\outputs\bundle\release\app-release.aab"
    $apk = Join-Path $root "android\app\build\outputs\apk\release\app-release.apk"
    Write-Host "AAB READY: $aab ($([math]::Round((Get-Item $aab).Length / 1MB, 2)) MB)"
    Write-Host "APK READY: $apk ($([math]::Round((Get-Item $apk).Length / 1MB, 2)) MB)"
} else {
    Write-Host "=== [2/2] Assembling Bastion Android Debug APK ==="
    & .\gradlew.bat assembleDebug --no-daemon
    if ($LASTEXITCODE -ne 0) { throw "Gradle assembleDebug failed" }

    $apk = Join-Path $root "android\app\build\outputs\apk\debug\app-debug.apk"
    Write-Host "APK READY: $apk ($([math]::Round((Get-Item $apk).Length / 1MB, 2)) MB)"
}
