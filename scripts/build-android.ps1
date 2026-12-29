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

# The release build also produces its on-device tests, signed with the same key, so that the phone
# can check itself from a clone (scripts/phone.sh test) without building anything.
$tests = $null
if ($Variant -eq "release") {
    Gradle ":app:assembleRelease" ":app:assembleReleaseAndroidTest" "-PtestBuildType=release"
    $apk = "app\build\outputs\apk\release\app-release.apk"
    $tests = "app\build\outputs\apk\androidTest\release\app-release-androidTest.apk"
}
else { Gradle ":app:assembleDebug"; $apk = "app\build\outputs\apk\debug\app-debug.apk" }
if (-not (Test-Path $apk)) { Fail "Build finished but $apk was not produced." }
New-Item -ItemType Directory -Force dist | Out-Null
$out = "dist\DeepranjanAI-$Variant.apk"
Copy-Item $apk $out -Force
if ($tests -and (Test-Path $tests)) { Copy-Item $tests "dist\DeepranjanAI-acceptance-tests.apk" -Force; Write-Host "Tests: dist\DeepranjanAI-acceptance-tests.apk" }
Write-Host ""
Write-Host ("APK: {0} ({1:N0} MB)" -f $out, ((Get-Item $out).Length / 1MB))
Write-Host "SHA-256: $(Sha256-Of $out)"
if (-not (Test-Path keystore.properties)) { Write-Host "Note: signed with the debug key (no keystore.properties). See scripts\create-keystore.ps1." }
