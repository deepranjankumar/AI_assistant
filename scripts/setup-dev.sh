#!/usr/bin/env bash
# One-time setup of a development machine (Linux or macOS): checks the JDK, installs the Android
# SDK packages this project builds with, and fetches the llama.cpp and whisper.cpp sources.
source "$(dirname "$0")/common.sh"
need_jdk
find_sdk

SDKMANAGER="$ANDROID_HOME/cmdline-tools/latest/bin/sdkmanager"
[ -x "$SDKMANAGER" ] || die "sdkmanager not found at $SDKMANAGER. In Android Studio: SDK Manager > SDK Tools > 'Android SDK Command-line Tools (latest)'."
echo "Installing Android SDK packages (platform 37.2, build tools, NDK r29, CMake)..."
yes | "$SDKMANAGER" --licenses >/dev/null || true
"$SDKMANAGER" "platform-tools" "platforms;android-37.2" "build-tools;37.0.0" "ndk;29.0.14206865" "cmake;3.31.6"

echo "Fetching native sources (llama.cpp, whisper.cpp)..."
git submodule update --init --depth 1

echo "sdk.dir=$ANDROID_HOME" > local.properties
echo
echo "Ready. Next:"
echo "  scripts/test.sh            run the unit tests"
echo "  scripts/build-android.sh   build the APK"
