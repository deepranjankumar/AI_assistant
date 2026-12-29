#!/usr/bin/env bash
# Builds the native AI engine for THIS computer (not for Android), so the real models can be run
# through the same code in tests. Output: build/native-host/libdeepranjan_llm.* and libdeepranjan_stt.*
source "$(dirname "$0")/common.sh"
need_jdk
command -v cmake >/dev/null 2>&1 || die "cmake not found. Install CMake 3.22 or newer."
[ -f third_party/llama.cpp/CMakeLists.txt ] || die "Native sources are missing. Run scripts/setup-dev.sh first."
OUT="$ROOT/build/native-host"
GEN=(); command -v ninja >/dev/null 2>&1 && GEN=(-G Ninja)
cmake -S engine/src/main/cpp -B "$OUT" "${GEN[@]}" -DCMAKE_BUILD_TYPE=Release
cmake --build "$OUT" --target deepranjan_llm deepranjan_stt -j "$(getconf _NPROCESSORS_ONLN 2>/dev/null || echo 4)"
echo "Built native libraries in $OUT"
