# Third-party software and models

## Libraries

| Component | Version | Licence | Used for | How it is included |
|---|---|---|---|---|
| llama.cpp (with ggml) | tag `b13792` | MIT | Language model and embedding inference | Git submodule, compiled from source |
| whisper.cpp | `v1.9.6` | MIT | Speech recognition, voice activity detection | Git submodule, compiled from source (shares llama.cpp's ggml) |
| sherpa-onnx | 1.13.8 | Apache-2.0 | Built-in Hindi voice (Piper), speaker separation | Prebuilt AAR downloaded at build time, SHA-256 checked |
| Streaming Hindi speech model (Henil1/indic-lekhan) | 320 ms, int8 | CC BY 4.0 | Writes spoken requests | Downloaded by the user, SHA-256 checked. Trained on AI4Bharat IndicVoices, Kathbath and Shrutilipi (CC BY 4.0) |
| ONNX Runtime | bundled in sherpa-onnx | MIT | Runs the voice and speaker models | Inside the AAR |
| **espeak-ng** | bundled in sherpa-onnx 1.13.8 | **GPL-3.0-or-later** | Turns Hindi text into phonemes for the Piper voice | Inside the AAR |
| LiteRT-LM (`com.google.ai.edge.litertlm:litertlm-android`) | 0.21.0 | Apache-2.0 | Runs the language model on the phone's graphics chip (OpenCL), about twice as fast as on its processor | Maven dependency |
| CMU Pronouncing Dictionary | `cmusphinx/cmudict`, as of December 2026 | BSD 2-Clause (Carnegie Mellon University) | The sounds of 30,000 common English words, from which `core/src/main/resources/english-in-hindi.tsv` is generated so that the built-in Hindi voice says English words properly | The generated table is in the repository; the dictionary itself is not shipped. Built by `tools/speech-eval/english_in_hindi.py` |
| SQLCipher for Android | 4.22.0 | BSD-style (Zetetic) | Database encryption | Maven dependency |
| AndroidX (Compose, Room, WorkManager, DataStore, Navigation, Lifecycle) | see `gradle/libs.versions.toml` | Apache-2.0 | App framework | Maven |
| Kotlin, kotlinx.coroutines, kotlinx.serialization | 2.4.21 / 1.11.0 / 1.13.0 | Apache-2.0 | Language and libraries | Maven |
| Apache Commons Compress | 1.28.0 | Apache-2.0 | Unpacking voice and speaker model archives | Maven |
| Test only: JUnit 4, Robolectric, AndroidX Test | | EPL-1.0, MIT, Apache-2.0 | Tests | Maven |

### The espeak-ng point

The built-in Hindi voice needs espeak-ng, which is under the GPL version 3. sherpa-onnx removed it
from its 2.x releases for that reason; this project pins 1.13.8, the last release that contains it,
because no other offline Hindi phonemiser was available for the Piper voices.

- For **personal use** on your own phone this has no practical consequence.
- If you **distribute the APK** to other people, the GPL's conditions apply to the combined work:
  in practice you must make the corresponding source available under GPL-compatible terms.
- To avoid it, build without the bundled voice (remove the sherpa-onnx dependency and
  `HindiSpeaker`'s bundled route) and rely on the phone's own Hindi voice; speaker separation would
  then need another implementation.

## Models

| Model | Source | Licence | Notes |
|---|---|---|---|
| Gemma 4 E2B (GGUF Q4_K_M) | `unsloth/gemma-4-E2B-it-GGUF` (Google) | Apache-2.0 | |
| Gemma 4 E2B for LiteRT-LM (`gemma-4-E2B-it.litertlm`, 2.5 GB) | `litert-community/gemma-4-E2B-it-litert-lm` (Google) | Apache-2.0 | The same model in Google's own phone format, with weights of 2, 4 and 8 bits. Faster on the graphics chip; a little less exact on facts than the GGUF file (see MODEL_SELECTION.md) |
| Qwen 3.5 2B (GGUF Q4_K_M) | `unsloth/Qwen3.5-2B-GGUF` (Alibaba) | Apache-2.0 | |
| EmbeddingGemma 2 (GGUF Q8) | `ggml-org/embeddinggemma-2-GGUF` (Google) | Apache-2.0 | |
| Whisper small, Hindi fine-tune | `vasista22/whisper-hindi-small` (IIT Madras Speech Lab), converted to ggml Q5_1 | Apache-2.0 | Downloaded from a public copy whose SHA-256 equals this project's own conversion |
| Whisper large-v3-turbo (ggml Q5) | `ggerganov/whisper.cpp` (OpenAI) | MIT | |
| Whisper tiny (ggml Q8) | `ggerganov/whisper.cpp` (OpenAI) | MIT | Wake-word check only |
| Silero VAD v6.2.0 (ggml) | `ggml-org/whisper-vad` | MIT | Shipped inside the APK (0.9 MB) |
| Piper Hindi voices Pratham, Priyamvada | sherpa-onnx `tts-models` release | Voice training data **CC BY-NC-SA 4.0** | Non-commercial use |
| pyannote segmentation 3.0 (ONNX) | sherpa-onnx release | MIT | Optional |
| 3D-Speaker CAM++ speaker embedding (ONNX) | sherpa-onnx release | Apache-2.0 | Optional |

Model files are not part of this repository or the APK (except the voice-activity model). They are
downloaded by you from their publishers and checked against the SHA-256 values in
`tools/models.json`.

## Evaluation data (not shipped)

| Data | Licence | Used for |
|---|---|---|
| FLEURS Hindi (`google/fleurs`, hi_in, dev split) | CC BY 4.0 | Measuring speech recognition accuracy |
| `jfk.wav` from whisper.cpp samples | Public domain | English speech smoke test |
