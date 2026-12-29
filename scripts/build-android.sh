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
    # The release build also produces its on-device tests, signed with the same key, so that the
    # phone can check itself from a clone (scripts/phone.sh test) without building anything.
    release) ./gradlew :app:assembleRelease :app:assembleReleaseAndroidTest -PtestBuildType=release
             APK="app/build/outputs/apk/release/app-release.apk"
             TESTS="app/build/outputs/apk/androidTest/release/app-release-androidTest.apk" ;;
    debug)   ./gradlew :app:assembleDebug;   APK="app/build/outputs/apk/debug/app-debug.apk" ;;
    *) die "Unknown variant '$VARIANT'. Use 'release' or 'debug'." ;;
esac
[ -f "$APK" ] || die "Build finished but $APK was not produced."
mkdir -p dist
cp "$APK" "dist/DeepranjanAI-$VARIANT.apk"
if [ -n "${TESTS:-}" ] && [ -f "$TESTS" ]; then cp "$TESTS" dist/DeepranjanAI-acceptance-tests.apk; echo "Tests: dist/DeepranjanAI-acceptance-tests.apk"; fi
echo
echo "APK: dist/DeepranjanAI-$VARIANT.apk ($(du -h "dist/DeepranjanAI-$VARIANT.apk" | cut -f1))"
echo "SHA-256: $(sha256_of "dist/DeepranjanAI-$VARIANT.apk")"
[ "$VARIANT" = "release" ] && echo "For the phone: commit dist/DeepranjanAI-release.apk and dist/DeepranjanAI-acceptance-tests.apk, push, then on the phone: bash scripts/phone.sh update"
[ -f keystore.properties ] || echo "Note: signed with the debug key (no keystore.properties). See scripts/create-keystore.sh."
