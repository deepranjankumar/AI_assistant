#!/usr/bin/env bash
# For the phone itself, in Termux. After "git clone" this installs the app and its AI models from
# the clone, and can then test everything on the phone and show a report. Nothing is built on the
# phone: the clone carries the finished, signed app (dist/DeepranjanAI-release.apk).
#
#   bash scripts/phone.sh              install or update the app, download and verify the models
#   bash scripts/phone.sh update       git pull, then install the new version of the app
#   bash scripts/phone.sh connect      let Termux control this phone (wireless debugging); needed for "test"
#   bash scripts/phone.sh test         check every feature on this phone and show the report
#   bash scripts/phone.sh status       what is installed and connected
#
# Options for the first form:  --app-only   do not touch the models
#                              --all-models download every model in the catalogue, not only the recommended set
# Options for "test":          --models     copy the models to the app again (after reinstalling the app)
#
# The models (about 3.7 GB) are downloaded once into the phone's Download/DeepranjanAI folder and
# verified against their published SHA-256. That is the only step that needs the internet.
source "$(dirname "$0")/common.sh"

[ -n "${TERMUX_VERSION:-}" ] || [ "${DEEPRANJAN_ON_PHONE:-}" = "1" ] || die "This script is for Termux on the phone. On a computer use scripts/deploy-android.sh and scripts/acceptance.sh."

APK="$ROOT/dist/DeepranjanAI-release.apk"
TESTS="$ROOT/dist/DeepranjanAI-acceptance-tests.apk"
DL="$HOME/storage/downloads"
MODELS="$DL/DeepranjanAI"

say() { echo; echo "== $*"; }

need_packages() {
    local missing=()
    command -v curl >/dev/null 2>&1 || missing+=(curl)
    command -v python3 >/dev/null 2>&1 || missing+=(python)
    command -v adb >/dev/null 2>&1 || missing+=(android-tools)
    command -v git >/dev/null 2>&1 || missing+=(git)
    if [ "${#missing[@]}" -gt 0 ]; then
        say "Installing Termux packages: ${missing[*]}"
        pkg install -y "${missing[@]}" || die "Could not install ${missing[*]}. Run 'pkg update' and try again."
    fi
}

need_storage() {
    [ -d "$DL" ] && return 0
    say "Termux needs access to the phone's storage (for the Download folder). Press Allow when asked."
    termux-setup-storage || true
    for _ in $(seq 1 60); do [ -d "$DL" ] && return 0; sleep 1; done
    die "Storage access was not granted. Run 'termux-setup-storage', press Allow, then run this again."
}

# The serial of this phone as Termux's adb sees it, or nothing when not connected.
connected() { { adb devices 2>/dev/null || true; } | awk 'NR>1 && $2=="device" && !seen {print $1; seen=1}'; }

check_phone() {
    local abi; abi=$(getprop ro.product.cpu.abi 2>/dev/null || uname -m)
    case "$abi" in arm64-v8a|aarch64) ;; *) die "This app is built for 64-bit ARM phones; this device reports '$abi'." ;; esac
    [ -f "$APK" ] || die "dist/DeepranjanAI-release.apk is not in this clone. On the development computer run scripts/build-android.sh, commit the two files in dist/, push, then 'git pull' here."
}

install_app() {
    check_phone
    say "App: $(( $(wc -c < "$APK") / 1000000 )) MB, SHA-256 $(sha256_of "$APK")"
    local dev; dev=$(connected)
    if [ -n "$dev" ]; then
        if adb -s "$dev" install -r "$APK"; then echo "Installed."; return 0; fi
        echo "Installing through the connection failed; falling back to the phone's own installer."
    fi
    need_storage
    mkdir -p "$MODELS"
    cp "$APK" "$MODELS/DeepranjanAI-release.apk"
    echo "The phone's installer opens now. Press Install (the first time Android asks you to allow Termux to install apps: allow it, then go back)."
    termux-open --content-type application/vnd.android.package-archive "$MODELS/DeepranjanAI-release.apk" 2>/dev/null \
        || termux-open "$MODELS/DeepranjanAI-release.apk" 2>/dev/null \
        || echo "The installer did not open by itself."
    echo "If nothing appeared: open the Files app > Downloads > DeepranjanAI and tap DeepranjanAI-release.apk."
    echo "If Android says the app conflicts with an installed one, the installed copy was signed with another key: back up in the app, uninstall it, install again."
}

install_models() {
    need_storage
    mkdir -p "$MODELS"
    local free; free=$(df -Pk "$DL" 2>/dev/null | awk 'NR==2{print int($4/1048576)}')
    [ -n "$free" ] && [ "$free" -lt 9 ] && echo "Note: only about $free GB free on the phone. The models need about 4 GB in Download and 4 GB inside the app."
    say "Models: download and verify (about 3.7 GB the first time; an interrupted download resumes)"
    command -v termux-wake-lock >/dev/null 2>&1 && termux-wake-lock || true
    local args=(); [ "${1:-}" = "all" ] && args+=(--all)
    local dev; dev=$(connected)
    if [ -n "$dev" ]; then
        ANDROID_SERIAL="$dev" MODELS_DIR="$MODELS" bash "$ROOT/scripts/install-models.sh" "${args[@]}" --push
    else
        MODELS_DIR="$MODELS" bash "$ROOT/scripts/install-models.sh" "${args[@]}" | grep -v "Run again with --push" || die "Model download failed. Run this again; it continues where it stopped."
        echo
        echo "The models are in the phone's Download/DeepranjanAI folder, verified."
        echo "In the app: Settings > AI models > Install from a folder, choose Download > DeepranjanAI, and press 'Use this folder'."
        echo "The app verifies every file again. Keep it open until it says installed (a few minutes)."
    fi
    command -v termux-wake-unlock >/dev/null 2>&1 && termux-wake-unlock || true
}

connect() {
    need_packages
    if [ -n "$(connected)" ]; then echo "Already connected: $(connected)"; return 0; fi
    local port="${1:-}"
    if [ -z "$port" ]; then
        cat <<'TXT'

Termux can control this phone through Android's wireless debugging. Wi-Fi must be connected
(any network; nothing is sent over it, the connection stays inside the phone).

One time only:
  1. Settings > About phone: tap "Build number" seven times to show Developer options.
  2. Settings > System > Developer options > Wireless debugging: switch it on.
  3. Put Settings and Termux on the screen together (split screen or pop-up view). This matters:
     the pairing code disappears as soon as Settings leaves the screen.
  4. In Wireless debugging tap "Pair device with pairing code". It shows a 6-digit code and
     an address like 192.168.1.7:37215. The number after the colon is the pairing port.

TXT
        local pp code
        read -r -p "Already paired on an earlier day? Press Enter to skip pairing, or type the pairing port: " pp
        if [ -n "$pp" ]; then
            read -r -p "The 6-digit pairing code: " code
            adb pair "127.0.0.1:$pp" "$code" || die "Pairing failed. Check the port and the code (both change every time the pairing window is opened) and try again."
        fi
        echo
        echo "Now look at the main Wireless debugging screen, under \"IP address & Port\"."
        read -r -p "The number after the colon there (the connection port): " port
    fi
    [ -n "$port" ] || die "No port given."
    adb connect "127.0.0.1:$port" >/dev/null 2>&1 || true
    sleep 1
    local dev; dev=$(connected)
    [ -n "$dev" ] || die "Could not connect on port $port. The connection port changes whenever wireless debugging or Wi-Fi is switched off and on; read it again. If the phone was never paired with Termux, pair first."
    echo "Connected to $(adb -s "$dev" shell getprop ro.product.model | tr -d '\r') as $dev."
    echo "Next: bash scripts/phone.sh test"
}

status() {
    echo "Clone:      $(git -C "$ROOT" log -1 --format='%h %s (%cd)' --date=short 2>/dev/null || echo unknown)"
    if [ -f "$APK" ]; then echo "App file:   dist/DeepranjanAI-release.apk, $(( $(wc -c < "$APK") / 1000000 )) MB"; else echo "App file:   missing from this clone"; fi
    if [ -f "$TESTS" ]; then echo "Tests file: dist/DeepranjanAI-acceptance-tests.apk"; else echo "Tests file: missing from this clone ('test' will not work)"; fi
    if [ -d "$MODELS" ]; then echo "Models:     Download/DeepranjanAI, $({ ls "$MODELS" 2>/dev/null || true; } | { grep -vc '\.apk$\|\.part$' || true; }) file(s), $(du -sh "$MODELS" 2>/dev/null | cut -f1)"; else echo "Models:     not downloaded yet"; fi
    local dev; dev=$(command -v adb >/dev/null 2>&1 && connected || true)
    if [ -n "$dev" ]; then
        echo "Connection: $dev"
        local ver; ver=$({ adb -s "$dev" shell dumpsys package "$APP_ID" 2>/dev/null || true; } | tr -d '\r' | awk -F= '/versionName/ && !seen {print $2; seen=1}')
        if [ -n "$ver" ]; then echo "Installed:  version $ver"; else echo "Installed:  app not installed"; fi
    else
        echo "Connection: none (only needed for 'test'; see 'bash scripts/phone.sh connect')"
    fi
}

CMD="${1:-install}"; [ $# -gt 0 ] && shift || true
case "$CMD" in
    install|--app-only|--all-models)
        MODE="recommended"; APP_ONLY=0
        for a in "$CMD" "$@"; do case "$a" in --app-only) APP_ONLY=1 ;; --all-models) MODE="all" ;; install) ;; *) die "Unknown option $a" ;; esac; done
        need_packages
        install_app
        [ "$APP_ONLY" = "1" ] || install_models "$MODE"
        echo
        echo "Done. Open Deepranjan AI. First time:"
        echo "  1. Finish the welcome screens and install the models as described above."
        echo "  2. Settings > AI > Tune for this phone."
        echo "  3. Settings > Phone actions: allow what you want (calls, messages), and press Choose to make it the"
        echo "     phone's assistant app. Then the assistant gesture (usually press and hold the power button) opens it listening."
        echo "To check everything automatically: bash scripts/phone.sh connect, then bash scripts/phone.sh test"
        echo "The full guide is docs/PHONE.md."
        ;;
    update)
        need_packages
        say "Getting the latest version"
        git -C "$ROOT" pull --ff-only || die "Could not update the clone. If you changed files here, run 'git status' to see them."
        # The script itself may have changed: run the new one.
        exec bash "$ROOT/scripts/phone.sh" --app-only
        ;;
    connect) connect "${1:-}" ;;
    status) status ;;
    test)
        need_packages; check_phone
        [ -f "$TESTS" ] || die "dist/DeepranjanAI-acceptance-tests.apk is not in this clone. Build and commit it on the development computer (scripts/build-android.sh), then 'git pull'."
        [ -n "$(connected)" ] || die "Termux is not connected to this phone yet. Run: bash scripts/phone.sh connect"
        need_storage
        ARGS=(--prebuilt)
        # The models are handed to the app once; later runs reuse them.
        if [ -f "$MODELS/.copied-to-app" ] && [ "${1:-}" != "--models" ]; then ARGS+=(--skip-models); fi
        cat <<'TXT'

The check takes 30 to 60 minutes (longer the first time, for the models). While it runs:
  - keep the phone plugged in, unlocked, and connected to Wi-Fi;
  - the app opens and closes by itself, speaks one Hindi sentence and records five seconds of sound;
  - do not use the phone; to watch progress, pull down the notifications and tap Termux.
TXT
        exec bash "$ROOT/scripts/acceptance.sh" "${ARGS[@]}"
        ;;
    *) die "Unknown command '$CMD'. Use: (nothing), update, connect, test, status." ;;
esac
