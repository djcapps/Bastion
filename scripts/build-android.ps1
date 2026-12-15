<#
.SYNOPSIS
    Build the local JNI libraries and assemble the Android app.
.EXAMPLE
    .\scripts\build-android.ps1 -Release
#>
param([switch]$Release)
$ErrorActionPreference = 'Stop'
$root = Split-Path -Parent $PSScriptRoot
$env:PATH = "$env:USERPROFILE\.cargo\bin;$env:PATH".Replace('"','')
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
    foreach ($abi in 'arm64-v8a','x86_64') {
        if (!(Test-Path "android/app/src/main/jniLibs/$abi/libbastion_rdp.so")) {
            throw 'Build the RDP JNI libraries first (see docs/rdp.md, scripts/build-rdp.sh).'
        }
    }
    # Rust embeds source paths in panic messages. Keep the build user's home
    # out of the package, preserving any explicit toolchain flags.
    $flags = $env:CARGO_ENCODED_RUSTFLAGS
    try {
        if (!$env:RUSTFLAGS -and !$flags) {
            $env:CARGO_ENCODED_RUSTFLAGS = "--remap-path-prefix=$env:USERPROFILE=/build"
        }
        cargo ndk -P 28 -t arm64-v8a -t x86_64 -o android\app\src\main\jniLibs build --locked -p bastion-core --release
        if ($LASTEXITCODE) { throw 'Native build failed.' }
    } finally { $env:CARGO_ENCODED_RUSTFLAGS = $flags }
    Set-Location android
    $tasks = if ($Release) { @('assembleRelease', 'bundleRelease') } else { @('assembleDebug') }
    & .\gradlew.bat @tasks
    if ($LASTEXITCODE) { throw 'Gradle build failed.' }
    if ($Release) {
        $apk = 'app/build/outputs/apk/release/app-release.apk'
        $bundle = 'app/build/outputs/bundle/release/app-release.aab'
        $cert = & "$env:ANDROID_HOME/build-tools/35.0.0/apksigner.bat" verify --print-certs-pem $apk
        if ($LASTEXITCODE -or !$cert) { throw 'APK signature verification failed.' }
        # Use only the APK's public certificate. An unsigned ZIP can pass jarsigner's exit check.
        $trust = Join-Path ([IO.Path]::GetTempPath()) ("bastion-" + [guid]::NewGuid() + ".p12")
        try {
            $cert | & "$env:JAVA_HOME/bin/keytool" -importcert -noprompt -alias apk -keystore $trust -storepass public
            if ($LASTEXITCODE) { throw 'Could not load APK certificate.' }
            $result = & "$env:JAVA_HOME/bin/jarsigner" '-J-Duser.language=en' -verify -strict -keystore $trust -storepass public $bundle apk
            if ($LASTEXITCODE -or $result -notcontains 'jar verified.') { throw 'Bundle must be fully signed by the APK signer.' }
        } finally {
            if (Test-Path -LiteralPath $trust) { Remove-Item -LiteralPath $trust }
        }
        Write-Host "Signed packages: $apk and $bundle"
    } else { Write-Host 'Debug APK: android/app/build/outputs/apk/debug/app-debug.apk' }
} finally { Pop-Location }
