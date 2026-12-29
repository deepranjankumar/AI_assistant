#!/usr/bin/env bash
# Runs the production models through the phone's processor type without the phone: llama.cpp and
# whisper.cpp are compiled with the Android compiler for arm64, with the instruction-set features of
# the build variant an ARMv9 phone selects (NEON, dot product, int8 matrix multiply, half-float,
# SVE2), and executed under a user-mode ARM CPU emulator. Results are compared with this computer's.
#
# It verifies that the ARM code computes correctly. It cannot say anything about speed or memory.
# Linux only. Needs: qemu-aarch64 (package "qemu-user"), the Android NDK (scripts/setup-dev.sh),
# the desktop tools in build/host-tools (built here if missing), and the models laid out as for
# scripts/test-ai.sh.
#
# Usage: scripts/arm64-check.sh <models-dir>
source "$(dirname "$0")/common.sh"
find_sdk
MODELS="${1:-}"; [ -d "$MODELS" ] || die "Usage: scripts/arm64-check.sh <models-dir>"
QEMU="${QEMU_AARCH64:-$(command -v qemu-aarch64 || command -v qemu-aarch64-static || true)}"
[ -n "$QEMU" ] || die "qemu-aarch64 not found. Install the 'qemu-user' package, or set QEMU_AARCH64 to the binary."
command -v cmake >/dev/null 2>&1 || die "cmake not found."
NDK="$ANDROID_HOME/ndk/29.0.14206865"; [ -d "$NDK" ] || die "Android NDK r29 not found. Run scripts/setup-dev.sh."
GEN=(); command -v ninja >/dev/null 2>&1 && GEN=(-G Ninja)
JOBS="$(getconf _NPROCESSORS_ONLN 2>/dev/null || echo 4)"

ARM="$ROOT/build/arm64-check"
MARCH="armv8.6-a+dotprod+fp16+i8mm+sve2"      # what ggml's android_armv9.0_1 variant is compiled with
COMMON=("${GEN[@]}" -DCMAKE_TOOLCHAIN_FILE="$NDK/build/cmake/android.toolchain.cmake" -DANDROID_ABI=arm64-v8a -DANDROID_PLATFORM=android-31
        -DANDROID_STL=c++_static -DCMAKE_BUILD_TYPE=Release -DBUILD_SHARED_LIBS=OFF -DGGML_NATIVE=OFF -DGGML_OPENMP=OFF -DGGML_LLAMAFILE=OFF
        -DGGML_CPU_ARM_ARCH="$MARCH" -DCMAKE_EXE_LINKER_FLAGS=-static)
echo "Building arm64 test binaries ($MARCH)..."
cmake -S third_party/llama.cpp -B "$ARM/llama" "${COMMON[@]}" -DLLAMA_OPENSSL=OFF -DLLAMA_CURL=OFF -DLLAMA_BUILD_TESTS=OFF -DLLAMA_BUILD_SERVER=OFF -DLLAMA_BUILD_APP=OFF >/dev/null
cmake --build "$ARM/llama" -j "$JOBS" --target llama-completion llama-embedding >/dev/null
cmake -S third_party/whisper.cpp -B "$ARM/whisper" "${COMMON[@]}" -DWHISPER_BUILD_TESTS=OFF >/dev/null
cmake --build "$ARM/whisper" -j "$JOBS" --target whisper-cli >/dev/null

HOST="$ROOT/build/host-tools"
if [ ! -x "$HOST/bin/llama-completion" ]; then
    echo "Building desktop tools for comparison..."
    cmake -S third_party/llama.cpp -B "$HOST" "${GEN[@]}" -DCMAKE_BUILD_TYPE=Release -DLLAMA_CURL=OFF -DLLAMA_OPENSSL=OFF -DLLAMA_BUILD_TESTS=OFF -DBUILD_SHARED_LIBS=OFF >/dev/null
    cmake --build "$HOST" -j "$JOBS" --target llama-completion llama-embedding >/dev/null
fi
HOSTW="$ROOT/build/host-tools-whisper"
if [ ! -x "$HOSTW/bin/whisper-cli" ]; then
    cmake -S third_party/whisper.cpp -B "$HOSTW" "${GEN[@]}" -DCMAKE_BUILD_TYPE=Release -DBUILD_SHARED_LIBS=OFF -DWHISPER_BUILD_TESTS=OFF >/dev/null
    cmake --build "$HOSTW" -j "$JOBS" --target whisper-cli >/dev/null
fi
python3 tools/arm64-check/run_arm64_checks.py --qemu "$QEMU" --arm "$ARM" --host-llama "$HOST/bin" --host-whisper "$HOSTW/bin/whisper-cli" \
    --models "$(cd "$MODELS" && pwd)" --out tools/arm64-check/results --threads "$JOBS"
