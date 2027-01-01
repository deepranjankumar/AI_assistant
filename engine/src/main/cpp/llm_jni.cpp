// JNI bridge between com.deepranjan.ai.engine.LlamaNative and llama.cpp.
//
// One handle = one loaded model with one context. A handle is either a chat model (text generation,
// optional JSON-schema constrained output) or an embedding model. The same source builds for Android
// (arm64-v8a, x86_64) and for the desktop JVM, so the exact inference path is testable on a laptop.

#include "jni_util.h"

#include "chat.h"
#include "common.h"
#include "json-schema-to-grammar.h"
#include "json.h"
#include "llama.h"
#include "sampling.h"

#include <algorithm>
#include <atomic>
#include <chrono>
#include <mutex>
#if defined(__linux__)
#include <sched.h>
#endif
#include <string>
#include <vector>

namespace {

struct LlmHandle {
    llama_model *             model = nullptr;
    llama_context *           ctx   = nullptr;
    common_chat_templates_ptr templates;
    int                       n_ctx     = 0;
    int                       n_batch   = 512;
    bool                      embedding = false;
    std::atomic<bool>         abort{false};
    std::atomic<uint64_t>     cpu_mask{0};        // the processor cores inference is kept on (bit n = core n); 0 = wherever the system puts it
    std::mutex                mutex;              // one inference at a time per handle
    std::vector<llama_token>  cached;             // tokens currently in the KV cache (prefix reuse between calls)

    // statistics of the last generate() call
    int    last_prompt_tokens = 0;
    int    last_reused_tokens = 0;
    int    last_gen_tokens    = 0;
    double last_prompt_ms     = 0;
    double last_gen_ms        = 0;
    bool   last_truncated     = false;
};

std::once_flag g_backend_once;

void log_callback(enum ggml_log_level level, const char * text, void *) {
    if (level == GGML_LOG_LEVEL_ERROR) {
        DR_LOGE("%s", text);
    } else if (level == GGML_LOG_LEVEL_WARN) {
        DR_LOGW("%s", text);
    }
}

double now_ms() {
    using namespace std::chrono;
    return duration<double, std::milli>(steady_clock::now().time_since_epoch()).count();
}

// Keeps the calling thread, and the worker threads ggml starts for one computation (they inherit it), on the
// given cores for as long as it lives. A phone has a few fast cores and several slow ones; work that is spread
// over both waits for the slow ones: on a Dimensity 7350 the model wrote 2.6 tokens a second on four threads
// and 4.5 on its two fast cores alone.
struct CoreScope {
#if defined(__linux__)
    cpu_set_t before;
    bool      changed = false;
    explicit CoreScope(uint64_t mask) {
        if (mask == 0 || sched_getaffinity(0, sizeof(before), &before) != 0) return;
        cpu_set_t want;
        CPU_ZERO(&want);
        for (int i = 0; i < 64; i++) if (mask & (1ULL << i)) CPU_SET(i, &want);
        // Refused when the system does not allow this app those cores (an app in the background): then nothing changes.
        changed = sched_setaffinity(0, sizeof(want), &want) == 0;
    }
    ~CoreScope() { if (changed) sched_setaffinity(0, sizeof(before), &before); }
#else
    explicit CoreScope(uint64_t) {}
#endif
};

bool abort_cb(void * data) {
    return static_cast<LlmHandle *>(data)->abort.load(std::memory_order_relaxed);
}

void free_handle(LlmHandle * h) {
    if (h == nullptr) return;
    h->templates.reset();
    if (h->ctx != nullptr) llama_free(h->ctx);
    if (h->model != nullptr) llama_model_free(h->model);
    delete h;
}

// Decodes `tokens[from..]` into the context at positions from.., in batches. Requests logits for the last one.
// `done` is the number of tokens that are completely in the context, also when it returns false.
bool decode_tokens(LlmHandle * h, const std::vector<llama_token> & tokens, size_t from, size_t & done) {
    done = from;
    common_batch batch(h->ctx);
    // Read in small pieces: a request that is given up loses only the piece in hand, and what was read before it is kept.
    const size_t piece = std::min((size_t) h->n_batch, (size_t) 48);
    for (size_t i = from; i < tokens.size(); i += piece) {
        if (h->abort.load()) return false;
        const size_t n = std::min(piece, tokens.size() - i);
        batch.clear();
        for (size_t j = 0; j < n; j++) {
            const size_t pos = i + j;
            batch.add(tokens[pos], (llama_pos) pos, 0, pos == tokens.size() - 1);
        }
        if (llama_process(h->ctx, LLAMA_PROCESS_TYPE_DECODE, batch.get()) != 0) return false;
        done = i + n;
    }
    return true;
}

} // namespace

extern "C" {

JNIEXPORT void JNICALL
Java_com_deepranjan_ai_engine_LlamaNative_nativeInit(JNIEnv * env, jclass, jbyteArray jbackend_dir) {
    const std::string dir = bytes_to_string(env, jbackend_dir);
    std::call_once(g_backend_once, [&dir]() {
        llama_log_set(log_callback, nullptr);
        // On Android the CPU backend is shipped as several libraries (one per instruction-set level);
        // the best one the phone supports is picked at run time.
        if (!dir.empty()) ggml_backend_load_all_from_path(dir.c_str());
        llama_backend_init();
    });
}

JNIEXPORT jbyteArray JNICALL
Java_com_deepranjan_ai_engine_LlamaNative_nativeSystemInfo(JNIEnv * env, jclass) {
    return string_to_bytes(env, llama_print_system_info());
}

JNIEXPORT jlong JNICALL
Java_com_deepranjan_ai_engine_LlamaNative_nativeLoad(JNIEnv * env, jclass, jbyteArray jpath, jint n_ctx, jint n_threads, jboolean embedding, jboolean memory_saver) {
    const std::string path = bytes_to_string(env, jpath);

    llama_model_params mparams = llama_model_default_params();
    mparams.n_gpu_layers = 0;   // CPU only: predictable memory use and no vendor GPU driver dependency
    mparams.load_mode    = LLAMA_LOAD_MODE_MMAP;   // map the file; never lock it in RAM on a phone
    // By default the CPU backend re-packs quantized weights into a layout that is faster for its
    // matrix kernels, which copies them into private memory. In memory-saver mode the weights stay
    // memory-mapped from the file instead, so the system can drop and re-read them under pressure.
    if (memory_saver == JNI_TRUE) mparams.use_extra_bufts = false;
    llama_model * model = llama_model_load_from_file(path.c_str(), mparams);
    if (model == nullptr) {
        throw_java(env, "java/io/IOException", "Could not load model file (unsupported or damaged): " + path);
        return 0;
    }

    auto * h = new LlmHandle();
    h->model     = model;
    h->embedding = embedding == JNI_TRUE;

    llama_context_params cparams = llama_context_default_params();
    const int trained = llama_model_n_ctx_train(model);
    h->n_ctx = std::max(256, std::min((int) n_ctx, trained > 0 ? trained : (int) n_ctx));
    cparams.n_ctx           = (uint32_t) h->n_ctx;
    cparams.n_threads       = n_threads;
    cparams.n_threads_batch = n_threads;
    cparams.no_perf         = true;
    cparams.abort_callback      = abort_cb;
    cparams.abort_callback_data = h;
    if (h->embedding) {
        // The whole text goes through in one pass with bidirectional attention.
        h->n_batch        = h->n_ctx;
        cparams.n_batch   = (uint32_t) h->n_ctx;
        cparams.n_ubatch  = (uint32_t) h->n_ctx;
        cparams.embeddings = true;
    } else {
        // Smaller batches need a smaller scratch buffer; prompt reading is a little slower.
        h->n_batch        = std::min(memory_saver == JNI_TRUE ? 128 : 256, h->n_ctx);
        cparams.n_batch   = (uint32_t) h->n_batch;
        cparams.n_ubatch  = (uint32_t) h->n_batch;
    }

    h->ctx = llama_init_from_model(model, cparams);
    if (h->ctx == nullptr) {
        free_handle(h);
        throw_java(env, "java/lang/OutOfMemoryError", "Could not create the model context (not enough memory?)");
        return 0;
    }
    if (!h->embedding) {
        try {
            h->templates = common_chat_templates_init(model, "");
        } catch (const std::exception & e) {
            free_handle(h);
            throw_java(env, "java/io/IOException", std::string("Model has an unusable chat template: ") + e.what());
            return 0;
        }
    }
    return reinterpret_cast<jlong>(h);
}

JNIEXPORT void JNICALL
Java_com_deepranjan_ai_engine_LlamaNative_nativeFree(JNIEnv *, jclass, jlong handle) {
    auto * h = reinterpret_cast<LlmHandle *>(handle);
    if (h == nullptr) return;
    h->abort.store(true);
    { std::lock_guard<std::mutex> lock(h->mutex); }   // wait for a running call to leave
    free_handle(h);
}

JNIEXPORT jint JNICALL
Java_com_deepranjan_ai_engine_LlamaNative_nativeContextSize(JNIEnv *, jclass, jlong handle) {
    auto * h = reinterpret_cast<LlmHandle *>(handle);
    return h != nullptr ? h->n_ctx : 0;
}

JNIEXPORT jint JNICALL
Java_com_deepranjan_ai_engine_LlamaNative_nativeEmbeddingSize(JNIEnv *, jclass, jlong handle) {
    auto * h = reinterpret_cast<LlmHandle *>(handle);
    return h != nullptr ? llama_model_n_embd_out(h->model) : 0;
}

JNIEXPORT jlong JNICALL
Java_com_deepranjan_ai_engine_LlamaNative_nativeModelSize(JNIEnv *, jclass, jlong handle) {
    auto * h = reinterpret_cast<LlmHandle *>(handle);
    return h != nullptr ? (jlong) llama_model_size(h->model) : 0;
}

JNIEXPORT jint JNICALL
Java_com_deepranjan_ai_engine_LlamaNative_nativeCountTokens(JNIEnv * env, jclass, jlong handle, jbyteArray jtext) {
    auto * h = reinterpret_cast<LlmHandle *>(handle);
    if (h == nullptr) return 0;
    const std::string text = bytes_to_string(env, jtext);
    return (jint) common_tokenize(llama_model_get_vocab(h->model), text, false, false).size();
}

// Changes how many processor threads the loaded model uses, without reloading it.
JNIEXPORT void JNICALL
Java_com_deepranjan_ai_engine_LlamaNative_nativeSetThreads(JNIEnv *, jclass, jlong handle, jint n_threads) {
    auto * h = reinterpret_cast<LlmHandle *>(handle);
    if (h == nullptr || n_threads < 1) return;
    std::lock_guard<std::mutex> lock(h->mutex);
    llama_set_n_threads(h->ctx, n_threads, n_threads);
}

// Writes what the model has read so far (the tokens, and its memory of them) to a file. A phone reads the fixed
// instructions of a prompt in a quarter of a minute; put back from this file they are there at once.
JNIEXPORT jboolean JNICALL
Java_com_deepranjan_ai_engine_LlamaNative_nativeSaveState(JNIEnv * env, jclass, jlong handle, jbyteArray jpath) {
    auto * h = reinterpret_cast<LlmHandle *>(handle);
    if (h == nullptr || h->embedding) return JNI_FALSE;
    std::lock_guard<std::mutex> lock(h->mutex);
    if (h->cached.empty()) return JNI_FALSE;
    const std::string path = bytes_to_string(env, jpath);
    try {
        return llama_state_save_file(h->ctx, path.c_str(), h->cached.data(), h->cached.size()) ? JNI_TRUE : JNI_FALSE;
    } catch (...) {
        return JNI_FALSE;
    }
}

// Puts back what nativeSaveState wrote. When the file cannot be used the model is left with nothing read.
JNIEXPORT jboolean JNICALL
Java_com_deepranjan_ai_engine_LlamaNative_nativeLoadState(JNIEnv * env, jclass, jlong handle, jbyteArray jpath) {
    auto * h = reinterpret_cast<LlmHandle *>(handle);
    if (h == nullptr || h->embedding) return JNI_FALSE;
    std::lock_guard<std::mutex> lock(h->mutex);
    const std::string path = bytes_to_string(env, jpath);
    std::vector<llama_token> tokens((size_t) h->n_ctx);
    size_t n = 0;
    bool ok = false;
    try {
        ok = llama_state_load_file(h->ctx, path.c_str(), tokens.data(), tokens.size(), &n);
    } catch (...) {
        ok = false;
    }
    if (!ok) {
        llama_memory_clear(llama_get_memory(h->ctx), true);
        h->cached.clear();
        return JNI_FALSE;
    }
    tokens.resize(n);
    h->cached = std::move(tokens);
    return JNI_TRUE;
}

// The cores inference is kept on from the next request (bit n = core n; 0 = no preference).
JNIEXPORT void JNICALL
Java_com_deepranjan_ai_engine_LlamaNative_nativeSetCores(JNIEnv *, jclass, jlong handle, jlong mask) {
    auto * h = reinterpret_cast<LlmHandle *>(handle);
    if (h != nullptr) h->cpu_mask.store((uint64_t) mask);
}

JNIEXPORT void JNICALL
Java_com_deepranjan_ai_engine_LlamaNative_nativeAbort(JNIEnv *, jclass, jlong handle) {
    auto * h = reinterpret_cast<LlmHandle *>(handle);
    if (h != nullptr) h->abort.store(true);
}

// Returns {prompt tokens, reused tokens, generated tokens, prompt ms, generation ms, truncated(0/1)}.
JNIEXPORT jdoubleArray JNICALL
Java_com_deepranjan_ai_engine_LlamaNative_nativeLastStats(JNIEnv * env, jclass, jlong handle) {
    auto * h = reinterpret_cast<LlmHandle *>(handle);
    jdoubleArray out = env->NewDoubleArray(6);
    if (h == nullptr || out == nullptr) return out;
    const jdouble v[6] = {(double) h->last_prompt_tokens, (double) h->last_reused_tokens, (double) h->last_gen_tokens,
                          h->last_prompt_ms, h->last_gen_ms, h->last_truncated ? 1.0 : 0.0};
    env->SetDoubleArrayRegion(out, 0, 6, v);
    return out;
}

JNIEXPORT jbyteArray JNICALL
Java_com_deepranjan_ai_engine_LlamaNative_nativeGenerate(
        JNIEnv * env, jclass, jlong handle, jobjectArray jroles, jobjectArray jcontents, jbyteArray jschema,
        jint max_tokens, jfloat temperature, jobject callback) {
    auto * h = reinterpret_cast<LlmHandle *>(handle);
    if (h == nullptr || h->embedding) {
        throw_java(env, "java/lang/IllegalStateException", "Not a loaded chat model");
        return nullptr;
    }
    std::lock_guard<std::mutex> lock(h->mutex);
    CoreScope cores(h->cpu_mask.load());
    h->abort.store(false);
    h->last_prompt_tokens = h->last_reused_tokens = h->last_gen_tokens = 0;
    h->last_prompt_ms = h->last_gen_ms = 0;
    h->last_truncated = false;

    jmethodID on_token = nullptr;
    if (callback != nullptr) {
        jclass cls = env->GetObjectClass(callback);
        on_token = env->GetMethodID(cls, "onToken", "([B)Z");
        if (on_token == nullptr) return nullptr;
    }

    const llama_vocab * vocab = llama_model_get_vocab(h->model);
    common_sampler * sampler = nullptr;
    std::string output;
    try {
        // 1. Messages -> prompt text, using the chat template stored in the model file.
        common_chat_templates_inputs inputs;
        const jsize n_msgs = env->GetArrayLength(jroles);
        for (jsize i = 0; i < n_msgs; i++) {
            auto jr = (jbyteArray) env->GetObjectArrayElement(jroles, i);
            auto jc = (jbyteArray) env->GetObjectArrayElement(jcontents, i);
            common_chat_msg msg;
            msg.role    = bytes_to_string(env, jr);
            msg.content = bytes_to_string(env, jc);
            inputs.messages.push_back(std::move(msg));
            env->DeleteLocalRef(jr);
            env->DeleteLocalRef(jc);
        }
        inputs.add_generation_prompt = true;
        inputs.use_jinja             = true;
        inputs.enable_thinking       = false;   // answers must be quick; no hidden reasoning pass
        const common_chat_params chat = common_chat_templates_apply(h->templates.get(), inputs);
        const std::string prompt = chat.prompt.str();

        std::vector<llama_token> tokens = common_tokenize(vocab, prompt, true, true);
        const int n_prompt = (int) tokens.size();
        if (n_prompt + 16 > h->n_ctx) {
            throw_java(env, "java/lang/IllegalArgumentException",
                       "Prompt is too long for the model context: " + std::to_string(n_prompt) + " tokens, context " + std::to_string(h->n_ctx));
            return nullptr;
        }
        int budget = std::min((int) max_tokens, h->n_ctx - n_prompt - 1);

        // 2. Sampler, with a grammar when the caller wants JSON that matches a schema.
        common_params_sampling sparams;
        sparams.temp           = temperature;
        sparams.top_k          = 40;
        sparams.top_p          = 0.9f;
        sparams.min_p          = 0.05f;
        sparams.penalty_repeat = 1.05f;
        sparams.penalty_last_n = 128;
        const std::string schema = bytes_to_string(env, jschema);
        if (!schema.empty()) {
            const std::string grammar = json_schema_to_grammar(common_json::parse(schema));
            sparams.grammar = common_grammar(COMMON_GRAMMAR_TYPE_USER, grammar);
        }
        sampler = common_sampler_init(h->model, sparams);
        if (sampler == nullptr) {
            throw_java(env, "java/lang/IllegalArgumentException", "Could not build the output grammar from the JSON schema");
            return nullptr;
        }

        // 3. Prompt evaluation. Tokens shared with the previous call are kept in the KV cache.
        const double t0 = now_ms();
        size_t common = 0;
        while (common < h->cached.size() && common < tokens.size() && h->cached[common] == tokens[common]) common++;
        if (common == tokens.size() && common > 0) common--;      // always re-evaluate at least the last token
        llama_memory_t mem = llama_get_memory(h->ctx);
        if (common == 0 || !llama_memory_seq_rm(mem, 0, (llama_pos) common, -1)) {
            llama_memory_clear(mem, true);
            common = 0;
        }
        h->cached.assign(tokens.begin(), tokens.begin() + (long) common);
        size_t done = 0;
        if (!decode_tokens(h, tokens, common, done)) {
            common_sampler_free(sampler);
            sampler = nullptr;
            if (h->abort.load() && done > 0 && llama_memory_seq_rm(mem, 0, (llama_pos) done, -1)) {
                // Interrupted: what has been read so far is kept, so the next request continues from there.
                h->cached.assign(tokens.begin(), tokens.begin() + (long) done);
                return string_to_bytes(env, "");
            }
            llama_memory_clear(mem, true);
            h->cached.clear();
            if (h->abort.load()) return string_to_bytes(env, "");
            throw_java(env, "java/lang/IllegalStateException", "Model evaluation failed while reading the prompt");
            return nullptr;
        }
        h->cached = tokens;
        h->last_prompt_tokens = n_prompt;
        h->last_reused_tokens = (int) common;
        h->last_prompt_ms     = now_ms() - t0;

        // 4. Generation.
        const double t1 = now_ms();
        common_batch batch(h->ctx);
        std::string pending;            // bytes not yet delivered (may end inside a UTF-8 character)
        int n_past = n_prompt;
        int n_gen  = 0;
        bool stopped = false;
        while (n_gen < budget) {
            if (h->abort.load()) break;
            const llama_token tok = common_sampler_sample(sampler, h->ctx, -1);
            common_sampler_accept(sampler, tok, true);
            if (llama_vocab_is_eog(vocab, tok)) { stopped = true; break; }
            n_gen++;

            const std::string piece = common_token_to_piece(vocab, tok, false);
            output  += piece;
            pending += piece;

            bool hit_stop = false;
            for (const auto & stop : chat.additional_stops) {
                if (stop.empty()) continue;
                const size_t at = output.find(stop);
                if (at != std::string::npos) { output.resize(at); hit_stop = true; break; }
            }
            if (hit_stop) { stopped = true; break; }

            if (on_token != nullptr) {
                const size_t ok = utf8_complete_prefix(pending);
                if (ok > 0) {
                    jbyteArray jpiece = string_to_bytes(env, pending.substr(0, ok));
                    pending.erase(0, ok);
                    const jboolean keep = env->CallBooleanMethod(callback, on_token, jpiece);
                    env->DeleteLocalRef(jpiece);
                    if (env->ExceptionCheck()) { common_sampler_free(sampler); return nullptr; }
                    if (keep == JNI_FALSE) break;
                }
            }

            batch.clear();
            batch.add(tok, (llama_pos) n_past, 0, true);
            if (llama_process(h->ctx, LLAMA_PROCESS_TYPE_DECODE, batch.get()) != 0) break;
            h->cached.push_back(tok);
            n_past++;
            if (n_past + 1 >= h->n_ctx) break;
        }
        h->last_gen_tokens = n_gen;
        h->last_gen_ms     = now_ms() - t1;
        h->last_truncated  = !stopped && !h->abort.load();
        common_sampler_free(sampler);
        sampler = nullptr;
    } catch (const std::exception & e) {
        if (sampler != nullptr) common_sampler_free(sampler);
        llama_memory_clear(llama_get_memory(h->ctx), true);
        h->cached.clear();
        throw_java(env, "java/lang/IllegalStateException", std::string("Generation failed: ") + e.what());
        return nullptr;
    }
    return string_to_bytes(env, output);
}

JNIEXPORT jfloatArray JNICALL
Java_com_deepranjan_ai_engine_LlamaNative_nativeEmbed(JNIEnv * env, jclass, jlong handle, jbyteArray jtext) {
    auto * h = reinterpret_cast<LlmHandle *>(handle);
    if (h == nullptr || !h->embedding) {
        throw_java(env, "java/lang/IllegalStateException", "Not a loaded embedding model");
        return nullptr;
    }
    std::lock_guard<std::mutex> lock(h->mutex);
    h->abort.store(false);
    const llama_vocab * vocab = llama_model_get_vocab(h->model);
    const std::string text = bytes_to_string(env, jtext);

    std::vector<llama_token> tokens = common_tokenize(vocab, text, true, true);
    if (tokens.empty()) {
        throw_java(env, "java/lang/IllegalArgumentException", "Nothing to embed");
        return nullptr;
    }
    if ((int) tokens.size() > h->n_ctx) tokens.resize((size_t) h->n_ctx);   // long texts are cut, callers chunk first

    llama_memory_clear(llama_get_memory(h->ctx), true);
    common_batch batch(h->ctx);
    for (size_t i = 0; i < tokens.size(); i++) batch.add(tokens[i], (llama_pos) i, 0, true);
    if (llama_process(h->ctx, LLAMA_PROCESS_TYPE_DECODE, batch.get()) < 0) {
        throw_java(env, "java/lang/IllegalStateException", "Embedding model evaluation failed");
        return nullptr;
    }
    const int n = llama_model_n_embd_out(h->model);
    const float * embd = llama_pooling_type(h->ctx) == LLAMA_POOLING_TYPE_NONE
            ? llama_get_embeddings_ith(h->ctx, (int32_t) tokens.size() - 1)
            : llama_get_embeddings_seq(h->ctx, 0);
    if (embd == nullptr || n <= 0) {
        throw_java(env, "java/lang/IllegalStateException", "The model did not return an embedding");
        return nullptr;
    }
    std::vector<float> out((size_t) n);
    common_embd_normalize(embd, out.data(), n, 2);   // unit length, so cosine similarity is a dot product
    jfloatArray arr = env->NewFloatArray(n);
    if (arr != nullptr) env->SetFloatArrayRegion(arr, 0, n, out.data());
    return arr;
}

} // extern "C"
