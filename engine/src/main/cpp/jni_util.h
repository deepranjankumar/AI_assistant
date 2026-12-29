// Small helpers shared by the two JNI bridges.
//
// Text crosses the JNI boundary as UTF-8 byte arrays, never as jstring: JNI strings use "modified
// UTF-8", which mangles characters outside the basic plane (emoji) and can abort the VM.
#pragma once

#include <jni.h>
#include <string>

#if defined(__ANDROID__)
#include <android/log.h>
#define DR_LOG(prio, ...) __android_log_print(prio, "DeepranjanNative", __VA_ARGS__)
#define DR_LOGE(...) DR_LOG(ANDROID_LOG_ERROR, __VA_ARGS__)
#define DR_LOGW(...) DR_LOG(ANDROID_LOG_WARN, __VA_ARGS__)
#define DR_LOGI(...) DR_LOG(ANDROID_LOG_INFO, __VA_ARGS__)
#else
#include <cstdio>
#include <cstdlib>
static inline bool dr_verbose() { static const bool v = std::getenv("DEEPRANJAN_NATIVE_LOG") != nullptr; return v; }
#define DR_LOGE(...) do { std::fprintf(stderr, __VA_ARGS__); std::fputc('\n', stderr); } while (0)
#define DR_LOGW(...) do { if (dr_verbose()) { std::fprintf(stderr, __VA_ARGS__); std::fputc('\n', stderr); } } while (0)
#define DR_LOGI(...) DR_LOGW(__VA_ARGS__)
#endif

static inline std::string bytes_to_string(JNIEnv * env, jbyteArray arr) {
    if (arr == nullptr) return {};
    const jsize n = env->GetArrayLength(arr);
    std::string out((size_t) n, '\0');
    if (n > 0) env->GetByteArrayRegion(arr, 0, n, reinterpret_cast<jbyte *>(&out[0]));
    return out;
}

static inline jbyteArray string_to_bytes(JNIEnv * env, const std::string & s) {
    jbyteArray arr = env->NewByteArray((jsize) s.size());
    if (arr != nullptr && !s.empty()) env->SetByteArrayRegion(arr, 0, (jsize) s.size(), reinterpret_cast<const jbyte *>(s.data()));
    return arr;
}

static inline void throw_java(JNIEnv * env, const char * cls, const std::string & msg) {
    if (env->ExceptionCheck()) return;
    jclass c = env->FindClass(cls);
    if (c != nullptr) env->ThrowNew(c, msg.c_str());
}

// Length of the prefix of `s` that ends on a complete UTF-8 character.
static inline size_t utf8_complete_prefix(const std::string & s) {
    size_t n = s.size();
    if (n == 0) return 0;
    size_t i = n;
    int back = 0;
    while (i > 0 && back < 4) {
        const unsigned char c = (unsigned char) s[i - 1];
        if ((c & 0xC0) != 0x80) {
            int need = 1;
            if ((c & 0xE0) == 0xC0) need = 2;
            else if ((c & 0xF0) == 0xE0) need = 3;
            else if ((c & 0xF8) == 0xF0) need = 4;
            return (size_t) (back + 1) >= (size_t) need ? n : i - 1;
        }
        --i;
        ++back;
    }
    return n;
}
