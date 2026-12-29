// JNI bridge between com.deepranjan.ai.engine.WhisperNative and whisper.cpp (offline speech-to-text).

#include "jni_util.h"

#include "whisper.h"

#include <algorithm>
#include <atomic>
#include <cmath>
#include <mutex>
#include <string>
#include <vector>

namespace {

struct SttHandle {
    whisper_context * ctx = nullptr;
    std::atomic<bool> abort{false};
    std::mutex        mutex;
};

struct ProgressBridge {
    JNIEnv *  env;
    jobject   callback;
    jmethodID method;
};

std::once_flag g_log_once;

void log_callback(enum ggml_log_level level, const char * text, void *) {
    if (level == GGML_LOG_LEVEL_ERROR) {
        DR_LOGE("%s", text);
    } else if (level == GGML_LOG_LEVEL_WARN) {
        DR_LOGW("%s", text);
    }
}

void progress_cb(whisper_context *, whisper_state *, int progress, void * user_data) {
    auto * b = static_cast<ProgressBridge *>(user_data);
    if (b == nullptr || b->callback == nullptr) return;
    b->env->CallVoidMethod(b->callback, b->method, (jint) progress);
    if (b->env->ExceptionCheck()) b->env->ExceptionClear();
}

bool abort_cb(void * data) {
    return static_cast<SttHandle *>(data)->abort.load(std::memory_order_relaxed);
}

std::string one_line(const char * text) {
    std::string s = text != nullptr ? text : "";
    for (char & c : s) if (c == '\n' || c == '\r' || c == '\t') c = ' ';
    return s;
}

// Hindi speech is often mis-detected as Urdu (same spoken language, different script). The user
// speaks Hindi and English, so automatic detection only chooses between those two.
const char * detect_hi_or_en(SttHandle * h, const float * pcm, int n_samples, int n_threads) {
    if (!whisper_is_multilingual(h->ctx)) return "en";
    const int n = std::min(n_samples, WHISPER_SAMPLE_RATE * 30);
    if (whisper_pcm_to_mel(h->ctx, pcm, n, n_threads) != 0) return "hi";
    if (whisper_encode(h->ctx, 0, n_threads) != 0) return "hi";
    std::vector<float> probs((size_t) whisper_lang_max_id() + 1, 0.0f);
    if (whisper_lang_auto_detect(h->ctx, 0, n_threads, probs.data()) < 0) return "hi";
    const int hi = whisper_lang_id("hi");
    const int en = whisper_lang_id("en");
    const int ur = whisper_lang_id("ur");
    const float p_hi = probs[(size_t) hi] + (ur >= 0 ? probs[(size_t) ur] : 0.0f);
    return probs[(size_t) en] > p_hi ? "en" : "hi";
}

} // namespace

extern "C" {

JNIEXPORT jlong JNICALL
Java_com_deepranjan_ai_engine_WhisperNative_nativeLoad(JNIEnv * env, jclass, jbyteArray jpath) {
    std::call_once(g_log_once, []() { whisper_log_set(log_callback, nullptr); });
    const std::string path = bytes_to_string(env, jpath);
    whisper_context_params cparams = whisper_context_default_params();
    cparams.use_gpu = false;
    whisper_context * ctx = whisper_init_from_file_with_params(path.c_str(), cparams);
    if (ctx == nullptr) {
        throw_java(env, "java/io/IOException", "Could not load speech model (unsupported or damaged): " + path);
        return 0;
    }
    auto * h = new SttHandle();
    h->ctx = ctx;
    return reinterpret_cast<jlong>(h);
}

JNIEXPORT void JNICALL
Java_com_deepranjan_ai_engine_WhisperNative_nativeFree(JNIEnv *, jclass, jlong handle) {
    auto * h = reinterpret_cast<SttHandle *>(handle);
    if (h == nullptr) return;
    h->abort.store(true);
    { std::lock_guard<std::mutex> lock(h->mutex); }
    whisper_free(h->ctx);
    delete h;
}

JNIEXPORT void JNICALL
Java_com_deepranjan_ai_engine_WhisperNative_nativeAbort(JNIEnv *, jclass, jlong handle) {
    auto * h = reinterpret_cast<SttHandle *>(handle);
    if (h != nullptr) h->abort.store(true);
}

JNIEXPORT jboolean JNICALL
Java_com_deepranjan_ai_engine_WhisperNative_nativeIsMultilingual(JNIEnv *, jclass, jlong handle) {
    auto * h = reinterpret_cast<SttHandle *>(handle);
    return h != nullptr && whisper_is_multilingual(h->ctx) ? JNI_TRUE : JNI_FALSE;
}

// Returns UTF-8 text: first line "lang=<code>", then one line per segment "<start ms>\t<end ms>\t<text>".
JNIEXPORT jbyteArray JNICALL
Java_com_deepranjan_ai_engine_WhisperNative_nativeTranscribe(
        JNIEnv * env, jclass, jlong handle, jfloatArray jpcm, jbyteArray jlanguage, jint n_threads,
        jbyteArray jprompt, jbyteArray jvad_model, jboolean short_audio, jint beam_size, jint max_tokens, jobject progress) {
    auto * h = reinterpret_cast<SttHandle *>(handle);
    if (h == nullptr) {
        throw_java(env, "java/lang/IllegalStateException", "Speech model is not loaded");
        return nullptr;
    }
    std::lock_guard<std::mutex> lock(h->mutex);
    h->abort.store(false);

    const jsize n_samples = env->GetArrayLength(jpcm);
    if (n_samples <= 0) return string_to_bytes(env, "lang=\n");
    std::vector<float> pcm((size_t) n_samples);
    env->GetFloatArrayRegion(jpcm, 0, n_samples, pcm.data());

    std::string language  = bytes_to_string(env, jlanguage);
    const std::string prompt    = bytes_to_string(env, jprompt);
    const std::string vad_model = bytes_to_string(env, jvad_model);

    if (language.empty() || language == "auto") {
        language = detect_hi_or_en(h, pcm.data(), (int) n_samples, n_threads);
        if (h->abort.load()) return string_to_bytes(env, "lang=\n");
    }

    whisper_full_params params = whisper_full_default_params(beam_size > 1 ? WHISPER_SAMPLING_BEAM_SEARCH : WHISPER_SAMPLING_GREEDY);
    if (beam_size > 1) {
        params.beam_search.beam_size = beam_size;
    } else {
        params.greedy.best_of = 1;
    }
    // No temperature fallback: when a window scores poorly, re-decoding it with random sampling
    // produces fluent nonsense in Hindi. A plain best-effort transcript is safer than an invented one.
    params.temperature_inc = 0.0f;
    params.n_threads        = n_threads;
    params.language         = language.c_str();
    params.detect_language  = false;
    params.translate        = false;
    params.print_progress   = false;
    params.print_realtime   = false;
    params.print_special    = false;
    params.print_timestamps = false;
    params.no_context       = true;     // do not let one window's mistakes condition the next
    params.suppress_blank   = true;
    params.suppress_nst     = false;
    params.initial_prompt   = prompt.empty() ? nullptr : prompt.c_str();
    // A cap for the wake-word check: a tiny model can repeat a short phrase until the window is full.
    if (max_tokens > 0) params.max_tokens = max_tokens;
    params.abort_callback           = abort_cb;
    params.abort_callback_user_data = h;

    if (short_audio == JNI_TRUE) {
        // A spoken command is a few seconds long: shrink the encoder window to the audio that exists
        // instead of always processing 30 seconds. 1500 frames = 30 s.
        const double seconds = (double) n_samples / WHISPER_SAMPLE_RATE;
        params.audio_ctx      = std::min(1500, std::max(max_tokens > 0 ? 256 : 384, (int) std::ceil(seconds * 50.0) + 128));
        params.single_segment = true;
        params.no_timestamps  = true;
    } else if (!vad_model.empty()) {
        // Long recordings: skip silence so it is not transcribed as invented text.
        params.vad            = true;
        params.vad_model_path = vad_model.c_str();
    }

    ProgressBridge bridge{env, progress, nullptr};
    if (progress != nullptr) {
        bridge.method = env->GetMethodID(env->GetObjectClass(progress), "onProgress", "(I)V");
        if (bridge.method == nullptr) return nullptr;
        params.progress_callback           = progress_cb;
        params.progress_callback_user_data = &bridge;
    }

    const int rc = whisper_full(h->ctx, params, pcm.data(), (int) n_samples);
    if (h->abort.load()) return string_to_bytes(env, "lang=\n");
    if (rc != 0) {
        throw_java(env, "java/lang/IllegalStateException", "Speech recognition failed with code " + std::to_string(rc));
        return nullptr;
    }

    std::string out = "lang=" + language + "\n";
    const int n = whisper_full_n_segments(h->ctx);
    for (int i = 0; i < n; i++) {
        const std::string text = one_line(whisper_full_get_segment_text(h->ctx, i));
        // whisper timestamps are in units of 10 ms
        out += std::to_string(whisper_full_get_segment_t0(h->ctx, i) * 10) + "\t" +
               std::to_string(whisper_full_get_segment_t1(h->ctx, i) * 10) + "\t" + text + "\n";
    }
    return string_to_bytes(env, out);
}

// Speech regions of a recording, as {start seconds, end seconds, ...}, from the Silero voice-activity
// model. Long recordings are cut along these regions so that silence and noise are never handed to
// the recogniser (which would otherwise "transcribe" them into invented text).
JNIEXPORT jfloatArray JNICALL
Java_com_deepranjan_ai_engine_WhisperNative_nativeVadSegments(JNIEnv * env, jclass, jbyteArray jvad_model, jfloatArray jpcm, jint n_threads) {
    std::call_once(g_log_once, []() { whisper_log_set(log_callback, nullptr); });
    const std::string path = bytes_to_string(env, jvad_model);
    const jsize n_samples = env->GetArrayLength(jpcm);
    if (n_samples <= 0) return env->NewFloatArray(0);

    whisper_vad_context_params cparams = whisper_vad_default_context_params();
    cparams.n_threads = n_threads;
    cparams.use_gpu   = false;
    whisper_vad_context * vctx = whisper_vad_init_from_file_with_params(path.c_str(), cparams);
    if (vctx == nullptr) {
        throw_java(env, "java/io/IOException", "Could not load the voice-activity model: " + path);
        return nullptr;
    }
    std::vector<float> pcm((size_t) n_samples);
    env->GetFloatArrayRegion(jpcm, 0, n_samples, pcm.data());

    whisper_vad_params vparams = whisper_vad_default_params();
    vparams.min_silence_duration_ms = 300;
    vparams.speech_pad_ms           = 120;
    whisper_vad_segments * segs = whisper_vad_segments_from_samples(vctx, vparams, pcm.data(), (int) n_samples);
    std::vector<float> out;
    if (segs != nullptr) {
        const int n = whisper_vad_segments_n_segments(segs);
        out.reserve((size_t) n * 2);
        for (int i = 0; i < n; i++) {
            // whisper.cpp reports these in hundredths of a second
            out.push_back(whisper_vad_segments_get_segment_t0(segs, i) / 100.0f);
            out.push_back(whisper_vad_segments_get_segment_t1(segs, i) / 100.0f);
        }
        whisper_vad_free_segments(segs);
    }
    whisper_vad_free(vctx);
    jfloatArray arr = env->NewFloatArray((jsize) out.size());
    if (arr != nullptr && !out.empty()) env->SetFloatArrayRegion(arr, 0, (jsize) out.size(), out.data());
    return arr;
}

} // extern "C"
