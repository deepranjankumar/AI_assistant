#!/usr/bin/env bash
# Builds the Android app.
#   scripts/build-android.sh            release APK for the phone (arm64)
#   scripts/build-android.sh debug      debug APK (arm64 + x86_64, for phone and emulator)
#
# The release APK is signed with the key described in keystore.properties. If that file does not
# exist it is signed with the debug key so that it still installs; run scripts/create-keystore.sh
# once to get a permanent key of your own (needed to install updates over an existing install).
source "$(dirname "$0")/common.sh"
need_jdk
find_sdk
[ -f third_party/llama.cpp/CMakeLists.txt ] || die "Native sources are missing. Run scripts/setup-dev.sh first."

VARIANT="${1:-release}"
case "$VARIANT" in
    release) ./gradlew :app:assembleRelease; APK="app/build/outputs/apk/release/app-release.apk" ;;
    debug)   ./gradlew :app:assembleDebug;   APK="app/build/outputs/apk/debug/app-debug.apk" ;;
    *) die "Unknown variant '$VARIANT'. Use 'release' or 'debug'." ;;
esac
[ -f "$APK" ] || die "Build finished but $APK was not produced."
mkdir -p dist
cp "$APK" "dist/DeepranjanAI-$VARIANT.apk"
echo
echo "APK: dist/DeepranjanAI-$VARIANT.apk ($(du -h "dist/DeepranjanAI-$VARIANT.apk" | cut -f1))"
echo "SHA-256: $(sha256_of "dist/DeepranjanAI-$VARIANT.apk")"
[ -f keystore.properties ] || echo "Note: signed with the debug key (no keystore.properties). See scripts/create-keystore.sh."
