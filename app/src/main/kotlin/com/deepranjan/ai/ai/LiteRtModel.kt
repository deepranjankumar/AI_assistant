package com.deepranjan.ai.ai

import com.deepranjan.ai.core.llm.JsonTools
import com.deepranjan.ai.core.llm.LlmEngine
import com.deepranjan.ai.core.llm.LlmRequest
import com.deepranjan.ai.core.llm.LlmResult
import com.deepranjan.ai.core.llm.Prompts
import com.deepranjan.ai.engine.GenerationStats
import com.deepranjan.ai.engine.ReportsWork
import com.google.ai.edge.litertlm.Backend
import com.google.ai.edge.litertlm.Content
import com.google.ai.edge.litertlm.Contents
import com.google.ai.edge.litertlm.Conversation
import com.google.ai.edge.litertlm.ConversationConfig
import com.google.ai.edge.litertlm.Engine
import com.google.ai.edge.litertlm.EngineConfig
import com.google.ai.edge.litertlm.ExperimentalApi
import com.google.ai.edge.litertlm.ExperimentalFlags
import com.google.ai.edge.litertlm.LogSeverity
import com.google.ai.edge.litertlm.Message
import com.google.ai.edge.litertlm.MessageCallback
import com.google.ai.edge.litertlm.SamplerConfig
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import java.io.Closeable
import java.io.File

/**
 * The language model run by LiteRT-LM (Google AI Edge) instead of llama.cpp: the same Gemma 4, in the form Google
 * makes for phones, on the phone's graphics chip.
 *
 * Measured on a Nothing Phone (2a) Plus (Dimensity 7350, two fast cores, Mali G615) with the assistant's own
 * instructions and questions: it reads 121 tokens a second and writes 9 to 11, where llama.cpp on the two fast
 * cores reads 18 to 26 and writes 3.5 to 5. On the processor alone (two threads) it reads 54 and writes 7 to 8.
 * On the graphics chip the two fast cores also stay free for hearing and for the voice.
 *
 * The fixed part of a prompt (see [Prompts.CHANGING_FROM]) is read ahead of the request, by a conversation that
 * then waits for it: only the date, the saved information and the question are left to read. A conversation
 * answers one request and is closed; the next one reads the instructions straight after the answer, while that
 * answer is being spoken.
 *
 * Why not one kept conversation that every request starts from as a copy, as this class did at first: measured on
 * the phone, the first copy began its answer after 1.2 s, the second after 2.9 s and every later one after 5 s,
 * whatever the length of the question, because the runtime moves a conversation's whole memory in and out of the
 * graphics chip when it turns to another conversation. The conversation it worked on last begins after 0.5 to
 * 0.7 s. Reading 1,100 tokens of instructions anew takes 2.4 s, and it is done when nobody waits for it.
 *
 * One request at a time: the caller (AiRuntime) lets only one piece of work use the model. [cancel] may come from anywhere.
 */
@OptIn(ExperimentalApi::class)
class LiteRtModel private constructor(
    private val engine: Engine,
    /** On the phone's graphics chip; otherwise on its processor. */
    val onGpu: Boolean,
    override val contextSize: Int,
    /** How long it took to get ready. The first time on a graphics chip this is about a minute; afterwards seconds. */
    val loadMillis: Long
) : LlmEngine, ReportsWork, Closeable {

    @Volatile override var lastStats: GenerationStats? = null
        private set

    /** Fixed instructions and the setting they are read with. */
    private class Fixed(val text: String, val temperature: Float)

    /** A conversation that has read [fixed] and nothing else, waiting for a request. */
    private class Ready(val fixed: Fixed, val conversation: Conversation, val tokens: Int) {
        fun isFor(text: String, temperature: Float) = fixed.text == text && fixed.temperature == temperature
    }

    /** One piece of work with the runtime at a time: a request, or the reading ahead for the next one. */
    private val gate = Mutex()
    private val ahead = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    /** The conversation waiting for the next request. The runtime has worked on nothing since, which is what makes it quick. Only touched inside [gate]. */
    private var ready: Ready? = null

    /** What the next request is expected to begin with: what the last one after a pause began with, or what [prepare] was asked for. */
    private var expected: Fixed? = null

    /** Counts requests, so that reading ahead gives way to a request that has come in the meantime. */
    @Volatile private var turn = 0L
    @Volatile private var endedAt = 0L

    @Volatile private var running: Conversation? = null
    @Volatile private var closed = false

    /** The library does not count for us. Close enough for deciding how much saved information fits: a little too high rather than too low. */
    override fun countTokens(text: String): Int = LiteRtRules.estimateTokens(text)

    /**
     * Has the model read the fixed instructions of [system] now, so that the first question does not wait for it.
     * @return how long the reading took, in milliseconds; 0 when it had read them already or there is nothing worth keeping.
     */
    suspend fun prepare(system: String, temperature: Float): Long = withContext(Dispatchers.IO) {
        val fixed = LiteRtRules.fixedPartOf(system)
        if (closed || fixed.isEmpty()) return@withContext 0L
        gate.withLock { if (closed) 0L else Fixed(fixed, temperature).let { expected = it; makeReady(it) } }
    }

    override suspend fun generate(request: LlmRequest, onToken: ((String) -> Unit)?): LlmResult = withContext(Dispatchers.IO) { gate.withLock {
        check(!closed) { "Model has been unloaded" }
        turn++
        val system = request.messages.firstOrNull { it.role == "system" }?.content.orEmpty()
        val turns = request.messages.filter { it.role != "system" }
        val asked = turns.lastOrNull()?.content.orEmpty()
        val earlier = turns.dropLast(1)
        val fixed = if (earlier.isEmpty()) LiteRtRules.fixedPartOf(system) else ""
        // A request after a pause begins a piece of work, and the next one will most likely begin the same way. What
        // follows at once (the answer to a typed request, after its understanding) belongs to the same piece of work.
        if (fixed.isNotEmpty() && now() - endedAt > FOLLOWS_MS) expected = Fixed(fixed, request.temperature)
        val base = if (fixed.isNotEmpty()) taken(fixed, request.temperature) else null
        // Anything else the runtime works on makes the waiting conversation slow to come back to: it is read anew afterwards.
        if (base == null) letGo()
        val conversation = base?.conversation ?: engine.createConversation(ConversationConfig(
            systemInstruction = system.takeIf { it.isNotBlank() }?.let { Contents.of(it) },
            initialMessages = earlier.map { if (it.role == "assistant") Message.model(it.content) else Message.user(it.content) },
            samplerConfig = sampler(request.temperature)))
        // What changes from request to request stood after the fixed instructions; it is given with the question.
        val changing = if (base != null) LiteRtRules.changingPartOf(system) else ""
        val text = if (changing.isEmpty()) asked else "$changing\n\n$asked"
        val out = StringBuilder()
        var pieces = 0
        var firstAt = -1L
        val job = coroutineContext[Job]
        val finished = CompletableDeferred<Throwable?>()
        val t0 = now()
        running = conversation
        try {
            conversation.sendMessageStream(text = text, callback = object : MessageCallback {
                override fun onMessage(message: Message) {
                    val piece = message.contents.contents.joinToString("") { (it as? Content.Text)?.text.orEmpty() }
                    if (piece.isEmpty() || job?.isActive == false) return
                    if (firstAt < 0) firstAt = now()
                    pieces++
                    out.append(piece)
                    onToken?.invoke(piece)
                }
                override fun onDone() { finished.complete(null) }
                override fun onError(throwable: Throwable) { finished.complete(throwable) }
            }, maxOutputToken = request.maxTokens)
            // A request that was given up (the user asked something else) lets go of the model at once.
            val failure = try { finished.await() } catch (e: CancellationException) {
                runCatching { conversation.cancelProcess() }
                withContext(NonCancellable) { withTimeoutOrNull(STOP_WAIT_MS) { finished.await() } }
                throw e
            }
            if (failure != null && out.isEmpty()) throw IllegalStateException("The model failed: ${failure.message ?: failure.javaClass.simpleName}", failure)
            val end = now()
            val info = runCatching { conversation.getBenchmarkInfo() }.getOrNull()
            val readNow = info?.lastPrefillTokenCount?.takeIf { it > 0 } ?: LiteRtRules.estimateTokens(text)
            val written = info?.lastDecodeTokenCount?.takeIf { it > 0 } ?: pieces
            val readMs = info?.takeIf { it.lastPrefillTokensPerSecond > 0 }?.let { it.lastPrefillTokenCount * 1000.0 / it.lastPrefillTokensPerSecond } ?: ((if (firstAt < 0) end else firstAt) - t0).toDouble()
            val writeMs = info?.takeIf { it.lastDecodeTokensPerSecond > 0 }?.let { it.lastDecodeTokenCount * 1000.0 / it.lastDecodeTokensPerSecond } ?: (if (firstAt < 0) 0.0 else (end - firstAt).toDouble())
            val stats = GenerationStats((base?.tokens ?: 0) + readNow, base?.tokens ?: 0, written, readMs, writeMs, truncated = written >= request.maxTokens)
            lastStats = stats
            LlmResult(JsonTools.stripReasoning(out.toString()), stats.promptTokens, stats.generatedTokens, stats.tokensPerSecond, stats.truncated)
        } finally {
            running = null
            runCatching { conversation.close() }
            endedAt = now()
            readAhead()
        }
    } }

    /** The waiting conversation when it has read exactly [fixed]; otherwise one that reads it now. */
    private fun taken(fixed: String, temperature: Float): Ready {
        ready?.takeIf { it.isFor(fixed, temperature) }?.let { ready = null; return it }
        letGo()
        return read(Fixed(fixed, temperature))
    }

    private fun read(fixed: Fixed): Ready {
        val c = engine.createConversation(ConversationConfig(systemInstruction = Contents.of(fixed.text), samplerConfig = sampler(fixed.temperature), prefillPrefaceOnInit = true))
        return Ready(fixed, c, runCatching { c.getTokenCount() }.getOrNull()?.takeIf { it > 0 } ?: LiteRtRules.estimateTokens(fixed.text))
    }

    private fun letGo() { ready?.let { runCatching { it.conversation.close() } }; ready = null }

    /** Has a conversation that has read [fixed] wait for the next request. @return how long the reading took; 0 when one was waiting already */
    private fun makeReady(fixed: Fixed): Long {
        if (ready?.isFor(fixed.text, fixed.temperature) == true) return 0L
        letGo()
        val t0 = now()
        ready = read(fixed)
        return now() - t0
    }

    /** After a request: the instructions are read for the next one, unless that one has come already. */
    private fun readAhead() {
        val mine = turn
        if (closed || expected == null) return
        ahead.launch {
            delay(AHEAD_AFTER_MS)
            if (closed || turn != mine) return@launch
            gate.withLock { if (!closed && turn == mine) expected?.let { runCatching { makeReady(it) } } }
        }
    }

    override fun cancel() { runCatching { running?.cancelProcess() } }

    override fun close() {
        if (closed) return
        closed = true
        cancel()
        val shut = { letGo(); runCatching { engine.close() }; Unit }
        // Reading ahead may be in the middle of its work with the runtime: it is let finish (a few seconds at most), then everything goes.
        if (gate.tryLock()) { try { shut() } finally { gate.unlock() } } else ahead.launch { gate.withLock { shut() } }
    }

    companion object {
        /** A request this soon after another belongs to the same piece of work (a typed request: understood, then answered). */
        private const val FOLLOWS_MS = 2_000L
        /** Reading ahead waits this long after an answer, so that a request following at once does not have to wait for it. */
        private const val AHEAD_AFTER_MS = 700L
        private const val STOP_WAIT_MS = 5_000L

        private fun now() = System.nanoTime() / 1_000_000

        private fun sampler(temperature: Float) =
            if (temperature <= 0.01f) SamplerConfig(topK = 1, topP = 1.0, temperature = 1.0, seed = 0)
            else SamplerConfig(topK = 40, topP = 0.95, temperature = temperature.toDouble(), seed = 0)

        /**
         * Loads [file]. The graphics chip is tried first; a phone whose chip cannot run it gets the processor.
         * @param cacheDir where the runtime keeps what it prepared for this phone's chip, so that the next load is quick
         * @param tell a line for the app's record when the graphics chip could not be used
         */
        fun load(file: File, cacheDir: File, contextSize: Int = 4096, threads: Int = 2, gpu: Boolean = true, tell: (String) -> Unit = {}): LiteRtModel {
            require(file.isFile) { "Model file not found: ${file.path}" }
            cacheDir.mkdirs()
            ExperimentalFlags.enableBenchmark = true
            runCatching { Engine.setNativeMinLogSeverity(LogSeverity.ERROR) }
            var failure: Throwable? = null
            for (onGpu in if (gpu) listOf(true, false) else listOf(false)) {
                val t0 = now()
                val engine = Engine(EngineConfig(modelPath = file.absolutePath, backend = if (onGpu) Backend.GPU() else Backend.CPU(threads.coerceIn(1, 8)),
                    maxNumTokens = contextSize, cacheDir = cacheDir.absolutePath))
                try {
                    engine.initialize()
                    return LiteRtModel(engine, onGpu, contextSize, now() - t0)
                } catch (e: Throwable) {
                    failure = e
                    runCatching { engine.close() }
                    tell("model: could not be loaded on the ${if (onGpu) "graphics chip" else "processor"} (${e.message ?: e.javaClass.simpleName})")
                }
            }
            throw IllegalStateException("The model could not be loaded: ${failure?.message ?: "unknown reason"}", failure)
        }
    }
}

/**
 * What [LiteRtModel] decides without its library, kept apart so that it can be used (and tested) where the library
 * itself cannot be loaded.
 */
object LiteRtRules {
    /** Instructions shorter than this are read again with each request: keeping them would save less than it costs. */
    private const val MIN_FIXED_CHARS = 400

    /** Whether [file] is a model for this runtime (the others are GGUF files for llama.cpp). */
    fun isFor(file: File) = file.name.endsWith(".litertlm", ignoreCase = true)

    /** The beginning of [system] that is kept read; nothing when it is short. */
    fun fixedPartOf(system: String): String = Prompts.fixedPart(system).trimEnd().takeIf { it.length >= MIN_FIXED_CHARS }.orEmpty()

    /** What follows the kept beginning of [system] and is given with the question; nothing when nothing is kept. */
    fun changingPartOf(system: String): String = if (fixedPartOf(system).isEmpty()) "" else system.substring(Prompts.fixedPart(system).length).trim()

    /** Latin text is about four letters to a token, Devanagari about three; a turn's own marks are added. */
    fun estimateTokens(text: String): Int {
        var plain = 0
        var other = 0
        for (ch in text) if (ch.code < 0x80) plain++ else other++
        return (plain / 3.6 + other / 2.4).toInt() + 4
    }
}
