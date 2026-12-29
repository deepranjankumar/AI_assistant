# Runs the tests that need nothing but this computer: planning, parsing, review, reports, memory
# search, encryption (core), and the Android layer on a simulated Android framework (app).
. "$PSScriptRoot\common.ps1"
Need-Jdk
Gradle ":core:test" ":engine:test" ":app:testDebugUnitTest" @args
Write-Host "Unit tests passed. Reports: core\build\reports\tests, app\build\reports\tests"
