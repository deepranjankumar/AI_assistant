package com.deepranjan.ai.engine

import com.deepranjan.ai.core.llm.EmbeddingEngine
import com.deepranjan.ai.core.llm.JsonTools
import com.deepranjan.ai.core.llm.LlmEngine
import com.deepranjan.ai.core.llm.LlmRequest
import com.deepranjan.ai.core.llm.LlmResult
import com.deepranjan.ai.core.llm.Prompts
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.isActive
import kotlinx.coroutines.withContext
import java.io.Closeable
import java.io.File
import java.util.concurrent.atomic.AtomicLong

data class GenerationStats(
    val promptTokens: Int, val reusedTokens: Int, val generatedTokens: Int,
    val promptMillis: Double, val generationMillis: Double, val truncated: Boolean
) {
    val tokensPerSecond: Double get() = if (generationMillis > 0) generatedTokens * 1000.0 / generationMillis else 0.0
    val promptTokensPerSecond: Double get() = if (promptMillis > 0) (promptTokens - reusedTokens) * 1000.0 / promptMillis else 0.0
}

object LlamaRuntime {
    @Volatile private var ready = false

    /**
     * Loads the native library and registers the compute backends. Speech recognition shares the
     * same backends, so it calls this too: on Android nothing can run until they have been loaded.
     * @param backendDir on Android, the app's native library folder (defaults to [NativeLibs.backendDir]); ignored on desktop.
     */
    @Synchronized
    fun ensureInit(backendDir: String = "") {
        if (ready) return
        NativeLibs.load("deepranjan_llm")
        LlamaNative.nativeInit(backendDir.ifEmpty { NativeLibs.backendDir }.toByteArray(Charsets.UTF_8))
        ready = true
    }

    fun systemInfo(): String { ensureInit(); return String(LlamaNative.nativeSystemInfo(), Charsets.UTF_8) }
}

/**
 * A GGUF chat model loaded in memory. Close it to release the memory; the assistant loads the
 * model when it is needed and closes it when idle rather than keeping it resident.
 */
class LlamaModel private constructor(
    handle: Long,
    private val dispatcher: CoroutineDispatcher
) : LlmEngine, Closeable {

    private val handle = AtomicLong(handle)
    override val contextSize: Int = LlamaNative.nativeContextSize(handle)
    val modelBytes: Long = LlamaNative.nativeModelSize(handle)

    @Volatile var lastStats: GenerationStats? = null
        private set

    private fun h(): Long = handle.get().also { check(it != 0L) { "Model has been unloaded" } }

    override fun countTokens(text: String): Int = LlamaNative.nativeCountTokens(h(), text.toByteArray(Charsets.UTF_8))

    override suspend fun generate(request: LlmRequest, onToken: ((String) -> Unit)?): LlmResult = withContext(dispatcher) {
        val roles = Array(request.messages.size) { request.messages[it].role.toByteArray(Charsets.UTF_8) }
        val contents = Array(request.messages.size) { request.messages[it].content.toByteArray(Charsets.UTF_8) }
        // Asked after every token: when the caller has given up (the user interrupted), writing stops at once.
        val cb = LlamaNative.TokenCallback { bytes -> onToken?.invoke(String(bytes, Charsets.UTF_8)); isActive }
        val handle = h()
        val bytes = LlamaNative.nativeGenerate(
            handle, roles, contents, (request.jsonSchema ?: "").toByteArray(Charsets.UTF_8),
            request.maxTokens, request.temperature, cb
        ) ?: ByteArray(0)
        val s = LlamaNative.nativeLastStats(handle)
        val stats = GenerationStats(s[0].toInt(), s[1].toInt(), s[2].toInt(), s[3], s[4], s[5] > 0.5)
        lastStats = stats
        LlmResult(
            text = JsonTools.stripReasoning(String(bytes, Charsets.UTF_8)),
            promptTokens = stats.promptTokens,
            generatedTokens = stats.generatedTokens,
            tokensPerSecond = stats.tokensPerSecond,
            truncated = stats.truncated
        )
    }

    override fun cancel() { handle.get().takeIf { it != 0L }?.let(LlamaNative::nativeAbort) }

    /** Changes the number of processor threads without reloading the model. Call between requests. */
    fun setThreads(threads: Int) { handle.get().takeIf { it != 0L }?.let { LlamaNative.nativeSetThreads(it, threads.coerceIn(1, 16)) } }

    override fun close() { handle.getAndSet(0L).takeIf { it != 0L }?.let(LlamaNative::nativeFree) }

    companion object {
        fun load(
            file: File, contextSize: Int = 4096, threads: Int = defaultThreads(), backendDir: String = "",
            memorySaver: Boolean = false, dispatcher: CoroutineDispatcher = Dispatchers.Default
        ): LlamaModel {
            require(file.isFile) { "Model file not found: ${file.path}" }
            LlamaRuntime.ensureInit(backendDir)
            val handle = LlamaNative.nativeLoad(file.absolutePath.toByteArray(Charsets.UTF_8), contextSize, threads, false, memorySaver)
            check(handle != 0L) { "Model could not be loaded" }
            return LlamaModel(handle, dispatcher)
        }

        /**
         * Phones mix fast and slow cores; using every core makes the slow ones the bottleneck and
         * heats the device. Half the cores, between 2 and 4, is a safe default the user can change.
         */
        fun defaultThreads(): Int = (Runtime.getRuntime().availableProcessors() / 2).coerceIn(2, 4)
    }
}

/** A GGUF embedding model loaded in memory. */
class LlamaEmbedder private constructor(
    handle: Long,
    private val dispatcher: CoroutineDispatcher
) : EmbeddingEngine, Closeable {

    private val handle = AtomicLong(handle)
    override val dimension: Int = LlamaNative.nativeEmbeddingSize(handle)

    override suspend fun embed(text: String, isQuery: Boolean): FloatArray = withContext(dispatcher) {
        val h = handle.get().also { check(it != 0L) { "Embedding model has been unloaded" } }
        val prepared = if (isQuery) Prompts.embedQuery(text) else Prompts.embedDocument(text)
        LlamaNative.nativeEmbed(h, prepared.toByteArray(Charsets.UTF_8)) ?: error("No embedding returned")
    }

    override fun close() { handle.getAndSet(0L).takeIf { it != 0L }?.let(LlamaNative::nativeFree) }

    companion object {
        fun load(
            file: File, maxTokens: Int = 512, threads: Int = LlamaModel.defaultThreads(), backendDir: String = "",
            dispatcher: CoroutineDispatcher = Dispatchers.Default
        ): LlamaEmbedder {
            require(file.isFile) { "Embedding model file not found: ${file.path}" }
            LlamaRuntime.ensureInit(backendDir)
            val handle = LlamaNative.nativeLoad(file.absolutePath.toByteArray(Charsets.UTF_8), maxTokens, threads, true, true)
            check(handle != 0L) { "Embedding model could not be loaded" }
            return LlamaEmbedder(handle, dispatcher)
        }
    }
}
