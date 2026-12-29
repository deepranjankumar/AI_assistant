# One-time setup of a Windows development machine: checks the JDK, installs the Android SDK
# packages this project builds with, and fetches the llama.cpp and whisper.cpp sources.
. "$PSScriptRoot\common.ps1"
Need-Jdk
Find-Sdk

$sdkmanager = Join-Path $env:ANDROID_HOME "cmdline-tools\latest\bin\sdkmanager.bat"
if (-not (Test-Path $sdkmanager)) { Fail "sdkmanager not found at $sdkmanager. In Android Studio: SDK Manager > SDK Tools > 'Android SDK Command-line Tools (latest)'." }
Write-Host "Installing Android SDK packages (platform 37.2, build tools, NDK r29, CMake)..."
& $sdkmanager "platform-tools" "platforms;android-37.2" "build-tools;37.0.0" "ndk;29.0.14206865" "cmake;3.31.6"
if ($LASTEXITCODE -ne 0) { Fail "sdkmanager failed. Accept the licences with: sdkmanager --licenses" }

Write-Host "Fetching native sources (llama.cpp, whisper.cpp)..."
& git submodule update --init --depth 1
if ($LASTEXITCODE -ne 0) { Fail "git submodule update failed." }

"sdk.dir=" + ($env:ANDROID_HOME -replace '\\', '/') | Set-Content -Encoding ASCII local.properties
Write-Host ""
Write-Host "Ready. Next:"
Write-Host "  scripts\test.ps1            run the unit tests"
Write-Host "  scripts\build-android.ps1   build the APK"
