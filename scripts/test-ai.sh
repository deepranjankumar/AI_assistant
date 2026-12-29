#!/usr/bin/env bash
# Runs the REAL models on this computer through the app's own native bridge: command understanding
# in Hindi/English/Hinglish, grounded answers, meeting reports, evening review, decision support,
# embeddings and speech recognition. Slow (several minutes) and needs about 6 GB of RAM.
#
# Needs: scripts/build-native-host.sh, and model files laid out as
#   <models>/llm/gemma-4-E2B-it-Q4_K_M.gguf   <models>/embed/embeddinggemma-2-Q8_0.gguf
#   <models>/stt/ggml-hindi-small-q5_1.bin    <models>/stt/ggml-large-v3-turbo-q5_0.bin   <models>/vad/ggml-silero-v6.2.0.bin
#   <models>/audio/...                        (speech fixtures from tools/speech-eval/make_test_audio.py)
# Usage: scripts/test-ai.sh <models-dir>
source "$(dirname "$0")/common.sh"
need_jdk
MODELS="${1:-}"; [ -d "$MODELS" ] || die "Usage: scripts/test-ai.sh <models-dir>"
NATIVE="$ROOT/build/native-host"
[ -e "$NATIVE/libdeepranjan_llm.so" ] || [ -e "$NATIVE/libdeepranjan_llm.dylib" ] || die "Native libraries not built. Run scripts/build-native-host.sh first."
./gradlew :engine:test -PnativeDir="$NATIVE" -PmodelsDir="$(cd "$MODELS" && pwd)" --rerun-tasks
