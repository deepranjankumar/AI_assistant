# The acceptance run: one command that builds exactly what ships, puts it on the phone with the
# production models, exercises every feature on the phone itself, and writes a report that says
# what works, what is slow, and what to change.
#
#   scripts\acceptance.ps1                 on the phone connected by USB (production build + models)
#   scripts\acceptance.ps1 -WithReboot     also restart the phone to check recovery (you unlock it when asked)
#   scripts\acceptance.ps1 -Emulator       on a running emulator, with tiny stand-in models (checks the run itself)
#
# Options: -SkipLaptop, -SkipModels, -SkipBuild, -KeepNetwork (same meaning as in acceptance.sh).
#
# During the run on a phone, aeroplane mode is switched on (and put back afterwards). The phone will
# speak one Hindi test sentence and record five seconds from its microphone. Your own data in the
# app is left as it was.
#
# Result: dist\acceptance\report.md, report.json and a screenshot of every screen.
# Exit code 0 = everything works (possibly with things slower than target), 1 = something does not work.
param([switch]$Emulator, [switch]$SkipLaptop, [switch]$SkipModels, [switch]$SkipBuild, [switch]$WithReboot, [switch]$KeepNetwork, [switch]$Prebuilt)
# -Prebuilt: use the APKs committed in dist\ instead of building (needs only adb).
if ($Prebuilt) { $SkipLaptop = $true; $SkipBuild = $true }
. "$PSScriptRoot\common.ps1"
if (-not $Prebuilt) { Need-Jdk }
if (-not (Get-Command adb -ErrorAction SilentlyContinue)) { Find-Sdk }
Adb-One

$Profile_ = if ($Emulator) { "emulator" } else { "phone" }
$TestPkg = "$AppId.test"
$Runner = "$TestPkg/androidx.test.runner.AndroidJUnitRunner"
$Out = Join-Path $Root "dist\acceptance"
if (Test-Path $Out) { Remove-Item -Recurse -Force $Out }
New-Item -ItemType Directory -Force $Out | Out-Null
$Log = Join-Path $Out "run.log"; "" | Set-Content $Log
$script:Failed = $false
$script:Shown = 0

function Step($text) { Write-Host ""; Write-Host "== $text"; "== $text" | Add-Content $Log }
function Prop($name) { (& adb shell getprop $name | Out-String).Trim() }

# Progress lines written by the tests are shown as they accumulate in the device log.
function Show-New {
    $lines = @(& adb logcat -d 2>$null | Select-String -Pattern "ACCEPTANCE \[.*" | ForEach-Object { $_.Matches[0].Value.Trim() })
    if ($lines.Count -gt $script:Shown) {
        $lines | Select-Object -Skip $script:Shown | ForEach-Object { $t = $_ -replace '^ACCEPTANCE ', '  '; Write-Host $t.Substring(0, [Math]::Min(240, $t.Length)) }
        $script:Shown = $lines.Count
    }
}

# Runs device tests. $What = class or class#method; $Extra = hashtable of instrumentation arguments.
function Instrument($What, $Extra = @{}) {
    $args_ = @("shell", "am", "instrument", "-w", "-r", "-e", "profile", $Profile_, "-e", "class", "$AppId.$What")
    # Values travel through the device's shell: quote them, or a ";" or "(" in a sentence ends the command.
    foreach ($k in $Extra.Keys) { $args_ += @("-e", $k, ("'" + ("$($Extra[$k])" -replace "'", "") + "'")) }
    $args_ += $Runner
    $out = (& adb @args_ 2>&1 | Out-String)
    $out | Add-Content $Log
    Show-New
    if ($out -match "(?m)^OK \(") { return $true }
    ($out -split "`n" | Where-Object { $_ -match "FAILURES|Process crashed|shortMsg" } | Select-Object -First 3) | ForEach-Object { Write-Host $_ }
    return $false
}
# Records something the script measured itself into the report kept on the device.
function Note($Id, $Title, $Verdict, $Detail) {
    [void](Instrument "RecoverySteps#note" @{ id = $Id; title = ($Title -replace ' ', '_'); verdict = $Verdict; detail = ($Detail -replace ' ', '_') })
}

# ---------------------------------------------------------------------------- 1. on the laptop
if (-not $SkipLaptop) {
    Step "Laptop: unit tests (logic, Android layer)"
    & (Join-Path $Root "gradlew.bat") -q ":core:test" ":engine:test" ":app:testDebugUnitTest" *>> $Log
    if ($LASTEXITCODE -eq 0) { Write-Host "passed" } else { Write-Host "FAILED (see $Log)"; $script:Failed = $true }
}

# ---------------------------------------------------------------------------- 2. build what ships
if ($Emulator) { $bt = "debug"; $btc = "Debug" } else { $bt = "release"; $btc = "Release" }
$apk = "app\build\outputs\apk\$bt\app-$bt.apk"
$testApk = "app\build\outputs\apk\androidTest\$bt\app-$bt-androidTest.apk"
if (-not $SkipBuild) {
    Step "Build: $bt app and its device tests"
    & (Join-Path $Root "gradlew.bat") -q ":app:assemble$btc" ":app:assemble${btc}AndroidTest" "-PtestBuildType=$bt" *>> $Log
    if ($LASTEXITCODE -ne 0) { Fail "Build failed (see $Log)" }
}
if ($Prebuilt) { $apk = "dist\DeepranjanAI-release.apk"; $testApk = "dist\DeepranjanAI-acceptance-tests.apk" }
if (-not ((Test-Path $apk) -and (Test-Path $testApk))) { Fail "APKs not found. Run without -SkipBuild (or, with -Prebuilt, run 'git pull')." }

# ---------------------------------------------------------------------------- 3. install
$abi = Prop "ro.product.cpu.abi"
Step "Device: $(Prop 'ro.product.manufacturer') $(Prop 'ro.product.model'), Android $(Prop 'ro.build.version.release'), $abi"
if (-not $Emulator -and $abi -ne "arm64-v8a") { Fail "This is not an arm64 phone. For an emulator use -Emulator." }
Step "Install"
& adb install -r $apk *>> $Log
if ($LASTEXITCODE -ne 0) { Fail "Could not install the app. If the signatures do not match, the app on the device was signed with another key: back up, uninstall, run again." }
& adb install -r -t $testApk *>> $Log
if ($LASTEXITCODE -ne 0) { Fail "Could not install the device tests." }
& adb shell pm grant $AppId android.permission.POST_NOTIFICATIONS 2>$null | Out-Null
& adb shell pm grant $AppId android.permission.RECORD_AUDIO 2>$null | Out-Null
& adb logcat -c 2>$null | Out-Null
& adb shell am start -W -n "$AppId/.MainActivity" 2>$null | Out-Null     # first start creates the app's folders
Start-Sleep -Seconds 5
$Base = "/sdcard/Android/data/$AppId/files"

# ---------------------------------------------------------------------------- 4. models and fixtures
function Push-Into($Folder, $Files) {
    $dest = "$Base/$Folder"
    & adb shell "mkdir -p $dest" 2>$null | Out-Null
    foreach ($f in $Files) { & adb push $f "$dest/" *>> $Log; if ($LASTEXITCODE -ne 0) { return $false } }
    return $true
}
if (-not $SkipModels) {
    if (-not $Emulator) {
        Step "Models: download on this computer, verify, copy to the phone (about 3.7 GB the first time)"
        & "$PSScriptRoot\install-models.ps1" -Push
        if ($LASTEXITCODE -ne 0) { Fail "Model installation failed." }
    } else {
        Step "Models: tiny stand-ins for the emulator"
        $emu = if ($env:EMU_MODELS) { $env:EMU_MODELS } else { Join-Path $Root "models\emulator" }
        $llm = Join-Path $emu "test-llm.gguf"; $stt = Join-Path $emu "test-stt.bin"
        if (-not ((Test-Path $llm) -and (Test-Path $stt))) { Fail "Put a small GGUF chat model as test-llm.gguf and a small whisper model as test-stt.bin in $emu (or set EMU_MODELS)." }
        if (-not (Push-Into "import" @($llm, $stt))) { Fail "Could not copy the stand-in models." }
        # The wake-word model is small enough to use as it is: the stand-in speech model is that very file.
        & adb shell "cp $Base/import/test-stt.bin $Base/import/ggml-tiny-q8_0.bin" *>> $Log
    }
}
Step "Fixtures: speech samples"
$wavs = @(Get-ChildItem (Join-Path $Root "tools\fixtures\*.wav") | ForEach-Object { $_.FullName })
if (-not (Push-Into "fixtures" $wavs)) { Fail "Could not copy the speech samples to the device." }

# ---------------------------------------------------------------------------- 5. offline
$airplaneWas = $null
function Restore-Network { if ($airplaneWas -and $airplaneWas -ne "enabled") { & adb shell cmd connectivity airplane-mode disable 2>$null | Out-Null } }
try {
    if (-not $KeepNetwork -and -not $Emulator) {
        $airplaneWas = (& adb shell cmd connectivity airplane-mode 2>$null | Out-String).Trim()
        Step "Aeroplane mode on for the run (it was: $airplaneWas)"
        & adb shell cmd connectivity airplane-mode enable 2>$null | Out-Null
    }

    # ------------------------------------------------------------------------ 6. on the device
    & adb shell am force-stop $AppId 2>$null | Out-Null
    Step "On the device: every feature, through the app's own code (takes a while; the model is measured at several settings)"
    if (-not (Instrument "AcceptanceTest")) { $script:Failed = $true }
    # The heat check makes the phone report a made-up battery temperature. It puts the real one back itself;
    # this is for the case where the test was interrupted before it could.
    & adb shell dumpsys battery reset 2>$null | Out-Null

    Step "On the device: encryption, database, native libraries, alarms, backup"
    $suiteTitle = "Encryption, encrypted database, native libraries, system alarms, backup, app start"
    if (Instrument "DeviceTest") { Note "device-suite" $suiteTitle "pass" "All device checks passed." }
    else { Note "device-suite" $suiteTitle "fail" "One or more device checks failed; see run.log."; $script:Failed = $true }

    # ------------------------------------------------------------------------ 7. start-up time
    Step "Start-up time"
    $times = @()
    foreach ($i in 1..3) {
        & adb shell am force-stop $AppId 2>$null | Out-Null; Start-Sleep -Seconds 2
        $o = (& adb shell am start -W -n "$AppId/.MainActivity" 2>$null | Out-String)
        if ($o -match "TotalTime:\s*(\d+)") { $times += [int]$Matches[1] }
    }
    if ($times.Count -gt 0) {
        $avg = [int](($times | Measure-Object -Average).Average)
        Write-Host "average $avg ms over $($times.Count) cold starts"
        $v = if ($Emulator) { "info" } elseif ($avg -le 3000) { "pass" } else { "slow" }
        Note "coldstart" "App opens from cold" $v "Average $avg ms over $($times.Count) cold starts."
    }

    # ------------------------------------------------------------------------ 8. recovery
    # A reminder is saved, the app is started normally (which arms the system alarm), and then the
    # condition is applied. Afterwards the record shows whether the reminder was delivered.
    function Arm-And-Start($Seconds) {
        [void](Instrument "RecoverySteps#arm" @{ seconds = $Seconds })
        & adb shell am start -n "$AppId/.MainActivity" 2>$null | Out-Null; Start-Sleep -Seconds 4
        & adb shell input keyevent KEYCODE_HOME 2>$null | Out-Null; Start-Sleep -Seconds 2
    }

    Step "Recovery: reminder while the phone is in deep idle (about 2.5 minutes)"
    Arm-And-Start 100
    & adb shell dumpsys deviceidle force-idle 2>$null | Out-Null
    Start-Sleep -Seconds 135
    & adb shell dumpsys deviceidle unforce 2>$null | Out-Null
    if (-not (Instrument "RecoverySteps#verify" @{ label = "doze" })) { $script:Failed = $true }

    Step "Recovery: the app's process is killed before the reminder is due (about 2.5 minutes)"
    Arm-And-Start 100
    $pidBefore = (& adb shell pidof $AppId | Out-String).Trim()
    # "am kill" only removes a process Android already considers in the background; give it a moment, then
    # fall back to "am stop-app", which ends the process the way the system does when it needs memory
    # (unlike a force-stop, the app's alarms are kept).
    foreach ($i in 1..5) { & adb shell am kill $AppId 2>$null | Out-Null; Start-Sleep -Seconds 2; if (-not (& adb shell pidof $AppId | Out-String).Trim()) { break } }
    if ((& adb shell pidof $AppId | Out-String).Trim()) { & adb shell am stop-app $AppId 2>$null | Out-Null; Start-Sleep -Seconds 2 }
    $pidAfter = (& adb shell pidof $AppId | Out-String).Trim()
    $killed = $true
    if (-not $pidAfter) { Write-Host "process $pidBefore was killed" }
    elseif ($pidAfter -ne $pidBefore) { Write-Host "process $pidBefore was killed (Android has already started a new one, $pidAfter)" }
    else { Write-Host "the process could not be killed from here (still $pidAfter)"; $killed = $false }
    Start-Sleep -Seconds 130
    if (-not (Instrument "RecoverySteps#verify" @{ label = "kill" })) { $script:Failed = $true }
    if (-not $killed) { Note "kill-note" "Process kill" "info" "The app's process could not be killed from outside on this device, so the check above only shows that the reminder was delivered with the app in the background." }

    Step "Heat protection: AI work that will not stop makes the app close itself (about half a minute)"
    # The test starts work that ignores every request to stop and makes the phone report a temperature above
    # the limit. The app must then end its own process, which the test runner reports as a crashed process.
    $hk = (& adb shell am instrument -w -r -e profile $Profile_ -e class "$AppId.RecoverySteps#heatStuck" $Runner 2>&1 | Out-String)
    $hk | Add-Content $Log
    & adb shell dumpsys battery reset 2>$null | Out-Null
    $hkTold = ((& adb shell dumpsys notification --noredact 2>$null | Out-String) -match "Deepranjan AI was closed")
    $hkTitle = "Heat protection, last resort: the app closes itself if AI work will not stop"
    if ($hk -match "Process crashed") {
        if ($hkTold) {
            Write-Host "the app closed itself and left a notification saying why"
            Note "heat-kill" $hkTitle "pass" "Work that ignored every request to stop was running when the reported temperature went over the limit. The app ended its own process and left a notification saying why."
        } else {
            Write-Host "the app closed itself, but no notification was found"
            Note "heat-kill" $hkTitle "fail" "The app ended its own process but no notification explaining it was found."; $script:Failed = $true
        }
    } elseif ($hk -match "(?m)^OK \(") {
        Write-Host "skipped (the heat limit is off, or this device does not let a test change the reported temperature)"
        Note "heat-kill" $hkTitle "info" "Skipped: the heat limit is switched off, or this device does not let a test change the battery temperature it reports."
    } else {
        Write-Host "FAILED: the app did not close itself"
        Note "heat-kill" $hkTitle "fail" "Work that ignored every request to stop kept running on a phone reporting a temperature over the limit, and the app did not close itself."; $script:Failed = $true
    }

    if ($WithReboot) {
        Step "Recovery: restart of the phone (about 6 minutes)"
        Arm-And-Start 300
        & adb reboot
        Write-Host "Waiting for the phone to come back..."
        & adb wait-for-device
        while ((Prop "sys.boot_completed") -ne "1") { Start-Sleep -Seconds 3 }
        Write-Host ">>> Unlock the phone now (enter your PIN or pattern). Do NOT open the app. <<<"
        Start-Sleep -Seconds 300
        if (-not (Instrument "RecoverySteps#verify" @{ label = "reboot" })) { $script:Failed = $true }
    }
    [void](Instrument "RecoverySteps#clean")

    # ------------------------------------------------------------------------ 9. crashes
    Step "Crash scan"
    $logcat = @(& adb logcat -d 2>$null)
    $appCrash = @($logcat | Where-Object { $_ -match "Process: $([regex]::Escape($AppId))(,|$)|Fatal signal.*deepranjan" } | Select-Object -First 3)
    $anrs = @($logcat | Where-Object { $_ -match "ANR in $([regex]::Escape($AppId))" }).Count
    if ($appCrash.Count -eq 0 -and $anrs -eq 0) { Write-Host "none"; Note "crashes" "Crashes and freezes during the run" "pass" "No crash and no not-responding report for the app." }
    else {
        $appCrash | ForEach-Object { Write-Host $_; $_ | Add-Content $Log }
        $line = (($appCrash -join " ") -replace '\s+', ' ')
        Note "crashes" "Crashes and freezes during the run" "fail" ("Crash lines: " + $line.Substring(0, [Math]::Min(200, $line.Length)) + "; not-responding reports: $anrs. See run.log.")
        $script:Failed = $true
    }

    # ------------------------------------------------------------------------ 10. report
    Step "Report"
    [void](Instrument "RecoverySteps#render")
    & adb pull "$Base/acceptance/." "$Out/" *>> $Log
}
finally {
    Restore-Network
}

$report = Join-Path $Out "report.md"
if (Test-Path $report) {
    Write-Host ""; Get-Content $report | ForEach-Object { Write-Host $_ }; Write-Host ""
    Write-Host "Saved: $report, report.json, screens\"
    if (Select-String -Path $report -Pattern "\| FAIL \|" -Quiet) { $script:Failed = $true }
} else {
    Write-Host "No report was produced; see $Log"; $script:Failed = $true
}
if ($script:Failed) { exit 1 } else { exit 0 }
