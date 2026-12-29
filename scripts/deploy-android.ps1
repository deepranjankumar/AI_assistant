# Installs the app on the phone connected by USB (USB debugging must be on).
#   scripts\deploy-android.ps1            install dist\DeepranjanAI-release.apk (builds it if missing)
#   scripts\deploy-android.ps1 debug      install the debug build
# Your data on the phone is kept when installing an update signed with the same key.
param([ValidateSet("release", "debug")][string]$Variant = "release")
. "$PSScriptRoot\common.ps1"
Find-Sdk; Adb-One
$apk = "dist\DeepranjanAI-$Variant.apk"
if (-not (Test-Path $apk)) { & "$PSScriptRoot\build-android.ps1" $Variant }
Write-Host "Installing $apk ..."
& adb install -r $apk
if ($LASTEXITCODE -ne 0) { Fail "Installation failed. If it says the signatures do not match, the app on the phone was signed with a different key: back up from Settings > Backup, uninstall, then install again." }
& adb shell monkey -p $AppId -c android.intent.category.LAUNCHER 1 | Out-Null
Write-Host "Installed and started. The app does not need this computer from here on."
