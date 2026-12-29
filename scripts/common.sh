# Shared by the other scripts. Source it; do not run it.
set -euo pipefail
ROOT="$(cd "$(dirname "${BASH_SOURCE[0]}")/.." && pwd)"
cd "$ROOT"

die() { echo "ERROR: $*" >&2; exit 1; }

# A JDK 17 or newer is needed (the JRE alone has no compiler).
need_jdk() {
    command -v javac >/dev/null 2>&1 || die "No JDK found. Install JDK 17 or newer and make sure 'javac' is on PATH (or set JAVA_HOME)."
    # Only the line that starts with "javac": the JVM may print other notices first.
    local v; v=$(javac -version 2>&1 | grep -E '^javac ' | head -1 | sed -E 's/^javac ([0-9]+).*/\1/')
    [ -n "$v" ] && [ "$v" -ge 17 ] 2>/dev/null || die "JDK '${v:-unknown}' found, JDK 17 or newer is required."
}

# Android SDK location: ANDROID_HOME, else the usual per-OS default.
find_sdk() {
    if [ -z "${ANDROID_HOME:-}" ]; then
        for d in "$HOME/Android/Sdk" "$HOME/Library/Android/sdk"; do [ -d "$d" ] && export ANDROID_HOME="$d" && break; done
    fi
    [ -n "${ANDROID_HOME:-}" ] && [ -d "$ANDROID_HOME" ] || die "Android SDK not found. Install Android Studio (or the command-line tools) and set ANDROID_HOME."
    export ANDROID_SDK_ROOT="$ANDROID_HOME"
    export PATH="$ANDROID_HOME/platform-tools:$PATH"
}

# True when the scripts run on the phone itself, in Termux (see scripts/phone.sh).
on_phone() { [ -n "${TERMUX_VERSION:-}" ] || [ "${DEEPRANJAN_ON_PHONE:-}" = "1" ]; }

# adb: from PATH if it is there (Termux's android-tools, or a computer with only platform-tools), else from the Android SDK.
need_adb() { command -v adb >/dev/null 2>&1 || find_sdk; }

sha256_of() { if command -v sha256sum >/dev/null 2>&1; then sha256sum "$1" | cut -d' ' -f1; else shasum -a 256 "$1" | cut -d' ' -f1; fi; }

APP_ID="com.deepranjan.ai"
# One device only: set ANDROID_SERIAL when more than one is connected.
adb_one() {
    command -v adb >/dev/null 2>&1 || die "adb not found. It is in the Android SDK's platform-tools folder."
    if [ -z "${ANDROID_SERIAL:-}" ] && on_phone; then
        # Termux talking to its own phone: the same phone can be listed twice (by address and by name). Take the first.
        local first; first=$(adb devices | awk 'NR>1 && $2=="device" && !seen {print $1; seen=1}')
        [ -n "$first" ] || die "Termux is not connected to this phone. Run: bash scripts/phone.sh connect"
        export ANDROID_SERIAL="$first"
    fi
    if [ -z "${ANDROID_SERIAL:-}" ]; then
        local n; n=$(adb devices | awk 'NR>1 && $2=="device"' | wc -l | tr -d ' ')
        [ "$n" = "1" ] || die "$n devices are connected and ready. Connect exactly one phone with USB debugging on, or set ANDROID_SERIAL to its serial (see 'adb devices')."
    fi
}
