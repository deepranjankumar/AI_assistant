# Builds the Android app.
#   scripts\build-android.ps1            release APK for the phone (arm64)
#   scripts\build-android.ps1 debug      debug APK (arm64 + x86_64, for phone and emulator)
# Without keystore.properties the release APK is signed with the debug key so that it still
# installs; run scripts\create-keystore.ps1 once to get a permanent key of your own.
param([ValidateSet("release", "debug")][string]$Variant = "release")
. "$PSScriptRoot\common.ps1"
Need-Jdk
Find-Sdk
if (-not (Test-Path "third_party\llama.cpp\CMakeLists.txt")) { Fail "Native sources are missing. Run scripts\setup-dev.ps1 first." }

if ($Variant -eq "release") { Gradle ":app:assembleRelease"; $apk = "app\build\outputs\apk\release\app-release.apk" }
else { Gradle ":app:assembleDebug"; $apk = "app\build\outputs\apk\debug\app-debug.apk" }
if (-not (Test-Path $apk)) { Fail "Build finished but $apk was not produced." }
New-Item -ItemType Directory -Force dist | Out-Null
$out = "dist\DeepranjanAI-$Variant.apk"
Copy-Item $apk $out -Force
Write-Host ""
Write-Host ("APK: {0} ({1:N0} MB)" -f $out, ((Get-Item $out).Length / 1MB))
Write-Host "SHA-256: $(Sha256-Of $out)"
if (-not (Test-Path keystore.properties)) { Write-Host "Note: signed with the debug key (no keystore.properties). See scripts\create-keystore.ps1." }
