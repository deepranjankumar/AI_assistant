# Runs the on-device tests on the connected phone or a running emulator: hardware-backed
# encryption, the encrypted database file, native AI libraries loading under Android, system
# alarms, the network isolation self-test and the app starting.
. "$PSScriptRoot\common.ps1"
Need-Jdk; Find-Sdk; Adb-One
Gradle ":app:connectedDebugAndroidTest" @args
Write-Host "Device tests passed. Report: app\build\reports\androidTests\connected"
