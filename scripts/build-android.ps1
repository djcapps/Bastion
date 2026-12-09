<#
.SYNOPSIS
    Build the local JNI libraries and assemble the Android app.
.EXAMPLE
    .\scripts\build-android.ps1 -Release
#>
param([switch]$Release)
$ErrorActionPreference = 'Stop'
$root = Split-Path -Parent $PSScriptRoot
$env:PATH = "$env:USERPROFILE\.cargo\bin;$env:PATH"
if (-not $env:JAVA_HOME) {
    $env:JAVA_HOME = (Get-ChildItem "$env:LOCALAPPDATA\Programs\Temurin" -Directory -Filter 'jdk-21*' |
        Sort-Object Name -Descending | Select-Object -First 1).FullName
}
if (-not $env:ANDROID_HOME) { $env:ANDROID_HOME = "$env:LOCALAPPDATA\Android\Sdk" }
if (-not $env:ANDROID_NDK_HOME) { $env:ANDROID_NDK_HOME = "$env:ANDROID_HOME\ndk\27.2.12479018" }
$env:PATH = "$env:JAVA_HOME\bin;$env:PATH"
if ($Release -and !(Test-Path "$root\android\keystore.properties") -and !$env:BASTION_KEYSTORE_PATH) {
    throw 'Release signing requires android/keystore.properties or BASTION_KEYSTORE_PATH and its CI signing credentials.'
}
Push-Location $root
try {
    cargo ndk -P 28 -t arm64-v8a -t x86_64 -o android\app\src\main\jniLibs build --locked -p bastion-core --release
    if ($LASTEXITCODE) { throw 'Native build failed.' }
    Set-Location android
    $tasks = if ($Release) { @('assembleRelease', 'bundleRelease') } else { @('assembleDebug') }
    & .\gradlew.bat @tasks
    if ($LASTEXITCODE) { throw 'Gradle build failed.' }
    if ($Release) {
        $apk = 'app/build/outputs/apk/release/app-release.apk'
        $bundle = 'app/build/outputs/bundle/release/app-release.aab'
        & "$env:ANDROID_HOME/build-tools/35.0.0/apksigner.bat" verify $apk
        if ($LASTEXITCODE) { throw 'APK signature verification failed.' }
        & "$env:JAVA_HOME/bin/jarsigner" -verify $bundle
        if ($LASTEXITCODE) { throw 'App Bundle verification failed.' }
        & "$env:JAVA_HOME/bin/keytool" -printcert -jarfile $bundle
        if ($LASTEXITCODE) { throw 'App Bundle signing certificate missing.' }
        Write-Host "Signed packages: $apk and $bundle"
    } else { Write-Host 'Debug APK: android/app/build/outputs/apk/debug/app-debug.apk' }
} finally { Pop-Location }
