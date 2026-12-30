#!/usr/bin/env bash
# The acceptance run: one command that builds exactly what ships, puts it on the phone with the
# production models, exercises every feature on the phone itself, and writes a report that says
# what works, what is slow, and what to change.
#
#   scripts/acceptance.sh                 on the phone connected by USB (production build + models)
#   scripts/acceptance.sh --with-reboot   also restart the phone to check recovery (you unlock it when asked)
#   scripts/acceptance.sh --emulator      on a running emulator, with tiny stand-in models (checks the run itself)
#   scripts/acceptance.sh --prebuilt      use the APKs committed in dist/ instead of building (needs only adb)
#
# On the phone itself, in Termux, start it with:  bash scripts/phone.sh test
# There it uses the committed APKs, does not build, and leaves the network alone, because
# Termux reaches the phone through wireless debugging, which needs Wi-Fi.
#
# Options:
#   --skip-laptop    do not run the laptop test suites first
#   --skip-models    models are already on the phone; do not download or copy them
#   --skip-build     use the APKs already built
#   --keep-network   do not switch aeroplane mode on for the run
#
# During the run on a phone, aeroplane mode is switched on (and put back afterwards), so everything
# is proven to work with no network. The phone will speak one Hindi test sentence and record five
# seconds from its microphone. Your own data in the app is left as it was.
#
# Result: dist/acceptance/report.md, report.json and a screenshot of every screen.
# Exit code 0 = everything works (possibly with things slower than target), 1 = something does not work.
source "$(dirname "$0")/common.sh"

PROFILE="phone"; LAPTOP=1; MODELS=1; BUILD=1; REBOOT=0; AIRPLANE=1; PREBUILT=0
while [ $# -gt 0 ]; do
    case "$1" in
        --emulator) PROFILE="emulator" ;;
        --skip-laptop) LAPTOP=0 ;;
        --skip-models) MODELS=0 ;;
        --skip-build) BUILD=0 ;;
        --with-reboot) REBOOT=1 ;;
        --keep-network) AIRPLANE=0 ;;
        --prebuilt) PREBUILT=1 ;;
        *) die "Unknown option $1" ;;
    esac
    shift
done

if on_phone; then
    [ "$REBOOT" = "0" ] || die "--with-reboot cannot run from Termux: the restart would end this script and the connection. Use a computer for that check."
    PREBUILT=1; AIRPLANE=0
    command -v termux-wake-lock >/dev/null 2>&1 && termux-wake-lock || true     # keep Termux running while the app is in front
fi
if [ "$PREBUILT" = "1" ]; then LAPTOP=0; BUILD=0; fi
if [ "$LAPTOP" = "1" ] || [ "$BUILD" = "1" ]; then need_jdk; fi
need_adb; adb_one
TEST_PKG="$APP_ID.test"
RUNNER="$TEST_PKG/androidx.test.runner.AndroidJUnitRunner"
OUT="$ROOT/dist/acceptance"; rm -rf "$OUT"; mkdir -p "$OUT"
LOG="$OUT/run.log"; : > "$LOG"
step() { echo; echo "== $*"; echo "== $*" >> "$LOG"; }

# Runs device tests. $1 = class or class#method; further arguments are "key value" pairs.
# Progress lines written by the tests are shown as they accumulate in the device log.
SHOWN=0
show_new() {
    local lines; lines=$(adb logcat -d 2>/dev/null | grep -o "ACCEPTANCE \[.*" | tr -d '\r' || true)
    local n; n=$(printf '%s\n' "$lines" | grep -c . || true)
    if [ "$n" -gt "$SHOWN" ]; then printf '%s\n' "$lines" | tail -n $((n - SHOWN)) | sed 's/^ACCEPTANCE /  /' | cut -c1-240; SHOWN=$n; fi
}
instrument() {
    local what="$1"; shift
    local extra=()
    # Values travel through the device's shell: quote them, or a ";" or "(" in a sentence ends the command.
    while [ $# -gt 1 ]; do extra+=(-e "$1" "'${2//\'/}'"); shift 2; done
    local out
    out=$(adb shell am instrument -w -r -e profile "$PROFILE" -e class "$APP_ID.$what" "${extra[@]}" "$RUNNER" 2>&1) || true
    echo "$out" >> "$LOG"
    show_new
    if echo "$out" | grep -q "^OK ("; then return 0; fi
    echo "$out" | grep -E "FAILURES|Process crashed|shortMsg" | head -3
    return 1
}
# Records something the script measured itself into the report kept on the device.
note() { instrument "RecoverySteps#note" id "$1" title "$(echo "$2" | tr ' ' '_')" verdict "$3" detail "$(echo "$4" | tr ' ' '_')" >/dev/null || true; }

FAILED=0

# ---------------------------------------------------------------------------- 1. on the laptop
if [ "$LAPTOP" = "1" ]; then
    step "Laptop: unit tests (logic, Android layer)"
    ./gradlew -q :core:test :engine:test :app:testDebugUnitTest >> "$LOG" 2>&1 && echo "passed" || { echo "FAILED (see $LOG)"; FAILED=1; }
fi

# ---------------------------------------------------------------------------- 2. build what ships
if [ "$PROFILE" = "phone" ]; then BT="release"; BTC="Release"; else BT="debug"; BTC="Debug"; fi
APK="app/build/outputs/apk/$BT/app-$BT.apk"
TEST_APK="app/build/outputs/apk/androidTest/$BT/app-$BT-androidTest.apk"
if [ "$PREBUILT" = "1" ]; then
    APK="${APK_FILE:-dist/DeepranjanAI-release.apk}"; TEST_APK="${TEST_APK_FILE:-dist/DeepranjanAI-acceptance-tests.apk}"
    [ -f "$APK" ] && [ -f "$TEST_APK" ] || die "$APK or $TEST_APK is missing. They are built by scripts/build-android.sh and committed; run 'git pull'."
fi
if [ "$BUILD" = "1" ]; then
    step "Build: $BT app and its device tests"
    ./gradlew -q ":app:assemble$BTC" ":app:assemble${BTC}AndroidTest" "-PtestBuildType=$BT" >> "$LOG" 2>&1 || die "Build failed (see $LOG)"
fi
[ -f "$APK" ] && [ -f "$TEST_APK" ] || die "APKs not found. Run without --skip-build."
echo "App: $APK ($(( $(wc -c < "$APK") / 1000000 )) MB, SHA-256 $(sha256_of "$APK" | cut -c1-16)...)" | tee -a "$LOG"

# ---------------------------------------------------------------------------- 3. install
step "Device: $(adb shell getprop ro.product.manufacturer | tr -d '\r') $(adb shell getprop ro.product.model | tr -d '\r'), Android $(adb shell getprop ro.build.version.release | tr -d '\r'), $(adb shell getprop ro.product.cpu.abi | tr -d '\r')"
if [ "$PROFILE" = "phone" ]; then
    [ "$(adb shell getprop ro.product.cpu.abi | tr -d '\r')" = "arm64-v8a" ] || die "This is not an arm64 phone. For an emulator use --emulator."
fi
step "Install"
adb install -r "$APK" >> "$LOG" 2>&1 || die "Could not install the app. If the signatures do not match, the app on the device was signed with another key: back up, uninstall, run again."
adb install -r -t "$TEST_APK" >> "$LOG" 2>&1 || die "Could not install the device tests."
adb shell pm grant "$APP_ID" android.permission.POST_NOTIFICATIONS >/dev/null 2>&1 || true
adb shell pm grant "$APP_ID" android.permission.RECORD_AUDIO >/dev/null 2>&1 || true
adb logcat -c >/dev/null 2>&1 || true
# First start creates the app's folders.
adb shell am start -W -n "$APP_ID/.MainActivity" >/dev/null 2>&1 || true
sleep 5
BASE="/sdcard/Android/data/$APP_ID/files"

# ---------------------------------------------------------------------------- 4. models and fixtures
push_into() { # $1 = folder under the app's files, rest = local files
    local dest="$BASE/$1"; shift
    adb shell "mkdir -p $dest" >/dev/null 2>&1 || true
    for f in "$@"; do adb push "$f" "$dest/" >> "$LOG" 2>&1 || return 1; done
}
if [ "$MODELS" = "1" ]; then
    if [ "$PROFILE" = "phone" ]; then
        step "Models: download, verify, hand to the app (about 3.7 GB the first time)"
        bash "$ROOT/scripts/install-models.sh" --push 2>&1 | grep -E "^(ok|download|verified|push|Copied|ERROR)" || die "Model installation failed."
    else
        step "Models: tiny stand-ins for the emulator"
        EMU="${EMU_MODELS:-$ROOT/models/emulator}"
        [ -f "$EMU/test-llm.gguf" ] && [ -f "$EMU/test-stt.bin" ] || die "Put a small GGUF chat model as test-llm.gguf and a small whisper model as test-stt.bin in $EMU (or set EMU_MODELS)."
        push_into import "$EMU/test-llm.gguf" "$EMU/test-stt.bin" || die "Could not copy the stand-in models."
        # The wake-word model is small enough to use as it is: the stand-in speech model is that very file.
        adb shell "cp $BASE/import/test-stt.bin $BASE/import/ggml-tiny-q8_0.bin" >> "$LOG" 2>&1 || true
    fi
fi
step "Fixtures: speech samples"
push_into fixtures "$ROOT"/tools/fixtures/*.wav || die "Could not copy the speech samples to the device."

# ---------------------------------------------------------------------------- 5. offline
restore_network() { [ -n "${AIRPLANE_WAS:-}" ] && [ "$AIRPLANE_WAS" != "enabled" ] && adb shell cmd connectivity airplane-mode disable >/dev/null 2>&1 || true; }
if [ "$AIRPLANE" = "1" ] && [ "$PROFILE" = "phone" ]; then
    AIRPLANE_WAS=$(adb shell cmd connectivity airplane-mode 2>/dev/null | tr -d '\r' || true)
    step "Aeroplane mode on for the run (it was: ${AIRPLANE_WAS:-unknown})"
    adb shell cmd connectivity airplane-mode enable >/dev/null 2>&1 || echo "Could not switch aeroplane mode on from here; switch it on by hand for a strict offline run."
    trap restore_network EXIT
fi

# ---------------------------------------------------------------------------- 6. on the device
adb shell am force-stop "$APP_ID" >/dev/null 2>&1 || true
step "On the device: every feature, through the app's own code (takes a while; the model is measured at several settings)"
instrument "AcceptanceTest" || FAILED=1
# The heat check makes the phone report a made-up battery temperature. It puts the real one back itself;
# this is for the case where the test was interrupted before it could.
adb shell dumpsys battery reset >/dev/null 2>&1 || true

step "On the device: encryption, database, native libraries, alarms, backup"
if instrument "DeviceTest"; then note "device-suite" "Encryption, encrypted database, native libraries, system alarms, backup, app start" "pass" "All device checks passed."
else note "device-suite" "Encryption, encrypted database, native libraries, system alarms, backup, app start" "fail" "One or more device checks failed; see run.log."; FAILED=1; fi

# ---------------------------------------------------------------------------- 7. start-up time
step "Start-up time"
TOTAL=0; N=0
for i in 1 2 3; do
    adb shell am force-stop "$APP_ID" >/dev/null 2>&1; sleep 2
    T=$(adb shell am start -W -n "$APP_ID/.MainActivity" 2>/dev/null | tr -d '\r' | awk '/TotalTime/{print $2}' || true)
    [ -n "$T" ] && TOTAL=$((TOTAL + T)) && N=$((N + 1))
done
if [ "$N" -gt 0 ]; then
    AVG=$((TOTAL / N)); echo "average $AVG ms over $N cold starts"
    if [ "$PROFILE" != "phone" ]; then V="info"; elif [ "$AVG" -le 3000 ]; then V="pass"; else V="slow"; fi
    note "coldstart" "App opens from cold" "$V" "Average $AVG ms over $N cold starts."
fi

# ---------------------------------------------------------------------------- 8. recovery
# A reminder is saved, the app is started normally (which arms the system alarm), and then the
# condition is applied. Afterwards the record shows whether the reminder was delivered.
arm_and_start() { instrument "RecoverySteps#arm" seconds "$1" >/dev/null || true; adb shell am start -n "$APP_ID/.MainActivity" >/dev/null 2>&1; sleep 4; adb shell input keyevent KEYCODE_HOME >/dev/null 2>&1; sleep 2; }

step "Recovery: reminder while the phone is in deep idle (about 2.5 minutes)"
arm_and_start 100
adb shell dumpsys deviceidle force-idle >/dev/null 2>&1 || true
sleep 135
adb shell dumpsys deviceidle unforce >/dev/null 2>&1 || true
instrument "RecoverySteps#verify" label doze || FAILED=1

step "Recovery: the app's process is killed before the reminder is due (about 2.5 minutes)"
arm_and_start 100
# "pidof" reports failure when there is no such process, which is the outcome wanted here: never let that stop the script.
app_pid() { adb shell pidof "$APP_ID" 2>/dev/null | tr -d '\r' || true; }
PID_BEFORE=$(app_pid)
# "am kill" only removes a process Android already considers in the background; give it a moment, then
# fall back to "am stop-app", which ends the process the way the system does when it needs memory
# (unlike a force-stop, the app's alarms are kept).
for _ in 1 2 3 4 5; do adb shell am kill "$APP_ID" >/dev/null 2>&1 || true; sleep 2; if [ -z "$(app_pid)" ]; then break; fi; done
if [ -n "$(app_pid)" ]; then adb shell am stop-app "$APP_ID" >/dev/null 2>&1 || true; sleep 2; fi
PID_AFTER=$(app_pid)
if [ -z "$PID_AFTER" ]; then echo "process $PID_BEFORE was killed"; KILLED=1
elif [ "$PID_AFTER" != "$PID_BEFORE" ]; then echo "process $PID_BEFORE was killed (Android has already started a new one, $PID_AFTER)"; KILLED=1
else echo "the process could not be killed from here (still $PID_AFTER)"; KILLED=0; fi
sleep 130
instrument "RecoverySteps#verify" label kill || FAILED=1
[ "$KILLED" = "1" ] || note "kill-note" "Process kill" "info" "The app's process could not be killed from outside on this device, so the check above only shows that the reminder was delivered with the app in the background."

step "Heat protection: AI work that will not stop makes the app close itself (about half a minute)"
# The test starts work that ignores every request to stop and makes the phone report a temperature above
# the limit. The app must then end its own process, which the test runner reports as a crashed process.
HK=$(adb shell am instrument -w -r -e profile "$PROFILE" -e class "$APP_ID.RecoverySteps#heatStuck" "$RUNNER" 2>&1 || true)
echo "$HK" >> "$LOG"
adb shell dumpsys battery reset >/dev/null 2>&1 || true
HK_TOLD=$(adb shell dumpsys notification --noredact 2>/dev/null | grep -c "Deepranjan AI was closed" || true)
HK_TITLE="Heat protection, last resort: the app closes itself if AI work will not stop"
if echo "$HK" | grep -q "Process crashed"; then
    if [ "${HK_TOLD:-0}" != "0" ]; then echo "the app closed itself and left a notification saying why"
        note "heat-kill" "$HK_TITLE" "pass" "Work that ignored every request to stop was running when the reported temperature went over the limit. The app ended its own process and left a notification saying why."
    else echo "the app closed itself, but no notification was found"
        note "heat-kill" "$HK_TITLE" "fail" "The app ended its own process but no notification explaining it was found."; FAILED=1; fi
elif echo "$HK" | grep -q "^OK ("; then echo "skipped (the heat limit is off, or this device does not let a test change the reported temperature)"
    note "heat-kill" "$HK_TITLE" "info" "Skipped: the heat limit is switched off, or this device does not let a test change the battery temperature it reports."
else echo "FAILED: the app did not close itself"; echo "$HK" | grep -E "FAILURES|shortMsg|AssertionError" | head -3
    note "heat-kill" "$HK_TITLE" "fail" "Work that ignored every request to stop kept running on a phone reporting a temperature over the limit, and the app did not close itself."; FAILED=1; fi

if [ "$REBOOT" = "1" ]; then
    step "Recovery: restart of the phone (about 6 minutes)"
    arm_and_start 300
    adb reboot
    echo "Waiting for the phone to come back..."
    adb wait-for-device
    until [ "$(adb shell getprop sys.boot_completed 2>/dev/null | tr -d '\r')" = "1" ]; do sleep 3; done
    echo ">>> Unlock the phone now (enter your PIN or pattern). Do NOT open the app. <<<"
    sleep 300
    instrument "RecoverySteps#verify" label reboot || FAILED=1
fi
instrument "RecoverySteps#clean" >/dev/null || true

# ---------------------------------------------------------------------------- 9. crashes
step "Crash scan"
CRASHES=$(adb logcat -d 2>/dev/null | grep -E "FATAL EXCEPTION|ANR in $APP_ID|Fatal signal" -A3 | grep -E "$APP_ID|Fatal signal|FATAL EXCEPTION" | grep -v "$TEST_PKG" | head -5 || true)
ANRS=$(adb logcat -d 2>/dev/null | grep -c "ANR in $APP_ID" || true)
APPCRASH=$(adb logcat -d 2>/dev/null | grep -E "Process: $APP_ID(,|$)|Fatal signal.*deepranjan" | head -3 || true)
if [ -z "$APPCRASH" ] && [ "${ANRS:-0}" = "0" ]; then echo "none"; note "crashes" "Crashes and freezes during the run" "pass" "No crash and no not-responding report for the app."
else echo "$APPCRASH"; echo "$CRASHES" >> "$LOG"; note "crashes" "Crashes and freezes during the run" "fail" "Crash lines: $(echo "$APPCRASH" | tr '\n' ' ' | cut -c1-200); not-responding reports: ${ANRS:-0}. See run.log."; FAILED=1; fi

# ---------------------------------------------------------------------------- 10. report
step "Report"
instrument "RecoverySteps#render" >/dev/null || true
adb pull "$BASE/acceptance/." "$OUT/" >> "$LOG" 2>&1 || echo "Could not copy the report from the device."
restore_network; trap - EXIT
if [ -f "$OUT/report.md" ]; then
    echo; cat "$OUT/report.md"; echo
    echo "Saved: $OUT/report.md, report.json, screens/"
    if on_phone && [ -d "$HOME/storage/downloads" ]; then
        rm -rf "$HOME/storage/downloads/DeepranjanAI-report"; cp -r "$OUT" "$HOME/storage/downloads/DeepranjanAI-report" 2>/dev/null \
            && echo "Also in the phone's Downloads folder: DeepranjanAI-report"
    fi
    grep -q "| FAIL |" "$OUT/report.md" && FAILED=1
else
    echo "No report was produced; see $LOG"; FAILED=1
fi
exit $FAILED
