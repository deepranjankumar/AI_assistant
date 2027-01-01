package com.deepranjan.ai.engine

import java.io.File

/**
 * Loads the JNI libraries on Android (from the APK) and on a desktop JVM (from a build folder
 * named by the `deepranjan.native.dir` system property or `DEEPRANJAN_NATIVE_DIR` variable).
 */
object NativeLibs {
    val isAndroid: Boolean = System.getProperty("java.vm.name").orEmpty().contains("Dalvik", ignoreCase = true) ||
        System.getProperty("java.vendor").orEmpty().contains("Android", ignoreCase = true)

    /**
     * Android only: the app's native library folder. The CPU backend ships as several libraries
     * (one per instruction-set level) that are found and loaded from here at run time. Set once
     * when the app starts, before any model is used.
     */
    @Volatile var backendDir: String = ""

    private val loaded = HashSet<String>()

    @Synchronized
    fun load(name: String) {
        if (name in loaded) return
        if (isAndroid) {
            System.loadLibrary(name)
        } else {
            val dir = System.getProperty("deepranjan.native.dir") ?: System.getenv("DEEPRANJAN_NATIVE_DIR")
                ?: throw UnsatisfiedLinkError("Set deepranjan.native.dir to the folder that holds the desktop native libraries")
            val file = sequenceOf("lib$name.so", "lib$name.dylib", "$name.dll").map { File(dir, it) }.firstOrNull { it.isFile }
                ?: throw UnsatisfiedLinkError("Native library $name not found in $dir")
            System.load(file.absolutePath)
        }
        loaded += name
    }
}

/** Raw JNI surface of the language-model bridge. Text is passed as UTF-8 bytes. Use [LlamaModel]. */
internal object LlamaNative {
    fun interface TokenCallback {
        /** Receives newly generated text. Return false to stop generation. */
        fun onToken(utf8: ByteArray): Boolean
    }

    @JvmStatic external fun nativeInit(backendDir: ByteArray)
    @JvmStatic external fun nativeSystemInfo(): ByteArray
    @JvmStatic external fun nativeLoad(path: ByteArray, nCtx: Int, nThreads: Int, embedding: Boolean, memorySaver: Boolean): Long
    @JvmStatic external fun nativeFree(handle: Long)
    @JvmStatic external fun nativeContextSize(handle: Long): Int
    @JvmStatic external fun nativeEmbeddingSize(handle: Long): Int
    @JvmStatic external fun nativeModelSize(handle: Long): Long
    @JvmStatic external fun nativeCountTokens(handle: Long, text: ByteArray): Int
    @JvmStatic external fun nativeAbort(handle: Long)
    @JvmStatic external fun nativeSetThreads(handle: Long, nThreads: Int)
    @JvmStatic external fun nativeSetCores(handle: Long, mask: Long)
    @JvmStatic external fun nativeSaveState(handle: Long, path: ByteArray): Boolean
    @JvmStatic external fun nativeLoadState(handle: Long, path: ByteArray): Boolean
    @JvmStatic external fun nativeLastStats(handle: Long): DoubleArray
    @JvmStatic external fun nativeGenerate(
        handle: Long, roles: Array<ByteArray>, contents: Array<ByteArray>, jsonSchema: ByteArray,
        maxTokens: Int, temperature: Float, callback: TokenCallback?
    ): ByteArray?
    @JvmStatic external fun nativeEmbed(handle: Long, text: ByteArray): FloatArray?
}

/** Raw JNI surface of the speech-to-text bridge. Use [WhisperModel]. */
internal object WhisperNative {
    fun interface ProgressCallback {
        fun onProgress(percent: Int)
    }

    @JvmStatic external fun nativeLoad(path: ByteArray): Long
    @JvmStatic external fun nativeFree(handle: Long)
    @JvmStatic external fun nativeAbort(handle: Long)
    @JvmStatic external fun nativeIsMultilingual(handle: Long): Boolean
    @JvmStatic external fun nativeTranscribe(
        handle: Long, pcm: FloatArray, language: ByteArray, nThreads: Int, prompt: ByteArray,
        vadModel: ByteArray, shortAudio: Boolean, beamSize: Int, maxTokens: Int, progress: ProgressCallback?
    ): ByteArray?
    @JvmStatic external fun nativeVadSegments(vadModel: ByteArray, pcm: FloatArray, nThreads: Int): FloatArray?
}
