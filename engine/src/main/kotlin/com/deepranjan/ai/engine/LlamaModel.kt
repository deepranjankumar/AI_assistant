package com.deepranjan.ai.engine

import com.deepranjan.ai.core.llm.EmbeddingEngine
import com.deepranjan.ai.core.llm.JsonTools
import com.deepranjan.ai.core.llm.LlmEngine
import com.deepranjan.ai.core.llm.LlmRequest
import com.deepranjan.ai.core.llm.LlmResult
import com.deepranjan.ai.core.llm.Prompts
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.InternalCoroutinesApi
import kotlinx.coroutines.Job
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

/** A loaded language model that says how its last piece of work went. */
interface ReportsWork {
    val lastStats: GenerationStats?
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
) : LlmEngine, ReportsWork, Closeable {

    private val handle = AtomicLong(handle)
    override val contextSize: Int = LlamaNative.nativeContextSize(handle)
    val modelBytes: Long = LlamaNative.nativeModelSize(handle)

    @Volatile override var lastStats: GenerationStats? = null
        private set

    private fun h(): Long = handle.get().also { check(it != 0L) { "Model has been unloaded" } }

    override fun countTokens(text: String): Int = LlamaNative.nativeCountTokens(h(), text.toByteArray(Charsets.UTF_8))

    @OptIn(InternalCoroutinesApi::class)
    override suspend fun generate(request: LlmRequest, onToken: ((String) -> Unit)?): LlmResult = withContext(dispatcher) {
        val roles = Array(request.messages.size) { request.messages[it].role.toByteArray(Charsets.UTF_8) }
        val contents = Array(request.messages.size) { request.messages[it].content.toByteArray(Charsets.UTF_8) }
        // Asked after every token: when the caller has given up (the user interrupted), writing stops at once.
        val cb = LlamaNative.TokenCallback { bytes -> onToken?.invoke(String(bytes, Charsets.UTF_8)); isActive }
        val handle = h()
        // A request that was given up (the user asked something else) lets go of the model at once, also while the
        // prompt is still being read: on a phone that part alone takes many seconds, and nothing asked it to stop.
        val onGivenUp = coroutineContext[Job]?.invokeOnCompletion(onCancelling = true) { cause -> if (cause is CancellationException) cancel() }
        val bytes = try {
            LlamaNative.nativeGenerate(
                handle, roles, contents, (request.jsonSchema ?: "").toByteArray(Charsets.UTF_8),
                request.maxTokens, request.temperature, cb
            ) ?: ByteArray(0)
        } finally { onGivenUp?.dispose() }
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

    /**
     * Writes what the model has read so far to [file], to be put back by [loadState] after the model was unloaded.
     * Reading the fixed instructions of a prompt takes a phone a quarter of a minute; putting them back takes none.
     * Not to be called while a request is running.
     */
    fun saveState(file: File): Boolean = handle.get().takeIf { it != 0L }?.let { LlamaNative.nativeSaveState(it, file.absolutePath.toByteArray(Charsets.UTF_8)) } ?: false

    /** Puts back what [saveState] wrote. False when the file does not fit this model: the model has then read nothing. */
    fun loadState(file: File): Boolean = handle.get().takeIf { it != 0L }?.let { LlamaNative.nativeLoadState(it, file.absolutePath.toByteArray(Charsets.UTF_8)) } ?: false

    /** Keeps the model's work on the given processor cores (bit n = core n); 0 lets the system place it. Call between requests. */
    fun setCores(mask: Long) { handle.get().takeIf { it != 0L }?.let { LlamaNative.nativeSetCores(it, mask) } }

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
        /** As many threads as the processor has fast cores (see [FastCores]); half the cores where that is not known. */
        fun defaultThreads(): Int = FastCores.count.takeIf { it > 0 }?.coerceIn(2, 4) ?: (Runtime.getRuntime().availableProcessors() / 2).coerceIn(2, 4)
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


/**
 * The fast cores of a phone's processor. Phones mix a few fast cores with several slow ones, and a language
 * model that runs on both is held back by the slow ones: every thread gets the same share of the work, and
 * the fast ones wait. Measured on a Dimensity 7350 (2 fast + 6 slow cores) with Gemma 4 E2B: 2.6 tokens a
 * second on four threads, 4.5 on the two fast cores.
 *
 * Read from what Linux reports as each core's top speed. Unknown (a desktop, or a system that hides it): no cores.
 */
object FastCores {
    private val found: Pair<Int, Long> by lazy { runCatching { read(File("/sys/devices/system/cpu")) }.getOrDefault(0 to 0L) }
    /** How many fast cores there are; 0 when not known. */
    val count: Int get() = found.first
    /** One bit per fast core (bit n = core n); 0 when not known. */
    val mask: Long get() = found.second

    internal fun read(cpuDir: File): Pair<Int, Long> {
        val top = (0 until 64).mapNotNull { n -> File(cpuDir, "cpu$n/cpufreq/cpuinfo_max_freq").takeIf { it.isFile }?.readText()?.trim()?.toLongOrNull()?.let { n to it } }
        return pick(top)
    }

    /** @param speeds core number to its top speed. Cores within a quarter of the fastest count as fast; all of them when they are all alike. */
    fun pick(speeds: List<Pair<Int, Long>>): Pair<Int, Long> {
        val best = speeds.maxOfOrNull { it.second } ?: return 0 to 0L
        var fast = speeds.filter { it.second * 4 >= best * 3 }
        // One core far ahead of the rest (a "prime" core): the next kind of core counts as fast too.
        if (fast.size < 2) speeds.map { it.second }.distinct().sortedDescending().getOrNull(1)?.let { second -> fast = speeds.filter { it.second >= second } }
        // All alike (no slow cores): nothing to choose, the system places the work.
        if (fast.size == speeds.size || fast.size < 2) return 0 to 0L
        return fast.size to fast.fold(0L) { m, (n, _) -> m or (1L shl n) }
    }
}
