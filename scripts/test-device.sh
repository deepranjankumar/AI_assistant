#!/usr/bin/env bash
# Runs the on-device tests on the connected phone or a running emulator: hardware-backed
# encryption, the encrypted database file, native AI libraries loading under Android, system
# alarms, the network isolation self-test and the app starting.
#
# Optional: to also run a real model on the device, first push small test files:
#   adb push <small>.gguf   /sdcard/Android/data/com.deepranjan.ai/files/import/test-llm.gguf
#   adb push <whisper>.bin  /sdcard/Android/data/com.deepranjan.ai/files/import/test-stt.bin
#   adb push <16k-mono>.wav /sdcard/Android/data/com.deepranjan.ai/files/import/test-audio.wav
source "$(dirname "$0")/common.sh"
need_jdk; find_sdk; adb_one
./gradlew :app:connectedDebugAndroidTest "$@"
echo "Device tests passed. Report: app/build/reports/androidTests/connected"
