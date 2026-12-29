#!/usr/bin/env bash
# Installs the app on the phone connected by USB (USB debugging must be on).
#   scripts/deploy-android.sh            install dist/DeepranjanAI-release.apk (builds it if missing)
#   scripts/deploy-android.sh debug      install the debug build
# Your data on the phone is kept when installing an update signed with the same key.
source "$(dirname "$0")/common.sh"
find_sdk; adb_one
VARIANT="${1:-release}"
APK="dist/DeepranjanAI-$VARIANT.apk"
[ -f "$APK" ] || "$ROOT/scripts/build-android.sh" "$VARIANT"
echo "Installing $APK ..."
adb install -r "$APK" || die "Installation failed. If it says the signatures do not match, the app on the phone was signed with a different key: back up from Settings > Backup, uninstall, then install again."
adb shell monkey -p "$APP_ID" -c android.intent.category.LAUNCHER 1 >/dev/null 2>&1 || true
echo "Installed and started. The app does not need this computer from here on."
